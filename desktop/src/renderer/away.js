'use strict';

/*
 * Abwesenheit des Gegenübers (Stufe 67, data.Away in der App): Einzelchats tragen in „chats“ away {from, until, text} –
 * Zeiten in ms, text leer oder kurz. Solange sie läuft, steht über dem Verlauf ein kleines Banner. Das Handy schickt auch eine
 * künftige mit; Beginn und Ende bestimmt der Computer selbst, sonst bliebe das Banner ohne Verbindung stehen.
 *
 * Läuft in der Oberfläche (window.MeshAway) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshAway = api;
})(globalThis, () => {
  /** setTimeout zählt im Ruhezustand nicht mit: spätestens jede Minute nachsehen. */
  const MAX_WAIT_MS = 60_000;

  /** Laufende Abwesenheit dieses Chats oder null. */
  function current(chat, now) {
    const a = chat?.away;
    if (!a || !Number.isFinite(a.from) || !Number.isFinite(a.until)) return null;
    return a.from <= now && now < a.until ? { from: a.from, until: a.until, text: typeof a.text === 'string' ? a.text : '' } : null;
  }

  /** In wie vielen ms sich die Anzeige ändern kann – null, wenn nichts mehr kommt. */
  function wait(chat, now) {
    const a = chat?.away;
    if (!a || !Number.isFinite(a.from) || !Number.isFinite(a.until) || a.until <= now) return null;
    const next = now < a.from ? a.from : a.until;
    return Math.min(MAX_WAIT_MS, Math.max(250, next - now));
  }

  /** „27. Dezember, 14:00“ – mit Jahr nur, wenn es nicht das laufende ist. */
  function moment(at, now, locale) {
    const sameYear = new Date(at).getFullYear() === new Date(now).getFullYear();
    const day = new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'short', ...(sameYear ? {} : { year: 'numeric' }) }).format(at);
    return `${day}, ${new Intl.DateTimeFormat(locale, { timeStyle: 'short' }).format(at)}`;
  }

  return { current, wait, moment, MAX_WAIT_MS };
});
