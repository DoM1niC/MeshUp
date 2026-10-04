'use strict';

/**
 * Übersetzung zwischen dem netzneutralen Inhalt des Bridge-Links (NetContent, docs/bridge-link.md §5) und den
 * MeshUp-Payloads. Die Umwandlung Matrix ⇄ NetContent macht die Bridge; hier nur noch NetContent ⇄ Payload:
 *
 *  - Richtung Geräte: NetEvent.inner = ein vorhandener Payload (Message, Edit, Delete, Reaction, ChatTimer), dessen ID die
 *    Ereignis-ID ist; was sich nicht abbilden lässt, wird ein Systemhinweis (NetNotice).
 *  - Richtung Bridge: NetSend.inner (Message, Edit, Delete, Reaction, ChatTimer) → NetContent.
 *  - Kompatibilitätsmodus (Übergang bis P3): ein Ereignis als Textzeile „[WA] Name: Text“ für Apps ohne Net*-Payloads.
 *
 * Medien gehen in P2 noch nicht über (P5: media.get/media.put, inline bis ≈ 600 KiB, sonst FileOffer) – sie erscheinen als
 * Beschreibung („📷 Bild – Bildunterschrift“).
 */

const LABELS = { whatsapp: 'WA', signal: 'Signal', telegram: 'TG', discord: 'Discord' };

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
  if (m.kind === 'sticker') return 'Sticker';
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

/** Text einer Nachricht samt Beschreibung von Medien, Standort, Umfrage. */
function messageText(c) {
  const parts = [];
  if (c.media) parts.push(describeMedia(c.media));
  if (c.sticker && !c.media) parts.push('Sticker');
  if (c.location) parts.push(`📍 Standort: ${c.location.lat.toFixed(5)}, ${c.location.lon.toFixed(5)}${c.location.name ? ` (${c.location.name})` : ''}`);
  if (c.poll) {
    const opts = (c.poll.options || []).map((o) => o.text).join(' / ');
    return `📊 Umfrage: ${c.text || ''}${opts ? ` – ${opts}` : ''}`;
  }
  if (c.text) parts.push(c.text);
  let out = parts.join(' – ');
  if (c.viewOnce) out = `${out} (einmal ansehen)`.trim();
  return out;
}

/** Lesbare Fassung eines beliebigen NetContent (Kompatibilitätsmodus, Systemhinweise). */
function describeContent(c) {
  if (!c) return '';
  switch (c.type) {
    case 'msg':
      return messageText(c) || '(leer)';
    case 'notice':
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
 * NetContent eines Ereignisses → MeshUp-Payload für NetEvent.inner, oder {notice}. ev = net.event-Inhalt.
 * @returns {{inner: object|null, notice: {kind: string, text: string}|null}}
 */
function contentToPayload(ev) {
  const c = ev.inner || { type: 'unsupported' };
  switch (c.type) {
    case 'msg': {
      const text = messageText(c);
      const msg = { $type: 'msg', id: ev.eventId, sentAt: ev.at, text: text || null };
      if (c.replyTo) msg.replyTo = c.replyTo;
      if (c.forwarded) msg.forwarded = true;
      if (c.expiresInMs) msg.expiresInMs = c.expiresInMs;
      if (c.location && !c.poll) msg.location = { lat: c.location.lat, lon: c.location.lon };
      if (c.poll) {
        msg.text = c.text || '';
        msg.poll = { options: (c.poll.options || []).map((o) => o.text), multiple: c.poll.maxSelections !== 1 };
      }
      return { inner: msg, notice: null };
    }
    case 'edit':
      return { inner: { $type: 'edit', id: c.id, text: c.text ?? '', editedAt: c.editedAt || ev.at }, notice: null };
    case 'delete':
      return { inner: { $type: 'delete', ids: c.ids || [] }, notice: null };
    case 'react':
      return { inner: { $type: 'react', messageId: c.messageId, emoji: c.emoji || '', at: c.at || ev.at }, notice: null };
    case 'timer':
      return { inner: { $type: 'timer', disappearingMs: c.disappearingMs || 0, at: ev.at }, notice: null };
    case 'notice':
      return { inner: null, notice: { kind: c.kind || 'system', text: c.text || '' } };
    default:
      // Status (P6), Stimmen (P7, Options-IDs) und Unbekanntes: als Hinweis.
      return { inner: null, notice: { kind: c.type === 'story' ? 'story' : 'unsupported', text: describeContent(c) } };
  }
}

class Unsupported extends Error {
  constructor(message) {
    super(message);
    this.code = 'unsupported';
  }
}

/** Payload eines Geräts (NetSend.inner bzw. Kompatibilitätsmodus) → NetContent; wirft Unsupported. */
function payloadToContent(p) {
  switch (p.$type) {
    case 'msg': {
      if (p.image || p.audio || p.file || p.viewOnce || p.album) throw new Unsupported('Medien gehen noch nicht über die Bridge (kommt mit P5)');
      if (p.poll) throw new Unsupported('Umfragen gehen noch nicht über die Bridge');
      const c = { type: 'msg' };
      if (p.text) c.text = p.text;
      if (p.replyTo) c.replyTo = p.replyTo;
      if (p.forwarded) c.forwarded = true;
      if (p.expiresInMs) c.expiresInMs = p.expiresInMs;
      if (p.location) c.location = { lat: p.location.lat, lon: p.location.lon };
      if (!c.text && !c.location) throw new Unsupported('Leere Nachricht');
      return c;
    }
    case 'edit':
      return { type: 'edit', id: p.id, text: p.text, editedAt: p.editedAt };
    case 'delete':
      return { type: 'delete', ids: p.ids };
    case 'react':
      return { type: 'react', messageId: p.messageId, emoji: p.emoji, at: p.at };
    case 'timer':
      return { type: 'timer', disappearingMs: p.disappearingMs };
    default:
      throw new Unsupported(`${p.$type} geht nicht über die Bridge`);
  }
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
        }
      : null,
  };
}

function netGhost(g) {
  return { $type: 'net-ghost', ghostId: g.ghostId, network: g.network || '', name: g.name ?? null, avatar: g.avatar ?? null, identifiers: g.identifiers || [], isBot: !!g.isBot };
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
  };
}

function netError(e) {
  return e ? { code: e.code || 'internal', message: e.message ?? null, retryable: !!e.retryable } : null;
}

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
    fields: (l.fields || []).map((x) => ({ id: x.id, type: x.type, name: x.name, description: x.description ?? null, pattern: x.pattern ?? null, options: x.options || [] })),
    webauthn: l.webauthn ?? null,
    url: l.url ?? null,
    loginId: l.loginId ?? null,
    error: netError(l.error),
  };
}

module.exports = {
  networkLabel,
  describeContent,
  describeMedia,
  messageText,
  contentToPayload,
  payloadToContent,
  netChat,
  netGhost,
  netState,
  netError,
  netLoginStep,
  duration,
  Unsupported,
};
