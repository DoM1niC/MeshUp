'use strict';

/**
 * Name des Gateways (--name) ändern: Beim Start zählt es die Profilversion hoch und schickt das Profil allen Geräten – die
 * Apps übernehmen ein Profil nur mit höherer Version. Unverändert: nichts; ohne Besitzer: nichts.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { KeyPair } = require('../src/noise');
const { Gateway } = require('../src/gateway/gateway');

function gateway(t, dataDir, name) {
  const gw = new Gateway({ dataDir, nodes: [], bridgeSocket: path.join(dataDir, 'link.sock'), name, log: () => {} });
  const sent = [];
  gw.deliver = (o) => {
    sent.push(o);
    return [];
  };
  t.after(() => gw.owner.json.flush());
  return { gw, sent };
}

test('geänderter Name geht mit höherer Profilversion an alle Geräte, unveränderter nicht', (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gwname-${process.pid}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const account = KeyPair.generate().publicKey.toString('hex');

  const first = gateway(t, dir, 'WhatsApp');
  assert.equal(first.gw.announceName(), false, 'ohne Besitzer nichts');
  first.gw.owner.bind(account);
  // Ältere Daten ohne gemerkten Namen: einmal vorsorglich.
  assert.equal(first.gw.announceName(), true);
  const v1 = first.sent.at(-1).all.version;
  assert.equal(first.sent.at(-1).all.name, 'WhatsApp');
  assert.equal(first.sent.at(-1).only, null);
  assert.equal(first.gw.announceName(), false, 'gleicher Name: nichts');
  first.gw.owner.json.flush();

  const renamed = gateway(t, dir, 'MeshUp-Bridge');
  assert.equal(renamed.gw.announceName(), true);
  const profile = renamed.sent.at(-1).all;
  assert.equal(profile.$type, 'profile');
  assert.equal(profile.name, 'MeshUp-Bridge');
  assert.ok(profile.version > v1, 'Version steigt');
  assert.equal(renamed.gw.announceName(), false);
});
