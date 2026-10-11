'use strict';

/**
 * Status-Medien beim Gateway leben nicht länger als der Status im Netz: Nach expiresAt löscht sweep Blob, Schlüssel und
 * Adresse, Fragende erfahren „abgelaufen“, Nachfordern scheitert; drei Tage später ist auch der Eintrag weg. Medien ohne
 * Ablauf bleiben. Status-Medien von früher bekommen beim Start einen Ablauf (markStories), eigene Status-Uploads auch.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { MediaStore } = require('../src/gateway/media');

const HOUR = 3600 * 1000;
const DAY = 24 * HOUR;

function store(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-storyexp-${process.pid}-`));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const clock = { t: 1_800_000_000_000 };
  const problems = [];
  const s = new MediaStore({ dir, bridge: () => null, now: () => clock.t, sendFrame: () => true, onProblem: (device, fileId, error) => problems.push({ device, fileId, error }) });
  return { s, clock, problems };
}

/** FILE_QUERY-Rumpf für eine Datei. */
function query(fileId) {
  const body = Buffer.alloc(18);
  body.writeUInt16BE(1, 0);
  Buffer.from(fileId, 'hex').copy(body, 2);
  return body;
}

test('Status-Medium: nach Ablauf Blob, Schlüssel und Adresse weg, Fragende erfahren „abgelaufen“', async (t) => {
  const { s, clock, problems } = store(t);
  const story = s.offerBytes({ name: 'status.mp4', mime: 'video/mp4', chatId: 'status', expiresAt: clock.t + DAY }, crypto.randomBytes(100 * 1024));
  const plain = s.offerBytes({ name: 'clip.mp4', mime: 'video/mp4', chatId: 'chat' }, crypto.randomBytes(100 * 1024));
  const sid = Buffer.from(story.fileId).toString('hex');
  const pid = Buffer.from(plain.fileId).toString('hex');
  assert.ok(fs.existsSync(s.blobPath(sid)));

  clock.t += DAY - HOUR;
  s.sweep();
  assert.ok(s.entry(sid).key, 'vor dem Ablauf bleibt alles');

  clock.t += 2 * HOUR;
  s.sweep();
  const e = s.entry(sid);
  assert.equal(e.expired, true);
  assert.equal(e.key, undefined);
  assert.equal(e.uri, undefined);
  assert.equal(e.have, '');
  assert.ok(!fs.existsSync(s.blobPath(sid)), 'Blob gelöscht');
  assert.ok(s.entry(pid).key && fs.existsSync(s.blobPath(pid)), 'Medium ohne Ablauf bleibt');

  s.onQuery('dev1', query(sid));
  assert.equal(problems.at(-1).fileId, sid);
  assert.equal(problems.at(-1).error.code, 'media_expired');
  await assert.rejects(() => s.request(sid), (err) => err.code === 'media_expired');

  clock.t += 3 * DAY + HOUR;
  s.sweep();
  assert.equal(s.entry(sid), null, 'drei Tage nach dem Ablauf ist auch der Eintrag weg');
  assert.ok(s.entry(pid));
});

test('Abruf nach Ablauf, bevor sweep lief: gleich „abgelaufen“', (t) => {
  const { s, clock, problems } = store(t);
  const story = s.offerRemote({ uri: 'mxc://x/y', name: 'status.jpg', mime: 'image/jpeg', size: 900 * 1024, chatId: 'status', expiresAt: clock.t + DAY });
  const sid = Buffer.from(story.fileId).toString('hex');
  clock.t += DAY + 1;
  s.onQuery('dev1', query(sid));
  assert.equal(problems.at(-1).error.code, 'media_expired');
  assert.equal(s.entry(sid).uri, undefined);
});

test('Status von früher bekommen beim Start einen Ablauf, eigene Status-Uploads ebenso', (t) => {
  const { s, clock } = store(t);
  const old = s.offerRemote({ uri: 'mxc://x/old', name: 'alt.jpg', mime: 'image/jpeg', size: 900 * 1024, chatId: 'status' });
  const other = s.offerRemote({ uri: 'mxc://x/chat', name: 'chat.jpg', mime: 'image/jpeg', size: 900 * 1024, chatId: 'chat' });
  const oid = Buffer.from(old.fileId).toString('hex');
  const cid = Buffer.from(other.fileId).toString('hex');
  assert.equal(s.markStories((chatId) => chatId === 'status', DAY), 1);
  assert.equal(s.entry(oid).expiresAt, s.entry(oid).createdAt + DAY);
  assert.equal(s.entry(cid).expiresAt, null);
  assert.equal(s.markStories((chatId) => chatId === 'status', DAY), 0, 'nur einmal');

  // Eigener Status vom Gerät: adoptUpload mit Ablauf.
  const up = s.offerBytes({ name: 'mein.mp4', mime: 'video/mp4' }, crypto.randomBytes(10 * 1024));
  const at = clock.t + DAY;
  s.adoptUpload(up, { expiresAt: at });
  assert.equal(s.entry(Buffer.from(up.fileId).toString('hex')).expiresAt, at);
});
