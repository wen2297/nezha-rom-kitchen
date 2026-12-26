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
 * Quick Settings Tile: Smart Scene Engine (game / game_cool / game_protect / video / normal).
 * Subtitles map from persist.sys.nezha.active_scene via {@link SmartSceneConfig#describeScene}:
 *   game -> 遊戲滿血, game_cool -> 溫和降溫, game_protect -> 護電池省溫,
 *   video -> 影音省電, normal -> 日常待命.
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
