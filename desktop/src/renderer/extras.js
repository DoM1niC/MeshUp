'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, renderSidebar, jumpTo, chatTime, fmtTime, panelHead, overlayRoot, fmtFull, duration */

/*
 * Chat-Extras am Computer: markierte Nachrichten (Stern), angepinnte Nachrichten und „Einmal
 * ansehen“ (nur als Platzhalter). Was erlaubt ist, rechnet das Handy aus (canStar, canPin); hier
 * wird nur angezeigt und weitergegeben.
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

// ------------------------------------------------------------------ Einmal ansehen

/**
 * „Einmal ansehen“: Der Computer bekommt das Medium nie (das Handy liefert es auch nicht aus) –
 * die Blase zeigt nur die Eins, die Art und den Zustand, geöffnet wird auf dem Handy.
 */
function viewOnceEl(m) {
  const vo = m.viewOnce;
  const label = vo.kind === 'voice' ? t('vo_voice') : vo.kind === 'video' ? t('vo_video') : t('vo_photo');
  const sub = vo.opened ? t('vo_opened') : m.outgoing ? t('view_once') : t('vo_open_on_phone');
  const fresh = !m.outgoing && !vo.opened;
  return h(
    'div',
    { class: `view-once${vo.opened ? ' opened' : ''}${fresh ? ' fresh' : ''}`, title: fresh ? t('vo_open_on_phone') : t('view_once') },
    h('span', { class: 'vo-icon' }, '1'),
    h('div', { class: 'vo-main' }, h('div', { class: 'vo-label' }, vo.kind === 'voice' && vo.ms ? `${label} · ${duration(vo.ms)}` : label), h('div', { class: 'vo-sub' }, sub)),
    h('span', { class: 'meta-space' }),
  );
}

// ------------------------------------------------------------------ Angepinnte Nachrichten

/** Dauern wie in der App: 24 Stunden, 7 Tage (vorgewählt), 30 Tage. */
const PIN_DURATIONS = [
  { ms: 24 * 3600000, key: 'pin_24h' },
  { ms: 7 * 24 * 3600000, key: 'pin_7d' },
  { ms: 30 * 24 * 3600000, key: 'pin_30d' },
];

/** Stand aus „open“ bzw. dem Ereignis „messages“ übernehmen. */
function applyChatExtras(r) {
  S.pins = Array.isArray(r.pins) ? r.pins : [];
  S.canPin = !!r.canPin;
  if (!S.pins.length) S.pinIndex = 0;
  renderPinBar();
}

/**
 * Leiste oben im Chat wie in der App: ein Strich je Pin, Absender und Vorschau; ein Klick springt zur
 * Nachricht und zeigt danach die nächste. Lösen nur, wenn man darf.
 */
function renderPinBar() {
  const bar = document.getElementById('pin-bar');
  if (!bar) return;
  const pins = S.pins || [];
  if (!pins.length) {
    bar.replaceChildren();
    bar.hidden = true;
    return;
  }
  const index = Math.min(S.pinIndex || 0, pins.length - 1);
  const p = pins[index];
  const label = pins.length > 1 ? t('pinned_n_of', { n: index + 1, total: pins.length }) : t('pinned_message');
  const segments = h('div', { class: 'pin-segments' }, pins.map((_, i) => h('i', { class: i === index ? 'on' : '' })));
  const open = () => {
    jumpTo(S.open, p.id);
    if (pins.length > 1) {
      S.pinIndex = (index + 1) % pins.length;
      renderPinBar();
    }
  };
  const unpin = S.canPin
    ? h('button', { class: 'icon-btn small', title: t('unpin'), onclick: (e) => { e.stopPropagation(); setPinned({ id: p.id }, false); } }, icon('close'))
    : null;
  bar.hidden = false;
  bar.replaceChildren(
    h(
      'div',
      { class: 'pin-bar-inner', title: `${t('jump_to_message')} · ${t('pinned_until', { time: fmtFull.format(p.until) })}`, onclick: open },
      segments,
      h('span', { class: 'pin-icon' }, icon('pin')),
      h('div', { class: 'pin-main' }, h('div', { class: 'pin-label' }, label), h('div', { class: 'pin-text' }, `${p.sender}: ${p.text || ''}`)),
      unpin,
    ),
  );
}

/** Anpinnen (mit Dauer-Auswahl wie in der App) bzw. lösen. */
function setPinned(m, pin) {
  if (!pin) {
    api.rpc('unpin', { message: m.id }).catch((e) => toast(errorText(e)));
    return;
  }
  let choice = PIN_DURATIONS[1].ms;
  const options = PIN_DURATIONS.map((d) =>
    h(
      'label',
      { class: 'radio-row' },
      h('input', { type: 'radio', name: 'pin-duration', checked: d.ms === choice, onchange: () => { choice = d.ms; } }),
      h('span', {}, t(d.key)),
    ),
  );
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('pin_how_long')),
      h('p', {}, t('pin_how_long_text')),
      h('div', { class: 'radio-list' }, options),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h(
          'button',
          {
            onclick: () => {
              overlay.remove();
              S.pinIndex = 0;
              api.rpc('pin', { message: m.id, duration: choice }).catch((e) => toast(errorText(e)));
            },
          },
          t('pin'),
        ),
      ),
    ),
  );
  overlayRoot().append(overlay);
}
