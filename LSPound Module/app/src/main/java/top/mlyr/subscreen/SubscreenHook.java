package top.mlyr.subscreen;

import android.util.Log;

import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SubscreenHook implements IXposedHookLoadPackage {

    private static final String TAG = "SubscreenHook";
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
    private static final String TARGET_PKG = "top.mlyr.subscreencenter";
    private static volatile int greezeTargetUid = -1;

    // ── Gesture capture (rear-screen touch observation) ────────────
    private static volatile boolean gestureCaptureEnabled = false;
    private static volatile boolean gestureTracking = false;
    private static float gestureStartX, gestureStartY;
    private static long gestureStartTime;
    private static long lastMoveSent;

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

    // Cached reflection (avoid per-event lookups on the hot path).
    private static Class<?> cachedImClass;
    private static java.lang.reflect.Method cachedImGetInstance;
    private static java.lang.reflect.Method cachedImInject;
    private static Class<?> cachedImsClass;
    private static java.lang.reflect.Method cachedImsInject;

    static {
        XposedBridge.log("SubscreenHook loaded successfully");
        Log.i(TAG, "===== SubscreenHook static init =====");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        // v9.2 exploration: hook the official Settings app home page to inspect
        // the "妙想背屏" (subscreen) entry. Diagnostic only — dumps the header list.
        if ("com.android.settings".equals(lpparam.packageName)) {
            Log.i(TAG, "handleLoadPackage: entering com.android.settings (v9.2 hijack)");
            installSettingsHomeHijack(lpparam.classLoader);
            return;
        }

        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        Log.i(TAG, "handleLoadPackage: entering system_server, classLoader="
                + (lpparam.classLoader != null ? lpparam.classLoader.toString() : "null"));
        sysCl = lpparam.classLoader;

        try {
            Class<?> stubIface = XposedHelpers.findClass(
                    "com.android.server.wm.WindowManagerServiceStub",
                    lpparam.classLoader);

            Object stubInstance;
            try {
                stubInstance = XposedHelpers.callStaticMethod(stubIface, "get");
            } catch (Throwable t) {
                stubInstance = XposedHelpers.getStaticObjectField(stubIface, "sInstance");
            }
            Class<?> implClass = stubInstance.getClass();

            if (implClass == stubIface) {
                Log.w(TAG, "WMS stub: no vendor impl found (implClass == stubIface)");
                return;
            }
            Log.i(TAG, "WMS stub: vendor impl found: " + implClass.getName());

            Class<?> layoutParamsClass = XposedHelpers.findClass(
                    "android.view.WindowManager$LayoutParams",
                    lpparam.classLoader);

            try {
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
                Log.i(TAG, "Hook installed: addWindowBegin");
            } catch (NoSuchMethodError e) {
                Log.w(TAG, "Hook SKIP: addWindowBegin not found");
            }

            try {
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
                                if (!"top.mlyr.subscreencenter".equals(pkg)) {
                                    return;
                                }

                                param.setResult(true);
                            }
                        });
                Log.i(TAG, "Hook installed: hasPermission");
            } catch (NoSuchMethodError e) {
                Log.w(TAG, "Hook SKIP: hasPermission not found");
            }

            try {
                Class<?> pmsClass = XposedHelpers.findClass(
                        "com.android.server.power.PowerManagerService",
                        lpparam.classLoader);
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
                                    XposedBridge.log("SubscreenHook: PMS captured via handleDualScreenCoverEvent");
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
                Log.i(TAG, "Hook installed: PMS.handleDualScreenCoverEvent");
            } catch (Throwable t) {
                Log.e(TAG, "PMS hook FAILED: " + t.getClass().getSimpleName()
                        + " " + t.getMessage());
                XposedBridge.log("SubscreenHook: PMS init FAILED: " + t.getClass().getSimpleName());
            }

            // Hook BinderService — intercept system-initiated double-tap sleep & wake
            // on Display #1. Block the system action and relay a UserDoubleClick event
            // to the state machine. Our own power calls (reason=5) pass through.
            try {
                Class<?> binderSvc = XposedHelpers.findClass(
                        "com.android.server.power.PowerManagerService$BinderService",
                        lpparam.classLoader);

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
                Log.i(TAG, "Hook installed: goToSleepWithDisplayId (UserDoubleClick relay)");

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
                Log.i(TAG, "Hook installed: wakeUpWithDisplayId (UserDoubleClick relay)");
            } catch (Throwable t) {
                Log.w(TAG, "Hook SKIP BinderService double-click relay: " + t.getMessage());
            }

            // Lock our app process via MIUI's ProcessPolicy to prevent
            // standby-bucket degradation when the main screen is off.
            try {
                Class<?> ppClass = XposedHelpers.findClass(
                        "com.android.server.am.ProcessPolicy",
                        lpparam.classLoader);
                XposedHelpers.findAndHookMethod(ppClass, "systemReady",
                        android.content.Context.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                try {
                                    XposedHelpers.callMethod(param.thisObject,
                                            "updateApplicationLockedState",
                                            "top.mlyr.subscreencenter", -100, true);
                                    Object list = XposedHelpers.callMethod(param.thisObject,
                                            "getLockedApplication", -100);
                                    XposedBridge.log(
                                            "[whitelist] process locked. lockedApps=" + list);
                                } catch (Throwable ignored) {}
                            }
                        });
                XposedBridge.log("[whitelist] hook installed: ProcessPolicy.systemReady");
            } catch (Throwable t) {
                XposedBridge.log("[whitelist] hook FAILED: " + t.getMessage());
            }

            // ── Disable rear screen cover (back screen protection) ──────────
            try {
                try {
                    Class<?> atClass = Class.forName("android.app.ActivityThread");
                    Object atObj = atClass.getMethod("currentActivityThread").invoke(null);
                    android.content.Context sysCtx = (android.content.Context)
                            atClass.getMethod("getSystemContext").invoke(atObj);
                    coverBlocked = android.provider.Settings.Secure.getInt(
                            sysCtx.getContentResolver(), "subscreen_cover_block", 1) == 1;
                    Log.i(TAG, "COVER: initial value read, coverBlocked=" + coverBlocked);
                } catch (Throwable t) {
                    coverBlocked = true;
                    Log.w(TAG, "COVER: failed to read initial, defaulting true");
                }

                Class<?> dscm = XposedHelpers.findClass(
                        "com.android.server.power.DualScreenCoverManager",
                        lpparam.classLoader);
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
                Log.i(TAG, "Hook installed: DSCM.showCoverView");
            } catch (Throwable t) {
                Log.w(TAG, "Hook SKIP showCoverView: " + t.getMessage());
            }

            // ── procState / adj guard ─────────────────────────────────────
            // Force our process to FOREGROUND_SERVICE so broadcasts are delivered
            // immediately (not batched) and cgroup placement stays front-of-house.
            // Hooks are scoped to our package only; non-matching calls cost a
            // reference comparison (no reflection, no allocation).
            installProcessStateGuard(lpparam.classLoader);
            installGreezeExemptHooks(lpparam.classLoader);
            installGestureCaptureHook(lpparam.classLoader);
            installScrollInjectionHook(lpparam.classLoader);
            ensureInjectHandler();

            // Mark module active. Reaching here means LSPosed loaded this module into
            // system_server (the definitive enabled signal). The app process can't detect
            // this via Class.forName(XposedBridge) because LSPosed only injects the Xposed
            // API into processes covered by a module scope (ours is android only).
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object atObj = at.getMethod("currentActivityThread").invoke(null);
                android.content.Context sc = (android.content.Context)
                        at.getMethod("getSystemContext").invoke(atObj);
                android.provider.Settings.Secure.putInt(
                        sc.getContentResolver(), "subscreen_module_active", 1);
                Log.i(TAG, "ACTIVE: module activation marker written (handleLoadPackage)");
                XposedBridge.log("SubscreenHook: module active marker written (handleLoadPackage)");
            } catch (Throwable t) {
                Log.w(TAG, "ACTIVE: marker write failed in handleLoadPackage: " + t.getMessage());
            }

            Log.i(TAG, "handleLoadPackage: ALL HOOKS DONE. cachedPms="
                    + (cachedPms != null ? "SET" : "NULL")
                    + " receiverRegistered=" + receiverRegistered);

            // Boot pull-up disabled due to crash loop risk
            // try {
            //     Class<?> at = Class.forName("android.app.ActivityThread");
            //     ...
            // } catch (Throwable t) { ... }

        } catch (Throwable t) {
            Log.e(TAG, "handleLoadPackage OUTER FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    /**
     * Keep our process at PROCESS_STATE_FOREGROUND_SERVICE and low OOM adj
     * so that broadcasts are delivered immediately and the cgroup stays active.
     * Minimal overhead: a volatile reference comparison on every call;
     * reflection-only on first-match (cached thereafter).
     */
    private static void installProcessStateGuard(ClassLoader cl) {
        // ── procState hook (for LMKD / cgroup) ──────────────────────
        try {
            Class<?> psr = XposedHelpers.findClass(
                    "com.android.server.am.ProcessStateRecord", cl);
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
                                if ("top.mlyr.subscreencenter".equals(name)) {
                                    cachedPsr = self;
                                    XposedBridge.log(
                                            "[procguard] cached ProcessStateRecord for " + name);
                                    int v = (int) param.args[0];
                                    if (v > 4) param.args[0] = 4;
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
            XposedBridge.log("[procguard] setCurProcState hook installed");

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
            XposedBridge.log("[procguard] setSetProcState hook installed");
        } catch (Throwable t) {
            XposedBridge.log("[procguard] procState hooks FAILED: " + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
        }

        // ── adj hook ──────────────────────────────────────────────────
        try {
            Class<?> psr = XposedHelpers.findClass(
                    "com.android.server.am.ProcessStateRecord", cl);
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
            XposedBridge.log("[procguard] setCurAdj hook installed");
        } catch (Throwable t) {
            XposedBridge.log("[procguard] setCurAdj FAILED: " + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
        }
    }

    /**
     * Lazy-resolve the target app's uid (may change on reinstall).
     * Returns -1 until resolvable; failures are not cached so we retry.
     */
    private static int greezeUid() {
        int u = greezeTargetUid;
        if (u >= 0) return u;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context sc = (android.content.Context)
                    at.getMethod("getSystemContext").invoke(atObj);
            u = sc.getPackageManager().getApplicationInfo(TARGET_PKG, 0).uid;
            greezeTargetUid = u;
            XposedBridge.log("[greeze] target uid resolved: " + u);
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
    private static void installGreezeExemptHooks(ClassLoader cl) {
        // Hook 1: PolicyMaker.isAllowFreeze(int) — the sole decision point
        // for the power-mode freeze (ActionExecute → frozen → freezeUids).
        // Return CANNOT_FREEZE (0) so we never enter the cgroup freezer on
        // screen-off.
        try {
            Class<?> policyMaker = XposedHelpers.findClass(
                    "com.miui.server.greeze.power.PolicyMaker", cl);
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
            XposedBridge.log("[greeze] hook installed: PolicyMaker.isAllowFreeze");
        } catch (Throwable t) {
            XposedBridge.log("[greeze] PolicyMaker.isAllowFreeze hook FAILED: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
        }

        // Hook 2: GreezeManagerService.isRestrictReceiver(...) — the gate
        // behind BroadcastQueueModernStubImpl.checkReceiverIfRestricted.
        // Force "not restricted" for broadcasts destined to our uid, so even
        // if some other freeze source (Immobulus / LaunchMode / CpuLimit)
        // freezes us, the double-tap relay is never cached/dropped.
        try {
            Class<?> gms = XposedHelpers.findClass(
                    "com.miui.server.greeze.GreezeManagerService", cl);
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
            XposedBridge.log("[greeze] hook installed: GreezeManagerService.isRestrictReceiver");
        } catch (Throwable t) {
            XposedBridge.log("[greeze] isRestrictReceiver hook FAILED: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    // ── v9.2: hijack the "妙想背屏" settings entry ────────────────
    // Clicking the entry deep-links to ThemeManager via
    //   Intent { act=miui.intent.action.rearscreen_setting pkg=com.android.thememanager }
    // (verified on-device). Redirect that launch to our config screen by
    // swapping the Intent at Activity.startActivity* in the settings process.

    private static final String REARSCREEN_ACTION = "miui.intent.action.rearscreen_setting";
    private static boolean rearscreenRedirectLogged = false;
    private static final String SUBSCREEN_FRAGMENT =
            "com.android.settings.subscreen.MiuiSubScreenSettings";
    private static final String SUBSCREEN_NEW_TITLE = "背屏设置";
    private static boolean rearscreenRenamedLogged = false;

    private static void installSettingsHomeHijack(ClassLoader cl) {
        retryHook("[v92]", cl, () -> {
            // Rename the official entry: "妙想背屏" -> "背屏设置".
            try {
                Class<?> miuiSettings = XposedHelpers.findClass(
                        "com.android.settings.MiuiSettings", cl);
                XposedHelpers.findAndHookMethod(miuiSettings, "updateHeaderList",
                        List.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                renameSubScreenHeader(param.args[0]);
                            }
                        });
                XposedBridge.log("[v92] hooked MiuiSettings.updateHeaderList (rename)");
            } catch (Throwable t) {
                XposedBridge.log("[v92] updateHeaderList rename hook skip: " + t.getMessage());
            }

            // Redirect the deep-link launch to our config screen.
            try {
                XposedHelpers.findAndHookMethod(android.app.Activity.class,
                        "startActivityForResult", android.content.Intent.class,
                        int.class, android.os.Bundle.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                redirectRearScreenIntent(param);
                            }
                        });
                XposedBridge.log("[v92] hooked Activity.startActivityForResult(Intent,int,Bundle)");
            } catch (Throwable t) {
                XposedBridge.log("[v92] startActivityForResult hook skip: " + t.getMessage());
            }
            try {
                XposedHelpers.findAndHookMethod(android.app.Activity.class,
                        "startActivity", android.content.Intent.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                redirectRearScreenIntent(param);
                            }
                        });
                XposedBridge.log("[v92] hooked Activity.startActivity(Intent)");
            } catch (Throwable t) {
                XposedBridge.log("[v92] startActivity(Intent) hook skip: " + t.getMessage());
            }
            try {
                XposedHelpers.findAndHookMethod(android.app.Activity.class,
                        "startActivity", android.content.Intent.class,
                        android.os.Bundle.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                redirectRearScreenIntent(param);
                            }
                        });
                XposedBridge.log("[v92] hooked Activity.startActivity(Intent,Bundle)");
            } catch (Throwable t) {
                XposedBridge.log("[v92] startActivity(Intent,Bundle) hook skip: " + t.getMessage());
            }
        });
    }

    private static void redirectRearScreenIntent(XC_MethodHook.MethodHookParam param) {
        try {
            if (param.args == null || param.args.length < 1) return;
            Object target = param.args[0];
            if (!(target instanceof android.content.Intent)) return;
            android.content.Intent i = (android.content.Intent) target;
            if (!REARSCREEN_ACTION.equals(i.getAction())) return;

            android.content.Intent redirect = new android.content.Intent();
            redirect.setClassName("top.mlyr.subscreencenter",
                    "top.mlyr.subscreen.MainActivity");
            redirect.putExtra("open_tab", "config");
            redirect.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            param.args[0] = redirect;

            if (!rearscreenRedirectLogged) {
                rearscreenRedirectLogged = true;
                XposedBridge.log("[v92] REDIRECTED miui.intent.action.rearscreen_setting"
                        + " (pkg=" + i.getPackage() + ") -> our config screen");
            }
        } catch (Throwable t) {
            XposedBridge.log("[v92] redirect failed: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    /**
     * Rename the official "妙想背屏" header to "背屏设置". The header's title
     * is a resource id (titleRes), so we set the CharSequence `title` field
     * (which takes precedence in the list adapter) and zero the resource id.
     */
    private static void renameSubScreenHeader(Object listObj) {
        if (!(listObj instanceof List)) return;
        for (Object h : (List<?>) listObj) {
            if (h == null) continue;
            try {
                Object frag = XposedHelpers.getObjectField(h, "fragment");
                if (!SUBSCREEN_FRAGMENT.equals(frag)) continue;
                setInstanceField(h, "title", SUBSCREEN_NEW_TITLE);
                setInstanceField(h, "titleRes", 0);
                if (!rearscreenRenamedLogged) {
                    rearscreenRenamedLogged = true;
                    XposedBridge.log("[v92] RENAMED 妙想背屏 -> " + SUBSCREEN_NEW_TITLE
                            + " (header id=" + XposedHelpers.getObjectField(h, "id") + ")");
                }
                return;
            } catch (Throwable t) {
                XposedBridge.log("[v92] rename failed on a header: "
                        + t.getClass().getSimpleName() + " " + t.getMessage());
            }
        }
    }

    private static java.lang.reflect.Field findFieldRecursive(Class<?> clazz, String name)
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

    private static void setInstanceField(Object obj, String name, Object value) {
        try {
            findFieldRecursive(obj.getClass(), name).set(obj, value);
        } catch (Throwable t) {
            XposedBridge.log("[v92] setInstanceField(" + name + ") failed: "
                    + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    // ── Gesture capture (rear-screen touch observation) ─────────────
    // Hooks MiuiSubscreenDoubleTapGesture.onPointerEvent — the unified
    // entry for ALL rear-display touch events (runs in the InputReader
    // pipeline inside system_server). Observation only: the original
    // double-tap detection is left untouched (no setResult). Captured
    // events are relayed to the app process as GESTURE_EVENT broadcasts
    // so the MainActivity log area can display live touch data while we
    // explore the gesture-service pipeline.
    private static void installGestureCaptureHook(ClassLoader cl) {
        hookGestureCapture(cl, 0);
    }

    private static void hookGestureCapture(ClassLoader cl, int attempt) {
        try {
            Class<?> gestureClass = XposedHelpers.findClass(
                    "com.miui.server.input.gesture.multifingergesture.gesture.MiuiSubscreenDoubleTapGesture",
                    cl);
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
            XposedBridge.log("[gesture] onPointerEvent hook installed");
            Log.i(TAG, "Gesture capture hook installed");
        } catch (Throwable t) {
            if (attempt < 10) {
                final int next = attempt + 1;
                final ClassLoader fcl = cl;
                Log.w(TAG, "Gesture capture hook retry #" + next + ": " + t.getMessage());
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(() -> hookGestureCapture(fcl, next), 1000L * next);
            } else {
                Log.e(TAG, "Gesture capture hook FAILED after retries: " + t.getMessage());
                XposedBridge.log("[gesture] onPointerEvent hook FAILED after retries: "
                        + t.getMessage());
            }
        }
    }

    /**
     * Unified rear-touch entry. Two independent consumers:
     *  1. observation layer (gestureCaptureEnabled): relays raw events to the
     *     app's log area (unchanged behaviour).
     *  2. gesture service layer (gestureActive()): converts swipes into
     *     AXIS_VSCROLL / AXIS_HSCROLL injections on the main display.
     * Each is gated separately; the gate flip is watched so the injector
     * state is reset the moment the service is no longer active.
     */
    private static void handleRearTouch(android.view.MotionEvent ev) {
        try {
            boolean capture = gestureCaptureEnabled;
            boolean inject = gestureActive();

            if (inject != lastGateActive) {
                lastGateActive = inject;
                Log.d(TAG, "gesture gate -> " + inject
                        + " (cachedState=" + cachedState
                        + ", capture=" + gestureCaptureEnabled + ")");
                if (!inject) gestureInjector.reset();
            }

            int action = ev.getActionMasked();
            long now = android.os.SystemClock.uptimeMillis();
            float x = ev.getX();
            float y = ev.getY();

            // ── gesture service layer ──────────────────────────────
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

            // ── observation layer (app log area) ───────────────────
            if (capture) {
                switch (action) {
                    case android.view.MotionEvent.ACTION_DOWN: {
                        gestureTracking = true;
                        gestureStartX = x;
                        gestureStartY = y;
                        gestureStartTime = now;
                        lastMoveSent = 0;
                        sendGestureEvent("DOWN", x, y, now);
                        break;
                    }
                    case android.view.MotionEvent.ACTION_MOVE: {
                        if (gestureTracking && now - lastMoveSent >= 25) {
                            lastMoveSent = now;
                            sendGestureEvent("MOVE", x, y, now);
                        }
                        break;
                    }
                    case android.view.MotionEvent.ACTION_UP: {
                        if (gestureTracking) {
                            sendGestureEvent("UP", x, y, now);
                            sendGestureSummary(gestureStartX, gestureStartY,
                                    x, y, now - gestureStartTime,
                                    x - gestureStartX, y - gestureStartY, now);
                        }
                        gestureTracking = false;
                        break;
                    }
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        gestureTracking = false;
                        break;
                    }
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
                if (d != null) d.getRealSize(mainSizePx);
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
    private static void installScrollInjectionHook(ClassLoader cl) {
        retryHook("[scroll]", cl, () -> {
            Class<?> ims = XposedHelpers.findClass(
                    "com.android.server.input.InputManagerService", cl);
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
        });
    }

    private interface HookInstaller { void install() throws Throwable; }

    /** Install a hook with exponential backoff retries; never throws. */
    private static void retryHook(String tag, ClassLoader cl, HookInstaller installer) {
        retryHook(tag, cl, installer, 0);
    }

    private static void retryHook(String tag, ClassLoader cl, HookInstaller installer, int attempt) {
        try {
            installer.install();
            XposedBridge.log(tag + " installed");
            Log.i(TAG, tag + " installed");
        } catch (Throwable t) {
            if (attempt < 8) {
                final int next = attempt + 1;
                final ClassLoader fcl = cl;
                Log.w(TAG, tag + " retry #" + next + ": " + t.getMessage());
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(() -> retryHook(tag, fcl, installer, next), 1000L * next);
            } else {
                Log.e(TAG, tag + " FAILED after retries: " + t.getMessage());
                XposedBridge.log(tag + " FAILED after retries: " + t.getMessage());
            }
        }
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

    private static void sendGestureEvent(String type, float x, float y, long t) {
        if (serviceCtx == null) return;
        try {
            android.content.Intent i = new android.content.Intent("top.mlyr.subscreen.GESTURE_EVENT");
            i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra("type", type);
            i.putExtra("x", x);
            i.putExtra("y", y);
            i.putExtra("time", t);
            serviceCtx.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    private static void sendGestureSummary(float sx, float sy, float ex, float ey,
            long dur, float dx, float dy, long t) {
        if (serviceCtx == null) return;
        try {
            android.content.Intent i = new android.content.Intent("top.mlyr.subscreen.GESTURE_EVENT");
            i.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra("type", "GESTURE");
            i.putExtra("startX", sx);
            i.putExtra("startY", sy);
            i.putExtra("endX", ex);
            i.putExtra("endY", ey);
            i.putExtra("dur", dur);
            i.putExtra("dx", dx);
            i.putExtra("dy", dy);
            i.putExtra("time", t);
            serviceCtx.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    private static void relayUserDoubleClick() {
        try {
            if (serviceCtx != null) {
                android.content.Intent i = new android.content.Intent(
                        "top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK");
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
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context sc = (android.content.Context)
                    at.getMethod("getSystemContext").invoke(atObj);
            android.provider.Settings.Secure.putInt(
                    sc.getContentResolver(),
                    "subscreen_power_sleep", 1);
            Log.i(TAG, "POWER_SLEEP: flag written (power-button rear screen off)");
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
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context sc = (android.content.Context)
                    at.getMethod("getSystemContext").invoke(atObj);
            android.provider.Settings.Secure.putInt(
                    sc.getContentResolver(),
                    "subscreen_power_sleep", 0);
            Log.d(TAG, "POWER_SLEEP: flag cleared (consumed by app)");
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
            XposedBridge.log("SubscreenHook: KEEPER binder dead on arrival, restarting");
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
            XposedBridge.log("SubscreenHook: KEEPER linked");
            sendKeeperLinked(ctx);
        } catch (Throwable t) {
            // RemoteException / DeadObjectException: 进程正在死亡或已经死亡
            Log.w(TAG, "KEEPER: linkToDeath FAILED (dying/dead): " + t.getClass().getSimpleName());
            XposedBridge.log("SubscreenHook: KEEPER link failed, restarting: " + t.getMessage());
            keeperBinder = null;
            startApk(ctx);
        }
    }

    /** ACK to the app process: the death callback is now registered (stops its resends). */
    private static void sendKeeperLinked(android.content.Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(
                    "top.mlyr.subscreen.KEEPER_LINKED");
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
            i.setClassName("top.mlyr.subscreencenter",
                    "top.mlyr.subscreen.SubScreenService");
            ctx.startService(i);
            Log.i(TAG, "KEEPER: startService OK");
            XposedBridge.log("SubscreenHook: KEEPER pull-up sent");
        } catch (Throwable t) {
            Log.e(TAG, "KEEPER: startService FAILED: " + t.getMessage());
            XposedBridge.log("SubscreenHook: KEEPER startService FAILED: " + t.getMessage());
        }
    }

    private static final android.os.IBinder.DeathRecipient keeperDeathRecipient =
            new android.os.IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            Log.i(TAG, "KEEPER: binderDied — APK process died");
            XposedBridge.log("SubscreenHook: KEEPER apk died, restarting");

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
            gestureTracking = false;

            android.content.Context ctx = keeperCtx != null ? keeperCtx.get() : null;
            if (ctx == null) {
                Log.e(TAG, "KEEPER: keeper context lost, cannot restart");
                return;
            }
            startApk(ctx);
        }
    };

    private static void registerCommandReceiver() {
        Log.i(TAG, "registerCommandReceiver: START");
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context ctx = (android.content.Context)
                    at.getMethod("getSystemContext").invoke(atObj);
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
                        ctx.getContentResolver(), "subscreen_module_active", 1);
                Log.i(TAG, "ACTIVE: module activation marker written");
                XposedBridge.log("SubscreenHook: module active marker written");
            } catch (Throwable t) {
                Log.w(TAG, "ACTIVE: failed to write marker: " + t.getMessage());
            }

            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction("top.mlyr.subscreen.WAKE");
            filter.addAction("top.mlyr.subscreen.SLEEP");
            filter.addAction("top.mlyr.subscreen.BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.AUTO_BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.GET_BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.REGISTER_KEEPER");
            filter.addAction("top.mlyr.subscreen.STATE_SYNC");
            filter.addAction("top.mlyr.subscreen.COVER_BLOCK");
            filter.addAction("top.mlyr.subscreen.GESTURE_CAPTURE");
            filter.addAction("top.mlyr.subscreen.GESTURE_CONFIG");
            filter.addAction("top.mlyr.subscreen.POWER_SLEEP_CONSUMED");

            ctx.registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent intent) {
                    String action = intent.getAction();
                    Log.d(TAG, "RECV broadcast: " + action);
                    if ("top.mlyr.subscreen.BRIGHTNESS".equals(action)) {
                        float val = intent.getFloatExtra("value", 0.5f);
                        Log.d(TAG, "RECV BRIGHTNESS val=" + val);
                        setRearBrightness(val);
                        return;
                    }
                    if ("top.mlyr.subscreen.AUTO_BRIGHTNESS".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", true);
                        Log.d(TAG, "RECV AUTO_BRIGHTNESS enable=" + enable);
                        setAutoBrightness(c, enable);
                        return;
                    }
                    if ("top.mlyr.subscreen.GET_BRIGHTNESS".equals(action)) {
                        float val = getRearBrightness();
                        Log.d(TAG, "RECV GET_BRIGHTNESS query result=" + val);

                        android.os.Messenger replyTo = intent.getParcelableExtra("replyTo");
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
                                    "top.mlyr.subscreen.CURRENT_BRIGHTNESS");
                            ri.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                            ri.putExtra("value", val);
                            c.sendBroadcast(ri);
                        }
                        return;
                    }
                    if ("top.mlyr.subscreen.WAKE".equals(action)
                            || "top.mlyr.subscreen.SLEEP".equals(action)) {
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

                            if ("top.mlyr.subscreen.WAKE".equals(action)) {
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
                    if ("top.mlyr.subscreen.STATE_SYNC".equals(action)) {
                        cachedState = intent.getStringExtra("state");
                        Log.d(TAG, "STATE_SYNC: cachedState=" + cachedState);
                        return;
                    }
                    if ("top.mlyr.subscreen.POWER_SLEEP_CONSUMED".equals(action)) {
                        clearPowerSleepFlag();
                        return;
                    }
                    if ("top.mlyr.subscreen.COVER_BLOCK".equals(action)) {
                        boolean block = intent.getBooleanExtra("block", true);
                        coverBlocked = block;
                        try {
                            android.provider.Settings.Secure.putInt(
                                    c.getContentResolver(), "subscreen_cover_block", block ? 1 : 0);
                        } catch (Throwable ignored) {}
                        Log.d(TAG, "COVER_BLOCK: set to " + block);
                        return;
                    }
                    if ("top.mlyr.subscreen.GESTURE_CAPTURE".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", false);
                        gestureCaptureEnabled = enable;
                        if (!enable) gestureTracking = false;
                        Log.d(TAG, "GESTURE_CAPTURE set to " + enable);
                        return;
                    }
                    if ("top.mlyr.subscreen.GESTURE_CONFIG".equals(action)) {
                        applyGestureConfig(intent);
                        return;
                    }
                    if ("top.mlyr.subscreen.REGISTER_KEEPER".equals(action)) {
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
            Log.i(TAG, "registerCommandReceiver: SUCCESS — 11 actions registered");
            // Pull the app's keeper binder: this receiver may register well after
            // the app process started, when its single-shot REGISTER_KEEPER was
            // already dropped. Ask it to (re)send so the death callback is linked
            // even without the app's own bounded resends.
            try {
                android.content.Intent ri = new android.content.Intent(
                        "top.mlyr.subscreen.REQUEST_KEEPER");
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


}
