#!/usr/bin/env python3
"""
Nezha ROM Kitchen - HyperOS 3/4 (Android 16) Framework & Services Patcher.

Patches:
  1. services.jar:
     - com/android/server/wm/WindowState.smali -> isSecureLocked()Z
       (unlock FLAG_SECURE via NezhaHooks.shouldBypassSecureFlag)
     - com/android/server/pm/* (PackageManagerServiceUtils / InstallPackageHelper / PreparePackageHelper):
       * checkDowngrade(...)V -> NezhaHooks.isAllowDowngrade()
       * verifySignatures(...)Z|V -> NezhaHooks.isDisableSigVerify()
       * compareSignatures*(...)I -> NezhaHooks.isAllowSigMismatch()
  2. framework.jar:
     - android/util/apk/ApkSignatureVerifier.smali:
       * getMinimumSignatureSchemeVersionForTargetSdk(I)I -> NezhaHooks.isDisableSigVerify()
       * verifySignatures / verifyV3AndBelowSignatures / verifyV3Scheme /
         verifyV2Scheme / verifyV1Scheme / verifyV4Signature (boolean verifyFull -> false)
     - android/content/pm/SigningDetails.smali:
       * checkCapability(...)Z, checkCapabilityRecover(...)Z,
         hasAncestorOrSelf(...)Z, signaturesMatchExactly(...)Z -> NezhaHooks.isAllowSigMismatch()
  3. Injects scripts/hooks/nezha_hooks.dex (com.nezha.hooks.NezhaHooks) into bootclasspath
     (framework.jar) without touching unrelated DEX files.
  4. Cleans stale ART oat/vdex/art precompiled caches so Android boots cleanly with patched bytecode.
"""

from __future__ import annotations

import argparse
import dataclasses
import logging
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

LOG = logging.getLogger("nezha.patch_framework")

HOOK_CLASS = "Lcom/nezha/hooks/NezhaHooks;"
SPOOF_CLASS = "Lcom/nezha/util/NezhaPropsUtils;"
HIDE_CLASS = "Lcom/nezha/util/NezhaHideUtils;"
SCENE_CLASS = "Lcom/nezha/util/NezhaSceneHook;"
UI_HOOK_CLASS = "Lcom/nezha/hooks/NezhaUiHook;"
MARKER_PREFIX = "# NEZHA_HOOK:"


@dataclasses.dataclass
class PatchResult:
    file_path: str
    patches_applied: List[str] = dataclasses.field(default_factory=list)
    already_patched: List[str] = dataclasses.field(default_factory=list)


@dataclasses.dataclass(frozen=True)
class HookRule:
    rule_id: str
    target_class: str
    candidate_jars: Tuple[str, ...]
    method_pattern: str
    return_type: str
    relocatable_on_overflow: bool
    fallback_policy: str
    skip_flag: Optional[str] = None
    dex_markers: Tuple[bytes, ...] = ()
    description: str = ""


# Single Source of Truth for every framework/services/miui-services hook rule.
# Shared by patch_framework.py (pre-filter, reporting) and diff_base_rom.py (base ROM diff).
HOOK_RULES: Tuple[HookRule, ...] = (
    HookRule(
        rule_id="framework.apk_sig_verifier",
        target_class="Landroid/util/apk/ApkSignatureVerifier;",
        candidate_jars=("framework",),
        method_pattern=r"^(getMinimumSignatureSchemeVersionForTargetSdk|verifySignatures|verifyV[1-4](?:AndBelow)?(?:Signatures|Scheme|Signature))$",
        return_type="I|Z|V|L",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Landroid/util/apk/ApkSignatureVerifier;",),
        description="Disable APK signature hash verification (persist.sys.nezha.disable_sig_verify)",
    ),
    HookRule(
        rule_id="framework.signing_details",
        target_class="Landroid/content/pm/SigningDetails;",
        candidate_jars=("framework",),
        method_pattern=r"^(checkCapability|checkCapabilityRecover|hasAncestorOrSelf|signaturesMatchExactly)$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Landroid/content/pm/SigningDetails;",),
        description="Allow signature mismatch install (persist.sys.nezha.allow_sig_mismatch)",
    ),
    HookRule(
        rule_id="framework.cross_window_blur",
        target_class="Landroid/view/CrossWindowBlurListeners;",
        candidate_jars=("framework",),
        method_pattern=r"^isCrossWindowBlurEnabled$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Landroid/view/CrossWindowBlurListeners;",),
        description="Force high-tier cross-window blur (persist.sys.nezha.force_high_blur)",
    ),
    HookRule(
        rule_id="framework.spoof_instrumentation",
        target_class="Landroid/app/Instrumentation;",
        candidate_jars=("framework",),
        method_pattern=r"^newApplication$",
        return_type="Landroid/app/Application;",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        skip_flag="skip_spoof",
        dex_markers=(b"Landroid/app/Instrumentation;",),
        description="Per-app Build prop spoofing on app launch (Settings.Secure nezha_spoof_config)",
    ),
    HookRule(
        rule_id="framework.spoof_package_manager",
        target_class="Landroid/app/ApplicationPackageManager;",
        candidate_jars=("framework",),
        method_pattern=r"^hasSystemFeature$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        skip_flag="skip_spoof",
        dex_markers=(b"Landroid/app/ApplicationPackageManager;",),
        description="Google Photos Pixel XL system feature override",
    ),
    HookRule(
        rule_id="services.window_state_secure",
        target_class="Lcom/android/server/wm/WindowState;",
        candidate_jars=("services",),
        method_pattern=r"^isSecureLocked$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Lcom/android/server/wm/WindowState;",),
        description="Unlock FLAG_SECURE screenshot restrictions (persist.sys.nezha.screenshot_mode)",
    ),
    HookRule(
        rule_id="services.pm_core_patches",
        target_class="Lcom/android/server/pm/PackageManagerServiceUtils;",
        candidate_jars=("services",),
        method_pattern=r"^(checkDowngrade|verifySignatures|compareSignatures.*)$",
        return_type="V|Z|I",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Lcom/android/server/pm/",),
        description="Allow downgrade, disable signature verify, allow signature mismatch",
    ),
    HookRule(
        rule_id="services.verifying_session",
        target_class="Lcom/android/server/pm/VerifyingSession;",
        candidate_jars=("services",),
        method_pattern=r"^isVerificationEnabled$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        skip_flag="skip_install_bypass",
        dex_markers=(b"VerifyingSession",),
        description="Bypass APK pre-install verification prompt (persist.sys.nezha.skip_install_scan)",
    ),
    HookRule(
        rule_id="services.apps_filter_hide",
        target_class="Lcom/android/server/pm/AppsFilterBase;",
        candidate_jars=("services",),
        method_pattern=r"^shouldFilterApplication$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        skip_flag="skip_app_hide",
        dex_markers=(b"Lcom/android/server/pm/AppsFilterBase;", b"shouldFilterApplication"),
        description="ROM-native hidden app visibility filter (NezhaHideUtils)",
    ),
    HookRule(
        rule_id="miui.freeform_limit",
        target_class="MiuiFreeForm*",
        candidate_jars=("services", "miui-services"),
        method_pattern=r"^getMaxMiuiFreeFormStackCount.*$",
        return_type="I",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow_and_emit_candidates",
        dex_markers=(b"getMaxMiuiFreeFormStackCount", b"FreeForm", b"Freeform", b"StackCount", b"MaxMiui"),
        description="Unlock HyperOS freeform simultaneous window cap (2 -> 8)",
    ),
    HookRule(
        rule_id="miui.pm_stub_scan_bypass",
        target_class="PackageManagerServiceStubImpl",
        candidate_jars=("miui-services",),
        method_pattern=r".*(install|verify|check|scan).*",
        return_type="Z|V|I",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow",
        skip_flag="skip_install_bypass",
        dex_markers=(b"PackageManagerServiceStubImpl",),
        description="Bypass HyperOS pre-install security scan trigger",
    ),
    HookRule(
        rule_id="services.scene_switch_hook",
        target_class="Lcom/android/server/wm/ActivityTaskManagerService;|Lcom/android/server/wm/ActivityTaskSupervisor;",
        candidate_jars=("services", "miui-services"),
        method_pattern=r"^(setLastResumedActivityUncheckLocked|setResumedActivityUncheckLocked|onTopResumedActivityChanged|setFocusedApp|updateTopResumedPackage)$",
        return_type="V",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_emit_candidates",
        skip_flag="skip_scene_hook",
        dex_markers=(
            b"Lcom/android/server/wm/ActivityTaskManagerService;",
            b"Lcom/android/server/wm/ActivityTaskSupervisor;",
            b"setLastResumedActivityUncheckLocked",
            b"setResumedActivityUncheckLocked",
            b"onTopResumedActivityChanged",
            b"ActivityTaskManagerServiceStub",
        ),
        description="Event-driven top-activity scene switch hook (NezhaSceneHook)",
    ),
    HookRule(
        rule_id="framework.countdown_timer",
        target_class="Landroid/os/CountDownTimer;",
        candidate_jars=("framework",),
        method_pattern=r"^<init>$",
        return_type="V",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        dex_markers=(b"Landroid/os/CountDownTimer;",),
        description="Shorten SecurityCenter 4s-15s warning countdown to 100ms (NezhaUiHook)",
    ),
    HookRule(
        rule_id="miui.refresh_rate_unthrottle",
        target_class="Lcom/miui/server/mirim/policy/RefreshRatePolicy;|Lcom/android/server/wm/MiuiRefreshRatePolicy;",
        candidate_jars=("miui-services",),
        method_pattern=r"^(applyThirdPartyFps|applyPowerKeeperFps|getSceneRefreshRate)$",
        return_type="V|F",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow",
        skip_flag="skip_perf_patches",
        dex_markers=(
            b"Lcom/miui/server/mirim/policy/RefreshRatePolicy;",
            b"Lcom/android/server/wm/MiuiRefreshRatePolicy;",
        ),
        description="Unthrottle silent MIUI refresh rate caps while keeping LTPO 1Hz and thermal limits (persist.sys.nezha.unlock_fps_throttle)",
    ),
    HookRule(
        rule_id="miui.smartpower_relax_kill",
        target_class="Lcom/android/server/am/MemoryStandardProcessControl;|Lcom/android/server/am/ProcessKillerIdler;",
        candidate_jars=("miui-services",),
        method_pattern=r"^(isEnable|onStartJob)$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow",
        skip_flag="skip_perf_patches",
        dex_markers=(
            b"Lcom/android/server/am/MemoryStandardProcessControl;",
            b"Lcom/android/server/am/ProcessKillerIdler;",
        ),
        description="Relax SmartPower idle/memory background process killing without touching LMKD or manual clear (persist.sys.nezha.relax_bg_kill)",
    ),
    HookRule(
        rule_id="miui.fast_auto_brightness",
        target_class="Lcom/android/server/display/AutomaticBrightnessControllerImpl;",
        candidate_jars=("miui-services",),
        method_pattern=r"^shouldUseFastRate$",
        return_type="Z",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow",
        skip_flag="skip_perf_patches",
        dex_markers=(b"Lcom/android/server/display/AutomaticBrightnessControllerImpl;",),
        description="Fast auto-brightness response while preserving dropAmbientLuxIfNeeded pocket rejection (persist.sys.nezha.fast_auto_brightness)",
    ),
    HookRule(
        rule_id="framework.aosp_touch_feel",
        target_class="Landroid/view/ViewConfiguration;",
        candidate_jars=("framework",),
        method_pattern=r"^(getScaledTouchSlop|getScrollFriction|getLongPressTimeout)$",
        return_type="I|F",
        relocatable_on_overflow=True,
        fallback_policy="warn_and_skip",
        skip_flag="skip_perf_patches",
        dex_markers=(b"Landroid/view/ViewConfiguration;",),
        description="Near-AOSP touch slop, scroll friction, and long-press responsiveness with zero extra drain (persist.sys.nezha.aosp_touch_feel)",
    ),
    HookRule(
        rule_id="miui.aosp_direct_launch",
        target_class="Lcom/miui/server/security/AppBehaviorService;|Lcom/miui/server/security/WakePathChecker;|Lmiui/security/WakePathChecker;",
        candidate_jars=("miui-services",),
        method_pattern=r"^(canRecordBehavior|recordAppBehavior|recordAppBehaviorAsync|recordWakePathCall)$",
        return_type="Z|V",
        relocatable_on_overflow=True,
        fallback_policy="skip_jar_on_overflow",
        skip_flag="skip_perf_patches",
        dex_markers=(
            b"Lcom/miui/server/security/AppBehaviorService;",
            b"Lcom/miui/server/security/WakePathChecker;",
            b"Lmiui/security/WakePathChecker;",
        ),
        description="Bypass redundant HyperOS launch telemetry/behavior recording on hot paths (persist.sys.nezha.aosp_direct_launch)",
    ),
)


def get_rules_for_target(
    target_kind: str,
    skip_spoof: bool = False,
    skip_install_bypass: bool = False,
    skip_app_hide: bool = False,
    skip_scene_hook: bool = False,
    skip_perf_patches: bool = False,
) -> List[HookRule]:
    skip_state = {
        "skip_spoof": skip_spoof,
        "skip_install_bypass": skip_install_bypass,
        "skip_app_hide": skip_app_hide,
        "skip_scene_hook": skip_scene_hook,
        "skip_perf_patches": skip_perf_patches,
    }
    return [
        rule
        for rule in HOOK_RULES
        if target_kind in rule.candidate_jars and not (rule.skip_flag and skip_state.get(rule.skip_flag, False))
    ]


METHOD_HEADER_RE = re.compile(
    r"^\.method\s+(?P<access>[^\n]*?)\s*(?P<name>[A-Za-z0-9_$<>-]+)\((?P<params>[^)]*)\)(?P<ret>\S+)\s*$"
)
LOCALS_RE = re.compile(r"^(\s*\.locals\s+)(\d+)(\s*)$")
REGISTERS_RE = re.compile(r"^(\s*\.registers\s+)(\d+)(\s*)$")


def parse_param_types(params_desc: str) -> List[str]:
    """Parse Dalvik method parameter descriptor into a list of individual type tokens."""
    tokens: List[str] = []
    i = 0
    n = len(params_desc)
    while i < n:
        start = i
        while i < n and params_desc[i] == "[":
            i += 1
        if i >= n:
            break
        ch = params_desc[i]
        if ch == "L":
            end = params_desc.find(";", i)
            if end < 0:
                break
            i = end + 1
        else:
            i += 1
        tokens.append(params_desc[start:i])
    return tokens


def compute_param_register_count(access_flags: str, params_desc: str) -> int:
    """Return total Dalvik parameter register slots (including 'this' for non-static methods)."""
    flags = set(access_flags.split())
    count = 0 if "static" in flags else 1
    for t in parse_param_types(params_desc):
        count += 2 if t in ("J", "D") else 1
    return count


def find_last_boolean_param_register(access_flags: str, params_desc: str) -> Optional[str]:
    """Find the pN register name of the last boolean ('Z') parameter in a method."""
    flags = set(access_flags.split())
    reg_idx = 0 if "static" in flags else 1
    last_bool_reg: Optional[int] = None
    for t in parse_param_types(params_desc):
        if t == "Z":
            last_bool_reg = reg_idx
        reg_idx += 2 if t in ("J", "D") else 1
    if last_bool_reg is None:
        return None
    return f"p{last_bool_reg}"


def _find_injection_index(method_lines: List[str]) -> Tuple[int, Optional[int], Optional[str]]:
    """
    Locate:
      - injection_idx: line index inside method_lines right after .locals/.registers,
        .param/.end param directives, .annotation/.end annotation blocks, .prologue,
        and leading .line directives — ALWAYS strictly before `.end method`.
      - reg_directive_idx: line index of .locals or .registers directive (if any).
      - reg_directive_kind: 'locals' or 'registers' or None.
    """
    reg_idx: Optional[int] = None
    reg_kind: Optional[str] = None

    i = 1  # skip .method line
    # Never advance onto or past the closing `.end method` line
    end_limit = len(method_lines) - 1
    ann_depth = 0

    while i < end_limit:
        stripped = method_lines[i].strip()
        if stripped == ".end method":
            break
        if ann_depth > 0:
            if stripped.startswith(".annotation "):
                ann_depth += 1
            elif stripped == ".end annotation":
                ann_depth -= 1
            i += 1
            continue

        if stripped == "" or stripped.startswith("#"):
            i += 1
            continue
        if LOCALS_RE.match(method_lines[i]):
            reg_idx = i
            reg_kind = "locals"
            i += 1
            continue
        if REGISTERS_RE.match(method_lines[i]):
            reg_idx = i
            reg_kind = "registers"
            i += 1
            continue
        if stripped.startswith(".param ") or stripped == ".end param":
            i += 1
            continue
        if stripped.startswith(".annotation "):
            ann_depth = 1
            i += 1
            continue
        if stripped == ".prologue" or stripped.startswith(".line "):
            i += 1
            continue
        break

    return i, reg_idx, reg_kind


def _ensure_min_locals(
    method_lines: List[str],
    reg_idx: Optional[int],
    reg_kind: Optional[str],
    access_flags: str,
    params_desc: str,
    min_locals: int,
) -> int:
    """Ensure method has at least `min_locals` local registers. Returns delta in line count."""
    if min_locals <= 0:
        return 0
    if reg_idx is not None and reg_kind == "locals":
        m = LOCALS_RE.match(method_lines[reg_idx])
        assert m is not None
        current = int(m.group(2))
        if current < min_locals:
            method_lines[reg_idx] = f"{m.group(1)}{min_locals}{m.group(3)}"
        return 0
    if reg_idx is not None and reg_kind == "registers":
        m = REGISTERS_RE.match(method_lines[reg_idx])
        assert m is not None
        current = int(m.group(2))
        needed = compute_param_register_count(access_flags, params_desc) + min_locals
        if current < needed:
            method_lines[reg_idx] = f"{m.group(1)}{needed}{m.group(3)}"
        return 0
    # No .locals or .registers line existed (rare abstract/synthetic check already filters abstract)
    method_lines.insert(1, f"    .locals {min_locals}")
    return 1


def inject_into_smali_methods(
    smali_text: str,
    matcher,
    snippet_builder,
    marker_tag: str,
    min_locals: int = 1,
) -> Tuple[str, List[str], List[str]]:
    """
    Scan a smali file for methods matching `matcher(name, params, ret, access)` and
    inject smali instructions generated by `snippet_builder(name, params, ret, access)`.

    Idempotent: skips methods already containing `# NEZHA_HOOK:<marker_tag>`.
    """
    lines = smali_text.splitlines()
    out_lines: List[str] = []
    applied: List[str] = []
    skipped: List[str] = []

    i = 0
    n = len(lines)
    while i < n:
        line = lines[i]
        m = METHOD_HEADER_RE.match(line)
        if not m:
            out_lines.append(line)
            i += 1
            continue

        # Collect entire method block up to .end method
        method_block = [line]
        i += 1
        while i < n:
            method_block.append(lines[i])
            if lines[i].strip() == ".end method":
                i += 1
                break
            i += 1

        access = m.group("access").strip()
        name = m.group("name")
        params = m.group("params")
        ret = m.group("ret")
        sig = f"{name}({params}){ret}"

        # Never patch abstract or native methods
        access_tokens = set(access.split())
        if "abstract" in access_tokens or "native" in access_tokens:
            out_lines.extend(method_block)
            continue

        if matcher(name, params, ret, access):
            marker = f"{MARKER_PREFIX}{marker_tag}"
            if any(marker in ml for ml in method_block):
                skipped.append(sig)
                out_lines.extend(method_block)
                continue

            snippet = snippet_builder(name, params, ret, access)
            if snippet:
                inj_idx, reg_idx, reg_kind = _find_injection_index(method_block)
                delta = _ensure_min_locals(
                    method_block, reg_idx, reg_kind, access, params, min_locals
                )
                inj_idx += delta
                injected_lines = [f"    {marker}"] + [f"    {s}" for s in snippet]
                method_block = method_block[:inj_idx] + injected_lines + method_block[inj_idx:]
                applied.append(sig)

        out_lines.extend(method_block)

    trailing_nl = "\n" if smali_text.endswith("\n") else ""
    return "\n".join(out_lines) + trailing_nl, applied, skipped


# ==============================================================================
# Individual Smali Patch Definitions
# ==============================================================================


def patch_window_state_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """Patch WindowState.isSecureLocked()Z to consult NezhaHooks.shouldBypassSecureFlag."""

    def matcher(name: str, params: str, ret: str, access: str) -> bool:
        return name == "isSecureLocked" and params == "" and ret == "Z"

    def builder(name: str, params: str, ret: str, access: str) -> List[str]:
        return [
            "invoke-virtual/range {p0 .. p0}, Lcom/android/server/wm/WindowState;->getOwningPackage()Ljava/lang/String;",
            "move-result-object v0",
            f"invoke-static {{v0}}, {HOOK_CLASS}->shouldBypassSecureFlag(Ljava/lang/String;)Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_isSecureLocked",
            "const/4 v0, 0x0",
            "return v0",
            ":nezha_orig_isSecureLocked",
        ]

    return inject_into_smali_methods(
        smali_text, matcher, builder, marker_tag="isSecureLocked", min_locals=1
    )


def patch_pm_utils_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch PackageManagerServiceUtils / InstallPackageHelper / PreparePackageHelper:
      - checkDowngrade(...)V
      - verifySignatures(...)Z|V
      - compareSignatures*(...)I
    """
    all_applied: List[str] = []
    all_skipped: List[str] = []

    # 1. checkDowngrade
    smali_text, a1, s1 = inject_into_smali_methods(
        smali_text,
        matcher=lambda name, params, ret, access: name == "checkDowngrade" and ret == "V",
        snippet_builder=lambda name, params, ret, access: [
            f"invoke-static {{}}, {HOOK_CLASS}->isAllowDowngrade()Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_checkDowngrade",
            "return-void",
            ":nezha_orig_checkDowngrade",
        ],
        marker_tag="checkDowngrade",
        min_locals=1,
    )
    all_applied.extend(a1)
    all_skipped.extend(s1)

    # 2. verifySignatures
    def build_verify_sig(name: str, params: str, ret: str, access: str) -> List[str]:
        if ret == "Z":
            return [
                f"invoke-static {{}}, {HOOK_CLASS}->isDisableSigVerify()Z",
                "move-result v0",
                "if-eqz v0, :nezha_orig_verifySignatures",
                "const/4 v0, 0x0",
                "return v0",
                ":nezha_orig_verifySignatures",
            ]
        return [
            f"invoke-static {{}}, {HOOK_CLASS}->isDisableSigVerify()Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_verifySignatures",
            "return-void",
            ":nezha_orig_verifySignatures",
        ]

    smali_text, a2, s2 = inject_into_smali_methods(
        smali_text,
        matcher=lambda name, params, ret, access: name == "verifySignatures" and ret in ("Z", "V"),
        snippet_builder=build_verify_sig,
        marker_tag="verifySignatures",
        min_locals=1,
    )
    all_applied.extend(a2)
    all_skipped.extend(s2)

    # 3. compareSignatures / compareSignaturesCompat / compareSignaturesRecover
    smali_text, a3, s3 = inject_into_smali_methods(
        smali_text,
        matcher=lambda name, params, ret, access: name in (
            "compareSignatures",
            "compareSignaturesCompat",
            "compareSignaturesRecover",
        )
        and ret == "I",
        snippet_builder=lambda name, params, ret, access: [
            f"invoke-static {{}}, {HOOK_CLASS}->isAllowSigMismatch()Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_compareSignatures",
            "const/4 v0, 0x0",
            "return v0",
            ":nezha_orig_compareSignatures",
        ],
        marker_tag="compareSignatures",
        min_locals=1,
    )
    all_applied.extend(a3)
    all_skipped.extend(s3)

    return smali_text, all_applied, all_skipped


def patch_apk_signature_verifier_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch android/util/apk/ApkSignatureVerifier.smali:
      - getMinimumSignatureSchemeVersionForTargetSdk(I)I -> returns 1 (JAR/v1) when enabled
      - verifySignatures / verifyV3AndBelowSignatures / verifyV3Scheme /
        verifyV2Scheme / verifyV1Scheme / verifyV4Signature -> forces verifyFull=false when enabled
    """
    all_applied: List[str] = []
    all_skipped: List[str] = []

    # 1. getMinimumSignatureSchemeVersionForTargetSdk(I)I
    smali_text, a1, s1 = inject_into_smali_methods(
        smali_text,
        matcher=lambda name, params, ret, access: (
            name == "getMinimumSignatureSchemeVersionForTargetSdk" and params == "I" and ret == "I"
        ),
        snippet_builder=lambda name, params, ret, access: [
            f"invoke-static {{}}, {HOOK_CLASS}->isDisableSigVerify()Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_minSigScheme",
            "const/4 v0, 0x1",
            "return v0",
            ":nezha_orig_minSigScheme",
        ],
        marker_tag="getMinSigScheme",
        min_locals=1,
    )
    all_applied.extend(a1)
    all_skipped.extend(s1)

    # 2. Methods taking boolean verifyFull parameter
    verify_methods = {
        "verifySignatures",
        "verifyV3AndBelowSignatures",
        "verifyV3Scheme",
        "verifyV2Scheme",
        "verifyV1Scheme",
        "verifyV4Signature",
    }

    def match_verify_full(name: str, params: str, ret: str, access: str) -> bool:
        if name not in verify_methods:
            return False
        return find_last_boolean_param_register(access, params) is not None

    def build_verify_full(name: str, params: str, ret: str, access: str) -> List[str]:
        bool_reg = find_last_boolean_param_register(access, params)
        if not bool_reg:
            return []
        label = f":nezha_orig_{name}"
        return [
            f"invoke-static {{}}, {HOOK_CLASS}->isDisableSigVerify()Z",
            "move-result v0",
            f"if-eqz v0, {label}",
            f"const/16 {bool_reg}, 0x0",
            label,
        ]

    smali_text, a2, s2 = inject_into_smali_methods(
        smali_text,
        matcher=match_verify_full,
        snippet_builder=build_verify_full,
        marker_tag="apkSigVerifyFull",
        min_locals=1,
    )
    all_applied.extend(a2)
    all_skipped.extend(s2)

    return smali_text, all_applied, all_skipped


def patch_signing_details_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch android/content/pm/SigningDetails.smali:
      - checkCapability(...)Z
      - checkCapabilityRecover(...)Z
      - hasAncestorOrSelf(...)Z
      - signaturesMatchExactly(...)Z
    """
    target_methods = {
        "checkCapability",
        "checkCapabilityRecover",
        "hasAncestorOrSelf",
        "signaturesMatchExactly",
    }

    def matcher(name: str, params: str, ret: str, access: str) -> bool:
        return name in target_methods and ret == "Z"

    def builder(name: str, params: str, ret: str, access: str) -> List[str]:
        label = f":nezha_orig_{name}"
        return [
            f"invoke-static {{}}, {HOOK_CLASS}->isAllowSigMismatch()Z",
            "move-result v0",
            f"if-eqz v0, {label}",
            "const/4 v0, 0x1",
            "return v0",
            label,
        ]

    return inject_into_smali_methods(
        smali_text, matcher, builder, marker_tag="signingDetails", min_locals=1
    )


def patch_freeform_limit_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch HyperOS MiuiFreeForm* getMaxMiuiFreeFormStackCount* methods to allow up to 8
    simultaneous freeform windows when persist.sys.nezha.freeform_unlimited=1.
    """
    def matcher(name: str, params: str, ret: str, access: str) -> bool:
        return ret == "I" and name.startswith("getMaxMiuiFreeFormStackCount")

    def builder(name: str, params: str, ret: str, access: str) -> List[str]:
        label = f":nezha_orig_{name}"
        return [
            f"invoke-static {{}}, {HOOK_CLASS}->isUnlockFreeformLimit()Z",
            "move-result v0",
            f"if-eqz v0, {label}",
            "const/16 v0, 0x8",
            "return v0",
            label,
        ]

    return inject_into_smali_methods(
        smali_text, matcher, builder, marker_tag="freeformLimit", min_locals=1
    )


def patch_cross_window_blur_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch android/view/CrossWindowBlurListeners.smali -> isCrossWindowBlurEnabled()Z
    to keep real-time glass blur active when persist.sys.nezha.force_high_blur=1.
    """
    def matcher(name: str, params: str, ret: str, access: str) -> bool:
        return name == "isCrossWindowBlurEnabled" and params == "" and ret == "Z"

    def builder(name: str, params: str, ret: str, access: str) -> List[str]:
        return [
            f"invoke-static {{}}, {HOOK_CLASS}->isForceHighBlur()Z",
            "move-result v0",
            "if-eqz v0, :nezha_orig_highBlur",
            "const/4 v0, 0x1",
            "return v0",
            ":nezha_orig_highBlur",
        ]

    return inject_into_smali_methods(
        smali_text, matcher, builder, marker_tag="highBlur", min_locals=1
    )


# ==============================================================================
# ART Cache Cleanup
# ==============================================================================


def clean_art_caches(system_root: Path, clean_miui_services: bool = False) -> List[Path]:
    """
    Remove precompiled ART caches (odex/vdex/art/oat/prof/fsv_meta) for services.jar and
    framework.jar under system_root (and miui-services.jar ONLY when clean_miui_services=True)
    so Android regenerates them cleanly on first boot.
    """
    removed: List[Path] = []
    # Support passing either `<mount>/system` or `<mount>` containing `system/framework`
    candidates = [
        system_root / "framework",
        system_root / "system" / "framework",
    ]
    if clean_miui_services:
        candidates.append(system_root.parent / "system_ext" / "framework")
    framework_dirs = [p for p in candidates if p.is_dir()]
    if not framework_dirs:
        return removed

    target_patterns = [
        "oat/*/services.odex*",
        "oat/*/services.vdex*",
        "oat/*/services.art*",
        "oat/*/framework.odex*",
        "oat/*/framework.vdex*",
        "oat/*/framework.art*",
        "boot-framework.oat*",
        "boot-framework.vdex*",
        "boot-framework.art*",
        "*/boot-framework.oat*",
        "*/boot-framework.vdex*",
        "*/boot-framework.art*",
        "services.jar.prof*",
        "services.jar.bprof*",
        "services.jar.fsv_meta",
        "framework.jar.prof*",
        "framework.jar.bprof*",
        "framework.jar.fsv_meta",
    ]
    if clean_miui_services:
        target_patterns.extend([
            "oat/*/miui-services.odex*",
            "oat/*/miui-services.vdex*",
            "oat/*/miui-services.art*",
            "miui-services.jar.prof*",
            "miui-services.jar.bprof*",
            "miui-services.jar.fsv_meta",
        ])

    seen_removed = set()
    for fw_dir in framework_dirs:
        for pattern in target_patterns:
            for artifact in sorted(fw_dir.glob(pattern)):
                if artifact not in seen_removed and (artifact.is_file() or artifact.is_symlink()):
                    artifact.unlink()
                    seen_removed.add(artifact)
                    removed.append(artifact)
                    LOG.info("Removed stale ART/fs-verity cache: %s", artifact)

    return removed


# ==============================================================================
# JAR / Multi-DEX Pipeline
# ==============================================================================


def _run_cmd(cmd: Sequence[str]) -> Tuple[str, str]:
    LOG.debug("Executing: %s", " ".join(cmd))
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        raise RuntimeError(
            f"Command failed ({proc.returncode}): {' '.join(cmd)}\n"
            f"STDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
        )
    return proc.stdout, proc.stderr


def _dex_sort_key(name: str) -> int:
    if name == "classes.dex":
        return 1
    m = re.match(r"^classes(\d+)\.dex$", name)
    return int(m.group(1)) if m else 9999


def _next_dex_name(existing_dexes: Sequence[str]) -> str:
    if not existing_dexes:
        return "classes.dex"
    max_num = max(_dex_sort_key(name) for name in existing_dexes)
    return f"classes{max_num + 1}.dex"


def _patch_smali_methods(smali_text: str, transform) -> str:
    """Iterate over `.method ... .end method` blocks and apply `transform(header_match, block_lines)`."""
    lines = smali_text.splitlines()
    out_lines: List[str] = []
    i = 0
    n = len(lines)
    while i < n:
        line = lines[i]
        m = METHOD_HEADER_RE.match(line)
        if not m:
            out_lines.append(line)
            i += 1
            continue
        block = [line]
        i += 1
        while i < n:
            block.append(lines[i])
            if lines[i].strip() == ".end method":
                i += 1
                break
            i += 1
        out_lines.extend(transform(m, block))
    return "\n".join(out_lines) + ("\n" if smali_text.endswith("\n") else "")


def _find_context_param_register(access_flags: str, params_desc: str) -> Optional[str]:
    """Find the pN register name of the first android.content.Context parameter."""
    flags = set(access_flags.split())
    reg_idx = 0 if "static" in flags else 1
    for t in parse_param_types(params_desc):
        if t == "Landroid/content/Context;":
            return f"p{reg_idx}"
        reg_idx += 2 if t in ("J", "D") else 1
    return None


def patch_instrumentation_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch android.app.Instrumentation.newApplication(...) to invoke
    NezhaPropsUtils.setProps(Context) right before returning the Application instance.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaPropsUtils.setProps"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        if m.group("name") != "newApplication":
            return method_lines
        if m.group("ret") != "Landroid/app/Application;":
            return method_lines
        ctx_reg = _find_context_param_register(m.group("access"), m.group("params"))
        if ctx_reg is None:
            return method_lines

        sig = f"newApplication({m.group('params')}){m.group('ret')}"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        new_lines: List[str] = []
        injected = False
        for ln in method_lines:
            if re.match(r"^\s*return-object\s+\S+", ln):
                new_lines.append(f"    {marker}")
                new_lines.append(
                    f"    invoke-static {{{ctx_reg}}}, {SPOOF_CLASS}->setProps(Landroid/content/Context;)V"
                )
                injected = True
            new_lines.append(ln)

        if injected:
            applied.append(sig)
            return new_lines
        return method_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_application_package_manager_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch android.app.ApplicationPackageManager.hasSystemFeature(String[, int])Z to query
    NezhaPropsUtils.checkSystemFeatureOverride(String)I for Google Photos Pixel XL spoofing.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaPropsUtils.checkSystemFeatureOverride"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        if m.group("name") != "hasSystemFeature" or m.group("ret") != "Z":
            return method_lines
        params = m.group("params")
        if params not in ("Ljava/lang/String;I", "Ljava/lang/String;"):
            return method_lines

        sig = f"hasSystemFeature({params})Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        name_reg = "p0" if "static" in flags else "p1"

        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params, 1)
        inj_idx += delta

        snippet = [
            f"    {marker}",
            f"    invoke-static {{{name_reg}}}, {SPOOF_CLASS}->checkSystemFeatureOverride(Ljava/lang/String;)I",
            "    move-result v0",
            "    if-ltz v0, :nezha_feat_orig",
            "    return v0",
            "    :nezha_feat_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped



def patch_verifying_session_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch com.android.server.pm.VerifyingSession.isVerificationEnabled()Z so that when
    NezhaHooks.isSkipInstallScan() is true, APK install verification prompts are skipped cleanly.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.isSkipInstallScan"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        if m.group("name") != "isVerificationEnabled" or m.group("ret") != "Z":
            return method_lines

        sig = f"isVerificationEnabled({m.group('params')})Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines

        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), m.group("params"), 1)
        inj_idx += delta

        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isSkipInstallScan()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_verif_orig",
            "    const/4 v0, 0x0",
            "    return v0",
            "    :nezha_verif_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_miui_pm_stub_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch Xiaomi PackageManagerServiceStubImpl pre-install security scan trigger methods
    (boolean methods matching isNeedCheck* / shouldVerify* / isInstall*Verify*) guarded
    by NezhaHooks.isSkipInstallScan(). Safe no-op if signatures are absent on a given build.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.isSkipInstallScan(miui)"
    target_re = re.compile(r"^(?:isNeedCheck|shouldVerify|isInstall.*Verify|checkApk.*Verify)")

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        name = m.group("name")
        if m.group("ret") != "Z" or not target_re.match(name):
            return method_lines

        sig = f"{name}({m.group('params')})Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines

        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), m.group("params"), 1)
        inj_idx += delta

        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isSkipInstallScan()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_miui_scan_orig",
            "    const/4 v0, 0x0",
            "    return v0",
            "    :nezha_miui_scan_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_apps_filter_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Patch com.android.server.pm.AppsFilterBase.shouldFilterApplication(...)Z so that
    NezhaHideUtils.shouldFilterApplication(callingUid, callingSetting, targetPkgSetting, userId)
    can filter hidden third-party packages cleanly while preserving system core & self visibility.

    Supports both:
      - 5-arg AOSP 13-17 signature: (PackageDataSnapshot, int callingUid, Object callingSetting, PackageStateInternal, int userId)Z
      - 4-arg variant:               (int callingUid, Object callingSetting, PackageStateInternal, int userId)Z
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHideUtils.shouldFilterApplication"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        if m.group("name") != "shouldFilterApplication" or m.group("ret") != "Z":
            return method_lines

        flags = set(m.group("access").split())
        if "static" in flags or "abstract" in flags or "native" in flags:
            return method_lines

        params_desc = m.group("params")
        sig = f"shouldFilterApplication({params_desc})Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        param_types = parse_param_types(params_desc)
        if (
            len(param_types) == 5
            and param_types[0].startswith("L")
            and param_types[1] == "I"
            and param_types[2].startswith("L")
            and param_types[3].startswith("L")
            and param_types[4] == "I"
        ):
            r_uid, r_caller, r_target, r_user = "p2", "p3", "p4", "p5"
        elif (
            len(param_types) == 4
            and param_types[0] == "I"
            and param_types[1].startswith("L")
            and param_types[2].startswith("L")
            and param_types[3] == "I"
        ):
            r_uid, r_caller, r_target, r_user = "p1", "p2", "p3", "p4"
        else:
            return method_lines

        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params_desc, 4)
        inj_idx += delta

        snippet = [
            f"    {marker}",
            f"    move/from16 v0, {r_uid}",
            f"    move-object/from16 v1, {r_caller}",
            f"    move-object/from16 v2, {r_target}",
            f"    move/from16 v3, {r_user}",
            f"    invoke-static {{v0, v1, v2, v3}}, {HIDE_CLASS}->shouldFilterApplication(ILjava/lang/Object;Ljava/lang/Object;I)Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_hide_orig",
            "    const/4 v0, 0x1",
            "    return v0",
            "    :nezha_hide_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


FREEFORM_CANDIDATE_KEYWORDS = ("FreeForm", "Freeform", "StackCount", "MaxMiui")
FREEFORM_CANDIDATE_BYTES = tuple(kw.encode("ascii") for kw in FREEFORM_CANDIDATE_KEYWORDS)
MAX_FREEFORM_CANDIDATES = 10


def _collect_freeform_candidates_from_text(
    smali_path: Path,
    smali_dir: Path,
    text: str,
    candidates_out: List[str],
    max_candidates: int = MAX_FREEFORM_CANDIDATES,
    jar_label: Optional[str] = None,
) -> None:
    if len(candidates_out) >= max_candidates:
        return
    stem = smali_path.stem
    stem_hit = any(kw in stem for kw in FREEFORM_CANDIDATE_KEYWORDS)
    if not stem_hit and not any(kw in text for kw in FREEFORM_CANDIDATE_KEYWORDS):
        return
    rel_cls = smali_path.relative_to(smali_dir).with_suffix("").as_posix()
    prefix = f"[{jar_label}] " if jar_label else ""
    for raw_line in text.splitlines():
        m = METHOD_HEADER_RE.match(raw_line)
        if not m:
            continue
        access_tokens = set(m.group("access").split())
        if "abstract" in access_tokens or "native" in access_tokens:
            continue
        ret = m.group("ret")
        name = m.group("name")
        if ret != "I":
            continue
        if not (stem_hit or any(kw in name for kw in FREEFORM_CANDIDATE_KEYWORDS)):
            continue
        cand = f"{prefix}{rel_cls}.{name}({m.group('params')}){ret}"
        if cand not in candidates_out:
            candidates_out.append(cand)
            if len(candidates_out) >= max_candidates:
                return


def _patch_freeform_in_smali_dir(
    smali_dir: Path,
    results: List[PatchResult],
    candidates_out: Optional[List[str]] = None,
    max_candidates: int = MAX_FREEFORM_CANDIDATES,
    jar_label: Optional[str] = None,
) -> bool:
    """
    Scan smali_dir for HyperOS MiuiFreeForm* getMaxMiuiFreeFormStackCount* methods
    returning int ('I'). Never blind-patches unknown signatures; when candidates_out
    is provided, records up to max_candidates diagnostic int-returning candidates.
    """
    hit_any = False
    for smali_path in sorted(smali_dir.rglob("*.smali")):
        text = smali_path.read_text(encoding="utf-8")
        if "getMaxMiuiFreeFormStackCount" in text:
            patched, applied, skipped = patch_freeform_limit_smali(text)
            if applied:
                smali_path.write_text(patched, encoding="utf-8")
                text = patched
            if applied or skipped:
                results.append(PatchResult(str(smali_path), applied, skipped))
                hit_any = True
                continue
        if candidates_out is not None and len(candidates_out) < max_candidates:
            _collect_freeform_candidates_from_text(
                smali_path,
                smali_dir,
                text,
                candidates_out,
                max_candidates=max_candidates,
                jar_label=jar_label,
            )
    return hit_any


SCENE_TARGET_METHODS = (
    "setLastResumedActivityUncheckLocked",
    "setResumedActivityUncheckLocked",
    "onTopResumedActivityChanged",
    "updateTopResumedPackage",
    "setFocusedApp",
)
SCENE_CANDIDATE_KEYWORDS = ("TopResumed", "ResumedActivity", "FocusedApp", "FocusedActivity")
MAX_SCENE_CANDIDATES = 10


def patch_scene_switch_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Safely hook top-resumed activity transitions in services.jar / miui-services.jar
    to notify NezhaSceneHook without holding any lock or blocking.

    Matches ONLY explicit void-returning methods taking an ActivityRecord or String
    package parameter as p1. Never blind-guesses ambiguous signatures.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker_obj = f"{MARKER_PREFIX} NezhaSceneHook.onTopResumedActivityChanged"
    marker_str = f"{MARKER_PREFIX} NezhaSceneHook.onTopResumedPackageChanged"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        name = m.group("name")
        if name not in SCENE_TARGET_METHODS or m.group("ret") != "V":
            return method_lines
        flags = set(m.group("access").split())
        if "static" in flags or "abstract" in flags or "native" in flags:
            return method_lines
        params_desc = m.group("params")
        param_types = parse_param_types(params_desc)
        if not param_types:
            return method_lines

        first_param = param_types[0]
        is_activity_rec = first_param.endswith("/ActivityRecord;")
        is_pkg_str = first_param == "Ljava/lang/String;"
        if not (is_activity_rec or is_pkg_str):
            return method_lines

        sig = f"{name}({params_desc})V"
        marker = marker_obj if is_activity_rec else marker_str
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines

        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        target_call = (
            f"{SCENE_CLASS}->onTopResumedActivityChanged(Ljava/lang/Object;)V"
            if is_activity_rec
            else f"{SCENE_CLASS}->onTopResumedPackageChanged(Ljava/lang/String;)V"
        )
        snippet = [
            f"    {marker}",
            "    invoke-static/range {p1 .. p1}, " + target_call,
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def _collect_scene_candidates_from_text(
    smali_path: Path,
    smali_dir: Path,
    text: str,
    candidates_out: List[str],
    max_candidates: int = MAX_SCENE_CANDIDATES,
    jar_label: Optional[str] = None,
) -> None:
    if len(candidates_out) >= max_candidates:
        return
    if not any(kw in text for kw in SCENE_CANDIDATE_KEYWORDS):
        return
    rel_cls = smali_path.relative_to(smali_dir).with_suffix("").as_posix()
    prefix = f"[{jar_label}] " if jar_label else ""
    for raw_line in text.splitlines():
        m = METHOD_HEADER_RE.match(raw_line)
        if not m:
            continue
        access_tokens = set(m.group("access").split())
        if "abstract" in access_tokens or "native" in access_tokens:
            continue
        name = m.group("name")
        if m.group("ret") != "V":
            continue
        if not any(kw in name for kw in SCENE_CANDIDATE_KEYWORDS):
            continue
        cand = f"{prefix}{rel_cls}.{name}({m.group('params')})V"
        if cand not in candidates_out:
            candidates_out.append(cand)
            if len(candidates_out) >= max_candidates:
                return


def _patch_scene_in_smali_dir(
    smali_dir: Path,
    results: List[PatchResult],
    candidates_out: Optional[List[str]] = None,
    max_candidates: int = MAX_SCENE_CANDIDATES,
    jar_label: Optional[str] = None,
) -> bool:
    hit_any = False
    for smali_path in sorted(smali_dir.rglob("*.smali")):
        if not any(tok in smali_path.name for tok in ("ActivityTaskSupervisor", "ActivityTaskManagerService", "RootWindowContainer")):
            continue
        text = smali_path.read_text(encoding="utf-8")
        if any(name in text for name in SCENE_TARGET_METHODS):
            patched, applied, skipped = patch_scene_switch_smali(text)
            if applied:
                smali_path.write_text(patched, encoding="utf-8")
                text = patched
            if applied or skipped:
                results.append(PatchResult(str(smali_path), applied, skipped))
                hit_any = True
                continue
        if candidates_out is not None and len(candidates_out) < max_candidates:
            _collect_scene_candidates_from_text(
                smali_path,
                smali_dir,
                text,
                candidates_out,
                max_candidates=max_candidates,
                jar_label=jar_label,
            )
    return hit_any


def patch_countdown_timer_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Hook `android/os/CountDownTimer.<init>(JJ)V` to shorten SecurityCenter's
    4s-15s warning countdown to 100ms via NezhaUiHook.maybeShortenWarningCountdown(J)J.
    Uses invoke-static/range so high registers never fail assembly.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaUiHook.maybeShortenWarningCountdown"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        if m.group("name") != "<init>" or m.group("params") != "JJ" or m.group("ret") != "V":
            return method_lines
        flags = set(m.group("access").split())
        if "static" in flags or "abstract" in flags or "native" in flags:
            return method_lines
        sig = "<init>(JJ)V"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, _reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines
        new_lines = list(method_lines)
        snippet = [
            f"    {marker}",
            "    invoke-static/range {p1 .. p2}, "
            f"{UI_HOOK_CLASS}->maybeShortenWarningCountdown(J)J",
            "    move-result-wide p1",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_miui_refresh_rate_policy_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #16 (part 1): Patch com/miui/server/mirim/policy/RefreshRatePolicy:
      - applyThirdPartyFps(Ljava/lang/String;I)V:
          When isUnlockFpsThrottleEnabled() && p2 > 0, return-void (allow p2 <= 0 to clear limits).
      - applyPowerKeeperFps(I)V:
          When isUnlockFpsThrottleEnabled() && 0 < p1 < 120, return-void (allow 0 reset and >= 120).
    Never touches handleDownRefreshRate or Thermal methods.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker_tp = f"{MARKER_PREFIX} NezhaHooks.unlockThirdPartyFps"
    marker_pk = f"{MARKER_PREFIX} NezhaHooks.unlockPowerKeeperFps"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        name = m.group("name")
        params_desc = m.group("params")
        ret = m.group("ret")
        flags = set(m.group("access").split())
        if "static" in flags or "abstract" in flags or "native" in flags or ret != "V":
            return method_lines

        if name == "applyThirdPartyFps" and params_desc == "Ljava/lang/String;I":
            sig = "applyThirdPartyFps(Ljava/lang/String;I)V"
            if any(marker_tp in ln for ln in method_lines):
                skipped.append(sig)
                return method_lines
            inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
            if reg_idx is None:
                return method_lines
            new_lines = list(method_lines)
            delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params_desc, 1)
            inj_idx += delta
            snippet = [
                f"    {marker_tp}",
                "    move/from16 v0, p2",
                "    if-gtz v0, :nezha_tp_fps_check",
                "    goto :nezha_tp_fps_orig",
                "    :nezha_tp_fps_check",
                f"    invoke-static {{}}, {HOOK_CLASS}->isUnlockFpsThrottleEnabled()Z",
                "    move-result v0",
                "    if-eqz v0, :nezha_tp_fps_orig",
                "    return-void",
                "    :nezha_tp_fps_orig",
            ]
            new_lines[inj_idx:inj_idx] = snippet
            applied.append(sig)
            return new_lines

        if name == "applyPowerKeeperFps" and params_desc == "I":
            sig = "applyPowerKeeperFps(I)V"
            if any(marker_pk in ln for ln in method_lines):
                skipped.append(sig)
                return method_lines
            inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
            if reg_idx is None:
                return method_lines
            new_lines = list(method_lines)
            delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params_desc, 2)
            inj_idx += delta
            snippet = [
                f"    {marker_pk}",
                "    move/from16 v0, p1",
                "    if-lez v0, :nezha_pk_fps_orig",
                "    const/16 v1, 0x78",
                "    if-ge v0, v1, :nezha_pk_fps_orig",
                f"    invoke-static {{}}, {HOOK_CLASS}->isUnlockFpsThrottleEnabled()Z",
                "    move-result v0",
                "    if-eqz v0, :nezha_pk_fps_orig",
                "    return-void",
                "    :nezha_pk_fps_orig",
            ]
            new_lines[inj_idx:inj_idx] = snippet
            applied.append(sig)
            return new_lines

        return method_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_miui_wm_refresh_rate_policy_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #16 (part 2): Patch com/android/server/wm/MiuiRefreshRatePolicy:
      - getSceneRefreshRate(Lcom/android/server/wm/WindowState;)F:
          When isUnlockFpsThrottleEnabled(), return -1.0f (0xbf800000 / -0x40800000).
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.unlockSceneRefreshRate"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        name = m.group("name")
        params_desc = m.group("params")
        ret = m.group("ret")
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        if name != "getSceneRefreshRate" or params_desc != "Lcom/android/server/wm/WindowState;" or ret != "F":
            return method_lines

        sig = "getSceneRefreshRate(Lcom/android/server/wm/WindowState;)F"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params_desc, 1)
        inj_idx += delta
        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isUnlockFpsThrottleEnabled()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_scene_fps_orig",
            "    const/high16 v0, -0x40800000    # -1.0f",
            "    return v0",
            "    :nezha_scene_fps_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_memory_standard_process_control_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #17 (part 1): Patch com/android/server/am/MemoryStandardProcessControl.isEnable()Z
    to return false when NezhaHooks.isRelaxBgKillEnabled() is true.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.relaxMemoryStandardProcessControl"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        if m.group("name") != "isEnable" or m.group("params") != "" or m.group("ret") != "Z":
            return method_lines

        sig = "isEnable()Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), "", 1)
        inj_idx += delta
        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isRelaxBgKillEnabled()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_mspc_orig",
            "    const/4 v0, 0x0",
            "    return v0",
            "    :nezha_mspc_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_process_killer_idler_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #17 (part 2): Patch com/android/server/am/ProcessKillerIdler.onStartJob(JobParameters)Z
    to return false when NezhaHooks.isRelaxBgKillEnabled() is true.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.relaxProcessKillerIdler"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        if (
            m.group("name") != "onStartJob"
            or m.group("params") != "Landroid/app/job/JobParameters;"
            or m.group("ret") != "Z"
        ):
            return method_lines

        sig = "onStartJob(Landroid/app/job/JobParameters;)Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), m.group("params"), 1)
        inj_idx += delta
        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isRelaxBgKillEnabled()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_pki_orig",
            "    const/4 v0, 0x0",
            "    return v0",
            "    :nezha_pki_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_auto_brightness_fast_rate_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #18: Patch com/android/server/display/AutomaticBrightnessControllerImpl.shouldUseFastRate(FFI)Z
    to return true when NezhaHooks.shouldUseFastAutoBrightness() is true.
    Preserves p0..p3 and uses local v0 via _ensure_min_locals.
    NEVER touches dropAmbientLuxIfNeeded() so pocket rejection remains intact.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.fastAutoBrightness"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        if (
            m.group("name") != "shouldUseFastRate"
            or m.group("params") != "FFI"
            or m.group("ret") != "Z"
        ):
            return method_lines

        sig = "shouldUseFastRate(FFI)Z"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), "FFI", 1)
        inj_idx += delta
        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->shouldUseFastAutoBrightness()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_fast_ab_orig",
            "    const/4 v0, 0x1",
            "    return v0",
            "    :nezha_fast_ab_orig",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_view_configuration_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #19: Patch standard AOSP android/view/ViewConfiguration.smali for crisp
    Pixel/AOSP touch & scroll physics with 0% extra battery drain:
      - getScaledTouchSlop()I -> passes return value through NezhaHooks.adjustTouchSlop(I)I
      - getScrollFriction()F  -> returns 0.0125f (0x3c4ccccd) when isAospTouchFeelEnabled()
      - getLongPressTimeout()I -> returns 320ms (0x140) when isAospTouchFeelEnabled()
    """
    applied: List[str] = []
    skipped: List[str] = []
    ret_int_re = re.compile(r"^(\s*)return\s+(v\d+)\s*$")

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        name = m.group("name")
        params = m.group("params")
        ret = m.group("ret")

        if name == "getScaledTouchSlop" and params == "" and ret == "I" and "static" not in flags:
            sig = "getScaledTouchSlop()I"
            marker = f"{MARKER_PREFIX} NezhaHooks.aospTouchSlop"
            if any(marker in ln for ln in method_lines):
                skipped.append(sig)
                return method_lines
            new_lines: List[str] = []
            patched_ret = False
            for ln in method_lines:
                rm = ret_int_re.match(ln)
                if rm:
                    indent, reg = rm.group(1), rm.group(2)
                    new_lines.extend([
                        f"{indent}{marker}",
                        f"{indent}invoke-static/range {{{reg} .. {reg}}}, {HOOK_CLASS}->adjustTouchSlop(I)I",
                        f"{indent}move-result {reg}",
                        ln,
                    ])
                    patched_ret = True
                else:
                    new_lines.append(ln)
            if patched_ret:
                applied.append(sig)
                return new_lines
            return method_lines

        if name == "getScrollFriction" and params == "" and ret == "F" and "static" in flags:
            sig = "getScrollFriction()F"
            marker = f"{MARKER_PREFIX} NezhaHooks.aospScrollFriction"
            if any(marker in ln for ln in method_lines):
                skipped.append(sig)
                return method_lines
            inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
            if reg_idx is None:
                return method_lines
            new_lines = list(method_lines)
            delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), "", 1)
            inj_idx += delta
            snippet = [
                f"    {marker}",
                f"    invoke-static {{}}, {HOOK_CLASS}->isAospTouchFeelEnabled()Z",
                "    move-result v0",
                "    if-eqz v0, :nezha_orig_scroll_friction",
                "    const v0, 0x3c4ccccd",
                "    return v0",
                "    :nezha_orig_scroll_friction",
            ]
            new_lines[inj_idx:inj_idx] = snippet
            applied.append(sig)
            return new_lines

        if name == "getLongPressTimeout" and params == "" and ret == "I" and "static" in flags:
            sig = "getLongPressTimeout()I"
            marker = f"{MARKER_PREFIX} NezhaHooks.aospLongPressTimeout"
            if any(marker in ln for ln in method_lines):
                skipped.append(sig)
                return method_lines
            inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
            if reg_idx is None:
                return method_lines
            new_lines = list(method_lines)
            delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), "", 1)
            inj_idx += delta
            snippet = [
                f"    {marker}",
                f"    invoke-static {{}}, {HOOK_CLASS}->isAospTouchFeelEnabled()Z",
                "    move-result v0",
                "    if-eqz v0, :nezha_orig_long_press",
                "    const/16 v0, 0x140",
                "    return v0",
                "    :nezha_orig_long_press",
            ]
            new_lines[inj_idx:inj_idx] = snippet
            applied.append(sig)
            return new_lines

        return method_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_app_behavior_service_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #20 (part 1): Patch com/miui/server/security/AppBehaviorService.smali to skip
    redundant synchronous app-launch behavior recording when isAospDirectLaunchEnabled() is true.
    Leaves Android AppOpsManager & PermissionController completely untouched.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.aospDirectLaunchBehavior"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        name = m.group("name")
        params = m.group("params")
        ret = m.group("ret")

        is_can_record = (name == "canRecordBehavior" and ret == "Z")
        is_record_void = (name in ("recordAppBehavior", "recordAppBehaviorAsync") and ret == "V")
        if not (is_can_record or is_record_void):
            return method_lines

        sig = f"{name}({params}){ret}"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params, 1)
        inj_idx += delta
        label = ":nezha_orig_app_behavior"
        if is_can_record:
            snippet = [
                f"    {marker}",
                f"    invoke-static {{}}, {HOOK_CLASS}->isAospDirectLaunchEnabled()Z",
                "    move-result v0",
                f"    if-eqz v0, {label}",
                "    const/4 v0, 0x0",
                "    return v0",
                f"    {label}",
            ]
        else:
            snippet = [
                f"    {marker}",
                f"    invoke-static {{}}, {HOOK_CLASS}->isAospDirectLaunchEnabled()Z",
                "    move-result v0",
                f"    if-eqz v0, {label}",
                "    return-void",
                f"    {label}",
            ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def patch_wake_path_checker_smali(smali_text: str) -> Tuple[str, List[str], List[str]]:
    """
    Rule #20 (part 2): Patch WakePathChecker.recordWakePathCall(...)V to skip redundant
    telemetry recording on every Activity/Service launch when isAospDirectLaunchEnabled() is true.
    Does NOT weaken background auto-start blocking.
    """
    applied: List[str] = []
    skipped: List[str] = []
    marker = f"{MARKER_PREFIX} NezhaHooks.aospDirectLaunchWakePath"

    def transform(m: re.Match, method_lines: List[str]) -> List[str]:
        flags = set(m.group("access").split())
        if "abstract" in flags or "native" in flags:
            return method_lines
        name = m.group("name")
        params = m.group("params")
        ret = m.group("ret")
        if name != "recordWakePathCall" or ret != "V":
            return method_lines

        sig = f"{name}({params})V"
        if any(marker in ln for ln in method_lines):
            skipped.append(sig)
            return method_lines
        inj_idx, reg_idx, reg_kind = _find_injection_index(method_lines)
        if reg_idx is None:
            return method_lines

        new_lines = list(method_lines)
        delta = _ensure_min_locals(new_lines, reg_idx, reg_kind, m.group("access"), params, 1)
        inj_idx += delta
        snippet = [
            f"    {marker}",
            f"    invoke-static {{}}, {HOOK_CLASS}->isAospDirectLaunchEnabled()Z",
            "    move-result v0",
            "    if-eqz v0, :nezha_orig_wakepath_rec",
            "    return-void",
            "    :nezha_orig_wakepath_rec",
        ]
        new_lines[inj_idx:inj_idx] = snippet
        applied.append(sig)
        return new_lines

    return _patch_smali_methods(smali_text, transform), applied, skipped


def _dex_may_contain_targets(
    dex_bytes: bytes,
    target_kind: str,
    skip_spoof: bool = False,
    skip_install_bypass: bool = False,
    skip_app_hide: bool = False,
    skip_scene_hook: bool = False,
    skip_perf_patches: bool = False,
) -> bool:
    """Fast raw-byte pre-filter derived directly from HOOK_RULES Single Source of Truth."""
    rules = get_rules_for_target(
        target_kind,
        skip_spoof=skip_spoof,
        skip_install_bypass=skip_install_bypass,
        skip_app_hide=skip_app_hide,
        skip_scene_hook=skip_scene_hook,
        skip_perf_patches=skip_perf_patches,
    )
    if not rules:
        return target_kind not in ("framework", "services", "miui-services")
    return any(marker in dex_bytes for rule in rules for marker in rule.dex_markers)


def _apply_smali_dir_patches(
    smali_dir: Path,
    target_kind: str,
    skip_spoof: bool = False,
    skip_install_bypass: bool = False,
    skip_app_hide: bool = False,
    skip_scene_hook: bool = False,
    skip_perf_patches: bool = False,
    freeform_candidates_out: Optional[List[str]] = None,
    scene_candidates_out: Optional[List[str]] = None,
    jar_label: Optional[str] = None,
) -> List[PatchResult]:
    """Apply all relevant patches for target_kind ('services', 'miui-services', or 'framework') inside smali_dir."""
    results: List[PatchResult] = []
    effective_label = jar_label or target_kind

    if target_kind == "services":
        # 1. WindowState.smali
        ws_path = smali_dir / "com/android/server/wm/WindowState.smali"
        if ws_path.is_file():
            orig = ws_path.read_text(encoding="utf-8")
            patched, applied, skipped = patch_window_state_smali(orig)
            if applied:
                ws_path.write_text(patched, encoding="utf-8")
            if applied or skipped:
                results.append(PatchResult(str(ws_path), applied, skipped))

        # 2. HyperOS Freeform simultaneous window limit unlock + candidate diagnostics
        _patch_freeform_in_smali_dir(
            smali_dir,
            results,
            candidates_out=freeform_candidates_out,
            jar_label=effective_label,
        )

        # 3. PackageManagerServiceUtils / InstallPackageHelper / PreparePackageHelper / VerifyingSession / AppsFilter
        pm_dir = smali_dir / "com/android/server/pm"
        if pm_dir.is_dir():
            for pm_smali in sorted(pm_dir.rglob("*.smali")):
                text = pm_smali.read_text(encoding="utf-8")
                if any(kw in text for kw in ("checkDowngrade", "verifySignatures", "compareSignatures")):
                    patched, applied, skipped = patch_pm_utils_smali(text)
                    if applied:
                        pm_smali.write_text(patched, encoding="utf-8")
                        text = patched
                    if applied or skipped:
                        results.append(PatchResult(str(pm_smali), applied, skipped))

                if (not skip_install_bypass) and "isVerificationEnabled" in text and "VerifyingSession" in pm_smali.name:
                    patched, applied, skipped = patch_verifying_session_smali(text)
                    if applied:
                        pm_smali.write_text(patched, encoding="utf-8")
                        text = patched
                    if applied or skipped:
                        results.append(PatchResult(str(pm_smali), applied, skipped))

            if not skip_app_hide:
                apps_filter_hit = False
                af_base = pm_dir / "AppsFilterBase.smali"
                af_candidates: List[Path] = []
                if af_base.is_file():
                    af_candidates.append(af_base)
                for cand in sorted(pm_dir.rglob("*AppsFilter*.smali")):
                    if cand != af_base:
                        af_candidates.append(cand)
                for af_smali in af_candidates:
                    text = af_smali.read_text(encoding="utf-8")
                    if "shouldFilterApplication" not in text:
                        continue
                    patched, applied, skipped = patch_apps_filter_smali(text)
                    if applied:
                        af_smali.write_text(patched, encoding="utf-8")
                    if applied or skipped:
                        results.append(PatchResult(str(af_smali), applied, skipped))
                        apps_filter_hit = True
                        break
                if not apps_filter_hit and (pm_dir / "AppsFilterBase.smali").is_file():
                    LOG.warning(
                        "services.jar: AppsFilterBase.smali found without matching shouldFilterApplication signature; safely skipped."
                    )

        # 4. Event-driven Scene Switch hook (NezhaSceneHook; strictly zero blind guessing)
        if not skip_scene_hook:
            _patch_scene_in_smali_dir(
                smali_dir,
                results,
                candidates_out=scene_candidates_out,
                jar_label=effective_label,
            )

    elif target_kind == "miui-services":
        # 1. HyperOS Freeform simultaneous window limit unlock + candidate diagnostics
        _patch_freeform_in_smali_dir(
            smali_dir,
            results,
            candidates_out=freeform_candidates_out,
            jar_label=effective_label,
        )

        # 2. Pre-install security scan trigger bypass
        if not skip_install_bypass:
            matched_any = False
            for stub_smali in sorted(smali_dir.rglob("*PackageManagerServiceStubImpl*.smali")):
                text = stub_smali.read_text(encoding="utf-8")
                patched, applied, skipped = patch_miui_pm_stub_smali(text)
                if applied:
                    stub_smali.write_text(patched, encoding="utf-8")
                if applied or skipped:
                    matched_any = True
                    results.append(PatchResult(str(stub_smali), applied, skipped))
            if not matched_any:
                LOG.warning(
                    "miui-services.jar: no matching PackageManagerServiceStubImpl scan hook found; safely skipped."
                )

        # 3. Event-driven Scene Switch hook (HyperOS may place ATMS/stub helpers in miui-services.jar)
        if not skip_scene_hook:
            _patch_scene_in_smali_dir(
                smali_dir,
                results,
                candidates_out=scene_candidates_out,
                jar_label=effective_label,
            )

        # 4. Rule #16 (refresh-rate unthrottle), Rule #17 (SmartPower relax bg kill),
        #    Rule #18 (fast auto-brightness), Rule #20 (AOSP direct launch telemetry bypass)
        if not skip_perf_patches:
            for rr_rel, rr_fn in (
                ("com/miui/server/mirim/policy/RefreshRatePolicy.smali", patch_miui_refresh_rate_policy_smali),
                ("com/android/server/wm/MiuiRefreshRatePolicy.smali", patch_miui_wm_refresh_rate_policy_smali),
                ("com/android/server/am/MemoryStandardProcessControl.smali", patch_memory_standard_process_control_smali),
                ("com/android/server/am/ProcessKillerIdler.smali", patch_process_killer_idler_smali),
                ("com/android/server/display/AutomaticBrightnessControllerImpl.smali", patch_auto_brightness_fast_rate_smali),
                ("com/miui/server/security/AppBehaviorService.smali", patch_app_behavior_service_smali),
                ("com/miui/server/security/WakePathChecker.smali", patch_wake_path_checker_smali),
                ("miui/security/WakePathChecker.smali", patch_wake_path_checker_smali),
            ):
                rr_path = smali_dir / rr_rel
                if rr_path.is_file():
                    orig = rr_path.read_text(encoding="utf-8")
                    patched, applied, skipped = rr_fn(orig)
                    if applied:
                        rr_path.write_text(patched, encoding="utf-8")
                    if applied or skipped:
                        results.append(PatchResult(str(rr_path), applied, skipped))

    elif target_kind == "framework":
        # 1. ApkSignatureVerifier.smali
        asv_path = smali_dir / "android/util/apk/ApkSignatureVerifier.smali"
        if asv_path.is_file():
            orig = asv_path.read_text(encoding="utf-8")
            patched, applied, skipped = patch_apk_signature_verifier_smali(orig)
            if applied:
                asv_path.write_text(patched, encoding="utf-8")
            if applied or skipped:
                results.append(PatchResult(str(asv_path), applied, skipped))

        # 2. SigningDetails.smali
        sd_path = smali_dir / "android/content/pm/SigningDetails.smali"
        if sd_path.is_file():
            orig = sd_path.read_text(encoding="utf-8")
            patched, applied, skipped = patch_signing_details_smali(orig)
            if applied:
                sd_path.write_text(patched, encoding="utf-8")
            if applied or skipped:
                results.append(PatchResult(str(sd_path), applied, skipped))

        # 3. CrossWindowBlurListeners.smali (High-tier blur lock)
        blur_path = smali_dir / "android/view/CrossWindowBlurListeners.smali"
        if blur_path.is_file():
            orig = blur_path.read_text(encoding="utf-8")
            patched, applied, skipped = patch_cross_window_blur_smali(orig)
            if applied:
                blur_path.write_text(patched, encoding="utf-8")
            if applied or skipped:
                results.append(PatchResult(str(blur_path), applied, skipped))

        # 3b. CountDownTimer.smali (SecurityCenter 10s warning countdown shortener)
        cdt_path = smali_dir / "android/os/CountDownTimer.smali"
        if cdt_path.is_file():
            orig = cdt_path.read_text(encoding="utf-8")
            patched, applied, skipped = patch_countdown_timer_smali(orig)
            if applied:
                cdt_path.write_text(patched, encoding="utf-8")
            if applied or skipped:
                results.append(PatchResult(str(cdt_path), applied, skipped))

        # 3c. Rule #19: ViewConfiguration.smali (Near-AOSP touch slop, scroll friction, long-press)
        if not skip_perf_patches:
            vc_path = smali_dir / "android/view/ViewConfiguration.smali"
            if vc_path.is_file():
                orig = vc_path.read_text(encoding="utf-8")
                patched, applied, skipped = patch_view_configuration_smali(orig)
                if applied:
                    vc_path.write_text(patched, encoding="utf-8")
                if applied or skipped:
                    results.append(PatchResult(str(vc_path), applied, skipped))

        # 4. Per-App Device Spoofing (Instrumentation.newApplication & ApplicationPackageManager.hasSystemFeature)
        if not skip_spoof:
            inst_path = smali_dir / "android/app/Instrumentation.smali"
            if inst_path.is_file():
                orig = inst_path.read_text(encoding="utf-8")
                patched, applied, skipped = patch_instrumentation_smali(orig)
                if applied:
                    inst_path.write_text(patched, encoding="utf-8")
                if applied or skipped:
                    results.append(PatchResult(str(inst_path), applied, skipped))

            apm_path = smali_dir / "android/app/ApplicationPackageManager.smali"
            if apm_path.is_file():
                orig = apm_path.read_text(encoding="utf-8")
                patched, applied, skipped = patch_application_package_manager_smali(orig)
                if applied:
                    apm_path.write_text(patched, encoding="utf-8")
                if applied or skipped:
                    results.append(PatchResult(str(apm_path), applied, skipped))

    return results


def _dex_contains_hooks(dex_bytes: bytes) -> bool:
    return b"Lcom/nezha/hooks/NezhaHooks;" in dex_bytes


def verify_dex_header(dex_bytes: bytes, label: str = "DEX") -> None:
    """
    Validate binary DEX header invariants enforced by Android ART DexFileVerifier:
      - magic == b"dex\\n0XX\\x00"
      - file_size == len(dex_bytes)
      - header_size == 120 for DEX v041+, or 112 for DEX v035..v040
        ( catches smali 3.0.10 `-a 35` upstream bug that emits v041 with header_size=112! )
      - endian_tag == 0x12345678
    """
    if len(dex_bytes) < 112:
        return
    if dex_bytes[:4] != b"dex\n" or dex_bytes[7:8] != b"\x00":
        raise RuntimeError(f"{label} has invalid DEX magic: {dex_bytes[:8]!r}")
    ver = int(dex_bytes[4:7].decode("ascii"))
    file_sz, hdr_sz, endian = struct.unpack_from("<III", dex_bytes, 32)
    expected_hdr = 120 if ver >= 41 else 112
    if hdr_sz != expected_hdr:
        raise RuntimeError(
            f"{label} DEX v{ver:03d} has invalid header_size={hdr_sz} (ART expects {expected_hdr})!"
        )
    if file_sz != len(dex_bytes):
        raise RuntimeError(
            f"{label} DEX v{ver:03d} file_size={file_sz} != actual size {len(dex_bytes)}!"
        )
    if endian != 0x12345678:
        raise RuntimeError(f"{label} has invalid DEX endian_tag=0x{endian:08x}!")


DEX_NEAR_LIMIT_THRESHOLD = 65000
DEX_OVERFLOW_TABLES = ("type_ids_size", "proto_ids_size", "field_ids_size", "method_ids_size")


def read_dex_header_counts(dex_bytes: bytes) -> Dict[str, int]:
    """Read standard DEX table counts from header (returns {} for tiny synthetic test stubs)."""
    if len(dex_bytes) < 112:
        return {}
    if dex_bytes[:4] != b"dex\n" or dex_bytes[7:8] != b"\x00":
        return {}
    string_ids_size = struct.unpack_from("<I", dex_bytes, 56)[0]
    type_ids_size = struct.unpack_from("<I", dex_bytes, 64)[0]
    proto_ids_size = struct.unpack_from("<I", dex_bytes, 72)[0]
    field_ids_size = struct.unpack_from("<I", dex_bytes, 80)[0]
    method_ids_size = struct.unpack_from("<I", dex_bytes, 88)[0]
    class_defs_size = struct.unpack_from("<I", dex_bytes, 96)[0]
    return {
        "string_ids_size": string_ids_size,
        "type_ids_size": type_ids_size,
        "proto_ids_size": proto_ids_size,
        "field_ids_size": field_ids_size,
        "method_ids_size": method_ids_size,
        "class_defs_size": class_defs_size,
    }


def _is_dex_near_limit(counts: Dict[str, int], threshold: int = DEX_NEAR_LIMIT_THRESHOLD) -> bool:
    if not counts:
        return False
    return any(counts.get(k, 0) >= threshold for k in DEX_OVERFLOW_TABLES)


def _is_dex_index_overflow_error(text: str) -> bool:
    return "Unsigned short value out of range" in text


def _read_uleb128(data: bytes, offset: int) -> Tuple[int, int]:
    result = 0
    shift = 0
    while offset < len(data):
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7F) << shift
        if (byte & 0x80) == 0:
            break
        shift += 7
    return result, offset


def _extract_dex_class_descriptors(dex_bytes: bytes) -> set:
    """Pure-Python extractor for all class_def descriptors ('L...;') inside a binary DEX."""
    if len(dex_bytes) < 112 or dex_bytes[:4] != b"dex\n" or dex_bytes[7:8] != b"\x00":
        return set()
    str_sz, str_off = struct.unpack_from("<II", dex_bytes, 56)
    typ_sz, typ_off = struct.unpack_from("<II", dex_bytes, 64)
    cls_sz, cls_off = struct.unpack_from("<II", dex_bytes, 96)
    if cls_sz == 0 or typ_sz == 0 or str_sz == 0:
        return set()
    if str_off + str_sz * 4 > len(dex_bytes) or typ_off + typ_sz * 4 > len(dex_bytes) or cls_off + cls_sz * 32 > len(dex_bytes):
        return set()

    descriptors = set()
    for i in range(cls_sz):
        class_idx = struct.unpack_from("<I", dex_bytes, cls_off + i * 32)[0]
        if class_idx >= typ_sz:
            continue
        desc_idx = struct.unpack_from("<I", dex_bytes, typ_off + class_idx * 4)[0]
        if desc_idx >= str_sz:
            continue
        str_data_off = struct.unpack_from("<I", dex_bytes, str_off + desc_idx * 4)[0]
        if str_data_off >= len(dex_bytes):
            continue
        _, start = _read_uleb128(dex_bytes, str_data_off)
        end = dex_bytes.find(b"\x00", start)
        if end < 0:
            continue
        descriptors.add(dex_bytes[start:end].decode("utf-8", errors="replace"))
    return descriptors


def _collect_smali_class_family(smali_file: Path) -> List[Path]:
    """Return outer class + ALL `$*.smali` inner/anonymous classes in the same directory."""
    outer_stem = smali_file.stem.split("$", 1)[0]
    parent = smali_file.parent
    if not parent.is_dir():
        return []
    family = [
        p for p in parent.iterdir()
        if p.is_file() and p.suffix == ".smali" and (p.stem == outer_stem or p.stem.startswith(f"{outer_stem}$"))
    ]
    return sorted(family)


def _move_smali_files(files: Sequence[Path], src_root: Path, dst_root: Path) -> List[Tuple[Path, Path]]:
    moved: List[Tuple[Path, Path]] = []
    for src in files:
        if not src.is_file():
            continue
        rel = src.relative_to(src_root)
        dst = dst_root / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(src), str(dst))
        moved.append((src, dst))
    return moved


def _pick_extra_class_family(smali_dir: Path, exclude_keys: set) -> Optional[Tuple[Tuple[Path, str], List[Path]]]:
    """Pick the largest complete standalone class family (outer + all `$*.smali`) remaining in smali_dir."""
    families: Dict[Tuple[Path, str], List[Path]] = {}
    for p in smali_dir.rglob("*.smali"):
        if not p.is_file():
            continue
        outer_stem = p.stem.split("$", 1)[0]
        key = (p.parent, outer_stem)
        if key in exclude_keys:
            continue
        families.setdefault(key, []).append(p)
    if not families:
        return None
    best_key = max(
        families.keys(),
        key=lambda k: (sum(f.stat().st_size for f in families[k]), k[0].as_posix(), k[1]),
    )
    return best_key, sorted(families[best_key])


def _assemble_smali_dir(
    smali_jar: Path,
    smali_dir: Path,
    out_dex: Path,
    effective_smali_api: int,
) -> Tuple[int, str, str]:
    cmd = [
        "java",
        "-Xmx2g",
        "-jar",
        str(smali_jar),
        "a",
        "-j",
        "2",
        "-a",
        str(effective_smali_api),
        "-o",
        str(out_dex),
        str(smali_dir),
    ]
    LOG.debug("Executing: %s", " ".join(cmd))
    try:
        out_txt, err_txt = _run_cmd(cmd)
        return 0, out_txt, err_txt
    except RuntimeError as exc:
        return 1, "", str(exc)


def _assemble_with_multidex_overflow(
    smali_jar: Path,
    smali_dir: Path,
    dex_name: str,
    patched_files: Sequence[Path],
    all_dex_names: List[str],
    tmp_dir: Path,
    effective_smali_api: int,
    orig_counts: Dict[str, int],
    jar_label: str,
    max_extra_moves: int = 8,
) -> Tuple[Dict[str, bytes], List[Dict[str, object]]]:
    """
    Assemble smali_dir into a valid DEX (<= API 34). If counts are >= DEX_NEAR_LIMIT_THRESHOLD
    or smali.jar reports 'Unsigned short value out of range', atomically moves the patched
    outer+$*.smali class family (and extra complete families if still overflowing) into the
    next sequential classes{N+1}.dex.
    """
    rebuilt_primary = tmp_dir / f"rebuilt_{dex_name}"
    if not _is_dex_near_limit(orig_counts):
        rc, out_txt, err_txt = _assemble_smali_dir(smali_jar, smali_dir, rebuilt_primary, effective_smali_api)
        combined = f"{out_txt}\n{err_txt}"
        if rc == 0 and rebuilt_primary.is_file() and rebuilt_primary.stat().st_size > 0:
            rebuilt_bytes = rebuilt_primary.read_bytes()
            verify_dex_header(rebuilt_bytes, f"{jar_label}:{dex_name}")
            return {dex_name: rebuilt_bytes}, []
        if not _is_dex_index_overflow_error(combined):
            raise RuntimeError(
                f"smali failed to produce {rebuilt_primary} for {jar_label}:{dex_name} "
                f"(patched: {[str(p) for p in patched_files]})\n"
                f"STDOUT:\n{out_txt}\nSTDERR:\n{err_txt}"
            )
        LOG.warning(
            "%s:%s hit DEX 16-bit index overflow during smali assembly; triggering automatic multidex split...",
            jar_label,
            dex_name,
        )
    else:
        LOG.warning(
            "%s:%s counts near 65535 limit (%s); preemptively triggering multidex overflow split...",
            jar_label,
            dex_name,
            orig_counts,
        )

    overflow_dex_name = _next_dex_name(all_dex_names)
    overflow_dir = tmp_dir / f"smali_overflow_{overflow_dex_name}"
    overflow_dir.mkdir(parents=True, exist_ok=True)
    moved_keys: set = set()
    moved_total = 0

    # Priority 1: move complete patched outer + all `$*.smali` families together
    for p in patched_files:
        outer_stem = p.stem.split("$", 1)[0]
        fkey = (p.parent, outer_stem)
        if fkey in moved_keys:
            continue
        family = _collect_smali_class_family(p)
        if family:
            moved = _move_smali_files(family, smali_dir, overflow_dir)
            moved_keys.add(fkey)
            moved_total += len(moved)
            LOG.info(
                "Moved patched class family %s (+inner, %d file(s)) from %s -> %s",
                outer_stem,
                len(moved),
                dex_name,
                overflow_dex_name,
            )

    if moved_total == 0:
        raise RuntimeError(
            f"Overflow split for {jar_label}:{dex_name} could not locate any patched class family to move "
            "(Unsigned short value out of range)"
        )

    rebuilt_overflow = tmp_dir / f"rebuilt_{overflow_dex_name}"
    for attempt in range(max_extra_moves + 1):
        rc1, out1, err1 = _assemble_smali_dir(smali_jar, smali_dir, rebuilt_primary, effective_smali_api)
        combined1 = f"{out1}\n{err1}"
        if rc1 == 0 and rebuilt_primary.is_file() and rebuilt_primary.stat().st_size > 0:
            break
        if not _is_dex_index_overflow_error(combined1):
            raise RuntimeError(
                f"smali failed on primary {jar_label}:{dex_name} after split:\n"
                f"STDOUT:\n{out1}\nSTDERR:\n{err1}"
            )
        if attempt == max_extra_moves:
            raise RuntimeError(
                f"Primary {jar_label}:{dex_name} still overflows after moving {moved_total} file(s) "
                f"(Unsigned short value out of range):\n{err1}"
            )
        extra_pick = _pick_extra_class_family(smali_dir, moved_keys)
        if extra_pick is None:
            raise RuntimeError(
                f"Primary {jar_label}:{dex_name} still overflows and no extra class family remains "
                "(Unsigned short value out of range)"
            )
        extra_key, extra_files = extra_pick
        moved = _move_smali_files(extra_files, smali_dir, overflow_dir)
        moved_keys.add(extra_key)
        moved_total += len(moved)
        LOG.info(
            "Moved extra complete class family %s (+inner, %d file(s)) from %s -> %s",
            extra_key[1],
            len(moved),
            dex_name,
            overflow_dex_name,
        )

    rc2, out2, err2 = _assemble_smali_dir(smali_jar, overflow_dir, rebuilt_overflow, effective_smali_api)
    if rc2 != 0 or not rebuilt_overflow.is_file() or rebuilt_overflow.stat().st_size == 0:
        raise RuntimeError(
            f"smali failed on overflow {jar_label}:{overflow_dex_name}:\n"
            f"STDOUT:\n{out2}\nSTDERR:\n{err2}"
        )

    primary_bytes = rebuilt_primary.read_bytes()
    overflow_bytes = rebuilt_overflow.read_bytes()
    verify_dex_header(primary_bytes, f"{jar_label}:{dex_name}")
    verify_dex_header(overflow_bytes, f"{jar_label}:{overflow_dex_name}")
    all_dex_names.append(overflow_dex_name)

    LOG.info(
        "Multidex split OK for %s: %s (%s) + %s (%s), moved_files=%d",
        jar_label,
        dex_name,
        read_dex_header_counts(primary_bytes),
        overflow_dex_name,
        read_dex_header_counts(overflow_bytes),
        moved_total,
    )
    return (
        {dex_name: primary_bytes, overflow_dex_name: overflow_bytes},
        [{"from": dex_name, "to": overflow_dex_name, "moved_files": moved_total}],
    )


def verify_no_duplicate_classes_in_jar(jar_path: Path) -> None:
    """Verify zero duplicate class descriptors exist across all classes*.dex inside jar_path."""
    seen: Dict[str, str] = {}
    duplicates: List[str] = []
    with zipfile.ZipFile(jar_path, "r") as zf:
        dex_names = sorted(
            [n for n in zf.namelist() if re.match(r"^classes\d*\.dex$", n)],
            key=_dex_sort_key,
        )
        for dn in dex_names:
            for desc in _extract_dex_class_descriptors(zf.read(dn)):
                prev = seen.get(desc)
                if prev is not None and prev != dn:
                    duplicates.append(f"{desc} ({prev} & {dn})")
                    if len(duplicates) >= 10:
                        break
                seen[desc] = dn
            if len(duplicates) >= 10:
                break
    if duplicates:
        raise RuntimeError(
            f"Duplicate class descriptors detected in {jar_path.name}: {', '.join(duplicates)}"
        )


def patch_jar(
    jar_path: Path,
    target_kind: str,
    baksmali_jar: Path,
    smali_jar: Path,
    hooks_dex: Optional[Path] = None,
    api_level: int = 34,
    output_path: Optional[Path] = None,
    skip_spoof: bool = False,
    skip_install_bypass: bool = False,
    skip_app_hide: bool = False,
    skip_scene_hook: bool = False,
    skip_perf_patches: bool = False,
) -> Dict[str, object]:
    """
    Unpack multi-dex JAR, patch target smali files, optionally inject nezha_hooks.dex,
    and repackage JAR preserving untouched entries.
    """
    if not jar_path.is_file():
        raise FileNotFoundError(f"Target JAR not found: {jar_path}")
    if not baksmali_jar.is_file():
        raise FileNotFoundError(f"baksmali.jar not found: {baksmali_jar}")
    if not smali_jar.is_file():
        raise FileNotFoundError(f"smali.jar not found: {smali_jar}")
    if hooks_dex is not None and not hooks_dex.is_file():
        raise FileNotFoundError(f"nezha_hooks.dex not found: {hooks_dex}")

    # CRITICAL: smali 3.0.10 `-a 35` writes DEX v041 magic with a 112-byte header instead of
    # v041's 120-byte header, which ART DexFileVerifier rejects on boot! Clamping smali assembly
    # to API 34 produces valid DEX v040 (112-byte header), supported natively on Android 11-17.
    effective_smali_api = min(api_level, 34)

    dest_jar = output_path or jar_path
    summary: Dict[str, object] = {
        "jar": str(jar_path),
        "target_kind": target_kind,
        "patched_dexes": [],
        "hooks_injected_as": None,
        "results": [],
        "freeform_candidates": [],
        "scene_candidates": [],
        "scene_hook_skipped": bool(skip_scene_hook),
        "overflow_splits": [],
        "status": "OK",
        "skipped_reason": None,
    }
    freeform_candidates: List[str] = []
    scene_candidates: List[str] = []

    with tempfile.TemporaryDirectory(prefix=f"nezha_patch_{target_kind}_") as tmp:
        tmp_dir = Path(tmp)
        replaced_dexes: Dict[str, bytes] = {}
        new_dexes: Dict[str, bytes] = {}
        hooks_already_present = False
        fallback_skipped_reason: Optional[str] = None

        with zipfile.ZipFile(jar_path, "r") as zf:
            entries = zf.infolist()
            orig_dex_names = sorted(
                [e.filename for e in entries if re.match(r"^classes\d*\.dex$", e.filename)],
                key=_dex_sort_key,
            )
            all_dex_names = list(orig_dex_names)

            for dex_name in orig_dex_names:
                dex_bytes = zf.read(dex_name)
                if _dex_contains_hooks(dex_bytes):
                    hooks_already_present = True

                # Skip disassembling unrelated DEXes (huge speedup & avoids touching unrelated classes)
                # Note: small synthetic DEXes (< 256 bytes, used in unit tests) are always inspected.
                if len(dex_bytes) >= 256 and not _dex_may_contain_targets(
                    dex_bytes,
                    target_kind,
                    skip_spoof=skip_spoof,
                                skip_install_bypass=skip_install_bypass,
                    skip_app_hide=skip_app_hide,
                    skip_scene_hook=skip_scene_hook,
                    skip_perf_patches=skip_perf_patches,
                ):
                    LOG.debug("Skipping unrelated %s in %s", dex_name, jar_path.name)
                    continue

                dex_file = tmp_dir / dex_name
                dex_file.write_bytes(dex_bytes)
                smali_dir = tmp_dir / f"smali_{dex_name}"

                # Omit `-a` on baksmali so dexlib2 auto-detects the input DEX's own opcode version
                _run_cmd(
                    [
                        "java",
                        "-Xmx2g",
                        "-jar",
                        str(baksmali_jar),
                        "d",
                        "-l",
                        "-o",
                        str(smali_dir),
                        str(dex_file),
                    ]
                )

                results = _apply_smali_dir_patches(
                    smali_dir,
                    target_kind,
                    skip_spoof=skip_spoof,
                                skip_install_bypass=skip_install_bypass,
                    skip_app_hide=skip_app_hide,
                    skip_scene_hook=skip_scene_hook,
                    skip_perf_patches=skip_perf_patches,
                    freeform_candidates_out=freeform_candidates if target_kind in ("services", "miui-services") else None,
                    scene_candidates_out=scene_candidates if target_kind in ("services", "miui-services") else None,
                    jar_label=target_kind,
                )
                if results:
                    summary["results"].extend(results)
                patched_files = [Path(r.file_path) for r in results if r.patches_applied]
                # Guard: NEVER invoke smali.jar on an unmodified DEX
                if not patched_files:
                    continue

                orig_counts = read_dex_header_counts(dex_bytes)
                if orig_counts:
                    LOG.info(
                        "%s:%s original DEX counts: %s; patched=%s",
                        jar_path.name,
                        dex_name,
                        orig_counts,
                        [p.name for p in patched_files],
                    )
                try:
                    built_map, splits = _assemble_with_multidex_overflow(
                        smali_jar=smali_jar,
                        smali_dir=smali_dir,
                        dex_name=dex_name,
                        patched_files=patched_files,
                        all_dex_names=all_dex_names,
                        tmp_dir=tmp_dir,
                        effective_smali_api=effective_smali_api,
                        orig_counts=orig_counts,
                        jar_label=jar_path.name,
                    )
                except RuntimeError as exc:
                    if target_kind == "miui-services" and _is_dex_index_overflow_error(str(exc)):
                        fallback_skipped_reason = f"DEX 65536 overflow fallback ({dex_name}): {exc}"
                        LOG.warning(
                            "[WARNING] %s could not be safely split/reassembled after DEX overflow; "
                            "keeping original unmodified %s (%s)",
                            jar_path.name,
                            jar_path.name,
                            dex_name,
                        )
                        break
                    raise

                for out_name, out_bytes in built_map.items():
                    if out_name in orig_dex_names:
                        replaced_dexes[out_name] = out_bytes
                    else:
                        new_dexes[out_name] = out_bytes
                    summary["patched_dexes"].append(out_name)
                summary["overflow_splits"].extend(splits)

            if fallback_skipped_reason is not None:
                summary["patched_dexes"] = []
                summary["overflow_splits"] = []
                summary["status"] = "SKIPPED"
                summary["skipped_reason"] = fallback_skipped_reason
                summary["freeform_candidates"] = freeform_candidates[:MAX_FREEFORM_CANDIDATES]
                summary["scene_candidates"] = scene_candidates[:MAX_SCENE_CANDIDATES]
                return summary

            # Decide whether to inject nezha_hooks.dex (never injected into miui-services.jar)
            extra_dex_name: Optional[str] = None
            extra_dex_bytes: Optional[bytes] = None
            if hooks_dex is not None and not hooks_already_present:
                extra_dex_name = _next_dex_name(all_dex_names)
                extra_dex_bytes = hooks_dex.read_bytes()
                all_dex_names.append(extra_dex_name)
                summary["hooks_injected_as"] = extra_dex_name
            elif hooks_dex is not None and hooks_already_present:
                LOG.info("NezhaHooks already present inside %s; skipping DEX injection.", jar_path)

            # Repack JAR atomically
            staged_jar = tmp_dir / "repacked.jar"
            with zipfile.ZipFile(staged_jar, "w") as out_zf:
                for info in entries:
                    fname = info.filename
                    if fname in replaced_dexes:
                        new_info = zipfile.ZipInfo(fname)
                        new_info.compress_type = zipfile.ZIP_STORED
                        out_zf.writestr(new_info, replaced_dexes[fname])
                    else:
                        data = zf.read(fname)
                        new_info = zipfile.ZipInfo(fname)
                        new_info.compress_type = info.compress_type
                        new_info.external_attr = info.external_attr
                        out_zf.writestr(new_info, data)

                for overflow_name in sorted(new_dexes.keys(), key=_dex_sort_key):
                    new_info = zipfile.ZipInfo(overflow_name)
                    new_info.compress_type = zipfile.ZIP_STORED
                    out_zf.writestr(new_info, new_dexes[overflow_name])

                if extra_dex_name and extra_dex_bytes is not None:
                    new_info = zipfile.ZipInfo(extra_dex_name)
                    new_info.compress_type = zipfile.ZIP_STORED
                    out_zf.writestr(new_info, extra_dex_bytes)

            # Integrity check on repacked JAR before replacing target
            with zipfile.ZipFile(staged_jar, "r") as vzf:
                bad_entry = vzf.testzip()
                if bad_entry is not None:
                    raise RuntimeError(f"Corrupted entry '{bad_entry}' in repacked {jar_path.name}")
                v_dexes = [n for n in vzf.namelist() if re.match(r"^classes\d*\.dex$", n)]
                if not v_dexes:
                    raise RuntimeError(f"Repacked {jar_path.name} contains no classes*.dex!")
                if hooks_dex is not None:
                    if not any(_dex_contains_hooks(vzf.read(dn)) for dn in v_dexes):
                        raise RuntimeError(f"NezhaHooks missing from repacked {jar_path.name}!")
            verify_no_duplicate_classes_in_jar(staged_jar)

            dest_jar.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(staged_jar), str(dest_jar))

    summary["freeform_candidates"] = freeform_candidates[:MAX_FREEFORM_CANDIDATES]
    summary["scene_candidates"] = scene_candidates[:MAX_SCENE_CANDIDATES]
    if target_kind == "services" and not skip_app_hide:
        if not any("AppsFilter" in str(r.file_path) for r in summary["results"]):
            LOG.warning(
                "services.jar: no matching AppsFilterBase.shouldFilterApplication signature found; app-hide hook safely skipped."
            )
    if target_kind == "services" and not skip_scene_hook:
        if not any(
            any(tok in str(r.file_path) for tok in ("ActivityTaskSupervisor", "ActivityTaskManagerService", "RootWindowContainer"))
            for r in summary["results"]
        ):
            LOG.warning(
                "%s: no matching top-activity scene switch signature found (%d candidate(s) recorded).",
                jar_path.name,
                len(summary["scene_candidates"]),
            )

    return summary


# ==============================================================================
# CLI Entrypoint
# ==============================================================================


def _group_signatures_by_class_method(results: List[PatchResult], attr: str) -> Dict[str, List[str]]:
    """
    Build ordered {ClassStem.methodName: [full_sig, ...]} directly from PatchResult list.
    Single Source of Truth shared by summary [HIT ]/[SKIP] lines and Detail by smali file.
    """
    grouped: Dict[str, List[str]] = {}
    for r in results:
        stem = Path(r.file_path).stem
        sigs: List[str] = getattr(r, attr)
        for sig in sigs:
            full_sig = sig if sig.startswith(f"{stem}.") else f"{stem}.{sig}"
            method_part = sig.split("(", 1)[0]
            key = method_part if method_part.startswith(f"{stem}.") else f"{stem}.{method_part}"
            bucket = grouped.setdefault(key, [])
            if full_sig not in bucket:
                bucket.append(full_sig)
    return grouped


def _ensure_jar_prefix(candidate: str, kind: str) -> str:
    """Ensure every diagnostic candidate explicitly names its source JAR (e.g. [services] ...)."""
    stripped = candidate.strip()
    if stripped.startswith("[") and "]" in stripped:
        return stripped
    return f"[{kind}] {stripped}"


def format_hook_report(summaries: List[Dict[str, object]]) -> str:
    """
    Format an explicit, human-readable per-target hook hit/skip/miss report.

    Single Source of Truth: top [HIT ] / [SKIP] summary lines and `Detail by smali file`
    are both derived directly from each summary's `results` (List[PatchResult]), so no
    patched class/method can ever be omitted from the summary. Cross-JAR rules
    (`miui.freeform_limit`, `services.scene_switch_hook`) are formally counted in
    `missed`/`miss` whenever none of the active searched JARs hits.
    """
    lines: List[str] = [
        "=== Nezha Framework Hook Patch Report ===",
        f"Rule Groups: {len(HOOK_RULES)} (Single Source of Truth: HOOK_RULES)",
    ]

    freeform_summaries = [s for s in summaries if s.get("target_kind") in ("services", "miui-services")]
    active_freeform_summaries = [fs for fs in freeform_summaries if fs.get("status") != "SKIPPED"]
    freeform_hit = False
    combined_ff_candidates: List[str] = []
    for fs in active_freeform_summaries:
        fs_kind = str(fs.get("target_kind", "unknown"))
        for r in list(fs.get("results") or []):
            all_sigs = list(r.patches_applied) + list(r.already_patched)
            if any("getMaxMiuiFreeFormStackCount" in sig for sig in all_sigs):
                freeform_hit = True
        for cand in list(fs.get("freeform_candidates") or []):
            tagged = _ensure_jar_prefix(str(cand), fs_kind)
            if tagged not in combined_ff_candidates and len(combined_ff_candidates) < MAX_FREEFORM_CANDIDATES:
                combined_ff_candidates.append(tagged)

    freeform_missed = bool(active_freeform_summaries and not freeform_hit)
    freeform_miss_owner = (
        str(active_freeform_summaries[-1].get("target_kind"))
        if freeform_missed
        else None
    )

    scene_summaries = [
        s
        for s in summaries
        if s.get("target_kind") in ("services", "miui-services")
        and not bool(s.get("scene_hook_skipped", False))
    ]
    active_scene_summaries = [ss for ss in scene_summaries if ss.get("status") != "SKIPPED"]
    scene_hit = False
    combined_scene_candidates: List[str] = []
    for ss in active_scene_summaries:
        ss_kind = str(ss.get("target_kind", "unknown"))
        for r in list(ss.get("results") or []):
            all_sigs = list(r.patches_applied) + list(r.already_patched)
            if any(any(m in sig for m in SCENE_TARGET_METHODS) for sig in all_sigs):
                scene_hit = True
        for cand in list(ss.get("scene_candidates") or []):
            tagged = _ensure_jar_prefix(str(cand), ss_kind)
            if tagged not in combined_scene_candidates and len(combined_scene_candidates) < MAX_SCENE_CANDIDATES:
                combined_scene_candidates.append(tagged)

    scene_missed = bool(active_scene_summaries and not scene_hit)
    scene_miss_owner = (
        str(active_scene_summaries[-1].get("target_kind"))
        if scene_missed
        else None
    )

    total_smali_files = 0
    total_applied = 0
    total_skipped = 0
    total_hit_groups = 0
    total_skip_groups = 0
    total_misses = 0

    for s in summaries:
        kind = str(s.get("target_kind", "unknown"))
        jar_name = Path(str(s.get("jar", ""))).name
        patched_dexes = s.get("patched_dexes") or []
        hooks_as = s.get("hooks_injected_as")
        results: List[PatchResult] = list(s.get("results") or [])
        status = str(s.get("status", "OK"))
        skipped_reason = s.get("skipped_reason")
        overflow_splits = list(s.get("overflow_splits") or [])

        if status == "SKIPPED":
            total_skip_groups += 1
            lines.append(
                f"[{kind}] jar={jar_name} status=SKIPPED patched_dexes=[] hooks_dex=none "
                f"smali_files=0 applied=0 skipped=0 missed=0"
            )
            lines.append(f"  [SKIP] {jar_name} -> SKIPPED ({skipped_reason})")
            continue

        unique_files = len({r.file_path for r in results})
        jar_applied = sum(len(r.patches_applied) for r in results)
        jar_skipped = sum(len(r.already_patched) for r in results)
        jar_missed = (
            (1 if (freeform_missed and kind == freeform_miss_owner) else 0)
            + (1 if (scene_missed and kind == scene_miss_owner) else 0)
        )

        total_smali_files += unique_files
        total_applied += jar_applied
        total_skipped += jar_skipped
        total_misses += jar_missed

        lines.append(
            f"[{kind}] jar={jar_name} patched_dexes={patched_dexes} hooks_dex={hooks_as or 'none'} "
            f"smali_files={unique_files} applied={jar_applied} skipped={jar_skipped} missed={jar_missed}"
        )
        for sp in overflow_splits:
            lines.append(
                f"  [SPLIT] {sp['from']} -> {sp['to']} (moved_files={sp['moved_files']}, zero_dup_verified=true)"
            )

        hit_groups = _group_signatures_by_class_method(results, "patches_applied")
        skip_groups = _group_signatures_by_class_method(results, "already_patched")
        total_hit_groups += len(hit_groups)
        total_skip_groups += len(skip_groups)

        for key, sigs in hit_groups.items():
            lines.append(f"  [HIT ] {key} -> applied={sigs}")
        for key, sigs in skip_groups.items():
            if key not in hit_groups:
                lines.append(f"  [SKIP] {key} -> skipped={sigs}")

        if results:
            lines.append("  Detail by smali file:")
            for r in results:
                rel_name = Path(r.file_path).name
                lines.append(
                    f"    - {rel_name}: applied={r.patches_applied} skipped={r.already_patched}"
                )

    if freeform_missed or scene_missed:
        lines.append("[CROSS-JAR RULE CHECKS]")

    if freeform_missed:
        searched_jars = ", ".join(Path(str(fs.get("jar", ""))).name for fs in active_freeform_summaries)
        lines.append(
            f"[MISS] MiuiFreeForm.getMaxMiuiFreeFormStackCount* -> NOT FOUND in {searched_jars}"
        )
        if combined_ff_candidates:
            lines.append(
                f"  [CANDIDATES] Top {len(combined_ff_candidates)} int-returning FreeForm/StackCount/MaxMiui "
                "candidates (diagnostic only, NOT patched):"
            )
            for cand in combined_ff_candidates[:MAX_FREEFORM_CANDIDATES]:
                lines.append(f"    - {cand}")

    if scene_missed:
        searched_scene_jars = ", ".join(Path(str(ss.get("jar", ""))).name for ss in active_scene_summaries)
        lines.append(
            f"[MISS] NezhaSceneHook.* -> NOT FOUND in {searched_scene_jars}"
        )
        if combined_scene_candidates:
            lines.append(
                f"  [CANDIDATES] Top {len(combined_scene_candidates)} void top-activity scene switch "
                "candidates (diagnostic only, NOT patched):"
            )
            for cand in combined_scene_candidates[:MAX_SCENE_CANDIDATES]:
                lines.append(f"    - {cand}")

    if any(s.get("target_kind") == "services" for s in summaries):
        lines.append(
            "[NOTE] App-hide scope: AppsFilterBase.shouldFilterApplication covers package visibility; "
            "LauncherAppsService/AppPrediction (GoogleRecommendApp) are intentionally unhooked for stability "
            "(disable launcher app suggestions in Settings if needed)."
        )

    lines.append(
        f"Summary: jars={len(summaries)} smali_files={total_smali_files} "
        f"applied={total_applied} skipped={total_skipped} missed={total_misses} "
        f"hit={total_hit_groups} skip={total_skip_groups} miss={total_misses} "
        f"rule_groups={len(HOOK_RULES)} matched_entries={total_hit_groups} applied_methods={total_applied}"
    )
    return "\n".join(lines) + "\n"


def build_arg_parser() -> argparse.ArgumentParser:
    repo_root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(
        description="Patch HyperOS 3/4 services.jar and framework.jar with Nezha lock-free hooks."
    )
    parser.add_argument(
        "--system-root",
        type=Path,
        help="Path to extracted system partition root (auto-locates services.jar, framework.jar, and cleans ART caches).",
    )
    parser.add_argument("--services-jar", type=Path, help="Explicit path to services.jar")
    parser.add_argument("--miui-services-jar", type=Path, help="Explicit path to miui-services.jar (optional)")
    parser.add_argument("--framework-jar", type=Path, help="Explicit path to framework.jar")
    parser.add_argument(
        "--hooks-dex",
        type=Path,
        default=repo_root / "scripts/hooks/nezha_hooks.dex",
        help="Path to compiled nezha_hooks.dex",
    )
    parser.add_argument(
        "--tools-dir",
        type=Path,
        default=repo_root / "tools",
        help="Directory containing baksmali.jar and smali.jar",
    )
    parser.add_argument("--baksmali-jar", type=Path, help="Explicit path to baksmali.jar")
    parser.add_argument("--smali-jar", type=Path, help="Explicit path to smali.jar")
    parser.add_argument(
        "--api-level",
        type=int,
        default=34,
        help="Target Android API level for smali assembly (default: 34 / DEX v040, compatible with Android 14-17 ART)",
    )
    parser.add_argument(
        "--embed-hooks-in-services",
        action="store_true",
        help="Also inject nezha_hooks.dex into services.jar (useful when patching services.jar standalone).",
    )
    parser.add_argument(
        "--no-clean-oat",
        action="store_true",
        help="Skip clearing old oat/vdex/art caches under --system-root.",
    )
    parser.add_argument(
        "--skip-spoof",
        action="store_true",
        help="Skip Per-App Device Spoofing hooks (Instrumentation.newApplication & ApplicationPackageManager.hasSystemFeature).",
    )
    parser.add_argument(
        "--skip-install-bypass",
        action="store_true",
        help="Skip APK install security scan bypass hooks in services.jar and miui-services.jar.",
    )
    parser.add_argument(
        "--skip-app-hide",
        action="store_true",
        help="Skip ROM-native hidden app visibility hook in services.jar (AppsFilterBase).",
    )
    parser.add_argument(
        "--skip-scene-hook",
        action="store_true",
        help="Skip event-driven top-activity scene switch hook in services.jar (NezhaSceneHook).",
    )
    parser.add_argument(
        "--skip-perf-patches",
        action="store_true",
        help="Skip miui-services.jar refresh-rate unthrottle (Rule #16) and SmartPower relax bg kill (Rule #17) hooks.",
    )
    parser.add_argument(
        "--report-out",
        type=Path,
        help="Optional output path to write the explicit per-target hook hit/skip report.",
    )
    parser.add_argument("-v", "--verbose", action="store_true", help="Enable verbose debug logging")
    return parser


def resolve_framework_jar_paths(system_root: Path) -> Tuple[Optional[Path], Optional[Path]]:
    for base in (system_root / "system" / "framework", system_root / "framework"):
        if base.is_dir():
            s_jar = base / "services.jar"
            f_jar = base / "framework.jar"
            return (s_jar if s_jar.is_file() else None, f_jar if f_jar.is_file() else None)
    return None, None


def resolve_miui_services_jar(system_root: Path) -> Optional[Path]:
    for cand in (
        system_root / "system" / "framework" / "miui-services.jar",
        system_root / "framework" / "miui-services.jar",
        system_root.parent / "system_ext" / "framework" / "miui-services.jar",
    ):
        if cand.is_file():
            return cand
    return None


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)

    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="[%(levelname)s] %(message)s",
    )

    services_jar = args.services_jar
    miui_services_jar = args.miui_services_jar
    framework_jar = args.framework_jar

    if args.system_root is not None:
        auto_s, auto_f = resolve_framework_jar_paths(args.system_root)
        services_jar = services_jar or auto_s
        framework_jar = framework_jar or auto_f
        miui_services_jar = miui_services_jar or resolve_miui_services_jar(args.system_root)

    if services_jar is None and framework_jar is None and miui_services_jar is None:
        parser.error("Provide --system-root or at least one of --services-jar / --framework-jar.")

    baksmali_jar = args.baksmali_jar or (args.tools_dir / "baksmali.jar")
    smali_jar = args.smali_jar or (args.tools_dir / "smali.jar")

    summaries: List[Dict[str, object]] = []

    if framework_jar is not None:
        LOG.info("Patching framework.jar: %s", framework_jar)
        fw_summary = patch_jar(
            jar_path=framework_jar,
            target_kind="framework",
            baksmali_jar=baksmali_jar,
            smali_jar=smali_jar,
            hooks_dex=args.hooks_dex,
            api_level=args.api_level,
            skip_spoof=args.skip_spoof,
            skip_install_bypass=args.skip_install_bypass,
            skip_app_hide=args.skip_app_hide,
        )
        summaries.append(fw_summary)
        LOG.info(
            "framework.jar done: patched_dexes=%s hooks_injected=%s targets=%d",
            fw_summary["patched_dexes"],
            fw_summary["hooks_injected_as"],
            len(fw_summary["results"]),
        )

    if services_jar is not None:
        LOG.info("Patching services.jar: %s", services_jar)
        inject_in_services = args.hooks_dex if (args.embed_hooks_in_services or framework_jar is None) else None
        svc_summary = patch_jar(
            jar_path=services_jar,
            target_kind="services",
            baksmali_jar=baksmali_jar,
            smali_jar=smali_jar,
            hooks_dex=inject_in_services,
            api_level=args.api_level,
            skip_spoof=args.skip_spoof,
            skip_install_bypass=args.skip_install_bypass,
            skip_app_hide=args.skip_app_hide,
            skip_scene_hook=args.skip_scene_hook,
        )
        summaries.append(svc_summary)
        LOG.info(
            "services.jar done: patched_dexes=%s hooks_injected=%s targets=%d",
            svc_summary["patched_dexes"],
            svc_summary["hooks_injected_as"],
            len(svc_summary["results"]),
        )

    miui_patched = False
    if miui_services_jar is not None:
        LOG.info("Patching miui-services.jar: %s", miui_services_jar)
        miui_summary = patch_jar(
            jar_path=miui_services_jar,
            target_kind="miui-services",
            baksmali_jar=baksmali_jar,
            smali_jar=smali_jar,
            hooks_dex=None,
            api_level=args.api_level,
            skip_install_bypass=args.skip_install_bypass,
            skip_scene_hook=args.skip_scene_hook,
            skip_perf_patches=args.skip_perf_patches,
        )
        summaries.append(miui_summary)
        miui_patched = bool(miui_summary.get("patched_dexes"))
        LOG.info(
            "miui-services.jar done: patched_dexes=%s targets=%d",
            miui_summary["patched_dexes"],
            len(miui_summary["results"]),
        )

    report_text = format_hook_report(summaries)
    for rline in report_text.rstrip().splitlines():
        LOG.info("%s", rline)
    if args.report_out is not None:
        args.report_out.parent.mkdir(parents=True, exist_ok=True)
        args.report_out.write_text(report_text, encoding="utf-8")
        LOG.info("Wrote framework hook report: %s", args.report_out)

    if args.system_root is not None and not args.no_clean_oat:
        removed = clean_art_caches(args.system_root, clean_miui_services=miui_patched)
        LOG.info("Cleared %d stale ART cache file(s).", len(removed))

    return 0


if __name__ == "__main__":
    sys.exit(main())
