package pl.larp.pilottv;

import android.service.quicksettings.TileService;

public class PowerTile extends TileService {
    @Override public void onClick() { ActionReceiver.send(getApplicationContext(), "KEY_POWER", null); }
}
