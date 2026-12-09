package com.nezha.control;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile: Toggle Global Lock 120Hz <-> LTPO 1-120Hz Adaptive.
 */
public class TileLock120HzService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile(PrivilegedHelper.getPropBool(NezhaProps.PROP_LOCK_120HZ, false));
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean next = !PrivilegedHelper.getPropBool(NezhaProps.PROP_LOCK_120HZ, false);
        updateTile(next);
        new Thread(() -> {
            if (next) {
                PrivilegedHelper.putSetting(this, "system", "min_refresh_rate", "120.0");
                PrivilegedHelper.putSetting(this, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.putSetting(this, "secure", "user_refresh_rate", "120");
                PrivilegedHelper.putSetting(this, "secure", "miui_refresh_rate", "120");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "1");
            } else {
                PrivilegedHelper.putSetting(this, "system", "min_refresh_rate", "1.0");
                PrivilegedHelper.putSetting(this, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.deleteSetting("secure", "user_refresh_rate");
                PrivilegedHelper.putSetting(this, "secure", "miui_refresh_rate", "120");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "0");
            }
        }).start();
    }

    private void updateTile(boolean active) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(active ? "鎖定 120Hz" : "LTPO 動態");
        t.updateTile();
    }
}
