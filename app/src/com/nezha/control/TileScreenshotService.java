package com.nezha.control;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile: Toggle FLAG_SECURE Screenshot Unlock (Global <-> Off).
 */
public class TileScreenshotService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        int mode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
        updateTile(mode);
    }

    @Override
    public void onClick() {
        super.onClick();
        int cur = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
        int next = (cur == NezhaProps.SCREENSHOT_OFF) ? NezhaProps.SCREENSHOT_GLOBAL : NezhaProps.SCREENSHOT_OFF;
        updateTile(next);
        new Thread(() -> PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(next))).start();
    }

    private void updateTile(int mode) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(mode != NezhaProps.SCREENSHOT_OFF ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        String label = "截圖解除";
        if (mode == NezhaProps.SCREENSHOT_GLOBAL) label = "全域截圖";
        else if (mode == NezhaProps.SCREENSHOT_WHITELIST) label = "截圖白名單";
        else if (mode == NezhaProps.SCREENSHOT_BLACKLIST) label = "截圖黑名單";
        t.setLabel(label);
        t.updateTile();
    }
}
