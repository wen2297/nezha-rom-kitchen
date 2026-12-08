package com.nezha.control;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One-tap JSON backup & restore of all NezhaControl toggles and screenshot lists
 * to /sdcard/Download/nezha_backup.json.
 */
public final class BackupRestoreHelper {

    public static final String BACKUP_PATH = "/sdcard/Download/nezha_backup.json";

    private BackupRestoreHelper() {
    }

    public static boolean exportBackup(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            root.put("schema", 1);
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

            if ("1".equals(root.optString("lock_120hz", "0"))) {
                PrivilegedHelper.putSetting(ctx, "system", "min_refresh_rate", "120.0");
                PrivilegedHelper.putSetting(ctx, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "1");
            } else {
                PrivilegedHelper.putSetting(ctx, "system", "min_refresh_rate", "1.0");
                PrivilegedHelper.putSetting(ctx, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "0");
            }

            BatteryChargeHelper.setChargeLimit(root.optInt("charge_limit", 0));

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

            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
