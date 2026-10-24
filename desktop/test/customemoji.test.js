'use strict';

// Eigene Emoji der Netze am Computer, Stufe 41: Regeln wie CustomEmojis.kt (customemoji.js), Darstellung als <img> im Text
// (textformat.js – Formatierung, Links und Erwähnungen bleiben), Funktionsstufe (phonecompat.js), Bilder nach Inhalt auf der
// Platte (main/files.js) und der Handy-Simulator („customEmoji“, Nachrichten mit emojis, Reaktionen mit image).
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const E = require('../src/renderer/customemoji');
const F = require('../src/renderer/textformat');
const M = require('../src/renderer/mentions');
const C = require('../src/renderer/phonecompat');
const { MediaCache, CachedRequests } = require('../src/main/files');
const { demoHandler } = require('../tools/phone-sim');

const A = 'a'.repeat(64);
const B = 'b'.repeat(64);
const e = (id, name, start, o = {}) => ({ start, length: name.length, name, id, ...o });

test('Stufe 41: eigene Emoji erst ab dieser Stufe des Handys – nur „customEmoji“ ist neu', () => {
  assert.ok(C.API_LEVEL >= 41);
  assert.equal(C.FEATURE_LEVEL.customEmoji, 41);
  assert.equal(C.requiredLevel('customEmoji'), 41);
  assert.ok(!C.supports(40, 'customEmoji'), 'ältere Handys schicken keine – dann bleibt der Kurzname');
  assert.ok(C.supports(41, 'customEmoji'));
  assert.equal(E.REQUEST, 'customEmoji');
});

test('clean: nur Bereiche, die zum Text passen – UTF-16, sortiert, ohne Überlappung, höchstens MAX', () => {
  const text = '😀 :steamhappy: und :sad:';
  // „😀“ sind zwei UTF-16-Einheiten: der Name steht bei 3.
  const ok = [e(B, ':sad:', 20), e(A, ':steamhappy:', 3, { animated: true, w: 54, h: 27 })];
  assert.deepEqual(E.clean(ok, text), [
    { start: 3, length: 12, name: ':steamhappy:', id: A, animated: true, w: 54, h: 27 },
    { start: 20, length: 5, name: ':sad:', id: B, animated: false, w: 0, h: 0 },
  ]);
  assert.deepEqual(E.clean([e(A, ':steamhappy:', 2)], text), [], 'Text an der Stelle ist nicht der Name');
  assert.deepEqual(E.clean([e(A, ':sad:', 22)], text), [], 'außerhalb des Texts');
  assert.deepEqual(E.clean([{ ...e(A, ':sad:', 20), length: 4 }], text), [], 'Länge passt nicht zum Namen');
  assert.deepEqual(E.clean([e('xyz', ':sad:', 20)], text), [], 'keine gültige Kennung');
  assert.deepEqual(E.clean([e(A, '', 0)], text), [], 'leerer Name');
  assert.deepEqual(E.clean([e(A, ':steamhappy:', 3), e(B, ':steamhappy:', 3)], text).map((x) => x.id), [A], 'überlappend: der erste bleibt');
  assert.deepEqual(E.clean(null, text), []);
  assert.deepEqual(E.clean(ok, ''), []);
  const many = Array.from({ length: 150 }, (_, i) => e(A, ':x:', i * 3));
  assert.equal(E.clean(many, ':x:'.repeat(150)).length, E.MAX);
});

test('shift: Erwähnungen mit anderem Namen – Emoji dahinter rücken mit, überlappende fallen weg', () => {
  const raw = '@Anna :steamhappy: @Bea';
  const mentions = [{ id: 'a', start: 0, length: 5 }, { id: 'b', start: 19, length: 4 }];
  const shown = M.display(raw, mentions, (id) => (id === 'a' ? 'Anna Schmidt' : null));
  assert.equal(shown.text, '@Anna Schmidt :steamhappy: @Bea');
  const moved = E.shift(E.clean([e(A, ':steamhappy:', 6)], raw), mentions, shown.mentions);
  assert.deepEqual(E.clean(moved, shown.text).map((x) => x.start), [14]);
  assert.deepEqual(E.shift([e(A, 'na :', 3)], mentions, shown.mentions), [], 'überlappt eine Erwähnung');
  assert.deepEqual(E.shift([e(A, ':x:', 0)], mentions, []), [], 'Listen passen nicht zusammen');
});

test('count und widthEm: nur Emoji (auch eigene) groß, Breite nach Seitenverhältnis', () => {
  const seg = new Intl.Segmenter('de', { granularity: 'grapheme' });
  const emojiCount = (t) => {
    let n = 0;
    for (const { segment } of seg.segment((t || '').trim())) {
      if (/^\s+$/u.test(segment)) continue;
      if (!/\p{Extended_Pictographic}/u.test(segment) || ++n > 3) return 0;
    }
    return n;
  };
  const text = ' :steamhappy: 👍 :steamhappy: ';
  const spans = E.clean([e(A, ':steamhappy:', 1), e(A, ':steamhappy:', 17)], text);
  assert.equal(E.count(text, spans, emojiCount), 3);
  assert.equal(E.count(':steamhappy: hallo', E.clean([e(A, ':steamhappy:', 0)], ':steamhappy: hallo'), emojiCount), 0);
  assert.equal(E.count(':steamhappy:', [], emojiCount), 0, 'ohne Bereich bleibt es Text');
  assert.equal(E.replaced('a :x: b', [e(A, ':x:', 2)], '#'), 'a # b');
  assert.equal(E.widthEm({ w: 54, h: 54 }), 1.25);
  assert.equal(E.widthEm({ w: 200, h: 50 }), 3.75, 'höchstens 3:1');
  assert.equal(E.widthEm({}), 1.25);
});

/** Kleines DOM für render() unter Node. */
function makeDoc() {
  const el = (tag) => ({
    tag,
    attrs: {},
    className: '',
    children: [],
    setAttribute(k, v) {
      this.attrs[k] = v;
    },
    append(...kids) {
      this.children.push(...kids);
    },
  });
  return { createElement: el, createTextNode: (t) => ({ text: t }) };
}

function dump(n) {
  if (n.text !== undefined) return n.text;
  if (n.tag === 'img') return `<img ${n.attrs.alt} ${n.attrs['data-emoji'].slice(0, 4)}>`;
  return { [`${n.tag}${n.className ? `.${n.className.split(' ').join('.')}` : ''}`]: n.children.map(dump) };
}

test('Anzeige: <img class="custom-emoji"> mit alt und title = Kurzname – Formatierung, Links und Erwähnungen bleiben', () => {
  const doc = makeDoc();
  const filled = [];
  const text = '*Gewonnen :steamhappy:* @Anna 3dns.eu :sad:';
  const emojis = E.clean([e(A, ':steamhappy:', 10), e(B, ':sad:', 38)], text);
  const nodes = F.render(text, {
    doc,
    links: (t) => [...t.matchAll(/3dns\.eu/g)].map((m) => ({ start: m.index, end: m.index + m[0].length, url: 'https://3dns.eu' })),
    mentions: [{ id: 'a', start: 24, length: 5, me: false, open: false }],
    emojis,
    emojiImage: (img, x) => filled.push([img.className, x.id]),
  });
  assert.deepEqual(nodes.map(dump), [
    { strong: ['Gewonnen ', `<img :steamhappy: ${A.slice(0, 4)}>`] },
    ' ',
    { 'span.mention': ['@Anna'] },
    ' ',
    { a: ['3dns.eu'] },
    ' ',
    `<img :sad: ${B.slice(0, 4)}>`,
  ]);
  assert.deepEqual(filled, [['custom-emoji', A], ['custom-emoji', B]]);
  const img = nodes[0].children[1];
  assert.equal(img.attrs.title, ':steamhappy:');
  assert.equal(img.children.length, 0, 'der Kurzname steht nur im alt');
});

test('Anzeige: liest die Formatierung im Kurznamen eine Markierung, bleibt der Text stehen', () => {
  const doc = makeDoc();
  const text = 'a :_x_: b';
  const nodes = F.render(text, { doc, emojis: E.clean([e(A, ':_x_:', 2)], text) });
  assert.ok(!JSON.stringify(nodes.map(dump)).includes('<img'), JSON.stringify(nodes.map(dump)));
  // Ohne Formatierung im Weg: Zitat- und Listenzeilen tragen das Bild ebenso.
  const quote = F.render('> :sad: ok', { doc, emojis: E.clean([e(B, ':sad:', 2)], '> :sad: ok') });
  assert.match(JSON.stringify(quote.map(dump)), /<img :sad: bbbb>/);
});

test('Computer: Bilder eigener Emoji nach Inhalt auf der Platte – nur mit gültiger Kennung', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-emoji-'));
  const asked = [];
  const images = new CachedRequests(new MediaCache(dir), {
    request: async (t, params) => {
      asked.push([t, params]);
      return { mime: 'image/png', data: Buffer.from('png').toString('base64') };
    },
  });
  assert.deepEqual(images.ref('customEmoji', { emoji: A }), { cached: 'customEmoji', scope: '', emoji: A });
  assert.equal(images.ref('customEmoji', { emoji: 'abc' }), null);
  assert.equal(images.ref('customEmoji', { emoji: A, map: true }), null);
  const file = await images.file('customEmoji', { emoji: A });
  assert.match(file, /media\.png$/);
  assert.equal(await images.file('customEmoji', { emoji: A }), file);
  assert.equal(asked.length, 1, 'danach von der Platte');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('Handy-Simulator: Nachrichten mit emojis, Reaktion mit image, „customEmoji“ liefert das Bild', async () => {
  const h = demoHandler();
  const ids = h.addCustomEmojiDemo();
  const list = (await h({ t: 'open', chat: 'g1' })).messages;
  const m = list.find((x) => x.id === 'ce1');
  assert.equal(E.clean(m.emojis, m.text).length, 2, 'Bereiche passen zum Text');
  assert.equal(m.reactions.find((r) => r.image)?.image, ids.happy);
  const big = list.find((x) => x.id === 'ce2');
  assert.equal(E.clean(big.emojis, big.text).length, 2);
  const r = await h({ t: 'customEmoji', emoji: ids.sad });
  assert.equal(r.mime, 'image/png');
  assert.equal(crypto.createHash('sha256').update(Buffer.from(r.data, 'base64')).digest('hex'), ids.sad, 'Kennung = SHA-256 des Bildes');
  await assert.rejects(Promise.resolve().then(() => h({ t: 'customEmoji', emoji: '../x' })), (err) => err.code === 'BAD_REQUEST');
  await assert.rejects(Promise.resolve().then(() => h({ t: 'customEmoji', emoji: A })), (err) => err.code === 'FILE_MISSING');
});
