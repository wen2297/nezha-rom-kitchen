package com.nezha.control;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One-shot self-deployment helper for built-in ROM KSU boot scripts.
 *
 * Clean flashing wipes `/data/adb/`. Since `setup_nezha_control.sh` bundles the 5
 * one-shot boot scripts under `/system_ext/etc/nezha/ksu_boot/` (fallback `/system/etc/nezha/ksu_boot/`),
 * this helper automatically installs or updates missing/outdated scripts into
 * `/data/adb/post-fs-data.d/` and `/data/adb/service.d/` (`0755`) once Root is granted,
 * with zero background polling and zero PC ADB dependency.
 */
public final class BootScriptSyncHelper {

    public static final String ROM_DIR_PRIMARY = "/system_ext/etc/nezha/ksu_boot";
    public static final String ROM_DIR_FALLBACK = "/system/etc/nezha/ksu_boot";

    public static final String[] POST_FS_SCRIPTS = {
            "nezha_zram_early.sh",
            "nezha_upgrade_cleaner.sh"
    };

    public static final String[] SERVICE_D_SCRIPTS = {
            "nezha_hw_boot.sh",
            "nezha_firewall_boot.sh"
    };

    public static final int TOTAL_SCRIPTS = POST_FS_SCRIPTS.length + SERVICE_D_SCRIPTS.length;

    private static final AtomicBoolean sSyncedThisProcess = new AtomicBoolean(false);

    private BootScriptSyncHelper() {
    }

    /**
     * Build POSIX sh snippet that ensures all 4 built-in boot scripts are synced into /data/adb/
     * (writes only when missing or content differs via `cmp -s` to prevent flash wear),
     * cleans up the retired redundant `nezha_tw_tweaks_boot.sh`, and echoes
     * `BOOT_SYNC=<installed_count>/<total>:<updated_count>`.
     */
    public static String buildSyncShellSnippet(boolean applyLiveIfUpdated) {
        StringBuilder sb = new StringBuilder();
        sb.append("SRC_DIR=\"\"\n");
        sb.append("if [ -d ").append(ROM_DIR_PRIMARY).append(" ]; then SRC_DIR=").append(ROM_DIR_PRIMARY)
                .append("; elif [ -d ").append(ROM_DIR_FALLBACK).append(" ]; then SRC_DIR=").append(ROM_DIR_FALLBACK).append("; fi\n");
        sb.append("INST=0; UPD=0\n");
        sb.append("if [ -d /data/adb ]; then\n");
        sb.append("  mkdir -p /data/adb/post-fs-data.d /data/adb/service.d 2>/dev/null || true\n");
        sb.append("  rm -f /data/adb/service.d/nezha_tw_tweaks_boot.sh 2>/dev/null || true\n");
        for (String s : POST_FS_SCRIPTS) {
            appendOneSync(sb, "/data/adb/post-fs-data.d", s);
        }
        for (String s : SERVICE_D_SCRIPTS) {
            appendOneSync(sb, "/data/adb/service.d", s);
        }
        if (applyLiveIfUpdated) {
            sb.append("  if [ \"$UPD\" -gt 0 ] && [ -x /data/adb/service.d/nezha_hw_boot.sh ]; then\n");
            sb.append("    NEZHA_DRY_RUN=1 sh /data/adb/service.d/nezha_hw_boot.sh >/dev/null 2>&1 || true\n");
            sb.append("  fi\n");
        }
        sb.append("fi\n");
        sb.append("echo \"BOOT_SYNC=${INST}/").append(TOTAL_SCRIPTS).append(":${UPD}\"\n");
        return sb.toString();
    }

    private static void appendOneSync(StringBuilder sb, String dstDir, String name) {
        String dst = dstDir + "/" + name;
        sb.append("  if [ -n \"$SRC_DIR\" ] && [ -f \"$SRC_DIR/").append(name).append("\" ]; then\n");
        sb.append("    if [ ! -f \"").append(dst).append("\" ] || ! cmp -s \"$SRC_DIR/").append(name).append("\" \"").append(dst).append("\"; then\n");
        sb.append("      cp \"$SRC_DIR/").append(name).append("\" \"").append(dst).append("\" 2>/dev/null && chmod 0755 \"").append(dst).append("\" && UPD=$((UPD+1))\n");
        sb.append("    elif [ ! -x \"").append(dst).append("\" ]; then\n");
        sb.append("      chmod 0755 \"").append(dst).append("\" 2>/dev/null || true\n");
        sb.append("    fi\n");
        sb.append("  fi\n");
        sb.append("  [ -x \"").append(dst).append("\" ] && INST=$((INST+1))\n");
    }

    public static void ensureSyncedOncePerProcess(boolean applyLiveIfUpdated) {
        if (sSyncedThisProcess.compareAndSet(false, true)) {
            syncBuiltInScripts(applyLiveIfUpdated);
        }
    }

    public static OpResult syncBuiltInScripts(boolean forceApplyLive) {
        String script = buildSyncShellSnippet(!forceApplyLive)
                + (forceApplyLive
                ? "if [ -x /data/adb/service.d/nezha_hw_boot.sh ]; then NEZHA_DRY_RUN=1 sh /data/adb/service.d/nezha_hw_boot.sh >/dev/null 2>&1 && echo LIVE_OK; fi\n"
                : "");
        SuExecutor.Result r = SuExecutor.execRoot(script);
        if (!r.ok) {
            return new OpResult(false, "同步開機腳本失敗（請確認已授權 Root）");
        }
        String summary = parseSyncTag(r.stdout);
        boolean live = r.stdout != null && r.stdout.contains("LIVE_OK");
        return new OpResult(
                true,
                "開機腳本同步完成（" + summary + (live ? "，已即時套用硬體／網路調校" : "") + "）"
        );
    }

    public static String parseSyncTag(String stdout) {
        if (stdout != null) {
            for (String line : stdout.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("BOOT_SYNC=")) {
                    String payload = t.substring("BOOT_SYNC=".length());
                    String[] parts = payload.split(":");
                    String count = parts.length > 0 ? parts[0] : ("0/" + TOTAL_SCRIPTS);
                    int upd = 0;
                    if (parts.length > 1) {
                        try {
                            upd = Integer.parseInt(parts[1]);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    return upd > 0 ? ("已部署 " + count + " 支，本次更新 " + upd + " 支") : ("已就緒 " + count + " 支");
                }
            }
        }
        return "狀態未知";
    }
}
