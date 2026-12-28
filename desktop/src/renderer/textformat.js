'use strict';

/*
 * Textformatierung wie bei WhatsApp – dieselbe Logik wie TextFormat.kt in der App (app/…/meshup/util), beide
 * prüfen dieselben Fälle (app/src/test/resources/text_format_cases.json): *fett*, _kursiv_, ~durchgestrichen~,
 * ```Monospace``` (auch über Zeilen), `Code`; Zeilen mit „> “ = Zitat, „- “/„* “ = Aufzählung, „1. “ = Liste.
 * Markierungen nur an Wortgrenzen, nicht über Zeilenumbrüche (außer ```), verschachtelbar, in Code nichts weiter,
 * Zeichen in Links zählen nicht (nur an ihrem Ende).
 *
 * Dazu die Anzeige als DOM-Knoten (nie innerHTML mit Nutzertext) und das Umschalten für die Tastenkürzel.
 * Läuft in der Oberfläche (window.MeshTextFormat) und unter Node (test/textformat.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshTextFormat = api;
})(globalThis, () => {
  const MARK_CHARS = '*_~`';
  const EMPHASIS = '*_~';
  const FENCE = '```';
  const STYLE_OF = { '*': 'bold', _: 'italic', '~': 'strike' };
  const SPACE = /[\t\n\v\f\r\p{Zs}\p{Zl}\p{Zp}]/u;
  const WORD = /[\p{L}\p{Nd}]/u;

  /** Leerraum wie TextFormat.isSpace (je UTF-16-Einheit). */
  const isSpace = (c) => c !== undefined && SPACE.test(c);
  /** Buchstabe oder Ziffer wie Character.isLetterOrDigit (je UTF-16-Einheit). */
  const isWord = (c) => c !== undefined && WORD.test(c);

  /**
   * Zerlegt text; links = [{start, end}] (z. B. von MeshLinks.findLinks) bleiben ganz. Ergebnis: spans
   * [{start, end, style}], markers [{start, end, replacement}], lines [{start, end, kind}], links (ohne
   * Markierungszeichen am Ende), display (angezeigter Text) und toDisplay(stelle).
   */
  function parse(text, links = []) {
    const n = text.length;
    const guarded = new Uint8Array(n);
    const atomEnd = new Int32Array(n).fill(-1);
    const spans = [];
    const markers = [];
    const lines = [];
    const blocks = [];
    const inLinks = links.map((link) => {
      const start = Math.min(Math.max(link.start, 0), n);
      const end = Math.min(Math.max(link.end, start), n);
      let inner = end;
      while (inner > start && MARK_CHARS.includes(text[inner - 1])) inner--;
      for (let p = start; p < inner; p++) guarded[p] = 1;
      return { start, end };
    });
    const free = (from, to) => {
      for (let p = from; p < to; p++) if (guarded[p]) return false;
      return true;
    };
    const hasContent = (from, to) => {
      for (let p = from; p < to; p++) if (!isSpace(text[p])) return true;
      return false;
    };

    // ```Monospace``` – auch über Zeilen.
    let i = 0;
    while (i <= n - 3) {
      const open = text.indexOf(FENCE, i);
      if (open < 0) break;
      const opens = free(open, open + 3) && (open === 0 || (!isWord(text[open - 1]) && text[open - 1] !== '`')) && open + 3 < n && text[open + 3] !== '`';
      if (!opens) {
        i = open + 1;
        continue;
      }
      let close = -1;
      let k = open + 3;
      for (;;) {
        const c = text.indexOf(FENCE, k);
        if (c < 0) break;
        const closes = free(c, c + 3) && text[c - 1] !== '`' && (c + 3 === n || (!isWord(text[c + 3]) && text[c + 3] !== '`'));
        if (closes && hasContent(open + 3, c)) {
          close = c;
          break;
        }
        k = c + 1;
      }
      // Kein Ende hinter diesem Anfang – dann auch keins hinter einem späteren (sonst quadratisch viele Schritte).
      if (close < 0) break;
      let contentStart = open + 3;
      let contentEnd = close;
      if ((open === 0 || text[open - 1] === '\n') && text[contentStart] === '\n') contentStart++;
      if ((close + 3 === n || text[close + 3] === '\n') && text[contentEnd - 1] === '\n') contentEnd--;
      markers.push({ start: open, end: contentStart, replacement: '' }, { start: contentEnd, end: close + 3, replacement: '' });
      spans.push({ start: contentStart, end: contentEnd, style: 'mono' });
      atomEnd[open] = close + 3;
      blocks.push({ start: open, end: close + 3 });
      i = close + 3;
    }

    // Zitat, Aufzählung, nummerierte Liste – nicht innerhalb von ```.
    for (let start = 0; ; ) {
      let end = text.indexOf('\n', start);
      if (end < 0) end = n;
      if (!blocks.some((b) => b.start < start && start < b.end)) {
        if (text.startsWith('> ', start) && hasContent(start + 2, end)) {
          lines.push({ start, end, kind: 'quote' });
          markers.push({ start, end: start + 2, replacement: '' });
        } else if ((text.startsWith('- ', start) || text.startsWith('* ', start)) && hasContent(start + 2, end)) {
          lines.push({ start, end, kind: 'bullet' });
          markers.push({ start, end: start + 2, replacement: '• ' });
        } else {
          let d = start;
          while (d < end && d - start < 3 && text[d] >= '0' && text[d] <= '9') d++;
          if (d > start && text.startsWith('. ', d) && hasContent(d + 2, end)) lines.push({ start, end, kind: 'numbered' });
        }
      }
      if (end >= n) break;
      start = end + 1;
    }

    const opensCode = (j, to) =>
      !guarded[j] && (j === 0 || (!isWord(text[j - 1]) && text[j - 1] !== '`')) && j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] !== '`';
    // Bis hierhin findet auch kein späteres „`“ ein Ende: Viele Anfänge ohne Ende kosteten sonst quadratisch viele Schritte.
    let noCode = 0;
    const closeCode = (j, to) => {
      for (let c = j + 2; c < to; c++) {
        if (atomEnd[c] >= 0) {
          noCode = c;
          return -1;
        }
        if (text[c] === '`' && !guarded[c] && !isSpace(text[c - 1]) && text[c - 1] !== '`' && (c + 1 === n || (!isWord(text[c + 1]) && text[c + 1] !== '`'))) return c;
      }
      noCode = to;
      return -1;
    };
    const opens = (j, to) => !guarded[j] && (j === 0 || !isWord(text[j - 1])) && j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] !== text[j];
    const closeAt = (j, to) => {
      const c = text[j];
      for (let k = j + 1; k < to; ) {
        if (atomEnd[k] >= 0) {
          k = atomEnd[k];
          continue;
        }
        if (k > j + 1 && text[k] === c && !guarded[k] && !isSpace(text[k - 1]) && (k + 1 >= n || !isWord(text[k + 1]))) return k;
        k++;
      }
      return -1;
    };
    const emphasis = (from, to) => {
      // Zeichen, für die es bis to kein Ende mehr gibt: Das gilt dann für jeden weiteren Anfang.
      let open = '';
      for (let j = from; j < to; ) {
        if (atomEnd[j] >= 0) {
          j = atomEnd[j];
          continue;
        }
        const c = text[j];
        if (EMPHASIS.includes(c) && !open.includes(c) && opens(j, to)) {
          const close = closeAt(j, to);
          if (close >= 0) {
            markers.push({ start: j, end: j + 1, replacement: '' }, { start: close, end: close + 1, replacement: '' });
            spans.push({ start: j + 1, end: close, style: STYLE_OF[c] });
            emphasis(j + 1, close);
            j = close + 1;
            continue;
          }
          open += c;
        }
        j++;
      }
    };
    const inline = (from, to) => {
      for (let j = from; j < to; ) {
        if (atomEnd[j] >= 0) {
          j = atomEnd[j];
          continue;
        }
        if (text[j] === '`' && j >= noCode && opensCode(j, to)) {
          const close = closeCode(j, to);
          if (close >= 0) {
            markers.push({ start: j, end: j + 1, replacement: '' }, { start: close, end: close + 1, replacement: '' });
            spans.push({ start: j + 1, end: close, style: 'code' });
            atomEnd[j] = close + 1;
            j = close + 1;
            continue;
          }
        }
        j++;
      }
      emphasis(from, to);
    };

    let segment = 0;
    for (let p = 0; p < n; ) {
      if (atomEnd[p] >= 0) {
        p = atomEnd[p];
        continue;
      }
      if (text[p] === '\n') {
        inline(segment, p);
        segment = p + 1;
      }
      p++;
    }
    inline(segment, n);

    spans.sort((a, b) => a.start - b.start || b.end - a.end);
    // Ein Link endet vor einer Markierung an seinem Ende („*https://x.de*“), sonst bleibt er, wie er ist.
    const outLinks = inLinks.map((l) => {
      let end = l.end;
      for (const mk of markers) if (mk.start >= l.start && mk.start < end) end = mk.start;
      return { start: l.start, end };
    });
    markers.sort((a, b) => a.start - b.start);
    lines.sort((a, b) => a.start - b.start);

    // Angezeigter Text und Stellen im Original → Stellen darin.
    const map = new Int32Array(n + 1);
    const rawOf = [];
    let display = '';
    for (let r = 0, mi = 0; r <= n; ) {
      const m = markers[mi];
      if (m && m.start === r) {
        map[r] = display.length;
        display += m.replacement;
        for (let k = 0; k < m.replacement.length; k++) rawOf.push(-1);
        for (let p = m.start + 1; p < m.end; p++) map[p] = display.length;
        r = m.end;
        mi++;
        continue;
      }
      map[r] = display.length;
      if (r < n) {
        display += text[r];
        rawOf.push(r);
      }
      r++;
    }
    /** Bereich des angezeigten Texts → derselbe Text am Stück im Original ({start, end}) oder null (wie Parsed.rawRange). */
    const rawRange = (start, end) => {
      if (start < 0 || end > display.length || start >= end) return null;
      const raw = rawOf[start];
      if (raw < 0) return null;
      for (let k = 1; k < end - start; k++) if (rawOf[start + k] !== raw + k) return null;
      return { start: raw, end: raw + (end - start) };
    };
    return { text, spans, markers, lines, links: outLinks, display, toDisplay: (index) => map[Math.min(Math.max(index, 0), n)], rawRange };
  }

  /** Text ohne Markierungen – für Benachrichtigungen und Suchtreffer. */
  function plain(text) {
    if (!text || !/[*_~`>-]/.test(text)) return text || '';
    return parse(text).display;
  }

  /** Suchtext ohne Markierungszeichen (wie TextFormat.searchable). */
  const searchable = (text) => (text || '').replace(/[*_~`]/g, '');

  /** Steht query in text – mit oder ohne Markierungen, Groß und klein egal? */
  function matches(text, query) {
    const q = (query || '').trim().toLowerCase();
    if (!q || (text || '').toLowerCase().includes(q)) return true;
    const p = searchable(q).trim();
    return !!p && searchable(text).toLowerCase().includes(p);
  }

  /** Wo query im angezeigten Text steht (erst wie getippt, sonst ohne Markierungszeichen): {start, end} oder null. */
  function find(shown, query, from = 0) {
    const q = (query || '').trim();
    if (!q) return null;
    const lower = shown.toLowerCase();
    for (const candidate of new Set([q, searchable(q).trim()])) {
      if (!candidate) continue;
      const at = lower.indexOf(candidate.toLowerCase(), from);
      if (at >= 0) return { start: at, end: at + candidate.length };
    }
    return null;
  }

  /**
   * Formatierung der Auswahl [selStart, selEnd) umschalten wie TextFormat.toggle: umschließen bzw. entfernen,
   * Leerzeichen am Rand außen vor, mehrere Zeilen je Zeile (``` als Ganzes). → {text, start, end}.
   */
  function toggle(text, selStart, selEnd, marker) {
    const a = Math.min(Math.max(Math.min(selStart, selEnd), 0), text.length);
    const b = Math.min(Math.max(Math.max(selStart, selEnd), 0), text.length);
    const m = marker.length;
    if (a === b) return { text: text.slice(0, a) + marker + marker + text.slice(a), start: a + m, end: a + m };
    const pieces = [];
    if (marker === FENCE) {
      pieces.push({ start: a, end: b });
    } else {
      for (let s = a; s <= b; ) {
        let nl = text.indexOf('\n', s);
        if (nl < 0 || nl > b) nl = b;
        pieces.push({ start: s, end: nl });
        s = nl + 1;
      }
    }
    const trimmed = [];
    for (const p of pieces) {
      let s = p.start;
      let e = p.end;
      while (s < e && isSpace(text[s])) s++;
      while (e > s && isSpace(text[e - 1])) e--;
      if (s < e) trimmed.push({ start: s, end: e });
    }
    if (!trimmed.length) return { text, start: a, end: b };
    const marks = trimmed.map((r) => marksAround(text, r, marker));
    const unwrap = marks.every(Boolean);
    const edits = [];
    trimmed.forEach((r, i) => {
      const found = marks[i];
      if (unwrap && found) edits.push([found.start, m, ''], [found.end, m, '']);
      else if (!found) edits.push([r.start, 0, marker], [r.end, 0, marker]);
    });
    let out = text;
    for (const [at, removed, inserted] of [...edits].reverse()) out = out.slice(0, at) + inserted + out.slice(at + removed);
    return { text: out, start: mapThrough(a, edits, true), end: mapThrough(b, edits, false), edits };
  }

  /** Umschließt marker den Bereich schon (innen, außen oder gemischt)? {start, end} der beiden Markierungen oder null. */
  function marksAround(text, r, marker) {
    const m = marker.length;
    const lefts = [r.start, r.start - m].filter((p, i) => (i === 0 || p >= 0) && text.startsWith(marker, p));
    const rights = [r.end - m, r.end].filter((p, i) => (i === 1 || p >= r.start) && text.startsWith(marker, p));
    for (const left of lefts) for (const right of rights) if (right >= left + m + 1) return { start: left, end: right };
    return null;
  }

  function mapThrough(p, edits, after) {
    let shift = 0;
    for (const [at, removed, inserted] of edits) {
      const end = at + removed;
      if (end < p || (end === p && (removed > 0 || after))) shift += inserted.length - removed;
      else if (at < p) return at + shift + (after ? inserted.length : 0);
      else break;
    }
    return p + shift;
  }

  /**
   * Zerlegen samt Links: find(text) → [{start, end, url}] (z. B. MeshLinks.findLinks). Links im Original bleiben ganz;
   * dazu die, die erst ohne Markierungen erkennbar sind („_www.x.de_“), wenn sie im Original am Stück stehen.
   * → { parsed, links: [{start, end, url}] } (Bereiche im Original, sortiert, ohne Überlappung).
   */
  function withLinks(text, find) {
    const found = find ? find(text) : [];
    const usable = [];
    for (const l of found) if (!usable.length || l.start >= usable[usable.length - 1].end) usable.push(l);
    const parsed = parse(text, usable);
    const links = [];
    usable.forEach((l, idx) => {
      const r = parsed.links[idx];
      if (r.end <= r.start) return;
      // Endet der Link vor einer Markierung („*https://x.de*“), gilt die Adresse ohne sie.
      const url = r.end === l.end ? l.url : find(text.slice(r.start, r.end)).find((x) => x.start === 0 && x.end === r.end - r.start)?.url;
      if (url) links.push({ start: r.start, end: r.end, url });
    });
    if (find && parsed.markers.length) {
      for (const l of find(parsed.display)) {
        const r = parsed.rawRange(l.start, l.end);
        if (r && !links.some((x) => x.start < r.end && r.start < x.end)) links.push({ start: r.start, end: r.end, url: l.url });
      }
      links.sort((a, b) => a.start - b.start);
    }
    return { parsed, links };
  }

  const TAGS = { bold: 'strong', italic: 'em', strike: 's', mono: 'code', code: 'code' };

  /**
   * Formatierten Text als DOM-Knoten (nur createElement/createTextNode – nie innerHTML mit Nutzertext).
   * options: links (Funktion text → [{start, end, url}], sonst keine Links), compact (eine Zeile: keine
   * Zitat-/Listenblöcke), doc (Dokument, Standard document), mentions (Erwähnungen [{id, start, length, me, open}] im
   * Rohtext, mentions.js – als <span class="mention"> mit data-mention, meine mit „me“, antippbar mit open), emojis (eigene
   * Emoji der Netze [{start, length, name, id}] im Rohtext, customemoji.js – als <img class="custom-emoji"> mit alt und title
   * = Kurzname und data-emoji = id; nur, wo der Kurzname am Stück angezeigt wird), emojiImage (img, emoji) → setzt das Bild.
   * Zurück: Liste von Knoten.
   */
  function render(text, options = {}) {
    const doc = options.doc || globalThis.document;
    const value = text || '';
    const { parsed, links } = withLinks(value, options.links);
    const shown = parsed.display;
    const items = [];
    for (const s of parsed.spans) items.push({ start: parsed.toDisplay(s.start), end: parsed.toDisplay(s.end), rs: s.start, re: s.end, kind: s.style, prio: 1 });
    for (const m of options.mentions || []) {
      const re = m.start + m.length;
      if (m.start >= 0 && re <= value.length) items.push({ start: parsed.toDisplay(m.start), end: parsed.toDisplay(re), rs: m.start, re, kind: 'mention', mention: m, prio: 1.5 });
    }
    for (const l of links) items.push({ start: parsed.toDisplay(l.start), end: parsed.toDisplay(l.end), rs: l.start, re: l.end, kind: 'link', url: l.url, prio: 2 });
    for (const e of options.emojis || []) {
      const re = e.start + e.length;
      if (!(e.start >= 0 && re <= value.length && e.length > 0)) continue;
      const start = parsed.toDisplay(e.start);
      const stop = parsed.toDisplay(re);
      // Nur am Stück: Liest die Formatierung darin eine Markierung („_“ in „:a_b_c:“), bleibt der Text stehen.
      if (stop - start !== e.length || shown.slice(start, stop) !== value.slice(e.start, re)) continue;
      items.push({ start, end: stop, rs: e.start, re, kind: 'emoji', emoji: e, prio: 3 });
    }
    items.sort((x, y) => x.rs - y.rs || y.re - x.re || x.prio - y.prio);

    const element = (item) => {
      if (item.kind === 'emoji') {
        const img = doc.createElement('img');
        img.className = 'custom-emoji';
        img.setAttribute('alt', item.emoji.name);
        img.setAttribute('title', item.emoji.name);
        img.setAttribute('data-emoji', item.emoji.id);
        options.emojiImage?.(img, item.emoji);
        return img;
      }
      if (item.kind === 'mention') {
        const span = doc.createElement('span');
        span.className = item.mention.me ? 'mention me' : 'mention';
        span.setAttribute('data-mention', item.mention.id);
        if (item.mention.open) {
          span.setAttribute('role', 'link');
          span.setAttribute('tabindex', '0');
        }
        return span;
      }
      if (item.kind === 'link') {
        const a = doc.createElement('a');
        a.setAttribute('href', '#');
        a.setAttribute('data-url', item.url);
        a.setAttribute('title', item.url);
        return a;
      }
      const el = doc.createElement(TAGS[item.kind]);
      if (item.kind === 'mono') el.className = 'fmt-mono';
      if (item.kind === 'code') el.className = 'fmt-code';
      return el;
    };
    /** Inhalt [from, to) des angezeigten Texts – Elemente an diesen Grenzen abgeschnitten, damit alles schachtelt. */
    const build = (from, to) => {
      const out = [];
      const stack = [{ el: null, kids: out, end: to }];
      let pos = from;
      const flush = (until) => {
        if (until > pos) stack[stack.length - 1].kids.push(doc.createTextNode(shown.slice(pos, until)));
        pos = Math.max(pos, until);
      };
      const closeTop = () => {
        const top = stack[stack.length - 1];
        // Bild (eigenes Emoji): Der Kurzname steht nur im alt, nicht noch einmal als Text.
        if (top.image) pos = Math.max(pos, top.end);
        else flush(top.end);
        stack.pop();
        if (!top.image) top.el.append(...top.kids);
        stack[stack.length - 1].kids.push(top.el);
      };
      for (const item of items) {
        const s = Math.max(item.start, from);
        const e = Math.min(item.end, to);
        if (s >= e) continue;
        while (stack.length > 1 && stack[stack.length - 1].end <= s) closeTop();
        flush(s);
        stack.push({ el: element(item), kids: [], end: Math.min(e, stack[stack.length - 1].end), image: item.kind === 'emoji' });
      }
      while (stack.length > 1) closeTop();
      flush(to);
      return out;
    };

    if (options.compact || !parsed.lines.length) return build(0, shown.length);
    // Zeilen mit Zitat/Liste als eigene Blöcke, dazwischen Text mit den Zeilenumbrüchen.
    const nodes = [];
    let pos = 0;
    for (const line of parsed.lines) {
      const s = parsed.toDisplay(line.start);
      const e = parsed.toDisplay(line.end);
      nodes.push(...build(pos, s));
      const block = doc.createElement('span');
      block.className = `fmt-line fmt-${line.kind}`;
      block.append(...build(s, e));
      nodes.push(block);
      // Der Block bricht selbst um – sein Zeilenumbruch fällt weg.
      pos = shown[e] === '\n' ? e + 1 : e;
    }
    nodes.push(...build(pos, shown.length));
    return nodes;
  }

  return { MARK_CHARS, parse, withLinks, plain, searchable, matches, find, toggle, render, isSpace };
});
