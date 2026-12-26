package com.nezha.control;

import android.app.Activity;
import android.content.Intent;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.Equalizer;
import android.provider.Settings;

/**
 * Safe ROM-side speaker & Dolby/MiSound helper.
 *
 * Persists {@code persist.sys.nezha.speaker_profile} ({@code stock} / {@code vocal} /
 * {@code gaming} / {@code cinema}) and optionally applies lightweight standard Android
 * AudioEffect EQ curves on best effort. NEVER touches {@code /vendor/etc/mixer_paths*}
 * or ACDB calibration files so hardware amplifier protection remains 100% intact.
 */
public final class SpeakerAudioHelper {

    public static final String PROP_SPEAKER_PROFILE = NezhaProps.PROP_SPEAKER_PROFILE;

    public static final String PROFILE_STOCK = "stock";
    public static final String PROFILE_VOCAL = "vocal";
    public static final String PROFILE_GAMING = "gaming";
    public static final String PROFILE_CINEMA = "cinema";

    public static final String[] PROFILES = {
            PROFILE_STOCK, PROFILE_VOCAL, PROFILE_GAMING, PROFILE_CINEMA
    };
    public static final String[] PROFILE_LABELS = {
            "原廠平衡", "人聲清晰", "遊戲定位", "劇院低音"
    };

    private static Equalizer sActiveEq = null;

    private SpeakerAudioHelper() {
    }

    public static boolean isValidProfile(String profile) {
        for (String p : PROFILES) {
            if (p.equals(profile)) return true;
        }
        return false;
    }

    public static String getSavedProfile() {
        String raw = PrivilegedHelper.getProp(PROP_SPEAKER_PROFILE, PROFILE_STOCK);
        return isValidProfile(raw) ? raw : PROFILE_STOCK;
    }

    public static IntegrityHelper.OpResult applyProfile(String profile) {
        String target = isValidProfile(profile) ? profile : PROFILE_STOCK;
        boolean ok = PrivilegedHelper.setProp(PROP_SPEAKER_PROFILE, target);
        if (!ok) {
            return new IntegrityHelper.OpResult(false, "寫入音效模式失敗（請確認 Root 授權）");
        }
        String effectNote = applyBestEffortEqualizer(target);
        int idx = 0;
        for (int i = 0; i < PROFILES.length; i++) {
            if (PROFILES[i].equals(target)) {
                idx = i;
                break;
            }
        }
        return new IntegrityHelper.OpResult(true, "已切換喇叭模式：" + PROFILE_LABELS[idx] + effectNote);
    }

    /**
     * Best-effort standard Android AudioEffect EQ (session 0).
     * Never fails or crashes if OEM DSP restricts global AudioEffect sessions.
     */
    private static synchronized String applyBestEffortEqualizer(String profile) {
        releaseEqualizerQuietly();
        if (PROFILE_STOCK.equals(profile)) {
            return "（已還原原廠曲線）";
        }
        try {
            Equalizer eq = new Equalizer(0, 0);
            short bands = eq.getNumberOfBands();
            short[] range = eq.getBandLevelRange();
            if (bands <= 0 || range == null || range.length < 2) {
                eq.release();
                return "（已儲存偏好，由系統音效接手）";
            }
            short minLv = range[0];
            short maxLv = range[1];
            for (short b = 0; b < bands; b++) {
                int centerHz = eq.getCenterFreq(b) / 1000;
                int mb = computeGainMillibels(profile, centerHz);
                short clamped = (short) Math.max(minLv, Math.min(maxLv, mb));
                eq.setBandLevel(b, clamped);
            }
            eq.setEnabled(true);
            sActiveEq = eq;
            return "（已套用安全 AudioEffect 曲線）";
        } catch (Throwable ignored) {
            return "（已記錄至系統屬性；建議搭配杜比／小米音效使用）";
        }
    }

    private static int computeGainMillibels(String profile, int centerHz) {
        if (PROFILE_VOCAL.equals(profile)) {
            if (centerHz < 160) return -150;
            if (centerHz >= 500 && centerHz <= 4000) return 300;
            return 50;
        }
        if (PROFILE_GAMING.equals(profile)) {
            if (centerHz < 180) return -250;
            if (centerHz >= 1500 && centerHz <= 6000) return 350;
            return 100;
        }
        if (PROFILE_CINEMA.equals(profile)) {
            if (centerHz < 200) return 300;
            if (centerHz >= 600 && centerHz <= 2000) return 100;
            if (centerHz >= 4000) return 200;
            return 0;
        }
        return 0;
    }

    public static synchronized void releaseEqualizerQuietly() {
        if (sActiveEq != null) {
            try {
                sActiveEq.setEnabled(false);
            } catch (Throwable ignored) {
            }
            try {
                sActiveEq.release();
            } catch (Throwable ignored) {
            }
            sActiveEq = null;
        }
    }

    /**
     * Launch stock Dolby Atmos / Xiaomi Sound settings with clean fallbacks.
     */
    public static boolean openSystemSoundEffects(Activity activity) {
        if (activity == null) return false;
        try {
            Intent mi = activity.getPackageManager().getLaunchIntentForPackage("com.miui.misound");
            if (mi != null) {
                mi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(mi);
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent fx = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
            fx.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, activity.getPackageName());
            fx.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
            activity.startActivity(fx);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
