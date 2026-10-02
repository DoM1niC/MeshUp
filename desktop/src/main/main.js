'use strict';

/**
 * MeshUp am Computer. Die Chats liegen auf dem Handy; dieses Programm lauscht im lokalen Netz,
 * das Handy verbindet sich Noise-verschlüsselt und beantwortet Anfragen (Chats, Nachrichten,
 * Senden). Gekoppelt wird per QR-Code, den das Handy unter „Verknüpfte Geräte“ scannt.
 */
const path = require('node:path');
const os = require('node:os');
const fs = require('node:fs');
const { app, BrowserWindow, ipcMain, Menu, Notification, safeStorage, shell, nativeTheme } = require('electron');
const QRCode = require('qrcode');
const { Store } = require('./store');
const { DesktopServer } = require('./link');
const { advertise } = require('./mdns');

const ICON = path.join(__dirname, '..', 'assets', 'icon.png');
// Testhilfen: Fenster unsichtbar lassen, nach ein paar Sekunden ein Bildschirmfoto speichern und
// beenden; eigener Datenordner; Kopplungs-Link ausgeben; einen Chat nach dem Verbinden öffnen.
const SHOT = process.env.MESHUP_SCREENSHOT || null;
if (process.env.MESHUP_DATA_DIR) app.setPath('userData', process.env.MESHUP_DATA_DIR);

let store;
let server;
let mdns;
let win = null;
let qrCache = { uri: null, svg: null };

// Meldungen aus dem Hauptprozess, die in der Oberfläche landen; Codes wie in link.js. Sprache wie
// in der Oberfläche (i18n.js): Deutsch bei deutschem System, sonst Englisch.
const TEXTS = {
  en: {
    NOT_CONNECTED: 'Phone not connected',
    NO_RESPONSE: 'Your phone isn’t responding',
    DISCONNECTED: 'Connection to your phone was lost',
    TOO_LARGE: 'Message too large',
    PHONE_ERROR: 'Something went wrong on your phone',
  },
  de: {
    NOT_CONNECTED: 'Handy nicht verbunden',
    NO_RESPONSE: 'Das Handy antwortet nicht',
    DISCONNECTED: 'Verbindung zum Handy getrennt',
    TOO_LARGE: 'Nachricht zu groß',
    PHONE_ERROR: 'Fehler auf dem Handy',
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
    },
  });
  win.webContents.setWindowOpenHandler(({ url }) => {
    openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.on('focus', () => win.webContents.send('focus', true));
  win.on('blur', () => win.webContents.send('focus', false));
  win.on('closed', () => {
    win = null;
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
  } else {
    win.once('ready-to-show', () => win.show());
  }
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
  session.on('event', (m) => win?.webContents.send('event', m));
}

async function start() {
  texts = /^de(-|$)/i.test(app.getLocale()) ? TEXTS.de : TEXTS.en;
  store = new Store(app.getPath('userData'), codec());
  const identity = store.identity();
  const extra = (process.env.MESHUP_EXTRA_ADDR || '').split(',').map((s) => s.trim()).filter(Boolean);
  server = new DesktopServer({ identity, store, name: desktopName(), port: Number(process.env.MESHUP_PORT || 47475), extraAddresses: extra });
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
  server.on('closed', () => pushState());
  server.on('rejected', (e) => console.warn('Verbindung abgelehnt:', e.message));
  await server.start();
  mdns = advertise({
    name: `MeshUp ${os.hostname().replace(/\.local$/, '')}`,
    port: server.port,
    discoveryId: server.discoveryId,
    onError: (e) => console.warn('mDNS:', e?.message || e),
  });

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
      if (!win) createWindow();
      win.show();
      win.focus();
      if (n.chat) win.webContents.send('open-chat', String(n.chat));
    });
    note.show();
  });
  ipcMain.on('badge', (_e, count) => app.setBadgeCount(Math.max(0, Number(count) || 0)));

  if (process.platform === 'darwin') {
    Menu.setApplicationMenu(Menu.buildFromTemplate([{ role: 'appMenu' }, { role: 'editMenu' }, { role: 'windowMenu' }]));
  } else {
    Menu.setApplicationMenu(null);
  }
  createWindow();
}

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (!win) return createWindow();
    if (win.isMinimized()) win.restore();
    win.show();
    win.focus();
    return undefined;
  });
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
    server?.stop();
    mdns?.stop();
  });
}
