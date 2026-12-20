package com.nezha.control;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helper managing per-app event-driven Scene Auto-Profile rules stored in
 * `Settings.Secure["nezha_scene_rules"]` (Base64 JSON) and synchronized to
 * `services.jar` (`NezhaSceneHook`) via `persist.sys.nezha.scene_rules_ver`.
 */
public final class SceneRulesHelper {

    public static final String SECURE_KEY_SCENE_RULES = "nezha_scene_rules";
    public static final String ACTION_SCENE_SWITCH = "com.nezha.control.action.SCENE_SWITCH";

    public static final class SceneRule {
        public boolean high120;
        public boolean gamePerf;
        public boolean bypassCharge;
        public boolean creativeMode;

        public SceneRule() {
        }

        public SceneRule(boolean high120, boolean gamePerf, boolean bypassCharge, boolean creativeMode) {
            this.high120 = high120;
            this.gamePerf = gamePerf;
            this.bypassCharge = bypassCharge;
            this.creativeMode = creativeMode;
        }

        public boolean hasAny() {
            return high120 || gamePerf || bypassCharge || creativeMode;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("high120", high120);
                obj.put("gamePerf", gamePerf);
                obj.put("bypassCharge", bypassCharge);
                obj.put("creativeMode", creativeMode);
            } catch (Throwable ignored) {
            }
            return obj;
        }
    }

    private SceneRulesHelper() {
    }

    public static boolean isSceneAutoEnabled() {
        return "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_SCENE_AUTO_ENABLE, "0"));
    }

    public static boolean setSceneAutoEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_SCENE_AUTO_ENABLE, enable ? "1" : "0");
    }

    public static Map<String, SceneRule> readRules(Context ctx) {
        Map<String, SceneRule> map = new LinkedHashMap<>();
        try {
            String raw = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_SCENE_RULES, "");
            if (raw == null || raw.trim().isEmpty()) {
                return map;
            }
            String text = raw.trim();
            if (!text.startsWith("{")) {
                text = new String(Base64.decode(text, Base64.DEFAULT), StandardCharsets.UTF_8).trim();
            }
            if (!text.startsWith("{")) {
                return map;
            }
            JSONObject root = new JSONObject(text);
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String pkg = it.next().trim();
                JSONObject r = root.optJSONObject(pkg);
                if (pkg.isEmpty() || r == null) continue;
                SceneRule sr = new SceneRule(
                        r.optBoolean("high120", false),
                        r.optBoolean("gamePerf", false),
                        r.optBoolean("bypassCharge", false),
                        r.optBoolean("creativeMode", false)
                );
                if (sr.hasAny()) {
                    map.put(pkg, sr);
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    public static SceneRule getRuleForPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return new SceneRule();
        SceneRule sr = readRules(ctx).get(pkg);
        return sr != null ? sr : new SceneRule();
    }

    public static boolean saveRules(Context ctx, Map<String, SceneRule> rules) {
        try {
            JSONObject root = new JSONObject();
            int count = 0;
            if (rules != null) {
                for (Map.Entry<String, SceneRule> e : rules.entrySet()) {
                    String pkg = e.getKey() != null ? e.getKey().trim() : "";
                    SceneRule sr = e.getValue();
                    if (pkg.isEmpty() || sr == null || !sr.hasAny()) continue;
                    root.put(pkg, sr.toJson());
                    count++;
                }
            }
            String json = root.toString();
            String b64 = Base64.encodeToString(json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String ver = count > 0 ? String.valueOf(System.currentTimeMillis()) : "0";
            return SuExecutor.execBatch(java.util.Arrays.asList(
                    "settings put secure " + SECURE_KEY_SCENE_RULES + " " + SuExecutor.shellQuote(b64),
                    "setprop " + NezhaProps.PROP_SCENE_RULES_VER + " " + ver
            ), SuExecutor.DEFAULT_TIMEOUT_MS).ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean setRuleForPackage(Context ctx, String pkg, SceneRule rule) {
        if (pkg == null || pkg.trim().isEmpty()) return false;
        Map<String, SceneRule> all = readRules(ctx);
        if (rule != null && rule.hasAny()) {
            all.put(pkg.trim(), rule);
        } else {
            all.remove(pkg.trim());
        }
        return saveRules(ctx, all);
    }
}
