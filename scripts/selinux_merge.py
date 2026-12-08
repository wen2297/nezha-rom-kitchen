#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Stock SELinux file_contexts Merger, Debloat List Resolver,
and Xiaomi Anti-Rollback (ARB) Metadata Helper.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path
from typing import Iterable, List, Optional, Set, Tuple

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


def collect_stock_file_contexts(extracted_root: Path) -> List[Path]:
    """Locate existing stock SELinux file_contexts files inside extracted dynamic partitions."""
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
    Merge real stock SELinux file_contexts from extracted ROM partitions with
    NezhaControl entries so mkfs.erofs preserves 100% stock-identical SELinux labels.
    Falls back cleanly to safe partition rules only if stock contexts are absent.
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
        # Minimal fallback when stock SELinux files are missing (e.g. minimal unit test fixtures)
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

    # Always ensure NezhaControl priv-app & permissions XML have valid contexts
    for extra in NEZHA_EXTRA_CONTEXTS:
        if extra not in seen:
            seen.add(extra)
            lines.append(extra)

    out_file_contexts.parent.mkdir(parents=True, exist_ok=True)
    out_file_contexts.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return len(lines), sources


def generate_fs_config(part: str, part_root: Path, out_fs_config: Path) -> int:
    """
    Generate Android canned_fs_config file for mkfs.erofs preserving permissions.
    mkfs.erofs looks up '/' for the partition root regardless of --mount-point,
    and expects 4 columns (<path> <uid> <gid> <mode>) without symlink target tokens.
    """
    mount_prefix = "" if part == "system" else part
    fs_lines: List[str] = ["/ 0 0 0755"]
    if part != "system":
        fs_lines.append(f"{part} 0 0 0755")

    for dirpath, dirnames, filenames in os.walk(part_root):
        rel_dir = Path(dirpath).relative_to(part_root)
        for name in sorted(dirnames):
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().lstrip("./")
            full = f"{mount_prefix}/{rel}".lstrip("/")
            mode = oct(p.lstat().st_mode & 0o7777)[2:].zfill(4)
            fs_lines.append(f"{full} 0 0 {mode}")
        for name in sorted(filenames):
            p = Path(dirpath) / name
            rel = (rel_dir / name).as_posix().lstrip("./")
            full = f"{mount_prefix}/{rel}".lstrip("/")
            st = p.lstat()
            if os.path.islink(p):
                fs_lines.append(f"{full} 0 0 0644")
            else:
                mode = oct(st.st_mode & 0o7777)[2:].zfill(4)
                fs_lines.append(f"{full} 0 0 {mode}")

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
    Preserves deterministic order; keep_custom always takes precedence.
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
    """
    Extract Xiaomi CURRENT_ANTI_VER from flash_all.sh / flash_all_except_storage.sh / flash_all.bat
    inside an unpacked Fastboot .tgz ROM directory.
    """
    for name in ("flash_all.sh", "flash_all_except_storage.sh", "flash_all.bat"):
        for candidate in sorted(raw_rom_dir.rglob(name)):
            text = candidate.read_text(encoding="utf-8", errors="ignore")
            m = ANTI_VER_RE.search(text)
            if m:
                return int(m.group(1))
    return None


def main(argv: Optional[Iterable[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Nezha ROM Kitchen metadata utilities")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_ctx = sub.add_parser("gen-erofs-meta", help="Generate fs_config and merged stock file_contexts")
    p_ctx.add_argument("--extracted-root", type=Path, required=True)
    p_ctx.add_argument("--part", required=True)
    p_ctx.add_argument("--fs-config", type=Path, required=True)
    p_ctx.add_argument("--file-contexts", type=Path, required=True)

    p_deb = sub.add_parser("resolve-debloat", help="Print effective debloat packages (one per line)")
    p_deb.add_argument("--base", type=Path, required=True)
    p_deb.add_argument("--custom-debloat", type=Path)
    p_deb.add_argument("--custom-keep", type=Path)

    p_arb = sub.add_parser("extract-anti", help="Print Xiaomi CURRENT_ANTI_VER if present")
    p_arb.add_argument("--raw-rom-dir", type=Path, required=True)

    args = parser.parse_args(list(argv) if argv is not None else None)

    if args.cmd == "gen-erofs-meta":
        n_ctx, srcs = merge_file_contexts(args.extracted_root, args.part, args.file_contexts)
        n_fs = generate_fs_config(args.part, args.extracted_root / args.part, args.fs_config)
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

    return 1


if __name__ == "__main__":
    sys.exit(main())
