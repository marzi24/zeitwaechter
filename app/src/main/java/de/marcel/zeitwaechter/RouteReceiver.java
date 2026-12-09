package de.marcel.zeitwaechter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Wecker für die regelmäßige Fahrzeit-Meldung („Heimweg jetzt: …“). */
public class RouteReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        // Die Abfrage braucht Internet – das darf nicht im Haupt-Thread laufen.
        final PendingResult pending = goAsync();
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                HomeRoute.onLiveTick(app);
            } finally {
                pending.finish();
            }
        }, "Heimweg").start();
    }
}
