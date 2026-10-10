'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { updaterKind, feedOptions, errorCode, FEED_URL } = require('../src/main/updater');
const pkg = require('../package.json');

test('Updates nur in AppImage, Windows-Installer und Mac-App, nicht beim Entwickeln oder abgeschaltet', () => {
  const appImage = { APPIMAGE: '/home/a/MeshUp.AppImage', APPDIR: '/tmp/.mount_MeshUpX1' };
  const linux = (env, execPath = '/tmp/.mount_MeshUpX1/meshup-desktop') => updaterKind({ platform: 'linux', env, execPath, packaged: true });
  assert.deepEqual(linux(appImage), { kind: 'appimage', reason: null });
  assert.deepEqual(updaterKind({ platform: 'win32', env: {}, packaged: true }), { kind: 'nsis', reason: null });
  assert.equal(linux({}, '/opt/MeshUp/meshup-desktop').reason, 'unsupported'); // deb, entpackt
  // aus einer anderen AppImage gestartet (geerbte Variablen): deren Datei nicht anfassen
  const vscodium = { APPIMAGE: '/home/a/VSCodium.AppImage', APPDIR: '/tmp/.mount_VSCodX2' };
  assert.equal(linux(vscodium, '/opt/MeshUp/meshup-desktop').reason, 'unsupported');
  assert.equal(linux(vscodium, '/tmp/.mount_VSCodX2-evil/meshup-desktop').reason, 'unsupported');
  // Mac: nur aus dem .app-Bündel (ob es sich selbst ersetzen darf, prüft startUpdater mit codesign).
  assert.deepEqual(updaterKind({ platform: 'darwin', env: {}, execPath: '/Applications/MeshUp.app/Contents/MacOS/MeshUp', packaged: true }), { kind: 'mac', reason: null });
  assert.equal(updaterKind({ platform: 'darwin', env: {}, execPath: '/Users/a/meshup/node_modules/electron/dist/Electron', packaged: true }).reason, 'unsupported');
  assert.equal(updaterKind({ platform: 'win32', env: {}, packaged: false }).reason, 'dev');
  assert.equal(linux({ ...appImage, MESHUP_NO_UPDATE: '1' }).reason, 'off');
  assert.equal(updaterKind({ platform: 'win32', env: { MESHUP_NO_UPDATE: '0' }, packaged: true }).kind, 'nsis');
});

test('Bezugsquelle: Nightly-Release wie in build.publish, per MESHUP_UPDATE_URL ersetzbar', () => {
  assert.deepEqual(feedOptions({}), { provider: 'generic', url: FEED_URL, useMultipleRangeRequest: false });
  assert.equal(feedOptions({ MESHUP_UPDATE_URL: 'http://127.0.0.1:8080/' }).url, 'http://127.0.0.1:8080/');
  // electron-builder schreibt daraus latest*.yml und app-update.yml – beides muss zusammenpassen.
  assert.deepEqual(pkg.build.publish, feedOptions({}));
});

test('Fehlercodes für die Oberfläche', () => {
  const error = (message, code) => Object.assign(new Error(message), { code });
  assert.equal(errorCode(error('Cannot find channel "latest-linux.yml"', 'ERR_UPDATER_CHANNEL_FILE_NOT_FOUND')), 'NO_FEED');
  assert.equal(errorCode(Object.assign(new Error('HttpError: 404 Not Found'), { statusCode: 404 })), 'NO_FEED');
  assert.equal(errorCode(new Error('Cannot download "https://git.3dns.eu/x.AppImage", status 404: Not Found')), 'NO_FEED');
  assert.equal(errorCode(new Error('net::ERR_INTERNET_DISCONNECTED')), 'OFFLINE');
  assert.equal(errorCode(error('getaddrinfo ENOTFOUND git.3dns.eu', 'ENOTFOUND')), 'OFFLINE');
  assert.equal(errorCode(error('sha512 checksum mismatch', 'ERR_CHECKSUM_MISMATCH')), 'CORRUPT');
  assert.equal(errorCode(new Error('HttpError: 502 Bad Gateway')), 'FAILED');
  assert.equal(errorCode(undefined), 'FAILED');
});

test('electron-updater erst bei der ersten Prüfung laden – nicht vor dem ersten Fenster', () => {
  const src = require('node:fs').readFileSync(require.resolve('../src/main/updater'), 'utf8');
  const create = src.indexOf('function createUpdater()');
  const load = src.indexOf("require('electron-updater')");
  assert.ok(create > 0 && load > create, 'require nur in createUpdater');
  assert.equal(src.split("require('electron-updater')").length, 2, 'nur dort');
  assert.match(src, /if \(kind && !updater\) createUpdater\(\);/);
});
