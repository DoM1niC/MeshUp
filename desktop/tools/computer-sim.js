'use strict';

/**
 * Simuliert die Computer-Seite (wie main.js und link.js, ohne Electron) für Tests mit einem echten Handy bzw. dem
 * Emulator: lauscht, koppelt das Handy über den Inhalt des QR-Codes und schickt ihm Medien – etwa ein großes Video,
 * während die App im Hintergrund ist (das Handy wandelt es dann um, siehe MediaPreparation in der App).
 *
 *   node tools/computer-sim.js --dir <absoluter Ordner> --chat <Name> --file <Video> [--file <weiteres> …]
 *        [--quality low|medium|high|original] [--port 47560] [--address 10.0.2.2:47560] [--go <Datei>]
 *
 * Der Kopplungs-Link steht danach in <dir>/pairing.txt (und auf stdout); auf dem Handy öffnen, z. B.
 *   adb shell am start -a android.intent.action.VIEW -d '<Link>' eu.threedns.meshup.debug
 * und dort „Verknüpfen“ antippen. Verbunden steht „connected“ in <dir>/state.txt. Gesendet wird, sobald die Datei
 * --go existiert (ohne --go gleich): hochladen in Stücken wie files.js, dann „sendMedia“ an den Chat --chat.
 * Fortschritt und Ergebnis (Ereignis „progress“) kommen mit Zeitstempel auf stdout; danach endet das Programm
 * (Rückgabewert 0 = gesendet, 1 = Fehler). Im Emulator ist der Rechner 10.0.2.2 – das ist die Vorgabe für --address.
 */
const fs = require('node:fs');
const path = require('node:path');
const { DesktopServer } = require('../src/main/link');
const { Store } = require('../src/main/store');
const files = require('../src/main/files');

const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const args = (name) => process.argv.flatMap((a, i) => (a === `--${name}` && process.argv[i + 1] ? [process.argv[i + 1]] : []));
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const started = Date.now();
const log = (...parts) => console.log(`[${((Date.now() - started) / 1000).toFixed(1).padStart(6)} s]`, ...parts);

const MIME = { '.mp4': 'video/mp4', '.mov': 'video/quicktime', '.webm': 'video/webm', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png' };

async function main() {
  const dir = arg('dir');
  const chatName = arg('chat');
  const sources = args('file');
  if (!dir || !path.isAbsolute(dir) || !chatName || sources.length === 0) {
    console.error('Aufruf: node tools/computer-sim.js --dir <absoluter Ordner> --chat <Name> --file <Datei> [--quality medium] [--go <Datei>]');
    process.exit(2);
  }
  const port = Number(arg('port', '47560'));
  const address = arg('address', `10.0.2.2:${port}`);
  const quality = arg('quality', 'medium');
  const go = arg('go');
  fs.mkdirSync(dir, { recursive: true });
  const state = (s) => fs.writeFileSync(path.join(dir, 'state.txt'), `${s}\n`);
  state('waiting');

  const store = new Store(dir);
  const server = new DesktopServer({ identity: store.identity(), store, name: 'Testrechner', port, extraAddresses: [address] });
  server.on('pairing', (p) => fs.writeFileSync(path.join(dir, 'pairing.txt'), `${p.uri}\n`));
  server.on('rejected', (e) => log('abgewiesen:', e.message));
  await server.start();
  log('Kopplungs-Link:', server.pairing().uri);

  const session = await new Promise((resolve) => server.once('session', resolve));
  log(`verbunden mit ${session.phoneName || 'dem Handy'} (Stufe ${session.api})`);
  state('connected');
  session.on('close', (e) => log('Verbindung getrennt', e?.message || ''));

  const { chats } = await session.request('chats');
  const chat = chats.find((c) => c.title === chatName);
  if (!chat) throw new Error(`Chat „${chatName}“ nicht gefunden – vorhanden: ${chats.map((c) => c.title).join(', ')}`);

  if (go) {
    log(`warte auf ${go} …`);
    while (!fs.existsSync(go)) await sleep(500);
  }

  const items = [];
  for (const file of sources) {
    const size = fs.statSync(file).size;
    let last = 0;
    log(`lade ${path.basename(file)} hoch (${(size / 1048576).toFixed(1)} MiB) …`);
    const r = await files.upload(session, { path: file, name: path.basename(file) }, (sent) => {
      if (sent - last >= 16 * 1048576 || sent === size) {
        last = sent;
        log(`  ${Math.round((sent / size) * 100)} %`);
      }
    });
    const mime = MIME[path.extname(file).toLowerCase()] || 'application/octet-stream';
    const as = mime.startsWith('video/') ? 'video' : mime.startsWith('image/') ? 'image' : 'file';
    items.push({ upload: r.upload, size: r.size, name: path.basename(file), mime, as, caption: null });
  }

  const finished = new Promise((resolve) => {
    let job = null;
    let lastLine = '';
    const pending = [];
    session.on('event', (m) => {
      if (m.e !== 'progress') return;
      if (job == null) {
        pending.push(m);
        return;
      }
      if (m.job !== job) return;
      if (m.done) {
        resolve(m.error || null);
        return;
      }
      const line = `${m.label} ${Math.round((m.progress || 0) * 100)} %`;
      if (line !== lastLine) log(line);
      lastLine = line;
    });
    session.request('sendMedia', { chat: chat.id, quality, replyTo: null, items }, 60000).then((r) => {
      job = r.job;
      log(`Auftrag ${job} angenommen – das Handy bereitet vor`);
      state('sending');
      for (const m of pending) session.emit('event', m);
    });
  });
  const error = await finished;
  log(error ? `fehlgeschlagen: ${error}` : 'gesendet');
  state(error ? `error ${error}` : 'done');
  server.stop();
  process.exit(error ? 1 : 0);
}

main().catch((e) => {
  log('Fehler:', e.message);
  process.exit(1);
});
