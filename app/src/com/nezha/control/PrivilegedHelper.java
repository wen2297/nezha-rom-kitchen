package com.nezha.control;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Unified privileged execution helper for NezhaControl.
 * Uses direct Android framework APIs whenever granted (priv-app permissions),
 * with transparent KernelSU root (`su -c`) fallback for persist.sys.* properties,
 * device_config, pm disable/enable, ksud queries, and power commands.
 */
public final class PrivilegedHelper {

    public static final class ExecResult {
        public final boolean ok;
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public ExecResult(boolean ok, int exitCode, String stdout, String stderr) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    private PrivilegedHelper() {
    }

    public static String shellQuote(String value) {
        if (value == null) return "''";
        return "'" + value.replace("'", "'\\''") + "'";
    }

    public static String getProp(String key, String defVal) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, defVal);
            return val != null ? val.toString() : defVal;
        } catch (Throwable ignored) {
            ExecResult res = execShell("getprop " + shellQuote(key));
            if (res.ok && !res.stdout.trim().isEmpty()) {
                return res.stdout.trim();
            }
            return defVal;
        }
    }

    public static boolean getPropBool(String key, boolean defVal) {
        String val = getProp(key, defVal ? "1" : "0");
        return "1".equals(val) || "true".equalsIgnoreCase(val);
    }

    public static int getPropInt(String key, int defVal) {
        try {
            return Integer.parseInt(getProp(key, String.valueOf(defVal)).trim());
        } catch (NumberFormatException ignored) {
            return defVal;
        }
    }

    public static boolean setProp(String key, String value) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method set = sp.getMethod("set", String.class, String.class);
            set.invoke(null, key, value);
            if (value.equals(getProp(key, ""))) {
                return true;
            }
        } catch (Throwable ignored) {
            // Fall through to su setprop
        }
        return execRoot("setprop " + shellQuote(key) + " " + shellQuote(value)).ok;
    }

    public static String getSetting(Context ctx, String namespace, String key, String defVal) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String v = null;
            if ("system".equals(namespace)) {
                v = Settings.System.getString(cr, key);
            } else if ("secure".equals(namespace)) {
                v = Settings.Secure.getString(cr, key);
            } else if ("global".equals(namespace)) {
                v = Settings.Global.getString(cr, key);
            }
            if (v != null) return v;
        } catch (Throwable ignored) {
        }
        ExecResult res = execRoot("settings get " + namespace + " " + shellQuote(key));
        if (res.ok) {
            String out = res.stdout.trim();
            if (!out.isEmpty() && !"null".equals(out)) {
                return out;
            }
        }
        return defVal;
    }

    public static boolean putSetting(Context ctx, String namespace, String key, String value) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            boolean ok = false;
            if ("system".equals(namespace)) {
                ok = Settings.System.putString(cr, key, value);
            } else if ("secure".equals(namespace)) {
                ok = Settings.Secure.putString(cr, key, value);
            } else if ("global".equals(namespace)) {
                ok = Settings.Global.putString(cr, key, value);
            }
            if (ok) return true;
        } catch (Throwable ignored) {
        }
        return execRoot("settings put " + namespace + " " + shellQuote(key) + " " + shellQuote(value)).ok;
    }

    public static boolean deleteSetting(String namespace, String key) {
        return execRoot("settings delete " + namespace + " " + shellQuote(key)).ok;
    }

    public static boolean isRootAvailable() {
        ExecResult res = execRoot("id -u");
        return res.ok && "0".equals(res.stdout.trim());
    }

    public static ExecResult execRoot(String command) {
        return runProcess(new String[]{"su", "-c", command});
    }

    public static ExecResult execShell(String command) {
        return runProcess(new String[]{"sh", "-c", command});
    }

    private static ExecResult runProcess(String[] argv) {
        Process proc = null;
        try {
            proc = new ProcessBuilder(argv).start();
            StringBuilder out = new StringBuilder();
            StringBuilder err = new StringBuilder();

            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (out.length() > 0) out.append('\n');
                    out.append(line);
                }
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (err.length() > 0) err.append('\n');
                    err.append(line);
                }
            }
            int code = proc.waitFor();
            return new ExecResult(code == 0, code, out.toString(), err.toString());
        } catch (Throwable t) {
            return new ExecResult(false, -1, "", t.getMessage() != null ? t.getMessage() : "exec error");
        } finally {
            if (proc != null) {
                proc.destroy();
            }
        }
    }
}
