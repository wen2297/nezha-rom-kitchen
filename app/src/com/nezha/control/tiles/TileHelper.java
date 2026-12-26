package com.nezha.control.tiles;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * Shared Quick Settings helper for all 10 NezhaControl tiles under {@code com.nezha.control.tiles}.
 * Enforces Android 14+ {@link TileService#startActivityAndCollapse(PendingIntent)} for entry tiles
 * and clean one-tap {@link StatusBarManager#requestAddTileService} pinning.
 */
public final class TileHelper {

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
