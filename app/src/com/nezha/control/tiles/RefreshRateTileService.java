package com.nezha.control.tiles;

import android.service.quicksettings.TileService;

import com.nezha.control.NezhaProps;

/**
 * Quick Settings Tile: Refresh-Rate Unthrottle (Rule #16: persist.sys.nezha.unlock_fps_throttle).
 */
public class RefreshRateTileService extends TileService {

    private static final String LABEL = "高刷新率解鎖";

    @Override
    public void onStartListening() {
        super.onStartListening();
        TileHelper.syncPropTile(this, NezhaProps.PROP_UNLOCK_FPS_THROTTLE, true, LABEL, "已解鎖", "原廠");
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.togglePropTile(
                this,
                NezhaProps.PROP_UNLOCK_FPS_THROTTLE,
                true,
                LABEL,
                "已解鎖",
                "原廠",
                "已解鎖非遊戲 60Hz 壓制（重開機生效）",
                "已切回原廠刷新率策略（重開機生效）",
                null
        );
    }
}
