package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.scene.SmartSceneConfig;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Smart Scene Engine (game / video / normal auto-tuning).
 * Safely appends/removes NezhaSceneService in enabled_accessibility_services without
 * overwriting any other accessibility service.
 */
public class SmartSceneTileService extends TileService {

    private static final String LABEL = "智慧場景";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = SmartSceneConfig.isEngineEnabled();
            String scene = SmartSceneConfig.getActiveScene();
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    SmartSceneConfig.describeScene(enabled, scene)
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = SmartSceneConfig.isEngineEnabled();
            boolean next = !cur;
            boolean ok = SmartSceneConfig.setEngineEnabled(getApplicationContext(), next);
            boolean actual = ok ? next : cur;
            String scene = SmartSceneConfig.getActiveScene();
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        SmartSceneConfig.describeScene(actual, scene)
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
