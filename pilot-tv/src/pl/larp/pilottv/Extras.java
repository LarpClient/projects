package pl.larp.pilottv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Okna: lista aplikacji, skróty, makra, opcje. */
final class Extras {
    private final Activity activity;
    private final SharedPreferences prefs;
    private final Runnable appsChanged, pairYouTube;

    Extras(Activity activity, Runnable appsChanged, Runnable pairYouTube) {
        this.activity = activity;
        this.prefs = Remote.prefs(activity);
        this.appsChanged = appsChanged;
        this.pairYouTube = pairYouTube;
    }

    private void toast(final String text) {
        activity.runOnUiThread(new Runnable() {
            public void run() { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }
        });
    }

    private interface Picked { void app(Apps.App app); }

    private static CharSequence[] names(List<Apps.App> apps) {
        CharSequence[] n = new CharSequence[apps.size()];
        for (int i = 0; i < n.length; i++) n[i] = apps.get(i).name;
        return n;
    }

    /** Pobiera listę z TV i pokazuje wybór. */
    private void pickApp(final String title, final Picked then) {
        final SamsungTv t = Remote.tv(activity);
        if (t == null) { toast("Najpierw sparuj TV"); return; }
        toast("Pobieram listę z TV…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final List<Apps.App> apps = Apps.installed(t);
                    activity.runOnUiThread(new Runnable() {
                        public void run() {
                            if (activity.isFinishing()) return;
                            new AlertDialog.Builder(activity).setTitle(title)
                                    .setItems(names(apps), new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int i) { then.app(apps.get(i)); }
                                    })
                                    .setNegativeButton("Zamknij", null).show();
                        }
                    });
                } catch (Exception e) {
                    toast("TV nie odpowiada");
                } finally {
                    t.disconnect();
                }
            }
        }).start();
    }

    void allApps() {
        pickApp("Aplikacje na TV", new Picked() {
            public void app(final Apps.App app) {
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            Remote.tv(activity).launch(app.id);
                        } catch (Exception e) {
                            toast("Nie udało się uruchomić");
                        }
                    }
                }).start();
            }
        });
    }

    List<Apps.App> shortcuts() {
        return Apps.fromJson(prefs.getString("apps", ""));
    }

    void changeShortcut(final int index) {
        pickApp("Skrót nr " + (index + 1), new Picked() {
            public void app(Apps.App app) {
                List<Apps.App> apps = shortcuts();
                if (index < apps.size()) apps.set(index, app);
                prefs.edit().putString("apps", Apps.toJson(apps)).apply();
                appsChanged.run();
            }
        });
    }

    // ---------- Makra ----------

    private JSONArray macros() {
        try {
            String saved = prefs.getString("macros", null);
            if (saved != null) return new JSONArray(saved);
            JSONArray steps = new JSONArray().put("on").put("app:3201907018807")
                    .put("key:KEY_VOLDOWN:5");
            return new JSONArray().put(new JSONObject().put("name", "Wieczór").put("steps", steps));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    void macroList() {
        final JSONArray all = macros();
        CharSequence[] names = new CharSequence[all.length()];
        for (int i = 0; i < names.length; i++) names[i] = all.optJSONObject(i).optString("name");
        new AlertDialog.Builder(activity).setTitle("Makra")
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) { run(all.optJSONObject(i)); }
                })
                .setPositiveButton("Nowe", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { newMacro(); }
                })
                .setNeutralButton("Usuń…", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { deleteMacro(all); }
                })
                .setNegativeButton("Zamknij", null).show();
    }

    private void deleteMacro(final JSONArray all) {
        CharSequence[] names = new CharSequence[all.length()];
        for (int i = 0; i < names.length; i++) names[i] = all.optJSONObject(i).optString("name");
        new AlertDialog.Builder(activity).setTitle("Które usunąć?")
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        all.remove(which);
                        prefs.edit().putString("macros", all.toString()).apply();
                    }
                })
                .setNegativeButton("Anuluj", null).show();
    }

    private void newMacro() {
        final EditText name = new EditText(activity);
        name.setHint("Nazwa, np. Poranek");
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(activity).setTitle("Nowe makro").setView(name)
                .setNegativeButton("Anuluj", null)
                .setPositiveButton("Dalej", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = name.getText().toString().trim();
                        addStep(n.isEmpty() ? "Makro" : n, new JSONArray(), new ArrayList<String>());
                    }
                }).show();
    }

    private void addStep(final String name, final JSONArray steps, final List<String> labels) {
        final String[] choices = {"Włącz TV", "Otwórz aplikację…", "Ciszej o 5", "Głośniej o 5", "Wycisz",
                "Ekran główny", "Poczekaj 3 s", "Wyłącz TV"};
        final String[] codes = {"on", null, "key:KEY_VOLDOWN:5", "key:KEY_VOLUP:5", "key:KEY_MUTE:1",
                "key:KEY_HOME:1", "wait:3000", "off"};
        String title = labels.isEmpty() ? "Pierwszy krok" : "Kroki: " + android.text.TextUtils.join(" → ", labels);
        new AlertDialog.Builder(activity).setTitle(title)
                .setItems(choices, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        if (codes[i] != null) {
                            steps.put(codes[i]);
                            labels.add(choices[i]);
                            addStep(name, steps, labels);
                        } else {
                            pickApp("Którą aplikację?", new Picked() {
                                public void app(Apps.App app) {
                                    steps.put("app:" + app.id);
                                    labels.add(app.name);
                                    addStep(name, steps, labels);
                                }
                            });
                        }
                    }
                })
                .setPositiveButton("Zapisz", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (steps.length() == 0) return;
                        try {
                            JSONArray all = macros();
                            all.put(new JSONObject().put("name", name).put("steps", steps));
                            prefs.edit().putString("macros", all.toString()).apply();
                            toast("Zapisano makro " + name);
                        } catch (JSONException ignored) { }
                    }
                })
                .setNegativeButton("Anuluj", null).show();
    }

    private void run(final JSONObject macro) {
        final SamsungTv t = Remote.tv(activity);
        if (t == null) { toast("Najpierw sparuj TV"); return; }
        toast("Uruchamiam: " + macro.optString("name"));
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray steps = macro.getJSONArray("steps");
                    for (int i = 0; i < steps.length(); i++) {
                        String[] s = steps.getString(i).split(":");
                        if (s[0].equals("on")) Remote.powerOn(activity, t);
                        else if (s[0].equals("off")) { if (Remote.isOn(t)) t.key("KEY_POWER"); }
                        else if (s[0].equals("app")) { t.launch(s[1]); Thread.sleep(1500); }
                        else if (s[0].equals("wait")) Thread.sleep(Long.parseLong(s[1]));
                        else for (int n = 0; n < Integer.parseInt(s[2]); n++) { t.key(s[1]); Thread.sleep(250); }
                    }
                } catch (Exception e) {
                    toast("Makro przerwane: brak połączenia z TV");
                } finally {
                    t.disconnect();
                }
            }
        }).start();
    }

    // ---------- Opcje ----------

    void options() {
        String[] items = {"Pomijaj wstawki sponsorskie (przy pomijaniu reklam)", "Wyciszaj TV, gdy ktoś dzwoni"};
        final String[] keys = {"ytSponsor", "callMute"};
        boolean[] checked = {prefs.getBoolean(keys[0], true), prefs.getBoolean(keys[1], false)};
        new AlertDialog.Builder(activity).setTitle("Opcje")
                .setMultiChoiceItems(items, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    public void onClick(DialogInterface d, int i, boolean on) {
                        prefs.edit().putBoolean(keys[i], on).apply();
                        if (i == 1 && on && activity.checkSelfPermission("android.permission.READ_PHONE_STATE")
                                != PackageManager.PERMISSION_GRANTED)
                            activity.requestPermissions(new String[]{"android.permission.READ_PHONE_STATE"}, 2);
                    }
                })
                .setNeutralButton("Sparuj YouTube", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { pairYouTube.run(); }
                })
                .setPositiveButton("Gotowe", null).show();
    }
}
