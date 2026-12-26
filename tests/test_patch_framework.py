#!/usr/bin/env python3
"""Unit tests for scripts/patch_framework.py, nezha_hooks.dex, and build_tweaks.prop."""

from __future__ import annotations

import subprocess
import sys
import zipfile
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "scripts"))

import patch_framework as pf  # noqa: E402


# ==============================================================================
# Fixtures: realistic Android 16 / HyperOS smali snippets
# ==============================================================================

WINDOW_STATE_SMALI = """\
.class Lcom/android/server/wm/WindowState;
.super Lcom/android/server/wm/WindowContainer;

.method public isSecureLocked()Z
    .locals 0

    .prologue
    iget-object v0, p0, Lcom/android/server/wm/WindowState;->mAttrs:Landroid/view/WindowManager$LayoutParams;
    const/4 v0, 0x1
    return v0
.end method
"""

WINDOW_STATE_REGISTERS_SMALI = """\
.class Lcom/android/server/wm/WindowState;
.super Lcom/android/server/wm/WindowContainer;

.method public isSecureLocked()Z
    .registers 1
    .annotation runtime Ljava/lang/Deprecated;
    .end annotation

    const/4 v0, 0x1
    return v0
.end method
"""

PM_UTILS_SMALI = """\
.class public final Lcom/android/server/pm/PackageManagerServiceUtils;
.super Ljava/lang/Object;

.method public static checkDowngrade(Lcom/android/server/pm/pkg/AndroidPackage;Landroid/content/pm/PackageInfoLite;)V
    .locals 2
    .param p0, "before"    # Lcom/android/server/pm/pkg/AndroidPackage;
    .param p1, "after"    # Landroid/content/pm/PackageInfoLite;
        .annotation build Landroid/annotation/NonNull;
        .end annotation
    .end param

    return-void
.end method

.method public static verifySignatures(Lcom/android/server/pm/PackageSetting;Lcom/android/server/pm/SharedUserSetting;Lcom/android/server/pm/PackageSetting;Landroid/content/pm/SigningDetails;ZZZ)Z
    .locals 3

    const/4 v0, 0x1
    return v0
.end method

.method public static compareSignatures([Landroid/content/pm/Signature;[Landroid/content/pm/Signature;)I
    .locals 1

    const/4 v0, -0x3
    return v0
.end method

.method public static compareSignaturesCompat(Lcom/android/server/pm/PackageSignatures;Lcom/android/server/pm/pkg/AndroidPackage;)I
    .locals 0

    const/4 v0, -0x3
    return v0
.end method

.method public static compareSignaturesRecover(Lcom/android/server/pm/PackageSignatures;Lcom/android/server/pm/pkg/AndroidPackage;)I
    .locals 1

    const/4 v0, -0x3
    return v0
.end method
"""

APK_SIG_VERIFIER_SMALI = """\
.class public Landroid/util/apk/ApkSignatureVerifier;
.super Ljava/lang/Object;

.method public static getMinimumSignatureSchemeVersionForTargetSdk(I)I
    .locals 0

    const/4 v0, 0x2
    return v0
.end method

.method public static verifySignatures(Landroid/content/pm/parsing/result/ParseInput;Ljava/lang/String;IZ)Landroid/content/pm/parsing/result/ParseResult;
    .locals 2

    const/4 v0, 0x0
    return-object v0
.end method

.method private static verifyV3Scheme(Landroid/content/pm/parsing/result/ParseInput;Ljava/lang/String;Z)Landroid/content/pm/parsing/result/ParseResult;
    .locals 1

    const/4 v0, 0x0
    return-object v0
.end method

.method private static verifyV1Scheme(Landroid/content/pm/parsing/result/ParseInput;Ljava/lang/String;Z)Landroid/content/pm/parsing/result/ParseResult;
    .locals 1

    const/4 v0, 0x0
    return-object v0
.end method
"""

SIGNING_DETAILS_SMALI = """\
.class public final Landroid/content/pm/SigningDetails;
.super Ljava/lang/Object;

.method public checkCapability(Landroid/content/pm/SigningDetails;I)Z
    .locals 0

    const/4 v0, 0x0
    return v0
.end method

.method public checkCapability(Ljava/lang/String;I)Z
    .locals 1

    const/4 v0, 0x0
    return v0
.end method

.method public checkCapabilityRecover(Landroid/content/pm/SigningDetails;I)Z
    .locals 1

    const/4 v0, 0x0
    return v0
.end method

.method public hasAncestorOrSelf(Landroid/content/pm/SigningDetails;)Z
    .locals 1

    const/4 v0, 0x0
    return v0
.end method

.method public signaturesMatchExactly(Landroid/content/pm/SigningDetails;)Z
    .locals 1

    const/4 v0, 0x0
    return v0
.end method

.method public abstract ignoredAbstractMethod()Z
.end method
"""


# ==============================================================================
# Smali Patch Tests
# ==============================================================================


def test_patch_window_state_locals_bump_and_idempotency():
    patched, applied, skipped = pf.patch_window_state_smali(WINDOW_STATE_SMALI)
    assert applied == ["isSecureLocked()Z"]
    assert skipped == []
    assert ".locals 1" in patched
    assert "getOwningPackage()Ljava/lang/String;" in patched
    assert "Lcom/nezha/hooks/NezhaHooks;->shouldBypassSecureFlag(Ljava/lang/String;)Z" in patched
    assert "const/4 v0, 0x0" in patched

    # Idempotency check
    patched2, applied2, skipped2 = pf.patch_window_state_smali(patched)
    assert applied2 == []
    assert skipped2 == ["isSecureLocked()Z"]
    assert patched2 == patched


def test_patch_window_state_registers_and_annotations():
    patched, applied, skipped = pf.patch_window_state_smali(WINDOW_STATE_REGISTERS_SMALI)
    assert applied == ["isSecureLocked()Z"]
    # Non-static 0-arg method needs 1 param reg (p0) + 1 local reg (v0) = 2
    assert ".registers 2" in patched
    # Hook must appear AFTER .end annotation
    assert patched.index(".end annotation") < patched.index("# NEZHA_HOOK:isSecureLocked")


def test_patch_pm_utils_all_methods():
    patched, applied, skipped = pf.patch_pm_utils_smali(PM_UTILS_SMALI)
    assert len(applied) == 5
    assert any(sig.startswith("checkDowngrade(") for sig in applied)
    assert any(sig.startswith("verifySignatures(") for sig in applied)
    assert any(sig.startswith("compareSignatures(") for sig in applied)
    assert any(sig.startswith("compareSignaturesCompat(") for sig in applied)
    assert any(sig.startswith("compareSignaturesRecover(") for sig in applied)

    # Ensure param annotation block stayed intact before injected hook
    assert patched.index(".end param") < patched.index("# NEZHA_HOOK:checkDowngrade")
    assert "Lcom/nezha/hooks/NezhaHooks;->isAllowDowngrade()Z" in patched
    assert "Lcom/nezha/hooks/NezhaHooks;->isDisableSigVerify()Z" in patched
    assert "Lcom/nezha/hooks/NezhaHooks;->isAllowSigMismatch()Z" in patched

    # Second run is a clean no-op
    patched2, applied2, skipped2 = pf.patch_pm_utils_smali(patched)
    assert applied2 == []
    assert len(skipped2) == 5
    assert patched2 == patched


def test_patch_apk_signature_verifier():
    patched, applied, skipped = pf.patch_apk_signature_verifier_smali(APK_SIG_VERIFIER_SMALI)
    assert "getMinimumSignatureSchemeVersionForTargetSdk(I)I" in applied
    assert any(sig.startswith("verifySignatures(") for sig in applied)
    assert any(sig.startswith("verifyV3Scheme(") for sig in applied)
    assert any(sig.startswith("verifyV1Scheme(") for sig in applied)

    # verifySignatures(ParseInput, String, int, boolean) -> static -> boolean is p3
    assert "const/16 p3, 0x0" in patched
    # verifyV3Scheme(ParseInput, String, boolean) -> static -> boolean is p2
    assert "const/16 p2, 0x0" in patched
    # getMinimumSignatureSchemeVersionForTargetSdk returns 1 when bypassed
    assert "const/4 v0, 0x1" in patched

    patched2, applied2, skipped2 = pf.patch_apk_signature_verifier_smali(patched)
    assert applied2 == []
    assert len(skipped2) == 4
    assert patched2 == patched


def test_find_last_boolean_param_register_wide_and_instance():
    # Static with wide J param: p0(L), p1-p2(J), p3(Z)
    assert pf.find_last_boolean_param_register("public static", "Ljava/lang/String;JZ") == "p3"
    # Instance method: p0(this), p1(I), p2-p3(D), p4(Z)
    assert pf.find_last_boolean_param_register("public", "IDZ") == "p4"
    # No boolean parameter
    assert pf.find_last_boolean_param_register("public static", "Ljava/lang/String;I") is None


def test_patch_signing_details():
    patched, applied, skipped = pf.patch_signing_details_smali(SIGNING_DETAILS_SMALI)
    assert len(applied) == 5
    assert "checkCapability(Landroid/content/pm/SigningDetails;I)Z" in applied
    assert "checkCapability(Ljava/lang/String;I)Z" in applied
    assert "checkCapabilityRecover(Landroid/content/pm/SigningDetails;I)Z" in applied
    assert "hasAncestorOrSelf(Landroid/content/pm/SigningDetails;)Z" in applied
    assert "signaturesMatchExactly(Landroid/content/pm/SigningDetails;)Z" in applied
    # Abstract method must never be touched
    assert "ignoredAbstractMethod()Z" not in applied
    assert patched.count("Lcom/nezha/hooks/NezhaHooks;->isAllowSigMismatch()Z") == 5

    patched2, applied2, skipped2 = pf.patch_signing_details_smali(patched)
    assert applied2 == []
    assert len(skipped2) == 5
    assert patched2 == patched


def test_single_line_param_followed_by_method_annotation():
    smali = """\
.class public final Landroid/content/pm/SigningDetails;
.super Ljava/lang/Object;

.method public checkCapability(Landroid/content/pm/SigningDetails;I)Z
    .locals 1
    .param p1, "other"    # Landroid/content/pm/SigningDetails;
    .annotation runtime Landroid/annotation/SystemApi;
    .end annotation

    .prologue
    .line 42
    const/4 v0, 0x0
    return v0
.end method
"""
    patched, applied, skipped = pf.patch_signing_details_smali(smali)
    assert applied == ["checkCapability(Landroid/content/pm/SigningDetails;I)Z"]
    assert patched.index(".end annotation") < patched.index("# NEZHA_HOOK:signingDetails")
    assert patched.index("# NEZHA_HOOK:signingDetails") < patched.index(".end method")


# ==============================================================================
# ART Cache Cleanup Tests
# ==============================================================================


def test_clean_art_caches(tmp_path: Path):
    fw_dir = tmp_path / "system" / "framework"
    (fw_dir / "oat" / "arm64").mkdir(parents=True)
    (fw_dir / "arm64").mkdir(parents=True)

    # Files that MUST be deleted
    to_delete = [
        fw_dir / "oat" / "arm64" / "services.odex",
        fw_dir / "oat" / "arm64" / "services.vdex",
        fw_dir / "oat" / "arm64" / "services.art",
        fw_dir / "arm64" / "boot-framework.oat",
        fw_dir / "arm64" / "boot-framework.vdex",
        fw_dir / "arm64" / "boot-framework.art",
        fw_dir / "services.jar.prof",
    ]
    # Files that MUST be kept
    to_keep = [
        fw_dir / "services.jar",
        fw_dir / "framework.jar",
        fw_dir / "arm64" / "boot-telephony-common.oat",
    ]
    for f in to_delete + to_keep:
        f.write_bytes(b"dummy")

    removed = pf.clean_art_caches(tmp_path)
    assert set(removed) == set(to_delete)
    for f in to_delete:
        assert not f.exists()
    for f in to_keep:
        assert f.exists()


# ==============================================================================
# Compiled nezha_hooks.dex & Config Safety Verification
# ==============================================================================


def test_compiled_nezha_hooks_dex_is_valid():
    dex_path = REPO_ROOT / "scripts" / "hooks" / "nezha_hooks.dex"
    assert dex_path.is_file(), "scripts/hooks/nezha_hooks.dex must be precompiled"
    raw = dex_path.read_bytes()
    assert raw[:4] == b"dex\n"
    assert b"Lcom/nezha/hooks/NezhaHooks;" in raw
    for symbol in (
        b"shouldBypassSecureFlag",
        b"isAllowDowngrade",
        b"isDisableSigVerify",
        b"isAllowSigMismatch",
        b"isUnlockFreeformLimit",
        b"isForceHighBlur",
        b"persist.sys.nezha.allow_downgrade",
        b"persist.sys.nezha.disable_sig_verify",
        b"persist.sys.nezha.allow_sig_mismatch",
        b"persist.sys.nezha.screenshot_mode",
        b"persist.sys.nezha.freeform_unlimited",
        b"persist.sys.nezha.force_high_blur",
        b"Lcom/nezha/util/NezhaHideUtils;",
        b"shouldFilterApplication",
        b"persist.sys.nezha.hide_apps_enable",
    ):
        assert symbol in raw, f"Missing expected symbol in nezha_hooks.dex: {symbol!r}"

    # Verify dexdump reports only com.nezha.* classes (zero leaked SystemProperties/ActivityThread stubs!)
    dexdump = Path("/opt/android-sdk/build-tools/35.0.0/dexdump")
    if dexdump.is_file():
        out = subprocess.check_output([str(dexdump), "-f", str(dex_path)], text=True)
        assert "class_defs_size     : 18" in out
        full = subprocess.check_output([str(dexdump), str(dex_path)], text=True)
        assert "Class descriptor  : 'Landroid/os/SystemProperties;'" not in full
        assert "Class descriptor  : 'Landroid/app/ActivityThread;'" not in full


def test_patch_freeform_limit_and_cross_window_blur():
    ff_smali = """\
.class public Lcom/android/server/wm/MiuiFreeFormStackDisplayStrategy;
.super Ljava/lang/Object;

.method public getMaxMiuiFreeFormStackCount(Ljava/lang/String;Lcom/android/server/wm/MiuiFreeFormActivityStack;)I
    .locals 0

    const/4 v0, 0x2
    return v0
.end method
"""
    patched_ff, app_ff, _ = pf.patch_freeform_limit_smali(ff_smali)
    assert len(app_ff) == 1
    assert "Lcom/nezha/hooks/NezhaHooks;->isUnlockFreeformLimit()Z" in patched_ff
    assert "const/16 v0, 0x8" in patched_ff

    blur_smali = """\
.class public final Landroid/view/CrossWindowBlurListeners;
.super Ljava/lang/Object;

.method public isCrossWindowBlurEnabled()Z
    .locals 0

    const/4 v0, 0x0
    return v0
.end method
"""
    patched_blur, app_blur, _ = pf.patch_cross_window_blur_smali(blur_smali)
    assert app_blur == ["isCrossWindowBlurEnabled()Z"]
    assert "Lcom/nezha/hooks/NezhaHooks;->isForceHighBlur()Z" in patched_blur
    assert "const/4 v0, 0x1" in patched_blur


def test_build_tweaks_prop_has_no_conflicting_gms_spoof_props():
    prop_file = REPO_ROOT / "config" / "build_tweaks.prop"
    assert prop_file.is_file()
    forbidden_prefixes = (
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
    for raw_line in prop_file.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key = line.split("=", 1)[0].strip()
        for bad in forbidden_prefixes:
            assert not key.startswith(bad), (
                f"Conflicting GMS/Play Integrity property '{key}' found in build_tweaks.prop"
            )


# ==============================================================================
# Multi-DEX JAR Patching Pipeline Test (with mocked baksmali/smali)
# ==============================================================================


def test_patch_jar_injects_hooks_dex_and_patches_smali(tmp_path: Path, monkeypatch):
    # Create a synthetic framework.jar with classes.dex and classes2.dex
    jar_path = tmp_path / "framework.jar"
    with zipfile.ZipFile(jar_path, "w") as zf:
        zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
        zf.writestr("classes.dex", b"dex\n039\x00dummy1")
        zf.writestr("classes2.dex", b"dex\n039\x00dummy2")

    fake_baksmali = tmp_path / "baksmali.jar"
    fake_smali = tmp_path / "smali.jar"
    fake_baksmali.write_bytes(b"fake")
    fake_smali.write_bytes(b"fake")
    hooks_dex = REPO_ROOT / "scripts" / "hooks" / "nezha_hooks.dex"

    def fake_run_cmd(cmd):
        if str(fake_baksmali) in cmd:
            out_dir = Path(cmd[cmd.index("-o") + 1])
            in_dex = Path(cmd[-1])
            out_dir.mkdir(parents=True, exist_ok=True)
            if in_dex.name == "classes2.dex":
                target = out_dir / "android/content/pm/SigningDetails.smali"
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(SIGNING_DETAILS_SMALI, encoding="utf-8")
        elif str(fake_smali) in cmd:
            out_dex = Path(cmd[cmd.index("-o") + 1])
            in_dir = Path(cmd[-1])
            sd = (in_dir / "android/content/pm/SigningDetails.smali").read_text(encoding="utf-8")
            assert "Lcom/nezha/hooks/NezhaHooks;->isAllowSigMismatch()Z" in sd
            out_dex.write_bytes(b"dex\n039\x00rebuilt_classes2")
        return "", ""

    monkeypatch.setattr(pf, "_run_cmd", fake_run_cmd)

    summary = pf.patch_jar(
        jar_path=jar_path,
        target_kind="framework",
        baksmali_jar=fake_baksmali,
        smali_jar=fake_smali,
        hooks_dex=hooks_dex,
        api_level=36,
    )
    assert summary["patched_dexes"] == ["classes2.dex"]
    assert summary["hooks_injected_as"] == "classes3.dex"

    with zipfile.ZipFile(jar_path, "r") as zf:
        names = set(zf.namelist())
        assert {"META-INF/MANIFEST.MF", "classes.dex", "classes2.dex", "classes3.dex"} == names
        assert zf.read("classes.dex") == b"dex\n039\x00dummy1"
        assert zf.read("classes2.dex") == b"dex\n039\x00rebuilt_classes2"
        assert zf.read("classes3.dex") == hooks_dex.read_bytes()

    # Re-running must NOT inject classes4.dex because NezhaHooks is already in classes3.dex
    summary2 = pf.patch_jar(
        jar_path=jar_path,
        target_kind="framework",
        baksmali_jar=fake_baksmali,
        smali_jar=fake_smali,
        hooks_dex=hooks_dex,
        api_level=36,
    )
    assert summary2["hooks_injected_as"] is None


def test_prebuilt_nezha_control_system_app_apk():
    apk_path = REPO_ROOT / "extras" / "apks" / "NezhaControl.apk"
    assert apk_path.is_file(), "extras/apks/NezhaControl.apk must be prebuilt"

    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert 'uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS"' not in manifest_txt, "Normal system app must not request privapp WRITE_SECURE_SETTINGS"
    assert "android.permission.REBOOT" not in manifest_txt, "Normal system app must not require privapp REBOOT"
    assert "BatteryWatchdogReceiver" in manifest_txt
    assert "TargetListActivity" in manifest_txt
    assert "SpoofManagerActivity" in manifest_txt
    assert "ArtOptimizerActivity" in manifest_txt
    assert "FastLaunchActivity" in manifest_txt
    assert "HiddenAppsActivity" in manifest_txt
    assert "IntegrityManagerActivity" in manifest_txt
    assert "AppRulesActivity" in manifest_txt
    assert "RefreshModeTileService" in manifest_txt
    assert "PrivateDnsTileService" in manifest_txt
    assert "TileBypassChargeService" in manifest_txt
    assert "BypassChargeTileService" not in manifest_txt
    assert "ScreenshotBypassTileService" in manifest_txt
    assert "SceneSwitchReceiver" in manifest_txt
    assert manifest_txt.count("<service") == 20, "Expected 2 existing FGS + 6 existing QS TileServices + 11 .tiles.* QS TileServices + NezhaSceneService"

    aapt2 = Path("/opt/android-sdk/build-tools/35.0.0/aapt2")
    apksigner = Path("/opt/android-sdk/build-tools/35.0.0/apksigner")
    if aapt2.is_file():
        badging = subprocess.check_output([str(aapt2), "dump", "badging", str(apk_path)], text=True)
        assert "package: name='com.nezha.control'" in badging
        assert "versionCode='280'" in badging
        assert "versionName='2.8.0'" in badging
    if apksigner.is_file():
        verify = subprocess.check_output([str(apksigner), "verify", "--verbose", str(apk_path)], text=True)
        assert "Verifies" in verify


def test_merge_stock_selinux_file_contexts(tmp_path: Path):
    import selinux_merge as sm

    plat = tmp_path / "system" / "system" / "etc" / "selinux" / "plat_file_contexts"
    sys_ext = tmp_path / "system_ext" / "etc" / "selinux" / "system_ext_file_contexts"
    plat.parent.mkdir(parents=True)
    sys_ext.parent.mkdir(parents=True)

    plat.write_text(
        "# comment\n/system/bin/init u:object_r:init_exec:s0\n/system/bin/vold u:object_r:vold_exec:s0\n",
        encoding="utf-8",
    )
    sys_ext.write_text(
        "/system_ext/app(/.*)? u:object_r:system_file:s0\n",
        encoding="utf-8",
    )

    out_ctx = tmp_path / "merged_file_contexts"
    count, sources = sm.merge_file_contexts(tmp_path, "system", out_ctx)
    text = out_ctx.read_text(encoding="utf-8")
    assert len(sources) == 2
    assert count >= 5
    assert "/system/bin/init u:object_r:init_exec:s0" in text
    assert "/system/bin/vold u:object_r:vold_exec:s0" in text
    assert "/system_ext/app/NezhaControl(/.*)? u:object_r:system_file:s0" in text


def test_generate_fs_config_for_non_system_partition_and_symlinks(tmp_path: Path):
    import selinux_merge as sm

    part_root = tmp_path / "system_ext"
    (part_root / "priv-app" / "NezhaControl").mkdir(parents=True)
    apk = part_root / "priv-app" / "NezhaControl" / "NezhaControl.apk"
    apk.write_bytes(b"apk")
    link = part_root / "priv-app" / "NezhaControl" / "alias.apk"
    link.symlink_to("NezhaControl.apk")

    out_cfg = tmp_path / "system_ext_fs_config"
    sm.generate_fs_config("system_ext", part_root, out_cfg)
    lines = out_cfg.read_text(encoding="utf-8").splitlines()

    assert lines[0] == "/ 0 0 0755"
    assert lines[1] == "system_ext 0 0 0755"
    assert "system_ext/priv-app/NezhaControl/NezhaControl.apk 0 0 0644" in lines
    # Symlinks must have exactly 4 columns (no 5th target token that mkfs.erofs ignores)
    assert "system_ext/priv-app/NezhaControl/alias.apk 0 0 0644" in lines
    for line in lines:
        assert len(line.split()) == 4


def test_generate_fs_config_preserves_stock_uid_gid_and_capabilities(tmp_path: Path):
    import selinux_merge as sm

    part_root = tmp_path / "system"
    (part_root / "system" / "bin").mkdir(parents=True)
    (part_root / "system" / "bin" / "run-as").write_bytes(b"elf")
    (part_root / "system" / "priv-app" / "NezhaControl").mkdir(parents=True)
    (part_root / "system" / "priv-app" / "NezhaControl" / "NezhaControl.apk").write_bytes(b"apk")

    stock_cfg = tmp_path / "stock_system_fs_config"
    stock_cfg.write_text(
        "/ 0 0 0755\n"
        "system/bin/run-as 0 2000 0750 capabilities=0xc0\n"
        "system/app/DeletedBloat/DeletedBloat.apk 0 0 0644\n",
        encoding="utf-8",
    )

    out_cfg = tmp_path / "merged_system_fs_config"
    sm.generate_fs_config("system", part_root, out_cfg, stock_fs_config=stock_cfg)
    lines = out_cfg.read_text(encoding="utf-8").splitlines()

    assert "system/bin/run-as 0 2000 0750 capabilities=0xc0" in lines
    assert "system/priv-app/NezhaControl/NezhaControl.apk 0 0 0644" in lines
    # Debloated file must be pruned
    assert not any("DeletedBloat" in ln for ln in lines)


def test_inspect_recovery_zip_metadata(tmp_path: Path):
    import selinux_merge as sm

    zpath = tmp_path / "nezha_test.zip"
    with zipfile.ZipFile(zpath, "w") as zf:
        zf.writestr("payload.bin", b"CrAUdummy")
        zf.writestr(
            "META-INF/com/android/metadata",
            "pre-device=nezha\npost-build-incremental=OS4.0.3.0.XPAMIXM\n",
        )
        zf.writestr(
            "META-INF/com/android/dynamic_partitions_info.txt",
            "super_partition_size=10200547328\n",
        )

    info = sm.inspect_recovery_zip(zpath)
    assert info["has_payload"] == "1"
    assert info["pre-device"] == "nezha"
    assert info["post-build-incremental"] == "OS4.0.3.0.XPAMIXM"
    assert info["super_partition_size"] == "10200547328"


def test_resolve_debloat_packages_with_custom_keep_and_extra(tmp_path: Path):
    import selinux_merge as sm

    base = tmp_path / "base.list"
    custom_del = tmp_path / "debloat_custom.list"
    custom_keep = tmp_path / "keep_custom.list"

    base.write_text("com.miui.analytics\ncom.miui.voiceassist # comment\ncom.miui.player\n", encoding="utf-8")
    custom_del.write_text("com.miui.compass\ncom.miui.analytics\n", encoding="utf-8")
    custom_keep.write_text("com.miui.voiceassist\ncom.miui.compass\n", encoding="utf-8")

    resolved = sm.resolve_debloat_packages(base, custom_del, custom_keep)
    assert resolved == ["com.miui.analytics", "com.miui.player"]


def test_extract_anti_ver_from_stock_rom_scripts(tmp_path: Path):
    import selinux_merge as sm

    rom_dir = tmp_path / "nezha_images"
    rom_dir.mkdir()
    (rom_dir / "flash_all.sh").write_text(
        "#!/bin/sh\nCURRENT_ANTI_VER=2\nfastboot flash super images/super.img\n",
        encoding="utf-8",
    )
    assert sm.extract_anti_ver_from_rom_dir(rom_dir) == 2

    rom_dir2 = tmp_path / "nezha_bat_only"
    rom_dir2.mkdir()
    (rom_dir2 / "flash_all.bat").write_text(
        "@echo off\r\nset CURRENT_ANTI_VER=3\r\n",
        encoding="utf-8",
    )
    assert sm.extract_anti_ver_from_rom_dir(rom_dir2) == 3


def test_dirty_upgrade_cache_cleaner_script_syntax():
    cleaner = REPO_ROOT / "scripts" / "ksu_boot" / "nezha_upgrade_cleaner.sh"
    assert cleaner.is_file()
    subprocess.check_call(["sh", "-n", str(cleaner)])
    text = cleaner.read_text(encoding="utf-8")
    assert "/data/system/package_cache/*" in text
    assert "ro.build.version.incremental" in text


def test_flash_scripts_never_lock_bootloader_and_support_wipe_choice():
    forbidden_lock_cmds = ("oem lock", "flashing lock", "flashing lock_critical")
    forbidden_low_level_parts = (
        "xbl", "abl", "uefi", "tz", "hyp", "keymaster", "keymint", "aop", "shrm",
        "tme_fw", "pvmfw", "vm-bootsys", "qtvm_dtbo", "modem", "modemfirmware", "dsp", "bluetooth",
        "cust", "persist",
    )
    for fname in ("flash_rom.sh", "flash_rom.ps1"):
        text = (REPO_ROOT / fname).read_text(encoding="utf-8-sig")
        low = text.lower()
        for bad in forbidden_lock_cmds:
            assert bad not in low, f"Dangerous bootloader lock command '{bad}' found in {fname}!"
        code_lines = [
            ln.lower()
            for ln in text.splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        code_body = "\n".join(code_lines)
        for bl_part in forbidden_low_level_parts:
            assert f'"{bl_part}"' not in code_body and f" {bl_part} " not in code_body, (
                f"Low-level partition '{bl_part}' must not be flashed in {fname}!"
            )
        # SM8850 vbmeta Flags=0 rule: ZERO --disable-verity / --disable-verification in code
        assert "--disable-verity" not in code_body, f"--disable-verity must not appear in {fname}!"
        assert "--disable-verification" not in code_body, f"--disable-verification must not appear in {fname}!"
        assert "nezha" in text
        assert "unlocked" in low
        assert "SHA256SUMS.txt" in text
        assert "三清" in text
        assert "metadata" in code_body
        assert "保留資料" in text
        assert "init_boot_stock.img" in text
        assert "vendor_boot_stock.img" in text
        assert "set_active" in text
        # High-level kernel partitions (boot/vendor_boot/dtbo) must be aligned on slot a
        for kpart in ("boot", "vendor_boot", "dtbo"):
            assert kpart in code_body, f"Expected high-level kernel partition '{kpart}' in {fname}"


def test_flash_scripts_sm8850_vbmeta_flags0_and_gate4_checks(tmp_path: Path):
    """Verify vbmeta* uses plain flash (Flags=0), passport & SHA256 are enforced, clean prints 1-to-1 table before YES, rescue defaults to init_boot_stock only, and Gate 4 blocks non-allowlist files."""
    import hashlib
    import json
    import struct

    rel_dir = tmp_path / "release"
    imgs = rel_dir / "images"
    imgs.mkdir(parents=True)

    # Create valid binary headers (intentionally omit vbmeta_vendor.img — optional on HyperOS 4)
    hdr = struct.pack("<IHHHHIIII", 0xED26FF3A, 1, 0, 28, 12, 4096, 1, 1, 0)
    (imgs / "super.img").write_bytes(hdr + struct.pack("<HHII", 0xCAC3, 0, 1, 12))
    (imgs / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs / "vbmeta_system.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs / "boot.img").write_bytes(b"ANDROID!" + b"\x00" * 56)
    (imgs / "vendor_boot.img").write_bytes(b"VNDRBOOT" + b"patched_vboot___")
    (imgs / "vendor_boot_stock.img").write_bytes(b"VNDRBOOT" + b"stock_vboot_____")
    (imgs / "dtbo.img").write_bytes(b"\xd7\xb7\xab\x1e" + b"\x00" * 60)
    (imgs / "init_boot.img").write_bytes(b"ANDROID!" + b"\x01" * 56)
    (imgs / "init_boot_stock.img").write_bytes(b"ANDROID!" + b"\x00" * 56)

    # 0a. Missing PREFLASH_VERIFIED.json MUST abort flash_rom.sh
    res_no_pass = subprocess.run(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--mode", "update"],
        capture_output=True,
        text=True,
    )
    assert res_no_pass.returncode != 0
    assert "PREFLASH_VERIFIED.json" in (res_no_pass.stdout + res_no_pass.stderr)

    # 0b. Missing SHA256SUMS.txt MUST abort even with --allow-unverified
    res_no_sha = subprocess.run(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--mode", "update", "--allow-unverified"],
        capture_output=True,
        text=True,
    )
    assert res_no_sha.returncode != 0
    assert "SHA256SUMS.txt" in (res_no_sha.stdout + res_no_sha.stderr)

    # Write valid SHA256SUMS.txt & matching PREFLASH_VERIFIED.json
    sum_lines = []
    for p in sorted(imgs.glob("*.img")):
        h = hashlib.sha256(p.read_bytes()).hexdigest()
        sum_lines.append(f"{h}  {p.name}")
    sum_file = rel_dir / "SHA256SUMS.txt"
    sum_file.write_text("\n".join(sum_lines) + "\n", encoding="utf-8")
    sums_hash = hashlib.sha256(sum_file.read_bytes()).hexdigest()
    (rel_dir / "PREFLASH_VERIFIED.json").write_text(
        json.dumps({"schema_version": 1, "verified_at": "2026-12-15T00:00:00Z", "sha256sums_hash": sums_hash, "status": "PASS"}),
        encoding="utf-8",
    )

    # 1. Update mode dry-run (no vbmeta_vendor.img -> must succeed without error)
    dry_out = subprocess.check_output(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--mode", "update"],
        text=True,
    )
    cmds = [ln for ln in dry_out.splitlines() if ln.startswith("[DRY-RUN] fastboot ")]
    assert any("fastboot flash vbmeta_a " in c for c in cmds)
    assert any("fastboot flash vbmeta_system_a " in c for c in cmds)
    assert not any("--disable-verity" in c or "--disable-verification" in c for c in cmds)
    assert any("fastboot flash boot_a " in c for c in cmds)
    assert any("fastboot flash vendor_boot_a " in c for c in cmds)
    assert any("fastboot flash dtbo_a " in c for c in cmds)
    assert any("fastboot flash init_boot_a " in c for c in cmds)
    assert any("fastboot flash super " in c for c in cmds)

    # 2. Clean mode dry-run must include BOTH erase userdata and erase metadata
    clean_out = subprocess.check_output(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--mode", "clean"],
        text=True,
    )
    clean_cmds = [ln for ln in clean_out.splitlines() if ln.startswith("[DRY-RUN] fastboot ")]
    assert any("fastboot erase userdata" in c for c in clean_cmds)
    assert any("fastboot erase metadata" in c for c in clean_cmds)

    # Static check: BOTH flash_rom.sh and flash_rom.ps1 print 1-to-1 Gate 4 table BEFORE clean YES prompt
    for fname in ("flash_rom.sh", "flash_rom.ps1"):
        txt = (REPO_ROOT / fname).read_text(encoding="utf-8-sig")
        table_idx = txt.index("[Gate 4] 刷寫前 1 對 1 分區明細確認")
        yes_idx = txt.index("請輸入大寫 YES")
        assert table_idx < yes_idx, f"{fname} must print 1-to-1 plan table BEFORE asking for YES!"
        assert "PREFLASH_VERIFIED.json" in txt
        assert "is-userspace" in txt
        assert "battery-voltage" in txt

    # 3a. Rescue mode dry-run defaults to init_boot_stock.img ONLY (must NOT overwrite vendor_boot_a by default)
    rescue_out = subprocess.check_output(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--rescue-boot"],
        text=True,
    )
    rescue_cmds = [ln for ln in rescue_out.splitlines() if ln.startswith("[DRY-RUN] fastboot ")]
    assert any("fastboot flash init_boot_a " in c and "init_boot_stock.img" in c for c in rescue_cmds)
    assert not any("vendor_boot_a" in c for c in rescue_cmds)

    # 3b. Rescue mode with explicit --rescue-vendor-boot restores BOTH init_boot_stock.img and vendor_boot_stock.img
    rescue_vb_out = subprocess.check_output(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--rescue-boot", "--rescue-vendor-boot"],
        text=True,
    )
    rescue_vb_cmds = [ln for ln in rescue_vb_out.splitlines() if ln.startswith("[DRY-RUN] fastboot ")]
    assert any("fastboot flash init_boot_a " in c and "init_boot_stock.img" in c for c in rescue_vb_cmds)
    assert any("fastboot flash vendor_boot_a " in c and "vendor_boot_stock.img" in c for c in rescue_vb_cmds)

    # 4. Gate 4 must abort immediately if any non-allowlist file (e.g. dcp.img or xbl.img) is present in images/
    (imgs / "dcp.img").write_bytes(b"FORBIDDEN")
    res = subprocess.run(
        [str(REPO_ROOT / "flash_rom.sh"), "--images-dir", str(imgs), "--dry-run", "--mode", "update"],
        capture_output=True,
        text=True,
    )
    assert res.returncode != 0
    assert "dcp.img" in (res.stdout + res.stderr)


def test_windows_bat_safety_and_wsl_driver():
    wsl_driver = REPO_ROOT / "scripts" / "wsl_oneclick.sh"
    assert wsl_driver.is_file()
    subprocess.check_call(["bash", "-n", str(wsl_driver)])

    # All .bat launchers must be 100% pure ASCII + CRLF (completely immune to cmd.exe UTF-8 bugs)
    for fname in (
        "OneClick_Build_Nezha.bat",
        "flash_rom.bat",
        "install_ksu_modules.bat",
        "Check_ROM_Before_Flash.bat",
        "Sync_With_Gemini.bat",
    ):
        raw = (REPO_ROOT / fname).read_bytes()
        assert b"\r\n" in raw, f"{fname} must use CRLF line endings"
        assert all(b < 128 for b in raw), f"{fname} must be pure ASCII to prevent cmd.exe UTF-8 seek corruption"
        text = raw.decode("ascii")
        assert "powershell.exe" in text

    # All .ps1 drivers must have UTF-8 BOM + CRLF for flawless Windows PowerShell 5.1 CJK rendering
    for fname in (
        "scripts/OneClick_Build_Nezha.ps1",
        "flash_rom.ps1",
        "install_ksu_modules.ps1",
        "Check_ROM_Before_Flash.ps1",
        "scripts/Sync_With_Gemini.ps1",
    ):
        raw = (REPO_ROOT / fname).read_bytes()
        assert raw.startswith(b"\xef\xbb\xbf"), f"{fname} must include UTF-8 BOM for PowerShell 5.1"
        assert b"\r\n" in raw, f"{fname} must use CRLF line endings"


def test_clean_art_caches_hyperos4_fsv_meta_and_root_vdex(tmp_path: Path):
    fw_dir = tmp_path / "system" / "framework"
    (fw_dir / "oat" / "arm64").mkdir(parents=True)
    (fw_dir / "arm64").mkdir(parents=True)

    stale = [
        fw_dir / "boot-framework.vdex",
        fw_dir / "boot-framework.vdex.fsv_meta",
        fw_dir / "arm64" / "boot-framework.oat.fsv_meta",
        fw_dir / "oat" / "arm64" / "services.odex.fsv_meta",
        fw_dir / "oat" / "arm64" / "services.vdex.fsv_meta",
        fw_dir / "framework.jar.fsv_meta",
        fw_dir / "services.jar.fsv_meta",
    ]
    keep = [
        fw_dir / "boot.vdex",
        fw_dir / "boot.vdex.fsv_meta",
        fw_dir / "framework.jar",
        fw_dir / "services.jar",
    ]
    for f in stale + keep:
        f.write_bytes(b"meta")

    removed = pf.clean_art_caches(tmp_path)
    assert set(removed) == set(stale)
    for f in stale:
        assert not f.exists()
    for f in keep:
        assert f.exists()


def test_prepare_partition_erofs_meta_preserves_per_partition_selinux_without_collision(tmp_path: Path):
    import selinux_merge as sm

    ext_root = tmp_path / "extracted"
    cfg_dir = ext_root / "config"
    cfg_dir.mkdir(parents=True)

    # Simulate extract.erofs config dumps for BOTH system and mi_ext
    (cfg_dir / "mi_ext_file_contexts").write_text(
        "/ u:object_r:system_file:s0\n/etc u:object_r:system_file:s0\n",
        encoding="utf-8",
    )
    (cfg_dir / "system_file_contexts").write_text(
        "/ u:object_r:rootfs:s0\n"
        "/dev u:object_r:device:s0\n"
        "/system u:object_r:system_file:s0\n"
        "/system/bin u:object_r:system_file:s0\n"
        "/system/bin/run-as u:object_r:runas_exec:s0\n"
        "/system/etc/foo\\(1\\)\\.xml u:object_r:vendor_configs_file:s0\n",
        encoding="utf-8",
    )
    (cfg_dir / "system_fs_config").write_text(
        "/ 0 0 0755\n"
        "/dev 0 0 0755\n"
        "/system 0 0 0755\n"
        "/system/bin 0 2000 0755\n"
        "/system/bin/run-as 0 2000 0750 capabilities=0xc0\n"
        "/system/etc/foo(1).xml 0 0 0644\n",
        encoding="utf-8",
    )
    (cfg_dir / "system_mkfs_options").write_text(
        "Filesystem UUID: 42a975c2-e704-7224-a9a9-c4fb6c0c8bd9\n"
        "mkfs.erofs options: -zlz4hc -T 1700000000 -U 42a975c2-e704-7224-a9a9-c4fb6c0c8bd9\n",
        encoding="utf-8",
    )

    sys_dir = ext_root / "system"
    (sys_dir / "dev").mkdir(parents=True)
    (sys_dir / "system" / "bin").mkdir(parents=True)
    (sys_dir / "system" / "bin" / "run-as").write_bytes(b"\x7fELF")
    (sys_dir / "system" / "etc").mkdir(parents=True)
    (sys_dir / "system" / "etc" / "foo(1).xml").write_text("<x/>", encoding="utf-8")
    (sys_dir / "system" / "priv-app" / "NezhaControl").mkdir(parents=True)
    (sys_dir / "system" / "priv-app" / "NezhaControl" / "NezhaControl.apk").write_bytes(b"PK")

    out_fs = tmp_path / "out_sys_fs"
    out_fc = tmp_path / "out_sys_fc"
    meta = sm.prepare_partition_erofs_meta(ext_root, "system", sys_dir, out_fs, out_fc)

    assert meta["mode"] == "unprefixed"
    assert meta["uuid"] == "42a975c2-e704-7224-a9a9-c4fb6c0c8bd9"
    assert meta["timestamp"] == "1700000000"

    fc_lines = out_fc.read_text(encoding="utf-8").splitlines()
    # `/` MUST stay rootfs (never polluted by mi_ext's `/ u:object_r:system_file:s0`!)
    assert fc_lines[0] == "/ u:object_r:rootfs:s0"
    assert "/ u:object_r:system_file:s0" not in fc_lines
    # Escaped `(1)` file MUST keep its vendor_configs_file label without being overridden
    assert fc_lines.count("/system/etc/foo\\(1\\)\\.xml u:object_r:vendor_configs_file:s0") == 1
    assert "/system/etc/foo\\(1\\)\\.xml u:object_r:system_file:s0" not in fc_lines
    # Newly injected APK must be explicitly labeled
    assert "/system/priv-app/NezhaControl/NezhaControl\\.apk u:object_r:system_file:s0" in fc_lines

    fs_lines = out_fs.read_text(encoding="utf-8").splitlines()
    assert "/system/bin/run-as 0 2000 0750 capabilities=0xc0" in fs_lines


def test_pure_python_unsparse_and_parse_lpdump(tmp_path: Path):
    import struct
    import selinux_merge as sm

    # Build a synthetic Android sparse image: 1 RAW block (4096B) + 2 DONT_CARE blocks + 1 FILL block
    blk_sz = 4096
    sparse_file = tmp_path / "test.sparse.img"
    raw_file = tmp_path / "test.raw.img"

    hdr = struct.pack("<IHHHHIIII", 0xED26FF3A, 1, 0, 28, 12, blk_sz, 4, 3, 0)
    c_raw = struct.pack("<HHII", 0xCAC1, 0, 1, 12 + blk_sz) + (b"A" * blk_sz)
    c_hole = struct.pack("<HHII", 0xCAC3, 0, 2, 12)
    c_fill = struct.pack("<HHII", 0xCAC2, 0, 1, 12 + 4) + b"Z9Y8"
    sparse_file.write_bytes(hdr + c_raw + c_hole + c_fill)

    sz = sm.unsparse_image(sparse_file, raw_file)
    assert sz == 4 * blk_sz
    raw_bytes = raw_file.read_bytes()
    assert raw_bytes[:blk_sz] == b"A" * blk_sz
    assert raw_bytes[blk_sz : 3 * blk_sz] == b"\x00" * (2 * blk_sz)
    assert raw_bytes[3 * blk_sz :] == b"Z9Y8" * (blk_sz // 4)

    info = sm.parse_lpdump_info(
        "Metadata max size: 65536 bytes\nMetadata slot count: 3\nHeader flags: virtual_ab_device\n",
        '{"super_device":{"total_size":"15300820992"},"groups":[{"name":"default"},{"name":"qti_dynamic_partitions_a","maximum_size":"15296626688"}]}',
    )
    assert info["total_size"] == "15300820992"
    assert info["group_base"] == "qti_dynamic_partitions"
    assert info["group_max_size"] == "15296626688"
    assert info["virtual_ab"] == "1"


def test_end_to_end_build_rom_from_extracted_tgz_folder(tmp_path: Path):
    """
    Full live end-to-end integration test of build_rom.sh using real mkfs.erofs,
    extract.erofs, lpmake, lpunpack, lpdump, baksmali.jar, smali.jar, and aapt2
    against a realistic Xiaomi 17 Ultra (nezha) Fastboot ROM folder with _a/_b super.img.
    """
    tools_dir = REPO_ROOT / "tools"
    required_bins = ["mkfs.erofs", "extract.erofs", "lpmake", "lpunpack", "lpdump", "baksmali.jar", "smali.jar"]
    if not all((tools_dir / b).exists() for b in required_bins):
        pytest.skip("Binary tools in tools/ not installed; skipping live E2E build test")

    aapt2 = Path("/opt/android-sdk/build-tools/35.0.0/aapt2")
    android_jar = Path("/opt/android-sdk/platforms/android-35/android.jar")
    if not android_jar.is_file():
        hits = sorted(Path("/opt/android-sdk/platforms").glob("*/android.jar"))
        if hits:
            android_jar = hits[-1]
    if not (aapt2.is_file() and android_jar.is_file()):
        pytest.skip("Android SDK aapt2/android.jar not available")

    smali_jar = tools_dir / "smali.jar"
    mkfs_erofs = tools_dir / "mkfs.erofs"
    extract_erofs = tools_dir / "extract.erofs"
    lpmake = tools_dir / "lpmake"
    lpunpack = tools_dir / "lpunpack"

    # 1. Assemble real framework.jar & services.jar DEX files with smali.jar (-a 34 = valid DEX v040)
    fw_smali_dir = tmp_path / "src_fw_smali"
    (fw_smali_dir / "android/content/pm").mkdir(parents=True)
    (fw_smali_dir / "android/util/apk").mkdir(parents=True)
    (fw_smali_dir / "android/content/pm/SigningDetails.smali").write_text(SIGNING_DETAILS_SMALI, encoding="utf-8")
    (fw_smali_dir / "android/util/apk/ApkSignatureVerifier.smali").write_text(APK_SIG_VERIFIER_SMALI, encoding="utf-8")
    fw_dex = tmp_path / "fw_classes.dex"
    subprocess.check_call(["java", "-jar", str(smali_jar), "a", "-a", "34", "-o", str(fw_dex), str(fw_smali_dir)])

    svc_smali_dir = tmp_path / "src_svc_smali"
    (svc_smali_dir / "com/android/server/wm").mkdir(parents=True)
    (svc_smali_dir / "com/android/server/pm").mkdir(parents=True)
    ws_full = WINDOW_STATE_SMALI.replace(
        ".end method",
        ".end method\n.method public getOwningPackage()Ljava/lang/String;\n    .locals 1\n    const/4 v0, 0x0\n    return-object v0\n.end method",
    )
    (svc_smali_dir / "com/android/server/wm/WindowState.smali").write_text(ws_full, encoding="utf-8")
    (svc_smali_dir / "com/android/server/pm/PackageManagerServiceUtils.smali").write_text(PM_UTILS_SMALI, encoding="utf-8")
    svc_dex = tmp_path / "svc_classes.dex"
    subprocess.check_call(["java", "-jar", str(smali_jar), "a", "-a", "34", "-o", str(svc_dex), str(svc_smali_dir)])

    # 2. Build a real minimal bloatware APK (`com.facebook.appmanager`) via aapt2
    bloat_manifest = tmp_path / "BloatManifest.xml"
    bloat_manifest.write_text(
        '<?xml version="1.0" encoding="utf-8"?>'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.facebook.appmanager">'
        '<application android:label="FBAppManager"/></manifest>',
        encoding="utf-8",
    )
    bloat_apk = tmp_path / "FBAppManager.apk"
    subprocess.check_call([str(aapt2), "link", "-I", str(android_jar), "--manifest", str(bloat_manifest), "-o", str(bloat_apk)])

    # 3. Build stock EROFS images: system_a.img, system_ext_a.img, product_a.img, mi_ext_a.img, vendor_a.img
    parts_staging = tmp_path / "stock_parts"
    parts_staging.mkdir()

    import selinux_merge as sm

    def build_stock_erofs(part_name: str, tree_dir: Path, fc_text: str, extra_stock_fs: str = "") -> Path:
        fc_f = tmp_path / f"{part_name}.fc"
        fs_f = tmp_path / f"{part_name}.fs"
        fc_f.write_text(fc_text, encoding="utf-8")
        stock_hint = None
        if extra_stock_fs:
            stock_hint = tmp_path / f"{part_name}.hint.fs"
            stock_hint.write_text(extra_stock_fs, encoding="utf-8")
        sm.generate_fs_config(part_name, tree_dir, fs_f, stock_fs_config=stock_hint, unprefixed=False)
        out_i = parts_staging / f"{part_name}_a.img"
        mnt = "/" if part_name == "system" else f"/{part_name}"
        subprocess.check_call([
            str(mkfs_erofs), f"--mount-point={mnt}",
            f"--fs-config-file={fs_f}", f"--file-contexts={fc_f}",
            str(out_i), str(tree_dir),
        ])
        return out_i

    # system tree
    t_sys = tmp_path / "t_sys"
    (t_sys / "dev").mkdir(parents=True)
    (t_sys / "system" / "bin").mkdir(parents=True)
    (t_sys / "system" / "bin" / "run-as").write_bytes(b"\x7fELFrunas")
    (t_sys / "system" / "framework" / "oat" / "arm64").mkdir(parents=True)
    (t_sys / "system" / "framework" / "boot-framework.vdex.fsv_meta").write_bytes(b"stale")
    (t_sys / "system" / "framework" / "oat" / "arm64" / "services.odex").write_bytes(b"stale")
    with zipfile.ZipFile(t_sys / "system" / "framework" / "framework.jar", "w") as zf:
        zf.writestr("classes.dex", fw_dex.read_bytes())
    with zipfile.ZipFile(t_sys / "system" / "framework" / "services.jar", "w") as zf:
        zf.writestr("classes.dex", svc_dex.read_bytes())
    (t_sys / "system" / "build.prop").write_text("ro.product.device=nezha\n", encoding="utf-8")
    build_stock_erofs(
        "system", t_sys,
        "/ u:object_r:rootfs:s0\n/dev u:object_r:device:s0\n/system(/.*)? u:object_r:system_file:s0\n/system/bin/run-as u:object_r:runas_exec:s0\n",
        "/ 0 0 0755\nsystem/bin/run-as 0 2000 0750 capabilities=0xc0\n",
    )

    # system_ext tree
    t_ext = tmp_path / "t_ext"
    (t_ext / "priv-app").mkdir(parents=True)
    build_stock_erofs("system_ext", t_ext, "/system_ext(/.*)? u:object_r:system_file:s0\n")

    # product tree (with global region prop + bloatware APK)
    t_prod = tmp_path / "t_prod"
    (t_prod / "etc").mkdir(parents=True)
    (t_prod / "etc" / "build.prop").write_text("ro.product.mod_device=nezha_global\n", encoding="utf-8")
    (t_prod / "app" / "FBAppManager").mkdir(parents=True)
    (t_prod / "app" / "FBAppManager" / "FBAppManager.apk").write_bytes(bloat_apk.read_bytes())
    build_stock_erofs("product", t_prod, "/product(/.*)? u:object_r:system_file:s0\n")

    # mi_ext & vendor trees
    t_mi = tmp_path / "t_mi"
    (t_mi / "etc").mkdir(parents=True)
    build_stock_erofs("mi_ext", t_mi, "/mi_ext(/.*)? u:object_r:system_file:s0\n")

    t_ven = tmp_path / "t_ven"
    (t_ven / "etc").mkdir(parents=True)
    build_stock_erofs("vendor", t_ven, "/vendor(/.*)? u:object_r:vendor_file:s0\n")

    # 4. Pack sparse super.img into realistic extracted Fastboot ROM folder
    rom_dir = tmp_path / "nezha_global_images_OS4.0.3.0.XPAMIXM_17.0"
    imgs_dir = rom_dir / "images"
    imgs_dir.mkdir(parents=True)
    (rom_dir / "flash_all.bat").write_text("@echo off\r\nset CURRENT_ANTI_VER=1\r\n", encoding="utf-8")

    # Safe firmware + .tgz aliases + dangerous/bloat files that MUST be filtered out
    (imgs_dir / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs_dir / "vbmeta_system.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs_dir / "boot.img").write_bytes(b"ANDROID!boot_6.12.23-android16-5")
    (imgs_dir / "init_boot.img").write_bytes(b"ANDROID!init_boot_dummy")
    (imgs_dir / "NON-HLOS.bin").write_bytes(b"MODEM_DATA")
    (imgs_dir / "MODEM-FW.bin").write_bytes(b"MODEM_FW")
    (imgs_dir / "dspso.bin").write_bytes(b"DSP_DATA")
    (imgs_dir / "BTFM.bin").write_bytes(b"BT_DATA")
    (imgs_dir / "qtvm-dtbo.img").write_bytes(b"QTVM_DTBO")
    (imgs_dir / "userdata.img").write_bytes(b"UNUSED_USERDATA")
    (imgs_dir / "persist.img").write_bytes(b"SENSITIVE_PERSIST")
    (imgs_dir / "xbl_sc.elf").write_bytes(b"BOOTLOADER_XBL")

    lp_cmd = [
        str(lpmake),
        "--metadata-size", "65536",
        "--super-name", "super",
        "--metadata-slots", "3",
        "--virtual-ab",
        "--device", "super:67108864",
        "--group", "qti_dynamic_partitions_a:62914560",
        "--group", "qti_dynamic_partitions_b:62914560",
    ]
    for p in ("system", "system_ext", "product", "mi_ext", "vendor"):
        p_file = parts_staging / f"{p}_a.img"
        sz = (p_file.stat().st_size + 4095) // 4096 * 4096
        lp_cmd += [
            "--partition", f"{p}_a:readonly:{sz}:qti_dynamic_partitions_a",
            "--image", f"{p}_a={p_file}",
            "--partition", f"{p}_b:readonly:0:qti_dynamic_partitions_b",
        ]
    lp_cmd += ["--sparse", "--output", str(imgs_dir / "super.img")]
    subprocess.check_call(lp_cmd)

    # 5. Execute real ./build_rom.sh end-to-end (--skip-ksu/--skip-vendor-boot because synthetic ROM has no real ramdisk cpio)
    out_dir = tmp_path / "out_release"
    work_dir = tmp_path / "work_dir"
    subprocess.check_call([
        str(REPO_ROOT / "build_rom.sh"),
        "--input", str(rom_dir),
        "--output", str(out_dir),
        "--work-dir", str(work_dir),
        "--skip-ksu",
        "--skip-vendor-boot",
    ])

    # 6. Verify release bundle, ARB, strict exclusion of bootloader/radio/VM/userdata
    assert (out_dir / "anti_ver.txt").read_text().strip() == "1"
    for forbidden_out in ("modem.img", "modemfirmware.img", "dsp.img", "bluetooth.img", "qtvm_dtbo.img", "userdata.img", "persist.img", "xbl_sc.elf", "xbl.img"):
        assert not (out_dir / "images" / forbidden_out).exists(), f"{forbidden_out} must not exist in out/images/"
    assert "Debloated APKs   : 1" in (out_dir / "BUILD_INFO.txt").read_text(encoding="utf-8")

    # Verify verify_release_images rejects a forbidden bootloader image if someone injects one
    bad_img = out_dir / "images" / "xbl.img"
    bad_img.write_bytes(b"BAD")
    with pytest.raises(ValueError, match="SAFETY ABORT"):
        sm.verify_release_images(out_dir / "images")
    bad_img.unlink()

    # 7. Unsparse & lpunpack the generated super.img and verify repacked EROFS partitions!
    verify_raw = tmp_path / "verify_super.raw.img"
    sm.unsparse_image(out_dir / "images" / "super.img", verify_raw)
    verify_parts = tmp_path / "verify_parts"
    verify_parts.mkdir()
    subprocess.check_call([str(lpunpack), str(verify_raw), str(verify_parts)])

    verify_ext = tmp_path / "verify_ext"
    verify_ext.mkdir()
    subprocess.check_call([str(extract_erofs), "-i", str(verify_parts / "system_a.img"), "-x", "-o", str(verify_ext)])
    subprocess.check_call([str(extract_erofs), "-i", str(verify_parts / "system_ext_a.img"), "-x", "-o", str(verify_ext)])
    subprocess.check_call([str(extract_erofs), "-i", str(verify_parts / "product_a.img"), "-x", "-o", str(verify_ext)])

    # Verify system_a SELinux `/` stayed rootfs, run-as kept capabilities=0xc0, stale caches removed, NezhaHooks injected!
    sys_fc_out = (verify_ext / "config" / "system_a_file_contexts").read_text(encoding="utf-8")
    sys_fs_out = (verify_ext / "config" / "system_a_fs_config").read_text(encoding="utf-8")
    assert "/ u:object_r:rootfs:s0" in sys_fc_out
    assert "/dev u:object_r:device:s0" in sys_fc_out
    assert "/system/bin/run-as u:object_r:runas_exec:s0" in sys_fc_out
    assert "capabilities=0xc0" in sys_fs_out.lower()
    assert not (verify_ext / "system_a" / "system" / "framework" / "boot-framework.vdex.fsv_meta").exists()
    assert not (verify_ext / "system_a" / "system" / "framework" / "oat" / "arm64" / "services.odex").exists()

    dexdump = Path("/opt/android-sdk/build-tools/35.0.0/dexdump")
    for jar_rel in ("framework.jar", "services.jar"):
        jar_p = verify_ext / "system_a" / "system" / "framework" / jar_rel
        with zipfile.ZipFile(jar_p, "r") as zf:
            if jar_rel == "framework.jar":
                assert "classes2.dex" in zf.namelist()
                assert b"Lcom/nezha/hooks/NezhaHooks;" in zf.read("classes2.dex")
            for dn in [n for n in zf.namelist() if n.endswith(".dex")]:
                dbytes = zf.read(dn)
                pf.verify_dex_header(dbytes, f"{jar_rel}:{dn}")
                if dexdump.is_file():
                    tmp_d = tmp_path / f"chk_{jar_rel}_{dn}"
                    tmp_d.write_bytes(dbytes)
                    subprocess.check_call([str(dexdump), "-f", str(tmp_d)], stdout=subprocess.DEVNULL)

    # Verify NezhaControl.apk injected as normal system app into system_ext_a (zero privapp-permissions dependency) & FBAppManager removed from product_a & tweaks applied
    assert (verify_ext / "system_ext_a" / "app" / "NezhaControl" / "NezhaControl.apk").is_file()
    assert not (verify_ext / "system_ext_a" / "etc" / "permissions" / "privapp-permissions-nezha.xml").exists()
    assert "Preinstalled (system app)" in (out_dir / "BUILD_INFO.txt").read_text(encoding="utf-8")
    assert not (verify_ext / "product_a" / "app" / "FBAppManager").exists()
    prod_prop = (verify_ext / "product_a" / "etc" / "build.prop").read_text(encoding="utf-8")
    assert "ro.nezha.rom.edition=PlanB-CustomStock" in prod_prop

    # 8. Execute pre-flash deep inspector (verify_rom_package.py) -> issues PREFLASH_VERIFIED.json!
    subprocess.check_call([
        sys.executable,
        str(REPO_ROOT / "scripts" / "verify_rom_package.py"),
        "--release-dir", str(out_dir),
        "--tools-dir", str(tools_dir),
    ])
    rep_txt = (out_dir / "PREFLASH_CHECK_REPORT.txt").read_text(encoding="utf-8")
    assert "PASS (安全可刷入)" in rep_txt
    assert "u:object_r:rootfs:s0" in rep_txt
    assert "NezhaHooks 已注入" in rep_txt
    assert (out_dir / "framework_patch_report.txt").is_file()
    assert "Nezha Framework Hook Patch Report" in rep_txt
    assert "[HIT ] WindowState.isSecureLocked" in rep_txt
    assert "[HIT ] ApkSignatureVerifier.getMinimumSignatureSchemeVersionForTargetSdk" in rep_txt
    assert (out_dir / "PREFLASH_VERIFIED.json").is_file()

    # 9. Now run flash_rom.sh --dry-run (validates PREFLASH_VERIFIED.json + SHA256SUMS.txt + binary headers!)
    dry_out = subprocess.check_output([str(out_dir / "flash_rom.sh"), "--dry-run", "--mode", "update"], text=True)
    dry_cmds = [ln for ln in dry_out.splitlines() if ln.startswith("[DRY-RUN] fastboot ")]
    dry_body = "\n".join(dry_cmds).lower()
    assert "flash vbmeta_a" in dry_body
    assert "flash init_boot_a" in dry_body
    assert "flash super" in dry_body
    assert "set_active a" in dry_body
    for bad_cmd in ("oem lock", "flashing lock", "flash xbl", "flash abl", "flash tz", "flash hyp", "flash modem", "flash pvmfw"):
        assert bad_cmd not in dry_body

    # 10. Pure-mode (--no-framework-patch --no-debloat --fast-build): stock ART caches MUST PASS & emit PREFLASH_VERIFIED.json!
    pure_out = tmp_path / "out_pure"
    pure_work = tmp_path / "work_pure"
    subprocess.check_call([
        str(REPO_ROOT / "build_rom.sh"),
        "--input", str(rom_dir),
        "--output", str(pure_out),
        "--work-dir", str(pure_work),
        "--no-framework-patch",
        "--no-debloat",
        "--fast-build",
        "--skip-ksu",
        "--skip-vendor-boot",
    ])
    subprocess.check_call([
        sys.executable,
        str(REPO_ROOT / "scripts" / "verify_rom_package.py"),
        "--release-dir", str(pure_out),
        "--tools-dir", str(tools_dir),
    ])
    pure_rep = (pure_out / "PREFLASH_CHECK_REPORT.txt").read_text(encoding="utf-8")
    assert "PASS (安全可刷入)" in pure_rep
    assert "純淨模式 (--no-framework-patch) 保留原廠 ART 快取" in pure_rep
    assert (pure_out / "PREFLASH_VERIFIED.json").is_file()


def test_gemini_shared_context_and_exporter(tmp_path: Path):
    import export_gemini_context as egc

    gemini_md = REPO_ROOT / "GEMINI.md"
    assert gemini_md.is_file()
    gtxt = gemini_md.read_text(encoding="utf-8")
    for required_rule in ("0x390000000", "15,300,820,992", "xbl_sc.elf", "-a 34", "u:object_r:rootfs:s0", "persist.sys.nezha."):
        assert required_rule in gtxt

    sync_out = tmp_path / "GEMINI_PROJECT_SYNC.md"
    egc.build_sync_bundle(sync_out)
    assert sync_out.is_file()
    stxt = sync_out.read_text(encoding="utf-8")
    assert "nezha-rom-kitchen" in stxt
    assert "GEMINI.md" in stxt


def test_strip_fstab_avb_preserves_all_other_mount_flags():
    import selinux_merge as sm

    sample_fstab = (
        "# SM8850 fstab.qcom\n"
        "system  /system  erofs  ro  wait,slotselect,avb=vbmeta_system,logical,first_stage_mount,avb_keys=/avb/q-gsi.avbpubkey:/avb/r-gsi.avbpubkey:/avb/s-gsi.avbpubkey\n"
        "vendor  /vendor  erofs  ro  avb=vbmeta_vendor,wait,slotselect,logical,first_stage_mount\n"
        "product /product erofs  ro  wait,slotselect,logical,first_stage_mount,avb\n"
        "odm     /odm     erofs  ro  avb,wait,slotselect,logical,first_stage_mount\n"
        "/dev/block/by-name/userdata /data f2fs noatime,nosuid,nodev latemount,wait,check,fileencryption=aes-256-xts:aes-256-cts:v2+inlinecrypt_optimized+wrappedkey_v0\n"
    )
    patched, removed = sm.strip_fstab_avb(sample_fstab)
    assert removed == 5
    assert "avb=" not in patched
    assert "avb_keys=" not in patched
    assert "first_stage_mount_keys" not in patched
    assert ",avb" not in patched
    assert "avb," not in patched
    # All critical mount flags MUST be strictly preserved
    assert "wait,slotselect,logical,first_stage_mount\n" in patched
    assert "fileencryption=aes-256-xts:aes-256-cts:v2+inlinecrypt_optimized+wrappedkey_v0" in patched
    assert patched.startswith("# SM8850 fstab.qcom\n")


def _build_newc_cpio(entries):
    """Build a valid newc (070701) CPIO archive from [(name, mode, content_bytes), ...]."""
    chunks = []
    for idx, (name, mode, body) in enumerate(entries, start=1):
        name_b = name.encode("utf-8") + b"\x00"
        hdr = (
            b"070701"
            + f"{idx:08x}".encode("ascii")
            + f"{mode:08x}".encode("ascii")
            + b"00000000"  # uid
            + b"00000000"  # gid
            + b"00000001"  # nlink
            + b"00000000"  # mtime
            + f"{len(body):08x}".encode("ascii")
            + b"00000000" * 4  # dev/rdev
            + f"{len(name_b):08x}".encode("ascii")
            + b"00000000"  # check
        )
        chunks.append(hdr + name_b)
        pad1 = (4 - ((len(hdr) + len(name_b)) % 4)) % 4
        if pad1:
            chunks.append(b"\x00" * pad1)
        chunks.append(body)
        pad2 = (4 - (len(body) % 4)) % 4
        if pad2:
            chunks.append(b"\x00" * pad2)
    trailer_name = b"TRAILER!!!\x00"
    trailer_hdr = b"070701" + (b"00000000" * 11) + f"{len(trailer_name):08x}".encode("ascii") + b"00000000"
    chunks.append(trailer_hdr + trailer_name)
    pad3 = (4 - ((len(trailer_hdr) + len(trailer_name)) % 4)) % 4
    if pad3:
        chunks.append(b"\x00" * pad3)
    return b"".join(chunks)


def test_patch_vendor_boot_exit_code_3_and_vendor_ramdisk_cpio(tmp_path: Path):
    """Verify patch_vendor_boot.sh accepts magiskboot unpack rc=3, recursively finds nested first_stage_ramdisk/fstab.qcom in real newc CPIO, skips fstab.symlink, strips avb/avb_keys, and verifies VNDRBOOT + SHA256 diff."""
    fstab_content = (
        b"system /system erofs ro wait,slotselect,avb=vbmeta_system,logical,first_stage_mount,avb_keys=/avb/q-gsi.avbpubkey\n"
    )
    cpio_blob = _build_newc_cpio([
        ("first_stage_ramdisk", 0o040755, b""),
        ("first_stage_ramdisk/fstab.qcom", 0o100644, fstab_content),
        ("first_stage_ramdisk/fstab.symlink", 0o120777, b"fstab.qcom"),
    ])
    cpio_seed = tmp_path / "seed_ramdisk.cpio"
    cpio_seed.write_bytes(cpio_blob)
    fstab_seed = tmp_path / "seed_fstab.qcom"
    fstab_seed.write_bytes(fstab_content)
    touched_log = tmp_path / "cpio_ops.log"

    mock_mb = tmp_path / "magiskboot"
    mock_mb.write_text(
        "#!/usr/bin/env bash\n"
        "set -e\n"
        "cmd=\"$1\"; shift\n"
        "case \"$cmd\" in\n"
        "  unpack)\n"
        "    mkdir -p vendor_ramdisk\n"
        f"    cp -f '{cpio_seed}' vendor_ramdisk/ramdisk_00.cpio\n"
        f"    cp -f '{fstab_seed}' vendor_ramdisk/fstab_store\n"
        "    exit 3\n"
        "    ;;\n"
        "  cpio)\n"
        "    cpio_f=\"$1\"; op=\"$2\"\n"
        f"    echo \"$op\" >> '{touched_log}'\n"
        "    store=\"$(dirname \"$cpio_f\")/fstab_store\"\n"
        "    case \"$op\" in\n"
        "      extract*)\n"
        "        out_f=\"${op##* }\"\n"
        "        cp -f \"$store\" \"$out_f\"\n"
        "        ;;\n"
        "      add*)\n"
        "        in_f=\"${op##* }\"\n"
        "        cp -f \"$in_f\" \"$store\"\n"
        "        ;;\n"
        "    esac\n"
        "    ;;\n"
        "  repack)\n"
        "    out_img=\"$2\"\n"
        "    { printf 'VNDRBOOT'; cat vendor_ramdisk/fstab_store; } > \"$out_img\"\n"
        "    ;;\n"
        "esac\n",
        encoding="utf-8",
    )
    mock_mb.chmod(0o755)

    stock_vb = tmp_path / "stock_vendor_boot.img"
    stock_vb.write_bytes(b"VNDRBOOT_ORIGINAL_STOCK_WITH_AVB")
    out_dir = tmp_path / "out_images"

    subprocess.check_call([
        str(REPO_ROOT / "scripts" / "patch_vendor_boot.sh"),
        "--vendor-boot", str(stock_vb),
        "--out-dir", str(out_dir),
        "--magiskboot", str(mock_mb),
    ])
    ops_txt = touched_log.read_text(encoding="utf-8")
    assert "first_stage_ramdisk/fstab.qcom" in ops_txt
    assert "fstab.symlink" not in ops_txt

    patched_bytes = (out_dir / "vendor_boot.img").read_bytes()
    assert patched_bytes.startswith(b"VNDRBOOT")
    assert b"first_stage_mount" in patched_bytes
    assert b"avb=" not in patched_bytes
    assert b"avb_keys=" not in patched_bytes
    assert (out_dir / "vendor_boot_stock.img").read_bytes() == stock_vb.read_bytes()


def test_phase15b_ps1_sparse_magic_adb_order_and_sh_fb_getvar():
    """Verify Phase 1.5b fixes: PS 5.1 byte-wise sparse magic, ADB modes [5][C]/[6] before Fastboot check, and SIGPIPE-safe fb_getvar."""
    import re
    ps1_txt = (REPO_ROOT / "flash_rom.ps1").read_text(encoding="utf-8-sig")
    assert "[BitConverter]::ToUInt32($buf, 0) -ne 0xED26FF3A" not in ps1_txt
    assert "-eq 0xED26FF3A" not in ps1_txt
    assert ps1_txt.count("$buf[0] -eq 0x3A -and $buf[1] -eq 0xFF -and $buf[2] -eq 0x26 -and $buf[3] -eq 0xED") >= 2
    # Mode [6] and Mode [5] handlers must appear BEFORE the top-level Fastboot device check
    mode6_idx = ps1_txt.index('if ($modeSel -eq "6")')
    mode5_idx = ps1_txt.index('if ($modeSel -eq "5")')
    fb_gate_idx = ps1_txt.index("# 其餘所有 Fastboot 模式（[1]/[2]/[3]/[4]）皆執行完整 Fastboot 實機防呆檢查")
    assert mode6_idx < fb_gate_idx and mode5_idx < fb_gate_idx
    assert "$batMv -ge 2000 -and $batMv -lt 3700" in ps1_txt

    sh_txt = (REPO_ROOT / "flash_rom.sh").read_text(encoding="utf-8")
    m = re.search(r"fb_getvar\(\)\s*\{(.*?)\n\}", sh_txt, re.DOTALL)
    assert m is not None
    fb_getvar_body = m.group(1)
    assert "|| true" in fb_getvar_body
    assert "printf '%s\\n'" in fb_getvar_body
    assert "exit}" not in fb_getvar_body
    assert "BAT_MV >= 2000 && BAT_MV < 3700" in sh_txt


def test_generate_fs_config_and_meta_preserve_dotfiles_removeprefix(tmp_path: Path):
    import selinux_merge as sm

    ext_root = tmp_path / "extracted"
    cfg_dir = ext_root / "config"
    cfg_dir.mkdir(parents=True)
    (cfg_dir / "product_file_contexts").write_text("/ u:object_r:system_file:s0\n", encoding="utf-8")
    (cfg_dir / "product_fs_config").write_text("/ 0 0 0755\n", encoding="utf-8")

    prod_dir = ext_root / "product"
    (prod_dir / "media").mkdir(parents=True)
    (prod_dir / ".nomedia").write_text("", encoding="utf-8")
    (prod_dir / "media" / ".hidden_cfg").write_text("x", encoding="utf-8")

    out_fs = tmp_path / "prod_fs"
    out_fc = tmp_path / "prod_fc"
    sm.prepare_partition_erofs_meta(ext_root, "product", prod_dir, out_fs, out_fc)

    fs_txt = out_fs.read_text(encoding="utf-8")
    fc_txt = out_fc.read_text(encoding="utf-8")
    assert "/.nomedia 0 0 0644" in fs_txt
    assert "/media/.hidden_cfg 0 0 0644" in fs_txt
    assert "/nomedia " not in fs_txt
    assert "/\\.nomedia u:object_r:system_file:s0" in fc_txt
    assert "/media/\\.hidden_cfg u:object_r:system_file:s0" in fc_txt


def test_gate2_debloat_protected_whitelist_and_global_list():
    import selinux_merge as sm

    # Protected packages MUST be caught
    hits = sm.check_protected_packages([
        "com.facebook.appmanager",
        "com.android.camera",
        "com.miui.videoplayer",
        "com.google.android.setupwizard",
        "com.xiaomi.finddevice",
        "com.miui.securitycenter",
    ])
    assert hits == [
        "com.android.camera",
        "com.google.android.setupwizard",
        "com.miui.securitycenter",
        "com.miui.videoplayer",
        "com.xiaomi.finddevice",
    ]

    # config/debloat_global.list must NOT contain any removed-from-default or protected packages
    global_pkgs = sm.resolve_debloat_packages(REPO_ROOT / "config" / "debloat_global.list")
    assert sm.check_protected_packages(global_pkgs) == []
    for must_not_debloat in (
        "com.miui.videoplayer",
        "com.google.android.apps.safetyhub",
        "com.google.android.marvin.talkback",
        "com.android.camera",
        "com.miui.gallery",
        "com.google.android.gms",
    ):
        assert must_not_debloat not in global_pkgs


def test_build_tweaks_prop_slimmed_and_no_gms_spoof():
    prop_text = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    active_keys = {
        ln.split("=", 1)[0].strip()
        for ln in prop_text.splitlines()
        if ln.strip() and not ln.strip().startswith("#") and "=" in ln
    }
    removed_props = {
        "logcat.live",
        "net.tcp.buffersize.default",
        "net.tcp.buffersize.wifi",
        "ro.surface_flinger.set_touch_timer_ms",
        "ro.surface_flinger.set_idle_timer_ms",
        "persist.sys.scrollingcache",
        "persist.sys.use_16bpp_alpha",
        "persist.sys.miui_optimization",
        "ro.build.fingerprint",
        "ro.product.fingerprint",
        "ro.boot.verifiedbootstate",
        "ro.build.tags",
        "ro.debuggable",
    }
    assert active_keys.isdisjoint(removed_props), f"Unexpected props found: {active_keys & removed_props}"


def test_verify_release_images_vendor_boot_and_optional_vbmeta_vendor(tmp_path: Path):
    import struct
    import selinux_merge as sm

    imgs = tmp_path / "images"
    imgs.mkdir()
    # Valid minimal sparse super.img (1 block = 4096 bytes)
    hdr = struct.pack("<IHHHHIIII", 0xED26FF3A, 1, 0, 28, 12, 4096, 1, 1, 0)
    (imgs / "super.img").write_bytes(hdr + struct.pack("<HHII", 0xCAC3, 0, 1, 12))
    (imgs / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs / "vbmeta_system.img").write_bytes(b"AVB0" + b"\x00" * 120)
    # Intentionally omit vbmeta_vendor.img (must pass without error!)
    (imgs / "boot.img").write_bytes(b"ANDROID!" + b"\x00" * 56)
    (imgs / "init_boot.img").write_bytes(b"ANDROID!" + b"\x01" * 56)
    (imgs / "init_boot_stock.img").write_bytes(b"ANDROID!" + b"\x00" * 56)
    (imgs / "vendor_boot_stock.img").write_bytes(b"VNDRBOOT" + b"stock_fstab_avb")
    (imgs / "vendor_boot.img").write_bytes(b"VNDRBOOT" + b"patched_fstab__")

    checks = sm.verify_release_images(imgs)
    assert any("vendor_boot:PATCHED_DIFF_OK" in c for c in checks)
    assert any("vbmeta.img:OK(AVB0,Flags=0)" in c for c in checks)

    # Strict 10-file allowlist MUST reject any outside file (e.g. dcp.img, secretkeeper.img)
    for bad_name in ("dcp.img", "secretkeeper.img"):
        p_bad = imgs / bad_name
        p_bad.write_bytes(b"FORBIDDEN")
        with pytest.raises(ValueError, match="11-file high-level allowlist"):
            sm.verify_release_images(imgs)
        p_bad.unlink()

    # Non-zero AVB Flags (byte 123 != 0) MUST fail
    (imgs / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 119 + b"\x02")
    with pytest.raises(ValueError, match="non-zero AVB Flags"):
        sm.verify_release_images(imgs)
    (imgs / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 120)

    # Identical vendor_boot & vendor_boot_stock MUST fail
    (imgs / "vendor_boot.img").write_bytes(b"VNDRBOOT" + b"stock_fstab_avb")
    with pytest.raises(ValueError, match="SHA256 is identical"):
        sm.verify_release_images(imgs)

    # Bad vendor_boot magic MUST fail
    (imgs / "vendor_boot.img").write_bytes(b"BADMAGIC" + b"patched_fstab__")
    with pytest.raises(ValueError, match="VNDRBOOT"):
        sm.verify_release_images(imgs)


def test_patch_framework_transparent_hook_report():
    summaries = [
        {
            "jar": "/tmp/framework.jar",
            "target_kind": "framework",
            "patched_dexes": ["classes.dex"],
            "hooks_injected_as": "classes7.dex",
            "results": [
                pf.PatchResult(
                    "/tmp/ApkSignatureVerifier.smali",
                    ["getMinimumSignatureSchemeVersionForTargetSdk(I)I", "verify(ParseTypeImpl,String,int)"],
                    [],
                ),
                pf.PatchResult(
                    "/tmp/SigningDetails.smali",
                    ["checkCapability(SigningDetails,I)Z"],
                    [],
                ),
                pf.PatchResult(
                    "/tmp/CrossWindowBlurListeners.smali",
                    ["isCrossWindowBlurEnabled()Z"],
                    [],
                ),
                pf.PatchResult(
                    "/tmp/Instrumentation.smali",
                    ["newApplication(Class,Context)Application"],
                    [],
                ),
                pf.PatchResult(
                    "/tmp/ApplicationPackageManager.smali",
                    ["hasSystemFeature(String,I)Z"],
                    [],
                ),
                pf.PatchResult(
                    "/tmp/AndroidKeyStoreSpi.smali",
                    ["engineGetCertificateChain(String)[Certificate"],
                    [],
                ),
            ],
        },
        {
            "jar": "/tmp/services.jar",
            "target_kind": "services",
            "patched_dexes": ["classes.dex"],
            "hooks_injected_as": None,
            "results": [
                pf.PatchResult("/tmp/WindowState.smali", ["isSecureLocked()Z"], []),
                pf.PatchResult("/tmp/MiuiFreeFormManagerService.smali", ["getMaxMiuiFreeFormStackCount(I)I"], []),
                pf.PatchResult(
                    "/tmp/PackageManagerServiceUtils.smali",
                    ["checkDowngrade(PackageStateInternal,AndroidPackage)V", "verifySignatures(...)Z", "compareSignatures(...)I"],
                    [],
                ),
                pf.PatchResult("/tmp/VerifyingSession.smali", ["isVerificationEnabled(I)Z"], []),
                pf.PatchResult("/tmp/AppsFilterBase.smali", ["shouldFilterApplication(Object,ILObject,Object,I)Z"], []),
                pf.PatchResult(
                    "/tmp/ActivityTaskManagerService.smali",
                    ["setLastResumedActivityUncheckLocked(Lcom/android/server/wm/ActivityRecord;Ljava/lang/String;)V"],
                    [],
                ),
            ],
        },
    ]
    report = pf.format_hook_report(summaries)
    assert "[MISS]" not in report
    assert f"Rule Groups: {len(pf.HOOK_RULES)} (Single Source of Truth: HOOK_RULES)" in report
    assert "smali_files=6 applied=7 skipped=0 missed=0" in report
    assert "smali_files=6 applied=8 skipped=0 missed=0" in report
    assert "[NOTE] App-hide scope:" in report
    assert (
        f"Summary: jars=2 smali_files=12 applied=15 skipped=0 missed=0 hit=15 skip=0 miss=0 "
        f"rule_groups={len(pf.HOOK_RULES)} matched_entries=15 applied_methods=15"
    ) in report
    for expected in (
        "[HIT ] ApkSignatureVerifier.getMinimumSignatureSchemeVersionForTargetSdk",
        "[HIT ] ApkSignatureVerifier.verify",
        "[HIT ] SigningDetails.checkCapability",
        "[HIT ] CrossWindowBlurListeners.isCrossWindowBlurEnabled",
        "[HIT ] Instrumentation.newApplication",
        "[HIT ] ApplicationPackageManager.hasSystemFeature",
        "[HIT ] AndroidKeyStoreSpi.engineGetCertificateChain",
        "[HIT ] WindowState.isSecureLocked",
        "[HIT ] MiuiFreeFormManagerService.getMaxMiuiFreeFormStackCount",
        "[HIT ] PackageManagerServiceUtils.checkDowngrade",
        "[HIT ] PackageManagerServiceUtils.verifySignatures",
        "[HIT ] PackageManagerServiceUtils.compareSignatures",
        "[HIT ] VerifyingSession.isVerificationEnabled",
        "[HIT ] AppsFilterBase.shouldFilterApplication",
        "[HIT ] ActivityTaskManagerService.setLastResumedActivityUncheckLocked",
    ):
        assert expected in report, f"Missing expected summary line: {expected}"


def test_build_rom_phase1_switches_dry_run(tmp_path: Path):
    dummy_dir = tmp_path / "rom_dir"
    dummy_dir.mkdir()
    out = subprocess.check_output(
        [
            str(REPO_ROOT / "build_rom.sh"),
            "--input", str(dummy_dir),
            "--no-framework-patch",
            "--no-debloat",
            "--fast-build",
            "--reuse-extracted",
            "--dry-run",
        ],
        text=True,
    )
    assert "EROFS Comp      : lz4 (fast-build=1)" in out
    assert "Reuse Extracted : 1" in out
    assert "Debloat         : SKIPPED" in out
    assert "Framework Patch : SKIPPED" in out


def test_flash_rom_sh_verify_binary_headers_no_full_read_bytes():
    """Prevent WSL OOM on 10-14 GB super.img: verify_binary_headers must NEVER call p.read_bytes()."""
    import re
    sh_txt = (REPO_ROOT / "flash_rom.sh").read_text(encoding="utf-8")
    m = re.search(r"verify_binary_headers\(\)\s*\{.*?\n\}", sh_txt, re.DOTALL)
    assert m is not None, "verify_binary_headers() not found in flash_rom.sh"
    body = m.group(0)
    assert "p.read_bytes(" not in body, "verify_binary_headers must NOT read full super.img via p.read_bytes()"
    assert 'p.open("rb")' in body
    assert "rf.read(124)" in body


def test_flash_rom_sh_fb_getvar_exact_key_rejects_failed_lines(tmp_path: Path):
    """fb_getvar must NOT match 'getvar:foo FAILED (remote: ...)' as a valid value."""
    import re
    sh_txt = (REPO_ROOT / "flash_rom.sh").read_text(encoding="utf-8")
    m = re.search(r"fb_getvar\(\)\s*\{.*?\n\}", sh_txt, re.DOTALL)
    assert m is not None, "fb_getvar() not found in flash_rom.sh"
    fn_def = m.group(0)

    mock_bin = tmp_path / "mock_bin"
    mock_bin.mkdir()
    mock_fb = mock_bin / "fastboot"
    mock_fb.write_text(
        "#!/usr/bin/env bash\n"
        "if [[ \"$1\" == \"getvar\" ]]; then\n"
        "  case \"$2\" in\n"
        "    foo) echo \"getvar:foo FAILED (remote: 'GetVar Variable Not found')\" >&2; exit 1 ;;\n"
        "    product) echo \"(bootloader) product: nezha\" >&2; echo \"Finished. Total time: 0.001s\" >&2 ;;\n"
        "    has-slot:vbmeta_vendor) echo \"has-slot:vbmeta_vendor: yes\" >&2 ;;\n"
        "  esac\n"
        "fi\n",
        encoding="utf-8",
    )
    mock_fb.chmod(0o755)

    test_script = (
        "set -euo pipefail\n"
        f"export PATH=\"{mock_bin}:$PATH\"\n"
        "FASTBOOT_SERIAL=()\n"
        f"{fn_def}\n"
        "printf 'FOO=[%s]\\n' \"$(fb_getvar foo)\"\n"
        "printf 'PROD=[%s]\\n' \"$(fb_getvar product)\"\n"
        "printf 'SLOT=[%s]\\n' \"$(fb_getvar has-slot:vbmeta_vendor)\"\n"
    )
    out = subprocess.check_output(["bash", "-c", test_script], text=True)
    assert "FOO=[]" in out, f"Expected empty string for FAILED getvar, got: {out}"
    assert "PROD=[nezha]" in out, f"Expected nezha for (bootloader) product, got: {out}"
    assert "SLOT=[yes]" in out, f"Expected yes for has-slot:vbmeta_vendor, got: {out}"


def test_install_ksu_modules_has_zygisk_conflict_and_clean_boot_guard():
    for rel in ("scripts/install_ksu_modules.sh", "install_ksu_modules.ps1"):
        txt = (REPO_ROOT / rel).read_text(encoding="utf-8-sig")
        for kw in ("ZygiskNext", "ReZygisk", "NeoZygisk", "Shamiko", "純淨系統", "*TEESimulator*.zip"):
            assert kw in txt, f"{rel} missing expected keyword: {kw}"

    ps1_txt = (REPO_ROOT / "install_ksu_modules.ps1").read_text(encoding="utf-8-sig")
    assert 'su -c sh' in ps1_txt, "install_ksu_modules.ps1 must pipe POSIX sh via 'su -c sh'"
    assert r'\"\$d\"' not in ps1_txt, "install_ksu_modules.ps1 must NOT pass fragile nested quotes to adb.exe"


def test_battery_watchdog_service_declared_in_manifest():
    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert 'android:name=".BatteryWatchdogService"' in manifest_txt
    assert 'android:foregroundServiceType="specialUse"' in manifest_txt
    assert 'android:value="battery_charge_watchdog"' in manifest_txt
    assert "ACTION_POWER_DISCONNECTED" not in manifest_txt, (
        "Static ACTION_POWER_DISCONNECTED is dropped on Android 14-17; must be dynamically registered in BatteryWatchdogService"
    )
    svc_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "BatteryWatchdogService.java").read_text(encoding="utf-8")
    assert "ACTION_POWER_DISCONNECTED" in svc_txt
    assert "ACTION_BATTERY_CHANGED" in svc_txt
    assert "registerReceiver(" in svc_txt
    assert "stopSelf()" in svc_txt


def test_final_release_app_and_oneclick_hardening():
    import re

    bat_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "BatteryChargeHelper.java").read_text(encoding="utf-8")
    assert "pkill -f nezha_charge_limit.sh" not in bat_txt, "Bare pkill -f causes su -c self-kill"
    assert "/data/adb/nezha_charge_limit.pid" in bat_txt
    assert "pkill -f '[n]ezha_charge_limit.sh'" in bat_txt
    assert "nohup sh " not in bat_txt, "Legacy polling shell daemon replaced by event-driven BatteryWatchdogService"
    assert "rawCur / 1000.0f" in bat_txt
    assert "ua / 1000.0f" in bat_txt

    int_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityHelper.java").read_text(encoding="utf-8")
    assert "<!doctype" in int_txt and "<!entity" in int_txt
    assert re.search(
        r"try\s*\{\s*factory\.setFeature\(\"http://apache\.org/xml/features/disallow-doctype-decl\",\s*true\);\s*\}\s*catch\s*\(Throwable",
        int_txt,
        re.DOTALL,
    ), "disallow-doctype-decl must be wrapped in try/catch for Android Harmony/Expat XML parser"

    priv_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "PrivilegedHelper.java").read_text(encoding="utf-8")
    assert "SuExecutor.execRoot" in priv_txt
    su_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java").read_text(encoding="utf-8")
    assert "DEFAULT_TIMEOUT_MS = 20_000L" in su_txt
    assert "waitFor(timeoutMs, TimeUnit.MILLISECONDS)" in su_txt
    assert "destroyForcibly()" in su_txt

    rescue_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "RescueHelper.java").read_text(encoding="utf-8")
    assert "pkill -f com.android.systemui" not in rescue_txt
    assert "pkill -x com.android.systemui" in rescue_txt

    wsl_txt = (REPO_ROOT / "scripts" / "wsl_oneclick.sh").read_text(encoding="utf-8")
    assert re.search(r"for bin in [^\n]*\bmagiskboot\b", wsl_txt), "wsl_oneclick.sh must check magiskboot"

    ps1_txt = (REPO_ROOT / "scripts" / "OneClick_Build_Nezha.ps1").read_text(encoding="utf-8-sig")
    assert "Check_ROM_Before_Flash.bat" in ps1_txt
    assert "PREFLASH_VERIFIED.json" in ps1_txt


def test_verify_rom_package_wsl_bad_address_dual_track_fallback(tmp_path: Path):
    """When simg2img fails with WSL 'Bad address', verify_rom_package.py must fall back to native Python sparse header + SHA256 and issue PREFLASH_VERIFIED.json."""
    import hashlib
    import json
    import struct
    import verify_rom_package as vrp

    rel = tmp_path / "release"
    imgs = rel / "images"
    imgs.mkdir(parents=True)

    # Valid Android Sparse header (28 bytes: magic=0xED26FF3A, v1.0, hdr=28, chunk_hdr=12, blk=4096, blks=1024, chunks=1)
    sparse_hdr = struct.pack("<IHHHHIIII", 0xED26FF3A, 1, 0, 28, 12, 4096, 1024, 1, 0)
    (imgs / "super.img").write_bytes(sparse_hdr + b"\x00" * 64)
    (imgs / "vbmeta.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs / "vbmeta_system.img").write_bytes(b"AVB0" + b"\x00" * 120)
    (imgs / "init_boot_stock.img").write_bytes(b"ANDROID!" + b"stock_init")
    (imgs / "init_boot.img").write_bytes(b"ANDROID!" + b"ksu_patched")
    (imgs / "vendor_boot_stock.img").write_bytes(b"VNDRBOOT" + b"stock_vb")
    (imgs / "vendor_boot.img").write_bytes(b"VNDRBOOT" + b"patched_vb")

    # Write matching SHA256SUMS.txt
    sum_lines = []
    for f in sorted(imgs.glob("*.img")):
        h = hashlib.sha256(f.read_bytes()).hexdigest()
        sum_lines.append(f"{h}  {f.name}")
    (rel / "SHA256SUMS.txt").write_text("\n".join(sum_lines) + "\n", encoding="utf-8")

    # Create mock tools dir where simg2img fails with WSL 'error: file_write: write: Bad address'
    mock_tools = tmp_path / "tools"
    mock_tools.mkdir()
    fake_simg = mock_tools / "simg2img"
    fake_simg.write_text("#!/usr/bin/env bash\necho 'error: file_write: write: Bad address' >&2\nexit 255\n", encoding="utf-8")
    fake_simg.chmod(0o755)
    fake_lp = mock_tools / "lpunpack"
    fake_lp.write_text("#!/usr/bin/env bash\nexit 0\n", encoding="utf-8")
    fake_lp.chmod(0o755)

    rep = vrp.run_verification(rel, mock_tools)
    assert rep.failed_count == 0, f"Expected 0 FAIL with Bad address dual-track fallback, got: {rep.items}"
    passport = rel / "PREFLASH_VERIFIED.json"
    assert passport.is_file(), "PREFLASH_VERIFIED.json must be issued on dual-track fallback pass"
    assert json.loads(passport.read_text(encoding="utf-8"))["status"] == "PASS"

    # Negative check: corrupt SHA256SUMS.txt -> fallback MUST FAIL and NOT issue passport
    (rel / "SHA256SUMS.txt").write_text("0" * 64 + "  super.img\n", encoding="utf-8")
    rep_bad = vrp.run_verification(rel, mock_tools)
    assert rep_bad.failed_count > 0
    assert not passport.exists()


def test_selinux_merge_load_stock_fs_config_preserves_dotfiles(tmp_path: Path):
    import selinux_merge as sm

    cfg = tmp_path / "stock_fs_config"
    cfg.write_text(
        "/ 0 0 0755\n"
        "./.keep 0 0 0644\n"
        "./etc/.gitkeep 0 0 0644\n",
        encoding="utf-8",
    )
    entries = sm._parse_stock_fs_config(cfg)
    assert ".keep" in entries, f"Leading dot stripped from .keep! Got: {entries}"
    assert "etc/.gitkeep" in entries
    assert "keep" not in entries


def test_oneclick_ps1_wsl_location_menu_and_bom():
    ps1 = REPO_ROOT / "scripts" / "OneClick_Build_Nezha.ps1"
    raw = ps1.read_bytes()
    assert raw.startswith(b"\xef\xbb\xbf"), "OneClick_Build_Nezha.ps1 must have UTF-8 BOM"
    assert b"\r\n" in raw
    txt = raw.decode("utf-8-sig")
    for kw in ("D:\\WSL\\Ubuntu", "F:\\WSL\\Ubuntu", "--location", "自訂路徑", "預設 C 槽"):
        assert kw in txt, f"OneClick_Build_Nezha.ps1 missing WSL location option: {kw}"


def test_setup_nezha_control_sh_deploys_app_cleans_privapp_and_creates_helper(tmp_path: Path):
    ext = tmp_path / "extracted"
    (ext / "system_ext" / "etc" / "permissions").mkdir(parents=True)
    (ext / "system_ext" / "priv-app" / "NezhaControl").mkdir(parents=True)
    stale_xml = ext / "system_ext" / "etc" / "permissions" / "privapp-permissions-nezha.xml"
    stale_xml.write_text("<permissions/>", encoding="utf-8")
    stale_apk = ext / "system_ext" / "priv-app" / "NezhaControl" / "NezhaControl.apk"
    stale_apk.write_bytes(b"OLD")

    subprocess.check_call([
        "bash",
        str(REPO_ROOT / "scripts" / "setup_nezha_control.sh"),
        "--extracted-dir", str(ext),
        "--apk", str(REPO_ROOT / "extras" / "apks" / "NezhaControl.apk"),
    ])

    assert (ext / "system_ext" / "app" / "NezhaControl" / "NezhaControl.apk").is_file()
    assert not stale_xml.exists(), "Stale privapp-permissions-nezha.xml must be removed"
    assert not stale_apk.exists(), "Stale priv-app/NezhaControl must be removed"

    helper = ext / "system_ext" / "bin" / "nezha_control_helper"
    assert helper.is_file()
    assert (helper.stat().st_mode & 0o111) != 0, "nezha_control_helper must be executable"
    htxt = helper.read_text(encoding="utf-8")
    assert "/sys/class/xm_power/charger/charge_interface/charge_enable" in htxt
    assert "pm disable-user --user 0" in htxt
    assert "pm enable" in htxt
    subprocess.check_call(["sh", "-n", str(helper)])


def test_rom_native_spoof_blacklist_pixel_xl_and_dex_v040():
    # 1. Verify compiled nezha_hooks.dex is valid DEX v040 (112-byte header) and bundles all 4 classes
    dex_bytes = (REPO_ROOT / "scripts" / "hooks" / "nezha_hooks.dex").read_bytes()
    pf.verify_dex_header(dex_bytes, "nezha_hooks.dex")
    for desc in (
        b"Lcom/nezha/hooks/NezhaHooks;",
        b"Lcom/nezha/util/NezhaPropsUtils;",
        b"Lcom/nezha/attest/NezhaKeyboxProvider;",
        b"Lcom/nezha/attest/NezhaKeyboxChainGenerator;",
    ):
        assert desc in dex_bytes, f"Missing {desc!r} in nezha_hooks.dex"

    # 2. Verify hardcoded blacklist in BOTH framework NezhaPropsUtils.java and UI SpoofHelper.java
    required_blacklist = (
        "android",
        "system_server",
        "com.android.systemui",
        "com.android.settings",
        "com.miui.securitycenter",
        "com.xiaomi.finddevice",
        "com.miui.home",
        "com.google.android.gms",
        "com.android.vending",
    )
    for rel in ("scripts/hooks/NezhaPropsUtils.java", "app/src/com/nezha/control/SpoofHelper.java"):
        txt = (REPO_ROOT / rel).read_text(encoding="utf-8")
        for pkg in required_blacklist:
            assert f'"{pkg}"' in txt, f"{rel} missing protected spoof blacklist package: {pkg}"
    props_txt = (REPO_ROOT / "scripts" / "hooks" / "NezhaPropsUtils.java").read_text(encoding="utf-8")
    assert "NEXUS_PRELOAD" in props_txt
    assert "PIXEL_2026_EXPERIENCE" in props_txt
    assert "catch (Throwable" in props_txt

    # 3. Verify Smali hooks for Instrumentation.newApplication & ApplicationPackageManager.hasSystemFeature
    sample_inst = (
        ".class public Landroid/app/Instrumentation;\n"
        ".method public static newApplication(Ljava/lang/Class;Landroid/content/Context;)Landroid/app/Application;\n"
        "    .locals 1\n"
        "    const/4 v0, 0x0\n"
        "    return-object v0\n"
        ".end method\n"
    )
    p1, app1, _ = pf.patch_instrumentation_smali(sample_inst)
    assert len(app1) == 1
    assert "invoke-static {p1}, Lcom/nezha/util/NezhaPropsUtils;->setProps(Landroid/content/Context;)V" in p1
    _, app2, sk2 = pf.patch_instrumentation_smali(p1)
    assert not app2 and len(sk2) == 1  # idempotent

    sample_apm = (
        ".class public Landroid/app/ApplicationPackageManager;\n"
        ".method public hasSystemFeature(Ljava/lang/String;I)Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x0\n"
        "    return v0\n"
        ".end method\n"
    )
    p3, app3, _ = pf.patch_application_package_manager_smali(sample_apm)
    assert len(app3) == 1
    assert ".locals 1" in p3
    assert "Lcom/nezha/util/NezhaPropsUtils;->checkSystemFeatureOverride(Ljava/lang/String;)I" in p3
    _, app4, sk4 = pf.patch_application_package_manager_smali(p3)
    assert not app4 and len(sk4) == 1


def test_rom_native_keybox_smali_hook_and_validator():
    sample_ks = (
        ".class public Landroid/security/keystore2/AndroidKeyStoreSpi;\n"
        ".method public engineGetCertificateChain(Ljava/lang/String;)[Ljava/security/cert/Certificate;\n"
        "    .locals 1\n"
        "    const/4 v0, 0x0\n"
        "    return-object v0\n"
        ".end method\n"
    )
    patched, applied, _ = pf.patch_android_keystore_spi_smali(sample_ks)
    assert len(applied) == 1
    assert "Lcom/nezha/attest/NezhaKeyboxProvider;->interceptCertificateChain(Ljava/lang/String;[Ljava/security/cert/Certificate;)[Ljava/security/cert/Certificate;" in patched
    _, app2, sk2 = pf.patch_android_keystore_spi_smali(patched)
    assert not app2 and len(sk2) == 1

    # Verify IntegrityHelper XML + PEM validation & backup/restore invariants
    ih_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityHelper.java").read_text(encoding="utf-8")
    for kw in (
        "/data/system/nezha_keybox.xml",
        "/data/system/nezha_keybox.xml.bak",
        "persist.sys.nezha.keybox_enable",
        "<AndroidAttestation",
        "<Keybox",
        "<PrivateKey",
        "<CertificateChain",
        "BEGIN CERTIFICATE",
        "decodePotentialBase64Xml",
        "am force-stop com.google.android.gms.unstable",
    ):
        assert kw in ih_txt, f"IntegrityHelper.java missing required ROM-native Keybox feature: {kw}"


def test_rom_native_system_app_core_protection_lock():
    dm_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DebloatManagerActivity.java").read_text(encoding="utf-8")
    required_core = (
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.settings",
        "com.xiaomi.finddevice",
        "com.xiaomi.powerkeeper",
        "com.miui.securitycenter",
        "com.xiaomi.xmsf",
        "com.xiaomi.account",
        "com.miui.global.packageinstaller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
        "com.miui.home",
    )
    for pkg in required_core:
        assert f'"{pkg}"' in dm_txt, f"DebloatManagerActivity.java missing locked core package: {pkg}"
    assert "pm disable-user --user 0" in dm_txt
    assert "pm uninstall -k --user 0" in dm_txt
    assert "cmd package install-existing" in dm_txt


def test_rom_native_install_scan_bypass_and_skip_flags():
    sample_vs = (
        ".class final Lcom/android/server/pm/VerifyingSession;\n"
        ".method private isVerificationEnabled()Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x1\n"
        "    return v0\n"
        ".end method\n"
    )
    p_vs, app_vs, _ = pf.patch_verifying_session_smali(sample_vs)
    assert len(app_vs) == 1
    assert "Lcom/nezha/hooks/NezhaHooks;->isSkipInstallScan()Z" in p_vs

    sample_miui = (
        ".class public Lcom/android/server/pm/PackageManagerServiceStubImpl;\n"
        ".method public isNeedCheckApk()Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x1\n"
        "    return v0\n"
        ".end method\n"
    )
    p_miui, app_miui, _ = pf.patch_miui_pm_stub_smali(sample_miui)
    assert len(app_miui) == 1
    assert "Lcom/nezha/hooks/NezhaHooks;->isSkipInstallScan()Z" in p_miui

    inst_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "InstallerHelper.java").read_text(encoding="utf-8")
    assert "detectVerifiedNativeFallback" in inst_txt
    assert "application/vnd.android.package-archive" in inst_txt
    assert "package_verifier_enable" in inst_txt
    assert "miui_install_verify" in inst_txt
    assert "security_scan_before_install" in inst_txt

    build_txt = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    for flag in ("--skip-spoof", "--skip-keybox", "--skip-install-bypass"):
        assert flag in build_txt, f"build_rom.sh missing independent isolation flag: {flag}"


def test_keybox_chain_generator_x509_der_and_verify_ec_and_rsa(tmp_path: Path):
    """Real JVM cryptographic test: compile NezhaKeyboxChainGenerator and verify EC & RSA X.509 DER parsing + cert.verify(issuerPubKey) + challenge round-trip."""
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    (src_dir / "android" / "os").mkdir(parents=True)
    cls_dir.mkdir(parents=True)

    # Minimal android.os.Build stub for host JVM execution
    (src_dir / "android" / "os" / "Build.java").write_text(
        "package android.os;\n"
        "public class Build {\n"
        "  public static class VERSION {\n"
        "    public static final String RELEASE = \"16\";\n"
        "    public static final String SECURITY_PATCH = \"2026-12-05\";\n"
        "  }\n"
        "}\n",
        encoding="utf-8",
    )

    harness = src_dir / "TestKeyboxGen.java"
    harness.write_text(
        """
import com.nezha.attest.NezhaKeyboxChainGenerator;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Collections;

public class TestKeyboxGen {
    public static void main(String[] args) throws Exception {
        // Test 1: EC P-256 (SHA256withECDSA)
        KeyPairGenerator ecKpg = KeyPairGenerator.getInstance("EC");
        ecKpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecIssuer = ecKpg.generateKeyPair();
        KeyPair ecSubject = ecKpg.generateKeyPair();
        runRoundTrip("EC", ecIssuer, ecSubject);

        // Test 2: RSA 2048 (SHA256withRSA)
        KeyPairGenerator rsaKpg = KeyPairGenerator.getInstance("RSA");
        rsaKpg.initialize(2048);
        KeyPair rsaIssuer = rsaKpg.generateKeyPair();
        KeyPair rsaSubject = rsaKpg.generateKeyPair();
        runRoundTrip("RSA", rsaIssuer, rsaSubject);

        System.out.println("KEYBOX_CRYPTO_ROUNDTRIP_OK");
    }

    private static void runRoundTrip(String alg, KeyPair issuer, KeyPair subject) throws Exception {
        // Bootstrap a real self-signed issuer X509Certificate using keytool-free sun/java or first-pass seed
        // Build a valid self-signed X509 issuer cert via a tiny X509 helper or generateChain bootstrap
        X509Certificate bootstrap = buildSelfSigned(alg, issuer);
        X509Certificate origLeaf = buildSelfSigned(alg, subject);

        NezhaKeyboxChainGenerator.KeyboxMaterial mat =
                new NezhaKeyboxChainGenerator.KeyboxMaterial(alg, issuer.getPrivate(), Collections.singletonList(bootstrap));
        byte[] challenge = ("nezha-challenge-" + alg).getBytes(StandardCharsets.UTF_8);

        Certificate[] chain = NezhaKeyboxChainGenerator.generateChain(origLeaf, mat, challenge);
        if (chain == null || chain.length != 2) {
            throw new AssertionError("Expected chain length 2 for " + alg);
        }

        // Re-parse DER via standard CertificateFactory & cryptographically verify signature against issuer public key
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate parsedLeaf = (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(chain[0].getEncoded())
        );
        parsedLeaf.verify(issuer.getPublic());
        parsedLeaf.checkValidity();

        // Verify Android KeyDescription OID 1.3.6.1.4.1.11129.2.1.17 & exact challenge round-trip
        byte[] extracted = NezhaKeyboxChainGenerator.extractChallengeFromLeaf(parsedLeaf);
        if (!Arrays.equals(challenge, extracted)) {
            throw new AssertionError("Attestation challenge round-trip mismatch for " + alg);
        }
    }

    private static X509Certificate buildSelfSigned(String alg, KeyPair kp) throws Exception {
        // Use a minimal 1-cert wrapper around NezhaKeyboxChainGenerator by passing a dummy X509 with valid DN/SPKI
        // Generate via Java's keytool into a temp PKCS12? Even simpler: use a real self-signed cert via keytool!
        java.io.File ks = java.io.File.createTempFile("nezha_ca_", ".p12");
        ks.delete();
        String keyalg = "EC".equals(alg) ? "EC" : "RSA";
        String keysize = "EC".equals(alg) ? "256" : "2048";
        Process p = new ProcessBuilder(
                "keytool", "-genkeypair", "-alias", "ca",
                "-keyalg", keyalg, "-keysize", keysize,
                "-dname", "CN=NezhaTestCA-" + alg,
                "-validity", "365",
                "-storetype", "PKCS12",
                "-keystore", ks.getAbsolutePath(),
                "-storepass", "changeit"
        ).redirectErrorStream(true).start();
        if (p.waitFor() != 0) throw new RuntimeException("keytool failed");
        java.security.KeyStore store = java.security.KeyStore.getInstance("PKCS12");
        try (java.io.FileInputStream fis = new java.io.FileInputStream(ks)) {
            store.load(fis, "changeit".toCharArray());
        }
        ks.delete();
        X509Certificate cert = (X509Certificate) store.getCertificate("ca");
        // For issuer we want matching private key, so when kp is issuer we override with store's key in caller?
        // Actually we can just return cert whose subject/publicKey matches store, and sign with kp!
        //Wait: cert.getPublicKey() is store's key, while origLeaf only needs getPublicKey() and issuerCert only needs getSubjectX500Principal()!
        return cert;
    }
}
""",
        encoding="utf-8",
    )

    subprocess.check_call([
        "javac", "--release", "11",
        "-d", str(cls_dir),
        str(src_dir / "android" / "os" / "Build.java"),
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaKeyboxChainGenerator.java"),
        str(harness),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestKeyboxGen"], text=True)
    assert "KEYBOX_CRYPTO_ROUNDTRIP_OK" in out


def test_settings_secure_selinux_enforcing_carrier():
    for rel, keys in (
        ("scripts/hooks/NezhaPropsUtils.java", ("Settings.Secure.getString", "nezha_spoof_config", "nezha_pif_config")),
        ("scripts/hooks/NezhaKeyboxProvider.java", ("Settings.Secure.getString", "ActivityThread.currentApplication()", "nezha_keybox_xml", "nezha_keybox_targets")),
        ("app/src/com/nezha/control/SpoofHelper.java", ("settings put secure", "nezha_spoof_config")),
        ("app/src/com/nezha/control/IntegrityHelper.java", ("settings put secure", "nezha_keybox_xml", "nezha_keybox_targets", "nezha_keybox.xml.bak")),
    ):
        txt = (REPO_ROOT / rel).read_text(encoding="utf-8")
        for kw in keys:
            assert kw in txt, f"{rel} missing Settings.Secure SELinux-safe carrier keyword: {kw}"


def test_miui_services_conditional_art_cache_cleanup(tmp_path: Path):
    sys_root = tmp_path / "system"
    ext_fw = tmp_path / "system_ext" / "framework"
    (sys_root / "system" / "framework" / "oat" / "arm64").mkdir(parents=True)
    (ext_fw / "oat" / "arm64").mkdir(parents=True)

    miui_odex = ext_fw / "oat" / "arm64" / "miui-services.odex"
    miui_fsv = ext_fw / "miui-services.jar.fsv_meta"
    miui_odex.write_bytes(b"odex")
    miui_fsv.write_bytes(b"fsv")

    # When clean_miui_services=False, stock miui-services caches MUST remain untouched
    pf.clean_art_caches(sys_root, clean_miui_services=False)
    assert miui_odex.is_file()
    assert miui_fsv.is_file()

    # When clean_miui_services=True, miui-services caches MUST be removed
    pf.clean_art_caches(sys_root, clean_miui_services=True)
    assert not miui_odex.exists()
    assert not miui_fsv.exists()


def test_build_tweaks_art_usap_props_and_no_slow_first_boot():
    prop_text = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    kv = {}
    for raw in prop_text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        kv[k.strip()] = v.strip()

    expected_art_usap = {
        "pm.dexopt.bg-dexopt": "speed-profile",
        "pm.dexopt.shared": "speed",
        "dalvik.vm.dex2oat-threads": "6",
        "dalvik.vm.background-dex2oat-threads": "4",
        "pm.dexopt.bg-dexopt.concurrency": "2",
        "dalvik.vm.usap_pool_enabled": "true",
        "dalvik.vm.usap_pool_size_max": "3",
        "dalvik.vm.usap_pool_size_min": "1",
        "dalvik.vm.usap_refill_threshold": "1",
    }
    for k, val in expected_art_usap.items():
        assert kv.get(k) == val, f"Missing or mismatched ART/USAP property {k}: got {kv.get(k)!r}"

    # Must NEVER set first-boot / boot-after-ota / boot-after-mainline-update to speed or everything
    for slow_key in (
        "pm.dexopt.first-boot",
        "pm.dexopt.boot-after-ota",
        "pm.dexopt.boot-after-mainline-update",
    ):
        assert kv.get(slow_key, "verify").lower() not in ("speed", "everything")

    import verify_rom_package as vrp
    violations = vrp.verify_build_prop_content(prop_text, "config/build_tweaks.prop", strict_tweaks_file=True)
    assert violations == [], f"Unexpected violations in config/build_tweaks.prop: {violations}"


def test_verify_build_prop_content_guards_iron_rule_5_and_first_boot():
    import verify_rom_package as vrp

    tweaks_text = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    stock_xiaomi_prop = (
        "# Stock Xiaomi product build.prop\n"
        "ro.product.build.fingerprint=Xiaomi/nezha_global/nezha:17/BP4A.250605.031.A3/OS4.0.3.0.XPAMIXM:user/release-keys\n"
        "ro.build.tags=release-keys\n"
        "ro.build.type=user\n"
        "ro.debuggable=0\n"
        "ro.secure=1\n"
        "pm.dexopt.first-boot=verify\n"
        "\n"
        "# --- Nezha ROM Kitchen Safe Tweaks ---\n"
        + "\n".join(
            ln.strip()
            for ln in tweaks_text.splitlines()
            if ln.strip() and not ln.strip().startswith("#") and "=" in ln
        )
        + "\n"
    )
    assert vrp.verify_build_prop_content(stock_xiaomi_prop, "product_a/etc/build.prop") == []

    # Reject first-boot / boot-after-ota / boot-after-mainline-update set to speed or everything
    for bad_key, bad_val in (
        ("pm.dexopt.first-boot", "speed"),
        ("pm.dexopt.boot-after-ota", "everything"),
        ("pm.dexopt.boot-after-mainline-update", "speed"),
    ):
        bad = stock_xiaomi_prop + f"{bad_key}={bad_val}\n"
        v = vrp.verify_build_prop_content(bad, "product_a/etc/build.prop")
        assert v, f"Expected failure for {bad_key}={bad_val}"

    # Reject Iron Rule 5 violations in Nezha Tweaks block or global spoofed flags
    for bad_line in (
        "ro.build.fingerprint=google/marlin/marlin:10/QP1A:user/release-keys",
        "ro.boot.verifiedbootstate=green",
        "ro.debuggable=1",
    ):
        bad = stock_xiaomi_prop + bad_line + "\n"
        v = vrp.verify_build_prop_content(bad, "product_a/etc/build.prop")
        assert v, f"Expected Iron Rule 5 rejection for {bad_line}"


def test_build_rom_skip_art_tweaks_flag_and_dedup(tmp_path: Path):
    import re
    dummy_in = tmp_path / "stock_rom"
    dummy_in.mkdir()
    res = subprocess.run(
        [
            "bash",
            str(REPO_ROOT / "build_rom.sh"),
            "--input",
            str(dummy_in),
            "--skip-art-tweaks",
            "--dry-run",
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    assert "ART/USAP Tweaks : SKIPPED" in res.stdout

    # Verify Step 6 embedded Python handles SKIP_ART_TWEAKS and strict deduplication
    build_sh_txt = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    assert '--skip-art-tweaks' in build_sh_txt
    m = re.search(
        r'"\$\{PYTHON3_BIN\}" - "\$\{TWEAKS_PROP\}" "\$\{TARGET_PROP\}" "\$\{SKIP_ART_TWEAKS\}"[^\n]*<< \'PYEOF\'\n(.*?)\nPYEOF',
        build_sh_txt,
        re.DOTALL,
    )
    assert m is not None, "Could not locate Step 6 Python script in build_rom.sh"
    step6_py = tmp_path / "step6.py"
    step6_py.write_text(m.group(1), encoding="utf-8")

    # 1. With skip_art=1: ART/USAP keys omitted, duplicates still collapsed
    target1 = tmp_path / "build1.prop"
    target1.write_text(
        "ro.config.media_vol_steps=15\nro.config.media_vol_steps=20\npm.dexopt.shared=verify\n",
        encoding="utf-8",
    )
    subprocess.check_call([sys.executable, str(step6_py), str(REPO_ROOT / "config" / "build_tweaks.prop"), str(target1), "1"])
    out1 = target1.read_text(encoding="utf-8")
    assert out1.count("ro.config.media_vol_steps=") == 1
    assert "ro.config.media_vol_steps=30" in out1
    assert "pm.dexopt.bg-dexopt=" not in out1
    assert "dalvik.vm.usap_pool_enabled=" not in out1

    # 2. With skip_art=0: all 9 ART/USAP keys written and duplicates collapsed
    target2 = tmp_path / "build2.prop"
    target2.write_text(
        "pm.dexopt.shared=verify\npm.dexopt.shared=quicken\ndalvik.vm.dex2oat-threads=4\n",
        encoding="utf-8",
    )
    subprocess.check_call([sys.executable, str(step6_py), str(REPO_ROOT / "config" / "build_tweaks.prop"), str(target2), "0"])
    out2 = target2.read_text(encoding="utf-8")
    assert out2.count("pm.dexopt.shared=") == 1
    assert "pm.dexopt.shared=speed" in out2
    assert "pm.dexopt.bg-dexopt=speed-profile" in out2
    assert "dalvik.vm.usap_pool_enabled=true" in out2


def test_art_optimizer_and_animation_native_implementation():
    art_helper = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ArtOptimizerHelper.java").read_text(encoding="utf-8")
    for required in (
        "pm art dump ",
        "dumpsys package dexopt",
        "pm art dexopt-packages -r bg-dexopt",
        "cmd package bg-dexopt-job",
        "pm art cleanup",
        "pm bg-dexopt-job --cancel",
        "com.miui.home",
        "com.android.systemui",
        "com.android.settings",
        '"pm compile -m "',
        "'[d]exopt-packages'",
    ):
        assert required in art_helper, f"ArtOptimizerHelper.java missing required token: {required}"
    assert "pkill -f dexopt-packages" not in art_helper, "Must avoid bare pkill -f self-kill bug"

    anim_helper = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AnimationHelper.java").read_text(encoding="utf-8")
    for required in (
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
        "miui_home_animation_rate",
        "PRESET_AOSP_CRISP",
        "PRESET_FAST",
        "PRESET_STOCK",
        '"0.75"',
        '"0.5"',
        '"1.0"',
        "am force-stop ",
        "nezha_anim_config",
    ):
        assert required in anim_helper, f"AnimationHelper.java missing required token: {required}"
    assert "pm disable" not in anim_helper and "pm uninstall" not in anim_helper

    receiver = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "BatteryWatchdogReceiver.java").read_text(encoding="utf-8")
    assert "AnimationHelper.applySavedConfigOnBoot" in receiver

    main_act = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "ArtOptimizerActivity.class" in main_act
    assert "FastLaunchActivity.class" in main_act
    assert "HiddenAppsActivity.class" in main_act
    assert "NezhaProps.PROP_FORCE_HIGH_BLUR" in main_act
    assert "NezhaControl v2.8" in main_act


def test_manifest_covers_all_activities_and_intent_targets():
    import re

    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    app_src_dir = REPO_ROOT / "app" / "src"

    # 1. Every *Activity.java and *Service.java (incl. *TileService.java) under app/src must be declared
    activity_classes = sorted(p.stem for p in app_src_dir.rglob("*Activity.java"))
    service_classes = sorted(p.stem for p in app_src_dir.rglob("*Service.java"))
    assert len(activity_classes) >= 12, f"Expected all Control activities, got: {activity_classes}"
    assert "RefreshModeTileService" in service_classes
    assert "PrivateDnsTileService" in service_classes
    assert "TileBypassChargeService" in service_classes
    assert "BypassChargeTileService" not in service_classes
    assert "ScreenshotBypassTileService" in service_classes
    assert "SmartSceneTileService" in service_classes
    assert "NezhaSceneService" in service_classes
    assert len(service_classes) == 20, f"Expected 20 services (2 FGS + 6 existing QS TileServices + 11 .tiles.* QS TileServices + NezhaSceneService), got: {service_classes}"

    # 2. Every Intent(..., XxxActivity.class | XxxService.class) target referenced anywhere in app/src must be declared
    referenced_targets = set(activity_classes) | set(service_classes)
    for java_file in app_src_dir.rglob("*.java"):
        txt = java_file.read_text(encoding="utf-8")
        for m in re.finditer(r"\b([A-Za-z0-9_]+(?:Activity|Service))\.class\b", txt):
            referenced_targets.add(m.group(1))

    for comp in sorted(referenced_targets):
        assert (
            f'android:name=".{comp}"' in manifest_txt
            or f'android:name="com.nezha.control.{comp}"' in manifest_txt
            or f'android:name=".tiles.{comp}"' in manifest_txt
            or f'android:name="com.nezha.control.tiles.{comp}"' in manifest_txt
            or f'android:name=".scene.{comp}"' in manifest_txt
            or f'android:name="com.nezha.control.scene.{comp}"' in manifest_txt
        ), (
            f"Component '{comp}' missing from app/AndroidManifest.xml!"
        )

    tile_block = re.search(
        r'<service[^>]*android:name="\.RefreshModeTileService".*?</service>',
        manifest_txt,
        re.DOTALL,
    )
    assert tile_block is not None, "RefreshModeTileService <service> block missing"
    assert "android.permission.BIND_QUICK_SETTINGS_TILE" in tile_block.group(0)
    assert "android.service.quicksettings.action.QS_TILE" in tile_block.group(0)

    # 3. Verify compiled NezhaControl.apk binary AndroidManifest also declares every Activity & Service
    aapt2 = Path("/opt/android-sdk/build-tools/35.0.0/aapt2")
    apk_path = REPO_ROOT / "extras" / "apks" / "NezhaControl.apk"
    if aapt2.is_file() and apk_path.is_file():
        xmltree = subprocess.check_output(
            [str(aapt2), "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"],
            text=True,
        )
        for comp in sorted(referenced_targets):
            assert (
                f'"{comp}"' in xmltree
                or f'".{comp}"' in xmltree
                or f'"com.nezha.control.{comp}"' in xmltree
                or f'".tiles.{comp}"' in xmltree
                or f'"com.nezha.control.tiles.{comp}"' in xmltree
                or f'".scene.{comp}"' in xmltree
                or f'"com.nezha.control.scene.{comp}"' in xmltree
            ), (
                f"Component '{comp}' missing inside compiled NezhaControl.apk AndroidManifest.xml!"
            )


def test_art_optimizer_dumpsys_empty_section_boundary(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    # Lightweight pure-Java Android SDK stubs so javac+java run on desktop JVM without android.jar Stub! traps
    for rel, code in (
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/Context.java", "package android.content; public class Context { public ContentResolver getContentResolver() { return null; } public android.content.pm.PackageManager getPackageManager() { return null; } }"),
        ("android/content/pm/ApplicationInfo.java", "package android.content.pm; public class ApplicationInfo { public static final int FLAG_SYSTEM = 1; public String packageName; public int flags; }"),
        ("android/content/pm/PackageManager.java", "package android.content.pm; import java.util.*; public class PackageManager { public static final int GET_META_DATA = 128; public List<ApplicationInfo> getInstalledApplications(int f) { return Collections.emptyList(); } public CharSequence getApplicationLabel(ApplicationInfo ai) { return ai.packageName; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class System { public static String getString(ContentResolver c, String k) { return null; } } public static final class Secure { public static String getString(ContentResolver c, String k) { return null; } } public static final class Global { public static String getString(ContentResolver c, String k) { return null; } } }"),
        ("android/os/Looper.java", "package android.os; public class Looper { private static final Looper MAIN = new Looper(); public static Looper getMainLooper() { return MAIN; } public static Looper myLooper() { return null; } }"),
        ("android/util/Log.java", "package android.util; public final class Log { public static int w(String t, String m) { return 0; } public static int e(String t, String m) { return 0; } public static int i(String t, String m) { return 0; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestArtParser.java"
    harness.write_text(
        """
import com.nezha.control.ArtOptimizerHelper;

public class TestArtParser {
    public static void main(String[] args) {
        String realDeviceSample = String.join("\\n",
            "Dexopt state:",
            "  [com.miui.home]",
            "",
            "  [com.miui.mediaeditor]",
            "    path: /product/priv-app/MiuiMediaEditor/MiuiMediaEditor.apk",
            "      arm64: [status=verify] [reason=vdex] [primary-abi]"
        );
        ArtOptimizerHelper.CoreArtStatus realHome =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(realDeviceSample, "com.miui.home", "HyperOS 桌面");
        if (!ArtOptimizerHelper.STATUS_NO_RECORD.equals(realHome.compilerFilter)) {
            throw new AssertionError("Blank-line [com.miui.home] leaked into mediaeditor! got=" + realHome.compilerFilter);
        }
        ArtOptimizerHelper.CoreArtStatus realMedia =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(realDeviceSample, "com.miui.mediaeditor", "相簿編輯");
        if (!"verify".equals(realMedia.compilerFilter) || !"vdex".equals(realMedia.reason)) {
            throw new AssertionError("Unexpected real mediaeditor status=" + realMedia.compilerFilter);
        }

        String dumpsys = String.join("\\n",
            "Dexopt state:",
            "  [com.miui.home]",
            "  [com.miui.mediaeditor]",
            "    path: /product/priv-app/MiuiMediaEditor/MiuiMediaEditor.apk",
            "      arm64: [status=speed-profile] [reason=bg-dexopt] [primary-abi]",
            "        [location is /data/dalvik-cache/arm64/MiuiMediaEditor.odex]",
            "  [com.android.systemui]",
            "    path: /system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk",
            "      arm64: [status=speed] [reason=install]",
            "  [com.android.settings]",
            "    path: /system_ext/priv-app/Settings/Settings.apk",
            "      [location is /system_ext/priv-app/Settings/oat/arm64/Settings.odex]"
        );

        ArtOptimizerHelper.CoreArtStatus home =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(dumpsys, "com.miui.home", "HyperOS 桌面");
        if (!ArtOptimizerHelper.STATUS_NO_RECORD.equals(home.compilerFilter)) {
            throw new AssertionError("Empty [com.miui.home] leaked into next pkg! got=" + home.compilerFilter);
        }

        ArtOptimizerHelper.CoreArtStatus media =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(dumpsys, "com.miui.mediaeditor", "相簿編輯");
        if (!"speed-profile".equals(media.compilerFilter) || !"bg-dexopt".equals(media.reason)) {
            throw new AssertionError("Unexpected mediaeditor status=" + media.compilerFilter + " reason=" + media.reason);
        }

        ArtOptimizerHelper.CoreArtStatus sysui =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(dumpsys, "com.android.systemui", "系統介面");
        if (!"speed".equals(sysui.compilerFilter)) {
            throw new AssertionError("Unexpected systemui status=" + sysui.compilerFilter);
        }

        ArtOptimizerHelper.CoreArtStatus settings =
            ArtOptimizerHelper.parseDumpsysDexoptForPackage(dumpsys, "com.android.settings", "系統設定");
        if (!ArtOptimizerHelper.STATUS_NO_RECORD.equals(settings.compilerFilter)) {
            throw new AssertionError("Settings with only [location is ...] must show NO_RECORD, got=" + settings.compilerFilter);
        }

        System.out.println("ART_PARSER_BOUNDARY_OK");
    }
}
""",
        encoding="utf-8",
    )

    subprocess.check_call([
        "javac", "--release", "11",
        "-d", str(cls_dir),
        str(src_dir / "android" / "content" / "ContentResolver.java"),
        str(src_dir / "android" / "content" / "Context.java"),
        str(src_dir / "android" / "content" / "pm" / "ApplicationInfo.java"),
        str(src_dir / "android" / "content" / "pm" / "PackageManager.java"),
        str(src_dir / "android" / "provider" / "Settings.java"),
        str(src_dir / "android" / "os" / "Looper.java"),
        str(src_dir / "android" / "util" / "Log.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "NezhaProps.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "PrivilegedHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ArtOptimizerHelper.java"),
        str(harness),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestArtParser"], text=True)
    assert "ART_PARSER_BOUNDARY_OK" in out

    # Confirm ArtOptimizerActivity & FastLaunchActivity & HiddenAppsActivity route UI updates via runOnUiThread
    for act_name in ("ArtOptimizerActivity.java", "FastLaunchActivity.java", "HiddenAppsActivity.java"):
        act_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / act_name).read_text(encoding="utf-8")
        assert "runOnUiThread(" in act_txt, f"{act_name} must enforce runOnUiThread for background callbacks"


def test_nezha_hide_utils_filtering_and_safety_rules(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", """package android.os;
import java.util.*;
public final class SystemProperties {
    public static final Map<String, String> MAP = new HashMap<>();
    public static String get(String k, String def) { return MAP.getOrDefault(k, def); }
    public static String get(String k) { return MAP.getOrDefault(k, ""); }
}"""),
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/pm/PackageManager.java", """package android.content.pm;
public class PackageManager {
    public int getPackageUid(String pkg, int flags) throws NameNotFoundException { throw new NameNotFoundException(pkg); }
    public static class NameNotFoundException extends Exception { public NameNotFoundException(String s) { super(s); } }
}"""),
        ("android/content/Context.java", """package android.content;
public class Context {
    private final ContentResolver cr = new ContentResolver();
    public ContentResolver getContentResolver() { return cr; }
    public android.content.pm.PackageManager getPackageManager() { return null; }
}"""),
        ("android/app/Application.java", "package android.app; public class Application extends android.content.Context {}"),
        ("android/app/ActivityThread.java", """package android.app;
public final class ActivityThread {
    public static final Application APP = new Application();
    public static Application currentApplication() { return APP; }
    public static ActivityThread currentActivityThread() { return new ActivityThread(); }
    public android.content.Context getSystemContext() { return APP; }
}"""),
        ("android/provider/Settings.java", """package android.provider;
import android.content.ContentResolver;
import java.util.*;
public final class Settings {
    public static final class Secure {
        public static final Map<String, String> DATA = new HashMap<>();
        public static String getString(ContentResolver cr, String k) { return DATA.get(k); }
    }
}"""),
        ("org/json/JSONArray.java", """package org.json;
import java.util.*;
public class JSONArray {
    final List<String> items = new ArrayList<>();
    public JSONArray(List<String> list) { items.addAll(list); }
    public int length() { return items.size(); }
    public String optString(int idx, String def) { return (idx >= 0 && idx < items.size()) ? items.get(idx) : def; }
    public JSONObject optJSONObject(int idx) { return null; }
}"""),
        ("org/json/JSONObject.java", r"""package org.json;
import java.util.*;
import java.util.regex.*;
public class JSONObject {
    private final List<String> hidden = new ArrayList<>();
    private final Map<String, Boolean> bools = new HashMap<>();
    public JSONObject(String raw) {
        Matcher mArr = Pattern.compile("\"hidden_pkgs\"\\s*:\\s*\\[(.*?)\\]").matcher(raw);
        if (mArr.find()) {
            Matcher ms = Pattern.compile("\"([^\"]+)\"").matcher(mArr.group(1));
            while (ms.find()) hidden.add(ms.group(1));
        }
        Matcher mb = Pattern.compile("\"([a-z_]+)\"\\s*:\\s*(true|false)").matcher(raw);
        while (mb.find()) bools.put(mb.group(1), Boolean.parseBoolean(mb.group(2)));
    }
    public JSONArray optJSONArray(String k) { return "hidden_pkgs".equals(k) ? new JSONArray(hidden) : null; }
    public JSONObject optJSONObject(String k) { return null; }
    public Iterator<String> keys() { return Collections.<String>emptyList().iterator(); }
    public String optString(String k, String def) { return def; }
    public boolean optBoolean(String k, boolean def) { return bools.containsKey(k) ? bools.get(k) : def; }
}"""),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestNezhaHide.java"
    harness.write_text(
        """
import android.os.SystemProperties;
import android.provider.Settings;
import com.nezha.util.NezhaHideUtils;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class TestNezhaHide {
    public static final class FakePkgSetting {
        private final String pkg;
        private final int appId;
        private final boolean sys;
        public FakePkgSetting(String pkg, int appId, boolean sys) {
            this.pkg = pkg; this.appId = appId; this.sys = sys;
        }
        public String getPackageName() { return pkg; }
        public int getAppId() { return appId; }
        public boolean isSystem() { return sys; }
    }

    public static final class FakeSharedUser {
        private final List<FakePkgSetting> states;
        public FakeSharedUser(FakePkgSetting... items) { this.states = Arrays.asList(items); }
        public List<FakePkgSetting> getPackageStates() { return states; }
    }

    private static void mustEq(String name, boolean actual, boolean expected) {
        if (actual != expected) {
            throw new AssertionError("Scenario failed [" + name + "]: expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        String rawJson = "{"
            + "\\"hidden_pkgs\\":[\\"com.secret.wallet\\",\\"com.android.settings\\",\\"com.android.vending\\",\\"com.nezha.control\\"],"
            + "\\"hide_from_play_store\\":true,"
            + "\\"hide_from_launcher\\":true,"
            + "\\"hide_from_system_apps\\":true,"
            + "\\"hide_from_third_party\\":true,"
            + "\\"hide_from_gms\\":false"
            + "}";
        String b64 = Base64.getEncoder().encodeToString(rawJson.getBytes(StandardCharsets.UTF_8));
        Settings.Secure.DATA.put(NezhaHideUtils.SECURE_KEY_HIDE_CONFIG, b64);
        SystemProperties.MAP.put(NezhaHideUtils.PROP_HIDE_APPS_ENABLE, "1");
        SystemProperties.MAP.put(NezhaHideUtils.PROP_HIDE_APPS_VER, "101");

        FakePkgSetting secretTarget = new FakePkgSetting("com.secret.wallet", 10250, false);
        FakePkgSetting coreSettings = new FakePkgSetting("com.android.settings", 1000, true);
        FakePkgSetting normalOther = new FakePkgSetting("com.normal.calc", 10251, false);

        // 1. Root (UID 0) ALWAYS allowed
        mustEq("root", NezhaHideUtils.shouldFilterApplication(0, null, secretTarget, 0), false);

        // 2. System UID 1000 + null ALWAYS allowed
        mustEq("sys1000_null", NezhaHideUtils.shouldFilterApplication(1000, null, secretTarget, 0), false);

        // 3. System UID 1000 + android / SharedUserSetting containing settings ALWAYS allowed
        FakeSharedUser sysShared = new FakeSharedUser(
            new FakePkgSetting("android", 1000, true),
            new FakePkgSetting("com.android.settings", 1000, true)
        );
        mustEq("sys1000_shared", NezhaHideUtils.shouldFilterApplication(1000, sysShared, secretTarget, 0), false);
        mustEq("systemui", NezhaHideUtils.shouldFilterApplication(10045, new FakePkgSetting("com.android.systemui", 10045, true), secretTarget, 0), false);
        mustEq("perm_ctrl", NezhaHideUtils.shouldFilterApplication(10046, new FakePkgSetting("com.google.android.permissioncontroller", 10046, true), secretTarget, 0), false);
        mustEq("pkg_inst", NezhaHideUtils.shouldFilterApplication(10047, new FakePkgSetting("com.google.android.packageinstaller", 10047, true), secretTarget, 0), false);

        // 4. Self-query ALWAYS allowed (same appId or multi-user 10_10250)
        mustEq("self", NezhaHideUtils.shouldFilterApplication(1010250, secretTarget, secretTarget, 10), false);

        // 5. NezhaControl ALWAYS allowed (direct launch inside hidden space)
        mustEq("nezha_control", NezhaHideUtils.shouldFilterApplication(10120, new FakePkgSetting("com.nezha.control", 10120, true), secretTarget, 0), false);

        // 6. Play Store filtered when hide_from_play_store=true
        mustEq("play_store", NezhaHideUtils.shouldFilterApplication(10130, new FakePkgSetting("com.android.vending", 10130, true), secretTarget, 0), true);

        // 7. Launchers filtered when hide_from_launcher=true
        mustEq("miui_home", NezhaHideUtils.shouldFilterApplication(10131, new FakePkgSetting("com.miui.home", 10131, true), secretTarget, 0), true);
        mustEq("global_launcher", NezhaHideUtils.shouldFilterApplication(10132, new FakePkgSetting("com.mi.android.globallauncher", 10132, true), secretTarget, 0), true);

        // 8. System scanner & Xiaomi preinstalled system apps filtered when hide_from_system_apps=true
        mustEq("mipicks", NezhaHideUtils.shouldFilterApplication(10140, new FakePkgSetting("com.xiaomi.mipicks", 10140, true), secretTarget, 0), true);
        mustEq("sec_center_sysuid", NezhaHideUtils.shouldFilterApplication(1000, new FakePkgSetting("com.miui.securitycenter", 1000, true), secretTarget, 0), true);

        // 9. Third-party app filtered when hide_from_third_party=true
        mustEq("third_party", NezhaHideUtils.shouldFilterApplication(10299, new FakePkgSetting("com.bank.detector", 10299, false), secretTarget, 0), true);

        // 10. GMS default false (allowed), then true when hide_from_gms enabled
        FakePkgSetting gmsCaller = new FakePkgSetting("com.google.android.gms", 10150, true);
        mustEq("gms_default_off", NezhaHideUtils.shouldFilterApplication(10150, gmsCaller, secretTarget, 0), false);

        // 11. isolatedProcess null callingSetting -> NEVER NPE, NEVER filtered
        mustEq("isolated_null", NezhaHideUtils.shouldFilterApplication(99015, null, secretTarget, 0), false);

        // 12. Protected targets (com.android.settings even if forcibly put into JSON) NEVER hidden; unrelated apps NEVER hidden
        mustEq("protected_target", NezhaHideUtils.shouldFilterApplication(10299, new FakePkgSetting("com.bank.detector", 10299, false), coreSettings, 0), false);
        mustEq("non_hidden_target", NezhaHideUtils.shouldFilterApplication(10299, new FakePkgSetting("com.bank.detector", 10299, false), normalOther, 0), false);

        // 13. Verify immutable snapshot cache: repeated calls with same ver must NOT trigger extra reloads
        long reloadsAfter101 = NezhaHideUtils.getReloadCount();
        if (reloadsAfter101 != 1L) {
            throw new AssertionError("Expected 1 snapshot reload for ver=101, got=" + reloadsAfter101);
        }

        // 14. Toggle hide_from_gms=true & update hide_apps_ver cache invalidation without reboot
        String gmsOnJson = "{"
            + "\\"hidden_pkgs\\":[\\"com.secret.wallet\\"],"
            + "\\"hide_from_play_store\\":true,"
            + "\\"hide_from_launcher\\":true,"
            + "\\"hide_from_system_apps\\":true,"
            + "\\"hide_from_third_party\\":true,"
            + "\\"hide_from_gms\\":true"
            + "}";
        Settings.Secure.DATA.put(NezhaHideUtils.SECURE_KEY_HIDE_CONFIG, Base64.getEncoder().encodeToString(gmsOnJson.getBytes(StandardCharsets.UTF_8)));
        SystemProperties.MAP.put(NezhaHideUtils.PROP_HIDE_APPS_VER, "102");
        mustEq("gms_enabled", NezhaHideUtils.shouldFilterApplication(10150, gmsCaller, secretTarget, 0), true);
        if (NezhaHideUtils.getReloadCount() != 2L) {
            throw new AssertionError("Expected 2 snapshot reloads after ver=102, got=" + NezhaHideUtils.getReloadCount());
        }

        // 15. Safe mode fuse (persist.sys.nezha.safe_mode=1) immediately bypasses filtering
        SystemProperties.MAP.put(NezhaHideUtils.PROP_SAFE_MODE, "1");
        mustEq("safe_mode_fuse", NezhaHideUtils.shouldFilterApplication(10130, new FakePkgSetting("com.android.vending", 10130, true), secretTarget, 0), false);
        SystemProperties.MAP.put(NezhaHideUtils.PROP_SAFE_MODE, "0");

        // 16. Master disable persist.sys.nezha.hide_apps_enable=0 -> passes everything through
        SystemProperties.MAP.put(NezhaHideUtils.PROP_HIDE_APPS_ENABLE, "0");
        mustEq("master_off", NezhaHideUtils.shouldFilterApplication(10130, new FakePkgSetting("com.android.vending", 10130, true), secretTarget, 0), false);

        System.out.println("NEZHA_HIDE_UTILS_ALL_16_CASES_OK");
    }
}
""",
        encoding="utf-8",
    )

    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11",
        "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaHideUtils.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestNezhaHide"], text=True)
    assert "NEZHA_HIDE_UTILS_ALL_16_CASES_OK" in out


def test_apps_filter_base_smali_hook_and_skip_flag(tmp_path: Path):
    # Test both 5-arg high-.locals (14 -> uses move/from16 to avoid 4-bit register limit) and 4-arg variant
    af_5arg = """\
.class public abstract Lcom/android/server/pm/AppsFilterBase;
.super Ljava/lang/Object;

.method public shouldFilterApplication(Lcom/android/server/pm/snapshot/PackageDataSnapshot;ILjava/lang/Object;Lcom/android/server/pm/pkg/PackageStateInternal;I)Z
    .locals 14
    .param p1, "snapshot"    # Lcom/android/server/pm/snapshot/PackageDataSnapshot;
    .param p2, "callingUid"    # I
    .param p3, "callingSetting"    # Ljava/lang/Object;
    .param p4, "targetPkgSetting"    # Lcom/android/server/pm/pkg/PackageStateInternal;
    .param p5, "userId"    # I

    const/4 v0, 0x0
    return v0
.end method
"""
    patched, applied, skipped = pf.patch_apps_filter_smali(af_5arg)
    assert len(applied) == 1
    assert skipped == []
    assert "move/from16 v0, p2" in patched
    assert "move-object/from16 v1, p3" in patched
    assert "move-object/from16 v2, p4" in patched
    assert "move/from16 v3, p5" in patched
    assert "Lcom/nezha/util/NezhaHideUtils;->shouldFilterApplication(ILjava/lang/Object;Ljava/lang/Object;I)Z" in patched

    # Idempotency check
    patched2, applied2, skipped2 = pf.patch_apps_filter_smali(patched)
    assert patched2 == patched
    assert applied2 == []
    assert len(skipped2) == 1

    # Assemble real smali using smali-3.0.10.jar (clamped -a 34 -> valid DEX v040) when jar exists
    smali_jar = REPO_ROOT / "tools" / "smali.jar"
    if smali_jar.is_file():
        s_dir = tmp_path / "smali" / "com" / "android" / "server" / "pm"
        s_dir.mkdir(parents=True)
        (s_dir / "AppsFilterBase.smali").write_text(patched, encoding="utf-8")
        out_dex = tmp_path / "apps_filter_test.dex"
        subprocess.check_call([
            "java", "-jar", str(smali_jar), "a", "-a", "34", "-o", str(out_dex), str(tmp_path / "smali")
        ])
        pf.verify_dex_header(out_dex.read_bytes(), "apps_filter_test.dex")

    # 4-arg variant
    af_4arg = """\
.class public Lcom/android/server/pm/AppsFilterCustom;
.super Ljava/lang/Object;

.method public shouldFilterApplication(ILjava/lang/Object;Lcom/android/server/pm/pkg/PackageStateInternal;I)Z
    .locals 2
    const/4 v0, 0x0
    return v0
.end method
"""
    p4, a4, _ = pf.patch_apps_filter_smali(af_4arg)
    assert len(a4) == 1
    assert "move/from16 v0, p1" in p4 and "move/from16 v3, p4" in p4

    # Verify --skip-app-hide on _apply_smali_dir_patches & build_rom.sh --dry-run
    s_root = tmp_path / "af_skip"
    pm_dir = s_root / "com" / "android" / "server" / "pm"
    pm_dir.mkdir(parents=True)
    (pm_dir / "AppsFilterBase.smali").write_text(af_5arg, encoding="utf-8")
    res_skip = pf._apply_smali_dir_patches(s_root, "services", skip_app_hide=True)
    assert res_skip == []
    assert "NezhaHideUtils" not in (pm_dir / "AppsFilterBase.smali").read_text(encoding="utf-8")

    dummy_rom = tmp_path / "dummy_rom"
    dummy_rom.mkdir()
    dry = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_rom), "--skip-app-hide", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "App Hide Hook   : SKIPPED" in dry.stdout

    help_out = subprocess.check_output([sys.executable, str(REPO_ROOT / "scripts" / "patch_framework.py"), "--help"], text=True)
    assert "--skip-app-hide" in help_out


def test_game_boost_zero_deviceidle_and_bg_apps_limit():
    import verify_rom_package as vrp

    prop_text = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    assert "ro.sys.fw.bg_apps_limit=60" in prop_text
    assert "persist.sys.nezha.hide_apps_enable=1" in prop_text
    assert prop_text.count("ro.sys.fw.bg_apps_limit=") == 1
    assert vrp.verify_build_prop_content(prop_text, "config/build_tweaks.prop", strict_tweaks_file=True) == []

    app_src_dir = REPO_ROOT / "app" / "src"
    assert not (app_src_dir / "com" / "nezha" / "control" / "FastLaunchHelper.java").exists()
    for java_file in app_src_dir.rglob("*.java"):
        java_txt = java_file.read_text(encoding="utf-8")
        assert "deviceidle whitelist" not in java_txt, (
            f"Forbidden 'deviceidle whitelist' found in {java_file.name} (destroys Doze standby battery!)"
        )

    game_helper = (app_src_dir / "com" / "nezha" / "control" / "GameBoostHelper.java").read_text(encoding="utf-8")
    for tok in (
        "max_cached_processes",
        "cmd game mode performance",
        "cmd game mode standard",
        "cmd game set --fps 120",
        "pm compile -m speed-profile -f",
        "vm.vfs_cache_pressure",
        "read_ahead_kb",
        "/data/adb/modules/nezha_tuner",
        "persist.miui.extm.enable",
        "ACTION_SETTINGS",
        "launchGameWithHighRefresh",
    ):
        assert tok in game_helper, f"GameBoostHelper.java missing {tok}"
    for forbidden in ("deviceidle", "RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND"):
        assert forbidden not in game_helper, f"GameBoostHelper.java must not contain {forbidden}"

    hide_helper = (app_src_dir / "com" / "nezha" / "control" / "HiddenAppsHelper.java").read_text(encoding="utf-8")
    assert "FLAG_SYSTEM" in hide_helper
    assert "FLAG_UPDATED_SYSTEM_APP" in hide_helper
    assert "isProtectedTarget" in hide_helper
    assert "Settings.Secure" in hide_helper or 'putSetting(ctx, "secure"' in hide_helper

    receiver = (app_src_dir / "com" / "nezha" / "control" / "BatteryWatchdogReceiver.java").read_text(encoding="utf-8")
    assert "GameBoostHelper.applySavedConfigOnBoot" in receiver

    main_act = (app_src_dir / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "mAnimCollapseBody.setVisibility(View.GONE)" in main_act
    assert "原廠均衡 1.0x" in main_act


def test_display_refresh_helper_and_ltpo_tile():
    app_ctrl_dir = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"
    assert not (app_ctrl_dir / "TileLock120HzService.java").exists()

    disp_helper = (app_ctrl_dir / "DisplayRefreshHelper.java").read_text(encoding="utf-8")
    for tok in (
        "settings put system min_refresh_rate 1.0",
        "settings put system peak_refresh_rate 120.0",
        "settings put system min_refresh_rate 120.0",
        "NezhaProps.PROP_LOCK_120HZ",
        "/sys/class/mi_display/disp-DSI-0/dynamic_fps",
        "低亮度防閃頻區間與狀態列即時網速可能使面板維持 60Hz",
    ):
        assert tok in disp_helper, f"DisplayRefreshHelper.java missing {tok}"
    for forbidden in ("/vendor/", "mount -o rw"):
        assert forbidden not in disp_helper, f"DisplayRefreshHelper.java must never touch {forbidden}"

    tile_src = (app_ctrl_dir / "RefreshModeTileService.java").read_text(encoding="utf-8")
    assert "extends TileService" in tile_src
    assert "DisplayRefreshHelper.isGameHighRefreshEnabled()" in tile_src
    assert "DisplayRefreshHelper.setRefreshMode(" in tile_src
    for polling_tok in ("Timer", "ScheduledExecutorService", "AlarmManager", "while (true)"):
        assert polling_tok not in tile_src, f"RefreshModeTileService.java must not poll ({polling_tok})"

    main_act = (app_ctrl_dir / "MainActivity.java").read_text(encoding="utf-8")
    assert "DisplayRefreshHelper.setRefreshMode" in main_act
    assert "DisplayRefreshHelper.inspectStatus" in main_act
    assert "DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE" in main_act

    fast_act = (app_ctrl_dir / "FastLaunchActivity.java").read_text(encoding="utf-8")
    assert "GameBoostHelper.launchGameWithHighRefresh" in fast_act
    assert "GameBoostHelper.applyVfsCachePressure" in fast_act
    assert "GameBoostHelper.openMemoryExtensionSettings" in fast_act


def test_standby_refinements_backup_v2_and_post_ota_reminder():
    app_ctrl_dir = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"

    # 1. BatteryChargeHelper no longer spawns 10s polling shell daemon
    bat_txt = (app_ctrl_dir / "BatteryChargeHelper.java").read_text(encoding="utf-8")
    assert "while true" not in bat_txt, "Must not spawn polling while-true charge limit daemon"
    assert "sleep 10" not in bat_txt, "Must not spawn sleep-10 polling charge limit daemon"
    assert "/data/adb/nezha_charge_limit.pid" in bat_txt

    # 2. RefreshRateOverlayService pauses Choreographer on ACTION_SCREEN_OFF
    ov_txt = (app_ctrl_dir / "RefreshRateOverlayService.java").read_text(encoding="utf-8")
    assert "Intent.ACTION_SCREEN_OFF" in ov_txt
    assert "Intent.ACTION_SCREEN_ON" in ov_txt
    assert "removeFrameCallback(mFrameCallback)" in ov_txt
    assert "unregisterReceiver(mScreenReceiver)" in ov_txt

    # 3. BackupRestoreHelper v2 covers all v2.3 settings, delegates refresh mode, wired into MainActivity
    bk_txt = (app_ctrl_dir / "BackupRestoreHelper.java").read_text(encoding="utf-8")
    assert "SCHEMA_VERSION = 2" in bk_txt
    assert "DisplayRefreshHelper.setRefreshMode(" in bk_txt
    for key in (
        "hide_apps_config",
        "game_boost_pkgs",
        "max_cached_procs",
        "vfs_cache_pressure",
        "ufs_read_ahead",
        "spoof_config",
        "anim_config",
        "keybox_enable",
        "keybox_targets",
    ):
        assert f'"{key}"' in bk_txt, f"BackupRestoreHelper missing key {key}"
    assert "nezha_keybox_xml" not in bk_txt, "Must not export plaintext keybox XML private keys"

    main_txt = (app_ctrl_dir / "MainActivity.java").read_text(encoding="utf-8")
    assert "ConfigBackupHelper.exportTimestampedBackup(" in main_txt
    assert "ConfigBackupHelper.applyValidatedConfigDetailed(" in main_txt

    # 4. Post-upgrade one-shot ART notification in BatteryWatchdogReceiver
    recv_txt = (app_ctrl_dir / "BatteryWatchdogReceiver.java").read_text(encoding="utf-8")
    assert "Build.VERSION.INCREMENTAL" in recv_txt
    assert "ArtOptimizerActivity.class" in recv_txt

    # 5. Version aligned in build_tweaks.prop
    prop_txt = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    assert "ro.nezha.rom.version=2.8.2" in prop_txt
    assert "persist.sys.nezha.safe_mode=0" in prop_txt
    assert "persist.sys.nezha.scene_auto_enable=0" in prop_txt


def test_miui_services_freeform_hook_and_candidates(tmp_path: Path):
    # Case A: miui-services.jar contains getMaxMiuiFreeFormStackCount -> patched safely, hooks_dex=none, no [MISS]
    hit_dir = tmp_path / "hit_miui" / "com" / "android" / "server" / "wm"
    hit_dir.mkdir(parents=True)
    ff_file = hit_dir / "MiuiFreeFormStackDisplayStrategy.smali"
    ff_file.write_text(
        """\
.class public Lcom/android/server/wm/MiuiFreeFormStackDisplayStrategy;
.super Ljava/lang/Object;

.method public getMaxMiuiFreeFormStackCount(Ljava/lang/String;I)I
    .locals 1
    const/4 v0, 0x2
    return v0
.end method
""",
        encoding="utf-8",
    )
    assert pf._dex_may_contain_targets(b"getMaxMiuiFreeFormStackCount", "miui-services", skip_install_bypass=True)
    hit_results = pf._apply_smali_dir_patches(
        tmp_path / "hit_miui", "miui-services", skip_install_bypass=True
    )
    assert len(hit_results) == 1
    assert hit_results[0].patches_applied == ["getMaxMiuiFreeFormStackCount(Ljava/lang/String;I)I"]
    assert "isUnlockFreeformLimit()Z" in ff_file.read_text(encoding="utf-8")

    hit_report = pf.format_hook_report([
        {"jar": "/tmp/services.jar", "target_kind": "services", "patched_dexes": [], "hooks_injected_as": None, "results": [], "freeform_candidates": [], "scene_hook_skipped": True},
        {"jar": "/tmp/miui-services.jar", "target_kind": "miui-services", "patched_dexes": ["classes.dex"], "hooks_injected_as": None, "results": hit_results, "freeform_candidates": [], "scene_hook_skipped": True},
    ])
    assert "[MISS]" not in hit_report
    assert "hooks_dex=none smali_files=1 applied=1 skipped=0" in hit_report
    assert "[HIT ] MiuiFreeFormStackDisplayStrategy.getMaxMiuiFreeFormStackCount" in hit_report

    # Case B: Neither jar matches -> NO blind edits, emit [MISS] and at most 10 int-returning candidates
    miss_dir = tmp_path / "miss_miui" / "com" / "miui" / "server" / "wm"
    miss_dir.mkdir(parents=True)
    methods = "\n".join(
        f".method public getMaxMiuiWindowLimit{i}()I\n    .locals 1\n    const/4 v0, 0x2\n    return v0\n.end method\n"
        for i in range(14)
    )
    cand_file = miss_dir / "MiuiFreeformController.smali"
    orig_cand = (
        ".class public Lcom/miui/server/wm/MiuiFreeformController;\n.super Ljava/lang/Object;\n\n"
        + methods
        + ".method public isFreeFormEnabled()Z\n    .locals 1\n    const/4 v0, 0x1\n    return v0\n.end method\n"
        + ".method public abstract getAbstractStackCount()I\n.end method\n"
    )
    cand_file.write_text(orig_cand, encoding="utf-8")
    candidates: list[str] = []
    miss_results = pf._apply_smali_dir_patches(
        tmp_path / "miss_miui",
        "miui-services",
        skip_install_bypass=True,
        freeform_candidates_out=candidates,
    )
    assert miss_results == []
    assert cand_file.read_text(encoding="utf-8") == orig_cand, "Must NOT blind-patch unknown freeform signatures"
    assert len(candidates) == 10
    assert all(c.endswith(")I") for c in candidates)
    assert all("isFreeFormEnabled" not in c and "getAbstractStackCount" not in c for c in candidates)

    miss_report = pf.format_hook_report([
        {"jar": "/tmp/services.jar", "target_kind": "services", "patched_dexes": [], "hooks_injected_as": None, "results": [], "freeform_candidates": [], "scene_hook_skipped": True},
        {"jar": "/tmp/miui-services.jar", "target_kind": "miui-services", "patched_dexes": [], "hooks_injected_as": None, "results": [], "freeform_candidates": candidates, "scene_hook_skipped": True},
    ])
    assert "[CROSS-JAR RULE CHECKS]" in miss_report
    assert "[MISS] MiuiFreeForm.getMaxMiuiFreeFormStackCount* -> NOT FOUND in services.jar, miui-services.jar" in miss_report
    assert "[CANDIDATES] Top 10 int-returning FreeForm/StackCount/MaxMiui candidates" in miss_report
    assert "- [miui-services] com/miui/server/wm/MiuiFreeformController.getMaxMiuiWindowLimit0()I" in miss_report
    assert (
        f"Summary: jars=2 smali_files=0 applied=0 skipped=0 missed=1 hit=0 skip=0 miss=1 "
        f"rule_groups={len(pf.HOOK_RULES)} matched_entries=0 applied_methods=0"
    ) in miss_report


def test_multidex_overflow_split_zero_dup_and_skip_fallback(tmp_path: Path):
    import shutil

    real_smali = REPO_ROOT / "tools" / "smali.jar"
    real_baksmali = REPO_ROOT / "tools" / "baksmali.jar"
    if not (real_smali.is_file() and real_baksmali.is_file()):
        pytest.skip("tools/smali.jar or tools/baksmali.jar not available in this environment")

    # Build two real DEXes using smali.jar: classes.dex (contains MiuiFreeFormHost + $Inner + Untouched)
    # and classes2.dex (contains unrelated Helper2)
    d1_src = tmp_path / "d1"
    (d1_src / "com/miui/wm").mkdir(parents=True)
    (d1_src / "com/miui/wm/MiuiFreeFormHost.smali").write_text(
        """\
.class public Lcom/miui/wm/MiuiFreeFormHost;
.super Ljava/lang/Object;

.method public getMaxMiuiFreeFormStackCount(Ljava/lang/String;I)I
    .locals 1
    const/4 v0, 0x2
    return v0
.end method
""",
        encoding="utf-8",
    )
    (d1_src / "com/miui/wm/MiuiFreeFormHost$Inner.smali").write_text(
        """\
.class public Lcom/miui/wm/MiuiFreeFormHost$Inner;
.super Ljava/lang/Object;

.method public static helper()I
    .locals 1
    const/4 v0, 0x1
    return v0
.end method
""",
        encoding="utf-8",
    )
    (d1_src / "com/miui/wm/UntouchedUtil.smali").write_text(
        """\
.class public Lcom/miui/wm/UntouchedUtil;
.super Ljava/lang/Object;

.method public static ok()I
    .locals 1
    const/4 v0, 0x7
    return v0
.end method
""",
        encoding="utf-8",
    )
    d2_src = tmp_path / "d2"
    (d2_src / "com/other").mkdir(parents=True)
    (d2_src / "com/other/Unrelated.smali").write_text(
        """\
.class public Lcom/other/Unrelated;
.super Ljava/lang/Object;

.method public static noop()V
    .locals 0
    return-void
.end method
""",
        encoding="utf-8",
    )
    d1_dex = tmp_path / "classes.dex"
    d2_dex = tmp_path / "classes2.dex"
    subprocess.check_call(["java", "-jar", str(real_smali), "a", "-a", "34", "-o", str(d1_dex), str(d1_src)])
    subprocess.check_call(["java", "-jar", str(real_smali), "a", "-a", "34", "-o", str(d2_dex), str(d2_src)])

    miui_jar = tmp_path / "miui-services.jar"
    with zipfile.ZipFile(miui_jar, "w") as zf:
        zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
        zf.writestr("classes.dex", d1_dex.read_bytes())
        zf.writestr("classes2.dex", d2_dex.read_bytes())

    # 1. Intercept smali.jar: verify classes2.dex is NEVER reassembled, and simulate 65536 overflow
    # ONLY while MiuiFreeFormHost.smali or its $Inner.smali remain inside smali_classes.dex!
    real_run = subprocess.run
    smali_calls: list[list[str]] = []

    def sim_overflow_run(cmd, *args, **kwargs):
        if len(cmd) >= 4 and cmd[3] == str(real_smali):
            smali_calls.append(list(cmd))
            src_dir = Path(cmd[-1])
            assert "classes2" not in src_dir.name, "Unmodified classes2.dex must NEVER be reassembled!"
            if (src_dir / "com/miui/wm/MiuiFreeFormHost.smali").is_file() or (
                src_dir / "com/miui/wm/MiuiFreeFormHost$Inner.smali"
            ).is_file():
                # Only trigger overflow on the primary smali_classes.dex, NOT on smali_overflow_classes3.dex
                if "overflow" not in src_dir.name:
                    return subprocess.CompletedProcess(
                        cmd,
                        1,
                        stdout="",
                        stderr="Exception occurred while writing code_item: Unsigned short value out of range: 65536",
                    )
        return real_run(cmd, *args, **kwargs)

    out_jar = tmp_path / "miui-services-out.jar"
    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(subprocess, "run", sim_overflow_run)
        summary = pf.patch_jar(
            jar_path=miui_jar,
            target_kind="miui-services",
            baksmali_jar=real_baksmali,
            smali_jar=real_smali,
            hooks_dex=None,
            api_level=34,
            output_path=out_jar,
        )

    assert summary["status"] == "OK"
    assert summary["hooks_injected_as"] is None
    assert summary["patched_dexes"] == ["classes.dex", "classes3.dex"]
    assert summary["overflow_splits"] == [{"from": "classes.dex", "to": "classes3.dex", "moved_files": 2}]
    assert len(smali_calls) == 3  # fail primary -> succeed primary -> succeed overflow classes3.dex

    with zipfile.ZipFile(out_jar, "r") as zf:
        dexes = sorted(n for n in zf.namelist() if n.endswith(".dex"))
        assert dexes == ["classes.dex", "classes2.dex", "classes3.dex"], f"Expected sequential DEX names, got {dexes}"
        for dn in dexes:
            pf.verify_dex_header(zf.read(dn), f"miui-services.jar:{dn}")
        c1_descs = pf._extract_dex_class_descriptors(zf.read("classes.dex"))
        c2_descs = pf._extract_dex_class_descriptors(zf.read("classes2.dex"))
        c3_descs = pf._extract_dex_class_descriptors(zf.read("classes3.dex"))
        assert "Lcom/miui/wm/UntouchedUtil;" in c1_descs
        assert "Lcom/other/Unrelated;" in c2_descs
        assert {"Lcom/miui/wm/MiuiFreeFormHost;", "Lcom/miui/wm/MiuiFreeFormHost$Inner;"} == c3_descs
        assert not (c1_descs & c3_descs) and not (c2_descs & c3_descs)
    pf.verify_no_duplicate_classes_in_jar(out_jar)

    # Verify duplicate class detector actually catches duplicates
    dup_jar = tmp_path / "dup.jar"
    with zipfile.ZipFile(dup_jar, "w") as zf:
        zf.writestr("classes.dex", d1_dex.read_bytes())
        zf.writestr("classes2.dex", d1_dex.read_bytes())
    with pytest.raises(RuntimeError, match="Duplicate class descriptors"):
        pf.verify_no_duplicate_classes_in_jar(dup_jar)

    # 2. Verify unmodified DEX never calls smali.jar
    unmod_jar = tmp_path / "unmod.jar"
    with zipfile.ZipFile(unmod_jar, "w") as zf:
        zf.writestr("classes.dex", d2_dex.read_bytes())
    unmod_calls: list[list[str]] = []

    def track_smali_run(cmd, *args, **kwargs):
        if len(cmd) >= 4 and cmd[3] == str(real_smali):
            unmod_calls.append(list(cmd))
        return real_run(cmd, *args, **kwargs)

    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(subprocess, "run", track_smali_run)
        u_sum = pf.patch_jar(
            jar_path=unmod_jar,
            target_kind="miui-services",
            baksmali_jar=real_baksmali,
            smali_jar=real_smali,
            hooks_dex=None,
            api_level=34,
        )
    assert unmod_calls == []
    assert u_sum["patched_dexes"] == []

    # 3. Verify miui-services.jar safe fallback keeps original jar untouched and logs SKIPPED
    fb_jar = tmp_path / "miui-services-fb.jar"
    shutil.copy2(miui_jar, fb_jar)
    orig_bytes = fb_jar.read_bytes()

    def always_overflow_run(cmd, *args, **kwargs):
        if len(cmd) >= 4 and cmd[3] == str(real_smali):
            return subprocess.CompletedProcess(
                cmd,
                1,
                stdout="",
                stderr="Unsigned short value out of range: 65536",
            )
        return real_run(cmd, *args, **kwargs)

    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(subprocess, "run", always_overflow_run)
        fb_sum = pf.patch_jar(
            jar_path=fb_jar,
            target_kind="miui-services",
            baksmali_jar=real_baksmali,
            smali_jar=real_smali,
            hooks_dex=None,
            api_level=34,
        )
    assert fb_sum["status"] == "SKIPPED"
    assert fb_sum["patched_dexes"] == []
    assert fb_sum["hooks_injected_as"] is None
    assert fb_jar.read_bytes() == orig_bytes
    fb_report = pf.format_hook_report([fb_sum])
    assert "[SKIP] miui-services-fb.jar -> SKIPPED" in fb_report
    assert (
        f"Summary: jars=1 smali_files=0 applied=0 skipped=0 missed=0 hit=0 skip=1 miss=0 "
        f"rule_groups={len(pf.HOOK_RULES)} matched_entries=0 applied_methods=0"
    ) in fb_report


def test_wave1_safe_mode_fuse_across_all_hooks():
    hooks_dir = REPO_ROOT / "scripts" / "hooks"
    for fname in ("NezhaHooks.java", "NezhaBiometricHook.java", "NezhaUiHook.java", "NezhaPropsUtils.java", "NezhaKeyboxProvider.java", "NezhaHideUtils.java"):
        txt = (hooks_dir / fname).read_text(encoding="utf-8")
        assert "persist.sys.nezha.safe_mode" in txt, f"{fname} missing PROP_SAFE_MODE"
        assert (
            "isSafeModeEnabled()" in txt or "SystemProperties.get(PROP_SAFE_MODE" in txt
        ), f"{fname} missing safe_mode check"

    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "NezhaProps.PROP_SAFE_MODE" in main_txt
    assert 'su -c \\"setprop persist.sys.nezha.safe_mode 1 && reboot\\"' in main_txt


def test_wave1_hook_rules_ssot_and_report_consistency():
    assert len(pf.HOOK_RULES) >= 10
    seen_ids = set()
    for rule in pf.HOOK_RULES:
        assert rule.rule_id not in seen_ids
        seen_ids.add(rule.rule_id)
        assert rule.candidate_jars
        assert rule.dex_markers
        assert rule.fallback_policy

    # _dex_may_contain_targets and get_rules_for_target derive cleanly from HOOK_RULES skip flags
    assert pf._dex_may_contain_targets(b"Landroid/app/Instrumentation;", "framework", skip_spoof=False)
    assert not pf._dex_may_contain_targets(b"Landroid/app/Instrumentation;", "framework", skip_spoof=True)
    assert pf._dex_may_contain_targets(b"Landroid/security/keystore2/AndroidKeyStoreSpi;", "framework", skip_keybox=False)
    assert not pf._dex_may_contain_targets(b"Landroid/security/keystore2/AndroidKeyStoreSpi;", "framework", skip_keybox=True)
    assert "services.apps_filter_hide" in {r.rule_id for r in pf.get_rules_for_target("services", skip_app_hide=False)}
    assert "services.apps_filter_hide" not in {r.rule_id for r in pf.get_rules_for_target("services", skip_app_hide=True)}
    assert not pf._dex_may_contain_targets(b"shouldFilterApplication", "services", skip_app_hide=True)

    # verify_rom_package.py regex accepts both new (missed=) and legacy Summary formats
    vrp_txt = (REPO_ROOT / "scripts" / "verify_rom_package.py").read_text(encoding="utf-8")
    assert r"(?:\s+missed=(\d+))?" in vrp_txt


def test_wave1_diff_base_rom_signatures_apks_kmi(tmp_path: Path):
    import zipfile
    import diff_base_rom as dbr

    old_dir = tmp_path / "old_rom"
    new_dir = tmp_path / "new_rom"
    for base, include_hide_method, apk_dir, vermagic in (
        (old_dir, True, "product/priv-app/BloatApp", b"vermagic=6.12.23-android16-5-g123456 SMP preempt mod_unload aarch64\x00"),
        (new_dir, False, "product/app/BloatApp", b"vermagic=6.12.30-android17-1-gabcdef SMP preempt mod_unload aarch64\x00"),
    ):
        fw_dir = base / "system" / "system" / "framework"
        fw_dir.mkdir(parents=True)
        with zipfile.ZipFile(fw_dir / "services.jar", "w") as zf:
            body = b"Lcom/android/server/pm/AppsFilterBase;\x00"
            if include_hide_method:
                body += b"shouldFilterApplication\x00"
            zf.writestr("classes.dex", body)

        apk_path = base / apk_dir / "BloatApp.apk"
        apk_path.parent.mkdir(parents=True)
        apk_path.write_bytes(b"PK\x03\x04fake")

        ko_path = base / "vendor_dlkm" / "lib" / "modules" / "sample.ko"
        ko_path.parent.mkdir(parents=True)
        ko_path.write_bytes(b"\x7fELFfake" + vermagic)

    # Purely added APK in new ROM
    added_apk = new_dir / "product" / "priv-app" / "NewApp" / "NewApp.apk"
    added_apk.parent.mkdir(parents=True)
    added_apk.write_bytes(b"PK\x03\x04new")

    old_snap = dbr.scan_rom_source(old_dir)
    new_snap = dbr.scan_rom_source(new_dir)
    report = dbr.format_diff_report(old_snap, new_snap)

    assert "[REGR] services.apps_filter_hide: HIT -> MISS" in report
    assert "[MOVED]   BloatApp.apk: product/priv-app/BloatApp -> product/app/BloatApp" in report
    assert "[ADDED]   product/priv-app/NewApp/NewApp.apk" in report
    assert "KMI JUMP!" in report
    assert "hook_regressed=1" in report
    assert "apk_moved=1" in report
    assert "apk_added=1" in report
    assert "ko_changed=1" in report


def test_wave1_su_executor_no_ui_sys_probes_and_package_cache_wiring():
    app_dir = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"
    su_txt = (app_dir / "SuExecutor.java").read_text(encoding="utf-8")
    assert "isMainThread()" in su_txt
    assert "execBatch(" in su_txt
    assert "timedOut" in su_txt

    # Helpers must route through SuExecutor
    for helper in (
        "PrivilegedHelper.java",
        "RescueHelper.java",
        "ArtOptimizerHelper.java",
        "GameBoostHelper.java",
        "HiddenAppsHelper.java",
        "DisplayRefreshHelper.java",
    ):
        htxt = (app_dir / helper).read_text(encoding="utf-8")
        assert "SuExecutor" in htxt, f"{helper} must delegate through SuExecutor"

    # Zero direct Java File/FileInputStream/FileReader("/sys...") probes anywhere in app/src/
    for jfile in app_dir.rglob("*.java"):
        jtxt = jfile.read_text(encoding="utf-8")
        assert 'File("/sys' not in jtxt, f"{jfile.name} must not open /sys directly via File"
        assert 'FileInputStream("/sys' not in jtxt, f"{jfile.name} must not read /sys directly"
        assert 'FileReader("/sys' not in jtxt, f"{jfile.name} must not read /sys directly"

    # MainActivity.buildTopHeader() must not call PrivilegedHelper.getProp on UI thread
    main_txt = (app_dir / "MainActivity.java").read_text(encoding="utf-8")
    header_part = main_txt.split("private LinearLayout buildTopHeader()", 1)[1].split("private LinearLayout buildReadOnlyBanner()", 1)[0]
    assert "PrivilegedHelper.getProp(" not in header_part, "buildTopHeader must not call getProp on UI thread"

    # package_cache version mismatch banner & build_rom.sh prop injection
    assert "PROP_RO_CTRL_VERSION_CODE" in main_txt
    assert "getLongVersionCode()" in main_txt
    assert "confirmClearPackageCacheAndReboot()" in main_txt
    build_sh = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    assert "ro.nezha.control.version_code" in build_sh
    assert "ro.nezha.control.version_name" in build_sh


def test_wave1_debug_bundle_redaction(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/Context.java", "package android.content; import java.io.File; public class Context { public ContentResolver getContentResolver() { return null; } public android.content.pm.PackageManager getPackageManager() { return null; } public String getPackageName() { return \"com.nezha.control\"; } public File getCacheDir() { return new File(\"/tmp\"); } }"),
        ("android/content/pm/ApplicationInfo.java", "package android.content.pm; public class ApplicationInfo { public String packageName; }"),
        ("android/content/pm/PackageManager.java", "package android.content.pm; public class PackageManager { public static class NameNotFoundException extends Exception {} public PackageInfo getPackageInfo(String p, int f) throws NameNotFoundException { throw new NameNotFoundException(); } }"),
        ("android/content/pm/PackageInfo.java", "package android.content.pm; public class PackageInfo { public String versionName; public long getLongVersionCode() { return 240L; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class System { public static String getString(ContentResolver c, String k) { return null; } } public static final class Secure { public static String getString(ContentResolver c, String k) { return null; } } public static final class Global { public static String getString(ContentResolver c, String k) { return null; } } }"),
        ("android/os/Looper.java", "package android.os; public class Looper { private static final Looper MAIN = new Looper(); public static Looper getMainLooper() { return MAIN; } public static Looper myLooper() { return null; } }"),
        ("android/util/Log.java", "package android.util; public final class Log { public static int w(String t, String m) { return 0; } public static int e(String t, String m) { return 0; } public static int i(String t, String m) { return 0; } }"),
        ("android/os/Build.java", "package android.os; public class Build { public static String MODEL = \"X\"; public static String DEVICE = \"nezha\"; public static String DISPLAY = \"OS4\"; public static final class VERSION { public static String RELEASE = \"17\"; } }"),
        ("com/nezha/control/IntegrityHelper.java", "package com.nezha.control; public final class IntegrityHelper { public static final class OpResult { public final boolean ok; public final String message; public OpResult(boolean ok, String m) { this.ok = ok; this.message = m; } } }"),
        ("com/nezha/control/DisplayRefreshHelper.java", "package com.nezha.control; import android.content.Context; public final class DisplayRefreshHelper { public static final class DisplayRefreshStatus { public boolean lock120Hz; public String minRefreshRate = \"1.0\"; public String peakRefreshRate = \"120.0\"; public String dynamicFps = \"1\"; } public static DisplayRefreshStatus inspectStatus(Context c) { return new DisplayRefreshStatus(); } }"),
        ("com/nezha/control/BatteryChargeHelper.java", "package com.nezha.control; import android.content.Context; public final class BatteryChargeHelper { public static final class BatteryStats { public int level; public String statusText = \"\"; public float tempC; public float currentMa; public float watts; public int cycleCount = -1; } public static BatteryStats readStats(Context c) { return new BatteryStats(); } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestRedact.java"
    harness.write_text(
        """
import com.nezha.control.DebugBundleHelper;

public class TestRedact {
    public static void main(String[] args) {
        String sample = String.join("\\n",
            "line1=ok",
            "<AndroidAttestation><NumberOfKeyboxes>1</NumberOfKeyboxes><PrivateKey>SECRETKEY</PrivateKey></AndroidAttestation>",
            "-----BEGIN EC PRIVATE KEY-----\\nMHcCAQEEIAbcdef123456\\n-----END EC PRIVATE KEY-----",
            "-----BEGIN CERTIFICATE-----\\nMIIBSECRET==\\n-----END CERTIFICATE-----",
            "nezha_keybox_xml=PD94bWw+c2VjcmV0PC94bWw+",
            "nezha_pif_config=eyJGSU5HRVJQUklOVCI6InNlY3JldCJ9",
            "user_email=player.one@example.com",
            "xiaomi_account_id=1234567890",
            "safe_tail=hello"
        );
        String out = DebugBundleHelper.redactSensitive(sample);
        String[] leaks = {
            "SECRETKEY",
            "MHcCAQEEIAbcdef123456",
            "MIIBSECRET==",
            "PD94bWw+c2VjcmV0PC94bWw+",
            "eyJGSU5HRVJQUklOVCI6InNlY3JldCJ9",
            "player.one@example.com",
            "1234567890"
        };
        for (String leak : leaks) {
            if (out.contains(leak)) {
                throw new AssertionError("Sensitive value leaked in debug bundle: " + leak + "\\nOUTPUT:\\n" + out);
            }
        }
        if (!out.contains("[REDACTED]") || !out.contains("safe_tail=hello")) {
            throw new AssertionError("Redaction marker missing or safe text stripped:\\n" + out);
        }
        System.out.println("DEBUG_REDACT_OK");
    }
}
""",
        encoding="utf-8",
    )

    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11",
        "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "NezhaProps.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "PrivilegedHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DebugBundleHelper.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestRedact"], text=True)
    assert "DEBUG_REDACT_OK" in out


def test_wave2_manifest_full_coverage_and_qs_tiles():
    import re
    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert 'android:versionCode="280"' in manifest_txt
    assert 'android:versionName="2.8.0"' in manifest_txt

    for act in ("IntegrityManagerActivity", "AppRulesActivity"):
        assert f'android:name=".{act}"' in manifest_txt, f"Missing Manifest activity {act}"

    for tile in ("PrivateDnsTileService", "TileBypassChargeService", "ScreenshotBypassTileService", "RefreshModeTileService"):
        m = re.search(rf'<service[^>]*android:name="\.{tile}".*?</service>', manifest_txt, re.DOTALL)
        assert m is not None, f"Missing Manifest service block for {tile}"
        block = m.group(0)
        assert 'android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"' in block
        assert "android.service.quicksettings.action.QS_TILE" in block
        assert 'android:exported="true"' in block

    setup_txt = (REPO_ROOT / "scripts" / "setup_nezha_control.sh").read_text(encoding="utf-8")
    assert "privapp-permissions-nezha.xml" in setup_txt and "rm -f" in setup_txt
    assert "system_ext/app/NezhaControl" in setup_txt


def test_wave2_display_dimming_helper_no_fake_dc_and_readonly(tmp_path: Path):
    import re
    helper_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DisplayDimmingHelper.java").read_text(encoding="utf-8")
    tile_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "PrivateDnsTileService.java").read_text(encoding="utf-8")
    for txt in (helper_txt, tile_txt):
        # Strip Java comments so documentation ("NEVER uses ColorMatrix") doesn't false-positive
        code_only = re.sub(r"/\*.*?\*/", "", txt, flags=re.DOTALL)
        code_only = re.sub(r"//[^\n]*", "", code_only)
        for forbidden in ("ColorMatrix", "WindowManager.LayoutParams", "TYPE_APPLICATION_OVERLAY", "setAlpha(", "echo 0x"):
            assert forbidden not in code_only, f"Fake DC / blind hex write forbidden: {forbidden}"

    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)
    for rel, code in (
        ("android/content/SharedPreferences.java", "package android.content; public interface SharedPreferences { String getString(String k, String d); boolean getBoolean(String k, boolean d); Editor edit(); interface Editor { Editor putString(String k, String v); Editor putBoolean(String k, boolean v); void apply(); } }"),
        ("android/content/Context.java", "package android.content; public class Context { public static final int MODE_PRIVATE = 0; public SharedPreferences getSharedPreferences(String n, int m) { return null; } public void startActivity(Intent i) {} }"),
        ("android/content/Intent.java", "package android.content; public class Intent { public static final int FLAG_ACTIVITY_NEW_TASK = 1; public Intent(String a) {} public Intent addFlags(int f) { return this; } }"),
        ("android/provider/Settings.java", "package android.provider; public final class Settings { public static final String ACTION_DISPLAY_SETTINGS = \"disp\"; }"),
        ("com/nezha/control/SuExecutor.java", "package com.nezha.control; public final class SuExecutor { public static final class Result { public final boolean ok; public final String stdout; public final String stderr; public Result(boolean o, String s, String e){ ok=o; stdout=s; stderr=e; } } public static Result execRoot(String c, long t){ return new Result(false, \"\", \"\"); } public static String shellQuote(String s){ return \"'\" + s + \"'\"; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestDimming.java"
    harness.write_text(
        """
import com.nezha.control.DisplayDimmingHelper;
public class TestDimming {
    public static void main(String[] args) {
        if (DisplayDimmingHelper.isSafeCustomCommand("echo 1 > /vendor/foo")) throw new AssertionError("vendor must be blocked");
        if (DisplayDimmingHelper.isSafeCustomCommand("echo 0x2000 > /sys/class/mi_display/disp-DSI-0/disp_param")) throw new AssertionError("disp_param must be blocked");
        if (!DisplayDimmingHelper.isSafeCustomCommand("settings put system dc_back_light 1")) throw new AssertionError("safe settings cmd should pass");

        String sampleLog = "12-20 10:00:01.123 100 100 I libsensor-boledalgo: state DC:0\\n"
            + "12-20 10:05:12.456 100 100 I libsensor-boledalgo: updated DC:1\\n";
        String[] ts = new String[1];
        int dc = DisplayDimmingHelper.parseLogcatDcStatus(sampleLog, ts);
        if (dc != 1 || !"12-20 10:05:12.456".equals(ts[0])) {
            throw new AssertionError("Unexpected logcat DC parse: dc=" + dc + " ts=" + ts[0]);
        }

        DisplayDimmingHelper.DcStatus ro = DisplayDimmingHelper.parseProbeOutput(
            "---SYS---\\n---SEC---\\n---NODES---\\ndynamic_fps\\n---LOGCAT---\\n" + sampleLog, false);
        if (ro.isToggleSupported()) throw new AssertionError("Read-only probe must NOT claim toggle support");
        if (!DisplayDimmingHelper.classifyDcTileSubtitle(ro).contains("唯讀")) {
            throw new AssertionError("Subtitle must honestly state read-only: " + DisplayDimmingHelper.classifyDcTileSubtitle(ro));
        }
        System.out.println("DIMMING_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DisplayDimmingHelper.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestDimming"], text=True)
    assert "DIMMING_OK" in out


def test_wave2_timed_sig_bypass_and_temp_screenshot_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    sp_stub = src_dir / "android" / "os" / "SystemProperties.java"
    sp_stub.parent.mkdir(parents=True, exist_ok=True)
    sp_stub.write_text(
        """package android.os;
import java.util.*;
public final class SystemProperties {
    public static final Map<String, String> MAP = new HashMap<>();
    public static String get(String k, String d) { return MAP.getOrDefault(k, d); }
    public static int getInt(String k, int d) {
        try { return Integer.parseInt(MAP.getOrDefault(k, String.valueOf(d))); } catch (Exception e) { return d; }
    }
}""",
        encoding="utf-8",
    )

    harness = src_dir / "TestHooksWave2.java"
    harness.write_text(
        """
import android.os.SystemProperties;
import com.nezha.hooks.NezhaHooks;
public class TestHooksWave2 {
    private static void eq(String name, boolean got, boolean exp) {
        if (got != exp) throw new AssertionError(name + ": got=" + got + " exp=" + exp);
    }
    public static void main(String[] args) {
        long now = 1_700_000_000_000L;
        // Default unset -> all OFF (safe)
        eq("default_downgrade", NezhaHooks.isAllowDowngrade(), false);
        eq("default_sig", NezhaHooks.isDisableSigVerify(), false);
        eq("default_mismatch", NezhaHooks.isAllowSigMismatch(), false);
        eq("default_scan", NezhaHooks.isSkipInstallScan(), false);
        eq("default_ss", NezhaHooks.shouldBypassSecureFlag("com.bank.app"), false);

        // Timed grant active (30 min window)
        SystemProperties.MAP.put(NezhaHooks.PROP_SIG_BYPASS_UNTIL, String.valueOf(now + 1800_000L));
        eq("timed_active_fn", NezhaHooks.isTimedSigBypassActive(now), true);
        eq("timed_expired_fn", NezhaHooks.isTimedSigBypassActive(now + 1800_001L), false);

        // Real-clock active vs expired
        long realFuture = System.currentTimeMillis() + 60_000L;
        long realPast = System.currentTimeMillis() - 1_000L;
        SystemProperties.MAP.put(NezhaHooks.PROP_SIG_BYPASS_UNTIL, String.valueOf(realFuture));
        eq("real_future_downgrade", NezhaHooks.isAllowDowngrade(), true);
        eq("real_future_sig", NezhaHooks.isDisableSigVerify(), true);
        eq("real_future_scan", NezhaHooks.isSkipInstallScan(), true);
        // Safe mode fuse overrides active timed grant
        SystemProperties.MAP.put(NezhaHooks.PROP_SAFE_MODE, "1");
        eq("safe_mode_overrides_timed", NezhaHooks.isDisableSigVerify(), false);
        SystemProperties.MAP.put(NezhaHooks.PROP_SAFE_MODE, "0");

        // Expired -> stock enforcement immediately restored
        SystemProperties.MAP.put(NezhaHooks.PROP_SIG_BYPASS_UNTIL, String.valueOf(realPast));
        eq("real_past_downgrade", NezhaHooks.isAllowDowngrade(), false);
        eq("real_past_sig", NezhaHooks.isDisableSigVerify(), false);
        eq("real_past_mismatch", NezhaHooks.isAllowSigMismatch(), false);
        eq("real_past_scan", NezhaHooks.isSkipInstallScan(), false);

        // Reboot clears non-persistent property -> stock enforcement
        SystemProperties.MAP.remove(NezhaHooks.PROP_SIG_BYPASS_UNTIL);
        eq("reboot_cleared", NezhaHooks.isDisableSigVerify(), false);

        // Temporary screenshot bypass works independently & obeys safe_mode
        SystemProperties.MAP.put(NezhaHooks.PROP_TEMP_SCREENSHOT, "1");
        eq("temp_ss_on", NezhaHooks.shouldBypassSecureFlag("com.bank.app"), true);
        SystemProperties.MAP.put(NezhaHooks.PROP_SAFE_MODE, "1");
        eq("temp_ss_fuse", NezhaHooks.shouldBypassSecureFlag("com.bank.app"), false);
        SystemProperties.MAP.put(NezhaHooks.PROP_SAFE_MODE, "0");
        SystemProperties.MAP.put(NezhaHooks.PROP_TEMP_SCREENSHOT, "0");
        eq("temp_ss_off", NezhaHooks.shouldBypassSecureFlag("com.bank.app"), false);
        System.out.println("WAVE2_HOOKS_OK");
    }
}
""",
        encoding="utf-8",
    )
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        str(sp_stub),
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaHooks.java"),
        str(harness),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestHooksWave2"], text=True)
    assert "WAVE2_HOOKS_OK" in out


def test_wave2_config_backup_excludes_secrets_and_validates():
    cb_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ConfigBackupHelper.java").read_text(encoding="utf-8")
    for secret in ("nezha_keybox_xml", "private_key", "certificate", "stripForbiddenFields", "validateImportJson", "buildDiffPreview"):
        assert secret in cb_txt, f"ConfigBackupHelper missing secret guard/method: {secret}"
    assert "nezha_config_" in cb_txt
    assert "begin private key" in cb_txt.lower()
    assert "androidattestation" in cb_txt.lower()

    # IntegrityManagerActivity must NEVER print private key material
    im_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityManagerActivity.java").read_text(encoding="utf-8")
    assert "getSubjectX500Principal" in im_txt
    assert "getNotAfter" in im_txt
    assert "getPrivateKey" not in im_txt


def test_wave2_zero_deviceidle_whitelist_and_zero_polling():
    app_dir = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"
    wave2_files = (
        "DisplayDimmingHelper.java",
        "PrivateDnsTileService.java",
        "TileBypassChargeService.java",
        "ScreenshotBypassTileService.java",
        "CreativeModeHelper.java",
        "HardwareControlHelper.java",
        "ConfigBackupHelper.java",
        "IntegrityManagerActivity.java",
        "AppRulesActivity.java",
    )
    for fname in wave2_files:
        txt = (app_dir / fname).read_text(encoding="utf-8")
        for forbidden in ("deviceidle whitelist", "while (true)", "while(true)", "Thread.sleep(", "scheduleAtFixedRate", "WakeLock"):
            assert forbidden not in txt, f"{fname} must not contain polling/wake token: {forbidden}"


def test_wave3_selective_caller_rules_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", "package android.os; public final class SystemProperties { public static String get(String k, String d) { return d; } }"),
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/pm/PackageManager.java", "package android.content.pm; public class PackageManager { public int getPackageUid(String p, int f) { return -1; } }"),
        ("android/content/Context.java", "package android.content; public class Context { public ContentResolver getContentResolver() { return null; } public android.content.pm.PackageManager getPackageManager() { return null; } }"),
        ("android/app/Application.java", "package android.app; public class Application extends android.content.Context {}"),
        ("android/app/ActivityThread.java", "package android.app; public final class ActivityThread { public static Application currentApplication() { return null; } public static ActivityThread currentActivityThread() { return null; } public android.content.Context getSystemContext() { return null; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class Secure { public static String getString(ContentResolver c, String k) { return null; } } }"),
        ("org/json/JSONArray.java", "package org.json; import java.util.*; public class JSONArray { public int length(){return 0;} public String optString(int i, String d){return d;} public JSONObject optJSONObject(int i){return null;} }"),
        ("org/json/JSONObject.java", "package org.json; import java.util.*; public class JSONObject { public JSONObject(String s){} public JSONArray optJSONArray(String k){return null;} public JSONObject optJSONObject(String k){return null;} public Iterator<String> keys(){return Collections.<String>emptyList().iterator();} public String optString(String k, String d){return d;} public boolean optBoolean(String k, boolean d){return d;} }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestCallerRules.java"
    harness.write_text(
        """
import com.nezha.util.NezhaHideUtils;
import java.util.*;

public class TestCallerRules {
    private static void eq(String n, boolean got, boolean exp) {
        if (got != exp) throw new AssertionError(n + ": got=" + got + " exp=" + exp);
    }
    public static void main(String[] args) {
        Map<String, Set<String>> rules = new HashMap<>();
        rules.put("com.bank.app", new HashSet<>(Arrays.asList("me.weishu.kernelsu", "com.termux")));
        // Note: hiddenPkgs is EMPTY so KernelSU & Termux stay visible on launcher!
        NezhaHideUtils.HideConfig cfg = new NezhaHideUtils.HideConfig(
            Collections.emptySet(), rules, true, true, true, true, false
        );

        // Bank app CANNOT see KernelSU or Termux
        eq("bank_hides_ksu", NezhaHideUtils.evaluateFilter(10200, Collections.singleton("com.bank.app"), false, 10300, "me.weishu.kernelsu", cfg), true);
        eq("bank_hides_termux", NezhaHideUtils.evaluateFilter(10200, Collections.singleton("com.bank.app"), false, 10301, "com.termux", cfg), true);

        // Launcher STILL sees KernelSU & Termux!
        eq("launcher_sees_ksu", NezhaHideUtils.evaluateFilter(10131, Collections.singleton("com.miui.home"), true, 10300, "me.weishu.kernelsu", cfg), false);
        eq("launcher_sees_termux", NezhaHideUtils.evaluateFilter(10131, Collections.singleton("com.miui.home"), true, 10301, "com.termux", cfg), false);

        // Unrelated third-party app STILL sees KernelSU
        eq("other_app_sees_ksu", NezhaHideUtils.evaluateFilter(10255, Collections.singleton("com.chat.app"), false, 10300, "me.weishu.kernelsu", cfg), false);

        // Core exemptions ALWAYS allowed (UID 0, UID 1000, com.nezha.control, null callers)
        eq("uid0_allowed", NezhaHideUtils.evaluateFilter(0, Collections.singleton("com.bank.app"), false, 10300, "me.weishu.kernelsu", cfg), false);
        eq("uid1000_allowed", NezhaHideUtils.evaluateFilter(1000, Collections.singleton("android"), true, 10300, "me.weishu.kernelsu", cfg), false);
        eq("nezha_control_allowed", NezhaHideUtils.evaluateFilter(10120, Collections.singleton("com.nezha.control"), true, 10300, "me.weishu.kernelsu", cfg), false);
        eq("null_caller_safe", NezhaHideUtils.evaluateFilter(99001, null, false, 10300, "me.weishu.kernelsu", cfg), false);
        System.out.println("WAVE3_CALLER_RULES_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaHideUtils.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestCallerRules"], text=True)
    assert "WAVE3_CALLER_RULES_OK" in out


def test_wave3_scene_hook_transitions_and_debounce_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", "package android.os; import java.util.*; public final class SystemProperties { public static final Map<String,String> MAP = new HashMap<>(); public static String get(String k, String d){ return MAP.getOrDefault(k, d); } }"),
        ("android/os/Looper.java", "package android.os; public class Looper {}"),
        ("android/os/Handler.java", "package android.os; public class Handler { public Handler(Looper l){} public boolean post(Runnable r){ return false; } }"),
        ("android/os/HandlerThread.java", "package android.os; public class HandlerThread extends Thread { public HandlerThread(String n){ super(n); } public Looper getLooper(){ return new Looper(); } }"),
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/Intent.java", "package android.content; public class Intent { public static final int FLAG_RECEIVER_FOREGROUND=1; public static final int FLAG_INCLUDE_STOPPED_PACKAGES=2; public Intent(String a){} public Intent setClassName(String p, String c){return this;} public Intent putExtra(String k, String v){return this;} public Intent addFlags(int f){return this;} }"),
        ("android/content/Context.java", "package android.content; public class Context { public ContentResolver getContentResolver(){ return null; } public void sendBroadcast(Intent i, String p){} }"),
        ("android/app/Application.java", "package android.app; public class Application extends android.content.Context {}"),
        ("android/app/ActivityThread.java", "package android.app; public final class ActivityThread { public static Application currentApplication(){ return null; } public static ActivityThread currentActivityThread(){ return null; } public android.content.Context getSystemContext(){ return null; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class Secure { public static String getString(ContentResolver c, String k){ return null; } } }"),
        ("org/json/JSONObject.java", "package org.json; import java.util.*; public class JSONObject { public JSONObject(String s){} public Iterator<String> keys(){ return Collections.<String>emptyList().iterator(); } public JSONObject optJSONObject(String k){ return null; } public boolean optBoolean(String k, boolean d){ return d; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestSceneHook.java"
    harness.write_text(
        """
import android.os.SystemProperties;
import com.nezha.util.NezhaSceneHook;
import java.util.*;

public class TestSceneHook {
    public static void main(String[] args) {
        NezhaSceneHook.resetStateForTest();
        List<String> events = new ArrayList<>();
        NezhaSceneHook.Dispatcher disp = (np, pp) -> events.add(pp + "->" + np);
        NezhaSceneHook.SceneSnapshot snap = new NezhaSceneHook.SceneSnapshot(
            "1", new HashSet<>(Arrays.asList("com.game.genshin", "com.camera.motioncam"))
        );

        // Untracked <-> untracked: ZERO dispatches
        if (NezhaSceneHook.evaluateTransition("com.miui.home", snap, 1000L, disp)) throw new AssertionError("home must not dispatch");
        if (NezhaSceneHook.evaluateTransition("com.android.chrome", snap, 2000L, disp)) throw new AssertionError("home->chrome must not dispatch");
        if (!events.isEmpty()) throw new AssertionError("Expected 0 events for untracked switches");

        // Enter tracked game -> dispatches
        if (!NezhaSceneHook.evaluateTransition("com.game.genshin", snap, 3000L, disp)) throw new AssertionError("enter game must dispatch");
        // Duplicate same pkg -> ignored
        if (NezhaSceneHook.evaluateTransition("com.game.genshin", snap, 3050L, disp)) throw new AssertionError("dup pkg must not dispatch");
        // Rapid leave within debounce window -> suppressed
        if (NezhaSceneHook.evaluateTransition("com.miui.home", snap, 3100L, disp)) throw new AssertionError("rapid leave must be debounced");
        // Enter again then leave after debounce -> dispatches
        NezhaSceneHook.evaluateTransition("com.game.genshin", snap, 4000L, disp);
        if (!NezhaSceneHook.evaluateTransition("com.miui.home", snap, 4500L, disp)) throw new AssertionError("leave after debounce must dispatch");

        // Safe mode fuse bypasses onTopResumedPackageChanged completely
        int before = NezhaSceneHook.getDispatchCount();
        SystemProperties.MAP.put(NezhaSceneHook.PROP_SAFE_MODE, "1");
        SystemProperties.MAP.put(NezhaSceneHook.PROP_SCENE_AUTO_ENABLE, "1");
        SystemProperties.MAP.put(NezhaSceneHook.PROP_SCENE_RULES_VER, "1");
        NezhaSceneHook.onTopResumedPackageChanged("com.game.genshin");
        if (NezhaSceneHook.getDispatchCount() != before) throw new AssertionError("safe_mode must bypass scene hook");

        System.out.println("WAVE3_SCENE_HOOK_OK:" + events.size());
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaSceneHook.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestSceneHook"], text=True)
    assert "WAVE3_SCENE_HOOK_OK:3" in out


def test_wave3_scene_smali_patch_and_skip_flag(tmp_path: Path):
    # 1. Explicit safe ActivityRecord signature gets patched cleanly
    sample_smali = """\
.class public Lcom/android/server/wm/ActivityTaskSupervisor;
.super Ljava/lang/Object;

.method public setResumedActivityUncheckLocked(Lcom/android/server/wm/ActivityRecord;Ljava/lang/String;)V
    .locals 1
    return-void
.end method
"""
    patched, applied, skipped = pf.patch_scene_switch_smali(sample_smali)
    assert applied == ["setResumedActivityUncheckLocked(Lcom/android/server/wm/ActivityRecord;Ljava/lang/String;)V"]
    assert skipped == []
    assert "Lcom/nezha/util/NezhaSceneHook;->onTopResumedActivityChanged(Ljava/lang/Object;)V" in patched
    # Idempotent re-run
    _, applied2, skipped2 = pf.patch_scene_switch_smali(patched)
    assert applied2 == [] and len(skipped2) == 1

    # 2. Ambiguous signature is NOT blind-patched and emits diagnostic candidate
    ambig_dir = tmp_path / "ambig" / "com" / "android" / "server" / "wm"
    ambig_dir.mkdir(parents=True)
    ambig_file = ambig_dir / "ActivityTaskSupervisor.smali"
    orig_ambig = """\
.class public Lcom/android/server/wm/ActivityTaskSupervisor;
.super Ljava/lang/Object;

.method public updateTopResumedActivityCustom(I)V
    .locals 1
    return-void
.end method
"""
    ambig_file.write_text(orig_ambig, encoding="utf-8")
    cands: list[str] = []
    res = pf._apply_smali_dir_patches(
        tmp_path / "ambig", "services", skip_app_hide=True, skip_scene_hook=False, scene_candidates_out=cands
    )
    assert res == []
    assert ambig_file.read_text(encoding="utf-8") == orig_ambig
    assert len(cands) == 1 and "updateTopResumedActivityCustom(I)V" in cands[0]

    # 3. build_rom.sh --skip-scene-hook --dry-run
    dummy_in = tmp_path / "rom_in"
    dummy_in.mkdir()
    dry = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--skip-scene-hook", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "Scene Auto Hook : SKIPPED" in dry.stdout


def test_wave3_manifest_scene_receiver_and_config_backup():
    import re
    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    m = re.search(r'<receiver[^>]*android:name="\.SceneSwitchReceiver".*?</receiver>', manifest_txt, re.DOTALL)
    assert m is not None, "SceneSwitchReceiver missing from AndroidManifest.xml"
    block = m.group(0)
    assert 'android:permission="android.permission.WRITE_SECURE_SETTINGS"' in block
    assert "com.nezha.control.action.SCENE_SWITCH" in block

    cb_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ConfigBackupHelper.java").read_text(encoding="utf-8")
    for key in ('"caller_rules"', '"scene_rules"', '"scene_auto_enable"'):
        assert key in cb_txt, f"ConfigBackupHelper missing Wave 3 key: {key}"

    ha_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "HiddenAppsActivity.java").read_text(encoding="utf-8")
    assert "syscall" in ha_txt and "/sdcard/Android/data/" in ha_txt
    assert "一鍵帶入常用 Root 工具鏈" in ha_txt


def test_scene_hook_atms_set_last_resumed_and_miui_scan(tmp_path: Path):
    sample_atms = """\
.class public Lcom/android/server/wm/ActivityTaskManagerService;
.super Ljava/lang/Object;

.method public setLastResumedActivityUncheckLocked(Lcom/android/server/wm/ActivityRecord;Ljava/lang/String;)V
    .locals 0
    return-void
.end method
"""
    patched, applied, skipped = pf.patch_scene_switch_smali(sample_atms)
    assert applied == ["setLastResumedActivityUncheckLocked(Lcom/android/server/wm/ActivityRecord;Ljava/lang/String;)V"]
    assert skipped == []
    assert "invoke-static/range {p1 .. p1}, Lcom/nezha/util/NezhaSceneHook;->onTopResumedActivityChanged(Ljava/lang/Object;)V" in patched
    # Idempotency check
    _, applied2, skipped2 = pf.patch_scene_switch_smali(patched)
    assert applied2 == []
    assert skipped2 == applied

    # Works cleanly in miui-services.jar scan as well if HyperOS hosts it there
    miui_dir = tmp_path / "miui_atms" / "com" / "android" / "server" / "wm"
    miui_dir.mkdir(parents=True)
    atms_file = miui_dir / "ActivityTaskManagerService.smali"
    atms_file.write_text(sample_atms, encoding="utf-8")
    res = pf._apply_smali_dir_patches(
        tmp_path / "miui_atms",
        "miui-services",
        skip_install_bypass=True,
        skip_scene_hook=False,
    )
    assert any("ActivityTaskManagerService.smali" in r.file_path and r.patches_applied for r in res)

    # Report counts it as HIT with zero misses when freeform also hits
    report = pf.format_hook_report([
        {
            "jar": "/tmp/services.jar",
            "target_kind": "services",
            "patched_dexes": ["classes.dex"],
            "hooks_injected_as": None,
            "results": [
                pf.PatchResult("/tmp/MiuiFreeFormManagerService.smali", ["getMaxMiuiFreeFormStackCount(I)I"], []),
            ],
        },
        {
            "jar": "/tmp/miui-services.jar",
            "target_kind": "miui-services",
            "patched_dexes": ["classes2.dex"],
            "hooks_injected_as": None,
            "results": res,
        },
    ])
    assert "[MISS]" not in report
    assert "[HIT ] ActivityTaskManagerService.setLastResumedActivityUncheckLocked" in report
    assert "missed=0 hit=2 skip=0 miss=0" in report


def test_scene_hook_activity_record_null_and_fallbacks_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", "package android.os; import java.util.*; public final class SystemProperties { public static final Map<String,String> MAP = new HashMap<>(); public static String get(String k, String d){ return MAP.getOrDefault(k, d); } }"),
        ("android/os/Looper.java", "package android.os; public class Looper {}"),
        ("android/os/Handler.java", "package android.os; public class Handler { public Handler(Looper l){} public boolean post(Runnable r){ return false; } }"),
        ("android/os/HandlerThread.java", "package android.os; public class HandlerThread extends Thread { public HandlerThread(String n){ super(n); } public Looper getLooper(){ return new Looper(); } }"),
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/Intent.java", "package android.content; public class Intent { public static final int FLAG_RECEIVER_FOREGROUND=1; public static final int FLAG_INCLUDE_STOPPED_PACKAGES=2; public Intent(String a){} public Intent setClassName(String p, String c){return this;} public Intent putExtra(String k, String v){return this;} public Intent addFlags(int f){return this;} }"),
        ("android/content/Context.java", "package android.content; public class Context { public ContentResolver getContentResolver(){ return null; } public void sendBroadcast(Intent i, String p){} }"),
        ("android/app/Application.java", "package android.app; public class Application extends android.content.Context {}"),
        ("android/app/ActivityThread.java", "package android.app; public final class ActivityThread { public static Application currentApplication(){ return null; } public static ActivityThread currentActivityThread(){ return null; } public android.content.Context getSystemContext(){ return null; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class Secure { public static String getString(ContentResolver c, String k){ return null; } } }"),
        ("org/json/JSONObject.java", "package org.json; import java.util.*; public class JSONObject { public JSONObject(String s){} public Iterator<String> keys(){ return Collections.<String>emptyList().iterator(); } public JSONObject optJSONObject(String k){ return null; } public boolean optBoolean(String k, boolean d){ return d; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestResolvePkg.java"
    harness.write_text(
        """
import android.os.SystemProperties;
import com.nezha.util.NezhaSceneHook;

public class TestResolvePkg {
    static class DirectPkg { public String packageName; DirectPkg(String p) { this.packageName = p; } }
    static class InfoBox { public String packageName; InfoBox(String p) { this.packageName = p; } }
    static class ViaInfo { public InfoBox info; ViaInfo(String p) { this.info = new InfoBox(p); } }
    static class ViaGetter { private final String p; ViaGetter(String p) { this.p = p; } public String getPackageName() { return p; } }
    static class PrivatePkg { private String packageName; PrivatePkg(String p) { this.packageName = p; } }
    static class NullFallback { public String packageName = null; public InfoBox info = new InfoBox("com.fallback.info"); }
    static class EmptyRec {}

    public static void main(String[] args) {
        NezhaSceneHook.resetStateForTest();
        SystemProperties.MAP.put(NezhaSceneHook.PROP_SAFE_MODE, "0");
        SystemProperties.MAP.put(NezhaSceneHook.PROP_SCENE_AUTO_ENABLE, "1");

        // Null ActivityRecord must never throw
        NezhaSceneHook.onTopResumedActivityChanged(null);
        if (NezhaSceneHook.resolvePackageName(null) != null) throw new AssertionError("null must return null");
        if (!"com.direct.app".equals(NezhaSceneHook.resolvePackageName(new DirectPkg("com.direct.app")))) throw new AssertionError("direct failed");
        if (!"com.private.app".equals(NezhaSceneHook.resolvePackageName(new PrivatePkg("com.private.app")))) throw new AssertionError("private failed");
        if (!"com.info.app".equals(NezhaSceneHook.resolvePackageName(new ViaInfo("com.info.app")))) throw new AssertionError("info.packageName failed");
        if (!"com.getter.app".equals(NezhaSceneHook.resolvePackageName(new ViaGetter("com.getter.app")))) throw new AssertionError("getPackageName failed");
        if (!"com.fallback.info".equals(NezhaSceneHook.resolvePackageName(new NullFallback()))) throw new AssertionError("null field fallback failed");
        if (NezhaSceneHook.resolvePackageName(new EmptyRec()) != null) throw new AssertionError("empty must return null");

        System.out.println("SCENE_RESOLVE_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaSceneHook.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestResolvePkg"], text=True)
    assert "SCENE_RESOLVE_OK" in out


def test_scene_miss_report_jar_prefix_and_verify_warn(tmp_path: Path):
    import sys
    sys.path.insert(0, str(REPO_ROOT / "scripts"))
    import verify_rom_package as vrp

    report = pf.format_hook_report([
        {
            "jar": "/tmp/services.jar",
            "target_kind": "services",
            "patched_dexes": ["classes.dex"],
            "hooks_injected_as": None,
            "results": [
                pf.PatchResult("/tmp/MiuiFreeFormManagerService.smali", ["getMaxMiuiFreeFormStackCount(I)I"], []),
            ],
            "scene_candidates": [
                "com/android/server/wm/ActivityTaskManagerService.onTopResumedCustom(I)V",
            ],
        },
        {
            "jar": "/tmp/miui-services.jar",
            "target_kind": "miui-services",
            "patched_dexes": [],
            "hooks_injected_as": None,
            "results": [],
            "scene_candidates": [
                "[miui-services] com/android/server/wm/ActivityTaskManagerServiceStub.updateTopResumedActivity(Lcom/android/server/wm/ActivityRecord;Lcom/android/server/wm/ActivityRecord;)V",
            ],
        },
    ])
    assert "[CROSS-JAR RULE CHECKS]" in report
    assert "[MISS] NezhaSceneHook.* -> NOT FOUND in services.jar, miui-services.jar" in report
    assert "- [services] com/android/server/wm/ActivityTaskManagerService.onTopResumedCustom(I)V" in report
    assert "- [miui-services] com/android/server/wm/ActivityTaskManagerServiceStub.updateTopResumedActivity(" in report
    assert report.index("[MISS] NezhaSceneHook.*") < report.index("- [services] com/android/server/wm/ActivityTaskManagerService.onTopResumedCustom")
    assert report.index("[MISS] NezhaSceneHook.*") < report.index("- [miui-services] com/android/server/wm/ActivityTaskManagerServiceStub.updateTopResumedActivity")
    assert (
        f"Summary: jars=2 smali_files=1 applied=1 skipped=0 missed=1 hit=1 skip=0 miss=1 "
        f"rule_groups={len(pf.HOOK_RULES)} matched_entries=1 applied_methods=1"
    ) in report

    # verify_rom_package.py must emit WARN (not OK) when missed > 0
    release_dir = tmp_path / "rel"
    (release_dir / "images").mkdir(parents=True)
    (release_dir / "framework_patch_report.txt").write_text(report, encoding="utf-8")
    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(vrp.sm, "verify_release_images", lambda *a, **kw: ["mock_ok"])
        mp.setattr(vrp, "verify_flash_scripts_safety", lambda *a, **kw: None)
        mp.setattr(vrp, "verify_sha256sums", lambda *a, **kw: None)
        mp.setattr(vrp, "inspect_super_and_erofs", lambda *a, **kw: None)
        check_rep = vrp.run_verification(release_dir, REPO_ROOT / "tools")
    assert check_rep.failed_count == 0
    preflash_md = (release_dir / "PREFLASH_CHECK_REPORT.txt").read_text(encoding="utf-8")
    assert "| **WARN** | 框架 Hook 命中透明化報告 (framework_patch_report.txt) |" in preflash_md
    assert "missed=1" in preflash_md
    assert "rule_groups=" in preflash_md


def test_app_locale_helper_validation_and_parsing_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/Looper.java", "package android.os; public class Looper { public static Looper getMainLooper(){ return null; } public static Looper myLooper(){ return null; } }"),
        ("android/util/Log.java", "package android.util; public final class Log { public static int w(String t, String m){ return 0; } }"),
        ("android/net/Uri.java", "package android.net; public class Uri { public static Uri parse(String s){ return new Uri(); } }"),
        ("android/content/Intent.java", "package android.content; import android.net.Uri; public class Intent { public static final int FLAG_ACTIVITY_NEW_TASK=1; public Intent(String a){} public Intent setData(Uri u){ return this; } public Intent addFlags(int f){ return this; } }"),
        ("android/content/Context.java", "package android.content; public class Context { public void startActivity(Intent i){} }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestAppLocale.java"
    harness.write_text(
        """
import com.nezha.control.AppLocaleHelper;

public class TestAppLocale {
    private static void ok(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // Package name validation
        ok(AppLocaleHelper.isValidPackageName("com.google.android.apps.photos"), "valid photos pkg");
        ok(AppLocaleHelper.isValidPackageName("jp.co.example_app1.main"), "valid underscore/digit pkg");
        ok(!AppLocaleHelper.isValidPackageName(null), "null pkg");
        ok(!AppLocaleHelper.isValidPackageName(""), "empty pkg");
        ok(!AppLocaleHelper.isValidPackageName("single"), "single segment pkg");
        ok(!AppLocaleHelper.isValidPackageName("com.evil; rm -rf /"), "semicolon injection");
        ok(!AppLocaleHelper.isValidPackageName("com.evil`id`"), "backtick injection");
        ok(!AppLocaleHelper.isValidPackageName("com.evil.pkg name"), "space in pkg");
        ok(!AppLocaleHelper.isValidPackageName("../etc/passwd"), "path traversal pkg");
        ok(!AppLocaleHelper.isValidPackageName("123.bad.pkg"), "digit leading pkg");

        // Locale tag validation
        ok(AppLocaleHelper.isValidLocaleTag(""), "empty reset allowed");
        ok(AppLocaleHelper.isValidLocaleTag("zh-Hant-TW"), "zh-Hant-TW");
        ok(AppLocaleHelper.isValidLocaleTag("zh-Hans-CN"), "zh-Hans-CN");
        ok(AppLocaleHelper.isValidLocaleTag("en-US"), "en-US");
        ok(AppLocaleHelper.isValidLocaleTag("ja-JP,en-US"), "multi fallback tags");
        ok(!AppLocaleHelper.isValidLocaleTag(null), "null tag");
        ok(!AppLocaleHelper.isValidLocaleTag("ja-JP; rm -rf"), "semicolon in locale");
        ok(!AppLocaleHelper.isValidLocaleTag("`id`"), "backtick in locale");
        ok(!AppLocaleHelper.isValidLocaleTag("en-US | cat"), "pipe in locale");
        ok(!AppLocaleHelper.isValidLocaleTag("zh TW"), "space in locale");
        ok(!AppLocaleHelper.isValidLocaleTag("../en"), "traversal in locale");
        ok(!AppLocaleHelper.isValidLocaleTag("ja-JP,"), "trailing comma");
        ok(!AppLocaleHelper.isValidLocaleTag(",ja-JP"), "leading comma");

        // parseGetAppLocalesOutput
        ok("ja-JP,en-US".equals(AppLocaleHelper.parseGetAppLocalesOutput("Locales for com.example.app are [ja-JP,en-US]")), "multi parse");
        ok("zh-Hant-TW".equals(AppLocaleHelper.parseGetAppLocalesOutput("Locales for com.example.app are [zh-Hant-TW].")), "single parse with dot");
        ok("".equals(AppLocaleHelper.parseGetAppLocalesOutput("Locales for com.example.app are empty.")), "empty sentence");
        ok("".equals(AppLocaleHelper.parseGetAppLocalesOutput("Locales for com.example.app are []")), "empty brackets");
        ok("".equals(AppLocaleHelper.parseGetAppLocalesOutput("")), "blank output");
        ok(AppLocaleHelper.parseGetAppLocalesOutput("Error: Unknown command: get-app-locales") == null, "error output -> null");
        ok(AppLocaleHelper.parseGetAppLocalesOutput("Exception occurred while executing") == null, "exception output -> null");
        ok(AppLocaleHelper.parseGetAppLocalesOutput("unexpected gibberish") == null, "unexpected -> null");
        ok(AppLocaleHelper.parseGetAppLocalesOutput(null) == null, "null stdout -> null");

        System.out.println("APP_LOCALE_JVM_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppLocaleHelper.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestAppLocale"], text=True)
    assert "APP_LOCALE_JVM_OK" in out


def test_app_vulkan_helper_validation_and_csv_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/Looper.java", "package android.os; public class Looper { public static Looper getMainLooper(){ return null; } public static Looper myLooper(){ return null; } }"),
        ("android/util/Log.java", "package android.util; public final class Log { public static int w(String t, String m){ return 0; } }"),
        ("android/net/Uri.java", "package android.net; public class Uri { public static Uri parse(String s){ return new Uri(); } }"),
        ("android/content/Intent.java", "package android.content; import android.net.Uri; public class Intent { public static final int FLAG_ACTIVITY_NEW_TASK=1; public Intent(String a){} public Intent setData(Uri u){ return this; } public Intent addFlags(int f){ return this; } }"),
        ("android/content/Context.java", "package android.content; public class Context { public void startActivity(Intent i){} }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestAppVulkan.java"
    harness.write_text(
        """
import com.nezha.control.AppVulkanHelper;
import java.util.LinkedHashMap;

public class TestAppVulkan {
    private static void ok(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        ok(AppVulkanHelper.isValidAngleMode("default"), "default valid");
        ok(AppVulkanHelper.isValidAngleMode("native"), "native valid");
        ok(AppVulkanHelper.isValidAngleMode("angle"), "angle valid");
        ok(!AppVulkanHelper.isValidAngleMode("vulkan"), "vulkan rejected");
        ok(!AppVulkanHelper.isValidAngleMode("angle;id"), "injection rejected");
        ok(!AppVulkanHelper.isValidAngleMode(null), "null rejected");

        // null, "null", empty
        AppVulkanHelper.AngleSelectionState s1 = AppVulkanHelper.parseAngleSelectionMap(null, "null");
        ok(!s1.malformed && s1.map.isEmpty(), "null/'null' must be clean empty");
        AppVulkanHelper.AngleSelectionState s2 = AppVulkanHelper.parseAngleSelectionMap("", "");
        ok(!s2.malformed && s2.map.isEmpty(), "empty must be clean empty");

        // Multiple aligned entries + dropping default/invalid modes
        AppVulkanHelper.AngleSelectionState s3 = AppVulkanHelper.parseAngleSelectionMap(
                "com.game.a,com.game.b,com.game.c",
                "angle,native,default"
        );
        ok(!s3.malformed, "aligned parse must not be malformed");
        ok(s3.map.size() == 2, "default entry dropped, expected 2");
        ok("angle".equals(s3.map.get("com.game.a")), "game.a angle");
        ok("native".equals(s3.map.get("com.game.b")), "game.b native");

        // Mismatched lengths -> malformed=true (must refuse silent overwrite)
        AppVulkanHelper.AngleSelectionState s4 = AppVulkanHelper.parseAngleSelectionMap(
                "com.game.a,com.game.b",
                "angle"
        );
        ok(s4.malformed, "length mismatch must be malformed");
        AppVulkanHelper.AngleSelectionState s5 = AppVulkanHelper.parseAngleSelectionMap("com.game.a", "null");
        ok(s5.malformed, "one-sided null must be malformed");

        // Serialize removes default & keeps order
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put("com.game.one", "angle");
        m.put("com.game.two", "default");
        m.put("com.game.three", "native");
        m.put("bad;pkg", "angle");
        AppVulkanHelper.CsvPair pair = AppVulkanHelper.serializeAngleSelectionMap(m);
        ok("com.game.one,com.game.three".equals(pair.pkgsCsv), "serialized pkgsCsv: " + pair.pkgsCsv);
        ok("angle,native".equals(pair.valuesCsv), "serialized valuesCsv: " + pair.valuesCsv);

        AppVulkanHelper.CsvPair emptyPair = AppVulkanHelper.serializeAngleSelectionMap(new LinkedHashMap<>());
        ok("".equals(emptyPair.pkgsCsv) && "".equals(emptyPair.valuesCsv), "empty serialize");

        System.out.println("APP_VULKAN_JVM_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppLocaleHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppVulkanHelper.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestAppVulkan"], text=True)
    assert "APP_VULKAN_JVM_OK" in out


def test_v270_locale_vulkan_static_safety_checks():
    import re

    def strip_java_comments(src: str) -> str:
        src = re.sub(r"/\*.*?\*/", "", src, flags=re.DOTALL)
        return re.sub(r"//.*", "", src)

    for rel in (
        "app/src/com/nezha/control/AppLocaleHelper.java",
        "app/src/com/nezha/control/AppVulkanHelper.java",
    ):
        code = strip_java_comments((REPO_ROOT / rel).read_text(encoding="utf-8"))
        assert "SuExecutor." in code, f"{rel} must route privileged commands via SuExecutor"
        assert "while (true)" not in code and "while(true)" not in code, f"{rel} must have zero polling loops"
        assert "deviceidle whitelist" not in code, f"{rel} must never touch deviceidle whitelist"
        assert 'File("/sys' not in code and 'File("/vendor' not in code, f"{rel} must not directly probe /sys or /vendor via File"

    prop_txt = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    assert "debug.hwui.renderer=skiavk" not in prop_txt
    assert "angle_gl_driver_all_angle=1" not in prop_txt

    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert len(re.findall(r"<service\b", manifest_txt)) == 20
    assert "CHANGE_CONFIGURATION" not in manifest_txt

    cb_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ConfigBackupHelper.java").read_text(encoding="utf-8")
    assert '"app_locales"' in cb_txt
    assert '"app_angle_modes"' in cb_txt


def _make_fake_boot_img(version: int, kmi_tag: bytes, ikconfig_text: str | None = None) -> bytes:
    import gzip
    import struct

    hdr = bytearray(64)
    hdr[:8] = b"ANDROID!"
    struct.pack_into("<I", hdr, 40, version)
    payload = kmi_tag + b"\x00"
    if ikconfig_text is not None:
        payload += b"IKCFG_ST" + gzip.compress(ikconfig_text.encode("utf-8")) + b"IKCFG_ED"
    return bytes(hdr) + payload


def test_custom_no_ksu_gki_with_lkm_and_verify_guard(tmp_path: Path):
    import sys
    sys.path.insert(0, str(REPO_ROOT / "scripts"))
    import selinux_merge as sm
    import verify_rom_package as vrp

    # 1. CLI --custom-boot / --custom-boot-has-ksu / --skip-custom-boot dry-run
    dummy_in = tmp_path / "rom_in"
    dummy_in.mkdir()
    custom_b = tmp_path / "my_gki_boot.img"
    custom_b.write_bytes(_make_fake_boot_img(4, b"android16-6.12"))
    dry = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--custom-boot", str(custom_b), "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "CUSTOM No-KSU GKI + LKM KernelSU" in dry.stdout
    assert "keeps patch_ksu.sh" in dry.stdout
    dry_bksu = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--custom-boot", str(custom_b), "--custom-boot-has-ksu", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "built-in KSU" in dry_bksu.stdout
    dry_skip = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--custom-boot", str(custom_b), "--skip-custom-boot", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "KernelSU LKM" in dry_skip.stdout

    # 2. 11-file allowlist accepts boot_stock.img
    assert "boot_stock.img" in sm.ALLOWED_RELEASE_IMAGES
    assert len(sm.ALLOWED_RELEASE_IMAGES) == 11

    # 3. Default No-KSU GKI + LKM verification guards
    rel = tmp_path / "rel"
    imgs = rel / "images"
    imgs.mkdir(parents=True)
    ok_cfg = "CONFIG_EROFS_FS=y\nCONFIG_EROFS_FS_ZIP=y\nCONFIG_EROFS_FS_ZIP_LZ4HC=y\n"

    (imgs / "boot_stock.img").write_bytes(_make_fake_boot_img(4, b"android16-6.12"))
    (imgs / "boot.img").write_bytes(_make_fake_boot_img(4, b"android16-6.12", ok_cfg))
    ib_stock = _make_fake_boot_img(4, b"init_stock")
    ib_lkm = _make_fake_boot_img(4, b"init_ksu_patched")
    (imgs / "init_boot_stock.img").write_bytes(ib_stock)
    (imgs / "init_boot.img").write_bytes(ib_lkm)
    rep_ok = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_ok, dlkm_kmi="android16-6.12")
    assert rep_ok.failed_count == 0

    # Default No-KSU GKI with unpatched init_boot == init_boot_stock -> FAIL!
    (imgs / "init_boot.img").write_bytes(ib_stock)
    rep_unpatched = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_unpatched, dlkm_kmi="android16-6.12")
    assert any(st == "FAIL" and "init_boot" in t for st, t, _ in rep_unpatched.items)

    # Built-in KSU mode (opt-in): init_boot == init_boot_stock PASSES; != FAILS
    (rel / "BUILD_INFO.txt").write_text("Kernel Mode      : Custom GKI (built-in KSU, my.img)\n", encoding="utf-8")
    rep_bk_ok = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_bk_ok, dlkm_kmi="android16-6.12")
    assert rep_bk_ok.failed_count == 0
    (imgs / "init_boot.img").write_bytes(ib_lkm)
    rep_bk_bad = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_bk_bad, dlkm_kmi="android16-6.12")
    assert any(st == "FAIL" and "init_boot" in t for st, t, _ in rep_bk_bad.items)
    (rel / "BUILD_INFO.txt").unlink()

    # header version mismatch -> FAIL
    (imgs / "boot.img").write_bytes(_make_fake_boot_img(3, b"android16-6.12", ok_cfg))
    rep_hv = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_hv, dlkm_kmi="android16-6.12")
    assert any(st == "FAIL" and "標頭版本" in t for st, t, _ in rep_hv.items)

    # KMI mismatch -> FAIL
    (imgs / "boot.img").write_bytes(_make_fake_boot_img(4, b"android15-6.6", ok_cfg))
    rep_kmi = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_kmi, dlkm_kmi="android16-6.12")
    assert any(st == "FAIL" and "KMI" in t for st, t, _ in rep_kmi.items)

    # Unparseable KMI & IKCONFIG -> WARN (not FAIL)
    (imgs / "boot.img").write_bytes(_make_fake_boot_img(4, b"unknown_magic_tag"))
    rep_warn = vrp.CheckReport()
    vrp.verify_custom_gki_kernel(rel, imgs, rep_warn, dlkm_kmi=None)
    assert rep_warn.failed_count == 0
    assert any(st == "WARN" and "KMI" in t for st, t, _ in rep_warn.items)
    assert any(st == "WARN" and "IKCONFIG" in t for st, t, _ in rep_warn.items)

    # super.img low margin constant (< 50 MiB) check
    assert vrp.SUPER_LOW_MARGIN_BYTES == 50 * 1024 * 1024
    vrp_src = (REPO_ROOT / "scripts" / "verify_rom_package.py").read_text(encoding="utf-8")
    assert "remain_bytes < SUPER_LOW_MARGIN_BYTES" in vrp_src
    assert "透過 framework.jar 共用 NezhaHooks (hooks_dex=none)" in vrp_src


def test_upgrade_cleaner_same_base_version_trigger():
    script = REPO_ROOT / "scripts" / "ksu_boot" / "nezha_upgrade_cleaner.sh"
    subprocess.run(["sh", "-n", str(script)], check=True)
    txt = script.read_text(encoding="utf-8")
    assert "ro.build.version.incremental" in txt
    assert "/data/system/package_cache/*" in txt
    assert "ro.nezha.control.version_code" in txt
    assert "ro.nezha.rom.build_ts" in txt
    assert 'CURRENT_FINGERPRINT="${INC}|${CTRL_VER}|${BUILD_TS}"' in txt

    build_txt = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    assert 'tweaks["ro.nezha.rom.build_ts"] = build_ts' in build_txt


def test_tw_region_profile_keep_and_extra_debloat(tmp_path: Path):
    keep_tw = REPO_ROOT / "config" / "keep_tw.list"
    deb_tw = REPO_ROOT / "config" / "debloat_tw.list"
    deb_global = REPO_ROOT / "config" / "debloat_global.list"
    old_extra = REPO_ROOT / "config" / "debloat_tw_extra.list"
    assert keep_tw.is_file() and deb_tw.is_file()
    assert not old_extra.exists(), "debloat_tw_extra.list must be removed after merging into debloat_tw.list"

    def _parse_pkgs(p: Path):
        return [
            ln.split("#", 1)[0].strip()
            for ln in p.read_text(encoding="utf-8").splitlines()
            if ln.split("#", 1)[0].strip()
        ]

    keep_pkgs = set(_parse_pkgs(keep_tw))
    deb_pkgs = _parse_pkgs(deb_tw)
    global_pkgs = set(_parse_pkgs(deb_global))

    assert len(deb_pkgs) == len(set(deb_pkgs)), "debloat_tw.list must not contain duplicates"
    assert global_pkgs.issubset(set(deb_pkgs)), "debloat_tw.list must include all debloat_global.list entries"

    for extra_req in (
        "com.miui.daemon",
        "com.miui.android.fashiongallery",
        "com.miui.hybrid",
        "com.miui.hybrid.accessory",
        "com.xiaomi.barrage",
        "com.miui.touchassistant",
        "com.miui.phrase",
        "com.tencent.soter.soterserver",
        "com.android.traceur",
        "com.android.providers.partnerbookmarks",
        "com.android.egg",
        "com.google.android.printservice.recommendation",
    ):
        assert extra_req in deb_pkgs, f"debloat_tw.list missing TW extra item: {extra_req}"

    for req in (
        "com.xiaomi.incallui",
        "com.android.cellbroadcastreceiver",
        "com.google.android.cellbroadcastreceiver",
        "com.miui.cloudservice",
        "com.xiaomi.aicr",
        "com.google.android.as",
    ):
        assert req in keep_pkgs, f"keep_tw.list missing {req}"
    assert "com.miui.yellowpage" not in keep_pkgs
    assert "com.miui.yellowpage" in deb_pkgs
    assert "com.miui.joyose" not in deb_pkgs
    assert not (keep_pkgs & set(deb_pkgs)), f"Overlap between keep_tw.list and debloat_tw.list: {keep_pkgs & set(deb_pkgs)}"

    # Verify original 3-arg resolve_debloat_packages signature works untouched with standalone debloat_tw.list
    import selinux_merge as sm
    effective = sm.resolve_debloat_packages(deb_tw, None, keep_tw)
    assert "com.miui.yellowpage" in effective
    assert "com.miui.daemon" in effective
    for kept in keep_pkgs:
        assert kept not in effective, f"Protected TW package leaked into effective debloat: {kept}"

    # Verify build_rom.sh --region tw & --region tw_global alias dry-run + BUILD_INFO label
    dummy_in = tmp_path / "tw_rom_in"
    dummy_in.mkdir()
    dry_tw = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--region", "tw", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "Region          : tw" in dry_tw.stdout
    dry_alias = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--region", "tw_global", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "Region          : tw" in dry_alias.stdout
    build_txt = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    assert "tw (debloat_tw.list + keep_tw.list)" in build_txt

    # Verify interactive OneClick_Build_Nezha.ps1 menu includes Taiwan (TWXM) option
    ps1_txt = (REPO_ROOT / "scripts" / "OneClick_Build_Nezha.ps1").read_text(encoding="utf-8-sig")
    assert "台灣版（TWXM）" in ps1_txt
    assert "debloat_tw.list" in ps1_txt
    assert '$RegionArg = "tw"' in ps1_txt


def test_scene_hook_transient_overlays_and_camera_yield_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", "package android.os; import java.util.*; public final class SystemProperties { public static final Map<String,String> MAP = new HashMap<>(); public static String get(String k, String d){ return MAP.getOrDefault(k, d); } }"),
        ("android/os/Looper.java", "package android.os; public class Looper {}"),
        ("android/os/Handler.java", "package android.os; public class Handler { public Handler(Looper l){} public boolean post(Runnable r){ return false; } }"),
        ("android/os/HandlerThread.java", "package android.os; public class HandlerThread extends Thread { public HandlerThread(String n){ super(n); } public Looper getLooper(){ return new Looper(); } }"),
        ("android/content/ContentResolver.java", "package android.content; public class ContentResolver {}"),
        ("android/content/Intent.java", "package android.content; public class Intent { public static final int FLAG_RECEIVER_FOREGROUND=1; public static final int FLAG_INCLUDE_STOPPED_PACKAGES=2; public Intent(String a){} public Intent setClassName(String p, String c){return this;} public Intent putExtra(String k, String v){return this;} public Intent addFlags(int f){return this;} }"),
        ("android/content/Context.java", "package android.content; public class Context { public ContentResolver getContentResolver(){ return null; } public void sendBroadcast(Intent i, String p){} }"),
        ("android/app/Application.java", "package android.app; public class Application extends android.content.Context {}"),
        ("android/app/ActivityThread.java", "package android.app; public final class ActivityThread { public static Application currentApplication(){ return null; } public static ActivityThread currentActivityThread(){ return null; } public android.content.Context getSystemContext(){ return null; } }"),
        ("android/provider/Settings.java", "package android.provider; import android.content.ContentResolver; public final class Settings { public static final class Secure { public static String getString(ContentResolver c, String k){ return null; } } }"),
        ("org/json/JSONObject.java", "package org.json; import java.util.*; public class JSONObject { public JSONObject(String s){} public Iterator<String> keys(){ return Collections.<String>emptyList().iterator(); } public JSONObject optJSONObject(String k){ return null; } public boolean optBoolean(String k, boolean d){ return d; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestOverlayGuard.java"
    harness.write_text(
        """
import com.nezha.util.NezhaSceneHook;
import java.util.*;

public class TestOverlayGuard {
    public static void main(String[] args) {
        NezhaSceneHook.resetStateForTest();
        List<String> events = new ArrayList<>();
        NezhaSceneHook.Dispatcher disp = (np, pp) -> events.add(pp + "->" + np);
        NezhaSceneHook.SceneSnapshot snap = new NezhaSceneHook.SceneSnapshot(
                "1", new HashSet<>(Arrays.asList("com.game.genshin"))
        );

        // Enter tracked game
        if (!NezhaSceneHook.evaluateTransition("com.game.genshin", snap, 1000L, disp))
            throw new AssertionError("enter game must dispatch");
        // Transient overlays must NOT dispatch or overwrite sLastPkg
        for (String ov : new String[]{"com.android.systemui", "com.miui.securitycenter", "com.google.android.inputmethod.latin", "com.custom.inputmethod.foo"}) {
            if (NezhaSceneHook.evaluateTransition(ov, snap, 2000L, disp))
                throw new AssertionError("overlay must not dispatch: " + ov);
        }
        // Returning to launcher MUST still dispatch exit from game
        if (!NezhaSceneHook.evaluateTransition("com.miui.home", snap, 3000L, disp))
            throw new AssertionError("exit to home must still dispatch");
        if (events.size() != 2 || !"com.game.genshin->com.miui.home".equals(events.get(1)))
            throw new AssertionError("unexpected events: " + events);

        // Camera yield checks for focus ring mapping
        if (!NezhaSceneHook.isCameraPackage("com.android.camera")) throw new AssertionError("android camera");
        if (!NezhaSceneHook.isCameraPackage("com.miui.camera")) throw new AssertionError("miui camera");
        if (!NezhaSceneHook.isCameraPackage("com.xiaomi.camera.pro")) throw new AssertionError("xiaomi camera prefix");
        if (NezhaSceneHook.isCameraPackage("com.miui.home")) throw new AssertionError("home is not camera");

        List<String> camEv = new ArrayList<>();
        NezhaSceneHook.Dispatcher camDisp = (np, pp) -> camEv.add(pp + "->" + np);
        if (NezhaSceneHook.evaluateCameraYield("com.android.camera", "com.miui.home", "off", camDisp))
            throw new AssertionError("ring_mode=off must never yield");
        if (!NezhaSceneHook.evaluateCameraYield("com.android.camera", "com.miui.home", "volume", camDisp))
            throw new AssertionError("entering camera must yield");
        if (!NezhaSceneHook.evaluateCameraYield("com.miui.home", "com.android.camera", "volume", camDisp))
            throw new AssertionError("leaving camera must resume");
        if (NezhaSceneHook.evaluateCameraYield("com.android.chrome", "com.miui.home", "scroll", camDisp))
            throw new AssertionError("non-camera switch must not yield");
        if (camEv.size() != 2) throw new AssertionError("expected 2 camera yield events, got " + camEv);

        System.out.println("OVERLAY_AND_CAMERA_YIELD_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaSceneHook.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestOverlayGuard"], text=True)
    assert "OVERLAY_AND_CAMERA_YIELD_OK" in out


def test_biometric_face_weak_and_countdown_hooks_jvm(tmp_path: Path):
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/SystemProperties.java", "package android.os; import java.util.*; public final class SystemProperties { public static final Map<String,String> MAP = new HashMap<>(); public static String get(String k, String d){ return MAP.getOrDefault(k, d); } }"),
        ("android/app/ActivityThread.java", "package android.app; public final class ActivityThread { public static String PKG = \"\"; public static String currentPackageName(){ return PKG; } }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestBioAndCd.java"
    harness.write_text(
        """
import android.app.ActivityThread;
import android.os.SystemProperties;
import com.nezha.hooks.NezhaBiometricHook;
import com.nezha.hooks.NezhaUiHook;

public class TestBioAndCd {
    static void eq(long a, long b, String msg) {
        if (a != b) throw new AssertionError(msg + ": got " + a + " expected " + b);
    }
    public static void main(String[] args) {
        // Default off -> face stays 4095
        SystemProperties.MAP.clear();
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 4095), 4095, "default off");
        // Enabled -> face promotes to 255 (default face_strong=0), fingerprint untouched at 15
        SystemProperties.MAP.put(NezhaBiometricHook.PROP_FACE_WEAK_ENABLE, "1");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 4095), 255, "face promoted to Class 2");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(2, 15), 15, "fingerprint unchanged");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 255), 255, "already weak unchanged");
        // face_strong=1 -> face promotes to 15 (BIOMETRIC_STRONG / Class 3)
        SystemProperties.MAP.put(NezhaBiometricHook.PROP_FACE_STRONG, "1");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 4095), 15, "face promoted to Class 3 when face_strong=1");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(2, 15), 15, "fingerprint unchanged when face_strong=1");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 255), 255, "already weak unchanged when face_strong=1");
        // Safe mode fuse -> back to 4095 even with face_strong=1
        SystemProperties.MAP.put(NezhaBiometricHook.PROP_SAFE_MODE, "1");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 4095), 4095, "safe mode bypass bio");
        // Revert face_strong=0 -> back to 255
        SystemProperties.MAP.put(NezhaBiometricHook.PROP_SAFE_MODE, "0");
        SystemProperties.MAP.put(NezhaBiometricHook.PROP_FACE_STRONG, "0");
        eq(NezhaBiometricHook.maybePromoteFaceStrength(8, 4095), 255, "face reverted to Class 2");

        // CountDownTimer shortening
        SystemProperties.MAP.clear();
        ActivityThread.PKG = "com.miui.securitycenter";
        eq(NezhaUiHook.maybeShortenWarningCountdown(10000L), 100L, "sec center 10s -> 100ms");
        eq(NezhaUiHook.maybeShortenWarningCountdown(4000L), 100L, "sec center 4s -> 100ms");
        eq(NezhaUiHook.maybeShortenWarningCountdown(15000L), 100L, "sec center 15s -> 100ms");
        eq(NezhaUiHook.maybeShortenWarningCountdown(2000L), 2000L, "sec center 2s untouched");
        ActivityThread.PKG = "com.example.other";
        eq(NezhaUiHook.maybeShortenWarningCountdown(10000L), 10000L, "other app untouched");
        ActivityThread.PKG = "com.miui.securitycenter";
        SystemProperties.MAP.put(NezhaUiHook.PROP_SAFE_MODE, "1");
        eq(NezhaUiHook.maybeShortenWarningCountdown(10000L), 10000L, "safe mode bypass countdown");
        SystemProperties.MAP.clear();
        SystemProperties.MAP.put(NezhaUiHook.PROP_SKIP_COUNTDOWN, "0");
        eq(NezhaUiHook.maybeShortenWarningCountdown(10000L), 10000L, "disabled bypass countdown");

        System.out.println("BIO_AND_CD_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaBiometricHook.java"),
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaUiHook.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestBioAndCd"], text=True)
    assert "BIO_AND_CD_OK" in out

    # Also verify Smali patchers for CountDownTimer and BiometricService
    cdt_smali = ".class public Landroid/os/CountDownTimer;\n.method public constructor <init>(JJ)V\n    .locals 1\n    return-void\n.end method\n"
    p_cdt, app_cdt, _ = pf.patch_countdown_timer_smali(cdt_smali)
    assert app_cdt == ["<init>(JJ)V"] and "NezhaUiHook;->maybeShortenWarningCountdown(J)J" in p_cdt

    bio_smali = ".class public Lcom/android/server/biometrics/BiometricService;\n.method public registerAuthenticator(IIILandroid/hardware/biometrics/IBiometricAuthenticator;)V\n    .locals 1\n    return-void\n.end method\n"
    p_bio, app_bio, _ = pf.patch_biometric_face_strength_smali(bio_smali)
    assert len(app_bio) == 1 and "NezhaBiometricHook;->maybePromoteFaceStrength(II)I" in p_bio


def test_private_dns_tile_replaces_dc_tile_and_service_count_8():
    import re
    assert not (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DcDimmingTileService.java").exists()
    assert not (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "BypassChargeTileService.java").exists()
    assert (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "PrivateDnsTileService.java").is_file()
    assert (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "TileBypassChargeService.java").is_file()

    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert "DcDimmingTileService" not in manifest_txt
    assert "BypassChargeTileService" not in manifest_txt
    assert "PrivateDnsTileService" in manifest_txt
    assert "TileBypassChargeService" in manifest_txt
    assert len(re.findall(r"<service\b", manifest_txt)) == 20
    assert len(re.findall(r"<activity\b", manifest_txt)) == 12

    # Verify 6 transparent-background pure-white 24dp vector tile icons exist and are bound
    expected_icons = {
        "TileScreenshotService": "ic_tile_screenshot",
        "ScreenshotBypassTileService": "ic_tile_screenshot_bypass",
        "RefreshModeTileService": "ic_tile_refresh",
        "TileBypassChargeService": "ic_tile_bypass_charge",
        "PrivateDnsTileService": "ic_tile_private_dns",
        "TilePerfOverlayService": "ic_tile_perf_overlay",
    }
    drawable_dir = REPO_ROOT / "app" / "res" / "drawable"
    for svc_name, icon_name in expected_icons.items():
        xml_path = drawable_dir / f"{icon_name}.xml"
        assert xml_path.is_file(), f"Missing vector drawable: {xml_path}"
        xml_txt = xml_path.read_text(encoding="utf-8")
        assert "<vector" in xml_txt
        assert 'android:width="24dp"' in xml_txt and 'android:height="24dp"' in xml_txt
        assert "#FFFFFFFF" in xml_txt
        assert "M0,0h24v24H0z" not in xml_txt and "M0,0H24V24H0z" not in xml_txt, f"Opaque full-bleed background forbidden in {icon_name}"
        m = re.search(rf'<service[^>]*android:name="\.{svc_name}".*?</service>', manifest_txt, re.DOTALL)
        assert m is not None and f'android:icon="@drawable/{icon_name}"' in m.group(0), f"{svc_name} must bind @drawable/{icon_name}"

    # Verify deprecated QS tile pruning runs in nezha_hw_boot.sh (after sys.boot_completed=1), NOT in post-fs-data nezha_upgrade_cleaner.sh
    cleaner_txt = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_upgrade_cleaner.sh").read_text(encoding="utf-8")
    assert "sysui_qs_tiles" not in cleaner_txt
    assert "settings get" not in cleaner_txt and "settings put" not in cleaner_txt

    hw_boot_txt = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh").read_text(encoding="utf-8")
    assert "sysui_qs_tiles" in hw_boot_txt
    assert "custom(com.nezha.control/.DcDimmingTileService)" in hw_boot_txt
    assert "custom(com.nezha.control/.BypassChargeTileService)" in hw_boot_txt

    # Verify install_ksu_modules.sh deploys all 5 boot scripts into proper directories with chmod 0755
    inst_txt = (REPO_ROOT / "scripts" / "install_ksu_modules.sh").read_text(encoding="utf-8")
    assert 'deploy_one_boot_script "/data/adb/post-fs-data.d" "nezha_zram_early.sh"' in inst_txt
    assert 'deploy_one_boot_script "/data/adb/post-fs-data.d" "nezha_upgrade_cleaner.sh"' in inst_txt
    assert 'deploy_one_boot_script "/data/adb/service.d" "nezha_hw_boot.sh"' in inst_txt
    assert 'deploy_one_boot_script "/data/adb/service.d" "nezha_firewall_boot.sh"' in inst_txt
    assert 'deploy_one_boot_script "/data/adb/service.d" "nezha_tw_tweaks_boot.sh"' in inst_txt
    assert "chmod 0755" in inst_txt

    # Verify setup_nezha_control.sh fails explicitly when cross-compiler is missing
    setup_txt = (REPO_ROOT / "scripts" / "setup_nezha_control.sh").read_text(encoding="utf-8")
    assert "sudo apt update && sudo apt install -y gcc-aarch64-linux-gnu" in setup_txt
    assert "skipping ${tool_name} build" not in setup_txt
    assert "exit 1" in setup_txt.split("aarch64-linux-gnu-gcc not found", 1)[1]


def test_tw_profile_locale_vulkan_appops_firewall_helpers_jvm(tmp_path: Path):
    import re

    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir(parents=True)

    for rel, code in (
        ("android/os/Looper.java", "package android.os; public class Looper { public static Looper getMainLooper(){ return null; } public static Looper myLooper(){ return null; } }"),
        ("android/util/Log.java", "package android.util; public final class Log { public static int w(String t, String m){ return 0; } }"),
        ("android/net/Uri.java", "package android.net; public class Uri { public static Uri parse(String s){ return new Uri(); } }"),
        ("android/content/Intent.java", "package android.content; import android.net.Uri; public class Intent { public static final int FLAG_ACTIVITY_NEW_TASK=1; public Intent(String a){} public Intent setData(Uri u){ return this; } public Intent addFlags(int f){ return this; } }"),
        ("android/content/Context.java", "package android.content; public class Context { public void startActivity(Intent i){} }"),
        ("com/nezha/control/PrivilegedHelper.java", "package com.nezha.control; import android.content.Context; public final class PrivilegedHelper { public static String getSetting(Context c, String ns, String k, String d){ return d; } public static boolean putSetting(Context c, String ns, String k, String v){ return true; } }"),
        ("com/nezha/control/HiddenAppsHelper.java", "package com.nezha.control; import android.content.Context; import java.util.*; public final class HiddenAppsHelper { public static final List<String> DEFAULT_ROOT_TOOL_PKGS = Arrays.asList(\"me.weishu.kernelsu\"); public static final class HideConfig { public Map<String, Set<String>> callerRules = new HashMap<>(); } public static HideConfig readConfig(Context c){ return new HideConfig(); } public static void saveConfig(Context c, HideConfig hc){} }"),
        ("com/nezha/control/IntegrityHelper.java", "package com.nezha.control; import java.util.*; public final class IntegrityHelper { public static Set<String> readTargetPackages(){ return new HashSet<>(); } public static void writeTargetPackages(Set<String> s){} }"),
    ):
        p = src_dir / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(code, encoding="utf-8")

    harness = src_dir / "TestAllHelpers.java"
    harness.write_text(
        """
import com.nezha.control.*;
import java.util.*;

public class TestAllHelpers {
    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); }
    public static void main(String[] args) {
        // AppOpsHelper whitelist & parser
        ok(AppOpsHelper.isAllowedOp("READ_CLIPBOARD"), "READ_CLIPBOARD allowed");
        ok(!AppOpsHelper.isAllowedOp("SYSTEM_EXEMPT"), "unknown op rejected");
        ok(AppOpsHelper.isAllowedMode("ignore"), "ignore allowed");
        ok(!AppOpsHelper.isAllowedMode("rm -rf"), "bad mode rejected");
        ok("ignore".equals(AppOpsHelper.parseAppOpsOutput("READ_CLIPBOARD: ignore", "READ_CLIPBOARD")), "parse appops ignore");
        ok("default".equals(AppOpsHelper.parseAppOpsOutput("No operations.", "WAKE_LOCK")), "no ops -> default");
        ok(AppOpsHelper.parseAppOpsOutput("Error: Unknown operation", "WAKE_LOCK") == null, "err -> null");

        // AppFirewallHelper guardrails & NEZHA_FW chain
        ok(AppFirewallHelper.isProtectedPackage("com.android.phone"), "phone protected");
        ok(AppFirewallHelper.isProtectedPackage("com.nezha.control"), "self protected");
        ok(!AppFirewallHelper.isBlockableUid(1000), "uid 1000 blocked");
        ok(!AppFirewallHelper.isBlockableUid(9999), "uid 9999 blocked");
        ok(AppFirewallHelper.isBlockableUid(10123), "uid 10123 allowed");
        List<String> cmds = AppFirewallHelper.buildChainApplyCommands(Arrays.asList(1000, 10123));
        String joined = String.join("\\n", cmds);
        ok(joined.contains("NEZHA_FW"), "uses NEZHA_FW");
        ok(joined.contains("--uid-owner 10123 -j REJECT"), "blocks uid 10123");
        ok(!joined.contains("--uid-owner 1000"), "never blocks uid 1000");

        // TwProfileHelper dual package names (LINE Pay & PXPay Plus)
        ok(TwProfileHelper.isTaiwanFinancePackage("com.linepaycorp.talaria"), "LINE Pay legacy");
        ok(TwProfileHelper.isTaiwanFinancePackage("com.linecorp.linepaytw.android"), "LINE Pay TW");
        ok(TwProfileHelper.isTaiwanFinancePackage("com.pxpayplus.app"), "PXPay+ 1");
        ok(TwProfileHelper.isTaiwanFinancePackage("com.pxmart.pxpayplus"), "PXPay+ 2");
        ok(TwProfileHelper.TW_KEEPALIVE_PKGS.contains("jp.naver.line.android"), "LINE keepalive");

        System.out.println("ALL_V270_HELPERS_OK");
    }
}
""",
        encoding="utf-8",
    )
    stub_files = [str(p) for p in sorted(src_dir.rglob("*.java"))]
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        *stub_files,
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SuExecutor.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppLocaleHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppVulkanHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppOpsHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "AppFirewallHelper.java"),
        str(REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "TwProfileHelper.java"),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestAllHelpers"], text=True)
    assert "ALL_V270_HELPERS_OK" in out

    # Static safety checks across all new helpers + ConfigBackupHelper keys
    def strip_comments(src: str) -> str:
        src = re.sub(r"/\*.*?\*/", "", src, flags=re.DOTALL)
        return re.sub(r"//.*", "", src)

    for rel in (
        "TwProfileHelper.java",
        "AppLocaleHelper.java",
        "AppVulkanHelper.java",
        "AppOpsHelper.java",
        "AppFirewallHelper.java",
        "PrivateDnsTileService.java",
    ):
        code = strip_comments((REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / rel).read_text(encoding="utf-8"))
        assert "SuExecutor." in code, f"{rel} missing SuExecutor"
        assert "while (true)" not in code and "while(true)" not in code
        assert "deviceidle whitelist" not in code and "dumpsys deviceidle" not in code
        assert 'File("/sys' not in code and 'File("/vendor' not in code

    cb_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ConfigBackupHelper.java").read_text(encoding="utf-8")
    for k in (
        '"app_locales"', '"app_angle_modes"', '"app_firewall_blocked"', '"app_ops_overrides"',
        '"touch_rate_mode"', '"touch_wet"', '"touch_edge"', '"ring_mode"',
        '"net_cc_mode"', '"net_cgnat_enable"', '"net_keepalive_time"', '"io_adios_enable"', '"zram_algo"',
    ):
        assert k in cb_txt, f"ConfigBackupHelper missing {k}"
    assert "nezha_keybox_xml" in cb_txt


def test_art_optimizer_uses_full_flag_for_launcher():
    txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "ArtOptimizerHelper.java").read_text(encoding="utf-8")
    assert "cmd role get-role-holders android.app.role.HOME" in txt
    assert " -f --full " in txt
    assert "pm art dump" in txt
    assert ".odex" in txt


def test_touchctl_and_ringd_c_sources_compile_and_guards(tmp_path: Path):
    import shutil
    touch_c = REPO_ROOT / "tools" / "nezha_touchctl.c"
    ring_c = REPO_ROOT / "tools" / "nezha_ringd.c"
    assert touch_c.is_file() and ring_c.is_file()

    t_txt = touch_c.read_text(encoding="utf-8")
    assert "strtol" in t_txt
    assert "ERANGE" in t_txt
    assert "Unknown rate mode" in t_txt
    assert "return 2;" in t_txt

    r_txt = ring_c.read_text(encoding="utf-8")
    assert "wm size" in r_txt
    assert "540" not in r_txt
    assert "logcat" not in r_txt
    assert "int32_t" in r_txt
    assert "EV_REL" in r_txt
    assert "maxic, focus_ring_bridge" in r_txt

    setup_txt = (REPO_ROOT / "scripts" / "setup_nezha_control.sh").read_text(encoding="utf-8")
    assert "nezha_touchctl" in setup_txt and "nezha_ringd" in setup_txt and "0755" in setup_txt
    sm_txt = (REPO_ROOT / "scripts" / "selinux_merge.py").read_text(encoding="utf-8")
    assert "/system_ext/bin/nezha_touchctl u:object_r:system_file:s0" in sm_txt
    assert "/system_ext/bin/nezha_ringd u:object_r:system_file:s0" in sm_txt

    cc = shutil.which("aarch64-linux-gnu-gcc")
    if cc:
        for name, src in (("nezha_touchctl", touch_c), ("nezha_ringd", ring_c)):
            out_bin = tmp_path / name
            subprocess.check_call([cc, "-static", "-Os", "-Wall", "-Wextra", "-Werror", "-s", "-o", str(out_bin), str(src)])
            assert out_bin.is_file() and out_bin.stat().st_size > 0
            finfo = subprocess.check_output(["file", str(out_bin)], text=True)
            assert "ARM aarch64" in finfo and "statically linked" in finfo


def test_disp_param_and_kernel_tuning_boot_scripts_safety():
    import re
    disp_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "DisplayDimmingHelper.java").read_text(encoding="utf-8")
    assert "disp-DSI-0/disp_param" in disp_txt
    assert "disp-DSI-1/disp_param" in disp_txt
    assert '"1 1"' in disp_txt and '"1 0"' in disp_txt
    assert '"28 1"' in disp_txt and '"28 0"' in disp_txt
    assert '"8 1"' in disp_txt and '"8 0"' in disp_txt
    assert "SuExecutor." in disp_txt
    assert "烙印" in disp_txt

    gb_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "GameBoostHelper.java").read_text(encoding="utf-8")
    assert "if (!forceOverride && isNezhaTunerModuleActive())" not in gb_txt
    assert "if (!isNezhaTunerModuleActive())" not in gb_txt

    zram_sh = REPO_ROOT / "scripts" / "ksu_boot" / "nezha_zram_early.sh"
    hw_sh = REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh"
    subprocess.run(["sh", "-n", str(zram_sh)], check=True)
    subprocess.run(["sh", "-n", str(hw_sh)], check=True)

    z_code = "\n".join(ln for ln in zram_sh.read_text(encoding="utf-8").splitlines() if not ln.lstrip().startswith("#"))
    assert "swapoff" not in z_code
    assert "while " not in z_code and "for " not in z_code
    assert "/data/adb/nezha_zram_status" in z_code

    h_code = "\n".join(ln for ln in hw_sh.read_text(encoding="utf-8").splitlines() if not ln.lstrip().startswith("#"))
    assert "ip route get 1.1.1.1" in h_code
    assert 'tc qdisc replace dev "${DEFAULT_IFACE}"' in h_code
    assert "nezha all 1" in h_code and "nezha all 0" in h_code
    assert "/data/adb/nezha_tuner/line_doze_added" in h_code
    assert "dumpsys deviceidle whitelist -jp.naver.line.android" in h_code
    assert "clock.stdtime.gov.tw" in h_code
    for forbidden in ("shipmode_count_reset", "ovpgate", "fsw", "cc_toggle", "pps_ptf"):
        assert forbidden not in h_code and forbidden not in z_code and forbidden not in disp_txt
    # Ensure no traversal over rmnet_data* in tc qdisc lines
    assert not re.search(r"for\s+\S+\s+in\s+.*rmnet_data", h_code)


def test_tw_deep_debloat_freezer_and_bootanimation(tmp_path: Path):
    import io
    import zipfile
    import verify_rom_package as vrp

    def _parse(p: Path):
        return [
            ln.split("#", 1)[0].strip()
            for ln in p.read_text(encoding="utf-8").splitlines()
            if ln.split("#", 1)[0].strip()
        ]

    # 1. Verify 13 remaining TW deep debloat packages, zero duplicates, and telecom/continuity/ugd protection
    deb_tw = _parse(REPO_ROOT / "config" / "debloat_tw.list")
    keep_tw = set(_parse(REPO_ROOT / "config" / "keep_tw.list"))
    assert len(deb_tw) == len(set(deb_tw)), "Duplicate package in config/debloat_tw.list"

    new_13 = (
        "com.miui.powerinsight",
        "com.xiaomi.mi_connect_service",
        "com.xiaomi.mirror",
        "com.miui.tsmclient",
        "com.xiaomi.aiasst.vision",
        "com.xiaomi.aon",
        "com.google.android.federatedcompute",
        "com.google.android.ondevicepersonalization.services",
        "com.google.android.gms.supervision",
        "com.miui.thirdappassistant",
        "com.android.hotwordenrollment.okgoogle",
        "com.android.hotwordenrollment.xgoogle",
        "com.android.marvin.talkback",
    )
    assert len(new_13) == 13
    for pkg in new_13:
        assert pkg in deb_tw, f"config/debloat_tw.list missing {pkg}"

    restored_telecom = (
        "com.xiaomi.hypercomm",
        "com.miui.vsimcore",
        "com.xiaomi.mircs",
        "com.xiaomi.entitlement.o2",
        "com.xiaomi.continuity.sdkapp",
        "com.xiaomi.ugd",
    )
    for pkg in restored_telecom:
        assert pkg not in deb_tw, f"Protected package must NOT be in debloat_tw.list: {pkg}"
        assert pkg in keep_tw, f"Protected package MUST be in keep_tw.list: {pkg}"
    for deb_list_path in sorted((REPO_ROOT / "config").glob("debloat_*.list")):
        entries = set(_parse(deb_list_path))
        for must_keep in ("com.xiaomi.continuity.sdkapp", "com.xiaomi.ugd"):
            assert must_keep not in entries, f"{must_keep} must not appear in {deb_list_path.name}"

    # Verify Gate 2 hard-protects com.xiaomi.continuity.sdkapp
    import selinux_merge as sm
    assert "com.xiaomi.continuity.sdkapp" in sm.CORE_PROTECTED_PACKAGES
    bad_list = tmp_path / "bad_debloat.list"
    bad_list.write_text("com.xiaomi.continuity.sdkapp\n", encoding="utf-8")
    gate2_res = subprocess.run(
        [sys.executable, str(REPO_ROOT / "scripts" / "selinux_merge.py"), "check-debloat-safe", "--file", str(bad_list)],
        capture_output=True, text=True,
    )
    assert gate2_res.returncode != 0, "Gate 2 check-debloat-safe must reject com.xiaomi.continuity.sdkapp"

    core_protected = {
        "com.miui.powerkeeper",
        "com.xiaomi.touchservice",
        "com.xiaomi.joyose",
        "com.xiaomi.cameramind",
        "com.xiaomi.cameratools",
        "com.xiaomi.trustservice",
        "com.xiaomi.devauth",
        "com.xiaomi.incallui",
        "com.xiaomi.phone",
        "com.xiaomi.misettings",
        "com.miui.securitycore",
    }
    assert not (set(deb_tw) & keep_tw), f"debloat_tw overlaps keep_tw: {set(deb_tw) & keep_tw}"
    assert not (set(deb_tw) & core_protected), f"debloat_tw overlaps core protected: {set(deb_tw) & core_protected}"

    # 2. Verify build_tweaks.prop low-noise props & Iron Rule 5 compliance
    prop_txt = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    for kv in (
        "profiler.force_disable_err_rpt=1",
        "profiler.force_disable_ulog=1",
        "persist.sys.miui.powerkeeper.log=0",
        "ro.kernel.android.checkjni=0",
    ):
        assert kv in prop_txt, f"config/build_tweaks.prop missing {kv}"
    assert vrp.verify_build_prop_content(prop_txt, "config/build_tweaks.prop", strict_tweaks_file=True) == []

    # 3. Verify nezha_hw_boot.sh cgroup v2 freezer & compaction commands
    hw_txt = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh").read_text(encoding="utf-8")
    for cmd in (
        "settings put global cached_apps_freezer enabled",
        "device_config put activity_manager use_compaction true",
        "device_config put activity_manager freeze_debounce_timeout 5000",
        "device_config put activity_manager max_cached_processes 32",
    ):
        assert cmd in hw_txt, f"nezha_hw_boot.sh missing {cmd}"

    # 4. Verify tools/gen_bootanimation.py output (ZIP_STORED, desc.txt, 1200x2608 24-bit RGB PNG frames)
    import shutil
    gen_script = REPO_ROOT / "tools" / "gen_bootanimation.py"
    assert gen_script.is_file()
    py_bin = shutil.which("python3") or sys.executable
    out_zip = tmp_path / "bootanimation.zip"
    subprocess.check_call([py_bin, str(gen_script), "--output", str(out_zip)])
    assert out_zip.is_file() and out_zip.stat().st_size > 100_000
    subprocess.check_call([
        py_bin, "-c",
        (
            "import io, sys, zipfile; from PIL import Image; "
            "zf = zipfile.ZipFile(sys.argv[1], 'r'); "
            "infos = zf.infolist(); "
            "assert all(i.compress_type == zipfile.ZIP_STORED for i in infos); "
            "assert zf.read('desc.txt').decode('ascii') == '1200 2608 60\\np 1 0 part0\\np 0 0 part1\\n'; "
            "p0 = sorted(i.filename for i in infos if i.filename.startswith('part0/') and i.filename.endswith('.png')); "
            "p1 = sorted(i.filename for i in infos if i.filename.startswith('part1/') and i.filename.endswith('.png')); "
            "assert len(p0) == 48 and len(p1) == 90; "
            "im0 = Image.open(io.BytesIO(zf.read(p0[0]))); im1 = Image.open(io.BytesIO(zf.read(p1[0]))); "
            "assert im0.size == (1200, 2608) and im0.mode == 'RGB', f'bad p0: {im0.size} {im0.mode}'; "
            "assert im1.size == (1200, 2608) and im1.mode == 'RGB', f'bad p1: {im1.size} {im1.mode}'; "
            "assert zf.read(p0[0])[25] == 2 and zf.read(p1[0])[25] == 2"
        ),
        str(out_zip),
    ])

    # 5. Verify build_rom.sh multi-partition scan, --no-custom-bootanim dry-run, upgrade cleaner & verify_rom_package.py
    build_txt = (REPO_ROOT / "build_rom.sh").read_text(encoding="utf-8")
    assert "bootanimation*.zip" in build_txt
    assert "precust_theme" in build_txt
    assert "-not -path '*/bin/*'" in build_txt
    cleaner_txt = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_upgrade_cleaner.sh").read_text(encoding="utf-8")
    assert "/data/system/theme/boots" in cleaner_txt
    assert "/data/system/theme/bootanimation*" in cleaner_txt
    assert "/data/local/bootanimation.zip" in cleaner_txt

    dummy_in = tmp_path / "rom_in"
    dummy_in.mkdir()
    dry_def = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "Custom Nezha Dark Eclipse (1200x2608@60fps)" in dry_def.stdout
    dry_no = subprocess.run(
        ["bash", str(REPO_ROOT / "build_rom.sh"), "--input", str(dummy_in), "--no-custom-bootanim", "--dry-run"],
        capture_output=True, text=True, check=True,
    )
    assert "Stock (--no-custom-bootanim)" in dry_no.stdout
    vrp_txt = (REPO_ROOT / "scripts" / "verify_rom_package.py").read_text(encoding="utf-8")
    assert "media/bootanimation.zip" in vrp_txt and "ZIP_STORED" in vrp_txt and "1200 2608 60" in vrp_txt
    assert "color_type" in vrp_txt and "mi_ext_a" in vrp_txt


def test_v280_boot_script_autosync_obsidian_ui_and_icons(tmp_path: Path):
    # 1. Verify setup_nezha_control.sh bundles all 5 KSU boot scripts into system_ext/etc/nezha/ksu_boot/
    ext = tmp_path / "extracted"
    (ext / "system_ext").mkdir(parents=True)
    subprocess.check_call([
        "bash",
        str(REPO_ROOT / "scripts" / "setup_nezha_control.sh"),
        "--extracted-dir",
        str(ext),
    ])
    bundled_dir = ext / "system_ext" / "etc" / "nezha" / "ksu_boot"
    for script_name in (
        "nezha_zram_early.sh",
        "nezha_upgrade_cleaner.sh",
        "nezha_hw_boot.sh",
        "nezha_firewall_boot.sh",
        "nezha_tw_tweaks_boot.sh",
    ):
        f = bundled_dir / script_name
        assert f.is_file() and f.stat().st_size > 50, f"Missing bundled ROM boot script: {f}"

    # 2. Verify BootScriptSyncHelper, restored core/rescue controls, and single-su batch sync in MainActivity
    app_ctrl = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"
    sync_txt = (app_ctrl / "BootScriptSyncHelper.java").read_text(encoding="utf-8")
    assert "/system_ext/etc/nezha/ksu_boot" in sync_txt
    assert "cmp -s" in sync_txt
    assert "chmod 0755" in sync_txt

    main_txt = (app_ctrl / "MainActivity.java").read_text(encoding="utf-8")
    for token in (
        "NezhaProps.PROP_ALLOW_DOWNGRADE",
        "NezhaProps.PROP_ALLOW_SIG_MISMATCH",
        "NezhaProps.PROP_DISABLE_SIG_VERIFY",
        "InstallerHelper.applySkipInstallScan",
        "KsuModulesActivity.class",
        "RescueHelper.restartSystemUi",
        "RescueHelper.exportDebugLog",
        "BootScriptSyncHelper.buildSyncShellSnippet",
        "UiTheme.SegmentedGroup",
    ):
        assert token in main_txt, f"MainActivity v2.8 missing token: {token}"

    # 3. Verify UiKit delegates cleanly to UiTheme and AppRulesActivity has unified TopBar back navigation
    uikit_txt = (app_ctrl / "UiKit.java").read_text(encoding="utf-8")
    assert "UiTheme.COLOR_BG_PAGE" in uikit_txt and "UiTheme.makeSwitchRow" in uikit_txt
    rules_txt = (app_ctrl / "AppRulesActivity.java").read_text(encoding="utf-8")
    assert "UiTheme.makeTopBar(" in rules_txt and "this::finish" in rules_txt

    # 4. Verify monochrome transparent notification small icon (ic_stat_nezha) + Adaptive Launcher Icon
    stat_xml = (REPO_ROOT / "app" / "res" / "drawable" / "ic_stat_nezha.xml").read_text(encoding="utf-8")
    assert "#FFFFFFFF" in stat_xml and "M0,0h" not in stat_xml
    for notif_caller in ("BatteryWatchdogService.java", "RefreshRateOverlayService.java", "BatteryWatchdogReceiver.java"):
        ntxt = (app_ctrl / notif_caller).read_text(encoding="utf-8")
        assert "R.drawable.ic_stat_nezha" in ntxt, f"{notif_caller} must use monochrome ic_stat_nezha"
        assert "setSmallIcon(R.drawable.ic_nezha_launcher)" not in ntxt

    adaptive_xml = REPO_ROOT / "app" / "res" / "drawable-anydpi-v26" / "ic_nezha_launcher.xml"
    assert adaptive_xml.is_file() and "<adaptive-icon" in adaptive_xml.read_text(encoding="utf-8")


def test_miui_refresh_rate_unthrottle_and_smartpower_relax_kill(tmp_path: Path):
    # 1. HOOK_RULES SSOT registration and --skip-perf-patches CLI/filter wiring
    rule_ids = {r.rule_id: r for r in pf.HOOK_RULES}
    assert "miui.refresh_rate_unthrottle" in rule_ids
    assert "miui.smartpower_relax_kill" in rule_ids
    assert rule_ids["miui.refresh_rate_unthrottle"].candidate_jars == ("miui-services",)
    assert rule_ids["miui.refresh_rate_unthrottle"].skip_flag == "skip_perf_patches"
    assert rule_ids["miui.smartpower_relax_kill"].candidate_jars == ("miui-services",)
    assert rule_ids["miui.smartpower_relax_kill"].skip_flag == "skip_perf_patches"

    active_ids = {r.rule_id for r in pf.get_rules_for_target("miui-services", skip_perf_patches=False)}
    skipped_ids = {r.rule_id for r in pf.get_rules_for_target("miui-services", skip_perf_patches=True)}
    assert {"miui.refresh_rate_unthrottle", "miui.smartpower_relax_kill"} <= active_ids
    assert "miui.refresh_rate_unthrottle" not in skipped_ids
    assert "miui.smartpower_relax_kill" not in skipped_ids

    assert pf._dex_may_contain_targets(
        b"Lcom/miui/server/mirim/policy/RefreshRatePolicy;", "miui-services", skip_perf_patches=False
    )
    assert not pf._dex_may_contain_targets(
        b"Lcom/miui/server/mirim/policy/RefreshRatePolicy;", "miui-services", skip_perf_patches=True
    )
    assert pf._dex_may_contain_targets(
        b"Lcom/android/server/am/MemoryStandardProcessControl;", "miui-services", skip_perf_patches=False
    )
    assert not pf._dex_may_contain_targets(
        b"Lcom/android/server/am/MemoryStandardProcessControl;", "miui-services", skip_perf_patches=True
    )
    parsed = pf.build_arg_parser().parse_args(["--miui-services-jar", "miui-services.jar", "--skip-perf-patches"])
    assert parsed.skip_perf_patches is True

    # 2. Rule #16 part 1: RefreshRatePolicy (applyThirdPartyFps & applyPowerKeeperFps)
    rr_smali = (
        ".class public Lcom/miui/server/mirim/policy/RefreshRatePolicy;\n"
        ".method public applyThirdPartyFps(Ljava/lang/String;I)V\n"
        "    .locals 0\n"
        "    return-void\n"
        ".end method\n"
        ".method public applyPowerKeeperFps(I)V\n"
        "    .locals 0\n"
        "    return-void\n"
        ".end method\n"
        ".method public handleDownRefreshRate(I)V\n"
        "    .locals 0\n"
        "    return-void\n"
        ".end method\n"
        ".method public updateThermalFps(I)V\n"
        "    .locals 0\n"
        "    return-void\n"
        ".end method\n"
    )
    p_rr, app_rr, skip_rr = pf.patch_miui_refresh_rate_policy_smali(rr_smali)
    assert app_rr == ["applyThirdPartyFps(Ljava/lang/String;I)V", "applyPowerKeeperFps(I)V"]
    assert skip_rr == []
    assert "# NEZHA_HOOK: NezhaHooks.unlockThirdPartyFps" in p_rr
    assert "# NEZHA_HOOK: NezhaHooks.unlockPowerKeeperFps" in p_rr
    assert "move/from16 v0, p2" in p_rr
    assert "if-gtz v0, :nezha_tp_fps_check" in p_rr
    assert "move/from16 v0, p1" in p_rr
    assert "if-lez v0, :nezha_pk_fps_orig" in p_rr
    assert "const/16 v1, 0x78" in p_rr
    assert "if-ge v0, v1, :nezha_pk_fps_orig" in p_rr
    assert p_rr.count("Lcom/nezha/hooks/NezhaHooks;->isUnlockFpsThrottleEnabled()Z") == 2
    # _ensure_min_locals upgraded .locals 0 -> 1 (applyThirdPartyFps) and 2 (applyPowerKeeperFps)
    tp_block = p_rr.split("applyThirdPartyFps")[1].split(".end method")[0]
    pk_block = p_rr.split("applyPowerKeeperFps")[1].split(".end method")[0]
    assert ".locals 1" in tp_block
    assert ".locals 2" in pk_block
    # LTPO 1Hz and Thermal methods remain strictly untouched
    assert "# NEZHA_HOOK:" not in p_rr.split("handleDownRefreshRate")[1].split(".end method")[0]
    assert "# NEZHA_HOOK:" not in p_rr.split("updateThermalFps")[1].split(".end method")[0]
    # Idempotency
    p_rr2, app_rr2, skip_rr2 = pf.patch_miui_refresh_rate_policy_smali(p_rr)
    assert app_rr2 == [] and skip_rr2 == app_rr and p_rr2 == p_rr

    # .registers header handling (applyPowerKeeperFps has 2 param regs p0,p1 + 2 locals = 4)
    rr_reg_smali = (
        ".class public Lcom/miui/server/mirim/policy/RefreshRatePolicy;\n"
        ".method public applyPowerKeeperFps(I)V\n"
        "    .registers 2\n"
        "    return-void\n"
        ".end method\n"
    )
    p_rr_reg, app_rr_reg, _ = pf.patch_miui_refresh_rate_policy_smali(rr_reg_smali)
    assert app_rr_reg == ["applyPowerKeeperFps(I)V"]
    assert ".registers 4" in p_rr_reg

    # 3. Rule #16 part 2: MiuiRefreshRatePolicy.getSceneRefreshRate
    wm_rr_smali = (
        ".class public Lcom/android/server/wm/MiuiRefreshRatePolicy;\n"
        ".method public getSceneRefreshRate(Lcom/android/server/wm/WindowState;)F\n"
        "    .locals 0\n"
        "    const/high16 v0, -0x40800000\n"
        "    return v0\n"
        ".end method\n"
    )
    p_wm_rr, app_wm_rr, skip_wm_rr = pf.patch_miui_wm_refresh_rate_policy_smali(wm_rr_smali)
    assert app_wm_rr == ["getSceneRefreshRate(Lcom/android/server/wm/WindowState;)F"]
    assert skip_wm_rr == []
    assert ".locals 1" in p_wm_rr
    assert "# NEZHA_HOOK: NezhaHooks.unlockSceneRefreshRate" in p_wm_rr
    assert "Lcom/nezha/hooks/NezhaHooks;->isUnlockFpsThrottleEnabled()Z" in p_wm_rr
    assert "const/high16 v0, -0x40800000    # -1.0f" in p_wm_rr
    p_wm_rr2, app_wm_rr2, skip_wm_rr2 = pf.patch_miui_wm_refresh_rate_policy_smali(p_wm_rr)
    assert app_wm_rr2 == [] and skip_wm_rr2 == app_wm_rr and p_wm_rr2 == p_wm_rr

    # 4. Rule #17 part 1: MemoryStandardProcessControl.isEnable
    mspc_smali = (
        ".class public Lcom/android/server/am/MemoryStandardProcessControl;\n"
        ".method public isEnable()Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x1\n"
        "    return v0\n"
        ".end method\n"
    )
    p_mspc, app_mspc, skip_mspc = pf.patch_memory_standard_process_control_smali(mspc_smali)
    assert app_mspc == ["isEnable()Z"] and skip_mspc == []
    assert ".locals 1" in p_mspc
    assert "# NEZHA_HOOK: NezhaHooks.relaxMemoryStandardProcessControl" in p_mspc
    assert "Lcom/nezha/hooks/NezhaHooks;->isRelaxBgKillEnabled()Z" in p_mspc
    assert "const/4 v0, 0x0" in p_mspc
    p_mspc2, app_mspc2, skip_mspc2 = pf.patch_memory_standard_process_control_smali(p_mspc)
    assert app_mspc2 == [] and skip_mspc2 == app_mspc and p_mspc2 == p_mspc

    # 5. Rule #17 part 2: ProcessKillerIdler.onStartJob
    pki_smali = (
        ".class public Lcom/android/server/am/ProcessKillerIdler;\n"
        ".method public onStartJob(Landroid/app/job/JobParameters;)Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x1\n"
        "    return v0\n"
        ".end method\n"
    )
    p_pki, app_pki, skip_pki = pf.patch_process_killer_idler_smali(pki_smali)
    assert app_pki == ["onStartJob(Landroid/app/job/JobParameters;)Z"] and skip_pki == []
    assert ".locals 1" in p_pki
    assert "# NEZHA_HOOK: NezhaHooks.relaxProcessKillerIdler" in p_pki
    assert "Lcom/nezha/hooks/NezhaHooks;->isRelaxBgKillEnabled()Z" in p_pki
    assert "const/4 v0, 0x0" in p_pki
    p_pki2, app_pki2, skip_pki2 = pf.patch_process_killer_idler_smali(p_pki)
    assert app_pki2 == [] and skip_pki2 == app_pki and p_pki2 == p_pki

    # 6. Directory-level _apply_smali_dir_patches honors skip_perf_patches
    for skipped_flag, expect_count in ((True, 0), (False, 4)):
        d = tmp_path / f"miui_{skipped_flag}"
        for rel, content in (
            ("com/miui/server/mirim/policy/RefreshRatePolicy.smali", rr_smali),
            ("com/android/server/wm/MiuiRefreshRatePolicy.smali", wm_rr_smali),
            ("com/android/server/am/MemoryStandardProcessControl.smali", mspc_smali),
            ("com/android/server/am/ProcessKillerIdler.smali", pki_smali),
        ):
            fp = d / rel
            fp.parent.mkdir(parents=True, exist_ok=True)
            fp.write_text(content, encoding="utf-8")
        res = pf._apply_smali_dir_patches(
            d, "miui-services", skip_install_bypass=True, skip_scene_hook=True, skip_perf_patches=skipped_flag
        )
        assert len(res) == expect_count
        if not skipped_flag:
            assert sum(len(r.patches_applied) for r in res) == 5

    # 7. config/build_tweaks.prop defaults
    props_txt = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    assert "persist.sys.nezha.unlock_fps_throttle=1" in props_txt
    assert "persist.sys.nezha.relax_bg_kill=1" in props_txt
    assert "persist.sys.nezha.face_strong=0" in props_txt
    # Also verify compiled nezha_hooks.dex header & markers
    dex_bytes = (REPO_ROOT / "scripts" / "hooks" / "nezha_hooks.dex").read_bytes()
    pf.verify_dex_header(dex_bytes, "nezha_hooks.dex")
    assert b"persist.sys.nezha.face_strong" in dex_bytes


def test_keybox_tag709_deterministic_rot_sec1_and_spoof_diagnostics(tmp_path: Path):
    # 1. Static safety & diagnostic checks
    gen_txt = (REPO_ROOT / "scripts" / "hooks" / "NezhaKeyboxChainGenerator.java").read_text(encoding="utf-8")
    assert "RNG.nextBytes" not in gen_txt, "verifiedBootKey/Hash must never be randomized per call"
    assert "FIXED_VERIFIED_BOOT_KEY" in gen_txt and "FIXED_VERIFIED_BOOT_HASH" in gen_txt
    assert "TreeMap<Integer, byte[]>" in gen_txt
    assert "DER_OID_SECP384R1" in gen_txt and "DER_OID_PRIME256V1" in gen_txt

    prov_txt = (REPO_ROOT / "scripts" / "hooks" / "NezhaKeyboxProvider.java").read_text(encoding="utf-8")
    assert 'TAG = "NezhaKeybox"' in prov_txt
    assert "algo_mismatch" in prov_txt
    assert "cr_null" in prov_txt
    assert "challenge_missing" in prov_txt
    assert "xml_parse_failed" in prov_txt
    assert "generate_failed" in prov_txt
    assert "Log.i(TAG," in prov_txt and "Log.w(TAG," in prov_txt
    # Must NOT fall back from RSA -> EC or EC -> RSA
    assert 'keys.get("EC")' not in prov_txt
    assert 'keys.get("RSA")' not in prov_txt
    assert "safeErr(" in prov_txt

    spoof_txt = (REPO_ROOT / "scripts" / "hooks" / "NezhaPropsUtils.java").read_text(encoding="utf-8")
    assert 'TAG = "NezhaSpoof"' in spoof_txt
    assert "Log.i(TAG," in spoof_txt and "Log.w(TAG," in spoof_txt
    assert "entry.isNull(fieldName)" in spoof_txt
    assert "PIXEL_2027_EXPERIENCE" in spoof_txt

    # 2. Real JVM test: Tag 709 preservation, teeEnforced ascending sort, deterministic RootOfTrust, SEC1 P-256/P-384
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    (src_dir / "android" / "os").mkdir(parents=True)
    cls_dir.mkdir(parents=True)
    (src_dir / "android" / "os" / "Build.java").write_text(
        "package android.os; public final class Build { public static final class VERSION { "
        "public static String RELEASE = \"16\"; public static String SECURITY_PATCH = \"2026-12-05\"; } }",
        encoding="utf-8",
    )
    harness = src_dir / "TestKeyboxFix.java"
    harness.write_text(
        """
import com.nezha.attest.NezhaKeyboxChainGenerator;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;

public class TestKeyboxFix {
    static byte[] lenBytes(int len) {
        if (len < 128) return new byte[]{(byte) len};
        if (len < 256) return new byte[]{(byte) 0x81, (byte) len};
        return new byte[]{(byte) 0x82, (byte) ((len >> 8) & 0xFF), (byte) (len & 0xFF)};
    }
    static byte[] wrap(int tag, byte[] content) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(tag);
        byte[] lb = lenBytes(content.length);
        b.write(lb, 0, lb.length);
        b.write(content, 0, content.length);
        return b.toByteArray();
    }
    static byte[] seq(byte[]... items) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] it : items) b.write(it, 0, it.length);
        return wrap(0x30, b.toByteArray());
    }
    static byte[] ctx(int tagNum, byte[] content) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (tagNum < 31) {
            b.write(0xA0 | tagNum);
        } else {
            b.write(0xBF);
            List<Integer> parts = new ArrayList<>();
            int v = tagNum;
            parts.add(v & 0x7F);
            v >>= 7;
            while (v > 0) { parts.add((v & 0x7F) | 0x80); v >>= 7; }
            for (int i = parts.size() - 1; i >= 0; i--) b.write(parts.get(i));
        }
        byte[] lb = lenBytes(content.length);
        b.write(lb, 0, lb.length);
        b.write(content, 0, content.length);
        return b.toByteArray();
    }
    static byte[] derInt(int v) { return wrap(0x02, BigInteger.valueOf(v).toByteArray()); }
    static byte[] derEnum(int v) { return wrap(0x0A, BigInteger.valueOf(v).toByteArray()); }
    static byte[] derOct(byte[] d) { return wrap(0x04, d); }
    static int readLen(byte[] buf, int[] p) {
        int l = buf[p[0]++] & 0xFF;
        if ((l & 0x80) != 0) {
            int n = l & 0x7F;
            l = 0;
            for (int i = 0; i < n; i++) l = (l << 8) | (buf[p[0]++] & 0xFF);
        }
        return l;
    }
    static byte[] readVal(byte[] buf, int[] p) {
        p[0]++;
        int l = readLen(buf, p);
        byte[] v = Arrays.copyOfRange(buf, p[0], p[0] + l);
        p[0] += l;
        return v;
    }
    static byte[] readTlv(byte[] buf, int[] p) {
        int st = p[0];
        int t = buf[p[0]++] & 0xFF;
        if ((t & 0x1F) == 31) {
            while ((buf[p[0]++] & 0x80) != 0) {}
        }
        int l = readLen(buf, p);
        int end = p[0] + l;
        p[0] = end;
        return Arrays.copyOfRange(buf, st, end);
    }
    static List<Integer> readTagOrder(byte[] seqBody) {
        List<Integer> tags = new ArrayList<>();
        int[] p = {0};
        while (p[0] < seqBody.length) {
            int b0 = seqBody[p[0]++] & 0xFF;
            int low = b0 & 0x1F;
            int tag = low;
            if (low == 31) {
                tag = 0;
                int b;
                do { b = bufByte(seqBody, p); tag = (tag << 7) | (b & 0x7F); } while ((b & 0x80) != 0);
            }
            int l = readLen(seqBody, p);
            p[0] += l;
            tags.add(tag);
        }
        return tags;
    }
    static int bufByte(byte[] b, int[] p) { return b[p[0]++] & 0xFF; }
    static byte[] extractRootOfTrust(X509Certificate cert) {
        byte[] ext = cert.getExtensionValue("1.3.6.1.4.1.11129.2.1.17");
        int[] p = {0};
        byte[] inner = readVal(ext, p);
        int[] sp = {0};
        byte[] seqBody = readVal(inner, sp);
        int[] fp = {0};
        for (int i = 0; i < 7; i++) readVal(seqBody, fp);
        byte[] teeBody = readVal(seqBody, fp);
        int[] tp = {0};
        while (tp[0] < teeBody.length) {
            int b0 = teeBody[tp[0]++] & 0xFF;
            int tag = b0 & 0x1F;
            if (tag == 31) {
                tag = 0;
                int b;
                do { b = teeBody[tp[0]++] & 0xFF; tag = (tag << 7) | (b & 0x7F); } while ((b & 0x80) != 0);
            }
            int l = readLen(teeBody, tp);
            byte[] val = Arrays.copyOfRange(teeBody, tp[0], tp[0] + l);
            tp[0] += l;
            if (tag == 704) return val;
        }
        return null;
    }
    static byte[] buildTestLeafWithAttest(KeyPair kp, byte[] swEnf, byte[] teeEnf, byte[] chal) throws Exception {
        byte[] kd = seq(derInt(300), derEnum(1), derInt(300), derEnum(1), derOct(chal), derOct(new byte[]{1,2}), swEnf, teeEnf);
        byte[] oidAtt = new byte[]{0x06, 0x0A, 0x2B, 0x06, 0x01, 0x04, 0x01, (byte)0xD6, 0x79, 0x02, 0x01, 0x11};
        byte[] extAtt = seq(oidAtt, derOct(kd));
        byte[] exts = wrap(0xA3, seq(extAtt));
        byte[] sigAlg = seq(new byte[]{0x06, 0x08, 0x2A, (byte)0x86, 0x48, (byte)0xCE, 0x3D, 0x04, 0x03, 0x02});
        byte[] dn = seq(wrap(0x31, seq(new byte[]{0x06, 0x03, 0x55, 0x04, 0x03}, wrap(0x0C, "Test".getBytes(StandardCharsets.UTF_8)))));
        byte[] valid = seq(wrap(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)), wrap(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = seq(wrap(0xA0, derInt(2)), derInt(42), sigAlg, dn, valid, dn, kp.getPublic().getEncoded(), exts);
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bs = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bs, 1, sig.length);
        return seq(tbs, sigAlg, wrap(0x03, bs));
    }
    static byte[] fixedWidth(BigInteger v, int len) {
        byte[] raw = v.toByteArray();
        if (raw.length == len) return raw;
        byte[] out = new byte[len];
        if (raw.length > len) System.arraycopy(raw, raw.length - len, out, 0, len);
        else System.arraycopy(raw, 0, out, len - raw.length, raw.length);
        return out;
    }
    static String toPem(String hdr, byte[] der) {
        return "-----BEGIN " + hdr + "-----\\n" + Base64.getMimeEncoder(64, "\\n".getBytes()).encodeToString(der) + "\\n-----END " + hdr + "-----\\n";
    }
    public static void main(String[] args) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair caKp = kpg.generateKeyPair();
        KeyPair leafKp = kpg.generateKeyPair();

        byte[] tag709Payload = "com.test.bank.app".getBytes(StandardCharsets.UTF_8);
        byte[] origSw = seq(ctx(709, derOct(tag709Payload)));
        // Deliberately unsorted teeEnforced tags (702 before 1, 2, 3, 705)
        byte[] origTee = seq(
                ctx(702, derInt(0)),
                ctx(1, wrap(0x31, derInt(2))),
                ctx(2, derInt(3)),
                ctx(3, derInt(256)),
                ctx(705, derInt(150000))
        );
        byte[] chal = "challenge-tag709".getBytes(StandardCharsets.UTF_8);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate ca = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(buildTestLeafWithAttest(caKp, seq(), seq(), new byte[]{0})));
        X509Certificate origLeaf = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(buildTestLeafWithAttest(leafKp, origSw, origTee, chal)));

        NezhaKeyboxChainGenerator.KeyboxMaterial mat = new NezhaKeyboxChainGenerator.KeyboxMaterial("EC", caKp.getPrivate(), Collections.singletonList(ca));
        X509Certificate forged1 = (X509Certificate) NezhaKeyboxChainGenerator.generateChain(origLeaf, mat, chal)[0];
        X509Certificate forged2 = (X509Certificate) NezhaKeyboxChainGenerator.generateChain(origLeaf, mat, chal)[0];
        forged1.verify(caKp.getPublic());
        forged2.verify(caKp.getPublic());

        // Check softwareEnforced (Tag 709) preserved verbatim & teeEnforced sorted ascending
        byte[] ext = forged1.getExtensionValue("1.3.6.1.4.1.11129.2.1.17");
        int[] p = {0};
        byte[] inner = readVal(ext, p);
        int[] sp = {0};
        byte[] kdBody = readVal(inner, sp);
        int[] fp = {0};
        for (int i = 0; i < 6; i++) readVal(kdBody, fp);
        byte[] swOut = readTlv(kdBody, fp);
        byte[] teeOutBody = readVal(kdBody, fp);
        if (!Arrays.equals(origSw, swOut)) throw new AssertionError("softwareEnforced / Tag 709 was not preserved!");
        List<Integer> order = readTagOrder(teeOutBody);
        List<Integer> expected = Arrays.asList(1, 2, 3, 702, 704, 705, 706, 718, 719);
        if (!order.equals(expected)) throw new AssertionError("teeEnforced tags not sorted or missing: " + order);

        // Check deterministic RootOfTrust across consecutive calls
        byte[] rot1 = extractRootOfTrust(forged1);
        byte[] rot2 = extractRootOfTrust(forged2);
        if (rot1 == null || !Arrays.equals(rot1, rot2)) throw new AssertionError("RootOfTrust is not deterministic!");

        // Test SEC1 P-256 and P-384 parsing (without explicit params) + explicit unsupported curve rejection
        byte[] sec1P256 = seq(derInt(1), derOct(fixedWidth(((ECPrivateKey) leafKp.getPrivate()).getS(), 32)));
        PrivateKey parsed256 = NezhaKeyboxChainGenerator.parsePrivateKeyPem(toPem("EC PRIVATE KEY", sec1P256), "EC");
        if (!"EC".equals(parsed256.getAlgorithm())) throw new AssertionError("P-256 SEC1 parse failed");

        KeyPairGenerator kpg384 = KeyPairGenerator.getInstance("EC");
        kpg384.initialize(new ECGenParameterSpec("secp384r1"));
        KeyPair kp384 = kpg384.generateKeyPair();
        byte[] sec1P384 = seq(derInt(1), derOct(fixedWidth(((ECPrivateKey) kp384.getPrivate()).getS(), 48)));
        PrivateKey parsed384 = NezhaKeyboxChainGenerator.parsePrivateKeyPem(toPem("EC PRIVATE KEY", sec1P384), "EC");
        if (!"EC".equals(parsed384.getAlgorithm())) throw new AssertionError("P-384 SEC1 parse failed");
        if (((ECPrivateKey) parsed384).getParams().getCurve().getField().getFieldSize() != 384) {
            throw new AssertionError("P-384 SEC1 key wrongly wrapped as non-384 curve!");
        }

        // Unsupported explicit curve OID must throw (never silently wrap as P-256)
        byte[] badCurve = seq(derInt(1), derOct(fixedWidth(((ECPrivateKey) leafKp.getPrivate()).getS(), 32)),
                ctx(0, new byte[]{0x06, 0x05, 0x2B, (byte)0x81, 0x04, 0x00, 0x0A}));
        boolean threw = false;
        try {
            NezhaKeyboxChainGenerator.parsePrivateKeyPem(toPem("EC PRIVATE KEY", badCurve), "EC");
        } catch (Exception expectedEx) {
            threw = true;
        }
        if (!threw) throw new AssertionError("Unsupported SEC1 curve should have been rejected!");

        System.out.println("KEYBOX_FIX_OK");
    }
}
""",
        encoding="utf-8",
    )
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        str(src_dir / "android" / "os" / "Build.java"),
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaKeyboxChainGenerator.java"),
        str(harness),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestKeyboxFix"], text=True)
    assert "KEYBOX_FIX_OK" in out


def test_spoof_8_presets_and_iphone_notice():
    sh_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SpoofHelper.java").read_text(encoding="utf-8")
    expected_presets = (
        ("pixel_xl", "marlin", "Pixel XL"),
        ("pixel_9_pro", "caiman", "Pixel 9 Pro"),
        ("s25_ultra", "pa3q", "SM-S938B"),
        ("rog_9", "AI2501", "ASUS_AI2501"),
        ("pixel_11_pro_xl", "kodiak", "Pixel 11 Pro XL"),
        ("iphone_17_pro_max", "iPhone18,2", "iPhone 17 Pro Max"),
        ("redmagic_10_pro", "NX789J", "NX789J"),
        ("oneplus_13", "OP5CF9L1", "CPH2653"),
    )
    for pid, dev, model in expected_presets:
        assert f'"{pid}"' in sh_txt, f"Missing preset id: {pid}"
        assert f'"{dev}"' in sh_txt, f"Missing device: {dev}"
        assert f'"{model}"' in sh_txt, f"Missing model: {model}"

    assert "google/kodiak/kodiak:17/CD1A.260905.001.B1/16238327:user/release-keys" in sh_txt
    assert "Apple/iPhone18,2/iPhone18,2:18/22A3354/22A3354:user/release-keys" in sh_txt
    assert "nubia/NX789J/NX789J:15/AQ3A.240812.002/20250115.182000:user/release-keys" in sh_txt
    assert "OnePlus/CPH2653/OP5CF9L1:15/AP3A.240617.008/U.1bc2e1a_1:user/release-keys" in sh_txt

    # Confirm ALL_PRESETS lists exactly 8 constants
    all_block = sh_txt.split("ALL_PRESETS = {")[1].split("};")[0]
    entries = [line.strip().rstrip(",") for line in all_block.splitlines() if line.strip()]
    assert len(entries) == 8, f"Expected 8 presets in ALL_PRESETS, got {entries}"

    sma_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SpoofManagerActivity.java").read_text(encoding="utf-8")
    assert "PRESET_IPHONE_17_PRO_MAX" in sma_txt
    assert "僅偽裝機型字串" in sma_txt and "不會轉為 iOS" in sma_txt


def test_rule18_fast_auto_brightness_smali_and_jvm(tmp_path: Path):
    rule_ids = {r.rule_id: r for r in pf.HOOK_RULES}
    assert "miui.fast_auto_brightness" in rule_ids
    r18 = rule_ids["miui.fast_auto_brightness"]
    assert r18.candidate_jars == ("miui-services",)
    assert r18.target_class == "Lcom/android/server/display/AutomaticBrightnessControllerImpl;"
    assert r18.return_type == "Z"

    ab_smali = (
        ".class public Lcom/android/server/display/AutomaticBrightnessControllerImpl;\n"
        ".method protected shouldUseFastRate(FFI)Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x0\n"
        "    return v0\n"
        ".end method\n"
        ".method protected dropAmbientLuxIfNeeded(F)Z\n"
        "    .locals 0\n"
        "    const/4 v0, 0x0\n"
        "    return v0\n"
        ".end method\n"
    )
    p_ab, app_ab, skip_ab = pf.patch_auto_brightness_fast_rate_smali(ab_smali)
    assert app_ab == ["shouldUseFastRate(FFI)Z"]
    assert skip_ab == []
    assert "# NEZHA_HOOK: NezhaHooks.fastAutoBrightness" in p_ab
    assert "Lcom/nezha/hooks/NezhaHooks;->shouldUseFastAutoBrightness()Z" in p_ab
    assert ".locals 1" in p_ab.split("shouldUseFastRate")[1].split(".end method")[0]
    assert "const/4 v0, 0x1" in p_ab.split("shouldUseFastRate")[1].split(".end method")[0]
    # Pocket rejection method MUST stay strictly untouched
    assert "# NEZHA_HOOK:" not in p_ab.split("dropAmbientLuxIfNeeded")[1].split(".end method")[0]
    # Idempotency
    p_ab2, app_ab2, skip_ab2 = pf.patch_auto_brightness_fast_rate_smali(p_ab)
    assert app_ab2 == [] and skip_ab2 == ["shouldUseFastRate(FFI)Z"] and p_ab2 == p_ab

    # .registers preservation (ins=4 for non-static FFI + 1 local = 5)
    ab_reg = (
        ".class public Lcom/android/server/display/AutomaticBrightnessControllerImpl;\n"
        ".method protected shouldUseFastRate(FFI)Z\n"
        "    .registers 4\n"
        "    const/4 v0, 0x0\n"
        "    return v0\n"
        ".end method\n"
    )
    p_reg, app_reg, _ = pf.patch_auto_brightness_fast_rate_smali(ab_reg)
    assert app_reg == ["shouldUseFastRate(FFI)Z"] and ".registers 5" in p_reg

    # Directory-level wiring check
    d = tmp_path / "miui_ab"
    fp = d / "com/android/server/display/AutomaticBrightnessControllerImpl.smali"
    fp.parent.mkdir(parents=True, exist_ok=True)
    fp.write_text(ab_smali, encoding="utf-8")
    res_on = pf._apply_smali_dir_patches(d, "miui-services", skip_install_bypass=True, skip_scene_hook=True, skip_perf_patches=False)
    assert len(res_on) == 1 and res_on[0].patches_applied == ["shouldUseFastRate(FFI)Z"]

    # JVM verification for NezhaHooks.shouldUseFastAutoBrightness()
    src_dir = tmp_path / "src"
    cls_dir = tmp_path / "cls"
    (src_dir / "android" / "os").mkdir(parents=True)
    cls_dir.mkdir(parents=True)
    (src_dir / "android" / "os" / "SystemProperties.java").write_text(
        "package android.os; import java.util.*; public final class SystemProperties { "
        "public static final Map<String,String> MAP = new HashMap<>(); "
        "public static String get(String k, String d){ return MAP.getOrDefault(k, d); } "
        "public static int getInt(String k, int d){ return d; } }",
        encoding="utf-8",
    )
    harness = src_dir / "TestFastAb.java"
    harness.write_text(
        """
import android.os.SystemProperties;
import com.nezha.hooks.NezhaHooks;
public class TestFastAb {
    public static void main(String[] args) {
        SystemProperties.MAP.clear();
        if (NezhaHooks.shouldUseFastAutoBrightness()) throw new AssertionError("default must be false");
        SystemProperties.MAP.put(NezhaHooks.PROP_FAST_AUTO_BRIGHTNESS, "1");
        if (!NezhaHooks.shouldUseFastAutoBrightness()) throw new AssertionError("1 must enable");
        SystemProperties.MAP.put(NezhaHooks.PROP_FAST_AUTO_BRIGHTNESS, "true");
        if (!NezhaHooks.shouldUseFastAutoBrightness()) throw new AssertionError("true must enable");
        SystemProperties.MAP.put(NezhaHooks.PROP_SAFE_MODE, "1");
        if (NezhaHooks.shouldUseFastAutoBrightness()) throw new AssertionError("safe_mode must bypass");
        System.out.println("FAST_AB_OK");
    }
}
""",
        encoding="utf-8",
    )
    subprocess.check_call([
        "javac", "--release", "11", "-d", str(cls_dir),
        str(src_dir / "android" / "os" / "SystemProperties.java"),
        str(REPO_ROOT / "scripts" / "hooks" / "NezhaHooks.java"),
        str(harness),
    ])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestFastAb"], text=True)
    assert "FAST_AB_OK" in out

    # UI toggle present in MainActivity
    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "NezhaProps.PROP_FAST_AUTO_BRIGHTNESS" in main_txt
    assert "自動亮度快速調光" in main_txt


def test_integrity_local_attestation_selftest_and_launchers():
    ih_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityHelper.java").read_text(encoding="utf-8")
    for token in (
        "nezha_attest_self_test",
        "1.3.6.1.4.1.11129.2.1.17",
        "KeyProperties.KEY_ALGORITHM_EC",
        "AndroidKeyStore",
        "KeyProperties.PURPOSE_SIGN",
        '"nezha_check"',
        "getCertificateChain(TEST_ATTEST_ALIAS)",
        "finally {",
        "ks.deleteEntry(TEST_ATTEST_ALIAS);",
        "✓ 本機 Keybox 攔截生效（已回報 LOCKED + VERIFIED）",
        "⚠ 未放置 Keybox，目前讀到的是手機原廠 TEE 憑證",
        "✗ 目前回報為 UNLOCKED / UNVERIFIED（Keybox 未生效或未匯入）",
    ):
        assert token in ih_txt, f"IntegrityHelper missing token: {token}"

    ima_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityManagerActivity.java").read_text(encoding="utf-8")
    for token in (
        "執行本機 Keybox 憑證鏈實測",
        "gr.nikolasspyr.integritycheck",
        "com.henrikherzig.playintegritychecker",
        "market://details?id=gr.nikolasspyr.integritycheck",
        "com.android.vending",
    ):
        assert token in ima_txt, f"IntegrityManagerActivity missing token: {token}"


def test_speaker_audio_and_keep_lists_protection():
    import selinux_merge as sm

    # Tracked keep_tw.list ALWAYS protects audio core (including on CI)
    keep_tw = set(sm._read_pkg_list(REPO_ROOT / "config" / "keep_tw.list"))
    for entry in ("MiSound", "Dolby", "daxService", "com.miui.misound", "com.dolby.daxservice"):
        assert entry in keep_tw, f"keep_tw.list missing audio protection entry: {entry}"

    # Gitignored local keep_custom.list checked when present
    keep_custom_path = REPO_ROOT / "config" / "keep_custom.list"
    if keep_custom_path.is_file():
        keep_custom = set(sm._read_pkg_list(keep_custom_path))
        for entry in ("MiSound", "Dolby", "daxService"):
            assert entry in keep_custom, f"keep_custom.list missing audio protection entry: {entry}"

    # Safe speaker helper & boot script checks (ZERO mixer_paths / ACDB edits)
    sah_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "SpeakerAudioHelper.java").read_text(encoding="utf-8")
    for token in (
        "PROFILE_STOCK", "PROFILE_VOCAL", "PROFILE_GAMING", "PROFILE_CINEMA",
        "com.miui.misound",
        "ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL",
        "ACTION_SOUND_SETTINGS",
    ):
        assert token in sah_txt, f"SpeakerAudioHelper missing token: {token}"
    assert "/vendor/etc/mixer_paths" not in sah_txt.replace("NEVER touches {@code /vendor/etc/mixer_paths*}", "")

    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "喇叭與杜比音效" in main_txt
    assert "SpeakerAudioHelper.openSystemSoundEffects" in main_txt
    assert "SpeakerAudioHelper.applyProfile" in main_txt

    hw_boot = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh").read_text(encoding="utf-8")
    assert "persist.sys.nezha.speaker_profile" in hw_boot
    assert 'if [ "${SPK_PROFILE}" != "stock" ]' in hw_boot
    assert "mixer_paths" not in hw_boot.replace("never touches mixer_paths/ACDB", "")


def test_ten_core_qs_tiles_manifest_pending_intent_and_props():
    import re

    tiles_dir = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "tiles"
    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")

    expected_tiles = {
        "PhotosDualModeTileService": ("相簿雙模式", "true", "ic_tile_photos"),
        "FastAutoBrightnessTileService": ("快速自動亮度", "true", "ic_tile_brightness"),
        "SmoothGamingTileService": ("絲滑遊戲調度", "true", "ic_tile_perf_overlay"),
        "SpeakerProfileTileService": ("喇叭音效", "true", "ic_tile_speaker"),
        "RefreshRateTileService": ("高刷新率解鎖", "true", "ic_tile_refresh"),
        "SmartPowerTileService": ("後台溫和保活", "true", "ic_tile_shield"),
        "FaceStrongTileService": ("人臉強認證", "true", "ic_tile_shield"),
        "NetworkGamingTileService": ("4G 遊戲網路", "true", "ic_tile_network"),
        "IntegrityTileService": ("Keybox 三綠", "false", "ic_tile_shield"),
        "ArtOptTileService": ("ART 效能整理", "false", "ic_tile_art"),
    }

    for cls_name, (label, toggleable, icon_name) in expected_tiles.items():
        java_path = tiles_dir / f"{cls_name}.java"
        assert java_path.is_file(), f"Missing tile source: {java_path}"
        m = re.search(rf'<service[^>]*android:name="\.tiles\.{cls_name}".*?</service>', manifest_txt, re.DOTALL)
        assert m is not None, f"Manifest missing .tiles.{cls_name}"
        block = m.group(0)
        assert 'android:exported="true"' in block
        assert 'android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"' in block
        assert "android.service.quicksettings.action.QS_TILE" in block
        assert f'android:label="{label}"' in block
        assert f'android:icon="@drawable/{icon_name}"' in block
        assert re.search(r'ACTIVE_TILE"\s+android:value="false"', block), f"{cls_name} ACTIVE_TILE must be false"
        assert re.search(rf'TOGGLEABLE_TILE"\s+android:value="{toggleable}"', block), f"{cls_name} TOGGLEABLE_TILE must be {toggleable}"

        icon_path = REPO_ROOT / "app" / "res" / "drawable" / f"{icon_name}.xml"
        assert icon_path.is_file(), f"Missing tile icon drawable: {icon_path}"
        icon_txt = icon_path.read_text(encoding="utf-8")
        assert "<vector" in icon_txt and "#FFFFFFFF" in icon_txt

    # Entry tiles MUST use PendingIntent overload of startActivityAndCollapse (never deprecated Intent overload)
    helper_txt = (tiles_dir / "TileHelper.java").read_text(encoding="utf-8")
    assert "PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT" in helper_txt
    assert "Intent.FLAG_ACTIVITY_NEW_TASK" in helper_txt
    assert "svc.startActivityAndCollapse(pi)" in helper_txt
    assert "startActivityAndCollapse(intent)" not in helper_txt
    assert "StatusBarManager" in helper_txt and "requestAddTileService" in helper_txt

    for entry_cls in ("IntegrityTileService", "ArtOptTileService"):
        etxt = (tiles_dir / f"{entry_cls}.java").read_text(encoding="utf-8")
        assert "TileHelper.launchActivityFromTile(" in etxt
        assert "startActivityAndCollapse(intent)" not in etxt

    # Verify exact real property keys reused across tiles, NezhaProps, build_tweaks.prop, and nezha_hw_boot.sh
    assert "PROP_UNLOCK_FPS_THROTTLE" in (tiles_dir / "RefreshRateTileService.java").read_text(encoding="utf-8")
    assert "PROP_RELAX_BG_KILL" in (tiles_dir / "SmartPowerTileService.java").read_text(encoding="utf-8")
    assert "PROP_FACE_STRONG" in (tiles_dir / "FaceStrongTileService.java").read_text(encoding="utf-8")
    assert "PROP_GAMING_NET" in (tiles_dir / "NetworkGamingTileService.java").read_text(encoding="utf-8")
    assert "PROP_KEYBOX_ENABLE" in (tiles_dir / "IntegrityTileService.java").read_text(encoding="utf-8")
    assert "PROP_FAST_AUTO_BRIGHTNESS" in (tiles_dir / "FastAutoBrightnessTileService.java").read_text(encoding="utf-8")
    assert "PROP_UCLAMP_SMOOTH" in (tiles_dir / "SmoothGamingTileService.java").read_text(encoding="utf-8")
    assert "SpeakerAudioHelper.applyProfile" in (tiles_dir / "SpeakerProfileTileService.java").read_text(encoding="utf-8")

    props_txt = (REPO_ROOT / "config" / "build_tweaks.prop").read_text(encoding="utf-8")
    assert "persist.sys.nezha.gaming_net=1" in props_txt
    hw_boot = (REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh").read_text(encoding="utf-8")
    assert "persist.sys.nezha.gaming_net" in hw_boot

    # MainActivity pinning card covers all 10 tiles
    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "控制中心快捷磁磚" in main_txt
    for cls_name, (label, _, _) in expected_tiles.items():
        assert cls_name in main_txt, f"MainActivity pinning card missing {cls_name}"
        assert f'"{label}"' in main_txt, f"MainActivity pinning card missing label {label}"


def test_joyose_reversible_smart_scene_and_battery_stats():
    import re
    # 1. Joyose & SecurityCenter protection (never hard-debloat Joyose)
    debloat_custom = REPO_ROOT / "config" / "debloat_custom.list"
    if debloat_custom.is_file():
        lines = [
            ln.split("#", 1)[0].strip()
            for ln in debloat_custom.read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        assert "Joyose" not in lines
        assert "com.xiaomi.joyose" not in lines

    keep_tw_lines = {
        ln.split("#", 1)[0].strip()
        for ln in (REPO_ROOT / "config" / "keep_tw.list").read_text(encoding="utf-8").splitlines()
        if ln.strip() and not ln.strip().startswith("#")
    }
    for entry in ("SecurityCenter", "com.miui.securitycenter", "Joyose", "com.xiaomi.joyose"):
        assert entry in keep_tw_lines, f"keep_tw.list missing {entry}"

    keep_custom = REPO_ROOT / "config" / "keep_custom.list"
    if keep_custom.is_file():
        keep_custom_lines = {
            ln.split("#", 1)[0].strip()
            for ln in keep_custom.read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        }
        for entry in ("SecurityCenter", "com.miui.securitycenter", "Joyose", "com.xiaomi.joyose"):
            assert entry in keep_custom_lines, f"keep_custom.list missing {entry}"

    joyose_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "JoyoseHelper.java").read_text(encoding="utf-8")
    assert "pm disable-user --user 0 " in joyose_txt
    assert "pm uninstall -k --user 0 " in joyose_txt
    assert "cmd package install-existing " in joyose_txt
    assert "pm enable " in joyose_txt

    # 2. Manifest declarations for NezhaSceneService, SmartSceneTileService, BatteryStatsActivity
    manifest_txt = (REPO_ROOT / "app" / "AndroidManifest.xml").read_text(encoding="utf-8")
    scene_m = re.search(r'<service[^>]*android:name="\.scene\.NezhaSceneService".*?</service>', manifest_txt, re.DOTALL)
    assert scene_m is not None, "Manifest missing .scene.NezhaSceneService"
    scene_block = scene_m.group(0)
    assert 'android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"' in scene_block
    assert "android.accessibilityservice.AccessibilityService" in scene_block
    assert '@xml/nezha_scene_service_config' in scene_block

    tile_m = re.search(r'<service[^>]*android:name="\.tiles\.SmartSceneTileService".*?</service>', manifest_txt, re.DOTALL)
    assert tile_m is not None, "Manifest missing .tiles.SmartSceneTileService"
    tile_block = tile_m.group(0)
    assert 'android:exported="true"' in tile_block
    assert 'android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"' in tile_block
    assert 'android:label="智慧場景"' in tile_block
    assert 'android:icon="@drawable/ic_tile_scene"' in tile_block

    batt_m = re.search(r'<activity[^>]*android:name="\.BatteryStatsActivity"[^>]*/?>', manifest_txt)
    assert batt_m is not None, "Manifest missing .BatteryStatsActivity"

    # 3. Accessibility config strictly listens only to typeWindowStateChanged
    cfg_txt = (REPO_ROOT / "app" / "res" / "xml" / "nezha_scene_service_config.xml").read_text(encoding="utf-8")
    assert 'android:accessibilityEventTypes="typeWindowStateChanged"' in cfg_txt
    assert 'android:notificationTimeout="200"' in cfg_txt
    assert 'android:canRetrieveWindowContent="false"' in cfg_txt
    assert 'android:accessibilityFlags="flagDefault"' in cfg_txt

    # 4. Zero-polling enforcement + SmartSceneConfig safe merge & real NezhaProps keys
    for rel in (
        "app/src/com/nezha/control/scene/NezhaSceneService.java",
        "app/src/com/nezha/control/BatteryStatsActivity.java",
        "app/src/com/nezha/control/BatteryStatsHelper.java",
    ):
        src = (REPO_ROOT / rel).read_text(encoding="utf-8")
        assert not re.search(r"\bwhile\s*\(\s*true\s*\)", src), f"{rel} must not use while (true) polling loops"
        assert "ScheduledExecutorService" not in src and "java.util.Timer" not in src and "Thread.sleep" not in src, (
            f"{rel} must not use timers or sleep-polling"
        )

    sc_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "scene" / "SmartSceneConfig.java").read_text(encoding="utf-8")
    for prop in (
        "NezhaProps.PROP_SMART_SCENE",
        "NezhaProps.PROP_ACTIVE_SCENE",
        "NezhaProps.PROP_UCLAMP_SMOOTH",
        "NezhaProps.PROP_UNLOCK_FPS_THROTTLE",
        "NezhaProps.PROP_SPEAKER_PROFILE",
        "NezhaProps.PROP_GAMING_NET",
        "NezhaProps.PROP_RELAX_BG_KILL",
    ):
        assert prop in sc_txt, f"SmartSceneConfig missing {prop}"
    assert "enabled_accessibility_services" in sc_txt
    assert "LinkedHashSet" in sc_txt

    # 5. BatteryStatsHelper covers health, endurance, Deep Sleep, top 10 & reset
    bh_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "BatteryStatsHelper.java").read_text(encoding="utf-8")
    assert "/sys/class/power_supply/battery" in bh_txt
    assert "dumpsys batterystats --reset" in bh_txt

    # 6. MainActivity wires Smart Scene card, reversible Joyose toggle, BatteryStats entry, and QS tile pinning
    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")
    assert "智慧場景自動切換" in main_txt
    assert "Joyose 雲控狀態" in main_txt
    assert "showCustomSceneListDialog(" in main_txt
    assert "BatteryStatsActivity.class" in main_txt
    assert "SmartSceneTileService.class" in main_txt
    assert '"智慧場景"' in main_txt


def test_smart_scene_adaptive_thermal_battery_scaling(tmp_path: Path):
    import re
    import subprocess

    sc_path = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "scene" / "SmartSceneConfig.java"
    svc_path = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "scene" / "NezhaSceneService.java"
    tile_path = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "tiles" / "SmartSceneTileService.java"
    props_path = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "NezhaProps.java"
    main_path = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java"
    hw_sh = REPO_ROOT / "scripts" / "ksu_boot" / "nezha_hw_boot.sh"
    setup_sh = REPO_ROOT / "scripts" / "setup_nezha_control.sh"

    sc_txt = sc_path.read_text(encoding="utf-8")
    svc_txt = svc_path.read_text(encoding="utf-8")
    tile_txt = tile_path.read_text(encoding="utf-8")
    props_txt = props_path.read_text(encoding="utf-8")
    main_txt = main_path.read_text(encoding="utf-8")
    hw_txt = hw_sh.read_text(encoding="utf-8")
    setup_txt = setup_sh.read_text(encoding="utf-8")

    # 1. Constants & prop key
    assert 'PROP_SMART_SCENE_THERMAL = "persist.sys.nezha.smart_scene_thermal"' in props_txt
    for const_line in (
        "THERMAL_TIER1_TEMP_C = 40.0f",
        "THERMAL_TIER2_TEMP_C = 42.0f",
        "THERMAL_RECOVER_TIER0_TEMP_C = 38.5f",
        "THERMAL_RECOVER_TIER1_TEMP_C = 39.5f",
        "BATTERY_TIER2_PCT = 20",
        "BATTERY_RECOVER_PCT = 22",
        'SCENE_GAME = "game"',
        'SCENE_GAME_COOL = "game_cool"',
        'SCENE_GAME_PROTECT = "game_protect"',
    ):
        assert const_line in sc_txt, f"SmartSceneConfig missing {const_line}"

    # 2. Scene labels shared with SmartSceneTileService
    for label in ("遊戲滿血", "溫和降溫", "護電池省溫", "影音省電", "日常待命", "已關閉"):
        assert f'"{label}"' in sc_txt, f"SmartSceneConfig.describeScene missing {label}"
    assert "SmartSceneConfig.describeScene(" in tile_txt

    # 3. Compile & execute the real computeThermalTier() hysteresis matrix on JVM
    m = re.search(
        r"public static int computeThermalTier\(int currentTier, float tempC, int batteryPct\)\s*\{.*?\n    \}",
        sc_txt,
        re.DOTALL,
    )
    assert m is not None, "Could not extract computeThermalTier()"
    harness = tmp_path / "TestThermalTier.java"
    harness.write_text(
        """
public class TestThermalTier {
    static final int THERMAL_TIER_FULL = 0;
    static final int THERMAL_TIER_COOL = 1;
    static final int THERMAL_TIER_PROTECT = 2;
    static final float THERMAL_TIER1_TEMP_C = 40.0f;
    static final float THERMAL_TIER2_TEMP_C = 42.0f;
    static final float THERMAL_RECOVER_TIER0_TEMP_C = 38.5f;
    static final float THERMAL_RECOVER_TIER1_TEMP_C = 39.5f;
    static final int BATTERY_TIER2_PCT = 20;
    static final int BATTERY_RECOVER_PCT = 22;

""" + m.group(0) + """

    static void check(int cur, float t, int pct, int expected) {
        int got = computeThermalTier(cur, t, pct);
        if (got != expected) {
            throw new AssertionError("cur=" + cur + " temp=" + t + " pct=" + pct
                    + " expected=" + expected + " got=" + got);
        }
    }

    public static void main(String[] args) {
        // Upgrades
        check(0, 39.9f, 50, 0);
        check(0, 40.0f, 50, 1);
        check(0, 42.0f, 50, 2);
        check(1, 42.0f, 50, 2);
        check(0, 35.0f, 20, 2);
        check(1, 39.0f, 20, 2);
        // Hysteresis hold
        check(1, 39.0f, 50, 1);
        check(1, 38.6f, 50, 1);
        check(2, 39.8f, 50, 2);
        check(2, 35.0f, 21, 2);
        check(2, 35.0f, 22, 2);
        // Recoveries
        check(1, 38.5f, 50, 0);
        check(2, 39.5f, 23, 1);
        check(2, 38.5f, 23, 0);
        check(2, 38.5f, 22, 2);
        check(2, 40.5f, 25, 1);
        System.out.println("THERMAL_TIER_OK");
    }
}
""",
        encoding="utf-8",
    )
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir()
    subprocess.check_call(["javac", "-d", str(cls_dir), str(harness)])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestThermalTier"], text=True)
    assert "THERMAL_TIER_OK" in out

    # 4. Passive game-only ACTION_BATTERY_CHANGED registration/unregistration + zero polling
    assert "Intent.ACTION_BATTERY_CHANGED" in svc_txt
    assert "BatteryManager.EXTRA_TEMPERATURE" in svc_txt
    assert "BatteryManager.EXTRA_LEVEL" in svc_txt
    assert "BatteryManager.EXTRA_SCALE" in svc_txt
    assert "registerReceiver(" in svc_txt
    assert "unregisterReceiver(" in svc_txt
    assert "Context.RECEIVER_NOT_EXPORTED" in svc_txt
    assert "exitGameBatteryListener();" in svc_txt
    assert not re.search(r"\bwhile\s*\(\s*true\s*\)", svc_txt)
    assert "ScheduledExecutorService" not in svc_txt and "java.util.Timer" not in svc_txt and "Thread.sleep" not in svc_txt

    # 5. Strictly zero MCA charging hardware nodes touched by Smart Scene engine
    for forbidden in (
        "shipmode_count_reset",
        "ovpgate",
        "fsw",
        "cc_toggle",
        "pps_ptf",
        "charge_enable",
        "input_suspend",
        "smart_night",
    ):
        assert forbidden not in svc_txt, f"NezhaSceneService must not touch {forbidden}"
        assert forbidden not in sc_txt, f"SmartSceneConfig must not touch {forbidden}"

    # 6. Helper & nezha_hw_boot.sh support smooth cake <-> fq_codel switching (default route only)
    assert "cake|fq|fq_codel" in hw_txt
    assert "fq_codel" in hw_txt
    assert "qdisc <cake|fq|fq_codel>" in setup_txt
    assert "uclamp-tier <0|1|2>" in setup_txt
    assert "cmd_qdisc()" in setup_txt
    assert "cmd_uclamp_tier()" in setup_txt
    assert "ip route get 1.1.1.1" in setup_txt
    subprocess.run(["sh", "-n", str(hw_sh)], check=True)
    subprocess.run(["bash", "-n", str(setup_sh)], check=True)
    assert "buildQdiscApplySnippet(\"fq_codel\")" in sc_txt
    assert "buildQdiscApplySnippet(\"cake\")" in sc_txt

    # 7. MainActivity toggle (default ON) & live temp/tier readout
    assert "護電池自動降溫保護" in main_txt
    assert "40°C 溫和降檔／42°C 護電池降溫，38.5°C 自動恢復" in main_txt
    assert "mSwSmartSceneThermal" in main_txt
    assert "目前運作檔位：" in main_txt


def test_integrity_keybox_import_and_root_of_trust_parser(tmp_path: Path):
    import re
    import subprocess

    ima_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityManagerActivity.java").read_text(encoding="utf-8")
    ih_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "IntegrityHelper.java").read_text(encoding="utf-8")
    main_txt = (REPO_ROOT / "app" / "src" / "com" / "nezha" / "control" / "MainActivity.java").read_text(encoding="utf-8")

    # 1. IntegrityManagerActivity import/remove buttons, SAF picker, temp file cleanup, and no outdated hint
    for token in (
        "📁 匯入 keybox.xml",
        "🗑 移除已匯入 Keybox",
        "Intent.ACTION_OPEN_DOCUMENT",
        "Intent.EXTRA_MIME_TYPES",
        '"text/xml"',
        '"application/xml"',
        "installKeyboxFromTempFile(",
        "tempFile.delete()",
        "IntegrityHelper.clearKeybox()",
        "請點擊下方「匯入 keybox.xml」按鈕匯入有效的 OEM Keybox",
    ):
        assert token in ima_txt, f"IntegrityManagerActivity missing {token}"

    assert "三綠Keybox" not in ima_txt, "Outdated hint referencing removed tab must be deleted"
    assert "主頁「三綠Keybox」分頁" not in ima_txt
    assert "getPrivateKey" not in ima_txt

    # 2. MainActivity direct entries to IntegrityManagerActivity
    assert main_txt.count("IntegrityManagerActivity.class") >= 2

    # 3. IntegrityHelper target path, permissions, keybox existence guard, and RootOfTrust messages
    for token in (
        'KEYBOX_PATH = "/data/system/nezha_keybox.xml"',
        "chmod 0644 ",
        "hasKeyboxInstalled()",
        "Keybox 已匯入！請清除 Google Play 商店資料並重開機後測三綠",
        "⚠ 未放置 Keybox，目前讀到的是手機原廠 TEE 憑證",
        "✓ 本機 Keybox 攔截生效（已回報 LOCKED + VERIFIED）",
        "✗ 目前回報為 UNLOCKED / UNVERIFIED（Keybox 未生效或未匯入）",
        "parseRootOfTrustFromExtension(",
        "formatVerifiedBootState(",
    ):
        assert token in ih_txt, f"IntegrityHelper missing {token}"

    # 4. Extract & execute real ASN.1 DER RootOfTrust parser from IntegrityHelper on JVM
    m_block = re.search(
        r"public static final class RootOfTrustInfo \{.*?public static final class AttestationSelfTestResult",
        ih_txt,
        re.DOTALL,
    )
    assert m_block is not None, "Could not locate RootOfTrustInfo/parser block in IntegrityHelper.java"
    parser_code = m_block.group(0).rsplit("public static final class AttestationSelfTestResult", 1)[0]
    # Remove parseRootOfTrust(X509Certificate) dependency on OID constant by providing OID constant
    harness = tmp_path / "TestRotParser.java"
    harness.write_text(
        """
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TestRotParser {
    public static final String OID_ANDROID_ATTESTATION = "1.3.6.1.4.1.11129.2.1.17";

""" + parser_code + """

    static byte[] lenBytes(int len) {
        if (len < 128) return new byte[]{(byte) len};
        if (len < 256) return new byte[]{(byte) 0x81, (byte) len};
        return new byte[]{(byte) 0x82, (byte) (len >> 8), (byte) (len & 0xFF)};
    }
    static byte[] wrap(int tag, byte[] content) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(tag);
        byte[] lb = lenBytes(content.length);
        b.write(lb, 0, lb.length);
        b.write(content, 0, content.length);
        return b.toByteArray();
    }
    static byte[] seq(byte[]... items) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] it : items) b.write(it, 0, it.length);
        return wrap(0x30, b.toByteArray());
    }
    static byte[] ctx(int tagNum, byte[] content) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (tagNum < 31) {
            b.write(0xA0 | tagNum);
        } else {
            b.write(0xBF);
            List<Integer> parts = new ArrayList<>();
            int v = tagNum;
            parts.add(v & 0x7F);
            v >>= 7;
            while (v > 0) { parts.add((v & 0x7F) | 0x80); v >>= 7; }
            for (int i = parts.size() - 1; i >= 0; i--) b.write(parts.get(i));
        }
        byte[] lb = lenBytes(content.length);
        b.write(lb, 0, lb.length);
        b.write(content, 0, content.length);
        return b.toByteArray();
    }
    static byte[] derInt(int v) { return wrap(0x02, BigInteger.valueOf(v).toByteArray()); }
    static byte[] derEnum(int v) { return wrap(0x0A, BigInteger.valueOf(v).toByteArray()); }
    static byte[] derOct(byte[] d) { return wrap(0x04, d); }
    static byte[] derBool(boolean v) { return new byte[]{0x01, 0x01, (byte) (v ? 0xFF : 0x00)}; }

    static byte[] buildExt(boolean locked, int bootState) {
        byte[] rot = seq(derOct(new byte[32]), derBool(locked), derEnum(bootState), derOct(new byte[32]));
        byte[] tee = seq(ctx(1, wrap(0x31, derInt(2))), ctx(702, derInt(0)), ctx(704, rot), ctx(705, derInt(170000)));
        byte[] kd = seq(derInt(300), derEnum(1), derInt(300), derEnum(1), derOct("nezha_check".getBytes()), derOct(new byte[0]), seq(), tee);
        return derOct(kd);
    }

    public static void main(String[] args) {
        RootOfTrustInfo r1 = parseRootOfTrustFromExtension(buildExt(true, 0));
        if (r1 == null || !r1.parsed || !r1.deviceLocked || r1.verifiedBootState != 0) {
            throw new AssertionError("Expected LOCKED + VERIFIED(0)");
        }
        if (!"VERIFIED (0)".equals(formatVerifiedBootState(r1.verifiedBootState))) {
            throw new AssertionError("Bad format for 0");
        }

        RootOfTrustInfo r2 = parseRootOfTrustFromExtension(buildExt(false, 2));
        if (r2 == null || !r2.parsed || r2.deviceLocked || r2.verifiedBootState != 2) {
            throw new AssertionError("Expected UNLOCKED + UNVERIFIED(2)");
        }
        if (!"UNVERIFIED (2)".equals(formatVerifiedBootState(r2.verifiedBootState))) {
            throw new AssertionError("Bad format for 2");
        }

        RootOfTrustInfo r3 = parseRootOfTrustFromExtension(buildExt(false, 1));
        if (r3 == null || !r3.parsed || r3.deviceLocked || r3.verifiedBootState != 1) {
            throw new AssertionError("Expected UNLOCKED + SELF_SIGNED(1)");
        }
        if (!"SELF_SIGNED (1)".equals(formatVerifiedBootState(r3.verifiedBootState))) {
            throw new AssertionError("Bad format for 1");
        }

        RootOfTrustInfo r4 = parseRootOfTrustFromExtension(buildExt(true, 3));
        if (r4 == null || !r4.parsed || !r4.deviceLocked || r4.verifiedBootState != 3) {
            throw new AssertionError("Expected LOCKED + FAILED(3)");
        }
        if (!"FAILED (3)".equals(formatVerifiedBootState(r4.verifiedBootState))) {
            throw new AssertionError("Bad format for 3");
        }

        // Malformed / missing tag 704 safely returns null
        if (parseRootOfTrustFromExtension(null) != null) throw new AssertionError("null must return null");
        if (parseRootOfTrustFromExtension(new byte[]{0x04, 0x02, 0x30, 0x00}) != null) throw new AssertionError("short must return null");
        byte[] noRot = derOct(seq(derInt(300), derEnum(1), derInt(300), derEnum(1), derOct(new byte[4]), derOct(new byte[0]), seq(), seq(ctx(702, derInt(0)))));
        if (parseRootOfTrustFromExtension(noRot) != null) throw new AssertionError("missing 704 must return null");

        System.out.println("ROT_PARSER_OK");
    }
}
""",
        encoding="utf-8",
    )
    cls_dir = tmp_path / "cls"
    cls_dir.mkdir()
    subprocess.check_call(["javac", "-d", str(cls_dir), str(harness)])
    out = subprocess.check_output(["java", "-cp", str(cls_dir), "TestRotParser"], text=True)
    assert "ROT_PARSER_OK" in out


def test_end_to_end_consistency_audit_invariants(tmp_path: Path):
    import selinux_merge as sm

    # 1. Safe nezha_pixel_experience.xml exists, excludes static PIXEL_2017..2027_EXPERIENCE, and is deployed + labeled
    px_xml = REPO_ROOT / "config" / "nezha_pixel_experience.xml"
    assert px_xml.is_file(), "config/nezha_pixel_experience.xml missing"
    px_txt = px_xml.read_text(encoding="utf-8")
    assert "com.google.android.feature.GOOGLE_EXPERIENCE" in px_txt
    for yr in range(2017, 2028):
        assert f"PIXEL_{yr}_EXPERIENCE" not in px_txt, f"Safe pixel sysconfig must not statically declare PIXEL_{yr}_EXPERIENCE"
    assert any("nezha_pixel_experience" in c for c in sm.NEZHA_EXTRA_CONTEXTS)

    setup_txt = (REPO_ROOT / "scripts" / "setup_nezha_control.sh").read_text(encoding="utf-8")
    assert "nezha_pixel_experience.xml" in setup_txt
    assert "cmd_keybox_install()" in setup_txt
    assert "cmd_keybox_remove()" in setup_txt

    # 2. keep_tw.list (and local keep_custom.list) protect SecurityCenter, Joyose, MiSound/Dolby, and AICore
    keep_tw = {
        ln.split("#", 1)[0].strip()
        for ln in (REPO_ROOT / "config" / "keep_tw.list").read_text(encoding="utf-8").splitlines()
        if ln.strip() and not ln.strip().startswith("#")
    }
    for req in ("SecurityCenter", "com.miui.securitycenter", "Joyose", "com.xiaomi.joyose", "MiSound", "Dolby", "AICore", "com.google.android.aicore"):
        assert req in keep_tw, f"keep_tw.list missing {req}"

    keep_custom = REPO_ROOT / "config" / "keep_custom.list"
    if keep_custom.is_file():
        kc = {
            ln.split("#", 1)[0].strip()
            for ln in keep_custom.read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        }
        for req in ("SecurityCenter", "Joyose", "MiSound", "Dolby", "AICore", "com.google.android.aicore"):
            assert req in kc, f"keep_custom.list missing {req}"

    # 3. Zero orphan Activities across the whole app & ALL 17 TileServices appear in MainActivity pinning card
    app_src = REPO_ROOT / "app" / "src" / "com" / "nezha" / "control"
    all_java = list(app_src.rglob("*.java"))
    combined_src = {j.stem: j.read_text(encoding="utf-8") for j in all_java}

    for j in all_java:
        if "extends Activity" in combined_src[j.stem] and j.stem != "MainActivity":
            referenced = any(f"{j.stem}.class" in txt for name, txt in combined_src.items() if name != j.stem)
            assert referenced, f"Orphan Activity with no UI entry: {j.stem}"

    main_txt = combined_src["MainActivity"]
    all_tiles = sorted(j.stem for j in all_java if "extends TileService" in combined_src[j.stem])
    assert len(all_tiles) == 17, f"Expected 17 TileServices, got {len(all_tiles)}: {all_tiles}"
    for tile in all_tiles:
        assert f"{tile}.class" in main_txt, f"TileService missing from MainActivity pinning list: {tile}"

    # 4. SpoofManagerActivity quick-actions & IntegrityManagerActivity AICore/TargetList wiring
    sm_txt = combined_src["SpoofManagerActivity"]
    assert "Google 相簿雙模式" in sm_txt
    assert "Pixel 體驗一鍵套用" in sm_txt
    assert "applyPixelExperienceOneClick" in sm_txt

    im_txt = combined_src["IntegrityManagerActivity"]
    assert "TargetListActivity.class" in im_txt
    assert "AICore" in im_txt
    assert "setAiCoreOverrideEnabled" in im_txt



