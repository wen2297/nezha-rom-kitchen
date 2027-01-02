package com.nezha.control;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared property constants synchronized with {@code com.nezha.hooks.NezhaHooks}.
 */
public final class NezhaProps {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_RO_CTRL_VERSION_CODE = "ro.nezha.control.version_code";
    public static final String PROP_RO_CTRL_VERSION_NAME = "ro.nezha.control.version_name";
    public static final String PROP_ALLOW_DOWNGRADE = "persist.sys.nezha.allow_downgrade";
    public static final String PROP_DISABLE_SIG_VERIFY = "persist.sys.nezha.disable_sig_verify";
    public static final String PROP_ALLOW_SIG_MISMATCH = "persist.sys.nezha.allow_sig_mismatch";
    public static final String PROP_SCREENSHOT_MODE = "persist.sys.nezha.screenshot_mode";
    public static final String PROP_TEMP_SCREENSHOT = "sys.nezha.temp_screenshot";
    public static final String PROP_SIG_BYPASS_UNTIL = "sys.nezha.sig_bypass_until";
    public static final String PROP_SS_LIST = "persist.sys.nezha.ss_list";
    public static final String PROP_SS_LIST_CNT = "persist.sys.nezha.ss_list_cnt";
    public static final String PROP_SS_LIST_PREFIX = "persist.sys.nezha.ss_list_";
    public static final String PROP_FREEFORM_UNLIMITED = "persist.sys.nezha.freeform_unlimited";
    public static final String PROP_FORCE_HIGH_BLUR = "persist.sys.nezha.force_high_blur";

    public static final String PROP_LOCK_120HZ = "persist.sys.nezha.lock_120hz";
    public static final String PROP_PHANTOM_UNLOCK = "persist.sys.nezha.phantom_unlock";
    public static final String PROP_BLOCK_ADS = "persist.sys.nezha.block_ads";
    public static final String PROP_BLOCK_OTA = "persist.sys.nezha.block_ota";
    public static final String PROP_GAME_TURBO = "persist.sys.nezha.game_turbo";
    public static final String PROP_OVERLAY_DETAIL = "persist.sys.nezha.overlay_detail";
    public static final String PROP_BYPASS_CHARGE = "persist.sys.nezha.bypass_charge";
    public static final String PROP_CHARGE_LIMIT = "persist.sys.nezha.charge_limit";
    public static final String PROP_ANIM_BOOT_APPLY = "persist.sys.nezha.anim_boot_apply";
    public static final String PROP_HIDE_APPS_ENABLE = "persist.sys.nezha.hide_apps_enable";
    public static final String PROP_HIDE_APPS_VER = "persist.sys.nezha.hide_apps_ver";
    public static final String PROP_HIDE_SPACE_LOCK = "persist.sys.nezha.hide_space_lock";
    public static final String PROP_MAX_CACHED_PROCS = "persist.sys.nezha.max_cached_procs";
    public static final String PROP_UFS_READ_AHEAD = "persist.sys.nezha.ufs_read_ahead";
    public static final String PROP_VFS_CACHE_PRESSURE = "persist.sys.nezha.vfs_cache_pressure";
    public static final String PROP_FAST_BOOT_APPLY = "persist.sys.nezha.fast_boot_apply";
    public static final String PROP_HW_TOUCH_300HZ = "persist.sys.nezha.hw_touch_300hz";
    public static final String PROP_HW_CAMERA_MAP = "persist.sys.nezha.hw_camera_map";
    public static final String PROP_CREATIVE_MODE = "persist.sys.nezha.creative_mode";
    public static final String PROP_SCENE_AUTO_ENABLE = "persist.sys.nezha.scene_auto_enable";
    public static final String PROP_SCENE_RULES_VER = "persist.sys.nezha.scene_rules_ver";
    public static final String PROP_SCENE_ACTIVE_LOCK = "persist.sys.nezha.scene_active_lock";
    public static final String PROP_UCLAMP_SMOOTH = "persist.sys.nezha.uclamp_smooth";
    public static final String PROP_UNLOCK_FPS_THROTTLE = "persist.sys.nezha.unlock_fps_throttle";
    public static final String PROP_RELAX_BG_KILL = "persist.sys.nezha.relax_bg_kill";
    public static final String PROP_NET_QDISC = "persist.sys.nezha.net_qdisc";
    public static final String PROP_FAST_AUTO_BRIGHTNESS = "persist.sys.nezha.fast_auto_brightness";
    public static final String PROP_SPEAKER_PROFILE = "persist.sys.nezha.speaker_profile";
    public static final String PROP_GAMING_NET = "persist.sys.nezha.gaming_net";
    public static final String PROP_SKIP_COUNTDOWN = "persist.sys.nezha.skip_countdown";
    public static final String PROP_SMART_SCENE = "persist.sys.nezha.smart_scene";
    public static final String PROP_ACTIVE_SCENE = "persist.sys.nezha.active_scene";
    public static final String PROP_SMART_SCENE_THERMAL = "persist.sys.nezha.smart_scene_thermal";
    public static final String PROP_AICORE_OVERRIDE = "persist.sys.nezha.aicore_override";
    public static final String PROP_AOSP_SMOOTH_LTPO = "persist.sys.nezha.aosp_smooth_ltpo";
    public static final String PROP_AOSP_TOUCH_FEEL = "persist.sys.nezha.aosp_touch_feel";
    public static final String PROP_AOSP_DIRECT_LAUNCH = "persist.sys.nezha.aosp_direct_launch";
    public static final String PROP_AOSP_MEM_IO = "persist.sys.nezha.aosp_mem_io";
    public static final String PROP_CAMERA_MUTE = "persist.sys.nezha.camera_mute";
    public static final String PROP_EYE_COMFORT_NIGHT = "persist.sys.nezha.eye_comfort_night";

    public static final int SCREENSHOT_OFF = 0;
    public static final int SCREENSHOT_GLOBAL = 1;
    public static final int SCREENSHOT_WHITELIST = 2;
    public static final int SCREENSHOT_BLACKLIST = 3;

    // Android PROP_VALUE_MAX is 92 bytes (91 chars + NUL); keep safe margin at 86 chars.
    public static final int MAX_PROP_CHUNK_LEN = 86;
    public static final int MAX_CHUNKS = 32;

    private NezhaProps() {
    }

    /**
     * Split a set of package names into comma-delimited chunks <= MAX_PROP_CHUNK_LEN.
     */
    public static List<String> encodePackageChunks(Set<String> packages) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String pkg : packages) {
            if (pkg == null) continue;
            String clean = pkg.trim();
            if (clean.isEmpty() || clean.length() > MAX_PROP_CHUNK_LEN - 2) continue;

            if (current.length() == 0) {
                current.append(',').append(clean).append(',');
            } else if (current.length() + clean.length() + 1 <= MAX_PROP_CHUNK_LEN) {
                current.append(clean).append(',');
            } else {
                chunks.add(current.toString());
                if (chunks.size() >= MAX_CHUNKS) {
                    current.setLength(0);
                    break;
                }
                current = new StringBuilder();
                current.append(',').append(clean).append(',');
            }
        }
        if (current.length() > 0 && chunks.size() < MAX_CHUNKS) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    /**
     * Read current screenshot package list from chunked or legacy system properties.
     */
    public static Set<String> readScreenshotPackageList() {
        Set<String> result = new LinkedHashSet<>();
        int count = PrivilegedHelper.getPropInt(PROP_SS_LIST_CNT, 0);
        if (count > 0) {
            int limit = Math.min(count, MAX_CHUNKS);
            for (int i = 0; i < limit; i++) {
                parseTokensInto(PrivilegedHelper.getProp(PROP_SS_LIST_PREFIX + i, ""), result);
            }
        } else {
            parseTokensInto(PrivilegedHelper.getProp(PROP_SS_LIST, ""), result);
        }
        return result;
    }

    /**
     * Persist screenshot package list into lock-free system properties immediately.
     */
    public static boolean writeScreenshotPackageList(Set<String> packages) {
        int prevCount = PrivilegedHelper.getPropInt(PROP_SS_LIST_CNT, 0);
        List<String> chunks = encodePackageChunks(packages);

        StringBuilder script = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            script.append("setprop ").append(PROP_SS_LIST_PREFIX).append(i)
                  .append(' ').append(PrivilegedHelper.shellQuote(chunks.get(i))).append('\n');
        }
        for (int i = chunks.size(); i < Math.min(prevCount, MAX_CHUNKS); i++) {
            script.append("setprop ").append(PROP_SS_LIST_PREFIX).append(i).append(" ''\n");
        }
        script.append("setprop ").append(PROP_SS_LIST_CNT).append(' ').append(chunks.size()).append('\n');
        if (chunks.size() == 1) {
            script.append("setprop ").append(PROP_SS_LIST).append(' ')
                  .append(PrivilegedHelper.shellQuote(chunks.get(0))).append('\n');
        } else {
            script.append("setprop ").append(PROP_SS_LIST).append(" ''\n");
        }
        return PrivilegedHelper.execRoot(script.toString()).ok;
    }

    private static void parseTokensInto(String raw, Set<String> out) {
        if (raw == null || raw.isEmpty()) return;
        for (String token : raw.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
    }
}
