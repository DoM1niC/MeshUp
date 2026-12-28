'use strict';

// Brücke zur Oberfläche (src/preload.js): registerPaths gibt nur Pfade weiter, die aus einer hier abgelegten Datei stammen.
const test = require('node:test');
const assert = require('node:assert/strict');
const Module = require('node:module');

test('registerPaths: nur Pfade wirklich abgelegter Dateien – nicht jeder, den die Oberfläche nennt', async (t) => {
  const calls = [];
  let api = null;
  const electron = {
    contextBridge: { exposeInMainWorld: (name, value) => name === 'meshup' && (api = value) },
    ipcRenderer: { invoke: async (channel, ...args) => calls.push([channel, ...args]), send: () => {}, on: () => {}, removeListener: () => {} },
    webUtils: { getPathForFile: (file) => file.path || '' },
  };
  const load = Module._load;
  t.mock.method(Module, '_load', (request, ...rest) => (request === 'electron' ? electron : Reflect.apply(load, Module, [request, ...rest])));
  require('../src/preload');

  await api.registerPaths(['/home/ich/.ssh/id_ed25519']);
  assert.deepEqual(calls.pop(), ['register-paths', []]);
  assert.equal(api.pathOf({ path: '/tmp/foto.jpg' }), '/tmp/foto.jpg');
  assert.equal(api.pathOf({}), '', 'eingefügtes Bild ohne Datei');
  await api.registerPaths(['/tmp/foto.jpg', '/home/ich/.ssh/id_ed25519', '']);
  assert.deepEqual(calls.pop(), ['register-paths', ['/tmp/foto.jpg']]);
  await api.registerPaths(null);
  assert.deepEqual(calls.pop(), ['register-paths', []]);
});
