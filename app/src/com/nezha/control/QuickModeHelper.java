package com.nezha.control;

import android.content.Context;

import com.nezha.control.scene.SmartSceneConfig;

/**
 * Samsung Modes & Routines-inspired One-Tap Scenario Presets (zero polling).
 */
public final class QuickModeHelper {

    public static final String MODE_HOME_WIFI = "home_wifi";
    public static final String MODE_MOBILE_4G = "mobile_4g";
    public static final String MODE_GAMING = "gaming";
    public static final String MODE_SLEEP = "sleep";
    public static final String MODE_OVERVIEW_ECO = "overview_eco";
    public static final String MODE_OVERVIEW_SMOOTH = "overview_smooth";
    public static final String MODE_OVERVIEW_GAMING = "overview_gaming";

    private QuickModeHelper() {
    }

    public static OpResult applyMode(Context ctx, String mode) {
        if (MODE_OVERVIEW_ECO.equals(mode)) {
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_SMOOTH_LTPO, "1");
            KernelTuningHelper.setAospSmoothMode(false);
            PrivilegedHelper.setProp(NezhaProps.PROP_UCLAMP_SMOOTH, "0");
            PrivilegedHelper.setProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "0");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_TOUCH_FEEL, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_DIRECT_LAUNCH, "1");
            SpeakerAudioHelper.applyProfile(SpeakerAudioHelper.PROFILE_STOCK);
            return new OpResult(true, "已套用「省電日常」模式");
        }
        if (MODE_OVERVIEW_SMOOTH.equals(mode)) {
            PrivilegedHelper.setProp(NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_RELAX_BG_KILL, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_SMOOTH_LTPO, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_TOUCH_FEEL, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_DIRECT_LAUNCH, "1");
            KernelTuningHelper.setAospMemIoMode(true);
            KernelTuningHelper.setAospSmoothMode(true);
            PrivilegedHelper.setProp(NezhaProps.PROP_GAMING_NET, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_NET_QDISC, "cake");
            SuExecutor.execRoot(SmartSceneConfig.buildQdiscApplySnippet("cake"));
            SpeakerAudioHelper.applyProfile(SpeakerAudioHelper.PROFILE_STOCK);
            return new OpResult(true, "已套用「類原生順滑（推薦）」模式");
        }
        if (MODE_OVERVIEW_GAMING.equals(mode)) {
            PrivilegedHelper.setProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_RELAX_BG_KILL, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_TOUCH_FEEL, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_AOSP_DIRECT_LAUNCH, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_GAMING_NET, "1");
            PrivilegedHelper.setProp(NezhaProps.PROP_NET_QDISC, "cake");
            SuExecutor.execRoot(SmartSceneConfig.buildQdiscApplySnippet("cake"));
            SpeakerAudioHelper.applyProfile(SpeakerAudioHelper.PROFILE_GAMING);
            return new OpResult(true, "已套用「遊戲滿血」模式");
        }
        if (MODE_HOME_WIFI.equals(mode)) {
            String cmd = "setprop " + NezhaProps.PROP_GAMING_NET + " 0\n"
                    + "setprop " + NezhaProps.PROP_NET_QDISC + " fq\n"
                    + "setprop " + NezhaProps.PROP_CHARGE_LIMIT + " 85\n"
                    + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 0\n"
                    + "settings delete system min_refresh_rate >/dev/null 2>&1 || true\n"
                    + SmartSceneConfig.buildQdiscApplySnippet("fq");
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            if (r.ok) {
                BatteryWatchdogService.syncServiceState(ctx);
                return new OpResult(true, "已套用「在家 Wi-Fi」：fq 省電佇列 + LTPO + 85% 護電");
            }
            return new OpResult(false, "套用失敗（請確認 Root 授權）");
        }
        if (MODE_MOBILE_4G.equals(mode)) {
            String cmd = "setprop " + NezhaProps.PROP_GAMING_NET + " 1\n"
                    + "setprop " + NezhaProps.PROP_NET_QDISC + " cake\n"
                    + "setprop " + KernelTuningHelper.PROP_NET_CGNAT_ENABLE + " 1\n"
                    + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 0\n"
                    + "settings delete system min_refresh_rate >/dev/null 2>&1 || true\n"
                    + SmartSceneConfig.buildQdiscApplySnippet("cake");
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            return new OpResult(r.ok, r.ok ? "已套用「外出中華 4G」：CGNAT + CAKE 防爆 Ping + LTPO" : "套用失敗（請確認 Root 授權）");
        }
        if (MODE_GAMING.equals(mode)) {
            String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 1\n"
                    + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " 1\n"
                    + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " 1\n"
                    + "setprop " + NezhaProps.PROP_GAMING_NET + " 1\n"
                    + "setprop " + NezhaProps.PROP_NET_QDISC + " cake\n"
                    + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_GAMING + "\n"
                    + SmartSceneConfig.buildQdiscApplySnippet("cake")
                    + SmartSceneConfig.buildUclampTierSnippet(SmartSceneConfig.THERMAL_TIER_FULL);
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            return new OpResult(r.ok, r.ok ? "已套用「遊戲電競」：uclamp 10 + 解鎖高刷 + CAKE + 電競音效" : "套用失敗（請確認 Root 授權）");
        }
        if (MODE_SLEEP.equals(mode)) {
            String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 0\n"
                    + "setprop " + KernelTuningHelper.PROP_AOSP_SMOOTH + " 0\n"
                    + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " 0\n"
                    + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " 0\n"
                    + "setprop " + NezhaProps.PROP_GAMING_NET + " 0\n"
                    + "setprop " + NezhaProps.PROP_NET_QDISC + " fq\n"
                    + "settings delete system min_refresh_rate >/dev/null 2>&1 || true\n"
                    + SmartSceneConfig.buildQdiscApplySnippet("fq")
                    + SmartSceneConfig.buildUclampTierSnippet(SmartSceneConfig.THERMAL_TIER_PROTECT);
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            if (r.ok) {
                SmartChargeScheduleHelper.setAlarmScheduleEnabled(ctx, true);
                return new OpResult(true, "已套用「睡眠護電」：鬧鐘前滿電 + 原廠低功耗排程");
            }
            return new OpResult(false, "套用失敗（請確認 Root 授權）");
        }
        return new OpResult(false, "未知的情境模式");
    }
}
