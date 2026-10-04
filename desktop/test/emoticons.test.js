'use strict';

// Emoticons beim Tippen zu Emojis – dieselbe Tabelle und dieselben Fälle wie EmoticonsTest.kt in der App
// (app/src/test/resources/emoticon_cases.json), damit App und Computer gleich ersetzen.
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const E = require('../src/renderer/emoticons');
const F = require('../src/renderer/textformat');

const CASES = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'test', 'resources', 'emoticon_cases.json'), 'utf8'));
const CARET = '‸';

const val = (text, selectionStart = text.length, selectionEnd = selectionStart) => ({ text, selectionStart, selectionEnd });

/** „Na ‸Welt“ → Inhalt mit Cursor. */
function parse(s) {
  const at = s.indexOf(CARET);
  return at < 0 ? val(s) : val(s.replace(CARET, ''), at);
}

function show(v) {
  const a = Math.min(v.selectionStart, v.selectionEnd);
  const b = Math.max(v.selectionStart, v.selectionEnd);
  return a === b ? v.text.slice(0, a) + CARET + v.text.slice(a) : v.text;
}

/** Ein Codepunkt vor bzw. nach i (Emojis sind zwei UTF-16-Einheiten). */
const prevPoint = (s, i) => (i >= 2 && /[\uDC00-\uDFFF]/.test(s[i - 1]) && /[\uD800-\uDBFF]/.test(s[i - 2]) ? i - 2 : i - 1);
const nextPoint = (s, i) => (/[\uD800-\uDBFF]/.test(s[i]) && /[\uDC00-\uDFFF]/.test(s[i + 1] || '') ? i + 2 : i + 1);

/** Tippt keys wie in den gemeinsamen Fällen beschrieben (⌫ ← → «…»); jede Taste ist eine Änderung im Feld. */
function type(start, keys, off) {
  let v = start;
  let memo = E.fresh(start.text);
  const apply = (next) => {
    const step = E.edit(v, next, memo, off);
    v = step.value;
    memo = step.memo;
  };
  const insert = (s) => {
    const a = Math.min(v.selectionStart, v.selectionEnd);
    const b = Math.max(v.selectionStart, v.selectionEnd);
    apply(val(v.text.slice(0, a) + s + v.text.slice(b), a + s.length));
  };
  const chars = [...keys];
  for (let i = 0; i < chars.length; i++) {
    const c = chars[i];
    if (c === '«') {
      const end = chars.indexOf('»', i);
      insert(chars.slice(i + 1, end).join(''));
      i = end;
    } else if (c === '⌫') {
      const at = v.selectionStart;
      if (at > 0) {
        const from = prevPoint(v.text, at);
        apply(val(v.text.slice(0, from) + v.text.slice(at), from));
      }
    } else if (c === '←') {
      if (v.selectionStart > 0) apply(val(v.text, prevPoint(v.text, v.selectionStart)));
    } else if (c === '→') {
      if (v.selectionStart < v.text.length) apply(val(v.text, nextPoint(v.text, v.selectionStart)));
    } else {
      insert(c);
    }
  }
  return { v, memo };
}

test('Tabelle wie in der App', () => {
  assert.deepEqual({ ...E.TABLE }, CASES.table);
  // Reihenfolge egal, aber kein Eintrag doppelt oder vergessen.
  assert.equal(Object.keys(E.TABLE).length, Object.keys(CASES.table).length);
  for (const k of Object.keys(E.TABLE)) assert.ok(k.length >= 2 && ![...k].some((c) => F.isSpace(c)), k);
});

test('Tippen: gemeinsame Fälle mit der App', () => {
  assert.ok(CASES.typing.length >= 60);
  for (const c of CASES.typing) {
    const { v, memo } = type(parse(c.start || ''), c.keys, !!c.off);
    if ('out' in c) assert.equal(show(v), c.out, c.name);
    if ('send' in c) assert.equal(E.finish(v, memo).value.text, c.send, `${c.name} (Senden)`);
  }
});

test('Senden verschiebt den Cursor mit', () => {
  const step = E.finish(val('a :-) b :D', 7), { keep: [], undo: null });
  assert.equal(step.value.text, 'a 🙂 b 😀');
  assert.equal(step.value.selectionStart, 6);
});

test('Emoticon vor dem Cursor (keine :-Vorschläge für „:-P“)', () => {
  assert.equal(E.before('Na :-P', 6)?.emoticon, ':-P');
  assert.equal(E.before('Na :-P x', 6)?.emoticon, ':-P');
  assert.equal(E.before('Na :-Px', 6), null);
  assert.equal(E.before('Na:-P', 5), null);
  assert.equal(E.before('', 0), null);
});

test('Eingefügt (nicht getippt) bleibt stehen, auch beim Senden', () => {
  const pasted = E.edit(val(''), val('Hi :) '), { keep: [], undo: null }, true);
  assert.equal(pasted.value.text, 'Hi :) ');
  assert.equal(E.finish(pasted.value, pasted.memo).value.text, 'Hi :) ');
  // Strg+Z holt das Emoticon zurück: bleibt.
  const typed = E.edit(val(':)'), val(':) '), { keep: [], undo: null });
  assert.equal(typed.value.text, '🙂 ');
  const undone = E.edit(typed.value, val(':) '), typed.memo, true);
  assert.equal(undone.value.text, ':) ');
  assert.equal(E.finish(undone.value, undone.memo).value.text, ':) ');
});

test('Gemerkte Stellen wandern mit Änderungen davor', () => {
  const v = val('Alt :)');
  const step = E.edit(v, val('Ganz alt :)', 4), E.fresh(v.text));
  assert.deepEqual(step.memo.keep, [{ start: 9, end: 11 }]);
  assert.equal(E.finish(step.value, step.memo).value.text, 'Ganz alt :)');
});
