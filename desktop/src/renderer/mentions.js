'use strict';

/*
 * Erwähnungen in Gruppen (@Name) wie bei WhatsApp – dieselben Regeln wie Mentions.kt in der App (app/…/meshup/util); beide
 * prüfen dieselben Fälle (app/src/test/resources/mention_cases.json). Eine Erwähnung ist {id, start, length}: Bereich in
 * UTF-16-Einheiten des Rohtexts (samt Markierungszeichen der Formatierung) mit dem sichtbaren „@Name“; id = Schlüssel des
 * Mitglieds, wie es in dieser Gruppe auftritt, in Netz-Chats die x:-ID, „*“ = alle. Der Name steht immer im Text.
 *
 *  - Beim Tippen (edit) wandern die Bereiche mit. Wer in eine Erwähnung hinein löscht, löscht sie ganz; wer darin tippt,
 *    macht sie zu gewöhnlichem Text.
 *  - Vorschläge (query) nach einem „@“ am Wortanfang, solange bis zur Schreibmarke höchstens MAX_QUERY Zeichen ohne
 *    Zeilenumbruch stehen und die Stelle nicht schon in einer Erwähnung liegt.
 *  - Angezeigt wird der Name, unter dem man die Person kennt (display, vom Handy als name an der Erwähnung).
 *
 * Läuft in der Oberfläche (window.MeshMentions) und unter Node (test/mentions.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMentions = api;
})(globalThis, () => {
  const MAX = 100;
  const MAX_ID = 255;
  const MAX_QUERY = 40;
  const ALL = '*';
  const OPENERS = '([{"\'„“‚‘«»‹›*_~';
  const MARK_CHARS = '*_~`';
  const SPACE = /\s/u;

  const end = (m) => m.start + m.length;
  const isSpace = (c) => c !== undefined && SPACE.test(c);

  /** Nur brauchbare Bereiche: mit „@“ am Anfang, ganz im Text, ohne Überlappung, nach Lage sortiert, höchstens max. */
  function clean(mentions, text, max = MAX) {
    if (!Array.isArray(mentions) || !mentions.length || !text) return [];
    const out = [];
    for (const m of [...mentions].filter(Boolean).sort((a, b) => a.start - b.start)) {
      if (typeof m.id !== 'string' || !m.id || m.id.length > MAX_ID || !Number.isInteger(m.start) || !Number.isInteger(m.length)) continue;
      if (m.start < 0 || m.length < 2 || end(m) > text.length || text[m.start] !== '@') continue;
      if (out.length && m.start < end(out[out.length - 1])) continue;
      out.push({ id: m.id, start: m.start, length: m.length });
      if (out.length >= max) break;
    }
    return out;
  }

  /** Vor dem Senden: Leerraum außen weg, höchstens maxLength Zeichen – die Bereiche rücken mit. → {text, mentions}. */
  function trimmed(text, mentions, maxLength) {
    const lead = text.length - text.trimStart().length;
    const out = text.trim().slice(0, maxLength);
    return { text: out, mentions: clean((mentions || []).map((m) => ({ ...m, start: m.start - lead })), out) };
  }

  /**
   * Senden gescheitert: der Text zurück ins Feld. Steht dort inzwischen Neues (bis das Handy als „antwortet nicht“ gilt,
   * vergehen 20 s), kommt der gescheiterte Text davor in eine eigene Zeile – vorher ersetzte er, was man gerade schrieb.
   * Die Erwähnungen beider Teile rücken mit. → {text, mentions}.
   */
  function restored(failed, failedMentions, current, currentMentions) {
    const now = String(current ?? '');
    if (!now.trim() || now === failed) return { text: failed, mentions: clean(failedMentions || [], failed) };
    const text = `${failed}\n${now}`;
    const shift = failed.length + 1;
    return { text, mentions: clean([...(failedMentions || []), ...(currentMentions || []).map((m) => ({ ...m, start: m.start + shift }))], text) };
  }

  /**
   * Bildunterschrift eines Teils für „sendMedia“ (Stufe 29, wie Mentions.caption in der App): Leerraum außen weg, die Bereiche
   * rücken mit. → {caption} bzw. {caption, mentions}, wenn welche bleiben; mentions null = keine schicken (Einzelchat, Status,
   * älteres Handy).
   */
  function captionFields(caption, mentions) {
    const r = trimmed(String(caption ?? ''), mentions || [], Number.MAX_SAFE_INTEGER);
    return r.mentions.length ? { caption: r.text, mentions: r.mentions } : { caption: r.text };
  }

  /** Kleinster geänderter Bereich; mehrdeutig verschoben, dass er an der Schreibmarke endet (wie Mentions.diff). */
  function diff(old, now, caret) {
    const shorter = Math.min(old.length, now.length);
    let p = 0;
    while (p < shorter && old[p] === now[p]) p++;
    let s = 0;
    while (s < shorter - p && old[old.length - 1 - s] === now[now.length - 1 - s]) s++;
    let start = p;
    let oldEnd = old.length - s;
    let newEnd = now.length - s;
    if (Number.isInteger(caret) && caret >= 0 && caret < newEnd) {
      const t = newEnd - caret;
      if (t <= start && old.slice(oldEnd - t, oldEnd) === now.slice(newEnd - t, newEnd)) {
        start -= t;
        oldEnd -= t;
        newEnd -= t;
      }
    }
    return { start, oldEnd, newEnd };
  }

  /**
   * Text von old zu now geändert (caret = Schreibmarke danach oder null). → {text, mentions, caret}: text weicht von now
   * ab, wenn eine Erwähnung ganz wegfiel (dann caret an ihrer Stelle). expand = false: nie ganz löschen.
   */
  function edit(old, now, mentions, caret = null, expand = true) {
    if (old === now || !mentions?.length) return { text: now, mentions: mentions || [], caret: null };
    const d = diff(old, now, caret);
    const removed = d.oldEnd - d.start;
    const inserted = d.newEnd - d.start;
    if (expand && inserted === 0 && removed > 0) {
      const hit = mentions.find((m) => d.start >= m.start && d.oldEnd <= end(m) && removed < m.length);
      if (hit) {
        const text = now.slice(0, hit.start) + now.slice(end(hit) - removed);
        const rest = mentions.filter((m) => m !== hit).map((m) => (m.start >= end(hit) ? { ...m, start: m.start - hit.length } : m));
        return { text, mentions: rest, caret: hit.start };
      }
    }
    const delta = inserted - removed;
    const kept = [];
    for (const m of mentions) {
      if (end(m) <= d.start) kept.push(m);
      else if (m.start >= d.oldEnd) kept.push({ ...m, start: m.start + delta });
    }
    return { text: now, mentions: kept, caret: null };
  }

  /** Wird an cursor gerade ein Name nach „@“ getippt? → {start, end, text} oder null. */
  function query(text, cursor, mentions = []) {
    if (!Number.isInteger(cursor) || cursor < 0 || cursor > text.length) return null;
    for (let i = cursor - 1; i >= 0 && cursor - i <= MAX_QUERY + 1; i--) {
      const c = text[i];
      if (c === '\n' || c === '\r') return null;
      if (c !== '@') continue;
      const before = i > 0 ? text[i - 1] : undefined;
      if (before !== undefined && !isSpace(before) && !OPENERS.includes(before)) return null;
      if (mentions.some((m) => i >= m.start && i < end(m))) return null;
      const q = text.slice(i + 1, cursor);
      if (isSpace(q[0]) || (q.match(/ /g) || []).length > 2) return null;
      return { start: i, end: cursor, text: q };
    }
    return null;
  }

  /** Name für den Text: eine Zeile, Leerraum zusammengefasst, ohne „@“ am Anfang. */
  function label(name) {
    return String(name ?? '').replace(/\s+/gu, ' ').trim().replace(/^@+/, '') || '?';
  }

  /** Statt der Suche q „@Name “ einsetzen und merken. → {text, mentions, caret}. */
  function insert(text, mentions, q, id, name) {
    const shown = `@${label(name)}`;
    const space = q.end < text.length && text[q.end] === ' ';
    const tail = space ? '' : ' ';
    const out = text.slice(0, q.start) + shown + tail + text.slice(q.end);
    const delta = shown.length + tail.length - (q.end - q.start);
    const kept = [];
    for (const m of mentions || []) {
      if (end(m) <= q.start) kept.push(m);
      else if (m.start >= q.end) kept.push({ ...m, start: m.start + delta });
    }
    kept.push({ id, start: q.start, length: shown.length });
    kept.sort((a, b) => a.start - b.start);
    return { text: out, mentions: kept, caret: q.start + shown.length + 1 };
  }

  /** Anzeige mit den eigenen Namen (nameOf(id) → Name oder null). → {text, mentions}. */
  function display(text, mentions, nameOf) {
    if (!mentions?.length) return { text, mentions: mentions || [] };
    let out = '';
    let pos = 0;
    const shown = [];
    for (const m of [...mentions].sort((a, b) => a.start - b.start)) {
      if (m.start < pos || end(m) > text.length) continue;
      out += text.slice(pos, m.start);
      const raw = nameOf(m.id);
      const name = raw == null ? null : label(raw);
      const piece = name && ![...name].some((c) => c === '\n' || MARK_CHARS.includes(c)) ? `@${name}` : text.slice(m.start, end(m));
      shown.push({ ...m, start: out.length, length: piece.length });
      out += piece;
      pos = end(m);
    }
    out += text.slice(pos);
    return { text: out, mentions: shown };
  }

  /** Klein, ohne Akzente („Zoë“ findet man mit „zoe“). */
  function fold(s) {
    return String(s ?? '').toLowerCase().normalize('NFD').replace(/\p{M}+/gu, '');
  }

  const words = (s) => s.split(/[ \-_.]/);

  /** Rang der Suche: 0 Anfang, 1 Wort, 2 extra (Nummer, Name in der Gruppe) beginnt so bzw. Ziffern darin, null nichts. */
  function match(name, q, extra = null) {
    const f = fold(String(q ?? '').trim());
    if (!f) return 0;
    const n = fold(name);
    if (n.startsWith(f)) return 0;
    if (words(n).slice(1).some((w) => w.startsWith(f)) || n.includes(` ${f}`)) return 1;
    if (extra == null) return null;
    const x = fold(extra);
    if (x.startsWith(f) || words(x).some((w) => w.startsWith(f)) || x.includes(` ${f}`)) return 2;
    const digits = f.replace(/\D/g, '');
    const number = /^[\d +]+$/.test(f);
    return number && digits.length >= 3 && String(extra).replace(/\D/g, '').includes(digits) ? 2 : null;
  }

  /** Bin ich gemeint? self = meine Identität im Chat, main = mein Konto, own(id) = weiterer eigener Schlüssel. */
  function isMe(id, self, main, own = () => false) {
    return id === ALL || id === self || (self === main && own(id));
  }

  /**
   * Vorschläge zur Suche q: zuerst „alle“ (passt allLabel), dann die Mitglieder ohne mich, erst Namensanfang, dann Wort,
   * dann Nummer, je alphabetisch. people = [{id, mentionName, name, detail, me}] aus „chatInfo“. → [{person|null}].
   */
  function suggestions(people, q, allLabel) {
    const others = (people || []).filter((p) => p && !p.me && p.id);
    const ranked = [];
    for (const p of others) {
      const shown = p.name || p.mentionName;
      const ranks = [match(shown, q, p.detail ?? null), match(p.mentionName || shown, q)].filter((r) => r != null);
      if (ranks.length) ranked.push([Math.min(...ranks), p]);
    }
    ranked.sort((a, b) => a[0] - b[0] || fold(a[1].name || a[1].mentionName).localeCompare(fold(b[1].name || b[1].mentionName)));
    const list = ranked.map(([, p]) => ({ person: p }));
    return others.length && match(allLabel, q) != null ? [{ person: null }, ...list] : list;
  }

  return { MAX, MAX_ID, MAX_QUERY, ALL, clean, trimmed, restored, captionFields, edit, query, label, insert, display, fold, match, isMe, suggestions };
});
