package com.nezha.control;

/**
 * Low-level Network / Taiwan CHT CGNAT / ADIOS I/O / Early ZRAM Tuning Helper.
 * All changes apply via one-shot boot scripts (zero background polling).
 */
public final class KernelTuningHelper {

    public static final String PROP_NET_CC_MODE = "persist.sys.nezha.net_cc_mode";
    public static final String PROP_NET_CGNAT_ENABLE = "persist.sys.nezha.net_cgnat_enable";
    public static final String PROP_NET_KEEPALIVE_TIME = "persist.sys.nezha.net_keepalive_time";
    public static final String PROP_IO_ADIOS_ENABLE = "persist.sys.nezha.io_adios_enable";
    public static final String PROP_ZRAM_ALGO = "persist.sys.nezha.zram_algo";
    public static final String PROP_AOSP_SMOOTH = "persist.sys.nezha.aosp_smooth";

    public static final String ZRAM_STATUS_FILE = "/data/adb/nezha_zram_status";
    public static final String HW_BOOT_SCRIPT = "/data/adb/service.d/nezha_hw_boot.sh";

    public static final String[] CC_MODES = {"bbr3", "cubic"};
    public static final int[] KEEPALIVE_OPTIONS = {240, 300, 480};
    public static final String[] ZRAM_ALGOS = {"lz4", "lzo-rle", "zstd", "stock"};

    private KernelTuningHelper() {
    }

    public static boolean isValidCcMode(String mode) {
        return "bbr3".equals(mode) || "cubic".equals(mode);
    }

    public static boolean isValidKeepalive(int sec) {
        return sec == 240 || sec == 300 || sec == 480;
    }

    public static boolean isValidZramAlgo(String algo) {
        for (String a : ZRAM_ALGOS) {
            if (a.equals(algo)) return true;
        }
        return false;
    }

    public static String getNetCcMode() {
        String v = PrivilegedHelper.getProp(PROP_NET_CC_MODE, "bbr3");
        return isValidCcMode(v) ? v : "bbr3";
    }

    public static boolean isCgnatEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(PROP_NET_CGNAT_ENABLE, "1"));
    }

    public static int getKeepaliveTime() {
        int sec = PrivilegedHelper.getPropInt(PROP_NET_KEEPALIVE_TIME, 240);
        return isValidKeepalive(sec) ? sec : 240;
    }

    public static boolean isAdiosEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(PROP_IO_ADIOS_ENABLE, "1"));
    }

    public static String getZramAlgo() {
        String v = PrivilegedHelper.getProp(PROP_ZRAM_ALGO, "lz4");
        return isValidZramAlgo(v) ? v : "lz4";
    }

    public static String readZramStatus() {
        SuExecutor.Result r = SuExecutor.execRoot("cat " + ZRAM_STATUS_FILE + " 2>/dev/null || echo unknown");
        String raw = (r.ok && r.stdout != null) ? r.stdout.trim() : "unknown";
        return raw.isEmpty() ? "unknown" : raw;
    }

    public static OpResult setNetCcMode(String mode) {
        if (!isValidCcMode(mode)) {
            return new OpResult(false, "不合法的 TCP 擁塞控制模式");
        }
        PrivilegedHelper.setProp(PROP_NET_CC_MODE, mode);
        String msg = applyLiveHardwareBootScript();
        return new OpResult(true, "已切換網路模式：" + ("bbr3".equals(mode) ? "BBRv3/BBR + fq" : "CUBIC + fq_codel") + msg);
    }

    public static OpResult setCgnatEnabled(boolean enable) {
        PrivilegedHelper.setProp(PROP_NET_CGNAT_ENABLE, enable ? "1" : "0");
        String msg = applyLiveHardwareBootScript();
        return new OpResult(true, "中華電信 CGNAT / 464XLAT 優化已" + (enable ? "開啟" : "還原原廠") + msg);
    }

    public static OpResult setKeepaliveTime(int sec) {
        if (!isValidKeepalive(sec)) {
            return new OpResult(false, "Keepalive 僅限 240 / 300 / 480 秒");
        }
        PrivilegedHelper.setProp(PROP_NET_KEEPALIVE_TIME, String.valueOf(sec));
        String msg = applyLiveHardwareBootScript();
        return new OpResult(true, "TCP Keepalive 已設為 " + sec + "s" + msg);
    }

    public static OpResult setAdiosEnabled(boolean enable) {
        PrivilegedHelper.setProp(PROP_IO_ADIOS_ENABLE, enable ? "1" : "0");
        String msg = applyLiveHardwareBootScript();
        return new OpResult(true, "ADIOS I/O 排程器已" + (enable ? "開啟" : "還原原廠") + msg);
    }

    public static OpResult setZramAlgo(String algo) {
        if (!isValidZramAlgo(algo)) {
            return new OpResult(false, "不支援的 ZRAM 演算法");
        }
        PrivilegedHelper.setProp(PROP_ZRAM_ALGO, algo);
        return new OpResult(true, "已設定 ZRAM 演算法為 " + algo + "（下次重開機 post-fs-data 生效，不執行 swapoff）");
    }

    public static boolean isAospSmoothEnabled() {
        return "1".equals(PrivilegedHelper.getProp(PROP_AOSP_SMOOTH, "0"));
    }

    public static OpResult setAospSmoothMode(boolean enable) {
        String cmd;
        if (enable) {
            cmd = "setprop " + PROP_AOSP_SMOOTH + " 1\n"
                    + "settings put global disable_window_blurs 1\n"
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '18\\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '5\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/sf/cpu.uclamp.min ] && printf '15\\n' > /dev/cpuctl/sf/cpu.uclamp.min 2>/dev/null || true\n"
                    + "settings put system min_refresh_rate 60.0 && settings put system peak_refresh_rate 120.0";
        } else {
            cmd = "setprop " + PROP_AOSP_SMOOTH + " 0\n"
                    + "settings put global disable_window_blurs 0\n"
                    + "if [ \"$(getprop persist.sys.nezha.uclamp_smooth 2>/dev/null)\" = \"1\" ]; then TOP_VAL=10; else TOP_VAL=0; fi\n"
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '%s\\n' \"$TOP_VAL\" > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '0\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/sf/cpu.uclamp.min ] && printf '0\\n' > /dev/cpuctl/sf/cpu.uclamp.min 2>/dev/null || true\n"
                    + "settings delete system min_refresh_rate >/dev/null 2>&1 || true";
        }
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "套用失敗：" + (r.stderr != null && !r.stderr.trim().isEmpty() ? r.stderr.trim() : "需要 Root 權限"));
        }
        return new OpResult(true, enable
                ? "已啟用類原生極致順滑模式（免重開機即時生效）"
                : "已關閉類原生極致順滑模式並還原設定");
    }

    private static String applyLiveHardwareBootScript() {
        String cmd = "if [ ! -f " + HW_BOOT_SCRIPT + " ]; then\n"
                + BootScriptSyncHelper.buildSyncShellSnippet(false)
                + "fi\n"
                + "if [ -f " + HW_BOOT_SCRIPT + " ]; then NEZHA_DRY_RUN=1 sh " + HW_BOOT_SCRIPT + " && echo APPLIED; fi";
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        return (r.ok && r.stdout != null && r.stdout.contains("APPLIED")) ? "（已即時套用）" : "（將於下次開機套用）";
    }
}
