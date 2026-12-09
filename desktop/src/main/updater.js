'use strict';

/**
 * Automatische Updates aus dem Nightly-Release. Dort liegen neben den Installationspaketen
 * latest-linux.yml (AppImage), latest.yml (Windows-Installer) und latest-mac.yml (zip für Apple
 * Silicon und Intel); daraus liest electron-updater Version, Dateiname und SHA-512. Geprüft wird kurz nach dem Start, danach alle vier Stunden (nach
 * einem Fehler schon nach einer halben Stunde, nach dem Aufwachen gleich). Ein neues Update lädt
 * im Hintergrund und wird per „Neu starten“ oder beim nächsten Beenden installiert.
 *
 * Aktiv nur in der AppImage, im Windows-Installer (NSIS) und in der Mac-App – nicht beim Entwickeln
 * (npm start), nicht im deb-Paket oder in entpackten Builds und nicht mit MESHUP_NO_UPDATE=1. Am Mac
 * installiert eine mit Developer ID signierte App über Squirrel.Mac; die ad hoc signierte (Nightly ohne
 * Zertifikat) tauscht ihr Bündel selbst (main/macupdate.js) – das geht nur, wo sie schreiben darf: aus
 * dem Disk-Image oder in Quarantäne gestartet heißt es „in den Ordner Programme ziehen“ (mac_move).
 * MESHUP_UPDATE_URL ersetzt die Adresse, z. B. für Tests mit einem lokalen Server.
 *
 * Zustand für die Oberfläche (renderer/update.js), Kanal „update:state“:
 *   { enabled, reason, version, status: idle|downloading|ready|failed, next, percent, error }
 */

const path = require('node:path');
const { spawn } = require('node:child_process');
const { appBundle, isAdHocSigned, cannotReplace, createAdHocMacUpdater } = require('./macupdate');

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
  if (platform === 'darwin') return appBundle(execPath) ? { kind: 'mac', reason: null } : { kind: null, reason: 'unsupported' };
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
 * loginFor(authInfo): Zugangsdaten für einen Proxy, der danach fragt (proxynet.js – electron-updater lädt über eine eigene
 * Sitzung und meldet das über sein Ereignis „login“), sonst null.
 */
function startUpdater(getWindow, { loginFor = () => null } = {}) {
  const { app, ipcMain, powerMonitor } = require('electron');
  let { kind, reason } = updaterKind({ packaged: app.isPackaged });
  // Mac ohne Developer ID: tauscht sich selbst aus – nicht aus dem Disk-Image bzw. in Quarantäne (schreibgeschützt).
  let macAdHoc = null;
  if (kind === 'mac') {
    const bundle = appBundle();
    if (isAdHocSigned(bundle)) {
      if (cannotReplace(bundle)) {
        kind = null;
        reason = 'mac_move';
      } else {
        macAdHoc = { bundle, logFile: path.join(app.getPath('logs'), 'update.log') };
      }
    }
  }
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
    if (kind && !updater) createUpdater();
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
    if (kind === 'mac') {
      // Squirrel.Mac bzw. der Tausch des Bündels (macupdate.js) – beide öffnen MeshUp danach wieder.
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

  /**
   * electron-updater erst bei der ersten Prüfung laden (FIRST_CHECK nach dem Start bzw. „Nach Updates suchen“): Geladen
   * kostet es gut 100 ms – bisher vor dem ersten Fenster.
   */
  function createUpdater() {
    const { AppImageUpdater, NsisUpdater, MacUpdater } = require('electron-updater');
    if (kind === 'nsis') updater = new NsisUpdater(feedOptions());
    else if (kind === 'mac') updater = macAdHoc ? createAdHocMacUpdater({ ...macAdHoc, options: feedOptions() }) : new MacUpdater(feedOptions());
    else updater = new AppImageUpdater(feedOptions());
    updater.logger = log;
    updater.autoDownload = true;
    updater.autoInstallOnAppQuit = true;
    updater.disableWebInstaller = true;
    // Proxy mit Anmeldung (der Weiterleiter aus proxynet.js): ohne Antwort hinge der Abruf; unbekannt = abbrechen.
    updater.on('login', (authInfo, callback) => {
      const c = loginFor(authInfo);
      if (c) callback(c.username, c.password);
      else callback();
    });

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
  }

  powerMonitor.on('resume', () => schedule(FIRST_CHECK));
  log.info(`MeshUp ${state.version}, Updates (${kind}${macAdHoc ? ', ad hoc' : ''}) von ${feedOptions().url}`);
  schedule(FIRST_CHECK);
}

module.exports = { startUpdater, updaterKind, feedOptions, errorCode, FEED_URL };
