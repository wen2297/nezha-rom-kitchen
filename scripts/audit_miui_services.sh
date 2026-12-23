#!/usr/bin/env bash
# ==============================================================================
# audit_miui_services.sh - Read-only baksmali signature auditor for miui-services.jar
#
# Disassembles classes*.dex from a HyperOS 3/4 miui-services.jar (e.g. TW
# OS4.0.2.0.XPATWXM) into a temporary directory and prints exact candidate class
# names and .method signatures for:
#   (a) Rule #16: miui.refresh_rate_unthrottle
#   (b) Rule #17: miui.smartpower_relax_kill
#
# Usage:
#   ./scripts/audit_miui_services.sh /path/to/miui-services.jar [baksmali.jar]
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

JAR_PATH="${1:-}"
BAKSMALI_JAR="${2:-${REPO_ROOT}/tools/baksmali.jar}"

if [[ -z "${JAR_PATH}" || ! -f "${JAR_PATH}" ]]; then
    echo "Usage: $0 <path/to/miui-services.jar> [path/to/baksmali.jar]" >&2
    exit 1
fi
if [[ ! -f "${BAKSMALI_JAR}" ]]; then
    echo "[ERROR] baksmali.jar not found: ${BAKSMALI_JAR}" >&2
    echo "        Run ./scripts/setup_tools.sh or pass baksmali.jar as the 2nd argument." >&2
    exit 1
fi

TMP_DIR="$(mktemp -d -t nezha_audit_miui_XXXXXX)"
trap 'rm -rf "${TMP_DIR}"' EXIT

echo "[audit] Extracting DEX files from: ${JAR_PATH}"
unzip -q -o "${JAR_PATH}" 'classes*.dex' -d "${TMP_DIR}/dex"

for dex in "${TMP_DIR}"/dex/classes*.dex; do
    [[ ! -f "${dex}" ]] && continue
    base="$(basename "${dex}" .dex)"
    echo "[audit] Disassembling ${base}.dex with baksmali (-a 34)..."
    java -Xmx2g -jar "${BAKSMALI_JAR}" d -a 34 -o "${TMP_DIR}/smali/${base}" "${dex}"
done

echo ""
echo "========================================================================"
echo " (a) Rule #16 Candidates: miui.refresh_rate_unthrottle"
echo "========================================================================"
find "${TMP_DIR}/smali" -type f -name '*.smali' \
    | grep -Ei '(RefreshRate|DisplayModeDirector|ThermalRefresh|FpsPolicy|DynamicRefresh)' \
    | sort \
    | while IFS= read -r f; do
        rel="${f#${TMP_DIR}/smali/}"
        matches="$(grep -En '^\.method .*(refresh|fps|rate|mode|policy|limit|throttle|app|package|thermal)' "${f}" || true)"
        if [[ -n "${matches}" ]]; then
            echo "--- ${rel} ---"
            printf '%s\n' "${matches}"
        fi
    done

echo ""
echo "========================================================================"
echo " (b) Rule #17 Candidates: miui.smartpower_relax_kill"
echo "========================================================================"
find "${TMP_DIR}/smali" -type f -name '*.smali' \
    | grep -Ei '(SmartPower|ProcessCleaner|MemoryStandardProcessControl|ProcessKiller|ProcessManagerService)' \
    | sort \
    | while IFS= read -r f; do
        rel="${f#${TMP_DIR}/smali/}"
        matches="$(grep -En '^\.method .*(kill|clean|reclaim|frozen|cached|background|memory|trim|doClean|killProcess)' "${f}" || true)"
        if [[ -n "${matches}" ]]; then
            echo "--- ${rel} ---"
            printf '%s\n' "${matches}"
        fi
    done

echo ""
echo "[audit] Complete. Temporary workspace cleaned."
