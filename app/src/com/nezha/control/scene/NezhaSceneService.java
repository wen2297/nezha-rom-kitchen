package com.nezha.control.scene;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-polling, purely event-driven Smart Scene engine.
 * Listens strictly to TYPE_WINDOW_STATE_CHANGED (no timers, no loops, zero standby overhead).
 * Classifies foreground apps using Android native categories + custom user allowlists,
 * saving and restoring baseline persist.sys.nezha.* settings across transitions.
 */
public class NezhaSceneService extends AccessibilityService {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private volatile String mLastPkg = "";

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
            return;
        }
        if (!SmartSceneConfig.isEngineEnabled()) {
            return;
        }
        if (SmartSceneConfig.shouldIgnorePackage(this, pkg)) {
            return;
        }
        mLastPkg = pkg;
        mExecutor.execute(() -> {
            String scene = SmartSceneConfig.classifyPackage(getApplicationContext(), pkg);
            SmartSceneConfig.applySceneTransition(getApplicationContext(), scene);
        });
    }

    @Override
    public void onInterrupt() {
        // Event-driven only; nothing to interrupt.
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
