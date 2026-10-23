'use strict';

// Ton und Speichern im Status-Betrachter (src/renderer/storymedia.js): gemerkte Wahl, Dateinamen, Textstücke je Zeile.
const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/storymedia');

function memory(initial = {}) {
  const data = { ...initial };
  return {
    data,
    storage: () => ({
      getItem: (k) => (k in data ? data[k] : null),
      setItem: (k, v) => {
        data[k] = String(v);
      },
      removeItem: (k) => {
        delete data[k];
      },
    }),
  };
}

test('Ton: ohne eigene Wahl mit Ton, sonst die gemerkte Wahl', () => {
  assert.equal(M.parseSound(null), null);
  assert.equal(M.parseSound('kaputt'), null);
  assert.equal(M.parseSound('off'), true);
  assert.equal(M.parseSound('on'), false);
  assert.equal(M.startMuted(null), false, 'automatisch mit Ton (sperrt der Browser das, stumm)');
  assert.equal(M.startMuted(true), true);
  assert.equal(M.startMuted(false), false);
});

test('Ton: Wahl übersteht Neuladen, gesperrter Speicher heißt automatisch', () => {
  const m = memory();
  assert.equal(M.loadSound(m.storage), null);
  M.saveSound(m.storage, true);
  assert.equal(m.data[M.SOUND_KEY], 'off');
  assert.equal(M.loadSound(m.storage), true);
  M.saveSound(m.storage, false);
  assert.equal(M.loadSound(m.storage), false);
  const blocked = () => {
    throw new Error('SecurityError');
  };
  assert.equal(M.loadSound(blocked), null);
  assert.doesNotThrow(() => M.saveSound(blocked, true));
});

test('Ton: ohne Wahl mit Ton, gemerkte Wahl gilt (die frühere Automatik gibt es nicht mehr)', () => {
  const m = memory();
  assert.equal(M.startMuted(M.loadSound(m.storage)), false, 'nichts gemerkt: mit Ton');
  M.saveSound(m.storage, true);
  assert.equal(M.startMuted(M.loadSound(m.storage)), true, 'gemerkt stumm');
  M.saveSound(m.storage, false);
  assert.equal(M.startMuted(M.loadSound(m.storage)), false, 'gemerkt mit Ton');
  assert.equal(typeof M.soundAfter, 'undefined', '„Ton automatisch“ ist weg');
  // Gesperrter Speicher: kein Fehler.
  assert.doesNotThrow(() =>
    M.saveSound(() => {
      throw new Error('SecurityError');
    }, null),
  );
});

test('Speichern: Dateinamen wie in der App, je Art die Endung', () => {
  const at = new Date(2026, 9, 4, 9, 41, 7).getTime();
  assert.equal(M.fileName(M.KIND.IMAGE, at), 'MeshUp_Status_20261004_094107.jpg');
  assert.equal(M.fileName(M.KIND.VIDEO, at), 'MeshUp_Status_20261004_094107.mp4');
  assert.equal(M.fileName(M.KIND.TEXT, at), 'MeshUp_Status_20261004_094107.png');
  assert.match(M.fileName(M.KIND.TEXT, null), /^MeshUp_Status_\d{8}_\d{6}\.png$/);
  assert.deepEqual(M.TEXT_IMAGE, { width: 1080, height: 1920 });
});

test('Textstatus als Bild: Zeichen je Zeile zu Stücken, die sich am Stück zeichnen lassen', () => {
  const ch = (text, left, top, w = 10, hgt = 30) => ({ text, left, top, right: left + w, bottom: top + hgt });
  const runs = M.lineRuns([ch('H', 0, 0), ch('a', 10, 0), ch('l', 20, 0), ch('\n', 30, 0, 0), ch('l', 5, 36), ch('o', 15, 36)]);
  assert.deepEqual(runs.map((r) => [r.text, r.left, r.top, r.right]), [['Hal', 0, 0, 30], ['lo', 5, 36, 25]]);
  // Lücke (etwa ein anderes Stück dazwischen) beginnt ein neues Stück.
  assert.equal(M.lineRuns([ch('a', 0, 0), ch('b', 40, 0)]).length, 2);
  // Von rechts nach links (Hebräisch): Textreihenfolge bleibt, das Stück wächst nach links.
  const rtl = M.lineRuns([ch('א', 90, 0), ch('ב', 80, 0), ch('ג', 70, 0)]);
  assert.deepEqual(rtl.map((r) => [r.text, r.left, r.right, r.dir]), [['אבג', 70, 100, 'rtl']]);
  assert.deepEqual(M.lineRuns([]), []);
});

test('Lesbarkeit: helle Textstatus (Leuchtdichte wie in der App) bekommen dunkle Schrift und Bedienelemente', () => {
  assert.equal(M.luminance('#FFFFFF'), 1);
  assert.equal(M.luminance('#000000'), 0);
  assert.ok(Math.abs(M.luminance('#777777') - 0.184) < 1e-3);
  assert.equal(M.luminance('#fff'), 1, 'Kurzform');
  assert.equal(M.luminance('#80FFFFFF'), 1, 'Alpha zählt nicht');
  assert.equal(M.luminance('kaputt'), null);
  assert.equal(M.luminance(null), null);
  // Alle Farben des Status-Editors (panels.js, Stories.BACKGROUNDS in der App) bleiben bei weißer Schrift.
  for (const c of ['#0078D4', '#7B47B8', '#1F7A72', '#B23A6B', '#E65100', '#2E7D4F', '#37474F', '#C2185B', '#5C6BC0', '#8D6E63']) {
    assert.equal(M.isLightBackground(c), false, c);
  }
  // Weiß, Gelb, Hellgrau und Pastell (etwa aus WhatsApp): hell.
  for (const c of ['#FFFFFF', '#FFEB3B', '#E0E0E0', '#FFF59D', '#A5D6A7', '#90CAF9', '#FFCC80']) assert.equal(M.isLightBackground(c), true, c);
  // Kräftige mittlere Farben behalten weiße Schrift; ohne Farbe nicht hell.
  for (const c of ['#FF8A8C', '#F48FB1', '#C69FCC', '#FF8A65']) assert.equal(M.isLightBackground(c), false, c);
  assert.equal(M.isLightBackground(''), false);
  assert.equal(M.LIGHT_LUMINANCE, 0.45);
});

test('Linkvorschau eines Status: Domain ohne „www.“, breite Bilder groß, quadratische klein', () => {
  assert.equal(M.linkHost('https://www.heise.de/news/x?y=1'), 'heise.de');
  assert.equal(M.linkHost('http://3dns.eu'), '3dns.eu');
  assert.equal(M.linkHost('kaputt'), 'kaputt', 'unlesbar: der Link selbst');
  assert.equal(M.linkHost(null), '');
  assert.equal(M.wideLinkImage(400, 225), true);
  assert.equal(M.wideLinkImage(130, 100), true, 'ab 1,3 : 1');
  assert.equal(M.wideLinkImage(120, 100), false);
  assert.equal(M.wideLinkImage(100, 100), false);
  assert.equal(M.wideLinkImage(0, 0), false, 'noch nicht geladen');
});

test('Aus dem Status in den Chat: ab Stufe 20 übers Handy, ältere Handys nur bei MeshUp-Kontakten', () => {
  const lucas = { key: 'a1'.repeat(32), mine: false, name: 'Lucas', network: null };
  const gerda = { key: 'x:0a1b2c3d:whatsapp:4915112345678', mine: false, name: 'Oma Gerda', network: 'whatsapp' };
  const mine = { key: 'ab'.repeat(32), mine: true, name: 'Anna' };
  const text = { id: 's1', network: null };
  const fromNet = { id: 's2', network: 'whatsapp' };
  // Neues Handy: „storyChat“ für jeden fremden Status – auch aus einem anderen Netz (der Einzelchat dort).
  assert.equal(M.chatWay(lucas, text, true), 'storyChat');
  assert.equal(M.chatWay(gerda, fromNet, true), 'storyChat');
  // Älteres Handy: MeshUp-Kontakte über „startChat“ mit dem Schlüssel, Netz-Kontakte gar nicht.
  assert.equal(M.chatWay(lucas, text, false), 'startChat');
  assert.equal(M.chatWay(gerda, fromNet, false), null);
  assert.equal(M.chatWay({ ...gerda, network: null }, text, false), null, 'x:-ID ohne Netz-Angabe: kein MeshUp-Schlüssel');
  assert.equal(M.chatWay(lucas, fromNet, false), null, 'Status aus einem Netz: nicht über startChat');
  assert.equal(M.chatWay({ ...lucas, key: 'A1'.repeat(32) }, text, false), null, 'nur Schlüssel, wie das Handy sie schickt');
  // Eigener Status: nichts (wie in der App); ohne Verfasser ebenso.
  assert.equal(M.chatWay(mine, text, true), null);
  assert.equal(M.chatWay(mine, text, false), null);
  assert.equal(M.chatWay(null, text, true), null);
});

test('Als Status posten: Fotos und Videos aus dem Chat, die auf dem Handy liegen', () => {
  const file = (mime, extra = {}) => ({ kind: 5, file: { mime, complete: true, ...extra } });
  assert.equal(M.fromMessage({ kind: 1, image: { w: 10, h: 10 } }), 'image');
  assert.equal(M.fromMessage(file('video/mp4')), 'video');
  assert.equal(M.fromMessage(file('image/png')), 'image');
  // Eigene Dateien, auch bevor der Stand „complete“ meldet.
  assert.equal(M.fromMessage(file('video/mp4', { complete: false, own: true })), 'video');
  // Foto noch nicht geladen, Datei unvollständig, kein Bild oder Video, Format, das der Editor nicht öffnet.
  assert.equal(M.fromMessage({ kind: 1 }), null);
  assert.equal(M.fromMessage(file('video/mp4', { complete: false })), null);
  assert.equal(M.fromMessage(file('application/pdf')), null);
  assert.equal(M.fromMessage(file('image/heic')), null);
  assert.equal(M.fromMessage(file('image/svg+xml')), null);
  assert.equal(M.fromMessage({ kind: 3, voice: {} }), null);
  // Gelöscht bzw. „Einmal ansehen“: nie.
  assert.equal(M.fromMessage({ kind: 1, image: {}, deleted: true }), null);
  assert.equal(M.fromMessage({ ...file('video/mp4'), viewOnce: true }), null);
  assert.equal(M.fromMessage(null), null);
});

test('Status-Übersicht wie in der App: ein Bogen je Status, ungesehene farbig, eigene immer', () => {
  assert.deepEqual(M.ringSegments([]), [{ start: -90, sweep: 360, color: false }], 'ohne Liste ein ganzer Ring wie gesehen');
  assert.deepEqual(M.ringSegments([], true), [{ start: -90, sweep: 360, color: true }], '… eigene farbig');
  assert.deepEqual(M.ringSegments([true]), [{ start: -90, sweep: 360, color: false }], 'ein gesehener: grau');
  const two = M.ringSegments([true, false]);
  assert.deepEqual(two.map((s) => s.color), [false, true], 'in zeitlicher Reihenfolge ab oben');
  assert.deepEqual(two.map((s) => s.sweep), [174, 174], '6° Abstand zwischen den Bögen');
  assert.deepEqual(two.map((s) => s.start), [-87, 93]);
  assert.ok(M.ringSegments([true, true, true], true).every((s) => s.color), 'eigene immer farbig');
  assert.equal(M.ringSegments(Array(40).fill(false)).length, 1, 'sehr viele: ein Ring');
  assert.match(M.arcPath(27, 25, -90, 360), /^M 27 2 A 25 25 0 1 1 27 52 A 25 25 0 1 1 27 2$/, 'ganzer Kreis aus zwei Hälften');
  assert.match(M.arcPath(27, 25, -90, 90), /^M 27 2 A 25 25 0 0 1 52 27$/);
});

test('Ring in Chatliste, Chat-Kopf und Info wie in der App: laufende Status, nicht eigene, nicht stummgeschaltete', () => {
  const now = 1000;
  const authors = [
    { key: 'me', mine: true, stories: [{ viewed: true, expires: 5000 }] },
    { key: 'lena', stories: [{ viewed: true, expires: 5000 }, { viewed: false, expires: 6000 }] },
    { key: 'x:wa:anna', network: 'whatsapp', stories: [{ viewed: false, expires: 3000 }] },
    { key: 'paul', muted: true, stories: [{ viewed: false, expires: 5000 }] },
    { key: 'alt', stories: [{ viewed: false, expires: 900 }] },
  ];
  assert.deepEqual(M.ringOf(authors, 'lena', now), [true, false], 'gesehen? in zeitlicher Reihenfolge');
  assert.deepEqual(M.ringOf(authors, 'x:wa:anna', now), [false], 'auch Kontakte in Netzen');
  assert.equal(M.ringOf(authors, 'me', now), null, 'eigene: kein Ring an einem Chat');
  assert.equal(M.ringOf(authors, 'paul', now), null, 'stummgeschaltet: kein Ring, auch kein grauer');
  assert.equal(M.ringOf(authors, 'alt', now), null, 'abgelaufen');
  assert.equal(M.ringOf(authors, 'mehmet', now), null, 'ohne Status');
  assert.equal(M.ringOf(null, 'lena', now), null, 'Status noch nicht geladen');
  assert.equal(M.ringOf(authors, null, now), null, 'Gruppe (kein Verfasser)');
  assert.equal(M.nextExpiry(authors, now), 3000, 'danach ist Annas Ring weg');
  assert.equal(M.nextExpiry(authors, 7000), null);
});

test('Filter der Übersicht wie in der App: Alle, MeshUp, je Netz', () => {
  const authors = [
    { key: 'me', mine: true, network: null },
    { key: 'a', network: null },
    { key: 'g', network: 'whatsapp', netLabel: 'WhatsApp' },
    { key: 'h', network: 'whatsapp', netLabel: 'WhatsApp' },
    { key: 's', network: 'signal', netLabel: null },
  ];
  assert.deepEqual(M.storyNetworks(authors), [{ network: 'whatsapp', label: 'WhatsApp' }, { network: 'signal', label: 'signal' }]);
  assert.deepEqual(M.storyNetworks([{ key: 'me', mine: true, network: 'whatsapp' }]), [], 'eigene zählen nicht');
  assert.deepEqual(M.filterAuthors(authors, null).map((a) => a.key), ['a', 'g', 'h', 's'], 'alle außer mir');
  assert.deepEqual(M.filterAuthors(authors, M.MESHUP).map((a) => a.key), ['a']);
  assert.deepEqual(M.filterAuthors(authors, 'whatsapp').map((a) => a.key), ['g', 'h']);
  assert.deepEqual(M.filterAuthors(null, null), []);
});
