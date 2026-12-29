package pl.larp.pilottv;

import android.service.quicksettings.TileService;

public class MuteTile extends TileService {
    @Override public void onClick() { ActionReceiver.send(getApplicationContext(), "KEY_MUTE", null); }
}
