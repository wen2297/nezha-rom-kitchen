package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;
import com.nezha.control.SuExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Smooth Gaming Scheduler (uclamp top-app low-latency tuning).
 */
public class SmoothGamingTileService extends TileService {

    private static final String LABEL = "絲滑遊戲調度";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(NezhaProps.PROP_UCLAMP_SMOOTH, true);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "uclamp 啟用" : "原廠排程"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_UCLAMP_SMOOTH, true);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_UCLAMP_SMOOTH, next ? "1" : "0");
            if (ok) {
                if (next) {
                    SuExecutor.execRoot(
                            "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '10\\n' > /dev/cpuctl/top-app/cpu.uclamp.min; "
                                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '1\\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive; "
                                    + "true"
                    );
                } else {
                    SuExecutor.execRoot(
                            "[ -f /data/adb/nezha_hw_backup/uclamp_top_app_min ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && cat /data/adb/nezha_hw_backup/uclamp_top_app_min > /dev/cpuctl/top-app/cpu.uclamp.min; "
                                    + "[ -f /data/adb/nezha_hw_backup/uclamp_top_app_latency ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && cat /data/adb/nezha_hw_backup/uclamp_top_app_latency > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive; "
                                    + "true"
                    );
                }
            }
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "uclamp 啟用" : "原廠排程"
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
