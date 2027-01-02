package com.nezha.control.tiles;

import android.service.quicksettings.TileService;

import com.nezha.control.KernelTuningHelper;
import com.nezha.control.NezhaProps;
import com.nezha.control.SuExecutor;

/**
 * Quick Settings Tile: Smooth Gaming Scheduler (uclamp top-app low-latency tuning).
 */
public class SmoothGamingTileService extends TileService {

    private static final String LABEL = "絲滑遊戲調度";

    @Override
    public void onStartListening() {
        super.onStartListening();
        TileHelper.syncPropTile(this, NezhaProps.PROP_UCLAMP_SMOOTH, true, LABEL, "低延遲", "原廠");
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.togglePropTile(
                this,
                NezhaProps.PROP_UCLAMP_SMOOTH,
                true,
                LABEL,
                "低延遲",
                "原廠",
                null,
                null,
                enabled -> {
                    if (enabled) {
                        SuExecutor.execRoot(
                                KernelTuningHelper.writeUclampSnippet(KernelTuningHelper.UCLAMP_TOP_MIN, "10")
                                        + KernelTuningHelper.writeUclampSnippet(KernelTuningHelper.UCLAMP_TOP_LATENCY, "1")
                        );
                    } else {
                        SuExecutor.execRoot(
                                KernelTuningHelper.restoreUclampFromBackupSnippet(
                                        "uclamp_top_app_min", KernelTuningHelper.UCLAMP_TOP_MIN)
                                        + KernelTuningHelper.restoreUclampFromBackupSnippet(
                                                "uclamp_top_app_latency", KernelTuningHelper.UCLAMP_TOP_LATENCY)
                        );
                    }
                }
        );
    }
}
