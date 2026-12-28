'use strict';

/**
 * MeshUp am Computer. Die Chats liegen auf dem Handy; dieses Programm lauscht im lokalen Netz,
 * das Handy verbindet sich Noise-verschlüsselt und beantwortet Anfragen (Chats, Nachrichten,
 * Senden). Gekoppelt wird per QR-Code, den das Handy unter „Verknüpfte Geräte“ scannt.
 */
const path = require('node:path');
const os = require('node:os');
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const crypto = require('node:crypto');
const { app, BrowserWindow, clipboard, desktopCapturer, dialog, ipcMain, Menu, nativeImage, Notification, powerMonitor, powerSaveBlocker, protocol, safeStorage, session: electronSession, shell, nativeTheme } = require('electron');
const QRCode = require('qrcode');
const { Store } = require('./store');
const { DesktopServer } = require('./link');
const { advertise } = require('./mdns');
const files = require('./files');
const { TileCache } = require('./maptiles');
const { AppTray } = require('./tray');
const { startUpdater } = require('./updater');
const { startDesktopEntry } = require('./desktopentry');
const { startAutostart, ARG: AUTOSTART_ARG } = require('./autostart');
const { CallBridge, ScreenPicker, isWayland } = require('./call');
const { SosBridge } = require('./sos');
const { NotificationIcons } = require('./notifyicon');
const { ChatNotifications } = require('./chatnotes');
const { PhoneWaker, validEndpoint } = require('./wake');
const { ProxyNet } = require('./proxynet');
const { TEXTS } = require('../shared/texts');
const { isOutdated, UPDATE_URL } = require('../renderer/phonecompat');

files.registerScheme();

const ICON = path.join(__dirname, '..', 'assets', 'icon.png');
/** macOS: einfarbiges Symbol für die Menüleiste (Template, @2x daneben) – tools/build-mac-icons.js. */
const MAC_TRAY_ICON = path.join(__dirname, '..', 'assets', 'trayTemplate.png');
// Dasselbe Symbol als SVG (aus ihm ist icon.png gerendert) – fürs App-Menü unter Linux (desktopentry.js).
const ICON_SVG = path.join(__dirname, '..', 'web', 'icons', 'icon.svg');
// Testhilfen: Fenster unsichtbar lassen, nach ein paar Sekunden ein Bildschirmfoto speichern und
// beenden; eigener Datenordner; Kopplungs-Link ausgeben; einen Chat nach dem Verbinden öffnen.
const SHOT = process.env.MESHUP_SCREENSHOT || null;
// Für automatische Tests: Fenster nie zeigen (Steuerung über --remote-debugging-port).
const HIDDEN = !!process.env.MESHUP_HIDDEN;
// Für Tests: Benachrichtigungen nicht zeigen, sondern als JSON-Zeilen in diese Datei schreiben (Bild als PNG daneben);
// ebenso, wann eine geschlossen wird ({t: 'close'}) und der Zähler am Symbol ({t: 'badge'}).
const NOTIFY_LOG = process.env.MESHUP_NOTIFY_LOG || null;
// Für Tests: Dateien nicht mit der Standard-App öffnen, sondern ihren Pfad als JSON-Zeile in diese Datei schreiben –
// und „Speichern unter“ ohne Dialog in diesen Ordner.
const OPEN_LOG = process.env.MESHUP_OPEN_LOG || null;
const SAVE_DIR = process.env.MESHUP_SAVE_DIR || null;
// Vorschau „Computer unterwegs“: zusätzlich über diesen Mesh-Node erreichbar (host:port, z. B. mesh-node1.3xd.eu:47480).
const RELAY = process.env.MESHUP_RELAY || null;
if (process.env.MESHUP_DATA_DIR) app.setPath('userData', process.env.MESHUP_DATA_DIR);
// Für Tests: Bildschirm teilen ohne echten Bildschirm und ohne Auswahl des Systems – Chromiums
// Testquelle (DesktopMediaID::kFakeId = -3) liefert ein bewegtes Testbild.
const FAKE_SCREENS = process.env.MESHUP_FAKE_SCREEN
  ? [
      { id: 'screen:-3:0', name: 'Bildschirm 1' },
      { id: 'window:-3:0', name: 'Testfenster' },
    ]
  : null;

let store;
let server;
let mdns;
let win = null;
let qrCache = { uri: null, svg: null };
const local = new files.LocalFiles();
let cache;
let streams;
let tiles;
/** Bilder vom Handy auf der Platte (files.CachedRequests, wireFiles). */
let images;
/** Schlüssel des Handys, dessen Inhalte dieser Lauf gerade zeigt bzw. zwischengespeichert hat (null = keins) – siehe forgetAccount. */
let accountKey = null;
let tray = null;
let quitting = false;
/** Autostart (autostart.js): {atLogin, startHidden()}. */
let autostart = null;
let calls = null;
let screens = null;
let sos = null;
/** Runde Profilbilder für Benachrichtigungen (notifyicon.js). */
let icons = null;
/** Benachrichtigungen zu Nachrichten, je Chat höchstens eine (chatnotes.js). */
let chatNotes = null;
let notesLogged = 0;
/** Zuletzt gesetzter Zähler am Symbol (null = noch keiner). */
let badgeShown = null;
/**
 * Verbindung zum Handy für die Oberfläche: 'connected', 'sleeping' (Handy verstummt – schläft
 * vermutlich), 'lost' (Verbindung getrennt) oder 'waiting'. since = seit wann.
 */
let link = { state: 'waiting', since: Date.now() };
/** Ein anderes Handy versucht sich zu verbinden (abgewiesen): {key, name, at}. */
let otherPhone = null;
const rejectLog = new Map();
/** Proxy (Einstellungen → Proxy, proxynet.js) – steht, bevor irgendetwas ins Netz geht (start). */
let proxyNet = null;
// Weckrufe über den Proxy, wenn er an ist (vor start() gibt es keine – dann scheitert der Aufruf, statt direkt zu gehen).
const waker = new PhoneWaker({ fetch: (url, init) => proxyNet.fetch(url, init) });
let wakeTimer = null;

/** So lange heißt es nach dem Verlust „verbinde neu …“, danach wieder „Warte auf …“. */
const RECONNECT_SHOWN_MS = 2 * 60 * 1000;
/** So lange bleibt der Hinweis auf ein anderes Handy nach seinem letzten Versuch stehen. */
const OTHER_PHONE_MS = 10 * 60 * 1000;
/** Kam so lange nichts vom Handy, wird bei Nutzung (Fokus, Anfrage) kurz nachgefragt, ob es noch da ist. */
const PROBE_AFTER_SILENCE_MS = 5000;

let texts = TEXTS.en;

/** Text für einen Fehler: bekannte Codes aus link.js übersetzt, Meldungen vom Handy unverändert. */
function errorMessage(e) {
  return (e?.code && Object.hasOwn(texts, e.code) && texts[e.code]) || e?.message || String(e);
}

function desktopName() {
  const platform = { win32: 'Windows', darwin: 'Mac', linux: 'Linux' }[process.platform] || process.platform;
  const host = os.hostname().replace(/\.local$/, '');
  return `${platform} · ${host}`.slice(0, 64);
}

/** Privaten Schlüssel mit dem Schlüsselbund des Systems schützen, wenn verfügbar. */
function codec() {
  if (!safeStorage.isEncryptionAvailable()) return {};
  return { encrypt: (s) => safeStorage.encryptString(s), decrypt: (b) => safeStorage.decryptString(b) };
}

async function qrSvg(uri) {
  if (qrCache.uri !== uri) {
    const svg = await QRCode.toString(uri, { type: 'svg', margin: 1, errorCorrectionLevel: 'Q', color: { dark: '#111b21', light: '#ffffff' } });
    qrCache = { uri, svg: `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}` };
  }
  return qrCache.svg;
}

/** Zustand der Verbindung für die Oberfläche; nach einer Weile ohne Rückkehr wieder „waiting“. */
function linkInfo() {
  const shown = link.state !== 'connected' && link.state !== 'waiting' && Date.now() - link.since > RECONNECT_SHOWN_MS ? 'waiting' : link.state;
  return { state: shown, since: link.since, wake: waker.last };
}

/** Anderes Handy, das eben abgewiesen wurde (nicht das gekoppelte); sonst null. */
function recentOtherPhone() {
  if (!otherPhone || Date.now() - otherPhone.at > OTHER_PHONE_MS || otherPhone.key === store.phone?.key) return null;
  // key: damit der Computer ein weggeklicktes Handy wiedererkennt (app.js: otherPhoneNote).
  return { key: otherPhone.key, name: otherPhone.name, at: otherPhone.at };
}

async function state() {
  const pairing = server.pairing();
  const session = server.session;
  return {
    name: server.name,
    paired: !!store.phone,
    phone: store.phone,
    connected: !!session,
    link: linkInfo(),
    // Anrufe über den Computer, wenn das Handy sie im Hello anbietet (ältere App: 0, keine Knöpfe),
    // und ein laufender Anruf für ein neues Fenster.
    calls: session ? session.calls : 0,
    call: session ? calls.snapshot() : null,
    // Funktionsstufe der App auf dem Handy (phonecompat.js; null = noch unbekannt) und ihre Version.
    phoneApi: session ? session.api : null,
    phoneVersion: session?.appVersion || store.phone?.appVersion || null,
    outdated: !!session && isOutdated(session.api),
    updateUrl: UPDATE_URL,
    otherPhone: recentOtherPhone(),
    canWake: !!validEndpoint(store.phone?.push),
    pairing: { ...pairing, qr: await qrSvg(pairing.uri) },
    port: server.port,
  };
}

async function pushState() {
  if (!win || win.isDestroyed()) return;
  win.webContents.send('state', await state());
}

/** Hintergrund des Fensters vor dem ersten Bild und beim Vergrößern – wie die Fläche der Oberfläche (style.css --panel). */
function windowBackground() {
  return nativeTheme.shouldUseDarkColors ? '#0b141a' : '#ffffff';
}

function createWindow() {
  win = new BrowserWindow({
    width: 1180,
    height: 780,
    minWidth: 820,
    minHeight: 560,
    title: 'MeshUp',
    icon: ICON,
    show: false,
    autoHideMenuBar: true,
    // Eigene Titelleiste in den Farben des Designs (renderer/titlebar.js); am Mac bleiben die Ampelknöpfe.
    titleBarStyle: 'hidden',
    ...(process.platform === 'darwin' ? { trafficLightPosition: { x: 14, y: 12 } } : {}),
    backgroundColor: windowBackground(),
    webPreferences: {
      preload: path.join(__dirname, '..', 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: true,
      backgroundThrottling: !HIDDEN,
      // Unsichtbar zeichnet Chromium sonst irgendwann nicht mehr – Bildschirmfotos blieben hängen.
      offscreen: HIDDEN,
    },
  });
  win.webContents.setWindowOpenHandler(({ url }) => {
    openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  // Mit Symbol im Infobereich schließt das Kreuz nur das Fenster – MeshUp läuft weiter.
  win.on('close', (e) => {
    if (!tray || quitting) return;
    e.preventDefault();
    win.hide();
    trayHintOnce();
  });
  win.on('focus', () => {
    sendFocus();
    onUserActive();
  });
  // Nicht nur bei blur: Unter Wayland bleibt es aus, wenn das Fenster fokussiert in den Infobereich geht – die Oberfläche
  // hielt sich dann weiter für vorn (Online-Status in Netz-Chats, Lesebestätigungen).
  for (const e of ['blur', 'show', 'hide', 'minimize', 'restore']) {
    win.on(e, () => {
      sendFocus();
      updateActivity();
    });
  }
  win.on('maximize', () => win.webContents.send('window:maximized', true));
  win.on('unmaximize', () => win.webContents.send('window:maximized', false));
  // macOS: Im Vollbild blendet das System die Ampelknöpfe aus – die Titelleiste braucht dann links keinen Platz dafür.
  win.on('enter-full-screen', () => win.webContents.send('window:fullscreen', true));
  win.on('leave-full-screen', () => win.webContents.send('window:fullscreen', false));
  // Neu geladen oder geschlossen: Eine offene Auswahl zum Bildschirm teilen beantwortet niemand mehr.
  win.webContents.on('did-start-loading', () => screens?.cancelAll());
  win.on('closed', () => {
    win = null;
    screens?.cancelAll();
  });
  win.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
  if (SHOT) {
    win.webContents.once('did-finish-load', () => {
      setTimeout(async () => {
        const image = await win.webContents.capturePage();
        fs.writeFileSync(SHOT, image.toPNG());
        app.quit();
      }, Number(process.env.MESHUP_SCREENSHOT_DELAY || 4000));
    });
  } else if (!HIDDEN) {
    win.once('ready-to-show', () => {
      // Beim Anmelden im Hintergrund gestartet: nur das erste Fenster bleibt zu (Symbol im Infobereich bzw. Dock).
      if (hiddenLaunch()) return;
      win.show();
    });
  }
}

let launchChecked = false;
/** Einmal je Lauf: Soll das erste Fenster nach dem Autostart zu bleiben? */
function hiddenLaunch() {
  if (launchChecked) return false;
  launchChecked = true;
  const hide = !!autostart?.startHidden();
  if (hide) console.log('Autostart: im Hintergrund, Fenster bleibt zu');
  return hide;
}

function showWindow() {
  if (!win) createWindow();
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

/** Testläufe mit MESHUP_NOTIFY_LOG: eine JSON-Zeile anhängen. */
function logNote(entry) {
  fs.appendFileSync(NOTIFY_LOG, `${JSON.stringify(entry)}\n`);
}

/**
 * Systembenachrichtigung zu einer Nachricht (für chatnotes.js). Unsichtbare Testläufe (MESHUP_HIDDEN) zeigen keine; mit
 * MESHUP_NOTIFY_LOG=<datei> schreiben sie stattdessen je eine JSON-Zeile, das Profilbild als PNG daneben, und beim
 * Schließen {t: 'close', chat}.
 */
function createNotification(options, chat) {
  if (NOTIFY_LOG) {
    const handlers = new Map();
    let open = false;
    return {
      on: (event, fn) => handlers.set(event, fn),
      show() {
        const entry = { title: options.title, body: options.body, chat, icon: 'app' };
        // Knöpfe (Feed): ihre Beschriftungen, und ob es eine Direktantwort gibt. MESHUP_NOTIFY_PRESS=<Nummer> drückt den Knopf gleich.
        if (options.actions) {
          entry.actions = options.actions.map((a) => a.text);
          entry.hasReply = !!options.hasReply;
          const press = process.env.MESHUP_NOTIFY_PRESS;
          if (press != null && press !== '') setTimeout(() => handlers.get('action')?.({ actionIndex: Number(press) }, Number(press)), 50);
        }
        if (options.icon && options.icon !== ICON && typeof options.icon.toPNG === 'function') {
          const file = `${NOTIFY_LOG}.${++notesLogged}.png`;
          fs.writeFileSync(file, options.icon.toPNG());
          entry.icon = { file, ...options.icon.getSize() };
        }
        logNote(entry);
        open = true;
      },
      close() {
        if (!open) return;
        open = false;
        logNote({ t: 'close', chat });
        handlers.get('close')?.();
      },
    };
  }
  if (HIDDEN || SHOT || !Notification.isSupported()) return { on() {}, show() {}, close() {} };
  return new Notification(options);
}

/**
 * Zähler am Symbol: Dock bzw. Starter (macOS; Linux über die LauncherEntry-Schnittstelle, die Ubuntu Dock,
 * Dash to Dock und KDE auswerten – passend zu meshup.desktop, siehe desktopentry.js; 0 nimmt ihn weg) und Infobereich.
 * Testläufe fassen das Dock des Nutzers nie an; mit MESHUP_NOTIFY_LOG landet der Zähler als {t: 'badge'} in der Datei.
 */
function setBadge(count) {
  const n = Math.max(0, Math.floor(Number(count) || 0));
  if (n === badgeShown) return;
  badgeShown = n;
  tray?.setUnread(n);
  tray?.applyOverlay(win);
  if (NOTIFY_LOG) logNote({ t: 'badge', count: n });
  if (HIDDEN || SHOT || NOTIFY_LOG) return;
  try {
    app.setBadgeCount(n);
  } catch {
    // Windows: kein Zähler am Symbol (dort das Overlay der Taskleiste)
  }
}

function plural(text, count) {
  const form = typeof text === 'string' ? text : text[new Intl.PluralRules(texts === TEXTS.de ? 'de' : 'en').select(count)] || text.other;
  return form.replace('{count}', String(count));
}

/** Symbol im Infobereich (Windows, Linux) bzw. in der Menüleiste (macOS) – nicht bei Testläufen mit Bildschirmfoto. */
function createTray() {
  if (SHOT || process.env.MESHUP_NO_TRAY) return;
  try {
    tray = new AppTray({
      icon: ICON,
      macIcon: MAC_TRAY_ICON,
      texts: { title: 'MeshUp', open: texts.TRAY_OPEN, quit: texts.TRAY_QUIT, unread: (n) => plural(texts.TRAY_UNREAD, n) },
      onToggle: () => {
        if (win && win.isVisible() && win.isFocused()) win.hide();
        else showWindow();
      },
      onShow: showWindow,
      onQuit: () => {
        quitting = true;
        app.quit();
      },
    });
  } catch (e) {
    // Kein Infobereich (z. B. Linux ohne AppIndicator): dann wie bisher ohne.
    console.warn('Infobereich nicht verfügbar:', e?.message || e);
    tray = null;
  }
}

function trayHintOnce() {
  if (store.flag('trayHint') || !Notification.isSupported()) return;
  store.setFlag('trayHint');
  const body = process.platform === 'darwin' ? texts.TRAY_HINT_BODY_MAC : texts.TRAY_HINT_BODY;
  new Notification({ title: texts.TRAY_HINT_TITLE, body, icon: ICON, silent: true }).show();
}

function openExternal(url) {
  try {
    const u = new URL(url);
    if (u.protocol === 'https:' || u.protocol === 'http:') shell.openExternal(u.toString());
  } catch {
    // keine gültige Adresse
  }
}

/**
 * Abgemeldet (hier oder vom Handy aus) bzw. ein anderes Handy gekoppelt: Nichts vom bisherigen Konto bleibt sichtbar oder
 * abrufbar. Hier im Hauptprozess: Benachrichtigungen und Zähler weg, Profilbilder der Benachrichtigungen, laufende
 * Übertragungen, alle meshup-media:-Adressen, der Zwischenspeicher auf der Platte (Fotos, Profilbilder, Dateien – wird sofort
 * zur Seite geräumt, dann gelöscht) und die Kartenkacheln. Die Oberfläche wird neu geladen – das ist ihr Anfangszustand: Was
 * sie und ihre Teile im Speicher halten (Chats, Verlauf, Status, Kontakte, Anrufliste, Suche, Entwürfe, offene Dialoge,
 * Betrachter, Sendeansicht, geladene Bilder), ist damit auf einmal weg, ohne dass ein Teil vergessen werden kann. Was sie
 * kontobezogen dauerhaft merkt (localStorage), räumt sie beim Laden selbst weg (renderer/app.js noteAccount).
 * Dasselbe Handy, das nur neu verbindet, löst das nie aus (start: 'paired' nur bei anderem Schlüssel).
 */
function forgetAccount() {
  chatNotes?.closeAll();
  setBadge(0);
  icons?.clear();
  calls?.reset();
  sos?.known.clear();
  streams?.reset();
  images?.reset();
  local.clear();
  cache?.clear().catch((e) => console.warn('Zwischenspeicher nicht gelöscht:', e?.message || e));
  tiles?.clear().catch((e) => console.warn('Kartenkacheln nicht gelöscht:', e?.message || e));
  if (win && !win.isDestroyed()) win.webContents.reload();
}

function wireSession(session) {
  // Neue Verbindung: Die Oberfläche erfährt es vor dem ersten Ereignis dieser Sitzung – deren erste Chatliste ist der
  // Rückstau (renderer/notifyrules.js). Der Zustand (pushState) kommt erst etwas später.
  win?.webContents.send('event', { e: 'session', since: link.since });
  session.on('event', (m) => {
    // Ton und Bild eines Anrufs gehen auf eigenem Weg in die Oberfläche (main/call.js).
    if (calls.onEvent(m)) return;
    // Neuer Notruf: Fenster zeigen, blinken, Systembenachrichtigung (main/sos.js) – angezeigt wird er in der Oberfläche.
    sos.onEvent(m);
    if (m.e === 'call') updateActivity();
    win?.webContents.send('event', m);
  });
  // Stufe der App auf dem Handy steht fest bzw. hat sich als niedriger herausgestellt.
  session.on('api', () => pushState());
  updateActivity();
  // Ältere App ohne Stufe im Hello: einmal nachsehen, was sie kann.
  if (session.api == null) session.detectApi();
}

/** Fenster sichtbar, nicht minimiert und vorn. */
function windowInFront() {
  return !!win && !win.isDestroyed() && win.isVisible() && !win.isMinimized() && win.isFocused();
}

/** Der Oberfläche sagen, ob ihr Fenster vorn ist. */
function sendFocus() {
  if (win && !win.isDestroyed()) win.webContents.send('focus', windowInFront());
}

/** Fenster vorn oder Anruf: kurze Lebenszeichen, ein verschwundenes Handy fällt schneller auf. */
function updateActivity() {
  server?.session?.setActive(windowInFront() || !!calls?.active);
}

/** Jemand nutzt den Computer (Fenster vorn): Ist das Handy noch da? Sonst wecken. */
function onUserActive() {
  updateActivity();
  const session = server?.session;
  if (session) {
    if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
  } else {
    wakePhone({ user: true });
  }
}

/** Weckt das Handy per Push, wenn es nach delay ms noch nicht verbunden ist (nur mit Push-Adresse). */
function wakeSoon(delay, user = false) {
  clearTimeout(wakeTimer);
  wakeTimer = setTimeout(() => wakePhone({ user }), delay);
  wakeTimer.unref?.();
}

/** user: jemand nutzt gerade den Computer – dann auch nach den automatischen Versuchen (wake.js). */
async function wakePhone({ user = false } = {}) {
  if (!server || server.session || !store.phone?.push) return;
  const sent = await waker.wake(store.phone.push, { user });
  if (sent === null) return;
  console.log(sent ? 'Weckruf ans Handy gesendet' : 'Weckruf ans Handy fehlgeschlagen');
  pushState();
}

/** Abgewiesenes Handy: ein anderes als das gekoppelte versucht es (Hinweis in der Seitenleiste). */
function onRejected(e) {
  const key = e.phone?.key || e.message;
  const now = Date.now();
  // Ältere Handys versuchen es alle paar Sekunden – nur ab und zu ins Protokoll.
  if (now - (rejectLog.get(key) || 0) > 60000) {
    // Den Schlüssel wählt, wer sich verbindet: Nur die letzten merken, sonst wüchse die Liste mit jedem Versuch.
    rejectLog.delete(key);
    rejectLog.set(key, now);
    if (rejectLog.size > 100) rejectLog.delete(rejectLog.keys().next().value);
    console.warn('Verbindung abgelehnt:', e.message, e.phone?.name ? `(${e.phone.name})` : '');
  }
  if (e.code !== 'REJECTED' || !e.phone || (e.reason !== 'unknown-phone' && e.reason !== 'not-paired')) return;
  const fresh = !recentOtherPhone() || otherPhone?.key !== e.phone.key;
  otherPhone = { key: e.phone.key, name: e.phone.name, at: now };
  if (fresh) pushState();
}

/** Fehler einer IPC-Anfrage wie bei rpc übersetzen. */
function handle(channel, fn) {
  ipcMain.handle(channel, async (...args) => {
    try {
      return await fn(...args);
    } catch (e) {
      throw new Error(errorMessage(e));
    }
  });
}

function phone() {
  const session = server.session;
  if (!session) throw Object.assign(new Error(texts.NOT_CONNECTED), { code: 'NOT_CONNECTED' });
  return session;
}

function transferEvent(data) {
  win?.webContents.send('transfer', data);
}

/** Höchstens so große Dateien gibt „media-bytes“ an die Oberfläche (Bild kopieren). */
const MEDIA_BYTES_LIMIT = 64 * 1024 * 1024;
const MEDIA_EXTENSIONS = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'heic', 'heif', 'avif', 'bmp', 'mp4', 'm4v', 'mov', 'webm', 'mkv', '3gp'];

async function describeAll(paths) {
  return (await Promise.all(paths.slice(0, 30).map((p) => local.describe(String(p))))).filter(Boolean);
}

/**
 * Datei einer Nachricht bzw. eines Status im Zwischenspeicher; lädt sie bei Bedarf vom Handy – über
 * dieselbe Übertragung, die vielleicht schon zum Abspielen läuft (Fortschritt kommt von dort).
 */
async function cached(ref, name) {
  const file = cache.file(ref, name);
  if (await cache.has(file)) return file;
  return (await streams.get(phone(), ref, name)).done;
}

function safeName(name) {
  return files.safeFileName(name);
}

/**
 * Zuletzt über „Speichern unter“ geschriebene Dateien – nur die zeigt „show-file“ im Dateimanager (die Oberfläche kann so
 * keinen beliebigen Pfad öffnen lassen).
 */
const savedPaths = new Set();

/** „Speichern unter“ in „Downloads“; in Tests (MESHUP_SAVE_DIR) ohne Dialog gleich in diesen Ordner. */
async function saveDialog(name) {
  const r = SAVE_DIR
    ? { canceled: false, filePath: path.join(SAVE_DIR, safeName(name)) }
    : await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('downloads'), safeName(name)) });
  if (!r.canceled && r.filePath) {
    savedPaths.add(r.filePath);
    if (savedPaths.size > 50) savedPaths.delete(savedPaths.values().next().value);
  }
  return r;
}

/** Datei mit der Standard-App öffnen; in Tests (MESHUP_OPEN_LOG) nur aufschreiben. */
async function openPath(file) {
  if (OPEN_LOG) {
    await fsp.appendFile(OPEN_LOG, `${JSON.stringify({ file, at: Date.now() })}\n`);
    return;
  }
  const error = await shell.openPath(file);
  if (error) throw new Error(error);
}

/**
 * Dateien, Zwischenablage und Medien. Pfade bleiben im Hauptprozess; die Oberfläche bekommt
 * Kennungen und meshup-media:-Adressen (siehe files.js).
 */
/** Abschnitt eines Videos (Stufe 19: trimStartMs, trimEndMs) – nur, wenn gültig gesetzt; sonst nichts. */
function trimOf(it) {
  const s = Number(it?.trimStartMs);
  const e = Number(it?.trimEndMs);
  return Number.isFinite(s) && Number.isFinite(e) && s >= 0 && e > s ? { trimStartMs: Math.round(s), trimEndMs: Math.round(e) } : {};
}

/** Umfrage an einem Feed-Beitrag (Stufe 65: poll {options, days}) – nur eine Liste von Texten; die Regeln prüft das Handy. */
function feedPollOf(poll) {
  const options = Array.isArray(poll?.options) ? poll.options.filter((o) => typeof o === 'string').slice(0, 6) : [];
  // Stufe 66: multi = Mehrfachauswahl – nur genannt, wenn sie an ist.
  return options.length ? { poll: { options, days: Number.isInteger(poll.days) ? poll.days : 0, ...(poll.multi === true ? { multi: true } : {}) } } : {};
}

/** Erwähnungen in der Bildunterschrift eines Teils (Stufe 29: mentions) – nur, wenn welche da sind; geprüft wird am Handy. */
function mentionsOf(it) {
  const list = Array.isArray(it?.mentions) ? it.mentions.filter((m) => m && typeof m.id === 'string') : [];
  return list.length ? { mentions: list.slice(0, 100).map((m) => ({ id: m.id, start: m.start, length: m.length })) } : {};
}

/**
 * Ebenen vom Status-Editor (Stufe 40: overlays, strokes – renderer/storylayers.js toRequest) – nur Listen mit Inhalt; die
 * Grenzen prüft das Handy (DesktopStoryOverlays.kt), hier nur gegen Unsinn gekappt.
 */
function storyLayersOf(it) {
  const overlays = Array.isArray(it?.overlays) ? it.overlays.filter((o) => o && typeof o === 'object').slice(0, 40) : [];
  const strokes = Array.isArray(it?.strokes) ? it.strokes.filter((x) => x && typeof x === 'object').slice(0, 200) : [];
  return overlays.length || strokes.length ? { overlays, strokes } : {};
}

/**
 * Musik unter einem Status (Stufe 68: music – renderer/storyeditor.js musicRequest): welcher Titel und welcher Ausschnitt; geholt
 * wird er am Handy, das auch die Grenzen prüft.
 */
function storyMusicOf(music) {
  const track = music?.track;
  if (!Number.isSafeInteger(track?.id)) return {};
  const text = (v) => String(v ?? '').slice(0, 300);
  return {
    music: {
      track: { id: track.id, title: text(track.title), artist: text(track.artist), album: text(track.album), seconds: Number(track.seconds) || 0 },
      startMs: Math.round(Number(music.startMs) || 0),
      endMs: Math.round(Number(music.endMs) || 0),
    },
  };
}

function wireWindow() {
  // Eigene Titelleiste (renderer/titlebar.js): Fensterknöpfe; Schließen geht denselben Weg wie das Kreuz des Systems
  // (mit Symbol im Infobereich nur ausblenden).
  ipcMain.on('window:minimize', () => win?.minimize());
  ipcMain.on('window:maximize', () => (win?.isMaximized() ? win.unmaximize() : win?.maximize()));
  ipcMain.on('window:close', () => win?.close());
  ipcMain.handle('window:maximized', () => !!win?.isMaximized());
  ipcMain.handle('window:fullscreen', () => !!win?.isFullScreen());
  // Bildschirm an lassen, solange die Oberfläche es will (Status ansehen); geht das Fenster zu, gibt es ihn wieder frei.
  let awake = null;
  const release = () => {
    if (awake != null && powerSaveBlocker.isStarted(awake)) powerSaveBlocker.stop(awake);
    awake = null;
  };
  ipcMain.on('window:awake', (_e, on) => {
    if (on && awake == null) awake = powerSaveBlocker.start('prevent-display-sleep');
    else if (!on) release();
  });
  app.on('browser-window-created', (_e, w) => {
    w.on('closed', release);
    // Neu geladen: Die Oberfläche weiß nichts mehr davon.
    w.webContents.on('did-start-loading', release);
  });
  // Design aus den Einstellungen: auch Dialoge des Systems und der Fensterhintergrund folgen.
  ipcMain.on('window:theme', (_e, choice) => {
    nativeTheme.themeSource = choice === 'light' || choice === 'dark' ? choice : 'system';
    if (win && !win.isDestroyed()) win.setBackgroundColor(windowBackground());
  });
}

function wireFiles() {
  cache = new files.MediaCache(files.cacheDir());
  // Reste eines Löschens (forgetAccount), das ein früherer Lauf nicht mehr beendet hat.
  cache.sweepTrash().catch(() => {});
  cache.prune().catch(() => {});
  // Auch Bilder füllen den Zwischenspeicher (CachedRequests): In langen Läufen stündlich nachsehen, sonst wüchse er über die Grenze.
  setInterval(() => cache.prune(streams.busy()).catch(() => {}), 60 * 60 * 1000).unref();
  streams = new files.MediaStreams(cache, transferEvent);
  // Bilder vom Handy auf der Platte statt als Blob in der Oberfläche (renderer/mediaload.js) – je gekoppeltem Handy.
  images = new files.CachedRequests(cache, { request: (t, params) => phone().request(t, params), scope: () => store.phone?.key || '' });
  handle('media-cached', async (_e, t, params) => {
    // Nicht zwischenspeicherbar (Kennung ohne Prüfsumme, unbekannte Angaben): wie bisher als Bytes für einen Blob.
    if (!images.ref(String(t), params)) {
      const r = await phone().request(String(t), params || {});
      return { data: r.data, mime: r.mime };
    }
    const file = await images.file(String(t), params);
    return { url: local.url(local.add(file)), size: (await fsp.stat(file)).size };
  });
  handle('media-cached-bytes', async (_e, t, params) => new Uint8Array(await fsp.readFile(await images.file(String(t), params))));
  // meshup-media://f/… lokale Dateien, meshup-media://s/… Videos vom Handy, die noch laden dürfen.
  protocol.handle(files.SCHEME, (request) => (new URL(request.url).hostname === 's' ? streams.respond(request) : local.respond(request)));

  handle('pick-files', async (_e, opts = {}) => {
    const filters = opts.media ? [{ name: texts.MEDIA, extensions: MEDIA_EXTENSIONS }] : [];
    const r = await dialog.showOpenDialog(win, { properties: ['openFile', 'multiSelections'], filters });
    return r.canceled ? [] : describeAll(r.filePaths);
  });
  handle('register-paths', (_e, paths) => describeAll(Array.isArray(paths) ? paths.filter(Boolean) : []));
  handle('clipboard-files', async () => {
    const found = await describeAll(await files.clipboardPaths());
    if (found.length) return { files: found, image: null };
    return { files: [], image: await files.clipboardImage() };
  });
  handle('copy-image', (_e, bytes) => files.copyImage(bytes));
  handle('copy-text', (_e, text) => clipboard.writeText(String(text ?? '')));

  // at (Stufe 30): planen statt gleich senden – dieselben Uploads, dann „scheduleMedia“. thread (Stufe 36): im Thread.
  // viewOnce (Stufe 48): „Einmal ansehen“.
  handle('send-media', async (_e, { chat, items, quality, replyTo, at, thread, viewOnce }) => {
    const session = phone();
    const list = (Array.isArray(items) ? items : []).slice(0, 30);
    const total = list.reduce((n, it) => n + (Number(it.size) || 0), 0);
    const uploaded = [];
    let done = 0;
    for (const it of list) {
      const file = it.token ? local.path(it.token) : null;
      if (it.token && !file) throw new Error(texts.FILE_GONE);
      const base = done;
      const source = file ? { path: file, name: it.name } : { bytes: it.bytes, name: it.name };
      const r = await files.upload(session, source, (sent) => transferEvent({ chat, kind: 'upload', sent: base + sent, total }));
      done += r.size;
      // trimStartMs/trimEndMs (Stufe 19): Abschnitt eines Videos, ältere Handys überlesen sie.
      uploaded.push({ upload: r.upload, size: r.size, name: it.name, mime: it.mime, as: it.as, caption: it.caption || null, ...trimOf(it), ...mentionsOf(it) });
    }
    transferEvent({ chat, kind: 'upload', done: true });
    const inThread = thread ? { thread: String(thread) } : {};
    // viewOnce (Stufe 48): „Einmal ansehen“ für genau ein Foto bzw. Video – ältere Handys überlesen es.
    const once = viewOnce === true ? { viewOnce: true } : {};
    if (at) return session.request('scheduleMedia', { chat, quality, replyTo: replyTo || null, ...inThread, ...once, items: uploaded, at });
    return session.request('sendMedia', { chat, quality, replyTo: replyTo || null, ...inThread, ...once, items: uploaded });
  });
  handle('send-voice', async (_e, { chat, bytes, durationMs, waveform, replyTo, thread }) => {
    const session = phone();
    const r = await files.upload(session, { bytes, name: 'voice.webm' });
    return session.request('sendVoice', { chat, upload: r.upload, size: r.size, durationMs, waveform, replyTo: replyTo || null, ...(thread ? { thread: String(thread) } : {}) }, 60000);
  });
  handle('post-story-image', async (_e, { token, bytes, name, mime, size, caption, alsoNet, trimStartMs, trimEndMs, overlays, strokes, overlay, music, linkCard }) => {
    const session = phone();
    const file = token ? local.path(token) : null;
    // Fortschritt wie beim Senden im Chat (Ring an „Mein Status“, renderer/sendview.js): story statt chat.
    const r = await files.upload(session, file ? { path: file, name } : { bytes, name: name || 'status.png' }, (sent) => transferEvent({ story: true, kind: 'upload', sent, total: size || bytes?.length || sent }));
    // Stufe 68: das fertig gezeichnete, durchsichtige Bild über dem Video.
    const over = overlay ? await files.upload(session, { bytes: overlay, name: 'overlay.png' }) : null;
    transferEvent({ story: true, kind: 'upload', done: true });
    // alsoNet (Stufe 12): auch als Status im Netz einer Bridge; mime (Stufe 18): Videos als Video-Status (das Handy
    // rechnet sie um und verteilt sie erst – bis zu 5 Minuten warten; bricht es vorher ab, kommt der Status trotzdem
    // mit dem Ereignis „stories“). Ältere Handys überlesen beides. overlays/strokes (Stufe 40): Ebenen vom Status-Editor
    // (renderer/storyeditor.js) als Daten, nur noch für Videos an Handys unter Stufe 68. Ab da: overlay (Bild über dem Video),
    // music (Titel und Ausschnitt als Ton) und linkCard: false (Bild von einer Farbfläche ohne Linkkarte).
    return session.request('storyPost', { upload: r.upload, size: r.size, caption: caption || null, ...(mime ? { mime } : {}), ...trimOf({ trimStartMs, trimEndMs }), ...(alsoNet ? { alsoNet: true } : {}), ...storyLayersOf({ overlays, strokes }), ...(over ? { overlay: over.upload, overlaySize: over.size } : {}), ...storyMusicOf(music), ...(linkCard === false ? { linkCard: false } : {}) }, 300000);
  });
  // Feed (Stufe 62, renderer/feed.js): Fotos (bis zu vier) bzw. ein Video hochladen, dann der Beitrag bzw. Kommentar. Ein Video
  // wandelt das Handy erst um (bis zu 5 Minuten warten; bricht die Verbindung vorher ab, wird der Beitrag trotzdem fertig).
  // Stufe 63: mentions (Erwähnungen im Text) und trimStartMs/trimEndMs (Abschnitt eines Videos) gehen mit – ältere Handys
  // überlesen sie, die Oberfläche schickt sie dann gar nicht erst.
  // Feed, Stufe 64: QR-Code zu einem Text (der „Folge mir“-Link) als SVG-Adresse – eigener Zwischenspeicher, damit der zum
  // Koppeln (qrSvg) bleibt.
  handle('text-qr', async (_e, text) => {
    const value = String(text ?? '').slice(0, 2000);
    if (!value) throw new Error('Kein Text');
    const svg = await QRCode.toString(value, { type: 'svg', margin: 1, errorCorrectionLevel: 'Q', color: { dark: '#111b21', light: '#ffffff' } });
    return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
  });
  // Stufe 65: poll = Umfrage am Beitrag; mit at wird der Beitrag für diesen Zeitpunkt geplant („schedule“) statt gepostet.
  handle('feed-post', async (_e, { text, files: list, reply, quote, mentions, trimStartMs, trimEndMs, poll, at, scheduled }) => {
    const session = phone();
    const items = (Array.isArray(list) ? list : []).slice(0, 4);
    const total = items.reduce((n, it) => n + (Number(it.size) || it.bytes?.length || 0), 0);
    const uploads = [];
    let done = 0;
    for (const it of items) {
      const file = it.token ? local.path(it.token) : null;
      const base = done;
      const r = await files.upload(session, file ? { path: file, name: it.name } : { bytes: it.bytes, name: it.name || 'feed.jpg' }, (sent) => transferEvent({ feed: true, kind: 'upload', sent: base + sent, total }));
      done += r.size;
      uploads.push({ upload: r.upload, size: r.size, ...(it.mime ? { mime: String(it.mime) } : {}) });
    }
    transferEvent({ feed: true, kind: 'upload', done: true });
    const more = { ...mentionsOf({ mentions }), ...trimOf({ trimStartMs, trimEndMs }), ...feedPollOf(poll) };
    // Stufe 66: mit scheduled ersetzen die Uploads die Medien dieses geplanten Beitrags („editScheduled“).
    if (at != null && scheduled) return session.request('feed', { action: 'editScheduled', scheduled: String(scheduled), text: text || null, at: Number(at), uploads, ...more }, 300000);
    if (at != null) return session.request('feed', { action: 'schedule', text: text || null, at: Number(at), uploads, ...more }, 300000);
    return session.request('feed', { action: 'send', text: text || null, uploads, ...(reply ? { reply } : {}), ...(quote ? { quote } : {}), ...more }, 300000);
  });
  // Bytes einer ausgewählten Datei zum Bearbeiten (Zuschneiden vor dem Senden): Bilder aus meshup-media: darf die
  // Oberfläche nicht ins Canvas lesen (fremder Ursprung) – so kommen sie als Bytes. Höchstens 64 MB.
  handle('local-bytes', async (_e, token) => {
    const file = local.path(token);
    if (!file) throw Object.assign(new Error(texts.FILE_GONE || 'Datei nicht mehr da'), { code: 'FILE_GONE' });
    const st = await fsp.stat(file);
    if (st.size > 64 * 1024 * 1024) throw Object.assign(new Error(texts.FILE_TOO_LARGE || 'Datei zu groß'), { code: 'FILE_TOO_LARGE' });
    return new Uint8Array(await fsp.readFile(file));
  });
  // Eigenes Profilbild (Stufe 16): hochladen, das Handy schneidet zu und verteilt es wie in der App.
  handle('set-profile-photo', async (_e, { token, bytes, name }) => {
    const session = phone();
    const file = token ? local.path(token) : null;
    const r = await files.upload(session, file ? { path: file, name } : { bytes, name: name || 'profile.png' });
    return session.request('profileSet', { avatarUpload: r.upload }, 60000);
  });

  // Dateien der Oberfläche als Bytes, die sie selbst nicht lesen darf (CSP ohne connect-src): die WASM-Datei von ONNX
  // Runtime (tools/vendor.js) und das Modell zum Freistellen der Sticker. Nur unter vendor/ und models/.
  handle('asset-bytes', async (_e, name) => {
    const rel = String(name || '');
    if (!/^(vendor|models)(\/[\w.-]+)+$/.test(rel) || rel.split('/').some((part) => part === '..' || part === '.')) throw new Error('Nicht erlaubt');
    return new Uint8Array(await fsp.readFile(path.join(__dirname, '..', 'renderer', rel)));
  });

  // Kacheln der Karte (Stufe 24) vom Handy, auf der Platte gemerkt wie dort; {off: true}, wenn Kartenausschnitte aus sind.
  tiles = new TileCache(path.join(app.getPath('userData'), 'map-tiles'), (z, x, y) => phone().request('mapTile', { z, x, y }));
  handle('map-tile', async (_e, z, x, y) => {
    const r = await tiles.get(z, x, y);
    return r.off ? { off: true } : { url: local.url(local.add(r.file)) };
  });
  handle('media-file', async (_e, ref, name) => {
    const token = local.add(await cached(ref, name));
    return { url: local.url(token) };
  });
  // Datei vom Handy als Anhang wie eine vom Computer (Kennung statt Bytes, auch große Videos) – etwa als Status.
  handle('media-local', async (_e, ref, name) => local.describe(await cached(ref, name)));
  // Bytes einer Datei vom Handy (aus dem Zwischenspeicher, sonst erst geladen) – etwa „Bild kopieren“ bei einem Foto als
  // Datei; die Oberfläche darf media-Adressen nicht selbst lesen (CSP). Sehr große Dateien nicht durch die IPC (die
  // Oberfläche nimmt dann das Vorschaubild).
  handle('media-bytes', async (_e, ref, name) => {
    const file = await cached(ref, name);
    if ((await fsp.stat(file)).size > MEDIA_BYTES_LIMIT) throw new Error(texts.TOO_LARGE);
    return new Uint8Array(await fsp.readFile(file));
  });
  // Video in der Blase: sofort eine Adresse, die abspielt, während die Datei noch vom Handy kommt.
  // Liegt sie schon hier, geht es auch ohne Handy.
  handle('media-stream', async (_e, ref, name) => {
    const file = cache.file(ref, name);
    if (await cache.has(file)) {
      const st = await fsp.stat(file);
      return { url: local.url(local.add(file)), size: st.size, received: st.size, complete: true };
    }
    const dl = await streams.get(phone(), ref, name, { wait: true });
    return { url: streams.url(dl), size: dl.size, received: dl.received, complete: dl.state === 'complete' };
  });
  handle('media-cancel', (_e, ref, name) => streams.cancel(ref, name));
  // Programme, Skripte, Verknüpfungen und Installationspakete startet ein Klick in MeshUp nicht (files.runsOnOpen) – die Datei
  // kommt von Fremden und trüge hier nicht einmal den Herkunftsvermerk eines Downloads. Speichern geht weiter.
  handle('open-file', async (_e, ref, name) => {
    if (files.runsOnOpen(files.safeFileName(name))) throw Object.assign(new Error(texts.FILE_UNSAFE), { code: 'FILE_UNSAFE' });
    await openPath(await cached(ref, name));
  });
  // cacheName: unter diesem Namen schon geladen (Status-Video zum Abspielen) – gespeichert wird es unter name.
  handle('save-file', async (_e, ref, name, cacheName) => {
    const r = await saveDialog(name);
    if (r.canceled || !r.filePath) return null;
    const source = typeof cacheName === 'string' && cacheName ? cacheName : name;
    const file = cache.file(ref, source);
    if ((await cache.has(file)) || streams.isRunning(ref, source)) {
      await fsp.copyFile(await cached(ref, source), r.filePath);
    } else {
      // Auch gescheitert (Verbindung weg) endet die Übertragung für die Oberfläche – ihr Balken an der Nachricht bliebe sonst stehen.
      let failed = true;
      try {
        await files.download(phone(), ref, r.filePath, (received, total) => transferEvent({ ref, kind: 'download', received, total }));
        failed = false;
      } finally {
        transferEvent({ ref, kind: 'download', done: true, ...(failed ? { failed: true } : {}) });
      }
    }
    return r.filePath;
  });
  handle('save-bytes', async (_e, bytes, name) => {
    const r = await saveDialog(name);
    if (r.canceled || !r.filePath) return null;
    await fsp.writeFile(r.filePath, Buffer.from(bytes));
    return r.filePath;
  });
  // Kontakt bzw. Termin (Karte) mit der Standard-App öffnen, etwa „Zum Kalender (.ics)“ – nur .vcf und .ics.
  handle('open-bytes', async (_e, bytes, name) => {
    const safe = safeName(name);
    if (!/\.(vcf|ics)$/i.test(safe)) throw new Error('Nur .vcf und .ics');
    const data = Buffer.from(bytes);
    const file = cache.file({ card: crypto.createHash('sha256').update(data).digest('hex') }, safe);
    await fsp.mkdir(path.dirname(file), { recursive: true });
    await fsp.writeFile(file, data);
    await openPath(file);
  });
  ipcMain.on('show-file', (_e, file) => {
    if (typeof file === 'string' && savedPaths.has(file)) shell.showItemInFolder(file);
  });

  // Mikrofon für Sprachnachrichten und Anrufe, Kamera und Bildschirm für Videoanrufe – nur für die
  // eigene Oberfläche (aus src/renderer, nichts Nachgeladenes); alles andere nicht. getDisplayMedia
  // kommt hier ohne Medientyp an – welcher Bildschirm, entscheidet der Nutzer (wireScreenShare).
  // „speaker-selection“: Lautsprecher bzw. Kopfhörer auflisten und wählen (Einstellungen → Audio, setSinkId).
  const ownUi = (wc, url) => (!!wc && wc === win?.webContents) || String(url || '').startsWith('file://');
  const cameraOrMic = (types) => types.length > 0 && types.every((t) => t === 'audio' || t === 'video');
  const mediaTypes = (details) => (details?.mediaTypes?.length ? details.mediaTypes : details?.mediaType ? [details.mediaType] : []);
  electronSession.defaultSession.setPermissionRequestHandler((wc, permission, callback, details) => {
    const types = mediaTypes(details);
    // Standort nur für den eigenen Punkt auf der Karte (map.js) – er bleibt auf dem Computer.
    if (permission === 'geolocation' || permission === 'speaker-selection') return callback(ownUi(wc, details?.requestingUrl));
    // Echtes Vollbild eines Videos (video.js) – ohne das bleibt der Vollbild-Knopf ohne Wirkung.
    if (permission === 'fullscreen') return callback(ownUi(wc, details?.requestingUrl || wc?.getURL()));
    // Bildschirm teilen: Electron fragt dafür eigens – was geteilt wird, wählt man danach in wireScreenShare.
    if (permission === 'display-capture') return callback(ownUi(wc, details?.requestingUrl));
    callback(permission === 'media' && ownUi(wc, details?.requestingUrl) && (types.length === 0 || cameraOrMic(types)));
  });
  electronSession.defaultSession.setPermissionCheckHandler((wc, permission, origin, details) => {
    if (permission === 'geolocation' || permission === 'speaker-selection' || permission === 'fullscreen') return ownUi(wc, details?.requestingUrl || origin);
    return permission === 'media' && ownUi(wc, details?.requestingUrl || origin) && cameraOrMic([details?.mediaType]);
  });
}

/**
 * Bildschirm teilen in Videoanrufen: getDisplayMedia der Oberfläche → ScreenPicker (main/call.js).
 * Unter macOS 15+ nimmt Electron stattdessen die Auswahl des Systems und ruft den Handler gar nicht;
 * unter Wayland zeigt desktopCapturer die des Systems, und die eigene Auswahl entfällt.
 */
function wireScreenShare() {
  screens = new ScreenPicker({
    getSources: async () => FAKE_SCREENS || desktopCapturer.getSources({ types: ['screen', 'window'], thumbnailSize: { width: 320, height: 180 }, fetchWindowIcons: true }),
    ownSource: () => (win && !win.isDestroyed() ? win.getMediaSourceId() : null),
    // Die Testquellen kommen nie vom Portal – mit ihnen gibt es die eigene Auswahl auch unter Wayland.
    wayland: !FAKE_SCREENS && isWayland(),
    ask: (request) => {
      if (!win || win.isDestroyed()) return false;
      win.webContents.send('screen-pick', request);
      return true;
    },
  });
  electronSession.defaultSession.setDisplayMediaRequestHandler((request, callback) => screens.handle(request, callback), { useSystemPicker: true });
  ipcMain.on('screen-picked', (_e, id, source) => screens.answer(Number(id), source));
}

/** Einstellungen → Proxy (renderer/proxy.js): Zustand, Speichern (gilt sofort), Verbindung zum Node testen. */
function wireProxy() {
  ipcMain.handle('proxy:state', () => proxyNet.state());
  ipcMain.handle('proxy:set', (_e, settings) => proxyNet.set(settings || {}));
  ipcMain.handle('proxy:test', (_e, settings) => proxyNet.test(settings || {}));
}

async function start() {
  texts = /^de(-|$)/i.test(app.getLocale()) ? TEXTS.de : TEXTS.en;
  store = new Store(app.getPath('userData'), codec());
  // Proxy vor allem, was ins Netz geht (Node, Weckrufe, Fenster, Updates): Sitzungen umgestellt, bevor es losgeht.
  proxyNet = new ProxyNet({ store, node: RELAY, log: (m) => console.log(m) });
  await proxyNet.attach({ app, session: electronSession });
  // Weg geändert: Die Verbindung zum Mesh-Node und ihre Tunnel laufen noch auf dem alten – sofort zu, nicht erst, wenn
  // Chromium umgestellt ist (proxynet.js reroute); sie bauen sich auf dem neuen Weg neu auf.
  proxyNet.on('route', () => server?.reconnectRelay());
  proxyNet.on('change', (st) => win?.webContents.send('proxy:state', st));
  // AppImage unter Linux: Eintrag im App-Menü, damit Dock und Fenster zusammenfinden (abschaltbar).
  // Früh, damit die Arbeitsfläche die Datei schon kennt, wenn das Fenster erscheint.
  startDesktopEntry({ store, icon: ICON, svg: ICON_SVG });
  // Beim Anmelden starten (Einstellungen → Allgemein). Ohne Fenster nur, wenn es sich wieder öffnen lässt.
  autostart = startAutostart({ store, canHide: () => !!tray || process.platform === 'darwin' });
  const identity = store.identity();
  const extra = (process.env.MESHUP_EXTRA_ADDR || '').split(',').map((s) => s.trim()).filter(Boolean);
  server = new DesktopServer({ identity, store, name: desktopName(), port: Number(process.env.MESHUP_PORT || 47475), extraAddresses: extra, appVersion: app.getVersion(), relay: RELAY, dialNode: (host, port) => proxyNet.dial(host, port) });
  // Profilbilder in Benachrichtigungen: rund ausgeschnitten vom Handy, sonst das Symbol von MeshUp.
  icons = new NotificationIcons({ nativeImage, request: (avatarId) => server.session?.request('avatar', { avatarId }), fallback: ICON });
  chatNotes = new ChatNotifications({ create: createNotification });
  const iconFor = (avatarId) => icons.get(avatarId);
  calls = new CallBridge({
    window: () => win,
    session: () => server.session,
    show: showWindow,
    texts: () => texts,
    icon: ICON,
    iconFor,
    quiet: HIDDEN || !!SHOT,
    throttle: !HIDDEN,
  });
  sos = new SosBridge({ window: () => win, show: showWindow, texts: () => texts, icon: ICON, iconFor, quiet: HIDDEN || !!SHOT });
  server.on('pairing', (p) => {
    if (process.env.MESHUP_PRINT_PAIRING) console.log(`PAIRING ${p.uri}`);
    pushState();
  });
  // Neu gekoppelt (vor dem ersten Ereignis der neuen Sitzung): Ist es ein anderes Handy als bisher, bleibt vom alten nichts.
  accountKey = store.phone?.key || null;
  server.on('paired', (session) => {
    if (accountKey && accountKey !== session.phoneKey) forgetAccount();
    accountKey = session.phoneKey;
  });
  server.on('session', (session) => {
    link = { state: 'connected', since: Date.now() };
    icons.clear();
    // Das Handy, das es eben noch vergeblich versucht hat, ist jetzt gekoppelt – kein Hinweis mehr.
    if (otherPhone?.key === session.phoneKey) otherPhone = null;
    console.log(`Verbunden mit ${session.phoneName || 'Handy'} über ${session.address} (Stufe ${session.api ?? 'unbekannt'}${session.appVersion ? `, ${session.appVersion}` : ''})`);
    waker.reset();
    clearTimeout(wakeTimer);
    wireSession(session);
    pushState();
    const chat = process.env.MESHUP_OPEN_CHAT;
    if (chat) setTimeout(() => win?.webContents.send('open-chat', chat), 1500);
  });
  server.on('closed', (session, error) => {
    if (!server.session) {
      calls.reset();
      // Verstummt (keine Lebenszeichen mehr) heißt meist: Das Handy schläft.
      link = { state: error?.code === 'SILENT' ? 'sleeping' : 'lost', since: Date.now() };
      console.log(`Verbindung zu ${session.phoneName || 'Handy'} getrennt: ${error?.message || 'vom Handy beendet'}`);
      wakeSoon(10000);
      setTimeout(pushState, RECONNECT_SHOWN_MS + 1000).unref?.();
    }
    pushState();
  });
  server.on('rejected', onRejected);
  // Push während der Verbindung ein- oder ausgeschaltet bzw. neue Adresse: „kann wecken“ neu zeigen.
  server.on('push', (session) => {
    console.log(`${session.phoneName || 'Das Handy'} hat eine neue Push-Adresse${session.push ? '' : ' (Push aus)'}`);
    pushState();
  });
  await server.start();
  if (RELAY) {
    console.log(`Auch über den Mesh-Node ${RELAY} erreichbar (Vorschau)`);
    server.startRelay().on('state', (s) => console.log(`Mesh-Node ${RELAY}: ${s}`));
  }
  // Schläft das Handy (Push-Modus), wecken, falls es sich nicht bald von selbst meldet.
  if (store.phone) wakeSoon(8000);
  // Weiter wecken, solange das Fenster offen und das Handy weg ist (wake.js verteilt die Versuche).
  setInterval(() => {
    if (!server.session && win && !win.isDestroyed() && win.isVisible()) wakePhone();
  }, 60000).unref?.();
  // Nach dem Ruhezustand: Ist die Verbindung noch da? Sonst gleich wecken.
  powerMonitor.on('resume', () => {
    if (server.session) server.session.probe();
    else wakeSoon(3000, true);
  });
  server.on('unlinked', (session) => {
    console.log(`${session.phoneName || 'Das Handy'} hat diesen Computer abgemeldet`);
    accountKey = null;
    forgetAccount();
  });
  mdns = advertise({
    name: `MeshUp ${os.hostname().replace(/\.local$/, '')}`,
    port: server.port,
    discoveryId: server.discoveryId,
    onError: (e) => console.warn('mDNS:', e?.message || e),
  });

  ipcMain.on('call-audio', (_e, bytes) => calls.sendAudio(bytes));
  ipcMain.on('call-video', (_e, fragments) => calls.sendVideo(fragments));
  ipcMain.handle('state', () => state());
  ipcMain.handle('rpc', async (_e, t, params) => {
    const session = server.session;
    if (!session) throw new Error(texts.NOT_CONNECTED);
    if (session.silentFor() > PROBE_AFTER_SILENCE_MS) session.probe();
    try {
      return await session.request(String(t), params || {});
    } catch (e) {
      throw new Error(errorMessage(e));
    }
  });
  ipcMain.handle('unlink', async () => {
    server.unlink({ notify: true });
    accountKey = null;
    // Lädt die Oberfläche neu (Anfangszustand) – sie holt sich den Zustand dann selbst.
    forgetAccount();
  });
  ipcMain.handle('refresh-pairing', async () => {
    server.rotateSecret();
    return state();
  });
  ipcMain.handle('wake-phone', async () => {
    waker.reset();
    await wakePhone({ user: true });
    return state();
  });
  ipcMain.on('open-external', (_e, url) => openExternal(String(url)));
  ipcMain.on('notify', async (_e, n) => {
    // Feed (Stufe 63, renderer/feed.js onFeedNotice): je Beitrag und Art eine Benachrichtigung (tag), die nächste ersetzt sie;
    // der Klick öffnet den Beitrag bzw. den Feed des Kontos (feed: {author, id} | {key} – die Oberfläche prüft es).
    if (n && n.feed && typeof n.feed === 'object' && n.tag) {
      const tag = String(n.tag).slice(0, 200);
      const target = { author: n.feed.author, id: n.feed.id, key: n.feed.key };
      const ticket = chatNotes.begin(tag, null);
      const icon = await icons.get(n.avatarId);
      // Knöpfe „Gefällt mir“ und „Antworten“ (Kommentar, Antwort, Erwähnung): Knöpfe kennen macOS, Windows und Linux (dort nur,
      // wenn der Benachrichtigungsdienst sie anbietet), die Direktantwort nur macOS und Windows – unter Linux öffnet
      // „Antworten“ den Beitrag. Die Oberfläche prüft, was zurückkommt (feedlogic.js noticeAction).
      const act = n.act && typeof n.act === 'object' ? n.act : null;
      const label = (v, fallback) => String(act?.labels?.[v] || fallback).slice(0, 40);
      const inline = process.platform === 'darwin' || process.platform === 'win32';
      const extra = !act
        ? {}
        : {
            actions: [{ type: 'button', text: label('like', 'Like') }, ...(inline ? [] : [{ type: 'button', text: label('reply', 'Reply') }])],
            ...(inline ? { hasReply: true, replyPlaceholder: label('hint', 'Reply') } : {}),
          };
      const note = chatNotes.show(tag, ticket, { title: String(n.title || 'MeshUp'), body: String(n.body || ''), icon, silent: !!n.silent, ...extra }, () => {
        showWindow();
        win.webContents.send('open-feed', target);
      });
      if (note && act) {
        const done = (action, show) => {
          chatNotes.close(tag);
          if (show) showWindow();
          // Ohne Fenster (macOS: geschlossen, MeshUp läuft weiter) nimmt es niemand entgegen.
          win?.webContents.send('feed-note-action', { action, target });
        };
        note.on('action', (e, index) => {
          const i = Number(e?.actionIndex ?? index);
          if (i === 0) done({ kind: 'like', like: act.like }, false);
          else done({ kind: 'reply', text: '', send: act.send }, true);
        });
        note.on('reply', (e, reply) => done({ kind: 'reply', text: String(e?.reply ?? reply ?? ''), send: act.send }, false));
      }
      return;
    }
    if (!n || !n.chat) return;
    const chat = String(n.chat);
    // Nachricht in einem Thread (Stufe 36): Der Klick öffnet ihn ({chat, thread} statt der Chat-ID).
    const thread = n.thread ? String(n.thread) : null;
    const key = n.key ? String(n.key) : null;
    const ticket = chatNotes.begin(chat, key);
    if (ticket === null) return;
    // Mit dem Profilbild des Absenders bzw. der Gruppe (Windows und Linux), sonst dem Symbol von MeshUp.
    const icon = await icons.get(n.avatarId);
    const options = { title: String(n.title || 'MeshUp'), body: String(n.body || ''), icon, silent: !!n.silent };
    chatNotes.show(
      chat,
      ticket,
      options,
      () => {
        showWindow();
        win.webContents.send('open-chat', thread ? { chat, thread } : chat);
      },
      key,
    );
  });
  // Gelesen (am Handy oder hier), stumm, abgemeldet: Benachrichtigung des Chats schließen; ohne Chat alle.
  ipcMain.on('notify-close', (_e, chat) => {
    if (chat == null) chatNotes.closeAll();
    else chatNotes.close(String(chat));
  });
  ipcMain.on('badge', (_e, count) => setBadge(count));
  wireProxy();
  wireFiles();
  wireWindow();
  wireScreenShare();

  if (process.platform === 'darwin') {
    Menu.setApplicationMenu(Menu.buildFromTemplate([{ role: 'appMenu' }, { role: 'editMenu' }, { role: 'windowMenu' }]));
  } else {
    Menu.setApplicationMenu(null);
  }
  startUpdater(() => win, { loginFor: (authInfo) => proxyNet.loginFor(authInfo) });
  createWindow();
  createTray();
}

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  // Der Autostart ruft ein schon laufendes MeshUp nicht nach vorn – nur ein Start von Hand zeigt das Fenster.
  app.on('second-instance', (_e, argv) => {
    if (!argv.includes(AUTOSTART_ARG)) showWindow();
  });
  app.whenReady().then(start).catch((e) => {
    console.error(e);
    // Ohne Fenster bliebe sonst unklar, warum MeshUp nicht startet (etwa: Schlüssel nicht lesbar).
    dialog.showErrorBox('MeshUp', String(e?.message || e));
    app.exit(1);
  });
  app.on('activate', () => {
    if (!server) return;
    if (!win) createWindow();
    // macOS: im Hintergrund gestartet – ein Klick aufs Dock öffnet das Fenster.
    else if (!win.isVisible()) showWindow();
  });
  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin' || SHOT) app.quit();
  });
  app.on('before-quit', () => {
    quitting = true;
    // Ohne MeshUp erfährt niemand mehr, was am Handy gelesen wird – keine Benachrichtigungen stehen lassen.
    chatNotes?.closeAll();
    tray?.destroy();
    tray = null;
    server?.stop();
    mdns?.stop();
    proxyNet?.stop();
  });
}
