package pl.larp.pilottv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int BG = 0xff0b0b0d, CARD = 0xff1d1d21, KEY = 0xff2c2c32, FG = 0xfff2f2f4,
            DIM = 0xff8b8b94, RED = 0xffe5484d, GREEN = 0xff3dd68c, YELLOW = 0xfff5c542;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private SamsungTv tv;
    private TextView title, status;
    private boolean scanning, moveQueued;
    private float moveX, moveY;
    private View dpad, touchpad;
    private TextView ads;
    private LinearLayout appRow;
    private Extras extras;

    /** Akcja na TV wykonywana w tle. */
    private interface Job { void run(SamsungTv t) throws Exception; }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        extras = new Extras(this, new Runnable() { public void run() { fillApps(); } },
                new Runnable() { public void run() { pairYouTube(); } });
        setContentView(build());
        load();
        if (tv == null) pickTv();
    }

    @Override protected void onStart() {
        super.onStart();
        // połącz od razu, żeby pierwszy klik nie czekał
        if (tv != null && !tv.token.isEmpty()) run(new Job() {
            public void run(SamsungTv t) throws Exception { t.connect(); }
        });
    }

    @Override protected void onStop() {
        super.onStop();
        final SamsungTv t = tv;
        if (t != null) io.execute(new Runnable() { public void run() { t.disconnect(); } });
    }

    // ---------- TV ----------

    private void load() {
        String host = prefs.getString("host", null);
        if (host == null) return;
        tv = new SamsungTv(host, prefs.getString("token", ""), prefs.getString("cert", ""));
        title.setText(prefs.getString("name", host));
        setStatus(host, DIM);
    }

    private void setStatus(String text, int color) {
        status.setText("●  " + text);
        status.setTextColor(color);
    }

    private void post(final String text, final int color) {
        ui.post(new Runnable() { public void run() { setStatus(text, color); } });
    }

    private void run(final Job job) {
        final SamsungTv t = tv;
        if (t == null) { pickTv(); return; }
        io.execute(new Runnable() {
            public void run() {
                try {
                    if (!t.connected()) post(t.token.isEmpty() ? "Kliknij „Zezwól” na telewizorze…" : "Łączenie…", YELLOW);
                    job.run(t);
                    if (t.connected()) {
                        prefs.edit().putString("token", t.token).putString("cert", t.fingerprint).apply();
                        post("Połączono", GREEN);
                    }
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    if (m.contains("CERT_CHANGED")) post("Certyfikat TV się zmienił — wybierz TV ponownie", RED);
                    else if (m.contains("UNAUTHORIZED")) post("TV odmówił dostępu (patrz: Menedżer urządzeń na TV)", RED);
                    else post("Brak połączenia z TV", RED);
                }
            }
        });
    }

    private void key(final String key) {
        run(new Job() { public void run(SamsungTv t) throws Exception { t.key(key); } });
    }

    private void launch(final String id) {
        run(new Job() { public void run(SamsungTv t) throws Exception { t.launch(id); } });
    }

    private void power() {
        final SamsungTv t = tv;
        if (t == null) { pickTv(); return; }
        final String mac = prefs.getString("mac", "");
        io.execute(new Runnable() {
            public void run() {
                boolean alive;
                try {
                    SamsungTv.info(t.host, 1500);
                    alive = true;
                } catch (Exception e) {
                    alive = false;
                }
                try {
                    if (alive) {
                        t.key("KEY_POWER");
                        post("Wysłano: zasilanie", GREEN);
                    } else if (!mac.isEmpty()) {
                        t.disconnect();
                        SamsungTv.wake(mac, t.host);
                        post("Budzę telewizor…", YELLOW);
                    } else {
                        post("TV nie odpowiada", RED);
                    }
                } catch (Exception e) {
                    post("Nie udało się wysłać", RED);
                }
            }
        });
    }

    private void save(String host, JSONObject info) {
        String name = info == null ? host : info.optString("name", host);
        String mac = info == null ? "" : info.optString("wifiMac", "");
        boolean same = host.equals(prefs.getString("host", ""));
        SharedPreferences.Editor e = prefs.edit().putString("host", host).putString("name", name);
        if (info != null || !same) e.putString("mac", mac);
        e.remove("cert");
        if (!same) e.remove("token");
        e.apply();
        final SamsungTv old = tv;
        if (old != null) old.disconnect();
        load();
        run(new Job() { public void run(SamsungTv t) throws Exception { t.connect(); } });
    }

    private void pickTv() {
        if (scanning) return;
        scanning = true;
        setStatus("Szukam telewizora w Wi-Fi…", YELLOW);
        new Thread(new Runnable() {
            public void run() {
                final Map<String, JSONObject> found = scan();
                ui.post(new Runnable() {
                    public void run() {
                        scanning = false;
                        if (!isFinishing()) showFound(found);
                    }
                });
            }
        }).start();
    }

    private static Map<String, JSONObject> scan() {
        final Map<String, JSONObject> found = new ConcurrentSkipListMap<String, JSONObject>();
        Set<String> prefixes = new HashSet<String>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || !(n.getName().startsWith("wlan") || n.getName().startsWith("eth")
                        || n.getName().startsWith("ap") || n.getName().startsWith("swlan"))) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String s = a.getHostAddress();
                        prefixes.add(s.substring(0, s.lastIndexOf('.') + 1));
                    }
            }
        } catch (SocketException ignored) { }
        ExecutorService pool = Executors.newFixedThreadPool(48);
        for (final String prefix : prefixes)
            for (int i = 1; i < 255; i++) {
                final String host = prefix + i;
                pool.execute(new Runnable() {
                    public void run() {
                        try {
                            found.put(host, SamsungTv.info(host, 900));
                        } catch (Exception ignored) { }
                    }
                });
            }
        pool.shutdown();
        try { pool.awaitTermination(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return found;
    }

    private void showFound(final Map<String, JSONObject> found) {
        if (tv == null) setStatus("Nie wybrano TV", DIM);
        else setStatus(tv.host, DIM);
        final List<String> hosts = new ArrayList<String>(found.keySet());
        List<String> labels = new ArrayList<String>();
        for (String h : hosts) labels.add(found.get(h).optString("name", "TV") + "\n" + h);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(hosts.isEmpty() ? "Nie znaleziono TV" : "Wybierz telewizor")
                .setNeutralButton("Wpisz IP", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { askIp(); }
                })
                .setPositiveButton("Szukaj ponownie", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { pickTv(); }
                })
                .setNegativeButton("Zamknij", null);
        if (hosts.isEmpty())
            b.setMessage("Włącz telewizor i sprawdź, czy telefon jest w tej samej sieci Wi-Fi.");
        else
            b.setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    save(hosts.get(which), found.get(hosts.get(which)));
                }
            });
        b.show();
    }

    private void askIp() {
        final EditText input = new EditText(this);
        input.setHint("np. 192.168.1.50");
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(this).setTitle("Adres IP telewizora").setView(input)
                .setNegativeButton("Anuluj", null)
                .setPositiveButton("Połącz", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String host = input.getText().toString().trim();
                        if (!host.matches("(\\d{1,3}\\.){3}\\d{1,3}")) {
                            setStatus("Niepoprawny adres IP", RED);
                            return;
                        }
                        new Thread(new Runnable() {
                            public void run() {
                                JSONObject info = null;
                                try { info = SamsungTv.info(host, 2500); } catch (Exception ignored) { }
                                final JSONObject result = info;
                                ui.post(new Runnable() { public void run() { save(host, result); } });
                            }
                        }).start();
                    }
                }).show();
    }

    // Przyciski głośności telefonu sterują telewizorem
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP) { key("KEY_VOLUP"); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { key("KEY_VOLDOWN"); return true; }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return true;
        return super.onKeyUp(code, e);
    }

    // ---------- Widok ----------

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private LinearLayout box(int orientation) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(orientation);
        l.setGravity(Gravity.CENTER);
        return l;
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** Dotyk z wibracją; przy repeat przytrzymanie powtarza akcję. */
    private void press(View v, final Runnable action, boolean repeat) {
        v.setClickable(true);
        if (!repeat) {
            v.setOnClickListener(new View.OnClickListener() {
                public void onClick(View view) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    action.run();
                }
            });
            v.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View view, MotionEvent e) {
                    if (e.getAction() == MotionEvent.ACTION_DOWN) view.setAlpha(0.55f);
                    else if (e.getAction() != MotionEvent.ACTION_MOVE) view.setAlpha(1f);
                    return false;
                }
            });
            return;
        }
        final Runnable again = new Runnable() {
            public void run() {
                action.run();
                ui.postDelayed(this, 180);
            }
        };
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    view.setAlpha(0.55f);
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    action.run();
                    ui.postDelayed(again, 450);
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.setAlpha(1f);
                    ui.removeCallbacks(again);
                }
                return true;
            }
        });
    }

    private Runnable send(final String key) {
        return new Runnable() { public void run() { key(key); } };
    }

    private View icon(int res, int tint, String label, Runnable action) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setColorFilter(tint);
        b.setBackground(round(KEY, 32));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(label);
        press(b, action, false);
        return b;
    }

    private LinearLayout row(LinearLayout parent, int height) {
        LinearLayout r = box(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(height));
        p.topMargin = dp(14);
        parent.addView(r, p);
        return r;
    }

    private void cell(LinearLayout r, View v, int w, int h) {
        FrameLayout f = new FrameLayout(this);
        f.addView(v, new FrameLayout.LayoutParams(w < 0 ? -1 : dp(w), dp(h), Gravity.CENTER));
        r.addView(f, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private View rocker(String label, String up, String down) {
        LinearLayout l = box(LinearLayout.VERTICAL);
        l.setBackground(round(KEY, 40));
        String[] signs = label.equals("VOL") ? new String[]{"+", "−"} : new String[]{"▲", "▼"};
        for (int i = 0; i < 3; i++) {
            TextView t = i == 1 ? text(label, 14, DIM) : text(signs[i / 2], label.equals("VOL") ? 32 : 20, FG);
            if (i != 1) {
                t.setContentDescription(label + (i == 0 ? " w górę" : " w dół"));
                press(t, send(i == 0 ? up : down), true);
            }
            l.addView(t, new LinearLayout.LayoutParams(-1, 0, i == 1 ? 2 : 3));
        }
        return l;
    }

    /** Skróty na dole; przytrzymanie zmienia aplikację. */
    private void fillApps() {
        appRow.removeAllViews();
        List<Apps.App> apps = extras.shortcuts();
        for (int i = 0; i < apps.size(); i++) {
            final Apps.App a = apps.get(i);
            final int index = i;
            TextView t = text(a.name, 13, Color.WHITE);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setMaxLines(1);
            t.setBackground(round(colorFor(a.name), 14));
            press(t, new Runnable() { public void run() { launch(a.id); } }, false);
            t.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    extras.changeShortcut(index);
                    return true;
                }
            });
            cell(appRow, t, 80, 46);
        }
    }

    private static int colorFor(String name) {
        if (name.startsWith("YouTube")) return 0xffc4161c;
        if (name.startsWith("Netflix")) return 0xff831010;
        if (name.startsWith("Prime")) return 0xff1369a8;
        if (name.startsWith("Disney")) return 0xff14307a;
        if (name.startsWith("Spotify")) return 0xff147a3d;
        return KEY;
    }

    private void voice() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Powiedz, co wpisać na TV");
        try {
            startActivityForResult(i, 3);
        } catch (ActivityNotFoundException e) {
            setStatus("Brak rozpoznawania mowy w telefonie", RED);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 3 || result != RESULT_OK || data == null) return;
        ArrayList<String> heard = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (heard == null || heard.isEmpty()) return;
        final String s = heard.get(0);
        Toast.makeText(this, "Wpisuję: " + s, Toast.LENGTH_SHORT).show();
        run(new Job() { public void run(SamsungTv t) throws Exception { t.text(s); } });
    }

    private void tool(LinearLayout r, String label, Runnable action) {
        TextView t = text(label, 13, FG);
        t.setBackground(round(KEY, 20));
        press(t, action, false);
        cell(r, t, 80, 40);
    }

    private View build() {
        LinearLayout root = box(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(16));
        root.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);

        LinearLayout header = box(LinearLayout.VERTICAL);
        header.setBackground(round(CARD, 20));
        header.setPadding(dp(12), dp(10), dp(12), dp(10));
        title = text("Wybierz telewizor", 19, FG);
        status = text("", 13, DIM);
        header.addView(title);
        header.addView(status);
        press(header, new Runnable() { public void run() { pickTv(); } }, false);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tools = row(root, 40);
        tool(tools, "Głos", new Runnable() { public void run() { voice(); } });
        tool(tools, "Aplikacje", new Runnable() { public void run() { extras.allApps(); } });
        tool(tools, "Makra", new Runnable() { public void run() { extras.macroList(); } });
        tool(tools, "Opcje", new Runnable() { public void run() { extras.options(); } });

        LinearLayout r = row(root, 64);
        cell(r, icon(R.drawable.power, RED, "Zasilanie", new Runnable() { public void run() { power(); } }), 56, 56);
        cell(r, icon(R.drawable.source, FG, "Źródło", send("KEY_SOURCE")), 56, 56);
        cell(r, icon(R.drawable.keyboard, FG, "Klawiatura", new Runnable() { public void run() { typeDialog(); } }), 56, 56);
        cell(r, icon(R.drawable.grid, FG, "Więcej", new Runnable() { public void run() { moreDialog(); } }), 56, 56);
        cell(r, icon(R.drawable.mouse, FG, "Myszka", new Runnable() { public void run() { toggleMouse(); } }), 56, 56);

        LinearLayout.LayoutParams pad = new LinearLayout.LayoutParams(dp(220), dp(220));
        pad.topMargin = dp(16);
        dpad = new DPad(this);
        touchpad = touchpad();
        touchpad.setVisibility(View.GONE);
        FrameLayout center = new FrameLayout(this);
        center.addView(dpad, new FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER));
        center.addView(touchpad, new FrameLayout.LayoutParams(-1, -1));
        pad.width = -1;
        root.addView(center, pad);

        r = row(root, 62);
        cell(r, icon(R.drawable.back, FG, "Wstecz", send("KEY_RETURN")), 84, 56);
        cell(r, icon(R.drawable.home, FG, "Ekran główny", send("KEY_HOME")), 84, 56);
        cell(r, icon(R.drawable.menu, FG, "Menu", send("KEY_MENU")), 84, 56);

        r = row(root, 168);
        cell(r, rocker("VOL", "KEY_VOLUP", "KEY_VOLDOWN"), 80, 168);
        LinearLayout mid = box(LinearLayout.VERTICAL);
        mid.addView(icon(R.drawable.mute, FG, "Wycisz", send("KEY_MUTE")), new LinearLayout.LayoutParams(dp(62), dp(62)));
        LinearLayout.LayoutParams amb = new LinearLayout.LayoutParams(dp(62), dp(62));
        amb.topMargin = dp(20);
        mid.addView(icon(R.drawable.ambient, FG, "Ambient Mode", send("KEY_AMBIENT")), amb);
        cell(r, mid, 80, 168);
        cell(r, rocker("CH", "KEY_CHUP", "KEY_CHDOWN"), 80, 168);

        r = row(root, 52);
        cell(r, icon(R.drawable.rew, FG, "Przewiń w tył", send("KEY_REWIND")), 72, 48);
        cell(r, icon(R.drawable.play, FG, "Odtwarzaj", send("KEY_PLAY")), 72, 48);
        cell(r, icon(R.drawable.pause, FG, "Pauza", send("KEY_PAUSE")), 72, 48);
        cell(r, icon(R.drawable.ff, FG, "Przewiń w przód", send("KEY_FF")), 72, 48);

        appRow = row(root, 48);
        fillApps();

        ads = text("", 14, FG);
        press(ads, new Runnable() { public void run() { toggleAds(); } }, false);
        ads.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { pairYouTube(); return true; }
        });
        LinearLayout.LayoutParams adsSize = new LinearLayout.LayoutParams(-1, dp(52));
        adsSize.topMargin = dp(10);
        root.addView(ads, 1, adsSize); // tuż pod nazwą TV, widoczne bez przewijania

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.addView(root);
        return scroll;
    }

    // ---------- Reklamy na YouTube ----------

    private final Runnable showAds = new Runnable() {
        public void run() {
            boolean on = prefs.getBoolean("ytOn", false);
            String state = AdSkipService.status.isEmpty() ? "włączone" : AdSkipService.status;
            if (AdSkipService.skipped > 0) state += " · pominięte: " + AdSkipService.skipped;
            ads.setText(on ? "Pomijaj reklamy: WŁ\n" + state : "Pomijaj reklamy na YouTube: WYŁ");
            ads.setBackground(round(on ? 0xff1f5c40 : KEY, 24));
            ui.postDelayed(this, 1000);
        }
    };

    @Override protected void onResume() {
        super.onResume();
        if (prefs.getBoolean("ytOn", false)) startAds();
        showAds.run();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && prefs.getBoolean("ytOn", false)) startService(new Intent(this, AdSkipService.class));
    }

    @Override protected void onPause() {
        ui.removeCallbacks(showAds);
        super.onPause();
    }

    private void toggleAds() {
        if (prefs.getString("ytScreen", "").isEmpty()) {
            pairYouTube();
            return;
        }
        boolean on = !prefs.getBoolean("ytOn", false);
        prefs.edit().putBoolean("ytOn", on).apply();
        if (on) startAds();
        else stopService(new Intent(this, AdSkipService.class));
        ui.removeCallbacks(showAds);
        showAds.run();
    }

    private void startAds() {
        // Android 13+ pyta o zgodę na powiadomienia
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("askedNotify", false)) {
            prefs.edit().putBoolean("askedNotify", true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        startService(new Intent(this, AdSkipService.class));
    }

    private void pairYouTube() {
        final EditText input = new EditText(this);
        input.setHint("12 cyfr");
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(this).setTitle("Kod z YouTube na TV")
                .setMessage("Na telewizorze: YouTube → Ustawienia → Połącz za pomocą kodu TV")
                .setView(input)
                .setNegativeButton("Anuluj", null)
                .setPositiveButton("Połącz", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String code = input.getText().toString();
                        ads.setText("Parowanie z YouTube…");
                        new Thread(new Runnable() {
                            public void run() {
                                try {
                                    final YouTubeLounge.Screen s = YouTubeLounge.pair(code);
                                    ui.post(new Runnable() {
                                        public void run() {
                                            prefs.edit().putString("ytScreen", s.id).putBoolean("ytOn", true).apply();
                                            startAds();
                                            Toast.makeText(MainActivity.this, "Połączono: " + s.name, Toast.LENGTH_LONG).show();
                                        }
                                    });
                                } catch (Exception e) {
                                    ui.post(new Runnable() {
                                        public void run() {
                                            Toast.makeText(MainActivity.this,
                                                    "Nie udało się. Sprawdź kod i internet.", Toast.LENGTH_LONG).show();
                                        }
                                    });
                                }
                            }
                        }).start();
                    }
                }).show();
    }

    private void toggleMouse() {
        boolean mouse = touchpad.getVisibility() != View.VISIBLE;
        touchpad.setVisibility(mouse ? View.VISIBLE : View.GONE);
        dpad.setVisibility(mouse ? View.INVISIBLE : View.VISIBLE);
    }

    /** Jeden palec rusza kursorem, stuknięcie klika, dwa palce przewijają. */
    private View touchpad() {
        final TextView pad = text("Przesuń palcem: kursor\nStuknij: klik\nDwa palce góra/dół: przewijanie", 13, DIM);
        pad.setBackground(round(CARD, 24));
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        pad.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY, lastX, lastY;
            private boolean moved, scrolling;
            private long downAt;

            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        startX = lastX = e.getX();
                        startY = lastY = e.getY();
                        moved = scrolling = false;
                        downAt = e.getEventTime();
                        break;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        scrolling = true;
                        lastY = e.getY(0);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (scrolling) {
                            if (e.getPointerCount() < 2) break;
                            float dy = e.getY(0) - lastY;
                            if (Math.abs(dy) > dp(30)) {
                                key(dy > 0 ? "KEY_UP" : "KEY_DOWN");
                                lastY = e.getY(0);
                            }
                            break;
                        }
                        if (!moved && Math.hypot(e.getX() - startX, e.getY() - startY) > slop) moved = true;
                        if (moved) moveCursor((e.getX() - lastX) * 1.6f / density(), (e.getY() - lastY) * 1.6f / density());
                        lastX = e.getX();
                        lastY = e.getY();
                        break;
                    case MotionEvent.ACTION_UP:
                        if (!moved && !scrolling && e.getEventTime() - downAt < 400) {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                            key("KEY_ENTER");
                        }
                        break;
                }
                return true;
            }
        });
        return pad;
    }

    private float density() { return getResources().getDisplayMetrics().density; }

    // Ruchy palca zbieramy i wysyłamy paczkami, żeby nie zapchać połączenia.
    private void moveCursor(float dx, float dy) {
        moveX += dx;
        moveY += dy;
        if (!moveQueued) {
            moveQueued = true;
            ui.postDelayed(flushMove, 30);
        }
    }

    private final Runnable flushMove = new Runnable() {
        public void run() {
            final int dx = Math.round(moveX), dy = Math.round(moveY);
            moveX -= dx;
            moveY -= dy;
            final SamsungTv t = tv;
            if (t == null || (dx == 0 && dy == 0)) {
                moveQueued = false;
                return;
            }
            io.execute(new Runnable() {
                public void run() {
                    try {
                        t.move(dx, dy);
                    } catch (Exception e) {
                        post("Brak połączenia z TV", RED);
                    }
                    ui.post(new Runnable() {
                        public void run() {
                            moveQueued = false;
                            if (Math.abs(moveX) >= 1 || Math.abs(moveY) >= 1) moveCursor(0, 0);
                        }
                    });
                }
            });
        }
    };

    private void typeDialog() {
        final EditText input = new EditText(this);
        input.setHint("Tekst do wpisania na TV");
        new AlertDialog.Builder(this).setTitle("Najpierw otwórz klawiaturę na TV").setView(input)
                .setNegativeButton("Anuluj", null)
                .setPositiveButton("Wyślij", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String s = input.getText().toString();
                        run(new Job() { public void run(SamsungTv t) throws Exception { t.text(s); } });
                    }
                }).show();
    }

    private void moreDialog() {
        String[][] rows = {
                {"1", "KEY_1", "2", "KEY_2", "3", "KEY_3"},
                {"4", "KEY_4", "5", "KEY_5", "6", "KEY_6"},
                {"7", "KEY_7", "8", "KEY_8", "9", "KEY_9"},
                {"Lista", "KEY_CH_LIST", "0", "KEY_0", "Poprz.", "KEY_PRECH"},
                {"Guide", "KEY_GUIDE", "Info", "KEY_INFO", "Tools", "KEY_TOOLS"},
                {"A", "KEY_RED", "B", "KEY_GREEN", "C", "KEY_YELLOW", "D", "KEY_CYAN"},
                {"Stop", "KEY_STOP", "Exit", "KEY_EXIT"},
        };
        int[] colors = {0xffa52a2a, 0xff23794a, 0xff98761a, 0xff24599c};
        LinearLayout l = box(LinearLayout.VERTICAL);
        l.setPadding(dp(8), dp(8), dp(8), dp(8));
        for (String[] def : rows) {
            LinearLayout r = row(l, 50);
            for (int i = 0; i < def.length; i += 2) {
                TextView t = text(def[i], 17, FG);
                t.setBackground(round(def.length == 8 ? colors[i / 2] : KEY, 24));
                press(t, send(def[i + 1]), false);
                cell(r, t, def.length == 8 ? 58 : 76, 48);
            }
        }
        ScrollView s = new ScrollView(this);
        s.addView(l);
        new AlertDialog.Builder(this).setView(s).setNegativeButton("Zamknij", null).show();
    }

    /** Okrągły krzyżak z OK; kierunki powtarzają się po przytrzymaniu. */
    private class DPad extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String[] keys = {"KEY_RIGHT", "KEY_DOWN", "KEY_LEFT", "KEY_UP", "KEY_ENTER"};
        private int active = -1;
        private final Runnable again = new Runnable() {
            public void run() {
                if (active < 0 || active > 3) return;
                key(keys[active]);
                ui.postDelayed(this, 180);
            }
        };

        DPad(Context c) {
            super(c);
            setContentDescription("Strzałki i OK");
        }

        @Override protected void onDraw(Canvas canvas) {
            float c = getWidth() / 2f;
            float inner = c * 0.42f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(CARD);
            canvas.drawCircle(c, c, c, paint);
            paint.setColor(KEY);
            if (active >= 0 && active < 4)
                canvas.drawArc(new RectF(0, 0, 2 * c, 2 * c), active * 90 - 45, 90, true, paint);
            paint.setColor(CARD);
            canvas.drawCircle(c, c, inner + dp(6), paint);
            paint.setColor(active == 4 ? 0xff47474f : KEY);
            canvas.drawCircle(c, c, inner, paint);

            paint.setColor(FG);
            paint.setTextSize(dp(22));
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            canvas.drawText("OK", c, c + dp(8), paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            Path chevron = new Path();
            chevron.moveTo(c * 1.68f, c - dp(11));
            chevron.lineTo(c * 1.68f + dp(11), c);
            chevron.lineTo(c * 1.68f, c + dp(11));
            for (int i = 0; i < 4; i++) {
                canvas.drawPath(chevron, paint);
                canvas.rotate(90, c, c);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                float c = getWidth() / 2f;
                float x = e.getX() - c, y = e.getY() - c;
                double dist = Math.hypot(x, y);
                if (dist > c) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                active = dist < c * 0.45f ? 4 : Math.abs(x) > Math.abs(y) ? (x > 0 ? 0 : 2) : (y > 0 ? 1 : 3);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                key(keys[active]);
                ui.postDelayed(again, 450);
                invalidate();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                active = -1;
                ui.removeCallbacks(again);
                invalidate();
            }
            return true;
        }
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        io.shutdown();
        super.onDestroy();
    }
}
