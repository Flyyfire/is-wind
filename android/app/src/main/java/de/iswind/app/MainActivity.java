package de.iswind.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.MotionEvent;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/**
 * Zeigt die Seite „Is Wind?“ unter ihrer echten Adresse, liefert sie dem WebView aber vom Gerät:
 * zuletzt geladene Fassung, sonst die mitgelieferte. So öffnet die App sofort und auch ohne Netz.
 * Neue Fassungen holt sie im Hintergrund von derselben Adresse; eine neue APK ist dafür nicht nötig.
 */
public class MainActivity extends Activity {
  static final String SEITE = "https://flyyfire.github.io/is-wind/";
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
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    web.addJavascriptInterface(new Speicher(), "IsWindApp");
    web.setWebViewClient(new Seite());
    // Den Service Worker der Seite nie einrichten: Er würde an der App vorbei eine zweite Kopie der Seite führen
    ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
      @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest r) { return fehlt(); }
    });
    setContentView(web);
    gestartet = SystemClock.elapsedRealtime();
    if (zustand == null || web.restoreState(zustand) == null) web.loadUrl(SEITE);
  }

  @Override protected void onStart() {
    super.onStart();
    long jetzt = SystemClock.elapsedRealtime();
    if (neueFassung && verlassen > 0 && jetzt - verlassen > LANGE_WEG) neuLaden();
    if (geprueft == 0 || jetzt - geprueft > PRUEFABSTAND) nachNeuerFassungSehen();
  }

  @Override protected void onStop() { super.onStop(); verlassen = SystemClock.elapsedRealtime(); }
  @Override protected void onResume() { super.onResume(); web.onResume(); }
  @Override protected void onPause() { web.onPause(); super.onPause(); }
  @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); web.saveState(b); }
  @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

  @Override public boolean dispatchTouchEvent(MotionEvent e) { beruehrt = true; return super.dispatchTouchEvent(e); }

  /** Schließt das oberste offene Feld der Seite, das keinen eigenen Eintrag im Verlauf hat. */
  private static final String FELD_ZU =
      "(() => { const d = document.querySelector('dialog[open]'); if (d) { d.close(); return true; }"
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

  /** Je APK ein eigener Ordner: Nach einem App-Update gilt zuerst die mitgelieferte, neuere Fassung. */
  private File ordner() {
    long nr;
    try { nr = getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); }
    catch (Exception e) { throw new IllegalStateException(e); }
    File o = new File(getFilesDir(), "seite-" + nr);
    if (!o.isDirectory()) {
      File[] alte = getFilesDir().listFiles((d, n) -> n.startsWith("seite-"));
      if (alte != null) for (File a : alte) {
        File[] inhalt = a.listFiles();
        if (inhalt != null) for (File f : inhalt) f.delete();
        a.delete();
      }
      o.mkdirs();
    }
    return o;
  }

  private void nachNeuerFassungSehen() {
    if (laeuft) return;
    laeuft = true;
    new Thread(() -> {
      Boolean neu = null;
      try { neu = holeSeite(); } catch (IOException e) { /* kein Netz: vorhandene Fassung gilt weiter */ }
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

  /** @return true, wenn eine andere Fassung als die vorhandene gespeichert wurde */
  private boolean holeSeite() throws IOException {
    File datei = new File(ordner(), "index.html");
    SharedPreferences merk = getSharedPreferences("seite", MODE_PRIVATE);
    HttpURLConnection c = (HttpURLConnection) new URL(SEITE).openConnection();
    try {
      c.setConnectTimeout(10_000);
      c.setReadTimeout(20_000);
      c.setUseCaches(false);
      String etag = merk.getString("etag", null);
      if (etag != null && datei.exists()) c.setRequestProperty("If-None-Match", etag);
      if (c.getResponseCode() != 200 || !SEITE.equals(c.getURL().toString())) return false;
      byte[] neu;
      try (InputStream in = c.getInputStream()) { neu = lies(in); }
      // Abgebrochene oder fremde Antworten nie übernehmen
      String text = new String(neu, StandardCharsets.UTF_8);
      if (!text.contains("<title>Is Wind?</title>") || !text.trim().endsWith("</html>")) return false;
      boolean anders;
      try (InputStream alt = oeffne("index.html")) { anders = !java.util.Arrays.equals(neu, lies(alt)); }
      if (anders) {
        File halb = new File(datei.getParentFile(), "index.neu");
        try (FileOutputStream out = new FileOutputStream(halb)) { out.write(neu); out.getFD().sync(); }
        if (!halb.renameTo(datei)) throw new IOException("Umbenennen fehlgeschlagen");
      }
      merk.edit().putString("etag", c.getHeaderField("ETag")).apply();
      return anders;
    } finally { c.disconnect(); }
  }

  private InputStream oeffne(String name) throws IOException {
    File f = new File(ordner(), name);
    return f.exists() ? new FileInputStream(f) : getAssets().open("www/" + name);
  }

  static WebResourceResponse fehlt() {
    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
  }

  static byte[] lies(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[65536];
    for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    return out.toByteArray();
  }

  private class Seite extends WebViewClient {
    @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
      String url = r.getUrl().buildUpon().clearQuery().fragment(null).build().toString();
      if (!url.startsWith(SEITE) || !"GET".equals(r.getMethod())) return null;
      String name = url.substring(SEITE.length());
      if (name.isEmpty()) name = "index.html";
      try {
        if (name.equals("sw.js") || name.contains("..")) throw new IOException();   // das Offline-Lesen übernimmt die App
        String art = name.endsWith(".html") ? "text/html" : name.endsWith(".png") ? "image/png" : "application/json";
        Map<String, String> kopf = Collections.singletonMap("Cache-Control", "no-store");
        return new WebResourceResponse(art, art.equals("image/png") ? null : "utf-8", 200, "OK", kopf, oeffne(name));
      } catch (IOException e) {
        return name.equals("sw.js") ? fehlt() : null;   // sonst nicht mitgeliefert: aus dem Netz
      }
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

  private void hinweis(String text) { runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show()); }
}
