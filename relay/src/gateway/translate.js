'use strict';

/**
 * Übersetzung zwischen dem netzneutralen Inhalt des Bridge-Links (NetContent, docs/bridge-link.md §5) und den
 * MeshUp-Payloads. Die Umwandlung Matrix ⇄ NetContent macht die Bridge; hier nur noch NetContent ⇄ Payload:
 *
 *  - Richtung Geräte: NetEvent.inner = ein vorhandener Payload (Message, Edit, Delete, Reaction, Vote, ChatTimer), dessen
 *    ID die Ereignis-ID ist; was sich nicht abbilden lässt, wird ein Systemhinweis (NetNotice).
 *  - Richtung Bridge: NetSend.inner (Message, Edit, Delete, Reaction, Vote, ChatTimer) → NetContent.
 *  - P7 (Bridge-Link 1.3, rich.v1): Standort mit Name, Adresse und Live-Kennung, Kontakte (vCard), Termine (iCalendar),
 *    Umfragen und Stimmen in beide Richtungen. Stimmen tragen beim Netz die Options-IDs, in MeshUp den Index der Antwort.
 *  - Kompatibilitätsmodus (Übergang bis P3): ein Ereignis als Textzeile „[WA] Name: Text“ für Apps ohne Net*-Payloads.
 *
 * Medien (P5): Was gateway.js für ein Medium vorbereitet hat (inline: image/audio, sonst file = FileOffer; media.js), setzt
 * contentToPayload in die Nachricht; die Beschreibung („📷 Bild – Bildunterschrift“) bleibt der Rückfall, wenn es nicht
 * ging, und die Fassung für den Kompatibilitätsmodus. Richtung Bridge beschreibt mediaToContent, was hochgeladen wurde.
 *
 * Linkvorschau (Bridge-Link 1.7, preview.v1): NetContent.preview ⇄ Payload.Message.link (LinkPreviewInfo). Das Vorschaubild
 * geht wie Medien nie inline über den Link: gateway.js holt es per media.get (previewImage) bzw. lädt es vorher per
 * media.put hoch (opts.previewImage = URI). Bei WhatsApp erzeugt der Absender die Vorschau – ohne sie sähen die Empfänger
 * im Netz nur den nackten Link.
 *
 * Videonotizen (Bridge-Link 1.12, videonote.v1): NetContent.videoNote ⇄ FileOffer.videoNote am Video (Payload.Message.file);
 * beim Senden geht das Vorschaubild des Angebots als media.thumb mit (gateway.js uploadMedia). Ohne das Feature der Bridge
 * geht eine Videonotiz als normales Video.
 * Alben (Bridge-Link 1.8, album.v1): NetContent.album ⇄ Payload.Message.album (AlbumInfo: id, index, count, videos) – nur an
 * Fotos und Videos. Aus dem Netz trägt jedes Foto bzw. Video eines Albums dieselbe ID, die App zeigt die Teile als Raster;
 * aus MeshUp braucht die Bridge count und videos, um das Album im Netz vor dem ersten Teil anzukündigen.
 *
 * Anrufe (Bridge-Link 1.9, call.v1): NetContent „call“ → NetEvent.call (NetCall: id, state, video, group, startedAt,
 * durationMs, elsewhere) – je Zustand eines Anrufs ein Ereignis, die App führt sie über die Anruf-ID zu einem Eintrag in
 * Anrufliste und Chat zusammen. Ältere Apps kennen NetEvent.call nicht; für sie hängt gateway.js an das erste Ereignis
 * eines Anrufs einen Hinweis (NetNotice „call“) mit einer lesbaren Zeile. Seit Bridge-Link 1.15 (call.v2) trägt NetCall
 * here: der Anruf wurde in MeshUp angenommen, abgelehnt bzw. aus MeshUp gestartet (Call-Link, docs/call-link.md) – die
 * Zeile sagt dann „in MeshUp“ statt „am Handy“.
 *
 * Erwähnungen (Bridge-Link 1.13, mentions.v1): NetContent.mentionSpans [{id, start, length}] ⇄ Payload.Message.mentions bzw.
 * Payload.Edit.mentions – id = Ghost-ID bzw. Besitzer-ID der Bridge (in der App: ich), „*“ = alle im Chat; start/length in
 * UTF-16-Einheiten des Texts, der Bereich umfasst das sichtbare „@Name“ samt „@“. Der Text trägt den Namen immer im Klartext:
 * Ältere Apps und Bridges ohne das Feature zeigen bzw. senden nur ihn. Richtung Bridge geht dazu NetContent.mentions (die
 * IDs ohne „*“), beides nur an eine Bridge mit mentions.v1.
 *
 * Sticker (Bridge-Link 1.1 NetContent.sticker und media.kind „sticker“, seit 1.16 sticker.v1 mit stickerMeta {emoji,
 * label, packId, packName, publisher, animated, lottie}) ⇄ Payload.Message.sticker (StickerInfo). Aus dem Netz: WebP, PNG
 * bzw. APNG, GIF (Discord) und JPEG wie ein Foto in image bzw. als Datei-Angebot, Lottie (application/x-lottie+json,
 * entpackt, meist ohne size) immer als Datei-Angebot „sticker.json“, mit dem Standbild als Vorschau, wenn das Netz eins hat;
 * dazu StickerInfo, ohne Text – nur Lottie trägt „Sticker“ für ältere Apps, die sonst bloß eine Datei sähen. Alte animierte
 * Formate (video/lottie+json, application/was, gzip) bleiben eine Beschreibung. Gelesen wird tolerant: sticker auch als
 * Objekt mit den Angaben, emojis als Liste, Pakete auch als pack {id, name, publisher}, IDs auch als Zahl. Aus MeshUp: ein
 * WebP-Sticker geht als sticker: true mit media.kind „sticker“ (512 × 512) an die Bridge, ohne Text; mit sticker.v1 dazu
 * stickerMeta. Ob das Netz bzw. der Chat Sticker nimmt, weiß die Bridge (caps.stickerSend, sonst schickt sie ein Bild);
 * Lottie aus MeshUp geht nicht.
 *
 * Eigene Emoji (Bridge-Link 1.19, emoji.v1): NetContent.emojiSpans [{start, length, name, uri, animated}] an msg und edit →
 * Payload.Message.emojis bzw. Payload.Edit.emojis (CustomEmoji {start, length, name, image, animated}); NetContent.emojiUri an
 * react → Payload.Reaction.emojiImage (emoji bleibt der Kurzname). Die Bilder holt gateway.js (opts.emojiImages: URI →
 * Bytes); ein Span ohne Bild fällt weg, der Kurzname steht ohnehin im Text. Dasselbe Bild je Nachricht nur einmal (am ersten
 * Eintrag eines name). Nur Richtung Geräte.
 *
 * Status (P6): NetContent „story“ ⇄ Payload.Story – Text mit Hintergrund (ARGB) und Schrift (netzneutral wie in MeshUp:
 * 0 normal, 1 Serifen, 2 Schreibschrift), Bild inline bzw. als Datei-Angebot, Video als Datei-Angebot. Die Laufzeit gilt
 * ab NetEvent.at (Zeit des Netzes); expiresInMs ist immer die volle Laufzeit eines Status.
 *
 * Einladungen in Gruppen (Bridge-Link 1.28, groupinvite.v1): NetContent.groupInvite → Payload.Message.groupInvite (GroupInviteInfo:
 * jid, code, expiresAt, name, inviter, parent, caption, thumbnail) – die App zeigt eine Karte mit „Beitreten“ (net-cmd
 * join_invite), text bleibt der Hinweis des Connectors für ältere Apps. Das Vorschaubild holt gateway.js wie das einer
 * Linkvorschau (previewSource), auch im Verlauf. Einmal-Ansichten, die nur am Handy aufgehen (viewonceunavailable.v1), sind ein
 * notice mit kind view_once_unavailable – sie gehen unverändert als NetNotice an die Geräte.
 *
 * Linkvorschau an Text-Status (Bridge-Link 1.10, statuspreview.v1): NetContent.preview im Status-Chat ⇄ Payload.Story.link,
 * dieselben Felder und Regeln wie an Nachrichten (preview.v1), nur an Text-Status – nicht an Fotos und Videos. Das
 * Vorschaubild holt bzw. lädt gateway.js wie bei Nachrichten.
 */

const crypto = require('node:crypto');

const LABELS = { whatsapp: 'WA', snapchat: 'Snapchat', signal: 'Signal', telegram: 'TG', discord: 'Discord', matrix: 'Matrix' };
/** Volle Namen der Netze für Anrufzeilen („WhatsApp-Anruf in MeshUp“). */
const NAMES = { whatsapp: 'WhatsApp', snapchat: 'Snapchat', signal: 'Signal', telegram: 'Telegram', discord: 'Discord', matrix: 'Matrix' };

/** Teile eines Albums höchstens (MAX_ALBUM in der App) und die Form einer Album-ID (MESSAGE_ID in der App). */
const ALBUM_MAX = 100;
const ALBUM_ID = /^[A-Za-z0-9-]{1,64}$/;

/**
 * Album-Angabe prüfen (beide Richtungen): {id, index} und – nur wenn stimmig – count (≥ 2) und videos (≤ count); null, wenn
 * sie nicht taugt. Eine ID in anderer Form wird zu 32 Hex-Zeichen (gleich für alle Teile desselben Albums).
 */
function albumInfo(a) {
  if (!a || typeof a !== 'object' || typeof a.id !== 'string' || !a.id) return null;
  const id = ALBUM_ID.test(a.id) ? a.id : crypto.createHash('sha256').update(a.id).digest('hex').slice(0, 32);
  const index = Number(a.index ?? 0);
  if (!Number.isInteger(index) || index < 0 || index >= ALBUM_MAX) return null;
  const out = { id, index };
  const count = Number(a.count) || 0;
  const videos = Number(a.videos) || 0;
  if (Number.isInteger(count) && Number.isInteger(videos) && count >= 2 && count <= ALBUM_MAX && videos >= 0 && videos <= count) {
    out.count = count;
    if (videos) out.videos = videos;
  }
  return out;
}

/** Medium, das bei WhatsApp & Co. Teil eines Albums sein kann. */
function albumKind(kind) {
  return kind === 'image' || kind === 'video';
}

/** Höchstens so viele Erwähnungen je Nachricht (wie Mentions.MAX in der App) und so lang eine ID. */
const MENTION_MAX = 100;
const MENTION_ID_MAX = 255;

/**
 * Erwähnungen prüfen (beide Richtungen): nur Bereiche, die ganz in text liegen, mit „@“ beginnen und sich nicht überlappen,
 * nach Lage sortiert, höchstens MENTION_MAX; offset verschiebt sie (Text mit vorangestellter Beschreibung). [] = keine.
 */
function mentionSpans(list, text, offset = 0) {
  if (!Array.isArray(list) || typeof text !== 'string' || !text) return [];
  const spans = list
    .filter((m) => m && typeof m.id === 'string' && m.id && m.id.length <= MENTION_ID_MAX && Number.isInteger(m.start) && Number.isInteger(m.length))
    .map((m) => ({ id: m.id, start: m.start + offset, length: m.length }))
    .filter((m) => m.start >= 0 && m.length >= 2 && m.start + m.length <= text.length && text[m.start] === '@')
    .sort((a, b) => a.start - b.start);
  const out = [];
  for (const m of spans) {
    if (out.length && m.start < out[out.length - 1].start + out[out.length - 1].length) continue;
    out.push(m);
    if (out.length >= MENTION_MAX) break;
  }
  return out;
}

/** Erwähnungen der App → Felder des NetContent (mentionSpans und die IDs in mentions, ohne „*“ = alle); {} = keine. */
function mentionContent(list, text) {
  const spans = mentionSpans(list, text);
  if (!spans.length) return {};
  const ids = [...new Set(spans.map((m) => m.id).filter((id) => id !== '*'))];
  return { mentionSpans: spans, ...(ids.length ? { mentions: ids } : {}) };
}

/** Höchstens so viele eigene Emoji je Nachricht (emoji.v1) und so lang ihr Kurzname. */
const EMOJI_MAX = 100;
const EMOJI_NAME_MAX = 100;

/**
 * Eigene Emoji (emoji.v1) → CustomEmoji der App: nur Spans mit Bild (images: URI → Bytes), ganz in text, dort steht name,
 * nicht überlappend, nach Lage sortiert, höchstens EMOJI_MAX; offset verschiebt sie (Beschreibung vor dem Text). Das Bild
 * steht nur am ersten Eintrag eines name. [] = keine.
 */
function customEmojis(list, text, images, offset = 0) {
  if (!Array.isArray(list) || !list.length || typeof text !== 'string' || !text || !images || !images.size) return [];
  const spans = list
    .filter((s) => s && typeof s.uri === 'string' && typeof s.name === 'string' && s.name && s.name.length <= EMOJI_NAME_MAX &&
      Number.isInteger(s.start) && Number.isInteger(s.length) && s.length > 0)
    .map((s) => ({ ...s, start: s.start + offset }))
    .filter((s) => s.start >= 0 && s.start + s.length <= text.length && text.slice(s.start, s.start + s.length) === s.name)
    .sort((a, b) => a.start - b.start);
  const out = [];
  const shown = new Set();
  let end = 0;
  for (const s of spans) {
    const image = images.get(s.uri);
    if (s.start < end || !image) continue;
    const e = { start: s.start, length: s.length, name: s.name };
    if (!shown.has(s.name)) {
      e.image = image;
      shown.add(s.name);
    }
    if (s.animated) e.animated = true;
    out.push(e);
    end = s.start + s.length;
    if (out.length >= EMOJI_MAX) break;
  }
  return out;
}

/** URIs der Bilder eigener Emoji eines Ereignisses (emoji.v1), ohne Doppelte. */
function emojiUris(c) {
  if (!c) return [];
  const uris = new Set();
  if ((c.type === 'msg' || c.type === 'edit') && Array.isArray(c.emojiSpans)) {
    for (const s of c.emojiSpans) if (typeof s?.uri === 'string' && s.uri) uris.add(s.uri);
  }
  if (c.type === 'react' && c.emoji && typeof c.emojiUri === 'string' && c.emojiUri) uris.add(c.emojiUri);
  return [...uris];
}

/** Lottie-Sticker (sticker.v1): entpacktes Lottie-JSON, als Datei-Angebot „sticker.json“ bis LOTTIE_MAX, darüber Beschreibung. */
const LOTTIE_MIME = 'application/x-lottie+json';
const LOTTIE_NAME = 'sticker.json';
const LOTTIE_MAX = 2 * 1024 * 1024;
/** Mit stickerMeta.lottie gilt auch das als Lottie. */
const LOTTIE_ALT_MIMES = new Set(['application/json', 'application/lottie+json']);
/**
 * Sticker-Bilder, die in MeshUp Sticker sein können (in image bzw. als Angebot): WebP, PNG/APNG und GIF (Discord), JPEG.
 * Andere (WebM-Video) kommen wie bisher als Medium.
 */
const STICKER_IMAGE = /^image\/(webp|png|apng|gif|jpeg)$/;
/** Animierte Sticker in alten Formaten (ohne sticker.v1): nur als Beschreibung. gzip (Telegram .tgs) nur an Stickern. */
const LEGACY_ANIMATED = new Set(['video/lottie+json', 'application/was']);
const GZIP_MIMES = new Set(['application/gzip', 'application/x-gzip', 'application/x-tgsticker']);
/** Seitenlänge eines Stickers (WhatsApp: 512 × 512) und Grenzen der Angaben. */
const STICKER_SIZE = 512;
const STICKER_TEXT_MAX = 256;
const STICKER_LABEL_MAX = 500;
const STICKER_EMOJI_MAX = 32;
/** Text nur aus Emoji (manche Netze legen das Emoji des Stickers als Text ab). */
const EMOJI_ONLY = /^[\p{Extended_Pictographic}\p{Emoji_Component}\u200d\ufe0f\s]+$/u;
const EMOJI_ANY = /[\p{Extended_Pictographic}\p{Regional_Indicator}]/u;

/** MIME ohne Parameter, klein. */
function baseMime(mime) {
  return String(mime || '').toLowerCase().split(';')[0].trim();
}

const isObject = (v) => !!v && typeof v === 'object' && !Array.isArray(v) && !Buffer.isBuffer(v) && !(v instanceof Uint8Array);

/** Ist der NetContent ein Sticker? sticker (true bzw. Objekt), media.kind „sticker“, stickerMeta an einem Medium oder Lottie. */
function isSticker(c) {
  if (!c) return false;
  return !!c.sticker || c.media?.kind === 'sticker' || (!!c.media && isObject(c.stickerMeta)) || baseMime(c.media?.mime) === LOTTIE_MIME;
}

/** Wo die Angaben zum Sticker stehen können: stickerMeta (sticker.v1), sticker als Objekt, am Medium. */
function stickerSources(c) {
  return [c?.stickerMeta, c?.sticker, c?.media?.stickerMeta, c?.media?.sticker].filter(isObject);
}

/** Erster gesetzte Wert unter keys (auch „pack.id“) in den Quellen. */
function firstOf(sources, ...keys) {
  for (const s of sources) {
    for (const k of keys) {
      const v = k.split('.').reduce((o, p) => (isObject(o) ? o[p] : undefined), s);
      if (v !== undefined && v !== null && v !== '') return v;
    }
  }
  return undefined;
}

/** Emoji(s) als ein Text (auch aus einer Liste), höchstens STICKER_EMOJI_MAX Zeichen; null = keins. */
function emojiOf(v) {
  const t = (Array.isArray(v) ? v : [v])
    .filter((x) => typeof x === 'string')
    .map((x) => x.trim())
    .filter(Boolean)
    .join('');
  if (!t) return null;
  const chars = [...t];
  return chars.length <= STICKER_EMOJI_MAX ? t : chars.slice(0, STICKER_EMOJI_MAX).join('');
}

/** Text, der nur aus Emoji besteht (ohne Leerraum), sonst null. */
function emojiText(text) {
  const t = typeof text === 'string' ? text.trim() : '';
  if (!t || [...t].length > STICKER_EMOJI_MAX || !EMOJI_ONLY.test(t) || !EMOJI_ANY.test(t)) return null;
  return t.replace(/\s+/g, '');
}

/** ID eines Pakets: Text bzw. Zahl (Telegram), höchstens STICKER_TEXT_MAX Zeichen (sonst keine – gekürzt taugt sie nicht). */
function stickerId(v) {
  const t = typeof v === 'number' || typeof v === 'bigint' ? String(v) : typeof v === 'string' ? v.trim() : '';
  return t && t.length <= STICKER_TEXT_MAX ? t : null;
}

/** Name eines Pakets bzw. Erstellers, Beschreibung: Text, gekürzt; null = keiner. */
function stickerName(v, max = STICKER_TEXT_MAX) {
  return typeof v === 'string' ? clip(v, max) : null;
}

/** Kann ein Sticker mit diesem MIME (ohne Parameter) in MeshUp ein Sticker-Bild sein? Ohne MIME: ja (Sticker sind WebP). */
function stickerPicture(mime) {
  return !mime || STICKER_IMAGE.test(mime);
}

/** Emoji eines Stickers aus dem Netz: aus den Angaben, sonst ein Text nur aus Emoji; null = keins. */
function stickerEmoji(c) {
  return emojiOf(firstOf(stickerSources(c), 'emoji', 'emojis')) || emojiText(c?.text);
}

/** „😀 Sticker“ bzw. „Sticker“ (Beschreibung, Kompatibilitätsmodus). */
function stickerLabel(c) {
  const emoji = stickerEmoji(c);
  return emoji ? `${emoji} Sticker` : 'Sticker';
}

/**
 * StickerInfo der App für einen Sticker aus dem Netz – ohne id, die kennt erst, wer das Medium hat (stickerWithBytes).
 * null, wenn c kein Sticker ist oder sein Medium in MeshUp keiner sein kann (WebM-Video, GIF, alte Lottie-Formate).
 */
function stickerInfo(c) {
  if (!isSticker(c) || !c.media) return null;
  const src = stickerSources(c);
  const mime = baseMime(c.media.mime);
  const lottie = mime === LOTTIE_MIME || (firstOf(src, 'lottie') === true && LOTTIE_ALT_MIMES.has(mime));
  // Ohne MIME: wie die Bridge es meint (Sticker sind WebP) – die App prüft das Medium ohnehin.
  if (!lottie && !stickerPicture(mime)) return null;
  const info = {};
  const emoji = stickerEmoji(c);
  if (emoji) info.emoji = emoji;
  if (lottie || firstOf(src, 'animated', 'isAnimated') === true) info.animated = true;
  if (lottie) info.lottie = true;
  const packId = stickerId(firstOf(src, 'packId', 'pack_id', 'pack.id'));
  if (packId) info.packId = packId;
  const packName = stickerName(firstOf(src, 'packName', 'pack_name', 'pack.name', 'pack.title'));
  if (packName) info.packName = packName;
  const publisher = stickerName(firstOf(src, 'publisher', 'pack.publisher', 'author'));
  if (publisher) info.publisher = publisher;
  // Beschreibung für Screenreader bzw. Ersatztext (WhatsApp accessibilityLabel, Name eines Discord-Stickers).
  const label = stickerName(firstOf(src, 'label', 'accessibilityLabel', 'alt'), STICKER_LABEL_MAX);
  if (label) info.label = label;
  return info;
}

/** Animiertes WebP? RIFF…WEBP mit VP8X-Kopf und gesetztem Animations-Bit (0x02 in Byte 20). */
function webpAnimated(bytes) {
  const b = Buffer.from(bytes || []);
  return b.length >= 21 && b.toString('latin1', 0, 4) === 'RIFF' && b.toString('latin1', 8, 12) === 'WEBP' && b.toString('latin1', 12, 16) === 'VP8X' && (b[20] & 0x02) !== 0;
}

const PNG_MAGIC = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

/** APNG? Ein acTL-Chunk vor dem ersten IDAT. */
function apngAnimated(bytes) {
  const b = Buffer.from(bytes || []);
  if (b.length < 16 || !b.subarray(0, 8).equals(PNG_MAGIC)) return false;
  for (let i = 8; i + 8 <= b.length; ) {
    const type = b.toString('latin1', i + 4, i + 8);
    if (type === 'acTL') return true;
    if (type === 'IDAT' || type === 'IEND') return false;
    i += 12 + b.readUInt32BE(i);
  }
  return false;
}

/** Animiertes GIF? Erkannt an der Schleifen-Angabe (NETSCAPE2.0 bzw. ANIMEXTS1.0), die animierte GIFs tragen. */
function gifAnimated(bytes) {
  const b = Buffer.from(bytes || []);
  if (b.length < 6 || b.toString('latin1', 0, 3) !== 'GIF') return false;
  return b.includes('NETSCAPE2.0', 0, 'latin1') || b.includes('ANIMEXTS1.0', 0, 'latin1');
}

/** Animiertes Sticker-Bild: WebP (VP8X), APNG (acTL) bzw. GIF (Schleifen-Angabe). */
function imageAnimated(bytes) {
  return webpAnimated(bytes) || apngAnimated(bytes) || gifAnimated(bytes);
}

/** StickerInfo samt id (SHA-256 des Mediums, Hex) und am Bild erkannter Animation – für ein Medium, das das Gateway hat. */
function stickerWithBytes(info, bytes) {
  if (!info) return null;
  if (!bytes?.length) return { ...info };
  const out = { ...info, id: crypto.createHash('sha256').update(bytes).digest('hex') };
  if (!info.lottie && imageAnimated(bytes)) out.animated = true;
  return out;
}

/**
 * Medium, das als animierter Sticker in einem alten Format nur eine Beschreibung wird: video/lottie+json, application/was,
 * an Stickern auch gzip (Telegram .tgs). sticker = es ist ein Sticker.
 */
function legacyAnimatedSticker(m, sticker = false) {
  const mime = baseMime(m?.mime);
  return LEGACY_ANIMATED.has(mime) || (sticker && GZIP_MIMES.has(mime));
}

/** Lottie-Sticker aus MeshUp (weitergeleitet aus einem Netz)? Den nimmt keine Bridge. */
function lottieSticker(p) {
  return !!p?.sticker && (!!p.sticker.lottie || baseMime(p.file?.mime) === LOTTIE_MIME);
}

/** Angaben eines Stickers aus MeshUp für die Bridge (stickerMeta, sticker.v1: emoji, label, Paket, animated); null = keine. */
function stickerMetaOut(s) {
  if (!isObject(s)) return null;
  const meta = {};
  const emoji = emojiOf(s.emoji);
  if (emoji) meta.emoji = emoji;
  for (const k of ['label', 'packId', 'packName', 'publisher']) {
    const v = typeof s[k] === 'string' ? s[k].trim().slice(0, k === 'label' ? STICKER_LABEL_MAX : STICKER_TEXT_MAX) : '';
    if (v) meta[k] = v;
  }
  if (s.animated) meta.animated = true;
  return Object.keys(meta).length ? meta : null;
}

/** Grenzen einer Linkvorschau wie in der App (LinkPreview.MAX_TITLE_LENGTH, MAX_DESCRIPTION_LENGTH). */
const PREVIEW_MAX_TITLE = 200;
const PREVIEW_MAX_DESCRIPTION = 300;
const PREVIEW_MAX_URL = 2048;

/** Arten eines Status (StoryKind in der App) und seine Laufzeit. */
const STORY_KIND = { IMAGE: 0, VIDEO: 1, TEXT: 2 };
const STORY_TTL_MS = 24 * 3600 * 1000;
/** Textfarbe eines Status aus MeshUp: immer weiß (die App kennt keine andere). */
const STORY_TEXT_COLOR = 0xffffffff;

/** Zustände eines Anrufs (NetCall.state, Bridge-Link 1.9) und die Form einer Anruf-ID (druckbares ASCII). */
const CALL_STATES = new Set(['ringing', 'accepted_elsewhere', 'rejected', 'missed', 'ended', 'failed']);
const CALL_ID = /^[\x21-\x7e]{1,128}$/;
/** Längstes Gespräch, das als Dauer taugt. */
const CALL_MAX_MS = 24 * 3600 * 1000;

/** NetCall der Bridge → NetCall der App (ohne Standardwerte); null, wenn er nicht taugt. */
function callInfo(c) {
  if (!c || typeof c !== 'object' || typeof c.id !== 'string' || !CALL_ID.test(c.id) || !CALL_STATES.has(c.state)) return null;
  const out = { id: c.id, state: c.state };
  if (c.video) out.video = true;
  if (c.group) out.group = true;
  const started = Number(c.startedAt) || 0;
  if (Number.isInteger(started) && started > 0) out.startedAt = started;
  const duration = Number(c.durationMs) || 0;
  if (c.state === 'ended' && duration > 0 && duration <= CALL_MAX_MS) out.durationMs = Math.round(duration);
  if (c.elsewhere) out.elsewhere = true;
  if (c.here) out.here = true;
  return out;
}

/**
 * Lesbare Zeile eines Anrufs (Kompatibilitätsmodus, Hinweis für ältere Apps); fromMe = eigener Anruf, network = Netz des Chats
 * (nur für Anrufe, die in MeshUp geführt wurden: „WhatsApp-Anruf in MeshUp · 2:31“).
 */
function callText(call, fromMe = false, network = '') {
  const kind = call.group ? 'Gruppenanruf' : call.video ? 'Videoanruf' : 'Sprachanruf';
  // In MeshUp geführt (call.v2): mit dem Netz davor, damit klar ist, dass es kein MeshUp-Anruf war.
  const here = call.here ? (NAMES[network] ? `${NAMES[network]}-${call.group || call.video ? kind : 'Anruf'}` : kind) : null;
  switch (call.state) {
    case 'ringing':
      if (fromMe) return here ? `${here} aus MeshUp` : `Ausgehender ${kind}`;
      return `Eingehender ${kind}`;
    case 'accepted_elsewhere':
      return here ? `${here} in MeshUp angenommen` : `${kind} · am Handy angenommen`;
    case 'rejected':
      if (here && !fromMe) return `${here} in MeshUp abgelehnt`;
      return !fromMe && call.elsewhere ? `${kind} · am Handy abgelehnt` : `${kind} abgelehnt`;
    case 'missed':
      return fromMe ? `${kind} · keine Antwort` : `Verpasster ${kind}`;
    case 'ended': {
      const d = call.durationMs ? ` · ${clock(call.durationMs)}` : '';
      if (here) return `${here} in MeshUp${d}`;
      return !fromMe && call.elsewhere ? `${kind} · am Handy angenommen${d}` : `${kind}${d}`;
    }
    case 'failed':
      return here ? `${here} in MeshUp fehlgeschlagen` : `${kind} fehlgeschlagen`;
    default:
      return kind;
  }
}

/** Kurzname eines Netzes für die Textzeilen. */
function networkLabel(id) {
  return LABELS[id] || (id ? id[0].toUpperCase() + id.slice(1) : 'Netz');
}

function duration(ms) {
  if (!ms) return 'aus';
  const h = ms / 3600000;
  if (h < 48 && Number.isInteger(h)) return `${h} Stunden`;
  const d = ms / 86400000;
  if (Number.isInteger(d)) return `${d} Tage`;
  return `${Math.round(ms / 60000)} Minuten`;
}

function clock(ms) {
  const s = Math.round((ms || 0) / 1000);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

/** Medium als kurze Beschreibung. */
function describeMedia(m) {
  if (!m) return '';
  if (m.kind === 'sticker' || baseMime(m.mime) === LOTTIE_MIME) return 'Sticker';
  if (m.gif) return 'GIF';
  switch (m.kind) {
    case 'image':
      return '📷 Bild';
    case 'video':
      return '🎬 Video';
    case 'audio':
      return m.voice ? `🎤 Sprachnachricht (${clock(m.durationMs)})` : `🎵 Audio${m.name ? `: ${m.name}` : ''}`;
    case 'file':
      return `📎 ${m.name || 'Datei'}`;
    default:
      return `📎 ${m.kind || 'Anhang'}`;
  }
}

/** Zeilen einer vCard bzw. eines iCalendar entfalten (RFC 6350/5545) und als [Name, Wert] liefern. */
function contentLines(text) {
  return String(text || '')
    .replace(/\r\n/g, '\n')
    .replace(/\n[ \t]/g, '')
    .split('\n')
    .map((line) => {
      const colon = line.indexOf(':');
      if (colon <= 0) return null;
      const name = line.slice(0, colon).split(';')[0].replace(/^.*\./, '').toUpperCase();
      return [name, line.slice(colon + 1).replace(/\\n/gi, '\n').replace(/\\([,;\\])/g, '$1')];
    })
    .filter(Boolean);
}

/** Namen der Kontakte einer vCard (FN, sonst N) – für die lesbare Fassung. */
function vcardNames(text) {
  const names = [];
  for (const card of String(text || '').split(/END:VCARD/i)) {
    const lines = contentLines(card);
    const fn = lines.find(([n, v]) => n === 'FN' && v.trim())?.[1];
    const n = lines.find(([k]) => k === 'N')?.[1];
    const parts = n ? n.split(';') : [];
    const name = fn?.trim() || [parts[3], parts[1], parts[2], parts[0]].filter((x) => x && x.trim()).join(' ');
    if (name) names.push(name);
  }
  return names;
}

/** Titel und Beginn eines Termins (erster VEVENT) – für die lesbare Fassung. */
function icsSummary(text) {
  const lines = contentLines(String(text || '').split(/BEGIN:VEVENT/i)[1] || '');
  const title = lines.find(([n]) => n === 'SUMMARY')?.[1]?.trim() || 'Termin';
  const raw = lines.find(([n]) => n === 'DTSTART')?.[1]?.trim() || '';
  const m = /^(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2})(\d{2})(Z)?)?$/.exec(raw);
  let when = '';
  if (m) {
    const [, y, mo, d, h, mi, , z] = m;
    if (!h) when = `${d}.${mo}.${y}`;
    else if (z) when = new Intl.DateTimeFormat('de-DE', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(Date.UTC(+y, mo - 1, +d, +h, +mi)));
    else when = `${d}.${mo}.${y}, ${h}:${mi}`;
  }
  return { title, when };
}

/** Lesbare Fassung von Kontakten bzw. eines Termins (für Apps ohne Karten und den Kompatibilitätsmodus). */
function cardText(c) {
  if (c.vcard) {
    const names = vcardNames(c.vcard);
    return `👤 ${names.length ? names.join(', ') : 'Kontakt'}`;
  }
  if (c.ics) {
    const { title, when } = icsSummary(c.ics);
    return `📅 ${title}${when ? ` – ${when}` : ''}`;
  }
  return '';
}

/** Text getrimmt und mit Leerraum zusammengefasst, höchstens max Zeichen (mit „…“); leer = null. */
function clip(text, max) {
  const t = String(text ?? '').replace(/\s+/g, ' ').trim();
  if (!t) return null;
  const chars = [...t];
  return chars.length <= max ? t : `${chars.slice(0, max - 1).join('').trimEnd()}…`;
}

/** Ist url ein http(s)-Link mit Host (wie LinkPreviewParser.httpUrl in der App, ohne Normalisierung)? */
function isHttpUrl(url) {
  return typeof url === 'string' && url.length <= PREVIEW_MAX_URL && /^https?:\/\/[^\s/?#@]+(?:[/?#]\S*)?$/i.test(url);
}

/**
 * NetPreview der Bridge → LinkPreviewInfo der App ({url, title, description, image}); image = Bytes des Vorschaubilds
 * (gateway.js holt sie per media.get) oder null. null ohne http(s)-Link oder ganz ohne Inhalt.
 */
function linkInfo(pv, image = null) {
  const url = String(pv?.url || '').trim();
  if (!isHttpUrl(url)) return null;
  const title = clip(pv.title, PREVIEW_MAX_TITLE);
  const description = clip(pv.description, PREVIEW_MAX_DESCRIPTION);
  const img = image && image.length ? Buffer.from(image) : null;
  if (!title && !description && !img) return null;
  const info = { url };
  if (title) info.title = title;
  if (description) info.description = description;
  if (img) info.image = img;
  return info;
}

/** Längen in GroupInviteInfo (Bridge-Link 1.28): Kennungen bzw. Code, Name, Bildunterschrift. */
const INVITE_MAX_ID = 200;
const INVITE_MAX_NAME = 200;
const INVITE_MAX_CAPTION = 4000;

/**
 * Einladung in eine Gruppe (NetContent.groupInvite, Bridge-Link 1.28 groupinvite.v1) → GroupInviteInfo der App; image = Bytes des
 * Vorschaubilds der Gruppe oder null. null, wenn jid oder code fehlen bzw. unbrauchbar sind – dann bleibt der Text.
 */
function groupInviteInfo(gi, image = null) {
  if (!gi || typeof gi !== 'object') return null;
  const id = (v) => (typeof v === 'string' && v.trim() && v.length <= INVITE_MAX_ID && !/\s/.test(v) ? v : null);
  const jid = id(gi.jid);
  const code = id(gi.code);
  if (!jid || !code) return null;
  const info = { jid, code };
  if (Number.isSafeInteger(gi.expiresAt) && gi.expiresAt > 0) info.expiresAt = gi.expiresAt;
  const name = clip(gi.name, INVITE_MAX_NAME);
  if (name) info.name = name;
  const inviter = id(gi.inviter);
  if (inviter) info.inviter = inviter;
  if (gi.parent === true) info.parent = true;
  const caption = typeof gi.caption === 'string' ? gi.caption.trim().slice(0, INVITE_MAX_CAPTION) : '';
  if (caption) info.caption = caption;
  if (image && image.length) info.thumbnail = Buffer.from(image);
  return info;
}

/**
 * LinkPreviewInfo einer Nachricht aus MeshUp → NetPreview für die Bridge; imageUri = das schon hochgeladene Vorschaubild
 * (media.put) oder null. null, wenn der Link nicht im Text steht (die App schreibt „3dns.eu“ als „https://3dns.eu“) oder
 * die Vorschau nichts zeigt.
 */
function previewContent(link, text, imageUri = null) {
  const url = String(link?.url || '').trim();
  if (!isHttpUrl(url) || !text) return null;
  const bare = url.replace(/^https?:\/\//i, '').replace(/\/$/, '').toLowerCase();
  if (!bare || !String(text).toLowerCase().includes(bare)) return null;
  const title = clip(link.title, PREVIEW_MAX_TITLE);
  const description = clip(link.description, PREVIEW_MAX_DESCRIPTION);
  if (!title && !description && !imageUri) return null;
  const pv = { url };
  if (title) pv.title = title;
  if (description) pv.description = description;
  if (imageUri) pv.image = imageUri;
  return pv;
}

/** Standort als Beschreibung (Kompatibilitätsmodus). */
function locationText(l) {
  const label = l.live ? '📍 Live-Standort (nur im Netz)' : '📍 Standort';
  const place = [l.name, l.address].filter(Boolean).join(', ');
  return `${label}: ${place ? `${place} – ` : ''}${l.lat.toFixed(5)}, ${l.lon.toFixed(5)}`;
}

/** Text einer Nachricht samt Beschreibung von Medien, Standort, Umfrage, Kontakten und Termin. */
function messageText(c) {
  const parts = [];
  // Sticker: „😀 Sticker“; ein Text nur aus Emoji ist dann das Emoji des Stickers, kein eigener Text.
  const sticker = isSticker(c);
  if (sticker) parts.push(stickerLabel(c));
  else if (c.media) parts.push(describeMedia(c.media));
  if (c.location) parts.push(locationText(c.location));
  if (c.vcard || c.ics) parts.push(cardText(c));
  if (c.poll) {
    const opts = (c.poll.options || []).map((o) => o.text).join(' / ');
    return `📊 Umfrage: ${c.text || ''}${opts ? ` – ${opts}` : ''}`;
  }
  if (c.text && !(sticker && emojiText(c.text))) parts.push(c.text);
  let out = parts.join(' – ');
  if (c.viewOnce) out = `${out} (einmal ansehen)`.trim();
  return out;
}

/** Lesbare Fassung eines beliebigen NetContent (Kompatibilitätsmodus, Systemhinweise); fromMe = vom eigenen Konto, network = Netz. */
function describeContent(c, fromMe = false, network = '') {
  if (!c) return '';
  switch (c.type) {
    case 'call': {
      const call = callInfo(c.call);
      return call ? `📞 ${callText(call, fromMe, network)}` : '📞 Anruf';
    }
    case 'msg':
      return messageText(c) || '(leer)';
    case 'notice':
      if (c.kind === 'view_once_unavailable') return fromMe ? '① Einmal-Ansicht von einem anderen Gerät gesendet' : '① Einmal-Ansicht – nur am Handy zu öffnen';
      return c.kind === 'call' ? `☎ ${c.text || 'Anruf'} – in der App des Netzes annehmen` : c.text || '(Hinweis)';
    case 'story':
      return `Status: ${messageText(c) || '(Status)'}`;
    case 'edit':
      return `(bearbeitet) ${c.text ?? ''}`;
    case 'delete':
      return 'hat eine Nachricht gelöscht';
    case 'react':
      return c.emoji ? `reagiert mit ${c.emoji}` : 'hat eine Reaktion zurückgenommen';
    case 'vote':
      return '📊 hat abgestimmt';
    case 'timer':
      return `⏱ Verschwindende Nachrichten: ${duration(c.disappearingMs)}`;
    default:
      return '(nicht unterstützter Inhalt)';
  }
}

/**
 * Medienfelder einer Bearbeitung mit neuem Medium (editmedia.v1): Foto in der Nachricht (image, imageWidth, imageHeight) bzw.
 * Datei-Angebot (file, bei GIF als Video mit gif) aus den vorbereiteten Feldern; {} ohne. Sticker, Sprachnachrichten und
 * Einmal-Ansicht ersetzt eine Bearbeitung nicht (die App könnte sie nicht umstellen).
 */
function editMediaFields(c, prepared) {
  if (!prepared || !c.media || c.sticker || c.viewOnce) return {};
  if (prepared.image) return { image: prepared.image, imageWidth: prepared.imageWidth || 0, imageHeight: prepared.imageHeight || 0 };
  if (!prepared.file || prepared.audio) return {};
  return { file: c.media.gif && c.media.kind === 'video' ? { ...prepared.file, gif: true } : prepared.file };
}

/** NetLocation → LocationInfo der App (Name, Adresse, Genauigkeit; Live = nur die Startposition, Rest im Netz). */
function locationInfo(l) {
  const info = { lat: l.lat, lon: l.lon };
  if (l.accuracy > 0) info.accuracy = l.accuracy;
  if (l.name) info.name = l.name;
  if (l.address) info.address = l.address;
  if (l.live) info.liveInNetwork = true;
  return info;
}

/**
 * NetContent eines Ereignisses → MeshUp-Payload für NetEvent.inner, oder {notice}. ev = net.event-Inhalt; prepared = die
 * vorbereiteten Medienfelder der Nachricht (image/imageWidth/imageHeight, audio/audioDurationMs/waveform bzw. file) oder
 * null – dann steht das Medium als Beschreibung im Text. opts.pollIds(pollId) liefert die Options-IDs einer bekannten
 * Umfrage (für Stimmen: ID des Netzes → Index der Antwort); opts.previewImage die Bytes des Vorschaubilds einer
 * Linkvorschau (preview.v1) oder null; opts.emojiImages die Bilder eigener Emoji (emoji.v1, Map URI → Bytes) oder null.
 * Anrufe (call.v1) liefern zusätzlich call (NetCall der App) und als Rückfall für
 * ältere Apps einen Hinweis. opts.thread = die Bridge kann thread.v1: dann tragen Nachrichten im Thread thread (Wurzel) und
 * replyFallback (replyTo ist nur der Rückfall) – siehe threadFields.
 * @returns {{inner: object|null, notice: {kind: string, text: string}|null, call?: object}}
 */
function contentToPayload(ev, prepared = null, opts = {}) {
  const c = ev.inner || { type: 'unsupported' };
  switch (c.type) {
    case 'msg': {
      // Einmal-Ansicht (viewonce.v1): das Medium in viewOnce wie in MeshUp-Chats – siehe viewOncePayload.
      const once = c.viewOnce ? viewOncePayload(ev, c, prepared, opts) : null;
      if (once) return { inner: once, notice: null };
      // Standort, Umfrage und Karten tragen ihre Daten in eigenen Feldern; der Text bleibt dann, was er ist (bei Karten
      // die lesbare Fassung für Apps ohne Karten). Sonst stünde der Standort als Text da, und die App zeigte eine Textblase.
      const own = !!(c.location || c.poll || c.vcard || c.ics);
      const text = prepared ? c.text || '' : own ? (c.vcard || c.ics ? cardText(c) : c.text || '') : messageText(c);
      const { sticker: preparedSticker, ...fields } = prepared || {};
      const msg = { $type: 'msg', id: ev.eventId, sentAt: ev.at, text: text || null, ...fields };
      if (c.replyTo) msg.replyTo = c.replyTo;
      if (opts.thread) threadFields(msg, c);
      if (c.forwarded) msg.forwarded = true;
      if (c.expiresInMs) msg.expiresInMs = c.expiresInMs;
      if (c.location && !c.poll) msg.location = locationInfo(c.location);
      if (c.poll) {
        msg.text = c.text || '';
        msg.poll = { options: (c.poll.options || []).map((o) => o.text), multiple: c.poll.maxSelections !== 1 };
      } else if (c.vcard) {
        msg.vcard = c.vcard;
      } else if (c.ics) {
        msg.ics = c.ics;
      }
      // Linkvorschau (preview.v1) nur an reinen Textnachrichten – wie in MeshUp-Chats.
      if (c.preview && !own && !c.media && msg.text) {
        const link = linkInfo(c.preview, opts.previewImage);
        if (link) msg.link = link;
      }
      // Einladung in eine Gruppe (groupinvite.v1): Karte in der App; text bleibt der Hinweis für ältere Apps. Das Bild kommt wie
      // das einer Linkvorschau (gateway.js previewSource) – eine Einladung hat keine.
      if (c.groupInvite && !own && !c.media) {
        const invite = groupInviteInfo(c.groupInvite, c.preview ? null : opts.previewImage);
        if (invite) msg.groupInvite = invite;
      }
      // Sticker: Angaben am Medium (Bild bzw. Datei-Angebot) – vom Gateway (mit id, wenn es das Medium hat), beim Echo einer
      // eigenen Sendung so, wie das Gerät sie schickte. Ohne Text; nur Lottie trägt „Sticker“ für ältere Apps.
      const sticker = prepared && (prepared.image || prepared.file) ? preparedSticker || stickerInfo(c) : null;
      if (sticker) {
        msg.sticker = sticker;
        msg.text = sticker.lottie ? 'Sticker' : null;
      }
      // Album (album.v1): nur an einem Foto bzw. Video, das als Bild oder Datei-Angebot ankommt – nicht an der Beschreibung.
      if (c.album && !sticker && albumKind(c.media?.kind) && prepared && (prepared.image || prepared.file)) {
        const album = albumInfo(c.album);
        if (album) msg.album = album;
      }
      // Videonotiz (videonote.v1): Kennzeichen am Datei-Angebot des Videos – ältere Apps zeigen ein normales Video.
      if (c.videoNote && c.media?.kind === 'video' && prepared?.file) msg.file = { ...prepared.file, videoNote: true };
      // GIF (WhatsApp, Telegram & Co. schicken es als MP4): Kennzeichen am Datei-Angebot – die App spielt es stumm in Schleife.
      if (c.media?.gif && c.media?.kind === 'video' && msg.file) msg.file = { ...msg.file, gif: true };
      // Erwähnungen (mentions.v1) im Text bzw. in der Bildunterschrift – steht davor die Beschreibung des Mediums
      // („📷 Bild – …“), rücken sie mit. Nicht an Umfragen, Karten und Standorten (dort ist der Text etwas anderes).
      if (c.mentionSpans && c.text && !own && msg.text?.endsWith(c.text)) {
        const mentions = mentionSpans(c.mentionSpans, msg.text, msg.text.length - c.text.length);
        if (mentions.length) msg.mentions = mentions;
      }
      // Eigene Emoji (emoji.v1) als Bild im Text bzw. in der Bildunterschrift – mit der Beschreibung davor rücken sie mit.
      if (c.emojiSpans && c.text && !own && !sticker && msg.text?.endsWith(c.text)) {
        const emojis = customEmojis(c.emojiSpans, msg.text, opts.emojiImages, msg.text.length - c.text.length);
        if (emojis.length) msg.emojis = emojis;
      }
      return { inner: msg, notice: null };
    }
    case 'vote': {
      // Stimmen tragen die Options-IDs des Netzes; die App zählt nach dem Index der Antwort. Unbekannte Umfrage: nichts.
      const ids = opts.pollIds?.(c.pollId);
      if (!ids) return { inner: null, notice: null };
      const choices = [...new Set((c.choices || []).map((id) => ids.indexOf(id)).filter((i) => i >= 0))].sort((a, b) => a - b);
      return { inner: { $type: 'vote', pollId: c.pollId, choices, at: c.at || ev.at }, notice: null };
    }
    case 'edit': {
      const edit = { $type: 'edit', id: c.id, text: c.text ?? '', editedAt: c.editedAt || ev.at };
      const mentions = mentionSpans(c.mentionSpans, edit.text);
      if (mentions.length) edit.mentions = mentions;
      const emojis = customEmojis(c.emojiSpans, edit.text, opts.emojiImages);
      if (emojis.length) edit.emojis = emojis;
      // editmedia.v1 (Bridge-Link 1.22): neues Medium der Nachricht – vorbereitet wie an msg (gateway.js mediaPlan nimmt es nur von
      // einer Bridge, die das Feature nennt). Konnte es nicht vorbereitet werden, bleibt es eine Bearbeitung des Texts.
      Object.assign(edit, editMediaFields(c, prepared));
      if (c.hideEdited) edit.hideEdited = true;
      return { inner: edit, notice: null };
    }
    case 'delete':
      return { inner: { $type: 'delete', ids: c.ids || [] }, notice: null };
    case 'react':
      // Ohne Ziel (ältere Bridge bei einer zurückgenommenen Reaktion): nichts – die App könnte sie keiner Nachricht zuordnen.
      if (!c.messageId) return { inner: null, notice: null };
      {
        const react = { $type: 'react', messageId: c.messageId, emoji: c.emoji || '', at: c.at || ev.at };
        // Eigenes Emoji (emoji.v1): emoji ist der Kurzname, dazu das Bild.
        const image = react.emoji && c.emojiUri ? opts.emojiImages?.get(c.emojiUri) : null;
        if (image) react.emojiImage = image;
        return { inner: react, notice: null };
      }
    case 'timer':
      return { inner: { $type: 'timer', disappearingMs: c.disappearingMs || 0, at: ev.at }, notice: null };
    case 'notice':
      return { inner: null, notice: { kind: c.kind || 'system', text: c.text || '' } };
    case 'call': {
      const call = callInfo(c.call);
      if (!call) return { inner: null, notice: null };
      return { inner: null, notice: { kind: 'call', text: callText(call, !!ev.fromMe, ev.network) }, call };
    }
    case 'story': {
      const story = storyPayload(ev, c, prepared, opts.previewImage);
      if (story) return { inner: story, notice: null };
      return { inner: null, notice: { kind: 'story', text: describeContent(c) } };
    }
    default:
      // Unbekanntes: als Hinweis.
      return { inner: null, notice: { kind: 'unsupported', text: describeContent(c) } };
  }
}

/**
 * Status (P6) als Payload.Story; null, wenn sich das Medium nicht vorbereiten ließ (dann bleibt ein Hinweis). prepared wie
 * bei Nachrichten: {image, imageWidth, imageHeight} (inline) bzw. {file} (Datei-Angebot) – beim Echo eigener Status auch
 * die Felder des Status selbst (width, height). previewImage = Bytes des Vorschaubilds einer Linkvorschau an einem
 * Text-Status (statuspreview.v1) oder null.
 */
function storyPayload(ev, c, prepared, previewImage = null) {
  const story = { $type: 'story', id: ev.eventId, sentAt: ev.at || 0, kind: STORY_KIND.TEXT, expiresInMs: STORY_TTL_MS };
  if (c.text) story.text = c.text;
  if (!c.media) {
    if (!c.text) return null;
    // ARGB als vorzeichenbehaftete 32-Bit-Zahl (Kotlin Int).
    if (c.background) story.background = c.background | 0;
    if (c.font) story.font = c.font;
    // Linkvorschau (statuspreview.v1) nur an Text-Status.
    if (c.preview) {
      const link = linkInfo(c.preview, previewImage);
      if (link) story.link = link;
    }
    return story;
  }
  if (!prepared || !(prepared.image || prepared.file)) return null;
  story.kind = c.media.kind === 'video' ? STORY_KIND.VIDEO : STORY_KIND.IMAGE;
  if (story.kind === STORY_KIND.VIDEO && !prepared.file) return null;
  if (prepared.image) story.image = prepared.image;
  if (prepared.file) story.file = prepared.file;
  story.width = prepared.imageWidth || prepared.width || prepared.file?.width || c.media.w || 0;
  story.height = prepared.imageHeight || prepared.height || prepared.file?.height || c.media.h || 0;
  story.durationMs = prepared.durationMs || prepared.file?.durationMs || c.media.durationMs || 0;
  return story;
}

class Unsupported extends Error {
  constructor(message) {
    super(message);
    this.code = 'unsupported';
  }
}

/**
 * Trägt die Nachricht (bzw. der Status) ein Medium, das erst hochgeladen werden muss (Bild, Sprachnachricht, Datei)? Bei
 * „Einmal ansehen“ (viewoncesend.v1) steckt es in viewOnce.
 */
function hasMedia(p) {
  if (p.$type === 'story') return !!(p.image || p.file);
  const m = viewOnceSource(p);
  return p.$type === 'msg' && !!(m.image || m.audio || m.file);
}

/** „Einmal ansehen“ beim Senden (viewoncesend.v1): Arten, wenn networks[].caps.viewOnceKinds fehlt. */
const VIEW_ONCE_KINDS_DEFAULT = ['image', 'video'];
const VIEW_ONCE_ONLY = 'Als „Einmal ansehen“ gehen nur Fotos, Videos und Sprachnachrichten';
const VIEW_ONCE_KIND_MISSING = {
  image: (net) => `Fotos zum einmaligen Ansehen gibt es bei ${net} nicht`,
  video: (net) => `Videos zum einmaligen Ansehen gibt es bei ${net} nicht`,
  voice: (net) => `Sprachnachrichten zum einmaligen Anhören gibt es bei ${net} nicht`,
};

/**
 * Art einer Einmal-Ansicht aus MeshUp (Payload.Message.viewOnce, ViewOnceMedia) für das Senden in Netz-Chats
 * (viewoncesend.v1, wie networks[].caps.viewOnceKinds): 'image' – Foto inline bzw. Angebot mit image/… (kein GIF), 'video' –
 * Angebot mit video/…, 'voice' – Sprachnachricht inline bzw. Angebot mit audio/… und audioDurationMs. null = keine sendbare.
 */
function viewOnceKind(p) {
  const vo = p?.$type === 'msg' ? p.viewOnce : null;
  if (!vo || p.sticker) return null;
  if (vo.image?.length) return 'image';
  if (vo.audio?.length) return 'voice';
  if (!vo.file) return null;
  const mime = baseMime(vo.file.mime);
  if (mime === 'image/gif' || vo.file.gif) return null;
  if (mime.startsWith('image/')) return 'image';
  if (mime.startsWith('video/')) return 'video';
  if (mime.startsWith('audio/') && (vo.audioDurationMs || p.audioDurationMs) > 0) return 'voice';
  return null;
}

/**
 * Die Medienfelder einer Einmal-Ansicht so, wie das Gateway sie an einer gewöhnlichen Nachricht kennt (image, imageWidth,
 * imageHeight, audio, audioDurationMs, file) – die App legt das Medium nur in viewOnce, oben bleibt alles leer; ohne Text,
 * Wellenform und Vorschaubild. Ohne viewOnce: p selbst.
 */
function viewOnceSource(p) {
  const vo = p?.$type === 'msg' ? p.viewOnce : null;
  if (!vo) return p;
  return {
    ...p,
    text: null,
    image: vo.image?.length ? vo.image : null,
    imageWidth: vo.width || 0,
    imageHeight: vo.height || 0,
    audio: vo.audio?.length ? vo.audio : null,
    audioDurationMs: vo.audioDurationMs || p.audioDurationMs || 0,
    waveform: null,
    file: vo.file ? { ...vo.file, thumbnail: null } : null,
  };
}

/**
 * Warum eine Einmal-Ansicht nicht in diesen Netz-Chat geht (viewoncesend.v1) – deutsch für NetAck – oder null. bridge: Die
 * Bridge des Chats nennt viewoncesend.v1; caps: networks[].caps ihres Netzes (viewOnceSend, viewOnceKinds); chat: NetChat aus
 * dem Spiegel (Status-Chat bzw. caps.viewOnceSend: false = nicht in diesem Chat); title: „die Bridge für …“; network: Name des
 * Netzes.
 */
function viewOnceSendProblem(p, { bridge = false, caps = null, chat = null, title = 'die Bridge', network = 'diesem Netz' } = {}) {
  if (!bridge) return `„Einmal ansehen“ kann ${title} nicht senden`;
  if (caps?.viewOnceSend !== true) return `„Einmal ansehen“ gibt es bei ${network} nicht`;
  if (chat?.kind === 'status' || chat?.caps?.viewOnceSend === false) return '„Einmal ansehen“ geht in diesem Chat nicht';
  const kind = viewOnceKind(p);
  if (!kind) return VIEW_ONCE_ONLY;
  const kinds = Array.isArray(caps.viewOnceKinds) ? caps.viewOnceKinds : VIEW_ONCE_KINDS_DEFAULT;
  return kinds.includes(kind) ? null : VIEW_ONCE_KIND_MISSING[kind](network);
}

/**
 * Einmal-Ansicht aus MeshUp → NetContent (viewoncesend.v1): das hochgeladene Medium mit viewOnce: true – ohne Text (eine
 * Bildunterschrift zeigen WhatsApp und Signal bei Einmal-Ansichten nicht), mit Antwort, Thread und Timer. Die Bridge macht
 * daraus „einmal“ ({count: 1}); was ins Netz ging, zeigt ihr Echo. Nur ein Foto, Video (kein GIF) bzw. eine Sprachnachricht.
 */
function viewOnceToContent(p, uploaded, opts = {}) {
  if (!uploaded) throw new Unsupported('Medium nicht hochgeladen');
  const media = stripEmpty(uploaded);
  const fits = ((media.kind === 'image' || media.kind === 'video') && !media.gif) || (media.kind === 'audio' && !!media.voice);
  if (!fits) throw new Unsupported(VIEW_ONCE_ONLY);
  const c = { type: 'msg', media, viewOnce: true };
  replyContent(c, p, opts);
  if (p.expiresInMs) c.expiresInMs = p.expiresInMs;
  return c;
}

/**
 * Threads (thread.v1, wie Matrix m.thread) aus dem Netz: thread = Ereignis-ID der Wurzel; replyFallback = replyTo ist nur
 * der Rückfall für Geräte ohne Threads (Matrix is_falling_back) – die App zeigt dann kein Zitat. Trägt eine Thread-Nachricht
 * gar kein replyTo, wird die Wurzel der Rückfall: Apps ohne Threads zeigen sie so wenigstens als Antwort darauf.
 */
function threadFields(msg, c) {
  if (typeof c.thread !== 'string' || !c.thread) return;
  msg.thread = c.thread;
  if (!msg.replyTo) {
    msg.replyTo = c.thread;
    msg.replyFallback = true;
  } else if (c.replyFallback) {
    msg.replyFallback = true;
  }
}

/**
 * Antwort und Thread einer Nachricht aus MeshUp → NetContent. Mit thread.v1 (opts.thread) gehen thread (Wurzel, im Netz
 * schon die Ereignis-ID) und replyFallback mit; ohne nur replyTo – die Rückfall-Antwort, die das Gerät selbst setzt (fehlt
 * sie, die Wurzel). So landet die Nachricht bei einer älteren Bridge als gewöhnliche Antwort.
 */
function replyContent(c, p, opts = {}) {
  const thread = typeof p.thread === 'string' && p.thread ? p.thread : null;
  if (p.replyTo) c.replyTo = p.replyTo;
  if (!thread) return;
  if (opts.thread) {
    c.thread = thread;
    if (c.replyTo && p.replyFallback) c.replyFallback = true;
  } else if (!c.replyTo) {
    c.replyTo = thread;
  }
}

/** Grenzen von Umfragen in Netz-Chats (WhatsApp: 12 Antworten à 100 Zeichen, ohne Laufzeit). */
const POLL_MAX_OPTIONS = 12;
const POLL_MAX_OPTION = 100;

/**
 * Payload eines Geräts (NetSend.inner bzw. Kompatibilitätsmodus) → NetContent; wirft Unsupported. uploaded = das Medium,
 * wie es bei der Bridge liegt ({uri, kind, mime, name, size, w, h, durationMs, voice, waveform}), wenn die Nachricht eins
 * trägt (gateway.js lädt es vorher hoch). opts.rich = die Bridge kann Kontakte und Termine (rich.v1); opts.pollIds wie
 * bei contentToPayload (Stimme: Index der Antwort → Options-ID); opts.preview = die Bridge nimmt Linkvorschauen
 * (preview.v1), opts.previewImage = URI des schon hochgeladenen Vorschaubilds; opts.album = die Bridge fasst Alben im Netz
 * zusammen (album.v1); opts.statusPreview = die Bridge nimmt Linkvorschauen an Text-Status (statuspreview.v1); opts.mentions =
 * die Bridge kennt Erwähnungen (mentions.v1) – sonst geht nur der Text mit dem „@Name“;
 * opts.title = wie die Bridge in Fehlern heißt („Bridge für Snapchat“). Umfragen und Stimmen gehen erst seit rich.v1 – mit
 * opts.rich === false (die Bridge hat es nicht genannt) nicht; ohne Angabe wie früher. opts.thread = die Bridge kann
 * thread.v1: Nachrichten im Thread tragen dann thread und replyFallback, sonst nur replyTo (die Rückfall-Antwort).
 * opts.viewOnceSend = die Bridge kann viewoncesend.v1: eine Einmal-Ansicht wird NetContent mit viewOnce (viewOnceToContent),
 * sonst Unsupported wie vor Bridge-Link 1.24.
 */
function payloadToContent(p, uploaded = null, opts = {}) {
  const bridge = opts.title || 'diese Bridge';
  switch (p.$type) {
    case 'msg': {
      // „Einmal ansehen“ erst mit viewoncesend.v1 (opts.viewOnceSend, Bridge-Link 1.24) – siehe viewOnceToContent.
      if (p.viewOnce) {
        if (!opts.viewOnceSend) throw new Unsupported('„Einmal ansehen“ geht nicht über die Bridge');
        return viewOnceToContent(p, uploaded, opts);
      }
      if (lottieSticker(p)) throw new Unsupported(LOTTIE_UNSUPPORTED);
      if (hasMedia(p) && !uploaded) throw new Unsupported('Medium nicht hochgeladen');
      if (p.location?.liveUntil > 0) throw new Unsupported('Live-Standort teilen geht in Netz-Chats nicht – nur der aktuelle Standort');
      if (p.poll) {
        if (opts.rich === false) throw new Unsupported(`Umfragen kann ${bridge} nicht senden`);
        return pollToContent(p, opts);
      }
      if (p.vcard || p.ics) {
        if (!opts.rich) throw new Unsupported(`Kontakte und Termine kann ${bridge} noch nicht senden`);
        const card = { type: 'msg' };
        if (p.vcard) card.vcard = p.vcard;
        else card.ics = p.ics;
        replyContent(card, p, opts);
        return card;
      }
      // Sticker (nur WebP; andere Bilder gehen als Foto): sticker: true, media.kind „sticker“, ohne Text.
      if (p.sticker && uploaded && baseMime(uploaded.mime) === 'image/webp') return stickerToContent(p, uploaded, opts);
      const c = { type: 'msg' };
      if (p.text) c.text = p.text;
      replyContent(c, p, opts);
      if (p.forwarded) c.forwarded = true;
      if (p.expiresInMs) c.expiresInMs = p.expiresInMs;
      if (p.location && !uploaded) {
        c.location = { lat: p.location.lat, lon: p.location.lon };
        if (p.location.accuracy >= 0.5) c.location.accuracy = Math.round(p.location.accuracy); // ganze Meter
      }
      if (uploaded) c.media = stripEmpty(uploaded);
      if (!c.text && !c.location && !c.media) throw new Unsupported('Leere Nachricht');
      // Teil eines Albums (album.v1): nur Fotos und Videos – Dokumente gehen bei WhatsApp nie in ein Album.
      if (opts.album && p.album && c.media && albumKind(c.media.kind)) {
        const album = albumInfo(p.album);
        if (album) c.album = album;
      }
      // Videonotiz (videonote.v1): nur an einem Video, nie in einem Album. Ohne das Feature geht sie als normales Video.
      if (opts.videoNote && p.file?.videoNote && c.media?.kind === 'video' && !c.album) c.videoNote = true;
      // Linkvorschau des Absenders (preview.v1): nur an Text ohne Medium und Standort.
      if (opts.preview && p.link && c.text && !c.media && !c.location) {
        const pv = previewContent(p.link, c.text, opts.previewImage);
        if (pv) c.preview = pv;
      }
      // Erwähnungen (mentions.v1) im Text bzw. in der Bildunterschrift; ohne das Feature nur der Text.
      if (opts.mentions && p.mentions?.length && c.text) Object.assign(c, mentionContent(p.mentions, c.text));
      return c;
    }
    case 'edit': {
      const c = { type: 'edit', id: p.id, text: p.text, editedAt: p.editedAt };
      if (opts.mentions && p.mentions?.length) Object.assign(c, mentionContent(p.mentions, p.text));
      return c;
    }
    case 'delete':
      return { type: 'delete', ids: p.ids };
    case 'react':
      return { type: 'react', messageId: p.messageId, emoji: p.emoji, at: p.at };
    case 'timer':
      return { type: 'timer', disappearingMs: p.disappearingMs };
    case 'story': {
      // Status (P6): Text mit Hintergrund und Schrift bzw. Foto oder Video (hochgeladen) mit Bildunterschrift.
      const c = { type: 'story' };
      if (p.text) c.text = p.text;
      if (p.kind === STORY_KIND.TEXT || (!p.image && !p.file)) {
        if (!p.text) throw new Unsupported('Leerer Status');
        if (p.background) c.background = p.background >>> 0;
        c.textColor = STORY_TEXT_COLOR;
        if (p.font) c.font = p.font;
        // Linkvorschau des Verfassers (statuspreview.v1): wie an Nachrichten, nur wenn der Link im Text steht.
        if (opts.statusPreview && p.link) {
          const pv = previewContent(p.link, c.text, opts.previewImage);
          if (pv) c.preview = pv;
        }
        return c;
      }
      if (!uploaded) throw new Unsupported('Medium nicht hochgeladen');
      c.media = stripEmpty(uploaded);
      return c;
    }
    case 'vote': {
      if (opts.rich === false) throw new Unsupported(`Abstimmen kann ${bridge} nicht`);
      const ids = opts.pollIds?.(p.pollId);
      if (!ids) throw new Unsupported('Umfrage unbekannt');
      return { type: 'vote', pollId: p.pollId, choices: [...new Set(p.choices || [])].map((i) => ids[i]).filter(Boolean) };
    }
    default:
      throw new Unsupported(`${p.$type} geht nicht über die Bridge`);
  }
}

/** Lottie-Sticker aus MeshUp: Die Bridge nimmt nur WebP. */
const LOTTIE_UNSUPPORTED = 'Animierte Sticker im Lottie-Format gehen nicht über die Bridge';

/**
 * Sticker aus MeshUp → NetContent: sticker: true und media.kind „sticker“ (WebP, 512 × 512, wenn das Gerät nichts sagt) –
 * das versteht die Bridge seit Bridge-Link 1.1; ob das Netz bzw. der Chat Sticker nimmt, entscheidet sie (caps.stickerSend,
 * sonst ein Bild). Ohne Text; Antwort, Weiterleitung und Timer bleiben. opts.sticker = die Bridge kann sticker.v1: dann dazu
 * stickerMeta (Emoji, Paket, Ersteller, animiert).
 */
function stickerToContent(p, uploaded, opts = {}) {
  const media = stripEmpty(uploaded);
  const c = { type: 'msg', sticker: true, media: { ...media, kind: 'sticker', mime: 'image/webp', w: media.w || STICKER_SIZE, h: media.h || STICKER_SIZE } };
  replyContent(c, p, opts);
  if (p.forwarded) c.forwarded = true;
  if (p.expiresInMs) c.expiresInMs = p.expiresInMs;
  if (opts.sticker) {
    const meta = stickerMetaOut(p.sticker);
    if (meta) c.stickerMeta = meta;
  }
  return c;
}

/** Eigene Umfrage → NetContent: Options-IDs „1“…„n“, mehrere Antworten = beliebig viele (maxSelections = Anzahl). */
function pollToContent(p, opts = {}) {
  if (p.poll.endsAt) throw new Unsupported('Umfragen mit Laufzeit gehen in Netz-Chats nicht');
  const question = String(p.text || '').trim();
  const options = (p.poll.options || []).map((o) => String(o).trim()).filter(Boolean);
  if (!question || options.length < 2 || options.length > POLL_MAX_OPTIONS || options.some((o) => [...o].length > POLL_MAX_OPTION) || new Set(options).size !== options.length) {
    throw new Unsupported(`Umfrage passt nicht (Frage, 2 bis ${POLL_MAX_OPTIONS} verschiedene Antworten à ${POLL_MAX_OPTION} Zeichen)`);
  }
  const c = { type: 'msg', text: question, poll: { options: options.map((text, i) => ({ id: String(i + 1), text })), maxSelections: p.poll.multiple === false ? 1 : options.length } };
  replyContent(c, p, opts);
  if (p.expiresInMs) c.expiresInMs = p.expiresInMs;
  return c;
}

/** net.chat (Bridge-Link) → Payload NetChat; Fähigkeiten als JSON-Text. */
function netChat(c) {
  return {
    $type: 'net-chat',
    chatId: c.chatId,
    network: c.network || '',
    kind: c.kind || 'dm',
    login: c.login ?? null,
    remoteId: c.remoteId ?? null,
    name: c.name ?? null,
    topic: c.topic ?? null,
    avatar: c.avatar ?? null,
    dmWith: c.dmWith ?? null,
    members: (c.members || []).map((m) => ({ id: m.id, name: m.name ?? null, membership: m.membership || 'join', role: m.role ?? null })),
    parent: c.parent ?? null,
    caps: c.caps ? JSON.stringify(c.caps) : null,
    disappearingMs: c.disappearingMs || 0,
    userLocal: c.userLocal
      ? {
          pinned: !!c.userLocal.pinned,
          archived: !!c.userLocal.archived,
          mutedUntil: c.userLocal.mutedUntil || 0,
          markedUnread: !!c.userLocal.markedUnread,
          readUpTo: c.userLocal.readUpTo ?? null,
          // Seit Bridge-Link 1.6 (favorites.v1); fehlt = Favoriten des Logins unbekannt (nicht „kein Favorit“).
          favorite: typeof c.userLocal.favorite === 'boolean' ? c.userLocal.favorite : null,
        }
      : null,
    // Seit Bridge-Link 1.14: Zahl aller Mitglieder (große Gruppen kommen mit gekürzter Liste); 0 = keine Angabe.
    memberCount: memberCount(c.memberCount),
    // Seit Bridge-Link 1.21 (block.v1): Kontakt des Einzelchats im Netz blockiert; fehlt = nicht blockiert bzw. unbekannt.
    blocked: c.blocked === true,
    // Seit Bridge-Link 1.23 (community.v1, docs/communities.md): nur Admins senden, Info nur für Admins, Ankündigungsgruppe
    // der Community (parent), ich bin Admin – je fehlt = false (die Bridge schickt sie nur an ein Gateway mit community.v1).
    announce: c.announce === true,
    locked: c.locked === true,
    defaultSub: c.defaultSub === true,
    selfAdmin: c.selfAdmin === true,
    // Seit Bridge-Link 1.25 (readonly.v1, docs/netze.md): Darf das eigene Konto hier nicht schreiben? true bzw. false; fehlt =
    // unbekannt (null – die App bleibt dann bei announce/selfAdmin). Nur bei readOnly true wegen der Stufen: sendRole (admin,
    // moderator) und – nur bei Netzen mit echten Stufen (Matrix) – sendLevel und ownLevel, nur zusammen.
    readOnly: typeof c.readOnly === 'boolean' ? c.readOnly : null,
    ...readOnlyDetail(c),
    // Seit Bridge-Link 1.27 (spaceinvite.v1, docs/communities.md): Einladung in einen Space – der Chat ist eine Anfrage, keine
    // Community. Nur an Geräte mit Hello.FEATURE_COMMUNITY_INVITES (gateway.js); fehlt = kein Einladungs-Chat.
    invite: inviteOf(c),
    // Seit Bridge-Link 1.28 (threadreplies.v1, docs/netze.md): in Threads darf ich trotz readOnly antworten (Kommentare in der
    // Ankündigungsgruppe einer WhatsApp-Community) – nur zusammen mit readOnly true.
    threadReplies: c.threadReplies === true && c.readOnly === true,
  };
}

/** Einladung eines net.chat (Bridge-Link 1.27) für Payload.NetInvite – Unbrauchbares fällt weg; null = keine. */
function inviteOf(c) {
  const i = c.invite;
  if (!i || typeof i !== 'object' || c.kind !== 'space') return null;
  const at = Number.isInteger(i.at) && i.at > 0 ? i.at : 0;
  return {
    by: typeof i.by === 'string' && i.by ? i.by : null,
    byName: typeof i.byName === 'string' && i.byName.trim() ? i.byName.trim().slice(0, 100) : null,
    at,
  };
}

/** Rolle und Stufen zu readOnly (Bridge-Link 1.25) – nur bei readOnly true, Unbrauchbares fällt weg. */
function readOnlyDetail(c) {
  const ro = c.readOnly === true;
  const level = (n) => (Number.isInteger(n) && Math.abs(n) <= 2 ** 31 - 1 ? n : null);
  const send = ro ? level(c.sendLevel) : null;
  const own = ro ? level(c.ownLevel) : null;
  const both = send !== null && own !== null;
  return {
    sendRole: ro && (c.sendRole === 'admin' || c.sendRole === 'moderator') ? c.sendRole : null,
    sendLevel: both ? send : null,
    ownLevel: both ? own : null,
  };
}

/** Gesamtzahl der Mitglieder laut Bridge als Int der App (0 = keine bzw. unbrauchbare Angabe). */
function memberCount(n) {
  const v = Math.floor(Number(n));
  return Number.isFinite(v) && v > 0 ? Math.min(v, 2 ** 31 - 1) : 0;
}

function netGhost(g) {
  return {
    $type: 'net-ghost',
    ghostId: g.ghostId,
    network: g.network || '',
    name: g.name ?? null,
    avatar: g.avatar ?? null,
    identifiers: g.identifiers || [],
    isBot: !!g.isBot,
    about: g.about || null,
    aboutAt: g.aboutAt || 0,
    business: g.business || null,
    lastSeen: g.lastSeen || 0,
    infoAt: g.infoAt || 0,
  };
}

/** Felder ohne Wert weglassen (der Bridge-Link schreibt optionale Felder nicht). */
function stripEmpty(o) {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined && v !== null && v !== '' && v !== 0 && v !== false && !(Buffer.isBuffer(v) && !v.length)));
}

const IMAGE_MIMES = new Set(['image/jpeg', 'image/png', 'image/webp']);

/** Art eines Mediums aus MIME und Kontext: image (jpeg/png/webp), video, audio (voice) oder file. */
function mediaKindFor(mime, { voice = false, gifAsVideo = false, videoConvert = false } = {}) {
  const m = String(mime || '').toLowerCase().split(';')[0].trim();
  if (IMAGE_MIMES.has(m)) return 'image';
  if (m === 'image/gif') return gifAsVideo ? 'video' : 'file';
  if (m === 'video/mp4' || m === 'video/3gpp') return 'video';
  if (m === 'video/webm' || m === 'video/quicktime') return videoConvert ? 'video' : 'file';
  if (voice && (m === 'audio/ogg' || m === 'audio/opus')) return 'audio';
  if (['audio/aac', 'audio/mp4', 'audio/mpeg', 'audio/amr', 'audio/ogg'].includes(m)) return 'audio';
  return 'file';
}

function netState(s) {
  return {
    $type: 'net-state',
    login: s.login,
    network: s.network || '',
    state: s.state,
    error: s.error ?? null,
    message: s.message ?? null,
    remoteName: s.remoteName ?? null,
    phone: s.phone ?? null,
    at: s.at || 0,
    phoneLastSeen: s.phoneLastSeen || 0,
  };
}

function netError(e) {
  return e ? { code: e.code || 'internal', message: e.message ?? null, retryable: !!e.retryable } : null;
}

/**
 * net.presence der Bridge (Bridge-Link 1.4) → Felder von NetPresence (Frame NET_PRESENCE); null = unbrauchbar. Online heißt
 * „gerade online“ – ein lastSeen der Bridge zählt dann nicht. Ohne at gilt die Zeit des Gateways. Nur bei online dazu, was
 * das Netz genauer weiß: status („away“, „busy“) und activity (etwa das laufende Spiel, gekürzt).
 */
function netPresence(b, now) {
  if (typeof b?.ghostId !== 'string' || !b.ghostId) return null;
  const online = !!b.online;
  const p = { ghostId: b.ghostId, online, lastSeen: online ? 0 : Math.max(0, Number(b.lastSeen) || 0), at: Number(b.at) || now };
  if (online && (b.status === 'away' || b.status === 'busy')) p.status = b.status;
  if (online && typeof b.activity === 'string' && b.activity.trim()) p.activity = b.activity.trim().slice(0, PRESENCE_ACTIVITY_MAX);
  return p;
}

/** So lang darf eine Aktivität (etwa ein Spielname) im Online-Status höchstens sein. */
const PRESENCE_ACTIVITY_MAX = 120;

/** Text oder null (der Bridge-Link schreibt optionale Felder nicht; null = fehlt auch in der Payload). */
const textOrNull = (v) => (typeof v === 'string' ? v : null);

/** Quelle eines Cookie-Login-Felds (cookielogin.v1), 1:1 wie von der Bridge. */
function loginSource(s) {
  return {
    type: String(s?.type ?? ''),
    name: String(s?.name ?? ''),
    cookieDomain: textOrNull(s?.cookieDomain),
    requestUrlRegex: textOrNull(s?.requestUrlRegex),
  };
}

/**
 * net.login der Bridge → NetLoginStep. Seit Bridge-Link 1.11 (cookielogin.v1) mit den Angaben für die WebView des
 * Cookie-Logins (userAgent, waitForUrl als Regex, extractJs, hidden) und je Feld required und sources – unverändert
 * weitergereicht, die App macht daraus den Login.
 */
function netLoginStep(l) {
  return {
    $type: 'net-login',
    process: l.process,
    type: l.type,
    network: l.network || '',
    flow: l.flow || '',
    step: l.step ?? null,
    instructions: l.instructions ?? null,
    display: l.display ? { type: l.display.type, data: l.display.data ?? null, expiresAt: l.display.expiresAt || 0 } : null,
    fields: (l.fields || []).map((x) => ({
      id: x.id,
      type: x.type,
      name: x.name,
      description: x.description ?? null,
      pattern: x.pattern ?? null,
      options: x.options || [],
      required: !!x.required,
      sources: Array.isArray(x.sources) ? x.sources.filter((s) => s && typeof s === 'object').map(loginSource) : [],
    })),
    webauthn: l.webauthn ?? null,
    url: l.url ?? null,
    loginId: l.loginId ?? null,
    error: netError(l.error),
    userAgent: textOrNull(l.userAgent),
    waitForUrl: textOrNull(l.waitForUrl),
    extractJs: textOrNull(l.extractJs),
    hidden: !!l.hidden,
  };
}

// ------------------------------------------------------------------ Bridge-Link 1.21: Einmal-Ansicht und Umfrageergebnisse

/**
 * Hinweis für ältere Apps, die „Einmal ansehen“ in Netz-Chats nicht kennen (steht dort als Text, wie vo_fallback_* der App
 * bei MeshUp-Kontakten) – sie bekommen das Medium nie zu sehen.
 */
const VIEW_ONCE_FALLBACK = {
  photo: '📷 Foto zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.',
  video: '🎬 Video zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.',
  voice: '🎤 Sprachnachricht zum einmaligen Anhören – zum Öffnen MeshUp aktualisieren.',
};
/** viewLimit: höchstens so oft bzw. so lange (sonst unbrauchbar und weggelassen). */
const VIEW_LIMIT_MAX_COUNT = 1000;
const VIEW_LIMIT_MAX_MS = 7 * 24 * 3600 * 1000;

/** NetContent.viewLimit {count?, timeMs?} → Felder von ViewOnceMedia (limitCount, limitMs); Unbrauchbares fällt weg. */
function viewLimitInfo(l) {
  if (!l || typeof l !== 'object') return {};
  const out = {};
  const count = Number(l.count);
  if (Number.isInteger(count) && count >= 1 && count <= VIEW_LIMIT_MAX_COUNT) out.limitCount = count;
  const ms = Number(l.timeMs);
  if (Number.isInteger(ms) && ms >= 1 && ms <= VIEW_LIMIT_MAX_MS) out.limitMs = ms;
  return out;
}

/**
 * Einmal-Ansicht aus dem Netz (NetContent.viewOnce – WhatsApp, seit Bridge-Link 1.21 viewonce.v1 auch Signal und Telegram)
 * → Payload.Message mit dem vorbereiteten Medium in viewOnce (ViewOnceMedia), wie die App sie von MeshUp-Kontakten kennt:
 * im Text nur der Hinweis für ältere Apps, ohne Bildunterschrift (die Bridge schickt keinen englischen Hinweistext mehr),
 * Vorschaubild, Linkvorschau, Album, Sticker und Erwähnungen. Ein großes Foto kommt als Datei-Angebot mit image/…; Videos
 * immer so; Sprachnachrichten inline bzw. als Angebot mit audioDurationMs. viewLimit (wie oft bzw. wie lange nach dem
 * Öffnen) geht als limitCount/limitMs mit – nur zur Anzeige. null, wenn kein Medium vorbereitet ist (dann bleibt die
 * Beschreibung „📷 Bild (einmal ansehen)“) oder es ein Sticker ist.
 */
function viewOncePayload(ev, c, prepared, opts = {}) {
  if (!prepared || isSticker(c) || c.poll || c.location) return null;
  const { image, imageWidth, imageHeight, audio, audioDurationMs, file } = prepared;
  let media;
  let kind;
  if (image) {
    media = { image, width: imageWidth || 0, height: imageHeight || 0 };
    kind = 'photo';
  } else if (audio) {
    media = { audio, audioDurationMs: audioDurationMs || 0 };
    kind = 'voice';
  } else if (file) {
    // Kein Vorschaubild: Es bliebe bei den Geräten als dauerhafte Vorschau stehen.
    media = { file: { ...file, thumbnail: null }, ...(audioDurationMs ? { audioDurationMs } : {}) };
    kind = /^image\//i.test(String(file.mime || '')) ? 'photo' : c.media?.kind === 'audio' ? 'voice' : 'video';
  } else {
    return null;
  }
  const msg = { $type: 'msg', id: ev.eventId, sentAt: ev.at, text: VIEW_ONCE_FALLBACK[kind], viewOnce: { ...media, ...viewLimitInfo(c.viewLimit) } };
  if (c.replyTo) msg.replyTo = c.replyTo;
  if (opts.thread) threadFields(msg, c);
  if (c.expiresInMs) msg.expiresInMs = c.expiresInMs;
  return msg;
}

/** Antworten eines Umfrageergebnisses höchstens (Telegram: 12). */
const POLL_RESULTS_MAX = 32;

const voterCount = (n) => {
  const v = Number(n);
  return Number.isFinite(v) && v > 0 ? Math.min(Math.floor(v), Number.MAX_SAFE_INTEGER) : 0;
};

/**
 * Ergebnis von net.cmd poll_results (pollresults.v1) für die Geräte: {closed, totalVoters, answers [{id, index, voters,
 * chosen}]}. id ist die Options-ID des Netzes (wie NetContent.poll.options[].id), index die Stelle der Antwort in
 * Payload.Message.poll.options – über die gemerkten Options-IDs der Umfrage (ids, Gateway.pollIds); unbekannt -1, dann ordnet
 * die App nach der Reihenfolge. Unbrauchbare Einträge fallen weg, Zahlen sind ganz und nie negativ.
 */
function pollResults(data, ids = null) {
  const src = data && typeof data === 'object' ? data : {};
  const answers = (Array.isArray(src.answers) ? src.answers : [])
    .filter((a) => a && typeof a === 'object' && (typeof a.id === 'string' || typeof a.id === 'number'))
    .slice(0, POLL_RESULTS_MAX)
    .map((a) => {
      const id = String(a.id);
      return { id, index: Array.isArray(ids) ? ids.indexOf(id) : -1, voters: voterCount(a.voters), chosen: a.chosen === true };
    });
  return { closed: src.closed === true, totalVoters: voterCount(src.totalVoters), answers };
}

module.exports = {
  netPresence,
  isSticker,
  stickerInfo,
  stickerLabel,
  stickerWithBytes,
  stickerMetaOut,
  webpAnimated,
  imageAnimated,
  legacyAnimatedSticker,
  lottieSticker,
  LOTTIE_UNSUPPORTED,
  LOTTIE_MIME,
  LOTTIE_NAME,
  LOTTIE_MAX,
  STICKER_SIZE,
  STORY_KIND,
  STORY_TTL_MS,
  storyPayload,
  networkLabel,
  describeContent,
  describeMedia,
  messageText,
  viewOncePayload,
  viewLimitInfo,
  VIEW_ONCE_FALLBACK,
  viewOnceKind,
  viewOnceSource,
  viewOnceSendProblem,
  viewOnceToContent,
  cardText,
  vcardNames,
  icsSummary,
  locationInfo,
  linkInfo,
  groupInviteInfo,
  previewContent,
  albumInfo,
  ALBUM_MAX,
  mentionSpans,
  customEmojis,
  emojiUris,
  MENTION_MAX,
  callInfo,
  callText,
  POLL_MAX_OPTIONS,
  POLL_MAX_OPTION,
  pollResults,
  contentToPayload,
  payloadToContent,
  hasMedia,
  mediaKindFor,
  stripEmpty,
  netChat,
  netGhost,
  netState,
  netError,
  netLoginStep,
  duration,
  Unsupported,
};
