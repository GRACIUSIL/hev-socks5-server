package hev.socks5;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public class Socks5Service extends Service {
    public static final String ACTION_START = "hev.socks5.START";
    public static final String ACTION_STOP = "hev.socks5.STOP";
    public static final String EXTRA_PORT = "port";
    private static final String CHANNEL_ID = "hev_socks5_channel";

    static {
        System.loadLibrary("hev-socks5-server");
    }

    public native boolean Socks5StartService(String configPath);
    public native boolean Socks5StopService();
    public native boolean Socks5IsRunning();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Socks5StopService();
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
            Socks5StartService(cfg.getAbsolutePath());
        }
        return START_STICKY;
    }

    private File writeConfig(int port) {
        File cfg = new File(getFilesDir(), "socks5.yml");
        String yml = "main:\n  workers: 1\n  listen-address: '0.0.0.0'\n  listen-port: " + port + "\n";
        try (FileOutputStream fos = new FileOutputStream(cfg)) {
            fos.write(yml.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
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
    public IBinder onBind(Intent intent) { return null; }
}
