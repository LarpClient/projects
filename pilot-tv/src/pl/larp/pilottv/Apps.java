package pl.larp.pilottv;

import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Aplikacje na telewizorze. */
final class Apps {
    static final String YOUTUBE = "111299001912";

    static final class App {
        final String id, name;
        App(String id, String name) { this.id = id; this.name = name; }
    }

    // gdy TV nie chce podać listy, sprawdzamy po kolei znane identyfikatory
    private static final String[][] KNOWN = {
            {YOUTUBE, "YouTube"}, {"3201907018807", "Netflix"}, {"11101200001", "Netflix"},
            {"3201910019365", "Prime Video"}, {"3201512006785", "Prime Video"}, {"3201901017640", "Disney+"},
            {"3201606009684", "Spotify"}, {"3201807016597", "Apple TV"}, {"3201512006963", "Plex"},
            {"3202301029760", "Max"}, {"3202203026841", "Twitch"}, {"3201511006428", "Rakuten TV"},
            {"3201808016802", "Pluto TV"}, {"org.tizen.browser", "Przeglądarka"},
    };

    static List<App> defaults() {
        return new ArrayList<App>(Arrays.asList(new App(YOUTUBE, "YouTube"), new App("3201907018807", "Netflix"),
                new App("3201910019365", "Prime"), new App("3201901017640", "Disney+")));
    }

    static List<App> installed(final SamsungTv t) throws Exception {
        List<App> apps = new ArrayList<App>();
        try {
            JSONArray list = t.installedApps(3000);
            if (list != null)
                for (int i = 0; i < list.length(); i++) {
                    JSONObject a = list.getJSONObject(i);
                    apps.add(new App(a.getString("appId"), a.optString("name", a.getString("appId"))));
                }
        } catch (Exception ignored) { }
        if (apps.isEmpty()) {
            SamsungTv.info(t.host, 2000); // wyłączony TV to błąd, nie pusta lista
            ExecutorService pool = Executors.newFixedThreadPool(6);
            List<Future<App>> found = new ArrayList<Future<App>>();
            for (final String[] k : KNOWN)
                found.add(pool.submit(new Callable<App>() {
                    public App call() {
                        try {
                            return new App(k[0], SamsungTv.app(t.host, k[0]).optString("name", k[1]));
                        } catch (Exception e) {
                            return null;
                        }
                    }
                }));
            for (Future<App> f : found) if (f.get() != null) apps.add(f.get());
            pool.shutdown();
        }
        Collections.sort(apps, new Comparator<App>() {
            public int compare(App a, App b) { return a.name.compareToIgnoreCase(b.name); }
        });
        return apps;
    }

    static String toJson(List<App> apps) {
        JSONArray a = new JSONArray();
        for (App app : apps) a.put(new JSONArray().put(app.id).put(app.name));
        return a.toString();
    }

    static List<App> fromJson(String json) {
        try {
            JSONArray a = new JSONArray(json);
            List<App> apps = new ArrayList<App>();
            for (int i = 0; i < a.length(); i++)
                apps.add(new App(a.getJSONArray(i).getString(0), a.getJSONArray(i).getString(1)));
            return apps;
        } catch (JSONException e) {
            return defaults();
        }
    }
}
