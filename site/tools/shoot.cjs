'use strict';
// Bildschirmfotos der Landingpage zur Sichtprüfung – unsichtbares Electron-Fenster (offscreen),
// eigenes Datenverzeichnis unter desktop/build-test/site-check:
//
//   node site/server.js &                      # oder SITE_ROOT=<kopie> PORT=18096 node site/server.js
//   env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/shoot.cjs \
//       --url http://127.0.0.1:8095 --out /pfad/zum/ordner
//
// Je Sprache (de, en), Breite (1440, 390) und Design (hell, dunkel): oberer Bildschirm und ganze
// Seite (beides über das DevTools-Protokoll). Dazu Rechtstexte und 404. Prüft nebenbei: waagrechtes
// Überlaufen, Konsolenfehler (z. B. CSP-Verstöße), fehlgeschlagene Anfragen, den Design-Schalter.
// Exit 1, wenn eine Prüfung anschlägt.

const path = require('node:path');
const fs = require('node:fs');
const { app, BrowserWindow, session } = require('electron');

const args = process.argv.slice(2);
const opt = (name, def) => {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : def;
};
const BASE = opt('url', 'http://127.0.0.1:8095').replace(/\/$/, '');
const OUT = path.resolve(opt('out', path.join(__dirname, '..', '..', 'desktop', 'build-test', 'site-shots')));
const DATA = path.resolve(__dirname, '..', '..', 'desktop', 'build-test', 'site-check');

fs.mkdirSync(OUT, { recursive: true });
fs.mkdirSync(DATA, { recursive: true });
app.setPath('userData', DATA);
app.commandLine.appendSwitch('hide-scrollbars');
app.commandLine.appendSwitch('force-device-scale-factor', '1');

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** Sichtbarer Ausschnitt als PNG (über das DevTools-Protokoll – capturePage hängt im Offscreen-Fenster). */
async function capture(dbg, width, height) {
  const { data } = await dbg.sendCommand('Page.captureScreenshot', { format: 'png', clip: { x: 0, y: 0, width, height, scale: 1 } });
  return Buffer.from(data, 'base64');
}
const problems = [];

const OVERFLOW_JS = `(() => {
  const vw = document.documentElement.clientWidth;
  // Abgeschnitten bzw. in einem Scroll-Bereich (Galerie), der selbst in die Seite passt: kein Überlauf.
  const clipped = (el) => {
    for (let p = el.parentElement; p && p !== document.body; p = p.parentElement) {
      const o = getComputedStyle(p).overflowX;
      if (o !== 'visible' && p.getBoundingClientRect().right <= vw + 1) return true;
    }
    return false;
  };
  const bad = [];
  for (const el of document.querySelectorAll('body *')) {
    const r = el.getBoundingClientRect();
    if (r.width === 0 || r.right <= vw + 1) continue;
    if (clipped(el)) continue;
    bad.push((el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + (el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\\s+/).join('.') : '')) + ' → ' + Math.round(r.right) + 'px');
  }
  return { vw, scrollWidth: document.documentElement.scrollWidth, bad: bad.slice(0, 8) };
})()`;

async function shoot(win, dbg, { url, name, width, theme, mobile }) {
  await dbg.sendCommand('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: theme }] });
  await dbg.sendCommand('Emulation.setDeviceMetricsOverride', { width, height: mobile ? 844 : 900, deviceScaleFactor: 1, mobile });
  console.log(`… ${name}`);
  await win.loadURL(url);
  await win.webContents.executeJavaScript('document.fonts.ready.then(() => true)');
  await sleep(500);

  fs.writeFileSync(path.join(OUT, `${name}-top.png`), await capture(dbg, width, mobile ? 844 : 900));

  const of = await win.webContents.executeJavaScript(OVERFLOW_JS);
  if (of.bad.length || of.scrollWidth > of.vw) problems.push(`${name}: waagrechter Überlauf (scrollWidth ${of.scrollWidth} > ${of.vw}): ${of.bad.join(', ')}`);

  const height = await win.webContents.executeJavaScript('Math.ceil(document.documentElement.scrollHeight)');
  await dbg.sendCommand('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile });
  await win.webContents.executeJavaScript(
    'Promise.all([...document.images].map((i) => i.complete ? 0 : new Promise((r) => { i.onload = i.onerror = r; setTimeout(r, 3000); })))',
  );
  await sleep(600);
  // Chromium wiederholt den Seitenanfang in Bildern über ~16 000 px – hohe Seiten in Teilen.
  const SEGMENT = 8000;
  if (height <= 15000) {
    fs.writeFileSync(path.join(OUT, `${name}-full.png`), await capture(dbg, width, height));
  } else {
    for (let y = 0, i = 1; y < height; y += SEGMENT, i++) {
      const h = Math.min(SEGMENT, height - y);
      const { data } = await dbg.sendCommand('Page.captureScreenshot', { format: 'png', clip: { x: 0, y, width, height: h, scale: 1 } });
      fs.writeFileSync(path.join(OUT, `${name}-full-${i}.png`), Buffer.from(data, 'base64'));
    }
  }
  return { height };
}

app.whenReady().then(async () => {
  const ses = session.fromPartition('site-check');
  const failed = [];
  ses.webRequest.onCompleted((d) => {
    if (d.statusCode >= 400 && !/\/web\/?$/.test(d.url) && !d.url.includes('/gibt-es-nicht')) failed.push(`${d.statusCode} ${d.url}`);
  });
  ses.webRequest.onErrorOccurred((d) => {
    if (!/ERR_ABORTED/.test(d.error)) failed.push(`${d.error} ${d.url}`);
  });

  const win = new BrowserWindow({
    show: false,
    width: 1440,
    height: 900,
    webPreferences: { offscreen: true, backgroundThrottling: false, session: ses },
  });
  const consoleLines = [];
  win.webContents.on('console-message', (e) => {
    const level = e.level ?? e.params?.level;
    const message = e.message ?? e.params?.message ?? '';
    if (level === 'error' || level === 'warning' || level === 3 || level === 2) consoleLines.push(`${win.webContents.getURL()}: ${message}`);
  });
  // Erst eine Seite laden: Befehle an ein noch leeres webContents bleiben sonst unbeantwortet.
  await win.loadURL('about:blank');
  const dbg = win.webContents.debugger;
  dbg.attach('1.3');

  const pages = [
    { path: '/', name: 'de' },
    { path: '/en/', name: 'en' },
  ];
  try {
    for (const p of pages) {
      for (const width of [1440, 390]) {
        for (const theme of ['light', 'dark']) {
          const name = `${p.name}-${width}-${theme === 'light' ? 'hell' : 'dunkel'}`;
          const r = await shoot(win, dbg, { url: BASE + p.path, name, width, theme, mobile: width < 600 });
          console.log(`${name}: ${r.height}px hoch`);
        }
      }
    }
    for (const [p, name, width, theme] of [
      ['/impressum.html', 'impressum-1440-hell', 1440, 'light'],
      ['/datenschutz.html', 'datenschutz-390-dunkel', 390, 'dark'],
      ['/en/privacy.html', 'privacy-1440-dunkel', 1440, 'dark'],
      ['/gibt-es-nicht', '404-390-hell', 390, 'light'],
    ]) {
      await shoot(win, dbg, { url: BASE + p, name, width, theme, mobile: width < 600 });
      console.log(`${name}: ok`);
    }

    // Design-Schalter: im hellen System auf dunkel schalten, Bilder folgen, Wahl wird gemerkt.
    await dbg.sendCommand('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    await dbg.sendCommand('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
    await win.loadURL(`${BASE}/`);
    const toggle = await win.webContents.executeJavaScript(`(async () => {
      const btn = document.getElementById('theme-toggle');
      const before = { hidden: btn.hidden, label: btn.getAttribute('aria-label'), bg: getComputedStyle(document.body).backgroundColor };
      btn.click();
      await new Promise((r) => setTimeout(r, 300));
      const src = document.querySelector('source[data-scheme="dark"]');
      const after = { theme: document.documentElement.dataset.theme, media: src && src.media, img: src && src.parentElement.querySelector('img').currentSrc, label: btn.getAttribute('aria-label'), bg: getComputedStyle(document.body).backgroundColor, stored: localStorage.getItem('meshup-theme') };
      btn.click();
      await new Promise((r) => setTimeout(r, 300));
      const back = { theme: document.documentElement.dataset.theme || null, media: src && src.media, stored: localStorage.getItem('meshup-theme') };
      return { before, after, back };
    })()`);
    console.log('Design-Schalter:', JSON.stringify(toggle));
    if (toggle.before.hidden) problems.push('Design-Schalter bleibt mit JS versteckt');
    if (toggle.after.theme !== 'dark' || toggle.after.media !== 'all' || toggle.after.stored !== 'dark') problems.push('Design-Schalter: dunkel greift nicht');
    if (toggle.after.img && !toggle.after.img.includes('-dark-')) problems.push(`Design-Schalter: Bild bleibt hell (${toggle.after.img})`);
    if (toggle.back.theme !== null || toggle.back.stored !== null) problems.push('Design-Schalter: zurück auf System klappt nicht');
    // Zustand nach erneutem Umschalten auf dunkel festhalten
    await win.webContents.executeJavaScript("document.getElementById('theme-toggle').click()");
    await sleep(800);
    fs.writeFileSync(path.join(OUT, 'de-1440-hell-schalter-dunkel-top.png'), await capture(dbg, 1440, 900));
    await win.webContents.executeJavaScript("localStorage.clear()");
  } catch (e) {
    problems.push(`Abbruch: ${e.stack || e.message}`);
  }

  // Die absichtlich aufgerufene 404-Seite meldet ihren Status selbst in der Konsole.
  for (const line of consoleLines) {
    if (line.includes('/gibt-es-nicht') || line.includes('Electron Security Warning')) continue;
    problems.push(`Konsole: ${line}`);
  }
  for (const f of failed) problems.push(`Anfrage fehlgeschlagen: ${f}`);
  console.log(`Bildschirmfotos in ${OUT}`);
  if (problems.length) {
    console.log('Auffälligkeiten:');
    for (const p of problems) console.log(`  - ${p}`);
    process.exitCode = 1;
  } else {
    console.log('Keine Auffälligkeiten (Überlauf, Konsole, Anfragen, Design-Schalter).');
  }
  win.destroy();
  app.quit();
});
