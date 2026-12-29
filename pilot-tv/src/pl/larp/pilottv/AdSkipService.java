package pl.larp.pilottv;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** Trzyma połączenie z YouTube na TV, gdy apka jest w tle. */
public class AdSkipService extends Service {
    static final String STOP = "pl.larp.pilottv.STOP";
    private static final String CHANNEL = "ads";
    private static final int ID = 1;

    static volatile String status = "";
    static volatile int skipped;

    private YouTubeLounge lounge;
    private String screenId;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences("tv", MODE_PRIVATE);
        String screen = prefs.getString("ytScreen", "");
        startForeground(ID, notification(status.isEmpty() ? "Łączenie z YouTube…" : status));
        if ((intent != null && STOP.equals(intent.getAction())) || screen.isEmpty()) {
            prefs.edit().putBoolean("ytOn", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (lounge != null && screen.equals(screenId)) {
            lounge.sponsors = prefs.getBoolean("ytSponsor", true);
            return START_STICKY;
        }
        stopLounge();
        screenId = screen;
        lock();
        lounge = new YouTubeLounge(screen, new YouTubeLounge.Listener() {
            public void status(String text) { show(text); }
            public void skipped() {
                skipped++;
                show("Pomijanie działa");
            }
        });
        lounge.sponsors = prefs.getBoolean("ytSponsor", true);
        final YouTubeLounge current = lounge;
        new Thread(new Runnable() { public void run() { current.run(); } }).start();
        return START_STICKY;
    }

    private void show(String text) {
        if (lounge == null) return;
        status = text;
        String full = skipped > 0 ? text + " · pominięte: " + skipped : text;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(ID, notification(full));
    }

    private void lock() {
        if (wake != null) return;
        wake = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pilottv:ads");
        wake.acquire();
        wifi = ((WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pilottv:ads");
        wifi.acquire();
    }

    private void stopLounge() {
        final YouTubeLounge old = lounge;
        lounge = null;
        if (old != null) new Thread(new Runnable() { public void run() { old.stop(); } }).start();
    }

    @Override public void onDestroy() {
        stopLounge();
        if (wake != null) wake.release();
        if (wifi != null) wifi.release();
        status = "";
        super.onDestroy();
    }

    // Kanały powiadomień są od API 26, a budujemy ze starszym android.jar — stąd refleksja.
    private void createChannel() {
        try {
            Class<?> type = Class.forName("android.app.NotificationChannel");
            Object channel = type.getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "Pomijanie reklam", 2);
            NotificationManager.class.getMethod("createNotificationChannel", type)
                    .invoke(getSystemService(NOTIFICATION_SERVICE), channel);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Notification notification(String text) {
        int immutable = 0x04000000; // PendingIntent.FLAG_IMMUTABLE
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), immutable);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, AdSkipService.class).setAction(STOP), immutable);
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(R.drawable.ff)
                .setContentTitle("Pilot TV: reklamy")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(R.drawable.pause, "Wyłącz", stop);
        try {
            Notification.Builder.class.getMethod("setChannelId", String.class).invoke(b, CHANNEL);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return b.build();
    }
}
