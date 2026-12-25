// Prüft die Test-APK im Android-Emulator: Seite vom Gerät, Zurück-Taste, Windalarm bei geschlossener App.
// Die Test-APK bringt absichtlich eine alte Fassung der Seite mit und holt die neue vom Arbeitszweig (BuildConfig.QUELLE).
import { _android } from 'playwright';
import { execSync } from 'node:child_process';
import { writeFileSync } from 'node:fs';
const PKG = 'de.iswind.app', out = process.argv[2], QUELLE = 'https://raw.githubusercontent.com/Flyyfire/is-wind/claude/project-thread-y53qgz/index.html';
const log = [], sag = (...a) => { const z = a.map(x => typeof x === 'string' ? x : JSON.stringify(x)).join(' '); console.log(z); log.push(z); };
const sh = c => { try { return execSync('adb shell ' + JSON.stringify(c), {encoding: 'utf8', timeout: 60000, maxBuffer: 5e7}).trim(); } catch (e) { return 'FEHLER ' + String(e.stdout || e).slice(0, 200); } };
const warte = ms => new Promise(f => setTimeout(f, ms));
let [dev] = await _android.devices();
sh('settings put global hide_error_dialogs 1'); sag('Zeitzone', sh('cmd alarm set-timezone Europe/Berlin'), sh('date'), 'Android', sh('getprop ro.build.version.release'));
const start = () => sh(`am start -W -n ${PKG}/.MainActivity`);
const seite = async () => { await dev.close().catch(() => {}); [dev] = await _android.devices(); return (await dev.webView({pkg: PKG})).page(); };
const bild = n => dev.screenshot({path: `${out}/${n}.png`}).catch(() => { });
const netz = an => sh(`cmd connectivity airplane-mode ${an ? 'disable' : 'enable'}`);
const soll = (b, t) => { sag(b ? 'ok' : 'NICHT OK', t); if (!b) process.exitCode = 1; };
const NUR = process.env.NUR;   // z. B. „18“: nur diese Schritte
async function schritt(name, f) { if (NUR && !NUR.includes(name[0])) return; try { sag('##', name); await f(); } catch (e) { sag('FEHLER', name, String(e).slice(0, 400)); process.exitCode = 1; await bild('fehler-' + name.replace(/\W+/g, '-')); } writeFileSync(`${out}/log-${name[0]}.txt`, sh('logcat -d -v time | grep -iE "iswind|FATAL|AndroidRuntime|lowmemory|lmkd|DEBUG|chromium|webview" | tail -400')); sh('logcat -G 8M'); }
const meldungen = () => sh('dumpsys notification --noredact').split('NotificationRecord(').slice(1).filter(x => x.includes('pkg=' + PKG)).map(x => ({kanal: (x.match(/channel=(\S+)/) || [])[1], flags: (x.match(/flags=(\S+)/) || [])[1], titel: (x.match(/android\.title=\S+ \((.*)\)/) || [])[1], text: (x.match(/android\.text=\S+ \((.*)\)/) || [])[1], zusatz: (x.match(/android\.summaryText=\S+ \((.*)\)/) || [])[1], bild: /android\.picture=(?!null)/.test(x)})).filter(m => m.kanal !== 'pruefung' && !(parseInt(m.flags) & 0x400))   /* 0x400: Sammelzeile, die Android selbst dazustellt */;
const protokoll = () => sh('logcat -d -s IsWind:*').split('\n').filter(x => /Prüfung/.test(x));
// Alarm auf die nächste volle Minute mit etwas Vorlauf stellen
async function alarmStellen(p, o = {}) {
  return p.evaluate(o => { const t = new Date(Date.now() + 100000), a = {...neuerAlarm(ALLE.find(s => s.name === 'Büsum')), uhr: String(t.getHours()).padStart(2, '0') + ':' + String(t.getMinutes()).padStart(2, '0'), wann: 'vor', dauer: 1, von: 0, bis: 24, g: [{v: 'und', b: [{a: 'wind', von: 0, bis: null}, {a: 'temp', von: -40, bis: null}]}], ...o}; EIN.alarme = [a]; localStorage.removeItem('iswindgemeldet'); alarmSichern(); return a.uhr; }, o);
}
const zeitplan = () => sh('dumpsys alarm').split('\n').filter(x => /de\.iswind\.app\.(PRUEFEN|LEISE|ZEIGEN)/.test(x)).map(x => x.trim()).filter(x => x.startsWith('tag='));
async function aufMeldung(ms) { for (let i = 0; i < ms / 3000; i++) { const m = meldungen(); if (m.length) return m; await warte(3000); } return []; }

await schritt('1 Start ohne Netz, dann neue Fassung', async () => {
  netz(false); await warte(3000); start(); await warte(8000); await bild('1-ohne-netz'); soll((await (await seite()).title()) === 'Is Wind?', 'öffnet ohne Netz');
  sh(`am force-stop ${PKG}`); netz(true); await warte(12000); start(); await warte(15000);
  const soll1 = execSync(`curl -s ${QUELLE} | md5sum`, {encoding: 'utf8'}).split(' ')[0], da = sh(`md5sum /data/data/${PKG}/files/seite-2/index.html`).split(' ')[0]; soll(soll1 === da, 'neue Fassung gespeichert');
  await (await seite()).evaluate(() => { EIN.rundgang = true; sichern(); }).catch(() => {}); sh(`am force-stop ${PKG}`); start(); await warte(8000);
  const p = await seite(); await p.evaluate(() => { EIN.rundgang = true; sichern(); if (RUND) rundEnde(); }); soll(await p.evaluate(() => !!APP), 'Seite erkennt die Alarmfunktion'); await bild('2-start');
});
// Schritt 2 läuft nach 6: Kurz nach dem Hochfahren startet im Emulator der Google-Dienst neu und beendet dabei alle Apps, die seine Schriften benutzen
await schritt('3 Wecker bei geschlossener App im Schlafzustand (Doze)', async () => {
  sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`); start(); await warte(4000); const p = await seite(), uhr = await alarmStellen(p, {wecker: true}); sag('gestellt auf', uhr, zeitplan()); soll(zeitplan().length > 0, 'Zeitplan steht in Android');
  await dev.close().catch(() => {}); sh('logcat -c'); sh('input keyevent 3'); await warte(2000); sh(`am kill ${PKG}`); sh('input keyevent 223'); sh('dumpsys battery unplug'); await warte(1500); sag('Prozess vorher:', sh(`pidof ${PKG}`) || 'keiner', '| Doze:', sh('dumpsys deviceidle force-idle'));
  const m = await aufMeldung(230000); sag('um', sh('date +%H:%M:%S'), m, protokoll()); soll(m.length === 1 && m[0].kanal === 'maeh-wecker' && m[0].bild, 'Meldung mit Bild und Mäh als Wecker');
  sag('Kanal', sh('dumpsys notification').split('\n').filter(x => /mId='maeh-wecker'/.test(x)).map(x => x.trim().slice(0, 700)).slice(0, 1)); sag('Ton läuft', sh('dumpsys audio').split('\n').filter(x => /USAGE_ALARM/.test(x)).slice(-2).map(x => x.trim().slice(0, 250)));
  sh('dumpsys deviceidle unforce'); sh('dumpsys battery reset'); sh('input keyevent 224'); await warte(1500); [dev] = await _android.devices(); await bild('5-sperrbildschirm'); sh('wm dismiss-keyguard'); sh('cmd statusbar expand-notifications'); await warte(2500); await bild('6-meldung');
});
await schritt('4 Knöpfe der Meldung', async () => {
  const xml = () => { sh('uiautomator dump /sdcard/x.xml'); return sh('cat /sdcard/x.xml'); }, druck = async t => { const m = xml().match(new RegExp('text="' + t + '"[^>]*bounds="\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]"', 'i')); if (!m) throw new Error('Knopf fehlt: ' + t); sh(`input tap ${(+m[1] + +m[3]) / 2} ${(+m[2] + +m[4]) / 2}`); await warte(2500); };
  await druck('In 10 Minuten noch mal'); soll(!meldungen().length && zeitplan().some(x => /ZEIGEN/.test(x)), 'Schlummern: Meldung weg, neue gestellt');
  sh('cmd statusbar collapse');
});
await schritt('5 Probe und Antippen', async () => {
  start(); await warte(4000); let p = await seite(); await alarmStellen(p); for (const [ton, wecker] of [['herde', false], ['horn', false], ['glocke', true], ['still', false], ['handy', false]]) { await p.evaluate(([ton, wecker]) => { Object.assign(EIN.alarme[0], {ton, wecker}); return alarmProbe(EIN.alarme[0], 0); }, [ton, wecker]); await warte(2500); const m = meldungen(); sag(ton, m.map(x => x.kanal)); soll(m.length === 1 && m[0].kanal.startsWith(ton), 'Ton ' + ton); }
  sh('cmd statusbar expand-notifications'); await warte(2000); await bild('7-probe'); sh('uiautomator dump /sdcard/x.xml'); const m = sh('cat /sdcard/x.xml').match(/text="Probe[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/); await p.evaluate(() => schliesse()); if (m) sh(`input tap ${(+m[1] + +m[3]) / 2} ${(+m[2] + +m[4]) / 2}`); await warte(3500); p = await seite(); soll(await p.evaluate(() => OFFEN && OFFEN.id === 'buesum'), 'Antippen öffnet den Spot'); soll(!meldungen().length, 'Meldung danach weg');
});
await schritt('6 ohne Netz: neuer Versuch', async () => {
  start(); await warte(3000); const p = await seite(); await alarmStellen(p, {wecker: false}); await dev.close().catch(() => {}); sh('logcat -c'); sh('input keyevent 3'); netz(false); await warte(1000); sh(`am kill ${PKG}`);
  for (let i = 0; i < 80 && !protokoll().length; i++) await warte(3000); sag(protokoll(), zeitplan()); soll(protokoll().some(x => /Vorhersage fehlt/.test(x)), 'Ausfall erkannt'); soll(zeitplan().filter(x => /PRUEFEN/.test(x)).length >= 2, 'zweiter Versuch gestellt'); netz(true); await warte(12000);
  sh('settings put global auto_time 0'); sh('cmd alarm set-time ' + (Date.now() + 10 * 60000 + 5000)); const m = await aufMeldung(60000); sag(m, protokoll()); soll(m.some(x => x.kanal === 'maeh'), 'zweiter Versuch mit Netz meldet'); sh('cmd alarm set-time ' + Date.now()); await warte(2000);
});
await schritt('2 Zurück-Taste und Alarmfeld', async () => {
  sh(`pm revoke ${PKG} android.permission.POST_NOTIFICATIONS`); await warte(1500); start(); await warte(5000); let p = await seite(); await p.evaluate(() => { EIN.alarme = []; alarmSichern(); schliesse(); }); await p.evaluate(() => oeffne(ALLE.find(s => s.name === 'Büsum'))); await warte(5000); await p.click('#spotalarm'); await warte(4000); await bild('3-alarm-einstellen');
  soll(await p.evaluate(() => JSON.parse(APP.alarmStand()).meldungen === false), 'fehlende Erlaubnis wird erkannt');
  await p.click('text=Benachrichtigungen einschalten'); await warte(2500); await bild('4-erlaubnis'); sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`); sh('input keyevent 4'); await warte(1500);
  p = await seite(); sag('Stand', await p.evaluate(() => APP.alarmStand())); soll(await p.evaluate(() => JSON.parse(APP.alarmStand()).genau), 'genaue Weckzeit ohne Nachfrage erlaubt');
  if (!await p.evaluate(() => $('info').open)) await p.evaluate(() => oeffneAlarme(OFFEN)); await warte(500);
  await p.evaluate(() => { ALARM = EIN.alarme[0]; zeigeAlarme(true); }); sag('vorher', await p.evaluate(() => [$('info').open, !!ALARM])); sh('input keyevent 4'); let l; for (let i = 0; i < 12; i++) { await warte(500); l = await p.evaluate(() => [$('info').open, !!ALARM]); if (!l[1]) break; } sag('nachher', l); soll(l[0] && !l[1], 'Zurück: erst zur Liste der Alarme'); sh('input keyevent 4'); await warte(1200); soll(await p.evaluate(() => !$('info').open && location.hash === '#buesum'), 'dann schließt Zurück das Feld');
});
await schritt('8 Testalarm in 1 Minute bei geschlossener App', async () => {
  while (parseFloat(sh('cat /proc/uptime')) < 240) await warte(3000);   // siehe Schritt 2: Neustart des Google-Dienstes abwarten
  sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`); start(); await warte(5000); const p = await seite(); await p.evaluate(() => { EIN.alarme = []; alarmSichern(); if ($('info').open) $('info').close(); }); await p.click('#alarmAuf'); await p.click('text=Testalarm in 1 Minute');
  await p.waitForFunction(() => /kommt um/.test($('testText').textContent), null, {timeout: 30000}); sag(await p.evaluate(() => $('testText').textContent), sh('date +%T')); await bild('8-testalarm'); soll(!meldungen().length, 'noch keine Meldung');
  await dev.close().catch(() => {}); sh('input keyevent 3'); await warte(1500); sh(`am kill ${PKG}`); sh('input keyevent 223'); const m = await aufMeldung(100000); sag('um', sh('date +%T'), m); soll(m.length === 1 && /^Testalarm/.test(m[0].titel) && m[0].kanal === 'maeh-wecker', 'Testalarm läutet'); sh('input keyevent 224'); [dev] = await _android.devices();
});
await schritt('7 Neustart des Handys', async () => {
  await dev.close().catch(() => {}); execSync('adb reboot'); await warte(20000); execSync('adb wait-for-device', {timeout: 120000}); for (let i = 0; i < 60 && sh('getprop sys.boot_completed') !== '1'; i++) await warte(2000); execSync('adb root'); await warte(30000);
  sag(zeitplan(), 'Prozess', sh(`pidof ${PKG}`) || 'keiner'); soll(zeitplan().some(x => /PRUEFEN/.test(x)), 'Zeitplan nach Neustart wieder gestellt');
});
sag('Abstürze:', sh('logcat -d -b crash').split('\n').filter(x => /iswind/.test(x)).slice(0, 15).join('\n') || 'keine');
writeFileSync(out + '/bericht.txt', log.join('\n') + '\n'); process.exit();
