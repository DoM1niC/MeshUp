'use strict';
/* global feedFromChat, messageFeedPost, floatTop, api, S, h, icon, t, toast, errorText, closeFloating, anchorShut, placeNear, dialog, KIND, STATUS, fmtTime, avatar, renderComposer, renderMessages,
   openReactions, copyImageMessage, saveMessageFile, openMessageFile, overlayRoot, replyText, quoteEl, setStarred, setPinned, quoteThumb, canUse,
   lockTitle, openPanel, closePanel, panelHead, sameDay, isYesterday, fmtDayMonth, fmtFull, plainText, emojiCount, bigEmojiEl, bubbleEl, tickIcon,
   fmtShort, metaEl, currentChat, avatarKind, MeshDelivery, cardEl, openCard, saveCard, netBadge, MeshNetCaps, MeshMentions, setFieldMentions, editMentionsOf,
   MeshStoryMedia, messageStatus, isSticker, canCutOut, cutOutPhoto, stickerEl, MeshLazy, MeshStickerPanel, msgById, threadActionFor,
   threadParams, threadRootNow, MeshForwardPick, reactionGlyph, MeshNetPolls, reactionsEl, draftKey, fieldMentions, autosize, composerChanged */

/*
 * Was man mit einer Nachricht tun kann (Menü per Rechtsklick oder ⌄): antworten, reagieren,
 * kopieren, speichern, weiterleiten, bearbeiten, Info, löschen – dazu Umfragen anzeigen, abstimmen
 * und erstellen. Erlaubt ist nur, was auch die App erlaubt; das Handy rechnet es aus (canEdit …).
 */

/** feature: nötige Funktion der App auf dem Handy (phonecompat.js) – fehlt sie, ist der Eintrag gesperrt. */
function menuButton(label, iconName, onClick, danger = false, feature = null) {
  const locked = !!feature && !canUse(feature);
  return h(
    'button',
    { class: danger ? 'danger' : '', disabled: locked, title: locked ? lockTitle(feature, label) : null, onclick: () => { closeFloating(); onClick(); } },
    iconName ? icon(iconName) : null,
    h('span', {}, label),
  );
}

/**
 * Wo die Reaktionsleiste nach einem Rechtsklick erscheint: über der Blase der Nachricht. Reine Emojis, Sticker und Videonotizen
 * haben keine Blase, Bilder eines Albums stehen als Kachel ([data-mid]) in dessen Zeile – dann über diesem Inhalt, notfalls
 * über der Zeile. Bisher blieb die Leiste bei Nachrichten ohne Blase einfach aus.
 */
function reactionAnchor(m) {
  const id = CSS.escape(m.id);
  const row = document.querySelector(`.msg[data-id="${id}"]`);
  return document.querySelector(`.msg [data-mid="${id}"]`) || row?.querySelector('.bubble, .big-emoji, .sticker, .vnote') || row;
}

/** Menü zu einer Nachricht – an einem Element oder an der Mausposition. */
function openMessageMenu(m, anchor, point) {
  if (anchorShut(anchor)) return;
  const items = [];
  if (!m.deleted && m.kind !== KIND.CALL && !m.system) {
    // Netz-Chats: Antworten und Reaktionen nur, wenn das Netz sie kennt (netcaps.js).
    const chat = currentChat();
    if (MeshNetCaps.allows(chat, 'reply')) items.push(menuButton(t('reply'), 'reply', () => startReply(m)));
    // In einer Broadcast-Liste sähe niemand eine Reaktion – reagiert wird im Einzelchat.
    if (!chat?.broadcast && MeshNetCaps.allows(chat, 'react')) items.push(menuButton(t('react'), 'emoji', () => openReactions(m, anchor || reactionAnchor(m))));
  }
  // „Im Thread antworten“ bzw. „Thread öffnen“ (Stufe 36, threadview.js) – nur, wo es Threads gibt; ältere Handys: gar nicht.
  const thread = threadActionFor(m);
  if (thread) items.splice(Math.min(1, items.length), 0, menuButton(thread.label, 'thread', thread.run));
  const sticker = isSticker(m);
  // Wie in der App: Text, Bildunterschrift bzw. die Frage einer Umfrage.
  if (!sticker && !m.deleted && m.text && (m.kind === KIND.TEXT || m.kind === KIND.IMAGE || m.kind === KIND.FILE || m.kind === KIND.POLL)) {
    items.push(menuButton(t('copy_text'), 'copy', () => api.copyText(m.text).then(() => toast(t('text_copied')))));
  }
  // KI (Stufe 69, assistant.js): „Vorlesen“ und der Text einer umgewandelten Sprachnachricht.
  const aloud = MeshAssistant.menuItem(m);
  if (aloud) items.push(aloud);
  const transcript = MeshAssistant.transcriptOf(m);
  if (transcript) items.push(menuButton(t('transcribe_copy'), 'copy', () => api.copyText(transcript).then(() => toast(t('text_copied')))));
  // „Einmal ansehen“ lässt sich weder kopieren noch speichern.
  if (!sticker && !m.deleted && m.kind === KIND.IMAGE && !m.viewOnce) {
    items.push(menuButton(t('copy_image'), 'image', () => copyImageMessage(m)));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  if (canCutOut(m)) items.push(menuButton(t('sticker_cutout_photo'), 'sticker', () => cutOutPhoto(m), false, 'stickers'));
  // Sprachnachricht bzw. Funkspruch als Ogg/Opus wie „Speichern“ in der App (ohne „voice“ ist es „Einmal ansehen“).
  if (!m.deleted && m.kind === KIND.VOICE && m.voice && !m.viewOnce) {
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m)));
  }
  if (!sticker && !m.deleted && m.kind === KIND.FILE && m.file) {
    items.push(menuButton(t('open'), 'open', () => openMessageFile(m), false, 'files'));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  // Kontakt bzw. Termin als Karten-Nachricht: wie die Knöpfe in der Karte (.vcf/.ics); als Datei gilt das Menü oben.
  if (!m.deleted && (m.kind === KIND.CONTACT || m.kind === KIND.EVENT) && m.card && !m.card.file && cardEl(m)) {
    items.push(menuButton(t('open'), 'open', () => openCard(m)));
    items.push(menuButton(t('save_as'), 'download', () => saveCard(m)));
  }
  // Foto bzw. Video als eigener Status (panels.js messageStatus) – Videos erst ab Stufe 18 wie bei „Fotos & Videos“.
  const statusKind = sticker ? null : MeshStoryMedia.fromMessage(m);
  if (statusKind) items.push(menuButton(t('post_as_status'), 'status', () => messageStatus(m), false, statusKind === 'video' ? 'storyVideo' : 'status'));
  // Als eigener Beitrag in den Feed (Stufe 62, feed.js): eine Textnachricht, bis zu vier Fotos (Album) oder ein Video.
  if (feedFromChat(m)) items.push(menuButton(t('feed_from_chat'), 'feed', () => messageFeedPost(m)));
  // Album wie in der App als Ganzes: Markieren, Weiterleiten und Löschen gelten allen Teilen – Kopieren und Speichern dem
  // angeklickten Foto bzw. Video. Sind alle schon markiert, nimmt der Stern die Markierung wieder weg.
  const album = albumOf(m);
  const parts = album || [m];
  const starrable = parts.filter((x) => x.canStar);
  const starred = starrable.length > 0 && starrable.every((x) => x.starred);
  if (starrable.length) items.push(menuButton(starred ? t('unstar') : t('star'), 'star', () => setStarred(starrable, !starred)));
  if (m.canPin) items.push(menuButton(m.pinned ? t('unpin') : t('pin'), 'pin', () => setPinned(m, !m.pinned)));
  const forwardable = parts.filter((x) => x.forwardable);
  if (forwardable.length) items.push(menuButton(t('forward'), 'forward', () => forwardDialog(forwardable), false, 'manage'));
  if (m.canEdit) items.push(menuButton(t('edit'), 'edit', () => startEdit(m), false, 'manage'));
  if (m.poll) items.push(menuButton(t('view_votes'), 'poll', () => votersDialog(m), false, 'polls'));
  // Eigene, noch offene Umfrage: beenden (Funktionsstufe 6 auf dem Handy).
  if (m.poll?.canClose && !m.deleted) items.push(menuButton(t('poll_close'), 'lock', () => closePollDialog(m), true, 'pollEnd'));
  if (m.reactions?.length) items.push(menuButton(t('reactions'), 'emoji', () => reactorsDialog(m), false, 'manage'));
  if (m.outgoing && !m.deleted && !m.system && m.kind !== KIND.CALL) items.push(menuButton(t('message_info'), 'info', () => openMessageInfo(m), false, 'manage'));
  if (m.outgoing && m.status === STATUS.FAILED) items.push(menuButton(t('retry'), 'send', () => api.rpc('retry', { message: m.id }).catch((e) => toast(errorText(e))), false, 'manage'));
  // „Für alle löschen“ beim Album nur, wenn es bei jedem Teil geht.
  if (!m.system) items.push(menuButton(t('delete'), 'delete', () => deleteDialog(album ? { canRevoke: album.every((x) => x.canRevoke) } : m, parts.map((x) => x.id)), true, 'manage'));
  if (!items.length) return;
  const menu = h('div', { class: 'menu with-icons' }, items);
  document.querySelector(`.msg[data-id="${CSS.escape(m.id)}"]`)?.classList.add('menu-open');
  if (point) {
    // An der Maus; gemessen ohne die laufende Einblend-Animation, es wächst aus der Ecke an der Maus.
    document.body.append(menu);
    const left = Math.min(point.x, window.innerWidth - menu.offsetWidth - 8);
    const top = Math.max(floatTop(), Math.min(point.y, window.innerHeight - menu.offsetHeight - 8));
    menu.style.left = `${left}px`;
    menu.style.top = `${top}px`;
    menu.style.transformOrigin = `${Math.round(point.x - left)}px ${Math.round(point.y - top)}px`;
  } else {
    placeNear(menu, anchor, false);
  }
  if (sticker) MeshLazy.run('stickers', () => MeshStickerPanel.menuItems(m, menu));
}

/** Alle Teile des Albums, in dessen Zeile [m] im Verlauf steht (data-ids, siehe messageRow); null = kein Album. */
function albumOf(m) {
  const row = document.querySelector(`.msg[data-ids~="${CSS.escape(m.id)}"]`);
  const list = row ? row.dataset.ids.split(' ').map(msgById).filter(Boolean) : [];
  return list.length > 1 ? list : null;
}

/**
 * Am roten Ausrufezeichen einer nicht gesendeten Nachricht (failedEl): erneut senden – vom Handy
 * wie dort mit „Erneut senden“, beim Album alle nicht gesendeten Teile – oder löschen.
 */
function openFailedMenu(list, anchor) {
  closeFloating();
  const ids = list.map((x) => x.id);
  const retry = async () => {
    for (const id of ids) {
      try {
        await api.rpc('retry', { message: id });
      } catch (e) {
        toast(errorText(e));
        return;
      }
    }
  };
  const menu = h(
    'div',
    { class: 'menu with-icons failed-menu' },
    // Nicht .menu-info – die ergänzt update.js im ⋮-Menü um Version und Updates.
    h('div', { class: 'menu-title' }, t('not_sent')),
    menuButton(t('retry'), 'send', retry),
    menuButton(t('delete'), 'delete', () => deleteDialog(list[0], ids), true),
  );
  anchor.closest('.msg')?.classList.add('menu-open');
  placeNear(menu, anchor, false);
}

function startReply(m) {
  S.editing = null;
  S.replyTo = m;
  renderComposer();
  document.getElementById('input')?.focus();
}

/** draft: {text, mentions} statt des Texts der Nachricht – eine Bearbeitung, die nicht gespeichert wurde (resumeFailedEdit). */
function startEdit(m, draft = null) {
  S.replyTo = null;
  S.editing = m;
  renderComposer();
  const input = document.getElementById('input');
  if (input) {
    input.value = draft ? draft.text : m.text || '';
    // Erwähnungen bleiben beim Bearbeiten erhalten (und lassen sich ergänzen, mentionsuggest.js).
    setFieldMentions(input, draft ? draft.mentions : editMentionsOf(m));
    input.focus();
    input.selectionStart = input.selectionEnd = input.value.length;
    input.dispatchEvent(new Event('input'));
  }
}

/** Bearbeitung speichern; mentions = Erwähnungen im Feld (Stufe 21, ältere Handys überlesen sie). */
async function saveEdit(raw, mentionsIn = []) {
  const m = S.editing;
  if (!m) return;
  // Ansicht (Chat bzw. Thread darin), in der bearbeitet wurde – dorthin gehört der Text, falls das Speichern scheitert.
  const view = draftKey();
  S.editing = null;
  renderComposer();
  const { text, mentions } = MeshMentions.trimmed(raw, mentionsIn, raw.length);
  const same = JSON.stringify(mentions) === JSON.stringify(editMentionsOf(m));
  if (!text || (text === (m.text || '').trim() && same)) return resumeFailedEdit();
  try {
    await api.rpc('edit', { message: m.id, text, ...(mentions.length || !same ? { mentions } : {}) });
  } catch (e) {
    toast(errorText(e));
    // Nicht gespeichert: Der bearbeitete Text bleibt gemerkt und kommt zurück ins Bearbeiten-Feld dieser Nachricht.
    S.failedEdits.set(view, { id: m.id, text, mentions });
  }
  resumeFailedEdit();
}

/**
 * Eine Bearbeitung, die nicht gespeichert wurde (S.failedEdits, je Ansicht die letzte), wieder aufnehmen – sobald es passt
 * (delivery.js editRetry): gleich nach dem Fehler, wenn das Feld frei ist; sonst nach dem Senden bzw. dem Ende einer anderen
 * Bearbeitung, oder wenn man den Chat wieder betritt (enter). Gibt es die Nachricht nicht mehr, geht der Text in den Entwurf.
 */
function resumeFailedEdit({ enter = false } = {}) {
  if (!S.failedEdits.size || !S.open) return;
  const view = draftKey();
  const f = S.failedEdits.get(view);
  if (!f) return;
  const input = document.getElementById('input');
  const th = S.thread;
  const action = MeshDelivery.editRetry({
    message: msgById(f.id),
    loading: !S.app?.connected || (th ? !!th.loading : S.loading === S.open),
    hasMore: S.hasMore,
    editing: !!S.editing,
    recording: !!S.recording,
    field: !!input,
    fieldText: input?.value || '',
    enter,
  });
  if (action === 'wait') return;
  S.failedEdits.delete(view);
  if (action === 'resume') {
    startEdit(msgById(f.id), f);
    return;
  }
  // Nachricht gelöscht bzw. nicht mehr bearbeitbar: Der Text geht nicht verloren – vor den Entwurf (mentions.js restored).
  const now = S.editing || !input ? { text: S.drafts.get(view) || '', mentions: S.draftMentions.get(view) || [] } : { text: input.value, mentions: fieldMentions(input) };
  const r = MeshMentions.restored(f.text, f.mentions, now.text, now.mentions);
  S.drafts.set(view, r.text);
  if (r.mentions.length) S.draftMentions.set(view, r.mentions);
  else S.draftMentions.delete(view);
  if (input && !S.editing) {
    input.value = r.text;
    setFieldMentions(input, r.mentions);
    autosize(input);
    composerChanged();
  }
}

/** Löschen für mich oder alle; ids = mehrere zugleich (die nicht gesendeten Teile eines Albums). */
function deleteDialog(m, ids = [m.id]) {
  const buttons = [h('button', { onclick: () => overlay.remove() }, t('cancel'))];
  const run = (everyone) => {
    overlay.remove();
    api.rpc('delete', { messages: ids, everyone }).catch((e) => toast(errorText(e)));
  };
  buttons.push(h('button', { class: 'danger', onclick: () => run(false) }, t('delete_for_me')));
  if (m.canRevoke) buttons.push(h('button', { class: 'danger', onclick: () => run(true) }, t('delete_for_everyone')));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog', role: 'dialog' }, h('h3', {}, t('delete_title')), h('p', {}, m.canRevoke ? t('delete_text_everyone') : t('delete_text')), h('div', { class: 'buttons wrap' }, buttons)),
  );
  overlayRoot().append(overlay);
}

/**
 * Weiterleiten an einen oder mehrere Chats (wie in der App mit „Weitergeleitet“). Ab Stufe 15 wie in der App auch an
 * Kontakte ohne Chat: Die Auswahl kommt dann vom Handy („forwardTargets“ – Zuletzt, Kontakte und „Über WhatsApp“ mit den
 * Kontakten des Netzes, Favoriten oben; die Suche nach Namen und Nummern läuft dort), und wer noch keinen Chat hat,
 * bekommt ihn beim Weiterleiten. Ab Stufe 38 wie die App heute (forwardpick.js): oben „Zuletzt kontaktiert“, darunter
 * „Weitere Chats“, Kontakte ohne Chat nur beim Suchen, sonst ein Hinweis unter der Liste. Ältere Handys: wie bisher nur
 * die Chats aus der Chatliste.
 *
 * Für Status (Stufe 23, storyTargetsDialog) mit [opts]: title, note (Hinweis über der Liste), targetsFor (an
 * „forwardTargets“ als for – dann ohne „Zuletzt kontaktiert“), send(targets) → Antwort wie „forward“ und done(r) →
 * Meldung. Liefert das Overlay.
 */
function forwardDialog(messages, opts = {}) {
  const chosen = new Map(); // ID → Titel (bleibt, auch wenn die Suche das Ziel gerade ausblendet)
  let query = '';
  let rich = !!opts.send || canUse('forwardContacts');
  // Stufe 38: „Zuletzt kontaktiert“ – nicht für eine eigene Auswahl (for: storyShare, Stufe 23).
  const contacted = !opts.targetsFor && canUse('forwardContacted');
  let picked = null; // Antwort von „forwardTargets“
  let asked = 0;
  let searchTimer = null;
  let pollTimer = null;
  let sending = false;
  const list = h('div', { class: 'pick-list' });
  const sendBtn = h('button', { class: 'send', title: opts.title || t('forward'), disabled: true }, icon('send'));
  const footer = h('div', { class: 'pick-footer' }, h('span', { class: 'pick-names' }), sendBtn);
  const search = h('input', {
    type: 'search',
    placeholder: t('search'),
    oninput: (e) => {
      query = e.target.value.trim();
      if (!rich) return render();
      clearTimeout(searchTimer);
      searchTimer = setTimeout(load, 200);
    },
  });
  const close = () => {
    clearTimeout(searchTimer);
    clearTimeout(pollTimer);
    overlay.remove();
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && close() },
    h(
      'div',
      { class: 'dialog pick', role: 'dialog' },
      h('div', { class: 'pick-head' }, h('h3', {}, opts.title || t('forward_to')), h('button', { class: 'icon-btn', onclick: close }, icon('close'))),
      opts.note ? h('p', { class: 'pick-note' }, opts.note) : null,
      h('label', { class: 'search' }, icon('search'), search),
      list,
      footer,
    ),
  );

  function toggle(id, title, on) {
    if (on) chosen.set(id, title);
    else chosen.delete(id);
    render();
  }

  function row(id, title, sub, avatarEl, badge) {
    return h(
      'label',
      { class: `pick-row${chosen.has(id) ? ' on' : ''}`, 'data-id': id },
      h('input', { type: 'checkbox', checked: chosen.has(id), onchange: (e) => toggle(id, title, e.target.checked) }),
      avatarEl,
      h('span', { class: 'pick-title' }, title, sub ? h('small', {}, sub) : null),
      badge,
    );
  }

  /** Ältere Handys: die Chats aus der Chatliste des Computers. */
  function chatRows() {
    const q = query.toLowerCase();
    const chats = S.chats.filter((c) => !c.anonymous && (!c.group || c.active) && (!q || c.title.toLowerCase().includes(q)));
    // Netz-Chats (über eine Bridge): Plakette „über WhatsApp“ wie in der Chatliste.
    return chats.map((c) => row(c.id, c.title, null, avatar(c.avatarId, 40, c.title, c.id, avatarKind(c)), netBadge(c)));
  }

  function sectionLabel(sec) {
    if (sec.section === 'network') return t('forward_via', { name: sec.network || t('forward_contacts') });
    return t(`forward_${sec.section}`);
  }

  /** Ab Stufe 15: die Abschnitte vom Handy (ab Stufe 38 ohne Suche ohne die Kontakte ohne Chat, dafür der Hinweis). */
  function targetRows() {
    if (!picked) return [h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))];
    const shown = MeshForwardPick.view(picked, query, contacted);
    const rows = [];
    for (const sec of shown.sections) {
      rows.push(h('div', { class: 'list-label pick-section' }, sectionLabel(sec)));
      for (const tg of sec.targets || []) {
        // Im Abschnitt des Netzes sagt die Überschrift „Über WhatsApp“, sonst die Plakette an der Zeile.
        const badge = sec.section !== 'network' && tg.netLabel ? netBadge({ network: tg.netLabel, netLabel: tg.netLabel }) : null;
        const kind = tg.broadcast ? 'broadcast' : !!tg.group;
        rows.push(row(tg.id, tg.title, tg.subtitle, avatar(tg.avatarId ?? null, 40, tg.title, tg.id, kind), badge));
      }
    }
    if (shown.loading) {
      const last = shown.sections.at(-1);
      if (!(last?.section === 'network' && last.network === shown.loading)) rows.push(h('div', { class: 'list-label pick-section' }, t('forward_via', { name: shown.loading })));
      rows.push(h('div', { class: 'pick-loading' }, h('div', { class: 'spinner small' }), h('span', {}, t('forward_contacts_loading'))));
    }
    // Noch keine Chats, aber Kontakte für die Suche: nur der Hinweis („Noch keine Chats oder Kontakte“ stimmte nicht).
    if (shown.hint) rows.push(h('p', { class: 'pick-search-hint' }, t('forward_search_hint')));
    else if (!rows.length) rows.push(h('div', { class: 'empty-list' }, query ? t('forward_no_results', { query }) : t('forward_empty')));
    return rows;
  }

  function render() {
    list.replaceChildren(...(rich ? targetRows() : chatRows()));
    footer.querySelector('.pick-names').textContent = [...chosen.values()].join(', ');
    sendBtn.disabled = chosen.size === 0 || sending;
    sendBtn.classList.toggle('busy', sending);
    footer.classList.toggle('on', chosen.size > 0);
  }

  /** Auswahl vom Handy holen; kommt die Kontaktliste des Netzes noch, kurz darauf noch einmal. */
  async function load() {
    const mine = ++asked;
    clearTimeout(pollTimer);
    try {
      const r = await api.rpc('forwardTargets', MeshForwardPick.request(query, { targetsFor: opts.targetsFor, contacted }));
      if (mine !== asked || !overlay.isConnected) return;
      picked = r;
      render();
      // Ab Stufe 38 ohne Suche nicht nachfragen: Die Kontakte im Netz zeigt die Liste erst beim Suchen (das fragt neu).
      if (r.loading && (query || !contacted)) pollTimer = setTimeout(load, 1500);
    } catch (e) {
      if (mine !== asked || !overlay.isConnected) return;
      // Status (Stufe 23): ohne die Auswahl vom Handy geht es nicht.
      if (opts.send) {
        close();
        toast(errorText(e));
        return;
      }
      // Kennt das Handy die Anfrage doch nicht: wie bisher nur die Chats.
      rich = false;
      render();
    }
  }

  async function sendRich() {
    sending = true;
    render();
    try {
      // Ziele ohne Chat bekommen ihn jetzt (Kontakte im Netz über die Bridge, höchstens 15 s) – solange dreht der Knopf.
      const r = opts.send ? await opts.send([...chosen.keys()]) : await api.rpc('forward', { messages: messages.map((m) => m.id), targets: [...chosen.keys()] });
      close();
      const notes = [];
      if (r.failed?.length) notes.push(t('forward_no_chat', { names: r.failed.map((f) => f.title).join(', '), reason: r.failed[0].reason || '' }));
      if (r.chats && opts.done) notes.push(opts.done(r));
      else if (r.chats) notes.push(r.skipped ? t('forward_partial', { sent: r.sent, skipped: r.skipped }) : t('forwarded_to', { count: r.chats }));
      toast(notes.join(' · '));
    } catch (e) {
      sending = false;
      if (overlay.isConnected) render();
      toast(errorText(e));
    }
  }

  sendBtn.onclick = async () => {
    if (!chosen.size || sending) return;
    if (rich) return sendRich();
    close();
    try {
      const r = await api.rpc('forward', { messages: messages.map((m) => m.id), chats: [...chosen.keys()] });
      toast(r.skipped ? t('forward_partial', { sent: r.sent, skipped: r.skipped }) : t('forwarded_to', { count: chosen.size }));
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  if (rich) load();
  search.focus();
  return overlay;
}

/**
 * Status in Chats teilen bzw. weiterleiten (Stufe 23) wie im Menü ⋮ des Betrachters der App: [share] = „In Chat teilen“
 * (nur die ID des Status, Ziele ohne Netz-Chats und Pseudonyme), sonst „Weiterleiten“ als Foto bzw. Video. Liefert das
 * Overlay (der Betrachter hält an, solange es offen ist).
 */
function storyTargetsDialog(story, share, own) {
  return forwardDialog(null, {
    title: t(share ? 'status_share_title' : 'status_forward_title'),
    note: t(share ? (own ? 'status_share_note_own' : 'status_share_note') : own ? 'status_forward_note_own' : 'status_forward_note'),
    targetsFor: share ? 'storyShare' : null,
    send: (targets) => api.rpc(share ? 'storyShare' : 'storyForward', { story: story.id, targets }),
    done: (r) => {
      if (r.pending) return t('status_forward_pending');
      if (r.skipped) return t(share ? 'status_share_partial' : 'forward_partial', { sent: r.sent, skipped: r.skipped });
      return t(share ? 'status_shared_to' : 'forwarded_to', { count: r.chats });
    },
  });
}

// ------------------------------------------------------------------ Nachrichteninfo

/**
 * Nachrichteninfo wie bei WhatsApp am Computer in der Leiste rechts: oben die Nachricht auf dem
 * Chat-Hintergrund, darunter im Einzelchat „Gelesen“ und „Zugestellt“ (bei Sprachnachrichten auch
 * „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“), in Gruppen je Mitglied nach Stand geordnet.
 */
function openMessageInfo(m) {
  S.infoMessage = m.id;
  openPanel('msginfo');
}

/** „gerade eben“, „vor 53 Minuten“, „Heute, 14:05“, „Gestern, 14:05“ oder Datum und Uhrzeit; ohne Zeit „–“. */
function infoTime(time) {
  if (!time) return '–';
  const ago = Date.now() - time;
  if (ago < 60000) return t('info_just_now');
  if (ago < 3600000) return t('info_minutes_ago', { count: Math.floor(ago / 60000) });
  const clock = fmtTime.format(time);
  if (sameDay(time, Date.now())) return t('info_today_at', { time: clock });
  if (isYesterday(time)) return t('info_yesterday_at', { time: clock });
  const date = new Date(time).getFullYear() === new Date().getFullYear() ? fmtDayMonth.format(time) : fmtFull.format(time);
  return t('info_date_at', { date, time: clock });
}

/** Noch nicht zugestellt: der Grund vom Handy (neuere Apps), sonst unterwegs über andere Geräte oder wartend. */
function infoPending(x) {
  return MeshDelivery.reasonText(x.pending, x.name, Date.now(), t) || (x.sent ? t('info_in_transit', { time: fmtTime.format(x.sent) }) : t('info_waiting'));
}

/** Darunter klein: seit wann unterwegs, an andere Geräte mitgegeben, Ablauf (nur mit Grund vom Handy). */
function infoPendingDetails(x) {
  const text = MeshDelivery.detailsText(x.pending, Date.now(), t);
  return text ? h('div', { class: 'info-sub info-details' }, text) : null;
}

/** Zugestellt: wie die Nachricht ankam, mit kleinem Symbol (neuere Apps); sonst nichts. */
function infoRoute(x) {
  const text = MeshDelivery.routeText(x.route, t);
  if (!text) return null;
  const name = MeshDelivery.routeIcon(x.route);
  return h('div', { class: 'info-sub info-route' }, name ? icon(name) : null, h('span', {}, text));
}

/** Unter „Noch nicht zugestellt“: wie Nachrichten ohne Server reisen (nur mit Grund vom Handy, sonst wie bisher). */
function infoExplain() {
  return h('div', { class: 'info-sub info-explain' }, t('delivery_explain'));
}

/** Die Nachricht als Blase wie im Chat, auf dem Chat-Hintergrund – Zeit und Häkchen darin (wie MessagePreview der App). */
function infoPreviewEl(m) {
  const count = plainText(m) ? emojiCount(m.text) : 0;
  const content = count ? bigEmojiEl(m, count, false) : isSticker(m) ? stickerEl(m, false) : bubbleEl(m, false);
  return h('div', { class: 'msginfo-preview' }, h('div', { class: `msg ${m.outgoing ? 'out' : 'in'} first last` }, h('div', { class: 'msg-col' }, content, reactionsEl(m))));
}

/** Symbol zum Stand: blaues Mikrofon (abgespielt), Eins (geöffnet), Häkchen, Uhr. */
function infoIcon(kind) {
  switch (kind) {
    case 'played':
      return icon('mic', 'tick read');
    case 'opened':
      return h('span', { class: 'vo-icon small' }, '1');
    case 'read':
      return tickIcon(STATUS.READ);
    case 'delivered':
      return tickIcon(STATUS.DELIVERED);
    case 'sent':
      return tickIcon(STATUS.SENT);
    case 'failed':
      return tickIcon(STATUS.FAILED);
    default:
      return tickIcon(STATUS.PENDING);
  }
}

/** Was es zusätzlich zu Gelesen/Zugestellt gibt: bei Sprachnachrichten „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“. */
function infoExtra(m) {
  if (m.viewOnce) return 'opened';
  return m.kind === KIND.VOICE ? 'played' : null;
}

/** Einzelchat: ein Eintrag je Stand mit Zeitpunkt bzw. „–“; bei „Zugestellt“ der Weg bzw. der Grund. */
function infoDirectEls(m, r) {
  const x = r.receipts[0] || {};
  const extra = infoExtra(m);
  const pending = !x.delivered && r.receipts.length > 0;
  const row = (kind, label, time, ...more) =>
    h('div', { class: 'msginfo-status' }, infoIcon(kind), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, label), h('div', { class: 'info-sub' }, infoTime(time)), ...more));
  return [
    h(
      'div',
      { class: 'info-card msginfo-card' },
      extra ? row(extra, t(extra === 'played' ? 'info_played' : 'info_opened'), x.opened) : null,
      row('read', t('info_read'), x.read),
      pending
        ? row('delivered', t('info_delivered'), x.delivered, h('div', { class: 'info-sub' }, infoPending(x)), infoPendingDetails(x), x.pending ? infoExplain() : null)
        : row('delivered', t('info_delivered'), x.delivered, x.delivered ? infoRoute(x) : null),
    ),
  ];
}

/** Titel eines Abschnitts der Nachrichteninfo wie in der App: Symbol des Stands und Text in der Akzentfarbe über der Gruppe. */
function infoHead(kind, title) {
  return h('div', { class: 'list-label msginfo-head' }, infoIcon(kind), h('span', {}, title));
}

/** Gruppe: Abschnitte „Abgespielt von“/„Geöffnet von“, „Gelesen von“, „Zugestellt an“, „Ausstehend“ – je Titel und Gruppe. */
function infoGroupEls(m, r) {
  const extra = infoExtra(m);
  const stage = (x) => (extra && x.opened ? extra : x.read ? 'read' : x.delivered ? 'delivered' : 'pending');
  const sections = [
    extra ? { kind: extra, title: t(extra === 'played' ? 'info_played_by' : 'info_opened_by'), time: (x) => infoTime(x.opened) } : null,
    { kind: 'read', title: t('info_read_by'), time: (x) => infoTime(x.read) },
    { kind: 'delivered', title: t('info_delivered_to'), time: (x) => infoTime(x.delivered) },
    { kind: 'pending', title: t('info_pending'), time: infoPending },
  ].filter(Boolean);
  const out = sections.flatMap((s) => {
    const list = r.receipts.filter((x) => stage(x) === s.kind);
    if (!list.length) return [];
    return [
      infoHead(s.kind, s.title),
      h(
        'div',
        { class: 'info-card msginfo-card' },
        list.map((x) =>
          h(
            'div',
            { class: 'info-row' },
            avatar(x.avatarId, 40, x.name, x.key),
            h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.name), h('div', { class: 'info-sub' }, s.time(x)), s.kind === 'pending' ? infoPendingDetails(x) : infoRoute(x)),
          ),
        ),
        // Wie Nachrichten ohne Server reisen: als Hinweis-Zeile der Gruppe (SettingsNote in der App).
        s.kind === 'pending' && list.some((x) => x.pending) ? infoExplain() : null,
      ),
    ];
  });
  return out.length ? out : [h('div', { class: 'info-card msginfo-card' }, h('div', { class: 'info-sub' }, t('no_receipts')))];
}

/**
 * Netz-Chat (über eine Bridge), wie in der App: Plakette „über WhatsApp“, darunter nur, was das Netz gemeldet hat – im
 * Einzelchat „Gelesen“, „Zugestellt“ und „Gesendet“, in Gruppen „Gelesen von“ je Mitglied mit Profilbild und „Gesendet“ –
 * und als Hinweis, was es nicht meldet. Ein älteres Handy schickt kein „net“: dann „Gesendet“ laut Häkchen und der Hinweis
 * aufs Update (MeshDelivery.netLegacy).
 */
function infoNetEls(m, r, chat) {
  const net = r.net || MeshDelivery.netLegacy(m, chat);
  const group = r.net ? !!r.group : !!chat?.group;
  const label = net.label || net.network || '';
  const row = (kind, title, sub) =>
    h('div', { class: 'msginfo-status' }, infoIcon(kind), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, title), h('div', { class: 'info-sub' }, sub)));
  const out = [h('div', { class: 'msginfo-net' }, netBadge({ network: net.network || label, netLabel: label }))];
  if (net.state === 'sending') {
    out.push(h('div', { class: 'info-card msginfo-card' }, row('pending', t('info_sending'), t('info_net_waiting'))));
  } else if (net.state === 'failed') {
    out.push(h('div', { class: 'info-card msginfo-card' }, row('failed', t('info_not_sent'), net.error || '–')));
  } else if (!group) {
    out.push(h('div', { class: 'info-card msginfo-card' }, MeshDelivery.netDirectRows(net, infoTime, t).map((x) => row(x.kind, x.label, x.value))));
  } else {
    const receipts = r.net ? r.receipts || [] : [];
    const stage = (x) => (x.opened ? 'played' : x.read ? 'read' : x.delivered ? 'delivered' : null);
    const sections = [
      { kind: 'played', title: t('info_played_by'), time: (x) => x.opened },
      { kind: 'read', title: t('info_read_by'), time: (x) => x.read },
      { kind: 'delivered', title: t('info_delivered_to'), time: (x) => x.delivered },
    ];
    for (const s of sections) {
      const list = receipts.filter((x) => stage(x) === s.kind).sort((a, b) => (s.time(b) || 0) - (s.time(a) || 0));
      const unknown = s.kind === 'read' && net.readByUnknown;
      if (!list.length && !unknown) continue;
      out.push(infoHead(s.kind, s.title));
      if (list.length) {
        out.push(
          h(
            'div',
            { class: 'info-card msginfo-card' },
            list.map((x) =>
              h('div', { class: 'info-row' }, avatar(x.avatarId, 40, x.name, x.key), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.name), h('div', { class: 'info-sub' }, infoTime(s.time(x))))),
            ),
          ),
        );
      }
      // Wie in der App unter der Gruppe: Gelesen haben (auch) andere, die das Netz nicht nennt.
      if (unknown) out.push(h('div', { class: 'info-sub msginfo-unknown' }, t('info_read_by_unknown')));
    }
    out.push(h('div', { class: 'info-card msginfo-card' }, row('sent', t('info_sent'), infoTime(net.sent))));
  }
  // Was das Netz nicht meldet: Hinweise unter den Gruppen wie in der App.
  const hints = (net.hints || []).map((x) => MeshDelivery.netHintText(x, label, t)).filter(Boolean);
  if (hints.length) out.push(h('div', { class: 'msginfo-hints' }, hints.map((text) => h('div', { class: 'msginfo-hint' }, icon('info'), h('span', {}, text)))));
  return out;
}

async function renderMessageInfoPanel(panel) {
  const chat = S.open;
  const id = S.infoMessage;
  const m = msgById(id);
  if (!m) {
    // Gelöscht oder anderer Chat geöffnet.
    closePanel();
    return;
  }
  const fill = (children) => panel.replaceChildren(panelHead(t('message_info')), h('div', { class: 'panel-body msginfo info-list' }, infoPreviewEl(m), children));
  if (!panel.querySelector('.msginfo')) fill([h('div', { class: 'spinner center' })]);
  try {
    const r = await api.rpc('info', { message: id });
    if (S.open !== chat || S.panel !== 'msginfo' || S.infoMessage !== id) return;
    // Netz-Chat: nur, was das Netz meldet (neuere Handys schicken „net“, ältere nicht – dann laut Chat).
    const info = currentChat();
    if (r.net || info?.network) fill(infoNetEls(m, r, info));
    else fill(r.group ? infoGroupEls(m, r) : infoDirectEls(m, r));
  } catch (e) {
    fill([h('div', { class: 'empty-list' }, errorText(e))]);
  }
}

async function reactorsDialog(m) {
  try {
    const r = await api.rpc('reactors', { message: m.id });
    simpleDialog(
      t('reactions'),
      r.reactions.map((x) =>
        h(
          'div',
          { class: 'info-row' },
          // Ankündigungsgruppe: Reaktionen der anderen nur als Zähler (others) – ohne Gesicht, mit Gruppensymbol.
          x.others ? avatar(null, 36, '', null, true) : avatar(null, 36, x.name, x.key),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.others ? t('others_members', { count: x.others }) : x.mine ? t('you') : x.name), x.mine ? h('div', { class: 'info-sub link', onclick: () => { document.querySelector('.overlay')?.remove(); api.rpc('react', { message: m.id, emoji: null }); } }, t('tap_to_remove')) : null),
          h('span', { class: 'info-emoji' }, reactionGlyph(x)),
        ),
      ),
    );
  } catch (e) {
    toast(errorText(e));
  }
}

function simpleDialog(title, children) {
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog list', role: 'dialog' }, h('div', { class: 'pick-head' }, h('h3', {}, title), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))), h('div', { class: 'dialog-scroll' }, children)),
  );
  overlayRoot().append(overlay);
  return overlay;
}

// ------------------------------------------------------------------ Umfragen

/** Bis zu drei Profilbilder der zuletzt Wählenden, leicht übereinander – der neueste vorn. */
function voterStack(people) {
  if (!people?.length) return null;
  // Umgekehrt eingefügt und von rechts nach links gelegt: So liegt der neueste links und obenauf.
  return h('span', { class: 'poll-voters' }, [...people].reverse().map((p) => avatar(p.avatarId, 20, p.name, p.key)));
}

/** Zu Ende – vom Ersteller beendet (Endstand da) oder nach der Uhr des Computers abgelaufen? */
function pollEnded(p, now = Date.now()) {
  return !!p.closedAt || (!!p.endsAt && p.endsAt <= now);
}

/** Kalendertage von [from] bis [to] (0 = heute, 1 = morgen). */
function calendarDays(from, to) {
  const a = new Date(from);
  const b = new Date(to);
  a.setHours(0, 0, 0, 0);
  b.setHours(0, 0, 0, 0);
  return Math.round((b - a) / 86400000);
}

/** Zeile unter der Frage wie in der App: „Endet heute um 18:00“, „… morgen um …“, „Endet in 3 Tagen“, „Beendet“, „Endergebnis“. */
function pollStatus(p, now = Date.now()) {
  if (p.closedAt) return t('poll_final');
  if (!p.endsAt) return '';
  if (p.endsAt <= now) return t('poll_ended');
  const days = calendarDays(now, p.endsAt);
  if (days === 0) return t('poll_ends_today', { time: fmtTime.format(p.endsAt) });
  if (days === 1) return t('poll_ends_tomorrow', { time: fmtTime.format(p.endsAt) });
  return t('poll_ends_in_days', { count: days });
}

/** „Beendet am 3. Oktober 2026, 15:40“ bzw. „Endet am …“ für die Abstimmungsdetails; ohne Laufzeit und offen leer. */
function pollEndLine(p, now = Date.now()) {
  const at = (x) => `${fmtFull.format(x)}, ${fmtTime.format(x)}`;
  if (p.closedAt) return t('poll_ended_at', { date: at(p.closedAt) });
  if (p.endsAt && p.endsAt <= now) return t('poll_ended_at', { date: at(p.endsAt) });
  if (p.endsAt) return t('poll_ends_at', { date: at(p.endsAt) });
  return '';
}

/** Zum nächsten Ende (oder um Mitternacht, „heute“/„morgen“) einer gezeigten Umfrage neu zeichnen – auch ohne neue Daten. */
let pollTimer = null;
let pollTimerAt = 0;
function schedulePollRender(p, now = Date.now()) {
  if (p.closedAt || !p.endsAt || p.endsAt <= now) return;
  const midnight = new Date(now);
  midnight.setHours(24, 0, 0, 0);
  const at = Math.min(p.endsAt, midnight.getTime());
  if (pollTimer && pollTimerAt > now && pollTimerAt <= at) return;
  clearTimeout(pollTimer);
  pollTimerAt = at;
  pollTimer = setTimeout(() => {
    pollTimer = null;
    pollTimerAt = 0;
    renderMessages();
  }, Math.max(500, at - now + 50));
}

/**
 * Netz-Umfragen mit Ergebnissen über die Bridge (Stufe 43, netpolls.js – Telegram): beim Anzeigen nachfragen, höchstens alle
 * 30 s je Umfrage; solange welche im offenen Chat stehen, alle 30 s erneut. Neue Zahlen kommen mit „messages“.
 */
let askNetPoll = null;
let netPollTimer = null;
function refreshNetPoll(id, force = false) {
  if (!canUse('netPollResults')) return;
  askNetPoll ||= MeshNetPolls.createAsker((mid, f) => api.rpc(MeshNetPolls.REQUEST, { message: mid, ...(f ? { force: true } : {}) }).catch(() => {}));
  askNetPoll(id, force);
  if (netPollTimer) return;
  netPollTimer = setInterval(() => {
    const shown = (S.msgs || []).filter((x) => MeshNetPolls.isNet(x.poll) && !x.deleted);
    if (!shown.length) {
      clearInterval(netPollTimer);
      netPollTimer = null;
      return;
    }
    if (!document.hidden) shown.forEach((x) => askNetPoll(x.id));
  }, MeshNetPolls.REFRESH_MS);
}

/** „Umfrage beenden?“ – danach kann niemand mehr abstimmen; das Handy schickt den Endstand an alle im Chat. */
function closePollDialog(m) {
  dialog({
    title: t('poll_close_title'),
    text: t('poll_close_text'),
    confirm: t('poll_close_confirm'),
    danger: true,
    onConfirm: () => api.rpc('pollClose', { message: m.id }).catch((e) => toast(errorText(e))),
  });
}

/** Zuletzt gezeigter Anteil je Antwort (Nachricht → Anteile 0…1): Der Balken wächst von dort zum neuen Stand. */
const POLL_SHOWN = new Map();

/**
 * Umfrage in der Blase wie in der App (M3 Expressive): oben Symbol und Art in der Akzentfarbe („Wähle eine Option aus.“),
 * mit Laufzeit „Endet heute um 18:00“ usw., darunter die Frage groß; je Antwort eine eingelassene Kachel, die der Anteil
 * der Stimmen von links füllt (wächst beim Ändern mit, die eigene Wahl kräftiger und fett), rechts die Profilbilder der
 * Wählenden und die Anzahl. Unten die Zahl der Stimmen und „Stimmen ansehen“ als tonale Pille. Klick stimmt ab bzw.
 * ändert die Stimme; zu Ende „Beendet“ bzw. „Endergebnis“, gesperrt, die meisten mit Pokal.
 */
function pollEl(m) {
  const p = m.poll;
  const now = Date.now();
  // Stufe 43: Zahlen über die Bridge (Wählende ohne Namen), „Beendet“ laut Netz.
  const net = MeshNetPolls.isNet(p);
  if (net && !m.deleted) refreshNetPoll(m.id);
  const netClosed = MeshNetPolls.closed(p) && !pollEnded(p, now);
  const ended = pollEnded(p, now) || netClosed;
  schedulePollRender(p, now);
  const most = ended ? Math.max(0, ...p.options.map((o) => o.count)) : 0;
  const vote = (index) => {
    // Die Blase kann von einer früheren, gleich gebliebenen Liste stammen: am aktuellen Stand abstimmen.
    const p = (msgById(m.id) || m).poll;
    if (pollEnded(p) || MeshNetPolls.closed(p)) return;
    const mine = new Set(p.options.map((o, i) => (o.mine ? i : -1)).filter((i) => i >= 0));
    const had = mine.size > 0;
    if (mine.has(index)) mine.delete(index);
    else if (p.multiple) mine.add(index);
    else {
      mine.clear();
      mine.add(index);
    }
    // Sofort zeigen; der richtige Stand kommt gleich vom Handy.
    const me = p.options.flatMap((o) => o.recent || []).find((r) => r.mine) || { key: S.profile?.key, name: S.profile?.name, avatarId: S.profile?.avatarId, mine: true };
    p.options.forEach((o, i) => {
      const was = o.mine;
      o.mine = mine.has(i);
      o.count += (o.mine ? 1 : 0) - (was ? 1 : 0);
      const others = (o.recent || []).filter((r) => !r.mine);
      o.recent = (o.mine ? [me, ...others] : others).slice(0, 3);
    });
    p.voters += (mine.size > 0 ? 1 : 0) - (had ? 1 : 0);
    renderMessages();
    api.rpc('vote', { message: m.id, choices: [...mine] }).catch((e) => toast(errorText(e)));
  };
  // Anteil an allen, die abgestimmt haben; beim ersten Zeichnen steht er gleich da (wie animateFloatAsState in der App).
  const shares = p.options.map((o) => (p.voters ? Math.min(1, o.count / p.voters) : 0));
  const before = POLL_SHOWN.get(m.id) || shares;
  POLL_SHOWN.set(m.id, shares);
  const pct = (x) => `${Math.round(x * 1000) / 10}%`;
  const total = net ? MeshNetPolls.total(p) : p.voters || 0;
  return h(
    'div',
    { class: 'poll' },
    h(
      'div',
      { class: 'poll-head' },
      h('div', { class: 'poll-hint' }, icon(ended ? 'lock' : 'poll'), netClosed ? t('poll_ended') : ended ? pollStatus(p, now) : p.multiple ? t('poll_multiple') : t('poll_single')),
      !ended && p.endsAt ? h('div', { class: 'poll-hint poll-ends-line' }, icon('schedule'), pollStatus(p, now)) : null,
      h('div', { class: 'poll-q' }, m.text || ''),
    ),
    h(
      'div',
      { class: 'poll-opts' },
      p.options.map((o, i) => {
        const opt = h(
          'button',
          {
            class: `poll-opt${o.mine ? ' mine' : ''}`,
            role: p.multiple ? 'checkbox' : 'radio',
            'aria-checked': o.mine ? 'true' : 'false',
            disabled: m.deleted || ended,
            onclick: () => vote(i),
          },
          h('span', { class: 'poll-mark' }, o.mine ? icon('check') : null),
          h('span', { class: 'poll-text' }, o.text),
          voterStack(o.recent),
          most > 0 && o.count === most ? h('span', { class: 'poll-star', title: t('poll_leading'), role: 'img', 'aria-label': t('poll_leading') }, icon('trophy')) : null,
          h('span', { class: 'poll-count' }, String(o.count)),
        );
        // Füllung von links (style.css): von --from (zuletzt gezeigt) auf --share.
        opt.style.setProperty('--share', pct(shares[i]));
        opt.style.setProperty('--from', pct(before[i] ?? shares[i]));
        return opt;
      }),
    ),
    h(
      'div',
      { class: 'poll-foot' },
      net ? h('span', { class: 'poll-anon' }, t('netpoll_anonymous_votes', { votes: t('votes_n', { count: total }) })) : h('span', { class: 'poll-total' }, t('votes_n', { count: total })),
      metaEl(m),
      h('button', { class: 'poll-votes', onclick: () => votersDialog(m) }, t('view_votes')),
    ),
  );
}

/** Zeitpunkt einer Stimme wie in der App: „gerade eben“, „vor 5 Min.“, heute die Uhrzeit, „Gestern, 14:05“, sonst Datum. */
function voteTime(at, now = Date.now()) {
  const ago = now - at;
  if (ago < 60000) return t('just_now');
  if (ago < 3600000) return t('minutes_ago', { count: Math.floor(ago / 60000) });
  if (sameDay(at, now)) return fmtTime.format(at);
  if (isYesterday(at)) return t('yesterday_at', { time: fmtTime.format(at) });
  return `${fmtShort.format(at)}, ${fmtTime.format(at)}`;
}

/** Offene „Abstimmungsdetails“: Nachricht, zuletzt gesehener Stand der Umfrage und Neuladen. */
let openVotes = null;

/** Stand einer Umfrage aus der Nachricht – ändert er sich, sind neue Stimmen da. */
const pollSignature = (m) => JSON.stringify(m?.poll ?? null);

/**
 * „Abstimmungsdetails“ wie in der App: die Frage, je Antwort die Anzahl (Stern bei den meisten) und wer
 * wann gewählt hat. Bleibt offen live: Neue Stimmen (Ereignis „messages“, pollMessages) laden nach; nur
 * geänderte Antworten werden ersetzt, die Bildlaufposition bleibt, Zeitangaben laufen weiter.
 */
async function votersDialog(m) {
  let r;
  try {
    r = await api.rpc('votes', { message: m.id });
  } catch (e) {
    toast(errorText(e));
    return;
  }
  const question = h('div', { class: 'votes-question' });
  const endLine = h('div', { class: 'votes-end' });
  // Stufe 43: Netz-Umfrage mit Zahlen über die Bridge – wer abgestimmt hat, sagt das Netz nicht.
  const netNote = h('div', { class: 'votes-end votes-anon' });
  // Eigene, offene Umfrage: unten „Umfrage beenden“ (ab Stufe 6 auf dem Handy).
  const closeRow = h('div', { class: 'votes-close-row' }, h('button', { class: 'votes-close', onclick: () => closePollDialog(m) }, t('poll_close')));
  const overlay = simpleDialog(t('poll_details'), [question]);
  overlay.querySelector('.dialog').classList.add('votes-dialog');
  const scroll = overlay.querySelector('.dialog-scroll');
  let cards = [];
  let shown = '';
  const render = () => {
    const now = Date.now();
    const json = JSON.stringify(r);
    if (json !== shown) {
      shown = json;
      question.textContent = r.question || m.text || '';
      const most = Math.max(0, ...r.options.map((o) => MeshNetPolls.optionCount(o)));
      const top = scroll.scrollTop;
      // Je Antwort eine Karte; unveränderte bleiben stehen (kein Flackern der Profilbilder).
      cards = r.options.map((o, i) => {
        const key = JSON.stringify([o, most > 0 && MeshNetPolls.optionCount(o) === most]);
        return cards[i]?.key === key ? cards[i] : { key, el: votesCard(o, most) };
      });
      netNote.replaceChildren(...(r.netResults ? [h('div', {}, t('netpoll_anonymous_votes', { votes: t('votes_n', { count: MeshNetPolls.total(r) }) })), h('div', {}, t('netpoll_anonymous_note'))] : []));
      netNote.hidden = !r.netResults;
      scroll.replaceChildren(question, endLine, netNote, ...cards.map((c) => c.el), closeRow);
      scroll.scrollTop = top;
    }
    endLine.textContent = pollEndLine(r, now) || (MeshNetPolls.closed(r) ? t('poll_ended') : '');
    endLine.hidden = !endLine.textContent;
    closeRow.hidden = !(r.canClose && canUse('pollEnd'));
    scroll.querySelectorAll('.votes-row').forEach((row) => {
      const at = Number(row.dataset.at);
      row.querySelector('.info-sub').textContent = voteTime(at, now);
    });
  };
  render();
  let busy = false;
  let again = false;
  const refresh = async () => {
    if (busy) {
      again = true;
      return;
    }
    busy = true;
    try {
      do {
        again = false;
        r = await api.rpc('votes', { message: m.id });
        if (overlay.isConnected) render();
      } while (again && overlay.isConnected);
    } catch {
      // Nicht mehr da oder Handy weg: der zuletzt gezeigte Stand bleibt stehen.
    } finally {
      busy = false;
    }
  };
  openVotes = { id: m.id, signature: pollSignature(msgById(m.id) || m), overlay, refresh };
  // „gerade eben“ und „vor N Min.“ laufen weiter, solange die Details offen sind (wie in der App).
  const clock = setInterval(() => (overlay.isConnected ? render() : clearInterval(clock)), 20000);
}

function votesCard(o, most) {
  const count = MeshNetPolls.optionCount(o);
  return h(
    'div',
    { class: 'votes-card' },
    h(
      'div',
      { class: 'votes-head' },
      h('b', {}, o.text),
      most > 0 && count === most ? h('span', { class: 'votes-star', title: t('poll_leading') }, icon('trophy')) : null,
      h('span', { class: 'votes-count' }, t('votes_n', { count })),
    ),
    o.voters.map((v) =>
      h(
        'div',
        { class: 'votes-row', 'data-at': String(v.at) },
        avatar(v.avatarId, 36, v.name, v.key),
        h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, v.mine ? t('you') : v.name)),
        h('span', { class: 'info-sub' }, voteTime(v.at)),
      ),
    ),
    // Ankündigungsgruppe: Stimmen der anderen nur als Zahl (others) – eine Zeile ohne Zeit (votes-others, nicht votes-row: deren Zeit läuft mit).
    o.others > 0
      ? h(
          'div',
          { class: 'votes-others' },
          avatar(null, 36, '', null, true),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, t('others_members', { count: o.others }))),
        )
      : null,
  );
}

/**
 * Neue Nachrichtenliste des offenen Chats: Hat sich die Umfrage der offenen Abstimmungsdetails geändert,
 * neu laden. Liegt sie außerhalb der mitgeschickten neuesten Nachrichten, bei jedem Ereignis nachsehen –
 * gezeichnet wird ohnehin nur, wenn sich etwas geändert hat.
 */
function pollMessages(messages) {
  const open = openVotes;
  if (!open) return;
  if (!open.overlay.isConnected) {
    openVotes = null;
    return;
  }
  const m = messages.find((x) => x.id === open.id);
  if (m) {
    const signature = pollSignature(m);
    if (signature === open.signature) return;
    open.signature = signature;
  }
  open.refresh();
}

/**
 * „Abstimmung erstellen“ wie in der App: Frage, Antworten in umrandeten Feldern – sobald man ins letzte
 * tippt, kommt darunter ein neues (bis 12) –, am Griff umsortieren, mit × entfernen, mehrere Antworten
 * erlauben und runder Senden-Knopf (erst mit Frage und zwei Antworten aktiv). Schließen (×, Escape,
 * Klick daneben) fragt mit Eingabe erst „Umfrage verwerfen?“.
 */
function pollDialog() {
  const chat = S.open;
  if (!chat) return;
  // Im Thread erstellt (Stufe 36): Die Umfrage geht in diesen Thread.
  const thread = threadRootNow();
  closeFloating();
  const MAX = 12;
  const options = ['', ''];
  let dragFrom = -1;
  const question = h('input', { type: 'text', class: 'poll-input', maxlength: '255', placeholder: t('poll_question') });
  const list = h('div', { class: 'poll-fields' });
  const multi = h('input', { type: 'checkbox', class: 'switch', role: 'switch', checked: true });
  // „Endet“ wie in der App: Nie, Laufzeiten ab dem Senden oder ein eigener Zeitpunkt – nur, wenn das Handy es kann (Stufe 6).
  const HOUR = 3600000;
  const ends = h(
    'select',
    { class: 'poll-ends-select', 'aria-label': t('poll_ends') },
    [
      ['never', t('poll_ends_never')],
      [String(HOUR), t('poll_ends_hour')],
      [String(24 * HOUR), t('poll_ends_day')],
      [String(72 * HOUR), t('poll_ends_3days')],
      [String(168 * HOUR), t('poll_ends_week')],
      ['custom', t('poll_ends_custom')],
    ].map(([value, label]) => h('option', { value }, label)),
  );
  const localValue = (ms) => {
    const d = new Date(ms - new Date(ms).getTimezoneOffset() * 60000);
    return d.toISOString().slice(0, 16);
  };
  const custom = h('input', { type: 'datetime-local', class: 'poll-input poll-ends-custom', hidden: true, 'aria-label': t('poll_ends_custom') });
  const endError = h('div', { class: 'poll-ends-error', hidden: true }, t('poll_ends_past'));
  ends.onchange = () => {
    custom.hidden = ends.value !== 'custom';
    if (!custom.hidden) {
      custom.min = localValue(Date.now());
      if (!custom.value) custom.value = localValue(Date.now() + HOUR);
    }
    endError.hidden = true;
  };
  custom.oninput = () => {
    endError.hidden = true;
  };
  // Netz-Chats (Stufe 12): ohne Laufzeit – WhatsApp kennt weder Laufzeit noch Beenden.
  const withEnd = canUse('pollEnd') && !currentChat()?.network;
  const endsRow = withEnd ? [h('label', { class: 'poll-ends' }, h('span', {}, t('poll_ends')), ends), custom, endError] : [];
  /** Ende in ms nach der Uhr des Computers; null = ohne, NaN = eigener Zeitpunkt ungültig oder vorbei. */
  const endsAt = () => {
    if (!withEnd || ends.value === 'never') return null;
    const now = Date.now();
    if (ends.value === 'custom') {
      const at = new Date(custom.value).getTime();
      return Number.isFinite(at) && at > now ? at : NaN;
    }
    return now + Number(ends.value);
  };
  const send = h('button', { class: 'poll-send', title: t('send'), 'aria-label': t('send'), disabled: true }, icon('send'));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.requestClose() },
    h(
      'div',
      { class: 'dialog list poll-dialog', role: 'dialog' },
      h('div', { class: 'pick-head' }, h('h3', {}, t('create_poll')), h('button', { class: 'icon-btn', onclick: () => overlay.requestClose() }, icon('close'))),
      h(
        'div',
        { class: 'dialog-scroll' },
        h('div', { class: 'poll-label' }, t('poll_question_label')),
        question,
        h('div', { class: 'poll-label' }, t('poll_options')),
        list,
        h('label', { class: 'poll-switch' }, h('span', {}, t('poll_allow_multiple')), multi),
        endsRow,
      ),
      h('div', { class: 'poll-send-row' }, send),
    ),
  );
  const clean = () => [...new Set(options.map((o) => o.trim()).filter(Boolean))];
  // Wie bei WhatsApp: Mit Eingabe erst nachfragen; Abbrechen kehrt ins Feld von vorher zurück.
  overlay.requestClose = () => {
    if (!question.value.trim() && !options.some((o) => o.trim())) {
      overlay.remove();
      return;
    }
    const focused = document.activeElement;
    const ask = dialog({ title: t('poll_discard_title'), confirm: t('poll_discard'), danger: true, onConfirm: () => overlay.remove(), onCancel: () => focused?.focus() });
    ask.requestClose = () => {
      ask.remove();
      focused?.focus();
    };
    // Fokus aus dem Feld darunter – sonst tippte man dort weiter; Enter bricht ab, verwirft also nichts.
    ask.querySelector('.buttons button')?.focus();
  };
  const update = () => {
    send.disabled = !(question.value.trim() && clean().length >= 2);
  };
  /** Unten genau ein leeres Feld (bis zur Höchstzahl), mindestens zwei Felder. */
  const normalize = () => {
    while (options.length > 2 && !options.at(-1).trim() && !options.at(-2).trim()) options.pop();
    if (options.at(-1).trim() && options.length < MAX) options.push('');
  };
  function remove(i) {
    if (options.length > 2) options.splice(i, 1);
    else options[i] = '';
    normalize();
    render();
  }
  function render(focus = -1) {
    list.replaceChildren(
      ...options.map((value, i) => {
        const filled = !!value.trim();
        const input = h('input', {
          type: 'text',
          class: 'poll-input',
          maxlength: '100',
          placeholder: t('poll_add'),
          value,
          oninput: (e) => {
            const before = options.length;
            options[i] = e.target.value;
            normalize();
            // Neues oder weggefallenes Feld, Griff und × erscheinen oder verschwinden: neu aufbauen, Fokus bleibt.
            if (options.length !== before || filled !== !!e.target.value.trim()) render(i);
            update();
          },
          onblur: () => {
            // Ein geleertes Feld mitten in der Liste verschwindet beim Verlassen.
            if (i < options.length - 1 && !options[i]?.trim() && options.length > 2) {
              options.splice(i, 1);
              normalize();
              setTimeout(() => render(), 0);
            }
          },
        });
        const row = h(
          'div',
          { class: `poll-field${filled ? ' filled' : ''}` },
          input,
          filled ? h('button', { class: 'icon-btn', title: t('remove'), onclick: () => remove(i) }, icon('close')) : null,
          filled
            ? h(
                'span',
                {
                  class: 'poll-grip',
                  title: t('poll_reorder'),
                  // Nur am Griff ziehbar – sonst ließe sich im Feld kein Text mehr mit der Maus markieren.
                  onmousedown: () => row.setAttribute('draggable', 'true'),
                  onmouseup: () => row.removeAttribute('draggable'),
                },
                icon('drag'),
              )
            : null,
        );
        // Beim Ziehen zählt die aktuelle Stelle der Zeile, nicht die beim Aufbauen.
        const at = () => [...list.children].indexOf(row);
        row.addEventListener('dragstart', (e) => {
          dragFrom = at();
          row.classList.add('dragging');
          e.dataTransfer.effectAllowed = 'move';
        });
        row.addEventListener('dragend', () => {
          dragFrom = -1;
          render();
        });
        row.addEventListener('dragover', (e) => {
          const to = at();
          // Nur zwischen ausgefüllten Antworten; das leere Feld bleibt unten.
          if (dragFrom < 0 || !options[to]?.trim()) return;
          e.preventDefault();
          if (to === dragFrom) return;
          const [moved] = options.splice(dragFrom, 1);
          options.splice(to, 0, moved);
          // Zeilen nur umhängen statt neu bauen – sonst bricht der Browser das Ziehen ab.
          const rows = [...list.children];
          list.insertBefore(rows[dragFrom], to > dragFrom ? rows[to].nextSibling : rows[to]);
          dragFrom = to;
        });
        // Ablegen fügt sonst Text ins Feld darunter ein.
        row.addEventListener('drop', (e) => e.preventDefault());
        return row;
      }),
    );
    if (focus >= 0) {
      const input = list.querySelectorAll('input')[focus];
      input?.focus();
      input?.setSelectionRange(input.value.length, input.value.length);
    }
    update();
  }
  question.oninput = update;
  send.onclick = async () => {
    const end = endsAt();
    if (Number.isNaN(end)) {
      endError.hidden = false;
      custom.focus();
      return;
    }
    overlay.remove();
    try {
      await api.rpc('poll', { chat, question: question.value.trim(), options: clean(), multiple: multi.checked, ...threadParams(thread), ...(end ? { endsAt: end } : {}) });
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  question.focus();
}
