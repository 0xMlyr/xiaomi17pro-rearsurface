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

public class DashboardService extends Service {

    private static final String CHANNEL_ID = "subdashboard";
    private static final int NOTIFY_ID = 1;
    private static DashboardPresentation presentation;

    @Override
    public void onCreate() {
        super.onCreate();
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
        if (intent != null && intent.hasExtra("keepAwake")) {
            boolean on = intent.getBooleanExtra("keepAwake", true);
            if (presentation != null) presentation.setKeepAwake(on);
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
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
        presentation = new DashboardPresentation(this, rear);
        presentation.show();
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
