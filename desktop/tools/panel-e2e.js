'use strict';

/**
 * Ende-zu-Ende-Test: Lange Listen in der Leiste rechts und in der Seitenleiste lassen sich scrollen. Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy (Beispieldaten aus phone-sim.js) mit vielen Einträgen: Gruppe mit 60
 * Mitgliedern, Kontakt mit 30 gemeinsamen Gruppen, Broadcast-Liste mit 60 Empfängern, je 40 markierte und geplante
 * Nachrichten, Nachrichteninfo mit 60 Empfängern, 60 Suchtreffer, 50 Chats, 80 Kontakte und 40 Status. Geprüft wird
 * über das DevTools-Protokoll, bei normaler und bei der kleinsten Fenstergröße (820 × 560), dazu mit der Anrufleiste oben:
 *
 *  - die Leiste passt ins Fenster (nichts ragt unten heraus), ebenso das Eingabefeld des Gesprächs daneben,
 *  - der Inhalt ist höher als sein Fenster (scrollHeight > clientHeight) und scrollt per Mausrad und mit Bild ab
 *    (Bild auf zurück), nachdem in die Liste geklickt wurde bzw. der Fokus darin ist,
 *  - die Kopfzeile (Titel, Schließen bzw. Zurück) bleibt dabei stehen, die Seite selbst verschiebt sich nicht,
 *  - ganz unten ist der letzte Eintrag vollständig zu sehen (in der Gruppeninfo auch das letzte Mitglied),
 *  - das schmale Gespräch zwischen den Leisten verdeckt die Leiste nicht (Treffertest), sein Senden-Knopf bleibt drin.
 *
 *   node tools/panel-e2e.js --dir <absoluter Datenordner> [--port 47585] [--debug-port 9443] [--keep] [--shots <Ordner>]
 *     [--slow <Faktor>]  (Oberfläche per DevTools gebremst, etwa 6 – zum Prüfen auf Wackler)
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

/** Höhe der eigenen Titelleiste am Computer (0 ohne). */
function titlebarHeight(page) {
  return page.eval("parseFloat(getComputedStyle(document.body).getPropertyValue('--titlebar-h')) || 0");
}

async function waitFor(what, fn, timeout = 8000, interval = 50) {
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in poll-e2e.js). */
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

  async click(x, y) {
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 });
  }

  async wheel(x, y, deltaY) {
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x, y, deltaX: 0, deltaY });
  }

  async key(key, code, keyCode) {
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode });
  }

  async shot(dir, name, dark = false) {
    if (!dir) return;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await sleep(dark ? 400 : 250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
  }

  close() {
    this.ws.close();
  }
}

const NAMES = ['Anton', 'Berta', 'Clara', 'David', 'Emil', 'Frieda', 'Gustav', 'Hanna', 'Ida', 'Jonas', 'Karl', 'Lena', 'Mia', 'Noah', 'Olga', 'Paul', 'Quirin', 'Rosa', 'Sven', 'Tilda'];
const person = (i) => ({ key: (i + 16).toString(16).padStart(2, '0').repeat(32), name: `${NAMES[i % NAMES.length]} ${i + 1}`, about: i % 3 ? '' : 'Unterwegs 🚲', avatarId: null });

/** Das simulierte Handy mit langen Listen überall, wo die Oberfläche eine Liste zeigt. */
function handlerWith(demo) {
  const now = Date.now();
  const people = Array.from({ length: 80 }, (_, i) => person(i));
  const extraChats = Array.from({ length: 45 }, (_, i) => ({ id: `x${i}`, title: `Chat ${i + 1}`, group: false, peerKey: people[i].key, avatarId: null, lastText: 'Hallo', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - (60 + i) * MIN, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: '', typing: false }));
  const groups = Array.from({ length: 30 }, (_, i) => ({ id: i ? `gg${i}` : 'g1', title: i ? `Gruppe ${i + 1}` : 'Schweden 2026', avatarId: null }));
  const starred = (chat) =>
    Array.from({ length: 40 }, (_, i) => ({ id: `st${i}`, chat: chat || 'g1', chatTitle: 'Schweden 2026', group: true, outgoing: i % 2 === 0, sender: i % 2 ? 'Tom' : 'Du', text: `Markierte Nachricht ${i + 1}`, time: now - (i + 1) * 10 * MIN }));
  return async (req) => {
    switch (req.t) {
      case 'chats': {
        const r = await demo(req);
        return { chats: [...r.chats, ...extraChats] };
      }
      case 'open': {
        const r = await demo(req);
        if (req.chat !== 'aa11') return r;
        return { ...r, scheduled: Array.from({ length: 40 }, (_, i) => ({ id: `sc${i}`, at: now + (i + 1) * 60 * MIN, text: `Geplante Nachricht ${i + 1}` })) };
      }
      case 'chatInfo':
        if (req.chat === 'g1') {
          const info = await demo(req);
          return { ...info, members: [info.members[0], ...people.slice(0, 59).map((p) => ({ ...p, me: false, admin: false, anonymous: false }))] };
        }
        if (req.chat === 'aa11') {
          return { key: 'a1'.repeat(32), name: 'Lucas Brandt', alias: null, shortId: 'a1a1a1a1', avatarId: null, about: 'Bin unterwegs', verified: true, saved: true, blocked: false, disappearing: 0, groups };
        }
        if (req.chat === 'bl11') {
          return { group: false, broadcast: true, title: 'Viele Empfänger', name: 'Viele Empfänger', autoName: '60 Empfänger', max: 256, recipients: people.slice(0, 60) };
        }
        return demo(req);
      case 'starred':
        return { messages: starred(req.chat) };
      case 'info':
        if (req.message === 'm3') {
          const t0 = now - 28 * MIN;
          return { time: t0, sentAt: t0, edited: 0, group: true, receipts: people.slice(0, 60).map((p, i) => ({ key: p.key, name: p.name, avatarId: null, sent: t0, delivered: t0 + MIN, read: i % 2 ? t0 + 2 * MIN : null, opened: null })) };
        }
        return demo(req);
      case 'search':
        return { hits: Array.from({ length: 60 }, (_, i) => ({ id: `h${i}`, chat: 'g1', title: 'Schweden 2026', outgoing: false, text: `Zelt Nummer ${i + 1} ist dabei`, time: now - (i + 1) * MIN })) };
      case 'contacts':
        return { contacts: people.map((p) => ({ ...p, shortId: p.key.slice(0, 16), verified: false, blocked: false })) };
      case 'stories':
        return {
          authors: [
            { key: 'ab'.repeat(32), mine: true, name: 'Anna', avatarId: null, unseen: false, muted: false, stories: [{ id: 'mine-1', created: now - 30 * MIN }] },
            ...people.slice(0, 40).map((p, i) => ({ key: p.key, mine: false, name: p.name, avatarId: null, unseen: i % 2 === 0, muted: false, stories: [{ id: `s${i}`, created: now - (i + 1) * 5 * MIN }] })),
          ],
        };
      default:
        return demo(req);
    }
  };
}

/** Lage und Scrollstand eines Elements (null, wenn es fehlt). */
const METRICS = `(sel) => {
  const el = document.querySelector(sel);
  if (!el) return null;
  const r = el.getBoundingClientRect();
  return { top: r.top, bottom: r.bottom, left: r.left, right: r.right, scrollTop: el.scrollTop, scrollHeight: el.scrollHeight, clientHeight: el.clientHeight, vh: innerHeight };
}`;
const metrics = (page, sel) => page.eval(`(${METRICS})(${JSON.stringify(sel)})`);

/**
 * Scrollen der Liste durch eine Taste bzw. das Mausrad abwarten: Bild ab/auf scrollt Chromium weich (Animation). Eine
 * zweite Taste kurz vor dem Ende dieser Animation verschluckt es – gemessen: Bild auf 160–180 ms nach Bild ab bleibt
 * ohne Wirkung, die Liste steht danach noch unten. Unter Last sah „Bild ab“ die Liste oft erst so spät (die Abfrage
 * schlägt erst zu, wenn sie über die Hälfte gescrollt ist), deshalb wackelte „… und mit Bild auf zurück“. [act] löst das
 * Scrollen aus; danach wird auf `scrollend` der Liste gewartet und darauf, dass scrollTop über drei Abfragen gleich
 * bleibt (auch falls die Eingabe gar nichts bewegt hat). Liefert, ob scrollend kam.
 */
async function scrollAndSettle(page, scroller, act, timeout = 3000) {
  await page.eval(`(() => {
    const el = document.querySelector(${JSON.stringify(scroller)});
    window.__scrollEnded = false;
    el.addEventListener('scrollend', () => { window.__scrollEnded = true; }, { once: true });
  })()`);
  await act();
  const ended = await waitFor('scrollend', () => page.eval('window.__scrollEnded === true'), timeout, 25).catch(() => false);
  let last = null;
  let same = 0;
  await waitFor(
    'Liste in Ruhe',
    async () => {
      const top = (await metrics(page, scroller)).scrollTop;
      same = top === last ? same + 1 : 0;
      last = top;
      return same >= 2;
    },
    timeout,
    50,
  ).catch(() => false);
  return !!ended;
}

/**
 * Eine Leiste prüfen: box = die Leiste (passt ins Fenster), head = ihre Kopfzeile, scroller = was scrollt, last = der
 * letzte Eintrag. Vor Bild ab wird in die Liste geklickt (spot, kein Knopf, damit nichts aufgeht) – ohne spot kommt
 * der Fokus wie per Tab hinein: auf den ersten Knopf der Liste bzw. die Liste selbst (Listen ohne Knöpfe nimmt
 * Chromium als scrollbaren Bereich in die Tab-Reihenfolge auf).
 */
async function checkScroll(page, label, { box, head, scroller, last, spot }, shots = null) {
  const b = await metrics(page, box);
  const s = await metrics(page, scroller);
  if (!check(`${label}: da`, b && s, `${box} / ${scroller}`)) return;
  check(`${label}: passt ins Fenster`, b.bottom <= b.vh + 0.5, `unten ${Math.round(b.bottom)} bei Fensterhöhe ${b.vh}`);
  check(`${label}: Inhalt höher als das Fenster der Liste`, s.scrollHeight > s.clientHeight + 50, `scrollHeight ${s.scrollHeight}, clientHeight ${s.clientHeight}`);
  const headBefore = await metrics(page, head);

  // Mausrad über der Liste
  await page.eval(`document.querySelector(${JSON.stringify(scroller)}).scrollTop = 0`);
  const x = Math.round((s.left + s.right) / 2);
  const y = Math.round(Math.min(s.bottom, s.vh) - 40);
  // Erst ganz zur Ruhe kommen lassen: Ein weiches Mausrad liefe sonst über das Zurücksetzen unten hinweg weiter.
  await scrollAndSettle(page, scroller, () => page.wheel(x, y, 300));
  const wheeled = (await metrics(page, scroller)).scrollTop > 0;
  check(`${label}: scrollt per Mausrad`, wheeled, `scrollTop ${(await metrics(page, scroller)).scrollTop}`);

  // Bild ab / Bild auf, nachdem in die Liste geklickt bzw. der Fokus hineingekommen ist
  await page.eval(`document.querySelector(${JSON.stringify(scroller)}).scrollTop = 0`);
  if (spot) {
    const sp = await metrics(page, spot);
    await page.click(Math.round((sp.left + sp.right) / 2), Math.round((sp.top + sp.bottom) / 2));
  } else {
    const focused = await page.eval(`(() => {
      const list = document.querySelector(${JSON.stringify(scroller)});
      (list.querySelector('button:not([disabled]), input, a[href], [tabindex]') || list).focus({ preventScroll: true });
      return list.contains(document.activeElement);
    })()`);
    check(`${label}: Fokus in der Liste`, focused, await page.eval('document.activeElement?.className || document.activeElement?.tagName'));
  }
  // Bild ab ganz ausrollen lassen, erst dann Bild auf (siehe scrollAndSettle) – geprüft wird weiter genau: mehr als eine
  // halbe Seite hinunter und danach wieder genau oben.
  await scrollAndSettle(page, scroller, () => page.key('PageDown', 'PageDown', 34));
  const paged = (await metrics(page, scroller)).scrollTop > s.clientHeight / 2;
  check(`${label}: scrollt mit Bild ab`, paged, `scrollTop ${(await metrics(page, scroller)).scrollTop}`);
  const ended = paged && (await scrollAndSettle(page, scroller, () => page.key('PageUp', 'PageUp', 33)));
  const top = (await metrics(page, scroller)).scrollTop;
  const focus = await page.eval('document.activeElement?.className || document.activeElement?.tagName');
  const back = paged && top === 0;
  check(`${label}: … und mit Bild auf zurück`, back, back ? '' : `scrollTop ${top}${ended ? '' : ', ohne scrollend'}, Fokus ${focus}`);

  // Ganz nach unten: Kopfzeile steht, letzter Eintrag vollständig zu sehen, die Seite selbst hat sich nicht verschoben
  await page.eval(`(() => { const el = document.querySelector(${JSON.stringify(scroller)}); el.scrollTop = el.scrollHeight; })()`);
  await sleep(100);
  const end = await metrics(page, scroller);
  const headAfter = await metrics(page, head);
  check(`${label}: Kopfzeile bleibt oben stehen`, headBefore && headAfter && headAfter.top === headBefore.top && headAfter.top >= 0, `oben ${headBefore?.top} → ${headAfter?.top}`);
  const l = await metrics(page, last);
  check(
    `${label}: letzter Eintrag ganz zu sehen`,
    l && l.top >= end.top - 0.5 && l.bottom <= Math.min(end.bottom, end.vh) + 0.5,
    l ? `Eintrag ${Math.round(l.top)}–${Math.round(l.bottom)}, Liste ${Math.round(end.top)}–${Math.round(end.bottom)}, Fenster ${end.vh}` : last,
  );
  const app = await metrics(page, '.app');
  // Am Computer beginnt die Seite unter der eigenen Titelleiste (titlebar.js, --titlebar-h).
  const tb = await titlebarHeight(page);
  check(`${label}: Seite selbst nicht verschoben`, app.top === tb && app.bottom <= app.vh + 0.5, `.app ${Math.round(app.top)}–${Math.round(app.bottom)}`);
  // Bildschirmfoto ganz unten, z. B. „gruppeninfo-820x560.png“
  await page.shot(shots, label.replace('×', 'x').replace(/[^\wäöüß]+/gi, '-').toLowerCase());
}

/** Das Eingabefeld des offenen Gesprächs bleibt neben der Leiste im Fenster. */
async function checkComposer(page, label) {
  const c = await metrics(page, '#composer');
  check(`${label}: Eingabefeld daneben bleibt im Fenster`, c && c.bottom <= c.vh + 0.5 && c.top < c.vh, c ? `${Math.round(c.top)}–${Math.round(c.bottom)} bei ${c.vh}` : 'fehlt');
  // Schmales Gespräch zwischen den Leisten: Kopfzeile und Eingabefeld dürfen nicht über die Leiste ragen (verdeckten
  // sonst deren Ende bzw. Schließen-Knopf und schluckten dort Klicks und Mausrad) – Treffertest an ihrem Rand.
  const covered = await page.eval(`(() => {
    const panel = document.getElementById('panel');
    const r = panel.getBoundingClientRect();
    const close = panel.querySelector('.panel-head .icon-btn').getBoundingClientRect();
    const points = [[close.left + 2, (close.top + close.bottom) / 2], [(close.left + close.right) / 2, (close.top + close.bottom) / 2]];
    for (const y of [r.top + 100, (r.top + r.bottom) / 2, r.bottom - 30, r.bottom - 4]) for (const dx of [2, 40, 120, 200]) points.push([r.left + dx, y]);
    return points.filter(([x, y]) => !panel.contains(document.elementFromPoint(x, y))).map(([x, y]) => \`\${Math.round(x)},\${Math.round(y)}: \${document.elementFromPoint(x, y)?.className}\`);
  })()`);
  check(`${label}: Gespräch verdeckt die Leiste nicht`, covered.length === 0, covered.slice(0, 4).join(' | '));
  const send = await page.eval(`(() => {
    const b = document.querySelector('#composer .send').getBoundingClientRect();
    const c = document.getElementById('conversation').getBoundingClientRect();
    return { ok: b.left >= c.left && b.right <= c.right + 0.5, at: \`\${Math.round(b.left)}–\${Math.round(b.right)} in \${Math.round(c.left)}–\${Math.round(c.right)}\` };
  })()`);
  check(`${label}: Senden-Knopf passt ins Gespräch`, send.ok, send.at);
}

async function openInfo(page, chat, ready) {
  await page.eval(`closePanel(); openChat(${JSON.stringify(chat)})`);
  await waitFor(`Chat ${chat} offen`, () => page.eval(`S.open === ${JSON.stringify(chat)} && !!document.querySelector('#composer')`));
  await page.eval("openPanel('info')");
  await waitFor(`Info zu ${chat}`, () => page.eval(ready));
}

/** Leiste rechts (Info, Suche, Markierte, Geplante, Nachrichteninfo) bzw. Seitenleiste links samt Kopfzeile. */
const PANEL = { box: '#panel', head: '#panel .panel-head', scroller: '#panel .panel-body' };
/** Erster Klick auf den Knopf öffnet sein Menü, der zweite schließt es (Umschalter wie bei WhatsApp am Computer). */
async function menuToggles(page) {
  const buttons = {
    '⋮ der Chatliste': [".side-head .icon-btn:last-child", '.menu.main-menu'],
    '⋮ im Gesprächskopf': ['#conv-menu', '.menu.chat-menu'],
    'Anhang': [".compose-box .icon-btn[title='Anhängen']", '.menu.attach-menu'],
  };
  await page.eval("document.querySelector('#chat-list .chat-row').click()");
  await waitFor('offener Chat', () => page.eval("!!document.querySelector('#conv-menu') && !!document.querySelector('.compose-box')"));
  for (const [label, [button, menu]] of Object.entries(buttons)) {
    const click = `document.querySelector(${JSON.stringify(button)}).click()`;
    await page.eval(click);
    const opened = await page.eval(`!!document.querySelector(${JSON.stringify(menu)})`);
    await page.eval(click);
    // Ein schließendes Menü blendet noch kurz aus (.leaving) – es zählt nicht mehr als offen.
    const closed = await page.eval("!document.querySelector('.menu:not(.leaving), .popover:not(.leaving)')");
    await page.eval(click);
    const again = await page.eval(`!!document.querySelector(${JSON.stringify(menu)})`);
    check(`${label}: Klick öffnet, nächster Klick schließt, dritter öffnet wieder`, opened && closed && again, `${opened} / ${closed} / ${again}`);
    await page.eval('closeFloating()');
  }
}

/** Der gewählte Filter der Chatliste übersteht ein Neuladen (localStorage), danach wieder „Alle“. */
async function filterRemembered(page) {
  const pick = (label) => page.eval(`[...document.querySelectorAll('.filters button')].find((b) => b.textContent === '${label}').click()`);
  const on = () => page.eval("document.querySelector('.filters button.on')?.textContent");
  await pick('Gruppen');
  await page.send('Page.reload');
  await waitFor('verbunden nach dem Neuladen', () => page.eval('S.app?.connected === true && !!document.querySelector(".filters button.on")'), 15000);
  check('Filter der Chatliste übersteht ein Neuladen', (await on()) === 'Gruppen', await on());
  await pick('Alle');
  await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 50"));
}

const SIDE = { box: '#sidebar', head: '#sidebar .side-head' };

async function round(page, width, height, shots) {
  const size = `${width}×${height}`;
  await page.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
  await page.eval("S.sideMode = 'chats'; renderSidebar()");
  await sleep(150);

  // ------------------------------------------------------------ Leiste rechts
  await openInfo(page, 'g1', "document.querySelectorAll('#panel .member-row').length >= 60");
  await checkComposer(page, `Gruppeninfo ${size}`);
  await checkScroll(page, `Gruppeninfo ${size}`, { ...PANEL, last: '#panel .panel-body > :last-child', spot: '#panel .info-hero h2' }, shots);
  // Ganz unten (vom Prüfen eben): auch das letzte Mitglied über „Gruppe verlassen“ ist ganz zu sehen.
  const lastMember = await page.eval(`(() => {
    const body = document.querySelector('#panel .panel-body');
    const rows = body.querySelectorAll('.member-row');
    const r = rows[rows.length - 1].getBoundingClientRect();
    const b = body.getBoundingClientRect();
    return { text: rows[rows.length - 1].innerText, ok: body.scrollTop > 0 && r.top >= b.top - 0.5 && r.bottom <= Math.min(b.bottom, innerHeight) + 0.5, at: \`scrollTop \${Math.round(body.scrollTop)}, Zeile \${Math.round(r.top)}–\${Math.round(r.bottom)}, Liste \${Math.round(b.top)}–\${Math.round(b.bottom)}\` };
  })()`);
  check(`Gruppeninfo ${size}: letztes Mitglied erreichbar`, lastMember.ok, `${lastMember.text.replace(/\n/g, ' ')} (${lastMember.at})`);

  // Schmale Anrufleiste oben (body.has-call-bar): Die Leiste rückt 44 px nach unten und passt trotzdem ins Fenster.
  const bar = await page.eval(`(() => {
    document.body.classList.add('has-call-bar');
    const p = document.getElementById('panel').getBoundingClientRect();
    const body = document.querySelector('#panel .panel-body');
    const r = { top: Math.round(p.top), bottom: Math.round(p.bottom), scrolls: body.scrollHeight > body.clientHeight };
    document.body.classList.remove('has-call-bar');
    return r;
  })()`);
  const tb = await titlebarHeight(page);
  check(`Gruppeninfo ${size} mit Anrufleiste: passt ins Fenster und scrollt`, bar.top === 44 + tb && bar.bottom <= height && bar.scrolls, `${bar.top}–${bar.bottom}`);

  await openInfo(page, 'aa11', "document.querySelectorAll('#panel .member-row').length >= 30");
  await checkComposer(page, `Kontaktinfo ${size}`);
  await checkScroll(page, `Kontaktinfo ${size}`, { ...PANEL, last: '#panel .panel-body > :last-child', spot: '#panel .info-hero h2' }, shots);

  await openInfo(page, 'bl11', "document.querySelectorAll('#panel .member-row.clickable').length >= 60");
  await checkScroll(page, `Broadcast-Info ${size}`, { ...PANEL, last: '#panel .panel-body > :last-child', spot: '#panel .info-hero h2' }, shots);

  await page.eval("openChat('g1')");
  await waitFor('Gruppe offen', () => page.eval("S.open === 'g1' && S.msgs.some((m) => m.id === 'm3')"));
  await page.eval("openPanel('starred')");
  await waitFor('Markierte rechts', () => page.eval("document.querySelectorAll('#panel .starred-row').length >= 40"));
  await checkScroll(page, `Markierte Nachrichten rechts ${size}`, { ...PANEL, last: '#panel .starred-row:last-child' }, shots);

  await page.eval("openMessageInfo(S.msgs.find((m) => m.id === 'm3'))");
  await waitFor('Nachrichteninfo', () => page.eval("document.querySelectorAll('#panel .msginfo .info-row').length >= 60"));
  await checkComposer(page, `Nachrichteninfo ${size}`);
  await checkScroll(page, `Nachrichteninfo ${size}`, { ...PANEL, last: '#panel .msginfo-card:last-child > :last-child', spot: '#panel .msginfo-head span' }, shots);

  await page.eval("openPanel('search')");
  await page.eval("(() => { const i = document.getElementById('chat-search'); i.value = 'Zelt'; i.dispatchEvent(new Event('input')); })()");
  await waitFor('Suchtreffer', () => page.eval("document.querySelectorAll('#panel .hit').length >= 60"), 4000);
  await checkScroll(page, `Suche im Chat ${size}`, { ...PANEL, scroller: '#panel .search-results', last: '#panel .hit:last-child' }, shots);

  await page.eval("closePanel(); openChat('aa11')");
  await waitFor('Geplante da', () => page.eval("S.open === 'aa11' && (S.scheduled || []).length >= 40"));
  await page.eval("openPanel('scheduled')");
  await waitFor('Geplante rechts', () => page.eval("document.querySelectorAll('#panel .sched-row').length >= 40"));
  await checkScroll(page, `Geplante Nachrichten ${size}`, { ...PANEL, last: '#panel .sched-row:last-child', spot: '#panel .sched-row:first-of-type .sched-row-text' }, shots);
  await page.eval('closePanel()');

  // ------------------------------------------------------------ Seitenleiste
  await checkScroll(page, `Chatliste ${size}`, { ...SIDE, scroller: '#chat-list', last: '#chat-list > :last-child' }, shots);

  await page.eval('showContacts()');
  await waitFor('Kontakte links', () => page.eval("document.querySelectorAll('#contact-list .chat-row').length >= 80"));
  await checkScroll(page, `Neuer Chat (Kontakte) ${size}`, { ...SIDE, scroller: '#contact-list', last: '#contact-list > :last-child' }, shots);

  await page.eval('showStatus()');
  await waitFor('Status links', () => page.eval("document.querySelectorAll('#sidebar .chat-list .chat-row').length >= 40"));
  await checkScroll(page, `Status ${size}`, { ...SIDE, scroller: '#sidebar .chat-list', last: '#sidebar .chat-list > :last-child' }, shots);

  await page.eval('showStarred()');
  await waitFor('Markierte links', () => page.eval("document.querySelectorAll('#sidebar .starred-row').length >= 40"));
  await checkScroll(page, `Markierte Nachrichten links ${size}`, { ...SIDE, scroller: '#sidebar .chat-list', last: '#sidebar .starred-row:last-child' }, shots);
  await page.eval("S.sideMode = 'chats'; renderSidebar()");
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-panel-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47585));
  const debugPort = Number(arg('debug-port', 9443));
  const shots = arg('shots', null);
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
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler: handlerWith(demoHandler()),
      features: { calls: 1, api: 6, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    // Helles Design fest: Ein Wechsel (auch durch Bildschirmfotos) zeichnet alles neu, die Leiste stünde wieder oben.
    await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
    // Unsichtbares Fenster: Fokus vortäuschen, sonst kommen Tasten nicht an.
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    // --slow <Faktor>: Oberfläche gebremst (wie ein ausgelasteter Rechner) – zum Prüfen auf Wackler.
    if (arg('slow', null)) await page.send('Emulation.setCPUThrottlingRate', { rate: Number(arg('slow', null)) });
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await waitFor('Chatliste', () => page.eval("document.querySelectorAll('#chat-list .chat-row').length >= 50"));

    await menuToggles(page);
    await filterRemembered(page);
    await round(page, 1100, 720, shots);
    // Kleinste Fenstergröße (minWidth/minHeight in main.js)
    await round(page, 820, 560, shots);

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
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
