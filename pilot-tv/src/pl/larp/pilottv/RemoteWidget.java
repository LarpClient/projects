package pl.larp.pilottv;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public class RemoteWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        bind(c, v, R.id.w_power, "KEY_POWER");
        bind(c, v, R.id.w_down, "KEY_VOLDOWN");
        bind(c, v, R.id.w_mute, "KEY_MUTE");
        bind(c, v, R.id.w_up, "KEY_VOLUP");
        for (int id : ids) manager.updateAppWidget(id, v);
    }

    private static void bind(Context c, RemoteViews v, int view, String key) {
        Intent i = new Intent(c, ActionReceiver.class).setAction(key);
        v.setOnClickPendingIntent(view, PendingIntent.getBroadcast(c, 0, i, 0x04000000 /* IMMUTABLE */));
    }
}
