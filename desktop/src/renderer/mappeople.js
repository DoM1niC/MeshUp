'use strict';

/*
 * Wer auf die Karte am Computer kommt (map.js) – wie ui.location.MapPeople in der App: die geöffnete Standort-Nachricht
 * und alle laufenden Live-Standorte (Ereignis „liveMap“ vom Handy, Stufe 24), je Absender nur die neueste Position,
 * eigene Freigaben zusammengefasst. Dazu, wie aktuell jemand ist und was unter dem Namen steht.
 *
 * Ein Eintrag (vom Handy bzw. aus einer Nachricht, [fromMessage]): {message, chat, key, name, avatarId, own, lat, lon,
 * accuracy, updated, until}; until 0 = fester Standort.
 *
 * Läuft in der Oberfläche (window.MeshMapPeople) und unter Node (test/mappeople.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMapPeople = api;
})(globalThis, () => {
  const ME = 'me';
  /** Live-Standorte melden sich alle zwei Minuten; nach fünf ohne Nachricht gelten sie als veraltet. */
  const STALE_AFTER_MS = 5 * 60000;
  /** Reihenfolge in der Liste (wie Freshness in der App). */
  const FRESHNESS = Object.freeze(['live', 'stale', 'fixed', 'ended']);

  const hasPosition = (e) => Number.isFinite(e?.lat) && Number.isFinite(e?.lon);

  function freshness(e, now) {
    if (!e.until) return 'fixed';
    if (e.until <= now) return 'ended';
    if (!e.own && now - e.updated > STALE_AFTER_MS) return 'stale';
    return 'live';
  }

  function person(id, e, now) {
    return { ...e, id, freshness: freshness(e, now), focused: false, shares: 1 };
  }

  /**
   * Personen auf der Karte: [focus] (die geöffnete Standort-Nachricht, auch fest oder beendet) und alle laufenden aus
   * [live]. Reihenfolge: geöffneter Standort, dann laufende, veraltete, feste (je nach Name), eigener zuletzt.
   */
  function build(focus, live, now) {
    const running = (live || []).filter((e) => e.until > now && hasPosition(e));
    const people = new Map();
    const own = running.filter((e) => e.own);
    if (own.length) {
      const latest = own.reduce((a, b) => (b.updated > a.updated ? b : a));
      people.set(ME, { ...person(ME, latest, now), shares: own.length, until: Math.max(...own.map((e) => e.until)) });
    }
    const byKey = new Map();
    for (const e of running.filter((x) => !x.own)) {
      const prev = byKey.get(e.key);
      if (!prev || e.updated > prev.updated) byKey.set(e.key, e);
    }
    for (const [key, e] of byKey) people.set(`live:${key}`, person(`live:${key}`, e, now));
    if (focus && hasPosition(focus)) {
      // Ein laufender Live-Standort gehört zu seiner Person; sonst ein eigener Eintrag.
      const liveId = !(focus.until > now) ? null : focus.own ? ME : `live:${focus.key}`;
      const existing = liveId && people.get(liveId);
      if (existing) people.set(liveId, { ...existing, focused: true });
      else people.set(`msg:${focus.message}`, { ...person(`msg:${focus.message}`, focus, now), focused: true });
    }
    return [...people.values()].sort(
      (a, b) =>
        Number(!a.focused) - Number(!b.focused) ||
        Number(a.own) - Number(b.own) ||
        FRESHNESS.indexOf(a.freshness) - FRESHNESS.indexOf(b.freshness) ||
        String(a.name || '').toLowerCase().localeCompare(String(b.name || '').toLowerCase()),
    );
  }

  /** Eintrag aus einer Standort-Nachricht im Chat ([chat] = ihr Chat): fest, laufend oder beendet wie in der App. */
  function fromMessage(m, chat) {
    const loc = m?.location;
    if (!loc) return null;
    return {
      message: m.id,
      chat: chat || null,
      key: m.senderKey || '',
      name: m.sender || '',
      avatarId: m.outgoing ? null : m.senderAvatarId || null,
      own: !!m.outgoing,
      lat: loc.lat,
      lon: loc.lon,
      accuracy: loc.accuracy || 0,
      updated: loc.updated || m.time,
      until: loc.until > 0 ? loc.until : 0,
    };
  }

  /** Gibt es gerade einen laufenden Live-Standort (für „Live-Standorte“ im Menü, wie in der App)? */
  function anyRunning(live, now) {
    return (live || []).some((e) => e.until > now && hasPosition(e));
  }

  /**
   * Was unter dem Namen steht, ohne Text: {kind, …} – kind 'ownChats' (shares, until), 'own' (until), 'live' (until, ago),
   * 'stale' (ago), 'fixed' (at, accuracy), 'ended' (at). ago = [agoOf].
   */
  function status(p, now) {
    switch (p.freshness) {
      case 'live':
        if (p.own) return p.shares > 1 ? { kind: 'ownChats', shares: p.shares, until: p.until } : { kind: 'own', until: p.until };
        return { kind: 'live', until: p.until, ago: agoOf(p.updated, now) };
      case 'stale':
        return { kind: 'stale', ago: agoOf(p.updated, now) };
      case 'fixed':
        return { kind: 'fixed', at: p.updated, accuracy: p.accuracy > 0 ? Math.round(p.accuracy) : 0 };
      default:
        return { kind: 'ended', at: p.updated };
    }
  }

  /** „gerade eben“ {kind: 'now'}, {kind: 'min', n}, {kind: 'hours', n}, sonst {kind: 'at', at} – wie agoText in der App. */
  function agoOf(time, now) {
    const minutes = Math.max(0, Math.floor((now - time) / 60000));
    if (minutes < 1) return { kind: 'now' };
    if (minutes < 60) return { kind: 'min', n: minutes };
    if (minutes < 24 * 60) return { kind: 'hours', n: Math.floor(minutes / 60) };
    return { kind: 'at', at: time };
  }

  return Object.freeze({ ME, STALE_AFTER_MS, FRESHNESS, build, fromMessage, anyRunning, status, agoOf, freshness });
});
