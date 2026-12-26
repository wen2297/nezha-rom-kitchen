package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nezha.control.IntegrityHelper;
import com.nezha.control.IntegrityManagerActivity;
import com.nezha.control.PrivilegedHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Entry Quick Settings Tile: Keybox / Play Integrity manager.
 * Uses Android 14+ startActivityAndCollapse(PendingIntent) to avoid Android 17 crashes.
 */
public class IntegrityTileService extends TileService {

    private static final String LABEL = "Keybox 三綠";
    private static final int REQ_CODE = 1091;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(IntegrityHelper.PROP_KEYBOX_ENABLE, false);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "Keybox 運作中" : "未啟用"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        TileHelper.launchActivityFromTile(this, IntegrityManagerActivity.class, REQ_CODE);
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
