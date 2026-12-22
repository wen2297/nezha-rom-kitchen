package com.nezha.control;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% ROM-Native Android 17 ART Service Optimizer Helper.
 *
 * Zero background services, zero polling timers, zero third-party modules.
 * Status inspection runs only on manual refresh; compilation runs exclusively on
 * explicit user request with full cancellation support (`pm bg-dexopt-job --cancel`).
 */
public final class ArtOptimizerHelper {

    public static final String MODE_SPEED_PROFILE = "speed-profile";
    public static final String MODE_SPEED = "speed";
    public static final String MODE_VERIFY = "verify";

    public static final String[] CORE_PACKAGES = {
            "com.miui.home",
            "com.android.systemui",
            "com.android.settings"
    };

    public static final String[] CORE_LABELS = {
            "HyperOS 桌面",
            "系統介面",
            "系統設定"
    };

    public static final String STATUS_NO_RECORD = "未編譯／原廠預載（尚無快取紀錄）";

    private static final Pattern SAFE_PKG_PATTERN = Pattern.compile("^[a-zA-Z0-9._]+$");
    private static final Pattern STATUS_PATTERN = Pattern.compile("(?:\\[|\\b)(?:status|compiler-filter)=([a-zA-Z0-9_-]+)");
    private static final Pattern REASON_PATTERN = Pattern.compile("(?:\\[|\\b)reason=([a-zA-Z0-9_.-]+)");

    public static final class CoreArtStatus {
        public final String packageName;
        public final String label;
        public final String compilerFilter;
        public final String reason;
        public final String source;

        public CoreArtStatus(String packageName, String label, String compilerFilter, String reason, String source) {
            this.packageName = packageName;
            this.label = label;
            this.compilerFilter = compilerFilter;
            this.reason = reason;
            this.source = source;
        }
    }

    public static final class InstalledAppItem {
        public final String label;
        public final String packageName;
        public final boolean systemApp;

        public InstalledAppItem(String label, String packageName, boolean systemApp) {
            this.label = label;
            this.packageName = packageName;
            this.systemApp = systemApp;
        }
    }

    public static final class OptimizeResult {
        public final boolean ok;
        public final boolean cancelled;
        public final String summary;

        public OptimizeResult(boolean ok, boolean cancelled, String summary) {
            this.ok = ok;
            this.cancelled = cancelled;
            this.summary = summary;
        }
    }

    public interface ProgressListener {
        void onStep(String stageTitle);
        void onLog(String line);
    }

    /**
     * Cancellable controller for long-running dex2oat / pm art operations.
     * Avoids PrivilegedHelper's 20-second timeout limit because full bg-dexopt runs
     * can legitimately take several minutes on device.
     */
    public static final class ArtTaskController {
        private final AtomicBoolean mCancelled = new AtomicBoolean(false);
        private final AtomicReference<Process> mActiveProcess = new AtomicReference<>(null);

        public void reset() {
            mCancelled.set(false);
            Process prev = mActiveProcess.getAndSet(null);
            if (prev != null) {
                prev.destroyForcibly();
            }
        }

        public boolean isCancelled() {
            return mCancelled.get();
        }

        void attachProcess(Process proc) {
            mActiveProcess.set(proc);
            if (mCancelled.get() && proc != null) {
                proc.destroyForcibly();
            }
        }

        void detachProcess(Process proc) {
            mActiveProcess.compareAndSet(proc, null);
        }

        public void cancel() {
            mCancelled.set(true);
            Process proc = mActiveProcess.getAndSet(null);
            if (proc != null) {
                proc.destroyForcibly();
            }
            new Thread(() -> SuExecutor.execRoot(
                    "pm bg-dexopt-job --cancel 2>/dev/null || true\n"
                            + "pkill -f '[d]exopt-packages' 2>/dev/null || true\n"
                            + "pkill -f '[d]ex2oat' 2>/dev/null || true\n"
            ), "nezha-art-cancel").start();
        }
    }

    private ArtOptimizerHelper() {
    }

    public static boolean isValidMode(String mode) {
        return MODE_SPEED_PROFILE.equals(mode) || MODE_SPEED.equals(mode) || MODE_VERIFY.equals(mode);
    }

    public static boolean isSafePackageName(String pkg) {
        return pkg != null && !pkg.isEmpty() && SAFE_PKG_PATTERN.matcher(pkg).matches();
    }

    /**
     * Inspect current ART compilation filters for core UI packages on manual request.
     * Android 17 HyperOS 4 fix: prioritize `dumpsys package dexopt` with strict
     * package-header boundary slicing (never crosses into the next `[other.pkg]`),
     * falling back to `pm art dump <pkg>` only when needed.
     */
    public static List<CoreArtStatus> inspectCoreArtStatus() {
        List<CoreArtStatus> list = new ArrayList<>();
        SuExecutor.Result dsRes = SuExecutor.execRoot(
                "dumpsys package dexopt 2>/dev/null"
        );
        String dumpsysOut = dsRes.stdout != null ? dsRes.stdout : "";

        for (int i = 0; i < CORE_PACKAGES.length; i++) {
            String pkg = CORE_PACKAGES[i];
            String label = CORE_LABELS[i];
            CoreArtStatus parsed = parseDumpsysDexoptForPackage(dumpsysOut, pkg, label);

            if (STATUS_NO_RECORD.equals(parsed.compilerFilter)) {
                SuExecutor.Result res = SuExecutor.execRoot(
                        "pm art dump " + PrivilegedHelper.shellQuote(pkg) + " 2>/dev/null"
                );
                if (res.ok && res.stdout != null && !res.stdout.trim().isEmpty()) {
                    String section = extractPackageSection(res.stdout, pkg);
                    if (!section.isEmpty()) {
                        CoreArtStatus pmParsed = parseStatusBlock(pkg, label, section, "pm art dump");
                        if (!"unknown".equals(pmParsed.compilerFilter) && !STATUS_NO_RECORD.equals(pmParsed.compilerFilter)) {
                            parsed = pmParsed;
                        }
                    } else if (!containsAnyPackageHeader(res.stdout)) {
                        CoreArtStatus pmParsed = parseStatusBlock(pkg, label, res.stdout, "pm art dump");
                        if (!"unknown".equals(pmParsed.compilerFilter) && !STATUS_NO_RECORD.equals(pmParsed.compilerFilter)) {
                            parsed = pmParsed;
                        }
                    }
                }
            }
            list.add(parsed);
        }
        return list;
    }

    /**
     * Pure JVM-testable parser for `dumpsys package dexopt` output.
     */
    public static CoreArtStatus parseDumpsysDexoptForPackage(String dumpsysText, String pkg, String label) {
        String section = extractPackageSection(dumpsysText, pkg);
        if (section.isEmpty()) {
            return new CoreArtStatus(pkg, label, STATUS_NO_RECORD, "-", "dumpsys package dexopt");
        }
        CoreArtStatus parsed = parseStatusBlock(pkg, label, section, "dumpsys package dexopt");
        if ("unknown".equals(parsed.compilerFilter)) {
            return new CoreArtStatus(pkg, label, STATUS_NO_RECORD, "-", "dumpsys package dexopt");
        }
        return parsed;
    }

    static boolean isPackageHeaderLine(String trimmed) {
        if (trimmed == null || trimmed.length() < 3) return false;
        if (trimmed.charAt(0) != '[' || trimmed.charAt(trimmed.length() - 1) != ']') {
            return false;
        }
        String inner = trimmed.substring(1, trimmed.length() - 1);
        if (inner.isEmpty() || inner.indexOf(' ') >= 0 || inner.indexOf('=') >= 0 || inner.indexOf('/') >= 0) {
            return false;
        }
        return "android".equals(inner) || inner.indexOf('.') > 0;
    }

    private static boolean containsAnyPackageHeader(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String raw : text.split("\\R")) {
            if (isPackageHeaderLine(raw.trim())) {
                return true;
            }
        }
        return false;
    }

    static String extractPackageSection(String fullDumpsys, String pkg) {
        if (fullDumpsys == null || fullDumpsys.isEmpty() || pkg == null || pkg.isEmpty()) return "";
        String marker = "[" + pkg + "]";
        String[] lines = fullDumpsys.split("\\R", -1);
        int startIdx = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().equals(marker)) {
                startIdx = i;
                break;
            }
        }
        if (startIdx < 0) return "";

        StringBuilder sb = new StringBuilder();
        sb.append(lines[startIdx]).append('\n');
        for (int i = startIdx + 1; i < lines.length; i++) {
            String rawLine = lines[i];
            String trimmed = rawLine.trim();
            if (isPackageHeaderLine(trimmed)) {
                break;
            }
            if (!trimmed.isEmpty() && !Character.isWhitespace(rawLine.charAt(0))) {
                break;
            }
            sb.append(rawLine).append('\n');
        }
        return sb.toString();
    }

    static CoreArtStatus parseStatusBlock(String pkg, String label, String block, String source) {
        if (block == null || block.trim().isEmpty()) {
            return new CoreArtStatus(pkg, label, STATUS_NO_RECORD, "-", source);
        }
        String filter = STATUS_NO_RECORD;
        String reason = "-";
        for (String raw : block.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher mStatus = STATUS_PATTERN.matcher(line);
            if (mStatus.find()) {
                filter = mStatus.group(1);
                Matcher mReason = REASON_PATTERN.matcher(line);
                if (mReason.find()) {
                    reason = mReason.group(1);
                }
                break;
            }
        }
        return new CoreArtStatus(pkg, label, filter, reason, source);
    }

    public static String resolveHomeLauncherPackage() {
        SuExecutor.Result res = SuExecutor.execRoot("cmd role get-role-holders android.app.role.HOME 2>/dev/null");
        if (res.ok && res.stdout != null) {
            String tok = res.stdout.trim().split("\\s+")[0];
            if (isSafePackageName(tok) && tok.contains(".")) {
                return tok;
            }
        }
        return "com.miui.home";
    }

    private static boolean hasCompiledOdexArtifact(String pkg) {
        if (!isSafePackageName(pkg)) return false;
        String q = SuExecutor.shellQuote(pkg);
        SuExecutor.Result res = SuExecutor.execRoot(
                "p=$(pm path " + q + " 2>/dev/null | head -n 1 | sed 's/^package://'); "
                        + "[ -n \"$p\" ] && d=$(dirname \"$p\") && ls -la \"$d\"/oat/*/*.odex /data/dalvik-cache/arm64/*$(basename \"$d\")*.dex 2>/dev/null | head -n 1"
        );
        return res.ok && res.stdout != null && !res.stdout.trim().isEmpty();
    }

    /**
     * One-click Post-Flash ART Quick Optimization (user-triggered):
     *   1. Compile core UI with `--full`: dynamic HOME launcher (speed), com.android.systemui (speed),
     *      com.android.settings (speed)
     *   2. Whole-system incremental bg-dexopt: `pm art dexopt-packages -r bg-dexopt`
     *      (auto-fallback to `cmd package bg-dexopt-job` if exit code != 0)
     *   3. Stale artifact cleanup: `pm art cleanup` (fault-tolerant)
     */
    public static OptimizeResult runPostFlashOptimize(ArtTaskController ctrl, ProgressListener listener) {
        if (ctrl == null) ctrl = new ArtTaskController();
        ctrl.reset();

        String homePkg = resolveHomeLauncherPackage();
        Map<String, String> coreTargets = new LinkedHashMap<>();
        coreTargets.put(homePkg, MODE_SPEED);
        coreTargets.put("com.android.systemui", MODE_SPEED);
        coreTargets.put("com.android.settings", MODE_SPEED);

        notifyStep(listener, "步驟 1/3：預編譯核心介面（桌面 / SystemUI / 設定，啟用 --full）");
        for (Map.Entry<String, String> entry : coreTargets.entrySet()) {
            if (ctrl.isCancelled()) {
                return new OptimizeResult(false, true, "使用者已中止執行");
            }
            String cmd = "pm compile -m " + entry.getValue() + " -f --full " + SuExecutor.shellQuote(entry.getKey());
            notifyLog(listener, "$ " + cmd);
            int rc = runLongRootCommand(cmd, ctrl, listener, 10);
            if (ctrl.isCancelled()) {
                return new OptimizeResult(false, true, "使用者已中止執行");
            }
            if (rc != 0) {
                notifyLog(listener, "[WARN] " + entry.getKey() + " 預編譯回傳退出碼 " + rc + "，繼續下一步...");
            } else {
                boolean odexOk = hasCompiledOdexArtifact(entry.getKey());
                notifyLog(listener, "[OK] " + entry.getKey() + " -> " + entry.getValue() + (odexOk ? " (.odex 已確認)" : ""));
            }
        }

        if (ctrl.isCancelled()) {
            return new OptimizeResult(false, true, "使用者已中止執行");
        }

        notifyStep(listener, "步驟 2/3：全機增量 Profile 最佳化（pm art dexopt-packages -r bg-dexopt）");
        String bgArtCmd = "pm art dexopt-packages -r bg-dexopt";
        notifyLog(listener, "$ " + bgArtCmd);
        int bgRc = runLongRootCommand(bgArtCmd, ctrl, listener, 30);
        if (ctrl.isCancelled()) {
            return new OptimizeResult(false, true, "使用者已中止執行");
        }
        boolean bgOk = (bgRc == 0);
        if (!bgOk) {
            notifyLog(listener, "[INFO] pm art dexopt-packages 退出碼 " + bgRc + "，自動回退至 cmd package bg-dexopt-job...");
            String fallbackCmd = "cmd package bg-dexopt-job";
            notifyLog(listener, "$ " + fallbackCmd);
            int fbRc = runLongRootCommand(fallbackCmd, ctrl, listener, 30);
            if (ctrl.isCancelled()) {
                return new OptimizeResult(false, true, "使用者已中止執行");
            }
            bgOk = (fbRc == 0);
            notifyLog(listener, bgOk ? "[OK] cmd package bg-dexopt-job 完成" : ("[WARN] bg-dexopt-job 回傳退出碼 " + fbRc));
        } else {
            notifyLog(listener, "[OK] pm art dexopt-packages -r bg-dexopt 完成");
        }

        if (ctrl.isCancelled()) {
            return new OptimizeResult(false, true, "使用者已中止執行");
        }

        notifyStep(listener, "步驟 3/3：清理過期 ART 殘留產物（pm art cleanup）");
        String cleanCmd = "pm art cleanup";
        notifyLog(listener, "$ " + cleanCmd);
        int cleanRc = runLongRootCommand(cleanCmd, ctrl, listener, 10);
        if (ctrl.isCancelled()) {
            return new OptimizeResult(false, true, "使用者已中止執行");
        }
        if (cleanRc == 0) {
            notifyLog(listener, "[OK] 過期 ART 產物清理完成");
        } else {
            notifyLog(listener, "[INFO] pm art cleanup 退出碼 " + cleanRc + "（系統不支援或無殘留可清，已略過）");
        }

        return new OptimizeResult(
                bgOk,
                false,
                bgOk ? "刷機後 ART 快速整理全部完成！資源已釋放。" : "核心介面已編譯完成，但全機 bg-dexopt 回傳異常，請查看上方日誌。"
        );
    }

    /**
     * Compile a single chosen application with the selected mode (`speed-profile`, `speed`, `verify`).
     */
    public static OptimizeResult compileSingleApp(
            String pkg,
            String mode,
            ArtTaskController ctrl,
            ProgressListener listener
    ) {
        if (!isSafePackageName(pkg)) {
            return new OptimizeResult(false, false, "無效的套件名稱：" + pkg);
        }
        if (!isValidMode(mode)) {
            return new OptimizeResult(false, false, "不支援的編譯模式：" + mode);
        }
        if (ctrl == null) ctrl = new ArtTaskController();
        ctrl.reset();

        notifyStep(listener, "編譯單一 App：" + pkg + "（模式：" + mode + "）");
        String cmd = "pm compile -m " + mode + " -f " + pkg;
        notifyLog(listener, "$ " + cmd);
        int rc = runLongRootCommand(cmd, ctrl, listener, 10);
        if (ctrl.isCancelled()) {
            return new OptimizeResult(false, true, "使用者已中止編譯");
        }
        if (rc == 0) {
            notifyLog(listener, "[OK] " + pkg + " 已完成 " + mode + " 編譯");
            return new OptimizeResult(true, false, pkg + " 編譯完成（" + mode + "）");
        }
        return new OptimizeResult(false, false, pkg + " 編譯失敗（退出碼 " + rc + "）");
    }

    public static List<InstalledAppItem> listInstalledApps(Context ctx) {
        List<InstalledAppItem> items = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo ai : installed) {
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString().trim() : ai.packageName;
                boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                items.add(new InstalledAppItem(label, ai.packageName, sys));
            }
            Collections.sort(items, (a, b) -> {
                if (a.systemApp != b.systemApp) return a.systemApp ? 1 : -1;
                return a.label.compareToIgnoreCase(b.label);
            });
        } catch (Throwable ignored) {
        }
        return items;
    }

    static int runLongRootCommand(
            String cmd,
            ArtTaskController ctrl,
            ProgressListener listener,
            int timeoutMinutes
    ) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            ctrl.attachProcess(proc);

            final Process pRef = proc;
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(pRef.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        notifyLog(listener, line);
                    }
                } catch (Throwable ignored) {
                }
            }, "nezha-art-stream");
            reader.setDaemon(true);
            reader.start();

            boolean finished = proc.waitFor(timeoutMinutes, TimeUnit.MINUTES);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(500);
                notifyLog(listener, "[ERROR] 指令執行逾時 (" + timeoutMinutes + " 分鐘)");
                return -1;
            }
            reader.join(2000);
            return proc.exitValue();
        } catch (Throwable t) {
            notifyLog(listener, "[ERROR] " + (t.getMessage() != null ? t.getMessage() : "執行失敗"));
            return -1;
        } finally {
            if (proc != null) {
                ctrl.detachProcess(proc);
                proc.destroyForcibly();
            }
        }
    }

    private static void notifyStep(ProgressListener listener, String msg) {
        if (listener != null) listener.onStep(msg);
    }

    private static void notifyLog(ProgressListener listener, String line) {
        if (listener != null && line != null && !line.isEmpty()) listener.onLog(line);
    }
}
