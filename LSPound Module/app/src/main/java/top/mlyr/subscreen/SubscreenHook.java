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
            } catch (Throwable t) {
                Log.e(TAG, "PMS hook FAILED: " + t.getClass().getSimpleName()
                        + " " + t.getMessage());
                XposedBridge.log("SubscreenHook: PMS init FAILED: " + t.getClass().getSimpleName());
            }

            Log.i(TAG, "handleLoadPackage: ALL HOOKS DONE. cachedPms="
                    + (cachedPms != null ? "SET" : "NULL")
                    + " receiverRegistered=" + receiverRegistered);

        } catch (Throwable t) {
            Log.e(TAG, "handleLoadPackage OUTER FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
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

            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction("top.mlyr.subscreen.WAKE");
            filter.addAction("top.mlyr.subscreen.SLEEP");
            filter.addAction("top.mlyr.subscreen.BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.AUTO_BRIGHTNESS");
            filter.addAction("top.mlyr.subscreen.GET_BRIGHTNESS");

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
                                XposedBridge.log("SubscreenHook: brightness via Messenger val=" + val);
                            } catch (Throwable t) {
                                Log.e(TAG, "GET_BRIGHTNESS: Messenger send FAILED: " + t.getMessage());
                                XposedBridge.log("SubscreenHook: Messenger send FAILED: " + t.getMessage());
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
                            XposedBridge.log("SubscreenHook: cmd FAILED: " + t.getMessage());
                        }
                    }
                }
            }, filter, android.content.Context.RECEIVER_EXPORTED);
            Log.i(TAG, "registerCommandReceiver: SUCCESS — 5 actions registered");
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
                XposedBridge.log("SubscreenHook: brightness binder=null");
                return;
            }

            android.os.Parcel data = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            data.writeFloat(Math.max(0.0f, Math.min(1.0f, value)));
            boolean ok = display.transact(16777200, data, null, 0);
            Log.d(TAG, "setRearBrightness: transact(16777200)=" + ok + " val=" + value);
            XposedBridge.log("SubscreenHook: brightness transact=" + ok + " val=" + value);
            data.recycle();
        } catch (Throwable t) {
            Log.e(TAG, "setRearBrightness FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
            XposedBridge.log("SubscreenHook: brightness FAILED: " + t.getClass().getSimpleName()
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
            XposedBridge.log("SubscreenHook: autoBrightness=" + enable);
        } catch (Throwable t) {
            Log.e(TAG, "setAutoBrightness FAILED: " + t.getMessage());
            XposedBridge.log("SubscreenHook: autoBrightness FAILED: " + t.getMessage());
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
            XposedBridge.log("SubscreenHook: getBrightness=" + val);
            return val;
        } catch (Throwable t) {
            Log.e(TAG, "getRearBrightness FAILED: " + t.getMessage());
            XposedBridge.log("SubscreenHook: getBrightness FAILED: " + t.getMessage());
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
