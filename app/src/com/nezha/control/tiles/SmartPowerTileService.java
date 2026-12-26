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
 * Quick Settings Tile: SmartPower Relax Background Kill (Rule #17: persist.sys.nezha.relax_bg_kill).
 */
public class SmartPowerTileService extends TileService {

    private static final String LABEL = "後台溫和保活";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(NezhaProps.PROP_RELAX_BG_KILL, true);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "防殺開啟" : "原廠控管"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_RELAX_BG_KILL, true);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_RELAX_BG_KILL, next ? "1" : "0");
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "防殺開啟" : "原廠控管"
                );
                Toast.makeText(
                        getApplicationContext(),
                        ok ? (actual ? "已開啟後台溫和保活（重開機生效）" : "已恢復原廠殺後台策略（重開機生效）")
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
