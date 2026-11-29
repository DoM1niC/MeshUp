'use strict';
/* global MeshMentions, h, t, api, avatar, toast, canUse, insertIntoField, openMemberInfo, openMemberChat, renderPanel, S, icon, closeFloating, placeNear, errorText, msgById */

/*
 * Erwähnungen in Gruppen am Computer und im Browser – wie in der App (Funktionsstufe 21 des Handys, Regeln in mentions.js):
 *
 *  - Im Eingabefeld merkt sich das Feld seine Erwähnungen (field._mentions, bezogen auf field._mentionBasis). Bei jeder
 *    Eingabe wandern sie mit (trackFieldMentions, vor den übrigen input-Listenern); wer in eine Erwähnung hinein löscht,
 *    löscht sie ganz, wer darin tippt, macht sie zu Text. fieldMentions liefert sie zum Senden, setFieldMentions setzt sie
 *    mit dem Text (Entwurf, Bearbeiten).
 *  - „@“ am Wortanfang öffnet über dem Feld die Vorschläge wie bei WhatsApp: eine Karte in der Farbe des Felds, so breit
 *    wie dieses; zuerst „@alle“ mit Gruppensymbol und Erklärung, dann die Mitglieder ohne mich (Profilbild bzw. Initialen,
 *    Name, Nummer im Netz), gefiltert nach dem Weitergetippten. ↑/↓ wählen, Enter oder Tab übernehmen (Enter sendet dann
 *    nicht), Esc schließt, Klick übernimmt. Die Mitglieder kommen aus „chatInfo“ (mentionName = so steht es im Text).
 *  - Ein Klick auf eine Erwähnung in einer Blase öffnet die Info zur Person in der Leiste rechts (Stufe 26, wie in der App;
 *    ältere Handys: ihren Chat samt Info über „mentionChat“), ebenso ein Klick auf Name bzw. Bild am Absender.
 *  - Ist die Person in einer MeshUp-Gruppe kein gespeicherter Kontakt (Stufe 31, request aus „chatInfo“ – das Handy
 *    entscheidet nach data/ContactRequests.kt), steht stattdessen eine Karte an der Stelle wie das Blatt in der App: Bild,
 *    Name, „Nicht in deinen Kontakten“ und „Kontaktanfrage senden“ („contactRequest“), „Nachricht schreiben“ („mentionChat“),
 *    „Kontaktinfo“ (die Info rechts). Ältere Handys: wie bisher gleich die Info.
 */

/** Offene Liste (höchstens eine): Feld, Einträge, Auswahl, Suche; dismissed = mit Esc geschlossen für dieses „@“. */
const mentionSuggest = { field: null, el: null, items: [], sel: 0, query: null, start: -1, dismissed: null };

/** Mitglieder je Chat aus „chatInfo“: chat → {at, people} bzw. {promise}; nach MENTION_PEOPLE_MS neu. */
const mentionPeopleCache = new Map();
const MENTION_PEOPLE_MS = 60 * 1000;

/** Mitglieder für die Vorschläge, sofern schon geladen (sonst null – loadMentionPeople holt sie). */
function mentionPeopleNow(chat) {
  const e = mentionPeopleCache.get(chat);
  return e?.people && Date.now() - e.at < MENTION_PEOPLE_MS ? e.people : null;
}

/**
 * Andere Quellen für die Vorschläge als die Mitglieder eines Chats: Kennung (statt der Chat-ID) → () => Promise<people>.
 * So erwähnt der Feed Follower (feed.js, Stufe 63); „@alle“ gibt es dort nicht.
 */
const mentionSources = new Map();

function loadMentionPeople(chat) {
  const e = mentionPeopleCache.get(chat);
  if (e?.promise) return e.promise;
  const source = mentionSources.get(chat);
  const promise = (source ? source().then((people) => ({ people })) : api.rpc('chatInfo', { chat }))
    .then((info) => {
      const people = info.people || (info.members || [])
        .filter((m) => m.key)
        .map((m) => ({
          id: m.key,
          mentionName: m.mentionName || m.name,
          name: m.name || m.mentionName,
          detail: m.detail ?? null,
          avatarId: m.avatarId ?? null,
          me: !!m.me,
          anonymous: !!m.anonymous,
          // Stufe 31: kein gespeicherter Kontakt – Klick bietet „Kontaktanfrage senden“ an.
          request: !!m.request,
        }));
      mentionPeopleCache.set(chat, { at: Date.now(), people });
      return people;
    })
    .catch(() => {
      mentionPeopleCache.delete(chat);
      return null;
    });
  mentionPeopleCache.set(chat, { ...e, promise });
  return promise;
}

/** Erwähnungen zum Text des Felds setzen (Entwurf, Bearbeiten, nach dem Senden leer). */
function setFieldMentions(field, mentions) {
  if (!field) return;
  field._mentionBasis = field.value;
  field._mentions = MeshMentions.clean(mentions || [], field.value);
}

/** Erwähnungen im Feld, nachgezogen auf den Text (etwa nach Rückgängig – angebrochene werden Text). */
function fieldMentions(field) {
  if (!field) return [];
  const now = field.value;
  if ((field._mentionBasis ?? now) !== now && field._mentions?.length) {
    field._mentions = MeshMentions.edit(field._mentionBasis, now, field._mentions, null, false).mentions;
  }
  field._mentionBasis = now;
  return field._mentions || [];
}

/** Nach einer Eingabe: Erwähnungen wandern mit; in eine hinein gelöscht, fällt sie ganz weg. */
function trackFieldMentions(field) {
  const now = field.value;
  // Gerade gewählter Vorschlag (acceptMentionSuggest): seine Bereiche gelten, wenn der Text so dasteht.
  const pending = field._pendingMentions;
  field._pendingMentions = null;
  if (pending && pending.text === now) {
    field._mentions = pending.mentions;
    field._mentionBasis = now;
    return;
  }
  const old = field._mentionBasis ?? now;
  if (old === now || !field._mentions?.length) {
    field._mentionBasis = now;
    return;
  }
  const caret = field.selectionStart === field.selectionEnd ? field.selectionStart : null;
  const r = MeshMentions.edit(old, now, field._mentions, caret, true);
  if (r.text !== now && r.caret != null) {
    field.setRangeText('', r.caret, r.caret + (now.length - r.text.length), 'start');
    if (field.value !== r.text) field.value = r.text;
  }
  field._mentions = r.mentions;
  field._mentionBasis = field.value;
}

function hideMentionSuggest() {
  const s = mentionSuggest;
  s.el?.remove();
  if (s.field) {
    s.field.setAttribute('aria-expanded', 'false');
    s.field.removeAttribute('aria-activedescendant');
  }
  s.el = null;
  s.items = [];
  s.query = null;
}

function selectMentionSuggest(i) {
  const s = mentionSuggest;
  if (!s.el) return;
  s.sel = i;
  for (const [k, item] of [...s.el.children].entries()) {
    item.classList.toggle('selected', k === i);
    item.setAttribute('aria-selected', String(k === i));
  }
  const item = s.el.children[i];
  item?.scrollIntoView({ block: 'nearest' });
  if (item) s.field.setAttribute('aria-activedescendant', item.id);
}

/** Vorschlag i übernehmen: „@Name “ statt der Suche, per insertText (Strg+Z, input-Ereignis wie beim Tippen). */
function acceptMentionSuggest(i) {
  const s = mentionSuggest;
  const field = s.field;
  const item = s.items[i];
  if (!field || !item) return;
  const before = field.value;
  const spans = fieldMentions(field);
  const q = MeshMentions.query(before, field.selectionStart, spans);
  hideMentionSuggest();
  if (!q) return;
  const p = item.person;
  const r = MeshMentions.insert(before, spans, q, p ? p.id : MeshMentions.ALL, p ? p.mentionName || p.name : t('mention_all'));
  const inserted = r.text.slice(q.start, r.text.length - (before.length - q.end));
  field._pendingMentions = { text: r.text, mentions: r.mentions };
  insertIntoField(field, inserted, q.start, q.end);
  field.setSelectionRange(r.caret, r.caret);
}

/** Liste zur Suche vor dem Cursor zeigen, nachziehen oder schließen. */
function updateMentionSuggest(field) {
  const s = mentionSuggest;
  const chat = field.mentionChat?.();
  if (!chat && field.mentionBlocked?.() && document.activeElement === field && MeshMentions.query(field.value, field.selectionStart, fieldMentions(field))) {
    // Gruppe, aber das Handy kann noch keine Erwähnungen (unter Stufe 21): einmal je Sitzung sagen, warum nichts kommt.
    if (!mentionSuggest.blockedHint) {
      mentionSuggest.blockedHint = true;
      toast(t('mentions_need_phone'));
    }
  }
  if (!chat || document.activeElement !== field || field.selectionStart !== field.selectionEnd) return hideMentionSuggest();
  const q = MeshMentions.query(field.value, field.selectionStart, fieldMentions(field));
  if (!q) {
    s.dismissed = null;
    return hideMentionSuggest();
  }
  if (s.dismissed && s.dismissed.field === field && s.dismissed.start === q.start && s.dismissed.chat === chat) return hideMentionSuggest();
  const people = mentionPeopleNow(chat);
  if (!people) {
    hideMentionSuggest();
    loadMentionPeople(chat).then((list) => list && field.isConnected && updateMentionSuggest(field));
    return undefined;
  }
  if (s.el && s.field === field && s.query === q.text && s.start === q.start) return undefined;
  const items = MeshMentions.suggestions(people, q.text, t('mention_all')).filter((item) => item.person || !mentionSources.has(chat));
  hideMentionSuggest();
  if (!items.length) return undefined;
  Object.assign(s, { field, items, sel: 0, query: q.text, start: q.start });
  s.el = h(
    'div',
    { class: 'mention-suggest', id: 'mention-suggest', role: 'listbox', 'aria-label': t('mention_suggestions') },
    items.map((item, i) => {
      const p = item.person;
      return h(
        'div',
        {
          class: `ms-item${i === 0 ? ' selected' : ''}`,
          id: `mention-suggest-${i}`,
          role: 'option',
          'aria-selected': String(i === 0),
          'data-mention': p ? p.id : MeshMentions.ALL,
          // Fokus und Cursor bleiben im Feld.
          onmousedown: (e) => e.preventDefault(),
          onmousemove: () => s.sel !== i && selectMentionSuggest(i),
          onclick: () => acceptMentionSuggest(i),
        },
        p ? avatar(p.avatarId, 36, p.name, p.id) : avatar(null, 36, '', null, true),
        h(
          'div',
          { class: 'ms-body' },
          h('div', { class: 'ms-name' }, p ? p.name : `@${t('mention_all')}`),
          p ? (p.detail ? h('div', { class: 'ms-detail' }, p.detail) : null) : h('div', { class: 'ms-detail' }, t('mention_all_hint')),
        ),
      );
    }),
  );
  document.body.append(s.el);
  // Direkt über dem Feld (bzw. dem Kasten darum), genauso breit, höchstens bis zum oberen Fensterrand.
  const r = (field.mentionSuggestBox?.() || field).getBoundingClientRect();
  s.el.style.left = `${Math.round(Math.max(8, r.left))}px`;
  s.el.style.width = `${Math.round(Math.min(Math.max(r.width, 260), window.innerWidth - 16))}px`;
  s.el.style.bottom = `${Math.round(window.innerHeight - r.top + 6)}px`;
  s.el.style.maxHeight = `${Math.round(Math.min(4.5 * 52 + 12, r.top - 14))}px`;
  field.setAttribute('aria-expanded', 'true');
  field.setAttribute('aria-controls', 'mention-suggest');
  field.setAttribute('aria-activedescendant', 'mention-suggest-0');
  return undefined;
}

/** Tasten, solange die Liste offen ist – vor den Tasten des Felds selbst (Enter sendet dann nicht). */
function mentionSuggestKey(e, field) {
  const s = mentionSuggest;
  if (!s.el || s.field !== field || e.isComposing || e.altKey || e.ctrlKey || e.metaKey) return;
  const n = s.items.length;
  if (e.key === 'ArrowDown') selectMentionSuggest((s.sel + 1) % n);
  else if (e.key === 'ArrowUp') selectMentionSuggest((s.sel + n - 1) % n);
  else if ((e.key === 'Enter' || e.key === 'Tab') && !e.shiftKey) acceptMentionSuggest(s.sel);
  else if (e.key === 'Escape') {
    s.dismissed = { field, start: s.start, chat: field.mentionChat?.() };
    hideMentionSuggest();
  } else return;
  e.preventDefault();
  e.stopImmediatePropagation();
}

/**
 * Erwähnungen an ein Eingabefeld hängen. chat() = ID des Chats, in dem man jemanden erwähnen kann (Gruppe bzw. Netz-Gruppe,
 * Handy ab Stufe 21), sonst null – dann bleibt es beim Mitwandern der Bereiche ohne Vorschläge. box: Element, über dem die
 * Liste erscheint. Vor attachEmojiSuggest aufrufen: Die Tasten hören dann zuerst hier.
 */
function attachMentionSuggest(field, { box = null, chat = () => null, blocked = () => false } = {}) {
  field.mentionSuggestBox = box;
  field.mentionChat = chat;
  field.mentionBlocked = blocked;
  if (field._mentionBasis === undefined) setFieldMentions(field, []);
  field.addEventListener('keydown', (e) => mentionSuggestKey(e, field), true);
  // Capture: vor dem input-Listener des Felds selbst (Entwurf, Senden-Knopf), der den Stand danach braucht.
  field.addEventListener('input', () => trackFieldMentions(field), true);
  field.addEventListener('input', () => updateMentionSuggest(field));
  for (const type of ['click', 'keyup', 'focus']) field.addEventListener(type, (e) => (e.type !== 'keyup' || !['ArrowUp', 'ArrowDown', 'Enter', 'Tab', 'Escape'].includes(e.key)) && updateMentionSuggest(field));
  field.addEventListener('blur', () => mentionSuggest.field === field && hideMentionSuggest());
}

/** Stufe 31: Muss vor der Info erst die Mitgliederliste da sein (ob „Kontaktanfrage senden“ kommt)? Nur in MeshUp-Gruppen. */
function waitsForRequest(chat) {
  return canUse('contactRequest') && !mentionPeopleNow(chat) && !S.chats.find((c) => c.id === chat)?.network;
}

/**
 * Erwähnung in einer Blase angeklickt (nur, wenn das Handy sie als „open“ meldet): Info zur Person bzw. – kein gespeicherter
 * Kontakt (Stufe 31) – die Karte mit „Kontaktanfrage senden“ an der Erwähnung (anchor); name = so steht sie im Text.
 */
async function openMention(id, name = '', anchor = null) {
  const chat = S.open;
  if (!chat || !id || !canUse('mentions')) return;
  const people = waitsForRequest(chat) ? await loadMentionPeople(chat) : mentionPeopleNow(chat);
  if (S.open !== chat) return;
  const p = people?.find((x) => x.id === id);
  if (p?.request && canUse('contactRequest')) return contactRequestCard(chat, p, anchor);
  openMemberInfo(chat, { key: id, name: p?.name || name, avatarId: p?.avatarId ?? null });
}

/**
 * Name bzw. Bild am Absender in einer Gruppe angeklickt: Info zum Mitglied – sofort, ohne auf die Mitgliederliste zu warten
 * (das Handy entscheidet); ab Stufe 31 wartet eine MeshUp-Gruppe auf sie, weil ein Mitglied ohne gespeicherten Kontakt
 * erst die Karte mit „Kontaktanfrage senden“ bekommt. Ist die Liste da (Vorschläge nach „@“), bleiben ich und anonyme
 * Mitglieder gleich ohne; Ausgetretene einer MeshUp-Gruppe auch. In Netz-Gruppen fehlen Absender oft in der gekürzten Liste
 * großer Gruppen – dort öffnet der Klick trotzdem. known = {name, avatarId}, wenn die Person nicht der Absender von messageId
 * ist (Leser unter einer Nachricht, readmarks.js).
 */
async function openSenderInfo(key, messageId, anchor = null, known = null) {
  const chat = S.open;
  if (!chat || !key) return;
  const people = waitsForRequest(chat) ? await loadMentionPeople(chat) : mentionPeopleNow(chat);
  if (S.open !== chat) return;
  const p = people?.find((x) => x.id === key);
  if (p && (p.me || p.anonymous)) return;
  if (people && !p && !S.chats.find((c) => c.id === chat)?.network) return;
  if (!people) loadMentionPeople(chat);
  if (p?.request && canUse('contactRequest')) return contactRequestCard(chat, p, anchor);
  const m = msgById(messageId);
  openMemberInfo(chat, { key, name: p?.name || known?.name || m?.sender || '', avatarId: p?.avatarId ?? known?.avatarId ?? m?.senderAvatarId ?? null });
}

/**
 * Stufe 31: Kontaktanfrage an Mitglied p ({id, name}) der Gruppe chat („contactRequest“) – danach ein Hinweis, und ist gerade
 * seine Info offen, steht sie neu da (ohne „Nicht in deinen Kontakten“).
 */
async function sendContactRequest(chat, p) {
  try {
    const r = await api.rpc('contactRequest', { chat, member: p.id });
    // Danach ist die Person gespeichert: die Liste (mit request) beim nächsten Klick neu holen.
    mentionPeopleCache.delete(chat);
    toast(t(r?.sent === false ? 'contact_request_already' : 'contact_request_sent', { name: p.name }));
    if (S.panel === 'member' && S.member?.key === p.id && S.open === chat) renderPanel();
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Stufe 31: Karte zu Mitglied p der Gruppe chat, das kein gespeicherter Kontakt ist – wie das Blatt in der App
 * (ContactRequestSheet): Bild, Name, „Nicht in deinen Kontakten“, darunter „Kontaktanfrage senden“ (hervorgehoben),
 * „Nachricht schreiben“ und „Kontaktinfo“. Steht an der angeklickten Stelle (anchor), sonst mittig.
 */
function contactRequestCard(chat, p, anchor = null) {
  closeFloating();
  const mm = { key: p.id, name: p.name, avatarId: p.avatarId ?? null };
  const item = (iconName, label, run, cls = '') =>
    h(
      'button',
      {
        class: cls,
        role: 'menuitem',
        onclick: () => {
          closeFloating();
          run();
        },
      },
      icon(iconName),
      h('span', {}, label),
    );
  const card = h(
    'div',
    { class: 'menu with-icons contact-request', role: 'menu', 'aria-label': p.name },
    h(
      'div',
      { class: 'cr-head' },
      avatar(p.avatarId, 44, p.name, p.id),
      h('div', { class: 'cr-body' }, h('div', { class: 'cr-name' }, p.name), h('div', { class: 'cr-sub' }, t('not_in_contacts'))),
    ),
    item('personAdd', t('contact_request_send'), () => sendContactRequest(chat, p), 'primary'),
    item('chat', t('contact_request_message'), () => openMemberChat({ id: chat }, mm)),
    item('info', t('contact_info'), () => openMemberInfo(chat, mm)),
  );
  const middle = { left: window.innerWidth / 2, top: window.innerHeight / 2, bottom: window.innerHeight / 2, width: 0, height: 0 };
  placeNear(card, anchor?.isConnected ? anchor : middle, false);
  card.querySelector('button')?.focus();
}

// Klick daneben schließt die Liste (auch wenn das Feld dabei verschwindet).
document.addEventListener(
  'mousedown',
  (e) => {
    const s = mentionSuggest;
    if (s.el && !s.el.contains(e.target) && e.target !== s.field) hideMentionSuggest();
  },
  true,
);
window.addEventListener('resize', () => hideMentionSuggest());
