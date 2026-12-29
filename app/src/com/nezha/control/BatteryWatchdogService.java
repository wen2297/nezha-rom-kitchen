package com.nezha.control;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight Foreground Service (specialUse) for Xiaomi 17 Ultra battery protection.
 *
 * Dynamically registers ACTION_POWER_DISCONNECTED & ACTION_BATTERY_CHANGED because
 * Android 14-17 (targetSdk 35) silently drops static manifest registrations of
 * ACTION_POWER_DISCONNECTED.
 *
 * Lifecycle:
 *   - Started ONLY when Bypass Charging or Charge Limit (80/85/90%) is enabled.
 *   - Immediately releases Surge MCA ("bypass all 1") / smart_night ("0") on USB unplug.
 *   - Enforces 2% hysteresis (stop at limit%, resume at limit-2%) while plugged in.
 *   - Automatically calls stopSelf() when disabled or after unplug release (when no
 *     charge limit is active) so it never stays resident unnecessarily.
 */
public class BatteryWatchdogService extends Service {

    private static final String CHANNEL_ID = "nezha_battery_watchdog";
    private static final int NOTIF_ID = 2017;

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private boolean mReceiverRegistered = false;
    private volatile boolean mHysteresisPaused = false;
    private volatile boolean mWasPlugged = false;

    private static final int TEMP_ALERT_NOTIF_ID = 2018;
    private volatile boolean mTempAlertPosted = false;

    private final BroadcastReceiver mPowerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();

            if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                mExecutor.execute(() -> {
                    BatteryChargeHelper.releaseChargingVoteOnUnplug();
                    mHysteresisPaused = false;
                    mWasPlugged = false;
                    mTempAlertPosted = false;
                    int limit = SmartChargeScheduleHelper.resolveEffectiveChargeLimit(
                            getApplicationContext(),
                            PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0)
                    );
                    boolean alarmOn = SmartChargeScheduleHelper.isAlarmScheduleEnabled(getApplicationContext());
                    if (limit < 60 && !alarmOn) {
                        stopSelf();
                    } else {
                        updateNotification("已拔線釋放充電鎖 · " + (alarmOn ? "鬧鐘護電排程待命" : ("上限 " + limit + "% 待命")));
                    }
                });
            } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                int rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                int pct = (level >= 0 && scale > 0) ? (level * 100 / scale) : level;
                float tempC = rawTemp / 10.0f;

                mExecutor.execute(() -> handleBatteryChanged(pct, plugged != 0, tempC));
            }
        }
    };

    /**
     * Start watchdog service if Bypass Charging, Charge Limit, or Alarm Charge Schedule is enabled; otherwise stop it.
     */
    public static void syncServiceState(Context ctx) {
        if (ctx == null) return;
        boolean bypass = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
        int limit = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
        boolean alarmOn = SmartChargeScheduleHelper.isAlarmScheduleEnabled(ctx);
        Intent svc = new Intent(ctx.getApplicationContext(), BatteryWatchdogService.class);
        if (bypass || limit >= 60 || alarmOn) {
            try {
                ctx.getApplicationContext().startForegroundService(svc);
            } catch (Throwable ignored) {
            }
        } else {
            try {
                ctx.getApplicationContext().stopService(svc);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        Notification notif = buildNotification("監控旁路供電與充電上限（拔線自動釋放）");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        registerReceiver(mPowerReceiver, filter, Context.RECEIVER_EXPORTED);
        mReceiverRegistered = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        mExecutor.execute(() -> {
            boolean bypass = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            int limit = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            boolean alarmOn = SmartChargeScheduleHelper.isAlarmScheduleEnabled(getApplicationContext());
            if (!bypass && limit < 60 && !alarmOn) {
                stopSelf();
                return;
            }
            String msg = bypass
                    ? "純硬體旁路供電中（拔除 USB 自動恢復快充）"
                    : (limit >= 60
                            ? ("充電上限 " + limit + "% 保護中（" + (limit - 2) + "% 復充，拔線自動釋放）")
                            : "鬧鐘前滿電智慧排程待命中（睡前 80%、鬧鐘前補滿）");
            updateNotification(msg);
        });
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (mReceiverRegistered) {
            try {
                unregisterReceiver(mPowerReceiver);
            } catch (Throwable ignored) {
            }
            mReceiverRegistered = false;
        }
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handleBatteryChanged(int pct, boolean plugged, float tempC) {
        boolean bypass = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
        int configuredLimit = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
        boolean alarmOn = SmartChargeScheduleHelper.isAlarmScheduleEnabled(getApplicationContext());
        int limit = SmartChargeScheduleHelper.resolveEffectiveChargeLimit(getApplicationContext(), configuredLimit);

        if (!bypass && configuredLimit < 60 && !alarmOn) {
            stopSelf();
            return;
        }

        if (!plugged) {
            mTempAlertPosted = false;
            if (mWasPlugged || mHysteresisPaused || bypass) {
                BatteryChargeHelper.releaseChargingVoteOnUnplug();
                mHysteresisPaused = false;
                mWasPlugged = false;
                if (configuredLimit < 60 && !alarmOn) {
                    stopSelf();
                }
            }
            return;
        }

        mWasPlugged = true;

        // One-shot charging high-temperature alert (hysteresis 42.0°C -> 39.5°C)
        if (SmartChargeScheduleHelper.isTempAlertEnabled(getApplicationContext())) {
            if (tempC >= SmartChargeScheduleHelper.HIGH_TEMP_ALERT_C && !mTempAlertPosted) {
                mTempAlertPosted = true;
                postTempAlert(tempC);
            } else if (tempC <= SmartChargeScheduleHelper.HIGH_TEMP_RESET_C && mTempAlertPosted) {
                mTempAlertPosted = false;
            }
        }

        if (bypass) {
            if (!mHysteresisPaused) {
                BatteryChargeHelper.applyChargePauseRaw(true);
                mHysteresisPaused = true;
            }
            return;
        }

        // Lift overnight cap automatically when alarm top-up window begins
        if (limit < 60 && mHysteresisPaused && alarmOn) {
            BatteryChargeHelper.applyChargePauseRaw(false);
            mHysteresisPaused = false;
            updateNotification("已進入鬧鐘前補滿時段，恢復充電至 100%");
            return;
        }

        // 2% hysteresis charge limit: stop at >= limit%, resume at <= limit - 2%
        if (limit >= 60 && pct >= 0) {
            if (pct >= limit && !mHysteresisPaused) {
                BatteryChargeHelper.applyChargePauseRaw(true);
                mHysteresisPaused = true;
                updateNotification("已達充電上限 " + limit + "%（目前 " + pct + "%，硬體停充中）");
            } else if (pct <= (limit - 2) && mHysteresisPaused) {
                BatteryChargeHelper.applyChargePauseRaw(false);
                mHysteresisPaused = false;
                updateNotification("電量降至 " + pct + "%，已恢復充電至 " + limit + "%");
            }
        }
    }

    private void postTempAlert(float tempC) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_nezha)
                .setContentTitle("充電高溫提醒：" + String.format(java.util.Locale.US, "%.1f°C", tempC))
                .setContentText("建議開啟旁路供電或暫時減少邊充邊玩以保護電芯。")
                .setAutoCancel(true)
                .build();
        nm.notify(TEMP_ALERT_NOTIF_ID, n);
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "電池旁路與充電上限看門狗",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_nezha)
                .setContentTitle("Nezha 電池保養看門狗")
                .setContentText(text)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }
}
