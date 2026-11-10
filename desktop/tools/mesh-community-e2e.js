'use strict';

/**
 * Ende-zu-Ende-Test: MeshUp-Communitys ohne Bridge am Computer (Funktionsstufe 47, communities.js, docs/communities-meshup.md),
 * ohne echtes Handy. Startet MeshUp unsichtbar und koppelt ein simuliertes Handy (phone-sim.js, Stufe 47) mit der
 * MeshUp-Community „Lauftreff Süd“ (DemoMeshCommunities). Geprüft wird über das DevTools-Protokoll:
 *
 *  - die Community selbst steht nicht in der Chatliste, ihre Gruppen schon; Übersicht ohne Netz-Plakette,
 *  - Seite: Beschreibung, Gruppen laut Community-Stand mit Mitgliederzahl, „Beitreten“ per Beitrittsanfrage (join → pending,
 *    danach „Angefragt“),
 *  - Admin: vorhandene MeshUp-Gruppe hinzufügen (link), neue Gruppe mit MeshUp-Kontakten (contacts, createGroup), Gruppe
 *    entfernen (unlink), bearbeiten (info, Name bis 64 Zeichen), „Zur Community einladen“ (invite, inviteReset),
 *  - „Nur Admins können Nachrichten senden“ statt der Eingabe in einer MeshUp-Gruppe; Schalter in der Gruppeninfo einer
 *    gewöhnlichen MeshUp-Gruppe (settings), in den Ankündigungen keiner,
 *  - Stufe 51: Einladungen als Anfrage oben in der Übersicht (Ereignis communityInvites, MeshUp und Matrix-Space), Zähler an
 *    der Leiste, „Annehmen“/„Ablehnen“ (inviteAnswer), „Kontakte einladen“ schickt Einladungen, „Eingeladen“/„Abgelehnt“ in den
 *    Mitgliedern, „Einladung zurückziehen“ bzw. „Aus der Liste entfernen“ (inviteRevoke),
 *  - „Neue Community“ bietet MeshUp zuerst an (create mit mesh: true), „Community verlassen“ (leave),
 *  - Stufe 53: Bild einer nicht beigetretenen Gruppe (avatarId), „Aus Community entfernen“ am Mitglied (removeInfo,
 *    removeMember mit „Auch aus N Gruppen“ und „Sperren“), „Community löschen“ mit Rückfrage (dissolve), aufgelöste Seite und
 *    Übersicht, „Aus der Liste entfernen“ (dismiss),
 *  - Stufe 56: Gruppenanrufe ein/aus – Ankündigungen ohne Gruppenanruf-Knopf, Schalter „Gruppenanrufe“ für Admins (auch in den
 *    Ankündigungen), settings {calls}; mit Stufe 47 kein Schalter,
 *  - mit älterer Handy-App (Stufe 46) ist MeshUp gesperrt.
 *
 *   node tools/mesh-community-e2e.js [--dir <absoluter Datenordner>] [--port 47557] [--debug-port 9557] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoMeshCommunities } = require('./phone-sim');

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

/** Seite der Oberfläche über das DevTools-Protokoll (wie in community-e2e.js). */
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

const COMMUNITY = DemoMeshCommunities.COMMUNITY;
const ANN = DemoMeshCommunities.ANN;
const SONNTAG = DemoMeshCommunities.SONNTAG;
const INTERVALL = DemoMeshCommunities.INTERVALL;
const BERG = DemoMeshCommunities.BERG;
const KAI = 'c1'.repeat(32);

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-meshcommunity-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47557));
  const debugPort = Number(arg('debug-port', 9557));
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
    const cm = demo.addMeshCommunityDemo();
    // „Nachrichten in Communitys“ (Stufe 57): ein Treffer in einer Gruppe der Community, einer woanders (fällt weg).
    const searches = [];
    const handler = (req) => {
      if (req.t !== 'search' || req.chat) return demo(req);
      searches.push(req);
      const now = Date.now();
      return {
        hits: [
          { id: 'hit-sonntag', chat: SONNTAG, text: 'Lauf am Sonntag um 9', time: now, outgoing: false, group: true, title: 'Sonntagslauf' },
          { id: 'hit-anders', chat: 'x:woanders', text: 'Lauf woanders', time: now, outgoing: false, group: true, title: 'Woanders' },
        ],
        ids: [],
      };
    };
    const last = (action) => cm.commands.filter((c) => !action || c.action === action).at(-1) || null;
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 47, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    check('Handy meldet Stufe 47', (await page.eval('S.app?.phoneApi')) === 47, String(await page.eval('S.app?.phoneApi')));
    await waitFor('Chatliste', () => page.eval(`!!document.querySelector('#chat-list [data-chat="${SONNTAG}"]')`), 8000);

    // Chatliste: die Community nicht, ihre Gruppen schon.
    check('Die MeshUp-Community steht nicht in der Chatliste', !(await page.eval(`!!document.querySelector('#chat-list [data-chat="${COMMUNITY}"]')`)) && (await page.eval(`S.spaces.some((s) => s.id === '${COMMUNITY}')`)));
    check('Ankündigungen und Gruppen schon', await page.eval(`!!document.querySelector('#chat-list [data-chat="${ANN}"]') && !!document.querySelector('#chat-list [data-chat="${SONNTAG}"]')`));
    // Namenssuche der Chatliste gefaltet (textfold.js): „sud“ findet „Lauftreff Süd“, „LAUFTREFF SUD“ auch.
    const folded = await page.eval(`(() => { const out = ['sud', 'LAUFTREFF SUD'].map((q) => { S.query = q; return visibleChats().map((c) => c.id); }); S.query = ''; return out; })()`);
    check('Chatliste: Suche gefaltet („sud“ findet „Süd“)', folded.every((ids) => ids.includes(ANN) && !ids.includes(SONNTAG)), JSON.stringify(folded));

    // Übersicht.
    await page.eval("document.querySelector('.rail-btn[data-section=communities]').click()");
    await waitFor('Übersicht', () => page.eval(`!!document.querySelector('#community-list [data-community="${COMMUNITY}"]')`), 4000);
    const card = await page.eval(`document.querySelector('#community-list [data-community="${COMMUNITY}"]')?.textContent || ''`);
    check('Übersicht: Name und „Community · 2 Gruppen“', /Lauftreff Süd/.test(card) && /Community · 2 Gruppen/.test(card), card.slice(0, 80));
    const titles = await page.eval(`[...document.querySelectorAll('#community-list [data-community="${COMMUNITY}"] .community-chat .title')].map((e) => e.textContent)`);
    check('Übersicht: Ankündigungen zuerst, dann die Gruppe', titles.join('|') === 'Ankündigungen|Sonntagslauf', titles.join('|'));
    check('Übersicht: ungelesen an den Ankündigungen', (await page.eval(`document.querySelector('#community-list [data-chat="${ANN}"] .badge')?.textContent`)) === '2');
    await waitFor('Netze für „Neue Community“', () => last('networks'), 4000).catch(() => false);
    // Die Antwort auf „networks“ kommt etwas nach der Anfrage – auf den neu gezeichneten Knopf warten.
    check('„Neue Community“ aktiv (MeshUp geht immer)', await waitFor('Knopf aktiv', () => page.eval("document.querySelector('.community-new')?.disabled === false"), 3000).catch(() => false));
    await page.shot(shots, 'meshcommunity-01-uebersicht');

    // Suche und Filter-Chips: dazu eine Community aus einem Netz (nur hier im Fenster).
    await page.eval(`(() => {
      S.spaces.push({ id: 'x:e2e:sport', title: 'Sportverein', group: true, network: 'whatsapp', netLabel: 'WhatsApp', netKind: 'space', lastKind: null, lastTime: 0, unread: 0, netCaps: { community: true }, topic: 'Fußball und Tennis' });
      renderSidebar();
    })()`);
    const shownCards = () => page.eval(`[...document.querySelectorAll('#community-list .community-card .community-name')].map((e) => e.textContent)`);
    const chipLabels = await page.eval(`[...document.querySelectorAll('#community-filters .chip')].map((b) => b.textContent)`);
    check('Suche und Chips: Alle, Ungelesen (Zahl), MeshUp (Zahl), WhatsApp', !!(await page.eval("!!document.getElementById('community-search')")) && chipLabels.join('|') === 'Alle|Ungelesen1|MeshUp1|WhatsApp', chipLabels.join('|'));
    await page.eval(`document.querySelector('#community-filters [data-filter="net:whatsapp"]').click()`);
    check('Chip WhatsApp: nur deren Communitys', (await shownCards()).join('|') === 'Sportverein', (await shownCards()).join('|'));
    check('… gemerkt (localStorage)', (await page.eval("localStorage.getItem('communityFilter')")) === 'net:whatsapp');
    await page.eval(`document.querySelector('#community-filters [data-filter="mesh"]').click()`);
    check('Chip MeshUp: nur die eigenen', (await shownCards()).join('|') === 'Lauftreff Süd', (await shownCards()).join('|'));
    await page.eval(`document.querySelector('#community-filters [data-filter="mesh"]').click()`);
    check('Nochmal angeklickt: wieder alle', (await shownCards()).length === 2, (await shownCards()).join('|'));
    const typeSearch = (text) =>
      page.eval(`(() => { const i = document.getElementById('community-search'); i.focus(); i.value = ${JSON.stringify(text)}; i.dispatchEvent(new Event('input', { bubbles: true })); return document.activeElement === i; })()`);
    const kept = await typeSearch('tennis');
    check('Suche in der Beschreibung, Fokus bleibt im Feld', (await shownCards()).join('|') === 'Sportverein' && kept && (await page.eval("document.activeElement?.id")) === 'community-search', (await shownCards()).join('|'));
    await typeSearch('sonntag');
    check('Suche im Gruppennamen', (await shownCards()).join('|') === 'Lauftreff Süd', (await shownCards()).join('|'));
    await typeSearch('gibtsnicht');
    check('Nichts gefunden: Hinweis', /Keine Communitys gefunden/.test(await page.eval("document.querySelector('.community-search-none')?.textContent || ''")));
    await page.eval("document.querySelector('.community-filter-reset').click()");
    check('„Filter zurücksetzen“: Suche leer, alle Communitys', (await shownCards()).length === 2 && (await page.eval("document.getElementById('community-search').value")) === '' && (await page.eval("localStorage.getItem('communityFilter')")) === 'all');

    // Runde 2: gefaltete Suche mit Hervorhebung, passende Gruppen in der Karte, nicht beigetretene (groupNames, Stufe 57).
    await page.eval(`(() => {
      for (const [i, title] of ['Jugend', 'Vorstand', 'Senioren', 'Jugendtraining'].entries()) {
        S.chats.push({ id: 'x:e2e:sport-' + i, title, group: true, network: 'whatsapp', netKind: 'group', parent: 'x:e2e:sport', lastKind: 0, lastTime: Date.now() - i * 1000, lastText: 'Hallo', unread: 0 });
      }
      const c = S.spaces.find((x) => x.id === '${COMMUNITY}');
      c.groupNames = [{ id: 'e2e-nord', name: 'Intervall Nord' }];
      renderSidebar();
    })()`);
    await typeSearch('sud');
    const marked = await page.eval(`document.querySelector('#community-list [data-community="${COMMUNITY}"] .community-name mark')?.textContent || ''`);
    check('Gefaltet: „sud“ findet „Lauftreff Süd“, „Süd“ hervorgehoben', (await shownCards()).join('|') === 'Lauftreff Süd' && marked === 'Süd', marked);
    await typeSearch('jugend');
    const sportRows = await page.eval(`[...document.querySelectorAll('#community-list [data-community="x:e2e:sport"] .community-chat .title')].map((e) => e.textContent)`);
    check('Passende Gruppen statt der neuesten (auch die vierte)', sportRows.join('|') === 'Jugend|Jugendtraining', sportRows.join('|'));
    await typeSearch('nord');
    const unjoinedRow = await page.eval(`document.querySelector('#community-list [data-community="${COMMUNITY}"] [data-unjoined="e2e-nord"]')?.textContent || ''`);
    check('Nicht beigetretene Gruppe gefunden, mit „Nicht beigetreten“', /Intervall Nord/.test(unjoinedRow) && /Nicht beigetreten/.test(unjoinedRow), unjoinedRow);
    await page.shot(shots, 'meshcommunity-01b-suche');
    await page.eval(`document.querySelector('[data-unjoined="e2e-nord"]').click()`);
    check('… Klick öffnet die Seite der Community', await waitFor('Seite', () => page.eval(`COMM.page === '${COMMUNITY}' && !!document.querySelector('.community-page')`), 3000).catch(() => false));
    await page.eval('closeCommunityPage()');
    // Esc leert die Suche, Strg+F springt ins Suchfeld.
    await typeSearch('lauf');
    await page.send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    await page.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    check('Esc im Suchfeld leert die Suche (Bereich bleibt offen)', (await page.eval("document.getElementById('community-search').value")) === '' && (await page.eval('S.sideMode')) === 'communities');
    await page.eval('document.activeElement?.blur()');
    await page.send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'f', code: 'KeyF', modifiers: 2, windowsVirtualKeyCode: 70 });
    await page.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'f', code: 'KeyF', modifiers: 2, windowsVirtualKeyCode: 70 });
    check('Strg+F: ins Suchfeld der Communitys', (await page.eval('document.activeElement?.id')) === 'community-search');
    // Nachrichten in Communitys: nur Treffer aus Chats der Communitys, das Handy gefragt mit communities: true.
    await typeSearch('lauf');
    await waitFor('Nachrichten-Treffer', () => page.eval("!!document.querySelector('.community-hits .hit')"), 4000).catch(() => false);
    const hitIds = await page.eval("[...document.querySelectorAll('.community-hits .hit')].map((e) => e.dataset.hit)");
    check('„Nachrichten in Communitys“: nur aus Community-Chats', hitIds.join('|') === 'hit-sonntag' && searches.at(-1)?.communities === true, hitIds.join('|'));
    await typeSearch('');
    // Seite einer Community ab 8 Gruppen: Suchfeld über den Gruppen (gefaltet, hervorgehoben).
    await page.eval(`(() => {
      for (const [i, title] of ['Treffpunkt Süd', 'Kasse', 'Platzwart', 'Fahrdienst', 'Feiern'].entries()) {
        S.chats.push({ id: 'x:e2e:sport-b' + i, title, group: true, network: 'whatsapp', netKind: 'group', parent: 'x:e2e:sport', lastKind: 0, lastTime: Date.now() - 9000 - i * 1000, lastText: 'Hallo', unread: 0 });
      }
      openCommunity('x:e2e:sport');
    })()`);
    await waitFor('Seite mit Suche', () => page.eval("!!document.getElementById('community-page-search')"), 3000).catch(() => false);
    const typePage = (text) =>
      page.eval(`(() => { const i = document.getElementById('community-page-search'); i.focus(); i.value = ${JSON.stringify(text)}; i.dispatchEvent(new Event('input', { bubbles: true })); return document.activeElement === i; })()`);
    const pageKept = await typePage('sud');
    const pageRows = await page.eval("[...document.querySelectorAll('#community-groups .community-chat .title')].map((e) => e.textContent)");
    const pageMark = await page.eval("document.querySelector('#community-groups mark')?.textContent || ''");
    check('Seite: Gruppen suchen (ab 8), gefaltet und hervorgehoben, Fokus bleibt', pageRows.join('|') === 'Treffpunkt Süd' && pageMark === 'Süd' && pageKept, pageRows.join('|'));
    await typePage('gibtsnicht');
    check('Seite: „Keine Gruppen gefunden“', /Keine Gruppen gefunden/.test(await page.eval("document.getElementById('community-groups')?.textContent || ''")));
    await page.shot(shots, 'meshcommunity-01c-seite-suche');
    await page.eval('closeCommunityPage()');
    check('Seite der Mesh-Community (2 Gruppen): kein Suchfeld', await page.eval(`(() => { openCommunity('${COMMUNITY}'); const has = !!document.getElementById('community-page-search'); closeCommunityPage(); return !has; })()`));
    await page.eval(`(() => { S.chats = S.chats.filter((c) => c.parent !== 'x:e2e:sport'); delete S.spaces.find((x) => x.id === '${COMMUNITY}').groupNames; })()`);
    await page.eval(`(() => { S.spaces = S.spaces.filter((s) => s.id !== 'x:e2e:sport'); renderSidebar(); })()`);
    check('Nur noch eine Community: keine Chips, Suche bleibt', !(await page.eval("!!document.getElementById('community-filters')")) && (await page.eval("!!document.getElementById('community-search')")));

    // Seite der Community.
    await page.eval(`openCommunity('${COMMUNITY}')`);
    await waitFor('Seite', () => page.eval("!!document.querySelector('.community-page')"), 3000);
    await waitFor('Gruppen laut Community-Stand', () => page.eval(`!!document.querySelector('.community-page [data-remote="${INTERVALL}"]')`), 4000).catch(() => false);
    const pageText = await page.eval("document.querySelector('.community-page')?.textContent || ''");
    check('Seite: Beschreibung, keine Netz-Plakette', /drei Strecken, jede Woche/.test(pageText) && !(await page.eval("!!document.querySelector('.community-page .info-badges')")));
    check('Seite: fragt die Gruppen ab (groups)', last('groups')?.chat === COMMUNITY);
    check('Seite: nicht beigetretene Gruppe mit Mitgliederzahl', /Intervalltraining/.test(pageText) && /9 Mitglieder · nicht beigetreten/.test(pageText), pageText.slice(0, 200));
    check('Seite: „Beitreten“ an der nicht beigetretenen Gruppe', await page.eval(`!!document.querySelector('.community-page [data-remote="${INTERVALL}"] .community-join')`));
    check('Seite: Admin sieht hinzufügen, bearbeiten, einladen, verlassen', /Gruppen hinzufügen/.test(pageText) && /Community bearbeiten/.test(pageText) && /Zur Community einladen/.test(pageText) && /Community verlassen/.test(pageText));
    await page.shot(shots, 'meshcommunity-02-seite');
    await page.eval(`document.querySelector('.community-page [data-remote="${INTERVALL}"] .community-join').click()`);
    await waitFor('Beitritt', () => last('join'), 4000).catch(() => false);
    check('Beitreten: join mit Gruppe', last('join')?.chat === COMMUNITY && last('join')?.remote === INTERVALL, JSON.stringify(last('join')));
    check('… danach „Angefragt“ statt „Beitreten“', await waitFor('angefragt', () => page.eval(`/Angefragt/.test(document.querySelector('.community-page [data-remote="${INTERVALL}"]')?.textContent || '') && !document.querySelector('.community-page [data-remote="${INTERVALL}"] .community-join')`), 4000).catch(() => false));

    // Vorhandene Gruppe hinzufügen.
    const openAdd = (label) =>
      page.eval(`(() => { document.querySelector('.community-manage .info-action').click(); const b = [...document.querySelectorAll('.menu.community-add-menu button')].find((x) => x.textContent.includes(${JSON.stringify(label)})); b.click(); return true; })()`);
    await openAdd('Vorhandene Gruppe hinzufügen');
    const pick = await waitFor('Auswahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Vorhandene Gruppe: eigene MeshUp-Gruppe ohne Community', pick.join(',') === 'Bergtour', pick.join(','));
    await page.eval("(() => { document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-row input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('verknüpft', () => last('link'), 4000).catch(() => false);
    check('Hinzufügen: link', last('link')?.chat === COMMUNITY && last('link')?.group === BERG, JSON.stringify(last('link')));
    check('… Bergtour steht in der Community', await waitFor('Bergtour drin', () => page.eval(`!!document.querySelector('.community-page .community-groups [data-chat="${BERG}"]')`), 4000).catch(() => false));

    // Neue Gruppe mit MeshUp-Kontakten.
    await openAdd('Neue Gruppe erstellen');
    await waitFor('Name der Gruppe', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input')"), 3000);
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Frühstückslauf'; i.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    const people = await waitFor('Kontakte', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Neue Gruppe: MeshUp-Kontakte (contacts)', people.join(',') === 'Kai Brunner,Mia Hofer' && last('contacts')?.chat === COMMUNITY, people.join(','));
    await page.eval("(() => { const row = [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-row')].find((r) => r.textContent.includes('Kai Brunner')); row.querySelector('input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('Gruppe erstellt', () => last('createGroup'), 4000).catch(() => false);
    check('Neue Gruppe: createGroup mit Name und Schlüsseln', JSON.stringify(last('createGroup')) === JSON.stringify({ action: 'createGroup', chat: COMMUNITY, name: 'Frühstückslauf', members: [KAI] }), JSON.stringify(last('createGroup')));
    check('… steht in der Community', await waitFor('neu drin', () => page.eval("[...document.querySelectorAll('.community-page .community-groups .title')].some((e) => e.textContent === 'Frühstückslauf')"), 4000).catch(() => false));

    // Gruppe entfernen.
    await page.eval(`(() => { document.querySelector('.community-page [data-chat="${BERG}"] .community-row-menu').click(); [...document.querySelectorAll('.menu.community-group-menu button')][0].click(); return true; })()`);
    await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent"), 3000);
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog .buttons button')].at(-1).click()");
    await waitFor('entfernt', () => last('unlink'), 4000).catch(() => false);
    check('Entfernen: unlink', last('unlink')?.group === BERG && last('unlink')?.chat === COMMUNITY);
    check('… Bergtour nicht mehr in der Community', await waitFor('Bergtour raus', () => page.eval(`!document.querySelector('.community-page [data-chat="${BERG}"]')`), 4000).catch(() => false));

    // Bearbeiten: Name bis 64 Zeichen.
    await page.eval("[...document.querySelectorAll('.community-manage .info-action')].find((b) => b.textContent.includes('Community bearbeiten')).click()");
    await waitFor('Bearbeiten', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog h3')?.textContent === 'Community bearbeiten'"), 3000);
    const counted = await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'x'.repeat(80); i.dispatchEvent(new Event('input', { bubbles: true })); return [i.value.length, document.querySelector('.overlay:not(.leaving) .community-dialog .field-counter').textContent]; })()");
    check('Name: höchstens 64 Zeichen', counted[0] === 64 && counted[1] === '64/64', counted.join(' '));
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Lauftreff Süd e. V.'; i.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    await waitFor('gespeichert', () => last('info'), 4000).catch(() => false);
    check('Bearbeiten: info mit neuem Namen', last('info')?.chat === COMMUNITY && last('info')?.name === 'Lauftreff Süd e. V.', JSON.stringify(last('info')));
    check('… neuer Name auf der Seite', await waitFor('Name neu', () => page.eval("document.querySelector('.community-page h2')?.textContent === 'Lauftreff Süd e. V.'"), 4000).catch(() => false));

    // Einladen.
    await page.eval("document.querySelector('.community-manage .community-invite').click()");
    const linkValue = await waitFor('Einladung', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-invite-link')?.value"), 4000).catch(() => null);
    check('Einladen: Community-Link (invite)', last('invite')?.chat === COMMUNITY && /^meshup:\/\/community\?c=/.test(String(linkValue)), String(linkValue));
    await page.shot(shots, 'meshcommunity-03-einladen');
    await page.eval("document.querySelector('.overlay:not(.leaving) .community-invite-reset').click()");
    await waitFor('neuer Link', () => last('inviteReset'), 4000).catch(() => false);
    check('Link zurücksetzen: inviteReset, neuer Link im Feld', !!last('inviteReset') && (await waitFor('Feld neu', () => page.eval("/BBBB/.test(document.querySelector('.overlay:not(.leaving) .community-invite-link')?.value || '')"), 3000).catch(() => false)));
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");

    // Stufe 50: Mitglieder (= Ankündigungsgruppe) sehen und einladen.
    await page.eval(`(() => { S.app.phoneApi = 50; openCommunity('${COMMUNITY}'); return true; })()`);
    const meshRows = () => page.eval("[...document.querySelectorAll('.community-page .community-members .community-member')].map((r) => r.querySelector('.set-title')?.textContent)");
    await waitFor('Mitglieder', async () => (await meshRows()).length === 2, 4000).catch(() => false);
    const meshText = await page.eval("document.querySelector('.community-page')?.textContent || ''");
    check('MeshUp-Mitglieder: „2 Mitglieder“, ich (Admin) und Kai', /2 Mitglieder/.test(meshText) && (await meshRows()).join('|') === 'Du|Kai Brunner' && !/Alle ansehen/.test(meshText), (await meshRows()).join('|'));
    check('MeshUp: Einladen nur noch unter „Mitglieder einladen“', !(await page.eval("!!document.querySelector('.community-manage .community-invite')")) && /Mitglieder einladen/.test(meshText));
    await page.eval("document.querySelector('.community-page .community-add-members').click()");
    const meshPick = await waitFor('Auswahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Kontakte hinzufügen: MeshUp-Kontakte ohne Mitglieder', meshPick.join(',') === 'Mia Hofer', meshPick.join(','));
    await page.eval("(() => { document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-row input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('hinzugefügt', () => last('addMembers'), 4000).catch(() => false);
    check('… addMembers mit Mia, danach drei Mitglieder', last('addMembers')?.members?.[0] === 'c2'.repeat(32) && (await waitFor('drei', async () => (await meshRows()).length === 3, 4000).catch(() => false)), JSON.stringify(last('addMembers')));
    await page.eval("document.querySelector('.community-page .community-invite-link-row').click()");
    const meshLink = await waitFor('Link', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-invite-link')?.value"), 3000).catch(() => null);
    check('Einladungslink: der Community-Link (inviteLink)', last('inviteLink')?.chat === COMMUNITY && /^meshup:\/\/community\?c=/.test(String(meshLink)), String(meshLink));
    await page.shot(shots, 'meshcommunity-03b-mitglieder');
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");

    // Stufe 51: Einladungen als Anfrage – oben in der Übersicht, Zähler an der Leiste, Annehmen/Ablehnen, eigene Einladungen.
    const LEA = 'c3'.repeat(32);
    const TIM = 'c4'.repeat(32);
    cm.invitesApi = true;
    cm.contacts.push({ key: LEA, name: 'Lea Roth', about: null, avatarId: null }, { key: TIM, name: 'Tim Weber', about: null, avatarId: null });
    cm.sent = [{ key: LEA, name: 'Lea Roth', declined: true }];
    cm.invites = [
      { id: 'inv-1', community: 'c0ffee00-0000-8000-8000-00000000c0de', name: 'Chor Nord', description: 'Wir singen jeden Dienstag', avatarId: null, members: 23, from: 'c1'.repeat(32), fromName: 'Kai Brunner', network: null, state: 'open' },
      { id: 'inv-2', community: 'x:b:matrix:space', name: 'Rust-Treff', description: null, avatarId: null, members: 0, from: null, fromName: 'Bob', network: 'matrix', state: 'open' },
    ];
    await page.eval(`(() => { S.app.phoneApi = 51; closeCommunityPage(); showCommunities(); return true; })()`);
    cm.pushInvites();
    const inviteCard = (id) => page.eval(`document.querySelector('#community-list [data-invite="${id}"]')?.textContent || ''`);
    await waitFor('Einladungen', async () => /Chor Nord/.test(await inviteCard('inv-1')), 4000).catch(() => false);
    const inv1 = await inviteCard('inv-1');
    check('Stufe 51: Karte „Einladung zu Chor Nord“ von Kai mit Mitgliedern und Beschreibung', /Einladung zu Chor Nord/.test(inv1) && /von Kai Brunner/.test(inv1) && /23 Mitglieder/.test(inv1) && /jeden Dienstag/.test(inv1), inv1.slice(0, 120));
    check('… mit „Ablehnen“ und „Annehmen“', await page.eval("!!document.querySelector('[data-invite=\"inv-1\"] .community-invite-accept') && !!document.querySelector('[data-invite=\"inv-1\"] .community-invite-decline')"));
    check('… Matrix-Space mit Netz-Kennzeichen', /Rust-Treff/.test(await inviteCard('inv-2')) && (await page.eval("!!document.querySelector('[data-invite=\"inv-2\"] .community-invite-net')")));
    check('… Einladungen über den Communitys', await page.eval("(() => { const l = document.getElementById('community-list'); const i = l.querySelector('.community-invites'); const c = l.querySelector('.community-card'); return !!i && !!c && !!(i.compareDocumentPosition(c) & Node.DOCUMENT_POSITION_FOLLOWING); })()"));
    check('Leiste: Zähler „2“ am Symbol der Communitys', (await waitFor('Zähler', () => page.eval("document.querySelector('.rail-btn[data-section=communities] .rail-badge')?.textContent"), 3000).catch(() => null)) === '2');
    await page.shot(shots, 'meshcommunity-03c-einladungen');
    await page.eval("document.querySelector('[data-invite=\"inv-1\"] .community-invite-accept').click()");
    await waitFor('angenommen', () => last('inviteAnswer'), 4000).catch(() => false);
    check('Annehmen: inviteAnswer mit accept true', JSON.stringify(last('inviteAnswer')) === JSON.stringify({ action: 'inviteAnswer', invite: 'inv-1', accept: true }), JSON.stringify(last('inviteAnswer')));
    check('… danach „Beitritt angefragt – wartet auf Kai Brunner“, Zähler 1', (await waitFor('angefragt', async () => /Beitritt angefragt – wartet auf Kai Brunner/.test(await inviteCard('inv-1')), 4000).catch(() => false)) && (await page.eval("document.querySelector('.rail-btn[data-section=communities] .rail-badge')?.textContent")) === '1');
    await page.eval("document.querySelector('[data-invite=\"inv-2\"] .community-invite-decline').click()");
    await waitFor('abgelehnt', () => last('inviteAnswer')?.invite === 'inv-2', 4000).catch(() => false);
    check('Ablehnen: inviteAnswer mit accept false, Karte weg', last('inviteAnswer')?.accept === false && (await waitFor('weg', () => page.eval("!document.querySelector('[data-invite=\"inv-2\"]')"), 4000).catch(() => false)));
    // Eigene Einladungen in der Mitgliederliste.
    await page.eval(`openCommunity('${COMMUNITY}')`);
    await waitFor('Mitglieder mit Einladungen', async () => (await meshRows()).includes('Lea Roth'), 4000).catch(() => false);
    const leaRow = await page.eval(`document.querySelector('.community-page .community-member[data-member="${LEA}"]')?.textContent || ''`);
    check('Mitglieder: Lea mit „Abgelehnt“', /Abgelehnt/.test(leaRow), leaRow);
    check('„Kontakte einladen“ statt „Kontakte hinzufügen“', /Kontakte einladen/.test(await page.eval("document.querySelector('.community-page .community-add-members')?.textContent || ''")));
    await page.eval("document.querySelector('.community-page .community-add-members').click()");
    const invitePick = await waitFor('Auswahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.pick') ? [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-title')].map((e) => e.firstChild.textContent) : null"), 4000);
    check('Einladen: abgelehnte Lea wieder wählbar, Tim neu', invitePick.join(',') === 'Lea Roth,Tim Weber', invitePick.join(','));
    await page.eval("(() => { const row = [...document.querySelectorAll('.overlay:not(.leaving) .dialog.pick .pick-row')].find((r) => r.textContent.includes('Tim Weber')); row.querySelector('input').click(); document.querySelector('.overlay:not(.leaving) .dialog.pick .pick-footer button').click(); return true; })()");
    await waitFor('eingeladen', () => last('addMembers')?.members?.[0] === TIM, 4000).catch(() => false);
    check('… addMembers mit Tim, er steht als „Eingeladen“ da', await waitFor('Tim eingeladen', () => page.eval(`/Eingeladen/.test(document.querySelector('.community-page .community-member[data-member="${TIM}"]')?.textContent || '')`), 4000).catch(() => false));
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${TIM}"]').click()`);
    const revokeLabel = await waitFor('Menü', () => page.eval("document.querySelector('.menu.community-member-menu .community-invite-revoke')?.textContent"), 3000).catch(() => null);
    check('Menü an Tim: „Einladung zurückziehen“', revokeLabel === 'Einladung zurückziehen', String(revokeLabel));
    await page.eval("document.querySelector('.menu.community-member-menu .community-invite-revoke').click()");
    await waitFor('zurückgezogen', () => last('inviteRevoke'), 4000).catch(() => false);
    check('… inviteRevoke mit Tim, danach nicht mehr in der Liste', last('inviteRevoke')?.member === TIM && (await waitFor('Tim weg', () => page.eval(`!document.querySelector('.community-page .community-member[data-member="${TIM}"]')`), 4000).catch(() => false)), JSON.stringify(last('inviteRevoke')));
    await sleep(300);
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${LEA}"]').click()`);
    const hideLabel = await waitFor('Menü', () => page.eval("document.querySelector('.menu.community-member-menu .community-invite-revoke')?.textContent"), 3000).catch(() => null);
    check('Menü an Lea: „Aus der Liste entfernen“', hideLabel === 'Aus der Liste entfernen', `${hideLabel} | ${await page.eval("[...document.querySelectorAll('.menu')].map((m) => m.textContent).join(' / ')")}`);
    await page.eval('closeFloating(); true');
    await page.eval('(() => { S.app.phoneApi = 50; refreshRail(); return true; })()');
    check('Handy unter Stufe 51: keine Einladungen, kein Zähler', !(await page.eval("canUse('communityInvites')")) && !(await page.eval("!!document.querySelector('.rail-btn[data-section=communities] .rail-badge')")));
    cm.invitesApi = false;

    // Stufe 53: Mitglieder entfernen und Bild einer nicht beigetretenen Gruppe.
    cm.gapsApi = true;
    await page.eval(`(() => { S.app.phoneApi = 53; COMM.members.clear(); COMM.groups.clear(); openCommunity('${COMMUNITY}'); return true; })()`);
    await waitFor('Mitglieder 53', () => page.eval(`!!document.querySelector('.community-page .community-member[data-member="${KAI}"]')`), 4000);
    const thumb = await waitFor('Bild Intervall', () => page.eval(`document.querySelector('.community-page [data-remote="${INTERVALL}"] img')?.src || ''`), 4000).catch(() => '');
    check('Stufe 53: nicht beigetretene Gruppe mit Vorschaubild', !!thumb, thumb.slice(0, 40));
    if (shots) await page.shot(shots, 'mesh-community-gruppenbild');
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${KAI}"]').click()`);
    const removeLabel = await waitFor('Menü Kai', () => page.eval("document.querySelector('.menu.community-member-menu .community-member-remove')?.textContent"), 3000).catch(() => null);
    check('Menü an Kai: „Aus Community entfernen“', removeLabel === 'Aus Community entfernen', String(removeLabel));
    await page.eval("document.querySelector('.menu.community-member-menu .community-member-remove').click()");
    const removeDlg = await waitFor('Rückfrage Entfernen', () => page.eval("(() => { const d = document.querySelector('.overlay:not(.leaving) .community-dialog'); return d ? { title: d.querySelector('h3').textContent, groups: !!d.querySelector('.community-remove-groups'), ban: !!d.querySelector('.community-remove-ban'), checked: d.querySelector('.community-remove-groups')?.checked } : null; })()"), 3000).catch(() => null);
    check('… Rückfrage mit „Auch aus 1 Gruppe“ (an) und „Erneuten Beitritt sperren“', removeDlg && /Kai Brunner aus „Lauftreff Süd[^“]*“ entfernen\?/.test(removeDlg.title) && removeDlg.groups && removeDlg.checked && removeDlg.ban, JSON.stringify(removeDlg));
    if (shots) await page.shot(shots, 'mesh-community-entfernen');
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('entfernt', () => last('removeMember'), 4000).catch(() => false);
    check('… removeMember mit groups, ohne Sperre', JSON.stringify(last('removeMember')) === JSON.stringify({ action: 'removeMember', chat: COMMUNITY, member: KAI, groups: true, ban: false }), JSON.stringify(last('removeMember')));
    check('… Kai ist nicht mehr in den Mitgliedern', await waitFor('Kai weg', () => page.eval(`!document.querySelector('.community-page .community-member[data-member="${KAI}"]')`), 4000).catch(() => false));
    check('… am eigenen Eintrag kein „Entfernen“ (Admins der Community nicht)', !(await page.eval("MeshCommunities.memberRemovable(S.spaces.find((s) => s.id === COMM.page), COMM.members.get(COMM.page)?.r, COMM.members.get(COMM.page)?.r?.members?.[0])")));
    cm.roster.push({ key: KAI, name: 'Kai Brunner', role: 'member', mine: false, invited: false, anonymous: false, avatarId: null });

    // Stufe 58: Admins der Community ernennen bzw. absetzen – das Handy sagt je Mitglied, was geht (roles).
    check('Stufe 53: noch kein „Zum Admin machen“', !(await page.eval("canUse('communityRoles')")));
    cm.rolesApi = true;
    await page.eval(`(() => { S.app.phoneApi = 58; COMM.members.clear(); openCommunity('${COMMUNITY}'); return true; })()`);
    await waitFor('Kai wieder da', () => page.eval(`!!document.querySelector('.community-page .community-member[data-member="${KAI}"]')`), 4000);
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${KAI}"]').click()`);
    const promoteLabel = await waitFor('Menü Kai 58', () => page.eval("document.querySelector('.menu.community-member-menu .community-member-promote')?.textContent"), 3000).catch(() => null);
    check('Stufe 58: an Kai „Zum Admin machen“, kein „Als Admin entfernen“', promoteLabel === 'Zum Admin machen' && !(await page.eval("!!document.querySelector('.menu.community-member-menu .community-member-demote')")), String(promoteLabel));
    await page.eval("document.querySelector('.menu.community-member-menu .community-member-promote').click()");
    await waitFor('memberRole', () => last('memberRole'), 4000).catch(() => false);
    check('… memberRole mit admin: true', JSON.stringify(last('memberRole')) === JSON.stringify({ action: 'memberRole', chat: COMMUNITY, member: KAI, admin: true }), JSON.stringify(last('memberRole')));
    check('… Kai steht danach als Admin da', await waitFor('Kai Admin', () => page.eval(`/Admin/.test(document.querySelector('.community-page .community-member[data-member="${KAI}"]')?.textContent || '')`), 4000).catch(() => false));
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${KAI}"]').click()`);
    const demoteLabel = await waitFor('Menü Kai Admin', () => page.eval("document.querySelector('.menu.community-member-menu .community-member-demote')?.textContent"), 3000).catch(() => null);
    check('… jetzt „Als Admin entfernen“', demoteLabel === 'Als Admin entfernen', String(demoteLabel));
    await page.eval("document.querySelector('.menu.community-member-menu .community-member-demote').click()");
    await waitFor('memberRole demote', () => last('memberRole')?.admin === false, 4000).catch(() => false);
    check('… memberRole mit admin: false', last('memberRole')?.admin === false && last('memberRole')?.member === KAI, JSON.stringify(last('memberRole')));
    await waitFor('Kai Mitglied', () => page.eval(`!/Admin/.test(document.querySelector('.community-page .community-member[data-member="${KAI}"]')?.textContent || 'Admin')`), 4000).catch(() => false);
    await page.eval(`document.querySelector('.community-page .community-member[data-member="${'ab'.repeat(32)}"]')?.click()`);
    check('… an mir selbst keine Rollen', !(await page.eval("!!document.querySelector('.menu.community-member-menu:not(.leaving) .community-member-promote, .menu.community-member-menu:not(.leaving) .community-member-demote')")));
    await page.eval('closeFloating()');
    cm.rolesApi = false;
    cm.gapsApi = false;

    // Stufe 59: Moderatoren in MeshUp-Gruppen – Admins ernennen sie in der Gruppeninfo, Moderatoren verwalten normale Mitglieder.
    await page.eval('closeCommunityPage(); closeFloating(); true');
    check('Stufe 58: noch keine Moderatoren', !(await page.eval("canUse('groupModerators')")));
    cm.modApi = true;
    cm.changed();
    await page.eval("(() => { S.app.phoneApi = 59; return true; })()");
    await page.eval(`openChat('${BERG}')`);
    await waitFor('Bergtour offen (59)', () => page.eval(`S.open === '${BERG}'`), 3000).catch(() => false);
    await page.eval("openPanel('info')");
    const memberRow = (name) => `[...document.querySelectorAll('#panel .member-row')].find((r) => r.textContent.includes('${name}'))`;
    await waitFor('Mitglied Kai in der Info', () => page.eval(`!!(${memberRow('Kai Brunner')})`), 6000).catch(() => false);
    await page.eval(`(${memberRow('Kai Brunner')}).click()`);
    const modLabel = await waitFor('Menü Kai (59)', () => page.eval("document.querySelector('.menu.member-menu:not(.leaving) .member-moderator-toggle')?.textContent"), 3000).catch(() => null);
    check('Admin: an Kai „Zum Moderator machen“', modLabel === 'Zum Moderator machen', String(modLabel));
    await page.eval("document.querySelector('.menu.member-menu:not(.leaving) .member-moderator-toggle').click()");
    await waitFor('group moderator', () => last('moderator'), 4000).catch(() => false);
    check('… group moderator mit moderator: true', JSON.stringify(last('moderator')) === JSON.stringify({ chat: BERG, action: 'moderator', key: KAI, moderator: true }), JSON.stringify(last('moderator')));
    check(
      '… Kai trägt danach „Moderator“',
      await waitFor('Chip Moderator', () => page.eval(`!!(${memberRow('Kai Brunner')})?.querySelector('.member-moderator')`), 4000).catch(() => false),
    );
    // Als Moderator: aufnehmen und normale Mitglieder entfernen, keine Rechte vergeben, Admins/Moderatoren nicht anfassen.
    await page.eval('(() => { closePanel(); closeFloating(); return true; })()');
    cm.berg.selfAdmin = false;
    cm.selfModerator = true;
    cm.groupMembers.find((x) => x.key === KAI).moderator = true;
    cm.changed();
    await page.eval("openPanel('info')");
    await waitFor('Info als Moderator', () => page.eval(`!!(${memberRow('Lea Sommer')})`), 6000).catch(() => false);
    check('Moderator: „Mitglieder hinzufügen“ da', await waitFor('Hinzufügen', () => page.eval("!!document.querySelector('#panel .member-row.add')"), 3000).catch(() => false));
    await page.eval(`(${memberRow('Lea Sommer')}).click()`);
    const leaMenu = await waitFor('Menü Lea', () => page.eval("(() => { const m = document.querySelector('.menu.member-menu:not(.leaving)'); return m ? [...m.querySelectorAll('button')].map((b) => b.className + '=' + b.textContent) : null; })()"), 3000).catch(() => null);
    check(
      'Moderator: an Lea nur Info und Entfernen (kein Admin, kein Moderator)',
      Array.isArray(leaMenu) && leaMenu.some((x) => /Entfernen|entfernen/.test(x)) && !leaMenu.some((x) => /member-admin|member-moderator-toggle/.test(x)),
      JSON.stringify(leaMenu),
    );
    await page.eval('closeFloating()');
    await page.eval(`(${memberRow('Kai Brunner')}).click()`);
    await sleep(300);
    check('Moderator: an einem anderen Moderator kein Menü', !(await page.eval("!!document.querySelector('.menu.member-menu:not(.leaving)')")));
    // Entfernen und sperren, danach „Gesperrt (1)“ mit „Freigeben“ (Stufe 59, am Computer bisher nicht möglich). Der Klick auf
    // Kai öffnete seine Info – zurück in die Gruppeninfo.
    await page.eval('(() => { closePanel(); closeFloating(); return true; })()');
    await page.eval("openPanel('info')");
    await waitFor('Info als Moderator (sperren)', () => page.eval(`!!(${memberRow('Lea Sommer')})`), 6000).catch(() => false);
    await page.eval(`(${memberRow('Lea Sommer')}).click()`);
    await waitFor('Menü Lea (sperren)', () => page.eval("!!document.querySelector('.menu.member-menu:not(.leaving) .member-ban')"), 3000).catch(() => false);
    check('Moderator: an Lea „Entfernen und sperren“', (await page.eval("document.querySelector('.menu.member-menu:not(.leaving) .member-ban')?.textContent")) === 'Entfernen und sperren');
    await page.eval("document.querySelector('.menu.member-menu:not(.leaving) .member-ban').click()");
    const banTitle = await waitFor('Rückfrage Sperren', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent"), 3000).catch(() => null);
    check('… Rückfrage „Lea Sommer sperren?“', banTitle === 'Lea Sommer sperren?', String(banTitle));
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog .buttons button')].at(-1).click()");
    await waitFor('ban', () => last('ban'), 4000).catch(() => false);
    check('… group ban mit Lea', JSON.stringify(last('ban')) === JSON.stringify({ chat: BERG, action: 'ban', key: 'd4'.repeat(32) }), JSON.stringify(last('ban')));
    const bannedLabel = await waitFor('Gesperrt (1)', () => page.eval("document.querySelector('#panel .group-banned-label')?.textContent"), 4000).catch(() => null);
    check('… „Gesperrt (1)“ mit Lea und „Freigeben“', bannedLabel === 'Gesperrt (1)' && (await page.eval("/Lea Sommer/.test(document.querySelector('#panel .group-banned')?.textContent || '') && !!document.querySelector('#panel .group-banned .group-unban')")), String(bannedLabel));
    await page.eval("document.querySelector('#panel .group-banned .group-unban').click()");
    await waitFor('unban', () => last('unban'), 4000).catch(() => false);
    check('… „Freigeben“: group unban, Liste weg', last('unban')?.key === 'd4'.repeat(32) && (await waitFor('Liste weg', () => page.eval("!document.querySelector('#panel .group-banned')"), 4000).catch(() => false)), JSON.stringify(last('unban')));
    cm.groupMembers.push({ key: 'd4'.repeat(32), name: 'Lea Sommer', mentionName: 'Lea', detail: null, me: false, admin: false, moderator: false, anonymous: false, avatarId: null });
    await page.eval('(() => { closePanel(); closeFloating(); return true; })()');
    cm.berg.selfAdmin = true;
    cm.selfModerator = false;
    cm.modApi = false;
    cm.changed();
    await page.eval('(() => { S.app.phoneApi = 47; COMM.members.clear(); return true; })()');

    // Nur Admins senden – MeshUp-Gruppe.
    await page.eval(`openChat('${SONNTAG}')`);
    const bar = await waitFor('Hinweis statt Eingabe', () => page.eval("document.querySelector('#composer .community-locked-bar')?.textContent"), 3000).catch(() => null);
    check('Sonntagslauf (nur Admins, ich nicht): Hinweis statt Eingabe', bar === 'Nur Admins können Nachrichten senden' && !(await page.eval("!!document.getElementById('input')")), String(bar));
    // Plan Etappe 2: Reaktionen und Stimmen der anderen kommen in Ankündigungsgruppen nur als Zähler (data.Tallies).
    await waitFor('Nachrichten im Sonntagslauf', () => page.eval("S.msgs.some((m) => m.id === 'mt1') && S.msgs.some((m) => m.id === 'pt1')"), 4000).catch(() => false);
    const chip = await page.eval("document.querySelector('.msg[data-id=\"mt1\"] .reaction')?.getAttribute('aria-label') || null");
    check('Ankündigung: Reaktion zählt die anderen mit (❤️ 4)', chip === '❤️ 4', String(chip));
    await page.eval("reactorsDialog(S.msgs.find((m) => m.id === 'mt1'))");
    const reactRows = await waitFor('Reaktionen offen', () => page.eval("(() => { const rows = [...document.querySelectorAll('.overlay .info-row')]; return rows.length ? rows.map((r) => r.innerText.replace(/\\s+/g, ' ').trim()) : null; })()"), 4000).catch(() => null);
    check(
      'Reaktionen: eigene mit Namen, die anderen als „3 weitere Mitglieder“ (kein Platzhalter-Schlüssel)',
      Array.isArray(reactRows) && reactRows.length === 2 && reactRows[0].includes('Du') && reactRows[1].includes('3 weitere Mitglieder') && !reactRows.join(' ').includes('#t'),
      JSON.stringify(reactRows),
    );
    check('… ohne Profilbild-Initialen für die anderen', await page.eval("document.querySelectorAll('.overlay .info-row')[1]?.querySelector('.avatar')?.textContent === ''"));
    await page.eval("document.querySelectorAll('.overlay').forEach((o) => o.remove())");
    await page.eval("votersDialog(S.msgs.find((m) => m.id === 'pt1'))");
    await waitFor('Abstimmungsdetails', () => page.eval("document.querySelectorAll('.votes-dialog .votes-card').length === 2"), 4000).catch(() => false);
    const cards = await page.eval("[...document.querySelectorAll('.votes-dialog .votes-card')].map((c) => ({ count: c.querySelector('.votes-count')?.textContent, others: c.querySelector('.votes-others')?.innerText.trim() || null, rows: c.querySelectorAll('.votes-row').length }))");
    check(
      'Umfrage: Zahl je Antwort samt der anderen, „N weitere Mitglieder“ statt Platzhalter-Namen',
      JSON.stringify(cards) === JSON.stringify([{ count: '2 Stimmen', others: '2 weitere Mitglieder', rows: 0 }, { count: '4 Stimmen', others: '3 weitere Mitglieder', rows: 1 }]),
      JSON.stringify(cards),
    );
    await sleep(100);
    check('… Zeitangaben laufen ohne Fehler weiter (votes-others ist keine votes-row)', await page.eval("(() => { try { document.querySelectorAll('.votes-row').forEach((r) => r.querySelector('.info-sub').textContent); return true; } catch { return false; } })()"));
    await page.eval("document.querySelectorAll('.overlay').forEach((o) => o.remove())");
    await page.eval(`openChat('${ANN}')`);
    check('Ankündigungen als Admin: Eingabe da', await waitFor('Eingabe', () => page.eval("!!document.getElementById('input') && !document.querySelector('#composer .community-locked-bar')"), 3000).catch(() => false));
    await page.eval("openPanel('info')");
    await waitFor('Info der Ankündigungen', () => page.eval("/Gruppeneinstellungen/.test(document.getElementById('panel')?.textContent || '') || !!document.querySelector('#panel .info-list')"), 6000).catch(() => false);
    await sleep(300);
    check('Ankündigungen: kein Schalter (immer nur Admins, keine Info-Sperre)', !(await page.eval("!!document.querySelector('#panel .community-announce')")) && !(await page.eval("!!document.querySelector('#panel .community-locked')")));
    await page.eval('closePanel()');
    // Gewöhnliche MeshUp-Gruppe: Schalter „Nur Admins dürfen senden“.
    await page.eval(`openChat('${BERG}')`);
    await page.eval("openPanel('info')");
    await waitFor('Info Bergtour', () => page.eval("!!document.querySelector('#panel .community-announce input')"), 6000).catch(() => false);
    check('MeshUp-Gruppe: Schalter „Nur Admins dürfen senden“, ohne Info-Sperre', (await page.eval("!!document.querySelector('#panel .community-announce input')")) && !(await page.eval("!!document.querySelector('#panel .community-locked')")));
    await page.eval("document.querySelector('#panel .community-announce input')?.click()");
    await waitFor('Einstellung', () => last('settings'), 4000).catch(() => false);
    check('Schalter: settings mit announce', JSON.stringify(last('settings')) === JSON.stringify({ action: 'settings', chat: BERG, announce: true }), JSON.stringify(last('settings')));
    await page.shot(shots, 'meshcommunity-04-gruppeninfo');
    await page.eval('closePanel()');

    // Stufe 56: Gruppenanrufe ein/aus. Ältere Handys (Stufe 47) bekommen keinen Schalter – mit Stufe 56 sehen Admins ihn auch in
    // den Ankündigungen (dort zunächst aus, ohne Gruppenanruf-Knopf).
    await page.eval(`openChat('${BERG}')`);
    await page.eval("openPanel('info')");
    await waitFor('Info Bergtour (Stufe 47)', () => page.eval("!!document.querySelector('#panel .community-announce input')"), 6000).catch(() => false);
    check('Stufe 47: kein Schalter „Gruppenanrufe“', !(await page.eval("!!document.querySelector('#panel .group-calls')")));
    await page.eval('closePanel()');
    await page.eval("(() => { S.app.phoneApi = 56; return true; })()");
    cm.enableGroupCalls();
    await page.eval(`openChat('${ANN}')`);
    await waitFor('Ankündigungen offen', () => page.eval(`S.open === '${ANN}'`), 3000).catch(() => false);
    await waitFor('callsOff angekommen', () => page.eval(`S.chats.find((c) => c.id === '${ANN}')?.callsOff === true`), 4000).catch(() => false);
    await sleep(200);
    check('Stufe 56: Ankündigungen ohne Gruppenanruf-Knopf (Gruppenanrufe aus)', (await page.eval("document.querySelectorAll('#call-btns button').length")) === 0, String(await page.eval("document.querySelectorAll('#call-btns button').length")));
    await page.eval("openPanel('info')");
    await waitFor('Info der Ankündigungen (Stufe 56)', () => page.eval("!!document.querySelector('#panel .group-calls input')"), 6000).catch(() => false);
    check(
      'Ankündigungen: nur der Schalter „Gruppenanrufe“ (aus), weiter ohne „nur Admins“/Info-Sperre',
      (await page.eval("document.querySelector('#panel .group-calls input')?.checked === false")) &&
        !(await page.eval("!!document.querySelector('#panel .community-announce')")) &&
        !(await page.eval("!!document.querySelector('#panel .community-locked')")),
    );
    await page.eval('closePanel()');
    await page.eval(`openChat('${BERG}')`);
    await waitFor('Bergtour offen', () => page.eval(`S.open === '${BERG}'`), 3000).catch(() => false);
    await sleep(200);
    check('Gruppe mit Gruppenanrufen: Knopf da', (await page.eval("document.querySelectorAll('#call-btns button').length")) === 1);
    await page.eval("openPanel('info')");
    await waitFor('Info Bergtour (Stufe 56)', () => page.eval("!!document.querySelector('#panel .group-calls input')"), 6000).catch(() => false);
    check('Bergtour: Schalter „Gruppenanrufe“', await page.eval("!!document.querySelector('#panel .group-calls input')"));
    const callsBefore = cm.commands.filter((c) => c.action === 'settings').length;
    const wasOn = await page.eval("document.querySelector('#panel .group-calls input')?.checked === true");
    await page.eval("document.querySelector('#panel .group-calls input')?.click()");
    await waitFor('Einstellung calls', () => cm.commands.filter((c) => c.action === 'settings').length > callsBefore, 4000).catch(() => false);
    check('Schalter: settings mit calls', wasOn && JSON.stringify(last('settings')) === JSON.stringify({ action: 'settings', chat: BERG, calls: false }), JSON.stringify(last('settings')));
    await page.eval('closePanel()');
    await waitFor('Knopf weg', () => page.eval("document.querySelectorAll('#call-btns button').length === 0"), 4000).catch(() => false);
    check('Gruppenanrufe aus: Knopf weg (auch für Admins)', (await page.eval("document.querySelectorAll('#call-btns button').length")) === 0);
    // Wer nicht Admin ist, sieht statt des Schalters den Hinweis „Von den Admins ausgeschaltet“.
    cm.berg.selfAdmin = false;
    cm.changed();
    await page.eval("openPanel('info')");
    await waitFor('Hinweis Gruppenanrufe aus', () => page.eval("!!document.querySelector('#panel .group-calls-off')"), 6000).catch(() => false);
    check(
      'Nicht-Admin: Hinweis „Von den Admins ausgeschaltet“ statt Schalter',
      (await page.eval("document.querySelector('#panel .group-calls-off')?.textContent || ''")).includes('Von den Admins ausgeschaltet') && !(await page.eval("!!document.querySelector('#panel .group-calls input')")),
      await page.eval("document.querySelector('#panel .group-calls-off')?.textContent || ''"),
    );
    await page.eval('closePanel()');
    cm.berg.selfAdmin = true;
    cm.changed();
    // Wie vorher (Stufe 47, ohne callsOff), damit spätere Prüfungen unverändert laufen.
    cm.callsApi = false;
    for (const c of cm.groups.concat(cm.berg)) delete c.callsOff;
    cm.changed();
    await page.eval("(() => { S.app.phoneApi = 47; return true; })()");

    // Neue Community: MeshUp zuerst.
    await page.eval("document.querySelector('.rail-btn[data-section=communities]').click()");
    await waitFor('Übersicht', () => page.eval("!!document.querySelector('.community-new')"), 3000);
    await page.eval('closeCommunityPage?.(); true').catch(() => false);
    await waitFor('Knopf', () => page.eval("!!document.querySelector('.community-new')"), 3000);
    await page.eval("document.querySelector('.community-new').click()");
    await waitFor('Dialog', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog h3')?.textContent === 'Neue Community'"), 3000);
    const hint = await page.eval("document.querySelector('.overlay:not(.leaving) .community-new-hint')?.textContent || ''");
    check('Neue Community: MeshUp vorgewählt (Hinweis ohne Server)', /Ohne Server/.test(hint), hint);
    // Auswahl des Netzes im Stil der Menüs (meshselect.js) statt <select>: über dem Dialog, Klick und Tastatur, Escape
    // schließt nur die Liste. Ein zweites Netz (wie mit verbundener WhatsApp-Bridge) kommt erst jetzt dazu, damit die
    // Auswahl erscheint: Dialog dafür einmal schließen und neu öffnen.
    await page.eval("(() => { if (Array.isArray(COMM.networks) && COMM.networks.length === 1) COMM.networks.push({ bridge: 'b'.repeat(64), network: 'whatsapp', login: 'l1', label: 'WhatsApp', account: null, maxName: 25 }); document.querySelector('.overlay:not(.leaving)')?.remove(); document.querySelector('.community-new').click(); return true; })()");
    await waitFor('Dialog mit Auswahl', () => page.eval("!!document.querySelector('.overlay:not(.leaving) .community-dialog .mesh-select')"), 3000).catch(() => false);
    const sel = await page.eval(`(async () => {
      const wait = (ms) => new Promise((r) => setTimeout(r, ms));
      const dlg = () => document.querySelector('.overlay:not(.leaving) .community-dialog');
      const field = dlg().querySelector('.mesh-select');
      if (!field) return { field: false, native: !!dlg().querySelector('select') };
      const out = { field: true, native: !!dlg().querySelector('select'), label: field.textContent.trim() };
      field.click();
      await wait(50);
      const menu = document.querySelector('.menu.select-menu:not(.leaving)');
      out.items = [...menu.querySelectorAll('[role=option]')].map((b) => b.textContent.trim());
      const r = menu.getBoundingClientRect();
      out.onTop = !!document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2)?.closest('.menu.select-menu');
      out.checked = menu.querySelector('[aria-selected=true]')?.textContent.trim();
      // Pfeil runter, dann Enter (Klick auf den fokussierten Eintrag) wählt den zweiten.
      document.activeElement.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }));
      document.activeElement.click();
      await wait(50);
      out.afterKey = { value: field.value, label: field.textContent.trim(), menu: !!document.querySelector('.menu.select-menu:not(.leaving)'), hint: dlg().querySelector('.community-new-hint').textContent };
      // Wieder öffnen, Escape: nur die Liste zu, der Dialog bleibt.
      field.click();
      await wait(50);
      document.activeElement.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      await wait(50);
      out.afterEscape = { menu: !!document.querySelector('.menu.select-menu:not(.leaving)'), dialog: !!dlg(), focus: document.activeElement === field };
      // Zurück auf MeshUp per Klick.
      field.click();
      await wait(50);
      document.querySelector('.menu.select-menu:not(.leaving) [role=option]').click();
      await wait(50);
      out.back = { value: field.value, hint: dlg().querySelector('.community-new-hint').textContent };
      return out;
    })()`);
    check('Neue Community: Netz-Auswahl im Stil der Menüs, nicht <select>', sel.field && !sel.native && /MeshUp/.test(sel.label), JSON.stringify(sel));
    if (sel.field) {
      check('… Liste über dem Dialog, MeshUp mit Haken zuerst', sel.onTop && sel.items.length >= 2 && /MeshUp/.test(sel.items[0]) && /MeshUp/.test(sel.checked || ''), JSON.stringify({ onTop: sel.onTop, items: sel.items, checked: sel.checked }));
      check('… Pfeil runter + Enter wählt das Netz (Liste zu, Hinweis wechselt)', sel.afterKey.value === '1' && !sel.afterKey.menu && !/Ohne Server/.test(sel.afterKey.hint), JSON.stringify(sel.afterKey));
      check('… Escape schließt nur die Liste, der Dialog bleibt', !sel.afterEscape.menu && sel.afterEscape.dialog && sel.afterEscape.focus, JSON.stringify(sel.afterEscape));
      check('… Klick wählt MeshUp wieder', sel.back.value === '0' && /Ohne Server/.test(sel.back.hint), JSON.stringify(sel.back));
    }
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .community-dialog .community-field input'); i.value = 'Radgruppe'; i.dispatchEvent(new Event('input', { bubbles: true })); const d = document.querySelector('.overlay:not(.leaving) .community-dialog textarea'); d.value = 'Touren am Wochenende'; d.dispatchEvent(new Event('input', { bubbles: true })); [...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click(); return true; })()");
    await waitFor('erstellt', () => last('create'), 4000).catch(() => false);
    check('Neue Community: create mit mesh, Name und Beschreibung', JSON.stringify(last('create')) === JSON.stringify({ action: 'create', mesh: true, name: 'Radgruppe', description: 'Touren am Wochenende' }), JSON.stringify(last('create')));
    check('… ihre Seite öffnet sich', await waitFor('Seite der neuen', () => page.eval("document.querySelector('.community-page h2')?.textContent === 'Radgruppe'"), 4000).catch(() => false));

    // Verlassen.
    await page.eval(`openCommunity('${COMMUNITY}')`);
    await waitFor('Seite', () => page.eval("!!document.querySelector('.community-page .community-leave')"), 3000);
    await page.eval("document.querySelector('.community-page .community-leave').click()");
    const leaveTitle = await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .community-dialog h3')?.textContent"), 3000);
    check('Verlassen: Rückfrage mit Gruppen', /verlassen\?/.test(leaveTitle) && (await page.eval("!!document.querySelector('.overlay:not(.leaving) .community-leave-groups')")), leaveTitle);
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('verlassen', () => last('leave'), 4000).catch(() => false);
    check('Verlassen: leave ohne Gruppen', JSON.stringify(last('leave')) === JSON.stringify({ action: 'leave', chat: COMMUNITY, groups: false }), JSON.stringify(last('leave')));
    check('… die Community ist weg', await waitFor('weg', () => page.eval(`!S.spaces.some((s) => s.id === '${COMMUNITY}') && !document.querySelector('.community-page')`), 4000).catch(() => false));

    // Stufe 53: Community löschen (die Demo-Community kommt dafür zurück) – Rückfrage, dissolve, aufgelöst, aus der Liste.
    cm.gapsApi = true;
    cm.community.selfAdmin = true;
    for (const c of [cm.groups[1], cm.groups[0], cm.community]) if (!cm.chats.includes(c)) cm.chats.unshift(c);
    cm.groups[1].parent = COMMUNITY;
    cm.state = [
      { id: ANN, name: 'Lauftreff Süd', defaultSub: true, members: 14 },
      { id: SONNTAG, name: 'Sonntagslauf', defaultSub: false, members: 6 },
      { id: INTERVALL, name: 'Intervalltraining', defaultSub: false, members: 9 },
    ];
    cm.changed();
    await page.eval('(() => { S.app.phoneApi = 53; refreshRail(); return true; })()');
    await waitFor('Community zurück', () => page.eval(`S.spaces.some((s) => s.id === '${COMMUNITY}')`), 4000);
    await page.eval(`openCommunity('${COMMUNITY}')`);
    await waitFor('Löschen da', () => page.eval("!!document.querySelector('.community-page .community-delete')"), 4000);
    await sleep(300);
    await page.eval("document.querySelector('.community-page .community-delete').click()");
    const del = await waitFor('Rückfrage Löschen', () => page.eval("(() => { const d = document.querySelector('.overlay:not(.leaving) .community-dialog'); return d ? { title: d.querySelector('h3').textContent, text: d.querySelector('.community-delete-text')?.textContent, groups: d.querySelector('.community-delete-groups')?.textContent } : null; })()"), 3000).catch(() => null);
    check('Löschen: Rückfrage mit Erklärung (aufgelöst für alle, Ankündigungen enden, Gruppen bleiben)', del && /„Lauftreff Süd[^“]*“ löschen\?/.test(del.title) && /nicht rückgängig/.test(del.text || '') && /Ankündigungen enden/.test(del.text || '') && /\d Gruppen bleiben als normale Gruppen/.test(del.groups || ''), JSON.stringify(del));
    if (shots) await page.shot(shots, 'mesh-community-loeschen');
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .community-dialog .buttons button')].at(-1).click()");
    await waitFor('aufgelöst', () => last('dissolve'), 4000).catch(() => false);
    check('… dissolve mit der Community', JSON.stringify(last('dissolve')) === JSON.stringify({ action: 'dissolve', chat: COMMUNITY }), JSON.stringify(last('dissolve')));
    const gone = await waitFor('Seite aufgelöst', () => page.eval("(() => { const p = document.querySelector('.community-page.dissolved'); return p ? { sub: p.querySelector('.community-dissolved')?.textContent, hint: p.querySelector('.community-dissolved-hint')?.textContent, dismiss: !!p.querySelector('.community-dismiss'), leave: !!p.querySelector('.community-leave'), groups: !!p.querySelector('.community-groups') } : null; })()"), 4000).catch(() => null);
    check('… Seite: „Community wurde aufgelöst“, Hinweis, „Aus der Liste entfernen“ – ohne Gruppen und Verlassen', gone && gone.sub === 'Community wurde aufgelöst' && /normale Gruppen/.test(gone.hint || '') && gone.dismiss && !gone.leave && !gone.groups, JSON.stringify(gone));
    if (shots) await page.shot(shots, 'mesh-community-aufgeloest');
    await page.eval('closeCommunityPage(); true');
    const goneCard = await waitFor('Übersicht aufgelöst', () => page.eval(`document.querySelector('.community-card[data-community="${COMMUNITY}"] .community-dissolved')?.textContent`), 3000).catch(() => null);
    check('… in der Übersicht mit „Community wurde aufgelöst“', goneCard === 'Community wurde aufgelöst', String(goneCard));
    check('… Sonntagslauf gehört zu keiner Community mehr', await page.eval(`!S.chats.find((c) => c.id === '${SONNTAG}')?.parent`));
    await page.eval(`openCommunity('${COMMUNITY}')`);
    await waitFor('Aus der Liste', () => page.eval("!!document.querySelector('.community-page .community-dismiss')"), 3000);
    await page.eval("document.querySelector('.community-page .community-dismiss').click()");
    await waitFor('dismiss', () => last('dismiss'), 4000).catch(() => false);
    check('„Aus der Liste entfernen“: dismiss, die Community ist weg', last('dismiss')?.chat === COMMUNITY && (await waitFor('weg', () => page.eval(`!S.spaces.some((s) => s.id === '${COMMUNITY}')`), 4000).catch(() => false)), JSON.stringify(last('dismiss')));
    await page.eval('(() => { S.app.phoneApi = 52; return true; })()');
    check('Handy unter Stufe 53: kein Löschen, kein Entfernen', !(await page.eval("canUse('communityDissolve')")) && !(await page.eval("canUse('communityRemove')")));
    await page.eval('(() => { S.app.phoneApi = 47; return true; })()');

    // Ältere Handy-App (Stufe 46): MeshUp gesperrt.
    await page.eval('S.app.phoneApi = 46; refreshRail(); true');
    check('Ältere Handy-App: MeshUp-Communitys gesperrt', (await page.eval("canUse('meshCommunities')")) === false && (await page.eval("canUse('communities')")) === true);
    await page.eval('S.app.phoneApi = 47; refreshRail(); true');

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
