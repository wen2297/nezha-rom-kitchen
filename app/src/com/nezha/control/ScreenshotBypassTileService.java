package com.nezha.control;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile for temporary, non-persistent FLAG_SECURE bypass.
 *
 * Uses `sys.nezha.temp_screenshot` (auto-resets to 0 on reboot).
 * Dynamically registers a one-shot ACTION_SCREEN_OFF receiver while active so locking
 * the screen automatically restores FLAG_SECURE protection with zero polling loops.
 */
public class ScreenshotBypassTileService extends TileService {

    private static volatile BroadcastReceiver sScreenOffResetReceiver;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean tempOn = PrivilegedHelper.getPropBool(NezhaProps.PROP_TEMP_SCREENSHOT, false);
            int permMode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, NezhaProps.SCREENSHOT_OFF);
            mMain.post(() -> renderTile(tempOn, permMode));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean current = PrivilegedHelper.getPropBool(NezhaProps.PROP_TEMP_SCREENSHOT, false);
            boolean next = !current;
            boolean ok = SuExecutor.execRoot("setprop " + NezhaProps.PROP_TEMP_SCREENSHOT + " " + (next ? "1" : "0")).ok;
            if (ok) {
                if (next) {
                    armScreenOffAutoReset(getApplicationContext());
                } else {
                    disarmScreenOffAutoReset(getApplicationContext());
                }
            }
            int permMode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, NezhaProps.SCREENSHOT_OFF);
            mMain.post(() -> {
                renderTile(ok ? next : current, permMode);
                Toast.makeText(
                        getApplicationContext(),
                        ok ? (next ? "已臨時允許截圖（息屏／重開機自動恢復保護）" : "已恢復防截圖保護") : "切換失敗（請確認已授權 Root）",
                        Toast.LENGTH_SHORT
                ).show();
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void renderTile(boolean tempOn, int permMode) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel("臨時截圖");
        if (tempOn) {
            t.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) t.setSubtitle("放行中（息屏復原）");
        } else {
            t.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                t.setSubtitle(permMode != NezhaProps.SCREENSHOT_OFF ? "關閉（永久模式中）" : "保護中");
            }
        }
        t.updateTile();
    }

    private static synchronized void armScreenOffAutoReset(Context appCtx) {
        if (sScreenOffResetReceiver != null) {
            return;
        }
        final Context ctx = appCtx.getApplicationContext();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    new Thread(() -> SuExecutor.execRoot("setprop " + NezhaProps.PROP_TEMP_SCREENSHOT + " 0"),
                            "nezha-temp-ss-reset").start();
                    disarmScreenOffAutoReset(ctx);
                }
            }
        };
        try {
            ctx.registerReceiver(receiver, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
            sScreenOffResetReceiver = receiver;
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void disarmScreenOffAutoReset(Context appCtx) {
        if (sScreenOffResetReceiver == null) {
            return;
        }
        try {
            appCtx.getApplicationContext().unregisterReceiver(sScreenOffResetReceiver);
        } catch (Throwable ignored) {
        }
        sScreenOffResetReceiver = null;
    }
}
