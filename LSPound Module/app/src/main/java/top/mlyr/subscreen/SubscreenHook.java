package top.mlyr.subscreen;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SubscreenHook implements IXposedHookLoadPackage {

    private static Object cachedPms;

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

            ctx.registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent intent) {
                    String action = intent.getAction();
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
            }, filter, "top.mlyr.subscreen.COMMAND", null);
        } catch (Throwable ignored) {}
    }
}
