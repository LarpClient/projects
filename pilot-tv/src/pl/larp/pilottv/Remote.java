package pl.larp.pilottv;

import android.content.Context;
import android.content.SharedPreferences;

/** Jednorazowe akcje spoza głównego ekranu (widget, kafelki, telefon, makra). Blokują. */
final class Remote {
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("tv", Context.MODE_PRIVATE);
    }

    /** Sparowany telewizor albo null — w tle nie prosimy o parowanie. */
    static SamsungTv tv(Context c) {
        SharedPreferences p = prefs(c);
        String host = p.getString("host", null);
        if (host == null || p.getString("cert", "").isEmpty()) return null;
        return new SamsungTv(host, p.getString("token", ""), p.getString("cert", ""));
    }

    static boolean isOn(SamsungTv t) {
        try {
            return !"standby".equals(SamsungTv.info(t.host, 1500).optString("PowerState"));
        } catch (Exception e) {
            return false;
        }
    }

    /** Włącza TV, jeśli śpi; czeka, aż odpowie. */
    static void powerOn(Context c, SamsungTv t) throws Exception {
        powerOn(c, t, true);
    }

    private static void powerOn(Context c, SamsungTv t, boolean wait) throws Exception {
        if (isOn(t)) return;
        boolean reachable = true;
        try {
            SamsungTv.info(t.host, 1500);
        } catch (Exception e) {
            reachable = false;
        }
        if (reachable) {
            t.key("KEY_POWER");
        } else {
            String mac = prefs(c).getString("mac", "");
            if (mac.isEmpty()) throw new IllegalStateException("brak adresu MAC");
            SamsungTv.wake(mac, t.host);
        }
        if (!wait) return; // widget ma tylko kilka sekund na odpowiedź
        for (int i = 0; i < 20 && !isOn(t); i++) Thread.sleep(500);
        Thread.sleep(3000);
    }

    static void press(Context c, String key) throws Exception {
        SamsungTv t = tv(c);
        if (t == null) throw new IllegalStateException("najpierw sparuj TV w apce");
        try {
            if (key.equals("KEY_POWER") && !isOn(t)) powerOn(c, t, false);
            else t.key(key);
            Thread.sleep(150); // daj ramce dolecieć przed zamknięciem
        } finally {
            t.disconnect();
        }
    }
}
