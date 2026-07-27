package com.example.helloapp;

import java.io.PrintWriter;
import java.io.StringWriter;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SubscreenHook implements IXposedHookLoadPackage {

    private static final String PFX = "[!!!!!!] ";

    static {
        // This runs when the class is first loaded by LSPosed into system_server
        // Use android.util.Log directly as fallback
        logStatic("SubscreenHook class loaded");
    }

    private static void logStatic(String msg) {
        try {
            // Try XposedBridge first
            XposedBridge.log(PFX + msg);
        } catch (Throwable ignored) {}
        try {
            // Fallback: direct log
            android.util.Log.e(PFX, msg);
        } catch (Throwable ignored) {}
        try {
            // Fallback 2: file dump
            java.io.FileWriter fw = new java.io.FileWriter("/data/local/tmp/helloapp_hook.log", true);
            fw.write(PFX + msg + "\n");
            fw.close();
        } catch (Throwable ignored) {}
    }

    private static void log(String msg) {
        logStatic(msg);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        log("handleLoadPackage called: pkg=" + lpparam.packageName
                + " process=" + lpparam.processName);

        if (!"android".equals(lpparam.packageName)) {
            log("Skipping non-system_server: " + lpparam.packageName);
            return;
        }

        log("Entering system_server, starting hook setup...");

        try {
            // Step 1: Find WindowManagerServiceStub
            log("Step1: Finding WindowManagerServiceStub...");
            Class<?> stubIface = XposedHelpers.findClass(
                    "com.android.server.wm.WindowManagerServiceStub",
                    lpparam.classLoader);
            log("Step1 OK: stubIface=" + stubIface.getName()
                    + " loader=" + stubIface.getClassLoader());

            // Step 2: Get singleton instance
            log("Step2: Calling get()...");
            Object stubInstance;
            try {
                stubInstance = XposedHelpers.callStaticMethod(stubIface, "get");
            } catch (Throwable t) {
                log("Step2 callStaticMethod failed, trying field sInstance...");
                stubInstance = XposedHelpers.getStaticObjectField(stubIface, "sInstance");
            }
            Class<?> implClass = stubInstance.getClass();
            log("Step2 OK: implClass=" + implClass.getName());

            // Step 3: Check if it's a proxy (no real impl)
            if (implClass == stubIface) {
                log("Step3: implClass == stubIface (Proxy/Default). "
                        + "No custom permission check. Exiting.");
                return;
            }
            log("Step3: Real implementation found.");

            // Step 4: Find LayoutParams
            log("Step4: Finding LayoutParams...");
            Class<?> layoutParamsClass = XposedHelpers.findClass(
                    "android.view.WindowManager$LayoutParams",
                    lpparam.classLoader);
            log("Step4 OK: layoutParams=" + layoutParamsClass.getName());

            // Step 5: List all methods of implClass for debugging
            log("Step5: Listing methods of " + implClass.getName() + ":");
            for (java.lang.reflect.Method m : implClass.getDeclaredMethods()) {
                if (m.getName().contains("Window") || m.getName().contains("Permission")
                        || m.getName().contains("Rear") || m.getName().contains("Sub")) {
                    log("  method: " + m.getName());
                }
            }
            log("Step5 OK: method listing done.");

            // Step 6: Hook addWindowBegin
            log("Step6: Hooking addWindowBegin...");
            try {
                XposedHelpers.findAndHookMethod(implClass, "addWindowBegin",
                        int.class, int.class, layoutParamsClass,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                int pid = (int) param.args[0];
                                int uid = (int) param.args[1];
                                android.view.WindowManager.LayoutParams attrs =
                                        (android.view.WindowManager.LayoutParams) param.args[2];
                                int type = attrs.type;

                                if (type != 2037) {
                                    return; // TYPE_PRESENTATION 以外的不干预
                                }

                                int displayId = -1;
                                try {
                                    java.lang.reflect.Field f = attrs.getClass().getDeclaredField("mDisplayId");
                                    f.setAccessible(true);
                                    displayId = (int) f.get(attrs);
                                } catch (Throwable ignored) {}

                                if (displayId <= 0 || displayId == 1) {
                                    log(">>> addWindowBegin BYPASS pid=" + pid
                                            + " uid=" + uid + " type=" + type
                                            + " displayId=" + displayId);
                                    param.setResult(false);
                                }
                            }
                        });
                log("Step6 OK: addWindowBegin hooked.");
            } catch (NoSuchMethodError e) {
                log("Step6: addWindowBegin NOT overridden (using default) - this means no extra check.");
            }

            // Step 7: Hook hasPermission (independent check after addWindowBegin)
            log("Step7: Hooking hasPermission...");
            try {
                XposedHelpers.findAndHookMethod(implClass, "hasPermission",
                        String.class, int.class, int.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                String pkg = (String) param.args[0];
                                int type = (int) param.args[1];
                                int displayId = (int) param.args[2];
                                int pid = (int) param.args[3];

                                if (type != 2037 || displayId != 1) {
                                    return;
                                }

                                log(">>> hasPermission BYPASS pkg=" + pkg
                                        + " type=" + type + " displayId=" + displayId
                                        + " pid=" + pid);
                                param.setResult(true);
                            }
                        });
                log("Step7 OK: hasPermission hooked.");
            } catch (NoSuchMethodError e) {
                log("Step7: hasPermission NOT overridden.");
            }

            log("ALL HOOKS INSTALLED SUCCESSFULLY on " + implClass.getName());

        } catch (Throwable t) {
            log("FATAL ERROR: " + t.getClass().getName() + " - " + t.getMessage());
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            log(sw.toString());
        }
    }
}
