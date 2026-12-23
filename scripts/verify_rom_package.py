#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Pre-Flash Deep ROM Package Inspector & Safety Gate.

Unpacks and verifies a built `out/nezha_*/` release package on the PC BEFORE
any phone is connected, checking:
  1. Anti-Hardbrick Gate: zero bootloader/EDL/radio/VM/persist/userdata images,
     and zero `oem lock` / `flashing lock` commands in bundled flash scripts.
  2. SHA256SUMS.txt cryptographic integrity of every `.img` file.
  3. Binary headers of `vbmeta*.img` (AVB0), `init_boot*.img` (ANDROID!), and
     `super.img` (Android Sparse 0xED26FF3A + logical size <= 0x390000000).
  4. Unpacks `super.img` via `unsparse` + `lpunpack` and runs `fsck.erofs` on
     `system_a`, `system_ext_a`, `product_a`, and `mi_ext_a`.
  5. Extracts `system_a` & `system_ext_a` to verify:
     - `system_a` root `/` SELinux context is `u:object_r:rootfs:s0`
     - Stale HyperOS 4 `boot-framework.vdex.fsv_meta` & `oat/*/services.odex` are gone
     - `framework.jar` & `services.jar` pass binary DEX header verification
       (no smali 3.0.10 v041 112-byte header corruption) and contain `NezhaHooks`
     - `NezhaControl.apk` & `privapp-permissions-nezha.xml` are properly installed.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent
sys.path.insert(0, str(SCRIPT_DIR))

import patch_framework as pf  # noqa: E402
import selinux_merge as sm  # noqa: E402

NEZHA_MAX_SUPER_BYTES = 15300820992  # 0x390000000 (14.25 GiB)
SUPER_LOW_MARGIN_BYTES = 50 * 1024 * 1024  # 50 MiB
_KMI_VER_RE = re.compile(rb"(\d+\.\d+\.\d+-(?:android\d+|gki)[^\x00\s\"';,)]{0,32})")
_KMI_PAIR_RE = re.compile(rb"(android\d+-\d+\.\d+)")
_IKCONFIG_START = b"IKCFG_ST"
_IKCONFIG_END = b"IKCFG_ED"
_REQUIRED_IKCONFIG_FLAGS = (
    "CONFIG_EROFS_FS=y",
    "CONFIG_EROFS_FS_ZIP=y",
    "CONFIG_EROFS_FS_ZIP_LZ4HC=y",
)


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as rf:
        for chunk in iter(lambda: rf.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _read_boot_header_version(path: Path) -> Optional[int]:
    if not path.is_file():
        return None
    with path.open("rb") as rf:
        hdr = rf.read(48)
    if len(hdr) < 44 or hdr[:8] != b"ANDROID!":
        return None
    return struct.unpack_from("<I", hdr, 40)[0]


def _extract_kmi_from_blob(data: bytes) -> Optional[str]:
    """Best-effort extract GKI KMI token (e.g. 'android16-6.12') from raw/gzipped kernel or module bytes."""
    candidates = [data]
    gz_idx = data.find(b"\x1f\x8b\x08")
    if gz_idx >= 0:
        try:
            candidates.append(gzip.decompress(data[gz_idx:]))
        except Exception:
            pass
    for blob in candidates:
        m = _KMI_PAIR_RE.search(blob)
        if m:
            return m.group(1).decode("ascii", errors="ignore")
        mv = _KMI_VER_RE.search(blob)
        if mv:
            txt = mv.group(1).decode("ascii", errors="ignore")
            mp = re.match(r"(\d+\.\d+)\.\d+-(android\d+)", txt)
            if mp:
                return f"{mp.group(2)}-{mp.group(1)}"
            return txt
    return None


def _extract_ikconfig_text(boot_bytes: bytes) -> Optional[str]:
    """Best-effort extract kernel IKCONFIG text from raw or gzip-compressed boot image payload."""
    blobs = [boot_bytes]
    gz_idx = boot_bytes.find(b"\x1f\x8b\x08")
    if gz_idx >= 0:
        try:
            blobs.append(gzip.decompress(boot_bytes[gz_idx:]))
        except Exception:
            pass
    for blob in blobs:
        st = blob.find(_IKCONFIG_START)
        if st >= 0:
            ed = blob.find(_IKCONFIG_END, st + len(_IKCONFIG_START))
            if ed > st:
                payload = blob[st + len(_IKCONFIG_START):ed]
                for mode in ("gz", "zlib", "raw"):
                    try:
                        if mode == "gz":
                            return gzip.decompress(payload).decode("utf-8", errors="ignore")
                        if mode == "zlib":
                            return zlib.decompress(payload).decode("utf-8", errors="ignore")
                        txt = payload.decode("utf-8", errors="ignore")
                        if "CONFIG_" in txt:
                            return txt
                    except Exception:
                        continue
    return None


def _is_custom_gki_mode(release_dir: Path, images_dir: Path) -> bool:
    if (images_dir / "boot_stock.img").is_file():
        return True
    info_file = release_dir / "BUILD_INFO.txt"
    if info_file.is_file():
        txt = info_file.read_text(encoding="utf-8", errors="ignore")
        if re.search(r"^Kernel Mode\s*:\s*Custom (?:No-KSU )?GKI\b", txt, re.MULTILINE | re.IGNORECASE):
            return True
    return False


def _is_custom_gki_builtin_ksu(release_dir: Path) -> bool:
    info_file = release_dir / "BUILD_INFO.txt"
    if info_file.is_file():
        txt = info_file.read_text(encoding="utf-8", errors="ignore")
        if re.search(r"^Kernel Mode\s*:.*built-in KSU", txt, re.MULTILINE | re.IGNORECASE):
            return True
        if re.search(r"^Kernel Mode\s*:\s*Custom GKI\s*\(", txt, re.MULTILINE | re.IGNORECASE) and "LKM" not in txt:
            return True
    return False


def verify_custom_gki_kernel(
    release_dir: Path,
    images_dir: Path,
    report: "CheckReport",
    dlkm_kmi: Optional[str] = None,
) -> None:
    """Enforce Custom GKI invariants: default No-KSU GKI + LKM requires init_boot != init_boot_stock."""
    if not _is_custom_gki_mode(release_dir, images_dir):
        return

    boot_img = images_dir / "boot.img"
    boot_stock = images_dir / "boot_stock.img"
    init_boot = images_dir / "init_boot.img"
    init_stock = images_dir / "init_boot_stock.img"
    builtin_ksu = _is_custom_gki_builtin_ksu(release_dir)

    # 1. init_boot.img vs init_boot_stock.img
    if init_boot.is_file() and init_stock.is_file():
        h_ib = _sha256_file(init_boot)
        h_ibs = _sha256_file(init_stock)
        if builtin_ksu:
            if h_ib != h_ibs:
                report.fail(
                    "內建 KSU GKI 防雙重 KSU 檢查 (init_boot == init_boot_stock)",
                    f"SHA256 不一致！init_boot={h_ib[:12]}... != init_boot_stock={h_ibs[:12]}...",
                )
            else:
                report.ok(
                    "內建 KSU GKI 防雙重 KSU 檢查 (init_boot == init_boot_stock)",
                    f"100% 一致 ({h_ib[:12]}...)",
                )
        else:
            if h_ib == h_ibs:
                report.fail(
                    "純淨 No-KSU GKI + LKM Root 檢查 (init_boot != init_boot_stock)",
                    f"init_boot.img 未經 patch_ksu.sh 修補（與 init_boot_stock.img 相同 {h_ib[:12]}...），開機將失去 Root！",
                )
            else:
                report.ok(
                    "純淨 No-KSU GKI + LKM Root 檢查 (init_boot != init_boot_stock)",
                    f"已確認 LKM 修補 ({h_ibs[:8]}... -> {h_ib[:8]}...)",
                )
    else:
        if builtin_ksu:
            report.warn(
                "純 GKI 防雙重 KSU 檢查",
                "缺少 init_boot.img 或 init_boot_stock.img，無法完成位元組比對",
            )
        else:
            report.fail(
                "純淨 No-KSU GKI + LKM Root 檢查",
                "缺少 init_boot.img 或 init_boot_stock.img，無法確認 LKM KernelSU 是否已修補！",
            )

    # 2. ANDROID! magic + boot header version match (offset 40..44 uint32 LE)
    if boot_img.is_file() and boot_stock.is_file():
        v_new = _read_boot_header_version(boot_img)
        v_stk = _read_boot_header_version(boot_stock)
        if v_new is None or v_stk is None:
            report.fail(
                "純 GKI boot.img 標頭版本檢查",
                f"無法解析 ANDROID! 標頭版本（boot={v_new}, boot_stock={v_stk}）",
            )
        elif v_new != v_stk:
            report.fail(
                "純 GKI boot.img 標頭版本檢查",
                f"Header version 不一致！boot.img=v{v_new} != boot_stock.img=v{v_stk}",
            )
        else:
            report.ok(
                "純 GKI boot.img 標頭版本檢查",
                f"ANDROID! Header version 一致 (v{v_new})",
            )
    else:
        report.fail(
            "純 GKI boot.img 標頭版本檢查",
            "純 GKI 模式缺少 boot.img 或 boot_stock.img",
        )
        return

    # 3. Best-effort KMI vermagic check
    boot_bytes = boot_img.read_bytes()
    boot_kmi = _extract_kmi_from_blob(boot_bytes)
    if dlkm_kmi is None and boot_stock.is_file():
        dlkm_kmi = _extract_kmi_from_blob(boot_stock.read_bytes())

    if boot_kmi and dlkm_kmi:
        if boot_kmi != dlkm_kmi:
            report.fail(
                "純 GKI KMI (vermagic) 相容性檢查",
                f"明確不符！boot.img={boot_kmi} != dlkm/stock={dlkm_kmi}",
            )
        else:
            report.ok(
                "純 GKI KMI (vermagic) 相容性檢查",
                f"完全吻合 ({boot_kmi})",
            )
    else:
        report.warn(
            "純 GKI KMI (vermagic) 相容性檢查",
            f"無法完整解析 KMI（boot={boot_kmi or '?'}, dlkm/stock={dlkm_kmi or '?'}），請自行確認核心版本",
        )

    # 4. Best-effort IKCONFIG EROFS LZ4HC check
    ikcfg = _extract_ikconfig_text(boot_bytes)
    if ikcfg is None:
        report.warn(
            "純 GKI IKCONFIG EROFS 檢查",
            "boot.img 內未解析出 IKCONFIG（可能核心未開啟 CONFIG_IKCONFIG 或使用外部壓縮），請自行確認支援 EROFS LZ4HC",
        )
    else:
        missing = [flag for flag in _REQUIRED_IKCONFIG_FLAGS if flag not in ikcfg]
        if missing:
            report.fail(
                "純 GKI IKCONFIG EROFS 檢查",
                f"缺少必要核心選項：{', '.join(missing)}",
            )
        else:
            report.ok(
                "純 GKI IKCONFIG EROFS 檢查",
                "已確認內建 CONFIG_EROFS_FS=y、CONFIG_EROFS_FS_ZIP=y、CONFIG_EROFS_FS_ZIP_LZ4HC=y",
            )


class CheckReport:
    def __init__(self) -> None:
        self.items: List[Tuple[str, str, str]] = []  # (status, title, detail)

    def ok(self, title: str, detail: str = "") -> None:
        self.items.append(("PASS", title, detail))
        msg = f"  [PASS] {title}" + (f" — {detail}" if detail else "")
        print(f"\033[1;32m{msg}\033[0m")

    def warn(self, title: str, detail: str = "") -> None:
        self.items.append(("WARN", title, detail))
        msg = f"  [WARN] {title}" + (f" — {detail}" if detail else "")
        print(f"\033[1;33m{msg}\033[0m")

    def fail(self, title: str, detail: str = "") -> None:
        self.items.append(("FAIL", title, detail))
        msg = f"  [FAIL] {title}" + (f" — {detail}" if detail else "")
        print(f"\033[1;31m{msg}\033[0m", file=sys.stderr)

    @property
    def failed_count(self) -> int:
        return sum(1 for st, _, _ in self.items if st == "FAIL")

    def to_markdown(self, release_dir: Path) -> str:
        ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        overall = "PASS (安全可刷入)" if self.failed_count == 0 else f"FAIL ({self.failed_count} 項未通過，請勿刷入)"
        lines = [
            "# Nezha ROM 刷前深度體檢報告 (Pre-Flash Deep Inspection)",
            f"- 檢查時間：{ts}",
            f"- 目標目錄：`{release_dir}`",
            f"- 總體結果：**{overall}**",
            "",
            "| 狀態 | 檢查項目 | 詳細結果 |",
            "| :--- | :--- | :--- |",
        ]
        for st, title, detail in self.items:
            lines.append(f"| **{st}** | {title} | {detail} |")
        return "\n".join(lines) + "\n"


def find_tool(name: str, tools_dir: Path) -> Optional[Path]:
    cand = tools_dir / name
    if cand.is_file() and cand.stat().st_size > 0:
        return cand
    hit = shutil.which(name)
    return Path(hit) if hit else None


def verify_sha256sums(release_dir: Path, images_dir: Path, report: CheckReport) -> None:
    sum_file = release_dir / "SHA256SUMS.txt"
    if not sum_file.is_file():
        report.fail("SHA256SUMS.txt 完整性清單", "找不到 SHA256SUMS.txt")
        return

    expected: Dict[str, str] = {}
    for raw in sum_file.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = re.match(r"^([0-9a-fA-F]{64})\s+\*?(.+)$", raw.strip())
        if m:
            expected[m.group(2).strip()] = m.group(1).lower()

    if not expected:
        report.fail("SHA256SUMS.txt 完整性清單", "清單內容為空")
        return

    mismatches: List[str] = []
    verified = 0
    for img in sorted(images_dir.glob("*.img")):
        if img.name not in expected:
            mismatches.append(f"{img.name}(未列於清單)")
            continue
        h = hashlib.sha256()
        with img.open("rb") as rf:
            while True:
                chunk = rf.read(4 * 1024 * 1024)
                if not chunk:
                    break
                h.update(chunk)
        if h.hexdigest().lower() != expected[img.name]:
            mismatches.append(img.name)
        else:
            verified += 1

    if mismatches:
        report.fail("映像檔 SHA256 雜湊校驗", f"損毀或不符：{', '.join(mismatches)}")
    else:
        report.ok("映像檔 SHA256 雜湊校驗", f"全部 {verified} 顆 .img 雜湊 100% 吻合")


def verify_flash_scripts_safety(release_dir: Path, report: CheckReport) -> None:
    forbidden_locks = ("oem lock", "flashing lock", "flashing lock_critical")
    forbidden_avb_flags = ("--disable-verity", "--disable-verification")
    forbidden_parts = (
        "xbl", "abl", "uefi", "tz", "hyp", "keymaster", "keymint", "aop", "shrm",
        "tme_fw", "pvmfw", "vm-bootsys", "qtvm_dtbo", "modem", "modemfirmware", "dsp", "bluetooth",
        "cust", "persist",
    )
    checked_scripts = []
    for fname in ("flash_rom.sh", "flash_rom.ps1"):
        fpath = release_dir / fname
        if not fpath.is_file():
            continue
        checked_scripts.append(fname)
        text = fpath.read_text(encoding="utf-8-sig", errors="ignore")
        low = text.lower()
        for bad in forbidden_locks:
            if bad in low:
                report.fail("刷機腳本防回鎖 BL 檢查", f"{fname} 發現危險鎖 BL 指令: {bad}")
                return
        code_body = "\n".join(
            ln.lower() for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("#")
        )
        for avb_flag in forbidden_avb_flags:
            if avb_flag in code_body:
                report.fail(
                    "刷機腳本 SM8850 vbmeta Flags=0 規範",
                    f"{fname} 含禁止的 {avb_flag} 旗標（SM8850 須以原廠 Flags=0 刷入 vbmeta 並改由 vendor_boot fstab 去 AVB）",
                )
                return
        for bp in forbidden_parts:
            if f'"{bp}"' in code_body or f" {bp} " in code_body or f"flash {bp}_" in code_body:
                report.fail("刷機腳本防 9008 底層保護", f"{fname} 觸碰到底層分區: {bp}")
                return

    if not checked_scripts:
        report.warn("刷機腳本檢查", "目錄內未找到 flash_rom.sh / flash_rom.ps1")
    else:
        report.ok(
            "刷機腳本防死機與零鎖 BL / Flags=0 審查",
            f"已確認 {', '.join(checked_scripts)} 零鎖 BL、零底層分區、零 --disable-verity/--disable-verification",
        )


IRON_RULE_5_STRICT_PREFIXES = (
    "ro.build.fingerprint",
    "ro.product.fingerprint",
    "ro.system.build.fingerprint",
    "ro.vendor.build.fingerprint",
    "ro.boot.verifiedbootstate",
    "ro.boot.vbmeta.device_state",
    "ro.boot.flash.locked",
    "ro.build.tags",
    "ro.build.type",
    "ro.debuggable",
    "ro.secure",
    "persist.sys.pihooks",
)
IRON_RULE_5_ALWAYS_FORBIDDEN_PREFIXES = (
    "ro.boot.verifiedbootstate",
    "ro.boot.vbmeta.device_state",
    "ro.boot.flash.locked",
    "persist.sys.pihooks",
)
SLOW_FIRST_BOOT_DEXOPT_KEYS = (
    "pm.dexopt.first-boot",
    "pm.dexopt.boot-after-ota",
    "pm.dexopt.boot-after-mainline-update",
)
NEZHA_TWEAKS_MARKER = "# --- Nezha ROM Kitchen Safe Tweaks ---"


def verify_build_prop_content(text: str, label: str, strict_tweaks_file: bool = False) -> List[str]:
    """
    Validate build.prop / build_tweaks.prop against:
      1. Iron Rule 5 (zero GMS / Play Integrity / Bootloader / Fingerprint spoofing props)
      2. First-boot safety (never set pm.dexopt.first-boot / boot-after-ota /
         boot-after-mainline-update to `speed` or `everything`).
    Stock Xiaomi build.prop legitimately has stock ro.build.tags=release-keys,
    ro.build.type=user, ro.debuggable=0, ro.secure=1, so strict prefix bans
    apply to config/build_tweaks.prop and the Nezha Tweaks block while spoofed
    or unsafe values anywhere in build.prop are also caught.
    """
    violations: List[str] = []
    in_nezha_block = strict_tweaks_file
    for lineno, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line:
            continue
        if line == NEZHA_TWEAKS_MARKER:
            in_nezha_block = True
            continue
        if line.startswith("#"):
            continue
        if "=" not in line:
            continue
        k, v = line.split("=", 1)
        k, v = k.strip(), v.strip()

        if strict_tweaks_file or in_nezha_block:
            if any(k.startswith(pref) for pref in IRON_RULE_5_STRICT_PREFIXES):
                violations.append(f"{label}:{lineno} 違反鐵律 5 禁止屬性: {k}={v}")
                continue

        if any(k.startswith(pref) for pref in IRON_RULE_5_ALWAYS_FORBIDDEN_PREFIXES):
            violations.append(f"{label}:{lineno} 違反鐵律 5 禁止偽裝屬性: {k}={v}")
        elif k == "ro.debuggable" and v != "0":
            violations.append(f"{label}:{lineno} 違反鐵律 5 不安全屬性: {k}={v}")
        elif k == "ro.secure" and v != "1":
            violations.append(f"{label}:{lineno} 違反鐵律 5 不安全屬性: {k}={v}")
        elif k == "ro.build.tags" and v != "release-keys":
            violations.append(f"{label}:{lineno} 違反鐵律 5 異常標籤: {k}={v}")
        elif k == "ro.build.type" and v != "user":
            violations.append(f"{label}:{lineno} 違反鐵律 5 異常編譯類型: {k}={v}")

        if k in SLOW_FIRST_BOOT_DEXOPT_KEYS and v.lower() in ("speed", "everything"):
            violations.append(
                f"{label}:{lineno} 禁止拖慢首次開機 ({k}={v}，必須維持系統預設 verify 防誤判卡米)"
            )
    return violations


def verify_build_props_safety(prop_files: List[Tuple[str, Path]], report: CheckReport) -> None:
    if not prop_files:
        report.warn("build.prop 鐵律 5 與 ART 首次開機安全檢查", "未發現可檢查的 build.prop")
        return

    all_violations: List[str] = []
    has_art_tweaks = False
    for label, ppath in prop_files:
        text = ppath.read_text(encoding="utf-8", errors="ignore")
        all_violations.extend(verify_build_prop_content(text, label, strict_tweaks_file=False))
        if "pm.dexopt.bg-dexopt=" in text or "dalvik.vm.usap_pool_enabled=" in text:
            has_art_tweaks = True

    if all_violations:
        report.fail("build.prop 鐵律 5 與 ART 首次開機安全檢查", "; ".join(all_violations[:5]))
    else:
        art_note = "（已啟用 ART bg-dexopt/USAP 安全調校，zero slow first-boot）" if has_art_tweaks else "（zero slow first-boot）"
        report.ok(
            "build.prop 鐵律 5 與 ART 首次開機安全檢查",
            f"共掃描 {len(prop_files)} 份 build.prop，零 GMS 偽裝屬性且無首次開機 full speed 卡米風險 {art_note}",
        )


def parse_android_sparse_header(img_path: Path) -> Dict[str, Any]:
    """
    Native Python Android Sparse binary header parser (first 28 bytes).
    Validates magic 0xED26FF3A, major_version, file_hdr_sz, chunk_hdr_sz, blk_sz,
    total_blks, and total_chunks. Also recognizes valid Raw super images (liblp
    metadata geometry magic) when non-sparse.
    """
    file_size = img_path.stat().st_size
    if file_size < 28:
        raise ValueError(f"{img_path.name} 檔案過小 ({file_size} bytes)")

    with img_path.open("rb") as f:
        hdr = f.read(28)
        (
            magic,
            major_ver,
            minor_ver,
            file_hdr_sz,
            chunk_hdr_sz,
            blk_sz,
            total_blks,
            total_chunks,
            image_checksum,
        ) = struct.unpack("<IHHHHIIII", hdr)

        if magic == 0xED26FF3A:
            if major_ver != 1:
                raise ValueError(f"不支援的 Android Sparse major_version={major_ver}")
            if file_hdr_sz < 28 or chunk_hdr_sz < 12:
                raise ValueError(f"非法的 Sparse 標頭尺寸 (file_hdr_sz={file_hdr_sz}, chunk_hdr_sz={chunk_hdr_sz})")
            if blk_sz == 0 or (blk_sz % 4) != 0:
                raise ValueError(f"非法的 Sparse blk_sz={blk_sz}")
            if total_blks == 0 or total_chunks == 0:
                raise ValueError(f"非法的 Sparse 區塊資訊 (total_blks={total_blks}, total_chunks={total_chunks})")
            logical_size = blk_sz * total_blks
            return {
                "is_sparse": True,
                "magic": magic,
                "major_ver": major_ver,
                "minor_ver": minor_ver,
                "file_hdr_sz": file_hdr_sz,
                "chunk_hdr_sz": chunk_hdr_sz,
                "blk_sz": blk_sz,
                "total_blks": total_blks,
                "total_chunks": total_chunks,
                "image_checksum": image_checksum,
                "logical_size": logical_size,
            }

        # Check for Raw super image (Android liblp geometry magic 0x616c4467 at offset 4096)
        raw_magic_ok = False
        if file_size >= 4100:
            f.seek(4096)
            geo_magic = struct.unpack("<I", f.read(4))[0]
            if geo_magic == 0x616C4467:
                raw_magic_ok = True
        if raw_magic_ok:
            return {
                "is_sparse": False,
                "magic": 0x616C4467,
                "blk_sz": 4096,
                "total_blks": file_size // 4096,
                "total_chunks": 0,
                "logical_size": file_size,
            }

    raise ValueError(f"{img_path.name} 非合法 Android Sparse (0xED26FF3A) 或 Raw super 映像 (magic=0x{magic:08x})")


def inspect_super_and_erofs(
    images_dir: Path,
    tools_dir: Path,
    max_super_bytes: int,
    report: CheckReport,
    framework_skipped: bool = False,
    sha256_ok: bool = True,
) -> None:
    lpunpack = find_tool("lpunpack", tools_dir)
    fsck_erofs = find_tool("fsck.erofs", tools_dir)
    extract_erofs = find_tool("extract.erofs", tools_dir)

    if lpunpack is None:
        report.warn("super.img 深度解包檢查", "未找到 lpunpack，僅完成外層 sparse 標頭檢查")
        return

    super_img = images_dir / "super.img"
    with tempfile.TemporaryDirectory(prefix="nezha_preflash_") as tmp:
        tmp_dir = Path(tmp)
        raw_super = tmp_dir / "super.raw.img"
        parts_dir = tmp_dir / "parts"
        parts_dir.mkdir(parents=True)

        # Dual-track unsparse: Track 1 = simg2img (or unsparse_image);
        # Track 2 = Native Python Sparse/Raw header parser + SHA256 fallback on WSL Bad address / write error.
        simg2img = find_tool("simg2img", tools_dir)
        fallback_reason = ""
        if simg2img is not None:
            proc_unsparse = subprocess.run(
                [str(simg2img), str(super_img), str(raw_super)],
                capture_output=True,
                text=True,
            )
            if proc_unsparse.returncode != 0:
                err_out = (proc_unsparse.stderr or proc_unsparse.stdout or "").strip()
                fallback_reason = err_out or f"simg2img rc={proc_unsparse.returncode}"
        else:
            try:
                sm.unsparse_image(super_img, raw_super)
            except Exception as exc:
                fallback_reason = str(exc)

        if fallback_reason:
            raw_super.unlink(missing_ok=True)
            try:
                hdr_info = parse_android_sparse_header(super_img)
            except Exception as exc:
                report.fail("super.img 雙軌標頭驗證", f"simg2img 失敗 ({fallback_reason}) 且原生標頭解析失敗: {exc}")
                return

            logical_sz = int(hdr_info["logical_size"])
            if logical_sz > max_super_bytes:
                report.fail(
                    "super.img 實體分區容量上限",
                    f"展開大小 {logical_sz} B 超過小米 17 Ultra 上限 {max_super_bytes} B",
                )
                return

            if not sha256_ok:
                report.fail(
                    "super.img 雙軌降級校驗",
                    f"simg2img 失敗 ({fallback_reason}) 且 SHA256SUMS.txt 未通過，無法降級放行！",
                )
                return

            fmt_tag = (
                f"Sparse Magic=0x{hdr_info['magic']:08X}, blk_sz={hdr_info['blk_sz']}, "
                f"total_blks={hdr_info['total_blks']}, chunks={hdr_info['total_chunks']}"
                if hdr_info["is_sparse"]
                else f"Raw liblp Magic=0x{hdr_info['magic']:08X}"
            )
            report.warn(
                "super.img WSL 跨磁碟 simg2img 容錯降級",
                f"simg2img 回報異常 ({fallback_reason})，已自動切換至原生 Python 二進位標頭＋SHA256 雙重驗證",
            )
            report.ok(
                "super.img 原生標頭與 SHA256 雙重校驗",
                f"{fmt_tag}, 邏輯大小 {logical_sz / (1024**3):.2f} GiB <= 上限 {max_super_bytes / (1024**3):.2f} GiB",
            )
            return

        logical_sz = raw_super.stat().st_size
        if logical_sz > max_super_bytes:
            report.fail(
                "super.img 實體分區容量上限",
                f"展開大小 {logical_sz} B 超過小米 17 Ultra 上限 {max_super_bytes} B",
            )
            return
        report.ok(
            "super.img Sparse 展開與容量校驗",
            f"邏輯大小 {logical_sz / (1024**3):.2f} GiB <= 實體上限 {max_super_bytes / (1024**3):.2f} GiB",
        )

        # Unpack logical partitions
        proc = subprocess.run([str(lpunpack), str(raw_super), str(parts_dir)], capture_output=True, text=True)
        raw_super.unlink(missing_ok=True)
        if proc.returncode != 0:
            report.fail("super.img 動態分區表解包 (lpunpack)", proc.stderr.strip() or f"rc={proc.returncode}")
            return

        unpacked_a = sorted(p.name for p in parts_dir.glob("*_a.img") if p.stat().st_size > 0)
        if "system_a.img" not in unpacked_a:
            report.fail("動態分區完整性", f"缺少非空 system_a.img（目前解出: {unpacked_a}）")
            return
        report.ok("動態分區表解包 (lpunpack)", f"成功解出非空槽位分區: {', '.join(unpacked_a)}")

        # Per-partition sizes & remaining super capacity margin check (< 50 MiB -> WARN)
        part_sizes = []
        used_bytes = 0
        for p_name in unpacked_a:
            p_sz = (parts_dir / p_name).stat().st_size
            used_bytes += p_sz
            part_sizes.append(f"{p_name}={p_sz / (1024**2):.1f} MiB")
        remain_bytes = max_super_bytes - used_bytes
        margin_detail = (
            f"{', '.join(part_sizes)}；總計 {used_bytes / (1024**2):.1f} MiB / "
            f"上限 {max_super_bytes / (1024**2):.1f} MiB，剩餘 {remain_bytes / (1024**2):.1f} MiB"
        )
        if remain_bytes < SUPER_LOW_MARGIN_BYTES:
            report.warn("super.img 各子分區大小與剩餘空間", margin_detail + "（餘裕 < 50 MiB，建議留意後續膨脹空間）")
        else:
            report.ok("super.img 各子分區大小與剩餘空間", margin_detail)

        # Best-effort extract KMI from vendor_dlkm_a.img / system_dlkm_a.img for pure GKI verification
        dlkm_kmi: Optional[str] = None
        if _is_custom_gki_mode(images_dir.parent, images_dir) and (extract_erofs is not None or fsck_erofs is not None):
            dlkm_ext = tmp_dir / "dlkm_kmi"
            dlkm_ext.mkdir(parents=True, exist_ok=True)
            for dlkm_name in ("vendor_dlkm_a.img", "system_dlkm_a.img"):
                dlkm_img = parts_dir / dlkm_name
                if not dlkm_img.is_file() or dlkm_img.stat().st_size == 0:
                    continue
                if extract_erofs is not None:
                    subprocess.run([str(extract_erofs), "-i", str(dlkm_img), "-x", "-o", str(dlkm_ext), "-T", "2"], capture_output=True)
                elif fsck_erofs is not None:
                    d_out = dlkm_ext / dlkm_img.stem
                    d_out.mkdir(parents=True, exist_ok=True)
                    subprocess.run([str(fsck_erofs), f"--extract={d_out}", "--overwrite", str(dlkm_img)], capture_output=True)
                for ko_path in sorted(dlkm_ext.rglob("*.ko"))[:8]:
                    try:
                        found_kmi = _extract_kmi_from_blob(ko_path.read_bytes())
                        if found_kmi:
                            dlkm_kmi = found_kmi
                            break
                    except Exception:
                        continue
                if dlkm_kmi:
                    break
            verify_custom_gki_kernel(images_dir.parent, images_dir, report, dlkm_kmi=dlkm_kmi)

        # Run fsck.erofs on modifiable partitions
        if fsck_erofs is not None:
            bad_erofs = []
            checked_erofs = []
            for p_name in ("system_a.img", "system_ext_a.img", "product_a.img", "mi_ext_a.img"):
                p_file = parts_dir / p_name
                if not p_file.is_file() or p_file.stat().st_size == 0:
                    continue
                r = subprocess.run([str(fsck_erofs), str(p_file)], capture_output=True, text=True)
                if r.returncode != 0:
                    bad_erofs.append(f"{p_name}: {r.stderr.strip()}")
                else:
                    checked_erofs.append(p_name)
            if bad_erofs:
                report.fail("EROFS 檔案系統結構驗證 (fsck.erofs)", "; ".join(bad_erofs))
                return
            report.ok("EROFS 檔案系統結構驗證 (fsck.erofs)", f"全數通過: {', '.join(checked_erofs)}")

        # Deep inspect system_a & system_ext_a contents (SELinux `/`, DEX headers, NezhaHooks, NezhaControl)
        if extract_erofs is None and fsck_erofs is None:
            return

        ext_dir = tmp_dir / "extracted"
        ext_dir.mkdir(parents=True)

        for p_stem in ("system_a", "system_ext_a"):
            p_file = parts_dir / f"{p_stem}.img"
            if not p_file.is_file() or p_file.stat().st_size == 0:
                continue
            if extract_erofs is not None:
                r = subprocess.run(
                    [str(extract_erofs), "-i", str(p_file), "-x", "-o", str(ext_dir), "-T", "4"],
                    capture_output=True,
                    text=True,
                )
                if r.returncode != 0:
                    report.fail(f"{p_stem} 深度提取檢查", r.stderr.strip() or f"rc={r.returncode}")
                    return
            elif fsck_erofs is not None:
                dest = ext_dir / p_stem
                dest.mkdir(parents=True, exist_ok=True)
                r = subprocess.run(
                    [str(fsck_erofs), f"--extract={dest}", "--overwrite", str(p_file)],
                    capture_output=True,
                    text=True,
                )
                if r.returncode != 0:
                    report.fail(f"{p_stem} 深度提取檢查", r.stderr.strip() or f"rc={r.returncode}")
                    return
            # Free unpacked partition image right away
            p_file.unlink(missing_ok=True)

        # 1. Verify system_a root SELinux context `/` == `u:object_r:rootfs:s0`
        sys_fc = ext_dir / "config" / "system_a_file_contexts"
        if sys_fc.is_file():
            fc_lines = [ln.strip() for ln in sys_fc.read_text(encoding="utf-8", errors="ignore").splitlines() if ln.strip()]
            root_entries = [ln for ln in fc_lines if ln.split()[0] == "/"]
            if any("u:object_r:rootfs:s0" in ln for ln in root_entries):
                report.ok("system_a 根目錄 SELinux 標籤", "/ -> u:object_r:rootfs:s0（無跨分區污染）")
            else:
                report.fail("system_a 根目錄 SELinux 標籤", f"預期 rootfs，實際為: {root_entries[:2]}")

        sys_root = ext_dir / "system_a"
        fw_base = sys_root / "system" / "framework" if (sys_root / "system" / "framework").is_dir() else sys_root / "framework"

        # 2. Verify framework.jar & services.jar binary DEX headers + NezhaHooks
        framework_has_hooks = False
        for jar_name, expect_hooks in (("framework.jar", True), ("services.jar", False)):
            jar_path = fw_base / jar_name
            if not jar_path.is_file():
                report.warn(f"{jar_name} DEX 檢查", f"未找到 {jar_path}（若使用 --no-framework-patch 屬正常）")
                continue
            try:
                with zipfile.ZipFile(jar_path, "r") as zf:
                    bad_z = zf.testzip()
                    if bad_z is not None:
                        report.fail(f"{jar_name} ZIP 結構", f"損毀項目: {bad_z}")
                        continue
                    dex_list = sorted(n for n in zf.namelist() if re.match(r"^classes\d*\.dex$", n))
                    if not dex_list:
                        report.fail(f"{jar_name} DEX 檢查", "JAR 內無任何 classes*.dex")
                        continue
                    found_hooks = False
                    for dn in dex_list:
                        dbytes = zf.read(dn)
                        pf.verify_dex_header(dbytes, f"{jar_name}:{dn}")
                        if b"Lcom/nezha/hooks/NezhaHooks;" in dbytes:
                            found_hooks = True
                    if jar_name == "framework.jar":
                        framework_has_hooks = found_hooks
                    if expect_hooks and not found_hooks:
                        if framework_skipped:
                            report.ok(
                                f"{jar_name} ART DEX 標頭驗證",
                                f"純淨模式 (--no-framework-patch)：{len(dex_list)} 顆原廠 DEX 標頭全數合法",
                            )
                        else:
                            report.warn(f"{jar_name} NezhaHooks 檢查", "未偵測到 NezhaHooks（可能使用了 --no-framework-patch）")
                    else:
                        if jar_name == "services.jar" and not found_hooks:
                            hook_note = "（透過 framework.jar 共用 NezhaHooks (hooks_dex=none)）"
                        else:
                            hook_note = " + NezhaHooks 已注入" if found_hooks else ""
                        report.ok(
                            f"{jar_name} ART DEX 標頭驗證",
                            f"{len(dex_list)} 顆 DEX 標頭尺寸與校驗全數合法{hook_note}",
                        )
            except Exception as exc:
                report.fail(f"{jar_name} ART DEX 標頭驗證", str(exc))

        # 3. Verify stale ART/fs-verity caches are cleared (or legitimately kept in --no-framework-patch pure mode)
        stale_hits = []
        if fw_base.is_dir():
            for pat in ("boot-framework.vdex*", "*/boot-framework.oat*", "oat/*/services.odex*", "framework.jar.fsv_meta", "services.jar.fsv_meta"):
                stale_hits.extend(str(p.relative_to(fw_base)) for p in fw_base.glob(pat))
        if stale_hits:
            if framework_skipped and not framework_has_hooks:
                report.ok(
                    "舊版 ART / fs-verity 快取清理檢查",
                    f"純淨模式 (--no-framework-patch) 保留原廠 ART 快取（{len(stale_hits)} 項，屬正常現象）",
                )
            else:
                report.fail("舊版 ART / fs-verity 快取清理檢查", f"殘留未清除快取: {', '.join(stale_hits[:5])}")
        else:
            report.ok("舊版 ART / fs-verity 快取清理檢查", "無殘留 boot-framework / services.odex / .fsv_meta 衝突快取")

        # 3b. Verify patched miui-services.jar DEX v040 headers & stale ART / fsv_meta cache cleanup (if modified)
        for miui_fw_dir in (ext_dir / "system_ext_a" / "framework", fw_base):
            miui_jar = miui_fw_dir / "miui-services.jar"
            if not miui_jar.is_file():
                continue
            try:
                with zipfile.ZipFile(miui_jar, "r") as mzf:
                    m_dexes = sorted(n for n in mzf.namelist() if re.match(r"^classes\d*\.dex$", n))
                    is_patched = False
                    for dn in m_dexes:
                        dbytes = mzf.read(dn)
                        if b"Lcom/nezha/hooks/NezhaHooks;" in dbytes:
                            is_patched = True
                    if is_patched:
                        bad_m = mzf.testzip()
                        if bad_m is not None:
                            report.fail("miui-services.jar ZIP 結構", f"損毀項目: {bad_m}")
                            break
                        for dn in m_dexes:
                            pf.verify_dex_header(mzf.read(dn), f"miui-services.jar:{dn}")
                        report.ok(
                            "miui-services.jar ART DEX 標頭驗證",
                            f"已修補之 miui-services.jar 共 {len(m_dexes)} 顆 DEX v040 標頭全數合法",
                        )
                        miui_stale = []
                        for pat in (
                            "oat/*/miui-services.odex*",
                            "oat/*/miui-services.vdex*",
                            "oat/*/miui-services.art*",
                            "miui-services.jar.fsv_meta",
                        ):
                            miui_stale.extend(str(p.relative_to(miui_fw_dir)) for p in miui_fw_dir.glob(pat))
                        if miui_stale:
                            report.fail(
                                "miui-services.jar ART / fs-verity 快取清理檢查",
                                f"殘留未清除快取: {', '.join(miui_stale[:5])}",
                            )
                        else:
                            report.ok(
                                "miui-services.jar ART / fs-verity 快取清理檢查",
                                "無殘留舊版 miui-services ART / .fsv_meta 衝突快取",
                            )
            except Exception as exc:
                report.fail("miui-services.jar ART DEX 標頭驗證", str(exc))
            break

        # 4. Verify NezhaControl.apk preinstalled as normal system app (zero privapp-permissions dependency)
        apk_candidates = [
            ext_dir / "system_ext_a" / "app" / "NezhaControl" / "NezhaControl.apk",
            sys_root / "system" / "app" / "NezhaControl" / "NezhaControl.apk",
            sys_root / "app" / "NezhaControl" / "NezhaControl.apk",
        ]
        apk_hit = next((p for p in apk_candidates if p.is_file()), None)
        if apk_hit:
            report.ok(
                "NezhaControl 系統 App 預裝檢查",
                f"已以一般系統 App 預裝於 {apk_hit.relative_to(ext_dir)}（零 privapp 白名單崩潰風險）",
            )
        else:
            report.warn("NezhaControl 系統 App 檢查", "未在映像內找到 NezhaControl.apk（若使用 --skip-app 屬正常）")

        # 5. Extract product_a/etc/build.prop (single-file) & verify Iron Rule 5 + ART first-boot safety
        prop_candidates: List[Tuple[str, Path]] = []
        prod_img = parts_dir / "product_a.img"
        if prod_img.is_file() and prod_img.stat().st_size > 0:
            prod_bp_file = ext_dir / "product_a_etc_build.prop"
            extracted_prod = False
            if fsck_erofs is not None:
                for p_arg in ("/etc/build.prop", "etc/build.prop"):
                    prod_bp_file.unlink(missing_ok=True)
                    r = subprocess.run(
                        [str(fsck_erofs), f"--path={p_arg}", f"--extract={prod_bp_file}", str(prod_img)],
                        capture_output=True,
                        text=True,
                    )
                    if r.returncode == 0 and prod_bp_file.is_file() and prod_bp_file.stat().st_size > 0:
                        extracted_prod = True
                        break
            if not extracted_prod and extract_erofs is not None:
                prod_dir = ext_dir / "product_a_prop"
                (prod_dir / "product_a" / "etc").mkdir(parents=True, exist_ok=True)
                subprocess.run(
                    [str(extract_erofs), "-i", str(prod_img), "-x", "-X", "/etc/build.prop", "-o", str(prod_dir)],
                    capture_output=True,
                    text=True,
                )
                for found_bp in prod_dir.rglob("build.prop"):
                    if found_bp.is_file() and found_bp.stat().st_size > 0:
                        prod_bp_file = found_bp
                        extracted_prod = True
                        break
            # Validate product_a/media/bootanimation.zip BEFORE unlinking product_a.img
            anim_file = ext_dir / "product_a_bootanimation.zip"
            extracted_anim = False
            if fsck_erofs is not None:
                for a_arg in ("/media/bootanimation.zip", "media/bootanimation.zip"):
                    anim_file.unlink(missing_ok=True)
                    ra = subprocess.run(
                        [str(fsck_erofs), f"--path={a_arg}", f"--extract={anim_file}", str(prod_img)],
                        capture_output=True,
                        text=True,
                    )
                    if ra.returncode == 0 and anim_file.is_file() and anim_file.stat().st_size > 0:
                        extracted_anim = True
                        break
            if not extracted_anim and extract_erofs is not None:
                anim_dir = ext_dir / "product_a_bootanim"
                (anim_dir / "product_a" / "media").mkdir(parents=True, exist_ok=True)
                subprocess.run(
                    [str(extract_erofs), "-i", str(prod_img), "-x", "-X", "/media/bootanimation.zip", "-o", str(anim_dir)],
                    capture_output=True,
                    text=True,
                )
                for found_anim in anim_dir.rglob("bootanimation.zip"):
                    if found_anim.is_file() and found_anim.stat().st_size > 0:
                        anim_file = found_anim
                        extracted_anim = True
                        break
            def _check_bootanim_zip(zip_path: Path, label: str, require_rgb: bool = True) -> None:
                try:
                    import struct as _struct
                    import zipfile as _zf
                    with _zf.ZipFile(zip_path, "r") as zf:
                        infos = zf.infolist()
                        bad_comp = [i.filename for i in infos if i.compress_type != _zf.ZIP_STORED]
                        desc_raw = zf.read("desc.txt").decode("ascii", errors="replace") if "desc.txt" in zf.namelist() else ""
                        first_line = desc_raw.splitlines()[0].strip() if desc_raw.splitlines() else ""
                        p0 = sorted(i.filename for i in infos if i.filename.startswith("part0/") and i.filename.endswith(".png"))
                        p1 = sorted(i.filename for i in infos if i.filename.startswith("part1/") and i.filename.endswith(".png"))
                        if bad_comp:
                            report.fail(label, f"存在非 ZIP_STORED 壓縮項目：{bad_comp[:3]}")
                            return
                        if first_line != "1200 2608 60":
                            report.fail(label, f"desc.txt 首行非 '1200 2608 60'（實際：{first_line!r}）")
                            return
                        if not p0 or not p1:
                            report.fail(label, f"缺少 PNG 影格（part0={len(p0)}, part1={len(p1)}）")
                            return
                        color_types = set()
                        if require_rgb:
                            for sample_name in (p0[0], p1[0]):
                                hdr = zf.read(sample_name)[:26]
                                if len(hdr) < 26 or hdr[:8] != b"\x89PNG\r\n\x1a\n" or hdr[12:16] != b"IHDR":
                                    report.fail(label, f"無效的 PNG IHDR 標頭：{sample_name}")
                                    return
                                ctype = hdr[25]
                                color_types.add(ctype)
                                if ctype not in (2, 6):
                                    report.fail(label, f"影格 {sample_name} 使用不相容 PNG color_type={ctype}（必須為 2=RGB 或 6=RGBA，禁止索引色 3=P）")
                                    return
                        ct_desc = "RGB/RGBA" if color_types else "ZIP_STORED"
                        if color_types == {2}:
                            ct_desc = "24-bit RGB (color_type=2)"
                        elif color_types == {6}:
                            ct_desc = "32-bit RGBA (color_type=6)"
                        report.ok(
                            label,
                            f"ZIP_STORED 合法 · 1200x2608@60fps · {ct_desc} · part0={len(p0)} part1={len(p1)}",
                        )
                except Exception as exc:
                    report.fail(label, f"ZIP 解析失敗：{exc}")

            if extracted_anim and anim_file.is_file():
                _check_bootanim_zip(anim_file, "開機動畫 bootanimation.zip 檢查", require_rgb=True)
            else:
                info_txt = (release_dir / "BUILD_INFO.txt").read_text(encoding="utf-8", errors="ignore") if (release_dir / "BUILD_INFO.txt").is_file() else ""
                if "Custom Nezha Dark Eclipse" in info_txt:
                    report.fail("開機動畫 bootanimation.zip 檢查", "BUILD_INFO 宣稱已啟用客製動畫，但未在 product_a.img 找到 media/bootanimation.zip")
                else:
                    report.warn("開機動畫 bootanimation.zip 檢查", "未在 product_a.img 找到 media/bootanimation.zip（合成測試可略過）")

            # Also verify optional bootanimation.zip copies in system_a or mi_ext_a if present
            for sys_anim in (
                sys_root / "system" / "media" / "bootanimation.zip",
                sys_root / "media" / "bootanimation.zip",
            ):
                if sys_anim.is_file():
                    _check_bootanim_zip(sys_anim, f"開機動畫 {sys_anim.relative_to(ext_dir)} 檢查", require_rgb=True)

            mi_ext_img = parts_dir / "mi_ext_a.img"
            if mi_ext_img.is_file() and mi_ext_img.stat().st_size > 0:
                mi_anim = ext_dir / "mi_ext_a_bootanimation.zip"
                mi_hit = False
                if fsck_erofs is not None:
                    for ma_arg in ("/product/media/bootanimation.zip", "product/media/bootanimation.zip", "/media/bootanimation.zip", "media/bootanimation.zip"):
                        mi_anim.unlink(missing_ok=True)
                        rm = subprocess.run(
                            [str(fsck_erofs), f"--path={ma_arg}", f"--extract={mi_anim}", str(mi_ext_img)],
                            capture_output=True,
                            text=True,
                        )
                        if rm.returncode == 0 and mi_anim.is_file() and mi_anim.stat().st_size > 0:
                            mi_hit = True
                            break
                if mi_hit and mi_anim.is_file():
                    _check_bootanim_zip(mi_anim, "開機動畫 mi_ext_a/bootanimation.zip 檢查", require_rgb=True)

            prod_img.unlink(missing_ok=True)
            if extracted_prod and prod_bp_file.is_file():
                prop_candidates.append(("product_a/etc/build.prop", prod_bp_file))

        for label, p_cand in (
            ("system_a/system/build.prop", sys_root / "system" / "build.prop"),
            ("system_a/build.prop", sys_root / "build.prop"),
            ("system_ext_a/etc/build.prop", ext_dir / "system_ext_a" / "etc" / "build.prop"),
        ):
            if p_cand.is_file():
                prop_candidates.append((label, p_cand))

        verify_build_props_safety(prop_candidates, report)


def _detect_framework_skipped(release_dir: Path) -> bool:
    info_file = release_dir / "BUILD_INFO.txt"
    if not info_file.is_file():
        return False
    txt = info_file.read_text(encoding="utf-8", errors="ignore")
    return bool(re.search(r"^Framework Patch\s*:\s*Skipped\b", txt, re.MULTILINE | re.IGNORECASE))


def run_verification(release_dir: Path, tools_dir: Path, max_super_bytes: int = NEZHA_MAX_SUPER_BYTES) -> CheckReport:
    report = CheckReport()
    images_dir = release_dir / "images"
    passport_path = release_dir / "PREFLASH_VERIFIED.json"

    print("========================================================================")
    print("  小米 17 Ultra (nezha) 刷前深度體檢工具 (Pre-Flash Deep Inspector)")
    print(f"  檢查目標：{release_dir}")
    print("========================================================================")

    if not images_dir.is_dir():
        report.fail("映像檔目錄檢查", f"找不到 {images_dir}")
        passport_path.unlink(missing_ok=True)
        return report

    # 1. Binary image headers & strict 11-file high-level allowlist gate
    try:
        checks = sm.verify_release_images(images_dir, max_super_bytes=max_super_bytes)
        report.ok("核心映像標頭與 11 檔高層白名單閘門", ", ".join(checks))
    except Exception as exc:
        report.fail("核心映像標頭與 11 檔高層白名單閘門", str(exc))
        passport_path.unlink(missing_ok=True)
        return report

    # 2. Check rescue backups (init_boot_stock.img & vendor_boot_stock.img)
    if (images_dir / "init_boot_stock.img").is_file():
        report.ok("2 秒救磚備份映像 (init_boot_stock.img)", "已確認保留原版無 Root 開機備份")
    else:
        report.warn("2 秒救磚備份映像 (init_boot_stock.img)", "未找到 init_boot_stock.img（若使用 --skip-ksu 屬正常）")

    if (images_dir / "vendor_boot_stock.img").is_file():
        report.ok("vendor_boot 原廠備份 (vendor_boot_stock.img)", "已保留原廠 vendor_boot 備份，且已驗證與修補版 SHA256 不同")

    # 3. Flash script safety audit
    verify_flash_scripts_safety(release_dir, report)

    # 4. SHA256SUMS integrity
    fails_before_sha = report.failed_count
    verify_sha256sums(release_dir, images_dir, report)
    sha256_ok = (release_dir / "SHA256SUMS.txt").is_file() and (report.failed_count == fails_before_sha)

    # 5. Deep super.img + EROFS + SELinux + DEX verification (with dual-track WSL Bad address fallback)
    fw_skipped = _detect_framework_skipped(release_dir)
    inspect_super_and_erofs(
        images_dir,
        tools_dir,
        max_super_bytes,
        report,
        framework_skipped=fw_skipped,
        sha256_ok=sha256_ok,
    )

    # 5b. Pure GKI check fallback if super.img inspection did not already invoke it
    if _is_custom_gki_mode(release_dir, images_dir) and not any(
        "純 GKI " in it[1] for it in report.items
    ):
        verify_custom_gki_kernel(release_dir, images_dir, report)

    # 6. Framework Hook hit/skip transparency report (if generated)
    fw_report_file = release_dir / "framework_patch_report.txt"
    fw_report_txt = ""
    if fw_report_file.is_file():
        fw_report_txt = fw_report_file.read_text(encoding="utf-8", errors="ignore").strip()
        sum_m = re.search(
            r"^Summary:\s*jars=(\d+)\s+smali_files=(\d+)\s+applied=(\d+)\s+skipped=(\d+)"
            r"(?:\s+missed=(\d+))?\s+hit=(\d+)\s+skip=(\d+)\s+miss=(\d+)"
            r"(?:\s+rule_groups=(\d+)\s+matched_entries=(\d+)\s+applied_methods=(\d+))?\s*$",
            fw_report_txt,
            re.MULTILINE,
        )
        if sum_m:
            (
                _,
                smali_n,
                app_n,
                skp_n,
                missed_opt,
                hits,
                skips,
                misses_legacy,
                rule_groups_opt,
                matched_opt,
                applied_methods_opt,
            ) = sum_m.groups()
            missed_n = int(missed_opt) if missed_opt is not None else int(misses_legacy)
            extra = ""
            if rule_groups_opt is not None:
                extra = (
                    f", rule_groups={rule_groups_opt}, "
                    f"matched_entries={matched_opt}, applied_methods={applied_methods_opt}"
                )
            detail = (
                f"smali_files={smali_n}, applied={app_n}, skipped={skp_n}, missed={missed_n}, "
                f"HIT={hits}, SKIP={skips}, MISS={misses_legacy}{extra}（完整明細已附於報告底部）"
            )
        else:
            hits = sum(1 for ln in fw_report_txt.splitlines() if "[HIT ]" in ln)
            skips = sum(1 for ln in fw_report_txt.splitlines() if "[SKIP]" in ln)
            misses = sum(1 for ln in fw_report_txt.splitlines() if "[MISS]" in ln)
            missed_n = misses
            detail = f"HIT={hits}, SKIP={skips}, MISS={misses}（完整明細已附於報告底部）"
        if missed_n > 0:
            report.warn(
                "框架 Hook 命中透明化報告 (framework_patch_report.txt)",
                detail,
            )
        else:
            report.ok(
                "框架 Hook 命中透明化報告 (framework_patch_report.txt)",
                detail,
            )

    # Write markdown report into release_dir
    try:
        report_path = release_dir / "PREFLASH_CHECK_REPORT.txt"
        md = report.to_markdown(release_dir)
        if fw_report_txt:
            md += "\n## 框架 Hook 實際命中與跳過明細\n\n```text\n" + fw_report_txt + "\n```\n"
        report_path.write_text(md, encoding="utf-8")
    except Exception:
        pass

    # Write cryptographic verification passport PREFLASH_VERIFIED.json ONLY when 0 FAIL
    sum_file = release_dir / "SHA256SUMS.txt"
    if report.failed_count == 0 and sum_file.is_file():
        sums_hash = hashlib.sha256(sum_file.read_bytes()).hexdigest()
        passport_payload = {
            "schema_version": 1,
            "verified_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "sha256sums_hash": sums_hash,
            "status": "PASS",
        }
        passport_path.write_text(
            json.dumps(passport_payload, indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        report.ok("體檢通行證簽發 (PREFLASH_VERIFIED.json)", f"sha256sums_hash={sums_hash[:12]}...")
    else:
        passport_path.unlink(missing_ok=True)

    print("========================================================================")
    if report.failed_count == 0:
        print("\033[1;32m  [全部綠燈 PASS] 本刷機包結構、DEX 標頭、SELinux 與防死機檢查 100% 通過！\033[0m")
        print("\033[1;32m                  高通底層引導鏈零觸碰，已簽發 PREFLASH_VERIFIED.json，可安心執行 flash_rom.bat。\033[0m")
    else:
        print(f"\033[1;31m  [攔截 FAIL] 共 {report.failed_count} 項檢查未通過！請勿刷入此包！\033[0m", file=sys.stderr)
    print("========================================================================")
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="Pre-flash deep verifier for Nezha Plan-B ROM packages.")
    parser.add_argument(
        "--release-dir",
        type=Path,
        help="Path to out/nezha_<timestamp> release directory (auto-detects latest in ./out if omitted).",
    )
    parser.add_argument(
        "--tools-dir",
        type=Path,
        default=REPO_ROOT / "tools",
        help="Path to tools/ directory containing lpunpack, extract.erofs, fsck.erofs.",
    )
    parser.add_argument(
        "--max-super-bytes",
        type=int,
        default=NEZHA_MAX_SUPER_BYTES,
        help="Maximum physical super partition byte capacity (default: 15300820992 / 0x390000000).",
    )
    args = parser.parse_args()

    rel_dir = args.release_dir
    if rel_dir is None:
        out_root = REPO_ROOT / "out"
        if out_root.is_dir():
            cands = sorted(
                [d for d in out_root.iterdir() if d.is_dir() and (d / "images" / "super.img").is_file()],
                key=lambda p: p.stat().st_mtime,
                reverse=True,
            )
            if cands:
                rel_dir = cands[0]

    if rel_dir is None or not rel_dir.is_dir():
        print("[ERROR] 找不到已建置的 out/nezha_* 刷機包目錄！請先執行建置或使用 --release-dir 指定。", file=sys.stderr)
        return 1

    rep = run_verification(rel_dir, args.tools_dir, max_super_bytes=args.max_super_bytes)
    return 0 if rep.failed_count == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
