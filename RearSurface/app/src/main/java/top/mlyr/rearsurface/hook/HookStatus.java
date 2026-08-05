package top.mlyr.rearsurface.hook;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists per-hook-point install status into Settings.Secure so the app process
 * (which runs its own classloader and can never see the hooks' statics) can render
 * a hook-status card.
 *
 * Storage: one Settings.Secure key per process (system_server vs settings), so two
 * processes never race on the same key. Each report updates the in-process map and
 * schedules a coalesced, retrying persist.
 *
 * Boot note: the system_server reports happen inside handleLoadPackage, when the
 * SettingsProvider binder may not be ready yet — a single-shot write there is
 * silently dropped. Persist therefore retries with backoff, and
 * {@link #flush(String)} provides a guaranteed-late write once the receiver
 * (and thus a ready provider) exists.
 *
 * Value format: {@code tag=state[:reason];tag=state;...}
 *   state ∈ {ok, err, retry, pending}
 */
public final class HookStatus {

    private static final String TAG = "HookStatus";

    public static final String KEY_SYSTEM = "rearsurface_hook_status_system";
    public static final String KEY_SETTINGS = "rearsurface_hook_status_settings";

    public static final String STATE_PENDING = "pending";
    public static final String STATE_OK = "ok";
    public static final String STATE_RETRY = "retry";
    public static final String STATE_ERR = "err";

    /** Coalesce writes: wait this long after the latest report before persisting. */
    private static final long PERSIST_DELAY_MS = 300L;
    /** Retry interval while the provider is not ready yet. */
    private static final long RETRY_DELAY_MS = 2000L;
    /** Retry budget (~90s) to cover the system_server boot window. */
    private static final int MAX_RETRY = 45;

    /** In-process map: tag -> "state[:reason]". Synchronized. */
    private static final LinkedHashMap<String, String> entries = new LinkedHashMap<>();

    private static Handler handler;
    private static Runnable pendingPersist;

    private HookStatus() {}

    /** Record one hook point's status and schedule a persist. Never throws. */
    public static void report(String key, String tag, String state, String reason) {
        synchronized (entries) {
            String value = state + (reason != null && !reason.isEmpty() ? ":" + reason : "");
            entries.put(tag, value);
        }
        schedulePersist(key);
    }

    /** Reset the in-memory map (used before a fresh install pass, if ever needed). */
    public static void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }

    /**
     * Immediate persist of the full accumulated map. Call at a point where the
     * SettingsProvider is guaranteed ready (e.g. after the command receiver
     * registers), so boot-time reports are never lost.
     */
    public static void flush(String key) {
        synchronized (entries) {
            if (pendingPersist != null) {
                try {
                    if (handler != null) {
                        handler.removeCallbacks(pendingPersist);
                    }
                } catch (Throwable ignored) {}
                pendingPersist = null;
            }
        }
        tryPersist(key, 0);
    }

    /** Coalesce: cancel the previous pending write and schedule a fresh one. */
    private static void schedulePersist(String key) {
        synchronized (entries) {
            if (pendingPersist != null && handler != null) {
                try {
                    handler.removeCallbacks(pendingPersist);
                } catch (Throwable ignored) {}
            }
            pendingPersist = () -> tryPersist(key, 0);
            try {
                if (handler == null) {
                    handler = new Handler(Looper.getMainLooper());
                }
                handler.postDelayed(pendingPersist, PERSIST_DELAY_MS);
            } catch (Throwable t) {
                // No main looper yet (extremely early): fall back to a synchronous write.
                Log.w(TAG, "schedulePersist fallback to sync: " + t.getMessage());
                tryPersist(key, 0);
            }
        }
    }

    private static void tryPersist(String key, int attempt) {
        if (!persist(key)) {
            if (attempt < MAX_RETRY) {
                final int next = attempt + 1;
                try {
                    handler.postDelayed(() -> tryPersist(key, next), RETRY_DELAY_MS);
                } catch (Throwable ignored) {}
            } else {
                Log.w(TAG, "persist gave up after " + MAX_RETRY + " retries: " + key);
            }
        }
    }

    /** @return true when the Settings.Secure write succeeded. */
    private static boolean persist(String key) {
        try {
            Context sc = HookUtil.getSystemContext();
            if (sc == null) {
                Log.w(TAG, "persist skipped: no system context");
                return false;
            }
            ContentResolver cr = sc.getContentResolver();
            StringBuilder sb = new StringBuilder();
            synchronized (entries) {
                for (Map.Entry<String, String> e : entries.entrySet()) {
                    if (sb.length() > 0) {
                        sb.append(';');
                    }
                    sb.append(e.getKey()).append('=').append(e.getValue());
                }
            }
            if (sb.length() == 0) {
                return true;   // nothing to write yet
            }
            Settings.Secure.putString(cr, key, sb.toString());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "persist failed: " + t.getMessage());
            return false;
        }
    }

    /**
     * Parse a stored value back into entries.
     *
     * @return list of [tag, state, reason]; empty on null/empty/any parse failure.
     */
    public static List<String[]> parse(String value) {
        List<String[]> out = new ArrayList<>();
        if (value == null || value.isEmpty()) {
            return out;
        }
        for (String part : value.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String tag = part.substring(0, eq);
            String rest = part.substring(eq + 1);
            String state = rest;
            String reason = "";
            int colon = rest.indexOf(':');
            if (colon > 0) {
                state = rest.substring(0, colon);
                reason = rest.substring(colon + 1);
            }
            out.add(new String[]{tag, state, reason});
        }
        return out;
    }
}
