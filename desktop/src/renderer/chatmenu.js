'use strict';
/* global floatTop, api, S, CL, ICONS, h, icon, t, toast, errorText, closeFloating, placeNear, canUse, lockTitle, dialog, openChat, closeChat,
   openPanel, blockDialog, renderChatList, renderMessages, updateConversationHead, MeshPhoneCompat, MeshChatMenu, MeshThreads, closeThread,
   netBlockDialog, openAddToListMenu, addChatListIcons */

/*
 * Menü zu einem Chat in der Chatliste – wie bei WhatsApp am Computer: Rechtsklick auf die Zeile (an der Maus), der Pfeil
 * ⌄, der beim Überfahren der Zeile erscheint, bzw. auf der Zeile die Kontextmenü-Taste oder Umschalt+F10 (Pfeiltasten
 * wählen, Escape schließt). Angeboten wird, was die App für diese Art Chat kann (Mehrfachauswahl der Chatliste, ⋮ im
 * Chat, Netz-Info):
 *
 *  - überall: Info, anheften, Favorit, Chat leeren und löschen; außer bei Broadcast-Listen (dort kommt nichts herein)
 *    auch stumm und als gelesen bzw. ungelesen markieren; ab Stufe 44 archivieren bzw. aus dem Archiv holen (in MeshUp, wie
 *    in der App – danach „Chat archiviert“ mit „Rückgängig“),
 *  - Einzelchats: Kontakt blockieren; aktive Gruppen: verlassen – Löschen verlässt sie wie in der App mit,
 *  - Netz-Chats (Plakette „über …“): nur, was über die Bridge geht – stumm, anheften, ungelesen und archivieren gehen ins
 *    Netz (archiviert ist der Chat nur dort, MeshUp zeigt ihn weiter), leeren und löschen nur in MeshUp; Verlassen kann die
 *    App dort nicht. Netz-Einzelchats lassen sich ab Stufe 42 im Netz blockieren bzw. freigeben, wo die Bridge es anbietet
 *    (netCaps.block; Freigeben nicht mit netCaps.noUnblock – netblock.js),
 *  - ab Stufe 45 bei jeder Art Chat „Zu Liste hinzufügen“ (eigene Listen, chatlists.js): die Listen mit Häkchen und „Neue Liste“.
 *
 * Was eine neuere App auf dem Handy braucht (Stufe 14: ungelesen, archivieren), steht ausgegraut mit Hinweis da; „Als
 * gelesen markieren“ geht auf älteren Handys über „read“. Nach einer Aktion wird nur die Zeile auf den neuen Stand
 * gebracht (S.chats, renderChatList – dieselben Elemente, Umsortieren beim Anheften gleitet per FLIP); das Handy schickt
 * den Stand gleich darauf ohnehin. Die Regeln (welche Einträge) sind reine Logik: MeshChatMenu, auch unter Node getestet.
 */
(function (root, factory) {
  const rules = factory();
  if (typeof module === 'object' && module.exports) module.exports = rules;
  else root.MeshChatMenu = rules;
})(globalThis, () => {
  /** Art des Chats: direct, group, broadcast, netDirect (Einzelchat in einem anderen Netz) oder netGroup. */
  function kindOf(c) {
    if (c?.broadcast) return 'broadcast';
    if (c?.network) return c.group ? 'netGroup' : 'netDirect';
    return c?.group ? 'group' : 'direct';
  }

  const INFO = { direct: 'contact_info', group: 'group_info', broadcast: 'broadcast_info', netDirect: 'network_info', netGroup: 'network_info' };

  /**
   * Einträge für Chat c (wie aus der Chatliste vom Handy), in dieser Reihenfolge – je {id, label (Schlüssel in i18n.js),
   * params, icon, feature (nötige Funktion der App auf dem Handy, phonecompat.js; null = jede), danger, confirm (mit
   * Rückfrage), sep (Trennlinie davor)}. archive: Das Handy kann Chats archivieren (Stufe 44) – sonst fehlt der Eintrag.
   * lists: Das Handy kennt eigene Listen (Stufe 45) – dann „Zu Liste hinzufügen“ nach dem Favoriten.
   */
  function entries(c, { archive = false, lists = false } = {}) {
    const kind = kindOf(c);
    const net = kind === 'netDirect' || kind === 'netGroup';
    const out = [];
    const add = (id, label, iconName, feature, extra = {}) => out.push({ id, label, params: null, icon: iconName, feature, danger: false, confirm: false, sep: false, ...extra });
    add('info', INFO[kind], 'info', 'manage');
    // Stufe 44: in MeshUp archivieren wie in der App (auch Netz-Chats – unabhängig vom Archiv im Netz darunter).
    if (archive) add(c.archived ? 'unarchiveChat' : 'archiveChat', c.archived ? 'cm_unarchive' : 'cm_archive', c.archived ? 'unarchive' : 'archive', 'archive');
    // Archiv gibt es nur im anderen Netz (MeshUp zeigt den Chat trotzdem in der Liste).
    if (net) add(c.netArchived ? 'unarchive' : 'archive', c.netArchived ? 'cm_net_unarchive' : 'cm_net_archive', c.netArchived ? 'unarchive' : 'archive', 'netArchive', { params: { name: c.netLabel || c.network } });
    if (kind !== 'broadcast') add(c.muted ? 'unmute' : 'mute', c.muted ? 'cm_unmute' : 'cm_mute', c.muted ? 'volume' : 'muted', 'manage');
    add(c.pinned ? 'unpin' : 'pin', c.pinned ? 'cm_unpin' : 'cm_pin', 'pin', 'manage');
    if (kind !== 'broadcast') {
      if (c.unread > 0) add('read', 'cm_mark_read', 'markRead', null);
      else add('unread', 'cm_mark_unread', 'markUnread', 'markUnread');
    }
    add(c.favorite ? 'unfavorite' : 'favorite', c.favorite ? 'remove_favorite' : 'add_favorite', c.favorite ? 'star' : 'starOutline', 'manage');
    if (lists) add('addToList', 'list_add_to', 'listAdd', 'chatLists');
    // Gefährliches unten, abgesetzt.
    const first = out.length;
    const danger = { danger: true, confirm: true };
    if (kind === 'direct' && c.peerKey) add(c.blocked ? 'unblock' : 'block', c.blocked ? 'cm_unblock' : 'cm_block', 'block', 'contacts', { confirm: true, danger: !c.blocked });
    // Netz-Einzelchat (Stufe 42): im Netz blockieren bzw. freigeben – nur, wo die Bridge es anbietet.
    const caps = c.netCaps && typeof c.netCaps === 'object' ? c.netCaps : {};
    if (kind === 'netDirect' && caps.block === true && (!c.netBlocked || caps.noUnblock !== true)) {
      add(c.netBlocked ? 'netUnblock' : 'netBlock', c.netBlocked ? 'cm_unblock' : 'cm_block', 'block', 'netBlock', { confirm: true, danger: !c.netBlocked });
    }
    if (kind === 'group' && c.active) add('leave', 'leave_group', 'exit', 'groups', danger);
    add('clear', 'clear_chat', 'clear', 'manage', danger);
    let del = 'delete_chat';
    if (kind === 'broadcast') del = 'delete_broadcast';
    else if (kind === 'group') del = c.active ? 'cm_leave_delete_group' : 'cm_delete_group';
    add('delete', del, 'delete', kind === 'broadcast' ? 'broadcast' : 'manage', danger);
    out[first].sep = true;
    return out;
  }

  /**
   * Chatliste nach „anheften“ bzw. „loslösen“ von chat (schon mit neuem pinned) – wie die App sortiert: angeheftete
   * zuerst, sonst nach der letzten Nachricht, neueste oben. Die übrigen bleiben, wie sie sind.
   */
  function placeByPin(list, chat) {
    const rest = list.filter((x) => x.id !== chat.id);
    const before = (x) => (!!x.pinned === !!chat.pinned ? (x.lastTime || 0) >= (chat.lastTime || 0) : !!x.pinned);
    let at = rest.findIndex((x) => !before(x));
    if (at < 0) at = rest.length;
    rest.splice(at, 0, chat);
    return rest;
  }

  return Object.freeze({ kindOf, entries, placeByPin });
});

// ------------------------------------------------------------------ Oberfläche (nur im Fenster)

/** Symbole der Einträge – erst beim ersten Öffnen zu ICONS (app.js lädt nach dieser Datei). */
function addChatMenuIcons() {
  if (ICONS.markUnread) return;
  Object.assign(ICONS, {
    archive: 'M20.54 5.23l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.16.55L3.46 5.23C3.17 5.57 3 6.02 3 6.5V19c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.48-.17-.93-.46-1.27zM12 17.5 6.5 12H10v-2h4v2h3.5L12 17.5zM5.12 5l.81-1h12l.94 1H5.12z',
    unarchive: 'M20.55 5.22l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.15.55L3.46 5.22C3.17 5.57 3 6.01 3 6.5V19c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.49-.17-.93-.45-1.28zM12 9.5l5.5 5.5H14v2h-4v-2H6.5L12 9.5zM5.12 5l.82-1h12l.93 1H5.12z',
    markUnread: 'M22 6.98V16c0 1.1-.9 2-2 2H6l-4 4V4c0-1.1.9-2 2-2h10.1c-.06.32-.1.66-.1 1 0 2.76 2.24 5 5 5 1.13 0 2.16-.39 3-1.02zM16 3c0 1.66 1.34 3 3 3s3-1.34 3-3-1.34-3-3-3-3 1.34-3 3z',
    markRead: 'M17.34 20l-3.54-3.54 1.41-1.41 2.12 2.12 4.24-4.24L23 14.34 17.34 20zM12 17c0-3.87 3.13-7 7-7 1.08 0 2.09.25 3 .68V4c0-1.1-.9-2-2-2H4c-1.1 0-2 .9-2 2v18l4-4h6c0-.17.01-.33.03-.5-.02-.16-.03-.33-.03-.5z',
    exit: 'M10.09 15.59 11.5 17l5-5-5-5-1.41 1.41L12.67 11H3v2h9.67l-2.58 2.59zM19 3H5a2 2 0 0 0-2 2v4h2V5h14v14H5v-4H3v4a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z',
    clear: 'M7 11v2h10v-2H7zm5-9C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8z',
    starOutline: 'M22 9.24l-7.19-.62L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21 12 17.27 18.18 21l-1.63-7.03L22 9.24zM12 15.4l-3.76 2.27 1-4.28-3.32-2.88 4.38-.38L12 6.1l1.71 4.04 4.38.38-3.32 2.88 1 4.28L12 15.4z',
  });
}

/** Wann das Menü zuletzt per Taste aufging – das folgende „contextmenu“ derselben Taste öffnet es nicht noch einmal. */
const CM = { keyAt: -Infinity };

/** Pfeil ⌄ in einer Zeile der Chatliste: erscheint beim Überfahren (style.css) und öffnet das Menü darunter. */
function chatRowMenuButton(c) {
  return h(
    'button',
    {
      class: 'row-menu',
      tabindex: '-1',
      title: t('cm_menu'),
      'aria-label': t('cm_menu_for', { name: c.title }),
      'aria-haspopup': 'menu',
      onclick: (e) => {
        // Nicht den Chat öffnen; ein zweiter Klick schließt das Menü nur (wie ⋮).
        e.stopPropagation();
        openChatListMenu(c.id, { anchor: e.currentTarget, toggle: true });
      },
    },
    icon('down'),
  );
}

/**
 * Rechtsklick auf eine Zeile: Menü an der Maus. Ohne rechte Maustaste kam das Ereignis von der Tastatur (Kontextmenü-
 * Taste, Umschalt+F10 – meist gleich nach unserem keydown, dann ist das Menü schon offen) bzw. vom langen Drücken am
 * Touchscreen: dann am Pfeil.
 */
function onChatRowContextMenu(e, id) {
  e.preventDefault();
  if (e.button === 2) {
    openChatListMenu(id, { point: { x: e.clientX, y: e.clientY } });
    return;
  }
  if (performance.now() - CM.keyAt < 1000) return;
  const row = e.currentTarget;
  openChatListMenu(id, { anchor: row.querySelector('.row-menu') || row, keyboard: true });
}

/** Kontextmenü-Taste bzw. Umschalt+F10 auf einer Zeile: Menü am Pfeil, Fokus auf dem ersten Eintrag. true = erledigt. */
function onChatRowMenuKey(e, id) {
  if (e.key !== 'ContextMenu' && !(e.shiftKey && e.key === 'F10')) return false;
  e.preventDefault();
  CM.keyAt = performance.now();
  const row = e.currentTarget;
  openChatListMenu(id, { anchor: row.querySelector('.row-menu') || row, keyboard: true });
  return true;
}

/**
 * Menü zum Chat id öffnen – an anchor (Pfeil, Zeile) oder an point (Maus). toggle: Ist es für diesen Chat schon offen,
 * nur schließen. keyboard: Fokus auf den ersten Eintrag (sonst aufs Menü, damit die Pfeiltasten trotzdem gehen).
 */
function openChatListMenu(id, { anchor = null, point = null, keyboard = false, toggle = false } = {}) {
  const open = document.querySelector('.menu.chat-list-menu:not(.leaving)');
  closeFloating();
  if (toggle && open?.dataset.chat === id) return;
  const c = S.chats.find((x) => x.id === id);
  if (!c) return;
  addChatMenuIcons();
  addChatListIcons();
  const connected = !!S.app?.connected;
  const items = [];
  const level = S.app?.phoneApi ?? 0;
  const options = { archive: canUse('archive') && level >= MeshPhoneCompat.FEATURE_LEVEL.archive, lists: canUse('chatLists') && level >= MeshPhoneCompat.FEATURE_LEVEL.chatLists };
  for (const en of MeshChatMenu.entries(c, options)) {
    if (en.sep) items.push(h('div', { class: 'menu-sep', role: 'separator' }));
    items.push(chatMenuItem(c, en, connected));
  }
  const menu = h('div', { class: 'menu with-icons chat-list-menu', role: 'menu', tabindex: '-1', 'aria-label': c.title, 'data-chat': id }, items);
  menu.addEventListener('keydown', (e) => onChatMenuKey(e, menu, id));
  const row = CL.rows.get(id);
  row?.classList.add('menu-open');
  if (point) placeAtPoint(menu, point);
  else placeNear(menu, anchor || row, false);
  const first = menu.querySelector('button:not([disabled])');
  (keyboard && first ? first : menu).focus({ preventScroll: true });
}

/** Wie WhatsApp: links oben an der Maus; reicht der Platz nicht, nach links bzw. oben aufgeklappt. */
function placeAtPoint(menu, point) {
  document.body.append(menu);
  const w = menu.offsetWidth;
  const hgt = menu.offsetHeight;
  let left = point.x + w > window.innerWidth - 8 ? point.x - w : point.x;
  let top = point.y + hgt > window.innerHeight - 8 ? point.y - hgt : point.y;
  left = Math.max(8, Math.min(left, window.innerWidth - w - 8));
  top = Math.max(floatTop(), Math.min(top, window.innerHeight - hgt - 8));
  menu.style.left = `${left}px`;
  menu.style.top = `${top}px`;
  // Es wächst aus der Ecke an der Maus.
  menu.style.transformOrigin = `${Math.round(point.x - left)}px ${Math.round(point.y - top)}px`;
}

/** Ein Eintrag; gesperrt ohne Verbindung bzw. wenn die App auf dem Handy dafür zu alt ist (mit Hinweis darunter). */
function chatMenuItem(c, en, connected) {
  const label = t(en.label, en.params || undefined);
  const locked = !!en.feature && !canUse(en.feature);
  const hint = locked ? (S.app?.unsupported?.includes(en.feature) ? t('web_unsupported') : t('cm_needs_newer')) : null;
  let title = null;
  if (!connected) title = `${label} – ${t('not_connected')}`;
  else if (locked) title = lockTitle(en.feature, label);
  return h(
    'button',
    {
      class: en.danger ? 'danger' : null,
      role: 'menuitem',
      'data-action': en.id,
      disabled: !connected || locked,
      title,
      onclick: (e) => {
        // „Zu Liste hinzufügen“ öffnet an derselben Stelle ein zweites Menü.
        const r = e.currentTarget.closest('.menu')?.getBoundingClientRect();
        closeFloating();
        runChatAction(c.id, en, r ? { x: r.left, y: r.top } : null);
      },
    },
    icon(en.icon),
    h('span', { class: 'cm-text' }, h('span', {}, label), hint ? h('small', { class: 'cm-hint' }, hint) : null),
  );
}

/** Pfeiltasten, Pos1 und Ende wählen; Escape bzw. Tab schließt, der Fokus geht zurück auf die Zeile. */
function onChatMenuKey(e, menu, id) {
  if (e.key === 'Escape' || e.key === 'Tab') {
    e.preventDefault();
    e.stopPropagation();
    closeFloating();
    CL.rows.get(id)?.focus({ preventScroll: true });
    return;
  }
  const items = [...menu.querySelectorAll('button:not([disabled])')];
  if (!items.length) return;
  const i = items.indexOf(document.activeElement);
  let next = null;
  if (e.key === 'ArrowDown') next = items[(i + 1) % items.length];
  else if (e.key === 'ArrowUp') next = items[i <= 0 ? items.length - 1 : i - 1];
  else if (e.key === 'Home') next = items[0];
  else if (e.key === 'End') next = items[items.length - 1];
  if (!next) return;
  e.preventDefault();
  next.focus();
}

/**
 * Zeile gleich auf den neuen Stand bringen (das Handy schickt ihn gleich darauf ohnehin): Felder in S.chats ändern,
 * beim Anheften umsortieren; renderChatList zeichnet nur die geänderte Zeile neu, Verschobenes gleitet (FLIP).
 */
function patchChat(id, fields, { resort = false } = {}) {
  const i = S.chats.findIndex((x) => x.id === id);
  if (i < 0) return;
  // Schon so (die Liste vom Handy war schneller): nichts tun – auch nicht umsortieren.
  if (Object.entries(fields).every(([k, v]) => S.chats[i][k] === v)) return;
  const chat = { ...S.chats[i], ...fields };
  let list = S.chats.slice();
  list[i] = chat;
  if (resort) list = MeshChatMenu.placeByPin(list, chat);
  S.chats = list;
  renderChatList();
  if (S.open === id) updateConversationHead();
}

/**
 * Archivieren bzw. aus dem Archiv holen (Stufe 44, „chatSet“ mit archived) – danach wie die Snackbar der App „Chat archiviert“
 * mit „Rückgängig“ (undo: false beim Rückgängigmachen selbst). Die Zeile wandert gleich (patchChat), der Stand vom Handy folgt.
 */
function setChatArchived(id, archived, { undo = true } = {}) {
  return api.rpc('chatSet', { chat: id, archived }).then(
    () => {
      patchChat(id, { archived });
      if (!undo) return;
      toast(t(archived ? 'archived_done' : 'unarchived_done'), { action: { label: t('undo'), run: () => setChatArchived(id, !archived, { undo: false }) } });
    },
    (e) => toast(errorText(e)),
  );
}

/** Chat weg (gelöscht): Ist er offen, schließt das Gespräch und die leere Ansicht erscheint; die Zeile geht. */
function chatRemoved(id) {
  if (S.open === id) closeChat();
  S.msgCache.delete(id);
  // Samt den Entwürfen seiner Threads (Stufe 36).
  for (const key of [...S.drafts.keys()]) if (MeshThreads.draftOfChat(key, id)) S.drafts.delete(key);
  S.chats = S.chats.filter((x) => x.id !== id);
  renderChatList();
}

/** Was ein Eintrag tut – über dieselben Anfragen wie das ⋮-Menü im Chat bzw. (Stufe 14) chatUnread und netArchive. */
function runChatAction(id, en, at = null) {
  const c = S.chats.find((x) => x.id === id);
  if (!c) return;
  const name = c.netLabel || c.network;
  /** Anfrage ans Handy; danach (nur bei Erfolg) done, sonst Hinweis. */
  const rpc = (type, params, done) =>
    api.rpc(type, { chat: id, ...params }).then(
      () => done?.(),
      (e) => toast(errorText(e)),
    );
  const confirm = (title, text, label, onConfirm) => dialog({ title, text, confirm: label, danger: true, onConfirm });
  switch (en.id) {
    case 'info':
      if (S.open !== id) openChat(id);
      openPanel('info');
      return;
    case 'mute':
    case 'unmute': {
      const muted = en.id === 'mute';
      return rpc('chatSet', { muted }, () => patchChat(id, { muted }));
    }
    case 'pin':
    case 'unpin': {
      const pinned = en.id === 'pin';
      return rpc('chatSet', { pinned }, () => patchChat(id, { pinned }, { resort: true }));
    }
    case 'favorite':
    case 'unfavorite': {
      const favorite = en.id === 'favorite';
      return rpc('chatSet', { favorite }, () => patchChat(id, { favorite }));
    }
    case 'archive':
    case 'unarchive': {
      const archived = en.id === 'archive';
      return rpc('netArchive', { archived }, () => patchChat(id, { netArchived: archived }));
    }
    case 'archiveChat':
    case 'unarchiveChat':
      return setChatArchived(id, en.id === 'archiveChat');
    case 'addToList':
      // Stufe 45 (chatlists.js): die Listen mit Häkchen, dazu „Neue Liste“.
      return openAddToListMenu(id, at);
    case 'read':
      // Die Benachrichtigung zum Chat ist damit erledigt.
      S.notifier.opened(id);
      api.closeNotifications?.(id);
      // Ältere Handys (vor Stufe 14): wie beim Öffnen über „read“; neuere heben auch die Markierung im Netz auf.
      return (S.app?.phoneApi ?? 0) >= MeshPhoneCompat.FEATURE_LEVEL.markUnread
        ? rpc('chatUnread', { unread: false }, () => patchChat(id, { unread: 0 }))
        : rpc('read', {}, () => patchChat(id, { unread: 0 }));
    case 'unread':
      // Wie bei WhatsApp Web: Der offene Chat schließt – sonst gälte er gleich wieder als gelesen.
      if (S.open === id) closeChat();
      return rpc('chatUnread', { unread: true }, () => patchChat(id, { unread: Math.max(1, c.unread || 0) }));
    case 'block':
    case 'unblock':
      return blockDialog(c, () => patchChat(id, { blocked: en.id === 'block' }));
    case 'netBlock':
    case 'netUnblock':
      // Stufe 42 (netblock.js): mit Rückfrage, in Netzen mit blockSpam „Auch melden“; den Stand trägt es selbst nach.
      return netBlockDialog(c);
    case 'leave':
      return confirm(t('leave_group_title', { name: c.title }), t('leave_group_text'), t('leave_group'), () => rpc('group', { action: 'leave' }, () => patchChat(id, { active: false })));
    case 'clear':
      return confirm(t('clear_chat_title'), c.network ? t('cm_clear_net_text', { name }) : t('clear_chat_text'), t('clear_chat'), () =>
        rpc('clearChat', {}, () => {
          S.msgCache.delete(id);
          if (S.open === id) {
            // Ein offener Thread ist mit weg (Stufe 36).
            if (S.thread) closeThread();
            S.msgs = [];
            renderMessages(true);
          }
          patchChat(id, { lastText: null, lastKind: null, lastId: null, lastTime: 0, unread: 0 });
        }),
      );
    case 'delete':
      if (c.broadcast) {
        return confirm(t('delete_broadcast_title', { name: c.title }), t('delete_broadcast_text'), t('delete_broadcast'), () => rpc('broadcast', { action: 'delete' }, () => chatRemoved(id)));
      }
      if (c.group && !c.network) {
        // Wie in der App: Löschen verlässt eine Gruppe, in der man noch ist.
        return c.active
          ? confirm(t('cm_leave_delete_title', { name: c.title }), t('cm_leave_delete_text'), t('cm_leave_delete_group'), () => rpc('deleteChat', {}, () => chatRemoved(id)))
          : confirm(t('cm_delete_group_title', { name: c.title }), t('delete_chat_text'), t('cm_delete_group'), () => rpc('deleteChat', {}, () => chatRemoved(id)));
      }
      return confirm(t('delete_chat_title'), c.network ? t('cm_delete_net_text', { name }) : t('delete_chat_text'), t('delete_chat'), () => rpc('deleteChat', {}, () => chatRemoved(id)));
    default:
      return undefined;
  }
}
