'use strict';

// Brücke zur Oberfläche: nur diese Funktionen sind dort sichtbar (kein Node, kein Dateisystem).
const { contextBridge, ipcRenderer, webUtils } = require('electron');

const on = (channel) => (cb) => {
  const listener = (_e, value) => cb(value);
  ipcRenderer.on(channel, listener);
  return () => ipcRenderer.removeListener(channel, listener);
};

/**
 * Pfade der Dateien, die hier wirklich abgelegt bzw. eingefügt wurden (pathOf). Nur sie gibt registerPaths weiter: Der
 * Hauptprozess macht daraus lesbare Kennungen – sonst könnte die Oberfläche jede Datei des Rechners lesen, deren Pfad sie nennt.
 */
const handed = new Set();

contextBridge.exposeInMainWorld('meshup', {
  state: () => ipcRenderer.invoke('state'),
  rpc: (t, params) => ipcRenderer.invoke('rpc', t, params),
  unlink: () => ipcRenderer.invoke('unlink'),
  refreshPairing: () => ipcRenderer.invoke('refresh-pairing'),
  wakePhone: () => ipcRenderer.invoke('wake-phone'),
  // Benachrichtigung zu einer Nachricht (je Chat eine, ersetzt die vorige); schließen, wenn der Chat gelesen ist (ohne Chat: alle).
  notify: (n) => ipcRenderer.send('notify', n),
  closeNotifications: (chat) => ipcRenderer.send('notify-close', chat ?? null),
  badge: (count) => ipcRenderer.send('badge', count),
  openExternal: (url) => ipcRenderer.send('open-external', url),
  onState: on('state'),
  onEvent: on('event'),
  onOpenChat: on('open-chat'),
  // Aus einer Benachrichtigung des Feeds (Stufe 63): {author, id} bzw. {key}.
  onOpenFeed: on('open-feed'),
  // Knopf an einer Benachrichtigung des Feeds: {action: {kind: 'like'|'reply', …}, target}.
  onFeedNoteAction: on('feed-note-action'),
  onFocus: on('focus'),

  // Dateien und Zwischenablage – Pfade gibt der Hauptprozess nicht heraus, nur Kennungen (files.js).
  pathOf: (file) => {
    try {
      const path = webUtils.getPathForFile(file) || '';
      if (path) handed.add(path);
      return path;
    } catch {
      return '';
    }
  },
  registerPaths: (paths) => ipcRenderer.invoke('register-paths', (Array.isArray(paths) ? paths : []).filter((p) => handed.has(p))),
  pickFiles: (opts) => ipcRenderer.invoke('pick-files', opts),
  clipboardFiles: () => ipcRenderer.invoke('clipboard-files'),
  copyImage: (bytes) => ipcRenderer.invoke('copy-image', bytes),
  copyText: (text) => ipcRenderer.invoke('copy-text', text),
  sendMedia: (args) => ipcRenderer.invoke('send-media', args),
  sendVoice: (args) => ipcRenderer.invoke('send-voice', args),
  postStoryImage: (args) => ipcRenderer.invoke('post-story-image', args),
  // Beitrag bzw. Kommentar im Feed mit Fotos oder einem Video (Stufe 62): hochladen, dann „feed“ send.
  feedPost: (args) => ipcRenderer.invoke('feed-post', args),
  // QR-Code zu einem Text als SVG-Adresse (Feed, Stufe 64: „Folge mir“-Link).
  textQr: (text) => ipcRenderer.invoke('text-qr', text),
  setProfilePhoto: (args) => ipcRenderer.invoke('set-profile-photo', args),
  // Bytes von WASM und Modellen zum Freistellen der Sticker (stickereditor.js) – die Oberfläche darf sie nicht selbst lesen.
  assetBytes: (name) => ipcRenderer.invoke('asset-bytes', name),
  // Bytes einer ausgewählten Datei (Kennung aus pickFiles) – zum Zuschneiden vor dem Senden (renderer/sendview.js).
  localBytes: (token) => ipcRenderer.invoke('local-bytes', token),
  mediaFile: (ref, name) => ipcRenderer.invoke('media-file', ref, name),
  // Bild vom Handy („media“ ohne Karte, „avatar“, „storyMedia“) über den Zwischenspeicher auf der Platte: {url, size}.
  mediaCached: (t, params) => ipcRenderer.invoke('media-cached', t, params),
  mediaCachedBytes: (t, params) => ipcRenderer.invoke('media-cached-bytes', t, params),
  mediaLocal: (ref, name) => ipcRenderer.invoke('media-local', ref, name),
  mapTile: (z, x, y) => ipcRenderer.invoke('map-tile', z, x, y),
  // Bytes einer Datei vom Handy (etwa „Bild kopieren“ bei einem Foto als Datei).
  mediaBytes: (ref, name) => ipcRenderer.invoke('media-bytes', ref, name),
  // Video abspielen, während es noch vom Handy kommt: {url, size, received, complete}; abbrechen.
  mediaStream: (ref, name) => ipcRenderer.invoke('media-stream', ref, name),
  cancelMedia: (ref, name) => ipcRenderer.invoke('media-cancel', ref, name),
  openFile: (ref, name) => ipcRenderer.invoke('open-file', ref, name),
  // cacheName: Name, unter dem die Datei schon geladen wurde (etwa zum Abspielen) – dann ohne neuen Download.
  saveFile: (ref, name, cacheName) => ipcRenderer.invoke('save-file', ref, name, cacheName),
  saveBytes: (bytes, name) => ipcRenderer.invoke('save-bytes', bytes, name),
  // Kontakt bzw. Termin (.vcf/.ics) mit der Standard-App öffnen.
  openBytes: (bytes, name) => ipcRenderer.invoke('open-bytes', bytes, name),
  showFile: (file) => ipcRenderer.send('show-file', file),
  onTransfer: on('transfer'),

  // Anrufe: Ton und Bild als einfache Nachrichten statt RPC (main/call.js). callAudio: ein Paket
  // seq | ADPCM-Block; callVideo: alle Fragmente eines Bildes; onCallMedia: (Art 'a'|'v', Absender, Bytes).
  callAudio: (bytes) => ipcRenderer.send('call-audio', bytes),
  callVideo: (fragments) => ipcRenderer.send('call-video', fragments),
  onCallMedia: (cb) => {
    const listener = (_e, kind, key, data) => cb(kind, key, data);
    ipcRenderer.on('call-media', listener);
    return () => ipcRenderer.removeListener('call-media', listener);
  },
  // Bildschirm teilen: Der Hauptprozess fragt, welche Quelle ({id, sources}); Antwort mit deren
  // Kennung oder null (abgebrochen).
  onScreenPick: on('screen-pick'),
  screenPicked: (id, source) => ipcRenderer.send('screen-picked', id, source),
});

// Eigene Titelleiste (renderer/titlebar.js): Fensterknöpfe, Maximiert-Zustand und das gewählte Design fürs Fenster.
contextBridge.exposeInMainWorld('meshupWindow', {
  platform: process.platform,
  minimize: () => ipcRenderer.send('window:minimize'),
  toggleMaximize: () => ipcRenderer.send('window:maximize'),
  close: () => ipcRenderer.send('window:close'),
  isMaximized: () => ipcRenderer.invoke('window:maximized'),
  onMaximized: on('window:maximized'),
  // macOS: Vollbild (ohne Ampelknöpfe).
  isFullScreen: () => ipcRenderer.invoke('window:fullscreen'),
  onFullScreen: on('window:fullscreen'),
  setTheme: (choice) => ipcRenderer.send('window:theme', choice),
  // Bildschirm an lassen (Status ansehen) – powerSaveBlocker im Hauptprozess.
  keepAwake: (on) => ipcRenderer.send('window:awake', !!on),
});

// Updates: Hauptprozess in main/updater.js, Anzeige in renderer/update.js.
contextBridge.exposeInMainWorld('meshupUpdate', {
  state: () => ipcRenderer.invoke('update:state'),
  check: () => ipcRenderer.invoke('update:check'),
  install: () => ipcRenderer.invoke('update:install'),
  onState: on('update:state'),
});

// „Im App-Menü anzeigen“ (Linux-AppImage): Hauptprozess in main/desktopentry.js, Menüeintrag in renderer/desktopentry.js.
contextBridge.exposeInMainWorld('meshupDesktopEntry', {
  state: () => ipcRenderer.invoke('desktop-entry:state'),
  set: (enabled) => ipcRenderer.invoke('desktop-entry:set', !!enabled),
});

// Proxy (nur am Computer): Hauptprozess in main/proxynet.js, Seite in renderer/proxy.js.
contextBridge.exposeInMainWorld('meshupProxy', {
  state: () => ipcRenderer.invoke('proxy:state'),
  set: (settings) => ipcRenderer.invoke('proxy:set', settings),
  test: (settings) => ipcRenderer.invoke('proxy:test', settings),
  onState: on('proxy:state'),
});

// „Beim Anmelden starten“ und „Im Infobereich starten“: Hauptprozess in main/autostart.js, Schalter in renderer/autostart.js.
contextBridge.exposeInMainWorld('meshupAutostart', {
  state: () => ipcRenderer.invoke('autostart:state'),
  set: (enabled) => ipcRenderer.invoke('autostart:set', !!enabled),
  setBackground: (on) => ipcRenderer.invoke('autostart:background', !!on),
});
