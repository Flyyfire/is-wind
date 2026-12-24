package de.iswind.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.MotionEvent;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.IOException;
import java.io.OutputStream;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Zeigt die Seite „Is Wind?“ unter ihrer echten Adresse, liefert sie dem WebView aber vom Gerät:
 * zuletzt geladene Fassung, sonst die mitgelieferte. So öffnet die App sofort und auch ohne Netz.
 * Neue Fassungen holt sie im Hintergrund von derselben Adresse; eine neue APK ist dafür nicht nötig.
 */
public class MainActivity extends Activity {
  static final String SEITE = Seitenlager.SEITE;
  static final long PRUEFABSTAND = 10 * 60_000L;   // höchstens alle 10 min nach einer neuen Fassung sehen
  static final long LANGE_WEG = 30 * 60_000L;      // danach darf die neue Fassung beim Zurückkehren erscheinen
  static final long FRISCH = 8_000L;               // so lange nach dem Start auch sofort, wenn noch nichts berührt wurde

  private WebView web;
  private long gestartet, verlassen, geprueft;
  private boolean beruehrt, neueFassung, laeuft;

  @Override protected void onCreate(Bundle zustand) {
    super.onCreate(zustand);
    boolean test = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    WebView.setWebContentsDebuggingEnabled(test);
    web = new WebView(this);
    web.setBackgroundColor(getColor(R.color.meer));
    Seitenlager.einrichten(web);
    web.addJavascriptInterface(new Speicher(), "IsWindApp");
    web.setWebViewClient(new Seite());
    setContentView(web);
    gestartet = SystemClock.elapsedRealtime();
    if (zustand == null || web.restoreState(zustand) == null) web.loadUrl(SEITE + (spot(getIntent()).isEmpty() ? "" : "#" + spot(getIntent())));
  }

  /** Angetippter Alarm: diesen Spot zeigen */
  private static String spot(Intent i) { String s = i == null ? null : i.getStringExtra("spot"); return s != null && s.matches("[a-z0-9]+") ? s : ""; }

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    String s = spot(i);
    if (!s.isEmpty()) web.evaluateJavascript("(() => { const s = ALLE.find(s => s.id === '" + s + "'); if (!s) return; $('info').close(); $('menue').hidden = true; oeffne(s, false, true); })()", null);
  }

  @Override protected void onStart() {
    super.onStart();
    long jetzt = SystemClock.elapsedRealtime();
    if (neueFassung && verlassen > 0 && jetzt - verlassen > LANGE_WEG) neuLaden();
    if (geprueft == 0 || jetzt - geprueft > PRUEFABSTAND) nachNeuerFassungSehen();
  }

  @Override protected void onStop() { super.onStop(); verlassen = SystemClock.elapsedRealtime(); }
  @Override protected void onResume() { super.onResume(); web.onResume(); standMelden(); }
  @Override protected void onPause() { web.onPause(); super.onPause(); }
  @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); web.saveState(b); }
  @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

  @Override public boolean dispatchTouchEvent(MotionEvent e) { beruehrt = true; return super.dispatchTouchEvent(e); }

  /** Schließt das oberste offene Feld der Seite, das keinen eigenen Eintrag im Verlauf hat. */
  private static final String FELD_ZU =
      "(() => { if (window.alarmZurueck && alarmZurueck()) return true; const d = document.querySelector('dialog[open]'); if (d) { d.close(); return true; }"
      + "for (const n of ['menue', 'treffer']) { const f = document.getElementById(n); if (f && !f.hidden) { f.hidden = true; return true; } }"
      + "return false; })()";

  @Override public void onBackPressed() {
    web.evaluateJavascript(FELD_ZU, zu -> {
      if ("true".equals(zu) || isDestroyed()) return;
      if (web.canGoBack()) web.goBack(); else moveTaskToBack(true);
    });
  }

  private void neuLaden() { neueFassung = false; web.reload(); }

  // ----- Fassungen der Seite -----

  private void nachNeuerFassungSehen() {
    if (laeuft) return;
    laeuft = true;
    new Thread(() -> {
      Boolean neu = null;
      try { neu = Seitenlager.hole(this); } catch (IOException e) { /* kein Netz: vorhandene Fassung gilt weiter */ }
      final Boolean ergebnis = neu;
      runOnUiThread(() -> {
        laeuft = false;
        if (ergebnis == null) return;
        geprueft = SystemClock.elapsedRealtime();
        if (!ergebnis || isDestroyed()) return;
        neueFassung = true;
        if (!beruehrt && geprueft - gestartet < FRISCH) neuLaden();
      });
    }).start();
  }

  private class Seite extends WebViewClient {
    @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
      return Seitenlager.antwort(MainActivity.this, r);
    }

    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
      if (r.getUrl().toString().startsWith(SEITE)) return false;
      try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()).addCategory(Intent.CATEGORY_BROWSABLE)); }
      catch (ActivityNotFoundException e) { hinweis("Dafür ist keine App installiert"); }
      return true;
    }

    @Override public void onPageFinished(WebView v, String url) { v.evaluateJavascript(HERUNTERLADEN, null); }

    @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { recreate(); return true; }
  }

  // ----- Dateien speichern: Ein WebView kann <a download> mit blob: oder data: nicht selbst -----

  private static final String HERUNTERLADEN =
      "(() => { if (window.__isWindLaden) return; window.__isWindLaden = 1;"
      + "const hol = a => fetch(a.href).then(r => r.blob()).then(b => { const l = new FileReader();"
      + "  l.onload = () => IsWindApp.speichern(a.download || 'is-wind.txt', b.type, l.result.slice(l.result.indexOf(',') + 1)); l.readAsDataURL(b); });"
      + "const passt = a => a && a.hasAttribute('download') && /^(blob|data):/.test(a.href);"
      + "const klick = HTMLAnchorElement.prototype.click;"
      + "HTMLAnchorElement.prototype.click = function () { passt(this) ? hol(this) : klick.call(this); };"
      + "document.addEventListener('click', e => { const a = e.target.closest && e.target.closest('a[download]');"
      + "  if (passt(a)) { e.preventDefault(); hol(a); } }, true); })()";

  private class Speicher {
    @JavascriptInterface public void alarmSetzen(String json) { Alarm.merk(MainActivity.this).edit().putString("plan", json).commit(); Alarm.plane(MainActivity.this); }
    @JavascriptInterface public String alarmStand() { return Alarm.stand(MainActivity.this); }
    @JavascriptInterface public void alarmErlauben(String was) { runOnUiThread(() -> erlauben(was)); }
    @JavascriptInterface public void tonWaehlen() {
      runOnUiThread(() -> startActivityForResult(new Intent(RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
          .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false), TONWAHL));
    }
    @JavascriptInterface public void alarmProbe(String json, int sekunden) {
      try {
        JSONObject m = new JSONObject(json);
        Alarm.merke(MainActivity.this, m);
        if (sekunden > 0) { Alarm.spaeter(MainActivity.this, Alarm.ZEIGEN, m.getInt("nr"), sekunden * 1000L); hinweis("Kommt in 1 Minute. Handy ruhig sperren."); }
        else Alarm.zeige(MainActivity.this, m.getInt("nr"), false);
      } catch (JSONException | IOException e) { hinweis("Probe hat nicht geklappt"); }
    }

    @JavascriptInterface public void speichern(String name, String art, String base64) {
      String sauber = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
      ContentValues w = new ContentValues();
      w.put(MediaStore.MediaColumns.DISPLAY_NAME, sauber);
      w.put(MediaStore.MediaColumns.MIME_TYPE, art == null || art.isEmpty() ? "application/octet-stream" : art.split(";")[0]);
      w.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
      Uri ziel = null;
      try {
        ziel = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, w);
        try (OutputStream out = getContentResolver().openOutputStream(ziel)) { out.write(Base64.decode(base64, Base64.DEFAULT)); }
        hinweis("In „Downloads“ gespeichert: " + sauber);
      } catch (Exception e) {
        if (ziel != null) getContentResolver().delete(ziel, null, null);
        hinweis("Speichern hat nicht geklappt");
      }
    }
  }

  // ----- Windalarm: Aufrufe der Seite -----

  private static final int TONWAHL = 7;

  /** Nach Erlaubnissen oder Einstellungen: die Seite soll ihre Hinweise neu zeichnen */
  private void standMelden() { web.evaluateJavascript("window.alarmStandNeu && alarmStandNeu()", null); }

  @Override public void onRequestPermissionsResult(int nr, String[] was, int[] wie) { super.onRequestPermissionsResult(nr, was, wie); standMelden(); }

  @Override protected void onActivityResult(int nr, int wie, Intent i) {
    super.onActivityResult(nr, wie, i);
    if (nr != TONWAHL || wie != RESULT_OK || i == null) return;
    Uri ton = i.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
    if (ton != null) Alarm.merk(this).edit().putString("ton", ton.toString()).apply();
  }

  private void starte(Intent i) { try { startActivity(i); } catch (ActivityNotFoundException e) { hinweis("Diese Einstellung hat das Handy nicht"); } }

  private void erlauben(String was) {
    Uri app = Uri.parse("package:" + getPackageName());
    switch (was) {
      case "meldungen":
        boolean gefragt = Alarm.merk(this).getBoolean("gefragt", false);   // Android fragt höchstens zweimal, danach nur über die Einstellungen
        if (Build.VERSION.SDK_INT >= 33 && (!gefragt || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
          Alarm.merk(this).edit().putBoolean("gefragt", true).apply();
          requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 8);
        } else starte(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        break;
      case "genau": if (Build.VERSION.SDK_INT >= 31) starte(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app)); break;
      case "akku": starte(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app)); break;
      case "laut": starte(new Intent(Settings.ACTION_SOUND_SETTINGS)); break;
      default:
    }
  }

  private void hinweis(String text) { runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show()); }
}
