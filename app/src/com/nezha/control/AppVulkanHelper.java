package com.nezha.control;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-App Graphics Driver (OpenGL ES native vs ANGLE Vulkan translation) helper (NezhaControl v2.7.0).
 *
 * Manages Android's parallel global settings:
 *   - angle_gl_driver_selection_pkgs
 *   - angle_gl_driver_selection_values
 *
 * Strictly zero framework hooks, zero global forced Vulkan/ANGLE writes, zero direct File(/vendor)
 * probes, and mandatory secondary read-back verification after every mutation.
 */
public final class AppVulkanHelper {

    public static final String MODE_DEFAULT = "default";
    public static final String MODE_NATIVE = "native";
    public static final String MODE_ANGLE = "angle";

    public static final String KEY_ALL_ANGLE = "angle_gl_driver_all_angle";
    public static final String KEY_SELECTION_PKGS = "angle_gl_driver_selection_pkgs";
    public static final String KEY_SELECTION_VALUES = "angle_gl_driver_selection_values";

    public static final class AngleSelectionState {
        public final LinkedHashMap<String, String> map;
        public final boolean malformed;
        public final String reason;

        public AngleSelectionState(LinkedHashMap<String, String> map, boolean malformed, String reason) {
            this.map = map != null ? map : new LinkedHashMap<>();
            this.malformed = malformed;
            this.reason = reason != null ? reason : "";
        }
    }

    public static final class CsvPair {
        public final String pkgsCsv;
        public final String valuesCsv;

        public CsvPair(String pkgsCsv, String valuesCsv) {
            this.pkgsCsv = pkgsCsv != null ? pkgsCsv : "";
            this.valuesCsv = valuesCsv != null ? valuesCsv : "";
        }
    }

    public static final class CapabilityProbe {
        public final boolean ok;
        public final String vulkanHardware;
        public final String gfxAngleSupported;
        public final String persistGraphicsEgl;
        public final String hwuiRenderer;
        public final boolean globalAllAngleEnabled;
        public final boolean angleDetected;
        public final String angleEvidence;
        public final AngleSelectionState selection;

        public CapabilityProbe(
                boolean ok,
                String vulkanHardware,
                String gfxAngleSupported,
                String persistGraphicsEgl,
                String hwuiRenderer,
                boolean globalAllAngleEnabled,
                boolean angleDetected,
                String angleEvidence,
                AngleSelectionState selection
        ) {
            this.ok = ok;
            this.vulkanHardware = vulkanHardware != null ? vulkanHardware : "";
            this.gfxAngleSupported = gfxAngleSupported != null ? gfxAngleSupported : "";
            this.persistGraphicsEgl = persistGraphicsEgl != null ? persistGraphicsEgl : "";
            this.hwuiRenderer = hwuiRenderer != null ? hwuiRenderer : "";
            this.globalAllAngleEnabled = globalAllAngleEnabled;
            this.angleDetected = angleDetected;
            this.angleEvidence = angleEvidence != null ? angleEvidence : "";
            this.selection = selection != null ? selection : new AngleSelectionState(new LinkedHashMap<>(), false, "");
        }
    }

    public static final class OpResult {
        public final boolean ok;
        public final String message;
        public final String mode;

        public OpResult(boolean ok, String message, String mode) {
            this.ok = ok;
            this.message = message != null ? message : "";
            this.mode = mode != null ? mode : "";
        }
    }

    private AppVulkanHelper() {
    }

    public static boolean isValidAngleMode(String mode) {
        return MODE_DEFAULT.equals(mode) || MODE_NATIVE.equals(mode) || MODE_ANGLE.equals(mode);
    }

    private static String normalizeSettingRaw(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return "";
        }
        return trimmed;
    }

    /**
     * Parse parallel comma-separated `angle_gl_driver_selection_pkgs` / `_values`.
     * Flags `malformed=true` if the two list lengths differ so callers refuse silent overwrite.
     */
    public static AngleSelectionState parseAngleSelectionMap(String pkgsRaw, String valuesRaw) {
        String pkgsClean = normalizeSettingRaw(pkgsRaw);
        String valsClean = normalizeSettingRaw(valuesRaw);

        if (pkgsClean.isEmpty() && valsClean.isEmpty()) {
            return new AngleSelectionState(new LinkedHashMap<>(), false, "");
        }
        if (pkgsClean.isEmpty() || valsClean.isEmpty()) {
            return new AngleSelectionState(
                    new LinkedHashMap<>(),
                    true,
                    "ANGLE 平行清單其中一欄為空（pkgs=" + pkgsClean + ", values=" + valsClean + "）"
            );
        }

        String[] pkgs = pkgsClean.split(",", -1);
        String[] vals = valsClean.split(",", -1);
        if (pkgs.length != vals.length) {
            return new AngleSelectionState(
                    new LinkedHashMap<>(),
                    true,
                    "ANGLE 平行清單長度不一致（pkgs=" + pkgs.length + ", values=" + vals.length + "）"
            );
        }

        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pkgs.length; i++) {
            String pkg = pkgs[i].trim();
            String val = vals[i].trim();
            if (pkg.isEmpty() || val.isEmpty()) {
                continue;
            }
            if (!AppLocaleHelper.isValidPackageName(pkg)) {
                continue;
            }
            if (!MODE_NATIVE.equals(val) && !MODE_ANGLE.equals(val)) {
                continue;
            }
            out.put(pkg, val);
        }
        return new AngleSelectionState(out, false, "");
    }

    /**
     * Serialize map back into aligned parallel CSV strings, dropping any "default" or invalid entries.
     */
    public static CsvPair serializeAngleSelectionMap(Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return new CsvPair("", "");
        }
        StringBuilder pkgsSb = new StringBuilder();
        StringBuilder valsSb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            String pkg = e.getKey() != null ? e.getKey().trim() : "";
            String mode = e.getValue() != null ? e.getValue().trim() : "";
            if (!AppLocaleHelper.isValidPackageName(pkg)) continue;
            if (!MODE_NATIVE.equals(mode) && !MODE_ANGLE.equals(mode)) continue;
            if (pkgsSb.length() > 0) {
                pkgsSb.append(',');
                valsSb.append(',');
            }
            pkgsSb.append(pkg);
            valsSb.append(mode);
        }
        return new CsvPair(pkgsSb.toString(), valsSb.toString());
    }

    /**
     * Single batched read-only probe for Vulkan / ANGLE support & current global override state.
     */
    public static CapabilityProbe probeCapability() {
        String script = "echo \"VK=$(getprop ro.hardware.vulkan)\"\n"
                + "echo \"ANG_PROP=$(getprop ro.gfx.angle.supported)\"\n"
                + "echo \"EGL_PROP=$(getprop persist.graphics.egl)\"\n"
                + "echo \"HWUI=$(getprop debug.hwui.renderer)\"\n"
                + "echo \"ALL_ANG=$(settings get global " + KEY_ALL_ANGLE + " 2>/dev/null)\"\n"
                + "echo \"SEL_PKGS=$(settings get global " + KEY_SELECTION_PKGS + " 2>/dev/null)\"\n"
                + "echo \"SEL_VALS=$(settings get global " + KEY_SELECTION_VALUES + " 2>/dev/null)\"\n"
                + "echo \"ANG_PKG=$(pm list packages 2>/dev/null | grep -i angle | head -n 5 | tr '\\n' ',')\"\n"
                + "echo \"ANG_LIB=$(ls /vendor/lib64/egl/ /system/lib64/ /system_ext/lib64/ 2>/dev/null | grep -i angle | head -n 5 | tr '\\n' ',')\"\n";
        SuExecutor.Result res = SuExecutor.execRoot(script);
        if (!res.ok) {
            return new CapabilityProbe(
                    false, "", "", "", "", false, false,
                    "探測失敗：" + (res.stderr.isEmpty() ? ("exit=" + res.exitCode) : res.stderr),
                    new AngleSelectionState(new LinkedHashMap<>(), false, "")
            );
        }
        String vk = "", angProp = "", eglProp = "", hwui = "", allAng = "", selPkgs = "", selVals = "", angPkg = "", angLib = "";
        for (String line : res.stdout.split("\n")) {
            if (line.startsWith("VK=")) vk = line.substring(3).trim();
            else if (line.startsWith("ANG_PROP=")) angProp = line.substring(9).trim();
            else if (line.startsWith("EGL_PROP=")) eglProp = line.substring(9).trim();
            else if (line.startsWith("HWUI=")) hwui = line.substring(5).trim();
            else if (line.startsWith("ALL_ANG=")) allAng = line.substring(8).trim();
            else if (line.startsWith("SEL_PKGS=")) selPkgs = line.substring(9).trim();
            else if (line.startsWith("SEL_VALS=")) selVals = line.substring(9).trim();
            else if (line.startsWith("ANG_PKG=")) angPkg = line.substring(8).trim();
            else if (line.startsWith("ANG_LIB=")) angLib = line.substring(8).trim();
        }
        boolean propHit = "true".equalsIgnoreCase(angProp) || "1".equals(angProp);
        boolean pkgHit = !angPkg.replace(",", "").trim().isEmpty();
        boolean libHit = !angLib.replace(",", "").trim().isEmpty();
        boolean detected = propHit || pkgHit || libHit;
        StringBuilder ev = new StringBuilder();
        if (propHit) ev.append("ro.gfx.angle.supported=").append(angProp);
        if (pkgHit) {
            if (ev.length() > 0) ev.append("; ");
            ev.append("pkg=").append(angPkg);
        }
        if (libHit) {
            if (ev.length() > 0) ev.append("; ");
            ev.append("lib=").append(angLib);
        }
        if (ev.length() == 0) {
            ev.append("未偵測到 ANGLE 套件、程式庫或支援旗標");
        }
        AngleSelectionState sel = parseAngleSelectionMap(selPkgs, selVals);
        boolean globalAll = "1".equals(allAng);
        return new CapabilityProbe(true, vk, angProp, eglProp, hwui, globalAll, detected, ev.toString(), sel);
    }

    public static AngleSelectionState readSelectionState() {
        String script = "echo \"SEL_PKGS=$(settings get global " + KEY_SELECTION_PKGS + " 2>/dev/null)\"\n"
                + "echo \"SEL_VALS=$(settings get global " + KEY_SELECTION_VALUES + " 2>/dev/null)\"\n";
        SuExecutor.Result res = SuExecutor.execRoot(script);
        if (!res.ok) {
            return new AngleSelectionState(new LinkedHashMap<>(), true, "無法讀取 ANGLE 清單：" + res.stderr);
        }
        String selPkgs = "";
        String selVals = "";
        for (String line : res.stdout.split("\n")) {
            if (line.startsWith("SEL_PKGS=")) selPkgs = line.substring(9).trim();
            else if (line.startsWith("SEL_VALS=")) selVals = line.substring(9).trim();
        }
        return parseAngleSelectionMap(selPkgs, selVals);
    }

    /**
     * Update a single package's ANGLE driver selection with malformed guard and read-back verification.
     */
    public static OpResult setAppAngleMode(String pkg, String mode, boolean forceStopAfter) {
        if (!AppLocaleHelper.isValidPackageName(pkg)) {
            return new OpResult(false, "套件名稱格式不合法", "");
        }
        if (!isValidAngleMode(mode)) {
            return new OpResult(false, "驅動模式不合法（僅允許 default / native / angle）", "");
        }
        AngleSelectionState cur = readSelectionState();
        if (cur.malformed) {
            return new OpResult(false, "拒絕覆寫既有設定：" + cur.reason + "（請先使用重置全部全域 ANGLE 覆寫）", "");
        }

        LinkedHashMap<String, String> next = new LinkedHashMap<>(cur.map);
        if (MODE_DEFAULT.equals(mode)) {
            next.remove(pkg);
        } else {
            next.put(pkg, mode);
        }
        CsvPair pair = serializeAngleSelectionMap(next);

        SuExecutor.Result writeRes;
        if (pair.pkgsCsv.isEmpty()) {
            writeRes = SuExecutor.execBatch(Arrays.asList(
                    "settings delete global " + KEY_SELECTION_PKGS,
                    "settings delete global " + KEY_SELECTION_VALUES
            ), SuExecutor.DEFAULT_TIMEOUT_MS);
        } else {
            writeRes = SuExecutor.execBatch(Arrays.asList(
                    "settings put global " + KEY_SELECTION_PKGS + " " + SuExecutor.shellQuote(pair.pkgsCsv),
                    "settings put global " + KEY_SELECTION_VALUES + " " + SuExecutor.shellQuote(pair.valuesCsv)
            ), SuExecutor.DEFAULT_TIMEOUT_MS);
        }
        if (!writeRes.ok) {
            String err = writeRes.stderr.isEmpty() ? writeRes.stdout : writeRes.stderr;
            return new OpResult(false, "寫入圖形驅動設定失敗：" + err, "");
        }

        // Mandatory secondary read-back verification
        AngleSelectionState verify = readSelectionState();
        if (verify.malformed) {
            return new OpResult(false, "二次回讀異常：" + verify.reason, "");
        }
        String actual = verify.map.containsKey(pkg) ? verify.map.get(pkg) : MODE_DEFAULT;
        if (!mode.equals(actual)) {
            return new OpResult(false, "二次回讀不一致：預期 " + mode + "，實際 " + actual, actual);
        }

        boolean stoppedOk = true;
        if (forceStopAfter) {
            SuExecutor.Result stopRes = SuExecutor.execRoot("am force-stop " + SuExecutor.shellQuote(pkg));
            stoppedOk = stopRes.ok;
        }
        String suffix = forceStopAfter ? (stoppedOk ? "（已強制停止，下次啟動初始化生效）" : "（已寫入，但強制停止失敗）") : "";
        return new OpResult(true, "已套用圖形模式並通過回讀驗證：" + mode + suffix, actual);
    }

    /**
     * Safely clear global ANGLE override (`all_angle=0`) and delete parallel selection lists.
     */
    public static OpResult resetAllAngleGlobalOverrides() {
        SuExecutor.Result res = SuExecutor.execBatch(Arrays.asList(
                "settings put global " + KEY_ALL_ANGLE + " 0",
                "settings delete global " + KEY_SELECTION_PKGS,
                "settings delete global " + KEY_SELECTION_VALUES
        ), SuExecutor.DEFAULT_TIMEOUT_MS);
        if (!res.ok) {
            return new OpResult(false, "重置失敗：" + res.stderr, MODE_DEFAULT);
        }
        CapabilityProbe verify = probeCapability();
        if (!verify.ok || verify.globalAllAngleEnabled || verify.selection.malformed || !verify.selection.map.isEmpty()) {
            return new OpResult(false, "重置後二次回讀未完全歸零，請手動檢查 settings global", MODE_DEFAULT);
        }
        return new OpResult(true, "已將全域 angle_gl_driver_all_angle 設為 0 並清除所有覆寫清單", MODE_DEFAULT);
    }

    /**
     * On-demand read-only graphics pipeline check via `dumpsys gfxinfo <pkg>`.
     */
    public static String inspectAppGfxPipeline(String pkg) {
        if (!AppLocaleHelper.isValidPackageName(pkg)) {
            return "套件名稱格式不合法";
        }
        SuExecutor.Result res = SuExecutor.execRoot(
                "dumpsys gfxinfo " + SuExecutor.shellQuote(pkg) + " 2>/dev/null | grep -iE 'Pipeline|Vulkan|Skia|ANGLE' | head -n 12"
        );
        String header = "（註：dumpsys gfxinfo 主要反映 UI / HWUI 管線；3D 遊戲實際圖形 API 仍以遊戲引擎與系統 logcat 為準）\n";
        if (!res.ok && res.stdout.trim().isEmpty()) {
            return header + "尚未取得管線資訊（請先啟動目標 App 再手動檢查，或該 App 無 HWUI 視窗）。";
        }
        String body = res.stdout.trim();
        if (body.isEmpty()) {
            return header + "未回傳 Pipeline/Vulkan/Skia/ANGLE 關鍵行（請確認 App 正在背景執行）。";
        }
        return header + body;
    }
}
