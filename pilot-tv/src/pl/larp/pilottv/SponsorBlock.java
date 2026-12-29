package pl.larp.pilottv;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Wstawki sponsorskie z bazy SponsorBlock (sponsor.ajay.app). */
final class SponsorBlock {
    static String base = "https://sponsor.ajay.app/api";

    /** Przedziały {od, do} w sekundach. Wysyłamy tylko 4 znaki skrótu, nie ID filmu. */
    static List<double[]> segments(String video) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(video.getBytes("UTF-8"));
        String prefix = String.format("%02x%02x", d[0] & 0xff, d[1] & 0xff);
        URL url = new URL(base + "/skipSegments/" + prefix + "?categories="
                + URLEncoder.encode("[\"sponsor\"]", "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        List<double[]> out = new ArrayList<double[]>();
        try {
            if (c.getResponseCode() == 404) return out;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 2_000_000) b.write(buf, 0, n);
            }
            JSONArray videos = new JSONArray(b.toString("UTF-8"));
            for (int i = 0; i < videos.length(); i++) {
                JSONObject v = videos.getJSONObject(i);
                if (!video.equals(v.optString("videoID"))) continue;
                JSONArray segments = v.getJSONArray("segments");
                for (int j = 0; j < segments.length(); j++) {
                    JSONArray s = segments.getJSONObject(j).getJSONArray("segment");
                    out.add(new double[]{s.getDouble(0), s.getDouble(1)});
                }
            }
        } finally {
            c.disconnect();
        }
        return out;
    }

    /** Najbliższy odcinek, którego koniec jest jeszcze przed nami. */
    static double[] next(List<double[]> segments, double time) {
        double[] best = null;
        for (double[] s : segments)
            if (s[1] - time > 1 && s[1] - s[0] >= 1 && (best == null || s[0] < best[0])) best = s;
        return best;
    }
}
