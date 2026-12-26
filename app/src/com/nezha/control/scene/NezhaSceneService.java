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

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private volatile String mLastPkg = "";
    private volatile boolean mInGameScene = false;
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
            String scene = SmartSceneConfig.classifyPackage(getApplicationContext(), pkg);
            if (SmartSceneConfig.SCENE_GAME.equals(scene)) {
                mInGameScene = true;
                Intent sticky = registerBatteryReceiver();
                int targetTier = evaluateTierFromIntent(sticky, mThermalTier);
                mThermalTier = targetTier;
                SmartSceneConfig.applySceneTransition(
                        getApplicationContext(),
                        SmartSceneConfig.sceneForGameTier(targetTier)
                );
            } else {
                exitGameBatteryListener();
                SmartSceneConfig.applySceneTransition(getApplicationContext(), scene);
            }
        });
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
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
