'use strict';
/* global S, CL, ICONS, h, icon, t, api, avatar, toast, errorText, canUse, lockTitle, closeFloating, renderSidebar, renderChatList, placeNear,
   placeAtPoint, dialog, subHead, setRow, pickContacts, openEmojiPanel, setChatFilter, MeshChatList */

/*
 * Eigene Listen der Chatliste (Stufe 45, phonecompat.js „chatLists“) wie in der App (ui/home/ChatListsUi.kt,
 * ChatListEditScreen.kt; data.ChatLists auf dem Handy – nur in MeshUp, auf allen eigenen Handys gleich):
 *
 *  - Chips nach „Gruppen“: je Liste Name (Emoji davor) und dezent ihre Farbe (Punkt, gewählt eine Fläche darin); am Ende „+“
 *    („Neue Liste“). Rechtsklick bzw. langes Drücken auf eine Liste: „Liste bearbeiten“, ab Stufe 53 „Nach links“ und „Nach
 *    rechts“ (Reihenfolge der Chips, „chatListOrder“ – gilt auf allen eigenen Handys) und „Liste löschen“ (mit Rückfrage).
 *    Gewählt ist der Filter „list:<ID>“ (chatlist.js), gemerkt wie die übrigen in localStorage chatFilter.
 *  - „Neue Liste erstellen“ bzw. „Liste bearbeiten“ in der Seitenleiste (S.sideMode 'listEdit', Gruppenstil der
 *    Einstellungen): Listenname mit Emoji-Knopf und Farbpunkt (zehn feste Farben), „Vorschläge“ (nur beim Erstellen),
 *    „Enthalten“ mit „Personen oder Gruppen hinzufügen“ (alle Chats der Liste) und den gewählten Chats; unten „Liste erstellen“
 *    bzw. „Speichern“ (aus, solange der Name leer ist).
 *  - Im Menü zum Chat (chatmenu.js) „Zu Liste hinzufügen“: die Listen mit Häkchen, dazu „Neue Liste“.
 *
 * Ohne Stufe 45 am Handy gibt es keine Listen-Chips; „+“ ist gesperrt mit Hinweis. Die Regeln sind reine Logik (MeshChatLists),
 * auch unter Node getestet (test/chatlist.test.js).
 */
(function (root, factory) {
  const rules = factory();
  if (typeof module === 'object' && module.exports) module.exports = rules;
  else root.MeshChatLists = rules;
})(globalThis, () => {
  /** Die festen Farben – dieselben Töne wie in der App (ChatListsUi.kt chatListColor, devices.ChatListSync.COLORS). */
  const COLORS = Object.freeze({
    green: '#3a9d5d',
    teal: '#0f9d93',
    blue: '#3478f6',
    indigo: '#5563de',
    purple: '#8e57d4',
    pink: '#d9508e',
    red: '#d9483b',
    orange: '#e8772e',
    amber: '#d9a21b',
    brown: '#8d6e63',
  });
  const COLOR_NAMES = Object.freeze(Object.keys(COLORS));
  const DEFAULT_COLOR = 'green';
  /** Länge des Namens wie auf dem Handy (ChatListSync.MAX_NAME). */
  const MAX_NAME = 40;
  /** Eigene Vorschläge (Schlüssel in i18n.js list_sugg_…) mit ihrer Farbe – wie in der App. */
  const SUGGESTIONS = Object.freeze([
    ['family', 'pink'],
    ['friends', 'blue'],
    ['work', 'indigo'],
    ['important', 'red'],
    ['later', 'amber'],
    ['club', 'green'],
    ['neighbors', 'teal'],
    ['school', 'orange'],
  ]);

  const colorName = (name) => (Object.hasOwn(COLORS, name) ? name : DEFAULT_COLOR);
  const colorOf = (name) => COLORS[colorName(name)];

  /** Name, wie das Handy ihn speichert: eine Zeile, ohne Steuerzeichen, gekürzt. */
  function cleanName(raw) {
    // eslint-disable-next-line no-control-regex
    const s = String(raw ?? '').replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g, ' ').trim();
    return s.length > MAX_NAME ? s.slice(0, MAX_NAME).trimEnd() : s;
  }

  /** Text des Chips: Emoji davor, falls gesetzt. */
  const label = (list) => (list?.emoji ? `${list.emoji} ${list.name}` : String(list?.name ?? ''));

  /** Farbe einer neuen Liste: die nächste der Reihe. */
  const nextColor = (lists) => COLOR_NAMES[(Array.isArray(lists) ? lists.length : 0) % COLOR_NAMES.length];

  /** Vorschläge, die es noch nicht als Liste gibt: [{key, name, color}]; nameOf(key) = übersetzter Name. */
  function suggestions(lists, nameOf) {
    const taken = new Set((Array.isArray(lists) ? lists : []).map((l) => String(l?.name ?? '').toLowerCase()));
    return SUGGESTIONS.map(([key, color]) => ({ key, name: nameOf(key), color })).filter((s) => !taken.has(s.name.toLowerCase()));
  }

  /** Entwurf für die Seite: aus einer Liste (Bearbeiten) bzw. neu mit preselect (Chat-IDs). */
  function draftOf(list, preselect = [], lists = []) {
    if (list) return { id: list.id, name: list.name, emoji: list.emoji || null, color: colorName(list.color), chats: [...(list.chats || [])], colorChosen: true };
    return { id: null, name: '', emoji: null, color: nextColor(lists), chats: [...new Set(preselect || [])], colorChosen: false };
  }

  const canSave = (draft) => !!draft && cleanName(draft.name).length > 0 && !draft.busy;

  /** Steht chat (aus der Chatliste, mit lists) in Liste id? */
  const inList = (chat, id) => Array.isArray(chat?.lists) && chat.lists.includes(id);

  /** Was die Anfrage „chatListSet“ trägt (chats: nur die, die der Computer kennt – das Handy behält die übrigen). */
  function request(draft, known) {
    const chats = draft.chats.filter((id) => known.has(id));
    // Die Liste heißt „list“ – „id“ ist die Kennung der Anfrage selbst.
    return { ...(draft.id ? { list: draft.id } : {}), name: cleanName(draft.name), emoji: draft.emoji || null, color: colorName(draft.color), chats };
  }

  /** Reihenfolge nach „Nach links“ (delta -1) bzw. „Nach rechts“ (+1) für Liste id: IDs aller Listen; null = geht nicht (am Rand). */
  function moved(lists, id, delta) {
    const ids = (Array.isArray(lists) ? lists : []).map((l) => l.id);
    const from = ids.indexOf(id);
    const to = from + delta;
    if (from < 0 || to < 0 || to >= ids.length || to === from) return null;
    ids.splice(to, 0, ...ids.splice(from, 1));
    return ids;
  }

  return Object.freeze({ COLORS, COLOR_NAMES, DEFAULT_COLOR, MAX_NAME, SUGGESTIONS, colorOf, colorName, cleanName, label, nextColor, suggestions, draftOf, canSave, inList, request, moved });
});

// ------------------------------------------------------------------ Oberfläche (nur im Fenster)

/** Symbole – erst beim ersten Gebrauch zu ICONS (app.js lädt nach dieser Datei). */
function addChatListIcons() {
  if (ICONS.listAdd) return;
  Object.assign(ICONS, {
    listAdd: 'M14 10H3v2h11v-2zm0-4H3v2h11V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM3 16h7v-2H3v2z',
    boxOn: 'M19 3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.11 0 2-.9 2-2V5c0-1.1-.89-2-2-2zm-9 14-5-5 1.41-1.41L10 14.17l7.59-7.59L19 8l-9 9z',
    boxOff: 'M19 5v14H5V5h14m0-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z',
    listLeft: 'M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z',
    listRight: 'M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z',
  });
}

/** h() mit der Listenfarbe als CSS-Variable --list-color (h setzt style per Object.assign – das kennt keine Variablen). */
function hTint(color, tag, attrs, ...children) {
  const el = h(tag, attrs, ...children);
  el.style.setProperty('--list-color', color);
  return el;
}

/** Listen vom Handy holen (nur ab Stufe 45; sonst gibt es keine). */
async function loadChatLists() {
  if (!canUse('chatLists')) return;
  try {
    onChatListsEvent((await api.rpc('chatLists')).lists);
  } catch {
    // Beim nächsten Ereignis „chatLists“ bzw. Verbinden noch einmal.
  }
}

/** Listen vom Handy (Antwort bzw. Ereignis „chatLists“): Chips und Liste nachziehen; die offene Seite einer gelöschten schließt. */
function onChatListsEvent(lists) {
  S.chatLists = Array.isArray(lists) ? lists : [];
  if (S.sideMode === 'listEdit' && S.listDraft?.id && !S.chatLists.some((l) => l.id === S.listDraft.id)) {
    closeChatListEditor();
    return;
  }
  if (S.sideMode === 'chats') renderChatList();
}

/** Listen, die die Chips zeigen (ältere Handys: keine). */
function shownChatLists() {
  return canUse('chatLists') && Array.isArray(S.chatLists) ? S.chatLists : [];
}

/** Chips der eigenen Listen; on = gewählt (Filter „list:<ID>“). */
function chatListChips(active) {
  return shownChatLists().map((l) => {
    const on = active === MeshChatList.LIST_PREFIX + l.id;
    return hTint(
      MeshChatLists.colorOf(l.color),
      'button',
      {
        class: `chip list-chip${on ? ' on' : ''}`,
        'aria-pressed': String(on),
        'data-list': l.id,
        onclick: () => setChatFilter(on ? 'all' : MeshChatList.LIST_PREFIX + l.id),
        oncontextmenu: (e) => {
          e.preventDefault();
          openChatListChipMenu(l, e);
        },
      },
      on ? icon('check', 'chip-icon') : l.emoji ? null : h('span', { class: 'list-dot' }),
      h('span', {}, MeshChatLists.label(l)),
    );
  });
}

/** „+“ am Ende der Chips: „Neue Liste“ (gesperrt mit Hinweis, solange das Handy keine Listen kennt). */
function newChatListChip() {
  const ok = canUse('chatLists');
  const title = lockTitle('chatLists', t('list_new'));
  return h('button', { class: 'chip chip-add', id: 'chip-new-list', title, 'aria-label': title, disabled: !ok || !S.app?.connected, onclick: () => openChatListEditor() }, icon('add', 'chip-icon'));
}

/** Rechtsklick bzw. langes Drücken auf einen Listen-Chip: bearbeiten, nach links bzw. rechts (Stufe 53), löschen. */
function openChatListChipMenu(list, e) {
  closeFloating();
  addChatListIcons();
  const item = (iconName, label, run, danger = false, off = false) =>
    h(
      'button',
      {
        role: 'menuitem',
        class: danger ? 'danger' : null,
        disabled: !S.app?.connected || off,
        onclick: () => {
          closeFloating();
          run();
        },
      },
      icon(iconName),
      h('span', {}, label),
    );
  const menu = h(
    'div',
    { class: 'menu with-icons list-chip-menu', role: 'menu', tabindex: '-1', 'aria-label': list.name, 'data-list': list.id },
    item('edit', t('list_edit'), () => openChatListEditor(list.id)),
    ...(canUse('chatListOrder') && shownChatLists().length > 1
      ? [
          item('listLeft', t('list_move_left'), () => moveChatList(list.id, -1), false, !MeshChatLists.moved(shownChatLists(), list.id, -1)),
          item('listRight', t('list_move_right'), () => moveChatList(list.id, 1), false, !MeshChatLists.moved(shownChatLists(), list.id, 1)),
        ]
      : []),
    item('delete', t('list_delete'), () => confirmDeleteChatList(list), true),
  );
  menu.addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape') {
      ev.preventDefault();
      closeFloating();
    }
  });
  if (e && e.button === 2) placeAtPoint(menu, { x: e.clientX, y: e.clientY });
  else placeNear(menu, e?.currentTarget || document.querySelector(`.list-chip[data-list="${list.id}"]`), false);
  menu.focus({ preventScroll: true });
}

/**
 * Liste eine Stelle nach links bzw. rechts (Stufe 53, „chatListOrder“): gleich hier umgestellt, das Handy bestätigt mit dem
 * Ereignis „chatLists“ (und gleicht die anderen eigenen Handys ab).
 */
async function moveChatList(id, delta) {
  const order = MeshChatLists.moved(shownChatLists(), id, delta);
  if (!order) return;
  const before = S.chatLists;
  S.chatLists = order.map((x) => before.find((l) => l.id === x)).filter(Boolean);
  renderChatList();
  try {
    await api.rpc('chatListOrder', { lists: order });
  } catch (e) {
    S.chatLists = before;
    renderChatList();
    toast(errorText(e));
  }
}

/** „„Familie“ löschen?“ – die Chats bleiben, nur die Liste geht (auch auf den Handys). */
function confirmDeleteChatList(list) {
  dialog({
    title: t('list_delete_title', { name: list.name }),
    text: t('list_delete_text'),
    confirm: t('list_delete'),
    danger: true,
    onConfirm: async () => {
      try {
        await api.rpc('chatListDelete', { list: list.id });
        S.chatLists = (S.chatLists || []).filter((l) => l.id !== list.id);
        if (S.sideMode === 'listEdit' && S.listDraft?.id === list.id) closeChatListEditor();
        else renderChatList();
      } catch (e) {
        toast(errorText(e));
      }
    },
  });
}

// ------------------------------------------------------------------ Seite „Neue Liste erstellen“ / „Liste bearbeiten“

/** Seite öffnen: id = Liste bearbeiten, sonst neu (preselect = Chats, die sie gleich enthält). */
function openChatListEditor(id = null, preselect = []) {
  if (!canUse('chatLists')) {
    toast(lockTitle('chatLists', t('list_new')));
    return;
  }
  closeFloating();
  const list = id ? (S.chatLists || []).find((l) => l.id === id) : null;
  if (id && !list) return;
  S.listDraft = MeshChatLists.draftOf(list, preselect, S.chatLists);
  S.sideMode = 'listEdit';
  renderSidebar();
  requestAnimationFrame(() => document.getElementById('list-name')?.focus({ preventScroll: true }));
}

function closeChatListEditor() {
  S.listDraft = null;
  S.sideMode = 'chats';
  renderSidebar();
}

/** Unterzeile eines Chats: Gruppe, Broadcast-Liste bzw. „über WhatsApp“. */
function chatKindText(c) {
  if (c.broadcast) return t('list_kind_broadcast');
  if (c.network) return t(c.group ? 'list_kind_net_group' : 'list_kind_net', { name: c.netLabel || c.network });
  return c.group ? t('list_kind_group') : '';
}

/** Seite neu zeichnen und den Fokus behalten (etwa nach der Farbwahl). */
function redrawChatListEditor(focusSel = null) {
  renderSidebar();
  if (focusSel) document.querySelector(focusSel)?.focus({ preventScroll: true });
}

function chatListEditSidebar() {
  const d = S.listDraft;
  if (!d) return [subHead(t('list_new_title'), () => closeChatListEditor())];
  addChatListIcons();
  const editing = !!d.id;
  const save = h('button', { class: 'pill list-save', id: 'list-save', disabled: !MeshChatLists.canSave(d) || !S.app?.connected, onclick: () => saveChatList() }, t(editing ? 'list_save' : 'list_create'));
  const name = h('input', {
    id: 'list-name',
    class: 'list-name-input',
    type: 'text',
    maxlength: String(MeshChatLists.MAX_NAME),
    placeholder: t('list_name'),
    'aria-label': t('list_name'),
    value: d.name,
    autocomplete: 'off',
    oninput: (e) => {
      d.name = e.target.value;
      save.disabled = !MeshChatLists.canSave(d) || !S.app?.connected;
    },
    onkeydown: (e) => {
      if (e.key === 'Enter' && MeshChatLists.canSave(d)) {
        e.preventDefault();
        saveChatList();
      }
    },
  });
  const emojiBtn = h(
    'button',
    {
      class: 'icon-btn list-emoji',
      id: 'list-emoji',
      title: t('list_emoji'),
      'aria-label': t('list_emoji'),
      onclick: (e) => {
        // Sonst schlösse derselbe Klick die Auswahl gleich wieder (document: Klick daneben schließt).
        e.stopPropagation();
        openEmojiPanel({
          anchor: e.currentTarget,
          onPick: (x) => {
            d.emoji = x;
            redrawChatListEditor('#list-name');
          },
        });
      },
    },
    d.emoji ? h('span', { class: 'list-emoji-char' }, d.emoji) : icon('addReaction'),
  );
  const clearEmoji = d.emoji
    ? h('button', { class: 'icon-btn list-emoji-clear', title: t('list_emoji_remove'), 'aria-label': t('list_emoji_remove'), onclick: () => { d.emoji = null; redrawChatListEditor('#list-emoji'); } }, icon('close'))
    : null;
  const colorTitle = `${t('list_color')}: ${t(`list_color_${d.color}`)}`;
  const dot = hTint(
    MeshChatLists.colorOf(d.color),
    'button',
    { class: 'list-color-btn', id: 'list-color', title: colorTitle, 'aria-label': colorTitle, 'aria-expanded': String(!!d.swatches), onclick: () => { d.swatches = !d.swatches; redrawChatListEditor('#list-color'); } },
    h('span', { class: 'list-dot big' }),
  );
  const rows = [h('div', { class: 'set-row list-name-row' }, emojiBtn, clearEmoji, name, dot)];
  if (d.swatches) {
    rows.push(
      h(
        'div',
        { class: 'set-row list-swatches', role: 'radiogroup', 'aria-label': t('list_color') },
        MeshChatLists.COLOR_NAMES.map((c) =>
          hTint(
            MeshChatLists.colorOf(c),
            'button',
            {
              class: `list-swatch${c === d.color ? ' on' : ''}`,
              role: 'radio',
              'aria-checked': String(c === d.color),
              'data-color': c,
              title: t(`list_color_${c}`),
              'aria-label': t(`list_color_${c}`),
              onclick: () => {
                d.color = c;
                d.colorChosen = true;
                redrawChatListEditor(`.list-swatch[data-color="${c}"]`);
              },
            },
            c === d.color ? icon('check') : null,
          ),
        ),
      ),
    );
  }
  if (!editing) {
    const sugg = MeshChatLists.suggestions(S.chatLists, (k) => t(`list_sugg_${k}`));
    if (sugg.length) {
      rows.push(h('div', { class: 'list-label' }, t('list_suggestions')));
      for (const s of sugg) {
        rows.push(
          hTint(
            MeshChatLists.colorOf(s.color),
            'button',
            {
              class: 'set-row list-sugg',
              'data-sugg': s.key,
              onclick: () => {
                d.name = s.name;
                d.color = s.color;
                d.colorChosen = true;
                redrawChatListEditor('#list-name');
              },
            },
            h('span', { class: 'list-dot' }),
            h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, s.name)),
          ),
        );
      }
    }
  }
  rows.push(h('div', { class: 'list-label' }, t('list_included')));
  rows.push(setRow({ iconName: 'add', title: t('list_add_chats'), chevron: false, onClick: () => pickChatListChats() }));
  rows[rows.length - 1].classList.add('list-add-chats');
  const byId = new Map((S.chats || []).map((c) => [c.id, c]));
  for (const id of d.chats) {
    const c = byId.get(id);
    if (!c) continue;
    const kind = chatKindText(c);
    rows.push(
      h(
        'div',
        { class: 'set-row list-member', 'data-chat': id },
        avatar(c.avatarId, 40, c.title, c.storyKey || c.id, c.broadcast ? 'broadcast' : !!c.group),
        h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, c.title), kind ? h('span', { class: 'set-sub' }, kind) : null),
        h(
          'button',
          {
            class: 'icon-btn list-member-remove',
            title: t('list_remove_chat', { name: c.title }),
            'aria-label': t('list_remove_chat', { name: c.title }),
            onclick: () => {
              d.chats = d.chats.filter((x) => x !== id);
              redrawChatListEditor('.list-add-chats');
            },
          },
          icon('close'),
        ),
      ),
    );
  }
  rows.push(h('p', { class: 'profile-hint list-hint' }, t('list_hint')));
  rows.push(h('div', { class: 'list-actions' }, save));
  if (editing) rows.push(setRow({ iconName: 'delete', title: t('list_delete'), danger: true, chevron: false, disabled: !S.app?.connected, onClick: () => confirmDeleteChatList({ id: d.id, name: d.name }) }));
  return [subHead(t(editing ? 'list_edit_title' : 'list_new_title'), () => closeChatListEditor()), h('div', { class: 'chat-list settings-list list-edit', id: 'list-edit' }, rows)];
}

/** „Personen oder Gruppen hinzufügen“: alle Chats der Liste zum Ankreuzen (die schon gewählten vorgewählt). */
function pickChatListChats() {
  const d = S.listDraft;
  if (!d) return;
  const chats = (S.chats || []).map((c) => ({ key: c.id, name: c.title, avatarId: c.avatarId, about: chatKindText(c) || null }));
  pickContacts(
    t('list_add_chats'),
    chats,
    (keys) => {
      // Reihenfolge: die bisherigen (sofern noch gewählt), dann die neuen.
      const chosen = new Set(keys);
      d.chats = [...d.chats.filter((id) => chosen.has(id)), ...keys.filter((id) => !d.chats.includes(id))];
      redrawChatListEditor('.list-add-chats');
    },
    t('list_pick_done'),
    { selected: d.chats, allowEmpty: true },
  );
}

/** Anlegen bzw. speichern – danach zurück zur Chatliste (eine neue Liste gleich gewählt). */
async function saveChatList() {
  const d = S.listDraft;
  if (!MeshChatLists.canSave(d)) return;
  d.busy = true;
  document.getElementById('list-save')?.setAttribute('disabled', '');
  try {
    const r = await api.rpc('chatListSet', MeshChatLists.request(d, new Set((S.chats || []).map((c) => c.id))));
    const created = !d.id;
    S.listDraft = null;
    S.sideMode = 'chats';
    // Gleich anzeigen, was gespeichert ist – das Ereignis „chatLists“ vom Handy folgt.
    await loadChatLists();
    if (created && r?.list) setChatFilter(MeshChatList.LIST_PREFIX + r.list);
    else renderSidebar();
  } catch (e) {
    d.busy = false;
    toast(errorText(e));
    document.getElementById('list-save')?.removeAttribute('disabled');
  }
}

// ------------------------------------------------------------------ „Zu Liste hinzufügen“ (Menü zum Chat)

/** Die Listen mit Häkchen; ein Klick nimmt den Chat auf bzw. heraus, das Menü bleibt offen. Darunter „Neue Liste“. */
function openAddToListMenu(chatId, point) {
  addChatListIcons();
  closeFloating();
  const c = (S.chats || []).find((x) => x.id === chatId);
  if (!c) return;
  const lists = shownChatLists();
  const items = lists.map((l) => {
    const on = MeshChatLists.inList(c, l.id);
    const btn = hTint(
      MeshChatLists.colorOf(l.color),
      'button',
      {
        role: 'menuitemcheckbox',
        'aria-checked': String(on),
        'data-list': l.id,
        onclick: async () => {
          const next = btn.getAttribute('aria-checked') !== 'true';
          btn.setAttribute('aria-checked', String(next));
          btn.querySelector('.icon')?.replaceWith(icon(next ? 'boxOn' : 'boxOff'));
          try {
            await api.rpc('chatListAdd', { list: l.id, chat: chatId, on: next });
            const chat = S.chats.find((x) => x.id === chatId);
            if (chat) {
              const ids = new Set(chat.lists || []);
              if (next) ids.add(l.id);
              else ids.delete(l.id);
              chat.lists = [...ids];
              renderChatList();
            }
          } catch (e) {
            btn.setAttribute('aria-checked', String(!next));
            btn.querySelector('.icon')?.replaceWith(icon(!next ? 'boxOn' : 'boxOff'));
            toast(errorText(e));
          }
        },
      },
      icon(on ? 'boxOn' : 'boxOff'),
      l.emoji ? null : h('span', { class: 'list-dot' }),
      h('span', {}, MeshChatLists.label(l)),
    );
    return btn;
  });
  const menu = h(
    'div',
    { class: 'menu with-icons add-to-list-menu', role: 'menu', tabindex: '-1', 'aria-label': t('list_add_to'), 'data-chat': chatId },
    lists.length ? null : h('div', { class: 'menu-note' }, t('list_none')),
    ...items,
    lists.length ? h('div', { class: 'menu-sep', role: 'separator' }) : null,
    h(
      'button',
      {
        role: 'menuitem',
        'data-action': 'newList',
        onclick: () => {
          closeFloating();
          openChatListEditor(null, [chatId]);
        },
      },
      icon('add'),
      h('span', {}, t('list_new')),
    ),
  );
  menu.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      closeFloating();
      return;
    }
    const all = [...menu.querySelectorAll('button')];
    const i = all.indexOf(document.activeElement);
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      all[(i + (e.key === 'ArrowDown' ? 1 : all.length - 1)) % all.length]?.focus();
    }
  });
  if (point) placeAtPoint(menu, point);
  else placeNear(menu, CL.rows.get(chatId) || document.body, false);
  (menu.querySelector('button') || menu).focus({ preventScroll: true });
}
