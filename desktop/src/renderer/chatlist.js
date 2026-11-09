'use strict';

/*
 * Regeln der Chatliste wie in der App (ui/home/ChatsTab.kt, M3 Expressive) – reine Logik, auch unter Node getestet
 * (test/chatlist.test.js); gezeichnet wird in app.js (renderChatList, chatRowEl).
 *
 *  - Archiv (Stufe 44, phonecompat.js „archive“): Archivierte (archived vom Handy) stehen nicht in der Liste, sondern unter
 *    „Archiviert“ oben – mit der Zahl der Chats darin bzw. der ungelesenen; die Suche findet sie trotzdem. Sie zählen nicht
 *    zu den Ungelesenen am Chats-Symbol der Leiste links und nicht in den Zahlen an den Filtern.
 *  - Filter: Alle, Ungelesen (mit der Zahl ungelesener Chats), Favoriten, Gruppen und je Netz mit Chats ein Chip (mit seiner
 *    Ungelesen-Zahl). Ein gewählter Netz-Chip gilt statt des Filters; ein zweiter Klick nimmt ihn zurück.
 *  - Eigene Listen (Stufe 45, chatlists.js): nach „Gruppen“ ein Chip je Liste; gewählt ist der Filter „list:<ID>“ (gemerkt wie
 *    die übrigen) – er zeigt die Chats, deren lists die ID nennt. Gibt es die Liste nicht (mehr), gilt „Alle“ ([activeFilter]).
 *  - Ab Stufe 54 stehen Ungelesen, Favoriten, Gruppen und die Listen in einer Reihenfolge vom Handy (chatlists.js chipOrder);
 *    eingebaute lassen sich ausblenden – ein ausgeblendeter gewählter Filter gilt als „Alle“ (gemerkt bleibt er).
 *  - Ab Stufe 55 gehören die Netz-Chips dazu (Schlüssel „@net:<Netz>“, [netKey]) und lassen sich ebenso ausblenden – nur der
 *    Chip, die Chats bleiben unter „Alle“. Ein ausgeblendeter gewählter Netz-Chip gilt als „Alle“ ([activeNet], [activeFilter]).
 */
(function (root, factory) {
  const rules = factory();
  if (typeof module === 'object' && module.exports) module.exports = rules;
  else root.MeshChatList = rules;
})(globalThis, () => {
  /** Filter über der Liste (gemerkt im localStorage). */
  const FILTERS = Object.freeze(['all', 'unread', 'favorites', 'groups']);
  /** Filter einer eigenen Liste: „list:“ und ihre ID. */
  const LIST_PREFIX = 'list:';
  /** Schlüssel der eingebauten Filter in der Reihenfolge vom Handy (Stufe 54, devices.ChatFilterOrder): „unread“ → „@unread“. */
  const keyOf = (filter) => (FILTERS.includes(filter) && filter !== 'all' ? `@${filter}` : null);
  /** Umkehrung: „@unread“ → „unread“ (oder null). */
  const builtinOf = (key) => (typeof key === 'string' && key.startsWith('@') && keyOf(key.slice(1)) === key ? key.slice(1) : null);
  /** Schlüssel eines Netz-Chips (Stufe 55, wie auf dem Handy): „whatsapp“ → „@net:whatsapp“. */
  const NET_PREFIX = '@net:';
  const NETWORK = /^[a-z0-9]{1,32}$/;
  const netKey = (net) => NET_PREFIX + net;
  /** Umkehrung: „@net:whatsapp“ → „whatsapp“ (oder null). */
  const netOf = (key) => (typeof key === 'string' && key.startsWith(NET_PREFIX) && NETWORK.test(key.slice(NET_PREFIX.length)) ? key.slice(NET_PREFIX.length) : null);
  /** Ist der Netz-Chip net ausgeblendet (hidden = Schlüssel vom Handy)? */
  const netHidden = (net, hidden) => !!net && Array.isArray(hidden) && hidden.includes(netKey(net));

  /** ID der Liste im Filter (oder null). */
  function listOf(filter) {
    return typeof filter === 'string' && filter.startsWith(LIST_PREFIX) && filter.length > LIST_PREFIX.length ? filter.slice(LIST_PREFIX.length) : null;
  }

  /** Taugt v als gemerkter Filter? */
  function isFilter(v) {
    return FILTERS.includes(v) || !!listOf(v);
  }

  /**
   * Filter, der wirklich gilt: Eine Liste nur, solange es sie gibt (lists = Listen vom Handy; null = noch nicht geladen – dann
   * bleibt sie, die Chats tragen ihre Listen ohnehin), ein eingebauter nur, solange er nicht ausgeblendet ist (hidden =
   * Schlüssel wie „@groups“, Stufe 54), sonst „Alle“. Ist der gewählte Netz-Chip net ausgeblendet (Stufe 55), gilt „Alle“ –
   * nicht der Filter darunter.
   */
  function activeFilter(filter, lists, hidden = [], net = null) {
    if (netHidden(net, hidden)) return 'all';
    const id = listOf(filter);
    if (!id) return FILTERS.includes(filter) && !(Array.isArray(hidden) && hidden.includes(keyOf(filter))) ? filter : 'all';
    if (lists == null) return filter;
    return (Array.isArray(lists) ? lists : []).some((l) => l?.id === id) ? filter : 'all';
  }

  const unreadOf = (c) => Number(c?.unread) > 0;

  /**
   * Was die Liste zeigt: im Archiv (archive) die archivierten Chats; sonst die übrigen, gefiltert – mit Suchtext (query)
   * auch archivierte. matches(c, q) prüft den Suchtext (Name, Vorschau); net = gewählter Netz-Chip (oder null).
   */
  function visible(chats, { query = '', filter = 'all', net = null, archive = false, matches = () => true } = {}) {
    const q = String(query || '')
      .trim()
      .toLowerCase();
    return (Array.isArray(chats) ? chats : []).filter((c) => {
      if (!c) return false;
      if (archive) return !!c.archived && (!q || matches(c, q));
      if (q && !matches(c, q)) return false;
      if (c.archived && !q) return false;
      if (net) return c.network === net;
      const list = listOf(filter);
      if (list) return Array.isArray(c.lists) && c.lists.includes(list);
      if (filter === 'unread') return unreadOf(c);
      if (filter === 'favorites') return !!c.favorite;
      if (filter === 'groups') return !!c.group;
      return true;
    });
  }

  /** Eintrag „Archiviert“: Zahl der archivierten Chats und der ungelesenen darunter (null = keiner archiviert). */
  function archiveSummary(chats) {
    const archived = (Array.isArray(chats) ? chats : []).filter((c) => c?.archived);
    if (!archived.length) return null;
    return { total: archived.length, unread: archived.filter(unreadOf).length };
  }

  /** Zahl rechts am Eintrag „Archiviert“: die ungelesenen (in der Akzentfarbe), sonst alle. */
  function archiveCount(summary) {
    if (!summary) return null;
    return summary.unread > 0 ? { count: summary.unread, unread: true } : { count: summary.total, unread: false };
  }

  /** Chats mit Ungelesenem für den Chip „Ungelesen“ – ohne archivierte (die stehen nicht in der Liste). */
  function unreadCount(chats) {
    return (Array.isArray(chats) ? chats : []).filter((c) => c && !c.archived && unreadOf(c)).length;
  }

  /** Zähler am Chats-Symbol der Leiste links wie am Reiter „Chats“ der App: ohne stumme und archivierte. */
  function railUnread(chats) {
    return (Array.isArray(chats) ? chats : []).filter((c) => c && !c.muted && !c.archived && unreadOf(c)).length;
  }

  /**
   * Chips der Netze, in denen es Chats gibt (Reihenfolge wie in der Liste): {network, label, unread} – unread = ungelesene,
   * nicht archivierte Chats in diesem Netz.
   */
  function networks(chats) {
    const out = new Map();
    for (const c of Array.isArray(chats) ? chats : []) {
      if (!c?.network) continue;
      const n = out.get(c.network) || { network: c.network, label: c.netLabel || c.network, unread: 0 };
      if (!c.archived && unreadOf(c)) n.unread++;
      out.set(c.network, n);
    }
    return [...out.values()];
  }

  /**
   * Gemerkter Netz-Filter gilt nur, solange das Netz Chats hat (sonst wieder der Filter darunter) und sein Chip nicht
   * ausgeblendet ist (hidden = Schlüssel vom Handy, Stufe 55 – dann „Alle“, [activeFilter]); gemerkt bleibt er.
   */
  function activeNet(chats, net, hidden = []) {
    return net && !netHidden(net, hidden) && networks(chats).some((n) => n.network === net) ? net : null;
  }

  return Object.freeze({
    FILTERS,
    LIST_PREFIX,
    NET_PREFIX,
    keyOf,
    builtinOf,
    netKey,
    netOf,
    listOf,
    isFilter,
    activeFilter,
    visible,
    archiveSummary,
    archiveCount,
    unreadCount,
    railUnread,
    networks,
    activeNet,
  });
});
