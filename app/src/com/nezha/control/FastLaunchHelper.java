package com.nezha.control;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 100% ROM-Native App Fast-Launch & Game Loading Optimizer
 * (zero background service, zero polling, genuine ART + cache + I/O acceleration).
 *
 * Manages:
 *   1. Hot-launch background cache limit (`activity_manager/max_cached_processes`: 32 / 48 / 64)
 *   2. Priority App & Game Boost List (`pm compile` + `deviceidle whitelist` + `appops RUN_IN_BACKGROUND`)
 *   3. UFS storage `read_ahead_kb` tuning (256 / 512 / 1024 KB) with automatic conflict
 *      detection & yield to `/data/adb/modules/nezha_tuner`.
 */
public final class FastLaunchHelper {

    public static final String SECURE_KEY_FAST_PKGS = "nezha_fast_launch_pkgs";
    public static final String NEZHA_TUNER_MODULE_DIR = "/data/adb/modules/nezha_tuner";

    public static final int[] CACHED_PROC_OPTIONS = {32, 48, 64};
    public static final int[] READ_AHEAD_OPTIONS = {256, 512, 1024};

    public static final class SelectableApp {
        public final String label;
        public final String packageName;
        public final boolean systemApp;

        public SelectableApp(String label, String packageName, boolean systemApp) {
            this.label = label;
            this.packageName = packageName;
            this.systemApp = systemApp;
        }
    }

    private FastLaunchHelper() {
    }

    public static boolean isValidCachedProcs(int limit) {
        for (int opt : CACHED_PROC_OPTIONS) {
            if (opt == limit) return true;
        }
        return false;
    }

    public static boolean isValidReadAheadKb(int kb) {
        for (int opt : READ_AHEAD_OPTIONS) {
            if (opt == kb) return true;
        }
        return false;
    }

    /**
     * Read active `activity_manager/max_cached_processes` (returns -1 if stock default unset).
     */
    public static int readCurrentMaxCachedProcesses() {
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "device_config get activity_manager max_cached_processes 2>/dev/null"
        );
        if (res.ok && res.stdout != null) {
            String raw = res.stdout.trim();
            if (!raw.isEmpty() && !"null".equalsIgnoreCase(raw)) {
                try {
                    return Integer.parseInt(raw);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return PrivilegedHelper.getPropInt(NezhaProps.PROP_MAX_CACHED_PROCS, 0);
    }

    public static boolean applyMaxCachedProcesses(int limit) {
        if (!isValidCachedProcs(limit)) {
            return false;
        }
        String cmd = "device_config set_sync_disabled_for_tests persistent\n"
                + "device_config put activity_manager max_cached_processes " + limit + "\n"
                + "setprop " + NezhaProps.PROP_MAX_CACHED_PROCS + " " + limit + "\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    public static boolean resetMaxCachedProcesses() {
        String cmd = "device_config delete activity_manager max_cached_processes 2>/dev/null || true\n"
                + "setprop " + NezhaProps.PROP_MAX_CACHED_PROCS + " 0\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    public static Set<String> readBoostList(Context ctx) {
        Set<String> pkgs = new LinkedHashSet<>();
        String raw = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_FAST_PKGS, "");
        if (raw == null || raw.trim().isEmpty()) {
            return pkgs;
        }
        for (String tok : raw.trim().split(",")) {
            String p = tok.trim();
            if (ArtOptimizerHelper.isSafePackageName(p)) {
                pkgs.add(p);
            }
        }
        return pkgs;
    }

    public static boolean saveBoostList(Context ctx, Set<String> pkgs) {
        List<String> clean = new ArrayList<>();
        if (pkgs != null) {
            for (String p : pkgs) {
                if (p != null && ArtOptimizerHelper.isSafePackageName(p.trim())) {
                    clean.add(p.trim());
                }
            }
        }
        String joined = String.join(",", clean);
        return PrivilegedHelper.putSetting(ctx, "secure", SECURE_KEY_FAST_PKGS, joined);
    }

    /**
     * Execute full priority optimization on selected Apps/Games:
     *   1. `pm compile -m <mode> -f <pkg>` (speed-profile or speed)
     *   2. `dumpsys deviceidle whitelist +<pkg>`
     *   3. `cmd appops set <pkg> RUN_IN_BACKGROUND allow`
     *   4. `cmd appops set <pkg> RUN_ANY_IN_BACKGROUND allow`
     */
    public static ArtOptimizerHelper.OptimizeResult boostSelectedPackages(
            Set<String> pkgs,
            String compileMode,
            ArtOptimizerHelper.ArtTaskController ctrl,
            ArtOptimizerHelper.ProgressListener listener
    ) {
        if (pkgs == null || pkgs.isEmpty()) {
            return new ArtOptimizerHelper.OptimizeResult(false, false, "請先勾選至少一個常用 App 或遊戲");
        }
        String mode = ArtOptimizerHelper.MODE_SPEED.equals(compileMode)
                ? ArtOptimizerHelper.MODE_SPEED
                : ArtOptimizerHelper.MODE_SPEED_PROFILE;
        if (ctrl == null) ctrl = new ArtOptimizerHelper.ArtTaskController();
        ctrl.reset();

        List<String> targets = new ArrayList<>();
        for (String p : pkgs) {
            if (p != null && ArtOptimizerHelper.isSafePackageName(p.trim())) {
                targets.add(p.trim());
            }
        }
        if (targets.isEmpty()) {
            return new ArtOptimizerHelper.OptimizeResult(false, false, "勾選清單內無有效套件名稱");
        }

        int total = targets.size();
        int okCount = 0;
        for (int i = 0; i < total; i++) {
            if (ctrl.isCancelled()) {
                return new ArtOptimizerHelper.OptimizeResult(false, true, "使用者已中止執行");
            }
            String pkg = targets.get(i);
            if (listener != null) {
                listener.onStep("[" + (i + 1) + "/" + total + "] 滿血加速：" + pkg);
            }
            String compileCmd = "pm compile -m " + mode + " -f " + pkg;
            if (listener != null) listener.onLog("$ " + compileCmd);
            int cRc = ArtOptimizerHelper.runLongRootCommand(compileCmd, ctrl, listener, 10);
            if (ctrl.isCancelled()) {
                return new ArtOptimizerHelper.OptimizeResult(false, true, "使用者已中止執行");
            }
            if (cRc == 0) {
                if (listener != null) listener.onLog("[OK] pm compile (" + mode + ") -> " + pkg);
            } else {
                if (listener != null) listener.onLog("[WARN] pm compile 退出碼 " + cRc + " (" + pkg + ")");
            }

            String keepAliveCmd = "dumpsys deviceidle whitelist +" + pkg + "\n"
                    + "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow\n"
                    + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow\n";
            if (listener != null) listener.onLog("$ deviceidle whitelist + & appops allow -> " + pkg);
            PrivilegedHelper.ExecResult opRes = PrivilegedHelper.execRoot(keepAliveCmd);
            if (opRes.ok) {
                okCount++;
                if (listener != null) listener.onLog("[OK] 已加入待命豁免與背景保活：" + pkg);
            } else {
                if (listener != null) listener.onLog("[WARN] 背景豁免部分失敗：" + pkg + " (" + opRes.stderr + ")");
            }
        }
        return new ArtOptimizerHelper.OptimizeResult(
                okCount == total,
                false,
                "已完成 " + okCount + "/" + total + " 個 App 滿血快開與背景保活（" + mode + "）"
        );
    }

    /**
     * Restore battery optimization / background limits for selected packages.
     */
    public static IntegrityHelper.OpResult restoreExemptions(Set<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) {
            return new IntegrityHelper.OpResult(false, "請先勾選要還原豁免的 App");
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String p : pkgs) {
            if (p == null) continue;
            String pkg = p.trim();
            if (!ArtOptimizerHelper.isSafePackageName(pkg)) continue;
            sb.append("dumpsys deviceidle whitelist -").append(pkg).append(" 2>/dev/null || true\n");
            sb.append("cmd appops set ").append(pkg).append(" RUN_IN_BACKGROUND default 2>/dev/null || true\n");
            sb.append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND default 2>/dev/null || true\n");
            count++;
        }
        if (count == 0) {
            return new IntegrityHelper.OpResult(false, "無有效套件可還原");
        }
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(sb.toString());
        return new IntegrityHelper.OpResult(
                res.ok,
                res.ok ? ("已移除 " + count + " 個 App 的待命與背景豁免（恢復系統省電控管）") : ("還原失敗：" + res.stderr)
        );
    }

    /**
     * Conflict detection for `/data/adb/modules/nezha_tuner`.
     * Returns true ONLY when the module directory exists AND neither `disable` nor `remove` flag is set.
     */
    public static boolean isNezhaTunerModuleActive() {
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "[ -d '" + NEZHA_TUNER_MODULE_DIR + "' ] "
                        + "&& [ ! -f '" + NEZHA_TUNER_MODULE_DIR + "/disable' ] "
                        + "&& [ ! -f '" + NEZHA_TUNER_MODULE_DIR + "/remove' ] "
                        + "&& echo 1 || echo 0"
        );
        return res.ok && "1".equals(res.stdout.trim());
    }

    public static int readCurrentUfsReadAheadKb() {
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "for f in /sys/block/sda/queue/read_ahead_kb /sys/block/sd*/queue/read_ahead_kb; do "
                        + "if [ -r \"$f\" ]; then cat \"$f\"; break; fi; done"
        );
        if (res.ok && res.stdout != null) {
            try {
                return Integer.parseInt(res.stdout.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    public static IntegrityHelper.OpResult applyUfsReadAheadKb(int kb, boolean forceOverride) {
        if (!isValidReadAheadKb(kb)) {
            return new IntegrityHelper.OpResult(false, "不支援的預讀值（僅限 256 / 512 / 1024 KB）");
        }
        if (!forceOverride && isNezhaTunerModuleActive()) {
            return new IntegrityHelper.OpResult(
                    false,
                    "偵測到 NezhaTuner 內核調校模組，建議由內核接管以避免重複寫入；若仍要手動覆寫請先勾選確認。"
            );
        }
        String cmd = "applied=0\n"
                + "for f in /sys/block/sd*/queue/read_ahead_kb /sys/block/dm-*/queue/read_ahead_kb; do\n"
                + "  if [ -w \"$f\" ]; then\n"
                + "    echo " + kb + " > \"$f\" 2>/dev/null && applied=$((applied+1))\n"
                + "  fi\n"
                + "done\n"
                + "setprop " + NezhaProps.PROP_UFS_READ_AHEAD + " " + kb + "\n"
                + "echo \"$applied\"\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(cmd);
        int cnt = 0;
        try {
            cnt = Integer.parseInt(res.stdout.trim());
        } catch (NumberFormatException ignored) {
        }
        if (res.ok && cnt > 0) {
            return new IntegrityHelper.OpResult(true, "已單次套用 UFS read_ahead_kb=" + kb + " KB（共 " + cnt + " 個裝置節點）");
        }
        return new IntegrityHelper.OpResult(false, "找不到可寫入的 UFS queue/read_ahead_kb 節點");
    }

    public static boolean isFastBootApplyEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_FAST_BOOT_APPLY, false);
    }

    public static boolean setFastBootApplyEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_FAST_BOOT_APPLY, enable ? "1" : "0");
    }

    /**
     * One-shot boot apply invoked from BatteryWatchdogReceiver (ACTION_BOOT_COMPLETED).
     * Automatically yields UFS read_ahead_kb if nezha_tuner module is active.
     */
    public static void applySavedConfigOnBoot(Context ctx) {
        if (!isFastBootApplyEnabled()) {
            return;
        }
        int cachedProcs = PrivilegedHelper.getPropInt(NezhaProps.PROP_MAX_CACHED_PROCS, 0);
        if (isValidCachedProcs(cachedProcs)) {
            applyMaxCachedProcesses(cachedProcs);
        }
        int ufsKb = PrivilegedHelper.getPropInt(NezhaProps.PROP_UFS_READ_AHEAD, 0);
        if (isValidReadAheadKb(ufsKb) && !isNezhaTunerModuleActive()) {
            applyUfsReadAheadKb(ufsKb, false);
        }
    }

    public static List<SelectableApp> listLaunchableApps(Context ctx) {
        List<SelectableApp> list = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo ai : installed) {
                if ("com.nezha.control".equals(ai.packageName)) continue;
                boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (sys && pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString().trim() : ai.packageName;
                list.add(new SelectableApp(label, ai.packageName, sys));
            }
            Collections.sort(list, (a, b) -> {
                if (a.systemApp != b.systemApp) return a.systemApp ? 1 : -1;
                return a.label.compareToIgnoreCase(b.label);
            });
        } catch (Throwable ignored) {
        }
        return list;
    }
}
