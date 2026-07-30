package top.mlyr.subscreen;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SubscreenHook implements IXposedHookLoadPackage {

    private static Object cachedPms;
    private static android.os.Messenger pushTarget;

    static {
        XposedBridge.log("SubscreenHook loaded successfully");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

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
                return;
            }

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
            } catch (NoSuchMethodError ignored) {}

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
            } catch (NoSuchMethodError ignored) {}

            try {
                Class<?> pmsClass = XposedHelpers.findClass(
                        "com.android.server.power.PowerManagerService",
                        lpparam.classLoader);

                XposedHelpers.findAndHookMethod(pmsClass, "handleDualScreenCoverEvent",
                        boolean.class, int.class, String.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (cachedPms == null) {
                                    cachedPms = param.thisObject;
                                    new android.os.Handler(android.os.Looper.getMainLooper())
                                            .postDelayed(() -> registerCommandReceiver(), 2000);
                                    XposedBridge.log("SubscreenHook: PMS captured, receiver registered");
                                }
                            }
                        });
            } catch (Throwable t) {
                XposedBridge.log("SubscreenHook: PMS init FAILED: " + t.getClass().getSimpleName());
            }

        } catch (Throwable ignored) {}
    }

    private static void registerCommandReceiver() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context ctx = (android.content.Context)
                    at.getMethod("getSystemContext").invoke(atObj);
            if (ctx == null) return;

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
                    if ("top.mlyr.subscreen.BRIGHTNESS".equals(action)) {
                        setRearBrightness(intent.getFloatExtra("value", 0.5f));
                        return;
                    }
                    if ("top.mlyr.subscreen.AUTO_BRIGHTNESS".equals(action)) {
                        boolean enable = intent.getBooleanExtra("enable", true);
                        setAutoBrightness(c, enable);
                        return;
                    }
                    if ("top.mlyr.subscreen.GET_BRIGHTNESS".equals(action)) {
                        float val = getRearBrightness();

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
                                XposedBridge.log("SubscreenHook: brightness via Messenger val=" + val);
                            } catch (Throwable t) {
                                XposedBridge.log("SubscreenHook: Messenger send FAILED: " + t.getMessage());
                            }
                        } else {
                            android.content.Intent ri = new android.content.Intent(
                                    "top.mlyr.subscreen.CURRENT_BRIGHTNESS");
                            ri.putExtra("value", val);
                            c.sendBroadcast(ri);
                        }
                        return;
                    }
                    try {
                        java.lang.reflect.Field bsf = cachedPms.getClass()
                                .getDeclaredField("mBinderService");
                        bsf.setAccessible(true);
                        Object bs = bsf.get(cachedPms);

                        if ("top.mlyr.subscreen.WAKE".equals(action)) {
                            XposedHelpers.callMethod(bs, "wakeUpWithDisplayId",
                                    android.os.SystemClock.uptimeMillis(), 5,
                                    "android.policy:KEY", "subscreen", 1);
                        } else if ("top.mlyr.subscreen.SLEEP".equals(action)) {
                            XposedHelpers.callMethod(bs, "goToSleepWithDisplayId",
                                    1, android.os.SystemClock.uptimeMillis(), 5, 0);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("SubscreenHook: cmd FAILED: " + t.getMessage());
                    }
                }
            }, filter, android.content.Context.RECEIVER_EXPORTED);
        } catch (Throwable ignored) {}
    }

    private static void setRearBrightness(float value) {
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) {
                XposedBridge.log("SubscreenHook: brightness binder=null");
                return;
            }

            android.os.Parcel data = android.os.Parcel.obtain();
            data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
            data.writeInt(1);
            data.writeFloat(Math.max(0.0f, Math.min(1.0f, value)));
            boolean ok = display.transact(16777200, data, null, 0);
            XposedBridge.log("SubscreenHook: brightness transact=" + ok + " val=" + value);
            data.recycle();
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: brightness FAILED: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    private static void setAutoBrightness(android.content.Context ctx, boolean enable) {
        try {
            android.provider.Settings.Secure.putInt(ctx.getContentResolver(),
                    "sub_display_screen_brightness_mode", enable ? 1 : 0);
            if (!enable) {
                java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class);
                android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
                if (display != null) {
                    android.os.Parcel data = android.os.Parcel.obtain();
                    data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
                    data.writeInt(1);
                    display.transact(16777214, data, null, 0);
                    data.recycle();
                }
            }
            XposedBridge.log("SubscreenHook: autoBrightness=" + enable);
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: autoBrightness FAILED: " + t.getMessage());
        }
    }

    private static float getRearBrightness() {
        try {
            java.lang.reflect.Method getService = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            android.os.IBinder display = (android.os.IBinder) getService.invoke(null, "display");
            if (display == null) return 0.5f;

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
            XposedBridge.log("SubscreenHook: getBrightness=" + val);
            return val;
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: getBrightness FAILED: " + t.getMessage());
            return 0.5f;
        }
    }

    private static void sendToApk(int what, String key, Object value) {
        if (pushTarget == null) return;
        try {
            android.os.Message msg = android.os.Message.obtain();
            msg.what = what;
            if (value instanceof Integer) { msg.arg1 = (Integer) value; }
            else if (value instanceof Float) { msg.getData().putFloat(key, (Float) value); }
            else if (value instanceof Boolean) { msg.getData().putBoolean(key, (Boolean) value); }
            else if (value instanceof String) { msg.getData().putString(key, (String) value); }
            pushTarget.send(msg);
        } catch (Throwable t) {
            XposedBridge.log("SubscreenHook: sendToApk FAILED: " + t.getMessage());
        }
    }
}
