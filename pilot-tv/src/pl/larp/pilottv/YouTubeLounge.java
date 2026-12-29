package pl.larp.pilottv;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Nieoficjalne API „Połącz za pomocą kodu TV” (Lounge) aplikacji YouTube.
 * Protokół jak w pyytlounge i iSponsorBlockTV. Naciska „Pomiń” i wycisza reklamy.
 */
final class YouTubeLounge {
    static String base = "https://www.youtube.com/api/lounge";
    static int retryMs = 5000;

    interface Listener {
        void status(String text);
        void skipped();
    }

    static final class Screen {
        String id, name, token;
    }

    private final String screenId;
    private final Listener listener;
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private volatile boolean running = true;
    private volatile HttpURLConnection stream;
    private volatile String token, sid, gsession, lastEvent;
    private int offset = 1;
    private int volume = 100;
    private boolean mutedByUs, skipSent, gone;
    /** Czy przewijać wstawki sponsorskie. */
    volatile boolean sponsors;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> jump;
    private String video = "";
    private List<double[]> segments = new ArrayList<double[]>();
    private double time, speed = 1;
    private boolean playing;
    private long timeAt;

    YouTubeLounge(String screenId, Listener listener) {
        this.screenId = screenId;
        this.listener = listener;
    }

    /** Zamienia 12-cyfrowy kod z telewizora na trwały identyfikator ekranu. */
    static Screen pair(String code) throws Exception {
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("pairing_code", code.replaceAll("[^0-9]", ""));
        HttpURLConnection c = post(base + "/pairing/get_screen", form);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            JSONObject s = new JSONObject(body(c)).getJSONObject("screen");
            Screen screen = new Screen();
            screen.id = s.getString("screenId");
            screen.name = s.optString("name", "YouTube na TV");
            screen.token = s.optString("loungeToken");
            return screen;
        } finally {
            c.disconnect();
        }
    }

    /** Blokuje do wywołania stop(). */
    void run() {
        int failures = 0;
        while (running) {
            try {
                if (token == null) refresh();
                if (sid == null || gsession == null) connect();
                listener.status("Połączono z YouTube");
                gone = false;
                subscribe();
                pause(250);
                failures = 0;
            } catch (Exception e) {
                if (!running) break;
                failures++;
                sid = gsession = null;
                if (failures > 2) token = null;
                listener.status("Czekam na YouTube…");
            }
            if (running && (sid == null || failures > 0))
                pause(Math.min(60000, retryMs * Math.max(1, failures)));
        }
        commands.shutdown();
        timer.shutdownNow();
    }

    private synchronized void pause(int ms) {
        try {
            if (running) wait(ms);
        } catch (InterruptedException e) {
            running = false;
        }
    }

    /** Nie wywoływać z wątku interfejsu (zamyka połączenie). */
    void stop() {
        if (mutedByUs) mute(false);
        running = false;
        synchronized (this) { notifyAll(); }
        HttpURLConnection c = stream;
        if (c != null) c.disconnect();
    }

    private void refresh() throws Exception {
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("screen_ids", screenId);
        HttpURLConnection c = post(base + "/pairing/get_lounge_token_batch", form);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            token = new JSONObject(body(c)).getJSONArray("screens").getJSONObject(0).getString("loungeToken");
        } finally {
            c.disconnect();
        }
    }

    private void connect() throws Exception {
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("id", screenId);
        form.put("mdx-version", "3");
        form.put("TYPE", "xmlhttp");
        form.put("theme", "cl");
        form.put("sessionSource", "MDX_SESSION_SOURCE_UNKNOWN");
        form.put("RID", "1");
        form.put("CVER", "1");
        form.put("capabilities", "que,dsdtr,atp,vsp");
        form.put("ui", "false");
        form.put("app", "ytios-phone-20.15.1");
        form.put("pairing_type", "manual");
        form.put("VER", "8");
        form.put("loungeIdToken", token);
        form.put("device", "REMOTE_CONTROL");
        form.put("name", "Pilot TV");
        lastEvent = null;
        gone = false;
        HttpURLConnection c = post(base + "/bc/bind", form);
        try {
            int code = c.getResponseCode();
            if (code == 401) token = null;
            if (code != 200) throw new IOException("HTTP " + code);
            offset = 1;
            read(c.getInputStream());
            if (sid == null || gsession == null) throw new IOException("brak sesji");
        } finally {
            c.disconnect();
        }
    }

    private Map<String, String> session() {
        Map<String, String> q = new LinkedHashMap<String, String>();
        q.put("name", "Pilot TV");
        q.put("loungeIdToken", String.valueOf(token));
        q.put("SID", String.valueOf(sid));
        q.put("AID", String.valueOf(lastEvent));
        q.put("gsessionid", String.valueOf(gsession));
        q.put("device", "REMOTE_CONTROL");
        q.put("app", "ytios-phone-20.15.1");
        q.put("VER", "8");
        q.put("v", "2");
        return q;
    }

    private void subscribe() throws Exception {
        Map<String, String> q = session();
        q.put("RID", "rpc");
        q.put("CI", "0");
        q.put("TYPE", "xmlhttp");
        HttpURLConnection c = open(base + "/bc/bind?" + encode(q));
        // YouTube odzywa się co najmniej co 30 s
        c.setReadTimeout(70000);
        stream = c;
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                if (code == 401) token = null;
                sid = gsession = null;
                return;
            }
            read(c.getInputStream());
        } finally {
            stream = null;
            c.disconnect();
        }
    }

    /** Strumień porcji: długość w znakach, nowa linia, tablica JSON. */
    private void read(InputStream in) throws Exception {
        Reader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        while (running && !gone) {
            int length = 0, c;
            while ((c = reader.read()) >= 0 && c != '\n') {
                if (c < '0' || c > '9') throw new IOException("zła odpowiedź");
                length = length * 10 + (c - '0');
                if (length > 4_000_000) throw new IOException("za duża porcja");
            }
            if (c < 0) return;
            char[] chunk = new char[length];
            int done = 0;
            while (done < length) {
                int n = reader.read(chunk, done, length - done);
                if (n < 0) return;
                done += n;
            }
            JSONArray events = new JSONArray(new String(chunk));
            for (int i = 0; i < events.length(); i++) {
                JSONArray event = events.getJSONArray(i);
                lastEvent = String.valueOf(event.getInt(0));
                handle(event.getJSONArray(1));
            }
        }
    }

    private void handle(JSONArray e) throws Exception {
        String type = e.getString(0);
        JSONObject data = e.optJSONObject(1);
        if (type.equals("c")) sid = e.getString(1);
        else if (type.equals("S")) gsession = e.getString(1);
        else if (type.equals("loungeScreenDisconnected")) {
            sid = gsession = token = null;
            gone = true;
            stopJump();
            mutedByUs = false;
            listener.status("Otwórz YouTube na TV");
        } else if (data == null) {
            return;
        } else if (type.equals("onVolumeChanged")) {
            volume = data.optInt("volume", volume);
        } else if (type.equals("onPlaybackSpeedChanged")) {
            speed = Math.max(0.25, data.optDouble("playbackSpeed", 1));
            schedule();
        } else if (type.equals("onStateChange") || type.equals("nowPlaying")) {
            if (data.optString("state").equals("1")) adEnded();
            position(data);
        } else if (type.equals("adPlaying") || type.equals("onAdStateChange")) {
            boolean over = type.equals("onAdStateChange") && data.optString("adState").equals("0")
                    && !data.optString("currentTime").equals("0");
            if (over) {
                adEnded();
                return;
            }
            stopJump();
            if (data.optString("isSkipEnabled").equals("true")) {
                if (!skipSent) {
                    skipSent = true;
                    command("skipAd", null);
                    listener.skipped();
                }
                if (mutedByUs) mute(false);
            } else {
                skipSent = false;
                if (!mutedByUs) mute(true);
            }
        }
    }

    private synchronized void position(JSONObject data) {
        String id = data.optString("videoId");
        if (!id.isEmpty() && !id.equals(video)) {
            video = id;
            segments = new ArrayList<double[]>();
            fetch(id);
        }
        playing = data.optString("state").equals("1");
        time = data.optDouble("currentTime", time);
        timeAt = System.nanoTime();
        schedule();
    }

    private void fetch(final String id) {
        if (!sponsors || timer.isShutdown()) return;
        timer.execute(new Runnable() {
            public void run() {
                try {
                    List<double[]> found = SponsorBlock.segments(id);
                    synchronized (YouTubeLounge.this) {
                        if (id.equals(video)) {
                            segments = found;
                            schedule();
                        }
                    }
                } catch (Exception ignored) {
                    // bez bazy film po prostu leci dalej
                }
            }
        });
    }

    private synchronized void stopJump() {
        playing = false;
        if (jump != null) jump.cancel(false);
    }

    private synchronized void schedule() {
        if (jump != null) jump.cancel(false);
        if (!sponsors || !playing || timer.isShutdown()) return;
        double now = time + (System.nanoTime() - timeAt) / 1e9 * speed;
        final double[] s = SponsorBlock.next(segments, now);
        if (s == null) return;
        jump = timer.schedule(new Runnable() {
            public void run() {
                synchronized (YouTubeLounge.this) {
                    if (!playing) return;
                    Map<String, String> args = new LinkedHashMap<String, String>();
                    args.put("newTime", String.valueOf(s[1]));
                    command("seekTo", args);
                    time = s[1];
                    timeAt = System.nanoTime();
                    schedule();
                }
            }
        }, (long) (Math.max(0, s[0] - now) / speed * 1000), TimeUnit.MILLISECONDS);
    }

    /** ID filmu z linku udostępnionego przez YouTube. */
    static String videoId(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:[^\\s#]*&)?v=|shorts/|live/|embed/))"
                + "([A-Za-z0-9_-]{11})").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** Włącza film w YouTube na sparowanym TV. */
    static void play(String screenId, String video) throws Exception {
        YouTubeLounge l = new YouTubeLounge(screenId, new Listener() {
            public void status(String text) { }
            public void skipped() { }
        });
        try {
            l.refresh();
            l.connect();
            l.command("setPlaylist", Collections.singletonMap("videoId", video));
            l.commands.shutdown();
            if (!l.commands.awaitTermination(20, TimeUnit.SECONDS)) throw new IOException("timeout");
        } finally {
            l.commands.shutdown();
            l.timer.shutdownNow();
        }
    }

    private void adEnded() {
        skipSent = false;
        if (mutedByUs) mute(false);
    }

    private void mute(boolean on) {
        mutedByUs = on;
        Map<String, String> args = new LinkedHashMap<String, String>();
        args.put("volume", String.valueOf(volume));
        args.put("muted", String.valueOf(on));
        command("setVolume", args);
    }

    private void command(final String name, final Map<String, String> args) {
        if (commands.isShutdown()) return;
        commands.execute(new Runnable() {
            public void run() {
                if (sid == null || gsession == null) return;
                Map<String, String> form = new LinkedHashMap<String, String>();
                form.put("count", "1");
                form.put("ofs", String.valueOf(offset));
                form.put("req0__sc", name);
                if (args != null)
                    for (Map.Entry<String, String> a : args.entrySet()) form.put("req0_" + a.getKey(), a.getValue());
                Map<String, String> q = session();
                q.put("RID", String.valueOf(++offset));
                try {
                    HttpURLConnection c = post(base + "/bc/bind?" + encode(q), form);
                    try { c.getResponseCode(); } finally { c.disconnect(); }
                } catch (IOException ignored) {
                    // następne zdarzenie spróbuje znowu
                }
            }
        });
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        return c;
    }

    private static HttpURLConnection post(String url, Map<String, String> form) throws IOException {
        byte[] data = encode(form).getBytes("UTF-8");
        HttpURLConnection c = open(url);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setFixedLengthStreamingMode(data.length);
        try (OutputStream out = c.getOutputStream()) {
            out.write(data);
        }
        return c;
    }

    private static String encode(Map<String, String> form) throws IOException {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (s.length() > 0) s.append('&');
            s.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        return s.toString();
    }

    private static String body(HttpURLConnection c) throws IOException {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0 && b.size() < 1_000_000) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
}
