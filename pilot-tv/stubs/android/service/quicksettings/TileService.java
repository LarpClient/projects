package android.service.quicksettings;

/** Tylko do kompilacji (API 24+, brak w android.jar 23). Nie trafia do APK. */
public class TileService extends android.app.Service {
    public android.os.IBinder onBind(android.content.Intent i) { return null; }
    public void onClick() { }
}
