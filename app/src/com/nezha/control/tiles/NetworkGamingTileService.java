package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.BootScriptSyncHelper;
import com.nezha.control.KernelTuningHelper;
import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;
import com.nezha.control.SuExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: 4G Gaming Network (CAKE queue vs stock default via persist.sys.nezha.gaming_net).
 * Strictly applies only on the default-route interface via nezha_hw_boot.sh (never touches IMS rmnet_data*).
 */
public class NetworkGamingTileService extends TileService {

    private static final String LABEL = "4G 遊戲網路";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(NezhaProps.PROP_GAMING_NET, true);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    enabled ? "CAKE 啟用" : "原廠預設"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_GAMING_NET, true);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_GAMING_NET, next ? "1" : "0");
            if (ok) {
                PrivilegedHelper.setProp(NezhaProps.PROP_NET_QDISC, next ? "cake" : "fq");
                String cmd = "if [ ! -f " + KernelTuningHelper.HW_BOOT_SCRIPT + " ]; then\n"
                        + BootScriptSyncHelper.buildSyncShellSnippet(false)
                        + "fi\n"
                        + "if [ -f " + KernelTuningHelper.HW_BOOT_SCRIPT + " ]; then "
                        + "NEZHA_DRY_RUN=1 sh " + KernelTuningHelper.HW_BOOT_SCRIPT + " >/dev/null 2>&1 || true; fi";
                SuExecutor.execRoot(cmd);
            }
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "CAKE 啟用" : "原廠預設"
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
