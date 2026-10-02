'use strict';

/**
 * Automatische Updates aus dem Nightly-Release. Dort liegen neben den Installationspaketen
 * latest-linux.yml (AppImage) und latest.yml (Windows-Installer); daraus liest electron-updater
 * Version, Dateiname und SHA-512. Geprüft wird kurz nach dem Start, danach alle vier Stunden (nach
 * einem Fehler schon nach einer halben Stunde, nach dem Aufwachen gleich). Ein neues Update lädt
 * im Hintergrund und wird per „Neu starten“ oder beim nächsten Beenden installiert.
 *
 * Aktiv nur in der AppImage und im Windows-Installer (NSIS) – nicht beim Entwickeln (npm start),
 * nicht im deb-Paket oder in entpackten Builds und nicht mit MESHUP_NO_UPDATE=1.
 * MESHUP_UPDATE_URL ersetzt die Adresse, z. B. für Tests mit einem lokalen Server.
 *
 * Zustand für die Oberfläche (renderer/update.js), Kanal „update:state“:
 *   { enabled, reason, version, status: idle|downloading|ready|failed, next, percent, error }
 */

const { spawn } = require('node:child_process');

const FEED_URL = 'https://git.3dns.eu/dom1nic/meshup/releases/download/nightly';
const FIRST_CHECK = 10 * 1000;
const INTERVAL = 4 * 60 * 60 * 1000;
const RETRY = 30 * 60 * 1000;
// Neustart der AppImage (siehe install): $1 = PID dieses Prozesses, dahinter das neue Programm.
const RESTART_SCRIPT = [
  'pid=$1; shift',
  'for fd in /proc/$$/fd/*; do fd=${fd##*/}; [ "$fd" -gt 2 ] && eval "exec $fd>&-"; done 2>/dev/null',
  'while kill -0 "$pid" 2>/dev/null; do sleep 0.2; done',
  'exec "$@"',
].join('\n');

/**
 * Welcher Updater zu dieser Installation passt – oder warum keiner (reason). Als AppImage gilt
 * MeshUp nur, wenn das laufende Programm in APPDIR liegt: APPIMAGE und APPDIR erben auch Programme,
 * die aus einer anderen AppImage heraus gestartet werden (etwa aus dem Terminal von VSCodium) –
 * electron-updater ersetzte sonst diese fremde Datei.
 */
function updaterKind({ platform = process.platform, env = process.env, execPath = process.execPath, packaged }) {
  if (env.MESHUP_NO_UPDATE && env.MESHUP_NO_UPDATE !== '0') return { kind: null, reason: 'off' };
  if (!packaged) return { kind: null, reason: 'dev' };
  if (platform === 'win32') return { kind: 'nsis', reason: null };
  if (platform === 'linux' && env.APPIMAGE && env.APPDIR && execPath.startsWith(`${env.APPDIR.replace(/\/+$/, '')}/`)) {
    return { kind: 'appimage', reason: null };
  }
  return { kind: null, reason: 'unsupported' };
}

/**
 * Bezugsquelle für electron-updater. Gitea beantwortet nur einfache Range-Anfragen; mehrere
 * Bereiche in einer Anfrage lehnt es mit HTTP 400 ab. Ohne useMultipleRangeRequest: false fiele
 * der differenzielle Download deshalb immer auf den vollständigen zurück.
 */
function feedOptions(env = process.env) {
  return { provider: 'generic', url: env.MESHUP_UPDATE_URL || FEED_URL, useMultipleRangeRequest: false };
}

/** Kurzer Fehlercode für die Oberfläche; Einzelheiten stehen im Log. */
function errorCode(e) {
  const code = String(e?.code || '');
  const message = String(e?.message || e || '');
  // 404: z. B. während das Release neu entsteht; der volle Download meldet sie nur im Text
  if (code === 'ERR_UPDATER_CHANNEL_FILE_NOT_FOUND' || e?.statusCode === 404 || /, status 404:/.test(message)) return 'NO_FEED';
  if (code === 'ERR_CHECKSUM_MISMATCH' || /sha512 checksum mismatch/i.test(message)) return 'CORRUPT';
  if (/^E(NOTFOUND|CONNREFUSED|CONNRESET|TIMEDOUT|AI_AGAIN|NETUNREACH|HOSTUNREACH)$/.test(code) || /net::ERR_/.test(message)) {
    return 'OFFLINE';
  }
  return 'FAILED';
}

const log = {
  info: (m) => console.log(`[update] ${m}`),
  warn: (m) => console.warn(`[update] ${m}`),
  error: (m) => console.error(`[update] ${m}`),
};

/**
 * Richtet die Update-Prüfung ein und meldet den Zustand ans Fenster. Vor dem Laden der Oberfläche
 * aufrufen, damit die IPC-Kanäle stehen. getWindow liefert das aktuelle Hauptfenster (oder null).
 */
function startUpdater(getWindow) {
  const { app, ipcMain, powerMonitor } = require('electron');
  const { kind, reason } = updaterKind({ packaged: app.isPackaged });
  const state = { enabled: !!kind, reason, version: app.getVersion(), status: 'idle', next: null, percent: 0, error: null };
  let updater = null;
  let timer = null;
  let running = null;

  const set = (patch) => {
    Object.assign(state, patch);
    const win = getWindow();
    if (!win || win.isDestroyed()) return;
    win.webContents.send('update:state', { ...state });
    win.setProgressBar(state.status === 'downloading' ? state.percent / 100 : -1); // Taskleiste
  };
  const schedule = (ms) => {
    clearTimeout(timer);
    timer = setTimeout(() => check(), ms);
  };

  async function lookup() {
    try {
      const r = await updater.checkForUpdates();
      r?.downloadPromise?.catch(() => {}); // Download-Fehler kommen über das Ereignis „error“
      schedule(INTERVAL);
      if (r?.isUpdateAvailable) return { result: 'available' };
      if (state.status === 'failed') set({ status: 'idle', error: null });
      return { result: 'latest' };
    } catch (e) {
      schedule(RETRY);
      return { result: 'error', error: errorCode(e) };
    }
  }

  /** Fragt nach einem Update: { result: latest|available|busy|disabled|error, error, state }. */
  async function check() {
    if (!updater) return { result: 'disabled', error: null, state: { ...state } };
    // Ein fertiges Update nicht durch einen neuen Download ersetzen: electron-updater leert dabei
    // den Zwischenspeicher, und ein Beenden mitten im Download würde nichts mehr installieren.
    if (state.status === 'ready' || state.status === 'downloading') return { result: 'busy', error: null, state: { ...state } };
    running ??= lookup().finally(() => {
      running = null;
    });
    const { result, error = null } = await running;
    return { result, error, state: { ...state } };
  }

  /** Installiert das geladene Update und startet MeshUp neu. */
  function install() {
    if (!updater || state.status !== 'ready') return false;
    if (kind === 'nsis') {
      // Der Installer wartet, bis MeshUp beendet ist, installiert still und startet es wieder.
      updater.quitAndInstall(true, true);
      return true;
    }
    // AppImage: Datei ersetzen, dann neu starten, sobald dieser Prozess beendet ist. Liefe die neue
    // Instanz sofort an (wie bei quitAndInstall), hielte dieser Prozess noch die Einzelinstanz-Sperre
    // und sie beendete sich gleich wieder. app.relaunch() taugt hier nicht: Dessen Helfer läuft aus
    // dem squashfs der AppImage, das beim Beenden ausgehängt wird. Deshalb wartet eine Shell.
    // Die schließt zuerst alle geerbten Deskriptoren – Chromium setzt nicht überall FD_CLOEXEC, und
    // offene Dateien und Sockets der alten Instanz hielten sonst deren Mount und Ports fest.
    // bash statt sh: dash kann keine mehrstelligen Deskriptoren schließen; AppRun braucht bash ohnehin.
    let target = process.env.APPIMAGE;
    const renamed = (file) => {
      target = file;
    };
    updater.once('appimage-filename-updated', renamed);
    const ok = updater.install(true, false);
    updater.removeListener('appimage-filename-updated', renamed);
    if (!ok) {
      updater.quitAndInstallCalled = false; // wie quitAndInstall() selbst: späteren Versuch erlauben
      set({ status: 'failed', error: 'FAILED' });
      return false;
    }
    const argv = [target, ...process.argv.slice(1)];
    log.info(`Neustart nach dem Beenden: ${argv.join(' ')}`);
    spawn('bash', ['-c', RESTART_SCRIPT, 'meshup-restart', String(process.pid), ...argv], { detached: true, stdio: 'ignore' })
      .on('error', (e) => log.error(`Neustart nicht möglich, bitte von Hand starten: ${e.message}`)) // installiert ist trotzdem
      .unref();
    app.quit();
    return true;
  }

  ipcMain.handle('update:state', () => ({ ...state }));
  ipcMain.handle('update:check', () => check());
  ipcMain.handle('update:install', () => install());

  if (!kind) {
    log.info(`MeshUp ${state.version}, automatische Updates aus (${reason})`);
    return;
  }

  const { AppImageUpdater, NsisUpdater } = require('electron-updater');
  updater = kind === 'nsis' ? new NsisUpdater(feedOptions()) : new AppImageUpdater(feedOptions());
  updater.logger = log;
  updater.autoDownload = true;
  updater.autoInstallOnAppQuit = true;
  updater.disableWebInstaller = true;

  updater.on('update-available', (info) => set({ status: 'downloading', next: info.version, percent: 0, error: null }));
  updater.on('download-progress', (p) => {
    const percent = Math.min(99, Math.floor(p.percent || 0));
    if (percent !== state.percent) set({ percent });
  });
  updater.on('update-downloaded', (info) => set({ status: 'ready', next: info.version, percent: 100, error: null }));
  updater.on('error', (e) => {
    if (state.status !== 'downloading') return; // Fehler beim Nachsehen meldet check()
    set({ status: 'failed', error: errorCode(e) });
    schedule(RETRY);
  });

  powerMonitor.on('resume', () => schedule(FIRST_CHECK));
  log.info(`MeshUp ${state.version}, Updates (${kind}) von ${feedOptions().url}`);
  schedule(FIRST_CHECK);
}

module.exports = { startUpdater, updaterKind, feedOptions, errorCode, FEED_URL };
