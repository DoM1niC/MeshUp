'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, renderSidebar, jumpTo, chatTime, fmtTime, panelHead, overlayRoot, fmtFull, duration,
   placeNear, openPanel, renderPanel, renderComposer, stopTyping, fmtShort, previewNodes, formattedNodes, MeshEmoticons, MeshMentions, fieldMentions,
   setFieldMentions, loadAvatar, threadParams, threadRootNow, draftKey, metaSpace */

/*
 * Chat-Extras am Computer: markierte Nachrichten (Stern), angepinnte Nachrichten, „Einmal ansehen“
 * (nur als Platzhalter) und geplante Nachrichten. Was erlaubt ist, rechnet das Handy aus (canStar,
 * canPin); hier wird nur angezeigt und weitergegeben. Geplantes senden das Handy zum Zeitpunkt.
 */

// ------------------------------------------------------------------ Markierte Nachrichten

function setStarred(m, starred) {
  // Eine Nachricht oder (Album) mehrere.
  api.rpc('star', { messages: [].concat(m).map((x) => x.id), starred }).catch((e) => toast(errorText(e)));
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
      { class: `starred-row ${m.outgoing ? 'out' : 'in'}`, title: t('jump_to_message'), onclick: () => jumpTo(m.chat, m.id, m.thread, m.time) },
      h('div', { class: 'starred-head' }, h('span', { class: 'starred-who' }, withChat ? starredRoute(m) : m.sender), h('span', { class: 'starred-time' }, chatTime(m.time))),
      h('div', { class: 'starred-bubble' }, h('span', { class: 'starred-text' }, formattedNodes(m.text, m.kind)), h('span', { class: 'starred-meta' }, icon('star'), fmtTime.format(m.time))),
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
    // Platz für Zeit und Häkchen nur, wenn sie in der Blase stehen (im Verlauf darunter, app.js metaSpace).
    metaSpace(),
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
  S.scheduled = Array.isArray(r.scheduled) ? r.scheduled : [];
  S.exactAlarms = r.exactAlarms !== false;
  renderPinBar();
  renderScheduledBar();
  if (S.panel === 'scheduled') renderPanel();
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
    jumpTo(S.open, p.id, p.thread);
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
      h('div', { class: 'pin-main' }, h('div', { class: 'pin-label' }, label), h('div', { class: 'pin-text' }, p.sender ? `${p.sender}: ` : null, previewNodes(p.text, p.kind))),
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

// ------------------------------------------------------------------ Geplante Nachrichten

/** Zeitpunkt für <input type="datetime-local"> (lokale Zeit, ohne Sekunden). */
function toLocalInput(ms) {
  const d = new Date(ms);
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** Vorschlag wie in der App: die übernächste volle Stunde (mindestens eine halbe Stunde Luft). */
function suggestedTime() {
  const d = new Date();
  d.setMinutes(0, 0, 0);
  d.setHours(d.getHours() + 1);
  if (d.getTime() - Date.now() < 30 * 60000) d.setHours(d.getHours() + 1);
  return d.getTime();
}

/** „heute, 18:30“, „morgen, 08:00“ oder das Datum mit Uhrzeit. */
function scheduledLabel(ms) {
  const day = new Date(ms).toDateString();
  const time = fmtTime.format(ms);
  if (day === new Date().toDateString()) return t('sched_today', { time });
  if (day === new Date(Date.now() + 86400000).toDateString()) return t('sched_tomorrow', { time });
  return `${fmtShort.format(ms)}, ${time}`;
}

/**
 * Zeitpunkt (und beim Bearbeiten den Text) wählen. Planen ist erlaubt, wenn der Zeitpunkt in der
 * Zukunft liegt; das Handy prüft es noch einmal. Geplante Medien (Stufe 30): statt des Texts je Teil eine Bildunterschrift
 * (captions = [{label, value}], auch leer) – onConfirm bekommt sie als drittes.
 */
function scheduleDialog({ title, text, at, editText, captions, confirm, onConfirm }) {
  const when = h('input', { type: 'datetime-local', value: toLocalInput(at || suggestedTime()), min: toLocalInput(Date.now()) });
  const area = editText ? h('textarea', { class: 'sched-text', rows: 4, value: text || '' }) : null;
  if (area) area.value = text || '';
  const fields = (captions || []).map((c) => {
    const field = h('textarea', { class: 'sched-text', rows: 2, placeholder: t('add_caption') });
    field.value = c.value || '';
    MeshEmoticons.attach(field);
    return { label: c.label, field };
  });
  const error = h('p', { class: 'sched-error', hidden: true }, t('sched_past'));
  const hint = S.exactAlarms ? null : h('p', { class: 'sched-hint' }, t('sched_exact_hint'));
  const go = () => {
    const ms = new Date(when.value).getTime();
    const body = area ? area.value.trim() : text;
    if (!Number.isFinite(ms) || ms <= Date.now() || (!body && !captions)) {
      error.hidden = false;
      return;
    }
    overlay.remove();
    onConfirm(ms, body, fields.map((f) => MeshEmoticons.finishField(f.field).trim()));
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, title),
      area || (text ? h('p', { class: 'sched-preview' }, text) : null),
      ...fields.map((f) => h('label', { class: 'sched-when' }, h('span', {}, f.label), f.field)),
      h('label', { class: 'sched-when' }, h('span', {}, t('sched_when')), when),
      error,
      hint,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), h('button', { onclick: go }, confirm)),
    ),
  );
  overlayRoot().append(overlay);
  (area || fields[0]?.field || when).focus();
}

/** Was geplant ist (Stufe 30): „Foto“, „Video“, der Dateiname bzw. „2 Fotos, 1 Video“ – „Einmal ansehen“ dahinter. */
function scheduledMediaLabel(parts, viewOnce = false) {
  const list = parts || [];
  if (list.length === 1) {
    const p = list[0];
    const kind = p.kind === 'image' ? t('photo') : p.kind === 'video' ? t('video') : p.name || t('file');
    return viewOnce ? `${kind} · ${t('view_once')}` : kind;
  }
  const count = (kind) => list.filter((p) => p.kind === kind).length;
  return [
    ['image', 'sched_media_photos'],
    ['video', 'sched_media_videos'],
    ['file', 'sched_media_files'],
  ]
    .filter(([kind]) => count(kind) > 0)
    .map(([kind, key]) => t(key, { count: count(kind) }))
    .join(', ');
}

/** Name eines Teils für sein Feld beim Bearbeiten: „Foto 2/3“, „Video 1/3“ bzw. der Dateiname. */
function scheduledPartLabel(p, i, n) {
  if (n === 1) return t('add_caption');
  const name = p.kind === 'image' ? `${t('photo')} ${i + 1}/${n}` : p.kind === 'video' ? `${t('video')} ${i + 1}/${n}` : p.name || `${t('file')} ${i + 1}/${n}`;
  return t('sched_caption_of', { name });
}

/** Vorschaubild geplanter Medien (per „avatar“ vom Handy), ohne eins ein Symbol der Art; mehrere Teile: ihre Zahl. */
function scheduledMediaEl(media) {
  const first = media.parts.find((p) => p.kind === 'image' || p.kind === 'video') || media.parts[0];
  const box = h('div', { class: 'sched-thumb' }, icon(first?.kind === 'video' ? 'video' : first?.kind === 'image' ? 'image' : 'doc'));
  if (media.parts.length > 1) box.append(h('span', { class: 'sched-thumb-count' }, String(media.parts.length)));
  if (media.thumbId) {
    loadAvatar(media.thumbId)
      ?.then((url) => {
        box.querySelector('.icon')?.remove();
        box.prepend(h('img', { src: url, alt: '' }));
      })
      .catch(() => {});
  }
  return h('div', { class: 'sched-media' }, box, h('span', { class: 'sched-media-label' }, scheduledMediaLabel(media.parts, media.viewOnce)));
}

/** Text aus dem Eingabefeld planen (Rechtsklick auf Senden). */
function scheduleFromComposer() {
  // Getippte Emoticons, die noch dastehen (etwa am Ende), werden vorher zu Emojis (emoticons.js).
  const input = document.getElementById('input');
  const raw = MeshEmoticons.finishField(input);
  // Erwähnungen gehen mit (Stufe 21).
  const { text, mentions } = MeshMentions.trimmed(raw, fieldMentions(input), raw.length);
  if (!text || !S.open) return;
  const chat = S.open;
  const replyTo = S.replyTo?.id || null;
  // Im Thread geplant (Stufe 36): Das Handy sendet sie zum Zeitpunkt in diesen Thread.
  const thread = threadRootNow();
  const draft = draftKey();
  scheduleDialog({
    title: t('schedule_send'),
    text,
    confirm: t('sched_confirm'),
    onConfirm: async (at) => {
      try {
        await api.rpc('schedule', { chat, text, at, replyTo, ...threadParams(thread), ...(mentions.length ? { mentions } : {}) });
        toast(t('sched_done', { time: scheduledLabel(at) }));
        if (S.open === chat && threadRootNow() === thread) {
          const box = document.getElementById('input');
          if (box && box.value.trim() === text) {
            box.value = '';
            setFieldMentions(box, []);
            S.drafts.delete(draft);
            S.draftMentions.delete(draft);
          }
          if (S.replyTo?.id === replyTo) S.replyTo = null;
          stopTyping();
          renderComposer();
        }
      } catch (e) {
        toast(errorText(e));
      }
    },
  });
}

/** Menü am Senden-Knopf (Rechtsklick): „Senden planen“. */
function openSendMenu(anchor, e) {
  const input = document.getElementById('input');
  if (!input?.value.trim() || S.editing) return;
  e.preventDefault();
  closeFloating();
  const menu = h(
    'div',
    { class: 'menu with-icons' },
    h('button', { onclick: () => { closeFloating(); scheduleFromComposer(); } }, icon('schedule'), h('span', {}, t('schedule_send'))),
  );
  placeNear(menu, anchor, true);
}

/** Über dem Eingabefeld, solange im Chat etwas geplant ist; ein Klick öffnet die Liste rechts. */
function renderScheduledBar() {
  const bar = document.getElementById('sched-bar');
  if (!bar) return;
  const list = S.scheduled || [];
  if (!list.length) {
    bar.hidden = true;
    bar.replaceChildren();
    return;
  }
  bar.hidden = false;
  bar.replaceChildren(
    h(
      'button',
      { class: 'sched-chip', onclick: () => openPanel('scheduled') },
      icon('schedule'),
      h('span', {}, `${t('scheduled_count', { count: list.length })} · ${scheduledLabel(list[0].at)}`),
    ),
  );
}

/** Geplante Nachrichten des offenen Chats in der Leiste rechts: jetzt senden, bearbeiten, löschen. */
function renderScheduledPanel(panel) {
  const list = S.scheduled || [];
  const run = (method, params) => api.rpc(method, params).catch((e) => toast(errorText(e)));
  const rows = list.map((s) =>
    h(
      'div',
      { class: 'sched-row' },
      h('div', { class: 'sched-when-label' }, t('sched_at', { time: scheduledLabel(s.at) })),
      // Fotos, Videos und Dateien (Stufe 30): Vorschaubild und was es ist, darunter die erste Bildunterschrift.
      s.media?.parts?.length ? scheduledMediaEl(s.media) : null,
      s.text ? h('div', { class: 'sched-row-text' }, formattedNodes(s.text)) : null,
      h(
        'div',
        { class: 'sched-actions' },
        // Kennung als „scheduled“, nicht „id“ – „id“ ist die Nummer der Anfrage.
        h('button', { class: 'link-btn', onclick: () => run('scheduledSend', { scheduled: s.id }) }, t('send_now')),
        h(
          'button',
          {
            class: 'link-btn',
            onclick: () =>
              s.media?.parts?.length
                ? scheduleDialog({
                    title: t('sched_edit'),
                    // „Einmal ansehen“ ohne Bildunterschrift: dann nur der Zeitpunkt.
                    text: s.media.viewOnce ? scheduledMediaLabel(s.media.parts, true) : null,
                    at: s.at,
                    captions: s.media.viewOnce ? null : s.media.parts.map((p, i, all) => ({ label: scheduledPartLabel(p, i, all.length), value: p.caption || '' })),
                    confirm: t('save'),
                    onConfirm: (at, _text, captions) => run('scheduledEdit', { scheduled: s.id, at, captions: s.media.viewOnce ? [] : captions }),
                  })
                : scheduleDialog({
                    title: t('sched_edit'),
                    text: s.text,
                    at: s.at,
                    editText: true,
                    confirm: t('save'),
                    onConfirm: (at, text) => run('scheduledEdit', { scheduled: s.id, text, at }),
                  }),
          },
          t('edit'),
        ),
        h('button', { class: 'link-btn danger', onclick: () => run('scheduledDelete', { scheduled: s.id }) }, t('delete')),
      ),
    ),
  );
  const body = list.length
    ? [S.exactAlarms ? null : h('p', { class: 'sched-hint' }, t('sched_exact_hint')), h('p', { class: 'sched-offline' }, t('sched_offline')), ...rows].filter(Boolean)
    : [h('div', { class: 'empty-list' }, t('no_scheduled'))];
  panel.replaceChildren(panelHead(t('scheduled_messages')), h('div', { class: 'panel-body sched-list' }, body));
}
