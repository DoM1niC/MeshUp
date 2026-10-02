'use strict';

// Brücke zur Oberfläche: nur diese Funktionen sind dort sichtbar (kein Node, kein Dateisystem).
const { contextBridge, ipcRenderer, webUtils } = require('electron');

const on = (channel) => (cb) => {
  const listener = (_e, value) => cb(value);
  ipcRenderer.on(channel, listener);
  return () => ipcRenderer.removeListener(channel, listener);
};

contextBridge.exposeInMainWorld('meshup', {
  state: () => ipcRenderer.invoke('state'),
  rpc: (t, params) => ipcRenderer.invoke('rpc', t, params),
  unlink: () => ipcRenderer.invoke('unlink'),
  refreshPairing: () => ipcRenderer.invoke('refresh-pairing'),
  notify: (n) => ipcRenderer.send('notify', n),
  badge: (count) => ipcRenderer.send('badge', count),
  openExternal: (url) => ipcRenderer.send('open-external', url),
  onState: on('state'),
  onEvent: on('event'),
  onOpenChat: on('open-chat'),
  onFocus: on('focus'),

  // Dateien und Zwischenablage – Pfade gibt der Hauptprozess nicht heraus, nur Kennungen (files.js).
  pathOf: (file) => {
    try {
      return webUtils.getPathForFile(file) || '';
    } catch {
      return '';
    }
  },
  registerPaths: (paths) => ipcRenderer.invoke('register-paths', paths),
  pickFiles: (opts) => ipcRenderer.invoke('pick-files', opts),
  clipboardFiles: () => ipcRenderer.invoke('clipboard-files'),
  copyImage: (bytes) => ipcRenderer.invoke('copy-image', bytes),
  copyText: (text) => ipcRenderer.invoke('copy-text', text),
  sendMedia: (args) => ipcRenderer.invoke('send-media', args),
  sendVoice: (args) => ipcRenderer.invoke('send-voice', args),
  postStoryImage: (args) => ipcRenderer.invoke('post-story-image', args),
  mediaFile: (ref, name) => ipcRenderer.invoke('media-file', ref, name),
  openFile: (ref, name) => ipcRenderer.invoke('open-file', ref, name),
  saveFile: (ref, name) => ipcRenderer.invoke('save-file', ref, name),
  saveBytes: (bytes, name) => ipcRenderer.invoke('save-bytes', bytes, name),
  showFile: (file) => ipcRenderer.send('show-file', file),
  onTransfer: on('transfer'),
});

// Updates: Hauptprozess in main/updater.js, Anzeige in renderer/update.js.
contextBridge.exposeInMainWorld('meshupUpdate', {
  state: () => ipcRenderer.invoke('update:state'),
  check: () => ipcRenderer.invoke('update:check'),
  install: () => ipcRenderer.invoke('update:install'),
  onState: on('update:state'),
});
