// Prüft die Test-APK im Android-Emulator. Die Test-APK bringt absichtlich eine alte Fassung der Seite mit.
import { _android } from 'playwright';
import { execSync } from 'node:child_process';
import { writeFileSync, mkdirSync } from 'node:fs';
const PKG = 'de.iswind.app', out = process.argv[2]; mkdirSync(out, {recursive: true});
const log = []; const sag = (...a) => { const z = a.map(x => typeof x === 'string' ? x : JSON.stringify(x)).join(' '); console.log(z); log.push(z); };
const sh = c => execSync(`adb shell "${c}"`, {encoding: 'utf8'}).trim();
const warte = ms => new Promise(f => setTimeout(f, ms));
let [dev] = await _android.devices();
sh('settings put global hide_error_dialogs 1'); sh('am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS');
const start = () => sh(`am start -W -n ${PKG}/.MainActivity`);
const seite = async () => { await dev.close().catch(() => {}); [dev] = await _android.devices(); return (await dev.webView({pkg: PKG})).page(); };
const bild = n => dev.screenshot({path: `${out}/${n}.png`});
const netz = an => sh(`cmd connectivity airplane-mode ${an ? 'disable' : 'enable'}`);
const cache = () => { try { return sh(`run-as ${PKG} md5sum files/seite-1/index.html`).split(' ')[0]; } catch { return 'keine'; } };
const lage = p => p.evaluate(() => ({url: location.href, titel: document.title, laenge: document.documentElement.outerHTML.length, sw: !!navigator.serviceWorker?.controller, breite: innerWidth, hoehe: innerHeight, quer: document.documentElement.scrollWidth, fuss: document.querySelector('#fuss')?.innerText?.slice(0, 200), ua: navigator.userAgent, dunkel: matchMedia('(prefers-color-scheme: dark)').matches}));
async function schritt(name, f) { try { sag('##', name); await f(); } catch (e) { sag('FEHLER', name, String(e).slice(0, 400)); process.exitCode = 1; try { await bild('fehler-' + name.replace(/\W+/g, '-')); } catch {} } }
const soll = (b, t) => { sag(b ? 'ok' : 'NICHT OK', t); if (!b) process.exitCode = 1; };

await schritt('1 erster Start ohne Netz', async () => {
  netz(false); await warte(3000); sag(start()); const p = await seite(); await warte(5000); sag(await lage(p)); await bild('1-ohne-netz');
  soll((await p.title()) === 'Is Wind?', 'öffnet ohne Netz'); soll(cache() === 'keine', 'zeigt die mitgelieferte Fassung');
});
await schritt('2 Start mit Netz holt die neue Fassung', async () => {
  sh(`am force-stop ${PKG}`); netz(true); await warte(12000); start(); await warte(15000); const p = await seite();
  sag(await lage(p)); await bild('2-mit-netz');
  const live = execSync('curl -s https://flyyfire.github.io/is-wind/ | md5sum', {encoding: 'utf8'}).split(' ')[0];
  soll(cache() === live, 'gespeicherte Fassung = Internetadresse'); 
  soll(await p.evaluate(async () => { const t = await (await fetch(location.pathname)).text(); return t.includes('id="art"'); }), 'neue Fassung wird angezeigt');
});
await schritt('3 Spot, Zurück-Taste', async () => {
  const p = await seite(); soll(!(await lage(p)).sw, 'kein Service Worker'); await p.fill('.oben input', 'peter'); await warte(500); await p.click('#treffer button'); await warte(7000); await bild('3-spot'); const h = await p.evaluate(() => location.hash);
  sh('input keyevent 4'); await warte(1500); const d = await p.evaluate(() => location.hash); await bild('3-zurueck');
  soll(h && !d, `Zurück schließt den Spot (${h} -> „${d}“)`); soll(sh('dumpsys activity activities').includes('topResumedActivity=ActivityRecord') && /topResumedActivity=.*de\.iswind\.app/.test(sh('dumpsys activity activities')), 'App bleibt dabei offen');
});
await schritt('4 Datei speichern', async () => {
  const p = await seite();
  await p.evaluate(() => { const a = document.createElement('a'); a.download = 'probe1.csv'; a.href = URL.createObjectURL(new Blob(['a;b\n1;ü'], {type: 'text/csv'})); a.click(); URL.revokeObjectURL(a.href); });
  await warte(1500); await bild('4-gespeichert');
  await p.evaluate(() => { const a = document.createElement('a'); a.download = 'probe2.csv'; a.href = 'data:text/csv,x%3By'; a.innerHTML = '<b>x</b>'; document.body.append(a); a.firstChild.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true})); a.remove(); });
  await warte(1500); const l = sh('cat /sdcard/Download/probe1.csv; echo; cat /sdcard/Download/probe2.csv'); sag(l); soll(l.includes('1;ü') && l.includes('x;y'), 'beide Wege speichern');
});
await schritt('4b Tageswerte, Zurück-Taste in Menü und Auswertung', async () => {
  let p = await seite(); sh('rm -f /sdcard/Download/*.csv'); await p.click('#menueAuf'); await warte(1000); await bild('4b-menue'); sh('input keyevent 4'); await warte(1200);
  soll(await p.evaluate(() => document.querySelector('#menue').hidden), 'Zurück schließt das Menü');
  await p.fill('#suche', 'büsum'); await warte(500); await p.click('#treffer button'); await warte(5000);
  await p.click('text=Auswertung mit Formeln und Tageswerten'); await warte(2500); await bild('4b-auswertung');
  await p.click('a[download]'); await warte(2500); await bild('4b-gespeichert'); const l = sh('ls -l /sdcard/Download; head -c 300 /sdcard/Download/*.csv'); sag(l); soll(/tageswerte/.test(l), 'Tageswerte gespeichert');
  sh('input keyevent 4'); await warte(1500); await bild('4b-zurueck'); soll(/topResumedActivity=.*de\.iswind\.app/.test(sh('dumpsys activity activities')), 'App bleibt offen');
  soll(await p.evaluate(() => !document.querySelector('dialog[open]') && location.hash === '#buesum'), 'Zurück schließt nur die Auswertung');
  sh('input keyevent 4'); await warte(1200); soll(await p.evaluate(() => !location.hash), 'noch einmal Zurück schließt den Spot');
  sh('input keyevent 4'); await warte(1500); soll(!/topResumedActivity=.*de\.iswind/.test(sh('dumpsys activity activities')), 'dann verlässt Zurück die App');
  start(); await warte(1000);
});
await schritt('5 äußerer Link', async () => {
  const p = await seite(); await p.evaluate(() => { location.href = 'https://open-meteo.com/'; }); await warte(4000);
  const oben = sh('dumpsys activity activities').match(/topResumedActivity=.*/)?.[0]; sag(oben); soll(!/de\.iswind/.test(oben || 'de.iswind'), 'öffnet außerhalb der App'); 
  start(); await warte(1500); soll((await (await seite()).evaluate(() => location.href)).startsWith('https://flyyfire.github.io/is-wind/'), 'App steht noch auf der Seite');
});
await schritt('6 danach wieder ohne Netz, dunkel, große Schrift', async () => {
  sh(`am force-stop ${PKG}`); netz(false); sh('cmd uimode night yes'); sh('settings put system font_scale 1.3'); await warte(5000); start(); await warte(8000);
  await bild('6-ohne-netz-dunkel-gross');   // vor dem Verbinden: Playwright stellt die Seite sonst auf hell
  const p = await seite(); const l = await lage(p); sag(l); soll(l.quer <= l.breite, 'kein Querscrollen');
  await p.evaluate(() => { oeffne(ALLE[0]); }); await warte(3000); await bild('6-spot'); netz(true);
});
await schritt('7 Symbol', async () => { sh('input keyevent 3'); await warte(1500); sh('input swipe 540 1700 540 300 200'); await warte(2500); await bild('7-startbildschirm'); });
sag('Abstürze:', sh('logcat -d -b crash').slice(0, 1500) || 'keine');
writeFileSync(out + '/bericht.txt', log.join('\n') + '\n');
await dev.close();
process.exit();
