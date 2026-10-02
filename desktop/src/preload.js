'use strict';

// Brücke zur Oberfläche: nur diese Funktionen sind dort sichtbar (kein Node, kein Dateisystem).
const { contextBridge, ipcRenderer } = require('electron');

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
});
