#!/usr/bin/env bash
# ==============================================================================
# Compile scripts/hooks/NezhaHooks.java -> scripts/hooks/nezha_hooks.dex
# Compiles against a build-only android.os.SystemProperties stub so the output
# DEX contains ONLY com.nezha.hooks.NezhaHooks and binds to framework's real
# android.os.SystemProperties at runtime.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="${SCRIPT_DIR}/build"
STUB_SRC="${BUILD_DIR}/stubs/android/os/SystemProperties.java"
CLASSES_DIR="${BUILD_DIR}/classes"
STUB_CLASSES_DIR="${BUILD_DIR}/stub_classes"
OUT_DEX="${SCRIPT_DIR}/nezha_hooks.dex"

find_d8() {
    if [[ -n "${D8_BIN:-}" && -x "${D8_BIN}" ]]; then
        echo "${D8_BIN}"
        return 0
    fi
    if command -v d8 >/dev/null 2>&1; then
        command -v d8
        return 0
    fi
    local sdk_root="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
    local candidate
    candidate="$(find "${sdk_root}/build-tools" -maxdepth 2 -name d8 -type f 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -n "${candidate}" && -x "${candidate}" ]]; then
        echo "${candidate}"
        return 0
    fi
    echo "ERROR: d8 not found. Set D8_BIN or ANDROID_SDK_ROOT." >&2
    return 1
}

find_android_jar() {
    local sdk_root="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
    local candidate
    candidate="$(find "${sdk_root}/platforms" -maxdepth 2 -name android.jar -type f 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -n "${candidate}" && -f "${candidate}" ]]; then
        echo "${candidate}"
        return 0
    fi
    echo ""
}

D8="$(find_d8)"
ANDROID_JAR="$(find_android_jar)"

rm -rf "${BUILD_DIR}"
mkdir -p "$(dirname "${STUB_SRC}")" "${CLASSES_DIR}" "${STUB_CLASSES_DIR}"

# Generate compile-time only stubs for hidden framework APIs (never bundled into DEX)
cat > "${STUB_SRC}" << 'EOF'
package android.os;

public final class SystemProperties {
    public static String get(String key) { return ""; }
    public static String get(String key, String def) { return def; }
    public static int getInt(String key, int def) { return def; }
    public static boolean getBoolean(String key, boolean def) { return def; }
    public static void set(String key, String val) {}
}
EOF

AT_STUB="${BUILD_DIR}/stubs/android/app/ActivityThread.java"
mkdir -p "$(dirname "${AT_STUB}")"
cat > "${AT_STUB}" << 'EOF'
package android.app;

import android.content.Context;

public final class ActivityThread {
    public static String currentPackageName() { return null; }
    public static Application currentApplication() { return null; }
    public static ActivityThread currentActivityThread() { return null; }
    public Context getSystemContext() { return null; }
}
EOF

echo "[build_hooks] Compiling compile-only framework stubs..."
STUB_CP="${ANDROID_JAR:-}"
if [[ -n "${STUB_CP}" ]]; then
    javac --release 11 -cp "${STUB_CP}" -d "${STUB_CLASSES_DIR}" "${STUB_SRC}" "${AT_STUB}"
else
    javac --release 11 -d "${STUB_CLASSES_DIR}" "${STUB_SRC}" "${AT_STUB}"
fi

echo "[build_hooks] Compiling NezhaHooks, NezhaPropsUtils, NezhaHideUtils, NezhaKeybox*..."
CP="${STUB_CLASSES_DIR}"
if [[ -n "${ANDROID_JAR}" ]]; then
    CP="${CP}:${ANDROID_JAR}"
fi
javac --release 11 -cp "${CP}" -d "${CLASSES_DIR}" \
    "${SCRIPT_DIR}/NezhaHooks.java" \
    "${SCRIPT_DIR}/NezhaBiometricHook.java" \
    "${SCRIPT_DIR}/NezhaUiHook.java" \
    "${SCRIPT_DIR}/NezhaPropsUtils.java" \
    "${SCRIPT_DIR}/NezhaHideUtils.java" \
    "${SCRIPT_DIR}/NezhaSceneHook.java" \
    "${SCRIPT_DIR}/NezhaKeyboxChainGenerator.java" \
    "${SCRIPT_DIR}/NezhaKeyboxProvider.java"

echo "[build_hooks] Converting com.nezha.{hooks,util,attest}.* classes to DEX v040 (--min-api 34) using ${D8}..."
D8_ARGS=(--min-api 34 --output "${BUILD_DIR}")
if [[ -n "${ANDROID_JAR}" ]]; then
    D8_ARGS+=(--lib "${ANDROID_JAR}")
fi
# Explicitly pass ONLY com/nezha/{hooks,util,attest}/*.class so stubs are NEVER bundled into DEX
"${D8}" "${D8_ARGS[@]}" \
    "${CLASSES_DIR}"/com/nezha/hooks/*.class \
    "${CLASSES_DIR}"/com/nezha/util/*.class \
    "${CLASSES_DIR}"/com/nezha/attest/*.class

mv -f "${BUILD_DIR}/classes.dex" "${OUT_DEX}"
rm -rf "${BUILD_DIR}"

echo "[build_hooks] Successfully built: ${OUT_DEX} ($(stat -c%s "${OUT_DEX}") bytes)"
