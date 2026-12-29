package com.nezha.control.scene;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.view.accessibility.AccessibilityEvent;

import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;
import com.nezha.control.SuExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-polling, purely event-driven Smart Scene engine with 3D battery-safe
 * adaptive scheduling (scene x battery temperature x battery level).
 *
 * - Listens strictly to TYPE_WINDOW_STATE_CHANGED (no timers, no loops).
 * - Dynamically registers ACTION_BATTERY_CHANGED ONLY while in a game scene;
 *   immediately unregisters when leaving game or onDestroy() so standby overhead is 0%.
 * - NEVER touches any Xiaomi MCA charging hardware nodes.
 */
public class NezhaSceneService extends AccessibilityService {

    private static final String CAMERA_PKG = "com.android.camera";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private volatile String mLastPkg = "";
    private volatile boolean mInGameScene = false;
    private volatile boolean mInCameraScene = false;
    private volatile boolean mGameBypassApplied = false;
    private volatile String mSavedCamUclamp = "";
    private volatile String mSavedCamRelaxKill = "1";
    private volatile String mSavedCamPrevScene = SmartSceneConfig.SCENE_NORMAL;
    private volatile int mThermalTier = SmartSceneConfig.THERMAL_TIER_FULL;
    private boolean mBatteryReceiverRegistered = false;

    private final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            handleBatteryIntent(intent);
        }
    };

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence cs = event.getPackageName();
        if (cs == null) {
            return;
        }
        final String pkg = cs.toString();
        if (pkg.isEmpty() || pkg.equals(mLastPkg)) {
            return;
        }
        if (PrivilegedHelper.getPropBool(NezhaProps.PROP_SAFE_MODE, false)) {
            exitGameBatteryListener();
            return;
        }
        if (!SmartSceneConfig.isEngineEnabled()) {
            exitGameBatteryListener();
            return;
        }
        if (SmartSceneConfig.shouldIgnorePackage(this, pkg)) {
            return;
        }
        mLastPkg = pkg;
        mExecutor.execute(() -> {
            if (CAMERA_PKG.equals(pkg)) {
                exitGameBatteryListener();
                releaseGameBypassIfNeeded();
                enterCameraScene();
                return;
            }
            String scene = SmartSceneConfig.classifyPackage(getApplicationContext(), pkg);
            if (mInCameraScene) {
                exitCameraScene();
            }
            if (SmartSceneConfig.SCENE_GAME.equals(scene)) {
                mInGameScene = true;
                Intent sticky = registerBatteryReceiver();
                int targetTier = evaluateTierFromIntent(sticky, mThermalTier);
                mThermalTier = targetTier;
                SmartSceneConfig.applySceneTransition(
                        getApplicationContext(),
                        SmartSceneConfig.sceneForGameTier(targetTier)
                );
                maybeEngageGameBypass(sticky);
            } else {
                exitGameBatteryListener();
                releaseGameBypassIfNeeded();
                SmartSceneConfig.applySceneTransition(getApplicationContext(), scene);
            }
        });
    }

    private void enterCameraScene() {
        if (mInCameraScene) {
            return;
        }
        mInCameraScene = true;
        int batteryPct = readBatteryPct();
        mSavedCamRelaxKill = PrivilegedHelper.getProp(NezhaProps.PROP_RELAX_BG_KILL, "1");
        mSavedCamPrevScene = SmartSceneConfig.getActiveScene();

        StringBuilder cmd = new StringBuilder();
        cmd.append("echo \"PREV_UCLAMP=$(cat ").append(com.nezha.control.KernelTuningHelper.UCLAMP_TOP_MIN)
                .append(" 2>/dev/null || echo 0)\"\n");
        if (batteryPct < 0 || batteryPct > 20) {
            cmd.append(com.nezha.control.KernelTuningHelper.writeUclampSnippet(
                    com.nezha.control.KernelTuningHelper.UCLAMP_TOP_MIN, "18"));
        }
        cmd.append("setprop ").append(NezhaProps.PROP_RELAX_BG_KILL).append(" 1\n");
        cmd.append("setprop ").append(SmartSceneConfig.PROP_RUNTIME_SCENE).append(" ").append(SmartSceneConfig.SCENE_CAMERA);
        SuExecutor.Result r = SuExecutor.execRoot(cmd.toString());
        String saved = "0";
        if (r.ok && r.stdout != null) {
            for (String ln : r.stdout.split("\\r?\\n")) {
                if (ln.startsWith("PREV_UCLAMP=")) {
                    String v = ln.substring(12).trim();
                    if (v.matches("[0-9]{1,3}")) {
                        saved = v;
                    }
                    break;
                }
            }
        }
        mSavedCamUclamp = saved;
        SmartSceneConfig.markActiveScene(getApplicationContext(), SmartSceneConfig.SCENE_CAMERA);
    }

    private void exitCameraScene() {
        if (!mInCameraScene) {
            return;
        }
        mInCameraScene = false;
        String uclamp = (mSavedCamUclamp != null && mSavedCamUclamp.matches("[0-9]{1,3}")) ? mSavedCamUclamp : "0";
        String relax = "1".equals(mSavedCamRelaxKill) ? "1" : "0";
        String prevScene = (mSavedCamPrevScene != null && mSavedCamPrevScene.matches("[a-z_]{1,20}"))
                ? mSavedCamPrevScene : SmartSceneConfig.SCENE_NORMAL;
        String cmd = com.nezha.control.KernelTuningHelper.writeUclampSnippet(
                com.nezha.control.KernelTuningHelper.UCLAMP_TOP_MIN, uclamp)
                + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " " + relax + "\n"
                + "setprop " + SmartSceneConfig.PROP_RUNTIME_SCENE + " " + prevScene;
        SuExecutor.execRoot(cmd);
        SmartSceneConfig.markActiveScene(getApplicationContext(), prevScene);
    }

    private void maybeEngageGameBypass(Intent sticky) {
        if (!SmartSceneConfig.isGameBypassLinkEnabled(getApplicationContext())) {
            return;
        }
        Intent bat = (sticky != null)
                ? sticky
                : registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat == null || bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) {
            return;
        }
        if (mGameBypassApplied) {
            return;
        }
        if (com.nezha.control.BatteryChargeHelper.probeChargeNode()
                != com.nezha.control.BatteryChargeHelper.ChargeNodeKind.NONE) {
            com.nezha.control.BatteryChargeHelper.setBypassCharging(true);
            com.nezha.control.BatteryWatchdogService.syncServiceState(getApplicationContext());
            mGameBypassApplied = true;
        }
    }

    private void releaseGameBypassIfNeeded() {
        if (!mGameBypassApplied) {
            return;
        }
        mGameBypassApplied = false;
        com.nezha.control.BatteryChargeHelper.setBypassCharging(false);
        com.nezha.control.BatteryWatchdogService.syncServiceState(getApplicationContext());
    }

    private int readBatteryPct() {
        try {
            Intent sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    return Math.round((level * 100.0f) / scale);
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private void handleBatteryIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
            return;
        }
        if (!mInGameScene
                || PrivilegedHelper.getPropBool(NezhaProps.PROP_SAFE_MODE, false)
                || !SmartSceneConfig.isEngineEnabled()) {
            exitGameBatteryListener();
            return;
        }
        final int nextTier = evaluateTierFromIntent(intent, mThermalTier);
        if (nextTier == mThermalTier) {
            return;
        }
        mThermalTier = nextTier;
        final String targetScene = SmartSceneConfig.sceneForGameTier(nextTier);
        mExecutor.execute(() ->
                SmartSceneConfig.applySceneTransition(getApplicationContext(), targetScene)
        );
    }

    private int evaluateTierFromIntent(Intent intent, int currentTier) {
        if (intent == null || !SmartSceneConfig.isThermalGuardEnabled()) {
            return SmartSceneConfig.THERMAL_TIER_FULL;
        }
        int rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        if (rawTemp <= 0) {
            return currentTier;
        }
        float tempC = rawTemp / 10.0f;
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int batteryPct = (level >= 0 && scale > 0) ? Math.round((level * 100.0f) / scale) : -1;
        return SmartSceneConfig.computeThermalTier(currentTier, tempC, batteryPct);
    }

    private synchronized Intent registerBatteryReceiver() {
        if (mBatteryReceiverRegistered) {
            return null;
        }
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent sticky = registerReceiver(mBatteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            mBatteryReceiverRegistered = true;
            return sticky;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private synchronized void unregisterBatteryReceiver() {
        if (!mBatteryReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(mBatteryReceiver);
        } catch (Throwable ignored) {
        }
        mBatteryReceiverRegistered = false;
    }

    private void exitGameBatteryListener() {
        mInGameScene = false;
        mThermalTier = SmartSceneConfig.THERMAL_TIER_FULL;
        unregisterBatteryReceiver();
    }

    @Override
    public void onInterrupt() {
        // Event-driven only; nothing to interrupt.
    }

    @Override
    public void onDestroy() {
        exitGameBatteryListener();
        releaseGameBypassIfNeeded();
        if (mInCameraScene) {
            exitCameraScene();
        }
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
