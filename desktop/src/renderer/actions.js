'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, dialog, KIND, STATUS, fmtTime, avatar, renderComposer, renderMessages,
   openReactions, copyImageMessage, saveMessageFile, openMessageFile, overlayRoot, replyText, quoteEl, setStarred, setPinned, quoteThumb, canUse,
   lockTitle, openPanel, closePanel, panelHead, sameDay, isYesterday, fmtDayMonth, fmtFull, plainText, emojiCount, bigEmojiEl, bubbleEl, tickIcon */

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

/** Menü zu einer Nachricht – an einem Element oder an der Mausposition. */
function openMessageMenu(m, anchor, point) {
  closeFloating();
  const items = [];
  if (!m.deleted && m.kind !== KIND.CALL && !m.system) {
    items.push(menuButton(t('reply'), 'reply', () => startReply(m)));
    items.push(menuButton(t('react'), 'emoji', () => openReactions(m, anchor || document.querySelector(`.msg[data-id="${CSS.escape(m.id)}"] .bubble`))));
  }
  if (!m.deleted && m.text && (m.kind === KIND.TEXT || m.kind === KIND.IMAGE || m.kind === KIND.FILE)) {
    items.push(menuButton(t('copy_text'), 'copy', () => api.copyText(m.text).then(() => toast(t('text_copied')))));
  }
  // „Einmal ansehen“ lässt sich weder kopieren noch speichern.
  if (!m.deleted && m.kind === KIND.IMAGE && !m.viewOnce) {
    items.push(menuButton(t('copy_image'), 'image', () => copyImageMessage(m)));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  if (!m.deleted && m.kind === KIND.FILE && m.file) {
    items.push(menuButton(t('open'), 'open', () => openMessageFile(m), false, 'files'));
    items.push(menuButton(t('save_as'), 'download', () => saveMessageFile(m), false, 'files'));
  }
  if (m.canStar) items.push(menuButton(m.starred ? t('unstar') : t('star'), 'star', () => setStarred(m, !m.starred)));
  if (m.canPin) items.push(menuButton(m.pinned ? t('unpin') : t('pin'), 'pin', () => setPinned(m, !m.pinned)));
  if (m.forwardable) items.push(menuButton(t('forward'), 'forward', () => forwardDialog([m]), false, 'manage'));
  if (m.canEdit) items.push(menuButton(t('edit'), 'edit', () => startEdit(m), false, 'manage'));
  if (m.poll) items.push(menuButton(t('view_votes'), 'poll', () => votersDialog(m), false, 'polls'));
  if (m.reactions?.length) items.push(menuButton(t('reactions'), 'emoji', () => reactorsDialog(m), false, 'manage'));
  if (m.outgoing && !m.deleted && !m.system && m.kind !== KIND.CALL) items.push(menuButton(t('message_info'), 'info', () => openMessageInfo(m), false, 'manage'));
  if (m.outgoing && m.status === STATUS.FAILED) items.push(menuButton(t('retry'), 'send', () => api.rpc('retry', { message: m.id }).catch((e) => toast(errorText(e))), false, 'manage'));
  if (!m.system) items.push(menuButton(t('delete'), 'delete', () => deleteDialog(m), true, 'manage'));
  if (!items.length) return;
  const menu = h('div', { class: 'menu with-icons' }, items);
  document.querySelector(`.msg[data-id="${CSS.escape(m.id)}"]`)?.classList.add('menu-open');
  if (point) {
    document.body.append(menu);
    const r = menu.getBoundingClientRect();
    menu.style.left = `${Math.min(point.x, window.innerWidth - r.width - 8)}px`;
    menu.style.top = `${Math.min(point.y, window.innerHeight - r.height - 8)}px`;
  } else {
    placeNear(menu, anchor, false);
  }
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

function startEdit(m) {
  S.replyTo = null;
  S.editing = m;
  renderComposer();
  const input = document.getElementById('input');
  if (input) {
    input.value = m.text || '';
    input.focus();
    input.selectionStart = input.selectionEnd = input.value.length;
    input.dispatchEvent(new Event('input'));
  }
}

async function saveEdit(text) {
  const m = S.editing;
  if (!m) return;
  S.editing = null;
  renderComposer();
  if (!text.trim() || text.trim() === (m.text || '').trim()) return;
  try {
    await api.rpc('edit', { message: m.id, text: text.trim() });
  } catch (e) {
    toast(errorText(e));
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

/** Weiterleiten an einen oder mehrere Chats (wie in der App mit „Weitergeleitet“). */
function forwardDialog(messages) {
  const chosen = new Set();
  let query = '';
  const list = h('div', { class: 'pick-list' });
  const sendBtn = h('button', { class: 'send', title: t('forward'), disabled: true }, icon('send'));
  const footer = h('div', { class: 'pick-footer' }, h('span', { class: 'pick-names' }), sendBtn);
  const search = h('input', {
    type: 'search',
    placeholder: t('search'),
    oninput: (e) => {
      query = e.target.value.trim().toLowerCase();
      render();
    },
  });
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog pick', role: 'dialog' }, h('div', { class: 'pick-head' }, h('h3', {}, t('forward_to')), h('button', { class: 'icon-btn', onclick: () => overlay.remove() }, icon('close'))), h('label', { class: 'search' }, icon('search'), search), list, footer),
  );

  function render() {
    const chats = S.chats.filter((c) => !c.anonymous && (!c.group || c.active) && (!query || c.title.toLowerCase().includes(query)));
    list.replaceChildren(
      ...chats.map((c) =>
        h(
          'label',
          { class: `pick-row${chosen.has(c.id) ? ' on' : ''}` },
          h('input', { type: 'checkbox', checked: chosen.has(c.id), onchange: (e) => { if (e.target.checked) chosen.add(c.id); else chosen.delete(c.id); render(); } }),
          avatar(c.avatarId, 40, c.title, c.id, c.group),
          h('span', { class: 'pick-title' }, c.title),
        ),
      ),
    );
    footer.querySelector('.pick-names').textContent = S.chats.filter((c) => chosen.has(c.id)).map((c) => c.title).join(', ');
    sendBtn.disabled = chosen.size === 0;
    footer.classList.toggle('on', chosen.size > 0);
  }

  sendBtn.onclick = async () => {
    overlay.remove();
    try {
      const r = await api.rpc('forward', { messages: messages.map((m) => m.id), chats: [...chosen] });
      toast(r.skipped ? t('forward_partial', { sent: r.sent, skipped: r.skipped }) : t('forwarded_to', { count: chosen.size }));
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  search.focus();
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

/** Noch nicht zugestellt: unterwegs über andere Geräte oder wartend. */
function infoPending(x) {
  return x.sent ? t('info_in_transit', { time: fmtTime.format(x.sent) }) : t('info_waiting');
}

/** Die Nachricht als Blase wie im Chat, auf dem Chat-Hintergrund. */
function infoPreviewEl(m) {
  const count = plainText(m) ? emojiCount(m.text) : 0;
  const content = count ? bigEmojiEl(m, count, false) : bubbleEl(m, false);
  return h('div', { class: 'msginfo-preview' }, h('div', { class: `msg ${m.outgoing ? 'out' : 'in'} first` }, content));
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
    default:
      return tickIcon(STATUS.PENDING);
  }
}

/** Was es zusätzlich zu Gelesen/Zugestellt gibt: bei Sprachnachrichten „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“. */
function infoExtra(m) {
  if (m.viewOnce) return 'opened';
  return m.kind === KIND.VOICE ? 'played' : null;
}

/** Einzelchat: ein Eintrag je Stand mit Zeitpunkt bzw. „–“. */
function infoDirectEls(m, r) {
  const x = r.receipts[0] || {};
  const extra = infoExtra(m);
  const row = (kind, label, time, note) =>
    h('div', { class: 'msginfo-status' }, infoIcon(kind), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, label), h('div', { class: 'info-sub' }, infoTime(time)), note ? h('div', { class: 'info-sub' }, note) : null));
  return [
    h(
      'div',
      { class: 'info-card msginfo-card' },
      extra ? row(extra, t(extra === 'played' ? 'info_played' : 'info_opened'), x.opened) : null,
      row('read', t('info_read'), x.read),
      row('delivered', t('info_delivered'), x.delivered, x.delivered || !r.receipts.length ? null : infoPending(x)),
    ),
  ];
}

/** Gruppe: Abschnitte „Abgespielt von“/„Geöffnet von“, „Gelesen von“, „Zugestellt an“, „Ausstehend“. */
function infoGroupEls(m, r) {
  const extra = infoExtra(m);
  const stage = (x) => (extra && x.opened ? extra : x.read ? 'read' : x.delivered ? 'delivered' : 'pending');
  const sections = [
    extra ? { kind: extra, title: t(extra === 'played' ? 'info_played_by' : 'info_opened_by'), time: (x) => infoTime(x.opened) } : null,
    { kind: 'read', title: t('info_read_by'), time: (x) => infoTime(x.read) },
    { kind: 'delivered', title: t('info_delivered_to'), time: (x) => infoTime(x.delivered) },
    { kind: 'pending', title: t('info_pending'), time: infoPending },
  ].filter(Boolean);
  const out = sections
    .map((s) => {
      const list = r.receipts.filter((x) => stage(x) === s.kind);
      if (!list.length) return null;
      return h(
        'div',
        { class: 'info-card msginfo-card' },
        h('div', { class: 'msginfo-head' }, infoIcon(s.kind), h('span', {}, s.title)),
        list.map((x) => h('div', { class: 'info-row' }, avatar(x.avatarId, 40, x.name, x.key), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.name), h('div', { class: 'info-sub' }, s.time(x))))),
      );
    })
    .filter(Boolean);
  return out.length ? out : [h('div', { class: 'info-card msginfo-card' }, h('div', { class: 'info-sub' }, t('no_receipts')))];
}

async function renderMessageInfoPanel(panel) {
  const chat = S.open;
  const id = S.infoMessage;
  const m = S.msgs.find((x) => x.id === id);
  if (!m) {
    // Gelöscht oder anderer Chat geöffnet.
    closePanel();
    return;
  }
  const fill = (children) => panel.replaceChildren(panelHead(t('message_info')), h('div', { class: 'panel-body msginfo' }, infoPreviewEl(m), children));
  if (!panel.querySelector('.msginfo')) fill([h('div', { class: 'spinner center' })]);
  try {
    const r = await api.rpc('info', { message: id });
    if (S.open !== chat || S.panel !== 'msginfo' || S.infoMessage !== id) return;
    fill(r.group ? infoGroupEls(m, r) : infoDirectEls(m, r));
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
          avatar(null, 36, x.name, x.key),
          h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, x.mine ? t('you') : x.name), x.mine ? h('div', { class: 'info-sub link', onclick: () => { document.querySelector('.overlay')?.remove(); api.rpc('react', { message: m.id, emoji: null }); } }, t('tap_to_remove')) : null),
          h('span', { class: 'info-emoji' }, x.emoji),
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

/** Umfrage in der Blase: Antworten mit Balken; Klick stimmt ab (bzw. ändert die Stimme). */
function pollEl(m) {
  const p = m.poll;
  const max = Math.max(1, ...p.options.map((o) => o.count));
  const total = p.voters;
  const vote = (index) => {
    const mine = new Set(p.options.map((o, i) => (o.mine ? i : -1)).filter((i) => i >= 0));
    if (p.multiple) {
      if (mine.has(index)) mine.delete(index);
      else mine.add(index);
    } else if (mine.has(index)) {
      mine.clear();
    } else {
      mine.clear();
      mine.add(index);
    }
    // Sofort zeigen; der richtige Stand kommt gleich vom Handy.
    p.options.forEach((o, i) => {
      const was = o.mine;
      o.mine = mine.has(i);
      o.count += (o.mine ? 1 : 0) - (was ? 1 : 0);
    });
    renderMessages();
    api.rpc('vote', { message: m.id, choices: [...mine] }).catch((e) => toast(errorText(e)));
  };
  return h(
    'div',
    { class: 'poll' },
    h('div', { class: 'poll-q' }, m.text || ''),
    h('div', { class: 'poll-hint' }, icon('poll'), p.multiple ? t('poll_multiple') : t('poll_single')),
    p.options.map((o, i) =>
      h(
        'button',
        { class: `poll-opt${o.mine ? ' mine' : ''}`, disabled: m.deleted, onclick: () => vote(i) },
        h('span', { class: `poll-mark${p.multiple ? ' square' : ''}` }, o.mine ? icon('check') : null),
        h('span', { class: 'poll-body' }, h('span', { class: 'poll-line' }, h('span', { class: 'poll-text' }, o.text), h('span', { class: 'poll-count' }, String(o.count))), h('span', { class: 'poll-bar' }, h('i', { style: { width: `${(o.count / max) * 100}%` } }))),
      ),
    ),
    h('button', { class: 'poll-votes', onclick: () => votersDialog(m) }, total ? t('view_votes_n', { count: total }) : t('no_votes')),
  );
}

async function votersDialog(m) {
  try {
    const r = await api.rpc('votes', { message: m.id });
    simpleDialog(
      r.question || t('poll'),
      r.options.map((o) =>
        h(
          'div',
          { class: 'votes-option' },
          h('div', { class: 'votes-head' }, h('b', {}, o.text), h('span', {}, t('votes_n', { count: o.voters.length }))),
          o.voters.map((v) => h('div', { class: 'info-row' }, avatar(null, 32, v.name, v.key), h('div', { class: 'info-body' }, h('div', { class: 'info-name' }, v.mine ? t('you') : v.name)), h('span', { class: 'info-sub' }, fmtTime.format(v.at)))),
        ),
      ),
    );
  } catch (e) {
    toast(errorText(e));
  }
}

/** Neue Umfrage: Frage, 2–12 Antworten, eine oder mehrere wählbar – wie in der App. */
function pollDialog() {
  const chat = S.open;
  if (!chat) return;
  closeFloating();
  const options = ['', ''];
  let multiple = false;
  const question = h('input', { type: 'text', class: 'field', maxlength: '255', placeholder: t('poll_question') });
  const list = h('div', { class: 'poll-fields' });
  const create = h('button', { disabled: true }, t('create'));
  const multi = h('label', { class: 'switch-row' }, h('input', { type: 'checkbox', onchange: (e) => { multiple = e.target.checked; } }), h('span', {}, t('poll_allow_multiple')));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog poll-dialog', role: 'dialog' }, h('h3', {}, t('create_poll')), question, h('div', { class: 'field-label' }, t('poll_options')), list, multi, h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), create)),
  );
  const valid = () => question.value.trim() && options.map((o) => o.trim()).filter(Boolean).length >= 2;
  function render() {
    list.replaceChildren(
      ...options.map((value, i) =>
        h(
          'div',
          { class: 'poll-field' },
          h('input', {
            type: 'text',
            class: 'field',
            maxlength: '100',
            placeholder: t('poll_option_n', { n: i + 1 }),
            value,
            oninput: (e) => {
              options[i] = e.target.value;
              // Wie in der App: sobald die letzte Zeile gefüllt ist, kommt eine neue dazu.
              if (i === options.length - 1 && e.target.value && options.length < 12) {
                options.push('');
                render();
                list.querySelectorAll('input')[i].focus();
              }
              create.disabled = !valid();
            },
          }),
          options.length > 2 ? h('button', { class: 'icon-btn', title: t('remove'), onclick: () => { options.splice(i, 1); render(); } }, icon('close')) : null,
        ),
      ),
    );
    create.disabled = !valid();
  }
  question.oninput = () => { create.disabled = !valid(); };
  create.onclick = async () => {
    overlay.remove();
    try {
      await api.rpc('poll', { chat, question: question.value.trim(), options: options.map((o) => o.trim()).filter(Boolean), multiple });
    } catch (e) {
      toast(errorText(e));
    }
  };
  overlayRoot().append(overlay);
  render();
  question.focus();
}
