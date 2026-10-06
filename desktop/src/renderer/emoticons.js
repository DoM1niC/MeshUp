'use strict';
/* global floatTop, h, icon, toast */

/*
 * Emoticons beim Tippen zu Emojis wie bei WhatsApp Web und Telegram: „:)“ → 🙂, „:D“ → 😀, „<3“ → ❤️ … – dieselbe
 * Logik wie Emoticons.kt in der App (app/…/meshup/util), beide prüfen dieselbe Tabelle und dieselben Fälle
 * (app/src/test/resources/emoticon_cases.json).
 *
 *  - Ein Emoticon ist ein ganzes Wort (davor Anfang oder Leerraum, dahinter Leerraum oder Ende): nichts in „Hallo:)“,
 *    „:Data“, „:D:“, „:):)“, „8:30“ oder „https://x.de/:D“.
 *  - Ersetzt wird, sobald ein getipptes Leerzeichen bzw. ein Zeilenumbruch es abschließt, und beim Senden jedes
 *    getippte, das noch dasteht (etwa am Ende). Nicht in `Code` und ```Blöcken``` (auch noch offen beim Tippen);
 *    „8)“ und „B)“ nicht in offener Klammer und am Zeilenanfang nur allein (Listen „8) …“).
 *  - Rücktaste direkt danach holt das Emoticon zurück, dort bleibt es dann; Strg+Z ebenso. Eingefügter, vorbelegter
 *    (Bearbeiten, Entwurf) und bei ausgeschalteter Umwandlung getippter Text bleibt, wie er ist.
 *
 * Im Feld (attach, von attachEmojiSuggest in emojipicker.js für alle Felder mit „:“-Vorschlägen aufgerufen):
 * beforeinput merkt den Stand vorher, input vergleicht – ersetzt wird per insertText, so bleibt Strg+Z möglich und
 * die übrigen input-Listener (Entwurf, Senden-Knopf, Vorschläge) bekommen es mit. finishField(feld) vor dem Senden.
 * Einstellung „Emoticons in Emojis umwandeln“ im ⋮-Menü (wie „Im App-Menü anzeigen“), im localStorage.
 * Läuft in der Oberfläche (window.MeshEmoticons) und unter Node (test/emoticons.test.js).
 */
(function (root, factory) {
  const api = factory(typeof module === 'object' && module.exports ? require('./textformat') : root.MeshTextFormat);
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshEmoticons = api;
})(globalThis, (F) => {
  /** Emoticon → Emoji. Groß und klein zählen („:d“ und „xd“ sind keine). */
  const TABLE = Object.freeze({
    ':)': '🙂', ':-)': '🙂',
    ':D': '😀', ':-D': '😀',
    xD: '😆', XD: '😆',
    ';)': '😉', ';-)': '😉',
    ':(': '🙁', ':-(': '🙁',
    ":'(": '😢', ":'-(": '😢',
    ':P': '😛', ':p': '😛', ':-P': '😛', ':-p': '😛',
    ';P': '😜', ';p': '😜', ';-P': '😜', ';-p': '😜',
    ':O': '😮', ':o': '😮', ':-O': '😮', ':-o': '😮',
    ':*': '😘', ':-*': '😘',
    '<3': '❤️', '</3': '💔',
    ':|': '😐', ':-|': '😐',
    ':/': '😕', ':-/': '😕',
    'B)': '😎', 'B-)': '😎', '8)': '😎', '8-)': '😎',
    '^^': '😊', '^_^': '😊',
    ':S': '😖', ':-S': '😖',
    '>:(': '😠', '>:-(': '😠',
    'o.O': '😳', 'O.o': '😳',
    'O:)': '😇', 'O:-)': '😇',
    '3:)': '😈', '3:-)': '😈',
    '(y)': '👍', '(Y)': '👍',
    '(n)': '👎', '(N)': '👎',
  });
  /** Nur außerhalb offener Klammern und am Zeilenanfang nur allein – sonst Listen wie „8) …“ oder „(Seite 8)“. */
  const STRICT = new Set(['8)', 'B)']);
  const WORD = /[\p{L}\p{Nd}]/u;
  const isSpace = F.isSpace;
  const isWord = (c) => c !== undefined && WORD.test(c);
  const emojiOf = (word) => (Object.hasOwn(TABLE, word) ? TABLE[word] : undefined);
  const value = (text, selectionStart = text.length, selectionEnd = selectionStart) => ({ text, selectionStart, selectionEnd });
  const same = (a, b) => a.start === b.start && a.end === b.end;
  const has = (list, r) => list.some((x) => same(x, r));

  /** Anfang des Worts, das bei end endet bzw. end enthält (Leerraum trennt). */
  function wordStart(text, end) {
    let s = end;
    while (s > 0 && !isSpace(text[s - 1])) s--;
    return s;
  }

  /** Emoticons in text als ganze Wörter rund um [from, to) – [{start, end, emoticon, emoji}], ohne Prüfung auf Code. */
  function words(text, from, to) {
    const out = [];
    let s = wordStart(text, Math.min(Math.max(from, 0), text.length));
    while (s < text.length && s <= to) {
      if (isSpace(text[s])) {
        s++;
        continue;
      }
      let e = s;
      while (e < text.length && !isSpace(text[e])) e++;
      const word = text.slice(s, e);
      const emoji = emojiOf(word);
      if (emoji) out.push({ start: s, end: e, emoticon: word, emoji });
      s = e;
    }
    return out;
  }

  /** Gedächtnis für von außen gesetzten Text (Entwurf, Bearbeiten): Seine Emoticons bleiben stehen. */
  const fresh = (text) => ({ keep: words(text, 0, text.length).map(({ start, end }) => ({ start, end })), undo: null });

  /** Emoticon direkt vor caret (ein ganzes Wort bis dorthin, dahinter Leerraum oder Ende) – sonst null. */
  function before(text, caret) {
    if (caret <= 0 || caret > text.length || (caret < text.length && !isSpace(text[caret]))) return null;
    const s = wordStart(text, caret);
    const word = text.slice(s, caret);
    const emoji = emojiOf(word);
    return emoji ? { start: s, end: caret, emoticon: word, emoji } : null;
  }

  /** Steht [start, end) in Code bzw. Monospace – fertig oder beim Tippen noch offen? */
  function inCode(text, start, end) {
    if (!text.includes('`')) return false;
    const parsed = F.parse(text);
    const code = parsed.spans.filter((x) => x.style === 'code' || x.style === 'mono');
    if (code.some((x) => x.start <= start && end <= x.end)) return true;
    const taken = (i) => parsed.markers.some((m) => i >= m.start && i < m.end) || code.some((x) => i >= x.start && i < x.end);
    // Offenes ``` davor: ein Block, dessen Ende noch nicht getippt ist.
    let f = text.indexOf('```');
    while (f >= 0 && f < start) {
      if (!taken(f) && (f === 0 || (!isWord(text[f - 1]) && text[f - 1] !== '`')) && f + 3 < text.length && text[f + 3] !== '`') return true;
      f = text.indexOf('```', f + 3);
    }
    // Offenes ` davor auf derselben Zeile (wie es textformat.js öffnen würde).
    const lineStart = text.lastIndexOf('\n', start - 1) + 1;
    for (let j = lineStart; j < start; j++) {
      if (text[j] === '`' && !taken(j) && (j === 0 || (!isWord(text[j - 1]) && text[j - 1] !== '`')) && j + 1 < text.length && !isSpace(text[j + 1]) && text[j + 1] !== '`') {
        return true;
      }
    }
    return false;
  }

  /** Darf das Emoticon [start, end) ersetzt werden? Nicht in Code, „8)“/„B)“ nur, wo es keine Liste ist. */
  function allowed(text, start, end, emoticon = text.slice(start, end)) {
    if (STRICT.has(emoticon)) {
      const lineStart = text.lastIndexOf('\n', start - 1) + 1;
      const nl = text.indexOf('\n', end);
      const lineEnd = nl < 0 ? text.length : nl;
      if (lineStart === start && lineEnd !== end) return false;
      let depth = 0;
      for (let i = lineStart; i < start; i++) {
        if (text[i] === '(') depth++;
        else if (text[i] === ')' && depth > 0) depth--;
      }
      if (depth > 0) return false;
    }
    return !inCode(text, start, end);
  }

  function merge(keep, add) {
    const out = [...keep];
    for (const m of add) if (!has(out, m)) out.push({ start: m.start, end: m.end });
    return out.sort((a, b) => a.start - b.start);
  }

  /**
   * Feld geändert von old zu next ({text, selectionStart, selectionEnd}); memo = {keep, undo}. other: nicht getippt
   * (eingefügt, Strg+Z, Umwandlung aus) – nichts ersetzen, Emoticons im neuen Teil bleiben. Sonst ersetzt ein
   * getipptes Leerzeichen bzw. ein Zeilenumbruch das Emoticon davor; die Rücktaste gleich danach holt es zurück.
   * Ergebnis {value, memo} wie Emoticons.edit in der App.
   */
  function edit(old, next, memo, other = false) {
    const a = old.text;
    const b = next.text;
    if (a === b) {
      const moved = old.selectionStart !== next.selectionStart || old.selectionEnd !== next.selectionEnd;
      return { value: next, memo: moved && memo.undo ? { ...memo, undo: null } : memo };
    }
    // Geändert: in a [p, p + removed) durch b [p, p + inserted) ersetzt.
    const shorter = Math.min(a.length, b.length);
    let p = 0;
    while (p < shorter && a[p] === b[p]) p++;
    let s = 0;
    while (s < shorter - p && a[a.length - 1 - s] === b[b.length - 1 - s]) s++;
    const removed = a.length - p - s;
    const inserted = b.length - p - s;
    // Wiederholte Zeichen („a  b“): Die Stelle am Cursor ist die richtige.
    const caret = next.selectionStart === next.selectionEnd ? next.selectionStart : -1;
    if (removed === 0 && caret - inserted >= 0 && caret - inserted < p) {
      const at = caret - inserted;
      if (b.slice(0, at) === a.slice(0, at) && b.slice(caret) === a.slice(at)) p = at;
    } else if (inserted === 0 && caret >= 0 && caret < p) {
      if (a.slice(0, caret) === b.slice(0, caret) && a.slice(caret + removed) === b.slice(caret)) p = caret;
    }
    const delta = inserted - removed;
    // Gemerkte Stellen mitschieben; was die Änderung berührt, fällt weg.
    let keep = memo.keep.flatMap((r) => (r.end <= p ? [r] : r.start >= p + removed ? [{ start: r.start + delta, end: r.end + delta }] : []));

    const undo = memo.undo;
    if (
      undo && !other && a === undo.text && old.selectionStart === undo.caret && old.selectionEnd === undo.caret &&
      removed === 1 && inserted === 0 && p === undo.caret - 1 && caret === p
    ) {
      // Rücktaste direkt nach dem Ersetzen: Emoticon zurück, dort nicht noch einmal.
      const end = undo.start + undo.emoji.length;
      const d = undo.emoticon.length - undo.emoji.length;
      const text = b.slice(0, undo.start) + undo.emoticon + b.slice(end);
      keep = [...keep.map((r) => (r.start >= end ? { start: r.start + d, end: r.end + d } : r)), { start: undo.start, end: undo.start + undo.emoticon.length }].sort(
        (x, y) => x.start - y.start,
      );
      return { value: value(text, caret + d, caret + d), memo: { keep, undo: null } };
    }

    if (other) return { value: next, memo: { keep: merge(keep, words(b, p, p + inserted).filter((m) => m.start < p + inserted && m.end > p)), undo: null } };

    // Am Stück eingefügt (eine Taste der Tastatur mit „:-)“, Einfügen ohne Menü): Emoticons darin bleiben.
    const pure = removed === 0;
    if (pure) keep = merge(keep, words(b, p, p + inserted).filter((m) => m.start >= p && m.end <= p + inserted));
    let w = -1;
    for (let i = p; i < p + inserted; i++) {
      if (isSpace(b[i])) {
        w = i;
        break;
      }
    }
    if (w > 0) {
      const ts = wordStart(b, w);
      const emoticon = b.slice(ts, w);
      const emoji = emojiOf(emoticon);
      if (emoji && !(pure && ts >= p) && !has(keep, { start: ts, end: w }) && allowed(b, ts, w, emoticon)) {
        const d = emoji.length - emoticon.length;
        const text = b.slice(0, ts) + emoji + b.slice(w);
        const map = (i) => (i >= w ? i + d : i > ts ? ts + emoji.length : i);
        keep = keep.map((r) => (r.start >= w ? { start: r.start + d, end: r.end + d } : r));
        return {
          value: value(text, map(next.selectionStart), map(next.selectionEnd)),
          memo: { keep, undo: { text, caret: w + 1 + d, start: ts, emoticon, emoji } },
        };
      }
    }
    return { value: next, memo: { keep, undo: null } };
  }

  /** Vor dem Senden: getippte Emoticons, die noch dastehen (etwa am Textende), ersetzen. Ergebnis {value, memo}. */
  function finish(val, memo) {
    const text = val.text;
    const found = words(text, 0, text.length).filter((m) => !has(memo.keep, m) && allowed(text, m.start, m.end, m.emoticon));
    if (!found.length) return { value: val, memo: { ...memo, undo: null } };
    let out = '';
    let pos = 0;
    for (const m of found) {
      out += text.slice(pos, m.start) + m.emoji;
      pos = m.end;
    }
    out += text.slice(pos);
    const map = (i) => {
      let shift = 0;
      for (const m of found) {
        if (i >= m.end) shift += m.emoji.length - m.emoticon.length;
        else if (i > m.start) return m.start + shift + m.emoji.length;
      }
      return i + shift;
    };
    return {
      value: value(out, map(val.selectionStart), map(val.selectionEnd)),
      memo: { keep: memo.keep.map((r) => ({ start: map(r.start), end: map(r.end) })), undo: null },
    };
  }

  // ---------------------------------------------------------------- Im Eingabefeld (nur in der Oberfläche)

  const STORE = 'emoticons';

  /** Umwandlung an? Standard an; aus = „0“ im localStorage. */
  function enabled() {
    try {
      return localStorage.getItem(STORE) !== '0';
    } catch {
      return true;
    }
  }

  function setEnabled(on) {
    try {
      localStorage.setItem(STORE, on ? '1' : '0');
    } catch {
      // nur für diese Sitzung nicht gemerkt
    }
  }

  /** Getippt: Tastatur und Eingabemethode – nicht Einfügen, Ziehen, Strg+Z, Rechtschreibvorschläge oder von hier aus Gesetztes. */
  const typed = (type) => type === 'insertText' || type === 'insertLineBreak' || type === 'insertCompositionText' || (/^delete/.test(type || '') && type !== 'deleteByCut' && type !== 'deleteByDrag');

  const fieldValue = (field) => value(field.value, field.selectionStart ?? field.value.length, field.selectionEnd ?? field.value.length);

  /**
   * Zuletzt bearbeitetes Feld: Text und Gedächtnis. Das Eingabefeld unten wird oft neu gezeichnet (neues Element mit
   * demselben Entwurf) – steht darin derselbe Text, gilt das Gedächtnis weiter.
   */
  let carry = { text: '', memo: fresh('') };

  /** Text ins Feld bringen: nur den geänderten Teil per insertText (Strg+Z bleibt möglich), dann die Auswahl. */
  function put(field, st, target) {
    const now = field.value;
    let from = 0;
    while (from < now.length && from < target.text.length && now[from] === target.text[from]) from++;
    let endOld = now.length;
    let endNew = target.text.length;
    while (endOld > from && endNew > from && now[endOld - 1] === target.text[endNew - 1]) {
      endOld--;
      endNew--;
    }
    st.busy = true;
    try {
      field.setSelectionRange(from, endOld);
      const done = typeof document.execCommand === 'function' && document.execCommand('insertText', false, target.text.slice(from, endNew));
      if (!done || field.value !== target.text) {
        field.value = target.text;
        field.dispatchEvent(new Event('input', { bubbles: true }));
      }
    } finally {
      st.busy = false;
    }
    field.setSelectionRange(target.selectionStart, target.selectionEnd);
  }

  function remember(field, st) {
    st.last = fieldValue(field);
    carry = { text: field.value, memo: st.memo };
  }

  /** Von außen geänderten Text (ohne Ereignis gesetzt) nachtragen: Seine Emoticons bleiben stehen. */
  function sync(field, st, now = fieldValue(field)) {
    if (st.last.text !== now.text) st.memo = edit(st.last, now, st.memo, true).memo;
  }

  /** Emoticons im Feld umwandeln (Textarea oder Input). Mehrfach aufgerufen passiert nichts. */
  function attach(field) {
    if (!field || field.meshEmoticons) return;
    const st = { memo: carry.text === field.value ? carry.memo : fresh(field.value), last: fieldValue(field), before: null, busy: false };
    field.meshEmoticons = st;
    field.addEventListener('beforeinput', () => {
      if (!st.busy) st.before = fieldValue(field);
    });
    field.addEventListener('input', (e) => {
      if (st.busy) return;
      const old = st.before || st.last;
      st.before = null;
      sync(field, st, old);
      const next = fieldValue(field);
      const on = enabled() && typed(e.inputType);
      const composing = e.isComposing || e.inputType === 'insertCompositionText';
      let step = edit(old, next, st.memo, !on);
      // Mitten in einer Eingabemethode nichts am Text ändern – das Emoticon bleibt dann.
      if (composing && step.value.text !== next.text) step = edit(old, next, st.memo, true);
      st.memo = step.memo;
      if (step.value.text !== next.text) put(field, st, step.value);
      remember(field, st);
    });
  }

  /**
   * Vor dem Senden: getippte Emoticons, die noch im Feld stehen (etwa am Ende), umwandeln – im Feld selbst, per
   * insertText. Gibt den Text des Felds zurück.
   */
  function finishField(field) {
    if (!field) return '';
    const st = field.meshEmoticons;
    if (!st || !enabled()) return field.value;
    sync(field, st);
    const step = finish(fieldValue(field), st.memo);
    st.memo = step.memo;
    if (step.value.text !== field.value) put(field, st, step.value);
    remember(field, st);
    return field.value;
  }

  const TEXTS = {
    en: {
      label: 'Convert emoticons to emoji',
      hint: 'Typing :) turns into 🙂, <3 into ❤️ – Backspace right after brings the emoticon back',
      on: 'Emoticons now turn into emoji',
      off: 'Emoticons stay as typed',
    },
    de: {
      label: 'Emoticons in Emojis umwandeln',
      hint: 'Aus :) wird beim Tippen 🙂, aus <3 ❤️ – die Rücktaste gleich danach holt das Emoticon zurück',
      on: 'Emoticons werden jetzt zu Emojis',
      off: 'Emoticons bleiben, wie getippt',
    },
  };

  /** Schalter im ⋮-Menü aus app.js (erkennbar an .menu-info) – vor „Entkoppeln“ bzw. „Abmelden“. */
  function extendMenu(menu) {
    if (!menu.querySelector('.menu-info') || menu.querySelector('.emoticons-menu')) return;
    const lang = globalThis.MeshI18n?.lang || 'en';
    const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;
    const on = enabled();
    const item = h(
      'button',
      {
        class: 'emoticons-menu',
        role: 'menuitemcheckbox',
        'aria-checked': on ? 'true' : 'false',
        title: texts.hint,
        onclick: () => {
          menu.remove();
          setEnabled(!on);
          toast(on ? texts.off : texts.on);
        },
      },
      h('span', {}, texts.label),
      icon('check'),
    );
    menu.insertBefore(item, menu.querySelector('button.danger'));
    // app.js hat das Menü schon platziert; mit der neuen Zeile darf es nicht aus dem Fenster ragen.
    const r = menu.getBoundingClientRect();
    if (r.bottom > window.innerHeight - 8) menu.style.top = `${Math.max(floatTop(), window.innerHeight - 8 - r.height)}px`;
  }

  if (typeof document !== 'undefined' && typeof MutationObserver === 'function' && typeof module === 'undefined') {
    new MutationObserver((records) => {
      for (const record of records) {
        for (const node of record.addedNodes) if (node instanceof HTMLElement && node.classList.contains('menu')) extendMenu(node);
      }
    }).observe(document.body, { childList: true });
    // Derselbe Schalter in Einstellungen → Chats (nav.js).
    document.addEventListener('meshup-settings', (e) => {
      if (e.detail.page !== 'chats') return;
      const lang = globalThis.MeshI18n?.lang || 'en';
      const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;
      e.detail.add({ kind: 'toggle', cls: 'emoticons-setting', title: texts.label, sub: texts.hint, checked: enabled(), onChange: (on) => setEnabled(on) });
    });
  }

  return { TABLE, words, fresh, before, allowed, edit, finish, attach, finishField, enabled, setEnabled };
});
