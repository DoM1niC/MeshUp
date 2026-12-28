'use strict';

// Textformatierung wie bei WhatsApp – dieselben Fälle wie TextFormatTest.kt in der App
// (app/src/test/resources/text_format_cases.json), damit App und Computer gleich formatieren.
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const F = require('../src/renderer/textformat');

const CASES = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'test', 'resources', 'text_format_cases.json'), 'utf8'));

const LINE_TAG = { quote: 'q', bullet: 'ul', numbered: 'ol' };
const STYLE_TAG = { bold: 'b', italic: 'i', strike: 's', mono: 'm', code: 'c' };

/** Anzeige mit Tags wie TextFormatTest.tagged: Zeilen außen, dann Formate, Links innen. */
function tagged(text, links = []) {
  const p = F.parse(text, links.map(([start, end]) => ({ start, end })));
  const items = [
    ...p.lines.map((l) => ({ s: l.start, e: l.end, prio: 0, tag: LINE_TAG[l.kind] })),
    ...p.spans.map((x) => ({ s: x.start, e: x.end, prio: 1, tag: STYLE_TAG[x.style] })),
    ...p.links.filter((r) => r.end > r.start).map((r) => ({ s: r.start, e: r.end, prio: 2, tag: 'a' })),
  ].sort((a, b) => a.s - b.s || b.e - a.e || a.prio - b.prio);
  let out = '';
  let pos = 0;
  const stack = [];
  const emit = (until) => {
    out += p.display.slice(pos, until);
    pos = Math.max(pos, until);
  };
  const close = () => {
    const top = stack.pop();
    emit(p.toDisplay(top.e));
    out += `</${top.tag}>`;
  };
  for (const item of items) {
    while (stack.length && !(stack[stack.length - 1].s <= item.s && item.e <= stack[stack.length - 1].e)) close();
    emit(p.toDisplay(item.s));
    out += `<${item.tag}>`;
    stack.push(item);
  }
  while (stack.length) close();
  emit(p.display.length);
  return out;
}

/** „Hallo [Welt]“ → Text und Auswahl. */
function selection(s) {
  const start = s.indexOf('[');
  const end = s.indexOf(']') - 1;
  return { text: s.replace('[', '').replace(']', ''), start, end };
}

test('Formatieren: gemeinsame Fälle mit der App', () => {
  assert.ok(CASES.format.length >= 60);
  for (const c of CASES.format) {
    assert.equal(tagged(c.in, c.links || []), c.out, c.name);
    if ('plain' in c) assert.equal(F.plain(c.in), c.plain, `${c.name} (ohne Markierungen)`);
    const parsed = F.parse(c.in, (c.links || []).map(([start, end]) => ({ start, end })));
    if (c.linksOut) assert.deepEqual(parsed.links.map((r) => [r.start, r.end]), c.linksOut, `${c.name} (Links)`);
    if (c.marks) assert.deepEqual(parsed.markers.map((m) => [m.start, m.end]), c.marks, `${c.name} (Markierungen)`);
  }
});

test('Umschalten: gemeinsame Fälle mit der App', () => {
  for (const c of CASES.toggle) {
    const before = selection(c.in);
    const after = selection(c.out);
    const r = F.toggle(before.text, before.start, before.end, c.mark);
    assert.deepEqual({ text: r.text, start: r.start, end: r.end }, after, c.name);
    // Umschließen und gleich wieder umschalten ergibt den Anfang (nicht, wenn nur ein Teil fehlte).
    if (r.text.length > before.text.length && before.start !== before.end && !c.partial) {
      const back = F.toggle(r.text, r.start, r.end, c.mark);
      assert.deepEqual({ text: back.text, start: back.start, end: back.end }, before, `${c.name} (zurück)`);
    }
  }
});

test('Suche: gemeinsame Fälle mit der App', () => {
  for (const c of CASES.search) assert.equal(F.matches(c.text, c.query), c.match, `${c.text} / ${c.query}`);
  assert.deepEqual(F.find('fett kursiv', '*kursiv*'), { start: 5, end: 11 });
  assert.equal(F.find('fett', 'nein'), null);
});

test('Anzeige als DOM: nur Elemente und Textknoten, Links mit data-url, Blöcke für Zitat und Liste', () => {
  // Kleines Ersatz-DOM: Text bleibt Text, egal was darin steht.
  class Node {
    constructor(tag, text = null) {
      this.tag = tag;
      this.text = text;
      this.children = [];
      this.attrs = {};
      this.className = '';
    }
    append(...nodes) {
      this.children.push(...nodes);
    }
    setAttribute(k, v) {
      this.attrs[k] = String(v);
    }
  }
  const doc = { createElement: (tag) => new Node(tag), createTextNode: (text) => new Node('#text', text) };
  const html = (nodes) =>
    nodes
      .map((n) => (n.tag === '#text' ? n.text : `<${n.tag}${n.className ? `.${n.className}` : ''}${n.attrs['data-url'] ? `@${n.attrs['data-url']}` : ''}>${html(n.children)}</${n.tag}>`))
      .join('');
  const links = (t) => {
    const i = t.indexOf('https://');
    return i < 0 ? [] : [{ start: i, end: t.indexOf(' ', i) < 0 ? t.length : t.indexOf(' ', i), url: t.slice(i, t.indexOf(' ', i) < 0 ? t.length : t.indexOf(' ', i)) }];
  };
  assert.equal(html(F.render('*fett* und _kursiv_', { doc })), '<strong>fett</strong> und <em>kursiv</em>');
  assert.equal(html(F.render('*https://3dns.eu*', { doc, links })), '<strong><a@https://3dns.eu>https://3dns.eu</a></strong>');
  assert.equal(html(F.render('Liste:\n- a\n- *b*\nEnde', { doc })), 'Liste:\n<span.fmt-line fmt-bullet>• a</span><span.fmt-line fmt-bullet>• <strong>b</strong></span>Ende');
  assert.equal(html(F.render('> Zitat', { doc, compact: true })), 'Zitat');
  assert.equal(html(F.render('`x` ```y```', { doc })), '<code.fmt-code>x</code> <code.fmt-mono>y</code>');
  // Monospace über eine Zitatzeile hinaus: an der Blockgrenze geteilt, alles schachtelt.
  assert.equal(html(F.render('> a ```b\nc```', { doc })), '<span.fmt-line fmt-quote>a <code.fmt-mono>b</code></span><code.fmt-mono>c</code>');
  const xss = F.render('<img src=x onerror=alert(1)> *<b>fett</b>*', { doc });
  assert.equal(html(xss), '<img src=x onerror=alert(1)> <strong><b>fett</b></strong>');
  assert.ok(xss.every((n) => n.tag === '#text' || n.tag === 'strong'));
});

test('Links wie in der Oberfläche (links.js): am Ende markiert, innen geschützt, erst ohne Markierungen erkennbar', () => {
  const vm = require('node:vm');
  const sandbox = { window: {}, URL, Intl };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '..', 'src', 'renderer', 'links.js'), 'utf8'), sandbox);
  const find = sandbox.window.MeshLinks.findLinks;
  const shown = (text) => {
    const { parsed, links } = F.withLinks(text, find);
    return { display: parsed.display, links: links.map((l) => [parsed.display.slice(parsed.toDisplay(l.start), parsed.toDisplay(l.end)), l.url]) };
  };
  assert.deepEqual(shown('*https://3dns.eu* und _https://example.com/a_b_c_'), {
    display: 'https://3dns.eu und https://example.com/a_b_c',
    links: [
      ['https://3dns.eu', 'https://3dns.eu/'],
      ['https://example.com/a_b_c', 'https://example.com/a_b_c'],
    ],
  });
  assert.deepEqual(shown('https://x.de/_a_ b').links, [['https://x.de/_a_', 'https://x.de/_a_']]);
  // „_www.3dns.eu_“: links.js erkennt den Link erst ohne die Unterstriche – kursiv und anklickbar.
  assert.deepEqual(shown('Seite _www.3dns.eu_'), { display: 'Seite www.3dns.eu', links: [['www.3dns.eu', 'https://www.3dns.eu']] });
  // Wie Parsed.rawRange in der App.
  const p = F.parse('_www.x.de_ und *a*b');
  assert.equal(p.display, 'www.x.de und *a*b');
  assert.deepEqual(p.rawRange(0, 8), { start: 1, end: 9 });
  assert.equal(F.parse('*a* b').rawRange(0, 3), null);
  assert.equal(F.parse('- a').rawRange(0, 3), null);
});

test('Viele Anfänge ohne Ende bremsen nicht: linear statt quadratisch viele Schritte', () => {
  // Fremder Text, der die Oberfläche sonst sekundenlang anhielte (65.000 Zeichen: zuvor je 4 bis 7 s).
  for (const unit of ['*a ', '`a ', '```a ', '*_~a ', '*a _b ']) {
    const text = unit.repeat(Math.ceil(65000 / unit.length));
    const started = performance.now();
    F.parse(text);
    assert.ok(performance.now() - started < 1000, `„${unit}“: ${Math.round(performance.now() - started)} ms`);
  }
});

test('… und dabei bleibt jedes Ende gültig, das es gibt', () => {
  const bold = (text) => F.parse(text).spans.map((s) => [s.style, text.slice(s.start, s.end)]);
  assert.deepEqual(bold('*a *b c*'), [['bold', 'a *b c']]);
  assert.deepEqual(bold('_x *a* _y *b*'), [['bold', 'a'], ['bold', 'b']]);
  assert.deepEqual(bold('*a\n*b*'), [['bold', 'b']], 'je Zeile neu');
  assert.deepEqual(bold('`a ```b``` `c`'), [['mono', 'b'], ['code', 'c']], '„`“ vor einem Block ohne Ende, dahinter eins mit');
  assert.deepEqual(bold('```a ```b```'), [['mono', 'a ```b']]);
});
