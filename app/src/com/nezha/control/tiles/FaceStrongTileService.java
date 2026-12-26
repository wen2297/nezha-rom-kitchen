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
 * Quick Settings Tile: Face Unlock Strength toggle (persist.sys.nezha.face_strong).
 * Active (1) = STRONG 15; Inactive (0) = WEAK 255 (keeps face_weak_enable=1 when toggling).
 */
public class FaceStrongTileService extends TileService {

    private static final String LABEL = "人臉強認證";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            boolean strong = PrivilegedHelper.getPropBool(NezhaProps.PROP_FACE_STRONG, false);
            mMain.post(() -> TileHelper.updateTile(
                    this,
                    strong ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    LABEL,
                    strong ? "強認證 15" : "標準 255"
            ));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(NezhaProps.PROP_FACE_STRONG, false);
            boolean next = !cur;
            boolean ok1 = PrivilegedHelper.setProp(NezhaProps.PROP_FACE_WEAK, "1");
            boolean ok2 = PrivilegedHelper.setProp(NezhaProps.PROP_FACE_STRONG, next ? "1" : "0");
            boolean ok = ok1 && ok2;
            boolean actual = ok ? next : cur;
            mMain.post(() -> {
                TileHelper.updateTile(
                        this,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        LABEL,
                        actual ? "強認證 15" : "標準 255"
                );
                Toast.makeText(
                        getApplicationContext(),
                        ok ? (actual ? "已設為人臉強認證 15（重開機生效）" : "已切回人臉標準 255（重開機生效）")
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
