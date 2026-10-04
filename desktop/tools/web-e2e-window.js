'use strict';

/**
 * Electron-Hauptprozess für tools/web-e2e.js: MeshUp im Browser als gewöhnliche Webseite – ohne Preload, ohne
 * Node in der Seite, nur über http://127.0.0.1:… geladen – in unsichtbaren Fenstern (wie Tabs eines Browsers:
 * gleiche Sitzung, gleicher Speicher). Gesteuert wird über das DevTools-Protokoll; „open“ auf stdin öffnet ein
 * weiteres Fenster. Downloads landen ohne Dialog in --downloads.
 *
 *   electron tools/web-e2e-window.js --url <Adresse> --dir <Datenordner> --downloads <Ordner> --cdp-port <Port>
 */
const path = require('node:path');
const readline = require('node:readline');
const { app, BrowserWindow, session } = require('electron');

const arg = (name) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : null;
};

app.setPath('userData', path.resolve(arg('dir')));
app.commandLine.appendSwitch('remote-debugging-port', String(arg('cdp-port')));
// Anrufe: Mikrofon und Kamera simuliert Chromium (Testton und Testbild) – nie die echten Geräte.
app.commandLine.appendSwitch('use-fake-device-for-media-stream');
app.commandLine.appendSwitch('use-fake-ui-for-media-stream');
const windows = [];

function open() {
  const win = new BrowserWindow({
    show: false,
    width: 1180,
    height: 780,
    webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true, offscreen: true, backgroundThrottling: false },
  });
  win.loadURL(arg('url'));
  windows.push(win);
  console.log(`WINDOW ${windows.length}`);
}

app.whenReady().then(() => {
  session.defaultSession.on('will-download', (_e, item) => {
    item.setSavePath(path.join(path.resolve(arg('downloads')), item.getFilename()));
    item.once('done', (_ev, state) => console.log(`DOWNLOAD ${state} ${item.getFilename()}`));
  });
  // Mikrofon und Kamera nur die simulierten (siehe oben); Benachrichtigungen ersetzt der Test in der Seite.
  session.defaultSession.setPermissionRequestHandler((_wc, permission, callback) => callback(permission === 'media'));
  open();
  readline.createInterface({ input: process.stdin }).on('line', (line) => {
    if (line.trim() === 'open') open();
    if (line.trim() === 'quit') app.quit();
  });
});

app.on('window-all-closed', () => app.quit());
