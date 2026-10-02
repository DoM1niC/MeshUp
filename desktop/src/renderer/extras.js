'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, renderSidebar, jumpTo, chatTime, fmtTime, panelHead */

/*
 * Chat-Extras am Computer: markierte Nachrichten (Stern). Was erlaubt ist, rechnet das Handy aus
 * (canStar); hier wird nur angezeigt und weitergegeben.
 */

// ------------------------------------------------------------------ Markierte Nachrichten

function setStarred(m, starred) {
  api.rpc('star', { messages: [m.id], starred }).catch((e) => toast(errorText(e)));
}

/** Alle markierten Nachrichten in der Seitenleiste (Hauptmenü). */
async function showStarred() {
  closeFloating();
  S.sideMode = 'starred';
  S.starred = null;
  renderSidebar();
  await refreshStarred();
}

async function refreshStarred() {
  try {
    const list = (await api.rpc('starred', {})).messages;
    if (S.sideMode !== 'starred') return;
    S.starred = list;
  } catch (e) {
    toast(errorText(e));
    S.starred = S.starred || [];
  }
  if (S.sideMode === 'starred') renderSidebar();
}

function starredSidebar() {
  return [
    h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), onclick: () => { S.sideMode = 'chats'; renderSidebar(); } }, icon('back')), h('h2', {}, t('starred_messages'))),
    h('div', { class: 'chat-list starred-list' }, starredRows(S.starred, true)),
  ];
}

/** Markierte Nachrichten des offenen Chats in der Leiste rechts. */
async function renderStarredPanel(panel) {
  const chat = S.open;
  const fill = (children) => panel.replaceChildren(panelHead(t('starred_messages')), h('div', { class: 'panel-body starred-list' }, children));
  if (!panel.querySelector('.starred-list')) fill(starredRows(null, false));
  try {
    const r = await api.rpc('starred', { chat });
    if (S.open !== chat || S.panel !== 'starred') return;
    fill(starredRows(r.messages, false));
  } catch (e) {
    fill([h('div', { class: 'empty-list' }, errorText(e))]);
  }
}

/** „Anna ▸ Freunde“ bzw. „Du ▸ Ben“ – wer und wo (nur in der Liste über alle Chats). */
function starredRoute(m) {
  if (m.group) return t('starred_route', { sender: m.sender, chat: m.chatTitle });
  return m.outgoing ? t('starred_route', { sender: t('you'), chat: m.chatTitle }) : t('starred_route', { sender: m.sender, chat: t('you') });
}

function starredRows(list, withChat) {
  if (!list) return [h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))];
  if (!list.length) {
    return [h('div', { class: 'starred-empty' }, h('span', { class: 'starred-badge' }, icon('star')), h('b', {}, t('no_starred')), h('span', {}, t('no_starred_hint')))];
  }
  return list.map((m) =>
    h(
      'button',
      { class: `starred-row ${m.outgoing ? 'out' : 'in'}`, title: t('jump_to_message'), onclick: () => jumpTo(m.chat, m.id) },
      h('div', { class: 'starred-head' }, h('span', { class: 'starred-who' }, withChat ? starredRoute(m) : m.sender), h('span', { class: 'starred-time' }, chatTime(m.time))),
      h('div', { class: 'starred-bubble' }, h('span', { class: 'starred-text' }, m.text || ''), h('span', { class: 'starred-meta' }, icon('star'), fmtTime.format(m.time))),
    ),
  );
}
