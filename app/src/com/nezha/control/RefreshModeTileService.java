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
 * Event-driven Quick Settings Tile for switching between
 * LTPO 1Hz Standby Power-Saving Mode and Game 120Hz Mode.
 * Zero background polling or resident services; honest async execution.
 */
public class RefreshModeTileService extends TileService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean locked = DisplayRefreshHelper.isGameHighRefreshEnabled();
            mMain.post(() -> updateTile(locked));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = DisplayRefreshHelper.isGameHighRefreshEnabled();
            boolean next = !cur;
            boolean ok = DisplayRefreshHelper.setRefreshMode(getApplicationContext(), next);
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                updateTile(actual);
                if (!ok) {
                    Toast.makeText(getApplicationContext(), "刷新率切換失敗（請確認已授權 Root）", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void updateTile(boolean gameHighRefresh) {
        Tile t = getQsTile();
        if (t == null) {
            return;
        }
        t.setState(gameHighRefresh ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(gameHighRefresh ? "遊戲 120Hz" : "LTPO 1Hz");
        if (Build.VERSION.SDK_INT >= 29) {
            t.setSubtitle(gameHighRefresh ? "防降幀高刷" : "待機省電");
        }
        t.updateTile();
    }
}
