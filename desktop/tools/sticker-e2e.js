'use strict';

/**
 * Ende-zu-Ende-Test der Sticker (Stufe 35) ohne echtes Handy. Zwei Teile:
 *
 *  1. Am Computer: MeshUp unsichtbar, gekoppelt mit dem simulierten Handy (phone-sim.js, --stickers wie handler.addStickerDemo):
 *     Sticker im Chat ohne Blase (Foto-Sticker, großer, der erst aufs Handy muss – Standbild, dann das Medium, sobald die
 *     Nachricht mit ready wiederkommt –, Lottie), Uhrzeit als Pille, Zitat „😂 Sticker“, Menü ohne Foto-Punkte, Ansicht mit
 *     „Zu Favoriten“, Paket wählen, Reiter „Sticker“ in der Emoji-Auswahl (Abschnitte, Suche, Senden als Antwort), Editor
 *     (Bild, Freistellen mit beiden Modellen, Motiv antippen, Rand, „Weiter“ → WebP 512 × 512 ≤ 100 KiB, Speichern bzw.
 *     Senden über „upload“ und „stickerCreate“) – und ein älteres Handy (Stufe 34): Sticker als Foto wie bisher. „Motiv
 *     ausschneiden“ gibt es im Menü eines Fotos.
 *  2. Im Browser: der Web-Build hinter der strengen CSP (mit 'wasm-unsafe-eval'), ohne Kopplung – nachgeladene Teile, ONNX
 *     Runtime samt WASM und Modellen vom eigenen Server, Freistellen im Editor, Lottie; keine Verstöße gegen die CSP.
 *
 *   node tools/sticker-e2e.js [--shots <Ordner>] [--dir <Arbeitsordner>] [--keep] [--port 47941] [--debug-port 9941]
 *                             [--http-port 47942] [--web-debug-port 9942] [--only app|web]
 *
 * Arbeitsordner unter desktop/build-test/. Braucht npm ci (Electron, ONNX Runtime, lottie-web).
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler } = require('./phone-sim');
const { build } = require('./build-web');
const harness = require('./web-harness');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const flag = (name) => process.argv.includes(`--${name}`);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const { waitFor } = harness;

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

/** Seite der Oberfläche am Computer über das DevTools-Protokoll (wie gif-e2e.js). */
class Page {
  static async open(port, match) {
    const target = await waitFor('Seite', async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && match.test(t.url)), 30000, 250);
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    const page = new Page(ws);
    await page.send('Runtime.enable');
    return page;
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
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(r.data, 'base64'));
  }
}

/** Breite und Höhe einer WebP-Datei (VP8, VP8L, VP8X); null = keine WebP. */
function webpSize(b) {
  if (b.length < 30 || b.toString('latin1', 0, 4) !== 'RIFF' || b.toString('latin1', 8, 12) !== 'WEBP') return null;
  const chunk = b.toString('latin1', 12, 16);
  if (chunk === 'VP8X') return { w: 1 + b.readUIntLE(24, 3), h: 1 + b.readUIntLE(27, 3), alpha: !!(b[20] & 0x10) };
  if (chunk === 'VP8L') {
    const bits = b.readUInt32LE(21);
    return { w: 1 + (bits & 0x3fff), h: 1 + ((bits >> 14) & 0x3fff), alpha: !!((bits >> 28) & 1) };
  }
  if (chunk === 'VP8 ') return { w: b.readUInt16LE(26) & 0x3fff, h: b.readUInt16LE(28) & 0x3fff, alpha: false };
  return null;
}

/** In der Seite: Bild (rote Scheibe auf grauem Grund, 900 × 700) als PNG-Bytes – Eingabe für den Editor. */
const TEST_IMAGE = `(async () => {
  const c = document.createElement('canvas');
  c.width = 900;
  c.height = 700;
  const g = c.getContext('2d');
  g.fillStyle = '#8a8f94';
  g.fillRect(0, 0, 900, 700);
  g.fillStyle = '#dc2626';
  g.beginPath();
  g.arc(450, 350, 210, 0, Math.PI * 2);
  g.fill();
  const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
  return new Uint8Array(await blob.arrayBuffer());
})()`;

/** In der Seite: Deckkraft der Vorschau im Editor an Anteilen (x, y) – [Mitte, Ecke]. */
const EDITOR_ALPHA = `(() => {
  const c = document.querySelector('.se-canvas');
  if (!c || !c.width) return null;
  const g = c.getContext('2d');
  const at = (x, y) => g.getImageData(Math.floor(c.width * x), Math.floor(c.height * y), 1, 1).data[3];
  return { center: at(0.5, 0.5), corner: at(0.03, 0.03), w: c.width, h: c.height };
})()`;

/** Editor öffnen, das Testbild laden, warten, bis es da ist. */
async function openEditorWithImage(page) {
  await page.eval(`(async () => {
    await MeshLazy.load('stickerEditor');
    const bytes = await ${TEST_IMAGE};
    window.__ed = MeshStickerEditor.open({ bytes: async () => bytes });
    return true;
  })()`);
  return waitFor('Bild im Editor', () => page.eval(`window.__ed?.state().image`), 15000, 100);
}

const idle = (page, what, ms = 60000) => waitFor(what, () => page.eval(`(() => { const s = window.__ed?.state(); return s && !s.busy ? s : null; })()`), ms, 200);

// ------------------------------------------------------------------------------------------ 1. Am Computer

async function runApp({ dir, shots }) {
  const dataDir = path.join(dir, 'data');
  fs.rmSync(dataDir, { recursive: true, force: true });
  const port = Number(arg('port', 47941));
  const debugPort = Number(arg('debug-port', 9941));
  let phone = null;
  const requests = [];
  const handler = demoHandler(null, null, null, (m) => phone?.send(m));
  handler.stickerLoadMs = 1500;
  const ids = handler.addStickerDemo();
  const logged = async (req) => {
    requests.push(req);
    return handler(req);
  };

  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: dataDir, MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require(path.join(ROOT, 'node_modules', 'electron')), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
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
  try {
    const link = parsePairing(await pairing);
    phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity: KeyPair.generate(), secret: link.secret, name: 'Simuliertes Handy', handler: logged, features: { calls: 1, api: 35, appVersion: '0.1.sim' } });
    page = await Page.open(debugPort, /index\.html$/);
    await waitFor('Chatliste', () => page.eval(`S.chats.length > 0 && S.app?.phoneApi === 35`), 20000, 200);
    await page.eval(`openChat('aa11')`);
    await waitFor('Nachrichten', () => page.eval(`!!document.querySelector('#messages .msg[data-id="sk5"]')`), 10000);
    await appChecks(page, { shots, handler, requests, ids });
    check('Keine Fehler in der Oberfläche', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    check('Computer: Ablauf ohne Ausnahme', false, e.stack || e.message);
    if (page) console.log('Meldungen der Oberfläche:', page.problems.slice(0, 8));
  } finally {
    page?.ws.close();
    phone?.close?.();
    child.kill();
    await Promise.race([exited, sleep(5000)]);
  }
}

async function appChecks(page, { shots, handler, requests, ids }) {
  const asked = (t, f = () => true) => requests.filter((r) => r.t === t && f(r));

  // ---------------------------------------------------------------- Sticker im Chat
  const sk1 = await waitFor('Foto-Sticker geladen', () =>
    page.eval(`(() => {
      const row = document.querySelector('#messages .msg[data-id="sk1"]');
      const img = row?.querySelector('.sticker img');
      if (!img?.naturalWidth) return null;
      const box = row.querySelector('.sticker').getBoundingClientRect();
      return { bubble: !!row.querySelector('.bubble'), w: Math.round(box.width), h: Math.round(box.height), src: img.getAttribute('src'), alt: img.alt, pill: !!row.querySelector('.note-meta-row .emoji-meta'), below: !!row.querySelector('.meta-below .meta'), bg: getComputedStyle(row.querySelector('.sticker')).backgroundColor };
    })()`),
    15000,
  );
  // Wie in der App steht die Uhrzeit im Verlauf unter der Gruppe, nicht mehr als Pille am Sticker.
  check('Sticker ohne Blase, 160 px, durchsichtig, Uhrzeit darunter', !sk1.bubble && sk1.w === 160 && sk1.h === 160 && !sk1.pill && sk1.below && /rgba\(0, 0, 0, 0\)|transparent/.test(sk1.bg), JSON.stringify(sk1));
  check('Foto-Sticker: Medium über „media“ mit sticker, am Computer von der Platte (meshup-media:)', sk1.src.startsWith('meshup-media:') && asked('media', (r) => r.message === 'sk1' && r.sticker === true).length === 1, sk1.src);
  check('Ersatztext aus label des Netzes', sk1.alt === 'Lachender Smiley', sk1.alt);
  const own = await page.eval(`(() => { const row = document.querySelector('#messages .msg[data-id="sk2"]'); return { out: row.classList.contains('out'), tick: !!row.querySelector('.meta-below .meta .tick') }; })()`);
  check('Eigener Sticker rechts mit Haken', own.out && own.tick, JSON.stringify(own));

  // Großer Sticker, der erst aufs Handy muss: Standbild, Anfrage startet das Laden, danach das Medium.
  const sk3a = await page.eval(`(() => { const img = document.querySelector('#messages .msg[data-id="sk3"] .sticker img'); return { src: img?.getAttribute('src') || '' }; })()`);
  await waitFor('Handy lädt den großen Sticker', () => handler.stickerLoads.includes('sk3'), 10000);
  check('Nicht auf dem Handy: Standbild, das Handy lädt ihn', /^meshup-media:|^blob:/.test(sk3a.src) || asked('media', (r) => r.message === 'sk3' && r.thumb).length > 0, JSON.stringify(sk3a));
  const sk3 = await waitFor('großer Sticker nach ready', () =>
    page.eval(`(() => { const img = document.querySelector('#messages .msg[data-id="sk3"] .sticker img'); return img?.dataset.full && img.naturalWidth === 384 ? { w: img.naturalWidth } : null; })()`),
    15000,
  );
  check('… kommt die Nachricht mit ready wieder, steht das Medium da', sk3.w === 384);

  // Lottie: lottie-web zeichnet ein SVG über dem Standbild.
  const lottie = await waitFor('Lottie läuft', () =>
    page.eval(`(() => { const box = document.querySelector('#messages .msg[data-id="sk4"] .sticker'); const svg = box?.querySelector('.stk-lottie svg'); return svg ? { paths: svg.querySelectorAll('path').length, under: box.querySelector('img').classList.contains('under-lottie'), lottie: typeof lottie } : null; })()`),
    15000,
  );
  check('Lottie-Sticker: lottie-web (nachgeladen) zeichnet ihn', lottie.paths > 0 && lottie.under && lottie.lottie === 'object', JSON.stringify(lottie));
  await page.shot(shots, 'sticker-chat');

  // Zitat auf einen Sticker.
  const quote = await page.eval(`(() => { const q = document.querySelector('#messages .msg[data-id="sk5"] .quote'); return { text: q?.querySelector('.q-text')?.textContent, thumb: !!q?.querySelector('.q-thumb') }; })()`);
  check('Zitat: „😂 Sticker“ (ohne Vorschaubild – kein Foto)', quote.text === '😂 Sticker' && !quote.thumb, JSON.stringify(quote));

  // ---------------------------------------------------------------- Menü der Nachricht
  // Favoriten und Pakete kommen nachgeladen ins offene Menü (stickerpanel.js menuItems).
  await page.eval(`openMessageMenu(msgById('sk1'), document.querySelector('.msg[data-id="sk1"] .sticker')); true`);
  const menu = await waitFor('Menüpunkte der Sticker', () => page.eval(`(() => { const items = [...document.querySelectorAll('.menu button span')].map((s) => s.textContent); return items.includes('Zu Sticker-Paket hinzufügen') ? items : null; })()`), 5000);
  await page.eval(`closeFloating(); true`);
  const forbidden = ['Bild kopieren', 'Speichern unter …', 'Öffnen', 'Als Status posten', 'Bearbeiten', 'Kopieren'];
  check('Menü: Antworten, Reagieren, Weiterleiten, Favoriten, Paket, Löschen – keine Foto-Punkte', menu.includes('Zu Favoriten') && menu.includes('Zu Sticker-Paket hinzufügen') && menu.includes('Antworten') && menu.includes('Löschen') && !menu.some((x) => forbidden.includes(x)), menu.join(', '));
  const photoMenu = await page.eval(`(() => { const m = { ...msgById('sk1'), id: 'p-test', sticker: undefined }; openMessageMenu(m, document.body); const items = [...document.querySelectorAll('.menu button span')].map((s) => s.textContent); closeFloating(); return items; })()`);
  check('Foto: „Motiv ausschneiden“ im Menü', photoMenu.includes('Motiv ausschneiden'), photoMenu.join(', '));

  // ---------------------------------------------------------------- Ansicht und Favoriten
  await page.eval(`document.querySelector('.msg[data-id="sk1"] .sticker').click(); true`);
  const sheet = await waitFor('Ansicht', () => page.eval(`(() => { const d = document.querySelector('.stk-sheet'); const img = d?.querySelector('.stk-big img'); return img?.naturalWidth ? { pack: d.querySelector('.stk-pack')?.textContent, fav: d.querySelector('.buttons .primary').textContent } : null; })()`), 10000);
  check('Klick: Sticker groß mit Paket und Ersteller, „Zu Favoriten“', sheet.pack === 'TiereLucas Brandt' && sheet.fav === 'Zu Favoriten', JSON.stringify(sheet));
  await page.shot(shots, 'sticker-ansicht');
  await page.eval(`document.querySelector('.stk-sheet .buttons .primary').click(); true`);
  await waitFor('Favorit gesetzt', () => asked('stickerFav', (r) => r.message === 'sk1' && r.fav === true).length === 1, 5000);
  const favNow = await waitFor('Knopf umgestellt', () => page.eval(`document.querySelector('.stk-sheet .buttons .primary')?.textContent === 'Aus Favoriten entfernen'`), 5000);
  check('„Zu Favoriten“ → „stickerFav“ mit der Nachricht, danach „Aus Favoriten entfernen“', favNow && handler.stickerSets.favorites[0] === ids.laugh);
  await page.eval(`document.querySelector('.stk-sheet-overlay')?.remove(); true`);

  // Zu Sticker-Paket hinzufügen: neues Paket.
  await page.eval(`MeshStickerPanel.addToPack(msgById('sk2')); true`);
  await waitFor('Paket-Auswahl', () => page.eval(`document.querySelectorAll('.stk-pack-dialog .stk-pack-row').length === 2`), 10000);
  await page.eval(`(() => {
    const d = document.querySelector('.stk-pack-dialog');
    const neu = d.querySelector('input[value="new"]');
    neu.checked = true;
    neu.dispatchEvent(new Event('change'));
    d.querySelector('.stk-pack-name').value = 'Liebe';
    d.querySelector('.buttons .primary').click();
    return true;
  })()`);
  await waitFor('stickerToPack', () => asked('stickerToPack', (r) => r.message === 'sk2' && r.newPack === 'Liebe').length === 1, 5000);
  check('Paket: neues Paket „Liebe“ über „stickerToPack“', handler.stickerSets.packs.some((p) => p.name === 'Liebe' && p.ids.includes(ids.heart)));

  // ---------------------------------------------------------------- Reiter „Sticker“
  await page.eval(`startReply(msgById('sk5')); toggleEmojiPanel(document.getElementById('input')); true`);
  await waitFor('Emoji-Auswahl', () => page.eval(`!!document.querySelector('.emoji-panel .ep-kinds')`), 10000);
  await page.eval(`document.querySelector('.ep-kinds [data-kind="sticker"]').click(); true`);
  const sections = await waitFor('Sticker-Abschnitte', () =>
    page.eval(`(() => { const s = [...document.querySelectorAll('.stk-view .stk-section')]; const imgs = [...document.querySelectorAll('.stk-view .stk-cell img')].filter((i) => i.naturalWidth); return s.length >= 3 && imgs.length >= 3 ? { keys: s.map((x) => x.dataset.key), imgs: imgs.length } : null; })()`),
    15000,
  );
  check('Reiter „Sticker“: Zuletzt, Favoriten, Pakete – Bilder über „stickerMedia“', sections.keys[0] === 'recent' && sections.keys[1] === 'favorites' && sections.keys.includes('pack:pk1') && asked('stickerMedia', (r) => r.sticker === ids.dog).length === 1, JSON.stringify(sections));
  await page.shot(shots, 'sticker-auswahl');
  await page.eval(`(() => { const s = document.querySelector('.stk-search'); s.value = '🐶'; s.dispatchEvent(new Event('input')); return true; })()`);
  const hits = await page.eval(`[...document.querySelectorAll('.stk-view .stk-cell')].map((c) => c.dataset.id)`);
  check('Suche nach Emoji', hits.length === 1 && hits[0] === ids.dog, JSON.stringify(hits));
  await page.eval(`(() => { const s = document.querySelector('.stk-search'); s.value = 'Hund'; s.dispatchEvent(new Event('input')); return true; })()`);
  await sleep(300);
  const words = await page.eval(`[...document.querySelectorAll('.stk-view .stk-cell')].map((c) => c.dataset.id)`);
  check('Suche nach Wort (über die Emoji-Suche)', words.includes(ids.dog), JSON.stringify(words));
  await page.eval(`document.querySelector('.stk-view .stk-cell').click(); true`);
  await waitFor('stickerSend', () => asked('stickerSend').length === 1, 5000);
  const send = asked('stickerSend')[0];
  check('Klick sendet in den offenen Chat – als Antwort, wenn eine offen ist', send.chat === 'aa11' && send.sticker === ids.dog && send.replyTo === 'sk5', JSON.stringify(send));
  await waitFor('gesendeter Sticker im Chat', () => page.eval(`S.msgs.at(-1)?.sticker?.id === ${JSON.stringify(ids.dog)} && !S.replyTo`), 5000);
  const kept = await page.eval(`!!document.querySelector('.emoji-panel.stickers')`);
  check('… die Auswahl bleibt offen, die Antwort-Leiste ist weg', kept);
  await page.eval(`closeFloating(); true`);
  // Gemerkt: Beim nächsten Öffnen gleich der Reiter Sticker.
  await page.eval(`toggleEmojiPanel(document.getElementById('input')); true`);
  const remembered = await waitFor('Reiter gemerkt', () => page.eval(`!!document.querySelector('.emoji-panel.stickers .stk-view')`), 5000);
  check('Zuletzt offener Reiter bleibt gemerkt', remembered);
  await page.eval(`document.querySelector('.ep-kinds [data-kind="emoji"]').click(); closeFloating(); true`);

  // ---------------------------------------------------------------- Editor
  const img = await openEditorWithImage(page);
  check('Editor: Bild geladen (900 × 700)', img.w === 900 && img.h === 700, JSON.stringify(img));
  const t0 = Date.now();
  await page.eval(`window.__ed.cutout(); true`);
  await sleep(200);
  const cut = await idle(page, 'Freistellen');
  const ms = Date.now() - t0;
  const alpha = await page.eval(EDITOR_ALPHA);
  check('Freistellen (U²-Netp + MagicTouch, WASM am Computer): Scheibe deckend, Grund durchsichtig, Rand an', alpha.center > 240 && alpha.corner < 10 && cut.outline && cut.fresh, `${JSON.stringify(alpha)} in ${ms} ms`);
  await page.shot(shots, 'sticker-editor');
  // Motiv antippen: ersetzt (erster Klick nach dem Freistellen).
  await page.eval(`window.__ed.tap(0.5, 0.5); true`);
  await sleep(200);
  const tapped = await idle(page, 'Motiv antippen');
  const alpha2 = await page.eval(EDITOR_ALPHA);
  check('Motiv antippen (MagicTouch): Scheibe ausgeschnitten, weitere Klicks fügen hinzu', alpha2.center > 240 && alpha2.corner < 10 && !tapped.fresh, JSON.stringify({ alpha2, fresh: tapped.fresh }));
  // Weiter → fertiger Sticker.
  await page.eval(`document.querySelector('.se-next').click(); true`);
  const fin = await waitFor('Schritt 2', () => page.eval(`(() => { const s = window.__ed.state(); return s.step === 'finish' ? s : null; })()`), 15000);
  check('„Weiter“: WebP ≤ 100 KiB', fin.result.mime === 'image/webp' && fin.result.size <= 100 * 1024, JSON.stringify(fin.result));
  await page.shot(shots, 'sticker-fertig');
  const creates = handler.stickerCreates.length;
  await page.eval(`(() => { document.querySelector('.se-emoji').click(); const b = [...document.querySelectorAll('.se-foot .buttons button')]; b[1].click(); return true; })()`);
  await waitFor('stickerCreate', () => handler.stickerCreates.length === creates + 1, 15000);
  const created = handler.stickerCreates.at(-1);
  const bytes = handler.stickerStore.get(created.id).bytes;
  const size = webpSize(bytes);
  check('„Speichern“: hochgeladen, „stickerCreate“ in die Favoriten, 512 × 512 mit Durchsichtigkeit', created.fav && !created.send && created.emoji === '😀' && created.mime === 'image/webp' && size?.w === 512 && size?.h === 512 && size.alpha, JSON.stringify({ created, size }));
  check('Editor nach dem Speichern zu', await waitFor('Editor zu', () => page.eval(`!document.querySelector('.se-overlay')`), 5000).catch(() => false));
  // Noch einmal: gleich in den Chat senden, in ein neues Paket.
  await openEditorWithImage(page);
  await page.eval(`window.__ed.tap(0.5, 0.5); true`);
  await sleep(200);
  await idle(page, 'Motiv antippen (2)');
  await page.eval(`document.querySelector('.se-next').click(); true`);
  await waitFor('Schritt 2 (2)', () => page.eval(`window.__ed.state().step === 'finish'`), 15000);
  await page.eval(`(() => {
    const sel = document.querySelector('.se-target');
    sel.value = 'new';
    sel.dispatchEvent(new Event('change'));
    document.querySelector('.se-pack-name').value = 'Vom Computer';
    document.querySelector('.se-foot .buttons .primary').click();
    return true;
  })()`);
  await waitFor('stickerCreate mit send', () => handler.stickerCreates.length === creates + 2, 15000);
  const sent = handler.stickerCreates.at(-1);
  check('„Senden“: in ein neues Paket und gleich in den offenen Chat', sent.send === 'aa11' && sent.pack && handler.stickerSets.packs.some((p) => p.name === 'Vom Computer'), JSON.stringify(sent));
  await waitFor('neuer Sticker im Chat', () => page.eval(`S.msgs.at(-1)?.sticker?.id === ${JSON.stringify(sent.id)}`), 5000);

  // ---------------------------------------------------------------- Älteres Handy (Stufe 34)
  await page.eval(`S.app = { ...S.app, phoneApi: 34 }; renderConversation(); true`);
  const old = await waitFor('als Foto', () => page.eval(`(() => { const row = document.querySelector('#messages .msg[data-id="sk1"]'); return row && !row.querySelector('.sticker') ? { photo: !!row.querySelector('.bubble .image') } : null; })()`), 5000);
  check('Älteres Handy (Stufe 34): Sticker als Foto wie bisher, keine Reiter in der Emoji-Auswahl', old.photo && !(await page.eval(`canUse('stickers')`)), JSON.stringify(old));
  await page.eval(`S.app = { ...S.app, phoneApi: 35 }; renderConversation(); true`);
}

// ------------------------------------------------------------------------------------------ 2. Im Browser

async function runWeb({ dir, shots }) {
  const out = path.join(dir, 'web');
  await build({ out, relay: 'ws://127.0.0.1:1/ws', quiet: true });
  const httpPort = Number(arg('http-port', 47942));
  const cdpPort = Number(arg('web-debug-port', 9942));
  const { server } = await harness.serveSite(out, httpPort, 'ws://127.0.0.1:1/ws');
  const win = harness.startWindow({ url: `http://127.0.0.1:${httpPort}/web/`, dir: path.join(dir, 'web-data'), downloads: path.join(dir, 'web-downloads'), cdpPort, log: path.join(dir, 'web-window.log') });
  let page = null;
  try {
    page = await harness.Page.open(cdpPort);
    // Neu laden: Erst dann schreibt die Seite Verstöße gegen die CSP mit (window.__csp, web-harness.js).
    await page.reload();
    await waitFor('Seite geladen', () => page.eval(`typeof MeshLazy === 'object' && Array.isArray(window.__csp)`), 20000);
    check('Web: Editor, Auswahl und Bild der Sticker nicht im Start (app.js)', await page.eval(`typeof MeshStickerPanel === 'undefined' && typeof MeshStickerView === 'undefined' && typeof MeshStickerMask === 'undefined' && typeof ort === 'undefined'`));
    // Status-Editor (storyedit.js): ebenfalls erst bei Bedarf – lädt unter der strengen CSP und bringt beide Teile mit.
    check('Web: Status-Editor nicht im Start (app.js)', await page.eval(`typeof MeshStoryEditor === 'undefined' && typeof MeshStoryLayers === 'undefined' && !MeshLazy.ready('storyEditor')`));
    check(
      'Web: Status-Editor nachgeladen (Ebenen und Editor)',
      await page.eval(`MeshLazy.load('storyEditor').then(() => typeof MeshStoryEditor.attach === 'function' && typeof MeshStoryLayers === 'object' && MeshLazy.ready('storyEditor'))`),
    );
    const img = await openEditorWithImage(page);
    check('Web: Editor nachgeladen, Bild da', img.w === 900, JSON.stringify(img));
    const t0 = Date.now();
    await page.eval(`window.__ed.cutout(); true`);
    await sleep(200);
    const cut = await idle(page, 'Freistellen im Browser', 120000);
    const alpha = await page.eval(EDITOR_ALPHA);
    check('Web: Freistellen mit ONNX Runtime (WASM vom eigenen Server, ein Thread) unter der strengen CSP', alpha?.center > 240 && alpha.corner < 10 && cut.outline, `${JSON.stringify(alpha)} in ${Date.now() - t0} ms`);
    // Seite aus web-harness.js: Bildschirmfoto in eine Datei.
    if (shots) await page.shot(path.join(shots, 'web-sticker-editor.png'));
    await page.eval(`window.__ed.close(); true`);
    const lottieOk = await page.eval(`MeshLazy.file('vendor/lottie_light.min.js').then(() => typeof lottie.loadAnimation === 'function')`);
    check('Web: lottie-web nachgeladen', lottieOk);
    const csp = await page.eval(`window.__csp`);
    check('Web: keine Verstöße gegen die CSP', Array.isArray(csp) && csp.length === 0, JSON.stringify(csp));
    check('Web: keine Fehler in der Seite', page.problems.length === 0, page.problems.slice(0, 4).join(' | '));
  } catch (e) {
    check('Web: Ablauf ohne Ausnahme', false, e.stack || e.message);
    if (page) console.log('Meldungen der Seite:', page.problems.slice(0, 8));
  } finally {
    page?.close();
    win.quit();
    server.close();
    await sleep(1500);
  }
}

/** Übrig gebliebene Prozesse mit dem Arbeitsordner im Aufruf (Electron, Helfer) – nicht dieser selbst. */
function killLeftovers(dir) {
  let out = '';
  try {
    out = execFileSync('ps', ['-eo', 'pid=,args='], { encoding: 'utf8' });
  } catch {
    return 0;
  }
  let n = 0;
  for (const line of out.split('\n')) {
    const m = /^\s*(\d+)\s+(.*)$/.exec(line);
    if (!m || !m[2].includes(dir) || Number(m[1]) === process.pid || /sticker-e2e\.js/.test(m[2])) continue;
    try {
      process.kill(Number(m[1]), 'SIGKILL');
      n++;
    } catch {
      // schon weg
    }
  }
  return n;
}

async function main() {
  const dir = path.resolve(arg('dir', null) || path.join(ROOT, 'build-test', `sticker-e2e-${process.pid}`));
  fs.mkdirSync(dir, { recursive: true });
  const shots = arg('shots', null) ? path.resolve(arg('shots', null)) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  require('./vendor').ensureVendor({ quiet: true });
  const only = arg('only', null);
  try {
    if (only !== 'web') await runApp({ dir, shots });
    if (only !== 'app') await runWeb({ dir, shots });
  } finally {
    const left = killLeftovers(dir);
    if (left) console.log(`${left} übrig gebliebene Prozesse beendet`);
    if (!flag('keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} bestanden`);
  if (failed.length) process.exitCode = 1;
}

main();
