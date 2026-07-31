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

import androidx.startup.AppInitializer;
import app.rive.runtime.kotlin.RiveInitializer;
import top.mlyr.subscreen.presentation.HostPresentation;
import top.mlyr.subscreen.service.overlaypage.Charging;
import top.mlyr.subscreen.service.servicepage.DesktopPage;

public class SubScreenService extends Service {

    private static final String CHANNEL_ID = "subdashboard";
    private static final int NOTIFY_ID = 1;
    private static HostPresentation presentation;
    private static SubScreenService instance;

    private boolean chargingNotified;
    private boolean chargingFromSleep;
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

                boolean wasOff = !presentation.isScreenOn();
                if (wasOff) {
                    presentation.enableOverlayStandaloneMode();
                    sendBroadcast(new Intent("top.mlyr.subscreen.WAKE"));
                    chargingFromSleep = true;
                }

                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int pct = (level >= 0 && scale > 0) ? (level * 100) / scale : 50;
                presentation.overlayPageManager.show(new Charging(pct), context, presentation.getRearDisplay());

                final boolean sleepOnDismiss = chargingFromSleep;
                handler.postDelayed(() -> {
                    if (presentation != null) {
                        presentation.overlayPageManager.dismiss("charging");
                    }
                    if (sleepOnDismiss) {
                        sendBroadcast(new Intent("top.mlyr.subscreen.SLEEP"));
                        chargingFromSleep = false;
                    }
                }, 4000);
            } else if (!charging) {
                boolean wasFromSleep = chargingFromSleep;
                chargingNotified = false;
                chargingFromSleep = false;
                presentation.overlayPageManager.dismiss("charging");
                if (wasFromSleep) {
                    sendBroadcast(new Intent("top.mlyr.subscreen.SLEEP"));
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        try {
            AppInitializer.getInstance(this).initializeComponent(RiveInitializer.class);
        } catch (Throwable ignored) {}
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
        presentation.setupAndShow(new DesktopPage());
        // sendKeeperBinder();  // disabled — crash loop risk, re-enable when stable
    }

    private void sendKeeperBinder() {
        Intent i = new Intent("top.mlyr.subscreen.REGISTER_KEEPER");
        android.os.Bundle extras = new android.os.Bundle();
        extras.putBinder("binder", new android.os.Binder());
        i.putExtras(extras);
        sendBroadcast(i);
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
