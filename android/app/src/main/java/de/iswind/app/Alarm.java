package de.iswind.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Windalarm: Zeitplan und Meldungen. Welche Bedingungen gelten und ob sie erfüllt sind, rechnet allein die Seite (alarmLauf);
 * hier steht nur, wann sie gefragt wird und wie ihre Antwort klingt und aussieht.
 */
final class Alarm {
  static final String PRUEFEN = "de.iswind.app.PRUEFEN", ZEIGEN = "de.iswind.app.ZEIGEN", LEISE = "de.iswind.app.LEISE",
      AUS = "de.iswind.app.AUS", SPAETER = "de.iswind.app.SPAETER";
  static final int HINWEIS = 1, DIENST = 2;            // feste Nummern; Meldungen der Seite sind größer
  static final long LAEUTEN = 5 * 60_000L, SCHLUMMER = 10 * 60_000L, NOCHMAL = 10 * 60_000L;
  static final int VERSUCHE = 3;

  private Alarm() {}

  static SharedPreferences merk(Context c) { return c.getSharedPreferences("alarm", Context.MODE_PRIVATE); }

  // ----- Zeitplan -----

  /** Nächste Prüfzeit stellen. Zeitplan der Seite: {zeiten: [{uhr: "19:00", tage: [0..6], 0 = Montag}]} */
  static void plane(Context c) {
    Intent i = new Intent(c, AlarmEmpfaenger.class).setAction(PRUEFEN);
    ZonedDateTime jetzt = ZonedDateTime.now(ZoneId.systemDefault()), erste = null;
    try {
      JSONArray zeiten = new JSONObject(merk(c).getString("plan", "{}")).optJSONArray("zeiten");
      for (int n = 0; zeiten != null && n < zeiten.length(); n++) {
        JSONObject z = zeiten.getJSONObject(n);
        LocalTime uhr = LocalTime.parse(z.getString("uhr"));
        String tage = z.getJSONArray("tage").toString();
        for (int d = 0; d < 8; d++) {
          ZonedDateTime t = jetzt.toLocalDate().plusDays(d).atTime(uhr).atZone(jetzt.getZone());
          if (!t.isAfter(jetzt) || !tage.contains(String.valueOf(t.getDayOfWeek().getValue() - 1))) continue;
          if (erste == null || t.isBefore(erste)) { erste = t; i.putExtra("uhr", z.getString("uhr")).putExtra("tag", t.getDayOfWeek().getValue() - 1); }
          break;
        }
      }
    } catch (JSONException | java.time.DateTimeException e) { /* unlesbarer Plan: nichts stellen, die Seite schickt beim Öffnen einen neuen */ }
    PendingIntent p = PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    if (erste == null) c.getSystemService(AlarmManager.class).cancel(p); else stelle(c, erste.toInstant().toEpochMilli(), p);
  }

  static boolean genau(Context c) { return Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms(); }

  static void stelle(Context c, long wann, PendingIntent p) {
    AlarmManager m = c.getSystemService(AlarmManager.class);
    if (genau(c)) m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wann, p); else m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wann, p);
  }

  /** Vorhersage war nicht zu bekommen: dieselbe Prüfung etwas später noch einmal */
  static void nochmal(Context c, String uhr, int tag, int versuch) {
    Intent i = new Intent(c, AlarmEmpfaenger.class).setAction(PRUEFEN).putExtra("uhr", uhr).putExtra("tag", tag).putExtra("versuch", versuch);
    stelle(c, System.currentTimeMillis() + NOCHMAL, PendingIntent.getBroadcast(c, 2, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
  }

  private static PendingIntent an(Context c, String was, int nr) {
    Intent i = new Intent(c, AlarmEmpfaenger.class).setAction(was).putExtra("nr", nr);
    return PendingIntent.getBroadcast(c, nr, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  static void spaeter(Context c, String was, int nr, long inMs) { stelle(c, System.currentTimeMillis() + inMs, an(c, was, nr)); }

  // ----- Meldungen: Inhalt liegt als Datei bereit, damit „leise“ und „in 10 Minuten“ ihn wiederfinden -----

  private static File datei(Context c, int nr) { File o = new File(c.getFilesDir(), "meldungen"); o.mkdirs(); return new File(o, nr + ".json"); }

  static void merke(Context c, JSONObject m) throws IOException, JSONException {
    File[] alte = datei(c, 0).getParentFile().listFiles();
    if (alte != null) for (File f : alte) if (System.currentTimeMillis() - f.lastModified() > 3 * 86_400_000L) f.delete();
    try (FileOutputStream out = new FileOutputStream(datei(c, m.getInt("nr")))) { out.write(m.toString().getBytes(StandardCharsets.UTF_8)); }
  }

  static void zeige(Context c, int nr, boolean leise) {
    JSONObject m;
    try (InputStream in = new FileInputStream(datei(c, nr))) { m = new JSONObject(new String(Seitenlager.lies(in), StandardCharsets.UTF_8)); }
    catch (IOException | JSONException e) { return; }
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    boolean wecker = m.optBoolean("wecker") && !leise;
    Bitmap bild = bild(m.optString("bild")), kopf = bild(m.optString("kopf"));
    Notification.Builder b = new Notification.Builder(c, kanal(c, leise ? "still" : m.optString("ton"), wecker, leise))
        .setSmallIcon(R.drawable.schaf).setColor(c.getColor(R.color.meer))
        .setContentTitle(m.optString("titel")).setContentText(m.optString("text"))
        .setCategory(wecker ? Notification.CATEGORY_ALARM : Notification.CATEGORY_REMINDER)
        .setVisibility(Notification.VISIBILITY_PUBLIC).setAutoCancel(true).setOngoing(wecker).setShowWhen(true)
        .setContentIntent(oeffnen(c, m.optString("spot"), nr));
    if (kopf != null) b.setLargeIcon(kopf);
    if (bild != null) b.setStyle(new Notification.BigPictureStyle().bigPicture(bild).bigLargeIcon((Bitmap) null)
        .setBigContentTitle(m.optString("titel")).setSummaryText(m.optString("zusatz")));
    if (wecker) {
      Icon i = Icon.createWithResource(c, R.drawable.schaf);
      b.addAction(new Notification.Action.Builder(i, "Ausschalten", an(c, AUS, nr)).build());
      b.addAction(new Notification.Action.Builder(i, "In 10 Minuten noch mal", an(c, SPAETER, nr)).build());
    }
    Notification n = b.build();
    if (wecker) { n.flags |= Notification.FLAG_INSISTENT; spaeter(c, LEISE, nr, LAEUTEN); }
    nm.cancel(nr);   // sonst übernimmt Android bei einer erneuten Meldung weder Kanal noch Ton
    nm.notify(nr, n);
  }

  static void hinweis(Context c, String titel, String text) {
    c.getSystemService(NotificationManager.class).notify(HINWEIS, new Notification.Builder(c, kanal(c, "still", false, true)).setSmallIcon(R.drawable.schaf)
        .setColor(c.getColor(R.color.meer)).setContentTitle(titel).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
        .setContentIntent(oeffnen(c, "", HINWEIS)).build());
  }

  private static Bitmap bild(String base64) {
    if (base64.isEmpty()) return null;
    byte[] b = Base64.decode(base64, Base64.DEFAULT);
    return BitmapFactory.decodeByteArray(b, 0, b.length);
  }

  private static PendingIntent oeffnen(Context c, String spot, int nr) {
    Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("spot", spot).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    return PendingIntent.getActivity(c, nr, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  /** Der Ton gehört bei Android zum Kanal und ist danach fest. Deshalb je Ton und Art ein eigener Kanal. */
  private static String kanal(Context c, String ton, boolean wecker, boolean leise) {
    Uri klang = null;
    String id = ton, name;
    switch (ton) {
      case "herde": name = "Mäh, ganze Herde"; break;
      case "horn": name = "Nebelhorn"; break;
      case "glocke": name = "Schiffsglocke"; break;
      case "still": name = leise ? "Hinweise ohne Ton" : "nur vibrieren"; id = leise ? "leise" : ton; break;
      case "handy":
        name = "Ton vom Handy";
        String gewaehlt = merk(c).getString("ton", null);
        klang = gewaehlt != null ? Uri.parse(gewaehlt) : RingtoneManager.getDefaultUri(wecker ? RingtoneManager.TYPE_ALARM : RingtoneManager.TYPE_NOTIFICATION);
        id += Integer.toHexString(String.valueOf(klang).hashCode());
        break;
      default: name = "Mäh"; id = ton = "maeh";
    }
    if (klang == null && !ton.equals("still")) klang = Uri.parse("android.resource://" + c.getPackageName() + "/raw/" + ton);
    if (wecker) id += "-wecker";
    NotificationChannel k = new NotificationChannel(id, "Windalarm: " + name + (wecker ? ", wie ein Wecker" : ""), leise ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_HIGH);
    k.setSound(klang, klang == null ? null : new AudioAttributes.Builder().setUsage(wecker ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
    k.enableVibration(!leise);
    if (!leise) k.setVibrationPattern(new long[] {0, 400, 200, 400, 200, 600});
    k.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
    c.getSystemService(NotificationManager.class).createNotificationChannel(k);
    return id;
  }

  static Notification dienstmeldung(Context c) {
    NotificationChannel k = new NotificationChannel("pruefung", "Prüfung der Vorhersage", NotificationManager.IMPORTANCE_MIN);
    c.getSystemService(NotificationManager.class).createNotificationChannel(k);
    return new Notification.Builder(c, "pruefung").setSmallIcon(R.drawable.schaf).setContentTitle("Windalarm prüft die Vorhersage").build();
  }

  /** Was dem Klingeln im Weg steht, für die Hinweise auf der Seite */
  static String stand(Context c) {
    try {
      return new JSONObject().put("meldungen", c.getSystemService(NotificationManager.class).areNotificationsEnabled()).put("genau", genau(c))
          .put("akku", c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName()))
          .put("laut", c.getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_ALARM) > 0).toString();
    } catch (JSONException e) { throw new IllegalStateException(e); }
  }
}
