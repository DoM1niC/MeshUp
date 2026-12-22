'use strict';

/**
 * Bridge-Gateway (Plan „MeshUp-Bridges“ §5.1, §5.9, §10 P2): ein vollwertiger MeshUp-Teilnehmer mit eigenem Schlüssel B,
 * der den Bridge-Link der Bridge (meshup-bridge, Go, AGPL) in MeshUp-Umschläge an alle Geräte des Besitzerkontos A
 * übersetzt – und zurück.
 *
 *   meshup-bridge ──(Unix-Socket, CBOR, seq/ack)── Gateway ──(Noise X/XX, Payloads)── Geräte von A
 *
 *  - Für A ist die Bridge ein gewöhnlicher **Kontakt** (Plan §4.4): Hello, Profil, Umschläge mit Quittung. Zweitgeräte
 *    schicken ihr ihre signierte Geräteliste in der Absender-Hülle (mdd), das Hauptgerät als Payload bzw. Frame DEVICES.
 *  - **Zustellung**: jedes Ereignis an jedes wirksame Gerät von A (Fan-out mit Mehrgeräte-Hülle md, ohne Liste ein Umschlag
 *    an A), je Gerät in eine verschlüsselte Warteschlange (queue.js, 14 Tage) und sofort über eine bestehende Verbindung;
 *    schläft das Gerät, ein Weckruf an seine Push-Adresse (waker.js, höchstens alle 30 s, stille Einträge wecken nie).
 *    Bekam das Gerät einen Umschlag schon, quittierte ihn aber nicht, weckt das Gateway seinetwegen nur noch selten
 *    ([REWAKE_MS], dann gar nicht mehr) – sonst weckte ein Umschlag, den die App nicht verarbeiten kann, das Handy jede
 *    Minute, bis er nach 14 Tagen abläuft.
 *  - **Form je Gerät**: Geräte mit Hello.FEATURE_NETWORKS bekommen die Net*-Payloads (P3), alle anderen – nur im
 *    Kompatibilitätsmodus – Textnachrichten „[WA] Name: Text“ (compat.js, Übergang bis P3, Standard aus).
 *  - **Berechtigung**: Gebunden wird A beim ersten gültigen Kontakt mit dem Kopplungsgeheimnis (pairing.js). Danach nimmt
 *    das Gateway nur von A und den Geräten seiner gültig signierten Liste etwas an; Widerrufene werden abgewiesen.
 *  - **Bridge-Link** (bridgelink.js): alle dauerhaften Nachrichten werden erst in die Warteschlangen übernommen, dann
 *    bestätigt; der Spiegel der Chats, Ghosts und Logins (state.json) dient dem Schnappschuss für neue Geräte.
 *  - **Medien** (media.js, P5): kleine Bilder und Sprachnachrichten in der Nachricht, große als Datei-Angebot auf Abruf
 *    aus dem eigenen Speicher (FILE_*-Frames); Medien der Geräte lädt das Gateway wie ein Empfänger und reicht sie per
 *    media.put an die Bridge. Profil- und Gruppenbilder auf Anfrage (NetCommand „avatar“).
 *  - **Verlauf** (net.backfill): still, in Umschläge geteilt; der Fortschritt geht als NetSync an verbundene Geräte.
 *  - **Status** (P6): Status der Kontakte als Payload.Story im Status-Chat – still (Status wecken nicht, sie kommen beim
 *    nächsten Kontakt mit) und mit der Restlaufzeit des Status als Lebensdauer des Umschlags; eigene Status gehen als
 *    NetSend mit Payload.Story an die Bridge (Foto bzw. Video vorher hochgeladen wie bei Nachrichten). Text-Status tragen
 *    mit statuspreview.v1 (Bridge-Link 1.10) ihre Linkvorschau in beide Richtungen, das Bild wie bei Nachrichten.
 *  - **Online-Status** (Bridge-Link 1.4, presence.v1): Geräte melden mit Frame NET_WATCH, dass gerade jemand in einen
 *    Netz-Chat schaut (alle 30 s wiederholt); über alle Geräte zusammengefasst geht daraus net.cmd presence an die Bridge.
 *    Ihr net.presence geht als Frame NET_PRESENCE nur an verbundene Geräte – flüchtig wie das Tippen: weckt nie, nichts
 *    wird für schlafende Geräte aufgehoben.
 *  - **Mehrere Bridges** (bridges.js): je Bridge (je Netz, etwa WhatsApp und Snapchat) ein eigener BridgeLink mit eigenem
 *    Zustand; die Geräte sehen ein NetHello mit allen Netzen und einen gemeinsamen Spiegel. Anfragen gehen nach Chat,
 *    Login, Ghost bzw. Netz an die zuständige Bridge, nur mit den Features, die sie angekündigt hat. Fällt eine aus, laufen
 *    die anderen weiter; ihre Logins melden die Geräte nach BRIDGE_DOWN_MS als BRIDGE_UNREACHABLE, Fehler nennen ihr Netz.
 *  - **Anrufe in MeshUp** (Bridge-Link 1.15, call.v2; calls.js, calllink.js, docs/call-link.md): Die Bridge spricht selbst
 *    das Anrufprotokoll der App; das Gateway reicht CALL_SIGNAL und CALL_AUDIO zwischen den Geräten (Hello-Bit 64) und dem
 *    Call-Link der Bridge des Chats durch, weckt dringend, lehnt ohne Bridge selbst ab und hält Massenverkehr zu einem
 *    telefonierenden Gerät zurück (Umschläge gedrosselt, große und FILE_REQUEST bis zum Ende, seltener speichern).
 *  - **Mandanten** (Bridge-Link 1.18, tenant.v1; tenants.js): Für jedes weitere MeshUp-Konto hält der TenantManager eine
 *    eigene Instanz dieser Klasse (eigener Schlüssel B_i, eigener Datenordner) mit allen Bridges, die Mandanten können –
 *    zunächst schlafend (bridges.js: hello als Vorlage, kein Link). net-login-start für ein Netz einer schlafenden Bridge
 *    weckt sie (wakeBridge: Haken wake → tenant.create beim Besitzer-Link → Link zum Kindprozess). Sie bekommt o.tenant und
 *    o.hooks; ohne Haken und ohne schlafende Bridges ist alles wie bisher.
 */
const crypto = require('node:crypto');
const path = require('node:path');
const envelope = require('../mesh/envelope');
const payload = require('../mesh/payload');
const devicelist = require('../mesh/devicelist');
const { FrameType } = require('../mesh/securelink');
const { EnvelopeQueue } = require('./queue');
const { SendTrace } = require('./sendtrace');
const { Owner, FEATURE_DEVICE_LISTS, FEATURE_MULTI_DEVICE, FEATURE_DEVICE_SYNC, FEATURE_COMMUNITY_INVITES } = require('./owner');
const { Pairing, secretFromText, links } = require('./pairing');
const { BridgeLink, LinkError, FEATURES: LINK_FEATURES, LINK_ONLY } = require('./bridgelink');
const { NetCallSwitch } = require('./calls');
const { Bridges, bridgeConfigs, requiredFeature, chatFeature, requestTimeout } = require('./bridges');
const { Peers } = require('./peers');
const { Waker } = require('./waker');
const { dialViaProxy, proxyFetch, proxyUrl } = require('../proxy');
const { GatewayState, SeenStore, SentMediaStore, loadIdentity, ensureDir } = require('./store');
const translate = require('./translate');
const { Compat } = require('./compat');
const { MediaStore, offerOf, INLINE_MAX, THUMB_MAX } = require('./media');
const oggopus = require('./oggopus');
const { ByteQueue } = require('./bytequeue');
const fs = require('node:fs');

const VERSION = '0.1.0';
/** Was das Gateway im Hello und in Hüllen nennt: Gerätelisten, Absender-Hülle (mdd), Push-Adressen je Gerät. */
const FEATURES = FEATURE_DEVICE_LISTS | FEATURE_MULTI_DEVICE | FEATURE_DEVICE_SYNC;
const MAX_CLOCK_SKEW_MS = 24 * 3600 * 1000;
const MAX_TTL_MS = 31 * 24 * 3600 * 1000;
const LOGIN_TTL_MS = 10 * 60 * 1000;
const DIRECT_PUSH_LIMIT = 500;
const INVENTORY_LIMIT = 1000;
const SWEEP_MS = 60000;
const PRE_PAIRING_MS = 15 * 60 * 1000;
/** So weit zurück gehen beim Verbindungsaufbau die eigenen Quittungen noch einmal raus. */
const DONE_SYNC_MS = 24 * 3600 * 1000;
/** Netz-Ereignisse in einem Umschlag: lieber teilen als zu groß werden (Envelope.MAX_SIZE 768 KiB). */
const BACKFILL_BUDGET = 512 * 1024;
/**
 * Erneut wecken für Umschläge, die das Gerät schon bekam, aber nicht quittierte (ab der Übergabe bzw. dem letzten solchen
 * Weckruf): nach 1, 5, 15 und 60 Minuten, danach nicht mehr. Neues Weckendes weckt wie immer; eine Quittung des Geräts
 * fängt wieder von vorn an.
 */
const REWAKE_MS = [60 * 1000, 5 * 60 * 1000, 15 * 60 * 1000, 60 * 60 * 1000];
/** Kleine Medien holt das Gateway sofort (Inline); so lange wartet es darauf, sonst wird es ein Datei-Angebot. */
const INLINE_FETCH_MS = 25000;
/**
 * Inline-Abruf erneut nach no_such_event: Die Bridge schickt ein Ereignis, bevor bridgev2 die Nachricht speichert – ein sofortiger
 * Abruf über Direct Media scheitert dann mit „message not found“ (seit 2026-10-28 54-mal; das Bild kam als Datei-Angebot). So lange
 * nach dem 1., 2. Versuch.
 */
const INLINE_RETRY_MS = [400, 1200];
const THUMB_FETCH_MS = 10000;
/** Vorschaubilder im Verlauf (net.backfill): so viele gleichzeitig bei der Bridge holen. */
const BACKFILL_THUMBS = 4;
/**
 * Eigene Emoji der Netze (emoji.v1): ein Bild höchstens so groß, so viele verschiedene je Ereignis, so viele merkt sich das
 * Gateway (je Bridge und URI – Direct-Media-URIs sind je Emoji fest), ein misslungener Abruf gilt so lange.
 */
const EMOJI_IMAGE_MAX = 256 * 1024;
const EMOJI_PER_EVENT = 50;
const EMOJI_CACHE = 512;
const EMOJI_FAIL_TTL_MS = 10 * 60 * 1000;
/** Medium ohne Größe: so lange je Block bzw. insgesamt. */
const UNKNOWN_FETCH_IDLE_MS = 120000;
const UNKNOWN_FETCH_TOTAL_MS = 10 * 60 * 1000;
/** Probleme mit einem Medium (NetResult „file:<id>“) und der Fortschritt des Verlaufs sind nur kurz interessant. */
const SHORT_TTL_MS = 10 * 60 * 1000;
/** Fortschritt des Verlaufs: höchstens so oft an die Geräte; ohne neuen Verlauf so lange gilt er als fertig. */
const SYNC_EVERY_MS = 2000;
const SYNC_IDLE_MS = 20000;
/** Umschläge mit einem Status leben mindestens so lange (auch wenn er gleich abläuft – das Echo eines eigenen). */
const STORY_MIN_TTL_MS = 10 * 60 * 1000;
/** Ein Medium vom Gerät: so lange darf das Hochladen dauern, bevor die Sendung scheitert. */
const UPLOAD_DEADLINE_MS = 24 * 3600 * 1000;
/**
 * Teil eines Albums (album.v1): So lange wartet er höchstens auf frühere Teile desselben Albums, bevor er trotzdem an die
 * Bridge geht (sie hängt ihn auch dann an dasselbe Album, nur die Reihenfolge im Netz stimmt dann nicht mehr).
 */
const ALBUM_HOLD_MS = 5 * 60 * 1000;
/** Ursprüngliche Medien eigener Sendungen (für das Echo an die anderen Geräte) so lange aufheben. */
const SENT_MEDIA_TTL_MS = 3 * 24 * 3600 * 1000;
/** Ohne Größe vom Netz holt das Gateway ein Medium höchstens bis zu dieser Größe gleich ganz (sonst Beschreibung). */
const UNKNOWN_SIZE_MAX = 64 * 1024 * 1024;
/** So viele Umfragen merkt sich das Gateway (Options-IDs für Stimmen, P7). */
const MAX_POLLS = 5000;
/** So viele Anrufe merkt sich das Gateway, um älteren Apps je Anruf nur einen Hinweis zu schicken (call.v1). */
const MAX_CALLS_SEEN = 1000;
/** „Schaut hin“ (NET_WATCH) eines Geräts gilt so lange ohne Wiederholung (das Gerät wiederholt alle 30 s). */
const WATCH_TTL_MS = 75 * 1000;
/** So oft geht net.cmd presence für einen Chat erneut an die Bridge, solange jemand hinschaut. */
const WATCH_REFRESH_MS = 30 * 1000;
/** Den zuletzt gemeldeten Online-Status eines Kontakts so lange für ein Gerät, das den Chat neu öffnet. */
/**
 * Merkmale des Gateways selbst im NetHello (neben denen der Bridges): readmirror.v1 – „net-read“ mit mirrorOnly geht nur an
 * die anderen eigenen Geräte (gelesen ohne Lesebestätigungen, Mehrgeräte).
 */
const GATEWAY_FEATURES = ['readmirror.v1'];
const PRESENCE_CACHE_MS = 10 * 60 * 1000;
const MAX_PRESENCE_CACHE = 2000;
/** Gründe der Haken (o.hooks.accountAllowed) als Text für die App – sie zeigt bei unbekanntem Fehlercode die Meldung. */
const REFUSALS = {
  taken: 'Dieses MeshUp-Konto hat an diesem Bridge-Server schon eine Anbindung – je Konto geht nur eine.',
};
/** Geweckte Bridge (Mandanten): so lange höchstens auf die Verbindung zum Kindprozess warten, dann scheitert der Login-Start. */
const WAKE_CONNECT_MS = 30 * 1000;
/**
 * Mehrere Bridges: Ist eine so lange weg, während andere laufen, bekommen die Geräte ihre Logins als BRIDGE_UNREACHABLE
 * (die App zeigt „unterbrochen“) – NetHello.connected bleibt ja wahr. Mit nur einer Bridge sagt das NetHello.connected.
 */
const BRIDGE_DOWN_MS = 30 * 1000;
/** Zustand (state.json, hot.json): so verzögert speichern – während ein Gerät telefoniert seltener (synchrones Schreiben stockt die Schleife). */
const SAVE_MS = 200;
const CALL_SAVE_MS = 2000;
/** Bestätigungen an die Bridge (davor links.json): gebündelt alle 50 ms, während eines Anrufs alle 2 s. */
const ACK_MS = 50;
const CALL_ACK_MS = 2000;
/** Diese Netze bekommen Sprachnachrichten als sauberes Ogg Opus (oggopus.js): WhatsApp auf dem iPhone spielt sonst nicht ab. */
const OGG_REMUX_NETWORKS = new Set(['whatsapp']);
/** Bei diesen Netzen ist jedes Ogg-Audio eine Sprachnachricht (WhatsApp schickt sie als audio/ogg, PTT). */
const OGG_VOICE_NETWORKS = new Set(['whatsapp']);

const newId = () => crypto.randomUUID();

/** Größer lädt das Gateway eine Sprachnachricht nicht zum Umpacken in den Speicher (sie geht dann unverändert). */
const VOICE_REMUX_MAX = 32 * 1024 * 1024;
/**
 * Gruppenbild aus NetCommand „group_info“ (community.v1): höchstens so groß (Bytes nach Base64). Als Base64 im JSON der
 * args (+⅓) passt es so noch in einen Umschlag (768 KiB, mesh/envelope.js).
 */
const GROUP_AVATAR_MAX = 512 * 1024;
/** media.put: so große Stücke je media.chunk (jedes wartet auf die Antwort der Bridge). */
const PUT_CHUNK = 256 * 1024;

/**
 * Hochgeladene Sprachnachricht (Quelle aus media.receiveOffer) als sauberes Ogg Opus (oggopus.js); was zu groß ist, bleibt
 * die Quelle (unverändert).
 */
async function voiceSource(source) {
  if (source.size > VOICE_REMUX_MAX) return source;
  const parts = [];
  for await (const c of source.chunks()) parts.push(c);
  return oggopus.remux(Buffer.concat(parts));
}

/**
 * Was putMedia schickt, als {size, pieces()}: Bytes, eine Datei (Pfad) oder eine Quelle {size, chunks()} (fertiger Upload
 * vom Gerät, media.receiveOffer) – immer in Stücken zu PUT_CHUNK, gelesen erst, wenn das vorige Stück bei der Bridge ist.
 */
function putSource(source) {
  if (Buffer.isBuffer(source) || source instanceof Uint8Array) {
    const bytes = Buffer.from(source.buffer, source.byteOffset, source.byteLength);
    return {
      size: bytes.length,
      async *pieces() {
        for (let off = 0; off < bytes.length; off += PUT_CHUNK) yield Buffer.from(bytes.subarray(off, off + PUT_CHUNK));
      },
    };
  }
  if (typeof source === 'string') {
    const size = fs.statSync(source).size;
    return {
      size,
      async *pieces() {
        const fh = await fs.promises.open(source, 'r');
        try {
          for (let off = 0; off < size; off += PUT_CHUNK) {
            const data = Buffer.alloc(Math.min(PUT_CHUNK, size - off));
            const { bytesRead } = await fh.read(data, 0, data.length, off);
            if (bytesRead !== data.length) throw Object.assign(new Error('Datei kürzer als erwartet'), { code: 'internal' });
            yield data;
          }
        } finally {
          await fh.close();
        }
      },
    };
  }
  return {
    size: source.size,
    async *pieces() {
      const q = new ByteQueue();
      for await (const c of source.chunks()) {
        q.push(c);
        while (q.length >= PUT_CHUNK) yield q.take(PUT_CHUNK);
      }
      if (q.length) yield q.take(q.length);
    },
  };
}

/** Höchstens so viele Bytes Payloads je net-batch – gut unter der Umschlaggrenze (mesh/envelope.js MAX_SIZE 768 KiB). */
const BATCH_BYTES = 480 * 1024;

/** Kodierte Payloads der Reihe nach in Bündel bis [limit] Bytes (samt 4 Byte Länge je Payload); zu große allein. */
function batchPayloads(encoded, limit) {
  const out = [];
  let cur = [];
  let size = 0;
  for (const b of encoded) {
    if (cur.length && size + 4 + b.length > limit) {
      out.push(cur);
      cur = [];
      size = 0;
    }
    cur.push(b);
    size += 4 + b.length;
  }
  if (cur.length) out.push(cur);
  return out;
}

class Gateway {
  /**
   * @param {object} o
   * @param {string} o.dataDir Zustandsverzeichnis (Schlüssel B, owners.json, queue/ …)
   * @param {string[]} [o.nodes] Mesh-Nodes host:port (Steuerverbindung, Tunnel)
   * @param {string|null} [o.listen] LAN-Server host:port (optional)
   * @param {string[]} [o.advertise] Adressen für den Kopplungslink (a=…)
   * @param {{name: string, socketPath: string, token?: string}[]} [o.bridges] Bridges (bridges.js); die erste bekommt
   *   Anfragen ohne Hinweis auf ein Netz
   * @param {string|null} [o.bridgeSocket] wie bisher: Unix-Socket der einen Bridge („main“), wenn o.bridges fehlt
   * @param {string} [o.bridgeToken] Kopplungsgeheimnis dazu (link.token der Bridge)
   * @param {string} [o.name] Name des Kontakts in der App
   * @param {boolean} [o.compat] Kompatibilitätsmodus (Standard aus)
   * @param {boolean} [o.wakeInsecure] Weckrufe auch an http:// (Tests, lokaler ntfy)
   * @param {string[]} [o.wakeHosts] nur an diese Rechner wecken (leer = alle)
   * @param {Object<string, string>} [o.callSockets] Call-Link je Bridge (Name → „auto“, „off“ oder Pfad; --call-socket)
   * @param {string} [o.callSocket] dasselbe für alle Bridges ohne Eintrag (Standard „auto“: Pfad aus dem hello der Bridge)
   * @param {{id: string}} [o.tenant] Instanz eines Mandanten (tenants.js) – nur für Protokoll und status
   * @param {{accountAllowed?: (account: string) => true|string, onBound?: (account: string) => void,
   *          onUnbound?: (reason: string) => void, onActivity?: () => void,
   *          wake?: (bridge: string) => Promise<{socket: string, token: string}>, reachable?: (bridge: string) => boolean}} [o.hooks]
   *   Haken für den TenantManager: accountAllowed nach gültigem Kopplungsgeheimnis (true oder ein Grund wie „taken“ – dann
   *   keine Kopplung, das Gerät bekommt den Grund), onBound nach dem Binden, onUnbound beim Aufheben der Kopplung
   *   (net-unpair, unpair), onActivity bei jedem Lebenszeichen eines Geräts des Besitzers. Für schlafende Bridges
   *   (o.bridges mit sleeping): wake legt den Mandanten bei der Bridge an (Socket und Token des Kindprozesses; wirft
   *   LinkError, etwa capacity), reachable sagt, ob der Besitzer-Link zu ihr steht. Ohne Haken alles wie bisher.
   * @param {number} [o.wakeConnectMs] geweckte Bridge: so lange auf die Verbindung warten (Standard WAKE_CONNECT_MS)
   */
  constructor(o) {
    this.o = o;
    this.now = o.now || (() => Date.now());
    this.log = o.log || ((m) => console.log(m));
    ensureDir(o.dataDir);
    this.identity = loadIdentity(o.dataDir);
    this.myKey = this.identity.publicKey.toString('hex');
    this.myTag = envelope.tagFor(this.identity.publicKey).toString('hex');
    this.name = o.name || 'MeshUp-Bridge';
    this.owner = new Owner(path.join(o.dataDir, 'owners.json'), { now: this.now, log: this.log });
    this.pairing = new Pairing(path.join(o.dataDir, 'pairing.json'), { now: this.now, log: this.log });
    this.seen = new SeenStore(path.join(o.dataDir, 'seen.json'), this.now);
    // Spiegel (state.json), heißer Zustand (hot.json) und Stand der Bridge-Links (links.json) – store.js, GatewayState.
    this.state = new GatewayState(o.dataDir);
    const st = this.state.data;
    st.chats ??= {};
    st.ghosts ??= {};
    st.logins ??= {};
    st.held ??= {};
    st.outbox ??= {};
    st.compat ??= {};
    // Eigene Sendungen mit Medium: eigene Dateien (SentMediaStore); was noch in state.json liegt, zieht dorthin um.
    this.sentMedia = new SentMediaStore(path.join(o.dataDir, 'sent-media'), this.now);
    if (st.sentMedia) {
      for (const [txn, m] of Object.entries(st.sentMedia)) if (m?.inner) this.sentMedia.put(txn, m.inner, m.at || this.now());
      delete st.sentMedia;
      this.state.saveNow();
    }
    // Umfragen in Netz-Chats (P7): Options-IDs des Netzes je Umfrage (Ereignis-ID bzw. txn) – Stimmen tragen dort IDs,
    // in MeshUp den Index der Antwort.
    st.polls ??= {};
    // Bridges: Zustand je Bridge, Altzustand einer Bridge wird übernommen (bridges.js, migrate).
    this.bridges = new Bridges({ st, configs: bridgeConfigs(o), save: () => this.state.save('mirror'), log: this.log });
    if (this.bridges.migrated) this.state.saveNow();
    /** Medien-URI → Bridge (Profil- und Gruppenbilder aus dem Spiegel; nur im Speicher). */
    this.uriBridge = new Map();
    for (const [id, c] of Object.entries(st.chats)) this.noteAvatar(c?.avatar, this.bridges.forChat(id));
    for (const [id, g] of Object.entries(st.ghosts)) this.noteAvatar(g?.avatar, this.bridges.forGhost(id));
    this.queue = new EnvelopeQueue({ dir: path.join(o.dataDir, 'queue'), secret: this.identity.privateKey, now: this.now, log: this.log });
    this.waker = new Waker({
      fetch: o.fetch || (o.proxy ? proxyFetch(o.proxy) : undefined),
      now: this.now,
      interval: o.wakeIntervalMs,
      insecure: !!o.wakeInsecure,
      hosts: o.wakeHosts || [],
      log: this.log,
      onGone: (device) => this.owner.setPush(device, null),
    });
    this.compat = new Compat(this, st.compat, { enabled: !!o.compat });
    this.media = new MediaStore({
      dir: path.join(o.dataDir, 'media'),
      bridge: (name, uri) => this.linkFor(name, uri),
      maxBytes: o.mediaMaxBytes,
      ttlMs: o.mediaTtlMs,
      now: this.now,
      log: this.log,
      sendFrame: (device, type, body) => this.peers.send(device, type, body),
      connected: (device) => !!this.peers?.hasSession(device),
      onProblem: (device, fileId, error) =>
        this.deliver({ forNet: { $type: 'net-result', id: `file:${fileId}`, ok: false, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' }),
      // Das Handy hat ein nachgefordertes Medium doch noch geschickt: alle eigenen Geräte laden es (wie nach media_request).
      onRecovered: (fileId) => this.mediaBack(fileId),
      phonePollMs: o.mediaPhonePollMs,
      phoneReupload: !!o.mediaPhoneReupload,
    });
    /** Fortschritt des Verlaufs (NetSync): Chats mit Verlauf seit Beginn, fertige, Nachrichten, beteiligte Bridges. */
    this.sync = { chats: new Set(), done: new Set(), bridges: new Set(), messages: 0, lastAt: 0, sentAt: 0, active: false, timer: null };
    this.sweeps = 0;
    this.peers = new Peers({
      identity: this.identity,
      hello: () => this.hello(),
      nodes: o.nodes || [],
      listen: o.listen || null,
      log: this.log,
      // Proxy (--proxy, proxy.js): Steuer- und Datenverbindungen zum Node darüber, ohne Rückfall auf direkt.
      dial: o.proxy ? (host, port) => dialViaProxy(o.proxy, host, port) : null,
      shouldConnect: (key) => this.owner.isOwnerDevice(key),
      watchKeys: () => this.owner.devices(),
    });
    // Ein Fehler hier darf nicht nach außen: 'session' kommt aus einem Promise ohne Abnehmer (Peers.accept),
    // 'session-closed' aus dem close des Sockets – beides beendete sonst den Prozess.
    this.peers.on('session', (s) => {
      try {
        this.onSession(s);
      } catch (err) {
        this.log(`Verbindung zu ${s.key.slice(0, 8)}: ${err.stack || err}`);
      }
    });
    this.peers.on('session-closed', (s) => {
      try {
        this.onSessionClosed(s);
      } catch (err) {
        this.log(`Getrennt von ${s.key.slice(0, 8)}: ${err.stack || err}`);
      }
    });
    this.peers.on('frame', (s, type, body) => this.onFrame(s, type, body).catch((err) => this.log(`Frame ${type} von ${s.key.slice(0, 8)}: ${err.stack || err}`)));
    // Anrufe über eine Bridge (call.v2): je Bridge ein Call-Link, sobald ihr hello calls nennt.
    this.calls = new NetCallSwitch(this, { client: `meshup-gateway/${VERSION}`, callSocketFor: (conn) => this.callSocketFor(conn), linkOptions: o.callLinkOptions || {} });
    this.calls.on('media', (device, on) => this.onCallMedia(device, on));
    // Je Bridge ein eigener Bridge-Link mit eigenem Socket, Token, Instanz und seq.
    for (const conn of this.bridges.list) {
      conn.link = new BridgeLink({
        socketPath: conn.socketPath,
        token: conn.token,
        client: `meshup-gateway/${VERSION}`,
        state: conn.data.link,
        name: this.bridges.multi ? conn.name : '',
        title: () => conn.title,
        // Nur Instanz und seq, sofort (vor dem ack): links.json, nicht der ganze Spiegel.
        saveState: (s) => {
          conn.data.link = s;
          return this.state.saveLinks();
        },
        onDurable: (msg, early) => this.onBridgeDurable(conn, msg, { early }),
        // Ohne Abnehmer beendete ein gescheitertes Element (etwa ein Chat, der nicht ins Format der App passt) den Prozess.
        onSnapshotItem: (msg) => this.onBridgeDurable(conn, msg, { snapshot: true }).catch((err) => this.log(`${conn.link.tag}: ${msg?.t} aus dem Schnappschuss übersprungen: ${err.message}`)),
        // Medien eines Ereignisses (bzw. Vorschaubilder im Verlauf) schon beim Eintreffen holen – zugestellt wird der Reihe nach.
        onPrepare: (msg) => this.prefetch(conn, msg),
        log: this.log,
        // Ohne Call-Link (--call-socket off) bietet das Gateway der Bridge keine Anrufe an.
        features: this.callSocketFor(conn) === 'off' ? LINK_FEATURES.filter((f) => f !== 'call.v2') : LINK_FEATURES,
        ackDelay: () => (this.calls.active ? CALL_ACK_MS : ACK_MS),
      });
      conn.link.on('connected', (hello) => this.onBridgeConnected(conn, hello));
      conn.link.on('disconnected', () => this.onBridgeDisconnected(conn));
      // Flüchtiges wiederholt die Bridge nicht: Passt eins nicht, fällt nur es weg (sonst trennte der Fehler den Link).
      conn.link.on('volatile', (msg) => {
        try {
          this.onBridgeVolatile(conn, msg);
        } catch (err) {
          this.log(`${conn.link.tag}: ${msg?.t} nicht verarbeitet: ${err.message}`);
        }
      });
      // Schlafend (Mandanten): erreichbar, solange der Besitzer-Link zu dieser Bridge steht.
      if (conn.sleeping) conn.reachableFn = () => !!this.o.hooks?.reachable?.(conn.name);
    }
    /** connected im zuletzt gebauten NetHello (schlafende Bridges: Wechsel ohne eigenen Link, sleepersChanged). */
    this.helloConnected = null;
    /** Vor der Kopplung empfangene Push-Adressen und Gerätelisten je Gerät (nur im Speicher, 15 min). */
    this.prePairing = new Map();
    /** Umschlag-IDs, die gerade verarbeitet werden (doppelt ankommend). */
    this.processing = new Set();
    /** Laufende Übertragungen der Warteschlange je Verbindung. */
    this.flushing = new Map();
    /** Umschlag-ID → wann er dem Gerät zuerst über eine Verbindung übergeben wurde (nur im Speicher). */
    this.handed = new Map();
    // Laufzeit je Sendung in ein Netz bis zur Bestätigung auf dem Handy – fürs Log (sendtrace.js).
    this.trace = new SendTrace({ now: () => this.now() });
    /** Gerät → {n, at}: Weckrufe für übergebene, unquittierte Umschläge seit der letzten Quittung ([REWAKE_MS]). */
    this.rewakes = new Map();
    /** Online-Status (presence.v1): Chat → (Gerät → gilt bis), wer gerade hinschaut; nur im Speicher. */
    this.watching = new Map();
    /** Anrufe im Netz (call.v1), deren erstes Ereignis schon draußen ist (Chat + Anruf-ID); nur im Speicher. */
    this.callsSeen = new Set();
    /** Bilder eigener Emoji (emoji.v1): „Bridge\0URI“ → {bytes} bzw. {failedAt}; nur im Speicher, höchstens EMOJI_CACHE. */
    this.emojiCache = new Map();
    this.watchTimer = null;
    /** Ghost → zuletzt gemeldeter Online-Status (für Geräte, die einen schon beobachteten Chat öffnen); nur im Speicher. */
    this.presence = new Map();
    /**
     * Chats, in denen seit dem letzten gespiegelten „gelesen“ ein Ereignis geweckt hat (dort steht eine Benachrichtigung):
     * Das nächste „gelesen“ weckt die anderen Geräte, damit sie sie wegräumen ([mirrorRead]); nur im Speicher.
     */
    this.wokeChats = new Set();
  }

  /** Bridge-Link der ersten Bridge (bzw. der einzigen) – wie früher this.bridge. */
  get bridge() {
    return this.bridges.primary?.link || null;
  }

  /** Bridge-Link für ein Medium: die genannte Bridge, sonst die zur URI, sonst die des Altzustands. */
  linkFor(name, uri) {
    return (this.bridges.get(name) || this.bridgeForUri(uri) || this.bridges.legacy)?.link || null;
  }

  bridgeForUri(uri) {
    return (uri && this.bridges.get(this.uriBridge.get(uri))) || null;
  }

  /** Profil- bzw. Gruppenbild gehört zu dieser Bridge (für NetCommand avatar). */
  noteAvatar(uri, conn) {
    if (typeof uri === 'string' && uri && conn) this.uriBridge.set(uri, conn.name);
  }

  /**
   * Bekommt das Gerät Net*-Payloads? Ja, wenn es Hello.FEATURE_NETWORKS nennt – oder mit --net-devices all (nur zum
   * Prüfen, dass ältere Apps die Typen still verwerfen; sie bekommen dann keinen Text im Kompatibilitätsmodus).
   */
  speaksNet(device) {
    return this.o.netDevices === 'all' || this.owner.speaksNet(device);
  }

  /** Call-Link einer Bridge laut --call-socket: „auto“ (Pfad aus ihrem hello), „off“ oder ein Pfad. */
  callSocketFor(conn) {
    const v = String(this.o.callSockets?.[conn.name] ?? this.o.callSocket ?? 'auto').trim();
    if (!v || v.toLowerCase() === 'auto') return 'auto';
    return v.toLowerCase() === 'off' ? 'off' : v;
  }

  /**
   * Ein Gerät telefoniert (nicht mehr) über eine Bridge: state.json während Anrufen seltener; danach Zurückgehaltenes
   * (FILE_REQUEST, große Umschläge) nachholen.
   */
  onCallMedia(device, on) {
    this.state.delayMs = this.calls.active ? CALL_SAVE_MS : SAVE_MS;
    if (on) return;
    for (const body of this.calls.takeFileRequests(device)) {
      try {
        this.media.onRequest(device, body);
      } catch (err) {
        this.log(`Datei-Frame ${FrameType.FILE_REQUEST} von ${device.slice(0, 8)}: ${err.message}`);
      }
    }
    this.flushDevice(device);
  }

  /** Eigenes Hello: ein Kontakt, der nichts für andere weiterreicht. */
  hello() {
    return { name: this.name, about: 'Bridge', relay: false, features: FEATURES };
  }

  async start() {
    await this.peers.start();
    // Schlafende Bridges (Mandanten) verbinden erst, wenn sie geweckt sind.
    for (const conn of this.bridges.list) if (!conn.sleeping) conn.link.start();
    this.sweeper = setInterval(() => this.sweep(), SWEEP_MS);
    this.sweeper.unref?.();
    this.mediaTicker = setInterval(() => this.media.tick(), 5000);
    this.mediaTicker.unref?.();
    this.log(`MeshUp-Gateway ${VERSION} „${this.name}“, Schlüssel ${this.myKey}`);
    if (this.owner.bound) this.log(`Besitzer ${this.owner.account.slice(0, 12)} mit ${this.owner.devices().length} Gerät(en)`);
    else this.log(this.o.tenant ? 'Noch nicht gekoppelt (Kopplungslink der Reservierung)' : 'Noch kein Besitzer – koppeln mit: meshup-gateway pair');
    if (this.peers.lanPort) this.log(`LAN: ${this.o.listen} (Port ${this.peers.lanPort})`);
    if (this.compat.enabled) this.log('Kompatibilitätsmodus an: Netz-Nachrichten gehen als Text an Apps ohne Bridge-Unterstützung');
    // Status-Medien von früher (ohne Ablauf): leben ab jetzt höchstens 24 h ab dem Anlegen – ältere räumt der nächste sweep weg.
    const marked = this.media.markStories((chatId) => st(this).chats[chatId]?.kind === 'status', translate.STORY_TTL_MS);
    if (marked) this.log(`${marked} Status-Medien mit Ablauf versehen`);
    this.announceName();
  }

  /**
   * Name geändert (--name) seit dem letzten Profil an die Geräte: Die Apps übernehmen ein Profil nur mit höherer Version –
   * also hochzählen und allen schicken (wartet auf schlafende Geräte wie jede Nachricht). Ältere Daten kennen den zuletzt
   * geschickten Namen nicht – dann einmal vorsorglich. true = geschickt.
   */
  announceName() {
    if (!this.owner.bound || this.owner.data.profileName === this.name) return false;
    this.owner.data.profileName = this.name;
    this.owner.bumpProfile();
    this.sendProfile();
    this.log(`Name „${this.name}“ an die Geräte geschickt (Profil ${this.owner.data.profileVersion})`);
    return true;
  }

  async stop() {
    // Danach nichts mehr einreihen (Mandant wird gelöscht: kein Ordner darf neu entstehen).
    this.stopped = true;
    clearInterval(this.sweeper);
    clearInterval(this.mediaTicker);
    clearTimeout(this.sync.timer);
    clearInterval(this.watchTimer);
    this.watchTimer = null;
    this.calls.stop();
    this.media.flush();
    this.peers.stop();
    for (const conn of this.bridges.list) {
      clearTimeout(conn.downTimer);
      conn.link.stop();
    }
    this.waker.close();
    this.state.close();
    this.owner.json.flush();
    this.seen.json.flush();
  }

  // ---------------------------------------------------------------- Kopplung

  /** Neue Kopplung (meshup-gateway pair): Geheimnis, Links, Ablauf. */
  startPairing({ ttlMs, replace = false } = {}) {
    if (this.owner.bound && !replace) throw new Error(`Schon gekoppelt mit ${this.owner.account.slice(0, 12)} – neu koppeln nur mit --replace`);
    const { secret, expiresAt } = this.pairing.start({ ttlMs, replace });
    return { ...links({ bridgeKey: this.identity.publicKey, secret, addresses: this.o.advertise || this.o.nodes || [], name: this.name }), expiresAt, key: this.myKey };
  }

  /**
   * Erstes gültiges Geheimnis: Konto binden, vorstellen, begrüßen. learned = was über das Gerät schon bekannt ist
   * (Fähigkeiten aus Hello bzw. Hülle, Push-Adresse, Geräteliste) – vor dem Schnappschuss übernommen.
   */
  async bindOwner(account, device, secret, how, learned = {}) {
    // Mandanten: nach gültigem Geheimnis fragt der Haken, ob das Konto hier binden darf (sonst bleibt die Kopplung offen).
    const allowed = this.o.hooks?.accountAllowed;
    const v = this.pairing.verify(secret, allowed ? () => allowed(account) : null);
    if (!v.ok) {
      this.log(`Kopplung von ${account.slice(0, 12)} abgelehnt: ${v.reason}`);
      if (v.refused) return { ok: false, code: v.reason, reason: REFUSALS[v.reason] || v.reason };
      return { ok: false, reason: v.reason };
    }
    const old = this.owner.account;
    if (old && old !== account) for (const d of this.owner.devices()) this.queue.clear(d);
    this.owner.bind(account);
    this.compat.reset();
    this.state.flush();
    if (learned.list) this.owner.receiveList(learned.list, device);
    if (learned.helloFeatures) this.owner.setFeatures(device, learned.helloFeatures, { fromHello: true });
    if (learned.features) this.owner.setFeatures(device, learned.features);
    if (learned.push) this.owner.setPush(device, learned.push);
    this.peers.updateWatch();
    this.log(`Gekoppelt (${how}) mit Konto ${account.slice(0, 12)} über Gerät ${device.slice(0, 8)}`);
    this.owner.data.profileName = this.name;
    this.owner.json.save();
    this.sendProfile();
    // Apps mit Net*-Payloads zeigen die Kopplung in „Verbundene Netze“ (NetResult), ältere bekommen den Hinweis als Text.
    const greeting =
      `✓ Gekoppelt mit „${this.name}“. Diese Bridge nimmt ab jetzt nur noch von deinen Geräten Nachrichten an.` +
      (this.compat.enabled ? '\n\nKompatibilitätsmodus ist an: Netz-Nachrichten erscheinen hier als Text. /hilfe zeigt die Befehle.' : '\n\n/hilfe zeigt die Befehle.');
    this.deliver({
      forNet: { $type: 'net-result', id: 'net-pair', ok: true, data: JSON.stringify({ key: this.myKey }) },
      forCompat: { $type: 'msg', id: newId(), sentAt: this.now(), text: greeting },
      kind: 'text',
    });
    for (const d of this.owner.devices()) if (this.speaksNet(d)) this.sendSnapshot(d);
    this.calls.syncDevices();
    this.o.hooks?.onBound?.(account);
    return { ok: true };
  }

  /**
   * Kopplung aufheben (App: net-unpair, `meshup-gateway unpair`, Kompatibilitätsmodus „/entkoppeln ja“): Warteschlangen
   * leeren, Besitzer vergessen; der Haken onUnbound erfährt den Grund (Mandant: gleich löschen).
   */
  unpair(reason = 'unpair') {
    for (const d of this.owner.devices()) this.queue.clear(d);
    this.owner.unbind();
    this.compat.reset();
    this.peers.updateWatch();
    this.o.hooks?.onUnbound?.(reason);
  }

  // ---------------------------------------------------------------- Zustellung an die Geräte des Besitzers

  /**
   * Umschläge an die Geräte des Besitzers. forNet/forCompat: Payload für Geräte mit bzw. ohne Net*-Payloads (null = für
   * diese nichts); all: für alle gleich. only: nur an diese Geräte. wake: darf wecken. ttl: Lebensdauer.
   */
  deliver({ all = null, forNet = all, forCompat = all, only = null, wake = false, ttl = envelope.TTL_MS, kind = '', ref = null, needs = 0 }) {
    if (this.stopped) return [];
    const targets = this.owner.targets();
    if (!targets) return [];
    const ids = [];
    // Je Payload nur einmal kodieren (samt Mehrgeräte-Hülle) – versiegelt wird je Gerät.
    const encoded = new Map();
    for (const device of targets.keys) {
      if (only && !only.includes(device)) continue;
      // Nur an Geräte, die das Nötige kennen (needs: Hello-Merkmale, etwa FEATURE_COMMUNITY_INVITES für Einladungen).
      if (needs && !this.owner.supports(device, needs)) continue;
      const p = this.speaksNet(device) ? forNet : forCompat;
      if (!p) continue;
      let bytes = encoded.get(p);
      if (!bytes) {
        const inner = payload.encodePayload(p);
        bytes = targets.single ? inner : payload.encodePayload({ $type: 'md', listVersion: targets.listVersion, inner, features: FEATURES });
        encoded.set(p, bytes);
      }
      ids.push(this.enqueue(device, bytes, { wake, ttl, kind, ref }));
    }
    return ids;
  }

  enqueue(device, bytes, { wake, ttl, kind, ref }) {
    const now = this.now();
    const { envelope: env } = envelope.seal(this.identity, Buffer.from(device, 'hex'), bytes, now, ttl);
    const id = env.id.toString('hex');
    this.queue.add(device, id, env.encode(), { expiresAt: env.expiresAt, ackHash: env.ackHash.toString('hex'), wake, kind, ref });
    if (this.peers.hasSession(device)) this.flushDevice(device);
    else {
      this.peers.requestTunnel(device);
      if (wake) this.wake(device);
    }
    return id;
  }

  /**
   * Gerät wecken, wenn für es etwas Weckendes wartet ([since]: eingereiht ab dann). Hat es alles davon schon bekommen und
   * nur nicht quittiert, zählt der Weckruf als erneuter ([REWAKE_MS]) und wird nicht aufgeschoben.
   */
  wake(device, since = 0) {
    const push = this.owner.info(device)?.push;
    if (!push || !this.wakeNeeded(device, since)) return;
    if (this.hasFresh(device, since)) {
      this.waker.wake(device, push, () => !this.peers.hasSession(device) && this.wakeNeeded(device));
      return;
    }
    if (!this.waker.wake(device, push, () => false)) return;
    const r = this.rewakes.get(device) || { n: 0, at: 0 };
    r.n++;
    r.at = this.now();
    this.rewakes.set(device, r);
    this.log(`Gerät ${device.slice(0, 8)} quittiert Übergebenes nicht – erneuter Weckruf ${r.n}/${REWAKE_MS.length}`);
  }

  /** Wartet für das Gerät Weckendes (ab [since] eingereiht), das es noch nie über eine Verbindung bekam? */
  hasFresh(device, since = 0) {
    return this.queue.list(device).some((e) => e.wake && e.queuedAt >= since && !this.handed.has(e.id));
  }

  /**
   * Soll das schlafende Gerät geweckt werden? Ja für Weckendes, das es noch nicht bekam. Bekam es alles schon (nur die
   * Quittung fehlt – es schlief gleich wieder ein, oder die App kann den Umschlag nicht verarbeiten), nur noch nach den
   * Abständen aus [REWAKE_MS], danach nicht mehr: Die Umschläge bleiben und gehen mit, sobald es sich wieder verbindet.
   */
  wakeNeeded(device, since = 0) {
    const waiting = this.queue.list(device).filter((e) => e.wake && e.queuedAt >= since);
    if (!waiting.length) return false;
    if (waiting.some((e) => !this.handed.has(e.id))) return true;
    const r = this.rewakes.get(device) || { n: 0, at: 0 };
    const gap = REWAKE_MS[r.n];
    if (gap === undefined) return false;
    const last = Math.max(r.at, ...waiting.map((e) => this.handed.get(e.id)));
    return this.now() - last >= gap;
  }

  /**
   * Warteschlange eines Geräts über seine Verbindung leeren (Umschläge direkt, wie MeshEngine.onLinkUp) – in der
   * Reihenfolge von queue.sendOrder. Kommt währenddessen etwas Neues dazu, geht es danach von vorn los: Eine Bestätigung
   * wartet so nicht, bis ein ganzer Verlauf durch ist.
   */
  flushDevice(device) {
    const s = this.peers.session(device);
    if (!s) return;
    if (this.flushing.get(s)) {
      this.flushing.set(s, 'again');
      return;
    }
    this.flushing.set(s, true);
    (async () => {
      try {
        do {
          this.flushing.set(s, true);
          for (const e of this.queue.sendOrder(device)) {
            if (!s.usable) return;
            if (s.known.has(e.id)) continue;
            // Telefoniert das Gerät (Anruf über die Bridge): Großes erst nach dem Anruf, der Rest in kleinen Happen.
            if (this.calls.holdBack(device, e.size)) continue;
            if (this.calls.inCall(device)) {
              await this.calls.pace(device, s, e.size);
              if (!s.usable) return;
              if (s.known.has(e.id) || this.calls.holdBack(device, e.size)) continue;
            }
            const bytes = this.queue.read(e.id);
            if (!bytes) continue;
            s.known.add(e.id);
            s.probeIfQuiet();
            await s.link.sendAsync(FrameType.ENVELOPE, bytes);
            if (!this.handed.has(e.id)) this.handed.set(e.id, this.now());
            if (this.flushing.get(s) === 'again') break; // Neues eingereiht: neu ordnen
          }
        } while (this.flushing.get(s) === 'again');
      } finally {
        this.flushing.delete(s);
      }
    })();
  }

  sendDone(entries, except = null) {
    if (!entries.length) return;
    const body = Buffer.concat(entries.flatMap(([id, secret]) => [Buffer.from(id, 'hex'), secret]));
    for (const s of this.peers.sessions.values()) if (s !== except && s.usable) s.send(FrameType.DONE, body);
  }

  /** Text vom Gateway an alle Geräte (Begrüßung, Antworten auf Befehle). */
  sendText(text, { only = null, wake = false, replyTo = null } = {}) {
    return this.deliver({ all: { $type: 'msg', id: newId(), sentAt: this.now(), text, ...(replyTo ? { replyTo } : {}) }, only, wake, kind: 'text' });
  }

  sendProfile(only = null) {
    this.deliver({ all: { $type: 'profile', name: this.name, about: 'Bridge', version: this.owner.data.profileVersion || 1 }, only, kind: 'profile' });
  }

  /**
   * NetHello für die Geräte – eins für alle Bridges: alle Netze (auch einer gerade getrennten Bridge, aus ihrem letzten
   * hello, damit sie nicht verschwinden), Features, die mindestens eine Bridge nennt (geprüft wird je Bridge beim Senden),
   * connected = mindestens eine verbunden. Mit einer Bridge genau wie früher.
   */
  netHello() {
    // Schlafende Bridges (Mandanten) zählen mit ihrer Vorlage – erreichbar, solange der Besitzer-Link zu ihnen steht.
    const connected = this.bridges.list.some((c) => c.reachable);
    this.helloConnected = connected;
    // tenant.v1 gilt nur zwischen Gateway und Bridge (LINK_ONLY) – die Geräte sehen es nicht.
    const ours = new Set(LINK_FEATURES.filter((f) => !LINK_ONLY.has(f)));
    const known = this.bridges.list.filter((c) => c.hello);
    const versions = [...new Set(known.map((c) => c.hello.version).filter(Boolean))];
    const networks = [];
    const seen = new Set();
    const features = [];
    for (const c of known) {
      for (const n of c.networks) {
        if (!n?.id || seen.has(n.id)) continue;
        seen.add(n.id);
        networks.push({
          id: n.id,
          displayName: n.displayName || n.id,
          loginFlows: (n.loginFlows || []).map((f) => ({ id: f.id, name: f.name || f.id, description: f.description || '' })),
          caps: n.caps ? JSON.stringify(n.caps) : null,
        });
      }
      for (const f of c.hello.features || []) {
        if (!ours.has(f) || features.includes(f)) continue;
        // Anrufe in MeshUp nur mit Call-Link: calls im hello der Bridge und nicht --call-socket off.
        if (f === 'call.v2' && (!c.hello.calls || this.callSocketFor(c) === 'off')) continue;
        features.push(f);
      }
    }
    // Was das Gateway selbst kann (unabhängig von den Bridges).
    for (const f of GATEWAY_FEATURES) if (!features.includes(f)) features.push(f);
    return {
      $type: 'net-hello',
      version: versions.join(' / '),
      sourceUrl: known.find((c) => c.hello.sourceUrl)?.hello.sourceUrl || '',
      upstream: Object.assign({}, ...known.map((c) => c.hello.upstream || {})),
      networks,
      gateway: VERSION,
      connected,
      features,
      owner: known.find((c) => c.hello.owner)?.hello.owner || '',
      // Name des Gateways (--name bzw. bei Mandanten --tenant-name, „MeshUp-Bridge“): Die App nimmt ihn für „Verbundene
      // Netze“ – dort stand sonst für immer der Name aus dem Kopplungslink.
      name: this.name,
    };
  }

  /** Zustand eines Logins für die Geräte: bei ausgefallener Bridge (mehrere Bridges) BRIDGE_UNREACHABLE. */
  loginState(l) {
    const conn = this.bridges.forLogin(l.login);
    if (!conn?.downNotified) return l;
    return { ...l, state: 'BRIDGE_UNREACHABLE', error: 'bridge-unreachable', message: `${conn.title} nicht erreichbar`, at: conn.downAt || l.at || 0 };
  }

  /**
   * Schnappschuss für ein Gerät mit Net*-Payloads (Plan §5.9): NetHello, Zustände, Chats, Ghosts – still. Geräte mit
   * Hello.FEATURE_NET_BATCH bekommen ihn gebündelt (net-batch bis [BATCH_BYTES] je Umschlag): wenige Umschläge statt
   * tausender (je einer mit Noise X, Datei in der Warteschlange und Quittung).
   */
  sendSnapshot(device) {
    const st = this.state.data;
    const only = [device];
    // Ein Eintrag des Spiegels, der sich nicht ins Format der App bringen lässt (oder allein zu groß ist), fällt weg – er
    // darf nicht den ganzen Schnappschuss kosten (und über onSession den Prozess).
    let skipped = 0;
    const safely = (fn) => {
      try {
        return fn();
      } catch (err) {
        if (!skipped++) this.log(`Schnappschuss für ${device.slice(0, 8)}: Eintrag übersprungen (${err.message})`);
        return null;
      }
    };
    const items = [this.netHello()];
    const add = (fn) => {
      const p = safely(fn);
      if (p) items.push(p);
    };
    for (const s of Object.values(st.logins)) if (s && this.bridges.visibleLogin(s.login)) add(() => translate.netState(this.loginState(s)));
    // Einladungen in Spaces (Bridge-Link 1.27) nur an Geräte, die sie als Anfrage zeigen (Hello.FEATURE_COMMUNITY_INVITES).
    const invites = this.owner.supports(device, FEATURE_COMMUNITY_INVITES);
    for (const c of Object.values(st.chats)) if (c && this.bridges.visibleChat(c.chatId) && (invites || !c.invite)) add(() => translate.netChat(c));
    for (const g of Object.values(st.ghosts)) if (g) add(() => translate.netGhost(g));
    if (this.owner.takesBatches(device)) {
      const encoded = items.map((p) => safely(() => payload.encodePayload(p))).filter(Boolean);
      for (const batch of batchPayloads(encoded, BATCH_BYTES)) {
        safely(() => this.deliver({ forNet: { $type: 'net-batch', items: payload.packBatch(batch) }, forCompat: null, only, kind: 'snapshot' }));
      }
    } else {
      for (const p of items) safely(() => this.deliver({ forNet: p, forCompat: null, only, kind: 'snapshot' }));
    }
    if (skipped > 1) this.log(`Schnappschuss für ${device.slice(0, 8)}: ${skipped} Einträge übersprungen`);
    const info = this.owner.info(device);
    if (info) {
      info.snapshotAt = this.now();
      this.owner.json.save();
    }
  }

  /** Offene Einladungen in Spaces (Bridge-Link 1.27) an ein Gerät, das sie eben erst versteht – still wie der Schnappschuss. */
  sendInvites(device) {
    const st = this.state.data;
    for (const c of Object.values(st.chats)) {
      if (c.invite && this.bridges.visibleChat(c.chatId)) this.deliver({ forNet: translate.netChat(c), forCompat: null, only: [device], kind: 'snapshot' });
    }
  }

  // ---------------------------------------------------------------- Verbindungen

  onSession(s) {
    const device = s.key;
    if (this.owner.isOwnerDevice(device)) {
      const couldInvites = this.owner.supports(device, FEATURE_COMMUNITY_INVITES);
      this.owner.setFeatures(device, s.hello.features || 0, { fromHello: true });
      // Neu mit Einladungen als Anfrage (App aktualisiert, Bridge-Link 1.27): die offenen Einladungen gleich nachreichen –
      // der Schnappschuss kam schon früher, ohne sie.
      if (!couldInvites && this.owner.supports(device, FEATURE_COMMUNITY_INVITES) && this.speaksNet(device) && this.owner.info(device)?.snapshotAt) {
        this.sendInvites(device);
      }
      this.owner.seen(device);
      this.o.hooks?.onActivity?.();
      this.waker.connected(device);
      // Hello nennt eine neuere Geräteliste: anfragen (DeviceLists.linkUp).
      if (this.owner.bound && (s.hello.devices || 0) > this.owner.listVersion) s.send(FrameType.DEVICES_REQUEST);
      // Linkprofil anfragen: Es trägt die Push-Adresse dieses Geräts (die App schickt sie nur Kontakten).
      s.send(FrameType.PROFILE_REQUEST);
      if (this.speaksNet(device) && !this.owner.info(device)?.snapshotAt) this.sendSnapshot(device);
      this.media.onSession(device);
      // Bekannter Online-Status (frisch): gleich mit – der Punkt in der Chatliste steht dann schon nach dem Aufwachen.
      if (this.speaksNet(device)) this.sendAllCachedPresence(s);
      // Stand des Verlaufs: Verpasste das Gerät das Ende (getrennt oder Gateway neu gestartet), stünde
      // „Verlauf wird übertragen …“ sonst für immer da.
      if (this.speaksNet(device)) this.sendSync([device]);
      // Anrufe: Die Bridge erfährt sofort, dass das Gerät da ist (und was es kann).
      this.calls.syncDevices();
    }
    this.flushDevice(device);
    // Alles Weitere nur für Geräte des Besitzers: Einen Tunnel bekommt jeder, der den Schlüssel der Bridge kennt (Kopplung) –
    // ein Fremder erführe sonst, was B zuletzt quittiert hat und was für die Geräte wartet (und könnte es per WANT abholen).
    // Eine verlorene Quittung holt er sich, indem er den Umschlag noch einmal schickt (onEnvelope).
    if (!this.owner.isOwnerDevice(device)) return;
    // Quittungen der letzten Zeit (MeshEngine.onLinkUp, Schritt 3): Ging eine verloren, weil die Verbindung gerade
    // wechselte, wartet das Gerät sonst bis zum nächsten Neuverbinden.
    const recent = this.seen.recent(this.now() - DONE_SYNC_MS);
    for (let i = 0; i < recent.length; i += 1000) s.send(FrameType.DONE, Buffer.concat(recent.slice(i, i + 1000).flatMap(([id, secret]) => [Buffer.from(id, 'hex'), secret])));
    // Inventar der übrigen Warteschlangen: Geräte mit Weiterleitung nehmen sie für die anderen eigenen Geräte mit – nicht,
    // solange das Gerät telefoniert (das wäre Massenverkehr; die nächste Verbindung bringt es).
    if (this.calls.inCall(device)) return;
    const others = this.owner
      .devices()
      .filter((d) => d !== device)
      .flatMap((d) => this.queue.list(d))
      .slice(-INVENTORY_LIMIT);
    if (others.length) s.send(FrameType.INVENTORY, Buffer.concat(others.map((e) => Buffer.concat([Buffer.from(e.id, 'hex'), envelope.tagFor(Buffer.from(this.queue.owner.get(e.id), 'hex'))]))));
  }

  onSessionClosed(s) {
    this.media.onSessionClosed(s.key);
    this.dropWatches(s.key);
    this.calls.syncDevices();
    // Wartet noch etwas Weckendes, gleich wecken (das Gerät schläft vermutlich ein) – Übergebenes nur nach REWAKE_MS.
    if (this.owner.isOwnerDevice(s.key)) this.wake(s.key, s.since);
  }

  async onFrame(s, type, body) {
    switch (type) {
      case FrameType.ENVELOPE:
        await this.onEnvelope(s, body);
        break;
      case FrameType.INVENTORY: {
        const want = [];
        for (let i = 0; i + 32 <= body.length; i += 32) {
          const id = body.subarray(i, i + 16).toString('hex');
          const tag = body.subarray(i + 16, i + 32).toString('hex');
          s.known.add(id);
          if (tag === this.myTag && !this.seen.get(id) && !this.processing.has(id) && !this.state.data.held[id]) want.push(id);
        }
        if (want.length) s.send(FrameType.WANT, Buffer.concat(want.slice(0, 1000).map((id) => Buffer.from(id, 'hex'))));
        break;
      }
      case FrameType.WANT:
        // Wartendes der Geräte geben nur Geräte des Besitzers weiter – ein Fremder mit Tunnel bekommt nichts davon.
        if (!this.owner.isOwnerDevice(s.key)) break;
        // Während eines Anrufs nichts für andere Geräte mitgeben (Massenverkehr); die nächste Verbindung fragt wieder.
        if (this.calls.inCall(s.key)) break;
        await this.sendWanted(s, body);
        break;
      case FrameType.DONE:
        this.onDone(s, body);
        break;
      case FrameType.PROFILE_REQUEST:
        s.send(FrameType.PROFILE, payload.encodeClass('LinkProfile', { name: this.name, about: 'Bridge' }));
        break;
      case FrameType.PROFILE: {
        let p;
        try {
          p = payload.decodeClass('LinkProfile', body);
        } catch {
          break;
        }
        if (p.pushEndpoint) this.owner.setPush(s.key, p.pushEndpoint);
        break;
      }
      case FrameType.DEVICES: {
        const signed = devicelist.decodeSigned(body);
        if (signed) this.receiveList(signed, s.key);
        break;
      }
      case FrameType.FILE_QUERY:
      case FrameType.FILE_HAVE:
      case FrameType.FILE_REQUEST:
      case FrameType.FILE_CHUNK:
        if (!this.owner.isOwnerDevice(s.key) || body.length < 2) break;
        try {
          if (type === FrameType.FILE_QUERY) this.media.onQuery(s.key, body);
          // Blöcke (256–512 KiB) erst nach dem Anruf: Telefoniert das Gerät, wartet die Anfrage (höchstens 30 s).
          else if (type === FrameType.FILE_REQUEST) {
            if (!this.calls.deferFileRequest(s.key, body)) this.media.onRequest(s.key, body);
          }
          else if (type === FrameType.FILE_HAVE) this.media.onHave(s.key, body);
          else this.media.onChunk(s.key, body);
        } catch (err) {
          this.log(`Datei-Frame ${type} von ${s.key.slice(0, 8)}: ${err.message}`);
        }
        break;
      case FrameType.NET_SIGNAL: {
        if (!this.owner.isOwnerDevice(s.key)) break;
        let sig;
        try {
          sig = payload.decodeClass('NetSignal', body);
        } catch {
          break; // kaputt: überlesen
        }
        // An die Bridge des Chats.
        const conn = this.bridges.forChat(sig.chatId);
        if (conn?.connected) conn.link.notify('net.typing', this.bridges.mapOut(conn, { chatId: sig.chatId, typing: sig.typing, ...(sig.recording ? { recording: true } : {}) }));
        break;
      }
      case FrameType.NET_WATCH: {
        if (!this.owner.isOwnerDevice(s.key)) break;
        let w;
        try {
          w = payload.decodeClass('NetWatch', body);
        } catch {
          break; // kaputt: überlesen
        }
        this.onWatch(s.key, w.chatId, w.watching);
        break;
      }
      case FrameType.CALL_SIGNAL:
      case FrameType.CALL_AUDIO:
      case FrameType.CALL_VIDEO:
        // Anrufe über eine Bridge (call.v2): an den Call-Link der Bridge des Chats bzw. Ersatz-Ablehnung (calls.js).
        this.calls.fromDevice(s, type, body);
        break;
      default:
        break; // Tippen, Präsenz … kennt die Bridge nicht
    }
  }

  /**
   * WANT eines Geräts (bis 1000 Umschläge für andere eigene Geräte): einer nach dem anderen, jeweils erst, wenn der Socket
   * wieder aufnimmt – sonst lagen bis zu 1000 Umschläge (je bis 768 KiB) auf einmal im Sendepuffer.
   */
  async sendWanted(s, body) {
    for (let i = 0; i + 16 <= body.length; i += 16) {
      if (!s.usable) return;
      const id = body.subarray(i, i + 16).toString('hex');
      if (s.known.has(id)) continue;
      const bytes = this.queue.read(id);
      if (!bytes) continue;
      s.known.add(id);
      s.probeIfQuiet();
      await s.link.sendAsync(FrameType.ENVELOPE, bytes);
    }
  }

  onDone(s, body) {
    const confirmed = [];
    for (let i = 0; i + 48 <= body.length; i += 48) {
      const id = body.subarray(i, i + 16).toString('hex');
      const secret = Buffer.from(body.subarray(i + 16, i + 48));
      s.known.add(id);
      const e = this.queue.entry(id);
      if (!e || !envelope.verifyAck(Buffer.from(e.ackHash, 'hex'), secret)) continue;
      this.queue.remove(id);
      this.handed.delete(id);
      // Quittiert und aus der Warteschlange: „schon geschickt“ braucht es dafür nicht mehr (sonst wüchse die Liste, solange
      // die Verbindung steht – ein Computer bleibt Tage verbunden).
      s.known.delete(id);
      // Das Gerät quittiert wieder: erneute Weckrufe fangen von vorn an.
      this.rewakes.delete(e.device);
      confirmed.push([id, secret]);
      this.compat.onDelivered(e);
      const timing = this.trace.confirmed(id, e.device);
      if (timing) this.log(SendTrace.describe(timing));
    }
    // Andere Geräte mit einer Kopie (Weiterleitung) dürfen sie verwerfen.
    this.sendDone(confirmed, s);
  }

  receiveList(signed, fromDevice) {
    const before = new Set(this.owner.devices());
    const r = this.owner.receiveList(signed, fromDevice);
    if (!r.changed) return r;
    for (const d of r.newlyRevoked) this.queue.clear(d);
    this.peers.updateWatch();
    // Neue Geräte: Profil (Name des Kontakts) und – mit Net*-Payloads – den Schnappschuss.
    for (const d of this.owner.devices()) {
      if (before.has(d)) continue;
      this.sendProfile([d]);
    }
    for (const d of r.newlyRevoked) this.peers.session(d)?.close();
    this.calls.syncDevices();
    return r;
  }

  // ---------------------------------------------------------------- Umschläge an B

  async onEnvelope(s, bytes) {
    let env;
    try {
      env = envelope.Envelope.decode(bytes);
    } catch {
      return;
    }
    const id = env.id.toString('hex');
    s.known.add(id);
    const now = this.now();
    if (env.expiresAt <= now || env.createdAt > now + MAX_CLOCK_SKEW_MS || env.expiresAt > now + MAX_TTL_MS) return;
    if (!envelope.hasValidId(env)) return;
    // Das Gateway reicht nichts weiter: nur, was an B geht.
    if (env.tag.toString('hex') !== this.myTag) return;
    const done = this.seen.get(id);
    if (done) {
      s.send(FrameType.DONE, Buffer.concat([env.id, done]));
      return;
    }
    if (this.processing.has(id) || this.state.data.held[id]) return;
    let opened;
    try {
      opened = envelope.open(this.identity, env);
    } catch (err) {
      this.log(`Umschlag ${id.slice(0, 8)} ließ sich nicht öffnen: ${err.message}`);
      return;
    }
    this.processing.add(id);
    // Jeder Umschlag eines eigenen Geräts zeigt, wie weit dessen Uhr abweicht (SendTrace: Handy→Gateway trotz Uhrabweichung).
    const sender = opened.senderKey.toString('hex');
    if (this.owner.isOwnerDevice(sender)) this.trace.observe(sender, env.createdAt, now);
    let outcome;
    try {
      outcome = await this.onContent(sender, opened.payload, {
        envelopeId: id,
        ackSecret: opened.ackSecret,
        expiresAt: env.expiresAt,
        session: s,
        createdAt: env.createdAt,
        arrivedAt: now,
      });
    } catch (err) {
      this.processing.delete(id);
      this.log(`Umschlag ${id.slice(0, 8)}: Verarbeitung fehlgeschlagen – keine Quittung (${err.stack || err})`);
      return;
    }
    // Was quittiert wird, steht vorher auf der Platte: Ist der heiße Zustand geändert (eine Sendung in der Ausgangsliste)
    // oder wird er gerade geschrieben, erst hot.json dauerhaft schreiben (asynchron, gebündelt – store.js commitHot), dann quittieren. Früher
    // ging die Quittung sofort raus und hot.json erst 200 ms später (im Anruf 2 s): Ein Absturz dazwischen verlor die Sendung.
    // So lange gilt der Umschlag als in Arbeit (kommt er noch einmal, wird er nicht doppelt verarbeitet).
    try {
      if (outcome === 'ack') await this.state.commitHot();
    } catch (err) {
      // Nicht quittieren: Das Gerät schickt den Umschlag erneut (die txn macht die Sendung bei der Bridge idempotent).
      this.log(`Umschlag ${id.slice(0, 8)}: Zustand nicht gespeichert – keine Quittung (${err.message})`);
      return;
    } finally {
      this.processing.delete(id);
    }
    if (outcome === 'reject') {
      // Fremd bzw. widerrufen: quittieren (sonst schickt es immer wieder), aber nichts merken – und die direkte
      // Verbindung dieses Geräts schließen, damit es das Gateway nicht weiter beschäftigt.
      s.send(FrameType.DONE, Buffer.concat([env.id, opened.ackSecret]));
      if (s.key === opened.senderKey.toString('hex')) setTimeout(() => s.close(), 500).unref?.();
      return;
    }
    if (outcome === 'hold') {
      this.state.data.held[id] = { ackSecret: opened.ackSecret.toString('hex'), expiresAt: env.expiresAt, at: now };
      this.state.save('hot');
      return;
    }
    this.ack(id, opened.ackSecret, env.expiresAt);
  }

  ack(id, ackSecret, expiresAt) {
    this.seen.add(id, ackSecret, expiresAt);
    this.sendDone([[id, ackSecret]]);
  }

  /** Zurückgehaltene Quittung jetzt schicken (Kompatibilitätsmodus: die Bridge hat die Sendung bestätigt). */
  releaseHeld(id) {
    const h = this.state.data.held[id];
    if (!h) return;
    delete this.state.data.held[id];
    this.state.save('hot');
    this.ack(id, Buffer.from(h.ackSecret, 'hex'), h.expiresAt);
  }

  /**
   * Inhalt eines Umschlags von Gerät sender. Liefert 'ack' (quittieren), 'hold' (Quittung später, releaseHeld) oder
   * 'reject' (nach der Kopplung von einem Gerät, das nicht zum Besitzer gehört).
   */
  async onContent(sender, bytes, ctx) {
    let p;
    try {
      p = payload.decodePayload(bytes);
    } catch (err) {
      // Wie die App: unbekannte Typen und kaputte Inhalte still verwerfen, aber quittieren.
      this.log(`Unbekannter Inhalt von ${sender.slice(0, 8)}: ${err.message}`);
      return 'ack';
    }
    let features = 0;
    let push = null;
    let list = null;
    if (p.$type === 'md' || p.$type === 'mdd') {
      if (p.$type === 'mdd') this.log(`Absender-Hülle von Gerät ${sender.slice(0, 8)}${p.listBody ? ' mit Geräteliste' : ''}`);
      features = p.features | FEATURE_DEVICE_LISTS | (p.$type === 'mdd' ? FEATURE_MULTI_DEVICE : 0);
      if (p.$type === 'mdd') {
        push = p.push;
        if (p.listBody && p.listSig) list = { body: p.listBody, sig: p.listSig };
      }
      try {
        p = payload.decodePayload(p.inner);
      } catch (err) {
        this.log(`Unlesbarer Inhalt in Mehrgeräte-Hülle von ${sender.slice(0, 8)}: ${err.message}`);
        return 'ack';
      }
      if (p.$type === 'md' || p.$type === 'mdd') return 'ack'; // nie verschachtelt
    }

    // Noch kein Besitzer (oder neu koppeln erlaubt): nur die Kopplung.
    const pairingTry = p.$type === 'net-pair' ? p.secret : p.$type === 'msg' ? secretFromText(p.text) : null;
    if (!this.owner.bound || (pairingTry && this.pairing.replace && !this.owner.isOwnerDevice(sender))) {
      if (!pairingTry) {
        // Vorstellung und Geräteliste kommen gleich nach dem Hinzufügen, also vor dem Code: für die Kopplung merken.
        if (p.$type === 'profile' || p.$type === 'devices') {
          const pre = this.prePairing.get(sender) || { at: this.now() };
          if (p.$type === 'profile') pre.push = p.pushEndpoint;
          else pre.list = { body: p.body, sig: p.sig };
          this.prePairing.set(sender, pre);
          if (this.prePairing.size > 100) this.prePairing.delete(this.prePairing.keys().next().value);
        }
        this.log(`Inhalt (${p.$type}) von ${sender.slice(0, 8)} vor der Kopplung – verworfen`);
        return 'ack';
      }
      const account = this.accountFor(sender, list);
      if (!account) return 'ack';
      const helloFeatures = ctx.session?.key === sender ? ctx.session.hello.features : 0;
      const pre = this.prePairing.get(sender);
      const fresh = pre && this.now() - pre.at < PRE_PAIRING_MS ? pre : {};
      const r = await this.bindOwner(account, sender, pairingTry, p.$type === 'net-pair' ? 'NetPair' : 'Code als Text', {
        list: list || fresh.list,
        features,
        push: push || fresh.push,
        helloFeatures,
      });
      if (r.ok) this.prePairing.delete(sender);
      if (!r.ok && p.$type === 'net-pair') {
        // Antwort nur an dieses Gerät, ohne es zu binden: ein Umschlag direkt, ohne Warteschlange des Besitzers.
        this.replyUnbound(sender, { $type: 'net-result', id: 'net-pair', ok: false, error: { code: r.code || 'not_allowed', message: r.reason, retryable: false } });
      }
      return 'ack';
    }

    // Gebunden: Geräteliste aus der Absender-Hülle zuerst übernehmen, dann zuordnen.
    if (list) this.receiveList(list, sender);
    if (!this.owner.isOwnerDevice(sender)) {
      if (this.owner.isRevoked(sender)) this.log(`Abgewiesen: widerrufenes Gerät ${sender.slice(0, 8)} (${p.$type})`);
      else this.log(`Abgewiesen: ${sender.slice(0, 8)} gehört nicht zum Besitzer (${p.$type})`);
      return 'reject';
    }
    this.owner.seen(sender);
    this.o.hooks?.onActivity?.();
    if (features) this.owner.setFeatures(sender, features);
    if (push) this.owner.setPush(sender, push);
    return this.dispatch(sender, p, ctx);
  }

  /** Konto hinter einem Gerät vor der Kopplung: das Gerät selbst (Hauptgerät, D0 = A) oder laut mitgeschickter Liste. */
  accountFor(sender, list) {
    if (!list) return sender;
    const body = devicelist.decodeBody(list.body);
    if (!body) return null;
    const account = body.account.toString('hex');
    const r = devicelist.check(account, list);
    if (!r.valid || !r.list.devices.some((d) => d.key === sender)) {
      this.log(`Kopplung über ${sender.slice(0, 8)}: Geräteliste ungültig (${r.reason ?? 'Gerät fehlt'})`);
      return null;
    }
    return account;
  }

  /** Ein einzelner Umschlag an ein Gerät, das (noch) nicht zum Besitzer gehört – nur für die Antwort auf NetPair. */
  replyUnbound(device, p) {
    if (this.stopped) return;
    const { envelope: env } = envelope.seal(this.identity, Buffer.from(device, 'hex'), payload.encodePayload(p), this.now(), LOGIN_TTL_MS);
    const id = env.id.toString('hex');
    this.queue.add(device, id, env.encode(), { expiresAt: env.expiresAt, ackHash: env.ackHash.toString('hex'), wake: false, kind: 'reply' });
    this.flushDevice(device);
  }

  async dispatch(sender, p, ctx) {
    switch (p.$type) {
      case 'devices':
        this.receiveList({ body: p.body, sig: p.sig }, sender);
        return 'ack';
      case 'profile':
        if (p.pushEndpoint !== undefined) this.owner.setPush(sender, p.pushEndpoint);
        if (p.intro) this.sendProfile();
        return 'ack';
      case 'net-pair':
        // Schon gekoppelt: bestätigen und den Schnappschuss schicken.
        this.deliver({ forNet: { $type: 'net-result', id: 'net-pair', ok: true, data: JSON.stringify({ key: this.myKey }) }, forCompat: null, only: [sender] });
        if (this.speaksNet(sender)) this.sendSnapshot(sender);
        return 'ack';
      case 'net-unpair':
        this.log(`Kopplung aufgehoben von Gerät ${sender.slice(0, 8)}`);
        this.unpair('unpair');
        return 'ack';
      case 'net-send':
        await this.netSend(sender, p, ctx);
        return 'ack';
      case 'net-read': {
        const at = p.at || this.now();
        // Ohne Lesebestätigungen (mirrorOnly, readmirror.v1): nur die anderen eigenen Geräte erfahren es, das Netz nicht.
        // played (played.v1): genau diese Sprachnachricht abgespielt – nur an eine Bridge, die es nennt (eine ältere nähme es
        // als „gelesen bis …“; Netze ohne „abgespielt“ erfahren es gar nicht). opened (viewonce.v1, Bridge-Link 1.21): genau
        // diese Einmal-Ansicht geöffnet – ebenso nur an eine Bridge, die viewonce.v1 nennt.
        const exact = p.opened ? 'viewonce.v1' : p.played ? 'played.v1' : null;
        if (!p.mirrorOnly && (!exact || this.bridges.forChat(p.chatId)?.has(exact))) {
          this.bridgeRequest('net.read', { chatId: p.chatId, eventId: p.eventId, at, ...(p.played ? { played: true } : {}), ...(p.opened ? { opened: true } : {}) });
        }
        this.mirrorRead(sender, p.chatId, p.eventId, at, !!p.played, !!p.opened);
        return 'ack';
      }
      case 'net-login-start':
        this.bridgeRequest('net.login.start', { flow: p.flow, network: p.network ?? undefined, override: p.override ?? undefined }, sender, 'net-login-start');
        return 'ack';
      case 'net-login-submit':
        this.bridgeRequest('net.login.submit', { process: p.process, input: nonEmpty(p.input), cookies: nonEmpty(p.cookies), webauthn: p.webauthn ?? undefined }, sender, 'net-login-submit');
        return 'ack';
      case 'net-login-cancel':
        this.bridgeRequest('net.login.cancel', { process: p.process });
        return 'ack';
      case 'net-logout':
        this.bridgeRequest('net.logout', { login: p.login }, sender, 'net-logout');
        return 'ack';
      case 'net-cmd': {
        let args;
        try {
          args = p.args ? JSON.parse(p.args) : {};
        } catch {
          args = {};
        }
        if (!args || typeof args !== 'object' || Array.isArray(args)) args = {};
        // Medien und Profilbilder macht das Gateway selbst (es hält Speicher und Angebote); alles andere die Bridge.
        if (p.cmd === 'avatar') this.cmdAvatar(sender, p.id, args);
        else if (p.cmd === 'media_request') this.cmdMediaRequest(sender, p.id, args);
        else if (p.cmd === 'media_restore') this.cmdMediaRestore(sender, p.id, args);
        else if (p.cmd === 'contacts' && this.bridges.multi && !args.network && !args.login) this.cmdContacts(sender, p.id, args);
        // Umfrageergebnisse (pollresults.v1): je Antwort dazu der Index der Option, wie die App sie kennt (gemerkte IDs).
        else if (p.cmd === 'poll_results') this.bridgeRequest('net.cmd', { cmd: p.cmd, args }, sender, p.id, (data) => translate.pollResults(data, this.pollIds(args.eventId)));
        // Gruppenbild (community.v1): Das Gateway lädt es selbst zur Bridge hoch (Base64 → media.put → mxc-URI).
        else if (p.cmd === 'group_info' && typeof args.avatar === 'string' && args.avatar !== '') this.cmdGroupInfo(sender, p.id, args);
        else this.bridgeRequest('net.cmd', { cmd: p.cmd, args }, sender, p.id);
        return 'ack';
      }
      default:
        return this.compat.onOwnerPayload(sender, p, ctx);
    }
  }

  /**
   * Anfrage an die zuständige Bridge (bridges.route: nach Chat, Login, Login-Vorgang, Ghost bzw. Netz); mit replyId
   * bekommt das Gerät das Ergebnis als NetResult. Einen unbekannten Login-Vorgang (etwa nach einem Neustart des Gateways)
   * versucht es bei jeder verbundenen Bridge. Schläft die Bridge (Mandanten), weckt nur net.login.start sie (wakeBridge);
   * alles andere bekommt not_logged_in (requestVia → check). shape: formt result.data für das Gerät um (etwa poll_results).
   */
  bridgeRequest(t, body, device = null, replyId = null, shape = null) {
    const reply = (ok, data, error) => {
      if (!device || !replyId) return;
      this.safeReply((ok, data, error) => this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data == null ? null : JSON.stringify(data), error: translate.netError(error) }, forCompat: null, only: [device] }), ok, data, error);
    };
    const conn = this.bridges.route(t, body);
    let run;
    if (conn?.sleeping && t === 'net.login.start') run = this.wakeBridge(conn).then(() => this.requestVia(conn, t, body));
    else if (conn) run = this.requestVia(conn, t, body);
    else if (body.process != null && this.bridges.multi) run = this.requestAny(t, body);
    else run = Promise.reject(new LinkError(this.bridges.noRoute(t, body)));
    return run.then(
      (data) => {
        reply(true, shape ? shape(data) : data, null);
        return data;
      },
      (err) => {
        this.log(`Bridge${conn && this.bridges.multi ? ` „${conn.name}“` : ''}: ${t} fehlgeschlagen: ${err.message}`);
        // Die Meldung der Bridge wörtlich (ohne „code: “ davor) – die Geräte zeigen sie so an.
        reply(false, null, { code: err.code, message: err.detail ?? err.message, retryable: err.retryable });
        return null;
      },
    );
  }

  /**
   * Ergebnis einer Anfrage an das Gerät schicken (send(ok, data, error) baut und verschickt den NetResult). Wirft nie: Die
   * Aufrufer laufen ohne Abnehmer (bridgeRequest, cmdContacts) – ein Fehler hier beendete sonst den Prozess. Passt ein
   * Ergebnis der Bridge nicht in einen Umschlag (lange Kontaktliste) oder lässt es sich nicht als JSON schreiben, bekommt
   * das Gerät stattdessen einen Fehler.
   */
  safeReply(send, ok, data, error) {
    try {
      send(ok, data, error);
    } catch (err) {
      this.log(`Ergebnis nicht an das Gerät geschickt: ${err.message}`);
      if (!ok) return;
      const big = err instanceof envelope.ProtocolError;
      try {
        send(false, null, { code: big ? 'too_large' : 'internal', message: big ? 'Das Ergebnis ist zu groß für eine Nachricht' : 'Das Ergebnis der Bridge ließ sich nicht lesen', retryable: false });
      } catch {
        // nichts mehr zu retten
      }
    }
  }

  /**
   * Anfrage an eine bestimmte Bridge: nur wenn sie verbunden ist und das nötige Feature angekündigt hat (sonst ein Fehler,
   * der ihr Netz nennt); Chat-IDs in beide Richtungen übersetzt (bridges.js). Liefert result.data, wirft LinkError.
   */
  async requestVia(conn, t, body = {}, opts = undefined) {
    // Dazu, was die Art des Chats verlangt (member invite an einer Community: communitymembers.v1, Bridge-Link 1.26).
    const problem = conn.check(requiredFeature(t, body)) || conn.check(chatFeature(t, body, (id) => this.state.data.chats[id]?.kind));
    if (problem) throw new LinkError(problem);
    // Befehle, auf die die Bridge länger warten darf (block, search_users, poll_results: 60 s, bridges.js).
    const timeoutMs = opts ? null : requestTimeout(t, body);
    const data = await conn.link.request(t, stripUndefined(this.bridges.mapOut(conn, body)), timeoutMs ? { timeoutMs } : opts);
    // Bilder nicht beigetretener Gruppen (community_groups avatar, Bridge-Link 1.29) gehören zu dieser Bridge – für NetCommand
    // avatar (Medien-URIs gelten nur bei ihr).
    if (t === 'net.cmd' && body?.cmd === 'community_groups' && Array.isArray(data?.groups)) {
      for (const g of data.groups) if (g && typeof g === 'object') this.noteAvatar(g.avatar, conn);
    }
    return this.bridges.mapResult(conn, t, data);
  }

  /** Nacheinander an jede verbundene Bridge mit login.v1, bis eine sie annimmt (unbekannter Login-Vorgang). */
  async requestAny(t, body) {
    const conns = this.bridges.list.filter((c) => c.connected && c.has('login.v1'));
    let last = new LinkError(this.bridges.noRoute(t, body));
    for (const conn of conns) {
      try {
        const data = await this.requestVia(conn, t, body);
        this.bridges.noteProcess(conn, body.process);
        return data;
      } catch (err) {
        last = err;
      }
    }
    throw last;
  }

  /**
   * NetCommand „contacts“ ohne Netz bei mehreren Bridges: Kontakte aller verbundenen Bridges zusammen. Antwortet eine nicht,
   * fehlen nur ihre; antwortet keine, der Fehler der ersten.
   */
  async cmdContacts(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.safeReply((ok, data, error) => this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device] }), ok, data, error);
    const conns = this.bridges.list.filter((c) => c.connected && c.has('cmd.v1'));
    // Nur schlafende (Mandant noch nirgends angemeldet): keine Kontakte – leer statt eines Fehlers.
    if (!conns.length && this.bridges.list.some((c) => c.sleeping)) return reply(true, { contacts: [] });
    if (!conns.length) {
      const err = this.bridges.primary?.check('cmd.v1') || { code: 'network_error', message: 'Keine Bridge verbunden', retryable: true };
      return reply(false, null, err);
    }
    const results = await Promise.allSettled(conns.map((c) => this.requestVia(c, 'net.cmd', { cmd: 'contacts', args })));
    const ok = results.filter((r) => r.status === 'fulfilled');
    if (!ok.length) {
      const err = results[0].reason;
      return reply(false, null, { code: err.code || 'internal', message: err.detail ?? err.message, retryable: !!err.retryable });
    }
    results.forEach((r, i) => r.status === 'rejected' && this.log(`Kontakte von „${conns[i].name}“: ${r.reason.message}`));
    reply(true, { contacts: ok.flatMap((r) => (Array.isArray(r.value?.contacts) ? r.value.contacts : [])) });
  }

  /**
   * NetSend eines Geräts mit Net*-Payloads → net.send; das Ergebnis kommt als net.ack und Echo von der Bridge. Trägt die
   * Nachricht ein Medium, wird es vorher hochgeladen (uploadMedia) – die Sendung wartet so lange in der Ausgangsliste.
   * Ebenso das Vorschaubild einer Linkvorschau (preview.v1, an Text-Status statuspreview.v1): Bei WhatsApp schickt der
   * Absender die Vorschau mit.
   */
  async netSend(sender, p, ctx = null) {
    if (ctx?.createdAt) this.trace.start(p.txn, sender, ctx.createdAt, ctx.arrivedAt);
    let content = null;
    let album = null;
    // Die Bridge des Chats (bzw. des Logins); ihre Features bestimmen, was mitgeht.
    const conn = this.bridges.route('net.send', { chatId: p.chatId, login: p.login ?? undefined });
    try {
      if (!conn) throw Object.assign(new Error(this.bridges.noRoute('net.send', { chatId: p.chatId }).message), { code: 'no_such_chat' });
      const inner = payload.decodePayload(p.inner);
      // „Einmal ansehen“ (viewoncesend.v1, Bridge-Link 1.24): nur an eine Bridge, die es nennt, in einem Netz und Chat, die es
      // können, und nur als Art, die das Netz kennt – sonst gleich unsupported, bevor etwas hochgeladen wird.
      if (inner.viewOnce) {
        const problem = this.viewOnceSendProblem(conn, p.chatId, inner);
        if (problem) throw new translate.Unsupported(problem);
      }
      // Lottie-Sticker (weitergeleitet aus einem Netz) nimmt keine Bridge – gar nicht erst vom Gerät laden.
      if (inner.$type === 'msg' && translate.lottieSticker(inner)) throw new translate.Unsupported(translate.LOTTIE_UNSUPPORTED);
      // Was die Bridge laut ihrem letzten hello nicht kann, geht gar nicht erst raus (ohne hello: wie früher, sie antwortet).
      if (conn.hello && inner.$type === 'story' && !conn.knows('status.v1')) throw new translate.Unsupported(`Status kann die ${conn.title} nicht senden`);
      if (conn.hello && translate.hasMedia(inner) && !conn.knows('media.v1')) throw new translate.Unsupported(`Medien kann die ${conn.title} nicht senden`);
      const opts = this.sendOptions(conn);
      // Teil eines Albums (album.v1): Die Teile gehen in ihrer Reihenfolge an die Bridge (albumWaiting).
      if (inner.$type === 'msg' && inner.album && opts.album) album = translate.albumInfo(inner.album);
      if (!translate.hasMedia(inner)) {
        content = translate.payloadToContent(inner, null, opts);
        // Vorschau mit Bild: erst das Bild zur Bridge (uploadMedia), dann senden.
        if (content.preview && inner.link?.image?.length) content = null;
      }
      if (content?.poll) this.rememberPoll(p.txn, content.poll);
    } catch (err) {
      this.deliver({ forNet: { $type: 'net-ack', chatId: p.chatId, ok: false, txn: p.txn, error: { code: err.code || 'bad_request', message: err.message, retryable: false } }, forCompat: null });
      return;
    }
    if (content) {
      this.queueSend(p.txn, p.chatId, content, { login: p.login ?? undefined, device: sender, bridge: conn.name });
      return;
    }
    if (this.state.data.outbox[p.txn]) return; // schon unterwegs (doppelt angekommen)
    this.log(`Sendung ${String(p.txn).slice(0, 8)} mit Medium von Gerät ${String(sender).slice(0, 8)} – wird hochgeladen`);
    this.state.data.outbox[p.txn] = {
      chatId: p.chatId,
      bridge: conn.name,
      content: null,
      inner: Buffer.from(p.inner).toString('base64'),
      login: p.login ?? undefined,
      device: sender,
      at: this.now(),
      tries: 0,
      stage: 'media',
      ...(album ? { album: { id: album.id, index: album.index } } : {}),
    };
    this.state.save('hot');
    this.uploadMedia(p.txn);
  }

  /**
   * Medium einer Sendung zur Bridge bringen: Bild bzw. Sprachnachricht aus der Nachricht, Datei-Angebote vom Gerät laden
   * (media.js), dann media.put in Blöcken. Danach geht die Sendung mit der URI der Bridge raus (trySend).
   */
  async uploadMedia(txn) {
    const o = this.state.data.outbox[txn];
    const conn = o && this.connOf(txn, o);
    if (!o || o.stage !== 'media' || this.uploading?.has(txn) || !conn?.connected) return;
    this.uploading ??= new Set();
    this.uploading.add(txn);
    let got = null;
    try {
      const inner = payload.decodePayload(Buffer.from(o.inner, 'base64'));
      // Netz des Chats: GIF/WebM/QuickTime als Video nur mit ffmpeg dort, Sprachnachrichten umpacken nur, wo es nötig ist.
      const network = this.networkOf(o.chatId, conn);
      const ffmpeg = this.ffmpeg(conn, network);
      const remux = OGG_REMUX_NETWORKS.has(network);
      let uploaded = null;
      let previewImage = null;
      // Die Medienfelder – bei „Einmal ansehen“ (viewoncesend.v1) aus viewOnce, oben ist dort alles leer.
      const m = translate.viewOnceSource(inner);
      if (!translate.hasMedia(inner)) {
        // Nur das Vorschaubild einer Linkvorschau. Scheitert es endgültig, geht die Vorschau ohne Bild raus.
        try {
          const mime = sniffImage(inner.link.image);
          previewImage = (await this.putMedia(Buffer.from(inner.link.image), { name: `vorschau${extOf(mime)}`, mime, kind: 'image' }, conn)).uri;
        } catch (err) {
          if (err.retryable && this.now() - o.at < UPLOAD_DEADLINE_MS) throw err;
          this.log(`Vorschaubild für ${String(txn).slice(0, 8)} nicht hochgeladen (${err.message}) – Vorschau ohne Bild`);
        }
        o.content = translate.payloadToContent(inner, null, { ...this.sendOptions(conn), previewImage });
        o.stage = 'send';
        this.state.save('hot');
        this.uploading.delete(txn);
        this.trySend(txn);
        return;
      }
      // Sticker (WebP) gehen als Sticker (translate.stickerToContent), andere Bilder mit Sticker-Angaben als Foto.
      const sticker = inner.$type === 'msg' && !!inner.sticker;
      if (m.image) {
        // Nachricht (imageWidth/imageHeight) bzw. Status (width/height).
        const mime = sniffImage(m.image);
        const name = sticker && mime === 'image/webp' ? 'sticker.webp' : `foto${extOf(mime)}`;
        uploaded = await this.putMedia(m.image, { name, mime, kind: translate.mediaKindFor(mime), w: m.imageWidth || m.width, h: m.imageHeight || m.height }, conn);
      } else if (m.audio) {
        // Sprachnachricht als sauberes Ogg Opus (oggopus.js) – so wie Android sie aufnimmt, spielt WhatsApp auf dem iPhone
        // sie nicht ab. Nur für Netze, die das brauchen; die anderen bekommen die Aufnahme, wie sie ist.
        const audio = Buffer.from(m.audio);
        uploaded = await this.putMedia(remux ? oggopus.remux(audio) : audio, { name: 'Sprachnachricht.ogg', mime: 'audio/ogg; codecs=opus', kind: 'audio', voice: true, durationMs: m.audioDurationMs, waveform: m.waveform }, conn);
      } else {
        const offer = m.file;
        if (this.now() - o.at > UPLOAD_DEADLINE_MS) throw Object.assign(new Error('Die Datei kam nicht rechtzeitig vom Gerät'), { code: 'timeout' });
        // Bis zur Frist der Sendung; hängt es vorher (10 min nichts vom verbundenen Gerät), scheitert es (media.tick).
        got = await this.media.receiveOffer(o.device, offer, { deadline: (o.at || this.now()) + UPLOAD_DEADLINE_MS });
        const voice = m.audioDurationMs > 0 && String(offer.mime).startsWith('audio/');
        const kind = translate.mediaKindFor(offer.mime, { voice, gifAsVideo: ffmpeg, videoConvert: ffmpeg });
        // Blockweise aus dem Speicher des Gateways entschlüsselt, ohne Klartext auf der Platte.
        uploaded = await this.putMedia(voice && remux ? await voiceSource(got) : got, {
          name: offer.name,
          mime: voice ? 'audio/ogg; codecs=opus' : offer.mime,
          kind,
          w: offer.width,
          h: offer.height,
          durationMs: voice ? m.audioDurationMs : offer.durationMs,
          voice,
          waveform: voice ? m.waveform : null,
          // GIF-Datei (ffmpeg macht ein Video daraus) bzw. schon ein GIF-Video (etwa weitergeleitet aus WhatsApp).
          gif: (offer.mime === 'image/gif' || !!offer.gif) && kind === 'video',
        }, conn);
        this.media.adoptUpload(offer, { expiresAt: inner.$type === 'story' ? (o.at || this.now()) + translate.STORY_TTL_MS : null });
        // Videonotiz (videonote.v1): Das Vorschaubild geht mit – WhatsApp zeigt es, bis das Video geladen ist, und kann
        // es aus dem MP4 nicht selbst erzeugen. Scheitert nur das Bild, geht die Notiz ohne.
        if (offer.videoNote && kind === 'video' && offer.thumbnail?.length && conn?.knows('videonote.v1')) {
          try {
            const mime = sniffImage(offer.thumbnail);
            uploaded.thumb = (await this.putMedia(Buffer.from(offer.thumbnail), { name: `vorschau${extOf(mime)}`, mime, kind: 'image' }, conn)).uri;
          } catch (err) {
            if (err.retryable && this.now() - o.at < UPLOAD_DEADLINE_MS) throw err;
            this.log(`Vorschaubild der Videonotiz ${String(txn).slice(0, 8)} nicht hochgeladen (${err.message}) – ohne Bild`);
          }
        }
      }
      o.content = translate.payloadToContent(inner, uploaded, this.sendOptions(conn));
      o.stage = 'send';
      // Für das Echo an die anderen eigenen Geräte: die Nachricht, wie dieses Gerät sie geschickt hat (dieselbe Datei). Ein
      // Status höchstens so lange wie im Netz: zurückdatiert, damit ihn sweep nach 24 statt 72 h löscht.
      this.sentMedia.put(txn, o.inner, inner.$type === 'story' ? this.now() - (SENT_MEDIA_TTL_MS - translate.STORY_TTL_MS) : undefined);
      this.state.save('hot');
      this.log(`Medium für ${String(txn).slice(0, 8)} bei der Bridge (${uploaded.kind}, ${uploaded.size} Byte)`);
      this.uploading.delete(txn);
      this.trySend(txn);
    } catch (err) {
      this.uploading.delete(txn);
      if (err.retryable && this.now() - o.at < UPLOAD_DEADLINE_MS) {
        this.log(`Medium für ${String(txn).slice(0, 8)}: ${err.message} – später erneut`);
        return;
      }
      delete this.state.data.outbox[txn];
      this.state.save('hot');
      this.releaseAlbum(o);
      this.log(`Medium für ${String(txn).slice(0, 8)} gescheitert: ${err.message}`);
      this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error: { code: err.code || 'internal', message: err.message, retryable: false } }, forCompat: null });
    } finally {
      if (got) this.media.releaseUpload(got.fileId);
    }
  }

  /**
   * Bytes, eine Datei (Pfad) oder eine Quelle {size, chunks()} (fertiger Upload vom Gerät) per media.put/media.chunk zur
   * Bridge conn (Standard: die erste); liefert die Beschreibung für NetContent.media. Gelesen wird Stück für Stück, erst
   * wenn die Bridge das vorige bestätigt hat.
   */
  async putMedia(source, meta, conn = this.bridges.primary) {
    const src = putSource(source);
    const size = src.size;
    const put = await this.requestVia(conn, 'media.put', { name: meta.name, mime: meta.mime, size });
    const uploadId = put?.uploadId;
    if (!uploadId) throw Object.assign(new Error('Die Bridge nahm den Upload nicht an'), { code: 'internal', retryable: true });
    let uri = null;
    let offset = 0;
    for await (const data of src.pieces()) {
      const last = offset + data.length >= size;
      const r = await this.requestVia(conn, 'media.chunk', { uploadId, offset, data, ...(last ? { last: true } : {}) }, { timeoutMs: 60000 });
      offset += data.length;
      if (last) {
        uri = r?.uri;
        break;
      }
    }
    if (!uri) throw Object.assign(new Error('Die Bridge lieferte keine URI'), { code: 'internal', retryable: true });
    return translate.stripEmpty({
      uri,
      kind: meta.kind,
      mime: meta.mime,
      name: meta.name,
      size,
      w: meta.w || 0,
      h: meta.h || 0,
      durationMs: meta.durationMs || 0,
      voice: !!meta.voice,
      gif: !!meta.gif,
      waveform: meta.waveform?.length ? Buffer.from(meta.waveform) : null,
    });
  }

  /** NetCommand „avatar“: Profil- bzw. Gruppenbild aus dem Speicher des Gateways bzw. von der Bridge (Base64 im NetResult). */
  async cmdAvatar(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' });
    const uri = String(args.uri || '');
    if (!uri.startsWith('mxc://')) return reply(false, null, { code: 'bad_request', message: 'uri fehlt' });
    try {
      // Von der Bridge, deren Chat bzw. Ghost das Bild trägt (Medien-URIs gelten nur bei ihr).
      const { bytes, mime } = await this.media.avatar(uri, this.bridgeForUri(uri)?.name || null);
      reply(true, { uri, mime: mime || sniffImage(bytes), image: bytes.toString('base64') });
    } catch (err) {
      reply(false, { uri }, { code: err.code || 'internal', message: err.message, retryable: !!err.retryable });
    }
  }

  /**
   * NetCommand „group_info“ mit neuem Bild (community.v1, docs/communities.md): avatar = Base64 eines JPEG bzw. PNG bis
   * 512 KiB (GROUP_AVATAR_MAX). Das Gateway lädt es per media.put zur Bridge des Chats hoch und
   * schickt net.cmd group_info mit der Medien-URI der Bridge statt der Bytes – nur an eine Bridge mit community.v1 (sonst
   * unsupported, ohne Upload). Fehler: bad_request (kein Base64, kein JPEG/PNG), too_large, die des Uploads bzw. der Bridge.
   */
  async cmdGroupInfo(device, replyId, args) {
    const reply = (error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok: false, data: null, error: translate.netError({ retryable: false, ...error }) }, forCompat: null, only: [device] });
    const body = { cmd: 'group_info', args };
    const conn = this.bridges.route('net.cmd', body);
    if (!conn) return reply(this.bridges.noRoute('net.cmd', body));
    const problem = conn.check('community.v1');
    if (problem) return reply(problem);
    const clean = args.avatar.replace(/\s+/g, '');
    if (clean.length > Math.ceil(GROUP_AVATAR_MAX / 3) * 4 + 4) return reply({ code: 'too_large', message: 'Das Bild ist zu groß (höchstens 512 KiB).' });
    if (!/^[A-Za-z0-9+/_-]+={0,2}$/.test(clean)) return reply({ code: 'bad_request', message: 'Das Bild (avatar) ist kein gültiges Base64.' });
    const bytes = Buffer.from(clean, 'base64');
    if (bytes.length > GROUP_AVATAR_MAX) return reply({ code: 'too_large', message: 'Das Bild ist zu groß (höchstens 512 KiB).' });
    const mime = sniffImage(bytes);
    const isPng = mime === 'image/png';
    const isJpeg = bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;
    if (!isPng && !isJpeg) return reply({ code: 'bad_request', message: 'Das Bild muss ein JPEG oder PNG sein.' });
    let uri;
    try {
      uri = (await this.putMedia(bytes, { name: `gruppenbild${extOf(mime)}`, mime, kind: 'image' }, conn)).uri;
    } catch (err) {
      this.log(`Gruppenbild für ${String(args.chatId).slice(0, 12)} nicht hochgeladen: ${err.message}`);
      return reply({ code: err.code || 'internal', message: err.detail ?? err.message, retryable: !!err.retryable });
    }
    return this.bridgeRequest('net.cmd', { cmd: 'group_info', args: { ...args, avatar: uri } }, device, replyId);
  }

  /** NetCommand „media_request“: Medium, das der Netz-Server nicht mehr hat, beim Handy nachfordern. */
  async cmdMediaRequest(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' });
    const fileId = String(args.fileId || '');
    if (!/^[0-9a-f]{32}$/.test(fileId)) return reply(false, null, { code: 'bad_request', message: 'fileId fehlt' });
    // Nachfordern beim Handy (media.request, Bridge-Link 1.1) nur bei einer Bridge, die es kann.
    const entry = this.media.entry(fileId);
    const conn = entry ? this.bridges.get(entry.bridge) || this.bridgeForUri(entry.uri) || this.bridges.legacy : null;
    const problem = conn?.check('media.request');
    if (problem) return reply(false, { fileId }, problem);
    try {
      // „waiting“: Das Handy hat noch nicht geantwortet, das Gateway wartet weiter (media.js, PHONE_WAIT_MS) und meldet das
      // Medium dann allen Geräten (mediaBack). Ältere Apps lesen nur ok – sie laden weiter und zeigen „wartet“.
      const state = await this.media.request(fileId);
      reply(true, { fileId, state });
      if (state === 'ok') this.mediaBack(fileId, device);
    } catch (err) {
      const error = { code: err.code || 'internal', message: err.message, retryable: !!err.retryable };
      reply(false, { fileId }, this.media.shownError(error, this.media.entry(fileId)));
    }
  }

  /** Medium wieder da: alle eigenen Geräte (außer except) erfahren es – „file:<id>“ ok, sie laden es dann. */
  mediaBack(fileId, except = null) {
    for (const d of this.owner.devices()) {
      if (d !== except) this.deliver({ forNet: { $type: 'net-result', id: `file:${fileId}`, ok: true, data: JSON.stringify({ state: 'ok' }) }, forCompat: null, only: [d], ttl: SHORT_TTL_MS, kind: 'net' });
    }
  }

  /**
   * NetCommand „media_restore“: Angebot für ein altes Medium wiederherstellen, das das Gateway nicht mehr kennt (früher
   * fielen Angebote nach 30 Tagen ohne Abruf ersatzlos aus dem Index – das Gerät fragte ins Leere und blieb bei 0 %). Das
   * Gerät nennt Datei-ID, Schlüssel und Größe aus seinem Angebot sowie Chat und Nachricht; die Adresse des Mediums nennt
   * die Bridge neu (net.cmd media_locate, Bridge-Link 1.31, medialocate.v1). Danach lädt das Gerät wie gewohnt
   * (FILE_QUERY). Antwort {fileId, state}: „known“ = das Gateway kennt die Datei (noch bzw. aus seiner Ablage),
   * „restored“ = wiederhergestellt. Status vergehen nach 24 h und kommen nicht wieder.
   */
  async cmdMediaRestore(device, replyId, args) {
    const reply = (ok, data, error) =>
      this.deliver({ forNet: { $type: 'net-result', id: replyId, ok, data: data ? JSON.stringify(data) : null, error: translate.netError(error) }, forCompat: null, only: [device], ttl: SHORT_TTL_MS, kind: 'net' });
    const fileId = String(args.fileId || '');
    if (!/^[0-9a-f]{32}$/.test(fileId)) return reply(false, null, { code: 'bad_request', message: 'fileId fehlt' });
    if (this.media.entry(fileId)) return reply(true, { fileId, state: 'known' });
    const chatId = typeof args.chatId === 'string' ? args.chatId : '';
    const eventId = typeof args.eventId === 'string' ? args.eventId : '';
    const chat = st(this).chats[chatId];
    if (!chat || !eventId || chat.kind === 'status') return reply(false, { fileId }, { code: 'no_such_event', message: 'Datei unbekannt' });
    const conn = this.bridges.forChat(chatId);
    const problem = conn ? conn.check('medialocate.v1') : { code: 'network_error', message: 'Bridge nicht verbunden', retryable: true };
    if (problem) return reply(false, { fileId }, problem);
    try {
      const found = await this.requestVia(conn, 'net.cmd', { cmd: 'media_locate', args: { chatId, eventId } });
      if (typeof found?.uri !== 'string' || !found.uri) throw Object.assign(new Error('Die Bridge nannte keine Adresse'), { code: 'no_such_event' });
      const { key, size, chunkSize, name, mime, width, height, durationMs } = args;
      this.media.restore({ fileId, key, size, chunkSize, name, mime: mime || found.mime, width, height, durationMs, uri: found.uri, bridge: conn.name, chatId, eventId });
      reply(true, { fileId, state: 'restored' });
    } catch (err) {
      this.log(`Medium ${fileId.slice(0, 8)} nicht wiederhergestellt: ${err.detail ?? err.message}`);
      reply(false, { fileId }, { code: err.code || 'internal', message: err.detail ?? err.message, retryable: !!err.retryable });
    }
  }

  /**
   * Sendung an die Bridge (bridge = ihr Name, sonst die des Chats), dauerhaft bis zur Antwort; ist die Bridge weg, beim
   * Wiederverbinden erneut (txn macht es idempotent).
   */
  queueSend(txn, chatId, content, { login, device, compat = false, bridge = null } = {}) {
    const conn = this.bridges.get(bridge) || this.bridges.route('net.send', { chatId, login });
    if (!conn) {
      const error = { ...this.bridges.noRoute('net.send', { chatId }), retryable: false };
      this.deliver({ forNet: { $type: 'net-ack', chatId, ok: false, txn, error }, forCompat: null });
      this.compat.onSendFailed(txn, error);
      return;
    }
    this.log(`Sendung ${String(txn).slice(0, 8)} (${content.type}) von Gerät ${String(device).slice(0, 8)}${compat ? ', Kompatibilitätsmodus' : ''}${this.bridges.multi ? ` an „${conn.name}“` : ''}`);
    this.state.data.outbox[txn] = { chatId, bridge: conn.name, content, login, device, compat, at: this.now(), tries: 0 };
    this.state.save('hot');
    this.trySend(txn);
  }

  /** Bridge einer offenen Sendung (ältere Einträge ohne Angabe: die des Chats, dann gemerkt). */
  connOf(txn, o) {
    if (o.bridge) return this.bridges.get(o.bridge);
    const conn = this.bridges.forChat(o.chatId) || this.bridges.legacy;
    if (conn) {
      o.bridge = conn.name;
      this.state.save('hot');
    }
    return conn;
  }

  trySend(txn) {
    const o = this.state.data.outbox[txn];
    const conn = o && this.connOf(txn, o);
    if (!o || !conn?.connected || o.inFlight) return;
    if (o.stage === 'media') {
      this.uploadMedia(txn);
      return;
    }
    if (this.albumWaiting(txn, o)) return;
    o.inFlight = true;
    o.tries += 1;
    this.requestVia(conn, 'net.send', { chatId: o.chatId, txn, inner: o.content, login: o.login })
      .then(
        (data) => {
          delete this.state.data.outbox[txn];
          this.state.save('hot');
          this.releaseAlbum(o);
          this.compat.onSendAccepted(txn, data?.eventId, !!data?.duplicate);
        },
        (err) => {
          o.inFlight = false;
          if (err.retryable && o.tries < 20) {
            this.state.save('hot');
            return; // beim nächsten Verbinden bzw. im Aufräumen erneut
          }
          delete this.state.data.outbox[txn];
          this.state.save('hot');
          this.releaseAlbum(o);
          this.log(`net.send ${txn.slice(0, 8)} abgelehnt: ${err.message}`);
          const error = { code: err.code, message: err.message, retryable: false };
          this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error }, forCompat: null });
          this.compat.onSendFailed(txn, error);
        },
      );
  }

  /**
   * Teil eines Albums (album.v1), dessen frühere Teile noch in der Ausgangsliste stehen (etwa weil ein Video vom Gerät
   * länger lädt als das Foto danach)? Dann wartet er – die Bridge sendet die Teile in der Reihenfolge, in der sie kommen,
   * und so erscheinen sie im Netz. Höchstens ALBUM_HOLD_MS ab dem Moment, in dem er bereit war.
   */
  albumWaiting(txn, o) {
    if (!o.album) return false;
    o.readyAt ??= this.now();
    if (this.now() - o.readyAt > ALBUM_HOLD_MS) return false;
    return Object.entries(this.state.data.outbox).some(([t, x]) => t !== txn && x.chatId === o.chatId && x.album?.id === o.album.id && x.album.index < o.album.index);
  }

  /** Ein Teil eines Albums ist durch (gesendet oder gescheitert): die übrigen Teile desselben Albums erneut anstoßen. */
  releaseAlbum(o) {
    if (!o?.album) return;
    for (const [t, x] of Object.entries(this.state.data.outbox)) {
      if (x.chatId === o.chatId && x.album?.id === o.album.id) this.trySend(t);
    }
  }

  /**
   * NetRead eines Geräts an die anderen eigenen Geräte spiegeln (Plan §5.4) – als „self“ (die App nimmt das seit P3 wie den
   * Besitzer; der kann je Bridge anders heißen). Weckt, wenn in dem Chat seit dem letzten Spiegeln ein Ereignis geweckt hat:
   * Sonst bliebe die Benachrichtigung auf einem schlafenden Handy stehen, bis die nächste Nachricht es weckt.
   */
  mirrorRead(sender, chatId, eventId, at, played = false, opened = false) {
    const others = this.owner.devices().filter((d) => d !== sender);
    if (!others.length) return;
    // Abgespielt (played.v1) bzw. geöffnet (viewonce.v1) räumt keine Benachrichtigung weg – dafür kam vorher schon das „gelesen“.
    const wake = !played && !opened && this.wokeChats.delete(chatId);
    const exact = { ...(played ? { played: true } : {}), ...(opened ? { opened: true } : {}) };
    this.deliver({ forNet: { $type: 'net-rr', chatId, reader: 'self', upTo: eventId, at, ...exact }, forCompat: null, only: others, wake, kind: 'net' });
  }

  // ---------------------------------------------------------------- Bridge-Link

  /**
   * Eine Bridge ist (wieder) da: ihr hello merken, das zusammengeführte NetHello an die Geräte (wenn es sich änderte bzw.
   * beim ersten Mal), ihre offenen Sendungen und Online-Status-Abos erneut.
   */
  onBridgeConnected(conn, hello) {
    const b = hello.bridge || {};
    const st = this.state.data;
    // Anrufe (call.v2): calls nur, wenn die Bridge sie anbietet – sonst bleibt der gespeicherte Stand wie vorher.
    const calls = conn.link.calls;
    const next = { ...b, features: hello.features || [], ...(calls ? { calls } : {}) };
    const changed = JSON.stringify(conn.data.hello) !== JSON.stringify(next);
    conn.data.hello = next;
    if (changed) this.state.save('mirror');
    const which = this.bridges.multi ? `Die ${conn.title} („${conn.name}“)` : 'Die Bridge';
    // Die Geräte kennen nur EINEN Besitzer (netHello: der der ersten Bridge). Nennt eine weitere Bridge einen anderen, fehlt
    // in ihren Chats der eigene Eintrag – die App zeigt dort „kein Mitglied“. Das wiegt schwerer als ein Besitzer, der nicht
    // zum gekoppelten Konto passt (der ist nur ein Name); umstellen nur bei einer Bridge ohne Logins, die hängen daran.
    const differing = this.bridges.list.find((c) => c !== conn && c.hello?.owner && b.owner && c.hello.owner !== b.owner);
    if (differing) {
      this.log(
        `Warnung: ${which} nennt Besitzer ${b.owner}, die Bridge „${differing.name}“ aber ${differing.hello.owner} – in den Chats einer von beiden zeigt die App „kein Mitglied“. meshup.owner in allen Bridges gleich setzen (bei bestehenden Logins nicht einfach umstellen: sie hängen am Besitzer)`,
      );
    } else if (b.owner && this.owner.bound && !this.bridges.multi && !b.owner.startsWith(`@a_${this.owner.account.slice(0, 8)}`)) {
      this.log(`Hinweis: ${which} nennt Besitzer ${b.owner}, gekoppelt ist ${this.owner.account.slice(0, 8)} (meshup.owner in der Bridge-Konfiguration)`);
    }
    for (const n of conn.networks) {
      const other = this.bridges.list.find((c) => c !== conn && c.serves(n.id));
      if (other) this.log(`Hinweis: Netz „${n.id}“ melden die Bridges „${other.name}“ und „${conn.name}“ – Anfragen ohne Chat gehen an „${other.name}“`);
    }
    clearTimeout(conn.downTimer);
    conn.downTimer = null;
    if (changed || !conn.wasConnected || conn.downNotified) this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    conn.wasConnected = true;
    if (conn.downNotified) {
      // Wieder da: die Logins dieser Bridge, wie sie zuletzt waren (die Bridge schickt sie nur bei einer Änderung neu).
      conn.downNotified = false;
      for (const l of this.bridges.loginsOf(conn)) this.deliver({ forNet: translate.netState(l), forCompat: null, kind: 'net' });
    }
    for (const [txn, o] of Object.entries(st.outbox)) {
      if (this.connOf(txn, o) !== conn) continue;
      o.inFlight = false;
      this.trySend(txn);
    }
    // Schaut gerade jemand hin, erfährt es auch eine neu gestartete Bridge gleich.
    for (const chatId of this.watching.keys()) if (this.bridges.forChat(chatId) === conn) this.presenceToBridge(chatId, true);
    this.compat.onBridgeState(true);
    // Anrufe: Call-Link starten (bzw. stoppen, wenn die Bridge keine mehr anbietet).
    this.calls.onBridge(conn);
  }

  onBridgeDisconnected(conn) {
    this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    this.compat.onBridgeState(false);
    // Mehrere Bridges: NetHello.connected bleibt wahr, solange eine andere läuft – nach BRIDGE_DOWN_MS die Logins dieser
    // als BRIDGE_UNREACHABLE.
    if (!this.bridges.multi || conn.downNotified) return;
    clearTimeout(conn.downTimer);
    conn.downTimer = setTimeout(() => this.bridgeDown(conn), this.o.bridgeDownMs ?? BRIDGE_DOWN_MS);
    conn.downTimer.unref?.();
  }

  bridgeDown(conn) {
    conn.downTimer = null;
    if (conn.connected || conn.downNotified) return;
    conn.downNotified = true;
    conn.downAt = this.now();
    const logins = this.bridges.loginsOf(conn);
    this.log(`${conn.title} („${conn.name}“) seit ${Math.round((this.o.bridgeDownMs ?? BRIDGE_DOWN_MS) / 1000)} s nicht erreichbar – ${logins.length} Login(s) als unterbrochen gemeldet`);
    for (const l of logins) this.deliver({ forNet: translate.netState(this.loginState(l)), forCompat: null, kind: 'net' });
  }

  // ---------------------------------------------------------------- Schlafende Bridges (Mandanten)

  /**
   * Schlafende Bridge wecken (net.login.start eines Geräts): Haken wake (TenantManager: tenant.create beim Besitzer-Link,
   * Socket und Token des Kindprozesses) → Link starten → auf die Verbindung warten (höchstens WAKE_CONNECT_MS). Wirft
   * LinkError – capacity mit der Meldung für das Gerät, network_error, wenn die Bridge nicht erreichbar ist bzw. der
   * Kindprozess nicht rechtzeitig antwortet (der Link verbindet weiter; der nächste Versuch geht dann gleich durch).
   */
  wakeBridge(conn) {
    if (conn.sleeping && !conn.waking) {
      conn.waking = (async () => {
        const wake = this.o.hooks?.wake;
        if (!wake) throw new LinkError({ code: 'unsupported', message: `${conn.title} ist nicht eingerichtet`, retryable: false });
        const link = await wake(conn.name);
        if (this.stopped) throw new LinkError({ code: 'network_error', message: 'Gateway wird beendet', retryable: true });
        this.awaken(conn, link);
      })().finally(() => {
        conn.waking = null;
      });
    }
    return (conn.waking || Promise.resolve()).then(() => this.untilConnected(conn, this.o.wakeConnectMs ?? WAKE_CONNECT_MS));
  }

  /** Schlafende Bridge bekommt ihren Kindprozess (Socket, Token): ab jetzt eine Bridge wie jede andere – Link starten. */
  awaken(conn, { socket, token }) {
    if (!conn.sleeping) return;
    conn.socketPath = socket;
    conn.token = token;
    conn.link.socketPath = socket;
    conn.link.token = token;
    conn.data.socket = socket;
    conn.sleeping = false;
    conn.reachableFn = null;
    this.state.save('mirror');
    this.log(`${conn.title} („${conn.name}“) geweckt – Link zum Kindprozess`);
    if (!this.stopped) conn.link.start();
  }

  /** Warten, bis der Link der Bridge verbunden ist (höchstens ms); sonst LinkError network_error. */
  untilConnected(conn, ms) {
    if (conn.connected) return Promise.resolve();
    return new Promise((resolve, reject) => {
      const done = (err) => {
        clearTimeout(timer);
        conn.link.off('connected', on);
        if (err) reject(err);
        else resolve();
      };
      const on = () => done(null);
      const timer = setTimeout(() => done(new LinkError({ code: 'network_error', message: `${conn.title} startet noch – bitte gleich noch einmal`, retryable: true })), ms);
      timer.unref?.();
      conn.link.on('connected', on);
    });
  }

  /**
   * Neue Vorlage für eine schlafende Bridge (das hello der Besitzer-Bridge hat sich geändert, tenants.js): übernehmen und
   * das NetHello an die Geräte. true = geändert.
   */
  updateSleeping(name, hello) {
    const conn = this.bridges.get(name);
    if (!conn?.sleeping || !hello || JSON.stringify(conn.data.hello) === JSON.stringify(hello)) return false;
    conn.data.hello = hello;
    this.state.save('mirror');
    this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    return true;
  }

  /**
   * Ein Besitzer-Link kam bzw. ging (tenants.js): Ändert das, ob die Geräte das Gateway als verbunden sehen (schlafende
   * Bridges haben keinen eigenen Link), ein neues NetHello. Seit dem Start noch keins gebaut: nur merken (die Geräte
   * kennen den Stand von vorher – wie bei einem Link, der nach dem Start erst verbindet). true = geschickt.
   */
  sleepersChanged() {
    if (!this.bridges.list.some((c) => c.sleeping)) return false;
    const now = this.bridges.list.some((c) => c.reachable);
    if (this.helloConnected === null) {
      this.helloConnected = now;
      return false;
    }
    if (now === this.helloConnected) return false;
    this.deliver({ forNet: this.netHello(), forCompat: null, kind: 'net' });
    return true;
  }

  /** Besitzer-ID der Bridge eines Chats (für gespiegelte Lesebestätigungen). */
  ownerIdFor(chatId) {
    return (this.bridges.forChat(chatId) || this.bridges.primary)?.hello?.owner || this.bridges.list.find((c) => c.hello?.owner)?.hello.owner || 'self';
  }

  /**
   * Warum „Einmal ansehen“ nicht in diesen Chat geht (viewoncesend.v1) – deutsch für NetAck – oder null: Die Bridge des Chats
   * muss viewoncesend.v1 nennen, ihr Netz caps.viewOnceSend und die Art in caps.viewOnceKinds, der Chat darf es nicht mit
   * caps.viewOnceSend: false ausschließen (translate.viewOnceSendProblem).
   */
  viewOnceSendProblem(conn, chatId, inner) {
    const network = this.networkOf(chatId, conn);
    const net = conn.networks.find((n) => n?.id === network) || (conn.networks.length === 1 ? conn.networks[0] : null);
    return translate.viewOnceSendProblem(inner, {
      bridge: conn.knows('viewoncesend.v1'),
      caps: net?.caps || null,
      chat: this.state.data.chats[chatId] || null,
      title: `die ${conn.title}`,
      // Voller Name des Netzes aus dem hello („WhatsApp“, nicht das Kürzel „WA“ der Kompatibilitätszeilen).
      network: net?.displayName || net?.id || network || 'diesem Netz',
    });
  }

  /** Netz eines Chats (aus dem Spiegel, sonst das einzige der Bridge). */
  networkOf(chatId, conn = null) {
    return this.state.data.chats[chatId]?.network || (conn?.networks.length === 1 ? conn.networks[0].id : null);
  }

  /** Kann die Bridge Medien umwandeln (caps.ffmpeg ihres Netzes bzw. eines ihrer Netze)? */
  ffmpeg(conn, network = null) {
    const nets = conn?.networks || [];
    const n = network ? nets.find((x) => x?.id === network) : null;
    return n ? !!n.caps?.ffmpeg : nets.some((x) => x?.caps?.ffmpeg);
  }

  /**
   * Dauerhafte Nachricht einer Bridge (oder Teil eines Schnappschusses): in Spiegel und Warteschlangen übernehmen. early:
   * was prefetch beim Eintreffen schon geholt hat (oder null).
   */
  async onBridgeDurable(conn, msg, { snapshot = false, early = null } = {}) {
    // Chat-IDs auf die des Gateways (eigene bei einer Kollision zweier Bridges), Herkunft merken.
    this.bridges.mapIn(conn, msg);
    const b = msg.b || {};
    const st = this.state.data;
    switch (msg.t) {
      case 'net.state': {
        mirrorKey(msg.t, b.login);
        const old = st.logins[b.login];
        // Den Spiegel nur schreiben, wenn sich etwas änderte (er ist groß). Vor dem Eintragen verglichen: Was sich nicht als
        // JSON schreiben lässt, käme sonst in den Spiegel – und jedes Speichern scheiterte daran.
        const changed = JSON.stringify(old) !== JSON.stringify(b);
        this.bridges.claimLogin(conn, b.login, b.network);
        st.logins[b.login] = b;
        if (changed) this.state.save('mirror');
        if (!snapshot || changed) this.deliver({ forNet: translate.netState(b), forCompat: null, kind: 'net' });
        this.compat.onLoginState(old, b);
        break;
      }
      case 'net.chat': {
        mirrorKey(msg.t, b.chatId);
        const old = st.chats[b.chatId];
        const same = JSON.stringify(old) === JSON.stringify(b);
        st.chats[b.chatId] = b;
        this.noteAvatar(b.avatar, conn);
        if (same) break;
        this.state.save('mirror');
        // Einladung in einen Space (Bridge-Link 1.27): nur an Geräte, die sie als Anfrage zeigen – ältere sähen eine Community.
        this.deliver({ forNet: translate.netChat(b), forCompat: null, kind: 'net', needs: b.invite ? FEATURE_COMMUNITY_INVITES : 0 });
        break;
      }
      case 'net.chat.gone':
        if (b.chatId in st.chats) this.state.save('mirror');
        delete st.chats[b.chatId];
        this.bridges.forgetChat(b.chatId);
        this.deliver({ forNet: { $type: 'net-chat-gone', chatId: b.chatId, reason: b.reason ?? null }, forCompat: null, kind: 'net' });
        break;
      case 'net.ghost': {
        mirrorKey(msg.t, b.ghostId);
        const old = st.ghosts[b.ghostId];
        const same = JSON.stringify(old) === JSON.stringify(b);
        st.ghosts[b.ghostId] = b;
        this.noteAvatar(b.avatar, conn);
        if (same) break;
        this.state.save('mirror');
        this.deliver({ forNet: translate.netGhost(b), forCompat: null, kind: 'net' });
        break;
      }
      case 'net.event':
        await this.onNetEvent(conn, b, early);
        break;
      case 'net.receipt': {
        // Ohne Zeit der Bridge gilt, wann sie sich meldete – die Geräte bekommen es vielleicht erst viel später. Im Netz selbst
        // gelesen (der Besitzer, etwa am WhatsApp-Handy): als „self“ und weckend wie ein gespiegeltes „gelesen“ ([mirrorRead]).
        // played (played.v1): genau diese Sprachnachricht abgespielt – weckt nicht; ältere Apps nehmen es als „gelesen bis …“.
        // opened (viewonce.v1, Bridge-Link 1.21): genau diese Einmal-Ansicht geöffnet (vom Besitzer: am Handy im Netz) – ebenso.
        const played = !!b.played && !b.delivered;
        const opened = !!b.opened && !b.delivered;
        const own = !b.delivered && b.reader === this.ownerIdFor(b.chatId);
        const wake = own && !played && !opened && this.wokeChats.delete(b.chatId);
        const reader = own ? 'self' : b.reader;
        const exact = { ...(played ? { played: true } : {}), ...(opened ? { opened: true } : {}) };
        this.deliver({
          forNet: { $type: 'net-rr', chatId: b.chatId, reader, upTo: b.upTo, at: b.at || Date.now(), delivered: !!b.delivered, ...exact },
          forCompat: null,
          wake,
          kind: 'net',
        });
        if (!played && !opened) this.compat.onReceipt(b);
        break;
      }
      case 'net.ack': {
        const ids = this.deliver({
          // „at“: Zustellungen nennen im Netz keine Zeit – die Nachrichteninfo zeigt, wann die Bridge sie meldete.
          forNet: { $type: 'net-ack', chatId: b.chatId, ok: !!b.ok, txn: b.txn ?? null, eventId: b.eventId ?? null, error: translate.netError(b.error), deliveredTo: b.deliveredTo || [], at: b.at || Date.now() },
          forCompat: null,
          kind: 'net',
        });
        this.trace.acked(b.txn, ids);
        this.compat.onAck(b);
        // Eigene Umfrage: Options-IDs („1“…„n“) auch unter der Ereignis-ID – für Stimmen und poll_results (pollresults.v1),
        // falls das Echo die Umfrage nicht mitbringt.
        if (b.ok && b.txn && b.eventId && !this.pollIds(b.eventId) && this.pollIds(b.txn)) this.rememberPoll(b.eventId, { options: this.pollIds(b.txn).map((id) => ({ id })) });
        break;
      }
      case 'net.backfill':
        await this.onBackfill(conn, b, early);
        break;
      default:
        break;
    }
  }

  /**
   * Was translate beim Senden über die Bridge conn wissen muss: kann sie Kontakte, Termine und Umfragen (rich.v1),
   * Linkvorschauen (preview.v1, an Text-Status statuspreview.v1), Alben (album.v1), Videonotizen (videonote.v1) bzw.
   * Erwähnungen (mentions.v1), Angaben zu Stickern (sticker.v1), Threads (thread.v1), Options-IDs der Umfragen, wie sie in
   * Fehlern heißt.
   * Maßgeblich ist ihr letztes hello – auch, solange sie gerade nicht verbunden ist.
   */
  sendOptions(conn) {
    const has = (f) => !!conn?.knows(f);
    return {
      // Ohne hello unbekannt (undefined): Umfragen gehen dann wie früher, Kontakte und Termine nicht.
      rich: conn?.hello ? has('rich.v1') : undefined,
      preview: has('preview.v1'),
      statusPreview: has('statuspreview.v1'),
      album: has('album.v1'),
      videoNote: has('videonote.v1'),
      // „Einmal ansehen“ senden (Bridge-Link 1.24); ob Netz und Chat es können, prüft netSend (viewOnceSendProblem).
      viewOnceSend: has('viewoncesend.v1'),
      mentions: has('mentions.v1'),
      sticker: has('sticker.v1'),
      thread: has('thread.v1'),
      pollIds: (id) => this.pollIds(id),
      title: conn ? `die ${conn.title}` : undefined,
    };
  }

  /** Options-IDs einer Umfrage merken (Ereignis-ID aus dem Netz bzw. txn einer eigenen); die ältesten fallen weg. */
  rememberPoll(id, poll) {
    const ids = (poll?.options || []).map((o) => String(o.id));
    if (!id || ids.length < 2) return;
    const polls = this.state.data.polls;
    if (JSON.stringify(polls[id]?.ids) === JSON.stringify(ids)) return;
    polls[id] = { ids, at: this.now() };
    const keys = Object.keys(polls);
    if (keys.length > MAX_POLLS) {
      keys.sort((a, b) => polls[a].at - polls[b].at);
      for (const k of keys.slice(0, keys.length - MAX_POLLS)) delete polls[k];
    }
    this.state.save('hot');
  }

  pollIds(id) {
    return this.state.data.polls[id]?.ids || null;
  }

  /**
   * NetEvent für die Geräte; prepared = vorbereitete Medienfelder (prepareMedia) oder null, previewImage = Bytes des
   * Vorschaubilds einer Linkvorschau (previewImage) oder null, conn = die Bridge, von der es kommt (Threads nur mit
   * thread.v1 – sonst ist replyTo die Antwort wie bisher und thread nur ein Hinweis der Bridge), emojiImages = Bilder eigener
   * Emoji (emoji.v1, Map URI → Bytes) oder null.
   */
  netEventPayload(ev, prepared = null, previewImage = null, conn = null, emojiImages = null) {
    if (ev.inner?.type === 'msg' && ev.inner.poll) {
      this.rememberPoll(ev.eventId, ev.inner.poll);
      if (ev.txn) this.rememberPoll(ev.txn, ev.inner.poll);
    }
    const { inner, notice, call } = translate.contentToPayload(ev, prepared, { pollIds: (id) => this.pollIds(id), previewImage, thread: !!conn?.knows('thread.v1'), emojiImages });
    return {
      $type: 'net-ev',
      chatId: ev.chatId,
      eventId: ev.eventId,
      sender: ev.sender,
      at: ev.at || 0,
      network: ev.network || '',
      login: ev.login ?? null,
      fromMe: !!ev.fromMe,
      txn: ev.txn ?? null,
      // Medien als Byte-String: Alle Apps mit Net*-Payloads lesen ihn (MediaBytesSerializer), er ist halb so groß.
      inner: inner ? payload.encodePayload(inner, payload.BYTE_STRINGS) : null,
      notice,
      silent: !!ev.silent,
      // Anruf im Netz (Bridge-Link 1.9, call.v1): ältere Apps überlesen das Feld und zeigen den Hinweis.
      call: call || null,
    };
  }

  /**
   * Erstes Ereignis dieses Anrufs (call.v1)? Nur daran hängt der Hinweis für ältere Apps – sie zeigen jeden Hinweis als
   * eigene Zeile, ein Anruf kommt aber in mehreren Zuständen.
   */
  firstCallEvent(chatId, callId) {
    const key = `${chatId}\u0000${callId}`;
    if (this.callsSeen.has(key)) return false;
    this.callsSeen.add(key);
    if (this.callsSeen.size > MAX_CALLS_SEEN) this.callsSeen.delete(this.callsSeen.values().next().value);
    return true;
  }

  /**
   * Was am Medium eines Netz-Ereignisses zu tun ist (P5), ohne etwas zu holen – für prefetch (beim Eintreffen) und
   * prepareMedia (der Reihe nach). null = kein Medium bzw. nur als Beschreibung (animierter Sticker in altem Format, Lottie
   * über LOTTIE_MAX); {sent} = Echo einer eigenen Sendung (die Felder, wie das Gerät sie schickte); sonst {m, meta, voice,
   * voiceFields, from, inline, sticker, max}. inline: Bild, Sticker bzw. Sprachnachricht bis 600 KiB (oder ohne Größe) – erst
   * versuchen, es in die Nachricht zu legen. sticker: StickerInfo (ohne id) bzw. null; Lottie (sticker.v1) wird immer ein
   * Datei-Angebot „sticker.json“. max: Grenze, wenn die Größe unbekannt ist (0 = UNKNOWN_SIZE_MAX).
   */
  mediaPlan(conn, ev, { backfill = false } = {}) {
    const c = ev.inner;
    const m = c && (c.type === 'msg' || c.type === 'story' || editWithMedia(conn, c)) ? c.media : null;
    if (!m?.uri) return null;
    // Echo einer eigenen Sendung: die Nachricht so, wie das Gerät sie geschickt hat – dieselbe Datei für alle Geräte.
    const sent = ev.fromMe && ev.txn ? this.sentMedia.get(ev.txn) : null;
    if (sent) return { sent: sentMediaFields(sent) };
    const mime = String(m.mime || '').toLowerCase();
    const kind = m.kind || 'file';
    const sticker = c.type === 'msg' ? translate.stickerInfo(c) : null;
    const lottie = !!sticker?.lottie;
    // Animierte Sticker in alten Formaten (ohne sticker.v1) und zu große Lottie: nur Beschreibung.
    if (translate.legacyAnimatedSticker(m, translate.isSticker(c))) return null;
    if (lottie && Number(m.size) > translate.LOTTIE_MAX) return null;
    // Sprachnachricht: was die Bridge so nennt; bei WhatsApp auch jedes Ogg-Audio (dort immer eine Sprachnachricht).
    const network = ev.network || this.networkOf(ev.chatId, conn);
    const voice = kind === 'audio' && (!!m.voice || (OGG_VOICE_NETWORKS.has(network) && mime.startsWith('audio/ogg')));
    // Bearbeitung (editmedia.v1): Fotos, Videos und Dateien – keine Sprachnachricht (translate.editMediaFields).
    if (c.type === 'edit' && (voice || kind === 'sticker')) return null;
    const from = conn?.name || null;
    // Sticker-Bilder auch als PNG/APNG bzw. GIF (Discord) in die Nachricht; Lottie nie.
    const picture = !lottie && (kind === 'image' || kind === 'sticker') && (/^image\/(jpeg|png|webp)/.test(mime) || (!!sticker && /^image\/(gif|apng)/.test(mime)));
    const meta = {
      uri: m.uri,
      name: lottie ? translate.LOTTIE_NAME : m.name || defaultMediaName(kind, mime),
      mime: lottie ? translate.LOTTIE_MIME : m.mime || defaultMime(kind),
      size: Number(m.size) || 0,
      width: m.w || 0,
      height: m.h || 0,
      durationMs: m.durationMs || 0,
      chatId: ev.chatId,
      // Bei einer Bearbeitung (editmedia.v1) die Nachricht, deren Medium es ist.
      eventId: c.type === 'edit' ? c.id : ev.eventId,
      bridge: from,
      // Status: Das Medium lebt beim Gateway nicht länger als im Netz (media.expire).
      expiresAt: c.type === 'story' ? (ev.at || this.now()) + translate.STORY_TTL_MS : null,
    };
    const voiceFields = voice ? { audioDurationMs: meta.durationMs, ...(m.waveform?.length ? { waveform: Buffer.from(m.waveform) } : {}) } : {};
    const inline = (picture || voice) && !backfill && (!meta.size || meta.size <= INLINE_MAX);
    return { m, meta, voice, voiceFields, from, inline, sticker, max: lottie ? translate.LOTTIE_MAX : 0 };
  }

  /**
   * Vorarbeit einer dauerhaften Nachricht (BridgeLink onPrepare), gleich beim Eintreffen: Medien eines Ereignisses bzw. die
   * Vorschaubilder eines Verlaufs holen. Vorher wartete jedes Ereignis nacheinander auf Inline-Abruf (bis 25 s),
   * Vorschaubild (10 s) und Linkvorschau (10 s) – und alle folgenden Ereignisse der Bridge mit. null = nichts zu holen;
   * sonst ein Promise auf das, was onNetEvent bzw. onBackfill dann verwenden (Fehler stehen darin, es scheitert nie).
   */
  prefetch(conn, msg) {
    if (msg?.t === 'net.event') return this.prefetchEvent(conn, msg.b || {});
    if (msg?.t === 'net.backfill') return this.prefetchBackfill(conn, msg.b || {});
    return null;
  }

  /**
   * Abrufe eines Ereignisses, gleichzeitig: Medium inline (bzw. ohne Größe ganz), Vorschaubild des Mediums, Bild der
   * Linkvorschau. null = nichts zu holen, sonst ein Promise auf {inline?, file?, thumb?, preview?} – je ein Promise: inline
   * und file auf {ok, value | error}, thumb und preview auf Bytes bzw. null; SKIPPED = nicht geholt (inline hat gereicht).
   */
  prefetchEvent(conn, ev) {
    if (ev.inner?.type === 'story' && this.storyLeft(ev) <= 0 && !(ev.fromMe && ev.txn)) return null;
    const f = {};
    const plan = this.mediaPlan(conn, ev);
    if (plan && !('sent' in plan)) {
      if (plan.inline) f.inline = settle(this.fetchInline(plan));
      // Erst wenn es nicht in die Nachricht kommt: ohne Größe ganz holen, Vorschaubild fürs Angebot.
      const notInline = f.inline ? f.inline.then((r) => (r.ok ? null : r.error)) : Promise.resolve(NOT_INLINE);
      if (!plan.meta.size) f.file = notInline.then((err) => (err === null || err?.code === 'media_expired' ? SKIPPED : settle(this.fetchUnsized(plan))));
      if (plan.m.thumb) f.thumb = notInline.then((err) => (err === null ? SKIPPED : this.thumbnail(conn, plan.m)));
    }
    if (this.previewSource(ev)) f.preview = this.previewImage(conn, ev);
    const emoji = translate.emojiUris(ev.inner);
    if (emoji.length) f.emoji = this.emojiImages(conn, emoji);
    const all = Object.values(f);
    return all.length ? Promise.all(all).then(() => f) : null;
  }

  /**
   * Vorschaubilder eines Verlaufs, höchstens BACKFILL_THUMBS gleichzeitig (vorher eins nach dem anderen). null = keine,
   * sonst ein Promise auf eine Liste wie b.events: je Ereignis {thumb} bzw. null.
   */
  prefetchBackfill(conn, b) {
    const events = Array.isArray(b.events) ? b.events : [];
    const limit = limiter(BACKFILL_THUMBS);
    const out = events.map((ev) => {
      if (!ev || typeof ev !== 'object') return null;
      const f = {};
      // Im Verlauf wird alles ein Angebot auf Abruf (ohne Größe: Beschreibung) – nur dessen Vorschaubild jetzt holen.
      const plan = this.mediaPlan(conn, ev, { backfill: true });
      if (plan && !('sent' in plan) && plan.meta.size && plan.m.thumb) f.thumb = limit(() => this.thumbnail(conn, plan.m));
      // Bilder eigener Emoji (emoji.v1): klein und je URI zwischengespeichert – auch im Verlauf.
      const emoji = translate.emojiUris(ev.inner);
      if (emoji.length) f.emoji = limit(() => this.emojiImages(conn, emoji));
      // Bild einer Einladung in eine Gruppe (groupinvite.v1): klein, auch im Verlauf (Linkvorschauen kommen dort ohne Bild).
      if (this.inviteSource(ev)) f.invite = limit(() => this.previewImage(conn, ev));
      return Object.keys(f).length ? f : null;
    });
    const all = out.filter(Boolean).flatMap((f) => Object.values(f));
    return all.length ? Promise.all(all).then(() => out) : null;
  }

  /**
   * Bilder eigener Emoji (emoji.v1) bei der Bridge conn holen: Map URI → Bytes für die, die gingen (PNG/APNG, GIF, WebP, JPEG
   * bis EMOJI_IMAGE_MAX), höchstens EMOJI_PER_EVENT verschiedene. Zwischengespeichert je Bridge und URI; was scheiterte, wird
   * EMOJI_FAIL_TTL_MS nicht erneut versucht. Scheitert nie.
   */
  async emojiImages(conn, uris) {
    const out = new Map();
    const bridge = conn?.name || null;
    await Promise.all(uris.slice(0, EMOJI_PER_EVENT).map(async (uri) => {
      const key = `${bridge}\u0000${uri}`;
      const hit = this.emojiCache.get(key);
      if (hit?.bytes) {
        out.set(uri, hit.bytes);
        return;
      }
      if (hit && this.now() - hit.failedAt < EMOJI_FAIL_TTL_MS) return;
      let entry;
      try {
        const { bytes } = await this.media.fetchBytes(uri, { max: EMOJI_IMAGE_MAX, timeoutMs: THUMB_FETCH_MS, totalMs: THUMB_FETCH_MS, bridge });
        const b = Buffer.from(bytes || []);
        const mime = sniffImage(b);
        // sniffImage kennt JPEG nur als Rückfall – das prüfen hier die ersten Bytes.
        const ok = b.length && (mime !== 'image/jpeg' || (b[0] === 0xff && b[1] === 0xd8));
        entry = ok ? { bytes: b } : { failedAt: this.now() };
        if (!ok) this.log(`Emoji-Bild ${uri.slice(-12)} ist kein Bild`);
      } catch (err) {
        this.log(`Emoji-Bild ${uri.slice(-12)} nicht geholt: ${err.message}`);
        entry = { failedAt: this.now() };
      }
      this.emojiCache.delete(key);
      this.emojiCache.set(key, entry);
      if (this.emojiCache.size > EMOJI_CACHE) this.emojiCache.delete(this.emojiCache.keys().next().value);
      if (entry.bytes) out.set(uri, entry.bytes);
    }));
    return out;
  }

  /** Restlaufzeit eines Status (24 h ab der Zeit des Netzes). */
  storyLeft(ev) {
    return (ev.at || this.now()) + translate.STORY_TTL_MS - this.now();
  }

  async fetchInline(plan) {
    const delays = this.o.inlineRetryMs ?? INLINE_RETRY_MS;
    const until = this.now() + INLINE_FETCH_MS;
    for (let i = 0; ; i++) {
      const left = Math.max(1000, until - this.now());
      try {
        return await this.media.fetchBytes(plan.m.uri, { max: INLINE_MAX, timeoutMs: left, totalMs: left, bridge: plan.from });
      } catch (err) {
        // Nur „unbekannt“ (die Nachricht ist bei der Bridge vielleicht noch nicht gespeichert) – sonst gleich als Datei-Angebot.
        if (err?.code !== 'no_such_event' || i >= delays.length) throw err;
        await new Promise((resolve) => setTimeout(resolve, delays[i]));
      }
    }
  }

  /** Medium ohne Größe ganz holen – blockweise auf die Platte, bis UNKNOWN_SIZE_MAX bzw. plan.max (media.fetchToStore). */
  fetchUnsized(plan) {
    return this.media.fetchToStore(plan.meta, { max: plan.max || this.o.unknownSizeMax || UNKNOWN_SIZE_MAX, timeoutMs: UNKNOWN_FETCH_IDLE_MS, totalMs: UNKNOWN_FETCH_TOTAL_MS, bridge: plan.from });
  }

  /**
   * Medium eines Netz-Ereignisses vorbereiten (P5): Bilder, Sticker und Sprachnachrichten bis 600 KiB legt das Gateway in
   * die Nachricht; alles andere – und im Verlauf alles – wird ein Datei-Angebot, geladen erst, wenn ein Gerät es annimmt.
   * null = als Beschreibung (kein Medium, animierter Sticker, Größe unbekannt im Verlauf). fetched: was prefetch schon
   * geholt hat; was fehlt, holt es jetzt. Sticker tragen dazu sticker (StickerInfo) – mit id (SHA-256), wenn das Gateway das
   * Medium geholt hat, auch wenn es dann doch als Angebot geht (zu groß für den Umschlag).
   */
  async prepareMedia(conn, ev, { backfill = false, fetched = null } = {}) {
    const plan = this.mediaPlan(conn, ev, { backfill });
    if (!plan) return null;
    if ('sent' in plan) return plan.sent;
    const { m, meta, voice, voiceFields } = plan;
    const f = fetched || {};
    let expired = null;
    // Sticker: Angaben samt id, sobald das Gateway die Bytes hat (inline bzw. vom Inline-Versuch der Vorarbeit).
    const sticker = async (bytes = null) => {
      if (!plan.sticker) return {};
      if (!bytes && f.inline) {
        const r = await f.inline;
        if (r.ok) bytes = r.value.bytes;
      }
      return { sticker: translate.stickerWithBytes(plan.sticker, bytes) };
    };
    if (plan.inline) {
      const r = await (f.inline || settle(this.fetchInline(plan)));
      if (r.ok) {
        const { bytes } = r.value;
        if (voice) return { audio: bytes, ...voiceFields };
        return { image: bytes, imageWidth: meta.width, imageHeight: meta.height, ...(await sticker(bytes)) };
      }
      this.log(`Medium ${ev.eventId.slice(0, 10)} nicht inline (${r.error.code}: ${r.error.message}) – als Datei-Angebot`);
      if (r.error.code === 'media_expired') expired = { code: r.error.code, message: r.error.message, retryable: false };
    }
    if (!meta.size) {
      // Ohne Größe kein Angebot auf Abruf (die Blöcke stehen im Angebot): im Verlauf als Beschreibung, sonst ganz holen.
      if (backfill || expired) return null;
      let r = f.file ? await f.file : SKIPPED;
      if (r === SKIPPED) r = await settle(this.fetchUnsized(plan));
      if (!r.ok) {
        this.log(`Medium ${ev.eventId.slice(0, 10)} ohne Größe nicht geholt: ${r.error.message}`);
        return null;
      }
      const file = offerOf(r.value, await this.takeThumb(f, conn, m));
      // Lottie immer als „sticker.json“ mit application/x-lottie+json, auch wenn die Bridge beim Abruf etwas anderes nennt.
      if (plan.sticker?.lottie) Object.assign(file, { name: meta.name, mime: meta.mime });
      return { file, ...voiceFields, ...(await sticker()) };
    }
    const offer = this.media.offerRemote(meta, await this.takeThumb(f, conn, m));
    if (expired) {
      const e = this.media.entry(Buffer.from(offer.fileId).toString('hex'));
      e.state = 'expired';
      e.error = expired;
      this.media.save();
    }
    return { file: offer, ...voiceFields, ...(await sticker()) };
  }

  /** Vorschaubild eines Mediums aus der Vorarbeit, sonst jetzt holen. */
  async takeThumb(f, conn, m) {
    if (!m.thumb) return null;
    const t = f.thumb ? await f.thumb : SKIPPED;
    return t === SKIPPED ? this.thumbnail(conn, m) : t;
  }

  /**
   * URI des Bilds einer Linkvorschau (an Nachrichten und Status ohne Medium) oder – seit Bridge-Link 1.28 (groupinvite.v1) – des
   * Vorschaubilds einer Einladung in eine Gruppe (Nachricht ohne Medium und ohne Linkvorschau), sonst null.
   */
  previewSource(ev) {
    const type = ev.inner?.type;
    const pv = (type === 'msg' || type === 'story') && !ev.inner.media ? ev.inner.preview : null;
    return pv?.image || this.inviteSource(ev);
  }

  /** URI des Vorschaubilds einer Einladung in eine Gruppe (groupinvite.v1) oder null. */
  inviteSource(ev) {
    const c = ev?.inner;
    const thumb = c?.type === 'msg' && !c.media && !c.preview ? c.groupInvite?.thumb : null;
    return typeof thumb === 'string' && thumb ? thumb : null;
  }

  /**
   * Vorschaubild einer Linkvorschau (preview.v1 bzw. an Text-Status statuspreview.v1; JPEG aus dem Blob-Speicher der Bridge,
   * bei WhatsApp das Vorschaubild der Nachricht) oder null. Die App verkleinert es selbst.
   */
  async previewImage(conn, ev) {
    const uri = this.previewSource(ev);
    if (!uri) return null;
    try {
      const { bytes } = await this.media.fetchBytes(uri, { max: THUMB_MAX, timeoutMs: THUMB_FETCH_MS, totalMs: THUMB_FETCH_MS, bridge: conn?.name || null });
      return bytes.length && /^image\/(jpeg|png|webp)$/.test(sniffImage(bytes)) ? bytes : null;
    } catch (err) {
      this.log(`Vorschaubild von ${String(ev.eventId).slice(0, 10)} nicht geholt: ${err.message}`);
      return null;
    }
  }

  /** Vorschaubild eines Mediums (klein, aus dem Blob-Speicher der Bridge conn) oder null. */
  async thumbnail(conn, m) {
    if (!m.thumb) return null;
    try {
      const { bytes } = await this.media.fetchBytes(m.thumb, { max: THUMB_MAX, timeoutMs: THUMB_FETCH_MS, totalMs: THUMB_FETCH_MS, bridge: conn?.name || null });
      return bytes.length ? bytes : null;
    } catch {
      return null;
    }
  }

  /** Netz-Ereignis an die Geräte; fetched: Vorarbeit von prefetch (sonst werden die Abrufe jetzt gleichzeitig gemacht). */
  async onNetEvent(conn, ev, fetched = null) {
    const status = st(this).chats[ev.chatId]?.kind === 'status';
    const silent = !!ev.silent || status;
    // Status leben 24 h ab der Zeit des Netzes: abgelaufene gar nicht erst, sonst nur so lange wie der Status. Das Echo eines
    // eigenen Status (txn) kommt trotzdem – es verknüpft ihn; ein eigener vom Handy (status.own, ohne txn) nicht.
    let ttl = envelope.TTL_MS;
    if (ev.inner?.type === 'story') {
      const left = this.storyLeft(ev);
      if (left <= 0 && !(ev.fromMe && ev.txn)) {
        this.log(`Status ${String(ev.eventId).slice(0, 10)} schon abgelaufen – nicht zugestellt`);
        return;
      }
      ttl = Math.min(envelope.TTL_MS, Math.max(STORY_MIN_TTL_MS, left));
    }
    let f = fetched;
    if (!f) {
      try {
        f = await this.prefetchEvent(conn, ev);
      } catch (err) {
        this.log(`Medien von ${String(ev.eventId).slice(0, 10)}: ${err.message}`);
      }
    }
    f ??= {};
    let prepared = null;
    try {
      prepared = await this.prepareMedia(conn, ev, { fetched: f });
    } catch (err) {
      this.log(`Medium von ${String(ev.eventId).slice(0, 10)}: ${err.message} – als Beschreibung`);
    }
    const previewImage = f.preview ? await f.preview : null;
    let emojiImages = f.emoji ? await f.emoji : null;
    let p = this.netEventPayload(ev, prepared, previewImage, conn, emojiImages);
    // p.inner fehlt, wenn sich das vorbereitete Medium nicht abbilden ließ (etwa ein Status mit Sprachnachricht: Hinweis).
    if (prepared && p.inner && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE) {
      // Zu groß für einen Umschlag (Bild am Rand der Grenze): als Datei-Angebot.
      try {
        prepared = await this.prepareMedia(conn, ev, { backfill: true, fetched: f });
      } catch {
        prepared = null;
      }
      p = this.netEventPayload(ev, prepared, previewImage, conn, emojiImages);
    }
    // Die Linkvorschau notfalls ohne Bild, dann die eigenen Emoji ohne Bilder (der Kurzname steht im Text).
    if (previewImage && p.inner && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE) p = this.netEventPayload(ev, prepared, null, conn, emojiImages);
    if (emojiImages && p.inner && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE) {
      emojiImages = null;
      p = this.netEventPayload(ev, prepared, null, conn);
    }
    // Im Status-Chat ist alles still – auch wenn die Bridge es nicht eigens sagt.
    if (silent) p.silent = true;
    if (p.call && !this.firstCallEvent(p.chatId, p.call.id)) p.notice = null;
    const wake = !silent && !ev.fromMe;
    if (wake) this.wokeChats.add(p.chatId);
    this.deliver({ forNet: p, forCompat: null, wake, ttl, kind: status ? 'status' : 'net' });
    this.compat.onEvent(ev, silent);
  }

  /** Verlauf eines Chats (net.backfill); fetched: Vorschaubilder von prefetch (sonst jetzt, höchstens 4 gleichzeitig). */
  async onBackfill(conn, b, fetched = null) {
    const list = Array.isArray(b.events) ? b.events : [];
    let thumbs = fetched;
    if (!thumbs) {
      try {
        thumbs = await this.prefetchBackfill(conn, b);
      } catch {
        thumbs = null;
      }
    }
    const events = [];
    for (const [i, ev] of list.entries()) {
      let prepared = null;
      try {
        // Im Verlauf nichts sofort holen: alles wird ein Angebot auf Abruf, damit WhatsApp nicht alles auf einmal zieht.
        // Linkvorschauen kommen dort ohne Bild.
        prepared = await this.prepareMedia(conn, ev, { backfill: true, fetched: thumbs?.[i] || null });
      } catch {
        prepared = null;
      }
      // Bilder eigener Emoji (emoji.v1) aus der Vorarbeit bzw. jetzt (klein, zwischengespeichert).
      let emojiImages = null;
      if (thumbs?.[i]?.emoji) emojiImages = await thumbs[i].emoji;
      else if (!thumbs && translate.emojiUris(ev?.inner).length) emojiImages = await this.emojiImages(conn, translate.emojiUris(ev.inner));
      // Bild einer Einladung (groupinvite.v1) aus der Vorarbeit bzw. jetzt.
      let inviteImage = null;
      if (thumbs?.[i]?.invite) inviteImage = await thumbs[i].invite;
      else if (!thumbs && this.inviteSource(ev)) inviteImage = await this.previewImage(conn, ev);
      let p = this.netEventPayload(ev, prepared, inviteImage, conn, emojiImages);
      // Zu groß für einen Umschlag: erst ohne Bild der Einladung, dann ohne Emoji-Bilder, zuletzt ohne Medium – wie bei neuen
      // Nachrichten (onNetEvent). Ein einziges solches Ereignis ließ sonst den ganzen Verlaufsblock ausfallen.
      const tooBig = () => p.inner && envelope.sealedSize(p.inner.length + 1024) > envelope.MAX_SIZE;
      if (inviteImage && tooBig()) p = this.netEventPayload(ev, prepared, null, conn, emojiImages);
      if (emojiImages && tooBig()) p = this.netEventPayload(ev, prepared, null, conn);
      if (prepared && tooBig()) p = this.netEventPayload(ev, null, null, conn);
      if (tooBig()) {
        this.log(`Verlauf: ${String(ev?.eventId).slice(0, 10)} ist zu groß für einen Umschlag – ausgelassen`);
        continue;
      }
      events.push(p);
    }
    if (b.forward) this.noteSync(b.chatId, events.length, !b.more, conn?.name);
    // In Stücke teilen, damit ein Umschlag nicht zu groß wird; der Verlauf weckt nie.
    let chunk = [];
    let size = 0;
    const flush = (more) => {
      if (!chunk.length && !more) return;
      this.deliver({ forNet: { $type: 'net-bf', chatId: b.chatId, events: chunk, forward: !!b.forward, more }, forCompat: null, kind: 'backfill' });
      chunk = [];
      size = 0;
    };
    for (const e of events) {
      const n = (e.inner?.length || 0) + 300;
      if (size + n > BACKFILL_BUDGET && chunk.length) flush(true);
      chunk.push(e);
      size += n;
    }
    if (chunk.length) flush(!!b.more);
  }

  /**
   * Verlauf eines Chats kam an: Fortschritt merken und – höchstens alle 2 s – als NetSync an die verbundenen Geräte („Verlauf
   * wird übertragen … 12 von 40 Chats“). Ohne neuen Verlauf für 20 s gilt die Übertragung als fertig (active: false).
   * [bridge] = Name der Bridge: Gezählt werden nur die Chats der Bridges, die gerade Verlauf schicken – sonst stünde nach dem
   * Neuabgleich einer Bridge „1 von 190“ (alle Chats aller Netze).
   */
  noteSync(chatId, messages, done, bridge = null) {
    const s = this.sync;
    const now = this.now();
    if (!s.active) {
      s.chats.clear();
      s.done.clear();
      s.bridges.clear();
      s.messages = 0;
      s.active = true;
      s.sentAt = 0;
    }
    s.chats.add(chatId);
    if (bridge != null) s.bridges.add(bridge);
    if (done) s.done.add(chatId);
    s.messages += messages;
    s.lastAt = now;
    if (now - s.sentAt >= SYNC_EVERY_MS) this.sendSync();
    clearTimeout(s.timer);
    s.timer = setTimeout(() => this.syncIdle(), this.o.syncIdleMs || SYNC_IDLE_MS);
    s.timer.unref?.();
  }

  syncIdle() {
    const s = this.sync;
    if (!s.active) return;
    if (this.now() - s.lastAt < (this.o.syncIdleMs || SYNC_IDLE_MS)) {
      s.timer = setTimeout(() => this.syncIdle(), this.o.syncIdleMs || SYNC_IDLE_MS);
      s.timer.unref?.();
      return;
    }
    s.active = false;
    this.sendSync();
  }

  sendSync(only = null) {
    const s = this.sync;
    s.sentAt = this.now();
    const ofSync = (id) => !this.bridges.multi || !s.bridges.size || s.bridges.has(this.bridges.forChat(id)?.name);
    const visible = Object.entries(this.state.data.chats).filter(([id, c]) => c.kind !== 'status' && c.kind !== 'space' && ofSync(id)).length;
    const p = { $type: 'net-sync', active: s.active, chats: Math.max(visible, s.chats.size), chatsDone: s.done.size, messages: s.messages, at: s.sentAt };
    const connected = only || this.owner.devices().filter((d) => this.peers.hasSession(d) && this.speaksNet(d));
    if (connected.length) this.deliver({ forNet: p, forCompat: null, only: connected, ttl: SHORT_TTL_MS, kind: 'sync' });
  }

  onBridgeVolatile(conn, msg) {
    this.bridges.mapIn(conn, msg);
    const b = msg.b || {};
    const connected = this.owner.devices().filter((d) => this.peers.hasSession(d) && this.speaksNet(d));
    if (msg.t === 'net.login') {
      // Der Vorgang gehört zu dieser Bridge (net-login-submit/-cancel gehen an sie).
      if (b.process != null) this.bridges.noteProcess(conn, b.process, b.type);
      if (connected.length) this.deliver({ forNet: translate.netLoginStep(b), forCompat: null, only: connected, ttl: LOGIN_TTL_MS, kind: 'login' });
      this.compat.onLoginStep(b);
    } else if (msg.t === 'net.typing') {
      const body = payload.encodeClass('NetSignal', { chatId: b.chatId, typing: !!b.typing, user: b.user ?? null, recording: !!b.recording, timeoutMs: b.timeoutMs || 0 });
      for (const d of connected) this.peers.send(d, FrameType.NET_SIGNAL, body);
    } else if (msg.t === 'net.presence') {
      const p = translate.netPresence(b, this.now());
      if (!p) return;
      this.rememberPresence(p);
      // Nur an verbundene Geräte: Der Online-Status weckt nie und wird für schlafende Geräte nicht aufgehoben.
      const body = payload.encodeClass('NetPresence', p);
      for (const d of connected) this.peers.send(d, FrameType.NET_PRESENCE, body);
    }
  }

  // ---------------------------------------------------------------- Online-Status (Bridge-Link 1.4, presence.v1)

  /**
   * NET_WATCH eines Geräts: In diesem Netz-Chat schaut gerade jemand hin (App im Vordergrund mit offenem Chat bzw.
   * Computer-Fenster fokussiert; alle 30 s wiederholt) bzw. nicht mehr. Über alle Geräte zusammengefasst wird daraus
   * net.cmd presence: active beim ersten Gerät und alle WATCH_REFRESH_MS, solange eins hinschaut; false beim letzten.
   */
  onWatch(device, chatId, watching) {
    const chat = typeof chatId === 'string' ? this.state.data.chats[chatId] : null;
    if (!chat) return;
    let devices = this.watching.get(chatId);
    if (watching) {
      const first = !devices || devices.size === 0;
      const fresh = !devices?.has(device);
      if (!devices) this.watching.set(chatId, (devices = new Map()));
      devices.set(device, this.now() + WATCH_TTL_MS);
      if (first) this.presenceToBridge(chatId, true);
      // Schaut schon ein anderes Gerät hin, schickt die Bridge den bekannten Stand nicht noch einmal – das Gateway schon.
      else if (fresh) this.sendCachedPresence(device, chat);
      this.scheduleWatchRefresh();
    } else if (devices?.delete(device) && devices.size === 0) {
      this.watching.delete(chatId);
      this.presenceToBridge(chatId, false);
    }
  }

  /** Verbindung zu einem Gerät weg: Es schaut nirgends mehr hin. */
  dropWatches(device) {
    for (const [chatId, devices] of this.watching) {
      if (devices.delete(device) && devices.size === 0) {
        this.watching.delete(chatId);
        this.presenceToBridge(chatId, false);
      }
    }
  }

  scheduleWatchRefresh() {
    if (this.watchTimer) return;
    this.watchTimer = setInterval(() => this.refreshWatches(), WATCH_REFRESH_MS);
    this.watchTimer.unref?.();
  }

  /** Abgelaufenes Hinschauen beenden, den Rest bei der Bridge auffrischen. */
  refreshWatches() {
    const now = this.now();
    for (const [chatId, devices] of this.watching) {
      for (const [d, until] of devices) if (until <= now || !this.peers.hasSession(d)) devices.delete(d);
      if (devices.size === 0) {
        this.watching.delete(chatId);
        this.presenceToBridge(chatId, false);
      } else {
        this.presenceToBridge(chatId, true);
      }
    }
    if (this.watching.size === 0 && this.watchTimer) {
      clearInterval(this.watchTimer);
      this.watchTimer = null;
    }
  }

  /** net.cmd presence – nur an die Bridge des Chats, und nur, wenn sie presence.v1 kann. */
  presenceToBridge(chatId, active) {
    const conn = this.bridges.forChat(chatId);
    if (!conn?.has('presence.v1')) return;
    this.requestVia(conn, 'net.cmd', { cmd: 'presence', args: { chatId, active } }).then(
      () => {
        conn.presenceError = null;
      },
      (err) => {
        // Einmal je Fehlerart melden, nicht alle 30 s.
        if (conn.presenceError === err.code) return;
        conn.presenceError = err.code;
        this.log(`${conn.title}: Online-Status (${active ? 'an' : 'aus'}) fehlgeschlagen: ${err.message}`);
      },
    );
  }

  rememberPresence(p) {
    this.presence.delete(p.ghostId);
    this.presence.set(p.ghostId, { ...p, receivedAt: this.now() });
    if (this.presence.size > MAX_PRESENCE_CACHE) this.presence.delete(this.presence.keys().next().value);
  }

  /** Alle frischen Online-Stände an ein eben verbundenes Gerät (Matrix meldet sie laufend, nicht nur auf Abo). */
  sendAllCachedPresence(s) {
    const now = this.now();
    for (const p of this.presence.values()) {
      if (now - p.receivedAt > PRESENCE_CACHE_MS) continue;
      const { receivedAt, ...body } = p;
      s.send(FrameType.NET_PRESENCE, payload.encodeClass('NetPresence', body));
    }
  }

  /** Den zuletzt gemeldeten Online-Status des Gegenübers eines Einzelchats an ein Gerät (falls frisch genug). */
  sendCachedPresence(device, chat) {
    const p = chat?.dmWith ? this.presence.get(chat.dmWith) : null;
    if (!p || this.now() - p.receivedAt > PRESENCE_CACHE_MS) return;
    const { receivedAt, ...body } = p;
    this.peers.send(device, FrameType.NET_PRESENCE, payload.encodeClass('NetPresence', body));
  }

  // ---------------------------------------------------------------- Aufräumen, Zustand

  sweep() {
    const gone = this.queue.sweep();
    if (gone.length) this.log(`${gone.length} Umschläge abgelaufen`);
    this.seen.sweep();
    const now = this.now();
    for (const [id, h] of Object.entries(this.state.data.held)) {
      if (h.expiresAt > now) continue;
      delete this.state.data.held[id];
      this.state.save('hot');
    }
    this.compat.sweep();
    for (const id of this.handed.keys()) if (!this.queue.entry(id)) this.handed.delete(id);
    // Schlafende Geräte mit Weckendem: erneut wecken (Waker begrenzt auf 30 s, Übergebenes nur nach REWAKE_MS).
    for (const d of this.owner.devices()) if (!this.peers.hasSession(d)) this.wake(d);
    for (const [txn, o] of Object.entries(this.state.data.outbox)) {
      // Für eine Bridge, die nicht mehr eingerichtet ist: nach UPLOAD_DEADLINE_MS aufgeben (sonst läge sie ewig).
      if (o.bridge && !this.bridges.get(o.bridge) && now - (o.at || 0) > UPLOAD_DEADLINE_MS) {
        delete this.state.data.outbox[txn];
        this.state.save('hot');
        const error = { code: 'network_error', message: `Bridge „${o.bridge}“ ist nicht mehr eingerichtet`, retryable: false };
        this.deliver({ forNet: { $type: 'net-ack', chatId: o.chatId, ok: false, txn, error }, forCompat: null });
        this.compat.onSendFailed(txn, error);
        continue;
      }
      this.trySend(txn);
    }
    this.sentMedia.sweep(SENT_MEDIA_TTL_MS);
    // Medien-Speicher: Ablauf und Größe alle zehn Minuten.
    if (++this.sweeps % 10 === 0) this.media.sweep();
  }

  status() {
    const st = this.state.data;
    const primary = this.bridges.primary;
    return {
      version: VERSION,
      key: this.myKey,
      name: this.name,
      ...(this.o.tenant ? { tenant: this.o.tenant.id } : {}),
      owner: this.owner.account,
      devices: this.owner.devices().map((d) => ({
        key: d,
        connected: this.peers.hasSession(d),
        net: this.speaksNet(d),
        push: !!this.owner.info(d)?.push,
        queued: this.queue.count(d),
        lastSeen: this.owner.info(d)?.lastSeen || 0,
      })),
      listVersion: this.owner.listVersion,
      revoked: this.owner.data.revoked.length,
      // Die erste (bzw. einzige) Bridge wie früher; alle unter bridges.
      bridge: { connected: !!primary?.connected, version: primary?.hello?.version || null, instance: primary?.data.link.instance || '', lastSeq: primary?.data.link.lastSeq || 0 },
      bridges: this.bridges.list.map((c) => ({
        name: c.name,
        label: c.label,
        socket: c.socketPath,
        connected: c.connected,
        version: c.hello?.version || null,
        networks: c.networks.map((n) => n.id),
        features: c.hello?.features || [],
        instance: c.data.link.instance,
        lastSeq: c.data.link.lastSeq,
        logins: this.bridges.loginsOf(c).length,
        chats: Object.values(st.origin.chats).filter((n) => n === c.name).length,
        aliases: Object.keys(st.aliases[c.name] || {}).length,
        unreachable: c.downNotified,
        ...(c.sleeping ? { sleeping: true } : {}),
      })),
      logins: Object.values(st.logins).map((l) => ({ login: l.login, network: l.network, state: l.state, remoteName: l.remoteName, bridge: this.bridges.forLogin(l.login)?.name || null })),
      chats: Object.keys(st.chats).length,
      ghosts: Object.keys(st.ghosts).length,
      compat: this.compat.enabled,
      media: this.media.stats(),
      pairing: this.pairing.active,
      watching: this.watching.size,
      peers: this.peers.stats(),
      wake: this.waker.counts,
      calls: this.calls.stats(),
      ...(this.o.proxy ? { proxy: proxyUrl(this.o.proxy) } : {}),
    };
  }
}

function st(g) {
  return g.state.data;
}

/**
 * Schlüssel eines Eintrags im Spiegel (Login, Chat-ID, Ghost-ID): muss ein Text sein – sonst stünde der Eintrag unter
 * „undefined“ im Spiegel und fehlte der App das Pflichtfeld. Wirft TypeError (der Bridge-Link überspringt die Nachricht).
 */
function mirrorKey(t, id) {
  if (typeof id !== 'string' || !id) throw new TypeError(`${t} ohne ID`);
}

function nonEmpty(map) {
  return map && Object.keys(map).length ? map : undefined;
}

function stripUndefined(obj) {
  return Object.fromEntries(Object.entries(obj).filter(([, v]) => v !== undefined && v !== null));
}

/** Vorarbeit (prefetchEvent): nicht geholt, weil es nicht gebraucht wurde – wird es doch gebraucht, jetzt holen. */
const SKIPPED = Symbol('nicht geholt');
/** Kein Inline-Versuch (das Medium kommt nicht in die Nachricht). */
const NOT_INLINE = Symbol('nicht inline');

/** Promise → {ok: true, value} bzw. {ok: false, error}; scheitert nie (für Abrufe, deren Fehler später zählen). */
function settle(p) {
  return Promise.resolve(p).then(
    (value) => ({ ok: true, value }),
    (error) => ({ ok: false, error }),
  );
}

/** Höchstens n Aufgaben gleichzeitig: limit(() => Promise) reiht ein, in der Reihenfolge des Aufrufs. */
function limiter(n) {
  let active = 0;
  const waiting = [];
  const next = () => {
    while (active < n && waiting.length) {
      const { fn, resolve, reject } = waiting.shift();
      active++;
      Promise.resolve()
        .then(fn)
        .then(resolve, reject)
        .finally(() => {
          active--;
          next();
        });
    }
  };
  return (fn) =>
    new Promise((resolve, reject) => {
      waiting.push({ fn, resolve, reject });
      next();
    });
}

/** Bildformat an den ersten Bytes (die App schickt Fotos als JPEG, Sticker bzw. Bildschirmfotos auch als PNG/WebP). */
function sniffImage(bytes) {
  const b = Buffer.from(bytes || []);
  if (b.length >= 3 && b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff) return 'image/jpeg';
  if (b.length >= 8 && b.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return 'image/png';
  if (b.length >= 12 && b.subarray(0, 4).toString('latin1') === 'RIFF' && b.subarray(8, 12).toString('latin1') === 'WEBP') return 'image/webp';
  if (b.length >= 6 && b.subarray(0, 3).toString('latin1') === 'GIF') return 'image/gif';
  return 'image/jpeg';
}

function extOf(mime) {
  return { 'image/jpeg': '.jpg', 'image/png': '.png', 'image/webp': '.webp', 'image/gif': '.gif', 'video/mp4': '.mp4', 'audio/ogg': '.ogg' }[String(mime).split(';')[0]] || '';
}

function defaultMime(kind) {
  return { image: 'image/jpeg', sticker: 'image/webp', video: 'video/mp4', audio: 'audio/ogg' }[kind] || 'application/octet-stream';
}

/** Dateiname, wenn das Netz keinen nennt. */
function defaultMediaName(kind, mime) {
  const ext = extOf(mime) || extOf(defaultMime(kind));
  return { image: 'Bild', sticker: 'Sticker', video: 'Video', audio: 'Audio' }[kind] ? `${{ image: 'Bild', sticker: 'Sticker', video: 'Video', audio: 'Audio' }[kind]}${ext}` : `Datei${ext}`;
}

/**
 * Bearbeitung mit neuem Medium (Bridge-Link 1.22, editmedia.v1): etwa die HD-Fassung, die WhatsApp nach einem Foto schickt. Nur von
 * einer Bridge, die das Feature nennt – vorher trug jede Bearbeitung eines Mediums dessen URI, auch ohne neues Medium.
 */
function editWithMedia(conn, c) {
  return c.type === 'edit' && !!c.id && !!c.media && !c.sticker && !c.viewOnce && !!conn?.knows?.('editmedia.v1');
}

/**
 * Medienfelder der Nachricht, wie das eigene Gerät sie geschickt hat (für das Echo an die anderen eigenen Geräte). Bei
 * „Einmal ansehen“ (viewoncesend.v1) das Medium aus viewOnce – das Echo der Bridge trägt viewOnce, translate.viewOncePayload
 * legt es wieder dorthin.
 */
function sentMediaFields(sent) {
  try {
    const m = translate.viewOnceSource(payload.decodePayload(Buffer.from(sent.inner, 'base64')));
    const out = {};
    // Nachricht bzw. Status (width, height, durationMs).
    // sticker: Andere eigene Geräte sehen einen Sticker, wie das Gerät ihn schickte – auch wenn das Netz ein Bild bekam.
    for (const k of ['image', 'imageWidth', 'imageHeight', 'audio', 'audioDurationMs', 'waveform', 'file', 'width', 'height', 'durationMs', 'sticker']) if (m[k] != null && m[k] !== 0) out[k] = m[k];
    return Object.keys(out).length ? out : null;
  } catch {
    return null;
  }
}

module.exports = { Gateway, VERSION, FEATURES, batchPayloads };
