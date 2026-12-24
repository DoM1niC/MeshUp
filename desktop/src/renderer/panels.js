'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, dialog, avatar, currentChat, openChat, renderSidebar, MeshMotion,
   renderMessages, renderMain, fmtTime, chatTime, overlayRoot, loadAvatar, pickAndSend, KIND, b64ToBlob, loadMedia, scrollToMessage, duration,
   renderStarredPanel, renderScheduledPanel, pauseVideos, renderMessageInfoPanel, infoTitle, MeshTextFormat, attachEmojiSuggest,
   MeshStoryMedia, MeshEmoticons, fromFileList, MeshMemberSearch, canUse, storyTargetsDialog, mediaBytes, stamp, startCall, callsAvailable, callBusy,
   sendContactRequest, openThread, closeThread, threadsMenuEntry, renderThreadsPanel, findInThreads, msgById, MeshThreads, leaveThread,
   renderChatList, convAvatar, refreshRail, lockTitle, setChildren, storyPrivacyDialog, storyPrivacyLabel, loadStoryPrivacy */

/*
 * Alles rund um die Chats: Menü im Chatkopf, Info-Leiste rechts (Kontakt, Gruppe mit Mitgliedern
 * bzw. Broadcast-Liste mit Empfängern), Suche im Chat und über alle Chats, neuer Chat, neue Gruppe,
 * neuer Broadcast und der Status.
 */

const TIMERS = [0, 24 * 3600000, 7 * 24 * 3600000, 90 * 24 * 3600000];
/** Höchstens so viele Empfänger je Broadcast-Liste (wie in der App). */
const BROADCAST_MAX = 256;
const STORY_BACKGROUNDS = ['#0078D4', '#7B47B8', '#1F7A72', '#B23A6B', '#E65100', '#2E7D4F', '#37474F', '#C2185B', '#5C6BC0', '#8D6E63'];
const STORY_SHOW_MS = 6000;
/** So lange darf das Bild eines Foto-Status auf sich warten lassen, bevor ein Hinweis erscheint. */
const STORY_SLOW_MS = 6000;
/** So lange nach „Erneut versuchen“ gilt ein Klick auf den Status nicht (Doppelklick). */
const STORY_RETRY_QUIET_MS = 600;
const STORY_KIND = { IMAGE: 0, VIDEO: 1, TEXT: 2 };
/** Breite eines Handys (dp), auf die sich Schrift und Rand des Textstatus beziehen – der Rahmen hier rechnet um. */
const STORY_PHONE_WIDTH = 400;

function timerLabel(ms) {
  if (!ms) return t('off');
  if (ms === TIMERS[1]) return t('timer_24h');
  if (ms === TIMERS[2]) return t('timer_7d');
  return t('timer_90d');
}

/** Kurz-ID in Vierergruppen wie in der App: „B140 A32E 852A F634“. */
function shortIdText(id) {
  return String(id || '').toUpperCase().replace(/(.{4})(?=.)/g, '$1 ');
}

// ------------------------------------------------------------------ Menü im Chatkopf

function openChatMenu(anchor) {
  if (toggledShut('.menu.chat-menu')) return;
  const c = currentChat();
  if (!c) return;
  // Mit Symbolen und Trennern wie WhatsApp Web (Symbole „clear“, „exit“ … aus chatmenu.js).
  addChatMenuIcons();
  const item = (label, iconName, fn, danger = false) => h('button', { class: danger ? 'danger' : '', onclick: () => { closeFloating(); fn(); } }, icon(iconName), h('span', {}, label));
  const sep = () => h('div', { class: 'menu-sep' });
  const set = (params) => api.rpc('chatSet', { chat: c.id, ...params }).catch((e) => toast(errorText(e)));
  if (c.broadcast) {
    // Broadcast-Liste: Es kommt nichts herein, und es gilt die Nachrichtendauer der Einzelchats.
    const broadcastItems = [
      item(t('broadcast_info'), 'info', () => openPanel('info')),
      item(t('search_in_chat'), 'search', () => openPanel('search')),
      sep(),
      item(c.pinned ? t('cm_unpin') : t('cm_pin'), 'pin', () => set({ pinned: !c.pinned })),
      item(c.favorite ? t('remove_favorite') : t('add_favorite'), c.favorite ? 'star' : 'starOutline', () => set({ favorite: !c.favorite })),
      sep(),
      item(t('clear_chat'), 'clear', () => dialog({ title: t('clear_chat_title'), text: t('clear_chat_text'), confirm: t('clear_chat'), danger: true, onConfirm: () => api.rpc('clearChat', { chat: c.id }).catch((e) => toast(errorText(e))) }), true),
      item(t('delete_broadcast'), 'delete', () => deleteBroadcastDialog(c), true),
    ];
    placeNear(h('div', { class: 'menu with-icons chat-menu' }, broadcastItems), anchor, false);
    return;
  }
  const items = [
    item(c.group ? t('group_info') : t('contact_info'), 'info', () => openPanel('info')),
    item(t('search_in_chat'), 'search', () => openPanel('search')),
    canUse('gallery') ? item(t('media_links_docs'), 'gallery', () => openGallery('media')) : null,
    // Threads (Stufe 36, threadview.js) mit der Zahl ungelesener Antworten.
    threadsMenuEntry(c),
    sep(),
    item(c.muted ? t('cm_unmute') : t('cm_mute'), c.muted ? 'bell' : 'muted', () => set({ muted: !c.muted })),
    item(c.pinned ? t('cm_unpin') : t('cm_pin'), 'pin', () => set({ pinned: !c.pinned })),
    item(c.favorite ? t('remove_favorite') : t('add_favorite'), c.favorite ? 'star' : 'starOutline', () => set({ favorite: !c.favorite })),
  ];
  if (!c.group || (c.active && c.admin)) items.push(item(t('disappearing'), 'timer', () => timerDialog(c)));
  items.push(sep());
  items.push(item(t('clear_chat'), 'clear', () => dialog({ title: t('clear_chat_title'), text: t('clear_chat_text'), confirm: t('clear_chat'), danger: true, onConfirm: () => api.rpc('clearChat', { chat: c.id }).catch((e) => toast(errorText(e))) }), true));
  // Netz-Chats: Verlassen kann die App dort nicht; blockieren nur Netz-Einzelchats, wo die Bridge es kann (Stufe 42, netblock.js).
  const netBlock = MeshNetBlock.options(c);
  if (!c.group && c.peerKey && !c.network) {
    items.push(item(c.blocked ? t('unblock') : t('block'), 'block', () => blockDialog(c), !c.blocked));
  } else if (c.network && !c.group && MeshNetBlock.action(netBlock) && canUse('netBlock')) {
    items.push(item(netBlock.blocked ? t('unblock') : t('block'), 'block', () => netBlockDialog(c), !netBlock.blocked));
  } else if (c.group && c.active && !c.network) {
    items.push(item(t('leave_group'), 'exit', () => dialog({ title: t('leave_group_title', { name: c.title }), text: t('leave_group_text'), confirm: t('leave_group'), danger: true, onConfirm: () => api.rpc('group', { chat: c.id, action: 'leave' }).catch((e) => toast(errorText(e))) }), true));
  }
  items.push(
    item(t('delete_chat'), 'delete', () => dialog({ title: t('delete_chat_title'), text: t('delete_chat_text'), confirm: t('delete_chat'), danger: true, onConfirm: () => api.rpc('deleteChat', { chat: c.id }).then(() => closeChatAfterDelete(c.id)).catch((e) => toast(errorText(e))) }), true),
  );
  placeNear(h('div', { class: 'menu with-icons chat-menu' }, items.filter(Boolean)), anchor, false);
}

function closeChatAfterDelete(id) {
  if (S.open !== id) return;
  leaveThread({ notify: false });
  S.open = null;
  S.msgs = [];
  S.panel = null;
  renderMain();
}

/** Blockieren bzw. nicht mehr blockieren – mit Rückfrage; onDone nach Erfolg (Menü der Chatliste: Zeile nachziehen). */
function blockDialog(c, onDone = null) {
  dialog({
    title: c.blocked ? t('unblock_title', { name: c.title }) : t('block_title', { name: c.title }),
    text: c.blocked ? t('unblock_text') : t('block_text'),
    confirm: c.blocked ? t('unblock') : t('block'),
    danger: !c.blocked,
    onConfirm: () => api.rpc('block', { key: c.peerKey, blocked: !c.blocked }).then(() => onDone?.(), (e) => toast(errorText(e))),
  });
}

function timerDialog(c) {
  let value = c.disappearing || 0;
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('disappearing')),
      h('p', {}, t('disappearing_text')),
      h('div', { class: 'radio-list' }, TIMERS.map((ms) => h('label', { class: 'radio-row' }, h('input', { type: 'radio', name: 'timer', checked: ms === value, onchange: () => { value = ms; } }), h('span', {}, timerLabel(ms))))),
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: () => { overlay.remove(); api.rpc('chatSet', { chat: c.id, disappearing: value }).catch((e) => toast(errorText(e))); } }, t('ok'))),
    ),
  );
  overlayRoot().append(overlay);
}

// ------------------------------------------------------------------ Leiste rechts

function openPanel(kind) {
  S.panel = kind;
  S.chatSearch = { query: '', hits: [] };
  renderPanel();
  if (kind === 'search') setTimeout(() => document.getElementById('chat-search')?.focus(), 0);
}

function closePanel() {
  S.panel = null;
  renderPanel();
}

/** Liegt die Leiste rechts über dem Gespräch (schmales Fenster), schließen – sonst sähe man das Ziel des Sprungs nicht. */
function uncoverConversation() {
  const panel = document.getElementById('panel')?.getBoundingClientRect();
  const conversation = document.querySelector('.conversation')?.getBoundingClientRect();
  if (panel?.width && conversation?.width && panel.left < conversation.right - 2) closePanel();
}

/**
 * Info bzw. Suche neben dem Gespräch (wie WhatsApp am Computer). Die Leiste gleitet von rechts herein und beim Schließen
 * wieder hinaus (motion.js); ihre Spalte bleibt so lange stehen.
 */
async function renderPanel() {
  const app = document.querySelector('.app');
  let panel = document.getElementById('panel');
  if (!S.panel || !S.open) {
    if (panel) {
      MeshMotion.leave(panel, () => {
        if (!document.getElementById('panel')) app?.classList.remove('with-panel');
      });
    } else if (!app?.querySelector('.panel.leaving')) {
      app?.classList.remove('with-panel');
    }
    return;
  }
  if (!panel) {
    // Eine noch ausblendende Leiste macht sofort Platz.
    app?.querySelectorAll('.panel.leaving').forEach((el) => el.remove());
    panel = h('aside', { class: 'panel', id: 'panel' });
    app?.append(panel);
  }
  app?.classList.add('with-panel');
  if (S.panel === 'search') {
    renderSearchPanel(panel);
    return;
  }
  if (S.panel === 'starred') {
    renderStarredPanel(panel);
    return;
  }
  if (S.panel === 'scheduled') {
    renderScheduledPanel(panel);
    return;
  }
  if (S.panel === 'msginfo') {
    renderMessageInfoPanel(panel);
    return;
  }
  if (S.panel === 'gallery') {
    // „Medien, Links und Doks“ (gallery.js).
    renderGalleryPanel(panel);
    return;
  }
  if (S.panel === 'member') {
    renderMemberPanel(panel);
    return;
  }
  if (S.panel === 'threads') {
    // Alle Threads des Chats (threadview.js).
    renderThreadsPanel(panel);
    return;
  }
  const chat = S.open;
  // Neu geöffnet: Die Suche in der Mitgliederliste beginnt leer (nach einer Änderung bleibt sie, reloadInfo). Zurück aus der
  // Info eines Mitglieds stehen Suche und Scrollstand wie vorher.
  const back = S.memberBack?.chat === chat ? S.memberBack : null;
  S.memberBack = null;
  memberSearchState.query = back?.query ?? '';
  panel.replaceChildren(panelHead(infoTitle(currentChat())), h('div', { class: 'panel-body info-list' }, h('div', { class: 'spinner center' })));
  try {
    const info = await api.rpc('chatInfo', { chat });
    if (S.open !== chat || S.panel !== 'info') return;
    panel.replaceChildren(panelHead(infoTitle(info)), infoEl(info));
    const body = back && panel.querySelector('.panel-body');
    if (body) body.scrollTop = back.scroll;
  } catch (e) {
    panel.replaceChildren(panelHead(t('contact_info')), h('div', { class: 'panel-body empty-list' }, errorText(e)));
  }
}

function infoEl(info) {
  return info.network ? networkInfoEl(info) : info.broadcast ? broadcastInfoEl(info) : info.group ? groupInfoEl(info) : contactInfoEl(info);
}

/**
 * Info von chat neu laden, ohne Kreis und ohne den Platz zu verlieren (nach einer Änderung an den Mitgliedern): Scrollstand
 * und Suche in der Mitgliederliste bleiben.
 */
async function reloadInfo(chat) {
  if (S.open !== chat || S.panel !== 'info') return;
  try {
    const info = await api.rpc('chatInfo', { chat });
    const panel = document.getElementById('panel');
    if (S.open !== chat || S.panel !== 'info' || !panel) return;
    const top = panel.querySelector('.panel-body')?.scrollTop ?? 0;
    panel.replaceChildren(panelHead(infoTitle(info)), infoEl(info));
    const body = panel.querySelector('.panel-body');
    if (body) body.scrollTop = top;
  } catch {
    // Bleibt beim alten Stand – beim nächsten Öffnen kommt der neue.
  }
}

/** „Markierte Nachrichten“ in der Chatinfo – öffnet sie in der Leiste rechts. */
function starredAction() {
  return h('button', { class: 'info-action', onclick: () => openPanel('starred') }, icon('star'), h('span', {}, t('starred_messages')));
}

/**
 * Gruppe der Info wie SettingsGroup in der App: der Titel (falls es einen gibt) in der Akzentfarbe darüber, darunter die
 * Zeilen, jede auf eigener Fläche (.info-card, style.css). Liefert eine Liste für h().
 */
function infoGroup(title, ...rows) {
  return [title ? h('div', { class: 'list-label' }, title) : null, h('div', { class: 'info-card' }, ...rows)];
}

/** Angabe als Zeile einer Gruppe (Info-Text, Verschlüsselung): Symbol, Text und darunter klein, was er ist. */
function infoLine(iconName, text, sub = null) {
  return h(
    'div',
    { class: 'info-action info-line' },
    iconName ? icon(iconName) : null,
    h('div', { class: 'info-body' }, h('div', { class: 'info-text' }, text), sub ? h('div', { class: 'info-sub' }, sub) : null),
  );
}

/**
 * Kopf eines Profils wie ProfileHeader der App: hat es ein Banner, liegt das Profilbild halb darüber; ein Klick öffnet das
 * Banner groß. parts = Bild, Name und was darunter steht.
 */
function infoHero(bannerId, name, ...parts) {
  if (!bannerId) return h('div', { class: 'info-hero' }, ...parts);
  const banner = h('button', { class: 'info-banner', title: t('view_photo'), onclick: () => openAvatarViewer(bannerId, name) });
  loadAvatar(bannerId)
    ?.then((url) => {
      const img = h('img', { alt: '' });
      setImageSource(img, url);
      banner.replaceChildren(img);
    })
    .catch(() => {});
  return h('div', { class: 'info-hero with-banner' }, banner, ...parts);
}

/** Aktion unter dem Namen wie PillAction der App: Symbol in einer Pille, Beschriftung darunter. */
function infoPill(iconName, label, onClick, disabled = false) {
  return h('button', { class: 'info-pill', disabled, onclick: onClick }, icon(iconName), h('span', {}, label));
}

/**
 * Pillen der Chatinfo wie in der Kontaktinfo der App: Anrufen und Video – bei MeshUp-Kontakten, im Netz nur, wo das Handy
 * den Chat als anrufbar meldet – und Suchen. („Nachricht“ entfällt: Der Chat steht daneben.)
 */
function chatInfoPills(c, blocked = false) {
  if (!c) return null;
  const pills = [];
  if (c.network) {
    if (netCallable(c)) {
      pills.push(infoPill('call', t('info_call'), () => startCall(c, false), callBusy()));
      if (c.canVideo === true) pills.push(infoPill('video', t('video'), () => startCall(c, true), callBusy()));
    }
  } else if (!c.group && !c.broadcast && canUse('calls') && callsAvailable()) {
    const off = callBusy() || blocked;
    pills.push(infoPill('call', t('info_call'), () => startCall(c, false), off), infoPill('video', t('video'), () => startCall(c, true), off));
  }
  pills.push(infoPill('search', t('search'), () => openPanel('search')));
  return h('div', { class: 'info-pills' }, pills);
}

/** „Medien, Links und Doks“ samt Vorschau und darunter „Markierte Nachrichten“ – eine Gruppe wie in der App. */
function mediaGroup(chat) {
  const card = galleryCard(chat);
  if (!card) return infoGroup(null, starredAction());
  card.append(starredAction());
  return card;
}

/** Schalter als Zeile einer Gruppe (InfoSwitch der App): Symbol, Titel, darunter klein die Erklärung, rechts der Schalter. */
function infoSwitch(iconName, title, sub, checked, onChange) {
  return h(
    'label',
    { class: 'info-action info-switch' },
    icon(iconName),
    h('div', { class: 'info-body' }, h('div', { class: 'info-text' }, title), sub ? h('div', { class: 'info-sub' }, sub) : null),
    h('input', { type: 'checkbox', class: 'switch', role: 'switch', checked, onchange: (e) => onChange(e.target.checked, e.target) }),
  );
}

/** „Stummschalten“ des Chats als Schalter; scheitert es, springt er zurück. */
function muteSwitch(c) {
  return infoSwitch('muted', t('cm_mute'), t('info_mute_sub'), !!c.muted, (muted, input) => {
    api.rpc('chatSet', { chat: c.id, muted }).then(
      () => patchChat(c.id, { muted }),
      (e) => {
        input.checked = !muted;
        toast(errorText(e));
      },
    );
  });
}

/** „Zu Favoriten“ bzw. „Aus Favoriten entfernen“ – die Zeile zieht nach dem Umschalten selbst nach. */
function favoriteAction(c) {
  addChatMenuIcons();
  let favorite = !!c.favorite;
  const label = h('span', {});
  const btn = h('button', { class: 'info-action' });
  const draw = () => {
    label.textContent = favorite ? t('remove_favorite') : t('add_favorite');
    btn.replaceChildren(icon(favorite ? 'star' : 'starOutline'), label);
  };
  btn.onclick = () => {
    const next = !favorite;
    api.rpc('chatSet', { chat: c.id, favorite: next }).then(
      () => {
        favorite = next;
        patchChat(c.id, { favorite });
        draw();
      },
      (e) => toast(errorText(e)),
    );
  };
  draw();
  return btn;
}

/** „Chat leeren“ mit Rückfrage – wie im Menü des Chats. */
function clearChatAction(c) {
  addChatMenuIcons();
  const ask = () => dialog({ title: t('clear_chat_title'), text: t('clear_chat_text'), confirm: t('clear_chat'), danger: true, onConfirm: () => api.rpc('clearChat', { chat: c.id }).catch((e) => toast(errorText(e))) });
  return h('button', { class: 'info-action danger', onclick: ask }, icon('clear'), h('span', {}, t('clear_chat')));
}

function panelHead(title) {
  return h('div', { class: 'panel-head' }, h('button', { class: 'icon-btn', title: t('close'), onclick: closePanel }, icon('close')), h('h3', {}, title));
}

/**
 * Großes Profilbild der Info: anklickbar, wenn es eins gibt – öffnet es groß (openAvatarViewer, media.js). Hat der Kontakt
 * ([storyKey]) laufende Status, steht der Ring darum wie in der App; ein Klick fragt dann „Status ansehen“ oder „Profilbild
 * ansehen“ (ohne Bild öffnet er gleich den Status).
 */
function heroAvatar(avatarId, name, colorKey, group, storyKey = null) {
  const seen = group ? null : storyRingOf(storyKey);
  if (seen) {
    const size = 200 + 2 * storyRingInset(STORY_RING_BIG);
    const ring = storyRing(seen, avatar(avatarId ?? null, 200, name, colorKey, group), { size });
    const viewStory = () => openStoryViewer(storyKey);
    pressable(ring, t('view_status'), (e) => {
      if (!avatarId) return viewStory();
      closeFloating();
      const item = (label, fn) => h('button', { onclick: () => { closeFloating(); fn(); } }, label);
      placeNear(h('div', { class: 'menu' }, item(t('view_status'), viewStory), item(t('view_photo'), () => openAvatarViewer(avatarId, name))), e.currentTarget, false);
    });
    ring.dataset.storyHero = storyKey;
    ring._remake = () => heroAvatar(avatarId, name, colorKey, group, storyKey);
    return ring;
  }
  const el = avatar(avatarId ?? null, 200, name, colorKey, group);
  // Status kommen später bzw. neu: refreshStoryRings setzt dann den Ring (gleiche Stelle).
  if (storyKey && !group) {
    el.dataset.storyHero = storyKey;
    el._remake = () => heroAvatar(avatarId, name, colorKey, group, storyKey);
  }
  if (!avatarId) return el;
  const open = () => openAvatarViewer(avatarId, name);
  el.style.cursor = 'pointer';
  el.title = t('view_photo');
  el.tabIndex = 0;
  el.setAttribute('role', 'button');
  el.addEventListener('click', open);
  el.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      open();
    }
  });
  return el;
}

/**
 * Info zu einem Netz-Chat (Stufe 10): Name, Plakette, Kennungen, Teilnehmer und die ehrliche Kennzeichnung – keine
 * Kurzkennung, keine Sicherheitsnummer, kein „bestätigt“, keine Anrufe.
 */
function networkInfoEl(info) {
  const c = currentChat() || { id: S.open, title: info.title };
  const label = info.netLabel || info.network;
  const members = [...(info.members || [])].sort((a, b) => (b.me - a.me) || (b.admin - a.admin) || a.name.localeCompare(b.name));
  // Stufe 22: Was ich an den Mitgliedern ändern darf (ältere Handys: nichts).
  const actions = canUse('netMembers') ? info.memberActions || [] : [];
  // Große Gruppen kommen mit gekürzter Liste – memberCount ist die Zahl aller (ältere Handys: die Länge der Liste).
  const total = Math.max(info.memberCount || 0, members.length);
  // Telefonnummer lesbar (ab Stufe 11 „phones“), sonst die Kennungen wie bisher.
  const shown = info.phones?.length ? info.phones : info.identifiers;
  // Aufbau wie bei MeshUp-Kontakten (contactInfoEl) und in der App: Kopf mit Pillen, Info-Text, Medien und markierte
  // Nachrichten, Einstellungen des Chats, zuletzt Leeren und Blockieren. Dass es ein anderes Netz ist, sagen die Plakette
  // unter dem Namen (an der Stelle von „bestätigt“) und die Zeile zur Verschlüsselung.
  return h(
    'div',
    { class: 'panel-body info-list' },
    infoHero(
      null,
      info.title,
      heroAvatar(info.avatarId, info.title, c?.id, !!info.group, storyKeyOf(c)),
      h('h2', {}, info.title),
      // An der Stelle der Kurzkennung: die Kennung im Netz.
      shown?.length ? h('div', { class: 'info-id net' }, shown.join(' · ')) : null,
      h('div', { class: 'info-badges' }, h('span', { class: 'chip' }, icon('bridge'), t('via_network', { name: label }))),
      // Nur, was das Netz liefert: Unternehmen und „zuletzt online“.
      info.business ? h('div', { class: 'info-sub' }, t('net_business', { name: info.business })) : null,
      // Ab Stufe 13 der Online-Status wie im Kopf („online“, „zuletzt online …“), sonst „zuletzt online“ der Info.
      info.status
        ? h('div', { class: 'info-sub' }, info.status)
        : info.lastSeen
          ? h('div', { class: 'info-sub' }, t('net_last_seen', { when: new Date(info.lastSeen).toLocaleString() }))
          : null,
      info.group ? h('div', { class: 'info-sub' }, t('group_members', { count: total })) : null,
      chatInfoPills(c),
    ),
    info.about ? infoGroup(null, infoLine('info', info.about, aboutSub(info))) : null,
    // Stufe 46: Beschreibung, Community der Gruppe und – für Admins – die Gruppeneinstellungen (communities.js).
    c ? communityInfoParts(c, info) : null,
    mediaGroup(c?.id),
    infoGroup(null, muteSwitch(c), infoLine('bridge', t('net_security_title'), info.security || null), favoriteAction(c)),
    info.group && (members.length || actions.includes('invite')) ? netMembersCard(c, info, members, total, actions) : null,
    info.group && info.invited?.length ? netInvitedCard(c, info, actions) : null,
    info.group && info.banned?.length ? netBannedCard(c, info, actions) : null,
    // Chat leeren und – Stufe 42 – den Kontakt im Netz blockieren bzw. nicht mehr blockieren (netblock.js).
    infoGroup(null, clearChatAction(c), netBlockInfoRow(c, info)),
  );
}

/** „… blockieren“ in der Netz-Info eines Einzelchats (Stufe 42); null, wenn das Netz bzw. die Bridge es nicht kann. */
function netBlockInfoRow(c, info) {
  if (info.group || !c) return null;
  const chat = { ...c, title: info.title || c.title, network: info.network || c.network, netLabel: info.netLabel || c.netLabel, group: false, netBlocked: info.netBlocked ?? c.netBlocked, netCaps: info.netCaps ?? c.netCaps };
  return netBlockInfoAction(chat, () => reloadInfo(c.id));
}

/** Unter dem Info-Text: „Info“, im Netz mit dem Datum, seit dem er gilt. */
function aboutSub(info) {
  return info.network && info.aboutAt ? `${t('about')} · ${new Date(info.aboutAt).toLocaleDateString()}` : t('about');
}

// ------------------------------------------------------------------ Mitglieder (Suche, Netz-Gruppen verwalten)

/** Suche in der Mitgliederliste der offenen Info – bleibt beim Neuladen nach einer Änderung stehen (reloadInfo). */
const memberSearchState = { query: '' };

/** So lange nach einer Änderung, die auf dem Handy noch läuft („pending“), lädt die Info noch einmal (ms). */
const MEMBER_PENDING_RELOAD_MS = [8000, 20000];

/** Texte der Mitgliedersuche: Name, Name im Netz bzw. in der Gruppe, Nummer – bei MeshUp-Gruppen auch der Schlüssel. */
function memberTexts(mm) {
  return [mm.me ? t('you') : mm.name, mm.mentionName, mm.detail, mm.key && !String(mm.key).startsWith('x:') ? mm.key : null];
}

/**
 * Mitgliederliste der Gruppeninfo (MeshUp- und Netz-Gruppen): jede Zeile einmal gebaut (rowOf), ab MeshMemberSearch.MIN_MEMBERS
 * mit Suchfeld „Mitglieder suchen“ darüber – die Suche blendet nur aus, so bleibt auch eine Liste mit 1000 Mitgliedern
 * flüssig (Zeilen außerhalb des Bilds zeichnet der Browser nicht, style.css); die Reihenfolge bleibt (Admins zuerst). extra
 * steht darunter und verschwindet während einer Suche. Die Liste ist eine Gruppe für sich (.info-card) wie die Mitglieder in
 * der App (SettingsSegment); Suche und extra stehen außerhalb.
 */
function memberListEl(members, rowOf, extra = null) {
  const rows = members.map((mm) => ({ mm, el: rowOf(mm) }));
  const none = h('div', { class: 'info-sub member-none', hidden: true }, t('member_search_none'));
  const list = h('div', { class: 'member-list info-card' }, rows.map((r) => r.el), none);
  if (!MeshMemberSearch.shows(members.length)) return [list, extra];
  const apply = (q) => {
    const shown = new Set(MeshMemberSearch.filter(members, q, memberTexts));
    for (const r of rows) r.el.hidden = !shown.has(r.mm);
    none.hidden = shown.size > 0;
    if (extra) extra.hidden = !!q.trim();
  };
  const input = h('input', {
    type: 'search',
    placeholder: t('member_search'),
    'aria-label': t('member_search'),
    value: memberSearchState.query,
    oninput: (e) => {
      memberSearchState.query = e.target.value;
      apply(e.target.value);
    },
  });
  if (memberSearchState.query) apply(memberSearchState.query);
  return [h('label', { class: 'search member-search' }, icon('search'), input), list, extra];
}

/**
 * Teilnehmer einer Netz-Gruppe: Zahl aller als Titel, „Mitglieder hinzufügen“, Suche, Zeilen mit Menü und „… und 234
 * weitere“ – als Liste für h().
 */
function netMembersCard(c, info, members, total, actions) {
  const hidden = total - members.length;
  const more = hidden > 0 ? h('div', { class: 'info-sub member-more' }, t('members_more', { count: hidden })) : null;
  return [
    h('div', { class: 'list-label' }, t('group_members', { count: total })),
    actions.includes('invite')
      ? h(
          'div',
          { class: 'info-card' },
          h('button', { class: 'member-row add', onclick: (e) => netAddMembersDialog(c, info, e.currentTarget) }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, t('add_members'))),
        )
      : null,
    ...memberListEl(members, (mm) => netMemberRow(c, info, mm, actions), more),
  ];
}

/**
 * Teilnehmerzeile. Wie in der App: Darf ich das Mitglied entfernen oder bannen, kommt ein Menü (Nachricht, Info, entfernen,
 * bannen), sonst gleich die Info (Stufe 26) – ältere Handys: das Menü mit „Nachricht an …“.
 */
function netMemberRow(c, info, mm, actions) {
  // Bild der Teilnehmer, sobald das Handy es mitschickt (avatarId, key ohne neue Stufe) – ältere zeigen Initialen.
  const row = h(
    'div',
    { class: 'member-row', 'data-key': mm.key ?? '' },
    avatar(mm.avatarId ?? null, 40, mm.name, mm.key ?? null),
    h('div', { class: 'member-body' }, h('div', {}, mm.me ? t('you') : mm.name)),
    // Stufe 60: Moderator laut Bridge (Matrix) – „Moderator“ statt „Admin“.
    mm.moderator ? h('span', { class: 'chip member-moderator' }, t('community_member_moderator')) : mm.admin ? h('span', { class: 'chip' }, t('admin')) : null,
  );
  const canMessage = !!mm.key && canUse('mentions');
  const manage = ['kick', 'ban', 'promote', 'demote', 'moderator', 'unmoderator'].some((a) => actions.includes(a));
  if (mm.me || !(canMessage || manage)) return row;
  row.classList.add('clickable');
  row.tabIndex = 0;
  const open = (anchor) => {
    if (row.classList.contains('busy')) return;
    if (!manage && canUse('memberInfo')) openMemberInfo(c.id, mm);
    else netMemberMenu(c, info, mm, actions, anchor);
  };
  row.onclick = (e) => {
    e.stopPropagation();
    open(e.currentTarget);
  };
  row.onkeydown = (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      open(row);
    }
  };
  return row;
}

function netMemberMenu(c, info, mm, actions, anchor) {
  closeFloating();
  const mods = canUse('netModerators');
  const item = (label, fn, cls = '') =>
    h(
      'button',
      {
        class: cls,
        onclick: () => {
          closeFloating();
          fn();
        },
      },
      label,
    );
  placeNear(
    h(
      'div',
      { class: 'menu' },
      mm.key && canUse('mentions') ? item(t('message_to', { name: mm.name }), () => openMemberChat(c, mm)) : null,
      mm.key && canUse('memberInfo') ? item(t('view_info'), () => openMemberInfo(c.id, mm)) : null,
      // Stufe 46 (community.v1): Admins ernennen bzw. absetzen wie bei WhatsApp – ohne Rückfrage. Ein Moderator (Stufe 60) kann
      // zum Admin werden; „Als Admin entfernen“ nur an echten Admins, wenn es Moderatoren gibt.
      actions.includes('promote') && (!mm.admin || mm.moderator) ? item(t('net_member_promote'), () => runNetMember(c, mm, 'promote')) : null,
      actions.includes('demote') && mm.admin && !(mm.moderator && mods) ? item(t('net_member_demote'), () => runNetMember(c, mm, 'demote')) : null,
      // Stufe 60 (Bridge-Link 1.30, Matrix): Moderatoren ernennen bzw. absetzen – ohne Rückfrage.
      mods && actions.includes('moderator') && !mm.admin ? item(t('net_member_moderator'), () => runNetMember(c, mm, 'moderator'), 'member-moderator-on') : null,
      mods && actions.includes('unmoderator') && mm.moderator ? item(t('net_member_unmoderator'), () => runNetMember(c, mm, 'unmoderator'), 'member-moderator-off') : null,
      actions.includes('kick') ? item(t('remove_member'), () => netMemberConfirm(c, info, mm, 'kick')) : null,
      actions.includes('ban') ? item(t('net_member_ban'), () => netMemberConfirm(c, info, mm, 'ban'), 'danger') : null,
    ),
    anchor,
    false,
  );
}

/** „Nachricht an …“: Einzelchat mit dem Mitglied (über „mentionChat“, Stufe 21 – im Netz über die Bridge angelegt). */
async function openMemberChat(c, mm) {
  try {
    const r = await api.rpc('mentionChat', { chat: c.id, member: mm.key });
    await openChat(r.chat);
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Rückfrage wie in der App: „Anna aus „Familie“ entfernen?“ bzw. „Anna bannen?“ mit Erklärung, in Netzen mit Bann (Matrix,
 * info.reason) mit einem freiwilligen Grund.
 */
function netMemberConfirm(c, info, mm, action) {
  const ban = action === 'ban';
  const reason = info.reason
    ? h('input', { type: 'text', class: 'field', maxlength: '300', placeholder: t('net_member_reason'), 'aria-label': t('net_member_reason') })
    : null;
  const go = () => {
    overlay.remove();
    runNetMember(c, mm, action, reason?.value.trim() || null);
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, ban ? t('net_member_ban_title', { name: mm.name }) : t('net_member_kick_title', { name: mm.name, group: info.title })),
      ban ? h('p', {}, t('net_member_ban_text')) : null,
      reason,
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h('button', { class: ban ? 'danger' : '', onclick: go }, ban ? t('net_member_ban') : t('remove')),
      ),
    ),
  );
  if (reason) {
    reason.onkeydown = (e) => {
      if (e.key === 'Enter') go();
    };
  }
  overlayRoot().append(overlay);
  (reason || overlay.querySelector('.buttons button:last-child')).focus();
}

/**
 * Aktion am Mitglied: Kreis an der Zeile, bis das Handy antwortet; danach die Info neu (Fehler als Hinweis mit dem Grund,
 * textAction = welche Aktion er nennt – eine Einladung zurückziehen geht als „kick“).
 */
async function runNetMember(c, mm, action, reason = null, textAction = action) {
  const row = document.querySelector(`#panel [data-key="${CSS.escape(mm.key)}"]`);
  row?.classList.add('busy');
  row?.append(h('div', { class: 'spinner small' }));
  try {
    const r = await api.rpc('netMember', { chat: c.id, member: mm.key, action, ...(reason ? { reason } : {}) });
    if (r?.pending) {
      // Die Bridge antwortet erst, wenn das Netz fertig ist (bis 25 s): später noch einmal nachsehen.
      toast(t('net_member_pending'));
      for (const ms of MEMBER_PENDING_RELOAD_MS) setTimeout(() => reloadInfo(c.id), ms);
    }
  } catch (e) {
    toast(t(`net_member_${textAction}_failed`, { name: mm.name, reason: errorText(e) }));
  }
  await reloadInfo(c.id);
  // Lief die Info nicht neu (andere Leiste offen, Fehler): wenigstens den Kreis weg.
  if (row?.isConnected) {
    row.classList.remove('busy');
    row.querySelector('.spinner')?.remove();
  }
}

/** Eingeladene einer Netz-Gruppe (Matrix, noch nicht beigetreten) mit „Zurückziehen“, wenn ich darf. */
function netInvitedCard(c, info, actions) {
  return infoGroup(
    t('net_member_invited', { count: info.invited.length }),
    info.invited.map((m) =>
      h(
        'div',
        { class: 'member-row', 'data-key': m.key },
        h('span', { class: 'round-icon invited' }, icon('person')),
        h('div', { class: 'member-body' }, h('div', {}, m.name)),
        actions.includes('revoke') ? h('button', { class: 'link-btn', onclick: () => runNetMember(c, m, 'kick', null, 'revoke') }, t('net_member_revoke')) : null,
      ),
    ),
  );
}

/** Gebannte einer Netz-Gruppe (etwa Matrix) mit „Entbannen“, wenn ich darf – der Hinweis wie in der App unter dem Titel. */
function netBannedCard(c, info, actions) {
  return [
    h('div', { class: 'list-label' }, t('net_member_banned', { count: info.banned.length })),
    h('div', { class: 'info-sub' }, t('net_member_banned_hint')),
    h(
      'div',
      { class: 'info-card' },
      info.banned.map((b) =>
        h(
          'div',
          { class: 'member-row', 'data-key': b.key },
          h('span', { class: 'round-icon banned' }, icon('block')),
          h('div', { class: 'member-body' }, h('div', {}, b.name), b.detail ? h('div', { class: 'info-sub' }, b.detail) : null),
          actions.includes('unban') ? h('button', { class: 'link-btn', onclick: () => runNetMember(c, b, 'unban') }, t('net_member_unban')) : null,
        ),
      ),
    ),
  ];
}

/**
 * „Mitglieder hinzufügen“: Kontakte des Netzes zum Auswählen, dazu – je nach Netz – per Telefonnummer bzw. Kennung. Die Liste
 * fragt das Handy erst bei der Bridge ab; bis dahin zeigt der Knopf, dass er lädt (sonst wirkte der Klick wirkungslos).
 */
async function netAddMembersDialog(c, info, button = null) {
  if (button?.classList.contains('busy')) return;
  button?.classList.add('busy');
  button?.setAttribute('aria-busy', 'true');
  const label = button?.lastElementChild;
  const text = label?.textContent;
  if (label) label.textContent = t('loading');
  try {
    const r = await api.rpc('netMemberCandidates', { chat: c.id }).finally(() => {
      button?.classList.remove('busy');
      button?.removeAttribute('aria-busy');
      if (label) label.textContent = text;
    });
    const contacts = r.contacts || [];
    const names = new Map(contacts.map((x) => [x.key, x.name]));
    const extra = [];
    if (r.phone) extra.push({ label: t('net_member_add_phone'), onClick: () => netInviteDialog(c, info, true, r) });
    if (r.byId) extra.push({ label: t('net_member_add_id', { network: info.netLabel || info.network }), onClick: () => netInviteDialog(c, info, false, r) });
    pickContacts(
      t('add_members'),
      contacts,
      async (keys) => {
        let failed = null;
        // Einzeln nacheinander, wie in der App: Was nicht klappt, nennt der Hinweis (die erste Ablehnung).
        for (const key of keys) {
          try {
            await api.rpc('netMember', { chat: c.id, member: key, action: 'invite' });
          } catch (e) {
            failed ??= t('net_member_invite_failed', { name: names.get(key) || key, reason: errorText(e) });
          }
        }
        if (failed) toast(failed);
        reloadInfo(c.id);
      },
      t('add'),
      { actions: extra },
    );
  } catch (e) {
    toast(errorText(e));
  }
}

/** Per Telefonnummer bzw. Kennung im Netz hinzufügen (byPhone) – das Handy fragt die Bridge nach der Person. */
function netInviteDialog(c, info, byPhone, r) {
  const network = info.netLabel || info.network;
  const input = h('input', {
    type: byPhone ? 'tel' : 'text',
    class: 'field',
    maxlength: byPhone ? '24' : '255',
    placeholder: byPhone ? '+49 170 1234567' : r.idHint || '',
    autocomplete: 'off',
    spellcheck: 'false',
  });
  const go = async () => {
    const value = byPhone ? input.value.replace(/[^\d+]/g, '') : input.value.trim();
    if (byPhone ? value.replace(/\D/g, '').length < 6 : value.length < 3) return;
    overlay.remove();
    try {
      const res = await api.rpc('netMember', { chat: c.id, identifier: value, action: 'invite' });
      if (res?.pending) toast(t('net_member_pending'));
    } catch (e) {
      toast(t('net_member_invite_failed', { name: value, reason: errorText(e) }));
    }
    reloadInfo(c.id);
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter') go();
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, byPhone ? t('net_member_add_phone') : t('net_member_add_id', { network })),
      h(
        'p',
        { class: 'info-sub' },
        byPhone ? t('net_member_phone_text') : r.idHint ? t('net_member_id_text_hint', { network, hint: r.idHint }) : t('net_member_id_text', { network }),
      ),
      input,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: go }, t('add'))),
    ),
  );
  overlayRoot().append(overlay);
  input.focus();
}

// ------------------------------------------------------------------ Info zu einem Gruppenmitglied

/** Gibt es zu Mitglied mm eine Info? Nicht zu mir und nicht zu anonymen Mitgliedern – wie in der App. */
function memberInfoOpenable(mm) {
  return !!mm?.key && !mm.me && !mm.anonymous && (canUse('memberInfo') || canUse('mentions'));
}

/**
 * Info zu einem Mitglied der Gruppe chat in der Leiste rechts – wie „Info anzeigen“ in der App (Stufe 26, „memberInfo“): aus
 * der Mitgliederliste, vom Namen bzw. Bild am Absender und von einer Erwähnung. mm: {key, name, avatarId}. Ältere Handys: wie
 * bisher der Chat mit der Person samt Info („mentionChat“, Stufe 21).
 */
async function openMemberInfo(chat, mm) {
  if (!chat || !mm?.key) return;
  closeFloating();
  if (!canUse('memberInfo')) {
    if (!canUse('mentions')) return;
    try {
      // „member“, nicht „id“: Das trägt jede Anfrage schon als Kennung der Antwort.
      const r = await api.rpc('mentionChat', { chat, member: mm.key });
      await openChat(r.chat);
      openPanel('info');
    } catch (e) {
      toast(errorText(e));
    }
    return;
  }
  // Aus der Gruppeninfo heraus: „Zurück“ bringt Suche und Scrollstand der Mitgliederliste wieder.
  const body = S.panel === 'info' && S.open === chat ? document.querySelector('#panel .panel-body') : null;
  const back = body ? { query: memberSearchState.query, scroll: body.scrollTop } : null;
  S.member = { chat, key: mm.key, name: mm.name || '', avatarId: mm.avatarId ?? null, back };
  openPanel('member');
}

function renderMemberPanel(panel) {
  const m = S.member;
  if (!m || m.chat !== S.open) {
    // Inzwischen ist ein anderer Chat offen: dessen Info.
    S.panel = 'info';
    renderPanel();
    return;
  }
  const back = () => {
    S.memberBack = m.back ? { chat: m.chat, ...m.back } : null;
    openPanel('info');
  };
  const head = h('div', { class: 'panel-head' }, h('button', { class: 'icon-btn', title: t('back'), 'aria-label': t('back'), onclick: back }, icon('back')), h('h3', {}, t('contact_info')));
  // Bild und Name stehen sofort da (aus der Liste bzw. dem Verlauf), der Rest, sobald das Handy antwortet. Baut sich die
  // Leiste neu auf (Verbindung, Design …), bleibt der Stand stehen, bis die Antwort da ist.
  if (panel.querySelector('.member-info')?.dataset.key !== m.key) {
    panel.replaceChildren(
      head,
      h('div', { class: 'panel-body member-info info-list', 'data-key': m.key }, h('div', { class: 'info-hero' }, avatar(m.avatarId, 200, m.name, m.key), h('h2', {}, m.name)), h('div', { class: 'spinner center' })),
    );
  }
  api.rpc('memberInfo', { chat: m.chat, member: m.key }).then(
    (info) => {
      if (S.member !== m || S.panel !== 'member' || S.open !== m.chat) return;
      const top = panel.querySelector('.panel-body')?.scrollTop ?? 0;
      panel.replaceChildren(head, memberInfoEl(m, info));
      panel.querySelector('.panel-body').scrollTop = top;
    },
    (e) => {
      // Lehnt das Handy ab (etwa ein älteres bei einem Absender außerhalb der Mitgliederliste): Bild und Name bleiben, dazu
      // ein Hinweis statt der Meldung allein.
      if (S.member !== m || S.panel !== 'member') return;
      panel.replaceChildren(
        head,
        h(
          'div',
          { class: 'panel-body member-info info-list', 'data-key': m.key },
          h('div', { class: 'info-hero' }, avatar(m.avatarId, 200, m.name, m.key), h('h2', {}, m.name)),
          infoGroup(null, infoLine(null, t('member_info_none'), errorText(e))),
        ),
      );
    },
  );
}

/**
 * Inhalt der Info zu einem Mitglied: bei MeshUp-Mitgliedern wie die Kontaktinfo (Kurzkennung, bestätigt, gemeinsame Gruppen,
 * blockieren), bei Kontakten im Netz wie die Netz-Info (Plakette, Nummer, zuletzt online). Oben „Nachricht“ und – bei
 * MeshUp-Mitgliedern – Anrufe wie die Knöpfe der Kontaktinfo in der App; der Einzelchat entsteht erst dabei.
 */
function memberInfoEl(m, info) {
  const net = !!info.network;
  const name = (net ? info.title : info.alias || info.name) || m.name || '';
  // Der Einzelchat: vorhanden (info.chat) oder jetzt angelegt – im Netz über die Bridge.
  const chatId = async () => info.chat || (await api.rpc('mentionChat', { chat: m.chat, member: m.key })).chat;
  const message = async () => {
    try {
      await openChat(await chatId());
    } catch (e) {
      toast(errorText(e));
    }
  };
  const call = async (video) => {
    try {
      startCall({ id: await chatId(), title: name, avatarId: info.avatarId ?? null, peerKey: m.key }, video);
    } catch (e) {
      toast(errorText(e));
    }
  };
  const pill = infoPill;
  const calls = !net && canUse('calls') && callsAvailable();
  const callOff = callBusy() || !!info.blocked;
  const pills = h(
    'div',
    { class: 'info-pills' },
    pill('chat', t('member_message'), message),
    calls ? pill('call', t('call_start_voice'), () => call(false), callOff) : null,
    calls ? pill('video', t('call_start_video'), () => call(true), callOff) : null,
  );
  const shown = info.phones?.length ? info.phones : info.identifiers;
  const hero = net
    ? h(
        'div',
        { class: 'info-hero' },
        heroAvatar(info.avatarId, name, m.key, false, m.key),
        h('h2', {}, name),
        shown?.length ? h('div', { class: 'info-id net' }, shown.join(' · ')) : null,
        h('div', { class: 'info-badges' }, h('span', { class: 'chip' }, icon('bridge'), t('via_network', { name: info.netLabel || info.network }))),
        info.business ? h('div', { class: 'info-sub' }, t('net_business', { name: info.business })) : null,
        info.status
          ? h('div', { class: 'info-sub' }, info.status)
          : info.lastSeen
            ? h('div', { class: 'info-sub' }, t('net_last_seen', { when: new Date(info.lastSeen).toLocaleString() }))
            : null,
        pills,
      )
    : infoHero(
        info.bannerId,
        name,
        heroAvatar(info.avatarId, name, m.key, false, m.key),
        h('h2', {}, name),
        info.alias && info.name && info.alias !== info.name ? h('div', { class: 'info-sub' }, `~${info.name}`) : null,
        h('div', { class: 'info-id' }, shortIdText(info.shortId)),
        h('div', { class: 'info-badges' }, info.verified ? h('span', { class: 'chip ok' }, icon('check'), t('verified')) : null, !info.saved ? h('span', { class: 'chip' }, t('not_in_contacts')) : null),
        pills,
      );
  // Stufe 31: kein gespeicherter Kontakt, den man aus der Gruppe heraus anfragen kann – wie „Kontaktanfrage senden“ in der App.
  const request =
    !net && info.request && canUse('contactRequest')
      ? infoGroup(
          null,
          h(
            'button',
            {
              class: 'info-action accent',
              onclick: (e) => {
                e.currentTarget.disabled = true;
                sendContactRequest(m.chat, { id: m.key, name });
              },
            },
            icon('personAdd'),
            h('span', {}, t('contact_request_send')),
          ),
        )
      : null;
  return h(
    'div',
    { class: 'panel-body member-info info-list', 'data-key': m.key },
    hero,
    request,
    info.about ? infoGroup(null, infoLine('info', info.about, aboutSub(info))) : null,
    !net && info.groups?.length ? commonGroups(info.groups) : null,
    net
      ? null
      : infoGroup(
          null,
          h('button', { class: 'info-action danger', onclick: () => blockDialog({ peerKey: m.key, title: name, blocked: !!info.blocked }, () => renderPanel()) }, icon('block'), h('span', {}, info.blocked ? t('unblock') : t('block'))),
        ),
  );
}

/** „2 gemeinsame Gruppen“ als Gruppe mit Titel – ein Klick öffnet die Gruppe. */
function commonGroups(groups) {
  return infoGroup(
    t('groups_in_common', { count: groups.length }),
    groups.map((g) => h('button', { class: 'member-row', onclick: () => openChat(g.id) }, avatar(g.avatarId, 40, g.title, g.id, true), h('span', { class: 'member-body' }, g.title || t('group')))),
  );
}

/** „Selbstlöschende Nachrichten“ mit dem Wert rechts (in Gruppen nur für Admins änderbar). */
function timerAction(c, info, disabled = false) {
  return h('button', { class: 'info-action', disabled, onclick: () => timerDialog(c) }, icon('timer'), h('span', {}, t('disappearing')), h('span', { class: 'info-value' }, timerLabel(info.disappearing)));
}

function contactInfoEl(info) {
  const c = currentChat();
  const name = info.alias || info.name || c?.title || '';
  // Aufbau wie die Kontaktinfo der App (ContactInfoScreen): Banner und Bild, Name, Kurzkennung, Pillen; darunter Info-Text,
  // Medien mit markierten Nachrichten, die Einstellungen des Chats, gemeinsame Gruppen, zuletzt Leeren und Blockieren.
  return h(
    'div',
    { class: 'panel-body info-list' },
    infoHero(
      info.bannerId,
      name,
      heroAvatar(info.avatarId, name, info.key, false, info.key),
      h('h2', {}, name),
      info.alias && info.name && info.alias !== info.name ? h('div', { class: 'info-sub' }, `~${info.name}`) : null,
      h('div', { class: 'info-id' }, shortIdText(info.shortId)),
      h('div', { class: 'info-badges' }, info.verified ? h('span', { class: 'chip ok' }, icon('check'), t('verified')) : null, !info.saved ? h('span', { class: 'chip' }, t('not_in_contacts')) : null),
      chatInfoPills(c, !!info.blocked),
    ),
    info.about ? infoGroup(null, infoLine('info', info.about, aboutSub(info))) : null,
    mediaGroup(c?.id),
    // Stufe 62: sein Feed wie im Profil der App – „Folgen“ und die neuesten Beiträge (feed.js).
    info.blocked ? null : feedInfoGroup(info.key),
    infoGroup(null, c ? muteSwitch(c) : null, infoLine('lock', t('info_encryption'), t('info_encryption_sub')), timerAction(c, info), c ? favoriteAction(c) : null),
    info.groups?.length ? commonGroups(info.groups) : null,
    infoGroup(
      null,
      c ? clearChatAction(c) : null,
      h('button', { class: 'info-action danger', onclick: () => blockDialog({ ...c, blocked: info.blocked }) }, icon('block'), h('span', {}, info.blocked ? t('unblock') : t('block'))),
    ),
  );
}

function groupInfoEl(info) {
  const c = currentChat();
  const members = [...info.members].sort((a, b) => (b.me - a.me) || (b.admin - a.admin) || a.name.localeCompare(b.name));
  return h(
    'div',
    { class: 'panel-body info-list' },
    h(
      'div',
      { class: 'info-hero' },
      heroAvatar(info.avatarId, info.title, c?.id, true),
      h('h2', {}, info.title),
      h('div', { class: 'info-sub' }, t('group_members', { count: info.members.length })),
      info.admin && info.active ? h('button', { class: 'link-btn', onclick: () => renameDialog(c, info.title) }, t('rename_group')) : null,
    ),
    galleryCard(c?.id),
    infoGroup(null, timerAction(c, info, !(info.admin && info.active)), starredAction()),
    // Stufe 47 (MeshUp-Communitys): Beschreibung, Community der Gruppe, „Nur Admins dürfen senden“ (communities.js).
    c ? communityInfoParts(c, info) : null,
    // Wie in der App: Titel mit der Zahl, „Mitglieder hinzufügen“ als eigene Gruppe, darunter die Mitglieder.
    h('div', { class: 'list-label' }, t('group_members', { count: info.members.length })),
    // Stufe 59: Moderatoren nehmen auf wie Admins (das Handy schickt dann eine Moderations-Aktion).
    (info.admin || groupModerates(info)) && info.active
      ? h('div', { class: 'info-card' }, h('button', { class: 'member-row add', onclick: () => addMembersDialog(c, info) }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, t('add_members'))))
      : null,
    // Ab 15 Mitgliedern mit Suche (Name, Name in der Gruppe, Schlüssel) – wie in der App.
    memberListEl(members, (mm) => {
      const row = h(
        'div',
        { class: 'member-row' },
        avatar(mm.avatarId, 40, mm.name, mm.key),
        h('div', { class: 'member-body' }, h('div', {}, mm.me ? t('you') : mm.name), mm.about ? h('div', { class: 'info-sub' }, mm.about) : null),
        mm.admin ? h('span', { class: 'chip' }, t('admin')) : null,
        mm.moderator && !mm.admin && canUse('groupModerators') ? h('span', { class: 'chip member-moderator' }, t('group_moderator')) : null,
      );
      // Wie in der App: Admins bekommen ein Menü (Info, Admin, Moderator, entfernen), Moderatoren (Stufe 59) an normalen
      // Mitgliedern (Info, entfernen), alle anderen gleich die Info zum Mitglied.
      const manage = info.active && !mm.me && (info.admin || (groupModerates(info) && !mm.admin && !mm.moderator));
      if (!manage && !memberInfoOpenable(mm)) return row;
      row.classList.add('clickable');
      row.tabIndex = 0;
      const open = (anchor) => (manage ? memberMenu(c, mm, anchor, info) : openMemberInfo(S.open, mm));
      row.onclick = (e) => {
        e.stopPropagation();
        open(e.currentTarget);
      };
      row.onkeydown = (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          open(row);
        }
      };
      return row;
    }),
    // Stufe 59: Gesperrte mit „Freigeben“ (wie „Gesperrt (N)“ in der App).
    canUse('groupModerators') && info.banned?.length ? groupBannedCard(c, info) : null,
    info.active
      ? infoGroup(
          null,
          h(
            'button',
            {
              class: 'info-action danger',
              onclick: () =>
                dialog({ title: t('leave_group_title', { name: info.title }), text: t('leave_group_text'), confirm: t('leave_group'), danger: true, onConfirm: () => api.rpc('group', { chat: c.id, action: 'leave' }).then(() => renderPanel()).catch((e) => toast(errorText(e))) }),
            },
            icon('back'),
            h('span', {}, t('leave_group')),
          ),
        )
      : h('div', { class: 'info-sub' }, t('not_a_member')),
  );
}

/** Broadcast-Info: Name, Empfänger (hinzufügen, entfernen), Hinweis zur Zustellung, Liste löschen. */
function broadcastInfoEl(info) {
  // Neue Liste, die noch nicht in der Chatliste angekommen ist: Was es braucht, steht in der Info.
  const c = currentChat() || { id: S.open, title: info.title, broadcast: true };
  const run = (params) => api.rpc('broadcast', { chat: c.id, ...params }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  return h(
    'div',
    { class: 'panel-body info-list' },
    h(
      'div',
      { class: 'info-hero' },
      avatar(null, 200, info.title, c.id, 'broadcast'),
      h('h2', {}, info.title),
      // Heißt die Liste automatisch „3 Empfänger“, steht die Zahl schon im Namen.
      h('div', { class: 'info-sub' }, info.name ? `${t('broadcast_list')} · ${t('broadcast_recipients', { count: info.recipients.length })}` : t('broadcast_list')),
      h('button', { class: 'link-btn', onclick: () => renameBroadcastDialog(c, info) }, t('rename_broadcast')),
    ),
    infoGroup(null, starredAction()),
    h('div', { class: 'list-label' }, t('broadcast_recipients', { count: info.recipients.length })),
    h('div', { class: 'info-card' }, h('button', { class: 'member-row add', onclick: () => addRecipientsDialog(c, info) }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, t('add_recipients')))),
    h(
      'div',
      { class: 'info-card', hidden: !info.recipients.length },
      info.recipients.map((r) => {
        const row = h(
          'div',
          { class: 'member-row clickable', tabindex: '0' },
          avatar(r.avatarId, 40, r.name, r.key),
          h('div', { class: 'member-body' }, h('div', {}, r.name), r.about ? h('div', { class: 'info-sub' }, r.about) : null),
        );
        const menu = (anchor) => {
          closeFloating();
          placeNear(
            h(
              'div',
              { class: 'menu' },
              h('button', { onclick: () => { closeFloating(); startChatWith(r.key); } }, t('message_to', { name: r.name })),
              h('button', { class: 'danger', onclick: () => { closeFloating(); dialog({ title: t('remove_recipient_title', { name: r.name }), text: '', confirm: t('remove'), danger: true, onConfirm: () => run({ action: 'remove', key: r.key }) }); } }, t('remove')),
            ),
            anchor,
            false,
          );
        };
        row.onclick = (e) => {
          e.stopPropagation();
          menu(e.currentTarget);
        };
        // Wie die Mitglieder der Gruppeninfo auch mit der Tastatur.
        row.onkeydown = (e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            menu(row);
          }
        };
        return row;
      }),
    ),
    h('div', { class: 'info-sub' }, t('broadcast_hint')),
    infoGroup(null, h('button', { class: 'info-action danger', onclick: () => deleteBroadcastDialog(c) }, icon('delete'), h('span', {}, t('delete_broadcast')))),
  );
}

function renameBroadcastDialog(c, info) {
  const input = h('input', { type: 'text', class: 'field', value: info.name || '', maxlength: '64', placeholder: info.autoName });
  const save = () => {
    overlay.remove();
    api.rpc('broadcast', { chat: c.id, action: 'rename', name: input.value }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, t('rename_broadcast')),
      input,
      h('p', { class: 'info-sub' }, t('broadcast_name_auto', { name: info.autoName })),
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: save }, t('ok'))),
    ),
  );
  input.onkeydown = (e) => {
    if (e.key === 'Enter') save();
  };
  overlayRoot().append(overlay);
  input.focus();
  input.select();
}

function deleteBroadcastDialog(c) {
  dialog({
    title: t('delete_broadcast_title', { name: c.title }),
    text: t('delete_broadcast_text'),
    confirm: t('delete_broadcast'),
    danger: true,
    onConfirm: () => api.rpc('broadcast', { chat: c.id, action: 'delete' }).then(() => closeChatAfterDelete(c.id)).catch((e) => toast(errorText(e))),
  });
}

async function addRecipientsDialog(c, info) {
  try {
    const { contacts } = await api.rpc('contacts');
    const inList = new Set(info.recipients.map((r) => r.key));
    pickContacts(
      t('add_recipients'),
      contacts.filter((x) => !inList.has(x.key) && !x.blocked),
      async (keys) => {
        await api.rpc('broadcast', { chat: c.id, action: 'add', keys });
        renderPanel();
      },
      t('add'),
      { max: info.max - info.recipients.length, limit: info.max },
    );
  } catch (e) {
    toast(errorText(e));
  }
}

/** Stufe 59: Bin ich Moderator dieser MeshUp-Gruppe (Format 4)? Ältere Handys: nie. */
function groupModerates(info) {
  return canUse('groupModerators') && info?.moderator === true && info?.admin !== true;
}

function memberMenu(c, mm, anchor, info = null) {
  closeFloating();
  const run = (params) => api.rpc('group', { chat: c.id, ...params }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  // Moderatoren (Stufe 59) vergeben keine Rechte – nur Info und Entfernen.
  const admin = info ? info.admin === true : true;
  placeNear(
    h(
      'div',
      { class: 'menu member-menu' },
      memberInfoOpenable(mm) ? h('button', { onclick: () => openMemberInfo(S.open, mm) }, t('view_info')) : null,
      admin ? h('button', { class: 'member-admin', onclick: () => { closeFloating(); run({ action: 'admin', key: mm.key, admin: !mm.admin }); } }, mm.admin ? t('dismiss_admin') : t('make_admin')) : null,
      // Stufe 59: Admins ernennen Moderatoren (nicht an Admins, nur in Gruppen mit signierter ID – canModerators).
      admin && !mm.admin && info?.canModerators === true && canUse('groupModerators')
        ? h('button', { class: 'member-moderator-toggle', onclick: () => { closeFloating(); run({ action: 'moderator', key: mm.key, moderator: !mm.moderator }); } }, mm.moderator ? t('dismiss_moderator') : t('make_moderator'))
        : null,
      h('button', { class: 'danger', onclick: () => { closeFloating(); dialog({ title: t('remove_member_title', { name: mm.name }), text: '', confirm: t('remove'), danger: true, onConfirm: () => run({ action: 'remove', key: mm.key }) }); } }, t('remove_member')),
      // Stufe 59: entfernen und sperren (Admins und Moderatoren) – wie „Entfernen und sperren“ in der App, mit derselben Rückfrage.
      canUse('groupModerators') && !mm.anonymous && !mm.admin
        ? h('button', { class: 'danger member-ban', onclick: () => { closeFloating(); dialog({ title: t('group_ban_title', { name: mm.name }), text: t('group_ban_text'), confirm: t('group_ban'), danger: true, onConfirm: () => run({ action: 'ban', key: mm.key }) }); } }, t('group_remove_and_ban'))
        : null,
    ),
    anchor,
    false,
  );
}

/** Stufe 59: Gesperrte einer MeshUp-Gruppe mit „Freigeben“ (Admins und Moderatoren – nur ihnen schickt das Handy die Liste). */
function groupBannedCard(c, info) {
  const run = (params) => api.rpc('group', { chat: c.id, ...params }).then(() => renderPanel()).catch((e) => toast(errorText(e)));
  return [
    h('div', { class: 'list-label group-banned-label' }, t('group_banned_count', { count: info.banned.length })),
    h('div', { class: 'info-sub' }, t('group_banned_hint')),
    h(
      'div',
      { class: 'info-card group-banned' },
      info.banned.map((b) =>
        h(
          'div',
          { class: 'member-row', 'data-key': b.key },
          h('span', { class: 'round-icon banned' }, icon('block')),
          h('div', { class: 'member-body' }, h('div', {}, b.name)),
          info.active ? h('button', { class: 'link-btn group-unban', onclick: () => run({ action: 'unban', key: b.key }) }, t('group_unban')) : null,
        ),
      ),
    ),
  ];
}

function renameDialog(c, current) {
  const input = h('input', { type: 'text', class: 'field', value: current, maxlength: '80' });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog', role: 'dialog' }, h('h3', {}, t('rename_group')), input, h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: () => { overlay.remove(); api.rpc('group', { chat: c.id, action: 'rename', name: input.value }).then(() => renderPanel()).catch((e) => toast(errorText(e))); } }, t('ok')))),
  );
  overlayRoot().append(overlay);
  input.focus();
  input.select();
}

async function addMembersDialog(c, info) {
  try {
    const { contacts } = await api.rpc('contacts');
    const inGroup = new Set(info.members.map((m) => m.key));
    pickContacts(t('add_members'), contacts.filter((x) => !inGroup.has(x.key) && !x.blocked), async (keys) => {
      await api.rpc('group', { chat: c.id, action: 'add', keys });
      renderPanel();
    });
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Kontakte auswählen (Gruppe anlegen, Mitglieder hinzufügen, neuer Broadcast). options.max begrenzt
 * die Auswahl, options.counter zeigt „3 von 256 ausgewählt“ (Grenze options.limit), options.hint
 * steht über der Liste.
 */
function pickContacts(title, contacts, onDone, confirmLabel = t('add'), options = {}) {
  // options.selected: schon gewählt (Status-Datenschutz); options.allowEmpty: auch ohne Auswahl bestätigen.
  const chosen = new Set(options.selected || []);
  let query = '';
  const max = options.max ?? Infinity;
  // Gruppenstil wie in der App (SelectMembers): weitere Wege als Gruppe, die Kontakte darunter als Segmente.
  const list = h('div', { class: 'pick-list group-list' });
  const okBtn = h('button', { class: 'send', title: confirmLabel, disabled: true }, icon('check'));
  const counter = options.counter ? h('div', { class: 'info-sub' }) : null;
  const search = h('input', { type: 'search', placeholder: t('search'), oninput: (e) => { query = e.target.value.trim().toLowerCase(); render(); } });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog pick', role: 'dialog' },
      h('div', { class: 'pick-head' }, h('div', {}, h('h3', {}, title), counter), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))),
      h('label', { class: 'search' }, icon('search'), search),
      options.hint ? h('p', { class: 'pick-hint' }, options.hint) : null,
      // options.actions: weitere Wege über der Liste (etwa „Per Telefonnummer hinzufügen“), schließen die Auswahl.
      options.actions?.length
        ? h(
            'div',
            { class: 'pick-actions info-card' },
            options.actions.map((a) =>
              h('button', { class: 'member-row add', onclick: () => { overlay.remove(); a.onClick(); } }, h('span', { class: 'round-icon' }, icon('add')), h('span', {}, a.label)),
            ),
          )
        : null,
      list,
      h('div', { class: 'pick-footer on' }, h('span', { class: 'pick-names' }), okBtn),
    ),
  );
  function render() {
    const visible = contacts.filter((x) => !query || x.name.toLowerCase().includes(query));
    list.replaceChildren(
      ...(visible.length
        ? visible.map((x) =>
            h(
              'label',
              { class: `pick-row${chosen.has(x.key) ? ' on' : ''}` },
              h('input', {
                type: 'checkbox',
                checked: chosen.has(x.key),
                onchange: (e) => {
                  if (e.target.checked && chosen.size >= max) {
                    e.target.checked = false;
                    toast(t('broadcast_limit', { count: options.limit ?? max }));
                    return;
                  }
                  if (e.target.checked) chosen.add(x.key);
                  else chosen.delete(x.key);
                  render();
                },
              }),
              avatar(x.avatarId, 40, x.name, x.key),
              h('span', { class: 'pick-title' }, x.name, x.about ? h('small', {}, x.about) : null),
            ),
          )
        : [h('div', { class: 'empty-list' }, t('no_contacts'))]),
    );
    overlay.querySelector('.pick-names').textContent = contacts.filter((x) => chosen.has(x.key)).map((x) => x.name).join(', ');
    if (counter) counter.textContent = t('broadcast_selected', { count: chosen.size, max: options.limit ?? max });
    okBtn.disabled = chosen.size === 0 && !options.allowEmpty;
  }
  okBtn.onclick = async () => {
    overlay.remove();
    try {
      await onDone([...chosen]);
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  search.focus();
}

// ------------------------------------------------------------------ Suche

/** Suche im geöffneten Chat (rechts), Treffer springen in den Verlauf. */
function renderSearchPanel(panel) {
  const chat = S.open;
  const results = h('div', { class: 'search-results' });
  const input = h('input', {
    id: 'chat-search',
    type: 'search',
    placeholder: t('search_messages'),
    value: S.chatSearch.query,
    oninput: (e) => {
      S.chatSearch.query = e.target.value;
      clearTimeout(renderSearchPanel.timer);
      renderSearchPanel.timer = setTimeout(async () => {
        const q = S.chatSearch.query.trim();
        if (q.length < 2) {
          S.chatSearch.hits = [];
          show();
          return;
        }
        try {
          const r = await api.rpc('search', { query: q });
          S.chatSearch.hits = r.hits.filter((x) => x.chat === chat);
        } catch {
          S.chatSearch.hits = [];
        }
        show();
      }, 250);
    },
  });
  function show() {
    const q = S.chatSearch.query.trim();
    results.replaceChildren(
      ...(S.chatSearch.hits.length
        ? S.chatSearch.hits.map((x) => h('button', { class: 'hit', onclick: () => jumpTo(chat, x.id, x.thread, x.time) }, h('div', { class: 'hit-time' }, chatTime(x.time)), h('div', { class: 'hit-text' }, highlight(x.text || '', q))))
        : [h('div', { class: 'empty-list' }, q.length < 2 ? t('search_hint') : t('no_results'))]),
    );
  }
  panel.replaceChildren(panelHead(t('search_messages')), h('div', { class: 'panel-search' }, h('label', { class: 'search' }, icon('search'), input)), results);
  show();
}

/** Suchtreffer: Text ohne Markierungen der Formatierung, der Treffer hervorgehoben (auch „*fett*“ findet „fett“). */
function highlight(text, q) {
  const shown = MeshTextFormat.plain(text);
  const hit = q ? MeshTextFormat.find(shown, q) : null;
  if (!hit) return shown;
  const start = Math.max(0, hit.start - 40);
  return [start > 0 ? '…' : '', shown.slice(start, hit.start), h('mark', {}, shown.slice(hit.start, hit.end)), shown.slice(hit.end, hit.end + 120)];
}

/** Globale Suche in der Seitenleiste: Nachrichten unter den passenden Chats. */
function searchMessages() {
  clearTimeout(searchMessages.timer);
  const q = S.query.trim();
  if (q.length < 2 || !S.app.connected) {
    S.searchHits = [];
    return;
  }
  searchMessages.timer = setTimeout(async () => {
    try {
      const r = await api.rpc('search', { query: q });
      if (S.query.trim() === q) {
        S.searchHits = r.hits;
        renderSidebar();
      }
    } catch {
      // Suche ist nur eine Hilfe – Fehler still übergehen.
    }
  }, 300);
}

function searchHitsEl() {
  const q = S.query.trim();
  if (q.length < 2 || !S.searchHits.length) return null;
  return h(
    'div',
    { class: 'hit-list' },
    h('div', { class: 'list-label' }, t('messages')),
    S.searchHits.slice(0, 80).map((x) =>
      h(
        'button',
        { class: 'hit', onclick: () => jumpTo(x.chat, x.id, x.thread, x.time) },
        h('div', { class: 'hit-line' }, h('b', {}, x.title || ''), h('span', { class: 'hit-time' }, chatTime(x.time))),
        h('div', { class: 'hit-text' }, x.outgoing ? `${t('you')}: ` : '', highlight(x.text || '', q)),
      ),
    ),
  );
}

/**
 * Zu einer Nachricht springen; fehlt sie im geladenen Verlauf, lädt das Handy bis zu ihr. Stufe 36 (threadview.js): Steht
 * sie in einem Thread (thread = ID der Wurzel, an Suchtreffern, markierten Nachrichten, Medien …), öffnet sich der Thread
 * und springt dorthin. Ohne thread: erst im offenen Thread, dann in der Haupt-Timeline – „around“ liefert ab Stufe 36 nur
 * diese; findet sie sich dort nicht, wird in den Threads gesucht (time = Zeit der Nachricht, falls bekannt).
 */
async function jumpTo(chat, messageId, thread = null, time = 0) {
  uncoverConversation();
  if (thread && canUse('threads')) {
    await openThread(chat, thread, { jump: messageId });
    return;
  }
  if (S.open !== chat) await openChat(chat);
  if (S.open !== chat) return;
  if (S.thread) {
    // Im offenen Thread (auch seine Wurzel oben)?
    if (msgById(messageId)) {
      scrollToMessage(messageId);
      return;
    }
    closeThread();
  }
  if (!S.msgs.some((m) => m.id === messageId)) {
    try {
      const r = await api.rpc('around', { chat, message: messageId });
      if (S.open !== chat || S.thread) return;
      // Ab Stufe 36 nennt das Handy die Wurzel, wenn die Nachricht in einem Thread steht (r.thread, Verlauf um die Wurzel).
      if (typeof r.thread === 'string' && r.thread && canUse('threads')) {
        await openThread(chat, r.thread, { jump: messageId });
        return;
      }
      // Ein Handy, das die Nachricht doch mitschickt, sagt so, in welchem Thread sie steht.
      const found = r.messages.find((m) => m.id === messageId);
      if (found && MeshThreads.inThread(found) && canUse('threads')) {
        await openThread(chat, found.thread, { jump: messageId });
        return;
      }
      if (!found && canUse('threads') && (await findInThreads(chat, messageId, time))) return;
      if (S.open !== chat || S.thread) return;
      const ids = new Set(r.messages.map((m) => m.id));
      S.msgs = [...r.messages, ...S.msgs.filter((m) => !ids.has(m.id) && m.time > (r.messages.at(-1)?.time ?? 0))];
      S.hasMore = r.hasMore;
      // Ungekürzt: Die Nachricht, zu der es geht, liegt weit oben (renderMessages kürzt sonst am Ende).
      renderMessages(false, { trim: false });
    } catch (e) {
      toast(errorText(e));
      return;
    }
  }
  scrollToMessage(messageId);
}

// ------------------------------------------------------------------ Neuer Chat, neue Gruppe

async function showContacts() {
  closeFloating();
  S.sideMode = 'contacts';
  S.contacts = null;
  S.netTargets = null;
  S.contactQuery = '';
  S.contactFilter = MESH_FILTER;
  S.netNetworks = [];
  renderSidebar();
  loadNetTargets();
  // Stufe 42: In welchen Netzen sich suchen lässt (netblock.js) – auch ohne Kontakte (Discord, LinkedIn) ein Chip.
  resetNetSearch();
  scheduleNetSearch(true);
  try {
    S.contacts = (await api.rpc('contacts')).contacts;
  } catch (e) {
    toast(errorText(e));
    S.contacts = [];
  }
  if (S.sideMode === 'contacts') renderContactRows();
}

/**
 * Kontakte im Netz (WhatsApp …) für „Neuer Chat“ – dieselbe Auswahl wie beim Weiterleiten (Stufe 15, „forwardTargets“,
 * nur die Abschnitte der Netze: Einzelchats und Kontakte ohne Chat). Gesucht wird auf dem Handy (Namen und Nummern);
 * kommt die Kontaktliste des Netzes noch, kurz darauf noch einmal. Bewusst ohne layout (Stufe 38): Mit „Zuletzt
 * kontaktiert“ kämen die Kontakte im Netz nur beim Suchen – hier stehen sie auch ohne Suche.
 */
const NT = { asked: 0, timer: 0, typing: 0 };

async function loadNetTargets() {
  clearTimeout(NT.timer);
  if (!canUse('forwardContacts')) return;
  const mine = ++NT.asked;
  try {
    const r = await api.rpc('forwardTargets', { query: (S.contactQuery || '').trim() });
    if (mine !== NT.asked || S.sideMode !== 'contacts') return;
    S.netTargets = { sections: (r.sections || []).filter((sec) => sec.section === 'network'), loading: r.loading || null };
    // Netze für die Leiste: was einmal da war, bleibt (die Suche lässt Abschnitte ohne Treffer weg).
    for (const name of [...S.netTargets.sections.map((sec) => sec.network), S.netTargets.loading]) {
      if (name && !S.netNetworks.includes(name)) S.netNetworks.push(name);
    }
    if (r.loading) NT.timer = setTimeout(loadNetTargets, 1500);
  } catch {
    if (mine !== NT.asked) return;
    S.netTargets = { sections: [], loading: null };
  }
  if (S.sideMode === 'contacts') renderContactRows();
}

function contactsSidebar() {
  return [
    h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), onclick: () => { S.sideMode = 'chats'; renderSidebar(); } }, icon('back')), h('h2', {}, t('new_chat'))),
    h(
      'label',
      { class: 'search' },
      icon('search'),
      h('input', {
        type: 'search',
        placeholder: t('search_contacts'),
        value: S.contactQuery || '',
        oninput: (e) => {
          S.contactQuery = e.target.value;
          renderContactRows();
          // Im Netz sucht das Handy – kurz nach dem letzten Tastendruck.
          clearTimeout(NT.typing);
          NT.typing = setTimeout(loadNetTargets, 200);
          // Stufe 42: dazu die Suche der Bridge im Netz (entprellt, netblock.js).
          scheduleNetSearch();
        },
      }),
    ),
    // Gruppenstil wie in der App (NewChatScreen.kt): Aktionen oben als Gruppe, darunter je Abschnitt eine Gruppe. Mit Netzen
    // schwebt unten die Leiste mit einem Chip je Netz.
    h(
      'div',
      { class: 'contact-pane' },
      h('div', { class: `chat-list group-list${S.netNetworks?.length ? ' with-bar' : ''}`, id: 'contact-list' }, contactRows()),
      netFilterBar(),
    ),
  ];
}

function renderContactRows() {
  const list = document.getElementById('contact-list');
  if (!list) return;
  renderNetFilter();
  list.replaceChildren(...contactRows());
}

/** „MeshUp“ in der Leiste von „Neuer Chat“ – die eigenen Kontakte; sonst steht dort der Name des Netzes. */
const MESH_FILTER = '';

/**
 * Leiste unten in „Neuer Chat“ wie in der App (Material 3 Expressive): ein Chip je Netz, der gewählte gefüllt; nur mit
 * Netzen. Bei vielen scrollt sie seitlich und blendet an den Rändern aus, solange es dort weitergeht.
 */
function netFilterBar() {
  const nets = S.netNetworks || [];
  if (S.contactFilter && !nets.includes(S.contactFilter)) S.contactFilter = MESH_FILTER;
  const current = S.contactFilter || MESH_FILTER;
  const chip = (value, label) =>
    h(
      'button',
      {
        class: 'net-chip',
        type: 'button',
        'aria-pressed': String(current === value),
        onclick: () => {
          if ((S.contactFilter || MESH_FILTER) === value) return;
          S.contactFilter = value;
          renderContactRows();
          const list = document.getElementById('contact-list');
          if (list) list.scrollTop = 0;
        },
      },
      label,
    );
  const bar = h('div', { class: 'net-filter-bar', id: 'net-filter', role: 'toolbar', 'aria-label': t('net_filter') }, ...(nets.length ? [chip(MESH_FILTER, 'MeshUp'), ...nets.map((n) => chip(n, n))] : []));
  bar.hidden = !nets.length;
  bar.addEventListener('scroll', () => fadeNetFilter(bar), { passive: true });
  requestAnimationFrame(() => {
    bar.querySelector('[aria-pressed="true"]')?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    fadeNetFilter(bar);
  });
  return bar;
}

/** Leiste neu (Netze kamen dazu, anderer Chip gewählt) – an derselben Stelle gescrollt. */
function renderNetFilter() {
  const old = document.getElementById('net-filter');
  if (!old) return;
  const bar = netFilterBar();
  old.replaceWith(bar);
  bar.scrollLeft = old.scrollLeft;
  document.getElementById('contact-list')?.classList.toggle('with-bar', !bar.hidden);
}

function fadeNetFilter(bar) {
  bar.classList.toggle('fade-start', bar.scrollLeft > 1);
  bar.classList.toggle('fade-end', bar.scrollLeft + bar.clientWidth < bar.scrollWidth - 1);
}

/** Ab MeshContactLetters.FROM Einträgen je Anfangsbuchstabe eine Überschrift (wie in der App), sonst eine: „Kontakte“. */
function letterRows(items, nameOf, rowOf, searching) {
  const groups = MeshContactLetters.sections(items, nameOf, { from: searching ? Infinity : MeshContactLetters.FROM, lang: MeshI18n.locale });
  return groups.flatMap((g) => [h('div', { class: 'list-label' }, g.title ?? t('contacts')), ...g.items.map(rowOf)]);
}

/** Zeile, die wie ein Knopf wirkt: anklickbar, mit Tab erreichbar, Eingabe bzw. Leertaste lösen aus. */
function pressRow(cls, onPress, ...children) {
  return h(
    'div',
    {
      class: cls,
      role: 'button',
      tabindex: '0',
      onclick: onPress,
      onkeydown: (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onPress();
        }
      },
    },
    ...children,
  );
}

function contactRows() {
  if (!S.contacts) return [h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))];
  const q = (S.contactQuery || '').trim().toLowerCase();
  // Netz gewählt (Leiste unten): nur seine Kontakte.
  if (S.contactFilter) return netTargetRows(S.contactFilter, !!q);
  const list = S.contacts.filter((x) => !x.blocked && (!q || x.name.toLowerCase().includes(q)));
  // Ohne Netze (keine Leiste) stehen die Netze wie bisher darunter.
  const net = S.netNetworks?.length ? [] : netTargetRows(null, !!q);
  const action = (iconName, label, onPress) => pressRow('chat-row', onPress, h('span', { class: 'round-icon big' }, icon(iconName)), h('div', { class: 'body' }, h('span', { class: 'title' }, label)));
  const row = (x) =>
    pressRow(
      'chat-row',
      () => startChatWith(x.key),
      avatar(x.avatarId, 49, x.name, x.key),
      h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, x.name)), h('div', { class: 'line' }, h('span', { class: 'preview' }, x.about || shortIdText(x.shortId)))),
    );
  return [
    q ? null : action('group', t('new_group'), () => newGroup()),
    q || !canUse('broadcast') ? null : action('broadcast', t('new_broadcast'), () => newBroadcast()),
    ...(list.length ? letterRows(list, (x) => x.name, row, !!q) : net.length ? [] : [h('div', { class: 'empty-list' }, t('no_contacts'))]),
    ...net,
  ].filter(Boolean);
}

/**
 * Abschnitte „Über WhatsApp“ …: Klick öffnet den Chat bzw. legt ihn über die Bridge an (Stufe 17). Mit [only] nur dieses
 * Netz (Chip in der Leiste) – nach Anfangsbuchstaben gegliedert wie die eigenen Kontakte.
 */
function netTargetRows(only = null, searching = false) {
  const nt = S.netTargets;
  if (!nt) return only ? [h('div', { class: 'pick-loading' }, h('div', { class: 'spinner small' }), h('span', {}, t('forward_contacts_loading')))] : [];
  const rows = [];
  const rowOf = (tg) => netTargetRow(tg);
  for (const sec of nt.sections) {
    if (only && sec.network !== only) continue;
    if (!sec.targets?.length) continue;
    if (only) {
      rows.push(...letterRows(sec.targets, (tg) => tg.title, rowOf, searching));
      continue;
    }
    rows.push(h('div', { class: 'list-label' }, t('forward_via', { name: sec.network || t('forward_contacts') })));
    rows.push(...sec.targets.map(rowOf));
    // Stufe 42: „Weitere Treffer in …“ unter den Kontakten des Netzes (netblock.js).
    rows.push(...netSearchRows(sec.network, sec.targets, rowOf));
  }
  // Netz mit Suche: Treffer auch ohne eigene Kontakte darin (Discord, LinkedIn) bzw. unter denen des gewählten Netzes.
  for (const label of NS.labels) {
    if (only && label !== only) continue;
    const sec = nt.sections.find((x) => x.network === label);
    if (!only && sec?.targets?.length) continue;
    rows.push(...netSearchRows(label, sec?.targets || [], rowOf));
  }
  // Ohne Suche in einem Netz ohne Kontakte, aber mit Suche: wie man jemanden findet.
  if (only && !searching && !rows.length && netSearchable(only)) rows.push(h('div', { class: 'empty-list' }, t('net_search_hint', { name: only })));
  if (nt.loading && (!only || nt.loading === only)) {
    const last = nt.sections.at(-1);
    if (!only && !(last?.network === nt.loading && last.targets?.length)) rows.push(h('div', { class: 'list-label' }, t('forward_via', { name: nt.loading })));
    rows.push(h('div', { class: 'pick-loading' }, h('div', { class: 'spinner small' }), h('span', {}, t('forward_contacts_loading'))));
  }
  if (only && !rows.length) rows.push(h('div', { class: 'empty-list' }, searching ? t('forward_no_results', { query: (S.contactQuery || '').trim() }) : t('net_filter_none', { name: only })));
  return rows;
}

/** Ein Kontakt bzw. Einzelchat im Netz in „Neuer Chat“. */
function netTargetRow(tg) {
  const chat = S.chats.some((c) => c.id === tg.id);
  const locked = !chat && !canUse('newChatTargets');
  const busy = S.startingTarget === tg.id;
  const row = pressRow(
    `chat-row${locked ? ' locked' : ''}${busy ? ' busy' : ''}`,
    () => !locked && !S.startingTarget && startNetChat(tg),
    avatar(tg.avatarId ?? null, 49, tg.title, tg.id, !!tg.group),
    h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, tg.title)), netTargetSub(tg) ? h('div', { class: 'line' }, h('span', { class: 'preview' }, netTargetSub(tg))) : null),
    busy ? h('div', { class: 'spinner small' }) : null,
  );
  if (locked) {
    row.title = lockTitle('newChatTargets', tg.title);
    row.setAttribute('aria-disabled', 'true');
  }
  return row;
}

/** Zeile unter dem Namen: Nummer bzw. Kennung, bei Treffern der Suche (Stufe 42) mit „Bot“. */
function netTargetSub(tg) {
  return [tg.subtitle, tg.bot ? t('net_search_bot') : null].filter(Boolean).join(' · ');
}

async function startNetChat(tg) {
  // Schon ein Chat (Einzelchat im Netz): gleich öffnen.
  if (S.chats.some((c) => c.id === tg.id)) {
    S.sideMode = 'chats';
    renderSidebar();
    openChat(tg.id);
    return;
  }
  S.startingTarget = tg.id;
  renderContactRows();
  try {
    const r = await api.rpc('startTarget', { target: tg.id });
    S.sideMode = 'chats';
    renderSidebar();
    openChat(r.chat);
  } catch (e) {
    toast(errorText(e));
  } finally {
    S.startingTarget = null;
    if (S.sideMode === 'contacts') renderContactRows();
  }
}

async function startChatWith(key) {
  try {
    const r = await api.rpc('startChat', { key });
    S.sideMode = 'chats';
    renderSidebar();
    openChat(r.chat);
  } catch (e) {
    toast(errorText(e));
  }
}

/** Neuer Broadcast: Empfänger wählen (bis 256); die Liste heißt erst einmal „N Empfänger“. */
async function newBroadcast() {
  closeFloating();
  let contacts;
  try {
    contacts = (await api.rpc('contacts')).contacts;
  } catch (e) {
    toast(errorText(e));
    return;
  }
  S.contacts = contacts;
  pickContacts(
    t('new_broadcast'),
    contacts.filter((x) => !x.blocked),
    async (keys) => {
      const r = await api.rpc('broadcast', { action: 'create', keys });
      S.sideMode = 'chats';
      renderSidebar();
      openChat(r.chat);
    },
    t('create_broadcast'),
    { max: BROADCAST_MAX, limit: BROADCAST_MAX, counter: true, hint: t('broadcast_hint') },
  );
}

async function newGroup() {
  closeFloating();
  if (!S.contacts) {
    try {
      S.contacts = (await api.rpc('contacts')).contacts;
    } catch (e) {
      toast(errorText(e));
      return;
    }
  }
  pickContacts(
    t('new_group'),
    (S.contacts || []).filter((x) => !x.blocked),
    async (keys) => {
      const input = h('input', { type: 'text', class: 'field', maxlength: '80', placeholder: t('group_name') });
      const overlay = h(
        'div',
        { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
        h(
          'div',
          { class: 'dialog', role: 'dialog' },
          h('h3', {}, t('new_group')),
          input,
          h(
            'div',
            { class: 'buttons' },
            h('button', { onclick: () => overlay.remove() }, t('cancel')),
            h('button', {
              onclick: async () => {
                const name = input.value.trim();
                if (!name) return input.focus();
                overlay.remove();
                try {
                  const r = await api.rpc('createGroup', { name, members: keys });
                  S.sideMode = 'chats';
                  renderSidebar();
                  openChat(r.chat);
                } catch (e) {
                  toast(errorText(e));
                }
                return undefined;
              },
            }, t('create')),
          ),
        ),
      );
      overlayRoot().append(overlay);
      input.focus();
    },
    t('next'),
  );
}

// ------------------------------------------------------------------ Status

async function showStatus() {
  closeFloating();
  S.sideMode = 'status';
  renderSidebar();
  await loadStories();
}

/** quiet: ohne Meldung, wenn es nicht geht (beim Verbinden – für die Ringe an der Chatliste). */
async function loadStories({ quiet = false } = {}) {
  try {
    const r = await api.rpc('stories');
    S.stories = r.authors;
    // Stufe 12: Können eigene Status auch ins Netz einer Bridge (Name des Netzes, Schalter vorbelegt)?
    S.storiesNet = (canUse('netStatus') && r.netStatus) || null;
  } catch (e) {
    if (!quiet) toast(errorText(e));
    S.stories = S.stories || [];
  }
  if (S.sideMode === 'status') renderSidebar();
  else refreshRail();
  refreshStoryRings();
}

/**
 * Klick auf das Status-Zitat einer Antwort: den Status frisch vom Handy holen und genau dort öffnen – eigene mit
 * Aufrufen und Likes, auch von Stummgeschalteten. Abgelaufen, gelöscht oder nicht zu sehen: nur ein Hinweis.
 */
async function openQuotedStory(storyId) {
  await loadStories();
  const author = (S.stories || []).find((a) => a.stories.some((s) => s.id === storyId));
  if (!author) {
    toast(t('status_unavailable'));
    return;
  }
  openStoryViewer(author.key, storyId);
}

/** Verlauf ungesehener Status wie in der App (StoryRingAvatar): Gelb unten links über Orange und Pink zu Lila oben rechts. */
const STORY_GRADIENT = ['#FEDA75', '#FA7E1E', '#D62976', '#962FBF', '#4F5BD5'];
/** Größe des Rings um ein Profilbild in der Status-Übersicht (das Bild 8 px kleiner, wie 56/48 dp in der App). */
const STORY_RING = 54;
/** Ab dieser Größe (großes Bild der Info) ist der Ring kräftiger und steht weiter vom Bild ab – wie in der App. */
const STORY_RING_BIG = 96;

/** Abstand des Bildes zum Rand des Rings (CSS .story-ring.seg bzw. .big): Das Bild ist um das Doppelte kleiner. */
function storyRingInset(size) {
  return size >= STORY_RING_BIG ? 6 : 4;
}

/** Id des Verlaufs für Ringe dieser Größe (er läuft über das ganze Bild – je Größe eine Vorlage). */
function storyGradientId(size) {
  return size === STORY_RING ? 'mu-story-gradient' : `mu-story-gradient-${size}`;
}

/** Der Verlauf als SVG-Vorlage, einmal im Dokument je Größe – jeder Ring zeichnet seine Bögen damit (gleiche Koordinaten). */
function storyGradient(size = STORY_RING) {
  const id = storyGradientId(size);
  if (document.getElementById(id)) return;
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('class', 'story-gradient-defs');
  svg.setAttribute('aria-hidden', 'true');
  const grad = document.createElementNS(ns, 'linearGradient');
  grad.id = id;
  for (const [k, v] of Object.entries({ gradientUnits: 'userSpaceOnUse', x1: '0', y1: String(size), x2: String(size), y2: '0' })) grad.setAttribute(k, v);
  STORY_GRADIENT.forEach((c, i) => {
    const stop = document.createElementNS(ns, 'stop');
    stop.setAttribute('offset', String(i / (STORY_GRADIENT.length - 1)));
    stop.setAttribute('stop-color', c);
    grad.append(stop);
  });
  const defs = document.createElementNS(ns, 'defs');
  defs.append(grad);
  svg.append(defs);
  document.body.append(svg);
}

/**
 * Profilbild mit Status-Ring wie StoryRingAvatar in der App: ein Bogen je Status (seen in zeitlicher Reihenfolge), ungesehene
 * im Verlauf, gesehene grau; eigene (own) immer farbig (MeshStoryMedia.ringSegments). size = Ring samt Bild in px (das Bild
 * face ist um 2 × storyRingInset kleiner); ab STORY_RING_BIG kräftiger.
 */
function storyRing(seen, face, { own = false, size = STORY_RING } = {}) {
  storyGradient(size);
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', `0 0 ${size} ${size}`);
  svg.setAttribute('class', 'story-ring-arcs');
  svg.setAttribute('aria-hidden', 'true');
  const big = size >= STORY_RING_BIG;
  const stroke = big ? 3.5 : 2.5;
  for (const seg of MeshStoryMedia.ringSegments(seen, own)) {
    const path = document.createElementNS(ns, 'path');
    path.setAttribute('d', MeshStoryMedia.arcPath(size / 2, (size - stroke) / 2, seg.start, seg.sweep));
    path.setAttribute('class', seg.color ? 'on' : 'off');
    if (seg.color && size !== STORY_RING) path.style.stroke = `url(#${storyGradientId(size)})`;
    if (big) path.style.strokeWidth = String(stroke);
    svg.append(path);
  }
  const unseen = seen.some((x) => !x);
  const el = h('div', { class: `story-ring seg${big ? ' big' : ''}${unseen ? ' unseen' : ''}${own ? ' own' : ''}` }, svg, face);
  if (size !== STORY_RING) el.style.width = el.style.height = `${size}px`;
  return el;
}

/** Laufende Status des Kontakts [key] für den Ring an Chatliste, Chat-Kopf und Info (MeshStoryMedia.ringOf); null = keiner. */
function storyRingOf(key) {
  return canUse('status') ? MeshStoryMedia.ringOf(S.stories, key, Date.now()) : null;
}

/** Verfasser der Status eines Chats: Einzelchats, auch in Netzen (storyKey; ältere Handys schicken nur peerKey). */
function storyKeyOf(chat) {
  if (!chat || chat.group || chat.broadcast) return null;
  return chat.storyKey ?? chat.peerKey ?? null;
}

/** Ring bzw. Bild per Klick und Enter/Leertaste bedienbar – ohne dass der Klick zur Zeile bzw. zum Kopf dahinter durchgeht. */
function pressable(el, title, onPress) {
  el.tabIndex = 0;
  el.title = title;
  el.setAttribute('role', 'button');
  el.style.cursor = 'pointer';
  el.addEventListener('click', (e) => {
    e.stopPropagation();
    onPress(e);
  });
  el.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' && e.key !== ' ') return;
    e.preventDefault();
    e.stopPropagation();
    onPress(e);
  });
  return el;
}

/**
 * Profilbild (size px) eines Chats bzw. Kontakts – mit Status-Ring, wenn [key] laufende Status hat (Chatliste, Chat-Kopf); ein
 * Klick darauf öffnet sie wie in der App statt des Chats bzw. der Info. ringSize = Größe samt Ring (Standard: gleich groß,
 * das Bild wird kleiner). Ohne Status das Bild wie bisher.
 */
function storyAvatar(key, avatarId, size, name, colorKey, kind, ringSize = size) {
  const seen = storyRingOf(key);
  if (!seen) return avatar(avatarId, size, name, colorKey, kind);
  const face = avatar(avatarId, ringSize - 2 * storyRingInset(ringSize), name, colorKey, kind);
  return pressable(storyRing(seen, face, { size: ringSize }), t('view_status'), () => openStoryViewer(key));
}

/** Status kamen neu, wurden gesehen oder liefen ab: Ringe an Chatliste, Chat-Kopf und großem Bild der Info nachziehen. */
function refreshStoryRings() {
  if (S.sideMode === 'chats') renderChatList();
  const who = document.querySelector('#conversation .conv-who');
  const chat = currentChat();
  if (who?.firstElementChild && chat && !S.thread) who.firstElementChild.replaceWith(convAvatar(chat));
  for (const el of document.querySelectorAll('.info-hero [data-story-hero]')) el.replaceWith(el._remake());
  scheduleStoryExpiry();
}

/** Läuft ein Status ab, verschwindet sein Bogen bzw. der Ring – auch ohne neue Daten vom Handy (wie die Uhr der App). */
function scheduleStoryExpiry() {
  clearTimeout(scheduleStoryExpiry.timer);
  const next = MeshStoryMedia.nextExpiry(S.stories, Date.now());
  if (next == null) return;
  // setTimeout verträgt höchstens ~24 Tage; Status laufen nach 24 Stunden ab.
  scheduleStoryExpiry.timer = setTimeout(refreshStoryRings, Math.min(next - Date.now() + 500, 2 ** 31 - 1));
}

/** Chips über der Liste wie in der App, sobald Status aus einem anderen Netz da sind: Alle, MeshUp, je Netz. */
function storyFilterChips(authors) {
  const nets = MeshStoryMedia.storyNetworks(authors);
  if (!nets.length) {
    S.storyFilter = null;
    return null;
  }
  if (S.storyFilter && S.storyFilter !== MeshStoryMedia.MESHUP && !nets.some((n) => n.network === S.storyFilter)) S.storyFilter = null;
  const chip = (key, label) =>
    h('button', { class: S.storyFilter === key ? 'on' : '', 'aria-pressed': String(S.storyFilter === key), onclick: () => { S.storyFilter = key; renderSidebar(); } }, label);
  return h('div', { class: 'filters story-filters', role: 'toolbar', 'aria-label': t('status') }, chip(null, t('filter_all')), chip(MeshStoryMedia.MESHUP, 'MeshUp'), nets.map((n) => chip(n.network, n.label)));
}

function statusSidebar() {
  const authors = S.stories;
  const progress = storyProgress();
  const mine = authors?.find((a) => a.mine);
  const filters = storyFilterChips(authors);
  const others = MeshStoryMedia.filterAuthors(authors, S.storyFilter);
  // Wie in der App: Stummgeschaltete eingeklappt ganz unten, nicht bei den neuen oder angesehenen.
  const muted = others.filter((a) => a.muted);
  const fresh = others.filter((a) => a.unseen && !a.muted);
  const seen = others.filter((a) => !a.unseen && !a.muted);
  const row = (a, label) =>
    h(
      'div',
      { class: `chat-row${a.muted ? ' muted-story' : ''}`, onclick: () => openStoryViewer(a.key), oncontextmenu: (e) => storyRowMenu(e, a) },
      storyRing(a.stories.map((x) => !!x.viewed), avatar(a.avatarId, STORY_RING - 8, a.name, a.key)),
      h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, label || a.name), netBadge(a)), h('div', { class: 'line' }, h('span', { class: 'preview' }, chatTime(a.stories.at(-1).created)))),
    );
  const toggleMuted = () => {
    S.mutedStoriesOpen = !S.mutedStoriesOpen;
    renderSidebar();
  };
  return [
    // Bereich der Leiste links (nav.js): ohne Zurück-Pfeil; rechts ⋮ (Status-Datenschutz) und „+“ (neuer Status) wie
    // bei WhatsApp Web.
    sectionHead(
      t('status'),
      h('button', { class: 'icon-btn', title: t('menu'), 'aria-label': t('menu'), onclick: (e) => { e.stopPropagation(); statusMoreMenu(e.currentTarget); } }, icon('more')),
      h('button', { class: 'icon-btn status-add', title: t('new_status'), 'aria-label': t('new_status'), onclick: (e) => { e.stopPropagation(); statusAddMenu(e.currentTarget); } }, icon('addCircle')),
    ),
    h(
      'div',
      { class: 'chat-list' },
      authors === null || authors === undefined
        ? h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))
        : [
            // Mein Status: ohne eigenen Status öffnet ein Klick das Menü „neuer Status“, sonst den eigenen; das „+“ am Bild
            // öffnet immer das Menü.
            h(
              'div',
              {
                class: 'chat-row my-status',
                onclick: (e) => {
                  if (mine) return openStoryViewer(mine.key);
                  // Sonst schlösse derselbe Klick (app.js, Klick aufs Dokument) das eben geöffnete Menü gleich wieder.
                  e.stopPropagation();
                  statusAddMenu(e.currentTarget);
                },
              },
              h(
                'div',
                { class: 'my-status-face' },
                // Während ein eigener Status hochlädt bzw. vorbereitet wird: Ring mit Fortschritt wie in der App.
                // Ohne eigenen Status nur das Bild mit „+“ (wie in der App), mit eigenen der farbige Ring.
                progress
                  ? uploadRing(progress.p, avatar(S.profile?.avatarId, STORY_RING - 8, S.profile?.name, S.profile?.key))
                  : mine
                    ? storyRing(mine.stories.map(() => true), avatar(S.profile?.avatarId, STORY_RING - 8, S.profile?.name, S.profile?.key), { own: true })
                    : h('div', { class: 'story-ring none' }, avatar(S.profile?.avatarId, STORY_RING - 8, S.profile?.name, S.profile?.key)),
                h('button', { class: 'story-add-badge', title: t('new_status'), 'aria-label': t('new_status'), onclick: (e) => { e.stopPropagation(); statusAddMenu(e.currentTarget.closest('.chat-row')); } }, icon('add')),
              ),
              h(
                'div',
                { class: 'body' },
                h('div', { class: 'line' }, h('span', { class: 'title' }, t('my_status'))),
                h(
                  'div',
                  { class: 'line' },
                  h(
                    'span',
                    { class: `preview${progress ? ' sending' : ''}` },
                    progress
                      ? t(progress.phase === 'phone' ? 'story_sending' : 'story_uploading', { pct: Math.round(progress.p * 100) })
                      : mine
                        ? chatTime(mine.stories.at(-1).created)
                        : t('status_add_hint'),
                  ),
                ),
              ),
            ),
            filters,
            // h() glättet nur eine Ebene: die Zeilen ausbreiten, sonst stünde dort „[object HTMLDivElement]“.
            fresh.length ? h('div', { class: 'list-label' }, t('recent_updates')) : null,
            ...fresh.map((a) => row(a)),
            seen.length ? h('div', { class: 'list-label' }, t('viewed_updates')) : null,
            ...seen.map((a) => row(a)),
            muted.length ? h('button', { class: `list-label muted-toggle${S.mutedStoriesOpen ? ' open' : ''}`, 'aria-expanded': String(!!S.mutedStoriesOpen), onclick: toggleMuted }, t('muted_updates', { count: muted.length }), icon('down')) : null,
            ...(S.mutedStoriesOpen ? muted.map((a) => row(a)) : []),
            !others.length ? h('div', { class: 'empty-list' }, t('no_status')) : null,
          ],
    ),
  ];
}

/**
 * Bildschirm an lassen, solange etwas angesehen wird (Status): am Computer über den Hauptprozess (powerSaveBlocker –
 * Electron lässt die Wake-Lock-Abfrage der Seite nicht durch), im Browser Screen Wake Lock – dort fällt sie weg, sobald
 * der Tab im Hintergrund ist, und wird beim Zurückkommen neu geholt.
 */
const AWAKE = { on: false, lock: null };

function keepScreenAwake(on) {
  AWAKE.on = on;
  if (window.meshupWindow?.keepAwake) {
    window.meshupWindow.keepAwake(on);
    return;
  }
  if (!on) {
    AWAKE.lock?.release().catch(() => {});
    AWAKE.lock = null;
    return;
  }
  if (!navigator.wakeLock || AWAKE.lock) return;
  navigator.wakeLock
    .request('screen')
    .then((lock) => {
      AWAKE.lock = lock;
      lock.addEventListener('release', () => {
        if (AWAKE.lock === lock) AWAKE.lock = null;
      });
      if (!AWAKE.on) keepScreenAwake(false);
    })
    .catch(() => {});
}

document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && AWAKE.on && !AWAKE.lock && !window.meshupWindow) keepScreenAwake(true);
});

/** Ring mit Fortschritt um ein Profilbild (eigener Status unterwegs); --p geht nur über setProperty, nicht über style. */
function uploadRing(p, face) {
  const el = h('div', { class: 'story-ring upload', role: 'progressbar', 'aria-valuenow': String(Math.round(p * 100)), 'aria-valuemin': '0', 'aria-valuemax': '100' }, face);
  el.style.setProperty('--p', String(p));
  return el;
}

/** Neuer Status wie bei WhatsApp Web: Fotos & Videos, Text oder ein Bild aus der Zwischenablage. */
function statusAddMenu(anchor) {
  if (toggledShut('.menu.status-add-menu')) return;
  const menu = h(
    'div',
    { class: 'menu with-icons status-add-menu' },
    menuButton(t(canUse('storyVideo') ? 'photo_video_status' : 'photo_status'), 'gallery', () => photoStatus()),
    menuButton(t('text_status'), 'edit', () => textStatusDialog()),
    menuButton(t('paste_status'), 'paste', () => pasteStatus()),
  );
  // An der Zeile „Mein Status“ unter dem Bild, am „+“ oben darunter.
  const r = anchor.getBoundingClientRect();
  placeNear(menu, anchor.classList.contains('chat-row') ? { left: r.left + 40, width: 40, top: r.top, bottom: r.bottom - 6 } : anchor, false);
}

/** ⋮ in der Status-Übersicht: Status-Datenschutz. */
function statusMoreMenu(anchor) {
  if (toggledShut('.menu.status-more-menu')) return;
  placeNear(h('div', { class: 'menu with-icons status-more-menu' }, menuButton(t('status_privacy'), 'lock', () => storyPrivacyDialog(), false, 'storyPrivacy')), anchor, false);
}

/** Grenzen der gewählten Schriftgröße eines Textstatus relativ zur automatischen – wie Stories.TEXT_SCALE_MIN/MAX der App. */
const STORY_TEXT_SCALE_MIN = 0.5;
const STORY_TEXT_SCALE_MAX = 4;

/**
 * Textstatus wie in der App (TextStoryScreen): der Status in voller Größe im Rahmen des Betrachters statt in einem kleinen
 * Dialog – getippt wird direkt auf der Farbe, die Schrift ist so groß wie später im Status (automatisch nach Länge,
 * Maße wie fitTextStory) und wird kleiner, bevor etwas abgeschnitten würde. Oben ✕, die Schriftgröße (am Handy zwei
 * Finger – hier „A“ kleiner/größer, Strg+Mausrad bzw. Zwei-Finger-Geste; ab Stufe 61 geht sie als textScale mit), „T“ für
 * die nächste Schrift und die Palette für die nächste Farbe. Unten wer den Status sieht, „Auch als …-Status“ samt Hinweis
 * und der runde Senden-Knopf, sobald Text dasteht. Strg+Enter postet, Esc schließt.
 */
function textStatusDialog() {
  closeFloating();
  document.querySelector('.send-dialog')?.closeView?.();
  let bg = 0;
  let font = 0;
  // Gewünschte Größe; gezeigt und gesendet wird sie nur so groß, wie der Text auf die Fläche passt (shown).
  let scale = 1;
  let shown = 1;
  let net = !!S.storiesNet?.default;
  const canScale = canUse('storyTextScale');
  const field = h('textarea', { class: 'story-text-input', maxlength: '700', rows: '1', placeholder: t('type_status'), 'aria-label': t('type_status') });
  attachEmojiSuggest(field);
  const close = () => {
    document.removeEventListener('wheel', onWheel, { capture: true });
    resizer.disconnect();
    overlay.remove();
  };
  // Bild eingefügt (Strg+V): weiter als Foto-Status, der getippte Text wird zur Bildunterschrift.
  field.addEventListener('paste', (e) =>
    pasteStatusImage(e, (file) => {
      close();
      photoStatusDialog(file, { caption: MeshEmoticons.finishField(field).trim(), alsoNet: net });
    }),
  );
  // Unsichtbarer Zwilling des Felds: misst, wie hoch der Text bei einer Größe wird (ein Textfeld kennt die Höhe seines
  // Platzhalters nicht und lässt sich nicht senkrecht mittig setzen).
  const measure = h('div', { class: 'ts-measure', 'aria-hidden': 'true' });
  const body = h('div', { class: 'ts-body', onmousedown: (e) => { if (e.target === body) { e.preventDefault(); field.focus(); } } }, measure, field);
  const fontGlyph = h('span', { class: 'ts-glyph' }, 'T');
  const sizeBtn = (label, cls, factor) =>
    h(
      'button',
      { class: 'ste-round', title: canScale ? label : lockTitle('storyTextScale', label), 'aria-label': label, disabled: !canScale, onclick: () => zoom(factor) },
      h('span', { class: `ts-glyph ${cls}` }, 'A'),
    );
  const smaller = sizeBtn(t('text_smaller'), 'small', 1 / 1.15);
  const larger = sizeBtn(t('text_larger'), 'large', 1.15);
  const top = h(
    'div',
    { class: 'ts-top' },
    h('button', { class: 'ste-round', title: t('close'), 'aria-label': t('close'), onclick: () => close() }, icon('close')),
    h('span', { class: 'spacer' }),
    smaller,
    larger,
    h('button', { class: 'ste-round ts-font', title: t('font'), 'aria-label': t('font'), onclick: () => { font = (font + 1) % 3; apply(); field.focus(); } }, fontGlyph),
    h('button', { class: 'ste-round ts-color', title: t('status_background'), 'aria-label': t('status_background'), onclick: () => { bg = (bg + 1) % STORY_BACKGROUNDS.length; apply(); field.focus(); } }, icon('palette')),
  );
  const audience = h('div', { class: 'sd-audience' });
  const hint = h('div', { class: 'ts-net-hint' });
  const send = h('button', { class: 'ts-send', title: t('post'), 'aria-label': t('post'), onclick: () => post() }, icon('send'));
  const frame = h('div', { class: 'ts-frame' }, body, top, h('div', { class: 'ts-bottom' }, hint, h('div', { class: 'ts-row' }, audience, send)));
  const overlay = h('div', { class: 'send-dialog sd-status ts-dialog', role: 'dialog', 'aria-label': t('text_status') }, frame);
  overlay.closeView = close;

  function renderAudience() {
    const who = h(
      'button',
      { class: 'sd-pill', title: canUse('storyPrivacy') ? t('status_privacy') : lockTitle('storyPrivacy', t('status_privacy')), disabled: !canUse('storyPrivacy'), onclick: () => storyPrivacyDialog(() => overlay.isConnected && renderAudience()) },
      icon('status'),
      h('span', {}, storyPrivacyLabel()),
    );
    const sn = S.storiesNet;
    const alsoNet = sn
      ? h('button', { class: `sd-pill${net ? ' on' : ''}`, role: 'switch', 'aria-checked': String(net), onclick: () => { net = !net; renderAudience(); } }, icon(net ? 'check' : 'bridge'), h('span', {}, t('also_net_status', { name: sn.label })))
      : null;
    setChildren(audience, who, alsoNet);
    // Eingeschaltet steht darunter, dass im Netz dessen eigene Status-Privatsphäre gilt (wie NetStatusToggle in der App).
    hint.textContent = sn && net ? t('also_net_hint', { name: sn.label }) : '';
    hint.hidden = !(sn && net);
  }

  /** Größe, Rand und Höhe wie im Betrachter (fitTextStory) – auf die Breite des Rahmens umgerechnet. */
  function layout() {
    const width = frame.clientWidth;
    if (!width) return;
    const k = width / STORY_PHONE_WIDTH;
    const padV = 96 * k;
    const padH = 32 * k;
    body.style.padding = `${padV}px ${padH}px`;
    measure.style.left = measure.style.right = `${padH}px`;
    const sample = field.value || field.placeholder;
    // Eine leere letzte Zeile zählt im Feld mit, im Zwilling erst mit einem Zeichen darin.
    measure.textContent = sample.endsWith('\n') ? `${sample}​` : sample;
    const base = textStorySize(sample) * k;
    const room = frame.clientHeight - 2 * padV;
    const height = (s) => {
      measure.style.fontSize = `${base * s}px`;
      measure.style.lineHeight = `${base * s * 1.2}px`;
      return measure.offsetHeight;
    };
    let s = scale;
    if (height(s) > room + 1) {
      let low = Math.min(STORY_TEXT_SCALE_MIN, s);
      if (height(low) <= room + 1) {
        let high = s;
        for (let i = 0; i < 10; i++) {
          const mid = (low + high) / 2;
          if (height(mid) <= room + 1) low = mid;
          else high = mid;
        }
      }
      s = low;
    }
    shown = s;
    const needed = height(s);
    field.style.fontSize = measure.style.fontSize;
    field.style.lineHeight = measure.style.lineHeight;
    field.style.height = `${Math.min(needed, room)}px`;
    // Passt er selbst in der kleinsten Größe nicht: im Feld blättern statt abschneiden.
    field.style.overflowY = needed > room + 1 ? 'auto' : 'hidden';
    send.hidden = !field.value.trim();
    smaller.disabled = !canScale || shown <= STORY_TEXT_SCALE_MIN + 0.001;
    larger.disabled = !canScale || shown >= STORY_TEXT_SCALE_MAX - 0.001 || shown < scale - 0.001;
  }

  function apply() {
    const color = STORY_BACKGROUNDS[bg];
    frame.style.background = color;
    send.style.color = color;
    field.className = `story-text-input font-${font}`;
    measure.className = `ts-measure font-${font}`;
    // Der Knopf zeigt wie in der App die nächste Schrift.
    fontGlyph.className = `ts-glyph font-${(font + 1) % 3}`;
    layout();
  }

  /** Vom gezeigten Maßstab aus: Wer über den Rand hinaus vergrößert hat, wird beim Verkleinern sofort kleiner. */
  function zoom(factor) {
    if (!canScale || !Number.isFinite(factor) || factor <= 0) return;
    scale = Math.min(Math.max(shown * factor, STORY_TEXT_SCALE_MIN), STORY_TEXT_SCALE_MAX);
    layout();
  }

  async function post() {
    // Getippte Emoticons, die noch dastehen, werden vorher zu Emojis (emoticons.js).
    const value = MeshEmoticons.finishField(field).trim();
    if (!value) return field.focus();
    layout();
    const request = { text: value, background: STORY_BACKGROUNDS[bg], font, ...(canScale ? { textScale: Math.round(shown * 1000) / 1000 } : {}), ...(net && S.storiesNet ? { alsoNet: true } : {}) };
    close();
    try {
      await api.rpc('storyPost', request);
      toast(t('status_posted'));
      loadStories();
    } catch (e) {
      toast(errorText(e));
    }
    return undefined;
  }

  // Strg+Mausrad bzw. Zwei-Finger-Geste am Touchpad (kommt als Strg+Rad): Schriftgröße statt Seiten-Zoom.
  function onWheel(e) {
    if (!e.ctrlKey || !overlay.contains(e.target)) return;
    e.preventDefault();
    zoom(Math.exp(-e.deltaY * (e.deltaMode ? 0.05 : 0.0025)));
  }
  document.addEventListener('wheel', onWheel, { capture: true, passive: false });
  // Zwei Finger auf dem Touchscreen wie am Handy.
  const touches = new Map();
  let pinch = 0;
  const spread = () => {
    const [a, b] = [...touches.values()];
    return Math.hypot(a.x - b.x, a.y - b.y);
  };
  frame.addEventListener('pointerdown', (e) => {
    if (e.pointerType !== 'touch') return;
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (touches.size === 2) pinch = spread();
  });
  frame.addEventListener('pointermove', (e) => {
    if (!touches.has(e.pointerId)) return;
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (touches.size !== 2 || !pinch) return;
    const now = spread();
    if (now > 0 && Math.abs(now - pinch) > 2) {
      zoom(now / pinch);
      pinch = now;
    }
  });
  for (const type of ['pointerup', 'pointercancel']) {
    frame.addEventListener(type, (e) => {
      touches.delete(e.pointerId);
      pinch = 0;
    });
  }
  field.addEventListener('input', layout);
  overlay.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      // Nicht weiter an die Oberfläche darunter (die schlösse sonst Leiste oder Antwort).
      e.stopPropagation();
      close();
    } else if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      post();
    }
  });
  const resizer = new ResizeObserver(layout);
  overlayRoot().append(overlay);
  resizer.observe(frame);
  renderAudience();
  apply();
  field.focus();
  // Wer ihn sieht, frisch vom Handy (in der App lässt es sich inzwischen geändert haben).
  loadStoryPrivacy().then(() => overlay.isConnected && renderAudience());
}

async function photoStatus() {
  try {
    // Ab Stufe 18 auch Videos (wie in der App); mehrere werden je ein eigener Status.
    const kinds = canUse('storyVideo') ? /^(image|video)\// : /^image\//;
    const files = (await api.pickFiles({ media: true })).filter((f) => kinds.test(f.mime));
    if (files.length) openSendView({ items: files.map((f) => attachment(f)), status: true });
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Bild aus der Zwischenablage als Status („Einfügen“ neben Text und Foto): eine kopierte Bilddatei oder ein kopiertes Bild
 * (Bildschirmfoto, „Bild kopieren“ im Browser). Im Browser fragt er dabei ggf. um Erlaubnis.
 */
async function pasteStatus() {
  try {
    const file = await clipboardStatusImage();
    if (file) photoStatusDialog(file);
    else toast(t('paste_no_image'));
  } catch (e) {
    toast(errorText(e));
  }
}

/** Bild aus der Zwischenablage selbst (Desktop: auch kopierte Dateien) – null, wenn keins drin ist. */
async function clipboardStatusImage() {
  const clip = await api.clipboardFiles();
  const file = (clip.files || []).find((f) => /^image\//.test(f.mime));
  if (file) return file;
  if (!clip.image) return null;
  const data = new Uint8Array(clip.image);
  return { bytes: data, name: `${t('pasted_image')}.png`, size: data.length, mime: 'image/png', url: URL.createObjectURL(new Blob([data], { type: 'image/png' })) };
}

/**
 * Einfügen-Ereignis (Strg+V) mit einem Bild: ruft use(datei) und verhindert das normale Einfügen. Text wird wie gewohnt
 * eingefügt; liefert das Ereignis weder Text noch Datei (manches Bildschirmfoto), sieht er in der Zwischenablage selbst nach.
 */
function pasteStatusImage(e, use) {
  const images = Array.from(e.clipboardData?.files || []).filter((f) => /^image\//.test(f.type));
  const text = e.clipboardData?.getData('text/plain') || '';
  if (!images.length && text) return;
  e.preventDefault();
  e.stopPropagation();
  (async () => {
    const file = images.length ? (await fromFileList(images.slice(0, 1)))[0] : await clipboardStatusImage();
    if (file) use(file);
  })().catch((err) => toast(errorText(err)));
}

/** Strg+V in der Status-Übersicht (nicht in einem Eingabefeld, kein Dialog offen): eingefügtes Bild als Foto-Status. */
document.addEventListener('paste', (e) => {
  if (S.sideMode !== 'status' || !S.app?.connected) return;
  if (document.querySelector('.overlay:not(.leaving), .story-viewer')) return;
  const el = e.target;
  if (el instanceof Element && el.closest('input, textarea, [contenteditable="true"], [contenteditable=""]')) return;
  pasteStatusImage(e, (file) => photoStatusDialog(file));
});

/**
 * Ziehen & Ablegen in der Status-Übersicht (wie Strg+V): Fotos bzw. Videos auf die Liste ziehen – oder auf die leere Seite
 * daneben, solange dort kein Chat offen ist (der nimmt Dateien weiter selbst, media.js wireDrop) – öffnet die Ansicht
 * „neuer Status“ wie „Fotos & Videos“, mehrere werden je ein eigener Status. Ohne das öffnete der Browser die Datei
 * an Stelle von MeshUp.
 */
function statusDropZone(target) {
  if (S.sideMode !== 'status' || !S.app?.connected || !(target instanceof Element)) return null;
  if (document.querySelector('.overlay:not(.leaving), .story-viewer')) return null;
  return target.closest('#sidebar') || (!S.open && target.closest('#conversation')) || null;
}

function statusDropHint(zone) {
  for (const el of document.querySelectorAll('.status-drop-hint')) if (el.parentElement !== zone) el.remove();
  if (zone && !zone.querySelector(':scope > .status-drop-hint')) {
    zone.append(h('div', { class: 'drop-hint status-drop-hint' }, h('div', {}, icon('gallery'), t(canUse('storyVideo') ? 'drop_status' : 'drop_status_photo'))));
  }
}

document.addEventListener('dragover', (e) => {
  if (!e.dataTransfer?.types?.includes('Files')) return;
  const zone = statusDropZone(e.target);
  statusDropHint(zone);
  if (!zone) return;
  e.preventDefault();
  e.dataTransfer.dropEffect = 'copy';
});
// Aus dem Fenster hinaus gezogen (kein Element mehr darunter): Hinweis weg.
document.addEventListener('dragleave', (e) => {
  if (!e.relatedTarget) statusDropHint(null);
});
document.addEventListener('drop', (e) => {
  statusDropHint(null);
  const zone = statusDropZone(e.target);
  if (!zone || !e.dataTransfer?.files?.length) return;
  e.preventDefault();
  // Ab Stufe 18 auch Videos (wie photoStatus).
  const kinds = canUse('storyVideo') ? /^(image|video)\// : /^image\//;
  const media = Array.from(e.dataTransfer.files).filter((f) => kinds.test(f.type));
  if (!media.length) {
    toast(t(canUse('storyVideo') ? 'drop_status_none' : 'drop_status_none_photo'));
    return;
  }
  fromFileList(media)
    .then((files) => {
      if (files.length) openSendView({ items: files.map((f) => attachment(f)), status: true });
    })
    .catch((err) => toast(errorText(err)));
});

/**
 * Foto- bzw. Video-Status für die gewählte Datei f (getrennt von der Auswahl – so auch im Test ohne Dateidialog) in der
 * Ansicht wie bei WhatsApp Web (sendview.js): zuschneiden, Bildunterschrift, weitere hinzufügen, wer ihn sieht. Ein
 * eingefügtes Bild (Strg+V) ersetzt das gezeigte; Bildunterschrift und Schalter bleiben.
 */
function photoStatusDialog(f, { caption = '', alsoNet } = {}) {
  openSendView({ items: [{ ...attachment(f), caption }], status: true, alsoNet });
}

/**
 * Foto bzw. Video aus dem Chat als eigener Status (Rechtsklick „Als Status posten“, wie in der App): Die Datei kommt vom
 * Handy in dieselbe Ansicht wie bei „Fotos & Videos“ – zuschneiden, kürzen, Bildunterschrift, wer ihn sieht. Die Nachricht
 * bleibt, wie sie ist; ihre Bildunterschrift geht nicht mit.
 */
async function messageStatus(m) {
  const kind = MeshStoryMedia.fromMessage(m);
  if (!kind) return;
  try {
    let file;
    if (m.kind === KIND.IMAGE) {
      const bytes = await mediaBytes(m.id, { message: m.id });
      file = { bytes, name: `MeshUp_${stamp(m.time)}.jpg`, size: bytes.length, mime: 'image/jpeg', url: URL.createObjectURL(new Blob([bytes], { type: 'image/jpeg' })) };
    } else {
      // Videos können groß sein: Bescheid, dass es kurz dauert (Fortschritt wie beim Abspielen, onTransfer).
      if (kind === 'video') toast(t('status_from_chat_loading'));
      const local = await api.mediaLocal({ message: m.id }, m.file.name || 'file');
      if (!local) throw new Error(t('photo_unavailable'));
      file = { ...local, name: m.file.name || local.name, mime: m.file.mime || local.mime };
    }
    photoStatusDialog(file);
  } catch (e) {
    toast(errorText(e));
  }
}

/** Automatische Schriftgröße eines Textstatus nach Länge – wie textStorySize in der App (sp). */
function textStorySize(text) {
  const n = text.length;
  if (n <= 40) return 38;
  if (n <= 120) return 30;
  return n <= 300 ? 24 : 19;
}

/**
 * Textstatus wie am Handy (TextStoryLayout in der App): automatische Größe nach Länge mal der dort per Pinch gewählten
 * ([textScale]; ältere Handys schicken keine, dann 1), Zeilenhöhe 1,2, Rand 32 links und rechts, oben und unten 96 frei
 * für Balken, Kopf und Antwortfeld (die über dem Status liegen) – alles auf die Breite des Rahmens umgerechnet, so
 * bricht der Text um wie auf einem Handy. Passt er nicht auf die Fläche, wird er kleiner statt abgeschnitten
 * (höchstens bis zur Hälfte), wie im Betrachter am Handy. Steht darunter noch etwas (die Linkvorschau), bekommt der Text
 * nur die Fläche, die übrig bleibt.
 */
function fitTextStory(el, textScale) {
  const width = el.clientWidth;
  if (!width) return;
  const k = width / STORY_PHONE_WIDTH;
  const padV = 96 * k;
  el.style.padding = `${padV}px ${32 * k}px`;
  const base = textStorySize(el.textContent) * k;
  const wanted = Number.isFinite(textScale) && textScale > 0 ? Math.min(Math.max(textScale, 0.5), 4) : 1;
  const content = el.firstElementChild || el;
  // Linkvorschau darunter (eigene Schriftgröße, wächst nicht mit): nimmt dem Text samt Abstand Platz weg.
  const below = [...el.children].slice(1).reduce((n, c) => n + c.offsetHeight, 0);
  const gap = below ? parseFloat(getComputedStyle(el).rowGap) || 0 : 0;
  const fits = (scale) => {
    el.style.fontSize = `${base * scale}px`;
    el.style.lineHeight = `${base * scale * 1.2}px`;
    // Gegen die Fläche innerhalb des Rands: Was oben oder unten hineinragte, läge unter Balken, Kopf oder Antwortfeld.
    const height = content === el ? el.scrollHeight - 2 * padV : content.offsetHeight + below + gap;
    return height <= el.clientHeight - 2 * padV + 1 && el.scrollWidth <= el.clientWidth + 1;
  };
  if (fits(wanted)) return;
  let low = Math.min(0.5, wanted);
  if (!fits(low)) return;
  let high = wanted;
  for (let i = 0; i < 10; i++) {
    const mid = (low + high) / 2;
    if (fits(mid)) low = mid;
    else high = mid;
  }
  fits(low);
}

// Eigene Status, die ich in diesem Fenster schon im Betrachter hatte: bis zu welchem (created). Wie OwnStorySeen in der
// App nur hier gemerkt – „viewed“ bleibt bei eigenen wahr (Ring und Abgleich zählen sie nie als neu).
const OWN_STORY_SEEN = 'storyOwnSeenUpTo';

function ownStorySeenUpTo() {
  try {
    return Number(localStorage.getItem(OWN_STORY_SEEN)) || 0;
  } catch {
    return 0;
  }
}

function noteOwnStorySeen(created) {
  try {
    if (created > ownStorySeenUpTo()) localStorage.setItem(OWN_STORY_SEEN, String(created));
  } catch {
    // ohne Speicher (privates Fenster): beginnt wie früher vorn
  }
}

/**
 * Betrachter wie in der App: Balken oben, Klick links/rechts zurück/weiter, Halten pausiert. Bei Video-Status das
 * Lautsprecher-Symbol (Klick bzw. Taste M, gemerkt – storymedia.js), bei jedem Status „Speichern“. Links im Text und in
 * Bildunterschriften sind anklickbar wie im Chat, die Linkvorschau steht als Karte unter dem Text bzw. über der
 * Bildunterschrift; ein Klick öffnet den Link statt zu blättern, und der Status hält an, bis das Fenster wieder vorn ist.
 * Bei fremden Status führen Avatar und Name in den Chat mit dem Verfasser, dazu das Menü ⋮ mit „Chat öffnen“ und
 * Stummschalten – solange Menü, Rückfrage oder die Suche nach dem Chat laufen, hält der Status an (wie in der App).
 */
function openStoryViewer(authorKey, storyId = null) {
  closeFloating();
  // Status mit Ton: ein Video im Chat hält an (video.js).
  pauseVideos();
  const all = (S.stories || []).filter((a) => a.stories.length);
  // Stummgeschaltete laufen nicht automatisch nach den anderen; selbst geöffnet, zeigt der Betrachter nur diesen Kontakt.
  // Ebenso gezielt aus dem Zitat einer Antwort ([storyId]): nach dem letzten Status dieses Kontakts zurück in den Chat.
  const start = all.find((a) => a.key === authorKey);
  const authors = start?.muted || storyId ? [start].filter(Boolean) : all.filter((a) => !a.muted);
  let ai = authors.findIndex((a) => a.key === authorKey);
  if (ai < 0) return;
  // Beim ersten ungesehenen – bei eigenen beim ersten, den ich hier noch nicht hatte (ownStorySeenUpTo, wie in der App).
  const unseen = authors[ai].mine ? (s) => s.created > ownStorySeenUpTo() : (s) => !s.viewed;
  let si = Math.max(0, authors[ai].stories.findIndex(unseen));
  const wanted = storyId ? authors[ai].stories.findIndex((s) => s.id === storyId) : -1;
  if (wanted >= 0) si = wanted;
  let timer = null;
  let started = 0;
  let elapsed = 0;
  let length = STORY_SHOW_MS;
  let paused = false;
  // Geschlossen: Nichts darf mehr abspielen – ein Video, das erst danach vom Handy kommt, oder „Pause aus“ beim Verlassen
  // des Antwortfelds spielten sonst unsichtbar im Hintergrund weiter.
  let closed = false;
  // Foto bzw. Video kommt noch vom Handy oder ließ sich nicht laden (storyFailed): Die Zeit steht still.
  let loading = false;
  // Wann „Erneut versuchen“ zuletzt geklickt wurde: Der zweite Klick eines Doppelklicks trifft schon die Bühne.
  let retriedAt = -Infinity;
  // Was den Status sonst noch anhält, wie in der App: das Menü ⋮, die Rückfrage „Stummschalten?“ und die Suche nach dem
  // Chat zum Status (Grund → Element). Mit Element gilt es, bis das Element weg ist – Menü und Rückfrage gehen auch per
  // Escape oder Klick daneben, tick sieht nach. Lief der Status vorher, läuft er danach weiter.
  const holds = new Map();
  let resumeAfterHolds = false;
  // Druck auf die Bühne, der nichts bewirkt: Während etwas hält, schließt er nur (etwa das Menü), auf „Erneut versuchen“ und
  // während des Ladens gilt er nicht dem Status – sonst spränge der weiter.
  let dismissing = false;
  const bars = h('div', { class: 'sv-bars' });
  const head = h('div', { class: 'sv-head' });
  const stage = h('div', { class: 'sv-stage' });
  const foot = h('div', { class: 'sv-foot' });
  // Das Medium füllt den ganzen Rahmen, Balken, Kopf und Fuß liegen darüber (style.css).
  const frame = h('div', { class: 'sv-frame' }, bars, head, stage, foot);
  // Pfeile links und rechts neben dem Rahmen wie bei WhatsApp Web: voriger bzw. nächster Status, über Kontakte hinweg wie
  // die Pfeiltasten. Ist daneben kein Platz, liegen sie über dem Rand des Rahmens (style.css).
  const navPrev = h('button', { class: 'sv-nav prev', type: 'button', title: t('previous'), 'aria-label': t('previous'), onclick: () => navigate(-1) }, icon('left'));
  const navNext = h('button', { class: 'sv-nav next', type: 'button', title: t('next'), 'aria-label': t('next'), onclick: () => navigate(1) }, icon('right'));
  const overlay = h('div', { class: 'story-viewer' }, frame, navPrev, navNext);
  // Ton der Video-Status: eigene Wahl (gemerkt, bis man wieder umschaltet oder auf automatisch zurückstellt), sonst mit Ton.
  const storage = () => localStorage;
  let soundChoice = MeshStoryMedia.loadSound(storage);
  const sound = h('button', { class: 'icon-btn sv-sound', 'aria-keyshortcuts': 'M', onclick: () => toggleSound() });
  const save = h('button', { class: 'icon-btn sv-save', title: t('save'), 'aria-label': t('save'), onclick: () => saveStory(authors[ai].stories[si]) }, icon('download'));
  // Ändert sich die Fenstergröße, passt sich der Textstatus an (der Rahmen wächst und schrumpft mit dem Fenster).
  const resized = new ResizeObserver(() => {
    const text = stage.querySelector('.sv-text');
    if (text) fitTextStory(text, authors[ai]?.stories[si]?.textScale);
  });

  // Link geöffnet: angehalten, bis das Fenster wieder den Fokus hat (der Browser ist vorn).
  let awayForLink = false;
  function openLink(url) {
    api.openExternal(url);
    setPaused(true);
    awayForLink = true;
    // Bleibt das Fenster vorn (kein Browser, Tab im Hintergrund), läuft der Status gleich weiter.
    setTimeout(() => {
      if (document.hasFocus() && !document.hidden) resumeAfterLink();
    }, 1500);
  }
  function resumeAfterLink() {
    if (!awayForLink) return;
    awayForLink = false;
    if (overlay.isConnected) setPaused(false);
  }
  const onFocus = () => resumeAfterLink();

  function close() {
    closed = true;
    keepScreenAwake(false);
    window.removeEventListener('focus', onFocus);
    resized.disconnect();
    clearInterval(timer);
    stopVideos();
    document.querySelector('.menu.sv-menu')?.remove();
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
    loadStories();
  }

  function onKey(e) {
    // Menü ⋮ offen: Pfeiltasten, Pos1 und Ende wählen darin, Escape bzw. Tab schließt nur das Menü.
    const menu = document.querySelector('.menu.sv-menu:not(.leaving)');
    if (menu) {
      if (onMenuKey(e, menu)) {
        e.preventDefault();
        e.stopPropagation();
      }
      return;
    }
    // Rückfrage über dem Status (Löschen, Stummschalten): Escape gilt ihr (app.js), Pfeiltasten blättern nicht dahinter.
    if (document.querySelector('.story-viewer ~ .overlay:not(.leaving)')) return;
    if (e.target?.tagName === 'INPUT') {
      if (e.key === 'Escape') close();
      return;
    }
    if (e.key === 'Escape') close();
    else if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && holds.size) {
      // Angehalten, etwa während der Chat zum Status gesucht wird: nicht weiterblättern.
    } else if (e.key === 'ArrowLeft') step(-1);
    else if (e.key === 'ArrowRight') step(1);
    else if ((e.key === 'm' || e.key === 'M') && !e.ctrlKey && !e.metaKey && !e.altKey && authors[ai]?.stories[si]?.kind === STORY_KIND.VIDEO) {
      // M schaltet den Ton um (gemerkt).
      toggleSound();
    } else return;
    e.preventDefault();
    e.stopPropagation();
  }

  function step(d) {
    const list = authors[ai].stories;
    if (si + d >= 0 && si + d < list.length) {
      si += d;
    } else if (ai + d >= 0 && ai + d < authors.length) {
      ai += d;
      si = d > 0 ? 0 : authors[ai].stories.length - 1;
    } else if (d > 0) {
      close();
      return;
    } else {
      si = 0;
    }
    show();
  }

  /** Pfeil neben dem Rahmen: wie die Pfeiltasten – solange etwas hält (Menü, Suche nach dem Chat), schließt der Klick nur. */
  function navigate(d) {
    if (!holds.size) step(d);
  }

  /** Abschnitt [i] der Zeitleiste angeklickt: zu diesem Status des Kontakts (der gezeigte beginnt von vorn). */
  function jump(i) {
    if (holds.size || !authors[ai]?.stories[i]) return;
    si = i;
    show();
  }

  function tick() {
    releaseClosed();
    if (paused || loading) return;
    const now = performance.now();
    const video = stage.querySelector('video');
    const p = video && video.duration ? video.currentTime / video.duration : (elapsed + (now - started)) / length;
    const fill = bars.querySelector('.on i');
    if (fill) fill.style.width = `${Math.min(100, p * 100)}%`;
    if (!video && p >= 1) step(1);
  }

  /** Symbol nach dem Ton des Videos (lädt es noch: nach der Wahl). */
  function paintSound() {
    const video = stage.querySelector('video');
    const muted = video ? video.muted : MeshStoryMedia.startMuted(soundChoice);
    const label = t(muted ? 'status_sound_on' : 'status_sound_off');
    sound.replaceChildren(icon(muted ? 'muted' : 'volume'));
    sound.title = `${label} (M)`;
    sound.setAttribute('aria-label', label);
    sound.setAttribute('aria-pressed', String(muted));
  }

  /**
   * Ton aus bzw. an – gemerkt für alle Video-Status, auch nach einem Neustart. Einen Klingelmodus gibt es am Computer nicht:
   * ohne Wahl mit Ton (sperrt der Browser Ton ohne Klick, stumm, siehe playVideo); die frühere Automatik entfällt.
   */
  function toggleSound() {
    const video = stage.querySelector('video');
    const shown = video ? video.muted : MeshStoryMedia.startMuted(soundChoice);
    soundChoice = !shown;
    MeshStoryMedia.saveSound(storage, soundChoice);
    if (video) {
      video.muted = soundChoice;
      if (!soundChoice && !paused && video.paused && !closed && video.isConnected) video.play().catch(() => {});
    }
    paintSound();
  }

  /** Abspielen mit dem gewählten Ton; sperrt der Browser Ton ohne Klick (Autoplay), stumm – ein Klick aufs Symbol schaltet ihn ein. */
  function playVideo(video) {
    if (closed || !video.isConnected) return;
    video.muted = MeshStoryMedia.startMuted(soundChoice);
    paintSound();
    video.play().catch((e) => {
      if (video.muted || e?.name !== 'NotAllowedError' || !video.isConnected) return;
      video.muted = true;
      paintSound();
      video.play().catch(() => {});
    });
  }

  /**
   * Status als Datei ablegen – Foto und Video wie zum Anzeigen geladen, Textstatus als PNG. Der Verfasser erfährt nichts.
   * Pausiert solange, wie ein Menü.
   */
  async function saveStory(s) {
    const resume = !paused;
    setPaused(true);
    try {
      const name = MeshStoryMedia.fileName(s.kind, s.created);
      let saved;
      if (s.kind === STORY_KIND.VIDEO) {
        // Dieselbe Datei wie zum Abspielen (meist schon im Zwischenspeicher), nur unter dem Namen wie in der App.
        saved = await api.saveFile({ story: s.id }, name, storyVideoName(s));
      } else if (s.kind === STORY_KIND.IMAGE) {
        const r = await api.rpc('storyMedia', { story: s.id });
        saved = await api.saveBytes(new Uint8Array(await b64ToBlob(r.data, r.mime).arrayBuffer()), name);
      } else {
        saved = await api.saveBytes(await textStoryImage(s), name);
      }
      if (saved) toast(t('saved_to', { path: saved }));
    } catch (e) {
      toast(errorText(e));
    } finally {
      if (resume && overlay.isConnected && authors[ai]?.stories[si] === s) setPaused(false);
    }
  }

  function setPaused(v) {
    if (paused === v) return;
    paused = v;
    const video = stage.querySelector('video');
    if (v) {
      if (!loading) elapsed += performance.now() - started;
      video?.pause();
    } else {
      started = performance.now();
      if (!closed && video?.isConnected) video.play().catch(() => {});
    }
  }

  /** Anhalten aus Grund [reason] – mit [el] (Menü, Dialog), bis es weg ist, sonst bis release(reason). */
  function hold(reason, el = null) {
    if (!holds.size) resumeAfterHolds = !paused;
    holds.set(reason, el);
    setPaused(true);
  }

  function release(reason) {
    if (!holds.delete(reason) || holds.size) return;
    if (resumeAfterHolds && overlay.isConnected) setPaused(false);
  }

  /** Menü bzw. Rückfrage zu (auch per Escape oder Klick daneben, ausgeblendet oder weg): deren Halt endet. */
  function releaseClosed() {
    for (const [reason, el] of holds) if (el && (!el.isConnected || el.classList.contains('leaving'))) release(reason);
  }

  /**
   * Menü ⋮ eines Status wie in der App: ab Stufe 23 „In Chat teilen“ und „Weiterleiten“ (storyWays), bei fremden
   * „Chat öffnen“ (wenn es einen Weg gibt – MeshStoryMedia.chatWay) und
   * Stummschalten bzw. Stummschaltung aufheben (mit Rückfrage). Solange es offen ist, hält der Status an. Per Tastatur
   * geöffnet: Fokus auf dem ersten Eintrag, sonst aufs Menü (die Pfeiltasten gehen trotzdem – onMenuKey).
   */
  function openMoreMenu(button, a, s, keyboard) {
    if (toggledShut('.menu.sv-menu')) return;
    const item = (action, label, iconName, fn) =>
      h(
        'button',
        {
          role: 'menuitem',
          'data-action': action,
          onclick: () => {
            // Erst den nächsten Halt setzen, dann schließen – sonst liefe der Status dazwischen kurz weiter.
            fn();
            closeFloating();
          },
        },
        icon(iconName),
        h('span', {}, label),
      );
    const ways = storyWays(a, s);
    const menu = h(
      'div',
      { class: 'menu with-icons sv-menu', role: 'menu', tabindex: '-1', 'aria-label': t('menu') },
      // Stufe 23 wie in der App: in Chats teilen (nur MeshUp-Status) bzw. als Foto oder Video weiterleiten (fremde nur ohne noSave).
      ways.share ? item('share', t('status_share'), 'status', () => shareStory(a, s, true)) : null,
      ways.forward ? item('forward', t('forward'), 'forward', () => shareStory(a, s, false)) : null,
      !a.mine && MeshStoryMedia.chatWay(a, s, canUse('storyChat')) ? item('chat', t('status_open_chat'), 'chat', () => openAuthorChat(a, s)) : null,
      a.mine ? null : item(a.muted ? 'unmute' : 'mute', t(a.muted ? 'unmute_status' : 'mute_status'), a.muted ? 'bell' : 'muted', () => muteAuthor(a)),
    );
    placeNear(menu, button, false);
    hold('menu', menu);
    const first = menu.querySelector('button');
    (keyboard && first ? first : menu).focus({ preventScroll: true });
  }

  /** Tasten im Menü ⋮ (wie onChatMenuKey in chatmenu.js); true = erledigt. Escape bzw. Tab: zu, Fokus zurück auf ⋮. */
  function onMenuKey(e, menu) {
    if (e.key === 'Escape' || e.key === 'Tab') {
      closeFloating();
      head.querySelector('.sv-more')?.focus({ preventScroll: true });
      return true;
    }
    const items = [...menu.querySelectorAll('button:not([disabled])')];
    if (!items.length) return false;
    const i = items.indexOf(document.activeElement);
    let next = null;
    if (e.key === 'ArrowDown') next = items[(i + 1) % items.length];
    else if (e.key === 'ArrowUp') next = items[i <= 0 ? items.length - 1 : i - 1];
    else if (e.key === 'Home') next = items[0];
    else if (e.key === 'End') next = items[items.length - 1];
    if (!next) return false;
    next.focus();
    return true;
  }

  /** Teilen bzw. Weiterleiten möglich (Stufe 23)? Teilen nur MeshUp-Status, Weiterleiten eigene und fremde ohne noSave. */
  function storyWays(a, s) {
    const can = canUse('storyShare');
    return { share: can && !s.network, forward: can && (a.mine || !s.noSave) };
  }

  /** In Chats teilen bzw. weiterleiten (storyTargetsDialog in actions.js) – solange die Auswahl offen ist, hält der Status an. */
  function shareStory(a, s, share) {
    hold('share', storyTargetsDialog(s, share, a.mine));
  }

  /** Stummschalten bzw. aufheben wie in der App: mit Rückfrage, solange hält der Status an; danach gilt es im Menü. */
  function muteAuthor(a) {
    hold('mute', muteStoryDialog(a, (muted) => (a.muted = muted)));
  }

  /**
   * Avatar und Name bzw. „Chat öffnen“: zum Chat mit dem Verfasser wie in der App (MeshStoryMedia.chatWay) – ab Stufe 20
   * sucht das Handy ihn bzw. legt ihn an („storyChat“, bei Status aus einem anderen Netz der Einzelchat dort), ältere
   * Handys bei MeshUp-Kontakten über „startChat“. So lange hält der Status an (nach 250 ms dreht rechts davon ein Kreis);
   * dann schließt der Betrachter und der Chat geht auf. Scheitert es: Hinweis, der Status läuft weiter. Ist der Betrachter
   * inzwischen zu (Escape), bleibt es dabei.
   */
  async function openAuthorChat(a, s) {
    const way = MeshStoryMedia.chatWay(a, s, canUse('storyChat'));
    if (!way || holds.has('chat')) return;
    hold('chat');
    const author = head.querySelector('button.sv-author');
    const spin = h('div', { class: 'spinner small', 'aria-hidden': 'true' });
    author?.setAttribute('aria-busy', 'true');
    author?.append(spin);
    try {
      const r = way === 'storyChat' ? await api.rpc('storyChat', { story: s.id }) : await api.rpc('startChat', { key: a.key });
      if (!overlay.isConnected) return;
      if (!r?.chat) throw new Error('ohne Chat');
      close();
      S.sideMode = 'chats';
      renderSidebar();
      openChat(r.chat);
    } catch {
      if (overlay.isConnected) toast(t('status_open_chat_failed'));
    } finally {
      spin.remove();
      author?.removeAttribute('aria-busy');
      release('chat');
    }
  }

  /**
   * Foto-Status: Bis das Bild vom Handy da ist, steht die Zeit still und ein Ladekreis da – sonst liefe der Status
   * ab, bevor man ihn sieht. Dauert es länger als STORY_SLOW_MS, sagt ein Hinweis darunter, dass das Handy noch lädt;
   * schlägt es fehl, gibt es „Erneut versuchen“.
   */
  function showStoryImage(s) {
    loading = true;
    const still = () => authors[ai]?.stories[si] === s;
    const wait = h('div', { class: 'v-msg sv-wait' }, h('div', { class: 'spinner' }));
    stage.replaceChildren(wait);
    const slow = setTimeout(() => {
      if (still() && loading) wait.append(h('span', {}, t('status_loading_slow')));
    }, STORY_SLOW_MS);
    loadStoryMedia(s)
      .then((url) => {
        clearTimeout(slow);
        if (!still()) return;
        const img = h('img', { alt: '' });
        img.src = url;
        stage.replaceChildren(img);
        loading = false;
        started = performance.now();
      })
      .catch(() => {
        clearTimeout(slow);
        if (still()) stage.replaceChildren(storyFailed(icon('image'), t('status_load_failed'), () => showStoryImage(s)));
      });
  }

  /** Hinweis statt des Mediums, mit „Erneut versuchen“ (die Zeit bleibt stehen). */
  function storyFailed(sym, text, retry) {
    loading = true;
    return h(
      'div',
      { class: 'v-msg sv-wait' },
      sym,
      h('span', {}, text),
      h(
        'button',
        {
          class: 'pill',
          onclick: (e) => {
            e.stopPropagation();
            retriedAt = performance.now();
            retry();
          },
        },
        icon('replay'),
        t('retry_load'),
      ),
    );
  }

  /** Das nächste Foto schon holen, damit es beim Weiterblättern gleich dasteht. */
  function preloadNext() {
    const a = authors[ai];
    const next = a?.stories[si + 1] || authors[ai + 1]?.stories[0];
    if (next?.kind === STORY_KIND.IMAGE) loadStoryMedia(next).catch(() => {});
  }

  /** Alle Videos des Betrachters anhalten und entladen (ohne Quelle lädt und spielt nichts mehr, auch losgelöst). */
  function stopVideos() {
    for (const v of overlay.querySelectorAll('video')) {
      v.pause();
      v.removeAttribute('src');
      v.load();
    }
  }

  function show() {
    clearInterval(timer);
    stopVideos();
    const a = authors[ai];
    const s = a.stories[si];
    if (a.mine) noteOwnStorySeen(s.created);
    elapsed = 0;
    started = performance.now();
    // Hält noch etwas an (Menü, Rückfrage, Suche nach dem Chat), läuft auch der nächste erst danach.
    paused = holds.size > 0;
    loading = false;
    length = STORY_SHOW_MS;
    // Jeder Abschnitt der Zeitleiste ist ein Knopf: Ein Klick springt zu diesem Status des Kontakts.
    bars.replaceChildren(
      ...a.stories.map((x, i) => {
        const label = t('status_n_of', { n: i + 1, count: a.stories.length });
        return h(
          'button',
          { class: `sv-seg${i < si ? ' done' : i === si ? ' on' : ''}`, type: 'button', title: label, 'aria-label': label, 'aria-current': i === si ? 'true' : null, onclick: () => jump(i) },
          h('span', {}, h('i')),
        );
      }),
    );
    // Vor dem ersten Status gibt es nichts – der Pfeil zurück fehlt dort (wie bei WhatsApp Web).
    navPrev.hidden = ai === 0 && si === 0;
    const who = [
      avatar(a.mine ? S.profile?.avatarId : a.avatarId, 40, a.name, a.key),
      h(
        'div',
        { class: 'sv-who' },
        h('b', {}, a.mine ? t('my_status') : a.name),
        // Stufe 12: Status aus einem anderen Netz mit Plakette, eigene, die auch dorthin gingen, mit „Auch bei …“; eigene, die
        // im Netz selbst gepostet wurden (status.own, etwa am Handy in WhatsApp), mit „In … gepostet“ – bei zwei eigenen
        // Logins des Netzes mit der Nummer (netAccount, „· …2414“).
        h(
          'span',
          {},
          chatTime(s.created),
          s.network && !a.mine ? netBadge(s) : null,
          a.mine && s.network ? ` · ${t('posted_in_network', { name: s.netLabel || s.network })}${s.netAccount ? ` · ${s.netAccount}` : ''}` : null,
          a.mine && !s.network && s.alsoNet ? ` · ${t('also_on_network', { name: S.storiesNet?.label || t('network') })}` : null,
        ),
      ),
    ];
    // Avatar und Name eines fremden Status führen in den Chat mit dem Verfasser (wie in der App) – Klick bzw. Tab und Enter.
    // Ohne Weg dorthin (eigener Status, Status aus einem anderen Netz auf einem älteren Handy) nur Anzeige.
    const author = MeshStoryMedia.chatWay(a, s, canUse('storyChat'))
      ? h('button', { class: 'sv-author', type: 'button', title: t('status_open_chat'), onclick: () => openAuthorChat(a, s) }, who)
      : h('div', { class: 'sv-author' }, who);
    // replaceChildren machte aus null den Text „null“ – leere Plätze vorher herausnehmen.
    head.replaceChildren(
      ...[
        author,
        s.kind === STORY_KIND.VIDEO ? sound : null,
        // Speichern: eigene immer, fremde nur, wenn der Verfasser es erlaubt (noSave, „Status-Datenschutz“ am Handy).
        a.mine || !s.noSave ? save : null,
        a.mine ? h('button', { class: 'icon-btn', title: t('delete'), onclick: () => deleteStory(s) }, icon('delete')) : null,
        // Menü ⋮ wie in der App: teilen und weiterleiten, bei fremden auch „Chat öffnen“, Stummschalten bzw. aufheben.
        a.mine && !storyWays(a, s).share && !storyWays(a, s).forward
          ? null
          : h(
              'button',
              {
                class: 'icon-btn sv-more',
                title: t('menu'),
                'aria-label': t('menu'),
                'aria-haspopup': 'menu',
                onclick: (e) => {
                  // Sonst schlösse der Klick (app.js) das eben geöffnete Menü gleich wieder.
                  e.stopPropagation();
                  openMoreMenu(e.currentTarget, a, s, e.detail === 0);
                },
              },
              icon('more'),
            ),
        h('button', { class: 'icon-btn', title: t('close'), onclick: close }, icon('close')),
      ].filter(Boolean),
    );
    if (s.kind === STORY_KIND.VIDEO) paintSound();
    // Lesbar auf jedem Hintergrund (wie StoryChrome in der App): über Fotos und Videos weiß mit Verlauf und Schatten,
    // auf Textstatus in kräftigen Farben mit schwächerem Verlauf, auf hellen Textstatus dunkel ohne Verlauf.
    const onLight = s.kind === STORY_KIND.TEXT && MeshStoryMedia.isLightBackground(s.background);
    frame.classList.toggle('sv-on-light', onLight);
    frame.classList.toggle('sv-on-color', s.kind === STORY_KIND.TEXT && !onLight);
    // Bildunterschrift unten über dem Antwortfeld bzw. den Aufrufen – das Medium reicht bis unter den Fuß. Links darin
    // anklickbar wie im Chat, die Linkvorschau (ältere Handys schicken keine) darüber.
    const caption = s.kind !== STORY_KIND.TEXT && s.text ? h('div', { class: 'sv-caption' }, MeshTextFormat.render(s.text, { compact: true, links: MeshLinks.findLinks })) : null;
    // Über einem Foto bzw. Video verdeckt sie das Bild: „×“ blendet sie aus, bis der Status das nächste Mal gezeigt wird.
    const linkCard = s.kind !== STORY_KIND.TEXT ? storyLinkEl(s, null, true) : null;
    if (s.kind === STORY_KIND.TEXT) {
      // Ein Kind für das Raster: sonst stünde jedes formatierte Stück (etwa *fett*) in einer eigenen Zeile. Die
      // Linkvorschau steht als zweites darunter.
      const text = h(
        'div',
        { class: `sv-text font-${s.font}${onLight ? ' on-light' : ''}`, style: { background: s.background } },
        h('span', {}, MeshTextFormat.render(s.text || '', { compact: true, links: MeshLinks.findLinks })),
        storyLinkEl(s, () => fitTextStory(text, s.textScale)),
      );
      stage.replaceChildren(text);
      fitTextStory(text, s.textScale);
    } else if (s.kind === STORY_KIND.IMAGE) {
      showStoryImage(s);
    } else {
      loading = true;
      const wait = h('div', { class: 'v-msg' }, h('div', { class: 'spinner' }));
      stage.replaceChildren(wait);
      api.mediaFile({ story: s.id }, storyVideoName(s))
        .then(({ url }) => {
          if (closed || authors[ai]?.stories[si] !== s || !stage.isConnected) return;
          const v = h('video', { src: url, playsinline: true });
          v.onended = () => step(1);
          stage.replaceChildren(v);
          loading = false;
          started = performance.now();
          if (paused) {
            // Menü, Rückfrage, Antwortfeld oder die Suche nach dem Chat halten an: Es spielt erst danach (setPaused).
            v.muted = MeshStoryMedia.startMuted(soundChoice);
            paintSound();
            return;
          }
          playVideo(v);
        })
        .catch((e) => {
          if (authors[ai]?.stories[si] === s) stage.replaceChildren(storyFailed(icon('video'), errorText(e), () => show()));
        });
    }
    preloadNext();
    if (a.mine) {
      foot.replaceChildren(...[linkCard, caption, h('button', { class: 'sv-views', onclick: () => storyViews(s) }, icon('eye'), t('views_n', { count: s.views || 0 }), likeCount(s.likes))].filter(Boolean));
    } else {
      // Wie in der App: rechts das Herz, sobald etwas eingetippt ist, stattdessen „Senden“. Status aus einem anderen Netz
      // kennen keine Likes (canLike: false) – dort bleibt nur „Senden“.
      const like = h('button', { class: 'icon-btn sv-like', title: t('like_status'), hidden: s.canLike === false, onclick: () => toggleLike(s, like) });
      paintLike(like, s.liked);
      const send = h('button', { class: 'icon-btn', title: t('send'), hidden: true, onclick: () => input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' })) }, icon('send'));
      const input = h('input', {
        type: 'text',
        placeholder: t('reply_to_status'),
        onfocus: () => setPaused(true),
        onblur: () => setPaused(false),
        oninput: () => {
          send.hidden = !input.value.trim();
          like.hidden = !send.hidden || s.canLike === false;
        },
        onkeydown: async (e) => {
          if (e.key !== 'Enter' || !input.value.trim()) return;
          const text = MeshEmoticons.finishField(input).trim();
          input.value = '';
          input.dispatchEvent(new Event('input'));
          try {
            await api.rpc('storyReply', { story: s.id, text });
            toast(t('reply_sent'));
          } catch (err) {
            toast(errorText(err));
          }
        },
      });
      // „:“-Vorschläge wie im Eingabefeld; bei offener Liste übernimmt Enter, statt zu senden.
      attachEmojiSuggest(input, { box: () => input.parentNode || input });
      foot.replaceChildren(...[linkCard, caption, h('div', { class: 'sv-reply' }, input, send, like)].filter(Boolean));
      if (!s.viewed) {
        s.viewed = true;
        api.rpc('storySeen', { story: s.id }).catch(() => {});
      }
    }
    timer = setInterval(tick, 50);
  }

  async function deleteStory(s) {
    setPaused(true);
    // Im Netz gepostet (status.own): dort mit löschen – kann das Handy die Bridge gerade nicht erreichen, nur in MeshUp.
    const net = s.network ? s.netLabel || s.network : null;
    dialog({
      title: t('delete_status_title'),
      text: net ? t(S.storiesNet ? 'delete_status_also_net' : 'delete_status_local_only', { name: net }) : '',
      confirm: t('delete'),
      danger: true,
      onConfirm: async () => {
        try {
          const r = await api.rpc('storyDelete', { story: s.id });
          if (net && r?.netDeleted === false) toast(t('status_net_not_deleted', { name: net }));
          close();
        } catch (e) {
          toast(errorText(e));
        }
      },
    });
  }

  /**
   * „Gesehen von“: Weg zum Chat mit dem Betrachter [v] – ab Stufe 33 „storyChat“ mit viewer (auch Betrachter aus einem anderen
   * Netz, deren Einzelchat das Handy bei Bedarf anlegt), ältere Handys bei MeshUp-Kontakten „startChat“; sonst keiner.
   */
  function viewerChatWay(v) {
    if (canUse('viewerChat')) return 'storyChat';
    return !v.netLabel && /^[0-9a-f]{64}$/.test(String(v.key ?? '')) ? 'startChat' : null;
  }

  /**
   * Zum Chat mit einem Betrachter des eigenen Status wie in der App: Bis das Handy ihn gefunden bzw. angelegt hat, dreht
   * in der Zeile ein Kreis; dann schließt der Betrachter und der Chat geht auf. Scheitert es: Hinweis, die Liste bleibt.
   */
  async function openViewerChat(s, v, way, row) {
    if (holds.has('chat')) return;
    hold('chat');
    const spin = h('div', { class: 'spinner small', 'aria-hidden': 'true' });
    row.setAttribute('aria-busy', 'true');
    row.append(spin);
    try {
      const r = way === 'storyChat' ? await api.rpc('storyChat', { story: s.id, viewer: v.key }) : await api.rpc('startChat', { key: v.key });
      if (!overlay.isConnected) return;
      if (!r?.chat) throw new Error('ohne Chat');
      close();
      S.sideMode = 'chats';
      renderSidebar();
      openChat(r.chat);
    } catch {
      if (overlay.isConnected) toast(t('status_open_chat_failed'));
    } finally {
      spin.remove();
      row.removeAttribute('aria-busy');
      release('chat');
    }
  }

  async function storyViews(s) {
    setPaused(true);
    try {
      const r = await api.rpc('storyViews', { story: s.id });
      // Oben die Aufrufe und daneben die Likes, bei jedem, dem es gefällt, ein rotes Herz; rechts oben in der Karte ✕ zum
      // Schließen (die Kopfzeile bleibt stehen, nur die Liste darunter blättert).
      const shut = () => {
        setPaused(false);
        show();
      };
      const label = h(
        'div',
        { class: 'list-label sv-count' },
        t('viewed_by', { count: r.views.length }),
        likeCount(r.views.filter((v) => v.liked).length),
        h('button', { class: 'icon-btn sv-viewers-close', type: 'button', title: t('close'), 'aria-label': t('close'), onclick: shut }, icon('close')),
      );
      const rows = r.views.map((v) => {
        const parts = [
          avatar(v.avatarId || null, 32, v.name, v.key),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, v.name), v.netLabel ? netBadge({ network: v.netLabel, netLabel: v.netLabel }) : null),
          v.liked ? h('span', { class: 'sv-liked', title: t('liked_status') }, icon('heart')) : null,
          h('span', { class: 'info-sub' }, fmtTime.format(v.at)),
        ];
        // Anklicken: Chat mit dem Betrachter wie in der App.
        const way = viewerChatWay(v);
        return way
          ? h('button', { class: 'info-row sv-viewer', title: t('status_open_chat'), onclick: (e) => openViewerChat(s, v, way, e.currentTarget) }, ...parts)
          : h('div', { class: 'info-row' }, ...parts);
      });
      const box = h('div', { class: 'sv-viewers' }, label, h('div', { class: 'sv-viewers-list' }, rows));
      foot.replaceChildren(box);
    } catch (e) {
      toast(errorText(e));
    }
  }

  // Links im Text, in der Bildunterschrift und die Linkvorschau: im Browser öffnen, nicht blättern.
  frame.addEventListener('click', (e) => {
    const link = e.target.closest?.('a[data-url]');
    if (!link) return;
    e.preventDefault();
    e.stopPropagation();
    openLink(link.dataset.url);
  });
  window.addEventListener('focus', onFocus);
  stage.addEventListener('pointerdown', (e) => {
    // „Erneut versuchen“ und Laden: kein Druck auf den Status – er blättert nicht und lässt die Zeit nicht loslaufen.
    if (e.target.closest?.('button') || loading || performance.now() - retriedAt < STORY_RETRY_QUIET_MS) {
      dismissing = true;
      return;
    }
    // Menü ⋮ offen bzw. der Chat zum Status wird gesucht: Der Klick schließt nur das Menü (app.js), er blättert nicht.
    dismissing = holds.size > 0;
    setPaused(true);
  });
  stage.addEventListener('pointerup', (e) => {
    if (dismissing) {
      dismissing = false;
      return;
    }
    // Auf einem Link: Der Klick öffnet ihn (oben) und hält an.
    if (e.target.closest?.('a[data-url]')) return;
    const held = performance.now() - started > 400 && paused;
    setPaused(false);
    if (held && e.timeStamp) return;
    const r = stage.getBoundingClientRect();
    step(e.clientX < r.left + r.width / 3 ? -1 : 1);
  });
  document.addEventListener('keydown', onKey, true);
  // Solange ein Status gezeigt wird, schaltet der Bildschirm nicht ab (wie in der App).
  keepScreenAwake(true);
  overlayRoot().append(overlay);
  resized.observe(stage);
  show();
}

/**
 * Linkvorschau eines Status (vom Verfasser, `link` vom Handy): Bild, Titel, Beschreibung, Domain – breite Bilder groß
 * darüber, quadratische klein daneben, wie im Chat. Lesbar auf jedem Hintergrund (halbdurchsichtig, Farben aus .sv-frame).
 * Das Bild kommt wie Profilbilder per „avatar“; ist es da, ruft es onImage (der Textstatus passt seine Größe an). Null ohne.
 * hideable: mit „×“ oben rechts, das die Karte ausblendet (über Foto und Video, wie StoryLinkCard mit onHide in der App) –
 * nur hier im Betrachter, am Status ändert sich nichts; der Link bleibt in der Bildunterschrift anklickbar.
 */
function storyLinkEl(s, onImage = null, hideable = false) {
  const link = s.link;
  if (!link?.url) return null;
  const card = h(
    'a',
    { class: 'sv-link', href: '#', 'data-url': link.url, title: link.url },
    h(
      'div',
      { class: 'lc-body' },
      link.title ? h('div', { class: 'lc-title' }, link.title) : null,
      link.description ? h('div', { class: 'lc-desc' }, link.description) : null,
      h('div', { class: 'lc-host' }, MeshStoryMedia.linkHost(link.url)),
    ),
  );
  if (hideable) {
    card.classList.add('hideable');
    // Kein Link-Klick (der Betrachter öffnete sonst die Adresse) und kein Blättern.
    const hide = (e) => {
      e.preventDefault();
      e.stopPropagation();
      card.remove();
    };
    card.append(
      h('button', { class: 'sv-link-hide', type: 'button', title: t('story_link_hide'), 'aria-label': t('story_link_hide'), onclick: hide, onkeydown: (e) => { if (e.key === 'Enter' || e.key === ' ') hide(e); } }, icon('close')),
    );
  }
  loadAvatar(link.imageId)
    ?.then((url) => {
      const img = h('img', { alt: '' });
      img.onload = () => {
        card.classList.toggle('wide', MeshStoryMedia.wideLinkImage(img.naturalWidth, img.naturalHeight));
        card.prepend(img);
        onImage?.();
      };
      img.src = url;
    })
    .catch(() => {});
  return card;
}

/** Rechtsklick auf einen Status in der Liste: Stummschalten bzw. Stummschaltung aufheben (rein lokal, wie am Handy). */
function storyRowMenu(e, a) {
  if (a.mine) return;
  e.preventDefault();
  closeFloating();
  const label = a.muted ? t('unmute_status') : t('mute_status');
  const item = h('button', { onclick: () => { closeFloating(); muteStoryDialog(a); } }, label);
  placeNear(h('div', { class: 'menu' }, item), e.currentTarget, false);
}

/** Rückfrage zum Stummschalten bzw. Aufheben (Liste und Betrachter); onDone(muted) nach Erfolg. Liefert den Dialog. */
function muteStoryDialog(a, onDone = null) {
  const muted = !a.muted;
  return dialog({
    title: t(a.muted ? 'unmute_status_title' : 'mute_status_title', { name: a.name }),
    text: t(a.muted ? 'unmute_status_text' : 'mute_status_text', { name: a.name }),
    confirm: a.muted ? t('unmute_status') : t('mute_status'),
    onConfirm: async () => {
      try {
        await api.rpc('storyMute', { key: a.key, muted });
        onDone?.(muted);
        loadStories();
      } catch (err) {
        toast(errorText(err));
      }
    },
  });
}

/** Rotes Herz mit der Zahl der Likes (nichts bei keinem). */
function likeCount(count) {
  if (!count) return null;
  return h('span', { class: 'sv-likes', title: t('likes_n', { count }) }, icon('heart'), String(count));
}

/** Herz-Knopf im Betrachter: ausgefüllt rot, wenn der Status gefällt; pop = kurz aufspringen. */
function paintLike(button, liked, pop = false) {
  button.classList.toggle('on', !!liked);
  button.setAttribute('aria-pressed', String(!!liked));
  button.replaceChildren(icon(liked ? 'heart' : 'heartOutline'));
  button.classList.remove('pop');
  if (pop && liked) {
    void button.offsetWidth; // Animation neu starten
    button.classList.add('pop');
  }
}

/** Like setzen bzw. zurücknehmen – sofort zeigen, das Handy schickt es (auch später, wenn der Verfasser offline ist). */
async function toggleLike(s, button) {
  const liked = !s.liked;
  s.liked = liked;
  paintLike(button, liked, true);
  try {
    await api.rpc('storyLike', { story: s.id, liked });
  } catch (e) {
    s.liked = !liked;
    paintLike(button, !liked);
    toast(errorText(e));
  }
}

/** Name eines Status-Videos im Zwischenspeicher (zum Abspielen und Speichern derselbe). */
function storyVideoName(s) {
  return `status_${s.id}.mp4`;
}

/** Textstatus als PNG wie angezeigt: unsichtbar in Bildgröße anordnen (fitTextStory wie im Betrachter), dann zeichnen. */
async function textStoryImage(s) {
  const { width, height } = MeshStoryMedia.TEXT_IMAGE;
  // Auf hellem Grund dunkle Schrift wie im Betrachter (textStoryPng übernimmt die berechnete Farbe).
  const light = MeshStoryMedia.isLightBackground(s.background) ? ' on-light' : '';
  const text = h('div', { class: `sv-text font-${s.font}${light}` }, h('span', {}, MeshTextFormat.render(s.text || '', { compact: true })));
  const box = h('div', { 'aria-hidden': 'true', style: { position: 'fixed', left: '-30000px', top: '0', width: `${width}px`, height: `${height}px`, overflow: 'hidden', visibility: 'hidden', pointerEvents: 'none' } }, text);
  document.body.append(box);
  try {
    fitTextStory(text, s.textScale);
    return await MeshStoryMedia.textStoryPng(text, s.background);
  } finally {
    box.remove();
  }
}

/** Foto eines Status – wie Bilder im Chat zwischengespeichert (mediaload.js: begrenzt, am Computer auf der Platte). */
function loadStoryMedia(s) {
  return cachedMedia(`story:${s.id}`, () => fetchMedia('storyMedia', { story: s.id }));
}
