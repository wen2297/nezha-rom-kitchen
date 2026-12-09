#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Stock SELinux file_contexts Merger, Stock fs_config Preserver,
Debloat List Resolver, Dynamic Super Size Reader, and Xiaomi ARB Helper.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
import zipfile
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Set, Tuple

# Default contexts appended for injected NezhaControl priv-app & permissions XML
NEZHA_EXTRA_CONTEXTS = [
    "/system_ext/priv-app/NezhaControl(/.*)? u:object_r:system_file:s0",
    "/system_ext/etc/permissions/privapp-permissions-nezha\\.xml u:object_r:system_file:s0",
    "/system/priv-app/NezhaControl(/.*)? u:object_r:system_file:s0",
    "/system/etc/permissions/privapp-permissions-nezha\\.xml u:object_r:system_file:s0",
]

# Known locations of stock SELinux file_contexts inside unpacked ROM partitions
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


def collect_stock_file_contexts(extracted_root: Path) -> List[Path]:
    """Locate existing stock SELinux file_contexts files inside extracted dynamic partitions."""
    found: List[Path] = []
    for rel in STOCK_CONTEXT_REL_PATHS:
        p = extracted_root / rel
        if p.is_file():
            found.append(p)
    # Also include extract.erofs dumped file_contexts if present
    cfg_dir = extracted_root / "config"
    if cfg_dir.is_dir():
        for fc in sorted(cfg_dir.glob("*_file_contexts")):
            if fc.is_file() and fc not in found:
                found.append(fc)
    return found


def merge_file_contexts(
    extracted_root: Path,
    part: str,
    out_file_contexts: Path,
) -> Tuple[int, List[Path]]:
    """
    Merge ALL real stock SELinux file_contexts from extracted ROM partitions ONCE
    before any extracted directory is deleted, appending NezhaControl entries.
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
        norm_key = "/" if path_tok == "/" else path_tok.lstrip("/")
        attrs = f"{uid} {gid} {mode}" + (f" {' '.join(extras)}" if extras else "")
        entries[norm_key] = attrs
    return entries


def generate_fs_config(
    part: str,
    part_root: Path,
    out_fs_config: Path,
    stock_fs_config: Optional[Path] = None,
) -> int:
    """
    Generate Android canned_fs_config file for mkfs.erofs.
    When `stock_fs_config` (dumped by extract.erofs) is provided, preserves exact
    original Android UID, GID, mode, and capabilities for every surviving file
    (matching both mount-prefixed and unprefixed extract.erofs paths), while
    pruning debloated files and assigning clean Android defaults to newly injected files.
    """
    stock_map = _parse_stock_fs_config(stock_fs_config)
    mount_prefix = "" if part == "system" else part

    fs_lines: List[str] = [f"/ {stock_map.get('/', '0 0 0755')}"]
    if part != "system":
        part_attrs = stock_map.get(part) or stock_map.get("/") or "0 0 0755"
        fs_lines.append(f"{part} {part_attrs}")

    for dirpath, dirnames, filenames in os.walk(part_root):
        rel_dir = Path(dirpath).relative_to(part_root)
        for name in sorted(dirnames):
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().lstrip("./")
            full = f"{mount_prefix}/{rel}".lstrip("/")
            stock_attrs = stock_map.get(full) or stock_map.get(rel)
            if stock_attrs is not None:
                fs_lines.append(f"{full} {stock_attrs}")
            else:
                mode = oct(p.lstat().st_mode & 0o7777)[2:].zfill(4)
                if mode == "0777":
                    mode = "0755"
                fs_lines.append(f"{full} 0 0 {mode}")
        for name in sorted(filenames):
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().lstrip("./")
            full = f"{mount_prefix}/{rel}".lstrip("/")
            stock_attrs = stock_map.get(full) or stock_map.get(rel)
            if stock_attrs is not None:
                fs_lines.append(f"{full} {stock_attrs}")
            elif os.path.islink(p):
                fs_lines.append(f"{full} 0 0 0644")
            else:
                mode = oct(p.lstat().st_mode & 0o7777)[2:].zfill(4)
                if mode == "0777":
                    mode = "0755" if ("/bin/" in f"/{full}" or "/xbin/" in f"/{full}") else "0644"
                uid_gid = "0 2000" if ("/bin/" in f"/{full}" or "/xbin/" in f"/{full}") else "0 0"
                fs_lines.append(f"{full} {uid_gid} {mode}")

    out_fs_config.parent.mkdir(parents=True, exist_ok=True)
    out_fs_config.write_text("\n".join(fs_lines) + "\n", encoding="utf-8")
    return len(fs_lines)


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
                    # Add 4 MiB metadata headroom to group size
                    info["super_partition_size"] = str(int(m2.group(1)) + 4194304)
    return info


def main(argv: Optional[Iterable[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Nezha ROM Kitchen metadata utilities")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_merge_ctx = sub.add_parser("merge-contexts", help="Merge all stock SELinux file_contexts once")
    p_merge_ctx.add_argument("--extracted-root", type=Path, required=True)
    p_merge_ctx.add_argument("--out", type=Path, required=True)

    p_fs = sub.add_parser("gen-fs-config", help="Generate fs_config preserving stock UID/GID/capabilities")
    p_fs.add_argument("--part", required=True)
    p_fs.add_argument("--part-root", type=Path, required=True)
    p_fs.add_argument("--stock-fs-config", type=Path)
    p_fs.add_argument("--out", type=Path, required=True)

    p_ctx = sub.add_parser("gen-erofs-meta", help="Generate fs_config and merged stock file_contexts")
    p_ctx.add_argument("--extracted-root", type=Path, required=True)
    p_ctx.add_argument("--part", required=True)
    p_ctx.add_argument("--stock-fs-config", type=Path)
    p_ctx.add_argument("--fs-config", type=Path, required=True)
    p_ctx.add_argument("--file-contexts", type=Path, required=True)

    p_deb = sub.add_parser("resolve-debloat", help="Print effective debloat packages (one per line)")
    p_deb.add_argument("--base", type=Path, required=True)
    p_deb.add_argument("--custom-debloat", type=Path)
    p_deb.add_argument("--custom-keep", type=Path)

    p_arb = sub.add_parser("extract-anti", help="Print Xiaomi CURRENT_ANTI_VER if present")
    p_arb.add_argument("--raw-rom-dir", type=Path, required=True)

    p_zip = sub.add_parser("inspect-zip", help="Pre-flight inspect Recovery .zip metadata")
    p_zip.add_argument("--zip", type=Path, required=True)

    args = parser.parse_args(list(argv) if argv is not None else None)

    if args.cmd == "merge-contexts":
        n_ctx, srcs = merge_file_contexts(args.extracted_root, "system", args.out)
        print(f"[meta] merged selinux_rules={n_ctx} from {len(srcs)} stock source(s)")
        return 0

    if args.cmd == "gen-fs-config":
        n_fs = generate_fs_config(args.part, args.part_root, args.out, args.stock_fs_config)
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

    if args.cmd == "resolve-debloat":
        pkgs = resolve_debloat_packages(args.base, args.custom_debloat, args.custom_keep)
        for p in pkgs:
            print(p)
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

    return 1


if __name__ == "__main__":
    sys.exit(main())
