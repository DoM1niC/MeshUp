'use strict';

/**
 * Ende-zu-Ende-Test: Profilbilder in WhatsApp-Gruppen am Computer, ohne echtes Handy (Fehlerbericht „Schweden 2026“ – in
 * der Gruppeninfo standen bei Tom, Max und Steven nur Initialen). Startet MeshUp unsichtbar und koppelt ein simuliertes
 * Handy (phone-sim.js) mit einer zusätzlichen WhatsApp-Gruppe. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Absender im Verlauf: Bild aus senderAvatarId (Kontakt im Netz, kein Einzelchat), ohne Bild die Initialen,
 *  - Sprachnachricht in der Gruppe: Bild des Absenders an der Blase,
 *  - Gruppeninfo: Teilnehmer mit Bild (members mit avatarId und key), das eigene, ohne Bild die Initialen,
 *  - ältere Handy-App (ohne die Felder): weiter Initialen, keine Fehler.
 *
 *   node tools/netavatar-e2e.js [--dir <absoluter Datenordner>] [--port 47548] [--debug-port 9548] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netrich-e2e.js). */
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

  async shot(dir, name) {
    if (!dir) return;
    await sleep(250);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

/** Kleines PNG (4×4, einfarbig) je Bild – das Handy schickt Profilbilder als Bytes (Anfrage „avatar“). */
function png(rgb) {
  const zlib = require('node:zlib');
  const crcTable = Array.from({ length: 256 }, (_, n) => {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    return c >>> 0;
  });
  const crc = (buf) => {
    let c = 0xffffffff;
    for (const b of buf) c = crcTable[(c ^ b) & 0xff] ^ (c >>> 8);
    return (c ^ 0xffffffff) >>> 0;
  };
  const chunk = (type, data) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type), data]);
    const sum = Buffer.alloc(4);
    sum.writeUInt32BE(crc(body));
    return Buffer.concat([len, body, sum]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(4, 0);
  ihdr.writeUInt32BE(4, 4);
  ihdr[8] = 8;
  ihdr[9] = 2;
  const raw = Buffer.concat(Array.from({ length: 4 }, () => Buffer.from([0, ...rgb, ...rgb, ...rgb, ...rgb])));
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]).toString('base64');
}

const IMAGES = { 'grp.jpg': png([30, 120, 200]), 'tom.jpg': png([200, 60, 60]), 'max.jpg': png([60, 160, 60]), 'me.jpg': png([220, 180, 40]) };

/** Die WhatsApp-Gruppe, wie DesktopApi sie liefert – [modern] = mit Bildern der Teilnehmer und Absender. */
function netGroup(now, modern) {
  const min = 60000;
  const tom = 'x:ac8bed5d:whatsapp:lid-152321115852933';
  const max = 'x:ac8bed5d:whatsapp:lid-125744059527177';
  const steven = 'x:ac8bed5d:whatsapp:lid-26963838279911';
  const extra = (o) => (modern ? o : {});
  const msg = (id, o) => ({ id, outgoing: false, kind: 0, text: '', time: now - 10 * min, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  return {
    chat: { id: 'x:ac8bed5d:schweden', title: 'Schweden 2026 (WhatsApp)', group: true, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'group', peerKey: null, avatarId: 'grp.jpg', lastText: 'Steven: Lul.', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - min, unread: 0, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false },
    messages: [
      msg('w1', { sender: 'Tom Kälkert', senderKey: tom, text: 'Wer nimmt das Zelt mit?', time: now - 9 * min, ...extra({ senderAvatarId: 'tom.jpg' }) }),
      msg('w2', { sender: 'Max', senderKey: max, text: 'Ich!', time: now - 8 * min, ...extra({ senderAvatarId: 'max.jpg' }) }),
      msg('w3', { sender: 'Max', senderKey: max, kind: 3, time: now - 7 * min, voice: { ms: 4200, waveform: null, played: false, heard: false, radio: false, ready: true }, ...extra({ senderAvatarId: 'max.jpg' }) }),
      msg('w4', { sender: 'Steven Burghardt', senderKey: steven, text: 'Lul. Nehm mit das ganze Ding', time: now - 6 * min }),
    ],
    info: {
      group: true,
      network: 'whatsapp',
      netLabel: 'WhatsApp',
      netKind: 'group',
      title: 'Schweden 2026 (WhatsApp)',
      avatarId: 'grp.jpg',
      active: true,
      disappearing: 0,
      phones: [],
      identifiers: [],
      security: 'Nachrichten in WhatsApp-Chats sind nur auf dem Weg zwischen MeshUp und der Bridge verschlüsselt.',
      members: [
        { name: 'Anna', admin: true, me: true, ...extra({ key: 'ab'.repeat(32), avatarId: 'me.jpg' }) },
        { name: 'Tom Kälkert', admin: false, me: false, ...extra({ key: tom, avatarId: 'tom.jpg' }) },
        { name: 'Max', admin: false, me: false, ...extra({ key: max, avatarId: 'max.jpg' }) },
        { name: 'Steven Burghardt', admin: false, me: false, ...extra({ key: steven, avatarId: null }) },
      ],
    },
  };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netavatar-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47548));
  const debugPort = Number(arg('debug-port', 9548));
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
    let modern = true;
    const group = () => netGroup(Date.now(), modern);
    const handler = async (req) => {
      const g = group();
      if (req.t === 'avatar') {
        const data = IMAGES[req.avatarId];
        if (!data) throw new Error('Bild nicht gefunden');
        return { data, mime: 'image/png' };
      }
      if (req.t === 'open' && req.chat === g.chat.id) return { chat: req.chat, messages: g.messages };
      if (req.t === 'more' && req.chat === g.chat.id) return { chat: req.chat, messages: [] };
      if (req.t === 'chatInfo' && req.chat === g.chat.id) return g.info;
      const r = await demo(req);
      if (req.t === 'chats') return { chats: [g.chat, ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 15, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    const id = group().chat.id;
    await page.eval(`openChat('${id}')`);
    await waitFor('Gruppe offen', () => page.eval("!!document.querySelector('.msg[data-id=\"w4\"]')"));

    const gutterImg = (mid) => page.eval(`!!document.querySelector('.msg[data-id="${mid}"] .gutter .avatar img')`);
    const gutterText = (mid) => page.eval(`document.querySelector('.msg[data-id="${mid}"] .gutter .avatar')?.textContent || ''`);
    const tomShown = await waitFor('Bild an Toms Nachricht', () => gutterImg('w1'), 5000).catch(() => false);
    check('Absender im Verlauf: Bild des Kontakts im Netz (ohne Einzelchat)', tomShown);
    check('Absender ohne Bild: Initialen', !(await gutterImg('w4')) && (await gutterText('w4')) === 'SB', await gutterText('w4'));
    const voiceShown = await waitFor('Bild an Max’ Sprachnachricht', () => page.eval("!!document.querySelector('.msg[data-id=\"w3\"] .v-photo .avatar img')"), 5000).catch(() => false);
    check('Sprachnachricht in der Gruppe: Bild des Absenders an der Blase', voiceShown);
    await page.shot(shots, 'netavatar-desktop-01-verlauf');

    await page.eval("openPanel('info')");
    await waitFor('Gruppeninfo offen', () => page.eval("document.querySelectorAll('.member-row').length === 4"));
    const rows = () =>
      page.eval("[...document.querySelectorAll('.member-row')].map((r) => [r.querySelector('.member-body')?.textContent || '', !!r.querySelector('.avatar img'), r.querySelector('.avatar')?.textContent || ''])");
    const withImages = await waitFor('Bilder der Teilnehmer', async () => {
      const list = await rows();
      return list.filter(([, img]) => img).length >= 3 ? list : null;
    }, 5000).catch(async () => rows());
    const row = (name) => withImages.find(([n]) => n === name);
    check('Gruppeninfo: Tom mit Bild', row('Tom Kälkert')?.[1], JSON.stringify(row('Tom Kälkert')));
    check('Gruppeninfo: Max mit Bild', row('Max')?.[1], JSON.stringify(row('Max')));
    check('Gruppeninfo: eigenes Bild bei „Du“', row('Du')?.[1], JSON.stringify(row('Du')));
    check('Gruppeninfo: Steven ohne Bild mit Initialen', row('Steven Burghardt') && !row('Steven Burghardt')[1] && row('Steven Burghardt')[2] === 'SB', JSON.stringify(row('Steven Burghardt')));
    await page.shot(shots, 'netavatar-desktop-02-gruppeninfo');
    await page.eval('closePanel()');

    // Ältere Handy-App: weder senderAvatarId noch Bilder in members – wie bisher Initialen, ohne Fehler.
    modern = false;
    await page.eval("openChat(S.chats.find((c) => !c.network)?.id)");
    await sleep(300);
    await page.eval(`openChat('${id}')`);
    await waitFor('Gruppe wieder offen', () => page.eval("!!document.querySelector('.msg[data-id=\"w1\"]')"));
    await sleep(500);
    check('Ältere Handy-App: Absender mit Initialen', !(await gutterImg('w1')) && (await gutterText('w1')) === 'TK', await gutterText('w1'));
    await page.eval("openPanel('info')");
    await waitFor('Gruppeninfo offen (ältere App)', () => page.eval("document.querySelectorAll('.member-row').length === 4"));
    await sleep(300);
    const old = await rows();
    check('Ältere Handy-App: Teilnehmer mit Initialen', old.every(([, img]) => !img) && old.find(([n]) => n === 'Tom Kälkert')?.[2] === 'TK', JSON.stringify(old));
    await page.eval('closePanel()');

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
