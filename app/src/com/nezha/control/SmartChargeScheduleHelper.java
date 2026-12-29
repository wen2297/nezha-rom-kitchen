package com.nezha.control;

import android.app.AlarmManager;
import android.content.Context;
import android.content.SharedPreferences;

/**
 * ColorOS/OnePlus-inspired Smart Charging Schedule & High-Temp Guard.
 *
 * Purely event-driven (called inside existing BatteryWatchdogService on
 * ACTION_BATTERY_CHANGED — zero extra service, zero polling timers):
 *   - Overnight Alarm Schedule: caps charging at 80% until 60 minutes before
 *     the next system alarm clock, then lifts limit to 100%.
 *   - High-Temp Alert: flags when charging battery temperature >= 42.0°C
 *     (resets hysteresis once <= 39.5°C).
 */
public final class SmartChargeScheduleHelper {

    private static final String PREFS = "nezha_smart_charge";
    private static final String KEY_ALARM_ENABLE = "alarm_schedule_enable";
    private static final String KEY_TEMP_ALERT_ENABLE = "temp_alert_enable";

    public static final int OVERNIGHT_CAP_PCT = 80;
    public static final long TOP_UP_WINDOW_MS = 60L * 60L * 1000L; // 60 minutes before alarm
    public static final float HIGH_TEMP_ALERT_C = 42.0f;
    public static final float HIGH_TEMP_RESET_C = 39.5f;

    private SmartChargeScheduleHelper() {
    }

    public static boolean isAlarmScheduleEnabled(Context ctx) {
        return ctx != null && ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ALARM_ENABLE, false);
    }

    public static void setAlarmScheduleEnabled(Context ctx, boolean enable) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putBoolean(KEY_ALARM_ENABLE, enable).apply();
        BatteryWatchdogService.syncServiceState(ctx);
    }

    public static boolean isTempAlertEnabled(Context ctx) {
        return ctx == null || ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_TEMP_ALERT_ENABLE, true);
    }

    public static void setTempAlertEnabled(Context ctx, boolean enable) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_TEMP_ALERT_ENABLE, enable).apply();
    }

    /**
     * Pure schedule calculation: returns the effective charge cap percentage
     * (80 while far from alarm, 0 = allow 100% within 60m before alarm or if no alarm).
     */
    public static int computeEffectiveAlarmLimit(boolean scheduleEnabled, long nowMs, long nextAlarmMs) {
        if (!scheduleEnabled || nextAlarmMs <= nowMs) {
            return 0;
        }
        long remainMs = nextAlarmMs - nowMs;
        return (remainMs > TOP_UP_WINDOW_MS) ? OVERNIGHT_CAP_PCT : 0;
    }

    public static long queryNextAlarmTriggerMs(Context ctx) {
        if (ctx == null) return -1L;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return -1L;
            AlarmManager.AlarmClockInfo info = am.getNextAlarmClock();
            return info != null ? info.getTriggerTime() : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    public static int resolveEffectiveChargeLimit(Context ctx, int configuredLimit) {
        if (configuredLimit >= 60) {
            return configuredLimit;
        }
        if (!isAlarmScheduleEnabled(ctx)) {
            return 0;
        }
        long nextAlarm = queryNextAlarmTriggerMs(ctx);
        return computeEffectiveAlarmLimit(true, System.currentTimeMillis(), nextAlarm);
    }
}
