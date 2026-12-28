'use strict';

/**
 * Ende-zu-Ende-Test von MeshUp im Browser ohne Emulator: ein lokaler Mesh-Node mit WebSocket (mesh-node.js, eigener
 * Prozess), der Web-Build (tools/build-web.js) hinter einem kleinen HTTP-Server mit derselben strengen CSP wie auf
 * meshup.3xd.eu, ein unsichtbares Electron-Fenster, das ihn als gewöhnliche Webseite lädt (ohne Preload,
 * tools/web-e2e-window.js), und das simulierte Handy (phone-sim.js), das sich wie die App über den Node verbindet.
 *
 *   node tools/web-e2e.js [--dir <Datenordner>] [--http-port 47490] [--debug-port 9390] [--keep] [--shots <Ordner>]
 *
 * Geprüft: Kopplung per QR-Inhalt über den Node, Chatliste, Senden und Empfangen, Emoji-Auswahl und „:“-Vorschläge,
 * Sprachanruf (AudioWorklet aus dem Web-Build unter der CSP, Ton hin und als Echo zurück, Mikrofon von Chromium simuliert),
 * Bild, Datei und Sprachnachricht (Menü „Speichern unter …“, Ogg/Opus aus ffmpeg) herunterladen, eingefügte PNG senden
 * (eigene Blase zeigt das Bild – auch in „Original“, wo das Handy eine Datei mit Vorschaubild anlegt; der Sendedialog
 * öffnet jedes Mal mit der Vorauswahl aus dem Profil des Handys), „Bild kopieren“ im Vollbild bei einem Foto als Datei
 * (die Datei bzw. das Vorschaubild – die Zwischenablage ist in der Seite ersetzt), Zeit auf hellem Foto auf dunkler Pille
 * (Nachrichteninfo; im Verlauf darunter), Foto ohne Text randlos in der Blase, Zuschneiden vor dem Senden (1:1 → 48 × 48 hochgeladen), Benachrichtigung, Weckruf über den Node, Neuladen → Verbindung wieder da
 * (ohne Geheimnis), zweiter Tab („hier verwenden“), Abmelden (Handy erfährt es, alles gelöscht, neuer Schlüssel). Immer
 * im hellen Schema, auch wenn das System dunkel ist (Bildschirmfotos vergleichbar).
 */
const fs = require('node:fs');
const https = require('node:https');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const { KeyPair } = require('../src/shared/noise');
const { connectPhone, phoneAtRelay, parsePairing, demoHandler, DemoFiles, DemoCalls } = require('./phone-sim');
const { build } = require('./build-web');
const { Page, serveSite, startWindow, waitFor, sleep, png } = require('./web-harness');
const { startMeshNode } = require('./mesh-node');
const { watchFiles, openFiles } = require('./page-files');
const { startSocksProxy, listen, TLS_CERT, TLS_KEY } = require('./testproxy');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};

/** Helles Schema erzwingen – das System des Nutzers ist abends dunkel, die Bildschirmfotos sollen vergleichbar bleiben. */
const light = (p) => p.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

async function main() {
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'web-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  const httpPort = Number(arg('http-port', 47490));
  const debugPort = Number(arg('debug-port', 9390));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const downloads = path.join(dir, 'downloads');
  fs.rmSync(downloads, { recursive: true, force: true });
  fs.mkdirSync(downloads, { recursive: true });

  // Mesh-Node mit WebSocket. Weckrufe gehen an einen Push-Server hier: Der Node erreicht „tls.test“ über einen Proxy, der den
  // Namen kennt, und vertraut dessen Testzertifikat (SSL_CERT_FILE).
  const wakes = [];
  const push = https.createServer({ cert: TLS_CERT, key: TLS_KEY }, (req, res) => {
    wakes.push({ url: `https://${req.headers.host}${req.url}`, method: req.method, urgency: req.headers.urgency });
    req.resume();
    res.writeHead(201).end();
  });
  const pushHost = `tls.test:${await listen(push)}`;
  const socks = await startSocksProxy({ hosts: { 'tls.test': '127.0.0.1' } });
  const trusted = path.join(dir, 'push.pem');
  fs.writeFileSync(trusted, TLS_CERT);
  const node = await startMeshNode({
    name: 'e2e-node', ws: true, origins: [`http://127.0.0.1:${httpPort}`], wakeHosts: [pushHost], proxy: `socks5://127.0.0.1:${socks.port}`, env: { SSL_CERT_FILE: trusted },
  });
  const wsUrl = `ws://127.0.0.1:${node.wsPort}/ws`;

  const site = path.join(dir, 'site');
  const built = await build({ out: site, relay: 'wss://mesh-node1.3xd.eu/ws', minify: false });
  const { server, csp } = await serveSite(site, httpPort, wsUrl);
  check('Web-Build und Auslieferung mit strenger CSP', built.files.includes('app.js') && built.files.includes('sw.js'), csp);

  const pageUrl = `http://127.0.0.1:${httpPort}/web/?relay=${encodeURIComponent(wsUrl)}`;
  const electron = startWindow({ url: pageUrl, dir: path.join(dir, 'electron'), downloads, cdpPort: debugPort, log: path.join(dir, 'electron.log') });

  // Handy: Demo-Chats plus ein Chat mit Bild und Datei.
  const base = demoHandler();
  const { chats } = await base({ t: 'chats' });
  chats.unshift({ id: 'web1', title: 'Web-Test', group: false, peerKey: 'e5'.repeat(32), avatarId: null, lastText: 'Bild und Datei', lastKind: 0, lastOutgoing: false, lastStatus: 3, lastTime: Date.now(), unread: 0, muted: false, pinned: false, favorite: false, online: true, status: 'online', typing: false });
  const image = png(64, 48, (x, y) => [x * 4, y * 5, 200]);
  const fileBytes = crypto.randomBytes(2 * 1024 * 1024 + 12345);
  const files = new DemoFiles();
  files.add('f1', { bytes: fileBytes, name: 'Bericht.pdf', mime: 'application/pdf' });
  // Sprachnachricht wie vom Handy (Ogg/Opus, eine Sekunde Ton).
  const voiceFile = path.join(dir, 'stimme.ogg');
  execFileSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'sine=frequency=300:sample_rate=48000:duration=1', '-c:a', 'libopus', '-b:a', '16k', '-ac', '1', voiceFile]);
  const voiceBytes = fs.readFileSync(voiceFile);
  // Weißes Foto (Zeit und Häkchen müssen darauf lesbar sein) und ein Foto als Datei, das noch nicht auf dem Handy liegt
  // (Vollbild und „Bild kopieren“ nehmen dann das Vorschaubild).
  const white = png(64, 48, () => [255, 255, 255]);
  files.add('fo2', { bytes: png(64, 48, () => [200, 30, 30]), name: 'rot.png', mime: 'image/png', thumb: png(32, 24, () => [40, 160, 90]), w: 64, h: 48, onPhone: false });
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Web-Test', senderKey: 'e5'.repeat(32), kind: 0, text: '', time: Date.now() - 60000, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const webMessages = [
    msg('w1', { text: 'Hallo Browser!' }),
    msg('img1', { kind: 1, image: { w: 64, h: 48 } }),
    msg('f1', { kind: 5, file: files.json('f1') }),
    msg('v1', { kind: 3, text: null, voice: { ms: 1000, waveform: Buffer.alloc(64, 140).toString('base64'), played: true } }),
    msg('fo2', { kind: 5, file: files.json('fo2') }),
    msg('white1', { outgoing: true, sender: 'Du', kind: 1, image: { w: 64, h: 48 }, status: 3 }),
  ];
  const sent = [];
  // Fotos senden wie DesktopApi.sendItems: hochgeladene Stücke sammeln; „image“ in Standardqualität wird ein Foto,
  // „Original“ (und „file“) eine Datei mit Vorschaubild – das kleinere Vorschaubild ist hier ein eigenes PNG.
  const uploads = new Map();
  const sentMedia = [];
  const sentImages = new Map();
  const thumbFor = png(32, 24, () => [40, 160, 90]);
  const sendMediaLike = (req) => {
    sentMedia.push(req);
    for (const it of req.items) {
      const bytes = Buffer.concat(uploads.get(it.upload)?.parts || []);
      const id = `sm${sentMedia.length}-${req.items.indexOf(it)}`;
      if (it.as === 'image' && req.quality !== 'original') {
        sentImages.set(id, bytes);
        webMessages.push(msg(id, { outgoing: true, sender: 'Du', kind: 1, text: it.caption, image: { w: 64, h: 48 }, time: Date.now(), status: 2 }));
      } else {
        files.add(id, { bytes, name: it.name, mime: it.mime, thumb: thumbFor, w: 32, h: 24, own: true });
        webMessages.push(msg(id, { outgoing: true, sender: 'Du', kind: 5, text: it.caption, file: files.json(id), time: Date.now(), status: 2 }));
      }
    }
    setTimeout(() => {
      conn.send({ t: 'event', e: 'messages', chat: req.chat, messages: webMessages });
      conn.send({ t: 'event', e: 'progress', chat: req.chat, job: `job${sentMedia.length}`, done: true, error: null });
    }, 50);
    return { job: `job${sentMedia.length}` };
  };
  const calls = new DemoCalls(chats);
  // Vorauswahl der Qualität in den Einstellungen des Handys (Profil, DesktopProtocol.qualityName).
  let profileQuality = 'high';
  const handler = async (req) => {
    const r = await files.handle(req);
    if (r !== undefined) return r;
    if (req.t === 'profile') return { ...(await base(req)), mediaQuality: profileQuality };
    if (req.t === 'media' && req.message === 'white1') return { mime: 'image/png', data: white.toString('base64') };
    if (req.t === 'upload') {
      const u = uploads.get(req.upload) || { name: req.name, parts: [] };
      u.parts.push(Buffer.from(req.data || '', 'base64'));
      uploads.set(req.upload, u);
      return {};
    }
    if (req.t === 'sendMedia') return sendMediaLike(req);
    if (req.t === 'media' && sentImages.has(req.message)) return { mime: 'image/jpeg', data: sentImages.get(req.message).toString('base64') };
    if (req.t.startsWith('call')) return calls.handle(req);
    if (req.t === 'open' && req.chat === 'web1') return { chat: 'web1', messages: webMessages };
    if (req.t === 'media' && req.message === 'img1') return { mime: 'image/png', data: image.toString('base64') };
    if (req.t === 'media' && req.message === 'v1') return { mime: 'audio/ogg', data: voiceBytes.toString('base64') };
    if (req.t === 'send') {
      sent.push(req);
      webMessages.push(msg(`s${sent.length}`, { outgoing: true, sender: 'Du', text: req.text, time: Date.now(), status: 1 }));
    }
    return base(req);
  };
  const phoneKeys = KeyPair.generate();
  const features = { api: 9, calls: 1, appVersion: '0.1.web-e2e', push: `https://${pushHost}/upE2E?up=1` };
  let phone = null;
  let conn = null;

  /** Handy durch den Node mit dem Browser verbinden (wie DesktopBridge über RelayTransport). */
  const connect = async (desktopKey, secret) => {
    const socket = await phone.tunnel(desktopKey.toString('hex'));
    conn = await connectPhone({ socket, desktopKey, identity: phoneKeys, secret, name: 'Annas Handy', handler, features });
    calls.attach(conn);
    conn.send({ t: 'event', e: 'chats', chats });
    conn.send({ t: 'event', e: 'call', call: null });
    return conn;
  };

  let page = null;
  let second = null;
  try {
    page = await Page.open(debugPort);
    await light(page);
    await page.reload(); // erst jetzt greift der Ersatz für Benachrichtigungen
    const st = await waitFor('QR-Code', () => page.eval(`window.meshup.state().then((s) => s.paired === false && s.relay.state === 'online' && s)`), 20000);
    check('Helles Schema erzwungen (auch bei dunklem System)', await page.eval(`!matchMedia('(prefers-color-scheme: dark)').matches && matchMedia('(prefers-color-scheme: light)').matches`));
    check('Kopplungsseite mit QR-Code, Mesh-Node erreichbar', /^data:image\/svg\+xml/.test(st.pairing.qr) && (await page.eval(`document.querySelector('.qr img')?.src.startsWith('data:image/svg+xml')`)), `${st.name} · ${st.relay.label}`);
    const notes = await page.eval(`[...document.querySelectorAll('.pair-web .pair-note')].map((n) => n.textContent)`);
    check('Hinweise im Browser: Mesh-Node, aktuelle App, Herkunft des Codes', notes.length === 3 && notes[2].includes(`http://127.0.0.1:${httpPort}`), notes.join(' | ').slice(0, 160));
    await page.shot(shots && path.join(shots, 'web-1-kopplung.png'));
    const pairing = parsePairing(st.pairing.uri);
    check('QR-Inhalt: ohne Adressen, über den Node (r=1)', pairing.relay && pairing.addresses.length === 0 && /^Browser \(/.test(pairing.name), st.pairing.uri.replace(/s=[^&]+/, 's=…'));
    const firstKey = pairing.key.toString('hex');
    const identity = await page.eval(`new Promise((resolve) => { const r = indexedDB.open('meshup-web'); r.onsuccess = () => { const g = r.result.transaction('kv').objectStore('kv').get('identity'); g.onsuccess = () => resolve({ extractable: g.result?.extractable, cryptoKey: !!g.result?.cryptoKey, keyExtractable: g.result?.cryptoKey?.extractable ?? null }); }; })`);
    check('Schlüssel nicht exportierbar in IndexedDB (WebCrypto X25519)', identity.cryptoKey && identity.extractable === false && identity.keyExtractable === false, JSON.stringify(identity));

    // Kopplung: Das Handy ist am Node, fragt einen Tunnel an und koppelt mit dem Geheimnis aus dem QR-Code.
    phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: phoneKeys, watch: [firstKey] });
    await connect(pairing.key, pairing.secret);
    await waitFor('Hauptansicht', () => page.eval(`S.layout === 'main' && S.app.connected && document.querySelectorAll('#chat-list .chat-row').length >= ${chats.length}`), 15000);
    check('Kopplung über den Mesh-Node', true, `Handy ${(await page.eval('S.app.phone.name'))}`);
    const titles = await page.eval(`[...document.querySelectorAll('#chat-list .chat-row .title')].map((e) => e.textContent).join(' | ')`);
    check('Chatliste vom Handy', chats.every((c) => titles.includes(c.title)), titles.slice(0, 120));
    await page.shot(shots && path.join(shots, 'web-2-chatliste.png'));

    // Senden und Empfangen.
    await page.eval(`openChat('web1')`);
    await waitFor('Chat offen', () => page.eval(`S.open === 'web1' && S.msgs.length >= 3 && !!document.getElementById('input')`));
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = 'Hallo aus dem Browser 👋'; i.dispatchEvent(new Event('input', { bubbles: true })); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); })()`);
    await waitFor('Senden am Handy', () => sent.some((r) => r.chat === 'web1' && r.text === 'Hallo aus dem Browser 👋'));
    check('Senden: Text kommt am Handy an', true, JSON.stringify(sent.at(-1)));
    const incoming = msg('in1', { text: 'Antwort vom Handy 📱', time: Date.now() });
    webMessages.push(incoming);
    conn.send({ t: 'event', e: 'messages', chat: 'web1', messages: webMessages });
    await waitFor('Empfangene Nachricht', () => page.eval(`document.querySelector('#messages')?.textContent.includes('Antwort vom Handy 📱') || [...document.querySelectorAll('.msg')].some((m) => m.textContent.includes('Antwort vom Handy 📱'))`));
    check('Empfangen: Nachricht vom Handy erscheint', true);
    // Im Verlauf stehen Zeit und Häkchen wie in der App unter der Gruppe; auf dem Foto nur noch in der Nachrichteninfo
    // (MessagePreview) – dort weiß auf dunkler Pille, lesbar auch auf einem weißen Foto.
    const onWhite = await waitFor('weißes Foto geladen', () => page.eval(`(() => {
      const row = document.querySelector('.msg[data-id="white1"]');
      const img = row?.querySelector('.image img');
      if (!img?.naturalWidth) return null;
      const preview = document.body.appendChild(infoPreviewEl(msgById('white1')));
      const meta = preview.querySelector('.meta.on-image');
      const st = meta && getComputedStyle(meta);
      const out = meta ? { bg: st.backgroundColor, color: st.color, tick: getComputedStyle(meta.querySelector('.tick')).color, below: row.querySelector('.meta-below .meta')?.textContent || null, onImage: !!row.querySelector('.meta.on-image') } : null;
      preview.remove();
      return out;
    })()`), 10000).catch(() => null);
    check(
      'Zeit auf weißem Foto (Nachrichteninfo): weiß auf dunkler Pille (0,55), gelesen hellblau – im Verlauf unter der Blase',
      onWhite?.bg === 'rgba(0, 0, 0, 0.55)' && onWhite.color === 'rgb(255, 255, 255)' && onWhite.tick === 'rgb(128, 191, 255)' && !onWhite.onImage && /\d:\d\d/.test(onWhite.below || ''),
      JSON.stringify(onWhite),
    );
    // Foto ohne Text randlos wie in der App: Die Blase schneidet es in ihre Form (vorher 3 px Rand ringsum).
    const inset = await page.eval(`(() => {
      const row = document.querySelector('.msg[data-id="white1"]');
      const bubble = row.querySelector('.bubble');
      const b = bubble.getBoundingClientRect();
      const i = row.querySelector('.image').getBoundingClientRect();
      return { edges: [i.left - b.left, b.right - i.right, i.top - b.top, b.bottom - i.bottom].map((v) => Math.round(v * 10) / 10), edge: bubble.classList.contains('edge'), clip: getComputedStyle(bubble).overflow, radius: getComputedStyle(bubble).borderTopLeftRadius };
    })()`);
    check('Foto ohne Text: randlos in der Form der Blase', inset.edges.every((v) => v === 0) && inset.edge && inset.clip === 'hidden' && inset.radius === '20px', JSON.stringify(inset));
    await page.eval(`document.querySelector('.msg[data-id="white1"]')?.scrollIntoView({ block: 'center' })`);
    await page.shot(shots && path.join(shots, 'web-3-chat.png'));

    await watchFiles(page);
    // Bild aus der Zwischenablage einfügen (Strg+V): Sendedialog mit geladener Vorschau unter der CSP.
    const pasted = await page.eval(`(async () => {
      const c = document.createElement('canvas'); c.width = 64; c.height = 48;
      const g = c.getContext('2d'); g.fillStyle = '#e33'; g.fillRect(0, 0, 64, 48);
      const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
      const dt = new DataTransfer(); dt.items.add(new File([blob], 'image.png', { type: 'image/png' }));
      const i = document.getElementById('input'); i.focus();
      i.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      for (let n = 0; n < 40; n++) {
        const img = document.querySelector('.send-dialog img, .sd-preview img, .overlay img');
        if (img && img.complete && img.naturalWidth) return { ok: true, w: img.naturalWidth, src: img.src.slice(0, 5) };
        await new Promise((r) => setTimeout(r, 100));
      }
      const o = document.querySelector('.overlay');
      return { ok: false, overlay: o ? o.className + ' ' + o.textContent.slice(0, 80) : null, imgs: [...document.querySelectorAll('img')].slice(-3).map((x) => x.src.slice(0, 30) + ' ' + x.naturalWidth) };
    })()`);
    check('Bild aus der Zwischenablage: Vorschau im Sendedialog', pasted.ok, JSON.stringify(pasted));
    // Im offenen Sendedialog noch einmal Strg+V: weiteres Bild als zweiter Teil (wie „+“); Text landet in der Bildunterschrift.
    const pastedMore = await page.eval(`(async () => {
      const c = document.createElement('canvas'); c.width = 40; c.height = 40;
      const g = c.getContext('2d'); g.fillStyle = '#3a3'; g.fillRect(0, 0, 40, 40);
      const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
      const dt = new DataTransfer(); dt.items.add(new File([blob], 'image.png', { type: 'image/png' }));
      const cap = document.querySelector('.send-dialog .sd-caption'); cap.focus();
      cap.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      for (let n = 0; n < 40 && document.querySelectorAll('.send-dialog .sd-thumb').length < 2; n++) await new Promise((r) => setTimeout(r, 100));
      const thumbs = [...document.querySelectorAll('.send-dialog .sd-thumb')];
      const text = new DataTransfer(); text.setData('text/plain', 'Hallo');
      const notHandled = document.querySelector('.send-dialog .sd-caption').dispatchEvent(new ClipboardEvent('paste', { clipboardData: text, bubbles: true, cancelable: true }));
      return { thumbs: thumbs.length, second: thumbs[1]?.classList.contains('on') || false, textPasteFree: notHandled, after: document.querySelectorAll('.send-dialog .sd-thumb').length };
    })()`);
    check('Sendedialog: Strg+V hängt ein weiteres Bild an (2 Teile, das neue gewählt), Text bleibt Text', pastedMore.thumbs === 2 && pastedMore.second && pastedMore.textPasteFree && pastedMore.after === 2, JSON.stringify(pastedMore));
    await page.eval(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`);
    await waitFor('Sendedialog zu', () => page.eval(`!document.querySelector('.overlay:not(.leaving)')`), 3000);
    // Im Dateimanager kopierte Datei: nur file://-Adresse in der Zwischenablage – Hinweis statt still nichts.
    const fileCopy = await page.eval(`(async () => {
      const dt = new DataTransfer();
      dt.setData('text/uri-list', 'file:///home/test/Bilder/foto.png');
      dt.setData('text/plain', '/home/test/Bilder/foto.png');
      const i = document.getElementById('input'); i.focus(); const before = i.value;
      i.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      await new Promise((r) => setTimeout(r, 600));
      return { toast: document.getElementById('toast').textContent, unchanged: i.value === before, dialog: !!document.querySelector('.overlay:not(.leaving)') };
    })()`);
    check('Kopierte Datei aus dem Dateimanager: Hinweis, Pfad nicht eingefügt', /Browser/.test(fileCopy.toast) && fileCopy.unchanged && !fileCopy.dialog, JSON.stringify(fileCopy));

    // Eingefügte PNG senden – in „Original“ legt das Handy eine Datei mit Vorschaubild an, in „Mittel“ ein Foto. Die eigene
    // Blase zeigt beide Male das Bild (vorher bei „Original“ nur die Dateizeile „PNG image.png“), das Vollbild die Datei.
    const sendPasted = (quality) => page.eval(`(async () => {
      const c = document.createElement('canvas'); c.width = 64; c.height = 48;
      const g = c.getContext('2d'); g.fillStyle = '#36c'; g.fillRect(0, 0, 64, 48);
      const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
      const dt = new DataTransfer(); dt.items.add(new File([blob], 'image.png', { type: 'image/png' }));
      const i = document.getElementById('input'); i.focus();
      i.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      for (let n = 0; n < 40 && !document.querySelector('.send-dialog .sd-quality button'); n++) await new Promise((r) => setTimeout(r, 100));
      const buttons = [...document.querySelectorAll('.send-dialog .sd-quality button')];
      // Mit welcher Stufe der Dialog öffnet (Vorauswahl aus dem Profil des Handys).
      const initial = ['low', 'medium', 'high', 'original'][buttons.findIndex((b) => b.classList.contains('on'))] || null;
      ${quality ? `buttons[${['low', 'medium', 'high', 'original'].indexOf(quality)}].click();
      document.querySelector('.send-dialog .send').click();` : `document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));`}
      return { buttons: buttons.length, initial };
    })()`);
    const ownBubble = (id) => page.eval(`(() => {
      const row = document.querySelector('.msg[data-id="' + ${JSON.stringify(id)} + '"]');
      const img = row?.querySelector('.image img');
      return row ? { file: !!row.querySelector('.file-image'), attachment: !!row.querySelector('.attachment'), w: img?.naturalWidth || 0, size: row.querySelector('.file-image .video-meta')?.textContent || null } : null;
    })()`);
    const firstDialog = await sendPasted('original');
    check('Sendedialog nach Einfügen: vier Qualitäten', firstDialog.buttons === 4);
    check('Sendedialog öffnet mit der Vorauswahl aus den Einstellungen des Handys („Hoch“)', firstDialog.initial === 'high', JSON.stringify(firstDialog));
    await waitFor('sendMedia am Handy (Original)', () => sentMedia.length === 1, 10000);
    const originalSent = sentMedia[0];
    check(
      'Original: als Foto angehängt (as image), Qualität original, PNG hochgeladen',
      originalSent.quality === 'original' && originalSent.items[0].as === 'image' && originalSent.items[0].mime === 'image/png' && Buffer.concat(uploads.get(originalSent.items[0].upload).parts).subarray(1, 4).toString() === 'PNG',
      JSON.stringify(originalSent.items[0]),
    );
    const originalBubble = await waitFor('eigene Blase mit Bild (Original)', async () => {
      const b = await ownBubble('sm1-0');
      return b && b.w > 0 && b;
    }, 10000).catch(() => ownBubble('sm1-0'));
    check('Original gesendet: eigene Blase zeigt das Bild (Vorschaubild), keine Dateizeile', originalBubble?.file && !originalBubble.attachment && originalBubble.w === 32 && /B/.test(originalBubble.size || ''), JSON.stringify(originalBubble));
    await page.shot(shots && path.join(shots, 'web-3b-original-gesendet.png'));
    await page.eval(`document.querySelector('.msg[data-id="sm1-0"] .file-image')?.click()`);
    const viewer = await waitFor('Vollbild mit der Datei', () => page.eval(`(() => { const img = document.querySelector('.viewer .v-body img'); return img && img.naturalWidth === 64 && { w: img.naturalWidth, src: img.src.slice(0, 5), save: !!document.querySelector('.viewer .v-tools button') }; })()`), 10000).catch(() => null);
    check('Original: Vollbild lädt die Datei selbst (64 px statt 32 px Vorschau)', viewer?.src === 'blob:' && viewer.save, JSON.stringify(viewer));
    // „Bild kopieren“ im Vollbild: Die echte Zwischenablage bleibt unberührt – navigator.clipboard.write ist in der Seite
    // ersetzt und merkt sich, was ankam (Maße und Farbe in der Mitte).
    await page.eval(`(() => {
      window.__copied = [];
      navigator.clipboard.write = async (items) => {
        const blob = await items[0].getType('image/png');
        const bmp = await createImageBitmap(blob);
        const c = document.createElement('canvas'); c.width = bmp.width; c.height = bmp.height;
        const g = c.getContext('2d'); g.drawImage(bmp, 0, 0);
        const px = [...g.getImageData(bmp.width >> 1, bmp.height >> 1, 1, 1).data].slice(0, 3);
        window.__copied.push({ type: blob.type, w: bmp.width, h: bmp.height, px });
      };
      return true;
    })()`);
    const copyIn = async (id) => {
      const before = await page.eval('window.__copied.length');
      await page.eval(`[...document.querySelectorAll('.viewer .v-tools button')].find((b) => b.title === t('copy_image'))?.click()`);
      return waitFor('Bild kopiert', () => page.eval(`window.__copied.length > ${before} && { ...window.__copied.at(-1), toast: document.getElementById('toast').textContent, id: ${JSON.stringify(id)} }`), 5000).catch(() => null);
    };
    const copiedFull = viewer ? await copyIn('sm1-0') : null;
    check('Bild kopieren im Vollbild (Foto als Datei, geladen): die Datei selbst (64×48, blau)', copiedFull?.w === 64 && copiedFull.h === 48 && copiedFull.px[2] > 150 && copiedFull.px[0] < 100 && /kopiert|copied/.test(copiedFull.toast), JSON.stringify(copiedFull));
    if (viewer) {
      await page.eval(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`);
      await waitFor('Vollbild zu', () => page.eval(`!document.querySelector('.viewer')`), 3000);
    }
    // Foto als Datei, das noch nicht auf dem Handy liegt: Vollbild und Kopie nehmen das Vorschaubild (32×24, grün).
    await page.eval(`openViewer('fo2')`);
    await waitFor('Vollbild mit Vorschaubild', () => page.eval(`document.querySelector('.viewer .v-body img')?.naturalWidth === 32`), 10000).catch(() => null);
    const copiedThumb = await copyIn('fo2');
    check('Bild kopieren im Vollbild (Datei noch nicht da): das Vorschaubild (32×24, grün)', copiedThumb?.w === 32 && copiedThumb.h === 24 && copiedThumb.px[1] > 120 && copiedThumb.px[0] < 100, JSON.stringify(copiedThumb));
    await page.eval(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`);
    await waitFor('Vollbild zu', () => page.eval(`!document.querySelector('.viewer')`), 3000);
    const secondDialog = await sendPasted('medium');
    check('Nach „Original“: neuer Dialog wieder mit der Vorauswahl („Hoch“), nicht „Original“', secondDialog.initial === 'high', JSON.stringify(secondDialog));
    await waitFor('sendMedia am Handy (Mittel)', () => sentMedia.length === 2, 10000);
    const photoBubble = await waitFor('eigene Blase mit Foto', async () => {
      const b = await ownBubble('sm2-0');
      return b && b.w > 0 && b;
    }, 10000).catch(() => ownBubble('sm2-0'));
    check('Mittel gesendet: eigenes Foto in der Blase', sentMedia[1].quality === 'medium' && photoBubble && !photoBubble.file && !photoBubble.attachment && photoBubble.w === 64, JSON.stringify(photoBubble));
    // Vorauswahl am Handy geändert (Ereignis „profile“): der nächste Dialog nimmt sie; ohne Feld (älteres Handy) „Mittel“.
    profileQuality = 'low';
    conn.send({ t: 'event', e: 'profile', ...(await base({ t: 'profile' })), mediaQuality: 'low' });
    await waitFor('Profil am Computer', () => page.eval(`S.profile?.mediaQuality === 'low'`), 5000);
    const lowDialog = await sendPasted(null);
    await waitFor('Sendedialog zu', () => page.eval(`!document.querySelector('.send-dialog')`), 3000);
    conn.send({ t: 'event', e: 'profile', ...(await base({ t: 'profile' })) });
    await waitFor('Profil ohne Vorauswahl', () => page.eval(`!!S.profile && !('mediaQuality' in S.profile)`), 5000);
    const oldPhoneDialog = await sendPasted(null);
    await waitFor('Sendedialog zu', () => page.eval(`!document.querySelector('.send-dialog')`), 3000);
    check('Vorauswahl geändert → nächster Dialog „Niedrig“; älteres Handy ohne Feld → „Mittel“', lowDialog.initial === 'low' && oldPhoneDialog.initial === 'medium' && sentMedia.length === 2, JSON.stringify({ lowDialog, oldPhoneDialog }));

    // Zuschneiden vor dem Senden (sendview.js): 64 × 48 auf 1:1 → 48 × 48; hochgeladen wird das Ergebnis, nicht das Original.
    const cropped = await page.eval(`(async () => {
      const c = document.createElement('canvas'); c.width = 64; c.height = 48;
      const g = c.getContext('2d'); g.fillStyle = '#c63'; g.fillRect(0, 0, 64, 48);
      const blob = await new Promise((r) => c.toBlob(r, 'image/png'));
      const dt = new DataTransfer(); dt.items.add(new File([blob], 'image.png', { type: 'image/png' }));
      const i = document.getElementById('input'); i.focus();
      i.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      const wait = async (sel) => { for (let n = 0; n < 50 && !document.querySelector(sel); n++) await new Promise((r) => setTimeout(r, 100)); return document.querySelector(sel); };
      (await wait('.send-dialog .sd-tools .icon-btn')).click();
      await wait('.send-dialog .crop-box');
      [...document.querySelectorAll('.sd-ratios button')].find((b) => b.textContent === '1:1').click();
      document.querySelector('.send-dialog .sd-done').click();
      for (let n = 0; n < 50; n++) { const img = document.querySelector('.send-dialog .sd-stage img'); if (img?.complete && img.naturalWidth === 48) break; await new Promise((r) => setTimeout(r, 100)); }
      const img = document.querySelector('.send-dialog .sd-stage img');
      const out = { w: img?.naturalWidth, h: img?.naturalHeight, edited: !!document.querySelector('.send-dialog .sd-thumb.edited') };
      document.querySelector('.send-dialog .send').click();
      return out;
    })()`);
    check('Zuschneiden: 1:1 aus 64 × 48 → Vorschau 48 × 48, Teil als bearbeitet markiert', cropped.w === 48 && cropped.h === 48 && cropped.edited, JSON.stringify(cropped));
    await waitFor('sendMedia am Handy (zugeschnitten)', () => sentMedia.length === 3, 10000);
    const croppedUpload = Buffer.concat(uploads.get(sentMedia[2].items[0].upload)?.parts || []);
    check(
      '… hochgeladen wird das zugeschnittene PNG (48 × 48)',
      croppedUpload.subarray(1, 4).toString() === 'PNG' && croppedUpload.readUInt32BE(16) === 48 && croppedUpload.readUInt32BE(20) === 48 && sentMedia[2].items[0].mime === 'image/png',
      JSON.stringify({ size: croppedUpload.length, mime: sentMedia[2].items[0].mime }),
    );
    profileQuality = 'high';
    // Verworfen, gesendet, zugeschnitten: Keins der eingefügten Bilder bleibt im Speicher der Seite.
    await waitFor('Bilder freigegeben', async () => !(await openFiles(page)).length, 5000).catch(() => {});
    const held = await openFiles(page);
    check('Eingefügte Bilder nach dem Senden bzw. Verwerfen freigegeben', held.length === 0, held.join(', '));

    // Emoji-Auswahl und „:“-Vorschläge aus dem Web-Build (Daten in app.js, „Zuletzt verwendet“ im localStorage).
    const sentBeforeEmoji = sent.length;
    await page.eval(`document.querySelector('.compose-box .icon-btn').click()`);
    await waitFor('Emoji-Auswahl', () => page.eval(`!!document.querySelector('.emoji-panel .ep-cell')`), 3000);
    const emojiTabs = await page.eval(`document.querySelectorAll('.emoji-panel .ep-tab').length`);
    await page.eval(`(() => { document.querySelector('.ep-section[data-key="people"] .ep-cell').click(); closeFloating(); document.getElementById('input').focus(); })()`);
    await page.send('Input.insertText', { text: ' :bee' });
    const firstSuggestion = await waitFor('Vorschläge', () => page.eval(`document.querySelector('.emoji-suggest .es-item')?.textContent`), 3000);
    for (const type of ['rawKeyDown', 'keyUp']) await page.send('Input.dispatchKeyEvent', { type, key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, nativeVirtualKeyCode: 13 });
    await sleep(200);
    const emojiValue = await page.eval(`document.getElementById('input').value`);
    const emojiRecent = await page.eval(`localStorage.getItem('emojiRecent') || ''`);
    check(
      'Emoji-Auswahl und „:bee“ → Enter → 🐝 (ohne Senden)',
      emojiTabs >= 8 && firstSuggestion.startsWith('🐝:bee:') && emojiValue === '😀 🐝' && sent.length === sentBeforeEmoji && emojiRecent.includes('🐝'),
      JSON.stringify({ emojiTabs, firstSuggestion, emojiValue, sent: sent.length - sentBeforeEmoji }),
    );
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = ''; i.dispatchEvent(new Event('input', { bubbles: true })); })()`);

    // Sprachanruf wie am Computer: AudioWorklet (callcodec.js, callworklet.js aus dem Web-Build), Ton ans Handy, Echo zurück.
    const audioIn = [];
    conn.onMessage((m) => m.t === 'ca' && audioIn.push(m));
    await page.eval(`startCall(S.chats.find((c) => c.id === 'aa11'), false).then(() => true)`, 15000);
    await waitFor('Anruf verbunden', () => page.eval(`!!CALL.call && CALL.call.phase === 'connected' && MeshCallAudio.running`), 15000);
    const heard = await waitFor('Ton hin und zurück', async () => {
      if (audioIn.length < 50) return null;
      const last = await page.eval('MeshCallAudio.last');
      const peer = (last?.peers || []).find(([, , st]) => st?.received > 20);
      return peer ? { sent: audioIn.length, received: peer[2].received, played: peer[2].played, mic: await page.eval('MeshCallAudio.micOk') } : null;
    }, 15000);
    await page.shot(shots && path.join(shots, 'web-3b-anruf.png'));
    check('Sprachanruf im Browser: Ton ans Handy und als Echo zurück', heard.mic && heard.played > 0, JSON.stringify(heard));
    await page.eval('hangUp()');
    await waitFor('Anruf beendet', () => page.eval(`!CALL.call || CALL.call.phase === 'ended'`), 10000);
    await waitFor('Kein Anruf mehr', () => page.eval(`!CALL.call && !CALL.pending`), 10000);

    // Videoanruf: Kamera (simuliert) → VideoEncoder → Handy, Echo zurück → VideoDecoder.
    const videoIn = [];
    conn.onMessage((m) => m.t === 'cv' && videoIn.push(m));
    await page.eval(`startCall(S.chats.find((c) => c.id === 'aa11'), true).then(() => true)`, 15000);
    await waitFor('Videoanruf verbunden', () => page.eval(`!!CALL.call && CALL.call.phase === 'connected' && !!CALL.video`), 15000);
    const video = await waitFor('Bild hin und zurück', async () => {
      const st = await page.eval(`({ sent: CALL.video.sender.stats, rx: [...CALL.video.receivers.values()].map((r) => r.stats) })`);
      const rx = st.rx.find((r) => r.decoded > 5);
      return videoIn.length > 5 && rx ? { frames: videoIn.length, sent: st.sent.sent, size: st.sent.size, decoded: rx.decoded } : null;
    }, 20000);
    await page.shot(shots && path.join(shots, 'web-3c-videoanruf.png'));
    check('Videoanruf im Browser: Bild ans Handy und als Echo dekodiert', video.decoded > 5, JSON.stringify(video));
    await page.eval('hangUp()');
    await waitFor('Videoanruf beendet', () => page.eval(`!CALL.call || CALL.call.phase === 'ended'`), 10000);

    // Benachrichtigung: neue ungelesene Nachricht in einem anderen Chat.
    const lucas = chats.find((c) => c.id === 'aa11');
    const fromLucas = { ...lucas, unread: 1, lastText: 'Bist du da?', lastOutgoing: false, lastTime: Date.now() };
    const withLucas = (fields = {}) => chats.map((c) => (c.id === 'aa11' ? { ...fromLucas, ...fields } : c));
    conn.send({ t: 'event', e: 'chats', chats: withLucas() });
    const note = await waitFor('Benachrichtigung', () => page.eval(`window.__notes.find((n) => n.body === 'Bist du da?')`));
    check('Benachrichtigung (Notification API)', note.title === lucas.title, JSON.stringify(note));
    check('Je Chat eine: Tag des Chats, meldet sich beim Ersetzen wieder', note.tag === 'chat-aa11' && note.renotify === true, JSON.stringify(note));
    // Dasselbe Ereignis noch einmal: keine zweite Benachrichtigung. Dann am Handy gelesen: Sie verschwindet, der Zähler
    // im Tab-Titel zählt den Chat nicht mehr.
    const unreadNow = chats.filter((c) => !c.muted).reduce((n, c) => n + c.unread, 0);
    check('Zähler im Tab-Titel', (await page.eval('document.title')) === `(${unreadNow + 1}) MeshUp`, await page.eval('document.title'));
    conn.send({ t: 'event', e: 'chats', chats: withLucas() });
    await sleep(500);
    check('Doppeltes Ereignis: keine zweite Benachrichtigung', (await page.eval(`window.__notes.filter((n) => n.body === 'Bist du da?').length`)) === 1);
    conn.send({ t: 'event', e: 'chats', chats: withLucas({ unread: 0 }) });
    await waitFor('Benachrichtigung geschlossen', () => page.eval(`window.__closed.includes('chat-aa11')`));
    check('Am Handy gelesen: Benachrichtigung geschlossen, Zähler im Titel zurück', (await page.eval('document.title')) === (unreadNow ? `(${unreadNow}) MeshUp` : 'MeshUp'), await page.eval('document.title'));

    // Bild herunterladen: „Speichern unter …“ am Bild.
    await page.eval(`saveMessageFile(S.msgs.find((m) => m.id === 'img1'))`);
    const imgFile = await waitFor('Bild im Download-Ordner', () => fs.readdirSync(downloads).find((f) => /^MeshUp_.*\.jpg$/.test(f) && electron.output().includes(`DOWNLOAD completed ${f}`)), 10000);
    check('Bild herunterladen (Blob, Download)', fs.readFileSync(path.join(downloads, imgFile)).equals(image), `${imgFile}, ${image.length} Byte`);
    // Datei in Stücken (2 MiB) vom Handy und speichern.
    await page.eval(`saveMessageFile(S.msgs.find((m) => m.id === 'f1'))`);
    await waitFor('Datei im Download-Ordner', () => electron.output().includes('DOWNLOAD completed Bericht.pdf'), 20000);
    check('Datei in Stücken herunterladen', fs.readFileSync(path.join(downloads, 'Bericht.pdf')).equals(fileBytes), `${fileBytes.length} Byte, ${files.log.filter((l) => l.t === 'fileChunk').length} Stücke`);
    // Sprachnachricht: Rechtsklick → „Speichern unter …“ lädt das Ogg als Blob herunter, benannt wie in der App.
    const voiceMenu = await page.eval(`(() => {
      closeFloating();
      const bubble = document.querySelector('.msg[data-id="v1"] .bubble');
      const r = bubble.getBoundingClientRect();
      bubble.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: r.x + 20, clientY: r.y + 10 }));
      const item = [...document.querySelectorAll('.menu.with-icons button')].find((b) => b.textContent === 'Speichern unter …');
      if (item) item.click();
      return !!item;
    })()`);
    const voiceSaved = voiceMenu
      ? await waitFor('Sprachnachricht im Download-Ordner', () => fs.readdirSync(downloads).find((f) => /^MeshUp_Sprachnachricht_\d{8}_\d{6}\.ogg$/.test(f) && electron.output().includes(`DOWNLOAD completed ${f}`)), 10000).catch(() => null)
      : null;
    check('Sprachnachricht herunterladen (Menü „Speichern unter …“, Blob)', !!voiceSaved && fs.readFileSync(path.join(downloads, voiceSaved)).equals(voiceBytes), voiceSaved ? `${voiceSaved}, ${voiceBytes.length} Byte` : voiceMenu ? 'kein Download' : 'kein Menüeintrag');

    // Entwurf bleibt über das Neuladen (localStorage).
    await page.eval(`(() => { const i = document.getElementById('input'); i.value = 'Entwurf 📝'; i.dispatchEvent(new Event('input', { bubbles: true })); })()`);
    await page.eval(`openChat('aa11')`);
    await sleep(500);

    // Neuladen: Die Seite meldet sich wieder am Node an, das Handy sieht das und verbindet sich ohne Geheimnis.
    conn.close();
    await page.reload();
    await waitFor('Browser wieder am Node', () => phone.online.has(firstKey) || false, 20000);
    await waitFor('Kein Handy verbunden', () => page.eval(`window.meshup.state().then((s) => s.paired && s.relay.state === 'online')`), 15000);
    await connect(pairing.key, null);
    await waitFor('Wieder verbunden', () => page.eval(`S.layout === 'main' && S.app.connected`), 15000);
    const keyAfter = (await page.eval(`window.meshup.state().then((s) => s.pairing.uri)`)).match(/k=([^&]+)/)[1];
    check('Neuladen → Verbindung wieder da (gleicher Schlüssel, ohne Geheimnis)', Buffer.from(keyAfter, 'base64url').toString('hex') === firstKey);
    const draft = await page.eval(`(openChat('web1'), new Promise((r) => setTimeout(() => r(document.getElementById('input')?.value), 800)))`);
    check('Entwurf übersteht das Neuladen', draft === 'Entwurf 📝', JSON.stringify(draft));

    // Weckruf über den Node: Handy ganz weg (nicht am Node) → „Handy wecken“.
    conn.close();
    phone.close();
    await waitFor('Handy weg', () => page.eval(`window.meshup.state().then((s) => !s.connected && !s.relay.phoneOnline && s.canWake)`), 15000);
    await page.eval(`document.querySelector('.offline .link-btn')?.click()`);
    await waitFor('Weckruf am Push-Server', () => wakes.length > 0, 15000);
    check('Weckruf über den Mesh-Node (CSP erlaubt keinen direkten POST)', wakes[0].url === features.push && wakes[0].urgency === 'high', JSON.stringify(wakes[0]));
    await page.shot(shots && path.join(shots, 'web-4-weckruf.png'));
    phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: phoneKeys, watch: [firstKey] });
    await phone.waitOnline(firstKey);
    await connect(pairing.key, null);
    await waitFor('Wieder verbunden nach Weckruf', () => page.eval(`S.app.connected`), 15000);

    // Zweiter Tab: zeigt den Hinweis, „Hier verwenden“ übernimmt; der erste zeigt dann den Hinweis.
    electron.open();
    second = await Page.open(debugPort, { exclude: [page.id] });
    await light(second);
    const cover = await waitFor('Hinweis im zweiten Tab', () => second.eval(`document.querySelector('.web-cover h2')?.textContent`), 15000);
    check('Zweiter Tab: „in anderem Tab geöffnet“', /anderen Tab|another tab/.test(cover), cover);
    await second.shot(shots && path.join(shots, 'web-5-zweiter-tab.png'));
    await second.eval(`document.querySelector('.web-cover button').click()`);
    await waitFor('Erster Tab gibt ab', () => page.eval(`!!document.querySelector('.web-cover') && !S.app.connected || !!document.querySelector('.web-cover')`), 15000);
    await waitFor('Erste Verbindung zu', () => conn.closed.then(() => true), 10000);
    await waitFor('Zweiter Tab am Node', () => second.eval(`window.meshup.state().then((s) => s.relay.state === 'online')`), 15000);
    await phone.waitOnline(firstKey);
    await connect(pairing.key, null);
    await waitFor('Zweiter Tab verbunden', () => second.eval(`S.layout === 'main' && S.app.connected`), 15000);
    check('„Hier verwenden“: zweiter Tab übernimmt die Verbindung', await page.eval(`!!document.querySelector('.web-cover')`));

    // Abmelden im zweiten Tab: Das Handy erfährt es, alles gelöscht, neuer Schlüssel.
    await second.eval(`document.querySelector('.side-head .icon-btn:last-child').click()`);
    await second.eval(`[...document.querySelectorAll('.menu button')].find((b) => /Abmelden|Log out/.test(b.textContent)).click()`);
    const dialogText = await second.eval(`document.querySelector('.dialog p')?.textContent`);
    await second.shot(shots && path.join(shots, 'web-6-abmelden.png'));
    await second.eval(`window.__vorAbmelden = true; document.querySelector('.dialog .buttons .danger').click()`);
    await conn.closed;
    check('Abmelden: Handy bekommt {t: unlinked}', conn.unlinkedByComputer, dialogText?.slice(0, 80));
    const after = await waitFor('Neue Kopplungsseite', () => second.eval(`!window.__vorAbmelden && window.meshup?.state && window.meshup.state().then((s) => !s.paired && s.relay.state === 'online' && s.pairing.uri)`), 20000);
    const newKey = Buffer.from(after.match(/k=([^&]+)/)[1], 'base64url').toString('hex');
    const left = await second.eval(`({ storage: localStorage.length, keys: Object.keys(localStorage), drafts: localStorage.getItem('meshup.drafts') })`);
    check('Abmelden: neuer Schlüssel, nichts mehr gespeichert', newKey !== firstKey && !left.drafts, `localStorage ${left.storage} Einträge ${JSON.stringify(left.keys)} drafts=${String(left.drafts).slice(0, 80)} neu=${newKey !== firstKey}`);

    const problems = [...page.problems, ...second.problems].filter((p) => !/Verbindung abgelehnt|Service Worker/.test(p));
    check('Keine Fehler in der Seite', problems.length === 0, problems.slice(0, 3).join(' | '));
    const csp = [...(await page.eval('window.__csp')), ...(await second.eval('window.__csp'))];
    check('Keine Verstöße gegen die CSP', csp.length === 0, csp.slice(0, 3).join(' | '));
  } catch (e) {
    check('Ablauf', false, e.message);
    await page?.shot(path.join(dir, 'fehler.png')).catch(() => {});
  } finally {
    page?.close();
    second?.close();
    conn?.close();
    phone?.close();
    electron.quit();
    server.close();
    await node.close();
    socks.close();
    push.close();
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  if (!process.argv.includes('--keep') && !failed.length && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  process.exit(failed.length ? 1 : 0);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
