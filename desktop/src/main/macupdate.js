'use strict';

/**
 * Updates für die Mac-App ohne Developer-ID-Zertifikat (ad hoc signiert, wie die Nightly ohne Zertifikat).
 *
 * electron-updater übergibt Updates am Mac an Squirrel.Mac, und das installiert nur, was die „designated requirement“ der
 * laufenden App erfüllt – bei ad hoc signiertem Code ist das der exakte Hash des alten Programms, den kein neuer Build je
 * trifft. Deshalb tauscht sich die App selbst aus: electron-updater findet, lädt und prüft (sha512) das zip aus dem
 * Nightly-Release wie sonst, und nach dem Beenden ersetzt ein kleines Skript das .app-Bündel durch das neue. Übernommen
 * aus Unified Remote Manager (apps/desktop/src/macUpdate.js). Die Teile ohne Electron prüft test/macupdate.test.js.
 */

const fs = require('node:fs');
const path = require('node:path');
const { spawn, spawnSync } = require('node:child_process');

/** Das .app-Bündel, in dem die App läuft – oder null (npm start). */
function appBundle(execPath = process.execPath) {
  const bundle = path.resolve(execPath, '..', '..', '..');
  return bundle.endsWith('.app') ? bundle : null;
}

/** Ausgabe von `codesign -dv` einer Ad-hoc-Signatur (keine Developer ID, keine Team ID)? */
function isAdHocSignature(codesignOutput) {
  return /^Signature=adhoc$/m.test(codesignOutput) || /^CodeDirectory .*flags=0x[0-9a-f]+\([^)]*\badhoc\b/m.test(codesignOutput);
}

function isAdHocSigned(bundle) {
  const result = spawnSync('/usr/bin/codesign', ['-dv', bundle], { encoding: 'utf8', timeout: 15_000 });
  return isAdHocSignature(`${result.stderr ?? ''}${result.stdout ?? ''}`);
}

/**
 * Warum der Nutzer das Bündel nicht ersetzen kann – oder null. Eine App in Quarantäne, die macOS aus einer zufälligen,
 * schreibgeschützten Kopie startet (App Translocation), eine, die noch im Disk-Image liegt, oder eine in einem Ordner ohne
 * Schreibrecht: keine davon lässt sich austauschen.
 */
function cannotReplace(bundle) {
  if (bundle.includes('/AppTranslocation/')) return 'translocated';
  try {
    fs.accessSync(path.dirname(bundle), fs.constants.W_OK);
    fs.accessSync(bundle, fs.constants.W_OK);
  } catch {
    return 'read-only';
  }
  return null;
}

/**
 * Läuft losgelöst, nachdem die App beendet ist: $1 PID der App, $2 das geladene zip, $3 das .app-Bündel, $4 „1“, um die
 * App danach wieder zu öffnen.
 *
 * Die neue App wird neben der alten entpackt (selbes Laufwerk: der Tausch sind zwei Umbenennungen) und von der
 * Quarantäne befreit – wie es die Anleitung von Hand verlangt. Das zip selbst ist vorher geprüft (sha512). Geht etwas
 * schief, bleibt die alte App bzw. kommt zurück.
 */
const SWAP_SCRIPT = `
set -u
pid=$1 zip=$2 app=$3 relaunch=$4
say() { printf '%s %s\\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }
reopen() { if [ "$relaunch" = 1 ]; then open "$app"; fi; }

# Bis zu fünf Minuten: Eine Rückfrage kann das Beenden aufhalten, und bleibt die App offen, wartet das Update.
n=0
while kill -0 "$pid" 2>/dev/null; do
  n=$((n + 1))
  if [ "$n" -gt 1500 ]; then say "the app is still running; update not installed"; exit 1; fi
  sleep 0.2
done

dir=$(dirname "$app")
work=$(mktemp -d "$dir/.meshup-update.XXXXXX") || { say "cannot write to $dir"; reopen; exit 1; }
trap 'rm -rf "$work"' EXIT
fail() { say "$*"; reopen; exit 1; }

ditto -x -k "$zip" "$work/new" || fail "cannot unpack $zip"
new=
for candidate in "$work"/new/*.app; do
  if [ -d "$candidate" ]; then new=$candidate; break; fi
done
[ -n "$new" ] && [ -f "$new/Contents/Info.plist" ] && [ -d "$new/Contents/MacOS" ] || fail "no app in $zip"
xattr -cr "$new" || true

mv "$app" "$work/old.app" || fail "cannot move $app aside"
if ! mv "$new" "$app"; then
  mv "$work/old.app" "$app" || say "could not put the old app back: it is in $work/old.app"
  [ -d "$app" ] || trap - EXIT
  fail "cannot move the new app to $app"
fi
rm -f "$zip"
say "installed into $app"
reopen
exit 0
`;

/** Tausch starten; kehrt sofort zurück (das Skript wartet, bis dieser Prozess beendet ist). */
function startSwap({ zip, bundle, relaunch, logFile, pid = process.pid, env = process.env }) {
  let out = 'ignore';
  try {
    fs.mkdirSync(path.dirname(logFile), { recursive: true });
    out = fs.openSync(logFile, 'a');
  } catch {
    // dann ohne Protokoll
  }
  const child = spawn('/bin/sh', ['-c', SWAP_SCRIPT, 'meshup-update', String(pid), zip, bundle, relaunch ? '1' : '0'], {
    detached: true,
    stdio: ['ignore', out, out],
    env,
  });
  child.unref();
  if (typeof out === 'number') fs.closeSync(out);
  return child;
}

/**
 * Ein electron-updater, der durch Tausch des Bündels installiert – mit denselben Ereignissen und Methoden wie die anderen,
 * updater.js behandelt beide gleich. [options]: Bezugsquelle (feedOptions).
 */
function createAdHocMacUpdater({ bundle, logFile, options }) {
  const { app } = require('electron');
  const { BaseUpdater, MacUpdater } = require('electron-updater');

  class AdHocMacUpdater extends BaseUpdater {
    doDownloadUpdate(downloadUpdateOptions) {
      const { provider, info } = downloadUpdateOptions.updateInfoAndProvider;
      // Ein Intel-Build auf Apple Silicon wechselt zum passenden.
      const arm64 = process.arch === 'arm64' || app.runningUnderARM64Translation;
      const files = MacUpdater.filterFilesForArch(provider.resolveFiles(info), arm64);
      const fileInfo = files.find((file) => file.url.pathname.endsWith('.zip'));
      if (!fileInfo) return Promise.reject(new Error(`Im Update fehlt das zip für ${arm64 ? 'arm64' : 'x64'}.`));
      return this.executeDownload({
        fileExtension: 'zip',
        fileInfo,
        downloadUpdateOptions,
        task: (destination, downloadOptions) => this.httpExecutor.download(fileInfo.url, destination, downloadOptions),
      });
    }

    // Synchron: läuft auch beim Beenden (autoInstallOnAppQuit).
    doInstall({ isForceRunAfter }) {
      const zip = this.installerPath;
      if (!zip) return false;
      startSwap({ zip, bundle, relaunch: isForceRunAfter, logFile });
      return true;
    }
  }

  return new AdHocMacUpdater(options);
}

module.exports = { appBundle, isAdHocSignature, isAdHocSigned, cannotReplace, startSwap, createAdHocMacUpdater, SWAP_SCRIPT };
