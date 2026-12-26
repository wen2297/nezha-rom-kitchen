package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Fast Auto-Brightness Response (Rule #18).
 */
public class FastAutoBrightnessTileService extends TileService {

    private static final String LABEL = "快速自動亮度";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, false);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "快速響應" : "原廠速率"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, false);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, next ? "1" : "0");
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "快速響應" : "原廠速率"
                );
                if (!ok) {
                    Toast.makeText(getApplicationContext(), "切換失敗（請確認 Root 授權）", Toast.LENGTH_SHORT).show();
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
