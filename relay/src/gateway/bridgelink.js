'use strict';

/**
 * Client des Bridge-Links (meshup-bridge, docs/bridge-link.md): Unix-Socket, „MSHB“ 0x01, danach Rahmen aus 4 Byte
 * Länge (Big Endian) und genau einem CBOR-Element, Hülle {t, id?, re?, seq?, b}. Senden kerndeterministisch
 * (mesh/cbor.js).
 *
 *  - **hello** zuerst, mit Instanz und höchster übernommener seq; die Bridge wiederholt alles danach.
 *  - **Dauerhafte Nachrichten** (net.state, net.chat, net.ghost, net.event, net.receipt, net.ack, net.backfill …) tragen
 *    eine seq. Sie gehen der Reihe nach an onDurable; erst wenn das durch ist (das Gateway hat sie in seine
 *    Warteschlangen übernommen) und der Stand gespeichert ist, bestätigt ack{upTo} sie. seq ≤ lastSeq ist doppelt.
 *    Scheitert eine, kommt sie nach dem Neuverbinden wieder – außer es liegt an ihrem Inhalt (unrecoverable): Sie passt
 *    nicht ins Format der App (CborError), in keinen Umschlag (ProtocolError) oder trägt ein Feld in einer Form, mit der
 *    die Verarbeitung nicht rechnet (TypeError, RangeError). Die wird übersprungen, sonst hielte sie den Link für immer an.
 *    Langsames (Medien holen) stößt onPrepare schon beim Eintreffen an – für höchstens LOOKAHEAD Nachrichten voraus;
 *    onDurable bekommt das Ergebnis. So hält ein Abruf (bis 25 s) nicht alle folgenden Ereignisse auf, die Zustellung
 *    bleibt trotzdem in Reihenfolge.
 *  - **Schnappschuss**, wenn die Bridge resyncNeeded meldet (erster Kontakt, neue Instanz, Lücke): Anfrage snapshot,
 *    davor kommen alle Zustände, Chats und Ghosts ohne seq (onSnapshotItem).
 *  - **Anfragen** mit id (net.send, net.read, net.cmd, net.login.*, snapshot, media.*), Antwort result {ok, error, data}.
 *    media.get trägt optional max (Bytes): Eine Bridge, die das kennt, antwortet bei Überschreitung mit too_large und
 *    hört auf zu streamen; einer älteren (sie überliest max) hört das Gateway nicht mehr zu (onChunk wirft).
 *  - ping → pong; goodbye{replaced}: ein anderer Client hat übernommen – länger warten, nicht dagegen ankämpfen.
 *  - Abbruch: neu verbinden mit wachsender Pause (1 s … 30 s).
 *
 * Mehrere Bridges (bridges.js): je Bridge ein eigener BridgeLink mit eigenem Socket, Token, Instanz und seq. name und
 * title kennzeichnen ihn in Protokoll und Fehlern („Bridge für Snapchat nicht verbunden“).
 *
 * Anrufe (call.v2, 1.15): Nennen beide Seiten call.v2, trägt das hello der Bridge calls {socket, proto, audio, video,
 * group} – den Socket des Call-Links (calllink.js, docs/call-link.md). Signale und Ton laufen nur dort, nie hier.
 */
const net = require('node:net');
const { EventEmitter } = require('node:events');
const cbor = require('../mesh/cbor');
const { ProtocolError } = require('../mesh/envelope');
const { ByteQueue } = require('./bytequeue');

const MAGIC = Buffer.from([0x4d, 0x53, 0x48, 0x42, 0x01]); // „MSHB“ 1
const PROTO = 1;
const MINOR = 31;
/**
 * media.request, ghost.info, cmd.chat seit 1.1 (P5: Medien nachfordern, Kontakt-Info, Chat-Befehle); story.style und
 * status.v1 seit 1.2 (P6: Status in beide Richtungen, Gestaltung von Text-Status); rich.v1 seit 1.3 (P7: Standort,
 * Live-Standort, Kontakte, Termine, Umfragen); presence.v1 seit 1.4 (Online-Status: net.cmd presence, net.presence);
 * status.own seit 1.5 (eigene Status von einem anderen Gerät: fromMe ohne txn); favorites.v1 seit 1.6 (Favoriten des
 * Netzes: net.chat userLocal.favorite, net.cmd favorite); preview.v1 seit 1.7 (Linkvorschau: NetContent.preview); album.v1
 * seit 1.8 (Alben: NetContent.album an Fotos und Videos in beide Richtungen); call.v1 seit 1.9 (Anrufe im Netz:
 * NetContent.type "call" je Zustand statt des Hinweises des Connectors); statuspreview.v1 seit 1.10 (Linkvorschau an
 * Text-Status: NetContent.preview im Status-Chat in beide Richtungen); cookielogin.v1 seit 1.11 (Cookie-Login mit WebView:
 * net.login userAgent, waitForUrl, extractJs, hidden, Felder mit required und sources – das Gateway reicht sie 1:1 an die
 * Geräte weiter); videonote.v1 seit 1.12 (Videonotizen: NetContent.videoNote an Videos); mentions.v1 seit 1.13 (Erwähnungen:
 * NetContent.mentionSpans an msg und edit in beide Richtungen, dazu die IDs in mentions); member.v1 seit 1.14
 * (Mitglieder einer Netz-Gruppe entfernen, bannen, entbannen, einladen: net.cmd member, erlaubt laut caps.member_actions);
 * call.v2 seit 1.15 (Anrufe in MeshUp führen: calls im hello der Bridge, Call-Link mit eigenem Socket, NetCall.here);
 * sticker.v1 seit 1.16 (Sticker: NetContent.stickerMeta mit Emoji, Paket, Ersteller, animiert und Lottie als entpacktes
 * application/x-lottie+json samt Standbild in media.thumb; in den Chat-Fähigkeiten caps.stickerSend); thread.v1 seit 1.17
 * (Threads wie Matrix m.thread: NetContent.thread = Ereignis-ID der Wurzel und replyFallback = replyTo ist nur der Rückfall
 * für Geräte ohne Threads – in beide Richtungen; in den Chat-Fähigkeiten caps.thread); tenant.v1 seit 1.18 (Mandanten:
 * weitere MeshUp-Konten an derselben Bridge-Instanz, je Konto ein Kindprozess mit eigenem Link – nur auf dem Link des
 * Besitzers: hello.tenants {max, used}, Anfragen tenant.create/delete/list; tenants.js). tenant.v1 gilt nur zwischen Gateway
 * und Bridge, die Geräte sehen es nicht (LINK_ONLY). emoji.v1 seit 1.19 (eigene Emoji der Netze als Bild:
 * NetContent.emojiSpans an msg und edit, emojiUri an react – nur Richtung Gateway; gateway.js holt die Bilder, translate.js
 * setzt sie in Payload.Message.emojis bzw. Payload.Reaction.emojiImage). played.v1 seit 1.20 („abgespielt“ bei Sprachnachrichten
 * wie das blaue Mikrofon bei WhatsApp: net.receipt mit played und upTo = genau diese Nachricht; net.read mit played aus
 * MeshUp – nur an eine Bridge, die es nennt; gateway.js).
 * block.v1 seit 1.21 (Kontakte im Netz blockieren: net.cmd block {chatId, block, reportSpam?} → {chatId, blocked}, Stand als
 * net.chat blocked an Einzelchats; ob ein Netz es kann, sagen networks[].caps.block bzw. blockSpam) und search.v1 seit 1.21
 * (Nutzer im Netz suchen: net.cmd search_users {network, login?, query} → {results[]} wie bei contacts; Netze mit
 * networks[].caps.search). Beide Befehle dürfen bis 60 s dauern (bridges.js, COMMAND_TIMEOUTS).
 * Bridge-Link 1.21: pollresults.v1 (Ergebnisse von Umfragen, deren Stimmen das Netz nicht einzeln liefert – Telegram:
 * net.cmd poll_results, das Gateway ergänzt je Antwort den Index der Option; gateway.js, translate.pollResults) und
 * viewonce.v1 (Einmal-Ansicht auch bei Signal und Telegram: NetContent.viewOnce samt viewLimit → Payload.Message.viewOnce,
 * net.read mit opened aus MeshUp nur an eine Bridge, die es nennt, net.receipt mit opened als net-rr; gateway.js, translate.js).
 * Bridge-Link 1.22: editmedia.v1 (eine Bearbeitung aus dem Netz ersetzt das Medium – WhatsApp reicht so die HD-Fassung eines
 * Fotos bzw. Videos nach: NetContent edit mit media und hideEdited → Payload.Edit mit image bzw. file und hideEdited; media an
 * einer Bearbeitung nimmt das Gateway nur von einer Bridge, die es nennt – gateway.js mediaPlan, translate.js).
 * Bridge-Link 1.23: community.v1 (WhatsApp-Communities verwalten: net.chat announce, locked, defaultSub, selfAdmin →
 * Payload.NetChat; net.cmd community_create, community_link, community_unlink, community_groups, community_join,
 * group_settings, group_info, create_group mit parent, member mit promote/demote – nur an eine Bridge, die es nennt, bis 60 s;
 * das Bild von group_info lädt das Gateway selbst hoch – bridges.js, gateway.js cmdGroupInfo, docs/communities.md).
 * Bridge-Link 1.24: viewoncesend.v1 („Einmal ansehen“ aus MeshUp senden: Payload.Message.viewOnce → net.send mit dem Medium und
 * viewOnce: true, nur an eine Bridge, die es nennt, in Netzen mit caps.viewOnceSend und der Art in caps.viewOnceKinds, nicht in
 * Chats mit caps.viewOnceSend: false; Echo als Payload.Message.viewOnce – gateway.js netSend, translate.js viewOnceToContent,
 * docs/viewonce-send.md).
 * Bridge-Link 1.25: readonly.v1 (Schreibrechte: net.chat readOnly samt sendRole, sendLevel und ownLevel → Payload.NetChat;
 * die App ersetzt die Eingabeleiste dann durch einen Hinweis – translate.js netChat, docs/netze.md).
 * Bridge-Link 1.26: communitymembers.v1 (Mitglieder einer Community: net.chat des space mit members und memberCount der
 * Community, members[].role moderator, net.cmd member mit invite am space und community_invite_link → {link, resettable,
 * joinRule?} – beides nur an eine Bridge, die es nennt, bis 60 s; caps.communityMembers des Netzes; bridges.js chatFeature,
 * docs/communities.md).
 * Bridge-Link 1.27: spaceinvite.v1 (Einladungen in Spaces als Anfrage: net.chat der Einladung mit invite {by, byName, at} →
 * Payload.NetChat.invite nur an Geräte mit Hello.FEATURE_COMMUNITY_INVITES, net.cmd community_invite_accept bzw.
 * community_invite_decline nur an eine Bridge, die es nennt, bis 60 s; net.chat.gone erledigt sie – gateway.js, translate.js
 * inviteOf, docs/communities.md).
 * Bridge-Link 1.28: groupinvite.v1 (Einladungen in Gruppen als Karte: NetContent.groupInvite → Payload.Message.groupInvite samt
 * Vorschaubild, text bleibt der Rückfall; net.cmd join_invite nur an eine Bridge, die es nennt, bis 60 s; caps.inviteLinks),
 * viewonceunavailable.v1 (Einmal-Ansicht nur im Netz: notice mit kind view_once_unavailable, unverändert als NetNotice) und
 * threadreplies.v1 (net.chat threadReplies → Payload.NetChat.threadReplies: in Threads darf man trotz readOnly antworten) –
 * translate.js groupInviteInfo, netChat, docs/netze.md.
 * Bridge-Link 1.29 (ohne eigenes Feature): net.cmd member mit kick am space (aus der Community entfernen – nur, wo
 * caps.communityCmds „remove“ nennt; sonst antwortet die Bridge unsupported) und community_groups mit avatar (Medien-URI des
 * Bilds einer nicht beigetretenen Gruppe – das Gateway merkt sich die Bridge dazu für NetCommand avatar, gateway.js requestVia;
 * docs/communities.md „Mitglieder entfernen“, „Bilder nicht beigetretener Gruppen“).
 * Bridge-Link 1.30 (ohne eigenes Feature): net.cmd member mit moderator bzw. unmoderator (Mitglied zum Moderator machen bzw. ihm
 * die Rolle nehmen – in Gruppen und am space; braucht wie promote/demote community.v1, bis 60 s, bridges.js
 * COMMUNITY_MEMBER_ACTIONS). Die App bietet es nur, wo caps.communityCmds beide Namen nennt (Matrix: Machtstufe 50); promote
 * vergibt bei Matrix seitdem 100 (docs/communities.md „Moderatoren ernennen“).
 */
const FEATURES = [
  'media.v1', 'backfill.v1', 'login.v1', 'cmd.v1', 'story.style', 'media.request', 'ghost.info', 'cmd.chat', 'status.v1', 'rich.v1', 'presence.v1',
  'status.own', 'favorites.v1', 'preview.v1', 'album.v1', 'call.v1', 'statuspreview.v1', 'cookielogin.v1', 'videonote.v1',
  'mentions.v1', 'member.v1', 'call.v2', 'sticker.v1', 'thread.v1', 'tenant.v1', 'emoji.v1', 'played.v1',
  // Bridge-Link 1.21: Blockieren und Nutzersuche im Netz.
  'block.v1', 'search.v1',
  // Bridge-Link 1.21: Umfrageergebnisse und Einmal-Ansicht.
  'pollresults.v1', 'viewonce.v1',
  // Bridge-Link 1.22: neues Medium per Bearbeitung (WhatsApp-HD-Fassung).
  'editmedia.v1',
  // Bridge-Link 1.23: WhatsApp-Communities verwalten.
  'community.v1',
  // Bridge-Link 1.24: „Einmal ansehen“ senden.
  'viewoncesend.v1',
  // Bridge-Link 1.25: Schreibrechte je Chat.
  'readonly.v1',
  // Bridge-Link 1.26: Mitglieder einer Community sehen und einladen.
  'communitymembers.v1',
  // Bridge-Link 1.27: Einladungen in Spaces als Anfrage.
  'spaceinvite.v1',
  // Bridge-Link 1.28: Einladungen in Gruppen als Karte, Einmal-Ansicht nur im Netz, Kommentare in Ankündigungsgruppen.
  'groupinvite.v1', 'viewonceunavailable.v1', 'threadreplies.v1',
  // Bridge-Link 1.31: Adresse eines alten Mediums neu nennen (net.cmd media_locate, für NetCommand media_restore).
  'medialocate.v1',
];
/** Features nur zwischen Gateway und Bridge – nicht im NetHello an die Geräte. */
const LINK_ONLY = new Set(['tenant.v1']);
const MAX_FRAME = 4 * 1024 * 1024;
const ABSOLUTE_MAX_FRAME = 16 * 1024 * 1024;
const DURABLE = new Set(['net.state', 'net.chat', 'net.chat.gone', 'net.ghost', 'net.event', 'net.receipt', 'net.ack', 'net.backfill']);
const REQUEST_TIMEOUT_MS = 30000;
/** tenant.delete mit logout meldet den Mandanten im Netz ab (Bridge: bis ~75 s) – so lange wartet das Gateway höchstens. */
const TENANT_DELETE_TIMEOUT_MS = 90000;
/** Mandanten-ID (tenant.v1): genau 16 Zeichen 0–9a–f. */
const TENANT_ID = /^[0-9a-f]{16}$/;
/** Anfragen mit Frist je Block (idle, große Medien): so lange höchstens insgesamt, wenn nichts anderes gesagt ist. */
const IDLE_TOTAL_MS = 60 * 60 * 1000;
/** Bestätigungen gebündelt: höchstens so oft (davor wird links.json geschrieben). */
const ACK_DELAY_MS = 50;
/**
 * So viele dauerhafte Nachrichten mit Vorarbeit (onPrepare) dürfen der Verarbeitung voraus sein – angestoßen oder fertig,
 * aber noch nicht zugestellt. Begrenzt die gleichzeitigen Abrufe bei der Bridge und den Speicher für fertige Inline-Medien.
 */
const LOOKAHEAD = 6;

/**
 * Liegt ein Fehler beim Verarbeiten am Inhalt der Nachricht selbst? Dann gelänge es auch beim nächsten Mal nicht:
 * Pflichtfeld fehlt bzw. falscher Typ (CborError), zu groß für einen Umschlag (ProtocolError), ein Feld in unerwarteter
 * Form – null in einer Liste, Zahl statt Text (TypeError, RangeError). Alles andere (Platte, Netz) kann vorübergehen.
 */
function unrecoverable(err) {
  return err instanceof cbor.CborError || err instanceof ProtocolError || err instanceof TypeError || err instanceof RangeError;
}

/** Ließ sich der Stand nicht speichern: so lange bis zum nächsten Versuch zu bestätigen. */
const ACK_RETRY_MS = 5000;

class LinkError extends Error {
  constructor(error) {
    super(error?.message ? `${error.code}: ${error.message}` : error?.code || 'Fehler');
    this.code = error?.code || 'internal';
    this.retryable = !!error?.retryable;
    /** Meldung der Bridge ohne Code davor – so geht sie an die Geräte (etwa „Nur Admins dürfen …“); null = keine. */
    this.detail = typeof error?.message === 'string' && error.message ? error.message : null;
  }
}

class BridgeLink extends EventEmitter {
  /**
   * @param {{socketPath: string, token?: string, client?: string, state: {instance?: string, lastSeq?: number},
   *          saveState: (s) => boolean|void (false = nicht gespeichert, nicht bestätigen), onDurable: (msg) => Promise<void>|void, onSnapshotItem?: (msg) => void,
   *          log?: Function, connect?: () => net.Socket, name?: string, title?: () => string, features?: string[],
   *          ackDelay?: () => number, onPrepare?: (msg) => Promise|null, lookahead?: number}} o
   *   state/saveState: Instanz und letzte seq (dauerhaft, vor jedem ack gespeichert). name: Name der Bridge im Protokoll
   *   (bei mehreren), title: wie sie in Fehlern heißt (Standard „Bridge“). features: was das Gateway im hello nennt (Standard
   *   alle; ohne Call-Link fehlt call.v2). ackDelay: Bündelung der Bestätigungen (während eines Anrufs seltener).
   *   onPrepare: Vorarbeit einer dauerhaften Nachricht gleich beim Eintreffen (null = keine); ihr Ergebnis bekommt
   *   onDurable(msg, ergebnis). Scheitert sie, zählt das als null.
   */
  constructor({ socketPath, token = '', client = 'meshup-gateway/0.1.0', state, saveState, onDurable, onSnapshotItem = () => {}, log = () => {}, connect = null, name = '', title = null, features = FEATURES, ackDelay = () => ACK_DELAY_MS, onPrepare = null, lookahead = LOOKAHEAD }) {
    super();
    this.socketPath = socketPath;
    this.name = name;
    this.titleFn = title || (() => 'Bridge');
    this.tag = name ? `Bridge-Link „${name}“` : 'Bridge-Link';
    this.token = token;
    this.client = client;
    this.state = { instance: state?.instance || '', lastSeq: state?.lastSeq || 0 };
    this.saveState = saveState;
    this.onDurable = onDurable;
    this.onSnapshotItem = onSnapshotItem;
    this.log = log;
    this.connectFn = connect || (() => net.connect(this.socketPath));
    this.socket = null;
    this.connected = false;
    this.server = null; // hello der Bridge
    this.nextId = 1;
    this.pending = new Map();
    this.chain = Promise.resolve();
    this.ackTimer = null;
    this.ackedSeq = this.state.lastSeq;
    this.stopped = true;
    this.backoff = 1000;
    this.inSnapshot = false;
    this.features = features;
    this.ackDelay = ackDelay;
    this.onPrepare = onPrepare;
    this.lookahead = lookahead;
    /** Dauerhafte Nachrichten in Reihenfolge: ab jobHead noch nicht verarbeitet, ab jobCursor noch ohne Vorarbeit. */
    this.jobs = [];
    this.jobHead = 0;
    this.jobCursor = 0;
    /** Nachrichten mit laufender oder fertiger, aber noch nicht abgeholter Vorarbeit (davon Verlauf). */
    this.preparing = 0;
    this.preparingBackfills = 0;
    /** Zähler der Verbindungen und die, auf der eine Verarbeitung scheiterte – deren übrige Nachrichten kommen neu. */
    this.generation = 0;
    this.failedGeneration = -1;
  }

  /** Wie die Bridge in Fehlern heißt („Bridge für Snapchat“). */
  get title() {
    return this.titleFn();
  }

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.connectLoop();
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.retryTimer);
    clearTimeout(this.ackTimer);
    this.ackTimer = null;
    // Übernommenes festhalten (ohne ack): nach dem Neustart nennt hello es als lastSeq.
    if (this.state.lastSeq > this.ackedSeq) this.saveState({ ...this.state });
    this.socket?.destroy();
  }

  /** Gleich neu verbinden – etwa mit neuem Socket bzw. Token (Mandant bei der Bridge neu angelegt, tenants.js). */
  reconnect() {
    if (this.stopped) return;
    this.backoff = 1000;
    if (this.socket) {
      this.socket.destroy(); // close plant den nächsten Versuch nach 1 s
      return;
    }
    clearTimeout(this.retryTimer);
    this.connectLoop();
  }

  connectLoop() {
    if (this.stopped) return;
    let socket;
    try {
      socket = this.connectFn();
    } catch (err) {
      this.scheduleRetry(err);
      return;
    }
    this.socket = socket;
    this.generation++;
    // Blöcke sammeln statt sie bei jedem Datenblock aneinanderzuhängen (Rahmen bis 4 MiB).
    const buf = new ByteQueue();
    let greeted = false;
    let failed = null;
    const onData = (d) => {
      buf.push(d);
      try {
        if (!greeted) {
          if (buf.length < 5) return;
          const magic = buf.take(5);
          if (!magic.subarray(0, 4).equals(MAGIC.subarray(0, 4))) throw new Error('Kein Bridge-Link');
          if (magic[4] !== PROTO) throw new Error(`Bridge spricht Version ${magic[4]}`);
          greeted = true;
          this.sendRaw({ t: 'hello', b: this.helloBody() });
        }
        while (buf.length >= 4) {
          const len = buf.peek(4).readUInt32BE(0);
          if (len === 0 || len > Math.min(this.maxFrame || MAX_FRAME, ABSOLUTE_MAX_FRAME)) throw new Error(`Rahmen ungültig (${len} Byte)`);
          if (buf.length < 4 + len) break;
          buf.skip(4);
          this.handle(cbor.decode(buf.take(len)));
        }
      } catch (err) {
        failed = err;
        socket.destroy();
      }
    };
    socket.on('connect', () => {
      socket.write(MAGIC);
    });
    socket.on('data', onData);
    socket.on('error', (err) => {
      failed = failed || err;
    });
    socket.on('close', () => {
      const was = this.connected;
      this.connected = false;
      this.socket = null;
      for (const id of [...this.pending.keys()]) this.drop(id)?.reject(new LinkError({ code: 'network_error', message: `${this.title} getrennt`, retryable: true }));
      if (was) this.emit('disconnected', failed);
      this.scheduleRetry(failed);
    });
  }

  scheduleRetry(err) {
    if (this.stopped) return;
    if (err && this.backoff >= 8000) this.log(`${this.tag}: ${err.message || err} – neuer Versuch in ${Math.round(this.backoff / 1000)} s`);
    clearTimeout(this.retryTimer);
    this.retryTimer = setTimeout(() => this.connectLoop(), this.replacedUntil > Date.now() ? Math.max(this.backoff, 60000) : this.backoff);
    this.retryTimer.unref?.();
    this.backoff = Math.min(this.backoff * 2, 30000);
  }

  helloBody() {
    return {
      proto: PROTO,
      minor: MINOR,
      features: this.features,
      maxFrame: MAX_FRAME,
      client: this.client,
      ...(this.token ? { token: this.token } : {}),
      ...(this.state.instance ? { instance: this.state.instance } : {}),
      ...(this.state.lastSeq ? { lastSeq: this.state.lastSeq } : {}),
    };
  }

  sendRaw(msg) {
    if (!this.socket || this.socket.destroyed) return false;
    const body = cbor.encode(msg);
    const head = Buffer.alloc(4);
    head.writeUInt32BE(body.length, 0);
    this.socket.write(Buffer.concat([head, body]));
    return true;
  }

  handle(msg) {
    const t = msg?.t;
    const b = msg?.b ?? {};
    switch (t) {
      case 'hello':
        this.onHello(b);
        return;
      case 'ping':
        this.sendRaw({ t: 'pong' });
        return;
      case 'pong':
        return;
      case 'goodbye':
        this.log(`${this.tag}: goodbye (${b.reason})`);
        if (b.reason === 'replaced') this.replacedUntil = Date.now() + 60000;
        this.emit('goodbye', b.reason);
        return;
      case 'result': {
        const p = this.drop(msg.re);
        if (!p) return;
        if (b.ok) p.resolve(b.data ?? null);
        else p.reject(new LinkError(b.error));
        return;
      }
      case 'media.chunk': {
        // Nach Abbruch, Frist oder Antwort: weitere Blöcke derselben Anfrage fallen still weg.
        const p = this.pending.get(msg.re);
        if (!p) return;
        if (p.idle) p.timer.refresh();
        try {
          p.onChunk?.(b);
        } catch (err) {
          // onChunk wirft = abbrechen (etwa zu groß bei einer Bridge, die max nicht kennt): nicht weiter zuhören.
          this.drop(msg.re);
          p.reject(err);
        }
        return;
      }
      default:
        break;
    }
    if (DURABLE.has(t) && msg.seq != null) {
      const job = { seq: Number(msg.seq), msg, generation: this.generation, checked: false, early: null, counted: false };
      this.jobs.push(job);
      this.prepareAhead();
      this.chain = this.chain.then(() => this.durable(job)).catch((err) => {
        // Verarbeitung gescheitert: nicht bestätigen – nach dem Neuverbinden kommt sie wieder (samt allem danach).
        this.failedGeneration = job.generation;
        this.log(`${this.tag}: ${t} (seq ${job.seq}) nicht verarbeitet: ${err.message} – Verbindung neu`);
        this.socket?.destroy();
      });
      return;
    }
    if (DURABLE.has(t)) {
      // Ohne seq: Teil eines Schnappschusses.
      this.onSnapshotItem(msg);
      return;
    }
    this.emit('volatile', msg); // net.login, net.typing, net.presence
  }

  async durable(job) {
    try {
      // Scheiterte auf dieser Verbindung eine frühere Nachricht, nichts danach übernehmen (sonst fehlte sie für immer).
      if (job.generation === this.failedGeneration) return;
      if (job.seq <= this.state.lastSeq) {
        this.scheduleAck();
        return;
      }
      if (!job.checked) this.prepare(job);
      const early = job.early ? await job.early : null;
      try {
        await this.onDurable(job.msg, early);
      } catch (err) {
        // Liegt es am Inhalt (Pflichtfeld fehlt, Feld in unerwarteter Form, zu groß für einen Umschlag), gelänge es auch
        // beim nächsten Mal nicht – die Nachricht hielte sonst alles danach für immer auf (Neuverbinden im Sekundentakt).
        // Überspringen und melden.
        if (!unrecoverable(err)) throw err;
        this.log(`${this.tag}: ${job.msg.t} (seq ${job.seq}) übersprungen: ${err.message}`);
      }
      this.state.lastSeq = job.seq;
      this.scheduleAck();
    } finally {
      this.consume(job);
    }
  }

  /**
   * Vorarbeit für die nächsten Nachrichten anstoßen, solange höchstens lookahead davon offen sind. Verlauf (net.backfill,
   * bis zu 49 Ereignisse mit Vorschaubildern) höchstens einer voraus – ein weiterer bekommt seine Vorarbeit erst, wenn er
   * an der Reihe ist; die Nachrichten danach überspringen ihn dabei nicht.
   */
  prepareAhead() {
    if (!this.onPrepare) return;
    while (this.preparing < this.lookahead && this.jobCursor < this.jobs.length) {
      const job = this.jobs[this.jobCursor++];
      if (job.checked) continue;
      if (job.msg?.t === 'net.backfill' && this.preparingBackfills >= 1) continue;
      this.prepare(job);
    }
  }

  prepare(job) {
    job.checked = true;
    if (!this.onPrepare || job.seq <= this.state.lastSeq || job.generation === this.failedGeneration) return;
    let p = null;
    try {
      p = this.onPrepare(job.msg);
    } catch (err) {
      this.log(`${this.tag}: Vorarbeit für seq ${job.seq} gescheitert: ${err.message}`);
    }
    if (!p) return;
    job.early = Promise.resolve(p).catch((err) => {
      this.log(`${this.tag}: Vorarbeit für seq ${job.seq} gescheitert: ${err.message}`);
      return null;
    });
    job.counted = true;
    this.preparing++;
    if (job.msg.t === 'net.backfill') this.preparingBackfills++;
  }

  /** Nachricht ist durch (übernommen, doppelt oder gescheitert): Platz für die Vorarbeit der nächsten. */
  consume(job) {
    if (job.counted) {
      this.preparing--;
      if (job.msg?.t === 'net.backfill') this.preparingBackfills--;
    }
    job.counted = false;
    job.early = null;
    job.msg = null;
    this.jobHead++;
    if (this.jobHead >= 256 && this.jobHead * 2 >= this.jobs.length) {
      this.jobs.splice(0, this.jobHead);
      this.jobCursor = Math.max(0, this.jobCursor - this.jobHead);
      this.jobHead = 0;
    }
    this.prepareAhead();
  }

  /** Bestätigen, sobald der Stand gespeichert ist – gebündelt, höchstens alle 50 ms (während eines Anrufs seltener). */
  scheduleAck() {
    if (this.ackTimer) return;
    this.ackTimer = setTimeout(() => {
      this.ackTimer = null;
      this.flushAck();
    }, this.ackDelay());
    this.ackTimer.unref?.();
  }

  flushAck() {
    if (this.stopped || this.state.lastSeq === 0 || this.state.lastSeq <= this.ackedSeq) return;
    if (this.saveState({ ...this.state }) === false) {
      // Nicht gespeichert (Platte voll): nicht bestätigen – die Bridge hebt es auf, bis es geht.
      this.ackTimer = setTimeout(() => {
        this.ackTimer = null;
        this.flushAck();
      }, ACK_RETRY_MS);
      this.ackTimer.unref?.();
      return;
    }
    if (this.sendRaw({ t: 'ack', b: { upTo: this.state.lastSeq } })) this.ackedSeq = this.state.lastSeq;
  }

  onHello(b) {
    this.server = b;
    this.maxFrame = Math.min(MAX_FRAME, Number(b.maxFrame) || MAX_FRAME);
    const instance = b.bridge?.instance || '';
    const newInstance = instance && instance !== this.state.instance;
    if (newInstance) {
      // Neue Datenbank der Bridge: die seq beginnt von vorn.
      if (this.state.instance) this.log(`${this.tag}: neue Instanz ${instance.slice(0, 8)} – Zählung beginnt neu`);
      this.state = { instance, lastSeq: 0 };
      this.ackedSeq = 0;
      this.saveState({ ...this.state });
    }
    this.connected = true;
    this.backoff = 1000;
    this.log(`${this.tag} verbunden: meshup-bridge ${b.bridge?.version ?? '?'}${b.resyncNeeded ? ' (Schnappschuss nötig)' : ''}`);
    this.emit('connected', b);
    if (b.resyncNeeded || newInstance) this.snapshot().catch((err) => this.log(`${this.tag}: Schnappschuss fehlgeschlagen: ${err.message}`));
  }

  async snapshot() {
    this.inSnapshot = true;
    try {
      const data = await this.request('snapshot', {}, { timeoutMs: 120000 });
      this.emit('snapshot', data);
      return data;
    } finally {
      this.inSnapshot = false;
    }
  }

  /**
   * Anfrage mit id; liefert result.data oder wirft LinkError (code, retryable). idle: Die Frist beginnt mit jedem
   * media.chunk neu (große Medien) – insgesamt aber höchstens totalMs (Standard IDLE_TOTAL_MS). onChunk(b) bekommt jeden
   * media.chunk; wirft es, endet die Anfrage mit diesem Fehler (weitere Blöcke fallen weg).
   */
  request(t, body = {}, { timeoutMs = REQUEST_TIMEOUT_MS, onChunk = null, idle = false, totalMs = null } = {}) {
    if (!this.connected) return Promise.reject(new LinkError({ code: 'network_error', message: `${this.title} nicht verbunden`, retryable: true }));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const expire = (what) => () => this.drop(id)?.reject(new LinkError({ code: 'timeout', message: `${t}: ${what}`, retryable: true }));
      const timer = setTimeout(expire('keine Antwort'), timeoutMs);
      timer.unref?.();
      let deadline = null;
      if (idle) {
        deadline = setTimeout(expire('Gesamtfrist überschritten'), totalMs ?? IDLE_TOTAL_MS);
        deadline.unref?.();
      }
      this.pending.set(id, { resolve, reject, timer, deadline, onChunk, idle });
      this.sendRaw({ t, id, b: body });
    });
  }

  /** Offene Anfrage austragen (samt Fristen); liefert sie oder null. */
  drop(id) {
    const p = this.pending.get(id);
    if (!p) return null;
    this.pending.delete(id);
    clearTimeout(p.timer);
    clearTimeout(p.deadline);
    return p;
  }

  /** Hat die verbundene Bridge das Feature im hello genannt? */
  has(feature) {
    return this.connected && Array.isArray(this.server?.features) && this.server.features.includes(feature);
  }

  /**
   * Anrufe in MeshUp (call.v2): calls aus dem hello der Bridge – {socket (absolut), proto 1, audio, video, group} – oder
   * null (nicht verbunden, eine Seite ohne call.v2, kein bzw. unbrauchbares calls).
   */
  get calls() {
    const c = this.server?.calls;
    if (!this.connected || !this.features.includes('call.v2') || !this.has('call.v2') || !c || typeof c !== 'object') return null;
    if (typeof c.socket !== 'string' || !c.socket.startsWith('/') || Number(c.proto) !== 1) return null;
    return { socket: c.socket, proto: 1, audio: c.audio !== false, video: !!c.video, group: !!c.group };
  }

  /**
   * Mandanten (tenant.v1, 1.18): tenants aus dem hello der Bridge – {max, used} – oder null (nicht verbunden, eine Seite
   * ohne tenant.v1, kein tenants im hello). Nur der Link des Besitzers trägt es; im Kindprozess eines Mandanten ist es aus.
   */
  get tenants() {
    const t = this.server?.tenants;
    if (!this.connected || !this.features.includes('tenant.v1') || !this.has('tenant.v1') || !t || typeof t !== 'object') return null;
    return { max: Math.max(0, Number(t.max) || 0), used: Math.max(0, Number(t.used) || 0) };
  }

  /** tenant.create {id} → {id, socket (absolut), token}; Fehler capacity, bad_request, unsupported (LinkError). */
  async tenantCreate(id) {
    const data = await this.request('tenant.create', { id });
    if (!data || data.id !== id || typeof data.socket !== 'string' || !data.socket.startsWith('/') || typeof data.token !== 'string' || !data.token) {
      throw new LinkError({ code: 'internal', message: 'tenant.create: Antwort unvollständig' });
    }
    return { id: data.id, socket: data.socket, token: data.token };
  }

  /** tenant.delete {id, logout} → {} – mit logout dauert es (Abmelden im Netz), Frist TENANT_DELETE_TIMEOUT_MS. */
  async tenantDelete(id, logout) {
    await this.request('tenant.delete', { id, logout: !!logout }, { timeoutMs: TENANT_DELETE_TIMEOUT_MS });
  }

  /** tenant.list → {max, tenants: [{id, createdAt, running, restarts}]} (ungültige Einträge fallen weg). */
  async tenantList() {
    const data = (await this.request('tenant.list', {})) || {};
    const tenants = (Array.isArray(data.tenants) ? data.tenants : [])
      .filter((x) => x && typeof x.id === 'string' && TENANT_ID.test(x.id))
      .map((x) => ({ id: x.id, createdAt: Number(x.createdAt) || 0, running: !!x.running, restarts: Number(x.restarts) || 0 }));
    return { max: Math.max(0, Number(data.max) || 0), tenants };
  }

  /** Ohne Antwort (net.typing). */
  notify(t, body) {
    return this.connected && this.sendRaw({ t, b: body });
  }
}

module.exports = { BridgeLink, LinkError, DURABLE, FEATURES, LINK_ONLY, LOOKAHEAD, TENANT_ID, TENANT_DELETE_TIMEOUT_MS };
