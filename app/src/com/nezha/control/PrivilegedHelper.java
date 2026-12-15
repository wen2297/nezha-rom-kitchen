package com.nezha.control;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * Unified root-backed execution helper for NezhaControl (normal system app).
 * All privileged mutations execute through KernelSU Root (`su -c`) so the app
 * requires zero privapp-permissions XML and degrades safely to read-only when
 * Root has not been granted yet.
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
            if (val != null) {
                String s = val.toString();
                if (!s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {
        }
        ExecResult res = execShell("getprop " + shellQuote(key));
        if (res.ok && !res.stdout.trim().isEmpty()) {
            return res.stdout.trim();
        }
        return defVal;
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
            final Process pRef = proc;
            final StringBuilder out = new StringBuilder();
            final StringBuilder err = new StringBuilder();

            Thread errThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(pRef.getErrorStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (err.length() > 0) err.append('\n');
                        err.append(line);
                    }
                } catch (Throwable ignored) {
                }
            }, "nezha-stderr-drain");
            errThread.setDaemon(true);
            errThread.start();

            Thread outThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(pRef.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (out.length() > 0) out.append('\n');
                        out.append(line);
                    }
                } catch (Throwable ignored) {
                }
            }, "nezha-stdout-drain");
            outThread.setDaemon(true);
            outThread.start();

            boolean finished = proc.waitFor(20, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                outThread.join(500);
                errThread.join(500);
                String errMsg = err.length() > 0 ? (err.toString() + "\ncommand timed out (20s)") : "command timed out (20s)";
                return new ExecResult(false, -1, out.toString(), errMsg);
            }
            outThread.join(2000);
            errThread.join(2000);
            int code = proc.exitValue();
            return new ExecResult(code == 0, code, out.toString(), err.toString());
        } catch (Throwable t) {
            return new ExecResult(false, -1, "", t.getMessage() != null ? t.getMessage() : "exec error");
        } finally {
            if (proc != null) {
                proc.destroyForcibly();
            }
        }
    }
}
