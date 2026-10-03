'use strict';

/*
 * Nachrichteninfo am Computer: warum eine Nachricht noch nicht zugestellt ist („pending“) und wie sie ankam
 * („route“). Beides schickt das Handy in der Antwort auf „info“ (DesktopApi.messageInfo, delivery.PendingReasons und
 * delivery.DeliveryRoute in der App); ältere Handys schicken es nicht – dann bleibt es beim bisherigen Text. Den Text
 * baut der Computer in seiner Sprache aus dem Grund; einen unbekannten Grund (neueres Handy) zeigt er so, wie das
 * Handy ihn mitschickt.
 *
 * Läuft in der Oberfläche (window.MeshDelivery) und in den Tests (require). t ist MeshI18n.t.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshDelivery = api;
})(globalThis, () => {
  const MINUTE = 60000;
  const HOUR = 60 * MINUTE;
  const DAY = 24 * HOUR;

  /** Grund (PendingReason.key in der App) → Text. */
  const REASONS = Object.freeze({
    connected: 'reason_connected',
    woken: 'reason_woken',
    waking: 'reason_waking',
    nodeConnecting: 'reason_node_connecting',
    notWakeable: 'reason_not_wakeable',
    nodeUnreachable: 'reason_node_unreachable',
    nodesOff: 'reason_nodes_off',
    noInternet: 'reason_no_internet',
    expired: 'reason_expired',
  });

  /** Wege (DeliveryPath.key in der App) → Name bzw. Zustellweg und Symbol. */
  const VIA = Object.freeze({ wifi: 'via_wifi', bluetooth: 'via_bluetooth', node: 'via_node', address: 'via_address' });
  const ROUTE = Object.freeze({ wifi: 'route_wifi', bluetooth: 'route_bluetooth', node: 'route_node', address: 'route_address' });
  const ICON = Object.freeze({ wifi: 'wifi', bluetooth: 'bluetooth', node: 'cloud', address: 'lan', relayed: 'devices' });

  /** Vergangene Zeit, abgerundet: {unit: 'now'|'minutes'|'hours'|'days', n}. */
  function elapsed(ms) {
    if (ms < MINUTE) return { unit: 'now', n: 0 };
    if (ms < HOUR) return { unit: 'minutes', n: Math.floor(ms / MINUTE) };
    if (ms < DAY) return { unit: 'hours', n: Math.floor(ms / HOUR) };
    return { unit: 'days', n: Math.floor(ms / DAY) };
  }

  /** Verbleibende Zeit, aufgerundet: ein frisch gesendeter Umschlag „läuft in 14 Tagen ab“. */
  function remaining(ms) {
    const minutes = Math.max(1, Math.ceil(ms / MINUTE));
    if (minutes < 60) return { unit: 'minutes', n: minutes };
    const hours = Math.ceil(ms / HOUR);
    if (hours < 24) return { unit: 'hours', n: hours };
    return { unit: 'days', n: Math.ceil(ms / DAY) };
  }

  function span(prefix, s, t) {
    return s.unit === 'now' ? t(`${prefix}_now`) : t(`${prefix}_${s.unit}`, { count: s.n });
  }

  /** „gerade eben“, „vor 3 Min.“ … */
  const ago = (ms, t) => span('ago', elapsed(ms), t);
  /** „gerade gesendet“, „seit 5 Min.“ … */
  const since = (ms, t) => span('since', elapsed(ms), t);
  /** „läuft in 14 Tagen ab“; null, wenn schon abgelaufen. */
  const expiresIn = (ms, t) => (ms > 0 ? span('expires', remaining(ms), t) : null);

  /** Grund für name in der Sprache des Computers; ohne Angabe null, unbekannter Grund → Text des Handys. */
  function reasonText(p, name, now, t) {
    if (!p) return null;
    const key = Object.hasOwn(REASONS, p.reason) ? REASONS[p.reason] : null;
    if (!key) return p.text || null;
    const via = Object.hasOwn(VIA, p.via) ? t(VIA[p.via]) : '';
    return t(key, { name, via, ago: p.at ? ago(now - p.at, t) : t('ago_now') });
  }

  /** Zweite Zeile: „seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab“. */
  function detailsText(p, now, t) {
    if (!p) return '';
    return [p.since ? since(now - p.since, t) : null, p.handedOn ? t('pending_handed_on') : null, p.expires ? expiresIn(p.expires - now, t) : null]
      .filter(Boolean)
      .join(' · ');
  }

  /** „über WLAN“ bzw. „über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth“; ohne Angabe null. */
  function routeText(r, t) {
    if (!r) return null;
    if (r.via === 'relayed') {
      const relayed = Number(r.stations) > 0 ? t('route_relayed_stations', { count: Number(r.stations) }) : t('route_relayed');
      return Object.hasOwn(ROUTE, r.last) ? t('route_last', { route: relayed, via: t(ROUTE[r.last]) }) : relayed;
    }
    return Object.hasOwn(ROUTE, r.via) ? t(ROUTE[r.via]) : r.text || null;
  }

  /** Symbol zum Zustellweg (Name in ICONS der Oberfläche). */
  function routeIcon(r) {
    return r && Object.hasOwn(ICON, r.via) ? ICON[r.via] : null;
  }

  return Object.freeze({ REASONS, elapsed, remaining, ago, since, expiresIn, reasonText, detailsText, routeText, routeIcon });
});
