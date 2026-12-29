package pl.larp.pilottv;

import java.io.*;
import java.net.*;
import android.util.Base64;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Protokół telewizorów Samsung (Tizen, 2016+). Wszystkie metody blokują. */
final class SamsungTv {
    static int wsPort = 8002;
    static int restPort = 8001;
    static int upnpPort = 9197;

    final String host;
    String token;
    String fingerprint;
    private volatile MiniWebSocket ws;
    private final BlockingQueue<JSONArray> appLists = new LinkedBlockingQueue<JSONArray>();

    SamsungTv(String host, String token, String fingerprint) {
        this.host = host;
        this.token = token == null ? "" : token;
        this.fingerprint = fingerprint == null ? "" : fingerprint;
    }

    boolean connected() { return ws != null; }

    /** Przy pierwszym razie czeka, aż użytkownik kliknie „Zezwól” na TV. */
    synchronized void connect() throws Exception {
        if (ws != null) return;
        final MiniWebSocket s = new MiniWebSocket();
        try {
            String name = Base64.encodeToString("Pilot TV".getBytes("UTF-8"), Base64.NO_WRAP);
            String path = "/api/v2/channels/samsung.remote.control?name=" + name;
            if (!token.isEmpty()) path += "&token=" + URLEncoder.encode(token, "UTF-8");
            s.connect(host, wsPort, path, fingerprint, 30000);
            while (true) {
                JSONObject msg = new JSONObject(s.read());
                String event = msg.optString("event");
                if (event.equals("ms.channel.connect")) {
                    JSONObject data = msg.optJSONObject("data");
                    if (data != null && !data.optString("token").isEmpty()) token = data.optString("token");
                    break;
                }
                if (event.equals("ms.channel.unauthorized") || event.equals("ms.channel.timeOut"))
                    throw new IOException("UNAUTHORIZED");
            }
            fingerprint = s.fingerprint;
            s.setTimeout(0);
        } catch (Exception e) {
            s.close();
            throw e;
        }
        ws = s;
        Thread reader = new Thread(new Runnable() {
            public void run() {
                try {
                    while (true) received(s.read());
                } catch (IOException e) {
                    drop(s);
                }
            }
        });
        reader.setDaemon(true);
        reader.start();
    }

    private void received(String text) {
        try {
            JSONObject msg = new JSONObject(text);
            if (msg.optString("event").equals("ed.installedApp.get"))
                appLists.add(msg.getJSONObject("data").getJSONArray("data"));
        } catch (Exception ignored) { }
    }

    /** null, jeśli TV nie odpowiada na to pytanie (zależy od modelu). */
    JSONArray installedApps(int timeoutMs) throws Exception {
        connect();
        appLists.clear();
        JSONObject p = new JSONObject().put("event", "ed.installedApp.get").put("to", "host");
        ws.send(new JSONObject().put("method", "ms.channel.emit").put("params", p).toString());
        return appLists.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** Stan aplikacji (name, running, visible); wyjątek, gdy jej nie ma. */
    static JSONObject app(String host, String appId) throws Exception {
        HttpURLConnection c = open(host, "/api/v2/applications/" + appId, 2000);
        try (InputStream in = c.getInputStream()) {
            return new JSONObject(text(in));
        } finally {
            c.disconnect();
        }
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
        return b.toString("UTF-8");
    }

    private static String upnp(String host, String action, String extra) throws IOException {
        String service = "urn:schemas-upnp-org:service:RenderingControl:1";
        byte[] body = ("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\""
                + service + "\"><InstanceID>0</InstanceID><Channel>Master</Channel>" + extra + "</u:" + action
                + "></s:Body></s:Envelope>").getBytes("UTF-8");
        URL url = new URL("http://" + host + ":" + upnpPort + "/upnp/control/RenderingControl1");
        HttpURLConnection c = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        try {
            c.setConnectTimeout(2000);
            c.setReadTimeout(3000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPAction", "\"" + service + "#" + action + "\"");
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            try (InputStream in = c.getInputStream()) {
                return text(in);
            }
        } finally {
            c.disconnect();
        }
    }

    static boolean isMuted(String host) throws IOException {
        return upnp(host, "GetMute", "").contains("<CurrentMute>1</CurrentMute>");
    }

    static void setMute(String host, boolean on) throws IOException {
        upnp(host, "SetMute", "<DesiredMute>" + (on ? 1 : 0) + "</DesiredMute>");
    }

    private void drop(MiniWebSocket s) {
        s.close();
        if (ws == s) ws = null;
    }

    void disconnect() {
        MiniWebSocket s = ws;
        if (s != null) drop(s);
    }

    private void send(String cmd, String data, String option, String type) throws Exception {
        JSONObject p = new JSONObject();
        p.put("Cmd", cmd);
        if (data != null) p.put("DataOfCmd", data);
        if (option != null) p.put("Option", option);
        p.put("TypeOfRemote", type);
        transmit(p);
    }

    private void transmit(JSONObject p) throws Exception {
        String json = new JSONObject().put("method", "ms.remote.control").put("params", p).toString();
        connect();
        MiniWebSocket s = ws;
        try {
            if (s == null) throw new IOException("closed");
            s.send(json);
        } catch (IOException e) {
            // połączenie umarło (np. TV zasnął) — jedna próba od nowa
            if (s != null) drop(s);
            connect();
            ws.send(json);
        }
    }

    void key(String key) throws Exception { send("Click", key, "false", "SendRemoteKey"); }

    /** Przesuwa kursor (np. w przeglądarce TV) o podaną liczbę punktów. */
    void move(int dx, int dy) throws Exception {
        JSONObject position = new JSONObject().put("x", dx).put("y", dy).put("Time", "0");
        transmit(new JSONObject().put("Cmd", "Move").put("Position", position)
                .put("TypeOfRemote", "ProcessMouseDevice"));
    }

    /** Wpisuje tekst, gdy na TV otwarta jest klawiatura. */
    void text(String text) throws Exception {
        send(Base64.encodeToString(text.getBytes("UTF-8"), Base64.NO_WRAP), "base64", null, "SendInputString");
        send("", null, null, "SendInputEnd");
    }

    void launch(String appId) throws IOException {
        HttpURLConnection c = open(host, "/api/v2/applications/" + appId, 5000);
        try {
            c.setRequestMethod("POST");
            c.setFixedLengthStreamingMode(0);
            c.setDoOutput(true);
            c.getOutputStream().close();
            int code = c.getResponseCode();
            if (code >= 300) throw new IOException("TV: HTTP " + code);
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String host, String path, int timeout) throws IOException {
        URL url = new URL("http://" + host + ":" + restPort + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        return c;
    }

    /** Sekcja "device" z /api/v2/ (nazwa, wifiMac, PowerState...). */
    static JSONObject info(String host, int timeout) throws Exception {
        HttpURLConnection c = open(host, "/api/v2/", timeout);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
            return new JSONObject(b.toString("UTF-8")).getJSONObject("device");
        } finally {
            c.disconnect();
        }
    }

    static byte[] magicPacket(String mac) {
        String[] parts = mac.split("[:-]");
        if (parts.length != 6) throw new IllegalArgumentException("zły MAC: " + mac);
        byte[] packet = new byte[102];
        for (int i = 0; i < 6; i++) packet[i] = (byte) 0xff;
        for (int i = 6; i < 102; i++) packet[i] = (byte) Integer.parseInt(parts[i % 6], 16);
        return packet;
    }

    /** Wake-on-LAN: włącza TV, który jest całkiem uśpiony. */
    static void wake(String mac, String host) throws IOException {
        byte[] packet = magicPacket(mac);
        String subnet = host.substring(0, host.lastIndexOf('.') + 1) + "255";
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            for (int i = 0; i < 3; i++)
                for (String target : new String[]{"255.255.255.255", subnet, host})
                    try {
                        s.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(target), 9));
                    } catch (IOException ignored) { }
        }
    }
}
