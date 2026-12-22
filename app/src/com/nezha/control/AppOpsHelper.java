package com.nezha.control;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Per-App Privacy & AppOps Fine-Grained Controller (NezhaControl v2.7.0).
 *
 * Strictly whitelisted ops and modes routed asynchronously through SuExecutor
 * with mandatory secondary read-back verification.
 */
public final class AppOpsHelper {

    public static final List<String> ALLOWED_OPS = Collections.unmodifiableList(Arrays.asList(
            "READ_CLIPBOARD",
            "WRITE_CLIPBOARD",
            "RUN_ANY_IN_BACKGROUND",
            "WAKE_LOCK",
            "START_FOREGROUND",
            "SYSTEM_ALERT_WINDOW",
            "WRITE_SETTINGS"
    ));

    public static final String[] OP_LABELS = {
            "讀取剪貼簿",
            "寫入剪貼簿",
            "背景執行",
            "喚醒鎖 (WakeLock)",
            "前景服務",
            "懸浮窗",
            "修改系統設定"
    };

    public static final List<String> ALLOWED_MODES = Collections.unmodifiableList(Arrays.asList(
            "allow",
            "ignore",
            "deny",
            "default"
    ));

    private static final Set<String> ALLOWED_OP_SET =
            Collections.unmodifiableSet(new HashSet<>(ALLOWED_OPS));
    private static final Set<String> ALLOWED_MODE_SET =
            Collections.unmodifiableSet(new HashSet<>(ALLOWED_MODES));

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

    private AppOpsHelper() {
    }

    public static boolean isAllowedOp(String op) {
        return op != null && ALLOWED_OP_SET.contains(op.trim().toUpperCase(Locale.US));
    }

    public static boolean isAllowedMode(String mode) {
        return mode != null && ALLOWED_MODE_SET.contains(mode.trim().toLowerCase(Locale.US));
    }

    /**
     * Parse output of `cmd appops get <pkg> <OP>`.
     * Example lines:
     *   `READ_CLIPBOARD: ignore`
     *   `Uid mode: allow`
     *   `No operations.` -> "default"
     * Returns null when output cannot be parsed reliably.
     */
    public static String parseAppOpsOutput(String stdout, String op) {
        if (stdout == null || op == null) return null;
        String normOp = op.trim().toUpperCase(Locale.US);
        String trimmed = stdout.trim();
        if (trimmed.isEmpty()) return "default";
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("error") || lower.startsWith("exception") || lower.contains("unknown operation")) {
            return null;
        }
        if (lower.contains("no operations")) {
            return "default";
        }
        String fallback = null;
        for (String raw : trimmed.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.toUpperCase(Locale.US).startsWith(normOp + ":")) {
                String rest = line.substring(normOp.length() + 1).trim();
                String modeTok = rest.split("[;\\s]", 2)[0].trim().toLowerCase(Locale.US);
                if (isAllowedMode(modeTok)) return modeTok;
            }
            if (line.toLowerCase(Locale.US).startsWith("uid mode:")) {
                String rest = line.substring(9).trim();
                String modeTok = rest.split("[;\\s]", 2)[0].trim().toLowerCase(Locale.US);
                if (isAllowedMode(modeTok)) fallback = modeTok;
            }
        }
        return fallback;
    }

    public static String getAppOpMode(String pkg, String op) {
        if (!AppLocaleHelper.isValidPackageName(pkg) || !isAllowedOp(op)) {
            return null;
        }
        String normOp = op.trim().toUpperCase(Locale.US);
        SuExecutor.Result res = SuExecutor.execRoot(
                "cmd appops get " + SuExecutor.shellQuote(pkg) + " " + normOp + " 2>/dev/null"
        );
        if (!res.ok) return null;
        return parseAppOpsOutput(res.stdout, normOp);
    }

    public static OpResult setAppOpMode(String pkg, String op, String mode) {
        if (!AppLocaleHelper.isValidPackageName(pkg)) {
            return new OpResult(false, "套件名稱不合法", "");
        }
        if (!isAllowedOp(op)) {
            return new OpResult(false, "不允許的 AppOps 項目：" + op, "");
        }
        if (!isAllowedMode(mode)) {
            return new OpResult(false, "不允許的 AppOps 模式：" + mode, "");
        }
        String normOp = op.trim().toUpperCase(Locale.US);
        String normMode = mode.trim().toLowerCase(Locale.US);
        SuExecutor.Result setRes = SuExecutor.execRoot(
                "cmd appops set " + SuExecutor.shellQuote(pkg) + " " + normOp + " " + normMode
        );
        if (!setRes.ok) {
            return new OpResult(false, "設定 AppOps 失敗：" + setRes.stderr, "");
        }
        String actual = getAppOpMode(pkg, normOp);
        if (actual == null) {
            return new OpResult(false, "已執行設定，但二次回讀驗證失敗", "");
        }
        if (!normMode.equals(actual)) {
            return new OpResult(false, "二次回讀不一致：預期 " + normMode + "，實際 " + actual, actual);
        }
        return new OpResult(true, "已更新 " + normOp + " -> " + actual, actual);
    }
}
