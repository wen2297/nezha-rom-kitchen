package com.nezha.control;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boot-completed receiver (exempt system broadcast on Android 14-17, zero background polling):
 *   1. Immediately releases any stale Surge MCA ("bypass all 1") / smart_night ("0")
 *      charge-stop lock left over from an abnormal shutdown or crash.
 *   2. If the user has enabled a persistent charge limit (80/85/90%), re-arms the
 *      daemon and starts BatteryWatchdogService to monitor USB unplug & 2% hysteresis.
 *   3. One-shot applies native APK install scan bypass settings if enabled.
 *   4. One-shot applies saved native-like animation feel if user enabled boot auto-apply.
 *   5. One-shot applies saved game cache / Page Cache / UFS read-ahead (yielding to nezha_tuner).
 */
public class BatteryWatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                // 1. Always restore normal charging on boot to clear any stale bypass lock
                BatteryChargeHelper.releaseChargingVoteOnUnplug();

                // 2. Re-arm charge limit watchdog only if user enabled a charge limit
                int lim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
                if (lim >= 60) {
                    BatteryChargeHelper.setChargeLimit(lim);
                    BatteryWatchdogService.syncServiceState(appCtx);
                }

                // 3. One-shot apply native APK install scan bypass settings (no resident service)
                if (InstallerHelper.isSkipInstallScanEnabled()) {
                    InstallerHelper.applySkipInstallScan(true);
                }

                // 4. One-shot apply saved native-like animation feel if user enabled boot auto-apply
                if (AnimationHelper.isBootApplyEnabled()) {
                    AnimationHelper.applySavedConfigOnBoot(appCtx);
                }

                // 5. One-shot apply game boost cache limit / Page Cache / UFS read-ahead (no resident service)
                GameBoostHelper.applySavedConfigOnBoot(appCtx);
            } finally {
                pr.finish();
            }
        }).start();
    }
}
