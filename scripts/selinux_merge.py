#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Stock SELinux file_contexts & fs_config Exact Preserver,
Pure-Python Sparse Image Unsparser, lpdump Geometry Parser, Debloat Resolver,
Dynamic Super Size Reader, and Xiaomi ARB Helper.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import struct
import sys
import zipfile
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Set, Tuple

# Gate 2: Hardcoded core protected packages that must NEVER be physically removed during debloat
CORE_PROTECTED_PACKAGES = frozenset({
    # Stock camera, gallery, media editor, video player
    "com.android.camera",
    "com.miui.gallery",
    "com.miui.mediaeditor",
    "com.miui.videoplayer",
    # Google SetupWizard & cloud restore
    "com.google.android.setupwizard",
    "com.android.provision",
    "com.google.android.gms.backup",
    "com.google.android.apps.restore",
    "com.google.android.backuptransport",
    # GMS / Play Store / Google Wallet
    "com.google.android.gms",
    "com.android.vending",
    "com.google.android.gsf",
    "com.google.android.gsf.login",
    "com.google.android.apps.walletnfcrel",
    "com.google.android.partnersetup",
    # Xiaomi Find Device, Security Center, Guard, Account, Powerkeeper, Launcher
    "com.xiaomi.finddevice",
    "com.miui.securitycenter",
    "com.miui.guardprovider",
    "com.xiaomi.account",
    "com.miui.powerkeeper",
    "com.miui.home",
    # HARD shared lib continuity_sdk_app required by com.android.phone
    "com.xiaomi.continuity.sdkapp",
})


def check_protected_packages(packages: Iterable[str]) -> List[str]:
    """Return sorted list of any packages that collide with CORE_PROTECTED_PACKAGES."""
    hits = sorted({p.strip() for p in packages if p.strip() in CORE_PROTECTED_PACKAGES})
    return hits


def strip_fstab_avb(text: str) -> Tuple[str, int]:
    """
    Remove ONLY AVB mount flags (`avb` and `avb=...`) from Android fstab fs_mgr_flags
    (column 5), strictly preserving `slotselect`, `logical`, `first_stage_mount`,
    `fileencryption=...`, and all other options.
    Returns (patched_text, removed_flag_count).
    """
    out_lines: List[str] = []
    removed_count = 0

    for line in text.splitlines(keepends=True):
        stripped = line.lstrip()
        if not stripped or stripped.startswith("#"):
            out_lines.append(line)
            continue

        # Preserve trailing newline
        eol = ""
        body = line
        if body.endswith("\r\n"):
            eol = "\r\n"
            body = body[:-2]
        elif body.endswith("\n"):
            eol = "\n"
            body = body[:-1]

        # Split while preserving exact whitespace separators
        parts = re.split(r"(\s+)", body)
        # Non-whitespace token indices: 0=src, 1=mnt, 2=type, 3=mnt_flags, 4=fs_mgr_flags
        token_indices = [idx for idx, tok in enumerate(parts) if tok and not tok.isspace()]
        if len(token_indices) < 5:
            out_lines.append(line)
            continue

        fs_mgr_idx = token_indices[4]
        raw_flags = parts[fs_mgr_idx]
        flag_list = raw_flags.split(",")
        kept_flags: List[str] = []
        line_removed = 0
        for flag in flag_list:
            if flag == "avb" or flag.startswith("avb=") or flag.startswith("avb_keys="):
                line_removed += 1
            else:
                kept_flags.append(flag)

        if line_removed > 0:
            removed_count += line_removed
            parts[fs_mgr_idx] = ",".join(kept_flags) if kept_flags else "defaults"
            out_lines.append("".join(parts) + eol)
        else:
            out_lines.append(line)

    return "".join(out_lines), removed_count

# Default mount-prefixed contexts appended when falling back to plat_file_contexts
NEZHA_EXTRA_CONTEXTS = [
    "/system_ext/app/NezhaControl(/.*)? u:object_r:system_file:s0",
    "/system_ext/bin/nezha_control_helper u:object_r:system_file:s0",
    "/system_ext/bin/nezha_touchctl u:object_r:system_file:s0",
    "/system_ext/bin/nezha_ringd u:object_r:system_file:s0",
    "/system_ext/etc/nezha(/.*)? u:object_r:system_file:s0",
    "/system/app/NezhaControl(/.*)? u:object_r:system_file:s0",
    "/system/bin/nezha_control_helper u:object_r:system_file:s0",
    "/system/bin/nezha_touchctl u:object_r:system_file:s0",
    "/system/bin/nezha_ringd u:object_r:system_file:s0",
    "/system/etc/nezha(/.*)? u:object_r:system_file:s0",
    "/product/etc/sysconfig/nezha_pixel_experience\\.xml u:object_r:system_file:s0",
    "/system_ext/etc/sysconfig/nezha_pixel_experience\\.xml u:object_r:system_file:s0",
]

# Known locations of mount-prefixed stock SELinux file_contexts inside unpacked ROM partitions.
# NOTE: Never mix extract.erofs's unprefixed `config/*_file_contexts` across different partitions
# because every unprefixed file starts with `/ u:object_r:...` which would pollute `/` on system.img.
STOCK_CONTEXT_REL_PATHS = (
    "system/system/etc/selinux/plat_file_contexts",
    "system/etc/selinux/plat_file_contexts",
    "system_ext/etc/selinux/system_ext_file_contexts",
    "product/etc/selinux/product_file_contexts",
    "mi_ext/etc/selinux/mi_ext_file_contexts",
)

ANTI_VER_RE = re.compile(r"^\s*(?:set\s+)?CURRENT_ANTI_VER\s*=\s*(\d+)\s*$", re.MULTILINE)
SUPER_SIZE_RE = re.compile(r"^\s*super_partition_size\s*=\s*(\d+)\s*$", re.MULTILINE)
GROUP_SIZE_RE = re.compile(r"^\s*super_qti_dynamic_partitions_group_size\s*=\s*(\d+)\s*$", re.MULTILINE)
UUID_OPT_RE = re.compile(r"Filesystem UUID:\s*([0-9a-fA-F-]{36})")
TS_OPT_RE = re.compile(r"-T\s+(\d+)")
SPARSE_MAGIC = 0xED26FF3A


def escape_fc_path(raw_path: str) -> str:
    """Escape literal filesystem path into a single-token PCRE regex for mkfs.erofs file_contexts."""
    escaped = re.sub(r"([.+*?^$()\[\]{}|\\])", r"\\\1", raw_path)
    return escaped.replace(" ", "[ ]")


def unescape_fc_regex(regex_tok: str) -> Optional[str]:
    """If regex_tok is a literal escaped path from extract.erofs, return its unescaped path."""
    if re.search(r"(?<!\\)[*?()|^$]", regex_tok):
        return None
    out = regex_tok.replace("[ ]", " ")
    out = re.sub(r"\\(.)", r"\1", out)
    return out


def collect_stock_file_contexts(extracted_root: Path) -> List[Path]:
    """Locate mount-prefixed stock SELinux file_contexts files inside extracted partitions."""
    found: List[Path] = []
    for rel in STOCK_CONTEXT_REL_PATHS:
        p = extracted_root / rel
        if p.is_file():
            found.append(p)
    return found


def merge_file_contexts(
    extracted_root: Path,
    part: str,
    out_file_contexts: Path,
) -> Tuple[int, List[Path]]:
    """
    Merge mount-prefixed stock SELinux file_contexts from extracted ROM partitions
    (used when repacking with `--mount-point`), appending NezhaControl entries.
    """
    sources = collect_stock_file_contexts(extracted_root)
    seen: Set[str] = set()
    lines: List[str] = []

    if sources:
        for src in sources:
            for raw in src.read_text(encoding="utf-8", errors="ignore").splitlines():
                line = raw.strip()
                if not line or line.startswith("#"):
                    continue
                if line not in seen:
                    seen.add(line)
                    lines.append(line)
    else:
        if part == "system":
            fallback = [
                "/ u:object_r:rootfs:s0",
                "/system(/.*)? u:object_r:system_file:s0",
            ]
        else:
            fallback = [
                f"/{re.escape(part)}(/.*)? u:object_r:system_file:s0",
            ]
        for line in fallback:
            if line not in seen:
                seen.add(line)
                lines.append(line)

    for extra in NEZHA_EXTRA_CONTEXTS:
        if extra not in seen:
            seen.add(extra)
            lines.append(extra)

    out_file_contexts.parent.mkdir(parents=True, exist_ok=True)
    out_file_contexts.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return len(lines), sources


def _parse_stock_fs_config(stock_cfg: Optional[Path]) -> Dict[str, str]:
    """
    Load extract.erofs dumped fs_config mapping normalized path -> "<uid> <gid> <mode> [capabilities=...]"
    (preserving real Android UID, GID, mode, and capabilities=0x... tokens).
    """
    entries: Dict[str, str] = {}
    if stock_cfg is None or not stock_cfg.is_file():
        return entries

    for raw in stock_cfg.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        tokens = line.split()
        if len(tokens) < 4:
            continue
        path_tok, uid, gid, mode = tokens[0], tokens[1], tokens[2], tokens[3]
        # Keep only valid capabilities=... as optional 5th token (never symlink targets)
        extras = [t for t in tokens[4:] if t.startswith("capabilities=")]
        if path_tok in ("/", "."):
            norm_key = "/"
        else:
            cleaned = path_tok.removeprefix("./").lstrip("/")
            norm_key = os.path.normpath(cleaned).replace("\\", "/")
            if norm_key == ".":
                norm_key = "/"
        attrs = f"{uid} {gid} {mode}" + (f" {' '.join(extras)}" if extras else "")
        entries[norm_key] = attrs
    return entries


def _default_fs_attrs(p: Path, rel_posix: str, is_dir: bool) -> str:
    """Compute safe Android UID/GID/mode for newly injected directories, binaries, symlinks, or files."""
    is_exec_dir = "/bin/" in f"/{rel_posix}" or "/xbin/" in f"/{rel_posix}"
    if is_dir:
        mode = oct(p.lstat().st_mode & 0o7777)[2:].zfill(4)
        if mode in ("0777", "0000"):
            mode = "0755"
        uid_gid = "0 2000" if (rel_posix in ("bin", "xbin") or rel_posix.endswith(("/bin", "/xbin"))) else "0 0"
        return f"{uid_gid} {mode}"
    if os.path.islink(p):
        return "0 0 0644"
    mode = oct(p.lstat().st_mode & 0o7777)[2:].zfill(4)
    if mode in ("0777", "0000"):
        mode = "0755" if is_exec_dir else "0644"
    elif is_exec_dir and mode == "0644":
        mode = "0755"
    uid_gid = "0 2000" if is_exec_dir else "0 0"
    return f"{uid_gid} {mode}"


def _default_selinux_context(part: str, rel_posix: str) -> str:
    """Infer safe Android SELinux label for newly injected files not present in stock image."""
    p = f"/{rel_posix.lstrip('/')}"
    if re.search(r"/(?:lib|lib64)/[^/]+\.so$", p):
        return "u:object_r:system_lib_file:s0"
    if "/etc/init/" in p and p.endswith(".rc"):
        return "u:object_r:system_file:s0"
    return "u:object_r:system_file:s0"


def generate_fs_config(
    part: str,
    part_root: Path,
    out_fs_config: Path,
    stock_fs_config: Optional[Path] = None,
    unprefixed: bool = False,
) -> int:
    """
    Generate Android canned_fs_config file for mkfs.erofs.
    - When `unprefixed=True` (used WITHOUT `--mount-point`, matching extract.erofs native layout):
      paths are `/`, `/<rel>`.
    - When `unprefixed=False` (used WITH `--mount-point`):
      paths are `/`, `<part>`, `<part>/<rel>` (or `<rel>` for `system`).
    """
    stock_map = _parse_stock_fs_config(stock_fs_config)

    if unprefixed:
        fs_lines: List[str] = [f"/ {stock_map.get('/', '0 0 0755')}"]
        if "lost+found" in stock_map:
            fs_lines.append(f"/lost+found {stock_map['lost+found']}")
    else:
        mount_prefix = "" if part == "system" else part
        fs_lines = [f"/ {stock_map.get('/', '0 0 0755')}"]
        if part != "system":
            part_attrs = stock_map.get(part) or stock_map.get("/") or "0 0 0755"
            fs_lines.append(f"{part} {part_attrs}")

    for dirpath, dirnames, filenames in os.walk(part_root):
        dirnames.sort()
        filenames.sort()
        rel_dir = Path(dirpath).relative_to(part_root)

        for name in dirnames:
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().removeprefix("./")
            prefixed = rel if part == "system" else f"{part}/{rel}"
            stock_attrs = stock_map.get(rel) or stock_map.get(prefixed)
            attrs = stock_attrs if stock_attrs is not None else _default_fs_attrs(p, rel, is_dir=True)
            entry_path = f"/{rel}" if unprefixed else (rel if part == "system" else prefixed)
            fs_lines.append(f"{entry_path} {attrs}")

        for name in filenames:
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().removeprefix("./")
            prefixed = rel if part == "system" else f"{part}/{rel}"
            stock_attrs = stock_map.get(rel) or stock_map.get(prefixed)
            attrs = stock_attrs if stock_attrs is not None else _default_fs_attrs(p, rel, is_dir=False)
            entry_path = f"/{rel}" if unprefixed else (rel if part == "system" else prefixed)
            fs_lines.append(f"{entry_path} {attrs}")

    out_fs_config.parent.mkdir(parents=True, exist_ok=True)
    out_fs_config.write_text("\n".join(fs_lines) + "\n", encoding="utf-8")
    return len(fs_lines)


def prepare_partition_erofs_meta(
    extracted_root: Path,
    part: str,
    part_root: Path,
    out_fs_config: Path,
    out_file_contexts: Path,
) -> Dict[str, str]:
    """
    Prepare exact per-partition `fs_config`, `file_contexts`, and mkfs options for `part`:
      1. Primary mode (`unprefixed`): when `extract.erofs` produced
         `extracted/config/<part>_file_contexts` and `extracted/config/<part>_fs_config`,
         preserves 100% of original per-inode SELinux labels, UID/GID/mode/capabilities,
         and filesystem UUID without any cross-partition `/` or `/bin` collision!
      2. Fallback mode (`mount_point`): when `fsck.erofs` was used (no `config/` dumps),
         falls back to mount-prefixed `etc/selinux/*_file_contexts` + `--mount-point`.
    """
    cfg_dir = extracted_root / "config"
    stock_fc = cfg_dir / f"{part}_file_contexts"
    stock_fs = cfg_dir / f"{part}_fs_config"
    stock_opt = cfg_dir / f"{part}_mkfs_options"

    uuid_val = ""
    ts_val = "1230768000"
    if stock_opt.is_file():
        opt_txt = stock_opt.read_text(encoding="utf-8", errors="ignore")
        m_u = UUID_OPT_RE.search(opt_txt)
        if m_u:
            uuid_val = m_u.group(1)
        m_t = TS_OPT_RE.search(opt_txt)
        if m_t:
            ts_val = m_t.group(1)

    if stock_fc.is_file():
        # Primary exact unprefixed mode (no --mount-point needed; proven byte-identical)
        n_fs = generate_fs_config(
            part=part,
            part_root=part_root,
            out_fs_config=out_fs_config,
            stock_fs_config=stock_fs if stock_fs.is_file() else None,
            unprefixed=True,
        )

        # Collect existing stock per-inode file_contexts and track covered literal paths
        fc_lines: List[str] = []
        covered_paths: Set[str] = set()
        covered_tokens: Set[str] = set()
        seen_lines: Set[str] = set()
        for raw in stock_fc.read_text(encoding="utf-8", errors="ignore").splitlines():
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            tokens = line.split()
            if len(tokens) < 2:
                continue
            if line not in seen_lines:
                seen_lines.add(line)
                fc_lines.append(line)
            covered_tokens.add(tokens[0])
            lit = unescape_fc_regex(tokens[0])
            if lit is not None:
                covered_paths.add(lit)

        # Ensure every newly injected directory & file on disk has an explicit SELinux label
        added_fc = 0
        for dirpath, dirnames, filenames in os.walk(part_root):
            dirnames.sort()
            filenames.sort()
            rel_dir = Path(dirpath).relative_to(part_root)
            for name in list(dirnames) + list(filenames):
                rel = (rel_dir / name).as_posix().removeprefix("./")
                unpref_path = f"/{rel}"
                esc_tok = escape_fc_path(unpref_path)
                if unpref_path not in covered_paths and esc_tok not in covered_tokens:
                    ctx = _default_selinux_context(part, rel)
                    new_line = f"{esc_tok} {ctx}"
                    if new_line not in seen_lines:
                        seen_lines.add(new_line)
                        fc_lines.append(new_line)
                        covered_paths.add(unpref_path)
                        covered_tokens.add(esc_tok)
                        added_fc += 1

        out_file_contexts.parent.mkdir(parents=True, exist_ok=True)
        out_file_contexts.write_text("\n".join(fc_lines) + "\n", encoding="utf-8")
        return {
            "mode": "unprefixed",
            "mount_point": "",
            "uuid": uuid_val,
            "timestamp": ts_val,
            "fs_entries": str(n_fs),
            "fc_entries": str(len(fc_lines)),
            "fc_added": str(added_fc),
        }

    # Fallback mode (fsck.erofs without config/<part>_file_contexts)
    n_fc, _ = merge_file_contexts(extracted_root, part, out_file_contexts)
    n_fs = generate_fs_config(
        part=part,
        part_root=part_root,
        out_fs_config=out_fs_config,
        stock_fs_config=stock_fs if stock_fs.is_file() else None,
        unprefixed=False,
    )
    mount_pt = "/" if part == "system" else f"/{part}"
    return {
        "mode": "mount_point",
        "mount_point": mount_pt,
        "uuid": uuid_val,
        "timestamp": ts_val,
        "fs_entries": str(n_fs),
        "fc_entries": str(n_fc),
        "fc_added": "0",
    }


def unsparse_image(src_path: Path, dst_path: Path) -> int:
    """
    Pure-Python Android sparse image (0xED26FF3A) -> raw image converter.
    Writes OS sparse holes for DONT_CARE chunks so minimal disk space is consumed.
    """
    dst_path.parent.mkdir(parents=True, exist_ok=True)
    with src_path.open("rb") as rf, dst_path.open("wb") as wf:
        hdr = rf.read(28)
        if len(hdr) < 28:
            raise ValueError(f"File too small to be a sparse image: {src_path}")
        (
            magic,
            _major,
            _minor,
            file_hdr_sz,
            chunk_hdr_sz,
            blk_sz,
            total_blks,
            total_chunks,
            _crc,
        ) = struct.unpack("<IHHHHIIII", hdr)
        if magic != SPARSE_MAGIC:
            raise ValueError(f"Not an Android sparse image (magic=0x{magic:08x}): {src_path}")
        if file_hdr_sz > 28:
            rf.seek(file_hdr_sz - 28, os.SEEK_CUR)

        for _ in range(total_chunks):
            ch = rf.read(12)
            if len(ch) < 12:
                raise ValueError(f"Truncated sparse chunk header in {src_path}")
            ctype, _reserved, chunk_sz, total_sz = struct.unpack("<HHII", ch)
            if chunk_hdr_sz > 12:
                rf.seek(chunk_hdr_sz - 12, os.SEEK_CUR)
            payload_bytes = total_sz - chunk_hdr_sz
            out_bytes = chunk_sz * blk_sz

            if ctype == 0xCAC1:  # CHUNK_TYPE_RAW
                rem = out_bytes
                while rem > 0:
                    buf = rf.read(min(rem, 4 * 1024 * 1024))
                    if not buf:
                        raise ValueError(f"Unexpected EOF in RAW chunk of {src_path}")
                    wf.write(buf)
                    rem -= len(buf)
                extra = payload_bytes - out_bytes
                if extra > 0:
                    rf.seek(extra, os.SEEK_CUR)
            elif ctype == 0xCAC2:  # CHUNK_TYPE_FILL
                fill_word = rf.read(4)
                if len(fill_word) < 4:
                    raise ValueError(f"Unexpected EOF in FILL chunk of {src_path}")
                if payload_bytes > 4:
                    rf.seek(payload_bytes - 4, os.SEEK_CUR)
                if fill_word == b"\x00\x00\x00\x00":
                    wf.seek(out_bytes, os.SEEK_CUR)
                else:
                    chunk_buf = fill_word * (min(out_bytes, 1048576) // 4)
                    rem = out_bytes
                    while rem > 0:
                        step = min(rem, len(chunk_buf))
                        wf.write(chunk_buf[:step])
                        rem -= step
            elif ctype == 0xCAC3:  # CHUNK_TYPE_DONT_CARE
                wf.seek(out_bytes, os.SEEK_CUR)
                if payload_bytes > 0:
                    rf.seek(payload_bytes, os.SEEK_CUR)
            elif ctype == 0xCAC4:  # CHUNK_TYPE_CRC32
                if payload_bytes > 0:
                    rf.seek(payload_bytes, os.SEEK_CUR)
            else:
                raise ValueError(f"Unknown Android sparse chunk type 0x{ctype:04x} in {src_path}")

        final_size = total_blks * blk_sz
        wf.truncate(final_size)
    return final_size


def parse_lpdump_info(text_out: str, json_out: str) -> Dict[str, str]:
    """Extract exact super partition geometry from `lpdump` text and `lpdump -j` JSON."""
    res: Dict[str, str] = {
        "metadata_size": "65536",
        "metadata_slots": "3",
        "group_base": "qti_dynamic_partitions",
        "group_max_size": "",
        "total_size": "",
        "alignment": "1048576",
        "block_size": "4096",
        "virtual_ab": "1",
    }

    if text_out:
        m_ms = re.search(r"Metadata max size:\s*(\d+)\s*bytes", text_out)
        if m_ms:
            res["metadata_size"] = m_ms.group(1)
        m_sl = re.search(r"Metadata slot count:\s*(\d+)", text_out)
        if m_sl:
            res["metadata_slots"] = m_sl.group(1)
        m_fl = re.search(r"Header flags:\s*(.+)", text_out)
        if m_fl:
            flags_str = m_fl.group(1).strip().lower()
            res["virtual_ab"] = "1" if "virtual_ab" in flags_str else "0"

    if json_out:
        try:
            data = json.loads(json_out)
        except Exception:
            data = {}
        if isinstance(data, dict):
            sup = data.get("super_device") or {}
            if sup.get("total_size"):
                res["total_size"] = str(sup["total_size"])
            bdevs = data.get("block_devices") or []
            if bdevs and isinstance(bdevs[0], dict):
                bd = bdevs[0]
                if bd.get("size") and not res["total_size"]:
                    res["total_size"] = str(bd["size"])
                if bd.get("alignment"):
                    res["alignment"] = str(bd["alignment"])
                if bd.get("block_size"):
                    res["block_size"] = str(bd["block_size"])
            for grp in data.get("groups") or []:
                gname = str(grp.get("name", ""))
                if gname and gname != "default":
                    base = re.sub(r"_[ab]$", "", gname)
                    res["group_base"] = base
                    if grp.get("maximum_size"):
                        res["group_max_size"] = str(grp["maximum_size"])
                    break

    return res


def _read_pkg_list(path: Optional[Path]) -> List[str]:
    if path is None or not path.is_file():
        return []
    pkgs: List[str] = []
    for raw in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        clean = raw.split("#", 1)[0].strip()
        if clean:
            pkgs.append(clean)
    return pkgs


def resolve_debloat_packages(
    base_list: Path,
    custom_debloat: Optional[Path] = None,
    custom_keep: Optional[Path] = None,
) -> List[str]:
    """
    Compute effective debloat package list:
        (base_list U custom_debloat) - custom_keep
    """
    keep_set = set(_read_pkg_list(custom_keep))
    effective: List[str] = []
    seen: Set[str] = set()
    for pkg in _read_pkg_list(base_list) + _read_pkg_list(custom_debloat):
        if pkg not in keep_set and pkg not in seen:
            seen.add(pkg)
            effective.append(pkg)
    return effective


def extract_anti_ver_from_rom_dir(raw_rom_dir: Path) -> Optional[int]:
    """Extract Xiaomi CURRENT_ANTI_VER from flash_all scripts inside unpacked .tgz."""
    for name in ("flash_all.sh", "flash_all_except_storage.sh", "flash_all.bat"):
        for candidate in sorted(raw_rom_dir.rglob(name)):
            text = candidate.read_text(encoding="utf-8", errors="ignore")
            m = ANTI_VER_RE.search(text)
            if m:
                return int(m.group(1))
    return None


def inspect_recovery_zip(zip_path: Path) -> Dict[str, str]:
    """
    Pre-flight inspect a Xiaomi Recovery .zip without extracting it:
      - Confirms payload.bin exists
      - Reads pre-device & post-build-incremental from META-INF/com/android/metadata
      - Reads exact super_partition_size / dynamic group size if present
    """
    info: Dict[str, str] = {"has_payload": "0"}
    with zipfile.ZipFile(zip_path, "r") as zf:
        names = set(zf.namelist())
        if "payload.bin" in names:
            info["has_payload"] = "1"
        if "META-INF/com/android/metadata" in names:
            meta_txt = zf.read("META-INF/com/android/metadata").decode("utf-8", errors="ignore")
            for raw in meta_txt.splitlines():
                if "=" in raw:
                    k, v = raw.split("=", 1)
                    k, v = k.strip(), v.strip()
                    if k in ("pre-device", "post-build-incremental", "post-build", "ota-type"):
                        info[k] = v
        for dyn_name in ("dynamic_partitions_op_list", "META-INF/com/android/dynamic_partitions_info.txt"):
            if dyn_name in names:
                txt = zf.read(dyn_name).decode("utf-8", errors="ignore")
                m = SUPER_SIZE_RE.search(txt)
                if m:
                    info["super_partition_size"] = m.group(1)
                m2 = GROUP_SIZE_RE.search(txt)
                if m2 and "super_partition_size" not in info:
                    info["super_partition_size"] = str(int(m2.group(1)) + 4194304)
    return info


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as rf:
        for chunk in iter(lambda: rf.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


ALLOWED_RELEASE_IMAGES = frozenset({
    "vbmeta.img",
    "vbmeta_system.img",
    "vbmeta_vendor.img",
    "boot.img",
    "boot_stock.img",
    "vendor_boot.img",
    "vendor_boot_stock.img",
    "dtbo.img",
    "init_boot.img",
    "init_boot_stock.img",
    "super.img",
})


def verify_release_images(images_dir: Path, max_super_bytes: int = 15300820992) -> List[str]:
    """
    Pre-release binary sanity check on generated out/images/*.img:
      - Strict 11-file high-level allowlist (ANY file outside allowlist aborts immediately)
      - super.img: valid Android sparse header (0xED26FF3A) and logical size <= max_super_bytes
      - vbmeta.img & vbmeta_system.img: REQUIRED (vbmeta_vendor.img is optional);
        every present vbmeta*.img must be >= 124 bytes, start with AVB0, and have byte 123 Flags == 0
      - init_boot*.img / boot*.img: valid ANDROID! boot image magic header
      - vendor_boot*.img: valid VNDRBOOT magic header, and SHA256(vendor_boot.img) != SHA256(vendor_boot_stock.img)
    """
    checks: List[str] = []
    for f in sorted(images_dir.iterdir()):
        if not f.is_file():
            continue
        if f.name not in ALLOWED_RELEASE_IMAGES:
            raise ValueError(
                f"SAFETY ABORT: File outside strict 11-file high-level allowlist in release images: {f.name}"
            )

    super_img = images_dir / "super.img"
    if not super_img.is_file() or super_img.stat().st_size < 28:
        raise ValueError(f"Missing or empty super.img in {images_dir}")
    with super_img.open("rb") as rf:
        hdr = rf.read(28)
        magic, _maj, _min, _fhdr, _chdr, blk_sz, total_blks, total_chunks, _crc = struct.unpack("<IHHHHIIII", hdr)
        if magic != SPARSE_MAGIC:
            raise ValueError(f"super.img is not a valid Android sparse image (magic=0x{magic:08x})")
        logical_bytes = total_blks * blk_sz
        if logical_bytes <= 0 or total_chunks <= 0:
            raise ValueError(f"super.img has invalid sparse geometry (blocks={total_blks}, chunks={total_chunks})")
        if max_super_bytes > 0 and logical_bytes > max_super_bytes:
            raise ValueError(
                f"super.img logical size ({logical_bytes} bytes) exceeds device super capacity ({max_super_bytes} bytes)"
            )
    checks.append(f"super.img:OK(sparse,{logical_bytes}B)")

    for req_vb in ("vbmeta.img", "vbmeta_system.img"):
        if not (images_dir / req_vb).is_file():
            raise ValueError(f"Missing required stock AVB image: {req_vb}")

    for vb_name in ("vbmeta.img", "vbmeta_system.img", "vbmeta_vendor.img"):
        vb_p = images_dir / vb_name
        if vb_p.is_file():
            vb_hdr = vb_p.read_bytes()[:124]
            if len(vb_hdr) < 124:
                raise ValueError(f"{vb_name} is truncated ({len(vb_hdr)} bytes < 124 bytes AVB header)!")
            if vb_hdr[:4] != b"AVB0":
                raise ValueError(f"{vb_name} does not start with AVB0 magic!")
            if vb_hdr[123] != 0:
                raise ValueError(
                    f"{vb_name} has non-zero AVB Flags byte[123]=0x{vb_hdr[123]:02x} (SM8850 requires stock Flags=0)!"
                )
            checks.append(f"{vb_name}:OK(AVB0,Flags=0)")

    for boot_name in ("init_boot.img", "init_boot_stock.img", "boot.img", "boot_stock.img"):
        bp = images_dir / boot_name
        if bp.is_file():
            if bp.read_bytes()[:8] != b"ANDROID!":
                raise ValueError(f"{boot_name} does not start with ANDROID! magic!")
            checks.append(f"{boot_name}:OK(ANDROID!)")

    vb_patched = images_dir / "vendor_boot.img"
    vb_stock = images_dir / "vendor_boot_stock.img"
    for vboot_name, vboot_p in (("vendor_boot.img", vb_patched), ("vendor_boot_stock.img", vb_stock)):
        if vboot_p.is_file():
            if vboot_p.read_bytes()[:8] != b"VNDRBOOT":
                raise ValueError(f"{vboot_name} does not start with VNDRBOOT magic!")
            checks.append(f"{vboot_name}:OK(VNDRBOOT)")
    if vb_patched.is_file() and vb_stock.is_file():
        if _sha256_file(vb_patched) == _sha256_file(vb_stock):
            raise ValueError("vendor_boot.img SHA256 is identical to vendor_boot_stock.img (AVB fstab patch not applied!)")
        checks.append("vendor_boot:PATCHED_DIFF_OK")

    return checks


def main(argv: Optional[Iterable[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Nezha ROM Kitchen metadata & image utilities")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_prep = sub.add_parser("prepare-erofs-repack", help="Prepare exact per-partition fs_config & file_contexts")
    p_prep.add_argument("--extracted-root", type=Path, required=True)
    p_prep.add_argument("--part", required=True)
    p_prep.add_argument("--part-root", type=Path, required=True)
    p_prep.add_argument("--fs-config", type=Path, required=True)
    p_prep.add_argument("--file-contexts", type=Path, required=True)

    p_merge_ctx = sub.add_parser("merge-contexts", help="Merge mount-prefixed stock SELinux file_contexts")
    p_merge_ctx.add_argument("--extracted-root", type=Path, required=True)
    p_merge_ctx.add_argument("--out", type=Path, required=True)

    p_fs = sub.add_parser("gen-fs-config", help="Generate fs_config preserving stock UID/GID/capabilities")
    p_fs.add_argument("--part", required=True)
    p_fs.add_argument("--part-root", type=Path, required=True)
    p_fs.add_argument("--stock-fs-config", type=Path)
    p_fs.add_argument("--unprefixed", action="store_true")
    p_fs.add_argument("--out", type=Path, required=True)

    p_ctx = sub.add_parser("gen-erofs-meta", help="Generate fs_config and merged stock file_contexts")
    p_ctx.add_argument("--extracted-root", type=Path, required=True)
    p_ctx.add_argument("--part", required=True)
    p_ctx.add_argument("--stock-fs-config", type=Path)
    p_ctx.add_argument("--fs-config", type=Path, required=True)
    p_ctx.add_argument("--file-contexts", type=Path, required=True)

    p_unsp = sub.add_parser("unsparse", help="Convert Android sparse image to raw image")
    p_unsp.add_argument("--src", type=Path, required=True)
    p_unsp.add_argument("--dst", type=Path, required=True)

    p_lp = sub.add_parser("parse-lpdump", help="Parse lpdump text + JSON super geometry")
    p_lp.add_argument("--text-file", type=Path)
    p_lp.add_argument("--json-file", type=Path)

    p_deb = sub.add_parser("resolve-debloat", help="Print effective debloat packages (one per line)")
    p_deb.add_argument("--base", type=Path, required=True)
    p_deb.add_argument("--custom-debloat", type=Path)
    p_deb.add_argument("--custom-keep", type=Path)

    p_chk = sub.add_parser("check-debloat-safe", help="Gate 2: fail if any planned package is in CORE_PROTECTED_PACKAGES")
    p_chk.add_argument("--packages-file", type=Path, required=True)

    p_fstab = sub.add_parser("strip-fstab-avb", help="Strip ONLY avb / avb=* flags from an Android fstab file in-place")
    p_fstab.add_argument("--file", type=Path, required=True)

    p_arb = sub.add_parser("extract-anti", help="Print Xiaomi CURRENT_ANTI_VER if present")
    p_arb.add_argument("--raw-rom-dir", type=Path, required=True)

    p_zip = sub.add_parser("inspect-zip", help="Pre-flight inspect Recovery .zip metadata")
    p_zip.add_argument("--zip", type=Path, required=True)

    p_ver = sub.add_parser("verify-images", help="Verify release out/images binary headers & safety")
    p_ver.add_argument("--images-dir", type=Path, required=True)
    p_ver.add_argument("--max-super-bytes", type=int, default=15300820992)

    args = parser.parse_args(list(argv) if argv is not None else None)

    if args.cmd == "prepare-erofs-repack":
        meta = prepare_partition_erofs_meta(
            args.extracted_root, args.part, args.part_root, args.fs_config, args.file_contexts
        )
        for k, v in meta.items():
            print(f"{k}={v}")
        return 0

    if args.cmd == "merge-contexts":
        n_ctx, srcs = merge_file_contexts(args.extracted_root, "system", args.out)
        print(f"[meta] merged selinux_rules={n_ctx} from {len(srcs)} stock source(s)")
        return 0

    if args.cmd == "gen-fs-config":
        n_fs = generate_fs_config(
            args.part, args.part_root, args.out, args.stock_fs_config, unprefixed=args.unprefixed
        )
        src_note = str(args.stock_fs_config) if (args.stock_fs_config and args.stock_fs_config.is_file()) else "generated"
        print(f"[meta] part={args.part} fs_entries={n_fs} stock_fs_config={src_note}")
        return 0

    if args.cmd == "gen-erofs-meta":
        n_ctx, srcs = merge_file_contexts(args.extracted_root, args.part, args.file_contexts)
        n_fs = generate_fs_config(args.part, args.extracted_root / args.part, args.fs_config, args.stock_fs_config)
        print(
            f"[meta] part={args.part} fs_entries={n_fs} selinux_rules={n_ctx} "
            f"stock_ctx_sources={len(srcs)}"
        )
        return 0

    if args.cmd == "unsparse":
        sz = unsparse_image(args.src, args.dst)
        print(f"unsparsed_bytes={sz}")
        return 0

    if args.cmd == "parse-lpdump":
        t_out = args.text_file.read_text(encoding="utf-8", errors="ignore") if (args.text_file and args.text_file.is_file()) else ""
        j_out = args.json_file.read_text(encoding="utf-8", errors="ignore") if (args.json_file and args.json_file.is_file()) else ""
        info = parse_lpdump_info(t_out, j_out)
        for k, v in info.items():
            print(f"{k}={v}")
        return 0

    if args.cmd == "resolve-debloat":
        pkgs = resolve_debloat_packages(args.base, args.custom_debloat, args.custom_keep)
        for p in pkgs:
            print(p)
        return 0

    if args.cmd == "check-debloat-safe":
        pkgs = _read_pkg_list(args.packages_file)
        hits = check_protected_packages(pkgs)
        if hits:
            print(f"PROTECTED_HITS={','.join(hits)}", file=sys.stderr)
            return 2
        print("PROTECTED_HITS=NONE")
        return 0

    if args.cmd == "strip-fstab-avb":
        raw_txt = args.file.read_text(encoding="utf-8", errors="ignore")
        patched_txt, count = strip_fstab_avb(raw_txt)
        if count > 0:
            args.file.write_text(patched_txt, encoding="utf-8")
        print(f"removed_avb_flags={count}")
        return 0

    if args.cmd == "extract-anti":
        anti = extract_anti_ver_from_rom_dir(args.raw_rom_dir)
        if anti is not None:
            print(anti)
        return 0

    if args.cmd == "inspect-zip":
        info = inspect_recovery_zip(args.zip)
        for k, v in info.items():
            print(f"{k}={v}")
        return 0

    if args.cmd == "verify-images":
        checks = verify_release_images(args.images_dir, max_super_bytes=args.max_super_bytes)
        print("[verify] " + " ".join(checks))
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
