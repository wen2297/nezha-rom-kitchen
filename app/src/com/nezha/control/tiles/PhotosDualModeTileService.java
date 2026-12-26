package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.IntegrityHelper;
import com.nezha.control.SpoofHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Google Photos Dual Mode (Pixel XL unlimited backup <-> stock).
 */
public class PhotosDualModeTileService extends TileService {

    private static final String LABEL = "相簿雙模式";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = SpoofHelper.isGooglePhotosPixelXlEnabled();
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "Pixel XL" : "原廠機型"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = SpoofHelper.isGooglePhotosPixelXlEnabled();
            boolean next = !cur;
            IntegrityHelper.OpResult res = SpoofHelper.setAppProfile(
                    SpoofHelper.PHOTOS_PKG,
                    SpoofHelper.PRESET_PIXEL_XL,
                    next
            );
            if (res.ok) {
                SpoofHelper.forceStopPackage(SpoofHelper.PHOTOS_PKG);
            }
            boolean actual = res.ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "Pixel XL" : "原廠機型"
                );
                if (!res.ok) {
                    Toast.makeText(getApplicationContext(), res.message, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
