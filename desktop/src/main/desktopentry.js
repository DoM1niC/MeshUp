'use strict';

/**
 * Linux: MeshUp als AppImage ins App-Menü und ins Dock bringen. Eine AppImage bringt keine
 * .desktop-Datei mit; GNOME, KDE & Co. ordnen ein Fenster aber über seine Wayland-app_id bzw.
 * WM_CLASS einer .desktop-Datei zu – ohne sie zeigt das Dock nur ein Standardsymbol, und anheften
 * geht nicht.
 *
 * Fenster-ID: desktopName in package.json („meshup.desktop“). Electron setzt daraus CHROME_DESKTOP,
 * die Wayland-app_id „meshup“ und unter X11 WM_CLASS „meshup“, „meshup“ (geprüft mit Electron 44 per
 * WAYLAND_DEBUG bzw. xprop). Ohne desktopName leitet Electron den Namen selbst aus dem Produktnamen
 * ab – wie, hat sich zwischen den Versionen geändert, darum steht er fest. StartupWMClass=meshup
 * deckt X11 ab (GNOME vergleicht zuerst die Instanz, KDE ohne Groß-/Kleinschreibung), unter Wayland
 * passt zusätzlich der Dateiname zur app_id. Das deb-Paket bringt seine meshup.desktop selbst mit
 * (linux.syncDesktopName, StartupWMClass ebenso aus desktopName).
 *
 * Läuft MeshUp aus seiner eigenen AppImage, legt es beim Start an bzw. aktualisiert:
 *   $XDG_DATA_HOME/applications/meshup.desktop                 (Standard ~/.local/share)
 *   $XDG_DATA_HOME/icons/hicolor/<n>x<n>/apps/meshup.png        (48, 64, 128, 256, 512)
 *   $XDG_DATA_HOME/icons/hicolor/scalable/apps/meshup.svg
 * Geschrieben wird nur, wenn sich etwas ändert (Pfad der AppImage, Symbol); nach einem Auto-Update
 * bleibt meist alles, wie es ist. Abschalten: Einstellungen → Allgemein → „Im App-Menü anzeigen“ oder
 * MESHUP_NO_DESKTOP_INTEGRATION=1 – beides entfernt Eintrag und Symbole wieder. Eine meshup.desktop,
 * die nicht von hier stammt (ohne X-MeshUp-AppImage), bleibt unangetastet. Nichts geschieht im
 * deb-Paket, beim Entwickeln (npm start), in Testläufen (MESHUP_HIDDEN, MESHUP_SCREENSHOT) und wenn
 * APPIMAGE nur geerbt ist (aus dem Terminal einer anderen AppImage, siehe updater.js).
 *
 * Kein MimeType=x-scheme-handler/meshup: meshup://link?… ist der Inhalt des Kopplungs-QR-Codes, den
 * das Handy scannt. Der Computer verarbeitet solche Links nicht (kein Protokoll-Handler) – als
 * Handler eingetragen, öffnete ein Klick darauf nur MeshUp, ohne etwas damit anzufangen.
 */
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFile } = require('node:child_process');

/** = desktopName in package.json ohne „.desktop“: Name der Datei, Wayland-app_id, X11-WM_CLASS. */
const DESKTOP_ID = 'meshup';
const ICON_NAME = 'meshup';
const ICON_SIZES = [48, 64, 128, 256, 512];
/** Kennzeichen unserer Datei: Nur eine solche wird überschrieben oder gelöscht. */
const MARKER = 'X-MeshUp-AppImage';
/** Einstellung im Store (flags.json): true = nicht ins App-Menü. */
const SETTING = 'noDesktopEntry';

const log = {
  info: (m) => console.log(`[app-menu] ${m}`),
  warn: (m) => console.warn(`[app-menu] ${m}`),
};

const isOn = (value) => !!value && value !== '0';

/** Basisordner für Benutzerdaten nach der XDG-Spezifikation; ein relativer XDG_DATA_HOME gilt nicht. */
function dataHome(env = process.env) {
  const xdg = env.XDG_DATA_HOME;
  if (xdg && path.isAbsolute(xdg)) return xdg;
  return path.join(env.HOME || os.homedir(), '.local', 'share');
}

/** Wohin Eintrag und Symbole unter [base] gehören. */
function locations(base) {
  const hicolor = path.join(base, 'icons', 'hicolor');
  const applications = path.join(base, 'applications');
  return {
    applications,
    desktop: path.join(applications, `${DESKTOP_ID}.desktop`),
    hicolor,
    pngs: ICON_SIZES.map((size) => ({ size, file: path.join(hicolor, `${size}x${size}`, 'apps', `${ICON_NAME}.png`) })),
    svg: path.join(hicolor, 'scalable', 'apps', `${ICON_NAME}.svg`),
  };
}

/** Wert vom Typ string bzw. localestring (Desktop Entry Spec): \\, Zeilenumbrüche, Tab, führendes Leerzeichen. */
function escapeValue(value) {
  return String(value).replace(/\\/g, '\\\\').replace(/\n/g, '\\n').replace(/\r/g, '\\r').replace(/\t/g, '\\t').replace(/^ /, '\\s');
}

/**
 * Ein Argument für Exec: immer in doppelten Anführungszeichen, darin ", `, $ und \ mit Backslash,
 * % verdoppelt (sonst ein Feldcode wie %U). Danach greift noch escapeValue für den ganzen Wert –
 * ein Backslash im Pfad steht in der Datei also vierfach, ein $ als \\$ (so verlangt es die Spec).
 * Gegengeprüft mit GLib (Gio.DesktopAppInfo, g_shell_parse_argv). Einzige Lücke: Ein % im Pfad ist
 * nach der Spec richtig, GLib sucht argv[0] aber vor dem Auflösen von %% und blendet den Eintrag aus.
 */
function execArg(arg) {
  return `"${String(arg).replace(/["`$\\]/g, '\\$&').replace(/%/g, '%%')}"`;
}

/** Inhalt von meshup.desktop für die AppImage [appImage]; [iconStamp] = Fassung der Symbole. */
function desktopEntry({ appImage, iconStamp }) {
  return [
    '[Desktop Entry]',
    'Type=Application',
    'Version=1.5',
    'Name=MeshUp',
    'Comment=Linked device for the MeshUp messenger',
    'Comment[de]=Verknüpftes Gerät für den MeshUp-Messenger',
    `Exec=${escapeValue(`${execArg(appImage)} %U`)}`,
    // Verschoben oder gelöscht: Der Eintrag verschwindet von selbst, bis die AppImage wieder startet.
    `TryExec=${escapeValue(appImage)}`,
    `Icon=${ICON_NAME}`,
    `StartupWMClass=${DESKTOP_ID}`,
    'Categories=Network;InstantMessaging;Chat;',
    'Terminal=false',
    'StartupNotify=true',
    `${MARKER}=true`,
    `X-MeshUp-Icon=${iconStamp}`,
    '',
  ].join('\n');
}

/** Stammt der Inhalt einer meshup.desktop von hier? */
function isOurs(text) {
  return new RegExp(`^${MARKER}=true$`, 'm').test(text);
}

/** Fassung der Symbole: ändert sich das Bild, werden die Dateien neu geschrieben. */
function iconStamp(png, svg) {
  const hash = crypto.createHash('sha256').update(png);
  if (svg) hash.update(svg);
  return hash.digest('hex').slice(0, 16);
}

/** Läuft dieses Programm aus seiner eigenen AppImage? Geerbte APPIMAGE/APPDIR zählen nicht (wie updaterKind). */
function ownAppImage(env, execPath) {
  return path.isAbsolute(env.APPIMAGE || '') && !!env.APPDIR && execPath.startsWith(`${env.APPDIR.replace(/\/+$/, '')}/`);
}

/**
 * Was beim Start bzw. nach dem Umschalten zu tun ist: action 'install', 'remove' oder null (nichts
 * anfassen), dazu der Grund. enabled = Einstellung „Im App-Menü anzeigen“.
 *
 * Testhilfe: MESHUP_DESKTOP_INTEGRATION=1 bindet auch ohne echte AppImage und in unsichtbaren
 * Läufen ein (APPIMAGE als Pfad) – aber nur mit eigenem, absolutem XDG_DATA_HOME, damit Tests nie
 * in ~/.local/share schreiben.
 */
function plan({ platform = process.platform, env = process.env, execPath = process.execPath, enabled = true } = {}) {
  if (platform !== 'linux') return { action: null, reason: 'platform' };
  const forced = env.MESHUP_DESKTOP_INTEGRATION === '1' && path.isAbsolute(env.APPIMAGE || '') && path.isAbsolute(env.XDG_DATA_HOME || '');
  if (!forced) {
    if (!ownAppImage(env, execPath)) return { action: null, reason: 'not-appimage' };
    if (env.MESHUP_HIDDEN || env.MESHUP_SCREENSHOT) return { action: null, reason: 'test' };
  }
  const appImage = env.APPIMAGE;
  if (isOn(env.MESHUP_NO_DESKTOP_INTEGRATION)) return { action: 'remove', reason: 'env', appImage };
  if (!enabled) return { action: 'remove', reason: 'setting', appImage };
  return { action: 'install', reason: null, appImage };
}

async function readText(file) {
  try {
    return await fsp.readFile(file, 'utf8');
  } catch (e) {
    if (e.code === 'ENOENT') return null;
    throw e;
  }
}

async function exists(file) {
  try {
    await fsp.access(file);
    return true;
  } catch {
    return false;
  }
}

/** Erst vollständig schreiben, dann umbenennen – das Dock sieht nie eine halbe Datei. */
async function writeAtomic(file, data) {
  await fsp.mkdir(path.dirname(file), { recursive: true });
  const tmp = `${file}.${process.pid}.tmp`;
  try {
    await fsp.writeFile(tmp, data, { mode: 0o644 });
    await fsp.rename(tmp, file);
  } catch (e) {
    await fsp.rm(tmp, { force: true });
    throw e;
  }
}

/**
 * Icon-Theme-Spec: Wer Symbole ablegt, setzt die Zeit des Theme-Ordners neu – GTK und GNOME Shell
 * lesen ihn dann neu ein (und übergehen einen älteren icon-theme.cache).
 */
async function touch(dir) {
  const now = new Date();
  await fsp.utimes(dir, now, now).catch(() => {});
}

/**
 * Eintrag und Symbole anlegen bzw. auf den neuen Stand bringen. icon: PNG-Bytes des Symbols (512 px),
 * svg: Bytes der skalierbaren Fassung oder null, resize(size): PNG-Bytes in dieser Größe (nur
 * aufgerufen, wenn geschrieben wird). Ergebnis: 'written', 'unchanged' oder 'foreign' (fremde Datei).
 */
async function install({ base, appImage, icon, svg = null, resize }) {
  const loc = locations(base);
  const content = desktopEntry({ appImage, iconStamp: iconStamp(icon, svg) });
  const current = await readText(loc.desktop);
  if (current != null && !isOurs(current)) return 'foreign';
  const files = [...loc.pngs.map((p) => p.file), ...(svg ? [loc.svg] : [])];
  const present = await Promise.all(files.map(exists));
  if (current === content && present.every(Boolean)) return 'unchanged';
  for (const { size, file } of loc.pngs) await writeAtomic(file, resize(size));
  if (svg) await writeAtomic(loc.svg, svg);
  await touch(loc.hicolor);
  // Zuletzt: Erscheint der Eintrag, sind seine Symbole schon da.
  await writeAtomic(loc.desktop, content);
  return 'written';
}

/** Eintrag und Symbole entfernen – nur, wenn der Eintrag von hier stammt. 'removed', 'absent' oder 'foreign'. */
async function remove({ base }) {
  const loc = locations(base);
  const current = await readText(loc.desktop);
  if (current == null) return 'absent';
  if (!isOurs(current)) return 'foreign';
  await fsp.rm(loc.desktop, { force: true });
  for (const file of [...loc.pngs.map((p) => p.file), loc.svg]) await fsp.rm(file, { force: true });
  await touch(loc.hicolor);
  return 'removed';
}

/** Programm ohne Shell starten; Fehler nur melden. Fehlt es, ist das kein Fehler. */
function runTool(command, args) {
  return new Promise((resolve) => {
    execFile(command, args, { timeout: 15000 }, (error, _stdout, stderr) => {
      if (error && error.code !== 'ENOENT') log.warn(`${command}: ${String(stderr || error.message).trim()}`);
      resolve(!error);
    });
  });
}

/**
 * Caches der Arbeitsfläche nachziehen (update-desktop-database, gtk-update-icon-cache), nach bestem
 * Bemühen – aber nur vorhandene. Einen neuen mimeinfo.cache bzw. icon-theme.cache legen wir bewusst
 * nicht an: GTK prüft nur das Alter des obersten Ordners, ein Cache, den sonst niemand pflegt,
 * versteckte später Symbole anderer Programme. Ohne Cache lesen GTK und GNOME Shell die Ordner
 * direkt, und neue .desktop-Dateien bemerken sie von selbst.
 */
async function refreshCaches(base, run = runTool) {
  const loc = locations(base);
  const jobs = [];
  if (await exists(path.join(loc.applications, 'mimeinfo.cache'))) jobs.push(run('update-desktop-database', ['-q', loc.applications]));
  if (await exists(path.join(loc.hicolor, 'icon-theme.cache'))) jobs.push(run('gtk-update-icon-cache', ['-f', '-t', '-q', loc.hicolor]));
  await Promise.all(jobs);
  return jobs.length;
}

/**
 * Beim Start einbinden bzw. entfernen und die Einstellung für die Oberfläche bereitstellen (Kanäle
 * „desktop-entry:state“ und „desktop-entry:set“, renderer/desktopentry.js). Vor dem Laden der
 * Oberfläche aufrufen. icon: Pfad zum PNG, svg: Pfad zur skalierbaren Fassung (darf fehlen).
 */
function startDesktopEntry({ store, icon, svg }) {
  const { ipcMain, nativeImage } = require('electron');
  const base = dataHome();
  const enabled = () => !store.flag(SETTING);
  let current = plan({ enabled: enabled() });
  let queue = Promise.resolve();

  const images = () => {
    const png = fs.readFileSync(icon);
    let svgBytes = null;
    try {
      svgBytes = fs.readFileSync(svg);
    } catch {
      // ohne skalierbare Fassung
    }
    let image = null;
    const resize = (size) => {
      image ??= nativeImage.createFromBuffer(png);
      return image.getSize().width === size ? png : image.resize({ width: size, height: size, quality: 'best' }).toPNG();
    };
    return { icon: png, svg: svgBytes, resize };
  };

  async function apply() {
    current = plan({ enabled: enabled() });
    const { desktop } = locations(base);
    if (current.action === 'install') {
      const result = await install({ base, appImage: current.appImage, ...images() });
      if (result === 'foreign') log.warn(`${desktop} stammt nicht von MeshUp und bleibt, wie sie ist`);
      if (result !== 'written') return;
      log.info(`${desktop} für ${current.appImage} geschrieben`);
      await refreshCaches(base);
    } else if (current.action === 'remove') {
      const result = await remove({ base });
      if (result !== 'removed') return;
      log.info(`${desktop} und Symbole entfernt (${current.reason === 'env' ? 'MESHUP_NO_DESKTOP_INTEGRATION' : 'abgeschaltet'})`);
      await refreshCaches(base);
    }
  }
  // Nacheinander: Schnelles Umschalten darf Anlegen und Entfernen nicht vermischen.
  const run = () => {
    queue = queue.then(apply).catch((e) => log.warn(`nicht möglich: ${e.message}`));
    return queue;
  };
  // Umschalten lässt sich nur in der eigenen AppImage; mit MESHUP_NO_DESKTOP_INTEGRATION gilt die Variable.
  const state = () => ({ available: current.action != null && current.reason !== 'env', enabled: enabled() });

  ipcMain.handle('desktop-entry:state', () => state());
  ipcMain.handle('desktop-entry:set', async (_e, on) => {
    if (current.action == null) return state();
    store.setFlag(SETTING, !on);
    await run();
    return state();
  });
  run();
}

module.exports = {
  startDesktopEntry,
  plan,
  install,
  remove,
  refreshCaches,
  desktopEntry,
  execArg,
  escapeValue,
  dataHome,
  locations,
  iconStamp,
  ownAppImage,
  DESKTOP_ID,
};
