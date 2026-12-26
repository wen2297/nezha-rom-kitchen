package com.nezha.control;

/**
 * Reversible runtime controller for Xiaomi Joyose (com.xiaomi.joyose).
 * Keeps Joyose intact in the system partition for HyperOS OTA & GPU compatibility,
 * and toggles it cleanly per user (--user 0) via KernelSU root.
 */
public final class JoyoseHelper {

    public static final String PKG = "com.xiaomi.joyose";

    private JoyoseHelper() {
    }

    /**
     * Returns true if com.xiaomi.joyose is currently enabled for user 0 (stock default).
     */
    public static boolean isEnabled() {
        SuExecutor.Result r = SuExecutor.execRoot(
                "pm list packages -e " + PKG + " 2>/dev/null"
        );
        if (!r.ok || r.stdout == null) {
            return true;
        }
        for (String line : r.stdout.split("\\r?\\n")) {
            if (("package:" + PKG).equals(line.trim())) {
                return true;
            }
        }
        // Confirm package exists in disabled or uninstalled state before reporting false
        SuExecutor.Result all = SuExecutor.execRoot(
                "pm list packages -d " + PKG + " 2>/dev/null; pm list packages -u " + PKG + " 2>/dev/null"
        );
        if (all.ok && all.stdout != null && all.stdout.contains("package:" + PKG)) {
            return false;
        }
        return true;
    }

    /**
     * Reversible toggle for Joyose cloud scheduler:
     *   - enable = false: pm disable-user --user 0 com.xiaomi.joyose
     *                     (fallback: pm uninstall -k --user 0 com.xiaomi.joyose)
     *   - enable = true:  cmd package install-existing com.xiaomi.joyose && pm enable com.xiaomi.joyose
     */
    public static IntegrityHelper.OpResult setEnabled(boolean enable) {
        if (enable) {
            SuExecutor.Result r = SuExecutor.execRoot(
                    "cmd package install-existing " + PKG + " >/dev/null 2>&1 || true; "
                            + "pm enable " + PKG
            );
            return new IntegrityHelper.OpResult(
                    r.ok,
                    r.ok ? "已還原原廠 Joyose 雲控服務（含預設溫控保護）" : ("還原 Joyose 失敗：" + r.stderr)
            );
        } else {
            SuExecutor.Result r = SuExecutor.execRoot(
                    "pm disable-user --user 0 " + PKG
                            + " || pm uninstall -k --user 0 " + PKG
            );
            return new IntegrityHelper.OpResult(
                    r.ok,
                    r.ok ? "已暫時停用 Joyose 雲控（可隨時一鍵還原原廠）" : ("停用 Joyose 失敗：" + r.stderr)
            );
        }
    }
}
