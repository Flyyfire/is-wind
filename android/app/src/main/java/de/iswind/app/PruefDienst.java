package de.iswind.app;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** Öffnet die Seite unsichtbar, lässt sie die Alarme einer Prüfzeit rechnen und zeigt das Ergebnis. */
public class PruefDienst extends Service {
  static final long HOECHSTENS = 100_000L;   // kurze Vordergrunddienste beendet Android nach rund 3 Minuten

  private final Handler haupt = new Handler(Looper.getMainLooper());
  private PowerManager.WakeLock wach;
  private WebView web;
  private String uhr;
  private int tag, versuch;

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent i, int flags, int id) {
    if (Build.VERSION.SDK_INT >= 34) startForeground(Alarm.DIENST, Alarm.dienstmeldung(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
    else startForeground(Alarm.DIENST, Alarm.dienstmeldung(this));
    if (i == null || i.getStringExtra("uhr") == null) { stopSelf(); return START_NOT_STICKY; }
    if (web != null) return START_NOT_STICKY;   // läuft schon
    uhr = i.getStringExtra("uhr"); tag = i.getIntExtra("tag", 0); versuch = i.getIntExtra("versuch", 1);
    wach = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iswind:alarm");
    wach.acquire(HOECHSTENS + 60_000L);
    haupt.postDelayed(() -> fertig(null), HOECHSTENS);
    try {
      web = new WebView(this);
      Seitenlager.einrichten(web);
      web.addJavascriptInterface(new Bruecke(), "IsWindApp");
      web.setWebViewClient(new WebViewClient() {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return Seitenlager.antwort(PruefDienst.this, r); }
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { fertig(null); return true; }
      });
      web.layout(0, 0, 720, 1280);
      web.loadUrl(Seitenlager.SEITE + "?wecker");
    } catch (RuntimeException e) { Log.w("IsWind", e); fertig(null); }   // z. B. WebView wird gerade aktualisiert
    return START_NOT_STICKY;
  }

  /** Was die Seite im Prüflauf aufruft. alarmSetzen zeigt ihr, dass die App Alarme kann. */
  private class Bruecke {
    @JavascriptInterface public String auftrag() {
      try { return new JSONObject().put("uhr", uhr).put("tag", tag).toString(); } catch (JSONException e) { return "{}"; }
    }
    @JavascriptInterface public void alarmFertig(String json) { haupt.post(() -> fertig(json)); }
    @JavascriptInterface public void alarmSetzen(String json) { }
  }

  private boolean erledigt;

  private void fertig(String json) {
    if (erledigt) return;
    erledigt = true;
    haupt.removeCallbacksAndMessages(null);
    boolean fehler = json == null;
    int zahl = 0;
    try {
      if (json != null) {
        JSONObject r = new JSONObject(json);
        fehler = r.optInt("fehler") > 0;
        JSONArray l = r.getJSONArray("meldungen");
        for (int n = 0; n < l.length(); n++, zahl++) { JSONObject m = l.getJSONObject(n); Alarm.merke(this, m); Alarm.zeige(this, m.getInt("nr"), false); }
      }
    } catch (JSONException | IOException e) { Log.w("IsWind", e); fehler = true; }
    Log.i("IsWind", "Prüfung " + uhr + ", Versuch " + versuch + ": " + zahl + " Meldungen" + (fehler ? ", Vorhersage fehlt" : ""));
    if (fehler && versuch < Alarm.VERSUCHE) Alarm.nochmal(this, uhr, tag, versuch + 1);
    else if (fehler) Alarm.hinweis(this, "Windalarm konnte nicht prüfen", "Die Vorhersage für die Prüfung um " + uhr + " Uhr ließ sich dreimal nicht laden. Bitte selbst nachsehen.");
    if (web != null) { web.destroy(); web = null; }
    // Wer die App selten öffnet, bekommt neue Korrekturwerte hierüber: gilt ab der nächsten Prüfung
    new Thread(() -> { try { Seitenlager.hole(this); } catch (IOException e) { /* beim nächsten Mal */ } haupt.post(this::stopSelf); }).start();
  }

  @Override public void onTimeout(int id) { stopSelf(); }

  @Override public void onDestroy() {
    haupt.removeCallbacksAndMessages(null);
    if (web != null) web.destroy();
    if (wach != null && wach.isHeld()) wach.release();
    super.onDestroy();
  }
}
