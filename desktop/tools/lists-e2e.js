'use strict';

/**
 * Ende-zu-Ende-Test der eigenen Listen der Chatliste (Stufe 45, src/renderer/chatlists.js, chatlist.js): Startet MeshUp
 * unsichtbar, koppelt ein simuliertes Handy (Stufe 45, merkt sich Listen und Chats wie DesktopApi.kt und schickt nach jeder
 * Änderung „chatLists“ und die Chatliste) und prüft über das DevTools-Protokoll:
 *
 *  - Chips: Alle, Ungelesen, Favoriten, Gruppen, dann die Listen (Emoji davor, Farbpunkt ohne Emoji), die Netze, am Ende „+“,
 *  - Filter einer Liste (gemerkt in localStorage chatFilter), zweiter Klick nimmt ihn zurück,
 *  - „Neue Liste erstellen“: Knopf aus ohne Namen, Vorschlag übernimmt Name und Farbe, Farbwahl, Emoji, „Personen oder Gruppen
 *    hinzufügen“ (alle Chats), Entfernen, „Liste erstellen“ schickt „chatListSet“ und wählt die neue Liste,
 *  - Rechtsklick auf einen Listen-Chip: „Liste bearbeiten“ (Titel, „Speichern“, mit id) und „Liste löschen“ (Rückfrage), danach
 *    fällt der Filter auf „Alle“ zurück – auch, wenn die Liste anderswo gelöscht wird,
 *  - Stufe 53: „Nach links“ bzw. „Nach rechts“ am Listen-Chip („chatListOrder“ mit der neuen Reihenfolge, am Rand gesperrt),
 *    eingebaute Chips ohne Menü, keine Anfrage der Stufe 54,
 *  - Stufe 54 (alle Chips sortierbar wie bei WhatsApp): Chips in der Reihenfolge vom Handy (filters), die einzige Liste per
 *    „Nach links“ vor „Ungelesen“ („chatFilterOrder“ mit allen Schlüsseln), Menü an „Ungelesen“/„Gruppen“ (nach links/rechts,
 *    „Ausblenden“ → „chatFilterHide“), ausgeblendet kein Chip und der gewählte Filter fällt auf „Alle“ zurück, „Alle“ und die
 *    übrigen eingebauten blenden ihn wieder ein; ein Netz-Chip steht fest hinten und hat kein Menü,
 *  - Stufe 55 (Netz-Chips in der Reihenfolge): WhatsApp zunächst hinten, „Nach links“ am Netz-Chip („chatFilterOrder“ mit dem
 *    Netz-Schlüssel @net:whatsapp), gewählt und „Ausblenden“ („chatFilterHide“ @net:whatsapp, Hinweis mit „Rückgängig“): kein
 *    Chip, „Alle“ gilt und zeigt die WhatsApp-Chats weiterhin, gemerkt bleibt er; „Alle“ blendet ihn wieder ein (wieder gewählt),
 *  - Menü zum Chat: „Zu Liste hinzufügen“ mit Häkchen („chatListAdd“) und „Neue Liste“ mit dem Chat – auch im Archiv,
 *  - ein Handy mit Stufe 44: keine Listen-Chips, „+“ gesperrt mit Hinweis, kein „Zu Liste hinzufügen“.
 *
 * Mit --shots legt er Bildschirmfotos ab (hell und dunkel: Chips, Seite, Menü).
 *
 *   node tools/lists-e2e.js [--dir <absoluter Datenordner>] [--port 47951] [--debug-port 9951] [--shots <Ordner>] [--keep]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const MIN = 60000;

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

async function waitFor(what, fn, timeout = 8000, interval = 40) {
  const until = Date.now() + timeout;
  let last;
  for (;;) {
    try {
      last = await fn();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    if (Date.now() > until) throw new Error(`Zeitüberschreitung: ${what}${last instanceof Error ? ` (${last.message})` : ''}`);
    await sleep(interval);
  }
}

/** Seite der Oberfläche über das DevTools-Protokoll (wie in chatmenu-e2e.js), dazu Maus und Tasten. */
class Page {
  static async open(port) {
    const target = await waitFor(
      'Seite der Oberfläche',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && /index\.html$/.test(t.url)),
      30000,
      250,
    );
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    return new Page(ws);
  }

  constructor(ws) {
    this.ws = ws;
    this.next = 1;
    this.pending = new Map();
    this.problems = [];
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.method === 'Runtime.consoleAPICalled' && (m.params.type === 'error' || m.params.type === 'warning')) {
        this.problems.push(`${m.params.type}: ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`);
      } else if (m.method === 'Runtime.exceptionThrown') {
        this.problems.push(`exception: ${m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text}`);
      }
      const p = this.pending.get(m.id);
      if (!p) return;
      this.pending.delete(m.id);
      if (m.error) p.reject(new Error(m.error.message));
      else p.resolve(m.result);
    };
  }

  send(method, params = {}) {
    const id = this.next++;
    this.ws.send(JSON.stringify({ id, method, params }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  async eval(expression) {
    const r = await this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  }

  async move(x, y) {
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
  }

  async click(x, y, button = 'left') {
    await this.move(x, y);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button, clickCount: 1 });
  }

  async key(key, code, keyCode, modifiers = 0) {
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, modifiers });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, modifiers });
  }

  async type(text) {
    await this.send('Input.insertText', { text });
  }

  async scheme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(250);
  }

  async shot(dir, name) {
    if (!dir) return;
    await this.eval(SETTLE);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  /** Hell und dunkel. */
  async shots(dir, name) {
    if (!dir) return;
    await this.shot(dir, `${name}-hell`);
    await this.scheme(true);
    await this.shot(dir, `${name}-dunkel`);
    await this.scheme(false);
  }

  close() {
    this.ws.close();
  }
}

// ------------------------------------------------------------------ simuliertes Handy

const WA = { network: 'whatsapp', netLabel: 'WhatsApp', peerKey: null };
const FAMILY = '0b8a9c1e-1111-4222-8333-944445555666';
/** Eingebaute Filter (devices.ChatFilterOrder) in ihrer Standard-Reihenfolge. */
const BUILTIN = ['@unread', '@favorites', '@groups'];
const COLORS = ['green', 'teal', 'blue', 'indigo', 'purple', 'pink', 'red', 'orange', 'amber', 'brown'];

/**
 * Handy, das Listen und Chats wie DesktopApi.kt führt: chatLists, chatListSet, chatListDelete, chatListAdd (Stufe 45),
 * chatListOrder (Stufe 53), ab Stufe 54 (state.api) filters, chatFilterOrder und chatFilterHide (data.ChatLists.reorderFilters),
 * ab Stufe 55 mit den Netz-Chips (@net:<Netz>) – Chats tragen lists. Nach jeder Änderung kommen „chatLists“ und die Chatliste
 * als Ereignis. Jede Anfrage landet in rpcs.
 */
function simPhone() {
  const now = Date.now();
  const demo = demoHandler();
  const base = { lastKind: 0, lastOutgoing: false, lastStatus: 3, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false, blocked: false, active: true, group: false, broadcast: false, avatarId: null };
  const chat = (id, title, minutesAgo, o = {}) => ({ ...base, id, title, lastText: `Hallo von ${title}`, lastId: `${id}-last`, lastTime: now - minutesAgo * MIN, ...o });
  const state = {
    rpcs: [],
    push: null,
    api: 53,
    // Stufe 54: alle Chips nach „Alle“ in einer Reihenfolge (eingebaute und Listen), ausgeblendete eingebaute.
    order: [...BUILTIN, FAMILY],
    hidden: [],
    lists: [{ id: FAMILY, name: 'Familie', emoji: '👪', color: 'pink' }],
    chats: [
      chat('g1', 'Schweden 2026', 3, { group: true, pinned: true, unread: 2, lists: [FAMILY] }),
      chat('aa11', 'Lucas Brandt', 42, { peerKey: 'a1'.repeat(32), favorite: true, lists: [FAMILY] }),
      chat('wa1', 'Erika Muster', 50, { ...WA, netKind: 'dm' }),
      chat('bl11', '3 Empfänger', 60, { broadcast: true, status: 'Lucas Brandt, Mama, Steven Burghardt', lastOutgoing: true }),
      chat('bb22', 'Mama', 26 * 60, { peerKey: 'b2'.repeat(32) }),
      chat('cc33', 'Steven Burghardt', 3 * 24 * 60, { peerKey: 'c3'.repeat(32) }),
    ],
  };
  const sorted = () => [...state.chats].sort((a, b) => b.pinned - a.pinned || b.lastTime - a.lastTime);
  const listsJson = () => state.lists.map((l) => ({ ...l, chats: state.chats.filter((c) => (c.lists || []).includes(l.id)).map((c) => c.id).sort() }));
  // Ab Stufe 55: Netze mit Chats (wie NetDao.observeChatNetworks) als Netz-Chips.
  const netKeys = () => (state.api >= 55 ? [...new Set(state.chats.filter((c) => c.network).map((c) => `@net:${c.network}`))] : []);
  // Wie ChatFilterOrder.order: was es gibt, in der Reihenfolge; fehlende Listen hinten, Netze ohne Platz ganz hinten.
  const filtersJson = () => {
    const ids = state.lists.map((l) => l.id);
    const nets = netKeys();
    const order = state.order.filter((k) => BUILTIN.includes(k) || ids.includes(k) || nets.includes(k));
    return {
      order: [...order, ...ids.filter((id) => !order.includes(id)), ...nets.filter((k) => !order.includes(k))],
      hidden: [...BUILTIN.filter((k) => state.hidden.includes(k)), ...state.hidden.filter((k) => nets.includes(k)).sort()],
    };
  };
  // Listen in der Reihenfolge der Chips (wie die Datenbank nach position).
  const syncLists = () => {
    const order = filtersJson().order;
    state.lists.sort((a, b) => order.indexOf(a.id) - order.indexOf(b.id));
  };
  const listsEvent = () => ({ t: 'event', e: 'chatLists', lists: listsJson(), ...(state.api >= 54 ? { filters: filtersJson() } : {}) });
  const setIn = (c, id, on) => {
    const ids = new Set(c.lists || []);
    if (on) ids.add(id);
    else ids.delete(id);
    if (ids.size) c.lists = [...ids].sort();
    else delete c.lists;
  };
  const changed = () =>
    setTimeout(() => {
      state.push?.(listsEvent());
      state.push?.({ t: 'event', e: 'chats', chats: sorted() });
    }, 120);
  const coded = (message, code) => Object.assign(new Error(message), { code });
  const listOf = (id) => {
    const l = state.lists.find((x) => x.id === id);
    if (!l) throw coded('Diese Liste gibt es nicht mehr', 'LIST_NOT_FOUND');
    return l;
  };
  state.listsJson = listsJson;
  state.listsEvent = listsEvent;
  state.sorted = sorted;
  /** Anderswo (anderes Handy) gelöscht: Liste weg, Ereignisse wie vom Handy. */
  state.deleteElsewhere = (id) => {
    state.lists = state.lists.filter((l) => l.id !== id);
    for (const c of state.chats) setIn(c, id, false);
    changed();
  };
  const handler = async (req) => {
    if (!['avatar', 'typing'].includes(req.t)) state.rpcs.push(req);
    switch (req.t) {
      case 'chats':
        return { chats: sorted() };
      case 'chatLists':
        return { lists: listsJson(), ...(state.api >= 54 ? { filters: filtersJson() } : {}) };
      case 'chatListSet': {
        const name = String(req.name ?? '').trim();
        if (!name) throw coded('Der Name darf nicht leer sein', 'NAME_EMPTY');
        const l = req.list ? listOf(req.list) : { id: crypto.randomUUID() };
        if (!req.list) state.lists.push(l);
        Object.assign(l, { name, emoji: req.emoji || null, color: COLORS.includes(req.color) ? req.color : l.color || 'green' });
        if (Array.isArray(req.chats)) for (const c of state.chats) setIn(c, l.id, req.chats.includes(c.id));
        changed();
        return { list: l.id };
      }
      case 'chatListDelete':
        listOf(req.list);
        state.deleteElsewhere(req.list);
        return {};
      case 'chatListAdd': {
        const l = listOf(req.list);
        const c = state.chats.find((x) => x.id === req.chat);
        if (!c) throw coded('Chat nicht gefunden', 'CHAT_NOT_FOUND');
        setIn(c, l.id, req.on !== false);
        changed();
        return {};
      }
      case 'chatListOrder': {
        // Wie data.ChatLists.reorder: die genannten in dieser Reihenfolge, fehlende dahinter, unbekannte fallen weg – die
        // eingebauten behalten ihren Platz.
        const wanted = (req.lists || []).map((id) => state.lists.find((l) => l.id === id)).filter(Boolean);
        state.lists = [...wanted, ...state.lists.filter((l) => !wanted.includes(l))];
        const next = state.lists.map((l) => l.id);
        state.order = filtersJson().order.map((k) => (BUILTIN.includes(k) ? k : next.shift()));
        changed();
        return {};
      }
      case 'chatFilterOrder': {
        if (state.api < 54) throw coded('Unbekannte Anfrage', 'UNKNOWN_REQUEST');
        // Wie data.ChatLists.reorderFilters: alle Schlüssel gemeinsam, fehlende dahinter, unbekannte fallen weg; fehlende Netze
        // (ein Computer der Stufe 54 kennt keine) behalten ihren Platz.
        const known = filtersJson().order;
        const wanted = [...new Set((req.order || []).filter((k) => known.includes(k)))];
        const kept = known.filter((k) => k.startsWith('@net:') && !wanted.includes(k));
        const rest = [...wanted, ...known.filter((k) => !wanted.includes(k) && !kept.includes(k))];
        state.order = kept.length ? known.map((k) => (kept.includes(k) ? k : rest.shift())) : rest;
        syncLists();
        changed();
        return {};
      }
      case 'chatFilterHide': {
        if (state.api < 54) throw coded('Unbekannte Anfrage', 'UNKNOWN_REQUEST');
        const fixed = BUILTIN.includes(req.filter) || (state.api >= 55 && /^@net:[a-z0-9]{1,32}$/.test(req.filter));
        if (!fixed || typeof req.hidden !== 'boolean') throw coded('Ungültige Anfrage', 'BAD_REQUEST');
        state.hidden = req.hidden ? [...new Set([...state.hidden, req.filter])] : state.hidden.filter((k) => k !== req.filter);
        changed();
        return {};
      }
      case 'chatSet':
        if (typeof req.archived === 'boolean') {
          state.chats.find((x) => x.id === req.chat).archived = req.archived;
          changed();
        }
        return {};
      case 'open':
        return { chat: req.chat, messages: [] };
      case 'close':
      case 'netWatch':
        return {};
      default:
        return demo(req);
    }
  };
  return { state, handler };
}

// ------------------------------------------------------------------ Hilfen in der Seite

const SETTLE = `(() => {
  const running = document.getAnimations().filter((a) => a.playState === 'running' && a.effect && a.effect.getComputedTiming().endTime !== Infinity);
  return Promise.all(running.map((a) => a.finished.catch(() => {}))).then(() => new Promise((r) => requestAnimationFrame(() => r(true))));
})()`;

const rectOf = (page, sel) =>
  page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) return null; el.scrollIntoView({ block: 'nearest', inline: 'nearest' }); const r = el.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2, left: r.left, top: r.top, right: r.right, bottom: r.bottom, width: r.width, height: r.height }; })()`);

/** Echter Mausklick auf ein Element (rechts: Kontextmenü). */
async function clickOn(page, sel, button = 'left') {
  await page.eval(SETTLE);
  const r = await rectOf(page, sel);
  if (!r) throw new Error(`fehlt: ${sel}`);
  await page.click(Math.round(r.x), Math.round(r.y), button);
}

/** Chips über der Chatliste: Text, gewählt, Liste, gesperrt. */
const CHIPS = `[...document.querySelectorAll('#chat-filters button')].map((b) => ({ text: b.textContent.trim(), on: b.classList.contains('on'), list: b.dataset.list || null, net: b.dataset.net || null, add: b.classList.contains('chip-add'), disabled: b.disabled, title: b.title, dot: !!b.querySelector('.list-dot'), color: b.style.getPropertyValue('--list-color') }))`;
const chips = (page) => page.eval(CHIPS);
const rows = (page) => page.eval("[...document.querySelectorAll('#chat-list > .chat-row')].map((r) => r._chat)");
/** Menü am Netz-Chip „WhatsApp“ offen (Stufe 55)? */
const NET_MENU = `!!document.querySelector('.menu.filter-chip-menu[data-net="whatsapp"]:not(.leaving)')`;
/** Text des Hinweises nach „Ausblenden“ am Netz-Chip (oder null). */
const TOAST_HIDDEN = `(() => { const t = document.getElementById('toast'); return t && t.textContent.includes('ausgeblendet') ? t.textContent : null; })()`;
const lastRpc = (state, type, from = 0) => state.rpcs.slice(from).filter((r) => r.t === type).at(-1) || null;
const sideMode = (page) => page.eval('S.sideMode');

async function answerDialog(page, confirm) {
  await waitFor('Rückfrage', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .dialog')"), 3000);
  const text = await page.eval("document.querySelector('.overlay:not(.leaving) .dialog').innerText");
  await page.eval(`document.querySelectorAll('.overlay:not(.leaving) .dialog .buttons button')[${confirm ? 1 : 0}].click()`);
  await waitFor('Rückfrage zu', () => page.eval("!document.querySelector('.overlay:not(.leaving)')"), 3000);
  return text;
}

// ------------------------------------------------------------------ Ablauf

async function run(page, state, shots, reconnect) {
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 6"), 15000);
  await waitFor('Listen geladen', () => page.eval("Array.isArray(S.chatLists) && S.chatLists.length === 1 && !!document.querySelector('.list-chip')"), 8000);

  // ------------------------------------------------------------ Chips
  let c = await chips(page);
  check(
    'Chips: Alle, Ungelesen, Favoriten, Gruppen, dann die Listen, die Netze, am Ende „+“',
    JSON.stringify(c.map((x) => (x.add ? '+' : x.text))) === JSON.stringify(['Alle', 'Ungelesen1', 'Favoriten', 'Gruppen', '👪 Familie', 'WhatsApp', '+']),
    c.map((x) => (x.add ? '+' : x.text)).join(' | '),
  );
  const fam = c.find((x) => x.list === FAMILY);
  check('… die Liste in ihrer Farbe, mit Emoji ohne Punkt', fam && fam.color === '#d9508e' && !fam.dot, JSON.stringify(fam));
  const plus = c.find((x) => x.add);
  check('… „+“ heißt „Neue Liste“ und geht (ab Stufe 45)', plus && plus.title === 'Neue Liste' && !plus.disabled, JSON.stringify(plus));
  if (shots) await page.shots(shots, 'chips');

  await clickOn(page, `.list-chip[data-list="${FAMILY}"]`);
  await waitFor('Filter Familie', async () => JSON.stringify(await rows(page)) === JSON.stringify(['g1', 'aa11']), 3000).catch(() => null);
  check('Klick auf die Liste zeigt nur ihre Chats', JSON.stringify(await rows(page)) === JSON.stringify(['g1', 'aa11']), (await rows(page)).join(' '));
  c = await chips(page);
  check('… ihr Chip gewählt (mit Haken), „Alle“ nicht', c.find((x) => x.list === FAMILY).on && !c.find((x) => x.text === 'Alle').on);
  check('… gemerkt wie die übrigen Filter (localStorage chatFilter)', (await page.eval("localStorage.getItem('chatFilter')")) === `list:${FAMILY}`);
  if (shots) await page.shots(shots, 'liste-gewaehlt');
  await clickOn(page, `.list-chip[data-list="${FAMILY}"]`);
  await waitFor('wieder alle', async () => (await rows(page)).length === 6, 3000).catch(() => null);
  check('Zweiter Klick nimmt den Filter zurück', (await rows(page)).length === 6 && (await page.eval("localStorage.getItem('chatFilter')")) === 'all');

  // ------------------------------------------------------------ Neue Liste erstellen
  await clickOn(page, '#chip-new-list');
  await waitFor('Seite', async () => (await sideMode(page)) === 'listEdit' && !!(await page.eval("document.getElementById('list-name')")), 3000);
  const head = await page.eval("document.querySelector('#sidebar .side-head h2').textContent");
  check('„+“ öffnet „Neue Liste erstellen“', head === 'Neue Liste erstellen', head);
  check('… „Liste erstellen“ ist aus, solange der Name leer ist', await page.eval("document.getElementById('list-save').disabled === true && document.getElementById('list-save').textContent === 'Liste erstellen'"));
  await waitFor('Fokus im Namen', () => page.eval("document.activeElement?.id === 'list-name'"), 2000).catch(() => null);
  check('… der Fokus steht im Namen', await page.eval("document.activeElement?.id === 'list-name'"), await page.eval("document.activeElement?.id || document.activeElement?.className || document.activeElement?.tagName"));
  const sugg = await page.eval("[...document.querySelectorAll('.list-sugg')].map((b) => b.textContent.trim())");
  check('… Vorschläge ohne die schon vorhandene „Familie“', sugg.length === 7 && !sugg.includes('Familie') && sugg.includes('Später lesen') && sugg.includes('Verein'), sugg.join(', '));
  const labels = await page.eval("[...document.querySelectorAll('#list-edit > .list-label')].map((x) => x.textContent)");
  check('… Gruppen „Vorschläge“ und „Enthalten“', JSON.stringify(labels) === JSON.stringify(['Vorschläge', 'Enthalten']), labels.join(', '));
  if (shots) await page.shots(shots, 'neue-liste');
  await page.type('  ');
  check('… nur Leerzeichen: weiter aus', await page.eval("document.getElementById('list-save').disabled === true"));
  await clickOn(page, '.list-sugg[data-sugg="work"]');
  check('Vorschlag „Arbeit“ übernimmt Name und Farbe', (await page.eval("document.getElementById('list-name').value")) === 'Arbeit' && (await page.eval('S.listDraft.color')) === 'indigo');
  check('… danach ist „Liste erstellen“ an', await page.eval("document.getElementById('list-save').disabled === false"));
  await clickOn(page, '#list-color');
  check('Farbpunkt öffnet die Farbwahl mit zehn Farben (die gewählte markiert)', (await page.eval("document.querySelectorAll('.list-swatch').length")) === 10 && (await page.eval("document.querySelector('.list-swatch.on')?.dataset.color")) === 'indigo');
  await clickOn(page, '.list-swatch[data-color="teal"]');
  check('… Klick wählt Petrol', (await page.eval('S.listDraft.color')) === 'teal' && (await page.eval("document.querySelector('.list-swatch.on')?.dataset.color")) === 'teal');
  if (shots) await page.shots(shots, 'farbwahl');
  await clickOn(page, '#list-emoji');
  const panel = await waitFor('Emoji-Auswahl', () => page.eval("!!document.querySelector('.emoji-panel:not(.leaving) .ep-cell')"), 5000).catch(() => false);
  check('Emoji-Knopf öffnet die Emoji-Auswahl', panel, await page.eval("[...document.querySelectorAll('.emoji-panel')].map((p) => p.className + ':' + p.querySelectorAll('.ep-cell').length).join(' ') || 'kein Panel'"));
  if (panel) {
    const picked = await page.eval("document.querySelector('.emoji-panel:not(.leaving) .ep-cell').textContent");
    await clickOn(page, '.emoji-panel:not(.leaving) .ep-cell');
    await waitFor('Emoji gesetzt', () => page.eval('!!S.listDraft?.emoji'), 3000).catch(() => null);
    check('… Klick setzt das Emoji vor den Namen', (await page.eval('S.listDraft.emoji')) === picked && (await page.eval("document.querySelector('.list-emoji-char')?.textContent")) === picked, picked);
    await clickOn(page, '.list-emoji-clear');
    check('… „Emoji entfernen“ nimmt es wieder weg', (await page.eval('S.listDraft.emoji')) === null && !(await page.eval("document.querySelector('.list-emoji-char')")));
  }
  // Personen oder Gruppen hinzufügen
  await clickOn(page, '.list-add-chats');
  await waitFor('Auswahl', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-row')"), 3000);
  const pick = await page.eval("[...document.querySelectorAll('.dialog.pick .pick-row .pick-title')].map((x) => x.firstChild.textContent)");
  check('„Personen oder Gruppen hinzufügen“ zeigt alle Chats (auch Gruppe, Broadcast-Liste, WhatsApp)', pick.length === 6 && pick.includes('Erika Muster') && pick.includes('3 Empfänger') && pick.includes('Schweden 2026'), pick.join(', '));
  const sub = await page.eval("[...document.querySelectorAll('.dialog.pick .pick-row')].find((r) => r.textContent.includes('Erika'))?.querySelector('small')?.textContent");
  check('… mit Art darunter („über WhatsApp“)', sub === 'über WhatsApp', sub);
  if (shots) await page.shots(shots, 'chats-waehlen');
  // Je Klick zeichnet die Auswahl neu – die Zeile jedes Mal frisch suchen.
  for (const name of ['Mama', 'Erika', 'Steven']) {
    await page.eval(`[...document.querySelectorAll('.dialog.pick .pick-row')].find((r) => r.textContent.includes(${JSON.stringify(name)})).querySelector('input').click()`);
  }
  await page.eval("document.querySelector('.dialog.pick .pick-footer .send').click()");
  await waitFor('übernommen', () => page.eval("document.querySelectorAll('.list-member').length === 3"), 3000).catch(() => null);
  let members = await page.eval("[...document.querySelectorAll('.list-member')].map((r) => r.dataset.chat)");
  check('… die gewählten stehen unter „Enthalten“', JSON.stringify(members.slice().sort()) === JSON.stringify(['bb22', 'cc33', 'wa1']), members.join(' '));
  await clickOn(page, '.list-member[data-chat="cc33"] .list-member-remove');
  members = await page.eval("[...document.querySelectorAll('.list-member')].map((r) => r.dataset.chat)");
  check('… ✕ nimmt einen wieder heraus', !members.includes('cc33') && members.length === 2, members.join(' '));
  if (shots) await page.shots(shots, 'neue-liste-ausgefuellt');
  let from = state.rpcs.length;
  await clickOn(page, '#list-save');
  await waitFor('angelegt', async () => !!lastRpc(state, 'chatListSet', from) && (await sideMode(page)) === 'chats', 4000).catch(async (e) => {
    console.log('Anfragen:', JSON.stringify(state.rpcs.slice(from)), '– Seite:', await sideMode(page), '– Hinweis:', await page.eval("document.getElementById('toast')?.textContent"), '– Knopf:', await page.eval("document.getElementById('list-save')?.outerHTML"), '– Probleme:', page.problems.slice(0, 3).join(' | '));
    throw e;
  });
  const created = lastRpc(state, 'chatListSet', from);
  check('„Liste erstellen“ schickt „chatListSet“ ohne list mit Name, Farbe und Chats', !created.list && created.name === 'Arbeit' && created.color === 'teal' && created.emoji === null && JSON.stringify(created.chats.slice().sort()) === JSON.stringify(['bb22', 'wa1']), JSON.stringify(created));
  const work = state.lists.find((l) => l.name === 'Arbeit');
  await waitFor('neuer Chip', () => page.eval(`!!document.querySelector('.list-chip[data-list="${work.id}"]')`), 3000);
  c = await chips(page);
  check('… zurück in der Chatliste, die neue Liste gewählt', c.find((x) => x.list === work.id)?.on && (await page.eval("localStorage.getItem('chatFilter')")) === `list:${work.id}`);
  await waitFor('Filter Arbeit', async () => (await rows(page)).length === 2, 3000).catch(() => null);
  check('… und gefiltert', JSON.stringify((await rows(page)).slice().sort()) === JSON.stringify(['bb22', 'wa1']), (await rows(page)).join(' '));
  check('… in Petrol, nach „Familie“ und vor den Netzen und „+“', c.find((x) => x.list === work.id).color === '#0f9d93' && c.findIndex((x) => x.list === FAMILY) < c.findIndex((x) => x.list === work.id) && c.findIndex((x) => x.list === work.id) < c.findIndex((x) => x.text === 'WhatsApp'));

  // ------------------------------------------------------------ Bearbeiten
  await clickOn(page, `.list-chip[data-list="${work.id}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  const chipMenu = await page.eval("[...document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')].map((b) => b.textContent.trim())");
  check(
    'Rechtsklick auf einen Listen-Chip: „Liste bearbeiten“, „Nach links“, „Nach rechts“ (Stufe 53) und „Liste löschen“',
    JSON.stringify(chipMenu) === JSON.stringify(['Liste bearbeiten', 'Nach links', 'Nach rechts', 'Liste löschen']),
    chipMenu.join(' | '),
  );
  const offRight = await page.eval("[...document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')].map((b) => b.disabled)");
  check('… die letzte Liste: „Nach rechts“ gesperrt, „Nach links“ nicht', offRight[2] === true && offRight[1] === false, JSON.stringify(offRight));
  if (shots) await page.shots(shots, 'chip-menue');
  // ------------------------------------------------------------ Nach links / Nach rechts (Stufe 53)
  from = state.rpcs.length;
  await page.eval("document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')[1].click()");
  await waitFor('geordnet', () => !!lastRpc(state, 'chatListOrder', from), 3000);
  check('„Nach links“ schickt „chatListOrder“ mit der neuen Reihenfolge', JSON.stringify(lastRpc(state, 'chatListOrder', from)?.lists) === JSON.stringify([work.id, FAMILY]), JSON.stringify(lastRpc(state, 'chatListOrder', from)));
  await waitFor('Chips getauscht', async () => {
    const x = await chips(page);
    return x.findIndex((y) => y.list === work.id) < x.findIndex((y) => y.list === FAMILY);
  }, 3000).catch(() => null);
  c = await chips(page);
  check('… der Chip steht jetzt vor „Familie“', c.findIndex((x) => x.list === work.id) < c.findIndex((x) => x.list === FAMILY), c.map((x) => x.text).join(' | '));
  if (shots) await page.shots(shots, 'nach-links');
  await clickOn(page, `.list-chip[data-list="${work.id}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  const offLeft = await page.eval("[...document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')].map((b) => b.disabled)");
  check('… vorn: „Nach links“ gesperrt', offLeft[1] === true && offLeft[2] === false, JSON.stringify(offLeft));
  from = state.rpcs.length;
  await page.eval("document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')[2].click()");
  await waitFor('zurück geordnet', () => !!lastRpc(state, 'chatListOrder', from), 3000);
  check('„Nach rechts“ stellt die alte Reihenfolge wieder her', JSON.stringify(lastRpc(state, 'chatListOrder', from)?.lists) === JSON.stringify([FAMILY, work.id]));
  await waitFor('Chips zurück', async () => {
    const x = await chips(page);
    return x.findIndex((y) => y.list === FAMILY) < x.findIndex((y) => y.list === work.id);
  }, 3000).catch(() => null);
  await clickOn(page, `.list-chip[data-list="${work.id}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  await page.eval("document.querySelector('.menu.list-chip-menu:not(.leaving) button').click()");
  await waitFor('Bearbeiten', async () => (await sideMode(page)) === 'listEdit', 3000);
  check(
    '… öffnet „Liste bearbeiten“ mit Name, ohne Vorschläge, Knopf „Speichern“',
    (await page.eval("document.querySelector('#sidebar .side-head h2').textContent")) === 'Liste bearbeiten' &&
      (await page.eval("document.getElementById('list-name').value")) === 'Arbeit' &&
      (await page.eval("document.querySelectorAll('.list-sugg').length")) === 0 &&
      (await page.eval("document.getElementById('list-save').textContent")) === 'Speichern',
  );
  members = await page.eval("[...document.querySelectorAll('.list-member')].map((r) => r.dataset.chat)");
  check('… mit ihren Chats', JSON.stringify(members.slice().sort()) === JSON.stringify(['bb22', 'wa1']), members.join(' '));
  if (shots) await page.shots(shots, 'liste-bearbeiten');
  await page.eval("document.getElementById('list-name').select()");
  await page.type('Büro');
  from = state.rpcs.length;
  await page.key('Enter', 'Enter', 13);
  await waitFor('gespeichert', async () => !!lastRpc(state, 'chatListSet', from) && (await sideMode(page)) === 'chats', 4000);
  const saved = lastRpc(state, 'chatListSet', from);
  check('Eingabetaste speichert: „chatListSet“ mit list und neuem Namen', saved.list === work.id && saved.name === 'Büro', JSON.stringify(saved));
  await waitFor('Chip umbenannt', async () => (await chips(page)).some((x) => x.list === work.id && x.text === 'Büro'), 3000).catch(() => null);
  check('… der Chip heißt jetzt „Büro“ (und bleibt gewählt)', (await chips(page)).some((x) => x.list === work.id && x.text === 'Büro' && x.on));

  // ------------------------------------------------------------ Löschen
  await clickOn(page, `.list-chip[data-list="${work.id}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  await page.eval("document.querySelector('.menu.list-chip-menu:not(.leaving) button.danger').click()");
  from = state.rpcs.length;
  let text = await answerDialog(page, false);
  check('„Liste löschen“ fragt nach („„Büro“ löschen?“) – Abbrechen schickt nichts', /„Büro“ löschen\?/.test(text) && !lastRpc(state, 'chatListDelete', from), text.split('\n')[0]);
  await clickOn(page, `.list-chip[data-list="${work.id}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  await page.eval("document.querySelector('.menu.list-chip-menu:not(.leaving) button.danger').click()");
  text = await answerDialog(page, true);
  await waitFor('gelöscht', async () => !(await chips(page)).some((x) => x.list === work.id), 3000).catch(() => null);
  check('… Bestätigen schickt „chatListDelete“, der Chip geht', lastRpc(state, 'chatListDelete', from)?.list === work.id && !(await chips(page)).some((x) => x.list === work.id));
  c = await chips(page);
  check('… der Filter fällt auf „Alle“ zurück', c.find((x) => x.text === 'Alle').on && (await rows(page)).length === 6);

  // Anderswo gelöscht (anderes Handy): gemerkter Filter fällt ebenso zurück.
  await clickOn(page, `.list-chip[data-list="${FAMILY}"]`);
  await waitFor('Familie', async () => (await rows(page)).length === 2, 3000).catch(() => null);
  const keepFamily = { ...state.lists.find((l) => l.id === FAMILY) };
  state.deleteElsewhere(FAMILY);
  await waitFor('anderswo gelöscht', async () => !(await chips(page)).some((x) => x.list === FAMILY), 3000).catch(() => null);
  c = await chips(page);
  check('Anderswo gelöscht: Chip weg, „Alle“ gewählt, alle Chats', !c.some((x) => x.list === FAMILY) && c.find((x) => x.text === 'Alle').on && (await rows(page)).length === 6);
  // Wieder da (für das Menü unten).
  state.lists.push(keepFamily);
  for (const ch of state.chats) if (ch.id === 'g1') ch.lists = [FAMILY];
  state.push?.({ t: 'event', e: 'chatLists', lists: state.listsJson() });
  state.push?.({ t: 'event', e: 'chats', chats: state.sorted() });
  await waitFor('Familie wieder da', () => page.eval(`!!document.querySelector('.list-chip[data-list="${FAMILY}"]')`), 3000);
  await waitFor('Familie gewählt', async () => (await rows(page)).length === 1, 3000).catch(() => null);
  check('Kommt die gemerkte Liste wieder (etwa nach einem älteren Handy), gilt sie wieder', (await chips(page)).find((x) => x.list === FAMILY)?.on && JSON.stringify(await rows(page)) === JSON.stringify(['g1']));
  await clickOn(page, '#chat-filters button.chip:first-child');
  await waitFor('alle', async () => (await rows(page)).length === 6, 3000);

  // ------------------------------------------------------------ Menü zum Chat: „Zu Liste hinzufügen“
  await page.eval('closeFloating()');
  await clickOn(page, '#chat-list .chat-row[data-chat="bb22"]', 'right');
  await waitFor('Menü', () => page.eval("!!document.querySelector('.menu.chat-list-menu:not(.leaving)')"), 3000);
  const actions = await page.eval("[...document.querySelectorAll('.menu.chat-list-menu:not(.leaving) button')].map((b) => b.dataset.action)");
  check('Menü zum Chat: „Zu Liste hinzufügen“ nach dem Favoriten', actions[actions.indexOf('favorite') + 1] === 'addToList', actions.join(' '));
  await page.eval("document.querySelector('.menu.chat-list-menu:not(.leaving) button[data-action=\"addToList\"]').click()");
  await waitFor('Listen-Menü', () => page.eval("!!document.querySelector('.menu.add-to-list-menu:not(.leaving)')"), 3000);
  let boxes = await page.eval("[...document.querySelectorAll('.menu.add-to-list-menu:not(.leaving) button[role=\"menuitemcheckbox\"]')].map((b) => [b.textContent.trim(), b.getAttribute('aria-checked')])");
  check('… zeigt die Listen mit Häkchen (Mama in keiner) und „Neue Liste“', JSON.stringify(boxes) === JSON.stringify([['👪 Familie', 'false']]) && (await page.eval("!!document.querySelector('.menu.add-to-list-menu button[data-action=\"newList\"]')")), JSON.stringify(boxes));
  if (shots) await page.shots(shots, 'zu-liste-hinzufuegen');
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.add-to-list-menu:not(.leaving) button[data-list="${FAMILY}"]').click()`);
  await waitFor('aufgenommen', () => !!lastRpc(state, 'chatListAdd', from), 3000);
  const add = lastRpc(state, 'chatListAdd', from);
  check('… Klick nimmt den Chat auf („chatListAdd“ on), das Menü bleibt offen mit Häkchen', add.list === FAMILY && add.chat === 'bb22' && add.on === true && (await page.eval(`document.querySelector('.menu.add-to-list-menu:not(.leaving) button[data-list="${FAMILY}"]')?.getAttribute('aria-checked')`)) === 'true', JSON.stringify(add));
  await waitFor('Mama in Familie', () => page.eval(`(S.chats.find((c) => c.id === 'bb22').lists || []).includes(${JSON.stringify(FAMILY)})`), 3000).catch(() => null);
  check('… der Chat steht danach in der Liste', await page.eval(`(S.chats.find((c) => c.id === 'bb22').lists || []).includes(${JSON.stringify(FAMILY)})`));
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.add-to-list-menu:not(.leaving) button[data-list="${FAMILY}"]').click()`);
  await waitFor('herausgenommen', () => !!lastRpc(state, 'chatListAdd', from), 3000);
  check('… zweiter Klick nimmt ihn heraus (on: false)', lastRpc(state, 'chatListAdd', from).on === false);
  await page.eval("document.querySelector('.menu.add-to-list-menu:not(.leaving) button[data-action=\"newList\"]').click()");
  await waitFor('neue Liste mit Mama', async () => (await sideMode(page)) === 'listEdit', 3000);
  members = await page.eval("[...document.querySelectorAll('.list-member')].map((r) => r.dataset.chat)");
  check('„Neue Liste“ aus dem Menü: die Seite mit dem Chat unter „Enthalten“', JSON.stringify(members) === JSON.stringify(['bb22']), members.join(' '));
  await page.key('Escape', 'Escape', 27);
  await waitFor('zurück', async () => (await sideMode(page)) === 'chats', 3000).catch(() => null);
  check('… Escape schließt die Seite ohne Speichern', (await sideMode(page)) === 'chats' && state.lists.length === 1);

  // ------------------------------------------------------------ Archiv: „Zu Liste hinzufügen“
  state.chats.find((x) => x.id === 'cc33').archived = true;
  state.push?.({ t: 'event', e: 'chats', chats: state.sorted() });
  await waitFor('archiviert', () => page.eval("!!document.querySelector('.archived-entry') && !document.querySelector('#chat-list .chat-row[data-chat=\"cc33\"]')"), 3000);
  await page.eval('openArchive()');
  await waitFor('Archiv', () => page.eval("S.sideMode === 'archived' && !!document.querySelector('#chat-list .chat-row[data-chat=\"cc33\"]')"), 3000);
  await clickOn(page, '#chat-list .chat-row[data-chat="cc33"]', 'right');
  await waitFor('Menü im Archiv', () => page.eval("!!document.querySelector('.menu.chat-list-menu:not(.leaving)')"), 3000);
  const archActions = await page.eval("[...document.querySelectorAll('.menu.chat-list-menu:not(.leaving) button')].map((b) => b.dataset.action)");
  check('Archiv: Menü zum Chat mit „Zu Liste hinzufügen“', archActions.includes('addToList') && archActions.includes('unarchiveChat'), archActions.join(' '));
  await page.eval("document.querySelector('.menu.chat-list-menu:not(.leaving) button[data-action=\"addToList\"]').click()");
  await waitFor('Listen-Menü im Archiv', () => page.eval("!!document.querySelector('.menu.add-to-list-menu:not(.leaving)')"), 3000);
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.add-to-list-menu:not(.leaving) button[data-list="${FAMILY}"]').click()`);
  await waitFor('im Archiv aufgenommen', () => !!lastRpc(state, 'chatListAdd', from), 3000);
  check('… nimmt den archivierten Chat in die Liste auf („chatListAdd“)', lastRpc(state, 'chatListAdd', from)?.chat === 'cc33' && lastRpc(state, 'chatListAdd', from)?.on === true);
  if (shots) await page.shots(shots, 'archiv-zu-liste');
  await page.eval('closeFloating(); leaveArchive()');
  state.chats.find((x) => x.id === 'cc33').archived = false;
  for (const ch of state.chats) if (ch.id === 'cc33') delete ch.lists;
  state.push?.({ t: 'event', e: 'chats', chats: state.sorted() });
  await waitFor('wieder da', async () => (await rows(page)).length === 6, 3000).catch(() => null);

  // ------------------------------------------------------------ Stufe 53: eingebaute ohne Menü, nichts von Stufe 54
  await page.eval('closeFloating()');
  await clickOn(page, '#chat-filters .chip[data-filter="unread"]', 'right');
  await sleep(300);
  check('Stufe 53: Rechtsklick auf „Ungelesen“ öffnet kein Menü', !(await page.eval("!!document.querySelector('.menu.filter-chip-menu:not(.leaving)')")));
  check('… keine Anfrage der Stufe 54 ans Handy der Stufe 53', !state.rpcs.some((r) => /^chatFilter/.test(r.t)), state.rpcs.filter((r) => /^chatFilter/.test(r.t)).map((r) => r.t).join(' '));

  // ------------------------------------------------------------ Stufe 54: alle Chips sortierbar wie bei WhatsApp
  await reconnect(54);
  await waitFor('verbunden (Stufe 54)', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 54'), 15000);
  await waitFor('Reihenfolge vom Handy', () => page.eval('Array.isArray(S.chatFilters?.order)'), 8000);
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 6"), 8000);
  const texts = async () => (await chips(page)).map((x) => (x.add ? '+' : x.text));
  check('Stufe 54: Chips in der Reihenfolge vom Handy (zunächst wie bisher)', JSON.stringify(await texts()) === JSON.stringify(['Alle', 'Ungelesen1', 'Favoriten', 'Gruppen', '👪 Familie', 'WhatsApp', '+']), (await texts()).join(' | '));
  // Die einzige eigene Liste vor „Ungelesen“ – der Fall vom Testhandy.
  await clickOn(page, `.list-chip[data-list="${FAMILY}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  let menuState = await page.eval("[...document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')].map((b) => [b.textContent.trim(), b.disabled])");
  check(
    '… auch mit nur einer Liste: „Nach links“ (an), „Nach rechts“ (aus – sie steht hinten)',
    JSON.stringify(menuState) === JSON.stringify([['Liste bearbeiten', false], ['Nach links', false], ['Nach rechts', true], ['Liste löschen', false]]),
    JSON.stringify(menuState),
  );
  from = state.rpcs.length;
  await page.eval("document.querySelector('.menu.list-chip-menu:not(.leaving) button[data-action=\"left\"]').click()");
  for (let i = 0; i < 2; i++) {
    await waitFor(
      'Chip-Menü',
      async () => {
        await clickOn(page, `.list-chip[data-list="${FAMILY}"]`, 'right');
        return page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving) button[data-action=\"left\"]:not([disabled])')");
      },
      3000,
    );
    await page.eval("document.querySelector('.menu.list-chip-menu:not(.leaving) button[data-action=\"left\"]').click()");
  }
  await waitFor('vor Ungelesen', async () => (await texts())[1] === '👪 Familie', 3000).catch(() => null);
  const ordered = lastRpc(state, 'chatFilterOrder', from);
  check('„Nach links“ schickt „chatFilterOrder“ mit allen Schlüsseln (eingebaute und Liste)', JSON.stringify(ordered?.order) === JSON.stringify([FAMILY, '@unread', '@favorites', '@groups']), JSON.stringify(ordered));
  check('… „Familie“ steht jetzt vor „Ungelesen“, „Alle“ bleibt vorn', JSON.stringify(await texts()) === JSON.stringify(['Alle', '👪 Familie', 'Ungelesen1', 'Favoriten', 'Gruppen', 'WhatsApp', '+']), (await texts()).join(' | '));
  check('… keine „chatListOrder“ mehr (das Handy ordnet alle gemeinsam)', !lastRpc(state, 'chatListOrder', from));
  if (shots) await page.shots(shots, 'chips-geordnet');
  await clickOn(page, `.list-chip[data-list="${FAMILY}"]`, 'right');
  await waitFor('Chip-Menü', () => page.eval("!!document.querySelector('.menu.list-chip-menu:not(.leaving)')"), 3000);
  menuState = await page.eval("[...document.querySelectorAll('.menu.list-chip-menu:not(.leaving) button')].map((b) => b.disabled)");
  check('… vorn: „Nach links“ gesperrt (vor „Alle“ geht nichts)', menuState[1] === true && menuState[2] === false, JSON.stringify(menuState));
  await page.key('Escape', 'Escape', 27);

  // Eingebaute: Menü mit nach links/rechts und „Ausblenden“.
  await clickOn(page, '#chat-filters .chip[data-filter="groups"]');
  await waitFor('Gruppen gewählt', async () => JSON.stringify(await rows(page)) === JSON.stringify(['g1']), 3000).catch(() => null);
  await clickOn(page, '#chat-filters .chip[data-filter="groups"]', 'right');
  await waitFor('Filter-Menü', () => page.eval("!!document.querySelector('.menu.filter-chip-menu:not(.leaving)')"), 3000);
  menuState = await page.eval("[...document.querySelectorAll('.menu.filter-chip-menu:not(.leaving) button')].map((b) => [b.textContent.trim(), b.disabled])");
  check(
    'Rechtsklick auf „Gruppen“: „Nach links“, „Nach rechts“ (aus – hinten), „Ausblenden“',
    JSON.stringify(menuState) === JSON.stringify([['Nach links', false], ['Nach rechts', true], ['Ausblenden', false]]),
    JSON.stringify(menuState),
  );
  if (shots) await page.shots(shots, 'filter-menue');
  from = state.rpcs.length;
  await page.eval("document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action=\"hide\"]').click()");
  await waitFor('ausgeblendet', () => !!lastRpc(state, 'chatFilterHide', from), 3000);
  const hid = lastRpc(state, 'chatFilterHide', from);
  check('„Ausblenden“ schickt „chatFilterHide“ {filter: @groups, hidden: true}', hid?.filter === '@groups' && hid?.hidden === true, JSON.stringify(hid));
  await waitFor('Chip weg', async () => !(await texts()).includes('Gruppen'), 3000).catch(() => null);
  c = await chips(page);
  check('… kein Chip „Gruppen“ mehr, der gewählte Filter fällt auf „Alle“ zurück', !c.some((x) => x.text === 'Gruppen') && c.find((x) => x.text === 'Alle').on && (await rows(page)).length === 6, (await texts()).join(' | '));
  check('… gemerkt bleibt „Gruppen“ (kommt er wieder, gilt er wieder)', (await page.eval("localStorage.getItem('chatFilter')")) === 'groups');
  await clickOn(page, '#chat-filters .chip[data-filter="unread"]', 'right');
  await waitFor('Filter-Menü', () => page.eval("!!document.querySelector('.menu.filter-chip-menu:not(.leaving)')"), 3000);
  const unreadMenu = await page.eval("[...document.querySelectorAll('.menu.filter-chip-menu:not(.leaving) button')].map((b) => b.textContent.trim())");
  check('Menü an „Ungelesen“: dazu „„Gruppen“ einblenden“', JSON.stringify(unreadMenu) === JSON.stringify(['Nach links', 'Nach rechts', 'Ausblenden', '„Gruppen“ einblenden']), unreadMenu.join(' | '));
  await page.key('Escape', 'Escape', 27);
  await clickOn(page, '#chat-filters .chip[data-filter="all"]', 'right');
  await waitFor('Menü an „Alle“', () => page.eval("!!document.querySelector('.menu.filter-chip-menu[data-filter=\"all\"]:not(.leaving)')"), 3000);
  const allMenu = await page.eval("[...document.querySelectorAll('.menu.filter-chip-menu:not(.leaving) button')].map((b) => b.textContent.trim())");
  check('Rechtsklick auf „Alle“: nur „„Gruppen“ einblenden“', JSON.stringify(allMenu) === JSON.stringify(['„Gruppen“ einblenden']), allMenu.join(' | '));
  if (shots) await page.shots(shots, 'alle-menue');
  from = state.rpcs.length;
  await page.eval("document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action=\"show:@groups\"]').click()");
  await waitFor('eingeblendet', () => !!lastRpc(state, 'chatFilterHide', from), 3000);
  const shown = lastRpc(state, 'chatFilterHide', from);
  check('… schickt „chatFilterHide“ {hidden: false}', shown?.filter === '@groups' && shown?.hidden === false, JSON.stringify(shown));
  await waitFor('Chip wieder da', async () => (await texts()).includes('Gruppen'), 3000).catch(() => null);
  c = await chips(page);
  check(
    '… „Gruppen“ wieder an seinem Platz und – weil gemerkt – wieder gewählt',
    JSON.stringify(c.map((x) => (x.add ? '+' : x.text))) === JSON.stringify(['Alle', '👪 Familie', 'Ungelesen1', 'Favoriten', 'Gruppen', 'WhatsApp', '+']) && c.find((x) => x.text === 'Gruppen')?.on,
    (await texts()).join(' | '),
  );
  await clickOn(page, '#chat-filters .chip[data-filter="all"]');
  await waitFor('alle', async () => (await rows(page)).length === 6, 3000);
  // Anderswo (anderes Handy) ausgeblendet: kommt mit dem Ereignis.
  state.hidden = ['@favorites'];
  state.push?.(state.listsEvent());
  await waitFor('Favoriten weg', async () => !(await texts()).includes('Favoriten'), 3000).catch(() => null);
  check('Anderswo ausgeblendet („chatLists“ mit filters): der Chip geht', !(await texts()).includes('Favoriten'), (await texts()).join(' | '));
  state.hidden = [];
  state.push?.(state.listsEvent());
  await waitFor('Favoriten wieder', async () => (await texts()).includes('Favoriten'), 3000).catch(() => null);
  // Netz-Chips gehören bei Handy-Stufe 54 nicht dazu: fest hinten, ohne Menü.
  await page.eval('closeFloating()');
  await clickOn(page, '#chat-filters .chip[data-net="whatsapp"]', 'right');
  await sleep(300);
  check('Stufe 54: WhatsApp fest hinten, Rechtsklick auf den Netz-Chip öffnet kein Menü', !(await page.eval("!!document.querySelector('.menu.filter-chip-menu:not(.leaving)')")));
  check('… keine Netz-Schlüssel ans Handy der Stufe 54', !state.rpcs.some((r) => JSON.stringify(r).includes('@net:')));

  // ------------------------------------------------------------ Stufe 55: Netz-Chips ordnen und ausblenden
  await reconnect(55);
  await waitFor('verbunden (Stufe 55)', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 55'), 15000);
  await waitFor('Reihenfolge mit Netzen', () => page.eval("Array.isArray(S.chatFilters?.order) && S.chatFilters.order.includes('@net:whatsapp')"), 8000);
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 6"), 8000);
  check('Stufe 55: WhatsApp ohne Platz vom Handy wie bisher hinten', JSON.stringify(await texts()) === JSON.stringify(['Alle', '👪 Familie', 'Ungelesen1', 'Favoriten', 'Gruppen', 'WhatsApp', '+']), (await texts()).join(' | '));
  await clickOn(page, '#chat-filters .chip[data-net="whatsapp"]', 'right');
  await waitFor('Netz-Menü', () => page.eval(NET_MENU), 3000);
  menuState = await page.eval("[...document.querySelectorAll('.menu.filter-chip-menu:not(.leaving) button')].map((b) => [b.textContent.trim(), b.disabled])");
  check(
    'Rechtsklick auf „WhatsApp“: „Nach links“, „Nach rechts“ (aus – hinten), „Ausblenden“',
    JSON.stringify(menuState) === JSON.stringify([['Nach links', false], ['Nach rechts', true], ['Ausblenden', false]]),
    JSON.stringify(menuState),
  );
  if (shots) await page.shots(shots, 'netz-menue');
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action="left"]').click()`);
  await waitFor('WhatsApp vor Gruppen', async () => (await texts()).indexOf('WhatsApp') === 4, 3000).catch(() => null);
  await waitFor(
    'Netz-Menü',
    async () => {
      await clickOn(page, '#chat-filters .chip[data-net="whatsapp"]', 'right');
      return page.eval(`!!document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action="left"]:not([disabled])')`);
    },
    3000,
  );
  await page.eval(`document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action="left"]').click()`);
  await waitFor('WhatsApp vor Favoriten', async () => (await texts()).indexOf('WhatsApp') === 3, 3000).catch(() => null);
  const netOrdered = lastRpc(state, 'chatFilterOrder', from);
  check(
    '„Nach links“ am Netz-Chip schickt „chatFilterOrder“ mit dem Netz-Schlüssel',
    JSON.stringify(netOrdered?.order) === JSON.stringify([FAMILY, '@unread', '@net:whatsapp', '@favorites', '@groups']),
    JSON.stringify(netOrdered),
  );
  check('… WhatsApp steht jetzt zwischen „Ungelesen“ und „Favoriten“, „+“ bleibt hinten', JSON.stringify(await texts()) === JSON.stringify(['Alle', '👪 Familie', 'Ungelesen1', 'WhatsApp', 'Favoriten', 'Gruppen', '+']), (await texts()).join(' | '));
  if (shots) await page.shots(shots, 'chips-netz-geordnet');
  // Gewählt und ausgeblendet: „Alle“ gilt, die WhatsApp-Chats bleiben darin.
  await page.eval('closeFloating()');
  await clickOn(page, '#chat-filters .chip[data-net="whatsapp"]');
  await waitFor('WhatsApp gewählt', async () => JSON.stringify(await rows(page)) === JSON.stringify(['wa1']), 3000).catch(() => null);
  check('WhatsApp gewählt: nur die WhatsApp-Chats', JSON.stringify(await rows(page)) === JSON.stringify(['wa1']), JSON.stringify(await rows(page)));
  await clickOn(page, '#chat-filters .chip[data-net="whatsapp"]', 'right');
  await waitFor('Netz-Menü', () => page.eval(NET_MENU), 3000);
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action="hide"]').click()`);
  await waitFor('Netz ausgeblendet', () => !!lastRpc(state, 'chatFilterHide', from), 3000);
  const netHid = lastRpc(state, 'chatFilterHide', from);
  check('„Ausblenden“ am Netz-Chip schickt „chatFilterHide“ {filter: @net:whatsapp, hidden: true}', netHid?.filter === '@net:whatsapp' && netHid?.hidden === true, JSON.stringify(netHid));
  await waitFor('Netz-Chip weg', async () => !(await texts()).includes('WhatsApp'), 3000).catch(() => null);
  await waitFor('alle Chats', async () => (await rows(page)).length === 6, 3000).catch(() => null);
  c = await chips(page);
  const allRows = await rows(page);
  check(
    '… kein Chip „WhatsApp“, „Alle“ gilt und zeigt die WhatsApp-Chats weiterhin',
    !c.some((x) => x.net) && c.find((x) => x.text === 'Alle').on && allRows.length === 6 && allRows.includes('wa1'),
    `${(await texts()).join(' | ')} – ${allRows.join(' ')}`,
  );
  const toastText = await waitFor('Hinweis', () => page.eval(TOAST_HIDDEN), 3000).catch(() => '');
  check('… Hinweis: die Chats bleiben unter „Alle“, mit „Rückgängig“', /bleiben unter „Alle“/.test(toastText) && /Rückgängig/.test(toastText), toastText);
  check('… gemerkt bleibt WhatsApp', (await page.eval("localStorage.getItem('chatNetFilter')")) === 'whatsapp');
  if (shots) await page.shots(shots, 'netz-ausgeblendet');
  await clickOn(page, '#chat-filters .chip[data-filter="all"]', 'right');
  await waitFor('Menü an „Alle“', () => page.eval(`!!document.querySelector('.menu.filter-chip-menu[data-filter="all"]:not(.leaving)')`), 3000);
  const allNetMenu = await page.eval("[...document.querySelectorAll('.menu.filter-chip-menu:not(.leaving) button')].map((b) => b.textContent.trim())");
  check('Rechtsklick auf „Alle“: „„WhatsApp“ einblenden“', JSON.stringify(allNetMenu) === JSON.stringify(['„WhatsApp“ einblenden']), allNetMenu.join(' | '));
  from = state.rpcs.length;
  await page.eval(`document.querySelector('.menu.filter-chip-menu:not(.leaving) button[data-action="show:@net:whatsapp"]').click()`);
  await waitFor('Netz eingeblendet', () => !!lastRpc(state, 'chatFilterHide', from), 3000);
  const netShown = lastRpc(state, 'chatFilterHide', from);
  check('… schickt „chatFilterHide“ {filter: @net:whatsapp, hidden: false}', netShown?.filter === '@net:whatsapp' && netShown?.hidden === false, JSON.stringify(netShown));
  await waitFor('Netz-Chip wieder da', async () => (await texts()).includes('WhatsApp'), 3000).catch(() => null);
  c = await chips(page);
  check(
    '… WhatsApp wieder an seinem Platz und – weil gemerkt – wieder gewählt',
    JSON.stringify(c.map((x) => (x.add ? '+' : x.text))) === JSON.stringify(['Alle', '👪 Familie', 'Ungelesen1', 'WhatsApp', 'Favoriten', 'Gruppen', '+']) && c.find((x) => x.net === 'whatsapp')?.on,
    (await texts()).join(' | '),
  );
  await clickOn(page, '#chat-filters .chip[data-filter="all"]');
  await waitFor('alle', async () => (await rows(page)).length === 6, 3000);

  // ------------------------------------------------------------ Älteres Handy (Stufe 44)
  await page.eval(`localStorage.setItem('chatFilter', 'list:${FAMILY}'); S.filter = 'list:${FAMILY}'; renderChatList();`);
  await reconnect(44);
  await waitFor('verbunden (Stufe 44)', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 44'), 15000);
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 6"), 8000);
  c = await chips(page);
  check('Älteres Handy (Stufe 44): keine Listen-Chips, alle Chats trotz gemerkter Liste', !c.some((x) => x.list) && c.find((x) => x.text === 'Alle').on && (await rows(page)).length === 6, c.map((x) => x.text).join(' | '));
  const oldPlus = c.find((x) => x.add);
  check('… „+“ gesperrt mit Hinweis', oldPlus?.disabled && /aktualisieren/.test(oldPlus.title), oldPlus?.title);
  if (shots) await page.shots(shots, 'aeltere-app');
  await clickOn(page, '#chat-list .chat-row[data-chat="bb22"]', 'right');
  await waitFor('Menü', () => page.eval("!!document.querySelector('.menu.chat-list-menu:not(.leaving)')"), 3000);
  const oldActions = await page.eval("[...document.querySelectorAll('.menu.chat-list-menu:not(.leaving) button')].map((b) => b.dataset.action)");
  check('… kein „Zu Liste hinzufügen“ im Menü zum Chat', !oldActions.includes('addToList'), oldActions.join(' '));
  check('… keine Anfrage der Stufe 45 ans ältere Handy', !state.rpcs.slice(state.oldFrom).some((r) => /^chatList/.test(r.t)));
  await page.key('Escape', 'Escape', 27);

  const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
  check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-lists-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47951));
  const debugPort = Number(arg('debug-port', 9951));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  child.stderr.pipe(log);
  const exited = new Promise((resolve) => child.once('exit', resolve));
  const pairing = new Promise((resolve, reject) => {
    let text = '';
    child.stdout.on('data', (d) => {
      log.write(d);
      text += d;
      const m = /PAIRING (\S+)/.exec(text);
      if (m) resolve(m[1]);
    });
    child.once('exit', (code) => reject(new Error(`Electron beendet (${code})`)));
  });
  let page = null;
  let phone = null;
  try {
    const link = parsePairing(await pairing);
    const identity = KeyPair.generate();
    const { state, handler } = simPhone();
    const connect = async (secret, api) => {
      state.api = api;
      phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api, appVersion: `0.1.sim${api}` } });
      state.push = (m) => phone.send(m);
      // Wie DesktopBridge: Chatliste beim Verbinden, Listen nur an Computer ab Stufe 45 – vom Handy ab Stufe 45 (ab 54 mit filters).
      phone.send({ t: 'event', e: 'chats', chats: state.sorted() });
      if (api >= 45) phone.send(state.listsEvent());
    };
    await connect(link.secret, 53);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.scheme(false);
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 53'), 15000);
    await run(page, state, shots, async (api) => {
      phone.close();
      await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
      // Ein älteres Handy kennt keine Listen: Chats ohne lists.
      if (api < 45) for (const ch of state.chats) delete ch.lists;
      state.oldFrom = state.rpcs.length;
      await connect(null, api);
    });
  } finally {
    phone?.close();
    page?.close();
    child.kill('SIGTERM');
    const done = await Promise.race([exited.then(() => true), sleep(5000).then(() => false)]);
    if (!done) child.kill('SIGKILL');
    log.end();
    if (!process.argv.includes('--keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  return failed.length ? 1 : 0;
}

main().then(
  (code) => process.exit(code),
  (e) => {
    console.error('Abbruch:', e.message);
    process.exit(2);
  },
);
