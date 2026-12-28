'use strict';

// Handy-Simulator (tools/phone-sim.js), Stufe 18: Status-Datenschutz und Status vom Computer wie DesktopApi.kt;
// Stufe 19: Videos zuschneiden (trimStartMs/trimEndMs an storyPost und sendMedia); Stufe 20: aus dem Status in den Chat;
// Stufe 29: Erwähnungen in der Bildunterschrift (mentions an den Teilen von sendMedia).
const test = require('node:test');
const assert = require('node:assert/strict');
const { demoHandler, demoStoryAuthors } = require('../tools/phone-sim');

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
  assert.equal((await ask(h, { t: 'profile' })).storyVideoMaxMs, 90000, 'Status-Videos bis 90 s (Stufe 19)');
  assert.deepEqual(await ask(h, { t: 'stories' }), { authors: [], netStatus: null }, 'vorher keine eigenen Status');

  const bytes = mp4(120);
  const size = await upload(h, 'up-video-1', bytes, 'Urlaub.mp4');
  const { story } = await ask(h, { t: 'storyPost', upload: 'up-video-1', size, caption: '  Am See  ', alsoNet: true, mime: 'video/mp4' });
  assert.ok(story);
  assert.deepEqual(h.storyPosts.at(-1), { kind: 'video', mime: 'video/mp4', size, name: 'Urlaub.mp4', caption: 'Am See', alsoNet: true, ms: 120000, trim: null });
  const own = (await ask(h, { t: 'stories' })).authors[0];
  assert.equal(own.mine, true);
  const s = own.stories.find((x) => x.id === story);
  assert.equal(s.kind, 1);
  assert.equal(s.video, true);
  assert.equal(s.ms, 90000, 'ohne Zuschnitt auf die ersten 90 s gekürzt');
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

test('Stufe 19: Videostatus zugeschnitten, geprüft wie das Handy', async () => {
  const h = demoHandler();
  const post = async (id, seconds, fields) => {
    const size = await upload(h, id, mp4(seconds), `${id}.mp4`);
    return ask(h, { t: 'storyPost', upload: id, size, mime: 'video/mp4', ...fields });
  };
  const { story } = await post('up-t1', 180, { trimStartMs: 12000, trimEndMs: 102000 });
  assert.deepEqual(h.storyPosts.at(-1).trim, { startMs: 12000, endMs: 102000 });
  assert.equal((await ask(h, { t: 'stories' })).authors[0].stories.find((x) => x.id === story).ms, 90000);

  // Ohne Ende: 90 s ab dem Anfang; knapp hinter dem Ende (anders gemessen): bis zum Ende; Bruchteile gerundet.
  await post('up-t2', 180, { trimStartMs: 30000 });
  assert.deepEqual(h.storyPosts.at(-1).trim, { startMs: 30000, endMs: 120000 });
  await post('up-t3', 60, { trimStartMs: 1234.6, trimEndMs: 60400 });
  assert.deepEqual(h.storyPosts.at(-1).trim, { startMs: 1235, endMs: 60000 });

  for (const [fields, why] of [
    [{ trimStartMs: 0, trimEndMs: 90001 }, 'länger als 90 s'],
    [{ trimStartMs: -1, trimEndMs: 5000 }, 'negativ'],
    [{ trimStartMs: 5000, trimEndMs: 5000 }, 'leer'],
    [{ trimStartMs: 9000, trimEndMs: 5000 }, 'verkehrt herum'],
    [{ trimStartMs: 0, trimEndMs: 180501 }, 'hinter dem Ende'],
    [{ trimStartMs: '12000' }, 'keine Zahl'],
  ]) {
    await assert.rejects(post(`up-bad-${why}`, 180, fields), { code: 'BAD_REQUEST' }, why);
  }
  // An einem Foto gibt es nichts zu schneiden.
  await upload(h, 'up-photo-t', PNG, 'bild.png');
  await assert.rejects(ask(h, { t: 'storyPost', upload: 'up-photo-t', trimEndMs: 1000 }), { code: 'BAD_REQUEST' });
});

test('Stufe 19: sendMedia mit Zuschnitt an Videos, alles vor dem Senden geprüft', async () => {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  const v = await upload(h, 'up-m1', mp4(300), 'Lang.mp4');
  const p = await upload(h, 'up-m2', PNG, 'bild.png');
  const { job } = await ask(h, {
    t: 'sendMedia',
    chat: 'aa11',
    quality: 'original',
    items: [
      { upload: 'up-m1', size: v, name: 'Lang.mp4', mime: 'video/mp4', as: 'video', caption: ' Ausschnitt ', trimStartMs: 60000, trimEndMs: 250000 },
      { upload: 'up-m2', size: p, name: 'bild.png', mime: 'image/png', as: 'image' },
    ],
  });
  assert.ok(job);
  const sent = h.mediaSends.at(-1);
  assert.equal(sent.chat, 'aa11');
  assert.deepEqual(sent.items[0].trim, { startMs: 60000, endMs: 250000 }, 'im Chat ohne Höchstlänge');
  assert.equal(sent.items[0].caption, 'Ausschnitt');
  assert.equal(sent.items[1].trim, null);
  await new Promise((r) => setTimeout(r, 5));
  assert.deepEqual(events.at(-1), { t: 'event', e: 'progress', chat: 'aa11', job, done: true, error: null });

  // Ohne Ende bis zum Schluss.
  const w = await upload(h, 'up-m3', mp4(40), 'Kurz.mp4');
  await ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m3', size: w, as: 'video', trimStartMs: 10000 }] });
  assert.deepEqual(h.mediaSends.at(-1).items[0].trim, { startMs: 10000, endMs: 40000 });

  // Fehler: nichts wird gesendet, die Uploads bleiben.
  const count = h.mediaSends.length;
  const x = await upload(h, 'up-m4', mp4(40), 'X.mp4');
  const y = await upload(h, 'up-m5', PNG, 'y.png');
  await assert.rejects(
    ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m4', size: x, as: 'video' }, { upload: 'up-m5', size: y, as: 'image', trimEndMs: 1000 }] }),
    { code: 'BAD_REQUEST' },
    'Zuschnitt an einem Foto',
  );
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m4', size: x, as: 'video', trimEndMs: 41000 }] }), { code: 'BAD_REQUEST' });
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m4', size: x, as: 'video', trimStartMs: null, trimEndMs: [5] }] }), { code: 'BAD_REQUEST' });
  await assert.rejects(ask(h, { t: 'sendMedia', items: [{ upload: 'up-m4', size: x, as: 'video' }] }), { code: 'CHAT_MISSING' });
  assert.equal(h.mediaSends.length, count);
  // Länge nicht lesbar (kein MP4): wie das Handy VIDEO.
  const webm = Buffer.concat([Buffer.from([0x1a, 0x45, 0xdf, 0xa3]), Buffer.alloc(64)]);
  await upload(h, 'up-m6', webm, 'clip.webm');
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m6', as: 'video', trimEndMs: 1000 }] }), { code: 'VIDEO' });
  // Mit korrektem Zuschnitt geht es danach.
  await ask(h, { t: 'sendMedia', chat: 'aa11', items: [{ upload: 'up-m4', size: x, as: 'video', trimEndMs: 40400 }] });
  assert.deepEqual(h.mediaSends.at(-1).items[0].trim, { startMs: 0, endMs: 40000 });
});

test('Stufe 20: aus dem Status in den Chat wie DesktopApi.storyChat, ältere Handys über startChat', async () => {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  h.storyAuthors.push(...demoStoryAuthors());
  const authors = (await ask(h, { t: 'stories' })).authors;
  assert.deepEqual(authors.map((a) => a.name), ['Lucas Brandt', 'Oma Gerda']);

  // MeshUp-Kontakt: sein bestehender Einzelchat, kein neuer.
  assert.deepEqual(await ask(h, { t: 'storyChat', story: 'demo-lucas-1' }), { chat: 'aa11' });
  assert.equal(events.length, 0);
  // Kontakt in WhatsApp: Der Einzelchat dort entsteht (Ereignis „chats“), beim zweiten Mal derselbe.
  const { chat } = await ask(h, { t: 'storyChat', story: 'demo-gerda-0' });
  const net = (await ask(h, { t: 'chats' })).chats.find((c) => c.id === chat);
  assert.equal(net.network, 'whatsapp');
  assert.equal(net.netLabel, 'WhatsApp');
  assert.equal(net.title, 'Oma Gerda');
  assert.equal(net.peerKey, null, 'Netz-Chats ohne MeshUp-Schlüssel');
  assert.equal(events.at(-1).e, 'chats');
  assert.deepEqual(await ask(h, { t: 'storyChat', story: 'demo-gerda-0' }), { chat });
  assert.deepEqual(h.storyChats.map((x) => x.t), ['storyChat', 'storyChat', 'storyChat']);

  // Fehler wie das Handy: unbekannter bzw. eigener Status, Bridge antwortet nicht (nur beim Anlegen).
  await assert.rejects(ask(h, { t: 'storyChat', story: 'gibt-es-nicht' }), { code: 'STORY_NOT_FOUND' });
  const { story: own } = await ask(h, { t: 'storyPost', text: 'Meiner' });
  await assert.rejects(ask(h, { t: 'storyChat', story: own }), { code: 'NOT_ALLOWED' });
  const tom = { key: 'x:0a1b2c3d:whatsapp:4917000000000', mine: false, name: 'Tom (WhatsApp)', network: 'whatsapp', netLabel: 'WhatsApp', unseen: true, muted: false, bridgeDown: true, stories: [{ ...authors[1].stories[0], id: 'demo-tom-0' }] };
  h.storyAuthors.push(tom);
  assert.ok(!(await ask(h, { t: 'stories' })).authors.some((a) => 'bridgeDown' in a), 'nur Felder wie vom Handy');
  await assert.rejects(ask(h, { t: 'storyChat', story: 'demo-tom-0' }), { code: 'START_FAILED' });

  // Ältere Handys: „startChat“ mit dem Schlüssel – nur MeshUp-Kontakte, neue Einzelchats tragen den Schlüssel als ID.
  assert.deepEqual(await ask(h, { t: 'startChat', key: 'a1'.repeat(32) }), { chat: 'aa11' });
  assert.deepEqual(await ask(h, { t: 'startChat', key: 'd4'.repeat(32) }), { chat: 'd4'.repeat(32) });
  await assert.rejects(ask(h, { t: 'startChat', key: h.storyAuthors[1].key }), { code: 'CONTACT_MISSING' });

  // Stummschalten aus dem Betrachter: auch Kontakte in anderen Netzen.
  await ask(h, { t: 'storyMute', key: h.storyAuthors[1].key, muted: true });
  assert.equal((await ask(h, { t: 'stories' })).authors.find((a) => a.name === 'Oma Gerda').muted, true);
  await assert.rejects(ask(h, { t: 'storyMute', key: 'kaputt' }), { code: 'CONTACT_MISSING' });
  // Gesehen auch bei fremden Status.
  await ask(h, { t: 'storySeen', story: 'demo-lucas-0' });
  assert.equal(h.storyAuthors[0].stories[0].viewed, true);
});

test('Stufe 29: sendMedia mit Erwähnungen in der Bildunterschrift – wie das Handy um den Leerraum davor verschoben', async () => {
  const h = demoHandler();
  const p = await upload(h, 'up-mn1', PNG, 'bild.png');
  const q = await upload(h, 'up-mn2', PNG, 'zwei.png');
  const tom = 'dd44';
  await ask(h, {
    t: 'sendMedia',
    chat: 'g1',
    items: [
      { upload: 'up-mn1', size: p, as: 'image', caption: '  @Tom und @alle ', mentions: [{ id: tom, start: 2, length: 4 }, { id: '*', start: 11, length: 5 }] },
      // Nur Leerraum: keine Bildunterschrift, keine Erwähnungen.
      { upload: 'up-mn2', size: q, as: 'image', caption: '   ', mentions: [{ id: tom, start: 0, length: 2 }] },
    ],
  });
  const [first, second] = h.mediaSends.at(-1).items;
  assert.equal(first.caption, '@Tom und @alle');
  assert.deepEqual(first.mentions, [{ id: tom, start: 0, length: 4 }, { id: '*', start: 9, length: 5 }]);
  assert.equal(second.caption, null);
  assert.deepEqual(second.mentions, []);
  // Ältere Computer schicken keine mentions – nur der Text.
  const r = await upload(h, 'up-mn3', PNG, 'drei.png');
  await ask(h, { t: 'sendMedia', chat: 'g1', items: [{ upload: 'up-mn3', size: r, as: 'image', caption: '@Tom' }] });
  assert.deepEqual(h.mediaSends.at(-1).items[0].mentions, []);
});

test('Stufe 33: aus „Gesehen von“ in den Chat mit dem Betrachter wie DesktopApi.storyChat mit viewer', async () => {
  const h = demoHandler();
  const { story } = await ask(h, { t: 'storyPost', text: 'Meiner' });
  const tom = { key: 'x:0a1b2c3d:whatsapp:4917000000000', name: 'Tom', at: Date.now(), liked: true, netLabel: 'WhatsApp', network: 'whatsapp' };
  const gone = { ...tom, key: 'x:0a1b2c3d:whatsapp:4917000000001', name: 'Weg', liked: false, bridgeDown: true };
  h.storyViewers.set(story, [{ key: ALL[0], name: 'Anna', at: Date.now(), liked: false, netLabel: null }, tom, gone]);
  // „storyViews“ nur mit den Feldern des Handys.
  const views = (await ask(h, { t: 'storyViews', story })).views;
  assert.deepEqual(views.map((v) => Object.keys(v).sort()), views.map(() => ['at', 'key', 'liked', 'name', 'netLabel']));
  assert.deepEqual(views.map((v) => v.name), ['Anna', 'Tom', 'Weg']);

  // MeshUp-Kontakt: sein Einzelchat; Betrachter aus WhatsApp: der Einzelchat dort.
  assert.deepEqual(await ask(h, { t: 'storyChat', story, viewer: ALL[0] }), { chat: 'aa11' });
  const { chat } = await ask(h, { t: 'storyChat', story, viewer: tom.key });
  assert.equal((await ask(h, { t: 'chats' })).chats.find((c) => c.id === chat).network, 'whatsapp');
  assert.deepEqual(h.storyChats.map((x) => x.viewer), [ALL[0], tom.key]);
  // Fehler wie das Handy: kein Betrachter, Bridge antwortet nicht, fremder Status.
  await assert.rejects(ask(h, { t: 'storyChat', story, viewer: ALL[3] }), { code: 'START_FAILED' });
  await assert.rejects(ask(h, { t: 'storyChat', story, viewer: gone.key }), { code: 'START_FAILED' });
  h.storyAuthors.push(...demoStoryAuthors());
  await assert.rejects(ask(h, { t: 'storyChat', story: 'demo-lucas-1', viewer: ALL[0] }), { code: 'NOT_ALLOWED' });
});

test('Stufe 40: „storyPost“ mit Ebenen vom Status-Editor – gelesen wie DesktopStoryOverlays, ohne Felder wie bisher', async () => {
  const L = require('../src/renderer/storylayers');
  const h = demoHandler();
  const size = await upload(h, 'up-layers-1', PNG, 'Strand.png');
  const fields = L.toRequest(
    [
      L.textLayer(1, { text: 'Hallo', color: 0xffe53935, size: 1.5, highlight: { kind: 'box', alpha: 0.6 } }),
      L.emojiLayer(2, '😎'),
      L.stickerLayer(3, 'ab'.repeat(32), 512, 512),
      { ...L.emojiLayer(4, '🙂'), kind: 'gif' },
    ],
    [{ color: 0xff1e88e5, width: 0.012, points: [[0.1, 0.1], [0.5, 0.9]] }],
  );
  assert.equal(fields.overlays.length, 3, 'eine unbekannte Art schickt der Computer gar nicht');
  const { story } = await ask(h, { t: 'storyPost', upload: 'up-layers-1', size, caption: 'Sonne', ...fields, overlays: [...fields.overlays, { kind: 'gif', text: 'x' }, { kind: 'sticker' }] });
  assert.ok(story);
  const post = h.storyPosts.at(-1);
  assert.equal(post.kind, 'image');
  assert.deepEqual(post.overlays.map((o) => o.kind), ['text', 'emoji', 'sticker'], 'Unbekanntes und Sticker ohne ID fallen weg');
  assert.equal(post.overlays[0].text, 'Hallo');
  assert.equal(post.overlays[0].color, 0xffe53935 | 0);
  assert.equal(post.overlays[0].highlight.kind, 'box');
  assert.equal(post.overlays[2].sticker, 'ab'.repeat(32));
  assert.deepEqual(post.strokes[0].points, [[0.1, 0.1], [0.5, 0.9]]);
  // Ohne Felder (ältere Computer): wie bisher, kein overlays am Eintrag.
  const size2 = await upload(h, 'up-layers-2', PNG, 'Nacht.png');
  await ask(h, { t: 'storyPost', upload: 'up-layers-2', size: size2 });
  assert.deepEqual(Object.keys(h.storyPosts.at(-1)).sort(), ['alsoNet', 'caption', 'kind', 'mime', 'name', 'size']);
});

test('Stufe 48: „Einmal ansehen“ an „sendMedia“ wie DesktopViewOnce.choice – ein Foto bzw. Video, im Netz-Chat laut netCaps', async () => {
  const h = demoHandler();
  h.extraChats.push(
    { id: 'x:ac8bed5d:wa', title: 'Oma Gerda', network: 'whatsapp', netCaps: { reply: true, viewOnce: true } },
    { id: 'x:ac8bed5d:sc', title: 'Lucas', network: 'snapchat', netCaps: { reply: true, viewOnce: false } },
    { id: 'x:ac8bed5d:sg', title: 'Mia', network: 'signal', netCaps: { reply: true, viewOnce: true, viewOnceKinds: ['image'] } },
  );
  // MeshUp-Chat: ein Foto mit Bildunterschrift – die fällt weg.
  const p = await upload(h, 'vo-1', PNG, 'bild.png');
  await ask(h, { t: 'sendMedia', chat: 'aa11', viewOnce: true, items: [{ upload: 'vo-1', size: p, name: 'bild.png', mime: 'image/png', as: 'image', caption: 'geheim', mentions: [] }] });
  const sent = h.mediaSends.at(-1);
  assert.equal(sent.viewOnce, true);
  assert.equal(sent.items[0].caption, null);
  // WhatsApp mit viewOnce: Video geht.
  const v = await upload(h, 'vo-2', mp4(10), 'clip.mp4');
  await ask(h, { t: 'sendMedia', chat: 'x:ac8bed5d:wa', viewOnce: true, items: [{ upload: 'vo-2', size: v, as: 'video' }] });
  assert.equal(h.mediaSends.at(-1).chat, 'x:ac8bed5d:wa');
  assert.equal(h.mediaSends.at(-1).viewOnce, true);
  // Abgelehnt (VIEW_ONCE, nichts gesendet, Upload bleibt): Netz ohne viewOnce, Art nicht in viewOnceKinds, zwei Teile, Datei.
  const count = h.mediaSends.length;
  const w = await upload(h, 'vo-3', mp4(10), 'clip.mp4');
  const q = await upload(h, 'vo-4', PNG, 'b.png');
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'x:ac8bed5d:sc', viewOnce: true, items: [{ upload: 'vo-4', size: q, as: 'image' }] }), { code: 'VIEW_ONCE' });
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'x:ac8bed5d:sg', viewOnce: true, items: [{ upload: 'vo-3', size: w, as: 'video' }] }), { code: 'VIEW_ONCE' });
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'aa11', viewOnce: true, items: [{ upload: 'vo-3', size: w, as: 'video' }, { upload: 'vo-4', size: q, as: 'image' }] }), { code: 'VIEW_ONCE' });
  await assert.rejects(ask(h, { t: 'sendMedia', chat: 'aa11', viewOnce: true, items: [{ upload: 'vo-4', size: q, as: 'file' }] }), { code: 'VIEW_ONCE' });
  assert.equal(h.mediaSends.length, count);
  // Signal: Foto geht; ohne viewOnce wie bisher (false).
  await ask(h, { t: 'sendMedia', chat: 'x:ac8bed5d:sg', viewOnce: true, items: [{ upload: 'vo-4', size: q, as: 'image' }] });
  assert.equal(h.mediaSends.at(-1).viewOnce, true);
  await ask(h, { t: 'sendMedia', chat: 'x:ac8bed5d:sc', items: [{ upload: 'vo-3', size: w, as: 'video' }] });
  assert.equal(h.mediaSends.at(-1).viewOnce, false);
});

test('Stufe 68: Wetter mit festen Antworten – Orte merkt sich das Handy, den Standort gibt es ohne Koordinaten', async () => {
  const h = demoHandler();
  assert.deepEqual((await ask(h, { t: 'storyTools' })).weather.places.map((p) => p.name), ['Tromsø']);
  const { places } = await ask(h, { t: 'storyWeather', action: 'search', query: 'ham' });
  assert.deepEqual(places.map((p) => p.name), ['Hamburg', 'Hamm']);
  const r = await ask(h, { t: 'storyWeather', action: 'weather', ...places[0] });
  assert.deepEqual([r.weather.name, r.weather.kind, r.weather.celsius], ['Hamburg', 'rain', 12.4]);
  assert.deepEqual(r.places.map((p) => p.name), ['Hamburg', 'Tromsø']);
  assert.ok(r.places.every((p) => !('lat' in p)), 'gemerkte Orte ohne Koordinaten – für sie genügt der Name');
  assert.equal((await ask(h, { t: 'storyWeather', action: 'weather', name: 'Tromsø', details: 'Troms, Norwegen' })).weather.kind, 'snow');
  const here = await ask(h, { t: 'storyWeather', action: 'here' });
  assert.deepEqual(Object.keys(here.weather).sort(), ['celsius', 'fahrenheit', 'high', 'kind', 'low', 'name', 'night']);
  h.storyTools.weather.enabled = false;
  await assert.rejects(ask(h, { t: 'storyWeather', action: 'search', query: 'ham' }), { code: 'WEATHER_OFF' });
});

test('Stufe 68: Musik – suchen, laden, in Stücken holen und samt Ausschnitt posten', async () => {
  const h = demoHandler();
  const start = await ask(h, { t: 'storyMusic', action: 'start' });
  assert.equal(start.now.title, 'Sommer am See');
  assert.equal(start.liked.length, 2);
  const [track] = (await ask(h, { t: 'storyMusic', action: 'search', query: 'nord' })).tracks;
  assert.equal(track.title, 'Nordlicht');
  // Die Nummer der Anfrage (id) ist nicht die des Titels (track).
  assert.equal((await ask(h, { id: 99, t: 'storyMusic', action: 'cover', track: track.id, side: 160 })).mime, 'image/png');
  assert.deepEqual(await ask(h, { t: 'storyMusic', action: 'cover', track: 13, side: 160 }), {}, 'ohne Cover');
  await assert.rejects(ask(h, { t: 'fileInfo', storyMusic: track.id }), /Nur auf dem Handy/, 'erst laden');
  assert.deepEqual(await ask(h, { t: 'storyMusic', action: 'load', track: track.id, seconds: 24 }), { ready: false, progress: 0.5 });
  assert.equal((await ask(h, { t: 'storyMusic', action: 'load', track: track.id, seconds: 24 })).ready, true);
  const info = await ask(h, { t: 'fileInfo', storyMusic: track.id });
  const parts = [];
  for (let index = 0; index < info.chunks; index++) parts.push(Buffer.from((await ask(h, { t: 'fileChunk', storyMusic: track.id, index })).data, 'base64'));
  const bytes = Buffer.concat(parts);
  assert.equal(bytes.length, info.size);
  assert.equal(bytes.toString('latin1', 0, 4), 'RIFF');

  const size = await upload(h, 'mu-1', PNG, 'status.png');
  await ask(h, { t: 'storyPost', upload: 'mu-1', size, linkCard: false, music: { track, startMs: 2000, endMs: 17000 } });
  const post = h.storyPosts.at(-1);
  assert.deepEqual([post.kind, post.linkCard, post.music.track.id, post.music.startMs, post.music.endMs], ['image', false, 11, 2000, 17000]);
  const bad = await upload(h, 'mu-2', PNG, 'status.png');
  await assert.rejects(ask(h, { t: 'storyPost', upload: 'mu-2', size: bad, music: { track, startMs: 5000, endMs: 5000 } }), { code: 'BAD_REQUEST' });

  // Video: die Ebenen als fertiges, durchsichtiges Bild.
  const v = await upload(h, 'mu-3', mp4(10), 'clip.mp4');
  const o = await upload(h, 'mu-4', PNG, 'overlay.png');
  await ask(h, { t: 'storyPost', upload: 'mu-3', size: v, mime: 'video/mp4', overlay: 'mu-4', overlaySize: o });
  assert.deepEqual([h.storyPosts.at(-1).kind, h.storyPosts.at(-1).overlay.length], ['video', PNG.length]);
});
