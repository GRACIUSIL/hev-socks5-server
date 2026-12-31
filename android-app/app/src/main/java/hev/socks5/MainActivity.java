package hev.socks5;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 96, 48, 48);

        TextView status = new TextView(this);
        status.setText("Status: Siap (0.0.0.0)");

        EditText portInput = new EditText(this);
        portInput.setHint("Port (default 1080)");
        portInput.setText("1080");

        Button startBtn = new Button(this);
        startBtn.setText("Start SOCKS5");

        Button stopBtn = new Button(this);
        stopBtn.setText("Stop SOCKS5");

        root.addView(status);
        root.addView(portInput);
        root.addView(startBtn);
        root.addView(stopBtn);
        setContentView(root);

        startBtn.setOnClickListener(v -> {
            int port = 1080;
            try { port = Integer.parseInt(portInput.getText().toString().trim()); } catch (Exception ignored) {}
            Intent i = new Intent(this, Socks5Service.class);
            i.setAction(Socks5Service.ACTION_START);
            i.putExtra(Socks5Service.EXTRA_PORT, port);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
            status.setText("Status: Jalan di port " + port);
        });

        stopBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, Socks5Service.class);
            i.setAction(Socks5Service.ACTION_STOP);
            startService(i);
            status.setText("Status: Dihentikan");
        });
    }
}
