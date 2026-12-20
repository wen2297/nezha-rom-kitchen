package com.nezha.control;

import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-polling Quick Settings Tile for honest DC Dimming / PWM state.
 * Never fakes a toggle when no writable DC setting or user-verified command exists;
 * opens system display settings instead.
 */
public class DcDimmingTileService extends TileService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            final DisplayDimmingHelper.DcStatus st = DisplayDimmingHelper.probeDcStatus(this);
            mMain.post(() -> renderTile(st));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            final DisplayDimmingHelper.ToggleResult res = DisplayDimmingHelper.toggleDcDimming(this);
            final DisplayDimmingHelper.DcStatus after = DisplayDimmingHelper.probeDcStatus(this);
            mMain.post(() -> {
                renderTile(after);
                Toast.makeText(getApplicationContext(), res.message, Toast.LENGTH_SHORT).show();
                if (res.readOnlyFallback) {
                    try {
                        Intent intent = new Intent(Settings.ACTION_DISPLAY_SETTINGS);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivityAndCollapse(intent);
                    } catch (Throwable ignored) {
                    }
                }
            });
        });
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void renderTile(DisplayDimmingHelper.DcStatus st) {
        Tile t = getQsTile();
        if (t == null) return;
        if (st == null) {
            t.setState(Tile.STATE_UNAVAILABLE);
            t.setLabel("DC 調光");
            if (Build.VERSION.SDK_INT >= 29) t.setSubtitle("未偵測");
            t.updateTile();
            return;
        }
        if (st.isToggleSupported()) {
            boolean active = st.isActiveForTile();
            t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        } else {
            t.setState(Tile.STATE_INACTIVE);
        }
        t.setLabel("DC 調光");
        if (Build.VERSION.SDK_INT >= 29) {
            t.setSubtitle(DisplayDimmingHelper.classifyDcTileSubtitle(st));
        }
        t.updateTile();
    }
}
