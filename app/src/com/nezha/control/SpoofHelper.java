package com.nezha.control;

import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 100% ROM-Native Per-App Device Spoofing manager (/data/system/nezha_spoof.json, 0644).
 * Zero LSPosed / Zygisk required; read passively by framework.jar's NezhaPropsUtils.
 */
public final class SpoofHelper {

    public static final String CONFIG_PATH = "/data/system/nezha_spoof.json";
    public static final String PHOTOS_PKG = "com.google.android.apps.photos";
    public static final String AICORE_PKG = "com.google.android.aicore";

    // Hardcoded anti-bootloop & Play Integrity blacklist (mirrored in NezhaPropsUtils.java)
    public static final Set<String> PROTECTED_PACKAGES = Collections.unmodifiableSet(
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

    public static final class DeviceProfile {
        public final String presetId;
        public final String label;
        public final String brand;
        public final String manufacturer;
        public final String device;
        public final String product;
        public final String model;
        public final String fingerprint;

        public DeviceProfile(String presetId, String label, String brand, String manufacturer,
                             String device, String product, String model, String fingerprint) {
            this.presetId = presetId;
            this.label = label;
            this.brand = brand;
            this.manufacturer = manufacturer;
            this.device = device;
            this.product = product;
            this.model = model;
            this.fingerprint = fingerprint;
        }

        public JSONObject toJson(boolean enabled) throws Exception {
            JSONObject obj = new JSONObject();
            obj.put("enabled", enabled);
            obj.put("preset", presetId);
            obj.put("BRAND", brand);
            obj.put("MANUFACTURER", manufacturer);
            obj.put("DEVICE", device);
            obj.put("PRODUCT", product);
            obj.put("MODEL", model);
            obj.put("FINGERPRINT", fingerprint);
            return obj;
        }
    }

    public static final DeviceProfile PRESET_PIXEL_XL = new DeviceProfile(
            "pixel_xl",
            "Pixel XL (Google 相簿無限原始畫質)",
            "google",
            "Google",
            "marlin",
            "marlin",
            "Pixel XL",
            "google/marlin/marlin:10/QP1A.191005.007.A3/5972272:user/release-keys"
    );

    public static final DeviceProfile PRESET_PIXEL_9_PRO = new DeviceProfile(
            "pixel_9_pro",
            "Pixel 9 Pro (caiman)",
            "google",
            "Google",
            "caiman",
            "caiman",
            "Pixel 9 Pro",
            "google/caiman/caiman:15/AP3A.241105.008/12485923:user/release-keys"
    );

    public static final DeviceProfile PRESET_S25_ULTRA = new DeviceProfile(
            "s25_ultra",
            "Samsung Galaxy S25 Ultra (SM-S938B)",
            "samsung",
            "samsung",
            "pa3q",
            "pa3qxxx",
            "SM-S938B",
            "samsung/pa3qxxx/pa3q:15/AP3A.240905.015.A2/S938BXXU1AYA1:user/release-keys"
    );

    public static final DeviceProfile PRESET_ROG_9 = new DeviceProfile(
            "rog_9",
            "ASUS ROG Phone 9 (高幀率遊戲模擬)",
            "asus",
            "asus",
            "AI2501",
            "WW_AI2501",
            "ASUS_AI2501",
            "asus/WW_AI2501/AI2501:15/AQ3A.240812.002/35.1810.1810.120:user/release-keys"
    );

    public static final DeviceProfile PRESET_PIXEL_11_PRO_XL = new DeviceProfile(
            "pixel_11_pro_xl",
            "Pixel 11 Pro XL (Android 17 旗艦)",
            "google",
            "Google",
            "kodiak",
            "kodiak",
            "Pixel 11 Pro XL",
            "google/kodiak/kodiak:17/CD1A.260905.001.B1/16238327:user/release-keys"
    );

    public static final DeviceProfile PRESET_IPHONE_17_PRO_MAX = new DeviceProfile(
            "iphone_17_pro_max",
            "iPhone 17 Pro Max (僅字串/社群尾巴)",
            "Apple",
            "Apple",
            "iPhone18,2",
            "iPhone18,2",
            "iPhone 17 Pro Max",
            "Apple/iPhone18,2/iPhone18,2:18/22A3354/22A3354:user/release-keys"
    );

    public static final DeviceProfile PRESET_REDMAGIC_10_PRO = new DeviceProfile(
            "redmagic_10_pro",
            "紅魔 10 Pro (手遊 120/144fps)",
            "nubia",
            "nubia",
            "NX789J",
            "NX789J",
            "NX789J",
            "nubia/NX789J/NX789J:15/AQ3A.240812.002/20250115.182000:user/release-keys"
    );

    public static final DeviceProfile PRESET_ONEPLUS_13 = new DeviceProfile(
            "oneplus_13",
            "OnePlus 13 (競技遊戲高幀率)",
            "OnePlus",
            "OnePlus",
            "OP5CF9L1",
            "CPH2653",
            "CPH2653",
            "OnePlus/CPH2653/OP5CF9L1:15/AP3A.240617.008/U.1bc2e1a_1:user/release-keys"
    );

    public static final DeviceProfile[] ALL_PRESETS = {
            PRESET_PIXEL_XL,
            PRESET_PIXEL_9_PRO,
            PRESET_S25_ULTRA,
            PRESET_ROG_9,
            PRESET_PIXEL_11_PRO_XL,
            PRESET_IPHONE_17_PRO_MAX,
            PRESET_REDMAGIC_10_PRO,
            PRESET_ONEPLUS_13
    };

    private SpoofHelper() {
    }

    public static final String SECURE_KEY_SPOOF = "nezha_spoof_config";

    public static boolean isProtected(String pkg) {
        return pkg == null || pkg.trim().isEmpty() || PROTECTED_PACKAGES.contains(pkg.trim());
    }

    public static JSONObject readConfigRoot() {
        try {
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                    "settings get secure " + SECURE_KEY_SPOOF
            );
            String raw = (res.ok && res.stdout != null) ? res.stdout.trim() : "";
            if (!raw.isEmpty() && !"null".equals(raw)) {
                String json = raw.startsWith("{")
                        ? raw
                        : new String(Base64.decode(raw, Base64.DEFAULT), StandardCharsets.UTF_8).trim();
                if (json.startsWith("{")) {
                    JSONObject root = new JSONObject(json);
                    if (!root.has("apps")) root.put("apps", new JSONObject());
                    return root;
                }
            }
            // Legacy fallback read from /data/system/nezha_spoof.json
            PrivilegedHelper.ExecResult fRes = PrivilegedHelper.execRoot(
                    "[ -f " + CONFIG_PATH + " ] && cat " + CONFIG_PATH
            );
            if (fRes.ok && fRes.stdout != null && !fRes.stdout.trim().isEmpty()) {
                JSONObject root = new JSONObject(fRes.stdout.trim());
                if (!root.has("apps")) root.put("apps", new JSONObject());
                return root;
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONObject empty = new JSONObject();
            empty.put("apps", new JSONObject());
            return empty;
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static boolean isGooglePhotosPixelXlEnabled() {
        try {
            JSONObject apps = readConfigRoot().optJSONObject("apps");
            if (apps == null) return false;
            JSONObject entry = apps.optJSONObject(PHOTOS_PKG);
            return entry != null && entry.optBoolean("enabled", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int getActiveSpoofCount() {
        try {
            JSONObject apps = readConfigRoot().optJSONObject("apps");
            if (apps == null) return 0;
            int cnt = 0;
            java.util.Iterator<String> it = apps.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (isProtected(k)) continue;
                JSONObject e = apps.optJSONObject(k);
                if (e != null && e.optBoolean("enabled", false)) cnt++;
            }
            return cnt;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static Map<String, JSONObject> readAllConfiguredApps() {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        try {
            JSONObject apps = readConfigRoot().optJSONObject("apps");
            if (apps == null) return map;
            java.util.Iterator<String> it = apps.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (isProtected(k)) continue;
                JSONObject e = apps.optJSONObject(k);
                if (e != null) map.put(k, e);
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    public static IntegrityHelper.OpResult setAppProfile(String pkg, DeviceProfile profile, boolean enabled) {
        if (isProtected(pkg)) {
            return new IntegrityHelper.OpResult(false, "安全攔截：系統核心套件 " + pkg + " 禁止套用機型模擬！");
        }
        try {
            JSONObject root = readConfigRoot();
            JSONObject apps = root.optJSONObject("apps");
            if (apps == null) {
                apps = new JSONObject();
                root.put("apps", apps);
            }
            if (!enabled) {
                apps.remove(pkg);
            } else {
                apps.put(pkg, profile.toJson(true));
            }
            return writeConfigRoot(root);
        } catch (Throwable t) {
            return new IntegrityHelper.OpResult(false, "寫入機型模擬設定失敗：" + t.getMessage());
        }
    }

    public static IntegrityHelper.OpResult writeConfigRoot(JSONObject root) {
        try {
            // Strip any protected packages as a hard safety invariant
            JSONObject apps = root.optJSONObject("apps");
            if (apps != null) {
                for (String blocked : PROTECTED_PACKAGES) {
                    apps.remove(blocked);
                }
            }
            String json = root.toString() + "\n";
            String b64 = Base64.encodeToString(json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String script =
                    "settings put secure " + SECURE_KEY_SPOOF + " " + PrivilegedHelper.shellQuote(b64) + "\n";
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
            if (!res.ok) {
                return new IntegrityHelper.OpResult(false, "寫入 Settings.Secure[" + SECURE_KEY_SPOOF + "] 失敗：" + res.stderr);
            }
            return new IntegrityHelper.OpResult(true, "已儲存機型模擬設定至 Settings.Secure（SELinux Enforcing 原生可讀）");
        } catch (Throwable t) {
            return new IntegrityHelper.OpResult(false, "序列化設定失敗：" + t.getMessage());
        }
    }

    public static boolean forceStopPackage(String pkg) {
        if (isProtected(pkg)) return false;
        return PrivilegedHelper.execRoot("am force-stop " + PrivilegedHelper.shellQuote(pkg)).ok;
    }

    public static boolean isAiCoreOverrideEnabled() {
        try {
            JSONObject apps = readConfigRoot().optJSONObject("apps");
            if (apps != null) {
                JSONObject entry = apps.optJSONObject(AICORE_PKG);
                if (entry != null && entry.optBoolean("enabled", false)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_AICORE_OVERRIDE, false);
    }

    public static IntegrityHelper.OpResult setAiCoreOverrideEnabled(boolean enabled) {
        IntegrityHelper.OpResult r = setAppProfile(AICORE_PKG, PRESET_PIXEL_11_PRO_XL, enabled);
        PrivilegedHelper.setProp(NezhaProps.PROP_AICORE_OVERRIDE, enabled ? "1" : "0");
        if (r.ok) {
            forceStopPackage(AICORE_PKG);
            return new IntegrityHelper.OpResult(
                    true,
                    enabled
                            ? "已啟用 AICore Pixel 11 Pro XL 體驗覆蓋（不觸碰 GMS）"
                            : "已關閉 AICore 覆蓋，恢復原廠行為"
            );
        }
        return r;
    }

    public static boolean hasPixelExperienceSysconfig() {
        SuExecutor.Result r = SuExecutor.execRoot(
                "[ -f /product/etc/sysconfig/nezha_pixel_experience.xml ] "
                        + "|| [ -f /system_ext/etc/sysconfig/nezha_pixel_experience.xml ]"
        );
        return r.ok;
    }

    public static IntegrityHelper.OpResult applyPixelExperienceOneClick() {
        IntegrityHelper.OpResult r1 = setAppProfile(PHOTOS_PKG, PRESET_PIXEL_XL, true);
        if (!r1.ok) return r1;
        IntegrityHelper.OpResult r2 = setAiCoreOverrideEnabled(true);
        forceStopPackage(PHOTOS_PKG);
        if (!r2.ok) {
            return new IntegrityHelper.OpResult(true, "已套用 Google 相簿 Pixel XL 無限備份（AICore 設定略過）");
        }
        return new IntegrityHelper.OpResult(true, "已一鍵套用安全版 Pixel 體驗（Google 相簿 Pixel XL + AICore Pixel 11 Pro XL，零 GMS 衝突）");
    }
}
