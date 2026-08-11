package top.mlyr.rearsurface;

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
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import androidx.startup.AppInitializer;
import app.rive.runtime.kotlin.RiveInitializer;
import top.mlyr.rearsurface.presentation.HostPresentation;
import top.mlyr.rearsurface.presentation.RearDisplayStateMachine;
import top.mlyr.rearsurface.presentation.ServicePage;
import top.mlyr.rearsurface.service.overlaypage.Charging;
import top.mlyr.rearsurface.service.servicepage.LaunchPage;
import top.mlyr.rearsurface.service.servicepage.QRCodePage;
import top.mlyr.rearsurface.wallpaper.WallpaperRepository;

public class SubScreenService extends Service {

    private static final String TAG = "SubScreenService";
    private static final String CHANNEL_ID = "rearsurface";
    private static final int NOTIFY_ID = 1;
    private static final String CHANNEL_ID_QR = "rearsurface_qr";
    private static final int NOTIFY_ID_QR = 2;
    private static final String PREFS_NAME = "rearsurface";
    private static final String KEY_GESTURE_ENABLED = "gesture_enabled";
    private static final String KEY_KEEP_AWAKE = "keep_awake";
    private static final String ACTION_KEEPER_LINKED = "top.mlyr.rearsurface.KEEPER_LINKED";
    private static final String ACTION_REQUEST_KEEPER = "top.mlyr.rearsurface.REQUEST_KEEPER";
    private static final String ACTION_QR_START = "top.mlyr.rearsurface.QR_START";
    private static final String ACTION_QR_FRAME = "top.mlyr.rearsurface.QR_FRAME";
    private static final String ACTION_QR_STOP = "top.mlyr.rearsurface.QR_STOP";
    private static final String ACTION_QR_SCAN = "top.mlyr.rearsurface.QR_SCAN";
    private static final String KEY_QR_SCAN_ENABLED = "qr_scan_enabled";
    private static HostPresentation presentation;
    private static SubScreenService instance;

    private RearDisplayStateMachine stateMachine;
    private KeyguardManager keyguardManager;

    /** True during the launch/facade phase: business overlays swallowed, gesture deferred. */
    private volatile boolean launching = false;

    /** Auto-brightness toggle captured before the launch page boosted the display. */
    private boolean launchOriginalAutoBrightness = true;
    private boolean launchAutoBrightnessCaptured = false;

    /** Keep-alive binder sent to system_server's hook (kernel-level death callback). */
    private android.os.Binder keeperBinder;
    private boolean keeperLinked;
    private int keeperResendAttempt;

    /** QR mirror (BUSINESS_SERVICE occupy page) + brightness management. */
    private final QRCodePage qrCodePage = new QRCodePage();
    private boolean qrBrightnessPrepped = false;
    private boolean qrOriginalAutoBrightness = true;
    private float qrOriginalBrightness = 0.5f;
    private final Handler qrBrightnessHandler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == 1) {
                float v = msg.getData().getFloat("brightness", 0.5f);
                if (v >= 0f && v <= 1f) qrOriginalBrightness = v;
            }
        }
    };
    private final Messenger qrBrightnessMessenger = new Messenger(qrBrightnessHandler);

    /**
     * Relays UserDoubleClick events intercepted from system_server. Session
     * semantics (QR re-occupy vs. normal toggle) are decided inside the state
     * machine via its registered business-session page — no app-side flag.
     */
    private final BroadcastReceiver userDoubleClickReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("top.mlyr.rearsurface.EVENT_USER_DOUBLE_CLICK".equals(intent.getAction())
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
                // Facade-first: while the LaunchPage is playing, business overlays
                // are silently swallowed (not deferred, not re-fired).
                if (launching) {
                    wasCharging = charging;
                    return;
                }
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
            // Only a trigger: the state machine queries the live keyguard state
            // itself at decision time.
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
                // Conservative trigger for the UserAway transition; the state
                // machine verifies the live keyguard state at decision time.
                if (keyguardManager != null && keyguardManager.isKeyguardLocked()
                        && stateMachine != null) {
                    stateMachine.transition(RearDisplayStateMachine.Event.UserAway.INSTANCE);
                }
            }, 1000);
        }
    };

    /**
     * Stops keeper re-registration once the hook confirms the link, and
     * re-registers when the hook asks for it (its receiver may register long
     * after this service starts — that single-shot handshake used to be lost).
     */
    private final BroadcastReceiver keeperAckReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_KEEPER_LINKED.equals(action)) {
                keeperLinked = true;
            } else if (ACTION_REQUEST_KEEPER.equals(action)) {
                keeperResendAttempt = 0;   // give the reply the same bounded retries
                sendKeeperBinder();
            }
        }
    };

    /**
     * Drives the QR mirror page (BUSINESS_SERVICE occupy) from system_server
     * frames: QR_START enters the occupy modal, QR_FRAME refreshes the image,
     * QR_STOP ends it. Image updates bypass the state machine entirely.
     */
    private final BroadcastReceiver qrReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            byte[] jpeg = intent.getByteArrayExtra("jpeg");
            if (jpeg != null && jpeg.length > 0) {
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                qrCodePage.updateQrImage(bmp, intent.getIntExtra("modules", 0));
            }
            if (ACTION_QR_START.equals(action)) {
                // Gate on the persisted switch: after the user disabled QR Mirror,
                // ignore any in-flight QR_START so a broadcast race can never
                // re-occupy the rear display right after the BusinessEnd teardown.
                if (getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .getBoolean(KEY_QR_SCAN_ENABLED, false)) {
                    // Unlock gate (P1): the scanner runs inside system_server and can
                    // emit one QR_START from a frame captured just before the screen
                    // turned off. "Auxiliary payment" only applies while the device is
                    // UNLOCKED and showing the payment code — a late QR_START after
                    // locking must not re-occupy (and wake) the rear display.
                    if (keyguardManager != null && keyguardManager.isKeyguardLocked()) {
                        return;
                    }
                    // BusinessStart is handled inside the state machine: it occupies
                    // in any state and registers the session for double-click re-entry.
                    if (stateMachine != null) {
                        stateMachine.transition(new RearDisplayStateMachine.Event.BusinessStart(qrCodePage));
                        showQrNotification();
                    }
                }
            } else if (ACTION_QR_STOP.equals(action)) {
                if (stateMachine != null) {
                    stateMachine.transition(RearDisplayStateMachine.Event.BusinessEnd.INSTANCE);
                }
                cancelQrNotification();
            }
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
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "RearSurface",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Rear display dashboard");
            NotificationChannel chQr = new NotificationChannel(CHANNEL_ID_QR, "QR Code",
                    NotificationManager.IMPORTANCE_DEFAULT);
            chQr.setDescription("QR code mirror detection");
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(ch);
            nm.createNotificationChannel(chQr);
        }
        startForeground(NOTIFY_ID, buildNotification());
        keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        WallpaperRepository.INSTANCE.init(this);
        initStateMachine();
        // Facade-first startup: the LaunchPage is the front door and strictly
        // precedes all business content. While launching, business overlays are
        // silently swallowed and gesture activation is deferred to finishLaunch()
        // (called by LaunchPage on completion, with a watchdog fallback).
        launching = true;
        // Restore the user's keep-awake preference onto the new Presentation window
        // (the flag itself lives on the window and is lost on recreation).
        restoreKeepAwake();
        // Sync the persisted QR mirror state to the scanner gate (default off).
        restoreQrScanState();
        // Startup launch animation (also fires on keeper pull-up). Once the
        // Presentation window and render pipeline are attached (~1s), show the
        // full-screen branded LaunchPage — it plays a 5s fade-in / flowing-light
        // / fade-out sequence, then self-transitions to the desktop page.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (stateMachine != null) {
                // Hard pre-playback logic: force the rear display on, disable auto
                // brightness and push brightness to max so the launch page plays
                // at full brightness. The original auto-brightness toggle is
                // captured here and restored in finishLaunch().
                prepareLaunchHardLogic();
                stateMachine.requestServiceOn(new LaunchPage());
            }
        }, 1000);
        // Watchdog: if the LaunchPage is torn down early (user double-tap during
        // the launch, screen-off, ...), onLaunchFinished never fires — guarantee
        // deferred business still activates shortly after the nominal end.
        new Handler(Looper.getMainLooper()).postDelayed(this::finishLaunch, 7000);
        // Binder keep-alive is always on: the back-screen service must stay resident,
        // so the kernel-level death callback is registered unconditionally.
        sendKeeperBinder();
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_EXPORTED);
        registerReceiver(userDoubleClickReceiver,
                new IntentFilter("top.mlyr.rearsurface.EVENT_USER_DOUBLE_CLICK"), RECEIVER_EXPORTED);
        registerReceiver(userPresentReceiver,
                new IntentFilter(Intent.ACTION_USER_PRESENT), RECEIVER_EXPORTED);
        registerReceiver(screenOffReceiver,
                new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_EXPORTED);
        IntentFilter keeperAckFilter = new IntentFilter();
        keeperAckFilter.addAction(ACTION_KEEPER_LINKED);
        keeperAckFilter.addAction(ACTION_REQUEST_KEEPER);
        registerReceiver(keeperAckReceiver, keeperAckFilter, RECEIVER_EXPORTED);
        IntentFilter qrFilter = new IntentFilter();
        qrFilter.addAction(ACTION_QR_START);
        qrFilter.addAction(ACTION_QR_FRAME);
        qrFilter.addAction(ACTION_QR_STOP);
        registerReceiver(qrReceiver, qrFilter, RECEIVER_EXPORTED);
    }

    /**
     * Registers the kernel-level keep-alive binder with system_server's hook.
     *
     * Re-sent on a bounded schedule (1s/3s/8s) until the hook confirms with
     * KEEPER_LINKED, because the hook's receiver only registers after the first
     * back-screen power event — a single-shot send fired before that is silently
     * dropped and the whole death-callback keep-alive is lost. Re-uses one Binder
     * instance so repeated sends re-register the same kernel proxy (idempotent
     * on the hook side: linkKeeper unlinks the previous one first).
     */
    private void sendKeeperBinder() {
        if (keeperBinder == null) keeperBinder = new android.os.Binder();
        Intent i = new Intent("top.mlyr.rearsurface.REGISTER_KEEPER");
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        i.putExtra("enable", true);
        android.os.Bundle extras = new android.os.Bundle();
        extras.putBinder("binder", keeperBinder);
        i.putExtras(extras);
        sendBroadcast(i);
        if (!keeperLinked && keeperResendAttempt < 3) {
            keeperResendAttempt++;
            final long delay = keeperResendAttempt == 1 ? 1000L
                    : keeperResendAttempt == 2 ? 3000L : 8000L;
            new Handler(Looper.getMainLooper()).postDelayed(this::sendKeeperBinder, delay);
        }
    }

    /** Tells system_server's hook whether to capture rear touch events. */
    private void sendGestureCaptureBroadcast(boolean enable) {
        Intent i = new Intent("top.mlyr.rearsurface.GESTURE_CAPTURE");
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        i.putExtra("enable", enable);
        sendBroadcast(i);
    }

    /** Asks system_server's hook to toggle the rear display auto-brightness. */
    private void sendAutoBrightness(boolean enable) {
        Intent i = new Intent("top.mlyr.rearsurface.AUTO_BRIGHTNESS");
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        i.putExtra("enable", enable);
        sendBroadcast(i);
    }

    /** Asks system_server's hook to set the rear display brightness (0.0~1.0). */
    private void sendBrightness(float value) {
        Intent i = new Intent("top.mlyr.rearsurface.BRIGHTNESS");
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        i.putExtra("value", value);
        sendBroadcast(i);
    }

    /** Reads the rear display auto-brightness toggle (readable by normal apps). */
    private boolean readAutoBrightness() {
        try {
            return Settings.Secure.getInt(getContentResolver(),
                    "sub_display_screen_brightness_mode", 1) == 1;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Pre-playback hard logic for the launch page:
     *   1. wake the rear display (explicit; requestServiceOn also wakes it),
     *   2. capture the original auto-brightness toggle,
     *   3. force auto brightness off (otherwise the manual max won't stick),
     *   4. push brightness to maximum.
     * The toggle is restored to its original value in finishLaunch().
     */
    private void prepareLaunchHardLogic() {
        sendBroadcast(new Intent("top.mlyr.rearsurface.WAKE")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
        launchOriginalAutoBrightness = readAutoBrightness();
        launchAutoBrightnessCaptured = true;
        Log.i(TAG, "LAUNCH_HARD: wake + autoBrightness=" + launchOriginalAutoBrightness
                + " -> off, brightness -> 1.0");
        sendAutoBrightness(false);
        sendBrightness(1.0f);
    }

    /**
     * Single authority for the gesture toggle. Persists the state, applies it
     * to the state machine + hook, and announces the change so the Compose UI
     * (if open) stays in sync.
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
    }

    /** Tells system_server's hook whether to run the QR scanner. */
    private void sendQrScanBroadcast(boolean enable) {
        Intent i = new Intent(ACTION_QR_SCAN);
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        i.putExtra("enable", enable);
        sendBroadcast(i);
    }

    /**
     * Single authority for the QR mirror toggle. Persists the state and pushes
     * it to the scanner. Disabling also ends any live QR session locally as a
     * defensive measure (independent of the scanner's own QR_STOP delivery).
     */
    private void applyQrScanState(boolean on) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putBoolean(KEY_QR_SCAN_ENABLED, on).apply();
        if (!on && stateMachine != null) {
            stateMachine.transition(RearDisplayStateMachine.Event.BusinessEnd.INSTANCE);
        }
        sendQrScanBroadcast(on);
        // The system_server hook receiver registers ~2s after PMS capture;
        // re-send once so an early toggle isn't lost.
        if (on) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> sendQrScanBroadcast(true), 3000);
        }
    }

    /** Silent restore of the persisted QR mirror state (scanner gate). */
    private void restoreQrScanState() {
        boolean on = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(KEY_QR_SCAN_ENABLED, false);
        sendQrScanBroadcast(on);
        if (on) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> sendQrScanBroadcast(true), 3000);
        }
    }

    /** Called by LaunchPage when its sequence completes: business activation begins. */
    public static void onLaunchFinished() {
        SubScreenService s = instance;
        if (s == null) return;
        s.finishLaunch();
    }

    /**
     * Ends the launch/facade phase and activates the business that was deferred
     * while the LaunchPage was playing (currently: the persisted gesture state).
     * Idempotent — also reached by the startup watchdog when the LaunchPage is
     * torn down early (user double-tap, screen-off) and never calls onLaunchFinished().
     */
    private void finishLaunch() {
        if (!launching) return;
        launching = false;
        Log.i(TAG, "launch phase finished, activating deferred business");
        restoreLaunchBrightnessState();
        restoreGestureState();
    }

    /**
     * Restores the rear display to its pre-launch brightness state before the
     * desktop page takes over:
     *   - auto brightness was ON  → restore the toggle (system recomputes brightness)
     *   - auto brightness was OFF → set manual brightness to 0.5 instead of
     *     leaving the launch's forced 1.0, then restore the toggle to OFF.
     */
    private void restoreLaunchBrightnessState() {
        if (!launchAutoBrightnessCaptured) return;
        launchAutoBrightnessCaptured = false;
        if (!launchOriginalAutoBrightness) {
            sendBrightness(0.5f);
        }
        sendAutoBrightness(launchOriginalAutoBrightness);
    }

    /** Silent restore of the persisted gesture state (deferred until after the launch page). */
    private void restoreGestureState() {
        boolean on = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(KEY_GESTURE_ENABLED, false);
        if (stateMachine != null) stateMachine.setGestureEnabled(on);
        sendGestureCaptureBroadcast(on);
        if (on) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> sendGestureCaptureBroadcast(true), 3000);
        }
    }

    /** Silent restore of the user's keep-awake preference at service start. */
    private void restoreKeepAwake() {
        boolean on = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(KEY_KEEP_AWAKE, false);
        if (presentation != null) presentation.setUserKeepAwake(on);
    }

    /**
     * QR occupy brightness prep: disable auto-brightness and push the rear
     * display to maximum (scanning needs it). Captures the original manual
     * brightness via an async GET_BRIGHTNESS for an exact restore.
     */
    private void prepareQrBrightness() {
        if (qrBrightnessPrepped) return;
        qrBrightnessPrepped = true;
        qrOriginalAutoBrightness = readAutoBrightness();
        qrOriginalBrightness = 0.5f;
        try {
            Intent i = new Intent("top.mlyr.rearsurface.GET_BRIGHTNESS");
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra("replyTo", qrBrightnessMessenger);
            i.putExtra("requestId", 0);
            sendBroadcast(i);
        } catch (Throwable ignored) {}
        Log.i(TAG, "QR_BRIGHTNESS: auto=" + qrOriginalAutoBrightness + " -> off, brightness -> 1.0");
        sendAutoBrightness(false);
        sendBrightness(1.0f);
    }

    /** QR occupy brightness restore to the pre-occupy values. */
    private void restoreQrBrightness() {
        if (!qrBrightnessPrepped) return;
        qrBrightnessPrepped = false;
        if (!qrOriginalAutoBrightness) {
            sendBrightness(qrOriginalBrightness);
        }
        sendAutoBrightness(qrOriginalAutoBrightness);
        Log.i(TAG, "QR_BRIGHTNESS: restored auto=" + qrOriginalAutoBrightness
                + " manual=" + qrOriginalBrightness);
    }

    /**
     * Business request: wake the rear display and show a service page
     * (default: home/Desktop page). Routed into the state machine as an
     * internal ServiceRequest event; never talks to the hook directly.
     */
    public static void requestServiceOn(ServicePage page) {
        SubScreenService s = instance;
        if (s == null || s.stateMachine == null) return;
        s.stateMachine.requestServiceOn(page);
    }

    /**
     * Requests the currently-selected wallpaper pack on the rear display.
     * Used at the end of the launch facade and after a gallery selection.
     */
    public static void requestHomePage() {
        SubScreenService s = instance;
        if (s == null || s.stateMachine == null) return;
        ServicePage page = WallpaperRepository.INSTANCE.activePackPage();
        Log.i(TAG, "requestHomePage: page=" + page);
        s.stateMachine.requestServiceOn(page);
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
        presentation.setup();
        // The state machine queries the live keyguard state at decision time.
        // The home page renders the currently-selected wallpaper pack.
        stateMachine = new RearDisplayStateMachine(this, presentation,
                d -> WallpaperRepository.INSTANCE.activePackPage(),
                () -> keyguardManager != null && !keyguardManager.isKeyguardLocked());
        presentation.setOnDisplayOffCallback(stateMachine::handleDisplayOff);
        // QR occupy brightness: the state machine notifies entry/exit of the
        // BUSINESS_SERVICE modal (any exit path — business end, double-tap,
        // power, display-off) so the QR boost is always restored.
        stateMachine.setOnOccupyChanged((active, page) -> {
            if (active) {
                prepareQrBrightness();
            } else {
                restoreQrBrightness();
            }
            return kotlin.Unit.INSTANCE;
        });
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
                // User-controlled setting: persist it and apply it independently
                // of the state machine's keep-awake demand (which the machine
                // manages via setStateKeepAwake and must never clobber this).
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit().putBoolean(KEY_KEEP_AWAKE, on).apply();
                if (presentation != null) presentation.setUserKeepAwake(on);
            }
            if (intent.hasExtra("gesture")) {
                applyGestureState(intent.getBooleanExtra("gesture", false));
            }
            if (intent.hasExtra("qrScan")) {
                applyQrScanState(intent.getBooleanExtra("qrScan", false));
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
        // Best-effort: if the service is destroyed mid-launch, don't leave the
        // rear display stuck at auto-brightness-off + max brightness.
        if (launching && launchAutoBrightnessCaptured) {
            launching = false;
            restoreLaunchBrightnessState();
        }
        // Same for the QR occupy boost.
        restoreQrBrightness();
        try { unregisterReceiver(batteryReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(userDoubleClickReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(userPresentReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(screenOffReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(keeperAckReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(qrReceiver); } catch (Throwable ignored) {}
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
                .setContentTitle("RearSurface")
                .setContentText("Rear display active")
                .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    /**
     * Shows a one-shot QR mirror notification. Fired after the QR mirror page
     * has been pushed to the rear display (BusinessStart accepted) so the user
     * is notified that a payment-code session is now live. Uses a dedicated
     * channel (rearsurface_qr) so its priority is independent of the low-priority
     * foreground-service channel.
     */
    private void showQrNotification() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            PendingIntent pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CHANNEL_ID_QR)
                    .setContentTitle(getString(R.string.qr_notify_title))
                    .setContentText(getString(R.string.qr_notify_text))
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIFY_ID_QR, n);
            Log.i(TAG, "QR notification shown");
        } catch (Throwable t) {
            Log.w(TAG, "showQrNotification failed: " + t.getMessage());
        }
    }

    /** Removes the QR mirror notification when the session ends. */
    private void cancelQrNotification() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            nm.cancel(NOTIFY_ID_QR);
            Log.i(TAG, "QR notification cancelled");
        } catch (Throwable t) {
            Log.w(TAG, "cancelQrNotification failed: " + t.getMessage());
        }
    }
}
