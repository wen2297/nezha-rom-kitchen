package com.nezha.control.tiles;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nezha.control.ArtOptimizerActivity;

/**
 * Entry Quick Settings Tile: ART Optimization manager.
 * Uses Android 14+ startActivityAndCollapse(PendingIntent) to avoid accidental compile & Android 17 crashes.
 */
public class ArtOptTileService extends TileService {

    private static final String LABEL = "ART 效能整理";
    private static final int REQ_CODE = 1092;

    @Override
    public void onStartListening() {
        super.onStartListening();
        TileHelper.updateTile(this, Tile.STATE_INACTIVE, LABEL, "點擊開啟整理");
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.launchActivityFromTile(this, ArtOptimizerActivity.class, REQ_CODE);
    }
}
