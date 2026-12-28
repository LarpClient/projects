package pl.larp.pilottv;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;

/** Minimalny klient WebSocket (wss) dla telewizora w sieci lokalnej. */
final class MiniWebSocket implements Closeable {
    private static final int MAX_FRAME = 1 << 20;
    private final SecureRandom random = new SecureRandom();
    private SSLSocket socket;
    private DataInputStream in;
    private OutputStream out;
    /** SHA-256 certyfikatu TV (hex). */
    String fingerprint;

    /**
     * TV ma certyfikat self-signed, więc nie da się go zweryfikować przez CA.
     * Zapamiętujemy go przy pierwszym połączeniu i potem wymagamy tego samego.
     */
    void connect(String host, int port, String path, final String pinned, int timeoutMs) throws Exception {
        X509TrustManager trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
                throw new CertificateException("unsupported");
            }
            public void checkServerTrusted(X509Certificate[] chain, String a) throws CertificateException {
                try {
                    byte[] d = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    StringBuilder s = new StringBuilder();
                    for (byte b : d) s.append(String.format("%02x", b & 0xff));
                    fingerprint = s.toString();
                } catch (Exception e) {
                    throw new CertificateException(e);
                }
                if (pinned != null && !pinned.isEmpty() && !pinned.equals(fingerprint))
                    throw new CertificateException("CERT_CHANGED");
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{trust}, random);
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(host, port), 3000);
            socket = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
        } catch (IOException e) {
            raw.close();
            throw e;
        }
        socket.setSoTimeout(timeoutMs);
        socket.startHandshake();
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = socket.getOutputStream();

        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String req = "GET " + path + " HTTP/1.1\r\nHost: " + host + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                + android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP)
                + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        out.write(req.getBytes("US-ASCII"));
        out.flush();

        String status = line();
        if (!status.contains(" 101")) throw new IOException("TV odrzucił połączenie: " + status);
        while (!line().isEmpty()) { /* nagłówki */ }
    }

    private String line() throws IOException {
        StringBuilder s = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0) throw new EOFException();
            if (c != '\r') s.append((char) c);
            if (s.length() > 8192) throw new IOException("header too long");
        }
        return s.toString();
    }

    void setTimeout(int ms) throws IOException { socket.setSoTimeout(ms); }

    void send(String text) throws IOException { frame(1, text.getBytes("UTF-8")); }

    private synchronized void frame(int opcode, byte[] data) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x80 | opcode);
        if (data.length < 126) {
            b.write(0x80 | data.length);
        } else if (data.length <= 0xffff) {
            b.write(0x80 | 126);
            b.write(data.length >> 8);
            b.write(data.length);
        } else {
            throw new IOException("message too long");
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        b.write(mask);
        for (int i = 0; i < data.length; i++) b.write(data[i] ^ mask[i & 3]);
        out.write(b.toByteArray());
        out.flush();
    }

    /** Następna wiadomość tekstowa; EOFException po zamknięciu. */
    String read() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int first = in.readUnsignedByte();
            int second = in.readUnsignedByte();
            long len = second & 0x7f;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            if (len < 0 || len + message.size() > MAX_FRAME) throw new IOException("frame too big");
            byte[] mask = null;
            if ((second & 0x80) != 0) {
                mask = new byte[4];
                in.readFully(mask);
            }
            byte[] data = new byte[(int) len];
            in.readFully(data);
            if (mask != null) for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
            int opcode = first & 0x0f;
            if (opcode == 8) throw new EOFException("closed");
            if (opcode == 9) { frame(10, data); continue; }
            if (opcode == 10) continue;
            message.write(data);
            if ((first & 0x80) != 0) return message.toString("UTF-8");
        }
    }

    @Override public void close() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }
}
