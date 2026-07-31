package top.mlyr.subscreen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;

import top.mlyr.subscreen.presentation.HostPresentation;
import top.mlyr.subscreen.service.overlaypage.Charging;
import top.mlyr.subscreen.service.servicepage.DashboardPage;
import top.mlyr.subscreen.service.servicepage.ScreenViewDebug;

public class SubScreenService extends Service {

    private static final String CHANNEL_ID = "subdashboard";
    private static final int NOTIFY_ID = 1;
    private static final String[] PAGE_IDS = {"dashboard", "debug"};
    private static HostPresentation presentation;
    private static SubScreenService instance;

    private boolean chargingNotified;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction()) || presentation == null) return;
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            boolean charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL);

            if (charging && !chargingNotified) {
                chargingNotified = true;
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int pct = (level >= 0 && scale > 0) ? (level * 100) / scale : 50;
                presentation.overlayPageManager.show(new Charging(pct), context, presentation.getRearDisplay());
                handler.postDelayed(() -> presentation.overlayPageManager.dismiss("charging"), 4000);
            } else if (!charging) {
                chargingNotified = false;
                presentation.overlayPageManager.dismiss("charging");
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "SubDashboard",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Rear display dashboard");
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        startForeground(NOTIFY_ID, buildNotification());
        createPresentation();
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            if (intent.hasExtra("keepAwake")) {
                boolean on = intent.getBooleanExtra("keepAwake", true);
                if (presentation != null) presentation.setKeepAwake(on);
            }
            if ("top.mlyr.subscreen.CYCLE_PAGE".equals(intent.getAction())) {
                cyclePage();
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(batteryReceiver); } catch (Throwable ignored) {}
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
        super.onDestroy();
    }

    private void createPresentation() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;
        Display rear = null;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() == 1) { rear = d; break; }
        }
        if (rear == null) return;

        presentation = new HostPresentation(this, rear);
        presentation.setupAndShow(new ScreenViewDebug());
        presentation.servicePageManager.register(new DashboardPage());
    }

    public static void cyclePage() {
        if (presentation == null) return;
        String current = presentation.servicePageManager.getCurrentId();
        int idx = 0;
        if (current != null) {
            for (int i = 0; i < PAGE_IDS.length; i++) {
                if (PAGE_IDS[i].equals(current)) { idx = (i + 1) % PAGE_IDS.length; break; }
            }
        }
        presentation.servicePageManager.switchTo(PAGE_IDS[idx], presentation.getRearDisplay(), presentation.isScreenOn());
        if (instance != null) {
            Intent ri = new Intent("top.mlyr.subscreen.PAGE_CHANGED");
            ri.putExtra("pageId", PAGE_IDS[idx]);
            instance.sendBroadcast(ri);
        }
    }

    private Notification buildNotification() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("SubDashboard")
                .setContentText("Rear display active")
                .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
