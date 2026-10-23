'use strict';

/*
 * Ton und Speichern im Status-Betrachter (panels.js), wie in der App: Das Lautsprecher-Symbol bei Video-Status schaltet
 * den Ton aus und an, die Wahl gilt für alle folgenden und bleibt gemerkt (localStorage), bis man wieder umschaltet –
 * oder zurück auf automatisch stellt (Rechtsklick aufs Symbol, Umschalt+M). Automatisch heißt mit Ton (sperrt der
 * Browser das, stumm). „Speichern“ legt Fotos, Videos und Textstatus (als PNG,
 * gezeichnet wie angezeigt) als Datei ab; der Verfasser erfährt davon nichts. Dazu, wie die Linkvorschau eines Status
 * aussieht (Domain, breites oder kleines Bild) und wie man aus einem Status in den Chat mit dem Verfasser kommt (chatWay).
 *
 * Läuft in der Oberfläche (window.MeshStoryMedia) und unter Node (test/storymedia.test.js) – das Zeichnen braucht den DOM.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshStoryMedia = api;
})(globalThis, () => {
  /** Schlüssel der eigenen Wahl in localStorage: „off“ = stumm, „on“ = mit Ton, fehlt = automatisch. */
  const SOUND_KEY = 'storySound';
  /** Textstatus als Bild: Hochformat wie ein Handy-Bildschirm (wie StorySaveNames in der App). */
  const TEXT_IMAGE = Object.freeze({ width: 1080, height: 1920 });
  const KIND = Object.freeze({ IMAGE: 0, VIDEO: 1, TEXT: 2 });

  /** Gespeicherte Wahl lesen: true = stumm, false = mit Ton, null = automatisch. */
  function parseSound(value) {
    if (value === 'off') return true;
    if (value === 'on') return false;
    return null;
  }

  /** Eigene Wahl aus dem Speicher – privates Fenster oder gesperrter Speicher: automatisch. */
  function loadSound(storage) {
    try {
      return parseSound(storage().getItem(SOUND_KEY));
    } catch {
      return null;
    }
  }

  /** Eigene Wahl merken (true = stumm); null entfernt den Eintrag. */
  function saveSound(storage, muted) {
    try {
      if (muted === null) storage().removeItem(SOUND_KEY);
      else storage().setItem(SOUND_KEY, muted ? 'off' : 'on');
    } catch {
      // Ohne Speicher gilt die Wahl nur bis zum Schließen.
    }
  }

  /** Stumm anfangen? Nur mit gemerkter Wahl „stumm“ – sonst mit Ton (sperrt der Browser das, siehe playVideo in panels.js). */
  function startMuted(manual) {
    return manual === true;
  }

  /**
   * Ab dieser relativen Leuchtdichte (WCAG, 0 schwarz … 1 weiß) gilt der Hintergrund eines Textstatus als hell – wie
   * StoryContrast in der App. Die Farben des Status-Editors liegen weit darunter; Weiß, Gelb, Hellgrau oder Pastell aus
   * WhatsApp darüber: dann dunkle Schrift und dunkle Bedienelemente statt weißer.
   */
  const LIGHT_LUMINANCE = 0.45;

  /** Relative Leuchtdichte einer Farbe „#RRGGBB“ (auch „#AARRGGBB“ oder „#RGB“); unlesbar: null. */
  function luminance(color) {
    let hex = String(color || '').trim().replace(/^#/, '');
    if (/^[0-9a-f]{3}$/i.test(hex)) hex = hex.replace(/./g, (c) => c + c);
    if (/^[0-9a-f]{8}$/i.test(hex)) hex = hex.slice(2);
    if (!/^[0-9a-f]{6}$/i.test(hex)) return null;
    const channel = (i) => {
      const c = parseInt(hex.slice(i, i + 2), 16) / 255;
      return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    };
    return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4);
  }

  /** Heller Hintergrund eines Textstatus? Ohne lesbare Farbe nicht (dann ist er schwarz bzw. die erste Farbe). */
  function isLightBackground(color) {
    const l = luminance(color);
    return l !== null && l >= LIGHT_LUMINANCE;
  }

  /** Domain unter der Linkvorschau eines Status („heise.de“ ohne „www.“) – wie in der App; unlesbar: der Link selbst. */
  function linkHost(url) {
    try {
      return new URL(url).hostname.replace(/^www\./, '') || String(url || '');
    } catch {
      return String(url || '');
    }
  }

  /** Breites Vorschaubild (ab 1,3 : 1) groß über dem Text, quadratische (Logos) klein daneben – wie im Chat der App. */
  function wideLinkImage(width, height) {
    return width > 0 && height > 0 && width / height >= 1.3;
  }

  /** Schlüssel eines MeshUp-Kontakts (64 Hex-Zeichen) – Kontakte in einem anderen Netz haben „x:…“-IDs. */
  const MESHUP_KEY = /^[0-9a-f]{64}$/;

  /**
   * Weg aus dem Betrachter in den Chat mit dem Verfasser (Avatar und Name bzw. „Chat öffnen“ im Menü ⋮), wie in der App:
   * 'storyChat' – das Handy sucht bzw. legt ihn an (Stufe 20, [storyChat] = canUse('storyChat')), bei Status aus einem
   * anderen Netz der Einzelchat dort; 'startChat' – ältere Handys, nur bei MeshUp-Kontakten (Einzelchat über den
   * Schlüssel); null – eigener Status bzw. Status aus einem anderen Netz auf einem älteren Handy: nicht anbieten.
   */
  function chatWay(author, story, storyChat) {
    if (!author || author.mine) return null;
    if (storyChat) return 'storyChat';
    const net = !!(author.network || story?.network) || !MESHUP_KEY.test(String(author.key || ''));
    return net ? null : 'startChat';
  }

  /** Nachrichten-Arten wie KIND in app.js: Foto, Datei. */
  const MSG = Object.freeze({ IMAGE: 1, FILE: 5 });
  /** Bilder, die der Status-Editor (sendview.js) öffnen kann – was Chromium anzeigt, ohne SVG. */
  const EDITABLE_IMAGE = /^image\/(jpeg|png|gif|webp|bmp|avif)$/;

  /**
   * Foto bzw. Video einer Nachricht als eigener Status („Als Status posten“ per Rechtsklick, wie in der App):
   * 'image', 'video' oder null. Fotos, sobald sie auf dem Handy liegen; Dateien mit Bild- bzw. Video-MIME, wenn sie ganz
   * dort sind (bzw. die eigenen). Nie gelöscht oder „Einmal ansehen“.
   */
  function fromMessage(m) {
    if (!m || m.deleted || m.viewOnce) return null;
    if (m.kind === MSG.IMAGE) return m.image ? 'image' : null;
    const f = m.kind === MSG.FILE ? m.file : null;
    if (!f || !(f.complete || f.own)) return null;
    const mime = String(f.mime || '').toLowerCase().split(';')[0].trim();
    if (/^video\//.test(mime)) return 'video';
    return EDITABLE_IMAGE.test(mime) ? 'image' : null;
  }

  const pad = (n) => String(n).padStart(2, '0');

  /** „MeshUp_Status_20261004_101500.jpg“ – wie beim Speichern in der App, mit der Zeit des Status (Ortszeit). */
  function fileName(kind, time) {
    const d = new Date(Number(time) || Date.now());
    const stamp = `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}_${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}`;
    const ext = kind === KIND.VIDEO ? 'mp4' : kind === KIND.TEXT ? 'png' : 'jpg';
    return `MeshUp_Status_${stamp}.${ext}`;
  }

  /**
   * Zeichen (Grapheme) mit ihren Rechtecken zu Stücken je Zeile zusammenfassen, die sich am Stück zeichnen lassen: gleiche
   * Zeile, lückenlos nebeneinander – von links nach rechts oder (Arabisch, Hebräisch) von rechts nach links.
   * items: [{ text, left, top, right, bottom }] in Textreihenfolge.
   */
  function lineRuns(items) {
    const runs = [];
    let cur = null;
    for (const it of items) {
      if (!it || !it.text || it.text === '\n') continue;
      const sameLine = cur && Math.abs(it.top - cur.top) < 1 && Math.abs(it.bottom - cur.bottom) < 1;
      if (sameLine && cur.dir !== 'rtl' && Math.abs(it.left - cur.right) < 1.5) {
        cur.text += it.text;
        cur.right = it.right;
        cur.dir = 'ltr';
        continue;
      }
      if (sameLine && cur.dir !== 'ltr' && Math.abs(it.right - cur.left) < 1.5) {
        cur.text += it.text;
        cur.left = it.left;
        cur.dir = 'rtl';
        continue;
      }
      cur = { text: it.text, left: it.left, top: it.top, right: it.right, bottom: it.bottom, dir: null };
      runs.push(cur);
    }
    return runs;
  }

  /** Grapheme mit ihrer Stelle im Text ([index, text]) – Emoji mit Hautfarbe oder Familie bleiben ganz. */
  function* graphemesOf(text) {
    if (typeof Intl.Segmenter === 'function') {
      for (const g of new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(text)) yield [g.index, g.segment];
      return;
    }
    let i = 0;
    for (const ch of text) {
      yield [i, ch];
      i += ch.length;
    }
  }

  /** Durchgestrichen? Die Linie erbt sich nicht als Stil, sie gilt für alles darin – also die Vorfahren bis zum Text ansehen. */
  function struckThrough(element, top) {
    for (let e = element; e && e !== top.parentElement; e = e.parentElement) {
      if (/line-through/.test(getComputedStyle(e).textDecorationLine || '')) return true;
    }
    return false;
  }

  /**
   * Textstatus als PNG: el ist der fertig angeordnete Text (.sv-text, TEXT_IMAGE groß, panels.js setzt Größe und Rand wie
   * im Betrachter); gezeichnet wird jedes Stück an seiner Stelle mit Schrift, Farbe, Code-Hintergrund und Durchstreichung.
   */
  async function textStoryPng(el, background) {
    const { width, height } = TEXT_IMAGE;
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, width, height);
    ctx.fillStyle = background || '#000';
    ctx.fillRect(0, 0, width, height);
    const box = el.getBoundingClientRect();
    const sx = width / (box.width || width);
    const sy = height / (box.height || height);
    const range = document.createRange();
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const style = getComputedStyle(node.parentElement);
      const items = [];
      for (const [index, text] of graphemesOf(node.data)) {
        range.setStart(node, index);
        range.setEnd(node, index + text.length);
        const r = range.getClientRects()[0];
        if (!r) continue;
        items.push({ text, left: r.left - box.left, top: r.top - box.top, right: r.right - box.left, bottom: r.bottom - box.top });
      }
      ctx.font = `${style.fontStyle} ${style.fontWeight} ${style.fontSize} ${style.fontFamily}`;
      const metrics = ctx.measureText('Hg');
      const ascent = metrics.fontBoundingBoxAscent || parseFloat(style.fontSize) * 0.8;
      const descent = metrics.fontBoundingBoxDescent || parseFloat(style.fontSize) * 0.2;
      const shaded = style.backgroundColor && !/^rgba\(.*,\s*0\)$|^transparent$/.test(style.backgroundColor);
      const struck = struckThrough(node.parentElement, el);
      for (const run of lineRuns(items)) {
        const h = run.bottom - run.top;
        const baseline = run.top + (h - (ascent + descent)) / 2 + ascent;
        if (shaded) {
          ctx.fillStyle = style.backgroundColor;
          ctx.fillRect(run.left * sx, run.top * sy, (run.right - run.left) * sx, h * sy);
        }
        ctx.fillStyle = style.color;
        ctx.textBaseline = 'alphabetic';
        ctx.direction = run.dir === 'rtl' ? 'rtl' : 'ltr';
        ctx.textAlign = run.dir === 'rtl' ? 'right' : 'left';
        ctx.fillText(run.text, (run.dir === 'rtl' ? run.right : run.left) * sx, baseline * sy);
        if (struck) ctx.fillRect(run.left * sx, (baseline - ascent * 0.3) * sy, (run.right - run.left) * sx, Math.max(2, parseFloat(style.fontSize) / 14) * sy);
      }
    }
    const blob = await new Promise((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('PNG'))), 'image/png'));
    return new Uint8Array(await blob.arrayBuffer());
  }

  // ------------------------------------------------------------------ Status-Übersicht

  /**
   * Ring um das Profilbild wie StoryRingAvatar in der App: ein Bogen je Status (bis zu 30, darüber einer für alle), zwischen
   * mehreren 6° Abstand, der erste oben. seen in zeitlicher Reihenfolge; Bögen ungesehener (und eigener, own) Status sind
   * farbig, gesehene grau. → [{start, sweep, color}] in Grad im Uhrzeigersinn ab „oben“ (−90° im Kreis).
   */
  function ringSegments(seen, own = false) {
    const list = Array.isArray(seen) && seen.length ? (seen.length > 30 ? [seen.every(Boolean)] : seen) : [true];
    const n = list.length;
    const gap = n > 1 ? 6 : 0;
    const sweep = 360 / n - gap;
    return list.map((s, i) => ({ start: -90 + i * (sweep + gap) + gap / 2, sweep, color: own || !s }));
  }

  /** SVG-Pfad eines Bogens um (c, c) mit Radius r von start über sweep Grad (ein ganzer Kreis als zwei Hälften). */
  function arcPath(c, r, start, sweep) {
    const at = (deg) => {
      const a = (deg * Math.PI) / 180;
      return `${Math.round((c + r * Math.cos(a)) * 1000) / 1000} ${Math.round((c + r * Math.sin(a)) * 1000) / 1000}`;
    };
    if (sweep >= 359.99) return `M ${at(start)} A ${r} ${r} 0 1 1 ${at(start + 180)} A ${r} ${r} 0 1 1 ${at(start + 360)}`;
    return `M ${at(start)} A ${r} ${r} 0 ${sweep > 180 ? 1 : 0} 1 ${at(start + sweep)}`;
  }

  /**
   * Ring um das Profilbild eines Kontakts in Chatliste, Chat-Kopf und Info wie in der App (observeStoryRings): seine laufenden
   * Status, gesehen? in zeitlicher Reihenfolge. null = kein Ring – kein Kontakt mit Status, eigene, stummgeschaltete oder alle
   * abgelaufen (now in ms). authors wie vom Handy („stories“: nur gespeicherte, nicht blockierte und Kontakte in Netzen).
   */
  function ringOf(authors, key, now) {
    if (!key) return null;
    const a = (authors || []).find((x) => x.key === key);
    if (!a || a.mine || a.muted) return null;
    const seen = (a.stories || []).filter((s) => !s.expires || s.expires > now).map((s) => !!s.viewed);
    return seen.length ? seen : null;
  }

  /** Nächstes Ablaufen eines Status (ms) – dann verschwindet sein Bogen bzw. der Ring; null = keiner. */
  function nextExpiry(authors, now) {
    let next = null;
    for (const a of authors || []) for (const s of a.stories || []) if (s.expires > now && (next == null || s.expires < next)) next = s.expires;
    return next;
  }

  /** Filter der Übersicht wie in der App (StoryLists): null = alle, 'meshup' = nur MeshUp, sonst das Netz (network). */
  const MESHUP = 'meshup';

  /** Netze, aus denen gerade Status da sind (je einmal, in der Reihenfolge der Liste) – ohne sie gibt es keine Chips. */
  function storyNetworks(authors) {
    const out = [];
    for (const a of authors || []) {
      if (a.mine || !a.network || out.some((n) => n.network === a.network)) continue;
      out.push({ network: a.network, label: a.netLabel || a.network });
    }
    return out;
  }

  /** Verfasser, die der Filter zeigt (eigene zählen nicht – „Mein Status“ steht immer oben). */
  function filterAuthors(authors, filter) {
    const list = (authors || []).filter((a) => !a.mine);
    if (!filter) return list;
    if (filter === MESHUP) return list.filter((a) => !a.network);
    return list.filter((a) => a.network === filter);
  }

  return {
    SOUND_KEY, TEXT_IMAGE, KIND, LIGHT_LUMINANCE, MESHUP, parseSound, loadSound, saveSound, startMuted, luminance, isLightBackground, linkHost,
    wideLinkImage, chatWay, fromMessage, fileName, lineRuns, textStoryPng, ringSegments, arcPath, ringOf, nextExpiry, storyNetworks,
    filterAuthors,
  };
});
