package top.mlyr.subscreen;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(64, 64, 64, 64);

        TextView title = new TextView(this);
        title.setText("SubDashboard\nBack Screen Control");
        title.setTextSize(18);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        Button btnSleep = new Button(this);
        btnSleep.setText("Simulate Sleep");
        btnSleep.setOnClickListener(v -> {
            sendBroadcast(new Intent("top.mlyr.subscreen.SLEEP").setPackage(getPackageName()));
            Toast.makeText(this, "Sleep command sent", Toast.LENGTH_SHORT).show();
        });
        root.addView(btnSleep);

        Button btnWake = new Button(this);
        btnWake.setText("Simulate Wake");
        btnWake.setOnClickListener(v -> {
            sendBroadcast(new Intent("top.mlyr.subscreen.WAKE").setPackage(getPackageName()));
            Toast.makeText(this, "Wake command sent", Toast.LENGTH_SHORT).show();
        });
        root.addView(btnWake);

        setContentView(root);
    }
}
