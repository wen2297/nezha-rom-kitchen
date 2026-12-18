package com.nezha.control;

import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Event-driven Quick Settings Tile for switching between
 * LTPO 1Hz Standby Power-Saving Mode and Game 120Hz Mode.
 * Zero background polling or resident services.
 */
public class RefreshModeTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile(DisplayRefreshHelper.isGameHighRefreshEnabled());
    }

    @Override
    public void onClick() {
        super.onClick();
        final boolean next = !DisplayRefreshHelper.isGameHighRefreshEnabled();
        updateTile(next);
        new Thread(() -> DisplayRefreshHelper.setRefreshMode(this, next), "nezha-qs-refresh").start();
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
