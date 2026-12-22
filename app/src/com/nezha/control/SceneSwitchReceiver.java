package com.nezha.control;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Event-driven Receiver for explicit `com.nezha.control.action.SCENE_SWITCH` broadcasts
 * dispatched asynchronously by `services.jar` (`NezhaSceneHook`).
 *
 * Security: Manifest-protected with `android.permission.WRITE_SECURE_SETTINGS` so only
 * `system_server` (UID 1000) / privileged components can trigger it — regular third-party
 * apps cannot spoof scene switches.
 *
 * Execution: uses goAsync() + a single serialized ExecutorService calling SuExecutor so
 * rapid app switches never interleave out of order. Zero polling or resident wakeups.
 */
public class SceneSwitchReceiver extends BroadcastReceiver {

    private static final ExecutorService sSerialExecutor = Executors.newSingleThreadExecutor();
    private static volatile boolean sAutoBypassApplied = false;
    private static volatile boolean sAutoCreativeApplied = false;
    private static volatile boolean sAutoRefreshApplied = false;
    private static volatile String sLastPerfPkg = "";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !SceneRulesHelper.ACTION_SCENE_SWITCH.equals(intent.getAction())) {
            return;
        }
        final String newPkg = intent.getStringExtra("pkg");
        final String prevPkg = intent.getStringExtra("prev_pkg");
        final Context appCtx = context.getApplicationContext();
        final PendingResult pr = goAsync();

        sSerialExecutor.execute(() -> {
            try {
                handleTransition(appCtx, newPkg, prevPkg);
            } catch (Throwable ignored) {
            } finally {
                pr.finish();
            }
        });
    }

    private static void handleTransition(Context ctx, String newPkg, String prevPkg) {
        if (PrivilegedHelper.getPropBool(NezhaProps.PROP_SAFE_MODE, false)) {
            FocusRingHelper.stopRingd();
            restoreAutoState(ctx, prevPkg);
            return;
        }
        // Zero-logcat focus ring camera yield (runs even when scene_auto_enable != 1)
        boolean enterCam = FocusRingHelper.isCameraPackage(newPkg);
        boolean leaveCam = FocusRingHelper.isCameraPackage(prevPkg);
        if (enterCam != leaveCam) {
            FocusRingHelper.onCameraStateChanged(enterCam);
        }
        if (!SceneRulesHelper.isSceneAutoEnabled()) {
            return;
        }

        Map<String, SceneRulesHelper.SceneRule> rules = SceneRulesHelper.readRules(ctx);
        SceneRulesHelper.SceneRule enterRule = (newPkg != null) ? rules.get(newPkg) : null;

        if (enterRule == null || !enterRule.hasAny()) {
            // Leaving a tracked app back to launcher / normal app -> restore standby state
            restoreAutoState(ctx, prevPkg);
            return;
        }

        // Entering a configured game / camera / creative app
        if (enterRule.high120) {
            DisplayRefreshHelper.setRefreshMode(ctx, true);
            PrivilegedHelper.setProp(NezhaProps.PROP_SCENE_ACTIVE_LOCK, "1");
            sAutoRefreshApplied = true;
        } else if (sAutoRefreshApplied) {
            DisplayRefreshHelper.setRefreshMode(ctx, false);
            PrivilegedHelper.setProp(NezhaProps.PROP_SCENE_ACTIVE_LOCK, "0");
            sAutoRefreshApplied = false;
        }

        if (enterRule.gamePerf && newPkg != null) {
            if (!newPkg.equals(sLastPerfPkg)) {
                if (!sLastPerfPkg.isEmpty()) {
                    SuExecutor.execRoot("cmd game mode standard " + SuExecutor.shellQuote(sLastPerfPkg));
                }
                SuExecutor.execRoot("cmd game mode performance " + SuExecutor.shellQuote(newPkg));
                sLastPerfPkg = newPkg;
            }
        } else if (!sLastPerfPkg.isEmpty()) {
            SuExecutor.execRoot("cmd game mode standard " + SuExecutor.shellQuote(sLastPerfPkg));
            sLastPerfPkg = "";
        }

        if (enterRule.bypassCharge && isDevicePluggedIn(ctx)) {
            if (BatteryChargeHelper.probeChargeNode() != BatteryChargeHelper.ChargeNodeKind.NONE) {
                BatteryChargeHelper.setBypassCharging(true);
                BatteryWatchdogService.syncServiceState(ctx);
                sAutoBypassApplied = true;
            }
        } else if (sAutoBypassApplied) {
            BatteryChargeHelper.setBypassCharging(false);
            BatteryWatchdogService.syncServiceState(ctx);
            sAutoBypassApplied = false;
        }

        if (enterRule.creativeMode) {
            if (!CreativeModeHelper.isActive(ctx)) {
                CreativeModeHelper.Result cr = CreativeModeHelper.setCreativeMode(ctx, true);
                sAutoCreativeApplied = cr.ok;
            }
        } else if (sAutoCreativeApplied) {
            CreativeModeHelper.setCreativeMode(ctx, false);
            sAutoCreativeApplied = false;
        }
    }

    private static void restoreAutoState(Context ctx, String prevPkg) {
        if (sAutoRefreshApplied || PrivilegedHelper.getPropBool(NezhaProps.PROP_SCENE_ACTIVE_LOCK, false)) {
            DisplayRefreshHelper.setRefreshMode(ctx, false);
            PrivilegedHelper.setProp(NezhaProps.PROP_SCENE_ACTIVE_LOCK, "0");
            sAutoRefreshApplied = false;
        }
        String perfToReset = !sLastPerfPkg.isEmpty() ? sLastPerfPkg : prevPkg;
        if (perfToReset != null && !perfToReset.isEmpty() && !sLastPerfPkg.isEmpty()) {
            SuExecutor.execRoot("cmd game mode standard " + SuExecutor.shellQuote(perfToReset));
            sLastPerfPkg = "";
        }
        if (sAutoBypassApplied) {
            BatteryChargeHelper.setBypassCharging(false);
            BatteryWatchdogService.syncServiceState(ctx);
            sAutoBypassApplied = false;
        }
        if (sAutoCreativeApplied) {
            CreativeModeHelper.setCreativeMode(ctx, false);
            sAutoCreativeApplied = false;
        }
    }

    private static boolean isDevicePluggedIn(Context ctx) {
        try {
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                return bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
