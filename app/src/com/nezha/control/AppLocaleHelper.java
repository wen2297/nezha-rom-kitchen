package com.nezha.control;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-App Locale manager (NezhaControl v2.7.0).
 *
 * Uses Android's native LocaleManagerService (`cmd locale get-app-locales / set-app-locales`)
 * via KernelSU `su` (`SuExecutor`). Zero framework hooks, zero extra permissions, zero polling.
 */
public final class AppLocaleHelper {

    public static final int MAX_PKG_LENGTH = 128;
    public static final int MIN_PKG_LENGTH = 3;
    public static final int MAX_LOCALE_TAG_LENGTH = 128;
    public static final int MAX_LOCALE_SEGMENTS = 4;

    private static final Pattern PKG_PATTERN =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");
    private static final Pattern LOCALE_SEGMENT_PATTERN =
            Pattern.compile("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$");
    private static final Pattern GET_LOCALES_BRACKET_PATTERN =
            Pattern.compile("(?is)locales\\s+for\\s+.+?\\s+are\\s+\\[([^\\]]*)\\]\\.?\\s*$");
    private static final Pattern GET_LOCALES_EMPTY_PATTERN =
            Pattern.compile("(?is)^(?:locales\\s+for\\s+.+?\\s+are\\s+empty\\.?|empty\\.?|\\[\\s*\\])$");

    public static final String[] PRESET_TAGS = {
            "",
            "zh-Hant-TW",
            "zh-Hant-HK",
            "zh-Hans-CN",
            "en-US",
            "ja-JP",
            "ko-KR"
    };

    public static final String[] PRESET_LABELS = {
            "跟隨系統（預設）",
            "繁體中文・台灣 (zh-Hant-TW)",
            "繁體中文・香港 (zh-Hant-HK)",
            "簡體中文・中國 (zh-Hans-CN)",
            "English US (en-US)",
            "日本語 (ja-JP)",
            "한국어 (ko-KR)"
    };

    public static final class OpResult {
        public final boolean ok;
        public final String message;
        public final String value;

        public OpResult(boolean ok, String message, String value) {
            this.ok = ok;
            this.message = message != null ? message : "";
            this.value = value != null ? value : "";
        }
    }

    private AppLocaleHelper() {
    }

    /**
     * Strict Android package name validator (shared by AppVulkanHelper and ConfigBackupHelper).
     */
    public static boolean isValidPackageName(String pkg) {
        if (pkg == null || pkg.length() < MIN_PKG_LENGTH || pkg.length() > MAX_PKG_LENGTH) {
            return false;
        }
        return PKG_PATTERN.matcher(pkg).matches();
    }

    /**
     * Strict BCP-47 locale tag validator.
     * Allows empty string "" (reset to system default) or up to 4 comma-separated valid BCP-47 tags.
     * Rejects whitespace, semicolons, quotes, pipes, backticks, path traversal, etc.
     */
    public static boolean isValidLocaleTag(String tag) {
        if (tag == null) {
            return false;
        }
        if (tag.isEmpty()) {
            return true;
        }
        if (tag.length() > MAX_LOCALE_TAG_LENGTH) {
            return false;
        }
        String[] parts = tag.split(",", -1);
        if (parts.length > MAX_LOCALE_SEGMENTS) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || !LOCALE_SEGMENT_PATTERN.matcher(part).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Normalize a validated locale tag list (trim around commas). Returns null if invalid.
     */
    public static String normalizeLocaleTag(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        String[] parts = trimmed.split(",", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i].trim();
            if (seg.isEmpty() || !LOCALE_SEGMENT_PATTERN.matcher(seg).matches()) {
                return null;
            }
            if (sb.length() > 0) sb.append(',');
            sb.append(seg);
        }
        String normalized = sb.toString();
        return isValidLocaleTag(normalized) ? normalized : null;
    }

    /**
     * Parse output of `cmd locale get-app-locales <pkg> --user 0`.
     *
     * Returns:
     *   - ""   when app follows system default (`empty.`, `[]`, or blank output)
     *   - tag  normalized comma-separated BCP-47 tag(s), e.g. "ja-JP,en-US"
     *   - null when output is unexpected / error text (never fake success)
     */
    public static String parseGetAppLocalesOutput(String stdout) {
        if (stdout == null) {
            return null;
        }
        String trimmed = stdout.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("error")
                || lower.startsWith("exception")
                || lower.contains("unknown command")
                || lower.contains("not found")
                || lower.contains("permission denial")
                || lower.contains("illegalargument")) {
            return null;
        }
        if (GET_LOCALES_EMPTY_PATTERN.matcher(trimmed).matches()) {
            return "";
        }
        Matcher m = GET_LOCALES_BRACKET_PATTERN.matcher(trimmed);
        if (m.find()) {
            String inner = m.group(1) != null ? m.group(1).trim() : "";
            if (inner.isEmpty()) {
                return "";
            }
            return normalizeLocaleTag(inner);
        }
        return null;
    }

    /**
     * Query current per-app locale via SuExecutor. Returns "" (system), tag, or null on error.
     */
    public static String getAppLocales(String pkg) {
        if (!isValidPackageName(pkg)) {
            return null;
        }
        SuExecutor.Result res = SuExecutor.execRoot(
                "cmd locale get-app-locales " + SuExecutor.shellQuote(pkg) + " --user 0"
        );
        if (!res.ok) {
            return null;
        }
        return parseGetAppLocalesOutput(res.stdout);
    }

    /**
     * Set per-app locale via SuExecutor with mandatory secondary read-back verification.
     */
    public static OpResult setAppLocales(String pkg, String rawTag, boolean forceStopAfter) {
        if (!isValidPackageName(pkg)) {
            return new OpResult(false, "套件名稱格式不合法", "");
        }
        String normalized = normalizeLocaleTag(rawTag == null ? "" : rawTag);
        if (normalized == null) {
            return new OpResult(false, "語系代碼格式不合法（請使用 BCP-47，如 zh-Hant-TW、en-US、ja-JP）", "");
        }
        String cmd = "cmd locale set-app-locales "
                + SuExecutor.shellQuote(pkg)
                + " --user 0 --locales "
                + SuExecutor.shellQuote(normalized);
        SuExecutor.Result setRes = SuExecutor.execRoot(cmd);
        if (!setRes.ok) {
            String err = setRes.stderr.isEmpty() ? setRes.stdout : setRes.stderr;
            return new OpResult(false, "設定語系失敗：" + (err.isEmpty() ? ("exit=" + setRes.exitCode) : err), "");
        }

        // Mandatory secondary read-back verification
        String actual = getAppLocales(pkg);
        if (actual == null) {
            return new OpResult(false, "指令已執行，但二次回讀驗證失敗（底包輸出格式異常或無權限）", "");
        }
        if (!actual.equals(normalized)) {
            return new OpResult(
                    false,
                    "二次回讀驗證不一致：預期 [" + (normalized.isEmpty() ? "跟隨系統" : normalized)
                            + "]，實際 [" + (actual.isEmpty() ? "跟隨系統" : actual) + "]",
                    actual
            );
        }

        boolean stoppedOk = true;
        if (forceStopAfter) {
            SuExecutor.Result stopRes = SuExecutor.execRoot("am force-stop " + SuExecutor.shellQuote(pkg));
            stoppedOk = stopRes.ok;
        }
        String label = normalized.isEmpty() ? "跟隨系統" : normalized;
        String suffix = forceStopAfter ? (stoppedOk ? "（已強制停止，下次開啟生效）" : "（已寫入，但強制停止失敗）") : "";
        return new OpResult(true, "已套用語系並通過回讀驗證：" + label + suffix, actual);
    }

    /**
     * Batch-query custom locales for a list of packages in a single `su` shell call.
     * Returns only packages with non-empty custom locale tags.
     */
    public static Map<String, String> getBatchAppLocales(List<String> pkgs) {
        Map<String, String> out = new LinkedHashMap<>();
        if (pkgs == null || pkgs.isEmpty()) {
            return out;
        }
        StringBuilder script = new StringBuilder();
        for (String pkg : pkgs) {
            if (!isValidPackageName(pkg)) continue;
            String q = SuExecutor.shellQuote(pkg);
            script.append("v=$(cmd locale get-app-locales ").append(q).append(" --user 0 2>/dev/null | tr '\\n' ' ')\n")
                    .append("printf 'NEZHA_LOC|%s|%s\\n' ").append(q).append(" \"$v\"\n");
        }
        if (script.length() == 0) {
            return out;
        }
        SuExecutor.Result res = SuExecutor.execRoot(script.toString(), 45_000L);
        if (!res.ok || res.stdout.isEmpty()) {
            return out;
        }
        for (String line : res.stdout.split("\n")) {
            if (!line.startsWith("NEZHA_LOC|")) continue;
            int secondSep = line.indexOf('|', 10);
            if (secondSep <= 10) continue;
            String pkg = line.substring(10, secondSep).trim();
            String raw = line.substring(secondSep + 1).trim();
            if (!isValidPackageName(pkg)) continue;
            String parsed = parseGetAppLocalesOutput(raw);
            if (parsed != null && !parsed.isEmpty()) {
                out.put(pkg, parsed);
            }
        }
        return out;
    }

    /**
     * Fallback helper to open Android's system per-app language settings page.
     * Returns true if launched, false if HyperOS removed/blocked the activity.
     */
    public static boolean openSystemAppLocaleSettings(Context ctx, String pkg) {
        if (ctx == null || !isValidPackageName(pkg)) {
            return false;
        }
        try {
            Intent intent = new Intent("android.settings.APP_LOCALE_SETTINGS");
            intent.setData(Uri.parse("package:" + pkg));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
