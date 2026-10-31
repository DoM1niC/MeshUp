'use strict';
/* global S, api, h, t, icon, toast, errorText, dialog, canUse, lockTitle, patchChat, renderComposer, reloadInfo, renderContactRows, MeshNetBlock */

/*
 * Kontakte im Netz blockieren und Nutzer im Netz suchen (Funktionsstufe 42 des Handys, Bridge-Link 1.21 block.v1 und search.v1;
 * DesktopNetBlock.kt) – wie in der App (networks.NetBlock, networks.NetSearch):
 *
 *  - Netz-Einzelchats tragen netBlocked (blockiert) und in netCaps block (Blockieren anbieten), blockSpam („Auch melden“) und
 *    noUnblock (Freigeben nicht anbieten). Menü der Chatliste (chatmenu.js), ⋮ im Chat und die Netz-Info (panels.js) bieten
 *    „Blockieren“ bzw. „Nicht mehr blockieren“ mit Rückfrage an; blockiert steht statt der Eingabe „Du hast … blockiert.
 *    Zum Freigeben klicken.“ (app.js renderComposer). Anfrage „netBlock“ {chat, block, reportSpam?} → {blocked} bzw. {pending}.
 *  - „Neuer Chat“ (panels.js): In Netzen mit Suche stehen ab MIN_QUERY Zeichen (entprellt DEBOUNCE_MS) unter den Kontakten
 *    des Netzes die Treffer der Bridge als „Weitere Treffer in …“ – ohne Ziele, die schon darüber stehen. Anfrage „netSearch“
 *    {query} → {query, networks: [{network, label, targets, loading?, error?}]}; Ziele wie bei „forwardTargets“, gestartet wie
 *    diese über „startTarget“. Mit leerer Suche erfährt der Computer, in welchen Netzen sich suchen lässt.
 *
 * Ältere Handys: nichts davon (phonecompat.js, Funktionen netBlock und netSearch). Die Regeln sind reine Logik
 * (window.MeshNetBlock, unter Node getestet: test/netblock.test.js), die Oberfläche steht darunter.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNetBlock = api;
})(globalThis, () => {
  /** Ab so vielen Zeichen fragt der Computer die Bridge; so lange nach dem letzten Tastendruck (ms). */
  const MIN_QUERY = 2;
  const DEBOUNCE_MS = 400;
  /** Antwortet die Bridge noch (loading), so bald noch einmal fragen (ms). */
  const RETRY_MS = 1500;

  const NONE = Object.freeze({ block: false, unblock: false, spam: false, blocked: false, notice: false });

  /**
   * Was der Netz-Chat c anbietet: block (Blockieren), unblock (Freigeben), spam („Auch melden“), blocked (gerade blockiert),
   * notice (statt der Eingabe der Hinweis). Nur Netz-Einzelchats; ohne netCaps.block nichts – blockiert bleibt der Hinweis.
   */
  function options(c) {
    if (!c || !c.network || c.group || c.broadcast) return NONE;
    const caps = c.netCaps && typeof c.netCaps === 'object' ? c.netCaps : {};
    const blocked = c.netBlocked === true;
    if (caps.block !== true) return { ...NONE, blocked, notice: blocked };
    return { block: true, unblock: caps.noUnblock !== true, spam: caps.blockSpam === true, blocked, notice: blocked };
  }

  /** Eintrag im Menü bzw. in der Info: blockiert „Nicht mehr blockieren“ (sofern möglich), sonst „Blockieren“. */
  function action(o) {
    return o.blocked ? o.unblock : o.block;
  }

  /** Kennung des Stands – ändert er sich, zeichnen Eingabe und Info neu. */
  function signature(c) {
    const o = options(c);
    return o === NONE ? '' : [o.block, o.unblock, o.spam, o.blocked].map((x) => (x ? '1' : '0')).join('');
  }

  /** Suche, wie sie ans Handy geht; null = zu kurz (nicht fragen). */
  function query(text) {
    const q = String(text ?? '').trim();
    return q.length >= MIN_QUERY ? q : null;
  }

  /** Treffer ohne die Ziele, die schon in der Liste stehen (gleiche ID: Chat bzw. Kontakt). */
  function withoutKnown(targets, known) {
    const ids = new Set((known || []).map((x) => x.id));
    return (targets || []).filter((x) => x && !ids.has(x.id));
  }

  /** Antwort auf „netSearch“ → Name des Netzes → {targets, loading, error}; dazu labels = Netze mit Suche. */
  function results(r) {
    const byLabel = new Map();
    for (const n of Array.isArray(r?.networks) ? r.networks : []) {
      const label = n?.label || n?.network;
      if (!label) continue;
      byLabel.set(label, { network: n.network, targets: Array.isArray(n.targets) ? n.targets : [], loading: !!n.loading, error: typeof n.error === 'string' && n.error ? n.error : null });
    }
    return { labels: [...byLabel.keys()], byLabel, loading: [...byLabel.values()].some((x) => x.loading) };
  }

  return Object.freeze({ MIN_QUERY, DEBOUNCE_MS, RETRY_MS, NONE, options, action, signature, query, withoutKnown, results });
});

// ------------------------------------------------------------------ Oberfläche (nur im Fenster)

/** Chats, in denen Blockieren bzw. Freigeben gerade läuft (die Bridge hat bis 60 s). */
const NB = { busy: new Set() };

/**
 * Blockieren bzw. nicht mehr blockieren – mit Rückfrage wie bei MeshUp-Kontakten (blockDialog, panels.js); in Netzen mit
 * blockSpam dazu „Auch melden“. onDone(blocked) nach Erfolg.
 */
function netBlockDialog(c, onDone = null) {
  const o = MeshNetBlock.options(c);
  if (!MeshNetBlock.action(o) || NB.busy.has(c.id)) return;
  if (!canUse('netBlock')) {
    toast(lockTitle('netBlock', t('block')));
    return;
  }
  const label = c.netLabel || c.network;
  let report = null;
  const extra =
    !o.blocked && o.spam
      ? h(
          'label',
          { class: 'radio-row net-block-report' },
          (report = h('input', { type: 'checkbox' })),
          h('span', { class: 'net-block-report-text' }, h('span', {}, t('net_block_report')), h('small', {}, t('net_block_report_hint', { name: label }))),
        )
      : null;
  dialog({
    title: o.blocked ? t('unblock_title', { name: c.title }) : t('block_title', { name: c.title }),
    text: o.blocked ? t('unblock_text') : t('net_block_text', { name: label }),
    confirm: o.blocked ? t('unblock') : t('block'),
    danger: !o.blocked,
    extra,
    onConfirm: () => runNetBlock(c, !o.blocked, !!report?.checked, onDone),
  });
}

async function runNetBlock(c, block, reportSpam, onDone) {
  NB.busy.add(c.id);
  if (S.open === c.id) renderComposer();
  try {
    const r = await api.rpc('netBlock', { chat: c.id, block, ...(reportSpam ? { reportSpam: true } : {}) });
    // Läuft noch auf dem Handy (die Bridge braucht länger): Der Stand kommt mit der Chatliste.
    if (r?.pending) toast(t('net_block_pending'));
    else {
      patchChat(c.id, { netBlocked: !!r?.blocked });
      onDone?.(!!r?.blocked);
    }
  } catch (e) {
    toast(t(block ? 'net_block_failed' : 'net_unblock_failed', { name: c.title, reason: errorText(e) }));
  } finally {
    NB.busy.delete(c.id);
    if (S.open === c.id) {
      renderComposer();
      if (S.panel === 'info') reloadInfo(c.id);
    }
  }
}

/** Statt der Eingabe: „Du hast … blockiert. Zum Freigeben klicken.“ (ohne Freigeben, wenn das Netz es nicht zulässt). */
function netBlockedBar(c) {
  const o = MeshNetBlock.options(c);
  const busy = NB.busy.has(c.id);
  const can = o.unblock && !busy && canUse('netBlock');
  const text = busy ? t('net_unblocking', { name: c.title }) : o.unblock ? t('net_blocked_notice', { name: c.title }) : t('net_blocked_fixed', { name: c.title, net: c.netLabel || c.network });
  return h(
    'button',
    { class: `net-blocked-bar${can ? '' : ' static'}`, type: 'button', disabled: !can, onclick: () => can && netBlockDialog(c) },
    text,
  );
}

/** Zeile „Blockieren“ bzw. „Nicht mehr blockieren“ in der Netz-Info (panels.js); null, wenn es nichts anzubieten gibt. */
function netBlockInfoAction(c, onDone = null) {
  const o = MeshNetBlock.options(c);
  if (!MeshNetBlock.action(o) || !canUse('netBlock')) return null;
  return h(
    'button',
    { class: 'info-action danger', disabled: NB.busy.has(c.id), onclick: () => netBlockDialog(c, onDone) },
    icon('block'),
    h('span', {}, o.blocked ? t('net_unblock_name', { name: c.title }) : t('net_block_name', { name: c.title })),
  );
}

// ------------------------------------------------------------------ Suche im Netz („Neuer Chat“, panels.js)

/** Stand der Suche: Netze mit Suche (labels), Treffer je Netz (byLabel) zur Suche query. */
const NS = { asked: 0, timer: 0, retry: 0, labels: [], query: null, byLabel: new Map() };

/** Netze mit Suche erfragen (leere Suche) bzw. suchen – entprellt; danach zeichnet „Neuer Chat“ neu. */
function scheduleNetSearch(immediate = false) {
  clearTimeout(NS.timer);
  if (!canUse('netSearch')) return;
  NS.timer = setTimeout(loadNetSearch, immediate ? 0 : MeshNetBlock.DEBOUNCE_MS);
}

async function loadNetSearch() {
  clearTimeout(NS.retry);
  if (S.sideMode !== 'contacts') return;
  const q = MeshNetBlock.query(S.contactQuery);
  const mine = ++NS.asked;
  // Schon eine Antwort zu dieser Suche, die noch lädt: stehen lassen, bis die neue kommt.
  if (q !== NS.query) NS.byLabel = new Map();
  NS.query = q;
  try {
    const r = MeshNetBlock.results(await api.rpc('netSearch', { query: q ?? '' }));
    if (mine !== NS.asked || S.sideMode !== 'contacts') return;
    for (const label of r.labels) if (!NS.labels.includes(label)) NS.labels.push(label);
    NS.byLabel = q ? r.byLabel : new Map();
    if (q && r.loading) NS.retry = setTimeout(loadNetSearch, MeshNetBlock.RETRY_MS);
  } catch (e) {
    if (mine !== NS.asked) return;
    NS.byLabel = new Map(NS.labels.map((label) => [label, { targets: [], loading: false, error: errorText(e) }]));
  }
  // Netze mit Suche gehören in die Leiste – auch ohne Kontakte (Discord, LinkedIn).
  for (const label of NS.labels) if (!S.netNetworks.includes(label)) S.netNetworks.push(label);
  if (S.sideMode === 'contacts') renderContactRows();
}

/** Beim Öffnen von „Neuer Chat“: alter Stand weg. */
function resetNetSearch() {
  clearTimeout(NS.timer);
  clearTimeout(NS.retry);
  NS.asked++;
  NS.labels = [];
  NS.query = null;
  NS.byLabel = new Map();
}

/** Lässt sich im Netz label suchen? */
function netSearchable(label) {
  return canUse('netSearch') && NS.labels.includes(label);
}

/**
 * „Weitere Treffer in …“ für das Netz label unter den Zielen known (schon gezeigt); rowOf zeichnet ein Ziel. Ohne Suche
 * bzw. ohne Suche in diesem Netz: nichts.
 */
function netSearchRows(label, known, rowOf) {
  if (!netSearchable(label) || !(S.contactQuery || '').trim()) return [];
  const rows = [h('div', { class: 'list-label' }, t('net_search_more', { name: label }))];
  if (!NS.query) return [...rows, h('div', { class: 'empty-list small' }, t('net_search_short', { name: label }))];
  const res = NS.byLabel.get(label);
  const targets = MeshNetBlock.withoutKnown(res?.targets, known);
  if (targets.length) return [...rows, ...targets.map(rowOf)];
  if (!res || res.loading) return [...rows, h('div', { class: 'pick-loading' }, h('div', { class: 'spinner small' }), h('span', {}, t('net_search_loading', { name: label })))];
  return [...rows, h('div', { class: 'empty-list small' }, res.error || t('net_search_none', { name: label }))];
}
