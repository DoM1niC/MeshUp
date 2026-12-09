'use strict';

/*
 * Nachrichteninfo am Computer: warum eine Nachricht noch nicht zugestellt ist („pending“) und wie sie ankam
 * („route“). Beides schickt das Handy in der Antwort auf „info“ (DesktopApi.messageInfo, delivery.PendingReasons und
 * delivery.DeliveryRoute in der App); ältere Handys schicken es nicht – dann bleibt es beim bisherigen Text. Den Text
 * baut der Computer in seiner Sprache aus dem Grund; einen unbekannten Grund (neueres Handy) zeigt er so, wie das
 * Handy ihn mitschickt.
 *
 * In Netz-Chats (über eine Bridge) schickt das Handy stattdessen „net“: nur, was das Netz gemeldet hat, und Hinweise,
 * was es nicht meldet (networks.NetReceipts in der App).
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

  // ---------------------------------------------------------------- Netz-Chats (über eine Bridge)

  /**
   * Hinweise der Nachrichteninfo in Netz-Chats (networks.NetReceipts.Hint.key in der App): was das Netz nicht (oder noch
   * nicht) meldet; {name} = Name des Netzes. „oldPhone“ kennt nur der Computer (älteres Handy ohne „net“).
   */
  const NET_HINTS = Object.freeze({
    nothingYet: 'info_net_nothing_yet',
    nobodyRead: 'info_net_nobody_read',
    noGroupDelivery: 'info_net_no_group_delivery',
    noPlayed: 'info_net_no_played',
    readReceiptsOff: 'info_net_read_receipts_off',
    oldPhone: 'info_net_old_phone',
  });

  /** Text eines Hinweises in der Sprache des Computers; einen unbekannten (neueres Handy) so, wie das Handy ihn schickt. */
  function netHintText(hint, label, t) {
    return hint && Object.hasOwn(NET_HINTS, hint.key) ? t(NET_HINTS[hint.key], { name: label }) : hint?.text || '';
  }

  /**
   * Einzelchat im Netz: die Zeilen der Info wie in der App – „Abgespielt“ nur, wenn gemeldet; „Gelesen“ und „Zugestellt“,
   * sobald davon etwas bekannt ist (laut Häkchen ohne Zeitpunkt: „Zeitpunkt nicht bekannt“); immer „Gesendet“. time
   * formatiert einen Zeitpunkt (ohne: „–“).
   */
  function netDirectRows(net, time, t) {
    const rows = [];
    if (net.played) rows.push({ kind: 'played', label: t('info_played'), value: time(net.played) });
    if (net.read || net.readUnknown || net.delivered || net.deliveredUnknown) {
      rows.push({ kind: 'read', label: t('info_read'), value: net.readUnknown ? t('info_time_unknown') : time(net.read) });
      rows.push({ kind: 'delivered', label: t('info_delivered'), value: net.deliveredUnknown ? t('info_time_unknown') : time(net.delivered) });
    }
    rows.push({ kind: 'sent', label: t('info_sent'), value: time(net.sent) });
    return rows;
  }

  /** Älteres Handy ohne „net“: Stand laut Häkchen, „Gesendet“ mit der Zeit der Nachricht und der Hinweis aufs Update. */
  function netLegacy(m, chat) {
    const state = m.status === 0 ? 'sending' : m.status === 4 ? 'failed' : 'sent';
    return { network: chat?.network || null, label: chat?.netLabel || chat?.network || '', state, error: null, sent: state === 'sent' ? m.time : null, hints: [{ key: 'oldPhone' }] };
  }

  /** So lange gilt eine eigene Nachricht im Fenster als „gleich vom Handy übernommen“ (wie die Übernahme der Zeile). */
  const PENDING_WINDOW = 5 * MINUTE;
  /** Um so viel darf die Uhr des Handys hinter der des Computers liegen. */
  const CLOCK_SLACK = MINUTE;

  /**
   * Eben am Computer geschriebene Nachrichten (id „pending-…“), die eine neue Liste vom Handy noch nicht enthält: Das
   * Handy schickt die neueste Seite eines Chats bei jeder Änderung (Lesebestätigung, andere Nachricht, Häkchen) – oft
   * bevor es die neue Nachricht gespeichert hat. Ohne das verschwand sie bei langsamer Verbindung kurz und kam mit der
   * nächsten Liste wieder. Übernommen ist sie, sobald die Liste eine eigene Nachricht mit demselben Text hat, die nicht
   * älter ist als sie (eine Minute Spielraum für die Uhr des Handys) – jede eigene nur für eine wartende, damit ein
   * zweimal geschriebenes „ok“ nicht an der älteren hängt. Sonst bleibt sie stehen, bis das Zeitfenster um ist.
   */
  function stillPending(current, incoming, now = Date.now()) {
    const used = new Set();
    const out = [];
    for (const p of current || []) {
      if (!String(p.id).startsWith('pending-')) continue;
      if (now - (p.time || 0) > PENDING_WINDOW) continue;
      const taken = (incoming || []).find((m) => !used.has(m.id) && m.outgoing && m.text === p.text && (m.time || 0) > (p.time || 0) - CLOCK_SLACK && (m.time || 0) - (p.time || 0) < PENDING_WINDOW);
      if (taken) used.add(taken.id);
      else out.push(p);
    }
    return out;
  }

  // ---------------------------------------------------------------- Nicht Gesendetes behalten

  /** Höchstens so viele liegen gebliebene Sprachnachrichten je Chat (jede hält ihre Bytes im Speicher). */
  const FAILED_KEEP = 5;

  /** Liegen gebliebenes (Sprachnachricht, die nicht hinausging) hinten an die Liste des Chats; die ältesten fallen über FAILED_KEEP hinaus weg. */
  function keepFailed(list, item, max = FAILED_KEEP) {
    return [...(Array.isArray(list) ? list : []), item].slice(-max);
  }

  /** Das älteste Liegengebliebene und der Rest: {first, rest} – first null, wenn nichts da ist. */
  function takeFailed(list) {
    const all = Array.isArray(list) ? list : [];
    return { first: all[0] ?? null, rest: all.slice(1) };
  }

  /**
   * Bearbeitung, die nicht gespeichert wurde, wieder ins Bearbeiten-Feld holen? Nichts überschreiben, nichts verlieren:
   *   'resume' – jetzt (die Nachricht ist da und bearbeitbar, das Feld frei: weder eine andere Bearbeitung noch Aufnahme; steht
   *              dort ein Entwurf, nur beim Betreten der Ansicht (enter) – er bleibt gemerkt und kommt nach dem Bearbeiten wieder,
   *              wie bei jedem Bearbeiten; mitten im Tippen nicht),
   *   'wait'   – später (Feld belegt, Verlauf lädt noch, Nachricht weiter oben noch nicht geladen, kein Feld),
   *   'draft'  – die Nachricht gibt es nicht mehr bzw. sie lässt sich nicht mehr bearbeiten: der Text in den Entwurf des Chats.
   */
  function editRetry({ message, loading = false, hasMore = false, editing = false, recording = false, field = false, fieldText = '', enter = false }) {
    if (message ? message.deleted || !message.canEdit : !loading && !hasMore) return 'draft';
    if (!message || editing || recording || !field) return 'wait';
    return enter || !String(fieldText).trim() ? 'resume' : 'wait';
  }

  return Object.freeze({ FAILED_KEEP, keepFailed, takeFailed, editRetry, REASONS, NET_HINTS, PENDING_WINDOW, elapsed, remaining, ago, since, expiresIn, reasonText, detailsText, routeText, routeIcon, netHintText, netDirectRows, netLegacy, stillPending });
});
