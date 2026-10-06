'use strict';

/**
 * Autostart: MeshUp beim Anmelden am Computer starten – Einstellungen → Allgemein (renderer/autostart.js).
 *
 * Linux: XDG-Autostart, $XDG_CONFIG_HOME/autostart/meshup.desktop (Standard ~/.config). GNOME, KDE, Xfce & Co.
 *   starten beim Anmelden, was dort liegt. Exec zeigt auf die eigene AppImage (APPIMAGE) bzw. im deb-Paket auf
 *   das Programm selbst (/opt/MeshUp/meshup). Wurde die AppImage verschoben, zieht der nächste Start Exec nach.
 *   Nur eine Datei mit X-MeshUp-Autostart=true wird überschrieben oder gelöscht; eine fremde meshup.desktop
 *   bleibt, wie sie ist. Ausgeschaltet über die Arbeitsfläche (Hidden=true, X-GNOME-Autostart-enabled=false)
 *   gilt als aus – Einschalten schreibt die Datei dann neu.
 * Windows: Eintrag unter …\CurrentVersion\Run über app.setLoginItemSettings (mit enabled: true, damit ein im
 *   Task-Manager deaktivierter Eintrag wieder gilt).
 * macOS: Anmeldeobjekt über app.setLoginItemSettings (ab macOS 13 SMAppService – evtl. erst in den
 *   Systemeinstellungen zu erlauben, Zustand „requires-approval“).
 *
 * Standard an: Beim ersten Start (Merker autostartDefault im Store) schaltet MeshUp den Autostart einmal ein,
 * danach gilt nur noch, was eingestellt ist. Ein- oder aus liest immer das System selbst – wer den Eintrag in den
 * Systemeinstellungen entfernt, sieht das hier. Gestartet wird mit --autostart (macOS: wasOpenedAtLogin). Ob dann das
 * Fenster aufgeht, entscheidet erst der Start („Im Infobereich starten“, ebenfalls Standard an, Merker im Store) –
 * Umschalten muss den Eintrag nicht neu schreiben.
 *
 * Nicht verfügbar beim Entwickeln (npm start), in Testläufen (MESHUP_HIDDEN, MESHUP_SCREENSHOT) und unter Linux,
 * wenn APPIMAGE nur geerbt ist. Testhilfe: MESHUP_AUTOSTART_TEST=1 schaltet unter Linux auch ohne Paket frei
 * (Exec = MESHUP_AUTOSTART_EXEC), aber nur mit eigenem, absolutem XDG_CONFIG_HOME.
 */
const fsp = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const { escapeValue, execArg, ownAppImage, DESKTOP_ID } = require('./desktopentry');

/** Kommandozeilen-Schalter, mit dem der Autostart MeshUp aufruft. */
const ARG = '--autostart';
/** Kennzeichen unserer Datei: Nur eine solche wird überschrieben oder gelöscht. */
const MARKER = 'X-MeshUp-Autostart';
/** Merker im Store (flags.json): true = beim Autostart das Fenster öffnen (Standard: nur im Infobereich). */
const SETTING_SHOW = 'autostartShowWindow';
/** Merker im Store: Der Standard (Autostart an) wurde schon einmal gesetzt – danach entscheidet nur noch die Einstellung. */
const SETTING_DEFAULT = 'autostartDefault';

const log = {
  info: (m) => console.log(`[autostart] ${m}`),
  warn: (m) => console.warn(`[autostart] ${m}`),
};

/** Basisordner für Einstellungen nach der XDG-Spezifikation; ein relativer XDG_CONFIG_HOME gilt nicht. */
function configHome(env = process.env) {
  const xdg = env.XDG_CONFIG_HOME;
  if (xdg && path.isAbsolute(xdg)) return xdg;
  return path.join(env.HOME || os.homedir(), '.config');
}

/** Pfad der Autostart-Datei unter [base]. */
function entryFile(base) {
  return path.join(base, 'autostart', `${DESKTOP_ID}.desktop`);
}

/**
 * Wie MeshUp hier beim Anmelden startet: {kind: 'xdg', exec} (Linux), 'login-item' (Windows, macOS) oder
 * kind null mit Grund (reason) – dann gibt es den Schalter nicht.
 */
function plan({ platform = process.platform, env = process.env, execPath = process.execPath, packaged = true } = {}) {
  if (platform === 'linux' && env.MESHUP_AUTOSTART_TEST === '1' && path.isAbsolute(env.XDG_CONFIG_HOME || '') && path.isAbsolute(env.MESHUP_AUTOSTART_EXEC || '')) {
    return { kind: 'xdg', exec: env.MESHUP_AUTOSTART_EXEC };
  }
  if (env.MESHUP_HIDDEN || env.MESHUP_SCREENSHOT) return { kind: null, reason: 'test' };
  if (platform === 'linux') {
    if (ownAppImage(env, execPath)) return { kind: 'xdg', exec: env.APPIMAGE };
    if (!packaged) return { kind: null, reason: 'dev' };
    // Aus einer AppImage ohne gültige APPIMAGE: Der Pfad im Einhängepunkt gilt nur bis zum Beenden.
    if (env.APPDIR && execPath.startsWith(`${env.APPDIR.replace(/\/+$/, '')}/`)) return { kind: null, reason: 'appimage' };
    // deb-Paket – eine geerbte APPIMAGE (Terminal einer anderen AppImage) spielt keine Rolle.
    return { kind: 'xdg', exec: execPath };
  }
  if (platform === 'win32' || platform === 'darwin') return packaged ? { kind: 'login-item' } : { kind: null, reason: 'dev' };
  return { kind: null, reason: 'platform' };
}

/** Inhalt der Autostart-Datei für das Programm [exec]. */
function autostartEntry(exec) {
  return [
    '[Desktop Entry]',
    'Type=Application',
    'Version=1.5',
    'Name=MeshUp',
    'Comment=Linked device for the MeshUp messenger',
    'Comment[de]=Verknüpftes Gerät für den MeshUp-Messenger',
    `Exec=${escapeValue(`${execArg(exec)} ${ARG}`)}`,
    // Verschoben oder gelöscht: kein Startversuch ins Leere, bis MeshUp wieder läuft und nachzieht.
    `TryExec=${escapeValue(exec)}`,
    `Icon=${DESKTOP_ID}`,
    `StartupWMClass=${DESKTOP_ID}`,
    'Terminal=false',
    // Im Hintergrund erscheint kein Fenster – keine Sanduhr, die auf eines wartet.
    'StartupNotify=false',
    'X-GNOME-Autostart-enabled=true',
    `${MARKER}=true`,
    '',
  ].join('\n');
}

/** Stammt der Inhalt einer Autostart-Datei von hier? */
function isOurs(text) {
  return new RegExp(`^${MARKER}=true$`, 'm').test(text);
}

/** Startet die Arbeitsfläche diese Datei? KDE schaltet mit Hidden=true ab, GNOME mit X-GNOME-Autostart-enabled=false. */
function isActive(text) {
  return !/^Hidden=true\s*$/m.test(text) && !/^X-GNOME-Autostart-enabled=false\s*$/m.test(text);
}

async function readText(file) {
  try {
    return await fsp.readFile(file, 'utf8');
  } catch (e) {
    if (e.code === 'ENOENT') return null;
    throw e;
  }
}

/** Erst vollständig schreiben, dann umbenennen – die Arbeitsfläche sieht nie eine halbe Datei. */
async function writeAtomic(file, data) {
  await fsp.mkdir(path.dirname(file), { recursive: true });
  const tmp = `${file}.${process.pid}.tmp`;
  try {
    await fsp.writeFile(tmp, data, { mode: 0o644 });
    await fsp.rename(tmp, file);
  } catch (e) {
    await fsp.rm(tmp, { force: true });
    throw e;
  }
}

/** Linux: Ist der Autostart an? {enabled, foreign} – foreign = Datei nicht von MeshUp (nicht umschaltbar). */
async function xdgState({ base }) {
  const text = await readText(entryFile(base));
  if (text == null) return { enabled: false, foreign: false };
  return { enabled: isActive(text), foreign: !isOurs(text) };
}

/**
 * Linux: Autostart ein- bzw. ausschalten. Ergebnis: 'written', 'unchanged', 'removed', 'absent' oder 'foreign'
 * (fremde Datei, bleibt).
 */
async function xdgSet({ base, exec, enabled }) {
  const file = entryFile(base);
  const current = await readText(file);
  if (current != null && !isOurs(current)) return 'foreign';
  if (!enabled) {
    if (current == null) return 'absent';
    await fsp.rm(file, { force: true });
    return 'removed';
  }
  const content = autostartEntry(exec);
  if (current === content) return 'unchanged';
  await writeAtomic(file, content);
  return 'written';
}

/** Beim Start: Ist der Autostart an, Exec auf das aktuelle Programm bringen (AppImage verschoben, deb ↔ AppImage). */
async function xdgRefresh({ base, exec }) {
  const current = await readText(entryFile(base));
  if (current == null || !isOurs(current) || !isActive(current)) return 'unchanged';
  return xdgSet({ base, exec, enabled: true });
}

/**
 * Beim ersten Start einmal einschalten (Standard an). Der Merker kommt zuerst: Schlägt das Einschalten fehl, wird es
 * nicht bei jedem Start erneut versucht – und wer den Autostart danach ausschaltet, bekommt ihn nie zurück.
 * Ergebnis: true, wenn jetzt eingeschaltet wurde.
 */
async function applyDefault({ store, enable }) {
  if (store.flag(SETTING_DEFAULT)) return false;
  store.setFlag(SETTING_DEFAULT);
  await enable();
  return true;
}

/** Wurde dieser Lauf vom Autostart gestartet? */
function launchedAtLogin({ platform = process.platform, argv = process.argv, loginItem = null } = {}) {
  if (argv.includes(ARG)) return true;
  // macOS ab 13 (SMAppService) gibt keine Argumente mit – dort sagt es das System.
  return platform === 'darwin' && !!loginItem?.()?.wasOpenedAtLogin;
}

/**
 * Einstellung für die Oberfläche bereitstellen (Kanäle „autostart:state“, „autostart:set“, „autostart:background“)
 * und beim Start die Datei nachziehen. Vor dem Laden der Oberfläche aufrufen. canHide(): Kann ein Lauf ohne Fenster
 * wieder geöffnet werden (Symbol im Infobereich, Dock)? Ergebnis: {atLogin, startHidden()}.
 */
function startAutostart({ store, canHide }) {
  const { app, ipcMain } = require('electron');
  const current = plan({ packaged: app.isPackaged });
  const base = configHome();
  const loginOptions = { path: process.execPath, args: [ARG] };
  let queue = Promise.resolve();

  async function systemState() {
    if (current.kind === 'xdg') return xdgState({ base });
    if (current.kind !== 'login-item') return { enabled: false, foreign: false };
    const s = app.getLoginItemSettings(loginOptions);
    // Windows: im Task-Manager deaktiviert = aus, auch wenn der Eintrag noch steht.
    const enabled = process.platform === 'win32' ? !!(s.executableWillLaunchAtLogin ?? s.openAtLogin) : !!s.openAtLogin;
    return { enabled, foreign: false, approval: s.status === 'requires-approval' };
  }

  async function state() {
    if (!current.kind) return { available: false };
    const s = await systemState();
    return { available: true, enabled: s.enabled, foreign: s.foreign, approval: !!s.approval, background: !store.flag(SETTING_SHOW), canHide: !!canHide() };
  }

  async function apply(enabled) {
    if (current.kind === 'xdg') {
      const result = await xdgSet({ base, exec: current.exec, enabled });
      if (result === 'foreign') log.warn(`${entryFile(base)} stammt nicht von MeshUp und bleibt, wie sie ist`);
      else if (result !== 'unchanged' && result !== 'absent') log.info(`${entryFile(base)} ${enabled ? `für ${current.exec} geschrieben` : 'entfernt'}`);
    } else if (current.kind === 'login-item') {
      app.setLoginItemSettings({ ...loginOptions, openAtLogin: !!enabled, enabled: !!enabled });
      log.info(enabled ? 'beim Anmelden an' : 'beim Anmelden aus');
    }
  }

  // Nacheinander: Schnelles Umschalten darf Schreiben und Löschen nicht vermischen.
  const run = (job) => {
    const next = queue.then(job);
    queue = next.catch(() => {});
    return next;
  };

  ipcMain.handle('autostart:state', () => state());
  ipcMain.handle('autostart:set', async (_e, on) => {
    if (!current.kind) return state();
    await run(() => apply(!!on));
    return state();
  });
  ipcMain.handle('autostart:background', async (_e, on) => {
    store.setFlag(SETTING_SHOW, !on);
    return state();
  });
  if (current.kind) {
    run(async () => {
      if (await applyDefault({ store, enable: () => apply(true) })) {
        log.info('Standard: beim Anmelden an');
        return;
      }
      if (current.kind !== 'xdg') return;
      if ((await xdgRefresh({ base, exec: current.exec })) === 'written') log.info(`${entryFile(base)} auf ${current.exec} nachgezogen`);
    }).catch((e) => log.warn(`nicht möglich: ${e.message}`));
  }

  const atLogin = launchedAtLogin({ loginItem: process.platform === 'darwin' ? () => app.getLoginItemSettings() : null });
  if (atLogin) log.info('beim Anmelden gestartet');
  return {
    atLogin,
    /** Fenster beim Start zu lassen? Nur nach dem Autostart, nur wenn gewünscht und nur, wenn es sich wieder öffnen lässt. */
    startHidden: () => atLogin && !store.flag(SETTING_SHOW) && !!canHide(),
  };
}

module.exports = {
  startAutostart,
  plan,
  autostartEntry,
  xdgState,
  xdgSet,
  xdgRefresh,
  applyDefault,
  launchedAtLogin,
  configHome,
  entryFile,
  isActive,
  ARG,
  SETTING_SHOW,
  SETTING_DEFAULT,
};
