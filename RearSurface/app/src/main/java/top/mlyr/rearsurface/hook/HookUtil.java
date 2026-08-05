package top.mlyr.rearsurface.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import de.robv.android.xposed.XposedBridge;

/**
 * Shared helpers for all LSPosed entry classes.
 * The core primitive is {@link #retry(String, String, ClassLoader, Runnable)}:
 * installs a hook unit with bounded, asynchronous retries. It never blocks the
 * caller (first attempt runs inline, subsequent attempts are posted to the main
 * looper) and never throws — a failed unit only degrades itself.
 * Contract: one retry unit == exactly one {@code findAndHookMethod}. This keeps
 * retries idempotent: a unit that throws did not install anything, so re-running
 * it can never double-hook.
 */
public final class HookUtil {

    private static final String TAG = "HookUtil";

    private HookUtil() {}

    /**
     * Throw (from inside an installer) when a hook target is not available yet
     * but may become available later (e.g. a lazily-registered MiuiStub impl).
     * Treated as retryable, never as a hard failure.
     */
    public static final class NotReadyException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public NotReadyException(String message) {
            super(message);
        }
    }

    /** Default attempt bound (matches the historical retryHook budget). */
    private static final int DEFAULT_MAX_ATTEMPTS = 8;

    /**
     * Install a hook unit with {@link #DEFAULT_MAX_ATTEMPTS} attempts.
     *
     * @param key       Settings.Secure key under which this unit's status is stored
     * @param tag       unique unit tag (also used for status + logs)
     * @param cl        classloader to resolve hook targets against
     * @param installer the unit body (one findAndHookMethod)
     */
    public static void retry(String key, String tag, ClassLoader cl, Runnable installer) {
        retry(key, tag, cl, installer, DEFAULT_MAX_ATTEMPTS);
    }

    /**
     * Install a hook unit with a custom attempt bound (always >= 2, so every hook
     * gets at least one retry).
     */
    public static void retry(String key, String tag, ClassLoader cl, Runnable installer,
                             int maxAttempts) {
        installWithRetry(key, tag, cl, installer, 0, Math.max(2, maxAttempts));
    }

    private static void installWithRetry(String key, String tag, ClassLoader cl,
                                         Runnable installer, int attempt, int maxAttempts) {
        try {
            installer.run();
            HookStatus.report(key, tag, HookStatus.STATE_OK, null);
            Log.i(TAG, tag + " installed");
            XposedBridge.log(tag + " installed");
        } catch (Throwable t) {
            // NotReadyException and any other throwable are both retryable until
            // the attempt budget is exhausted; a unit never propagates.
            String reason = brief(t);
            int next = attempt + 1;
            if (next > maxAttempts) {
                HookStatus.report(key, tag, HookStatus.STATE_ERR, reason);
                Log.e(TAG, tag + " FAILED after retries: " + reason);
                XposedBridge.log(tag + " FAILED after retries: " + reason);
                return;
            }
            HookStatus.report(key, tag, HookStatus.STATE_RETRY, reason);
            Log.w(TAG, tag + " retry #" + next + ": " + reason);
            XposedBridge.log(tag + " retry #" + next + ": " + reason);
            final int attemptFinal = next;
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> installWithRetry(key, tag, cl, installer, attemptFinal, maxAttempts),
                    1000L * next);
        }
    }

    /** Short, sanitized one-line description of a throwable for status storage. */
    public static String brief(Throwable t) {
        String msg = t.getMessage();
        String s = t.getClass().getSimpleName() + (msg != null ? ": " + msg : "");
        if (s.length() > 80) {
            s = s.substring(0, 80);
        }
        return s.replace(';', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** Resolve a field by walking up the superclass chain. */
    public static java.lang.reflect.Field findFieldRecursive(Class<?> clazz, String name)
            throws NoSuchFieldException {
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " not found in " + clazz.getName());
    }

    /** Best-effort instance field write. */
    public static void setInstanceField(Object obj, String name, Object value) {
        try {
            findFieldRecursive(obj.getClass(), name).set(obj, value);
        } catch (Throwable t) {
            Log.w(TAG, "setInstanceField(" + name + ") failed: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** Framework system context (works in any injected process; may return null). */
    public static Context getSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            return (Context) at.getMethod("getSystemContext").invoke(atObj);
        } catch (Throwable t) {
            return null;
        }
    }
}
