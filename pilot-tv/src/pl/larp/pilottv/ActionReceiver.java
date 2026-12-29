package pl.larp.pilottv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Klawisze z widgetu. */
public class ActionReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        final String key = intent.getAction();
        if (key == null || !key.startsWith("KEY_")) return;
        send(context.getApplicationContext(), key, goAsync());
    }

    static void send(final Context app, final String key, final BroadcastReceiver.PendingResult result) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Remote.press(app, key);
                } catch (Exception e) {
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        public void run() { Toast.makeText(app, "Pilot TV: brak połączenia", Toast.LENGTH_SHORT).show(); }
                    });
                } finally {
                    if (result != null) result.finish();
                }
            }
        }).start();
    }
}
