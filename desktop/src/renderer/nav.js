'use strict';
/* global MeshFeed, releaseFiles, S, h, icon, t, api, avatar, toast, errorText, canUse, lockTitle, isDark, closeFloating, renderSidebar, renderConversation, openChat,
   chatTime, shortIdText, placeNear, menuButton, openAvatarViewer, openRelinkDialog, confirmUnlink, themeChoice, setTheme, netBadge,
   startCall, groupCallDialog, groupCallsOff, callBusy, callsAvailable, toggledShut, dialog, MeshEmoticons, MeshAudioDevices, MeshChatList,
   COMM, showCommunities, communitiesSidebar, openCommunityInvites, MeshProxyUi, FEED, showFeed */

/*
 * Leiste links wie die Navigationsleiste der App bzw. von WhatsApp Web: Chats, Status, Feed (feed.js), Anrufe und Communitys (communities.js), unten Einstellungen
 * und das eigene Profil. Jeder Bereich zeigt seine Liste in der Seitenleiste (S.sideMode); „Neuer Chat“ und „Markierte“
 * gehören zu den Chats. Unter 720 px Breite wird die Leiste zur Leiste unten (style.css), solange kein Chat offen ist.
 *
 * Hier außerdem die Bereiche selbst:
 *   - Anrufe: die Anrufliste vom Handy (Stufe 16, Anfrage „calls“ und Ereignis „calls“), Zähler für neue verpasste.
 *   - Einstellungen: was dieser Computer bzw. Browser selbst einstellt (Design, Benachrichtigungen, Audiogeräte …),
 *     dazu das verknüpfte Handy, Tastaturkürzel und Hilfe. Das Design (System, Hell, Dunkel) steht als eigener Punkt
 *     oben – bis 2026-10 lag es unter „Chats“, wie bei WhatsApp Web, und wurde dort nicht gefunden. Andere Teile hängen eigene Zeilen über das Ereignis
 *     „meshup-settings“ ein (motion.js, emoticons.js, update.js, desktopentry.js – im Menü ⋮ stehen sie nicht mehr).
 *   - Profil: Name, Info und Profilbild – geändert auf dem Handy (Stufe 16, Anfrage „profileSet“).
 */

/** Zu welchem Bereich der Leiste eine Ansicht der Seitenleiste gehört. */
const SECTION_OF = { chats: 'chats', contacts: 'chats', starred: 'chats', archived: 'chats', listEdit: 'chats', status: 'status', feed: 'feed', calls: 'calls', communities: 'communities', settings: 'settings', profile: 'profile' };

function currentSection() {
  return SECTION_OF[S.sideMode] || 'chats';
}

// ------------------------------------------------------------------ Leiste

/** Leiste nur neu bauen, wenn sich etwas an ihr ändert – sie kam mit jeder Chatliste vom Handy (bis zu fünf je Sekunde). */
function refreshRail() {
  const rail = document.getElementById('rail');
  if (!rail) return;
  const st = S.app || {};
  const me = S.profile;
  const sig = JSON.stringify([
    currentSection(),
    MeshChatList.railUnread(S.chats),
    (S.stories || []).some((a) => !a.mine && a.unseen && !a.muted),
    !!st.connected,
    lockTitle('status', t('status')),
    lockTitle('callLog', t('calls')),
    lockTitle('communities', t('communities')),
    lockTitle('feed', t('feed_title')),
    canUse('feed'),
    MeshFeed.freshCount(FEED.fresh),
    canUse('status'),
    canUse('callLog'),
    canUse('communities'),
    missedCalls(),
    openCommunityInvites(),
    me?.avatarId ?? null,
    me?.name ?? null,
    me?.key ?? null,
    st.phone?.name ?? null,
    isDark(),
  ]);
  if (rail._sig === sig && rail.childElementCount) return;
  rail._sig = sig;
  rail.replaceChildren(...railItems());
}

function railItems() {
  const st = S.app || {};
  const section = currentSection();
  // Wie der Zähler am Tab „Chats“ der App: Chats mit Ungelesenem (stumme und archivierte zählen nicht, chatlist.js).
  const unread = MeshChatList.railUnread(S.chats);
  const newStatus = (S.stories || []).some((a) => !a.mine && a.unseen && !a.muted);
  const btn = (key, iconName, label, { badge = 0, dot = false, disabled = false, title = label, face = null } = {}) =>
    h(
      'button',
      {
        class: `rail-btn${section === key ? ' on' : ''}`,
        'data-section': key,
        title,
        'aria-label': label,
        'aria-current': section === key ? 'page' : null,
        disabled,
        onclick: () => showSection(key),
      },
      h('span', { class: 'rail-pill' }, face || icon(iconName)),
      h('span', { class: 'rail-label' }, label),
      badge > 0 ? h('span', { class: 'rail-badge' }, badge > 99 ? '99+' : String(badge)) : dot ? h('span', { class: 'rail-badge dot' }) : null,
    );
  const me = S.profile;
  return [
    btn('chats', 'chat', t('chats'), { badge: unread }),
    btn('status', 'status', t('status'), { dot: newStatus, disabled: !st.connected || !canUse('status'), title: lockTitle('status', t('status')) }),
    // Stufe 62: Feed (feed.js) – wie in der App neben dem Status; Zahl neuer Beiträge seit dem letzten Blick („Feed (3)“).
    btn('feed', 'feed', t('feed_title'), { badge: section !== 'feed' ? MeshFeed.freshCount(FEED.fresh) : 0, disabled: !st.connected || !canUse('feed'), title: lockTitle('feed', t('feed_title')) }),
    btn('calls', 'call', t('calls'), { badge: missedCalls(), disabled: !st.connected || !canUse('callLog'), title: lockTitle('callLog', t('calls')) }),
    // Stufe 46: Communitys (communities.js) – zuerst die der Netze über die Bridge.
    // Stufe 51: Zahl offener Einladungen zu Communitys (wie am Reiter der App).
    btn('communities', 'community', t('communities'), { badge: openCommunityInvites(), disabled: !st.connected || !canUse('communities'), title: lockTitle('communities', t('communities')) }),
    h('div', { class: 'rail-space' }),
    btn('settings', 'settings', t('settings')),
    btn('profile', 'person', t('profile'), { face: avatar(me?.avatarId, 30, me?.name || st.phone?.name, me?.key) }),
  ];
}

/** Bereich wechseln. Ein offener Chat bleibt rechts offen (wie bei WhatsApp Web); ohne Chat zeigt rechts der Bereich sich. */
function showSection(key) {
  closeFloating();
  if (key === 'status') {
    // showStatus (panels.js) lädt die Status frisch vom Handy.
    showStatus();
  } else if (key === 'feed') {
    // Aus der Leiste immer erst die Zeitleiste (feed.js).
    showFeed();
  } else if (key === 'calls') {
    showCalls();
  } else if (key === 'communities') {
    // Aus der Leiste immer erst die Übersicht (communities.js).
    COMM.page = null;
    showCommunities();
  } else {
    if (key === 'settings') S.settingsPage = null;
    if (key === 'profile') S.profileEdit = null;
    S.sideMode = key;
    renderSidebar();
  }
  if (!S.open) renderConversation();
}

/** Kopf eines Bereichs: Titel, rechts dessen Knöpfe – ohne Zurück-Pfeil (die Leiste führt zurück). */
function sectionHead(title, ...actions) {
  return h('div', { class: 'side-head' }, h('h2', {}, title), ...actions);
}

/** Kopf einer Unterseite mit Zurück-Pfeil. */
function subHead(title, onBack) {
  return h('div', { class: 'side-head sub' }, h('button', { class: 'icon-btn', title: t('back'), 'aria-label': t('back'), onclick: onBack }, icon('back')), h('h2', {}, title));
}

/** Seitenleiste der Bereiche aus dieser Datei (renderSidebar in app.js). */
function navSidebar() {
  if (S.sideMode === 'calls') return callsSidebar();
  if (S.sideMode === 'communities') return communitiesSidebar();
  if (S.sideMode === 'profile') return profileSidebar();
  return settingsSidebar();
}

/** Rechts, solange kein Chat offen ist: wie bei WhatsApp Web je Bereich ein eigenes Bild (null = Willkommen). */
function sectionWelcome() {
  const section = currentSection();
  const card = (iconName, title, text, lock) =>
    h('div', { class: 'welcome section-welcome' }, h('div', {}, h('span', { class: 'welcome-icon' }, icon(iconName)), h('h1', {}, title), text ? h('p', {}, text) : null, lock ? h('div', { class: 'lock' }, icon('lock'), lock) : null));
  if (section === 'calls') return card('call', t('calls_welcome_title'), canUse('calls') ? t('calls_welcome_text') : t('calls_web_off'), t('calls_lock'));
  if (section === 'feed') return card('feed', t('feed_title'), t('feed_welcome_text'), null);
  if (section === 'communities') return card('community', t('communities_welcome_title'), t('communities_welcome_text'), null);
  if (section === 'settings') return card('settings', t('settings'), t('settings_welcome_text'), null);
  if (section === 'profile') return card('person', t('profile'), t('profile_name_hint'), t('welcome_lock'));
  return null;
}

// ------------------------------------------------------------------ Einstellungen

/** Was dieser Computer bzw. Browser zu Benachrichtigungen einstellt (gemerkt wie das Design). */
function notifyPrefs() {
  try {
    const v = JSON.parse(localStorage.getItem('notify') || '{}');
    return { messages: v.messages !== false, preview: v.preview !== false };
  } catch {
    return { messages: true, preview: true };
  }
}

function setNotifyPref(key, value) {
  const prefs = { ...notifyPrefs(), [key]: value };
  try {
    localStorage.setItem('notify', JSON.stringify(prefs));
  } catch {
    // nur für diese Sitzung – dann gilt beim nächsten Start wieder „an“
  }
  renderSidebar();
}

function openSettingsPage(page) {
  if (page !== 'audio') MeshAudioDevices.stopTest();
  S.settingsPage = page;
  renderSidebar();
}

/** Zeile mit Symbol, Titel und Unterzeile, die etwas öffnet. */
function setRow({ iconName = null, title, sub = null, onClick, chevron = true, danger = false, disabled = false, hint = null }) {
  return h(
    'button',
    { class: `set-row${danger ? ' danger' : ''}`, disabled, title: hint, onclick: onClick, 'data-icon': iconName },
    iconName ? icon(iconName, 'set-icon') : null,
    h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, title), sub ? h('span', { class: 'set-sub' }, sub) : null),
    chevron ? icon('right', 'set-chev') : null,
  );
}

/** Schalter wie in der App. */
function setToggle({ title, sub = null, checked, disabled = false, hint = null, onChange, cls = '' }) {
  return h(
    'label',
    { class: `set-row set-toggle${disabled ? ' disabled' : ''}${cls ? ` ${cls}` : ''}`, title: hint },
    h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, title), sub ? h('span', { class: 'set-sub' }, sub) : null),
    h('input', { type: 'checkbox', class: 'switch', role: 'switch', checked, disabled, onchange: (e) => onChange(e.target.checked) }),
  );
}

/** Angabe: Titel klein, Wert darunter, rechts wahlweise ein Knopf. */
function setInfo(title, value, extra = null) {
  return h('div', { class: 'set-row set-info' }, h('span', { class: 'set-text' }, h('span', { class: 'set-sub' }, title), h('span', { class: 'set-title' }, value)), extra);
}

/** Auswahl aus mehreren (Design): Optionsfelder untereinander. */
function setChoice(name, value, options, onChange) {
  return h(
    'div',
    { class: 'set-choice', role: 'radiogroup' },
    options.map(([key, label]) =>
      h('label', { class: 'set-row radio' }, h('input', { type: 'radio', name, value: key, checked: key === value, onchange: () => onChange(key) }), h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, label))),
    ),
  );
}

/**
 * Zeilen anderer Teile für eine Seite der Einstellungen. Wer etwas beitragen will, hört auf „meshup-settings“ und ruft
 * detail.add({ kind: 'toggle', title, sub, checked, disabled, hint, onChange } | { kind: 'button', title, sub, onClick }
 * | { kind: 'info', title, value }) – so kennt diese Datei motion.js, update.js & Co. nicht. detail.probe: Es wird nur
 * nachgesehen, ob es für die Seite etwas gibt (Zeile „Allgemein“ in der Liste) – nichts nachladen.
 */
function settingsExtras(page) {
  const rows = [];
  document.dispatchEvent(new CustomEvent('meshup-settings', { detail: { page, add: (row) => rows.push(row), probe: false } }));
  return rows.map((r) => {
    if (r.kind === 'toggle') {
      return setToggle({
        title: r.title,
        sub: r.sub,
        checked: !!r.checked,
        disabled: !!r.disabled,
        hint: r.hint,
        cls: r.cls || '',
        // Manches speichert erst asynchron (App-Menü): danach neu zeichnen, sonst spränge der Schalter kurz zurück.
        onChange: (v) => Promise.resolve(r.onChange(v)).finally(() => renderSidebar()),
      });
    }
    if (r.kind === 'button') return setRow({ iconName: r.iconName || null, title: r.title, sub: r.sub, onClick: r.onClick, chevron: false, disabled: !!r.disabled });
    return setInfo(r.title, r.value);
  });
}

/** Trägt jemand etwas zu dieser Seite bei? (probe: nur zählen, nichts nachladen) */
function hasSettingsExtras(page) {
  let found = false;
  document.dispatchEvent(new CustomEvent('meshup-settings', { detail: { page, add: () => (found = true), probe: true } }));
  return found;
}

function settingsSidebar() {
  if (S.settingsPage) return settingsPageEls(S.settingsPage);
  const me = S.profile;
  const st = S.app;
  return [
    sectionHead(t('settings')),
    h(
      'div',
      { class: 'chat-list settings-list' },
      h(
        'button',
        { class: 'set-profile', onclick: () => showSection('profile') },
        avatar(me?.avatarId, 64, me?.name || st.phone?.name, me?.key),
        h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, me?.name || t('profile')), h('span', { class: 'set-sub' }, me?.about || '')),
      ),
      h('div', { class: 'set-sep' }),
      // Nur am Computer: Autostart, App-Menü (autostart.js, desktopentry.js).
      hasSettingsExtras('general') ? setRow({ iconName: 'laptop', title: t('settings_general'), sub: t('settings_general_sub'), onClick: () => openSettingsPage('general') }) : null,
      setRow({ iconName: 'palette', title: t('theme'), sub: t(`theme_${themeChoice}`), onClick: () => openSettingsPage('design') }),
      setRow({ iconName: 'chat', title: t('chats'), sub: t('settings_chats_sub'), onClick: () => openSettingsPage('chats') }),
      setRow({ iconName: 'bell', title: t('settings_notifications'), sub: t('settings_notifications_sub'), onClick: () => openSettingsPage('notifications') }),
      setRow({ iconName: 'volume', title: t('settings_audio'), sub: t('settings_audio_sub'), onClick: () => openSettingsPage('audio') }),
      // KI-Assistent und eigene Abwesenheit (Stufe 69, assistant.js) – mit älterem Handy gibt es sie hier nicht.
      MeshAssistant.settingsRow(),
      MeshAssistant.awayRow(),
      setRow({ iconName: 'phone', title: t('settings_phone'), sub: `${st.phone?.name || t('phone')} · ${st.connected ? t('connected') : t('not_connected')}`, onClick: () => openSettingsPage('phone') }),
      // Verbundene Netze (Stufe 27, netlogin.js): nur mit gekoppelter Bridge – sonst unauffällig nichts.
      typeof MeshNetLogin !== 'undefined' ? MeshNetLogin.settingsRow() : null,
      // Proxy (proxy.js): nur am Computer – im Browser gibt es ihn nicht.
      typeof MeshProxyUi !== 'undefined' && MeshProxyUi ? MeshProxyUi.settingsRow() : null,
      setRow({ iconName: 'keyboard', title: t('settings_shortcuts'), onClick: () => openSettingsPage('shortcuts') }),
      setRow({ iconName: 'help', title: t('settings_help'), sub: t('settings_help_sub'), onClick: () => openSettingsPage('help') }),
      h('div', { class: 'set-sep' }),
      setRow({ iconName: 'logout', title: t(st.web ? 'web_logout' : 'unlink'), danger: true, chevron: false, onClick: () => confirmUnlink() }),
    ),
  ];
}

const SETTINGS_TITLES = { assistant: 'assistant_title', away: 'away_title', networks: 'settings_networks', proxy: 'proxy_title', general: 'settings_general', design: 'theme', chats: 'chats', notifications: 'settings_notifications', audio: 'settings_audio', phone: 'settings_phone', shortcuts: 'settings_shortcuts', help: 'settings_help' };

function settingsPageEls(page) {
  const back = () => openSettingsPage(null);
  const body = page === 'assistant' ? MeshAssistant.page() : page === 'away' ? MeshAssistant.awayPage() : page === 'networks' && typeof MeshNetLogin !== 'undefined' ? MeshNetLogin.page() : page === 'proxy' && typeof MeshProxyUi !== 'undefined' && MeshProxyUi ? MeshProxyUi.page() : page === 'general' ? settingsExtras('general') : page === 'design' ? designSettings() : page === 'chats' ? chatSettings() : page === 'notifications' ? notifySettings() : page === 'audio' ? audioSettings() : page === 'phone' ? phoneSettings() : page === 'shortcuts' ? shortcutList() : helpSettings();
  return [subHead(t(SETTINGS_TITLES[page] || 'settings'), back), h('div', { class: 'chat-list settings-list', 'data-page': page }, body)];
}

/** Design: wie das System, hell oder dunkel – gilt sofort, gemerkt auf diesem Computer bzw. in diesem Browser. */
function designSettings() {
  return [
    h('p', { class: 'profile-hint audio-hint' }, t('theme_hint')),
    // setTheme zeichnet alles neu (Farben hängen am Design) – auch diese Seite.
    setChoice('theme', themeChoice, [['system', t('theme_system')], ['light', t('theme_light')], ['dark', t('theme_dark')]], (v) => setTheme(v)),
  ];
}

function chatSettings() {
  return [h('div', { class: 'list-label' }, t('chat_settings')), ...settingsExtras('chats')];
}

function notifySettings() {
  const prefs = notifyPrefs();
  const rows = [
    setToggle({ title: t('notify_messages'), sub: t('notify_messages_hint'), checked: prefs.messages, onChange: (v) => setNotifyPref('messages', v) }),
    setToggle({ title: t('notify_preview'), sub: t('notify_preview_hint'), checked: prefs.preview, disabled: !prefs.messages, onChange: (v) => setNotifyPref('preview', v) }),
  ];
  // Im Browser entscheidet zusätzlich die Erlaubnis der Seite.
  if (S.app.web) {
    const N = typeof Notification === 'function' ? Notification : null;
    const perm = N ? N.permission : 'missing';
    const ask = perm === 'default' ? h('button', { class: 'pill', onclick: () => N.requestPermission().finally(() => renderSidebar()) }, t('notify_browser_ask')) : null;
    rows.push(setInfo(t('notify_browser'), t(`notify_browser_${perm}`), ask));
  }
  return [...rows, ...settingsExtras('notifications')];
}

/** Seite „Audio“ offen? Dann zeichnet eine neue Geräteliste (angesteckt, abgezogen, Erlaubnis) sie neu. */
function audioPageOpen() {
  // Geräte können sich schon melden, bevor app.js (und damit S) geladen ist.
  return typeof S !== 'undefined' && S.sideMode === 'settings' && S.settingsPage === 'audio';
}

MeshAudioDevices.onChange(() => {
  if (audioPageOpen()) renderSidebar();
});

/**
 * Aufnahme- und Wiedergabegerät (audiodevices.js) – gilt für Sprachnachrichten, Anrufe, Videos, Musik und Status.
 * Wie in den Einstellungen von Discord bzw. Teams: Auswahl je Richtung, darunter ein Test (Pegel bzw. Testton).
 * Ein gewähltes Gerät, das gerade fehlt, bleibt als „nicht angeschlossen“ ausgewählt.
 */
function audioSettings() {
  const A = MeshAudioDevices;
  const st = A.state();
  if (!st.known) A.refresh();
  const options = (side, unnamed) => {
    const opts = [['', side.defaultLabel ? t('audio_default_named', { name: side.defaultLabel }) : t('audio_default')]];
    side.list.forEach((d, i) => opts.push([d.id, d.label || t(unnamed, { n: i + 1 })]));
    // Gemerkt, aber nicht da: weiter ausgewählt zeigen (kommt das Gerät zurück, gilt es wieder).
    if (side.pref && !side.current && !st.blind) opts.push([side.pref.id || side.pref.label, t('audio_missing', { name: side.pref.label || t(unnamed, { n: 1 }) })]);
    return opts;
  };
  const selected = (side) => (side.current || (side.pref && !st.blind ? side.pref.id || side.pref.label : ''));
  const choose = (dir, side) => (key) => {
    if (!key) return A.setDevice(dir, null);
    const d = side.list.find((x) => x.id === key);
    if (d) A.setDevice(dir, d);
  };
  const rows = [h('p', { class: 'profile-hint audio-hint' }, t('audio_hint'))];
  if (st.blind) {
    rows.push(
      setInfo(
        t('audio_devices'),
        t('audio_blind'),
        h('button', { class: 'pill', onclick: () => A.unlock().catch(() => toast(t('mic_denied'))) }, t('audio_unlock')),
      ),
    );
    return rows;
  }
  rows.push(
    h('div', { class: 'list-label' }, t('audio_input')),
    setChoice('audio-in', selected(st.input), options(st.input, 'audio_unnamed_input'), choose('input', st.input)),
    h(
      'div',
      { class: 'set-row audio-test' },
      h(
        'button',
        {
          class: 'pill',
          onclick: () => {
            if (A.testing) return A.stopTest();
            A.testInput((level) => {
              const bar = document.getElementById('audio-meter-bar');
              if (!bar) return false;
              bar.style.transform = `scaleX(${level.toFixed(3)})`;
              return true;
            })
              .then(() => renderSidebar())
              .catch(() => toast(t('mic_denied')));
          },
        },
        icon('mic'),
        A.testing ? t('audio_test_mic_stop') : t('audio_test_mic'),
      ),
      h('span', { class: `audio-meter${A.testing ? ' on' : ''}`, role: 'meter', 'aria-label': t('audio_test_mic_hint'), 'aria-valuemin': '0', 'aria-valuemax': '1' }, h('i', { id: 'audio-meter-bar' })),
    ),
    h('div', { class: 'list-label' }, t('audio_output')),
  );
  if (!st.canOutput && !st.canContextOutput) {
    rows.push(setInfo(t('audio_output'), t('audio_output_unsupported')));
    return rows;
  }
  rows.push(
    setChoice('audio-out', selected(st.output), options(st.output, 'audio_unnamed_output'), choose('output', st.output)),
    !st.canContextOutput ? h('p', { class: 'profile-hint' }, t('audio_calls_default')) : null,
    h(
      'div',
      { class: 'set-row audio-test' },
      h('button', { class: 'pill', onclick: () => A.testOutput().catch((e) => toast(errorText(e))) }, icon('volume'), t('audio_test_out')),
    ),
  );
  return rows;
}

function phoneSettings() {
  const st = S.app;
  const state = st.connected ? t('connected') : t('not_connected');
  return [
    setInfo(t('phone_name'), st.phone?.name || t('phone')),
    setInfo(t('phone_state'), state),
    st.phoneVersion ? setInfo(t('version_label'), st.phoneVersion) : null,
    setInfo(t('this_device'), st.name || ''),
    st.web ? setInfo(t('web_address'), t('web_origin_short', { origin: st.origin || '', node: st.relay?.label || '' })) : null,
    h('div', { class: 'set-sep' }),
    setRow({ iconName: 'phone', title: t('relink'), chevron: false, onClick: () => openRelinkDialog() }),
    setRow({ iconName: 'logout', title: t(st.web ? 'web_logout' : 'unlink'), danger: true, chevron: false, onClick: () => confirmUnlink() }),
    ...settingsExtras('phone'),
  ];
}

function shortcutList() {
  const mod = /Mac/.test(navigator.platform) ? '⌘' : t('key_ctrl');
  const keys = (...k) => h('span', { class: 'kbd-keys' }, k.map((x) => h('kbd', {}, x)));
  const row = (label, ...k) => h('div', { class: 'set-row set-shortcut' }, h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, label)), keys(...k));
  return [
    row(t('sc_search'), mod, 'F'),
    row(t('sc_escape'), 'Esc'),
    row(t('sc_send'), 'Enter'),
    row(t('sc_newline'), t('key_shift'), 'Enter'),
    row(t('sc_edit_last'), '↑'),
    row(t('sc_paste'), mod, 'V'),
    row(t('sc_bold'), mod, 'B'),
    row(t('sc_italic'), mod, 'I'),
    row(t('sc_strike'), mod, t('key_shift'), 'X'),
    row(t('sc_mono'), mod, t('key_shift'), 'M'),
    row(t('sc_video'), 'K', '← →', 'M', 'F'),
    row(t('sc_viewer'), '←', '→'),
  ];
}

function helpSettings() {
  const st = S.app;
  return [
    st.version ? setInfo(t('version_label'), st.version) : null,
    ...settingsExtras('help'),
    setRow({ iconName: 'open', title: t('website'), sub: 'meshup.3xd.eu', chevron: false, onClick: () => api.openExternal('https://meshup.3xd.eu/') }),
    setInfo(t('licence'), 'AGPL-3.0-or-later'),
  ];
}

// ------------------------------------------------------------------ Profil

/** Profil wie in der App (Einstellungen → Profil): großes Bild, Name und Info zum Bearbeiten, darunter die MeshUp-ID. */
function profileSidebar() {
  const me = S.profile;
  const st = S.app;
  const editable = !!st.connected && canUse('profileEdit');
  const note = !st.connected ? t('profile_offline') : !canUse('profileEdit') ? lockTitle('profileEdit', t('photo_change')) : null;
  return [
    sectionHead(t('profile')),
    h(
      'div',
      { class: 'chat-list profile-page' },
      h(
        'div',
        { class: 'profile-photo' },
        h(
          'button',
          {
            class: `profile-avatar${editable ? ' editable' : ''}`,
            title: editable ? t('photo_change') : me?.avatarId ? t('photo_view') : null,
            onclick: (e) => {
              e.stopPropagation();
              if (editable) profilePhotoMenu(e.currentTarget);
              else if (me?.avatarId) openAvatarViewer(me.avatarId, me.name);
            },
          },
          avatar(me?.avatarId, 200, me?.name || st.phone?.name, me?.key),
          editable ? h('span', { class: 'profile-avatar-hover' }, icon('camera'), h('span', {}, t('photo_change'))) : null,
        ),
      ),
      profileField('name', t('profile_name'), me?.name || '', 64, editable),
      h('p', { class: 'profile-hint' }, t('profile_name_hint')),
      profileField('about', t('profile_about'), me?.about || '', 140, editable),
      me?.shortId
        ? setInfo(
            t('profile_id'),
            shortIdText(me.shortId),
            h('button', { class: 'icon-btn', title: t('copy'), 'aria-label': t('copy'), onclick: () => api.copyText(shortIdText(me.shortId)).then(() => toast(t('id_copied'))).catch((e) => toast(errorText(e))) }, icon('copy')),
          )
        : null,
      note ? h('p', { class: 'profile-hint' }, note) : null,
    ),
  ];
}

/** Name oder Info: angezeigt mit Stift; beim Bearbeiten ein Feld mit Häkchen (Enter speichert, Escape bricht ab). */
function profileField(key, label, value, max, editable) {
  const editing = S.profileEdit === key;
  if (!editing) {
    return h(
      'div',
      { class: 'profile-field' },
      h('div', { class: 'profile-label' }, label),
      h('div', { class: 'profile-value' }, h('span', {}, value || '—'), editable ? h('button', { class: 'icon-btn', title: t('edit'), 'aria-label': `${label}: ${t('edit')}`, onclick: () => { S.profileEdit = key; renderSidebar(); document.querySelector('.profile-field.editing input')?.focus(); } }, icon('edit')) : null),
    );
  }
  const input = h('input', { type: 'text', class: 'profile-input', maxlength: String(max), value, 'aria-label': label });
  const count = h('span', { class: 'profile-count' }, String(max - value.length));
  MeshEmoticons.attach(input);
  const cancel = () => {
    S.profileEdit = null;
    renderSidebar();
  };
  const save = async () => {
    const next = MeshEmoticons.finishField(input).trim();
    if (key === 'name' && !next) {
      toast(t('profile_name_empty'));
      return;
    }
    if (next === value) return cancel();
    input.disabled = true;
    try {
      await api.rpc('profileSet', { [key]: next });
      S.profile = { ...S.profile, [key]: next };
      S.profileEdit = null;
      toast(t('profile_saved'));
      renderSidebar();
    } catch (e) {
      input.disabled = false;
      toast(errorText(e));
    }
  };
  input.addEventListener('input', () => (count.textContent = String(max - input.value.length)));
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      save();
    } else if (e.key === 'Escape') {
      // Escape gilt hier dem Feld, nicht dem Fenster (app.js schlösse sonst den Chat).
      e.stopPropagation();
      cancel();
    }
  });
  return h(
    'div',
    { class: 'profile-field editing' },
    h('div', { class: 'profile-label' }, label),
    h('div', { class: 'profile-value' }, input, count, h('button', { class: 'icon-btn', title: t('save'), 'aria-label': t('save'), onclick: save }, icon('check'))),
  );
}

function profilePhotoMenu(anchor) {
  if (toggledShut('.menu.profile-photo-menu')) return;
  const me = S.profile;
  const menu = h(
    'div',
    { class: 'menu with-icons profile-photo-menu' },
    me?.avatarId ? menuButton(t('photo_view'), 'eye', () => openAvatarViewer(me.avatarId, me.name)) : null,
    menuButton(t('photo_upload'), 'image', () => pickProfilePhoto()),
    me?.avatarId ? menuButton(t('photo_remove'), 'delete', () => removeProfilePhoto(), true) : null,
  );
  placeNear(menu, anchor, false);
}

async function pickProfilePhoto() {
  try {
    const file = (await api.pickFiles({ media: true })).find((f) => /^image\//.test(f.mime));
    if (file) profilePhotoDialog(file);
  } catch (e) {
    toast(errorText(e));
  }
}

/** Vorschau rund wie später überall; das Handy schneidet es wie in der App quadratisch zu. */
function profilePhotoDialog(file) {
  const apply = h('button', { class: 'primary' }, t('photo_apply'));
  const close = () => {
    overlay.remove();
    releaseFiles([file]);
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && close() },
    h(
      'div',
      { class: 'dialog photo-dialog', role: 'dialog' },
      h('h3', {}, t('photo_preview_title')),
      h('div', { class: 'photo-preview' }, h('img', { src: file.url, alt: '' })),
      h('p', {}, t('photo_preview_hint')),
      h('div', { class: 'buttons' }, h('button', { onclick: close }, t('cancel')), apply),
    ),
  );
  overlay.requestClose = close;
  apply.onclick = async () => {
    apply.disabled = true;
    try {
      await api.setProfilePhoto({ token: file.token, bytes: file.bytes, name: file.name });
      close();
      toast(t('profile_saved'));
    } catch (e) {
      apply.disabled = false;
      toast(errorText(e));
    }
  };
  document.body.append(overlay);
}

async function removeProfilePhoto() {
  try {
    await api.rpc('profileSet', { avatarRemove: true });
    S.profile = { ...S.profile, avatarId: null };
    renderSidebar();
    toast(t('profile_saved'));
  } catch (e) {
    toast(errorText(e));
  }
}

// ------------------------------------------------------------------ Anrufe

async function showCalls() {
  closeFloating();
  S.sideMode = 'calls';
  renderSidebar();
  await loadCalls();
}

/** Anrufliste vom Handy holen; quiet: beim Verbinden im Hintergrund (für den Zähler), ohne Hinweis bei Fehlern. */
async function loadCalls(quiet = false) {
  if (!S.app?.connected || !canUse('callLog')) return;
  try {
    S.calls = (await api.rpc('calls')).calls;
  } catch (e) {
    if (!quiet) toast(errorText(e));
    S.calls = S.calls || [];
  }
  onCallsChanged();
}

function onCallsEvent(calls) {
  S.calls = calls;
  onCallsChanged();
}

function onCallsChanged() {
  if (S.sideMode === 'calls') {
    markCallsSeen();
    renderSidebar();
  } else {
    refreshRail();
  }
}

/** Neue verpasste Anrufe seit dem letzten Blick in die Liste – Zahl an „Anrufe“ wie in der App. */
function missedCalls() {
  if (!Array.isArray(S.calls)) return 0;
  const seen = callsSeenAt();
  return S.calls.filter((c) => c.missed && !c.outgoing && c.time > seen).length;
}

function callsSeenAt() {
  try {
    return Number(localStorage.getItem('callsSeen')) || 0;
  } catch {
    return S.callsSeen || 0;
  }
}

function markCallsSeen() {
  const newest = Math.max(0, ...(S.calls || []).map((c) => c.time || 0));
  if (newest <= callsSeenAt()) return;
  S.callsSeen = newest;
  try {
    localStorage.setItem('callsSeen', String(newest));
  } catch {
    // nur für diese Sitzung
  }
}

/**
 * Aufeinanderfolgende Anrufe mit derselben Person in dieselbe Richtung (und gleich verpasst) am selben Tag fasst die
 * Liste wie die App zu einer Zeile mit Anzahl zusammen; ids sind alle Anrufe der Zeile (zum Löschen).
 */
function groupCalls(calls) {
  const out = [];
  const day = (ms) => new Date(ms).toDateString();
  for (const c of calls) {
    const last = out.at(-1);
    if (last && (last.chat || last.peerKey) === (c.chat || c.peerKey) && last.outgoing === c.outgoing && last.missed === c.missed && day(last.time) === day(c.time)) {
      last.count++;
      last.ids.push(c.id);
    } else {
      out.push({ ...c, count: 1, ids: [c.id] });
    }
  }
  return out;
}

/** Anrufe aus der Liste löschen (Stufe 37) – nur die Liste; die neue kommt mit dem Ereignis „calls“. */
async function deleteCalls(args) {
  try {
    await api.rpc('callsDelete', args);
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Rechtsklick auf einen Anruf bzw. der Pfeil ⌄ in seiner Zeile (wie in der Chatliste): „Aus Anrufliste löschen“ – eine
 * Zeile „(3)“ mit allen drei Anrufen. Ein zweiter Klick auf den Pfeil schließt das Menü nur.
 */
function callRowMenu(e, c) {
  e.preventDefault();
  e.stopPropagation();
  if (!canUse('callsDelete')) return;
  if (toggledShut('.menu.call-row-menu')) return;
  placeNear(h('div', { class: 'menu with-icons call-row-menu' }, menuButton(t('call_delete'), 'delete', () => deleteCalls({ ids: c.ids }), true)), e.currentTarget, false);
}

/** Pfeil ⌄ ganz rechts in der zweiten Zeile eines Anrufs – nur, wenn das Handy Löschen kann (Stufe 37). */
function callRowMenuButton(c) {
  if (!canUse('callsDelete')) return null;
  return h(
    'button',
    { class: 'row-menu', tabindex: '-1', title: t('call_delete'), 'aria-label': t('call_delete'), 'aria-haspopup': 'menu', onclick: (e) => callRowMenu(e, c) },
    icon('down'),
  );
}

/** ⋮ über der Liste: „Anrufliste löschen“ (mit Rückfrage). */
function callsMoreMenu(anchor) {
  if (toggledShut('.menu.calls-more-menu')) return;
  const clear = () =>
    dialog({ title: t('calls_clear_title'), text: t('calls_clear_text'), confirm: t('delete'), danger: true, onConfirm: () => deleteCalls({ all: true }) });
  placeNear(h('div', { class: 'menu with-icons calls-more-menu' }, menuButton(t('calls_clear'), 'delete', clear, true, 'callsDelete')), anchor, false);
}

function callsSidebar() {
  const list = S.calls;
  const more =
    Array.isArray(list) && list.length
      ? h('button', { class: 'icon-btn', title: t('menu'), 'aria-label': t('menu'), onclick: (e) => { e.stopPropagation(); callsMoreMenu(e.currentTarget); } }, icon('more'))
      : null;
  return [
    sectionHead(t('calls'), more),
    h(
      'div',
      { class: 'chat-list', id: 'call-list' },
      !Array.isArray(list)
        ? h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }))
        : list.length
          ? groupCalls(list).map(callRow)
          : h('div', { class: 'empty-list' }, t('calls_empty')),
    ),
  ];
}

function callRow(c) {
  const kind = c.missed ? t('call_missed_label') : c.status === 'declined' ? t('call_declined_label') : c.outgoing ? t('call_outgoing') : t('call_incoming');
  const dirIcon = c.missed ? (c.outgoing ? 'callMissedOut' : 'callMissed') : c.outgoing ? 'callMade' : 'callReceived';
  const chat = callChat(c);
  // Anrufe über MeshUp in MeshUp-Chats (keine Broadcast-Listen); Netz-Einzelchats nur, wenn das Handy sie anrufbar meldet
  // (canCall, Stufe 25) – dort nur Sprache.
  // Gruppen mit Gruppenanrufen aus (callsOff, Stufe 56): kein „Erneut anrufen“.
  const canCall = !!chat && (c.network ? netCallable(c) : callsAvailable()) && !callBusy() && !groupCallsOff(chat);
  const video = !c.network && !!c.video;
  const again = (e) => {
    e.stopPropagation();
    if (c.group) groupCallDialog(chat);
    else startCall(chat, video);
  };
  return h(
    'div',
    { class: `chat-row call-row${c.missed ? ' missed' : ''}`, role: 'button', tabindex: '0', onclick: () => openCallChat(c), oncontextmenu: (e) => callRowMenu(e, c) },
    avatar(c.avatarId, 49, c.title, c.group ? c.chat : c.peerKey || c.chat, !!c.group),
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, h('span', { class: 'title' }, c.title || ''), netBadge(c), h('span', { class: 'time' }, chatTime(c.time))),
      h(
        'div',
        { class: 'line' },
        h('span', { class: 'preview call-kind' }, icon(dirIcon), `${kind}${c.count > 1 ? ` (${c.count})` : ''}${c.sec > 0 ? ` · ${callLength(c.sec)}` : ''}`),
        callRowMenuButton(c),
      ),
    ),
    canCall
      ? h(
          'button',
          { class: 'icon-btn call-again', title: c.network ? t('call_start_net', { network: c.netLabel || c.network }) : t(video ? 'call_start_video' : c.group ? 'call_start_group' : 'call_start_voice'), onclick: again },
          icon(video ? 'video' : 'call'),
        )
      : null,
  );
}

function callLength(sec) {
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return m >= 60 ? `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`;
}

/** Der Chat zu einem Anruf – aus der Chatliste, sonst aus den Angaben der Anrufliste. */
function callChat(c) {
  if (!c.chat) return null;
  return (
    S.chats.find((x) => x.id === c.chat) || {
      id: c.chat,
      title: c.title,
      avatarId: c.avatarId,
      group: !!c.group,
      peerKey: c.peerKey,
      network: c.network,
      netLabel: c.netLabel,
      canCall: c.canCall,
    }
  );
}

function openCallChat(c) {
  if (!c.chat) return;
  S.sideMode = 'chats';
  renderSidebar();
  openChat(c.chat);
}
