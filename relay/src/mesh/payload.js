'use strict';

/**
 * Inhalte der App in CBOR – kompatibel zu kotlinx-serialization (mesh/protocol/Payload.kt, Codec.cbor =
 * Cbor { ignoreUnknownKeys = true }). Was kotlinx dort tut und hier nachgebaut ist:
 *
 *  - Klassen sind Maps mit unbestimmter Länge (0xBF … 0xFF), Felder in Deklarationsreihenfolge.
 *  - Felder mit Standardwert fehlen, wenn sie ihn haben (encodeDefaults = false); Felder ohne Standard stehen immer da.
 *  - `Payload` ist versiegelt: [Typname, Map] als Liste mit unbestimmter Länge, Typname = @SerialName.
 *  - ByteArray mit @ByteString wird ein Byte-String, ohne eine Zahlenliste (je Byte mit Vorzeichen, wie Kotlin-Byte);
 *    Medienfelder (MediaBytesSerializer) schreiben die Zahlenliste und lesen beides.
 *  - Double immer 8 Byte, Float immer 4 Byte, Ganzzahlen so kurz wie möglich.
 *
 * Gelesen wird mit dem allgemeinen Decoder (mesh/cbor.js), dann nach Schema: unbekannte Felder fallen weg, fehlende
 * bekommen ihren Standardwert, ByteArray wird zu Buffer. Unbekannte Typen werfen UnknownPayload – wie die App verwirft
 * das Gateway sie still (und quittiert den Umschlag trotzdem).
 *
 * Geprüft gegen test/vectors/kotlin.json (Kodierung Byte für Byte, Felder gegen die JSON-Fassung aus Kotlin).
 */
const { decode: decodeCbor, Writer, CborError } = require('./cbor');

class UnknownPayload extends Error {}

// Feldtypen: string, int, long, bool, double, float, bytes (@ByteString), intbytes (ByteArray ohne @ByteString),
// media (MediaBytesSerializer), list:<typ>, map (Map<String, String>), sonst ein Klassenname aus CLASSES.
// [name, typ, standard]; standard === REQUIRED: Pflichtfeld ohne Standard (wird immer geschrieben).
const REQUIRED = Symbol('required');
const f = (name, type, def = REQUIRED) => ({ name, type, def });

const CLASSES = {
  FileOffer: [
    f('fileId', 'intbytes'),
    f('name', 'string'),
    f('mime', 'string'),
    f('size', 'long'),
    f('chunkSize', 'int'),
    f('key', 'intbytes'),
    f('hashes', 'media'),
    f('thumbnail', 'media', null),
    f('width', 'int', 0),
    f('height', 'int', 0),
    f('durationMs', 'int', 0),
    // Videonotiz (rund im Chat, FileOffer.videoNote in der App); Netz-Chats: NetContent.videoNote (videonote.v1).
    f('videoNote', 'bool', false),
    // GIF als Video (FileOffer.gif in der App): stumm in Schleife; Netz-Chats: NetContent-Medium mit gif.
    f('gif', 'bool', false),
  ],
  LinkPreviewInfo: [f('url', 'string'), f('title', 'string', null), f('description', 'string', null), f('image', 'media', null)],
  LocationInfo: [
    f('lat', 'double'),
    f('lon', 'double'),
    f('accuracy', 'float', 0),
    f('liveUntil', 'long', 0),
    f('requestId', 'string', null),
    f('name', 'string', null),
    f('address', 'string', null),
    f('liveInNetwork', 'bool', false),
  ],
  PollInfo: [f('options', 'list:string'), f('multiple', 'bool', true), f('endsAt', 'long', null)],
  AlbumInfo: [f('id', 'string'), f('index', 'int'), f('count', 'int', 0), f('videos', 'int', 0)],
  ViewOnceMedia: [
    f('image', 'media', null),
    f('width', 'int', 0),
    f('height', 'int', 0),
    f('audio', 'media', null),
    f('audioDurationMs', 'int', 0),
    f('file', 'FileOffer', null),
    // Netz-Chats (viewonce.v1): wie oft bzw. wie lange nach dem Öffnen laut Netz (NetContent.viewLimit) – nur zur Anzeige.
    f('limitCount', 'int', 0),
    f('limitMs', 'long', 0),
  ],
  LocationRequestInfo: [f('until', 'long')],
  // Einladung in eine Gruppe bzw. Community eines Netzes (Payload.Message.groupInvite, GroupInviteInfo in Payload.kt; Bridge-Link
  // 1.28 groupinvite.v1): JID und Code nur zum Weiterreichen an join_invite, Ablauf (ms, 0 = unbekannt), Name, Einladender,
  // Community, Text des Einladenden, Vorschaubild der Gruppe.
  GroupInviteInfo: [
    f('jid', 'string'),
    f('code', 'string'),
    f('expiresAt', 'long', 0),
    f('name', 'string', null),
    f('inviter', 'string', null),
    f('parent', 'bool', false),
    f('caption', 'string', null),
    f('thumbnail', 'media', null),
  ],
  // Sticker (Payload.Message.sticker, StickerInfo in Payload.kt): das Medium reist wie ein Foto (image) bzw. als
  // Datei-Angebot (file). id = SHA-256 des Mediums als Hex (null = unbekannt, etwa ein Angebot aus dem Netz, das das
  // Gateway nicht geholt hat); lottie = Datei-Angebot mit application/x-lottie+json; label = Beschreibung für Screenreader
  // bzw. Ersatztext (als letztes Feld dazugekommen). Netz-Chats: NetContent.sticker und stickerMeta (sticker.v1).
  StickerInfo: [
    f('id', 'string', null),
    f('emoji', 'string', null),
    f('animated', 'bool', false),
    f('lottie', 'bool', false),
    f('packId', 'string', null),
    f('packName', 'string', null),
    f('publisher', 'string', null),
    f('label', 'string', null),
  ],
  // Erwähnung „@Name“ in text (Payload.kt Mention): id = Kontoschlüssel bzw. in Netz-Chats Ghost-/Besitzer-ID, „*“ = alle;
  // start/length in UTF-16-Einheiten von text, samt „@“. Netz-Chats: NetContent.mentionSpans (mentions.v1).
  Mention: [f('id', 'string'), f('start', 'int'), f('length', 'int')],
  // Eigenes Emoji eines Netzes im Text (Payload.kt CustomEmoji, Bridge-Link 1.19, emoji.v1): [start, start + length) in
  // UTF-16-Einheiten von text, dort steht name (etwa „:steamhappy:“); image = das Bild (fehlt: das des ersten früheren
  // Eintrags derselben Nachricht mit demselben name).
  CustomEmoji: [f('start', 'int'), f('length', 'int'), f('name', 'string'), f('image', 'media', null), f('animated', 'bool', false)],
  // Netze über eine Bridge
  NetNetwork: [f('id', 'string'), f('displayName', 'string'), f('loginFlows', 'list:NetLoginFlow', []), f('caps', 'string', null)],
  NetLoginFlow: [f('id', 'string'), f('name', 'string'), f('description', 'string', '')],
  NetError: [f('code', 'string'), f('message', 'string', null), f('retryable', 'bool', false)],
  NetLoginDisplay: [f('type', 'string'), f('data', 'string', null), f('expiresAt', 'long', 0)],
  NetLoginField: [
    f('id', 'string'),
    f('type', 'string'),
    f('name', 'string'),
    f('description', 'string', null),
    f('pattern', 'string', null),
    f('options', 'list:string', []),
    // Bridge-Link 1.11 (cookielogin.v1): Pflichtfeld und woher die WebView den Wert nimmt.
    f('required', 'bool', false),
    f('sources', 'list:NetLoginSource', []),
  ],
  // Quelle eines Cookie-Login-Felds: type cookie, local_storage, request_header, request_body oder special.
  NetLoginSource: [f('type', 'string'), f('name', 'string'), f('cookieDomain', 'string', null), f('requestUrlRegex', 'string', null)],
  NetMember: [f('id', 'string'), f('name', 'string', null), f('membership', 'string', 'join'), f('role', 'string', null)],
  // Einladung in einen Space (Payload.NetInvite, Bridge-Link 1.27 spaceinvite.v1): wer (Ghost-ID), sein Name, wann.
  NetInvite: [f('by', 'string', null), f('byName', 'string', null), f('at', 'long', 0)],
  NetUserLocal: [
    f('pinned', 'bool', false),
    f('archived', 'bool', false),
    f('mutedUntil', 'long', 0),
    f('markedUnread', 'bool', false),
    f('readUpTo', 'string', null),
    f('favorite', 'bool', null),
  ],
  NetNotice: [f('kind', 'string'), f('text', 'string')],
  NetCall: [
    f('id', 'string'),
    f('state', 'string'),
    f('video', 'bool', false),
    f('group', 'bool', false),
    f('startedAt', 'long', 0),
    f('durationMs', 'long', 0),
    f('elsewhere', 'bool', false),
    // Bridge-Link 1.15 (call.v2): in MeshUp angenommen, abgelehnt bzw. gestartet – als letztes Feld, Standard false.
    f('here', 'bool', false),
  ],
  // Anruf-Signalisierung (Frame CALL_SIGNAL 0x40): die Klasse direkt, ohne Hülle (MeshEngine.sendCallSignal,
  // Codec.cbor.encodeToByteArray(CallSignal.serializer(), …)). Feldreihenfolge wie CallSignal in Payload.kt; net (Anrufe
  // über eine Bridge, Call-Link 1.0, docs/call-link.md) kam als letztes Feld dazu, danach upgrade (Wechsel zu Video mitten
  // im Anruf: OFFER/ACCEPT sagen, dass VIDEO_REQUEST 16, VIDEO_ACCEPT 17 und VIDEO_DECLINE 18 verstanden werden). Das
  // Gateway muss es kennen: Beim Übersetzen einer Chat-ID kodiert es neu, unbekannte Felder fielen dabei weg.
  CallSignal: [
    f('callId', 'string'),
    f('type', 'int'),
    f('reason', 'int', 0),
    f('video', 'bool', false),
    f('groupId', 'string', null),
    f('members', 'list:string', null),
    f('invited', 'list:string', null),
    f('camera', 'bool', false),
    f('again', 'bool', false),
    f('net', 'NetCallRef', null),
    f('upgrade', 'bool', false),
  ],
  // Bezug eines Anrufs auf einen Netz-Chat (CallSignal.net): Chat-ID im Gateway (zur Bridge hin übersetzt), Anruf-ID
  // des Netzes, Login, Ghost des Anrufers, Anzeigename, Netz, Fehler-Einzelheit, wo angenommen, Gruppe (Stufe 4).
  NetCallRef: [
    f('chatId', 'string'),
    f('callId', 'string', null),
    f('login', 'string', null),
    f('sender', 'string', null),
    f('name', 'string', null),
    f('network', 'string', null),
    f('error', 'string', null),
    f('where', 'string', null),
    f('group', 'bool', false),
  ],
  // Frames und Hello (keine Payloads)
  Hello: [
    f('name', 'string'),
    f('about', 'string', ''),
    f('avatarHash', 'intbytes', null),
    f('bannerHash', 'intbytes', null),
    f('relay', 'bool', true),
    f('protocol', 'int', 1),
    f('aboutHidden', 'bool', false),
    f('devices', 'long', 0),
    f('features', 'int', 0),
    f('account', 'intbytes', null),
  ],
  LinkProfile: [f('name', 'string'), f('about', 'string', ''), f('avatar', 'media', null), f('banner', 'media', null), f('pushEndpoint', 'string', null)],
  TypingSignal: [f('groupId', 'string', null), f('typing', 'bool'), f('recording', 'bool', false)],
  PresenceSignal: [f('active', 'bool'), f('lastActiveAgoMs', 'long', null)],
  NetSignal: [f('chatId', 'string'), f('typing', 'bool'), f('user', 'string', null), f('recording', 'bool', false), f('timeoutMs', 'long', 0)],
  // Bridge-Link 1.4 (presence.v1): Online-Status (Frame NET_PRESENCE) und „schaut hin“ (Frame NET_WATCH).
  // status/activity: nur bei online, wenn das Netz sie kennt (Steam: abwesend/beschäftigt, laufendes Spiel).
  NetPresence: [
    f('ghostId', 'string'),
    f('online', 'bool', false),
    f('lastSeen', 'long', 0),
    f('at', 'long', 0),
    f('status', 'string', null),
    f('activity', 'string', null),
  ],
  NetWatch: [f('chatId', 'string'), f('watching', 'bool')],
};

/** Payload-Typen, die das Gateway kennt (Typname → Felder). Andere wirft decodePayload als UnknownPayload. */
const PAYLOADS = {
  msg: [
    f('id', 'string'),
    f('sentAt', 'long'),
    f('groupId', 'string', null),
    f('text', 'string', null),
    f('image', 'media', null),
    f('imageWidth', 'int', 0),
    f('imageHeight', 'int', 0),
    f('replyTo', 'string', null),
    f('audio', 'media', null),
    f('audioDurationMs', 'int', 0),
    f('waveform', 'media', null),
    f('file', 'FileOffer', null),
    f('forwarded', 'bool', false),
    f('link', 'LinkPreviewInfo', null),
    f('location', 'LocationInfo', null),
    f('expiresInMs', 'long', 0),
    f('poll', 'PollInfo', null),
    f('storyId', 'string', null),
    f('album', 'AlbumInfo', null),
    f('viewOnce', 'ViewOnceMedia', null),
    f('radio', 'bool', false),
    f('locationRequest', 'LocationRequestInfo', null),
    f('vcard', 'string', null),
    f('ics', 'string', null),
    f('mentions', 'list:Mention', []),
    f('sharedStory', 'string', null),
    // Sticker: Angaben dazu, das Medium in image bzw. file (ältere Apps überlesen das Feld und zeigen Foto bzw. Datei).
    f('sticker', 'StickerInfo', null),
    f('thread', 'string', null),
    f('replyFallback', 'bool', false),
    // Eigene Emoji eines Netzes als Bild im Text (emoji.v1); ältere Apps überlesen das Feld und zeigen „:name:“.
    f('emojis', 'list:CustomEmoji', []),
    // Einladung in eine Gruppe eines Netzes als Karte (groupinvite.v1); ältere Apps überlesen das Feld und zeigen text.
    f('groupInvite', 'GroupInviteInfo', null),
  ],
  read: [f('ids', 'list:string'), f('at', 'long')],
  profile: [
    f('name', 'string'),
    f('about', 'string', ''),
    f('avatar', 'media', null),
    f('banner', 'media', null),
    f('version', 'long'),
    f('intro', 'bool', false),
    f('pushEndpoint', 'string', null),
    f('viaDirectory', 'bool', false),
  ],
  delete: [f('ids', 'list:string')],
  // Seit editmedia.v1 (Bridge-Link 1.22, nur vom Gateway): neues Medium der Nachricht (image bzw. file, wie an msg) und hideEdited
  // (nicht „bearbeitet“, etwa die HD-Fassung eines WhatsApp-Fotos). Ältere Apps überlesen die Felder.
  edit: [
    f('id', 'string'),
    f('text', 'string'),
    f('editedAt', 'long'),
    f('mentions', 'list:Mention', []),
    f('emojis', 'list:CustomEmoji', []),
    f('image', 'media', null),
    f('imageWidth', 'int', 0),
    f('imageHeight', 'int', 0),
    f('file', 'FileOffer', null),
    f('hideEdited', 'bool', false),
  ],
  // emojiImage (emoji.v1): Die Reaktion ist ein eigenes Emoji eines Netzes – emoji ist sein Kurzname, das das Bild.
  react: [f('messageId', 'string'), f('emoji', 'string'), f('groupId', 'string', null), f('at', 'long'), f('emojiImage', 'media', null)],
  vote: [f('pollId', 'string'), f('choices', 'list:int'), f('groupId', 'string', null), f('at', 'long')],
  timer: [f('groupId', 'string', null), f('disappearingMs', 'long'), f('at', 'long', 0)],
  pin: [f('messageId', 'string'), f('durationMs', 'long'), f('groupId', 'string', null), f('at', 'long')],
  opened: [f('ids', 'list:string'), f('at', 'long')],
  story: [
    f('id', 'string'),
    f('sentAt', 'long'),
    f('kind', 'int'),
    f('text', 'string', null),
    f('background', 'int', 0),
    f('font', 'int', 0),
    f('image', 'media', null),
    f('width', 'int', 0),
    f('height', 'int', 0),
    f('file', 'FileOffer', null),
    f('durationMs', 'int', 0),
    f('expiresInMs', 'long'),
    f('textScale', 'float', 1),
    f('link', 'LinkPreviewInfo', null),
    f('noSave', 'bool', false),
    f('mentions', 'list:Mention', []),
  ],
  'story-view': [f('storyId', 'string'), f('at', 'long'), f('liked', 'bool', null)],
  'story-delete': [f('ids', 'list:string')],
  devices: [f('body', 'bytes'), f('sig', 'bytes')],
  md: [f('listVersion', 'long'), f('inner', 'bytes'), f('features', 'int', 0)],
  mdd: [
    f('listVersion', 'long'),
    f('inner', 'bytes'),
    f('senderVersion', 'long'),
    f('listBody', 'bytes', null),
    f('listSig', 'bytes', null),
    f('push', 'string', null),
    f('features', 'int', 0),
  ],
  'devices-leave': [f('at', 'long')],
  // Netze über eine Bridge (Payload.kt, Plan „MeshUp-Bridges“ §5.4)
  'net-hello': [
    f('version', 'string', ''),
    f('sourceUrl', 'string', ''),
    f('upstream', 'map', {}),
    f('networks', 'list:NetNetwork', []),
    f('gateway', 'string', ''),
    f('connected', 'bool', false),
    f('features', 'list:string', []),
    f('owner', 'string', ''),
    f('name', 'string', ''),
  ],
  'net-state': [
    f('login', 'string'),
    f('network', 'string'),
    f('state', 'string'),
    f('error', 'string', null),
    f('message', 'string', null),
    f('remoteName', 'string', null),
    f('phone', 'string', null),
    f('at', 'long', 0),
    f('phoneLastSeen', 'long', 0),
  ],
  'net-login': [
    f('process', 'string'),
    f('type', 'string'),
    f('network', 'string', ''),
    f('flow', 'string', ''),
    f('step', 'string', null),
    f('instructions', 'string', null),
    f('display', 'NetLoginDisplay', null),
    f('fields', 'list:NetLoginField', []),
    f('webauthn', 'bytes', null),
    f('url', 'string', null),
    f('loginId', 'string', null),
    f('error', 'NetError', null),
    // Bridge-Link 1.11 (cookielogin.v1): WebView des Cookie-Logins.
    f('userAgent', 'string', null),
    f('waitForUrl', 'string', null),
    f('extractJs', 'string', null),
    f('hidden', 'bool', false),
  ],
  'net-login-start': [f('flow', 'string'), f('network', 'string', null), f('override', 'string', null)],
  'net-login-submit': [f('process', 'string'), f('input', 'map', {}), f('cookies', 'map', {}), f('webauthn', 'bytes', null)],
  'net-login-cancel': [f('process', 'string')],
  'net-logout': [f('login', 'string')],
  'net-chat': [
    f('chatId', 'string'),
    f('network', 'string'),
    f('kind', 'string'),
    f('login', 'string', null),
    f('remoteId', 'string', null),
    f('name', 'string', null),
    f('topic', 'string', null),
    f('avatar', 'string', null),
    f('dmWith', 'string', null),
    f('members', 'list:NetMember', []),
    f('parent', 'string', null),
    f('caps', 'string', null),
    f('disappearingMs', 'long', 0),
    f('userLocal', 'NetUserLocal', null),
    // Seit Bridge-Link 1.14: Zahl aller Mitglieder, wenn members gekürzt ist (0 = keine Angabe).
    f('memberCount', 'int', 0),
    // Seit Bridge-Link 1.21 (block.v1): Kontakt des Einzelchats im Netz blockiert.
    f('blocked', 'bool', false),
    // Seit Bridge-Link 1.23 (community.v1, docs/communities.md): nur Admins senden, Info nur für Admins, Ankündigungsgruppe,
    // ich bin Admin.
    f('announce', 'bool', false),
    f('locked', 'bool', false),
    f('defaultSub', 'bool', false),
    f('selfAdmin', 'bool', false),
    // Seit Bridge-Link 1.25 (readonly.v1, docs/netze.md): darf ich hier nicht schreiben (null = unbekannt), wer darf (admin,
    // moderator) und bei Matrix die nötige und die eigene Stufe.
    f('readOnly', 'bool', null),
    f('sendRole', 'string', null),
    f('sendLevel', 'int', null),
    f('ownLevel', 'int', null),
    // Seit Bridge-Link 1.27 (spaceinvite.v1, docs/communities.md): Einladung in einen Space – eine Anfrage, keine Community.
    f('invite', 'NetInvite', null),
    // Seit Bridge-Link 1.28 (threadreplies.v1, docs/netze.md): in Threads darf ich trotz readOnly antworten (Kommentare).
    f('threadReplies', 'bool', false),
  ],
  'net-chat-gone': [f('chatId', 'string'), f('reason', 'string', null)],
  'net-ghost': [
    f('ghostId', 'string'),
    f('network', 'string'),
    f('name', 'string', null),
    f('avatar', 'string', null),
    f('identifiers', 'list:string', []),
    f('isBot', 'bool', false),
    f('about', 'string', null),
    f('aboutAt', 'long', 0),
    f('business', 'string', null),
    f('lastSeen', 'long', 0),
    f('infoAt', 'long', 0),
  ],
  'net-ev': null, // = CLASSES.NetEvent, unten
  // opened (viewonce.v1, Bridge-Link 1.21): genau die Einmal-Ansicht upTo wurde geöffnet.
  'net-rr': [f('chatId', 'string'), f('reader', 'string'), f('upTo', 'string'), f('at', 'long', 0), f('delivered', 'bool', false), f('played', 'bool', false), f('opened', 'bool', false)],
  'net-ack': [
    f('chatId', 'string'),
    f('ok', 'bool'),
    f('txn', 'string', null),
    f('eventId', 'string', null),
    f('error', 'NetError', null),
    f('deliveredTo', 'list:string', []),
    f('at', 'long', 0),
  ],
  'net-bf': [f('chatId', 'string'), f('events', 'list:NetEvent', []), f('forward', 'bool', false), f('more', 'bool', false)],
  'net-send': [f('chatId', 'string'), f('txn', 'string'), f('inner', 'bytes'), f('login', 'string', null)],
  // mirrorOnly (Merkmal readmirror.v1 des Gateways): nur an die anderen eigenen Geräte, keine Lesebestätigung ins Netz.
  // opened (viewonce.v1): genau die Einmal-Ansicht eventId wurde geöffnet.
  'net-read': [f('chatId', 'string'), f('eventId', 'string'), f('at', 'long', 0), f('mirrorOnly', 'bool', false), f('played', 'bool', false), f('opened', 'bool', false)],
  'net-cmd': [f('id', 'string'), f('cmd', 'string'), f('args', 'string', null)],
  'net-result': [f('id', 'string'), f('ok', 'bool'), f('error', 'NetError', null), f('data', 'string', null)],
  'net-sync': [f('active', 'bool'), f('chats', 'int', 0), f('chatsDone', 'int', 0), f('messages', 'long', 0), f('at', 'long', 0)],
  // Mehrere Net*-Payloads in einem Umschlag (Payload.NetBatch, nur an Geräte mit Hello.FEATURE_NET_BATCH): je Payload
  // 4 Byte Länge (big-endian) und ihre Bytes, siehe packBatch.
  'net-batch': [f('items', 'bytes')],
  'net-pair': [f('secret', 'bytes'), f('name', 'string', '')],
  'net-unpair': [f('at', 'long')],
};
CLASSES.NetEvent = [
  f('chatId', 'string'),
  f('eventId', 'string'),
  f('sender', 'string'),
  f('at', 'long'),
  f('network', 'string', ''),
  f('login', 'string', null),
  f('fromMe', 'bool', false),
  f('txn', 'string', null),
  f('inner', 'bytes', null),
  f('notice', 'NetNotice', null),
  f('silent', 'bool', false),
  f('call', 'NetCall', null),
];
PAYLOADS['net-ev'] = CLASSES.NetEvent;

// ---------------------------------------------------------------- Schreiben

function isDefault(value, def) {
  if (def === REQUIRED) return false;
  if (value === undefined) return true;
  if (def === null) return value === null;
  if (Array.isArray(def)) return Array.isArray(value) && value.length === 0 && def.length === 0;
  if (typeof def === 'object') return value && typeof value === 'object' && Object.keys(value).length === 0 && Object.keys(def).length === 0;
  if (typeof def === 'number' && typeof value === 'number') return Object.is(value, def) || value === def;
  return value === def;
}

/** Wie kotlinx-ByteArraySerializer: unbestimmte Liste, je Byte eine Zahl mit Vorzeichen. */
function writeIntBytes(w, bytes) {
  w.startArray();
  for (const b of bytes) w.int(b > 127 ? b - 256 : b);
  w.end();
}

function writeValue(w, type, value, opts) {
  if (value === null || value === undefined) return w.nil();
  if (type.startsWith('list:')) {
    const inner = type.slice(5);
    if (opts.definite) w.head(4, value.length);
    else w.startArray();
    for (const v of value) writeValue(w, inner, v, opts);
    if (!opts.definite) w.end();
    return undefined;
  }
  switch (type) {
    case 'string':
      return w.text(value);
    case 'int':
    case 'long':
      return w.int(value);
    case 'bool':
      return w.bool(value);
    case 'double':
      return w.float64(value);
    case 'float':
      return w.float32(value);
    case 'bytes':
      return w.bstr(Buffer.from(value));
    case 'intbytes':
      // ByteArray ohne @ByteString liest kotlinx nur als Zahlenliste.
      return writeIntBytes(w, Buffer.from(value));
    case 'media':
      return opts.byteStrings ? w.bstr(Buffer.from(value)) : writeIntBytes(w, Buffer.from(value));
    case 'map': {
      const keys = Object.keys(value);
      if (opts.definite) w.head(5, keys.length);
      else w.startMap();
      for (const k of keys) {
        w.text(k);
        w.text(value[k]);
      }
      if (!opts.definite) w.end();
      return undefined;
    }
    default:
      return writeClass(w, CLASSES[type], value, opts, type);
  }
}

function writeClass(w, fields, obj, opts, name = '?') {
  if (!fields) throw new CborError(`Schema für ${name} fehlt`);
  const present = fields.filter((fd) => {
    const v = obj[fd.name];
    if (fd.def === REQUIRED && (v === undefined || v === null)) throw new CborError(`${name}.${fd.name} fehlt`);
    return opts.encodeDefaults ? v !== undefined || fd.def !== REQUIRED : !isDefault(v, fd.def);
  });
  if (opts.definite) w.head(5, present.length);
  else w.startMap();
  for (const fd of present) {
    w.text(fd.name);
    writeValue(w, fd.type, obj[fd.name] === undefined ? fd.def : obj[fd.name], opts);
  }
  if (!opts.definite) w.end();
}

const KOTLINX = { definite: false, encodeDefaults: false, byteStrings: false };
/**
 * Wie KOTLINX, aber Medienfelder als CBOR-Byte-String (MediaBytesSerializer Schritt 2): Alle Apps mit Net*-Payloads lesen
 * beides; ein Umschlag fasst so ~760 KB Mediendaten statt ~420 KB (Bilder und Sprachnachrichten bis 600 KiB inline).
 */
const BYTE_STRINGS = { ...KOTLINX, byteStrings: true };

/** Payload {$type, …Felder} → CBOR wie Codec.encodePayload ($type = @SerialName, etwa "msg" oder "net-ev"). */
function encodePayload(payload, opts = KOTLINX) {
  const type = payload.$type;
  const fields = PAYLOADS[type];
  if (!fields) throw new UnknownPayload(`Unbekannter Payload-Typ ${type}`);
  const w = new Writer();
  w.startArray();
  w.text(type);
  writeClass(w, fields, payload, opts, type);
  w.end();
  return w.result();
}

/** Klasse (Hello, LinkProfile, NetSignal …) → CBOR wie Codec.cbor.encodeToByteArray. */
function encodeClass(name, obj, opts = KOTLINX) {
  const w = new Writer();
  writeClass(w, CLASSES[name], obj, opts, name);
  return w.result();
}

// ---------------------------------------------------------------- Lesen

function toBytes(v, where) {
  if (Buffer.isBuffer(v)) return v;
  if (Array.isArray(v)) {
    const out = Buffer.alloc(v.length);
    v.forEach((b, i) => {
      if (typeof b !== 'number' || b < -128 || b > 255 || !Number.isInteger(b)) throw new CborError(`${where}: kein Byte`);
      out[i] = b & 0xff;
    });
    return out;
  }
  throw new CborError(`${where}: keine Bytes`);
}

function readValue(type, v, where) {
  if (v === null) return null;
  if (type.startsWith('list:')) {
    if (!Array.isArray(v)) throw new CborError(`${where}: keine Liste`);
    return v.map((x, i) => readValue(type.slice(5), x, `${where}[${i}]`));
  }
  switch (type) {
    case 'string':
      if (typeof v !== 'string') throw new CborError(`${where}: kein Text`);
      return v;
    case 'int':
    case 'long':
      if (typeof v === 'bigint') return v;
      if (typeof v !== 'number' || !Number.isInteger(v)) throw new CborError(`${where}: keine Ganzzahl`);
      return v;
    case 'bool':
      if (typeof v !== 'boolean') throw new CborError(`${where}: kein Wahrheitswert`);
      return v;
    case 'double':
    case 'float':
      if (typeof v !== 'number') throw new CborError(`${where}: keine Zahl`);
      return v;
    case 'bytes':
    case 'intbytes':
    case 'media':
      return toBytes(v, where);
    case 'map': {
      if (!v || typeof v !== 'object' || Array.isArray(v) || v instanceof Map) throw new CborError(`${where}: keine Map`);
      const out = {};
      for (const k of Object.keys(v)) out[k] = readValue('string', v[k], `${where}.${k}`);
      return out;
    }
    default:
      return readClass(CLASSES[type], v, `${where}<${type}>`);
  }
}

function readClass(fields, v, where) {
  if (!fields) throw new CborError(`${where}: Schema fehlt`);
  if (!v || typeof v !== 'object' || Array.isArray(v) || v instanceof Map) throw new CborError(`${where}: keine Map`);
  const out = {};
  for (const fd of fields) {
    const raw = v[fd.name];
    if (raw === undefined) {
      if (fd.def === REQUIRED) throw new CborError(`${where}.${fd.name} fehlt`);
      out[fd.name] = Array.isArray(fd.def) ? [] : fd.def && typeof fd.def === 'object' ? {} : fd.def;
    } else {
      out[fd.name] = readValue(fd.type, raw, `${where}.${fd.name}`);
    }
  }
  return out;
}

/**
 * CBOR → Payload {$type, …Felder}; unbekannte Typen → UnknownPayload, kaputte Daten → CborError. Der Typ steht unter $type,
 * weil manche Payloads selbst ein Feld „type“ haben (NetLoginStep).
 */
function decodePayload(bytes) {
  const v = decodeCbor(bytes);
  if (!Array.isArray(v) || v.length !== 2 || typeof v[0] !== 'string') throw new CborError('Payload: keine versiegelte Klasse');
  const fields = PAYLOADS[v[0]];
  if (!fields) throw new UnknownPayload(`Unbekannter Payload-Typ ${v[0]}`);
  return { $type: v[0], ...readClass(fields, v[1], v[0]) };
}

/** CBOR → Klasse (Hello, LinkProfile, NetSignal, TypingSignal, PresenceSignal, CallSignal). */
function decodeClass(name, bytes) {
  return readClass(CLASSES[name], decodeCbor(bytes), name);
}

/** Kodierte Payloads für Payload.NetBatch aneinanderhängen: je 4 Byte Länge (big-endian) und die Bytes. */
function packBatch(list) {
  const parts = [];
  for (const b of list) {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(b.length, 0);
    parts.push(len, b);
  }
  return Buffer.concat(parts);
}

/** Gegenstück zu packBatch (für Tests); Abgeschnittenes am Ende fällt weg. */
function unpackBatch(bytes) {
  const out = [];
  let i = 0;
  while (i + 4 <= bytes.length) {
    const n = bytes.readUInt32BE(i);
    if (i + 4 + n > bytes.length) break;
    out.push(bytes.subarray(i + 4, i + 4 + n));
    i += 4 + n;
  }
  return out;
}

module.exports = {
  packBatch,
  unpackBatch,
  encodePayload,
  decodePayload,
  encodeClass,
  decodeClass,
  writeClass,
  readClass,
  UnknownPayload,
  BYTE_STRINGS,
  PAYLOADS,
  CLASSES,
  REQUIRED,
  field: f,
};
