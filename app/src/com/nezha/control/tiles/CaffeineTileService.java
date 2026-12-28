package com.nezha.control.tiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nezha.control.SuExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Caffeine (Keep Screen Awake) with 5 cycle levels:
 *   0 (off) -> 5 (5m) -> 15 (15m) -> 30 (30m) -> -1 (infinite) -> 0 (off)
 *
 * Saves the user's original screen_off_timeout before activating, restores it
 * when turned off, on Intent.ACTION_SCREEN_OFF, or on BOOT_COMPLETED via
 * {@link #restoreIfNeeded(Context)}. UI updates always run on the main thread
 * through {@link TileHelper#updateTile}.
 */
public class CaffeineTileService extends TileService {

    private static final String PREFS_NAME = "nezha_caffeine_prefs";
    private static final String KEY_LEVEL = "caffeine_level";
    private static final String KEY_ORIG_TIMEOUT = "orig_screen_off_timeout";
    private static final int DEFAULT_ORIG_TIMEOUT_MS = 60000;
    private static final String LABEL = "咖啡因常亮";

    private static final int[] LEVELS = { 0, 5, 15, 30, -1 };

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private boolean mScreenOffRegistered = false;

    private final BroadcastReceiver mScreenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                return;
            }
            unregisterScreenOffReceiver();
            final Context appCtx = getApplicationContext();
            mExecutor.execute(() -> {
                restoreOriginalTimeout(appCtx);
                postTileUpdate(0);
            });
        }
    };

    /**
     * One-shot boot safety net: restores original screen_off_timeout if a previous
     * session left Caffeine active across a reboot or TileService recycle.
     */
    public static void restoreIfNeeded(Context ctx) {
        if (ctx == null) {
            return;
        }
        SharedPreferences sp = getPrefs(ctx);
        if (sp.getInt(KEY_LEVEL, 0) != 0) {
            restoreOriginalTimeout(ctx);
        }
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        int level = getLevel(this);
        if (level != 0) {
            registerScreenOffReceiver();
        }
        updateTileOnMain(level);
    }

    @Override
    public void onClick() {
        super.onClick();
        final int cur = getLevel(this);
        final int next = nextLevel(cur);
        final Context appCtx = getApplicationContext();
        saveLevel(appCtx, next);
        updateTileOnMain(next);

        if (next == 0) {
            unregisterScreenOffReceiver();
            mExecutor.execute(() -> restoreOriginalTimeout(appCtx));
        } else {
            registerScreenOffReceiver();
            mExecutor.execute(() -> {
                if (cur == 0) {
                    int orig = readCurrentTimeoutMs();
                    getPrefs(appCtx).edit().putInt(KEY_ORIG_TIMEOUT, orig).apply();
                }
                int targetMs = timeoutMsForLevel(next);
                SuExecutor.execRoot("settings put system screen_off_timeout " + targetMs);
            });
        }
    }

    @Override
    public void onDestroy() {
        unregisterScreenOffReceiver();
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private static void restoreOriginalTimeout(Context ctx) {
        SharedPreferences sp = getPrefs(ctx);
        int orig = sp.getInt(KEY_ORIG_TIMEOUT, DEFAULT_ORIG_TIMEOUT_MS);
        if (orig <= 0) {
            orig = DEFAULT_ORIG_TIMEOUT_MS;
        }
        SuExecutor.execRoot("settings put system screen_off_timeout " + orig);
        sp.edit().putInt(KEY_LEVEL, 0).apply();
    }

    private int readCurrentTimeoutMs() {
        try {
            SuExecutor.Result r = SuExecutor.execRoot("settings get system screen_off_timeout");
            if (r.ok && r.stdout != null) {
                int v = Integer.parseInt(r.stdout.trim());
                if (v > 0 && v < Integer.MAX_VALUE) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_ORIG_TIMEOUT_MS;
    }

    private static int nextLevel(int cur) {
        for (int i = 0; i < LEVELS.length; i++) {
            if (LEVELS[i] == cur) {
                return LEVELS[(i + 1) % LEVELS.length];
            }
        }
        return LEVELS[1];
    }

    private static int timeoutMsForLevel(int level) {
        if (level == 5) return 300000;
        if (level == 15) return 900000;
        if (level == 30) return 1800000;
        if (level == -1) return Integer.MAX_VALUE;
        return DEFAULT_ORIG_TIMEOUT_MS;
    }

    private static String subtitleForLevel(int level) {
        if (level == 5) return "常亮 5 分";
        if (level == 15) return "常亮 15 分";
        if (level == 30) return "常亮 30 分";
        if (level == -1) return "無限常亮";
        return "已關閉";
    }

    private void postTileUpdate(int level) {
        mMain.post(() -> updateTileOnMain(level));
    }

    private void updateTileOnMain(int level) {
        TileHelper.updateTile(
                this,
                level == 0 ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE,
                LABEL,
                subtitleForLevel(level)
        );
    }

    private synchronized void registerScreenOffReceiver() {
        if (mScreenOffRegistered) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            registerReceiver(mScreenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            mScreenOffRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private synchronized void unregisterScreenOffReceiver() {
        if (!mScreenOffRegistered) {
            return;
        }
        try {
            unregisterReceiver(mScreenOffReceiver);
        } catch (Throwable ignored) {
        }
        mScreenOffRegistered = false;
    }

    private static SharedPreferences getPrefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static int getLevel(Context ctx) {
        return getPrefs(ctx).getInt(KEY_LEVEL, 0);
    }

    private static void saveLevel(Context ctx, int level) {
        getPrefs(ctx).edit().putInt(KEY_LEVEL, level).apply();
    }
}
