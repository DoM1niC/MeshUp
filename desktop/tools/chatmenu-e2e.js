'use strict';

/**
 * Ende-zu-Ende-Test des Menüs zum Chat in der Chatliste (src/renderer/chatmenu.js): Startet MeshUp unsichtbar, koppelt ein
 * simuliertes Handy (Stufe 14, merkt sich den Stand der Chats und schickt nach jeder Änderung die Chatliste wie
 * DesktopApi.kt) und prüft über das DevTools-Protokoll:
 *
 *  - Rechtsklick öffnet das Menü an der Maus, der Pfeil ⌄ erscheint beim Überfahren und öffnet es darunter (zweiter
 *    Klick schließt), Kontextmenü-Taste bzw. Umschalt+F10 öffnen es mit Fokus, Pfeiltasten wählen,
 *  - Escape und Klick daneben schließen (ein schließendes Menü trägt .leaving), der Chat öffnet dabei nicht,
 *  - die Einträge je Art Chat (Einzelchat, Gruppe, verlassene Gruppe, Broadcast-Liste, Einzelchat und Gruppe über WhatsApp),
 *  - jede Aktion schickt die richtige Anfrage ans Handy und die Zeile zieht nach – dasselbe Element, beim Anheften gleiten
 *    die Zeilen (FLIP); Rückfragen bei Blockieren, Verlassen, Leeren und Löschen (Abbrechen schickt nichts); Löschen des
 *    offenen Chats schließt das Gespräch; „Als ungelesen“ am offenen Chat schließt ihn,
 *  - ein Handy mit Stufe 13: „Als ungelesen markieren“ und „Archivieren“ ausgegraut mit Hinweis, „Als gelesen“ über „read“.
 *
 * Mit --shots legt er Bildschirmfotos ab (hell und dunkel: Einzelchat, Gruppe, WhatsApp-Chat, Pfeil, ältere App).
 *
 *   node tools/chatmenu-e2e.js --dir <absoluter Datenordner> [--port 47310] [--debug-port 9310] [--shots <Ordner>] [--keep]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in panel-e2e.js), dazu Maus und Tasten. */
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

  /** Taste; modifiers wie im Protokoll (8 = Umschalt). */
  async key(key, code, keyCode, modifiers = 0) {
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, modifiers });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode, modifiers });
  }

  async scheme(dark) {
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(250);
  }

  async shot(dir, name) {
    if (!dir) return;
    // Erst, wenn das Menü fertig eingeblendet ist.
    await this.eval(SETTLE);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

// ------------------------------------------------------------------ simuliertes Handy

const WA = { network: 'whatsapp', netLabel: 'WhatsApp', peerKey: null };

/**
 * Handy, das sich den Stand der Chats merkt wie DesktopApi.kt: chatSet, chatUnread, netArchive, read, clearChat,
 * deleteChat, block, group (verlassen), broadcast (löschen). Nach jeder Änderung kommt die Chatliste als Ereignis (kurz
 * verzögert wie der Abgleich der App). Jede Anfrage landet in rpcs.
 */
function simPhone() {
  const now = Date.now();
  const demo = demoHandler();
  const base = { lastKind: 0, lastOutgoing: false, lastStatus: 3, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false, blocked: false, active: true, group: false, broadcast: false, avatarId: null };
  const chat = (id, title, minutesAgo, o = {}) => ({ ...base, id, title, lastText: `Hallo von ${title}`, lastId: `${id}-last`, lastTime: now - minutesAgo * MIN, ...o });
  const state = {
    rpcs: [],
    push: null,
    chats: [
      chat('g1', 'Schweden 2026', 3, { group: true, pinned: true, unread: 2, admin: true, lastText: 'Tom: 😅' }),
      chat('aa11', 'Lucas Brandt', 42, { peerKey: 'a1'.repeat(32), favorite: true, online: true, status: 'online' }),
      chat('wa1', 'Erika Muster', 50, { ...WA, netKind: 'dm', netArchived: false }),
      chat('bl11', '3 Empfänger', 60, { broadcast: true, status: 'Lucas Brandt, Mama, Steven Burghardt', lastOutgoing: true }),
      chat('wag', 'Familie (WhatsApp)', 120, { ...WA, group: true, netKind: 'group', netArchived: true, unread: 1 }),
      chat('bb22', 'Mama', 26 * 60, { peerKey: 'b2'.repeat(32) }),
      chat('cc33', 'Steven Burghardt', 3 * 24 * 60, { peerKey: 'c3'.repeat(32), muted: true }),
      chat('g2', 'Alte Clique', 5 * 24 * 60, { group: true, active: false }),
      chat('dd44', 'Tom Kälkert', 6 * 24 * 60, { peerKey: 'd4'.repeat(32) }),
    ],
  };
  // Wie die App: angeheftete zuerst, sonst nach der letzten Nachricht.
  const sorted = () => [...state.chats].sort((a, b) => (b.pinned - a.pinned) || (b.lastTime - a.lastTime));
  const find = (id) => {
    const c = state.chats.find((x) => x.id === id);
    if (!c) throw new Error('Chat nicht gefunden');
    return c;
  };
  const changed = () => setTimeout(() => state.push?.(sorted()), 120);
  const notAllowed = () => Object.assign(new Error('Bei diesem Chat nicht möglich'), { code: 'CHAT_NOT_ALLOWED' });
  const handler = async (req) => {
    if (!['avatar', 'typing'].includes(req.t)) state.rpcs.push(req);
    switch (req.t) {
      case 'chats':
        return { chats: sorted() };
      case 'chatSet': {
        const c = find(req.chat);
        for (const k of ['muted', 'pinned', 'favorite']) if (typeof req[k] === 'boolean') c[k] = req[k];
        changed();
        return {};
      }
      case 'chatUnread': {
        const c = find(req.chat);
        if (c.broadcast) throw notAllowed();
        c.unread = req.unread === false ? 0 : Math.max(1, c.unread);
        changed();
        return {};
      }
      case 'netArchive': {
        const c = find(req.chat);
        if (!c.network) throw notAllowed();
        c.netArchived = req.archived !== false;
        changed();
        return {};
      }
      case 'read':
        find(req.chat).unread = 0;
        changed();
        return {};
      case 'clearChat':
        Object.assign(find(req.chat), { lastText: null, lastKind: null, lastId: null, lastTime: 0, unread: 0 });
        changed();
        return {};
      case 'deleteChat':
        find(req.chat);
        state.chats = state.chats.filter((c) => c.id !== req.chat);
        changed();
        return {};
      case 'broadcast':
        if (req.action === 'delete') {
          state.chats = state.chats.filter((c) => c.id !== req.chat);
          changed();
        }
        return {};
      case 'block': {
        const c = state.chats.find((x) => x.peerKey === req.key);
        if (!c) throw new Error('Kontakt fehlt');
        c.blocked = req.blocked === true;
        changed();
        return {};
      }
      case 'group':
        if (req.action === 'leave') {
          find(req.chat).active = false;
          changed();
        }
        return {};
      case 'open':
        return { chat: req.chat, messages: req.chat === 'g1' || req.chat === 'aa11' ? (await demo(req)).messages : [] };
      case 'chatInfo': {
        const c = find(req.chat);
        if (c.network) return { group: !!c.group, network: c.network, netLabel: c.netLabel, netKind: c.netKind, title: c.title, identifiers: [], phones: ['+49 151 2345678'], members: [], security: 'Über deine Bridge.', active: true, disappearing: 0 };
        if (c.peerKey) return { group: false, key: c.peerKey, shortId: 'abcd1234abcd1234', name: c.title, alias: null, about: '', avatarId: null, saved: true, verified: false, blocked: c.blocked, disappearing: 0, groups: [] };
        return demo(req);
      }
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

/** Warten, bis alle Animationen mit Ende durch sind (wie in motion-e2e.js). */
const SETTLE = `(() => {
  const running = document.getAnimations().filter((a) => a.playState === 'running' && a.effect && a.effect.getComputedTiming().endTime !== Infinity);
  return Promise.all(running.map((a) => a.finished.catch(() => {}))).then(() => new Promise((r) => requestAnimationFrame(() => r(true))));
})()`;

/** Mitte bzw. Rechteck eines Elements. */
const rectOf = (page, sel) =>
  page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) return null; const r = el.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2, left: r.left, top: r.top, right: r.right, bottom: r.bottom, width: r.width, height: r.height }; })()`);
const rowSel = (id) => `#chat-list .chat-row[data-chat="${id}"]`;
/** Offenes Menü (nicht das ausblendende): Chat, Einträge, gesperrte, Hinweise. */
const MENU = `(() => {
  const m = document.querySelector('.menu.chat-list-menu:not(.leaving)');
  if (!m) return null;
  const r = m.getBoundingClientRect();
  return {
    chat: m.dataset.chat,
    left: r.left, top: r.top, right: r.right, bottom: r.bottom,
    actions: [...m.querySelectorAll('button')].map((b) => b.dataset.action),
    labels: [...m.querySelectorAll('button')].map((b) => b.querySelector('.cm-text > span').textContent),
    disabled: [...m.querySelectorAll('button:disabled')].map((b) => b.dataset.action),
    hints: [...m.querySelectorAll('.cm-hint')].map((x) => x.textContent),
    focus: document.activeElement?.dataset?.action || (document.activeElement === m ? 'menu' : document.activeElement?.className || ''),
    seps: m.querySelectorAll('.menu-sep').length,
  };
})()`;
const menu = (page) => page.eval(MENU);
const noMenu = (page) => page.eval("!document.querySelector('.menu.chat-list-menu:not(.leaving)')");
/** Jede Zeile mit einer Marke versehen – so sieht man, ob es dasselbe Element bleibt. */
const tagRows = (page) => page.eval("(() => { for (const [id, row] of CL.rows) row.__mark ||= 'm-' + id; return CL.rows.size; })()");
const sameRow = (page, id) => page.eval(`CL.rows.get(${JSON.stringify(id)})?.__mark === 'm-${id}'`);
const order = (page) => page.eval("[...document.querySelectorAll('#chat-list > .chat-row')].map((r) => r._chat)");

async function rightClickRow(page, id, dx = 0) {
  await tagRows(page);
  // Ein noch offenes Menü läge sonst über der Zeile (wie bei einem echten Klick dorthin).
  if (!(await noMenu(page))) {
    await page.key('Escape', 'Escape', 27);
    await waitFor('Menü zu', () => page.eval("!document.querySelector('.menu.chat-list-menu')"), 2000);
  }
  // Zeile ins Bild holen (die Liste scrollt, etwa nachdem die letzte Zeile den Fokus hatte) – erst, wenn nichts mehr
  // gleitet (FLIP nach dem Anheften): sonst träfe der Klick die Zeile, die gerade dort vorbeizieht.
  await page.eval(SETTLE);
  await page.eval(`document.querySelector('${rowSel(id)}').scrollIntoView({ block: 'nearest' })`);
  const r = await rectOf(page, rowSel(id));
  const x = Math.round(r.left + 60 + dx);
  const y = Math.round(r.y);
  await page.click(x, y, 'right');
  await waitFor(`Menü zu ${id}`, async () => (await menu(page))?.chat === id, 3000).catch(async (e) => {
    console.log('Rechtsklick an', x, y, 'auf', await page.eval(`document.elementFromPoint(${x}, ${y})?.className`), '– Probleme:', page.problems.slice(0, 3).join(' | '));
    throw e;
  });
  return { x, y };
}

/** Eintrag im offenen Menü anklicken (echter Mausklick). */
async function choose(page, action) {
  const r = await rectOf(page, `.menu.chat-list-menu:not(.leaving) button[data-action="${action}"]`);
  if (!r) throw new Error(`Eintrag ${action} fehlt`);
  await page.click(Math.round(r.x), Math.round(r.y));
}

/** Rückfrage: Knopf rechts (Bestätigen) bzw. links (Abbrechen). */
async function answerDialog(page, confirm) {
  await waitFor('Rückfrage', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .dialog')"), 3000);
  const text = await page.eval("document.querySelector('.overlay:not(.leaving) .dialog').innerText");
  await page.eval(`document.querySelectorAll('.overlay:not(.leaving) .dialog .buttons button')[${confirm ? 1 : 0}].click()`);
  await waitFor('Rückfrage zu', () => page.eval("!document.querySelector('.overlay:not(.leaving)')"), 3000);
  return text;
}

/** Letzte Anfrage der Art type seit Index from. */
const lastRpc = (state, type, from = 0) => state.rpcs.slice(from).filter((r) => r.t === type).at(-1) || null;

// ------------------------------------------------------------------ Ablauf

async function run(page, state, shots, reconnectOld) {
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 9"), 15000);
  await tagRows(page);

  // ------------------------------------------------------------ Rechtsklick: an der Maus
  // Weit oben: Das Menü hängt mit der linken oberen Ecke an der Maus.
  let at = await rightClickRow(page, 'aa11');
  let m = await menu(page);
  check('Rechtsklick öffnet das Menü am Mauszeiger (linke obere Ecke)', Math.abs(m.left - at.x) <= 1 && Math.abs(m.top - at.y) <= 1, `Maus ${at.x},${at.y} – Menü ${Math.round(m.left)},${Math.round(m.top)}`);
  check('… und wächst aus der Ecke an der Maus', (await page.eval("document.querySelector('.menu.chat-list-menu:not(.leaving)').style.transformOrigin")) === '0px 0px');
  // Weiter unten reicht der Platz nicht: nach oben aufgeklappt, die linke untere Ecke an der Maus.
  at = await rightClickRow(page, 'bb22');
  m = await menu(page);
  check('… weiter unten nach oben aufgeklappt (linke untere Ecke an der Maus)', Math.abs(m.left - at.x) <= 1 && Math.abs(m.bottom - at.y) <= 1, `Maus ${at.x},${at.y} – Menü ${Math.round(m.left)},${Math.round(m.top)}–${Math.round(m.bottom)}`);
  check('… der Chat öffnet dabei nicht, die Zeile bleibt hervorgehoben', (await page.eval('S.open')) === null && (await page.eval(`document.querySelector('${rowSel('bb22')}').classList.contains('menu-open')`)));
  check('Einzelchat: Info, stumm, anheften, ungelesen, Favorit | blockieren, leeren, löschen', JSON.stringify(m.actions) === JSON.stringify(['info', 'mute', 'pin', 'unread', 'favorite', 'block', 'clear', 'delete']) && m.seps === 1, m.actions.join(' '));
  check('… auf Deutsch wie in der App', m.labels.join(' | ') === 'Kontaktinfo | Stummschalten | Chat anheften | Als ungelesen markieren | Zu Favoriten | Kontakt blockieren | Chat leeren | Chat löschen', m.labels.join(' | '));
  check('… nichts gesperrt (Handy mit Stufe 14)', m.disabled.length === 0 && m.hints.length === 0, m.disabled.join(' '));
  check('… Fokus im Menü (Pfeiltasten gehen)', m.focus === 'menu', m.focus);
  if (shots) await page.shot(shots, 'menue-einzelchat');
  await page.key('ArrowDown', 'ArrowDown', 40);
  check('… Pfeil runter wählt den ersten Eintrag', (await menu(page)).focus === 'info', (await menu(page)).focus);

  // Escape schließt (blendet aus: .leaving), danach ist kein Menü mehr offen
  await page.key('Escape', 'Escape', 27);
  check('Escape schließt das Menü', await noMenu(page));
  check('… es blendet aus (.leaving) bzw. ist weg', await page.eval("!document.querySelector('.menu.chat-list-menu') || !!document.querySelector('.menu.chat-list-menu.leaving')"));
  await waitFor('Menü weg', () => page.eval("!document.querySelector('.menu.chat-list-menu')"), 2000);
  check('… und die Hervorhebung der Zeile geht', !(await page.eval(`document.querySelector('${rowSel('bb22')}').classList.contains('menu-open')`)));

  // Klick daneben schließt; ein zweiter Rechtsklick auf eine andere Zeile öffnet dort neu
  await rightClickRow(page, 'aa11');
  const g1Row = await rectOf(page, rowSel('g1'));
  await page.click(Math.round(g1Row.left + 60), Math.round(g1Row.y), 'right');
  await waitFor('Menü zu g1', async () => (await menu(page))?.chat === 'g1', 3000).catch(() => null);
  check('Rechtsklick auf eine andere Zeile bei offenem Menü: Menü dort neu (nur eins offen)', (await page.eval("document.querySelectorAll('.menu.chat-list-menu:not(.leaving)').length")) === 1 && (await menu(page))?.chat === 'g1');
  const welcome = await rectOf(page, '#conversation');
  await page.click(Math.round(welcome.x), Math.round(welcome.y));
  check('Klick daneben schließt das Menü', await noMenu(page));
  check('… ohne einen Chat zu öffnen', (await page.eval('S.open')) === null);

  // ------------------------------------------------------------ Pfeil beim Überfahren
  await page.eval('closeFloating()');
  const rowMama = await rectOf(page, rowSel('bb22'));
  await page.move(Math.round(rowMama.x), Math.round(rowMama.y));
  await sleep(250);
  const arrow = await page.eval(`(() => {
    const vis = (id) => { const b = document.querySelector('${rowSel('__')}'.replace('__', id) + ' .row-menu'); const s = getComputedStyle(b); return { o: Number(s.opacity), w: b.getBoundingClientRect().width }; };
    return { hovered: vis('bb22'), other: vis('cc33') };
  })()`);
  check('Pfeil ⌄ erscheint beim Überfahren der Zeile', arrow.hovered.o === 1 && arrow.hovered.w >= 20, JSON.stringify(arrow.hovered));
  check('… an den anderen Zeilen nicht', arrow.other.o === 0 && arrow.other.w < 1, JSON.stringify(arrow.other));
  if (shots) await page.shot(shots, 'pfeil-beim-ueberfahren');
  // Weit oben (Lucas): Klick auf den Pfeil öffnet das Menü darunter
  const rowLucas = await rectOf(page, rowSel('aa11'));
  await page.move(Math.round(rowLucas.x), Math.round(rowLucas.y));
  await sleep(250);
  const chev = await rectOf(page, `${rowSel('aa11')} .row-menu`);
  await page.click(Math.round(chev.x), Math.round(chev.y));
  await waitFor('Menü am Pfeil', async () => (await menu(page))?.chat === 'aa11', 3000);
  m = await menu(page);
  check('Klick auf den Pfeil öffnet das Menü darunter', m.top >= chev.bottom - 1 && m.top <= chev.bottom + 12, `Pfeil unten ${Math.round(chev.bottom)}, Menü oben ${Math.round(m.top)}`);
  check('… ohne den Chat zu öffnen', (await page.eval('S.open')) === null);
  check('… der Pfeil bleibt sichtbar, solange das Menü offen ist', await page.eval(`Number(getComputedStyle(document.querySelector('${rowSel('aa11')} .row-menu')).opacity) === 1`));
  await page.click(Math.round(chev.x), Math.round(chev.y));
  check('Zweiter Klick auf den Pfeil schließt es (Umschalter)', await noMenu(page));
  check('… und öffnet auch dann den Chat nicht', (await page.eval('S.open')) === null);
  // Weiter unten (Mama): darüber, wenn darunter kein Platz ist
  await page.move(Math.round(rowMama.x), Math.round(rowMama.y));
  await sleep(250);
  const chevLow = await rectOf(page, `${rowSel('bb22')} .row-menu`);
  await page.click(Math.round(chevLow.x), Math.round(chevLow.y));
  await waitFor('Menü am Pfeil (unten)', async () => (await menu(page))?.chat === 'bb22', 3000);
  m = await menu(page);
  check('… weiter unten öffnet es darüber, ganz im Fenster', m.bottom <= chevLow.top && m.top >= 8, `Pfeil oben ${Math.round(chevLow.top)}, Menü ${Math.round(m.top)}–${Math.round(m.bottom)}`);
  await page.key('Escape', 'Escape', 27);
  await waitFor('Menü weg', () => page.eval("!document.querySelector('.menu.chat-list-menu')"), 2000);

  // ------------------------------------------------------------ Vorschau beim Verweilen: Bild, Name, letzte Nachricht
  const peekOf = () =>
    page.eval(`(() => { const p = document.querySelector('.chat-peek:not(.leaving)'); if (!p) return null; const r = p.getBoundingClientRect(); return { chat: p.dataset.chat, left: r.left, top: r.top }; })()`);
  const away = async () => {
    const w = await page.eval('[innerWidth, innerHeight]');
    await page.move(w[0] - 20, w[1] - 20);
    await waitFor('Vorschau zu', async () => !(await peekOf()), 2000);
  };
  const hoverPeek = async (sel, chat) => {
    const r = await rectOf(page, sel);
    await page.move(Math.round(r.left + Math.min(20, r.width / 2)), Math.round(r.y));
    await waitFor(`Vorschau ${chat}`, async () => (await peekOf())?.chat === chat, 3000);
    return peekOf();
  };
  await away();
  const peekFrom = state.rpcs.length;
  let peek = await hoverPeek(`${rowSel('aa11')} .title`, 'aa11');
  const lucasRow = await rectOf(page, rowSel('aa11'));
  check('Verweilen auf dem Namen öffnet die Vorschau', peek?.chat === 'aa11');
  check('… rechts neben der Zeile (nicht über dem Text)', peek.left >= lucasRow.right, `Zeile bis ${Math.round(lucasRow.right)}, Vorschau ab ${Math.round(peek.left)}`);
  check('… liest nur („more“), kein „open“, kein „read“', !!lastRpc(state, 'more', peekFrom) && !lastRpc(state, 'open', peekFrom) && !lastRpc(state, 'read', peekFrom), state.rpcs.slice(peekFrom).map((r) => r.t).join(' '));
  check('… der Chat öffnet dabei nicht', (await page.eval('S.open')) === null);
  if (shots) await page.shot(shots, 'vorschau-am-namen');
  await away();
  check('Wegfahren schließt die Vorschau wieder', !(await peekOf()));
  peek = await hoverPeek(`${rowSel('bb22')} .preview`, 'bb22');
  const mamaRow = await rectOf(page, rowSel('bb22'));
  check('Verweilen auf der letzten Nachricht öffnet sie ebenso, neben der Zeile', peek?.chat === 'bb22' && peek.left >= mamaRow.right, JSON.stringify(peek));
  await away();
  peek = await hoverPeek(`${rowSel('cc33')} .avatar-wrap`, 'cc33');
  const stevenRow = await rectOf(page, rowSel('cc33'));
  check('Am Profilbild weiter wie bisher (neben dem Bild)', peek?.chat === 'cc33' && peek.left < stevenRow.right, JSON.stringify(peek));
  await away();
  // Nur kurz drüber (unter der Wartezeit von 700 ms): keine Vorschau.
  const quick = await rectOf(page, `${rowSel('dd44')} .title`);
  await page.move(Math.round(quick.left + 20), Math.round(quick.y));
  await sleep(250);
  await page.move(Math.round(welcome.x), Math.round(welcome.y));
  await sleep(900);
  check('Nur kurz über den Namen gefahren: keine Vorschau', !(await peekOf()));

  // ------------------------------------------------------------ Tastatur
  await page.eval(`document.querySelector('${rowSel('dd44')}').focus()`);
  await page.key('F10', 'F10', 121, 8);
  await waitFor('Menü per Umschalt+F10', async () => (await menu(page))?.chat === 'dd44', 3000);
  m = await menu(page);
  check('Umschalt+F10 auf der Zeile öffnet das Menü, Fokus auf dem ersten Eintrag', m.focus === 'info', m.focus);
  await page.key('ArrowUp', 'ArrowUp', 38);
  check('… Pfeil hoch springt zum letzten', (await menu(page)).focus === 'delete', (await menu(page)).focus);
  await page.key('Home', 'Home', 36);
  await page.key('ArrowDown', 'ArrowDown', 40);
  check('… Pos1 und Pfeil runter', (await menu(page)).focus === 'mute', (await menu(page)).focus);
  await page.key('Escape', 'Escape', 27);
  check('… Escape schließt, der Fokus geht zurück auf die Zeile', (await noMenu(page)) && (await page.eval(`document.activeElement === document.querySelector('${rowSel('dd44')}')`)));
  await page.key('ContextMenu', 'ContextMenu', 93);
  await waitFor('Menü per Kontextmenü-Taste', async () => (await menu(page))?.chat === 'dd44', 3000);
  check('Kontextmenü-Taste öffnet es ebenso (nur eins)', (await page.eval("document.querySelectorAll('.menu.chat-list-menu:not(.leaving)').length")) === 1 && (await menu(page)).focus === 'info');
  await page.key('Escape', 'Escape', 27);

  // ------------------------------------------------------------ Einträge je Art Chat
  const kinds = {
    g1: ['Gruppe (aktiv, ungelesen)', ['info', 'mute', 'unpin', 'read', 'favorite', 'leave', 'clear', 'delete'], 'Gruppeninfo | Stummschalten | Chat loslösen | Als gelesen markieren | Zu Favoriten | Gruppe verlassen | Chat leeren | Gruppe verlassen und löschen'],
    g2: ['Verlassene Gruppe', ['info', 'mute', 'pin', 'unread', 'favorite', 'clear', 'delete'], 'Gruppeninfo | Stummschalten | Chat anheften | Als ungelesen markieren | Zu Favoriten | Chat leeren | Gruppe löschen'],
    bl11: ['Broadcast-Liste', ['info', 'pin', 'favorite', 'clear', 'delete'], 'Broadcast-Info | Chat anheften | Zu Favoriten | Chat leeren | Broadcast-Liste löschen'],
    wa1: ['Einzelchat über WhatsApp', ['info', 'archive', 'mute', 'pin', 'unread', 'favorite', 'clear', 'delete'], 'Chatinfo | In WhatsApp archivieren | Stummschalten | Chat anheften | Als ungelesen markieren | Zu Favoriten | Chat leeren | Chat löschen'],
    wag: ['Gruppe über WhatsApp (archiviert)', ['info', 'unarchive', 'mute', 'pin', 'read', 'favorite', 'clear', 'delete'], 'Chatinfo | Aus dem WhatsApp-Archiv holen | Stummschalten | Chat anheften | Als gelesen markieren | Zu Favoriten | Chat leeren | Chat löschen'],
    aa11: ['Einzelchat (Favorit)', ['info', 'mute', 'pin', 'unread', 'unfavorite', 'block', 'clear', 'delete'], null],
    cc33: ['Einzelchat (stumm)', ['info', 'unmute', 'pin', 'unread', 'favorite', 'block', 'clear', 'delete'], 'Kontaktinfo | Stummschaltung aufheben | Chat anheften | Als ungelesen markieren | Zu Favoriten | Kontakt blockieren | Chat leeren | Chat löschen'],
  };
  for (const [id, [label, actions, labels]] of Object.entries(kinds)) {
    await rightClickRow(page, id);
    m = await menu(page);
    check(`Einträge: ${label}`, JSON.stringify(m.actions) === JSON.stringify(actions), m.actions.join(' '));
    if (labels) check(`… Texte: ${label}`, m.labels.join(' | ') === labels, m.labels.join(' | '));
    if (shots && id === 'g1') await page.shot(shots, 'menue-gruppe');
    if (shots && id === 'wa1') await page.shot(shots, 'menue-whatsapp');
    await page.key('Escape', 'Escape', 27);
  }
  check('Netz-Chats: kein Blockieren, kein Verlassen (kann die App dort nicht)', !kinds.wa1[1].includes('block') && !kinds.wag[1].includes('leave'));

  // ------------------------------------------------------------ Aktionen: Anfrage ans Handy, Zeile zieht nach
  // Stumm
  let from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  await choose(page, 'mute');
  await waitFor('Mama stumm', () => page.eval(`!!document.querySelector('${rowSel('bb22')} .muted-icon')`), 3000);
  const muteReq = lastRpc(state, 'chatSet', from);
  check('Stummschalten: chatSet {chat, muted: true}', muteReq?.chat === 'bb22' && muteReq?.muted === true && !('pinned' in muteReq) && !('favorite' in muteReq), JSON.stringify(muteReq));
  check('… Zeile zeigt das Stumm-Symbol, dasselbe Element', await sameRow(page, 'bb22'));
  from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  check('… nächstes Mal „Stummschaltung aufheben“', (await menu(page)).actions.includes('unmute'));
  await choose(page, 'unmute');
  await waitFor('Mama wieder laut', () => page.eval(`!document.querySelector('${rowSel('bb22')} .muted-icon')`), 3000);
  check('Stummschaltung aufheben: chatSet {muted: false}', lastRpc(state, 'chatSet', from)?.muted === false);

  // Anheften: Steven (ganz unten) rückt nach oben, die anderen gleiten (FLIP)
  from = state.rpcs.length;
  const before = await order(page);
  await rightClickRow(page, 'cc33');
  await page.eval("window.__flips = []; window.__flipWatch = setInterval(() => { for (const a of document.getAnimations()) { const el = a.effect?.target; if (el?.classList?.contains('chat-row')) window.__flips.push(el._chat); } }, 10)");
  await choose(page, 'pin');
  await waitFor('Steven oben', async () => (await order(page)).indexOf('cc33') < before.indexOf('cc33'), 3000);
  await sleep(150);
  const flips = await page.eval('clearInterval(window.__flipWatch), [...new Set(window.__flips)]');
  const after = await order(page);
  check('Anheften: chatSet {pinned: true}', lastRpc(state, 'chatSet', from)?.pinned === true && lastRpc(state, 'chatSet', from)?.chat === 'cc33');
  check('… der Chat rückt zu den angehefteten nach oben', after.indexOf('cc33') <= 1 && after[0] === 'g1', after.join(' '));
  check('… mit Anheften-Symbol neben dem Stumm-Symbol', await page.eval(`document.querySelectorAll('${rowSel('cc33')} .line:last-child .muted-icon').length === 2`));
  check('… die anderen Zeilen gleiten an ihren Platz (FLIP)', flips.length >= 2, flips.join(' '));
  check('… alle Zeilen bleiben dieselben Elemente', (await Promise.all(before.map((id) => sameRow(page, id)))).every(Boolean));
  await sleep(300);
  check('… die Liste vom Handy bestätigt dieselbe Reihenfolge', JSON.stringify(await order(page)) === JSON.stringify(after), (await order(page)).join(' '));
  from = state.rpcs.length;
  await rightClickRow(page, 'cc33');
  await choose(page, 'unpin');
  await waitFor('Steven wieder unten', async () => (await order(page)).indexOf('cc33') === before.indexOf('cc33'), 3000);
  check('Loslösen: chatSet {pinned: false}, zurück an seinen Platz', lastRpc(state, 'chatSet', from)?.pinned === false, (await order(page)).join(' '));

  // Favorit
  from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  await choose(page, 'favorite');
  await waitFor('Mama Favorit', () => page.eval("S.chats.find((c) => c.id === 'bb22').favorite === true"), 3000);
  check('Zu Favoriten: chatSet {favorite: true}', lastRpc(state, 'chatSet', from)?.favorite === true);
  await rightClickRow(page, 'bb22');
  check('… danach „Aus Favoriten entfernen“', (await menu(page)).labels.includes('Aus Favoriten entfernen'));
  await page.key('Escape', 'Escape', 27);

  // Als ungelesen / gelesen
  from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  await choose(page, 'unread');
  await waitFor('Mama ungelesen', () => page.eval(`document.querySelector('${rowSel('bb22')} .badge')?.textContent === '1'`), 3000);
  check('Als ungelesen markieren: chatUnread {unread: true}', lastRpc(state, 'chatUnread', from)?.unread === true && lastRpc(state, 'chatUnread', from)?.chat === 'bb22');
  check('… Zeile fett mit Zähler 1, dasselbe Element', (await page.eval(`document.querySelector('${rowSel('bb22')}').classList.contains('unread')`)) && (await sameRow(page, 'bb22')));
  from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  await choose(page, 'read');
  await waitFor('Mama gelesen', () => page.eval(`!document.querySelector('${rowSel('bb22')}').classList.contains('unread')`), 3000);
  check('Als gelesen markieren: chatUnread {unread: false}', lastRpc(state, 'chatUnread', from)?.unread === false && !lastRpc(state, 'read', from));
  // Ungelesen am offenen Chat: er schließt (sonst gälte er gleich wieder als gelesen)
  await page.eval("openChat('dd44')");
  await waitFor('Tom offen', () => page.eval("S.open === 'dd44' && !!document.querySelector('#composer')"), 3000);
  from = state.rpcs.length;
  await rightClickRow(page, 'dd44');
  await choose(page, 'unread');
  await waitFor('Tom ungelesen', () => page.eval(`document.querySelector('${rowSel('dd44')} .badge')?.textContent === '1'`), 3000);
  await sleep(300);
  check('Ungelesen am offenen Chat: das Gespräch schließt, er bleibt ungelesen', (await page.eval("S.open === null && !!document.querySelector('.welcome')")) && (await page.eval(`document.querySelector('${rowSel('dd44')} .badge')?.textContent`)) === '1');
  check('… und es ging kein „read“ hinterher', !lastRpc(state, 'read', from) && !state.rpcs.slice(from).some((r) => r.t === 'chatUnread' && r.unread === false));

  // Archivieren im Netz
  from = state.rpcs.length;
  await rightClickRow(page, 'wa1');
  await choose(page, 'archive');
  await waitFor('Erika archiviert', () => page.eval("S.chats.find((c) => c.id === 'wa1').netArchived === true"), 3000);
  check('In WhatsApp archivieren: netArchive {archived: true}', lastRpc(state, 'netArchive', from)?.archived === true && lastRpc(state, 'netArchive', from)?.chat === 'wa1');
  await rightClickRow(page, 'wa1');
  check('… danach „Aus dem WhatsApp-Archiv holen“, der Chat bleibt in der Liste', (await menu(page)).labels[1] === 'Aus dem WhatsApp-Archiv holen' && (await page.eval(`!!document.querySelector('${rowSel('wa1')}')`)));
  from = state.rpcs.length;
  await choose(page, 'unarchive');
  await waitFor('Erika zurück', () => page.eval("S.chats.find((c) => c.id === 'wa1').netArchived === false"), 3000);
  check('Aus dem Archiv holen: netArchive {archived: false}', lastRpc(state, 'netArchive', from)?.archived === false);
  // Stumm im Netz-Chat geht über dieselbe Anfrage (das Handy spiegelt es ins Netz)
  from = state.rpcs.length;
  await rightClickRow(page, 'wag');
  await choose(page, 'mute');
  await waitFor('Familie stumm', () => page.eval("S.chats.find((c) => c.id === 'wag').muted === true"), 3000);
  check('Netz-Gruppe stumm: chatSet {muted: true}', lastRpc(state, 'chatSet', from)?.chat === 'wag' && lastRpc(state, 'chatSet', from)?.muted === true);

  // Info: öffnet den Chat und rechts die Info
  await rightClickRow(page, 'wa1');
  await choose(page, 'info');
  await waitFor('Chatinfo rechts', () => page.eval("S.open === 'wa1' && S.panel === 'info' && !!document.querySelector('#panel .info-hero')"), 4000);
  check('Chatinfo: öffnet den Chat und die Info rechts', true);
  await page.eval('closePanel(); closeChat()');

  // Blockieren: Rückfrage – Abbrechen schickt nichts, Bestätigen blockiert
  from = state.rpcs.length;
  await rightClickRow(page, 'cc33');
  await choose(page, 'block');
  const blockText = await answerDialog(page, false);
  check('Blockieren fragt nach', /Steven Burghardt blockieren\?/.test(blockText), blockText.replace(/\n+/g, ' / '));
  check('… Abbrechen schickt nichts', !lastRpc(state, 'block', from));
  await rightClickRow(page, 'cc33');
  await choose(page, 'block');
  await answerDialog(page, true);
  await waitFor('Steven blockiert', () => page.eval("S.chats.find((c) => c.id === 'cc33').blocked === true"), 3000);
  check('… Bestätigen: block {key, blocked: true}', lastRpc(state, 'block', from)?.key === 'c3'.repeat(32) && lastRpc(state, 'block', from)?.blocked === true);
  await rightClickRow(page, 'cc33');
  check('… danach „Blockierung aufheben“', (await menu(page)).labels.includes('Blockierung aufheben'));
  await page.key('Escape', 'Escape', 27);

  // Gruppe verlassen
  from = state.rpcs.length;
  await rightClickRow(page, 'g1');
  await choose(page, 'leave');
  const leaveText = await answerDialog(page, true);
  await waitFor('g1 verlassen', () => page.eval("S.chats.find((c) => c.id === 'g1').active === false"), 3000);
  check('Gruppe verlassen: Rückfrage, dann group {action: leave}', /„Schweden 2026“ verlassen\?/.test(leaveText) && lastRpc(state, 'group', from)?.action === 'leave' && lastRpc(state, 'group', from)?.chat === 'g1');
  await rightClickRow(page, 'g1');
  m = await menu(page);
  check('… danach kein „Verlassen“ mehr, Löschen heißt „Gruppe löschen“', !m.actions.includes('leave') && m.labels.at(-1) === 'Gruppe löschen', m.labels.join(' | '));
  await page.key('Escape', 'Escape', 27);

  // Chat leeren
  from = state.rpcs.length;
  await rightClickRow(page, 'aa11');
  await choose(page, 'clear');
  await answerDialog(page, false);
  check('Chat leeren: Abbrechen schickt nichts', !lastRpc(state, 'clearChat', from));
  await rightClickRow(page, 'aa11');
  await choose(page, 'clear');
  const clearText = await answerDialog(page, true);
  await waitFor('Lucas geleert', () => page.eval(`document.querySelector('${rowSel('aa11')} .preview').textContent === ''`), 3000);
  check('Chat leeren: Rückfrage, clearChat, die Vorschau ist leer', /Diesen Chat leeren\?/.test(clearText) && lastRpc(state, 'clearChat', from)?.chat === 'aa11');
  // Netz-Chat leeren: ehrlicher Text (nur in MeshUp)
  await rightClickRow(page, 'wa1');
  await choose(page, 'clear');
  const netClear = await answerDialog(page, false);
  check('Netz-Chat leeren sagt: nur in MeshUp, in WhatsApp bleiben sie', /in WhatsApp bleiben sie/.test(netClear), netClear.replace(/\n+/g, ' / '));

  // Löschen des offenen Chats: Gespräch zu, leere Ansicht
  await page.eval("openChat('aa11')");
  await waitFor('Lucas offen', () => page.eval("S.open === 'aa11' && !!document.querySelector('#composer')"), 3000);
  from = state.rpcs.length;
  await rightClickRow(page, 'aa11');
  await choose(page, 'delete');
  const delText = await answerDialog(page, true);
  await waitFor('Lucas weg', () => page.eval(`!document.querySelector('${rowSel('aa11')}')`), 3000);
  check('Chat löschen: Rückfrage, deleteChat', /Diesen Chat löschen\?/.test(delText) && lastRpc(state, 'deleteChat', from)?.chat === 'aa11');
  check('… der offene Chat schließt, die leere Ansicht erscheint', await page.eval("S.open === null && !!document.querySelector('#conversation .welcome')"));
  await sleep(300);
  check('… die Zeile bleibt weg (auch nach der Liste vom Handy)', await page.eval("!S.chats.some((c) => c.id === 'aa11') && !document.querySelector('#chat-list .chat-row[data-chat=\"aa11\"]')"));
  // Aktive Gruppe gibt es nicht mehr (g1 verlassen) – verlassene g2 löschen; Broadcast-Liste löschen
  from = state.rpcs.length;
  await rightClickRow(page, 'g2');
  await choose(page, 'delete');
  const g2Text = await answerDialog(page, true);
  await waitFor('g2 weg', () => page.eval("!S.chats.some((c) => c.id === 'g2')"), 3000);
  check('Gruppe löschen: „„Alte Clique“ löschen?“, deleteChat', /„Alte Clique“ löschen\?/.test(g2Text) && lastRpc(state, 'deleteChat', from)?.chat === 'g2', g2Text.replace(/\n+/g, ' / '));
  from = state.rpcs.length;
  await rightClickRow(page, 'bl11');
  await choose(page, 'delete');
  await answerDialog(page, true);
  await waitFor('Liste weg', () => page.eval("!S.chats.some((c) => c.id === 'bl11')"), 3000);
  check('Broadcast-Liste löschen: broadcast {action: delete}', lastRpc(state, 'broadcast', from)?.action === 'delete' && lastRpc(state, 'broadcast', from)?.chat === 'bl11');

  // ------------------------------------------------------------ Bildschirmfotos dunkel
  if (shots) {
    await page.scheme(true);
    await tagRows(page);
    await rightClickRow(page, 'bb22');
    await page.shot(shots, 'menue-einzelchat-dunkel');
    await page.key('Escape', 'Escape', 27);
    await rightClickRow(page, 'g1');
    await page.shot(shots, 'menue-gruppe-dunkel');
    await page.key('Escape', 'Escape', 27);
    await rightClickRow(page, 'wa1');
    await page.shot(shots, 'menue-whatsapp-dunkel');
    await page.key('Escape', 'Escape', 27);
    const r = await rectOf(page, rowSel('dd44'));
    await page.move(Math.round(r.x), Math.round(r.y));
    await sleep(250);
    await page.shot(shots, 'pfeil-beim-ueberfahren-dunkel');
    await page.scheme(false);
  }

  // ------------------------------------------------------------ Handy mit Stufe 13
  await reconnectOld();
  await waitFor('Stufe 13', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 13'), 15000);
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 5"), 8000);
  await tagRows(page);
  await rightClickRow(page, 'bb22');
  m = await menu(page);
  check('Älteres Handy (Stufe 13): „Als ungelesen markieren“ ausgegraut', JSON.stringify(m.disabled) === JSON.stringify(['unread']), m.disabled.join(' '));
  check('… mit Hinweis „Braucht eine neuere MeshUp-Version auf dem Handy“', m.hints.length === 1 && m.hints[0] === 'Braucht eine neuere MeshUp-Version auf dem Handy', m.hints.join(' | '));
  const tip = await page.eval("document.querySelector('.menu.chat-list-menu:not(.leaving) button[data-action=\"unread\"]').title");
  check('… Tooltip wie bei anderen gesperrten Knöpfen', /aktualisieren/.test(tip), tip);
  if (shots) await page.shot(shots, 'menue-aeltere-app');
  const lockedClick = state.rpcs.length;
  await page.eval("document.querySelector('.menu.chat-list-menu:not(.leaving) button[data-action=\"unread\"]').click()");
  check('… anklicken tut nichts', state.rpcs.length === lockedClick);
  await page.key('Escape', 'Escape', 27);
  await rightClickRow(page, 'wa1');
  m = await menu(page);
  check('… im WhatsApp-Chat auch „Archivieren“ ausgegraut, der Rest geht', JSON.stringify(m.disabled) === JSON.stringify(['archive', 'unread']), m.disabled.join(' '));
  await page.key('Escape', 'Escape', 27);
  from = state.rpcs.length;
  await rightClickRow(page, 'wag');
  await choose(page, 'read');
  await waitFor('Familie gelesen', () => page.eval("S.chats.find((c) => c.id === 'wag').unread === 0"), 3000);
  check('… „Als gelesen markieren“ geht dort über „read“', lastRpc(state, 'read', from)?.chat === 'wag' && !lastRpc(state, 'chatUnread', from));
  from = state.rpcs.length;
  await rightClickRow(page, 'bb22');
  await choose(page, 'pin');
  await waitFor('Mama angeheftet', () => page.eval("S.chats.find((c) => c.id === 'bb22').pinned === true"), 3000);
  check('… Anheften geht wie bisher (chatSet, Stufe 2)', lastRpc(state, 'chatSet', from)?.pinned === true);

  const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
  check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-chatmenu-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47310));
  const debugPort = Number(arg('debug-port', 9310));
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
      phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api, appVersion: `0.1.sim${api}` } });
      state.push = (chats) => phone.send({ t: 'event', e: 'chats', chats });
    };
    await connect(link.secret, 14);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    // Helles Schema fest (dunkle Bildschirmfotos schalten nur kurz um).
    await page.scheme(false);
    // Unsichtbares Fenster: Fokus vortäuschen, sonst kommen Tasten nicht an.
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 14'), 15000);
    await run(page, state, shots, async () => {
      // Dasselbe Handy mit älterer App (Stufe 13): Verbindung neu, schon gekoppelt.
      phone.close();
      await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
      await connect(null, 13);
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
