'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, toggledShut, avatar, currentChat, openChat, renderConversation,
   renderMessages, renderPanel, canUse, MeshThreads, MeshNetCaps, MeshDelivery, MeshPartial, scrollAnchor, scrollToMessage, msgById,
   readingNow, chatTime, previewNodes, replyText, saveDraftOf, draftKey, stopTyping, stopRecording, PAGE, KIND, jumpTo, mergeLatest, resumeFailedEdit,
   panelHead, whenShown, pollMessages, applyChatExtras, withMain, markRead, senderColor, refreshStarred */

/*
 * Threads wie bei Element (Matrix m.thread) am Computer – ab Stufe 36 des Handys (phonecompat.js; die Regeln ohne
 * Oberfläche stehen in threads.js):
 *
 *  - Unter einer Wurzel mit Antworten steht in der Haupt-Timeline die Zusammenfassung: Symbol, „3 Antworten“, Bild, Name und
 *    Vorschau der letzten Antwort, Zeit, Ungelesen-Punkt. Ein Klick öffnet den Thread.
 *  - Der Thread ersetzt die Timeline im Hauptbereich (Kopf „← Thread · Chatname“): oben die Wurzel als volle Nachricht,
 *    darunter „N Antworten“, dann die Antworten – dieselbe Darstellung und dieselbe Eingabeleiste wie im Chat (Anhänge,
 *    Ziehen & Ablegen, Sprachnachricht, Sticker, Umfrage, Planen …), alles mit thread an der Anfrage (threadParams).
 *    Dafür tauscht die Ansicht S.msgs: Solange ein Thread offen ist, stehen dort seine Antworten; die Haupt-Timeline wartet
 *    in S.thread.main und bekommt die Ereignisse „messages“ weiter (withMain in app.js). So gilt alles, was mit S.msgs
 *    arbeitet (Menüs, Zitate, Bearbeiten mit ↑, Vollbild …), im Thread genauso.
 *  - Die Liste „Threads“ (Alle | Meine) steht in der Leiste rechts (S.panel 'threads'); das Menü ⋮ im Chatkopf nennt die
 *    Zahl ungelesener Thread-Antworten, ein Punkt am ⋮ zeigt, dass es welche gibt.
 *  - Gelesen: Den Thread ansehen meldet nur ihn („read“ mit root), den Chat ansehen nur die Haupt-Timeline (markRead in
 *    app.js, mit der Liste der Threads als Maß, was davon ungelesen ist).
 */

const TV = { seq: 0, listSeq: 0, listTimer: null, readRoot: null, readAt: 0 };

/** Kann das Handy Threads (Stufe 36)? */
function threadsSupported() {
  return canUse('threads');
}

/** Neue Threads im Chat (MeshUp-Chats ja, Broadcast-Listen nein, Netz-Chats laut caps.thread). */
function threadsAllowed(chat = currentChat()) {
  return threadsSupported() && MeshNetCaps.thread(chat);
}

/** Wurzel des gerade offenen Threads im offenen Chat – null in der Haupt-Timeline. */
function threadRootNow() {
  return S.thread && S.thread.chat === S.open ? S.thread.root : null;
}

/** Parameter für Sende-Anfragen: {thread} im Thread, sonst nichts (ältere Handys sehen das Feld nie). */
function threadParams(root = threadRootNow()) {
  return root ? { thread: root } : {};
}

/** „Im Thread antworten“ bzw. „Thread öffnen“ zu m – {label, open, run} oder null (alte App, Broadcast, im Thread …). */
function threadActionFor(m) {
  const ok = MeshThreads.canThread(m, { supported: threadsSupported(), allowed: threadsAllowed(), inThreadView: !!S.thread, callKind: KIND.CALL });
  if (!ok) return null;
  const open = MeshThreads.action(m) === 'open';
  const root = MeshThreads.rootOf(m);
  return {
    label: open ? t('thread_open') : t('thread_reply'),
    open,
    run: () => openThread(S.open, root, { compose: !open, rootMessage: root === m.id ? m : null }),
  };
}

// ------------------------------------------------------------------ Öffnen und schließen

/**
 * Thread [root] in [chat] öffnen: ersetzt die Timeline, lädt die Antworten vom Handy („thread“, als gelesen nur, wenn man
 * hinsieht) und springt auf Wunsch zu [jump]. compose: gleich ins Eingabefeld (Im Thread antworten).
 */
async function openThread(chat, root, { jump = null, compose = false, rootMessage = null } = {}) {
  if (!chat || !root || !threadsSupported()) return;
  uncoverConversation();
  closeFloating();
  if (S.open !== chat) {
    await openChat(chat);
    if (S.open !== chat) return;
  }
  if (S.thread?.root === root) {
    if (jump) await jumpInThread(jump);
    if (compose) focusComposer();
    return;
  }
  enterThread(root, rootMessage);
  if (compose) focusComposer();
  await loadThread({ jump });
}

/** Ansicht auf den Thread umstellen (ohne Laden); die Haupt-Timeline samt Stelle und Antwort wartet in S.thread.main. */
function enterThread(root, rootMessage = null) {
  const input = document.getElementById('input');
  if (input && !S.editing) saveDraftOf(draftKey(), input);
  stopTyping();
  stopRecording(true);
  const main = S.thread
    ? S.thread.main
    : { msgs: S.msgs, hasMore: S.hasMore, anchor: scrollAnchor(document.getElementById('messages')), replyTo: S.replyTo };
  const known = rootMessage?.id === root ? rootMessage : main.msgs.find((m) => m.id === root) || null;
  S.thread = { chat: S.open, root, rootMessage: known, main, loading: true, seq: ++TV.seq };
  S.msgs = [];
  S.hasMore = false;
  S.loadingMore = false;
  S.replyTo = null;
  S.editing = null;
  renderConversation();
  if (S.panel === 'threads') renderPanel();
}

/** Antworten des offenen Threads (neu) vom Handy – auch nach einem neuen Verbinden (die Sitzung kennt ihn dann nicht mehr). */
async function loadThread({ jump = null } = {}) {
  const th = S.thread;
  if (!th) return;
  if (!S.app?.connected) {
    th.loading = false;
    renderMessages(true);
    return;
  }
  try {
    const r = await api.rpc('thread', { chat: th.chat, root: th.root, limit: PAGE, ...(readingNow() ? {} : { read: false }) });
    if (S.thread !== th) return;
    th.loading = false;
    if (Object.hasOwn(r, 'rootMessage')) th.rootMessage = r.rootMessage || null;
    const list = Array.isArray(r.messages) ? r.messages : [];
    const shown = S.msgs.length > 0;
    S.msgs = [...list, ...MeshDelivery.stillPending(S.msgs, list)];
    S.hasMore = list.length >= PAGE;
    renderMessages(!jump && !shown);
    // Eine im Thread nicht gespeicherte Bearbeitung wieder aufnehmen, wenn das Feld frei ist (actions.js).
    resumeFailedEdit();
    scheduleThreadList();
    if (jump) await jumpInThread(jump);
  } catch (e) {
    if (S.thread !== th) return;
    th.loading = false;
    renderMessages(true);
    toast(errorText(e));
  }
}

/**
 * Zurück zur Haupt-Timeline – an die Stelle, an der man sie verlassen hat; toRoot: stattdessen zur Wurzel springen („Im Chat
 * zeigen“). Der Entwurf des Threads bleibt für das nächste Mal.
 */
function closeThread({ toRoot = false } = {}) {
  const th = S.thread;
  if (!th) return;
  closeFloating();
  const input = document.getElementById('input');
  if (input && !S.editing) saveDraftOf(draftKey(), input);
  stopTyping();
  stopRecording(true);
  leaveThread();
  S.restoreScroll = toRoot ? null : th.main.anchor;
  renderConversation();
  // Zurück im Chat: eine dort nicht gespeicherte Bearbeitung wieder aufnehmen (actions.js).
  resumeFailedEdit({ enter: true });
  if (S.panel === 'threads') renderPanel();
  scheduleThreadList();
  if (toRoot) jumpTo(th.chat, th.root);
  else markRead();
}

/**
 * Thread verlassen, ohne zu zeichnen (anderer Chat, Chat zu, abgemeldet): Die Haupt-Timeline steht wieder in S.msgs, das Handy
 * schließt den Thread („threadClose“). Liefert den bisherigen Thread (mit main.anchor) oder null.
 */
function leaveThread({ notify = true } = {}) {
  const th = S.thread;
  if (!th) return null;
  S.thread = null;
  S.msgs = th.main.msgs;
  S.hasMore = th.main.hasMore;
  S.loadingMore = false;
  S.replyTo = th.main.replyTo || null;
  S.editing = null;
  if (notify && S.app?.connected) api.rpc('threadClose').catch(() => {});
  return th;
}

function focusComposer() {
  requestAnimationFrame(() => document.getElementById('input')?.focus());
}

/** Im offenen Thread zu einer Nachricht; ältere Antworten lädt er dafür nach (höchstens zehn Seiten). */
async function jumpInThread(id) {
  const th = S.thread;
  if (!th) return;
  for (let i = 0; i < 10 && S.thread === th && !msgById(id) && S.hasMore; i++) await loadMoreThread();
  if (S.thread === th && msgById(id)) scrollToMessage(id);
}

/** Ältere Antworten („threadMore“) – oben unter der Wurzel. */
async function loadMoreThread() {
  const th = S.thread;
  if (!th || S.loadingMore || !S.hasMore || !S.app?.connected) return;
  const first = S.msgs.find((m) => !m.id.startsWith('pending-'));
  if (!first) return;
  S.loadingMore = true;
  renderMessages();
  try {
    const r = await api.rpc('threadMore', { chat: th.chat, root: th.root, before: first.time + 1, limit: PAGE });
    if (S.thread !== th) return;
    const list = Array.isArray(r.messages) ? r.messages : [];
    S.msgs = MeshThreads.prependOlder(S.msgs, list);
    S.hasMore = list.length >= PAGE;
  } catch (e) {
    toast(errorText(e));
  } finally {
    if (S.thread === th) {
      S.loadingMore = false;
      renderMessages();
    }
  }
}

// ------------------------------------------------------------------ Ereignisse

/** Ereignis „threadMessages“: neuer Stand des offenen Threads (ganz oder nur Geändertes, wie „messages“). */
function onThreadMessagesEvent(m) {
  if (m.chat === S.open) scheduleThreadList();
  const th = S.thread;
  if (!th || m.chat !== th.chat || m.root !== th.root) return;
  if (Object.hasOwn(m, 'rootMessage')) th.rootMessage = m.rootMessage || null;
  const list = Array.isArray(m.messages) ? m.messages : [];
  if (m.partial) S.msgs = MeshPartial.messages(S.msgs, list, m.removed, MeshDelivery.stillPending);
  else mergeLatest(list);
  th.loading = false;
  whenShown('threadMessages', () => {
    if (S.thread !== th) return;
    renderMessages(false, { animate: true });
    pollMessages(list);
    if (S.sideMode === 'starred') refreshStarred();
    if (S.panel === 'starred' || S.panel === 'msginfo') renderPanel();
  });
  markThreadRead(true);
}

/**
 * Ereignis „messages“, während ein Thread offen ist: Es gilt der Haupt-Timeline (gezeichnet wird sie erst beim Zurückkehren).
 * Steht die Wurzel darin, übernimmt der Kopf des Threads ihren neuen Stand (bearbeitet, Reaktion …).
 */
function onMainMessagesInThread(m) {
  const th = S.thread;
  const before = MeshThreads.signature(th.main.msgs);
  withMain(() => {
    if (m.partial) S.msgs = MeshPartial.messages(S.msgs, m.messages, m.removed, MeshDelivery.stillPending);
    else mergeLatest(m.messages);
  });
  if (MeshThreads.signature(th.main.msgs) !== before) scheduleThreadList();
  const root = (m.messages || []).find((x) => x.id === th.root);
  whenShown('main-in-thread', () => {
    applyChatExtras(m);
    if (S.thread !== th) return;
    if (root) {
      // threadInfo kommt mit „threadMessages“ – die Wurzel aus der Haupt-Timeline bringt es auch mit.
      th.rootMessage = root;
      renderMessages();
    }
    pollMessages(m.messages || []);
    if (S.panel === 'starred') renderPanel();
  });
}

/**
 * Offenen Thread als gelesen melden („read“ mit root), solange das Fenster vorn ist – mit Ungelesenem darin bzw. mit [seen]
 * höchstens alle 5 s (wie markRead in app.js).
 */
function markThreadRead(seen = false) {
  const th = S.thread;
  if (!th || !S.app?.connected || !S.focused) return;
  const unread = Number(MeshThreads.info(th.rootMessage)?.unread) || 0;
  if (!unread) {
    const now = Date.now();
    if (!seen || (TV.readRoot === th.root && now - TV.readAt < 5000)) return;
    TV.readRoot = th.root;
    TV.readAt = now;
  }
  api.rpc('read', { chat: th.chat, root: th.root }).catch(() => {});
}

// ------------------------------------------------------------------ Liste der Threads

/** Liste der Threads des offenen Chats bald neu holen (mehrere Anlässe kurz hintereinander zählen einmal). */
function scheduleThreadList(delay = 400) {
  clearTimeout(TV.listTimer);
  TV.listTimer = setTimeout(refreshThreadList, delay);
}

/** „threads“ vom Handy: für die Leiste rechts, den Zähler im Menü und das Ungelesene der Haupt-Timeline (markRead). */
async function refreshThreadList() {
  clearTimeout(TV.listTimer);
  const chat = S.open;
  const c = currentChat();
  if (!chat || !c || c.broadcast || !S.app?.connected || !threadsSupported()) return;
  const seq = ++TV.listSeq;
  if (S.threadList?.chat !== chat) S.threadList = { chat, threads: null };
  try {
    const r = await api.rpc('threads', { chat });
    if (S.open !== chat || seq !== TV.listSeq) return;
    // unread: Zähler des Chats zu diesem Stand – weicht er später ab, ist die Liste alt (markRead in app.js).
    S.threadList = { chat, threads: Array.isArray(r.threads) ? r.threads : [], unread: Number(currentChat()?.unread) || 0 };
  } catch (e) {
    if (S.open !== chat || seq !== TV.listSeq) return;
    S.threadList = { chat, threads: S.threadList?.threads ?? [], unread: Number(currentChat()?.unread) || 0, error: errorText(e) };
  }
  refreshThreadBadge();
  if (S.panel === 'threads') renderPanel();
  // Jetzt ist bekannt, was davon in Threads ungelesen ist – der Rest gehört der Haupt-Timeline.
  if (!S.thread) markRead();
}

/** Liste der Threads des offenen Chats (roh vom Handy) oder null, solange sie nicht da ist. */
function threadListNow() {
  return S.threadList?.chat === S.open ? S.threadList.threads : null;
}

/** Ungelesene Thread-Antworten im offenen Chat. */
function threadUnreadCount() {
  return MeshThreads.unread(threadListNow());
}

/** Punkt am ⋮ im Chatkopf bzw. am Knopf „Alle Threads“ im Thread: ungelesene Thread-Antworten. */
function refreshThreadBadge() {
  const n = threadUnreadCount();
  for (const id of ['conv-menu', 'thread-list-btn']) document.getElementById(id)?.classList.toggle('has-dot', n > 0);
}

/** Eintrag „Threads“ für das Menü ⋮ im Chatkopf (panels.js) – mit der Zahl ungelesener Antworten; null ohne Threads. */
function threadsMenuEntry(c) {
  if (!threadsSupported() || !c || c.broadcast || c.netKind === 'status') return null;
  // Netz-Chats ohne Threads: nur, wenn trotzdem welche hereinkamen (die Daten gewinnen).
  if (!MeshNetCaps.thread(c) && !threadListNow()?.length) return null;
  const n = threadUnreadCount();
  return h(
    'button',
    { onclick: () => { closeFloating(); openThreadsPanel(); } },
    icon('thread'),
    h('span', {}, t('threads')),
    n > 0 ? h('span', { class: 'menu-count', 'aria-label': t('thread_unread', { count: n }) }, n > 99 ? '99+' : String(n)) : null,
  );
}

/** Leiste rechts mit allen Threads des Chats. */
function openThreadsPanel() {
  if (!S.open) return;
  S.panel = 'threads';
  renderPanel();
  refreshThreadList();
}

/** Bild zu einem Absender: das an der Nachricht, das eigene bzw. das seines Einzelchats. */
function threadAvatarId(key, m = null) {
  if (m?.senderAvatarId) return m.senderAvatarId;
  if (!key) return null;
  if (key === S.profile?.key || m?.outgoing) return S.profile?.avatarId ?? null;
  return S.chats.find((c) => !c.group && c.id === key)?.avatarId ?? S.msgs.find((x) => x.senderKey === key && x.senderAvatarId)?.senderAvatarId ?? null;
}

/** Vorschau einer Wurzel bzw. Antwort: wie im Zitat („📷 Bildunterschrift“), gelöscht als Hinweis. */
function threadPreviewNodes(m) {
  if (!m) return t('thread_root_unavailable');
  if (m.deleted) return m.outgoing ? t('deleted_mine') : t('deleted');
  return previewNodes(replyText(m), m.kind);
}

function renderThreadsPanel(panel) {
  const chat = S.open;
  const threads = threadListNow();
  const filter = S.threadFilter === 'mine' ? 'mine' : 'all';
  const old = panel.querySelector('.thread-list');
  const top = old ? old.scrollTop : 0;
  const seg = h(
    'div',
    { class: 'seg-buttons', role: 'radiogroup', 'aria-label': t('threads') },
    [
      ['all', t('threads_filter_all')],
      ['mine', t('threads_filter_mine')],
    ].map(([key, label]) =>
      h(
        'button',
        { type: 'button', role: 'radio', 'aria-checked': String(filter === key), class: filter === key ? 'on' : '', onclick: () => { S.threadFilter = key; renderPanel(); } },
        filter === key ? icon('check') : null,
        h('span', {}, label),
      ),
    ),
  );
  let body;
  if (!threads) {
    body = [h('div', { class: 'spinner center' })];
  } else {
    const list = MeshThreads.list(threads, filter);
    body = list.length
      ? list.map((x) => threadRowEl(x))
      : [
          h(
            'div',
            { class: 'thread-empty' },
            h('span', { class: 'thread-empty-badge' }, icon('thread')),
            h('b', {}, filter === 'mine' ? t('threads_empty_mine') : t('threads_empty')),
            filter === 'mine' ? null : h('span', {}, t('threads_empty_hint')),
          ),
        ];
  }
  const listEl = h('div', { class: 'panel-body thread-list', role: 'list' }, body);
  panel.replaceChildren(panelHead(t('threads')), h('div', { class: 'thread-filter' }, seg), listEl);
  listEl.scrollTop = top;
  if (!threads && S.threadList?.chat !== chat) refreshThreadList();
}

/** Zeile der Liste: Wurzel (Bild, Name, Zeit, Text), darunter Zahl und letzte Antwort, ungelesen hervorgehoben. */
function threadRowEl(x) {
  const r = x.rootMessage;
  const name = r ? (r.outgoing ? t('you') : r.sender || '') : '';
  const open = S.thread?.root === x.root;
  return h(
    'button',
    {
      class: `thread-row${open ? ' on' : ''}${x.unread ? ' unread' : ''}`,
      type: 'button',
      role: 'listitem',
      'aria-current': open ? 'true' : null,
      onclick: () => openThread(S.open, x.root, { rootMessage: r }),
    },
    avatar(threadAvatarId(r?.senderKey, r), 36, name, r?.senderKey || x.root),
    h(
      'div',
      { class: 'thread-row-main' },
      h('div', { class: 'thread-row-head' }, h('span', { class: 'thread-row-name', style: r && !r.outgoing ? { color: senderColor(r.senderKey) } : null }, r ? name : t('thread_root_unavailable')), h('span', { class: 'thread-row-time' }, chatTime(x.lastAt || r?.time || 0))),
      r ? h('div', { class: 'thread-row-text' }, threadPreviewNodes(r)) : null,
      h(
        'div',
        { class: 'thread-row-sum' },
        icon('thread'),
        h('span', { class: 'ts-count' }, t('thread_replies', { count: x.count })),
        x.lastSender ? h('span', { class: 'thread-row-last' }, h('span', { class: 'thread-row-who' }, `${x.lastSender}: `), previewNodes(x.lastText, x.lastKind)) : null,
        x.unread ? h('span', { class: 'badge', 'aria-label': t('thread_unread', { count: x.unread }) }, x.unread > 99 ? '99+' : String(x.unread)) : null,
      ),
    ),
  );
}

// ------------------------------------------------------------------ Im Verlauf

/** Zusammenfassung unter einer Wurzel in der Haupt-Timeline (Zeile im Verlauf); null ohne Antworten. */
function threadSummaryRow(m, grouped) {
  const i = MeshThreads.info(m);
  if (!i) return null;
  const unread = Number(i.unread) > 0;
  const who = i.lastSenderKey || '';
  const button = h(
    'button',
    {
      class: `thread-summary${unread ? ' unread' : ''}`,
      type: 'button',
      title: t('thread_open'),
      onclick: (e) => {
        e.stopPropagation();
        openThread(S.open, m.id, { rootMessage: m });
      },
    },
    icon('thread'),
    h('span', { class: 'ts-count' }, t('thread_replies', { count: i.count })),
    i.lastSender ? avatar(threadAvatarId(who), 20, i.lastSender, who) : null,
    i.lastSender ? h('span', { class: 'ts-name' }, i.lastSender) : null,
    h('span', { class: 'ts-text' }, previewNodes(i.lastText || '', i.lastKind)),
    i.lastAt ? h('span', { class: 'ts-time' }, chatTime(i.lastAt)) : null,
    unread ? h('span', { class: 'ts-dot', role: 'img', 'aria-label': t('thread_unread', { count: i.unread }) }) : null,
  );
  return h('div', { class: `thread-summary-row ${m.outgoing ? 'out' : 'in'}${grouped && !m.outgoing ? ' gutter' : ''}`, 'data-time': m.time, 'data-root': m.id }, button);
}

/** Trenner unter der Wurzel in der Thread-Ansicht: „3 Antworten“ bzw. „Noch keine Antworten“. */
function threadSepEl(n) {
  return h('div', { class: 'thread-sep', role: 'separator' }, h('span', {}, n > 0 ? t('thread_replies', { count: n }) : t('thread_no_replies')));
}

/** Zahl der Antworten im offenen Thread: laut Wurzel, sonst die geladenen. */
function threadReplyCount() {
  const th = S.thread;
  const loaded = S.msgs.filter((m) => !m.id.startsWith('pending-') && !m.system).length;
  const known = Number(MeshThreads.info(th?.rootMessage)?.count) || 0;
  return Math.max(known, loaded);
}

/** Kopf der Thread-Ansicht: ← zurück, „Thread“ mit dem Chat darunter, alle Threads, Menü (Im Chat zeigen, Alle Threads). */
function threadHeadEl(chat) {
  const head = h(
    'div',
    { class: 'conv-head thread-head' },
    h('button', { class: 'icon-btn thread-back', title: t('thread_back'), 'aria-label': t('thread_back'), onclick: () => closeThread() }, icon('back')),
    h(
      'div',
      { class: 'conv-who thread-who', title: t('thread_show_in_chat'), onclick: () => closeThread({ toRoot: true }) },
      h('span', { class: 'thread-badge' }, icon('thread')),
      h('div', { class: 'who' }, h('div', { class: 'name' }, t('thread')), h('div', { class: 'status' }, chat?.title || '')),
    ),
    h('button', { class: 'icon-btn', id: 'thread-list-btn', title: t('threads_all'), 'aria-label': t('threads_all'), onclick: () => (S.panel === 'threads' ? closePanelFromThread() : openThreadsPanel()) }, icon('thread')),
    h('button', { class: 'icon-btn', id: 'thread-menu', title: t('menu'), 'aria-label': t('menu'), onclick: (e) => { e.stopPropagation(); openThreadMenu(e.currentTarget); } }, icon('more')),
  );
  head.querySelector('#thread-list-btn').classList.toggle('has-dot', threadUnreadCount() > 0);
  return head;
}

function closePanelFromThread() {
  S.panel = null;
  renderPanel();
}

/** Name des Chats im Kopf des Threads nachziehen (neue Chatliste). */
function updateThreadHead(chat) {
  const status = document.querySelector('.thread-head .who .status');
  if (status && status.textContent !== (chat?.title || '')) status.textContent = chat?.title || '';
}

function openThreadMenu(anchor) {
  if (toggledShut('.menu.thread-menu')) return;
  if (!S.thread) return;
  const item = (label, iconName, fn) => h('button', { onclick: () => { closeFloating(); fn(); } }, icon(iconName), h('span', {}, label));
  placeNear(h('div', { class: 'menu with-icons thread-menu' }, item(t('thread_show_in_chat'), 'chat', () => closeThread({ toRoot: true })), item(t('threads_all'), 'thread', () => openThreadsPanel())), anchor, false);
}

/**
 * Sprung zu einer Nachricht, die nicht in der Haupt-Timeline steht und deren Thread unbekannt ist (Suchtreffer, markierte
 * Nachricht von einem Handy, das thread dort nicht mitschickt): in den Threads suchen, die danach noch Antworten bekamen.
 * true, wenn gefunden (der Thread ist dann offen und die Nachricht im Bild).
 */
async function findInThreads(chat, messageId, time = 0) {
  if (!threadsSupported() || S.open !== chat) return false;
  await refreshThreadList();
  for (const x of MeshThreads.candidates(threadListNow(), time, 10)) {
    if (S.open !== chat) return false;
    try {
      const r = await api.rpc('thread', { chat, root: x.root, limit: 200, read: false });
      if ((r.messages || []).some((m) => m.id === messageId)) {
        await openThread(chat, x.root, { jump: messageId, rootMessage: r.rootMessage || x.rootMessage });
        return true;
      }
    } catch {
      return false;
    }
  }
  // Keinen gefunden: Das Handy soll keinen der abgefragten Threads offen halten.
  if (S.app?.connected && !S.thread) api.rpc('threadClose').catch(() => {});
  return false;
}
