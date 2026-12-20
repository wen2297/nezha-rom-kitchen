package com.nezha.control;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Upgraded one-tap Debug Diagnostic Bundle exporter (NezhaControl v2.4.0).
 *
 * Writes `/sdcard/Download/nezha_debug_<timestamp>.zip` (falls back to `.txt` if ZIP
 * creation fails) containing:
 *   - summary.txt: BUILD, Slot, SELinux, ro.nezha.*, persist.sys.nezha.*,
 *                  NezhaControl dumpsys package version/codePath, KSU modules
 *   - logs.txt:    logcat -d -b crash, filtered logcat, dmesg tail -n 200
 *   - display.txt: battery temp, dynamic_fps, min/peak refresh rate, lock_120hz, safe_mode
 *
 * MANDATORY REDACTION: scrubs Keybox XML, PEM private keys/certificates, long Base64
 * secret blobs, email addresses, and account IDs with `[REDACTED]` before writing to disk.
 */
public final class DebugBundleHelper {

    public static final String DOWNLOAD_DIR = "/sdcard/Download";
    public static final String REDACTED = "[REDACTED]";

    private static final Pattern PEM_KEY_PATTERN = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----.*?-----END [A-Z0-9 ]*PRIVATE KEY-----",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PEM_CERT_PATTERN = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*CERTIFICATE-----.*?-----END [A-Z0-9 ]*CERTIFICATE-----",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE
    );
    private static final Pattern XML_KEYBOX_PATTERN = Pattern.compile(
            "<(?:AndroidAttestation|Keybox)\\b[^>]*>.*?</(?:AndroidAttestation|Keybox)>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE
    );
    private static final Pattern XML_SECRET_TAG_PATTERN = Pattern.compile(
            "<(PrivateKey|Certificate)\\b[^>]*>.*?</\\1>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SECRET_SETTING_PATTERN = Pattern.compile(
            "(?i)(nezha_keybox_xml|nezha_pif_config|keybox_xml|private_key|api_key|auth_token|password)\\s*([=:])\\s*([A-Za-z0-9+/=_-]{16,})"
    );
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"
    );
    private static final Pattern XIAOMI_UID_PATTERN = Pattern.compile(
            "(?i)(mi_account|xiaomi_account_id|xiaomi_id|account_id|user_id|userId|accountId|miui_account_id)\\s*([=:])\\s*([0-9]{5,})"
    );

    private DebugBundleHelper() {
    }

    /**
     * Mandatory secret scrubber applied to every section before writing to storage.
     */
    public static String redactSensitive(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String s = input;
        s = XML_KEYBOX_PATTERN.matcher(s).replaceAll("<Keybox>" + REDACTED + "</Keybox>");
        s = XML_SECRET_TAG_PATTERN.matcher(s).replaceAll("<$1>" + REDACTED + "</$1>");
        s = PEM_KEY_PATTERN.matcher(s).replaceAll(REDACTED);
        s = PEM_CERT_PATTERN.matcher(s).replaceAll(REDACTED);
        s = SECRET_SETTING_PATTERN.matcher(s).replaceAll("$1$2" + REDACTED);
        s = EMAIL_PATTERN.matcher(s).replaceAll(REDACTED);
        s = XIAOMI_UID_PATTERN.matcher(s).replaceAll("$1$2" + REDACTED);
        return s;
    }

    public static IntegrityHelper.OpResult exportDebugBundle(Context ctx) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String baseName = "nezha_debug_" + ts;
        String zipPath = DOWNLOAD_DIR + "/" + baseName + ".zip";
        String txtPath = DOWNLOAD_DIR + "/" + baseName + ".txt";

        // 1. Collect summary via SuExecutor
        String summaryScript =
                "echo '=== NezhaControl Debug Bundle Summary ==='\n"
                        + "echo \"Timestamp : $(date '+%Y-%m-%d %H:%M:%S %Z')\"\n"
                        + "echo \"Device    : $(getprop ro.product.device) ($(getprop ro.product.model))\"\n"
                        + "echo \"Build     : $(getprop ro.build.version.incremental)\"\n"
                        + "echo \"Slot      : $(getprop ro.boot.slot_suffix)\"\n"
                        + "echo \"SELinux   : $(getenforce 2>/dev/null)\"\n"
                        + "echo ''\n"
                        + "echo '=== ro.nezha.* & persist.sys.nezha.* ==='\n"
                        + "getprop | grep -E 'nezha' | sort || true\n"
                        + "echo ''\n"
                        + "echo '=== NezhaControl Package Info ==='\n"
                        + "dumpsys package com.nezha.control 2>/dev/null | grep -E 'versionCode|versionName|codePath|firstInstallTime|lastUpdateTime' | head -n 20 || true\n"
                        + "echo ''\n"
                        + "echo '=== KernelSU Modules (/data/adb/modules) ==='\n"
                        + "for d in /data/adb/modules/*; do\n"
                        + "  [ -d \"$d\" ] || continue\n"
                        + "  st='ENABLED'\n"
                        + "  [ -f \"$d/disable\" ] && st='DISABLED'\n"
                        + "  [ -f \"$d/remove\" ] && st='REMOVE'\n"
                        + "  nm=$(grep -m1 '^name=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "  vr=$(grep -m1 '^version=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "  echo \"  [$(basename \"$d\")] $nm ($vr) -> $st\"\n"
                        + "done\n";
        SuExecutor.Result sumRes = SuExecutor.execRoot(summaryScript, 25_000L);
        if (!sumRes.ok && sumRes.stdout.trim().isEmpty()) {
            return new IntegrityHelper.OpResult(false, "匯出診斷包失敗（請確認已授權 Root）：" + sumRes.stderr);
        }

        // 2. Collect crash logs, filtered logcat, and dmesg tail
        String logsScript =
                "echo '=== logcat -b crash ==='\n"
                        + "logcat -d -b crash -t 200 2>&1 || true\n"
                        + "echo ''\n"
                        + "echo '=== logcat (Nezha|HideUtils|AppsFilter|Keybox|boledalgo|DisplayModeDirector) ==='\n"
                        + "logcat -d -t 4000 2>&1 | grep -E 'Nezha|HideUtils|AppsFilter|Keybox|boledalgo|DisplayModeDirector' | tail -n 500 || true\n"
                        + "echo ''\n"
                        + "echo '=== dmesg (tail 200) ==='\n"
                        + "dmesg 2>&1 | tail -n 200 || true\n";
        SuExecutor.Result logsRes = SuExecutor.execRoot(logsScript, 30_000L);

        // 3. Collect live display & battery snapshot
        DisplayRefreshHelper.DisplayRefreshStatus disp = DisplayRefreshHelper.inspectStatus(ctx);
        BatteryChargeHelper.BatteryStats bat = BatteryChargeHelper.readStats(ctx);
        String dispText = "=== Live Display & Thermal Snapshot ===\n"
                + "Model             : " + Build.MODEL + " (" + Build.DEVICE + ")\n"
                + "safe_mode         : " + PrivilegedHelper.getProp(NezhaProps.PROP_SAFE_MODE, "0") + "\n"
                + "lock_120hz        : " + (disp.lock120Hz ? "1" : "0") + "\n"
                + "min_refresh_rate  : " + disp.minRefreshRate + "\n"
                + "peak_refresh_rate : " + disp.peakRefreshRate + "\n"
                + "dynamic_fps       : " + disp.dynamicFps + "\n"
                + String.format(Locale.US, "battery_temp_c    : %.1f\n", bat.tempC)
                + "battery_level     : " + bat.level + "% (" + bat.statusText + ")\n";

        // 4. Mandatory redaction before writing anything
        String safeSummary = redactSensitive(sumRes.stdout);
        String safeLogs = redactSensitive(logsRes.stdout);
        String safeDisplay = redactSensitive(dispText);

        // 5. Try writing ZIP to app cache then moving via SuExecutor to /sdcard/Download
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos)) {
                writeZipEntry(zos, "summary.txt", safeSummary);
                writeZipEntry(zos, "logs.txt", safeLogs);
                writeZipEntry(zos, "display_snapshot.txt", safeDisplay);
            }
            File tmpZip = new File(ctx.getCacheDir(), baseName + ".zip");
            try (FileOutputStream fos = new FileOutputStream(tmpZip)) {
                fos.write(bos.toByteArray());
            }
            SuExecutor.Result mvRes = SuExecutor.execRoot(
                    "mkdir -p " + DOWNLOAD_DIR
                            + " && cp -f " + SuExecutor.shellQuote(tmpZip.getAbsolutePath()) + " " + SuExecutor.shellQuote(zipPath)
                            + " && chmod 0644 " + SuExecutor.shellQuote(zipPath)
            );
            tmpZip.delete();
            if (mvRes.ok) {
                return new IntegrityHelper.OpResult(true, "已匯出遮蔽敏感資訊的診斷包至：" + zipPath);
            }
        } catch (Throwable ignored) {
        }

        // 6. Fallback to plain redacted .txt
        try {
            String combined = safeSummary + "\n\n" + safeDisplay + "\n\n" + safeLogs + "\n";
            File tmpTxt = new File(ctx.getCacheDir(), baseName + ".txt");
            try (FileOutputStream fos = new FileOutputStream(tmpTxt)) {
                fos.write(combined.getBytes(StandardCharsets.UTF_8));
            }
            SuExecutor.Result mvRes = SuExecutor.execRoot(
                    "mkdir -p " + DOWNLOAD_DIR
                            + " && cp -f " + SuExecutor.shellQuote(tmpTxt.getAbsolutePath()) + " " + SuExecutor.shellQuote(txtPath)
                            + " && chmod 0644 " + SuExecutor.shellQuote(txtPath)
            );
            tmpTxt.delete();
            if (mvRes.ok) {
                return new IntegrityHelper.OpResult(true, "ZIP 失敗已自動降級匯出遮蔽版日誌：" + txtPath);
            }
            return new IntegrityHelper.OpResult(false, "匯出診斷包失敗：" + mvRes.stderr);
        } catch (Throwable t) {
            return new IntegrityHelper.OpResult(false, "匯出診斷包失敗：" + t.getMessage());
        }
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws Exception {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
