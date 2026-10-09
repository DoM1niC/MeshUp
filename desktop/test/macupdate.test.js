'use strict';

// Mac-App ohne Developer ID: erkennt ihre Ad-hoc-Signatur, ihr Bündel und ob sie sich selbst ersetzen darf; das Skript
// tauscht das Bündel erst nach dem Beenden und legt bei Fehlern die alte App zurück (main/macupdate.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const M = require('../src/main/macupdate');

test('Bündel aus dem Pfad des Programms; ohne .app (npm start) keins', () => {
  assert.equal(M.appBundle('/Applications/MeshUp.app/Contents/MacOS/MeshUp'), '/Applications/MeshUp.app');
  assert.equal(M.appBundle('/Users/a/meshup/desktop/node_modules/electron/dist/Electron.app/Contents/MacOS/Electron'), '/Users/a/meshup/desktop/node_modules/electron/dist/Electron.app');
  assert.equal(M.appBundle('/usr/local/bin/node'), null);
});

test('Ad-hoc-Signatur aus der Ausgabe von codesign -dv', () => {
  assert.ok(M.isAdHocSignature('Executable=/Applications/MeshUp.app/Contents/MacOS/MeshUp\nSignature=adhoc\nTeamIdentifier=not set\n'));
  assert.ok(M.isAdHocSignature('CodeDirectory v=20400 size=500 flags=0x20002(adhoc,linker-signed) hashes=10+0 location=embedded\n'));
  assert.ok(!M.isAdHocSignature('Authority=Developer ID Application: 3DNS (ABCDE12345)\nTeamIdentifier=ABCDE12345\nCodeDirectory v=20500 size=500 flags=0x10000(runtime) hashes=10+7\n'));
  assert.ok(!M.isAdHocSignature('code object is not signed at all\n'));
});

test('Ersetzen geht nicht in Quarantäne (App Translocation) und ohne Schreibrecht', () => {
  assert.equal(M.cannotReplace('/private/var/folders/x/T/AppTranslocation/1234/d/MeshUp.app'), 'translocated');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-macupdate-'));
  const app = path.join(dir, 'MeshUp.app');
  fs.mkdirSync(app);
  assert.equal(M.cannotReplace(app), null);
  if (process.getuid?.() !== 0) {
    fs.chmodSync(dir, 0o555);
    try {
      assert.equal(M.cannotReplace(app), 'read-only');
    } finally {
      fs.chmodSync(dir, 0o755);
    }
  }
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Tauschskript: ist gültiges sh und wartet, bis die App beendet ist', { skip: process.platform === 'win32' }, () => {
  const syntax = spawnSync('/bin/sh', ['-n', '-c', M.SWAP_SCRIPT]);
  assert.equal(syntax.status, 0, String(syntax.stderr));
  assert.match(M.SWAP_SCRIPT, /while kill -0 "\$pid"/);
  // Fehlt das neue Bündel im zip, bleibt die alte App, wo sie ist.
  assert.match(M.SWAP_SCRIPT, /mv "\$work\/old.app" "\$app"/);
});
