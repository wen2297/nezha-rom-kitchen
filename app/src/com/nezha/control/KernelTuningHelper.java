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
    public static final String HW_BACKUP_DIR = "/data/adb/nezha_hw_backup";

    public static final String UCLAMP_TOP_MIN = "/dev/cpuctl/top-app/cpu.uclamp.min";
    public static final String UCLAMP_TOP_LATENCY = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
    public static final String UCLAMP_FG_MIN = "/dev/cpuctl/foreground/cpu.uclamp.min";
    public static final String UCLAMP_BG_MAX = "/dev/cpuctl/background/cpu.uclamp.max";
    public static final String UCLAMP_SF_MIN = "/dev/cpuctl/sf/cpu.uclamp.min";
    public static final String UCLAMP_DISPLAY_MIN = "/dev/cpuctl/display/cpu.uclamp.min";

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

    public static String writeUclampSnippet(String path, String val) {
        return "[ -w " + path + " ] && printf '" + val + "\\n' > " + path + " 2>/dev/null || true\n";
    }

    public static String restoreUclampFromBackupSnippet(String backupName, String path) {
        String bk = HW_BACKUP_DIR + "/" + backupName;
        return "[ -f " + bk + " ] && [ -w " + path + " ] && cat " + bk + " > " + path + " 2>/dev/null || true\n";
    }

    private static String writeSfUclampSnippet(int pct, int utilMin) {
        return "if [ -w " + UCLAMP_SF_MIN + " ]; then\n"
                + "  echo " + pct + " > " + UCLAMP_SF_MIN + " 2>/dev/null || true\n"
                + "elif [ -w " + UCLAMP_DISPLAY_MIN + " ]; then\n"
                + "  echo " + pct + " > " + UCLAMP_DISPLAY_MIN + " 2>/dev/null || true\n"
                + "elif command -v uclampset >/dev/null 2>&1; then\n"
                + "  SF_PID=\"$(pidof surfaceflinger 2>/dev/null | awk '{print $1}')\"\n"
                + "  [ -n \"$SF_PID\" ] && uclampset -p \"$SF_PID\" -m " + utilMin + " 2>/dev/null || true\n"
                + "fi\n";
    }

    public static OpResult setAospSmoothMode(boolean enable) {
        final boolean keepLtpo = isAospSmoothLtpoEnabled();
        String cmd;
        if (enable) {
            cmd = "setprop " + PROP_AOSP_SMOOTH + " 1\n"
                    + "settings put global disable_window_blurs 1\n"
                    + writeUclampSnippet(UCLAMP_TOP_MIN, keepLtpo ? "12" : "18")
                    + writeUclampSnippet(UCLAMP_TOP_LATENCY, "1")
                    + writeUclampSnippet(UCLAMP_FG_MIN, "5")
                    + writeUclampSnippet(UCLAMP_BG_MAX, "50")
                    + writeSfUclampSnippet(15, 150)
                    + (keepLtpo
                        ? "settings delete system min_refresh_rate >/dev/null 2>&1 || true\n"
                        : "settings put system min_refresh_rate 60.0\n")
                    + "settings put system peak_refresh_rate 120.0";
        } else {
            cmd = "setprop " + PROP_AOSP_SMOOTH + " 0\n"
                    + "settings put global disable_window_blurs 0\n"
                    + "U_SM=\"$(getprop persist.sys.nezha.uclamp_smooth 2>/dev/null)\"\n"
                    + "if [ -z \"$U_SM\" ] || [ \"$U_SM\" = \"1\" ]; then\n"
                    + "  " + writeUclampSnippet(UCLAMP_TOP_MIN, "10")
                    + "  " + writeUclampSnippet(UCLAMP_FG_MIN, "5")
                    + "else\n"
                    + "  " + restoreUclampFromBackupSnippet("uclamp_top_app_min", UCLAMP_TOP_MIN)
                    + "  " + restoreUclampFromBackupSnippet("uclamp_fg_min", UCLAMP_FG_MIN)
                    + "fi\n"
                    + writeSfUclampSnippet(0, 0)
                    + "settings delete system min_refresh_rate >/dev/null 2>&1 || true";
        }
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "套用失敗：" + (r.stderr != null && !r.stderr.trim().isEmpty() ? r.stderr.trim() : "需要 Root 權限"));
        }
        return new OpResult(true, enable
                ? (keepLtpo
                    ? "已啟用類原生極致順滑（保留 LTPO 1Hz 省電，即時生效）"
                    : "已啟用類原生極致順滑（60–120Hz 鎖定，即時生效）")
                : "已關閉類原生極致順滑模式並還原設定");
    }

    public static boolean isAospSmoothLtpoEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_AOSP_SMOOTH_LTPO, "1"));
    }

    public static OpResult setAospSmoothLtpoEnabled(boolean keepLtpo) {
        if (!PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_SMOOTH_LTPO, keepLtpo ? "1" : "0")) {
            return new OpResult(false, "設定失敗（需要 Root 權限）");
        }
        if (isAospSmoothEnabled()) {
            return setAospSmoothMode(true);
        }
        return new OpResult(true, keepLtpo
                ? "已設定類原生模式保留 LTPO 1Hz 省電"
                : "已設定類原生模式鎖定 60–120Hz");
    }

    public static boolean isAospMemIoEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_AOSP_MEM_IO, "1"));
    }

    public static OpResult setAospMemIoMode(boolean enable) {
        String cmd;
        if (enable) {
            cmd = "setprop " + NezhaProps.PROP_AOSP_MEM_IO + " 1\n"
                    + "mkdir -p " + HW_BACKUP_DIR + " 2>/dev/null || true\n"
                    + "[ ! -f " + HW_BACKUP_DIR + "/sysctl_vm_swappiness ] && [ -r /proc/sys/vm/swappiness ] && cat /proc/sys/vm/swappiness > " + HW_BACKUP_DIR + "/sysctl_vm_swappiness 2>/dev/null || true\n"
                    + "[ ! -f " + HW_BACKUP_DIR + "/sysctl_vm_dirty_bg_ratio ] && [ -r /proc/sys/vm/dirty_background_ratio ] && cat /proc/sys/vm/dirty_background_ratio > " + HW_BACKUP_DIR + "/sysctl_vm_dirty_bg_ratio 2>/dev/null || true\n"
                    + "[ ! -f " + HW_BACKUP_DIR + "/sysctl_vm_dirty_ratio ] && [ -r /proc/sys/vm/dirty_ratio ] && cat /proc/sys/vm/dirty_ratio > " + HW_BACKUP_DIR + "/sysctl_vm_dirty_ratio 2>/dev/null || true\n"
                    + "[ ! -f " + HW_BACKUP_DIR + "/sysctl_vm_dirty_writeback ] && [ -r /proc/sys/vm/dirty_writeback_centisecs ] && cat /proc/sys/vm/dirty_writeback_centisecs > " + HW_BACKUP_DIR + "/sysctl_vm_dirty_writeback 2>/dev/null || true\n"
                    + "sysctl -w vm.swappiness=35 vm.dirty_background_ratio=5 vm.dirty_ratio=15 vm.dirty_writeback_centisecs=300 >/dev/null 2>&1 || true\n"
                    + "settings put global enable_back_animation 1 >/dev/null 2>&1 || true";
        } else {
            cmd = "setprop " + NezhaProps.PROP_AOSP_MEM_IO + " 0\n"
                    + restoreUclampFromBackupSnippet("sysctl_vm_swappiness", "/proc/sys/vm/swappiness")
                    + restoreUclampFromBackupSnippet("sysctl_vm_dirty_bg_ratio", "/proc/sys/vm/dirty_background_ratio")
                    + restoreUclampFromBackupSnippet("sysctl_vm_dirty_ratio", "/proc/sys/vm/dirty_ratio")
                    + restoreUclampFromBackupSnippet("sysctl_vm_dirty_writeback", "/proc/sys/vm/dirty_writeback_centisecs");
        }
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "套用失敗（需要 Root 權限）");
        }
        return new OpResult(true, enable
                ? "已啟用大記憶體低交換 (swappiness=35) 與預測返回"
                : "已還原系統原廠記憶體與寫回參數");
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
