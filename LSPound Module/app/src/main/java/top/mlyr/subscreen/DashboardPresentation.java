package top.mlyr.subscreen;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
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

public class DashboardPresentation extends Presentation {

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
    private volatile boolean keepAwake = true;

    public DashboardPresentation(Context outerContext, Display display) {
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
            wlp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
            window.setAttributes(wlp);
        }

        Context ctx = getContext();
        mainHandler = new Handler(Looper.getMainLooper());

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF000000);
        int pad = dpToPx(ctx, 16);
        root.setPadding(pad, pad, pad, pad);

        timeView = new TextView(ctx);
        timeView.setTextColor(0xFFFFFFFF);
        timeView.setTextSize(36);
        timeView.setTypeface(null, Typeface.BOLD);
        timeView.setText(new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()));
        timeView.setGravity(Gravity.CENTER);
        root.addView(timeView, matchWrapLP());

        cpuView = addMetricRow(ctx, root, "CPU", "---");
        tempView = addMetricRow(ctx, root, "TEMP", "---");
        memView = addMetricRow(ctx, root, "RAM", "---");
        swapView = addMetricRow(ctx, root, "SWAP", "---");
        ipView = addMetricRow(ctx, root, "IP", "---");

        LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
        root.addView(new TextView(ctx), spacer);

        TextView label = new TextView(ctx);
        label.setText("SubDashboard");
        label.setTextColor(0xFF00E676);
        label.setTextSize(12);
        label.setGravity(Gravity.CENTER);
        root.addView(label, matchWrapLP());

        setContentView(root);

        startWorkerThread();
        startTimeTicker();

        android.hardware.display.DisplayManager dm =
                (android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        Display d = getDisplay();
        screenOn = d != null && d.getState() == Display.STATE_ON;
        if (dm != null) {
            dm.registerDisplayListener(new android.hardware.display.DisplayManager.DisplayListener() {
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

    public void setKeepAwake(boolean on) {
        keepAwake = on;
        Window w = getWindow();
        if (w != null) {
            if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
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
            final String m = formatSize(memTotal - memAvail) + " / " + formatSize(memTotal);
            final String s = formatSize(swapTotal - swapFree) + " / " + formatSize(swapTotal);
            mainHandler.post(() -> { memView.setText(m); swapView.setText(s); });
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
                    String ts = readFirstLine(tempFile);
                    if (ts == null || ts.isEmpty()) continue;
                    float temp = Float.parseFloat(ts.trim());
                    if (temp > 1000) temp /= 1000.0f;
                    final String tt = String.format(Locale.US, "%.0f\u00B0C", temp);
                    mainHandler.post(() -> tempView.setText(tt));
                    break;
                }
            }
        } catch (Throwable ignored) {}
        if (screenOn) workerHandler.postDelayed(this::refreshThermal, 3000);
    }

    private void refreshIpLoop() {
        String ip = fetchPublicIp();
        if (ip != null) mainHandler.post(() -> ipView.setText(ip));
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
        return parts.length >= 2 ? Long.parseLong(parts[1]) * 1024 : 0;
    }

    private String formatSize(long bytes) {
        if (bytes >= 1073741824L) return String.format(Locale.US, "%.1fG", bytes / 1073741824.0);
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

    private TextView addMetricRow(Context ctx, LinearLayout parent, String label, String value) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dpToPx(ctx, 4);
        TextView lv = new TextView(ctx);
        lv.setText(label);
        lv.setTextColor(0xFF757575);
        lv.setTextSize(12);
        lv.setTypeface(null, Typeface.BOLD);
        row.addView(lv, new LinearLayout.LayoutParams(dpToPx(ctx, 50), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView vv = new TextView(ctx);
        vv.setText(value);
        vv.setTextColor(0xFFFFFFFF);
        vv.setTextSize(14);
        vv.setTypeface(Typeface.MONOSPACE);
        vv.setGravity(Gravity.END);
        row.addView(vv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
        parent.addView(row, rlp);
        return vv;
    }

    private LinearLayout.LayoutParams matchWrapLP() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private int dpToPx(Context ctx, int dp) {
        return (int) (dp * ctx.getResources().getDisplayMetrics().density);
    }

    @Override
    public void dismiss() {
        if (workerThread != null) workerThread.quitSafely();
        super.dismiss();
    }
}
