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
const { app, BrowserWindow, clipboard, desktopCapturer, dialog, ipcMain, Menu, Notification, protocol, safeStorage, session: electronSession, shell, nativeTheme } = require('electron');
const QRCode = require('qrcode');
const { Store } = require('./store');
const { DesktopServer } = require('./link');
const { advertise } = require('./mdns');
const files = require('./files');
const { AppTray } = require('./tray');
const { startUpdater } = require('./updater');
const { CallBridge, ScreenPicker } = require('./call');
const { SosBridge } = require('./sos');

files.registerScheme();

const ICON = path.join(__dirname, '..', 'assets', 'icon.png');
// Testhilfen: Fenster unsichtbar lassen, nach ein paar Sekunden ein Bildschirmfoto speichern und
// beenden; eigener Datenordner; Kopplungs-Link ausgeben; einen Chat nach dem Verbinden öffnen.
const SHOT = process.env.MESHUP_SCREENSHOT || null;
// Für automatische Tests: Fenster nie zeigen (Steuerung über --remote-debugging-port).
const HIDDEN = !!process.env.MESHUP_HIDDEN;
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
let tray = null;
let quitting = false;
let calls = null;
let screens = null;
let sos = null;

// Meldungen aus dem Hauptprozess, die in der Oberfläche landen; Codes wie in link.js. Sprache wie
// in der Oberfläche (i18n.js): Deutsch bei deutschem System, sonst Englisch.
const TEXTS = {
  en: {
    NOT_CONNECTED: 'Phone not connected',
    NO_RESPONSE: 'Your phone isn’t responding',
    DISCONNECTED: 'Connection to your phone was lost',
    TOO_LARGE: 'Message too large',
    PHONE_ERROR: 'Something went wrong on your phone',
    FILE_INCOMPLETE: 'The file is still being downloaded to your phone — try again in a moment',
    FILE_GONE: 'File no longer available',
    MEDIA: 'Photos and videos',
    TRAY_OPEN: 'Open MeshUp',
    TRAY_QUIT: 'Quit MeshUp',
    TRAY_UNREAD: { one: '{count} unread message', other: '{count} unread messages' },
    TRAY_HINT_TITLE: 'MeshUp keeps running',
    TRAY_HINT_BODY: 'You’ll still get new messages. Open MeshUp again from the icon in the notification area.',
    CALL_VOICE: 'Incoming voice call',
    CALL_VIDEO: 'Incoming video call',
    CALL_GROUP: 'Incoming group call',
    CALL_GROUP_FROM: 'Group call from {name}',
    CALL_GROUP_VIDEO: 'Incoming group video call',
    CALL_GROUP_VIDEO_FROM: 'Group video call from {name}',
    SOS_TITLE: '🆘 Emergency alert from {name}',
    SOS_BODY: 'Needs help',
  },
  de: {
    NOT_CONNECTED: 'Handy nicht verbunden',
    NO_RESPONSE: 'Das Handy antwortet nicht',
    DISCONNECTED: 'Verbindung zum Handy getrennt',
    TOO_LARGE: 'Nachricht zu groß',
    PHONE_ERROR: 'Fehler auf dem Handy',
    FILE_INCOMPLETE: 'Die Datei wird gerade aufs Handy geladen – gleich noch einmal versuchen',
    FILE_GONE: 'Datei nicht mehr verfügbar',
    MEDIA: 'Fotos und Videos',
    TRAY_OPEN: 'MeshUp öffnen',
    TRAY_QUIT: 'MeshUp beenden',
    TRAY_UNREAD: { one: '{count} ungelesene Nachricht', other: '{count} ungelesene Nachrichten' },
    TRAY_HINT_TITLE: 'MeshUp läuft weiter',
    TRAY_HINT_BODY: 'Neue Nachrichten kommen weiter an. Öffnen lässt sich MeshUp wieder über das Symbol im Infobereich.',
    CALL_VOICE: 'Eingehender Sprachanruf',
    CALL_VIDEO: 'Eingehender Videoanruf',
    CALL_GROUP: 'Eingehender Gruppenanruf',
    CALL_GROUP_FROM: 'Gruppenanruf von {name}',
    CALL_GROUP_VIDEO: 'Eingehender Gruppen-Videoanruf',
    CALL_GROUP_VIDEO_FROM: 'Gruppen-Videoanruf von {name}',
    SOS_TITLE: '🆘 Notruf von {name}',
    SOS_BODY: 'Braucht Hilfe',
  },
};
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

async function state() {
  const pairing = server.pairing();
  const session = server.session;
  return {
    name: server.name,
    paired: !!store.phone,
    phone: store.phone,
    connected: !!session,
    // Anrufe über den Computer, wenn das Handy sie im Hello anbietet (ältere App: 0, keine Knöpfe),
    // und ein laufender Anruf für ein neues Fenster.
    calls: session ? session.calls : 0,
    call: session ? calls.snapshot() : null,
    pairing: { ...pairing, qr: await qrSvg(pairing.uri) },
    port: server.port,
  };
}

async function pushState() {
  if (!win || win.isDestroyed()) return;
  win.webContents.send('state', await state());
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
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#0b141a' : '#f0f2f5',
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
  win.on('focus', () => win.webContents.send('focus', true));
  win.on('blur', () => win.webContents.send('focus', false));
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
    win.once('ready-to-show', () => win.show());
  }
}

function showWindow() {
  if (!win) createWindow();
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

function plural(text, count) {
  const form = typeof text === 'string' ? text : text[new Intl.PluralRules(texts === TEXTS.de ? 'de' : 'en').select(count)] || text.other;
  return form.replace('{count}', String(count));
}

/** Windows und Linux: Symbol im Infobereich (nicht bei Testläufen mit Bildschirmfoto). */
function createTray() {
  if (process.platform === 'darwin' || SHOT || process.env.MESHUP_NO_TRAY) return;
  try {
    tray = new AppTray({
      icon: ICON,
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
  new Notification({ title: texts.TRAY_HINT_TITLE, body: texts.TRAY_HINT_BODY, icon: ICON, silent: true }).show();
}

function openExternal(url) {
  try {
    const u = new URL(url);
    if (u.protocol === 'https:' || u.protocol === 'http:') shell.openExternal(u.toString());
  } catch {
    // keine gültige Adresse
  }
}

function wireSession(session) {
  session.on('event', (m) => {
    // Ton und Bild eines Anrufs gehen auf eigenem Weg in die Oberfläche (main/call.js).
    if (calls.onEvent(m)) return;
    // Neuer Notruf: Fenster zeigen, blinken, Systembenachrichtigung (main/sos.js) – angezeigt wird er in der Oberfläche.
    sos.onEvent(m);
    win?.webContents.send('event', m);
  });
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
  return String(name || 'file').replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').slice(0, 120) || 'file';
}

/**
 * Dateien, Zwischenablage und Medien. Pfade bleiben im Hauptprozess; die Oberfläche bekommt
 * Kennungen und meshup-media:-Adressen (siehe files.js).
 */
function wireFiles() {
  cache = new files.MediaCache(files.cacheDir());
  cache.prune().catch(() => {});
  streams = new files.MediaStreams(cache, transferEvent);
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

  handle('send-media', async (_e, { chat, items, quality, replyTo }) => {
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
      uploaded.push({ upload: r.upload, size: r.size, name: it.name, mime: it.mime, as: it.as, caption: it.caption || null });
    }
    transferEvent({ chat, kind: 'upload', done: true });
    return session.request('sendMedia', { chat, quality, replyTo: replyTo || null, items: uploaded });
  });
  handle('send-voice', async (_e, { chat, bytes, durationMs, waveform, replyTo }) => {
    const session = phone();
    const r = await files.upload(session, { bytes, name: 'voice.webm' });
    return session.request('sendVoice', { chat, upload: r.upload, size: r.size, durationMs, waveform, replyTo: replyTo || null }, 60000);
  });
  handle('post-story-image', async (_e, { token, bytes, name, caption }) => {
    const session = phone();
    const file = token ? local.path(token) : null;
    const r = await files.upload(session, file ? { path: file, name } : { bytes, name: name || 'status.png' });
    return session.request('storyPost', { upload: r.upload, size: r.size, caption: caption || null }, 60000);
  });

  handle('media-file', async (_e, ref, name) => {
    const token = local.add(await cached(ref, name));
    return { url: local.url(token) };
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
  handle('open-file', async (_e, ref, name) => {
    const error = await shell.openPath(await cached(ref, name));
    if (error) throw new Error(error);
  });
  handle('save-file', async (_e, ref, name) => {
    const r = await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('downloads'), safeName(name)) });
    if (r.canceled || !r.filePath) return null;
    const file = cache.file(ref, name);
    if ((await cache.has(file)) || streams.isRunning(ref, name)) {
      await fsp.copyFile(await cached(ref, name), r.filePath);
    } else {
      await files.download(phone(), ref, r.filePath, (received, total) => transferEvent({ ref, kind: 'download', received, total }));
      transferEvent({ ref, kind: 'download', done: true });
    }
    return r.filePath;
  });
  handle('save-bytes', async (_e, bytes, name) => {
    const r = await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('downloads'), safeName(name)) });
    if (r.canceled || !r.filePath) return null;
    await fsp.writeFile(r.filePath, Buffer.from(bytes));
    return r.filePath;
  });
  ipcMain.on('show-file', (_e, file) => {
    if (typeof file === 'string' && file) shell.showItemInFolder(file);
  });

  // Mikrofon für Sprachnachrichten und Anrufe, Kamera und Bildschirm für Videoanrufe – nur für die
  // eigene Oberfläche (aus src/renderer, nichts Nachgeladenes); alles andere nicht. getDisplayMedia
  // kommt hier ohne Medientyp an – welcher Bildschirm, entscheidet der Nutzer (wireScreenShare).
  const ownUi = (wc, url) => (!!wc && wc === win?.webContents) || String(url || '').startsWith('file://');
  const cameraOrMic = (types) => types.length > 0 && types.every((t) => t === 'audio' || t === 'video');
  const mediaTypes = (details) => (details?.mediaTypes?.length ? details.mediaTypes : details?.mediaType ? [details.mediaType] : []);
  electronSession.defaultSession.setPermissionRequestHandler((wc, permission, callback, details) => {
    const types = mediaTypes(details);
    callback(permission === 'media' && ownUi(wc, details?.requestingUrl) && (types.length === 0 || cameraOrMic(types)));
  });
  electronSession.defaultSession.setPermissionCheckHandler((wc, permission, origin, details) => permission === 'media' && ownUi(wc, details?.requestingUrl || origin) && cameraOrMic([details?.mediaType]));
}

/**
 * Bildschirm teilen in Videoanrufen: getDisplayMedia der Oberfläche → ScreenPicker (main/call.js).
 * Unter macOS 15+ nimmt Electron stattdessen die Auswahl des Systems und ruft den Handler gar nicht.
 */
function wireScreenShare() {
  screens = new ScreenPicker({
    getSources: async () => FAKE_SCREENS || desktopCapturer.getSources({ types: ['screen', 'window'], thumbnailSize: { width: 320, height: 180 }, fetchWindowIcons: true }),
    ownSource: () => (win && !win.isDestroyed() ? win.getMediaSourceId() : null),
    ask: (request) => {
      if (!win || win.isDestroyed()) return false;
      win.webContents.send('screen-pick', request);
      return true;
    },
  });
  electronSession.defaultSession.setDisplayMediaRequestHandler((request, callback) => screens.handle(request, callback), { useSystemPicker: true });
  ipcMain.on('screen-picked', (_e, id, source) => screens.answer(Number(id), source));
}

async function start() {
  texts = /^de(-|$)/i.test(app.getLocale()) ? TEXTS.de : TEXTS.en;
  store = new Store(app.getPath('userData'), codec());
  const identity = store.identity();
  const extra = (process.env.MESHUP_EXTRA_ADDR || '').split(',').map((s) => s.trim()).filter(Boolean);
  server = new DesktopServer({ identity, store, name: desktopName(), port: Number(process.env.MESHUP_PORT || 47475), extraAddresses: extra });
  calls = new CallBridge({
    window: () => win,
    session: () => server.session,
    show: showWindow,
    texts: () => texts,
    icon: ICON,
    quiet: HIDDEN || !!SHOT,
    throttle: !HIDDEN,
  });
  sos = new SosBridge({ window: () => win, show: showWindow, texts: () => texts, icon: ICON, quiet: HIDDEN || !!SHOT });
  server.on('pairing', (p) => {
    if (process.env.MESHUP_PRINT_PAIRING) console.log(`PAIRING ${p.uri}`);
    pushState();
  });
  server.on('session', (session) => {
    wireSession(session);
    pushState();
    const chat = process.env.MESHUP_OPEN_CHAT;
    if (chat) setTimeout(() => win?.webContents.send('open-chat', chat), 1500);
  });
  server.on('closed', () => {
    if (!server.session) calls.reset();
    pushState();
  });
  server.on('rejected', (e) => console.warn('Verbindung abgelehnt:', e.message));
  await server.start();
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
    try {
      return await session.request(String(t), params || {});
    } catch (e) {
      throw new Error(errorMessage(e));
    }
  });
  ipcMain.handle('unlink', async () => {
    server.unlink();
    await pushState();
  });
  ipcMain.handle('refresh-pairing', async () => {
    server.rotateSecret();
    return state();
  });
  ipcMain.on('open-external', (_e, url) => openExternal(String(url)));
  ipcMain.on('notify', (_e, n) => {
    if (!Notification.isSupported() || !n) return;
    const note = new Notification({ title: String(n.title || 'MeshUp'), body: String(n.body || ''), icon: ICON, silent: !!n.silent });
    note.on('click', () => {
      showWindow();
      if (n.chat) win.webContents.send('open-chat', String(n.chat));
    });
    note.show();
  });
  ipcMain.on('badge', (_e, count) => {
    const n = Math.max(0, Number(count) || 0);
    app.setBadgeCount(n);
    tray?.setUnread(n);
    tray?.applyOverlay(win);
  });
  wireFiles();
  wireScreenShare();

  if (process.platform === 'darwin') {
    Menu.setApplicationMenu(Menu.buildFromTemplate([{ role: 'appMenu' }, { role: 'editMenu' }, { role: 'windowMenu' }]));
  } else {
    Menu.setApplicationMenu(null);
  }
  startUpdater(() => win);
  createWindow();
  createTray();
}

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => showWindow());
  app.whenReady().then(start).catch((e) => {
    console.error(e);
    app.exit(1);
  });
  app.on('activate', () => {
    if (!win && server) createWindow();
  });
  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin' || SHOT) app.quit();
  });
  app.on('before-quit', () => {
    quitting = true;
    tray?.destroy();
    tray = null;
    server?.stop();
    mdns?.stop();
  });
}
