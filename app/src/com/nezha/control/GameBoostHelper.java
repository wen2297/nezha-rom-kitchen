package com.nezha.control;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Zero-standby-drain ROM-Native Game Loading & Page Cache Optimizer.
 *
 * Manages:
 *   1. Hot-launch background cache limit (`activity_manager/max_cached_processes`: 32 / 48 / 64)
 *   2. Android native Game Mode (`cmd game mode performance` / `standard` + optional `--fps 120`)
 *      plus optional `pm compile -m speed-profile -f` — strictly zero Doze whitelist or wake overrides
 *      so standby battery drain remains completely untouched.
 *   3. Page Cache (`vm.vfs_cache_pressure`: 60 / 100) and UFS storage `read_ahead_kb`
 *      (256 / 512 / 1024 KB) with automatic conflict detection & yield to `/data/adb/modules/nezha_tuner`.
 *   4. HyperOS Memory Extension inspection & quick jump to system settings.
 */
public final class GameBoostHelper {

    public static final String SECURE_KEY_GAME_PKGS = "nezha_game_boost_pkgs";
    private static final String LEGACY_SECURE_KEY_FAST_PKGS = "nezha_fast_launch_pkgs";
    public static final String NEZHA_TUNER_MODULE_DIR = "/data/adb/modules/nezha_tuner";

    public static final int[] CACHED_PROC_OPTIONS = {32, 48, 64};
    public static final int[] VFS_CACHE_PRESSURE_OPTIONS = {60, 100};
    public static final int VFS_CACHE_PRESSURE_RECOMMENDED = 60;
    public static final int VFS_CACHE_PRESSURE_STOCK = 100;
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

    public static final class MemoryExtStatus {
        public final boolean enabled;
        public final boolean known;
        public final String summary;

        public MemoryExtStatus(boolean enabled, boolean known, String summary) {
            this.enabled = enabled;
            this.known = known;
            this.summary = summary;
        }
    }

    private GameBoostHelper() {
    }

    public static boolean isValidCachedProcs(int limit) {
        for (int opt : CACHED_PROC_OPTIONS) {
            if (opt == limit) return true;
        }
        return false;
    }

    public static boolean isValidVfsCachePressure(int pressure) {
        for (int opt : VFS_CACHE_PRESSURE_OPTIONS) {
            if (opt == pressure) return true;
        }
        return false;
    }

    public static boolean isValidReadAheadKb(int kb) {
        for (int opt : READ_AHEAD_OPTIONS) {
            if (opt == kb) return true;
        }
        return false;
    }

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

    public static int readCurrentVfsCachePressure() {
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "cat /proc/sys/vm/vfs_cache_pressure 2>/dev/null"
        );
        if (res.ok && res.stdout != null) {
            try {
                return Integer.parseInt(res.stdout.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    public static IntegrityHelper.OpResult applyVfsCachePressure(int pressure, boolean forceOverride) {
        if (!isValidVfsCachePressure(pressure)) {
            return new IntegrityHelper.OpResult(false, "不支援的 vfs_cache_pressure 數值（僅限 60 / 100）");
        }
        if (!forceOverride && isNezhaTunerModuleActive()) {
            return new IntegrityHelper.OpResult(
                    false,
                    "偵測到 NezhaTuner 模組啟用中，建議由內核接管以避免雙邊搶寫；若仍要手動覆寫請先解鎖確認。"
            );
        }
        String cmd = "(sysctl -w vm.vfs_cache_pressure=" + pressure + " 2>/dev/null || echo "
                + pressure + " > /proc/sys/vm/vfs_cache_pressure) && setprop "
                + NezhaProps.PROP_VFS_CACHE_PRESSURE + " " + pressure;
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(cmd);
        if (res.ok) {
            return new IntegrityHelper.OpResult(true, "已套用 Page Cache 保留調校：vm.vfs_cache_pressure=" + pressure);
        }
        return new IntegrityHelper.OpResult(false, "套用 vm.vfs_cache_pressure 失敗：" + res.stderr);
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
                    "偵測到 NezhaTuner 模組啟用中，建議由內核接管以避免雙邊搶寫；若仍要手動覆寫請先解鎖確認。"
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

    public static Set<String> readGameList(Context ctx) {
        Set<String> pkgs = new LinkedHashSet<>();
        String raw = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_GAME_PKGS, "");
        if (raw == null || raw.trim().isEmpty()) {
            raw = PrivilegedHelper.getSetting(ctx, "secure", LEGACY_SECURE_KEY_FAST_PKGS, "");
        }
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

    public static boolean saveGameList(Context ctx, Set<String> pkgs) {
        List<String> clean = new ArrayList<>();
        if (pkgs != null) {
            for (String p : pkgs) {
                if (p != null && ArtOptimizerHelper.isSafePackageName(p.trim())) {
                    clean.add(p.trim());
                }
            }
        }
        String joined = String.join(",", clean);
        return PrivilegedHelper.putSetting(ctx, "secure", SECURE_KEY_GAME_PKGS, joined);
    }

    /**
     * Apply Android native Game Performance Mode (`cmd game mode performance`)
     * with optional `cmd game set --fps 120` and `pm compile -m speed-profile -f`.
     * Never modifies Doze standby behavior.
     */
    public static ArtOptimizerHelper.OptimizeResult applyGameBoostToPackages(
            Set<String> pkgs,
            boolean setFps120,
            boolean runSpeedProfileCompile,
            ArtOptimizerHelper.ArtTaskController ctrl,
            ArtOptimizerHelper.ProgressListener listener
    ) {
        if (pkgs == null || pkgs.isEmpty()) {
            return new ArtOptimizerHelper.OptimizeResult(false, false, "請先勾選至少一個遊戲或常用 App");
        }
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
                listener.onStep("[" + (i + 1) + "/" + total + "] 套用遊戲效能模式：" + pkg);
            }

            String modeCmd = "cmd game mode performance " + pkg;
            if (listener != null) listener.onLog("$ " + modeCmd);
            PrivilegedHelper.ExecResult modeRes = PrivilegedHelper.execRoot(modeCmd);
            boolean pkgOk = modeRes.ok;
            if (modeRes.ok) {
                if (listener != null) listener.onLog("[OK] cmd game mode performance -> " + pkg);
            } else {
                if (listener != null) listener.onLog("[WARN] cmd game mode 失敗：" + pkg + " (" + modeRes.stderr + ")");
            }

            if (setFps120) {
                String fpsCmd = "cmd game set --fps 120 " + pkg + " 2>/dev/null || true";
                if (listener != null) listener.onLog("$ cmd game set --fps 120 " + pkg);
                PrivilegedHelper.execRoot(fpsCmd);
            }

            if (runSpeedProfileCompile) {
                if (ctrl.isCancelled()) {
                    return new ArtOptimizerHelper.OptimizeResult(false, true, "使用者已中止執行");
                }
                String compileCmd = "pm compile -m speed-profile -f " + pkg;
                if (listener != null) listener.onLog("$ " + compileCmd);
                int cRc = ArtOptimizerHelper.runLongRootCommand(compileCmd, ctrl, listener, 10);
                if (ctrl.isCancelled()) {
                    return new ArtOptimizerHelper.OptimizeResult(false, true, "使用者已中止執行");
                }
                if (cRc == 0) {
                    if (listener != null) listener.onLog("[OK] pm compile (speed-profile) -> " + pkg);
                } else {
                    if (listener != null) listener.onLog("[WARN] pm compile 退出碼 " + cRc + " (" + pkg + ")");
                }
            }

            if (pkgOk) okCount++;
        }

        return new ArtOptimizerHelper.OptimizeResult(
                okCount == total,
                false,
                "已完成 " + okCount + "/" + total + " 個套件套用原生遊戲效能模式（退出即恢復、待機零耗電）"
        );
    }

    public static IntegrityHelper.OpResult restoreGamesToStandard(Set<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) {
            return new IntegrityHelper.OpResult(false, "請先勾選要還原的遊戲或 App");
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String p : pkgs) {
            if (p == null) continue;
            String pkg = p.trim();
            if (!ArtOptimizerHelper.isSafePackageName(pkg)) continue;
            sb.append("cmd game reset ").append(pkg).append(" 2>/dev/null || true\n");
            sb.append("cmd game mode standard ").append(pkg).append("\n");
            count++;
        }
        if (count == 0) {
            return new IntegrityHelper.OpResult(false, "無有效套件可還原");
        }
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(sb.toString());
        return new IntegrityHelper.OpResult(
                res.ok,
                res.ok ? ("已還原 " + count + " 個套件為標準模式 (cmd game mode standard)") : ("還原失敗：" + res.stderr)
        );
    }

    public static IntegrityHelper.OpResult launchGameWithHighRefresh(Context ctx, String pkg) {
        if (!ArtOptimizerHelper.isSafePackageName(pkg)) {
            return new IntegrityHelper.OpResult(false, "無效的套件名稱");
        }
        boolean refreshOk = DisplayRefreshHelper.enableGameHighRefreshMode(ctx);
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) {
                return new IntegrityHelper.OpResult(false, pkg + " 沒有可啟動的桌面入口 Activity");
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(launch);
            return new IntegrityHelper.OpResult(
                    true,
                    (refreshOk ? "已切換遊戲 120Hz 並啟動 " : "高刷切換異常，仍已啟動 ")
                            + pkg + "；結束後可下拉快捷方塊切回 LTPO 1Hz"
            );
        } catch (Throwable t) {
            return new IntegrityHelper.OpResult(false, "啟動 " + pkg + " 失敗：" + t.getMessage());
        }
    }

    public static MemoryExtStatus inspectMemoryExtensionStatus() {
        try {
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                    "echo \"prop=$(getprop persist.miui.extm.enable 2>/dev/null)\"\n"
                            + "echo \"swap=$(grep -qi 'extm' /proc/swaps 2>/dev/null && echo 1 || echo 0)\"\n"
            );
            String propVal = "";
            String swapVal = "0";
            if (res.ok && res.stdout != null) {
                for (String line : res.stdout.split("\\R")) {
                    if (line.startsWith("prop=")) propVal = line.substring(5).trim();
                    else if (line.startsWith("swap=")) swapVal = line.substring(5).trim();
                }
            }
            if ("1".equals(propVal) || "true".equalsIgnoreCase(propVal) || "1".equals(swapVal)) {
                return new MemoryExtStatus(
                        true,
                        true,
                        "⚠ 偵測到「記憶體擴展」已開啟 — 建議前往系統設定關閉，以釋放 UFS 讀寫頻寬並減少遊戲讀條延遲"
                );
            }
            if ("0".equals(propVal) || "false".equalsIgnoreCase(propVal)) {
                return new MemoryExtStatus(
                        false,
                        true,
                        "✓ 記憶體擴展已關閉（UFS 讀寫頻寬未受虛擬交換檔佔用）"
                );
            }
        } catch (Throwable ignored) {
        }
        return new MemoryExtStatus(
                false,
                false,
                "提示：建議前往「系統設定 → 更多設定 → 記憶體擴展」確認已關閉，以釋放 UFS 讀寫頻寬"
        );
    }

    public static boolean openMemoryExtensionSettings(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent[] candidates = new Intent[]{
                    new Intent("miui.intent.action.MEMORY_EXTENSION"),
                    new Intent().setComponent(new ComponentName(
                            "com.android.settings",
                            "com.android.settings.Settings$MemoryExtensionActivity"
                    )),
                    new Intent(Settings.ACTION_SETTINGS)
            };
            for (Intent cand : candidates) {
                if (pm.resolveActivity(cand, 0) != null) {
                    cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(cand);
                    return true;
                }
            }
            Intent fallback = new Intent(Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(fallback);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isFastBootApplyEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_FAST_BOOT_APPLY, false);
    }

    public static boolean setFastBootApplyEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_FAST_BOOT_APPLY, enable ? "1" : "0");
    }

    /**
     * One-shot boot apply invoked from BatteryWatchdogReceiver (ACTION_BOOT_COMPLETED).
     * Automatically yields Page Cache and UFS read_ahead_kb if nezha_tuner module is active.
     */
    public static void applySavedConfigOnBoot(Context ctx) {
        if (!isFastBootApplyEnabled()) {
            return;
        }
        int cachedProcs = PrivilegedHelper.getPropInt(NezhaProps.PROP_MAX_CACHED_PROCS, 0);
        if (isValidCachedProcs(cachedProcs)) {
            applyMaxCachedProcesses(cachedProcs);
        }
        if (!isNezhaTunerModuleActive()) {
            int pressure = PrivilegedHelper.getPropInt(NezhaProps.PROP_VFS_CACHE_PRESSURE, 0);
            if (isValidVfsCachePressure(pressure)) {
                applyVfsCachePressure(pressure, false);
            }
            int ufsKb = PrivilegedHelper.getPropInt(NezhaProps.PROP_UFS_READ_AHEAD, 0);
            if (isValidReadAheadKb(ufsKb)) {
                applyUfsReadAheadKb(ufsKb, false);
            }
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
