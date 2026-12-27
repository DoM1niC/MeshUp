'use strict';
/* global h, icon, t, api, toast, errorText, simpleDialog, openMessageFile, saveMessageFile, initialsOf, initialsEl, javaHash, isDark,
   INITIALS_DARK, INITIALS_LIGHT, LOCALE, fmtTime */

/*
 * Kontakte (Visitenkarten) und Termine im Chat am Computer. Das Handy schickt sie fertig gelesen im Feld „card“ der
 * Nachricht (DesktopCards.kt) – für Karten-Nachrichten und für .vcf-/.ics-Dateien (card.file). Speichern und mit der
 * Standard-App öffnen: Karten-Nachrichten holen ihre Datei per „media“ (card: true), Dateien gehen die gewohnten
 * Datei-Wege. Ältere Handys schicken kein „card“ – dann bleibt es beim Text bzw. bei der Datei.
 */

const CARD_RED = '#e5484d';

/** Karte einer Nachricht (Kontakte bzw. Termin); null, wenn keine dabei ist. */
function cardEl(m) {
  const card = m.card;
  if (card?.type === 'contact' && card.contacts?.length) return contactCardEl(m, card);
  if (card?.type === 'event' && card.event) return eventCardEl(m, card.event);
  return null;
}

/** „👤 Max Mustermann“ bzw. „📅 Teamtreffen“ – für Zitate; null ohne Karte. */
function cardPreview(m) {
  const card = m.card;
  if (card?.type === 'contact' && card.contacts?.length) return `👤 ${contactsLabel(card.contacts)}`;
  if (card?.type === 'event' && card.event) return `📅 ${card.event.title || t('card_event')}`;
  return null;
}

function contactsLabel(list) {
  return list.length === 1 ? list[0].name : t('card_contacts_label', { name: list[0].name, count: list.length - 1 });
}

/** Foto aus der vCard oder Initialen auf einer festen Farbe je Name (wie in der App). */
function cardAvatar(c, size) {
  const el = h('div', { class: 'avatar card-avatar', style: { width: `${size}px`, height: `${size}px`, fontSize: `${Math.round(size * 0.4)}px` } });
  if (c.photo) {
    el.append(h('img', { src: `data:image/jpeg;base64,${c.photo}`, alt: '' }));
    return el;
  }
  const initials = initialsOf(c.name);
  const pairs = isDark() ? INITIALS_DARK : INITIALS_LIGHT;
  if (initials) {
    const [bg, fg] = pairs[((javaHash(c.name || '') % pairs.length) + pairs.length) % pairs.length];
    el.style.background = bg;
    el.style.color = fg;
    el.append(initialsEl(initials));
  } else {
    el.append(icon('person'));
  }
  return el;
}

function contactCardEl(m, card) {
  const list = card.contacts;
  const first = list[0];
  const single = list.length === 1;
  const primary = first.phones?.[0]?.value || first.emails?.[0]?.value || null;
  const fields = (first.phones?.length || 0) + (first.emails?.length || 0) + (first.addresses?.length || 0) + (first.urls?.length || 0);
  const more = Math.max(0, fields - (primary ? 1 : 0));
  const sub = [first.org, first.title].filter(Boolean).join(' · ');
  const head = h(
    'button',
    { class: 'card-head', title: t('card_details'), onclick: () => contactDetails(m) },
    single ? cardAvatar(first, 46) : h('span', { class: 'card-stack' }, list.slice(0, 3).map((c) => cardAvatar(c, 38))),
    h(
      'span',
      { class: 'card-body' },
      h('span', { class: 'card-title' }, single ? first.name : contactsLabel(list)),
      single && sub ? h('span', { class: 'card-sub' }, sub) : null,
      single && primary ? h('span', { class: 'card-line' }, primary) : null,
      single && more ? h('span', { class: 'card-sub' }, t('card_more', { count: more })) : null,
      single ? null : h('span', { class: 'card-sub' }, list.slice(1).map((c) => c.name).join(', ')),
    ),
  );
  return h(
    'div',
    { class: 'card contact-card' },
    head,
    h(
      'div',
      { class: 'card-actions' },
      h('button', { class: 'card-save', onclick: () => saveCard(m) }, icon('download'), t('card_save_vcf')),
      h('button', { class: 'card-open', onclick: () => contactDetails(m) }, single ? t('card_details') : t('card_view_all')),
    ),
  );
}

// ------------------------------------------------------------------ Termine

/** Termin als lokale Daten: ganztägig nach Datum (Ende ausschließlich), sonst nach Zeitpunkt. */
function eventDates(e) {
  if (e.allDay && e.startDate) {
    const [y1, m1, d1] = e.startDate.split('-').map(Number);
    const [y2, m2, d2] = (e.endDate || e.startDate).split('-').map(Number);
    return { start: new Date(y1, m1 - 1, d1), end: new Date(y2, m2 - 1, d2) };
  }
  return { start: new Date(e.start), end: new Date(e.end || e.start) };
}

function dayText(d, long) {
  const sameYear = d.getFullYear() === new Date().getFullYear();
  const opts = long ? { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' } : { weekday: 'short', day: 'numeric', month: 'short' };
  if (!long && !sameYear) opts.year = 'numeric';
  return new Intl.DateTimeFormat(LOCALE, opts).format(d);
}

/** „Di., 6. Okt. · 14:00–15:00“, ganztägig nur das Datum (mehrere Tage „… – …“), über Mitternacht mit beiden Tagen. */
function eventWhen(e, long = false) {
  const { start, end } = eventDates(e);
  if (e.allDay) {
    const last = new Date(end.getFullYear(), end.getMonth(), end.getDate() - 1);
    const range = last > start ? `${dayText(start, long)} – ${dayText(last, long)}` : dayText(start, long);
    return `${range} · ${t('card_all_day')}`;
  }
  const from = fmtTime.format(start);
  if (end <= start) return `${dayText(start, long)} · ${from}`;
  const midnight = end.getHours() === 0 && end.getMinutes() === 0 && end - start <= 86400000;
  if (start.toDateString() === end.toDateString() || midnight) return `${dayText(start, long)} · ${from}–${fmtTime.format(end)}`;
  return `${dayText(start, long)}, ${from} – ${dayText(end, long)}, ${fmtTime.format(end)}`;
}

/** Weicht die Zone des Termins von der eigenen ab: „13:00–14:00 in London“, sonst null. */
function eventZoneHint(e) {
  if (e.allDay || !e.zone) return null;
  try {
    const there = new Intl.DateTimeFormat(LOCALE, { hour: '2-digit', minute: '2-digit', timeZone: e.zone });
    const here = new Intl.DateTimeFormat(LOCALE, { hour: '2-digit', minute: '2-digit' });
    const start = new Date(e.start);
    const end = new Date(e.end || e.start);
    if (there.format(start) === here.format(start)) return null;
    const times = end > start ? `${there.format(start)}–${there.format(end)}` : there.format(start);
    const place = /^[A-Za-z]+\//.test(e.zone) ? e.zone.split('/').pop().replace(/_/g, ' ') : e.zone;
    return t('card_zone_hint', { times, place });
  } catch {
    return null;
  }
}

/** Kalenderblatt: Monat im roten Kopf, groß der Tag, darunter der Wochentag. */
function calendarTile(e, big = false) {
  const { start } = eventDates(e);
  const month = new Intl.DateTimeFormat(LOCALE, { month: 'short' }).format(start).replace(/\.$/, '').toLocaleUpperCase(LOCALE);
  return h(
    'span',
    { class: `cal-tile${big ? ' big' : ''}` },
    h('span', { class: 'cal-month', style: { background: CARD_RED } }, month),
    h('span', { class: 'cal-day' }, String(start.getDate())),
    h('span', { class: 'cal-weekday' }, new Intl.DateTimeFormat(LOCALE, { weekday: 'short' }).format(start)),
  );
}

function eventCardEl(m, e) {
  const hint = eventZoneHint(e);
  const head = h(
    'button',
    { class: 'card-head', title: t('card_details'), onclick: () => eventDetails(m) },
    calendarTile(e),
    h(
      'span',
      { class: 'card-body' },
      h('span', { class: 'card-title' }, e.title || t('card_untitled')),
      h('span', { class: 'card-line' }, eventWhen(e)),
      hint ? h('span', { class: 'card-sub' }, hint) : null,
      e.location ? h('span', { class: 'card-sub' }, `📍 ${e.location}`) : null,
      e.repeat ? h('span', { class: 'card-sub' }, `🔁 ${e.repeat}`) : null,
      e.description ? h('span', { class: 'card-desc' }, e.description) : null,
    ),
  );
  return h(
    'div',
    { class: 'card event-card' },
    head,
    h(
      'div',
      { class: 'card-actions' },
      h('button', { class: 'card-open', onclick: () => openCard(m) }, icon('open'), t('card_to_calendar')),
      h('button', { class: 'card-save', title: t('save_as'), onclick: () => saveCard(m) }, icon('download')),
    ),
  );
}

// ------------------------------------------------------------------ Speichern, öffnen, Details

/** Bytes und Name einer Karten-Nachricht vom Handy. */
async function cardBytes(m) {
  const r = await api.rpc('media', { message: m.id, card: true });
  const bin = atob(r.data);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return { bytes, name: r.name || (m.card?.type === 'event' ? 'event.ics' : 'contact.vcf') };
}

/** „Kontakt speichern (.vcf)“ bzw. Termin als .ics speichern – mit „Speichern unter“. */
async function saveCard(m) {
  if (m.card?.file) return saveMessageFile(m);
  try {
    const { bytes, name } = await cardBytes(m);
    const saved = await api.saveBytes(bytes, name);
    if (saved) toast(t('saved_to', { path: saved }));
  } catch (err) {
    toast(errorText(err));
  }
}

/** „Zum Kalender (.ics)“ bzw. Kontakt mit der Standard-App öffnen (Kalender, Adressbuch). */
async function openCard(m) {
  if (m.card?.file) return openMessageFile(m);
  try {
    const { bytes, name } = await cardBytes(m);
    await api.openBytes(bytes, name);
  } catch (err) {
    toast(errorText(err));
  }
}

function copyValue(value) {
  api.copyText(value).then(() => toast(t('card_copied')));
}

/** Zeile in den Details: Wert und Art; Klick kopiert (bzw. öffnet Webseite und Karte). */
function cardField(label, value, open) {
  return h(
    'button',
    { class: 'card-field', title: open ? t('open') : t('copy_text'), onclick: () => (open ? api.openExternal(open) : copyValue(value)) },
    h('span', { class: 'card-field-value' }, value),
    label ? h('span', { class: 'card-field-label' }, label) : null,
  );
}

function webUrl(url) {
  const u = String(url || '').trim();
  if (/^https?:\/\//i.test(u)) return u;
  if (/^[a-z][a-z0-9+.-]*:(?!\d)/i.test(u)) return null;
  return `https://${u}`;
}

/** Geburtstag wie in der App: „1985-04-12“ → „12. April 1985“, ohne Jahr „--04-12“ → „12. April“; sonst unverändert. */
function birthdayText(raw, locale) {
  const s = String(raw || '').trim();
  const full = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
  const noYear = /^--(\d{2})-(\d{2})$/.exec(s);
  try {
    if (full) return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' }).format(Date.UTC(+full[1], +full[2] - 1, +full[3]));
    // Schaltjahr als Platzhalter, damit auch der 29. Februar bleibt.
    if (noYear) return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'long', timeZone: 'UTC' }).format(Date.UTC(2000, +noYear[1] - 1, +noYear[2]));
  } catch {
    // Unbekannte Sprache: wie geliefert.
  }
  return s.replace(/^--/, '');
}

function contactDetails(m) {
  const list = m.card?.contacts || [];
  const sections = list.map((c) =>
    h(
      'div',
      { class: 'card-detail' },
      h(
        'div',
        { class: 'card-detail-head' },
        cardAvatar(c, 56),
        h('div', {}, h('div', { class: 'card-detail-name' }, c.name), c.org || c.title ? h('div', { class: 'card-sub' }, [c.title, c.org].filter(Boolean).join(' · ')) : null),
      ),
      (c.phones || []).map((f) => cardField(f.label, f.value)),
      (c.emails || []).map((f) => cardField(f.label, f.value)),
      (c.addresses || []).map((a) => cardField(a.label, (a.lines || [a.value]).join('\n'), `https://www.openstreetmap.org/search?query=${encodeURIComponent(a.value)}`)),
      (c.urls || []).map((f) => cardField(f.label, f.value, webUrl(f.value))),
      c.birthday ? cardField(t('card_birthday'), birthdayText(c.birthday, LOCALE)) : null,
      c.note ? cardField(t('card_note'), c.note) : null,
    ),
  );
  const overlay = simpleDialog(list.length > 1 ? t('card_contacts_n', { count: list.length }) : list[0]?.name || t('card_contact'), [
    ...sections,
    h('div', { class: 'card-detail-actions' }, h('button', { onclick: () => saveCard(m) }, icon('download'), t('card_save_vcf')), h('button', { onclick: () => openCard(m) }, icon('open'), t('open'))),
  ]);
  overlay.querySelector('.dialog').classList.add('card-dialog');
  return overlay;
}

function eventDetails(m) {
  const e = m.card?.event;
  if (!e) return null;
  const hint = eventZoneHint(e);
  const overlay = simpleDialog(e.title || t('card_untitled'), [
    h('div', { class: 'card-detail-head' }, calendarTile(e, true), h('div', {}, h('div', { class: 'card-line' }, eventWhen(e, true)), hint ? h('div', { class: 'card-sub' }, hint) : null)),
    e.location ? cardField(t('card_location'), e.location, `https://www.openstreetmap.org/search?query=${encodeURIComponent(e.location)}`) : null,
    e.repeat ? cardField(t('card_repeat'), e.repeat) : null,
    e.url ? cardField('', e.url, webUrl(e.url)) : null,
    e.description ? h('div', { class: 'card-detail-desc' }, e.description) : null,
    h('div', { class: 'card-detail-actions' }, h('button', { onclick: () => openCard(m) }, icon('open'), t('card_to_calendar')), h('button', { onclick: () => saveCard(m) }, icon('download'), t('card_save_ics'))),
  ]);
  overlay.querySelector('.dialog').classList.add('card-dialog');
  return overlay;
}

if (typeof module === 'object' && module.exports) module.exports = { eventDates, webUrl, birthdayText };
