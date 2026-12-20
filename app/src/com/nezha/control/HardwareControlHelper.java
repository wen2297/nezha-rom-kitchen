package com.nezha.control;

import java.util.ArrayList;
import java.util.List;

/**
 * Xiaomi 17 Ultra (nezha) dedicated hardware probe & safe control helper.
 *
 * Covers:
 *   1. 300Hz high-frequency touch sampling nodes (probe-first, never blind-writes).
 *   2. Zoom ring / physical camera shutter key mapping node probe.
 *
 * When the current kernel/vendor exposes no writable node, the UI honestly reports
 * "未偵測到支援節點（保留設定）" without crashing or triggering avc: denied.
 */
public final class HardwareControlHelper {

    public static final class HardwareProbeResult {
        public final boolean touch300Writable;
        public final String touchNodePath;
        public final boolean cameraRingWritable;
        public final String cameraNodePath;
        public final List<String> detectedInputHints;

        public HardwareProbeResult(
                boolean touch300Writable,
                String touchNodePath,
                boolean cameraRingWritable,
                String cameraNodePath,
                List<String> detectedInputHints
        ) {
            this.touch300Writable = touch300Writable;
            this.touchNodePath = touchNodePath;
            this.cameraRingWritable = cameraRingWritable;
            this.cameraNodePath = cameraNodePath;
            this.detectedInputHints = detectedInputHints;
        }
    }

    private HardwareControlHelper() {
    }

    public static HardwareProbeResult probeHardwareNodes() {
        String script =
                "echo '---TOUCH---'\n"
                        + "for f in /sys/class/touch/touch_dev/touch_active_mode "
                        + "/sys/class/touch/touch_dev/bump_sample_rate "
                        + "/sys/devices/platform/goodix_ts*/sample_rate "
                        + "/proc/tp_game_mode; do\n"
                        + "  if [ -e \"$f\" ]; then\n"
                        + "    W=0; [ -w \"$f\" ] && W=1\n"
                        + "    echo \"NODE=$f:$W\"\n"
                        + "  fi\n"
                        + "done\n"
                        + "echo '---CAMERA---'\n"
                        + "for f in /sys/class/xiaomi_camera*/zoom_ring* "
                        + "/sys/class/input/input*/name; do\n"
                        + "  if [ -r \"$f\" ]; then\n"
                        + "    nm=$(cat \"$f\" 2>/dev/null)\n"
                        + "    case \"$nm\" in *camera*|*zoom*|*shutter*|*grip*|*key*) echo \"INPUT=$f:$nm\" ;; esac\n"
                        + "  fi\n"
                        + "done\n";
        SuExecutor.Result res = SuExecutor.execRoot(script, 8_000L);
        return parseProbeOutput(res.ok ? res.stdout : "");
    }

    public static HardwareProbeResult parseProbeOutput(String stdout) {
        boolean touchW = false;
        String touchPath = "";
        boolean camW = false;
        String camPath = "";
        List<String> hints = new ArrayList<>();
        String section = "";

        if (stdout != null) {
            for (String raw : stdout.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("---") && line.endsWith("---")) {
                    section = line;
                    continue;
                }
                if ("---TOUCH---".equals(section) && line.startsWith("NODE=")) {
                    String payload = line.substring(5);
                    int idx = payload.lastIndexOf(':');
                    if (idx > 0) {
                        String p = payload.substring(0, idx);
                        boolean w = "1".equals(payload.substring(idx + 1));
                        if (touchPath.isEmpty() || (w && !touchW)) {
                            touchPath = p;
                            touchW = w;
                        }
                    }
                } else if ("---CAMERA---".equals(section) && line.startsWith("INPUT=")) {
                    hints.add(line.substring(6));
                    if (camPath.isEmpty() && line.contains("zoom_ring")) {
                        camPath = line.substring(6).split(":", 2)[0];
                    }
                }
            }
        }
        return new HardwareProbeResult(touchW, touchPath, camW, camPath, hints);
    }

    public static IntegrityHelper.OpResult setTouch300HzPreference(boolean enable) {
        HardwareProbeResult probe = probeHardwareNodes();
        PrivilegedHelper.setProp(NezhaProps.PROP_HW_TOUCH_300HZ, enable ? "1" : "0");
        if (!probe.touch300Writable || probe.touchNodePath.isEmpty()) {
            return new IntegrityHelper.OpResult(
                    true,
                    "未偵測到可寫 300Hz 觸控節點（已保留偏好設定，未盲寫 /sys/）"
            );
        }
        String val = enable ? "1" : "0";
        SuExecutor.Result res = SuExecutor.execRoot(
                "echo " + val + " > " + SuExecutor.shellQuote(probe.touchNodePath)
        );
        if (res.ok) {
            return new IntegrityHelper.OpResult(
                    true,
                    (enable ? "已開啟" : "已關閉") + " 300Hz 觸控取樣 (" + probe.touchNodePath + ")"
            );
        }
        return new IntegrityHelper.OpResult(false, "寫入觸控節點失敗：" + res.stderr);
    }

    public static boolean setCameraMapPreference(String mode) {
        String safe = (mode == null || mode.trim().isEmpty()) ? "stock" : mode.trim();
        return PrivilegedHelper.setProp(NezhaProps.PROP_HW_CAMERA_MAP, safe);
    }

    public static String getCameraMapPreference() {
        return PrivilegedHelper.getProp(NezhaProps.PROP_HW_CAMERA_MAP, "stock");
    }
}
