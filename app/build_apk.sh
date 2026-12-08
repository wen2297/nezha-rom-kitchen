#!/usr/bin/env bash
# ==============================================================================
# Build & Sign NezhaControl.apk -> extras/apks/NezhaControl.apk
#
# Uses pure Android SDK CLI tools (aapt2, javac, d8, zipalign, apksigner) with
# zero Gradle/Maven network dependency for fast, reproducible offline builds.
# ==============================================================================
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${APP_DIR}/.." && pwd)"
BUILD_DIR="${APP_DIR}/build"
OUT_APK="${REPO_ROOT}/extras/apks/NezhaControl.apk"
KEYSTORE="${NEZHA_KEYSTORE:-${HOME}/.nezha-kitchen/nezha-release.keystore}"
KEY_ALIAS="${NEZHA_KEY_ALIAS:-nezha_control}"
KEY_PASS="${NEZHA_KEY_PASS:-nezha17ultra}"

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BUILD_TOOLS_DIR="$(find "${SDK_ROOT}/build-tools" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)"
ANDROID_JAR="$(find "${SDK_ROOT}/platforms" -maxdepth 2 -name android.jar -type f 2>/dev/null | sort -V | tail -n 1 || true)"

if [[ -z "${BUILD_TOOLS_DIR}" || ! -d "${BUILD_TOOLS_DIR}" ]]; then
    echo "ERROR: Android SDK build-tools not found under ${SDK_ROOT}/build-tools" >&2
    exit 1
fi
if [[ -z "${ANDROID_JAR}" || ! -f "${ANDROID_JAR}" ]]; then
    echo "ERROR: Android platform android.jar not found under ${SDK_ROOT}/platforms" >&2
    exit 1
fi

AAPT2="${BUILD_TOOLS_DIR}/aapt2"
D8="${BUILD_TOOLS_DIR}/d8"
ZIPALIGN="${BUILD_TOOLS_DIR}/zipalign"
APKSIGNER="${BUILD_TOOLS_DIR}/apksigner"

echo "[build_apk] SDK build-tools : ${BUILD_TOOLS_DIR}"
echo "[build_apk] Platform jar    : ${ANDROID_JAR}"

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}"/{res_flat,gen,classes,dex,apk} "$(dirname "${OUT_APK}")"

# 1. Compile resources
echo "[build_apk] Compiling resources with aapt2..."
"${AAPT2}" compile --dir "${APP_DIR}/res" -o "${BUILD_DIR}/res_flat/resources.zip"

# 2. Link resources & generate R.java + base APK
echo "[build_apk] Linking manifest and resources..."
"${AAPT2}" link \
    -I "${ANDROID_JAR}" \
    --manifest "${APP_DIR}/AndroidManifest.xml" \
    --java "${BUILD_DIR}/gen" \
    --min-sdk-version 34 \
    --target-sdk-version 35 \
    -o "${BUILD_DIR}/apk/unaligned.apk" \
    "${BUILD_DIR}/res_flat/resources.zip"

# 3. Compile Java sources
echo "[build_apk] Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "${APP_DIR}/src" "${BUILD_DIR}/gen" -type f -name '*.java' | sort)
javac --release 11 \
    -cp "${ANDROID_JAR}" \
    -d "${BUILD_DIR}/classes" \
    "${JAVA_FILES[@]}"

# 4. Convert bytecode to DEX
echo "[build_apk] Running d8..."
mapfile -t CLASS_FILES < <(find "${BUILD_DIR}/classes" -type f -name '*.class' | sort)
"${D8}" \
    --min-api 34 \
    --lib "${ANDROID_JAR}" \
    --output "${BUILD_DIR}/dex" \
    "${CLASS_FILES[@]}"

# 5. Package classes.dex into APK
echo "[build_apk] Packaging classes.dex..."
(
    cd "${BUILD_DIR}/dex"
    zip -q -j "${BUILD_DIR}/apk/unaligned.apk" classes.dex
)

# 6. Align APK on 4-byte boundaries
echo "[build_apk] Aligning APK with zipalign..."
"${ZIPALIGN}" -f -p 4 "${BUILD_DIR}/apk/unaligned.apk" "${BUILD_DIR}/apk/aligned.apk"

# 7. Ensure signing keystore exists
if [[ ! -f "${KEYSTORE}" ]]; then
    mkdir -p "$(dirname "${KEYSTORE}")"
    echo "[build_apk] Generating persistent release signing keystore: ${KEYSTORE}"
    keytool -genkeypair -v \
        -keystore "${KEYSTORE}" \
        -storepass "${KEY_PASS}" \
        -keypass "${KEY_PASS}" \
        -alias "${KEY_ALIAS}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=NezhaControl, OU=NezhaROMKitchen, O=Nezha, L=Taipei, ST=TW, C=TW" >/dev/null 2>&1
fi

# 8. Sign APK (v1 + v2 + v3)
echo "[build_apk] Signing APK with apksigner..."
"${APKSIGNER}" sign \
    --ks "${KEYSTORE}" \
    --ks-key-alias "${KEY_ALIAS}" \
    --ks-pass "pass:${KEY_PASS}" \
    --key-pass "pass:${KEY_PASS}" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "${OUT_APK}" \
    "${BUILD_DIR}/apk/aligned.apk"

# 9. Verify signature & alignment
echo "[build_apk] Verifying signed APK..."
"${APKSIGNER}" verify --verbose "${OUT_APK}" >/dev/null
"${ZIPALIGN}" -c -v 4 "${OUT_APK}" >/dev/null

rm -rf "${BUILD_DIR}"
echo "[build_apk] Built & signed successfully: ${OUT_APK} ($(stat -c%s "${OUT_APK}") bytes)"
