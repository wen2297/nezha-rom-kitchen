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
 * Wave 2 Quick Settings Tile for Xiaomi 17 Ultra Bypass Charging.
 * Uses SuExecutor off the UI thread, degrades honestly if no writable node exists,
 * and shows live subtitle (開／關／上限／不支援).
 */
public class BypassChargeTileService extends TileService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private volatile BatteryChargeHelper.ChargeNodeKind mLastNode = BatteryChargeHelper.ChargeNodeKind.NONE;

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            final BatteryChargeHelper.ChargeNodeKind node = BatteryChargeHelper.probeChargeNode();
            final boolean bypassOn = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            final int limit = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            mLastNode = node;
            mMain.post(() -> renderTile(node, bypassOn, limit));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            final BatteryChargeHelper.ChargeNodeKind node = BatteryChargeHelper.probeChargeNode();
            mLastNode = node;
            if (node == BatteryChargeHelper.ChargeNodeKind.NONE) {
                mMain.post(() -> {
                    renderTile(node, false, 0);
                    Toast.makeText(getApplicationContext(), "未偵測到支援的硬體旁路節點", Toast.LENGTH_SHORT).show();
                });
                return;
            }
            boolean current = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            boolean next = !current;
            boolean ok = BatteryChargeHelper.setBypassCharging(next);
            BatteryWatchdogService.syncServiceState(getApplicationContext());
            int limit = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            mMain.post(() -> {
                renderTile(node, ok ? next : current, limit);
                String msg = ok
                        ? (next ? "已開啟硬體旁路供電" : "已恢復正常充電")
                        : "切換旁路供電失敗（請確認已授權 Root）";
                if (ok && limit >= 60 && next) {
                    msg += "（目前充電上限 " + limit + "% 已暫時由旁路接管）";
                }
                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void renderTile(BatteryChargeHelper.ChargeNodeKind node, boolean active, int limit) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel("旁路供電");
        if (node == BatteryChargeHelper.ChargeNodeKind.NONE) {
            t.setState(Tile.STATE_UNAVAILABLE);
            if (Build.VERSION.SDK_INT >= 29) t.setSubtitle("不支援");
        } else {
            t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                String sub = active ? "已開啟" : (limit >= 60 ? ("關閉 · 上限 " + limit + "%") : "已關閉");
                t.setSubtitle(sub);
            }
        }
        t.updateTile();
    }
}
