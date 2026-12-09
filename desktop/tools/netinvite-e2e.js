'use strict';

/**
 * Ende-zu-Ende-Test: WhatsApp-Erweiterungen aus Bridge-Link 1.28 am Computer (Funktionsstufe 52, netinvite.js; DesktopNetInvites.kt)
 * ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js, Stufe 52) mit einem WhatsApp-Chat
 * und einer Ankündigungsgruppe, wie DesktopApi sie liefert. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Einladung in eine Gruppe als Karte: Name, „Einladung zur WhatsApp-Gruppe“, Text, „Gültig bis …“, „Beitreten“ – ein Klick
 *    schickt „joinInvite“ {message} und öffnet den Chat der Gruppe; abgelaufene („Abgelaufen“) und eigene („Deine Einladung“)
 *    sind gesperrt; Community: „Einladung zur WhatsApp-Community“,
 *  - Einladungslink im Text: „Gruppe beitreten“ schickt „joinInvite“ {chat, link}, pending → Hinweis „Beitrittsanfrage gestellt …“,
 *  - Einmal-Ansicht nur am Handy: „Einmalansicht“ mit „Nur am Handy in WhatsApp zu öffnen“ bzw. „Von einem anderen Gerät
 *    gesendet“,
 *  - Ankündigungsgruppe mit threadReplies: in der Haupt-Timeline „Nur Admins …“, im Thread die Eingabe.
 *
 *   node tools/netinvite-e2e.js [--dir <absoluter Datenordner>] [--port 47561] [--debug-port 9561] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in viewonce-e2e.js). */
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

const WA_DM = 'x:ac8bed5d:wa-anna';
const WA_CAG = 'x:ac8bed5d:wa-cag';
const WA_JOINED = 'x:ac8bed5d:wa-wandern';
const ROOT_ID = '$ankuendigung';

/** Netz-Chats, wie DesktopApi sie ab Stufe 52 liefert (netCaps mit inviteLinks, threadReplies an der Ankündigungsgruppe). */
function netChats(now, joined = false) {
  const base = (id, title, extra) => ({
    id,
    title,
    group: false,
    network: 'whatsapp',
    netLabel: 'WhatsApp',
    netKind: 'dm',
    peerKey: null,
    avatarId: null,
    lastText: 'Hallo',
    lastKind: 0,
    lastOutgoing: false,
    lastStatus: 3,
    lastTime: now - 60000,
    unread: 0,
    muted: false,
    pinned: true,
    favorite: false,
    online: false,
    status: null,
    typing: false,
    active: true,
    netCaps: {
      reply: true, react: true, edit: true, delete: true, images: true, videos: true, audio: true, voice: true, files: true, typing: true, thread: true,
      joinInvite: true, inviteLinks: ['https://chat.whatsapp.com/'],
    },
    ...extra,
  });
  const chats = [
    base(WA_DM, 'Anna (WhatsApp)', { readOnly: false }),
    base(WA_CAG, 'Sportverein', { group: true, netKind: 'group', announce: true, defaultSub: true, readOnly: true, writeNotice: 'admins', threadReplies: true }),
  ];
  if (joined) chats.push(base(WA_JOINED, 'Wandergruppe', { group: true, netKind: 'group', readOnly: false, lastTime: now }));
  return chats;
}

/** Eine Nachricht, wie DesktopApi sie liefert. */
function msg(id, o) {
  return {
    id, outgoing: false, sender: 'Anna', senderKey: 'x:ac8bed5d:whatsapp:@anna', kind: 0, text: '', time: Date.now(), status: 3, deleted: false, forwarded: false,
    system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o,
  };
}

/** Nachrichten des WhatsApp-Chats, wie DesktopApi sie ab Stufe 52 liefert. */
function dmMessages(now) {
  const invite = (o) => ({ name: 'Wandergruppe', parent: false, caption: 'Wir wandern am Samstag!', expiresAt: now + 7 * 24 * 3600000, expired: false, joinable: true, image: false, ...o });
  return [
    msg('$inv', { text: 'Einladung zur WhatsApp-Gruppe „Wandergruppe“\nWir wandern am Samstag!', time: now - 50000, netInvite: invite() }),
    msg('$inv-alt', { text: 'Einladung zur WhatsApp-Gruppe „Alte Gruppe“', time: now - 40000, netInvite: invite({ name: 'Alte Gruppe', caption: null, expiresAt: now - 3600000, expired: true, joinable: false }) }),
    msg('$inv-comm', { text: 'Einladung zur WhatsApp-Community „Sportverein“', time: now - 35000, netInvite: invite({ name: 'Sportverein', parent: true, caption: null, expiresAt: null, joinable: true }) }),
    msg('$inv-own', { outgoing: true, sender: 'Du', senderKey: 'me', text: 'Einladung zur WhatsApp-Gruppe „Familie“', time: now - 30000, netInvite: invite({ name: 'Familie', caption: null, joinable: false }) }),
    msg('$vo', { text: 'Einmalansicht – nur am Handy in WhatsApp zu öffnen', time: now - 20000, viewOnceElsewhere: true }),
    msg('$vo-own', { outgoing: true, sender: 'Du', senderKey: 'me', text: 'Einmalansicht von einem anderen Gerät gesendet', time: now - 15000, viewOnceElsewhere: true }),
    msg('$link', { text: 'Komm in unsere Gruppe: https://chat.whatsapp.com/AbCdEf123', time: now - 10000 }),
  ];
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netinvite-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47561));
  const debugPort = Number(arg('debug-port', 9561));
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
    const demo = demoHandler();
    const now = Date.now();
    let joined = false;
    const joins = [];
    const rootMessage = msg(ROOT_ID, { sender: 'Vorstand', senderKey: 'x:ac8bed5d:whatsapp:@vorstand', text: 'Sommerfest am 1. Juli!', time: now - 90000 });
    const handler = async (req) => {
      if ((req.t === 'open' || req.t === 'more') && req.chat === WA_DM) return { chat: req.chat, messages: req.t === 'open' ? dmMessages(now) : [] };
      if ((req.t === 'open' || req.t === 'more') && req.chat === WA_CAG) return { chat: req.chat, messages: req.t === 'open' ? [rootMessage] : [] };
      if ((req.t === 'open' || req.t === 'more') && req.chat === WA_JOINED) return { chat: req.chat, messages: [] };
      if (req.t === 'thread' && req.chat === WA_CAG) return { messages: [], rootMessage };
      if (req.t === 'threadClose') return {};
      if (req.t === 'threads' && (req.chat === WA_CAG || req.chat === WA_DM)) return { threads: [] };
      if (req.t === 'joinInvite') {
        joins.push(req);
        if (req.link) return { pending: true };
        joined = true;
        phone.send({ t: 'event', e: 'chats', chats: [...netChats(now, true), ...(await demo({ t: 'chats' })).chats] });
        return { chat: WA_JOINED };
      }
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [...netChats(now, joined), ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 52, appVersion: '0.1.sim52' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 52'), 15000);
    await waitFor('Ladebildschirm weg', () => page.eval("!document.getElementById('boot') && S.chats.length > 0"), 15000);
    await page.eval('MeshMotion.setEnabled(false)');

    const open = async (chat) => {
      await page.eval(`openChat(${JSON.stringify(chat)})`);
      await waitFor(`Chat ${chat} offen`, () => page.eval(`S.open === ${JSON.stringify(chat)} && !!document.getElementById('composer')?.firstChild`));
    };
    const cards = () =>
      page.eval(`[...document.querySelectorAll('.net-invite-card')].map((c) => ({
        id: c.getAttribute('data-invite'),
        title: c.querySelector('.card-title')?.textContent,
        sub: c.querySelector('.card-sub')?.textContent,
        caption: c.querySelector('.net-invite-caption')?.textContent ?? null,
        until: c.querySelector('.net-invite-until')?.textContent ?? null,
        button: c.querySelector('.net-invite-join')?.textContent,
        disabled: !!c.querySelector('.net-invite-join')?.disabled,
      }))`);

    // --- Einladungen als Karte
    await open(WA_DM);
    const got = await waitFor('Karten', async () => {
      const c = await cards();
      return c.length === 4 ? c : null;
    });
    const by = Object.fromEntries(got.map((c) => [c.id, c]));
    const inv = by.$inv;
    check('Karte: Name, Art und Text', inv?.title === 'Wandergruppe' && inv.sub === 'Einladung zur WhatsApp-Gruppe' && inv.caption === 'Wir wandern am Samstag!', JSON.stringify(inv));
    check('Karte: „Gültig bis …“ und „Beitreten“', /^Gültig bis /.test(inv?.until || '') && inv?.button === 'Beitreten' && !inv.disabled, JSON.stringify(inv));
    const old = by['$inv-alt'];
    check('Abgelaufen: Hinweis und gesperrt', old?.until === 'Abgelaufen – bitte um eine neue Einladung' && old.button === 'Abgelaufen' && old.disabled, JSON.stringify(old));
    const comm = by['$inv-comm'];
    check('Community: „Einladung zur WhatsApp-Community“ ohne Ablauf', comm?.sub === 'Einladung zur WhatsApp-Community' && comm.until === null && !comm.disabled, JSON.stringify(comm));
    const own = by['$inv-own'];
    check('Eigene Einladung: „Deine Einladung“, gesperrt', own?.button === 'Deine Einladung' && own.disabled, JSON.stringify(own));

    // --- Einmal-Ansicht nur am Handy
    const vo = await page.eval(`[...document.querySelectorAll('.view-once.elsewhere')].map((v) => [v.querySelector('.vo-label')?.textContent, v.querySelector('.vo-sub')?.textContent])`);
    check('Einmalansicht empfangen: nur am Handy', JSON.stringify(vo[0]) === JSON.stringify(['Einmalansicht', 'Nur am Handy in WhatsApp zu öffnen']), JSON.stringify(vo));
    check('Einmalansicht eigene: anderes Gerät', JSON.stringify(vo[1]) === JSON.stringify(['Einmalansicht', 'Von einem anderen Gerät gesendet']), JSON.stringify(vo));
    await page.shot(shots, 'netinvite-desktop-01-karten');
    await page.shot(shots, 'netinvite-desktop-01-karten', true);

    // --- Einladungslink im Text: „Gruppe beitreten“ → pending
    const linkBtn = await page.eval("document.querySelector('.net-invite-link')?.textContent ?? null");
    check('Einladungslink: „Gruppe beitreten“ unter dem Text', linkBtn === 'Gruppe beitreten', String(linkBtn));
    await page.eval("document.querySelector('.net-invite-link').click()");
    await waitFor('joinInvite mit Link', () => joins.some((j) => j.link));
    const jl = joins.find((j) => j.link);
    check('joinInvite {chat, link}', jl.chat === WA_DM && jl.link === 'https://chat.whatsapp.com/AbCdEf123', JSON.stringify(jl));
    const note = await waitFor('Hinweis Beitrittsanfrage', () => page.eval("(document.getElementById('toast')?.textContent || '').includes('Beitrittsanfrage') ? document.getElementById('toast').textContent : null"));
    check('pending: „Beitrittsanfrage gestellt …“', /Beitrittsanfrage gestellt/.test(note), note);

    // --- „Beitreten“ öffnet den Chat der Gruppe
    await page.eval(`document.querySelector('.net-invite-card[data-invite="$inv"] .net-invite-join').click()`);
    await waitFor('joinInvite mit Nachricht', () => joins.some((j) => j.message));
    check('joinInvite {message}', joins.find((j) => j.message)?.message === '$inv', JSON.stringify(joins));
    const opened = await waitFor('Chat der Gruppe offen', () => page.eval(`S.open === ${JSON.stringify(WA_JOINED)}`)).catch(() => false);
    check('Nach dem Beitritt ist der Chat der Gruppe offen', opened === true);

    // --- Ankündigungsgruppe: Haupt-Timeline Hinweis, Thread Eingabe
    const composer = () =>
      page.eval(`(() => {
        const box = document.getElementById('composer');
        const bar = box?.querySelector('.community-locked-bar');
        return { notice: bar ? bar.textContent : null, input: !!box?.querySelector('#input') };
      })()`);
    await open(WA_CAG);
    let c = await composer();
    check('Ankündigungsgruppe: in der Haupt-Timeline „Nur Admins …“', c.notice === 'Nur Admins können Nachrichten senden' && !c.input, JSON.stringify(c));
    await page.eval(`openThread(${JSON.stringify(WA_CAG)}, ${JSON.stringify(ROOT_ID)}, { compose: true })`);
    c = await waitFor('Eingabe im Thread', async () => {
      const s = await composer();
      return s.input ? s : null;
    }).catch(() => composer());
    check('Ankündigungsgruppe: im Thread die Eingabe (Kommentar)', c.input && c.notice === null, JSON.stringify(c));
    await page.shot(shots, 'netinvite-desktop-02-thread');
    await page.eval('closeThread()');
    c = await waitFor('Hinweis nach dem Thread', async () => {
      const s = await composer();
      return s.notice ? s : null;
    }).catch(() => composer());
    check('Zurück in der Haupt-Timeline: wieder der Hinweis', c.notice === 'Nur Admins können Nachrichten senden', JSON.stringify(c));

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
