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
 * Quick Settings Tile: Refresh-Rate Unthrottle (Rule #16: persist.sys.nezha.unlock_fps_throttle).
 */
public class RefreshRateTileService extends TileService {

    private static final String LABEL = "高刷新率解鎖";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, true);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "已解鎖" : "原廠策略"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, true);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, next ? "1" : "0");
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "已解鎖" : "原廠策略"
                );
                Toast.makeText(
                        getApplicationContext(),
                        ok ? (actual ? "已解鎖非遊戲 60Hz 壓制（重開機生效）" : "已切回原廠刷新率策略（重開機生效）")
                           : "切換失敗（請確認 Root 授權）",
                        Toast.LENGTH_SHORT
                ).show();
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
