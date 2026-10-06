'use strict';

/**
 * Ende-zu-Ende-Test für den Eintrag im App-Menü und den Autostart unter Linux (src/main/desktopentry.js,
 * src/main/autostart.js). Startet MeshUp
 * unsichtbar wie aus einer AppImage: APPIMAGE zeigt auf eine Attrappe mit Leerzeichen und Sonderzeichen
 * im Pfad, XDG_DATA_HOME auf einen Ordner im Testordner – nie ~/.local/share (dafür die Testhilfe
 * MESHUP_DESKTOP_INTEGRATION=1, die ohne eigenes XDG_DATA_HOME nichts tut). Geprüft wird: meshup.desktop
 * (Inhalt, Rechte, desktop-file-validate, falls installiert), die Symbole in allen Größen und als SVG, der
 * Schalter „Im App-Menü anzeigen“ in Einstellungen → Allgemein (aus → Eintrag und Symbole weg, an → wieder da), dass ein
 * zweiter Start nichts neu schreibt, MESHUP_NO_DESKTOP_INTEGRATION=1 aufräumt und ein Lauf mit nur
 * geerbter APPIMAGE (etwa aus dem Terminal einer anderen AppImage) gar nichts anlegt. Dazu „Beim Anmelden starten“
 * und „Im Infobereich starten“: autostart/meshup.desktop in einem XDG_CONFIG_HOME im Testordner (Testhilfe
 * MESHUP_AUTOSTART_TEST=1) – beim ersten Start von selbst an, aus bleibt aus –, Merker im Store, ein Start mit --autostart.
 *
 *   node tools/desktopentry-e2e.js [--dir <Ordner>] [--port 47625] [--debug-port 9483] [--keep] [--shots <Ordner>]
 *
 * --shots legt ein Bildschirmfoto der Einstellungen mit den Schaltern ab (hell und dunkel).
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { desktopEntry, iconStamp, locations } = require('../src/main/desktopentry');
const { autostartEntry, entryFile } = require('../src/main/autostart');

const ROOT = path.join(__dirname, '..');
const ICON = path.join(ROOT, 'src', 'assets', 'icon.png');
const ICON_SVG = path.join(ROOT, 'src', 'web', 'icons', 'icon.svg');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

async function waitFor(what, fn, timeout = 10000, interval = 50) {
  const until = Date.now() + timeout;
  let last;
  for (;;) {
    try {
      last = await fn();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    if (Date.now() > until) throw new Error(`Zeitüberschreitung: ${what}${last instanceof Error ? ` (${last.message})` : ''}`);
    await sleep(interval);
  }
}

/** Seite der Oberfläche über das DevTools-Protokoll. */
class Page {
  static async open(port) {
    const target = await waitFor(
      'Seite der Oberfläche',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && /index\.html$/.test(t.url)),
      30000,
      250,
    );
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    return new Page(ws);
  }

  constructor(ws) {
    this.ws = ws;
    this.next = 1;
    this.pending = new Map();
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      const p = this.pending.get(m.id);
      if (!p) return;
      this.pending.delete(m.id);
      if (m.error) p.reject(new Error(m.error.message));
      else p.resolve(m.result);
    };
  }

  send(method, params = {}) {
    const id = this.next++;
    this.ws.send(JSON.stringify({ id, method, params }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  async eval(expression) {
    const r = await this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  }

  async shot(dir, name, dark = false) {
    if (!dir) return;
    // Ohne verbundenes Handy läge sonst der Ladebildschirm über allem.
    await this.eval("document.getElementById('boot')?.remove()");
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 400 : 250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }

  close() {
    this.ws.close();
  }
}

/** Breite und Höhe aus dem IHDR eines PNG. */
function pngSize(file) {
  const b = fs.readFileSync(file);
  return b.subarray(1, 4).toString() === 'PNG' ? [b.readUInt32BE(16), b.readUInt32BE(20)] : null;
}

/** Einstellungen → Allgemein öffnen und den Schalter auslesen: {checked, label, role} oder null, wenn er fehlt. */
const MENU_ITEM = `(async () => {
  showSection('settings');
  openSettingsPage('general');
  await new Promise((r) => setTimeout(r, 100));
  const input = document.querySelector('#sidebar .desktop-entry-setting input');
  return input ? { checked: String(input.checked), label: input.closest('.set-row').querySelector('.set-title').textContent, role: input.getAttribute('role') } : null;
})()`;

/** Einstellungen → Allgemein: beide Autostart-Schalter, dazu ob „Allgemein“ in der Liste steht. */
const AUTOSTART_ITEMS = `(async () => {
  showSection('settings');
  openSettingsPage(null);
  await new Promise((r) => setTimeout(r, 50));
  const listed = [...document.querySelectorAll('#sidebar .set-row .set-title')].some((e) => e.textContent === 'Allgemein');
  openSettingsPage('general');
  await new Promise((r) => setTimeout(r, 100));
  const read = (cls) => {
    const input = document.querySelector('#sidebar .' + cls + ' input');
    return input ? { checked: input.checked, disabled: input.disabled, label: input.closest('.set-row').querySelector('.set-title').textContent } : null;
  };
  return { listed, autostart: read('autostart-setting'), background: read('autostart-background-setting') };
})()`;

async function main() {
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'meshup-desktopentry-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47625));
  const debugPort = Number(arg('debug-port', 9483));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const share = path.join(dir, 'share');
  const config = path.join(dir, 'config');
  const autostartFile = entryFile(config);
  const data = path.join(dir, 'data');
  const loc = locations(share);
  // Attrappe der AppImage mit allem, was beim Escaping schiefgehen kann.
  const appImage = path.join(dir, 'Mesh Up "Test" $HOME', 'MeshUp `x` \\ (1).AppImage');
  fs.mkdirSync(path.dirname(appImage), { recursive: true });
  fs.writeFileSync(appImage, '#!/bin/sh\n', { mode: 0o755 });
  // Gekoppelt (ohne verbundenes Handy), damit die Hauptansicht mit den Einstellungen erscheint.
  fs.mkdirSync(data, { recursive: true });
  fs.writeFileSync(path.join(data, 'phone.json'), JSON.stringify({ key: 'ab'.repeat(32), name: 'Testhandy', pairedAt: Date.now(), lastSeen: Date.now() }));

  let runs = 0;
  let child = null;
  let page = null;
  /** MeshUp unsichtbar starten; extra ergänzt bzw. löscht (undefined) Variablen. */
  async function launch(extra, args = []) {
    const env = { ...process.env };
    delete env.ELECTRON_RUN_AS_NODE;
    delete env.APPDIR; // aus einer AppImage (etwa VSCodium) geerbt – hier ohne Bedeutung
    Object.assign(env, {
      MESHUP_HIDDEN: '1',
      MESHUP_NO_TRAY: '1',
      MESHUP_NO_UPDATE: '1',
      MESHUP_DATA_DIR: data,
      MESHUP_PORT: String(port),
      XDG_DATA_HOME: share,
      APPIMAGE: appImage,
      MESHUP_DESKTOP_INTEGRATION: '1',
      XDG_CONFIG_HOME: config,
      MESHUP_AUTOSTART_TEST: '1',
      MESHUP_AUTOSTART_EXEC: appImage,
      ...extra,
    });
    for (const [k, v] of Object.entries(extra)) if (v === undefined) delete env[k];
    const logFile = path.join(dir, `electron-${++runs}.log`);
    const log = fs.createWriteStream(logFile);
    child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de', ...args], { env, stdio: ['ignore', 'pipe', 'pipe'] });
    child.stdout.pipe(log);
    child.stderr.pipe(log);
    const exited = new Promise((resolve) => child.once('exit', resolve));
    page = await Page.open(debugPort);
    await waitFor('Oberfläche geladen', () => page.eval("document.readyState === 'complete' && !!window.meshupDesktopEntry"), 15000);
    const stop = async () => {
      page?.close();
      page = null;
      child.kill();
      await Promise.race([exited, sleep(5000)]);
      child = null;
      return fs.readFileSync(logFile, 'utf8');
    };
    return { stop };
  }
  const files = () => [loc.desktop, ...loc.pngs.map((p) => p.file), loc.svg];
  const present = () => files().filter((f) => fs.existsSync(f)).length;

  try {
    // 1. Erster Start: Eintrag und Symbole entstehen.
    let run = await launch({});
    await waitFor('meshup.desktop angelegt', () => fs.existsSync(loc.desktop));
    const text = fs.readFileSync(loc.desktop, 'utf8');
    const expected = desktopEntry({ appImage, iconStamp: iconStamp(fs.readFileSync(ICON), fs.readFileSync(ICON_SVG)) });
    check('meshup.desktop mit Pfad der AppImage (Leerzeichen, Anführungszeichen, $, `, \\)', text === expected, text.split('\n').find((l) => l.startsWith('Exec=')));
    check('Datei lesbar, nicht ausführbar (0644)', (fs.statSync(loc.desktop).mode & 0o777) === 0o644);
    check('Fenster-ID: StartupWMClass=meshup, Icon=meshup', /^StartupWMClass=meshup$/m.test(text) && /^Icon=meshup$/m.test(text));
    const sizes = loc.pngs.map(({ size, file }) => ({ size, actual: fs.existsSync(file) ? pngSize(file) : null }));
    check('Symbole 48, 64, 128, 256, 512 in passender Größe', sizes.every((s) => s.actual?.[0] === s.size && s.actual?.[1] === s.size), JSON.stringify(sizes.map((s) => s.actual)));
    check('512er unverändert aus icon.png', fs.readFileSync(loc.pngs.at(-1).file).equals(fs.readFileSync(ICON)));
    check('Skalierbares Symbol (SVG)', fs.existsSync(loc.svg) && fs.readFileSync(loc.svg).equals(fs.readFileSync(ICON_SVG)));
    let validate = null;
    try {
      validate = execFileSync('desktop-file-validate', [loc.desktop], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
    } catch (e) {
      validate = e.code === 'ENOENT' ? null : String(e.stdout || e.message).trim();
    }
    if (validate === null) console.log('– desktop-file-validate nicht installiert, übersprungen');
    else check('desktop-file-validate ohne Beanstandung', validate === '', validate);
    const st = await page.eval('window.meshupDesktopEntry.state()');
    check('Oberfläche: Schalter verfügbar und an', st.available === true && st.enabled === true, JSON.stringify(st));

    // 2. Schalter in den Einstellungen: aus → Eintrag und Symbole weg.
    await waitFor('Seitenleiste', () => page.eval("!!document.getElementById('sidebar')"));
    let item = await page.eval(MENU_ITEM);
    check('Einstellungen: „Im App-Menü anzeigen“ an', item?.label === 'Im App-Menü anzeigen' && item.checked === 'true' && item.role === 'switch', JSON.stringify(item));
    await page.shot(shots, 'app-menue-schalter');
    await page.shot(shots, 'app-menue-schalter', true);
    await page.eval("document.querySelector('#sidebar .desktop-entry-setting input').click()");
    await waitFor('Eintrag entfernt', () => present() === 0);
    check('Ausgeschaltet: Eintrag und alle Symbole entfernt', present() === 0);
    check('Hinweis nach dem Ausschalten', (await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent"))) === 'MeshUp wurde aus dem App-Menü entfernt');
    check('Einstellung gemerkt', JSON.parse(fs.readFileSync(path.join(data, 'flags.json'), 'utf8')).noDesktopEntry === true);

    // 3. … und wieder an.
    item = await page.eval(MENU_ITEM);
    check('Einstellungen: Schalter jetzt aus', item?.checked === 'false', JSON.stringify(item));
    await page.eval("document.querySelector('#sidebar .desktop-entry-setting input').click()");
    await waitFor('Eintrag wieder da', () => present() === files().length);
    check('Eingeschaltet: Eintrag und Symbole wieder da', fs.readFileSync(loc.desktop, 'utf8') === expected);
    const mtime = fs.statSync(loc.desktop).mtimeMs;

    // 3a. Autostart: Schalter in Einstellungen → Allgemein, Datei in XDG_CONFIG_HOME/autostart.
    let auto = await page.eval(AUTOSTART_ITEMS);
    check('Einstellungen: „Allgemein“ in der Liste', auto.listed === true, JSON.stringify(auto));
    // Standard an: Der erste Start hat den Autostart schon eingeschaltet.
    check('Standard: autostart/meshup.desktop schon beim ersten Start, mit --autostart', fs.existsSync(autostartFile) && fs.readFileSync(autostartFile, 'utf8') === autostartEntry(appImage), fs.existsSync(autostartFile) ? fs.readFileSync(autostartFile, 'utf8').split('\n').find((l) => l.startsWith('Exec=')) : 'fehlt');
    check('Standard gemerkt', JSON.parse(fs.readFileSync(path.join(data, 'flags.json'), 'utf8')).autostartDefault === true);
    // Ohne Symbol im Infobereich (MESHUP_NO_TRAY) ginge ein Fenster, das zu bleibt, nie wieder auf.
    check('Autostart an, „Im Infobereich starten“ ohne Infobereich gesperrt', auto.autostart?.label === 'Beim Anmelden starten' && auto.autostart.checked === true && auto.background?.label === 'Im Infobereich starten' && auto.background.disabled === true && auto.background.checked === false, JSON.stringify(auto));
    await page.shot(shots, 'allgemein-autostart');
    await page.shot(shots, 'allgemein-autostart', true);
    check('Merker „Im Hintergrund“: per Kanal umschaltbar', (await page.eval('window.meshupAutostart.setBackground(false)')).background === false && JSON.parse(fs.readFileSync(path.join(data, 'flags.json'), 'utf8')).autostartShowWindow === true);
    await page.eval('window.meshupAutostart.setBackground(true)');
    await page.eval(AUTOSTART_ITEMS);
    await page.eval("document.querySelector('#sidebar .autostart-setting input').click()");
    await waitFor('Autostart-Datei entfernt', () => !fs.existsSync(autostartFile));
    check('Ausgeschaltet: Autostart-Datei entfernt', !fs.existsSync(autostartFile));
    check('Hinweis nach dem Ausschalten', (await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent === 'MeshUp startet nicht mehr beim Anmelden' && 'ok'"))) === 'ok');
    auto = await page.eval(AUTOSTART_ITEMS);
    check('Einstellungen: Autostart jetzt aus', auto.autostart?.checked === false, JSON.stringify(auto));

    let log = await run.stop();
    check('Protokoll nennt Anlegen und Entfernen', /\[app-menu\] .*meshup\.desktop für .* geschrieben/.test(log) && /\[app-menu\] .*entfernt \(abgeschaltet\)/.test(log));
    check('Protokoll nennt den Standard (Autostart an)', /\[autostart\] Standard: beim Anmelden an/.test(log), log.match(/\[autostart\].*/g)?.join(' | ') || '');

    // 3b. Neustart: Der Standard gilt nur einmal – aus bleibt aus. Dann wieder an.
    run = await launch({});
    await sleep(1500);
    check('Neustart: ausgeschalteter Autostart bleibt aus', !fs.existsSync(autostartFile));
    auto = await page.eval(AUTOSTART_ITEMS);
    await page.eval("document.querySelector('#sidebar .autostart-setting input').click()");
    await waitFor('Autostart-Datei wieder da', () => fs.existsSync(autostartFile));
    check('Eingeschaltet: Autostart-Datei wieder da', fs.readFileSync(autostartFile, 'utf8') === autostartEntry(appImage));
    check('Hinweis nach dem Einschalten', (await waitFor('Hinweis', () => page.eval("document.getElementById('toast')?.textContent === 'MeshUp startet jetzt beim Anmelden' && 'ok'"))) === 'ok');
    await run.stop();

    // 4. Zweiter Start – wie vom Autostart: nichts neu schreiben.
    const autoMtime = fs.statSync(autostartFile).mtimeMs;
    run = await launch({}, ['--autostart']);
    await sleep(1500);
    log = await run.stop();
    check('Zweiter Start schreibt nichts neu', fs.statSync(loc.desktop).mtimeMs === mtime && !/\[app-menu\]/.test(log), log.match(/\[app-menu\].*/g)?.join(' | ') || '');
    check('Start mit --autostart erkannt, Autostart-Datei unverändert', /\[autostart\] beim Anmelden gestartet/.test(log) && fs.statSync(autostartFile).mtimeMs === autoMtime, log.match(/\[autostart\].*/g)?.join(' | ') || '');

    // 4a. AppImage verschoben: Der nächste Start zieht Exec nach.
    const moved = path.join(dir, 'Verschoben', 'MeshUp.AppImage');
    fs.mkdirSync(path.dirname(moved), { recursive: true });
    fs.copyFileSync(appImage, moved);
    run = await launch({ MESHUP_AUTOSTART_EXEC: moved });
    await waitFor('Autostart nachgezogen', () => fs.readFileSync(autostartFile, 'utf8') === autostartEntry(moved));
    log = await run.stop();
    check('Verschobene AppImage: Autostart zeigt auf den neuen Pfad', fs.readFileSync(autostartFile, 'utf8') === autostartEntry(moved) && /\[autostart\] .*nachgezogen/.test(log));

    // 5. MESHUP_NO_DESKTOP_INTEGRATION=1: aufräumen, kein Schalter.
    run = await launch({ MESHUP_NO_DESKTOP_INTEGRATION: '1' });
    await waitFor('aufgeräumt', () => present() === 0);
    check('MESHUP_NO_DESKTOP_INTEGRATION=1 entfernt Eintrag und Symbole', present() === 0);
    const off = await page.eval('window.meshupDesktopEntry.state()');
    check('… und die Oberfläche zeigt keinen Schalter', off.available === false, JSON.stringify(off));
    await waitFor('Seitenleiste', () => page.eval("!!document.getElementById('sidebar')"));
    check('Einstellungen ohne Schalter', (await page.eval(MENU_ITEM)) === null);
    await run.stop();

    // 6. Nur geerbte APPIMAGE (aus einer fremden AppImage gestartet), ohne Testhilfe: nichts anlegen.
    run = await launch({ MESHUP_DESKTOP_INTEGRATION: undefined, APPDIR: '/tmp/.mount_Fremd' });
    await sleep(1500);
    const foreign = await page.eval('window.meshupDesktopEntry.state()');
    await run.stop();
    check('Geerbte APPIMAGE: nichts angelegt, kein Schalter', present() === 0 && foreign.available === false, JSON.stringify(foreign));
  } catch (e) {
    check('Ablauf ohne Ausnahme', false, e.message);
  } finally {
    page?.close();
    child?.kill();
    await sleep(500);
    if (!arg('dir', null) && !process.argv.includes('--keep')) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} Prüfungen bestanden`);
  process.exitCode = failed ? 1 : 0;
}

main();
