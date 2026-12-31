package hev.socks5;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayDeque;
import java.util.Enumeration;
import java.util.Locale;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TrafficGraphView graphView;
    private TextView statusText;
    private TextView endpointText;
    private EditText portInput;
    private long prevBytes = -1;
    private boolean bound = false;
    private Socks5Service boundService;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (service instanceof Socks5Service.LocalBinder) {
                boundService = ((Socks5Service.LocalBinder) service).getService();
                bound = true;
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            bound = false;
            boundService = null;
        }
    };

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            refreshTelemetry();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 96, 48, 48);

        statusText = new TextView(this);
        statusText.setText("Status: Memeriksa...");
        statusText.setTextSize(18f);

        endpointText = new TextView(this);
        endpointText.setText("socks5h://-:1080");
        endpointText.setPadding(0, 12, 0, 24);

        graphView = new TrafficGraphView(this);
        LinearLayout.LayoutParams graphLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 360);
        graphLp.setMargins(0, 0, 0, 32);
        graphView.setLayoutParams(graphLp);

        portInput = new EditText(this);
        portInput.setHint("Port (default 1080)");
        portInput.setText("1080");

        Button startBtn = new Button(this);
        startBtn.setText("Start SOCKS5");

        Button stopBtn = new Button(this);
        stopBtn.setText("Stop SOCKS5");

        Button copyBtn = new Button(this);
        copyBtn.setText("Copy socks5h Endpoint");

        root.addView(statusText);
        root.addView(endpointText);
        root.addView(graphView);
        root.addView(portInput);
        root.addView(startBtn);
        root.addView(stopBtn);
        root.addView(copyBtn);
        setContentView(root);

        startBtn.setOnClickListener(v -> {
            int port = parsePort();
            Intent i = new Intent(this, Socks5Service.class);
            i.setAction(Socks5Service.ACTION_START);
            i.putExtra(Socks5Service.EXTRA_PORT, port);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
            bindService(new Intent(this, Socks5Service.class), conn, Context.BIND_AUTO_CREATE);
            prevBytes = -1;
        });

        stopBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, Socks5Service.class);
            i.setAction(Socks5Service.ACTION_STOP);
            startService(i);
            prevBytes = -1;
            graphView.pushSample(0f, false);
        });

        copyBtn.setOnClickListener(v -> {
            String text = "socks5h://" + detectLocalIp() + ":" + parsePort();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("socks5", text));
                Toast.makeText(this, "Disalin: " + text, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        bindService(new Intent(this, Socks5Service.class), conn, Context.BIND_AUTO_CREATE);
        handler.post(pollTask);
    }

    @Override protected void onStop() {
        super.onStop();
        handler.removeCallbacks(pollTask);
        if (bound) {
            unbindService(conn);
            bound = false;
        }
    }

    private int parsePort() {
        try { return Integer.parseInt(portInput.getText().toString().trim()); }
        catch (Exception ignored) { return 1080; }
    }

    private void refreshTelemetry() {
        boolean running = bound && boundService != null && boundService.isEngineRunning();
        String ip = detectLocalIp();
        int port = parsePort();
        long totalBytes = readTotalNetBytes();
        float kbps = 0f;
        if (prevBytes >= 0 && totalBytes >= prevBytes) {
            kbps = (totalBytes - prevBytes) / 1024f;
        }
        prevBytes = totalBytes;

        endpointText.setText("socks5h://" + ip + ":" + port);
        if (running) {
            statusText.setText(String.format(Locale.US, "AKTIF  |  %.1f KB/s", kbps));
            statusText.setTextColor(Color.parseColor("#2E7D32"));
        } else {
            statusText.setText("NONAKTIF");
            statusText.setTextColor(Color.parseColor("#C62828"));
        }
        graphView.pushSample(running ? Math.max(kbps, 2f) : 0f, running);
    }

    private long readTotalNetBytes() {
        long sum = 0;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/net/dev"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.contains(":") || line.contains("lo:")) continue;
                String[] parts = line.split(":")[1].trim().split("\s+");
                if (parts.length >= 9) {
                    sum += Long.parseLong(parts[0]) + Long.parseLong(parts[8]);
                }
            }
        } catch (Exception ignored) {}
        return sum;
    }

    private String detectLocalIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }

    private static class TrafficGraphView extends View {
        private static final int MAX_POINTS = 40;
        private final ArrayDeque<Float> values = new ArrayDeque<>();
        private boolean active = false;
        private final Paint bgPaint = new Paint();
        private final Paint gridPaint = new Paint();
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        TrafficGraphView(Context context) {
            super(context);
            for (int i = 0; i < MAX_POINTS; i++) values.addLast(0f);
            bgPaint.setColor(Color.parseColor("#14181F"));
            gridPaint.setColor(Color.parseColor("#262D38"));
            gridPaint.setStrokeWidth(2f);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(5f);
            fillPaint.setStyle(Paint.Style.FILL);
        }

        void pushSample(float kbps, boolean isActive) {
            active = isActive;
            if (values.size() >= MAX_POINTS) values.removeFirst();
            values.addLast(kbps);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            canvas.drawRoundRect(0, 0, w, h, 24f, 24f, bgPaint);
            for (int i = 1; i <= 3; i++) {
                float y = h * i / 4f;
                canvas.drawLine(0, y, w, y, gridPaint);
            }
            float maxVal = 10f;
            for (float v : values) if (v > maxVal) maxVal = v;
            int color = active ? Color.parseColor("#00E676") : Color.parseColor("#FF5252");
            linePaint.setColor(color);
            fillPaint.setColor(active ? Color.parseColor("#3300E676") : Color.parseColor("#33FF5252"));
            Path line = new Path();
            Path fill = new Path();
            float step = w / Math.max(1, MAX_POINTS - 1);
            int idx = 0;
            for (float v : values) {
                float x = idx * step;
                float norm = Math.min(1f, v / maxVal);
                float y = h - 24f - norm * (h - 48f);
                if (idx == 0) {
                    line.moveTo(x, y);
                    fill.moveTo(x, h);
                    fill.lineTo(x, y);
                } else {
                    line.lineTo(x, y);
                    fill.lineTo(x, y);
                }
                idx++;
            }
            fill.lineTo(w, h);
            fill.close();
            canvas.drawPath(fill, fillPaint);
            canvas.drawPath(line, linePaint);
        }
    }
}
