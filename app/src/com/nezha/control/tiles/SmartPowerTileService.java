package com.nezha.control.tiles;

import android.service.quicksettings.TileService;

import com.nezha.control.NezhaProps;

/**
 * Quick Settings Tile: SmartPower Relax Background Kill (Rule #17: persist.sys.nezha.relax_bg_kill).
 */
public class SmartPowerTileService extends TileService {

    private static final String LABEL = "後台溫和保活";

    @Override
    public void onStartListening() {
        super.onStartListening();
        TileHelper.syncPropTile(this, NezhaProps.PROP_RELAX_BG_KILL, true, LABEL, "保活", "原廠");
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.togglePropTile(
                this,
                NezhaProps.PROP_RELAX_BG_KILL,
                true,
                LABEL,
                "保活",
                "原廠",
                "已開啟後台溫和保活（重開機生效）",
                "已恢復原廠殺後台策略（重開機生效）",
                null
        );
    }
}
