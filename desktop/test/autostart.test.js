'use strict';

// Autostart (src/main/autostart.js) – die Linux-Datei immer in einem temporären XDG_CONFIG_HOME, nie in ~/.config.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const scratch = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-autostart-'));
// Sicherheitsnetz: Was hier doch auf process.env zurückgreift, landet ebenfalls im Temp-Ordner.
process.env.XDG_CONFIG_HOME = scratch;
test.after(() => fs.rmSync(scratch, { recursive: true, force: true }));

const { plan, autostartEntry, xdgState, xdgSet, xdgRefresh, applyDefault, launchedAtLogin, configHome, entryFile, isActive, ARG, SETTING_DEFAULT } = require('../src/main/autostart');
const { Store } = require('../src/main/store');

let n = 0;
const freshBase = () => fs.mkdtempSync(path.join(scratch, `home${++n}-`));
/** Wert eines Schlüssels aus [Desktop Entry]. */
const key = (text, name) => text.split('\n').find((l) => l.startsWith(`${name}=`))?.slice(name.length + 1);

const appImageEnv = { APPIMAGE: '/home/a/Apps/MeshUp.AppImage', APPDIR: '/tmp/.mount_MeshUpX1' };
const ownExec = '/tmp/.mount_MeshUpX1/meshup';
const debExec = '/opt/MeshUp/meshup';
const devExec = '/x/node_modules/electron/dist/electron';

test('Linux: AppImage trägt ihren eigenen Pfad ein, deb das Programm – nie den Einhängepunkt', () => {
  assert.deepEqual(plan({ platform: 'linux', env: appImageEnv, execPath: ownExec }), { kind: 'xdg', exec: appImageEnv.APPIMAGE });
  assert.deepEqual(plan({ platform: 'linux', env: {}, execPath: debExec }), { kind: 'xdg', exec: debExec });
  // deb, aus dem Terminal von VSCodium (selbst eine AppImage) gestartet: geerbte Variablen spielen keine Rolle
  const vscodium = { APPIMAGE: '/home/a/VSCodium.AppImage', APPDIR: '/tmp/.mount_VSCodX2' };
  assert.deepEqual(plan({ platform: 'linux', env: vscodium, execPath: debExec }), { kind: 'xdg', exec: debExec });
  // AppImage ohne gültige APPIMAGE: der Pfad unter /tmp/.mount_… verschwindet beim Beenden
  assert.equal(plan({ platform: 'linux', env: { APPDIR: appImageEnv.APPDIR }, execPath: ownExec }).kind, null);
  assert.equal(plan({ platform: 'linux', env: { ...appImageEnv, APPIMAGE: 'MeshUp.AppImage' }, execPath: ownExec }).kind, null);
  // npm start: kein Schalter
  assert.deepEqual(plan({ platform: 'linux', env: {}, execPath: devExec, packaged: false }), { kind: null, reason: 'dev' });
});

test('Windows und macOS: Anmeldeobjekt des Systems, aber nicht beim Entwickeln', () => {
  assert.deepEqual(plan({ platform: 'win32', env: {}, execPath: 'C:\\MeshUp\\MeshUp.exe' }), { kind: 'login-item' });
  assert.deepEqual(plan({ platform: 'darwin', env: {}, execPath: '/Applications/MeshUp.app/Contents/MacOS/MeshUp' }), { kind: 'login-item' });
  assert.equal(plan({ platform: 'win32', env: {}, execPath: 'C:\\x\\electron.exe', packaged: false }).reason, 'dev');
  assert.equal(plan({ platform: 'freebsd', env: {} }).reason, 'platform');
});

test('Testläufe schreiben nichts – außer mit Testhilfe und eigenem, absolutem XDG_CONFIG_HOME', () => {
  assert.deepEqual(plan({ platform: 'linux', env: { ...appImageEnv, MESHUP_HIDDEN: '1' }, execPath: ownExec }), { kind: null, reason: 'test' });
  assert.equal(plan({ platform: 'win32', env: { MESHUP_SCREENSHOT: '/tmp/s.png' } }).reason, 'test');
  const forced = { MESHUP_HIDDEN: '1', MESHUP_AUTOSTART_TEST: '1', XDG_CONFIG_HOME: '/tmp/x', MESHUP_AUTOSTART_EXEC: '/tmp/x/MeshUp.AppImage' };
  assert.deepEqual(plan({ platform: 'linux', env: forced, execPath: devExec, packaged: false }), { kind: 'xdg', exec: forced.MESHUP_AUTOSTART_EXEC });
  assert.equal(plan({ platform: 'linux', env: { ...forced, XDG_CONFIG_HOME: undefined }, execPath: devExec, packaged: false }).kind, null);
  assert.equal(plan({ platform: 'linux', env: { ...forced, XDG_CONFIG_HOME: 'rel' }, execPath: devExec, packaged: false }).kind, null);
  assert.equal(plan({ platform: 'linux', env: { ...forced, MESHUP_AUTOSTART_EXEC: 'MeshUp' }, execPath: devExec, packaged: false }).kind, null);
});

test('XDG_CONFIG_HOME: absolut gilt, relativ oder leer → ~/.config', () => {
  assert.equal(configHome({ XDG_CONFIG_HOME: '/srv/cfg', HOME: '/home/a' }), '/srv/cfg');
  assert.equal(configHome({ XDG_CONFIG_HOME: 'cfg', HOME: '/home/a' }), '/home/a/.config');
  assert.equal(configHome({ XDG_CONFIG_HOME: '', HOME: '/home/a' }), '/home/a/.config');
  assert.equal(entryFile('/home/a/.config'), '/home/a/.config/autostart/meshup.desktop');
});

test('Autostart-Datei: startet mit --autostart, ohne Sanduhr, passend zum Fenster', () => {
  const text = autostartEntry('/home/a/My Apps/MeshUp "1" $x.AppImage');
  assert.equal(key(text, 'Exec'), String.raw`"/home/a/My Apps/MeshUp \\"1\\" \\$x.AppImage" --autostart`);
  assert.equal(key(text, 'TryExec'), '/home/a/My Apps/MeshUp "1" $x.AppImage');
  assert.equal(key(text, 'StartupWMClass'), 'meshup');
  assert.equal(key(text, 'Icon'), 'meshup');
  assert.equal(key(text, 'StartupNotify'), 'false');
  assert.equal(key(text, 'X-GNOME-Autostart-enabled'), 'true');
  assert.equal(key(text, 'X-MeshUp-Autostart'), 'true');
  assert.equal(key(text, 'Hidden'), undefined);
  assert.equal(ARG, '--autostart');
});

test('desktop-file-validate ist mit der Autostart-Datei zufrieden', (t) => {
  const file = path.join(freshBase(), 'meshup.desktop');
  fs.writeFileSync(file, autostartEntry('/opt/MeshUp/meshup'));
  try {
    assert.equal(execFileSync('desktop-file-validate', [file], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim(), '');
  } catch (e) {
    if (e.code === 'ENOENT') return t.skip('desktop-file-validate nicht installiert');
    throw new Error(String(e.stdout || e.message));
  }
});

test('Ein, aus, zweimal harmlos – Datei 0644, nur bei Änderungen geschrieben', async () => {
  const base = freshBase();
  const exec = '/home/a/MeshUp.AppImage';
  assert.deepEqual(await xdgState({ base }), { enabled: false, foreign: false });
  assert.equal(await xdgSet({ base, exec, enabled: false }), 'absent');
  assert.equal(await xdgSet({ base, exec, enabled: true }), 'written');
  assert.equal(fs.readFileSync(entryFile(base), 'utf8'), autostartEntry(exec));
  assert.equal(fs.statSync(entryFile(base)).mode & 0o777, 0o644);
  assert.deepEqual(await xdgState({ base }), { enabled: true, foreign: false });
  assert.equal(await xdgSet({ base, exec, enabled: true }), 'unchanged');
  assert.deepEqual(fs.readdirSync(path.dirname(entryFile(base))), ['meshup.desktop'], 'keine Reste vom Schreiben');
  assert.equal(await xdgSet({ base, exec, enabled: false }), 'removed');
  assert.equal(fs.existsSync(entryFile(base)), false);
  assert.equal(await xdgSet({ base, exec, enabled: false }), 'absent');
});

test('Beim Start: verschobene AppImage nachziehen – aber nur, wenn der Autostart an ist', async () => {
  const base = freshBase();
  assert.equal(await xdgRefresh({ base, exec: '/neu/MeshUp.AppImage' }), 'unchanged');
  assert.equal(fs.existsSync(entryFile(base)), false, 'aus bleibt aus');
  await xdgSet({ base, exec: '/alt/MeshUp.AppImage', enabled: true });
  assert.equal(await xdgRefresh({ base, exec: '/alt/MeshUp.AppImage' }), 'unchanged');
  assert.equal(await xdgRefresh({ base, exec: '/neu/MeshUp.AppImage' }), 'written');
  assert.equal(key(fs.readFileSync(entryFile(base), 'utf8'), 'TryExec'), '/neu/MeshUp.AppImage');
});

test('In der Arbeitsfläche abgeschaltet (KDE Hidden=true, GNOME …enabled=false) gilt als aus; Einschalten schreibt neu', async () => {
  assert.equal(isActive(autostartEntry('/x')), true);
  for (const off of ['Hidden=true', 'X-GNOME-Autostart-enabled=false']) {
    const base = freshBase();
    await xdgSet({ base, exec: '/x', enabled: true });
    const file = entryFile(base);
    const text = fs.readFileSync(file, 'utf8').replace('X-GNOME-Autostart-enabled=true\n', '');
    fs.writeFileSync(file, `${text}${off}\n`);
    assert.equal(isActive(fs.readFileSync(file, 'utf8')), false, off);
    assert.deepEqual(await xdgState({ base }), { enabled: false, foreign: false }, off);
    assert.equal(await xdgRefresh({ base, exec: '/y' }), 'unchanged', `${off}: Start schaltet nicht wieder ein`);
    assert.equal(await xdgSet({ base, exec: '/x', enabled: true }), 'written', off);
    assert.equal(fs.readFileSync(file, 'utf8'), autostartEntry('/x'));
  }
});

test('Eine fremde meshup.desktop im Autostart (ohne Kennzeichen) bleibt unangetastet', async () => {
  const base = freshBase();
  const file = entryFile(base);
  const foreign = '[Desktop Entry]\nType=Application\nName=MeshUp\nExec=/usr/local/bin/meshup --eigene\n';
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, foreign);
  assert.deepEqual(await xdgState({ base }), { enabled: true, foreign: true });
  assert.equal(await xdgSet({ base, exec: '/x', enabled: false }), 'foreign');
  assert.equal(await xdgSet({ base, exec: '/x', enabled: true }), 'foreign');
  assert.equal(await xdgRefresh({ base, exec: '/x' }), 'unchanged');
  assert.equal(fs.readFileSync(file, 'utf8'), foreign);
});

test('Beim Anmelden gestartet: --autostart, unter macOS fragt es das System', () => {
  assert.equal(launchedAtLogin({ platform: 'linux', argv: ['/opt/MeshUp/meshup', '--autostart'] }), true);
  assert.equal(launchedAtLogin({ platform: 'linux', argv: ['/opt/MeshUp/meshup'] }), false);
  assert.equal(launchedAtLogin({ platform: 'win32', argv: ['C:\\MeshUp\\MeshUp.exe', '--autostart'] }), true);
  assert.equal(launchedAtLogin({ platform: 'darwin', argv: ['/x/MeshUp'], loginItem: () => ({ wasOpenedAtLogin: true }) }), true);
  assert.equal(launchedAtLogin({ platform: 'darwin', argv: ['/x/MeshUp'], loginItem: () => ({ wasOpenedAtLogin: false }) }), false);
  // wasOpenedAtLogin gibt es nur unter macOS
  assert.equal(launchedAtLogin({ platform: 'linux', argv: ['/x'], loginItem: () => ({ wasOpenedAtLogin: true }) }), false);
});

test('Standard an: beim ersten Start einmal eingeschaltet – danach gilt nur noch die Einstellung', async () => {
  const store = new Store(freshBase());
  let enabled = 0;
  const enable = async () => {
    enabled++;
  };
  assert.equal(await applyDefault({ store, enable }), true);
  assert.equal(enabled, 1);
  assert.equal(store.flag(SETTING_DEFAULT), true, 'gemerkt');
  // Ausgeschaltet oder nicht: Spätere Starts schalten nie wieder ein.
  assert.equal(await applyDefault({ store, enable }), false);
  assert.equal(await applyDefault({ store: new Store(store.dir), enable }), false, 'auch nach dem Neustart');
  assert.equal(enabled, 1);
});

test('Standard an: Schlägt das Einschalten fehl, wird es nicht bei jedem Start erneut versucht', async () => {
  const store = new Store(freshBase());
  await assert.rejects(applyDefault({ store, enable: async () => { throw new Error('kein Schreibrecht'); } }), /kein Schreibrecht/);
  assert.equal(await applyDefault({ store, enable: async () => assert.fail('nicht noch einmal') }), false);
});
