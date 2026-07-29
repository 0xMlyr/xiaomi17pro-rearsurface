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
import com.google.android.material.button.MaterialButtonToggleGroup;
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

        MaterialTextView statusLabel = new MaterialTextView(this);
        statusLabel.setText("Tap a button to control the rear display.");
        statusLabel.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        statusLabel.setTextColor(0xFF49454F);
        statusLabel.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);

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

        android.widget.LinearLayout.LayoutParams statusLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dpToPx(20);
        inner.addView(statusLabel, statusLp);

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
            Intent intent = new Intent("top.mlyr.subscreen.KEEP_AWAKE");
            intent.putExtra("on", isChecked);
            sendBroadcast(intent);
            Snackbar.make(card,
                    "Keep awake " + (isChecked ? "ON" : "OFF"), Snackbar.LENGTH_SHORT).show();
        });
        android.widget.LinearLayout.LayoutParams toggleLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dpToPx(12);
        inner.addView(toggleKeepAwake, toggleLp);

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