'use strict';

/**
 * Ende-zu-Ende-Test: Feed am Computer (Funktionsstufen 62 bis 66, feed.js), ohne echtes Handy. Startet MeshUp unsichtbar und koppelt
 * ein simuliertes Handy (phone-sim.js) mit dem Beispiel-Feed (DemoFeed). Geprüft wird über das DevTools-Protokoll:
 *
 *  - Leiste links: „Feed“ nach „Status“, Punkt bei neuen Beiträgen; die Zeitleiste meldet „angesehen“,
 *  - Beitragskarte: Fotos im Raster, Video mit Abspielknopf und Länge, Linkkarte, Reaktions-Chips, geteilter Beitrag
 *    („… hat geteilt“), Ausgeblendete fehlen, weitere Seiten, Hashtag-Chips als Filter,
 *  - Reagieren (Herz, Schnellauswahl), Beitrag mit Kommentaren und Bezug, Kommentieren und Antworten, Hashtag antippen,
 *    Fotos im Vollbild durchblättern, Video im Vollbild,
 *  - Feed eines Kontos („Profil öffnen“/„Beiträge ansehen“, Folgen), Personen (Reiter, Folgen, Follower entfernen,
 *    Ausgeblendete einblenden),
 *  - „Neuer Beitrag“ mit Text und Fotos (hochgeladen), Kommentar mit Foto, Löschen, fremden Kommentar entfernen, Im Feed teilen,
 *  - In Chat teilen → im Chat die Karte „Beitrag im Feed“, ein Klick öffnet den Beitrag; „Im Feed posten“ aus dem Chat,
 *    „Feed“ in der Info eines Kontakts,
 *  - Stufe 63: Zahl neuer Beiträge an der Leiste, eigenen Beitrag bearbeiten („bearbeitet“ an der Karte), Follower erwähnen
 *    (Vorschläge, Hervorhebung, Klick öffnet den Feed des Kontos), GIF posten und abspielen, Video vor dem Posten zuschneiden,
 *    Hinweise als Benachrichtigung (MESHUP_NOTIFY_LOG) und ihr Ziel,
 *  - Stufe 64: Suche über der Zeitleiste, Folge-Anfragen annehmen und ablehnen (auch aus der Benachrichtigung), „Folge
 *    mir“-Link mit QR-Code, Feed-Einstellungen, Teilen mit Kommentar, Entwurf des Handys, Blockieren am Beitrag, Video
 *    läuft in der Karte; mit Stufe 63 nichts davon,
 *  - Stufe 65: Umfrage in der Karte (Balken, Prozent, Zahl; abstimmen, ändern, zurücknehmen, beendet, am geteilten Abbild)
 *    und beim Verfassen, „Später posten“ (Schnellwahl, Datum und Uhrzeit) mit der Liste „Geplant“ im eigenen Feed („Jetzt
 *    posten“, „Löschen“), Fotos in hoher Qualität (Schalter, volle Datei in Karte und Vollbild, „Vorschau“ solange sie am
 *    Handy lädt); mit Stufe 64 nichts davon,
 *  - Stufe 66: Mehrfachauswahl (eckige Kästchen, „N Personen haben abgestimmt“, Anteile an den Abstimmenden, Schalter beim
 *    Verfassen), „Stimmen ansehen“ und „Umfrage beenden“ an der eigenen Umfrage, geplanten Beitrag bearbeiten (Text,
 *    Umfrage, Zeitpunkt; Kopien am Handy behalten, entfernen, durch eine neue Datei ersetzen), große Dateien auf Klick mit
 *    Fortschritt (Foto über 8 MB, Video über 20 MB, Foto, das das Handy noch nicht hat); mit Stufe 65 nichts von den
 *    ersten dreien,
 *  - mit älterer Handy-App (Stufe 62) nichts davon; mit Stufe 61 die Leiste gesperrt und im Chat Link und Linkvorschau wie bisher.
 *
 *   node tools/feed-e2e.js [--dir <absoluter Datenordner>] [--port 47562] [--debug-port 9562] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoFeed, demoPng } = require('./phone-sim');
const { giveFiles } = require('./page-files');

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
    await sleep(300);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }

  close() {
    this.ws.close();
  }
}

const { LUCAS, MAMA, STEVEN, TOM, JANA, NORA, ME } = DemoFeed;
const card = (author, id) => `#feed-list [data-post="${author}/${id}"]`;

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-feed-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47562));
  const debugPort = Number(arg('debug-port', 9562));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const notesFile = path.join(dir, 'notes.jsonl');
  fs.writeFileSync(notesFile, '');
  const notes = () => fs.readFileSync(notesFile, 'utf8').split('\n').filter(Boolean).map((l) => JSON.parse(l)).filter((n) => !n.t);
  const env = { ...process.env, MESHUP_NOTIFY_LOG: notesFile, MESHUP_NOTIFY_PRESS: '0', MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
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
    const feed = demo.addFeedDemo();
    const last = (action) => feed.requests.filter((r) => !action || r.action === action).at(-1) || null;
    const count = (action) => feed.requests.filter((r) => r.action === action).length;
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler: demo,
      features: { calls: 1, api: 66, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    check('Handy meldet Stufe 66', (await page.eval('S.app?.phoneApi')) === 66, String(await page.eval('S.app?.phoneApi')));
    await waitFor('Chatliste', () => page.eval(`!!document.querySelector('#chat-list [data-chat="aa11"]')`), 8000);
    const click = (sel) => page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) throw new Error('fehlt: ' + ${JSON.stringify(sel)}); el.click(); return true; })()`);
    const text = (sel) => page.eval(`document.querySelector(${JSON.stringify(sel)})?.textContent ?? null`);
    const has = (sel) => page.eval(`!!document.querySelector(${JSON.stringify(sel)})`);
    const menuItem = (label) => page.eval(`(() => { const b = [...document.querySelectorAll('.menu:not(.leaving) button')].find((x) => x.textContent.trim() === ${JSON.stringify(label)}); if (!b) throw new Error('Menüeintrag fehlt: ' + ${JSON.stringify(label)} + ' in ' + [...document.querySelectorAll('.menu:not(.leaving) button')].map((x) => x.textContent).join('|')); b.click(); return true; })()`);
    // Der oberste offene Dialog – einer, der gerade ausgeblendet wird (.leaving), zählt nicht.
    const confirm = () => page.eval("(() => { const o = [...document.querySelectorAll('.overlay:not(.leaving)')].at(-1); const b = o?.querySelector('.dialog .buttons button:last-child'); if (!b) throw new Error('kein Dialog zum Bestätigen'); b.click(); return true; })()");

    // Leiste: „Feed“ nach „Status“, Zahl neuer Beiträge (Ereignis „feed“ bzw. beim ersten Laden) – wie „Feed (2)“ in der App.
    const rail = await page.eval("[...document.querySelectorAll('#rail .rail-btn')].map((b) => b.dataset.section)");
    check('Leiste: „Feed“ nach „Status“', rail.join(',') === 'chats,status,feed,calls,communities,settings,profile', rail.join(','));
    feed.changed();
    await waitFor('Zahl am Feed', async () => (await text('.rail-btn[data-section=feed] .rail-badge')) === '2', 4000);
    check('Leiste: Zahl neuer Beiträge („2“) statt eines Punkts', !(await has('.rail-btn[data-section=feed] .rail-badge.dot')));

    // Zeitleiste.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p1')), 6000);
    check('Zeitleiste: 30 Beiträge der ersten Seite', (await page.eval("document.querySelectorAll('#feed-list .feed-card').length")) === 30);
    await waitFor('angesehen', () => count('seen') > 0, 4000);
    check('Zeitleiste angesehen: „seen“ ans Handy, Zahl weg', !(await has('.rail-btn[data-section=feed] .rail-badge')));
    check('Oben „Was gibt’s Neues?“ und die Personen', (await text('.feed-prompt')) === 'Was gibt’s Neues?' && (await has('.side-head .feed-people-btn')));
    check('Karte: Name, Text mit Hashtag und Link', /Lucas Brandt/.test(await text(`${card(LUCAS, 'p1')} .feed-name`)) && (await page.eval(`document.querySelectorAll('${card(LUCAS, 'p1')} .feed-text a.feed-tag').length`)) === 2 && (await page.eval(`document.querySelectorAll('${card(LUCAS, 'p1')} .feed-text a:not(.feed-tag)').length`)) === 1);
    check('Karte: drei Fotos im Raster', await page.eval(`document.querySelectorAll('${card(LUCAS, 'p1')} .feed-media.grid-three .feed-tile').length === 3`));
    await waitFor('Foto geladen', () => has(`${card(LUCAS, 'p1')} .feed-tile img`), 6000);
    check('Karte: Fotos kommen per „feedMedia“', true);
    check('Karte: Linkkarte mit Titel', /Packliste Schweden/.test((await text(`${card(LUCAS, 'p1')} .link-card`)) || ''));
    const chips = await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p1')} .feed-chips .reaction')].map((c) => c.textContent)`);
    check('Karte: Reaktions-Chips mit Zahl', chips.join('|') === '❤️2|👍1', chips.join('|'));
    check('Karte: Zahl der Kommentare und Reaktionen', (await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p1')} .feed-action span')].map((s) => s.textContent).join(',')`)) === '2,3');
    check('Video: Abspielknopf und Länge', (await has(`${card(LUCAS, 'p2')} .feed-video .feed-play`)) && (await text(`${card(LUCAS, 'p2')} .feed-duration`)) === '0:42');
    check('Geteilter Beitrag: „… hat geteilt“, Kopf = Original', /Lucas Brandt hat geteilt/.test(await text(`${card(LUCAS, 'b1')} .feed-boosted`)) && (await text(`${card(LUCAS, 'b1')} .feed-name`)) === 'Jana Weber');
    check('Ausgeblendete (Tom) stehen nicht in der Zeitleiste', !(await has(card(TOM, 'p4'))));
    check('Eigener Beitrag: kein „Im Feed teilen“', (await page.eval(`document.querySelectorAll('${card(ME, 'p3')} .feed-action').length`)) === 4 && (await page.eval(`document.querySelectorAll('${card(LUCAS, 'p1')} .feed-action').length`)) === 5);
    await page.shot(shots, '01-zeitleiste');

    // Weitere Seite.
    await page.eval("(() => { const l = document.getElementById('feed-list'); l.scrollTop = l.scrollHeight; l.dispatchEvent(new Event('scroll')); return true; })()");
    await waitFor('zweite Seite', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length > 30"), 5000);
    check('Blättern: weitere Beiträge beim Rollen ans Ende', (await page.eval("document.querySelectorAll('#feed-list .feed-card').length")) === 38 && last('timeline').beforeId != null, String(await page.eval("document.querySelectorAll('#feed-list .feed-card').length")));
    await page.eval("document.getElementById('feed-list').scrollTop = 0");

    // Hashtag-Chips.
    const tagChips = await page.eval("[...document.querySelectorAll('.feed-tags .chip')].map((c) => c.textContent)");
    check('Hashtag-Chips: häufigste zuerst', tagChips[0] === '#urlaub' && tagChips.includes('#schweden') && tagChips.includes('#hafenfest'), tagChips.join(','));
    await click('.feed-tags .chip[data-tag=urlaub]');
    await waitFor('gefiltert', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length === 2"), 5000);
    check('Hashtag-Filter: nur Beiträge mit #urlaub, Chip gewählt', (await last('timeline').tag) === 'urlaub' && (await has('.feed-tags .chip.on[data-tag=urlaub]')));
    await click('.feed-tags .chip[data-tag=urlaub]');
    await waitFor('alle', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length >= 30"), 5000);

    // Reagieren: Herz, dann Schnellauswahl.
    await click(`${card(LUCAS, 'p2')} .feed-heart`);
    await waitFor('Herz', () => last('react')?.emoji === '❤️', 4000);
    await waitFor('Herz gesetzt', () => has(`${card(LUCAS, 'p2')} .feed-heart.on`), 4000);
    check('Herz: Reaktion ❤️ ans Handy, Herz gefüllt mit Zahl', last('react').post === 'p2' && (await text(`${card(LUCAS, 'p2')} .feed-heart span`)) === '1');
    await click(`${card(LUCAS, 'p2')} .feed-react`);
    await waitFor('Schnellauswahl', () => has('.popover.feed-reactions-pop'), 3000);
    check('Schnellauswahl: sechs Emoji und „+“', (await page.eval("document.querySelectorAll('.feed-reactions-pop button').length")) === 7 && (await has('.feed-reactions-pop button.mine')));
    await page.eval("[...document.querySelectorAll('.feed-reactions-pop button')].find((b) => b.textContent === '😂').click()");
    await waitFor('😂', () => last('react')?.emoji === '😂', 4000);
    await waitFor('Chip', () => page.eval(`document.querySelector('${card(LUCAS, 'p2')} .feed-chips .reaction.mine')?.textContent === '😂1'`), 4000);
    check('Schnellauswahl: andere Reaktion ersetzt das Herz (Chip markiert)', true);
    await click(`${card(LUCAS, 'p2')} .feed-chips .reaction.mine`);
    await waitFor('zurückgenommen', () => last('react')?.emoji === null, 4000);
    check('Eigenen Chip antippen nimmt die Reaktion zurück', true);
    await click(`${card(ME, 'p3')} .feed-heart`);
    await waitFor('eigener', () => last('react')?.post === 'p3', 4000);
    check('Reagieren auch auf den eigenen Beitrag', last('react').author === ME && last('react').emoji === '❤️');

    // Beitrag mit Kommentaren.
    await click(`${card(LUCAS, 'p1')} .feed-body`);
    await waitFor('Beitrag', () => has('#feed-list.feed-thread .feed-card.comment'), 5000);
    check('Beitrag: Überschrift „Beitrag“, zwei Kommentare', (await text('.side-head.sub h2')) === 'Beitrag' && (await page.eval("document.querySelectorAll('#feed-list .feed-card.comment').length")) === 2);
    check('Antwort auf einen Kommentar zeigt den Bezug', (await text(`${card(STEVEN, 'c2')} .feed-quote-name`)) === 'Anna' && /Neid!/.test(await text(`${card(STEVEN, 'c2')} .feed-quote-text`)));
    await page.shot(shots, '02-beitrag');
    await click(`${card(STEVEN, 'c2')} .feed-reply`);
    await waitFor('Antwort an', () => has('.feed-answering'), 3000);
    check('„Antworten“: „Antwort an Steven Burghardt“ über dem Eingabefeld, Feld hat den Fokus', /Antwort an Steven Burghardt/.test(await text('.feed-answering')) && (await page.eval("document.activeElement?.id === 'feed-comment'")));
    await page.eval("(() => { const i = document.getElementById('feed-comment'); i.value = 'Dann zu dritt! #urlaub'; i.dispatchEvent(new Event('input')); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); return true; })()");
    await waitFor('Kommentar gesendet', () => last('send')?.text === 'Dann zu dritt! #urlaub', 4000);
    check('Kommentar: „send“ mit reply und quote', last('send').reply?.id === 'p1' && last('send').reply?.author === LUCAS && last('send').quote?.id === 'c2');
    await waitFor('Kommentar steht da', () => page.eval("document.querySelectorAll('#feed-list .feed-card.comment').length === 3"), 5000);
    check('Neuer Kommentar erscheint mit Bezug, Feld ist leer', (await page.eval("document.getElementById('feed-comment').value")) === '' && !(await has('.feed-answering')) && (await page.eval("[...document.querySelectorAll('#feed-list .feed-card.comment')].at(-1).querySelector('.feed-quote-name')?.textContent")) === 'Steven Burghardt');
    check('Eigener Kommentar: „Löschen“ im Menü, fremder unter fremdem Beitrag nicht', await page.eval(`(() => { const own = [...document.querySelectorAll('#feed-list .feed-card.comment')].at(-1); own.querySelector('.feed-more').click(); const a = [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent); closeFloating(); document.querySelector('${card(STEVEN, 'c2')} .feed-more').click(); const b = [...document.querySelectorAll('.menu:not(.leaving) button')].map((x) => x.textContent); closeFloating(); return a.includes('Löschen') && !b.includes('Löschen'); })()`));

    // Fotos im Vollbild durchblättern.
    await click(`${card(LUCAS, 'p1')} .feed-tile`);
    await waitFor('Vollbild', () => has('.viewer .v-body img'), 4000);
    await waitFor('Bild im Vollbild', () => page.eval("!!document.querySelector('.viewer .v-body img')?.src"), 5000);
    const firstSrc = await page.eval("document.querySelector('.viewer .v-body img').src");
    check('Vollbild: Name des Verfassers, „Zurück“ versteckt, „Weiter“ da', (await text('.viewer .v-info b')) === 'Lucas Brandt' && (await page.eval("document.querySelector('.viewer .v-nav.prev').hidden && !document.querySelector('.viewer .v-nav.next').hidden")));
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true }))");
    await waitFor('nächstes Foto', () => page.eval(`(() => { const s = document.querySelector('.viewer .v-body img')?.src; return !!s && s !== ${JSON.stringify(firstSrc)}; })()`), 5000);
    check('Vollbild: Pfeil rechts blättert zum nächsten Foto', true);
    await page.shot(shots, '03-vollbild');
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('Vollbild zu', async () => !(await has('.viewer')), 3000);
    check('Escape schließt das Vollbild, der Beitrag bleibt offen', await has('#feed-list.feed-thread'));

    // Hashtag antippen → Seite des Hashtags; Escape zurück.
    await click(`${card(LUCAS, 'p1')} .feed-text a.feed-tag[data-tag=schweden]`);
    await waitFor('Hashtag-Seite', () => has('#feed-list.feed-tag-page .feed-card'), 5000);
    check('Hashtag antippen: Seite „#schweden“ mit den Beiträgen', (await text('.side-head.sub h2')) === '#schweden' && (await page.eval("document.querySelectorAll('#feed-list .feed-card').length")) === 1);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('zurück im Beitrag', () => has('#feed-list.feed-thread'), 3000);
    check('Escape führt eine Seite zurück', true);

    // Profil: Kontakt → Auswahl; Beiträge ansehen.
    await click(`${card(LUCAS, 'p1')} .feed-person`);
    await waitFor('Auswahl', () => has('.menu.feed-person-menu'), 3000);
    check('Bild/Name eines Kontakts: „Profil öffnen“ oder „Beiträge ansehen“', (await page.eval("[...document.querySelectorAll('.feed-person-menu:not(.leaving) button')].map((b) => b.textContent).join('|')")) === 'Profil öffnen|Beiträge ansehen');
    await menuItem('Beiträge ansehen');
    await waitFor('Feed eines Kontos', () => has('#feed-list.feed-profile .feed-hero'), 5000);
    check('Feed eines Kontos: Name, „Folgt dir“, „Folge ich“', /Lucas Brandt/.test(await text('.feed-hero h2')) && /Folgt dir/.test(await text('.feed-hero-text')) && (await text('.feed-hero .feed-follow')) === 'Folge ich');
    check('Feed eines Kontos: seine Beiträge, Kopf führt nirgendwohin', (await page.eval("document.querySelectorAll('#feed-list.feed-profile .feed-card').length")) >= 30 && (await page.eval("document.querySelector('#feed-list.feed-profile .feed-card .feed-person').disabled")));
    check('Feed eines Kontos: Bild und Name führen zum Profil des Kontakts', await page.eval("document.querySelector('.feed-hero-top').tagName === 'BUTTON'"));
    await page.shot(shots, '04-profil');
    await page.eval("[...document.querySelectorAll('.feed-hero .feed-text-btn')].find((b) => /ausblenden/.test(b.textContent)).click()");
    await waitFor('ausgeblendet', () => last('mute')?.key === LUCAS && last('mute').muted === true, 4000);
    await waitFor('Knopf dreht sich', () => page.eval("[...document.querySelectorAll('.feed-hero .feed-text-btn')].some((b) => /wieder in meinem Feed zeigen/.test(b.textContent))"), 4000);
    check('Ausblenden im Profil: „mute“ ans Handy, Knopf bietet „wieder zeigen“', true);
    await page.eval("[...document.querySelectorAll('.feed-hero .feed-text-btn')].find((b) => /wieder/.test(b.textContent)).click()");
    await waitFor('eingeblendet', () => last('mute')?.muted === false, 4000);

    // Personen.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline .feed-card'), 5000);
    await click('.side-head .feed-people-btn');
    await waitFor('Personen', () => has('#feed-list.feed-people .feed-person-row'), 5000);
    check('Personen: Reiter „Folge ich · Follower · Kontakte“, zuerst „Folge ich“', (await page.eval("[...document.querySelectorAll('.feed-tabs button')].map((b) => b.textContent).join('|')")) === 'Folge ich|Follower|Kontakte' && (await page.eval("[...document.querySelectorAll('.feed-person-row .feed-row-name > span')].map((s) => s.textContent).join('|')")) === 'Lucas Brandt|Tom Kälkert');
    await page.eval("document.querySelectorAll('.feed-tabs button')[2].click()");
    await waitFor('Kontakte', () => has(`.feed-person-row[data-key="${MAMA}"]`), 3000);
    check('Kontakte: wem ich noch nicht folge zuerst, Knopf „Folgen“', (await page.eval("document.querySelector('.feed-person-row').dataset.key")) !== LUCAS && (await text(`.feed-person-row[data-key="${MAMA}"] .feed-follow`)) === 'Folgen');
    await click(`.feed-person-row[data-key="${MAMA}"] .feed-follow`);
    await waitFor('Angefragt', async () => (await text(`.feed-person-row[data-key="${MAMA}"] .feed-follow`)) === 'Angefragt', 5000);
    check('Folgen: „follow“ ans Handy, Knopf „Angefragt“', last('follow').key === MAMA && last('follow').follow === true);
    await page.shot(shots, '05-personen');
    await page.eval("document.querySelectorAll('.feed-tabs button')[1].click()");
    await waitFor('Follower', () => has(`.feed-person-row[data-key="${STEVEN}"]`), 3000);
    await click(`.feed-person-row[data-key="${STEVEN}"] .icon-btn`);
    await menuItem('Follower entfernen');
    await waitFor('Follower weg', async () => last('removeFollower')?.key === STEVEN && !(await has(`.feed-person-row[data-key="${STEVEN}"]`)), 5000);
    check('Follower entfernen: Menü ⋮, „removeFollower“ ans Handy', true);
    // Wer darf mir folgen.
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Wer darf mir folgen');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-policy .feed-choice.on[data-policy=everyone]'), 3000);
    await click('.overlay:not(.leaving) .dialog.feed-policy .feed-choice[data-policy=contacts]');
    await waitFor('gesetzt', () => last('policy')?.policy === 'contacts', 4000);
    check('„Wer darf mir folgen“: Auswahl im Menü ⋮, „policy“ ans Handy', !(await has('.overlay:not(.leaving) .dialog.feed-policy')));
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Wer darf mir folgen');
    await waitFor('gemerkt', () => has('.overlay:not(.leaving) .dialog.feed-policy .feed-choice.on[data-policy=contacts]'), 4000);
    check('… die Wahl steht beim nächsten Öffnen', true);
    await click('.overlay:not(.leaving) .dialog.feed-policy .buttons button');
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Ausgeblendete');
    await waitFor('Ausgeblendete', async () => (await text('.side-head.sub h2')) === 'Ausgeblendete', 3000);
    check('Ausgeblendete: Tom mit „Einblenden“', (await text(`.feed-person-row[data-key="${TOM}"] .pill`)) === 'Einblenden' && !(await has('.feed-tabs')));
    await click(`.feed-person-row[data-key="${TOM}"] .pill`);
    await waitFor('eingeblendet', async () => last('mute')?.key === TOM && last('mute').muted === false && /niemanden ausgeblendet/.test((await text('#feed-list')) || ''), 5000);
    check('Einblenden: „mute“ {muted: false}, Liste leer', true);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('zurück zu den Reitern', () => has('.feed-tabs'), 3000);
    check('Escape aus „Ausgeblendete“ führt zu den Reitern', true);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 3000);
    await waitFor('Tom wieder da', () => has(card(TOM, 'p4')), 5000);
    check('Eingeblendet: Toms Beitrag steht wieder in der Zeitleiste', true);

    // Neuer Beitrag: Text und zwei Fotos.
    await click('.feed-prompt');
    await waitFor('Dialog', () => has('.dialog.feed-compose'), 3000);
    check('Neuer Beitrag: Hinweis „nicht vertraulich“, „Posten“ gesperrt, Zähler', /nicht vertraulich/.test(await text('.feed-compose-note')) && (await page.eval("document.querySelector('.feed-compose .feed-post').disabled")) && (await text('.feed-counter')) === '0 / 2000');
    const png = demoPng(40, 30, [200, 60, 60]).toString('base64');
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const file = (n) => new File([bytes], 'foto' + n + '.png', { type: 'image/png' }); const dt = new DataTransfer(); dt.items.add(file(1)); dt.items.add(file(2)); const o = document.querySelector('.feed-compose-overlay'); o.dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => page.eval("document.querySelectorAll('.feed-drafts .feed-draft').length === 2"), 5000);
    check('Fotos ablegen: zwei Vorschauen mit „Entfernen“', (await page.eval("document.querySelectorAll('.feed-drafts .feed-draft-remove').length")) === 2 && !(await page.eval("document.querySelector('.feed-compose .feed-post').disabled")));
    await page.eval("(() => { const i = document.querySelector('.feed-compose-text'); i.value = 'Vom Computer gepostet #test'; i.dispatchEvent(new Event('input')); return true; })()");
    await page.shot(shots, '06-neuer-beitrag');
    await click('.feed-compose .feed-post');
    await waitFor('gepostet', () => last('send')?.text === 'Vom Computer gepostet #test', 8000);
    check('Posten: Fotos per „upload“, dann „send“ mit zwei uploads', last('send').uploads?.length === 2 && last('send').uploads.every((u) => u.mime === 'image/png' && u.size > 0) && !last('send').reply);
    await waitFor('Dialog zu', async () => !(await has('.dialog.feed-compose')), 4000);
    await waitFor('eigener Beitrag oben', () => page.eval("document.querySelector('#feed-list .feed-card')?.textContent.includes('Vom Computer gepostet')"), 5000);
    check('Der neue Beitrag steht oben in der Zeitleiste mit zwei Fotos', await page.eval("document.querySelectorAll('#feed-list .feed-card')[0].querySelectorAll('.feed-media.grid-two .feed-tile').length === 2"));
    const posted = feed.posts.find((p) => p.text === 'Vom Computer gepostet #test');

    // Löschen: eigener Beitrag.
    await click(`${card(ME, posted.id)} .feed-more`);
    await menuItem('Löschen');
    await waitFor('Rückfrage', () => page.eval("/für alle löschen/.test(document.querySelector('.overlay .dialog h3')?.textContent || '')"), 3000);
    await confirm();
    await waitFor('gelöscht', async () => last('delete')?.post === posted.id && !(await has(card(ME, posted.id))), 5000);
    check('Löschen: Rückfrage, „delete“ ans Handy, Beitrag weg', last('delete').author === undefined);

    // Fremden Kommentar unter eigenem Beitrag entfernen; Kommentar mit Foto.
    await click(`${card(ME, 'p3')} .feed-body`);
    await waitFor('eigener Beitrag', () => has(card(STEVEN, 'c3')), 5000);
    await click(`${card(ME, 'p3')} .feed-more`);
    const ownMenu = await page.eval("(() => { const l = [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent); closeFloating(); return l.join('|'); })()");
    check('Eigener Beitrag: Menü mit „Reaktionen“, „Bearbeiten“ und „Löschen“', ownMenu === 'In Chat teilen|Reaktionen|Bearbeiten|Löschen', ownMenu);
    // Umschalter: derselbe Knopf schließt sein Menü wieder, der „⋮“ eines anderen Beitrags öffnet gleich seines.
    const toggled = await page.eval(`(() => { const open = () => document.querySelectorAll('.menu:not(.leaving)').length; const a = document.querySelector('${card(ME, 'p3')} .feed-more'); const b = document.querySelector('${card(STEVEN, 'c3')} .feed-more'); a.click(); const one = open(); a.click(); const none = open(); a.click(); b.click(); const other = open(); b.click(); return [one, none, other, open()].join(','); })()`);
    check('Menü am Beitrag: erneuter Klick schließt es, ein anderer „⋮“ öffnet seines', toggled === '1,0,1,0', toggled);
    await click(`${card(ME, 'p3')} .feed-more`);
    await menuItem('Reaktionen');
    await waitFor('Reaktionen', () => has('.overlay .dialog .feed-person-row'), 4000);
    check('Reaktionen: wer womit reagiert hat', /Lucas Brandt/.test(await text('.overlay .dialog .feed-person-row')) && (await text('.overlay .feed-liker-emoji')) === '🎉');
    await click('.overlay .dialog .pick-head .icon-btn');
    await click('.feed-composer .feed-attach');
    await waitFor('Kommentar-Dialog', () => has('.dialog.feed-compose.comment'), 3000);
    check('Kommentar mit Foto: Dialog „Kommentar“ mit „Kommentar zu einem Beitrag von Anna“, ohne Hinweis', (await text('.feed-compose .pick-head h3')) === 'Kommentar' && /Kommentar zu einem Beitrag von Anna/.test(await text('.feed-reply-to')) && !(await has('.feed-compose-note')));
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'kommentar.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has('.feed-drafts .feed-draft'), 5000);
    await click('.feed-compose .feed-post');
    await waitFor('Kommentar mit Foto', () => last('send')?.uploads?.length === 1 && last('send').reply?.id === 'p3', 8000);
    check('Kommentar mit Foto: „send“ mit upload und reply', last('send').reply.author === ME);
    await waitFor('Foto im Kommentar', () => page.eval("!![...document.querySelectorAll('#feed-list .feed-card.comment')].at(-1)?.querySelector('.feed-media.grid-one')"), 5000);
    check('Kommentar zeigt sein Foto', true);
    await click(`${card(STEVEN, 'c3')} .feed-more`);
    await menuItem('Löschen');
    await waitFor('Rückfrage', () => page.eval("/unter deinem Beitrag/.test(document.querySelector('.overlay .dialog h3')?.textContent || '')"), 3000);
    await confirm();
    await waitFor('Kommentar entfernt', async () => last('delete')?.post === 'c3' && !(await has(card(STEVEN, 'c3'))), 5000);
    check('Fremden Kommentar unter eigenem Beitrag entfernen: eigene Rückfrage, „delete“ mit author', last('delete').author === STEVEN);

    // Im Feed teilen.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p1')), 5000);
    await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p1')} .feed-action')][1].click()`);
    await waitFor('Rückfrage', () => page.eval("/mit deinen Followern teilen/.test(document.querySelector('.overlay .dialog h3')?.textContent || '')"), 3000);
    await confirm();
    await waitFor('geteilt', () => last('boost')?.post === 'p1', 4000);
    await waitFor('Abbild', () => page.eval("/Du hast geteilt/.test(document.querySelector('#feed-list .feed-card .feed-boosted')?.textContent || '')"), 5000);
    check('Im Feed teilen: Rückfrage, „boost“, oben „Du hast geteilt“', true);

    // In Chat teilen → Karte im Chat → zurück in den Feed.
    await click(`${card(LUCAS, 'p1')} .feed-share`);
    await waitFor('Auswahl', () => has('.dialog.pick .pick-row[data-id="aa11"]'), 5000);
    check('In Chat teilen: Auswahl „Teilen an …“', (await text('.dialog.pick .pick-head h3')) === 'Teilen an …');
    await click('.dialog.pick .pick-row[data-id="aa11"]');
    await click('.dialog.pick .pick-footer .send');
    await waitFor('geteilt', () => last('share')?.post === 'p1', 5000);
    check('In Chat teilen: „share“ mit dem Ziel', last('share').targets.join() === 'aa11' && last('share').author === LUCAS);
    await waitFor('Auswahl zu', async () => !(await has('.dialog.pick')), 4000);
    await page.eval("openChat('aa11')");
    await waitFor('Karte im Chat', () => has('#messages .feed-share-card'), 6000);
    const shareCard = await text('#messages .feed-share-card');
    check('Im Chat: Karte „Beitrag im Feed“ mit Verfasser und Text statt Link', /Beitrag im Feed/.test(shareCard) && /Lucas Brandt/.test(shareCard) && /Drei Tage am See/.test(shareCard) && !(await page.eval("[...document.querySelectorAll('#messages .msg')].at(-1).textContent.includes('meshup.3xd.eu')")), shareCard?.slice(0, 80));
    const rowText = await page.eval(`chatRowEl({ ...S.chats.find((c) => c.id === 'aa11'), lastText: '${DemoFeed.SHARE_PREFIX}${LUCAS}/p1', lastKind: 0 }).textContent`);
    check('Chatliste: „Beitrag im Feed“ statt des Links', /Beitrag im Feed/.test(rowText) && !/meshup\.3xd\.eu/.test(rowText), rowText);
    await page.shot(shots, '07-karte-im-chat');
    await click('#messages .feed-share-card');
    await waitFor('Beitrag im Feed', () => has(`#feed-list.feed-thread ${`[data-post="${LUCAS}/p1"]`}`), 5000);
    check('Klick auf die Karte öffnet den Beitrag im Bereich „Feed“', (await page.eval('S.sideMode')) === 'feed' && (await page.eval("document.querySelector('.rail-btn[data-section=feed]').classList.contains('on')")));

    // „Im Feed posten“ aus dem Chat.
    check('Chat: „Im Feed posten“ nur für Text, Fotos und Videos', await page.eval("!!feedFromChat(msgById('a1')) && !feedFromChat(msgById('p2')) && !feedFromChat(msgById('a4'))"));
    await page.eval("(() => { const row = document.querySelector('#messages .msg[data-id=\"a1\"]'); openMessageMenu(msgById('a1'), row); return true; })()");
    await menuItem('Im Feed posten');
    await waitFor('Dialog vorbelegt', () => page.eval("document.querySelector('.feed-compose-text')?.value === 'Hast du die neue Version schon?'"), 4000);
    check('„Im Feed posten“: „Neuer Beitrag“ mit dem Text der Nachricht', true);
    await click('.feed-compose .pick-head .icon-btn');
    await page.eval("[...document.querySelectorAll('.overlay')].at(-1).querySelector('.buttons button:last-child').click()");
    await waitFor('zu', async () => !(await has('.overlay')), 3000);

    // Unbekannter Beitrag (aus einem Chat geöffnet, liegt hier nicht).
    await page.eval(`openFeedPost('${JANA}', 'unbekannt')`);
    await waitFor('liegt nicht vor', () => has('.feed-unavailable'), 5000);
    check('Beitrag liegt hier nicht: Hinweis und „Feed von … öffnen“', /liegt hier nicht vor/.test(await text('.feed-unavailable')) && /Feed von/.test(await text('.feed-unavailable .pill')));

    // Video im Vollbild.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p2')), 5000);
    await click(`${card(LUCAS, 'p2')} .feed-video`);
    await waitFor('Video im Vollbild', () => has('.viewer .feed-video-view video.v-custom'), 8000);
    check('Video: kommt über „fileInfo“/„fileChunk“ mit feed, spielt im Vollbild', true);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('Vollbild zu', async () => !(await has('.viewer')), 3000);

    // Neuer Beitrag trifft ein, während ein anderer Bereich offen ist: Punkt an der Leiste.
    await click('.rail-btn[data-section=chats]');
    feed.arrive({ author: LUCAS, id: 'neu1', text: 'Gerade eingetroffen' });
    await waitFor('Zahl', async () => (await text('.rail-btn[data-section=feed] .rail-badge')) === '1', 4000);
    check('Neuer Beitrag in einem anderen Bereich: Zahl „1“ an „Feed“', true);
    await click('.rail-btn[data-section=feed]');
    await waitFor('neuer Beitrag', () => has(card(LUCAS, 'neu1')), 5000);
    feed.arrive({ author: LUCAS, id: 'neu2', text: 'Noch einer, live' });
    await waitFor('live', () => has(card(LUCAS, 'neu2')), 5000);
    check('Im Feed: ein neuer Beitrag erscheint von selbst (Ereignis „feed“)', true);

    // Info eines Kontakts: „Feed“ mit „Folgen“ und den neuesten Beiträgen.
    await page.eval("openChat('aa11')");
    await waitFor('Chat', () => page.eval("S.open === 'aa11'"), 4000);
    const infoWorks = await page.eval("(async () => { try { await api.rpc('chatInfo', { chat: 'aa11' }); return true; } catch { return false; } })()");
    if (infoWorks) {
      await page.eval("openPanel('info')");
      await waitFor('Feed in der Info', () => has('.panel .feed-info .feed-card'), 6000);
      check('Kontaktinfo: Zeile „Feed“ mit „Folge ich“, drei Beiträge und „Alle Beiträge“', /^Feed/.test((await text('.panel .feed-info-head .feed-info-text')) || '') && (await text('.panel .feed-info .feed-follow')) === 'Folge ich' && (await page.eval("document.querySelectorAll('.panel .feed-info .feed-card').length")) === 3 && (await text('.panel .feed-info-all')) === 'Alle Beiträge');
      await page.shot(shots, '08-kontaktinfo');
      await page.eval('closePanel()');
    } else {
      // Das simulierte Handy kennt die Info eines Einzelchats nicht: die Karte für sich prüfen.
      await page.eval(`(() => { const box = feedInfoGroup('${LUCAS}'); box.id = 'feed-info-test'; document.body.append(box); return true; })()`);
      await waitFor('Feed-Karte', () => has('#feed-info-test .feed-card'), 6000);
      check('Kontaktinfo: Zeile „Feed“ mit „Folge ich“, drei Beiträge und „Alle Beiträge“', /^Feed/.test((await text('#feed-info-test .feed-info-head .feed-info-text')) || '') && (await text('#feed-info-test .feed-follow')) === 'Folge ich' && (await page.eval("document.querySelectorAll('#feed-info-test .feed-card').length")) === 3 && (await text('#feed-info-test .feed-info-all')) === 'Alle Beiträge');
      await page.eval("document.getElementById('feed-info-test').remove()");
    }

    // ------------------------------------------------------------ Stufe 63
    await page.eval("closeChat(); showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(ME, 'p3')), 5000);
    const menuOf = async (sel) => {
      await click(`${sel} .feed-more`);
      return page.eval("(() => { const l = [...document.querySelectorAll('.menu:not(.leaving) button')].map((b) => b.textContent); closeFloating(); return l.join('|'); })()");
    };

    // Bearbeiten: eigener Beitrag.
    check('Fremder Beitrag: kein „Bearbeiten“ im Menü', !/Bearbeiten/.test(await menuOf(card(LUCAS, 'p1'))));
    await click(`${card(ME, 'p3')} .feed-more`);
    await menuItem('Bearbeiten');
    await waitFor('Bearbeiten-Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose.edit'), 3000);
    const editDialog = await page.eval("(() => { const d = document.querySelector('.overlay:not(.leaving) .dialog.feed-compose.edit'); const b = d.querySelector('.feed-post'); return [d.querySelector('.pick-head h3').textContent, d.querySelector('.feed-compose-text').value, b.disabled, b.textContent, !!d.querySelector('.feed-add-photo'), !!d.querySelector('.feed-compose-note')]; })()");
    check('Bearbeiten: „Beitrag bearbeiten“ mit dem bisherigen Text, „Speichern“ erst nach einer Änderung, ohne Foto-Knopf', editDialog[0] === 'Beitrag bearbeiten' && /^Erster eigener Beitrag/.test(editDialog[1]) && editDialog[2] === true && editDialog[3] === 'Speichern' && !editDialog[4] && !editDialog[5], JSON.stringify(editDialog));
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-compose-text'); i.value = 'Am Computer bearbeitet #urlaub'; i.dispatchEvent(new Event('input')); return true; })()");
    check('Bearbeiten: nach der Änderung lässt sich speichern', !(await page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose .feed-post').disabled")));
    await page.shot(shots, '10-bearbeiten');
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('edit', () => last('edit')?.text === 'Am Computer bearbeitet #urlaub', 5000);
    check('Bearbeiten: „edit“ mit post und text ans Handy', last('edit').post === 'p3' && last('edit').author === undefined);
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving) .dialog.feed-compose')), 4000);
    await waitFor('bearbeitet', async () => /Am Computer bearbeitet/.test((await text(`${card(ME, 'p3')} .feed-text`)) || '') && (await has(`${card(ME, 'p3')} .feed-edited`)), 5000);
    check('Karte: neuer Text und „· bearbeitet“ neben der Zeit', /·\s*bearbeitet$/.test(await text(`${card(ME, 'p3')} .feed-time`)) && !(await has(`${card(LUCAS, 'p1')} .feed-edited`)), await text(`${card(ME, 'p3')} .feed-time`));

    // Erwähnungen: „@“ schlägt Follower vor (Steven wurde oben entfernt – es bleibt Lucas), kein „@alle“.
    await click('.feed-prompt');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose'), 3000);
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-compose-text'); i.focus(); i.value = 'Gruß an @Luc'; i.setSelectionRange(12, 12); i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    await waitFor('Vorschläge', () => has('#mention-suggest .ms-item'), 5000);
    const suggested = await page.eval("[...document.querySelectorAll('#mention-suggest .ms-item .ms-name')].map((x) => x.textContent).join('|')");
    check('Erwähnen: Vorschläge sind meine Follower („mentionable“), ohne „@alle“', suggested === 'Lucas Brandt' && count('mentionable') === 1, suggested);
    await page.shot(shots, '11-erwaehnen');
    await click('#mention-suggest .ms-item');
    await waitFor('eingesetzt', () => page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose-text').value === 'Gruß an @Lucas Brandt '"), 3000);
    check('Erwähnen: Vorschlag setzt „@Lucas Brandt “ ein', !(await has('#mention-suggest')));
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('gepostet', () => last('send')?.text === 'Gruß an @Lucas Brandt', 5000);
    check('Erwähnen: „send“ mit mentions (Konto, Bereich im Text)', JSON.stringify(last('send').mentions) === JSON.stringify([{ id: LUCAS, start: 8, length: 13 }]), JSON.stringify(last('send').mentions));
    const mentionPost = feed.posts.find((p) => p.text === 'Gruß an @Lucas Brandt');
    await waitFor('Erwähnung in der Karte', () => has(`${card(ME, mentionPost.id)} .feed-text a.feed-mention[data-mention="${LUCAS}"]`), 5000);
    check('Karte: Erwähnung hervorgehoben', (await text(`${card(ME, mentionPost.id)} .feed-text a.feed-mention`)) === '@Lucas Brandt');
    await click(`${card(ME, mentionPost.id)} .feed-text a.feed-mention`);
    await waitFor('Feed des Erwähnten', async () => (await has('#feed-list.feed-profile .feed-hero')) && /Lucas Brandt/.test((await text('.feed-hero h2')) || ''), 5000);
    check('Klick auf die Erwähnung öffnet den Feed des Kontos', true);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 3000);
    // Bearbeiten behält die Erwähnung: Sie wandert mit dem Text mit und geht mit „edit“ ans Handy.
    await click(`${card(ME, mentionPost.id)} .feed-more`);
    await menuItem('Bearbeiten');
    await waitFor('Bearbeiten-Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose.edit'), 3000);
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-compose-text'); i.focus(); i.setRangeText('Lieben ', 0, 0, 'end'); i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('edit mit Erwähnung', () => last('edit')?.text === 'Lieben Gruß an @Lucas Brandt', 5000);
    check('Bearbeiten: die Erwähnung wandert mit (mentions an „edit“)', JSON.stringify(last('edit').mentions) === JSON.stringify([{ id: LUCAS, start: 15, length: 13 }]), JSON.stringify(last('edit').mentions));
    await waitFor('Karte nach dem Bearbeiten', async () => (await text(`${card(ME, mentionPost.id)} .feed-text a.feed-mention`)) === '@Lucas Brandt' && /^Lieben Gruß/.test((await text(`${card(ME, mentionPost.id)} .feed-text`)) || ''), 5000);
    check('Karte: Erwähnung bleibt nach dem Bearbeiten hervorgehoben', await has(`${card(ME, mentionPost.id)} .feed-edited`));
    // Im Kommentarfeld ebenso.
    await click(`${card(ME, 'p3')} .feed-body`);
    await waitFor('Beitrag', () => has('#feed-comment'), 5000);
    await page.eval("(() => { const i = document.getElementById('feed-comment'); i.focus(); i.value = '@Luc'; i.setSelectionRange(4, 4); i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    await waitFor('Vorschläge am Kommentar', () => has('#mention-suggest .ms-item'), 5000);
    await click('#mention-suggest .ms-item');
    await waitFor('eingesetzt', () => page.eval("document.getElementById('feed-comment').value === '@Lucas Brandt '"), 3000);
    await page.eval("(() => { const i = document.getElementById('feed-comment'); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); return true; })()");
    await waitFor('Kommentar mit Erwähnung', () => last('send')?.text === '@Lucas Brandt' && last('send').reply?.id === 'p3', 5000);
    check('Kommentar: Erwähnung geht mit reply und mentions ans Handy', JSON.stringify(last('send').mentions) === JSON.stringify([{ id: LUCAS, start: 0, length: 13 }]), JSON.stringify(last('send').mentions));
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);

    // GIF: allein und unverändert, läuft in der Karte.
    const gifBytes = 'R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7';
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose'), 3000);
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(gifBytes)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'tanz.gif', { type: 'image/gif' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('GIF-Vorschau', () => has('.overlay:not(.leaving) .feed-drafts .feed-draft.gif img'), 5000);
    check('GIF ablegen: eine Vorschau mit „GIF“, kein weiteres Foto, kein Zuschneiden', (await text('.overlay:not(.leaving) .feed-drafts .feed-draft.gif .feed-gif-badge')) === 'GIF' && (await page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose .feed-add-photo').disabled")) && !(await has('.overlay:not(.leaving) .feed-draft-trim')));
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('GIF gepostet', () => last('send')?.uploads?.[0]?.mime === 'image/gif', 8000);
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving) .dialog.feed-compose')), 5000);
    const gifPost = feed.posts.find((p) => p.gif);
    check('GIF: als Datei hochgeladen (mime image/gif), am Beitrag „gif“ statt „video“', !!gifPost && feed.file(`${ME}/${gifPost.id}`)?.bytes.length === Buffer.from(gifBytes, 'base64').length && last('send').mentions === undefined);
    await waitFor('GIF läuft', () => page.eval(`(() => { const b = document.querySelector('${card(ME, gifPost.id)} .feed-gif'); const i = b?.querySelector('img'); return !!b && b.dataset.gif === '1' && !!i && i.complete && i.naturalWidth > 0; })()`), 8000);
    check('Karte: GIF kommt über „fileInfo“/„fileChunk“ und läuft im Bild-Element (kein Abspielknopf)', !(await has(`${card(ME, gifPost.id)} .feed-play`)) && !(await has(`${card(ME, gifPost.id)} .feed-tile`)));
    await page.shot(shots, '12-gif');

    // Video zuschneiden vor dem Posten.
    const clip = path.join(dir, 'feed-12s.mp4');
    require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=320x240:rate=10:duration=12', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
    await giveFiles(page, [clip]);
    await page.eval(`(async () => { const [f] = TEST_FILES; openFeedCompose({ files: [f], text: 'Nur die Mitte' }); return true; })()`);
    await waitFor('Video-Vorschau', () => has('.overlay:not(.leaving) .feed-drafts .feed-draft.video .feed-draft-trim'), 5000);
    check('Video: „Video zuschneiden“ an der Vorschau', (await page.eval("document.querySelector('.overlay:not(.leaving) .feed-draft-trim').getAttribute('aria-label')")) === 'Video zuschneiden' && !(await has('.overlay:not(.leaving) .feed-trim-range')));
    await click('.overlay:not(.leaving) .feed-draft-trim');
    await waitFor('Editor', () => page.eval("/^0:00 – 0:12/.test(document.querySelector('.overlay:not(.leaving) .feed-trim .trim-info')?.textContent || '')"), 10000);
    await page.eval("(() => { const s = document.querySelector('.overlay:not(.leaving) .feed-trim .trim-handle.start'); s.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', shiftKey: true, bubbles: true })); const e = document.querySelector('.overlay:not(.leaving) .feed-trim .trim-handle.end'); e.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })); return true; })()");
    const trimInfo = await page.eval("document.querySelector('.overlay:not(.leaving) .feed-trim .trim-info').textContent");
    check('Editor wie beim Status: Anfang 0:05, Ende 0:11,5', /^0:05 – 0:11,5 · 0:06,5/.test(trimInfo), trimInfo);
    await page.shot(shots, '13-zuschneiden');
    await click('.overlay:not(.leaving) .feed-trim .feed-trim-done');
    await waitFor('Abschnitt an der Kachel', async () => (await text('.overlay:not(.leaving) .feed-draft .feed-trim-range')) === '0:05 – 0:11', 3000);
    check('Zuschnitt steht an der Vorschau, der Dialog „Neuer Beitrag“ bleibt offen', (await has('.overlay:not(.leaving) .dialog.feed-compose')) && !(await has('.overlay:not(.leaving) .dialog.feed-trim')));
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('Video gepostet', () => last('send')?.text === 'Nur die Mitte', 10000);
    check('Video: „send“ mit trimStartMs 5000 und trimEndMs 11500', last('send').trimStartMs === 5000 && last('send').trimEndMs === 11500 && last('send').uploads?.[0]?.mime === 'video/mp4', JSON.stringify({ s: last('send').trimStartMs, e: last('send').trimEndMs, m: last('send').uploads?.[0]?.mime }));
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving) .dialog.feed-compose')), 5000);

    // Hinweise des Feeds als Benachrichtigung (in einem anderen Bereich), ihr Ziel, ohne Vorschau, im offenen Feed keine.
    await click('.rail-btn[data-section=chats]');
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p3', text: 'Stark gemacht!' });
    const commentNote = await waitFor('Benachrichtigung', () => notes().find((n) => n.title === 'Lucas Brandt hat deinen Beitrag kommentiert'), 5000);
    check('Hinweis „Kommentar“: Benachrichtigung mit Namen und Text', commentNote.body === 'Stark gemacht!' && commentNote.chat === 'feed:comment:p3', JSON.stringify(commentNote));
    check('Ohne `item` (älteres Handy): keine Knöpfe', commentNote.actions === undefined, JSON.stringify(commentNote));
    // Mit `item`: Knöpfe „Gefällt mir“ (und unter Linux „Antworten“); der erste Knopf setzt ❤️ auf den Kommentar.
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p2', text: 'Mit Knopf', item: 'c1' });
    const acted = await waitFor('Benachrichtigung mit Knöpfen', () => notes().find((n) => n.body === 'Mit Knopf'), 5000);
    check('Hinweis mit `item`: Knopf „Gefällt mir“', acted.actions?.[0] === 'Gefällt mir' && (acted.hasReply || acted.actions?.[1] === 'Antworten'), JSON.stringify(acted));
    await waitFor('„Gefällt mir“ aus der Benachrichtigung', () => last('react')?.post === 'c1' && last('react')?.author === LUCAS && !!last('react')?.emoji, 5000);
    feed.notice({ kind: 'reaction', key: LUCAS, author: ME, post: 'p3', text: '🎉' });
    feed.notice({ kind: 'reaction', key: LUCAS, author: ME, post: 'c1', text: '👍', others: 2 });
    feed.notice({ kind: 'follow', key: MAMA });
    feed.notice({ kind: 'request', key: STEVEN });
    feed.notice({ kind: 'answer', key: LUCAS, author: LUCAS, post: 'p1', text: 'Abgemacht' });
    feed.notice({ kind: 'mention', key: LUCAS, author: LUCAS, post: 'p2', text: 'Schau mal @Anna' });
    await waitFor('alle Arten', () => notes().filter((n) => n.t !== 'close').length >= 8, 5000);
    const titles = notes().map((n) => n.title);
    check('Hinweise: Reaktion, neuer Follower, Antwort, Erwähnung', titles.includes('Lucas Brandt reagiert mit 🎉') && titles.includes('Mama folgt dir jetzt') && titles.includes('Lucas Brandt hat auf deinen Kommentar geantwortet') && titles.includes('Lucas Brandt hat dich in einem Beitrag erwähnt'), titles.join(' | '));
    check('Mehrere Reaktionen auf einen Beitrag: „… und 2 weitere haben reagiert“', titles.includes('Lucas Brandt und 2 weitere haben reagiert'), titles.join(' | '));
    check('Folgeanfrage: „… möchte dir folgen“', titles.includes('Steven Burghardt möchte dir folgen'), titles.join(' | '));
    check('Neuer Follower: eine Benachrichtigung je Konto, ohne Text', notes().find((n) => n.title === 'Mama folgt dir jetzt').body === '' && notes().find((n) => n.title === 'Mama folgt dir jetzt').chat === `feed:follow:${MAMA}`);
    await page.eval(`openFeedTarget({ author: '${ME}', id: 'p3' }); true`);
    await waitFor('Beitrag aus der Benachrichtigung', () => has(`#feed-list.feed-thread [data-post="${ME}/p3"]`), 5000);
    check('Ziel der Benachrichtigung: der Beitrag im Bereich „Feed“', (await page.eval('S.sideMode')) === 'feed');
    await page.eval(`openFeedTarget({ key: '${MAMA}' }); true`);
    await waitFor('Feed des Kontos', async () => (await has('#feed-list.feed-profile .feed-hero')) && /Mama/.test((await text('.feed-hero h2')) || ''), 5000);
    check('Ziel ohne Beitrag (neuer Follower): der Feed des Kontos', true);
    check('Unbrauchbares Ziel öffnet nichts', await page.eval("(() => { const n = FEED.stack.length; openFeedTarget({ author: 'x', id: '../y' }); openFeedTarget(null); return FEED.stack.length === n; })()"));
    await click('.rail-btn[data-section=chats]');
    const before = notes().length;
    await page.eval("localStorage.setItem('notify', JSON.stringify({ messages: true, preview: false })); true");
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: mentionPost.id, text: 'Geheimer Text' });
    await waitFor('ohne Vorschau', () => notes().length > before, 5000);
    check('Einstellung „ohne Vorschau“: Benachrichtigung ohne den Text des Kommentars', notes().at(-1).body === '' && notes().at(-1).title === 'Lucas Brandt hat deinen Beitrag kommentiert');
    await page.eval("localStorage.setItem('notify', JSON.stringify({ messages: false })); true");
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p3', text: 'Stumm' });
    await page.eval("localStorage.removeItem('notify'); showSection('feed'); S.focused = true; true");
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p3', text: 'Feed ist offen' });
    await sleep(700);
    check('Benachrichtigungen aus bzw. Feed offen und vorn: keine Benachrichtigung', notes().length === before + 1, notes().slice(before + 1).map((n) => n.body).join(' | '));
    await page.eval('S.focused = document.hasFocus(); true');

    // „Wer darf mir folgen“: ab Stufe 63 auch „Jede Anfrage bestätigen“.
    await page.eval("showSection('feed'); openFeedPage({ kind: 'people' }); true");
    await waitFor('Personen', () => has('#feed-list.feed-people'), 5000);
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Wer darf mir folgen');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-policy .feed-choice[data-policy=approve]'), 3000);
    await click('.overlay:not(.leaving) .dialog.feed-policy .feed-choice[data-policy=approve]');
    await waitFor('approve', () => last('policy')?.policy === 'approve', 4000);
    check('„Wer darf mir folgen“: „Jede Anfrage bestätigen“ ans Handy, mit Hinweis auf das Handy', feed.policy === 'approve');
    await page.eval("S.app.phoneApi = 62; true");
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Wer darf mir folgen');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-policy .feed-choice[data-policy=contacts]'), 3000);
    check('Stufe 62: nur „Alle“ und „Nur meine Kontakte“', (await page.eval("document.querySelectorAll('.overlay:not(.leaving) .dialog.feed-policy .feed-choice').length")) === 2);
    await click('.overlay:not(.leaving) .dialog.feed-policy .buttons button');
    await page.eval("S.app.phoneApi = 66; true");

    // ------------------------------------------------------------ Stufe 64
    const toastText = () => page.eval("document.getElementById('toast')?.textContent || ''");
    const escape = () => page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    const typeInto = (sel, value) => page.eval(`(() => { const i = document.querySelector(${JSON.stringify(sel)}); if (!i) throw new Error('fehlt: ' + ${JSON.stringify(sel)}); i.focus(); i.value = ${JSON.stringify(value)}; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    await page.eval("showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p1')), 5000);

    // Suche über der Zeitleiste: fragt das Handy (query), das Feld behält Fokus und Text.
    check('Suche: Feld „Beiträge durchsuchen“ über der Zeitleiste', (await page.eval("document.querySelector('#feed-list .feed-search #feed-search')?.placeholder")) === 'Beiträge durchsuchen');
    await typeInto('#feed-search', 'steg');
    await waitFor('Suche ans Handy', () => last('timeline')?.query === 'steg', 4000);
    await waitFor('Treffer', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length === 1"), 5000);
    check('Suche: „timeline“ mit query, nur der Treffer; Feld behält Fokus und Text', (await has(card(LUCAS, 'p2'))) && (await page.eval("document.activeElement?.id === 'feed-search' && document.activeElement.value === 'steg'")));
    check('Suche: Hashtag-Chips bleiben stehen', (await page.eval("document.querySelectorAll('.feed-tags .chip').length")) > 0);
    await page.shot(shots, '14-suche');
    await typeInto('#feed-search', 'gibtesnicht');
    await waitFor('kein Treffer', async () => (await text('#feed-list .feed-search-empty')) === 'Keine Beiträge gefunden.', 5000);
    check('Suche ohne Treffer: „Keine Beiträge gefunden.“', !(await has('#feed-list .feed-card')));
    await page.eval("document.getElementById('feed-search').dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    await waitFor('Suche geleert', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length >= 30 && document.getElementById('feed-search').value === ''"), 5000);
    check('Escape im Suchfeld leert die Suche – die Zeitleiste steht wieder da, der Feed bleibt offen', (await page.eval('S.sideMode')) === 'feed' && last('timeline').query === undefined);

    // Folge-Anfrage: Benachrichtigung → Personen → Follower, annehmen und ablehnen.
    await click('.rail-btn[data-section=chats]');
    feed.request(NORA);
    await waitFor('Benachrichtigung zur Anfrage', () => notes().some((n) => n.title === 'Nora Lindqvist möchte dir folgen'), 5000);
    await page.eval(`openFeedTarget({ key: '${NORA}' }); true`);
    await waitFor('Anfragen', () => has(`.feed-person-row.feed-request-row[data-key="${NORA}"]`), 5000);
    const requestRow = await page.eval(`(() => { const first = document.querySelector('.feed-person-row'); const r = document.querySelector('.feed-request-row[data-key="${NORA}"]'); return [first === r, r.querySelector('.feed-request-wants').textContent, [...r.querySelectorAll('.pill')].map((b) => b.textContent).join('|'), document.querySelectorAll('.feed-tabs button')[1].getAttribute('aria-checked'), document.querySelector('.feed-tabs .feed-requests-badge')?.textContent]; })()`);
    check('Folge-Anfrage: die Benachrichtigung führt zu Personen → Follower, die Anfrage steht obenan mit „Ablehnen“/„Annehmen“', requestRow[0] === true && requestRow[1] === 'Möchte dir folgen' && requestRow[2] === 'Ablehnen|Annehmen' && requestRow[3] === 'true' && requestRow[4] === '1', JSON.stringify(requestRow));
    await page.shot(shots, '15-folge-anfrage');
    await click(`.feed-request-row[data-key="${NORA}"] .feed-request-accept`);
    await waitFor('angenommen', () => last('answerRequest')?.key === NORA && last('answerRequest').accept === true, 4000);
    await waitFor('Follower', async () => (await has(`.feed-person-row[data-key="${NORA}"]`)) && !(await has('.feed-request-row')), 5000);
    check('Annehmen: „answerRequest“ {accept: true}, Nora steht bei den Followern, die Zahl am Reiter ist weg', !(await has('.feed-tabs .feed-requests-badge')) && feed.people.get(NORA).follower === true);
    feed.request(TOM);
    await waitFor('zweite Anfrage', () => has(`.feed-request-row[data-key="${TOM}"]`), 5000);
    check('Eine neue Anfrage erscheint von selbst (Ereignis „feed“)', true);
    await click(`.feed-request-row[data-key="${TOM}"] .feed-request-decline`);
    await waitFor('abgelehnt', async () => last('answerRequest')?.key === TOM && last('answerRequest').accept === false && !(await has(`.feed-person-row[data-key="${TOM}"]`)), 5000);
    check('Ablehnen: „answerRequest“ {accept: false}, weder Anfrage noch Follower', feed.people.get(TOM).follower === false);
    // Zahl an „Personen“ in der Zeitleiste; der Klick führt gleich zu den Followern.
    feed.request(MAMA);
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zahl an Personen', async () => (await text('.side-head .feed-people-btn .feed-requests-badge')) === '1', 5000);
    await click('.side-head .feed-people-btn');
    await waitFor('gleich bei den Followern', () => has(`.feed-request-row[data-key="${MAMA}"]`), 5000);
    check('Zeitleiste: Zahl offener Anfragen an „Personen“, der Klick führt zu den Followern', true);
    await click(`.feed-request-row[data-key="${MAMA}"] .feed-request-accept`);
    await waitFor('Mama folgt', () => feed.people.get(MAMA).follower === true, 4000);
    // „Jede Anfrage bestätigen“: Der Hinweis nennt jetzt den Computer, nicht mehr das Handy.
    await click('.side-head.sub .icon-btn:last-child');
    await menuItem('Wer darf mir folgen');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-policy .feed-policy-approve-note'), 3000);
    check('„Wer darf mir folgen“: Hinweis ohne Verweis aufs Handy', !/am Handy/.test(await text('.overlay:not(.leaving) .feed-policy-approve-note')) && /Personen → Follower/.test(await text('.overlay:not(.leaving) .feed-policy-approve-note')));
    await click('.overlay:not(.leaving) .dialog.feed-policy .buttons button');

    // „Folge mir“-Link im eigenen Feed: Link vom Handy, QR-Code, kopieren.
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('eigener Feed', () => has('.feed-hero .feed-link-btn'), 5000);
    check('Eigener Feed: Knopf „Folge mir“-Link', (await text('.feed-hero .feed-link-btn')) === '„Folge mir“-Link');
    await click('.feed-hero .feed-link-btn');
    await waitFor('Link-Dialog', () => has('.overlay:not(.leaving) .dialog.feed-link-dialog .feed-link-field'), 5000);
    const linkValue = await page.eval("document.querySelector('.overlay:not(.leaving) .feed-link-field').value");
    check('„Folge mir“-Link: Kontaktkarte mit f=1 vom Handy („followLink“)', /^meshup:\/\/add\?k=[A-Za-z0-9_-]+&n=Anna&f=1$/.test(linkValue) && count('followLink') === 1, linkValue);
    await waitFor('QR-Code', () => page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-link-qr'); return !!i && /^data:image\\/svg/.test(i.src) && i.complete && i.naturalWidth > 0; })()"), 6000);
    check('„Folge mir“-Link: QR-Code steht da, dazu der Hinweis', /fügt dich in MeshUp hinzu und folgt deinem Feed/.test(await text('.overlay:not(.leaving) .feed-link-hint')));
    await page.shot(shots, '16-folge-mir-link');
    await click('.overlay:not(.leaving) .feed-link-copy');
    await waitFor('kopiert', async () => (await toastText()) === 'Link kopiert', 4000);
    const copied = await page.eval("navigator.clipboard.readText().catch(() => null)");
    check('„Link kopieren“: Meldung „Link kopiert“', true, copied === linkValue ? 'Zwischenablage geprüft' : 'Zwischenablage hier nicht lesbar');
    await click('.overlay:not(.leaving) .dialog.feed-link-dialog .pick-head .icon-btn');
    await waitFor('Link-Dialog zu', async () => !(await has('.overlay:not(.leaving) .dialog.feed-link-dialog')), 3000);

    // Feed-Einstellungen: die des Handys, jede Änderung geht sofort dorthin.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);
    await click('.side-head .feed-settings-btn');
    await waitFor('Einstellungen', () => has('.settings-list.feed-settings .set-toggle'), 5000);
    const prefsShown = () => page.eval("(() => { const c = (n) => document.querySelector('.feed-settings input[name=\"' + n + '\"]:checked')?.value; return [document.querySelector('.side-head.sub h2').textContent, c('feed-policy'), c('feed-keep'), [...document.querySelectorAll('.feed-settings .set-toggle input')].map((i) => (i.checked ? 1 : 0)).join('')]; })()");
    const shown = await prefsShown();
    check('Feed-Einstellungen: „Wer darf mir folgen“, Aufbewahrung 90 Tage, fünf Schalter an – „Fotos in hoher Qualität“ aus', shown[0] === 'Feed-Einstellungen' && shown[1] === 'approve' && shown[2] === '90' && shown[3] === '101111' && count('prefs') >= 1, JSON.stringify(shown));
    check('Aufbewahrung: 30 Tage, 90 Tage, 365 Tage, Für immer', (await page.eval("[...document.querySelectorAll('.feed-settings input[name=\"feed-keep\"]')].map((i) => i.closest('label').textContent).join('|')")) === '30 Tage|90 Tage|365 Tage|Für immer');
    await click('.feed-settings input[name="feed-keep"][value="365"]');
    await waitFor('Aufbewahrung', () => last('setPrefs')?.keepDays === 365, 4000);
    await click('.feed-settings .feed-pref-notifyReactions input');
    await waitFor('Schalter', () => last('setPrefs')?.notifyReactions === false, 4000);
    await click('.feed-settings input[name="feed-policy"][value="everyone"]');
    await waitFor('Wer darf folgen', () => last('policy')?.policy === 'everyone' && feed.policy === 'everyone', 4000);
    check('Änderungen gehen einzeln ans Handy („setPrefs“ bzw. „policy“)', feed.prefs.keepDays === 365 && feed.prefs.notifyReactions === false && feed.prefs.notifyComments === true && Object.keys(last('setPrefs')).filter((k) => !['t', 'id', 'action'].includes(k)).join() === 'notifyReactions', Object.keys(last('setPrefs')).join());
    await waitFor('Stand gezeichnet', async () => JSON.stringify((await prefsShown()).slice(1)) === JSON.stringify(['everyone', '365', '101101']), 5000);
    // Am Handy geändert: Die Seite zieht nach.
    feed.prefs = { ...feed.prefs, notifyMentions: false };
    feed.changed();
    await waitFor('vom Handy', async () => (await prefsShown())[3] === '101100', 5000);
    check('Einstellungen: Der Stand bleibt nach dem Neuzeichnen, Änderungen am Handy erscheinen von selbst', true);
    await page.shot(shots, '17-feed-einstellungen');
    await escape();
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 3000);
    check('Escape führt aus den Einstellungen zurück zur Zeitleiste', true);

    // Teilen mit Kommentar: eigener Text im Dialog, an der Karte über dem Original.
    check('Teilen ohne Text schickt kein „comment“', feed.requests.find((r) => r.action === 'boost').comment === undefined);
    await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p2')} .feed-action')][1].click()`);
    await waitFor('Dialog mit Kommentarfeld', () => has('.overlay:not(.leaving) .dialog .feed-boost-comment-input'), 3000);
    check('Im Feed teilen: Feld „Kommentar dazu (optional)“', (await page.eval("document.querySelector('.overlay:not(.leaving) .feed-boost-comment-input').placeholder")) === 'Kommentar dazu (optional)');
    await typeInto('.overlay:not(.leaving) .feed-boost-comment-input', 'Unbedingt ansehen #tipp');
    await confirm();
    await waitFor('geteilt mit Kommentar', () => last('boost')?.comment === 'Unbedingt ansehen #tipp' && last('boost').post === 'p2', 4000);
    await waitFor('Kommentar an der Karte', () => page.eval("!!document.querySelector('#feed-list .feed-card .feed-boost-comment')"), 5000);
    const quoteCard = await page.eval("(() => { const c = document.querySelector('#feed-list .feed-card'); const q = c.querySelector('.feed-boost-comment'); return [c.querySelector('.feed-boosted').textContent, q.textContent, !!q.querySelector('a.feed-tag[data-tag=tipp]'), !!(q.compareDocumentPosition(c.querySelector('.feed-head')) & Node.DOCUMENT_POSITION_FOLLOWING), c.querySelector('.feed-name').textContent, c.querySelector('.feed-body .feed-text').textContent]; })()");
    check('Karte: „Du hast geteilt“, der eigene Text über dem Original (mit Hashtag), darunter Verfasser und Text des Originals', quoteCard[0] === 'Du hast geteilt' && quoteCard[1] === 'Unbedingt ansehen #tipp' && quoteCard[2] && quoteCard[3] && quoteCard[4] === 'Lucas Brandt' && quoteCard[5] === 'Sonnenuntergang vom Steg', JSON.stringify(quoteCard));
    await page.shot(shots, '18-teilen-mit-kommentar');

    // Entwurf: derselbe wie am Handy – laden, beim Schließen bewahren, nach dem Posten leeren.
    feed.draft = 'Am Handy angefangen';
    await click('.feed-prompt');
    await waitFor('Entwurf geladen', () => page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose-text')?.value === 'Am Handy angefangen'"), 5000);
    check('Entwurf: Der angefangene Beitrag des Handys steht im Dialog („draft“)', count('draft') >= 1 && !(await page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose .feed-post').disabled")));
    await typeInto('.overlay:not(.leaving) .feed-compose-text', 'Am Computer weitergeschrieben');
    await escape();
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 3000);
    await waitFor('Entwurf am Handy', () => feed.draft === 'Am Computer weitergeschrieben', 4000);
    check('Schließen bewahrt den Text als Entwurf – ohne Rückfrage, mit Meldung', (await toastText()) === 'Als Entwurf gespeichert' && last('saveDraft').text === 'Am Computer weitergeschrieben');
    await click('.side-head .feed-new');
    await waitFor('Entwurf wieder da', () => page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose-text')?.value === 'Am Computer weitergeschrieben'"), 5000);
    // Mit einem Foto dazu fragt Schließen weiter nach – der Text bleibt trotzdem.
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'entwurf.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has('.overlay:not(.leaving) .feed-drafts .feed-draft'), 5000);
    await escape();
    await waitFor('Rückfrage', () => page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog h3')].some((x) => /verwerfen/i.test(x.textContent))"), 3000);
    check('Mit Foto: Rückfrage – „Der Text bleibt als Entwurf“', /Der Text bleibt als Entwurf/.test(await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog')].at(-1).textContent")));
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving)')].at(-1).querySelector('.buttons button:first-child').click()");
    await page.eval("document.querySelector('.overlay:not(.leaving) .feed-draft-remove').click(); true");
    await click('.overlay:not(.leaving) .feed-compose .feed-post');
    await waitFor('Entwurf gepostet', () => last('send')?.text === 'Am Computer weitergeschrieben', 5000);
    await waitFor('Entwurf geleert', () => feed.draft === '' && last('saveDraft').text === '', 4000);
    check('Posten leert den Entwurf am Handy', true);
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving) .dialog.feed-compose')), 4000);
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose'), 3000);
    await sleep(400);
    check('Danach beginnt „Neuer Beitrag“ leer', (await page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose-text').value")) === '');
    await escape();
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 3000);

    // Video in der Karte: fertig geladen und „automatisch abspielen“ an → stumm in Schleife; Klick öffnet den Player.
    const videoPost = feed.posts.find((p) => p.text === 'Nur die Mitte');
    await waitFor('Karte mit Video', () => has(`${card(ME, videoPost.id)} .feed-video`), 5000);
    await page.eval(`document.querySelector('${card(ME, videoPost.id)}').scrollIntoView({ block: 'center' }); true`);
    await waitFor('Video in der Karte', () => has(`${card(ME, videoPost.id)} .feed-video[data-inline] video.feed-inline-video`), 10000);
    const inline = await page.eval(`(() => { const v = document.querySelector('${card(ME, videoPost.id)} video.feed-inline-video'); return [v.muted, v.loop, v.controls, !!v.src]; })()`);
    check('Video in der Karte: kommt über die Datei-Anfragen, stumm, in Schleife, ohne Bedienelemente', inline[0] === true && inline[1] === true && inline[2] === false && inline[3] === true, JSON.stringify(inline));
    const playing = await waitFor('Video läuft', () => page.eval(`(() => { const b = document.querySelector('${card(ME, videoPost.id)} .feed-video'); const v = b?.querySelector('video'); return !!v && b.dataset.playing === '1' && v.readyState >= 2 && v.currentTime > 0; })()`), 10000).catch(() => false);
    check('Video in der Karte läuft (Abspielknopf weg, „stumm“-Zeichen da)', playing === true && (await page.eval(`(() => { const b = document.querySelector('${card(ME, videoPost.id)} .feed-video'); return getComputedStyle(b.querySelector('.feed-play')).display === 'none' && getComputedStyle(b.querySelector('.feed-video-muted')).display !== 'none'; })()`)));
    check('Noch nicht geladenes Video (Lucas) bleibt beim Vorschaubild mit Abspielknopf', !(await has(`${card(LUCAS, 'p2')} .feed-inline-video`)) && (await has(`${card(LUCAS, 'p2')} .feed-play`)));
    await page.shot(shots, '19-video-in-der-karte');
    await click(`${card(ME, videoPost.id)} .feed-video`);
    await waitFor('Player', () => has('.viewer .feed-video-view video.v-custom'), 8000);
    check('Klick auf das laufende Video öffnet den Player (mit Ton)', await page.eval("(() => { const v = document.querySelector('.viewer .feed-video-view video.v-custom'); return v.controls && !v.muted; })()"));
    await escape();
    await waitFor('Vollbild zu', async () => !(await has('.viewer')), 3000);
    await page.eval("feedRpc('setPrefs', { autoplayVideos: false }).then(() => true)");
    await waitFor('ohne automatisches Abspielen', async () => !(await has('#feed-list .feed-inline-video')) && (await has(`${card(ME, videoPost.id)} .feed-play`)), 6000);
    check('„Videos automatisch abspielen“ aus: wieder Vorschaubild mit Abspielknopf', (await page.eval('FEED.autoplay')) === false);
    await page.eval("feedRpc('setPrefs', { autoplayVideos: true }).then(() => true)");
    await waitFor('wieder an', () => has(`${card(ME, videoPost.id)} video.feed-inline-video`), 8000);

    // Blockieren am Beitrag (mit Rückfrage); Ausblenden steht weiter daneben.
    await page.eval("document.getElementById('feed-list').scrollTop = 0; true");
    const tomMenu = await menuOf(card(TOM, 'p4'));
    check('Fremder Beitrag: „… ausblenden“ und „… blockieren“ im Menü, am eigenen nicht', /Beiträge von Tom Kälkert ausblenden\|Tom Kälkert blockieren$/.test(tomMenu) && !/blockieren/.test(await menuOf(card(ME, 'p3'))), tomMenu);
    await click(`${card(TOM, 'p4')} .feed-more`);
    await menuItem('Tom Kälkert blockieren');
    await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent === 'Tom Kälkert blockieren'"), 3000);
    check('Blockieren: Rückfrage mit den Folgen', /nicht mehr folgen oder schreiben/.test(await text('.overlay:not(.leaving) .dialog p')) && (await page.eval("document.querySelector('.overlay:not(.leaving) .dialog .buttons button:last-child').textContent")) === 'Blockieren');
    await page.shot(shots, '20-blockieren');
    await confirm();
    await waitFor('blockiert', async () => last('block')?.key === TOM && !(await has(card(TOM, 'p4'))), 5000);
    check('Blockieren: „block“ ans Handy, seine Beiträge sind weg', (await toastText()) === 'Tom Kälkert ist blockiert' && feed.blocked.has(TOM));

    // ---------------------------------------------------------------- Stufe 65: Umfragen
    const pollRows = (sel) => page.eval(`[...document.querySelectorAll('${sel} .feed-poll .poll-opt')].map((b) => [b.querySelector('.poll-text').textContent, b.querySelector('.feed-poll-count b').textContent, b.querySelector('.feed-poll-count span').textContent, b.classList.contains('mine') ? 1 : 0, b.disabled ? 1 : 0, b.style.getPropertyValue('--share')].join('/')).join('|')`);
    feed.arrive({ author: LUCAS, id: 'poll1', text: 'Grillen am Samstag?', poll: { options: ['Ja', 'Nein', 'Vielleicht'], counts: [2, 1, 1], endsAt: Date.now() + 2 * 86400000, myVote: -1 } });
    await waitFor('Umfrage', () => has(`${card(LUCAS, 'poll1')} .feed-poll`), 6000);
    const poll1 = card(LUCAS, 'poll1');
    check('Umfrage in der Karte: je Antwort eine Zeile mit Prozent und Zahl, der Anteil füllt sie', (await pollRows(poll1)) === 'Ja/50 %/2/0/0/50%|Nein/25 %/1/0/0/25%|Vielleicht/25 %/1/0/0/25%', await pollRows(poll1));
    check('Umfrage: „Umfrage“, Zahl der Stimmen und „Endet: …“', (await text(`${poll1} .feed-poll-label`)) === 'Umfrage' && /^4 Stimmen · Endet: \S/.test(await text(`${poll1} .feed-poll-foot`)), await text(`${poll1} .feed-poll-foot`));
    check('Umfrage: die Frage ist der Text des Beitrags darüber', (await text(`${poll1} .feed-text`)) === 'Grillen am Samstag?');
    await click(`${poll1} .poll-opt[data-option="1"]`);
    await waitFor('Stimme', async () => JSON.stringify(last('vote')?.options) === '[1]' && (await pollRows(poll1)) === 'Ja/40 %/2/0/0/40%|Nein/40 %/2/1/0/40%|Vielleicht/20 %/1/0/0/20%', 5000);
    check('Abstimmen: „vote“ ans Handy, die eigene Wahl ist hervorgehoben und mitgezählt', last('vote').author === LUCAS && last('vote').post === 'poll1' && /^5 Stimmen/.test(await text(`${poll1} .feed-poll-foot`)) && (await has(`${poll1} .poll-opt.mine .poll-mark svg`)));
    check('Ein Klick in die Umfrage öffnet nicht den Beitrag', (await page.eval('FEED.stack.length')) === 0);
    await click(`${poll1} .poll-opt[data-option="0"]`);
    await waitFor('andere Antwort', async () => JSON.stringify(last('vote')?.options) === '[0]' && (await pollRows(poll1)) === 'Ja/60 %/3/1/0/60%|Nein/20 %/1/0/0/20%|Vielleicht/20 %/1/0/0/20%', 5000);
    check('Ändern: eine andere Antwort ersetzt die bisherige', /^5 Stimmen/.test(await text(`${poll1} .feed-poll-foot`)));
    await page.shot(shots, '21-umfrage');
    await click(`${poll1} .poll-opt[data-option="0"]`);
    await waitFor('zurückgenommen', async () => JSON.stringify(last('vote')?.options) === '[]' && (await pollRows(poll1)) === 'Ja/50 %/2/0/0/50%|Nein/25 %/1/0/0/25%|Vielleicht/25 %/1/0/0/25%', 5000);
    check('Zurücknehmen: dieselbe Antwort noch einmal – „vote“ mit leerer Stimme', /^4 Stimmen/.test(await text(`${poll1} .feed-poll-foot`)) && !(await has(`${poll1} .poll-opt.mine`)));
    // Geteiltes Abbild: trägt die Umfrage, die Stimme daran gilt dem Original.
    const pollBoost = await page.eval(`feedRpc('boost', { author: '${LUCAS}', post: 'poll1' }).then((r) => r.post)`);
    await waitFor('Abbild mit Umfrage', () => has(`${card(ME, pollBoost)} .feed-poll`), 6000);
    await click(`${card(ME, pollBoost)} .poll-opt[data-option="2"]`);
    await waitFor('Stimme am Abbild', async () => last('vote')?.post === pollBoost && (await pollRows(poll1)) === 'Ja/40 %/2/0/0/40%|Nein/20 %/1/0/0/20%|Vielleicht/40 %/2/1/0/40%', 6000);
    check('Geteiltes Abbild: Umfrage dabei, die Stimme daran zählt am Original und am Abbild', last('vote').author === ME && (await pollRows(card(ME, pollBoost))) === (await pollRows(poll1)));
    // Beendet: gesperrt, kein „Endet“.
    feed.arrive({ author: LUCAS, id: 'poll2', text: 'Schon vorbei?', poll: { options: ['Früh', 'Spät'], counts: [3, 1], endsAt: Date.now() - 60000, myVote: 0 } });
    await waitFor('beendete Umfrage', () => has(`${card(LUCAS, 'poll2')} .feed-poll.ended`), 6000);
    const votes = count('vote');
    await page.eval(`document.querySelector('${card(LUCAS, 'poll2')} .poll-opt[data-option="1"]').click(); true`);
    await sleep(400);
    check('Beendete Umfrage: „Umfrage beendet“, Zeilen gesperrt, der Stand bleibt', (await text(`${card(LUCAS, 'poll2')} .feed-poll-label`)) === 'Umfrage beendet' && (await pollRows(card(LUCAS, 'poll2'))) === 'Früh/75 %/3/1/1/75%|Spät/25 %/1/0/1/25%' && (await text(`${card(LUCAS, 'poll2')} .feed-poll-foot`)) === '4 Stimmen' && count('vote') === votes, await pollRows(card(LUCAS, 'poll2')));

    // Umfrage beim Verfassen: 2 bis 6 Antworten, Laufzeit; ohne Frage (Text) und ohne zwei Antworten kein Posten.
    const composeBox = '.overlay:not(.leaving) .dialog.feed-compose';
    const pollField = (n, value) => page.eval(`(() => { const i = document.querySelectorAll('${composeBox} .feed-poll-input')[${n}]; if (!i) throw new Error('Feld ${n} fehlt'); i.focus(); i.value = ${JSON.stringify(value)}; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    const postDisabled = () => page.eval(`document.querySelector('${composeBox} .feed-post').disabled`);
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    check('Neuer Beitrag: „Umfrage hinzufügen“ und „Später posten“', (await page.eval(`document.querySelector('${composeBox} .feed-add-poll')?.title`)) === 'Umfrage hinzufügen' && (await page.eval(`document.querySelector('${composeBox} .feed-later')?.title`)) === 'Später posten');
    await typeInto(`${composeBox} .feed-compose-text`, 'Wohin im Sommer?');
    await click(`${composeBox} .feed-add-poll`);
    await waitFor('Felder', () => has(`${composeBox} .feed-poll-edit:not([hidden]) .feed-poll-input`), 3000);
    const fresh = await page.eval(`[document.querySelectorAll('${composeBox} .feed-poll-input').length, document.querySelector('${composeBox} .feed-post').disabled, document.querySelector('${composeBox} .feed-poll-duration button.on').textContent, [...document.querySelectorAll('${composeBox} .feed-poll-duration button')].map((b) => b.textContent).join('|'), document.querySelector('${composeBox} .feed-poll-input').placeholder]`);
    check('Umfrage im Dialog: zwei Felder, Laufzeit 1 Tag · 3 Tage · 7 Tage · Ohne Ende, Posten erst mit zwei Antworten', fresh[0] === 2 && fresh[1] === true && fresh[2] === '1 Tag' && fresh[3] === '1 Tag|3 Tage|7 Tage|Ohne Ende' && fresh[4] === 'Antwort 1', JSON.stringify(fresh));
    await pollField(0, 'Meer');
    await pollField(1, 'Berge');
    check('Zwei Antworten: Posten möglich', (await postDisabled()) === false);
    await click(`${composeBox} .feed-poll-option-add`);
    await pollField(2, 'Balkonien');
    await page.eval(`document.querySelectorAll('${composeBox} .feed-poll-option-remove')[1].click(); true`);
    const kept = await page.eval(`[...document.querySelectorAll('${composeBox} .feed-poll-input')].map((i) => i.value).join('|')`);
    check('Antwort hinzufügen und entfernen: die übrigen bleiben', kept === 'Meer|Balkonien', kept);
    await click(`${composeBox} .feed-poll-duration button[data-days="7"]`);
    await typeInto(`${composeBox} .feed-compose-text`, '  ');
    check('Ohne Frage (Text) kein Posten und kein Planen', (await postDisabled()) === true && (await page.eval(`document.querySelector('${composeBox} .feed-later').disabled`)) === true);
    await typeInto(`${composeBox} .feed-compose-text`, 'Wohin im Sommer?');
    await page.shot(shots, '22-umfrage-verfassen');
    await click(`${composeBox} .feed-post`);
    await waitFor('Umfrage gepostet', () => last('send')?.text === 'Wohin im Sommer?', 5000);
    check('Posten mit Umfrage: „send“ mit poll {options, days}', JSON.stringify(last('send').poll) === JSON.stringify({ options: ['Meer', 'Balkonien'], days: 7 }), JSON.stringify(last('send').poll));
    await waitFor('Dialog zu', async () => !(await has(composeBox)), 4000);
    const ownPoll = feed.posts.find((x) => x.text === 'Wohin im Sommer?');
    await waitFor('eigene Umfrage', () => has(`${card(ME, ownPoll.id)} .feed-poll`), 6000);
    check('Eigene Umfrage steht in der Zeitleiste: 0 Stimmen, „Endet: …“', (await pollRows(card(ME, ownPoll.id))) === 'Meer/0 %/0/0/0/0%|Balkonien/0 %/0/0/0/0%' && /^0 Stimmen · Endet: /.test(await text(`${card(ME, ownPoll.id)} .feed-poll-foot`)), await text(`${card(ME, ownPoll.id)} .feed-poll-foot`));

    // ---------------------------------------------------------------- Stufe 65: „Später posten“ und die Liste „Geplant“
    const localInput = (ms) => { const d = new Date(ms); const pad = (x) => String(x).padStart(2, '0'); return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`; };
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    await typeInto(`${composeBox} .feed-compose-text`, 'Geplant vom Computer');
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'geplant.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has(`${composeBox} .feed-drafts .feed-draft`), 5000);
    await click(`${composeBox} .feed-later`);
    await waitFor('Zeitwahl', () => has('.overlay:not(.leaving) .dialog.feed-schedule'), 3000);
    const choices = await page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog.feed-schedule .feed-schedule-choice')].map((b) => b.dataset.choice + ':' + b.querySelector('.feed-schedule-label').textContent).join('|')");
    const tonight = new Date().getHours() < 20 ? 'tonight:Heute um 20 Uhr|' : '';
    check('„Später posten“: Schnellwahl wie in der App und „Datum und Uhrzeit wählen …“', choices === `hour:In 1 Stunde|${tonight}tomorrow:Morgen um 8 Uhr|day:In 24 Stunden|pick:Datum und Uhrzeit wählen …`, choices);
    await page.shot(shots, '23-spaeter-posten');
    await click('.overlay:not(.leaving) .dialog.feed-schedule .feed-schedule-pick');
    await waitFor('Datum und Uhrzeit', () => has('.overlay:not(.leaving) .dialog input[type="datetime-local"]'), 3000);
    check('Datum und Uhrzeit: derselbe Dialog wie bei geplanten Nachrichten', (await page.eval("(() => { const d = document.querySelector('.overlay:not(.leaving) .dialog input[type=\"datetime-local\"]').closest('.dialog'); return [d.querySelector('h3').textContent, d.querySelector('.sched-when span').textContent, d.querySelector('.buttons button:last-child').textContent].join('|'); })()")) === 'Später posten|Senden am|Planen');
    const setWhen = (ms) => page.eval(`(() => { const i = document.querySelector('.overlay:not(.leaving) .dialog input[type="datetime-local"]'); i.value = ${JSON.stringify(localInput(ms))}; i.dispatchEvent(new Event('input', { bubbles: true })); i.closest('.dialog').querySelector('.buttons button:last-child').click(); return true; })()`);
    await setWhen(Date.now() - 3600000);
    check('Zeitpunkt in der Vergangenheit: Hinweis, nichts geplant', (await page.eval("document.querySelector('.overlay:not(.leaving) .dialog .sched-error')?.hidden")) === false && count('schedule') === 0);
    const planAt = new Date(Date.now() + 2 * 86400000);
    planAt.setSeconds(0, 0);
    await setWhen(planAt.getTime());
    await waitFor('geplant', () => last('schedule')?.text === 'Geplant vom Computer', 8000);
    check('Planen mit Foto: hochgeladen, dann „schedule“ mit Zeitpunkt – nichts wird gepostet', last('schedule').at === planAt.getTime() && last('schedule').uploads.length === 1 && feed.scheduled.length === 1 && !feed.posts.some((x) => x.text === 'Geplant vom Computer'), JSON.stringify({ at: last('schedule').at, want: planAt.getTime() }));
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 4000);
    check('Geplant: Meldung „Beitrag geplant.“, der Dialog ist zu', (await toastText()) === 'Beitrag geplant.');
    // Nur Text mit Umfrage, Schnellwahl „In 1 Stunde“.
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    await typeInto(`${composeBox} .feed-compose-text`, 'In einer Stunde?');
    await click(`${composeBox} .feed-add-poll`);
    await pollField(0, 'Ja');
    await pollField(1, 'Nein');
    const hourFrom = Date.now();
    await click(`${composeBox} .feed-later`);
    await waitFor('Zeitwahl', () => has('.overlay:not(.leaving) .dialog.feed-schedule'), 3000);
    await click('.overlay:not(.leaving) .dialog.feed-schedule [data-choice="hour"]');
    await waitFor('geplant', () => last('schedule')?.text === 'In einer Stunde?', 5000);
    const hour = last('schedule');
    check('Schnellwahl „In 1 Stunde“ mit Umfrage: „schedule“ mit at und poll, ohne Fotos', hour.at >= hourFrom + 3600000 && hour.at <= Date.now() + 3600000 && JSON.stringify(hour.poll) === JSON.stringify({ options: ['Ja', 'Nein'], days: 1 }) && !hour.uploads?.length, JSON.stringify(hour));
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 4000);
    // Liste „Geplant“ im eigenen Feed.
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('Liste „Geplant“', () => page.eval("document.querySelectorAll('#feed-list .feed-scheduled .feed-scheduled-row').length === 2"), 6000);
    const plannedRows = () => page.eval("[...document.querySelectorAll('#feed-list .feed-scheduled-row')].map((r) => [r.querySelector('.feed-scheduled-when').textContent, r.querySelector('.feed-scheduled-text')?.textContent || '', r.querySelector('.feed-scheduled-parts')?.textContent || '', r.querySelector('.feed-scheduled-thumb') ? 1 : 0, [...r.querySelectorAll('.feed-scheduled-actions button')].map((b) => b.textContent).join('+')].join('/'))");
    const rows = await plannedRows();
    check('Geplant: der nächste zuerst, mit Zeit, Text, Anhang, „Löschen“, „Bearbeiten“ und „Jetzt posten“', rows.length === 2 && /^Wird gepostet: (heute|morgen), \d/.test(rows[0]) && /\/In einer Stunde\?\/Umfrage\/0\/Löschen\+Bearbeiten\+Jetzt posten$/.test(rows[0]) && /^Wird gepostet: \d/.test(rows[1]) && /\/Geplant vom Computer\/Foto\/1\/Löschen\+Bearbeiten\+Jetzt posten$/.test(rows[1]) && (await text('#feed-list .feed-scheduled .list-label')) === 'Geplant', rows.join(' || '));
    await waitFor('Vorschaubild', () => has('#feed-list .feed-scheduled-thumb img'), 6000);
    check('Geplant: Vorschaubild des Fotos kommt per „feedMedia“', true);
    await page.shot(shots, '24-geplant');
    // „Jetzt posten“.
    const hourId = feed.scheduled.find((x) => x.text === 'In einer Stunde?').id;
    await click(`#feed-list .feed-scheduled-row[data-scheduled="${hourId}"] .feed-scheduled-now`);
    await waitFor('gepostet', async () => last('postScheduled')?.scheduled === hourId && (await page.eval("document.querySelectorAll('#feed-list .feed-scheduled-row').length")) === 1, 6000);
    const hourPost = feed.posts.find((x) => x.text === 'In einer Stunde?');
    await waitFor('Beitrag im eigenen Feed', () => has(`${card(ME, hourPost.id)} .feed-poll`), 6000);
    check('„Jetzt posten“: „postScheduled“ ans Handy, die Zeile ist weg, der Beitrag (mit Umfrage) steht im Feed', (await toastText()) === 'Wird gepostet …' && (await pollRows(card(ME, hourPost.id))) === 'Ja/0 %/0/0/0/0%|Nein/0 %/0/0/0/0%');
    // „Löschen“ mit Rückfrage.
    const photoId = feed.scheduled[0].id;
    await click(`#feed-list .feed-scheduled-row[data-scheduled="${photoId}"] .feed-scheduled-delete`);
    await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent === 'Diesen geplanten Beitrag löschen?'"), 3000);
    await confirm();
    await waitFor('gelöscht', async () => last('cancelScheduled')?.scheduled === photoId && !(await has('#feed-list .feed-scheduled')), 6000);
    check('„Löschen“: Rückfrage, „cancelScheduled“ ans Handy, ohne Geplantes keine Liste', feed.scheduled.length === 0);
    // Am Handy geplant bzw. vom Wecker gepostet: Die Liste zieht von selbst nach; ohne „Wecker und Erinnerungen“ der Hinweis.
    feed.exactAlarms = false;
    feed.handle({ action: 'schedule', text: 'Vom Wecker gepostet', at: Date.now() + 5000 });
    await waitFor('am Handy geplant', () => has('#feed-list .feed-scheduled-row'), 6000);
    check('Am Handy geplant: erscheint von selbst; Hinweis ohne „Wecker und Erinnerungen“', /bis zu 10 Minuten später/.test((await text('#feed-list .feed-scheduled-hint')) || ''));
    feed.exactAlarms = true;
    feed.runDue(Date.now() + 6000);
    await waitFor('vom Wecker gepostet', async () => !(await has('#feed-list .feed-scheduled')) && (await page.eval("[...document.querySelectorAll('#feed-list .feed-card .feed-text')].some((x) => x.textContent === 'Vom Wecker gepostet')")), 6000);
    check('Zum Zeitpunkt postet das Handy: Zeile weg, Beitrag da', true);

    // ---------------------------------------------------------------- Stufe 65: Fotos in hoher Qualität
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);
    await click('.side-head .feed-settings-btn');
    await waitFor('Schalter', () => has('.feed-settings .feed-pref-hqPhotos'), 5000);
    const hqRow = await page.eval("(() => { const r = document.querySelector('.feed-settings .feed-pref-hqPhotos'); return [r.querySelector('.set-title').textContent, r.querySelector('.set-sub').textContent, r.querySelector('input').checked, r.previousElementSibling.textContent]; })()");
    check('Feed-Einstellungen: „Fotos in hoher Qualität“ unter „Medien“, aus, mit dem ehrlichen Hinweis', hqRow[0] === 'Fotos in hoher Qualität' && /nicht über das Postfach eines Mesh-Nodes/.test(hqRow[1]) && /bis dahin die Vorschau/.test(hqRow[1]) && hqRow[2] === false && hqRow[3] === 'Medien', JSON.stringify(hqRow));
    await click('.feed-settings .feed-pref-hqPhotos input');
    await waitFor('hqPhotos', () => last('setPrefs')?.hqPhotos === true && feed.prefs.hqPhotos === true, 4000);
    check('Schalter an: „setPrefs“ {hqPhotos: true} – nur dieses Feld', Object.keys(last('setPrefs')).filter((k) => !['t', 'id', 'action'].includes(k)).join() === 'hqPhotos');
    await page.shot(shots, '25-fotos-hohe-qualitaet');
    await escape();
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 3000);
    // Posten vom Computer: Es gilt die Einstellung des Handys – der Computer schickt dieselbe Anfrage wie sonst.
    const bigPng = demoPng(200, 150, [30, 160, 90]).toString('base64');
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    await typeInto(`${composeBox} .feed-compose-text`, 'In hoher Qualität vom Computer');
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(bigPng)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'hoch.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has(`${composeBox} .feed-drafts .feed-draft`), 5000);
    await click(`${composeBox} .feed-post`);
    await waitFor('gepostet', () => last('send')?.text === 'In hoher Qualität vom Computer', 8000);
    const hqPost = await waitFor('Beitrag am Handy', () => feed.posts.find((x) => x.text === 'In hoher Qualität vom Computer'), 4000);
    check('Posten mit Schalter an: dieselbe Anfrage „send“ – das Handy legt die volle Datei an', Object.keys(last('send')).filter((k) => !['t', 'id', 'action'].includes(k)).sort().join() === 'text,uploads' && feed.photos.has(`${ME}/${hqPost.id}#0`));
    await waitFor('volle Datei in der Karte', () => page.eval(`(() => { const t = document.querySelector('${card(ME, hqPost.id)} .feed-tile'); const i = t?.querySelector('img'); return !!i && t.dataset.full === '1' && i.naturalWidth === 200; })()`), 10000);
    check('Karte: zeigt die volle Datei (über „fileInfo“/„fileChunk“ mit feed + photo), keine Marke „HD“', !(await has(`${card(ME, hqPost.id)} .feed-load`)));
    // Fremdes Foto, dessen Datei am Handy noch lädt: Vorschau mit dezentem Hinweis; das Vollbild stößt das Laden an.
    feed.images.set('feed_hq1-0123456789ab.jpg', demoPng(80, 60, [10, 120, 200]));
    feed.addHqPhoto(LUCAS, 'hq1', 0, demoPng(400, 300, [10, 120, 200]), false);
    feed.arrive({ author: LUCAS, id: 'hq1', text: 'Panorama in hoher Qualität', images: [{ id: 'feed_hq1-0123456789ab.jpg', w: 800, h: 600 }] });
    const hqTile = `${card(LUCAS, 'hq1')} .feed-tile`;
    await waitFor('Vorschau in der Karte', () => page.eval(`document.querySelector('${hqTile} img')?.naturalWidth === 80`), 8000);
    const pending = await page.eval(`(() => { const t = document.querySelector('${hqTile}'); const b = t.parentElement.querySelector(':scope > .feed-load'); return [b?.querySelector('.feed-load-label').textContent, b?.title, t.dataset.full || '', t.dataset.pending || '']; })()`);
    check('Datei am Handy noch nicht da: Vorschau mit der Marke „HD“ (wie in der App) an der Kachel', pending[0] === 'HD' && /Volle Qualität noch nicht geladen/.test(pending[1]) && pending[2] === '' && pending[3] === '1', JSON.stringify(pending));
    await page.shot(shots, '26-foto-vorschau');
    await click(hqTile);
    await waitFor('Vollbild mit Vorschau', () => page.eval("document.querySelector('.viewer .feed-photo-view img')?.naturalWidth === 80"), 8000);
    await waitFor('Hinweis im Vollbild', () => page.eval("document.querySelector('.viewer .feed-hq-loading')?.hidden === false"), 8000);
    await waitFor('Laden am Handy angestoßen', () => feed.photos.get(`${LUCAS}/hq1#0`).wanted === true, 5000);
    check('Vollbild: Vorschau, „Volle Qualität lädt …“, „download“ ans Handy', /Volle Qualität lädt/.test(await text('.viewer .feed-hq-loading')));
    feed.photoArrived(LUCAS, 'hq1', 0);
    await waitFor('volle Datei im Vollbild', () => page.eval("(() => { const v = document.querySelector('.viewer .feed-photo-view'); return v?.dataset.full === '1' && v.querySelector('img').naturalWidth === 400 && v.querySelector('.feed-hq-loading').hidden; })()"), 12000);
    check('Vollbild: sobald das Handy die Datei hat, die volle Datei – der Hinweis ist weg', true);
    await escape();
    await waitFor('Vollbild zu', async () => !(await has('.viewer')), 3000);
    await waitFor('volle Datei in der Karte', () => page.eval(`(() => { const t = document.querySelector('${hqTile}'); return t?.dataset.full === '1' && t.querySelector('img').naturalWidth === 400 && !t.parentElement.querySelector('.feed-load'); })()`), 10000);
    check('Karte: nach dem Ereignis „feed“ die volle Datei, die Marke „HD“ ist weg', true);
    await page.eval("feedRpc('setPrefs', { hqPhotos: false }).then(() => true)");

    // ---------------------------------------------------------------- Stufe 66: Mehrfachauswahl
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);
    feed.arrive({ author: LUCAS, id: 'poll3', text: 'Was bringt ihr mit?', poll: { options: ['Salat', 'Brot', 'Getränke'], counts: [2, 1, 0], endsAt: 0, myVote: -1, multi: true, voters: 2 } });
    const poll3 = card(LUCAS, 'poll3');
    await waitFor('Mehrfachauswahl', () => has(`${poll3} .feed-poll.multi`), 6000);
    const multiLook = await page.eval(`(() => { const c = document.querySelector('${poll3}'); const o = c.querySelector('.poll-opt'); const single = document.querySelector('#feed-list .feed-poll:not(.multi) .poll-opt'); return [c.querySelector('.feed-poll-label').textContent, c.querySelector('.feed-poll-foot').textContent, o.getAttribute('role'), o.getAttribute('aria-checked'), getComputedStyle(o.querySelector('.poll-mark')).borderTopLeftRadius, getComputedStyle(single.querySelector('.poll-mark')).borderTopLeftRadius, single.getAttribute('role')]; })()`);
    check('Mehrfachauswahl: „Umfrage · Mehrfachauswahl“, eckige Kästchen statt runder Knöpfe, „2 Personen haben abgestimmt“', multiLook[0] === 'Umfrage · Mehrfachauswahl' && multiLook[1] === '2 Personen haben abgestimmt' && multiLook[2] === 'checkbox' && multiLook[3] === 'false' && multiLook[4] === '6px' && multiLook[5] === '50%' && multiLook[6] === null, JSON.stringify(multiLook));
    check('Mehrfachauswahl: Anteile bezogen auf die Abstimmenden, nicht auf die Summe der Kreuze', (await pollRows(poll3)) === 'Salat/100 %/2/0/0/100%|Brot/50 %/1/0/0/50%|Getränke/0 %/0/0/0/0%', await pollRows(poll3));
    await click(`${poll3} .poll-opt[data-option="1"]`);
    await waitFor('erste Antwort', async () => JSON.stringify(last('vote')?.options) === '[1]' && (await pollRows(poll3)) === 'Salat/67 %/2/0/0/67%|Brot/67 %/2/1/0/67%|Getränke/0 %/0/0/0/0%', 5000);
    await click(`${poll3} .poll-opt[data-option="2"]`);
    await waitFor('zweite Antwort', async () => JSON.stringify(last('vote')?.options) === '[1,2]' && (await pollRows(poll3)) === 'Salat/67 %/2/0/0/67%|Brot/67 %/2/1/0/67%|Getränke/33 %/1/1/0/33%', 5000);
    check('Mehrere Antworten: jede schaltet für sich um – „vote“ mit options (die ganze Stimme), wer abstimmt, zählt einmal', (await text(`${poll3} .feed-poll-foot`)) === '3 Personen haben abgestimmt' && last('vote').option === undefined && (await page.eval(`document.querySelectorAll('${poll3} .poll-opt[aria-checked="true"]').length`)) === 2);
    await page.shot(shots, '27-mehrfachauswahl');
    await click(`${poll3} .poll-opt[data-option="1"]`);
    await waitFor('eine wieder weg', async () => JSON.stringify(last('vote')?.options) === '[2]' && (await pollRows(poll3)) === 'Salat/67 %/2/0/0/67%|Brot/33 %/1/0/0/33%|Getränke/33 %/1/1/0/33%', 5000);
    await click(`${poll3} .poll-opt[data-option="2"]`);
    await waitFor('zurückgenommen', async () => JSON.stringify(last('vote')?.options) === '[]' && (await text(`${poll3} .feed-poll-foot`)) === '2 Personen haben abgestimmt', 5000);
    check('Die letzte Antwort abwählen nimmt die Stimme zurück („vote“ mit leerer Liste)', (await pollRows(poll3)) === 'Salat/100 %/2/0/0/100%|Brot/50 %/1/0/0/50%|Getränke/0 %/0/0/0/0%', await pollRows(poll3));

    // Beim Verfassen: Schalter „Mehrfachauswahl“.
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    await typeInto(`${composeBox} .feed-compose-text`, 'Wann passt es euch?');
    await click(`${composeBox} .feed-add-poll`);
    await waitFor('Schalter', () => has(`${composeBox} .feed-poll-multi input`), 3000);
    const multiRow = await page.eval(`(() => { const r = document.querySelector('${composeBox} .feed-poll-multi'); return [r.querySelector('.set-title').textContent, r.querySelector('.set-sub').textContent, r.querySelector('input').checked]; })()`);
    check('Umfrage im Dialog: Schalter „Mehrfachauswahl“ (aus)', multiRow[0] === 'Mehrfachauswahl' && multiRow[1] === 'Es dürfen mehrere Antworten gewählt werden.' && multiRow[2] === false, JSON.stringify(multiRow));
    await pollField(0, 'Freitag');
    await pollField(1, 'Samstag');
    await click(`${composeBox} .feed-poll-multi input`);
    await click(`${composeBox} .feed-poll-duration button[data-days="3"]`);
    check('Der Schalter bleibt an, wenn die Laufzeit wechselt', (await page.eval(`document.querySelector('${composeBox} .feed-poll-multi input').checked`)) === true);
    await page.shot(shots, '28-mehrfachauswahl-verfassen');
    await click(`${composeBox} .feed-post`);
    await waitFor('gepostet', () => last('send')?.text === 'Wann passt es euch?', 5000);
    check('Posten: „send“ mit poll {options, days, multi: true}', JSON.stringify(last('send').poll) === JSON.stringify({ options: ['Freitag', 'Samstag'], days: 3, multi: true }), JSON.stringify(last('send').poll));
    await waitFor('Dialog zu', async () => !(await has(composeBox)), 4000);
    const multiOwn = feed.posts.find((x) => x.text === 'Wann passt es euch?');
    const own66 = card(ME, multiOwn.id);
    await waitFor('eigene Umfrage', () => has(`${own66} .feed-poll.multi`), 6000);

    // ---------------------------------------------------------------- Stufe 66: Stimmen ansehen und Umfrage beenden (nur der Verfasser)
    const ownMenu66 = await menuOf(own66);
    check('Eigene Umfrage: „Stimmen ansehen“ und „Umfrage beenden“ im Menü – an einer fremden nicht', /\|Stimmen ansehen\|Umfrage beenden\|/.test(ownMenu66) && !/Stimmen ansehen|Umfrage beenden/.test(await menuOf(poll3)), ownMenu66);
    check('Ohne Stimmen ist die Zeile mit der Zahl kein Knopf', !(await has(`${own66} .feed-poll-votes`)) && /^0 Personen haben abgestimmt · Endet: /.test(await text(`${own66} .feed-poll-foot`)));
    feed.voteArrived(multiOwn.id, LUCAS, [0, 1]);
    feed.voteArrived(multiOwn.id, STEVEN, [1]);
    await waitFor('Stimmen', async () => /^2 Personen haben abgestimmt/.test((await text(`${own66} .feed-poll-votes`)) || ''), 6000);
    check('Stimmen treffen ein: Stand in der Karte, die Zahl der Stimmen wird zum Knopf', (await pollRows(own66)) === 'Freitag/50 %/1/0/0/50%|Samstag/100 %/2/0/0/100%', await pollRows(own66));
    await click(`${own66} .feed-poll-votes`);
    await waitFor('Dialog „Stimmen ansehen“', () => has('.overlay.feed-voters-overlay .feed-voter-row'), 5000);
    const votersShown = await page.eval("(() => { const d = document.querySelector('.overlay.feed-voters-overlay .dialog'); return [d.querySelector('h3').textContent, [...d.querySelectorAll('.feed-voters-option, .feed-voter-row')].map((e) => (e.classList.contains('feed-voters-option') ? '#' + e.textContent : e.querySelector('.feed-row-name').textContent)).join('|')]; })()");
    check('Stimmen ansehen: je Antwort die Namen („voters“ ans Handy), neueste Stimme zuerst', votersShown[0] === 'Stimmen ansehen' && votersShown[1] === '#Freitag · 1|Lucas Brandt|#Samstag · 2|Steven Burghardt|Lucas Brandt' && last('voters').post === multiOwn.id, JSON.stringify(votersShown));
    check('Ein Klick auf die Zahl öffnet nicht den Beitrag', (await page.eval('FEED.stack.length')) === 0);
    await page.shot(shots, '29-stimmen-ansehen');
    await click('.overlay.feed-voters-overlay .feed-voter-row');
    await waitFor('Feed des Abstimmenden', async () => (await has('#feed-list.feed-profile .feed-hero')) && /Lucas Brandt/.test((await text('.feed-hero h2')) || ''), 5000);
    check('Stimmen ansehen: ein Klick auf den Namen öffnet dessen Feed, der Dialog ist zu', !(await has('.overlay.feed-voters-overlay:not(.leaving)')));
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(own66), 5000);
    await click(`${own66} .feed-more`);
    await menuItem('Stimmen ansehen');
    await waitFor('Dialog aus dem Menü', () => has('.overlay.feed-voters-overlay .feed-voter-row'), 5000);
    await escape();
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 3000);
    await click(`${own66} .feed-more`);
    await menuItem('Umfrage beenden');
    await waitFor('Rückfrage', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent === 'Umfrage beenden?'"), 3000);
    check('Umfrage beenden: Rückfrage mit den Folgen – noch nichts ans Handy', /wird zum Endstand/.test(await text('.overlay:not(.leaving) .dialog p')) && (await page.eval("document.querySelector('.overlay:not(.leaving) .dialog .buttons button:last-child').textContent")) === 'Umfrage beenden' && count('endPoll') === 0);
    await page.shot(shots, '30-umfrage-beenden');
    await confirm();
    await waitFor('beendet', async () => last('endPoll')?.post === multiOwn.id && (await has(`${own66} .feed-poll.ended`)), 5000);
    const endedMenu = await menuOf(own66);
    check('Vorzeitig beendet: „Umfrage beendet“, Zeilen gesperrt, kein „Endet“, der Stand bleibt; „Stimmen ansehen“ bleibt, „Umfrage beenden“ ist weg', (await text(`${own66} .feed-poll-label`)) === 'Umfrage beendet' && (await pollRows(own66)) === 'Freitag/50 %/1/0/1/50%|Samstag/100 %/2/0/1/100%' && (await text(`${own66} .feed-poll-votes`)) === '2 Personen haben abgestimmt' && /Stimmen ansehen/.test(endedMenu) && !/Umfrage beenden/.test(endedMenu) && feed.posts.find((x) => x.id === multiOwn.id).poll.closedAt > 0, endedMenu);

    // ---------------------------------------------------------------- Stufe 66: geplanten Beitrag bearbeiten
    feed.uploads.set('upload-e2e-plan', { name: 'plan.png', bytes: Buffer.from(png, 'base64') });
    const editAt = Date.now() + 3 * 3600000;
    const planId = feed.handle({ action: 'schedule', text: 'Geplant, wird bearbeitet', at: editAt, uploads: [{ upload: 'upload-e2e-plan' }] }).scheduled;
    await page.eval(`openFeedProfile('${ME}'); true`);
    const planRow = (id) => `#feed-list .feed-scheduled-row[data-scheduled="${id}"]`;
    await waitFor('Zeile', () => has(`${planRow(planId)} .feed-scheduled-edit`), 6000);
    check('Geplant: „Bearbeiten“ zwischen „Löschen“ und „Jetzt posten“', (await page.eval(`[...document.querySelectorAll('${planRow(planId)} .feed-scheduled-actions button')].map((b) => b.textContent).join('+')`)) === 'Löschen+Bearbeiten+Jetzt posten');
    const planBox = `${composeBox}.planned`;
    const openPlan = async (id) => {
      await click(`${planRow(id)} .feed-scheduled-edit`);
      await waitFor('Dialog „Geplanten Beitrag bearbeiten“', () => has(planBox), 3000);
    };
    const drafts66 = count('draft');
    await openPlan(planId);
    const planDialog = await page.eval(`(() => { const d = document.querySelector('${planBox}'); return [d.querySelector('h3').textContent, d.querySelector('.feed-compose-text').value, d.querySelector('.feed-compose-when').textContent, d.querySelector('.feed-post').textContent, d.querySelector('.feed-post').disabled, d.querySelector('.feed-later').title, d.querySelector('.feed-draft.kept .feed-kept-label')?.textContent, d.dataset.scheduled, d.querySelector('.feed-draft.kept .feed-draft-remove')?.title]; })()`);
    check('Bearbeiten: Dialog mit Text, Zeitpunkt und der Kachel für die Kopie am Handy („Foto“); „Speichern“ und „Zeitpunkt ändern“', planDialog[0] === 'Geplanten Beitrag bearbeiten' && planDialog[1] === 'Geplant, wird bearbeitet' && /^Wird gepostet: (heute|morgen), \d/.test(planDialog[2]) && planDialog[3] === 'Speichern' && planDialog[4] === false && planDialog[5] === 'Zeitpunkt ändern' && planDialog[6] === 'Foto' && planDialog[7] === planId && planDialog[8] === 'Fotos bzw. Video entfernen', JSON.stringify(planDialog));
    await waitFor('Vorschaubild der Kopie', () => page.eval(`(() => { const i = document.querySelector('${planBox} .feed-draft.kept img'); return !!i && i.complete && i.naturalWidth > 0; })()`), 6000);
    await sleep(300);
    check('Bearbeiten fasst den Entwurf des Handys nicht an', count('draft') === drafts66 && count('saveDraft') === count('saveDraft'));
    await page.shot(shots, '31-geplant-bearbeiten');
    await typeInto(`${planBox} .feed-compose-text`, 'Geplant und bearbeitet');
    await click(`${planBox} .feed-add-poll`);
    await waitFor('Felder', () => has(`${planBox} .feed-poll-input`), 3000);
    await pollField(0, 'Ja');
    await pollField(1, 'Nein');
    await click(`${planBox} .feed-poll-multi input`);
    await click(`${planBox} .feed-post`);
    await waitFor('gespeichert', () => last('editScheduled')?.text === 'Geplant und bearbeitet', 5000);
    const e1 = last('editScheduled');
    check('Speichern: „editScheduled“ an Ort und Stelle – der Zeitpunkt bleibt, die Kopien bleiben (media keep, kein Upload), Umfrage mit Mehrfachauswahl', e1.scheduled === planId && e1.at === editAt && e1.media === 'keep' && e1.uploads === undefined && JSON.stringify(e1.poll) === JSON.stringify({ options: ['Ja', 'Nein'], days: 1, multi: true }) && feed.scheduled.find((x) => x.id === planId).files.length === 1 && feed.scheduled.length === 1, JSON.stringify(e1));
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 4000);
    check('Gespeichert: Meldung „Geplanter Beitrag gespeichert.“', (await toastText()) === 'Geplanter Beitrag gespeichert.');
    await waitFor('Zeile zieht nach', async () => (await text(`${planRow(planId)} .feed-scheduled-text`)) === 'Geplant und bearbeitet' && (await text(`${planRow(planId)} .feed-scheduled-parts`)) === 'Foto · Umfrage', 6000);
    // Wieder öffnen: Umfrage samt Mehrfachauswahl ist vorbelegt; unverändert schließt Escape ohne Rückfrage.
    await openPlan(planId);
    await waitFor('Umfrage vorbelegt', () => has(`${planBox} .feed-poll-input`), 3000);
    const again = await page.eval(`(() => { const d = document.querySelector('${planBox}'); return [[...d.querySelectorAll('.feed-poll-input')].map((i) => i.value).join('|'), d.querySelector('.feed-poll-multi input').checked, d.querySelector('.feed-poll-duration button.on').dataset.days, d.querySelector('.feed-add-poll').getAttribute('aria-pressed')].join('/'); })()`);
    check('Bearbeiten: Antworten, Laufzeit und „Mehrfachauswahl“ der Umfrage sind vorbelegt', again === 'Ja|Nein/true/1/true', again);
    await escape();
    await waitFor('zu ohne Rückfrage', async () => !(await has('.overlay:not(.leaving)')), 3000);
    check('Unverändert: Escape schließt ohne Rückfrage, nichts geht ans Handy', count('editScheduled') === 1);
    // Neue Datei ersetzt die Kopie am Handy: hochladen, dann ersetzt ein neuer Plan den alten.
    await openPlan(planId);
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(bigPng)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'neu.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('neue Vorschau', () => has(`${planBox} .feed-drafts .feed-draft:not(.kept)`), 5000);
    check('Neue Datei: ersetzt die Kopie – Kachel der Kopie weg, Hinweis', !(await has(`${planBox} .feed-draft.kept`)) && (await toastText()) === 'Die neuen Dateien ersetzen die geplanten Fotos bzw. das Video.' && (await page.eval(`document.querySelectorAll('${planBox} .feed-draft').length`)) === 1);
    await click(`${planBox} .feed-post`);
    await waitFor('ersetzt', () => last('editScheduled')?.uploads?.length === 1, 8000);
    const e2 = last('editScheduled');
    const plan2 = await waitFor('neuer Plan', () => feed.scheduled.find((x) => x.id !== planId && x.text === 'Geplant und bearbeitet'), 4000);
    check('Speichern mit neuer Datei: hochgeladen, „editScheduled“ mit uploads – der neue Plan ersetzt den alten samt Kopien', e2.scheduled === planId && e2.at === editAt && e2.media === undefined && feed.scheduled.length === 1 && plan2.files.length === 1 && plan2.files[0].bytes.length === Buffer.from(bigPng, 'base64').length && plan2.poll?.multi === true, JSON.stringify({ ...e2, uploads: e2.uploads.length }));
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 4000);
    await waitFor('neue Zeile', () => has(`${planRow(plan2.id)} .feed-scheduled-edit`), 6000);
    // Medien entfernen und über die Uhr einen neuen Zeitpunkt wählen.
    await openPlan(plan2.id);
    await click(`${planBox} .feed-draft.kept .feed-draft-remove`);
    check('„Entfernen“ an der Kachel: keine Medien mehr im Dialog', !(await has(`${planBox} .feed-draft`)));
    await escape();
    await waitFor('Rückfrage', () => page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog h3')].some((x) => x.textContent === 'Änderungen verwerfen?')"), 3000);
    check('Geändert: Escape fragt „Änderungen verwerfen?“', true);
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving)')].at(-1).querySelector('.buttons button:first-child').click()");
    const retimeFrom = Date.now();
    await click(`${planBox} .feed-later`);
    await waitFor('Zeitwahl', () => page.eval("document.querySelector('.overlay:not(.leaving) .dialog.feed-schedule h3')?.textContent === 'Zeitpunkt ändern'"), 3000);
    await click('.overlay:not(.leaving) .dialog.feed-schedule [data-choice="hour"]');
    await waitFor('gespeichert', () => last('editScheduled')?.media === 'none', 5000);
    const e3 = last('editScheduled');
    check('Medien entfernt, neuer Zeitpunkt über die Uhr: „editScheduled“ mit media none und at – die Kopien am Handy sind weg', e3.scheduled === plan2.id && e3.at >= retimeFrom + 3600000 && e3.at <= Date.now() + 3600000 && e3.uploads === undefined && feed.scheduled.find((x) => x.id === plan2.id).files.length === 0, JSON.stringify(e3));
    await waitFor('Zeile ohne Vorschaubild', async () => !(await has(`${planRow(plan2.id)} .feed-scheduled-thumb`)) && (await text(`${planRow(plan2.id)} .feed-scheduled-parts`)) === 'Umfrage', 6000);
    // „Nicht gepostet“ (der Zeitpunkt ist vorbei): „Speichern“ fragt nach einem neuen.
    Object.assign(feed.scheduled.find((x) => x.id === plan2.id), { at: Date.now() - 60000, failed: true });
    feed.changed();
    await waitFor('Nicht gepostet', () => has(`${planRow(plan2.id)}.failed`), 6000);
    await openPlan(plan2.id);
    check('Zeitpunkt vorbei: Hinweis im Dialog', /Der Zeitpunkt ist vorbei/.test(await text(`${planBox} .feed-compose-when.failed`)));
    await click(`${planBox} .feed-post`);
    await waitFor('Zeitwahl statt Speichern', () => has('.overlay:not(.leaving) .dialog.feed-schedule [data-choice="day"]'), 3000);
    const edits = count('editScheduled');
    await click('.overlay:not(.leaving) .dialog.feed-schedule [data-choice="day"]');
    await waitFor('neu geplant', () => count('editScheduled') === edits + 1 && feed.scheduled.find((x) => x.id === plan2.id)?.failed === false, 5000);
    check('„Speichern“ nach vorbei: erst die Zeitwahl, dann „editScheduled“ – der Beitrag ist wieder geplant', last('editScheduled').at > Date.now() + 23 * 3600000);
    await waitFor('wieder geplant', async () => /^Wird gepostet: /.test((await text(`${planRow(plan2.id)} .feed-scheduled-when`)) || ''), 6000);
    feed.handle({ action: 'cancelScheduled', scheduled: plan2.id });
    await waitFor('Liste leer', async () => !(await has('#feed-list .feed-scheduled')), 6000);

    // ---------------------------------------------------------------- Stufe 66: große Dateien auf Klick, Fortschritt
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);
    const MB = 1024 * 1024;
    // Ein gültiges PNG, mit Nullen auf über 8 MB gebracht (hinter dem Ende des Bildes – der Decoder überliest sie).
    feed.images.set('feed_big1-0123456789ab.jpg', demoPng(60, 40, [200, 90, 30]));
    feed.addHqPhoto(LUCAS, 'big1', 0, Buffer.concat([demoPng(300, 200, [200, 90, 30]), Buffer.alloc(9 * MB)]), true);
    feed.arrive({ author: LUCAS, id: 'big1', text: 'Sehr großes Foto', images: [{ id: 'feed_big1-0123456789ab.jpg', w: 900, h: 600 }] });
    const bigCell = `${card(LUCAS, 'big1')} .feed-cell`;
    await waitFor('Vorschau', () => page.eval(`document.querySelector('${bigCell} .feed-tile img')?.naturalWidth === 60`), 8000);
    await sleep(600);
    const bigBtn = await page.eval(`(() => { const b = document.querySelector('${bigCell} > .feed-load'); return [b?.querySelector('.feed-load-label').textContent, b?.title, document.querySelector('${bigCell} .feed-tile').dataset.full || '', b?.classList.contains('loading')]; })()`);
    check('Foto in hoher Qualität über 8 MB: bleibt nicht stumm bei der Vorschau – Knopf „HD · 9 MB“ an der Kachel', /^HD · 9(,\d)? MB$/.test(bigBtn[0] || '') && bigBtn[1] === 'Volle Qualität laden' && bigBtn[2] === '' && bigBtn[3] === false, JSON.stringify(bigBtn));
    await page.shot(shots, '32-grosses-foto');
    const watchLoad = (sel) => page.eval(`window.__feedPct = []; window.__feedOrig = window.__feedOrig || onFeedTransfer; onFeedTransfer = (ev) => { window.__feedOrig(ev); const b = document.querySelector(${JSON.stringify(sel)}); if (b) window.__feedPct.push([b.classList.contains('loading'), b.querySelector('.feed-load-pct').textContent]); }; true`);
    await watchLoad(`${bigCell} > .feed-load`);
    await click(`${bigCell} > .feed-load`);
    check('Klick auf den Knopf: lädt (Kreis), öffnet weder das Vollbild noch den Beitrag', (await page.eval(`document.querySelector('${bigCell} > .feed-load')?.classList.contains('loading') ?? 'weg'`)) !== false && !(await has('.viewer')) && (await page.eval('FEED.stack.length')) === 0);
    await waitFor('volles Foto in der Karte', () => page.eval(`(() => { const t = document.querySelector('${bigCell} .feed-tile'); return t?.dataset.full === '1' && t.querySelector('img').naturalWidth === 300 && !document.querySelector('${bigCell} > .feed-load'); })()`), 40000);
    const photoPct = await page.eval('window.__feedPct');
    check('Während des Ladens steht der Fortschritt am Knopf; danach zeigt die Karte das volle Foto, der Knopf ist weg', photoPct.length > 0 && photoPct.every((x) => x[0] === true) && photoPct.some((x) => /^\d+ %$/.test(x[1])), JSON.stringify(photoPct.slice(0, 4)));
    await page.eval('renderSidebar(); true');
    await sleep(300);
    check('Nach einem Neuzeichnen steht das volle Foto gleich wieder da (kein Knopf)', await page.eval(`(() => { const t = document.querySelector('${bigCell} .feed-tile'); return t?.dataset.full === '1' && !document.querySelector('${bigCell} > .feed-load'); })()`));
    // Die volle Datei liegt am Handy noch nicht: Marke „HD“ als Knopf – ein Klick lässt das Handy sie laden (ohne Vollbild).
    feed.images.set('feed_hq2-0123456789ab.jpg', demoPng(80, 60, [120, 10, 200]));
    feed.addHqPhoto(LUCAS, 'hq2', 0, demoPng(400, 300, [120, 10, 200]), false);
    feed.arrive({ author: LUCAS, id: 'hq2', text: 'Noch nicht am Handy', images: [{ id: 'feed_hq2-0123456789ab.jpg', w: 800, h: 600 }] });
    const hq2 = `${card(LUCAS, 'hq2')} .feed-cell`;
    await waitFor('Marke „HD“', () => has(`${hq2} > .feed-load`), 8000);
    await click(`${hq2} > .feed-load`);
    await waitFor('Laden am Handy angestoßen', () => feed.photos.get(`${LUCAS}/hq2#0`).wanted === true, 5000);
    check('„HD“ anklicken: „download“ ans Handy, der Knopf zeigt das Laden, kein Vollbild', (await page.eval(`document.querySelector('${hq2} > .feed-load').classList.contains('loading')`)) === true && !(await has('.viewer')));
    feed.arrive({ author: LUCAS, id: 'between', text: 'Zwischendurch' });
    await waitFor('neu gezeichnet', () => has(card(LUCAS, 'between')), 6000);
    check('Die Anforderung übersteht das Neuzeichnen der Zeitleiste (der Knopf lädt weiter)', (await page.eval(`document.querySelector('${hq2} > .feed-load')?.classList.contains('loading')`)) === true);
    feed.photoArrived(LUCAS, 'hq2', 0);
    await waitFor('volle Datei in der Karte', () => page.eval(`(() => { const t = document.querySelector('${hq2} .feed-tile'); return t?.dataset.full === '1' && t.querySelector('img').naturalWidth === 400 && !document.querySelector('${hq2} > .feed-load'); })()`), 12000);
    check('Sobald das Handy die Datei hat (Ereignis „feed“), steht sie in der Karte', true);
    // Video über 20 MB: nicht von selbst – Knopf mit der Größe; ein Klick lädt es, danach läuft es in der Karte.
    const pad = Buffer.alloc(21 * MB);
    pad.writeUInt32BE(pad.length, 0);
    pad.write('free', 4, 'latin1');
    feed.videos.set(`${LUCAS}/bigv`, { bytes: Buffer.concat([fs.readFileSync(clip), pad]), mime: 'video/mp4', name: 'Feed_bigv.mp4' });
    feed.arrive({ author: LUCAS, id: 'bigv', text: 'Langes Video', video: { ms: 12000, w: 320, h: 240, thumb: null, ready: true } });
    const bigV = card(LUCAS, 'bigv');
    await waitFor('Knopf am Video', () => has(`${bigV} .feed-cell > .feed-load`), 8000);
    await sleep(800);
    const vBtn = await page.eval(`(() => { const c = document.querySelector('${bigV}'); const b = c.querySelector('.feed-cell > .feed-load'); return [b.querySelector('.feed-load-label').textContent, b.title, !!c.querySelector('video.feed-inline-video'), !!c.querySelector('.feed-video .feed-play')]; })()`);
    check('Video über 20 MB: läuft nicht von selbst – Vorschaubild mit Abspielknopf und ein Knopf mit der Größe', /^2\d(,\d)? MB$/.test(vBtn[0]) && vBtn[1] === 'Video laden und in der Karte abspielen' && vBtn[2] === false && vBtn[3] === true, JSON.stringify(vBtn));
    await page.shot(shots, '33-grosses-video');
    await watchLoad(`${bigV} .feed-cell > .feed-load`);
    await click(`${bigV} .feed-cell > .feed-load`);
    await waitFor('Video läuft in der Karte', () => page.eval(`(() => { const b = document.querySelector('${bigV} .feed-video'); const v = b?.querySelector('video.feed-inline-video'); return !!v && b.dataset.playing === '1' && !document.querySelector('${bigV} .feed-cell > .feed-load'); })()`), 90000);
    const videoPct = await page.eval('window.__feedPct');
    check('Auf Klick: lädt mit Fortschritt, danach läuft das Video stumm in der Karte, der Knopf ist weg', videoPct.length > 0 && videoPct.some((x) => /^\d+ %$/.test(x[1])) && !(await has('.viewer')), JSON.stringify(videoPct.slice(0, 4)));
    await page.eval('onFeedTransfer = window.__feedOrig; true');

    // Ältere Handy-App (Stufe 65): nichts davon – jede Umfrage eine Einfachauswahl, „vote“ mit option, kein Beenden, keine
    // Stimmen, kein Bearbeiten geplanter Beiträge.
    feed.handle({ action: 'schedule', text: 'Ohne Bearbeiten', at: Date.now() + 3600000 });
    feed.api = 65;
    await page.eval("S.app.phoneApi = 65; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(`${poll3} .feed-poll:not(.multi)`), 5000);
    check('Stufe 65: die Umfrage sieht wie eine Einfachauswahl aus („Umfrage“, Zahl der Stimmen)', (await text(`${poll3} .feed-poll-label`)) === 'Umfrage' && /^3 Stimmen/.test(await text(`${poll3} .feed-poll-foot`)), await text(`${poll3} .feed-poll-foot`));
    await click(`${poll3} .poll-opt[data-option="0"]`);
    await waitFor('Stimme wie bisher', () => last('vote')?.option === 0 && last('vote').options === undefined, 5000);
    check('Stufe 65: „vote“ mit option wie bisher', true);
    check('Stufe 65: an der eigenen Umfrage kein „Stimmen ansehen“ und kein „Umfrage beenden“, die Zahl ist kein Knopf', !/Stimmen ansehen|Umfrage beenden/.test(await menuOf(own66)) && !(await has(`${own66} .feed-poll-votes`)));
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    await click(`${composeBox} .feed-add-poll`);
    await waitFor('Felder', () => has(`${composeBox} .feed-poll-input`), 3000);
    check('Stufe 65: Umfrage im Dialog ohne „Mehrfachauswahl“', !(await has(`${composeBox} .feed-poll-multi`)));
    await escape();
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 3000);
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('Liste „Geplant“', () => has('#feed-list .feed-scheduled-row'), 6000);
    check('Stufe 65: Liste „Geplant“ ohne „Bearbeiten“', (await page.eval("[...document.querySelectorAll('#feed-list .feed-scheduled-row .feed-scheduled-actions button')].map((b) => b.textContent).join('+')")) === 'Löschen+Jetzt posten');
    feed.handle({ action: 'cancelScheduled', scheduled: feed.scheduled[0].id });
    feed.api = 66;
    await page.eval("S.app.phoneApi = 66; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(`${poll3} .feed-poll.multi`), 5000);

    // Ältere Handy-App (Stufe 64): nichts davon – die Umfrage steht als Text da, das Foto als Vorschau, kein Planen.
    feed.handle({ action: 'schedule', text: 'Nur am Handy zu sehen', at: Date.now() + 3600000 });
    await page.eval("S.app.phoneApi = 64; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'poll1')), 5000);
    check('Stufe 64: Beitrag mit Umfrage erscheint als Text, ohne Zeilen', !(await has('#feed-list .feed-poll')) && (await text(`${card(LUCAS, 'poll1')} .feed-text`)) === 'Grillen am Samstag?');
    await waitFor('Foto', () => has(`${card(LUCAS, 'hq1')} .feed-tile img`), 6000);
    check('Stufe 64: Foto bleibt die Vorschau aus „feedMedia“, kein Hinweis', (await page.eval(`(() => { const t = document.querySelector('${card(LUCAS, 'hq1')} .feed-tile'); return !t.dataset.full && !t.parentElement.querySelector('.feed-load') && t.querySelector('img').naturalWidth === 80; })()`)));
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(composeBox), 3000);
    check('Stufe 64: „Neuer Beitrag“ ohne Umfrage und ohne „Später posten“', !(await has(`${composeBox} .feed-add-poll`)) && !(await has(`${composeBox} .feed-later`)));
    await escape();
    await waitFor('Dialog zu', async () => !(await has('.overlay:not(.leaving)')), 3000);
    await click('.side-head .feed-settings-btn');
    await waitFor('Einstellungen', () => has('.settings-list.feed-settings .set-toggle'), 5000);
    check('Stufe 64: Feed-Einstellungen ohne „Fotos in hoher Qualität“', !(await has('.feed-settings .feed-pref-hqPhotos')) && (await page.eval("document.querySelectorAll('.feed-settings .set-toggle').length")) === 5);
    await escape();
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('eigener Feed', () => has('#feed-list.feed-profile .feed-hero'), 5000);
    await sleep(400);
    check('Stufe 64: keine Liste „Geplant“', !(await has('#feed-list .feed-scheduled')));
    feed.handle({ action: 'cancelScheduled', scheduled: feed.scheduled[0].id });
    await page.eval("S.app.phoneApi = 66; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(`${card(LUCAS, 'poll1')} .feed-poll`), 5000);

    // Ältere Handy-App (Stufe 63): nichts davon – Anfragen meldet der Computer nur, Teilen ohne Kommentar, Verwerfen fragt nach.
    feed.request(STEVEN);
    await page.eval("S.app.phoneApi = 63; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p1')), 5000);
    check('Stufe 63: kein Suchfeld, kein Zahnrad, keine Zahl an „Personen“', !(await has('#feed-search')) && !(await has('.feed-settings-btn')) && !(await has('.feed-requests-badge')));
    check('Stufe 63: kein Video in der Karte', !(await has('#feed-list .feed-inline-video')));
    check('Stufe 63: „ausblenden“ ja, „blockieren“ nein', /ausblenden$/.test(await menuOf(card(LUCAS, 'p1'))));
    await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p1')} .feed-action')][1].click()`);
    await waitFor('Rückfrage', () => page.eval("/mit deinen Followern teilen/.test(document.querySelector('.overlay:not(.leaving) .dialog h3')?.textContent || '')"), 3000);
    check('Stufe 63: Teilen ohne Kommentarfeld', !(await has('.overlay:not(.leaving) .feed-boost-comment-input')));
    await click('.overlay:not(.leaving) .dialog .buttons button:first-child');
    await page.eval("openFeedPage({ kind: 'people' }); FEED.peopleTab = 1; renderSidebar(); true");
    await waitFor('Personen', () => has('#feed-list.feed-people'), 5000);
    await sleep(400);
    check('Stufe 63: offene Anfrage steht nicht da (nur am Handy zu beantworten)', !(await has('.feed-request-row')));
    await page.eval(`openFeedTarget({ key: '${STEVEN}' }); true`);
    await waitFor('Feed des Kontos', () => has('#feed-list.feed-profile .feed-hero'), 5000);
    check('Stufe 63: die Benachrichtigung zur Anfrage öffnet wie bisher den Feed des Kontos', /Steven Burghardt/.test(await text('.feed-hero h2')));
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('eigener Feed', async () => /Anna/.test((await text('.feed-hero h2')) || ''), 5000);
    check('Stufe 63: kein „Folge mir“-Link', !(await has('.feed-link-btn')));
    const drafts = count('draft');
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'), 5000);
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has('.overlay:not(.leaving) .dialog.feed-compose'), 3000);
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-compose-text'); i.value = 'Entwurf'; i.dispatchEvent(new Event('input')); document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); return true; })()");
    await waitFor('Rückfrage', () => page.eval("[...document.querySelectorAll('.overlay:not(.leaving) .dialog h3')].some((x) => /verwerfen/i.test(x.textContent))"), 3000);
    check('Stufe 63: Escape mit Text fragt „Diesen Beitrag verwerfen?“ – kein Entwurf', count('draft') === drafts && feed.draft === '');
    await page.eval("[...document.querySelectorAll('.overlay:not(.leaving)')].at(-1).querySelector('.buttons button:last-child').click()");
    await waitFor('verworfen', async () => !(await has('.overlay:not(.leaving)')), 3000);
    await page.eval("S.app.phoneApi = 66; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has('#feed-list .feed-card'), 5000);

    // Ältere Handy-App (Stufe 62): ohne Bearbeiten, Erwähnungen, Zuschneiden, GIF und Hinweise – das Übrige wie bisher.
    await page.eval("S.app.phoneApi = 62; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(ME, 'p3')), 5000);
    check('Stufe 62: kein „Bearbeiten“ im Menü', !/Bearbeiten/.test(await menuOf(card(ME, 'p3'))));
    await giveFiles(page, [clip]);
    await page.eval(`(async () => { const [f] = TEST_FILES; openFeedCompose({ files: [f] }); return true; })()`);
    await waitFor('Video-Vorschau', () => has('.overlay:not(.leaving) .feed-drafts .feed-draft.video'), 5000);
    check('Stufe 62: Video ohne „Zuschneiden“', !(await has('.overlay:not(.leaving) .feed-draft-trim')));
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(gifBytes)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'tanz.gif', { type: 'image/gif' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('GIF als Foto', () => page.eval("document.querySelectorAll('.overlay:not(.leaving) .feed-drafts .feed-draft').length === 1 && !document.querySelector('.overlay:not(.leaving) .feed-drafts .feed-draft.video')"), 5000);
    check('Stufe 62: ein GIF zählt als Foto (weitere Fotos möglich)', !(await page.eval("document.querySelector('.overlay:not(.leaving) .feed-compose .feed-add-photo').disabled")));
    const mentionable = count('mentionable');
    await page.eval("(() => { const i = document.querySelector('.overlay:not(.leaving) .feed-compose-text'); i.focus(); i.value = '@Luc'; i.setSelectionRange(4, 4); i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    await sleep(500);
    check('Stufe 62: keine Vorschläge zu „@“', !(await has('#mention-suggest')) && count('mentionable') === mentionable);
    await page.eval("document.querySelector('.overlay.feed-compose-overlay:not(.leaving)').remove(); showSection('chats'); true");
    const quiet = notes().length;
    feed.notice({ kind: 'follow', key: LUCAS });
    await sleep(700);
    check('Stufe 62: ein Ereignis „feedNotice“ bleibt ohne Benachrichtigung', notes().length === quiet);
    await page.eval("S.app.phoneApi = 66; showSection('feed'); true");
    await waitFor('Zeitleiste', () => has('#feed-list .feed-card'), 5000);

    // Schmales Fenster (Handy im Browser): Der Feed füllt die Breite.
    await page.send('Emulation.setDeviceMetricsOverride', { width: 400, height: 800, deviceScaleFactor: 1, mobile: false });
    await page.eval("closeChat(); showSection('feed'); true");
    await waitFor('Zeitleiste schmal', () => has('#feed-list .feed-card'), 5000);
    const narrow = await page.eval("(() => { const c = document.querySelector('#feed-list .feed-card').getBoundingClientRect(); return [Math.round(c.width), document.documentElement.scrollWidth <= window.innerWidth]; })()");
    check('Schmal (400 px): Karten füllen die Breite, nichts ragt hinaus', narrow[0] > 330 && narrow[1] === true, narrow.join(' '));
    await page.shot(shots, '09-schmal');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });

    // Gelöschter Beitrag: Das Handy leert die Karte (leerer Titel) – „nicht mehr verfügbar“.
    const goneCard = await page.eval(`(() => { const el = feedShareEl({ id: 'x1', text: '${DemoFeed.SHARE_PREFIX}${LUCAS}/weg', link: { url: '${DemoFeed.SHARE_PREFIX}${LUCAS}/weg', title: '', description: null, hasImage: false } }, { author: '${LUCAS}', id: 'weg' }); return el.textContent; })()`);
    check('Gelöschter Beitrag im Chat: „Dieser Beitrag ist nicht mehr verfügbar“', /nicht mehr verfügbar/.test(goneCard) && !/Beitrag ansehen/.test(goneCard), goneCard);

    // Ältere Handy-App (Stufe 61): Leiste gesperrt, im Chat Link und Linkvorschau wie bisher.
    await page.eval("S.app.phoneApi = 61; showSection('chats'); refreshRail(); true");
    const old = await page.eval("(() => { const b = document.querySelector('.rail-btn[data-section=feed]'); return [b.disabled, b.title]; })()");
    check('Ältere Handy-App: „Feed“ gesperrt mit Hinweis', old[0] === true && /aktualisier/i.test(old[1]), old.join(' | '));
    await page.eval("openChat('aa11')");
    await waitFor('Chat', () => has('#messages .msg'), 5000);
    await page.eval('renderMessages(false); true');
    await waitFor('Linkkarte', () => has('#messages a.link-card'), 5000);
    check('Ältere Handy-App: geteilter Beitrag bleibt Link und Linkvorschau', !(await has('#messages .feed-share-card')) && (await page.eval("!feedFromChat(msgById('a1'))")));
    await page.eval('S.app.phoneApi = 66; refreshRail(); true');

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } catch (e) {
    if (page?.problems.length) console.error(page.problems.slice(0, 5).join('\n'));
    // Was die Oberfläche zuletzt gemeldet hat, hilft beim Suchen.
    const shown = await page?.eval("document.getElementById('toast')?.textContent || ''").catch(() => '');
    if (shown) console.error(`Letzte Meldung: ${shown}`);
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
