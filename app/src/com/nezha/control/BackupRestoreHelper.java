package com.nezha.control;

import android.content.Context;

import org.json.JSONObject;

/**
 * Legacy schema v2 compatibility facade delegating directly to {@link ConfigBackupHelper}.
 * Eliminates ~230 lines of duplicate JSON backup/restore logic while preserving
 * v2 schema compatibility and legacy path fallback (`/sdcard/Download/nezha_backup.json`).
 *
 * Security note: Private keybox XML content is NEVER exported to plaintext storage.
 */
public final class BackupRestoreHelper {

    public static final int SCHEMA_VERSION = 2;
    public static final String BACKUP_PATH = "/sdcard/Download/nezha_backup.json";

    /** Legacy v2 supported field names preserved for schema verification. */
    public static final String[] V2_KEYS = {
            "hide_apps_config",
            "game_boost_pkgs",
            "max_cached_procs",
            "vfs_cache_pressure",
            "ufs_read_ahead",
            "spoof_config",
            "anim_config",
            "keybox_enable",
            "keybox_targets"
    };

    private BackupRestoreHelper() {
    }

    public static boolean exportBackup(Context ctx) {
        return ConfigBackupHelper.exportTimestampedBackup(ctx).ok;
    }

    public static boolean importBackup(Context ctx) {
        String raw = ConfigBackupHelper.readFileUtf8(BACKUP_PATH);
        ConfigBackupHelper.ValidationResult vr = ConfigBackupHelper.validateImportJson(raw);
        if (!vr.valid || vr.json == null) {
            return false;
        }
        JSONObject cfg = vr.json;
        if (cfg.has("lock_120hz")) {
            DisplayRefreshHelper.setRefreshMode(ctx, "1".equals(cfg.optString("lock_120hz", "0")));
        }
        return ConfigBackupHelper.applyValidatedConfigDetailed(ctx, cfg).ok;
    }
}
