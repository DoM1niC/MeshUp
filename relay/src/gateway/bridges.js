'use strict';

/**
 * Mehrere Bridges an einem Gateway. Der Bridge-Link ist netzneutral, jede Bridge-Instanz bedient aber ein Netz (etwa
 * meshup-bridge für WhatsApp und eine zweite Instanz für Snapchat, je mit eigenem Socket, Token, seq und Instanz). Das
 * Gateway spricht mit jeder über einen eigenen BridgeLink und zeigt den Geräten trotzdem **eine** Bridge: ein NetHello mit
 * allen Netzen, ein Spiegel aller Logins, Chats und Ghosts.
 *
 *  - **Konfiguration** (bridgeConfigs, main.js): je Bridge {name, socketPath, token}. Der Name ist der Schlüssel ihres
 *    Zustands; ohne Namen heißt die erste Bridge „main“.
 *  - **Zustand** in state.json: bridges.<name> = {socket, link: {instance, lastSeq}, hello} je Bridge; der Spiegel
 *    (chats, ghosts, logins) bleibt zusammengeführt, origin.chats bzw. origin.logins nennt die Bridge, die einen Chat bzw.
 *    Login meldet. Offene Sendungen (outbox) tragen ihre Bridge. Für später mehrere Besitzer (Mandanten) bleibt das so:
 *    jeder Mandant ist ein eigenes Gateway mit eigenem Datenordner und eigenen Bridges.
 *  - **Migration** (migrate): Der Zustand eines Gateways mit einer Bridge (link, bridge) wandert unter die Bridge, die
 *    vorher die einzige war – Instanz und lastSeq bleiben, also kein Schnappschuss, und die Kopplung (owners.json) bleibt
 *    unberührt. Wird eine Bridge umbenannt, findet ihr Zustand sie über den Socket wieder.
 *  - **Routing** (route): Anfragen der Geräte gehen nach Chat (origin), Login, Ghost bzw. Netz, Login-Vorgang an die
 *    richtige Bridge; ohne Hinweis an die erste (wie bisher: ältere Apps nennen kein Netz). Mit nur einer Bridge geht
 *    alles an sie, genau wie vorher.
 *  - **Chat-IDs** (inChat/outChat): Die Bridge leitet sie aus dem PortalKey ab (SHA-256 über Portal-ID und Empfänger,
 *    pkg/meshupconn/ids.go) – ohne das Netz. Netzübergreifend gleich sind sie praktisch nie (die Portal-IDs der Netze
 *    sehen verschieden aus), ausgeschlossen ist es aber nicht. Meldet eine Bridge eine Chat-ID, die schon einer anderen
 *    gehört, und ist es nicht derselbe Chat (anderes Netz), bekommt ihr Chat im Gateway eine eigene, abgeleitete ID
 *    (aliases) – die bestehende behält ihre. Bestehende WhatsApp-Chats behalten damit in den Apps immer ihre ID.
 *  - **Fähigkeiten** je Bridge (requiredFeature): Was eine Bridge nicht im hello genannt hat, geht nicht an sie.
 *  - **Schlafende Bridges** (nur Mandanten, tenants.js): {name, sleeping: true, hello} ohne Socket – noch kein Kindprozess
 *    bei der Bridge. Ihr hello ist eine Vorlage aus dem hello der Besitzer-Bridge (die Geräte sehen ihre Netze), ihr Link
 *    läuft nicht; für die Geräte erreichbar (reachable), solange der Besitzer-Link zu ihr steht. Anfragen an sie scheitern mit
 *    not_logged_in – nur net.login.start weckt sie (Gateway.wakeBridge); danach ist sie eine Bridge wie jede andere.
 */
const crypto = require('node:crypto');

const DEFAULT_SOCKET = '/run/meshup-bridge/link.sock';
const NAME = /^[a-z0-9][a-z0-9_-]{0,31}$/;
/** Reserviert: MESHUP_GATEWAY_BRIDGE_TOKEN_FILE ist schon der Schalter --bridge-token-file. */
const RESERVED = new Set(['file']);
const PROCESS_LIMIT = 200;

/** Anfragen, die ein Feature der Bridge brauchen (docs/bridge-link.md §4.1, §8). */
const REQUEST_FEATURES = {
  'net.login.start': 'login.v1',
  'net.login.submit': 'login.v1',
  'net.login.cancel': 'login.v1',
  'net.logout': 'login.v1',
  'media.put': 'media.v1',
  'media.chunk': 'media.v1',
  'media.get': 'media.v1',
};
const COMMAND_FEATURES = {
  contacts: 'cmd.v1',
  resolve_identifier: 'cmd.v1',
  create_dm: 'cmd.v1',
  create_group: 'cmd.v1',
  leave: 'cmd.v1',
  delete_chat: 'cmd.v1',
  ghost_info: 'ghost.info',
  backfill: 'cmd.chat',
  mute: 'cmd.chat',
  pin: 'cmd.chat',
  archive: 'cmd.chat',
  mark_unread: 'cmd.chat',
  status_chat: 'status.v1',
  presence: 'presence.v1',
  favorite: 'favorites.v1',
  // Seit Bridge-Link 1.14: Mitglieder entfernen, bannen, entbannen, einladen ({chatId, member, action, reason?}).
  member: 'member.v1',
  // Seit Bridge-Link 1.21: Kontakt eines Einzelchats blockieren bzw. entsperren ({chatId, block, reportSpam?}).
  block: 'block.v1',
  // Seit Bridge-Link 1.21: Nutzer im Netz suchen ({network, login?, query} → {results[]}).
  search_users: 'search.v1',
  // Seit Bridge-Link 1.31: Adresse des Mediums einer Nachricht neu nennen ({chatId, eventId} → {uri, mime?, size?}) – für
  // NetCommand media_restore (gateway.js).
  media_locate: 'medialocate.v1',
  // Seit Bridge-Link 1.21: Ergebnis einer Umfrage, deren Stimmen das Netz nicht einzeln liefert ({chatId, eventId}).
  poll_results: 'pollresults.v1',
  // Seit Bridge-Link 1.23: WhatsApp-Communities verwalten (docs/communities.md). Dazu brauchen create_group mit parent und
  // member mit promote/demote community.v1 (requiredFeature) – eine ältere Bridge legte sonst eine Gruppe ohne Community an.
  community_create: 'community.v1',
  community_link: 'community.v1',
  community_unlink: 'community.v1',
  community_groups: 'community.v1',
  community_join: 'community.v1',
  group_settings: 'community.v1',
  group_info: 'community.v1',
  // Seit Bridge-Link 1.26: Einladungslink einer Community ({chatId, reset?} → {link, resettable, joinRule?}). Dazu braucht
  // member mit invite an einer Community communitymembers.v1 (chatFeature, nach der Art des Chats im Spiegel).
  community_invite_link: 'communitymembers.v1',
  // Seit Bridge-Link 1.27: Einladung in einen Space annehmen bzw. ablehnen ({chatId} der Einladung → {}).
  community_invite_accept: 'spaceinvite.v1',
  community_invite_decline: 'spaceinvite.v1',
  // Seit Bridge-Link 1.28: einer Gruppe per Einladung bzw. Einladungslink beitreten ({chatId, jid, code, expiresAt, inviter} bzw.
  // {chatId, link} → {chatId} bzw. {pending}).
  join_invite: 'groupinvite.v1',
};

/** Aktionen von member, die community.v1 brauchen (Bridge-Link 1.23; moderator/unmoderator seit 1.30). */
const COMMUNITY_MEMBER_ACTIONS = new Set(['promote', 'demote', 'moderator', 'unmoderator']);

/**
 * Befehle, deren Antwort länger dauern darf als REQUEST_TIMEOUT_MS (30 s): Die Bridge wartet dafür auf das Netz und
 * antwortet verzögert (Zuordnung über re), höchstens nach 60 s (Bridge-Link 1.21, block.v1, search.v1 und pollresults.v1).
 */
const COMMAND_TIMEOUTS = {
  block: 60000,
  search_users: 60000,
  poll_results: 60000,
  // Seit Bridge-Link 1.23 (community.v1): Die Bridge wartet bis 50 s auf WhatsApp.
  community_create: 60000,
  community_link: 60000,
  community_unlink: 60000,
  community_groups: 60000,
  community_join: 60000,
  group_settings: 60000,
  group_info: 60000,
  // Seit Bridge-Link 1.26 (communitymembers.v1).
  community_invite_link: 60000,
  // Seit Bridge-Link 1.27 (spaceinvite.v1): Beitreten bzw. Ablehnen im Netz.
  community_invite_accept: 60000,
  community_invite_decline: 60000,
  // Seit Bridge-Link 1.28 (groupinvite.v1): Beitreten bei WhatsApp.
  join_invite: 60000,
};

/** Feature, das die Bridge für diese Anfrage angekündigt haben muss (null = keins). */
function requiredFeature(t, body = {}) {
  if (t === 'net.cmd') {
    if (communityVariant(body)) return 'community.v1';
    return COMMAND_FEATURES[body?.cmd] || null;
  }
  return REQUEST_FEATURES[t] || null;
}

/**
 * Feature, das eine Anfrage nach der Art ihres Chats braucht (null = keins): member mit invite an einer Community (kind space,
 * Bridge-Link 1.26) braucht communitymembers.v1 – eine ältere Bridge kennt dort keine Mitgliederverwaltung. kindOf(chatId)
 * liefert die Art des Chats aus dem Spiegel des Gateways.
 */
function chatFeature(t, body = {}, kindOf = () => null) {
  if (t !== 'net.cmd' || body?.cmd !== 'member') return null;
  const args = body?.args && typeof body.args === 'object' ? body.args : {};
  if (args.action === 'invite' && typeof args.chatId === 'string' && kindOf(args.chatId) === 'space') return 'communitymembers.v1';
  return null;
}

/**
 * Name des Befehls wie in caps.communityCmds (Bridge-Link 1.23): member → promote/demote bzw. seit 1.30 moderator/unmoderator
 * (args.action), sonst cmd
 * (create_group, community_create …). null = kein Community-Befehl.
 */
function communityCmdName(body = {}) {
  const args = body?.args && typeof body.args === 'object' ? body.args : {};
  if (body?.cmd === 'member') return COMMUNITY_MEMBER_ACTIONS.has(args.action) ? args.action : null;
  return typeof body?.cmd === 'string' ? body.cmd : null;
}

/** caps.communityCmds je Netz einer Bridge-Verbindung: Liste der Befehle bzw. null (fehlt = alle können). */
function communityCmdsOf(conn) {
  return conn.networks.filter((n) => n?.caps?.community).map((n) => (Array.isArray(n.caps.communityCmds) ? n.caps.communityCmds : null));
}

/** create_group mit parent bzw. member mit promote/demote (Bridge-Link 1.23): braucht community.v1, wartet bis 60 s. */
function communityVariant(body = {}) {
  const args = body?.args && typeof body.args === 'object' ? body.args : {};
  return (body?.cmd === 'create_group' && args.parent != null) || (body?.cmd === 'member' && COMMUNITY_MEMBER_ACTIONS.has(args.action));
}

/** Frist für diese Anfrage in ms, wenn sie von der üblichen abweicht (COMMAND_TIMEOUTS); sonst null. */
function requestTimeout(t, body = {}) {
  if (t !== 'net.cmd') return null;
  return COMMAND_TIMEOUTS[body?.cmd] || (communityVariant(body) ? 60000 : null);
}

/**
 * Bridges aus den Gateway-Optionen: o.bridges ([{name, socketPath, token}] bzw. schlafend {name, sleeping: true, hello})
 * bzw. – wie bisher – o.bridgeSocket und o.bridgeToken (eine Bridge „main“). Wirft bei ungültigen oder doppelten Namen.
 */
function bridgeConfigs(o) {
  const list = Array.isArray(o.bridges) ? o.bridges : o.bridgeSocket ? [{ name: 'main', socketPath: o.bridgeSocket, token: o.bridgeToken || '' }] : [];
  const seen = new Set();
  return list.map((b, i) => {
    const name = String(b.name || (i === 0 ? 'main' : `bridge${i + 1}`)).toLowerCase();
    if (!NAME.test(name) || RESERVED.has(name)) throw new Error(`Ungültiger Bridge-Name „${name}“ (a–z, 0–9, „-“, „_“, höchstens 32 Zeichen)`);
    if (seen.has(name)) throw new Error(`Bridge „${name}“ doppelt`);
    seen.add(name);
    if (b.sleeping) return { name, socketPath: null, token: '', sleeping: true, hello: b.hello && typeof b.hello === 'object' ? b.hello : null };
    if (!b.socketPath) throw new Error(`Bridge „${name}“ ohne Socket`);
    return { name, socketPath: String(b.socketPath), token: b.token ? String(b.token) : '' };
  });
}

const emptyLink = () => ({ instance: '', lastSeq: 0 });

function normLink(l) {
  return { instance: typeof l?.instance === 'string' ? l.instance : '', lastSeq: Number(l?.lastSeq) || 0 };
}

/** Wohin der Zustand eines Gateways mit einer Bridge gehört: zu der Bridge, die damals die einzige war. */
function legacyTarget(st, configs) {
  if (!configs.length) return 'main';
  const nets = (st.bridge?.networks || []).map((n) => n?.id).filter(Boolean);
  return (
    configs.find((c) => nets.includes(c.name)) ||
    configs.find((c) => c.name === 'main') ||
    configs.find((c) => c.socketPath === DEFAULT_SOCKET) ||
    configs[0]
  ).name;
}

function renameBridge(st, from, to) {
  st.bridges[to] = st.bridges[from];
  delete st.bridges[from];
  for (const map of [st.origin.chats, st.origin.logins]) for (const [k, v] of Object.entries(map)) if (v === from) map[k] = to;
  for (const o of Object.values(st.outbox || {})) if (o?.bridge === from) o.bridge = to;
  if (st.aliases[from]) {
    st.aliases[to] = st.aliases[from];
    delete st.aliases[from];
  }
  if (st.legacyBridge === from) st.legacyBridge = to;
}

/**
 * Zustand (state.json) auf mehrere Bridges umstellen – idempotent. Altzustand einer Bridge (link, bridge) kommt unter die
 * Bridge, die damals die einzige war (legacyTarget); alle Chats, Logins und offenen Sendungen gehören ihr. Liefert true,
 * wenn sich etwas geändert hat (dann gleich speichern).
 */
function migrate(st, configs, log = () => {}) {
  let changed = st.version !== 2;
  st.bridges ??= {};
  st.origin ??= {};
  st.origin.chats ??= {};
  st.origin.logins ??= {};
  st.aliases ??= {};
  st.chats ??= {};
  st.logins ??= {};
  st.outbox ??= {};
  if ('link' in st || 'bridge' in st) {
    const target = legacyTarget(st, configs);
    const link = normLink(st.link);
    if (!st.bridges[target]) {
      st.bridges[target] = { socket: configs.find((c) => c.name === target)?.socketPath ?? null, link, hello: st.bridge || null };
    }
    for (const id of Object.keys(st.chats)) st.origin.chats[id] ??= target;
    for (const id of Object.keys(st.logins)) st.origin.logins[id] ??= target;
    for (const o of Object.values(st.outbox)) if (o && !o.bridge) o.bridge = target;
    st.legacyBridge = target;
    delete st.link;
    delete st.bridge;
    changed = true;
    log(`Zustand der bisherigen Bridge übernommen als Bridge „${target}“ (Instanz ${link.instance.slice(0, 8) || '–'}, seq ${link.lastSeq}, ${Object.keys(st.chats).length} Chats)`);
  }
  const names = new Set(configs.map((c) => c.name));
  for (const c of configs) {
    if (st.bridges[c.name]) continue;
    const old = Object.keys(st.bridges).find((n) => !names.has(n) && st.bridges[n]?.socket && st.bridges[n].socket === c.socketPath);
    if (old) {
      renameBridge(st, old, c.name);
      changed = true;
      log(`Bridge „${old}“ heißt jetzt „${c.name}“ (gleicher Socket ${c.socketPath})`);
    }
  }
  for (const c of configs) {
    const b = (st.bridges[c.name] ??= { socket: c.socketPath, link: emptyLink(), hello: null });
    if (b.socket !== c.socketPath) {
      b.socket = c.socketPath;
      changed = true;
    }
    b.link = normLink(b.link);
    b.hello ??= null;
  }
  st.version = 2;
  return changed;
}

/** Eigene Chat-ID im Gateway für eine Chat-ID, die es bei einer anderen Bridge schon gibt (gleiche Form wie die der Bridge). */
function aliasId(bridgeName, ext) {
  const colon = ext.indexOf(':');
  const server = colon >= 0 ? ext.slice(colon + 1) : 'bridge.meshup.invalid';
  const h = crypto.createHash('sha256').update(`meshup-gateway-chat\u0000${bridgeName}\u0000${ext}`).digest();
  return `!${h.subarray(0, 16).toString('base64url')}:${server}`;
}

const isGhostId = (s) => typeof s === 'string' && /^@[^:\s]+:\S+$/.test(s);

/** Eine Bridge: Konfiguration, BridgeLink (vom Gateway gesetzt) und ihr gespeicherter Zustand. */
class BridgeConn {
  constructor(cfg, data) {
    this.name = cfg.name;
    this.socketPath = cfg.socketPath;
    this.token = cfg.token;
    this.data = data;
    this.link = null;
    this.wasConnected = false;
    /** Ausfall gemeldet (Logins als BRIDGE_UNREACHABLE an die Geräte, nur bei mehreren Bridges). */
    this.downNotified = false;
    this.downAt = 0;
    this.downTimer = null;
    this.presenceError = null;
    /** Schlafend (Mandanten): kein Kindprozess, kein Link – das hello ist die Vorlage aus dem der Besitzer-Bridge. */
    this.sleeping = !!cfg.sleeping;
    if (this.sleeping && cfg.hello) this.data.hello = cfg.hello;
    /** Schlafend erreichbar? (vom Gateway gesetzt: Besitzer-Link verbunden, Haken reachable). */
    this.reachableFn = null;
    /** Laufendes Aufwecken (Gateway.wakeBridge) oder null. */
    this.waking = null;
  }

  /** Für die Geräte erreichbar: verbunden – bzw. schlafend, solange der Besitzer-Link zu dieser Bridge steht. */
  get reachable() {
    return this.sleeping ? !!this.reachableFn?.() : this.connected;
  }

  /** hello der Bridge (NetHello samt features), zuletzt gesehen – auch, solange sie nicht verbunden ist. */
  get hello() {
    return this.data.hello || null;
  }

  get connected() {
    return !!this.link?.connected;
  }

  get networks() {
    return Array.isArray(this.hello?.networks) ? this.hello.networks : [];
  }

  serves(network) {
    return this.networks.some((n) => n?.id === network);
  }

  /** Netze der Bridge für Texte („WhatsApp“, „Snapchat“); vor dem ersten hello ihr Name. */
  get label() {
    const names = this.networks.map((n) => n?.displayName || n?.id).filter(Boolean);
    return names.length ? names.join('/') : `„${this.name}“`;
  }

  /** „Bridge für Snapchat“ bzw. vor dem ersten hello „Bridge „snapchat““. */
  get title() {
    return this.networks.length ? `Bridge für ${this.label}` : `Bridge ${this.label}`;
  }

  /** Hat die verbundene Bridge das Feature im hello genannt? */
  has(feature) {
    return !!this.link?.has(feature);
  }

  /** Feature laut letztem hello (auch ohne Verbindung) – für Sendungen, die warten, bis die Bridge wieder da ist. */
  knows(feature) {
    return Array.isArray(this.hello?.features) && this.hello.features.includes(feature);
  }

  /** Verbunden und kann es – sonst ein Fehler {code, message, retryable}, der das Netz nennt (schlafend: nicht angemeldet). */
  check(feature) {
    if (this.sleeping) return { code: 'not_logged_in', message: `Bei ${this.label} nicht angemeldet`, retryable: false };
    if (!this.connected) return { code: 'network_error', message: `${this.title} nicht verbunden`, retryable: true };
    if (feature && !this.has(feature)) return { code: 'unsupported', message: `Das kann die ${this.title} nicht (${feature})`, retryable: false };
    return null;
  }
}

class Bridges {
  /**
   * @param {{st: object, configs: {name, socketPath, token}[], save?: Function, log?: Function}} o
   *   st: state.json (wird migriert), save: Zustand verzögert speichern.
   */
  constructor({ st, configs, save = () => {}, log = () => {} }) {
    this.st = st;
    this.save = save;
    this.log = log;
    this.migrated = migrate(st, configs, log);
    this.list = configs.map((c) => new BridgeConn(c, st.bridges[c.name]));
    this.byName = new Map(this.list.map((c) => [c.name, c]));
    /** Je Bridge: Chat-ID im Gateway → Chat-ID der Bridge (Umkehrung von aliases). */
    this.reverse = new Map();
    for (const [name, map] of Object.entries(st.aliases)) {
      this.reverse.set(name, new Map(Object.entries(map).map(([ext, internal]) => [internal, ext])));
    }
    /** Login-Vorgang → Bridge (aus net.login und dem Ergebnis von net.login.start; nur im Speicher). */
    this.processes = new Map();
  }

  get primary() {
    return this.list[0] || null;
  }

  get multi() {
    return this.list.length > 1;
  }

  get(name) {
    return (name && this.byName.get(name)) || null;
  }

  /** Bridge, die den Altzustand übernommen hat (Medien ohne Angabe der Bridge stammen von ihr), sonst die erste. */
  get legacy() {
    return this.get(this.st.legacyBridge) || this.primary;
  }

  // ---------------------------------------------------------------- Zuordnung

  forNetwork(network) {
    if (!network) return null;
    return this.list.find((c) => c.serves(network)) || this.get(String(network).toLowerCase());
  }

  forChat(chatId) {
    if (!this.multi) return this.primary;
    const name = this.st.origin.chats[chatId];
    if (name) return this.get(name);
    return this.forNetwork(this.st.chats[chatId]?.network);
  }

  forLogin(login) {
    if (!this.multi) return this.primary;
    const name = this.st.origin.logins[login];
    if (name) return this.get(name);
    return this.forNetwork(this.st.logins[login]?.network);
  }

  /** Ghost → Bridge seines Netzes (aus dem Spiegel bzw. dem Präfix @<netz>_ der Ghost-ID). */
  forGhost(ghostId) {
    if (!this.multi) return this.primary;
    const net = this.st.ghosts?.[ghostId]?.network || /^@([a-z0-9-]+)_/i.exec(String(ghostId))?.[1];
    return this.forNetwork(net);
  }

  forProcess(process) {
    if (!this.multi) return this.primary;
    return this.get(this.processes.get(String(process)));
  }

  /** Bridge mit einem Netz, das diesen Login-Ablauf anbietet. */
  forFlow(flow) {
    return this.list.find((c) => c.networks.some((n) => (n.loginFlows || []).some((f) => f?.id === flow))) || null;
  }

  /**
   * Bridge für eine Anfrage eines Geräts: nach Chat (bzw. parent), Login, Login-Vorgang, Ghost bzw. Netz, beim Login-Start
   * notfalls nach dem Ablauf; ohne Hinweis die erste, die das nötige Feature kann, sonst die erste. null = keine passende
   * (unbekannter Chat bzw. Vorgang, fremdes Netz).
   */
  route(t, body = {}) {
    if (!this.multi) return this.primary;
    const args = body.args && typeof body.args === 'object' ? body.args : {};
    // parent: Community bei community_join und create_group (Bridge-Link 1.23) – ihre Bridge ist zuständig.
    const chatId = body.chatId ?? args.chatId ?? (typeof args.parent === 'string' ? args.parent : undefined);
    if (chatId) {
      const c = this.forChat(chatId);
      if (c) return c;
    }
    const login = body.login ?? args.login;
    if (login) {
      const c = this.forLogin(login);
      if (c) return c;
    }
    if (chatId) return null;
    if (body.process != null) return this.forProcess(body.process);
    const ghost = [args.ghostId, args.identifier, ...(Array.isArray(args.participants) ? args.participants : [])].find(isGhostId);
    if (ghost) {
      const c = this.forGhost(ghost);
      if (c) return c;
    }
    const network = body.network ?? args.network;
    if (network) return this.forNetwork(network);
    if (t === 'net.login.start' && body.flow) {
      const c = this.forFlow(body.flow);
      if (c) return c;
    }
    // Ohne Hinweis (etwa community_create, community.v1): eine Bridge, die das nötige Feature kann – sonst die erste.
    // Bei Community-Befehlen nur Bridges, deren Netz den Befehl laut caps.communityCmds kann (fehlt = alle, wie WhatsApp),
    // und unter mehreren die ohne Einschränkung zuerst: sonst legte „Neue Community“ ohne network bei WhatsApp + Matrix
    // womöglich einen Matrix-Space an (Bridge-Link 1.23, communityCmds seit der Matrix-Erweiterung).
    const feature = requiredFeature(t, body);
    if (feature) {
      const able = this.list.filter((x) => x.has(feature));
      const cmd = feature === 'community.v1' ? communityCmdName(body) : null;
      if (cmd) {
        const allowed = able.filter((x) => communityCmdsOf(x).some((list) => list === null || list.includes(cmd)));
        const c = allowed.find((x) => communityCmdsOf(x).includes(null)) || allowed[0];
        if (c) return c;
      }
      if (able[0]) return able[0];
    }
    return this.primary;
  }

  /** Fehler, wenn route nichts fand. */
  noRoute(t, body = {}) {
    const args = body.args && typeof body.args === 'object' ? body.args : {};
    const network = body.network ?? args.network;
    if (body.chatId ?? args.chatId ?? (typeof args.parent === 'string' ? args.parent : undefined)) return { code: 'no_such_chat', message: 'Chat unbekannt – keine Bridge zuständig', retryable: false };
    if (network) return { code: 'bad_request', message: `Kein Netz „${network}“ an diesem Gateway`, retryable: false };
    if (body.process != null) return { code: 'bad_request', message: 'Login-Vorgang unbekannt', retryable: false };
    return { code: 'network_error', message: 'Keine Bridge eingerichtet', retryable: false };
  }

  /** Gehört der Chat (bzw. Login) zu einer eingerichteten Bridge? Sonst taucht er im Schnappschuss nicht auf. */
  visibleChat(chatId) {
    const n = this.st.origin.chats[chatId];
    return !n || this.byName.has(n);
  }

  visibleLogin(login) {
    const n = this.st.origin.logins[login];
    return !n || this.byName.has(n);
  }

  loginsOf(conn) {
    return Object.values(this.st.logins).filter((l) => l && this.forLogin(l.login) === conn);
  }

  // ---------------------------------------------------------------- Herkunft und Chat-IDs

  claimLogin(conn, login, network) {
    if (typeof login !== 'string' || !login) return;
    const prev = this.st.origin.logins[login];
    if (prev === conn.name) return;
    const known = this.st.logins[login]?.network;
    if (prev && known && network && known !== network) this.log(`Login ${login.slice(0, 6)}… gibt es bei „${prev}“ (${known}) und „${conn.name}“ (${network}) – gilt jetzt für „${conn.name}“`);
    this.st.origin.logins[login] = conn.name;
    this.save();
  }

  forgetChat(chatId) {
    if (this.st.origin.chats[chatId] === undefined) return;
    delete this.st.origin.chats[chatId];
    this.save();
  }

  /** Ist der Chat mit dieser ID (schon im Spiegel) derselbe, den conn meldet? Entscheidend ist das Netz. */
  sameChat(chatId, conn, network) {
    const known = this.st.chats[chatId]?.network;
    if (!known) return true;
    if (network) return network === known;
    return !conn.hello || conn.serves(known);
  }

  /**
   * Chat-ID der Bridge → Chat-ID im Gateway. Unbekannte IDs gehören ab jetzt dieser Bridge. Gehört die ID schon einer
   * anderen: derselbe Chat (gleiches Netz, etwa nach einer Umbenennung) → transfer (nur bei net.chat) übernimmt ihn; ein
   * anderer Chat → eigene, abgeleitete ID für diese Bridge (bleibt für immer gleich).
   */
  inChat(conn, ext, network = null, { transfer = false } = {}) {
    if (typeof ext !== 'string' || !ext) return ext;
    const aliased = this.st.aliases[conn.name]?.[ext];
    if (aliased) {
      // Nach net.chat.gone wieder da: die eigene ID gehört weiter dieser Bridge.
      if (this.st.origin.chats[aliased] !== conn.name) {
        this.st.origin.chats[aliased] = conn.name;
        this.save();
      }
      return aliased;
    }
    const owner = this.st.origin.chats[ext];
    if (!owner) {
      this.st.origin.chats[ext] = conn.name;
      this.save();
      return ext;
    }
    if (owner === conn.name) return ext;
    if (this.sameChat(ext, conn, network)) {
      if (transfer) {
        this.st.origin.chats[ext] = conn.name;
        this.save();
        this.log(`Chat ${ext.slice(0, 12)}… meldet jetzt Bridge „${conn.name}“ (vorher „${owner}“)`);
      }
      return ext;
    }
    const internal = aliasId(conn.name, ext);
    (this.st.aliases[conn.name] ??= {})[ext] = internal;
    if (!this.reverse.has(conn.name)) this.reverse.set(conn.name, new Map());
    this.reverse.get(conn.name).set(internal, ext);
    this.st.origin.chats[internal] = conn.name;
    this.save();
    this.log(`Chat-ID ${ext.slice(0, 12)}… gibt es schon bei Bridge „${owner}“ – bei „${conn.name}“ heißt der Chat ${internal.slice(0, 12)}…`);
    return internal;
  }

  /**
   * Chat-ID der Bridge → Chat-ID im Gateway, ohne etwas zu verändern (Anruf-Signale, Call-Link): eine eigene ID nur, wenn es
   * sie für diese Bridge schon gibt (aus net.chat), sonst bleibt die ID der Bridge.
   */
  knownInChat(conn, ext) {
    return (typeof ext === 'string' && this.st.aliases[conn.name]?.[ext]) || ext;
  }

  /** Chat-ID im Gateway → Chat-ID der Bridge. */
  outChat(conn, chatId) {
    return (typeof chatId === 'string' && this.reverse.get(conn.name)?.get(chatId)) || chatId;
  }

  /** Nachricht der Bridge: Chat-IDs auf die des Gateways (verändert msg.b). */
  mapIn(conn, msg) {
    const b = msg?.b;
    if (!b || typeof b !== 'object') return msg;
    switch (msg.t) {
      case 'net.chat':
        b.chatId = this.inChat(conn, b.chatId, b.network, { transfer: true });
        if (b.parent) b.parent = this.inChat(conn, b.parent, b.network);
        break;
      case 'net.event':
        b.chatId = this.inChat(conn, b.chatId, b.network);
        break;
      case 'net.backfill':
        b.chatId = this.inChat(conn, b.chatId);
        for (const ev of Array.isArray(b.events) ? b.events : []) if (ev && typeof ev === 'object') ev.chatId = this.inChat(conn, ev.chatId, ev.network);
        break;
      case 'net.chat.gone':
      case 'net.receipt':
      case 'net.ack':
      case 'net.typing':
        if (b.chatId) b.chatId = this.inChat(conn, b.chatId);
        break;
      default:
        break;
    }
    return msg;
  }

  /** Anfrage an conn: Chat-IDs auf die der Bridge (neues Objekt); seit Bridge-Link 1.23 auch args.parent (Community). */
  mapOut(conn, body) {
    if (!this.reverse.get(conn.name)?.size || !body || typeof body !== 'object') return body;
    const out = { ...body };
    if (typeof out.chatId === 'string') out.chatId = this.outChat(conn, out.chatId);
    if (out.args && typeof out.args === 'object') {
      const args = { ...out.args };
      if (typeof args.chatId === 'string') args.chatId = this.outChat(conn, args.chatId);
      if (typeof args.parent === 'string') args.parent = this.outChat(conn, args.parent);
      out.args = args;
    }
    return out;
  }

  /**
   * Ergebnis einer Anfrage: Chat-ID auf die des Gateways, Login-Vorgang merken. Treffer der Nutzersuche (search.v1,
   * results[].chatId = schon bestehender Einzelchat) und Gruppen einer Community (community.v1, groups[].chatId) ebenso.
   */
  mapResult(conn, t, data) {
    if (!data || typeof data !== 'object') return data;
    if (typeof data.chatId === 'string') data.chatId = this.inChat(conn, data.chatId);
    if (Array.isArray(data.results)) {
      for (const r of data.results) if (r && typeof r === 'object' && typeof r.chatId === 'string') r.chatId = this.inChat(conn, r.chatId);
    }
    // Gruppen einer Community (community_groups, Bridge-Link 1.23): chatId nur bei Chats, die es gibt.
    if (Array.isArray(data.groups)) {
      for (const g of data.groups) if (g && typeof g === 'object' && typeof g.chatId === 'string') g.chatId = this.inChat(conn, g.chatId);
    }
    if (t === 'net.login.start' && data.process != null) this.noteProcess(conn, data.process);
    return data;
  }

  /** Login-Vorgang gehört zu conn (bis er endet). */
  noteProcess(conn, process, type = null) {
    const key = String(process);
    if (type === 'complete' || type === 'error' || type === 'cancelled') {
      this.processes.delete(key);
      return;
    }
    this.processes.delete(key);
    this.processes.set(key, conn.name);
    if (this.processes.size > PROCESS_LIMIT) this.processes.delete(this.processes.keys().next().value);
  }
}

module.exports = { Bridges, BridgeConn, bridgeConfigs, migrate, legacyTarget, aliasId, requiredFeature, chatFeature, requestTimeout, DEFAULT_SOCKET, NAME };
