package com.nezha.control;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One-tap JSON backup & restore (schema v2) of all NezhaControl v2.3 settings
 * to /sdcard/Download/nezha_backup.json.
 *
 * Security note: Private keybox XML content is intentionally NOT exported to
 * plaintext storage; only `keybox_enable` and `keybox_targets` are backed up.
 */
public final class BackupRestoreHelper {

    public static final int SCHEMA_VERSION = 2;
    public static final String BACKUP_PATH = "/sdcard/Download/nezha_backup.json";

    private BackupRestoreHelper() {
    }

    public static boolean exportBackup(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            root.put("schema", SCHEMA_VERSION);

            // Framework & core toggles
            root.put("allow_downgrade", PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_DOWNGRADE, "0"));
            root.put("disable_sig_verify", PrivilegedHelper.getProp(NezhaProps.PROP_DISABLE_SIG_VERIFY, "0"));
            root.put("allow_sig_mismatch", PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_SIG_MISMATCH, "0"));
            root.put("screenshot_mode", PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0));

            JSONArray pkgs = new JSONArray();
            for (String p : NezhaProps.readScreenshotPackageList()) {
                pkgs.put(p);
            }
            root.put("screenshot_packages", pkgs);

            root.put("lock_120hz", PrivilegedHelper.getProp(NezhaProps.PROP_LOCK_120HZ, "0"));
            root.put("overlay_detail", PrivilegedHelper.getProp(NezhaProps.PROP_OVERLAY_DETAIL, "1"));
            root.put("game_turbo", PrivilegedHelper.getProp(NezhaProps.PROP_GAME_TURBO, "0"));
            root.put("freeform_unlimited", PrivilegedHelper.getProp(NezhaProps.PROP_FREEFORM_UNLIMITED, "0"));
            root.put("force_high_blur", PrivilegedHelper.getProp(NezhaProps.PROP_FORCE_HIGH_BLUR, "0"));
            root.put("charge_limit", PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0));
            root.put("phantom_unlock", PrivilegedHelper.getProp(NezhaProps.PROP_PHANTOM_UNLOCK, "0"));
            root.put("block_ads", PrivilegedHelper.getProp(NezhaProps.PROP_BLOCK_ADS, "0"));
            root.put("block_ota", PrivilegedHelper.getProp(NezhaProps.PROP_BLOCK_OTA, "0"));
            root.put("force_multi_window", PrivilegedHelper.getSetting(ctx, "global", "force_resizable_activities", "0"));
            root.put("anim_scale", PrivilegedHelper.getSetting(ctx, "global", "window_animation_scale", "1.0"));
            root.put("clock_seconds", PrivilegedHelper.getSetting(ctx, "secure", "clock_seconds", "0"));
            root.put("captive_portal_mode", PrivilegedHelper.getSetting(ctx, "global", "captive_portal_mode", "1"));
            root.put("private_dns_mode", PrivilegedHelper.getSetting(ctx, "global", "private_dns_mode", "opportunistic"));
            root.put("private_dns_specifier", PrivilegedHelper.getSetting(ctx, "global", "private_dns_specifier", ""));

            // v2.3: Hidden App Space
            root.put("hide_apps_enable", PrivilegedHelper.getProp(NezhaProps.PROP_HIDE_APPS_ENABLE, "1"));
            root.put("hide_space_lock", PrivilegedHelper.getProp(NezhaProps.PROP_HIDE_SPACE_LOCK, "0"));
            String hideCfgB64 = PrivilegedHelper.getSetting(ctx, "secure", HiddenAppsHelper.SECURE_KEY_HIDE_CONFIG, "");
            if (hideCfgB64 != null && !hideCfgB64.trim().isEmpty()) {
                root.put("hide_apps_config", hideCfgB64.trim());
            }

            // v2.3: Game Boost & Page Cache / UFS settings
            JSONArray gameArr = new JSONArray();
            for (String p : GameBoostHelper.readGameList(ctx)) {
                gameArr.put(p);
            }
            root.put("game_boost_pkgs", gameArr);
            root.put("max_cached_procs", PrivilegedHelper.getPropInt(NezhaProps.PROP_MAX_CACHED_PROCS, 0));
            root.put("vfs_cache_pressure", PrivilegedHelper.getPropInt(NezhaProps.PROP_VFS_CACHE_PRESSURE, 0));
            root.put("ufs_read_ahead", PrivilegedHelper.getPropInt(NezhaProps.PROP_UFS_READ_AHEAD, 0));
            root.put("fast_boot_apply", PrivilegedHelper.getProp(NezhaProps.PROP_FAST_BOOT_APPLY, "0"));

            // v2.3: Per-App Spoof config
            String spoofCfg = PrivilegedHelper.getSetting(ctx, "secure", SpoofHelper.SECURE_KEY_SPOOF, "");
            if (spoofCfg != null && !spoofCfg.trim().isEmpty()) {
                root.put("spoof_config", spoofCfg.trim());
            }

            // v2.3: Animation feel & boot auto-apply
            String animCfg = PrivilegedHelper.getSetting(ctx, "secure", AnimationHelper.SECURE_KEY_ANIM_CONFIG, "");
            if (animCfg != null && !animCfg.trim().isEmpty()) {
                root.put("anim_config", animCfg.trim());
            }
            root.put("anim_boot_apply", PrivilegedHelper.getProp(NezhaProps.PROP_ANIM_BOOT_APPLY, "0"));

            // v2.3: Keybox toggle & target list ONLY (never plaintext private keys)
            root.put("keybox_enable", PrivilegedHelper.getProp(IntegrityHelper.PROP_KEYBOX_ENABLE, "0"));
            String kbTargets = PrivilegedHelper.getSetting(ctx, "secure", IntegrityHelper.SECURE_KEY_KEYBOX_TARGETS, "");
            if (kbTargets != null && !kbTargets.trim().isEmpty()) {
                root.put("keybox_targets", kbTargets.trim());
            }

            String json = root.toString(2);
            String cmd = "mkdir -p /sdcard/Download && cat << 'NEZHA_JSON_EOF' > " + BACKUP_PATH + "\n"
                    + json + "\nNEZHA_JSON_EOF\n";
            return PrivilegedHelper.execRoot(cmd).ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean importBackup(Context ctx) {
        try {
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot("cat " + BACKUP_PATH);
            if (!res.ok || res.stdout.trim().isEmpty()) {
                return false;
            }
            JSONObject root = new JSONObject(res.stdout);

            // Core framework toggles
            PrivilegedHelper.setProp(NezhaProps.PROP_ALLOW_DOWNGRADE, root.optString("allow_downgrade", "0"));
            PrivilegedHelper.setProp(NezhaProps.PROP_DISABLE_SIG_VERIFY, root.optString("disable_sig_verify", "0"));
            PrivilegedHelper.setProp(NezhaProps.PROP_ALLOW_SIG_MISMATCH, root.optString("allow_sig_mismatch", "0"));
            PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(root.optInt("screenshot_mode", 0)));
            PrivilegedHelper.setProp(NezhaProps.PROP_OVERLAY_DETAIL, root.optString("overlay_detail", "1"));
            PrivilegedHelper.setProp(NezhaProps.PROP_FREEFORM_UNLIMITED, root.optString("freeform_unlimited", "0"));
            PrivilegedHelper.setProp(NezhaProps.PROP_FORCE_HIGH_BLUR, root.optString("force_high_blur", "0"));

            JSONArray arr = root.optJSONArray("screenshot_packages");
            if (arr != null) {
                Set<String> pkgs = new LinkedHashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "").trim();
                    if (!p.isEmpty()) pkgs.add(p);
                }
                NezhaProps.writeScreenshotPackageList(pkgs);
            }

            String scale = root.optString("anim_scale", "1.0");
            PrivilegedHelper.putSetting(ctx, "global", "window_animation_scale", scale);
            PrivilegedHelper.putSetting(ctx, "global", "transition_animation_scale", scale);
            PrivilegedHelper.putSetting(ctx, "global", "animator_duration_scale", scale);

            String mw = root.optString("force_multi_window", "0");
            PrivilegedHelper.putSetting(ctx, "global", "force_resizable_activities", mw);
            PrivilegedHelper.putSetting(ctx, "global", "enable_freeform_support", mw);
            PrivilegedHelper.putSetting(ctx, "global", "enable_non_resizable_multi_window", mw);

            PrivilegedHelper.putSetting(ctx, "secure", "clock_seconds", root.optString("clock_seconds", "0"));
            PrivilegedHelper.putSetting(ctx, "global", "captive_portal_mode", root.optString("captive_portal_mode", "1"));

            String dnsMode = root.optString("private_dns_mode", "opportunistic");
            String dnsHost = root.optString("private_dns_specifier", "");
            PrivilegedHelper.putSetting(ctx, "global", "private_dns_mode", dnsMode);
            if ("hostname".equals(dnsMode) && !dnsHost.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "global", "private_dns_specifier", dnsHost);
            }

            // Unified refresh-rate split helper (LTPO 1Hz standby <-> Game 120Hz)
            DisplayRefreshHelper.setRefreshMode(ctx, "1".equals(root.optString("lock_120hz", "0")));

            // Charge limit (event-driven BatteryWatchdogService, zero polling daemon)
            BatteryChargeHelper.setChargeLimit(root.optInt("charge_limit", 0));
            BatteryWatchdogService.syncServiceState(ctx);

            String gameTurbo = root.optString("game_turbo", "0");
            PrivilegedHelper.setProp(NezhaProps.PROP_GAME_TURBO, gameTurbo);
            PrivilegedHelper.execRoot("1".equals(gameTurbo)
                    ? "pm disable-user --user 0 com.xiaomi.joyose 2>/dev/null || true"
                    : "pm enable com.xiaomi.joyose 2>/dev/null || true");

            String blockOta = root.optString("block_ota", "0");
            PrivilegedHelper.setProp(NezhaProps.PROP_BLOCK_OTA, blockOta);
            PrivilegedHelper.execRoot("1".equals(blockOta)
                    ? "pm disable-user --user 0 com.android.updater 2>/dev/null || true"
                    : "pm enable com.android.updater 2>/dev/null || true");

            String phantom = root.optString("phantom_unlock", "0");
            if ("1".equals(phantom)) {
                PrivilegedHelper.execRoot(
                        "device_config set_sync_disabled_for_tests persistent\n"
                                + "device_config put activity_manager max_phantom_processes 2147483647\n"
                                + "settings put global settings_enable_monitor_phantom_procs false\n"
                                + "setprop " + NezhaProps.PROP_PHANTOM_UNLOCK + " 1\n"
                );
            } else {
                PrivilegedHelper.execRoot(
                        "device_config set_sync_disabled_for_tests none\n"
                                + "device_config put activity_manager max_phantom_processes 32\n"
                                + "settings put global settings_enable_monitor_phantom_procs true\n"
                                + "setprop " + NezhaProps.PROP_PHANTOM_UNLOCK + " 0\n"
                );
            }

            String blockAds = root.optString("block_ads", "0");
            String[] adPkgs = {
                    "com.miui.systemAdSolution",
                    "com.miui.analytics",
                    "com.miui.msa.global",
                    "com.miui.daemon"
            };
            StringBuilder adCmd = new StringBuilder();
            if ("1".equals(blockAds)) {
                adCmd.append("settings put global personalized_ad_enabled 0\n");
                adCmd.append("settings put secure miui_rec_enable 0\n");
                adCmd.append("settings put secure upload_log_pref 0\n");
                for (String p : adPkgs) {
                    adCmd.append("pm disable-user --user 0 ").append(p).append(" 2>/dev/null || true\n");
                }
                adCmd.append("setprop ").append(NezhaProps.PROP_BLOCK_ADS).append(" 1\n");
            } else {
                adCmd.append("settings put global personalized_ad_enabled 1\n");
                adCmd.append("settings put secure miui_rec_enable 1\n");
                for (String p : adPkgs) {
                    adCmd.append("pm enable ").append(p).append(" 2>/dev/null || true\n");
                }
                adCmd.append("setprop ").append(NezhaProps.PROP_BLOCK_ADS).append(" 0\n");
            }
            PrivilegedHelper.execRoot(adCmd.toString());

            // v2.3: Hidden App Space restore
            if (root.has("hide_apps_enable")) {
                HiddenAppsHelper.setHideEnabled(!"0".equals(root.optString("hide_apps_enable", "1")));
            }
            if (root.has("hide_space_lock")) {
                HiddenAppsHelper.setSpaceLockEnabled("1".equals(root.optString("hide_space_lock", "0")));
            }
            String hideCfgB64 = root.optString("hide_apps_config", "");
            if (!hideCfgB64.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", HiddenAppsHelper.SECURE_KEY_HIDE_CONFIG, hideCfgB64);
                HiddenAppsHelper.HideConfig parsed = HiddenAppsHelper.readConfig(ctx);
                HiddenAppsHelper.saveConfig(ctx, parsed);
            }

            // v2.3: Game Boost & Page Cache / UFS restore (respects nezha_tuner guard)
            JSONArray gameArr = root.optJSONArray("game_boost_pkgs");
            if (gameArr != null) {
                Set<String> gPkgs = new LinkedHashSet<>();
                for (int i = 0; i < gameArr.length(); i++) {
                    String p = gameArr.optString(i, "").trim();
                    if (ArtOptimizerHelper.isSafePackageName(p)) {
                        gPkgs.add(p);
                    }
                }
                GameBoostHelper.saveGameList(ctx, gPkgs);
            }
            int maxCached = root.optInt("max_cached_procs", 0);
            if (GameBoostHelper.isValidCachedProcs(maxCached)) {
                GameBoostHelper.applyMaxCachedProcesses(maxCached);
            }
            if (!GameBoostHelper.isNezhaTunerModuleActive()) {
                int vfsP = root.optInt("vfs_cache_pressure", 0);
                if (GameBoostHelper.isValidVfsCachePressure(vfsP)) {
                    GameBoostHelper.applyVfsCachePressure(vfsP, false);
                }
                int ufsKb = root.optInt("ufs_read_ahead", 0);
                if (GameBoostHelper.isValidReadAheadKb(ufsKb)) {
                    GameBoostHelper.applyUfsReadAheadKb(ufsKb, false);
                }
            }
            if (root.has("fast_boot_apply")) {
                GameBoostHelper.setFastBootApplyEnabled("1".equals(root.optString("fast_boot_apply", "0")));
            }

            // v2.3: Per-App Spoof config restore
            String spoofCfg = root.optString("spoof_config", "");
            if (!spoofCfg.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", SpoofHelper.SECURE_KEY_SPOOF, spoofCfg);
            }

            // v2.3: Animation config & boot auto-apply restore
            String animCfg = root.optString("anim_config", "");
            if (!animCfg.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", AnimationHelper.SECURE_KEY_ANIM_CONFIG, animCfg);
            }
            if (root.has("anim_boot_apply")) {
                PrivilegedHelper.setProp(NezhaProps.PROP_ANIM_BOOT_APPLY, root.optString("anim_boot_apply", "0"));
            }

            // v2.3: Keybox toggle & target list restore
            if (root.has("keybox_enable")) {
                PrivilegedHelper.setProp(IntegrityHelper.PROP_KEYBOX_ENABLE, root.optString("keybox_enable", "0"));
            }
            String kbTargets = root.optString("keybox_targets", "");
            if (!kbTargets.isEmpty()) {
                PrivilegedHelper.putSetting(ctx, "secure", IntegrityHelper.SECURE_KEY_KEYBOX_TARGETS, kbTargets);
            }

            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
