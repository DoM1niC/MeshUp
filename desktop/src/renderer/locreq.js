'use strict';
/* global api, S, h, icon, t, toast, errorText, canUse, lockTitle, fmtTime, renderMessages, currentChat, overlayRoot */

/*
 * Bitte um den Live-Standort am Computer (Funktionsstufe 7 auf dem Handy): Blasen „Du hast um den Live-Standort
 * gebeten“ bzw. „Anna möchte deinen Live-Standort sehen“ mit Stand (wartet, geteilt, abgelehnt, abgelaufen), anfragen
 * aus dem Anhang-Menü, ablehnen und teilen. Teilen startet das Handy nur selbst, wenn die App dort gerade offen ist –
 * Android erlaubt den Standort sonst nicht. Dann meldet es „confirmOnPhone“, hier steht „Auf dem Handy bestätigen“,
 * und das Handy zeigt eine Benachrichtigung mit „Teilen“. Den Stand rechnet das Handy aus; offen wird hier nach der Uhr
 * des Computers zu abgelaufen (until).
 */

/** Wie LocationRequests.DURATIONS in der App: 15 Minuten, 1 Stunde (vorgewählt), 8 Stunden. */
const LOCREQ_DURATIONS = [15 * 60000, 3600000, 8 * 3600000];

/** Anfragen, bei denen das Handy „Auf dem Handy bestätigen“ gemeldet hat – bis sie nicht mehr offen sind. */
const locreqConfirm = new Set();

/** Stand nach der Uhr des Computers: open, shared, declined oder expired. */
function locreqState(r, now = Date.now()) {
  return r.state === 'open' && !(r.until > now) ? 'expired' : r.state;
}

/** „14:30“ bzw. „morgen, 14:30“ – eine Anfrage gilt höchstens einen Tag. */
function locreqUntil(until, now = Date.now()) {
  const time = fmtTime.format(until);
  return new Date(until).toDateString() === new Date(now).toDateString() ? time : t('locreq_tomorrow', { time });
}

/** „15 Minuten“, „1 Stunde“ … */
function locreqDuration(ms) {
  const minutes = Math.round(ms / 60000);
  return minutes % 60 === 0 ? t('locreq_hours', { count: minutes / 60 }) : t('locreq_minutes', { count: minutes });
}

/** Zum Ablauf der nächsten offenen Anfrage neu zeichnen – auch ohne neue Daten vom Handy. */
let locreqTimer = null;
let locreqTimerAt = 0;
function scheduleLocreqRender(r, now = Date.now()) {
  if (locreqState(r, now) !== 'open') return;
  if (locreqTimer && locreqTimerAt > now && locreqTimerAt <= r.until) return;
  clearTimeout(locreqTimer);
  locreqTimerAt = r.until;
  locreqTimer = setTimeout(() => {
    locreqTimer = null;
    locreqTimerAt = 0;
    renderMessages();
  }, Math.min(2 ** 31 - 1, Math.max(500, r.until - now + 50)));
}

/** Die Blase einer Anfrage (Nachricht der Art 8 mit m.locationRequest). */
function locationRequestEl(m) {
  const r = m.locationRequest;
  const now = Date.now();
  const state = locreqState(r, now);
  scheduleLocreqRender(r, now);
  if (state !== 'open') locreqConfirm.delete(m.id);
  const status = {
    open: ['schedule', m.outgoing ? t('locreq_waiting', { time: locreqUntil(r.until, now) }) : t('locreq_open_until', { time: locreqUntil(r.until, now) })],
    shared: ['check', m.outgoing ? t('locreq_shared_out') : t('locreq_shared_in')],
    declined: ['block', m.outgoing ? t('locreq_declined_out') : t('locreq_declined_in')],
    expired: ['timer', t('locreq_expired')],
  }[state] || ['timer', t('locreq_expired')];
  const title = m.outgoing ? t('locreq_title_out') : t('locreq_title_in', { name: m.sender || '' });
  const answerable = !m.outgoing && state === 'open' && r.canAnswer && !m.deleted;
  const locked = !canUse('locationRequest');
  let actions = null;
  if (answerable && locreqConfirm.has(m.id)) {
    actions = h('div', { class: 'locreq-confirm', title: t('locreq_confirm_phone_hint') }, icon('phone'), h('span', {}, t('locreq_confirm_phone')));
  } else if (answerable) {
    actions = h(
      'div',
      { class: 'locreq-actions' },
      h('button', { class: 'locreq-decline', disabled: locked, title: lockTitle('locationRequest', t('locreq_decline')), onclick: () => declineLocationRequest(m) }, t('locreq_decline')),
      h('button', { class: 'locreq-share', disabled: locked, title: lockTitle('locationRequest', t('locreq_share')), onclick: () => shareLocationDialog(m) }, icon('place'), t('locreq_share')),
    );
  }
  return h(
    'div',
    { class: `locreq ${state}` },
    h(
      'div',
      { class: 'locreq-head' },
      h('span', { class: 'locreq-icon' }, icon('place')),
      h('div', { class: 'locreq-body' }, h('div', { class: 'locreq-title' }, title), h('div', { class: 'locreq-status' }, icon(status[0]), h('span', {}, status[1]))),
    ),
    actions,
  );
}

/** Im Einzelchat um den Live-Standort bitten (Anhang-Menü). Läuft schon eine Anfrage, sagt das Handy es. */
function requestLiveLocation() {
  const c = currentChat();
  if (!c || c.group || c.broadcast) return;
  api.rpc('locationRequest', { chat: c.id }).catch((e) => toast(errorText(e)));
}

/** Gibt es hier „Live-Standort anfragen“? Nur in Einzelchats mit nicht blockierten Kontakten. */
function canRequestLiveLocation(c = currentChat()) {
  return !!c && !c.group && !c.broadcast && !c.blocked;
}

function declineLocationRequest(m) {
  api.rpc('locationDecline', { message: m.id }).catch((e) => toast(errorText(e)));
}

/** „Teilen“: Dauer wählen wie in der App, dann ans Handy – das startet selbst oder lässt dort bestätigen. */
function shareLocationDialog(m) {
  let choice = LOCREQ_DURATIONS[1];
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog locreq-dialog', role: 'dialog' },
      h('h3', {}, t('locreq_share_title')),
      h('p', {}, t('locreq_share_text', { name: m.sender || '' })),
      h(
        'div',
        { class: 'radio-list' },
        LOCREQ_DURATIONS.map((ms) =>
          h(
            'label',
            { class: 'radio-row' },
            h('input', { type: 'radio', name: 'locreq-duration', checked: ms === choice, onchange: () => { choice = ms; } }),
            h('span', {}, locreqDuration(ms)),
          ),
        ),
      ),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => overlay.remove() }, t('cancel')),
        h('button', { class: 'locreq-confirm-share', onclick: () => { overlay.remove(); shareLocation(m, choice); } }, t('locreq_share')),
      ),
    ),
  );
  overlayRoot().append(overlay);
}

async function shareLocation(m, duration) {
  try {
    const result = await api.rpc('locationShare', { message: m.id, duration });
    if (result?.confirmOnPhone) {
      locreqConfirm.add(m.id);
      renderMessages();
      toast(t('locreq_confirm_phone_hint'));
    }
  } catch (e) {
    toast(errorText(e));
  }
}
