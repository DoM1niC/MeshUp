'use strict';
/* global S, api, h, t, icon, avatar, toast, errorText, dialog, canUse, lockTitle, renderSidebar, renderConversation, openChat,
   chatTime, tickIcon, previewNodes, KIND, sectionHead, subHead, setToggle, placeNear, closeFloating, toggledShut, menuButton,
   pickContacts, overlayRoot, reloadInfo, infoGroup, infoLine, MeshCommunities, MeshMemberSearch, openPanel, refreshRail, setChildren,
   MeshTextFold, highlight, jumpTo, groupCallsOff */

/*
 * Communitys am Computer (Funktionsstufe 46 des Handys, DesktopCommunities.kt) – wie der Reiter „Communitys“ der App
 * (networks.NetCommunity, community.v1), zuerst die WhatsApp-Communities über die Bridge; MeshUp-eigene kommen später dazu.
 *
 *  - Ab Stufe 46 trägt „chats“ auch die Communitys selbst (netKind „space“) – app.js trennt sie beim Empfang ab (split): Sie
 *    stehen in S.spaces, die Chatliste sieht sie nie. Ihre Gruppen stehen normal in der Chatliste (parent = die Community),
 *    die Ankündigungsgruppe trägt defaultSub.
 *  - Leiste „Communitys“ (nav.js): je Community eine Gruppe – Kopf (Bild als abgerundetes Quadrat, Name, „Community · N
 *    Gruppen“), „Ankündigungen“, bis zu drei beigetretene Gruppen, „Alle ansehen“; ein Klick öffnet den Chat rechts. Die
 *    Seite einer Community (Unterseite der Leiste) zeigt Beschreibung und alle Gruppen (beigetretene und laut Bridge weitere –
 *    „Beitreten“ nur, wo das Netz es kann, bei WhatsApp „am Handy beitreten“); Admins der Community fügen Gruppen hinzu (neu
 *    bzw. vorhanden), nehmen sie heraus und bearbeiten Bild, Name und Beschreibung. „Neue Community“ oben bzw. im Menü ⋮.
 *  - In Gruppen, in denen nur Admins senden (announce, jede Ankündigungsgruppe), steht für alle anderen statt der Eingabe
 *    „Nur Admins können Nachrichten senden“ (app.js renderComposer). Admins schalten das in der Gruppeninfo (panels.js) um;
 *    dort auch „Nur Admins dürfen die Gruppeninfo ändern“ und am Mitglied „Zum Admin machen“/„Als Admin entfernen“.
 *
 * Anfrage „community“ {action, …} (DesktopCommunities.kt). Ältere Handys: Leiste gesperrt (phonecompat.js „communities“).
 * Die Regeln sind reine Logik (window.MeshCommunities, unter Node getestet: test/communities.test.js), die Oberfläche steht
 * darunter.
 *
 * Stufe 47 – MeshUp-Communitys ohne Bridge (docs/communities-meshup.md): Sie kommen mit „chats“ als community: true, ihre
 * Gruppen tragen parent, announce, defaultSub und selfAdmin wie Netz-Gruppen. Dieselben Bausteine; dazu „Zur Community
 * einladen“ (Link kopieren) und „Community verlassen“. Netz-Communitys bieten nur an, was netCaps.communityCmds nennt (fehlt
 * die Liste: alles außer community_join). Ältere Handys: MeshUp gesperrt (phonecompat.js „meshCommunities“).
 *
 * Stufe 50 – Mitglieder sehen und einladen (docs/communities.md „Mitglieder sehen und einladen“, Bridge-Link 1.26; MeshUp: die
 * Mitglieder der Ankündigungsgruppe): Auf der Seite einer Community „Mitglieder einladen“ (Kontakte hinzufügen, Einladungslink –
 * nur, was das Handy mit canInvite bzw. canInviteLink erlaubt) und „N Mitglieder“ mit den ersten fünf (ich, Admins, Moderatoren
 * – Kennzeichen „Admin“ bzw. „Moderator“) und „Alle ansehen“ (Dialog mit Suche). Ein Klick auf ein Mitglied: „Nachricht an …“
 * bzw. „Info anzeigen“ (öffnet den Einzelchat, „memberChat“). Ältere Handys: keine Mitglieder (phonecompat.js „communityMembers“).
 *
 * Stufe 51 – Einladungen zu Communitys als Anfrage (docs/communities-meshup.md „Einladungen“, DesktopCommunityInvites.kt): Das
 * Handy schickt sie mit dem Ereignis „communityInvites“ (MeshUp und Matrix-Spaces über die Bridge); oben in der Übersicht je
 * Einladung eine Karte „Einladung zu {Community}“ mit „Ablehnen“ und „Annehmen“ („community“ inviteAnswer), angenommen
 * „Beitritt angefragt“; der Zähler offener Einladungen steht am Symbol der Leiste. „Kontakte einladen“ einer MeshUp-Community
 * schickt Einladungen; Eingeladene stehen mit „Eingeladen“ bzw. „Abgelehnt“ in den Mitgliedern, ein Klick zieht die Einladung
 * zurück bzw. blendet „Abgelehnt“ aus („community“ inviteRevoke). Ältere Handys: nichts davon (phonecompat.js „communityInvites“).
 */
(function (root, factory) {
  // Falten der Suche (textfold.js) – unter Node per require, im Fenster global (lädt vorher, index.html).
  const api = factory(typeof module === 'object' && module.exports ? () => require('./textfold') : () => root.MeshTextFold);
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCommunities = api;
})(globalThis, (fold) => {
  const SPACE = 'space';
  /** In der Übersicht je Community höchstens so viele Gruppen unter den Ankündigungen (wie WhatsApp Web). */
  const PREVIEW = 3;
  /** Längster Name einer MeshUp-Community (MeshCommunities.MAX_NAME). */
  const MESH_MAX_NAME = 64;

  const list = (x) => (Array.isArray(x) ? x : []);
  /** Befehle, die ein Netz ohne caps.communityCmds nicht kann (sonst gilt dann alles). */
  const OPT_IN = Object.freeze(['community_join', 'remove', 'moderator', 'unmoderator']);

  /** Ist der Chat eine Community (netKind „space“ eines Netzes bzw. ab Stufe 47 eine MeshUp-Community)? */
  function isSpace(c) {
    return !!c && ((!!c.network && c.netKind === SPACE) || isMesh(c));
  }

  /** MeshUp-Community ohne Bridge (Stufe 47)? */
  function isMesh(c) {
    return !!c && c.community === true && !c.network;
  }

  /**
   * Kann ich den Befehl cmd (Name wie in caps.communityCmds: community_link, group_info …) an der Community bzw. Gruppe c
   * anbieten? MeshUp immer; Netze mit community.v1 der Bridge und laut netCaps.communityCmds (fehlt: alles außer community_join).
   */
  function can(c, cmd) {
    if (!c) return false;
    if (isMesh(c) || (!c.network && c.group)) return true;
    if (c.netCaps?.community !== true) return false;
    const cmds = c.netCaps?.communityCmds;
    // Ohne Liste alles außer community_join, (seit Bridge-Link 1.29) remove und (seit 1.30) moderator/unmoderator – das nennen
    // nur Netze, die es können (Matrix).
    return Array.isArray(cmds) ? cmds.includes(cmd) : !OPT_IN.includes(cmd);
  }

  /** Chatliste vom Handy → {chats ohne Communitys, spaces}. */
  function split(chats) {
    const spaces = [];
    const rest = [];
    for (const c of list(chats)) (isSpace(c) ? spaces : rest).push(c);
    return { chats: rest, spaces };
  }

  /** Für Teil-Updates (partial.js): die ganze Liste, wie das Handy sie kennt. */
  function withSpaces(chats, spaces) {
    return [...list(chats), ...list(spaces)];
  }

  /** Ankündigungsgruppe ihrer Community (defaultSub vom Handy). */
  function isAnnouncement(c) {
    return !!c && c.defaultSub === true;
  }

  /**
   * Statt der Eingabe „Nur Admins können Nachrichten senden“: Gruppe mit announce bzw. Ankündigungen, ich kein Admin – Netz-Gruppen
   * und (ab Stufe 47, dann mit announce und selfAdmin) MeshUp-Gruppen.
   */
  function sendLocked(c) {
    return !!c && !!c.group && c.netKind !== SPACE && c.community !== true && (c.announce === true || c.defaultSub === true) && c.selfAdmin !== true;
  }

  /** Arten des Hinweises statt der Eingabe (Stufe 49, writeNotice an „chats“ – DesktopWriteAccess.kt). */
  const WRITE_NOTICES = new Set(['admins', 'moderators', 'level', 'denied']);

  /**
   * Statt der Eingabe ein Hinweis? {kind, need?, own?} bzw. null. Ab Stufe 49 entscheidet das Handy für Netz-Chats (readOnly,
   * writeNotice, bei „level“ sendLevel und ownLevel – Bridge-Link 1.25, auch Matrix-Stufen); sonst (MeshUp-Gruppen, ältere
   * Handys) wie bisher „Nur Admins …“ bei sendLocked. Seit Stufe 52 (Bridge-Link 1.28): im Thread ([inThread]) eines Chats mit
   * threadReplies (Kommentare in der Ankündigungsgruppe einer WhatsApp-Community) die Eingabe.
   */
  function writeNotice(c, { inThread = false } = {}) {
    if (!c) return null;
    if (inThread && c.readOnly === true && c.threadReplies === true) return null;
    if (typeof c.readOnly === 'boolean') {
      if (!c.readOnly) return null;
      const kind = WRITE_NOTICES.has(c.writeNotice) ? c.writeNotice : 'denied';
      if (kind !== 'level') return { kind };
      return Number.isInteger(c.sendLevel) && Number.isInteger(c.ownLevel) ? { kind, need: c.sendLevel, own: c.ownLevel } : { kind: 'denied' };
    }
    return sendLocked(c) ? { kind: 'admins' } : null;
  }

  /** Vergleichswert für „Hinweis bzw. Eingabe hat sich geändert“ (app.js, neuer Stand der Chats). */
  function writeSignature(c) {
    return JSON.stringify([writeNotice(c), c?.threadReplies === true]);
  }

  /** Kann ich die Community verwalten? Als ihr Admin – bei Netzen mit community.v1 der Bridge (netCaps.community). */
  function canManage(space) {
    return !!space && space.selfAdmin === true && (isMesh(space) || space.netCaps?.community === true);
  }

  /** Zeit der letzten Nachricht (0 = keine). */
  const timeOf = (c) => (c && c.lastKind != null ? Number(c.lastTime) || 0 : 0);

  /**
   * Übersicht: je Community ihre Ankündigungen und Gruppen (aus der Chatliste, neueste zuerst), Communitys mit Neuem zuerst,
   * dann nach Namen. {space, announcements, groups, preview, count, lastTime, unread}.
   */
  function overview(spaces, chats) {
    const byParent = new Map();
    for (const c of list(chats)) {
      // Netz-Gruppen und (Stufe 47) MeshUp-Gruppen mit ihrer Community.
      if (!c?.parent || isSpace(c)) continue;
      if (!byParent.has(c.parent)) byParent.set(c.parent, []);
      byParent.get(c.parent).push(c);
    }
    return list(spaces)
      .filter(isSpace)
      .map((space) => {
        const children = [...(byParent.get(space.id) || [])].sort((a, b) => timeOf(b) - timeOf(a));
        const announcements = children.find(isAnnouncement) || null;
        const groups = children.filter((c) => c !== announcements);
        const all = announcements ? [announcements, ...groups] : groups;
        return {
          space,
          announcements,
          groups,
          preview: groups.slice(0, PREVIEW),
          count: all.length,
          lastTime: Math.max(0, ...all.map(timeOf)),
          unread: all.filter((c) => Number(c.unread) > 0).length,
        };
      })
      // Aufgelöste MeshUp-Communitys (Grabstein, Stufe 53) ans Ende.
      .sort((a, b) => Number(!!a.space.dissolved) - Number(!!b.space.dissolved) || b.lastTime - a.lastTime || String(a.space.title || '').localeCompare(String(b.space.title || '')));
  }

  /** Die Community id der Übersicht; null = gibt es (noch) nicht. */
  function block(spaces, chats, id) {
    return overview(
      list(spaces).filter((s) => s.id === id),
      chats,
    )[0] || null;
  }

  /**
   * Gruppen für die Seite der Community: Ankündigungen, beigetretene (neueste zuerst), danach, was nur die Bridge kennt (remote
   * aus „community groups“; null = nicht gefragt) – Ankündigungen zuerst, sonst nach Namen. {key, title, chat, remote,
   * announcement, joined}.
   */
  function entries(b, remote) {
    if (!b) return [];
    const local = b.announcements ? [b.announcements, ...b.groups] : b.groups;
    const known = new Set(local.map((c) => c.id));
    const out = local.map((c) => ({ key: c.id, title: c.title || '', chat: c, remote: list(remote).find((g) => g.chat === c.id) || null, announcement: isAnnouncement(c), joined: true }));
    const rest = list(remote)
      .filter((g) => g && g.id && !(g.chat && known.has(g.chat)))
      .sort((a, b) => Number(!!b.defaultSub) - Number(!!a.defaultSub) || String(a.name || '').localeCompare(String(b.name || '')));
    for (const g of rest) out.push({ key: `r:${g.id}`, title: g.name || '', chat: null, remote: g, announcement: !!g.defaultSub, joined: !!g.joined });
    return out;
  }

  /** Längster Name einer Community bzw. Gruppe: WhatsApp lehnt mehr als 25 Zeichen ab (whatsmeow), sonst 100. */
  function maxName(network) {
    return network === 'whatsapp' ? 25 : 100;
  }

  /** Längster Name für die Community space: MeshUp 64, sonst nach Netz. */
  function maxNameOf(space) {
    return isMesh(space) ? MESH_MAX_NAME : maxName(space?.network);
  }

  /** Zeichen wie das Handy sie zählt (Codepoints – ein Emoji ist eins). */
  function length(text) {
    return [...String(text ?? '')].length;
  }

  /** Name ohne Zeilenumbrüche und Leerraum außen, höchstens max Zeichen; '' = leer. */
  function cleanName(text, max) {
    return [...String(text ?? '').replace(/\s+/g, ' ').trim()].slice(0, max).join('').trim();
  }

  /** Kennung des Stands der Leiste – ändert er sich, zeichnet sie neu (sonst bei jedem Online-Wechsel). */
  function signature(spaces, chats) {
    const parts = list(spaces).map((s) => [s.id, s.title, s.avatarId, s.topic, s.selfAdmin, s.netCaps?.community, s.netCaps?.communityCmds, s.community, s.dissolved]);
    const ids = new Set(list(spaces).map((s) => s.id));
    for (const c of list(chats)) {
      if (c?.parent && ids.has(c.parent)) parts.push([c.id, c.parent, c.title, c.avatarId, c.lastId, c.lastText, c.lastTime, c.lastStatus, c.unread, c.defaultSub]);
    }
    return JSON.stringify(parts);
  }

  /**
   * Stufe 53: „Aus Community entfernen“ am Mitglied m anbieten? Nur mit canRemove vom Handy (Admin; MeshUp bzw. Netz mit remove),
   * nie bei mir und Eingeladenen, bei MeshUp nicht bei Admins der Community (die setzt man erst ab).
   */
  function memberRemovable(space, r, m) {
    if (!r?.canRemove || !m || m.mine || m.invited || space?.dissolved) return false;
    return !(isMesh(space) && m.role && m.role !== 'member');
  }

  /** Stufe 50: So viele Mitglieder zeigt die Seite der Community selbst, der Rest steht unter „Alle ansehen“. */
  const MEMBER_PREVIEW = 5;

  /**
   * Die ersten Mitglieder für die Seite (members in der Reihenfolge des Handys: ich, Admins, Moderatoren, Namen, Eingeladene) und
   * ob es „Alle ansehen“ gibt (mehr in der Liste bzw. laut count mehr, als das Handy schickt).
   */
  function memberPreview(members, count) {
    const all = list(members);
    return { list: all.slice(0, MEMBER_PREVIEW), more: all.length > MEMBER_PREVIEW || Number(count) > all.length };
  }

  /** Schlüssel des Kennzeichens zu einer Rolle („admin“, „moderator“); null = keins. */
  function roleKey(role) {
    if (role === 'admin') return 'community_member_admin';
    if (role === 'moderator') return 'community_member_moderator';
    return null;
  }

  /**
   * Wen man noch hinzufügen kann: contacts ohne die, die schon Mitglied bzw. eingeladen sind – wer eine MeshUp-Einladung abgelehnt
   * hat (declined, Stufe 51), lässt sich erneut einladen.
   */
  function addable(contacts, members) {
    const taken = new Set(list(members).filter((m) => m?.declined !== true).map((m) => m?.key));
    return list(contacts).filter((c) => c?.key && !taken.has(c.key));
  }

  /** Einladungen vom Handy (Stufe 51, Ereignis „communityInvites“): nur brauchbare, je ID einmal, Reihenfolge des Handys. */
  function invites(x) {
    const seen = new Set();
    return list(x).filter((i) => i && typeof i.id === 'string' && i.id && !seen.has(i.id) && seen.add(i.id));
  }

  /** Zahl offener Einladungen (Zähler an der Leiste). */
  function openInvites(x) {
    return invites(x).filter((i) => i.state !== 'accepted').length;
  }

  /**
   * Hinweis nach „Kontakte hinzufügen“: Ab Stufe 51 schickt eine MeshUp-Community Einladungen (invited) – sonst wie bisher
   * hinzugefügt (added). {key, count}.
   */
  function addedToast(r, asked) {
    if (Number.isInteger(r?.invited)) return r.invited > 0 ? { key: 'community_invites_sent', count: r.invited } : { key: 'community_invites_none_sent', count: 0 };
    return { key: 'community_invite_added', count: r?.added ?? asked };
  }

  // ---------------------------------------------------------------- Suche und Filter-Chips (wie networks.CommunityFilter der App)

  /** Ab so vielen Einträgen hat die Seite einer Community ein Suchfeld über ihren Gruppen. */
  const PAGE_SEARCH_MIN = 8;
  /** So viele passende Gruppen bzw. nicht beigetretene zeigt eine Karte beim Suchen höchstens. */
  const MAX_HIT_GROUPS = 5;
  const MAX_HIT_UNJOINED = 3;
  /** Ab so vielen Zeichen sucht die Übersicht auch in Nachrichten („Nachrichten in Communitys“). */
  const MIN_MESSAGE_QUERY = 2;

  /** Quelle einer Community der Übersicht: 'mesh' bzw. 'net:<netz>'. */
  function sourceOf(b) {
    if (isMesh(b?.space)) return 'mesh';
    return b?.space?.network ? `net:${b.space.network}` : null;
  }

  /** Ungelesenes, das zählt: nicht in aufgelösten Communitys (Grabstein). */
  function hasUnread(b) {
    return b?.unread > 0 && !b.space?.dissolved;
  }

  /**
   * Quellen-Chips: [{key, network, label, unread}] – MeshUp zuerst, dann die Netze nach Namen; unread = Communitys mit
   * Ungelesenem. Leer, solange alle Communitys aus derselben Quelle kommen.
   */
  function filterSources(blocks) {
    const seen = new Map();
    for (const b of list(blocks)) {
      const key = sourceOf(b);
      if (!key) continue;
      if (!seen.has(key)) seen.set(key, { key, network: key === 'mesh' ? null : b.space.network, label: key === 'mesh' ? null : b.space.netLabel || b.space.network, unread: 0 });
      if (hasUnread(b)) seen.get(key).unread++;
    }
    if (seen.size < 2) return [];
    const nets = [...seen.values()].filter((x) => x.network).sort((a, b) => String(a.label).localeCompare(String(b.label)));
    return [...(seen.has('mesh') ? [seen.get('mesh')] : []), ...nets];
  }

  /** Was gilt: key, solange es den Chip gibt – sonst 'all'. */
  function activeFilter(key, sources) {
    if (key === 'all' || key === 'unread') return key;
    return list(sources).some((x) => x.key === key) ? key : 'all';
  }

  /** Communitys mit Ungelesenem (Zahl am Chip „Ungelesen“). */
  function unreadBlocks(blocks) {
    return list(blocks).filter(hasUnread).length;
  }

  /** Gehört die Community b zum Filter key? */
  function passes(b, key) {
    return key === 'all' ? true : key === 'unread' ? hasUnread(b) : sourceOf(b) === key;
  }

  /**
   * Nicht beigetretene Gruppen einer MeshUp-Community laut Handy (ab Stufe 57 groupNames: [{id, name}]) – ohne die, die schon als
   * Chat da sind.
   */
  function unjoinedOf(b) {
    const known = new Set([b?.announcements, ...list(b?.groups)].filter(Boolean).map((c) => c.id));
    return list(b?.space?.groupNames).filter((g) => g && g.id && g.name && !known.has(g.id));
  }

  /** Passt der Suchtext q auf Name oder Beschreibung der Community bzw. den Namen einer ihrer (auch nicht beigetretenen) Gruppen? */
  function matchesBlock(b, q) {
    const F = fold();
    const has = (x) => F.includes(String(x || ''), q);
    return has(b.space?.title) || has(b.space?.topic) || [b.announcements, ...list(b.groups)].some((c) => c && has(c.title)) || unjoinedOf(b).some((g) => has(g.name));
  }

  /** Die Übersicht mit Filter key (schon [activeFilter]) und Suchtext query (gefaltet). */
  function filterBlocks(blocks, key, query) {
    const q = String(query || '').trim();
    return list(blocks).filter((b) => passes(b, key) && (!q || matchesBlock(b, q)));
  }

  /**
   * Was die Karte beim Suchen statt der neuesten Gruppen zeigt: {groups, unjoined}; null = keine Suche bzw. keine Gruppe passt
   * (dann die normale Vorschau – etwa wenn nur Name oder Beschreibung passen). Die Ankündigungen bleiben ohnehin oben.
   */
  function blockHits(b, query) {
    const q = String(query || '').trim();
    if (!q || !b) return null;
    const F = fold();
    const groups = list(b.groups).filter((c) => F.includes(c.title || '', q)).slice(0, MAX_HIT_GROUPS);
    const unjoined = unjoinedOf(b).filter((g) => F.includes(g.name, q)).slice(0, MAX_HIT_UNJOINED);
    return groups.length || unjoined.length ? { groups, unjoined } : null;
  }

  /** Einträge der Seite einer Community nach query (gefaltet); titleOf = angezeigter Name (Ankündigungen übersetzt). */
  function filterEntries(entries, query, titleOf = (e) => e.title) {
    const q = String(query || '').trim();
    if (!q) return list(entries);
    const F = fold();
    return list(entries).filter((e) => F.includes(titleOf(e) || '', q));
  }

  /** Chats der Communitys blocks (Ankündigungen und Gruppen) – für „Nachrichten in Communitys“. */
  function chatIds(blocks) {
    const out = new Set();
    for (const b of list(blocks)) for (const c of [b.announcements, ...list(b.groups)]) if (c?.id) out.add(c.id);
    return out;
  }

  return Object.freeze({
    SPACE, PREVIEW, MESH_MAX_NAME, MEMBER_PREVIEW, isSpace, isMesh, can, split, withSpaces, isAnnouncement, sendLocked, writeNotice, writeSignature, canManage, overview, block, entries,
    maxName, maxNameOf, length, cleanName, signature, memberPreview, roleKey, addable, invites, openInvites, addedToast, memberRemovable,
    sourceOf, filterSources, activeFilter, unreadBlocks, matchesBlock, filterBlocks, hasUnread, passes, unjoinedOf, blockHits, filterEntries, chatIds,
    PAGE_SEARCH_MIN, MIN_MESSAGE_QUERY,
  });
});

// ------------------------------------------------------------------ Oberfläche (nur im Fenster)

/** Stand der Leiste: offene Seite (page), Gruppen laut Bridge je Community, laufende Aktionen, Netze für „Neue Community“. */
const COMM = {
  page: null,
  groups: new Map(),
  busy: new Set(),
  networks: null,
  sig: '',
  members: new Map(),
  onMembers: null,
  invites: [],
  answering: new Set(),
  // Suche und Filter der Übersicht; der gewählte Chip bleibt über Neustarts (localStorage, wenn möglich).
  query: '',
  filter: storedCommunityFilter(),
  // Suche über den Gruppen der offenen Community (ab MeshCommunities.PAGE_SEARCH_MIN Einträgen).
  pageQuery: '',
  // „Nachrichten in Communitys“: Treffer zur Suche hitsFor (Stufe 57: nur Community-Chats, sonst gefiltert).
  hits: [],
  hitsFor: '',
};

function storedCommunityFilter() {
  try {
    return localStorage.getItem('communityFilter') || 'all';
  } catch {
    return 'all';
  }
}

function storeCommunityFilter(key) {
  try {
    localStorage.setItem('communityFilter', key);
  } catch {
    // nur für diese Sitzung
  }
}

/** text mit den Treffern von q hervorgehoben (gefaltet gesucht, textfold.js) – Teile für h(). */
function foldMarked(text, q) {
  return MeshTextFold.parts(text, String(q || '').trim(), (part) => h('mark', { class: 'fold-hit' }, part));
}

/** Suchfeld der Übersicht bzw. der Seite einer Community (Strg+F, app.js); null = keins da. */
function communitySearchInput() {
  return document.getElementById(COMM.page ? 'community-page-search' : 'community-search');
}

/**
 * Esc im Suchfeld der Communitys: leert erst die Suche (true = erledigt); ein zweites Esc wirkt wie bisher (app.js – zurück zur
 * Übersicht bzw. Chat schließen).
 */
function clearCommunitySearch() {
  const input = document.activeElement;
  if (!input || (input.id !== 'community-search' && input.id !== 'community-page-search') || !input.value) return false;
  input.value = '';
  input.dispatchEvent(new Event('input', { bubbles: true }));
  return true;
}

/** Bereich „Communitys“ öffnen (nav.js showSection) – die Netze für „Neue Community“ fragt er im Hintergrund nach. */
function showCommunities() {
  S.sideMode = 'communities';
  renderSidebar();
  loadCommunityNetworks();
}

async function loadCommunityNetworks() {
  if (!S.app?.connected || !canUse('communities')) return;
  try {
    COMM.networks = (await api.rpc('community', { action: 'networks' })).networks || [];
  } catch {
    COMM.networks = [];
  }
  if (S.sideMode === 'communities') renderSidebar();
}

/** Neuer Stand vom Handy (app.js onChats): nur neu zeichnen, wenn sich an den Communitys etwas geändert hat. */
function onCommunitiesChanged() {
  const sig = MeshCommunities.signature(S.spaces, S.chats);
  if (sig === COMM.sig) return;
  COMM.sig = sig;
  if (COMM.page && !S.spaces.some((s) => s.id === COMM.page)) COMM.page = null;
  if (S.sideMode === 'communities') renderSidebar();
  // Stufe 50: Die Mitglieder kommen nicht mit „chats“ – bei einer Änderung der offenen Community neu fragen.
  if (COMM.page && S.sideMode === 'communities') loadCommunityMembers(COMM.page);
}

/** Offen ist die Seite einer Community (Esc führt zurück zur Übersicht, app.js). */
function communityPageOpen() {
  return S.sideMode === 'communities' && !!COMM.page;
}

function openCommunity(id) {
  closeFloating();
  if (COMM.page !== id) COMM.pageQuery = '';
  COMM.page = id;
  S.sideMode = 'communities';
  renderSidebar();
  loadCommunityGroups(id);
  loadCommunityMembers(id);
}

function closeCommunityPage() {
  COMM.page = null;
  renderSidebar();
}

/** Gruppen der Community laut Bridge bzw. MeshUp-Stand (auch nicht beigetretene) – bei Netzen nur mit community.v1. */
async function loadCommunityGroups(id) {
  const space = S.spaces.find((s) => s.id === id);
  if (!space || !MeshCommunities.can(space, 'community_groups') || !canUse('communities')) return;
  const old = COMM.groups.get(id);
  COMM.groups.set(id, { list: old?.list ?? null, canJoin: old?.canJoin ?? false, loading: true, error: null });
  if (COMM.page === id) renderSidebar();
  try {
    const r = await api.rpc('community', { action: 'groups', chat: id });
    // „Beitreten“ nur, wo das Netz es kann (canJoin – bei WhatsApp nie, dort „am Handy beitreten“).
    COMM.groups.set(id, { list: r.groups || [], canJoin: r.canJoin === true, loading: false, error: null });
  } catch (e) {
    COMM.groups.set(id, { list: old?.list ?? null, canJoin: old?.canJoin ?? false, loading: false, error: errorText(e) });
  }
  if (COMM.page === id && S.sideMode === 'communities') renderSidebar();
}

/**
 * Anfrage „community“: Die Bridge antwortet bis 60 s – dauert es länger als ~15 s, sagt das Handy pending (es läuft dort
 * weiter, der neue Stand kommt mit „chats“).
 */
async function communityRpc(args) {
  const r = await api.rpc('community', args);
  if (r?.pending) toast(t('net_member_pending'));
  return r;
}

/** Bild einer Community: abgerundetes Quadrat (style.css .avatar.square), ohne Bild das Gruppen-Symbol. */
function communityAvatar(space, size) {
  const el = avatar(space?.avatarId ?? null, size, space?.title, space?.id, true);
  el.classList.add('square');
  return el;
}

/**
 * Bild im Kopf der Community-Seite: mit Bild anklickbar und groß in derselben Ansicht wie Profilbilder (openAvatarViewer,
 * wie heroAvatar in der Kontakt- und Gruppeninfo) – per Maus, Enter bzw. Leertaste.
 */
function communityHeroAvatar(space, size) {
  const el = communityAvatar(space, size);
  if (!space?.avatarId) return el;
  const open = () => openAvatarViewer(space.avatarId, communityName(space));
  el.classList.add('zoomable');
  el.title = t('photo_view');
  el.tabIndex = 0;
  el.setAttribute('role', 'button');
  el.setAttribute('aria-label', t('photo_view'));
  el.addEventListener('click', open);
  el.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      open();
    }
  });
  return el;
}

/** „Ankündigungen“: Megafon auf getönter Fläche in der Form des Community-Bilds. */
function announcementIcon(size = 40) {
  const i = icon('broadcast');
  return h('span', { class: 'announce-icon', style: { width: `${size}px`, height: `${size}px` }, 'aria-hidden': 'true' }, i);
}

/** Name einer Community bzw. Gruppe für die Anzeige. */
function communityName(c) {
  return c?.title || t('community');
}

function communityNewButton() {
  const able = canUse('communities') && Array.isArray(COMM.networks) && COMM.networks.length > 0;
  const title = !canUse('communities') ? lockTitle('communities', t('community_new')) : able ? t('community_new') : t('community_new_locked');
  return h(
    'button',
    { class: 'icon-btn community-new', title, 'aria-label': t('community_new'), disabled: !able || !S.app?.connected, onclick: () => newCommunityDialog() },
    icon('addCircle'),
  );
}

/**
 * Seitenleiste des Bereichs: Übersicht bzw. die offene Community. Über der Übersicht (ab einer Community) das Suchfeld und ab
 * zweien die Chips „Alle“, „Ungelesen“ und – aus mehr als einer Quelle – „MeshUp“ und je Netz einer (wie die App).
 */
function communitiesSidebar() {
  COMM.sig = MeshCommunities.signature(S.spaces, S.chats);
  // Wer gerade in einem Suchfeld tippt (Übersicht bzw. Seite), tippt nach dem Neuzeichnen (neuer Stand vom Handy) dort weiter.
  const typing = ['community-search', 'community-page-search'].includes(document.activeElement?.id) ? document.activeElement : null;
  const caret = typing ? [typing.id, typing.selectionStart, typing.selectionEnd] : null;
  // Der Fokus geht erst, wenn renderSidebar die Teile eingehängt hat.
  if (caret) {
    queueMicrotask(() => {
      const input = document.getElementById(caret[0]);
      input?.focus({ preventScroll: true });
      input?.setSelectionRange(caret[1], caret[2]);
    });
  }
  if (COMM.page && S.spaces.some((s) => s.id === COMM.page)) return communityPageEls(COMM.page);
  COMM.page = null;
  const blocks = MeshCommunities.overview(S.spaces, S.chats);
  const search = blocks.length
    ? h(
        'label',
        { class: 'search community-search' },
        icon('search'),
        h('input', {
          id: 'community-search',
          type: 'search',
          placeholder: t('community_search'),
          'aria-label': t('community_search'),
          value: COMM.query,
          oninput: (e) => {
            COMM.query = e.target.value;
            searchCommunityMessages();
            renderCommunityList();
          },
        }),
      )
    : null;
  const filters = blocks.length > 1 ? h('div', { class: 'filters community-filters', id: 'community-filters', role: 'toolbar', 'aria-label': t('community_filters') }) : null;
  const list = h('div', { class: 'chat-list settings-list community-list', id: 'community-list' });
  fillCommunityList(list, filters, blocks);
  return [sectionHead(t('communities'), communityNewButton()), search, filters, list].filter(Boolean);
}

/** Chips und Liste der Übersicht neu füllen – beim Tippen nur diese, damit das Suchfeld den Fokus behält. */
function renderCommunityList() {
  const box = document.getElementById('community-list');
  if (!box || S.sideMode !== 'communities' || COMM.page) return;
  fillCommunityList(box, document.getElementById('community-filters'), MeshCommunities.overview(S.spaces, S.chats));
}

/** Füllt die Chips (chips, fehlt unter zwei Communitys) und die Liste (box) der Übersicht blocks nach Suche und Filter. */
function fillCommunityList(box, chips, blocks) {
  const sources = MeshCommunities.filterSources(blocks);
  const active = MeshCommunities.activeFilter(COMM.filter, sources);
  const shown = MeshCommunities.filterBlocks(blocks, active, COMM.query);
  const filtering = active !== 'all' || !!COMM.query.trim();
  if (chips) {
    const choose = (key) => {
      COMM.filter = active === key && key !== 'all' ? 'all' : key;
      storeCommunityFilter(COMM.filter);
      renderCommunityList();
    };
    const chip = (key, label, iconName = null, count = 0) =>
      h(
        'button',
        { class: `chip${active === key ? ' on' : ''}`, 'aria-pressed': String(active === key), 'data-filter': key, onclick: () => choose(key) },
        active === key ? icon('check', 'chip-icon') : iconName ? icon(iconName, 'chip-icon') : null,
        h('span', {}, label),
        count > 0 ? h('span', { class: 'chip-count' }, count > 99 ? '99+' : String(count)) : null,
      );
    setChildren(
      chips,
      chip('all', t('filter_all')),
      chip('unread', t('filter_unread'), null, MeshCommunities.unreadBlocks(blocks)),
      // Wie die Netz-Chips der Chatliste mit der Zahl der Communitys mit Ungelesenem.
      ...sources.map((x) => (x.network ? chip(x.key, x.label, 'bridge', x.unread) : chip(x.key, t('community_meshup'), 'community', x.unread))),
    );
  }
  const invites = canUse('communityInvites') && !filtering ? COMM.invites : [];
  const reset = () => {
    COMM.query = '';
    COMM.filter = 'all';
    storeCommunityFilter('all');
    COMM.hits = [];
    COMM.hitsFor = '';
    const input = document.getElementById('community-search');
    if (input) input.value = '';
    renderCommunityList();
  };
  const none = h(
    'div',
    { class: 'community-search-none' },
    h('p', {}, t('community_search_none')),
    filtering ? h('button', { class: 'pill outline community-filter-reset', onclick: reset }, t('community_filter_reset')) : null,
  );
  setChildren(
    box,
    invites.length ? communityInvitesEl(invites) : null,
    blocks.length ? (shown.length ? shown.map((b) => communityBlockEl(b, COMM.query)) : none) : communitiesEmptyEl(),
    communityMessageHitsEl(blocks.filter((b) => MeshCommunities.passes(b, active))),
  );
}

/**
 * „Nachrichten in Communitys“ (ab zwei Zeichen, gedrosselt wie die Suche der Chatliste): ab Stufe 57 sucht das Handy nur in
 * Chats einer Community („search“ communities: true), ältere liefern alle Treffer – gezeigt werden ohnehin nur die aus Chats
 * der Communitys des gewählten Chips.
 */
function searchCommunityMessages() {
  clearTimeout(searchCommunityMessages.timer);
  const q = COMM.query.trim();
  if (q.length < MeshCommunities.MIN_MESSAGE_QUERY || !S.app?.connected) {
    COMM.hits = [];
    COMM.hitsFor = '';
    return;
  }
  searchCommunityMessages.timer = setTimeout(async () => {
    try {
      const r = await api.rpc('search', { query: q, communities: true });
      if (COMM.query.trim() !== q) return;
      COMM.hits = Array.isArray(r?.hits) ? r.hits : [];
      COMM.hitsFor = q;
      renderCommunityList();
    } catch {
      // Suche ist nur eine Hilfe – Fehler still übergehen.
    }
  }, 300);
}

function communityMessageHitsEl(blocks) {
  const q = COMM.query.trim();
  if (q.length < MeshCommunities.MIN_MESSAGE_QUERY || COMM.hitsFor !== q || !COMM.hits.length) return null;
  const chats = MeshCommunities.chatIds(blocks);
  const hits = COMM.hits.filter((x) => chats.has(x.chat)).slice(0, 80);
  if (!hits.length) return null;
  return h(
    'div',
    { class: 'hit-list community-hits' },
    h('div', { class: 'list-label' }, t('community_search_messages')),
    hits.map((x) =>
      h(
        'button',
        { class: 'hit', 'data-hit': x.id, onclick: () => jumpTo(x.chat, x.id, x.thread, x.time) },
        h('div', { class: 'hit-line' }, h('b', {}, x.title || ''), h('span', { class: 'hit-time' }, chatTime(x.time))),
        h('div', { class: 'hit-text' }, x.outgoing ? `${t('you')}: ` : '', highlight(x.text || '', q)),
      ),
    ),
  );
}

// ------------------------------------------------------------------ Einladungen (Stufe 51)

/** Zahl offener Einladungen für den Zähler an der Leiste (nav.js). */
function openCommunityInvites() {
  return canUse('communityInvites') ? MeshCommunities.openInvites(COMM.invites) : 0;
}

/** Neuer Stand der Einladungen vom Handy (Ereignis „communityInvites“ bzw. Antwort auf „community“ invites). */
function onCommunityInvitesEvent(list) {
  COMM.invites = MeshCommunities.invites(list);
  if (S.sideMode === 'communities' && !COMM.page) renderSidebar();
  else refreshRail();
}

async function loadCommunityInvites() {
  if (!canUse('communityInvites') || !S.app?.connected) return;
  try {
    onCommunityInvitesEvent((await api.rpc('community', { action: 'invites' })).invites);
  } catch {
    // Kommt mit dem nächsten Ereignis.
  }
}

/** Gruppe „Einladungen“ oben in der Übersicht: je Einladung eine Karte. */
function communityInvitesEl(invites) {
  return [h('div', { class: 'list-label community-invites-label' }, t('community_invites_section')), h('div', { class: 'info-card community-invites' }, invites.map(communityInviteCard))];
}

/** „Einladung zu {Community}“ – Bild, „von {Name}“, Mitglieder, Netz, Beschreibung, „Ablehnen“/„Annehmen“ bzw. „Beitritt angefragt“. */
function communityInviteCard(inv) {
  const busy = COMM.answering.has(inv.id);
  const space = { id: inv.community, title: inv.name, avatarId: inv.avatarId ?? null };
  const sub = [inv.fromName ? t('community_invites_from', { name: inv.fromName }) : null, inv.members > 0 ? t('community_members_count', { count: inv.members }) : null].filter(Boolean).join(' · ');
  const accepted = inv.state === 'accepted';
  return h(
    'div',
    { class: 'community-invite', 'data-invite': inv.id },
    h(
      'div',
      { class: 'community-invite-head' },
      communityAvatar(space, 48),
      h(
        'span',
        { class: 'set-text' },
        h('span', { class: 'set-title community-invite-title' }, t('community_invites_title', { name: inv.name || t('community') })),
        sub ? h('span', { class: 'set-sub' }, sub) : null,
        inv.network ? h('span', { class: 'chip community-invite-net' }, icon('bridge'), t('via_network', { name: inv.networkLabel || inv.network })) : null,
      ),
    ),
    inv.description ? h('p', { class: 'community-invite-text' }, inv.description) : null,
    accepted
      ? h('p', { class: 'profile-hint community-invite-accepted' }, h('span', { class: 'spinner small' }), inv.network || !inv.fromName ? t('community_invites_accepted_net') : t('community_invites_accepted', { name: inv.fromName }))
      : h(
          'div',
          { class: 'community-invite-actions' },
          busy ? h('span', { class: 'spinner small' }) : null,
          h('button', { class: 'pill outline community-invite-decline', disabled: busy || !S.app?.connected, onclick: () => answerCommunityInvite(inv, false) }, t('community_invites_decline')),
          h('button', { class: 'pill community-invite-accept', disabled: busy || !S.app?.connected, onclick: () => answerCommunityInvite(inv, true) }, t('community_invites_accept')),
        ),
  );
}

async function answerCommunityInvite(inv, accept) {
  if (COMM.answering.has(inv.id)) return;
  COMM.answering.add(inv.id);
  renderSidebar();
  try {
    await api.rpc('community', { action: 'inviteAnswer', invite: inv.id, accept });
    toast(accept ? t('community_join_requested', { name: inv.name || t('community') }) : t('community_invites_declined_done'));
  } catch (e) {
    toast(t('community_invites_failed', { reason: errorText(e) }));
  }
  COMM.answering.delete(inv.id);
  if (S.sideMode === 'communities') renderSidebar();
}

function communitiesEmptyEl() {
  const able = Array.isArray(COMM.networks) && COMM.networks.length > 0;
  return h(
    'div',
    { class: 'empty-list community-empty' },
    h('span', { class: 'welcome-icon' }, icon('community')),
    h('h3', {}, t('community_empty_title')),
    h('p', {}, t('community_empty_text')),
    S.chats.some((c) => c.network) ? h('p', {}, t('community_empty_networks')) : null,
    able ? h('button', { class: 'pill', onclick: () => newCommunityDialog() }, t('community_new')) : null,
  );
}

/**
 * Eine Community der Übersicht als Gruppe (.info-card): Kopf, Ankündigungen, bis zu drei Gruppen, „Alle ansehen“. Beim Suchen
 * (query) ist der Treffer im Namen hervorgehoben; passen Gruppen (MeshCommunities.blockHits), stehen sie statt der neuesten da –
 * nicht beigetretene (Stufe 57, groupNames) mit „Nicht beigetreten“, ein Klick öffnet die Seite der Community.
 */
function communityBlockEl(b, query = '') {
  const open = () => openCommunity(b.space.id);
  const hits = MeshCommunities.blockHits(b, query);
  return h(
    'div',
    { class: 'info-card community-card', 'data-community': b.space.id },
    h(
      'button',
      { class: 'community-head', onclick: open },
      communityAvatar(b.space, 48),
      h(
        'span',
        { class: 'set-text' },
        h('span', { class: 'set-title community-name' }, foldMarked(communityName(b.space), query)),
        // Stufe 53: aufgelöste MeshUp-Community (Grabstein) – statt der Zahl der Hinweis.
        b.space.dissolved ? h('span', { class: 'set-sub community-dissolved' }, t('community_dissolved')) : h('span', { class: 'set-sub' }, t('community_subtitle', { count: b.count })),
      ),
    ),
    b.announcements ? communityChatRow(b.announcements, { announcement: true }) : null,
    (hits ? hits.groups : b.preview).map((c) => communityChatRow(c, { query })),
    hits ? hits.unjoined.map((g) => communityUnjoinedRow(g, query, open)) : null,
    h('button', { class: 'community-all', onclick: open }, icon('right'), h('span', {}, t('community_view_all'))),
  );
}

/** Nicht beigetretene Gruppe einer MeshUp-Community als Treffer der Suche (Stufe 57): Klick öffnet die Seite der Community. */
function communityUnjoinedRow(g, query, open) {
  return h(
    'div',
    { class: 'chat-row community-chat remote', tabindex: '0', role: 'button', 'data-unjoined': g.id, onclick: open, onkeydown: (e) => (e.key === 'Enter' || e.key === ' ') && (e.preventDefault(), open()) },
    avatar(null, 40, g.name, g.id, true),
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, h('span', { class: 'title', title: g.name }, foldMarked(g.name, query))),
      h('div', { class: 'line' }, h('span', { class: 'preview' }, t('community_not_joined'))),
    ),
  );
}

/**
 * Ein Chat der Community als Zeile: Megafon bzw. Gruppenbild, Name, letzte Nachricht, Zeit, Ungelesene; extra rechts, query =
 * Suchtext (im Namen hervorgehoben).
 */
function communityChatRow(c, { announcement = false, extra = null, query = '' } = {}) {
  const title = announcement ? t('community_announcements') : c.title;
  const preview = c.lastKind == null ? t('community_no_messages') : [c.lastOutgoing && c.lastKind !== KIND.SYSTEM ? tickIcon(c.lastStatus) : null, h('span', {}, previewNodes(c.lastText, c.lastKind))];
  const open = () => openChat(c.id);
  return h(
    'div',
    {
      class: `chat-row community-chat${c.id === S.open ? ' active' : ''}${c.unread > 0 ? ' unread' : ''}`,
      tabindex: '0',
      role: 'button',
      'data-chat': c.id,
      onclick: open,
      onkeydown: (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          open();
        }
      },
    },
    announcement ? announcementIcon(40) : avatar(c.avatarId, 40, c.title, c.id, true),
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, h('span', { class: 'title', title }, foldMarked(title, query)), h('span', { class: 'time' }, c.lastKind != null ? chatTime(c.lastTime) : '')),
      h('div', { class: 'line' }, h('span', { class: 'preview' }, preview), c.unread > 0 ? h('span', { class: 'badge' }, c.unread > 99 ? '99+' : String(c.unread)) : null, extra),
    ),
  );
}

/** Seite einer Community in der Leiste: Kopf, Verwaltung (Admins), „Gruppen in dieser Community“; MeshUp: einladen, verlassen. */
function communityPageEls(id) {
  const space = S.spaces.find((s) => s.id === id);
  const b = MeshCommunities.block(S.spaces, S.chats, id);
  const g = COMM.groups.get(id);
  const list = MeshCommunities.entries(b, g?.list ?? null);
  const mesh = MeshCommunities.isMesh(space);
  const manage = MeshCommunities.canManage(space) && canUse('communities') && (!mesh || canUse('meshCommunities'));
  const count = Math.max(list.length, b?.count ?? 0);
  const action = (iconName, label, onClick, disabled = false, cls = '') => h('button', { class: `info-action${cls}`, disabled, onclick: onClick }, icon(iconName), h('span', {}, label));
  const canAdd = MeshCommunities.can(space, 'create_group') || MeshCommunities.can(space, 'community_link');
  const canEdit = MeshCommunities.can(space, 'group_info');
  // Stufe 53: aufgelöst – nur noch der Hinweis und „Aus der Liste entfernen“.
  if (mesh && space.dissolved) {
    return [
      subHead(t('community'), () => closeCommunityPage()),
      h(
        'div',
        { class: 'chat-list settings-list community-page dissolved', 'data-community': id },
        h('div', { class: 'community-hero' }, communityHeroAvatar(space, 120), h('h2', {}, communityName(space)), h('div', { class: 'set-sub community-dissolved' }, t('community_dissolved'))),
        h('p', { class: 'profile-hint community-dissolved-hint' }, t('community_dissolved_banner')),
        h('div', { class: 'info-card community-leave-card' }, action('back', t('community_dismiss'), () => dismissCommunity(space), !canUse('communityDissolve'), ' community-dismiss')),
      ),
    ];
  }
  return [
    subHead(t('community'), () => closeCommunityPage()),
    h(
      'div',
      { class: 'chat-list settings-list community-page', 'data-community': id },
      h(
        'div',
        { class: 'community-hero' },
        communityHeroAvatar(space, 120),
        h('h2', {}, communityName(space)),
        h('div', { class: 'set-sub' }, t('community_subtitle', { count })),
        space.netLabel ? h('div', { class: 'info-badges' }, h('span', { class: 'chip' }, icon('bridge'), t('via_network', { name: space.netLabel }))) : null,
        space.topic ? h('p', { class: 'community-topic' }, space.topic) : null,
      ),
      space.selfAdmin
        ? h(
            'div',
            { class: 'info-card community-manage' },
            canAdd || !manage ? action('add', t('community_add_groups'), (e) => { e.stopPropagation(); communityAddMenu(space, e.currentTarget); }, !manage) : null,
            canEdit || !manage ? action('edit', t('community_edit'), () => communityEditDialog(space), !manage) : null,
            // Ab Stufe 50 steht das Einladen unter „Mitglieder einladen“ (communityMembersEls).
            mesh && !canUse('communityMembers') ? action('link', t('community_invite'), () => communityInviteDialog(space), !manage, ' community-invite') : null,
          )
        : null,
      space.selfAdmin && !manage ? h('p', { class: 'profile-hint' }, canUse('communities') ? t('community_manage_unavailable') : t('needs_update')) : null,
      h('div', { class: 'list-label' }, t('community_groups_section')),
      // Ab MeshCommunities.PAGE_SEARCH_MIN Einträgen ein Suchfeld über den Gruppen (große Matrix-Spaces); gefaltet gesucht.
      list.length >= MeshCommunities.PAGE_SEARCH_MIN ? communityPageSearch(space, list, g, manage) : null,
      communityGroupsCard(space, list, g, manage),
      g?.loading ? h('p', { class: 'profile-hint community-loading' }, h('span', { class: 'spinner small' }), t('community_groups_loading')) : null,
      g?.error ? h('p', { class: 'profile-hint' }, t('community_groups_failed', { reason: g.error })) : null,
      ...communityMembersEls(space),
      mesh
        ? h(
            'div',
            { class: 'info-card community-leave-card' },
            action('back', t('community_leave'), () => communityLeaveDialog(space, b), !canUse('meshCommunities'), ' danger community-leave'),
            // Stufe 53: Admins löschen die Community (auflösen für alle).
            space.selfAdmin && canUse('communityDissolve') ? action('delete', t('community_delete'), () => communityDeleteDialog(space, list), false, ' danger community-delete') : null,
          )
        : null,
    ),
  ];
}

/** Suchfeld über den Gruppen der Seite – beim Tippen wird nur die Karte der Gruppen neu gefüllt (der Fokus bleibt). */
function communityPageSearch(space, list, g, manage) {
  return h(
    'label',
    { class: 'search community-page-search' },
    icon('search'),
    h('input', {
      id: 'community-page-search',
      type: 'search',
      placeholder: t('community_search_groups'),
      'aria-label': t('community_search_groups'),
      value: COMM.pageQuery,
      oninput: (e) => {
        COMM.pageQuery = e.target.value;
        document.getElementById('community-groups')?.replaceWith(communityGroupsCard(space, list, g, manage));
      },
    }),
  );
}

/** Karte „Gruppen in dieser Community“ – mit Suchtext (COMM.pageQuery, nur ab PAGE_SEARCH_MIN) gefiltert und hervorgehoben. */
function communityGroupsCard(space, list, g, manage) {
  const q = list.length >= MeshCommunities.PAGE_SEARCH_MIN ? COMM.pageQuery : '';
  const shown = MeshCommunities.filterEntries(list, q, (e) => (e.announcement ? t('community_announcements') : e.title || t('group')));
  return h(
    'div',
    { class: 'info-card community-groups', id: 'community-groups' },
    shown.length ? shown.map((e) => communityEntryRow(space, e, g, manage, q)) : h('p', { class: 'community-search-none' }, t('community_search_groups_none')),
  );
}

function communityEntryRow(space, e, g, manage, query = '') {
  if (e.chat) {
    const menu = manage && !e.announcement && MeshCommunities.can(space, 'community_unlink')
      ? h(
          'button',
          { class: 'row-menu community-row-menu', title: t('menu'), 'aria-label': t('menu'), 'aria-haspopup': 'menu', onclick: (ev) => { ev.stopPropagation(); communityGroupMenu(space, e.chat, ev.currentTarget); } },
          icon('down'),
        )
      : null;
    return communityChatRow(e.chat, { announcement: e.announcement, extra: menu, query });
  }
  const r = e.remote;
  const mesh = MeshCommunities.isMesh(space);
  const joinable = !r.joined && !r.pending && g?.canJoin === true && canUse('communities') && (mesh ? canUse('meshCommunities') : space.netCaps?.community === true);
  const sub = r.pending
    ? t('community_join_pending')
    : r.joined
      ? t('community_joined_elsewhere')
      : mesh && r.members > 0
        ? t('community_group_members', { count: r.members })
        : joinable
          ? t('community_not_joined')
          : t('community_not_joined_hint', { network: space.netLabel || space.network });
  const busy = COMM.busy.has(r.id);
  return h(
    'div',
    { class: 'chat-row community-chat remote', 'data-remote': r.id },
    // Stufe 53: Bild einer nicht beigetretenen Gruppe (MeshUp: Vorschaubild aus dem Stand, Netz: Bild laut Bridge).
    e.announcement ? announcementIcon(40) : avatar(r.avatarId ?? null, 40, e.title, e.key, true),
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, h('span', { class: 'title' }, foldMarked(e.announcement ? t('community_announcements') : e.title || t('group'), query))),
      h('div', { class: 'line' }, h('span', { class: 'preview' }, sub)),
    ),
    joinable ? (busy ? h('span', { class: 'spinner small' }) : h('button', { class: 'pill community-join', onclick: (ev) => { ev.stopPropagation(); joinCommunityGroup(space, r); } }, t('community_join'))) : null,
  );
}

async function joinCommunityGroup(space, r) {
  if (COMM.busy.has(r.id)) return;
  COMM.busy.add(r.id);
  renderSidebar();
  try {
    // MeshUp: Beitrittsanfrage an einen Admin der Gruppe – die Gruppe kommt, sobald er annimmt.
    const res = MeshCommunities.isMesh(space)
      ? await api.rpc('community', { action: 'join', chat: space.id, remote: r.id, name: r.name || '' })
      : await communityRpc({ action: 'join', chat: space.id, remote: r.id, name: r.name || '' });
    if (res?.chat) openChat(res.chat);
    else if (MeshCommunities.isMesh(space)) toast(t('community_join_requested', { name: r.name || t('group') }));
  } catch (e) {
    toast(t('community_join_failed', { name: r.name || t('group'), reason: errorText(e) }));
  } finally {
    COMM.busy.delete(r.id);
    loadCommunityGroups(space.id);
  }
}

/** ⌄ an einer Gruppe (Admins): „Aus der Community entfernen“ mit Rückfrage. */
function communityGroupMenu(space, c, anchor) {
  if (toggledShut('.menu.community-group-menu')) return;
  const remove = () =>
    dialog({
      title: t('community_remove_group_title', { group: c.title, community: communityName(space) }),
      text: t('community_remove_group_text'),
      confirm: t('community_remove'),
      danger: true,
      onConfirm: async () => {
        try {
          await communityRpc({ action: 'unlink', chat: space.id, group: c.id });
          loadCommunityGroups(space.id);
        } catch (e) {
          toast(t('community_remove_failed', { name: c.title, reason: errorText(e) }));
        }
      },
    });
  placeNear(h('div', { class: 'menu with-icons community-group-menu' }, menuButton(t('community_remove_group'), 'remove', remove, true)), anchor, false);
}

/** „Gruppen hinzufügen“: neue Gruppe erstellen bzw. eine vorhandene hinzufügen. */
function communityAddMenu(space, anchor) {
  if (toggledShut('.menu.community-add-menu')) return;
  placeNear(
    h(
      'div',
      { class: 'menu with-icons community-add-menu' },
      MeshCommunities.can(space, 'create_group') ? menuButton(t('community_create_group'), 'group', () => communityNewGroupDialog(space)) : null,
      MeshCommunities.can(space, 'community_link') ? menuButton(t('community_add_existing'), 'add', () => communityLinkDialog(space)) : null,
    ),
    anchor,
    false,
  );
}

/** Namensfeld mit Zähler „12/25“ (mehr nimmt es nicht an). */
function communityNameField(value, max, placeholder) {
  const input = h('input', { type: 'text', class: 'field', value: value || '', placeholder, 'aria-label': placeholder });
  const counter = h('span', { class: 'field-counter' });
  const update = () => {
    const chars = [...input.value.replace(/\n/g, ' ')];
    if (chars.length > max) input.value = chars.slice(0, max).join('');
    counter.textContent = `${MeshCommunities.length(input.value)}/${max}`;
  };
  input.addEventListener('input', update);
  update();
  return { input, el: h('label', { class: 'community-field' }, input, counter) };
}

/** Kleiner Dialog mit eigenem Inhalt; onOk bekommt die Felder, liefert true zum Schließen. */
function communityFormDialog(title, body, okLabel, onOk, okEnabled = () => true) {
  const ok = h('button', {}, okLabel);
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog community-dialog', role: 'dialog' }, h('h3', {}, title), ...body, h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), ok)),
  );
  const refresh = () => {
    ok.disabled = !okEnabled();
  };
  overlay.addEventListener('input', refresh);
  overlay.addEventListener('change', refresh);
  ok.onclick = async () => {
    if (ok.disabled) return;
    ok.disabled = true;
    if (await onOk()) overlay.remove();
    else refresh();
  };
  overlayRoot().append(overlay);
  refresh();
  overlay.querySelector('input, textarea')?.focus();
  return overlay;
}

/** „Neue Community“: Netz (bei mehreren), Name (Grenze des Netzes), Beschreibung – danach ihre Seite. */
async function newCommunityDialog() {
  closeFloating();
  if (!canUse('communities')) return toast(lockTitle('communities', t('community_new')));
  if (!Array.isArray(COMM.networks) || !COMM.networks.length) await loadCommunityNetworks();
  const nets = COMM.networks || [];
  if (!nets.length) return toast(t('community_new_locked'));
  // Stufe 47: MeshUp zuerst (mesh: true), darunter die Netze – als Auswahl im Stil der Menüs (meshselect.js), nicht <select>.
  const select = meshSelect({
    options: nets.map((n, i) => ({ value: String(i), label: n.mesh ? t('community_meshup') : n.account ? `${n.label} · ${n.account}` : n.label })),
    value: '0',
    ariaLabel: t('community_network'),
    className: 'community-network',
  });
  const net = () => nets[Number(select.value) || 0];
  const name = communityNameField('', net().maxName || MeshCommunities.maxName(net().network), t('community_name'));
  select.onchange = () => {
    const max = net().maxName || MeshCommunities.maxName(net().network);
    name.input.value = MeshCommunities.cleanName(name.input.value, max);
    name.input.dispatchEvent(new Event('input'));
    const hint = document.querySelector('.overlay:not(.leaving) .community-new-hint');
    if (hint) hint.textContent = t(net().mesh ? 'community_new_hint_mesh' : 'community_new_hint');
  };
  const description = h('textarea', { class: 'field', rows: 3, maxlength: '2048', placeholder: t('community_description_hint'), 'aria-label': t('community_description') });
  communityFormDialog(
    t('community_new'),
    [nets.length > 1 ? select : null, name.el, description, h('p', { class: 'info-sub community-new-hint' }, t(net().mesh ? 'community_new_hint_mesh' : 'community_new_hint'))].filter(Boolean),
    t('community_create'),
    async () => {
      const n = net();
      try {
        const clean = MeshCommunities.cleanName(name.input.value, n.maxName || 100);
        const r = n.mesh
          ? await api.rpc('community', { action: 'create', mesh: true, name: clean, description: description.value.trim() })
          : await communityRpc({ action: 'create', bridge: n.bridge, network: n.network, login: n.login ?? null, name: clean, description: description.value.trim() });
        if (r?.chat) {
          S.sideMode = 'communities';
          COMM.page = r.chat;
          renderSidebar();
        }
        return true;
      } catch (e) {
        toast(t('community_create_failed', { reason: errorText(e) }));
        return false;
      }
    },
    () => !!MeshCommunities.cleanName(name.input.value, 100),
  );
}

/**
 * Bild für „group_info“: mittig quadratisch, höchstens 640 px, JPEG – als Base64 ohne Kopf (Vertrag: JPEG/PNG bis 512 KiB);
 * null = ließ sich nicht lesen bzw. bleibt zu groß.
 */
async function communityPictureBase64(file) {
  try {
    const bitmap = await createImageBitmap(file);
    const side = Math.min(bitmap.width, bitmap.height);
    const target = Math.min(side, 640);
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = target;
    canvas.getContext('2d').drawImage(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side, 0, 0, target, target);
    bitmap.close?.();
    for (const quality of [0.88, 0.76, 0.64, 0.5]) {
      const data = canvas.toDataURL('image/jpeg', quality).split(',')[1] || '';
      if ((data.length * 3) / 4 <= 512 * 1024) return data;
    }
  } catch {
    // unten: null
  }
  return null;
}

/** „Community bearbeiten“: Bild (ändern bzw. entfernen), Name und Beschreibung. */
function communityEditDialog(space) {
  const max = MeshCommunities.maxNameOf(space);
  const name = communityNameField(space.title || '', max, t('community_name'));
  const description = h('textarea', { class: 'field', rows: 4, maxlength: '2048', placeholder: t('community_description_hint'), 'aria-label': t('community_description') });
  description.value = space.topic || '';
  // null = Bild bleibt, '' = entfernen, sonst Base64 des neuen.
  let picture = null;
  const face = h('div', { class: 'community-picture-face' }, communityAvatar(space, 72));
  const file = h('input', { type: 'file', accept: 'image/jpeg,image/png,image/webp', hidden: true, class: 'community-picture-file' });
  const remove = space.avatarId
    ? h('button', { type: 'button', class: 'pill community-picture-remove', onclick: () => { picture = ''; face.replaceChildren(communityAvatar({ ...space, avatarId: null }, 72)); remove.disabled = true; } }, t('community_picture_remove'))
    : null;
  file.onchange = async () => {
    const f = file.files?.[0];
    if (!f) return;
    const data = await communityPictureBase64(f);
    if (!data) return toast(t('community_picture_bad'));
    picture = data;
    face.replaceChildren(h('img', { alt: '', src: `data:image/jpeg;base64,${data}`, class: 'avatar square', style: { width: '72px', height: '72px' } }));
    if (remove) remove.disabled = false;
  };
  const pictureRow = h(
    'div',
    { class: 'community-picture' },
    face,
    h('button', { type: 'button', class: 'pill community-picture-change', onclick: () => file.click() }, t('community_picture_change')),
    remove,
    file,
  );
  communityFormDialog(
    t('community_edit'),
    [pictureRow, name.el, description],
    t('save'),
    async () => {
      const newName = MeshCommunities.cleanName(name.input.value, max);
      const newText = description.value.trim();
      const args = { action: 'info', chat: space.id };
      if (newName !== (space.title || '')) args.name = newName;
      if (newText !== (space.topic || '')) args.description = newText;
      if (picture != null) args.avatar = picture;
      if (args.name == null && args.description == null && args.avatar == null) return true;
      try {
        await communityRpc(args);
        return true;
      } catch (e) {
        toast(t('community_edit_failed', { reason: errorText(e) }));
        return false;
      }
    },
    () => !!MeshCommunities.cleanName(name.input.value, max),
  );
}

/** „Neue Gruppe erstellen“: Name, dann Mitglieder aus der Kontaktliste des Netzes (create_group mit parent). */
function communityNewGroupDialog(space) {
  const max = MeshCommunities.maxNameOf(space);
  const networkName = space.netLabel || (MeshCommunities.isMesh(space) ? t('community_meshup') : space.network);
  const name = communityNameField('', max, t('community_group_name'));
  communityFormDialog(
    t('community_new_group'),
    [h('p', { class: 'info-sub' }, t('community_new_group_in', { name: communityName(space) })), name.el],
    t('next'),
    async () => {
      const groupName = MeshCommunities.cleanName(name.input.value, max);
      let contacts;
      try {
        contacts = (await api.rpc('community', { action: 'contacts', chat: space.id })).contacts || [];
      } catch (e) {
        toast(errorText(e));
        return false;
      }
      setTimeout(() =>
        pickContacts(
          t('community_new_group_members', { network: networkName }),
          contacts,
          async (keys) => {
            try {
              await communityRpc({ action: 'createGroup', chat: space.id, name: groupName, members: keys });
              loadCommunityGroups(space.id);
            } catch (e) {
              toast(t('community_new_group_failed', { reason: errorText(e) }));
            }
          },
          t('community_new_group_create'),
          // WhatsApp legt keine Gruppe ohne Teilnehmer an (mindestens einer).
          { hint: t('community_new_group_in', { name: groupName }) },
        ),
      );
      return true;
    },
    () => !!MeshCommunities.cleanName(name.input.value, max),
  );
}

/** „Vorhandene Gruppe hinzufügen“: eigene Gruppen desselben Kontos, in denen ich Admin bin, ohne Community. */
async function communityLinkDialog(space) {
  let groups;
  try {
    groups = (await api.rpc('community', { action: 'linkable', chat: space.id })).groups || [];
  } catch (e) {
    toast(errorText(e));
    return;
  }
  if (!groups.length) return toast(t('community_add_existing_none'));
  const names = new Map(groups.map((g) => [g.id, g.title]));
  pickContacts(
    t('community_add_existing'),
    groups.map((g) => ({ key: g.id, name: g.title, avatarId: g.avatarId ?? null })),
    async (keys) => {
      let failed = null;
      for (const key of keys) {
        try {
          await communityRpc({ action: 'link', chat: space.id, group: key });
        } catch (e) {
          failed ??= t('community_link_failed', { name: names.get(key) || key, reason: errorText(e) });
        }
      }
      if (failed) toast(failed);
      loadCommunityGroups(space.id);
    },
    t('community_link_confirm'),
    { hint: t('community_add_existing_hint', { network: space.netLabel || (MeshCommunities.isMesh(space) ? t('community_meshup') : space.network) }) },
  );
}

/** Stufe 47: „Zur Community einladen“ – Link kopieren bzw. zurücksetzen (QR-Code gibt es am Handy). */
async function communityInviteDialog(space) {
  let link;
  try {
    link = await api.rpc('community', { action: 'invite', chat: space.id });
  } catch (e) {
    toast(errorText(e));
    return;
  }
  const field = h('input', { type: 'text', class: 'field community-invite-link', readonly: true, value: link.link || '', 'aria-label': t('community_invite') });
  const copy = h('button', { type: 'button', class: 'pill community-invite-copy', onclick: () => api.copyText(link.text || link.link).then(() => toast(t('community_invite_copied'))).catch((e) => toast(errorText(e))) }, t('copy'));
  const reset = h(
    'button',
    {
      type: 'button',
      class: 'pill community-invite-reset',
      onclick: async () => {
        try {
          link = await api.rpc('community', { action: 'inviteReset', chat: space.id });
          field.value = link.link || '';
          toast(t('community_invite_reset'));
        } catch (e) {
          toast(errorText(e));
        }
      },
    },
    t('community_invite_reset_button'),
  );
  communityFormDialog(t('community_invite'), [h('p', { class: 'info-sub' }, t('community_invite_text')), field, h('div', { class: 'community-picture' }, copy, reset)], t('done'), async () => true);
}

// ------------------------------------------------------------------ Mitglieder (Stufe 50)

/** Mitglieder der Community vom Handy („community“ members) – {r, loading, error} in COMM.members. */
async function loadCommunityMembers(id) {
  if (!canUse('communityMembers') || !S.app?.connected) return;
  const old = COMM.members.get(id);
  if (old?.loading) return;
  COMM.members.set(id, { r: old?.r ?? null, loading: true, error: null });
  if (COMM.page === id && S.sideMode === 'communities' && !old?.r) renderSidebar();
  try {
    const r = await api.rpc('community', { action: 'members', chat: id });
    COMM.members.set(id, { r, loading: false, error: null });
  } catch (e) {
    COMM.members.set(id, { r: old?.r ?? null, loading: false, error: errorText(e) });
  }
  if (COMM.page === id && S.sideMode === 'communities') renderSidebar();
  COMM.onMembers?.(id);
}

/** Teil der Seite einer Community: „Mitglieder einladen“ und „N Mitglieder“ mit den ersten fünf und „Alle ansehen“. */
function communityMembersEls(space) {
  if (!canUse('communityMembers')) return [];
  const mm = COMM.members.get(space.id);
  const r = mm?.r;
  const members = r?.members || [];
  const count = Math.max(Number(r?.count) || 0, members.filter((m) => !m.invited).length);
  const preview = MeshCommunities.memberPreview(members, count);
  const mesh = MeshCommunities.isMesh(space);
  const network = space.netLabel || space.network;
  const row = (iconName, title, sub, onClick, cls) =>
    h('button', { class: `set-row ${cls}`, onclick: onClick }, h('span', { class: 'set-icon' }, icon(iconName)), h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, title), h('span', { class: 'set-sub' }, sub)));
  const out = [];
  if (r?.canInvite || r?.canInviteLink) {
    out.push(
      h('div', { class: 'list-label' }, t('community_invite_section')),
      h(
        'div',
        { class: 'info-card community-invite-card' },
        r.canInvite
          ? row(
              'add',
              mesh && canUse('communityInvites') ? t('community_invite_contacts_mesh') : t('community_invite_contacts'),
              mesh ? t(canUse('communityInvites') ? 'community_invite_contacts_invite_sub' : 'community_invite_contacts_sub') : t('community_invite_contacts_net_sub', { network }),
              () => communityAddMembersDialog(space),
              'community-add-members',
            )
          : null,
        r.canInviteLink ? row('link', t('community_invite_link'), t('community_invite_link_sub'), () => communityInviteLinkDialog(space), 'community-invite-link-row') : null,
      ),
    );
  }
  out.push(h('div', { class: 'list-label community-members-label' }, count > 0 ? t('community_members_count', { count }) : t('community_members')));
  if (preview.list.length) {
    out.push(
      h(
        'div',
        { class: 'info-card community-members' },
        preview.list.map((m) => communityMemberRow(space, m)),
        preview.more ? h('button', { class: 'community-all community-members-all', onclick: () => communityMembersDialog(space) }, icon('right'), h('span', {}, t('community_members_all'))) : null,
      ),
    );
  } else if (mm && !mm.loading && !mm.error) {
    out.push(h('p', { class: 'profile-hint community-members-none' }, t('community_members_none')));
  }
  if (mm?.loading && !r) out.push(h('p', { class: 'profile-hint community-loading' }, h('span', { class: 'spinner small' }), t('community_members_loading')));
  if (mm?.error) out.push(h('p', { class: 'profile-hint' }, t('community_members_failed', { reason: mm.error })));
  if (r?.partial) out.push(h('p', { class: 'profile-hint community-members-partial' }, t('community_members_partial', { network })));
  return out;
}

/** Ein Mitglied: Bild, Name, Kennzeichen „Admin“ bzw. „Moderator“, „Eingeladen“ bzw. „Abgelehnt“; Klick: Nachricht bzw. Info. */
function communityMemberRow(space, m) {
  const roleKey = MeshCommunities.roleKey(m.role);
  const openable = !m.mine && !m.anonymous;
  const state = m.invited ? h('span', { class: `set-sub${m.declined ? ' community-member-declined' : ''}` }, t(m.declined ? 'community_member_declined' : 'community_member_invited')) : null;
  return h(
    'button',
    {
      class: `set-row community-member${m.invited ? ' invited' : ''}${m.declined ? ' declined' : ''}`,
      'data-member': m.key,
      disabled: !openable,
      onclick: (e) => {
        e.stopPropagation();
        communityMemberMenu(space, m, e.currentTarget);
      },
    },
    avatar(m.avatarId ?? null, 40, m.name, m.key),
    h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, m.name), state),
    roleKey ? h('span', { class: 'chip community-role' }, t(roleKey)) : null,
  );
}

/**
 * Menü am Mitglied: „Nachricht an …“ (nicht an Eingeladene eines Netzes) und „Info anzeigen“ – beides über den Einzelchat; an
 * eigenen MeshUp-Einladungen (Stufe 51) „Einladung zurückziehen“ bzw. „Aus der Liste entfernen“.
 */
function communityMemberMenu(space, m, anchor) {
  closeFloating();
  const mesh = MeshCommunities.isMesh(space);
  const go = async (info) => {
    closeFloating();
    try {
      const r = await api.rpc('community', { action: 'memberChat', chat: space.id, member: m.key });
      await openChat(r.chat);
      if (info) openPanel('info');
    } catch (e) {
      toast(t('community_member_chat_failed', { name: m.name, reason: errorText(e) }));
    }
  };
  placeNear(
    h(
      'div',
      { class: 'menu community-member-menu' },
      m.invited && !mesh ? null : h('button', { onclick: () => go(false) }, t('community_member_message', { name: m.name })),
      h('button', { onclick: () => go(true) }, t('view_info')),
      mesh && m.invited && canUse('communityInvites')
        ? h('button', { class: 'danger community-invite-revoke', onclick: () => revokeCommunityInvite(space, m) }, t(m.declined ? 'community_invite_hide' : 'community_invite_revoke'))
        : null,
      // Stufe 58: Admins – „Zum Admin machen“ bzw. „Als Admin entfernen“ (was geht, sagt das Handy in roles).
      // Stufe 60: bei Matrix-Spaces auch „Zum Moderator machen“ bzw. „Als Moderator entfernen“.
      ...(canUse('communityRoles') && Array.isArray(m.roles) ? m.roles : [])
        .filter((action) => ROLE_ACTIONS[action] && (!ROLE_ACTIONS[action].moderator || canUse('netModerators')))
        .map((action) => h('button', { class: `community-member-${action}`, onclick: () => setCommunityMemberRole(space, m, action) }, t(ROLE_ACTIONS[action].label))),
      // Stufe 53: Admins – „Aus Community entfernen“ (MeshUp; Netze mit remove, Bridge-Link 1.29).
      canUse('communityRemove') && MeshCommunities.memberRemovable(space, COMM.members.get(space.id)?.r, m)
        ? h('button', { class: 'danger community-member-remove', onclick: () => communityRemoveMemberDialog(space, m) }, t('community_remove_member'))
        : null,
    ),
    anchor,
    false,
  );
}

/**
 * Rollen am Mitglied der Community (roles vom Handy): Text im Menü, Feld von memberRole (admin bzw. seit Stufe 60 moderator) und
 * die Meldungen danach.
 */
const ROLE_ACTIONS = Object.freeze({
  promote: { label: 'community_member_promote', field: 'admin', on: true, done: 'community_member_promoted', failed: 'community_member_promote_failed' },
  demote: { label: 'community_member_demote', field: 'admin', on: false, done: 'community_member_demoted', failed: 'community_member_demote_failed' },
  moderator: { label: 'net_member_moderator', field: 'moderator', on: true, done: 'community_member_moderated', failed: 'net_member_moderator_failed', moderator: true },
  unmoderator: { label: 'net_member_unmoderator', field: 'moderator', on: false, done: 'community_member_unmoderated', failed: 'net_member_unmoderator_failed', moderator: true },
});

/** Stufe 58/60: Rolle eines Mitglieds der Community ändern (action aus roles); die neue Rolle kommt mit dem nächsten Stand. */
async function setCommunityMemberRole(space, m, action) {
  closeFloating();
  const r0 = ROLE_ACTIONS[action];
  if (!r0) return;
  try {
    const r = await api.rpc('community', { action: 'memberRole', chat: space.id, member: m.key, [r0.field]: r0.on });
    toast(r?.pending ? t('community_member_role_pending') : t(r0.done, { name: m.name }));
  } catch (e) {
    toast(t(r0.failed, { name: m.name, reason: errorText(e) }));
  }
  loadCommunityMembers(space.id);
}

/**
 * Stufe 53: „Aus Community entfernen“ mit Rückfrage – bei MeshUp „Auch aus N Gruppen der Community entfernen“ (wo ich Admin bin,
 * „community“ removeInfo) und „Erneuten Beitritt sperren“; bei Netzen „member“ kick am space über das Handy.
 */
async function communityRemoveMemberDialog(space, m) {
  closeFloating();
  const mesh = MeshCommunities.isMesh(space);
  let info = { groups: 0, ban: false };
  try {
    info = await api.rpc('community', { action: 'removeInfo', chat: space.id, member: m.key });
  } catch (e) {
    toast(t('community_remove_member_failed', { name: m.name, reason: errorText(e) }));
    return;
  }
  const groups = h('input', { type: 'checkbox', class: 'community-remove-groups' });
  groups.checked = true;
  const ban = h('input', { type: 'checkbox', class: 'community-remove-ban' });
  const body = [h('p', { class: 'info-sub' }, t(mesh ? 'community_remove_member_text_mesh' : 'community_remove_member_text_net', { name: m.name }))];
  if (mesh && info.groups > 0) body.push(h('label', { class: 'set-check' }, groups, h('span', {}, t('community_remove_member_groups', { count: info.groups }))));
  if (mesh && info.ban) body.push(h('label', { class: 'set-check' }, ban, h('span', {}, t('community_remove_member_ban'))));
  communityFormDialog(t('community_remove_member_title', { name: m.name, community: communityName(space) }), body, t('community_remove_member_confirm'), async () => {
    try {
      const r = await communityRpc({ action: 'removeMember', chat: space.id, member: m.key, groups: mesh && info.groups > 0 && groups.checked === true, ban: mesh && ban.checked === true });
      if (!r?.pending) toast(t('community_remove_member_done', { name: m.name }));
      loadCommunityMembers(space.id);
      return true;
    } catch (e) {
      toast(t('community_remove_member_failed', { name: m.name, reason: errorText(e) }));
      return false;
    }
  });
}

/** Stufe 53: „Community löschen“ (nur Admins) – Rückfrage mit Erklärung wie in der App, dann „community“ dissolve. */
function communityDeleteDialog(space, list) {
  const linked = (list || []).filter((e) => !e.announcement).length;
  const body = [h('p', { class: 'info-sub community-delete-text' }, t('community_delete_text'))];
  if (linked > 0) body.push(h('p', { class: 'info-sub community-delete-groups' }, t('community_delete_groups', { count: linked })));
  communityFormDialog(t('community_delete_title', { name: communityName(space) }), body, t('community_delete_confirm'), async () => {
    try {
      await api.rpc('community', { action: 'dissolve', chat: space.id });
      renderSidebar();
      return true;
    } catch (e) {
      toast(t('community_delete_failed', { reason: errorText(e) }));
      return false;
    }
  });
}

/** Stufe 53: aufgelöste Community aus der Liste nehmen („community“ dismiss). */
async function dismissCommunity(space) {
  try {
    await api.rpc('community', { action: 'dismiss', chat: space.id });
    COMM.page = null;
    renderSidebar();
  } catch (e) {
    toast(errorText(e));
  }
}

/** Eigene MeshUp-Einladung an m zurückziehen bzw. „Abgelehnt“ ausblenden (Stufe 51, „community“ inviteRevoke). */
async function revokeCommunityInvite(space, m) {
  closeFloating();
  try {
    await api.rpc('community', { action: 'inviteRevoke', chat: space.id, member: m.key });
    if (!m.declined) toast(t('community_invite_revoked', { name: m.name }));
  } catch (e) {
    toast(errorText(e));
  }
  loadCommunityMembers(space.id);
}

/** „Alle ansehen“: alle Mitglieder mit Suche (wie in der App); zeichnet sich neu, wenn neue Mitglieder kommen. */
function communityMembersDialog(space) {
  const search = h('input', { type: 'search', class: 'field community-members-search', placeholder: t('community_members_search'), 'aria-label': t('community_members_search') });
  const box = h('div', { class: 'info-card community-members-all-list' });
  const draw = () => {
    const r = COMM.members.get(space.id)?.r;
    const members = r?.members || [];
    const shown = MeshMemberSearch.filter(members, search.value, (m) => [m.name]);
    const count = Math.max(Number(r?.count) || 0, members.filter((m) => !m.invited).length);
    const hidden = count - members.filter((m) => !m.invited).length;
    const rows = shown.length ? shown.map((m) => communityMemberRow(space, m)) : [h('p', { class: 'profile-hint' }, t(members.length ? 'member_search_none' : 'community_members_none'))];
    if (hidden > 0 && !search.value.trim()) rows.push(h('p', { class: 'profile-hint' }, t('community_members_more', { count: hidden })));
    box.replaceChildren(...rows);
  };
  search.oninput = draw;
  draw();
  COMM.onMembers = (id) => {
    if (id === space.id && box.isConnected) draw();
  };
  communityFormDialog(`${t('community_members')} · ${communityName(space)}`, [search, box], t('done'), async () => {
    COMM.onMembers = null;
    return true;
  });
  setTimeout(() => search.focus());
}

/** „Kontakte hinzufügen“: Kontakte (MeshUp bzw. des Netzes) ohne die, die schon Mitglied sind – je Person hinzufügen. */
async function communityAddMembersDialog(space) {
  let contacts;
  try {
    contacts = (await api.rpc('community', { action: 'contacts', chat: space.id })).contacts || [];
  } catch (e) {
    toast(errorText(e));
    return;
  }
  const candidates = MeshCommunities.addable(contacts, COMM.members.get(space.id)?.r?.members);
  if (!candidates.length) return toast(t('community_invite_none'));
  const names = new Map(candidates.map((c) => [c.key, c.name]));
  pickContacts(
    t('community_invite_pick', { name: communityName(space) }),
    candidates,
    async (keys) => {
      try {
        const r = await communityRpc({ action: 'addMembers', chat: space.id, members: keys });
        const failed = (r?.failed || [])[0];
        const done = MeshCommunities.addedToast(r, keys.length);
        if (failed) toast(t('community_invite_add_failed', { name: names.get(failed.key) || failed.key, reason: failed.reason || '' }));
        else if (!r?.pending) toast(t(done.key, { count: done.count }));
      } catch (e) {
        toast(t('community_invite_add_failed', { name: keys.map((k) => names.get(k) || k).join(', '), reason: errorText(e) }));
      }
      loadCommunityMembers(space.id);
    },
    MeshCommunities.isMesh(space) && canUse('communityInvites') ? t('community_invite_pick_send') : t('community_invite_pick_confirm'),
    MeshCommunities.isMesh(space)
      ? { hint: t(canUse('communityInvites') ? 'community_invite_contacts_invite_sub' : 'community_invite_contacts_sub') }
      : { hint: t('community_invite_contacts_net_sub', { network: space.netLabel || space.network }) },
  );
}

/** „Einladungslink“: Link kopieren, „Zurücksetzen“ nur, wo es geht (WhatsApp, MeshUp); Matrix mit Hinweis bei „nur Eingeladene“. */
async function communityInviteLinkDialog(space) {
  let link;
  try {
    link = await communityRpc({ action: 'inviteLink', chat: space.id });
    if (link?.pending) return;
  } catch (e) {
    toast(t('community_invite_link_failed', { reason: errorText(e) }));
    return;
  }
  const field = h('input', { type: 'text', class: 'field community-invite-link', readonly: true, value: link.link || '', 'aria-label': t('community_invite_link') });
  const hint = h('p', { class: 'info-sub community-invite-hint' }, t(link.joinRule === 'invite' ? 'community_invite_link_invite_only' : 'community_invite_link_text'));
  const copy = h('button', { type: 'button', class: 'pill community-invite-copy', onclick: () => api.copyText(link.text || link.link).then(() => toast(t('community_invite_link_copied'))).catch((e) => toast(errorText(e))) }, t('copy'));
  const reset = link.resettable
    ? h(
        'button',
        {
          type: 'button',
          class: 'pill community-invite-reset',
          onclick: async () => {
            try {
              const next = await communityRpc({ action: 'inviteLink', chat: space.id, reset: true });
              if (next?.pending) return;
              link = next;
              field.value = link.link || '';
              toast(t('community_invite_reset'));
            } catch (e) {
              toast(t('community_invite_link_failed', { reason: errorText(e) }));
            }
          },
        },
        t('community_invite_reset_button'),
      )
    : null;
  communityFormDialog(t('community_invite_link'), [hint, field, h('div', { class: 'community-picture' }, copy, reset)], t('done'), async () => true);
}

/** Stufe 47: „Community verlassen“ – auf Wunsch auch ihre Gruppen (wie in der App). */
function communityLeaveDialog(space, b) {
  const joined = b?.groups?.length || 0;
  const box = h('input', { type: 'checkbox', class: 'community-leave-groups' });
  const body = [h('p', { class: 'info-sub' }, t(space.selfAdmin ? 'community_leave_text_admin' : 'community_leave_text'))];
  if (joined > 0) body.push(h('label', { class: 'set-check' }, box, h('span', {}, t('community_leave_groups', { count: joined }))));
  communityFormDialog(t('community_leave_title', { name: communityName(space) }), body, t('community_leave_confirm'), async () => {
    try {
      await api.rpc('community', { action: 'leave', chat: space.id, groups: box.checked === true });
      COMM.page = null;
      renderSidebar();
      return true;
    } catch (e) {
      toast(errorText(e));
      return false;
    }
  });
}

/**
 * Statt der Eingabe (app.js renderComposer) der Hinweis aus MeshCommunities.writeNotice: „Nur Admins können Nachrichten senden“,
 * „Nur Admins und Moderatoren …“ bzw. „Kein Recht, hier zu schreiben“ (auch bei zu niedriger Matrix-Stufe – ohne Zahlen, Wunsch
 * des Nutzers) – dieselben Texte wie in der App, in der Pille an der Stelle des Eingabefelds.
 */
function communityLockedBar(notice = { kind: 'admins' }) {
  return h('div', { class: 'net-blocked-bar static community-locked-bar', role: 'note', 'data-notice': notice.kind }, writeNoticeText(notice));
}

function writeNoticeText(notice) {
  switch (notice?.kind) {
    case 'moderators':
      return t('net_write_mods_only');
    case 'level':
    case 'denied':
      return t('net_write_denied');
    default:
      return t('community_admins_only');
  }
}

/**
 * Teile der Netz-Info einer Gruppe (panels.js networkInfoEl): Beschreibung, ihre Community (öffnet deren Seite) und – für Admins
 * mit community.v1 – „Nur Admins dürfen senden“ bzw. „… die Gruppeninfo ändern“.
 */
function communityInfoParts(c, info) {
  if (!info.group) return [];
  const out = [];
  if (info.topic) out.push(infoGroup(null, infoLine('info', info.topic, t('community_description'))));
  if (info.community?.id && canUse('communities')) {
    out.push(
      infoGroup(
        null,
        h('button', { class: 'info-action community-link', onclick: () => openCommunity(info.community.id) }, icon('community'), h('span', { class: 'info-body' }, h('span', { class: 'info-text' }, info.community.title || t('community')), h('span', { class: 'info-sub' }, t('community')))),
      ),
    );
  }
  const gs = info.groupSettings;
  // Ankündigungen einer MeshUp-Community: weder „nur Admins senden“ (immer an) noch die Info-Sperre – ab Stufe 56 aber
  // „Gruppenanrufe“ (canCalls, MeshUp-Gruppen); ohne alles gar keine Gruppe.
  const callsToggle = gs?.canCalls === true && canUse('groupCalls');
  if (gs?.canChange && canUse('communities') && (gs.canAnnounce !== false || gs.canLock !== false || callsToggle)) {
    const set = async (key, value) => {
      try {
        await communityRpc({ action: 'settings', chat: c.id, [key]: value });
      } catch (e) {
        toast(t('community_setting_failed', { reason: errorText(e) }));
      }
      reloadInfo(c.id);
    };
    out.push(
      infoGroup(
        t('community_settings'),
        // Die Ankündigungsgruppe ist immer „nur Admins“ (canAnnounce false).
        gs.canAnnounce !== false ? setToggle({ title: t('community_setting_announce'), sub: t('community_setting_announce_sub'), checked: !!gs.announce, cls: 'community-announce', onChange: (v) => set('announce', v) }) : null,
        // MeshUp-Gruppen kennen „nur Admins ändern die Info“ nicht (canLock: false).
        gs.canLock !== false ? setToggle({ title: t('community_setting_locked'), sub: t('community_setting_locked_sub'), checked: !!gs.locked, cls: 'community-locked', onChange: (v) => set('locked', v) }) : null,
        // Gruppenanrufe ein/aus (Stufe 56, MeshUp-Gruppen; in Ankündigungsgruppen zunächst aus) – aus gilt auch für Admins.
        callsToggle ? setToggle({ title: t('group_calls_title'), sub: t('group_calls_sub'), checked: gs.calls !== false, cls: 'group-calls', onChange: (v) => set('calls', v) }) : null,
      ),
    );
  }
  // Gruppenanrufe aus (Stufe 56): Wer sie nicht schalten darf, sieht es hier statt nur am fehlenden Knopf.
  const togglesShown = !!gs?.canChange && canUse('communities') && callsToggle;
  if (!togglesShown && canUse('groupCalls') && (groupCallsOff(c) || gs?.calls === false)) {
    out.push(infoGroup(null, h('div', { class: 'group-calls-off' }, infoLine('call', t('group_calls_title'), t('group_calls_off_by_admins')))));
  }
  // infoGroup liefert je Gruppe [Titel, Karte] – h() macht nur eine Ebene flach.
  return out.flat();
}
