package top.mlyr.subscreen;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textview.MaterialTextView;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller =
                new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(true);

        startForegroundService(new Intent(this, DashboardService.class));

        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dpToPx(24));
        card.setCardElevation(0);
        card.setStrokeWidth(dpToPx(1));
        card.setStrokeColor(0xFFE0E0E0);
        card.setContentPadding(dpToPx(24), dpToPx(32), dpToPx(24), dpToPx(24));
        int cardMargin = dpToPx(16);
        MaterialCardView.LayoutParams cardLp = new MaterialCardView.LayoutParams(
                MaterialCardView.LayoutParams.MATCH_PARENT,
                MaterialCardView.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(cardMargin, cardMargin, cardMargin, cardMargin);
        card.setLayoutParams(cardLp);

        MaterialTextView title = new MaterialTextView(this);
        title.setText("背屏");
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineMedium);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);

        MaterialTextView subtitle = new MaterialTextView(this);
        subtitle.setText("Xiaomi 17 Pro 背屏控制");
        subtitle.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        subtitle.setTextColor(0xFF625B71);
        subtitle.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);

        MaterialButton btnSleep = new MaterialButton(this);
        btnSleep.setText("Put Rear Display to Sleep");
        btnSleep.setIconResource(com.google.android.material.R.drawable.ic_mtrl_chip_checked_circle);
        btnSleep.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        btnSleep.setOnClickListener(v -> {
            sendBroadcast(new Intent("top.mlyr.subscreen.SLEEP"));
            Snackbar.make(card, "Sleep command sent", Snackbar.LENGTH_SHORT).show();
        });

        MaterialButton btnWake = new MaterialButton(this);
        btnWake.setText("Wake Rear Display");
        btnWake.setIconResource(com.google.android.material.R.drawable.ic_mtrl_chip_checked_circle);
        btnWake.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        btnWake.setOnClickListener(v -> {
            sendBroadcast(new Intent("top.mlyr.subscreen.WAKE"));
            Snackbar.make(card, "Wake command sent", Snackbar.LENGTH_SHORT).show();
        });

        View spacer1 = new View(this);
        View spacer2 = new View(this);

        android.widget.LinearLayout inner = new android.widget.LinearLayout(this);
        inner.setOrientation(android.widget.LinearLayout.VERTICAL);
        inner.setGravity(Gravity.CENTER_HORIZONTAL);

        inner.addView(title, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.LinearLayout.LayoutParams subLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dpToPx(4);
        inner.addView(subtitle, subLp);

        android.widget.LinearLayout.LayoutParams sp1Lp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(24));
        inner.addView(spacer1, sp1Lp);

        android.widget.LinearLayout.LayoutParams btnLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dpToPx(8);
        inner.addView(btnSleep, btnLp);

        com.google.android.material.materialswitch.MaterialSwitch toggleKeepAwake =
                new com.google.android.material.materialswitch.MaterialSwitch(this);
        toggleKeepAwake.setChecked(true);
        toggleKeepAwake.setText("Keep Awake");
        toggleKeepAwake.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Intent si = new Intent(this, DashboardService.class);
            si.putExtra("keepAwake", isChecked);
            startService(si);
            Snackbar.make(card,
                    "Keep awake " + (isChecked ? "ON" : "OFF"), Snackbar.LENGTH_SHORT).show();
        });
        android.widget.LinearLayout.LayoutParams toggleLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dpToPx(12);
        inner.addView(toggleKeepAwake, toggleLp);

        android.widget.LinearLayout brightRow = new android.widget.LinearLayout(this);
        brightRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        brightRow.setGravity(Gravity.CENTER_VERTICAL);

        MaterialTextView brightLabel = new MaterialTextView(this);
        brightLabel.setText("Brightness");
        brightLabel.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        brightLabel.setMinWidth(dpToPx(90));
        brightRow.addView(brightLabel);

        com.google.android.material.slider.Slider brightSlider =
                new com.google.android.material.slider.Slider(this);
        brightSlider.setValueFrom(0f);
        brightSlider.setValueTo(1f);
        brightSlider.setStepSize(0.01f);
        brightSlider.setValue(0.5f);
        final boolean[] wakeSent = {false};
        brightSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (fromUser) {
                if (!wakeSent[0]) {
                    sendBroadcast(new Intent("top.mlyr.subscreen.WAKE"));
                    wakeSent[0] = true;
                }
                Intent intent = new Intent("top.mlyr.subscreen.BRIGHTNESS");
                intent.putExtra("value", value);
                sendBroadcast(intent);
            }
        });
        brightSlider.addOnSliderTouchListener(new com.google.android.material.slider.Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(com.google.android.material.slider.Slider slider) {
                wakeSent[0] = false;
            }
            @Override
            public void onStopTrackingTouch(com.google.android.material.slider.Slider slider) {}
        });
        android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        brightRow.addView(brightSlider, slp);

        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dpToPx(8);
        inner.addView(brightRow, blp);

        com.google.android.material.materialswitch.MaterialSwitch autoBriSwitch =
                new com.google.android.material.materialswitch.MaterialSwitch(this);
        autoBriSwitch.setText("Auto Brightness");
        autoBriSwitch.setChecked(true);
        autoBriSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Intent i = new Intent("top.mlyr.subscreen.AUTO_BRIGHTNESS");
            i.putExtra("enable", isChecked);
            sendBroadcast(i);
        });
        android.widget.LinearLayout.LayoutParams absLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        absLp.topMargin = dpToPx(8);
        inner.addView(autoBriSwitch, absLp);

        inner.addView(btnWake, btnLp);

        android.widget.LinearLayout.LayoutParams sp2Lp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(8));
        inner.addView(spacer2, sp2Lp);

        card.addView(inner);

        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(0xFFFFFBFE);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            WindowInsetsCompat compat = WindowInsetsCompat.toWindowInsetsCompat(insets, v);
            int top = compat.getInsets(WindowInsetsCompat.Type.systemBars()).top;
            int bottom = compat.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            v.setPadding(v.getPaddingLeft(), top, v.getPaddingRight(), bottom);
            return insets;
        });
        root.setClipToPadding(false);

        android.widget.FrameLayout.LayoutParams contentLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
        contentLp.gravity = Gravity.CENTER;
        root.addView(card, contentLp);

        setContentView(root);
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }
}
