'use strict';

// Handy-Simulator (tools/phone-sim.js), Stufe 18: Status-Datenschutz und Status vom Computer wie DesktopApi.kt.
const test = require('node:test');
const assert = require('node:assert/strict');
const { demoHandler } = require('../tools/phone-sim');

const ALL = ['a1', 'b2', 'c3', 'd4'].map((k) => k.repeat(32));

/** Anfrage an den Simulator – synchrone Fehler als abgelehnte Promise. */
const ask = async (h, req) => h(req);

/** Kleines MP4: ftyp und mvhd mit 45 s Dauer (Zeitbasis 1000). */
function mp4(seconds = 45) {
  const ftyp = Buffer.concat([Buffer.from([0, 0, 0, 0x18]), Buffer.from('ftypisom'), Buffer.from([0, 0, 2, 0]), Buffer.from('isommp41')]);
  const mvhd = Buffer.alloc(108);
  mvhd.writeUInt32BE(108, 0);
  mvhd.write('mvhd', 4, 'latin1');
  mvhd.writeUInt32BE(1000, 20);
  mvhd.writeUInt32BE(seconds * 1000, 24);
  return Buffer.concat([ftyp, mvhd, Buffer.alloc(4096, 7)]);
}

const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.alloc(64)]);

async function upload(h, id, bytes, name) {
  await ask(h, { t: 'upload', upload: id, name, offset: 0, data: bytes.toString('base64') });
  return bytes.length;
}

test('Status-Datenschutz: lesen und speichern wie die App', async () => {
  const h = demoHandler();
  assert.deepEqual(await ask(h, { t: 'storyPrivacy' }), { mode: 'contacts', except: [], only: [] });
  // Schlüssel stammen aus „contacts“.
  const keys = (await ask(h, { t: 'contacts' })).contacts.map((c) => c.key);
  assert.deepEqual(keys.sort(), [...ALL].sort());

  await ask(h, { t: 'storyPrivacySet', mode: 'except', except: [ALL[1], 'ff'.repeat(32), 5, ALL[0], ALL[1]] });
  assert.deepEqual(await ask(h, { t: 'storyPrivacy' }), { mode: 'except', except: [ALL[0], ALL[1]], only: [] }, 'unbekannte fallen weg');

  await ask(h, { t: 'storyPrivacySet', mode: 'only', only: [] });
  assert.deepEqual(await ask(h, { t: 'storyPrivacy' }), { mode: 'only', except: [ALL[0], ALL[1]], only: [] }, 'leer erlaubt, die andere Liste bleibt');

  await ask(h, { t: 'storyPrivacySet', mode: 'except' });
  assert.deepEqual((await ask(h, { t: 'storyPrivacy' })).except, [ALL[0], ALL[1]], 'ohne Liste bleibt die gespeicherte');

  await ask(h, { t: 'storyPrivacySet', mode: 'contacts', except: [] });
  assert.deepEqual(await ask(h, { t: 'storyPrivacy' }), { mode: 'contacts', except: [ALL[0], ALL[1]], only: [] });

  await assert.rejects(ask(h, { t: 'storyPrivacySet', mode: 'alle' }), { code: 'BAD_REQUEST' });
  await assert.rejects(ask(h, { t: 'storyPrivacySet' }), { code: 'BAD_REQUEST' });
  await assert.rejects(ask(h, { t: 'storyPrivacySet', mode: 'only', only: ALL[0] }), { code: 'BAD_REQUEST' });
  assert.equal((await ask(h, { t: 'storyPrivacy' })).mode, 'contacts', 'bei einem Fehler ändert sich nichts');
});

test('Videostatus vom Computer: laut mime oder am Kopf, gekürzt angezeigt, abspielbar', async () => {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  assert.equal((await ask(h, { t: 'profile' })).storyVideoMaxMs, 30000);
  assert.deepEqual(await ask(h, { t: 'stories' }), { authors: [], netStatus: null }, 'vorher keine eigenen Status');

  const bytes = mp4(45);
  const size = await upload(h, 'up-video-1', bytes, 'Urlaub.mp4');
  const { story } = await ask(h, { t: 'storyPost', upload: 'up-video-1', size, caption: '  Am See  ', alsoNet: true, mime: 'video/mp4' });
  assert.ok(story);
  assert.deepEqual(h.storyPosts.at(-1), { kind: 'video', mime: 'video/mp4', size, name: 'Urlaub.mp4', caption: 'Am See', alsoNet: true, ms: 45000 });
  const own = (await ask(h, { t: 'stories' })).authors[0];
  assert.equal(own.mine, true);
  const s = own.stories.find((x) => x.id === story);
  assert.equal(s.kind, 1);
  assert.equal(s.video, true);
  assert.equal(s.ms, 30000, 'auf die ersten 30 s gekürzt');
  assert.equal(s.text, 'Am See');
  assert.equal(s.alsoNet, true);
  assert.equal(events.at(-1).e, 'stories');
  assert.ok(events.at(-1).authors[0].stories.some((x) => x.id === story));

  const info = await ask(h, { t: 'fileInfo', story });
  assert.equal(info.size, bytes.length);
  assert.equal(info.complete, true);
  const chunk = await ask(h, { t: 'fileChunk', story, index: 0 });
  assert.ok(Buffer.from(chunk.data, 'base64').equals(bytes.subarray(0, info.chunkSize)));
  assert.equal((await ask(h, { t: 'storyMedia', story })).mime, 'image/png', 'Vorschaubild');

  // Ohne mime: am Kopf erkannt.
  await upload(h, 'up-video-2', mp4(10), 'clip.bin');
  const second = await ask(h, { t: 'storyPost', upload: 'up-video-2' });
  assert.equal(h.storyPosts.at(-1).kind, 'video');
  assert.equal((await ask(h, { t: 'stories' })).authors[0].stories.find((x) => x.id === second.story).ms, 10000);

  await ask(h, { t: 'storyDelete', story });
  assert.ok(!(await ask(h, { t: 'stories' })).authors[0].stories.some((x) => x.id === story));
});

test('Fotos wie bisher, Fehler wie das Handy', async () => {
  const h = demoHandler();
  await upload(h, 'up-photo-1', PNG, 'bild.png');
  const { story } = await ask(h, { t: 'storyPost', upload: 'up-photo-1', size: PNG.length, caption: null });
  assert.equal(h.storyPosts.at(-1).kind, 'image');
  assert.equal((await ask(h, { t: 'storyMedia', story })).mime, 'image/png');

  await upload(h, 'up-photo-2', PNG, 'bild.png');
  await assert.rejects(ask(h, { t: 'storyPost', upload: 'up-photo-2', mime: 'video/mp4' }), { code: 'VIDEO' });
  await upload(h, 'up-x', Buffer.from('kein Bild'), 'x.txt');
  await assert.rejects(ask(h, { t: 'storyPost', upload: 'up-x' }), { code: 'IMAGE' });
  await assert.rejects(ask(h, { t: 'storyPost', upload: 'fehlt' }), { code: 'UPLOAD' });
  await assert.rejects(ask(h, { t: 'storyPost', text: '  ' }), { code: 'NO_TEXT' });
  const text = await ask(h, { t: 'storyPost', text: 'Hallo', background: '#7b47b8', font: 1 });
  assert.equal((await ask(h, { t: 'stories' })).authors[0].stories.find((x) => x.id === text.story).background, '#7B47B8');
  // Fremde bzw. unbekannte Status wie bisher nur auf dem Handy.
  await assert.rejects(ask(h, { t: 'storyMedia', story: 'gibt-es-nicht' }), /Nur auf dem Handy/);
});
