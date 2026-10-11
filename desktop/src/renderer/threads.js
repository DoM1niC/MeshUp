'use strict';

/*
 * Threads wie bei Element (Matrix m.thread) – die Regeln ohne Oberfläche (die steht in threadview.js). Vertrag mit dem Handy
 * ab Stufe 36 (phonecompat.js):
 *
 *   - Ein Thread hängt an einer Wurzel, einer gewöhnlichen Nachricht der Haupt-Timeline. Jede Antwort trägt thread = ID der
 *     Wurzel – immer die Wurzel, nie eine Zwischennachricht: Keine verschachtelten Threads.
 *   - replyTo einer Antwort ist entweder eine echte Antwort im Thread (Zitat) oder mit replyFallback: true nur der Rückfall
 *     für Geräte ohne Threads (Matrix is_falling_back) – dann zeigt der Computer kein Zitat.
 *   - Wurzeln mit Antworten tragen threadInfo {count, lastAt, lastSender, lastSenderKey, lastText, lastKind, unread, mine};
 *     „threads“ liefert dieselben Felder je Thread samt root und rootMessage.
 *   - Ungelesenes: Thread-Antworten zählen zum Ungelesen-Zähler des Chats (chat.unread). Den Chat ansehen markiert nur die
 *     Haupt-Timeline gelesen, einen Thread ansehen nur ihn.
 *
 * Läuft in der Oberfläche (window.MeshThreads) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshThreads = api;
})(globalThis, () => {
  const count = (n) => Math.max(0, Math.floor(Number(n) || 0));
  const id = (x) => (typeof x === 'string' && x ? x : null);

  /** Wurzel des Threads, in den eine Antwort auf m gehört: steht m schon in einem Thread, dessen Wurzel. */
  function rootOf(m) {
    return id(m?.thread) || id(m?.id);
  }

  /** threadInfo einer Wurzel mit Antworten, sonst null. */
  function info(m) {
    const i = m?.threadInfo;
    return i && typeof i === 'object' && count(i.count) > 0 ? i : null;
  }

  /** Steht m in einem Thread (ist eine Antwort darin)? */
  function inThread(m) {
    return !!id(m?.thread);
  }

  /** Zeigt die Blase ein Zitat? Nicht, wenn replyTo nur der Rückfall für Geräte ohne Threads ist. */
  function showsQuote(m) {
    return !!m?.reply && m.replyFallback !== true;
  }

  /**
   * Kann man zu m einen Thread anfangen bzw. öffnen? supported = das Handy kann Threads (Stufe 36), allowed = neue Threads
   * im Chat erlaubt (MeshNetCaps.thread); inThreadView = die Nachricht steht gerade in der Thread-Ansicht (dort gibt es
   * keinen Thread im Thread). Nicht an Systemhinweisen, Anrufen, eben gesendeten (noch ohne ID vom Handy) und Antworten auf
   * einen Status. Gibt es den Thread schon (Antworten, m steht darin), lässt er sich auch ohne die Fähigkeit öffnen – die
   * Daten gewinnen.
   */
  function canThread(m, { supported = false, allowed = false, inThreadView = false, callKind = 4 } = {}) {
    if (!supported || !m || inThreadView || m.system || m.kind === callKind || !id(m.id) || m.id.startsWith('pending-')) return false;
    if (inThread(m) || info(m)) return true;
    return !!allowed && !m.deleted && !m.story;
  }

  /** Was der Eintrag tut: „open“ (es gibt den Thread schon) bzw. „reply“ (Im Thread antworten). */
  function action(m) {
    return inThread(m) || info(m) ? 'open' : 'reply';
  }

  /** Eintrag der Liste „threads“ in einheitlicher Form (fehlende Zahlen 0, mine als Wahrheitswert). */
  function entry(x) {
    if (!x || !id(x.root)) return null;
    return {
      root: x.root,
      rootMessage: x.rootMessage && typeof x.rootMessage === 'object' ? x.rootMessage : null,
      count: count(x.count),
      lastAt: Number(x.lastAt) || 0,
      lastSender: typeof x.lastSender === 'string' ? x.lastSender : '',
      lastSenderKey: typeof x.lastSenderKey === 'string' ? x.lastSenderKey : '',
      lastText: typeof x.lastText === 'string' ? x.lastText : '',
      lastKind: Number(x.lastKind) || 0,
      unread: count(x.unread),
      mine: !!x.mine,
    };
  }

  /** Threads für die Liste: filter „mine“ = nur meine (geschrieben oder Autor der Wurzel), neueste Aktivität zuerst. */
  function list(threads, filter = 'all') {
    const all = (Array.isArray(threads) ? threads : []).map(entry).filter(Boolean);
    return (filter === 'mine' ? all.filter((x) => x.mine) : all).sort((a, b) => b.lastAt - a.lastAt);
  }

  /** Ungelesene Antworten in allen Threads. */
  function unread(threads) {
    return (Array.isArray(threads) ? threads : []).reduce((n, x) => n + count(x?.unread), 0);
  }

  /**
   * Ungelesenes der Haupt-Timeline: chat.unread zählt die Thread-Antworten mit. null = unbekannt (Liste der Threads noch nicht
   * da) – dann lieber nichts als gelesen melden, sonst gingen ungelesene Threads mit.
   */
  function mainUnread(chatUnread, threads) {
    if (!Array.isArray(threads)) return null;
    return Math.max(0, count(chatUnread) - unread(threads));
  }

  /** Was sich an den Wurzeln (threadInfo) einer Liste ändern kann – ändert es sich, ist die Liste der Threads alt. */
  function signature(msgs) {
    return JSON.stringify(
      (Array.isArray(msgs) ? msgs : [])
        .filter((m) => info(m))
        .map((m) => [m.id, count(m.threadInfo.count), count(m.threadInfo.unread), Number(m.threadInfo.lastAt) || 0]),
    );
  }

  /**
   * Wo eine Nachricht suchen, die nicht in der Haupt-Timeline steht (Sprung ohne thread, etwa ein Suchtreffer eines älteren
   * Handys): Threads, die nach time noch Antworten bekamen (bzw. alle, wenn time fehlt), neueste Aktivität zuerst, höchstens max.
   */
  function candidates(threads, time = 0, max = 10) {
    const t = Number(time) || 0;
    return list(threads)
      .filter((x) => x.count > 0 && (!t || x.lastAt >= t))
      .slice(0, max);
  }

  /** Ältere Antworten (threadMore) vor die geladenen setzen – ohne doppelte, chronologisch. */
  function prependOlder(current, older) {
    const have = new Set((current || []).map((m) => m.id));
    return [...(older || []).filter((m) => m && !have.has(m.id)), ...(current || [])];
  }

  /**
   * Thread der letzten Nachricht eines Chats (Benachrichtigung, Klick öffnet ihn): lastThread an der Zeile der Chatliste
   * (bzw. thread); null, wenn sie in der Haupt-Timeline steht.
   */
  function lastThread(chat) {
    return id(chat?.lastThread) || id(chat?.thread);
  }

  /** Ziel aus einer Benachrichtigung: Chat-ID bzw. {chat, thread}. null, wenn nichts Brauchbares. */
  function openTarget(v) {
    if (typeof v === 'string' && v) return { chat: v, thread: null };
    if (v && typeof v === 'object' && id(v.chat)) return { chat: v.chat, thread: id(v.thread) };
    return null;
  }

  /** Entwurf je Ansicht: der Chat selbst bzw. ein Thread darin. */
  function draftKey(chat, root = null) {
    return root ? `${chat}#thread:${root}` : chat;
  }

  /** Gehört der Entwurf zum Chat (der Chat selbst oder einer seiner Threads)? */
  function draftOfChat(key, chat) {
    return key === chat || (typeof key === 'string' && key.startsWith(`${chat}#thread:`));
  }

  return Object.freeze({ rootOf, info, inThread, showsQuote, canThread, action, entry, list, unread, mainUnread, signature, candidates, prependOlder, lastThread, openTarget, draftKey, draftOfChat });
});
