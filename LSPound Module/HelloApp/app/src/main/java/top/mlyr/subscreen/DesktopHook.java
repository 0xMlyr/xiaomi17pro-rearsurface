package top.mlyr.subscreen;

import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class DesktopHook implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.miui.home".equals(lpparam.packageName)) {
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    Class.forName("android.app.Application"),
                    "onCreate",
                    new ApplicationHook());
        } catch (Throwable ignored) {}
    }

    private static class ApplicationHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            final Context appContext = (Context) param.thisObject;
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(() -> attachSubDashboard(appContext), 2000);
        }
    }

    private static void attachSubDashboard(Context context) {
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;

            Display rearDisplay = null;
            for (Display d : dm.getDisplays()) {
                if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    rearDisplay = d;
                    break;
                }
            }
            if (rearDisplay == null) return;

            new RearPresentation(context, rearDisplay).show();
            XposedBridge.log("SubDashboard attached to rear display");
        } catch (Throwable t) {
            XposedBridge.log("SubDashboard error: " + t.getClass().getSimpleName());
        }
    }

    private static class RearPresentation extends Presentation {

        RearPresentation(Context outerContext, Display display) {
            super(outerContext, display);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);

            Window window = getWindow();
            if (window != null) {
                window.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
            }

            Context ctx = getContext();

            LinearLayout root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setBackgroundColor(0xFF000000);

            TextView timeView = new TextView(ctx);
            timeView.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
            timeView.setTextColor(0xFFFFFFFF);
            timeView.setTextSize(42);
            timeView.setTypeface(null, android.graphics.Typeface.BOLD);
            timeView.setOnLongClickListener(v -> {
                int color = timeView.getCurrentTextColor() == 0xFFFF0000 ? 0xFFFFFFFF : 0xFFFF0000;
                timeView.setTextColor(color);
                return true;
            });
            root.addView(timeView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView label = new TextView(ctx);
            label.setText("SubDashboard");
            label.setTextColor(0xFF00E676);
            label.setTextSize(14);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = 12;
            root.addView(label, lp);

            setContentView(root);
        }
    }
}
