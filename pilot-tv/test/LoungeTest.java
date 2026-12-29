package pl.larp.pilottv;

/** Klient reklam przeciwko udawanemu YouTube z test/fake_youtube.py. */
public class LoungeTest {
    public static void main(String[] args) throws Exception {
        YouTubeLounge.base = args[0];
        YouTubeLounge.retryMs = 200;
        YouTubeLounge.Screen s = YouTubeLounge.pair("123 456-789 012");
        if (!s.id.equals("screen1")) throw new AssertionError("parowanie");
        final int[] skipped = {0};
        final YouTubeLounge lounge = new YouTubeLounge(s.id, new YouTubeLounge.Listener() {
            public void status(String text) { System.out.println("status: " + text); }
            public void skipped() { skipped[0]++; }
        });
        Thread t = new Thread(new Runnable() { public void run() { lounge.run(); } });
        t.start();
        Thread.sleep(2500);
        lounge.stop();
        t.join(5000);
        if (t.isAlive()) throw new AssertionError("stop nie zatrzymał");
        if (skipped[0] != 1) throw new AssertionError("pominięte: " + skipped[0]);
    }
}
