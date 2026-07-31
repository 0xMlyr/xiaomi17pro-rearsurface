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
    private static android.os.Messenger pushTarget;
    private static volatile boolean overlayActive;
    private static android.content.Context serviceCtx;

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

                // Diagnostic: trace callers of wakePowerGroupLocked & sleepPowerGroupLocked for Display #1
                // Read-only hooks — no behavior modification, defense programming enforced.
                installWakeSleepProbe(pmsClass);
            } catch (Throwable t) {
                Log.e(TAG, "PMS hook FAILED: " + t.getClass().getSimpleName()
                        + " " + t.getMessage());
                XposedBridge.log("SubscreenHook: PMS init FAILED: " + t.getClass().getSimpleName());
            }

            // Hook BinderService.goToSleepWithDisplayId — intercept system-initiated
            // sleep on Display #1 when an overlay (e.g. charging animation) is active.
            // Only blocks reason=6 (double-tap gesture). Our own sleep (reason=5) passes.
            try {
                Class<?> binderSvc = XposedHelpers.findClass(
                        "com.android.server.power.PowerManagerService$BinderService",
                        lpparam.classLoader);
                XposedHelpers.findAndHookMethod(binderSvc, "goToSleepWithDisplayId",
                        int.class, long.class, int.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                if (!overlayActive) return;
                                int displayId = (int) param.args[0];
                                int reason = (int) param.args[2];
                                if (displayId == 1 && reason == 6) {
                                    XposedBridge.log("SubscreenHook: BLOCKED goToSleep (overlay active)");
                                    param.setResult(null);
                                    sendBlockedDismiss(serviceCtx);
                                }
                            }
                        });
                Log.i(TAG, "Hook installed: BinderService.goToSleepWithDisplayId (overlay guard)");
            } catch (Throwable t) {
                Log.w(TAG, "Hook SKIP goToSleepWithDisplayId: " + t.getMessage());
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
     * Read-only diagnostic probe: logs stack traces when PMS wakes or sleeps Display #1.
     * No behaviour modified; all paths wrapped in try/catch to prevent system_server faults.
     * Remove after investigation is complete.
     */
    private static void installWakeSleepProbe(Class<?> pmsClass) {
        Class<?> pgClass;
        try {
            pgClass = pmsClass.getClassLoader().loadClass(
                    "com.android.server.power.PowerGroup");
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: probe FAILED PowerGroup load: " + t.getMessage());
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(pmsClass, "wakePowerGroupLocked",
                    pgClass, long.class, int.class, String.class, int.class, String.class, int.class,
                    newProbe(true));
            XposedBridge.log("SubscreenHook: probe installed wakePowerGroupLocked");
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: probe FAILED wakePowerGroupLocked: " + t.getMessage());
        }

        try {
            XposedHelpers.findAndHookMethod(pmsClass, "sleepPowerGroupLocked",
                    pgClass, long.class, int.class, int.class,
                    newProbe(false));
            XposedBridge.log("SubscreenHook: probe installed sleepPowerGroupLocked");
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: probe FAILED sleepPowerGroupLocked: " + t.getMessage());
        }
    }

    private static XC_MethodHook newProbe(boolean isWake) {
        final String tag = isWake ? "WAKESCR" : "SLEEPSRC";
        return new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                try {
                    Object pg = param.args[0];
                    int gid = (int) XposedHelpers.callMethod(pg, "getGroupId");
                    if (gid == 1) {
                        logStack(tag + " [groupId=1]");
                    }
                } catch (Throwable ignored) {}
            }
        };
    }

    private static void logStack(String tag) {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        StringBuilder sb = new StringBuilder(tag);
        int limit = Math.min(st.length, 15);
        for (int i = 0; i < limit; i++) {
            sb.append("\n  ").append(st[i].toString());
        }
        XposedBridge.log(sb.toString());
    }

    private static void sendBlockedDismiss(android.content.Context ctx) {
        try {
            if (ctx != null) {
                android.content.Intent i = new android.content.Intent(
                        "top.mlyr.subscreen.OVERLAY_EXIT_STANDALONE");
                ctx.sendBroadcast(i);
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
            filter.addAction("top.mlyr.subscreen.OVERLAY_STATUS");
            // REGISTER_KEEPER disabled — death callback loop risk
            // filter.addAction("top.mlyr.subscreen.REGISTER_KEEPER");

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
                            pushTarget = replyTo;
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
                    if ("top.mlyr.subscreen.OVERLAY_STATUS".equals(action)) {
                        overlayActive = intent.getBooleanExtra("active", false);
                        return;
                    }
                    // REGISTER_KEEPER disabled — death callback loop risk
                    // if ("top.mlyr.subscreen.REGISTER_KEEPER".equals(action)) { ... }
                }
            }, filter, android.content.Context.RECEIVER_EXPORTED);
            Log.i(TAG, "registerCommandReceiver: SUCCESS — 6 actions registered");
        } catch (Throwable t) {
            Log.e(TAG, "registerCommandReceiver FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    private static void setRearBrightness(float value) {
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) {
                Log.e(TAG, "setRearBrightness: display binder is NULL");
                return;
            }

            android.os.Parcel data = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            data.writeFloat(Math.max(0.0f, Math.min(1.0f, value)));
            boolean ok = display.transact(16777200, data, null, 0);
            Log.d(TAG, "setRearBrightness: transact(16777200)=" + ok + " val=" + value);
            data.recycle();
        } catch (Throwable t) {
            Log.e(TAG, "setRearBrightness FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    private static void setAutoBrightness(android.content.Context ctx, boolean enable) {
        try {
            android.provider.Settings.Secure.putInt(ctx.getContentResolver(),
                    "sub_display_screen_brightness_mode", enable ? 1 : 0);
            Log.d(TAG, "setAutoBrightness: Settings.Secure putInt OK, enable=" + enable);
            if (!enable) {
                java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class);
                android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
                if (display != null) {
                    android.os.Parcel data = android.os.Parcel.obtain();
                    data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
                    data.writeInt(1);
                    boolean ok = display.transact(16777214, data, null, 0);
                    Log.d(TAG, "setAutoBrightness: RESET_AUTO transact(16777214)=" + ok);
                    data.recycle();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "setAutoBrightness FAILED: " + t.getMessage());
        }
    }

    private static float getRearBrightness() {
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) {
                Log.e(TAG, "getRearBrightness: display binder NULL");
                return 0.5f;
            }

            android.os.Parcel data = android.os.Parcel.obtain();
            android.os.Parcel reply = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            display.transact(16777202, data, reply, 0);
            float[] fArr = new float[4];
            reply.readFloatArray(fArr);
            float val = fArr[3];
            reply.recycle();
            data.recycle();
            Log.d(TAG, "getRearBrightness: transact(16777202) OK, val=" + val);
            return val;
        } catch (Throwable t) {
            Log.e(TAG, "getRearBrightness FAILED: " + t.getMessage());
            return 0.5f;
        }
    }

    private static void sendToApk(int what, String key, Object value) {
        if (pushTarget == null) {
            Log.w(TAG, "sendToApk: pushTarget is NULL, cannot send");
            return;
        }
        try {
            android.os.Message msg = android.os.Message.obtain();
            msg.what = what;
            if (value instanceof Integer) { msg.arg1 = (Integer) value; }
            else if (value instanceof Float) { msg.getData().putFloat(key, (Float) value); }
            else if (value instanceof Boolean) { msg.getData().putBoolean(key, (Boolean) value); }
            else if (value instanceof String) { msg.getData().putString(key, (String) value); }
            pushTarget.send(msg);
            Log.d(TAG, "sendToApk: what=" + what + " key=" + key + " sent OK");
        } catch (Throwable t) {
            Log.e(TAG, "sendToApk FAILED: " + t.getMessage());
            XposedBridge.log("SubscreenHook: sendToApk FAILED: " + t.getMessage());
        }
    }
}
