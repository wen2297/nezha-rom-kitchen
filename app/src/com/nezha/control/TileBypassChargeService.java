package com.nezha.control;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Toggle SM8850 Surge MCA Hardware Bypass Charging.
 * Async execution with honest read-back (never fake-toggles when Root is ungranted).
 */
public class TileBypassChargeService extends TileService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean active = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            mMain.post(() -> updateTile(active));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            boolean next = !cur;
            boolean ok = BatteryChargeHelper.setBypassCharging(next);
            if (ok) {
                BatteryWatchdogService.syncServiceState(getApplicationContext());
            }
            boolean actual = ok ? next : PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, cur);
            mMain.post(() -> {
                updateTile(actual);
                if (!ok) {
                    Toast.makeText(getApplicationContext(), "旁路供電切換失敗（請確認已授權 Root 或插電狀態）", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void updateTile(boolean active) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(active ? "旁路供電中" : "旁路供電");
        if (Build.VERSION.SDK_INT >= 29) {
            t.setSubtitle(active ? "Surge MCA 直供" : "正常快充");
        }
        t.updateTile();
    }
}
