package com.example.helloapp;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "RearDisplay_Debug";

    private TextView buildTimeBanner;
    private TextView statusText;
    private TextView logText;
    private ScrollView scrollView;
    private Button btnDraw;

    private DisplayManager displayManager;
    private Display rearDisplay;
    private RearDisplayPresentation rearPresentation;

    private final StringBuilder logBuilder = new StringBuilder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        buildTimeBanner = findViewById(R.id.build_time_banner);
        statusText = findViewById(R.id.status_text);
        logText = findViewById(R.id.log_text);
        scrollView = findViewById(R.id.scroll_view);
        btnDraw = findViewById(R.id.btn_draw);

        String buildTime = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(new Date(BuildConfig.BUILD_TIMESTAMP));
        buildTimeBanner.setText("BUILD: " + buildTime + "  [LSPosed Module]");
        Log.i(TAG, "Build time: " + buildTime);

        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);

        btnDraw.setOnClickListener(v -> tryDrawOnRear());

        displayManager.registerDisplayListener(displayListener, null);

        mainHandler.postDelayed(this::enumerateAndDraw, 500);
    }

    private void enumerateAndDraw() {
        logBuilder.setLength(0);
        appendLog("=== HelloApp LSPosed Module ===");
        appendLog("Hook target: system_server (android)");
        appendLog("Hook class: com.example.helloapp.SubscreenHook");
        appendLog("Methods: addWindowBegin / hasPermission (type=2037 only)");
        appendLog("");
        appendLog("--- Display 枚举 ---");
        Display[] displays = displayManager.getDisplays();
        appendLog("设备: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        appendLog("SDK: " + android.os.Build.VERSION.SDK_INT + " | 枚举到 " + displays.length + " 个 Display");
        appendLog("");

        rearDisplay = null;

        for (int i = 0; i < displays.length; i++) {
            Display d = displays[i];
            appendLog("Display #" + i + ": id=" + d.getDisplayId()
                    + " name=" + d.getName()
                    + " state=" + displayStateToString(d.getState())
                    + " flags=0x" + Integer.toHexString(d.getFlags())
                    + " size=" + d.getWidth() + "x" + d.getHeight());
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                rearDisplay = d;
                appendLog("  *** 非主屏 ***");
            }
        }

        updateLogUI();
        statusText.setText("发现 " + displays.length + " 个 Display | 请检查 LSPosed 模块是否已激活");

        if (rearDisplay != null) {
            tryCreatePresentation(rearDisplay);
        } else {
            statusText.setText("未发现背屏 Display");
        }
    }

    private void tryDrawOnRear() {
        if (rearDisplay == null) {
            for (Display d : displayManager.getDisplays()) {
                if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    rearDisplay = d;
                    break;
                }
            }
        }
        if (rearDisplay == null) {
            Toast.makeText(this, "未找到背屏 Display", Toast.LENGTH_SHORT).show();
            return;
        }
        tryCreatePresentation(rearDisplay);
    }

    private void tryCreatePresentation(Display display) {
        appendLog("");
        appendLog(">>> Presentation: Display[" + display.getDisplayId() + "] state="
                + displayStateToString(display.getState()) + " ...");
        Log.i(TAG, "Creating Presentation on display " + display.getDisplayId()
                + " state=" + display.getState());

        if (rearPresentation != null) {
            rearPresentation.dismiss();
            rearPresentation = null;
        }

        try {
            rearPresentation = new RearDisplayPresentation(this, display);
            rearPresentation.show();
            appendLog(">>> Presentation.show() 成功");
            statusText.setText("Presentation 已创建 (Display " + display.getDisplayId() + ")");
            Toast.makeText(this, "已创建 Presentation", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            appendLog("!!! 失败: " + e.getClass().getSimpleName() + " - " + e.getMessage());
            Log.e(TAG, "Presentation failed on display " + display.getDisplayId(), e);
            statusText.setText("Presentation 失败");
            Toast.makeText(this, "失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }

        updateLogUI();
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            appendLog("[Display+] id=" + displayId);
            updateLogUI();
            enumerateAndDraw();
        }

        @Override
        public void onDisplayRemoved(int displayId) {
            appendLog("[Display-] id=" + displayId);
            updateLogUI();
        }

        @Override
        public void onDisplayChanged(int displayId) {
            appendLog("[Display~] id=" + displayId + " time="
                    + new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(new Date()));
            updateLogUI();

            if (displayId != Display.DEFAULT_DISPLAY) {
                Display d = null;
                for (Display candidate : displayManager.getDisplays()) {
                    if (candidate.getDisplayId() == displayId) {
                        d = candidate;
                        break;
                    }
                }
                if (d != null) {
                    rearDisplay = d;
                    Log.i(TAG, "Display changed: " + displayId + " state=" + d.getState());
                    tryCreatePresentation(d);
                }
            }
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        displayManager.unregisterDisplayListener(displayListener);
        if (rearPresentation != null) {
            rearPresentation.dismiss();
        }
    }

    private void appendLog(String msg) {
        logBuilder.append(msg).append("\n");
        Log.d(TAG, msg);
    }

    private void updateLogUI() {
        logText.setText(logBuilder.toString());
        scrollView.postDelayed(() -> scrollView.fullScroll(ScrollView.FOCUS_DOWN), 100);
    }

    private static String displayStateToString(int state) {
        switch (state) {
            case Display.STATE_ON: return "ON";
            case Display.STATE_OFF: return "OFF";
            case Display.STATE_DOZE: return "DOZE";
            case Display.STATE_DOZE_SUSPEND: return "DOZE_SUSPEND";
            case Display.STATE_ON_SUSPEND: return "ON_SUSPEND";
            default: return "UNKNOWN(" + state + ")";
        }
    }
}
