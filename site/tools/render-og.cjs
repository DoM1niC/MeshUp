'use strict';
// Rendert die Teilen-Bilder (OpenGraph/Twitter, 1200×630 PNG, höchstens 300 KB) aus tools/og/og.html
// in einem unsichtbaren Electron-Fenster:
//   env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/render-og.cjs
// Ergebnis: site/assets/img/og-de.png und og-en.png. Datenverzeichnis: desktop/build-test/site-og.
//
// Liegen schon Bildschirmfotos unter assets/screens/ (android-chats-dark-<sprache>.webp, sonst -de,
// dazu android-chat-dark-…), zeigt das Bild sie im Handyrahmen; sonst gezeichnete Beispiel-Chats.
// Nach neuen Bildschirmfotos also einmal neu rendern.

const path = require('node:path');
const fs = require('node:fs');
const { execFileSync } = require('node:child_process');
const { app, BrowserWindow, nativeImage } = require('electron');

const SITE = path.resolve(__dirname, '..');
const SCREENS = path.join(SITE, 'assets', 'screens');
const DATA = path.resolve(SITE, '..', 'desktop', 'build-test', 'site-og');
const MAX_BYTES = 300 * 1024;

fs.mkdirSync(DATA, { recursive: true });
app.setPath('userData', DATA);
app.commandLine.appendSwitch('force-device-scale-factor', '1');
app.commandLine.appendSwitch('hide-scrollbars');

function shot(scene, lang) {
  for (const l of lang === 'en' ? ['en', 'de'] : ['de']) {
    for (const theme of ['dark', 'light']) {
      const p = path.join(SCREENS, `android-${scene}-${theme}-${l}.webp`);
      if (fs.existsSync(p)) return `file://${p}`;
    }
  }
  return null;
}

/** PNG verkleinern, falls nötig: erst verlustfrei neu packen, dann Farbpalette (ImageMagick). */
function shrink(file) {
  if (fs.statSync(file).size <= MAX_BYTES) return;
  const steps = [
    ['-strip', '-define', 'png:compression-level=9'],
    ['-strip', '-dither', 'FloydSteinberg', '-colors', '256', '-define', 'png:compression-level=9'],
    ['-strip', '-dither', 'FloydSteinberg', '-colors', '128', '-define', 'png:compression-level=9'],
  ];
  for (const opts of steps) {
    try {
      execFileSync('magick', [file, ...opts, file]);
    } catch (e) {
      console.warn(`ImageMagick nicht verfügbar (${e.message}) – ${path.basename(file)} bleibt so`);
      return;
    }
    if (fs.statSync(file).size <= MAX_BYTES) return;
  }
}

app.whenReady().then(async () => {
  const win = new BrowserWindow({
    show: false,
    width: 1200,
    height: 630,
    useContentSize: true,
    // Offscreen wie bei den E2E-Werkzeugen von MeshUp Desktop: unsichtbar zeichnet Chromium sonst irgendwann nicht mehr.
    webPreferences: { offscreen: true, backgroundThrottling: false },
  });
  try {
    await win.loadFile(path.join(__dirname, 'og', 'og.html'));
    // Über das DevTools-Protokoll: erzwingt ein neues Bild, auch im unsichtbaren Fenster.
    const dbg = win.webContents.debugger;
    dbg.attach('1.3');
    await dbg.sendCommand('Emulation.setDeviceMetricsOverride', { width: 1200, height: 630, deviceScaleFactor: 1, mobile: false });
    for (const lang of ['de', 'en']) {
      const shots = { front: shot('chats', lang), back: shot('chat', lang) };
      await win.webContents.executeJavaScript(
        `window.render(${JSON.stringify(lang)}, ${JSON.stringify(shots)}); Promise.all([document.fonts.ready, ...[...document.images].map((i) => i.decode().catch(() => {}))]).then(() => true)`,
      );
      await new Promise((r) => setTimeout(r, 700));
      const { data } = await dbg.sendCommand('Page.captureScreenshot', { format: 'png', clip: { x: 0, y: 0, width: 1200, height: 630, scale: 1 } });
      const image = nativeImage.createFromBuffer(Buffer.from(data, 'base64'));
      const size = image.getSize();
      if (size.width !== 1200 || size.height !== 630) throw new Error(`falsche Größe ${size.width}×${size.height}`);
      const out = path.join(SITE, 'assets', 'img', `og-${lang}.png`);
      fs.writeFileSync(out, image.toPNG());
      shrink(out);
      const kb = Math.round(fs.statSync(out).size / 1024);
      console.log(`geschrieben: ${path.relative(process.cwd(), out)} (${size.width}×${size.height}, ${kb} KB, ${shots.front ? 'mit Bildschirmfoto' : 'gezeichnete Chats'})`);
    }
  } catch (e) {
    console.error('Fehler:', e.message);
    process.exitCode = 1;
  }
  win.destroy();
  app.quit();
});
