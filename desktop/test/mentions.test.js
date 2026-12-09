'use strict';

// Erwähnungen (@Name) – dieselben Fälle wie MentionsTest.kt in der App (app/src/test/resources/mention_cases.json), damit
// App und Computer gleich zählen; dazu die Vorschläge nach „@“ und die Anzeige in der Blase (textformat.js).
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const M = require('../src/renderer/mentions');
const F = require('../src/renderer/textformat');

const CASES = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'test', 'resources', 'mention_cases.json'), 'utf8'));

const spans = (list) => (list || []).map(([id, start, length]) => ({ id, start, length }));

test('gemeinsame Fälle: Bereiche beim Tippen', () => {
  for (const c of CASES.edit) {
    const r = M.edit(c.old, c.new, spans(c.mentions), c.caret, c.expand !== false);
    assert.equal(r.text, c.text, c.name);
    assert.deepEqual(r.mentions, spans(c.out), c.name);
    assert.equal(r.caret, c.outCaret, c.name);
    for (const m of r.mentions) assert.equal(r.text[m.start], '@', c.name);
  }
});

test('gemeinsame Fälle: Suche nach „@“', () => {
  for (const c of CASES.query) {
    const q = M.query(c.text, c.cursor, spans(c.mentions));
    if (c.expect === null) assert.equal(q, null, c.text);
    else assert.deepEqual(q, { start: c.expect[0], end: c.expect[1], text: c.expect[2] }, c.text);
  }
});

test('gemeinsame Fälle: Einsetzen, Anzeige, Senden, Rang und „bin ich gemeint“', () => {
  for (const c of CASES.insert) {
    const [start, end] = c.query;
    const r = M.insert(c.text, spans(c.mentions), { start, end, text: c.text.slice(start + 1, end) }, c.id, c.name);
    assert.deepEqual([r.text, r.mentions, r.caret], [c.out, spans(c.spans), c.caret], c.text);
  }
  for (const c of CASES.display) {
    const r = M.display(c.text, spans(c.mentions), (id) => c.names[id] ?? null);
    assert.deepEqual([r.text, r.mentions], [c.out, spans(c.spans)], c.text);
  }
  for (const c of CASES.trimmed) {
    const r = M.trimmed(c.text, spans(c.mentions), c.max);
    assert.deepEqual([r.text, r.mentions], [c.out, spans(c.spans)], c.text);
  }
  for (const c of CASES.match) assert.equal(M.match(c.name, c.query, c.extra ?? null), c.rank, `${c.name} / ${c.query}`);
  for (const c of CASES.isMe) assert.equal(M.isMe(c.id, c.self, c.main, (id) => c.own.includes(id)), c.me, JSON.stringify(c));
});

test('Bildunterschrift für „sendMedia“ (Stufe 29): getrimmt, Erwähnungen rücken mit, ohne Erwähnungen kein Feld', () => {
  const caption = '  @Anna schau 😀 @alle\n';
  const spans = [{ id: 'a', start: 2, length: 5 }, { id: M.ALL, start: 17, length: 5 }];
  const r = M.captionFields(caption, spans);
  assert.deepEqual(r, { caption: '@Anna schau 😀 @alle', mentions: [{ id: 'a', start: 0, length: 5 }, { id: M.ALL, start: 15, length: 5 }] });
  for (const m of r.mentions) assert.equal(r.caption[m.start], '@');
  // Wie die App (MentionsTest.captionTrimmedLikeAMessage) bzw. das Handy (DesktopLevel29Test).
  assert.deepEqual(M.captionFields(caption, null), { caption: '@Anna schau 😀 @alle' }, 'Einzelchat, Status, älteres Handy');
  assert.deepEqual(M.captionFields(' \n ', spans), { caption: '' });
  assert.deepEqual(M.captionFields(undefined, spans), { caption: '' });
  // Was nicht mehr passt (Text danach geändert), fällt weg.
  assert.deepEqual(M.captionFields('Hallo @Ann', [{ id: 'a', start: 6, length: 5 }]), { caption: 'Hallo @Ann' });
});

test('Vorschläge: zuerst „alle“, dann die Mitglieder ohne mich, nach Rang und Name', () => {
  const people = [
    { id: 'me', mentionName: 'Dominic', name: 'Dominic', me: true },
    { id: 'a', mentionName: 'Anna', name: 'Anna' },
    { id: 'b', mentionName: 'Bernd Albers', name: 'Bernd Albers' },
    { id: 'x', mentionName: 'Alex', name: 'Alex' },
    { id: 'n', mentionName: 'Carla', name: 'Carla', detail: '+49 151 23' },
  ];
  const all = M.suggestions(people, '', 'alle');
  assert.equal(all[0].person, null);
  assert.deepEqual(all.slice(1).map((s) => s.person.id), ['x', 'a', 'b', 'n']);
  assert.deepEqual(M.suggestions(people, 'al', 'alle').map((s) => s.person?.id ?? '*'), ['*', 'x', 'b']);
  assert.deepEqual(M.suggestions(people, 'an', 'alle').map((s) => s.person?.id ?? '*'), ['a']);
  assert.deepEqual(M.suggestions(people, '15123', 'alle').map((s) => s.person?.id), ['n']);
  assert.deepEqual(M.suggestions([people[0]], '', 'alle'), [], 'allein in der Gruppe: keine Liste');
});

test('Anzeige in der Blase: Erwähnungen als <span class="mention">, meine stärker, antippbar mit data-mention', () => {
  const fake = makeDoc();
  const text = 'Hi *@Anna* und @alle';
  const nodes = F.render(text, { doc: fake, mentions: [{ id: 'a', start: 4, length: 5, me: false, open: true }, { id: '*', start: 15, length: 5, me: true, open: false }] });
  const flat = JSON.stringify(nodes.map(dump));
  assert.match(flat, /"span\.mention\[a\]":\[\{"strong":\["@Anna"\]\}\]|"strong":\[\{"span\.mention\[a\]":\["@Anna"\]\}\]/);
  assert.match(flat, /"span\.mention\.me":\["@alle"\]/);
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
  const key = `${n.tag}${n.className ? `.${n.className.split(' ').join('.')}` : ''}${n.attrs['data-mention'] && n.attrs.role === 'link' ? `[${n.attrs['data-mention']}]` : ''}`;
  return { [key]: n.children.map(dump) };
}

test('Senden gescheitert: Der Text kommt zurück, ohne zu ersetzen, was inzwischen im Feld steht', () => {
  const at = { id: 'k1', start: 6, length: 5 };
  // Leeres Feld (oder nur Leerraum): wie bisher der gescheiterte Text samt Erwähnungen.
  assert.deepEqual(M.restored('Hallo @Anna!', [at], '', []), { text: 'Hallo @Anna!', mentions: [at] });
  assert.deepEqual(M.restored('Hallo @Anna!', [at], '  \n', []), { text: 'Hallo @Anna!', mentions: [at] });
  assert.deepEqual(M.restored('Hallo', [], 'Hallo', []), { text: 'Hallo', mentions: [] }, 'steht er schon da, nicht doppelt');
  // Inzwischen weitergeschrieben: der gescheiterte davor in eigener Zeile, die Erwähnungen des Neuen rücken mit.
  const r = M.restored('Hallo @Anna!', [at], 'und @Ben auch', [{ id: 'k2', start: 4, length: 4 }]);
  assert.equal(r.text, 'Hallo @Anna!\nund @Ben auch');
  assert.deepEqual(r.mentions, [at, { id: 'k2', start: 17, length: 4 }]);
  for (const m of r.mentions) assert.equal(r.text[m.start], '@');
  assert.equal(r.text.slice(17, 21), '@Ben');
  // Ohne Erwähnungen und mit fehlenden Angaben.
  assert.deepEqual(M.restored('a', null, 'b', undefined), { text: 'a\nb', mentions: [] });
});
