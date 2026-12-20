package com.nezha.util;

import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.os.Build;
import android.os.SystemProperties;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 100% ROM-Native Per-App Device Spoofing & Optional GMS-Unstable PIF Utility
 * (zero LSPosed, zero Zygisk, zero background services).
 *
 * Reads Base64-encoded JSON configs from Settings.Secure (SELinux Enforcing safe for
 * all untrusted_app & gmscore_app processes):
 *   - Settings.Secure["nezha_spoof_config"] (general per-app spoofing)
 *   - Settings.Secure["nezha_pif_config"]   (independent optional GMS-unstable PIF)
 *
 * Falls back to /data/system/nezha_spoof.json only if Settings.Secure is empty.
 * Every public method is wrapped in try-catch(Throwable) for zero-crash guarantee.
 */
public final class NezhaPropsUtils {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String SECURE_KEY_SPOOF = "nezha_spoof_config";
    public static final String SECURE_KEY_PIF = "nezha_pif_config";
    public static final String CONFIG_PATH = "/data/system/nezha_spoof.json";
    public static final String PIF_CONFIG_PATH = "/data/system/nezha_pif.json";

    public static final String PHOTOS_PKG = "com.google.android.apps.photos";
    public static final String GMS_PKG = "com.google.android.gms";
    public static final String GMS_UNSTABLE_PROC = "com.google.android.gms.unstable";

    // Hardcoded anti-bootloop & Play Integrity protection blacklist (NEVER spoofed by general per-app config)
    private static final Set<String> PROTECTED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "system_server",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.miui.securitycenter",
                    "com.xiaomi.finddevice",
                    "com.miui.home",
                    "com.google.android.gms",
                    "com.android.vending"
            ))
    );

    // Features blocked when spoofing Google Photos as original Pixel XL (marlin)
    private static final String[] BLOCKED_NEW_PIXEL_FEATURES = {
            "PIXEL_EXPERIENCE",
            "PIXEL_2017_EXPERIENCE",
            "PIXEL_2018_EXPERIENCE",
            "PIXEL_2019_EXPERIENCE",
            "PIXEL_2019_MIDYEAR_EXPERIENCE",
            "PIXEL_2020_EXPERIENCE",
            "PIXEL_2020_MIDYEAR_EXPERIENCE",
            "PIXEL_2021_EXPERIENCE",
            "PIXEL_2021_MIDYEAR_EXPERIENCE",
            "PIXEL_2022_EXPERIENCE",
            "PIXEL_2022_MIDYEAR_EXPERIENCE",
            "PIXEL_2023_EXPERIENCE",
            "PIXEL_2023_MIDYEAR_EXPERIENCE",
            "PIXEL_2024_EXPERIENCE",
            "PIXEL_2024_MIDYEAR_EXPERIENCE",
            "PIXEL_2025_EXPERIENCE",
            "PIXEL_2025_MIDYEAR_EXPERIENCE",
            "PIXEL_2026_EXPERIENCE",
            "PIXEL_2026_MIDYEAR_EXPERIENCE"
    };

    private static volatile boolean sPhotosPixelXlActive = false;
    private static volatile String sCachedSpoofKey = null;
    private static volatile JSONObject sCachedSpoofRoot = null;

    private NezhaPropsUtils() {
    }

    private static boolean isSafeModeEnabled() {
        try {
            return "1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isProtectedPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return true;
        }
        return PROTECTED_PACKAGES.contains(packageName);
    }

    /**
     * Called at the tail of android.app.Instrumentation.newApplication.
     * Applies per-app Build field spoofing from Settings.Secure["nezha_spoof_config"],
     * or independent GMS-only PIF from Settings.Secure["nezha_pif_config"] for gms.unstable.
     */
    public static void setProps(Context context) {
        try {
            if (isSafeModeEnabled()) {
                return;
            }
            if (context == null) {
                return;
            }
            String pkgName = context.getPackageName();
            if (pkgName == null || pkgName.isEmpty()) {
                return;
            }

            ContentResolver cr = null;
            try {
                cr = context.getContentResolver();
            } catch (Throwable ignored) {
            }

            // Independent optional GMS-only PIF channel (strictly com.google.android.gms.unstable, default OFF)
            if (GMS_PKG.equals(pkgName)) {
                String procName = "";
                try {
                    procName = Application.getProcessName();
                } catch (Throwable ignored) {
                }
                if (GMS_UNSTABLE_PROC.equals(procName)) {
                    applyOptionalGmsPif(cr);
                }
                return;
            }

            // General per-app spoofing strictly rejects all blacklisted system/GMS packages
            if (isProtectedPackage(pkgName)) {
                return;
            }

            JSONObject root = loadSpoofConfig(cr);
            if (root == null) {
                return;
            }
            JSONObject apps = root.optJSONObject("apps");
            if (apps == null) {
                return;
            }

            JSONObject entry = apps.optJSONObject(pkgName);
            if (entry == null || !entry.optBoolean("enabled", true)) {
                return;
            }

            applyBuildFields(entry);

            if (PHOTOS_PKG.equals(pkgName)) {
                String preset = entry.optString("preset", "");
                String device = entry.optString("DEVICE", "");
                String model = entry.optString("MODEL", "");
                sPhotosPixelXlActive = "pixel_xl".equalsIgnoreCase(preset)
                        || "marlin".equalsIgnoreCase(device)
                        || "Pixel XL".equalsIgnoreCase(model);
            } else {
                sPhotosPixelXlActive = false;
            }
        } catch (Throwable ignored) {
            // Zero-crash guarantee: silently fall back to stock behavior
        }
    }

    /**
     * Called at the entry of ApplicationPackageManager.hasSystemFeature(String, int).
     *
     * @return  1 to force true (NEXUS_PRELOAD / nexus_preload for Pixel XL Google Photos),
     *          0 to force false (PIXEL_2017..2026_EXPERIENCE & PIXEL_EXPERIENCE),
     *         -1 to fall through to the original PackageManager implementation.
     */
    public static int checkSystemFeatureOverride(String featureName) {
        try {
            if (isSafeModeEnabled()) {
                return -1;
            }
            if (!sPhotosPixelXlActive || featureName == null || featureName.isEmpty()) {
                return -1;
            }
            if (featureName.contains("NEXUS_PRELOAD") || featureName.contains("nexus_preload")) {
                return 1;
            }
            for (String blocked : BLOCKED_NEW_PIXEL_FEATURES) {
                if (featureName.contains(blocked)) {
                    return 0;
                }
            }
            return -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static JSONObject loadSpoofConfig(ContentResolver cr) {
        try {
            String raw = readSecureOrFile(cr, SECURE_KEY_SPOOF, CONFIG_PATH);
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            if (raw.equals(sCachedSpoofKey) && sCachedSpoofRoot != null) {
                return sCachedSpoofRoot;
            }
            String jsonText = decodeMaybeBase64(raw);
            if (jsonText == null || jsonText.isEmpty()) {
                return null;
            }
            JSONObject parsed = new JSONObject(jsonText);
            sCachedSpoofKey = raw;
            sCachedSpoofRoot = parsed;
            return parsed;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyOptionalGmsPif(ContentResolver cr) {
        try {
            String raw = readSecureOrFile(cr, SECURE_KEY_PIF, PIF_CONFIG_PATH);
            if (raw == null || raw.isEmpty()) {
                return;
            }
            String jsonText = decodeMaybeBase64(raw);
            if (jsonText == null || jsonText.isEmpty()) {
                return;
            }
            JSONObject pif = new JSONObject(jsonText);
            if (!pif.optBoolean("enabled", false)) {
                return;
            }
            applyBuildFields(pif);
            applyVersionFieldIfPresent(pif, "SECURITY_PATCH");
            applyVersionIntFieldIfPresent(pif, "DEVICE_INITIAL_SDK_INT");
        } catch (Throwable ignored) {
        }
    }

    private static String readSecureOrFile(ContentResolver cr, String secureKey, String fallbackPath) {
        if (cr != null) {
            try {
                String val = Settings.Secure.getString(cr, secureKey);
                if (val != null && !val.trim().isEmpty()) {
                    return val.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            File f = new File(fallbackPath);
            if (f.isFile() && f.canRead()) {
                return readFileUtf8(f);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String decodeMaybeBase64(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.startsWith("{")) {
            return trimmed;
        }
        try {
            byte[] decoded = Base64.getMimeDecoder().decode(trimmed);
            String s = new String(decoded, StandardCharsets.UTF_8).trim();
            return s.startsWith("{") ? s : trimmed;
        } catch (Throwable ignored) {
            return trimmed;
        }
    }

    private static void applyBuildFields(JSONObject entry) {
        applyBuildFieldIfPresent(entry, "BRAND");
        applyBuildFieldIfPresent(entry, "MANUFACTURER");
        applyBuildFieldIfPresent(entry, "DEVICE");
        applyBuildFieldIfPresent(entry, "PRODUCT");
        applyBuildFieldIfPresent(entry, "MODEL");
        applyBuildFieldIfPresent(entry, "FINGERPRINT");
        applyBuildFieldIfPresent(entry, "ID");
        applyBuildFieldIfPresent(entry, "TAGS");
        applyBuildFieldIfPresent(entry, "TYPE");
        applyVersionFieldIfPresent(entry, "RELEASE");
        applyVersionFieldIfPresent(entry, "INCREMENTAL");
    }

    private static void applyBuildFieldIfPresent(JSONObject entry, String fieldName) {
        try {
            String value = entry.optString(fieldName, "");
            if (value == null || value.isEmpty()) {
                return;
            }
            Field field = Build.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(null, value);
        } catch (Throwable ignored) {
        }
    }

    private static void applyVersionFieldIfPresent(JSONObject entry, String fieldName) {
        try {
            String value = entry.optString(fieldName, "");
            if (value == null || value.isEmpty()) {
                return;
            }
            Field field = Build.VERSION.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(null, value);
        } catch (Throwable ignored) {
        }
    }

    private static void applyVersionIntFieldIfPresent(JSONObject entry, String fieldName) {
        try {
            if (!entry.has(fieldName)) {
                return;
            }
            int val = entry.optInt(fieldName, -1);
            if (val <= 0) {
                return;
            }
            Field field = Build.VERSION.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.setInt(null, val);
        } catch (Throwable ignored) {
        }
    }

    private static String readFileUtf8(File file) {
        try {
            if (file.length() > 512 * 1024) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
