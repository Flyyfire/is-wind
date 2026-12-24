package de.iswind.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/** Die Seite auf dem Gerät: zuletzt geladene Fassung, sonst die mitgelieferte. Gemeinsam für Anzeige und Windalarm. */
final class Seitenlager {
  static final String SEITE = "https://flyyfire.github.io/is-wind/";

  private Seitenlager() {}

  /** Gleiche Einstellungen für sichtbare Seite und Prüflauf, damit beide denselben Speicher benutzen. */
  static void einrichten(WebView web) {
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    // Den Service Worker der Seite nie einrichten: Er würde an der App vorbei eine zweite Kopie der Seite führen
    ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
      @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest r) { return fehlt(); }
    });
  }

  /** Je APK ein eigener Ordner: Nach einem App-Update gilt zuerst die mitgelieferte, neuere Fassung. */
  private static synchronized File ordner(Context c) {
    long nr;
    try { nr = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
    catch (Exception e) { throw new IllegalStateException(e); }
    File o = new File(c.getFilesDir(), "seite-" + nr);
    if (!o.isDirectory()) {
      File[] alte = c.getFilesDir().listFiles((d, n) -> n.startsWith("seite-"));
      if (alte != null) for (File a : alte) {
        File[] inhalt = a.listFiles();
        if (inhalt != null) for (File f : inhalt) f.delete();
        a.delete();
      }
      o.mkdirs();
    }
    return o;
  }

  static InputStream oeffne(Context c, String name) throws IOException {
    File f = new File(ordner(c), name);
    return f.exists() ? new FileInputStream(f) : c.getAssets().open("www/" + name);
  }

  /** @return true, wenn eine andere Fassung als die vorhandene gespeichert wurde */
  static synchronized boolean hole(Context ctx) throws IOException {
    File datei = new File(ordner(ctx), "index.html");
    SharedPreferences merk = ctx.getSharedPreferences("seite", Context.MODE_PRIVATE);
    HttpURLConnection c = (HttpURLConnection) new URL(BuildConfig.QUELLE).openConnection();
    try {
      c.setConnectTimeout(10_000);
      c.setReadTimeout(20_000);
      c.setUseCaches(false);
      String etag = merk.getString("etag", null);
      if (etag != null && datei.exists()) c.setRequestProperty("If-None-Match", etag);
      if (c.getResponseCode() != 200 || !BuildConfig.QUELLE.equals(c.getURL().toString())) return false;
      byte[] neu;
      try (InputStream in = c.getInputStream()) { neu = lies(in); }
      // Abgebrochene oder fremde Antworten nie übernehmen
      String text = new String(neu, StandardCharsets.UTF_8);
      if (!text.contains("<title>Is Wind?</title>") || !text.trim().endsWith("</html>")) return false;
      boolean anders;
      try (InputStream alt = oeffne(ctx, "index.html")) { anders = !java.util.Arrays.equals(neu, lies(alt)); }
      if (anders) {
        File halb = new File(datei.getParentFile(), "index.neu");
        try (FileOutputStream out = new FileOutputStream(halb)) { out.write(neu); out.getFD().sync(); }
        if (!halb.renameTo(datei)) throw new IOException("Umbenennen fehlgeschlagen");
      }
      merk.edit().putString("etag", c.getHeaderField("ETag")).apply();
      return anders;
    } finally { c.disconnect(); }
  }

  /** Dateien der Seite vom Gerät; null: aus dem Netz */
  static WebResourceResponse antwort(Context c, WebResourceRequest r) {
    String url = r.getUrl().buildUpon().clearQuery().fragment(null).build().toString();
    if (!url.startsWith(SEITE) || !"GET".equals(r.getMethod())) return null;
    String name = url.substring(SEITE.length());
    if (name.isEmpty()) name = "index.html";
    try {
      if (name.equals("sw.js") || name.contains("..")) throw new IOException();   // das Offline-Lesen übernimmt die App
      String art = name.endsWith(".html") ? "text/html" : name.endsWith(".png") ? "image/png" : "application/json";
      Map<String, String> kopf = Collections.singletonMap("Cache-Control", "no-store");
      return new WebResourceResponse(art, art.equals("image/png") ? null : "utf-8", 200, "OK", kopf, oeffne(c, name));
    } catch (IOException e) {
      return name.equals("sw.js") ? fehlt() : null;   // sonst nicht mitgeliefert: aus dem Netz
    }
  }

  private static WebResourceResponse fehlt() {
    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
  }

  static byte[] lies(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[65536];
    for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    return out.toByteArray();
  }
}
