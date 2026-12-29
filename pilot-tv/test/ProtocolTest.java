package pl.larp.pilottv;

/** Klient apki przeciwko udawanemu TV z test/fake_tv.py. */
public class ProtocolTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok: " + what);
    }

    public static void main(String[] args) throws Exception {
        SamsungTv.wsPort = Integer.parseInt(args[0]);
        SamsungTv.restPort = Integer.parseInt(args[1]);
        SamsungTv tv = new SamsungTv("127.0.0.1", "", "");
        check(SamsungTv.info("127.0.0.1", 2000).getString("wifiMac").equals("aa:bb:cc:dd:ee:ff"), "info");
        tv.key("KEY_VOLUP");
        check(tv.token.equals("12345678"), "token z parowania");
        check(tv.fingerprint.length() == 64, "odcisk certyfikatu");
        tv.text("zażółć");
        Thread.sleep(300);
        tv.launch("111299001912");
        tv.key("DROP");
        Thread.sleep(500);
        check(!tv.connected(), "wykrycie zerwania");
        tv.key("KEY_HOME");
        check(tv.connected(), "ponowne połączenie");
        tv.move(12, -7);
        Thread.sleep(300);
        tv.disconnect();

        SamsungTv wrong = new SamsungTv("127.0.0.1", tv.token, "00");
        try {
            wrong.connect();
            check(false, "podmieniony certyfikat");
        } catch (Exception e) {
            check(String.valueOf(e.getMessage()).contains("CERT_CHANGED"), "podmieniony certyfikat odrzucony");
        }
        byte[] p = SamsungTv.magicPacket("aa:bb:cc:dd:ee:ff");
        check(p.length == 102 && p[0] == -1 && p[6] == (byte) 0xaa && p[101] == (byte) 0xff, "pakiet WoL");
        Thread.sleep(300);
    }
}
