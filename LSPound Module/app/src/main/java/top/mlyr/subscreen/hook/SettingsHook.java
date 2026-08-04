package top.mlyr.subscreen.hook;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed entry for the official Settings app (com.android.settings).
 *
 * v9.2 hijack: the "妙想背屏" settings entry deep-links to ThemeManager via
 * {@code miui.intent.action.rearscreen_setting}. We (1) rename the entry to
 * "背屏设置" and (2) redirect its launch to our config screen. Each hook point is an
 * independent retry unit so one ROM-side signature change never takes down the rest.
 */
public class SettingsHook implements IXposedHookLoadPackage {

    private static final String TAG = "SettingsHook";

    private static final String REARSCREEN_ACTION = "miui.intent.action.rearscreen_setting";
    private static final String SUBSCREEN_FRAGMENT =
            "com.android.settings.subscreen.MiuiSubScreenSettings";
    private static final String SUBSCREEN_NEW_TITLE = "背屏设置";
    private static boolean rearscreenRedirectLogged = false;
    private static boolean rearscreenRenamedLogged = false;

    static {
        XposedBridge.log("SettingsHook loaded successfully");
        Log.i(TAG, "===== SettingsHook static init =====");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.android.settings".equals(lpparam.packageName)) {
            return;
        }
        Log.i(TAG, "handleLoadPackage: entering com.android.settings (v9.2 hijack)");
        installSettingsHomeHijack(lpparam.classLoader);
    }

    private static void installSettingsHomeHijack(ClassLoader cl) {
        // Rename the official entry: "妙想背屏" -> "背屏设置".
        HookUtil.retry(HookStatus.KEY_SETTINGS, "settings_rename", cl, () -> {
            Class<?> miuiSettings = XposedHelpers.findClass(
                    "com.android.settings.MiuiSettings", cl);
            XposedHelpers.findAndHookMethod(miuiSettings, "updateHeaderList",
                    List.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            renameSubScreenHeader(param.args[0]);
                        }
                    });
        });

        // Redirect the deep-link launch to our config screen (3 entry points).
        HookUtil.retry(HookStatus.KEY_SETTINGS, "settings_redirect_saf", cl, () -> {
            XposedHelpers.findAndHookMethod(Activity.class,
                    "startActivityForResult", Intent.class, int.class, Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            redirectRearScreenIntent(param);
                        }
                    });
        });

        HookUtil.retry(HookStatus.KEY_SETTINGS, "settings_redirect_start", cl, () -> {
            XposedHelpers.findAndHookMethod(Activity.class,
                    "startActivity", Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            redirectRearScreenIntent(param);
                        }
                    });
        });

        HookUtil.retry(HookStatus.KEY_SETTINGS, "settings_redirect_start_bundle", cl, () -> {
            XposedHelpers.findAndHookMethod(Activity.class,
                    "startActivity", Intent.class, Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            redirectRearScreenIntent(param);
                        }
                    });
        });
    }

    private static void redirectRearScreenIntent(XC_MethodHook.MethodHookParam param) {
        try {
            if (param.args == null || param.args.length < 1) return;
            Object target = param.args[0];
            if (!(target instanceof Intent)) return;
            Intent i = (Intent) target;
            if (!REARSCREEN_ACTION.equals(i.getAction())) return;

            Intent redirect = new Intent();
            redirect.setClassName("top.mlyr.subscreencenter",
                    "top.mlyr.subscreen.MainActivity");
            redirect.putExtra("open_tab", "config");
            redirect.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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
                HookUtil.setInstanceField(h, "title", SUBSCREEN_NEW_TITLE);
                HookUtil.setInstanceField(h, "titleRes", 0);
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
}
