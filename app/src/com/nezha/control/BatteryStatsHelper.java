package com.nezha.control;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On-demand, zero-background-overhead battery telemetry & dumpsys batterystats parser.
 * Strictly read-only snapshots triggered only when the user opens BatteryStatsActivity
 * or taps Refresh.
 */
public final class BatteryStatsHelper {

    public static final class RankEntry {
        public final String label;
        public final String detail;
        public final double sortValue;

        public RankEntry(String label, String detail, double sortValue) {
            this.label = label;
            this.detail = detail;
            this.sortValue = sortValue;
        }
    }

    public static final class Snapshot {
        public final String healthText;
        public final String enduranceText;
        public final List<RankEntry> topApps;
        public final List<RankEntry> topWakelocks;

        public Snapshot(String healthText, String enduranceText,
                        List<RankEntry> topApps, List<RankEntry> topWakelocks) {
            this.healthText = healthText;
            this.enduranceText = enduranceText;
            this.topApps = topApps;
            this.topWakelocks = topWakelocks;
        }
    }

    private static final String BATT_DIR = "/sys/class/power_supply/battery";

    private BatteryStatsHelper() {
    }

    public static Snapshot readSnapshot(Context ctx) {
        String cmd = "echo '===NEZHA_SYSFS==='\n"
                + "for k in capacity temp voltage_now current_now status cycle_count charge_full charge_full_design; do\n"
                + "  if [ -r " + BATT_DIR + "/$k ]; then echo \"$k=$(cat " + BATT_DIR + "/$k 2>/dev/null)\"; fi\n"
                + "done\n"
                + "echo '===NEZHA_DUMP==='\n"
                + "DUMP=\"$(dumpsys batterystats --charged 2>&1 | awk '/^Statistics since last charge:/{f=1} f')\"\n"
                + "if [ -z \"$DUMP\" ]; then\n"
                + "  DUMP=\"$(dumpsys batterystats --unplugged 2>&1 | awk '/^Statistics since last charge:/{f=1} f')\"\n"
                + "fi\n"
                + "printf '%s\\n' \"$DUMP\"\n";
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok || r.stdout == null || r.stdout.isEmpty()) {
            String err = (r.stderr != null) ? r.stderr.trim().replaceAll("\\s+", " ") : "";
            if (err.length() > 160) {
                err = err.substring(0, 160) + "...";
            }
            String reason = err.isEmpty() ? "未收到輸出（請確認已授權 KernelSU Root）" : err;
            return new Snapshot(
                    "讀取失敗：" + reason,
                    "無法取得 dumpsys batterystats 帳本（" + reason + "）。",
                    Collections.emptyList(),
                    Collections.emptyList()
            );
        }

        String sysfsPart = "";
        String dumpPart = "";
        int splitIdx = r.stdout.indexOf("===NEZHA_DUMP===");
        if (splitIdx >= 0) {
            sysfsPart = r.stdout.substring(0, splitIdx);
            dumpPart = r.stdout.substring(splitIdx + "===NEZHA_DUMP===".length());
        } else {
            sysfsPart = r.stdout;
        }

        Map<String, String> kv = parseKv(sysfsPart);
        String health = formatHealth(kv);
        String endurance = formatEndurance(dumpPart);
        List<RankEntry> topApps = parseTopApps(ctx, dumpPart);
        List<RankEntry> topWakelocks = parseTopWakelocks(dumpPart);
        return new Snapshot(health, endurance, topApps, topWakelocks);
    }

    public static OpResult resetBatteryStats() {
        SuExecutor.Result r = SuExecutor.execRoot("dumpsys batterystats --reset");
        return new OpResult(
                r.ok,
                r.ok ? "已重置耗電統計基準（可開始精準記錄續航與耗電）" : ("重置失敗：" + r.stderr)
        );
    }

    private static Map<String, String> parseKv(String raw) {
        Map<String, String> map = new HashMap<>();
        for (String line : raw.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq > 0 && !line.startsWith("===")) {
                map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return map;
    }

    private static String formatHealth(Map<String, String> kv) {
        String cap = kv.getOrDefault("capacity", "--");
        String status = kv.getOrDefault("status", "未知");
        double tempC = parseDoubleOr(kv.get("temp"), Double.NaN);
        String tempStr = Double.isNaN(tempC) ? "系統未提供" : String.format(Locale.US, "%.1f °C", tempC / 10.0);

        double rawV = parseDoubleOr(kv.get("voltage_now"), Double.NaN);
        double voltV = Double.isNaN(rawV) ? Double.NaN : (Math.abs(rawV) > 10000 ? rawV / 1_000_000.0 : rawV / 1000.0);
        String voltStr = Double.isNaN(voltV) ? "系統未提供" : String.format(Locale.US, "%.3f V", voltV);

        double rawI = parseDoubleOr(kv.get("current_now"), Double.NaN);
        double curMa = Double.isNaN(rawI) ? Double.NaN : (Math.abs(rawI) >= 10000 ? rawI / 1000.0 : rawI);
        String dir = "Charging".equalsIgnoreCase(status) ? "充電中" : ("Discharging".equalsIgnoreCase(status) ? "放電中" : status);
        String curStr = Double.isNaN(curMa) ? "系統未提供" : String.format(Locale.US, "%.1f mA（%s）", Math.abs(curMa), dir);

        String wattStr = (Double.isNaN(voltV) || Double.isNaN(curMa))
                ? "系統未提供"
                : String.format(Locale.US, "%.2f W", voltV * Math.abs(curMa) / 1000.0);

        String cycleStr = kv.get("cycle_count");
        if (cycleStr == null || cycleStr.isEmpty()) cycleStr = "系統未提供";

        double full = parseDoubleOr(kv.get("charge_full"), Double.NaN);
        double design = parseDoubleOr(kv.get("charge_full_design"), Double.NaN);
        String healthStr;
        if (!Double.isNaN(full) && !Double.isNaN(design) && design > 0) {
            double pct = Math.min(100.0, (full / design) * 100.0);
            healthStr = String.format(Locale.US, "%.1f%%（%.0f / %.0f mAh）", pct, full / 1000.0, design / 1000.0);
        } else {
            healthStr = "系統未提供";
        }

        return "• 電量：" + cap + "%（" + dir + "）\n"
                + "• 電池溫度：" + tempStr + "\n"
                + "• 即時電壓：" + voltStr + "\n"
                + "• 即時電流：" + curStr + "\n"
                + "• 即時功耗：" + wattStr + "\n"
                + "• 充電循環：" + cycleStr + "\n"
                + "• 健康度估算：" + healthStr;
    }

    private static String formatEndurance(String dump) {
        String totalOnBatt = extractMatch(dump, "Time on battery:\\s*([^(\\n]+)");
        String screenOn = extractMatch(dump, "Screen on:\\s*([^(\\n]+)");
        String dischargeMah = extractMatch(dump, "Discharge:\\s*([0-9]+(?:\\.[0-9]+)?)\\s*mAh");
        String screenOnPct = extractMatch(dump, "Amount discharged while screen on:\\s*(\\d+)");
        String screenOffPct = extractMatch(dump, "Amount discharged while screen off:\\s*(\\d+)");

        double totalHrs = parseDurationHours(totalOnBatt);
        double screenOnHrs = parseDurationHours(screenOn);
        double screenOffHrs = Math.max(0.0, totalHrs - screenOnHrs);

        double onPctVal = parseDoubleOr(screenOnPct, Double.NaN);
        double offPctVal = parseDoubleOr(screenOffPct, Double.NaN);
        String onRate = (!Double.isNaN(onPctVal) && screenOnHrs > 0.01)
                ? String.format(Locale.US, "%.2f %%/hr", onPctVal / screenOnHrs)
                : "樣本不足";
        String offRate = (!Double.isNaN(offPctVal) && screenOffHrs > 0.01)
                ? String.format(Locale.US, "%.2f %%/hr", offPctVal / screenOffHrs)
                : "樣本不足";

        long elapsedMs = SystemClock.elapsedRealtime();
        long uptimeMs = SystemClock.uptimeMillis();
        long deepSleepMs = Math.max(0L, elapsedMs - uptimeMs);
        double deepSleepPct = (deepSleepMs * 100.0) / Math.max(1L, elapsedMs);
        String sleepStr = String.format(Locale.US, "%.1f%%（%s / 開機後）", deepSleepPct, formatDurationMs(deepSleepMs));

        return "• 總運作時間：" + (totalOnBatt != null ? totalOnBatt.trim() : "系統未提供") + "\n"
                + "• 亮屏時間：" + (screenOn != null ? screenOn.trim() : "系統未提供") + "\n"
                + "• 亮屏耗電率：" + onRate + (screenOnPct != null ? "（耗電 " + screenOnPct + "%）" : "") + "\n"
                + "• 滅屏待機耗電率：" + offRate + (screenOffPct != null ? "（耗電 " + screenOffPct + "%）" : "") + "\n"
                + "• 深度休眠比例：" + sleepStr
                + (dischargeMah != null ? ("\n• 累計放電量：" + dischargeMah + " mAh") : "");
    }

    private static String extractSection(String dump, String header) {
        int start = dump.indexOf(header);
        if (start < 0) return "";
        int lineEnd = dump.indexOf('\n', start);
        if (lineEnd < 0) return "";
        String[] lines = dump.substring(lineEnd + 1).split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                break;
            }
            if (line.matches("^(?:  )?[A-Z][A-Za-z0-9 ()_-]*:\\s*$")
                    || (line.length() > 0 && !Character.isWhitespace(line.charAt(0)))) {
                break;
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static List<RankEntry> parseTopApps(Context ctx, String dump) {
        List<RankEntry> list = new ArrayList<>();
        PackageManager pm = ctx != null ? ctx.getPackageManager() : null;
        String section = extractSection(dump, "Estimated power use");
        if (section.isEmpty()) return list;
        Pattern uidPat = Pattern.compile("^\\s*(?:Uid\\s+)?([u0-9a]+):\\s*([0-9]+(?:\\.[0-9]+)?)", Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);
        Matcher m = uidPat.matcher(section);
        while (m.find()) {
            String uidTag = m.group(1);
            double mah = parseDoubleOr(m.group(2), 0.0);
            if (mah <= 0.01) continue;
            String label = resolveUidLabel(pm, uidTag);
            list.add(new RankEntry(label, String.format(Locale.US, "%.1f mAh", mah), mah));
        }
        Collections.sort(list, (a, b) -> Double.compare(b.sortValue, a.sortValue));
        return list.size() > 10 ? new ArrayList<>(list.subList(0, 10)) : list;
    }

    private static List<RankEntry> parseTopWakelocks(String dump) {
        List<RankEntry> list = new ArrayList<>();
        String section = extractSection(dump, "All partial wake locks:");
        if (section.isEmpty()) return list;
        Pattern wlPat = Pattern.compile("Wake lock\\s+\\S+\\s+([^:]+):\\s*([0-9dhms\\s]+)\\s*\\((\\d+)\\s*times\\)");
        Matcher m = wlPat.matcher(section);
        while (m.find()) {
            String name = m.group(1).trim();
            String dur = m.group(2).trim();
            String times = m.group(3).trim();
            double hrs = parseDurationHours(dur);
            list.add(new RankEntry(name, dur + " · " + times + " 次", hrs * 3600.0 + parseDoubleOr(times, 0) * 0.001));
        }
        Collections.sort(list, (a, b) -> Double.compare(b.sortValue, a.sortValue));
        return list.size() > 10 ? new ArrayList<>(list.subList(0, 10)) : list;
    }

    private static String resolveUidLabel(PackageManager pm, String uidTag) {
        if (pm == null) return uidTag;
        try {
            if (uidTag.startsWith("u0a")) {
                int appId = 10000 + Integer.parseInt(uidTag.substring(3));
                String[] pkgs = pm.getPackagesForUid(appId);
                if (pkgs != null && pkgs.length > 0) {
                    ApplicationInfo ai = pm.getApplicationInfo(pkgs[0], 0);
                    CharSequence cs = pm.getApplicationLabel(ai);
                    return (cs != null ? cs.toString() : pkgs[0]) + " (" + pkgs[0] + ")";
                }
            } else if ("1000".equals(uidTag)) {
                return "Android 系統 (1000)";
            } else if ("0".equals(uidTag)) {
                return "核心 / Root (0)";
            }
        } catch (Throwable ignored) {
        }
        return "UID " + uidTag;
    }

    private static String extractMatch(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static double parseDoubleOr(String s, double fallback) {
        if (s == null || s.trim().isEmpty()) return fallback;
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String formatDurationMs(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long days = totalSec / 86400L;
        long hrs = (totalSec % 86400L) / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        if (days > 0) return days + "d " + hrs + "h " + mins + "m";
        if (hrs > 0) return hrs + "h " + mins + "m";
        return mins + "m";
    }

    private static double parseDurationHours(String raw) {
        if (raw == null || raw.isEmpty()) return 0.0;
        String cleaned = raw.replaceAll("\\d+ms", " ");
        double sec = 0.0;
        Matcher d = Pattern.compile("(\\d+)d").matcher(cleaned);
        if (d.find()) sec += Double.parseDouble(d.group(1)) * 86400.0;
        Matcher h = Pattern.compile("(\\d+)h").matcher(cleaned);
        if (h.find()) sec += Double.parseDouble(h.group(1)) * 3600.0;
        Matcher mn = Pattern.compile("(\\d+)m").matcher(cleaned);
        if (mn.find()) sec += Double.parseDouble(mn.group(1)) * 60.0;
        Matcher s = Pattern.compile("(\\d+)s").matcher(cleaned);
        if (s.find()) sec += Double.parseDouble(s.group(1));
        return sec / 3600.0;
    }
}
