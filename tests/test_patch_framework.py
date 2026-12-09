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
    ):
        assert symbol in raw, f"Missing expected symbol in nezha_hooks.dex: {symbol!r}"

    # Verify dexdump reports exactly 1 class_def (no SystemProperties stub leaked!)
    dexdump = Path("/opt/android-sdk/build-tools/35.0.0/dexdump")
    if dexdump.is_file():
        out = subprocess.check_output([str(dexdump), "-f", str(dex_path)], text=True)
        assert "class_defs_size     : 1" in out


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


def test_prebuilt_nezha_control_apk_and_privapp_xml():
    apk_path = REPO_ROOT / "extras" / "apks" / "NezhaControl.apk"
    xml_path = REPO_ROOT / "extras" / "permissions" / "privapp-permissions-nezha.xml"
    assert apk_path.is_file(), "extras/apks/NezhaControl.apk must be prebuilt"
    assert xml_path.is_file(), "privapp-permissions-nezha.xml must exist"

    xml_text = xml_path.read_text(encoding="utf-8")
    assert 'package="com.nezha.control"' in xml_text
    assert "android.permission.WRITE_SECURE_SETTINGS" in xml_text
    assert "android.permission.REBOOT" in xml_text

    aapt2 = Path("/opt/android-sdk/build-tools/35.0.0/aapt2")
    apksigner = Path("/opt/android-sdk/build-tools/35.0.0/apksigner")
    if aapt2.is_file():
        badging = subprocess.check_output([str(aapt2), "dump", "badging", str(apk_path)], text=True)
        assert "package: name='com.nezha.control'" in badging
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
        "/system_ext/priv-app(/.*)? u:object_r:system_file:s0\n",
        encoding="utf-8",
    )

    out_ctx = tmp_path / "merged_file_contexts"
    count, sources = sm.merge_file_contexts(tmp_path, "system", out_ctx)
    text = out_ctx.read_text(encoding="utf-8")
    assert len(sources) == 2
    assert count >= 5
    assert "/system/bin/init u:object_r:init_exec:s0" in text
    assert "/system/bin/vold u:object_r:vold_exec:s0" in text
    assert "/system_ext/priv-app/NezhaControl(/.*)? u:object_r:system_file:s0" in text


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
    dangerous_bl_parts = ("xbl", "abl", "uefi", "tz", "hyp", "keymaster", "keymint", "aop", "shrm")
    for fname in ("flash_rom.sh", "flash_rom.ps1"):
        text = (REPO_ROOT / fname).read_text(encoding="utf-8-sig")
        low = text.lower()
        for bad in forbidden_lock_cmds:
            assert bad not in low, f"Dangerous bootloader lock command '{bad}' found in {fname}!"
        # Ensure non-comment executable lines NEVER flash Qualcomm Fastboot/EDL bootloader partitions
        code_lines = [
            ln.lower()
            for ln in text.splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        code_body = "\n".join(code_lines)
        for bl_part in dangerous_bl_parts:
            assert f'"{bl_part}"' not in code_body and f" {bl_part} " not in code_body, (
                f"Dangerous Qualcomm bootloader partition '{bl_part}' must not be flashed in {fname}!"
            )
        assert "nezha" in text
        assert "unlocked" in low
        assert "SHA256SUMS.txt" in text
        assert "三清" in text
        assert "保留資料" in text
        assert "init_boot_stock.img" in text
        assert "set_active" in text


def test_windows_bat_safety_and_wsl_driver():
    wsl_driver = REPO_ROOT / "scripts" / "wsl_oneclick.sh"
    assert wsl_driver.is_file()
    subprocess.check_call(["bash", "-n", str(wsl_driver)])

    # All .bat launchers must be 100% pure ASCII + CRLF (completely immune to cmd.exe UTF-8 bugs)
    for fname in ("OneClick_Build_Nezha.bat", "flash_rom.bat", "install_ksu_modules.bat"):
        raw = (REPO_ROOT / fname).read_bytes()
        assert b"\r\n" in raw, f"{fname} must use CRLF line endings"
        assert all(b < 128 for b in raw), f"{fname} must be pure ASCII to prevent cmd.exe UTF-8 seek corruption"
        text = raw.decode("ascii")
        assert "powershell.exe" in text

    # All .ps1 drivers must have UTF-8 BOM + CRLF for flawless Windows PowerShell 5.1 CJK rendering
    for fname in ("scripts/OneClick_Build_Nezha.ps1", "flash_rom.ps1", "install_ksu_modules.ps1"):
        raw = (REPO_ROOT / fname).read_bytes()
        assert raw.startswith(b"\xef\xbb\xbf"), f"{fname} must include UTF-8 BOM for PowerShell 5.1"
        assert b"\r\n" in raw, f"{fname} must use CRLF line endings"





