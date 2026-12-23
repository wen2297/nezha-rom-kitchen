package com.nezha.control;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Timestamped configuration backup & restore helper (NezhaControl v2.5.0).
 *
 * Exports `/sdcard/Download/nezha_config_<yyyyMMdd_HHmmss>.json` with strict
 * secret scrubbing (NEVER exports Keybox XML, private keys, certificates, or tokens).
 * Provides schema validation and human-readable diff preview before importing.
 */
public final class ConfigBackupHelper {

    public static final int SCHEMA_VERSION = 3;
    public static final String DOWNLOAD_DIR = "/sdcard/Download";

    // Hardcoded secret key blacklist stripped from both export & import validation
    private static final Set<String> FORBIDDEN_SECRET_KEYS = new HashSet<>(Arrays.asList(
            "nezha_keybox_xml",
            "keybox_xml",
            "private_key",
            "privatekey",
            "certificate",
            "cert_chain",
            "pem",
            "api_key",
            "auth_token",
            "password",
            "secret"
    ));

    public static final class ValidationResult {
        public final boolean valid;
        public final String message;
        public final JSONObject json;

        public ValidationResult(boolean valid, String message, JSONObject json) {
            this.valid = valid;
            this.message = message;
            this.json = json;
        }
    }

    public static final class ExportResult {
        public final boolean ok;
        public final String path;
        public final String message;

        public ExportResult(boolean ok, String path, String message) {
            this.ok = ok;
            this.path = path;
            this.message = message;
        }
    }

    private ConfigBackupHelper() {
    }

    /**
     * Strip any forbidden secret/keybox/certificate fields from a JSONObject recursively.
     */
    public static JSONObject stripForbiddenFields(JSONObject src) {
        JSONObject clean = new JSONObject();
        if (src == null) return clean;
        Iterator<String> it = src.keys();
        while (it.hasNext()) {
            String key = it.next();
            String low = key.toLowerCase(Locale.US);
            if (FORBIDDEN_SECRET_KEYS.contains(low)
                    || low.contains("keybox_xml")
                    || low.contains("private_key")
                    || low.contains("certificate")) {
                continue;
            }
            Object val = src.opt(key);
            if (val instanceof String) {
                String sv = (String) val;
                String svLow = sv.toLowerCase(Locale.US);
                if (svLow.contains("begin private key")
                        || svLow.contains("begin ec private key")
                        || svLow.contains("begin rsa private key")
                        || svLow.contains("<androidattestation")
                        || svLow.contains("<privatekey")) {
                    continue;
                }
            }
            try {
                clean.put(key, val);
            } catch (Throwable ignored) {
            }
        }
        return clean;
    }

    public static ValidationResult validateImportJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return new ValidationResult(false, "設定檔內容為空", null);
        }
        String low = rawJson.toLowerCase(Locale.US);
        if (low.contains("private key-----") || low.contains("<privatekey") || low.contains("<androidattestation")) {
            return new ValidationResult(false, "拒絕匯入：檔案內含疑似私鑰或 Keybox XML 機密資料", null);
        }
        try {
            JSONObject obj = new JSONObject(rawJson.trim());
            int schema = obj.optInt("schema", -1);
            if (schema < 1 || schema > SCHEMA_VERSION + 2) {
                return new ValidationResult(false, "不支援的備份版本 schema=" + schema, null);
            }
            JSONObject sanitized = stripForbiddenFields(obj);
            int invalidCount = 0;
            if (sanitized.has("app_locales")) {
                JSONObject locObj = sanitized.optJSONObject("app_locales");
                if (locObj != null) {
                    JSONObject cleanLoc = new JSONObject();
                    Iterator<String> lit = locObj.keys();
                    while (lit.hasNext()) {
                        String pkg = lit.next().trim();
                        String tag = locObj.optString(pkg, "").trim();
                        if (AppLocaleHelper.isValidPackageName(pkg) && AppLocaleHelper.isValidLocaleTag(tag) && !tag.isEmpty()) {
                            cleanLoc.put(pkg, tag);
                        } else {
                            invalidCount++;
                        }
                    }
                    sanitized.put("app_locales", cleanLoc);
                } else {
                    sanitized.remove("app_locales");
                    invalidCount++;
                }
            }
            if (sanitized.has("app_angle_modes")) {
                JSONObject angObj = sanitized.optJSONObject("app_angle_modes");
                if (angObj != null) {
                    JSONObject cleanAng = new JSONObject();
                    Iterator<String> ait = angObj.keys();
                    while (ait.hasNext()) {
                        String pkg = ait.next().trim();
                        String mode = angObj.optString(pkg, "").trim();
                        if (AppLocaleHelper.isValidPackageName(pkg)
                                && (AppVulkanHelper.MODE_NATIVE.equals(mode) || AppVulkanHelper.MODE_ANGLE.equals(mode))) {
                            cleanAng.put(pkg, mode);
                        } else {
                            invalidCount++;
                        }
                    }
                    sanitized.put("app_angle_modes", cleanAng);
                } else {
                    sanitized.remove("app_angle_modes");
                    invalidCount++;
                }
            }
            if (sanitized.has("app_firewall_blocked")) {
                JSONArray fwArr = sanitized.optJSONArray("app_firewall_blocked");
                if (fwArr != null) {
                    JSONArray cleanFw = new JSONArray();
                    for (int i = 0; i < fwArr.length(); i++) {
                        String pkg = fwArr.optString(i, "").trim();
                        if (!AppFirewallHelper.isProtectedPackage(pkg)) {
                            cleanFw.put(pkg);
                        } else {
                            invalidCount++;
                        }
                    }
                    sanitized.put("app_firewall_blocked", cleanFw);
                } else {
                    sanitized.remove("app_firewall_blocked");
                    invalidCount++;
                }
            }
            if (sanitized.has("app_ops_overrides")) {
                JSONObject opsObj = sanitized.optJSONObject("app_ops_overrides");
                if (opsObj != null) {
                    JSONObject cleanOps = new JSONObject();
                    Iterator<String> pit = opsObj.keys();
                    while (pit.hasNext()) {
                        String pkg = pit.next().trim();
                        JSONObject perPkg = opsObj.optJSONObject(pkg);
                        if (!AppLocaleHelper.isValidPackageName(pkg) || perPkg == null) {
                            invalidCount++;
                            continue;
                        }
                        JSONObject cleanPerPkg = new JSONObject();
                        Iterator<String> oit = perPkg.keys();
                        while (oit.hasNext()) {
                            String op = oit.next().trim();
                            String mode = perPkg.optString(op, "").trim();
                            if (AppOpsHelper.isAllowedOp(op) && AppOpsHelper.isAllowedMode(mode)) {
                                cleanPerPkg.put(op.toUpperCase(Locale.US), mode.toLowerCase(Locale.US));
                            } else {
                                invalidCount++;
                            }
                        }
                        if (cleanPerPkg.length() > 0) cleanOps.put(pkg, cleanPerPkg);
                    }
                    sanitized.put("app_ops_overrides", cleanOps);
                } else {
                    sanitized.remove("app_ops_overrides");
                    invalidCount++;
                }
            }
            String note = invalidCount > 0
                    ? ("格式驗證通過（schema v" + schema + "，已略過 " + invalidCount + " 筆不合法項目）")
                    : ("格式驗證通過（schema v" + schema + "）");
            return new ValidationResult(true, note, sanitized);
        } catch (Throwable t) {
            return new ValidationResult(false, "JSON 解析失敗：" + t.getMessage(), null);
        }
    }

    /**
     * Build a concise diff preview comparing current values against an incoming JSONObject.
     */
    public static String buildDiffPreview(JSONObject current, JSONObject incoming) {
        if (incoming == null) return "(無可用資料)";
        StringBuilder sb = new StringBuilder();
        int changed = 0;
        String[] keys = {
                "screenshot_mode", "screenshot_packages", "hide_apps_enable",
                "hide_apps_config", "caller_rules", "scene_auto_enable",
                "scene_rules", "game_boost_pkgs", "spoof_config",
                "app_locales", "app_angle_modes", "app_firewall_blocked", "app_ops_overrides",
                "lock_120hz", "force_high_blur", "freeform_unlimited",
                "charge_limit", "hw_touch_300hz", "hw_camera_map",
                "touch_rate_mode", "touch_wet", "touch_edge", "ring_mode",
                "net_cc_mode", "net_cgnat_enable", "net_keepalive_time",
                "io_adios_enable", "zram_algo",
                "keybox_enable", "keybox_targets"
        };
        for (String k : keys) {
            if (!incoming.has(k)) continue;
            String curV = current != null ? String.valueOf(current.opt(k)) : "";
            String newV = String.valueOf(incoming.opt(k));
            if (!curV.equals(newV)) {
                changed++;
                String curDisp = curV.length() > 36 ? (curV.substring(0, 36) + "...") : curV;
                String newDisp = newV.length() > 36 ? (newV.substring(0, 36) + "...") : newV;
                sb.append("• ").append(k).append(": ").append(curDisp).append(" -> ").append(newDisp).append('\n');
            }
        }
        if (changed == 0) {
            return "目前設定與備份檔完全相同（0 項變更）。";
        }
        return "預計更新 " + changed + " 項設定：\n" + sb.toString().trim();
    }

    public static JSONObject buildCurrentConfigJson(Context ctx) {
        JSONObject root = new JSONObject();
        try {
            root.put("schema", SCHEMA_VERSION);
            root.put("exported_at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date()));

            // Screenshot rules
            root.put("screenshot_mode", PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0));
            JSONArray ssArr = new JSONArray();
            for (String p : NezhaProps.readScreenshotPackageList()) {
                ssArr.put(p);
            }
            root.put("screenshot_packages", ssArr);

            // Hidden apps + Wave 3 caller_rules
            root.put("hide_apps_enable", PrivilegedHelper.getProp(NezhaProps.PROP_HIDE_APPS_ENABLE, "1"));
            String hideB64 = PrivilegedHelper.getSetting(ctx, "secure", HiddenAppsHelper.SECURE_KEY_HIDE_CONFIG, "");
            if (hideB64 != null && !hideB64.trim().isEmpty()) {
                root.put("hide_apps_config", hideB64.trim());
            }
            HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(ctx);
            JSONObject crJson = new JSONObject();
            for (java.util.Map.Entry<String, Set<String>> e : hc.callerRules.entrySet()) {
                JSONArray tArr = new JSONArray();
                for (String tp : e.getValue()) tArr.put(tp);
                crJson.put(e.getKey(), tArr);
            }
            root.put("caller_rules", crJson);

            // Wave 3 Scene Auto-Profile rules
            root.put("scene_auto_enable", PrivilegedHelper.getProp(NezhaProps.PROP_SCENE_AUTO_ENABLE, "0"));
            String sceneB64 = PrivilegedHelper.getSetting(ctx, "secure", SceneRulesHelper.SECURE_KEY_SCENE_RULES, "");
            if (sceneB64 != null && !sceneB64.trim().isEmpty()) {
                root.put("scene_rules", sceneB64.trim());
            }

            // Game boost list
            JSONArray gArr = new JSONArray();
            for (String p : GameBoostHelper.readGameList(ctx)) {
                gArr.put(p);
            }
            root.put("game_boost_pkgs", gArr);

            // Spoof config
            String spoof = PrivilegedHelper.getSetting(ctx, "secure", SpoofHelper.SECURE_KEY_SPOOF, "");
            if (spoof != null && !spoof.trim().isEmpty()) {
                root.put("spoof_config", spoof.trim());
            }

            // Per-App Locales (non-empty only)
            if (ctx != null && ctx.getPackageManager() != null) {
                java.util.List<String> installedPkgs = new java.util.ArrayList<>();
                for (android.content.pm.ApplicationInfo ai : ctx.getPackageManager().getInstalledApplications(0)) {
                    if (ai != null && ai.packageName != null && !ai.packageName.equals(ctx.getPackageName())) {
                        installedPkgs.add(ai.packageName);
                    }
                }
                java.util.Map<String, String> locales = AppLocaleHelper.getBatchAppLocales(installedPkgs);
                if (!locales.isEmpty()) {
                    JSONObject locJson = new JSONObject();
                    for (java.util.Map.Entry<String, String> e : locales.entrySet()) {
                        if (AppLocaleHelper.isValidPackageName(e.getKey())
                                && AppLocaleHelper.isValidLocaleTag(e.getValue())
                                && !e.getValue().isEmpty()) {
                            locJson.put(e.getKey(), e.getValue());
                        }
                    }
                    if (locJson.length() > 0) root.put("app_locales", locJson);
                }
            }

            // Per-App ANGLE/Vulkan modes (exclude "default")
            AppVulkanHelper.AngleSelectionState angState = AppVulkanHelper.readSelectionState();
            if (!angState.malformed && !angState.map.isEmpty()) {
                JSONObject angJson = new JSONObject();
                for (java.util.Map.Entry<String, String> e : angState.map.entrySet()) {
                    String m = e.getValue();
                    if (AppLocaleHelper.isValidPackageName(e.getKey())
                            && (AppVulkanHelper.MODE_NATIVE.equals(m) || AppVulkanHelper.MODE_ANGLE.equals(m))) {
                        angJson.put(e.getKey(), m);
                    }
                }
                if (angJson.length() > 0) root.put("app_angle_modes", angJson);
            }

            // Per-App Firewall blocked packages (NEZHA_FW)
            Set<String> fwBlocked = AppFirewallHelper.readBlockedPackages(ctx);
            if (!fwBlocked.isEmpty()) {
                JSONArray fwArr = new JSONArray();
                for (String p : fwBlocked) {
                    if (!AppFirewallHelper.isProtectedPackage(p)) fwArr.put(p);
                }
                if (fwArr.length() > 0) root.put("app_firewall_blocked", fwArr);
            }

            // Display, framework & hardware preferences
            root.put("allow_downgrade", PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_DOWNGRADE, "0"));
            root.put("disable_sig_verify", PrivilegedHelper.getProp(NezhaProps.PROP_DISABLE_SIG_VERIFY, "0"));
            root.put("allow_sig_mismatch", PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_SIG_MISMATCH, "0"));
            root.put("skip_install_scan", PrivilegedHelper.getProp(InstallerHelper.PROP_SKIP_INSTALL_SCAN, "0"));
            root.put("face_weak_enable", PrivilegedHelper.getProp("persist.sys.nezha.face_weak_enable", "0"));
            root.put("skip_countdown", PrivilegedHelper.getProp("persist.sys.nezha.skip_countdown", "1"));
            root.put("lock_120hz", PrivilegedHelper.getProp(NezhaProps.PROP_LOCK_120HZ, "0"));
            root.put("force_high_blur", PrivilegedHelper.getProp(NezhaProps.PROP_FORCE_HIGH_BLUR, "0"));
            root.put("freeform_unlimited", PrivilegedHelper.getProp(NezhaProps.PROP_FREEFORM_UNLIMITED, "0"));
            root.put("charge_limit", PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0));
            root.put("hw_touch_300hz", PrivilegedHelper.getProp(NezhaProps.PROP_HW_TOUCH_300HZ, "0"));
            root.put("hw_camera_map", HardwareControlHelper.getCameraMapPreference());
            root.put("touch_rate_mode", TouchControlHelper.getSavedRateMode());
            root.put("touch_wet", TouchControlHelper.getSavedWetMode() ? "1" : "0");
            root.put("touch_edge", TouchControlHelper.getSavedEdgeLevel());
            root.put("ring_mode", FocusRingHelper.getSavedMode());
            root.put("net_cc_mode", KernelTuningHelper.getNetCcMode());
            root.put("net_cgnat_enable", KernelTuningHelper.isCgnatEnabled() ? "1" : "0");
            root.put("net_keepalive_time", KernelTuningHelper.getKeepaliveTime());
            root.put("io_adios_enable", KernelTuningHelper.isAdiosEnabled() ? "1" : "0");
            root.put("zram_algo", KernelTuningHelper.getZramAlgo());

            // Keybox mode & target list ONLY (never XML / private key / certs)
            root.put("keybox_enable", PrivilegedHelper.getProp(IntegrityHelper.PROP_KEYBOX_ENABLE, "0"));
            String kbTargets = PrivilegedHelper.getSetting(ctx, "secure", IntegrityHelper.SECURE_KEY_KEYBOX_TARGETS, "");
            if (kbTargets != null && !kbTargets.trim().isEmpty()) {
                root.put("keybox_targets", kbTargets.trim());
            }
        } catch (Throwable ignored) {
        }
        return stripForbiddenFields(root);
    }

    public static ExportResult exportTimestampedBackup(Context ctx) {
        try {
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String path = DOWNLOAD_DIR + "/nezha_config_" + ts + ".json";
            JSONObject obj = buildCurrentConfigJson(ctx);
            String json = obj.toString(2);
            String cmd = "mkdir -p " + DOWNLOAD_DIR
                    + " && cat << 'NEZHA_CFG_EOF' > " + SuExecutor.shellQuote(path) + "\n"
                    + json + "\nNEZHA_CFG_EOF\n";
            SuExecutor.Result res = SuExecutor.execRoot(cmd);
            if (res.ok) {
                return new ExportResult(true, path, "已匯出不含私鑰之設定備份：\n" + path);
            }
            return new ExportResult(false, "", "匯出失敗：" + res.stderr);
        } catch (Throwable t) {
            return new ExportResult(false, "", "匯出異常：" + t.getMessage());
        }
    }

    public static String readFileUtf8(String path) {
        if (path == null || path.trim().isEmpty()) return "";
        SuExecutor.Result res = SuExecutor.execRoot("cat " + SuExecutor.shellQuote(path.trim()));
        return (res.ok && res.stdout != null) ? res.stdout : "";
    }

    public static String findLatestBackupPath() {
        SuExecutor.Result res = SuExecutor.execRoot(
                "ls -1t " + DOWNLOAD_DIR + "/nezha_config_*.json 2>/dev/null | head -n 1"
        );
        if (res.ok && res.stdout != null && !res.stdout.trim().isEmpty()) {
            return res.stdout.trim();
        }
        File fallback = new File(BackupRestoreHelper.BACKUP_PATH);
        return fallback.getAbsolutePath();
    }

    public static final class ApplyResult {
        public final boolean ok;
        public final String message;

        public ApplyResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message != null ? message : "";
        }
    }

    public static boolean applyValidatedConfig(Context ctx, JSONObject raw) {
        return applyValidatedConfigDetailed(ctx, raw).ok;
    }

    public static ApplyResult applyValidatedConfigDetailed(Context ctx, JSONObject raw) {
        JSONObject cfg = stripForbiddenFields(raw);
        int locOk = 0;
        int locSkip = 0;
        int angOk = 0;
        int angSkip = 0;
        try {
            if (cfg.has("screenshot_mode")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(cfg.optInt("screenshot_mode", 0)));
            }
            JSONArray ssArr = cfg.optJSONArray("screenshot_packages");
            if (ssArr != null) {
                Set<String> pkgs = new LinkedHashSet<>();
                for (int i = 0; i < ssArr.length(); i++) {
                    String p = ssArr.optString(i, "").trim();
                    if (!p.isEmpty()) pkgs.add(p);
                }
                NezhaProps.writeScreenshotPackageList(pkgs);
            }
            if (cfg.has("hide_apps_enable")) {
                HiddenAppsHelper.setHideEnabled(!"0".equals(cfg.optString("hide_apps_enable", "1")));
            }
            String hideB64 = cfg.optString("hide_apps_config", "");
            if (!hideB64.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", HiddenAppsHelper.SECURE_KEY_HIDE_CONFIG, hideB64);
                HiddenAppsHelper.saveConfig(ctx, HiddenAppsHelper.readConfig(ctx));
            }
            JSONObject crObj = cfg.optJSONObject("caller_rules");
            if (crObj != null) {
                HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(ctx);
                Iterator<String> it = crObj.keys();
                while (it.hasNext()) {
                    String caller = it.next().trim();
                    JSONArray tArr = crObj.optJSONArray(caller);
                    if (caller.isEmpty() || tArr == null) continue;
                    Set<String> targets = new LinkedHashSet<>();
                    for (int i = 0; i < tArr.length(); i++) {
                        String tp = tArr.optString(i, "").trim();
                        if (!HiddenAppsHelper.isProtectedTarget(tp) && ArtOptimizerHelper.isSafePackageName(tp)) {
                            targets.add(tp);
                        }
                    }
                    if (!targets.isEmpty()) hc.callerRules.put(caller, targets);
                }
                HiddenAppsHelper.saveConfig(ctx, hc);
            }
            if (cfg.has("scene_auto_enable")) {
                SceneRulesHelper.setSceneAutoEnabled("1".equals(cfg.optString("scene_auto_enable", "0")));
            }
            String sceneB64 = cfg.optString("scene_rules", "");
            if (!sceneB64.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", SceneRulesHelper.SECURE_KEY_SCENE_RULES, sceneB64);
                SceneRulesHelper.saveRules(ctx, SceneRulesHelper.readRules(ctx));
            }
            JSONArray gArr = cfg.optJSONArray("game_boost_pkgs");
            if (gArr != null) {
                Set<String> gPkgs = new LinkedHashSet<>();
                for (int i = 0; i < gArr.length(); i++) {
                    String p = gArr.optString(i, "").trim();
                    if (ArtOptimizerHelper.isSafePackageName(p)) gPkgs.add(p);
                }
                GameBoostHelper.saveGameList(ctx, gPkgs);
            }
            String spoof = cfg.optString("spoof_config", "");
            if (!spoof.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", SpoofHelper.SECURE_KEY_SPOOF, spoof);
            }
            JSONObject locObj = cfg.optJSONObject("app_locales");
            if (locObj != null) {
                Iterator<String> lit = locObj.keys();
                while (lit.hasNext()) {
                    String pkg = lit.next().trim();
                    String tag = locObj.optString(pkg, "").trim();
                    if (!AppLocaleHelper.isValidPackageName(pkg) || !AppLocaleHelper.isValidLocaleTag(tag) || tag.isEmpty()) {
                        locSkip++;
                        continue;
                    }
                    AppLocaleHelper.OpResult lr = AppLocaleHelper.setAppLocales(pkg, tag, false);
                    if (lr.ok) locOk++;
                    else locSkip++;
                }
            }
            JSONObject angObj = cfg.optJSONObject("app_angle_modes");
            if (angObj != null) {
                Iterator<String> ait = angObj.keys();
                while (ait.hasNext()) {
                    String pkg = ait.next().trim();
                    String mode = angObj.optString(pkg, "").trim();
                    if (!AppLocaleHelper.isValidPackageName(pkg)
                            || (!AppVulkanHelper.MODE_NATIVE.equals(mode) && !AppVulkanHelper.MODE_ANGLE.equals(mode))) {
                        angSkip++;
                        continue;
                    }
                    AppVulkanHelper.OpResult ar = AppVulkanHelper.setAppAngleMode(pkg, mode, false);
                    if (ar.ok) angOk++;
                    else angSkip++;
                }
            }
            JSONArray fwArr = cfg.optJSONArray("app_firewall_blocked");
            if (fwArr != null) {
                Set<String> fwSet = new LinkedHashSet<>();
                for (int i = 0; i < fwArr.length(); i++) {
                    String p = fwArr.optString(i, "").trim();
                    if (!AppFirewallHelper.isProtectedPackage(p)) fwSet.add(p);
                }
                AppFirewallHelper.saveAndApply(ctx, fwSet);
            }
            JSONObject opsObj = cfg.optJSONObject("app_ops_overrides");
            if (opsObj != null) {
                Iterator<String> pit = opsObj.keys();
                while (pit.hasNext()) {
                    String pkg = pit.next().trim();
                    JSONObject perPkg = opsObj.optJSONObject(pkg);
                    if (!AppLocaleHelper.isValidPackageName(pkg) || perPkg == null) continue;
                    Iterator<String> oit = perPkg.keys();
                    while (oit.hasNext()) {
                        String op = oit.next().trim();
                        String mode = perPkg.optString(op, "").trim();
                        if (AppOpsHelper.isAllowedOp(op) && AppOpsHelper.isAllowedMode(mode)) {
                            AppOpsHelper.setAppOpMode(pkg, op, mode);
                        }
                    }
                }
            }
            if (cfg.has("allow_downgrade")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_ALLOW_DOWNGRADE, "1".equals(cfg.optString("allow_downgrade", "0")) ? "1" : "0");
            }
            if (cfg.has("disable_sig_verify")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_DISABLE_SIG_VERIFY, "1".equals(cfg.optString("disable_sig_verify", "0")) ? "1" : "0");
            }
            if (cfg.has("allow_sig_mismatch")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_ALLOW_SIG_MISMATCH, "1".equals(cfg.optString("allow_sig_mismatch", "0")) ? "1" : "0");
            }
            if (cfg.has("skip_install_scan")) {
                InstallerHelper.applySkipInstallScan("1".equals(cfg.optString("skip_install_scan", "0")));
            }
            if (cfg.has("face_weak_enable")) {
                PrivilegedHelper.setProp("persist.sys.nezha.face_weak_enable", "1".equals(cfg.optString("face_weak_enable", "0")) ? "1" : "0");
            }
            if (cfg.has("skip_countdown")) {
                PrivilegedHelper.setProp("persist.sys.nezha.skip_countdown", "0".equals(cfg.optString("skip_countdown", "1")) ? "0" : "1");
            }
            if (cfg.has("lock_120hz")) {
                DisplayRefreshHelper.setRefreshMode(ctx, "1".equals(cfg.optString("lock_120hz", "0")));
            }
            if (cfg.has("force_high_blur")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_FORCE_HIGH_BLUR, cfg.optString("force_high_blur", "0"));
            }
            if (cfg.has("freeform_unlimited")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_FREEFORM_UNLIMITED, cfg.optString("freeform_unlimited", "0"));
            }
            if (cfg.has("charge_limit")) {
                BatteryChargeHelper.setChargeLimit(cfg.optInt("charge_limit", 0));
                BatteryWatchdogService.syncServiceState(ctx);
            }
            if (cfg.has("hw_touch_300hz")) {
                HardwareControlHelper.setTouch300HzPreference("1".equals(cfg.optString("hw_touch_300hz", "0")));
            }
            if (cfg.has("hw_camera_map")) {
                HardwareControlHelper.setCameraMapPreference(cfg.optString("hw_camera_map", "stock"));
            }
            if (cfg.has("touch_rate_mode")) {
                String rm = cfg.optString("touch_rate_mode", "auto");
                if (TouchControlHelper.isValidRateMode(rm)) TouchControlHelper.setRateMode(rm);
            }
            if (cfg.has("touch_wet")) {
                TouchControlHelper.setWetMode("1".equals(cfg.optString("touch_wet", "0")));
            }
            if (cfg.has("touch_edge")) {
                int lv = cfg.optInt("touch_edge", 0);
                if (TouchControlHelper.isValidEdgeLevel(lv)) TouchControlHelper.setEdgeLevel(lv);
            }
            if (cfg.has("ring_mode")) {
                String rg = cfg.optString("ring_mode", "off");
                if (FocusRingHelper.isValidMode(rg)) FocusRingHelper.setMode(rg);
            }
            if (cfg.has("net_cc_mode")) {
                String cc = cfg.optString("net_cc_mode", "bbr3");
                if (KernelTuningHelper.isValidCcMode(cc)) PrivilegedHelper.setProp(KernelTuningHelper.PROP_NET_CC_MODE, cc);
            }
            if (cfg.has("net_cgnat_enable")) {
                PrivilegedHelper.setProp(KernelTuningHelper.PROP_NET_CGNAT_ENABLE, "0".equals(cfg.optString("net_cgnat_enable", "1")) ? "0" : "1");
            }
            if (cfg.has("net_keepalive_time")) {
                int ka = cfg.optInt("net_keepalive_time", 240);
                if (KernelTuningHelper.isValidKeepalive(ka)) PrivilegedHelper.setProp(KernelTuningHelper.PROP_NET_KEEPALIVE_TIME, String.valueOf(ka));
            }
            if (cfg.has("io_adios_enable")) {
                PrivilegedHelper.setProp(KernelTuningHelper.PROP_IO_ADIOS_ENABLE, "0".equals(cfg.optString("io_adios_enable", "1")) ? "0" : "1");
            }
            if (cfg.has("zram_algo")) {
                String za = cfg.optString("zram_algo", "lz4");
                if (KernelTuningHelper.isValidZramAlgo(za)) PrivilegedHelper.setProp(KernelTuningHelper.PROP_ZRAM_ALGO, za);
            }
            if (cfg.has("keybox_enable")) {
                IntegrityHelper.setKeyboxEnabled("1".equals(cfg.optString("keybox_enable", "0")));
            }
            String kbTargets = cfg.optString("keybox_targets", "");
            if (!kbTargets.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", IntegrityHelper.SECURE_KEY_KEYBOX_TARGETS, kbTargets);
            }
            StringBuilder msg = new StringBuilder("設定已還原完成！");
            if (locOk + locSkip > 0) {
                msg.append(" 語系成功 ").append(locOk).append(" / 略過 ").append(locSkip);
            }
            if (angOk + angSkip > 0) {
                msg.append("；圖形成功 ").append(angOk).append(" / 略過 ").append(angSkip);
            }
            return new ApplyResult(true, msg.toString());
        } catch (Throwable t) {
            return new ApplyResult(false, "還原套用失敗：" + t.getMessage());
        }
    }
}
