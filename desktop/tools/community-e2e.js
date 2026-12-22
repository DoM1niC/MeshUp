'use strict';

/**
 * Ende-zu-Ende-Test: Communitys am Computer (Funktionsstufe 46, communities.js), ohne echtes Handy. Startet MeshUp unsichtbar
 * und koppelt ein simuliertes Handy (phone-sim.js) mit der Beispiel-Community „Sportverein Nord“ (DemoCommunities). Geprüft
 * wird über das DevTools-Protokoll:
 *
 *  - Leiste links: „Communitys“ nach „Anrufe“; die Community selbst steht nicht in der Chatliste, ihre Gruppen schon,
 *  - Übersicht: Kopf mit Name und „Community · 3 Gruppen“, „Ankündigungen“, Gruppen, „Alle ansehen“,
 *  - Seite: Beschreibung, Gruppen laut Bridge mit „Beitreten“ (community join), Esc zurück zur Übersicht,
 *  - Admin: vorhandene Gruppe hinzufügen (link), neue Gruppe mit Kontakten (contacts, createGroup), Gruppe entfernen mit
 *    Rückfrage (unlink), Community bearbeiten (info, Name höchstens 25 Zeichen), neue Community (networks, create),
 *  - „Nur Admins können Nachrichten senden“ statt der Eingabe; Schalter in der Gruppeninfo (settings), am Mitglied „Zum Admin
 *    machen“ bzw. „Als Admin entfernen“ (netMember promote/demote),
 *  - ohne community.v1 der Bridge nur die Anzeige, mit älterer Handy-App (Stufe 45) die Leiste gesperrt.
 *
 *   node tools/community-e2e.js [--dir <absoluter Datenordner>] [--port 47555] [--debug-port 9555] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoCommunities } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in netmember-e2e.js). */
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

const SPACE = DemoCommunities.SPACE;
const ANN = 'x:ac8bed5d:verein-ann';
const VORSTAND = 'x:ac8bed5d:verein-vorstand';
const TRAINING = 'x:ac8bed5d:verein-training';
const GRILL = 'x:ac8bed5d:grillclub';
const LEA = 'x:ac8bed5d:whatsapp:lid-1';
const PAUL = 'x:ac8bed5d:whatsapp:lid-2';

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-community-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47555));
  const debugPort = Number(arg('debug-port', 9555));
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
    const demo = demoHandler(null, null, null, (m) => phone?.send(m));
    const cm = demo.addCommunityDemo();
    const last = (action) => cm.commands.filter((c) => !action || c.action === action).at(-1) || null;
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler: demo,
      features: { calls: 1, api: 46, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    check('Handy meldet Stufe 46', (await page.eval('S.app?.phoneApi')) === 46, String(await page.eval('S.app?.phoneApi')));
    await waitFor('Chatliste', () => page.eval(`!!document.querySelector('#chat-list [data-chat="${TRAINING}"]')`), 8000);

    // Leiste und Chatliste.
    const rail = await page.eval("[...document.querySelectorAll('#rail .rail-btn')].map((b) => b.dataset.section)");
    check('Leiste: „Communitys“ nach „Anrufe“', rail.join(',') === 'chats,status,feed,calls,communities,settings,profile', rail.join(','));
    check('Leiste: Beschriftung „Communitys“', (await page.eval("document.querySelector('.rail-btn[data-section=communities] .rail-label')?.textContent")) === 'Communitys');
    check('Die Community selbst steht nicht in der Chatliste', !(await page.eval(`!!document.querySelector('#chat-list [data-chat="${SPACE}"]')`)) && (await page.eval('S.spaces.length')) === 1);
    check('Ihre Gruppen und Ankündigungen schon', await page.eval(`!!document.querySelector('#chat-list [data-chat="${ANN}"]') && !!document.querySelector('#chat-list [data-chat="${VORSTAND}"]')`));
    const menu = await page.eval("(() => { document.querySelector('.side-head .icon-btn:last-child').click(); const t = document.querySelector('.main-menu')?.textContent || ''; closeFloating(); return t; })()");
    check('Hauptmenü: „Neue Community“', /Neue Community/.test(menu));

    // Übersicht.
    await page.eval("document.querySelector('.rail-btn[data-section=communities]').click()");
    await waitFor('Übersicht', () => page.eval("!!document.querySelector('#community-list .community-card')"), 4000);
    const card = await page.eval("document.querySelector('#community-list .community-card')?.textContent || ''");
    check('Übersicht: Name und „Community · 3 Gruppen“', /Sportverein Nord/.test(card) && /Community · 3 Gruppen/.test(card), card.slice(0, 80));
    const titles = await page.eval("[...document.querySelectorAll('#community-list .community-card .community-chat .title')].map((e) => e.textContent)");
    check('Übersicht: Ankündigungen zuerst, dann die Gruppen', titles.join('|') === 'Ankündigungen|Vorstand|Training', titles.join('|'));
    check('Übersicht: Megafon an den Ankündigungen', await page.eval(`!!document.querySelector('#community-list [data-chat="${ANN}"] .announce-icon')`));
    check('Übersicht: ungelesen an den Ankündigungen', (await page.eval(`document.querySelector('#community-list [data-chat="${ANN}"] .badge')?.textContent`)) === '1');
    check('Übersicht: „Alle ansehen“', /Alle ansehen/.test(card));
    check('Bild der Community als abgerundetes Quadrat', await page.eval("!!document.querySelector('#community-list .community-head .avatar.square')"));
    // Kopf als Zeile: Bild links, Name und „Community · …“ rechts daneben, linksbündig, mittig zum Bild (nicht zentriert
    // darunter – so sah es im Web aus).
    const head = await page.eval(`(() => {
      const h = document.querySelector('#community-list .community-head');
      const av = h.querySelector('.avatar').getBoundingClientRect();
      const name = h.querySelector('.community-name').getBoundingClientRect();
      const cs = getComputedStyle(h);
      return { display: cs.display, align: cs.textAlign, nameLeft: Math.round(name.left), avRight: Math.round(av.right), nameMid: Math.round(name.top + name.height / 2), avTop: Math.round(av.top), avBottom: Math.round(av.bottom) };
    })()`);
    check('Kopf der Community: Name rechts neben dem Bild, auf Höhe des Bildes', head.nameLeft >= head.avRight && head.nameLeft - head.avRight <= 24 && head.nameMid > head.avTop && head.nameMid < head.avBottom, JSON.stringify(head));
    await waitFor('Netze für „Neue Community“', () => last('networks'), 4000).catch(() => false);
    check('„Neue Community“ fragt die Netze ab und ist aktiv', !!last('networks') && (await page.eval("document.querySelector('.community-new')?.disabled === false")));
    await page.eval(`document.querySelector('#community-list [data-chat="${VORSTAND}"]').click()`);
    check('Antippen einer Gruppe öffnet ihren Chat', await waitFor('Chat offen', () => page.eval(`S.open === '${VORSTAND}'`), 3000).catch(() => false));
    await page.shot(shots, 'community-01-uebersicht');

    // Seite der Community.
    await page.eval("[...document.querySelectorAll('#community-list .community-all')][0].click()");
    await waitFor('Seite', () => page.eval("!!document.querySelector('.community-page')"), 3000);
    await waitFor('Gruppen laut Bridge', () => page.eval("!!document.querySelector('.community-page [data-remote=\"120363004@g.us\"]')"), 4000).catch(() => false);
    const pageText = await page.eval("document.querySelector('.community-page')?.textContent || ''");
    check('Seite: Beschreibung und „Gruppen in dieser Community“', /Training, Termine und Fahrten/.test(pageText) && /Gruppen in dieser Community/.test(pageText));
    check('Seite: fragt die Gruppen der Community ab (groups)', last('groups')?.chat === SPACE);
    // Bild der Community groß wie ein Profilbild (openAvatarViewer): nur mit Bild anklickbar, per Klick und Enter.
    const zoom = await page.eval(`(() => {
      const plain = document.querySelector('.community-hero .avatar');
      const before = { role: plain.getAttribute('role'), zoomable: plain.classList.contains('zoomable') };
      const space = S.spaces.find((s) => s.id === '${SPACE}');
      space.avatarId = 'bild-der-community';
      COMM.sig = null;
      renderSidebar();
      const calls = [];
      const real = window.openAvatarViewer;
      window.openAvatarViewer = (id, name) => calls.push([id, name]);
      const av = document.querySelector('.community-hero .avatar');
      av.click();
      av.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      window.openAvatarViewer = real;
      delete space.avatarId;
      COMM.sig = null;
      renderSidebar();
      return { before, role: av.getAttribute('role'), title: av.title, calls };
    })()`);
    check('Seite: Bild ohne Foto nicht anklickbar', zoom.before.role === null && !zoom.before.zoomable, JSON.stringify(zoom.before));
    check('Seite: Bild mit Foto öffnet die Bildansicht (Klick und Enter)', zoom.role === 'button' && zoom.title === 'Foto ansehen' && zoom.calls.length === 2 && zoom.calls.every(([id, name]) => id === 'bild-der-community' && name === 'Sportverein Nord'), JSON.stringify(zoom));
    check('Seite: nicht beigetretene Gruppe nur angezeigt – „am Handy in WhatsApp beitreten“', /Zeltlager 2027/.test(pageText) && /Nicht beigetreten · am Handy in WhatsApp beitreten/.test(pageText) && (await page.eval("!document.querySelector('.community-page .community-join')")));
    check('Seite: Admin sieht „Gruppen hinzufügen“ und „Community bearbeiten“', /Gruppen hinzufügen/.test(pageText) && /Community bearbeiten/.test(pageText));
    await page.shot(shots, 'community-02-seite');
    // Kann das Netz beitreten (canJoin – bei WhatsApp nie), gibt es den Knopf.
    cm.joinable = true;
    await page.eval(`loadCommunityGroups('${SPACE}')`);
    await waitFor('Beitreten', () => page.eval("!!document.querySelector('.community-page .community-join')"), 4000).catch(() => false);
    check('Mit canJoin: „Beitreten“', await page.eval("!!document.querySelector('.community-page .community-join')"));
    await page.eval("document.querySelector('.community-page .community-join').click()");
    await waitFor('Beitritt', () => last('join'), 4000).catch(() => false);
    check('Beitreten: join mit remote und Namen', JSON.stringify(last('join')) === JSON.stringify({ action: 'join', chat: SPACE, remote: '120363004@g.us', name: 'Zeltlager 2027' }), JSON.stringify(last('join')));
    check('… und öffnet den Chat', await waitFor('Chat der Gruppe', () => page.eval("S.open === 'x:ac8bed5d:join-120363004'"), 3000).catch(() => false));
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
    await page.eval(`openCommunity('${SPACE}')`);
    await waitFor('Seite wieder', () => page.eval("!!document.querySelector('.community-page')"), 3000);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
    check('Esc: von der Seite zurück zur Übersicht', await waitFor('Übersicht wieder', () => page.eval("!document.querySelector('.community-page') && !!document.querySelector('#community-list')"), 2000).catch(() => false));
    await page.eval(`openCommunity('${SPACE}')`);
    await waitFor('Seite wieder', () => page.eval("!!document.querySelector('.community-page .community-manage')"), 3000);

    // Vorhandene Gruppe hinzufügen.
    const openAdd = (label) =>
      page.eval(`(() => { document.querySelector('.community-manage .info-action').click(); const b = [...document.querySelectorAll('.menu.community-add-menu button')].find((x) => x.textContent.includes(${JSON.stringify(label)})); b.click(); return true; })()`);
    await openAdd('Vorhandene Gruppe hinzufügen');
    const pick = await waitFor('Auswahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Vorhandene Gruppe: eigene Admin-Gruppe ohne Community', pick.join(',') === 'Grillclub', pick.join(','));
    await page.eval("(() => { document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-row input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('verknüpft', () => last('link'), 4000).catch(() => false);
    check('Hinzufügen: link mit Community und Gruppe', last('link')?.chat === SPACE && last('link')?.group === GRILL, JSON.stringify(last('link')));
    check('… die Auswahl ist zu', await page.eval("document.querySelectorAll('.overlay:not(.leaving) .dialog.pick').length === 0"));
    check('… Grillclub steht in der Community', await waitFor('Grillclub drin', () => page.eval(`!!document.querySelector('.community-page .community-groups [data-chat="${GRILL}"]')`), 4000).catch(() => false));

    // Neue Gruppe erstellen.
    await openAdd('Neue Gruppe erstellen');
    await waitFor('Name der Gruppe', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input')"), 3000);
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Jugend'; i.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    const people = await waitFor('Kontakte', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Neue Gruppe: Kontakte aus dem Netz (contacts)', people.join(',') === 'Lea Vogt,Paul Kern' && last('contacts')?.chat === SPACE, people.join(','));
    await page.eval("(() => { const row = [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-row')].find((r) => r.textContent.includes('Lea Vogt')); row.querySelector('input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('Gruppe erstellt', () => last('createGroup'), 4000).catch(() => false);
    check('Neue Gruppe: createGroup mit Name und Mitgliedern', JSON.stringify(last('createGroup')) === JSON.stringify({ action: 'createGroup', chat: SPACE, name: 'Jugend', members: [LEA] }), JSON.stringify(last('createGroup')));
    check('… steht in der Community', await waitFor('Jugend drin', () => page.eval("[...document.querySelectorAll('.community-page .community-groups .title')].some((e) => e.textContent === 'Jugend')"), 4000).catch(() => false));

    // Gruppe aus der Community entfernen (mit Rückfrage).
    await page.eval(`(() => { document.querySelector('.community-page [data-chat="${GRILL}"] .community-row-menu').click(); [...document.querySelectorAll('.menu.community-group-menu button')][0].click(); return true; })()`);
    const confirm = await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent"), 3000);
    check('Entfernen: Rückfrage „„Grillclub“ aus „Sportverein Nord“ entfernen?“', confirm === '„Grillclub“ aus „Sportverein Nord“ entfernen?', confirm);
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog .buttons button')].at(-1).click()");
    await waitFor('entfernt', () => last('unlink'), 4000).catch(() => false);
    check('Entfernen: unlink', last('unlink')?.group === GRILL && last('unlink')?.chat === SPACE);
    check('… Grillclub nicht mehr in der Community', await waitFor('Grillclub raus', () => page.eval(`!document.querySelector('.community-page [data-chat="${GRILL}"]')`), 4000).catch(() => false));

    // Community bearbeiten: Name höchstens 25 Zeichen (WhatsApp), Beschreibung.
    await page.eval("[...document.querySelectorAll('.community-manage .info-action')][1].click()");
    await waitFor('Bearbeiten', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog h3')?.textContent === 'Community bearbeiten'"), 3000);
    const counted = await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'x'.repeat(40); i.dispatchEvent(new Event('input', { bubbles: true })); return [i.value.length, document.querySelector('.overlay:not(.leaving) .community-dialog .field-counter').textContent]; })()");
    check('Name: höchstens 25 Zeichen, Zähler', counted[0] === 25 && counted[1] === '25/25', counted.join(' '));
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Sportverein Nord e. V.'; i.dispatchEvent(new Event('input', { bubbles: true })); const d = document.querySelector('.overlay:not(.leaving) .community-dialog textarea'); d.value = 'Neue Beschreibung'; d.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    await waitFor('gespeichert', () => last('info'), 4000).catch(() => false);
    check('Bearbeiten: info mit Name und Beschreibung', JSON.stringify(last('info')) === JSON.stringify({ action: 'info', chat: SPACE, name: 'Sportverein Nord e. V.', description: 'Neue Beschreibung' }), JSON.stringify(last('info')));
    check('… neuer Name auf der Seite', await waitFor('Name neu', () => page.eval("document.querySelector('.community-page h2')?.textContent === 'Sportverein Nord e. V.'"), 4000).catch(() => false));
    await page.shot(shots, 'community-03-verwaltet');

    // Stufe 50: Mitglieder sehen und einladen.
    await page.eval(`(() => { S.app.phoneApi = 50; openCommunity('${SPACE}'); return true; })()`);
    const memberRows = () => page.eval("[...document.querySelectorAll('.community-page .community-members .community-member')].map((r) => r.querySelector('.set-title')?.textContent)");
    await waitFor('Mitglieder', async () => (await memberRows()).length === 5, 4000).catch(() => false);
    check('Mitglieder: members abgefragt', last('members')?.chat === SPACE, JSON.stringify(last('members')));
    const mText = await page.eval("document.querySelector('.community-page')?.textContent || ''");
    check('Mitglieder: „214 Mitglieder“, die ersten fünf, „Alle ansehen“', /214 Mitglieder/.test(mText) && (await memberRows()).join('|') === 'Du|Paul Kern|Mara Moder|Bea Brandt|Cem Arslan' && /Alle ansehen/.test(mText), (await memberRows()).join('|'));
    const roles = await page.eval("[...document.querySelectorAll('.community-page .community-members .community-role')].map((e) => e.textContent)");
    check('Mitglieder: Kennzeichen „Admin“ und „Moderator“', roles.join('|') === 'Admin|Admin|Moderator', roles.join('|'));
    check('„Mitglieder einladen“: Kontakte hinzufügen und Einladungslink', /Mitglieder einladen/.test(mText) && /Kontakte hinzufügen/.test(mText) && /Einladungslink/.test(mText));
    await page.shot(shots, 'community-06-mitglieder');
    // Alle ansehen, mit Suche.
    await page.eval("document.querySelector('.community-page .community-members-all').click()");
    const allRows = () => page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-members-all-list .community-member')].length");
    check('Alle ansehen: alle sieben', (await waitFor('Liste', async () => (await allRows()) === 7, 3000).catch(() => false)) === true, String(await allRows()));
    check('… mit „… und 207 weitere Mitglieder“', /und 207 weitere Mitglieder/.test(await page.eval("document.querySelector('.overlay:not(.leaving) .community-members-all-list')?.textContent || ''")));
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-members-search'); i.value = 'mara'; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    check('Suche „mara“: nur Mara', (await allRows()) === 1);
    await page.shot(shots, 'community-07-alle-mitglieder');
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('Dialog zu', () => page.eval("!document.querySelector('.overlay:not(.leaving) .community-members-all-list')"), 3000).catch(() => false);
    // Kontakte hinzufügen: nur wer noch nicht Mitglied ist.
    await page.eval("document.querySelector('.community-page .community-add-members').click()");
    const addPick = await waitFor('Auswahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Kontakte hinzufügen: ohne die, die schon Mitglied sind', addPick.join(',') === 'Lea Vogt', addPick.join(','));
    await page.eval("(() => { document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-row input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('hinzugefügt', () => last('addMembers'), 4000).catch(() => false);
    check('Kontakte hinzufügen: addMembers mit Lea', JSON.stringify(last('addMembers')) === JSON.stringify({ action: 'addMembers', chat: SPACE, members: [LEA] }), JSON.stringify(last('addMembers')));
    check('… danach „215 Mitglieder“', await waitFor('neu geladen', () => page.eval("/215 Mitglieder/.test(document.querySelector('.community-page')?.textContent || '')"), 4000).catch(() => false));
    // Einladungslink: kopieren, zurücksetzen.
    await page.eval("document.querySelector('.community-page .community-invite-link-row').click()");
    const linkValue = () => page.eval("document.querySelector('.overlay:not(.leaving) .community-invite-link')?.value");
    check('Einladungslink: chat.whatsapp.com', (await waitFor('Link', linkValue, 3000).catch(() => null)) === 'https://chat.whatsapp.com/AbCdEf123456', String(await linkValue()));
    check('… mit Hinweis und „Link zurücksetzen“', /Wer den Link öffnet/.test(await page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog')?.textContent || ''")) && (await page.eval("!!document.querySelector('.overlay:not(.leaving) .community-invite-reset')")));
    await page.shot(shots, 'community-08-einladungslink');
    await page.eval("document.querySelector('.overlay:not(.leaving) .community-invite-reset').click()");
    check('Zurücksetzen: inviteLink mit reset, neuer Link', (await waitFor('neuer Link', async () => (await linkValue()) === 'https://chat.whatsapp.com/NeuerCode999', 3000).catch(() => false)) === true && last('inviteLink')?.reset === true);
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('Dialog zu', () => page.eval("!document.querySelector('.overlay:not(.leaving) .community-invite-link')"), 3000).catch(() => false);
    // Mitglied anklicken: Nachricht.
    const mItems = await page.eval("(() => { const r = [...document.querySelectorAll('.community-page .community-member')].find((x) => x.textContent.includes('Mara Moder')); r.click(); return [...document.querySelectorAll('.menu.community-member-menu button')].map((b) => b.textContent); })()");
    check('Mitglied: „Nachricht an …“ und „Info anzeigen“', mItems.join('|') === 'Nachricht an Mara Moder|Info anzeigen', mItems.join('|'));
    await page.eval("document.querySelector('.menu.community-member-menu button').click()");
    await waitFor('Chat', () => last('memberChat'), 3000).catch(() => false);
    check('Nachricht: memberChat und der Einzelchat ist offen', last('memberChat')?.member === 'x:ac8bed5d:whatsapp:lid-5' && (await waitFor('offen', () => page.eval("S.open === 'x:ac8bed5d:dm-lid-5'"), 3000).catch(() => false)));
    // Stufe 53: Bild der nicht beigetretenen Gruppe; WhatsApp: kein „Aus Community entfernen“, Matrix-artig (remove): schon.
    cm.gapsApi = true;
    cm.remote.push({ id: '120363009@g.us', chat: null, name: 'Jugendfahrt', defaultSub: false, joined: false });
    await page.eval(`(() => { S.app.phoneApi = 53; COMM.members.clear(); COMM.groups.clear(); openCommunity('${SPACE}'); return true; })()`);
    // Die Bridge nennt das Bild (avatarId), das Handy liefert es per „avatar“; dann steht es in der Zeile (Bilder laden erst,
    // wenn die Zeile zu sehen ist – lazy.js; hier einmal direkt geholt und neu gezeichnet).
    const avatarId = await waitFor('avatarId', () => page.eval(`COMM.groups.get('${SPACE}')?.list?.find((g) => g.id === '120363009@g.us')?.avatarId || ''`), 4000).catch(() => '');
    await page.eval("loadAvatar('cg-zelt', { urgent: true }).then(() => { renderSidebar(); return true; }, () => false)");
    const zelt = await waitFor('Bild Jugendfahrt', () => page.eval("document.querySelector('.community-page [data-remote=\"120363009@g.us\"] img')?.src || ''"), 4000).catch(() => '');
    check('Stufe 53: nicht beigetretene Gruppe mit Bild laut Bridge (avatarId)', avatarId === 'cg-zelt' && !!zelt, `${avatarId} ${zelt.slice(0, 30)}`);
    if (shots) await page.shot(shots, 'community-09-gruppenbild');
    await waitFor('Mitglieder 53', () => page.eval("!!document.querySelector('.community-page .community-member')"), 4000);
    const waItems = await page.eval("(() => { const r = [...document.querySelectorAll('.community-page .community-member')].find((x) => x.textContent.includes('Mara Moder')); r.click(); return [...document.querySelectorAll('.menu.community-member-menu button')].map((b) => b.textContent); })()");
    check('WhatsApp: kein „Aus Community entfernen“ (Netz ohne remove)', !waItems.includes('Aus Community entfernen'), waItems.join('|'));
    await page.eval('closeFloating(); true');
    cm.removable = true;
    await page.eval(`(() => { COMM.members.clear(); openCommunity('${SPACE}'); return true; })()`);
    await waitFor('Mitglieder neu', () => page.eval("COMM.members.get(COMM.page)?.r?.canRemove === true"), 4000).catch(() => false);
    await page.eval("(() => { const r = [...document.querySelectorAll('.community-page .community-member')].find((x) => x.textContent.includes('Mara Moder')); r.click(); return true; })()");
    const mxRemove = await waitFor('Entfernen da', () => page.eval("document.querySelector('.menu.community-member-menu .community-member-remove')?.textContent"), 3000).catch(() => null);
    check('Netz mit remove: „Aus Community entfernen“ am Mitglied', mxRemove === 'Aus Community entfernen', String(mxRemove));
    await page.eval("document.querySelector('.menu.community-member-menu .community-member-remove').click()");
    const netDlg = await waitFor('Rückfrage', () => page.eval("(() => { const d = document.querySelector('.overlay:not(.leaving) .community-dialog'); return d ? { title: d.querySelector('h3').textContent, groups: !!d.querySelector('.community-remove-groups'), text: d.textContent } : null; })()"), 3000).catch(() => null);
    check('… Rückfrage ohne Gruppen-Auswahl („wird aus der Community entfernt“)', netDlg && /Mara Moder aus „/.test(netDlg.title) && !netDlg.groups && /wird aus der Community entfernt/.test(netDlg.text), JSON.stringify(netDlg));
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('entfernt', () => last('removeMember'), 4000).catch(() => false);
    check('… removeMember am space', last('removeMember')?.chat === SPACE && last('removeMember')?.member === 'x:ac8bed5d:whatsapp:lid-5' && last('removeMember')?.groups === false, JSON.stringify(last('removeMember')));
    cm.gapsApi = false;
    cm.removable = false;
    cm.remote.pop();

    // Stufe 60 (Bridge-Link 1.30, Matrix-Space): Moderatoren der Community ernennen und absetzen – was geht, sagt das Handy (roles).
    cm.modsApi = true;
    await page.eval(`(() => { S.app.phoneApi = 60; COMM.members.clear(); openCommunity('${SPACE}'); return true; })()`);
    await waitFor('Mitglieder 60', () => page.eval("!!COMM.members.get(COMM.page)?.r?.members?.some((m) => Array.isArray(m.roles))"), 4000).catch(() => false);
    const beaMenu = () => page.eval("(() => { const r = [...document.querySelectorAll('.community-page .community-member')].find((x) => x.textContent.includes('Bea Brandt')); r.click(); return [...document.querySelectorAll('.menu.community-member-menu:not(.leaving) button')].map((b) => b.textContent); })()");
    const beaItems = await beaMenu();
    check('Stufe 60: an Bea „Zum Admin machen“ und „Zum Moderator machen“', beaItems.includes('Zum Admin machen') && beaItems.includes('Zum Moderator machen'), beaItems.join('|'));
    await page.eval("[...document.querySelectorAll('.menu.community-member-menu:not(.leaving) button')].find((b) => b.textContent === 'Zum Moderator machen').click()");
    await waitFor('memberRole', () => last('memberRole'), 4000).catch(() => false);
    check('… memberRole mit moderator: true', JSON.stringify(last('memberRole')) === JSON.stringify({ action: 'memberRole', chat: SPACE, member: 'x:ac8bed5d:whatsapp:lid-10', moderator: true }), JSON.stringify(last('memberRole')));
    check('… Bea steht danach als Moderator da', await waitFor('Bea Moderator', () => page.eval("/Moderator/.test([...document.querySelectorAll('.community-page .community-member')].find((x) => x.textContent.includes('Bea Brandt'))?.textContent || '')"), 4000).catch(() => false));
    const beaMod = await beaMenu();
    check('… jetzt „Als Moderator entfernen“ statt „Zum Moderator machen“', beaMod.includes('Als Moderator entfernen') && !beaMod.includes('Zum Moderator machen'), beaMod.join('|'));
    await page.eval("[...document.querySelectorAll('.menu.community-member-menu:not(.leaving) button')].find((b) => b.textContent === 'Als Moderator entfernen').click()");
    await waitFor('memberRole aus', () => last('memberRole')?.moderator === false, 4000).catch(() => false);
    check('… memberRole mit moderator: false', last('memberRole')?.moderator === false, JSON.stringify(last('memberRole')));
    await page.eval('(() => { S.app.phoneApi = 58; return true; })()');
    check('Handy unter Stufe 60: Moderator-Einträge gesperrt', !(await page.eval("canUse('netModerators')")));
    await page.eval('closeFloating(); true');
    cm.modsApi = false;

    // Ältere Handys (unter Stufe 50): keine Mitglieder auf der Seite.
    await page.eval(`(() => { S.app.phoneApi = 46; COMM.groups.clear(); openCommunity('${SPACE}'); return true; })()`);
    await waitFor('Seite', () => page.eval("!!document.querySelector('.community-page')"), 3000);
    check('Handy unter Stufe 50: keine Mitglieder', await page.eval("!document.querySelector('.community-page .community-members, .community-page .community-invite-card')"));

    // „Nur Admins können Nachrichten senden“.
    await page.eval(`openChat('${TRAINING}')`);
    const bar = await waitFor('Hinweis statt Eingabe', () => page.eval("document.querySelector('#composer .community-locked-bar')?.textContent"), 3000).catch(() => null);
    check('Training (nur Admins, ich nicht): Hinweis statt Eingabe', bar === 'Nur Admins können Nachrichten senden' && !(await page.eval("!!document.getElementById('input')")), String(bar));
    await page.shot(shots, 'community-04-nur-admins');
    await page.eval(`openChat('${ANN}')`);
    check('Ankündigungen als Admin: Eingabe da', await waitFor('Eingabe', () => page.eval("!!document.getElementById('input') && !document.querySelector('#composer .community-locked-bar')"), 3000).catch(() => false));

    // Gruppeninfo: Schalter und Admins ernennen.
    await page.eval(`openChat('${VORSTAND}')`);
    await page.eval("openPanel('info')");
    await waitFor('Info', () => page.eval("!!document.querySelector('#panel .community-announce input')"), 6000);
    const info = await page.eval("document.getElementById('panel')?.textContent || ''");
    check('Info: Community der Gruppe und „Gruppeneinstellungen“', /Sportverein Nord e\. V\./.test(info) && /Gruppeneinstellungen/.test(info) && /Nur Admins dürfen senden/.test(info) && /Nur Admins dürfen die Gruppeninfo ändern/.test(info));
    await page.eval("document.querySelector('#panel .community-announce input').click()");
    await waitFor('Einstellung', () => last('settings'), 4000).catch(() => false);
    check('Schalter: settings mit announce', JSON.stringify(last('settings')) === JSON.stringify({ action: 'settings', chat: VORSTAND, announce: true }), JSON.stringify(last('settings')));
    await waitFor('Info neu', () => page.eval("document.querySelector('#panel .community-announce input')?.checked === true"), 4000).catch(() => false);
    check('… nach dem Neuladen eingeschaltet, als Admin bleibt die Eingabe', (await page.eval("document.querySelector('#panel .community-announce input')?.checked === true")) && (await page.eval("!!document.getElementById('input')")));
    const memberMenu = (name) =>
      page.eval(`(() => { const r = [...document.querySelectorAll('#panel .member-row')].find((x) => x.querySelector('.member-body > div')?.textContent === ${JSON.stringify(name)}); r.click(); return [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent); })()`);
    const leaItems = await memberMenu('Lea Vogt');
    check('Mitglied ohne Admin: „Zum Admin machen“', leaItems.includes('Zum Admin machen') && !leaItems.includes('Als Admin entfernen'), leaItems.join('|'));
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Zum Admin machen').click()");
    await waitFor('ernannt', () => cm.members.at(-1), 4000).catch(() => false);
    check('Zum Admin machen: netMember promote', JSON.stringify(cm.members.at(-1)) === JSON.stringify({ chat: VORSTAND, member: LEA, action: 'promote' }), JSON.stringify(cm.members.at(-1)));
    await waitFor('Info neu', () => page.eval("[...document.querySelectorAll('#panel .member-row')].some((r) => r.textContent.includes('Lea Vogt') && r.textContent.includes('Admin'))"), 4000).catch(() => false);
    const paulItems = await memberMenu('Paul Kern');
    check('Admin: „Als Admin entfernen“', paulItems.includes('Als Admin entfernen') && !paulItems.includes('Zum Admin machen'), paulItems.join('|'));
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent === 'Als Admin entfernen').click()");
    await waitFor('abgesetzt', () => cm.members.length >= 2, 4000).catch(() => false);
    check('Als Admin entfernen: netMember demote', JSON.stringify(cm.members.at(-1)) === JSON.stringify({ chat: VORSTAND, member: PAUL, action: 'demote' }), JSON.stringify(cm.members.at(-1)));
    await page.shot(shots, 'community-05-gruppeninfo');
    await page.eval('closePanel()');
    // Ankündigungsgruppe: immer „nur Admins“ – dort nur der Schalter für die Gruppeninfo.
    await page.eval(`openChat('${ANN}')`);
    await page.eval("openPanel('info')");
    await waitFor('Info der Ankündigungen', () => page.eval("!!document.querySelector('#panel .community-locked input')"), 6000).catch(() => false);
    check('Ankündigungen: kein Schalter „Nur Admins dürfen senden“', (await page.eval("!!document.querySelector('#panel .community-locked input')")) && !(await page.eval("!!document.querySelector('#panel .community-announce')")));
    await page.eval('closePanel()');

    // Neue Community.
    await page.eval("document.querySelector('.rail-btn[data-section=communities]').click()");
    await waitFor('Übersicht', () => page.eval("!!document.querySelector('.community-new')"), 3000);
    await page.eval("document.querySelector('.community-new').click()");
    await waitFor('Dialog', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog h3')?.textContent === 'Neue Community'"), 3000);
    check('Neue Community: Knopf „Erstellen“ erst mit Namen', await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).disabled === true"));
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Lauftreff'; i.dispatchEvent(new Event('input', { bubbles: true })); const d = document.querySelector('.overlay:not(.leaving) .community-dialog textarea'); d.value = 'Jeden Sonntag'; d.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    await waitFor('erstellt', () => last('create'), 4000).catch(() => false);
    check('Neue Community: create mit Netz, Name und Beschreibung', JSON.stringify(last('create')) === JSON.stringify({ action: 'create', bridge: 'ac8bed5d'.repeat(8), network: 'whatsapp', login: 'l1', name: 'Lauftreff', description: 'Jeden Sonntag' }), JSON.stringify(last('create')));
    check('… ihre Seite öffnet sich', await waitFor('Seite der neuen', () => page.eval("document.querySelector('.community-page h2')?.textContent === 'Lauftreff'"), 4000).catch(() => false));

    // Ohne community.v1 der Bridge: nur die Anzeige.
    cm.setFeature(false);
    await page.eval(`openCommunity('${SPACE}')`);
    await waitFor('ohne Feature', () => page.eval(`S.spaces.find((s) => s.id === '${SPACE}')?.netCaps?.community === false && !!document.querySelector('.community-page')`), 4000);
    await sleep(300);
    check('Ohne community.v1: kein „Beitreten“, Verwaltung gesperrt', (await page.eval("!document.querySelector('.community-page .community-join')")) && (await page.eval("[...document.querySelectorAll('.community-manage .info-action')].every((b) => b.disabled)")));
    check('… Gruppen werden trotzdem angezeigt', await page.eval(`!!document.querySelector('.community-page [data-chat="${VORSTAND}"]')`));
    cm.setFeature(true);

    // Ältere Handy-App (Stufe 45): Leiste gesperrt.
    await page.eval("S.app.phoneApi = 45; refreshRail(); true");
    const old = await page.eval("(() => { const b = document.querySelector('.rail-btn[data-section=communities]'); return [b.disabled, b.title]; })()");
    check('Ältere Handy-App: „Communitys“ gesperrt mit Hinweis', old[0] === true && /aktualisier/i.test(old[1]), old.join(' | '));
    await page.eval('S.app.phoneApi = 46; refreshRail(); true');

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } catch (e) {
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
