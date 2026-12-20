#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Base ROM Diff Inspector (diff_base_rom.py).

Compares two base ROM sources (--old and --new, each either an extracted directory
or a .zip archive containing framework JARs, APK directories, and DLKM .ko modules):
  1. HOOK_RULES coverage across framework.jar / services.jar / miui-services.jar
     (Single Source of Truth imported from scripts/patch_framework.py).
  2. Debloat / preinstalled APK directory additions, removals, and moves/renames.
  3. vendor_dlkm / system_dlkm kernel module (.ko) vermagic / KMI differences.

Read-only tool: never modifies input ROMs or flashes any device.
"""

from __future__ import annotations

import argparse
import dataclasses
import re
import sys
import zipfile
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Sequence, Set, Tuple

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import patch_framework as pf  # noqa: E402

TARGET_JARS: Tuple[Tuple[str, str], ...] = (
    ("framework", "framework.jar"),
    ("services", "services.jar"),
    ("miui-services", "miui-services.jar"),
)

VERMAGIC_RE = re.compile(rb"vermagic=([0-9A-Za-z._+\- ]+)")
KMI_RE = re.compile(r"(android\d+-\d+\.\d+)")
GKI_VERMAGIC_RE = re.compile(r"\b(\d+\.\d+)\.\d+-(android\d+)")
DEX_ENTRY_RE = re.compile(r"^classes\d*\.dex$")
APK_DIR_HINT_RE = re.compile(r"(?:^|/)(app|priv-app|data-app|preinstall)/([^/]+)/[^/]+\.apk$", re.IGNORECASE)
KO_HINT_RE = re.compile(r"(vendor_dlkm|system_dlkm).*\.ko$", re.IGNORECASE)


@dataclasses.dataclass
class RomSnapshot:
    label: str
    # target_kind -> {rule_id: ("HIT"|"MISS", detail)}
    hook_status: Dict[str, Dict[str, Tuple[str, str]]] = dataclasses.field(default_factory=dict)
    # logical APK dir key (e.g. "product/priv-app/Velvet") -> apk filename
    apk_dirs: Dict[str, str] = dataclasses.field(default_factory=dict)
    # relative .ko path -> vermagic string
    ko_vermagic: Dict[str, str] = dataclasses.field(default_factory=dict)
    # present JAR paths
    found_jars: Dict[str, str] = dataclasses.field(default_factory=dict)


def _extract_vermagic(data: bytes) -> Optional[str]:
    m = VERMAGIC_RE.search(data)
    if not m:
        return None
    raw = m.group(1).split(b"\x00", 1)[0]
    text = raw.decode("ascii", errors="ignore").strip()
    return text or None


def _extract_kmi(vermagic: str) -> str:
    m = KMI_RE.search(vermagic)
    if m:
        return m.group(1)
    m2 = GKI_VERMAGIC_RE.search(vermagic)
    if m2:
        return f"{m2.group(2)}-{m2.group(1)}"
    return "unknown"


def _scan_jar_bytes_for_rules(target_kind: str, jar_bytes_or_path: bytes | Path) -> Dict[str, Tuple[str, str]]:
    """
    Evaluate all HOOK_RULES applicable to target_kind against all classes*.dex inside a JAR.
    Uses raw DEX byte marker + method token inspection so it works even without baksmali.
    """
    rules = pf.get_rules_for_target(target_kind)
    out: Dict[str, Tuple[str, str]] = {}

    dex_blobs: List[bytes] = []
    try:
        import io

        zf_src = io.BytesIO(jar_bytes_or_path) if isinstance(jar_bytes_or_path, bytes) else jar_bytes_or_path
        with zipfile.ZipFile(zf_src, "r") as zf:
            for name in sorted(zf.namelist()):
                if DEX_ENTRY_RE.match(Path(name).name):
                    dex_blobs.append(zf.read(name))
    except Exception as exc:
        for rule in rules:
            out[rule.rule_id] = ("MISS", f"unreadable jar: {exc}")
        return out

    combined = b"\x00".join(dex_blobs)
    # Build ASCII word tokens once for quick regex matching against method_pattern
    ascii_strings = {
        m.group(0).decode("ascii", errors="ignore")
        for m in re.finditer(rb"[A-Za-z0-9_$<>]{3,120}", combined)
    }

    for rule in rules:
        marker_hits = [mk.decode("ascii", errors="ignore") for mk in rule.dex_markers if mk in combined]
        if not marker_hits:
            out[rule.rule_id] = ("MISS", f"class/marker not found ({rule.target_class})")
            continue
        pat = re.compile(rule.method_pattern)
        method_hits = sorted(s for s in ascii_strings if pat.match(s))
        if method_hits:
            sample = ", ".join(method_hits[:3])
            out[rule.rule_id] = ("HIT", f"markers={marker_hits[0]} methods=[{sample}]")
        else:
            out[rule.rule_id] = ("MISS", f"marker found ({marker_hits[0]}) but method pattern unmatched")
    return out


def _normalize_apk_rel(path_str: str) -> Optional[Tuple[str, str]]:
    norm = path_str.replace("\\", "/").lstrip("/")
    m = APK_DIR_HINT_RE.search(norm)
    if m:
        # Include partition prefix if present (e.g. product/priv-app/Foo)
        apk_path = Path(norm)
        rel_dir = apk_path.parent.as_posix()
        return rel_dir, apk_path.name
    if norm.lower().endswith(".apk"):
        apk_path = Path(norm)
        return apk_path.parent.as_posix(), apk_path.name
    return None


def _scan_directory(src_dir: Path) -> RomSnapshot:
    snap = RomSnapshot(label=str(src_dir))
    jar_lookup = {jar_name: kind for kind, jar_name in TARGET_JARS}

    for p in sorted(src_dir.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(src_dir).as_posix()
        name = p.name

        if name in jar_lookup:
            kind = jar_lookup[name]
            # Prefer canonical framework path if multiple exist
            if kind not in snap.found_jars or "framework/" in rel:
                snap.found_jars[kind] = rel
                snap.hook_status[kind] = _scan_jar_bytes_for_rules(kind, p)

        elif name.lower().endswith(".apk"):
            parsed = _normalize_apk_rel(rel)
            if parsed is not None:
                apk_dir, apk_name = parsed
                snap.apk_dirs[apk_dir] = apk_name

        elif name.lower().endswith(".ko") and KO_HINT_RE.search(rel):
            try:
                vm = _extract_vermagic(p.read_bytes())
                snap.ko_vermagic[rel] = vm or "unknown"
            except Exception:
                snap.ko_vermagic[rel] = "unreadable"

    return snap


def _scan_zip(src_zip: Path) -> RomSnapshot:
    snap = RomSnapshot(label=str(src_zip))
    jar_lookup = {jar_name: kind for kind, jar_name in TARGET_JARS}

    with zipfile.ZipFile(src_zip, "r") as zf:
        for info in sorted(zf.infolist(), key=lambda i: i.filename):
            if info.is_dir():
                continue
            rel = info.filename.replace("\\", "/")
            name = Path(rel).name

            if name in jar_lookup:
                kind = jar_lookup[name]
                if kind not in snap.found_jars or "framework/" in rel:
                    snap.found_jars[kind] = rel
                    snap.hook_status[kind] = _scan_jar_bytes_for_rules(kind, zf.read(info.filename))

            elif name.lower().endswith(".apk"):
                parsed = _normalize_apk_rel(rel)
                if parsed is not None:
                    apk_dir, apk_name = parsed
                    snap.apk_dirs[apk_dir] = apk_name

            elif name.lower().endswith(".ko") and KO_HINT_RE.search(rel):
                try:
                    vm = _extract_vermagic(zf.read(info.filename))
                    snap.ko_vermagic[rel] = vm or "unknown"
                except Exception:
                    snap.ko_vermagic[rel] = "unreadable"

    return snap


def scan_rom_source(path: Path) -> RomSnapshot:
    if not path.exists():
        raise FileNotFoundError(f"ROM source not found: {path}")
    if path.is_dir():
        return _scan_directory(path)
    if path.is_file() and zipfile.is_zipfile(path):
        return _scan_zip(path)
    raise ValueError(
        f"Unsupported ROM source '{path}'. Provide an extracted ROM directory or a .zip archive."
    )


def format_diff_report(old_snap: RomSnapshot, new_snap: RomSnapshot) -> str:
    lines: List[str] = [
        "=== Nezha Base ROM Diff Report ===",
        f"OLD: {old_snap.label}",
        f"NEW: {new_snap.label}",
        f"Rules source: patch_framework.HOOK_RULES ({len(pf.HOOK_RULES)} rules)",
        "",
        "## 1. Framework Hook Signature Coverage",
    ]

    regressed = 0
    improved = 0
    unchanged = 0
    for kind, jar_name in TARGET_JARS:
        rules = pf.get_rules_for_target(kind)
        old_map = old_snap.hook_status.get(kind, {})
        new_map = new_snap.hook_status.get(kind, {})
        if not old_map and not new_map:
            lines.append(f"  [{kind}] {jar_name}: absent in both OLD and NEW")
            continue
        lines.append(f"  [{kind}] {jar_name} (old={old_snap.found_jars.get(kind, 'MISSING')}, new={new_snap.found_jars.get(kind, 'MISSING')})")
        for rule in rules:
            os_stat, os_det = old_map.get(rule.rule_id, ("ABSENT", "jar missing"))
            ns_stat, ns_det = new_map.get(rule.rule_id, ("ABSENT", "jar missing"))
            if os_stat == ns_stat:
                tag = "SAME"
                unchanged += 1
            elif os_stat == "HIT" and ns_stat != "HIT":
                tag = "REGR"
                regressed += 1
            elif os_stat != "HIT" and ns_stat == "HIT":
                tag = "GAIN"
                improved += 1
            else:
                tag = "DIFF"
            lines.append(f"    [{tag}] {rule.rule_id}: {os_stat} -> {ns_stat} | new={ns_det}")

    lines.append("")
    lines.append("## 2. APK Directory Changes (Debloat Impact)")
    old_dirs: Set[str] = set(old_snap.apk_dirs.keys())
    new_dirs: Set[str] = set(new_snap.apk_dirs.keys())
    removed_dirs = sorted(old_dirs - new_dirs)
    added_dirs = sorted(new_dirs - old_dirs)

    # Detect moved/renamed directories matching exact APK filename
    old_by_apk: Dict[str, List[str]] = {}
    for d in removed_dirs:
        old_by_apk.setdefault(old_snap.apk_dirs[d], []).append(d)
    new_by_apk: Dict[str, List[str]] = {}
    for d in added_dirs:
        new_by_apk.setdefault(new_snap.apk_dirs[d], []).append(d)

    moved_pairs: List[Tuple[str, str, str]] = []
    matched_old: Set[str] = set()
    matched_new: Set[str] = set()
    for apk_name in sorted(set(old_by_apk.keys()) & set(new_by_apk.keys())):
        for od, nd in zip(old_by_apk[apk_name], new_by_apk[apk_name]):
            moved_pairs.append((apk_name, od, nd))
            matched_old.add(od)
            matched_new.add(nd)

    pure_removed = [d for d in removed_dirs if d not in matched_old]
    pure_added = [d for d in added_dirs if d not in matched_new]

    for apk_name, od, nd in moved_pairs:
        lines.append(f"  [MOVED]   {apk_name}: {od} -> {nd}")
    for d in pure_removed:
        lines.append(f"  [REMOVED] {d}/{old_snap.apk_dirs[d]}")
    for d in pure_added:
        lines.append(f"  [ADDED]   {d}/{new_snap.apk_dirs[d]}")
    if not moved_pairs and not pure_removed and not pure_added:
        lines.append("  (No APK directory changes detected)")

    lines.append("")
    lines.append("## 3. Kernel Module (.ko) vermagic / KMI Check")
    old_kmis = {_extract_kmi(v) for v in old_snap.ko_vermagic.values() if _extract_kmi(v) != "unknown"}
    new_kmis = {_extract_kmi(v) for v in new_snap.ko_vermagic.values() if _extract_kmi(v) != "unknown"}
    all_kos = sorted(set(old_snap.ko_vermagic.keys()) | set(new_snap.ko_vermagic.keys()))
    ko_changed = 0
    if old_kmis or new_kmis:
        kmi_jump = " (KMI JUMP!)" if (old_kmis and new_kmis and old_kmis != new_kmis) else ""
        lines.append(f"  KMI Summary: old={sorted(old_kmis)} new={sorted(new_kmis)}{kmi_jump}")
    for ko in all_kos:
        ov = old_snap.ko_vermagic.get(ko, "MISSING")
        nv = new_snap.ko_vermagic.get(ko, "MISSING")
        if ov != nv:
            ko_changed += 1
            lines.append(f"  [KO_DIFF] {ko}: '{ov}' -> '{nv}'")
    if not all_kos:
        lines.append("  (No vendor_dlkm/system_dlkm .ko modules found)")
    elif ko_changed == 0:
        lines.append(f"  (All {len(all_kos)} .ko module vermagic strings match)")

    lines.append("")
    lines.append(
        f"Summary: hook_regressed={regressed} hook_improved={improved} hook_unchanged={unchanged} "
        f"apk_moved={len(moved_pairs)} apk_removed={len(pure_removed)} apk_added={len(pure_added)} "
        f"ko_changed={ko_changed}"
    )
    return "\n".join(lines) + "\n"


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Diff two nezha base ROM directories/zips for HOOK_RULES coverage, APK dirs, and DLKM KMI vermagic."
    )
    parser.add_argument("--old", type=Path, required=True, help="Old base ROM directory or .zip archive")
    parser.add_argument("--new", type=Path, required=True, help="New base ROM directory or .zip archive")
    parser.add_argument("--out", type=Path, help="Optional path to write diff report text file")
    parser.add_argument("--tools-dir", type=Path, help="Optional tools directory (reserved for extended inspection)")
    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)

    old_snap = scan_rom_source(args.old)
    new_snap = scan_rom_source(args.new)
    report = format_diff_report(old_snap, new_snap)

    if args.out is not None:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(report, encoding="utf-8")
        print(f"[diff] Wrote report: {args.out}")
    print(report, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())
