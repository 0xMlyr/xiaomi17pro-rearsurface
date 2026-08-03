package top.mlyr.subscreen;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;

import androidx.startup.AppInitializer;
import app.rive.runtime.kotlin.RiveInitializer;
import top.mlyr.subscreen.presentation.HostPresentation;
import top.mlyr.subscreen.presentation.RearDisplayStateMachine;
import top.mlyr.subscreen.service.overlaypage.Charging;

public class SubScreenService extends Service {

    private static final String TAG = "SubScreenService";
    private static final String CHANNEL_ID = "subdashboard";
    private static final int NOTIFY_ID = 1;
    private static final String PREFS_NAME = "subdashboard";
    private static final String KEY_GESTURE_ENABLED = "gesture_enabled";
    private static final String GESTURE_CHANNEL_ID = "subdashboard_gesture";
    private static final int GESTURE_NOTIFY_ID = 2;
    private static final String ACTION_GESTURE_STATE = "top.mlyr.subscreen.GESTURE_STATE_CHANGED";
    private static int gestureNotifySeq = 0;
    private static HostPresentation presentation;
    private static SubScreenService instance;

    private RearDisplayStateMachine stateMachine;
    private KeyguardManager keyguardManager;

    /** Relays UserDoubleClick events intercepted from system_server. */
    private final BroadcastReceiver userDoubleClickReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK".equals(intent.getAction())
                    && stateMachine != null) {
                stateMachine.transition(RearDisplayStateMachine.Event.UserDoubleClick.INSTANCE);
            }
        }
    };

    /** Converts battery state into OverlayRequest events. */
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        private boolean wasCharging;
        private boolean initialized;

        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction()) || presentation == null) return;
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            boolean charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL);

            // First broadcast: only record current state, never fire the animation.
            // The charging overlay should appear only on a live plug-in transition.
            if (!initialized) {
                initialized = true;
                wasCharging = charging;
                return;
            }

            if (charging && !wasCharging && stateMachine != null) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int pct = (level >= 0 && scale > 0) ? (level * 100) / scale : 50;
                stateMachine.transition(new RearDisplayStateMachine.Event.OverlayRequest(
                        new Charging(pct), 4000L));
            }
            wasCharging = charging;
        }
    };

    /** Detects user unlocking the device. */
    private final BroadcastReceiver userPresentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (presentation != null) presentation.setUserPresent(true);
            if (stateMachine != null) {
                stateMachine.transition(RearDisplayStateMachine.Event.UserPresent.INSTANCE);
            }
        }
    };

    /** When screen turns off, check if keyguard locked → UserAway. */
    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (keyguardManager != null && keyguardManager.isKeyguardLocked()
                        && presentation != null && stateMachine != null) {
                    presentation.setUserPresent(false);
                    stateMachine.transition(RearDisplayStateMachine.Event.UserAway.INSTANCE);
                }
            }, 1000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        try {
            AppInitializer.getInstance(this).initializeComponent(RiveInitializer.class);
        } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "SubDashboard",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Rear display dashboard");
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        startForeground(NOTIFY_ID, buildNotification());
        keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        initStateMachine();
        // Restore persisted gesture state (survives process death / keeper pull-up).
        // Silent when off so a plain restart doesn't pop a notification; when on,
        // keep the status notification so the user always knows gesture mode is active.
        restoreGestureState();
        // Startup launch animation (also fires on keeper pull-up).
        // 2s delay: let Rive + Presentation fully initialize to avoid a stuck frame.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (stateMachine != null) {
                stateMachine.transition(new RearDisplayStateMachine.Event.OverlayRequest(
                        new top.mlyr.subscreen.service.overlaypage.Launch(), 3000L));
            }
        }, 2000);
        // Binder keep-alive is always on: the back-screen service must stay resident,
        // so the kernel-level death callback is registered unconditionally.
        sendKeeperBinder();
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_EXPORTED);
        registerReceiver(userDoubleClickReceiver,
                new IntentFilter("top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK"), RECEIVER_EXPORTED);
        registerReceiver(userPresentReceiver,
                new IntentFilter(Intent.ACTION_USER_PRESENT), RECEIVER_EXPORTED);
        registerReceiver(screenOffReceiver,
                new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_EXPORTED);
    }

    private void sendKeeperBinder() {
        Intent i = new Intent("top.mlyr.subscreen.REGISTER_KEEPER");
        i.putExtra("enable", true);
        android.os.Bundle extras = new android.os.Bundle();
        extras.putBinder("binder", new android.os.Binder());
        i.putExtras(extras);
        sendBroadcast(i);
    }

    /** Tells system_server's hook whether to capture rear touch events. */
    private void sendGestureCaptureBroadcast(boolean enable) {
        Intent i = new Intent("top.mlyr.subscreen.GESTURE_CAPTURE");
        i.putExtra("enable", enable);
        sendBroadcast(i);
    }

    /**
     * Single authority for the gesture toggle. Persists the state, applies it
     * to the state machine + hook, updates the status notification, and
     * announces the change so the Compose UI (if open) stays in sync.
     * Called from the UI switch and from the notification quick-toggle.
     */
    private void applyGestureState(boolean on) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putBoolean(KEY_GESTURE_ENABLED, on).apply();
        if (stateMachine != null) stateMachine.setGestureEnabled(on);
        sendGestureCaptureBroadcast(on);
        // The system_server hook receiver registers ~2s after PMS capture;
        // re-send once so an early toggle isn't lost.
        if (on) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> sendGestureCaptureBroadcast(true), 3000);
        }
        showGestureNotification(on);
        sendGestureStateBroadcast(on);
    }

    /** Silent restore at service start; only notifies when gesture is still ON. */
    private void restoreGestureState() {
        boolean on = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(KEY_GESTURE_ENABLED, false);
        if (stateMachine != null) stateMachine.setGestureEnabled(on);
        sendGestureCaptureBroadcast(on);
        if (on) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> sendGestureCaptureBroadcast(true), 3000);
            showGestureNotification(true);
            sendGestureStateBroadcast(true);
        }
    }

    /**
     * Status notification for gesture mode. When entering, pops a heads-up so
     * the user glancing at the main screen notices (even if they double-tapped
     * by accident). When leaving, shows an "开启手势" quick action; the same
     * notification carries a "关闭手势" action while active.
     */
    private void showGestureNotification(boolean on) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(GESTURE_CHANNEL_ID,
                        "背屏手势", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("背屏手势模式状态与快捷开关");
                nm.createNotificationChannel(ch);
            }

            Notification.Builder b = new Notification.Builder(this, GESTURE_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_view)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setDefaults(Notification.DEFAULT_ALL)
                    .setContentTitle(on ? "背屏手势已开启" : "背屏手势已关闭")
                    .setContentText(on
                            ? "双击背屏可退出手势模式"
                            : "双击背屏可再次进入手势模式");

            if (on) {
                b.addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, android.R.drawable.ic_menu_view),
                        "关闭手势", gestureTogglePendingIntent(false)).build());
            } else {
                b.addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                this, android.R.drawable.ic_menu_view),
                        "开启手势", gestureTogglePendingIntent(true)).build());
            }

            // notify() on an already-posted id only updates silently — it never
            // re-alerts as a heads-up. Use a fresh id each state change (and
            // cancel the previous) so every entry/exit pops a floating banner.
            int id = GESTURE_NOTIFY_ID + (++gestureNotifySeq);
            if (gestureNotifySeq > 1) nm.cancel(id - 1);
            nm.notify(id, b.build());
        } catch (Throwable t) {
            Log.w(TAG, "showGestureNotification failed: " + t.getMessage());
        }
    }

    private PendingIntent gestureTogglePendingIntent(boolean on) {
        Intent i = new Intent(this, SubScreenService.class);
        i.putExtra("gesture", on);
        return PendingIntent.getService(this, on ? 20 : 21, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Broadcasts the current gesture state so MainActivity can sync its switch. */
    private void sendGestureStateBroadcast(boolean on) {
        try {
            sendBroadcast(new Intent(ACTION_GESTURE_STATE).putExtra("enabled", on));
        } catch (Throwable ignored) {}
    }

    private void initStateMachine() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;
        Display rear = null;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() == 1) { rear = d; break; }
        }
        if (rear == null) return;

        presentation = new HostPresentation(this, rear);
        // Set initial isUserPresent from current keyguard state.
        if (keyguardManager != null) {
            presentation.setUserPresent(!keyguardManager.isKeyguardLocked());
        }
        presentation.setup();
        stateMachine = new RearDisplayStateMachine(this, presentation,
                d -> new top.mlyr.subscreen.service.servicepage.DesktopPage());
        presentation.setOnDisplayOffCallback(stateMachine::handleDisplayOff);
        // If already unlocked at startup, fire UserPresent.
        if (keyguardManager != null && !keyguardManager.isKeyguardLocked()) {
            stateMachine.transition(RearDisplayStateMachine.Event.UserPresent.INSTANCE);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            if (intent.hasExtra("keepAwake")) {
                boolean on = intent.getBooleanExtra("keepAwake", true);
                if (presentation != null) presentation.setKeepAwake(on);
            }
            if (intent.hasExtra("gesture")) {
                applyGestureState(intent.getBooleanExtra("gesture", false));
            }
        }
        // The back-screen service must stay resident; keep-alive is always on.
        // START_STICKY lets the system recreate it after a kill, and the Binder
        // keeper (registered unconditionally in onCreate) covers the rest.
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(batteryReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(userDoubleClickReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(userPresentReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(screenOffReceiver); } catch (Throwable ignored) {}
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
        super.onDestroy();
    }

    private Notification buildNotification() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("SubDashboard")
                .setContentText("Rear display active")
                .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
