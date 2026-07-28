package top.mlyr.subscreen;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class DesktopHook implements IXposedHookLoadPackage {

    private static final boolean USE_EXPERIMENTAL = false;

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
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> attachSubDashboard(appContext), 2000);
        }
    }

    private static void attachSubDashboard(Context context) {
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;

            Display rearDisplay = null;
            for (Display d : dm.getDisplays()) {
                if (d.getDisplayId() == 1) {
                    rearDisplay = d;
                    break;
                }
            }
            if (rearDisplay == null) return;

            if (USE_EXPERIMENTAL) {
                new ExperimentalPresentation(context, rearDisplay).show();
            } else {
                new DashboardPresentation(context, rearDisplay).show();
            }
            XposedBridge.log("SubDashboard attached");
        } catch (Throwable t) {
            XposedBridge.log("SubDashboard error: " + t.getClass().getSimpleName());
        }
    }

    private static class DashboardPresentation extends Presentation {

        // M3 dark palette (for rear display: dark surface, light text)
        private static final int CLR_SURFACE         = 0xFF1C1B1F;
        private static final int CLR_SURFACE_VARIANT = 0xFF2B2930;
        private static final int CLR_ON_SURFACE      = 0xFFE6E1E5;
        private static final int CLR_ON_SURFACE_VAR  = 0xFFCAC4D0;
        private static final int CLR_PRIMARY         = 0xFFD0BCFF;
        private static final int CLR_PRIMARY_CONTAINER = 0xFF4F378B;
        private static final int CLR_OUTLINE         = 0xFF938F99;

        private TextView timeView;
        private TextView cpuView;
        private TextView tempView;
        private TextView memView;
        private TextView swapView;
        private TextView ipView;

        private Handler mainHandler;
        private HandlerThread workerThread;
        private Handler workerHandler;
        private volatile boolean screenOn;
        private volatile boolean refreshing;

        DashboardPresentation(Context outerContext, Display display) {
            super(outerContext, display);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);

            Window window = getWindow();
            if (window != null) {
                WindowManager.LayoutParams wlp = window.getAttributes();
                wlp.gravity = Gravity.RIGHT;
                wlp.width = (int) (getDisplay().getWidth() * 0.70f);
                wlp.height = WindowManager.LayoutParams.MATCH_PARENT;
                window.setAttributes(wlp);
            }

            Context ctx = getContext();
            mainHandler = new Handler(Looper.getMainLooper());
            int density = (int) ctx.getResources().getDisplayMetrics().density;
            int pad = dpToPx(ctx, 12);

            FrameLayout root = new FrameLayout(ctx);
            root.setBackgroundColor(CLR_SURFACE);
            root.setClipToPadding(false);

            LinearLayout mainCol = new LinearLayout(ctx);
            mainCol.setOrientation(LinearLayout.VERTICAL);
            mainCol.setPadding(pad, dpToPx(ctx, 20), pad, pad);

            timeView = new TextView(ctx);
            timeView.setTextColor(CLR_ON_SURFACE);
            timeView.setTextSize(dpToPx(ctx, 16));
            timeView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            timeView.setLetterSpacing(-0.02f);
            timeView.setText(new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()));
            timeView.setGravity(Gravity.CENTER);
            mainCol.addView(timeView, matchWrapLP());

            View divider = new View(ctx);
            divider.setBackgroundColor(CLR_OUTLINE);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(ctx, 1));
            divLp.topMargin = dpToPx(ctx, 12);
            divLp.bottomMargin = dpToPx(ctx, 8);
            mainCol.addView(divider, divLp);

            cpuView = addMetricCard(ctx, mainCol, "CPU", "---");
            tempView = addMetricCard(ctx, mainCol, "Temperature", "---");
            memView = addMetricCard(ctx, mainCol, "RAM", "---");
            swapView = addMetricCard(ctx, mainCol, "SWAP", "---");
            ipView = addMetricCard(ctx, mainCol, "Public IP", "---");

            View flexSpacer = new View(ctx);
            LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
            mainCol.addView(flexSpacer, spacerLp);

            TextView label = new TextView(ctx);
            label.setText("SubDashboard");
            label.setTextColor(CLR_PRIMARY);
            label.setTextSize(dpToPx(ctx, 5));
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            label.setLetterSpacing(0.03f);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dpToPx(ctx, 8), 0, 0);
            mainCol.addView(label, matchWrapLP());

            root.addView(mainCol, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            setContentView(root);

            startWorkerThread();
            startTimeTicker();

            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d = getDisplay();
            screenOn = d != null && d.getState() == Display.STATE_ON;
            if (dm != null) {
                dm.registerDisplayListener(new DisplayManager.DisplayListener() {
                    @Override public void onDisplayAdded(int id) {}
                    @Override public void onDisplayRemoved(int id) {}
                    @Override
                    public void onDisplayChanged(int id) {
                        if (id != getDisplay().getDisplayId()) return;
                        boolean wasOn = screenOn;
                        screenOn = getDisplay().getState() == Display.STATE_ON;
                        if (!wasOn && screenOn) startRefreshLoops();
                        if (!screenOn) refreshing = false;
                    }
                }, mainHandler);
            }

            if (screenOn) startRefreshLoops();
        }

        private TextView addMetricCard(Context ctx, LinearLayout parent, String label, String value) {
            int padH = dpToPx(ctx, 12);
            int padV = dpToPx(ctx, 8);

            FrameLayout card = new FrameLayout(ctx);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dpToPx(ctx, 10));
            bg.setColor(CLR_SURFACE_VARIANT);
            card.setBackground(bg);
            card.setPadding(padH, padV, padH, padV);
            card.setClipToPadding(true);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView labelView = new TextView(ctx);
            labelView.setText(label);
            labelView.setTextColor(CLR_ON_SURFACE_VAR);
            labelView.setTextSize(dpToPx(ctx, 5));
            labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(labelView, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));

            TextView valueView = new TextView(ctx);
            valueView.setText(value);
            valueView.setTextColor(CLR_ON_SURFACE);
            valueView.setTextSize(dpToPx(ctx, 6));
            valueView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            valueView.setGravity(Gravity.END);
            valueView.setMinWidth(dpToPx(ctx, 30));
            row.addView(valueView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            card.addView(row, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            cardLp.topMargin = dpToPx(ctx, 6);
            parent.addView(card, cardLp);

            return valueView;
        }

        private void startRefreshLoops() {
            if (refreshing) return;
            refreshing = true;
            workerHandler.post(() -> refreshMemInfo());
            workerHandler.post(() -> refreshThermal());
            workerHandler.post(() -> refreshCpuLoop());
            workerHandler.post(() -> refreshIpLoop());
        }

        private void startTimeTicker() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        timeView.setText(new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                .format(new Date()));
                    } catch (Throwable ignored) {}
                    mainHandler.postDelayed(this, 1000);
                }
            });
        }

        private void startWorkerThread() {
            workerThread = new HandlerThread("SubDashboard-Worker");
            workerThread.start();
            workerHandler = new Handler(workerThread.getLooper());
        }

        private void refreshCpuLoop() {
            try {
                float[] s1 = readCpuStat();
                if (s1 == null) { if (screenOn) workerHandler.postDelayed(this::refreshCpuLoop, 2000); return; }
                workerHandler.postDelayed(() -> {
                    try {
                        float[] s2 = readCpuStat();
                        if (s2 == null) { if (screenOn) workerHandler.post(this::refreshCpuLoop); return; }
                        float total = s2[0] - s1[0];
                        float idle = s2[1] - s1[1];
                        final String text = total > 0
                                ? String.format(Locale.US, "%.0f%%", (1.0f - idle / total) * 100.0f)
                                : "---";
                        mainHandler.post(() -> cpuView.setText(text));
                    } catch (Throwable ignored) {}
                    if (screenOn) workerHandler.postDelayed(this::refreshCpuLoop, 2000);
                }, 1000);
            } catch (Throwable ignored) {}
        }

        private void refreshMemInfo() {
            try {
                long memTotal = 0, memAvail = 0, swapTotal = 0, swapFree = 0;
                BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"));
                String line;
                while ((line = r.readLine()) != null) {
                    if (memTotal == 0 && line.startsWith("MemTotal:"))
                        memTotal = parseKb(line);
                    else if (memAvail == 0 && line.startsWith("MemAvailable:"))
                        memAvail = parseKb(line);
                    else if (swapTotal == 0 && line.startsWith("SwapTotal:"))
                        swapTotal = parseKb(line);
                    else if (swapFree == 0 && line.startsWith("SwapFree:"))
                        swapFree = parseKb(line);
                }
                r.close();

                final String memText = formatSize(memTotal - memAvail) + " / " + formatSize(memTotal);
                final String swapText = formatSize(swapTotal - swapFree) + " / " + formatSize(swapTotal);

                mainHandler.post(() -> {
                    memView.setText(memText);
                    swapView.setText(swapText);
                });
            } catch (Throwable ignored) {}
            if (screenOn) workerHandler.postDelayed(this::refreshMemInfo, 3000);
        }

        private void refreshThermal() {
            try {
                File thermalDir = new File("/sys/class/thermal");
                File[] zones = thermalDir.listFiles();
                if (zones != null) {
                    for (File zone : zones) {
                        if (!zone.getName().startsWith("thermal_zone")) continue;
                        File typeFile = new File(zone, "type");
                        if (!typeFile.exists()) continue;
                        String type = readFirstLine(typeFile);
                        if (type == null) continue;
                        type = type.toLowerCase();

                        if (!(type.contains("cpu") || type.contains("soc")
                                || type.contains("tsens") || type.contains("ddr")
                                || type.contains("battery") || type.contains("gpu"))) continue;

                        File tempFile = new File(zone, "temp");
                        if (!tempFile.exists()) continue;
                        String tempStr = readFirstLine(tempFile);
                        if (tempStr == null || tempStr.isEmpty()) continue;

                        float temp = Float.parseFloat(tempStr.trim());
                        if (temp > 1000) temp /= 1000.0f;

                        final String tempText = String.format(Locale.US, "%.0f\u00B0C", temp);
                        mainHandler.post(() -> tempView.setText(tempText));
                        break;
                    }
                }
            } catch (Throwable ignored) {}
            if (screenOn) workerHandler.postDelayed(this::refreshThermal, 3000);
        }

        private void refreshIpLoop() {
            String ip = fetchPublicIp();
            if (ip != null) {
                mainHandler.post(() -> ipView.setText(ip));
            }
            if (screenOn) workerHandler.postDelayed(this::refreshIpLoop, 30000);
        }

        private float[] readCpuStat() {
            try {
                BufferedReader r = new BufferedReader(new FileReader("/proc/stat"));
                String line = r.readLine();
                r.close();
                if (line != null && line.startsWith("cpu ")) {
                    String[] parts = line.trim().split("\\s+");
                    long total = 0, idle = 0;
                    for (int i = 1; i < parts.length; i++) {
                        long val = Long.parseLong(parts[i]);
                        total += val;
                        if (i == 4 || i == 5) idle += val;
                    }
                    return new float[]{total, idle};
                }
            } catch (Throwable ignored) {}
            return null;
        }

        private long parseKb(String line) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 2) {
                return Long.parseLong(parts[1]) * 1024;
            }
            return 0;
        }

        private String formatSize(long bytes) {
            if (bytes >= 1073741824L)
                return String.format(Locale.US, "%.1fG", bytes / 1073741824.0);
            return String.format(Locale.US, "%.0fM", bytes / 1048576.0);
        }

        private String readFirstLine(File file) {
            try {
                BufferedReader r = new BufferedReader(new FileReader(file));
                String line = r.readLine();
                r.close();
                return line;
            } catch (Throwable ignored) {}
            return null;
        }

        private String fetchPublicIp() {
            try {
                URL url = new URL("https://api.ipify.org");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                String ip = r.readLine();
                r.close();
                conn.disconnect();
                return ip != null && !ip.isEmpty() ? ip : null;
            } catch (Throwable ignored) {}
            return null;
        }

        private LinearLayout.LayoutParams matchWrapLP() {
            return new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
        }

        private int dpToPx(Context ctx, int dp) {
            return (int) (dp * ctx.getResources().getDisplayMetrics().density);
        }

        @Override
        public void dismiss() {
            if (workerThread != null) {
                workerThread.quitSafely();
            }
            super.dismiss();
        }
    }

    private static class ExperimentalPresentation extends Presentation {

        ExperimentalPresentation(Context outerContext, Display display) {
            super(outerContext, display);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);

            Context ctx = getContext();
            Display display = getDisplay();
            int w = display.getWidth();
            int h = display.getHeight();

            Window window = getWindow();
            if (window != null) {
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
            }

            android.widget.FrameLayout root = new android.widget.FrameLayout(ctx);
            root.setBackgroundColor(0xFF000000);
            root.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

            android.view.DisplayCutout cutout = display.getCutout();
            if (cutout != null) {
                for (android.graphics.Rect r : cutout.getBoundingRects()) {
                    View hole = new View(ctx);
                    hole.setBackground(createStrokeDrawable(0, 0xFFFF0000, 5));
                    android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                            r.width(), r.height());
                    lp.leftMargin = r.left;
                    lp.topMargin = r.top;
                    root.addView(hole, lp);
                }
            }

            addCornerOutline(root,
                    display.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT),
                    display.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_RIGHT),
                    display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT),
                    display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT),
                    w, h);

            TextView txt = new TextView(ctx);
            txt.setText("904x572\ncutout left");
            txt.setTextColor(0x80FFFFFF);
            txt.setTextSize(20);
            txt.setGravity(Gravity.CENTER);
            android.widget.FrameLayout.LayoutParams tlp = new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.CENTER;
            root.addView(txt, tlp);

            int leftInset = cutout != null ? cutout.getSafeInsetLeft() : 0;
            android.view.RoundedCorner tr = display.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_RIGHT);
            android.view.RoundedCorner br = display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT);
            int cornerSafeTop = tr != null ? tr.getCenter().y : 0;
            int cornerSafeBot = br != null ? br.getCenter().y : h;

            int margin = dpToPx(ctx, 4);
            int safeLeft = leftInset + margin;
            int safeTop = cornerSafeTop + margin;
            int safeRight = w - margin;
            int safeBottom = cornerSafeBot - margin;

            View safeRect = new View(ctx);
            safeRect.setBackground(createStrokeDrawable(0x2200FF00, 0xFF00FF00, 5));
            android.widget.FrameLayout.LayoutParams slp = new android.widget.FrameLayout.LayoutParams(
                    safeRight - safeLeft, safeBottom - safeTop);
            slp.leftMargin = safeLeft;
            slp.topMargin = safeTop;
            root.addView(safeRect, slp);

            setContentView(root);
        }

        private android.graphics.drawable.Drawable createStrokeDrawable(
                int fillColor, int strokeColor, int strokeWidth) {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(fillColor);
            d.setStroke(strokeWidth, strokeColor);
            return d;
        }

        private void addCornerOutline(android.widget.FrameLayout root,
                android.view.RoundedCorner tl, android.view.RoundedCorner tr,
                android.view.RoundedCorner br, android.view.RoundedCorner bl,
                int displayW, int displayH) {
            android.view.RoundedCorner[] corners = {tl, tr, br, bl};
            float density = getContext().getResources().getDisplayMetrics().density;
            int strokeW = (int) (5 * density);
            for (android.view.RoundedCorner rc : corners) {
                if (rc == null) continue;
                int r = rc.getRadius();
                if (r <= 0) continue;
                android.graphics.Point c = rc.getCenter();
                if (c == null) continue;

                View arc = new View(getContext()) {
                    @Override
                    protected void onDraw(android.graphics.Canvas canvas) {
                        android.graphics.Paint p = new android.graphics.Paint();
                        p.setStyle(android.graphics.Paint.Style.STROKE);
                        p.setStrokeWidth(strokeW);
                        p.setColor(0xFFFF0000);
                        p.setAntiAlias(true);
                        p.setPathEffect(new android.graphics.DashPathEffect(
                                new float[]{10 * density, 10 * density}, 0));

                        android.graphics.Path path = new android.graphics.Path();
                        int px = r, py = r;
                        float startAngle = 0;

                        switch (rc.getPosition()) {
                            case android.view.RoundedCorner.POSITION_TOP_LEFT:
                                startAngle = 180; break;
                            case android.view.RoundedCorner.POSITION_TOP_RIGHT:
                                startAngle = 270; break;
                            case android.view.RoundedCorner.POSITION_BOTTOM_RIGHT:
                                startAngle = 0; break;
                            case android.view.RoundedCorner.POSITION_BOTTOM_LEFT:
                                startAngle = 90; break;
                        }
                        android.graphics.RectF oval = new android.graphics.RectF(
                                px - r, py - r, px + r, py + r);
                        path.arcTo(oval, startAngle, 90);
                        canvas.drawPath(path, p);
                    }
                };
                android.widget.FrameLayout.LayoutParams alp = new android.widget.FrameLayout.LayoutParams(
                        r * 2, r * 2);
                alp.leftMargin = c.x - r;
                alp.topMargin = c.y - r;
                root.addView(arc, alp);
            }
        }

        private int dpToPx(Context ctx, int dp) {
            return (int) (dp * ctx.getResources().getDisplayMetrics().density);
        }
    }
}
