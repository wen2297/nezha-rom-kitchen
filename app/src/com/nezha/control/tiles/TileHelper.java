package com.nezha.control.tiles;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.PrivilegedHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared Quick Settings helper for NezhaControl tiles.
 * Reuses a single shared background executor across property tiles, enforces
 * Android 14+ {@link TileService#startActivityAndCollapse(PendingIntent)}, and
 * provides one-tap {@link StatusBarManager#requestAddTileService} pinning.
 */
public final class TileHelper {

    public interface BoolCallback {
        void onDone(boolean enabled);
    }

    private static final ExecutorService SHARED_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private TileHelper() {
    }

    public static void updateTile(TileService svc, int state, String label, String subtitle) {
        Tile t = svc.getQsTile();
        if (t == null) {
            return;
        }
        t.setState(state);
        if (label != null) {
            t.setLabel(label);
        }
        if (Build.VERSION.SDK_INT >= 29 && subtitle != null) {
            t.setSubtitle(subtitle);
        }
        t.updateTile();
    }

    /**
     * Read a boolean system property on the shared executor and refresh the tile state.
     */
    public static void syncPropTile(
            TileService svc,
            String propKey,
            boolean defaultVal,
            String label,
            String subOn,
            String subOff
    ) {
        SHARED_EXECUTOR.execute(() -> {
            boolean enabled = PrivilegedHelper.getPropBool(propKey, defaultVal);
            MAIN_HANDLER.post(() -> updateTile(
                    svc,
                    enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                    label,
                    enabled ? subOn : subOff
            ));
        });
    }

    /**
     * Toggle a boolean system property on the shared executor, run optional live callback,
     * update the tile UI, and show optional Toast feedback.
     */
    public static void togglePropTile(
            TileService svc,
            String propKey,
            boolean defaultVal,
            String label,
            String subOn,
            String subOff,
            String toastOn,
            String toastOff,
            BoolCallback afterSet
    ) {
        SHARED_EXECUTOR.execute(() -> {
            boolean cur = PrivilegedHelper.getPropBool(propKey, defaultVal);
            boolean next = !cur;
            boolean ok = PrivilegedHelper.setProp(propKey, next ? "1" : "0");
            if (ok && afterSet != null) {
                afterSet.onDone(next);
            }
            boolean actual = ok ? next : cur;
            MAIN_HANDLER.post(() -> {
                updateTile(
                        svc,
                        actual ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                        label,
                        actual ? subOn : subOff
                );
                String msg = ok ? (actual ? toastOn : toastOff) : "切換失敗（請確認 Root 授權）";
                if (msg != null && !msg.isEmpty()) {
                    Toast.makeText(svc.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /**
     * Launch an Activity from a Quick Settings entry tile using Android 14+ PendingIntent overload.
     * NEVER calls deprecated startActivityAndCollapse(Intent) to avoid Android 17 crashes.
     */
    public static void launchActivityFromTile(TileService svc, Class<?> targetActivity, int requestCode) {
        Intent intent = new Intent(svc, targetActivity);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                svc,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        svc.startActivityAndCollapse(pi);
    }

    /**
     * Request system Quick Settings panel to pin a tile via StatusBarManager.requestAddTileService().
     */
    public static void requestPinTile(Activity activity, Class<?> tileClass, String label, int iconRes) {
        try {
            StatusBarManager sbm = activity.getSystemService(StatusBarManager.class);
            if (sbm == null) {
                Toast.makeText(activity, "系統未提供 StatusBarManager，請手動下拉編輯控制中心", Toast.LENGTH_SHORT).show();
                return;
            }
            ComponentName cn = new ComponentName(activity, tileClass);
            Icon icon = Icon.createWithResource(activity, iconRes);
            sbm.requestAddTileService(
                    cn,
                    label,
                    icon,
                    activity.getMainExecutor(),
                    resultCode -> {
                        String msg;
                        if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                            msg = "已加入控制中心：" + label;
                        } else if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                            msg = "控制中心已有此磁磚：" + label;
                        } else if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) {
                            msg = "已取消新增：" + label;
                        } else {
                            msg = "無法自動新增，請手動下拉編輯控制中心（代碼 " + resultCode + "）";
                        }
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
                    }
            );
        } catch (Throwable t) {
            Toast.makeText(activity, "系統不支援一鍵釘選，請手動下拉編輯控制中心", Toast.LENGTH_SHORT).show();
        }
    }
}
