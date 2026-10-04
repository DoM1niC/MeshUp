'use strict';

// Oberfläche: replaceChildren, append, prepend, before, after und replaceWith machen aus null den Text „null“ – anders
// als h() und setChildren(), die leere Plätze überspringen. So stand „null“ im Kopf des Gesprächs unter dem Namen eines
// Kontakts ohne Online-Status. Diese Prüfung sucht in den Quellen solche Aufrufe, deren Argument sichtbar null werden
// kann (… ? x : null, x || null, x ?? null, null); Listen mit ….filter(…) am Ende gelten als bereinigt.
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');

const DOM_CALL = /\.(replaceChildren|append|prepend|before|after|replaceWith)\(/g;
const CLOSE = { '(': ')', '[': ']', '{': '}' };

/** Kann an Stelle i ein regulärer Ausdruck beginnen (statt einer Division)? */
function regexAllowed(src, i) {
  let j = i - 1;
  while (j >= 0 && /\s/.test(src[j])) j--;
  if (j < 0 || '(,=:[!&|?{};+-*%<>~^'.includes(src[j])) return true;
  return /\b(return|typeof|case|in|of)$/.test(src.slice(Math.max(0, j - 6), j + 1));
}

/** Ende (Index des letzten Zeichens) von String, Template, Kommentar oder regulärem Ausdruck ab i; sonst -1. */
function skipToken(src, i) {
  const c = src[i];
  if (c === "'" || c === '"' || c === '`') {
    for (let j = i + 1; j < src.length; j++) {
      if (src[j] === '\\') j++;
      else if (c === '`' && src[j] === '$' && src[j + 1] === '{') j = skipGroup(src, j + 1);
      else if (src[j] === c) return j;
    }
    return src.length - 1;
  }
  if (c === '/' && src[i + 1] === '/') {
    const end = src.indexOf('\n', i);
    return end < 0 ? src.length - 1 : end;
  }
  if (c === '/' && src[i + 1] === '*') {
    const end = src.indexOf('*/', i + 2);
    return end < 0 ? src.length - 1 : end + 1;
  }
  if (c === '/' && regexAllowed(src, i)) {
    let inClass = false;
    for (let j = i + 1; j < src.length; j++) {
      if (src[j] === '\\') j++;
      else if (src[j] === '[') inClass = true;
      else if (src[j] === ']') inClass = false;
      else if (src[j] === '/' && !inClass) {
        while (/[a-z]/i.test(src[j + 1] || '')) j++;
        return j;
      }
    }
  }
  return -1;
}

/** Index der schließenden Klammer zur öffnenden an Stelle i – Strings, Kommentare und reguläre Ausdrücke zählen nicht. */
function skipGroup(src, i) {
  for (let j = i + 1; j < src.length; j++) {
    const end = skipToken(src, j);
    if (end >= 0) j = end;
    else if (CLOSE[src[j]]) j = skipGroup(src, j);
    else if (src[j] === CLOSE[src[i]]) return j;
  }
  return src.length - 1;
}

/** Argumente auf oberster Ebene (an Kommas getrennt). */
function splitArgs(src) {
  const args = [];
  let start = 0;
  for (let j = 0; j < src.length; j++) {
    const end = skipToken(src, j);
    if (end >= 0) j = end;
    else if (CLOSE[src[j]]) j = skipGroup(src, j);
    else if (src[j] === ',') {
      args.push(src.slice(start, j));
      start = j + 1;
    }
  }
  args.push(src.slice(start));
  return args.map((a) => a.trim()).filter(Boolean);
}

/** Gerüst eines Ausdrucks: Klammerinhalte, Strings und reguläre Ausdrücke geleert – was bleibt, steht auf oberster Ebene. */
function skeleton(src) {
  let out = '';
  for (let j = 0; j < src.length; j++) {
    const end = skipToken(src, j);
    if (end >= 0) {
      out += ' S ';
      j = end;
    } else if (CLOSE[src[j]]) {
      const close = skipGroup(src, j);
      out += src[j] + CLOSE[src[j]];
      j = close;
    } else {
      out += src[j];
    }
  }
  return out;
}

/** Kann dieses Argument null bzw. undefined sein (und würde so zum Text)? */
function canBeNull(arg) {
  if (arg.startsWith('...')) {
    const list = arg.slice(3).trim();
    if (/\.filter\(\)$/.test(skeleton(list).trim())) return false;
    if (list.startsWith('[') && skipGroup(list, 0) === list.length - 1) return splitArgs(list.slice(1, -1)).some(canBeNull);
    if (list.startsWith('(') && skipGroup(list, 0) === list.length - 1) return canBeNull(list.slice(1, -1).trim());
    // Ein Ternär zwischen Listen: … ? [a, b] : [] – je Zweig prüfen.
    return /\bnull\b|\bundefined\b/.test(skeleton(list));
  }
  return /\bnull\b|\bundefined\b/.test(skeleton(arg));
}

/** Aufrufe mit Argumenten, die null werden können: [{line, call}]. */
function nullableDomArgs(src) {
  const found = [];
  for (const m of src.matchAll(DOM_CALL)) {
    const open = m.index + m[0].length - 1;
    const close = skipGroup(src, open);
    const bad = splitArgs(src.slice(open + 1, close)).filter(canBeNull);
    if (bad.length) found.push({ line: src.slice(0, m.index).split('\n').length, call: `${m[1]}(… ${bad.join(' | ').replace(/\s+/g, ' ').slice(0, 120)} …)` });
  }
  return found;
}

test('Prüfung erkennt null in replaceChildren/append – und lässt bereinigte Listen und h() in Ruhe', () => {
  const count = (src) => nullableDomArgs(src).length;
  // So war es im Kopf des Gesprächs (updateConversationHead).
  assert.equal(count("who?.replaceChildren(h('div', { class: 'name' }, chat?.title || ''), status ? h('div', {}, status) : null);"), 1);
  assert.equal(count('stage.append(canvas, info, screen ? screenPill() : null);'), 1);
  assert.equal(count('el.after(x ?? null);'), 1);
  assert.equal(count('el.append(...[a, b ? c : null]);'), 1);
  assert.equal(count('banner.replaceChildren(a, restarting ? null : close);'), 1);
  // Bereinigt bzw. in h(), das leere Plätze überspringt.
  assert.equal(count('el.replaceChildren(...[a, b ? c : null].filter(Boolean));'), 0);
  assert.equal(count("el.append(a, h('i', {}, b ? 'x' : null));"), 0);
  assert.equal(count('el.append(...(restarting ? [] : [close]));'), 0);
  assert.equal(count('setChildren(el, a, b ? c : null);'), 0);
  // Strings, Templates und reguläre Ausdrücke mit Klammern bringen das Zählen nicht durcheinander.
  assert.equal(count("el.append(`a ${b ? '(' : 'x'}`, s.replace(/[(]/g, ''), 'null', /* null */ c);"), 0);
  assert.equal(count("el.append(`(${x})`, y || null);"), 1);
});

test('Oberfläche: kein null als Kind von replaceChildren, append & Co. (würde als Text „null“ erscheinen)', () => {
  const root = path.join(__dirname, '..', 'src');
  const files = ['renderer', 'web'].flatMap((d) =>
    fs
      .readdirSync(path.join(root, d))
      .filter((f) => f.endsWith('.js'))
      .map((f) => path.join(d, f)),
  );
  assert.ok(files.length > 20, `zu wenige Dateien: ${files.length}`);
  const found = files.flatMap((f) => nullableDomArgs(fs.readFileSync(path.join(root, f), 'utf8')).map((x) => `${f}:${x.line} ${x.call}`));
  assert.deepEqual(found, [], `Leere Plätze vorher herausnehmen (setChildren bzw. ….filter(Boolean)):\n${found.join('\n')}`);
});
