'use strict';
/* global S, api, h, t, icon, avatar, toast, errorText, dialog, canUse, lockTitle, renderSidebar, renderConversation, openChat,
   chatTime, tickIcon, previewNodes, KIND, sectionHead, subHead, setToggle, placeNear, closeFloating, toggledShut, menuButton,
   pickContacts, overlayRoot, reloadInfo, infoGroup, infoLine, MeshCommunities */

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
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCommunities = api;
})(globalThis, () => {
  const SPACE = 'space';
  /** In der Übersicht je Community höchstens so viele Gruppen unter den Ankündigungen (wie WhatsApp Web). */
  const PREVIEW = 3;
  /** Längster Name einer MeshUp-Community (MeshCommunities.MAX_NAME). */
  const MESH_MAX_NAME = 64;

  const list = (x) => (Array.isArray(x) ? x : []);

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
    return Array.isArray(cmds) ? cmds.includes(cmd) : cmd !== 'community_join';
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
   * Handys) wie bisher „Nur Admins …“ bei sendLocked.
   */
  function writeNotice(c) {
    if (!c) return null;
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
    return JSON.stringify(writeNotice(c));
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
      .sort((a, b) => b.lastTime - a.lastTime || String(a.space.title || '').localeCompare(String(b.space.title || '')));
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
    const parts = list(spaces).map((s) => [s.id, s.title, s.avatarId, s.topic, s.selfAdmin, s.netCaps?.community, s.netCaps?.communityCmds, s.community]);
    const ids = new Set(list(spaces).map((s) => s.id));
    for (const c of list(chats)) {
      if (c?.parent && ids.has(c.parent)) parts.push([c.id, c.parent, c.title, c.avatarId, c.lastId, c.lastText, c.lastTime, c.lastStatus, c.unread, c.defaultSub]);
    }
    return JSON.stringify(parts);
  }

  return Object.freeze({ SPACE, PREVIEW, MESH_MAX_NAME, isSpace, isMesh, can, split, withSpaces, isAnnouncement, sendLocked, writeNotice, writeSignature, canManage, overview, block, entries, maxName, maxNameOf, length, cleanName, signature });
});

// ------------------------------------------------------------------ Oberfläche (nur im Fenster)

/** Stand der Leiste: offene Seite (page), Gruppen laut Bridge je Community, laufende Aktionen, Netze für „Neue Community“. */
const COMM = { page: null, groups: new Map(), busy: new Set(), networks: null, sig: '' };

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
}

/** Offen ist die Seite einer Community (Esc führt zurück zur Übersicht, app.js). */
function communityPageOpen() {
  return S.sideMode === 'communities' && !!COMM.page;
}

function openCommunity(id) {
  closeFloating();
  COMM.page = id;
  S.sideMode = 'communities';
  renderSidebar();
  loadCommunityGroups(id);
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

/** Seitenleiste des Bereichs: Übersicht bzw. die offene Community. */
function communitiesSidebar() {
  COMM.sig = MeshCommunities.signature(S.spaces, S.chats);
  if (COMM.page && S.spaces.some((s) => s.id === COMM.page)) return communityPageEls(COMM.page);
  COMM.page = null;
  const blocks = MeshCommunities.overview(S.spaces, S.chats);
  return [
    sectionHead(t('communities'), communityNewButton()),
    h('div', { class: 'chat-list settings-list community-list', id: 'community-list' }, blocks.length ? blocks.map(communityBlockEl) : communitiesEmptyEl()),
  ];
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

/** Eine Community der Übersicht als Gruppe (.info-card): Kopf, Ankündigungen, bis zu drei Gruppen, „Alle ansehen“. */
function communityBlockEl(b) {
  const open = () => openCommunity(b.space.id);
  return h(
    'div',
    { class: 'info-card community-card', 'data-community': b.space.id },
    h(
      'button',
      { class: 'community-head', onclick: open },
      communityAvatar(b.space, 48),
      h('span', { class: 'set-text' }, h('span', { class: 'set-title community-name' }, communityName(b.space)), h('span', { class: 'set-sub' }, t('community_subtitle', { count: b.count }))),
    ),
    b.announcements ? communityChatRow(b.announcements, { announcement: true }) : null,
    b.preview.map((c) => communityChatRow(c)),
    h('button', { class: 'community-all', onclick: open }, icon('right'), h('span', {}, t('community_view_all'))),
  );
}

/** Ein Chat der Community als Zeile: Megafon bzw. Gruppenbild, Name, letzte Nachricht, Zeit, Ungelesene; extra rechts. */
function communityChatRow(c, { announcement = false, extra = null } = {}) {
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
      h('div', { class: 'line' }, h('span', { class: 'title', title }, title), h('span', { class: 'time' }, c.lastKind != null ? chatTime(c.lastTime) : '')),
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
            mesh ? action('link', t('community_invite'), () => communityInviteDialog(space), !manage, ' community-invite') : null,
          )
        : null,
      space.selfAdmin && !manage ? h('p', { class: 'profile-hint' }, canUse('communities') ? t('community_manage_unavailable') : t('needs_update')) : null,
      h('div', { class: 'list-label' }, t('community_groups_section')),
      h('div', { class: 'info-card community-groups' }, list.map((e) => communityEntryRow(space, e, g, manage))),
      g?.loading ? h('p', { class: 'profile-hint community-loading' }, h('span', { class: 'spinner small' }), t('community_groups_loading')) : null,
      g?.error ? h('p', { class: 'profile-hint' }, t('community_groups_failed', { reason: g.error })) : null,
      mesh ? h('div', { class: 'info-card community-leave-card' }, action('back', t('community_leave'), () => communityLeaveDialog(space, b), !canUse('meshCommunities'), ' danger community-leave')) : null,
    ),
  ];
}

function communityEntryRow(space, e, g, manage) {
  if (e.chat) {
    const menu = manage && !e.announcement && MeshCommunities.can(space, 'community_unlink')
      ? h(
          'button',
          { class: 'row-menu community-row-menu', title: t('menu'), 'aria-label': t('menu'), 'aria-haspopup': 'menu', onclick: (ev) => { ev.stopPropagation(); communityGroupMenu(space, e.chat, ev.currentTarget); } },
          icon('down'),
        )
      : null;
    return communityChatRow(e.chat, { announcement: e.announcement, extra: menu });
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
    e.announcement ? announcementIcon(40) : avatar(null, 40, e.title, e.key, true),
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, h('span', { class: 'title' }, e.announcement ? t('community_announcements') : e.title || t('group'))),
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
 * „Nur Admins und Moderatoren …“, „Schreiben erst ab Stufe … – du hast …“ bzw. „Du darfst in diesem Chat nicht schreiben“ –
 * dieselben Texte wie in der App, in der Pille an der Stelle des Eingabefelds.
 */
function communityLockedBar(notice = { kind: 'admins' }) {
  return h('div', { class: 'net-blocked-bar static community-locked-bar', role: 'note', 'data-notice': notice.kind }, writeNoticeText(notice));
}

function writeNoticeText(notice) {
  switch (notice?.kind) {
    case 'moderators':
      return t('net_write_mods_only');
    case 'level':
      return t('net_write_level', { need: notice.need, own: notice.own });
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
  // Ankündigungen einer MeshUp-Community: weder „nur Admins senden“ (immer an) noch die Info-Sperre – dann gar keine Gruppe.
  if (gs?.canChange && canUse('communities') && (gs.canAnnounce !== false || gs.canLock !== false)) {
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
      ),
    );
  }
  // infoGroup liefert je Gruppe [Titel, Karte] – h() macht nur eine Ebene flach.
  return out.flat();
}
