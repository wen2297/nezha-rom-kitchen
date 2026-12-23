package com.nezha.control;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Persistent FLAG_SECURE Screenshot Mode Toggle
 * (distinct from ScreenshotBypassTileService which is temporary until screen-off).
 */
public class TileScreenshotService extends TileService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            int mode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
            mMain.post(() -> updateTile(mode));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            int cur = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
            int next = (cur == NezhaProps.SCREENSHOT_OFF) ? NezhaProps.SCREENSHOT_GLOBAL : NezhaProps.SCREENSHOT_OFF;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(next));
            int actual = ok ? next : cur;
            mMain.post(() -> {
                updateTile(actual);
                if (!ok) {
                    Toast.makeText(getApplicationContext(), "切換失敗（請確認已授權 Root）", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void updateTile(int mode) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(mode != NezhaProps.SCREENSHOT_OFF ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        String label = "截圖解除";
        String sub = "永久模式關閉";
        if (mode == NezhaProps.SCREENSHOT_GLOBAL) {
            label = "全域截圖";
            sub = "永久全域放行";
        } else if (mode == NezhaProps.SCREENSHOT_WHITELIST) {
            label = "截圖白名單";
            sub = "依名單放行";
        } else if (mode == NezhaProps.SCREENSHOT_BLACKLIST) {
            label = "截圖黑名單";
            sub = "依名單排除";
        }
        t.setLabel(label);
        if (Build.VERSION.SDK_INT >= 29) {
            t.setSubtitle(sub);
        }
        t.updateTile();
    }
}
