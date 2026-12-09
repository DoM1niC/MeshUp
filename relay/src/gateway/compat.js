'use strict';

/**
 * Kompatibilitätsmodus – **nur ein Übergang bis P3** (App mit Bridge-Unterstützung), abschaltbar, Standard aus.
 *
 * Eine unveränderte App kennt die Net*-Payloads nicht und verwirft sie still. Damit P2 trotzdem benutzbar ist, schickt das
 * Gateway Geräten ohne Hello.FEATURE_NETWORKS die Netz-Ereignisse als gewöhnliche Textnachrichten des Bridge-Kontakts:
 *
 *   [WA] Anna: Hallo                       Einzelchat
 *   [WA] Familie › Anna: Hallo             Gruppe
 *   [WA] Ich → Anna: …                      auf dem Handy selbst geschrieben
 *   [Snapchat] Anna: Hallo                 ein anderes Netz (zweite Bridge) – das Kürzel kommt aus translate.networkLabel
 *
 * Die ID der Textnachricht ist die Ereignis-ID der Bridge – so passen Bearbeiten, Löschen und Reaktionen aus dem Netz auf
 * genau diese Nachricht (Edit/Delete/Reaction vom selben Absender B), und eine Antwort in der App auf „[WA] …“ geht an
 * deren Chat, als Antwort auf das Original. Zurück:
 *
 *   @Anna Text   an einen Chat (Name, Teil davon, Nummer aus /chats; „@"Name mit Leerzeichen" Text“)
 *   Text         an den zuletzt benutzten Chat
 *   /befehl      an das Gateway selbst (/hilfe)
 *
 * Zustellstand eigener Nachrichten: ✓ = beim Gateway, ✓✓ = vom Netz angenommen (die Quittung des Umschlags hält das Gateway
 * zurück, bis net.ack ok kommt), blau = im Netz gelesen (ReadReceipt). Scheitert eine Sendung, kommt ein Hinweis als Text.
 */
const crypto = require('node:crypto');
const translate = require('./translate');

const MAX_EVENTS = 5000;
const MAX_SENT = 2000;
const ACK_TIMEOUT_MS = 10 * 60 * 1000;
const HINT_INTERVAL_MS = 3600 * 1000;
const CHAT_KINDS = new Set(['dm', 'group', 'channel']);

/** Hilfe; tag = Kürzel der Netze in den Textzeilen, z. B. „[WA]“ bzw. „[WA]/[Snapchat]“. */
function help(tag = '[WA]') {
  return [
    'Befehle der Bridge:',
    '/status – Verbindung, Logins, Geräte',
    '/chats [Suche] – Chats mit Nummern',
    '/an <Name|Nr> – Ziel für Nachrichten ohne @',
    '/kompat an|aus – Kompatibilitätsmodus',
    '/entkoppeln ja – Kopplung aufheben',
    '',
    `Im Kompatibilitätsmodus erscheinen Netz-Nachrichten hier als Text („${tag} Name: …“). Schreiben:`,
    '@Name Text – an einen Chat (Name, Teil davon oder Nummer aus /chats)',
    'Text – an den zuletzt benutzten Chat',
    `Antworten und Reaktionen auf eine ${tag}-Nachricht gehen an deren Chat.`,
    '',
    'Das ist ein Übergang: Eine spätere App-Version zeigt Netz-Chats direkt an.',
  ].join('\n');
}

const HELP = help();

class Compat {
  constructor(gw, data, { enabled = false } = {}) {
    this.gw = gw;
    this.data = data;
    this.defaultEnabled = enabled;
    data.events ??= {}; // Ereignis-ID → [Chat, Zeit] (als Text gezeigt)
    data.sent ??= {}; // MeshUp-ID eigener Nachricht → {chatId, eventId, at, envId, acked, read}
    data.byEvent ??= {}; // Ereignis-ID eigener Nachricht → MeshUp-ID
    data.list ??= []; // Reihenfolge der letzten /chats-Ausgabe
  }

  get enabled() {
    return this.data.enabled ?? this.defaultEnabled;
  }

  /** Daten des Kompatibilitätsmodus liegen in hot.json (store.js, GatewayState). */
  save() {
    this.gw.state.save('hot');
  }

  reset() {
    for (const k of ['events', 'sent', 'byEvent']) this.data[k] = {};
    this.data.list = [];
    this.data.lastChat = null;
    this.save();
  }

  // ---------------------------------------------------------------- Hilfen

  get chats() {
    return this.gw.state.data.chats;
  }

  ghostName(id, chat) {
    const g = this.gw.state.data.ghosts[id];
    if (g?.name) return g.name;
    const m = chat?.members?.find((x) => x.id === id);
    if (m?.name) return m.name;
    const tel = g?.identifiers?.find((i) => i.startsWith('tel:'));
    if (tel) return tel.slice(4);
    return String(id || '?').replace(/^@[a-z]+_/, '').replace(/:.*$/, '');
  }

  title(chat) {
    if (!chat) return '?';
    if (chat.name) return chat.name;
    if (chat.dmWith) return this.ghostName(chat.dmWith, chat);
    return chat.remoteId || chat.chatId;
  }

  label(network) {
    return `[${translate.networkLabel(network)}]`;
  }

  /** Kürzel aller Netze der Bridges („[WA]“, „[WA]/[Snapchat]“); ohne bekannte Netze „[WA]“ wie früher. */
  tags() {
    const ids = [...new Set(this.gw.bridges.list.flatMap((c) => c.networks.map((n) => n.id)))];
    return ids.length ? ids.map((id) => this.label(id)).join('/') : '[WA]';
  }

  line(ev, chat, body) {
    const tag = this.label(ev.network || chat?.network);
    if (ev.fromMe) return `${tag} Ich → ${this.title(chat)}: ${body}`;
    const sender = this.ghostName(ev.sender, chat);
    if (chat && chat.kind !== 'dm') return `${tag} ${this.title(chat)} › ${sender}: ${body}`;
    return `${tag} ${sender}: ${body}`;
  }

  /** Zu einer ID in der App (gezeigtes Ereignis oder eigene Nachricht): Chat und Ereignis-ID im Netz. */
  target(id) {
    if (!id) return null;
    const e = this.data.events[id];
    if (e) return { chatId: e[0], eventId: id };
    const s = this.data.sent[id];
    if (s?.eventId) return { chatId: s.chatId, eventId: s.eventId };
    if (s) return { chatId: s.chatId, eventId: null };
    return null;
  }

  deliverCompat(p, { wake = false } = {}) {
    return this.gw.deliver({ forNet: null, forCompat: p, wake, kind: 'compat' });
  }

  reply(text, wake = false) {
    this.gw.sendText(text, { wake });
  }

  // ---------------------------------------------------------------- Netz → Geräte

  onEvent(ev, silent) {
    const c = ev.inner;
    // Echo einer Sendung aus dem Kompatibilitätsmodus: nur die Ereignis-ID merken (Lesebestätigungen, Reaktionen).
    if (ev.txn && this.data.sent[ev.txn]) {
      this.data.sent[ev.txn].eventId = ev.eventId;
      this.data.byEvent[ev.eventId] = ev.txn;
      this.save();
      return;
    }
    if (!this.enabled || silent || !c) return;
    const chat = this.chats[ev.chatId];
    if (chat && !CHAT_KINDS.has(chat.kind)) return;
    const wake = !ev.fromMe;
    switch (c.type) {
      case 'edit': {
        // Nachgereicht (editmedia.v1, etwa die HD-Fassung eines Fotos) zu einer Nachricht, die hier nie ankam: nichts zu zeigen.
        if (c.hideEdited && !this.data.events[c.id]) return;
        if (this.data.events[c.id]) {
          this.deliverCompat({ $type: 'edit', id: c.id, text: this.line(ev, chat, c.text ?? ''), editedAt: c.editedAt || ev.at }, { wake: false });
        } else {
          this.show(ev, chat, `(bearbeitet) ${c.text ?? ''}`, wake);
        }
        return;
      }
      case 'delete': {
        const ids = (c.ids || []).filter((id) => this.data.events[id]);
        if (ids.length) this.deliverCompat({ $type: 'delete', ids });
        return;
      }
      case 'react': {
        const target = this.data.events[c.messageId] ? c.messageId : this.data.byEvent[c.messageId];
        if (target) this.deliverCompat({ $type: 'react', messageId: target, emoji: c.emoji || '', at: c.at || ev.at }, { wake: wake && !!c.emoji });
        return;
      }
      default:
        // Threads (thread.v1) kennt der Kompatibilitätsmodus nicht: Die Rückfall-Antwort reicht (ohne replyTo die Wurzel).
        this.show(ev, chat, translate.describeContent(c), wake, c.replyTo || c.thread);
    }
  }

  show(ev, chat, body, wake, replyTo = null) {
    const reply = replyTo ? (this.data.events[replyTo] ? replyTo : this.data.byEvent[replyTo]) : null;
    this.deliverCompat({ $type: 'msg', id: ev.eventId, sentAt: ev.at || this.gw.now(), text: this.line(ev, chat, body), ...(reply ? { replyTo: reply } : {}) }, { wake });
    this.data.events[ev.eventId] = [ev.chatId, ev.at || this.gw.now()];
    if (!ev.fromMe) this.data.lastChat = ev.chatId;
    this.save();
  }

  /** Lesebestätigung aus dem Netz: eigene Nachrichten bis dorthin blau. */
  onReceipt(b) {
    if (!this.enabled || b.delivered) return;
    const owner = this.gw.ownerIdFor(b.chatId);
    if (b.reader === owner) return;
    const upTxn = this.data.byEvent[b.upTo];
    const up = upTxn && this.data.sent[upTxn];
    if (!up) return;
    const ids = Object.entries(this.data.sent)
      .filter(([, s]) => s.chatId === b.chatId && !s.read && s.at <= up.at)
      .map(([id, s]) => {
        s.read = true;
        return id;
      });
    if (!ids.length) return;
    this.save();
    this.deliverCompat({ $type: 'read', ids, at: b.at || this.gw.now() });
  }

  onSendAccepted(txn, eventId, duplicate) {
    const s = this.data.sent[txn];
    if (!s) return;
    if (eventId) {
      s.eventId = eventId;
      this.data.byEvent[eventId] = txn;
    }
    this.save();
    // Schon einmal angenommen (Wiederholung nach Neustart): Die Quittung des Netzes kam vielleicht schon.
    if (duplicate) this.accepted(txn);
  }

  accepted(txn) {
    const s = this.data.sent[txn];
    if (!s || s.acked) return;
    s.acked = true;
    this.save();
    if (s.envId) this.gw.releaseHeld(s.envId);
  }

  onAck(b) {
    const s = b.txn && this.data.sent[b.txn];
    if (!s) return;
    if (b.eventId && !s.eventId) {
      s.eventId = b.eventId;
      this.data.byEvent[b.eventId] = b.txn;
    }
    if (b.ok) this.accepted(b.txn);
    else this.onSendFailed(b.txn, b.error || { code: 'internal' });
  }

  onSendFailed(txn, error) {
    const s = this.data.sent[txn];
    if (!s) return;
    const chat = this.chats[s.chatId];
    s.acked = true;
    this.save();
    if (s.envId) this.gw.releaseHeld(s.envId);
    this.reply(`⚠ Nicht gesendet an ${this.title(chat)}: ${error.message || error.code}`, true);
  }

  onLoginState(old, b) {
    if (!this.enabled || old?.state === b.state) return;
    const net = translate.networkLabel(b.network);
    switch (b.state) {
      case 'CONNECTED':
        if (old) this.reply(`✓ ${net} verbunden${b.remoteName ? ` (${b.remoteName})` : ''}`);
        break;
      case 'BAD_CREDENTIALS':
      case 'LOGGED_OUT':
        this.reply(`⚠ ${net}: abgemeldet${b.message ? ` (${b.message})` : ''} – neu verbinden nötig`, true);
        break;
      case 'wa-phone-offline':
        this.reply(`⚠ ${net}: Das Handy war lange nicht online. Bitte ${net} auf dem Handy öffnen, sonst trennt ${net} die Bridge.`, true);
        break;
      case 'UNKNOWN_ERROR':
        this.reply(`⚠ ${net}: Fehler${b.error ? ` (${b.error})` : ''}`, true);
        break;
      default:
        break;
    }
  }

  onLoginStep() {}

  onBridgeState() {}

  onDelivered() {}

  // ---------------------------------------------------------------- Geräte → Netz

  async onOwnerPayload(sender, p, ctx) {
    switch (p.$type) {
      case 'msg':
        return this.onOwnerMessage(sender, p, ctx);
      case 'read':
        if (this.enabled) this.onOwnerRead(p.ids);
        return 'ack';
      case 'react': {
        const t = this.enabled && this.target(p.messageId);
        if (t?.eventId) this.gw.queueSend(crypto.randomUUID(), t.chatId, { type: 'react', messageId: t.eventId, emoji: p.emoji || '', at: p.at }, { device: sender });
        return 'ack';
      }
      case 'edit': {
        const s = this.enabled && this.data.sent[p.id];
        if (s?.eventId) this.gw.queueSend(crypto.randomUUID(), s.chatId, { type: 'edit', id: s.eventId, text: p.text, editedAt: p.editedAt }, { device: sender });
        return 'ack';
      }
      case 'delete': {
        if (!this.enabled) return 'ack';
        const byChat = {};
        for (const id of p.ids || []) {
          const s = this.data.sent[id];
          if (s?.eventId) (byChat[s.chatId] ??= []).push(s.eventId);
        }
        for (const [chatId, ids] of Object.entries(byChat)) this.gw.queueSend(crypto.randomUUID(), chatId, { type: 'delete', ids }, { device: sender });
        return 'ack';
      }
      default:
        return 'ack';
    }
  }

  onOwnerRead(ids) {
    const newest = {};
    for (const id of ids || []) {
      const e = this.data.events[id];
      if (e && (!newest[e[0]] || newest[e[0]][1] < e[1])) newest[e[0]] = [id, e[1]];
    }
    for (const [chatId, [eventId]] of Object.entries(newest)) this.gw.bridgeRequest('net.read', { chatId, eventId, at: this.gw.now() });
  }

  async onOwnerMessage(sender, p, ctx) {
    const text = (p.text || '').trim();
    if (text.startsWith('/')) {
      this.command(text);
      return 'ack';
    }
    if (!this.enabled) {
      const now = this.gw.now();
      if (now - (this.data.hintAt || 0) > HINT_INTERVAL_MS) {
        this.data.hintAt = now;
        this.save();
        this.reply('Diese App zeigt Netz-Chats noch nicht an – das kommt mit einer späteren Version. Übergangsweise geht es mit /kompat an. /hilfe zeigt die Befehle.');
      }
      return 'ack';
    }
    if (p.image || p.audio || p.file || p.viewOnce || p.poll) {
      this.reply('Medien und Umfragen gehen noch nicht über die Bridge – bitte nur Text.');
      return 'ack';
    }
    let chatId = null;
    let body = text;
    if (text.startsWith('@')) {
      const r = this.parseTarget(text.slice(1));
      if (r.error) {
        this.reply(r.error);
        return 'ack';
      }
      chatId = r.chatId;
      body = r.rest;
      if (!body) {
        this.data.lastChat = chatId;
        this.save();
        this.reply(`→ Nachrichten ohne @ gehen jetzt an ${this.title(this.chats[chatId])}.`);
        return 'ack';
      }
    } else if (p.replyTo && this.target(p.replyTo)) {
      chatId = this.target(p.replyTo).chatId;
    } else {
      chatId = this.data.lastChat;
    }
    if (!chatId || !this.chats[chatId]) {
      this.reply(`An wen? „@Name Text“ schreiben oder auf eine ${this.tags()}-Nachricht antworten. /chats zeigt die Chats.`);
      return 'ack';
    }
    if (!body) return 'ack';
    // Ohne thread: Eine App ohne Netz-Chats kennt keine Threads, ihre Antwort geht als gewöhnliche Antwort.
    const content = { type: 'msg', text: body };
    const replyTarget = p.replyTo ? this.target(p.replyTo) : null;
    if (replyTarget?.eventId && replyTarget.chatId === chatId) content.replyTo = replyTarget.eventId;
    this.data.sent[p.id] = { chatId, eventId: null, at: p.sentAt || this.gw.now(), envId: ctx.envelopeId, acked: false, read: false };
    this.data.lastChat = chatId;
    this.save();
    this.gw.queueSend(p.id, chatId, content, { device: sender, compat: true });
    return 'hold';
  }

  /** „Name Text“ bzw. „"Name mit Leerzeichen" Text“ → {chatId, rest} oder {error}. */
  parseTarget(s) {
    const quoted = /^"([^"]+)"\s*(.*)$/s.exec(s);
    if (quoted) return this.resolveWith(quoted[1], quoted[2]);
    // Längster Chatname, mit dem der Text beginnt.
    const lower = s.toLowerCase();
    let best = null;
    for (const c of this.candidates()) {
      const t = this.title(c).toLowerCase();
      if (t && lower.startsWith(t) && /^($|[\s:,])/.test(s.slice(t.length)) && (!best || t.length > best.t.length)) best = { c, t };
    }
    if (best) return { chatId: best.c.chatId, rest: s.slice(best.t.length).replace(/^[\s:,]+/, '').trim() };
    const m = /^(\S+)\s*(.*)$/s.exec(s);
    if (!m) return { error: 'Wem? „@Name Text“' };
    return this.resolveWith(m[1].replace(/[:,]$/, ''), m[2]);
  }

  resolveWith(query, rest) {
    const r = this.resolve(query);
    if (r.chat) return { chatId: r.chat.chatId, rest: rest.trim() };
    if (r.ambiguous) return { error: `„${query}“ passt auf mehrere Chats: ${r.ambiguous.map((c) => this.title(c)).slice(0, 6).join(', ')}` };
    return { error: `Keinen Chat „${query}“ gefunden. /chats zeigt die Chats.` };
  }

  candidates() {
    return Object.values(this.chats).filter((c) => CHAT_KINDS.has(c.kind));
  }

  resolve(query) {
    const q = query.trim().toLowerCase();
    if (/^\d{1,3}$/.test(q) && this.data.list[Number(q) - 1] && this.chats[this.data.list[Number(q) - 1]]) return { chat: this.chats[this.data.list[Number(q) - 1]] };
    const all = this.candidates();
    for (const test of [(t) => t === q, (t) => t.startsWith(q), (t) => t.includes(q)]) {
      const hits = all.filter((c) => test(this.title(c).toLowerCase()));
      if (hits.length === 1) return { chat: hits[0] };
      if (hits.length > 1) return { ambiguous: hits };
    }
    const digits = q.replace(/\D/g, '');
    if (digits.length >= 4) {
      const hits = all.filter((c) => {
        const g = c.dmWith ? this.gw.state.data.ghosts[c.dmWith] : null;
        return [c.remoteId || '', ...(g?.identifiers || [])].some((x) => x.replace(/\D/g, '').includes(digits));
      });
      if (hits.length === 1) return { chat: hits[0] };
      if (hits.length > 1) return { ambiguous: hits };
    }
    return {};
  }

  // ---------------------------------------------------------------- Befehle

  command(text) {
    const [cmd, ...args] = text.slice(1).trim().split(/\s+/);
    const arg = args.join(' ');
    switch ((cmd || '').toLowerCase()) {
      case 'hilfe':
      case 'help':
      case '?':
        this.reply(help(this.tags()));
        return;
      case 'status':
        this.reply(this.statusText());
        return;
      case 'chats':
        this.reply(this.chatList(arg));
        return;
      case 'an':
      case 'chat': {
        const r = this.resolveWith(arg, '');
        if (r.error) this.reply(r.error);
        else {
          this.data.lastChat = r.chatId;
          this.save();
          this.reply(`→ Nachrichten ohne @ gehen jetzt an ${this.title(this.chats[r.chatId])}.`);
        }
        return;
      }
      case 'kompat': {
        const v = arg.toLowerCase();
        if (['an', 'ein', 'on'].includes(v)) this.data.enabled = true;
        else if (['aus', 'off'].includes(v)) this.data.enabled = false;
        this.save();
        this.reply(`Kompatibilitätsmodus ${this.enabled ? 'an – Netz-Nachrichten erscheinen hier als Text.' : 'aus.'}`);
        return;
      }
      case 'pair':
      case 'koppeln':
        this.reply('Diese Bridge ist schon mit deinem Konto gekoppelt.');
        return;
      case 'entkoppeln':
        if (arg.toLowerCase() !== 'ja') {
          this.reply('Kopplung wirklich aufheben? Dann „/entkoppeln ja“. Danach nimmt die Bridge nichts mehr von dir an, bis sie neu gekoppelt wird.');
          return;
        }
        this.reply('Kopplung aufgehoben.');
        this.gw.unpair('unpair');
        return;
      default:
        this.reply(`Unbekannter Befehl „/${cmd}“. /hilfe zeigt die Befehle.`);
    }
  }

  statusText() {
    const s = this.gw.status();
    const lines = [`Bridge „${s.name}“ (Gateway ${s.version})`];
    if (s.bridges.length > 1) {
      // Mehrere Bridges: je Netz eine Zeile.
      for (const b of s.bridges) lines.push(b.connected ? `meshup-bridge ${b.version || '?'} für ${b.label}: verbunden` : `meshup-bridge für ${b.label}: nicht verbunden`);
    } else {
      lines.push(s.bridge.connected ? `meshup-bridge ${s.bridge.version || '?'}: verbunden` : 'meshup-bridge: nicht verbunden');
    }
    for (const l of s.logins) lines.push(`${translate.networkLabel(l.network)}: ${l.state}${l.remoteName ? ` (${l.remoteName})` : ''}`);
    lines.push(`${s.chats} Chats, ${s.ghosts} Kontakte`);
    lines.push(`Deine Geräte: ${s.devices.map((d) => `${d.key.slice(0, 8)}${d.connected ? ' (verbunden)' : ''}${d.queued ? `, ${d.queued} wartend` : ''}`).join('; ')}`);
    lines.push(`Kompatibilitätsmodus: ${s.compat ? 'an' : 'aus'}`);
    if (this.data.lastChat && this.chats[this.data.lastChat]) lines.push(`Aktueller Chat: ${this.title(this.chats[this.data.lastChat])}`);
    return lines.join('\n');
  }

  chatList(filter) {
    const f = (filter || '').toLowerCase();
    const lastAt = {};
    for (const [, [chatId, at]] of Object.entries(this.data.events)) lastAt[chatId] = Math.max(lastAt[chatId] || 0, at);
    const list = this.candidates()
      .filter((c) => !f || this.title(c).toLowerCase().includes(f))
      .sort((a, b) => (lastAt[b.chatId] || 0) - (lastAt[a.chatId] || 0) || this.title(a).localeCompare(this.title(b)))
      .slice(0, 40);
    this.data.list = list.map((c) => c.chatId);
    this.save();
    if (!list.length) return f ? `Kein Chat mit „${filter}“.` : 'Noch keine Chats von der Bridge.';
    return list.map((c, i) => `${i + 1}. ${this.title(c)}${this.detail(c)} ${this.label(c.network)}`).join('\n') + '\n\n„@Nr Text“ schreibt an den Chat.';
  }

  /** Zusatz in der Chatliste: Gruppe bzw. Telefonnummer des Gegenübers (gleiche Namen unterscheiden). */
  detail(c) {
    if (c.kind === 'group') return ' (Gruppe)';
    const tel = (c.dmWith && this.gw.state.data.ghosts[c.dmWith]?.identifiers?.find((x) => x.startsWith('tel:'))) || null;
    return tel ? ` (${tel.slice(4)})` : '';
  }

  // ---------------------------------------------------------------- Aufräumen

  /** Jede Minute: Unbestätigtes als gescheitert melden, Listen kürzen – gespeichert nur, wenn sich etwas änderte. */
  sweep() {
    const now = this.gw.now();
    for (const [txn, s] of Object.entries(this.data.sent)) {
      if (!s.acked && now - s.at > ACK_TIMEOUT_MS && !this.gw.state.data.outbox[txn]) this.onSendFailed(txn, { code: 'timeout', message: 'keine Bestätigung vom Netz' });
    }
    let changed = false;
    const trim = (obj, max, at) => {
      const keys = Object.keys(obj);
      if (keys.length <= max) return;
      keys.sort((a, b) => at(obj[a]) - at(obj[b]));
      for (const k of keys.slice(0, keys.length - max)) delete obj[k];
      changed = true;
    };
    trim(this.data.events, MAX_EVENTS, (e) => e[1]);
    trim(this.data.sent, MAX_SENT, (s) => s.at);
    for (const [eventId, txn] of Object.entries(this.data.byEvent)) {
      if (this.data.sent[txn]) continue;
      delete this.data.byEvent[eventId];
      changed = true;
    }
    if (changed) this.save();
  }
}

module.exports = { Compat, HELP, help };
