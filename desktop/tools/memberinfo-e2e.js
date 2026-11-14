'use strict';

/**
 * Ende-zu-Ende-Test: Info zu einem Gruppenmitglied am Computer (Funktionsstufe 26, „memberInfo“) – wie „Info anzeigen“ in
 * der App, ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit einer
 * zusätzlichen WhatsApp-Gruppe („Familie“). Geprüft wird über das DevTools-Protokoll mit echten Mausklicks:
 *
 *  - MeshUp-Gruppe als Admin: Menü am Mitglied beginnt mit „Info anzeigen“, die Info steht rechts (Name, Kurzkennung,
 *    Nachricht und Anrufe, gemeinsame Gruppen, Blockieren), ohne dass ein Chat entsteht; „Zurück“ zur Gruppeninfo mit
 *    Suche und Scrollstand,
 *  - ohne Admin: ein Klick auf das Mitglied öffnet gleich die Info; ich und anonyme Mitglieder bleiben ohne,
 *  - im Verlauf: Name und Bild am Absender öffnen die Info, ebenso eine Erwähnung,
 *  - „Nachricht“: vorhandener Einzelchat direkt, sonst über „mentionChat“,
 *  - WhatsApp-Gruppe: ohne Verwaltung gleich die Info (Plakette, Nummer, Info-Text, nur „Nachricht“), mit Verwaltung im Menü
 *    neben „Nachricht an …“,
 *  - Chatwechsel und Esc, ältere Handy-App (Stufe 21): wie bisher Chat mit der Person samt Info,
 *  - hell und dunkel (Bildschirmfotos mit --shots).
 *
 *   node tools/memberinfo-e2e.js [--dir <absoluter Datenordner>] [--port 47571] [--debug-port 9571] [--shots <Ordner>]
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

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in mention-e2e.js). */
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
    this.dark = false;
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

  /** Echter Mausklick mitten auf das Element zum Selektor (bzw. dessen Ausdruck). */
  async click(selectorOrExpr) {
    const expr = selectorOrExpr.startsWith('(') ? selectorOrExpr : `document.querySelector(${JSON.stringify(selectorOrExpr)})`;
    const { x, y } = await this.eval(`(() => { const el = ${expr}; el.scrollIntoView({ block: 'center', behavior: 'instant' }); const r = el.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 }; })()`);
    await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none', buttons: 0 });
    await sleep(30);
    await this.send('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', buttons: 1, clickCount: 1 });
    await this.send('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', buttons: 0, clickCount: 1 });
  }

  async key(key, code, keyCode) {
    const base = { key, code, windowsVirtualKeyCode: keyCode, nativeVirtualKeyCode: keyCode };
    await this.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', ...base });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
  }

  async emulate(dark) {
    this.dark = dark;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
  }

  /** Bildschirmfoto der Leiste rechts nach dir/name(-dunkel).png. */
  async shot(dir, name) {
    if (!dir) return;
    await sleep(300);
    const area = await this.eval("(() => { const r = document.getElementById('panel').getBoundingClientRect(); return { x: r.x, y: r.y, width: r.width, height: r.height }; })()");
    const r = await this.send('Page.captureScreenshot', { format: 'png', clip: { scale: 1, ...area } });
    fs.writeFileSync(path.join(dir, `${name}${this.dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

const ME = 'ab'.repeat(32);
const STEVEN = 'c3'.repeat(32);
const TOM = 'd4'.repeat(32);
const GAST = 'e5'.repeat(32);
const NET = 'x:ac8bed5d:wa-familie';
const GERDA = 'x:ac8bed5d:wa-gerda';
const BEN = 'x:ac8bed5d:wa-ben';
/** Schreibt in der Gruppe, steht aber nicht in der (gekürzten) Mitgliederliste – wie in großen Gruppen. */
const ELLI = 'x:ac8bed5d:wa-elliptic';
/** Im Simulator tragen die Nachrichten der Gruppe die IDs der Einzelchats als Absender – das Handy schickt Schlüssel. */
const SENDER_KEYS = { cc33: STEVEN, dd44: TOM };

/** Die WhatsApp-Gruppe „Familie“ wie DesktopApi.netChatInfo bzw. memberInfo (Stufe 26) sie liefert. */
class Family {
  constructor() {
    this.admin = false;
    // So lange braucht „chatInfo“ – große Gruppen laden auf dem Handy erst Bilder nach.
    this.infoDelay = 0;
    this.members = [
      { key: ME, name: 'Anna', me: true, admin: false, mentionName: 'Anna', detail: null },
      { key: GERDA, name: 'Oma Gerda', me: false, admin: true, mentionName: 'Oma Gerda', detail: '+49 151 2345678' },
      { key: BEN, name: 'Onkel Ben', me: false, admin: false, mentionName: 'Onkel Ben', detail: '+49 160 9876543' },
    ];
  }

  chat(now) {
    return { id: NET, title: 'Familie', group: true, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'group', peerKey: null, avatarId: null, lastText: 'Oma Gerda: Kuchen ist fertig', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 120000, unread: 0, muted: false, pinned: false, favorite: false, online: false, status: null, typing: false };
  }

  messages(now) {
    const msg = (id, sender, senderKey, text, time) => ({ id, outgoing: false, sender, senderKey, kind: 0, text, time, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [] });
    return [msg('f1', 'Oma Gerda', GERDA, 'Kuchen ist fertig 🍰', now - 180000), msg('f2', 'elliptic', ELLI, 'i never said "no benefit".', now - 120000)];
  }

  async info() {
    if (this.infoDelay) await sleep(this.infoDelay);
    return {
      group: true,
      network: 'whatsapp',
      netLabel: 'WhatsApp',
      netKind: 'group',
      title: 'Familie',
      avatarId: null,
      active: true,
      disappearing: 0,
      phones: [],
      identifiers: [],
      security: 'Nachrichten in WhatsApp-Chats sind nur auf dem Weg zwischen MeshUp und der Bridge verschlüsselt.',
      memberCount: this.members.length,
      memberActions: this.admin ? ['kick', 'ban'] : [],
      members: this.members.map((m) => ({ ...m, avatarId: null })),
    };
  }

  /** Wie DesktopApi.memberInfo: Mitglieder, dazu Absender aus dem Netz, die nicht in der Liste stehen (allowedNetSender). */
  memberInfo(member) {
    const m = member === ELLI ? { key: ELLI, name: 'elliptic', detail: '@elliptic:matrix.org' } : this.members.find((x) => x.key === member && !x.me);
    if (!m) throw Object.assign(new Error('Nicht erlaubt'), { code: 'NOT_ALLOWED' });
    return {
      group: false,
      network: 'whatsapp',
      netLabel: 'WhatsApp',
      title: m.name,
      avatarId: null,
      about: m.key === GERDA ? 'Backe gern' : null,
      aboutAt: m.key === GERDA ? Date.UTC(2026, 3, 2) : 0,
      business: null,
      lastSeen: 0,
      status: m.key === GERDA ? 'online' : null,
      phones: [m.detail],
      identifiers: [m.detail],
      chat: null,
    };
  }
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-memberinfo-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  fs.rmSync(path.join(dir, 'data'), { recursive: true, force: true });
  const port = Number(arg('port', 47571));
  const debugPort = Number(arg('debug-port', 9571));
  const shots = arg('shots', null) && path.resolve(arg('shots'));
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
    const demo = demoHandler();
    demo.addMentionDemo();
    const family = new Family();
    const asked = [];
    const netMentionChats = [];
    // Große Gruppe (ab 15 Mitgliedern mit Suchfeld): „Zurück“ bringt Suche und Scrollstand wieder.
    let big = false;
    const extra = Array.from({ length: 16 }, (_, i) => ({ key: (i + 16).toString(16).padStart(2, '0').repeat(32), name: `Mitglied ${i + 1}`, mentionName: `Mitglied ${i + 1}`, detail: null, about: null, admin: false, anonymous: false, me: false, avatarId: null }));
    const handler = async (req) => {
      if (req.t === 'memberInfo' || req.t === 'mentionChat' || req.t === 'startChat') asked.push({ t: req.t, chat: req.chat ?? null, member: req.member ?? req.key ?? null });
      if (req.chat === NET) {
        if (req.t === 'open') return { chat: NET, messages: family.messages(Date.now()) };
        if (req.t === 'more' || req.t === 'read') return req.t === 'more' ? { chat: NET, messages: [] } : {};
        if (req.t === 'chatInfo') return family.info();
        if (req.t === 'memberInfo') return family.memberInfo(req.member);
        if (req.t === 'mentionChat') {
          netMentionChats.push(req.member);
          return { chat: 'aa11' };
        }
      }
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [family.chat(Date.now()), ...r.chats] };
      if (req.t === 'chatInfo' && req.chat === 'g1' && big) return { ...r, members: [...r.members, ...extra] };
      if ((req.t === 'open' || req.t === 'more') && req.chat === 'g1') {
        const list = r.messages.map((m) => ({ ...m, senderKey: SENDER_KEYS[m.senderKey] ?? m.senderKey }));
        // Ein anonymes Mitglied schreibt (nur „open“: die neueste Seite).
        if (req.t === 'open') list.push({ ...list.at(-1), id: 'gast1', sender: 'Gast', senderKey: GAST, text: 'Hallo von mir', time: Date.now() - 1000, mentions: null, reactions: [] });
        return { ...r, messages: list };
      }
      return r;
    };
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler, features: { calls: 1, api: 26, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 860, deviceScaleFactor: 1, mobile: false });
    await page.emulate(false);
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.chatsLoaded === true'), 15000);
    check('Handy meldet Stufe 26', (await page.eval('S.app?.phoneApi')) === 26, String(await page.eval('S.app?.phoneApi')));

    const state = () =>
      page.eval(`(() => {
        const panel = document.getElementById('panel');
        const body = panel?.querySelector('.member-info');
        return {
          open: S.open,
          panel: S.panel,
          head: panel?.querySelector('.panel-head h3')?.textContent ?? null,
          back: !!panel?.querySelector('.panel-head .icon-btn[aria-label="Zurück"]'),
          name: body?.querySelector('.info-hero h2')?.textContent ?? null,
          id: body?.querySelector('.info-id:not(.net)')?.textContent ?? null,
          pills: body ? [...body.querySelectorAll('.info-pill')].map((b) => b.textContent + (b.disabled ? ' (aus)' : '')) : [],
          text: body?.textContent ?? '',
          loading: !!panel?.querySelector('.spinner'),
          menu: [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent),
        };
      })()`);
    const rowOf = (name) => `([...document.querySelectorAll('#panel .member-row')].find((x) => x.querySelector('.member-body > div')?.textContent === ${JSON.stringify(name)}))`;
    const rowClickable = (name) => page.eval(`(() => { const r = ${rowOf(name)}; return !!r && r.classList.contains('clickable'); })()`);
    const memberShown = (key) => waitFor(`Info zu ${key.slice(0, 8)}`, async () => {
      const s = await state();
      return s.panel === 'member' && !s.loading && (await page.eval(`document.querySelector('#panel .member-info')?.dataset.key`)) === key ? s : null;
    });
    // Die Leiste steht still: Was nachlädt (etwa „Medien, Links und Doks“), schiebt die Zeilen sonst noch, nachdem ein Klick
    // seine Stelle gemessen hat.
    const settle = async () => {
      let last = null;
      await waitFor(
        'Leiste steht still',
        async () => {
          const now = await page.eval("JSON.stringify([...document.querySelectorAll('#panel .member-row')].map((r) => Math.round(r.getBoundingClientRect().top)))");
          const same = now === last;
          last = now;
          return same;
        },
        5000,
        200,
      );
    };
    const openGroupInfo = async (chat, rows) => {
      await page.eval(`openChat(${JSON.stringify(chat)})`);
      await page.eval("openPanel('info')");
      await waitFor('Gruppeninfo', async () => (await page.eval("document.querySelectorAll('#panel .member-list > .member-row').length")) === rows, 8000);
      await settle();
    };
    const rowTop = (name) => page.eval(`Math.round(${rowOf(name)}.getBoundingClientRect().top)`);
    const askedSince = (n) => asked.slice(n);

    // ------------------------------------------------------------ MeshUp-Gruppe als Admin: Menü mit „Info anzeigen“
    await openGroupInfo('g1', 4);
    check('Ich („Du“) bin nicht anklickbar', !(await rowClickable('Du')));
    let n = asked.length;
    await page.click(rowOf('Steven'));
    let s = await waitFor('Menü am Mitglied', async () => ((await state()).menu.length ? state() : null), 3000);
    check('Admin: Menü am Mitglied beginnt mit „Info anzeigen“', s.menu.join('|') === 'Info anzeigen|Zum Admin machen|Aus der Gruppe entfernen', s.menu.join('|'));
    await page.click("([...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Info anzeigen'))");
    s = await memberShown(STEVEN);
    check('„Info anzeigen“: Info in der Leiste rechts, der Gruppenchat bleibt offen', s.open === 'g1' && s.head === 'Kontaktinfo' && s.back, JSON.stringify({ open: s.open, head: s.head }));
    check('Name und Kurzkennung', s.name === 'Steven Burghardt' && s.id.replace(/ /g, '') === STEVEN.slice(0, 16).toUpperCase(), `${s.name} · ${s.id}`);
    check('Nachricht, Sprach- und Videoanruf', s.pills.join('|') === 'Nachricht|Sprachanruf|Videoanruf', s.pills.join('|'));
    check('Gemeinsame Gruppen und Blockieren', /1 gemeinsame Gruppe/.test(s.text) && /Schweden 2026/.test(s.text) && /Blockieren/.test(s.text), s.text.slice(0, 200));
    check('Gefragt wird „memberInfo“ – kein Chat wird angelegt', askedSince(n).map((a) => `${a.t}:${a.chat}:${a.member?.slice(0, 4)}`).join() === `memberInfo:g1:${STEVEN.slice(0, 4)}`, JSON.stringify(askedSince(n)));
    await page.shot(shots, 'mitglied-01-info');

    // „Zurück“ zur Gruppeninfo – Suche und Scrollstand bleiben (bei vier Mitgliedern ohne Suchfeld: der Scrollstand).
    await page.click('#panel .panel-head .icon-btn');
    await waitFor('Gruppeninfo wieder da', async () => (await state()).panel === 'info' && (await page.eval("document.querySelectorAll('#panel .member-list > .member-row').length")) === 4, 5000);
    check('„Zurück“ führt zur Gruppeninfo', (await state()).head === 'Gruppeninfo', (await state()).head);

    // ------------------------------------------------------------ Ohne Admin: gleich die Info; anonyme Mitglieder ohne
    demo.setGroupAdmin(false);
    demo.setAnonymousMember({ key: GAST, name: 'Gast' });
    await openGroupInfo('g1', 5);
    check('Anonymes Mitglied ist nicht anklickbar', !(await rowClickable('Gast')));
    check('Tastatur: anklickbare Zeilen sind fokussierbar', (await page.eval(`${rowOf('Steven')}.tabIndex`)) === 0);
    n = asked.length;
    await page.click(rowOf('Tom'));
    s = await memberShown(TOM);
    check('Ohne Admin: Klick auf das Mitglied öffnet gleich die Info (kein Menü)', s.menu.length === 0 && s.name === 'Tom Kälkert', JSON.stringify({ menu: s.menu, name: s.name }));
    check('Info-Text des Kontakts', /Zelt!/.test(s.text));

    // „Nachricht“ ohne Einzelchat: über „mentionChat“ (das Handy legt ihn erst jetzt an).
    await page.click("([...document.querySelectorAll('#panel .info-pill')].find((b) => b.textContent === 'Nachricht'))");
    await waitFor('Chat mit Tom', async () => (await page.eval('S.open')) === TOM, 4000).catch(() => false);
    check('„Nachricht“ ohne Einzelchat legt ihn über „mentionChat“ an und öffnet ihn', (await page.eval('S.open')) === TOM && askedSince(n).some((a) => a.t === 'mentionChat' && a.member === TOM), JSON.stringify(askedSince(n)));

    // ------------------------------------------------------------ Im Verlauf: Name und Bild am Absender, Erwähnung
    await page.eval("openChat('g1')");
    await page.eval('closePanel()');
    await waitFor('Verlauf', () => page.eval('!!document.querySelector(\'.msg[data-id="m2"] .sender[data-member]\')'), 8000);
    check('Name am Absender trägt den Schlüssel des Mitglieds', (await page.eval('document.querySelector(\'.msg[data-id="m2"] .sender\').dataset.member')) === TOM);
    check('… mit Hand-Zeiger', (await page.eval('getComputedStyle(document.querySelector(\'.msg[data-id="m2"] .sender\')).cursor')) === 'pointer');
    await page.click('.msg[data-id="m2"] .sender');
    s = await memberShown(TOM);
    check('Klick auf den Namen am Absender öffnet die Info', s.name === 'Tom Kälkert' && s.open === 'g1');
    await page.click('.msg[data-id="m4"] .gutter .avatar[data-member]');
    s = await memberShown(STEVEN);
    check('Klick auf das Bild am Absender öffnet die Info', s.name === 'Steven Burghardt' && s.open === 'g1');
    n = asked.length;
    await page.click('.msg[data-id="mn1"] .mention[role="link"][data-mention="' + STEVEN + '"]');
    await sleep(300);
    s = await memberShown(STEVEN);
    check('Klick auf eine Erwähnung öffnet die Info statt des Chats', s.open === 'g1' && askedSince(n).every((a) => a.t === 'memberInfo'), JSON.stringify(askedSince(n)));
    // „Nachricht“ mit vorhandenem Einzelchat: direkt, ohne Anfrage.
    n = asked.length;
    await page.click("([...document.querySelectorAll('#panel .info-pill')].find((b) => b.textContent === 'Nachricht'))");
    await waitFor('Chat mit Steven', async () => (await page.eval('S.open')) === 'cc33', 4000).catch(() => false);
    check('„Nachricht“ mit vorhandenem Einzelchat öffnet ihn direkt', (await page.eval('S.open')) === 'cc33' && askedSince(n).length === 0, JSON.stringify(askedSince(n)));
    check('Nach dem Chatwechsel zeigt die Leiste nicht mehr die Mitgliederinfo', (await page.eval('S.panel')) !== 'member', String(await page.eval('S.panel')));

    // Anonymer Absender, Mitgliederliste noch nicht geladen: Das Handy lehnt ab – Bild, Name und ein Hinweis bleiben stehen.
    await page.eval("openChat('g1')");
    await page.eval('mentionPeopleCache.clear()');
    await page.eval('closePanel()');
    await waitFor('Nachricht des Gasts', () => page.eval('!!document.querySelector(\'.msg[data-id="gast1"] .sender[data-member]\')'), 8000);
    await page.click('.msg[data-id="gast1"] .sender');
    s = await waitFor('Hinweis', async () => ((await state()).text.includes('keine weiteren Infos') ? state() : null), 4000).catch(() => state());
    check('Lehnt das Handy ab (anonym): Name und Hinweis statt leerer Leiste', s.panel === 'member' && s.name === 'Gast' && /keine weiteren Infos/.test(s.text), s.text.slice(0, 120));
    // Jetzt ist die Liste da: Ein zweiter Klick öffnet bei anonymen Mitgliedern gar nichts mehr.
    await page.eval('closePanel()');
    await waitFor('Liste geladen', () => page.eval("!!mentionPeopleNow('g1')"), 4000);
    await page.click('.msg[data-id="gast1"] .sender');
    await sleep(300);
    check('… mit geladener Liste bleibt es bei anonymen Mitgliedern still', (await page.eval('S.panel')) === null, String(await page.eval('S.panel')));

    // ------------------------------------------------------------ WhatsApp-Gruppe
    await openGroupInfo(NET, 3);
    n = asked.length;
    await page.click(rowOf('Oma Gerda'));
    s = await memberShown(GERDA);
    check('WhatsApp-Gruppe ohne Verwaltung: Klick öffnet gleich die Info', s.menu.length === 0 && s.name === 'Oma Gerda', JSON.stringify({ menu: s.menu, name: s.name }));
    check('Plakette „über WhatsApp“, Nummer, online, Info-Text', /über WhatsApp/.test(s.text) && /\+49 151 2345678/.test(s.text) && /online/.test(s.text) && /Backe gern/.test(s.text), s.text.slice(0, 200));
    check('Bei Kontakten im Netz nur „Nachricht“ (keine Kurzkennung, kein Blockieren)', s.pills.join('|') === 'Nachricht' && s.id === null && !/Blockieren/.test(s.text), s.pills.join('|'));
    check('Gefragt wird „memberInfo“ mit der ID im Netz', askedSince(n).some((a) => a.t === 'memberInfo' && a.chat === NET && a.member === GERDA), JSON.stringify(askedSince(n)));
    await page.shot(shots, 'mitglied-02-whatsapp');
    await page.click('#panel .panel-head .icon-btn');
    await waitFor('Netz-Info wieder da', async () => (await state()).panel === 'info', 5000);
    family.admin = true;
    await openGroupInfo(NET, 3);
    await page.click(rowOf('Onkel Ben'));
    s = await waitFor('Menü am Mitglied', async () => ((await state()).menu.length ? state() : null), 3000);
    check('Mit Verwaltung: „Info anzeigen“ neben „Nachricht an …“', s.menu.join('|') === 'Nachricht an Onkel Ben|Info anzeigen|Aus der Gruppe entfernen|Bannen', s.menu.join('|'));
    await page.click("([...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Info anzeigen'))");
    s = await memberShown(BEN);
    check('… und öffnet die Info', s.name === 'Onkel Ben' && /\+49 160 9876543/.test(s.text));
    await page.eval('closePanel()');
    await waitFor('Verlauf der WhatsApp-Gruppe', () => page.eval('!!document.querySelector(\'.msg[data-id="f1"] .sender[data-member]\')'), 8000);
    await page.click('.msg[data-id="f1"] .sender');
    s = await memberShown(GERDA);
    check('WhatsApp-Gruppe: Klick auf den Absender öffnet die Info', s.name === 'Oma Gerda');
    // Absender, der nicht in der Mitgliederliste steht (große Gruppe), dazu eine langsame Liste: Die Leiste öffnet sofort.
    family.infoDelay = 3000;
    await page.eval('mentionPeopleCache.clear()');
    await page.eval('closePanel()');
    await page.click('.msg[data-id="f2"] .sender');
    await sleep(400);
    const quick = await state();
    check('Klick öffnet die Leiste sofort, ohne auf die Mitgliederliste zu warten', quick.panel === 'member' && quick.name === 'elliptic', JSON.stringify({ panel: quick.panel, name: quick.name }));
    s = await memberShown(ELLI);
    check('Absender außerhalb der (gekürzten) Mitgliederliste: Info vom Handy', s.name === 'elliptic' && /@elliptic:matrix\.org/.test(s.text), s.text.slice(0, 120));
    family.infoDelay = 0;
    check('Die Info legt auch im Netz keinen Chat an', netMentionChats.length === 0, netMentionChats.join());

    // ------------------------------------------------------------ Esc, Chatwechsel
    await page.key('Escape', 'Escape', 27);
    await waitFor('Leiste zu', async () => (await page.eval('S.panel')) === null, 3000).catch(() => false);
    check('Esc schließt die Info', (await page.eval('S.panel')) === null, String(await page.eval('S.panel')));

    // ------------------------------------------------------------ Große Gruppe: „Zurück“ behält Suche und Scrollstand
    big = true;
    await openGroupInfo('g1', 21);
    await page.eval("(() => { const i = document.querySelector('#panel .member-search input'); i.value = 'mitglied'; i.dispatchEvent(new Event('input')); return true; })()");
    // Wie der Klick selbst: die Zeile in die Mitte (der Klick misst danach nicht neu).
    await page.eval(`${rowOf('Mitglied 9')}.scrollIntoView({ block: 'center', behavior: 'instant' })`);
    await settle();
    const before = await rowTop('Mitglied 9');
    await page.click(rowOf('Mitglied 9'));
    await waitFor('Info zu Mitglied 9', async () => (await state()).panel === 'member', 4000);
    await page.click('#panel .panel-head .icon-btn');
    await waitFor('Gruppeninfo wieder da', async () => (await state()).panel === 'info' && !!(await page.eval("document.querySelector('#panel .member-search input')")), 5000);
    await settle();
    const after = await page.eval("({ q: document.querySelector('#panel .member-search input').value, shown: document.querySelectorAll('#panel .member-list > .member-row:not([hidden])').length, top: document.querySelector('#panel .panel-body').scrollTop })");
    const afterTop = await rowTop('Mitglied 9');
    check('„Zurück“ behält die Suche in der Mitgliederliste', after.q === 'mitglied' && after.shown === 16, JSON.stringify(after));
    check('… und die Stelle: die Zeile steht, wo sie stand', after.top > 0 && Math.abs(afterTop - before) <= 2, `${before} → ${afterTop} (scrollTop ${after.top})`);
    await page.eval('closePanel()');
    await page.eval("openPanel('info')");
    await waitFor('Gruppeninfo neu', async () => (await page.eval("document.querySelector('#panel .member-search input')?.value")) === '', 5000).catch(() => false);
    check('Neu geöffnet beginnt die Suche leer', (await page.eval("document.querySelector('#panel .member-search input')?.value")) === '');
    big = false;

    // ------------------------------------------------------------ Dunkel
    await page.emulate(true);
    await openGroupInfo('g1', 5);
    await page.click(rowOf('Steven'));
    s = await memberShown(STEVEN);
    const colors = await page.eval("(() => { const p = document.querySelector('#panel .info-pill'); return { bg: getComputedStyle(document.querySelector('#panel .info-hero')).backgroundColor, text: getComputedStyle(p.querySelector('span')).color }; })()");
    check('Dunkel: Kopf der Info dunkel, Knöpfe lesbar', colors.bg !== 'rgb(255, 255, 255)' && colors.text !== 'rgb(0, 0, 0)', JSON.stringify(colors));
    await page.shot(shots, 'mitglied-01-info');
    await page.emulate(false);

    // ------------------------------------------------------------ Ältere Handy-App (Stufe 21): wie bisher
    await page.eval('S.app.phoneApi = 21');
    await openGroupInfo('g1', 5);
    n = asked.length;
    await page.click(rowOf('Steven'));
    await waitFor('Chat mit Steven', async () => (await page.eval('S.open')) === 'cc33', 5000).catch(() => false);
    s = await state();
    check('Stufe 21: Klick auf das Mitglied öffnet wie bisher seinen Chat samt Info („mentionChat“)', s.open === 'cc33' && s.panel === 'info' && askedSince(n).every((a) => a.t !== 'memberInfo'), JSON.stringify({ open: s.open, panel: s.panel, asked: askedSince(n) }));
    await page.eval('S.app.phoneApi = 26');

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
