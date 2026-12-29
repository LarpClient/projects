package pl.larp.pilottv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Wycisza TV na czas rozmowy telefonicznej. */
public class CallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        final SharedPreferences p = Remote.prefs(app);
        if (!"android.intent.action.PHONE_STATE".equals(intent.getAction())) return;
        String state = intent.getStringExtra("state");
        final boolean idle = "IDLE".equals(state);
        final boolean muted = p.getBoolean("callMuted", false);
        if (idle ? !muted : (muted || !p.getBoolean("callMute", false))) return;
        p.edit().putBoolean("callMuted", !idle).apply();
        final PendingResult result = goAsync();
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (!mute(app, !idle) && !idle) p.edit().putBoolean("callMuted", false).apply();
                } catch (Exception ignored) {
                    p.edit().putBoolean("callMuted", false).apply();
                } finally {
                    result.finish();
                }
            }
        }).start();
    }

    /** @return true, jeśli to my zmieniliśmy wyciszenie. */
    private static boolean mute(Context app, boolean on) throws Exception {
        SamsungTv t = Remote.tv(app);
        if (t == null || !Remote.isOn(t)) return false;
        try {
            // UPnP ustawia stan wprost; KEY_MUTE tylko przełącza
            if (on && SamsungTv.isMuted(t.host)) return false;
            SamsungTv.setMute(t.host, on);
        } catch (java.io.IOException e) {
            Remote.press(app, "KEY_MUTE");
        }
        return true;
    }
}
