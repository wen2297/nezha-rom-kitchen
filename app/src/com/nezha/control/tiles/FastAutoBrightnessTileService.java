package com.nezha.control.tiles;

import android.service.quicksettings.TileService;

import com.nezha.control.NezhaProps;

/**
 * Quick Settings Tile: Fast Auto-Brightness Response (Rule #18).
 */
public class FastAutoBrightnessTileService extends TileService {

    private static final String LABEL = "快速自動亮度";

    @Override
    public void onStartListening() {
        super.onStartListening();
        TileHelper.syncPropTile(this, NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, false, LABEL, "快速", "標準");
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.togglePropTile(this, NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, false, LABEL, "快速", "標準", null, null, null);
    }
}
