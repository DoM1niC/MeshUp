'use strict';
/**
 * Ende-zu-Ende-Test Postfach: echte App (Debug-Build im Emulator) ↔ lokaler Mesh-Node (--mailbox on) ↔ simuliertes Gerät „Ben“
 * (Node.js, Protokoll aus meshup_node/gateway/src/mesh). Steuert die App über GroupTestReceiver (adb broadcast, nur Debug-Builds).
 *
 *   adb -s emulator-5664 shell pm clear eu.threedns.meshup.debug     # frische App (Debug-APK installiert)
 *   SERIAL=emulator-5664 node tools/e2e-mailbox.js [gateway-Ordner aus meshup_node] [port]
 *
 * A: Ben legt bei der ausgeschalteten App ab, die App holt nach dem Start ab, zeigt die Nachricht und meldet den Zustellweg
 *    „Postfach“ samt Quittung. B: Ben hat ein Postfach und ist weg, die App legt binnen Sekunden dort ab (✓ statt Uhr), Ben holt ab
 *    und meldet den Weg mit Quittung zurück – ✓✓ nur darüber (direkt Nachgereichtes quittiert Ben nicht).
 */
const { execFileSync } = require('node:child_process');
const crypto = require('node:crypto');
const path = require('node:path');
const { startMeshNode } = require('../desktop/tools/mesh-node');

const GATEWAY = path.resolve(process.argv[2] || path.join(__dirname, '..', '..', 'meshup-node', 'gateway'));
const PORT = Number(process.argv[3] || 47596);
const ADB = process.env.ADB || 'adb';
const SERIAL = process.env.SERIAL || 'emulator-5664';
const PKG = 'eu.threedns.meshup.debug';
const NODE_FOR_APP = `10.0.2.2:${PORT}`;
/** Höchstens so lange darf eine Nachricht an ein nicht verbundenes Gerät die Uhr zeigen (langsamer Emulator eingerechnet). */
const MAX_CLOCK_MS = 6000;

const { KeyPair } = require(path.join(GATEWAY, 'src/noise'));
const { RelayClient } = require(path.join(GATEWAY, 'src/client'));
const { SimDevice } = require(path.join(GATEWAY, 'test/sim-device'));
const { FrameType } = require(path.join(GATEWAY, 'src/mesh/securelink'));
const envelope = require(path.join(GATEWAY, 'src/mesh/envelope'));
const payload = require(path.join(GATEWAY, 'src/mesh/payload'));
const cbor = require(path.join(GATEWAY, 'src/mesh/cbor'));

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
const hmac = (key, ...parts) => {
  const h = crypto.createHmac('sha256', key);
  for (const p of parts) h.update(p);
  return h.digest();
};
/** Ablage-Token zu einer Absender-Kennung (Mailbox.kt): HMAC-SHA256(Postfach-Schlüssel, Label ‖ Kennung), 16 Byte. */
const mailboxToken = (boxKey, label) => hmac(boxKey, Buffer.from('MeshUp-mailbox-token/1'), label).subarray(0, 16);

function adb(...args) {
  return execFileSync(ADB, ['-s', SERIAL, ...args], { encoding: 'utf8' });
}

function bc(cmd, extras = []) {
  adb('shell', 'am', 'broadcast', '-a', 'eu.threedns.meshup.DEBUG_GROUP', '-p', PKG, '-f', '0x20', '--es', 'cmd', cmd, ...extras);
}

function logcat(tags = 'MeshUpTest:I Mailbox:I RelayTransport:I Mesh:I *:S') {
  return adb('logcat', '-d', ...tags.split(' '));
}

async function until(what, fn, timeoutMs = 30000, every = 1000) {
  const end = Date.now() + timeoutMs;
  for (;;) {
    const r = await fn();
    if (r) return r;
    if (Date.now() > end) throw new Error(`${what}: Zeit abgelaufen`);
    await wait(every);
  }
}

/** Ben: liest Inhalte allgemein (auch Typen, die das Gateway-Schema nicht kennt: nodes, route). */
class Ben extends SimDevice {
  onEnvelope(link, bytes) {
    const env = envelope.Envelope.decode(bytes);
    if (env.tag.toString('hex') !== this.tag) return;
    const opened = envelope.open(this.keys, env);
    if (this.acking) link.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
    const id = env.id.toString('hex');
    if (this.received.has(id)) return;
    this.received.add(id);
    let p;
    // Roh lesen: Das Schema des Gateways kennt die Postfach-Felder im Profil nicht (es verwirft Unbekanntes).
    const raw = cbor.decode(opened.payload);
    p = { $type: raw[0], ...raw[1] };
    if (p.$type === 'profile') log(`Profil an Ben: mailboxes=${Array.isArray(p.mailboxes) ? p.mailboxes.length : 'fehlt'}`);
    const item = { payload: p, sender: opened.senderKey.toString('hex'), envelopeId: id };
    this.inbox.push(item);
    log(`Ben bekommt ${p.$type}${p.text ? ` „${p.text}“` : ''}`);
    this.emit('payload', item);
  }

  /** Inhalt als fertige CBOR-Bytes schicken (für Typen, die das Gateway-Schema nicht kennt). */
  sendRaw(to, bytes) {
    const { envelope: env } = envelope.seal(this.keys, Buffer.from(to, 'hex'), bytes, Date.now());
    const link = this.link;
    if (!link) throw new Error('Ben: keine Verbindung');
    this.pending.set(env.id.toString('hex'), env.encode());
    link.send(FrameType.ENVELOPE, env.encode());
    return env.id.toString('hex');
  }
}

function nodesPayload(nodes, version, hints) {
  const w = new cbor.Writer();
  w.startArray();
  w.text('nodes');
  w.startMap();
  w.text('nodes');
  w.startArray();
  nodes.forEach((n) => w.text(n));
  w.end();
  w.text('version');
  w.int(version);
  w.text('mailboxes');
  w.startArray();
  for (const h of hints) {
    w.startMap();
    w.text('node');
    w.text(h.node);
    w.text('id');
    w.bstr(h.id);
    w.text('label');
    w.bstr(h.label);
    w.text('token');
    w.bstr(h.token);
    w.end();
  }
  w.end();
  w.end();
  w.end();
  return w.result();
}

function routePayload(entries) {
  const w = new cbor.Writer();
  w.startArray();
  w.text('route');
  w.startMap();
  w.text('entries');
  w.startArray();
  for (const e of entries) {
    w.startMap();
    w.text('envelope');
    w.bstr(e.envelope);
    w.text('via');
    w.int(e.via);
    w.text('hops');
    w.int(e.hops);
    w.text('ack');
    w.bstr(e.ack);
    w.end();
  }
  w.end();
  w.end();
  w.end();
  return w.result();
}

function messages(conv) {
  adb('logcat', '-c');
  bc('dump', ['--es', 'chat', conv]);
  return execFileSync('sh', ['-c', `sleep 2; ${ADB} -s ${SERIAL} logcat -d -s MeshUpTest:I`], { encoding: 'utf8' })
    .split('\n')
    .filter((l) => l.includes(' msg '));
}

(async () => {
  const node = await startMeshNode({
    name: 'e2e', port: PORT, host: '0.0.0.0', env: { MESHUP_RELAY_DIRECTORY: 'off', MESHUP_RELAY_MAILBOX: 'on' }, log: (l) => console.log(`[node] ${l}`),
  });
  const { status } = node;
  let ben;
  try {
    log('Node läuft', (await status()).mailbox);

    // App einrichten: Name, nur der lokale Node.
    adb('logcat', '-c');
    bc('setup', ['--es', 'name', 'Anna']);
    bc('net', ['--ez', 'lan', 'false', '--ez', 'bluetooth', 'false', '--es', 'nodes', NODE_FOR_APP]);
    // Im Vordergrund läuft die Engine (ein Broadcast allein startet sie nicht).
    adb('shell', 'am', 'start', '-n', `${PKG}/eu.threedns.meshup.MainActivity`);
    const appKey = await until('Schlüssel der App', () => /key=([0-9a-f]{64})/.exec(logcat())?.[1], 30000);
    log('App', appKey.slice(0, 12));
    await until('Postfach der App eingerichtet', async () => (await status()).mailbox.boxes === 1, 60000, 2000);
    log('Postfach der App beim Node eingerichtet');

    // Ben: Kontakt der App, am Node, beobachtet die App.
    const benKeys = KeyPair.generate();
    ben = new Ben({ keys: benKeys, name: 'Ben' });
    const benKey = ben.key;
    await ben.connectRelay(PORT, [appKey]);
    bc('contact', ['--es', 'key', benKey, '--es', 'name', 'Ben']);
    // Vorstellung (Profil) bzw. Node-Hinweis mit Postfach-Hinweis für Ben.
    const hinted = await until(
      'Postfach-Hinweis an Ben',
      () => ben.inbox.find((i) => (i.payload.$type === 'profile' || i.payload.$type === 'nodes') && Array.isArray(i.payload.mailboxes) && i.payload.mailboxes.length),
      60000,
      1000,
    );
    const hint = hinted.payload.mailboxes[0];
    log(`Hinweis aus ${hinted.payload.$type}: node=${hint.node} id=${Buffer.from(hint.id).toString('hex').slice(0, 8)}…`);
    if (hint.node !== NODE_FOR_APP) throw new Error(`falscher Node im Hinweis: ${hint.node}`);

    // ---------- A: App als Empfänger – Ben legt ab, während die App aus ist.
    adb('shell', 'am', 'force-stop', PKG);
    await until('App vom Node getrennt', async () => (await status()).clients === 1, 30000);
    const text1 = `Postfach-Test-${Date.now() % 100000}`;
    const msgBytes = payload.encodePayload({ $type: 'msg', id: crypto.randomUUID(), sentAt: Date.now(), text: text1 });
    const { envelope: env1, ackSecret: ack1 } = envelope.seal(benKeys, Buffer.from(appKey, 'hex'), msgBytes, Date.now());
    const put = await ben.relay.request({ t: 'mbox-put', id: Buffer.from(hint.id).toString('hex'), label: Buffer.from(hint.label).toString('hex'), token: Buffer.from(hint.token).toString('hex'), env: env1.encode().toString('base64'), wake: true });
    log('Ablage bei der App:', put.status, 'Node weckt:', put.wake);
    if (put.status !== 'stored') throw new Error('nicht abgelegt');
    // App wieder starten: holt beim Verbinden ab.
    adb('logcat', '-c');
    adb('shell', 'am', 'start', '-n', `${PKG}/eu.threedns.meshup.MainActivity`);
    await until('Postfach geleert', async () => (await status()).mailbox.items === 0, 60000, 2000);
    const got = await until('Nachricht in der App', () => messages(benKey).find((l) => l.includes(text1)), 30000, 2000);
    log('App zeigt:', got.trim());
    const route = await until('Zustellweg mit Quittung an Ben', () => ben.inbox.find((i) => i.payload.$type === 'route'), 60000, 1000);
    const entry = route.payload.entries.find((e) => Buffer.from(e.envelope).equals(env1.id));
    log(`Zustellweg: via=${entry?.via} ack=${entry?.ack ? Buffer.from(entry.ack).equals(ack1) : 'fehlt'}`);
    if (!entry || entry.via !== 5 || !Buffer.from(entry.ack).equals(ack1)) throw new Error('Zustellweg ohne Postfach bzw. Quittung');
    log('App-Log:', logcat('Mailbox:I *:S').trim().split('\n').slice(-3).join(' | '));

    // ---------- B: App als Absender – Ben hat ein Postfach und ist weg.
    const master = crypto.randomBytes(32);
    const nodeKey = ben.relay.relayKey;
    const boxKey = hmac(master, Buffer.from('MeshUp-mailbox-key/1'), nodeKey);
    const boxId = hmac(master, Buffer.from('MeshUp-mailbox-id/1'), nodeKey).subarray(0, 16);
    const opened = await ben.relay.request({ t: 'mbox-open', id: boxId.toString('hex'), key: boxKey.toString('hex') });
    if (!opened.ok) throw new Error('Bens Postfach nicht eingerichtet');
    const label = hmac(master, Buffer.from('MeshUp-mailbox-label/1'), nodeKey, Buffer.from(appKey, 'hex')).subarray(0, 16);
    const nodesBytes = nodesPayload([NODE_FOR_APP], Date.now(), [{ node: NODE_FOR_APP, id: boxId, label, token: mailboxToken(boxKey, label) }]);
    await until('Tunnel zu Anna', () => ben.link, 30000, 500);
    const nodesId = ben.sendRaw(appKey, nodesBytes);
    await until('Anna quittiert den Hinweis', () => !ben.pending.has(nodesId), 20000, 500);
    log('Anna kennt Bens Postfach');
    ben.close();
    await until('Ben vom Node getrennt', async () => (await status()).clients === 1, 30000);
    const text2 = `An-Ben-${Date.now() % 100000}`;
    adb('logcat', '-c');
    bc('send', ['--es', 'chat', benKey, '--es', 'text', text2]);
    const sentAt = Date.now();
    await until('Anna legt bei Ben ab', async () => (await status()).mailbox.items >= 1, 150000, 100);
    const took = Date.now() - sentAt;
    log(`Bei Ben abgelegt nach ${took} ms`, (await status()).mailbox);
    // So lange steht die Uhr an der Nachricht (MailboxRules.CONTENT_DELAY_MS, dazu Versiegeln und der Weg zum Node).
    if (took > MAX_CLOCK_MS) throw new Error(`Uhr stand ${took} ms, höchstens ${MAX_CLOCK_MS}`);
    const sentLine = await until('✓ in der App', () => messages(benKey).find((l) => l.includes(text2) && /status=1\b/.test(l)), 30000, 2000);
    log('App zeigt:', sentLine.trim());

    // Ben kommt wieder, holt ab und meldet den Weg mit Quittung.
    const ben2 = new Ben({ keys: benKeys, name: 'Ben' });
    // Direkt Nachgereichtes nicht quittieren: ✓✓ darf nur über die Quittung im Zustellweg kommen.
    ben2.acking = false;
    ben = ben2;
    ben2.relay = await RelayClient.connect({ host: '127.0.0.1', port: PORT, identity: benKeys });
    const fetched = await ben2.relay.requestAll({ t: 'mbox-fetch' }, 'mbox-fetched');
    const items = fetched.filter((m) => m.t === 'mbox-item');
    log('Ben holt ab:', items.length, 'Umschläge');
    let ackSecret = null;
    let envId = null;
    let hops = 0;
    for (const it of items) {
      const env = envelope.Envelope.decode(Buffer.from(it.env, 'base64'));
      const o = envelope.open(benKeys, env);
      let p;
      try {
        p = payload.decodePayload(o.payload);
      } catch {
        const raw = cbor.decode(o.payload);
        p = { $type: raw[0], ...raw[1] };
      }
      log(`  ${p.$type}${p.text ? ` „${p.text}“` : ''}`);
      if (p.$type === 'msg' && p.text === text2) {
        ackSecret = o.ackSecret;
        envId = env.id;
        hops = env.hops;
      }
    }
    if (!ackSecret) throw new Error('Nachricht nicht im Postfach');
    await ben2.relay.request({ t: 'mbox-ack', ids: items.map((m) => m.id) });
    // Zustellweg an Anna (über einen Tunnel).
    ben2.relay.on('incoming', async (m) => ben2.attach(await ben2.relay.openData(m.token), false).catch(() => {}));
    ben2.relay.on('ready', async (m) => ben2.attach(await ben2.relay.openData(m.token), true).catch(() => {}));
    ben2.relay.send({ t: 'watch', keys: [appKey] });
    await until('Tunnel zu Anna', () => ben2.link, 30000, 500);
    ben2.sendRaw(appKey, routePayload([{ envelope: envId, via: 5, hops, ack: ackSecret }]));
    const delivered = await until('✓✓ in der App', () => messages(benKey).find((l) => l.includes(text2) && /status=[23]\b/.test(l)), 40000, 2000);
    log('App zeigt:', delivered.trim());
    log('ALLES GUT');
  } catch (e) {
    log('FEHLER', e.message);
    log(logcat('Mailbox:V RelayTransport:V Mesh:I MeshUpTest:I AndroidRuntime:E *:S').split('\n').slice(-60).join('\n'));
    process.exitCode = 1;
  } finally {
    ben?.close();
    await node.close();
  }
})();
