package com.nezha.control;

import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Unified Root & Shell Command Executor for NezhaControl v2.4.0.
 *
 * Guarantees:
 *   - Configurable timeout (default 20s) to prevent hung `su` calls.
 *   - Explicit structured Result (ok, exitCode, stdout, stderr, timedOut).
 *   - Separate stdout/stderr drain threads to prevent 64KB pipe deadlocks.
 *   - Refuses `su` execution directly on the UI/Main thread (anti-ANR & anti-avc).
 *   - Safe POSIX single-quote escaping and batch command execution.
 */
public final class SuExecutor {

    private static final String TAG = "NezhaSuExecutor";
    public static final long DEFAULT_TIMEOUT_MS = 20_000L;

    public static final class Result {
        public final boolean ok;
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final boolean timedOut;

        public Result(boolean ok, int exitCode, String stdout, String stderr, boolean timedOut) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
            this.timedOut = timedOut;
        }
    }

    private SuExecutor() {
    }

    public static boolean isMainThread() {
        try {
            Looper main = Looper.getMainLooper();
            return main != null && Looper.myLooper() == main;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String shellQuote(String value) {
        if (value == null) return "''";
        return "'" + value.replace("'", "'\\''") + "'";
    }

    public static Result execRoot(String command) {
        return execRoot(command, DEFAULT_TIMEOUT_MS);
    }

    public static Result execRoot(String command, long timeoutMs) {
        if (command == null || command.trim().isEmpty()) {
            return new Result(false, -1, "", "empty command", false);
        }
        if (isMainThread()) {
            Log.w(TAG, "Refused execRoot() on UI/main thread to prevent ANR/avc");
            return new Result(false, -1, "", "refused on main thread", false);
        }
        return runProcess(new String[]{"su", "-c", command}, timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS);
    }

    public static Result execBatch(List<String> commands, long timeoutMs) {
        if (commands == null || commands.isEmpty()) {
            return new Result(false, -1, "", "empty batch", false);
        }
        StringBuilder sb = new StringBuilder();
        for (String c : commands) {
            if (c != null && !c.trim().isEmpty()) {
                sb.append(c).append('\n');
            }
        }
        return execRoot(sb.toString(), timeoutMs);
    }

    public static Result execShell(String command) {
        return execShell(command, DEFAULT_TIMEOUT_MS);
    }

    public static Result execShell(String command, long timeoutMs) {
        if (command == null || command.trim().isEmpty()) {
            return new Result(false, -1, "", "empty command", false);
        }
        if (isMainThread()) {
            Log.w(TAG, "Refused execShell() on UI/main thread to prevent ANR");
            return new Result(false, -1, "", "refused on main thread", false);
        }
        return runProcess(new String[]{"sh", "-c", command}, timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS);
    }

    private static Result runProcess(String[] argv, long timeoutMs) {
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
            }, "nezha-su-stderr");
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
            }, "nezha-su-stdout");
            outThread.setDaemon(true);
            outThread.start();

            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                outThread.join(500);
                errThread.join(500);
                String timeoutMsg = "command timed out (" + timeoutMs + "ms)";
                String errMsg = err.length() > 0 ? (err.toString() + "\n" + timeoutMsg) : timeoutMsg;
                return new Result(false, -1, out.toString(), errMsg, true);
            }
            outThread.join(2000);
            errThread.join(2000);
            int code = proc.exitValue();
            return new Result(code == 0, code, out.toString(), err.toString(), false);
        } catch (Throwable t) {
            return new Result(false, -1, "", t.getMessage() != null ? t.getMessage() : "exec error", false);
        } finally {
            if (proc != null) {
                proc.destroyForcibly();
            }
        }
    }
}
