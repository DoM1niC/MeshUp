'use strict';
/* global api, S, h, t, icon, toast, errorText, currentChat, openChat, openCommunity, canUse, lazyImage, loadMedia, metaSpace, MeshI18n, MeshNetInvite */

/*
 * WhatsApp-Erweiterungen aus Bridge-Link 1.28 am Computer (Funktionsstufe 52 des Handys, DesktopNetInvites.kt) – wie in der App
 * (ui.chat.NetInviteContent, ViewOnceElsewhereContent):
 *
 *  - Einladung in eine Gruppe bzw. Community (groupinvite.v1): Nachrichten mit netInvite {name, parent, caption, expiresAt,
 *    expired, joinable, image} als Karte – Bild der Gruppe („media“ {message, thumb}) bzw. Platzhalter, Name, „Einladung zur
 *    WhatsApp-Gruppe“, Text, „Gültig bis …“ bzw. „Abgelaufen“ und „Beitreten“ („joinInvite“ {message} → {chat} bzw. {pending}).
 *    Danach öffnet der Computer den Chat der Gruppe. Abgelaufen bzw. eigene Einladung: Knopf gesperrt.
 *  - Einladungslink des Netzes in einer eingehenden Textnachricht (netCaps.inviteLinks, etwa „https://chat.whatsapp.com/…“):
 *    darunter „Gruppe beitreten“ („joinInvite“ {chat, link}).
 *  - Einmal-Ansicht nur am Handy (viewonceunavailable.v1): viewOnceElsewhere – Zeile im Stil der Einmal-Ansicht (extras.js
 *    viewOnceEl), „Nur am Handy in WhatsApp zu öffnen“ bzw. bei eigenen „Von einem anderen Gerät gesendet“.
 *  - Kommentare in Ankündigungsgruppen (threadreplies.v1): communities.js writeNotice mit inThread – im Thread die Eingabe.
 *
 * Ältere Handys schicken nichts davon (phonecompat.js, netInvites). Die Regeln sind reine Logik (window.MeshNetInvite, unter Node
 * getestet: test/netinvite.test.js), die Oberfläche steht darunter.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNetInvite = api;
})(globalThis, () => {
  /** Längster Code eines Einladungslinks (wie NetGroupInvites.MAX_ID in der App). */
  const MAX_CODE = 200;
  const TRAILING = /[.,;:!?)»“"']+$/;
  const CODE = /^[\p{L}\p{N}_-]+$/u;

  /**
   * Der erste Einladungslink mit einem der Anfänge [prefixes] (netCaps.inviteLinks) in [text] – bis zum nächsten Leerraum, ohne
   * Satzzeichen am Ende; null = keiner. Wie NetGroupInvites.inviteLinkIn in der App.
   */
  function linkIn(text, prefixes) {
    if (typeof text !== 'string' || !text || !Array.isArray(prefixes) || !prefixes.length) return null;
    for (const word of text.split(/\s+/)) {
      for (const p of prefixes) {
        if (typeof p !== 'string' || !p.startsWith('https://')) continue;
        const i = word.indexOf(p);
        if (i < 0) continue;
        const link = word.slice(i).replace(TRAILING, '');
        const code = link.slice(p.length);
        if (code && code.length <= MAX_CODE && CODE.test(code)) return link;
      }
    }
    return null;
  }

  /** Text-Schlüssel und Werte der Karte: {kind, until, button, joinable}. */
  function card(inv, outgoing) {
    const i = inv && typeof inv === 'object' ? inv : {};
    const expired = i.expired === true;
    const joinable = i.joinable === true && !outgoing && !expired;
    return {
      kind: i.parent === true ? 'net_invite_community' : 'net_invite_group',
      until: Number.isFinite(i.expiresAt) && i.expiresAt > 0 ? i.expiresAt : null,
      expired,
      joinable,
      button: outgoing ? 'net_invite_own' : expired ? 'net_invite_expired_button' : 'net_invite_join',
    };
  }

  /** Antwort auf „joinInvite“: {open: Chat-ID} bzw. {pending: true}; null = unbrauchbar. */
  function result(r) {
    if (r && typeof r.chat === 'string' && r.chat) return { open: r.chat };
    if (r && r.pending === true) return { pending: true };
    return null;
  }

  return Object.freeze({ linkIn, card, result });
});

/** Datum „Gültig bis …“ wie in der App: Tag und Uhrzeit (erst beim ersten Gebrauch – die Sprache steht dann fest). */
let netInviteDate = null;
function netInviteDateText(ms) {
  netInviteDate ??= new Intl.DateTimeFormat(MeshI18n?.locale || undefined, { dateStyle: 'medium', timeStyle: 'short' });
  return netInviteDate.format(new Date(ms));
}

/**
 * Ergebnis von „joinInvite“: den Chat öffnen (bei einer Community [community] ihre Seite) bzw. „Beitrittsanfrage gestellt“; Fehler
 * mit dem Text der Bridge.
 */
async function joinNetInvite(params, button, community = false) {
  if (button) {
    button.disabled = true;
    button.textContent = t('net_invite_joining');
  }
  try {
    const r = MeshNetInvite.result(await api.rpc('joinInvite', params));
    if (r?.open && community && typeof openCommunity === 'function') openCommunity(r.open);
    else if (r?.open) await openChat(r.open);
    else toast(t('net_invite_pending'));
    return true;
  } catch (err) {
    toast(t('net_invite_failed', { error: errorText(err) }));
    return false;
  }
}

/** Karte einer Einladung in eine Gruppe (Stufe 52). */
function netInviteEl(m) {
  const inv = m.netInvite;
  const c = MeshNetInvite.card(inv, m.outgoing);
  const chat = currentChat();
  const network = chat?.netLabel || chat?.network || t('net_invite_network');
  const picture = h('span', { class: 'net-invite-picture' }, icon('group'));
  if (inv.image) {
    const img = h('img', { alt: '', draggable: 'false' });
    const key = `${m.id}#invite`;
    lazyImage(img, key, () => loadMedia(key, { message: m.id, thumb: true }, { urgent: false }), (url) => {
      img.src = url;
      picture.replaceChildren(img);
    });
  }
  const label = t(c.kind, { network });
  const button = h('button', { class: 'net-invite-join', type: 'button' }, t(c.button));
  const ready = () => {
    button.textContent = t(c.button);
    button.disabled = !c.joinable || !canUse('netInvites');
  };
  button.onclick = async (e) => {
    e.stopPropagation();
    if (button.disabled) return;
    await joinNetInvite({ message: m.id }, button, inv.parent === true);
    ready();
  };
  ready();
  return h(
    'div',
    { class: `card net-invite-card${c.expired ? ' expired' : ''}`, 'data-invite': m.id },
    h(
      'div',
      { class: 'card-head' },
      picture,
      h('div', { class: 'card-body' }, h('span', { class: 'card-title' }, inv.name || t('net_invite_unnamed')), h('span', { class: 'card-sub' }, label)),
    ),
    inv.caption ? h('div', { class: 'net-invite-caption' }, inv.caption) : null,
    c.until ? h('div', { class: 'net-invite-until' }, icon('schedule'), c.expired ? t('net_invite_expired') : t('net_invite_until', { date: netInviteDateText(c.until) })) : null,
    h('div', { class: 'card-actions' }, button),
  );
}

/** „Gruppe beitreten“ unter einer Textnachricht mit Einladungslink (Stufe 52, netCaps.inviteLinks). */
function inviteLinkEl(m, link) {
  const button = h('button', { class: 'net-invite-link', type: 'button', title: link }, icon('group'), h('span', {}, t('net_invite_link_join')));
  button.onclick = async (e) => {
    e.stopPropagation();
    if (button.disabled) return;
    button.disabled = true;
    await joinNetInvite({ chat: S.open, link }, null);
    button.disabled = false;
  };
  return h('div', { class: 'card-actions net-invite-link-row' }, button);
}

/** Einmal-Ansicht, die nur am Handy aufgeht (Stufe 52) – wie viewOnceEl (extras.js), gestricheltes Symbol, nichts zu öffnen. */
function viewOnceElsewhereEl(m) {
  const chat = currentChat();
  const network = chat?.netLabel || chat?.network || t('net_invite_network');
  const sub = m.outgoing ? t('net_vo_elsewhere_sub_own') : t('net_vo_elsewhere_sub', { network });
  return h(
    'div',
    { class: 'view-once opened elsewhere', title: sub },
    h('span', { class: 'vo-icon' }, '1'),
    h('div', { class: 'vo-main' }, h('div', { class: 'vo-label' }, t('net_vo_elsewhere_title')), h('div', { class: 'vo-sub' }, sub)),
    metaSpace(),
  );
}
