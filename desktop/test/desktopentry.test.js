'use strict';

// Eintrag im App-Menü für die Linux-AppImage (src/main/desktopentry.js) – immer in einem temporären
// XDG_DATA_HOME, nie im echten ~/.local/share.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const scratch = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-desktopentry-'));
// Sicherheitsnetz: Was hier doch auf process.env zurückgreift, landet ebenfalls im Temp-Ordner.
process.env.XDG_DATA_HOME = scratch;
test.after(() => fs.rmSync(scratch, { recursive: true, force: true }));

const { plan, install, remove, refreshCaches, desktopEntry, execArg, escapeValue, dataHome, locations, DESKTOP_ID } = require('../src/main/desktopentry');
const { Store } = require('../src/main/store');
const pkg = require('../package.json');

let n = 0;
const freshBase = () => fs.mkdtempSync(path.join(scratch, `home${++n}-`));

/** Einfache PNG-Attrappen: je Größe andere Bytes, mitgezählt, wie oft verkleinert wurde. */
function images(seed = 'a') {
  const calls = [];
  return {
    icon: Buffer.from(`png-512-${seed}`),
    svg: Buffer.from(`<svg>${seed}</svg>`),
    resize: (size) => {
      calls.push(size);
      return Buffer.from(`png-${size}-${seed}`);
    },
    calls,
  };
}

/** Wert eines Schlüssels aus [Desktop Entry]. */
const key = (text, name) => text.split('\n').find((l) => l.startsWith(`${name}=`))?.slice(name.length + 1);

/** Liest einen string-Wert zurück (Desktop Entry Spec: \s \n \t \r \\). */
function unescapeValue(value) {
  return value.replace(/\\([sntr\\])/g, (_m, c) => ({ s: ' ', n: '\n', t: '\t', r: '\r', '\\': '\\' })[c]);
}

/** Zerlegt Exec wie die Spec: string-Escaping, dann Anführungszeichen mit \" \` \$ \\, dann %% → %. */
function parseExec(value) {
  const s = unescapeValue(value);
  const args = [];
  let arg = null;
  let quoted = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (quoted) {
      if (c === '\\' && '"`$\\'.includes(s[i + 1])) arg += s[++i];
      else if (c === '"') quoted = false;
      else arg += c;
    } else if (c === ' ') {
      if (arg != null) args.push(arg);
      arg = null;
    } else if (c === '"') {
      quoted = true;
      arg ??= '';
    } else {
      arg = (arg ?? '') + c;
    }
  }
  assert.equal(quoted, false, 'Anführungszeichen geschlossen');
  if (arg != null) args.push(arg);
  return args.map((a) => (/^%[a-zA-Z]$/.test(a) ? a : a.replace(/%%/g, '%')));
}

const appImageEnv = { APPIMAGE: '/home/a/Apps/MeshUp.AppImage', APPDIR: '/tmp/.mount_MeshUpX1' };
const ownExec = '/tmp/.mount_MeshUpX1/meshup-desktop';

test('Nur die eigene AppImage unter Linux bindet ein – nicht deb, npm start, geerbte Variablen oder Testläufe', () => {
  assert.deepEqual(plan({ platform: 'linux', env: appImageEnv, execPath: ownExec }), { action: 'install', reason: null, appImage: appImageEnv.APPIMAGE });
  assert.equal(plan({ platform: 'win32', env: appImageEnv, execPath: ownExec }).reason, 'platform');
  assert.equal(plan({ platform: 'linux', env: {}, execPath: '/opt/MeshUp/meshup-desktop' }).reason, 'not-appimage'); // deb
  assert.equal(plan({ platform: 'linux', env: {}, execPath: '/x/node_modules/electron/dist/electron' }).reason, 'not-appimage'); // npm start
  // aus dem Terminal von VSCodium (selbst eine AppImage): deren Pfad nie eintragen
  const vscodium = { APPIMAGE: '/home/a/VSCodium.AppImage', APPDIR: '/tmp/.mount_VSCodX2' };
  assert.equal(plan({ platform: 'linux', env: vscodium, execPath: '/x/node_modules/electron/dist/electron' }).action, null);
  assert.equal(plan({ platform: 'linux', env: vscodium, execPath: '/tmp/.mount_VSCodX2-evil/meshup-desktop' }).action, null);
  assert.equal(plan({ platform: 'linux', env: { ...appImageEnv, APPIMAGE: 'MeshUp.AppImage' }, execPath: ownExec }).action, null);
  // unsichtbare Testläufe und Bildschirmfotos schreiben nichts ins Home
  assert.deepEqual(plan({ platform: 'linux', env: { ...appImageEnv, MESHUP_HIDDEN: '1' }, execPath: ownExec }), { action: null, reason: 'test' });
  assert.equal(plan({ platform: 'linux', env: { ...appImageEnv, MESHUP_SCREENSHOT: '/tmp/s.png' }, execPath: ownExec }).reason, 'test');
});

test('Abschalten: Einstellung oder MESHUP_NO_DESKTOP_INTEGRATION entfernen den Eintrag wieder', () => {
  const linux = (env, enabled = true) => plan({ platform: 'linux', env, execPath: ownExec, enabled });
  assert.deepEqual(linux(appImageEnv, false), { action: 'remove', reason: 'setting', appImage: appImageEnv.APPIMAGE });
  assert.equal(linux({ ...appImageEnv, MESHUP_NO_DESKTOP_INTEGRATION: '1' }).reason, 'env');
  assert.equal(linux({ ...appImageEnv, MESHUP_NO_DESKTOP_INTEGRATION: '1' }).action, 'remove');
  assert.equal(linux({ ...appImageEnv, MESHUP_NO_DESKTOP_INTEGRATION: '0' }).action, 'install');
});

test('Testhilfe MESHUP_DESKTOP_INTEGRATION=1 nur mit eigenem, absolutem XDG_DATA_HOME', () => {
  const dev = '/x/node_modules/electron/dist/electron';
  const env = { APPIMAGE: '/tmp/fake/Mesh Up.AppImage', MESHUP_HIDDEN: '1', MESHUP_DESKTOP_INTEGRATION: '1' };
  assert.equal(plan({ platform: 'linux', env, execPath: dev }).action, null, 'ohne XDG_DATA_HOME nie ins echte Home');
  assert.equal(plan({ platform: 'linux', env: { ...env, XDG_DATA_HOME: 'rel/share' }, execPath: dev }).action, null);
  assert.deepEqual(plan({ platform: 'linux', env: { ...env, XDG_DATA_HOME: scratch }, execPath: dev }), { action: 'install', reason: null, appImage: env.APPIMAGE });
  assert.equal(plan({ platform: 'win32', env: { ...env, XDG_DATA_HOME: scratch }, execPath: dev }).action, null);
});

test('XDG_DATA_HOME: absolut gilt, relativ oder leer → ~/.local/share', () => {
  assert.equal(dataHome({ XDG_DATA_HOME: '/data/share', HOME: '/home/a' }), '/data/share');
  assert.equal(dataHome({ XDG_DATA_HOME: 'share', HOME: '/home/a' }), '/home/a/.local/share');
  assert.equal(dataHome({ XDG_DATA_HOME: '', HOME: '/home/a' }), '/home/a/.local/share');
  const loc = locations('/d');
  assert.equal(loc.desktop, '/d/applications/meshup.desktop');
  assert.deepEqual(
    loc.pngs.map((p) => p.file),
    [48, 64, 128, 256, 512].map((s) => `/d/icons/hicolor/${s}x${s}/apps/meshup.png`),
  );
  assert.equal(loc.svg, '/d/icons/hicolor/scalable/apps/meshup.svg');
});

test('Fenster-ID: desktopName, Dateiname und StartupWMClass passen zusammen (auch im deb-Paket)', () => {
  assert.equal(pkg.desktopName, `${DESKTOP_ID}.desktop`);
  // electron-builder: meshup.desktop statt meshup-desktop.desktop, StartupWMClass ebenfalls aus desktopName
  assert.equal(pkg.build.linux.syncDesktopName, true);
  const text = desktopEntry({ appImage: '/a/MeshUp.AppImage', iconStamp: 'x' });
  assert.equal(key(text, 'StartupWMClass'), 'meshup');
  assert.equal(key(text, 'Icon'), 'meshup');
});

test('.desktop-Datei: Felder wie gefordert, kein Protokoll-Handler', () => {
  const text = desktopEntry({ appImage: '/home/a/Apps/MeshUp.AppImage', iconStamp: '0123456789abcdef' });
  assert.ok(text.startsWith('[Desktop Entry]\n'));
  assert.ok(text.endsWith('\n'));
  assert.equal(key(text, 'Type'), 'Application');
  assert.equal(key(text, 'Name'), 'MeshUp');
  assert.equal(key(text, 'Comment'), 'Linked device for the MeshUp messenger');
  assert.equal(key(text, 'Comment[de]'), 'Verknüpftes Gerät für den MeshUp-Messenger');
  assert.equal(key(text, 'Exec'), '"/home/a/Apps/MeshUp.AppImage" %U');
  assert.equal(key(text, 'TryExec'), '/home/a/Apps/MeshUp.AppImage');
  assert.equal(key(text, 'Categories'), 'Network;InstantMessaging;Chat;');
  assert.equal(key(text, 'Terminal'), 'false');
  assert.equal(key(text, 'StartupNotify'), 'true');
  assert.equal(key(text, 'X-MeshUp-AppImage'), 'true');
  assert.equal(key(text, 'X-MeshUp-Icon'), '0123456789abcdef');
  assert.equal(key(text, 'MimeType'), undefined, 'meshup://-Links verarbeitet nur das Handy');
});

test('Exec und TryExec: Leerzeichen und Sonderzeichen im Pfad nach der Desktop Entry Spec', () => {
  const paths = [
    '/home/a/My Apps/MeshUp.AppImage',
    '/home/a/"quoted"/Mesh$Up.AppImage',
    '/home/a/back\\slash/`tick`/MeshUp.AppImage',
    '/home/a/100%/MeshUp %U.AppImage',
    "/home/a/it's (new) & [x]; #1 ~/MeshUp.AppImage",
    '/home/a/tab\there/line\nbreak/MeshUp.AppImage',
    '/home/a/Ümläute – ✓/MeshUp.AppImage',
  ];
  for (const p of paths) {
    const text = desktopEntry({ appImage: p, iconStamp: 'x' });
    // Eine Zeile je Schlüssel: Zeilenumbrüche im Pfad dürfen keine neuen Schlüssel einschleusen.
    assert.equal(text.split('\n').filter((l) => l.startsWith('Exec=')).length, 1, p);
    assert.equal(text.split('\n').length, desktopEntry({ appImage: '/a', iconStamp: 'x' }).split('\n').length, p);
    assert.deepEqual(parseExec(key(text, 'Exec')), [p, '%U'], p);
    assert.equal(unescapeValue(key(text, 'TryExec')), p, p);
  }
  // Beispiele aus der Spec: Backslash im Argument vierfach, $ als \\$
  assert.equal(escapeValue(execArg('a\\b')), '"a\\\\\\\\b"');
  assert.equal(escapeValue(execArg('a$b')), '"a\\\\$b"');
  assert.equal(execArg('50%'), '"50%%"');
  assert.equal(escapeValue(' x'), '\\sx');
});

test('desktop-file-validate ist mit der erzeugten Datei zufrieden', (t) => {
  try {
    execFileSync('desktop-file-validate', ['--help'], { stdio: 'ignore' });
  } catch {
    t.skip('desktop-file-validate nicht installiert');
    return;
  }
  for (const p of ['/home/a/My Apps/MeshUp.AppImage', '/home/a/"q"/$x/b\\s/100%/MeshUp.AppImage']) {
    const file = path.join(freshBase(), 'meshup.desktop');
    fs.writeFileSync(file, desktopEntry({ appImage: p, iconStamp: 'x' }));
    const out = execFileSync('desktop-file-validate', [file], { encoding: 'utf8' });
    assert.equal(out.trim(), '', out);
  }
});

test('Anlegen: Eintrag und Symbole; danach nur bei Änderungen schreiben', async () => {
  const base = freshBase();
  const loc = locations(base);
  const img = images();
  const appImage = '/home/a/Apps/Mesh Up.AppImage';
  assert.equal(await install({ base, appImage, ...img }), 'written');
  assert.deepEqual(img.calls, [48, 64, 128, 256, 512]);
  const text = fs.readFileSync(loc.desktop, 'utf8');
  assert.deepEqual(parseExec(key(text, 'Exec')), [appImage, '%U']);
  for (const { size, file } of loc.pngs) assert.equal(fs.readFileSync(file, 'utf8'), `png-${size}-a`);
  assert.equal(fs.readFileSync(loc.svg, 'utf8'), '<svg>a</svg>');
  assert.equal(fs.statSync(loc.desktop).mode & 0o777, 0o644);
  assert.deepEqual(fs.readdirSync(loc.applications), ['meshup.desktop'], 'keine Reste vom atomaren Schreiben');

  // Zweiter Start (oder nach einem Auto-Update): nichts schreiben, nichts verkleinern.
  const before = fs.statSync(loc.desktop).mtimeMs;
  img.calls.length = 0;
  assert.equal(await install({ base, appImage, ...img }), 'unchanged');
  assert.deepEqual(img.calls, []);
  assert.equal(fs.statSync(loc.desktop).mtimeMs, before);

  // AppImage verschoben: neuer Pfad in Exec und TryExec.
  const moved = '/home/a/Downloads/MeshUp.AppImage';
  assert.equal(await install({ base, appImage: moved, ...img }), 'written');
  assert.deepEqual(parseExec(key(fs.readFileSync(loc.desktop, 'utf8'), 'Exec')), [moved, '%U']);

  // Neues Symbol in einer neuen Version: Dateien neu.
  const img2 = images('b');
  assert.equal(await install({ base, appImage: moved, ...img2 }), 'written');
  assert.equal(fs.readFileSync(loc.pngs[0].file, 'utf8'), 'png-48-b');
  assert.equal(await install({ base, appImage: moved, ...img2 }), 'unchanged');

  // Ein Symbol gelöscht: wird ergänzt.
  fs.rmSync(loc.pngs[2].file);
  assert.equal(await install({ base, appImage: moved, ...img2 }), 'written');
  assert.ok(fs.existsSync(loc.pngs[2].file));
});

test('Entfernen: Eintrag und Symbole weg, Ordner bleiben; zweimal ist harmlos', async () => {
  const base = freshBase();
  const loc = locations(base);
  assert.equal(await remove({ base }), 'absent');
  await install({ base, appImage: '/a/MeshUp.AppImage', ...images() });
  assert.equal(await remove({ base }), 'removed');
  assert.equal(fs.existsSync(loc.desktop), false);
  for (const { file } of loc.pngs) assert.equal(fs.existsSync(file), false, file);
  assert.equal(fs.existsSync(loc.svg), false);
  assert.ok(fs.existsSync(loc.applications));
  assert.equal(await remove({ base }), 'absent');
  // Wieder einschalten legt alles neu an.
  assert.equal(await install({ base, appImage: '/a/MeshUp.AppImage', ...images() }), 'written');
});

test('Eine fremde meshup.desktop (ohne Kennzeichen) bleibt unangetastet', async () => {
  const base = freshBase();
  const loc = locations(base);
  fs.mkdirSync(loc.applications, { recursive: true });
  const own = '[Desktop Entry]\nType=Application\nName=MeshUp (selbst gebaut)\nExec=/opt/meshup/run\n';
  fs.writeFileSync(loc.desktop, own);
  const img = images();
  assert.equal(await install({ base, appImage: '/a/MeshUp.AppImage', ...img }), 'foreign');
  assert.deepEqual(img.calls, []);
  assert.equal(fs.existsSync(loc.pngs[0].file), false);
  assert.equal(await remove({ base }), 'foreign');
  assert.equal(fs.readFileSync(loc.desktop, 'utf8'), own);
});

test('Caches: nur vorhandene werden nachgezogen, nie neu angelegt', async () => {
  const base = freshBase();
  const loc = locations(base);
  await install({ base, appImage: '/a/MeshUp.AppImage', ...images() });
  const calls = [];
  const run = async (cmd, args) => {
    calls.push([cmd, ...args]);
    return true;
  };
  assert.equal(await refreshCaches(base, run), 0);
  assert.deepEqual(calls, []);
  fs.writeFileSync(path.join(loc.applications, 'mimeinfo.cache'), '');
  fs.writeFileSync(path.join(loc.hicolor, 'icon-theme.cache'), '');
  assert.equal(await refreshCaches(base, run), 2);
  assert.deepEqual(calls, [
    ['update-desktop-database', '-q', loc.applications],
    ['gtk-update-icon-cache', '-f', '-t', '-q', loc.hicolor],
  ]);
  // Mit den echten Programmen (nur im Temp-Ordner) oder ohne sie: kein Fehler.
  assert.equal(await refreshCaches(base), 2);
});

test('Einstellung „Im App-Menü anzeigen“ lässt sich wieder einschalten (Store-Merker)', () => {
  const store = new Store(freshBase());
  assert.equal(store.flag('noDesktopEntry'), false);
  store.setFlag('noDesktopEntry', true);
  assert.equal(store.flag('noDesktopEntry'), true);
  store.setFlag('noDesktopEntry', false);
  assert.equal(store.flag('noDesktopEntry'), false);
  store.setFlag('trayHint');
  assert.equal(store.flag('trayHint'), true);
});
