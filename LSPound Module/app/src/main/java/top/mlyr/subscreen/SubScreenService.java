package top.mlyr.subscreen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.IBinder;
import android.view.Display;

import top.mlyr.subscreen.presentation.HostPresentation;
import top.mlyr.subscreen.servicepage.DashboardPage;
import top.mlyr.subscreen.servicepage.ScreenViewDebug;

public class SubScreenService extends Service {

    private static final String CHANNEL_ID = "subdashboard";
    private static final int NOTIFY_ID = 1;
    private static final String[] PAGE_IDS = {"dashboard", "debug"};
    private static HostPresentation presentation;
    private static SubScreenService instance;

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
        presentation.setupAndShow(new DashboardPage());
        presentation.pageManager.register(new ScreenViewDebug());
    }

    public static void cyclePage() {
        if (presentation == null) return;
        String current = presentation.pageManager.getCurrentId();
        int idx = 0;
        if (current != null) {
            for (int i = 0; i < PAGE_IDS.length; i++) {
                if (PAGE_IDS[i].equals(current)) { idx = (i + 1) % PAGE_IDS.length; break; }
            }
        }
        presentation.pageManager.switchTo(PAGE_IDS[idx], presentation.getRearDisplay(), presentation.isScreenOn());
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
