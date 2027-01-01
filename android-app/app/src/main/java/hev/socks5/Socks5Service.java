package hev.socks5;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.io.IOException;

public class Socks5Service extends Service {
    public static final String ACTION_START = "hev.socks5.START";
    public static final String ACTION_STOP = "hev.socks5.STOP";
    public static final String EXTRA_PORT = "port";
    private static final String CHANNEL_ID = "hev_socks5_channel";
    private static final String TAG = "HevSocks5";
    private static final int HTTP_PORT = 8080;

    static {
        System.loadLibrary("hev-socks5-server");
    }

    public native boolean Socks5StartService(String configPath);
    public native boolean Socks5StopService();
    public native boolean Socks5IsRunning();

    public class LocalBinder extends Binder {
        public Socks5Service getService() { return Socks5Service.this; }
    }

    private final IBinder binder = new LocalBinder();
    private final HttpProxyServer httpProxy = new HttpProxyServer();

    public boolean isEngineRunning() {
        return Socks5IsRunning();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            boolean stopped = Socks5StopService();
            httpProxy.stop();
            Log.i(TAG, "Socks5StopService=" + stopped);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        int port = intent.getIntExtra(EXTRA_PORT, 1080);
        createChannel();
        Notification notif = buildNotification("SOCKS5 aktif di port " + port);
        startForeground(1, notif);
        File cfg = writeConfig(port);
        if (!Socks5IsRunning()) {
            boolean started = Socks5StartService(cfg.getAbsolutePath());
            Log.i(TAG, "Socks5StartService=" + started + " path=" + cfg.getAbsolutePath());
        } else {
            Log.i(TAG, "Socks5IsRunning=true");
        }
        if (!httpProxy.isRunning()) {
            try {
                httpProxy.start(HTTP_PORT);
                Log.i(TAG, "HttpProxyServer started on port " + HTTP_PORT);
            } catch (IOException e) {
                Log.e(TAG, "HttpProxyServer start failed on port " + HTTP_PORT, e);
            }
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            String status = httpProxy.isRunning()
                ? "SOCKS5: " + port + " | HTTP: " + HTTP_PORT
                : "SOCKS5: " + port + " (HTTP gagal)";
            nm.notify(1, buildNotification(status));
        }
        return START_STICKY;
    }

    private File writeConfig(int port) {
        File cfg = new File(getFilesDir(), "socks5.yml");
        String yml = "main:\n  workers: 2\n  port: " + port + "\n  listen-address: '0.0.0.0'\n  listen-ipv6-only: false\n";
        try (FileOutputStream fos = new FileOutputStream(cfg)) {
            fos.write(yml.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, "writeConfig failed", e);
        }
        return cfg;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Hev SOCKS5", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        return b.setContentTitle("Hev SOCKS5 Server")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) { return binder; }

    @Override
    public void onDestroy() {
        httpProxy.stop();
        super.onDestroy();
    }
}
