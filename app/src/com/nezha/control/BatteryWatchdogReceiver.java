package com.nezha.control;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * USB unplug watchdog receiver: when charger is disconnected, immediately release
 * Xiaomi 17 Surge MCA ("bypass all 1") / smart_night ("0") charge-stop votes so
 * the device never gets stuck refusing to charge on the next plug-in.
 */
public class BatteryWatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
            PendingResult pr = goAsync();
            new Thread(() -> {
                try {
                    BatteryChargeHelper.releaseChargingVoteOnUnplug();
                } finally {
                    pr.finish();
                }
            }).start();
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            PendingResult pr = goAsync();
            new Thread(() -> {
                try {
                    int lim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
                    if (lim >= 60) {
                        BatteryChargeHelper.setChargeLimit(lim);
                    }
                } finally {
                    pr.finish();
                }
            }).start();
        }
    }
}
