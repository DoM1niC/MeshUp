'use strict';
/* global MeshEmoji, MeshLazy, MeshEmoticons, MeshI18n, MeshMotion, MeshStickerPanel, h, t, icon, closeFloating, placeNear, api, toast, errorText, canUse */

/*
 * Emoji-Auswahl und „:“-Vorschläge am Computer und im Browser – wie bei Element bzw. Discord. Suche, Ranking und
 * Daten: emoji.js und emojidata.js.
 *
 *  - openEmojiPanel: Suchfeld, Kategorien als Leiste (Klick springt hin, beim Scrollen hervorgehoben), „Zuletzt
 *    verwendet“ zuerst, Hautfarbe, unten Vorschau mit Namen und :kurzcode:. Die Gruppen werden erst gezeichnet,
 *    wenn sie in Sicht kommen – das Öffnen bleibt flott. Tastatur: Tab wechselt Suche → Hautfarbe → Leiste →
 *    Emojis, Pfeiltasten wandern, Enter wählt, Esc schließt. Für das Eingabefeld (toggleEmojiPanel, bleibt offen)
 *    und für Reaktionen („+“ neben den schnellen Reaktionen, openReactionPicker).
 *  - attachEmojiSuggest: Nach „:“ und 2 Zeichen am Wortanfang eine Liste über dem Feld (Emoji und :kurzcode:) –
 *    nur, wenn ein Treffer so beginnt wie das Getippte (Kurzcode, Teil davon oder Wort im Namen), und nicht bei
 *    Großbuchstaben: Kurzcodes sind klein, „:Data“ ist ein Wort mit Doppelpunkt davor, Enter sendet dann wie sonst.
 *    ↑/↓ wählen, Enter oder Tab übernehmen (Enter sendet dann nicht), Esc schließt, das Getippte bleibt; „:bee:“
 *    wird sofort zu 🐝. Dazu werden Emoticons wie „:)“ zu Emojis (emoticons.js); „:-P“ zeigt deshalb keine Liste.
 *
 * Am Eingabefeld unten zwei Reiter wie bei WhatsApp: Emoji und Sticker (Stufe 35 auf dem Handy). Der Reiter Sticker
 * (stickerpanel.js, erst dann geladen) ersetzt den Inhalt der Auswahl; welcher Reiter zuletzt offen war, bleibt gemerkt.
 *
 * Eingefügt wird per insertText – Strg+Z macht es rückgängig, und das input-Ereignis merkt wie beim Tippen den
 * Entwurf und schaltet den Senden-Knopf um (composerChanged). „Zuletzt verwendet“ und die Hautfarbe liegen im
 * localStorage wie die übrigen Einstellungen der Oberfläche (im Browser löscht „Abmelden“ sie mit).
 */

const EMOJI_RECENT_STORE = 'emojiRecent';
const EMOJI_SKIN_STORE = 'emojiSkin';
/** Zuletzt offener Reiter am Eingabefeld: 'emoji' bzw. 'stickers'. */
const EMOJI_KIND_STORE = 'emojiPanelKind';
/** Spalten und Zellengröße wie .ep-grid in style.css – daraus die Höhe noch nicht gezeichneter Gruppen. */
const EMOJI_COLS = 9;
const EMOJI_CELL = 36;
const EMOJI_TAB_ICONS = { recent: '🕘', people: '😀', nature: '🐻', food: '🍔', activity: '⚽', travel: '🚗', objects: '💡', symbols: '🔣', flags: '🏳️' };
const EMOJI_SKIN_HANDS = ['✋', '✋🏻', '✋🏼', '✋🏽', '✋🏾', '✋🏿'];

function emojiLoad(key, fallback) {
  try {
    const v = localStorage.getItem(key);
    return v == null ? fallback : JSON.parse(v);
  } catch {
    return fallback;
  }
}

function emojiStore(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Speicher voll oder gesperrt – dann eben nicht gemerkt.
  }
}

/** Gewählte Hautfarbe: 0 = gelb, 1–5 = hell … dunkel. */
function emojiSkin() {
  const v = Number(emojiLoad(EMOJI_SKIN_STORE, 0));
  return Number.isInteger(v) && v >= 0 && v <= 5 ? v : 0;
}

const emojiRecent = () => emojiLoad(EMOJI_RECENT_STORE, []);

/** Für „Zuletzt verwendet“ und die Vorschläge merken (Auswahl, Vorschlag, :kurzcode:, Reaktion). */
function emojiUsed(emoji) {
  emojiStore(EMOJI_RECENT_STORE, MeshEmoji.recentUse(emojiRecent(), emoji));
}

/** Emoji eines Eintrags in der gewählten Hautfarbe (sofern die Schrift sie kennt). */
const emojiOf = (entry, tone = emojiSkin()) => MeshEmoji.withSkin(entry, tone, MeshEmoji.supportedVersion());

/**
 * text anstelle von [start, end) ins Feld – per insertText, damit Strg+Z es zurücknimmt und das input-Ereignis
 * kommt; nur wo das nicht geht, direkt (dann mit selbst ausgelöstem input-Ereignis).
 */
function insertIntoField(field, text, start = field.selectionStart ?? field.value.length, end = field.selectionEnd ?? start) {
  field.focus();
  field.setSelectionRange(start, end);
  const before = field.value;
  const done = document.execCommand('insertText', false, text);
  if (!done || (field.value === before && text)) {
    field.setRangeText(text, start, end, 'end');
    field.dispatchEvent(new Event('input', { bubbles: true }));
  }
}

// ------------------------------------------------------------------ Emoji-Auswahl

const emojiGroupLabel = (key) => (key === 'recent' ? t('emoji_recent') : key === 'search' ? t('emoji_results') : t(`emoji_group_${key}`));

/**
 * Emoji-Auswahl öffnen. onPick(emoji) bekommt das Emoji samt Hautfarbe. keepOpen: bleibt nach der Wahl offen
 * (Eingabefeld – mehrere hintereinander). mount: darin absolut positioniert, sonst fest neben anchor. current:
 * hervorgehoben (die eigene Reaktion). onClose: nach Esc (etwa zurück ins Eingabefeld).
 */
function openEmojiPanel(options) {
  // Im Browser kommen die Emoji-Daten erst jetzt (lazy.js) – dann öffnet die Auswahl einen Augenblick später.
  if (!MeshEmoji.ready()) {
    MeshLazy.run('emoji', () => (!options.anchor || options.anchor.isConnected) && openEmojiPanel(options));
    return null;
  }
  return buildEmojiPanel(options);
}

function buildEmojiPanel({ onPick, keepOpen = false, mount = null, anchor = null, current = null, onClose = null, stickers = false }) {
  const anchorRect = anchor?.getBoundingClientRect();
  closeFloating();
  const maxVersion = MeshEmoji.supportedVersion();
  const lang = MeshI18n.lang;
  const currentEntry = current ? MeshEmoji.find(current) : null;
  let tone = emojiSkin();
  const recent = MeshEmoji.recentTop(emojiRecent())
    .map((e) => MeshEmoji.find(e))
    .filter((e) => e && e.version <= maxVersion);
  const groups = [...(recent.length ? [{ key: 'recent', items: recent }] : []), ...MeshEmoji.groups(maxVersion).filter((g) => g.items.length)];
  /** Gezeigt: die Gruppen oder das Suchergebnis (eine Gruppe mit den passenden Kurzcodes). */
  let sections = groups;
  /** Emoji mit dem Tastaturfokus – nur dieses ist per Tab erreichbar (roving tabindex). */
  let cursor = { s: 0, i: 0 };
  let observer = null;

  const search = h('input', { class: 'ep-search', type: 'search', placeholder: t('emoji_search'), 'aria-label': t('emoji_search'), spellcheck: 'false', autocomplete: 'off' });
  const skinBtn = h('button', { class: 'ep-skin-btn', title: t('emoji_skin'), 'aria-label': t('emoji_skin'), 'aria-expanded': 'false' }, EMOJI_SKIN_HANDS[tone]);
  const skins = h(
    'div',
    { class: 'ep-skins', role: 'radiogroup', 'aria-label': t('emoji_skin'), hidden: true },
    EMOJI_SKIN_HANDS.map((hand, i) => h('button', { class: 'ep-skin', role: 'radio', 'aria-checked': String(i === tone), title: t(`emoji_skin_${i}`), 'aria-label': t(`emoji_skin_${i}`), onclick: () => setTone(i) }, hand)),
  );
  const tabs = h(
    'div',
    { class: 'ep-tabs', role: 'tablist', 'aria-label': t('emoji_categories') },
    groups.map((g) => h('button', { class: 'ep-tab', role: 'tab', 'data-key': g.key, title: emojiGroupLabel(g.key), 'aria-label': emojiGroupLabel(g.key), 'aria-selected': 'false', tabindex: '-1', onclick: () => jump(g.key) }, EMOJI_TAB_ICONS[g.key])),
  );
  const body = h('div', { class: 'ep-body' });
  const preview = h('div', { class: 'ep-preview' });
  // Reiter Emoji | Sticker (nur am Eingabefeld und ab Stufe 35 auf dem Handy).
  const kindTab = (kind, label, content) =>
    h('button', { class: 'ep-kind', role: 'tab', 'data-kind': kind, 'aria-selected': String(kind === 'emoji'), title: label, 'aria-label': label, onclick: () => showKind(kind) }, content);
  const kinds = stickers
    ? h('div', { class: 'ep-kinds', role: 'tablist' }, kindTab('emoji', t('sticker_tab_emoji'), icon('emoji')), kindTab('stickers', t('sticker_tab_stickers'), icon('sticker')))
    : null;
  const panel = h(
    'div',
    { class: `emoji-panel${mount ? '' : ' floating'}`, role: 'dialog', 'aria-label': t('emoji'), onclick: (e) => e.stopPropagation() },
    h('div', { class: 'ep-top' }, search, skinBtn),
    skins,
    tabs,
    body,
    preview,
    kinds,
  );

  /** Reiter wechseln: Sticker kommen nach (stickerpanel.js) und stehen dann statt der Emojis in der Auswahl. */
  function showKind(kind) {
    emojiStore(EMOJI_KIND_STORE, kind);
    for (const b of kinds.children) b.setAttribute('aria-selected', String(b.dataset.kind === kind));
    if (kind === 'emoji') {
      panel.classList.remove('stickers');
      search.focus();
      return;
    }
    MeshLazy.run('stickers', () => panel.isConnected && MeshStickerPanel.mount(panel, kinds));
  }

  function showPreview(entry, code) {
    if (!entry) {
      preview.replaceChildren(h('span', { class: 'ep-hint' }, t('emoji_hint')));
      return;
    }
    preview.replaceChildren(
      h('span', { class: 'ep-big' }, emojiOf(entry, tone)),
      h('span', { class: 'ep-info' }, h('span', { class: 'ep-name' }, MeshEmoji.label(entry, lang)), h('span', { class: 'ep-code' }, `:${code || entry.codes[0]}:`)),
    );
  }

  function cell(sec, s, i) {
    const entry = sec.items[i];
    return h('button', { class: `ep-cell${entry === currentEntry ? ' mine' : ''}`, tabindex: s === cursor.s && i === cursor.i ? '0' : '-1', 'data-s': s, 'data-i': i, 'aria-label': MeshEmoji.label(entry, lang) }, emojiOf(entry, tone));
  }

  /** Gruppe zeichnen (beim ersten Mal in Sicht oder per Tastatur/Leiste angesprungen). */
  function fill(sec) {
    if (!sec || sec.filled) return;
    sec.filled = true;
    const s = sections.indexOf(sec);
    sec.grid.append(...sec.items.map((_, i) => cell(sec, s, i)));
    observer?.unobserve(sec.grid);
  }

  function renderBody() {
    observer?.disconnect();
    body.replaceChildren();
    if (!sections.length) {
      body.append(h('div', { class: 'ep-empty' }, t('emoji_none')));
      return;
    }
    observer = new IntersectionObserver(
      (list) => {
        for (const x of list) if (x.isIntersecting) fill(sections.find((sec) => sec.grid === x.target));
      },
      { root: body, rootMargin: '240px 0px' },
    );
    for (const sec of sections) {
      sec.filled = false;
      sec.grid = h('div', { class: 'ep-grid', role: 'group', 'aria-label': emojiGroupLabel(sec.key), style: { height: `${Math.ceil(sec.items.length / EMOJI_COLS) * EMOJI_CELL}px` } });
      sec.el = h('section', { class: 'ep-section', 'data-key': sec.key }, h('div', { class: 'ep-title' }, emojiGroupLabel(sec.key)), sec.grid);
      body.append(sec.el);
      observer.observe(sec.grid);
    }
  }

  /** Abschnitt oben im Bild = Knopf in der Leiste hervorgehoben (beim Suchen keiner). */
  function highlight() {
    let active = null;
    if (sections === groups) {
      const top = body.scrollTop;
      active = sections[0];
      for (const sec of sections) if (sec.el.offsetTop - 4 <= top) active = sec;
      if (top > 0 && top + body.clientHeight >= body.scrollHeight - 2) active = sections.at(-1);
    }
    const focusable = active || groups[0];
    for (const tab of tabs.children) {
      const on = tab.dataset.key === active?.key;
      tab.classList.toggle('active', on);
      tab.setAttribute('aria-selected', String(on));
      tab.tabIndex = tab.dataset.key === focusable.key ? 0 : -1;
    }
  }

  /** Was oben gleich zu sehen ist, sofort zeichnen – der Rest folgt beim Scrollen. */
  function fillTop() {
    fill(sections[0]);
    if (sections[0]?.items.length < EMOJI_COLS * 8) fill(sections[1]);
  }

  function showGroups() {
    if (sections === groups) return;
    search.value = '';
    sections = groups;
    cursor = { s: 0, i: 0 };
    renderBody();
    fillTop();
  }

  function jump(key) {
    showGroups();
    const s = sections.findIndex((sec) => sec.key === key);
    if (s < 0) return;
    fill(sections[s]);
    body.scrollTop = sections[s].el.offsetTop;
    setCursor(s, 0);
    highlight();
  }

  function filter() {
    const q = search.value.trim();
    if (!q) {
      showGroups();
    } else {
      const hits = MeshEmoji.search(q, { recent: emojiRecent(), limit: 200, maxVersion });
      sections = hits.length ? [{ key: 'search', items: hits.map((x) => x.entry), codes: hits.map((x) => x.code) }] : [];
      cursor = { s: 0, i: 0 };
      renderBody();
      fillTop();
    }
    body.scrollTop = 0;
    highlight();
  }

  const cellAt = (s, i) => sections[s]?.grid?.children[i] || null;

  function setCursor(s, i) {
    cellAt(cursor.s, cursor.i)?.setAttribute('tabindex', '-1');
    cursor = { s, i };
    fill(sections[s]);
    cellAt(s, i)?.setAttribute('tabindex', '0');
  }

  /** Emoji fokussieren und so scrollen, dass es nicht unter dem mitlaufenden Gruppentitel liegt. */
  function focusCell(s, i) {
    if (!sections[s]?.items.length) return;
    setCursor(s, Math.max(0, Math.min(i, sections[s].items.length - 1)));
    const btn = cellAt(cursor.s, cursor.i);
    if (!btn) return;
    btn.focus({ preventScroll: true });
    const title = sections[cursor.s].el.firstChild.offsetHeight;
    if (btn.offsetTop - title < body.scrollTop) body.scrollTop = btn.offsetTop - title;
    else if (btn.offsetTop + btn.offsetHeight > body.scrollTop + body.clientHeight) body.scrollTop = btn.offsetTop + btn.offsetHeight - body.clientHeight;
  }

  /** Pfeiltasten im Raster, über Gruppengrenzen hinweg in derselben Spalte. */
  function move(key) {
    const { s, i } = cursor;
    const len = sections[s].items.length;
    const col = i % EMOJI_COLS;
    const lastRow = Math.floor((len - 1) / EMOJI_COLS);
    if (key === 'ArrowRight') {
      if (i + 1 < len) focusCell(s, i + 1);
      else if (s + 1 < sections.length) focusCell(s + 1, 0);
    } else if (key === 'ArrowLeft') {
      if (i > 0) focusCell(s, i - 1);
      else if (s > 0) focusCell(s - 1, sections[s - 1].items.length - 1);
    } else if (key === 'ArrowDown') {
      if (i + EMOJI_COLS < len) focusCell(s, i + EMOJI_COLS);
      else if (Math.floor(i / EMOJI_COLS) < lastRow) focusCell(s, len - 1);
      else if (s + 1 < sections.length) focusCell(s + 1, col);
    } else if (key === 'ArrowUp') {
      if (i - EMOJI_COLS >= 0) focusCell(s, i - EMOJI_COLS);
      else if (s > 0) {
        const prev = sections[s - 1].items.length;
        focusCell(s - 1, Math.min(Math.floor((prev - 1) / EMOJI_COLS) * EMOJI_COLS + col, prev - 1));
      } else search.focus();
    } else if (key === 'Home') {
      focusCell(0, 0);
    } else if (key === 'End') {
      focusCell(sections.length - 1, sections.at(-1).items.length - 1);
    }
  }

  function close() {
    observer?.disconnect();
    panel.remove();
  }

  /** Gewählt: merken, weitergeben; per Tastatur gewählt bleibt der Fokus im Panel (refocus). */
  function pick(s, i, refocus = null) {
    const entry = sections[s]?.items[i];
    if (!entry) return;
    const emoji = emojiOf(entry, tone);
    emojiUsed(emoji);
    if (!keepOpen) close();
    onPick(emoji);
    if (keepOpen && refocus && panel.isConnected) refocus();
  }

  function setTone(i) {
    tone = i;
    emojiStore(EMOJI_SKIN_STORE, i);
    skinBtn.textContent = EMOJI_SKIN_HANDS[i];
    for (const [k, b] of [...skins.children].entries()) b.setAttribute('aria-checked', String(k === i));
    for (const sec of sections) {
      if (!sec.filled) continue;
      for (const [k, b] of [...sec.grid.children].entries()) if (sec.items[k].skins) b.textContent = emojiOf(sec.items[k], tone);
    }
    toggleSkins(false);
    skinBtn.focus();
  }

  function toggleSkins(show = skins.hidden) {
    skins.hidden = !show;
    skinBtn.setAttribute('aria-expanded', String(show));
    if (show) skins.children[tone].focus();
  }

  // ---- Ereignisse
  search.addEventListener('input', filter);
  search.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      focusCell(0, 0);
    } else if (e.key === 'Enter' && search.value.trim()) {
      e.preventDefault();
      pick(0, 0, () => search.focus());
    }
  });
  skinBtn.onclick = () => toggleSkins();
  skins.addEventListener('keydown', (e) => {
    const i = [...skins.children].indexOf(document.activeElement);
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      e.preventDefault();
      skins.children[(i + (e.key === 'ArrowRight' ? 1 : 5)) % 6].focus();
    }
  });
  tabs.addEventListener('keydown', (e) => {
    if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
    e.preventDefault();
    const list = [...tabs.children];
    const next = list[(list.indexOf(document.activeElement) + (e.key === 'ArrowRight' ? 1 : list.length - 1)) % list.length];
    jump(next.dataset.key);
    next.focus();
  });
  const cellOf = (target) => target?.closest?.('.ep-cell');
  body.addEventListener('click', (e) => {
    const b = cellOf(e.target);
    if (!b) return;
    const s = Number(b.dataset.s);
    const i = Number(b.dataset.i);
    // Per Tastatur (Enter, Leertaste: detail 0) gewählt: dort weiter; mit der Maus bleibt der Fokus im Feld.
    pick(s, i, e.detail === 0 ? () => focusCell(s, i) : null);
  });
  const previewOf = (b) => {
    const sec = sections[Number(b.dataset.s)];
    showPreview(sec?.items[Number(b.dataset.i)], sec?.codes?.[Number(b.dataset.i)]);
  };
  body.addEventListener('mouseover', (e) => {
    const b = cellOf(e.target);
    if (b) previewOf(b);
  });
  body.addEventListener('mouseleave', () => {
    const b = cellOf(document.activeElement);
    if (b && panel.contains(b)) previewOf(b);
    else showPreview(null);
  });
  body.addEventListener('focusin', (e) => {
    const b = cellOf(e.target);
    if (!b) return;
    setCursor(Number(b.dataset.s), Number(b.dataset.i));
    previewOf(b);
  });
  body.addEventListener('keydown', (e) => {
    if (!cellOf(e.target) || !['ArrowRight', 'ArrowLeft', 'ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return;
    e.preventDefault();
    move(e.key);
  });
  let frame = 0;
  body.addEventListener('scroll', () => {
    if (!frame) {
      frame = requestAnimationFrame(() => {
        frame = 0;
        highlight();
      });
    }
  });
  panel.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      if (!skins.hidden) {
        toggleSkins(false);
        skinBtn.focus();
        return;
      }
      close();
      onClose?.();
    } else if (e.key === 'Tab' && !panel.classList.contains('stickers')) {
      // Tab bleibt im Panel: Suche → Hautfarbe (→ Auswahl der Hautfarbe) → Leiste → Emojis → Suche.
      const stops = [search, skinBtn, skins.hidden ? null : skins.children[tone], [...tabs.children].find((x) => x.tabIndex === 0), cellAt(cursor.s, cursor.i)].filter(Boolean);
      const at = stops.findIndex((x) => x === document.activeElement || x.contains(document.activeElement) || (x.parentNode === skins && skins.contains(document.activeElement)));
      const next = stops[(at + (e.shiftKey ? stops.length - 1 : 1) + stops.length) % stops.length];
      e.preventDefault();
      if (next === cellAt(cursor.s, cursor.i)) focusCell(cursor.s, cursor.i);
      else next.focus();
    }
  });

  renderBody();
  showPreview(null);
  // Schließen blendet aus (motion.js) – auch über dem Eingabefeld, wo die Auswahl nicht direkt in <body> hängt.
  MeshMotion.animateRemoval(panel);
  if (mount) mount.append(panel);
  else placeNear(panel, anchorRect || anchor, true);
  fillTop();
  highlight();
  search.focus();
  if (kinds && emojiLoad(EMOJI_KIND_STORE, 'emoji') === 'stickers') showKind('stickers');
  return panel;
}

/** Smiley-Knopf im Eingabefeld: Auswahl auf bzw. zu; Gewähltes kommt an den Cursor, das Panel bleibt offen. */
function toggleEmojiPanel(input) {
  // Eine Auswahl, die gerade ausblendet, zählt nicht mehr als offen – der Klick öffnet dann eine neue.
  const existing = document.querySelector('.emoji-panel:not(.leaving)');
  closeFloating();
  if (existing) return;
  const conversation = document.getElementById('conversation');
  if (!conversation) return;
  // Im Browser erst die Emoji-Daten (lazy.js).
  if (!MeshEmoji.ready()) {
    MeshLazy.run('emoji', () => !document.querySelector('.emoji-panel:not(.leaving)') && toggleEmojiPanel(input));
    return;
  }
  // Inzwischen neu gezeichnet (etwa nach einem Ereignis vom Handy)? Dann ins aktuelle Feld.
  const field = () => (input.isConnected ? input : document.getElementById('input'));
  const panel = openEmojiPanel({
    keepOpen: true,
    mount: conversation,
    // Reiter Sticker (Stufe 35): senden in den offenen Chat, als Antwort, wenn eine offen ist (stickerpanel.js).
    stickers: canUse('stickers'),
    onPick: (emoji) => {
      const f = field();
      if (f) insertIntoField(f, emoji);
    },
    onClose: () => field()?.focus(),
  });
  // Über dem Eingabefeld, auch wenn es mehrzeilig ist oder eine Antwort-Leiste trägt.
  const composer = document.getElementById('composer');
  if (composer) panel.style.bottom = `${Math.round(conversation.getBoundingClientRect().bottom - composer.getBoundingClientRect().top + 8)}px`;
}

/** Reagieren mit einem beliebigen Emoji („+“ neben den schnellen Reaktionen); die eigene Reaktion nimmt man so zurück. */
function openReactionPicker(m, anchor) {
  const mine = m.reactions?.find((r) => r.mine)?.emoji || null;
  openEmojiPanel({
    anchor,
    current: mine,
    onPick: (emoji) => api.rpc('react', { message: m.id, emoji: emoji === mine ? null : emoji }).catch((e) => toast(errorText(e))),
  });
}

// ------------------------------------------------------------------ „:“-Vorschläge im Eingabefeld

/**
 * Offene Liste (es gibt höchstens eine): Feld, Treffer, Auswahl; moved = Auswahl mit Pfeiltasten bzw. Maus geändert;
 * dismissed = mit Esc geschlossen für diesen „:“.
 */
const emojiSuggest = { field: null, el: null, hits: [], sel: 0, moved: false, query: null, start: -1, dismissed: null };

function hideEmojiSuggest() {
  const s = emojiSuggest;
  s.el?.remove();
  if (s.field) {
    s.field.setAttribute('aria-expanded', 'false');
    s.field.removeAttribute('aria-activedescendant');
  }
  s.el = null;
  s.hits = [];
  s.query = null;
}

function selectEmojiSuggest(i) {
  const s = emojiSuggest;
  if (!s.el) return;
  s.sel = i;
  s.moved = true;
  for (const [k, item] of [...s.el.children].entries()) {
    item.classList.toggle('selected', k === i);
    item.setAttribute('aria-selected', String(k === i));
  }
  const item = s.el.children[i];
  item?.scrollIntoView({ block: 'nearest' });
  if (item) s.field.setAttribute('aria-activedescendant', item.id);
}

function acceptEmojiSuggest(i) {
  const s = emojiSuggest;
  const field = s.field;
  const hit = s.hits[i];
  if (!field || !hit) return;
  const q = MeshEmoji.colonQuery(field.value, field.selectionStart);
  hideEmojiSuggest();
  if (!q) return;
  const emoji = emojiOf(hit.entry);
  emojiUsed(emoji);
  insertIntoField(field, emoji, q.start, q.end);
}

/** Liste zum Text vor dem Cursor zeigen, nachziehen oder schließen. */
function updateEmojiSuggest(field) {
  const s = emojiSuggest;
  if (document.activeElement !== field || field.selectionStart !== field.selectionEnd) return hideEmojiSuggest();
  const q = MeshEmoji.colonQuery(field.value, field.selectionStart);
  // Im Browser kommen die Daten beim ersten „:“ nach (lazy.js) – danach die Liste zum dann getippten Stand.
  if (q && !MeshEmoji.ready()) {
    MeshLazy.run('emoji', () => updateEmojiSuggest(field));
    return hideEmojiSuggest();
  }
  // „:-P“ ist ein Emoticon (emoticons.js), kein angefangener :kurzcode: – keine Liste, Enter sendet wie sonst. Ebenso
  // „:Data“: Kurzcodes sind kleingeschrieben, mit Großbuchstaben ist es ein Wort mit Doppelpunkt davor.
  if (!q || /\p{Lu}/u.test(q.query) || MeshEmoticons.before(field.value, field.selectionStart)) {
    s.dismissed = null;
    return hideEmojiSuggest();
  }
  const prefix = field.value.slice(0, q.start + 1);
  if (s.dismissed && s.dismissed.field === field && s.dismissed.prefix === prefix) return hideEmojiSuggest();
  if (s.el && s.field === field && s.query === q.query && s.start === q.start) return undefined;
  const hits = MeshEmoji.search(q.query, { recent: emojiRecent(), limit: 40, maxVersion: MeshEmoji.supportedVersion() });
  // Nur mit einem Treffer, der so beginnt wie das Getippte (:bee → 🐝 :bee:, :biene → 🐝 Biene) – „:data“ fände sonst bloß
  // Verwandtes (📈 über ein Stichwort), und Enter übernähme es statt zu senden. Die Rangfolge stellt solche Treffer vorn.
  if (!hits.length || hits[0].tier > MeshEmoji.PREFIX_TIER) return hideEmojiSuggest();
  hideEmojiSuggest();
  Object.assign(s, { field, hits, sel: 0, moved: false, query: q.query, start: q.start });
  const lang = MeshI18n.lang;
  s.el = h(
    'div',
    { class: 'emoji-suggest', id: 'emoji-suggest', role: 'listbox', 'aria-label': t('emoji_suggestions') },
    hits.map((hit, i) =>
      h(
        'div',
        {
          class: `es-item${i === 0 ? ' selected' : ''}`,
          id: `emoji-suggest-${i}`,
          role: 'option',
          'aria-selected': String(i === 0),
          // Fokus und Cursor bleiben im Feld.
          onmousedown: (e) => e.preventDefault(),
          onmousemove: () => s.sel !== i && selectEmojiSuggest(i),
          onclick: () => acceptEmojiSuggest(i),
        },
        h('span', { class: 'es-emoji' }, emojiOf(hit.entry)),
        h('span', { class: 'es-code' }, `:${hit.code}:`),
        h('span', { class: 'es-name' }, MeshEmoji.label(hit.entry, lang)),
      ),
    ),
  );
  document.body.append(s.el);
  // Über dem Feld (bzw. dem Kasten darum), so breit wie dieser, höchstens bis zum oberen Fensterrand.
  const r = (field.emojiSuggestBox?.() || field).getBoundingClientRect();
  s.el.style.left = `${Math.round(Math.max(8, r.left))}px`;
  s.el.style.width = `${Math.round(Math.min(Math.max(r.width, 260), 460, window.innerWidth - 16))}px`;
  s.el.style.bottom = `${Math.round(window.innerHeight - r.top + 6)}px`;
  s.el.style.maxHeight = `${Math.round(Math.min(9.5 * 36 + 8, r.top - 14))}px`;
  field.setAttribute('aria-expanded', 'true');
  field.setAttribute('aria-controls', 'emoji-suggest');
  field.setAttribute('aria-activedescendant', 'emoji-suggest-0');
  return undefined;
}

/** Tasten, solange die Liste offen ist – vor den Tasten des Felds selbst (Enter sendet dann nicht). */
function emojiSuggestKey(e, field) {
  const s = emojiSuggest;
  if (!s.el || s.field !== field || e.isComposing || e.altKey || e.ctrlKey || e.metaKey) return;
  const n = s.hits.length;
  if (e.key === 'ArrowDown') selectEmojiSuggest((s.sel + 1) % n);
  else if (e.key === 'ArrowUp') selectEmojiSuggest((s.sel + n - 1) % n);
  else if (e.key === 'Enter' && !e.shiftKey && !s.moved && !(s.hits[s.sel]?.tier <= MeshEmoji.PREFIX_TIER)) {
    // Enter übernimmt nur einen Treffer, der mit dem Getippten beginnt (oder einen mit ↑/↓ gewählten) – sonst sendet es.
    hideEmojiSuggest();
    return;
  } else if ((e.key === 'Enter' || e.key === 'Tab') && !e.shiftKey) acceptEmojiSuggest(s.sel);
  else if (e.key === 'Escape') {
    s.dismissed = { field, prefix: field.value.slice(0, s.start + 1) };
    hideEmojiSuggest();
  } else return;
  e.preventDefault();
  e.stopImmediatePropagation();
}

/**
 * „:“-Vorschläge an ein Eingabefeld hängen (Eingabefeld unten, Status, Antwort auf einen Status). box: Element,
 * über dem die Liste erscheint (sonst das Feld). Die Tasten hören in der Capture-Phase – am Feld selbst vor dessen
 * eigenem keydown, also vor „Enter sendet“.
 */
function attachEmojiSuggest(field, { box = null } = {}) {
  // Emoticons wie „:)“ beim Tippen zu Emojis (emoticons.js) – vor dem eigenen input-Listener, der auf das Ergebnis schaut.
  MeshEmoticons.attach(field);
  field.emojiSuggestBox = box;
  field.setAttribute('aria-autocomplete', 'list');
  field.setAttribute('aria-expanded', 'false');
  // Wer schreibt, will bald Emojis: Im Browser die Daten schon beim ersten Fokus holen (lazy.js).
  field.addEventListener('focus', () => MeshLazy.load('emoji').catch(() => {}), { once: true });
  field.addEventListener('keydown', (e) => emojiSuggestKey(e, field), true);
  field.addEventListener('input', (e) => {
    // „:bee:“ getippt (nicht eingefügt): sofort durch 🐝 ersetzen – Strg+Z holt „:bee:“ zurück.
    if (e.inputType === 'insertText' && e.data?.endsWith(':')) {
      const c = MeshEmoji.closedCode(field.value, field.selectionStart);
      if (c && c.entry.version <= MeshEmoji.supportedVersion()) {
        const emoji = emojiOf(c.entry);
        emojiUsed(emoji);
        hideEmojiSuggest();
        insertIntoField(field, emoji, c.start, c.end);
        return;
      }
    }
    updateEmojiSuggest(field);
  });
  for (const type of ['click', 'keyup', 'focus']) field.addEventListener(type, () => updateEmojiSuggest(field));
  field.addEventListener('blur', () => emojiSuggest.field === field && hideEmojiSuggest());
}

// Klick daneben schließt die Liste (auch wenn das Feld dabei verschwindet).
document.addEventListener(
  'mousedown',
  (e) => {
    const s = emojiSuggest;
    if (s.el && !s.el.contains(e.target) && e.target !== s.field) hideEmojiSuggest();
  },
  true,
);
window.addEventListener('resize', () => hideEmojiSuggest());
