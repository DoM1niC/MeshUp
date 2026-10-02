'use strict';
/* global MeshLinks, MeshI18n */

/*
 * Oberfläche von MeshUp am Computer. Alle Daten kommen per RPC vom Handy (window.meshup.rpc);
 * hier wird nur angezeigt und gesendet. Aufbau wie WhatsApp am Computer. Texte über t() aus
 * i18n.js (Englisch oder Deutsch, je nach Systemsprache).
 */

const api = window.meshup;
const { t, parts, locale: LOCALE } = MeshI18n;
const KIND = { TEXT: 0, IMAGE: 1, SYSTEM: 2, VOICE: 3, CALL: 4, FILE: 5, LOCATION: 6 };
const STATUS = { PENDING: 0, SENT: 1, DELIVERED: 2, READ: 3, FAILED: 4 };
const PAGE = 80;
const QUICK = ['👍', '❤️', '😂', '😮', '😢', '🙏'];
const EMOJIS = (
  '😀 😃 😄 😁 😆 😅 🤣 😂 🙂 🙃 😉 😊 😇 🥰 😍 🤩 😘 😗 😚 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🤫 🤔 🤐 🤨 😐 ' +
  '😑 😶 😏 😒 🙄 😬 😮‍💨 🤥 😌 😔 😪 🤤 😴 😷 🤒 🤕 🤢 🤮 🥵 🥶 🥴 😵 🤯 🤠 🥳 😎 🤓 🧐 😕 😟 🙁 😮 ' +
  '😯 😲 😳 🥺 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 💀 💩 🤡 👻 👽 🤖 😺 🙈 ' +
  '👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 🤚 🖐️ 👋 🤝 🙏 👏 🙌 👐 🤲 💪 🫶 ✍️ 💅 👀 🧠 🫡 🤷 🤦 ' +
  '❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❤️‍🔥 💕 💞 💓 💗 💯 🔥 ✨ ⭐ 🌟 💫 🎉 🎊 🎁 🎂 🍻 🥂 🍾 ☕ 🍕 🍔 🍟 ' +
  '⚽ 🏀 🎮 🎵 🎶 📷 📍 🚗 ✈️ 🚀 🏖️ ⛰️ 🌈 ☀️ 🌙 ⚡ ✅ ❌ ⚠️ ❓ ❗ 💡 📌 🔒 🕒 📅 💬 👑 🇩🇪 🇦🇹 🇨🇭 🇸🇪'
).split(' ');

// Farben wie in der App (Theme.kt), Auswahl über Java-hashCode – gleiche Farbe wie auf dem Handy.
const NAMES_LIGHT = ['#1f7aec', '#d62976', '#00a884', '#e26a00', '#8e44ad', '#009de2', '#c0392b', '#2e8b57'];
const NAMES_DARK = ['#53bdeb', '#ff72a1', '#25d366', '#ffa86f', '#c58af9', '#6bcbef', '#ff6b6b', '#7fd99b'];
const INITIALS_LIGHT = [['#ffe8d5', '#a35a1d'], ['#d7eefb', '#1a6ca0'], ['#ddf5e3', '#2e7d4f'], ['#eee2fb', '#7b47b8'], ['#d5f3f1', '#1f7a72'], ['#fce1ec', '#b23a6b'], ['#fde2e0', '#b33a33'], ['#fbf2cf', '#8a6d00']];
const INITIALS_DARK = [['#3e2d23', '#f2a65a'], ['#0f3349', '#53bdeb'], ['#1c3a2b', '#7fd99b'], ['#34254a', '#c58af9'], ['#123a3a', '#4fd1c5'], ['#3e1f2e', '#ff72a1'], ['#3f2020', '#ff8a80'], ['#3a3418', '#ffd54f']];
const darkMode = window.matchMedia('(prefers-color-scheme: dark)');

const ICONS = {
  more: 'M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z',
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  send: 'M2.01 21 23 12 2.01 3 2 10l15 2-15 2z',
  emoji: 'M15.5 11a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm-7 0a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm3.49-9C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm0-4c-1.48 0-2.75-.81-3.45-2H6.88c.8 2.05 2.79 3.5 5.12 3.5s4.32-1.45 5.12-3.5h-1.67c-.69 1.19-1.97 2-3.45 2z',
  reply: 'M10 9V5l-7 7 7 7v-4.1c5 0 8.5 1.6 11 5.1-1-5-4-10-11-11z',
  close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  lock: 'M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z',
  check: 'M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  checks: 'M18 7l-1.41-1.41-6.34 6.34 1.41 1.41L18 7zm4.24-1.41L11.66 16.17 7.48 12l-1.41 1.41L11.66 19l12-12-1.42-1.41zM.41 13.41 6 19l1.41-1.41L1.83 12 .41 13.41z',
  clock: 'M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z',
  error: 'M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
  play: 'M8 5v14l11-7z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  place: 'M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 0 1 0-5 2.5 2.5 0 0 1 0 5z',
  forward: 'M14 9V5l7 7-7 7v-4.1c-5 0-8.5 1.6-11 5.1 1-5 4-10 11-11z',
  down: 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z',
  call: 'M20.01 15.38c-1.23 0-2.42-.2-3.53-.56a.98.98 0 0 0-1.01.24l-1.57 1.97c-2.83-1.35-5.48-3.9-6.89-6.83l1.95-1.66c.27-.28.35-.67.24-1.02-.37-1.11-.56-2.3-.56-3.53 0-.54-.45-.99-.99-.99H4.19C3.65 3 3 3.24 3 3.99 3 13.28 10.73 21 20.01 21c.71 0 .99-.63.99-1.18v-3.45c0-.54-.45-.99-.99-.99z',
  muted: 'M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51A8.8 8.8 0 0 0 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3 3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06a8.99 8.99 0 0 0 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4 9.91 6.09 12 8.18V4z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  group: 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z',
  person: 'M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  phone: 'M15.5 1h-8A2.5 2.5 0 0 0 5 3.5v17A2.5 2.5 0 0 0 7.5 23h8a2.5 2.5 0 0 0 2.5-2.5v-17A2.5 2.5 0 0 0 15.5 1zm-4 21c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm4.5-4H7V4h9v14z',
  wifi: 'M1 9l2 2c4.97-4.97 13.03-4.97 18 0l2-2C16.93 2.93 7.08 2.93 1 9zm8 8 3 3 3-3a4.24 4.24 0 0 0-6 0zm-4-4 2 2a7.07 7.07 0 0 1 10 0l2-2C15.14 9.14 8.87 9.14 5 13z',
};

const LOGO =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" rx="26" fill="#0078D4"/>' +
      '<g transform="translate(27.6 27.6) scale(2.2)"><path fill="#fff" d="M12 2C6.48 2 2 6.03 2 11c0 2.39 1.05 4.56 2.75 6.17L4 22l4.32-2.16C9.47 20.27 10.71 20.5 12 20.5c5.52 0 10-4.03 10-9S17.52 2 12 2z"/>' +
      '<path fill="none" stroke="#0078D4" stroke-width="1.2" stroke-linejoin="round" d="M7.5 13.2 12 7.4l4.5 5.8z"/>' +
      '<g fill="#0078D4"><circle cx="7.5" cy="13.2" r="2"/><circle cx="12" cy="7.4" r="2"/><circle cx="16.5" cy="13.2" r="2"/></g></g></svg>',
  );

/** Zustand der Oberfläche. Nachrichten des offenen Chats chronologisch in msgs. */
const S = {
  app: null,
  profile: null,
  chats: [],
  filter: 'all',
  query: '',
  open: null,
  msgs: [],
  hasMore: false,
  loadingMore: false,
  replyTo: null,
  drafts: new Map(),
  focused: document.hasFocus(),
  unreadSeen: null,
  avatars: new Map(),
  media: new Map(),
  audio: null,
  layout: null,
};

// ------------------------------------------------------------------ Hilfsfunktionen

function h(tag, props, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'style') Object.assign(el.style, v);
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) {
    if (c == null || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

function icon(name, cls = '') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', `icon ${cls}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name]);
  svg.append(path);
  return svg;
}

function javaHash(s) {
  let hash = 0;
  for (let i = 0; i < s.length; i++) hash = (Math.imul(31, hash) + s.charCodeAt(i)) | 0;
  return hash;
}

function senderColor(key) {
  const palette = darkMode.matches ? NAMES_DARK : NAMES_LIGHT;
  return palette[(javaHash(key || '') & 0x7fffffff) % palette.length];
}

function initialsOf(name) {
  const n = (name || '').trim();
  if (!n || n.startsWith('~')) return null;
  const words = n.split(/\s+/).map((w) => [...w].find((c) => /[\p{L}\p{N}]/u.test(c))).filter(Boolean);
  if (!words.length) return null;
  return (words.length >= 2 ? words[0] + words[words.length - 1] : words[0]).toUpperCase();
}

function b64ToBlob(data, mime) {
  const bin = atob(data);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Blob([bytes], { type: mime });
}

function loadAvatar(id) {
  if (!id) return null;
  if (!S.avatars.has(id)) {
    const p = api.rpc('avatar', { avatarId: id }).then((r) => URL.createObjectURL(b64ToBlob(r.data, r.mime)));
    p.catch(() => S.avatars.delete(id));
    S.avatars.set(id, p);
  }
  return S.avatars.get(id);
}

function loadMedia(key, params) {
  if (!S.media.has(key)) {
    const p = api.rpc('media', params).then((r) => URL.createObjectURL(b64ToBlob(r.data, r.mime)));
    p.catch(() => S.media.delete(key));
    S.media.set(key, p);
  }
  return S.media.get(key);
}

/** Profilbild oder Initialen auf einer festen Farbe je Kontakt (wie in der App). */
function avatar(avatarId, size, name, colorKey, group = false) {
  const el = h('div', { class: 'avatar', style: { width: `${size}px`, height: `${size}px`, fontSize: `${Math.round(size * 0.4)}px` } });
  const initials = group ? null : initialsOf(name);
  const pairs = darkMode.matches ? INITIALS_DARK : INITIALS_LIGHT;
  if (initials) {
    const [bg, fg] = pairs[(((javaHash(colorKey || name || '') % pairs.length) + pairs.length) % pairs.length)];
    el.style.background = bg;
    el.style.color = fg;
    el.textContent = initials;
  } else {
    el.style.background = darkMode.matches ? '#3b4a54' : '#dfe5e7';
    el.style.color = darkMode.matches ? '#aebac1' : '#ffffff';
    const i = icon(group ? 'group' : 'person');
    i.style.width = i.style.height = `${Math.round(size * 0.6)}px`;
    el.append(i);
  }
  const p = loadAvatar(avatarId);
  p?.then((url) => {
    el.replaceChildren(h('img', { src: url, alt: '' }));
    el.style.background = 'transparent';
  }).catch(() => {});
  return el;
}

// Formate der Systemsprache; auf Deutsch wie bisher „09:41“ und „02.10.26“, auf Englisch z. B. „9:41 AM“.
const fmtTime = new Intl.DateTimeFormat(LOCALE, { timeStyle: 'short' });
const fmtWeekday = new Intl.DateTimeFormat(LOCALE, { weekday: 'long' });
const fmtShort = new Intl.DateTimeFormat(LOCALE, { dateStyle: 'short' });
const fmtDayMonth = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long' });
const fmtFull = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long', year: 'numeric' });
const fmtMegabytes = new Intl.NumberFormat(LOCALE, { minimumFractionDigits: 1, maximumFractionDigits: 1, useGrouping: false });

const sameDay = (a, b) => new Date(a).toDateString() === new Date(b).toDateString();
const isYesterday = (time) => sameDay(time, Date.now() - 86400000);
const recent = (time) => Date.now() - time < 6 * 86400000;

function chatTime(time) {
  if (!time) return '';
  if (sameDay(time, Date.now())) return fmtTime.format(time);
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  return fmtShort.format(time);
}

function dayHeader(time) {
  if (sameDay(time, Date.now())) return t('today');
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  if (new Date(time).getFullYear() === new Date().getFullYear()) return fmtDayMonth.format(time);
  return fmtFull.format(time);
}

function duration(ms) {
  const s = Math.max(0, Math.round((ms || 0) / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

function bytes(n) {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${Math.round(n / 1024)} KB`;
  return `${fmtMegabytes.format(n / 1024 / 1024)} MB`;
}

const EMOJI_SEGMENT =
  /^(?:[0-9#*]️?⃣|\p{Regional_Indicator}{2}|(?:\p{Emoji_Presentation}|\p{Extended_Pictographic}️)(?:\p{Emoji_Modifier}|️|[\u{E0020}-\u{E007F}]|‍(?:\p{Emoji_Presentation}|\p{Extended_Pictographic})️?)*)$/u;
const graphemes = new Intl.Segmenter(LOCALE, { granularity: 'grapheme' });

/** Wie EmojiOnly.kt: 1–3 Emojis (und Leerzeichen) → Anzahl, sonst 0. */
function emojiCount(text) {
  const t = (text || '').trim();
  if (!t || t.length > 80) return 0;
  let n = 0;
  for (const { segment } of graphemes.segment(t)) {
    if (/^\s+$/u.test(segment)) continue;
    if (!EMOJI_SEGMENT.test(segment) || ++n > 3) return 0;
  }
  return n;
}

/**
 * Fehlertext für die Anzeige. Electron stellt Fehlern aus dem Hauptprozess „Error invoking
 * remote method 'rpc': Error: “ voran; die eigentliche Meldung (dort schon übersetzt) steht dahinter.
 */
function errorText(e) {
  return String(e?.message ?? e).replace(/^Error invoking remote method '[^']*': (?:\w*Error: )?/, '');
}

function toast(text) {
  const el = document.getElementById('toast');
  el.textContent = text;
  el.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => {
    el.hidden = true;
  }, 3500);
}

function closeFloating() {
  document.querySelectorAll('.popover, .menu, .emoji-panel').forEach((el) => el.remove());
  document.querySelectorAll('.msg.menu-open').forEach((el) => el.classList.remove('menu-open'));
}

function placeNear(el, anchor, above = true) {
  document.body.append(el);
  const a = anchor.getBoundingClientRect();
  const r = el.getBoundingClientRect();
  let left = Math.min(Math.max(8, a.left + a.width / 2 - r.width / 2), window.innerWidth - r.width - 8);
  let top = above ? a.top - r.height - 8 : a.bottom + 6;
  if (top < 8) top = a.bottom + 6;
  if (top + r.height > window.innerHeight - 8) top = Math.max(8, a.top - r.height - 8);
  el.style.left = `${left}px`;
  el.style.top = `${top}px`;
}

function dialog({ title, text, confirm, danger, onConfirm }) {
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, title),
      h('p', {}, text),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h('button', { class: danger ? 'danger' : '', onclick: () => { overlay.remove(); onConfirm(); } }, confirm),
      ),
    ),
  );
  document.body.append(overlay);
}

// ------------------------------------------------------------------ Kopplung

function renderPairing() {
  S.layout = 'pair';
  const st = S.app;
  const minutes = Math.max(1, Math.round((st.pairing.expires - Date.now()) / 60000));
  const root = document.getElementById('root');
  root.replaceChildren(
    h(
      'div',
      { class: 'pair' },
      h(
        'div',
        { class: 'pair-card' },
        h(
          'div',
          {},
          h('div', { class: 'pair-brand' }, h('img', { src: LOGO, alt: '' }), 'MeshUp'),
          h('h1', {}, t('pair_title')),
          h(
            'ol',
            {},
            h('li', {}, h('span', {}, parts('pair_step_open', { app: h('b', {}, 'MeshUp') }))),
            h(
              'li',
              {},
              h('span', {}, parts('pair_step_menu', { menu: h('span', { class: 'kbd' }, t('menu'), icon('more')), linked: h('b', {}, t('linked_devices')) })),
            ),
            h('li', {}, h('span', {}, parts('pair_step_scan', { add: h('b', {}, t('link_device')) }))),
          ),
          h('div', { class: 'pair-note' }, icon('lock'), h('span', {}, t('pair_note'))),
        ),
        h(
          'div',
          { class: 'qr-box' },
          h('div', { class: 'qr' }, h('img', { src: st.pairing.qr, alt: t('qr_alt') }), h('img', { class: 'logo', src: LOGO, alt: '' })),
          h('div', { class: 'qr-meta' }, t('code_expires', { count: minutes })),
          h('button', { class: 'link-btn', onclick: () => api.refreshPairing().then(onState) }, t('new_code')),
          h('div', { class: 'addresses', title: t('addresses_title') }, st.pairing.addresses.join(' · ') || t('no_network')),
        ),
      ),
    ),
  );
}

// ------------------------------------------------------------------ Hauptansicht

function renderMain() {
  if (S.layout !== 'main') {
    S.layout = 'main';
    document.getElementById('root').replaceChildren(
      h(
        'div',
        { class: 'app' },
        h('aside', { class: 'sidebar', id: 'sidebar' }),
        h('main', { class: 'conversation', id: 'conversation' }),
      ),
    );
  }
  renderSidebar();
  renderConversation();
}

function renderSidebar() {
  const side = document.getElementById('sidebar');
  if (!side) return;
  const st = S.app;
  const me = S.profile;
  const head = h(
    'div',
    { class: 'side-head' },
    avatar(me?.avatarId, 40, me?.name || st.phone?.name, me?.key),
    h('h2', {}, t('chats')),
    h('button', { class: 'icon-btn', title: t('menu'), onclick: (e) => openMainMenu(e.currentTarget) }, icon('more')),
  );
  const banner = st.connected
    ? null
    : h(
        'div',
        { class: 'offline' },
        h('div', { class: 'spinner' }),
        h('div', {}, h('strong', {}, t('waiting_for', { phone: st.phone?.name || t('your_phone') })), h('span', {}, t('offline_hint'))),
      );
  const search = h(
    'label',
    { class: 'search' },
    icon('search'),
    h('input', {
      id: 'search',
      type: 'search',
      placeholder: t('search'),
      value: S.query,
      oninput: (e) => {
        S.query = e.target.value;
        renderChatList();
      },
    }),
  );
  const filters = h(
    'div',
    { class: 'filters' },
    [['all', t('filter_all')], ['unread', t('filter_unread')], ['favorites', t('filter_favorites')], ['groups', t('filter_groups')]].map(([key, label]) =>
      h('button', { class: S.filter === key ? 'on' : '', onclick: () => { S.filter = key; renderSidebar(); } }, label),
    ),
  );
  side.replaceChildren(...[head, banner, search, filters, h('div', { class: 'chat-list', id: 'chat-list' })].filter(Boolean));
  renderChatList();
}

function openMainMenu(anchor) {
  closeFloating();
  const st = S.app;
  const phone = st.phone;
  const menu = h(
    'div',
    { class: 'menu' },
    h(
      'div',
      { class: 'menu-info' },
      h('div', {}, h('b', {}, phone?.name || t('phone')), ` · ${st.connected ? t('connected') : t('not_connected')}`),
      h('div', {}, t('this_computer', { name: st.name })),
    ),
    h('button', { onclick: () => { closeFloating(); document.getElementById('search')?.focus(); } }, t('search_chats')),
    h(
      'button',
      {
        class: 'danger',
        onclick: () => {
          closeFloating();
          dialog({
            title: t('unlink_title'),
            text: t('unlink_text'),
            confirm: t('unlink_confirm'),
            danger: true,
            onConfirm: () => api.unlink(),
          });
        },
      },
      t('unlink'),
    ),
  );
  placeNear(menu, anchor, false);
}

function visibleChats() {
  const q = S.query.trim().toLowerCase();
  return S.chats.filter((c) => {
    if (q && !c.title.toLowerCase().includes(q) && !(c.lastText || '').toLowerCase().includes(q)) return false;
    if (S.filter === 'unread') return c.unread > 0;
    if (S.filter === 'favorites') return c.favorite;
    if (S.filter === 'groups') return c.group;
    return true;
  });
}

function tickIcon(status) {
  switch (status) {
    case STATUS.PENDING:
      return icon('clock', 'tick');
    case STATUS.SENT:
      return icon('check', 'tick');
    case STATUS.DELIVERED:
      return icon('checks', 'tick');
    case STATUS.READ:
      return icon('checks', 'tick read');
    case STATUS.FAILED:
      return icon('error', 'tick failed');
    default:
      return null;
  }
}

function renderChatList() {
  const list = document.getElementById('chat-list');
  if (!list) return;
  const chats = visibleChats();
  if (!chats.length) {
    const text = S.chats.length ? t('no_chats_found') : S.app.connected ? t('no_chats_yet') : t('chats_when_connected');
    list.replaceChildren(h('div', { class: 'empty-list' }, text));
    return;
  }
  list.replaceChildren(
    ...chats.map((c) => {
      const preview = c.typing
        ? h('span', { class: 'typing' }, t('typing'))
        : [c.lastOutgoing && c.lastKind !== KIND.SYSTEM ? tickIcon(c.lastStatus) : null, h('span', {}, c.lastText || '')];
      const av = h('div', { class: 'avatar-wrap' }, avatar(c.avatarId, 49, c.title, c.id, c.group), c.online ? h('span', { class: 'online-dot', title: t('online') }) : null);
      return h(
        'div',
        { class: `chat-row${c.id === S.open ? ' active' : ''}${c.unread > 0 ? ' unread' : ''}`, onclick: () => openChat(c.id) },
        av,
        h(
          'div',
          { class: 'body' },
          h('div', { class: 'line' }, h('span', { class: 'title' }, c.title), h('span', { class: 'time' }, chatTime(c.lastTime))),
          h(
            'div',
            { class: 'line' },
            h('span', { class: 'preview' }, preview),
            c.muted ? icon('muted', 'muted-icon') : null,
            c.pinned ? icon('pin', 'muted-icon') : null,
            c.unread > 0 ? h('span', { class: 'badge' }, c.unread > 99 ? '99+' : String(c.unread)) : null,
          ),
        ),
      );
    }),
  );
}

function welcome() {
  return h(
    'div',
    { class: 'welcome' },
    h(
      'div',
      {},
      h('img', { src: LOGO, alt: '', style: { width: '96px', height: '96px' } }),
      h('h1', {}, t('welcome_title')),
      h('p', {}, t('welcome_text')),
      h('div', { class: 'lock' }, icon('lock'), t('welcome_lock')),
    ),
  );
}

function currentChat() {
  return S.chats.find((c) => c.id === S.open) || null;
}

function renderConversation() {
  const conv = document.getElementById('conversation');
  if (!conv) return;
  const chat = currentChat();
  if (!S.open) {
    conv.replaceChildren(welcome());
    return;
  }
  const status = chat?.typing ? t('typing') : chat?.group ? t('group') : chat?.status || '';
  const head = h(
    'div',
    { class: 'conv-head' },
    avatar(chat?.avatarId, 40, chat?.title, chat?.id, chat?.group),
    h('div', { class: 'who' }, h('div', { class: 'name' }, chat?.title || ''), status ? h('div', { class: `status${chat?.typing ? ' typing' : ''}` }, status) : null),
  );
  const messages = h('div', { class: 'messages', id: 'messages', onscroll: onMessagesScroll, onclick: onMessagesClick });
  const toBottom = h('button', { class: 'to-bottom', id: 'to-bottom', hidden: true, title: t('scroll_down'), onclick: () => scrollToBottom(true) }, icon('down'));
  conv.replaceChildren(head, messages, toBottom, composer());
  renderMessages(true);
  renderComposer();
}

function updateConversationHead() {
  const conv = document.getElementById('conversation');
  const head = conv?.querySelector('.conv-head');
  if (!head) return;
  const chat = currentChat();
  const status = chat?.typing ? t('typing') : chat?.group ? t('group') : chat?.status || '';
  const who = head.querySelector('.who');
  who.replaceChildren(h('div', { class: 'name' }, chat?.title || ''), status ? h('div', { class: `status${chat?.typing ? ' typing' : ''}` }, status) : null);
}

// ------------------------------------------------------------------ Nachrichten

function onMessagesScroll(e) {
  const box = e.currentTarget;
  if (box.scrollTop < 160) loadMore();
  const away = box.scrollHeight - box.scrollTop - box.clientHeight > 300;
  const btn = document.getElementById('to-bottom');
  if (btn) btn.hidden = !away;
}

function onMessagesClick(e) {
  const a = e.target.closest('a[data-url]');
  if (a) {
    e.preventDefault();
    api.openExternal(a.dataset.url);
  }
}

function scrollToBottom(smooth = false) {
  const box = document.getElementById('messages');
  if (box) box.scrollTo({ top: box.scrollHeight, behavior: smooth ? 'smooth' : 'auto' });
}

function textWithLinks(text) {
  const out = [];
  let last = 0;
  for (const link of MeshLinks.findLinks(text)) {
    if (link.start < last) continue;
    out.push(text.slice(last, link.start));
    out.push(h('a', { href: '#', 'data-url': link.url, title: link.url }, text.slice(link.start, link.end)));
    last = link.end;
  }
  out.push(text.slice(last));
  return out;
}

function metaEl(m, onImage = false) {
  const edited = m.edited && !m.deleted ? `${t('edited')} ` : '';
  return h('span', { class: `meta${onImage ? ' on-image' : ''}` }, edited + fmtTime.format(m.time), m.outgoing && !m.deleted ? tickIcon(m.status) : null);
}

function quoteEl(reply) {
  return h('div', { class: 'quote' }, h('div', { class: 'q-name' }, reply.sender || ''), h('div', { class: 'q-text' }, reply.text || ''));
}

function senderEl(m) {
  return h('div', { class: 'sender', style: { color: senderColor(m.senderKey) } }, m.sender);
}

function imageEl(m) {
  const w = m.image?.w || 0;
  const hgt = m.image?.h || 0;
  const ratio = w > 0 && hgt > 0 ? Math.min(1.9, Math.max(0.6, w / hgt)) : 1;
  const img = h('img', { alt: t('photo') });
  const box = h('div', { class: 'image', style: { width: '330px', maxWidth: '100%', aspectRatio: String(ratio) } }, img);
  loadMedia(m.id, { message: m.id })
    .then((url) => {
      img.src = url;
      box.onclick = () => openViewer(url);
    })
    .catch(() => box.replaceChildren(h('div', { class: 'compose-hint', style: { padding: '40px 12px' } }, t('photo_unavailable'))));
  return box;
}

function openViewer(url) {
  const overlay = h('div', { class: 'viewer', onclick: () => overlay.remove() }, h('img', { src: url, alt: '' }));
  document.body.append(overlay);
}

function voiceEl(m) {
  const fill = h('i');
  const dur = h('span', { class: 'dur' }, duration(m.voice?.ms));
  const btn = h('button', { class: 'play', title: t('play') }, icon('play'));
  btn.onclick = async () => {
    try {
      if (S.audio?.id === m.id) {
        const a = S.audio.el;
        if (a.paused) a.play();
        else a.pause();
        return;
      }
      S.audio?.el.pause();
      const url = await loadMedia(m.id, { message: m.id });
      const a = new Audio(url);
      S.audio = { id: m.id, el: a };
      a.ontimeupdate = () => {
        fill.style.width = `${(a.currentTime / (a.duration || 1)) * 100}%`;
        dur.textContent = duration(a.currentTime * 1000);
      };
      a.onplay = () => btn.replaceChildren(icon('pause'));
      a.onpause = () => btn.replaceChildren(icon('play'));
      a.onended = () => {
        fill.style.width = '0';
        dur.textContent = duration(m.voice?.ms);
      };
      a.play();
    } catch (e) {
      toast(t('voice_failed', { error: errorText(e) }));
    }
  };
  return h('div', { class: 'voice' }, btn, h('div', { class: 'bar' }, fill), dur);
}

function fileEl(m) {
  const f = m.file || {};
  const ext = (f.name || '').split('.').pop().slice(0, 4).toUpperCase() || t('file').toUpperCase();
  return h(
    'div',
    { class: 'attachment' },
    h('div', { class: 'file-icon' }, ext),
    h('div', { style: { minWidth: 0 } }, h('div', { class: 'a-name' }, f.name || t('file')), h('div', { class: 'a-sub' }, `${f.size ? bytes(f.size) : ''} · ${t('open_on_phone')}`)),
  );
}

function locationEl(m) {
  const loc = m.location;
  const url = `https://www.openstreetmap.org/?mlat=${loc.lat}&mlon=${loc.lon}#map=16/${loc.lat}/${loc.lon}`;
  return h(
    'div',
    { class: 'location' },
    h('a', { class: 'map', href: '#', 'data-url': url, title: t('open_in_osm') }, icon('place')),
    loc.live ? h('div', { class: 'live' }, t('live_location_until', { time: fmtTime.format(loc.until) })) : h('div', {}, t('location')),
    h('div', { class: 'compose-hint', style: { textAlign: 'left' } }, `${loc.lat.toFixed(5)}, ${loc.lon.toFixed(5)}`),
  );
}

function linkCardEl(m) {
  const link = m.link;
  let host = '';
  try {
    host = new URL(link.url).hostname.replace(/^www\./, '');
  } catch {
    host = link.url;
  }
  const card = h(
    'a',
    { class: 'link-card', href: '#', 'data-url': link.url },
    h('div', { class: 'lc-body' }, link.title ? h('div', { class: 'lc-title' }, link.title) : null, link.description ? h('div', { class: 'lc-desc' }, link.description) : null, h('div', { class: 'lc-host' }, host)),
  );
  if (link.hasImage) {
    loadMedia(`${m.id}#link`, { message: m.id, link: true })
      .then((url) => card.prepend(h('img', { src: url, alt: '' })))
      .catch(() => {});
  }
  return card;
}

function reactionsEl(m) {
  if (!m.reactions?.length) return null;
  const total = m.reactions.reduce((n, r) => n + r.count, 0);
  const top = [...m.reactions].sort((a, b) => b.count - a.count).slice(0, 3);
  const el = h('div', { class: 'reactions', title: t('reactions') }, top.map((r) => r.emoji).join(''), total > 1 ? h('span', { class: 'count' }, String(total)) : null);
  el.onclick = (e) => {
    e.stopPropagation();
    openReactions(m, el);
  };
  return el;
}

function openReactions(m, anchor) {
  closeFloating();
  const mine = m.reactions?.find((r) => r.mine)?.emoji || null;
  const pop = h(
    'div',
    { class: 'popover' },
    QUICK.map((emoji) =>
      h(
        'button',
        {
          class: emoji === mine ? 'mine' : '',
          title: emoji === mine ? t('remove_reaction') : t('react'),
          onclick: () => {
            closeFloating();
            api.rpc('react', { message: m.id, emoji: emoji === mine ? null : emoji }).catch((e) => toast(errorText(e)));
          },
        },
        emoji,
      ),
    ),
  );
  anchor.closest('.msg')?.classList.add('menu-open');
  placeNear(pop, anchor, true);
}

function actionsEl(m) {
  if (m.deleted || m.kind === KIND.CALL) return h('div', { class: 'actions' });
  const react = h('button', { title: t('react') }, icon('emoji'));
  react.onclick = (e) => {
    e.stopPropagation();
    openReactions(m, react);
  };
  const reply = h('button', { title: t('reply') }, icon('reply'));
  reply.onclick = () => {
    S.replyTo = m;
    renderComposer();
    document.getElementById('input')?.focus();
  };
  return h('div', { class: 'actions' }, m.outgoing ? [react, reply] : [reply, react]);
}

function bubbleEl(m, showSender) {
  const bubble = h('div', { class: 'bubble' });
  if (showSender) bubble.append(senderEl(m));
  if (m.forwarded && !m.deleted) bubble.append(h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')));
  if (m.reply && !m.deleted) bubble.append(quoteEl(m.reply));
  const caption = (text) => h('div', { class: 'text' }, textWithLinks(text), h('span', { class: 'meta-space' }));
  if (m.deleted) {
    bubble.append(h('div', { class: 'text deleted' }, m.outgoing ? t('deleted_mine') : t('deleted'), h('span', { class: 'meta-space' })), metaEl(m));
  } else if (m.kind === KIND.IMAGE) {
    bubble.append(imageEl(m));
    if (m.text) bubble.append(caption(m.text), metaEl(m));
    else bubble.append(metaEl(m, true));
  } else if (m.kind === KIND.VOICE) {
    bubble.append(voiceEl(m), metaEl(m));
  } else if (m.kind === KIND.FILE) {
    bubble.append(fileEl(m));
    if (m.text) bubble.append(caption(m.text));
    bubble.append(metaEl(m));
  } else if (m.kind === KIND.LOCATION && m.location) {
    bubble.append(locationEl(m), metaEl(m));
  } else if (m.kind === KIND.CALL) {
    bubble.append(h('div', { class: 'call' }, icon('call'), h('span', {}, m.text || t('voice_call'))), metaEl(m));
  } else {
    if (m.link) bubble.append(linkCardEl(m));
    bubble.append(caption(m.text || ''), metaEl(m));
  }
  const reactions = reactionsEl(m);
  if (reactions) bubble.append(reactions);
  return bubble;
}

function bigEmojiEl(m, count, showSender) {
  const col = h('div', { class: 'emoji-col', style: { position: 'relative' } });
  if (showSender) col.append(senderEl(m));
  col.append(h('div', { class: `big-emoji n${count}` }, m.text.trim()));
  col.append(h('span', { class: 'emoji-meta' }, fmtTime.format(m.time), m.outgoing ? tickIcon(m.status) : null));
  const reactions = reactionsEl(m);
  if (reactions) col.append(reactions);
  return col;
}

function plainText(m) {
  return m.kind === KIND.TEXT && !m.deleted && !m.reply && !m.forwarded && !m.link;
}

function groupable(m) {
  return m && !m.system && m.kind !== KIND.CALL;
}

function messageEls() {
  const chat = currentChat();
  const group = !!chat?.group;
  const directAvatars = new Map(S.chats.filter((c) => !c.group).map((c) => [c.id, c.avatarId]));
  const out = [];
  if (S.hasMore) out.push(h('div', { class: 'load-more' }, S.loadingMore ? t('loading_older') : ''));
  let prev = null;
  for (const m of S.msgs) {
    const newDay = !prev || !sameDay(prev.time, m.time);
    if (newDay) out.push(h('div', { class: 'day' }, h('span', {}, dayHeader(m.time))));
    if (m.system) {
      out.push(h('div', { class: 'system' }, h('span', {}, m.text || '')));
      prev = m;
      continue;
    }
    const first = newDay || !groupable(prev) || !groupable(m) || prev.senderKey !== m.senderKey || prev.outgoing !== m.outgoing;
    const row = h('div', { class: `msg ${m.outgoing ? 'out' : 'in'}${first ? ' first' : ''}${m.reactions?.length ? ' has-reactions' : ''}${m.edited ? ' edited' : ''}`, 'data-id': m.id });
    if (group && !m.outgoing) {
      // Profilbild nur, wenn es einen Einzelchat mit dem Absender gibt (dort kennt das Handy das Bild).
      row.append(h('div', { class: 'gutter' }, first ? avatar(directAvatars.get(m.senderKey), 28, m.sender, m.senderKey) : null));
    }
    const count = plainText(m) ? emojiCount(m.text) : 0;
    const content = count ? bigEmojiEl(m, count, group && first && !m.outgoing) : bubbleEl(m, group && first && !m.outgoing);
    const actions = actionsEl(m);
    if (m.outgoing) row.append(actions, content);
    else row.append(content, actions);
    out.push(row);
    prev = m;
  }
  return out;
}

function renderMessages(toBottom = false) {
  const box = document.getElementById('messages');
  if (!box) return;
  const nearBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 120;
  const fromBottom = box.scrollHeight - box.scrollTop;
  box.replaceChildren(...messageEls());
  if (toBottom || nearBottom) box.scrollTop = box.scrollHeight;
  else box.scrollTop = box.scrollHeight - fromBottom;
}

/** Neue Seite vom Handy (die neuesten n) in die geladene Liste einsortieren. */
function mergeLatest(list) {
  if (!list.length) {
    S.msgs = [];
    return;
  }
  const from = list[0].time;
  const ids = new Set(list.map((m) => m.id));
  S.msgs = [...S.msgs.filter((m) => m.time < from && !ids.has(m.id)), ...list];
}

async function openChat(id) {
  if (!id) return;
  closeFloating();
  if (S.open !== id) {
    const input = document.getElementById('input');
    if (S.open && input) S.drafts.set(S.open, input.value);
    S.open = id;
    S.msgs = [];
    S.hasMore = false;
    S.replyTo = null;
    renderChatList();
    renderConversation();
  }
  if (!S.app.connected) return;
  try {
    const r = await api.rpc('open', { chat: id, limit: PAGE });
    if (S.open !== id) return;
    S.msgs = r.messages;
    S.hasMore = r.messages.length >= PAGE;
    renderMessages(true);
  } catch (e) {
    toast(errorText(e));
  }
}

function closeChat() {
  if (!S.open) return;
  const input = document.getElementById('input');
  if (input) S.drafts.set(S.open, input.value);
  S.open = null;
  S.msgs = [];
  if (S.app.connected) api.rpc('close').catch(() => {});
  renderChatList();
  renderConversation();
}

async function loadMore() {
  if (S.loadingMore || !S.hasMore || !S.open || !S.msgs.length || !S.app.connected) return;
  S.loadingMore = true;
  const chat = S.open;
  try {
    const r = await api.rpc('more', { chat, before: S.msgs[0].time, limit: PAGE });
    if (S.open !== chat) return;
    const ids = new Set(S.msgs.map((m) => m.id));
    S.msgs = [...r.messages.filter((m) => !ids.has(m.id)), ...S.msgs];
    S.hasMore = r.messages.length >= PAGE;
  } catch (e) {
    toast(errorText(e));
  } finally {
    S.loadingMore = false;
    renderMessages();
  }
}

function markRead() {
  const chat = currentChat();
  if (!chat || !S.app.connected || !S.focused || chat.unread === 0) return;
  api.rpc('read', { chat: chat.id }).catch(() => {});
}

// ------------------------------------------------------------------ Eingabe

function composer() {
  return h('div', { class: 'composer', id: 'composer' });
}

function renderComposer() {
  const box = document.getElementById('composer');
  if (!box) return;
  const connected = S.app.connected;
  const input = h('textarea', {
    id: 'input',
    rows: 1,
    placeholder: connected ? t('message_placeholder') : t('composer_waiting'),
    disabled: !connected,
    oninput: (e) => autosize(e.target),
    onkeydown: (e) => {
      if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
        e.preventDefault();
        send();
      }
    },
  });
  input.value = S.drafts.get(S.open) || '';
  const emojiBtn = h('button', { class: 'icon-btn', title: t('emoji'), disabled: !connected }, icon('emoji'));
  emojiBtn.onclick = (e) => {
    e.stopPropagation();
    toggleEmojiPanel(input);
  };
  const reply = S.replyTo
    ? h(
        'div',
        { class: 'reply-bar' },
        quoteEl({ sender: S.replyTo.outgoing ? t('you') : S.replyTo.sender, text: replyText(S.replyTo) }),
        h('button', { class: 'icon-btn', title: t('cancel_reply'), onclick: () => { S.replyTo = null; renderComposer(); } }, icon('close')),
      )
    : null;
  const row = h(
    'div',
    { class: 'compose-row' },
    h('div', { class: 'compose-box' }, emojiBtn, input),
    h('button', { class: 'send', title: t('send'), disabled: !connected, onclick: () => send() }, icon('send')),
  );
  box.replaceChildren(...[reply, row].filter(Boolean));
  requestAnimationFrame(() => autosize(input));
}

function replyText(m) {
  if (m.kind === KIND.IMAGE) return `📷 ${m.text || t('photo')}`;
  if (m.kind === KIND.VOICE) return `🎤 ${t('voice_message', { duration: duration(m.voice?.ms) })}`;
  if (m.kind === KIND.LOCATION) return `📍 ${t('location')}`;
  if (m.kind === KIND.FILE) return `📎 ${m.file?.name || t('file')}`;
  return m.text || '';
}

function autosize(el) {
  el.style.height = 'auto';
  el.style.height = `${Math.min(140, el.scrollHeight)}px`;
}

function toggleEmojiPanel(input) {
  const existing = document.querySelector('.emoji-panel');
  closeFloating();
  if (existing) return;
  const panel = h(
    'div',
    { class: 'emoji-panel', onclick: (e) => e.stopPropagation() },
    EMOJIS.map((emoji) =>
      h(
        'button',
        {
          onclick: () => {
            const start = input.selectionStart ?? input.value.length;
            const end = input.selectionEnd ?? input.value.length;
            input.value = input.value.slice(0, start) + emoji + input.value.slice(end);
            input.selectionStart = input.selectionEnd = start + emoji.length;
            input.focus();
            autosize(input);
          },
        },
        emoji,
      ),
    ),
  );
  document.getElementById('conversation')?.append(panel);
}

async function send() {
  const input = document.getElementById('input');
  if (!input || !S.open) return;
  const text = input.value.trim();
  if (!text) return;
  const chat = S.open;
  const replyTo = S.replyTo?.id || null;
  input.value = '';
  S.drafts.delete(chat);
  S.replyTo = null;
  closeFloating();
  // Sofort anzeigen; die echte Nachricht kommt gleich mit dem nächsten Ereignis vom Handy.
  S.msgs = [...S.msgs, { id: `pending-${Date.now()}`, outgoing: true, sender: t('you'), senderKey: '', kind: KIND.TEXT, text, time: Date.now(), status: STATUS.PENDING, reactions: [] }];
  renderComposer();
  renderMessages(true);
  try {
    await api.rpc('send', { chat, text, replyTo });
  } catch (e) {
    toast(t('send_failed', { error: errorText(e) }));
    S.msgs = S.msgs.filter((m) => !(m.id.startsWith('pending-') && m.text === text));
    if (S.open === chat) {
      document.getElementById('input').value = text;
      renderMessages();
    }
  }
}

// ------------------------------------------------------------------ Daten vom Handy

function onChats(chats) {
  const before = S.unreadSeen;
  S.unreadSeen = new Map(chats.map((c) => [c.id, c.unread]));
  if (before) {
    for (const c of chats) {
      const prev = before.get(c.id) ?? 0;
      const visible = S.open === c.id && S.focused;
      if (c.unread > prev && !c.muted && !visible) api.notify({ title: c.title, body: c.lastText || t('new_message'), chat: c.id });
    }
  }
  api.badge(chats.filter((c) => !c.muted).reduce((n, c) => n + c.unread, 0));
  S.chats = chats;
  renderChatList();
  updateConversationHead();
  if (S.open && S.focused && currentChat()?.unread > 0) markRead();
}

async function loadAll() {
  try {
    const [profile, chats] = await Promise.all([api.rpc('profile'), api.rpc('chats')]);
    S.profile = profile;
    onChats(chats.chats);
    renderSidebar();
    if (S.open) openChat(S.open);
    else renderComposer();
  } catch (e) {
    toast(t('load_failed', { error: errorText(e) }));
  }
}

function onEvent(m) {
  if (m.e === 'chats') onChats(m.chats);
  else if (m.e === 'messages' && m.chat === S.open) {
    mergeLatest(m.messages);
    renderMessages();
    markRead();
  } else if (m.e === 'profile') {
    S.profile = m;
    renderSidebar();
  }
}

function onState(st) {
  const wasConnected = S.app?.connected;
  const wasPaired = S.app?.paired;
  S.app = st;
  if (!st.paired) {
    S.profile = null;
    S.chats = [];
    S.open = null;
    S.msgs = [];
    S.unreadSeen = null;
    renderPairing();
    return;
  }
  if (S.layout !== 'main' || wasConnected !== st.connected || !wasPaired) renderMain();
  renderComposer();
  if (st.connected && !wasConnected) loadAll();
}

document.addEventListener('click', (e) => {
  if (!e.target.closest('.popover, .menu, .emoji-panel')) closeFloating();
});

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') {
    if (document.querySelector('.viewer, .overlay')) {
      document.querySelectorAll('.viewer, .overlay').forEach((el) => el.remove());
    } else if (document.querySelector('.popover, .menu, .emoji-panel')) {
      closeFloating();
    } else if (S.replyTo) {
      S.replyTo = null;
      renderComposer();
    } else {
      closeChat();
    }
  } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
    e.preventDefault();
    document.getElementById('search')?.focus();
  }
});

darkMode.addEventListener('change', () => {
  if (S.layout === 'main') renderMain();
});

setInterval(() => {
  // Zeitangaben („Heute“, „Gestern“) und den QR-Code-Countdown aktuell halten.
  if (S.layout === 'pair') renderPairing();
  else renderChatList();
}, 60000);

(async () => {
  api.onState(onState);
  api.onEvent(onEvent);
  api.onOpenChat((id) => openChat(id));
  api.onFocus((focused) => {
    S.focused = focused;
    if (focused) markRead();
  });
  onState(await api.state());
})();
