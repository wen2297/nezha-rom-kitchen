package com.nezha.hooks;

import android.os.SystemProperties;

/**
 * Face Unlock Class 2 (BIOMETRIC_WEAK) strength promotion hook for services.jar.
 *
 * Strictly zero inner classes, zero lambdas, zero locks, and instant safe_mode fuse.
 * On Xiaomi 17 Ultra (nezha) HyperOS 4:
 *   - Face:        ID(8), modality=8, oemStrength=4095 (Class 1 / BIOMETRIC_CONVENIENCE)
 *   - Fingerprint: ID(5), modality=2, oemStrength=15   (Class 3 / BIOMETRIC_STRONG)
 *
 * When enabled via persist.sys.nezha.face_weak_enable=1 (default 0, reboot required):
 *   - Promotes ONLY modality==8 && strength==4095.
 *   - Default (persist.sys.nezha.face_strong=0): promotes to 255 (BIOMETRIC_WEAK / Class 2).
 *   - When persist.sys.nezha.face_strong=1: promotes to 15 (BIOMETRIC_STRONG / Class 3).
 *   - NEVER alters fingerprint (modality==2).
 */
public final class NezhaBiometricHook {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_FACE_WEAK_ENABLE = "persist.sys.nezha.face_weak_enable";
    public static final String PROP_FACE_STRONG = "persist.sys.nezha.face_strong";

    public static final int MODALITY_FINGERPRINT = 2;
    public static final int MODALITY_FACE = 8;

    public static final int STRENGTH_STRONG = 15;
    public static final int STRENGTH_WEAK = 255;
    public static final int STRENGTH_CONVENIENCE = 4095;

    private NezhaBiometricHook() {
    }

    public static int maybePromoteFaceStrength(int modality, int strength) {
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))) {
                return strength;
            }
            if (!"1".equals(SystemProperties.get(PROP_FACE_WEAK_ENABLE, "0"))) {
                return strength;
            }
            if (modality == MODALITY_FACE && strength == STRENGTH_CONVENIENCE) {
                if ("1".equals(SystemProperties.get(PROP_FACE_STRONG, "0"))) {
                    return STRENGTH_STRONG;
                }
                return STRENGTH_WEAK;
            }
            return strength;
        } catch (Throwable ignored) {
            return strength;
        }
    }
}
