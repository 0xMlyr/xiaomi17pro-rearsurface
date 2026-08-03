package top.mlyr.subscreen;

import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SubscreenHook implements IXposedHookLoadPackage {

    private static final String TAG = "SubscreenHook";
    private static Object cachedPms;
    private static boolean receiverRegistered;
    private static android.content.Context serviceCtx;
    private static volatile String cachedState = "OFF";
    private static volatile boolean coverBlocked = true;
    private static volatile Object cachedPsr; // ProcessStateRecord ref for procState guard
    private static volatile java.lang.reflect.Field appField;
    private static volatile java.lang.reflect.Field nameField;
    private static final String TARGET_PKG = "top.mlyr.subscreencenter";
    private static volatile int greezeTargetUid = -1;

    static {
        XposedBridge.log("SubscreenHook loaded successfully");
        Log.i(TAG, "===== SubscreenHook static init =====");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        Log.i(TAG, "handleLoadPackage: entering system_server, classLoader="
                + (lpparam.classLoader != null ? lpparam.classLoader.toString() : "null"));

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

                // Detect power-button sleep: write flag so handleDisplayOff
                // can distinguish deliberate key-press from timeout.
                XposedHelpers.findAndHookMethod(binderSvc, "goToSleep",
                        long.class, int.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                int reason = (int) param.args[1];
                                if (reason == 4) {
                                    try {
                                        Class<?> at = Class.forName("android.app.ActivityThread");
                                        Object atObj = at.getMethod("currentActivityThread").invoke(null);
                                        android.content.Context sc = (android.content.Context)
                                                at.getMethod("getSystemContext").invoke(atObj);
                                        android.provider.Settings.Secure.putInt(
                                                sc.getContentResolver(),
                                                "subscreen_power_sleep", 1);
                                    } catch (Throwable ignored) {}
                                }
                            }
                        });
                Log.i(TAG, "Hook installed: goToSleep (power-button detection)");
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
        } catch (Throwable t) {
            // RemoteException / DeadObjectException: 进程正在死亡或已经死亡
            Log.w(TAG, "KEEPER: linkToDeath FAILED (dying/dead): " + t.getClass().getSimpleName());
            XposedBridge.log("SubscreenHook: KEEPER link failed, restarting: " + t.getMessage());
            keeperBinder = null;
            startApk(ctx);
        }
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

            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction("top.mlyr.subscreen.WAKE");
            filter.addAction("top.mlyr.subscreen.SLEEP");
            filter.addAction("top.mlyr.subscreen.BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.AUTO_BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.GET_BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.REGISTER_KEEPER");
            filter.addAction("top.mlyr.subscreen.STATE_SYNC");
            filter.addAction("top.mlyr.subscreen.COVER_BLOCK");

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
                            java.lang.reflect.Field bsf = cachedPms.getClass()
                                    .getDeclaredField("mBinderService");
                            bsf.setAccessible(true);
                            Object bs = bsf.get(cachedPms);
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
            Log.i(TAG, "registerCommandReceiver: SUCCESS — 7 actions registered");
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
