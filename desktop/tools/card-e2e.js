'use strict';

/**
 * Ende-zu-Ende-Test der Karten (Kontakte, Termine) am Computer ohne echtes Handy. Startet MeshUp unsichtbar – mit
 * MESHUP_OPEN_LOG und MESHUP_SAVE_DIR öffnet sich nichts und kein Dialog erscheint – und koppelt ein simuliertes Handy,
 * dessen Chat „Lucas Brandt“ Karten enthält, wie DesktopCards.kt sie schickt: eine Visitenkarte, drei Kontakte, ein
 * Termin in einer anderen Zeitzone, eine .vcf-Datei, eine Antwort mit Zitat und eine Karten-Nachricht von einem
 * älteren Handy (ohne „card“). Geprüft wird über das DevTools-Protokoll:
 *
 *  - Karten in der Blase: Name, Firma, erste Nummer, „+3 weitere“, gestapelte Fotos, Kalenderblatt, Zeitzonen-Hinweis,
 *  - Details mit allen Feldern,
 *  - „Kontakt speichern (.vcf)“ schreibt die Datei vom Handy (media mit card: true), „Zum Kalender (.ics)“ öffnet sie,
 *  - Menü (Rechtsklick) einer Karten-Nachricht mit „Öffnen“ und „Speichern unter …“ wie die Knöpfe, .vcf-Datei ohne
 *    doppelte Einträge, älteres Handy ohne,
 *  - .vcf-Datei als Karte über die gewohnten Datei-Wege (fileInfo/fileChunk),
 *  - Zitat „👤 …“, älteres Handy: der Text wie bisher,
 *  - hell und dunkel (Bildschirmfotos mit --shots).
 *
 *   node tools/card-e2e.js --dir <absoluter Datenordner> [--port 47555] [--debug-port 9413] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, DemoFiles } = require('./phone-sim');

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

  click(selector) {
    return this.eval(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (!el) throw new Error('nicht da: ${selector}'); el.click(); return true; })()`);
  }

  async escape() {
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await sleep(80);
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

/** Gültiges PNG mit 1 × 1 Pixel (als Kontaktfoto). */
const PIXEL = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==';

const VCARD = 'BEGIN:VCARD\r\nVERSION:3.0\r\nN:Musterfrau;Erika;;;\r\nFN:Erika Musterfrau\r\nORG:Muster GmbH\r\nTEL;TYPE=CELL:+49 170 1234567\r\nEND:VCARD\r\n';
const ICS = 'BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:t1@meshup\r\nDTSTART;TZID=America/New_York:20261006T080000\r\nDTEND;TZID=America/New_York:20261006T090000\r\nSUMMARY:Teamtreffen\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n';
const FILE_VCARD = 'BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Tim Datei\r\nTEL:+49 40 999\r\nEND:VCARD\r\n';

/** Karten, wie sie DesktopCards.kt im Feld „card“ schickt. */
function cards(now) {
  const start = Date.parse('2026-10-06T12:00:00Z');
  return {
    one: {
      type: 'contact',
      file: false,
      contacts: [
        {
          name: 'Erika Musterfrau',
          org: 'Muster GmbH',
          title: 'Chefin',
          phones: [{ value: '+49 170 1234567', label: 'Mobil' }, { value: '+49 30 123', label: 'Geschäftlich' }],
          emails: [{ value: 'erika@example.com', label: 'E-Mail' }],
          addresses: [{ value: 'Musterstr. 1, 10115 Berlin', lines: ['Musterstr. 1', '10115 Berlin'], label: 'Privat' }],
          urls: [],
          birthday: '1985-04-12',
          note: null,
          photo: PIXEL,
        },
      ],
    },
    three: {
      type: 'contact',
      file: false,
      contacts: ['Max Mustermann', 'Zoë Weiß', 'Tim Test'].map((name, i) => ({ name, org: null, title: null, phones: [{ value: `+49 151 00${i}`, label: 'Mobil' }], emails: [], addresses: [], urls: [], birthday: null, note: null, photo: i === 1 ? PIXEL : null })),
    },
    event: {
      type: 'event',
      file: false,
      event: {
        title: 'Teamtreffen',
        allDay: false,
        start,
        end: start + 3600000,
        startDate: null,
        endDate: null,
        zone: 'America/New_York',
        location: 'Büro, Raum 3',
        description: 'Agenda:\n1. Zahlen\n2. Ausblick',
        url: null,
        repeat: 'Wöchentlich am Mo.',
      },
    },
    holiday: { type: 'event', file: false, event: { title: 'Urlaub', allDay: true, start: now, end: now, startDate: '2026-12-24', endDate: '2026-12-27', zone: null, location: null, description: null, url: null, repeat: null } },
    file: { type: 'contact', file: true, contacts: [{ name: 'Tim Datei', org: null, title: null, phones: [{ value: '+49 40 999', label: 'Telefon' }], emails: [], addresses: [], urls: [], birthday: null, note: null, photo: null }] },
  };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-card-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47555));
  const debugPort = Number(arg('debug-port', 9413));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const saveDir = path.join(dir, 'saved');
  fs.rmSync(saveDir, { recursive: true, force: true });
  fs.mkdirSync(saveDir, { recursive: true });
  const openLog = path.join(dir, 'opened.jsonl');
  fs.rmSync(openLog, { force: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = {
    ...process.env,
    TZ: 'Europe/Berlin',
    MESHUP_HIDDEN: '1',
    MESHUP_NO_TRAY: '1',
    MESHUP_NO_UPDATE: '1',
    MESHUP_PRINT_PAIRING: '1',
    MESHUP_DATA_DIR: path.join(dir, 'data'),
    MESHUP_PORT: String(port),
    MESHUP_OPEN_LOG: openLog,
    MESHUP_SAVE_DIR: saveDir,
  };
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
  const files = new DemoFiles(() => {});
  try {
    const link = parsePairing(await pairing);
    const now = Date.now();
    const min = 60000;
    const c = cards(now);
    files.add('f1', { bytes: Buffer.from(FILE_VCARD), name: 'Tim Datei.vcf', mime: 'text/x-vcard', onPhone: true });
    const msg = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: 'a1'.repeat(32), kind: 0, text: '', time: now, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], canStar: true, forwardable: true, ...o });
    const messages = [
      msg('c1', { kind: 9, text: '👤 Erika Musterfrau\n📞 +49 170 1234567 (Mobil)', card: c.one, time: now - 30 * min }),
      msg('c3', { kind: 9, outgoing: true, sender: 'Du', text: '👤 Max Mustermann …', card: c.three, time: now - 25 * min }),
      msg('e1', { kind: 10, text: '📅 Teamtreffen\n🕒 Di., 6. Okt. 2026 · 08:00–09:00 (EDT)', card: c.event, time: now - 20 * min }),
      msg('e2', { kind: 10, outgoing: true, sender: 'Du', text: '📅 Urlaub', card: c.holiday, time: now - 15 * min }),
      msg('f1', { kind: 5, file: files.json('f1'), card: c.file, time: now - 10 * min }),
      msg('r1', { text: 'Danke für den Kontakt!', reply: { id: 'c1', kind: 9, text: '👤 Erika Musterfrau', sender: 'Lucas Brandt' }, time: now - 5 * min }),
      // Älteres Handy: Karten-Nachricht ohne „card“ – der Computer zeigt den Text.
      msg('o1', { kind: 9, text: '👤 Alter Kontakt\n📞 +49 89 1', time: now - 2 * min }),
    ];
    const demo = demoHandler();
    const rpcs = [];
    const handler = async (req) => {
      rpcs.push(req);
      const fromFiles = await files.handle(req);
      if (fromFiles !== undefined) return fromFiles;
      if ((req.t === 'open' || req.t === 'more') && req.chat === 'aa11') return { chat: 'aa11', messages: req.t === 'open' ? messages : [] };
      if (req.t === 'media' && req.card) {
        if (req.message === 'c1') return { mime: 'text/x-vcard', data: Buffer.from(VCARD).toString('base64'), name: 'Erika Musterfrau.vcf' };
        if (req.message === 'e1') return { mime: 'text/calendar', data: Buffer.from(ICS).toString('base64'), name: 'Teamtreffen.ics' };
        throw new Error('Nur auf dem Handy verfügbar');
      }
      return demo(req);
    };
    phone = await connectPhone({
      address: `127.0.0.1:${port}`,
      desktopKey: link.key,
      identity: KeyPair.generate(),
      secret: link.secret,
      name: 'Simuliertes Handy',
      handler,
      features: { calls: 1, api: 6, appVersion: '0.1.sim' },
    });
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 900, deviceScaleFactor: 1, mobile: false });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    // Geprüft werden Abläufe, nicht Bewegung: Animationen aus (wie „Animationen: Aus“ im Menü), damit Geschlossenes sofort
    // aus dem DOM ist. Die Übergänge selbst prüft motion-e2e.js.
    await page.eval('MeshMotion.setEnabled(false)');
    await page.eval("openChat('aa11')");
    await waitFor('Karten im Chat', () => page.eval("!!document.querySelector('.msg[data-id=\"c1\"] .contact-card')"));
    const text = (id, sel) => page.eval(`document.querySelector('.msg[data-id="${id}"] ${sel}')?.textContent ?? null`);

    // ------------------------------------------------------------ Visitenkarte
    check('Visitenkarte: Name', (await text('c1', '.card-title')) === 'Erika Musterfrau');
    check('… Firma und Funktion', (await text('c1', '.card-sub')) === 'Muster GmbH · Chefin', await text('c1', '.card-sub'));
    check('… erste Nummer', (await text('c1', '.card-line')) === '+49 170 1234567');
    check('… „+3 weitere“', await page.eval("[...document.querySelectorAll('.msg[data-id=\"c1\"] .card-sub')].some((e) => e.textContent === '+3 weitere')"));
    check('… Foto aus der vCard', await waitFor('Foto geladen', () => page.eval("document.querySelector('.msg[data-id=\"c1\"] .card-avatar img')?.naturalWidth > 0"), 3000));
    check('… Knöpfe „Kontakt speichern (.vcf)“ und „Details“', (await page.eval("[...document.querySelectorAll('.msg[data-id=\"c1\"] .card-actions button')].map((b) => b.textContent).join('|')")) === 'Kontakt speichern (.vcf)|Details');
    check('Drei Kontakte: „Max Mustermann und 2 weitere“, gestapelt', (await text('c3', '.card-title')) === 'Max Mustermann und 2 weitere' && (await page.eval("document.querySelectorAll('.msg[data-id=\"c3\"] .card-stack .avatar').length")) === 3);
    check('… „Alle ansehen“', (await text('c3', '.card-open')) === 'Alle ansehen');

    // ------------------------------------------------------------ Termin
    check('Termin: Kalenderblatt OKT 6', (await text('e1', '.cal-month')) === 'OKT' && (await text('e1', '.cal-day')) === '6', `${await text('e1', '.cal-month')} ${await text('e1', '.cal-day')}`);
    const when = await text('e1', '.card-line');
    check('… Zeit in der eigenen Zone (Berlin: 14:00–15:00)', /14:00–15:00/.test(when), when);
    const subs = await page.eval("[...document.querySelectorAll('.msg[data-id=\"e1\"] .card-sub')].map((e) => e.textContent)");
    check('… Hinweis auf die Zone des Termins', subs.includes('08:00–09:00 in New York'), JSON.stringify(subs));
    check('… Ort und Wiederholung', subs.includes('📍 Büro, Raum 3') && subs.includes('🔁 Wöchentlich am Mo.'));
    check('… Beschreibung gekürzt (zwei Zeilen)', (await page.eval("getComputedStyle(document.querySelector('.msg[data-id=\"e1\"] .card-desc')).webkitLineClamp")) === '2');
    const holiday = await text('e2', '.card-line');
    check('Ganztägig über mehrere Tage', /24\..*26\..*ganztägig/.test(holiday), holiday);
    await page.eval("document.querySelector('.msg[data-id=\"e1\"]').scrollIntoView({ block: 'center' })");
    await page.shot(shots, 'karten-chat');
    await page.shot(shots, 'karten-chat', true);

    // ------------------------------------------------------------ Speichern und öffnen
    await page.click('.msg[data-id="c1"] .card-save');
    const savedVcf = path.join(saveDir, 'Erika Musterfrau.vcf');
    await waitFor('vCard gespeichert', () => fs.existsSync(savedVcf), 5000);
    check('„Kontakt speichern (.vcf)“ holt die vCard vom Handy (media, card: true) und speichert sie', fs.readFileSync(savedVcf, 'utf8') === VCARD && rpcs.some((r) => r.t === 'media' && r.card && r.message === 'c1'));
    await page.click('.msg[data-id="e1"] .card-open');
    const opened = await waitFor('ICS geöffnet', () => fs.existsSync(openLog) && fs.readFileSync(openLog, 'utf8').trim().split('\n').map((l) => JSON.parse(l)).find((o) => o.file.endsWith('Teamtreffen.ics')), 5000);
    check('„Zum Kalender (.ics)“ öffnet die Datei mit der Standard-App', fs.readFileSync(opened.file, 'utf8') === ICS, opened.file);

    // ------------------------------------------------------------ Menü: Öffnen und Speichern wie an der Karte
    const menuOf = async (id) => {
      await page.eval(`(() => {
        closeFloating();
        const bubble = document.querySelector('.msg[data-id="${id}"] .bubble');
        const r = bubble.getBoundingClientRect();
        bubble.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: r.x + 20, clientY: r.y + 10 }));
      })()`);
      return page.eval("[...document.querySelectorAll('.menu.with-icons button')].map((b) => b.textContent)");
    };
    const eventMenu = await menuOf('e1');
    check('Menü einer Karten-Nachricht: „Öffnen“ und „Speichern unter …“', eventMenu.includes('Öffnen') && eventMenu.includes('Speichern unter …'), eventMenu.join(', '));
    await page.eval("[...document.querySelectorAll('.menu.with-icons button')].find((b) => b.textContent === 'Speichern unter …').click()");
    const savedIcs = path.join(saveDir, 'Teamtreffen.ics');
    await waitFor('ICS gespeichert', () => fs.existsSync(savedIcs), 5000).catch(() => false);
    check('… „Speichern unter …“ legt die .ics vom Handy ab', fs.existsSync(savedIcs) && fs.readFileSync(savedIcs, 'utf8') === ICS);
    const fileMenu = await menuOf('f1');
    check('.vcf-Datei: „Öffnen“ und „Speichern unter …“ je einmal', fileMenu.filter((x) => x === 'Öffnen').length === 1 && fileMenu.filter((x) => x === 'Speichern unter …').length === 1, fileMenu.join(', '));
    const oldMenu = await menuOf('o1');
    check('Älteres Handy (ohne „card“): ohne „Öffnen“ und „Speichern unter …“', !oldMenu.includes('Öffnen') && !oldMenu.includes('Speichern unter …'), oldMenu.join(', '));
    await page.eval('closeFloating()');

    // ------------------------------------------------------------ Details
    await page.click('.msg[data-id="c1"] .card-open');
    await waitFor('Details offen', () => page.eval("!!document.querySelector('.card-dialog')"));
    const fields = await page.eval("[...document.querySelectorAll('.card-dialog .card-field')].map((f) => f.querySelector('.card-field-value').textContent + ' | ' + (f.querySelector('.card-field-label')?.textContent ?? ''))");
    check('Details: alle Felder mit Art', JSON.stringify(fields) === JSON.stringify(['+49 170 1234567 | Mobil', '+49 30 123 | Geschäftlich', 'erika@example.com | E-Mail', 'Musterstr. 1\n10115 Berlin | Privat', '12. April 1985 | Geburtstag']), JSON.stringify(fields));
    await page.shot(shots, 'karten-kontakt-details');
    await page.shot(shots, 'karten-kontakt-details', true);
    await page.escape();
    await page.eval("document.querySelector('.card-dialog')?.closest('.overlay')?.remove()");
    await page.click('.msg[data-id="e1"] .card-head');
    await waitFor('Termin-Details offen', () => page.eval("!!document.querySelector('.card-dialog .cal-tile.big')"));
    check('Termin-Details: lange Zeit, Ort, Wiederholung, Beschreibung', await page.eval("(() => { const d = document.querySelector('.card-dialog'); return /Dienstag, 6\\. Oktober 2026 · 14:00–15:00/.test(d.textContent) && d.textContent.includes('Büro, Raum 3') && d.textContent.includes('Wöchentlich am Mo.') && d.querySelector('.card-detail-desc').textContent.startsWith('Agenda:'); })()"));
    await page.shot(shots, 'karten-termin-details');
    await page.shot(shots, 'karten-termin-details', true);
    await page.eval("document.querySelector('.card-dialog')?.closest('.overlay')?.remove()");

    // ------------------------------------------------------------ .vcf-Datei, Zitat, älteres Handy
    check('.vcf-Datei als Karte', (await text('f1', '.card-title')) === 'Tim Datei' && !(await page.eval("!!document.querySelector('.msg[data-id=\"f1\"] .attachment')")));
    await page.click('.msg[data-id="f1"] .card-save');
    const savedFile = path.join(saveDir, 'Tim Datei.vcf');
    await waitFor('Datei gespeichert', () => fs.existsSync(savedFile) && fs.statSync(savedFile).size === FILE_VCARD.length, 8000);
    check('… speichern über die Datei-Wege (fileInfo/fileChunk)', fs.readFileSync(savedFile, 'utf8') === FILE_VCARD && rpcs.some((r) => r.t === 'fileChunk' && r.message === 'f1'));
    const quote = await page.eval("document.querySelector('.msg[data-id=\"r1\"] .quote')?.textContent ?? ''");
    check('Zitat zeigt „👤 Erika Musterfrau“', quote.includes('👤 Erika Musterfrau'), quote);
    check('Älteres Handy (ohne „card“): der Text wie bisher', (await page.eval("document.querySelector('.msg[data-id=\"o1\"] .bubble .text')?.textContent ?? ''")).startsWith('👤 Alter Kontakt'));
    await page.eval("document.querySelector('.msg[data-id=\"o1\"]').scrollIntoView({ block: 'end' })");
    await page.shot(shots, 'karten-datei-zitat');

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } finally {
    files.stop();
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
