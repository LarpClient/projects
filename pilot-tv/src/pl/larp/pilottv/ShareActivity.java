package pl.larp.pilottv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** „Udostępnij” z YouTube → film leci na TV. */
public class ShareActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        final String video = YouTubeLounge.videoId(getIntent().getStringExtra(Intent.EXTRA_TEXT));
        final String screen = Remote.prefs(this).getString("ytScreen", "");
        if (video == null) {
            done("To nie wygląda na film z YouTube");
        } else if (screen.isEmpty()) {
            done("Najpierw w apce włącz „Pomijaj reklamy” i sparuj YouTube");
        } else {
            Toast.makeText(this, "Wysyłam na TV…", Toast.LENGTH_SHORT).show();
            new Thread(new Runnable() {
                public void run() {
                    String message = "Odtwarzam na TV";
                    try {
                        openYouTube();
                        YouTubeLounge.play(screen, video);
                    } catch (Exception e) {
                        message = "Nie udało się wysłać na TV";
                    }
                    final String m = message;
                    runOnUiThread(new Runnable() { public void run() { done(m); } });
                }
            }).start();
        }
    }

    private void openYouTube() {
        SamsungTv t = Remote.tv(this);
        if (t == null) return;
        try {
            Remote.powerOn(this, t);
            if (!SamsungTv.app(t.host, Apps.YOUTUBE).optBoolean("visible")) {
                t.launch(Apps.YOUTUBE);
                Thread.sleep(7000);
            }
        } catch (Exception ignored) {
            // spróbujemy wysłać mimo to
        }
    }

    private void done(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
        finish();
    }
}
