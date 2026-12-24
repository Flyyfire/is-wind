package de.iswind.app;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Prüfzeiten, Knöpfe der Meldungen, Neustart des Handys, Umstellen der Uhr. */
public class AlarmEmpfaenger extends BroadcastReceiver {
  @Override public void onReceive(Context c, Intent i) {
    String was = i.getAction() == null ? "" : i.getAction();
    int nr = i.getIntExtra("nr", 0);
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    switch (was) {
      case Alarm.PRUEFEN:
        Alarm.plane(c);
        try { c.startForegroundService(new Intent(c, PruefDienst.class).putExtras(i)); }
        catch (IllegalStateException e) { Alarm.hinweis(c, "Windalarm konnte nicht prüfen", "Android hat die Prüfung im Hintergrund verhindert. In der App unter „Windalarm“ steht, was erlaubt werden muss."); }
        break;
      case Alarm.ZEIGEN: Alarm.zeige(c, nr, false); break;
      case Alarm.LEISE: // nach 5 Minuten Läuten bleibt die Meldung ohne Ton stehen, aber nur, wenn sie noch da ist
        for (android.service.notification.StatusBarNotification s : nm.getActiveNotifications()) if (s.getId() == nr && s.isOngoing()) { Alarm.zeige(c, nr, true); break; }
        break;
      case Alarm.AUS: nm.cancel(nr); break;
      case Alarm.SPAETER: nm.cancel(nr); Alarm.spaeter(c, Alarm.ZEIGEN, nr, Alarm.SCHLUMMER); break;
      default: Alarm.plane(c);   // Neustart, neue Fassung, Uhr oder Zeitzone geändert
    }
  }
}
