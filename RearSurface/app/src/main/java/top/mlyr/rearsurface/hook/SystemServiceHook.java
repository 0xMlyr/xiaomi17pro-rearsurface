package top.mlyr.rearsurface.hook;

import android.annotation.SuppressLint;
import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed entry for system_server (android). Full rear-display control:
 * window permission bypass, power (wake/sleep/brightness), double-tap relay,
 * process keep-alive, Greeze exemption and the rear-touch gesture service.
 *
 * Every hook point is an independent, retryable unit ({@link HookUtil#retry}):
 * a unit that cannot install on this ROM degrades only itself and never aborts
 * the rest of the chain.
 */
public class SystemServiceHook implements IXposedHookLoadPackage {

    private static final String TAG = "SystemServiceHook";
    private static ClassLoader sysCl;   // system_server classloader, set in handleLoadPackage
    private static Object cachedPms;
    private static volatile Object cachedBinderService; // PMS$BinderService ref (WAKE/SLEEP hot path)
    private static boolean receiverRegistered;
    private static android.content.Context serviceCtx;
    private static volatile String cachedState = "OFF";
    private static volatile boolean coverBlocked = true;
    private static volatile Object cachedPsr; // ProcessStateRecord ref for procState guard
    private static volatile java.lang.reflect.Field appField;
    private static volatile java.lang.reflect.Field nameField;
    private static final String TARGET_PKG = "top.mlyr.rearsurface";
    private static volatile int greezeTargetUid = -1;

    // ── Gesture service gate ───────────────────────────────────────
    private static volatile boolean gestureCaptureEnabled = false;

    // ── Gesture service (rear swipe → main-screen scroll injection) ─
    private static final RearGestureInjector gestureInjector = new RearGestureInjector();
    private static volatile boolean lastGateActive = false;
    private static final android.graphics.Point mainSizePx = new android.graphics.Point();
    private static int injectLogCounter = 0;
    private static int injectProbeCounter = 0;
    private static volatile Object imsInstance;   // InputManagerService, captured from probe hook
    private static volatile int injectMode = 2;   // 2=WAIT_FOR_FINISH (matches shell), 0=ASYNC
    private static volatile float cachedMainSlopPx = -1f;  // main-display touch slop (Tier-2 auto)

    // Non-blocking injection: the input thread posts to a dedicated handler.
    private static android.os.HandlerThread injectThread;
    private static android.os.Handler injectHandler;
    private static final int SYNTH_POINTER_ID = 0;   // match shell `input` (pointerId 0)

    // ── Foreground package watcher (v10 QR scan gate) ─
    // Tracks the current foreground package of the MAIN display (Display 0)
    // to gate the QR/barcode scanner against the whitelist. Event sources:
    //   * DisplayContentStubImpl.focusChangedLw — WMS-level, all displays
    //   * BaseMiuiPhoneWindowManager.onDefaultDisplayFocusChangedLw — display 0
    //   * 2s polling fallback reading DisplayContent.mCurrentFocus
    // Only the package identity is kept; the Phase 0 [FG] transition logging
    // was removed once the mechanism was verified.
    private static volatile Object fgDisplayContent;        // DisplayContent of display 0 (captured from focusChangedLw)
    private static volatile Object fgWms;                   // WindowManagerService (captured from PWM hook; poll fallback)
    private static volatile Object fgWmsFromStub;           // WindowManagerService (captured from DisplayContentStubImpl.mService)
    private static volatile java.lang.reflect.Field fgCurrentFocusField;  // DisplayContent.mCurrentFocus (cached)
    private static android.os.Handler fgPoller;             // main-looper poller
    private static final long FG_POLL_INTERVAL_MS = 2000L;

    // ── QR scanner (v10 Phase 1) ─
    // Runs in system_server (half-res full-screen secure capture) while the
    // device is UNLOCKED — no package whitelist (foreground-window focus flaps
    // on system/small-window focus, which killed the old gate). ZXing Detector
    // finds QR finder patterns WITHOUT decoding content. Idle runs at 0.5fps
    // for presence; once a QR is found it switches to 1fps tracking, captures
    // a full-res sourceCrop of the code region and pushes it to the app as
    // QR_START/QR_FRAME JPEGs; N consecutive misses broadcast QR_STOP.
    private static final long SCAN_INTERVAL_IDLE_MS = 2000L;   // 0.5fps detection
    private static final long SCAN_INTERVAL_TRACK_MS = 1000L;  // 1fps mirror
    private static final int QR_LOST_FRAMES = 3;               // consecutive misses to drop
    private static final long SCAN_FAIL_BACKOFF_MS = 30000L;   // pause after persistent infra failures
    private static final int SCAN_FAIL_BACKOFF_STREAK = 3;     // consecutive infra failures before backoff
    private static final String ACTION_QR_START = "top.mlyr.rearsurface.QR_START";
    private static final String ACTION_QR_FRAME = "top.mlyr.rearsurface.QR_FRAME";
    private static final String ACTION_QR_STOP = "top.mlyr.rearsurface.QR_STOP";
    private static volatile boolean qrScanEnabled = false;  // QR mirror master switch (App-controlled, default off)
    private static volatile boolean scanning;        // scanner currently active
    private static volatile boolean tracking;        // a QR is being mirrored (1fps)
    private static int qrMissCount;                  // consecutive no-QR passes while tracking
    private static int scanFailStreak;               // consecutive infra failures (backoff + qr_capture status)
    private static int captureFailCounter;           // throttles captureInternal failure logging
    private static volatile boolean scannerSyncPending;  // coalesce deferred syncScanner (never inside WMS lock)
    private static android.os.HandlerThread scanThread;
    private static android.os.Handler scanHandler;
    private static volatile Object fgDms;            // DisplayManagerService instance (capture path)

    // Cached reflection (avoid per-event lookups on the hot path).
    private static Class<?> cachedImClass;
    private static java.lang.reflect.Method cachedImGetInstance;
    private static java.lang.reflect.Method cachedImInject;
    private static Class<?> cachedImsClass;
    private static java.lang.reflect.Method cachedImsInject;

    static {
        XposedBridge.log("SystemServiceHook loaded successfully");
        Log.i(TAG, "===== SystemServiceHook static init =====");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        Log.i(TAG, "handleLoadPackage: entering system_server, classLoader="
                + (lpparam.classLoader != null ? lpparam.classLoader.toString() : "null"));
        sysCl = lpparam.classLoader;

        // ── WMS window permission bypass ──────────────────────────
        // Each unit resolves the vendor stub on its own and treats a missing
        // vendor impl as retryable (the impl is lazily registered via
        // MiuiStubRegistry, so it may appear a moment after boot). A failure
        // here no longer aborts the rest of the hook chain.
        HookUtil.retry(HookStatus.KEY_SYSTEM, "wms_add_window_begin", sysCl,
                SystemServiceHook::installAddWindowBegin, 10);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "wms_has_permission", sysCl,
                SystemServiceHook::installHasPermission, 10);

        // ── PowerManagerService capture + power-button sleep flag ─
        HookUtil.retry(HookStatus.KEY_SYSTEM, "pms_capture", sysCl,
                SystemServiceHook::installPmsCapture);

        // ── BinderService double-tap interception / relay ─────────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "doubletap_sleep", sysCl,
                SystemServiceHook::installDoubleTapSleep);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "doubletap_wake", sysCl,
                SystemServiceHook::installDoubleTapWake);

        // ── Process lock (anti-standby-degradation) ────────────────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "proc_lock", sysCl,
                SystemServiceHook::installProcessPolicyLock);

        // ── Rear cover protection block ────────────────────────────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "cover_block", sysCl,
                SystemServiceHook::installCoverBlock);

        // ── procState / adj guard ──────────────────────────────────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "procstate", sysCl,
                SystemServiceHook::installProcStateGuard);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "adj", sysCl,
                SystemServiceHook::installAdjCap);

        // ── Greeze freeze / broadcast-restriction exemption ───────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "greeze_freeze", sysCl,
                SystemServiceHook::installGreezeFreeze);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "greeze_restrict", sysCl,
                SystemServiceHook::installGreezeRestrict);

        // ── Foreground window watcher (Phase 0: main-display focus) ──
        HookUtil.retry(HookStatus.KEY_SYSTEM, "fg_watcher_focus", sysCl,
                SystemServiceHook::installForegroundFocusWatcher, 10);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "fg_watcher_pwm", sysCl,
                SystemServiceHook::installPwmFocusWatcher, 10);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "dms_capture", sysCl,
                SystemServiceHook::installDmsCaptureHook, 10);
        ensureFgPoller();

        // ── Gesture service (capture + injection) ──────────────────
        HookUtil.retry(HookStatus.KEY_SYSTEM, "gesture_capture", sysCl,
                SystemServiceHook::installGestureCapture, 10);
        HookUtil.retry(HookStatus.KEY_SYSTEM, "inject_probe", sysCl,
                SystemServiceHook::installInjectProbe, 8);
        ensureInjectHandler();

        // Personal backdoor (self-use only). See VolumeSwitchBackdoor below.
        // Ignore this line in daily development.
        VolumeSwitchBackdoor.install();

        // Mark module active. Reaching here means LSPosed loaded this module into
        // system_server (the definitive enabled signal). The app process can't detect
        // this via Class.forName(XposedBridge) because LSPosed only injects the Xposed
        // API into processes covered by a module scope (ours is android only).
        try {
            android.content.Context sc = HookUtil.getSystemContext();
            if (sc != null) {
                android.provider.Settings.Secure.putInt(
                        sc.getContentResolver(), "rearsurface_module_active", 1);
                Log.i(TAG, "ACTIVE: module activation marker written (handleLoadPackage)");
                XposedBridge.log("SystemServiceHook: module active marker written (handleLoadPackage)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "ACTIVE: marker write failed in handleLoadPackage: " + t.getMessage());
        }

        Log.i(TAG, "handleLoadPackage: ALL HOOKS DONE. cachedPms="
                + (cachedPms != null ? "SET" : "NULL")
                + " receiverRegistered=" + receiverRegistered);

        // Boot pull-up disabled due to crash loop risk
        // try {
        //     Class<?> at = Class.forName("android.app.ActivityThread");
        //     Object atObj = at.getMethod("currentActivityThread").invoke(null);
        //     android.content.Context sc = (android.content.Context)
        //             at.getMethod("getSystemContext").invoke(atObj);
        //     new android.os.Handler(android.os.Looper.getMainLooper())
        //             .postDelayed(() -> startApk(sc), 5000);
        // } catch (Throwable t) { ... }
    }

    // ── WMS window permission bypass ─────────────────────────────────

    /**
     * Resolve the Xiaomi WindowManagerServiceStub vendor implementation.
     *
     * @throws HookUtil.NotReadyException when only the default proxy is available
     *         (implClass == stubIface) — the vendor impl may register later.
     */
    private static Object resolveWmsStub() {
        Class<?> stubIface = XposedHelpers.findClass(
                "com.android.server.wm.WindowManagerServiceStub", sysCl);

        Object stubInstance;
        try {
            stubInstance = XposedHelpers.callStaticMethod(stubIface, "get");
        } catch (Throwable t) {
            stubInstance = XposedHelpers.getStaticObjectField(stubIface, "sInstance");
        }
        Class<?> implClass = stubInstance.getClass();
        if (implClass == stubIface) {
            throw new HookUtil.NotReadyException(
                    "WMS stub: no vendor impl yet (implClass == stubIface)");
        }
        return stubInstance;
    }

    private static void installAddWindowBegin() {
        Object stubInstance = resolveWmsStub();
        Class<?> implClass = stubInstance.getClass();
        Class<?> layoutParamsClass = XposedHelpers.findClass(
                "android.view.WindowManager$LayoutParams", sysCl);

        XposedHelpers.findAndHookMethod(implClass, "addWindowBegin",
                int.class, int.class, layoutParamsClass,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length < 3) return;
                        android.view.WindowManager.LayoutParams attrs =
                                (android.view.WindowManager.LayoutParams) param.args[2];
                        int type = attrs.type;

                        if (type != 2037) {
                            return;
                        }

                        int displayId = -1;
                        try {
                            java.lang.reflect.Field f = attrs.getClass().getDeclaredField("mDisplayId");
                            f.setAccessible(true);
                            displayId = (int) f.get(attrs);
                        } catch (Throwable ignored) {}

                        if (displayId <= 0 || displayId == 1) {
                            param.setResult(false);
                        }
                    }
                });
    }

    private static void installHasPermission() {
        Object stubInstance = resolveWmsStub();
        Class<?> implClass = stubInstance.getClass();

        XposedHelpers.findAndHookMethod(implClass, "hasPermission",
                String.class, int.class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length < 4) return;
                        int type = (int) param.args[1];
                        int displayId = (int) param.args[2];

                        if (type != 2037 || displayId != 1) {
                            return;
                        }
                        String pkg = (String) param.args[0];
                        if (!TARGET_PKG.equals(pkg)) {
                            return;
                        }

                        param.setResult(true);
                    }
                });
    }

    // ── PMS capture + power-button sleep flag ─────────────────────────

    private static void installPmsCapture() {
        Class<?> pmsClass = XposedHelpers.findClass(
                "com.android.server.power.PowerManagerService", sysCl);
        Log.i(TAG, "PMS class found: " + pmsClass.getName());

        XposedHelpers.findAndHookMethod(pmsClass, "handleDualScreenCoverEvent",
                boolean.class, int.class, String.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Log.i(TAG, "handleDualScreenCoverEvent triggered, cachedPms="
                                + (cachedPms != null ? "SET" : "NULL"));
                        if (cachedPms == null) {
                            cachedPms = param.thisObject;
                            scheduleReceiver();
                            Log.i(TAG, "PMS captured via handleDualScreenCoverEvent");
                            XposedBridge.log("SystemServiceHook: PMS captured via handleDualScreenCoverEvent");
                        }
                        // Power-button sleep detection (W3): write the flag only when the
                        // REAR display is actually turned off by a power-button press, so
                        // the write is always paired with the subsequent handleDisplayOff
                        // consumption. Writing on goToSleep(reason=4) alone left a stale
                        // flag when the rear screen was already off (write without consume).
                        if (param.args.length >= 4) {
                            boolean isOn = (boolean) param.args[0];
                            int groupId = (int) param.args[1];
                            int reason = (int) param.args[3];
                            if (!isOn && groupId == 1 && reason == 4) {
                                markPowerSleep();
                            }
                        }
                    }
                });
    }

    // ── BinderService double-tap interception / relay ─────────────────

    private static void installDoubleTapSleep() {
        Class<?> binderSvc = XposedHelpers.findClass(
                "com.android.server.power.PowerManagerService$BinderService", sysCl);

        // Intercept system-initiated SLEEP (double-tap on sub-screen → goToSleep).
        // Block for ALL active states; the state machine decides the next move.
        XposedHelpers.findAndHookMethod(binderSvc, "goToSleepWithDisplayId",
                int.class, long.class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length != 4) return;
                        int displayId = (int) param.args[0];
                        int reason = (int) param.args[2];
                        if (displayId == 1 && reason == 6) {
                            if (!"OFF".equals(cachedState)) {
                                param.setResult(null);
                            }
                            relayUserDoubleClick();
                        }
                    }
                });
    }

    private static void installDoubleTapWake() {
        Class<?> binderSvc = XposedHelpers.findClass(
                "com.android.server.power.PowerManagerService$BinderService", sysCl);

        // Intercept system-initiated WAKE (double-tap when screen is OFF).
        XposedHelpers.findAndHookMethod(binderSvc, "wakeUpWithDisplayId",
                long.class, int.class, String.class, String.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length != 5) return;
                        int displayId = (int) param.args[4];
                        int reason = (int) param.args[1];
                        if (displayId == 1 && reason == 6) {
                            if ("OFF".equals(cachedState)) {
                                relayUserDoubleClick();
                            }
                        }
                    }
                });
    }

    // ── Process lock (anti-standby-degradation) ───────────────────────

    private static void installProcessPolicyLock() {
        // Lock our app process via MIUI's ProcessPolicy to prevent
        // standby-bucket degradation when the main screen is off.
        Class<?> ppClass = XposedHelpers.findClass(
                "com.android.server.am.ProcessPolicy", sysCl);
        XposedHelpers.findAndHookMethod(ppClass, "systemReady",
                android.content.Context.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            XposedHelpers.callMethod(param.thisObject,
                                    "updateApplicationLockedState",
                                    TARGET_PKG, -100, true);
                            Object list = XposedHelpers.callMethod(param.thisObject,
                                    "getLockedApplication", -100);
                            XposedBridge.log(
                                    "[whitelist] process locked. lockedApps=" + list);
                        } catch (Throwable ignored) {}
                    }
                });
    }

    // ── Rear cover protection block ───────────────────────────────────

    private static void installCoverBlock() {
        // ── Disable rear screen cover (back screen protection) ──────────
        try {
            android.content.Context sysCtx = HookUtil.getSystemContext();
            if (sysCtx != null) {
                coverBlocked = android.provider.Settings.Secure.getInt(
                        sysCtx.getContentResolver(), "rearsurface_cover_block", 1) == 1;
            } else {
                coverBlocked = true;
            }
            Log.i(TAG, "COVER: initial value read, coverBlocked=" + coverBlocked);
        } catch (Throwable t) {
            coverBlocked = true;
            Log.w(TAG, "COVER: failed to read initial, defaulting true");
        }

        Class<?> dscm = XposedHelpers.findClass(
                "com.android.server.power.DualScreenCoverManager", sysCl);
        XposedHelpers.findAndHookMethod(dscm, "showCoverView",
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        int displayId = (int) param.args[0];
                        if (displayId == 1 && coverBlocked) {
                            param.setResult(null);
                            Log.d(TAG, "COVER: blocked showCoverView on display 1");
                        }
                    }
                });
    }

    // ── procState / adj guard ─────────────────────────────────────────

    /**
     * Keep our process at PROCESS_STATE_FOREGROUND_SERVICE and low OOM adj
     * so that broadcasts are delivered immediately and the cgroup stays active.
     * Minimal overhead: a volatile reference comparison on every call;
     * reflection-only on first-match (cached thereafter).
     */
    private static void installProcStateGuard() {
        Class<?> psr = XposedHelpers.findClass(
                "com.android.server.am.ProcessStateRecord", sysCl);
        XposedBridge.log("[procguard] ProcessStateRecord class found: " + psr.getName());
        XposedHelpers.findAndHookMethod(psr, "setCurProcState", int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            Object self = param.thisObject;
                            if (self == cachedPsr) {
                                int v = (int) param.args[0];
                                if (v > 4) param.args[0] = 4;
                                return;
                            }
                            if (appField == null) {
                                try {
                                    java.lang.reflect.Field f = psr.getDeclaredField("mApp");
                                    f.setAccessible(true);
                                    appField = f;
                                    nameField = f.getType().getField("processName");
                                } catch (Throwable t) {
                                    XposedBridge.log("[procguard] field resolve failed: "
                                            + t.getMessage());
                                    return;
                                }
                            }
                            Object pr = appField.get(self);
                            if (pr == null) return;
                            String name = (String) nameField.get(pr);
                            if (TARGET_PKG.equals(name)) {
                                cachedPsr = self;
                                XposedBridge.log(
                                        "[procguard] cached ProcessStateRecord for " + name);
                                int v = (int) param.args[0];
                                if (v > 4) param.args[0] = 4;
                            }
                        } catch (Throwable ignored) {}
                    }
                });

        // ── setProcState hook (for BroadcastQueue classification) ─
        XposedHelpers.findAndHookMethod(psr, "setSetProcState", int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            if (param.thisObject != cachedPsr) return;
                            int v = (int) param.args[0];
                            if (v > 4) param.args[0] = 4;
                        } catch (Throwable ignored) {}
                    }
                });
    }

    private static void installAdjCap() {
        Class<?> psr = XposedHelpers.findClass(
                "com.android.server.am.ProcessStateRecord", sysCl);
        XposedHelpers.findAndHookMethod(psr, "setCurAdj", int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            if (param.thisObject != cachedPsr) return;
                            int v = (int) param.args[0];
                            if (v > 200) param.args[0] = 200;
                        } catch (Throwable ignored) {}
                    }
                });
    }

    // ── Foreground window watcher (Phase 0) ──────────────────────────

    /**
     * WMS-level focus callback: DisplayContentStubImpl.focusChangedLw fires for
     * EVERY display; we keep only display 0 (main). Runs under the WMS global
     * lock, so this path only does cheap field captures — no IPC, no broadcasts,
     * no Keyguard queries (see the v9.3 deadlock lesson in markPowerSleep).
     * Any scanner re-evaluation is deferred to the main looper via
     * [scheduleSyncScanner].
     */
    private static void installForegroundFocusWatcher() {
        Class<?> dcsImpl = XposedHelpers.findClass(
                "com.android.server.wm.DisplayContentStubImpl", sysCl);
        Class<?> wsCl = XposedHelpers.findClass("com.android.server.wm.WindowState", sysCl);
        Class<?> dcCl = XposedHelpers.findClass("com.android.server.wm.DisplayContent", sysCl);

        XposedHelpers.findAndHookMethod(dcsImpl, "focusChangedLw",
                int.class, wsCl, wsCl, dcCl,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            if (param.args == null || param.args.length < 4) return;
                            int displayId = (int) param.args[0];
                            if (displayId != 0) return;
                            Object focus = param.args[1];
                            Object oldFocus = param.args[2];
                            Object dc = param.args[3];
                            if (dc == null) {
                                try {
                                    dc = XposedHelpers.getObjectField(param.thisObject, "displayContent");
                                } catch (Throwable ignored) {}
                            }
                            if (dc != null) fgDisplayContent = dc;
                            try {
                                Object svc = XposedHelpers.getObjectField(param.thisObject, "mService");
                                if (svc != null) fgWmsFromStub = svc;
                            } catch (Throwable ignored) {}
                            scheduleSyncScanner();
                        } catch (Throwable ignored) {}
                    }
                });
        Log.i(TAG, "FG: installForegroundFocusWatcher OK");
    }

    /**
     * PhoneWindowManager-level callback: onDefaultDisplayFocusChangedLw only
     * fires for the default display (Display 0). Independent of the WMS stub
     * hook above. Also captures the WindowManagerService instance so the
     * polling fallback can resolve DisplayContent(0) on its own.
     * The `Lw` suffix means the WMS lock is held here too — the scanner
     * re-evaluation is deferred to the main looper ([scheduleSyncScanner]).
     */
    private static void installPwmFocusWatcher() {
        Class<?> basePwm = XposedHelpers.findClass(
                "com.android.server.policy.BaseMiuiPhoneWindowManager", sysCl);
        Class<?> policyWs = XposedHelpers.findClass(
                "com.android.server.policy.WindowManagerPolicy$WindowState", sysCl);
        XposedHelpers.findAndHookMethod(basePwm, "onDefaultDisplayFocusChangedLw",
                policyWs,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        try {
                            if (param.args == null || param.args.length < 1) return;
                            Object focus = param.args[0];
                            if (focus == null) return;
                            try {
                                Object wms = XposedHelpers.getObjectField(param.thisObject, "mWindowManager");
                                if (wms != null) fgWms = wms;
                            } catch (Throwable ignored) {}
                            scheduleSyncScanner();
                        } catch (Throwable ignored) {}
                    }
                });
        Log.i(TAG, "FG: installPwmFocusWatcher OK");
    }

    /** Starts the 2s polling fallback (idempotent). */
    private static void ensureFgPoller() {
        if (fgPoller != null) return;
        try {
            fgPoller = new android.os.Handler(android.os.Looper.getMainLooper());
            fgPoller.postDelayed(FgPollRunnable, FG_POLL_INTERVAL_MS);
            Log.i(TAG, "FG: poller started (" + FG_POLL_INTERVAL_MS + "ms)");
        } catch (Throwable t) {
            Log.e(TAG, "FG: poller start FAILED: " + t.getMessage());
        }
    }

    private static final Runnable FgPollRunnable = new Runnable() {
        @Override
        public void run() {
            try { pollForegroundFocus(); } catch (Throwable ignored) {}
            try {
                if (fgPoller != null) {
                    fgPoller.postDelayed(this, FG_POLL_INTERVAL_MS);
                }
            } catch (Throwable ignored) {}
        }
    };

    /** Polling fallback: reads the focused window of display 0 directly. */
    private static void pollForegroundFocus() {
        Object dc = fgDisplayContent;
        if (dc == null && fgWms != null) {
            try {
                Object root = XposedHelpers.getObjectField(fgWms, "mRoot");
                dc = XposedHelpers.callMethod(root, "getDisplayContent", 0);
                if (dc != null) fgDisplayContent = dc;
            } catch (Throwable ignored) {}
        }
        if (dc == null) return;
        try {
            if (fgCurrentFocusField == null) {
                fgCurrentFocusField = HookUtil.findFieldRecursive(dc.getClass(), "mCurrentFocus");
            }
            Object cur = fgCurrentFocusField.get(dc);
            syncScanner();
        } catch (Throwable ignored) {}
    }

    /** True when the device is unlocked (scan gate). */
    private static boolean isDeviceUnlocked() {
        try {
            android.content.Context sc = serviceCtx != null ? serviceCtx : HookUtil.getSystemContext();
            if (sc == null) return false;
            android.app.KeyguardManager km = (android.app.KeyguardManager)
                    sc.getSystemService(android.content.Context.KEYGUARD_SERVICE);
            return km != null && !km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Starts/stops the scanner with the device unlock state. */
    private static void syncScanner() {
        boolean want = isDeviceUnlocked() && qrScanEnabled;
        if (want == scanning) return;
        scanning = want;
        if (want) {
            Log.i(TAG, "SCAN: enabled (unlocked)");
            XposedBridge.log("[Scan] enabled (unlocked)");
            scanFailStreak = 0;   // fresh start: drop any accumulated backoff/status
            ensureScanHandler();
            if (scanHandler != null) {
                scanHandler.removeCallbacks(ScanRunnable);
                scanHandler.post(ScanRunnable);
            }
        } else {
            Log.i(TAG, "SCAN: disabled (locked)");
            XposedBridge.log("[Scan] disabled (locked)");
            // Locking ends the QR session: drop tracking state and tell the app so
            // its business session is cleared. Without this, `tracking` stays true
            // across the lock and the first re-scan after unlock would emit QR_FRAME
            // instead of QR_START — the back screen would never return to the
            // payment-code mirror.
            if (tracking) {
                tracking = false;
                qrMissCount = 0;
                sendQrBroadcast(ACTION_QR_STOP);
            }
            if (scanHandler != null) scanHandler.removeCallbacks(ScanRunnable);
        }
    }

    /**
     * Defers [syncScanner] to the main looper, coalescing bursty calls.
     *
     * Must be used from lock-holding contexts: `focusChangedLw` and
     * `onDefaultDisplayFocusChangedLw` run while the WMS global lock is held,
     * and syncScanner does a Keyguard binder query, may send QR_STOP and calls
     * XposedBridge.log — all forbidden under the lock (v9.3 deadlock lesson).
     * The hooks capture only cheap fields; the scanner re-evaluation happens here.
     */
    private static void scheduleSyncScanner() {
        if (scannerSyncPending) return;
        scannerSyncPending = true;
        try {
            if (scanSyncHandler == null) {
                scanSyncHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            }
            scanSyncHandler.post(scanSyncRunner);
        } catch (Throwable t) {
            scannerSyncPending = false;
        }
    }

    private static android.os.Handler scanSyncHandler;
    private static final Runnable scanSyncRunner = new Runnable() {
        @Override
        public void run() {
            scannerSyncPending = false;
            try {
                syncScanner();
            } catch (Throwable ignored) {}
        }
    };

    // ── QR/barcode scanner (v10 Phase 1) ────────────────────────────

    private static void ensureScanHandler() {
        if (scanHandler != null) return;
        try {
            scanThread = new android.os.HandlerThread("RearScan");
            scanThread.start();
            scanHandler = new android.os.Handler(scanThread.getLooper());
            Log.i(TAG, "SCAN: scanner thread started");
        } catch (Throwable t) {
            Log.e(TAG, "SCAN: scanner thread start FAILED: " + t.getMessage());
        }
    }

    private static final Runnable ScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (!scanning) return;
            try {
                scanOnce();
            } catch (Throwable ignored) {}
            if (scanning) {
                try {
                    scanHandler.postDelayed(this, scanNextDelay());
                } catch (Throwable ignored) {}
            }
        }
    };

    /** Scan loop cadence: back off hard after persistent infra failures. */
    private static long scanNextDelay() {
        if (scanFailStreak >= SCAN_FAIL_BACKOFF_STREAK) {
            return SCAN_FAIL_BACKOFF_MS;
        }
        return tracking ? SCAN_INTERVAL_TRACK_MS : SCAN_INTERVAL_IDLE_MS;
    }

    /** One scan pass: half-res full-screen detect + full-res QR crop mirror. */
    private static void scanOnce() {
        // QR_SCAN-disable arrives asynchronously; bail immediately once seen so
        // no in-flight QR_START is emitted after the user turned the mirror off.
        if (!qrScanEnabled) return;
        android.graphics.Rect bounds = resolveDisplayBounds();
        if (bounds == null) {
            onScanInfraFailure("bounds null");
            return;
        }
        int tw = Math.max(1, bounds.width() / 2);
        int th = Math.max(1, bounds.height() / 2);
        android.graphics.Bitmap bmp = captureScaledBitmap(tw, th);
        if (bmp == null) {
            onScanInfraFailure("capture null");
            return;
        }
        try {
            int[] qr = parseQrRect(detectCode(bmp));
            if (qr != null) {
                onScanInfraOk();
                qrMissCount = 0;
                boolean first = !tracking;
                if (first) {
                    tracking = true;
                    Log.i(TAG, "SCAN: QR LOCK rect=" + qr[0] + "," + qr[1] + "," + qr[2] + "," + qr[3] + " n=" + qr[4]);
                    XposedBridge.log("[Scan] QR LOCK " + qr[0] + "," + qr[1] + "," + qr[2] + "," + qr[3] + " n=" + qr[4]);
                    HookStatus.report(HookStatus.KEY_SYSTEM, "qr_detect",
                            HookStatus.STATE_OK, null);
                }
                sendQrCrop(qr, bounds, first);
            } else {
                // No code found is the normal idle outcome, not an infra failure.
                qrMissCount++;
                if (tracking && qrMissCount >= QR_LOST_FRAMES) {
                    tracking = false;
                    qrMissCount = 0;
                    Log.i(TAG, "SCAN: QR LOST");
                    XposedBridge.log("[Scan] QR LOST");
                    sendQrBroadcast(ACTION_QR_STOP);
                }
            }
        } finally {
            bmp.recycle();
        }
    }

    /**
     * Capture-infrastructure failure: increments the failure streak for backoff,
     * reports the runtime health tag only on state flips and throttles the log
     * spam. A single recovery resets the streak and clears the error status —
     * so the settings-page HookStatus card can distinguish "scanner broken" from
     * "scanner idle", instead of silently no-op'ing every pass.
     */
    private static void onScanInfraFailure(String reason) {
        scanFailStreak++;
        if (scanFailStreak == 1) {
            HookStatus.report(HookStatus.KEY_SYSTEM, "qr_capture",
                    HookStatus.STATE_RETRY, reason);
        } else if (scanFailStreak >= SCAN_FAIL_BACKOFF_STREAK) {
            HookStatus.report(HookStatus.KEY_SYSTEM, "qr_capture",
                    HookStatus.STATE_ERR, "fail x" + scanFailStreak + ": " + reason);
        }
        if ((scanFailStreak & 0x3F) == 1 || scanFailStreak <= 4) {
            Log.w(TAG, "SCAN: infra fail #" + scanFailStreak + ": " + reason);
        }
    }

    private static void onScanInfraOk() {
        if (scanFailStreak == 0) return;
        scanFailStreak = 0;
        HookStatus.report(HookStatus.KEY_SYSTEM, "qr_capture", HookStatus.STATE_OK, null);
        Log.i(TAG, "SCAN: capture recovered");
    }

    /** Parses "QR:x,y,w,h,n" (half-res frame coords + version modules) → int[5], or null. */
    private static int[] parseQrRect(String pos) {
        if (pos == null || !pos.startsWith("QR:")) return null;
        String[] parts = pos.substring(3).split(",");
        if (parts.length < 4) return null;
        int[] r = new int[5];
        try {
            for (int i = 0; i < 4; i++) r[i] = Integer.parseInt(parts[i].trim());
            r[4] = parts.length >= 5 ? Integer.parseInt(parts[4].trim()) : 0;
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Full-res sourceCrop of the QR region (half-res rect ×2, already padded
     * with the code extent + 4-module quiet zone by detectQr; clamped to the
     * display), JPEG-encoded and broadcast to the app as QR_START (first frame)
     * or QR_FRAME (tracking refresh). The QR version module count is sent along
     * so the app can render at a fixed displayed module size (QRCodePage).
     */
    private static void sendQrCrop(int[] qr, android.graphics.Rect bounds, boolean start) {
        try {
            int x = qr[0] * 2, y = qr[1] * 2, w = qr[2] * 2, h = qr[3] * 2;
            int cx = Math.max(0, x);
            int cy = Math.max(0, y);
            int cx2 = Math.min(bounds.width(), x + w);
            int cy2 = Math.min(bounds.height(), y + h);
            int cw = cx2 - cx, ch = cy2 - cy;
            if (cw <= 0 || ch <= 0) return;
            android.graphics.Bitmap crop = captureSourceCrop(cx, cy, cw, ch);
            if (crop == null) return;
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                crop.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bos);
                byte[] jpeg = bos.toByteArray();
                if (jpeg.length > 900 * 1024) return;
                android.content.Context sc = serviceCtx != null ? serviceCtx : HookUtil.getSystemContext();
                if (sc == null) return;
                android.content.Intent i = new android.content.Intent(
                        start ? ACTION_QR_START : ACTION_QR_FRAME);
                i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                i.putExtra("jpeg", jpeg);
                i.putExtra("modules", qr.length > 4 ? qr[4] : 0);
                sc.sendBroadcast(i);
            } finally {
                crop.recycle();
            }
        } catch (Throwable t) {
            Log.w(TAG, "SCAN: crop/send failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static void sendQrBroadcast(String action) {
        try {
            android.content.Context sc = serviceCtx != null ? serviceCtx : HookUtil.getSystemContext();
            if (sc == null) return;
            android.content.Intent i = new android.content.Intent(action);
            i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
            sc.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    /**
     * Shared secure capture via ScreenCapture.captureDisplay(DisplayCaptureArgs)
     * with setCaptureSecureLayers(true) + setAllowProtected(true). sourceCrop
     * null = full display scaled to (tw,th); non-null = that source region
     * rendered at (tw,th).
     */
    @SuppressLint("NewApi")
    private static android.graphics.Bitmap captureInternal(android.graphics.Rect sourceCrop, int tw, int th) {
        Object token = resolveDisplayToken();
        if (token == null) return null;
        try {
            Class<?> sc = XposedHelpers.findClass("android.window.ScreenCapture", sysCl);
            Class<?> builderCls = XposedHelpers.findClass(
                    "android.window.ScreenCapture$DisplayCaptureArgs$Builder", sysCl);
            Object builder = builderCls.getConstructor(android.os.IBinder.class).newInstance(token);
            if (sourceCrop != null) {
                XposedHelpers.callMethod(builder, "setSourceCrop", sourceCrop);
            }
            XposedHelpers.callMethod(builder, "setSize", tw, th);
            XposedHelpers.callMethod(builder, "setCaptureSecureLayers", true);
            XposedHelpers.callMethod(builder, "setAllowProtected", true);
            Object args = XposedHelpers.callMethod(builder, "build");
            Object buf = XposedHelpers.callStaticMethod(sc, "captureDisplay", args);
            if (buf == null) return null;
            Object hbObj = XposedHelpers.callMethod(buf, "getHardwareBuffer");
            if (!(hbObj instanceof android.hardware.HardwareBuffer)) return null;
            android.hardware.HardwareBuffer hb = (android.hardware.HardwareBuffer) hbObj;
            try {
                android.graphics.Bitmap bmp = android.graphics.Bitmap.wrapHardwareBuffer(hb, null);
                if (bmp == null) return null;
                android.graphics.Bitmap soft = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                if (bmp != soft) bmp.recycle();
                return soft;
            } finally {
                hb.close();
            }
        } catch (Throwable t) {
            // Throttled: a persistent infra failure must not flood logcat at 0.5-1fps.
            if ((++captureFailCounter & 0x3F) == 1 || captureFailCounter <= 4) {
                Log.w(TAG, "SCAN: capture failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            return null;
        }
    }

    /** Half-res full-screen capture (detection). */
    private static android.graphics.Bitmap captureScaledBitmap(int tw, int th) {
        return captureInternal(null, tw, th);
    }

    /** Full-res capture of a screen sub-rectangle (QR mirror). */
    private static android.graphics.Bitmap captureSourceCrop(int x, int y, int w, int h) {
        return captureInternal(new android.graphics.Rect(x, y, x + w, y + h), w, h);
    }

    /**
     * Detects a QR (ZXing Detector, finder patterns only — no content decode).
     * Returns "QR:x,y,w,h" in frame coords, or null when nothing was found.
     */
    private static String detectCode(android.graphics.Bitmap bmp) {
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);
            com.google.zxing.LuminanceSource src = new com.google.zxing.RGBLuminanceSource(w, h, pixels);
            return detectQr(src);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * QR finder-pattern detection (no payload decode). Returns "QR:x,y,w,h,n"
     * (half-res frame coords + version module count N) or null when nothing
     * was found.
     *
     * The rect already includes the full code extent + a 4-module quiet zone:
     *   Preferred path — affine reconstruction from the three finder centers
     *   and the sampled version dimension N (getBits().getWidth()). The raw
     *   finder-CENTER bounding box is (N-7)² modules (centers sit 3.5 modules
     *   inside the code edges), which clips every edge; mapping the module
     *   corners (0,0)(N,0)(0,N)(N,N) to image space yields the true code
     *   rectangle for any version. Quiet zone is added in module units.
     *   Fallback — the old center-point box + legacy 8% margin (N unknown → 0),
     *   if the affine path is unusable (missing bits / degenerate / non-finite).
     */
    private static String detectQr(com.google.zxing.LuminanceSource src) {
        try {
            com.google.zxing.BinaryBitmap bb = new com.google.zxing.BinaryBitmap(
                    new com.google.zxing.common.HybridBinarizer(src));
            com.google.zxing.common.BitMatrix matrix = bb.getBlackMatrix();
            com.google.zxing.qrcode.detector.Detector det = new com.google.zxing.qrcode.detector.Detector(matrix);
            com.google.zxing.common.DetectorResult res = det.detect();
            com.google.zxing.ResultPoint[] pts = res.getPoints();
            if (pts == null || pts.length < 3) return null;

            // Preferred path: exact code rectangle via affine reconstruction.
            // The screen capture is (near-)affine, so with TL↔(3.5,3.5),
            // TR↔(N-3.5,3.5), BL↔(3.5,N-3.5) in module space, any module (mx,my)
            // maps to  tl + (mx-3.5)*u + (my-3.5)*v  with
            //   u = (TR-TL)/(N-7),  v = (BL-TL)/(N-7).
            // Mapping the module corners (0,0)(N,0)(0,N)(N,N) yields the true code
            // rectangle — the finder-CENTER box is only (N-7)² modules and clips
            // ~3.5 modules off every edge. The two edge vectors are interchangeable
            // for an AABB, so only the top-left (right-angle) vertex matters.
            com.google.zxing.common.BitMatrix bits = res.getBits();
            int n = bits != null ? bits.getWidth() : 0;
            if (n > 7 && pts.length >= 3) {
                try {
                    float[][] p = new float[3][2];
                    for (int i = 0; i < 3; i++) {
                        p[i][0] = pts[i].getX();
                        p[i][1] = pts[i].getY();
                    }
                    // Top-left finder = the vertex with the smallest sum of
                    // distances to the other two (the right-angle corner).
                    int tl = 0;
                    float best = Float.MAX_VALUE;
                    for (int i = 0; i < 3; i++) {
                        float d = (float) (Math.hypot(p[(i + 1) % 3][0] - p[i][0], p[(i + 1) % 3][1] - p[i][1])
                                + Math.hypot(p[(i + 2) % 3][0] - p[i][0], p[(i + 2) % 3][1] - p[i][1]));
                        if (d < best) {
                            best = d;
                            tl = i;
                        }
                    }
                    float tlx = p[tl][0], tly = p[tl][1];
                    float div = n - 7f;
                    float ux = (p[(tl + 1) % 3][0] - tlx) / div;
                    float uy = (p[(tl + 1) % 3][1] - tly) / div;
                    float vx = (p[(tl + 2) % 3][0] - tlx) / div;
                    float vy = (p[(tl + 2) % 3][1] - tly) / div;
                    float[][] corner = {
                            {tlx - 3.5f * ux - 3.5f * vx, tly - 3.5f * uy - 3.5f * vy},          // (0,0)
                            {tlx + (n - 3.5f) * ux - 3.5f * vx, tly + (n - 3.5f) * uy - 3.5f * vy}, // (N,0)
                            {tlx - 3.5f * ux + (n - 3.5f) * vx, tly - 3.5f * uy + (n - 3.5f) * vy}, // (0,N)
                            {tlx + (n - 3.5f) * ux + (n - 3.5f) * vx, tly + (n - 3.5f) * uy + (n - 3.5f) * vy}, // (N,N)
                    };
                    boolean finite = true;
                    for (float[] c : corner) {
                        if (!Float.isFinite(c[0]) || !Float.isFinite(c[1])) { finite = false; break; }
                    }
                    if (finite) {
                        float minX = Math.min(Math.min(corner[0][0], corner[1][0]),
                                Math.min(corner[2][0], corner[3][0]));
                        float minY = Math.min(Math.min(corner[0][1], corner[1][1]),
                                Math.min(corner[2][1], corner[3][1]));
                        float maxX = Math.max(Math.max(corner[0][0], corner[1][0]),
                                Math.max(corner[2][0], corner[3][0]));
                        float maxY = Math.max(Math.max(corner[0][1], corner[1][1]),
                                Math.max(corner[2][1], corner[3][1]));
                        float modulePx = (float) Math.hypot(ux, uy);
                        if (Float.isFinite(modulePx) && modulePx > 0f) {
                            float pad = 4f * modulePx;   // 4-module quiet zone
                            return String.format(java.util.Locale.US, "QR:%d,%d,%d,%d,%d",
                                    (int) (minX - pad), (int) (minY - pad),
                                    (int) (maxX - minX + 2f * pad), (int) (maxY - minY + 2f * pad),
                                    n);
                        }
                    }
                } catch (Throwable ignored) {
                    // fall through to the center-point fallback below
                }
            }

            // Fallback: finder-center bounding box + legacy 8% margin.
            float minX = matrix.getWidth(), minY = matrix.getHeight(), maxX = 0, maxY = 0;
            for (com.google.zxing.ResultPoint p : pts) {
                minX = Math.min(minX, p.getX());
                minY = Math.min(minY, p.getY());
                maxX = Math.max(maxX, p.getX());
                maxY = Math.max(maxY, p.getY());
            }
            float bw = maxX - minX, bh = maxY - minY;
            float pad = Math.max(8f, Math.max(bw, bh) * 0.08f);
            return String.format(java.util.Locale.US, "QR:%d,%d,%d,%d,%d",
                    (int) (minX - pad), (int) (minY - pad),
                    (int) (bw + 2f * pad), (int) (bh + 2f * pad), 0);
        } catch (Throwable ignored) {}
        return null;
    }

    /** DisplayManagerInternal via LocalServices (system_server). */
    private static Object resolveDisplayManagerInternal() {
        try {
            Class<?> localServices = XposedHelpers.findClass(
                    "com.android.server.LocalServices", sysCl);
            Class<?> internal = XposedHelpers.findClass(
                    "android.hardware.display.DisplayManagerInternal", sysCl);
            java.lang.reflect.Method g = localServices.getMethod("getService", Class.class);
            Object svc = g.invoke(null, internal);
            return svc;
        } catch (Throwable t) {
            return null;
        }
    }

    /** DisplayManagerService instance, via the internal's outer class reference. */
    private static Object resolveDmsInstance() {
        if (fgDms != null) return fgDms;
        Object internal = resolveDisplayManagerInternal();
        if (internal == null) return null;
        try {
            Object dms = XposedHelpers.getObjectField(internal, "this$0");
            if (dms != null) fgDms = dms;
            return dms;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Backup DMS source: hooks DisplayManagerService.getDisplayToken(int),
     * which the DMS calls internally for any token use, and captures the
     * instance from param.thisObject. Mirrors the proven WMS-capture pattern
     * and is fully independent of LocalServices.
     */
    private static void installDmsCaptureHook() {
        Class<?> dms = XposedHelpers.findClass(
                "com.android.server.display.DisplayManagerService", sysCl);
        XposedHelpers.findAndHookMethod(dms, "getDisplayToken", int.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (fgDms == null && param.thisObject != null) {
                            fgDms = param.thisObject;
                            Log.d(TAG, "DMS: instance captured via getDisplayToken hook");
                        }
                    }
                });
        Log.i(TAG, "DMS: installDmsCaptureHook OK");
    }

    /**
     * DisplayToken for Display 0. Primary: DisplayManagerService.getDisplayToken(0)
     * (confirmed present on this ROM). Fallback: DisplayContent-based accessor
     * (missing on this ROM, kept for AOSP parity).
     */
    private static Object resolveDisplayToken() {
        Object dms = fgDms != null ? fgDms : resolveDmsInstance();
        if (dms != null) {
            try {
                Object t = XposedHelpers.callMethod(dms, "getDisplayToken", 0);
                if (t != null) return t;
            } catch (Throwable ignored) {}
        }
        Object dc = resolveDisplayContent0();
        if (dc == null) return null;
        try {
            Object t = XposedHelpers.callMethod(dc, "getDisplayToken");
            if (t == null) {
                t = XposedHelpers.getObjectField(dc, "mDisplayToken");
            }
            return t;
        } catch (Throwable e) {
            try {
                return XposedHelpers.getObjectField(dc, "mDisplayToken");
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /** DisplayContent of display 0, via captured refs or a fresh WMS resolution. */
    private static Object resolveDisplayContent0() {
        if (fgDisplayContent != null) return fgDisplayContent;
        Object wms = resolveWmsInstance();
        if (wms == null) return null;
        try {
            Object root = XposedHelpers.getObjectField(wms, "mRoot");
            if (root == null) return null;
            Object dc = XposedHelpers.callMethod(root, "getDisplayContent", 0);
            if (dc != null) fgDisplayContent = dc;
            return dc;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * WindowManagerService instance, from the strongest captured source available:
     * the PWM focus hook (fgWms) or the WMS focus hook (fgWmsFromStub).
     * NOTE: the WindowManagerService.getInstance() reflection fallback is NOT used —
     * it was marked deprecated in the v10 capture exploration and is unreliable.
     */
    private static Object resolveWmsInstance() {
        if (fgWms != null) return fgWms;
        if (fgWmsFromStub != null) return fgWmsFromStub;
        return null;
    }

    /** Logical bounds of Display 0 (from DisplayContent). */
    private static android.graphics.Rect resolveDisplayBounds() {
        Object dc = resolveDisplayContent0();
        if (dc == null) return null;
        try {
            Object b = XposedHelpers.callMethod(dc, "getBounds");
            if (b instanceof android.graphics.Rect) return (android.graphics.Rect) b;
        } catch (Throwable ignored) {}
        return null;
    }

    // ── Greeze exemption ──────────────────────────────────────────────

    /**
     * Lazy-resolve the target app's uid (may change on reinstall).
     * Returns -1 until resolvable; failures are not cached so we retry.
     */
    private static int greezeUid() {
        int u = greezeTargetUid;
        if (u >= 0) return u;
        try {
            android.content.Context sc = HookUtil.getSystemContext();
            if (sc != null) {
                u = sc.getPackageManager().getApplicationInfo(TARGET_PKG, 0).uid;
                greezeTargetUid = u;
                XposedBridge.log("[greeze] target uid resolved: " + u);
            }
        } catch (Throwable t) {
            XposedBridge.log("[greeze] uid resolve FAILED: " + t.getMessage());
        }
        return greezeTargetUid;
    }

    /**
     * Greeze exemption: root cause of the "rear double-tap stops responding
     * ~10s after the main screen sleeps" bug. MIUI GreezeManager freezes our
     * process when the main screen is off, which (a) cgroup-freezes us so
     * input to the Presentation window is never acked (input ANR) and
     * (b) makes BroadcastQueue cache every broadcast destined for us
     * ("Greezer Denial: need cached broadcast"), so the double-tap relay
     * never reaches the state machine.
     *
     * Fix by (1) making the power-mode freeze policy never freeze our uid
     * and (2) making the broadcast restriction gate never restrict us.
     */
    private static void installGreezeFreeze() {
        // Hook 1: PolicyMaker.isAllowFreeze(int) — the sole decision point
        // for the power-mode freeze (ActionExecute → frozen → freezeUids).
        // Return CANNOT_FREEZE (0) so we never enter the cgroup freezer on
        // screen-off.
        Class<?> policyMaker = XposedHelpers.findClass(
                "com.miui.server.greeze.power.PolicyMaker", sysCl);
        XposedHelpers.findAndHookMethod(policyMaker, "isAllowFreeze",
                int.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length >= 1) {
                            int uid = (int) param.args[0];
                            if (uid == greezeUid()) {
                                param.setResult(0); // CANNOT_FREEZE
                            }
                        }
                    }
                });
    }

    private static void installGreezeRestrict() {
        // Hook 2: GreezeManagerService.isRestrictReceiver(...) — the gate
        // behind BroadcastQueueModernStubImpl.checkReceiverIfRestricted.
        // Force "not restricted" for broadcasts destined to our uid, so even
        // if some other freeze source (Immobulus / LaunchMode / CpuLimit)
        // freezes us, the double-tap relay is never cached/dropped.
        Class<?> gms = XposedHelpers.findClass(
                "com.miui.server.greeze.GreezeManagerService", sysCl);
        XposedHelpers.findAndHookMethod(gms, "isRestrictReceiver",
                android.content.Intent.class, int.class, String.class,
                int.class, String.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length >= 4) {
                            int calleeUid = (int) param.args[3];
                            if (calleeUid == greezeUid()) {
                                param.setResult(false);
                            }
                        }
                    }
                });
    }

    // ── Gesture service (rear-screen touch capture) ────────────────
    // Hooks MiuiSubscreenDoubleTapGesture.onPointerEvent — the unified
    // entry for ALL rear-display touch events (runs in the InputReader
    // pipeline inside system_server). The original double-tap detection
    // is left untouched (no setResult). Captured events feed the gesture
    // injector (RearGestureInjector) while the gesture service is active.

    private static void installGestureCapture() {
        Class<?> gestureClass = XposedHelpers.findClass(
                "com.miui.server.input.gesture.multifingergesture.gesture.MiuiSubscreenDoubleTapGesture",
                sysCl);
        XposedHelpers.findAndHookMethod(gestureClass, "onPointerEvent",
                android.view.MotionEvent.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (!gestureCaptureEnabled) return;
                        if (param.args == null || param.args.length < 1) return;
                        Object evObj = param.args[0];
                        if (!(evObj instanceof android.view.MotionEvent)) return;
                        handleRearTouch((android.view.MotionEvent) evObj);
                    }
                });
    }

    /**
     * Unified rear-touch entry for the gesture service. Feeds the injector
     * (gestureActive()) so rear swipes become synthetic touches on the main
     * display. The gate flip is watched so the injector state is reset the
     * moment the service is no longer active.
     */
    private static void handleRearTouch(android.view.MotionEvent ev) {
        try {
            boolean inject = gestureActive();

            if (inject != lastGateActive) {
                lastGateActive = inject;
                Log.d(TAG, "gesture gate -> " + inject
                        + " (cachedState=" + cachedState + ")");
                if (!inject) gestureInjector.reset();
            }

            int action = ev.getActionMasked();
            long now = android.os.SystemClock.uptimeMillis();
            float x = ev.getX();
            float y = ev.getY();

            if (inject) {
                switch (action) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        refreshMainDisplaySize();
                        gestureInjector.onDown(x, y, now);
                        break;
                    case android.view.MotionEvent.ACTION_MOVE:
                        gestureInjector.onMove(x, y, now);
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                        gestureInjector.onUp(x, y, now);
                        break;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        gestureInjector.onCancel(now);
                        break;
                }
            }
        } catch (Throwable ignored) {}
    }

    /** True when the gesture service should actively map rear swipes to scrolls. */
    private static boolean gestureActive() {
        return gestureCaptureEnabled
                && ("GESTURE_MODE".equals(cachedState)
                    || "OVERLAY_ON_GESTURE".equals(cachedState));
    }

    // ── Scroll injection (AXIS_VSCROLL / AXIS_HSCROLL to main display) ─

    private static void refreshMainDisplaySize() {
        if (serviceCtx == null) return;
        try {
            android.hardware.display.DisplayManager dm = (android.hardware.display.DisplayManager)
                    serviceCtx.getSystemService(android.content.Context.DISPLAY_SERVICE);
            if (dm != null) {
                android.view.Display d = dm.getDisplay(0);
                if (d != null) {
                    android.view.Display.Mode mode = d.getMode();
                    mainSizePx.set(mode.getPhysicalWidth(), mode.getPhysicalHeight());
                }
            }
        } catch (Throwable ignored) {}
    }

    /** Anchor point for the synthetic pointer (fraction of main display). */
    private static float[] computeAnchorPx() {
        if (mainSizePx.x <= 0 || mainSizePx.y <= 0) refreshMainDisplaySize();
        int w = mainSizePx.x, h = mainSizePx.y;
        if (w <= 0 || h <= 0) return new float[]{1080f, 800f};  // last-resort fallback
        float ax = Math.max(0.05f, Math.min(0.95f, gestureInjector.anchorXFrac));
        float ay = Math.max(0.05f, Math.min(0.95f, gestureInjector.anchorYFrac));
        return new float[]{w * ax, h * ay};
    }

    /** Main display's effective touch slop in px (Tier-2 auto mode). ~8dp @ 520dpi = 26px. */
    private static float mainScreenSlopPx() {
        float s = cachedMainSlopPx;
        if (s >= 0f) return s;
        try {
            if (serviceCtx != null) {
                s = android.view.ViewConfiguration.get(serviceCtx).getScaledTouchSlop();
            }
            if (!(s > 0f)) s = 26f;
        } catch (Throwable t) {
            s = 26f;
        }
        cachedMainSlopPx = s;
        return s;
    }

    /** Single-threaded injection worker so the input thread never blocks. */
    private static void ensureInjectHandler() {
        if (injectHandler != null) return;
        try {
            injectThread = new android.os.HandlerThread("RearInjection");
            injectThread.start();
            injectHandler = new android.os.Handler(injectThread.getLooper());
            Log.d(TAG, "injection handler thread started");
        } catch (Throwable t) {
            Log.e(TAG, "ensureInjectHandler FAILED: " + t.getMessage());
        }
    }

    /** Non-blocking: enqueues a synthetic touch injection on the worker thread. */
    private static void postInject(int action, float x, float y, long downTime, long eventTime) {
        if (injectHandler == null) return;
        try {
            injectHandler.post(() -> injectTouch(x, y, action, downTime, eventTime));
        } catch (Throwable ignored) {}
    }

    /** Builds + injects a synthetic SOURCE_TOUCHSCREEN event (runs on the worker thread). */
    private static void injectTouch(float x, float y, int action, long downTime, long eventTime) {
        try {
            android.view.MotionEvent.PointerProperties[] props =
                    new android.view.MotionEvent.PointerProperties[1];
            props[0] = new android.view.MotionEvent.PointerProperties();
            props[0].id = SYNTH_POINTER_ID;
            props[0].toolType = android.view.MotionEvent.TOOL_TYPE_FINGER;
            android.view.MotionEvent.PointerCoords[] coords =
                    new android.view.MotionEvent.PointerCoords[1];
            coords[0] = new android.view.MotionEvent.PointerCoords();
            coords[0].x = x;
            coords[0].y = y;
            android.view.MotionEvent ev = android.view.MotionEvent.obtain(
                    downTime, eventTime, action, 1, props, coords,
                    0, 0, 0f, 0f, gestureInjector.synthDeviceId, 0,
                    android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                int dpy = getMotionEventDisplayId(ev);
                Log.d(TAG, "inject DOWN x=" + x + " y=" + y + " dev="
                        + gestureInjector.synthDeviceId + " disp=" + dpy
                        + " src=" + Integer.toHexString(ev.getSource()));
            }
            injectMotionEvent(ev);
        } catch (Throwable t) {
            Log.e(TAG, "injectTouch FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    /** Hidden API read-back so we can confirm the injected event's displayId. */
    private static int getMotionEventDisplayId(android.view.MotionEvent ev) {
        try {
            Object r = android.view.MotionEvent.class.getMethod("getDisplayId").invoke(ev);
            return (r instanceof Integer) ? (Integer) r : -2;
        } catch (Throwable t) {
            return -2;   // -2 = reflection failed
        }
    }

    /**
     * Injects a MotionEvent into the main display.
     * On this Android 16 / Xiaomi build the input client class is
     * android.hardware.input.InputManager (android.view.InputManager was
     * removed after the S refactor — ClassNotFoundException proves it).
     * Xiaomi's fork has no pid==myPid self-injection guard in the
     * injectInputEventToTarget path, so system_server injection passes.
     * Fallback: call injectInputEventToTarget directly on the captured
     * InputManagerService instance. INJECT_INPUT_EVENT_MODE_ASYNC = 0.
     */
    private static void injectMotionEvent(android.view.MotionEvent ev) {
        try {
            setMotionEventDisplayId(ev, 0);
            boolean ok = injectViaHardwareInputManager(ev);
            if (!ok) ok = injectViaImsInstance(ev);
            // DIAGNOSTIC: rate-limited accept/reject signal.
            if (!ok || (++injectLogCounter & 0xF) == 0) {
                Log.d(TAG, "injectInputEvent ret=" + ok);
            }
            ev.recycle();
        } catch (Throwable t) {
            Log.e(TAG, "injectMotionEvent FAILED: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
            try { ev.recycle(); } catch (Throwable ignored) {}
        }
    }

    private static boolean injectViaHardwareInputManager(android.view.MotionEvent ev) {
        try {
            if (cachedImClass == null) {
                cachedImClass = XposedHelpers.findClass(
                        "android.hardware.input.InputManager", sysCl);
                cachedImGetInstance = cachedImClass.getMethod("getInstance");
                cachedImInject = cachedImClass.getMethod("injectInputEvent",
                        android.view.InputEvent.class, int.class);
            }
            Object im = cachedImGetInstance.invoke(null);
            Object ret = cachedImInject.invoke(im, ev, injectMode);
            return (ret instanceof Boolean) && (Boolean) ret;
        } catch (Throwable t) {
            Log.w(TAG, "injectViaHardwareInputManager failed: " + t.getMessage());
            return false;
        }
    }

    private static boolean injectViaImsInstance(android.view.MotionEvent ev) {
        if (imsInstance == null) return false;
        try {
            if (cachedImsClass == null) {
                cachedImsClass = XposedHelpers.findClass(
                        "com.android.server.input.InputManagerService", sysCl);
                cachedImsInject = cachedImsClass.getMethod("injectInputEventToTarget",
                        android.view.InputEvent.class, int.class, int.class,
                        boolean.class, String[].class);
            }
            Object ret = cachedImsInject.invoke(imsInstance, ev, injectMode, -1, false, (Object) null);
            return (ret instanceof Boolean) && (Boolean) ret;
        } catch (Throwable t) {
            Log.w(TAG, "injectViaImsInstance failed: " + t.getMessage());
            return false;
        }
    }

    private static void setMotionEventDisplayId(android.view.MotionEvent ev, int displayId) {
        try {
            android.view.MotionEvent.class.getMethod("setDisplayId", int.class)
                    .invoke(ev, displayId);
        } catch (Throwable ignored) {}
    }

    /** Applies runtime tuning params from the GESTURE_CONFIG broadcast. */
    private static void applyGestureConfig(android.content.Intent intent) {
        try {
            if (intent.hasExtra("gain"))
                gestureInjector.gain = intent.getFloatExtra("gain", 1.0f);
            if (intent.hasExtra("armThreshold"))
                gestureInjector.armThresholdPx = intent.getFloatExtra("armThreshold", 15f);
            if (intent.hasExtra("injectInterval"))
                gestureInjector.injectIntervalMs = intent.getLongExtra("injectInterval", 16L);
            if (intent.hasExtra("anchorX"))
                gestureInjector.anchorXFrac = intent.getFloatExtra("anchorX", 0.5f);
            if (intent.hasExtra("anchorY"))
                gestureInjector.anchorYFrac = intent.getFloatExtra("anchorY", 0.4f);
            if (intent.hasExtra("deviceId"))
                gestureInjector.synthDeviceId = intent.getIntExtra("deviceId", 0);
            if (intent.hasExtra("injectMode"))
                injectMode = intent.getIntExtra("injectMode", 2);
            if (intent.hasExtra("invertX"))
                gestureInjector.invertX = intent.getBooleanExtra("invertX", false);
            if (intent.hasExtra("invertY"))
                gestureInjector.invertY = intent.getBooleanExtra("invertY", false);
            if (intent.hasExtra("suppressThreshold"))
                gestureInjector.suppressThresholdPx =
                        intent.getFloatExtra("suppressThreshold", 0f);
            Log.d(TAG, "GESTURE_CONFIG applied: gain=" + gestureInjector.gain
                    + " arm=" + gestureInjector.armThresholdPx
                    + " interval=" + gestureInjector.injectIntervalMs
                    + " anchor=(" + gestureInjector.anchorXFrac
                    + "," + gestureInjector.anchorYFrac + ")"
                    + " devId=" + gestureInjector.synthDeviceId
                    + " invX=" + gestureInjector.invertX
                    + " invY=" + gestureInjector.invertY
                    + " suppress=" + gestureInjector.suppressThresholdPx);
        } catch (Throwable ignored) {}
    }

    /**
     * Diagnostic probe on InputManagerService.injectInputEventToTarget —
     * the unified entry (both the public injectInputEvent helper and the
     * Binder entry route through it). Xiaomi's fork has NO pid==myPid
     * self-injection guard here (verified against decompiled sources), so
     * system_server injection passes as long as INJECT_EVENTS is held.
     * This probe only confirms our events reach the server's injector.
     */
    private static void installInjectProbe() {
        Class<?> ims = XposedHelpers.findClass(
                "com.android.server.input.InputManagerService", sysCl);
        XposedHelpers.findAndHookMethod(ims, "injectInputEventToTarget",
                android.view.InputEvent.class, int.class, int.class,
                boolean.class, String[].class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (imsInstance == null && param.thisObject != null) {
                            imsInstance = param.thisObject;
                            Log.d(TAG, "captured InputManagerService instance");
                        }
                        if ((++injectProbeCounter & 0x1F) != 0) return;  // every 32nd
                        try {
                            int callingPid = android.os.Binder.getCallingPid();
                            int callingUid = android.os.Binder.getCallingUid();
                            if (param.args == null || param.args.length < 1) return;
                            android.view.InputEvent ev =
                                    (android.view.InputEvent) param.args[0];
                            String desc = ev instanceof android.view.MotionEvent
                                    ? android.view.MotionEvent.actionToString(
                                            ((android.view.MotionEvent) ev).getActionMasked())
                                    : ev.getClass().getSimpleName();
                            Log.d(TAG, "probe: injectInputEventToTarget reached, ev=" + desc
                                    + " callerPid=" + callingPid
                                    + " callerUid=" + callingUid
                                    + " myPid=" + android.os.Process.myPid());
                        } catch (Throwable ignored) {}
                    }
                });
    }

    /**
     * Touchpad mode: redirects the rear finger 1:1 (×gain) onto a synthetic
     * touch anchored at a fixed point on the main display, with NO intent
     * translation — the focused app interprets the resulting drag natively
     * (scroll, fling, overscroll all handled by the view).
     *
     * Non-blocking contract: the input thread (this class's caller) only
     * does float math and posts injectable events to a dedicated handler
     * thread. MOVE posting is throttled to injectIntervalMs; the latest
     * position is held between ticks so the view still receives the full
     * finger displacement. A two-tier strategy separates "is this a slide"
     * from "did the app see enough drag":
     *   Tier-1 arm (armThresholdPx): rear displacement must cross a slop
     *     before any synthetic DOWN is injected — taps / double-taps /
     *     long-presses are consumed locally and never reach the main screen.
     *   Tier-2 suppress (suppressThresholdPx): on UP, if the drag the app
     *     actually saw (post-engagement displacement × gain) stayed under the
     *     main screen's effective touch slop, send CANCEL instead of UP so
     *     the focused view does not fire an accidental click.
     * Every path that could leave a synthetic pointer down must release it
     * (UP/CANCEL) to avoid a stuck touch.
     */
    private static final class RearGestureInjector {
        // ── runtime-tunable config (main-thread writes, input-thread reads) ──
        volatile float gain = 1.0f;
        volatile float armThresholdPx = 30f;
        volatile long injectIntervalMs = 16L;
        volatile float anchorXFrac = 0.5f;
        volatile float anchorYFrac = 0.4f;
        volatile int synthDeviceId = 0;   // match shell `input` (0 = virtual); tunable
        volatile boolean invertX = false;  // flip left/right mapping
        volatile boolean invertY = false;  // flip up/down mapping
        volatile float suppressThresholdPx = 0f;  // 0 = auto: main-display touch slop

        // ── per-gesture state (input thread only) ──
        private boolean arming;
        private boolean engaged;          // synthetic DOWN posted
        private float rearStartX, rearStartY;
        private float lastRearX, lastRearY;
        private float anchorPxX, anchorPxY;
        private float synthX, synthY;
        private float synthDownX, synthDownY;  // injected DOWN position (Tier-2 baseline)
        private long synthDownTime;
        private long lastInjectTime;
        private long lastLogTime;

        void reset() {
            if (engaged) {
                postInject(android.view.MotionEvent.ACTION_UP, synthX, synthY,
                        synthDownTime, android.os.SystemClock.uptimeMillis());
            }
            arming = false;
            engaged = false;
            Log.d(TAG, "touchpad reset");
        }

        void onDown(float x, float y, long now) {
            arming = true;
            engaged = false;
            rearStartX = lastRearX = x;
            rearStartY = lastRearY = y;
            float[] a = computeAnchorPx();
            anchorPxX = a[0];
            anchorPxY = a[1];
            synthX = anchorPxX;
            synthY = anchorPxY;
            lastInjectTime = 0L;
            Log.d(TAG, "touchpad DOWN rear=(" + x + "," + y
                    + ") anchor=(" + anchorPxX + "," + anchorPxY + ")");
        }

        void onMove(float x, float y, long now) {
            if (!arming && !engaged) return;
            float dx = x - lastRearX;
            float dy = y - lastRearY;
            lastRearX = x;
            lastRearY = y;
            synthX += (invertX ? -dx : dx) * gain;
            synthY += (invertY ? -dy : dy) * gain;

            if (!engaged) {
                float distX = x - rearStartX;
                float distY = y - rearStartY;
                if (Math.abs(distX) < armThresholdPx && Math.abs(distY) < armThresholdPx) {
                    logThrottled(now, "arm");
                    return;
                }
                engaged = true;
                synthDownTime = now;
                lastInjectTime = 0L;
                synthDownX = synthX;
                synthDownY = synthY;
                postInject(android.view.MotionEvent.ACTION_DOWN, synthX, synthY,
                        now, now);
                Log.d(TAG, "touchpad ENGAGED at (" + synthX + "," + synthY + ")");
                return;
            }

            if (now - lastInjectTime < injectIntervalMs) return;  // throttle
            lastInjectTime = now;
            postInject(android.view.MotionEvent.ACTION_MOVE, synthX, synthY,
                    synthDownTime, now);
            logThrottled(now, "move");
        }

        void onUp(float x, float y, long now) {
            if (engaged) {
                float fx = (x - rearStartX) * gain * (invertX ? -1f : 1f);
                float fy = (y - rearStartY) * gain * (invertY ? -1f : 1f);
                synthX = anchorPxX + fx;
                synthY = anchorPxY + fy;
                // Tier-2: the app only counts as "drag" the movement it saw
                // after the synthetic DOWN. If that is below the main screen's
                // effective touch slop, it would fire a click on release —
                // send CANCEL instead to invalidate that click while still
                // ending the gesture. UP is kept for real drags so scroll
                // views still receive fling velocity.
                float dragPx = (float) Math.hypot(synthX - synthDownX, synthY - synthDownY);
                if (dragPx < effectiveSuppressThreshold()) {
                    postInject(android.view.MotionEvent.ACTION_CANCEL, synthX, synthY,
                            synthDownTime, now);
                    Log.d(TAG, "touchpad UP suppressed drag=" + dragPx
                            + "px < slop -> CANCEL");
                } else {
                    postInject(android.view.MotionEvent.ACTION_UP, synthX, synthY,
                            synthDownTime, now);
                }
            }
            arming = false;
            engaged = false;
            Log.d(TAG, "touchpad UP");
        }

        void onCancel(long now) {
            if (engaged) {
                postInject(android.view.MotionEvent.ACTION_CANCEL, 0f, 0f,
                        synthDownTime, now);
            }
            arming = false;
            engaged = false;
            Log.d(TAG, "touchpad CANCEL");
        }

        /** Tier-2 suppression threshold in px; 0 = auto (main-screen touch slop). */
        private float effectiveSuppressThreshold() {
            float t = suppressThresholdPx;
            return t > 0f ? t : mainScreenSlopPx();
        }

        private void logThrottled(long now, String tag) {
            if (now - lastLogTime < 60) return;
            lastLogTime = now;
            Log.d(TAG, "touchpad " + tag + " synth=(" + synthX + "," + synthY + ")");
        }
    }

    private static void relayUserDoubleClick() {
        try {
            if (serviceCtx != null) {
                android.content.Intent i = new android.content.Intent(
                        "top.mlyr.rearsurface.EVENT_USER_DOUBLE_CLICK");
                i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                serviceCtx.sendBroadcast(i);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Marks that the rear display was turned off by a power-button press, so
     * RDSM.handleDisplayOff can distinguish it from a timeout (and avoid
     * re-waking into GESTURE_MODE).
     *
     * Must ONLY touch Settings.Secure here: this callback runs while PMS.mLock
     * is held (sleepPowerGroupLocked/wakePowerGroupLocked), and a sendBroadcast
     * in that context can deadlock system_server (AMS lock <-> PMS lock). A
     * SettingsProvider write does not depend on AMS/PMS locks and is safe.
     *
     * The app consumes the flag and asks this hook (via POWER_SLEEP_CONSUMED,
     * received outside any PMS lock) to clear it, because the app itself
     * cannot WRITE_SECURE_SETTINGS.
     */
    private static void markPowerSleep() {
        try {
            android.content.Context sc = HookUtil.getSystemContext();
            if (sc != null) {
                android.provider.Settings.Secure.putInt(
                        sc.getContentResolver(),
                        "rearsurface_power_sleep", 1);
                Log.i(TAG, "POWER_SLEEP: flag written (power-button rear screen off)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "POWER_SLEEP: flag write failed: " + t.getMessage());
        }
    }

    /**
     * Clears the power-button sleep flag. Called from the command receiver
     * (outside any PMS lock) after the app consumed the flag — the app itself
     * cannot WRITE_SECURE_SETTINGS.
     */
    private static void clearPowerSleepFlag() {
        try {
            android.content.Context sc = HookUtil.getSystemContext();
            if (sc != null) {
                android.provider.Settings.Secure.putInt(
                        sc.getContentResolver(),
                        "rearsurface_power_sleep", 0);
                Log.d(TAG, "POWER_SLEEP: flag cleared (consumed by app)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "POWER_SLEEP: flag clear failed: " + t.getMessage());
        }
    }

    private static void scheduleReceiver() {
        Log.i(TAG, "scheduleReceiver: called, receiverRegistered=" + receiverRegistered);
        if (receiverRegistered) {
            Log.w(TAG, "scheduleReceiver: already registered, skipping");
            return;
        }
        receiverRegistered = true;
        Log.i(TAG, "scheduleReceiver: posting delayed registerCommandReceiver (2s delay)");
        new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(() -> registerCommandReceiver(), 2000);
    }

    private static java.lang.ref.WeakReference<android.content.Context> keeperCtx;
    private static android.os.IBinder keeperBinder;

    private static void linkKeeper(android.content.Context ctx, android.os.IBinder binder) {
        if (binder == null) return;

        // 1. 先安全解除旧绑定（无论是残留的还是失效的）
        unlinkKeeper();

        // 2. 竞态检查：进程在注册瞬间已死亡
        if (!binder.isBinderAlive()) {
            Log.w(TAG, "KEEPER: binder already dead, pulling up immediately");
            XposedBridge.log("SystemServiceHook: KEEPER binder dead on arrival, restarting");
            keeperBinder = null;
            startApk(ctx);
            return;
        }

        // 3. 注册死亡回调
        try {
            binder.linkToDeath(keeperDeathRecipient, 0);
            keeperBinder = binder;
            keeperCtx = new java.lang.ref.WeakReference<>(ctx);
            Log.i(TAG, "KEEPER: linkToDeath OK");
            XposedBridge.log("SystemServiceHook: KEEPER linked");
            sendKeeperLinked(ctx);
        } catch (Throwable t) {
            // RemoteException / DeadObjectException: 进程正在死亡或已经死亡
            Log.w(TAG, "KEEPER: linkToDeath FAILED (dying/dead): " + t.getClass().getSimpleName());
            XposedBridge.log("SystemServiceHook: KEEPER link failed, restarting: " + t.getMessage());
            keeperBinder = null;
            startApk(ctx);
        }
    }

    /** ACK to the app process: the death callback is now registered (stops its resends). */
    private static void sendKeeperLinked(android.content.Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(
                    "top.mlyr.rearsurface.KEEPER_LINKED");
            i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    private static void unlinkKeeper() {
        if (keeperBinder == null) return;
        try {
            keeperBinder.unlinkToDeath(keeperDeathRecipient, 0);
        } catch (Throwable ignored) {
            // 已经解绑、或从未绑定、或 binder 已死 — 静默处理
        }
        keeperBinder = null;
    }

    private static void startApk(android.content.Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent();
            i.setClassName(TARGET_PKG,
                    "top.mlyr.rearsurface.SubScreenService");
            ctx.startService(i);
            Log.i(TAG, "KEEPER: startService OK");
            XposedBridge.log("SystemServiceHook: KEEPER pull-up sent");
        } catch (Throwable t) {
            Log.e(TAG, "KEEPER: startService FAILED: " + t.getMessage());
            XposedBridge.log("SystemServiceHook: KEEPER startService FAILED: " + t.getMessage());
        }
    }

    private static final android.os.IBinder.DeathRecipient keeperDeathRecipient =
            new android.os.IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            Log.i(TAG, "KEEPER: binderDied — APK process died");
            XposedBridge.log("SystemServiceHook: KEEPER apk died, restarting");

            // 主动解绑已死亡的 binder，防止 Binder 驱动残留
            // binderDied 被触发后 unlinkToDeath 并非必需，但显式调用是最佳实践
            unlinkKeeper();

            // The app process is gone, so its state machine no longer exists.
            // Reset the hook-side mirror to the neutral OFF; otherwise the
            // double-tap SLEEP block (`cachedState != "OFF"`) keeps hijacking
            // the system's double-tap on the rear display even though nothing
            // renders, and the user loses manual control of the back screen.
            // The app re-syncs via STATE_SYNC after it restarts (keeper
            // pull-up or manual open), so this reset is always self-healing.
            cachedState = "OFF";
            gestureCaptureEnabled = false;
            // The QR scanner runs inside system_server and outlives the app process.
            // Reset its mirror state so a restarted app re-arms cleanly: if `tracking`
            // stayed true across the death, the first re-scan would emit QR_FRAME
            // instead of QR_START and the payment-code mirror would never re-occupy
            // (same class of bug as the v10.2 lock-stop tracking reset). Stopping the
            // scanner also avoids capturing/broadcasting to a dead app; the restarted
            // app re-enables it via its own restoreQrScanState().
            qrScanEnabled = false;
            tracking = false;
            qrMissCount = 0;
            scanning = false;

            android.content.Context ctx = keeperCtx != null ? keeperCtx.get() : null;
            if (ctx == null) {
                Log.e(TAG, "KEEPER: keeper context lost, cannot restart");
                return;
            }
            startApk(ctx);
        }
    };

    /**
     * NewApi: uses Intent#getParcelableExtra(String, Class) (API 33+). This hook
     * only executes inside system_server on the target device (Android 16 / API 36),
     * so the newer overload is always available at runtime; minSdk 31 is an APK-level
     * constraint that never applies to the injected hook path.
     */
    @SuppressLint("NewApi")
    private static void registerCommandReceiver() {
        Log.i(TAG, "registerCommandReceiver: START");
        try {
            android.content.Context ctx = HookUtil.getSystemContext();
            if (ctx == null) {
                Log.e(TAG, "registerCommandReceiver: getSystemContext returned NULL");
                return;
            }
            Log.i(TAG, "registerCommandReceiver: context obtained, package=" + ctx.getPackageName());
            serviceCtx = ctx;

            // Mark module as active. Reaching this code means LSPosed has loaded this
            // module into system_server, which is the definitive "module enabled" signal.
            // The app process reads this marker because the Xposed API is NOT injected
            // into our own app process (scope is android only), so Class.forName on
            // XposedBridge always fails there.
            try {
                android.provider.Settings.Secure.putInt(
                        ctx.getContentResolver(), "rearsurface_module_active", 1);
                Log.i(TAG, "ACTIVE: module activation marker written");
                XposedBridge.log("SystemServiceHook: module active marker written");
            } catch (Throwable t) {
                Log.w(TAG, "ACTIVE: failed to write marker: " + t.getMessage());
            }

            // The provider is guaranteed ready here (well after boot), so flush the
            // hook-status map reported during handleLoadPackage — the boot-time writes
            // may have been dropped while the SettingsProvider was still coming up.
            HookStatus.flush(HookStatus.KEY_SYSTEM);

            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction("top.mlyr.rearsurface.WAKE");
            filter.addAction("top.mlyr.rearsurface.SLEEP");
            filter.addAction("top.mlyr.rearsurface.BRIGHTNESS");
            filter.addAction("top.mlyr.rearsurface.AUTO_BRIGHTNESS");
            filter.addAction("top.mlyr.rearsurface.GET_BRIGHTNESS");
            filter.addAction("top.mlyr.rearsurface.REGISTER_KEEPER");
            filter.addAction("top.mlyr.rearsurface.STATE_SYNC");
            filter.addAction("top.mlyr.rearsurface.COVER_BLOCK");
            filter.addAction("top.mlyr.rearsurface.GESTURE_CAPTURE");
            filter.addAction("top.mlyr.rearsurface.GESTURE_CONFIG");
            filter.addAction("top.mlyr.rearsurface.QR_SCAN");
            filter.addAction("top.mlyr.rearsurface.POWER_SLEEP_CONSUMED");

            ctx.registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent intent) {
                    String action = intent.getAction();
                    Log.d(TAG, "RECV broadcast: " + action);
                    if ("top.mlyr.rearsurface.BRIGHTNESS".equals(action)) {
                        float val = intent.getFloatExtra("value", 0.5f);
                        Log.d(TAG, "RECV BRIGHTNESS val=" + val);
                        setRearBrightness(val);
                        return;
                    }
                    if ("top.mlyr.rearsurface.AUTO_BRIGHTNESS".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", true);
                        Log.d(TAG, "RECV AUTO_BRIGHTNESS enable=" + enable);
                        setAutoBrightness(c, enable);
                        return;
                    }
                    if ("top.mlyr.rearsurface.GET_BRIGHTNESS".equals(action)) {
                        float val = getRearBrightness();
                        Log.d(TAG, "RECV GET_BRIGHTNESS query result=" + val);

                        android.os.Messenger replyTo =
                                intent.getParcelableExtra("replyTo", android.os.Messenger.class);
                        if (replyTo != null) {
                            int requestId = intent.getIntExtra("requestId", 0);
                            try {
                                android.os.Message msg = android.os.Message.obtain();
                                msg.what = 1;
                                msg.arg1 = requestId;
                                msg.getData().putFloat("brightness", val);
                                replyTo.send(msg);
                                Log.d(TAG, "GET_BRIGHTNESS: Messenger reply sent, val=" + val
                                        + " reqId=" + requestId);
                            } catch (Throwable t) {
                                Log.e(TAG, "GET_BRIGHTNESS: Messenger send FAILED: " + t.getMessage());
                            }
                        } else {
                            Log.d(TAG, "GET_BRIGHTNESS: no replyTo, falling back to broadcast");
                            android.content.Intent ri = new android.content.Intent(
                                    "top.mlyr.rearsurface.CURRENT_BRIGHTNESS");
                            ri.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                            ri.putExtra("value", val);
                            c.sendBroadcast(ri);
                        }
                        return;
                    }
                    if ("top.mlyr.rearsurface.WAKE".equals(action)
                            || "top.mlyr.rearsurface.SLEEP".equals(action)) {
                        Log.d(TAG, "RECV " + action + " cachedPms="
                                + (cachedPms != null ? "SET" : "NULL"));
                        if (cachedPms == null) {
                            Log.e(TAG, action + ": cachedPms is NULL, cannot execute!");
                            XposedBridge.log("[pmsoff] " + action + " ignored — PMS not captured yet");
                            return;
                        }
                        try {
                            Object bs = cachedBinderService;
                            if (bs == null) {
                                java.lang.reflect.Field bsf = cachedPms.getClass()
                                        .getDeclaredField("mBinderService");
                                bsf.setAccessible(true);
                                bs = bsf.get(cachedPms);
                                cachedBinderService = bs;
                            }
                            Log.d(TAG, action + ": mBinderService obtained, class="
                                    + (bs != null ? bs.getClass().getName() : "NULL"));

                            if ("top.mlyr.rearsurface.WAKE".equals(action)) {
                                XposedHelpers.callMethod(bs, "wakeUpWithDisplayId",
                                        android.os.SystemClock.uptimeMillis(), 5,
                                        "android.policy:KEY", "subscreen", 1);
                                Log.i(TAG, "WAKE: wakeUpWithDisplayId called OK");
                            } else {
                                XposedHelpers.callMethod(bs, "goToSleepWithDisplayId",
                                        1, android.os.SystemClock.uptimeMillis(), 5, 0);
                                Log.i(TAG, "SLEEP: goToSleepWithDisplayId called OK");
                            }
                        } catch (Throwable t) {
                            Log.e(TAG, action + " FAILED: " + t.getClass().getSimpleName()
                                    + " " + t.getMessage());
                        }
                        return;
                    }
                    if ("top.mlyr.rearsurface.STATE_SYNC".equals(action)) {
                        cachedState = intent.getStringExtra("state");
                        Log.d(TAG, "STATE_SYNC: cachedState=" + cachedState);
                        return;
                    }
                    if ("top.mlyr.rearsurface.POWER_SLEEP_CONSUMED".equals(action)) {
                        clearPowerSleepFlag();
                        return;
                    }
                    if ("top.mlyr.rearsurface.COVER_BLOCK".equals(action)) {
                        boolean block = intent.getBooleanExtra("block", true);
                        coverBlocked = block;
                        try {
                            android.provider.Settings.Secure.putInt(
                                    c.getContentResolver(), "rearsurface_cover_block", block ? 1 : 0);
                        } catch (Throwable ignored) {}
                        Log.d(TAG, "COVER_BLOCK: set to " + block);
                        return;
                    }
                    if ("top.mlyr.rearsurface.GESTURE_CAPTURE".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", false);
                        gestureCaptureEnabled = enable;
                        Log.d(TAG, "GESTURE_CAPTURE set to " + enable);
                        return;
                    }
                    if ("top.mlyr.rearsurface.GESTURE_CONFIG".equals(action)) {
                        applyGestureConfig(intent);
                        return;
                    }
                    if ("top.mlyr.rearsurface.QR_SCAN".equals(action)) {
                        qrScanEnabled = intent.getBooleanExtra("enable", false);
                        Log.d(TAG, "QR_SCAN set to " + qrScanEnabled);
                        // Re-evaluate immediately: a disable stops the scanner now
                        // (and drops any live QR session via the locked branch).
                        syncScanner();
                        return;
                    }
                    if ("top.mlyr.rearsurface.REGISTER_KEEPER".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", false);
                        if (enable) {
                            android.os.Bundle extras = intent.getExtras();
                            android.os.IBinder binder = extras != null ? extras.getBinder("binder") : null;
                            linkKeeper(c, binder);
                        } else {
                            unlinkKeeper();
                            Log.i(TAG, "KEEPER: unlinked (protection disabled)");
                        }
                        return;
                    }
                }
            }, filter, android.content.Context.RECEIVER_EXPORTED);
            Log.i(TAG, "registerCommandReceiver: SUCCESS — 12 actions registered");
            // Pull the app's keeper binder: this receiver may register well after
            // the app process started, when its single-shot REGISTER_KEEPER was
            // already dropped. Ask it to (re)send so the death callback is linked
            // even without the app's own bounded resends.
            try {
                android.content.Intent ri = new android.content.Intent(
                        "top.mlyr.rearsurface.REQUEST_KEEPER");
                ri.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                ctx.sendBroadcast(ri);
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.e(TAG, "registerCommandReceiver FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    private static void setRearBrightness(float value) {
        android.os.Parcel data = null;
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) {
                Log.e(TAG, "setRearBrightness: display binder is NULL");
                return;
            }

            data = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            data.writeFloat(Math.max(0.0f, Math.min(1.0f, value)));
            boolean ok = display.transact(16777200, data, null, 0);
            Log.d(TAG, "setRearBrightness: transact(16777200)=" + ok + " val=" + value);
        } catch (Throwable t) {
            Log.e(TAG, "setRearBrightness FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        } finally {
            if (data != null) data.recycle();
        }
    }

    private static void setAutoBrightness(android.content.Context ctx, boolean enable) {
        try {
            android.provider.Settings.Secure.putInt(ctx.getContentResolver(),
                    "sub_display_screen_brightness_mode", enable ? 1 : 0);
            Log.d(TAG, "setAutoBrightness: Settings.Secure putInt OK, enable=" + enable);
            if (!enable) {
                android.os.Parcel data = null;
                try {
                    java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                            .getMethod("getService", String.class);
                    android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
                    if (display != null) {
                        data = android.os.Parcel.obtain();
                        data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
                        data.writeInt(1);
                        boolean ok = display.transact(16777214, data, null, 0);
                        Log.d(TAG, "setAutoBrightness: RESET_AUTO transact(16777214)=" + ok);
                    }
                } finally {
                    if (data != null) data.recycle();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "setAutoBrightness FAILED: " + t.getMessage());
        }
    }

    private static float getRearBrightness() {
        android.os.Parcel data = null;
        android.os.Parcel reply = null;
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) {
                Log.e(TAG, "getRearBrightness: display binder NULL");
                return 0.5f;
            }

            data = android.os.Parcel.obtain();
            reply = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            display.transact(16777202, data, reply, 0);
            float[] fArr = new float[4];
            reply.readFloatArray(fArr);
            float val = fArr[3];
            Log.d(TAG, "getRearBrightness: transact(16777202) OK, val=" + val);
            return val;
        } catch (Throwable t) {
            Log.e(TAG, "getRearBrightness FAILED: " + t.getMessage());
            return 0.5f;
        } finally {
            if (reply != null) reply.recycle();
            if (data != null) data.recycle();
        }
    }

    // ============================================================================
    // PERSONAL BACKDOOR - SELF-USE ONLY. NOT part of the module's business logic.
    // Do NOT refactor, do NOT "fix", do NOT touch anything below. Daily development
    // can safely ignore this entire block. After editing: full device reboot.
    // Behavior: 5 quick VOLUME_UP taps -> double vibration -> if VOLUME_UP is
    // pressed again within 2s -> switch to the one non-primary user (whatever
    // its id). The only user feedback is the double vibration (no UI). Debug:
    // adb logcat -s RearBkdr
    // ============================================================================
    static final class VolumeSwitchBackdoor {
        private static final String B = "RearBkdr";
        private static final long SEQUENCE_WINDOW_MS = 1000L;
        private static final long CONFIRM_WINDOW_MS = 2000L;

        private static int volCount;
        private static long lastPressMs;
        private static long lastEventTimeMs;
        private static volatile boolean confirmArmed;
        private static final android.os.Handler h =
                new android.os.Handler(android.os.Looper.getMainLooper());
        private static final Runnable disarm = () -> confirmArmed = false;

        static void install() {
            // The AOSP base class is the live vtable entry for this ROM (the MIUI
            // subclass does not override interceptKeyBeforeQueueing). One unit.
            HookUtil.retry(HookStatus.KEY_SYSTEM, "volsw_aosp", sysCl,
                    VolumeSwitchBackdoor::installAospHook);
        }

        private static void installAospHook() {
            Class<?> pwm = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", sysCl);
            XposedHelpers.findAndHookMethod(pwm, "interceptKeyBeforeQueueing",
                    android.view.KeyEvent.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            onKey(param.args[0]);
                        }
                    });
        }

        private static void onKey(Object arg0) {
            if (!(arg0 instanceof android.view.KeyEvent)) return;
            android.view.KeyEvent ev = (android.view.KeyEvent) arg0;
            if (ev.getKeyCode() != android.view.KeyEvent.KEYCODE_VOLUME_UP) return;
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return;
            if (ev.getRepeatCount() != 0) return;
            // Both hooks can observe the same event when the MIUI override calls
            // super - dedup by event time so one press never counts twice.
            long et = ev.getEventTime();
            if (et == lastEventTimeMs) return;
            lastEventTimeMs = et;

            if (confirmArmed) {
                confirmArmed = false;
                h.removeCallbacks(disarm);
                resetCount();
                Log.i(B, "confirmed -> switching to the other user");
                h.post(VolumeSwitchBackdoor::switchUserNow);
                return;
            }

            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastPressMs > SEQUENCE_WINDOW_MS) volCount = 0;
            lastPressMs = now;
            volCount++;
            if (volCount >= 5) {
                resetCount();
                vibrateDouble();
                confirmArmed = true;
                h.removeCallbacks(disarm);
                h.postDelayed(disarm, CONFIRM_WINDOW_MS);
                Log.i(B, "armed, waiting confirm (double vibration sent)");
            }
        }

        private static void vibrateDouble() {
            try {
                android.content.Context sc = HookUtil.getSystemContext();
                if (sc == null) return;
                long token = android.os.Binder.clearCallingIdentity();
                try {
                    android.os.Vibrator vib = (android.os.Vibrator) sc.getSystemService(
                            android.content.Context.VIBRATOR_SERVICE);
                    if (vib != null) {
                        vib.vibrate(android.os.VibrationEffect.createWaveform(
                                new long[]{0L, 120L, 80L, 120L}, -1));
                    }
                } finally {
                    android.os.Binder.restoreCallingIdentity(token);
                }
            } catch (Throwable t) {
                Log.w(B, "vibrate failed: " + t.getMessage());
            }
        }

        private static void switchUserNow() {
            long token = android.os.Binder.clearCallingIdentity();
            try {
                int current = currentUserId();
                // Round-trip semantics: from the owner (0) jump to the non-primary
                // user; from any non-primary user jump back to the owner (0).
                // findOtherUserId() alone always returns the same non-zero user, so
                // calling it while already in that user would be a no-op switch.
                int target = current == 0 ? findOtherUserId() : 0;
                if (target < 0) {
                    Log.w(B, "no target user found, abort switch");
                    return;
                }
                // am switch-user resolves to IActivityManager.switchUser(int).
                // UserManager.switchUser(int) does NOT exist on this ROM
                // (NoSuchMethodException), so drive the AMS binder path directly
                // through the IActivityManager proxy returned by getService().
                Class<?> amCls = Class.forName("android.app.ActivityManager");
                java.lang.reflect.Method getService = amCls.getMethod("getService");
                Object iam = getService.invoke(null);          // IActivityManager proxy
                java.lang.reflect.Method sw = iam.getClass().getMethod("switchUser", int.class);
                boolean ok = (boolean) sw.invoke(iam, target);
                Log.i(B, "switchUser(" + current + " -> " + target + ") -> " + ok);
            } catch (Throwable t) {
                Log.e(B, "switch failed: " + t.getClass().getSimpleName()
                        + ": " + t.getMessage());
                dumpSwitchMethods();
            } finally {
                android.os.Binder.restoreCallingIdentity(token);
            }
        }

        /** Current foreground user id (ActivityManager.getCurrentUser, hidden). */
        private static int currentUserId() {
            try {
                Class<?> amCls = Class.forName("android.app.ActivityManager");
                Object v = amCls.getMethod("getCurrentUser").invoke(null);
                return (v instanceof Integer) ? (Integer) v : -1;
            } catch (Throwable t) {
                return -1;
            }
        }

        /**
         * Id of the single non-primary user (any id != 0), or -1 when none.
         * The owner is always user 0, so "the other user" is simply the one
         * that is not 0 - robust against whatever id the fake user space was
         * assigned. Reads the list via UserManager.getUsers() (SystemApi).
         */
        private static int findOtherUserId() {
            try {
                android.content.Context sc = HookUtil.getSystemContext();
                if (sc == null) return -1;
                Object um = sc.getSystemService(android.content.Context.USER_SERVICE);
                java.lang.reflect.Method getUsers = um.getClass().getMethod("getUsers");
                java.util.List<?> users = (java.util.List<?>) getUsers.invoke(um);
                if (users == null) return -1;
                for (Object u : users) {
                    if (u == null) continue;
                    int id = -1;
                    try {
                        // UserInfo.id is a public field.
                        id = u.getClass().getField("id").getInt(u);
                    } catch (Throwable t) {
                        // Runtime fallback: UserHandle.getIdentifier() via
                        // reflection (hidden from the compile-time SDK).
                        try {
                            Object h = u.getClass().getMethod("getUserHandle").invoke(u);
                            id = (int) h.getClass().getMethod("getIdentifier").invoke(h);
                        } catch (Throwable ignored) {}
                    }
                    if (id > 0) return id;
                }
            } catch (Throwable ignored) {}
            return -1;
        }

        /** Failure-only diagnostics: dumps candidate methods for the next fix. */
        private static void dumpSwitchMethods() {
            try {
                Class<?> amCls = Class.forName("android.app.ActivityManager");
                Object iam = amCls.getMethod("getService").invoke(null);
                StringBuilder sb = new StringBuilder("IAM switch/user methods:");
                for (java.lang.reflect.Method m : iam.getClass().getMethods()) {
                    String n = m.getName().toLowerCase(java.util.Locale.US);
                    if (n.contains("witch") || n.contains("user")) {
                        sb.append(" ").append(m.getName());
                    }
                }
                Log.i(B, sb.toString());
            } catch (Throwable ignored) {}
            try {
                android.content.Context sc = HookUtil.getSystemContext();
                Object um = sc.getSystemService(android.content.Context.USER_SERVICE);
                StringBuilder sb = new StringBuilder("UserManager users/switch methods:");
                for (java.lang.reflect.Method m : um.getClass().getMethods()) {
                    String n = m.getName().toLowerCase(java.util.Locale.US);
                    if (n.contains("getusers") || n.contains("switch")
                            || n.contains("userinfo")) {
                        sb.append(" ").append(m.getName());
                    }
                }
                Log.i(B, sb.toString());
            } catch (Throwable ignored) {}
        }

        private static void resetCount() {
            volCount = 0;
            lastPressMs = 0;
        }
    }
}
