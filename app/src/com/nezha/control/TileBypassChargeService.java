package com.nezha.control;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile: Toggle SM8850 Bypass Charging (input_suspend).
 */
public class TileBypassChargeService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile(PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false));
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean next = !PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
        updateTile(next);
        new Thread(() -> {
            BatteryChargeHelper.setBypassCharging(next);
            BatteryWatchdogService.syncServiceState(this);
        }).start();
    }

    private void updateTile(boolean active) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(active ? "旁路供電中" : "旁路供電");
        t.updateTile();
    }
}
