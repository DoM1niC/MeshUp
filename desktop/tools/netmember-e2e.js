'use strict';

/**
 * Ende-zu-Ende-Test: Mitglieder in Gruppen am Computer, ohne echtes Handy (Funktionsstufe 22 und die Mitgliedersuche).
 * Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js) mit einer zusätzlichen Matrix-Gruppe
 * („Projekt“, 40 von 1234 Mitgliedern, ein Gebannter). Geprüft wird über das DevTools-Protokoll:
 *
 *  - Zahl aller Mitglieder (memberCount) statt der Länge der Liste, darunter „… und 1194 weitere Mitglieder“,
 *  - Suchfeld ab 15 Mitgliedern: Name ohne Akzente, Nummer, keine Treffer, Reihenfolge (Admins zuerst),
 *  - Menü am Mitglied: Nachricht, entfernen, bannen (mit Grund) – der Befehl kommt beim Handy an, die Info lädt neu und
 *    behält die Suche; Entbannen; Fehler der Bridge als Hinweis mit ihrer Meldung,
 *  - „Mitglieder hinzufügen“: Kontakte des Netzes bzw. per Kennung; Eingeladene mit „Zurückziehen“,
 *  - MeshUp-Gruppe mit 20 Mitgliedern: Suchfeld auch dort,
 *  - Stufe 60 (Bridge-Link 1.30): Moderatoren – „Zum Moderator machen“/„Als Moderator entfernen“, Kennzeichen „Moderator“,
 *    ein Moderator kann zum Admin werden (und nicht „Als Admin entfernen“),
 *  - ältere Handy-App (Stufe 21): keine Verwaltung, die Liste wie bisher.
 *
 *   node tools/netmember-e2e.js [--dir <absoluter Datenordner>] [--port 47552] [--debug-port 9552] [--shots <Ordner>]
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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netavatar-e2e.js). */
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

const CHAT = 'x:ac8bed5d:projekt';
const ME = 'ab'.repeat(32);
const ghost = (n) => `x:ac8bed5d:matrix:${n}`;

/**
 * Die Matrix-Gruppe, wie DesktopApi sie liefert (Stufe 22): Ich bin Admin, 40 Mitglieder der Liste (von 1234), Dora
 * gebannt. Die Befehle ändern den Stand – wie die Bridge, die danach ein neues net.chat schickt.
 */
class NetGroup {
  constructor() {
    const first = ['Carl', 'José', 'Zoë', 'Jürgen', 'Mia', 'Noah', 'Lea', 'Ben', 'Emma', 'Paul', 'Lina', 'Finn', 'Ida', 'Tim', 'Ella', 'Jan', 'Nora', 'Leo', 'Ava', 'Max'];
    this.members = [{ key: ME, name: 'Anna', me: true, admin: true, mentionName: 'Anna', detail: null }];
    this.members.push({ key: ghost('chef'), name: 'Chefin', me: false, admin: true, mentionName: 'Chefin', detail: '@chefin:example.org' });
    for (let i = 0; i < 38; i++) {
      const name = `${first[i % first.length]} ${String.fromCharCode(65 + Math.floor(i / first.length))}.`;
      const detail = i === 3 ? '+49 170 1234567' : `@user${i}:example.org`;
      this.members.push({ key: ghost(`u${i}`), name, me: false, admin: false, mentionName: name, detail });
    }
    this.banned = [{ key: ghost('dora'), name: 'Dora', detail: '@dora:example.org' }];
    this.invited = [{ key: ghost('ina'), name: 'Ina Eingeladen' }];
    this.memberCount = 1234;
    // Stufe 60: Moderatoren (Matrix, Bridge-Link 1.30) – memberActions mit promote/demote/moderator/unmoderator.
    this.mods = false;
    this.commands = [];
    this.denyKick = null;
    this.candidates = [
      { key: ghost('eva'), name: 'Eva Neu', about: '@eva:example.org', avatarId: null },
      { key: ghost('olaf'), name: 'Olaf Neu', about: '@olaf:example.org', avatarId: null },
    ];
  }

  chat(now) {
    return { id: CHAT, title: 'Projekt (Matrix)', group: true, network: 'matrix', netLabel: 'Matrix', netKind: 'group', peerKey: null, avatarId: null, lastText: 'Carl: Hallo', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: now - 60000, unread: 0, muted: false, pinned: true, favorite: false, online: false, status: null, typing: false };
  }

  info(api) {
    const modern = api >= 22;
    return {
      group: true,
      network: 'matrix',
      netLabel: 'Matrix',
      netKind: 'group',
      title: 'Projekt (Matrix)',
      avatarId: null,
      active: true,
      disappearing: 0,
      phones: [],
      identifiers: [],
      security: 'Nachrichten in Matrix-Chats sind nur auf dem Weg zwischen MeshUp und der Bridge verschlüsselt.',
      memberCount: this.memberCount,
      ...(modern
        ? {
            memberActions: ['kick', 'ban', 'unban', 'invite', 'revoke', ...(this.mods && api >= 60 ? ['promote', 'demote', 'moderator', 'unmoderator'] : [])],
            reason: true,
            banned: this.banned.map((b) => ({ ...b })),
            invited: this.invited.map((m) => ({ ...m })),
          }
        : {}),
      members: this.members.map((m) => ({ ...m, avatarId: null })),
    };
  }

  /** „netMember“ wie DesktopApi.netMember: Antwort erst mit dem neuen Stand. */
  async command(req) {
    this.commands.push({ member: req.member ?? null, identifier: req.identifier ?? null, action: req.action, reason: req.reason ?? null });
    await sleep(250);
    const i = this.members.findIndex((m) => m.key === req.member);
    switch (req.action) {
      case 'kick':
        // Einladung zurückziehen: „kick“ an einem Eingeladenen.
        if (this.invited.some((m) => m.key === req.member)) {
          this.invited = this.invited.filter((m) => m.key !== req.member);
          return {};
        }
        if (this.denyKick) throw Object.assign(new Error(this.denyKick), { code: 'MEMBER_FAILED' });
        if (i < 0) throw Object.assign(new Error('Die Person ist nicht (mehr) in der Gruppe'), { code: 'MEMBER_FAILED' });
        this.members.splice(i, 1);
        this.memberCount--;
        return {};
      case 'ban': {
        if (i < 0) throw Object.assign(new Error('Die Person ist nicht (mehr) in der Gruppe'), { code: 'MEMBER_FAILED' });
        const [m] = this.members.splice(i, 1);
        this.banned.push({ key: m.key, name: m.name, detail: m.detail });
        this.memberCount--;
        return {};
      }
      case 'unban': {
        const j = this.banned.findIndex((b) => b.key === req.member);
        if (j < 0) throw Object.assign(new Error('Nicht gebannt'), { code: 'MEMBER_FAILED' });
        this.banned.splice(j, 1);
        return {};
      }
      case 'invite': {
        const c = this.candidates.find((x) => x.key === req.member);
        const name = c?.name ?? req.identifier;
        if (!name) throw Object.assign(new Error('Ungültige Anfrage'), { code: 'BAD_REQUEST' });
        this.members.push({ key: c?.key ?? ghost(String(req.identifier).replace(/\W/g, '')), name, me: false, admin: false, mentionName: name, detail: c?.about ?? req.identifier });
        this.memberCount++;
        return {};
      }
      // Stufe 60: Rollen wie die Bridge (Matrix): Admin 100, Moderator 50 (admin: true mit moderator: true).
      case 'promote':
      case 'demote':
      case 'moderator':
      case 'unmoderator': {
        if (i < 0) throw Object.assign(new Error('Die Person ist nicht (mehr) in der Gruppe'), { code: 'MEMBER_FAILED' });
        const m = this.members[i];
        const role = { promote: [true, false], demote: [false, false], moderator: [true, true], unmoderator: [false, false] }[req.action];
        m.admin = role[0];
        if (role[1]) m.moderator = true;
        else delete m.moderator;
        return {};
      }
      default:
        throw Object.assign(new Error('Ungültige Anfrage'), { code: 'BAD_REQUEST' });
    }
  }
}

/** MeshUp-Gruppe „Schweden 2026“ mit 20 Mitgliedern – Suchfeld auch dort. */
function bigMeshGroup(info) {
  const extra = Array.from({ length: 16 }, (_, i) => ({ key: (i + 16).toString(16).padStart(2, '0').repeat(32), name: `Mitglied ${i + 1}`, about: null, admin: false, anonymous: false, me: false, avatarId: null, mentionName: `Mitglied ${i + 1}`, detail: null }));
  return { ...info, members: [...info.members, ...extra] };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-netmember-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47552));
  const debugPort = Number(arg('debug-port', 9552));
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
    const group = new NetGroup();
    const mentionChats = [];
    let api = 22;
    const handler = async (req) => {
      if (req.t === 'open' && req.chat === CHAT) return { chat: CHAT, messages: [] };
      if (req.t === 'more' && req.chat === CHAT) return { chat: CHAT, messages: [] };
      if (req.t === 'chatInfo' && req.chat === CHAT) return group.info(api);
      if (req.t === 'netMember' && req.chat === CHAT) return group.command(req);
      if (req.t === 'netMemberCandidates' && req.chat === CHAT) {
        const taken = new Set([...group.members.map((m) => m.key), ...group.banned.map((b) => b.key)]);
        return { contacts: group.candidates.filter((c) => !taken.has(c.key)), phone: false, byId: true, idHint: '@name:server' };
      }
      if (req.t === 'mentionChat' && req.chat === CHAT) {
        mentionChats.push(req.member);
        return { chat: 'aa11' };
      }
      const r = await demo(req);
      if (req.t === 'chatInfo' && req.chat === 'g1') return bigMeshGroup(r);
      if (req.t === 'chats') return { chats: [group.chat(Date.now()), ...r.chats] };
      return r;
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 22, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    check('Handy meldet Stufe 22', (await page.eval('S.app?.phoneApi')) === 22, String(await page.eval('S.app?.phoneApi')));

    const rows = () => page.eval("[...document.querySelectorAll('#panel .member-list > .member-row:not([hidden]) .member-body > div:first-child')].map((e) => e.textContent)");
    const panelText = () => page.eval("document.getElementById('panel')?.textContent || ''");
    const search = (q) =>
      page.eval(`(() => { const i = document.querySelector('#panel .member-search input'); i.value = ${JSON.stringify(q)}; i.dispatchEvent(new Event('input')); return true; })()`);
    const toastText = () => page.eval("document.getElementById('toast')?.textContent || ''");

    await page.eval(`openChat('${CHAT}')`);
    await page.eval("openPanel('info')");
    await waitFor('Netz-Info offen', async () => (await rows()).length === 40, 8000);
    const text = await panelText();
    check('Zahl aller Mitglieder statt der Länge der Liste', /1234 Mitglieder/.test(text), text.match(/\d+ Mitglieder/g)?.join(', '));
    check('Hinweis „… und 1194 weitere Mitglieder“', /… und 1194 weitere Mitglieder/.test(text));
    check('Suchfeld „Mitglieder suchen“ ab 15 Mitgliedern', (await page.eval("document.querySelector('#panel .member-search input')?.placeholder")) === 'Mitglieder suchen');
    check('„Mitglieder hinzufügen“ für Admins', /Mitglieder hinzufügen/.test(text));
    check('Gebannte mit „Entbannen“', /Gebannt \(1\)/.test(text) && /Dora/.test(text) && /Entbannen/.test(text));
    const firstRows = await rows();
    check('Reihenfolge: ich, dann Admins, dann nach Namen', firstRows[0] === 'Du' && firstRows[1] === 'Chefin', firstRows.slice(0, 3).join(', '));
    await page.shot(shots, 'netmember-01-info');

    // Suche: ohne Akzente, nach Nummer, ohne Treffer – während der Suche kein „… weitere“.
    await search('jose');
    check('Suche ohne Akzente: „jose“ findet „José“', (await rows()).every((n) => n.startsWith('José')) && (await rows()).length >= 1, (await rows()).join(', '));
    check('Während der Suche kein „… weitere“', await page.eval("document.querySelector('#panel .member-more')?.hidden === true"));
    await search('170 123');
    check('Suche nach Nummer', (await rows()).length === 1, (await rows()).join(', '));
    await search('chef');
    check('Suche in der Kennung bzw. im Namen', (await rows()).join() === 'Chefin', (await rows()).join(', '));
    await search('zzz');
    check('Keine Treffer: „Keine Mitglieder gefunden“', (await rows()).length === 0 && (await page.eval("!document.querySelector('#panel .member-none').hidden")));
    await search('a');
    const withA = await rows();
    check('Treffer bleiben in der Reihenfolge (ich, dann Admins)', withA[0] === 'Du' && withA[1] === 'Chefin' && withA.length > 5, withA.slice(0, 3).join(', '));
    await search('');
    check('Leere Suche: alle wieder da', (await rows()).length === 40);
    await page.shot(shots, 'netmember-02-suche');

    // Menü am Mitglied: Nachricht, entfernen, bannen.
    const openMenu = (name) =>
      page.eval(`(() => { const r = [...document.querySelectorAll('#panel .member-row')].find((x) => x.querySelector('.member-body > div')?.textContent === ${JSON.stringify(name)}); r.click(); return [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent); })()`);
    const items = await openMenu('Carl A.');
    check('Menü: Nachricht an, entfernen, bannen', items.join('|') === 'Nachricht an Carl A.|Aus der Gruppe entfernen|Bannen', items.join('|'));
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Nachricht an Carl A.').click()");
    await waitFor('Chat mit dem Mitglied', () => mentionChats.length === 1, 4000).catch(() => false);
    check('„Nachricht an …“ fragt nach dem Einzelchat (mentionChat)', mentionChats[0] === ghost('u0'), String(mentionChats[0]));
    check('… und öffnet ihn', await waitFor('Einzelchat offen', () => page.eval("S.open === 'aa11'"), 4000).catch(() => false));
    await page.eval(`openChat('${CHAT}')`);
    await page.eval("openPanel('info')");
    await waitFor('Netz-Info wieder offen', async () => (await rows()).length === 40, 8000);

    // Bannen mit Grund, während die Suche steht: Die Info lädt neu und behält die Suche.
    await search('mia');
    await openMenu('Mia A.');
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Bannen').click()");
    const dialogTitle = await waitFor('Rückfrage', () => page.eval("document.querySelector('.dialog h3')?.textContent"), 3000);
    check('Rückfrage „Mia A. bannen?“ mit Erklärung', dialogTitle === 'Mia A. bannen?' && /bis du den Bann aufhebst/.test(await page.eval("document.querySelector('.dialog')?.textContent")), dialogTitle);
    check('Grund-Feld (Matrix)', await page.eval("document.querySelector('.dialog input')?.placeholder === 'Grund (optional)'"));
    await page.eval("(() => { const i = document.querySelector('.dialog input'); i.value = 'Spam'; [...document.querySelectorAll('.dialog .buttons button')].at(-1).click(); return true; })()");
    const spinner = await waitFor('Kreis am Mitglied', () => page.eval("!!document.querySelector('#panel .member-row.busy .spinner')"), 1500).catch(() => false);
    check('Kreis am Mitglied, solange es läuft', spinner);
    await waitFor('neuer Stand', async () => /Gebannt \(2\)/.test(await panelText()), 6000).catch(() => false);
    check('Befehl beim Handy: ban mit Grund', JSON.stringify(group.commands.at(-1)) === JSON.stringify({ member: ghost('u4'), identifier: null, action: 'ban', reason: 'Spam' }), JSON.stringify(group.commands.at(-1)));
    check('Nach dem Bannen: unter „Gebannt“, nicht mehr bei den Mitgliedern', /Gebannt \(2\)/.test(await panelText()) && !(await rows()).includes('Mia A.'));
    check('Suche bleibt nach dem Neuladen stehen', (await page.eval("document.querySelector('#panel .member-search input')?.value")) === 'mia');
    check('Zahl aller nach dem Bannen: 1233', /1233 Mitglieder/.test(await panelText()));
    await page.shot(shots, 'netmember-03-gebannt');

    // Entbannen.
    await page.eval("[...document.querySelectorAll('#panel .member-row')].find((r) => r.textContent.includes('Dora')).querySelector('button').click()");
    await waitFor('Dora entbannt', async () => !/Dora/.test(await panelText()), 6000).catch(() => false);
    check('Entbannen: Befehl unban, Dora nicht mehr gebannt', group.commands.at(-1)?.action === 'unban' && group.commands.at(-1)?.member === ghost('dora') && !/Dora/.test(await panelText()));

    // Eingeladene (Matrix): Einladung zurückziehen = kick am Eingeladenen.
    check('Eingeladene: „Eingeladen (1)“ mit „Zurückziehen“', /Eingeladen \(1\)/.test(await panelText()) && /Ina Eingeladen/.test(await panelText()) && /Zurückziehen/.test(await panelText()));
    await page.eval("[...document.querySelectorAll('#panel .member-row')].find((r) => r.textContent.includes('Ina Eingeladen')).querySelector('button').click()");
    await waitFor('Einladung zurückgezogen', async () => !/Ina Eingeladen/.test(await panelText()), 6000).catch(() => false);
    check('Zurückziehen: kick an der Eingeladenen, Abschnitt weg', group.commands.at(-1)?.action === 'kick' && group.commands.at(-1)?.member === ghost('ina') && !/Eingeladen \(/.test(await panelText()));

    // Fehler der Bridge: Hinweis mit ihrer Meldung.
    await search('');
    group.denyKick = 'Nur Admins der Gruppe können Mitglieder entfernen';
    await openMenu('Noah A.');
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Aus der Gruppe entfernen').click()");
    const kickTitle = await waitFor('Rückfrage entfernen', () => page.eval("document.querySelector('.dialog h3')?.textContent"), 3000);
    check('Rückfrage „Noah A. aus „Projekt (Matrix)“ entfernen?“', kickTitle === 'Noah A. aus „Projekt (Matrix)“ entfernen?', kickTitle);
    await page.eval("[...document.querySelectorAll('.dialog .buttons button')].at(-1).click()");
    const toast = await waitFor('Hinweis', async () => {
      const t = await toastText();
      return /Noah A\./.test(t) ? t : null;
    }, 5000).catch(() => toastText());
    check('Fehler als Hinweis mit der Meldung der Bridge', toast === 'Noah A. konnte nicht entfernt werden: Nur Admins der Gruppe können Mitglieder entfernen', toast);
    check('Nach dem Fehler: Noah bleibt, kein Kreis', (await rows()).includes('Noah A.') && !(await page.eval("!!document.querySelector('#panel .member-row.busy')")));
    group.denyKick = null;

    // Mitglieder hinzufügen: Kontakte des Netzes bzw. per Kennung.
    await page.eval("[...document.querySelectorAll('#panel button.member-row.add')].find((b) => b.textContent.includes('Mitglieder hinzufügen')).click()");
    const pick = await waitFor('Auswahl', () => page.eval("document.querySelector('.dialog.pick') ? [...document.querySelectorAll('.dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Auswahl: Kontakte des Netzes ohne Mitglieder', pick.join(',') === 'Eva Neu,Olaf Neu', pick.join(','));
    check('Auswahl: „Per Matrix-ID hinzufügen“', await page.eval("[...document.querySelectorAll('.dialog.pick .pick-actions button')].some((b) => b.textContent === 'Per Matrix-ID hinzufügen')"));
    await page.eval("(() => { const row = [...document.querySelectorAll('.dialog.pick .pick-row')].find((r) => r.textContent.includes('Eva Neu')); row.querySelector('input').click(); document.querySelector('.dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('Eva drin', async () => (await rows()).includes('Eva Neu'), 6000).catch(() => false);
    check('Hinzufügen: invite, Eva in der Liste', group.commands.at(-1)?.action === 'invite' && group.commands.at(-1)?.member === ghost('eva') && (await rows()).includes('Eva Neu'));
    await page.eval("[...document.querySelectorAll('#panel button.member-row.add')].find((b) => b.textContent.includes('Mitglieder hinzufügen')).click()");
    await waitFor('Auswahl wieder', () => page.eval("!!document.querySelector('.dialog.pick')"), 4000);
    await page.eval("[...document.querySelectorAll('.dialog.pick .pick-actions button')].find((b) => b.textContent === 'Per Matrix-ID hinzufügen').click()");
    await waitFor('Eingabe der Kennung', () => page.eval("document.querySelector('.dialog h3')?.textContent === 'Per Matrix-ID hinzufügen'"), 3000);
    await page.eval("(() => { const i = document.querySelector('.dialog input'); i.value = '@gast:example.org'; [...document.querySelectorAll('.dialog .buttons button')].at(-1).click(); return true; })()");
    await waitFor('Gast drin', async () => (await rows()).includes('@gast:example.org'), 6000).catch(() => false);
    check('Per Kennung: invite mit identifier', group.commands.at(-1)?.action === 'invite' && group.commands.at(-1)?.identifier === '@gast:example.org', JSON.stringify(group.commands.at(-1)));
    await page.shot(shots, 'netmember-04-hinzugefuegt');
    await page.eval('closePanel()');

    // MeshUp-Gruppe mit 20 Mitgliedern: Suchfeld auch dort.
    await page.eval("openChat('g1')");
    await page.eval("openPanel('info')");
    await waitFor('Gruppeninfo offen', async () => (await rows()).length === 20, 8000).catch(() => false);
    check('MeshUp-Gruppe: Suchfeld ab 15 Mitgliedern', await page.eval("!!document.querySelector('#panel .member-search input')"));
    await search('mitglied 1');
    const mesh = await rows();
    check('MeshUp-Gruppe: Suche nach Namen', mesh.length === 8 && mesh.every((n) => n.startsWith('Mitglied 1')), mesh.join(', '));
    await search('');
    await page.eval('closePanel()');

    // Stufe 60 (Bridge-Link 1.30, Matrix): Moderatoren ernennen und absetzen, Kennzeichen „Moderator“.
    api = 60;
    group.mods = true;
    await page.eval('S.app.phoneApi = 60');
    await page.eval(`openChat('${CHAT}')`);
    await page.eval("openPanel('info')");
    await waitFor('Netz-Info (Stufe 60)', async () => (await rows()).length > 30, 8000);
    const chefItems = await openMenu('Chefin');
    check('Stufe 60: am Admin „Als Admin entfernen“, kein „Zum Moderator machen“', chefItems.includes('Als Admin entfernen') && !chefItems.includes('Zum Moderator machen'), chefItems.join('|'));
    await page.eval('closeFloating()');
    const carlItems = await openMenu('Carl A.');
    check('Stufe 60: am Mitglied „Zum Admin machen“ und „Zum Moderator machen“', carlItems.includes('Zum Admin machen') && carlItems.includes('Zum Moderator machen') && !carlItems.includes('Als Moderator entfernen'), carlItems.join('|'));
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Zum Moderator machen').click()");
    await waitFor('moderator', () => group.commands.at(-1)?.action === 'moderator', 4000).catch(() => false);
    check('„Zum Moderator machen“: netMember moderator', group.commands.at(-1)?.action === 'moderator' && group.commands.at(-1)?.member === ghost('u0'), JSON.stringify(group.commands.at(-1)));
    const carlChip = () => page.eval("(() => { const r = [...document.querySelectorAll('#panel .member-row')].find((x) => x.querySelector('.member-body > div')?.textContent === 'Carl A.'); return r?.querySelector('.chip')?.textContent || ''; })()");
    check('… Kennzeichen „Moderator“ statt „Admin“', (await waitFor('Chip Moderator', async () => (await carlChip()) === 'Moderator', 6000).catch(() => '')) === true || (await carlChip()) === 'Moderator', await carlChip());
    await page.shot(shots, 'netmember-06-moderator');
    const modItems = await openMenu('Carl A.');
    check('Am Moderator: „Zum Admin machen“, „Als Moderator entfernen“ – kein „Als Admin entfernen“', modItems.includes('Zum Admin machen') && modItems.includes('Als Moderator entfernen') && !modItems.includes('Als Admin entfernen'), modItems.join('|'));
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Als Moderator entfernen').click()");
    await waitFor('unmoderator', () => group.commands.at(-1)?.action === 'unmoderator', 4000).catch(() => false);
    check('„Als Moderator entfernen“: netMember unmoderator', group.commands.at(-1)?.action === 'unmoderator', JSON.stringify(group.commands.at(-1)));
    check('… danach ohne Kennzeichen', await waitFor('ohne Chip', async () => (await carlChip()) === '', 6000).catch(() => false), await carlChip());
    group.mods = false;
    await page.eval('closePanel()');

    // Ältere Handy-App (Stufe 21): keine Verwaltung, die Liste mit Zahl und Suche bleibt.
    api = 21;
    await page.eval('S.app.phoneApi = 21');
    await page.eval(`openChat('${CHAT}')`);
    await page.eval("openPanel('info')");
    await waitFor('Netz-Info (ältere App)', async () => (await rows()).length > 30, 8000);
    const old = await panelText();
    check('Ältere Handy-App: kein „Mitglieder hinzufügen“, keine Gebannten', !/Mitglieder hinzufügen/.test(old) && !/Gebannt/.test(old));
    const oldItems = await openMenu('Carl A.');
    check('Ältere Handy-App: im Menü nur „Nachricht an“', oldItems.join('|') === 'Nachricht an Carl A.', oldItems.join('|'));
    await page.eval('closeFloating()');

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } catch (e) {
    // Bei einem Abbruch: was die Oberfläche dazu meldete.
    if (page?.problems.length) console.error(page.problems.slice(0, 5).join('\n'));
    throw e;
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
