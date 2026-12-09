package com.nezha.control;

import android.content.Intent;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile: Toggle Floating Performance Monitor Overlay (Hz/FPS/Temp/W).
 */
public class TilePerfOverlayService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile(RefreshRateOverlayService.isRunning());
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean next = !RefreshRateOverlayService.isRunning();
        if (!next) {
            stopService(new Intent(this, RefreshRateOverlayService.class));
            updateTile(false);
            return;
        }
        if (Settings.canDrawOverlays(this)) {
            startForegroundService(new Intent(this, RefreshRateOverlayService.class));
            updateTile(true);
        } else {
            new Thread(() -> {
                PrivilegedHelper.execRoot("appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
                boolean granted = Settings.canDrawOverlays(this);
                if (granted) {
                    startForegroundService(new Intent(this, RefreshRateOverlayService.class));
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> updateTile(granted));
            }).start();
        }
    }

    private void updateTile(boolean active) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(active ? "效能疊層開" : "效能疊層");
        t.updateTile();
    }
}
