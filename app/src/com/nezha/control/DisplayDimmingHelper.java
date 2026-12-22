package com.nezha.control;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Honest, hardware-respecting DC Dimming / PWM & Display Dashboard helper.
 *
 * Strictly read-only by default:
 *   - NEVER uses translucent black overlays or ColorMatrix to fake DC dimming.
 *   - NEVER modifies /vendor, /dtbo, or sends blind disp_param hex writes.
 *   - Only writes `settings put system dc_back_light 1|0` if the key already exists
 *     and passes a post-write read-back check; OR runs a user-supplied Termux-verified
 *     custom command ONLY after explicit user confirmation checkbox is enabled.
 */
public final class DisplayDimmingHelper {

    public static final String PREF_NAME = "nezha_display_dimming";
    public static final String KEY_CUSTOM_CMD_ON = "dc_custom_cmd_on";
    public static final String KEY_CUSTOM_CMD_OFF = "dc_custom_cmd_off";
    public static final String KEY_CUSTOM_VERIFIED = "dc_custom_cmd_verified";

    public static final String NODE_MI_DISPLAY_DIR = "/sys/class/mi_display/disp-DSI-0";
    public static final String NODE_DYNAMIC_FPS = "/sys/class/mi_display/disp-DSI-0/dynamic_fps";
    public static final String NODE_DBV_PRIMARY = "/sys/class/backlight/panel0-backlight/brightness";
    public static final String NODE_DBV_CLONE = "/sys/class/backlight/panel0-backlight/brightness_clone";

    private static final Pattern BOLED_DC_PATTERN = Pattern.compile(
            "(?:(\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+)\\s+.*)?libsensor-boledalgo.*?(?:\\bDC\\s*[:=]\\s*([01])\\b)",
            Pattern.CASE_INSENSITIVE
    );

    public static final class DcStatus {
        public final boolean hasWritableSetting;
        public final String settingNamespace;
        public final String settingKey;
        public final int settingValue; // 1, 0, or -1 (absent)
        public final int logcatDcValue; // 1, 0, or -1 (unknown)
        public final String logcatTimestamp;
        public final List<String> readableDisplayNodes;
        public final boolean customCmdActive;
        public final String summary;

        public DcStatus(
                boolean hasWritableSetting,
                String settingNamespace,
                String settingKey,
                int settingValue,
                int logcatDcValue,
                String logcatTimestamp,
                List<String> readableDisplayNodes,
                boolean customCmdActive,
                String summary
        ) {
            this.hasWritableSetting = hasWritableSetting;
            this.settingNamespace = settingNamespace;
            this.settingKey = settingKey;
            this.settingValue = settingValue;
            this.logcatDcValue = logcatDcValue;
            this.logcatTimestamp = logcatTimestamp;
            this.readableDisplayNodes = readableDisplayNodes;
            this.customCmdActive = customCmdActive;
            this.summary = summary;
        }

        public boolean isToggleSupported() {
            return hasWritableSetting || customCmdActive;
        }

        public boolean isActiveForTile() {
            if (settingValue == 1) return true;
            if (settingValue == 0) return false;
            return logcatDcValue == 1;
        }
    }

    public static final class DisplayDashboard {
        public final String dynamicFps;
        public final String rawDbv;
        public final String dbvSource;
        public final String boledDcText;
        public final String thermalSummary;
        public final DcStatus dcStatus;

        public DisplayDashboard(
                String dynamicFps,
                String rawDbv,
                String dbvSource,
                String boledDcText,
                String thermalSummary,
                DcStatus dcStatus
        ) {
            this.dynamicFps = dynamicFps;
            this.rawDbv = rawDbv;
            this.dbvSource = dbvSource;
            this.boledDcText = boledDcText;
            this.thermalSummary = thermalSummary;
            this.dcStatus = dcStatus;
        }

        public String toCopyableReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("=== Nezha 顯示與調光唯讀診斷 ===\n");
            sb.append("dynamic_fps: ").append(dynamicFps).append('\n');
            sb.append("原始 DBV 亮度: ").append(rawDbv).append(" (").append(dbvSource).append(")\n");
            sb.append("libsensor-boledalgo DC: ").append(boledDcText).append('\n');
            sb.append("機身溫度: ").append(thermalSummary).append('\n');
            sb.append("DC 設定開關: ")
                    .append(dcStatus.hasWritableSetting
                            ? (dcStatus.settingNamespace + "/" + dcStatus.settingKey + "=" + dcStatus.settingValue)
                            : "未暴露獨立可寫設定")
                    .append('\n');
            sb.append("自訂驗證指令: ").append(dcStatus.customCmdActive ? "已啟用(使用者確認)" : "未啟用").append('\n');
            sb.append("mi_display 可讀節點數: ").append(dcStatus.readableDisplayNodes.size()).append('\n');
            for (String node : dcStatus.readableDisplayNodes) {
                sb.append("  - ").append(node).append('\n');
            }
            return sb.toString();
        }
    }

    public static final class ToggleResult {
        public final boolean ok;
        public final boolean readOnlyFallback;
        public final boolean active;
        public final String message;

        public ToggleResult(boolean ok, boolean readOnlyFallback, boolean active, String message) {
            this.ok = ok;
            this.readOnlyFallback = readOnlyFallback;
            this.active = active;
            this.message = message;
        }
    }

    private DisplayDimmingHelper() {
    }

    /**
     * Reject unsafe custom DC commands targeting protected partitions or low-level paths.
     */
    public static boolean isSafeCustomCommand(String cmd) {
        if (cmd == null) return false;
        String trimmed = cmd.trim();
        if (trimmed.isEmpty() || trimmed.length() > 240) return false;
        String low = trimmed.toLowerCase(Locale.US);
        String[] blocked = {
                "/vendor", "/dtbo", "/dev/block", "disp_param",
                "rm -", "mkfs", "dd if=", "reboot", "fastboot", "flash ",
                "xbl", "abl", "vbmeta", "oem lock", "flashing lock"
        };
        for (String bad : blocked) {
            if (low.contains(bad)) return false;
        }
        return true;
    }

    public static void saveCustomCommands(Context ctx, String cmdOn, String cmdOff, boolean verified) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_CUSTOM_CMD_ON, cmdOn == null ? "" : cmdOn.trim())
                .putString(KEY_CUSTOM_CMD_OFF, cmdOff == null ? "" : cmdOff.trim())
                .putBoolean(KEY_CUSTOM_VERIFIED, verified)
                .apply();
    }

    public static String getCustomCmdOn(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_CUSTOM_CMD_ON, "");
    }

    public static String getCustomCmdOff(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_CUSTOM_CMD_OFF, "");
    }

    public static boolean isCustomCmdVerified(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_CUSTOM_VERIFIED, false)) return false;
        String on = sp.getString(KEY_CUSTOM_CMD_ON, "");
        String off = sp.getString(KEY_CUSTOM_CMD_OFF, "");
        return isSafeCustomCommand(on) && isSafeCustomCommand(off);
    }

    /**
     * Parse the latest `libsensor-boledalgo` DC:0/DC:1 entry from a logcat snippet.
     * Returns int[]{dcValue(1/0/-1)} and writes timestamp into tsOut[0].
     */
    public static int parseLogcatDcStatus(String logcatText, String[] tsOut) {
        if (tsOut != null && tsOut.length > 0) tsOut[0] = "";
        if (logcatText == null || logcatText.isEmpty()) return -1;
        int lastVal = -1;
        String lastTs = "";
        for (String line : logcatText.split("\\r?\\n")) {
            if (!line.contains("libsensor-boledalgo")) continue;
            Matcher m = BOLED_DC_PATTERN.matcher(line);
            if (m.find()) {
                String ts = m.group(1);
                String val = m.group(2);
                if ("1".equals(val)) lastVal = 1;
                else if ("0".equals(val)) lastVal = 0;
                lastTs = ts != null ? ts.trim() : "";
            }
        }
        if (tsOut != null && tsOut.length > 0) tsOut[0] = lastTs;
        return lastVal;
    }

    public static String classifyDcTileSubtitle(DcStatus st) {
        if (st == null) return "未偵測";
        if (st.isToggleSupported()) {
            if (st.isActiveForTile()) return "DC 已啟用";
            if (st.settingValue == 0 || st.logcatDcValue == 0) return "PWM / 關閉";
            return "可切換";
        }
        if (st.logcatDcValue == 1) return "DC 調光（唯讀）";
        if (st.logcatDcValue == 0) return "PWM 模式（唯讀）";
        return "唯讀／點擊開啟設定";
    }

    public static DcStatus probeDcStatus(Context ctx) {
        boolean customActive = ctx != null && isCustomCmdVerified(ctx);
        String probeScript =
                "echo '---SYS---'\n"
                        + "settings list system 2>/dev/null | grep -iE '^(dc_back_light|dc_dimming|anti_flicker|pwm_mode)='\n"
                        + "echo '---SEC---'\n"
                        + "settings list secure 2>/dev/null | grep -iE '^(dc_back_light|dc_dimming|anti_flicker|pwm_mode)='\n"
                        + "echo '---NODES---'\n"
                        + "if [ -d '" + NODE_MI_DISPLAY_DIR + "' ]; then\n"
                        + "  for f in '" + NODE_MI_DISPLAY_DIR + "'/*; do\n"
                        + "    [ -f \"$f\" ] && [ -r \"$f\" ] && echo \"$(basename \"$f\")\"\n"
                        + "  done\n"
                        + "fi\n"
                        + "echo '---LOGCAT---'\n"
                        + "logcat -d -t 400 2>/dev/null | grep -i 'libsensor-boledalgo' | tail -n 10\n";
        SuExecutor.Result res = SuExecutor.execRoot(probeScript, 10_000L);
        return parseProbeOutput(res.ok ? res.stdout : "", customActive);
    }

    public static DcStatus parseProbeOutput(String stdout, boolean customActive) {
        String ns = "";
        String key = "";
        int val = -1;
        List<String> nodes = new ArrayList<>();
        StringBuilder logBuf = new StringBuilder();
        String section = "";

        if (stdout != null) {
            for (String raw : stdout.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("---") && line.endsWith("---")) {
                    section = line;
                    continue;
                }
                if (line.isEmpty()) continue;
                if ("---SYS---".equals(section) || "---SEC---".equals(section)) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && val == -1) {
                        String k = line.substring(0, eq).trim();
                        String v = line.substring(eq + 1).trim();
                        if ("0".equals(v) || "1".equals(v)) {
                            ns = "---SYS---".equals(section) ? "system" : "secure";
                            key = k;
                            val = Integer.parseInt(v);
                        }
                    }
                } else if ("---NODES---".equals(section)) {
                    if (nodes.size() < 24) nodes.add(line);
                } else if ("---LOGCAT---".equals(section)) {
                    logBuf.append(line).append('\n');
                }
            }
        }

        String[] ts = new String[1];
        int logDc = parseLogcatDcStatus(logBuf.toString(), ts);
        boolean hasSetting = !key.isEmpty();
        String summary;
        if (hasSetting) {
            summary = ns + "/" + key + "=" + val;
        } else if (customActive) {
            summary = "已啟用使用者實測自訂指令";
        } else if (logDc == 1) {
            summary = "唯讀：DC:1" + (ts[0].isEmpty() ? "" : " (" + ts[0] + ")");
        } else if (logDc == 0) {
            summary = "唯讀：DC:0 / PWM" + (ts[0].isEmpty() ? "" : " (" + ts[0] + ")");
        } else {
            summary = "未暴露可寫 DC 節點（唯讀）";
        }
        return new DcStatus(hasSetting, ns, key, val, logDc, ts[0], nodes, customActive, summary);
    }

    /**
     * Toggle DC dimming honestly with read-back verification.
     * NEVER fakes success when no writable setting or verified custom command exists.
     */
    public static ToggleResult toggleDcDimming(Context ctx) {
        DcStatus before = probeDcStatus(ctx);
        if (!before.isToggleSupported()) {
            return new ToggleResult(
                    false,
                    true,
                    before.isActiveForTile(),
                    "目前底包未暴露獨立可寫 DC 開關，已改開啟系統顯示設定（不冒充切換）。"
            );
        }

        boolean targetOn = !before.isActiveForTile();

        // 1. Prefer verified system/secure dc_back_light setting with mandatory read-back
        if (before.hasWritableSetting) {
            String v = targetOn ? "1" : "0";
            String cmd = "settings put " + before.settingNamespace + " "
                    + SuExecutor.shellQuote(before.settingKey) + " " + v
                    + " && settings get " + before.settingNamespace + " "
                    + SuExecutor.shellQuote(before.settingKey);
            SuExecutor.Result res = SuExecutor.execRoot(cmd, 8_000L);
            String readBack = res.stdout == null ? "" : res.stdout.trim();
            if (res.ok && v.equals(readBack)) {
                return new ToggleResult(
                        true,
                        false,
                        targetOn,
                        targetOn ? "已開啟 DC 調光（回讀確認=1）" : "已關閉 DC 調光（回讀確認=0）"
                );
            }
            return new ToggleResult(
                    false,
                    true,
                    before.isActiveForTile(),
                    "寫入後回讀未改變（讀回=" + readBack + "），維持真實狀態"
            );
        }

        // 2. Otherwise execute user-confirmed safe custom command and re-probe
        String customCmd = targetOn ? getCustomCmdOn(ctx) : getCustomCmdOff(ctx);
        if (!isCustomCmdVerified(ctx) || !isSafeCustomCommand(customCmd)) {
            return new ToggleResult(
                    false,
                    true,
                    before.isActiveForTile(),
                    "自訂指令未通過安全驗證或尚未勾選已於 Termux 實測"
            );
        }
        SuExecutor.Result run = SuExecutor.execRoot(customCmd, 8_000L);
        if (!run.ok) {
            return new ToggleResult(false, true, before.isActiveForTile(), "自訂指令執行失敗：" + run.stderr);
        }
        DcStatus after = probeDcStatus(ctx);
        if (before.logcatDcValue != -1 && after.logcatDcValue != -1 && after.logcatDcValue == before.logcatDcValue) {
            return new ToggleResult(
                    false,
                    true,
                    after.isActiveForTile(),
                    "指令已執行但尚未觀察到 DC 狀態變化（目前 DC:" + after.logcatDcValue + "）"
            );
        }
        return new ToggleResult(true, false, targetOn, "已執行使用者驗證的 DC 指令");
    }

    public static DisplayDashboard readDashboard(Context ctx) {
        String script =
                "echo \"DFPS=$(cat " + NODE_DYNAMIC_FPS + " 2>/dev/null)\"\n"
                        + "if [ -r " + NODE_DBV_PRIMARY + " ]; then\n"
                        + "  echo \"DBV=$(cat " + NODE_DBV_PRIMARY + " 2>/dev/null)\"\n"
                        + "  echo \"DBV_SRC=panel0-backlight/brightness\"\n"
                        + "elif [ -r " + NODE_DBV_CLONE + " ]; then\n"
                        + "  echo \"DBV=$(cat " + NODE_DBV_CLONE + " 2>/dev/null)\"\n"
                        + "  echo \"DBV_SRC=panel0-backlight/brightness_clone\"\n"
                        + "else\n"
                        + "  echo \"DBV=N/A\"\n"
                        + "  echo \"DBV_SRC=未讀到節點\"\n"
                        + "fi\n"
                        + "TH=\"\"\n"
                        + "for z in /sys/class/thermal/thermal_zone*; do\n"
                        + "  [ -r \"$z/type\" ] && [ -r \"$z/temp\" ] || continue\n"
                        + "  zt=$(cat \"$z/type\" 2>/dev/null)\n"
                        + "  case \"$zt\" in *skin*|*quiet*|*battery*|*xo_therm*|*shell*) ;;\n"
                        + "    *) continue ;;\n"
                        + "  esac\n"
                        + "  zv=$(cat \"$z/temp\" 2>/dev/null)\n"
                        + "  [ -n \"$zv\" ] && TH=\"${TH}${zt}:${zv}; \"\n"
                        + "done\n"
                        + "echo \"THERM=${TH}\"\n";
        SuExecutor.Result res = SuExecutor.execRoot(script, 10_000L);
        String dfps = "未讀到（安全降級）";
        String dbv = "未讀到";
        String dbvSrc = "無可讀節點";
        String thermRaw = "";

        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\\r?\\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("DFPS".equals(k) && !v.isEmpty()) dfps = v + " Hz";
                else if ("DBV".equals(k) && !v.isEmpty()) dbv = v;
                else if ("DBV_SRC".equals(k) && !v.isEmpty()) dbvSrc = v;
                else if ("THERM".equals(k)) thermRaw = v;
            }
        }

        String thermFmt = formatThermalSummary(thermRaw);
        DcStatus dc = probeDcStatus(ctx);
        String boledText = dc.logcatDcValue == 1
                ? ("DC:1" + (dc.logcatTimestamp.isEmpty() ? "" : " (" + dc.logcatTimestamp + ")"))
                : (dc.logcatDcValue == 0
                ? ("DC:0 / PWM" + (dc.logcatTimestamp.isEmpty() ? "" : " (" + dc.logcatTimestamp + ")"))
                : "logcat 無最新紀錄（唯讀）");
        return new DisplayDashboard(dfps, dbv, dbvSrc, boledText, thermFmt, dc);
    }

    private static String formatThermalSummary(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "無可讀溫度區段";
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (String pair : raw.split(";")) {
            String t = pair.trim();
            if (t.isEmpty() || !t.contains(":")) continue;
            String[] kv = t.split(":", 2);
            try {
                float val = Float.parseFloat(kv[1].trim());
                float c = Math.abs(val) > 200f ? (val / 1000.0f) : val;
                if (out.length() > 0) out.append(" · ");
                out.append(kv[0].trim()).append(' ').append(String.format(Locale.US, "%.1f°C", c));
                count++;
                if (count >= 3) break;
            } catch (NumberFormatException ignored) {
            }
        }
        return out.length() == 0 ? "無可讀溫度區段" : out.toString();
    }

    public static final String NODE_DISP_PARAM_0 = "/sys/class/mi_display/disp-DSI-0/disp_param";
    public static final String NODE_DISP_PARAM_1 = "/sys/class/mi_display/disp-DSI-1/disp_param";
    public static final String HBM_WARNING = "純手動控制，請留意溫度與螢幕烙印";

    public static ToggleResult writeDispParam(String payload) {
        if (!"1 1".equals(payload) && !"1 0".equals(payload)
                && !"28 1".equals(payload) && !"28 0".equals(payload)
                && !"8 1".equals(payload) && !"8 0".equals(payload)) {
            return new ToggleResult(false, true, false, "拒絕未驗證之 disp_param 參數：" + payload);
        }
        String cmd = "if [ -w " + NODE_DISP_PARAM_0 + " ]; then printf '%s\\n' "
                + SuExecutor.shellQuote(payload) + " > " + NODE_DISP_PARAM_0 + " && echo DSI0; "
                + "elif [ -w " + NODE_DISP_PARAM_1 + " ]; then printf '%s\\n' "
                + SuExecutor.shellQuote(payload) + " > " + NODE_DISP_PARAM_1 + " && echo DSI1; "
                + "else echo NONE; fi";
        SuExecutor.Result res = SuExecutor.execRoot(cmd, 6_000L);
        String out = res.stdout != null ? res.stdout.trim() : "";
        if (res.ok && (out.contains("DSI0") || out.contains("DSI1"))) {
            return new ToggleResult(true, false, payload.endsWith(" 1"), "已寫入 " + out + " disp_param=" + payload);
        }
        return new ToggleResult(false, true, false, "未偵測到可寫之 disp-DSI-0/1/disp_param 節點");
    }

    public static ToggleResult setHbmEnabled(boolean enable) {
        return writeDispParam(enable ? "1 1" : "1 0");
    }

    public static ToggleResult setCabcEnabled(boolean enable) {
        return writeDispParam(enable ? "28 1" : "28 0");
    }

    public static ToggleResult setHardwareDcEnabled(boolean enable) {
        return writeDispParam(enable ? "8 1" : "8 0");
    }

    public static void openSystemDisplaySettings(Context ctx) {
        try {
            Intent intent = new Intent(Settings.ACTION_DISPLAY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }
}
