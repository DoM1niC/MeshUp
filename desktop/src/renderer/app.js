'use strict';
/* global MeshTextFold, onLiveMapEvent, loadLiveMap, openMapView, openLiveMap, liveRunning, MeshLinks, MeshTextFormat, MeshI18n, MeshVoiceWave, callButtons, joinBanner, refreshCallHead, onCallMessage, onCallDisconnected, onCallSnapshot,
   callLayerOpen, minimizeCall, showStarred, starredSidebar, refreshStarred, applyChatExtras, renderPinBar, viewOnceEl, viewOnceElsewhereEl, netInviteEl, inviteLinkEl, MeshNetInvite, renderScheduledBar,
   openSendMenu, videoBox, sweepVideos, pauseVideos, MeshPhoneCompat, pollMessages, locationRequestEl, requestLiveLocation, canRequestLiveLocation, cardEl, cardPreview, openMessageInfo,
   musicEl, isAudioFile, pauseMusic, musicPreview, toggleEmojiPanel, openReactionPicker, attachEmojiSuggest, updateEmojiSuggest, hideEmojiSuggest, emojiUsed,
   MeshNotify, MeshMotion, pollEnded, pollStatus, schedulePollRender, locreqState, locreqUntil, scheduleLocreqRender, locreqConfirm,
   MeshEmoticons, chatRowMenuButton, onChatRowContextMenu, onChatRowMenuKey, MeshImageFile, callDuration, MeshNetCaps,
   videoNoteEl, sweepVideoNotes, MeshVideoNoteState, MeshMentions, attachMentionSuggest, setFieldMentions, fieldMentions, openMention, openSenderInfo, MeshAudioDevices,
   MeshMediaLoad, MeshLocalCap, MeshSessionPush, MeshPartial, MeshTimelineSync, MeshDelivery, MeshCustomEmoji, MeshCommunities, newCommunityDialog, communityPageOpen, closeCommunityPage, clearCommunitySearch, communitySearchInput, onCommunitiesChanged, communityLockedBar, isSticker, stickerEl, stickerPreview, stickersChanged, stickerPackEl,
   MeshThreads, threadActionFor, threadParams, threadRootNow, threadHeadEl, updateThreadHead, threadSummaryRow, threadSepEl, threadReplyCount,
   leaveThread, closeThread, loadThread, loadMoreThread, openThread, onThreadMessagesEvent, onMainMessagesInThread, markThreadRead,
   scheduleThreadList, refreshThreadBadge, threadListNow, threadsSupported, storyRingOf, storyKeyOf, storyAvatar, refreshStoryRings, loadStories,
   MeshReadMarks, infoTime, MeshChatList, openChatListMenu, newGroup, newBroadcast,
   chatListChip, chatFilterEntries, chatFiltersNow, canOrderNetChips, openFilterChipMenu, openAllChipMenu, newChatListChip, chatListEditSidebar, loadChatLists,
   onChatListsEvent, closeChatListEditor, openChatListEditor, clearSending, storyProgressLost, resumeFailedEdit, COMM,
   MeshAssistant, MeshFeed, feedSidebar, onFeedEvent, onFeedNotice, openFeedTarget, feedPageOpen, closeFeedPage, feedShareOf, feedShareEl, loadFeedFresh, FEED */

/*
 * Oberfläche von MeshUp am Computer. Alle Daten kommen per RPC vom Handy (window.meshup.rpc);
 * hier wird nur angezeigt und gesendet. Aufbau wie WhatsApp am Computer. Texte über t() aus
 * i18n.js (Englisch oder Deutsch, je nach Systemsprache).
 */

const api = window.meshup;
const { t, parts, locale: LOCALE } = MeshI18n;
const KIND = { TEXT: 0, IMAGE: 1, SYSTEM: 2, VOICE: 3, CALL: 4, FILE: 5, LOCATION: 6, POLL: 7, LOCATION_REQUEST: 8, CONTACT: 9, EVENT: 10 };
const STATUS = { PENDING: 0, SENT: 1, DELIVERED: 2, READ: 3, FAILED: 4 };
const PAGE = 80;
const QUICK = ['👍', '❤️', '😂', '😮', '😢', '🙏'];

// Farben wie in der App (Theme.kt), Auswahl über Java-hashCode – gleiche Farbe wie auf dem Handy.
const NAMES_LIGHT = ['#1f7aec', '#d62976', '#00a884', '#e26a00', '#8e44ad', '#009de2', '#c0392b', '#2e8b57'];
const NAMES_DARK = ['#53bdeb', '#ff72a1', '#25d366', '#ffa86f', '#c58af9', '#6bcbef', '#ff6b6b', '#7fd99b'];
const INITIALS_LIGHT = [['#ffe8d5', '#a35a1d'], ['#d7eefb', '#1a6ca0'], ['#ddf5e3', '#2e7d4f'], ['#eee2fb', '#7b47b8'], ['#d5f3f1', '#1f7a72'], ['#fce1ec', '#b23a6b'], ['#fde2e0', '#b33a33'], ['#fbf2cf', '#8a6d00']];
const INITIALS_DARK = [['#3e2d23', '#f2a65a'], ['#0f3349', '#53bdeb'], ['#1c3a2b', '#7fd99b'], ['#34254a', '#c58af9'], ['#123a3a', '#4fd1c5'], ['#3e1f2e', '#ff72a1'], ['#3f2020', '#ff8a80'], ['#3a3418', '#ffd54f']];
const darkMode = window.matchMedia('(prefers-color-scheme: dark)');

/**
 * Design wie in der App: „system“ (Standard), „light“ oder „dark“ – gewählt in den Einstellungen und hier gemerkt.
 * data-theme an <html> schaltet die Farben in style.css; ohne Attribut gilt das System.
 */
let themeChoice = storedTheme();
applyTheme();

function storedTheme() {
  try {
    const v = localStorage.getItem('theme');
    return v === 'light' || v === 'dark' ? v : 'system';
  } catch {
    return 'system';
  }
}

function applyTheme() {
  if (themeChoice === 'system') delete document.documentElement.dataset.theme;
  else document.documentElement.dataset.theme = themeChoice;
  // Am Computer folgen auch Dialoge des Systems und der Fensterhintergrund (titlebar.js, main.js).
  window.meshupWindow?.setTheme(themeChoice);
}

function isDark() {
  return themeChoice === 'dark' || (themeChoice === 'system' && darkMode.matches);
}

function setTheme(choice) {
  if (choice === themeChoice) return;
  themeChoice = choice;
  try {
    if (choice === 'system') localStorage.removeItem('theme');
    else localStorage.setItem('theme', choice);
  } catch {
    // nur für diese Sitzung
  }
  applyTheme();
  // Namens- und Initialenfarben hängen am Design: alles neu zeichnen.
  if (S.layout === 'main') renderMain();
}

const ICONS = {
  more: 'M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z',
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  send: 'M2.01 21 23 12 2.01 3 2 10l15 2-15 2z',
  emoji: 'M15.5 11a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm-7 0a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm3.49-9C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm0-4c-1.48 0-2.75-.81-3.45-2H6.88c.8 2.05 2.79 3.5 5.12 3.5s4.32-1.45 5.12-3.5h-1.67c-.69 1.19-1.97 2-3.45 2z',
  reply: 'M10 9V5l-7 7 7 7v-4.1c5 0 8.5 1.6 11 5.1-1-5-4-10-11-11z',
  close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  lock: 'M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z',
  check: 'M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  checks: 'M18 7l-1.41-1.41-6.34 6.34 1.41 1.41L18 7zm4.24-1.41L11.66 16.17 7.48 12l-1.41 1.41L11.66 19l12-12-1.42-1.41zM.41 13.41 6 19l1.41-1.41L1.83 12 .41 13.41z',
  clock: 'M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z',
  error: 'M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
  alert: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z',
  play: 'M8 5v14l11-7z',
  music: 'M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  place: 'M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 0 1 0-5 2.5 2.5 0 0 1 0 5z',
  // Karte (map.js): „Mein Standort“ (folgt bzw. sucht), „Alle zeigen“, Verkleinern, in OpenStreetMap öffnen.
  myLocation: 'M12 8c-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4-1.79-4-4-4zm8.94 3A8.994 8.994 0 0 0 13 3.06V1h-2v2.06A8.994 8.994 0 0 0 3.06 11H1v2h2.06A8.994 8.994 0 0 0 11 20.94V23h2v-2.06A8.994 8.994 0 0 0 20.94 13H23v-2h-2.06zM12 19c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z',
  locationSearching: 'M20.94 11A8.994 8.994 0 0 0 13 3.06V1h-2v2.06A8.994 8.994 0 0 0 3.06 11H1v2h2.06A8.994 8.994 0 0 0 11 20.94V23h2v-2.06A8.994 8.994 0 0 0 20.94 13H23v-2h-2.06zM12 19c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z',
  zoomOutMap: 'M15 3l2.3 2.3-2.89 2.87 1.42 1.42L18.7 6.7 21 9V3h-6zM3 9l2.3-2.3 2.87 2.89 1.42-1.42L6.7 5.3 9 3H3v6zm6 12l-2.3-2.3 2.89-2.87-1.42-1.42L5.3 17.3 3 15v6h6zm12-6l-2.3 2.3-2.87-2.89-1.42 1.42 2.89 2.87L15 21h6v-6z',
  remove: 'M19 13H5v-2h14v2z',
  map: 'M20.5 3l-.16.03L15 5.1 9 3 3.36 4.9c-.21.07-.36.25-.36.48V20.5c0 .28.22.5.5.5l.16-.03L9 18.9l6 2.1 5.64-1.9c.21-.07.36-.25.36-.48V3.5c0-.28-.22-.5-.5-.5zM10 5.47l4 1.4v11.66l-4-1.4V5.47zm-5 .99l3-1.01v11.7l-3 1.16V6.46zm14 11.08l-3 1.01V6.86l3-1.16v11.84z',
  forward: 'M14 9V5l7 7-7 7v-4.1c-5 0-8.5 1.6-11 5.1 1-5 4-10 11-11z',
  down: 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z',
  call: 'M20.01 15.38c-1.23 0-2.42-.2-3.53-.56a.98.98 0 0 0-1.01.24l-1.57 1.97c-2.83-1.35-5.48-3.9-6.89-6.83l1.95-1.66c.27-.28.35-.67.24-1.02-.37-1.11-.56-2.3-.56-3.53 0-.54-.45-.99-.99-.99H4.19C3.65 3 3 3.24 3 3.99 3 13.28 10.73 21 20.01 21c.71 0 .99-.63.99-1.18v-3.45c0-.54-.45-.99-.99-.99z',
  muted: 'M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51A8.8 8.8 0 0 0 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3 3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06a8.99 8.99 0 0 0 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4 9.91 6.09 12 8.18V4z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  broadcast: 'M18 11v2h4v-2h-4zm-2 6.61c.96.71 2.21 1.65 3.2 2.39.4-.53.8-1.07 1.2-1.6-.99-.74-2.24-1.68-3.2-2.4-.4.54-.8 1.08-1.2 1.61zM20.4 5.6c-.4-.53-.8-1.07-1.2-1.6-.99.74-2.24 1.68-3.2 2.4.4.53.8 1.07 1.2 1.6.96-.72 2.21-1.65 3.2-2.4zM4 9c-1.1 0-2 .9-2 2v2c0 1.1.9 2 2 2h1v4h2v-4h1l5 3V6L8 9H4zm11.5 3c0-1.33-.58-2.53-1.5-3.35v6.69c.92-.81 1.5-2.01 1.5-3.34z',
  // Netze über eine Bridge: neutrales Verbindungssymbol für die Plakette „über …“ (kein Logo des Netzes).
  bridge: 'M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z',
  // Communitys (communities.js): Material „groups“.
  community: 'M12 12.75c1.63 0 3.07.39 4.24.9 1.08.48 1.76 1.56 1.76 2.73V18H6v-1.61c0-1.18.68-2.26 1.76-2.73 1.17-.52 2.61-.91 4.24-.91zM4 13c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm1.13 1.1c-.37-.06-.74-.1-1.13-.1-.99 0-1.93.21-2.78.58A2.01 2.01 0 0 0 0 16.43V18h4.5v-1.61c0-.83.23-1.61.63-2.29zM20 13c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm4 3.43c0-.81-.48-1.53-1.22-1.85A6.95 6.95 0 0 0 20 14c-.39 0-.76.04-1.13.1.4.68.63 1.46.63 2.29V18H24v-1.57zM12 6c1.66 0 3 1.34 3 3s-1.34 3-3 3-3-1.34-3-3 1.34-3 3-3z',
  group: 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z',
  person: 'M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  personAdd: 'M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  phone: 'M15.5 1h-8A2.5 2.5 0 0 0 5 3.5v17A2.5 2.5 0 0 0 7.5 23h8a2.5 2.5 0 0 0 2.5-2.5v-17A2.5 2.5 0 0 0 15.5 1zm-4 21c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm4.5-4H7V4h9v14z',
  wifi: 'M1 9l2 2c4.97-4.97 13.03-4.97 18 0l2-2C16.93 2.93 7.08 2.93 1 9zm8 8 3 3 3-3a4.24 4.24 0 0 0-6 0zm-4-4 2 2a7.07 7.07 0 0 1 10 0l2-2C15.14 9.14 8.87 9.14 5 13z',
  // Einstellungen → Abwesenheit (assistant.js): Kalenderblatt wie Material „event“.
  event: 'M17 12h-5v5h5v-5zM16 1v2H8V1H6v2H5c-1.11 0-1.99.9-1.99 2L3 19c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2h-1V1h-2zm3 18H5V8h14v11z',
  // Einstellungen → Proxy (proxy.js): Weltkugel wie Material „public“.
  proxy: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-1 17.93c-3.95-.49-7-3.85-7-7.93 0-.62.08-1.21.21-1.79L9 15v1c0 1.1.9 2 2 2v1.93zm6.9-2.54c-.26-.81-1-1.39-1.9-1.39h-1v-3c0-.55-.45-1-1-1H8v-2h2c.55 0 1-.45 1-1V7h2c1.1 0 2-.9 2-2v-.41c2.93 1.19 5 4.06 5 7.41 0 2.08-.8 3.97-2.1 5.39z',
  attach: 'M16.5 6v11.5c0 2.21-1.79 4-4 4s-4-1.79-4-4V5a2.5 2.5 0 0 1 5 0v10.5c0 .55-.45 1-1 1s-1-.45-1-1V6H10v9.5a2.5 2.5 0 0 0 5 0V5c0-2.21-1.79-4-4-4S7 2.79 7 5v12.5c0 3.04 2.46 5.5 5.5 5.5s5.5-2.46 5.5-5.5V6h-1.5z',
  // Funkspruch (Funkgerät am Handy) an der Sprachnachricht statt des Mikrofons – wie in der App.
  antenna:
    'M12 5c-3.87 0-7 3.13-7 7h2c0-2.76 2.24-5 5-5s5 2.24 5 5h2c0-3.87-3.13-7-7-7zm1 9.29c.88-.39 1.5-1.26 1.5-2.29a2.5 2.5 0 0 0-5 0c0 1.02.62 1.9 1.5 2.29v3.3L7.59 21 9 22.41l3-3 3 3L16.41 21 13 17.59v-3.3zM12 1C5.93 1 1 5.93 1 12h2a9 9 0 0 1 18 0h2c0-6.07-4.93-11-11-11z',
  mic: 'M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z',
  delete: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z',
  image: 'M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z',
  doc: 'M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z',
  poll: 'M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM9 17H7v-7h2v7zm4 0h-2V7h2v10zm4 0h-2v-4h2v4z',
  info: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z',
  paste: 'M19 2h-4.18C14.4.84 13.3 0 12 0S9.6.84 9.18 2H5c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-7 0c.55 0 1 .45 1 1s-.45 1-1 1-1-.45-1-1 .45-1 1-1zm7 18H5V4h2v3h10V4h2v16z',
  copy: 'M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z',
  download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
  edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a.996.996 0 0 0 0-1.41l-2.34-2.34a.996.996 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z',
  chatAdd: 'M20 2H4c-1.1 0-1.99.9-1.99 2L2 22l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-3 9h-4v4h-2v-4H7V9h4V5h2v4h4v2z',
  status: 'M12 2a10 10 0 1 0 10 10A10 10 0 0 0 12 2zm0 18a8 8 0 1 1 8-8 8 8 0 0 1-8 8zm0-13a5 5 0 1 0 5 5 5 5 0 0 0-5-5z',
  back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z',
  video: 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z',
  open: 'M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z',
  left: 'M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z',
  right: 'M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z',
  block: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9A7.902 7.902 0 0 1 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1A7.902 7.902 0 0 1 20 12c0 4.42-3.58 8-8 8z',
  timer: 'M15 1H9v2h6V1zm-4 13h2V8h-2v6zm8.03-6.61 1.42-1.42c-.43-.51-.9-.99-1.41-1.41l-1.42 1.42A8.962 8.962 0 0 0 12 4c-4.97 0-9 4.03-9 9s4.02 9 9 9 9-4.03 9-9c0-2.12-.74-4.07-1.97-5.61zM12 20c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
  // Sendeansicht (sendview.js): zuschneiden und drehen
  trim:
    'M9.64 7.64c.23-.5.36-1.05.36-1.64 0-2.21-1.79-4-4-4S2 3.79 2 6s1.79 4 4 4c.59 0 1.14-.13 1.64-.36L10 12l-2.36 2.36C7.14 14.13 6.59 14 6 14c-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4c0-.59-.13-1.14-.36-1.64L12 14l7 7h3v-1L9.64 7.64zM6 8c-1.1 0-2-.89-2-2s.9-2 2-2 2 .89 2 2-.9 2-2 2zm0 12c-1.1 0-2-.89-2-2s.9-2 2-2 2 .89 2 2-.9 2-2 2zm6-7.5c-.28 0-.5-.22-.5-.5s.22-.5.5-.5.5.22.5.5-.22.5-.5.5zM19 3l-6 6 2 2 7-7V3z',
  addCircle: 'M13 7h-2v4H7v2h4v4h2v-4h4v-2h-4V7zm-1-5C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8z',
  crop: 'M7.47 21.49C4.2 19.93 1.86 16.76 1.5 13H0c.51 6.16 5.66 11 11.95 11l.66-.03-3.81-3.81-1.33 1.33zM12.05 0l-.66.03 3.81 3.81 1.33-1.33c3.27 1.55 5.61 4.72 5.96 8.48h1.5C23.49 4.84 18.34 0 12.05 0zM16 14h2V8c0-1.11-.9-2-2-2h-6v2h6v6zm-8 2V4H6v2H4v2h2v8c0 1.1.89 2 2 2h8v2h2v-2h2v-2H8z',
  rotateLeft:
    'M7.11 8.53 5.7 7.11C4.8 8.27 4.24 9.61 4.07 11h2.02c.14-.87.49-1.72 1.02-2.47zM6.09 13H4.07c.17 1.39.72 2.73 1.62 3.89l1.41-1.42c-.52-.75-.87-1.59-1.01-2.47zm1.01 5.32c1.16.9 2.51 1.44 3.9 1.61V17.9c-.87-.15-1.71-.49-2.46-1.03L7.1 18.32zM13 4.07V1L8.45 5.55 13 10V6.09c2.84.48 5 2.94 5 5.91s-2.16 5.43-5 5.91v2.02c3.95-.49 7-3.85 7-7.93s-3.05-7.44-7-7.93z',
  // Leiste links (nav.js): Bereiche und Einstellungen, Material-Symbole wie in der App
  chat: 'M20 2H4c-1.1 0-1.99.9-1.99 2L2 22l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zM6 9h12v2H6V9zm8 5H6v-2h8v2zm4-6H6V6h12v2z',
  settings:
    'M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.488.488 0 0 0-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.484.484 0 0 0-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z',
  bell: 'M12 22c1.1 0 2-.9 2-2h-4c0 1.1.89 2 2 2zm6-6v-5c0-3.07-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z',
  keyboard:
    'M20 5H4c-1.1 0-1.99.9-1.99 2L2 17c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm-9 3h2v2h-2V8zm0 3h2v2h-2v-2zM8 8h2v2H8V8zm0 3h2v2H8v-2zm-1 2H5v-2h2v2zm0-3H5V8h2v2zm9 7H8v-2h8v2zm0-4h-2v-2h2v2zm0-3h-2V8h2v2zm3 3h-2v-2h2v2zm0-3h-2V8h2v2z',
  help: 'M11 18h2v-2h-2v2zm1-16C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8zm0-14c-2.21 0-4 1.79-4 4h2c0-1.1.9-2 2-2s2 .9 2 2c0 2-3 1.75-3 5h2c0-2.25 3-2.5 3-5 0-2.21-1.79-4-4-4z',
  logout: 'M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8v-2H4V5z',
  palette:
    'M12 3c-4.97 0-9 4.03-9 9s4.03 9 9 9c.83 0 1.5-.67 1.5-1.5 0-.39-.15-.74-.39-1.01-.23-.26-.38-.61-.38-.99 0-.83.67-1.5 1.5-1.5H16c2.76 0 5-2.24 5-5 0-4.42-4.03-8-9-8zm-5.5 9c-.83 0-1.5-.67-1.5-1.5S5.67 9 6.5 9 8 9.67 8 10.5 7.33 12 6.5 12zm3-4C8.67 8 8 7.33 8 6.5S8.67 5 9.5 5s1.5.67 1.5 1.5S10.33 8 9.5 8zm5 0c-.83 0-1.5-.67-1.5-1.5S13.67 5 14.5 5s1.5.67 1.5 1.5S15.33 8 14.5 8zm3 4c-.83 0-1.5-.67-1.5-1.5S16.67 9 17.5 9s1.5.67 1.5 1.5-.67 1.5-1.5 1.5z',
  camera:
    'M12 15.2a3.2 3.2 0 1 0 0-6.4 3.2 3.2 0 0 0 0 6.4zM9 2 7.17 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2h-3.17L15 2H9zm3 15c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5z',
  callMade: 'M9 5v2h6.59L4 18.59 5.41 20 17 8.41V15h2V5z',
  callReceived: 'M20 5.41 18.59 4 7 15.59V9H5v10h10v-2H8.41z',
  callMissed: 'M19.59 7 12 14.59 6.41 9H11V7H3v8h2v-4.59l7 7 9-9z',
  callMissedOut: 'M3 8.41l9 9 7-7V15h2V7h-8v2h4.59L12 14.59 4.41 7 3 8.41z',
  gallery: 'M22 16V4c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2zm-11-4 2.03 2.71L16 11l4 5H8l3-4zM2 6v14c0 1.1.9 2 2 2h14v-2H4V6H2z',
  link: 'M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  drag: 'M20 9H4v2h16V9zM4 15h16v-2H4v2z',
  text: 'M2.5 4v3h5v12h3V7h5V4h-13zm19 5h-9v3h3v7h3v-7h3V9z',
  // Status-Editor (storyeditor.js): Rückgängig und Deckkraft der Hervorhebung wie in der App.
  undo: 'M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z',
  opacity: 'M17.66 8 12 2.35 6.34 8C4.78 9.56 4 11.64 4 13.64s.78 4.11 2.34 5.67 3.61 2.35 5.66 2.35 4.1-.79 5.66-2.35S20 15.64 20 13.64 19.22 9.56 17.66 8zM6 14c.01-2 .62-3.27 1.76-4.4L12 5.27l4.24 4.38C17.38 10.77 17.99 12 18 14H6z',
  // Status-Editor: Pinsel, Schnitt und Ausrichtung, weiteres Foto, Wetter (Material „brush“, „auto_awesome“, „format_…“, „wb_sunny“ …).
  brush: 'M7 14c-1.66 0-3 1.34-3 3 0 1.31-1.16 2-2 2 .92 1.22 2.49 2 4 2 2.21 0 4-1.79 4-4 0-1.66-1.34-3-3-3zm13.71-9.37-1.34-1.34a.996.996 0 0 0-1.41 0L9 12.25 11.75 15l8.96-8.96a.996.996 0 0 0 0-1.41z',
  sparkle: 'M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25L19 9zm-7.5.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12l-5.5-2.5zM19 15l-1.25 2.75L15 19l2.75 1.25L19 23l1.25-2.75L23 19l-2.75-1.25L19 15z',
  eraser: 'M16.24 3.56l4.95 4.94c.78.79.78 2.05 0 2.84L12 20.53a4 4 0 0 1-5.66 0L2.81 17c-.78-.79-.78-2.05 0-2.84l10.6-10.6c.79-.78 2.05-.78 2.83 0zM4.22 15.58l3.54 3.53c.78.79 2.04.79 2.83 0l3.53-3.53-4.95-4.95-4.95 4.95z',
  formatBold: 'M15.6 10.79c.97-.67 1.65-1.77 1.65-2.79 0-2.26-1.75-4-4-4H7v14h7.04c2.09 0 3.71-1.7 3.71-3.79 0-1.52-.86-2.82-2.15-3.42zM10 6.5h3c.83 0 1.5.67 1.5 1.5s-.67 1.5-1.5 1.5h-3v-3zm3.5 9H10v-3h3.5c.83 0 1.5.67 1.5 1.5s-.67 1.5-1.5 1.5z',
  formatItalic: 'M10 4v3h2.21l-3.42 8H6v3h8v-3h-2.21l3.42-8H18V4z',
  formatUnderline: 'M12 17c3.31 0 6-2.69 6-6V3h-2.5v8c0 1.93-1.57 3.5-3.5 3.5S8.5 12.93 8.5 11V3H6v8c0 3.31 2.69 6 6 6zm-7 2v2h14v-2H5z',
  formatStrike: 'M10 19h4v-3h-4v3zM5 4v3h5v3h4V7h5V4H5zM3 14h18v-2H3v2z',
  alignLeft: 'M15 15H3v2h12v-2zm0-8H3v2h12V7zM3 13h18v-2H3v2zm0 8h18v-2H3v2zM3 3v2h18V3H3z',
  alignCenter: 'M7 15v2h10v-2H7zm-4 6h18v-2H3v2zm0-8h18v-2H3v2zm4-6v2h10V7H7zM3 3v2h18V3H3z',
  alignRight: 'M3 21h18v-2H3v2zm6-4h12v-2H9v2zm-6-4h18v-2H3v2zm6-4h12V7H9v2zM3 3v2h18V3H3z',
  addPhoto: 'M19 7v2.99s-1.99.01-2 0V7h-3s.01-1.99 0-2h3V2h2v3h3v2h-3zm-3 4V8h-3V5H5c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2v-8h-3zM5 19l3-4 2 3 3-4 4 5H5z',
  weather: 'M6.76 4.84l-1.8-1.79-1.41 1.41 1.79 1.79 1.42-1.41zM4 10.5H1v2h3v-2zm9-9.95h-2V3.5h2V.55zm7.45 3.91l-1.41-1.41-1.79 1.79 1.41 1.41 1.79-1.79zm-3.21 13.7l1.79 1.8 1.41-1.41-1.8-1.79-1.4 1.4zM20 10.5v2h3v-2h-3zm-8-5c-3.31 0-6 2.69-6 6s2.69 6 6 6 6-2.69 6-6-2.69-6-6-6zm-1 16.95h2V19.5h-2v2.95zm-7.45-3.91l1.41 1.41 1.79-1.8-1.41-1.41-1.79 1.8z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  schedule: 'M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z',
  volume: 'M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z',
  fullscreen: 'M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z',
  fullscreenExit: 'M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z',
  replay: 'M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z',
  heart: 'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z',
  heartOutline: 'M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z',
  eye: 'M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8c-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3-1.34-3-3-3z',
  // Zustellweg in der Nachrichteninfo (delivery.js)
  bluetooth: 'M17.71 7.71 12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z',
  cloud: 'M19.35 10.04A7.49 7.49 0 0 0 12 4C9.11 4 6.6 5.64 5.35 8.04A5.994 5.994 0 0 0 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96z',
  lan: 'M13 22h8v-7h-3v-4h-5V9h3V2H8v7h3v2H6v4H3v7h8v-7H8v-2h8v2h-3z',
  laptop: 'M20 18c1.1 0 1.99-.9 1.99-2L22 6c0-1.1-.9-2-2-2H4c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2H0v2h24v-2h-4zM4 6h16v10H4V6z',
  sticker: 'M19 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10l6-6V5a2 2 0 0 0-2-2zM5 5h14v9h-5v5H5z',
  devices: 'M4 6h18V4H4c-1.1 0-2 .9-2 2v11H0v3h14v-3H4V6zm19 2h-6c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h6c.55 0 1-.45 1-1V9c0-.55-.45-1-1-1zm-1 9h-4v-7h4v7z',
  // Threads (threadview.js): zwei Sprechblasen wie Material „forum“.
  thread: 'M21 6h-2v9H6v2c0 .55.45 1 1 1h11l4 4V7c0-.55-.45-1-1-1zm-4 6V3c0-.55-.45-1-1-1H3c-.55 0-1 .45-1 1v14l4-4h10c.55 0 1-.45 1-1z',
  // Chat im Stil der App (M3 Expressive): „Reaktion hinzufügen“ an den Reaktionen, Pokal an der Umfrage.
  addReaction:
    'M18 9V7h-2V2.84C14.77 2.3 13.42 2 11.99 2 6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12c0-1.05-.17-2.05-.47-3H18zm-2.5-1c.83 0 1.5.67 1.5 1.5s-.67 1.5-1.5 1.5S14 10.33 14 9.5 14.67 8 15.5 8zm-7 0c.83 0 1.5.67 1.5 1.5S9.33 11 8.5 11 7 10.33 7 9.5 7.67 8 8.5 8zm3.5 9.5c-2.33 0-4.31-1.46-5.11-3.5h10.22c-.8 2.04-2.78 3.5-5.11 3.5zM22 3h2v2h-2v2h-2V5h-2V3h2V1h2v2z',
  // Archiv der Chatliste (Stufe 44): wie in der App Material „archive“ bzw. „unarchive“.
  archive: 'M20.54 5.23l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.16.55L3.46 5.23C3.17 5.57 3 6.02 3 6.5V19c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.48-.17-.93-.46-1.27zM12 17.5 6.5 12H10v-2h4v2h3.5L12 17.5zM5.12 5l.81-1h12l.94 1H5.12z',
  unarchive: 'M20.55 5.22l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.15.55L3.46 5.22C3.17 5.57 3 6.01 3 6.5V19c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V6.5c0-.49-.17-.93-.45-1.28zM12 9.5l5.5 5.5H14v2h-4v-2H6.5L12 9.5zM5.12 5l.82-1h12l.93 1H5.12z',
  // Feed (feed.js): Leiste links (Material „dynamic_feed“) und „Im Feed teilen“ (Material „repeat“).
  feed: 'M8 8H6v7c0 1.1.9 2 2 2h9v-2H8V8zm12-5h-8c-1.1 0-2 .9-2 2v6c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm0 8h-8V7h8v4zM4 12H2v7c0 1.1.9 2 2 2h9v-2H4v-7z',
  repeat: 'M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z',
  trophy: 'M19 5h-2V3H7v2H5c-1.1 0-2 .9-2 2v1c0 2.55 1.92 4.63 4.39 4.94.63 1.5 1.98 2.63 3.61 2.96V19H7v2h10v-2h-4v-3.1c1.63-.33 2.98-1.46 3.61-2.96C19.08 12.63 21 10.55 21 8V7c0-1.1-.9-2-2-2zM5 8V7h2v3.82C5.84 10.4 5 9.3 5 8zm14 0c0 1.3-.84 2.4-2 2.82V7h2v1z',
};

const LOGO =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" rx="26" fill="#0078D4"/>' +
      '<g transform="translate(27.6 27.6) scale(2.2)"><path fill="#fff" d="M12 2C6.48 2 2 6.03 2 11c0 2.39 1.05 4.56 2.75 6.17L4 22l4.32-2.16C9.47 20.27 10.71 20.5 12 20.5c5.52 0 10-4.03 10-9S17.52 2 12 2z"/>' +
      '<path fill="none" stroke="#0078D4" stroke-width="1.2" stroke-linejoin="round" d="M7.5 13.2 12 7.4l4.5 5.8z"/>' +
      '<g fill="#0078D4"><circle cx="7.5" cy="13.2" r="2"/><circle cx="12" cy="7.4" r="2"/><circle cx="16.5" cy="13.2" r="2"/></g></g></svg>',
  );

/** Zuletzt gewählte Abspielgeschwindigkeit der Sprachnachrichten (1, 1,5 oder 2). */
function storedVoiceSpeed() {
  try {
    const v = Number(localStorage.getItem('voiceSpeed'));
    return [1, 1.5, 2].includes(v) ? v : 1;
  } catch {
    return 1;
  }
}

/** Zuletzt gewählter Netz-Chip der Chatliste (chatlist.js) oder null – gilt nur, solange das Netz Chats hat. */
function storedNetFilter() {
  try {
    return localStorage.getItem('chatNetFilter') || null;
  } catch {
    return null;
  }
}

/** Zuletzt gewählter Filter der Chatliste – übersteht einen Neustart (wie bei WhatsApp). */
function storedChatFilter() {
  try {
    const v = localStorage.getItem('chatFilter');
    // Auch eine eigene Liste („list:<ID>“, Stufe 45) – gilt nur, solange es sie gibt (chatFilterNow).
    return MeshChatList.isFilter(v) ? v : 'all';
  } catch {
    return 'all';
  }
}

/**
 * Was die Oberfläche kontobezogen dauerhaft merkt (localStorage): gewählter Filter bzw. eigene Liste und Netz-Chip der
 * Chatliste, Filter der Communitys, „Anrufliste gesehen bis“, „eigenen Status gesehen bis“. Einstellungen des Geräts (Design,
 * Benachrichtigungen, Geschwindigkeiten, Emojis, Audio-Geräte) gehören nicht dazu.
 */
const ACCOUNT_KEYS = ['chatFilter', 'chatNetFilter', 'communityFilter', 'callsSeen', 'storyOwnSeenUpTo'];
/** Merker im localStorage: Schlüssel des Handys, zu dem das Gemerkte gehört; ACCOUNT_NONE = abgemeldet. */
const ACCOUNT_MARK = 'account';
const ACCOUNT_NONE = 'none';

/**
 * Gehört, was dauerhaft gemerkt ist, noch zum gekoppelten Handy (key; null = keins)? Nach dem Abmelden bzw. dem Koppeln eines
 * anderen Handys lädt die Oberfläche neu (main.js forgetAccount, im Browser api.js) – das ist ihr Anfangszustand, im Speicher
 * bleibt nichts. Hier beim ersten Zustand danach geht auch das dauerhaft Gemerkte des bisherigen Kontos samt Entwürfen (im
 * Browser im localStorage). Dasselbe Handy (auch neu verbunden oder neu gestartet): nichts. true = aufgeräumt.
 */
function noteAccount(key) {
  const now = key || ACCOUNT_NONE;
  let known = null;
  try {
    known = localStorage.getItem(ACCOUNT_MARK);
  } catch {
    return false;
  }
  if (!MeshNotify.accountChanged(known, now)) {
    // Noch nie gemerkt (erster Start mit dieser Fassung): nur merken – das Vorhandene gehört zum gekoppelten Handy.
    if (known !== now) storeAccount(now);
    return false;
  }
  for (const k of ACCOUNT_KEYS) {
    try {
      localStorage.removeItem(k);
    } catch {
      // gesperrt
    }
  }
  storeAccount(now);
  S.filter = 'all';
  S.netFilter = null;
  S.callsSeen = 0;
  // Beim Laden schon aus dem localStorage gelesen (communities.js).
  COMM.filter = 'all';
  S.drafts.clear();
  S.draftMentions.clear();
  return true;
}

function storeAccount(value) {
  try {
    localStorage.setItem(ACCOUNT_MARK, value);
  } catch {
    // nur für diese Sitzung
  }
}

/** Zustand der Oberfläche. Nachrichten des offenen Chats chronologisch in msgs. */
const S = {
  app: null,
  profile: null,
  chats: [],
  /** Stufe 45: die Communitys selbst (netKind „space“) – kommen mit „chats“, stehen aber nicht in der Liste (communities.js). */
  spaces: [],
  filter: storedChatFilter(),
  /** Gewählter Netz-Chip über der Chatliste (Netz-ID, chatlist.js) – gilt statt des Filters; null = keiner. */
  netFilter: storedNetFilter(),
  /** Eigene Listen vom Handy (Stufe 45, chatlists.js): [{id, name, emoji, color, chats}]; null = noch nicht geladen. */
  chatLists: null,
  /** Stufe 54: Reihenfolge aller Filter-Chips nach „Alle“ und ausgeblendete eingebaute ({order, hidden}, chatlists.js). */
  chatFilters: null,
  /** Entwurf der Seite „Neue Liste erstellen“ bzw. „Liste bearbeiten“ (S.sideMode 'listEdit', chatlists.js). */
  listDraft: null,
  query: '',
  open: null,
  msgs: [],
  hasMore: false,
  loadingMore: false,
  replyTo: null,
  /**
   * Offener Thread (threadview.js): {chat, root, rootMessage, main: {msgs, hasMore, anchor, replyTo}, loading} – solange er
   * offen ist, stehen seine Antworten in msgs und die Haupt-Timeline in main. null = Haupt-Timeline.
   */
  thread: null,
  /** Threads des offenen Chats vom Handy ({chat, threads}) und der Filter ihrer Liste (all | mine). */
  threadList: null,
  threadFilter: 'all',
  // Im Browser überstehen Entwürfe das Neuladen (src/web/api.js), am Computer bleiben sie im Speicher.
  drafts: api.drafts?.() ?? new Map(),
  /** Erwähnungen in den Entwürfen (mentionsuggest.js): Chat → [{id, start, length}], nur in dieser Sitzung. */
  draftMentions: new Map(),
  focused: document.hasFocus(),
  // Wann benachrichtigen, wann schließen, Zähler am Symbol (notifyrules.js).
  notifier: new MeshNotify.ChatNotifier(),
  // Zählt die Chatlisten vom Handy: Kam während „chats“ (loadAll) schon eine neuere, gilt die Antwort nicht mehr.
  chatsSeq: 0,
  // Beginn der aktuellen Verbindung (link.since) – ändert er sich, ist es eine neue Sitzung.
  session: null,
  audio: null,
  /** Hier aus der Tondatei nachgerechnete Wellenformen (Nachrichten-ID → Uint8Array). */
  waves: new Map(),
  voiceSpeed: storedVoiceSpeed(),
  layout: null,
  // Erweiterungen (media.js, actions.js, panels.js)
  editing: null,
  sending: new Map(),
  /** Sprachnachrichten, die nicht hinausgingen (media.js): Chat → [{chat, bytes, durationMs, …}] – warten auf „Erneut senden“. */
  failedVoice: new Map(),
  /** Bearbeitungen, die nicht gespeichert wurden (actions.js): Ansicht (draftKey) → {id, text, mentions}. */
  failedEdits: new Map(),
  downloads: new Map(),
  /** Neue Nachrichten unter der sichtbaren Stelle (Zahl am Knopf „Nach unten“). */
  newBelow: 0,
  panel: null,
  /** Nachricht der Nachrichteninfo (Leiste rechts, actions.js). */
  infoMessage: null,
  chatSearch: { query: '', hits: [] },
  sideMode: 'chats',
  searchHits: [],
  stories: null,
  /** Abschnitt „Stummgeschaltet“ in der Statusliste aufgeklappt (Standard: zu). */
  mutedStoriesOpen: false,
  // Filter der Status-Übersicht wie in der App: null = alle, 'meshup' oder ein Netz (panels.js storyFilterChips).
  storyFilter: null,
  contacts: null,
  contactQuery: '',
  recording: null,
  lastTyping: 0,
  // Chat-Extras (extras.js): angepinnte und geplante Nachrichten des offenen Chats.
  pins: [],
  pinIndex: 0,
  canPin: false,
  scheduled: [],
  exactAlarms: true,
  /** Zuletzt gezeigte Nachrichten je Chat (Chat-ID → {msgs, hasMore, extras, scroll}) – der Wechsel zurück steht sofort. */
  msgCache: new Map(),
  /** Chat, dessen Nachrichten gerade zum ersten Mal vom Handy kommen (Platzhalter statt leerer Fläche). */
  loading: null,
  /** Offener Chat, den das Handy nach dem Verbinden erst beim Sichtbarwerden wieder öffnen soll (reopenChat). */
  reopen: null,
  /** Stelle, an der der Verlauf beim nächsten Zeichnen stehen soll (gemerkt beim Verlassen des Chats). */
  restoreScroll: null,
  /** Chatliste dieser Verbindung schon da? Bis dahin Platzhalter statt „Noch keine Chats“. */
  chatsLoaded: false,
  /** Bereiche der Leiste links (nav.js): offene Seite der Einstellungen, Feld des Profils in Bearbeitung, Anrufliste. */
  settingsPage: null,
  profileEdit: null,
  calls: null,
  callsSeen: 0,
};

// ------------------------------------------------------------------ Hilfsfunktionen

function h(tag, props, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'style') Object.assign(el.style, v);
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  el.append(...childNodes(children));
  return el;
}

/** Kinder für h() und setChildren(): Listen werden flach, null/undefined/false fallen weg, der Rest wird Knoten bzw. Text. */
function childNodes(children) {
  return children.flat().filter((c) => c != null && c !== false).map((c) => (c instanceof Node ? c : document.createTextNode(String(c))));
}

/**
 * Wie el.replaceChildren(…), aber leere Plätze fallen weg wie in h(). replaceChildren, append & Co. machen aus null
 * den Text „null“ – so stand im Kopf des Gesprächs „null“ unter dem Namen, sobald sich der Chat änderte und der
 * Kontakt keinen Online-Status hatte.
 */
function setChildren(el, ...children) {
  el.replaceChildren(...childNodes(children));
}

function icon(name, cls = '') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', `icon ${cls}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name]);
  svg.append(path);
  return svg;
}

function javaHash(s) {
  let hash = 0;
  for (let i = 0; i < s.length; i++) hash = (Math.imul(31, hash) + s.charCodeAt(i)) | 0;
  return hash;
}

function senderColor(key) {
  const palette = isDark() ? NAMES_DARK : NAMES_LIGHT;
  return palette[(javaHash(key || '') & 0x7fffffff) % palette.length];
}

function initialsOf(name) {
  const n = (name || '').trim();
  if (!n || n.startsWith('~')) return null;
  const words = n.split(/\s+/).map((w) => [...w].find((c) => /[\p{L}\p{N}]/u.test(c))).filter(Boolean);
  if (!words.length) return null;
  return (words.length >= 2 ? words[0] + words[words.length - 1] : words[0]).toUpperCase();
}

/** Initialen für den Kreis eines Profilbilds: eigenes Element, damit die Großbuchstaben genau mittig stehen (.initials, style.css). */
function initialsEl(text) {
  return h('div', { class: 'initials' }, text);
}

function b64ToBlob(data, mime) {
  const bin = atob(data);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Blob([bytes], { type: mime });
}

// ------------------------------------------------------------------ Bilder vom Handy (mediaload.js)

/**
 * Geladene Bilder: höchstens MeshMediaLoad.MAX_BYTES, ältestes zuerst raus (blob:-Adressen werden dann freigegeben, sobald
 * sie nichts mehr anzeigt). Anfragen ans Handy gehen durch eine Schlange mit wenigen Plätzen – Gewünschtes (Vollbild,
 * Abspielen) vor dem, was nur ins Bild gescrollt ist; Bilder in Listen laden erst, wenn sie (gleich) zu sehen sind.
 */
const MEDIA = {
  cache: new MeshMediaLoad.UrlCache({ revoke: (url) => URL.revokeObjectURL(url), inUse: urlInUse }),
  queue: new MeshMediaLoad.LoadQueue(MeshMediaLoad.PARALLEL),
  /** Laufende Ladevorgänge: Schlüssel → {promise, variant}. */
  pending: new Map(),
};

/** Zeigt gerade etwas diese Adresse (Bild, Video, Sprachnachricht)? Dann bleibt sie, auch wenn der Speicher voll ist. */
function urlInUse(url) {
  if (S.audio?.el?.src === url) return true;
  const u = String(url).replace(/["\\]/g, '\\$&');
  return !!document.querySelector(`img[src="${u}"], video[src="${u}"], audio[src="${u}"], source[src="${u}"]`);
}

/**
 * Ein Bild bzw. eine Datei vom Handy holen: t = Anfrage („media“, „avatar“, „storyMedia“), params wie dort. Am Computer
 * (api.mediaCached) landet es auf der Platte und kommt als meshup-media:-Adresse – auch nach einem Neustart, ohne das Handy
 * zu fragen; im Browser bleiben Profilbilder (Cache Storage, begrenzt) und sonst alles nur im Speicher (blob:).
 * Kartenausschnitte hängen an Einstellungen und Position – nie auf die Platte.
 */
async function fetchMedia(t, params) {
  if (api.mediaCached && !params?.map) {
    const r = await api.mediaCached(t, params);
    // Am Computer liegt es auf der Platte (meshup-media:) – im Speicher der Oberfläche zählt nur ein Blob (im Browser).
    if (r.url) return { url: r.url, size: r.blob ? r.size : 0, blob: r.blob || null };
    // Nicht auf der Platte (etwa ein Profilbild ohne Prüfsumme im Namen): Bytes wie bisher.
    const blob = b64ToBlob(r.data, r.mime);
    return { url: URL.createObjectURL(blob), size: blob.size, blob };
  }
  const r = await api.rpc(t, params);
  const blob = b64ToBlob(r.data, r.mime);
  return { url: URL.createObjectURL(blob), size: blob.size, blob };
}

/**
 * Bild unter key (variant: Fassung, etwa die Position eines Live-Standorts – eine neue ersetzt die alte). Einmal geladen
 * steht es aus dem Speicher da; gleichzeitige Anfragen teilen sich eine. urgent: vor allem, was nur gescrollt wurde.
 */
function cachedMedia(key, load, { variant = null, urgent = true } = {}) {
  const hit = MEDIA.cache.get(key, variant);
  if (hit) return Promise.resolve(hit.url);
  const running = MEDIA.pending.get(key);
  if (running && running.variant === variant) return running.promise;
  const promise = MEDIA.queue.run(load, { urgent }).then(
    (entry) => {
      if (MEDIA.pending.get(key)?.promise === promise) MEDIA.pending.delete(key);
      return MEDIA.cache.set(key, { ...entry, variant }).url;
    },
    (e) => {
      if (MEDIA.pending.get(key)?.promise === promise) MEDIA.pending.delete(key);
      throw e;
    },
  );
  MEDIA.pending.set(key, { promise, variant });
  return promise;
}

/** Schon geladen? Dann die Adresse (für sofortiges Zeichnen ohne Aufblitzen), sonst null. */
function cachedUrl(key, variant = null) {
  return MEDIA.cache.get(key, variant)?.url || null;
}

/** Das eigene Profilbild steht an vielen Stellen (Leiste, Status, Karte): gleich laden, damit es überall sofort da ist. */
function preloadOwnAvatar() {
  const id = S.profile?.avatarId;
  if (id && !cachedUrl(`avatar:${id}`)) loadAvatar(id, { urgent: true })?.catch(() => {});
}

function loadAvatar(id, opts = {}) {
  if (!id) return null;
  return cachedMedia(`avatar:${id}`, () => fetchMedia('avatar', { avatarId: id }), opts);
}

function loadMedia(key, params, opts = {}) {
  return cachedMedia(key, () => fetchMedia('media', params), opts);
}

/**
 * onUrl(adresse), sobald el (gleich) zu sehen ist und das Bild da ist; liegt es schon im Speicher, sofort. load(): Promise
 * der Adresse (mit urgent: false, siehe cachedMedia). Fehler bleiben still bzw. gehen an onError (Platzhalter bzw.
 * Initialen stehen dann weiter).
 */
function lazyImage(el, key, load, onUrl, { variant = null, onError = null } = {}) {
  const ready = cachedUrl(key, variant);
  if (ready) {
    onUrl(ready);
    return;
  }
  MeshMediaLoad.whenVisible(el, () => {
    load()
      .then(onUrl)
      .catch(() => onError?.());
  });
}

/** So lange bleibt ein Profilbild, das noch lädt, ein ruhiger Kreis – kommt es nicht, stehen dann doch die Initialen. */
const AVATAR_WAIT_MS = 4000;

/** Bytes eines geladenen Bildes bzw. einer Sprachnachricht (Kopieren, Speichern, Wellenform nachrechnen). */
async function mediaBytesOf(key, params) {
  await loadMedia(key, params);
  const blob = MEDIA.cache.peek(key)?.blob;
  if (blob) return new Uint8Array(await blob.arrayBuffer());
  if (api.mediaCachedBytes) return api.mediaCachedBytes('media', params);
  throw new Error(t('photo_unavailable'));
}

/**
 * Profilbild oder Initialen auf einer festen Farbe je Kontakt (wie in der App); group = 'broadcast' zeigt das Megafon. Hat
 * der Kontakt ein Bild, das noch lädt, bleibt der Kreis ruhig in der Platzhalterfarbe – nicht kurz die Initialen und dann
 * das Foto (wie in der App); die Initialen erst, wenn es nicht kommt.
 */
function avatar(avatarId, size, name, colorKey, group = false) {
  const el = h('div', { class: 'avatar', style: { width: `${size}px`, height: `${size}px`, fontSize: `${Math.round(size * 0.4)}px` } });
  const initials = group ? null : initialsOf(name);
  const pairs = isDark() ? INITIALS_DARK : INITIALS_LIGHT;
  let shown = false;
  const fallback = () => {
    if (shown) return;
    shown = true;
    if (initials) {
      const [bg, fg] = pairs[(((javaHash(colorKey || name || '') % pairs.length) + pairs.length) % pairs.length)];
      el.style.background = bg;
      el.style.color = fg;
      el.replaceChildren(initialsEl(initials));
    } else {
      el.style.background = isDark() ? '#3b4a54' : '#dfe5e7';
      el.style.color = isDark() ? '#aebac1' : '#ffffff';
      const i = icon(group === 'broadcast' ? 'broadcast' : group ? 'group' : 'person');
      i.style.width = i.style.height = `${Math.round(size * 0.6)}px`;
      el.append(i);
    }
  };
  if (!avatarId) {
    fallback();
    return el;
  }
  // Bild noch nicht im Speicher: erst nur die Platzhalterfarbe; Initialen nur, wenn es scheitert oder zu lange dauert.
  if (!cachedUrl(`avatar:${avatarId}`)) {
    el.style.background = isDark() ? '#3b4a54' : '#dfe5e7';
    setTimeout(() => {
      if (!el.querySelector('img')) fallback();
    }, AVATAR_WAIT_MS);
  }
  // Erst laden, wenn es (gleich) zu sehen ist – lange Chat- und Mitgliederlisten fragten sonst alle auf einmal an.
  lazyImage(el, `avatar:${avatarId}`, () => loadAvatar(avatarId, { urgent: false }), (url) => {
    const img = h('img', { alt: '' });
    // Schon einmal geladen: steht sofort da (kein Aufblitzen der Initialen bei jedem Neuzeichnen).
    if (setImageSource(img, url)) {
      el.replaceChildren(img);
      el.style.background = 'transparent';
      return;
    }
    // Zum ersten Mal: über den Initialen einblenden, danach nur noch das Bild.
    img.classList.add('over');
    el.append(img);
    img.addEventListener('load', () => {
      el.replaceChildren(img);
      img.classList.remove('over');
      el.style.background = 'transparent';
    }, { once: true });
  }, { onError: fallback });
  return el;
}

/**
 * Bildquelle setzen: Kennt der Browser das Bild schon (gerade geladen, im Speicher), steht es sofort da – true. Sonst
 * blendet es nach dem Laden kurz ein (Klasse .fade-img, style.css), statt ruckartig zu erscheinen – false.
 */
function setImageSource(img, url) {
  img.src = url;
  if (img.complete && img.naturalWidth > 0) return true;
  img.classList.add('fade-img');
  img.addEventListener('load', () => img.classList.add('loaded'), { once: true });
  return false;
}

// Formate der Systemsprache; auf Deutsch wie bisher „09:41“ und „02.10.26“, auf Englisch z. B. „9:41 AM“.
const fmtTime = new Intl.DateTimeFormat(LOCALE, { timeStyle: 'short' });
const fmtWeekday = new Intl.DateTimeFormat(LOCALE, { weekday: 'long' });
const fmtShort = new Intl.DateTimeFormat(LOCALE, { dateStyle: 'short' });
const fmtDayMonth = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long' });
const fmtFull = new Intl.DateTimeFormat(LOCALE, { day: 'numeric', month: 'long', year: 'numeric' });
const fmtMegabytes = new Intl.NumberFormat(LOCALE, { minimumFractionDigits: 1, maximumFractionDigits: 1, useGrouping: false });

const sameDay = (a, b) => new Date(a).toDateString() === new Date(b).toDateString();
const isYesterday = (time) => sameDay(time, Date.now() - 86400000);
const recent = (time) => Date.now() - time < 6 * 86400000;

function chatTime(time) {
  if (!time) return '';
  if (sameDay(time, Date.now())) return fmtTime.format(time);
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  return fmtShort.format(time);
}

function dayHeader(time) {
  if (sameDay(time, Date.now())) return t('today');
  if (isYesterday(time)) return t('yesterday');
  if (recent(time)) return fmtWeekday.format(time);
  if (new Date(time).getFullYear() === new Date().getFullYear()) return fmtDayMonth.format(time);
  return fmtFull.format(time);
}

function duration(ms) {
  const s = Math.max(0, Math.round((ms || 0) / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

function bytes(n) {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${Math.round(n / 1024)} KB`;
  return `${fmtMegabytes.format(n / 1024 / 1024)} MB`;
}

const EMOJI_SEGMENT =
  /^(?:[0-9#*]️?⃣|\p{Regional_Indicator}{2}|(?:\p{Emoji_Presentation}|\p{Extended_Pictographic}️)(?:\p{Emoji_Modifier}|️|[\u{E0020}-\u{E007F}]|‍(?:\p{Emoji_Presentation}|\p{Extended_Pictographic})️?)*)$/u;
const graphemes = new Intl.Segmenter(LOCALE, { granularity: 'grapheme' });

/** Wie EmojiOnly.kt: 1–3 Emojis (und Leerzeichen) → Anzahl, sonst 0. */
function emojiCount(text) {
  const t = (text || '').trim();
  if (!t || t.length > 80) return 0;
  let n = 0;
  for (const { segment } of graphemes.segment(t)) {
    if (/^\s+$/u.test(segment)) continue;
    if (!EMOJI_SEGMENT.test(segment) || ++n > 3) return 0;
  }
  return n;
}

/**
 * Fehlertext für die Anzeige. Electron stellt Fehlern aus dem Hauptprozess „Error invoking
 * remote method 'rpc': Error: “ voran; die eigentliche Meldung (dort schon übersetzt) steht dahinter.
 */
function errorText(e) {
  return String(e?.message ?? e).replace(/^Error invoking remote method '[^']*': (?:\w*Error: )?/, '');
}

/**
 * Kann die App auf dem Handy das (Funktionsstufe, phonecompat.js)? Solange die Stufe unbekannt ist:
 * ja. Gesperrte Knöpfe sagen im Tooltip, dass die App auf dem Handy dafür zu alt ist.
 */
function canUse(feature) {
  // Im Browser kann der Browser selbst etwas nicht (etwa Anrufe ohne WebCodecs) – dann gesperrt wie bei alter App.
  if (S.app?.unsupported?.includes(feature)) return false;
  return MeshPhoneCompat.supports(S.app?.phoneApi ?? null, feature);
}

function lockTitle(feature, title) {
  if (S.app?.unsupported?.includes(feature)) return `${title} – ${t('web_unsupported')}`;
  return canUse(feature) ? title : `${title} – ${t('needs_update')}`;
}

/** Wohin Dialoge und Vollbildansichten kommen. */
function overlayRoot() {
  return document.body;
}

/** Name des Absenders für Anzeigen außerhalb der Blase. */
function senderOf(m) {
  return m.outgoing ? t('you') : m.sender || '';
}

/**
 * Nachricht des offenen Chats nach ID – über eine Tabelle, die je Stand von S.msgs (neues Array bei jeder Änderung) einmal
 * entsteht. Vorher suchte jede Zeile mit Zitat die ganze Liste ab (quadratisch).
 */
const MSG_INDEX = { list: null, root: null, map: new Map() };
function msgById(id) {
  // Im Thread gehört die Wurzel dazu (sie steht oben in der Ansicht, nicht in S.msgs).
  const root = S.thread?.rootMessage || null;
  if (MSG_INDEX.list !== S.msgs || MSG_INDEX.root !== root) {
    MSG_INDEX.list = S.msgs;
    MSG_INDEX.root = root;
    MSG_INDEX.map = new Map(S.msgs.map((m) => [m.id, m]));
    if (root) MSG_INDEX.map.set(root.id, root);
  }
  return (id && MSG_INDEX.map.get(id)) || null;
}

/** Was die Ansicht gerade zeigt: im Thread die Wurzel samt Antworten, sonst die Haupt-Timeline (etwa fürs Vollbild). */
function viewMessages() {
  const root = S.thread?.rootMessage;
  return root ? [root, ...S.msgs] : S.msgs;
}

/** Kennung der Ansicht: der Chat bzw. ein Thread darin – wechselt sie, baut der Verlauf neu auf. */
function viewKey() {
  return S.thread ? `${S.open}\n${S.thread.root}` : S.open;
}

/** Entwurf der Ansicht: Chat und jeder Thread darin haben ihren eigenen (threads.js). */
function draftKey() {
  return MeshThreads.draftKey(S.open, threadRootNow());
}

/**
 * Haupt-Timeline des offenen Chats bearbeiten (fn synchron, ohne zu zeichnen) – auch, während ein Thread sie verdeckt: Dann
 * steht sie für fn kurz in S.msgs und S.hasMore, danach wieder in S.thread.main.
 */
function withMain(fn) {
  const th = S.thread;
  if (!th) return fn();
  const view = { msgs: S.msgs, hasMore: S.hasMore, loadingMore: S.loadingMore };
  S.msgs = th.main.msgs;
  S.hasMore = th.main.hasMore;
  S.loadingMore = false;
  try {
    return fn();
  } finally {
    th.main.msgs = S.msgs;
    th.main.hasMore = S.hasMore;
    S.msgs = view.msgs;
    S.hasMore = view.hasMore;
    S.loadingMore = view.loadingMore;
  }
}

/** Nachricht in die Mitte holen und kurz aufleuchten lassen. */
function scrollToMessage(id) {
  const el = document.querySelector(`.msg[data-id="${CSS.escape(id)}"], .msg[data-ids~="${CSS.escape(id)}"]`);
  if (!el) return;
  el.scrollIntoView({ block: 'center', behavior: 'smooth' });
  el.classList.remove('flash');
  void el.offsetWidth;
  el.classList.add('flash');
}

/**
 * Hinweis unten in der Mitte. action {label, run}: mit Knopf wie die Snackbar der App („Rückgängig“) – dann etwas länger da
 * und anklickbar; ein Klick führt run aus und blendet den Hinweis aus.
 */
function toast(text, { action = null } = {}) {
  const el = document.getElementById('toast');
  el.classList.toggle('with-action', !!action);
  if (action) {
    const btn = h('button', { class: 'toast-action', type: 'button' }, action.label);
    btn.onclick = () => {
      clearTimeout(toast.timer);
      MeshMotion.hide(el);
      action.run();
    };
    el.replaceChildren(h('span', {}, text), btn);
  } else {
    el.textContent = text;
  }
  // Über der Eingabe des offenen Chats (auch wenn sie mehrzeilig ist oder eine Antwort zeigt), sonst am unteren Rand.
  const composer = document.getElementById('composer')?.getBoundingClientRect();
  if (composer?.height) el.style.setProperty('--toast-bottom', `${Math.round(window.innerHeight - composer.top + 8)}px`);
  else el.style.removeProperty('--toast-bottom');
  // Blendet unten ein; ein neuer Hinweis, während der alte noch ausblendet, holt ihn zurück (motion.js).
  MeshMotion.show(el);
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => MeshMotion.hide(el), action ? 6000 : 3500);
}

/** Offene Menüs, Reaktionen und die Emoji-Auswahl schließen – sie blenden kurz aus (motion.js). */
function closeFloating() {
  document.querySelectorAll('.popover:not(.leaving), .menu:not(.leaving), .emoji-panel:not(.leaving)').forEach((el) => el.remove());
  // „+“ der Chatliste wird wieder zum „+“ (sein Menü ist zu).
  document.querySelectorAll('.fab-btn.open').forEach((b) => {
    b.classList.remove('open');
    b.setAttribute('aria-expanded', 'false');
  });
  document.querySelectorAll('.msg.menu-open, .chat-row.menu-open').forEach((el) => el.classList.remove('menu-open'));
}

/**
 * Umschalter wie bei WhatsApp am Computer: Ist das Menü (selector) schon offen, schließt der erneute Klick auf seinen
 * Knopf es nur – true heißt „nicht neu öffnen“. Alles andere Schwebende schließt in jedem Fall.
 */
function toggledShut(selector) {
  // Ein Menü, das gerade ausblendet (.leaving), zählt nicht mehr als offen.
  const open = document.querySelector(`${selector}:not(.leaving)`);
  closeFloating();
  return !!open;
}

/**
 * Umschalter je Knopf (Antwort-Knöpfe an der Nachricht): Hängt das offene Menü, die Reaktionen oder die Emoji-Auswahl
 * an genau diesem Knopf (placeNear merkt es sich), schließt der erneute Klick nur – true heißt „nicht neu öffnen“.
 */
function anchorShut(anchor) {
  const open = anchor instanceof Element ? anchor._float : null;
  const was = !!open && open.isConnected && !open.classList.contains('leaving');
  closeFloating();
  return was;
}

/**
 * el fest neben anchor (Element oder schon gemessenes Rechteck, etwa von einem inzwischen geschlossenen Menü). Gemessen
 * wird die Größe ohne die laufende Einblend-Animation (offsetWidth); das Menü wächst aus der Ecke am Anker.
 */
/** Oberste Stelle für Menüs und Popover: unter der eigenen Titelleiste am Computer (titlebar.js), sonst 8 px. */
function floatTop() {
  return 8 + (parseFloat(getComputedStyle(document.body).getPropertyValue('--titlebar-h')) || 0);
}

function placeNear(el, anchor, above = true) {
  document.body.append(el);
  if (anchor instanceof Element) anchor._float = el;
  const a = anchor instanceof Element ? anchor.getBoundingClientRect() : anchor;
  const w = el.offsetWidth;
  const hgt = el.offsetHeight;
  const minTop = floatTop();
  let left = Math.min(Math.max(8, a.left + a.width / 2 - w / 2), window.innerWidth - w - 8);
  let top = above ? a.top - hgt - 8 : a.bottom + 6;
  if (top < minTop) top = a.bottom + 6;
  if (top + hgt > window.innerHeight - 8) top = Math.max(minTop, a.top - hgt - 8);
  // Steht der Anker selbst schon oben aus dem Bild (weggescrollt): wenigstens ganz zu sehen, nie unter der Titelleiste.
  top = Math.max(minTop, top);
  el.style.left = `${left}px`;
  el.style.top = `${top}px`;
  const originX = Math.min(Math.max(0, a.left + a.width / 2 - left), w);
  el.style.transformOrigin = `${Math.round(originX)}px ${top < a.top ? '100%' : '0'}`;
}

/** Rückfrage mit Abbrechen und [confirm]; ohne [text] nur die Überschrift. [onCancel] auch bei Klick daneben. */
function dialog({ title, text, confirm, cancel: cancelLabel = t('cancel'), danger, onConfirm, onCancel, extra = null }) {
  const cancel = () => {
    overlay.remove();
    onCancel?.();
  };
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && cancel() },
    h(
      'div',
      { class: 'dialog', role: 'dialog' },
      h('h3', {}, title),
      text ? h('p', {}, text) : null,
      // Zusätzliches unter dem Text, etwa „Auch melden“ beim Blockieren im Netz (netblock.js).
      extra,
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: cancel }, cancelLabel),
        h('button', { class: danger ? 'danger' : '', onclick: () => { overlay.remove(); onConfirm(); } }, confirm),
      ),
    ),
  );
  document.body.append(overlay);
  return overlay;
}

// ------------------------------------------------------------------ Kopplung

function renderPairing() {
  // Neu auf der Kopplungsseite (abgemeldet, erster Start): blendet ein – nicht beim Nachziehen des Countdowns.
  const entering = S.layout !== 'pair';
  S.layout = 'pair';
  if (entering) requestAnimationFrame(() => MeshMotion.enter(document.querySelector('#root > .pair'), [{ opacity: 0 }, { opacity: 1 }], MeshMotion.DUR.slow));
  const st = S.app;
  const minutes = Math.max(1, Math.round((st.pairing.expires - Date.now()) / 60000));
  const root = document.getElementById('root');
  root.replaceChildren(
    h(
      'div',
      { class: 'pair' },
      h(
        'div',
        { class: 'pair-card' },
        h(
          'div',
          {},
          h('div', { class: 'pair-brand' }, h('img', { src: LOGO, alt: '' }), 'MeshUp'),
          h('h1', {}, t(st.web ? 'web_pair_title' : 'pair_title')),
          h(
            'ol',
            {},
            h('li', {}, h('span', {}, parts('pair_step_open', { app: h('b', {}, 'MeshUp') }))),
            h(
              'li',
              {},
              h('span', {}, parts('pair_step_menu', { menu: h('span', { class: 'kbd' }, t('menu'), icon('more')), linked: h('b', {}, t('linked_devices')) })),
            ),
            h('li', {}, h('span', {}, parts('pair_step_scan', { add: h('b', {}, t('link_device')) }))),
          ),
          st.web ? webPairNotes(st) : h('div', { class: 'pair-note' }, icon('lock'), h('span', {}, t('pair_note'))),
        ),
        h(
          'div',
          { class: 'qr-box' },
          h('div', { class: 'qr' }, h('img', { src: st.pairing.qr, alt: t('qr_alt') }), h('img', { class: 'logo', src: LOGO, alt: '' })),
          h('div', { class: 'qr-meta' }, t('code_expires', { count: minutes })),
          h('button', { class: 'link-btn', onclick: () => api.refreshPairing().then(onState) }, t('new_code')),
          st.web ? relayState(st) : h('div', { class: 'addresses', title: t('addresses_title') }, st.pairing.addresses.join(' · ') || t('no_network')),
          st.otherPhone ? h('div', { class: 'pair-other' }, icon('phone'), h('span', {}, t('pair_other_trying', { name: st.otherPhone.name || t('unknown_phone') }))) : null,
        ),
      ),
    ),
  );
}

/**
 * MeshUp im Browser: Das Handy verbindet sich über den Mesh-Node statt im lokalen Netz; der Code kommt von der
 * Seite (Hinweis für fremde Computer); das Handy braucht dafür eine aktuelle App.
 */
function webPairNotes(st) {
  return h(
    'div',
    { class: 'pair-web' },
    h('div', { class: 'pair-note' }, icon('lock'), h('span', {}, t('web_pair_note', { node: st.relay?.label || '' }))),
    h('div', { class: 'pair-note' }, icon('phone'), h('span', {}, t('web_pair_requires'), ' ', h('button', { class: 'link-btn', onclick: () => api.openExternal(st.updateUrl) }, t('outdated_download')))),
    h('div', { class: 'pair-note' }, icon('info'), h('span', {}, t('web_origin_note', { origin: st.origin || '' }))),
  );
}

/** Unter dem QR-Code im Browser: über welchen Mesh-Node – und ob er gerade erreichbar ist. */
function relayState(st) {
  const online = st.relay?.state === 'online';
  return h('div', { class: `relay-state${online ? '' : ' offline'}`, title: st.relay?.url || '' }, t(online ? 'web_relay_online' : 'web_relay_offline', { node: st.relay?.label || '' }));
}

// ------------------------------------------------------------------ Hauptansicht

function renderMain() {
  if (S.layout !== 'main') {
    // Von der Kopplungsseite (gerade gekoppelt) bzw. beim Start: die Hauptansicht blendet ein.
    const fromPairing = S.layout === 'pair';
    S.layout = 'main';
    const app = h(
      'div',
      { class: 'app' },
      h('nav', { class: 'rail', id: 'rail', 'aria-label': t('menu') }),
      h('aside', { class: 'sidebar', id: 'sidebar' }),
      h('main', { class: 'conversation', id: 'conversation' }),
    );
    document.getElementById('root').replaceChildren(app);
    MeshMotion.enter(app, fromPairing ? [{ opacity: 0, transform: 'scale(0.98)' }, { opacity: 1, transform: 'none' }] : [{ opacity: 0 }, { opacity: 1 }], MeshMotion.DUR.slow);
  }
  renderSidebar();
  renderConversation();
}

function renderSidebar() {
  const side = document.getElementById('sidebar');
  if (!side) return;
  // Neue Ansicht (Neuer Chat, Status, Markierte bzw. zurück zu den Chats): gleitet herein wie bei WhatsApp Web.
  const switched = side.dataset.mode !== undefined && side.dataset.mode !== S.sideMode;
  const back = switched && S.sideMode === 'chats';
  side.dataset.mode = S.sideMode;
  if (switched) {
    requestAnimationFrame(() => {
      for (const el of side.children) MeshMotion.enter(el, [{ opacity: 0, transform: `translateX(${back ? 16 : -16}px)` }, { opacity: 1, transform: 'none' }], MeshMotion.DUR.slow);
    });
  }
  refreshRail();
  if (S.sideMode === 'calls' || S.sideMode === 'communities' || S.sideMode === 'settings' || S.sideMode === 'profile') return side.replaceChildren(...navSidebar());
  if (S.sideMode === 'contacts') return side.replaceChildren(...contactsSidebar());
  if (S.sideMode === 'status') return side.replaceChildren(...statusSidebar());
  // Stufe 62: Feed (feed.js).
  if (S.sideMode === 'feed') return side.replaceChildren(...feedSidebar().filter(Boolean));
  if (S.sideMode === 'starred') return side.replaceChildren(...starredSidebar());
  if (S.sideMode === 'archived') return renderArchivedSidebar(side);
  if (S.sideMode === 'listEdit') return side.replaceChildren(...chatListEditSidebar());
  const st = S.app;
  // Wer gerade im Suchfeld tippt, tippt nach dem Neuzeichnen (neuer Stand vom Handy) dort weiter.
  const typing = document.activeElement?.id === 'search' ? document.activeElement : null;
  const caret = typing ? [typing.selectionStart, typing.selectionEnd] : null;
  // Wie die App: oben „MeshUp“ in der Titelfarbe; Profil und Status stehen jetzt in der Leiste links (nav.js).
  const head = h(
    'div',
    { class: 'side-head' },
    h('h2', { class: 'brand' }, 'MeshUp'),
    newChatButton(st),
    h('button', { class: 'icon-btn', title: t('menu'), onclick: (e) => { e.stopPropagation(); openMainMenu(e.currentTarget); } }, icon('more')),
  );
  const banner = linkBanner(st);
  const search = h(
    'label',
    { class: 'search' },
    icon('search'),
    h('input', {
      id: 'search',
      type: 'search',
      placeholder: t('search'),
      value: S.query,
      oninput: (e) => {
        S.query = e.target.value;
        searchMessages();
        renderChatList();
      },
    }),
  );
  // Die Chips setzt renderChatList (refreshFilterChips) – sie hängen an den Zahlen der Liste. Passen sie nicht in die Breite,
  // scrollen sie seitlich (auch mit dem Mausrad), rechts blendet die Reihe dann aus.
  const filters = h('div', { class: 'filters', id: 'chat-filters', role: 'toolbar', 'aria-label': t('filter_label'), onscroll: () => markChipOverflow(filters) });
  filters.addEventListener(
    'wheel',
    (e) => {
      if (Math.abs(e.deltaY) <= Math.abs(e.deltaX) || filters.scrollWidth <= filters.clientWidth) return;
      e.preventDefault();
      filters.scrollLeft += e.deltaY;
    },
    { passive: false },
  );
  // Die Liste selbst bleibt stehen (renderChatList aktualisiert nur, was sich geändert hat).
  const list = document.getElementById('chat-list') || h('div', { class: 'chat-list', id: 'chat-list' });
  side.replaceChildren(...[head, banner, outdatedBanner(st), otherPhoneNote(st), search, filters, list].filter(Boolean));
  if (typing) {
    const input = document.getElementById('search');
    input.focus({ preventScroll: true });
    input.setSelectionRange(...caret);
  }
  renderChatList();
  return undefined;
}

/**
 * Filter-Chips über der Chatliste wie in der App (M3 Expressive, chatlist.js): der gewählte mit Haken, „Ungelesen“ mit der
 * Zahl ungelesener Chats, je Netz mit Chats ein Chip mit seiner Ungelesen-Zahl (gewählt statt des Filters) – ab Stufe 55 an
 * seinem Platz in der Reihenfolge vom Handy (mit Menü, ausblendbar), sonst fest hinter den Listen.
 */
function filterChips() {
  const net = chatNetNow();
  const unread = MeshChatList.unreadCount(S.chats);
  const filter = chatFilterNow();
  const nets = MeshChatList.networks(S.chats);
  const byNet = new Map(nets.map((n) => [n.network, n]));
  const netsInOrder = canOrderNetChips();
  const chip = (on, label, count, onclick, iconName = null, attrs = {}) =>
    h(
      'button',
      { class: `chip${on ? ' on' : ''}`, 'aria-pressed': String(on), onclick, ...attrs },
      on ? icon('check', 'chip-icon') : iconName ? icon(iconName, 'chip-icon') : null,
      h('span', {}, label),
      count > 0 ? h('span', { class: 'chip-count' }, count > 99 ? '99+' : String(count)) : null,
    );
  // Netz-Chip: gewählt statt des Filters, ein zweiter Klick nimmt ihn zurück; ab Stufe 55 mit Menü (chatlists.js).
  const netChip = (n) =>
    chip(net === n.network, n.label, n.unread, () => setChatFilter(MeshChatList.listOf(filter) ? 'all' : filter, net === n.network ? null : n.network), 'bridge', {
      'data-net': n.network,
      oncontextmenu: netsInOrder ? (ev) => openFilterChipMenu(MeshChatList.netKey(n.network), ev) : null,
    });
  return [
    // „Alle“ immer vorn; Rechtsklick blendet ausgeblendete wieder ein (Stufe 54, chatlists.js).
    chip(filter === 'all' && !net, t('filter_all'), 0, () => setChatFilter('all'), null, { 'data-filter': 'all', oncontextmenu: (e) => openAllChipMenu(e) }),
    // Danach Ungelesen, Favoriten, Gruppen, ab Stufe 55 die Netze und die eigenen Listen (Stufe 45) – ab Stufe 54 in der
    // Reihenfolge vom Handy, ohne ausgeblendete; Rechtsklick: nach links/rechts, ausblenden (chatlists.js). Am Ende „+“.
    ...chatFilterEntries().map((e) => {
      if (e.list) return chatListChip(e.list, net ? null : filter);
      if (e.net) return byNet.has(e.net) ? netChip(byNet.get(e.net)) : null;
      return chip(filter === e.builtin && !net, t(`filter_${e.builtin}`), e.builtin === 'unread' ? unread : 0, () => setChatFilter(e.builtin), null, {
        'data-filter': e.builtin,
        oncontextmenu: (ev) => openFilterChipMenu(e.key, ev),
      });
    }),
    // Handy vor Stufe 55: die Netze fest hinter den Listen, ohne Menü.
    ...(netsInOrder ? [] : nets.map(netChip)),
    newChatListChip(),
  ];
}

/**
 * Filter, der gerade gilt (chatlist.js activeFilter): eine eigene Liste nur, solange es sie gibt – sonst „Alle“. Ältere Handys
 * (vor Stufe 45) kennen keine Listen.
 */
function chatFilterNow() {
  return MeshChatList.activeFilter(S.filter, canUse('chatLists') ? S.chatLists : [], chatFiltersNow().hidden, S.netFilter);
}

/**
 * Gewählter Netz-Chip, wie er gilt (chatlist.js activeNet): nur solange das Netz Chats hat und – ab Stufe 55 – sein Chip nicht
 * ausgeblendet ist; ausgeblendet gilt „Alle“ ([chatFilterNow]), gemerkt bleibt er.
 */
function chatNetNow() {
  return MeshChatList.activeNet(S.chats, S.netFilter, chatFiltersNow().hidden);
}

/** Chips nur neu bauen, wenn sich ihr Stand ändert (Zahlen, Netze) – die Chatliste kommt bei jedem Ereignis. */
function refreshFilterChips() {
  const box = document.getElementById('chat-filters');
  if (!box) return;
  const sig = JSON.stringify([
    chatFilterNow(),
    chatNetNow(),
    MeshChatList.unreadCount(S.chats),
    MeshChatList.networks(S.chats),
    // Stufe 45: die eigenen Listen, ob das Handy sie kann und ob es verbunden ist („+“); Stufe 54: Reihenfolge, ausgeblendete.
    canUse('chatLists') ? S.chatLists : null,
    canUse('chatFilters') ? S.chatFilters : null,
    !!S.app?.connected,
    S.app?.phoneApi ?? null,
  ]);
  if (box._sig === sig) return;
  box._sig = sig;
  setChildren(box, filterChips());
  // Der gewählte Chip (etwa ein Netz rechts) bleibt im Bild.
  const on = box.querySelector('.chip.on');
  if (on && (on.offsetLeft < box.scrollLeft || on.offsetLeft + on.offsetWidth > box.scrollLeft + box.clientWidth)) box.scrollLeft = on.offsetLeft - 12;
  markChipOverflow(box);
}

/** Reihe der Chips rechts ausblenden, solange dort noch welche verborgen sind. */
function markChipOverflow(box) {
  box.classList.toggle('more', box.scrollLeft + box.clientWidth < box.scrollWidth - 1);
}

/**
 * „+“ oben in der Chatliste wie das FAB-Menü der App (M3 Expressive): klappt zu Neuer Chat, Neue Gruppe und Neuer Broadcast
 * auf (Kontakt per QR-Code hinzufügen gibt es nur am Handy); das „+“ wird solange zum ✕.
 */
function newChatButton(st) {
  const btn = h(
    'button',
    { class: 'icon-btn fab-btn', title: t('new_menu'), 'aria-label': t('new_menu'), 'aria-haspopup': 'menu', 'aria-expanded': 'false', disabled: !st.connected || !canUse('contacts') },
    h('span', { class: 'fab-ic fab-add' }, icon('chatAdd')),
    h('span', { class: 'fab-ic fab-close' }, icon('close')),
  );
  btn.onclick = (e) => {
    e.stopPropagation();
    openNewMenu(btn);
  };
  return btn;
}

function openNewMenu(anchor) {
  if (toggledShut('.menu.fab-menu')) return;
  const item = (iconName, label, feature, run) =>
    h(
      'button',
      {
        role: 'menuitem',
        disabled: !canUse(feature),
        title: canUse(feature) ? null : lockTitle(feature, label),
        onclick: () => {
          closeFloating();
          run();
        },
      },
      icon(iconName),
      h('span', {}, label),
    );
  const menu = h(
    'div',
    { class: 'menu fab-menu', role: 'menu', 'aria-label': t('new_menu') },
    item('chatAdd', t('new_chat'), 'contacts', () => showContacts()),
    item('group', t('new_group'), 'groups', () => newGroup()),
    canUse('broadcast') ? item('broadcast', t('new_broadcast'), 'broadcast', () => newBroadcast()) : null,
  );
  anchor.classList.add('open');
  anchor.setAttribute('aria-expanded', 'true');
  placeNear(menu, anchor, false);
  menu.querySelector('button:not([disabled])')?.focus({ preventScroll: true });
}

/**
 * Archiv wie in der App (ArchivedChatsScreen, Stufe 44): Zurück-Pfeil und „Archiviert“, darunter der Hinweis, dass sie
 * archiviert bleiben, und die archivierten Chats (dieselben Zeilen und dasselbe Menü wie in der Liste).
 */
function renderArchivedSidebar(side) {
  const head = h(
    'div',
    { class: 'side-head sub' },
    h('button', { class: 'icon-btn', title: t('back'), 'aria-label': t('back'), onclick: () => leaveArchive() }, icon('back')),
    h('h2', {}, t('archived')),
  );
  const hint = h('div', { class: 'archive-hint', id: 'archive-hint' }, archiveHintText());
  const list = document.getElementById('chat-list') || h('div', { class: 'chat-list', id: 'chat-list' });
  side.replaceChildren(head, hint, list);
  renderChatList();
}

function archiveHintText() {
  return MeshChatList.archiveSummary(S.chats) ? t('archived_hint') : t('archived_empty');
}

function openArchive() {
  closeFloating();
  S.sideMode = 'archived';
  renderSidebar();
}

function leaveArchive() {
  S.sideMode = 'chats';
  renderSidebar();
}

/**
 * „Archiviert“ oben in der Chatliste (wie in der App ArchivedEntry): Archiv-Symbol auf tonaler Fläche, rechts die Zahl – die
 * ungelesenen in der Akzentfarbe, sonst alle. Nur ohne Suche und Filter und wenn es Archiviertes gibt.
 */
function archivedEntryEl() {
  if (S.query.trim() || chatFilterNow() !== 'all' || chatNetNow()) return null;
  const n = MeshChatList.archiveCount(MeshChatList.archiveSummary(S.chats));
  if (!n) return null;
  const label = n.unread ? t('archived_unread', { count: n.count }) : t('archived_count', { count: n.count });
  const sig = JSON.stringify([n, isDark()]);
  if (CL.archived?._sig === sig) return CL.archived;
  const open = () => openArchive();
  const el = h(
    'div',
    {
      class: 'chat-row archived-entry',
      role: 'button',
      tabindex: '0',
      'aria-label': `${t('archived')}, ${label}`,
      onclick: open,
      onkeydown: (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          open();
        }
      },
    },
    h('span', { class: 'archive-ic' }, icon('archive')),
    h('div', { class: 'body' }, h('div', { class: 'line' }, h('span', { class: 'title' }, t('archived')), h('span', { class: `archive-count${n.unread ? ' unread' : ''}`, title: label }, String(n.count)))),
  );
  el._sig = sig;
  CL.archived = el;
  return el;
}

/**
 * Hinweis, solange das Handy nicht verbunden ist – ehrlich: Wartet der Computer, schläft das Handy
 * (keine Lebenszeichen mehr) oder ist die Verbindung abgerissen? Dazu, ob es geweckt wurde.
 */
/**
 * Gerade gestartet und das Handy meldet sich meist gleich: so lange weder „Warte auf …“ noch „Chats erscheinen, sobald …“
 * (sonst blitzt beides bei jedem Start kurz auf und schiebt die Liste) – stattdessen Platzhalter.
 */
const STARTED = Date.now();
const START_GRACE_MS = 1500;

function startGrace(st) {
  if (st.connected || (st.link?.state || 'waiting') !== 'waiting' || st.otherPhone) return false;
  const left = STARTED + START_GRACE_MS - Date.now();
  if (left <= 0) return false;
  clearTimeout(startGrace.timer);
  startGrace.timer = setTimeout(() => {
    if (S.layout === 'main' && !S.app?.connected) renderSidebar();
  }, left + 20);
  return true;
}

function linkBanner(st) {
  if (st.connected || startGrace(st)) return null;
  const state = st.link?.state || 'waiting';
  const name = st.phone?.name;
  let title = t('waiting_for', { phone: name || t('your_phone') });
  let hint = t(st.web ? 'web_offline_hint' : 'offline_hint');
  if (state === 'node') {
    // Nur im Browser: Der Mesh-Node selbst ist nicht erreichbar.
    title = t('web_node_title', { node: st.relay?.label || '' });
    hint = t('web_node_hint');
  } else if (state === 'sleeping') {
    title = t('link_sleeping', { phone: name || t('your_phone_start') });
    hint = t('link_sleeping_hint');
  } else if (state === 'lost') {
    title = t('link_lost', { phone: name || t('your_phone') });
    hint = t('link_lost_hint');
  }
  const wake = st.link?.wake;
  const woke = wake && Date.now() - wake.at < 5 * 60000 ? h('span', { class: 'wake-note' }, wake.ok ? t('wake_sent') : t('wake_failed')) : null;
  const wakeBtn = st.canWake
    ? h('button', { class: 'link-btn', onclick: (e) => { e.currentTarget.disabled = true; api.wakePhone().then(onState).catch(() => {}); } }, t('wake_now'))
    : null;
  return h('div', { class: `offline ${state}` }, h('div', { class: 'spinner' }), h('div', {}, h('strong', {}, title), h('span', {}, hint), woke, wakeBtn));
}

/** MeshUp auf dem Handy ist zu alt für Funktionen dieses Computers: Hinweis mit Link zur Nightly. */
function outdatedBanner(st) {
  if (!st.connected || !st.outdated) return null;
  return h(
    'div',
    { class: 'phone-banner' },
    h('div', { class: 'pb-icon' }, icon('phone')),
    h(
      'div',
      { class: 'pb-text' },
      h('strong', {}, t('outdated_title')),
      h('span', {}, st.phoneVersion ? t('outdated_version', { version: st.phoneVersion }) : t('outdated_text')),
      h('button', { class: 'link-btn', title: st.updateUrl, onclick: () => api.openExternal(st.updateUrl) }, t('outdated_download')),
    ),
  );
}

/** Weggeklickte Hinweise „anderes Handy“: Schlüssel bzw. Name → Zeitpunkt (nur in diesem Fenster bzw. Browser). */
const OTHER_PHONE_DISMISSED = 'otherPhoneDismissed';
/** So lange bleibt ein weggeklicktes Handy still; versucht es danach weiter, erscheint der Hinweis wieder. */
const OTHER_PHONE_QUIET_MS = 7 * 24 * 3600 * 1000;

function dismissedOtherPhones() {
  try {
    const v = JSON.parse(localStorage.getItem(OTHER_PHONE_DISMISSED) || '{}');
    return v && typeof v === 'object' ? v : {};
  } catch {
    return {};
  }
}

function otherPhoneId(p) {
  return p.key || `name:${p.name || ''}`;
}

/** Ein anderes Handy versucht sich zu verbinden (abgewiesen) – dezent, mit „Neu koppeln“; lässt sich wegklicken. */
function otherPhoneNote(st) {
  if (!st.otherPhone) return null;
  const id = otherPhoneId(st.otherPhone);
  const dismissedAt = dismissedOtherPhones()[id];
  if (dismissedAt && Date.now() - dismissedAt < OTHER_PHONE_QUIET_MS) return null;
  const note = h(
    'div',
    { class: 'other-phone' },
    h('span', {}, t('other_phone', { name: st.otherPhone.name || t('unknown_phone') })),
    h('button', { class: 'link-btn', onclick: () => openRelinkDialog() }, t('relink')),
    h(
      'button',
      {
        class: 'icon-btn other-phone-close',
        title: t('dismiss'),
        'aria-label': t('dismiss'),
        onclick: () => {
          const all = dismissedOtherPhones();
          all[id] = Date.now();
          // Alte Einträge nicht ewig mitschleppen.
          for (const [k, at] of Object.entries(all)) if (Date.now() - at > OTHER_PHONE_QUIET_MS) delete all[k];
          try {
            localStorage.setItem(OTHER_PHONE_DISMISSED, JSON.stringify(all));
          } catch {
            /* Speicher gesperrt: dann nur bis zum nächsten Neuzeichnen weg. */
          }
          note.remove();
        },
      },
      icon('close'),
    ),
  );
  return note;
}

/** QR-Code für ein anderes Handy; das bisherige bleibt gekoppelt, bis das neue gescannt hat. */
function openRelinkDialog() {
  closeFloating();
  document.querySelector('.overlay.relink')?.remove();
  const overlay = h(
    'div',
    { class: 'overlay relink', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog relink-dialog', role: 'dialog' },
      h('h3', {}, t('relink_title')),
      h('p', {}, t('relink_text', { phone: S.app.phone?.name || t('your_phone_start') })),
      h('div', { class: 'qr' }, h('img', { class: 'relink-qr', alt: t('qr_alt') }), h('img', { class: 'logo', src: LOGO, alt: '' })),
      h('div', { class: 'qr-meta relink-meta' }),
      h(
        'div',
        { class: 'buttons' },
        h('button', { onclick: () => api.refreshPairing().then(onState) }, t('new_code')),
        h('button', { onclick: () => overlay.remove() }, t('close')),
      ),
    ),
  );
  overlay.dataset.phone = S.app.phone?.key || '';
  document.body.append(overlay);
  refreshRelinkDialog();
}

/** Neuer Code bzw. neues Handy gekoppelt: Dialog nachziehen oder schließen. */
function refreshRelinkDialog() {
  const overlay = document.querySelector('.overlay.relink');
  if (!overlay) return;
  const st = S.app;
  if (!st?.paired) {
    overlay.remove();
    return;
  }
  if (overlay.dataset.phone !== (st.phone?.key || '')) {
    overlay.remove();
    toast(t('relinked', { phone: st.phone?.name || t('your_phone_start') }));
    return;
  }
  const qr = overlay.querySelector('.relink-qr');
  // Im Browser fehlt der QR-Code im Zustand, solange schon ein Handy gekoppelt ist (die Bibliothek kommt erst jetzt).
  if (st.pairing.qr) qr.src = st.pairing.qr;
  else api.pairingQr?.().then((svg) => svg && qr.isConnected && (qr.src = svg)).catch(() => {});
  overlay.querySelector('.relink-meta').textContent = t('code_expires', { count: Math.max(1, Math.round((st.pairing.expires - Date.now()) / 60000)) });
}

function openMainMenu(anchor) {
  if (toggledShut('.menu.main-menu')) return;
  const st = S.app;
  const phone = st.phone;
  // Eintrag mit Symbol; feature: nötige Funktion der App auf dem Handy (sonst gesperrt mit Erklärung).
  const mainItem = (iconName, label, onClick, feature = null) =>
    h('button', { disabled: !!feature && !canUse(feature), title: feature && !canUse(feature) ? t('needs_update') : null, onclick: onClick }, icon(iconName), h('span', {}, label));
  const menu = h(
    'div',
    { class: 'menu with-icons main-menu' },
    h(
      'div',
      { class: 'menu-info' },
      h('div', {}, h('b', {}, phone?.name || t('phone')), ` · ${st.connected ? t('connected') : t('not_connected')}`),
      st.phoneVersion ? h('div', {}, t('phone_version', { version: st.phoneVersion })) : null,
      h('div', {}, t(st.web ? 'web_this_browser' : 'this_computer', { name: st.name })),
      st.web ? h('div', { class: 'web-origin' }, t('web_origin_short', { origin: st.origin || '', node: st.relay?.label || '' })) : null,
    ),
    st.connected ? mainItem('chatAdd', t('new_chat'), () => showContacts(), 'contacts') : null,
    st.connected ? mainItem('group', t('new_group'), () => newGroup(), 'groups') : null,
    st.connected ? mainItem('broadcast', t('new_broadcast'), () => newBroadcast(), 'broadcast') : null,
    // Stufe 46: „Neue Community“ (communities.js) – ohne Netz, das es kann, sagt der Dialog es.
    st.connected ? mainItem('community', t('community_new'), () => newCommunityDialog(), 'communities') : null,
    st.connected ? mainItem('star', t('starred_messages'), () => showStarred()) : null,
    // Wie in der App nur, solange jemand (auch ich) seinen Live-Standort teilt: die Karte mit allen (map.js).
    st.connected && liveRunning() ? mainItem('place', t('live_locations'), () => openLiveMap()) : null,
    mainItem('search', t('search_chats'), () => { closeFloating(); document.getElementById('search')?.focus(); }),
    h('div', { class: 'menu-sep' }),
    mainItem('phone', t('relink'), () => openRelinkDialog()),
    mainItem('settings', t('settings'), () => showSection('settings')),
    h('button', { class: 'danger', onclick: () => confirmUnlink() }, icon('logout'), h('span', {}, t(st.web ? 'web_logout' : 'unlink'))),
  );
  placeNear(menu, anchor, false);
}

/** Entkoppeln (am Computer) bzw. Abmelden (im Browser – löscht alles, was dieser Browser gespeichert hat). */
function confirmUnlink() {
  closeFloating();
  const web = !!S.app?.web;
  dialog({
    title: t(web ? 'web_logout_title' : 'unlink_title'),
    text: t(web ? 'web_logout_text' : 'unlink_text'),
    confirm: t(web ? 'web_logout_confirm' : 'unlink_confirm'),
    danger: true,
    onConfirm: () => api.unlink(),
  });
}

/** Filter der Chatliste wählen und für den nächsten Start merken. */
/** Filter über der Chatliste wählen; ein gewählter Netz-Chip geht dabei weg (wie in der App). net: Netz-Chip statt Filter. */
function setChatFilter(key, net = null) {
  const active = chatNetNow();
  if (chatFilterNow() === key && S.filter === key && active === net) return;
  S.filter = key;
  S.netFilter = net;
  try {
    localStorage.setItem('chatFilter', key);
    if (net) localStorage.setItem('chatNetFilter', net);
    else localStorage.removeItem('chatNetFilter');
  } catch {
    // nur für diese Sitzung
  }
  renderSidebar();
  MeshMotion.enter(document.getElementById('chat-list'), [{ opacity: 0, transform: 'translateY(6px)' }, { opacity: 1, transform: 'none' }]);
}

/** Zeilen der Liste (chatlist.js): im Archiv die archivierten, sonst die übrigen gefiltert – mit Suchtext auch archivierte. */
function visibleChats() {
  return MeshChatList.visible(S.chats, {
    query: S.sideMode === 'archived' ? '' : S.query,
    filter: chatFilterNow(),
    net: chatNetNow(),
    archive: S.sideMode === 'archived',
    // Die Vorschau zählt auch ohne Markierungen („fett“ findet „*fett*“).
    // Namen gefaltet („sud“ findet „Süd“, textfold.js).
    matches: (c, q) => MeshTextFold.includes(c.title, q) || MeshTextFormat.matches(c.lastText || '', q),
  });
}

function tickIcon(status) {
  switch (status) {
    case STATUS.PENDING:
      return icon('clock', 'tick');
    case STATUS.SENT:
      return icon('check', 'tick');
    case STATUS.DELIVERED:
      return icon('checks', 'tick');
    case STATUS.READ:
      return icon('checks', 'tick read');
    case STATUS.FAILED:
      return icon('error', 'tick failed');
    default:
      return null;
  }
}

/** Filter über der Chatliste (Alle, Ungelesen …): die Liste blendet mit dem neuen Inhalt kurz ein. */
/** Gezeichnete Zeilen der Chatliste je Chat-ID – sie bleiben stehen, nur Geändertes wird neu gezeichnet. */
const CL = { rows: new Map() };

/** Eine Zeile der Chatliste; _av beschreibt das Profilbild (gleich → das alte Element bleibt, nichts blitzt). */
function chatRowEl(c) {
  // „schreibt“ mit drei hüpfenden Punkten davor wie die Tipp-Blase im Chat (style.css .typing-dots), ohne „…“ wie in der App;
  // beim Aufnehmen davor das pulsierende rote Mikro.
  const preview = c.typing
    ? h(
        'span',
        { class: 'typing' },
        c.recording ? icon('mic', 'typing-mic') : null,
        h('span', { class: 'typing-dots small', 'aria-hidden': 'true' }, h('i'), h('i'), h('i')),
        c.recording ? t('list_recording') : t('list_typing'),
      )
    : [
        c.lastOutgoing && c.lastKind !== KIND.SYSTEM ? tickIcon(c.lastStatus) : null,
        // Geteilter Feed-Beitrag: nicht der lange Link, sondern was es ist (wie in der App).
        h('span', {}, MeshFeed.isShareText(c.lastText) ? t('feed_shared_label') : previewNodes(c.lastText, c.lastKind)),
      ];
  // Laufende Status: Ring um das Bild wie in der App – ein Klick darauf öffnet sie (panels.js storyAvatar).
  const ring = storyRingOf(storyKeyOf(c));
  // Netz-Chat: kleines Netz-Symbol unten links am Bild statt der Plakette „über …“ neben dem Namen (Name nur für Tooltip und
  // Bildschirmleser, wie NetAvatarBadge in der App).
  const netName = c.network ? c.netLabel || c.network : null;
  const av = h(
    'div',
    { class: 'avatar-wrap' },
    storyAvatar(storyKeyOf(c), c.avatarId, 49, c.title, c.id, avatarKind(c)),
    c.online ? h('span', { class: 'online-dot', title: t('online') }) : null,
    netName ? h('span', { class: 'net-av-badge', role: 'img', title: t('net_badge_title', { name: netName }), 'aria-label': t('via_network', { name: netName }) }, icon('bridge')) : null,
  );
  wirePeek(av, c.id);
  const row = h(
    'div',
    {
      class: `chat-row${c.id === S.open ? ' active' : ''}${c.unread > 0 ? ' unread' : ''}`,
      tabindex: '0',
      'data-chat': c.id,
      'aria-current': c.id === S.open ? 'true' : null,
      onclick: () => openChat(c.id),
      // Menü zum Chat (chatmenu.js): Rechtsklick, Kontextmenü-Taste bzw. Umschalt+F10, der Pfeil ⌄ beim Überfahren.
      oncontextmenu: (e) => onChatRowContextMenu(e, c.id),
      onkeydown: (e) => {
        if (onChatRowMenuKey(e, c.id)) return;
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          openChat(c.id);
        }
      },
    },
    av,
    h(
      'div',
      { class: 'body' },
      h('div', { class: 'line' }, peekText(h('span', { class: 'title', title: c.title }, c.title), c.id), h('span', { class: 'time' }, chatTime(c.lastTime))),
      h(
        'div',
        { class: 'line' },
        peekText(h('span', { class: 'preview' }, preview), c.id),
        c.groupCall ? h('span', { class: 'call-live', title: t('call_group_running') }, icon('call')) : null,
        c.muted ? icon('muted', 'muted-icon') : null,
        c.pinned ? icon('pin', 'muted-icon') : null,
        // Ungelesene Erwähnung von mir (Stufe 21): rundes „@“ vor der Zahl wie bei WhatsApp.
        c.mention ? h('span', { class: 'badge mention-badge', title: t('mention_badge'), 'aria-label': t('mention_badge') }, '@') : null,
        c.unread > 0 ? h('span', { class: 'badge' }, c.unread > 99 ? '99+' : String(c.unread)) : null,
        chatRowMenuButton(c),
      ),
    ),
  );
  row._av = JSON.stringify([c.avatarId ?? null, c.title, c.id, avatarKind(c), !!c.online, isDark(), ring, netName]);
  return row;
}

/**
 * Vorschau eines Chats wie in der App (ChatPeekDialog): Mit der Maus kurz auf dem Profilbild, dem Namen oder der letzten
 * Nachricht verweilen (am Touchscreen lange aufs Bild drücken) zeigt die letzten Nachrichten als kleine Blasen, ohne den Chat
 * zu öffnen – „more“ liest nur, markiert nichts als gelesen und lässt den offenen Chat am Handy, wie er ist. Darunter
 * „Chat öffnen“.
 */
const PEEK = { timer: 0, close: 0 };
const PEEK_DWELL_MS = 700;
const PEEK_MESSAGES = 12;

/**
 * Verweilen mit der Maus auf el öffnet die Vorschau neben anchor() – beim Bild neben dem Bild, bei Name und letzter Nachricht
 * neben der ganzen Zeile (sonst ginge sie unter dem Zeiger über dem Text auf). anchor wird erst beim Öffnen bestimmt: morph
 * hängt die Teile einer neu gezeichneten Zeile in die stehende Zeile um.
 */
function wirePeekHover(el, id, anchor = () => el) {
  el.addEventListener('pointerenter', (e) => {
    if (e.pointerType !== 'mouse') return;
    clearTimeout(PEEK.timer);
    clearTimeout(PEEK.close);
    if (document.querySelector(`.chat-peek[data-chat="${CSS.escape(id)}"]:not(.leaving)`)) return;
    // Nicht über ein offenes Menü, einen Dialog oder eine andere Auswahl hinweg (die schlösse sonst einfach).
    PEEK.timer = setTimeout(() => {
      if (!document.querySelector('.menu:not(.leaving), .popover:not(.chat-peek):not(.leaving), .emoji-panel:not(.leaving), .overlay')) openPeek(id, anchor());
    }, PEEK_DWELL_MS);
  });
  el.addEventListener('pointerleave', () => {
    clearTimeout(PEEK.timer);
    closePeekSoon();
  });
}

function wirePeek(av, id) {
  wirePeekHover(av, id);
  // Langes Drücken am Touchscreen (kein Rechtsklick – der öffnet weiter das Menü zum Chat).
  av.addEventListener('contextmenu', (e) => {
    if (e.button === 2) return;
    e.preventDefault();
    e.stopPropagation();
    openPeek(id, av);
  });
}

/** Name bzw. letzte Nachricht einer Zeile: Verweilen öffnet die Vorschau neben der Zeile. */
function peekText(el, id) {
  wirePeekHover(el, id, () => el.closest('.chat-row') || el);
  return el;
}

function closePeekSoon() {
  clearTimeout(PEEK.close);
  PEEK.close = setTimeout(() => document.querySelector('.chat-peek:not(.leaving)')?.remove(), 300);
}

async function openPeek(id, anchor) {
  const c = S.chats.find((x) => x.id === id);
  if (!c || !S.app?.connected || !anchor.isConnected) return;
  closeFloating();
  const body = h('div', { class: 'peek-msgs' }, h('div', { class: 'spinner small' }));
  const pop = h(
    'div',
    { class: 'popover chat-peek', role: 'dialog', 'aria-label': t('peek_title', { name: c.title }), 'data-chat': id },
    h('div', { class: 'peek-head' }, avatar(c.avatarId, 40, c.title, c.id, avatarKind(c)), h('div', { class: 'peek-name' }, c.title)),
    body,
    h('div', { class: 'peek-hint' }, t('peek_hint')),
    h(
      'button',
      {
        class: 'peek-open',
        type: 'button',
        onclick: () => {
          closeFloating();
          openChat(id);
        },
      },
      t('peek_open'),
    ),
  );
  pop.addEventListener('pointerenter', () => clearTimeout(PEEK.close));
  pop.addEventListener('pointerleave', closePeekSoon);
  placeBeside(pop, anchor);
  try {
    // Die neuesten Nachrichten (before in der Zukunft) – ohne „open“, also ohne Lesebestätigung.
    const r = await api.rpc('more', { chat: id, before: Date.now() + 86400000, limit: PEEK_MESSAGES });
    if (!pop.isConnected) return;
    const list = (r.messages || []).filter((m) => !m.system).sort((a, b) => a.time - b.time);
    setChildren(body, list.length ? list.map((m) => peekBubble(m, !!c.group)) : h('div', { class: 'peek-empty' }, t('peek_empty')));
    body.scrollTop = body.scrollHeight;
  } catch (e) {
    if (pop.isConnected) setChildren(body, h('div', { class: 'peek-empty' }, errorText(e)));
  }
}

/** Eine Nachricht in der Vorschau: Text bzw. Symbol und Art wie im Zitat, eigene rechts, in Gruppen der Name über fremden. */
function peekBubble(m, group) {
  const info = quoteInfo(m, false);
  return h(
    'div',
    { class: `peek-msg ${m.outgoing ? 'out' : 'in'}` },
    group && !m.outgoing && m.sender ? h('div', { class: 'peek-sender', style: { color: senderColor(m.senderKey) } }, m.sender) : null,
    h('div', { class: `peek-bubble${info.italic ? ' italic' : ''}` }, info.icon ? icon(info.icon, 'q-icon') : null, h('span', {}, previewNodes(info.text, m.kind))),
  );
}

/** Popover rechts neben anchor (oben bündig), passt es nicht, links davon; immer ganz im Fenster. */
function placeBeside(el, anchor) {
  document.body.append(el);
  const a = anchor.getBoundingClientRect();
  const w = el.offsetWidth;
  const hgt = el.offsetHeight;
  let left = a.right + 10;
  if (left + w > window.innerWidth - 8) left = Math.max(8, a.left - w - 10);
  const top = Math.max(floatTop(), Math.min(a.top - 8, window.innerHeight - hgt - 8));
  el.style.left = `${left}px`;
  el.style.top = `${top}px`;
  el.style.transformOrigin = `0 ${Math.round(Math.min(hgt, a.top - top + a.height / 2))}px`;
}

/** Stand einer Zeile – ändert er sich, wird sie neu gezeichnet (auch die Uhrzeit „Gestern“ zählt). */
function chatRowSig(c) {
  return JSON.stringify([c, c.id === S.open, isDark(), chatTime(c.lastTime), storyRingOf(storyKeyOf(c))]);
}

/** Zeile auf den neuen Stand bringen, ohne sie zu ersetzen (Hover, Position für FLIP bleiben); Plakette ein- bzw. aus. */
function updateChatRow(row, c, animate) {
  const fresh = chatRowEl(c);
  if (row._av === fresh._av) fresh.querySelector('.avatar-wrap').replaceWith(row.querySelector('.avatar-wrap'));
  const oldBadge = row.querySelector('.badge');
  morph(row, fresh);
  row._av = fresh._av;
  const badge = row.querySelector('.badge');
  if (!animate) return;
  if (badge && !oldBadge) MeshMotion.enter(badge, [{ opacity: 0, transform: 'scale(0.4)' }, { opacity: 1, transform: 'none' }]);
  if (oldBadge && !badge) {
    // Gelesen: Die Plakette schrumpft weg, statt zu verschwinden.
    row.querySelector('.line:last-child')?.append(oldBadge);
    MeshMotion.leave(oldBadge);
  }
}

/** Platzhalter, solange die erste Chatliste vom Handy unterwegs ist. */
function chatSkeleton() {
  return h(
    'div',
    { class: 'skeleton-list', 'aria-busy': 'true', 'aria-label': t('loading') },
    Array.from({ length: 8 }, (_, i) => h('div', { class: 'chat-skel' }, h('span', { class: 'sk-avatar' }), h('div', { class: 'sk-lines' }, h('span', { class: `sk-line w${(i % 3) + 1}` }), h('span', { class: 'sk-line short' })))),
  );
}

/**
 * Hinweis über der Chatliste (Stufe 34): Gesperrte Chats zeigt das Handy hier nicht. Nur ohne Suche und Filter und nur, wenn
 * das Handy ihn schickt (es gibt gesperrte, nicht ausgeblendete Chats).
 */
function lockedHintEl() {
  if (!S.lockedHint || !canUse('lockedChats') || S.query.trim() || chatFilterNow() !== 'all') return null;
  if (!CL.lockedHint) CL.lockedHint = h('div', { class: 'locked-hint' }, icon('lock'), h('span', {}, t('locked_chats_hint')));
  return CL.lockedHint;
}

function renderChatList() {
  const list = document.getElementById('chat-list');
  if (!list) return;
  const archive = S.sideMode === 'archived';
  const chats = visibleChats();
  const hits = archive ? null : searchHitsEl();
  const lockedHint = archive ? null : lockedHintEl();
  // Oben „Archiviert“ (Stufe 44); im Archiv selbst der Hinweis darüber (keine archivierten mehr → „Keine archivierten Chats“).
  const archivedEntry = archive ? null : archivedEntryEl();
  if (archive) {
    const hint = document.getElementById('archive-hint');
    if (hint && hint.textContent !== archiveHintText()) hint.textContent = archiveHintText();
  } else {
    refreshFilterChips();
  }
  if (!chats.length) {
    if ((S.app.connected || startGrace(S.app)) && !S.chatsLoaded && !S.chats.length) {
      if (!list.querySelector('.skeleton-list')) list.replaceChildren(chatSkeleton());
      return;
    }
    const text = S.chats.length ? t('no_chats_found') : S.app.connected ? t('no_chats_yet') : t('chats_when_connected');
    // Eigene Liste ohne Chats (Stufe 45): gleich zum Hinzufügen wie in der App.
    const listId = !archive && !S.query.trim() && S.chats.length ? MeshChatList.listOf(chatFilterNow()) : null;
    const empty = listId
      ? h('div', { class: 'empty-list list-empty' }, h('div', {}, t('list_empty')), h('button', { class: 'pill', disabled: !S.app.connected, onclick: () => openChatListEditor(listId) }, t('list_add_chats')))
      : h('div', { class: 'empty-list' }, text);
    list.replaceChildren(...[archivedEntry, lockedHint, hits || archive ? null : empty, hits].filter(Boolean));
    return;
  }
  // Wo standen die Zeilen bisher? Rückt ein Chat nach oben, gleiten die anderen an ihren neuen Platz (FLIP). Gemessen
  // wird nur, wenn sich die Reihenfolge ändert – sonst (Tippen, online, Haken) maß jedes Ereignis alle Zeilen zweimal.
  const animate = MeshMotion.enabled() && list.isConnected && !list.querySelector('.skeleton-list');
  const before = new Map();
  if (animate) {
    const shown = [];
    for (const el of list.children) if (el._chat) shown.push(el._chat);
    const reorder = shown.length !== chats.length || chats.some((c, i) => c.id !== shown[i]);
    if (reorder) for (const el of list.children) if (el._chat) before.set(el, el.getBoundingClientRect().top);
  }
  const out = [archivedEntry, lockedHint].filter(Boolean);
  const keep = new Set();
  for (const c of chats) {
    let row = CL.rows.get(c.id);
    const sig = chatRowSig(c);
    if (!row) {
      row = chatRowEl(c);
      row._chat = c.id;
      CL.rows.set(c.id, row);
    } else if (row._sig !== sig) {
      updateChatRow(row, c, animate && row.parentNode === list);
    }
    row._sig = sig;
    out.push(row);
    keep.add(row);
  }
  if (hits) out.push(hits);
  for (const [id, row] of CL.rows) if (!keep.has(row) && !S.chats.some((c) => c.id === id)) CL.rows.delete(id);
  placeChildren(list, out);
  if (animate && before.size) MeshMotion.flip(out.filter((el) => el._chat), before, list);
}

/** Kinder von box in genau diese Reihenfolge bringen – Vorhandenes wird nur verschoben, wenn nötig; der Rest geht. */
function placeChildren(box, list) {
  let cursor = box.firstChild;
  for (const el of list) {
    if (el === cursor) cursor = cursor.nextSibling;
    else box.insertBefore(el, cursor);
  }
  while (cursor) {
    const next = cursor.nextSibling;
    cursor.remove();
    cursor = next;
  }
}

/**
 * Element auf den Stand von fresh bringen, ohne es zu ersetzen: Klassen, Attribute und Inhalt von fresh. Es bleibt
 * dasselbe Element (Hover, Position, Verweise); vorübergehende Klassen (aufleuchten, Menü offen) bleiben erhalten.
 */
function morph(el, fresh) {
  const keep = ['flash', 'menu-open'].filter((c) => el.classList.contains(c));
  for (const a of [...el.attributes]) if (!fresh.hasAttribute(a.name)) el.removeAttribute(a.name);
  for (const a of fresh.attributes) if (el.getAttribute(a.name) !== a.value) el.setAttribute(a.name, a.value);
  if (keep.length) el.classList.add(...keep);
  el.replaceChildren(...fresh.childNodes);
}

/** Plakette „über WhatsApp“ an Netz-Chats (Stufe 10): neutrales Symbol, Name des Netzes laut Bridge. */
function netBadge(c) {
  return c?.network ? h('span', { class: 'net-badge', title: t('net_badge_title', { name: c.netLabel || c.network }) }, icon('bridge'), t('via_network', { name: c.netLabel || c.network })) : null;
}

function welcome() {
  const section = sectionWelcome();
  if (section) return section;
  return h(
    'div',
    { class: 'welcome' },
    h(
      'div',
      {},
      h('img', { src: LOGO, alt: '', style: { width: '96px', height: '96px' } }),
      h('h1', {}, t('welcome_title')),
      h('p', {}, t('welcome_text')),
      h('div', { class: 'lock' }, icon('lock'), t('welcome_lock')),
    ),
  );
}

function currentChat() {
  return S.chats.find((c) => c.id === S.open) || null;
}

/** Platzhalter fürs Profilbild eines Chats: Gruppe, Broadcast-Liste (Megafon) oder Person. */
function avatarKind(c) {
  return c?.broadcast ? 'broadcast' : !!c?.group;
}

/** Bild im Chat-Kopf – mit Status-Ring wie in der App (ein Klick darauf öffnet die Status, sonst die Info). */
function convAvatar(chat) {
  return storyAvatar(storyKeyOf(chat), chat?.avatarId, 40, chat?.title, chat?.id, avatarKind(chat), 44);
}

/** Überschrift der Info-Leiste zum Chat. */
function infoTitle(c) {
  if (c?.network) return t('network_info');
  return c?.group ? t('group_info') : c?.broadcast ? t('broadcast_info') : t('contact_info');
}

/** Zeile unter dem Namen im Kopf: tippt bzw. nimmt auf, „Gruppe“ oder der Online-Status vom Handy – sonst leer, nie null. */
function chatSubtitle(chat) {
  if (chat?.typing) return chat.recording ? t('recording_audio') : t('typing');
  // Netz-Chat über eine Bridge (Stufe 10): „über WhatsApp“ statt „Gruppe“; im Einzelchat ab Stufe 13 der Online-Status
  // wie bei MeshUp-Kontakten, solange das Handy ihn kennt.
  if (chat?.network) return !chat.group && typeof chat.status === 'string' && chat.status ? chat.status : t('via_network', { name: chat.netLabel || chat.network });
  if (chat?.group) return t('group');
  return typeof chat?.status === 'string' ? chat.status : '';
}

/** Name und Zeile darunter im Kopf des Gesprächs (beim Öffnen und bei jeder neuen Chatliste). */
function convWhoNodes(chat) {
  const status = chatSubtitle(chat);
  return [h('div', { class: 'name' }, chat?.title || ''), status ? h('div', { class: `status${chat?.typing ? ' typing' : ''}` }, status) : null];
}

/** „Anna ist abwesend: 2. Jan., 14:00 – 5. Jan., 09:30“ über dem Verlauf, solange es gilt; kommt und geht von selbst. */
function renderAwayBar() {
  clearTimeout(renderAwayBar.timer);
  const bar = document.getElementById('away-bar');
  if (!bar) return;
  const chat = currentChat();
  const now = Date.now();
  const away = MeshAway.current(chat, now);
  // Die Chatliste kommt bei jedem Ereignis neu – das Banner nur anfassen, wenn sich daran etwas ändert (Auswahl, Bildschirmleser).
  const sig = JSON.stringify([away, away && chat.title]);
  if (bar._sig !== sig) {
    bar._sig = sig;
    bar.hidden = !away;
    setChildren(bar, away ? [
      h('div', {}, t('away_banner', { name: chat.title || '', from: MeshAway.moment(away.from, now, LOCALE), until: MeshAway.moment(away.until, now, LOCALE) })),
      away.text ? h('div', { class: 'away-text' }, away.text) : null,
    ].filter(Boolean) : []);
  }
  const wait = MeshAway.wait(chat, now);
  if (wait != null) renderAwayBar.timer = setTimeout(renderAwayBar, wait);
}

function renderConversation() {
  const conv = document.getElementById('conversation');
  if (!conv) return;
  const chat = currentChat();
  // Schmales Fenster (Browser am Handy): entweder Chatliste oder Gespräch (style.css).
  document.querySelector('.app')?.classList.toggle('chat-open', !!S.open);
  if (!S.open) {
    delete conv.dataset.chat;
    stickToBottom.disconnect();
    stickToBottom.box = null;
    conv.replaceChildren(welcome());
    MeshAssistant.syncSpeaking();
    // Ohne Chat keine Leiste rechts (sie blendet aus).
    renderPanel();
    return;
  }
  // Derselbe Chat neu aufgebaut (Verbindung, Design …): Der Verlauf bleibt, wo er war. Ein anderer Chat steht unten und
  // blendet kurz ein; zurück aus einem Thread (threadview.js, eigene Ansicht) an der gemerkten Stelle (S.restoreScroll).
  const same = conv.dataset.chat === viewKey();
  const oldList = document.getElementById('messages');
  const anchor = same ? scrollAnchor(oldList) : S.restoreScroll;
  S.restoreScroll = null;
  conv.dataset.chat = viewKey();
  // Per Klick gezeigte Zeiten gelten nur, solange man im Chat bleibt (wie remember in der App).
  if (!same) REVEALED.clear();
  const head = S.thread ? threadHeadEl(chat) : h(
    'div',
    { class: 'conv-head' },
    h('button', { class: 'icon-btn conv-back', title: t('back_to_chats'), 'aria-label': t('back_to_chats'), onclick: () => closeChat() }, icon('back')),
    h('div', { class: 'conv-who', title: infoTitle(chat), onclick: () => (S.panel === 'info' ? closePanel() : openPanel('info')) }, convAvatar(chat), h('div', { class: 'who' }, convWhoNodes(chat))),
    h('div', { class: 'call-btns', id: 'call-btns' }, callButtons(chat)),
    h('button', { class: 'icon-btn', id: 'conv-search', title: lockTitle('search', t('search_in_chat')), disabled: !S.app.connected || !canUse('search'), onclick: () => openPanel('search') }, icon('search')),
    h('button', { class: 'icon-btn', id: 'conv-menu', title: lockTitle('manage', t('menu')), disabled: !S.app.connected || !canUse('manage'), onclick: (e) => { e.stopPropagation(); openChatMenu(e.currentTarget); } }, icon('more')),
  );
  // Laufender Gruppenanruf: Hinweis mit „Beitreten“ (call.js).
  const join = h('div', { id: 'call-join' }, ...[joinBanner(chat)].filter(Boolean));
  // Abwesenheit des Gegenübers (away.js) – nicht im Thread.
  const awayBar = S.thread ? null : h('div', { class: 'away-bar', id: 'away-bar', role: 'status', hidden: true });
  // „Der KI-Assistent antwortet hier auf jede Nachricht“ und „Wird vorgelesen“ (assistant.js).
  const assistantBars = MeshAssistant.bars();
  // Angepinnte Nachrichten (extras.js) – nicht im Thread.
  const pinBar = S.thread ? null : h('div', { class: 'pin-bar', id: 'pin-bar', hidden: true });
  const messages = h('div', {
    class: `messages${S.app.connected ? '' : ' offline'}`,
    id: 'messages',
    onscroll: onMessagesScroll,
    onclick: onMessagesClick,
    oncontextmenu: onMessagesContextMenu,
    onmouseover: onMessagesHover,
  });
  wireDayFloat(messages);
  // Mit der Zahl der Nachrichten, die unten neu ankamen, während man weiter oben las (updateToBottomBadge).
  const toBottom = h(
    'button',
    { class: 'to-bottom', id: 'to-bottom', hidden: true, title: t('scroll_down'), 'aria-label': t('scroll_down'), onclick: () => scrollToBottom(true) },
    icon('down'),
    h('span', { class: 'tb-badge', hidden: true, 'aria-hidden': 'true' }),
  );
  // Schwebendes Datum beim Scrollen: oben über der Liste, nimmt keine Klicks an; der Bildschirmleser liest
  // stattdessen die Trenner im Verlauf.
  // Mit Leerzeichen hat die Pille schon vor dem ersten Datum ihre Höhe (Streifen in updateDayFloat).
  const dayFloat = h('div', { class: 'day-float', id: 'day-float', 'aria-hidden': 'true' }, h('span', {}, '\u00a0'));
  // „Nach unten“ hängt am unteren Rand der Liste – über Antwort- und Bearbeiten-Leiste, Sendekarte und
  // geplanten Nachrichten, wie hoch die auch werden, und verdeckt nie deren ✕.
  const list = h('div', { class: 'messages-wrap' }, messages, dayFloat, toBottom);
  // Geplante Nachrichten (extras.js): Hinweis über dem Eingabefeld.
  const schedBar = h('div', { class: 'sched-bar', id: 'sched-bar', hidden: true });
  conv.replaceChildren(...[head, join, awayBar, ...assistantBars, pinBar, list, h('div', { class: 'sending-card', id: 'sending-card', hidden: true }), schedBar, composer()].filter(Boolean));
  conv.classList.toggle('in-thread', !!S.thread);
  refreshThreadBadge();
  renderAwayBar();
  MeshAssistant.syncSpeaking();
  renderPinBar();
  renderScheduledBar();
  if (!conv.dataset.drop) {
    conv.dataset.drop = '1';
    wireDrop(conv);
  }
  // Erst alles drumherum (Eingabefeld, Sendekarte, Leiste rechts), dann der Verlauf – so steht er gleich an der
  // richtigen Stelle, statt dass ihn das Eingabefeld danach noch verschiebt.
  renderComposer();
  renderSendingCard();
  renderPanel();
  watchList(messages);
  // Zeilen ziehen in die neue Liste um – Bilder darin, die noch auf Sichtbarkeit warten, mit.
  MeshMediaLoad.rehome(oldList, same ? messages : null);
  renderMessages(!anchor, { restore: anchor });
  if (!same) MeshMotion.enter(messages, [{ opacity: 0, transform: 'translateY(8px)' }, { opacity: 1, transform: 'none' }]);
}

/**
 * Unten bleibt unten: Folgt der Verlauf dem Ende (S.atBottom), zieht er nach, sobald die Liste niedriger wird
 * (Antwort-Leiste, mehrzeiliges Eingabefeld, Sendekarte …) oder eine ihrer Zeilen wächst – Link-Vorschau, Foto, Video,
 * Karte, Album, nachgeladene Schrift. Beobachtet werden die Liste und die Zeilen, die gerade in ihr stehen
 * (renderMessages meldet neue an und entfernte ab). Der ResizeObserver meldet sich nach dem Layout und vor dem
 * Zeichnen, höchstens einmal je Frame – das Ende ist also nie kurz verdeckt. Scrollen ändert keine Größe: keine Schleife.
 */
const stickToBottom = new ResizeObserver(() => {
  const box = stickToBottom.box;
  if (S.atBottom && box?.isConnected) pinToEnd(box);
});
stickToBottom.gen = 0;

/** Neu aufgebaute Liste beobachten (renderConversation) – die bisherige samt ihren Zeilen nicht mehr. */
function watchList(box) {
  stickToBottom.disconnect();
  stickToBottom.gen++;
  stickToBottom.box = box;
  stickToBottom.observe(box);
}

/** Ans Ende, ohne Bewegung; der Verlauf folgt ihm (S.atBottom). */
function pinToEnd(box) {
  box.scrollTop = box.scrollHeight;
  box._top = box.scrollTop;
  S.atBottom = true;
}

/** Abstand des sichtbaren Bereichs zum Ende des Verlaufs. */
const endGap = (box) => box.scrollHeight - box.scrollTop - box.clientHeight;

/**
 * Folgt der Verlauf (noch) dem Ende? Maßgeblich ist, wie sich die Stelle seit dem letzten Mal (box._top) bewegt hat –
 * nicht allein der Abstand zum Ende: Wächst unten etwas nach (Link-Vorschau, Foto, Schrift), bevor das Scroll-Ereignis
 * zum eigenen Scrollen ans Ende kommt, ist der Abstand kurz groß, man steht aber weiter unten. Wer selbst nach oben
 * scrollt, verlässt das Ende (außer er steht noch ganz unten) – Nachwachsendes reißt ihn nicht zurück. Wer nach unten
 * scrollt, folgt ab 120 px vor dem Ende wieder.
 */
function followsEnd(box) {
  const gap = endGap(box);
  const moved = box.scrollTop - (box._top ?? box.scrollTop);
  if (moved < -1) return gap < 2;
  if (moved > 1) return S.atBottom || gap < 120;
  return S.atBottom;
}

/**
 * Stelle im Verlauf: unten, oder die oberste sichtbare Nachricht und ihr Abstand zum oberen Rand. Tagestrenner und
 * „Ältere laden“ zählen nicht – sie wandern, wenn Älteres dazukommt.
 */
function scrollAnchor(box) {
  if (!box || !box.isConnected) return null;
  if (followsEnd(box) || endGap(box) < 120) return { bottom: true };
  const top = box.getBoundingClientRect().top;
  for (const el of box.children) {
    // Die Wurzel oben im Thread bleibt stehen, wenn ältere Antworten unter ihr dazukommen – sie taugt nicht als Halt.
    if (!el._key || !(el.classList.contains('msg') || el.classList.contains('system')) || el.classList.contains('thread-root')) continue;
    const r = el.getBoundingClientRect();
    if (r.bottom > top) return { key: el._key, offset: r.top - top };
  }
  return { bottom: true };
}

/** Gemerkte Stelle wiederherstellen; fehlt die Zeile inzwischen, ganz unten. */
function restoreAnchor(box, a) {
  const el = a?.key ? MR.rows.get(a.key) : null;
  if (!el || el.parentNode !== box) {
    box.scrollTop = box.scrollHeight;
    return;
  }
  box.scrollTop += el.getBoundingClientRect().top - box.getBoundingClientRect().top - a.offset;
}

/** Rechtsklick auf eine Nachricht: dasselbe Menü wie über ⌄. */
function onMessagesContextMenu(e) {
  const row = e.target.closest('.msg');
  if (!row || e.target.closest('a, input, textarea')) return;
  const id = e.target.closest('[data-mid]')?.dataset.mid || row.dataset.id;
  const m = msgById(id);
  if (!m) return;
  // Markierter Text: Kopieren wie gewohnt dem System überlassen.
  if (String(window.getSelection() || '').trim()) return;
  e.preventDefault();
  openMessageMenu(m, null, { x: e.clientX, y: e.clientY });
}

function updateConversationHead() {
  const conv = document.getElementById('conversation');
  const head = conv?.querySelector('.conv-head');
  if (!head) return;
  if (S.thread) {
    // Im Thread: „Thread“ mit dem Namen des Chats darunter (threadview.js).
    updateThreadHead(currentChat());
    refreshCallHead();
    return;
  }
  const who = head.querySelector('.who');
  // Nur bei Änderung (Name, tippt, Status) – die Chatliste kommt bei jedem Ereignis neu.
  const chat = currentChat();
  const sig = JSON.stringify([chat?.title || '', chatSubtitle(chat), !!chat?.typing]);
  if (who && who._sig !== sig) {
    who._sig = sig;
    setChildren(who, convWhoNodes(chat));
  }
  renderAwayBar();
  MeshAssistant.refreshChat();
  refreshCallHead();
}

// ------------------------------------------------------------------ Nachrichten

function onMessagesScroll(e) {
  const box = e.currentTarget;
  if (box.scrollTop < 160) loadMore();
  S.atBottom = followsEnd(box);
  box._top = box.scrollTop;
  // Folgt der Verlauf dem Ende, ist ein großer Abstand nur Nachwachsendes, das gleich nachgezogen wird – kein Knopf.
  const away = !S.atBottom && endGap(box) > 300;
  // „Nach unten“ blendet ein bzw. aus (motion.js) – nur bei einem Wechsel, nicht bei jedem Scroll-Ereignis.
  const btn = document.getElementById('to-bottom');
  if (btn && btn._away !== away) {
    btn._away = away;
    if (away) MeshMotion.show(btn);
    else MeshMotion.hide(btn);
  }
  if (S.atBottom && S.newBelow) {
    S.newBelow = 0;
    updateToBottomBadge();
  }
  dayFloatScrolled(box);
}

/** Zahl der neuen Nachrichten unter der sichtbaren Stelle am Knopf „Nach unten“ (S.newBelow; 0 = ohne Zahl). */
function updateToBottomBadge() {
  const btn = document.getElementById('to-bottom');
  const badge = btn?.querySelector('.tb-badge');
  if (!badge) return;
  const n = S.newBelow || 0;
  const text = n > 99 ? '99+' : String(n);
  if (badge.hidden === !n && badge.textContent === text) return;
  badge.hidden = !n;
  badge.textContent = text;
  const label = n ? `${t('scroll_down')} – ${t('new_messages_n', { count: n })}` : t('scroll_down');
  btn.title = label;
  btn.setAttribute('aria-label', label);
}

// ------------------------------------------------------------------ Schwebendes Datum (dayfloat.js)

/**
 * Wie bei Element X: Beim Scrollen steht oben mittig der Tag der obersten sichtbaren Nachricht, gut eine Sekunde
 * nach dem Scrollen blendet er aus. Nur wenn der Nutzer scrollt (Mausrad, Tasten, Berührung, Bildlaufleiste) –
 * nicht beim Öffnen des Chats oder wenn unten Neues ankommt und die Liste mitläuft.
 */
const DF = { intentUntil: 0, dragging: false, active: false, timer: 0, frame: 0 };
const SCROLL_KEYS = new Set(['PageUp', 'PageDown', 'ArrowUp', 'ArrowDown', 'Home', 'End', ' ']);

function wireDayFloat(box) {
  DF.active = false;
  clearTimeout(DF.timer);
  const intent = () => {
    DF.intentUntil = Date.now() + MeshDayFloat.INTENT_MS;
  };
  box.addEventListener('wheel', intent, { passive: true });
  box.addEventListener('touchstart', intent, { passive: true });
  box.addEventListener('keydown', (e) => {
    if (SCROLL_KEYS.has(e.key)) intent();
  });
  // Bildlaufleiste: rechts neben dem Inhalt der Liste.
  box.addEventListener('pointerdown', (e) => {
    if (e.target === box && e.offsetX >= box.clientWidth) {
      DF.dragging = true;
      intent();
    }
  });
}

window.addEventListener(
  'pointerup',
  () => {
    if (!DF.dragging) return;
    DF.dragging = false;
    if (DF.active) hideDayFloatLater();
  },
  true,
);

function dayFloatScrolled(box) {
  if (!DF.active && !DF.dragging && Date.now() > DF.intentUntil) return;
  DF.active = true;
  hideDayFloatLater();
  if (!DF.frame) {
    DF.frame = requestAnimationFrame(() => {
      DF.frame = 0;
      updateDayFloat(box);
    });
  }
}

function hideDayFloatLater() {
  clearTimeout(DF.timer);
  DF.timer = setTimeout(() => {
    // Bildlaufleiste noch gehalten: stehen lassen, bis sie losgelassen wird.
    if (DF.dragging) return;
    DF.active = false;
    document.getElementById('day-float')?.classList.remove('show', 'fast');
  }, MeshDayFloat.LINGER_MS);
}

function updateDayFloat(box) {
  const pill = document.getElementById('day-float');
  if (!pill || !DF.active || !box.isConnected) return;
  const top = box.getBoundingClientRect().top;
  const viewport = box.clientHeight;
  const items = [];
  for (const el of box.children) {
    const r = el.getBoundingClientRect();
    if (r.top - top >= viewport) break;
    if (r.bottom <= top) continue;
    const time = el.dataset.time ? Number(el.dataset.time) : null;
    items.push({ top: r.top - top, height: r.height, time, separator: el.classList.contains('day') });
  }
  // Streifen unter dem oberen Rand: die Pille samt etwas Luft.
  const band = pill.firstChild.getBoundingClientRect().bottom - top + 4;
  const time = MeshDayFloat.pick(items, viewport, band);
  if (time != null) {
    pill.firstChild.textContent = dayHeader(time);
    // Mittig über dem Inhalt, nicht über Inhalt samt Bildlaufleiste.
    pill.style.right = `${box.offsetWidth - box.clientWidth}px`;
  }
  pill.classList.toggle('show', time != null);
  // Weicht sie einem Trenner, schnell – sonst liegen kurz zwei Daten übereinander.
  pill.classList.toggle('fast', time == null);
}

function onMessagesClick(e) {
  // Kartenbild eines Standorts: ab Stufe 24 die Karte wie in der App (map.js), sonst OpenStreetMap im Browser.
  const mapLink = e.target.closest('.location a.map');
  if (mapLink && canUse('liveMap')) {
    const id = mapLink.closest('[data-mid]')?.dataset.mid || mapLink.closest('.msg')?.dataset.id;
    const m = msgById(id);
    if (m?.location) {
      e.preventDefault();
      openMapView(m);
      return;
    }
  }
  const a = e.target.closest('a[data-url]');
  if (a) {
    e.preventDefault();
    api.openExternal(a.dataset.url);
    return;
  }
  // Name bzw. Bild am Absender in einer Gruppe: Info zum Mitglied (panels.js) – wie in der App.
  const sender = e.target.closest('[data-member]');
  if (sender) {
    e.stopPropagation();
    openSenderInfo(sender.dataset.member, sender.closest('.msg')?.dataset.id, sender);
    return;
  }
  // Erwähnung angeklickt: Info zur Person (mentionsuggest.js).
  const mention = e.target.closest('.mention[role="link"]');
  if (mention) {
    e.stopPropagation();
    openMention(mention.dataset.mention, mention.textContent.replace(/^@/, ''), mention);
    return;
  }
  // Uhr bzw. Häkchen an einer noch nicht zugestellten Nachricht: warum (Nachrichteninfo rechts).
  const pending = e.target.closest('[data-pending]');
  const m = pending && msgById(pending.closest('.msg')?.dataset.id);
  if (m) {
    e.stopPropagation();
    openMessageInfo(m);
    return;
  }
  // Klick auf die Blase selbst (nicht auf Bild, Link, Knopf, Wellenform …): ihre Zeit zeigen bzw. verbergen wie in der App.
  const body = e.target.closest('.msg-body');
  if (!body || e.target.closest(REVEAL_SKIP) || String(window.getSelection() || '').trim()) return;
  const row = body.closest('.msg');
  if (row && !row.classList.contains('last')) toggleRevealed(row);
}

/** Was in einer Blase selbst etwas tut – ein Klick darauf zeigt nicht die Zeit. */
const REVEAL_SKIP = 'a, button, input, textarea, select, [role="button"], [role="slider"], [role="link"], [tabindex], .image, .tile, .clickable, .link-card, .map, .sticker, .vnote-wrap, .poll-opt, .card-head, [data-member]';

/**
 * Ans Ende des Verlaufs. smooth: weich wie bei WhatsApp Web – liegt das Ende weit weg, erst ohne Bewegung bis kurz
 * davor, dann weich (statt sichtbar durch Hunderte Nachrichten zu rauschen). Ohne Bewegung immer sofort.
 */
function scrollToBottom(smooth = false) {
  const box = document.getElementById('messages');
  if (!box) return;
  const end = box.scrollHeight - box.clientHeight;
  if (!smooth || !MeshMotion.enabled() || end - box.scrollTop <= 0) {
    pinToEnd(box);
    return;
  }
  // Schon auf dem Weg nach unten folgt der Verlauf dem Ende (scrollt man dabei selbst nach oben, nicht mehr).
  S.atBottom = true;
  if (end - box.scrollTop > box.clientHeight * 2.5) box.scrollTop = end - box.clientHeight;
  box.scrollTo({ top: box.scrollHeight, behavior: 'smooth' });
}

/**
 * Nachrichtentext wie in der App formatiert (*fett*, _kursiv_, ~durchgestrichen~, ```Monospace```, `Code`, Zitat und
 * Listen – textformat.js), Links anklickbar, auch in formatierten Stellen. Nur DOM-Knoten, nie innerHTML.
 */
function textWithLinks(text) {
  return MeshTextFormat.render(text || '', { links: MeshLinks.findLinks });
}

/**
 * Text einer Nachricht in der Blase samt Erwähnungen (Stufe 21, mentions.js): mit dem Namen, unter dem man die Person
 * kennt (name vom Handy), hervorgehoben – meine bzw. „@alle“ stärker –, antippbar, wenn das Handy es erlaubt (open). Dazu
 * eigene Emoji der Netze als Bild in Zeilenhöhe (Stufe 41, customemoji.js).
 */
function messageTextNodes(m, text) {
  const raw = text || '';
  const own = raw === (m?.text || '');
  const emojis = own ? MeshCustomEmoji.clean(m?.emojis, raw) : [];
  if (!m?.mentions?.length || !own) {
    return emojis.length ? MeshTextFormat.render(raw, { links: MeshLinks.findLinks, emojis, emojiImage: fillCustomEmoji }) : textWithLinks(raw);
  }
  const byStart = new Map(m.mentions.map((x) => [x.start, x]));
  const spans = MeshMentions.clean(m.mentions, raw).map((x) => ({ ...byStart.get(x.start), ...x }));
  const shown = MeshMentions.display(raw, spans, (id) => spans.find((x) => x.id === id)?.name ?? null);
  const moved = MeshCustomEmoji.clean(MeshCustomEmoji.shift(emojis, spans, shown.mentions), shown.text);
  return MeshTextFormat.render(shown.text, { links: MeshLinks.findLinks, mentions: shown.mentions, emojis: moved, emojiImage: fillCustomEmoji });
}

/** Eigene Emoji, deren Bild zuletzt nicht kam: id → Zeitpunkt (erst nach CUSTOM_EMOJI_RETRY_MS wieder fragen). */
const customEmojiFailed = new Map();
const CUSTOM_EMOJI_RETRY_MS = 30000;

/**
 * Bild eines eigenen Emojis (Stufe 41) in img (aus textformat.js bzw. customEmojiEl): Platz in Zeilenhöhe gleich, das Bild aus
 * dem Speicher sofort, sonst sobald es zu sehen ist – am Computer nach Inhalt auf der Platte gemerkt (main/files.js). Kommt
 * es nicht, steht wieder der Kurzname da.
 */
function fillCustomEmoji(img, e) {
  if (e.w > 0 && e.h > 0) img.style.width = `${MeshCustomEmoji.widthEm(e)}em`;
  const key = `ce:${e.id}`;
  const fail = () => {
    customEmojiFailed.set(e.id, Date.now());
    img.replaceWith(document.createTextNode(img.alt));
  };
  const ready = cachedUrl(key);
  if (ready) {
    setImageSource(img, ready);
    return;
  }
  if (Date.now() - (customEmojiFailed.get(e.id) || 0) < CUSTOM_EMOJI_RETRY_MS) {
    // Gerade erst gescheitert: gleich den Kurznamen (sobald das Bild im Text steht).
    queueMicrotask(fail);
    return;
  }
  MeshMediaLoad.whenVisible(img, () => {
    cachedMedia(key, () => fetchMedia(MeshCustomEmoji.REQUEST, { emoji: e.id }), { urgent: false }).then((url) => setImageSource(img, url), fail);
  });
}

/** Eigenes Emoji als Bild für sich (Reaktionen): alt und title = Kurzname. */
function customEmojiEl(name, id) {
  const img = h('img', { class: 'custom-emoji', alt: name, title: name, 'data-emoji': id });
  fillCustomEmoji(img, { id, name });
  return img;
}

/** Eine Reaktion: eigenes Emoji eines Netzes als Bild (image, Stufe 41), sonst das Emoji. */
function reactionGlyph(r) {
  return MeshCustomEmoji.isId(r?.image) ? customEmojiEl(r.emoji, r.image) : r?.emoji || '';
}

/** Formatiert wird wie in der App nur Text und Bildunterschriften – keine Dateinamen, Systemtexte o. Ä. */
function formatsKind(kind) {
  return kind === KIND.TEXT || kind === KIND.IMAGE;
}

/** Vorschau in einer Zeile (Chatliste, Zitat, angepinnt): formatiert ohne Markierungen, ohne Links und Blöcke. */
function previewNodes(text, kind) {
  return formatsKind(kind) ? MeshTextFormat.render(text || '', { compact: true }) : [text || ''];
}

/** Mehrzeilig außerhalb der Blase (gemerkt, geplant): formatiert samt Zitat und Listen, ohne Links. */
function formattedNodes(text, kind = KIND.TEXT) {
  return formatsKind(kind) ? MeshTextFormat.render(text || '') : [text || ''];
}

/** Benachrichtigungen und Suchtreffer: Text ohne Markierungen (nur bei Text und Bildunterschriften). */
function plainPreview(text, kind) {
  return formatsKind(kind) ? MeshTextFormat.plain(text || '') : text || '';
}

/** Kopie einer eigenen Rundnachricht im Einzelchat: kleines Megafon wie in der App. */
function broadcastMark(m) {
  return m.broadcast && !m.deleted ? h('span', { class: 'star', title: t('sent_via_broadcast') }, icon('broadcast')) : null;
}

/**
 * Zeit und Häkchen in der Blase? Im Verlauf stehen sie wie in der App (LocalMetaInside) unter der untersten Blase einer
 * Gruppe (metaBelowEl) – solange messageRow eine Zeile baut, ist inside aus. Anderswo (Nachrichteninfo) bleiben sie in der
 * Blase. Wer metaEl, metaSpace oder pillMetaEl einbaut, muss mit null rechnen (h() überspringt es, append nicht).
 */
const META = { inside: true };

/** fn mit Zeit und Häkchen unter der Gruppe statt in der Blase (Zeilen im Verlauf). */
function withMetaBelow(fn) {
  const was = META.inside;
  META.inside = false;
  try {
    return fn();
  } finally {
    META.inside = was;
  }
}

/** Stern, Megafon, „bearbeitet“, Uhrzeit und Häkchen – in der Blase, darunter oder auf der Pille. */
function metaParts(m) {
  const edited = m.edited && !m.deleted ? `${t('edited')} ` : '';
  const star = m.starred && !m.deleted ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null;
  return [star, broadcastMark(m), edited + fmtTime.format(m.time), m.outgoing && !m.deleted ? statusTick(m) : null];
}

function metaEl(m, onImage = false) {
  if (!META.inside) return null;
  return h('span', { class: `meta${onImage ? ' on-image' : ''}` }, metaParts(m));
}

/** Platzhalter für Zeit und Häkchen in der letzten Textzeile – nur, wenn sie in der Blase stehen. */
function metaSpace() {
  return META.inside ? h('span', { class: 'meta-space' }) : null;
}

/** Zeit und Häkchen als Pille unter Sticker, Videonotiz und großen Emoji (nur in der Blase, sonst null). */
function pillMetaEl(m) {
  if (!META.inside) return null;
  const star = m.starred ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null;
  return h('div', { class: 'note-meta-row' }, h('span', { class: 'emoji-meta' }, star, broadcastMark(m), fmtTime.format(m.time), m.outgoing ? statusTick(m) : null));
}

/**
 * Zeit und Häkchen unter der Blase wie in der App (MetaBelow): sichtbar unter der untersten Blase einer Gruppe, bei
 * bearbeiteten und markierten immer, sonst nach einem Klick auf die Blase (style.css, .reveal). Versteckt bleibt sie für
 * den Bildschirmleser lesbar.
 */
function metaBelowEl(m) {
  return h('div', { class: 'meta-below' }, h('span', { class: 'meta below' }, metaParts(m)));
}

/** Häkchen bzw. Uhr; noch nicht zugestellt (Uhr oder ein Häkchen) erklärt ein Klick, warum (Nachrichteninfo). */
function statusTick(m) {
  if (m.status !== STATUS.PENDING && m.status !== STATUS.SENT) return tickIcon(m.status);
  return h('span', { class: 'tick-hint', 'data-pending': '1', title: t('pending_hint') }, tickIcon(m.status));
}

/**
 * Zitat wie in der App (ReplyBox, Stil von Element X): eingelassene Fläche in der Farbe des Chat-Hintergrunds ohne
 * Farbstreifen, links das Vorschaubild (thumb, quoteThumb), daneben der Name und bis zu zwei Zeilen Text – bei Medien,
 * Standort und Umfragen mit Symbol (reply.icon) statt Emoji davor. Auch über dem Eingabefeld beim Antworten.
 */
function quoteEl(reply, thumb = null) {
  // Text und Bildunterschriften formatiert wie in der Blase (reply.kind vom Handy bzw. der zitierten Nachricht).
  const text = h('div', { class: `q-text${reply.italic ? ' italic' : ''}` }, reply.icon ? icon(reply.icon, 'q-icon') : null, previewNodes(reply.text, reply.kind));
  return h('div', { class: `quote${thumb ? ' with-thumb' : ''}` }, thumb, h('div', { class: 'q-main' }, h('div', { class: 'q-name' }, reply.sender || ''), text));
}

/**
 * Emoji vor einer Vorschau vom Handy (DesktopApi: „📎 Name“, „🎬 Name“, „🎵 Titel“ …) und das Symbol, das im Zitat an
 * seiner Stelle steht (wie replyIcon in der App).
 */
const QUOTE_PREFIX_ICONS = { '📷': 'image', '🎤': 'mic', '📻': 'antenna', '📍': 'place', '📊': 'poll', '📹': 'video', '🎥': 'video', '🎬': 'video', '🎵': 'music', '📎': 'doc' };

/** Symbol aus dem Emoji vor dem Text und der Text ohne es; ohne bekanntes Emoji davor bleibt der Text, wie er ist. */
function splitQuotePrefix(text) {
  const s = String(text || '');
  for (const [emoji, name] of Object.entries(QUOTE_PREFIX_ICONS)) if (s.startsWith(`${emoji} `)) return { icon: name, text: s.slice(emoji.length + 1) };
  return { icon: null, text: s };
}

/** Symbol zur Art einer zitierten Nachricht, die das Handy ohne Emoji schickt (Foto, Sprachnachricht, Standort, Umfrage). */
const QUOTE_KIND_ICONS = { [KIND.IMAGE]: 'image', [KIND.VOICE]: 'mic', [KIND.LOCATION]: 'place', [KIND.POLL]: 'poll' };

/**
 * Was ein Zitat von der Nachricht m zeigt: {text, icon, italic} – Text ohne Emoji davor, das Symbol der Art (bei einem
 * Vorschaubild, hasThumb, keins; wie in der App). Sticker, Kontakte und Termine behalten wie dort ihr Emoji („😂 Sticker“,
 * „👤 Name“, „📅 Titel“).
 */
function quoteInfo(m, hasThumb = false) {
  if (m.deleted) return { icon: 'block', text: m.outgoing ? t('deleted_mine') : t('deleted'), italic: true };
  if (isSticker(m)) return { icon: null, text: stickerPreview(m) };
  const card = cardPreview(m);
  if (card) return { icon: null, text: card };
  if (m.kind === KIND.IMAGE) return { icon: hasThumb ? null : 'image', text: m.text || t('photo') };
  if (m.kind === KIND.VOICE && m.voice?.radio) return { icon: 'antenna', text: t('radio_message') };
  if (m.kind === KIND.VOICE) return { icon: 'mic', text: t('voice_message', { duration: duration(m.voice?.ms) }) };
  if (m.kind === KIND.LOCATION) return { icon: 'place', text: t('location') };
  if (m.kind === KIND.POLL) return { icon: 'poll', text: m.text || '' };
  if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) return { icon: null, text: m.outgoing ? t('locreq_preview_out') : t('locreq_preview_in') };
  if (MeshVideoNoteState.isVideoNote(m)) return { icon: hasThumb ? null : 'video', text: t('video_note') };
  if (m.kind === KIND.FILE && isVideoFile(m)) return { icon: hasThumb ? null : 'video', text: m.text || t('video') };
  if (m.kind === KIND.FILE && MeshImageFile.showsAsImage(m)) return { icon: hasThumb ? null : 'image', text: m.text || m.file?.name || t('photo') };
  if (m.kind === KIND.FILE && isAudioFile(m)) return splitQuotePrefix(m.text ? `🎵 ${m.text}` : musicPreview(m));
  if (m.kind === KIND.FILE) return { icon: 'doc', text: m.file?.name || t('file') };
  if (m.kind === KIND.CALL) return { icon: 'call', text: m.text || t('voice_call') };
  return { icon: null, text: m.text || '' };
}

/** Wie quoteInfo, aber aus dem, was das Handy an der Antwort mitschickt (reply), wenn die zitierte Nachricht nicht geladen ist. */
function quoteInfoOfReply(reply) {
  const split = splitQuotePrefix(reply.text);
  return { icon: split.icon || QUOTE_KIND_ICONS[reply.kind] || null, text: split.text };
}

/** Vorschaubild für ein Zitat, wenn die zitierte Nachricht ein Foto oder Video ist (sonst null). */
function quoteThumb(m) {
  if (!m || m.deleted || isSticker(m)) return null;
  const video = m.kind === KIND.FILE && isVideoFile(m);
  const fileImage = MeshImageFile.showsAsImage(m);
  if (!video && !fileImage && !(m.kind === KIND.IMAGE && m.image)) return null;
  const img = h('img', { alt: '' });
  // Videonotiz: rundes Vorschaubild ohne Play-Zeichen (wie in der App).
  const note = MeshVideoNoteState.isVideoNote(m);
  const el = h('div', { class: `q-thumb${note ? ' round' : video ? ' video' : ''}` }, img, video && !note ? icon('play') : null);
  const source = mediaSource(m);
  if (source) lazyImage(el, source.key, () => source.load(false), (url) => setImageSource(img, url));
  return el;
}

/** Längste Seite der verkleinerten Fotos für Blase, Album, Zitat und Übersicht (media mit preview, siehe DesktopApi.kt). */
const PREVIEW_SIDE = 640;

/**
 * Was eine Nachricht als Bild zeigt (Blase, Album, Zitat, Übersicht): ein Foto verkleinert (ältere Handys überlesen preview
 * und schicken das Foto), eine Datei bzw. ein Video ihr Vorschaubild, ein GIF ohne Vorschaubild die Datei selbst
 * (gifFile). {key, load(urgent)} oder null, wenn es nichts zu zeigen gibt.
 */
function mediaSource(m) {
  if (!m || m.deleted || isSticker(m)) return null;
  if (m.kind === KIND.IMAGE && m.image) return { key: `${m.id}#p`, load: (urgent) => loadMedia(`${m.id}#p`, { message: m.id, preview: PREVIEW_SIDE }, { urgent }) };
  if (m.kind !== KIND.FILE) return null;
  if (m.file?.thumb) return { key: `${m.id}#thumb`, load: (urgent) => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent }) };
  if (MeshImageFile.inlineGif(m.file)) return { key: `${m.id}#gif`, load: (urgent) => gifFile(m, urgent) };
  return null;
}

/**
 * GIF als Datei, ganz – das Bild-Element spielt es ab (wie in der App stumm in Schleife). Über dieselbe Übertragung wie
 * „Öffnen“ (api.mediaFile: fileInfo/fileChunk, am Computer auf der Platte, im Browser im Speicher) – „media“ liefert für
 * Dateien nur das Vorschaubild. Was scheitert, wird nicht bei jedem Neuzeichnen der Zeile neu angefragt (GIF_RETRY_MS).
 */
const GIF_RETRY_MS = 60000;
const gifFailed = new Map();

function gifFile(m, urgent = true) {
  const failed = gifFailed.get(m.id);
  if (failed && Date.now() - failed < GIF_RETRY_MS) return Promise.reject(new Error('gif'));
  const ref = { message: m.id };
  const name = m.file?.name || 'image.gif';
  const load = async () => {
    // Im Browser gehört die blob:-Adresse von mediaFile dem Datei-Speicher (src/web/files.js) und kann dort verschwinden –
    // dann eine eigene. Am Computer bleibt meshup-media: gültig (die Datei liegt auf der Platte).
    if (S.app?.web) {
      const blob = new Blob([await api.mediaBytes(ref, name)], { type: 'image/gif' });
      return { url: URL.createObjectURL(blob), size: blob.size, blob };
    }
    return { url: (await api.mediaFile(ref, name)).url, size: 0 };
  };
  const promise = cachedMedia(`${m.id}#gif`, load, { urgent });
  promise.then(() => gifFailed.delete(m.id), () => gifFailed.set(m.id, Date.now()));
  return promise;
}

/**
 * Zitat in einer Antwort auf einen Status. Wie in der App öffnet ein Klick den Status (storyId vom Handy, ältere
 * Handys schicken es nicht – dann bleibt das Zitat, wie es war); ist er weg, steht „nicht mehr verfügbar“ da.
 */
function storyQuoteEl(m) {
  const q = quoteEl({ sender: t('status'), text: m.storyGone ? t('status_unavailable') : t('status_reply'), icon: m.storyGone ? null : 'status', italic: !!m.storyGone });
  if (m.storyGone) q.classList.add('gone');
  if (m.storyId) {
    q.classList.add('clickable');
    q.title = t('view_status');
    q.onclick = (e) => {
      e.stopPropagation();
      openQuotedStory(m.storyId);
    };
  }
  return q;
}

function senderEl(m) {
  // Klick öffnet die Info zum Mitglied (onMessagesClick, wie in der App). Im Verlauf steht er über der Gruppe (messageRow).
  return h('div', { class: 'sender', 'data-member': m.senderKey || null, style: { color: senderColor(m.senderKey) } }, m.sender);
}

function imageEl(m) {
  const w = m.image?.w || 0;
  const hgt = m.image?.h || 0;
  const ratio = w > 0 && hgt > 0 ? Math.min(1.9, Math.max(0.6, w / hgt)) : 1;
  const img = h('img', { alt: t('photo') });
  const box = h('div', { class: 'image', style: { aspectRatio: String(ratio) } }, img);
  // Verkleinert (PREVIEW_SIDE) und erst, wenn es ins Bild kommt; das Vollbild lädt das Foto selbst.
  const show = (url) => {
    setImageSource(img, url);
    box.onclick = () => openViewer(m.id);
  };
  const key = `${m.id}#p`;
  const ready = cachedUrl(key);
  if (ready) show(ready);
  else {
    MeshMediaLoad.whenVisible(box, () =>
      loadMedia(key, { message: m.id, preview: PREVIEW_SIDE }, { urgent: false })
        .then(show)
        .catch(() => box.replaceChildren(h('div', { class: 'compose-hint', style: { padding: '40px 12px' } }, t('photo_unavailable')))),
    );
  }
  return box;
}

/**
 * Foto als Datei (Qualität „Original“, „Als Dokument“, Original von einem anderen Handy): wie in der App als Bild mit
 * dem Vorschaubild vom Handy und der Größe unten links; ein Klick öffnet das Vollbild (dort die Datei selbst). Liegt die
 * Datei noch nicht auf dem Handy, holt ein Klick sie dorthin (mit Fortschritt).
 */
function fileImageEl(m) {
  const f = m.file || {};
  // GIF: läuft animiert (gifFile) – liegt es ganz auf dem Handy und ist nicht zu groß; bis dahin das Vorschaubild.
  const gif = MeshImageFile.isGif(f.mime);
  const img = h('img', { alt: f.name || t('photo') });
  const pct = Math.round(phoneProgress(f) * 100);
  const box = h(
    'div',
    {
      class: 'image file-image',
      style: { aspectRatio: String(MeshImageFile.ratio(f)) },
      title: f.complete ? f.name || '' : f.wanted ? t('phone_loading', { pct }) : t('download_to_phone'),
    },
    img,
    f.complete ? null : h('div', { class: 'play-badge' }, f.wanted ? h('span', { class: 'pct' }, `${pct}%`) : icon('download')),
    h('div', { class: 'video-meta file-image-size' }, h('span', {}, gif ? 'GIF' : f.size ? bytes(f.size) : f.name || '')),
  );
  box.onclick = (e) => {
    e.stopPropagation();
    if (f.complete) openViewer(m.id);
    else if (!f.wanted) fetchToPhone(m);
  };
  const animated = gif && MeshImageFile.inlineGif(f);
  const ready = animated ? cachedUrl(`${m.id}#gif`) : null;
  if (ready) {
    setImageSource(img, ready);
    return box;
  }
  if (f.thumb) lazyImage(box, `${m.id}#thumb`, () => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }), (url) => {
    // Kam das GIF schon, bleibt es.
    if (!img.dataset.gif) setImageSource(img, url);
  });
  if (animated) {
    MeshMediaLoad.whenVisible(box, () =>
      gifFile(m, false)
        .then((url) => {
          img.dataset.gif = '1';
          setImageSource(img, url);
        })
        .catch(() => {}),
    );
  }
  return box;
}

// ------------------------------------------------------------------ Sprachnachrichten

const VW = MeshVoiceWave;
const VOICE_BARS_SHOWN = 46;
const VOICE_SPEEDS = [1, 1.5, 2];
const WAVE_STORE = 'voicewave:';
/** So viele nachgerechnete Wellenformen bleiben im localStorage (die ältesten gehen, localcap.js). */
const WAVE_STORE_MAX = 500;
/** So lange auf eine Wellenform vom Handy warten, bevor wir selbst rechnen (neue Apps rechnen dort nach). */
const WAVE_ANALYSIS_DELAY_MS = 1500;
/**
 * Bis zu dieser Länge rechnet die Oberfläche eine fehlende Wellenform von selbst nach, sobald die Sprachnachricht zu sehen
 * ist; längere erst beim Abspielen (dafür kommt die Datei dann ohnehin) – sonst lud jede die ganze Tondatei.
 */
const WAVE_AUTO_MAX_MS = 60000;
const fmtSpeed = new Intl.NumberFormat(LOCALE, { maximumFractionDigits: 1 });
const waveJobs = { queue: [], running: 0, pending: new Set(), failed: new Set() };

/** Hier aus der Tondatei nachgerechnete Wellenform (Speicher, dann localStorage) oder null. */
function cachedWave(id) {
  if (S.waves.has(id)) return S.waves.get(id);
  let wave = null;
  try {
    wave = VW.fromBase64(MeshLocalCap.get(localStorage, WAVE_STORE, id));
  } catch {
    wave = null;
  }
  if (wave && !VW.needsAnalysis(wave)) {
    S.waves.set(id, wave);
    return wave;
  }
  return null;
}

/**
 * Wellenform einer Sprachnachricht: vom Handy, wenn brauchbar; sonst (ältere App, altes Format, fehlend)
 * hier aus der Tondatei nachgerechnet und gemerkt (wantsWave) – bis dahin die alte umgerechnet bzw. flach.
 */
function voiceWaveform(m) {
  const fromPhone = VW.fromBase64(m.voice?.waveform);
  if (!VW.needsAnalysis(fromPhone)) return fromPhone;
  return cachedWave(m.id) || fromPhone;
}

/** Fehlt die Wellenform (und ist sie auch nicht nachgerechnet)? */
function wantsWave(m) {
  return VW.needsAnalysis(VW.fromBase64(m.voice?.waveform)) && !cachedWave(m.id);
}

function scheduleWaveAnalysis(id) {
  if (waveJobs.pending.has(id) || waveJobs.failed.has(id)) return;
  waveJobs.pending.add(id);
  setTimeout(() => {
    // Hat das Handy inzwischen eine geliefert, ist nichts zu tun.
    const m = S.msgs.find((x) => x.id === id);
    if (!m || !VW.needsAnalysis(VW.fromBase64(m.voice?.waveform))) {
      waveJobs.pending.delete(id);
      return;
    }
    waveJobs.queue.push(id);
    runWaveJobs();
  }, WAVE_ANALYSIS_DELAY_MS);
}

async function runWaveJobs() {
  while (waveJobs.running < 2 && waveJobs.queue.length) {
    const id = waveJobs.queue.shift();
    waveJobs.running++;
    analyzeVoice(id)
      .catch(() => waveJobs.failed.add(id))
      .finally(() => {
        waveJobs.running--;
        waveJobs.pending.delete(id);
        runWaveJobs();
      });
  }
}

async function analyzeVoice(id) {
  const data = await mediaBytesOf(id, { message: id });
  const wave = await VW.analyzeAudio(data.buffer.byteLength === data.byteLength ? data.buffer : data.slice().buffer);
  if (!wave) {
    waveJobs.failed.add(id);
    return;
  }
  S.waves.set(id, wave);
  try {
    MeshLocalCap.set(localStorage, WAVE_STORE, id, VW.toBase64(wave), WAVE_STORE_MAX);
  } catch {
    // gesperrt – dann nur für diese Sitzung
  }
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(id)}"]`)) {
    const levels = VW.forDisplay(wave);
    for (const w of el.querySelectorAll('.wave')) {
      waveLevels.set(w, levels);
      delete w.dataset.bars;
      fitWaveBars(w, w.clientWidth || 1000);
    }
  }
}

function waveBarEls(levels, count = VOICE_BARS_SHOWN) {
  return Array.from(VW.resample(levels, count), (v) => h('i', { style: { height: `${Math.round(v * 1000) / 10}%` } }));
}

/**
 * So viele Striche passen in [width] Pixel, ohne schmaler als 1,5 px zu werden (2 px Abstand) – höchstens VOICE_BARS_SHOWN
 * (so viele stehen in der Blase in Ruhe), mindestens 12.
 */
function waveBarCount(width) {
  return Math.max(12, Math.min(VOICE_BARS_SHOWN, Math.floor((width + 2) / 3.5)));
}

/** Pegel je Wellenform-Element – für das Nachzählen der Striche, wenn sich die Breite ändert. */
const waveLevels = new WeakMap();

/**
 * Striche passend zur Breite: Rückt beim Abspielen die Tempo-Pille herein (oder ist das Gespräch schmal), werden es weniger,
 * statt dass sie über die Wellenform hinaus unter die Pille ragen. Weggenommene Elemente melden sich ab.
 */
const waveFit =
  typeof ResizeObserver === 'function'
    ? new ResizeObserver((entries) => {
        for (const e of entries) {
          if (!e.target.isConnected) waveFit.unobserve(e.target);
          else fitWaveBars(e.target, e.contentRect.width);
        }
      })
    : null;

function fitWaveBars(wave, width) {
  const levels = waveLevels.get(wave);
  if (!levels || !(width > 0)) return;
  const count = waveBarCount(width);
  if (Number(wave.dataset.bars) === count) return;
  wave.dataset.bars = String(count);
  for (const bars of wave.querySelectorAll('.wave-bars')) bars.replaceChildren(...waveBarEls(levels, count));
}

const speedLabel = (speed) => `${fmtSpeed.format(speed)}×`;

/**
 * Sprachnachricht wie in der App (M3 Expressive): tonaler Abspielknopf – rund, beim Abspielen ein abgerundetes Quadrat –,
 * daneben die Wellenform über die übrige Breite (gespielt in der Akzentfarbe, fließend je Bild, der Rest neutral
 * durchscheinend), rechts Mikrofon und Dauer bzw. Position, beim Abspielen davor die Tempo-Pille; kein Profilbild. Darunter
 * nur, was es sonst noch zu sagen gibt (Funkspruch, lädt auf dem Handy; in der Nachrichteninfo Zeit und Häkchen). Klicken
 * oder Ziehen spult. Das Mikrofon ist grün, solange eine eingehende ungehört ist, an eigenen grau, bis alle Empfänger sie
 * abgespielt haben (voice.heard), sonst blau.
 */
function voiceEl(m) {
  const levels = VW.forDisplay(voiceWaveform(m));
  const wave = h(
    'div',
    { class: 'wave', role: 'slider', tabindex: '0', 'aria-label': t('voice_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'wave-bars' }, waveBarEls(levels)),
    h('div', { class: 'wave-bars fill' }, waveBarEls(levels)),
  );
  wave.dataset.bars = String(VOICE_BARS_SHOWN);
  waveLevels.set(wave, levels);
  waveFit?.observe(wave);
  // Funkspruch (Funkgerät am Handy): wie eine Sprachnachricht, mit Kennzeichen und Antenne statt Mikrofon.
  const radio = m.voice?.radio ? h('span', { class: 'radio-badge' }, t('radio_message')) : null;
  // Lange Sprachnachricht (als Datei), die das Handy noch lädt: Antippen stößt das Laden dort an.
  const loading = m.voice?.ready === false;
  const btn = h('button', { class: 'play', title: loading ? t('voice_loading_phone') : t('play') }, icon(loading ? 'download' : 'play'));
  const speed = h('button', { class: 'speed', title: t('playback_speed') }, speedLabel(S.voiceSpeed));
  const unplayed = !m.outgoing && m.voice && m.voice.played === false;
  const heard = m.outgoing ? m.voice?.heard === true : !unplayed;
  // Eigene ohne (alle) Quittungen: ob abgespielt, ist unbekannt – dann ohne Angabe.
  const state = unplayed ? t('voice_not_played') : heard ? t('voice_played') : null;
  const mic = h('span', { class: 'v-mic', role: state ? 'img' : null, title: state, 'aria-label': state }, icon(m.voice?.radio ? 'antenna' : 'mic'));
  const meta = metaEl(m);
  const foot = radio || loading || meta ? h('div', { class: 'v-foot' }, radio, loading ? h('span', { class: 'v-loading' }, t('voice_loading_phone')) : null, meta) : null;
  const el = h(
    'div',
    { class: `voice${unplayed ? ' unplayed' : ''}${m.outgoing && heard ? ' heard' : ''}`, 'data-voice-id': m.id, 'data-ms': String(m.voice?.ms || 0) },
    btn,
    wave,
    h('div', { class: 'v-side' }, speed, mic, h('span', { class: 'dur' }, duration(m.voice?.ms))),
    // „In Text umwandeln“ bzw. der Text (Stufe 69, assistant.js).
    MeshAssistant.transcriptEl(m),
    foot,
  );
  btn.onclick = () => toggleVoice(m, voiceChains(el));
  speed.onclick = (e) => {
    e.stopPropagation();
    cycleVoiceSpeed();
  };
  wireVoiceSeek(wave, m);
  syncVoiceEl(el);
  // Fehlt die Wellenform: kurze rechnet die Oberfläche nach, sobald sie zu sehen sind; lange beim Abspielen (voiceAudio).
  if (wantsWave(m) && (m.voice?.ms || 0) <= WAVE_AUTO_MAX_MS) MeshMediaLoad.whenVisible(el, () => scheduleWaveAnalysis(m.id));
  return el;
}

/**
 * Im Chat gestartet, geht es am Ende mit der direkt folgenden Sprachnachricht desselben Absenders weiter (voicechain.js);
 * in der Nachrichteninfo bleibt es wie in der App bei dieser einen.
 */
function voiceChains(el) {
  return !el.closest('.msginfo-preview');
}

/** Sprachnachricht, die gerade lädt ({ id, promise }) – die zuletzt angeklickte gewinnt. */
let voiceLoading = null;

/**
 * Audio-Element der Nachricht; es spielt immer nur eine. Ein zweiter Klick, solange sie noch lädt, bekommt dasselbe
 * Element; wurde inzwischen eine andere angeklickt, null. Sonst entstünden zwei, und das nicht mehr in S.audio stehende
 * spielte weiter, während die Blase „angehalten“ zeigt.
 */
async function voiceAudio(m) {
  if (S.audio?.id === m.id) {
    // Eine andere, die noch lädt, kommt nicht mehr dran.
    voiceLoading = null;
    return S.audio.el;
  }
  if (voiceLoading?.id === m.id) return voiceLoading.promise;
  S.audio?.el.pause();
  const loading = { id: m.id, promise: null };
  voiceLoading = loading;
  loading.promise = loadMedia(m.id, { message: m.id }).then(
    (url) => (voiceLoading === loading ? createVoiceAudio(m, url) : null),
    (e) => {
      if (voiceLoading !== loading) return null;
      voiceLoading = null;
      throw e;
    },
  );
  return loading.promise;
}

function createVoiceAudio(m, url) {
  voiceLoading = null;
  S.audio?.el.pause();
  // Außerhalb des Dokuments: beim Wiedergabegerät aus Einstellungen → Audio selbst anmelden.
  const a = MeshAudioDevices.media(new Audio(url));
  a.preservesPitch = true;
  a.playbackRate = S.voiceSpeed;
  S.audio = { id: m.id, el: a, ms: m.voice?.ms || 0 };
  a.onplay = () => {
    // Nie zwei Tonquellen zugleich: Videos mit Ton und Musik halten an (video.js, music.js).
    pauseVideos();
    pauseMusic();
    markVoicePlayed(m.id);
    // Lange ohne Wellenform: jetzt nachrechnen – die Datei ist ohnehin da.
    if (wantsWave(m)) scheduleWaveAnalysis(m.id);
    syncAllVoice();
    startVoiceLoop();
  };
  a.onpause = () => syncAllVoice();
  a.onended = () => {
    const chain = S.audio?.el === a && S.audio.chain;
    if (S.audio?.el === a) S.audio = null;
    syncAllVoice();
    if (chain) playNextVoice(m.id);
  };
  return a;
}

/**
 * Wie in der App und bei WhatsApp: die direkt folgende Sprachnachricht desselben Absenders (voicechain.js) – eine Antwort
 * dazwischen, auch als Sprachnachricht, beendet die Kette. Ist inzwischen ein anderer Chat offen, findet sie nichts.
 */
async function playNextVoice(id) {
  const next = MeshVoiceChain.next(S.msgs, id);
  if (!next) return;
  try {
    const a = await voiceAudio(next);
    // Inzwischen eine andere angeklickt bzw. schon am Laufen.
    if (!a || !a.paused) return;
    if (S.audio?.el === a) S.audio.chain = true;
    await a.play();
  } catch (e) {
    // Ohne Klick darf der Browser das Abspielen verweigern (Autoplay) – dann bleibt es still bei der einen.
    if (e?.name !== 'NotAllowedError') toast(t('voice_failed', { error: errorText(e) }));
  }
}

/**
 * Hier abgespielt: Das Handy markiert die Sprachnachricht als gehört wie beim Abspielen in der App,
 * der Absender erfährt es (ältere Apps kennen „played“ nicht – dann bleibt das Mikrofon grün). Das
 * Mikrofon wird sofort blau.
 */
function markVoicePlayed(id) {
  const m = S.msgs.find((x) => x.id === id);
  if (!m || m.outgoing || m.voice?.played !== false) return;
  m.voice = { ...m.voice, played: true };
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(id)}"]`)) {
    el.classList.remove('unplayed');
    const mic = el.querySelector('.v-mic');
    mic?.setAttribute('title', t('voice_played'));
    mic?.setAttribute('aria-label', t('voice_played'));
  }
  if (S.app.connected) api.rpc('played', { message: id }).catch(() => {});
}

/** chain: am Ende mit der nächsten weiter ([voiceChains]). */
async function toggleVoice(m, chain = false) {
  try {
    const a = await voiceAudio(m);
    if (!a) return;
    if (a.paused) {
      if (S.audio?.el === a) S.audio.chain = chain;
      await a.play();
    } else {
      a.pause();
    }
  } catch (e) {
    toast(t('voice_failed', { error: errorText(e) }));
  }
}

/** Gesamtdauer in Sekunden – Chromium kennt sie bei manchen Dateien erst spät. */
function voiceSeconds(a, ms) {
  return Number.isFinite(a.duration) && a.duration > 0 ? a.duration : (ms || 0) / 1000;
}

async function seekVoice(m, p, chain = false) {
  try {
    const a = await voiceAudio(m);
    if (!a) return;
    if (S.audio?.el === a) S.audio.chain = chain;
    const apply = () => {
      a.currentTime = p * voiceSeconds(a, m.voice?.ms);
      paintVoiceProgress();
    };
    if (a.readyState >= 1) apply();
    else a.addEventListener('loadedmetadata', apply, { once: true });
    if (a.paused) await a.play();
  } catch (e) {
    toast(t('voice_failed', { error: errorText(e) }));
  }
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen; Pfeiltasten ±5 s. */
function wireVoiceSeek(wave, m) {
  const fraction = (e) => {
    const r = wave.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / (r.width || 1)));
  };
  wave.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    const el = wave.closest('.voice');
    wave.setPointerCapture(e.pointerId);
    el.classList.add('dragging');
    setVoiceProgress(el, fraction(e));
    const move = (ev) => setVoiceProgress(el, fraction(ev));
    const end = (ev) => {
      wave.removeEventListener('pointermove', move);
      wave.removeEventListener('pointerup', end);
      wave.removeEventListener('pointercancel', end);
      el.classList.remove('dragging');
      if (ev.type === 'pointerup') seekVoice(m, fraction(ev), voiceChains(wave));
      else syncVoiceEl(el);
    };
    wave.addEventListener('pointermove', move);
    wave.addEventListener('pointerup', end);
    wave.addEventListener('pointercancel', end);
  });
  wave.addEventListener('keydown', (e) => {
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      toggleVoice(m, voiceChains(wave));
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      const a = S.audio?.id === m.id ? S.audio.el : null;
      const total = a ? voiceSeconds(a, m.voice?.ms) : (m.voice?.ms || 0) / 1000;
      const now = a ? a.currentTime : 0;
      if (total > 0) seekVoice(m, Math.min(1, Math.max(0, (now + (e.key === 'ArrowLeft' ? -5 : 5)) / total)), voiceChains(wave));
    }
  });
}

function setVoiceProgress(el, p) {
  el.style.setProperty('--p', p.toFixed(4));
  const wave = el.querySelector('.wave');
  const now = String(Math.round(p * 100));
  if (wave && wave.getAttribute('aria-valuenow') !== now) wave.setAttribute('aria-valuenow', now);
}

/** Zustand eines Elements aus S.audio: aktiv, spielt, Fortschritt, Zeit, Geschwindigkeit. */
function syncVoiceEl(el) {
  const s = S.audio;
  const active = !!s && s.id === el.dataset.voiceId;
  const playing = active && !s.el.paused;
  el.classList.toggle('active', active);
  el.classList.toggle('playing', playing);
  const btn = el.querySelector('.play');
  btn.replaceChildren(icon(playing ? 'pause' : 'play'));
  btn.title = t(playing ? 'pause' : 'play');
  el.querySelector('.speed').textContent = speedLabel(S.voiceSpeed);
  if (el.classList.contains('dragging')) return;
  const total = active ? voiceSeconds(s.el, s.ms) : 0;
  setVoiceProgress(el, active && total > 0 ? Math.min(1, s.el.currentTime / total) : 0);
  el.querySelector('.dur').textContent = duration(active && s.el.currentTime > 0 ? s.el.currentTime * 1000 : Number(el.dataset.ms));
}

function syncAllVoice() {
  for (const el of document.querySelectorAll('.voice[data-voice-id]')) syncVoiceEl(el);
}

/**
 * Wiedergabeposition für die Anzeige in Sekunden. Steht currentTime zwischen zwei Bildern still (die
 * Uhr des Audios springt unter Last in Stücken), wird mit der Geschwindigkeit weitergerechnet –
 * höchstens 0,25 s und nie zurück, außer beim Spulen.
 */
function voicePosition(s) {
  const a = s.el;
  const now = performance.now();
  if (a.paused || a.currentTime !== s.clockTime) {
    s.clockTime = a.currentTime;
    s.clockAt = now;
  }
  let shown = a.paused ? a.currentTime : Math.min(a.currentTime + 0.25, a.currentTime + ((now - s.clockAt) / 1000) * a.playbackRate);
  if (!a.paused && s.shown !== undefined && shown < s.shown && s.shown - shown < 0.3) shown = s.shown;
  s.shown = shown;
  return shown;
}

/** Fortschritt je Bild statt bei timeupdate (das kommt nur etwa viermal je Sekunde). */
function paintVoiceProgress() {
  const s = S.audio;
  if (!s) return;
  const position = voicePosition(s);
  const total = voiceSeconds(s.el, s.ms);
  const text = duration(position * 1000);
  for (const el of document.querySelectorAll(`.voice[data-voice-id="${CSS.escape(s.id)}"]`)) {
    if (el.classList.contains('dragging')) continue;
    setVoiceProgress(el, total > 0 ? Math.min(1, position / total) : 0);
    // Die Zeit nur beim Sekundenwechsel neu setzen – nicht in jedem Bild (jedes Setzen ist eine Änderung im DOM).
    const dur = el.querySelector('.dur');
    if (dur.textContent !== text) dur.textContent = text;
  }
}

let voiceFrame = 0;
function startVoiceLoop() {
  if (voiceFrame) return;
  const step = () => {
    voiceFrame = 0;
    paintVoiceProgress();
    if (S.audio && !S.audio.el.paused) voiceFrame = requestAnimationFrame(step);
  };
  voiceFrame = requestAnimationFrame(step);
}

function cycleVoiceSpeed() {
  S.voiceSpeed = VOICE_SPEEDS[(VOICE_SPEEDS.indexOf(S.voiceSpeed) + 1) % VOICE_SPEEDS.length];
  if (S.audio) S.audio.el.playbackRate = S.voiceSpeed;
  try {
    localStorage.setItem('voiceSpeed', String(S.voiceSpeed));
  } catch {
    // nur für diese Sitzung
  }
  syncAllVoice();
}

const isVideoFile = (m) => /^video\//.test(m.file?.mime || '');

/** Wie weit eine eingehende Datei schon auf dem Handy ist (P2P), 0…1. */
function phoneProgress(f) {
  return f.chunks ? Math.min(1, (f.have || 0) / f.chunks) : 0;
}

/** Dokument wie in der App: eingelassene Kachel mit tonalem Symbol (Dateiendung darauf), Name, Größe und Stand, Knöpfe rechts. */
function fileEl(m) {
  const f = m.file || {};
  const ext = (f.name || '').split('.').pop().slice(0, 4).toUpperCase() || t('file').toUpperCase();
  const pct = Math.round(phoneProgress(f) * 100);
  const state = f.complete ? '' : f.wanted ? t('phone_loading', { pct }) : t('not_on_phone');
  const btn = (name, title, fn) => h('button', { class: 'icon-btn small', title, onclick: (e) => { e.stopPropagation(); fn(); } }, icon(name));
  const actions = f.complete
    ? [btn('open', t('open'), () => openMessageFile(m)), btn('download', t('save_as'), () => saveMessageFile(m))]
    : f.wanted
      ? []
      : [btn('download', t('download_to_phone'), () => fetchToPhone(m))];
  return h(
    'div',
    { class: 'attachment', ondblclick: () => f.complete && openMessageFile(m) },
    h('div', { class: 'file-icon' }, icon('doc'), h('span', { class: 'file-ext' }, ext)),
    h(
      'div',
      { class: 'a-main' },
      h('div', { class: 'a-name', title: f.name || '' }, f.name || t('file')),
      h('div', { class: 'a-sub' }, [f.size ? bytes(f.size) : '', state].filter(Boolean).join(' · ')),
      !f.complete && f.wanted ? h('div', { class: 'dl-bar phone' }, h('i', { style: { width: `${pct}%` } })) : null,
      downloadBar({ message: m.id }),
    ),
    h('div', { class: 'a-actions' }, actions),
  );
}

/** Video in der Blase: Vorschaubild, Klick spielt dort ab (video.js). */
function videoEl(m) {
  return videoBox(m);
}

function locationEl(m) {
  const loc = m.location;
  const url = `https://www.openstreetmap.org/?mlat=${loc.lat}&mlon=${loc.lon}#map=16/${loc.lat}/${loc.lon}`;
  const map = h('a', { class: 'map', href: '#', 'data-url': url, title: t(canUse('liveMap') ? 'map_open' : 'open_in_osm') }, icon('place'));
  // Live-Standorte wandern – die Kachel hängt an der Position: je Nachricht eine Fassung, die neue ersetzt die alte.
  const key = `${m.id}#map`;
  const variant = `${loc.lat.toFixed(4)},${loc.lon.toFixed(4)}`;
  lazyImage(
    map,
    key,
    () => loadMedia(key, { message: m.id, map: true, w: 640, h: 300 }, { variant, urgent: false }),
    (src) => {
      const img = h('img', { alt: '' });
      setImageSource(img, src);
      map.classList.add('has-image');
      map.replaceChildren(img, h('span', { class: `map-pin${loc.live ? ' live' : ''}` }, icon('place')), h('span', { class: 'map-attr' }, '© OpenStreetMap'));
    },
    { variant },
  );
  // Netz-Chats (Stufe 12): Name und Anschrift bzw. Beschriftung im Text; ein Live-Standort im Netz zeigt nur den Beginn.
  const lines = String(m.text || '')
    .split('\n')
    .map((l) => l.trim())
    .filter(Boolean);
  const network = currentChat()?.netLabel || currentChat()?.network || t('location');
  let title;
  let sub;
  if (loc.inNetwork) {
    title = h('div', { class: 'loc-title' }, t('live_location_in_network', { name: network }));
    sub = [t('live_location_in_network_hint', { name: network }), ...lines].join('\n');
  } else if (loc.live) {
    title = h('div', { class: 'live' }, h('span', { class: 'live-dot' }), t('live_location_until', { time: fmtTime.format(loc.until) }));
    sub = t('updated_at', { time: fmtTime.format(loc.updated || m.time) });
  } else {
    title = h('div', { class: 'loc-title' }, lines[0] || t('location'));
    sub = lines.length > 1 ? lines.slice(1).join('\n') : `${loc.lat.toFixed(5)}, ${loc.lon.toFixed(5)}`;
  }
  return h('div', { class: 'location' }, map, title, h('div', { class: 'compose-hint left loc-sub' }, sub));
}

function linkCardEl(m) {
  const link = m.link;
  let host = '';
  try {
    host = new URL(link.url).hostname.replace(/^www\./, '');
  } catch {
    host = link.url;
  }
  // Hat die Vorschau ein Bild, steht sein Platz von Anfang an da: Kommt es vom Handy, bricht der Text nicht neu um und
  // die Blase wird nicht nachträglich höher. Nur wenn es ausbleibt, fällt der Platz weg.
  const slot = link.hasImage ? h('div', { class: 'lc-img' }) : null;
  const card = h(
    'a',
    { class: 'link-card', href: '#', 'data-url': link.url },
    slot,
    h('div', { class: 'lc-body' }, link.title ? h('div', { class: 'lc-title' }, link.title) : null, link.description ? h('div', { class: 'lc-desc' }, link.description) : null, h('div', { class: 'lc-host' }, host)),
  );
  if (slot) {
    const key = `${m.id}#link`;
    const show = (url) => {
      const img = h('img', { alt: '' });
      setImageSource(img, url);
      slot.replaceChildren(img);
    };
    const ready = cachedUrl(key);
    if (ready) show(ready);
    else MeshMediaLoad.whenVisible(slot, () => loadMedia(key, { message: m.id, link: true }, { urgent: false }).then(show).catch(() => slot.remove()));
  }
  return card;
}

/** Darf man auf m reagieren? Nicht in Broadcast-Listen, in Netz-Chats nur, wo das Netz es kann; nicht auf Gelöschtes. */
function canReact(m) {
  const chat = currentChat();
  return !!m && !m.deleted && !m.id.startsWith('pending-') && m.kind !== KIND.CALL && !chat?.broadcast && MeshNetCaps.allows(chat, 'react');
}

/** Eigene Reaktion setzen (emoji) bzw. zurücknehmen (null). */
function sendReaction(m, emoji) {
  if (emoji) emojiUsed(emoji);
  api.rpc('react', { message: m.id, emoji }).catch((e) => toast(errorText(e)));
}

/**
 * Reaktionen unter der Blase wie in der App (M3 Expressive): je Emoji ein tonaler Chip mit Zahl, die eigene hervorgehoben;
 * ein Klick nimmt die eigene zurück bzw. reagiert ebenso. Dahinter ein kleiner Knopf „Reaktion hinzufügen“ (schnelle
 * Auswahl, „+“ für alle Emoji). Eigene Emoji der Netze (Stufe 41) als Bild – mit denen kann man hier nicht reagieren.
 */
function reactionsEl(m) {
  if (!m.reactions?.length) return null;
  const can = canReact(m);
  const chips = [...m.reactions]
    .sort((a, b) => b.count - a.count)
    .map((r) => {
      const custom = MeshCustomEmoji.isId(r.image);
      const active = can && (r.mine || !custom);
      const title = r.mine ? t('remove_reaction') : t('react_with', { emoji: r.emoji || '' });
      const chip = h(
        active ? 'button' : 'span',
        {
          class: `reaction${r.mine ? ' mine' : ''}`,
          type: active ? 'button' : null,
          title: active ? title : null,
          'aria-label': `${r.emoji || ''} ${r.count}`,
          'aria-pressed': active ? String(!!r.mine) : null,
        },
        h('span', { class: 'r-emoji' }, reactionGlyph(r)),
        h('span', { class: 'r-count' }, String(r.count)),
      );
      if (active) {
        chip.onclick = (e) => {
          e.stopPropagation();
          sendReaction(m, r.mine ? null : r.emoji);
        };
      }
      return chip;
    });
  const add = can ? h('button', { class: 'reaction-add', type: 'button', title: t('react_add'), 'aria-label': t('react_add') }, icon('addReaction')) : null;
  if (add) {
    add.onclick = (e) => {
      e.stopPropagation();
      openReactions(m, add);
    };
  }
  return h('div', { class: 'reactions', role: 'group', 'aria-label': t('reactions') }, chips, add);
}

function openReactions(m, anchor) {
  if (anchorShut(anchor)) return;
  const mine = m.reactions?.find((r) => r.mine)?.emoji || null;
  const pop = h(
    'div',
    { class: 'popover' },
    QUICK.map((emoji) =>
      h(
        'button',
        {
          class: emoji === mine ? 'mine' : '',
          title: emoji === mine ? t('remove_reaction') : t('react'),
          onclick: () => {
            closeFloating();
            sendReaction(m, emoji === mine ? null : emoji);
          },
        },
        emoji,
      ),
    ),
    // Wie bei WhatsApp: „+“ öffnet die ganze Emoji-Auswahl (emojipicker.js).
    h('button', { class: 'more', title: t('emoji_more'), 'aria-label': t('emoji_more'), onclick: (e) => { e.stopPropagation(); openReactionPicker(m, anchor); } }, icon('add')),
  );
  if (!anchor) return;
  anchor.closest('.msg')?.classList.add('menu-open');
  placeNear(pop, anchor, true);
}

/**
 * Nicht gesendet: rotes Ausrufezeichen neben der Blase wie bei WhatsApp; ein Klick bietet „Erneut
 * senden“ und „Löschen“ (actions.js). Beim Album gilt es für alle nicht gesendeten Teile.
 */
function failedEl(list) {
  const failed = list.filter((x) => x.outgoing && !x.deleted && x.status === STATUS.FAILED);
  if (!failed.length) return null;
  const btn = h('button', { class: 'failed-mark', title: t('not_sent'), 'aria-label': t('not_sent') }, icon('alert'));
  btn.onclick = (e) => {
    e.stopPropagation();
    openFailedMenu(failed, btn);
  };
  return btn;
}

/**
 * Platz für die Knöpfe beim Überfahren (Antworten, Reagieren, Menü) – gefüllt wird nur die Zeile unter der Maus
 * (onMessagesHover). Vorher trug jede Zeile drei Knöpfe mit Symbol, gezeigt wird ohnehin nur einer Satz.
 */
function actionsEl() {
  return h('div', { class: 'actions' });
}

/** Zeile unter der Maus: Ihre Knöpfe kommen hinein, die der vorigen gehen (außer dort ist das Menü offen). */
const HOVER = { row: null };
function onMessagesHover(e) {
  const row = e.target.closest?.('.msg');
  if (row && row !== HOVER.row) showRowActions(row);
}

function showRowActions(row) {
  const prev = HOVER.row;
  if (prev && prev !== row && !prev.classList.contains('menu-open')) prev.querySelector(':scope > .actions')?.replaceChildren();
  HOVER.row = row;
  const slot = row.querySelector(':scope > .actions');
  const m = msgById(row.dataset.id);
  if (slot && m && !slot.firstChild) slot.replaceChildren(...actionButtons(m));
}

/** Neu gezeichnet (Zeile ersetzt bzw. umgebaut): Steht die Maus noch auf der Zeile, bekommt sie ihre Knöpfe wieder. */
function refreshRowActions() {
  const row = HOVER.row;
  if (!row) return;
  if (!row.isConnected) HOVER.row = null;
  else if (row.matches(':hover')) showRowActions(row);
}

function actionButtons(m) {
  if (m.kind === KIND.CALL || m.id.startsWith('pending-')) return [];
  const more = h('button', { title: t('more_options') }, icon('down'));
  more.onclick = (e) => {
    e.stopPropagation();
    openMessageMenu(m, more);
  };
  if (m.deleted) return [more];
  // In einer Broadcast-Liste sähe niemand eine Reaktion – reagiert wird im Einzelchat. Netz-Chats: nur, was das Netz kann.
  const chat = currentChat();
  const react = chat?.broadcast || !MeshNetCaps.allows(chat, 'react') ? null : h('button', { title: t('react') }, icon('emoji'));
  if (react) {
    react.onclick = (e) => {
      e.stopPropagation();
      openReactions(m, react);
    };
  }
  const reply = MeshNetCaps.allows(chat, 'reply') ? h('button', { title: t('reply') }, icon('reply')) : null;
  if (reply) reply.onclick = () => startReply(m);
  // Im Thread antworten bzw. Thread öffnen (Stufe 36, threadview.js) – neben „Antworten“ wie bei Element.
  const action = threadActionFor(m);
  const thread = action ? h('button', { title: action.label, 'aria-label': action.label }, icon('thread')) : null;
  if (thread) {
    thread.onclick = (e) => {
      e.stopPropagation();
      action.run();
    };
  }
  return (m.outgoing ? [more, react, thread, reply] : [reply, thread, react, more]).filter(Boolean);
}

/** Zitat über einer Antwort; ein Klick springt zur zitierten Nachricht. null = keine Antwort. */
function replyQuoteEl(m) {
  // replyFallback (Stufe 36): replyTo ist nur der Rückfall für Geräte ohne Threads – kein Zitat (threads.js).
  if (!MeshThreads.showsQuote(m) || m.deleted) return null;
  // Zitierte Nachricht geladen: Vorschaubild (Foto, Video) und Text samt Symbol wie in der App – sonst, was das Handy schickt.
  const target = m.reply.id ? msgById(m.reply.id) : null;
  const thumb = quoteThumb(target);
  const info = target ? quoteInfo(target, !!thumb) : quoteInfoOfReply(m.reply);
  const q = quoteEl({ sender: m.reply.sender, kind: target ? target.kind : m.reply.kind, ...info }, thumb);
  if (m.reply.id) {
    q.classList.add('clickable');
    q.title = t('jump_to_message');
    q.onclick = (e) => {
      e.stopPropagation();
      jumpTo(S.open, m.reply.id);
    };
  }
  return q;
}

/** Über einer Videonotiz (videonote.js): „Weitergeleitet“ und das Zitat in einer kleinen Blase; null = nichts davon. */
function noteHeadEl(m) {
  const quote = replyQuoteEl(m);
  if (!m.forwarded && !quote) return null;
  return h('div', { class: 'note-head' }, m.forwarded ? h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')) : null, quote);
}

/**
 * Blase einer Nachricht wie in der App (M3 Expressive): ohne Spitze, Ecken je nach Lage in der Gruppe (style.css). Ein Foto,
 * Video bzw. Foto als Datei ohne Bildunterschrift, Zitat und „Weitergeleitet“ füllt sie randlos (.edge). Zeit und Häkchen
 * stehen im Verlauf darunter (metaBelowEl), sonst wie bisher darin; die Reaktionen hängt messageRow darunter.
 */
function bubbleEl(m, showSender) {
  const bubble = h('div', { class: 'bubble' });
  // append macht aus null den Text „null“ – metaEl & Co. sind im Verlauf null.
  const add = (...parts) => bubble.append(...childNodes(parts));
  // Ohne Zeile für Zeit und Häkchen: Platz darunter, solange sie in der Blase stehen (Nachrichteninfo).
  const metaPad = () => META.inside && bubble.classList.add('meta-pad');
  if (showSender) add(senderEl(m));
  if (m.forwarded && !m.deleted) add(h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')));
  if (m.story && !m.deleted) add(storyQuoteEl(m));
  const quote = replyQuoteEl(m);
  if (quote) add(quote);
  const caption = (text) => h('div', { class: 'text' }, messageTextNodes(m, text), metaSpace());
  // Foto bzw. Video: randlos, wenn nichts anderes in der Blase steht – Zeit und Häkchen dann auf dem Bild.
  const media = (el) => {
    bubble.classList.add('media');
    const bare = !m.text && !quote && !m.forwarded && !m.story;
    if (bare) bubble.classList.add('edge');
    add(el, m.text ? caption(m.text) : null, metaEl(m, bare || !m.text));
  };
  if (m.deleted) {
    add(h('div', { class: 'text deleted' }, m.outgoing ? t('deleted_mine') : t('deleted'), metaSpace()), metaEl(m));
  } else if (m.viewOnceElsewhere) {
    // Einmal-Ansicht, die nur am Handy aufgeht (Stufe 52, Bridge-Link 1.28; extras.js).
    add(viewOnceElsewhereEl(m), metaEl(m));
  } else if (m.netInvite) {
    // Einladung in eine Gruppe eines Netzes als Karte (Stufe 52, Bridge-Link 1.28; extras.js); ältere Handys schicken nur den Text.
    bubble.classList.add('card-bubble');
    metaPad();
    add(netInviteEl(m), metaEl(m));
  } else if (m.viewOnce) {
    // „Einmal ansehen“ (extras.js): nur ein Platzhalter, geöffnet wird auf dem Handy.
    add(viewOnceEl(m), metaEl(m));
  } else if (m.card && cardEl(m)) {
    // Kontakte bzw. Termin (cards.js) – als Karten-Nachricht oder .vcf-/.ics-Datei.
    bubble.classList.add('card-bubble');
    add(cardEl(m));
    if (m.kind === KIND.FILE && m.text) add(caption(m.text));
    else metaPad();
    add(metaEl(m));
  } else if (m.kind === KIND.IMAGE) {
    media(imageEl(m));
  } else if (m.kind === KIND.VOICE) {
    // In der Nachrichteninfo stehen Uhrzeit und Haken in der Sprachnachricht unten rechts.
    add(voiceEl(m));
  } else if (MeshImageFile.showsAsImage(m)) {
    media(fileImageEl(m));
  } else if (m.kind === KIND.FILE && isVideoFile(m)) {
    // Auch GIFs als Video (file.gif, etwa aus WhatsApp): video.js lässt sie stumm in Schleife laufen, sobald sie zu sehen sind.
    media(videoEl(m));
  } else if (m.kind === KIND.FILE && isAudioFile(m)) {
    // Musik und andere Tondateien: eigene Blase mit Spieler (music.js).
    add(musicEl(m));
    if (m.text) add(caption(m.text));
    else metaPad();
    add(metaEl(m));
  } else if (m.kind === KIND.FILE) {
    bubble.classList.add('file-bubble');
    add(fileEl(m));
    if (m.text) add(caption(m.text));
    else metaPad();
    add(metaEl(m));
  } else if (m.kind === KIND.POLL && m.poll) {
    // In der Nachrichteninfo stehen Uhrzeit und Haken in der Umfrage neben „Stimmen ansehen“.
    bubble.classList.add('wide');
    add(pollEl(m));
  } else if (m.kind === KIND.LOCATION && m.location) {
    metaPad();
    add(locationEl(m), metaEl(m));
  } else if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) {
    // Bitte um den Live-Standort (locreq.js); ältere Handys schicken kein locationRequest – dann bleibt es der Text.
    metaPad();
    add(locationRequestEl(m), metaEl(m));
  } else if (m.kind === KIND.CALL) {
    metaPad();
    add(callEl(m), metaEl(m));
  } else if (m.stickerPack) {
    // Geteiltes Sticker-Paket (Stufe 39, sticker.js); ältere Handys schicken nur den Text.
    bubble.classList.add('card-bubble');
    metaPad();
    add(stickerPackEl(m), metaEl(m));
  } else if (feedShareOf(m)) {
    // Geteilter Beitrag (Stufe 62, feed.js): Karte „Beitrag im Feed“ statt Link und Linkvorschau – der Text nur, wenn er mehr
    // ist als der Link.
    const shared = feedShareOf(m);
    bubble.classList.add('card-bubble');
    add(feedShareEl(m, shared));
    if (shared.onlyLink) metaPad();
    else add(caption(m.text || ''));
    add(metaEl(m));
  } else {
    if (m.link) add(linkCardEl(m));
    // Einladungslink des Netzes (Stufe 52, netCaps.inviteLinks): darunter „Gruppe beitreten“ (extras.js).
    const inviteLink = !m.outgoing && m.kind === KIND.TEXT ? MeshNetInvite.linkIn(m.text, currentChat()?.netCaps?.inviteLinks) : null;
    add(caption(m.text || ''), inviteLink ? inviteLinkEl(m, inviteLink) : null, metaEl(m));
  }
  return bubble;
}

/**
 * Anruf im Chat – auch aus anderen Netzen (Bridge-Link 1.9). Verpasst bzw. abgelehnt rot, darunter die Dauer; ältere Handys
 * schicken nur den Text (call fehlt).
 */
function callEl(m) {
  const c = m.call;
  const text = h('div', { class: 'call-text' }, h('span', {}, m.text || t('voice_call')));
  if (c?.sec > 0) text.append(h('small', { class: 'call-duration' }, callDuration(c.sec * 1000)));
  // Netz-Einzelchat, den das Handy als anrufbar meldet (Stufe 25): Klick ruft über die Bridge zurück (nur Sprache).
  const chat = currentChat();
  if (chat?.network && netCallable(chat)) {
    const label = t('call_start_net', { network: chat.netLabel || chat.network });
    return h(
      'div',
      { class: `${c?.missed ? 'call missed' : 'call'} call-back`, role: 'button', tabindex: '0', title: label, onclick: () => !callBusy() && startCall(chat, false) },
      h('span', { class: 'call-ic' }, icon('call')),
      text,
    );
  }
  // Wie in der App eine eingelassene Kachel mit tonalem Symbol (style.css).
  return h('div', { class: c?.missed ? 'call missed' : 'call' }, h('span', { class: 'call-ic' }, icon('call')), text);
}

/** Inhalt der großen Anzeige: der Text ohne Leerraum außen, eigene Emoji der Netze (Stufe 41) als Bild. */
function bigEmojiNodes(m) {
  const emojis = MeshCustomEmoji.clean(m.emojis, m.text);
  if (!emojis.length) return m.text.trim();
  const lead = m.text.length - m.text.trimStart().length;
  return MeshTextFormat.render(m.text.trim(), { emojis: emojis.map((e) => ({ ...e, start: e.start - lead })), emojiImage: fillCustomEmoji });
}

/** Nur Emoji: groß ohne Blase; Zeit und Häkchen als Pille darunter nur außerhalb des Verlaufs (dort unter der Gruppe). */
function bigEmojiEl(m, count, showSender) {
  const meta = META.inside ? h('span', { class: 'emoji-meta' }, m.starred ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null, broadcastMark(m), fmtTime.format(m.time), m.outgoing ? statusTick(m) : null) : null;
  return h('div', { class: 'emoji-col', style: { position: 'relative' } }, showSender ? senderEl(m) : null, h('div', { class: `big-emoji n${count}` }, bigEmojiNodes(m)), meta);
}

function plainText(m) {
  // Status-Antworten (story) zeigen ihr Status-Zitat in der Blase – auch eine reine Emoji-Reaktion auf einen Status.
  return m.kind === KIND.TEXT && !m.deleted && !MeshThreads.showsQuote(m) && !m.story && !m.forwarded && !m.link;
}

function groupable(m) {
  return m && !m.system && m.kind !== KIND.CALL;
}

/**
 * Album-Kachel: Foto oder Video, Klick öffnet die Vollbildansicht an dieser Stelle – Videos spielen
 * dort gleich ab (fehlt eins noch auf dem Handy, lädt es es und die Ansicht wartet).
 */
function albumTile(m, more) {
  const img = h('img', { alt: '' });
  // Fotos in „Original“ sind Dateien mit Vorschaubild – wie Videos, nur ohne Abspielknopf.
  const fileImage = MeshImageFile.showsAsImage(m);
  const video = m.kind === KIND.FILE && !fileImage;
  const tile = h('div', { class: 'tile', 'data-mid': m.id, onclick: () => openViewer(m.id) }, img);
  if (video) tile.append(h('div', { class: 'play-badge small' }, m.file?.complete ? icon('play') : icon('download')));
  if (video && m.file?.ms && !more) tile.append(h('span', { class: 'tile-dur' }, duration(m.file.ms)));
  if (more) tile.append(h('div', { class: 'more' }, `+${more}`));
  const source = mediaSource(m);
  if (source) lazyImage(tile, source.key, () => source.load(false), (url) => setImageSource(img, url));
  return tile;
}

/**
 * Mehrere Fotos/Videos zusammen gesendet: Raster wie in der App (ab vier 2×2 mit „+N“) – ohne Bildunterschrift und
 * „Weitergeleitet“ randlos in der Form der Blase.
 */
function albumBubble(list, showSender) {
  const first = list[0];
  const last = list[list.length - 1];
  const captioned = list.find((m) => m.text);
  const bare = !captioned && !first.forwarded;
  const shown = list.slice(0, 4);
  const extra = list.length - shown.length;
  return h(
    'div',
    { class: `bubble album${bare ? ' edge' : ''}` },
    showSender ? senderEl(first) : null,
    first.forwarded ? h('div', { class: 'forwarded' }, icon('forward'), t('forwarded')) : null,
    h('div', { class: `album-grid n${Math.min(4, list.length)}` }, shown.map((m, i) => albumTile(m, i === 3 && extra > 0 ? extra : 0))),
    captioned ? h('div', { class: 'text' }, messageTextNodes(captioned, captioned.text), metaSpace()) : null,
    metaEl(last, !captioned),
  );
}

/**
 * Profilbild des Absenders in Gruppen: das, welches das Handy an der Nachricht mitschickt (senderAvatarId – auch in
 * Netz-Gruppen, dort ist der Absender ein Kontakt im Netz), sonst das seines Einzelchats (ältere Handys).
 */
function gutterAvatarId(m, directAvatars) {
  return m.senderAvatarId ?? directAvatars.get(m.senderKey) ?? null;
}

/** Bild am Absender links unten neben der letzten Blase einer Gruppe; ein Klick öffnet die Info zum Mitglied (onMessagesClick). */
function senderPicEl(m, directAvatars) {
  const el = avatar(gutterAvatarId(m, directAvatars), 30, m.sender, m.senderKey);
  if (m.senderKey) {
    el.dataset.member = m.senderKey;
    el.title = m.sender;
  }
  return el;
}

/**
 * Höchstens so weit auseinander bilden Nachrichten desselben Absenders eine Gruppe (eng gestapelte Blasen, Zeit nur unter
 * der letzten) – wie CLUSTER_GAP_MS in der App; sonst stünde unter der Gruppe eine Zeit, die für die oberen nicht stimmt.
 */
const CLUSTER_GAP_MS = 3 * 60000;

/** Nachrichten, deren Zeit ein Klick auf die Blase zeigt (mitten in einer Gruppe) – bis ein anderer Chat aufgeht. */
const REVEALED = new Set();

/**
 * Eine Nachricht (bzw. ein Album) als Zeile im Verlauf wie in der App (M3 Expressive): in Gruppen der Name farbig über der
 * Gruppe (außerhalb der Blase) und das Profilbild unten neben ihrer letzten Blase; darunter die Reaktionen und Zeit und
 * Häkchen (metaBelowEl, sichtbar unter der letzten). first/last: oberste bzw. unterste Blase der Gruppe (messageItems).
 */
function messageRow(m, album, first, last, showSender, group, directAvatars) {
  const list = album || [m];
  const end = list[list.length - 1];
  const reactions = reactionsEl(m);
  const row = h('div', {
    class: `msg ${m.outgoing ? 'out' : 'in'}${first ? ' first' : ''}${last ? ' last' : ''}${reactions ? ' has-reactions' : ''}${list.some((x) => x.edited && !x.deleted) ? ' edited' : ''}${list.some((x) => x.starred) ? ' starred' : ''}${REVEALED.has(m.id) ? ' reveal' : ''}`,
    'data-id': m.id,
    'data-ids': album ? album.map((x) => x.id).join(' ') : null,
    'data-time': m.time,
  });
  // Platz fürs Bild links; das Bild selbst hängt unten an der Blase (style.css, .msg-av).
  if (group && !m.outgoing) row.append(h('div', { class: 'gutter' }));
  // Nur Emoji – auch eigene der Netze (Stufe 41): groß wie in der App.
  const count = plainText(m) ? MeshCustomEmoji.count(m.text, MeshCustomEmoji.clean(m.emojis, m.text), emojiCount) : 0;
  // Videonotiz: runder Kreis ohne Blase (videonote.js); ältere Handys schicken file.videoNote nicht – dann ein Video.
  const content = withMetaBelow(() =>
    album
      ? albumBubble(album, false)
      : count
        ? bigEmojiEl(m, count, false)
        : isSticker(m)
          ? stickerEl(m, false)
          : MeshVideoNoteState.isVideoNote(m)
            ? videoNoteEl(m, false)
            : bubbleEl(m, false),
  );
  // Profilbild der Gruppe (wie bisher in einer .gutter – Info zum Mitglied per Klick, onMessagesClick).
  const pic = group && !m.outgoing && last ? h('div', { class: 'gutter msg-av' }, senderPicEl(m, directAvatars)) : null;
  const col = h(
    'div',
    { class: 'msg-col' },
    showSender ? senderEl(m) : null,
    h('div', { class: 'msg-body' }, pic, content),
    reactions,
    metaBelowEl(end),
  );
  const actions = actionsEl();
  if (m.outgoing) row.append(...[actions, failedEl(list), col].filter(Boolean));
  else row.append(col, actions);
  return row;
}

/** Klick auf eine Blase mitten in einer Gruppe: ihre Zeit zeigen bzw. wieder verbergen (wie in der App). */
function toggleRevealed(row) {
  const id = row.dataset.id;
  const on = !REVEALED.has(id);
  if (on) REVEALED.add(id);
  else REVEALED.delete(id);
  row.classList.toggle('reveal', on);
  const meta = row.querySelector('.meta-below');
  if (on && meta && !row.classList.contains('last')) MeshMotion.enter(meta, [{ opacity: 0, transform: 'translateY(-4px)' }, { opacity: 1, transform: 'none' }], MeshMotion.DUR.fast);
}

/**
 * Unten im Verlauf, solange das Gegenüber tippt bzw. aufnimmt (chat.typing vom Handy): eine kleine Blase mit drei
 * springenden Punkten wie in der App – nicht im Thread (wer dort tippt, weiß der Computer nicht).
 */
function typingRow(chat) {
  const label = chat.recording ? t('recording_audio') : t('typing');
  return h(
    'div',
    { class: `typing-row${chat.group ? ' grouped' : ''}`, role: 'status', 'aria-label': label, title: label },
    h('div', { class: 'typing-bubble' }, chat.recording ? icon('mic', 'typing-mic') : null, h('span', { class: 'typing-dots', 'aria-hidden': 'true' }, h('i'), h('i'), h('i'))),
  );
}

/** Was eine Zeile außer der Nachricht selbst zeigt (Chat, eigenes Profil, Design, Stufe des Handys) – ändert es sich, wird jede neu gezeichnet. */
function rowContext(chat) {
  return JSON.stringify([
    !!chat?.group,
    !!chat?.broadcast,
    chat?.network || null,
    chat?.netLabel || null,
    !!chat?.anonymous,
    chat?.avatarId ?? null,
    S.profile?.avatarId ?? null,
    S.profile?.name ?? null,
    S.profile?.key ?? null,
    isDark(),
    S.app?.phoneApi ?? null,
    S.app?.unsupported ?? null,
    // Nicht der Verbindungszustand: Er steht als Klasse am Verlauf (renderConversation) – sonst baute jedes Einschlafen
    // und Aufwachen des Handys alle Zeilen neu.
  ]);
}

/** Nachricht ohne Haken: Ändert sich nur der, wird er an der Blase getauscht. Fehlgeschlagen zählt mit (rotes Ausrufezeichen). */
const statusless = (x) => ({ ...x, status: x.status === STATUS.FAILED ? 'failed' : null });

/** Was in der Blase von der Uhr abhängt (Umfrage endet, Bitte um den Standort läuft ab) – stellt auch das nächste Neuzeichnen. */
function volatileSig(m, now) {
  if (m.kind === KIND.POLL && m.poll) {
    schedulePollRender(m.poll, now);
    return [pollEnded(m.poll, now), pollStatus(m.poll, now)];
  }
  if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) {
    scheduleLocreqRender(m.locationRequest, now);
    return [locreqState(m.locationRequest, now), locreqUntil(m.locationRequest.until, now), locreqConfirm.has(m.id), canUse('locationRequest')];
  }
  return null;
}

/** Platzhalter-Blasen, solange der Verlauf zum ersten Mal vom Handy kommt (erscheinen erst nach einem Moment, style.css). */
function messageSkeleton() {
  return h(
    'div',
    { class: 'msg-skeleton', 'aria-busy': 'true', 'aria-label': t('loading') },
    [
      ['in', 'w2'],
      ['in', 'w3'],
      ['out', 'w1'],
      ['in', 'w2'],
      ['out', 'w3'],
      ['out', 'w2'],
    ].map(([dir, w]) => h('div', { class: `sk-bubble ${dir} ${w}` })),
  );
}

/**
 * Der Verlauf als Liste von Zeilen: Schlüssel (Nachrichten-ID, Tag …), Stand (sig; base = derselbe ohne Haken) und wie
 * man sie baut. renderMessages baut nur Neues bzw. Geändertes.
 */
function messageItems() {
  const chat = currentChat();
  const group = !!chat?.group;
  const directAvatars = new Map(S.chats.filter((c) => !c.group).map((c) => [c.id, c.avatarId]));
  const ctx = rowContext(chat);
  const now = Date.now();
  const items = [];
  const dayItem = (time) => {
    const label = dayHeader(time);
    return { key: `day:${new Date(time).toDateString()}`, sig: `${label}|${time}`, build: () => h('div', { class: 'day', role: 'heading', 'aria-level': '3', 'data-time': time }, h('span', {}, label)) };
  };
  // Im Thread (threadview.js) oben die Wurzel als volle Nachricht, darunter „N Antworten“ – ältere Antworten laden darunter.
  const th = S.thread;
  if (th) {
    const r = th.rootMessage;
    if (r) {
      items.push(dayItem(r.time));
      const base = JSON.stringify([ctx, 'root', statusless(r), volatileSig(r, now)]);
      const build = () => {
        const row = messageRow(r, null, true, true, group && !r.outgoing, group, directAvatars);
        row.classList.add('thread-root');
        return row;
      };
      items.push({ key: `troot:${r.id}`, base, sig: `${base}|${r.status}`, msg: r, time: r.time, build });
    } else if (!th.loading) {
      items.push({ key: 'troot-missing', sig: '', build: () => h('div', { class: 'system thread-root-missing' }, h('span', {}, t('thread_root_unavailable'))) });
    }
    if (r || !th.loading) {
      const n = threadReplyCount();
      items.push({ key: 'thread-sep', sig: String(n), build: () => threadSepEl(n) });
    }
  }
  if (S.hasMore) {
    items.push({
      key: 'load-more',
      sig: String(!!S.loadingMore),
      build: () => h('div', { class: 'load-more', role: 'status', 'aria-label': S.loadingMore ? t('loading_older') : null }, S.loadingMore ? h('span', { class: 'spinner small' }) : null),
    });
  }
  if (!S.msgs.length && (th ? th.loading : S.loading === S.open)) items.push({ key: 'skeleton', sig: '', build: messageSkeleton });
  // Tag der Nachricht davor: im Thread die Wurzel (ihr Trenner steht schon oben).
  const rootDay = th?.rootMessage ? th.rootMessage.time : null;
  const visualAlbum = (m) => m.album && !m.deleted && !isSticker(m) && (m.kind === KIND.IMAGE || (m.kind === KIND.FILE && isVideoFile(m)) || MeshImageFile.showsAsImage(m));
  // Erst die Einträge (Teile eines Albums zusammengefasst), dann die Gruppen – ob eine Blase die unterste ist, hängt an der nächsten.
  const entries = [];
  for (let i = 0; i < S.msgs.length; i++) {
    const m = S.msgs[i];
    let album = null;
    if (!m.system && visualAlbum(m)) {
      album = [m];
      while (i + 1 < S.msgs.length && visualAlbum(S.msgs[i + 1]) && S.msgs[i + 1].album.id === m.album.id && S.msgs[i + 1].senderKey === m.senderKey) album.push(S.msgs[++i]);
      if (album.length < 2) album = null;
    }
    const list = album || [m];
    // Wurzel eines Threads in der Haupt-Timeline (Zusammenfassung darunter) und Leser in Matrix-Gruppen: Dort endet die Gruppe.
    const root = th || m.system ? null : list.find((x) => MeshThreads.info(x));
    const readers = m.system ? [] : MeshReadMarks.of(list);
    entries.push({ m, album, list, last: list[list.length - 1], root, readers });
  }
  // Gleicher Absender (eigene zählen alle als einer – auch die eben geschriebene ohne Schlüssel), gleicher Tag, höchstens
  // CLUSTER_GAP_MS auseinander, dazwischen weder Zusammenfassung eines Threads noch Leser.
  const joins = (a, b) =>
    !!a && !!b && groupable(a.last) && groupable(b.m) && a.last.outgoing === b.m.outgoing && (b.m.outgoing || a.last.senderKey === b.m.senderKey) &&
    sameDay(a.last.time, b.m.time) && b.m.time - a.last.time <= CLUSTER_GAP_MS && !a.root && !a.readers.length;
  let prev = null;
  // Schlüssel der Zeilen: in Netz-Chats die ursprüngliche Kennung der eigenen Sendung (txn) – benennt die Bridge die Nachricht
  // nach der Bestätigung um, bleibt die Zeile dieselbe (sonst verschwände sie kurz und käme neu). Jeder nur einmal.
  const usedKeys = new Set();
  const rowKey = (x) => {
    const k = x.txn && !usedKeys.has(x.txn) ? x.txn : usedKeys.has(x.id) ? `#${x.id}` : x.id;
    usedKeys.add(k);
    return k;
  };
  entries.forEach((e, i) => {
    const { m, album, list, last, root, readers } = e;
    const key = rowKey(m);
    const older = entries[i - 1];
    const newDay = prev ? !sameDay(prev.time, m.time) : rootDay == null || !sameDay(rootDay, m.time);
    // Trenner als Überschrift: Mit dem Bildschirmleser springt man von Tag zu Tag (statt der schwebenden Pille).
    if (newDay) items.push(dayItem(m.time));
    prev = last;
    if (m.system) {
      items.push({ key, sig: JSON.stringify([m.text || '', m.time]), build: () => h('div', { class: 'system', 'data-time': m.time }, h('span', {}, m.text || '')) });
      return;
    }
    const first = !joins(older, e);
    const lastInGroup = !joins(e, entries[i + 1]);
    const showSender = group && first && !m.outgoing;
    const gutter = group && !m.outgoing ? (lastInGroup ? gutterAvatarId(m, directAvatars) : false) : 0;
    // Zitat mit Vorschaubild: hängt an der zitierten Nachricht, sofern geladen.
    const target = m.reply?.id ? msgById(m.reply.id) : null;
    const base = JSON.stringify([ctx, first, lastInGroup, showSender, gutter, list.map(statusless), target && statusless(target), volatileSig(m, now)]);
    items.push({ key, base, sig: `${base}|${last.status}`, msg: last, out: !!m.outgoing, text: m.text || '', time: m.time, build: () => messageRow(m, album, first, lastInGroup, showSender, group, directAvatars) });
    // Wurzel eines Threads in der Haupt-Timeline: die Zusammenfassung darunter (Stufe 36, threadview.js).
    if (root) items.push({ key: `ts:${key}`, sig: JSON.stringify([ctx, root.threadInfo, root.outgoing, group]), build: () => threadSummaryRow(root, group) });
    // Matrix-Gruppen: wer bis hier gelesen hat, darunter rechts wie bei Element (readmarks.js).
    if (readers.length) items.push({ key: `rm:${key}`, sig: JSON.stringify([ctx, readers]), build: () => readMarksRow(readers, last) });
  });
  // Das Gegenüber tippt bzw. nimmt auf: kleine Blase mit Punkten ganz unten (nicht im Thread).
  if (!th && chat?.typing && S.msgs.length) items.push({ key: 'typing', sig: JSON.stringify([ctx, !!chat.recording]), build: () => typingRow(chat) });
  return items;
}

/**
 * Leser unter der Nachricht m (Matrix-Gruppen, readmarks.js): rechts die Profilbilder – der zuletzt Lesende rechts obenauf –,
 * dahinter „+N“; ein Klick zeigt alle mit Zeitpunkt ([openReadMarks]).
 */
function readMarksRow(readers, m) {
  const title = t('read_by_n', { count: readers.length });
  const more = MeshReadMarks.overflow(readers.length);
  const faces = readers.slice(0, MeshReadMarks.MAX_FACES).reverse();
  const button = h(
    'button',
    {
      class: 'read-marks',
      type: 'button',
      title,
      'aria-label': title,
      onclick: (e) => {
        e.stopPropagation();
        openReadMarks(readers, button);
      },
    },
    faces.map((r) => avatar(r.avatarId, 18, r.name, r.key)),
    more ? h('span', { class: 'rm-more' }, `+${more}`) : null,
  );
  return h('div', { class: 'read-marks-row', 'data-time': m.time }, button);
}

/** „Gelesen von N Personen“: alle Leser mit Bild, Name und Zeitpunkt, zuletzt gelesen zuerst – über den Bildern; Klick = Info. */
function openReadMarks(readers, anchor) {
  // Noch einmal auf dieselben Bilder: nur schließen (wie die Menüs, toggledShut).
  const open = document.querySelector('.read-marks-pop:not(.leaving)');
  closeFloating();
  if (open && open.anchor === anchor) return;
  const title = t('read_by_n', { count: readers.length });
  const pop = h(
    'div',
    { class: 'popover read-marks-pop', role: 'dialog', 'aria-label': title },
    h('div', { class: 'rm-head' }, title),
    h(
      'div',
      { class: 'rm-list' },
      // Ein Klick auf einen Leser öffnet seine Info – wie das Bild am Absender (openSenderInfo).
      readers.map((r) =>
        h(
          'button',
          {
            class: 'rm-item',
            type: 'button',
            onclick: () => {
              closeFloating();
              openSenderInfo(r.key, null, null, { name: r.name, avatarId: r.avatarId });
            },
          },
          avatar(r.avatarId, 32, r.name, r.key),
          h('div', { class: 'rm-body' }, h('div', { class: 'rm-name' }, r.name), h('div', { class: 'rm-time' }, infoTime(r.at))),
        ),
      ),
    ),
  );
  pop.anchor = anchor;
  placeNear(pop, anchor, true);
}

/** Nur der Haken hat sich geändert: ihn tauschen – die Blase bleibt (Hover, Textauswahl, laufende Wiedergabe). */
function patchStatus(row, m) {
  for (const meta of row.querySelectorAll('.meta, .emoji-meta')) {
    const old = [...meta.children].find((c) => c.matches('.tick, .tick-hint'));
    if (!old) continue;
    const tick = statusTick(m);
    if (!tick) {
      old.remove();
      continue;
    }
    old.replaceWith(tick);
    MeshMotion.enter(tick, [{ opacity: 0, transform: 'scale(0.6)' }, { opacity: 1, transform: 'none' }], MeshMotion.DUR.fast);
  }
}

/** Gezeichnete Zeilen des offenen Chats je Schlüssel – bleiben auch, wenn das Gespräch selbst neu aufgebaut wird. */
const MR = { chat: null, rows: new Map() };

/** Höchstens so viele Nachrichten im Verlauf, solange er dem Ende folgt; gekürzt wird auf MSG_KEEP. */
const MSG_LIMIT = 400;
const MSG_KEEP = 240;

/**
 * Verlauf auf den Stand von S.msgs bringen. Vorhandene Zeilen bleiben stehen; neu gebaut wird nur, was neu ist oder sich
 * geändert hat (nur ein anderer Haken: nur der Haken). Die Stelle bleibt: unten bleibt unten (toBottom: ans Ende; Neues
 * unten auch knapp darüber), sonst hält die oberste sichtbare Zeile bzw. restore (scrollAnchor). animate: neue Nachrichten
 * unten gleiten herein – nicht beim ersten Laden, beim Nachladen älterer oder beim Neuzeichnen einer Blase. trim: false
 * lässt die Liste ungekürzt (Sprung zu einer älteren Nachricht).
 */
function renderMessages(toBottom = false, { animate = false, restore = null, trim = true } = {}) {
  const box = document.getElementById('messages');
  if (!box) return;
  // Je Ansicht (Chat bzw. Thread darin) eigene Zeilen.
  if (MR.chat !== viewKey()) {
    MR.chat = viewKey();
    MR.rows = new Map();
    REVEALED.clear();
    S.newBelow = 0;
  }
  // Stand der Tipp-Anzeige, mit dem gezeichnet wird (onChats zeichnet neu, wenn er sich ändert).
  const typingNow = !S.thread && currentChat()?.typing ? (currentChat().recording ? 'rec' : 'typing') : null;
  box._typing = typingNow;
  // Leere Liste (gerade aufgebaut): nichts zu messen – das erspart ein Layout des ganzen Gesprächs.
  const empty = !box.firstChild;
  // Folgt der Verlauf dem Ende, bleibt er dort – auch wenn darunter gerade etwas gewachsen ist (followsEnd).
  const follow = empty || followsEnd(box);
  // Nach oben begrenzt: Wer wieder unten ist, behält die neuesten MSG_KEEP – was weit oben liegt, geht (scrollt man
  // zurück, holt „Ältere laden“ es wieder). Nur am Ende: Dort springt nichts, der Verlauf steht danach wieder unten.
  if (trim && follow && !S.loadingMore && S.msgs.length > MSG_LIMIT) {
    S.msgs = S.msgs.slice(-MSG_KEEP);
    S.hasMore = true;
  }
  const gap = empty ? 0 : endGap(box);
  const fromBottom = empty ? 0 : box.scrollHeight - box.scrollTop;
  // Mitten im Verlauf: Die oberste sichtbare Zeile bleibt, wo sie ist – egal, ob oben Älteres dazukommt, unten Neues
  // oder eine Blase dazwischen höher wird (vorher hielt nur der Abstand zum Ende, Neues unten schob den Verlauf).
  const anchor = toBottom || follow || restore ? null : scrollAnchor(box);
  const hadRows = !!box.querySelector(':scope > .msg');
  // Ein laufendes Video wird dabei nur umgehängt (videoBox) – den Fokus nimmt es mit (Leertaste).
  const focused = document.activeElement;
  // Bewegung wie in der App (rowmotion.js): vor dem Umbau die Lage der sichtbaren Zeilen – danach gleiten verschobene an
  // ihren Platz, weggefallene verschwinden sichtbar. Nur bei neuen Ständen vom Handy bzw. eigenem Senden (animate).
  const motion = animate && hadRows && MeshRowMotion.enabled();
  const before = motion ? MeshRowMotion.measure(box) : new Map();
  const items = messageItems();
  // Eigene Nachricht, die gleich nach dem Senden schon dastand: Die echte vom Handy (gleicher Text, etwa gleiche Zeit)
  // übernimmt ihre Zeile.
  const keys = new Set(items.map((it) => it.key));
  const pending = new Map();
  for (const [key, el] of MR.rows) if (key.startsWith('pending-') && !keys.has(key)) pending.set(el._text, el);
  const takesOver = (it) => it.out && pending.has(it.text) && Math.abs((it.time || 0) - (pending.get(it.text)._time || 0)) < 5 * 60000;
  const out = [];
  const fresh = new Set();
  let lastKept = -1;
  for (const it of items) {
    let el = MR.rows.get(it.key);
    if (!el && takesOver(it)) {
      el = pending.get(it.text);
      pending.delete(it.text);
      MR.rows.delete(el._key);
      el._key = it.key;
      el._sig = null;
      MR.rows.set(it.key, el);
    }
    if (!el) {
      // Bilder in der Zeile laden, sobald sie in der Liste (fast) zu sehen ist (mediaload.js).
      el = MeshMediaLoad.withRoot(box, it.build);
      el._key = it.key;
      MR.rows.set(it.key, el);
      fresh.add(el);
    } else if (el._sig !== it.sig) {
      if (motion && it.msg?.deleted && el._deleted === false && before.has(el)) {
        // „Für alle gelöscht“, solange die Blase zu sehen ist: erst ausblenden, dann der Hinweis (deletedSwap).
        deletedSwap(el, it, box);
      } else {
        el._swap?.cancel();
        if (it.base && el._base === it.base) patchStatus(el, it.msg);
        else morph(el, MeshMediaLoad.withRoot(box, it.build));
      }
    }
    if (it.msg) el._deleted = !!it.msg.deleted;
    el._sig = it.sig;
    el._base = it.base;
    el._text = it.text;
    el._time = it.time;
    // Die Tipp-Anzeige steht immer unten – was darüber neu dazukommt, ist trotzdem „unten angekommen“.
    if (!fresh.has(el) && el.parentNode === box && it.key !== 'typing') lastKept = out.length;
    out.push(el);
  }
  const keep = new Set(out);
  for (const [key, el] of MR.rows) {
    if (keep.has(el)) continue;
    MR.rows.delete(key);
    stickToBottom.unobserve(el);
  }
  // Sichtbare, die wegfallen („für mich gelöscht“, abgelaufen …), bleiben kurz als Geist stehen und verschwinden sichtbar.
  const { list: placed, fresh: dying } = MeshRowMotion.ghosts(box, out, keep, before);
  placeChildren(box, placed);
  for (const el of dying) MeshRowMotion.vanish(el);
  // Jede Zeile in der Liste beobachten (stickToBottom): Wächst sie nachträglich, bleibt das Ende im Bild.
  for (const el of out) {
    if (el._watch === stickToBottom.gen) continue;
    el._watch = stickToBottom.gen;
    stickToBottom.observe(el);
  }
  if (focused !== document.activeElement && focused?.isConnected && box.contains(focused)) focused.focus({ preventScroll: true });
  refreshRowActions();
  sweepVideos();
  sweepVideoNotes();
  // Neu unten angekommen (eigene oder fremde).
  const arrived = out.slice(lastKept + 1).filter((el) => fresh.has(el));
  const end = !(restore && !restore.bottom) && (toBottom || follow || restore?.bottom || (arrived.length > 0 && gap < 120));
  if (end) box.scrollTop = box.scrollHeight;
  else if (restore) restoreAnchor(box, restore);
  else if (anchor?.key && MR.rows.get(anchor.key)?.parentNode === box) restoreAnchor(box, anchor);
  else box.scrollTop = box.scrollHeight - fromBottom;
  // Verschobene Zeilen gleiten von ihrem alten Platz an den neuen (neue Blase unten, Zeit darüber weg, Lücke geschlossen).
  if (motion) MeshRowMotion.glide(box, before);
  // Am Ende folgt der Verlauf ihm, auch wenn darunter noch etwas wächst (Bilder, Karten, Schrift); sonst nur ganz unten.
  S.atBottom = end || endGap(box) < 2;
  box._top = box.scrollTop;
  // Weiter oben gelesen, während unten Neues ankam: Zahl am Knopf „Nach unten“ (wie in der App); unten ist sie weg.
  const below = end ? 0 : arrived.filter((el) => el.classList.contains('msg') && el.classList.contains('in')).length;
  if (below && hadRows) S.newBelow = (S.newBelow || 0) + below;
  if (S.atBottom) S.newBelow = 0;
  updateToBottomBadge();
  // Neu unten angekommen, solange man unten ist: gleitet kurz herein. Ein ganzer Schwung (nach dem Verbinden) kommt
  // ohne – das wäre nur Unruhe.
  if (animate && hadRows && S.atBottom && arrived.length <= 6) {
    // Kurz nach dem Gleiten der übrigen – sonst läge die neue Blase anfangs über der Zeit darüber.
    arrived.forEach((el, i) => MeshMotion.enter(el, [{ opacity: 0, transform: 'translateY(10px)' }, { opacity: 1, transform: 'none' }], MeshMotion.DUR.base, 70 + i * 40));
  }
}

/**
 * „Für alle gelöscht“ an einer sichtbaren Blase (wie in der App): erst verblasst und schrumpft die bisherige, dann kommt
 * „Diese Nachricht wurde gelöscht“, die Nachbarn gleiten an die neue Höhe. Kommt inzwischen ein neuerer Stand, gilt der.
 */
function deletedSwap(el, it, box) {
  const sig = it.sig;
  el._swap?.cancel();
  MeshRowMotion.swapOut(el, (ok) => {
    if (!ok || el._sig !== sig || !el.isConnected) return;
    el._swap = null;
    const tops = MeshRowMotion.measure(box);
    morph(el, MeshMediaLoad.withRoot(box, it.build));
    MeshRowMotion.swapIn(el);
    MeshRowMotion.glide(box, tops);
  });
}

/**
 * Neue Seite vom Handy (die neuesten n) in die geladene Liste einsortieren. Eben geschriebene Nachrichten, die das Handy
 * noch nicht kennt, bleiben unten stehen (MeshDelivery.stillPending) – sonst verschwänden sie kurz.
 */
function mergeLatest(list) {
  // Ereignis ohne Liste (kaputt): Der Verlauf bleibt, wie er ist.
  if (!Array.isArray(list)) return true;
  const r = MeshPartial.latest(S.msgs, list, MeshDelivery.stillPending);
  S.msgs = r.msgs;
  // Das Geladene schloss nicht an die Seite an (partial.js): Es gilt nur sie – Älteres kommt lückenlos mit „Ältere laden“.
  if (!r.joined) S.hasMore = list.length >= PAGE;
  return r.joined;
}

/** So viele Chats merkt sich der Wechsel (zuletzt geöffnete); je Chat höchstens so viele Nachrichten. */
const MSG_CACHE_CHATS = 30;
const MSG_CACHE_MESSAGES = 200;

/**
 * Stand des offenen Chats merken, bevor er verlassen wird: Nachrichten und Leisten. Die Stelle im Verlauf nicht – wer
 * wieder hineinwechselt, steht bei der neuesten Nachricht.
 */
function rememberChat() {
  const id = S.open;
  if (!id) return;
  S.msgCache.delete(id);
  let msgs = S.msgs.filter((m) => !m.id.startsWith('pending-'));
  if (!msgs.length) return;
  let hasMore = S.hasMore;
  if (msgs.length > MSG_CACHE_MESSAGES) {
    msgs = msgs.slice(-MSG_CACHE_MESSAGES);
    hasMore = true;
  }
  S.msgCache.set(id, { msgs, hasMore, pins: S.pins, canPin: S.canPin, scheduled: S.scheduled });
  while (S.msgCache.size > MSG_CACHE_CHATS) S.msgCache.delete(S.msgCache.keys().next().value);
}

/** Ist das Fenster bzw. der Tab verborgen (im Infobereich, minimiert, anderer Tab)? */
function pageHidden() {
  return document.visibilityState === 'hidden';
}

/**
 * Im Hintergrund (Fenster im Infobereich bzw. minimiert, Tab dahinter) pflegt die Oberfläche nur den Zustand und die
 * Benachrichtigungen; Neuzeichnen wartet bis zum Sichtbarwerden (onPageShown) – je Art nur das letzte. Vorher baute jede
 * Chatliste vom Handy (bis zu fünf je Sekunde) die Leiste neu und maß alle Zeilen für die Animation.
 */
const DEFERRED = new Map();
function whenShown(key, fn) {
  if (!pageHidden()) {
    DEFERRED.delete(key);
    fn();
    return;
  }
  DEFERRED.set(key, fn);
}

/**
 * Eine Minute (BG.closeMs) verborgen, dann schließt der Computer den offenen Chat am Handy („close“): Sonst schickte es zu jeder Quittung,
 * Reaktion und jedem Dateifortschritt dessen Nachrichten. Beim Sichtbarwerden öffnet reopenChat ihn wieder (nie als gelesen).
 */
const BG = { timer: null, closeMs: 60000 };

function onPageHidden() {
  clearTimeout(BG.timer);
  BG.timer = setTimeout(() => {
    if (!pageHidden() || !S.open || !S.app?.connected || S.reopen === S.open) return;
    api.rpc('close').catch(() => {});
    S.reopen = S.open;
  }, BG.closeMs);
}

/** Liest man hier gerade mit – Fenster sichtbar und vorn? Nur dann gilt ein geöffneter Chat am Handy als gelesen. */
function readingNow() {
  return S.focused && !pageHidden();
}

/**
 * Den offenen Chat am Handy wieder öffnen (neue Verbindung, zurück aus dem Hintergrund) – ohne ihn als gelesen zu
 * markieren. Ist das Fenster verborgen, erst beim nächsten Sichtbarwerden (onPageShown): Sonst setzte das Handy blaue
 * Haken und nähme die Benachrichtigung weg, obwohl niemand hinsieht.
 */
function reopenChat() {
  if (!S.open || !S.app?.connected) return;
  if (pageHidden()) {
    S.reopen = S.open;
    return;
  }
  openChat(S.open, { reopen: true });
}

/**
 * Selbstheilung des offenen Verlaufs (timelinesync.js): Kennt die Chatliste eine neuere letzte Nachricht als der Verlauf und
 * bringt kein „messages“ sie binnen MeshTimelineSync.GRACE_MS, beobachtet das Handy den Chat offenbar nicht mehr – dann ihn
 * dort neu öffnen (wie nach dem Verbinden, nie als gelesen, solange niemand hinsieht). Höchstens einmal je letzte Nachricht:
 * Fehlt sie danach immer noch, steht sie hier nicht (kein Grund, das Handy weiter zu fragen).
 */
const TS = { timer: null, done: null, openAt: 0 };

function timelineBehind() {
  // Erstes Laden, Thread davor, im Hintergrund am Handy geschlossen (reopenChat): Da fehlt nichts.
  if (!S.open || S.thread || !S.app?.connected || S.loading === S.open || S.reopen === S.open) return null;
  return MeshTimelineSync.behind(currentChat(), S.msgs);
}

function watchTimelineSync() {
  if (TS.timer || !timelineBehind()) return;
  const fire = () => {
    TS.timer = null;
    const lastId = timelineBehind();
    if (!lastId) return;
    // Eben erst (neu) geöffnet: Dessen Antwort bringt den Stand – danach noch einmal nachsehen.
    const wait = TS.openAt + MeshTimelineSync.GRACE_MS - Date.now();
    if (wait > 0) {
      TS.timer = setTimeout(fire, wait);
      return;
    }
    const key = `${S.open}\n${lastId}`;
    if (TS.done === key) return;
    TS.done = key;
    console.warn('Verlauf hinkt der Chatliste hinterher – Chat am Handy neu geöffnet');
    openChat(S.open, { reopen: true });
  };
  TS.timer = setTimeout(fire, MeshTimelineSync.GRACE_MS);
}

/**
 * Chat öffnen. Schon einmal offen gewesen: steht sofort da, bei der neuesten Nachricht, und wird mit der Antwort des
 * Handys nur noch auf den neuen Stand gebracht. Zum ersten Mal: Platzhalter, bis der Verlauf da ist.
 * reopen: derselbe Chat noch einmal vom Handy (reopenChat) – nicht vom Nutzer geöffnet, seine Benachrichtigung bleibt.
 */
async function openChat(id, { reopen = false } = {}) {
  if (!id) return;
  const started = performance.now();
  TS.openAt = Date.now();
  if (S.reopen === id) S.reopen = null;
  if (!reopen) {
    closeFloating();
    // Hier geöffnet: Die Benachrichtigung des Chats ist erledigt (das Handy meldet ihn gleich als gelesen).
    S.notifier.opened(id);
    api.closeNotifications?.(id);
  }
  if (S.open !== id) {
    closeChatSendView();
    const input = document.getElementById('input');
    if (S.open && input && !S.editing) saveDraftOf(draftKey(), input);
    stopTyping();
    stopRecording(true);
    // Ein offener Thread (threadview.js) geht zu; gemerkt wird die Haupt-Timeline.
    leaveThread();
    rememberChat();
    S.threadList = null;
    const cached = S.msgCache.get(id);
    S.open = id;
    S.msgs = cached?.msgs || [];
    S.hasMore = cached?.hasMore || false;
    S.loading = cached ? null : id;
    S.restoreScroll = null;
    S.replyTo = null;
    S.editing = null;
    S.chatSearch = { query: '', hits: [] };
    S.pins = cached?.pins || [];
    S.pinIndex = 0;
    S.canPin = cached?.canPin || false;
    S.scheduled = cached?.scheduled || [];
    renderChatList();
    renderConversation();
    syncNetWatch();
  }
  if (!S.app.connected) {
    if (S.loading === id) {
      S.loading = null;
      if (!S.thread) renderMessages(true);
    }
    return;
  }
  // Liste der Threads (Stufe 36): für den Zähler im Menü und was in der Haupt-Timeline ungelesen ist.
  if (threadsSupported()) scheduleThreadList(0);
  try {
    // Nicht vorn (neu verbunden, aus einer Benachrichtigung, Fenster dahinter): read: false – das Handy öffnet den Chat,
    // ohne ihn als gelesen zu markieren; das meldet markRead, sobald das Fenster vorn ist. Ohne neue Stufe: Ältere Handys
    // überlesen read und markieren wie bisher – deshalb öffnet reopenChat im Hintergrund gar nicht erst.
    const r = await api.rpc('open', { chat: id, limit: PAGE, ...(readingNow() ? {} : { read: false }) });
    if (S.open !== id) return;
    const first = S.loading === id;
    // Steht schon ein Verlauf da (gemerkt, erneut geöffnet) und ist die Antwort nur die neueste Seite: einsortieren –
    // Älteres und die Stelle bleiben. Sonst (erstes Mal, ganzer kurzer Chat) gilt die Antwort. Ist ein Thread offen, gilt
    // sie der Haupt-Timeline dahinter.
    const shown = withMain(() => {
      const had = S.msgs.length > 0;
      if (had && r.messages.length >= PAGE) {
        // Schließt der gemerkte Verlauf nicht an (zu viel Neues inzwischen), gilt nur die Antwort – wie beim ersten Öffnen.
        const joined = mergeLatest(r.messages);
        S.hasMore = true;
        return joined;
      }
      S.msgs = [...r.messages, ...MeshDelivery.stillPending(S.msgs, r.messages)];
      S.hasMore = r.messages.length >= PAGE;
      return had;
    });
    S.loading = null;
    applyChatExtras(r);
    if (S.thread) {
      // Neu verbunden: Das Handy kennt den offenen Thread nicht mehr – noch einmal anfragen.
      if (reopen) loadThread();
      return;
    }
    renderMessages(!shown);
    // Chat (wieder) betreten: eine hier nicht gespeicherte Bearbeitung wieder aufnehmen (actions.js) – beim bloßen
    // Neuverbinden nur, wenn das Feld leer ist.
    resumeFailedEdit({ enter: !reopen });
    // Stand schon der Platzhalter da (Antwort brauchte länger), blendet der Verlauf statt seiner ein; sonst trägt das
    // Einblenden beim Wechsel.
    if (first && performance.now() - started > 300) MeshMotion.enter(document.getElementById('messages'), [{ opacity: 0 }, { opacity: 1 }], MeshMotion.DUR.base);
  } catch (e) {
    if (S.loading === id) {
      S.loading = null;
      if (!S.thread) renderMessages(true);
    }
    toast(errorText(e));
  }
}

/** Sendeansicht des offenen Chats schließen – sie gilt nur ihm: Über einem anderen Chat stünde sonst, was nicht dorthin geht. */
function closeChatSendView() {
  document.querySelector('.send-dialog:not(.sd-status):not(.leaving)')?.closeView?.();
}

function closeChat() {
  if (!S.open) return;
  closeChatSendView();
  const input = document.getElementById('input');
  if (input && !S.editing) saveDraftOf(draftKey(), input);
  stopTyping();
  stopRecording(true);
  leaveThread();
  rememberChat();
  S.threadList = null;
  S.editing = null;
  S.panel = null;
  S.open = null;
  S.reopen = null;
  S.msgs = [];
  S.loading = null;
  if (S.app.connected) api.rpc('close').catch(() => {});
  renderChatList();
  renderConversation();
  syncNetWatch();
}

/**
 * Online-Status in Netz-Chats (Stufe 13): Ist das Fenster sichtbar und vorn, ein Netz-Chat offen und tut man darin gerade
 * etwas (Klick, Taste, Scrollen, Maus – zuletzt vor höchstens NW_IDLE_MS), schaut der Computer hin – das Handy meldet es der
 * Bridge (alle 30 s wiederholt). Solange ist man im Netz „online“, sonst nicht: nicht aus dem Infobereich, nicht hinter
 * anderen Fenstern und nicht, wenn das Fenster bloß vorn liegen blieb.
 */
const NW = { chat: null, timer: null, idle: null, input: 0 };
const NW_IDLE_MS = 30 * 1000;

function netWatchActive() {
  return readingNow() && Date.now() - NW.input < NW_IDLE_MS;
}

/** Abmelden, sobald seit NW_IDLE_MS keine Eingabe kam – der Zeitgeber rückt nach, statt bei jeder Mausbewegung neu zu starten. */
function armNetIdle() {
  if (NW.idle) return;
  const check = () => {
    const left = NW.input + NW_IDLE_MS - Date.now();
    if (left > 0) {
      NW.idle = setTimeout(check, left + 50);
    } else {
      NW.idle = null;
      syncNetWatch();
    }
  };
  check();
}

/** Eingabe im Fenster: Aus „vorn, aber unbenutzt“ wird gleich „schaut hin“. */
function noteInput(e) {
  // Die Maus bloß über dem Fenster, das nicht vorn ist, zählt nicht. Der Klick, der es nach vorn holt, schon (er kann vor der
  // Fokus-Meldung ankommen).
  if (e.type === 'pointermove' && !readingNow()) return;
  const was = netWatchActive();
  NW.input = Date.now();
  if (!was && netWatchActive()) syncNetWatch();
}

function syncNetWatch() {
  const chat = currentChat();
  const able = S.app?.connected && (S.app?.phoneApi ?? 0) >= MeshPhoneCompat.FEATURE_LEVEL.netPresence;
  const want = able && netWatchActive() && chat?.network && chat.netKind !== 'status' && chat.netKind !== 'space' ? chat.id : null;
  if (want === NW.chat) return;
  const prev = NW.chat;
  NW.chat = want;
  clearInterval(NW.timer);
  clearTimeout(NW.idle);
  NW.timer = null;
  NW.idle = null;
  if (!able) return; // Verbindung weg: Das Handy vergisst es selbst.
  const send = (id, watching) => api.rpc('netWatch', { chat: id, watching }).catch(() => {});
  if (prev && !want) send(prev, false);
  if (want) {
    send(want, true);
    NW.timer = setInterval(() => NW.chat && send(NW.chat, true), 30000);
    armNetIdle();
  }
}

async function loadMore() {
  // Im Thread: ältere Antworten („threadMore“, threadview.js).
  if (S.thread) return loadMoreThread();
  if (S.loadingMore || !S.hasMore || !S.open || !S.msgs.length || !S.app.connected) return;
  S.loadingMore = true;
  // Ladekreis oben (gleiche Höhe wie ohne – nichts verschiebt sich).
  renderMessages();
  const chat = S.open;
  try {
    // + 1: Das Handy liefert, was vor dem Zeitpunkt liegt – eine zweite Nachricht aus derselben Millisekunde fiele sonst aus.
    const r = await api.rpc('more', { chat, before: S.msgs[0].time + 1, limit: PAGE });
    // Inzwischen ein Thread offen: S.msgs sind dessen Antworten.
    if (S.open !== chat || S.thread) return;
    const ids = new Set(S.msgs.map((m) => m.id));
    S.msgs = [...r.messages.filter((m) => !ids.has(m.id)), ...S.msgs];
    S.hasMore = r.messages.length >= PAGE;
  } catch (e) {
    toast(errorText(e));
  } finally {
    S.loadingMore = false;
    renderMessages();
  }
}

/** Zuletzt ohne Ungelesenes als gelesen gemeldet (Chat, Zeit) – siehe [markRead]. */
let lastSeen = { chat: null, at: 0 };

/**
 * Offenen Chat als gelesen melden, solange das Fenster vorn ist. Mit [seen] auch ohne Ungelesenes (neue Reaktion im offenen
 * Chat, Fenster wieder vorn), dann höchstens alle 5 s: So verschwindet auf dem Handy auch die Benachrichtigung über eine
 * Reaktion auf eine eigene Nachricht.
 */
function markRead(seen = false) {
  const chat = currentChat();
  if (!chat || !S.app.connected || !S.focused) return;
  // Im Thread nur ihn (threadview.js).
  if (S.thread) return markThreadRead(seen);
  // Stufe 36: chat.unread zählt die Thread-Antworten mit – den Chat ansehen meldet nur die Haupt-Timeline gelesen. Was davon
  // in Threads ungelesen ist, sagt die Liste der Threads; fehlt sie oder ist sie älter als der Zähler, erst neu holen
  // (refreshThreadList ruft dann wieder). Ungelesenes in Threads: kein „gesehen“ ohne Neues in der Haupt-Timeline – ein
  // Handy ohne main markierte sonst die Threads mit.
  let unread = chat.unread;
  if (threadsSupported() && !chat.broadcast) {
    const list = S.threadList?.chat === chat.id ? S.threadList : null;
    if (!list?.threads || list.unread !== (Number(chat.unread) || 0)) {
      scheduleThreadList(0);
      return;
    }
    unread = MeshThreads.mainUnread(chat.unread, list.threads);
    if (unread === 0 && MeshThreads.unread(list.threads) > 0) return;
  }
  if (unread === 0) {
    const now = Date.now();
    if (!seen || (lastSeen.chat === chat.id && now - lastSeen.at < 5000)) return;
    lastSeen = { chat: chat.id, at: now };
  }
  // main: nur die Haupt-Timeline (ein Handy, das das nicht kennt, markiert den ganzen Chat – wie „read“ ohne root).
  api.rpc('read', { chat: chat.id, ...(threadsSupported() && !chat.broadcast ? { main: true } : {}) }).catch(() => {});
}

// ------------------------------------------------------------------ Eingabe

function composer() {
  return h('div', { class: 'composer', id: 'composer' });
}

/** Entwurf des Chats (bzw. eines Threads darin, draftKey) samt seinen Erwähnungen merken. */
function saveDraftOf(chat, input) {
  S.drafts.set(chat, input.value);
  const mentions = fieldMentions(input);
  if (mentions.length) S.draftMentions.set(chat, mentions);
  else S.draftMentions.delete(chat);
}

/** In welchem Chat man jemanden erwähnen kann: Gruppen und Netz-Gruppen, in denen man schreibt, Handy ab Stufe 21. */
function mentionChatOf(chat) {
  return chat && chat.group && !chat.broadcast && chat.active !== false && chat.netKind !== 'channel' && canUse('mentions') ? chat.id : null;
}

/** Erwähnungen einer Nachricht zum Bearbeiten (die Bereiche des Handys, ohne Anzeige-Felder). */
function editMentionsOf(m) {
  return (m?.mentions || []).map((x) => ({ id: x.id, start: x.start, length: x.length }));
}

/** Antwort- bzw. Bearbeiten-Leiste über dem Eingabefeld (oder null). */
function composerTop() {
  if (S.editing) {
    return h(
      'div',
      { class: 'reply-bar edit' },
      h('div', { class: 'quote' }, h('div', { class: 'q-main' }, h('div', { class: 'q-name' }, icon('edit'), t('editing')), h('div', { class: 'q-text' }, previewNodes(S.editing.text, KIND.TEXT)))),
      h('button', { class: 'icon-btn', title: t('cancel_edit'), onclick: () => { S.editing = null; renderComposer(); resumeFailedEdit(); } }, icon('close')),
    );
  }
  if (S.replyTo) {
    // Wie das Zitat in der Blase (Stil von Element X): Vorschaubild links, Symbol statt Emoji, ✕ rechts in derselben Fläche.
    const thumb = quoteThumb(S.replyTo);
    const info = quoteInfo(S.replyTo, !!thumb);
    return h(
      'div',
      { class: 'reply-bar' },
      quoteEl({ sender: S.replyTo.outgoing ? t('you') : S.replyTo.sender, kind: S.replyTo.kind, ...info }, thumb),
      h('button', { class: 'icon-btn', title: t('cancel_reply'), onclick: () => { S.replyTo = null; renderComposer(); } }, icon('close')),
    );
  }
  return null;
}

const BAR_IN = [{ opacity: 0, transform: 'translateY(8px)' }, { opacity: 1, transform: 'none' }];

/**
 * Leiste über dem Feld auf den neuen Stand bringen: Eine neue gleitet herein, eine weggefallene blendet aus (motion.js),
 * eine unveränderte bleibt stehen. old: die bisherige (falls da), keepOld: sie gilt weiter.
 */
function placeComposerTop(box, old, keepOld) {
  // Die Leiste steht wie in der App oben im Feld (.compose-field); ohne Feld (Aufnahme) bleibt nichts zu tun.
  if (!box) return;
  if (keepOld && old) {
    if (old.parentNode !== box || box.firstChild !== old) box.prepend(old);
    return;
  }
  const bar = composerTop();
  if (bar) {
    if (old?.parentNode === box) old.replaceWith(bar);
    else box.prepend(bar);
    MeshMotion.enter(bar, BAR_IN);
  } else if (old) {
    if (!old.isConnected) box.prepend(old);
    MeshMotion.leave(old);
  }
}

function renderComposer() {
  const box = document.getElementById('composer');
  if (!box) return;
  const connected = S.app.connected;
  const recording = !!S.recording && S.recording.chat === S.open;
  // Netz-Chats: Medien und Sprachnachrichten erst mit Stufe 11 auf dem Handy (vorher nur Text über die Bridge) – und nur,
  // soweit das Netz sie annimmt (netcaps.js; etwa Snapchat: nur Text, dann weder Büroklammer noch Mikrofon).
  const chat = currentChat();
  // Stufe 42: Kontakt im Netz blockiert – statt der Eingabe der Hinweis (netblock.js); ein angefangener Entwurf bleibt.
  if (chat && !recording && MeshNetBlock.options(chat).notice) {
    const old = document.getElementById('input');
    if (old && !S.editing) saveDraftOf(draftKey(), old);
    box._row = null;
    box._top = null;
    hideEmojiSuggest();
    box.replaceChildren(netBlockedBar(chat));
    return;
  }
  // Stufe 46: In Gruppen, in denen nur Admins senden (auch jede Ankündigungsgruppe), für alle anderen der Hinweis; seit Stufe 49
  // in Netz-Chats ohne Schreibrecht wie in der App – wer schreiben darf bzw. die Stufen (communities.js writeNotice).
  // Seit Stufe 52: im Thread einer Ankündigungsgruppe mit threadReplies die Eingabe (Kommentare, Bridge-Link 1.28).
  const notice = chat && !recording ? MeshCommunities.writeNotice(chat, { inThread: !!threadRootNow() }) : null;
  if (notice) {
    const old = document.getElementById('input');
    if (old && !S.editing) saveDraftOf(draftKey(), old);
    box._row = null;
    box._top = null;
    hideEmojiSuggest();
    box.replaceChildren(communityLockedBar(notice));
    return;
  }
  const mediaFeature = chat?.network ? 'netMedia' : 'media';
  const voiceFeature = chat?.network ? 'netMedia' : 'voice';
  // Was die Eingabezeile bestimmt. Bleibt es gleich (neuer Stand vom Handy, Antworten, Abbrechen …), bleibt das Feld
  // stehen – mit Fokus, Cursor, Rückgängig und angefangener Eingabe (IME); nur die Leiste darüber wechselt.
  const rowSig = JSON.stringify([S.open, threadRootNow(), connected, recording, S.editing?.id ?? null, canUse(mediaFeature), lockTitle(mediaFeature, ''), canUse(voiceFeature), lockTitle(voiceFeature, ''), MeshNetCaps.signature(chat)]);
  const topSig = recording ? null : JSON.stringify(S.editing ? ['edit', S.editing.id, S.editing.text] : S.replyTo ? ['reply', S.replyTo.id, S.replyTo.outgoing, S.replyTo.sender, replyText(S.replyTo), S.replyTo.kind] : null);
  const oldTop = box.querySelector('.compose-field > .reply-bar:not(.leaving)');
  if (box._row === rowSig && box.querySelector(recording ? '.compose-row.recording' : '#input')) {
    // Fokus im Eingabebereich (Senden geklickt, ✕ an der Leiste …): danach weiter im Feld – wie bisher nach dem Neuzeichnen.
    const active = document.activeElement;
    const refocus = active && active.id !== 'input' && active !== document.body && box.contains(active);
    if (box._top !== topSig) placeComposerTop(box.querySelector('.compose-field'), oldTop, false);
    box._top = topSig;
    composerChanged();
    const input = document.getElementById('input');
    // Inhalt kann sich geändert haben (nach dem Senden geleert, Entwurf, Bearbeiten beendet): Höhe neu anpassen.
    if (input) autosize(input);
    if (refocus && input && connected) input.focus({ preventScroll: true });
    return;
  }
  box._row = rowSig;
  // Vorschläge gehören zum bisherigen Feld; das neue zeigt sie, sobald es den Fokus hat.
  hideEmojiSuggest();
  if (recording) {
    box._top = null;
    box.replaceChildren(recordingBar());
    return;
  }
  const input = h('textarea', {
    id: 'input',
    rows: 1,
    placeholder: connected ? (S.thread ? t('thread_placeholder') : t('message_placeholder')) : t('composer_waiting'),
    disabled: !connected,
    oninput: (e) => {
      autosize(e.target);
      onInputChanged(e.target.value);
      composerChanged();
    },
    onpaste: (e) => onPaste(e),
    onselect: () => updateFormatBar(input),
    onkeyup: () => updateFormatBar(input),
    onmouseup: () => updateFormatBar(input),
    onblur: () => updateFormatBar(input),
    onkeydown: (e) => {
      const marker = formatShortcut(e);
      if (marker) {
        e.preventDefault();
        applyFormat(input, marker);
      } else if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
        e.preventDefault();
        if (S.editing) saveEdit(MeshEmoticons.finishField(input), fieldMentions(input));
        else send();
      } else if (e.key === 'ArrowUp' && !input.value && !S.editing) {
        // Wie bei WhatsApp: ↑ im leeren Feld bearbeitet die letzte eigene Nachricht.
        const last = [...S.msgs].reverse().find((x) => x.outgoing && x.canEdit);
        if (last) {
          e.preventDefault();
          startEdit(last);
        }
      }
    },
  });
  input.value = S.editing ? S.editing.text || '' : S.drafts.get(draftKey()) || '';
  // Erwähnungen (mentionsuggest.js): wandern beim Tippen mit; „@“ zeigt in Gruppen die Mitglieder – vor den „:“-Vorschlägen,
  // damit ihre Tasten zuerst dort ankommen.
  setFieldMentions(input, S.editing ? editMentionsOf(S.editing) : S.draftMentions.get(draftKey()));
  attachMentionSuggest(input, {
    box: () => input.closest('.compose-box') || input,
    chat: () => mentionChatOf(currentChat()),
    // Gruppe, in der es Vorschläge gäbe – nur das Handy ist zu alt (mentionsuggest.js zeigt dann einmal einen Hinweis).
    blocked: () => {
      const c = currentChat();
      return !!c && c.group && !c.broadcast && c.active !== false && c.netKind !== 'channel' && !canUse('mentions');
    },
  });
  // „:“-Vorschläge (emojipicker.js): ↑/↓, Enter/Tab und Esc gehen bei offener Liste dorthin – Enter sendet dann nicht.
  attachEmojiSuggest(input, { box: () => input.closest('.compose-box') || input });
  const emojiBtn = h('button', { class: 'icon-btn', title: t('emoji'), disabled: !connected }, icon('emoji'));
  emojiBtn.onclick = (e) => {
    e.stopPropagation();
    toggleEmojiPanel(input);
  };
  // Anhänge wie in der App (M3 Expressive): runder tonaler „+“-Knopf links neben dem Feld, nicht beim Bearbeiten.
  const attachTitle = lockTitle(mediaFeature, t('attach'));
  const attachBtn = MeshNetCaps.attach(chat) && !S.editing ? h('button', { class: 'compose-plus', title: attachTitle, 'aria-label': attachTitle, disabled: !connected || !canUse(mediaFeature) }, icon('add')) : null;
  if (attachBtn) {
    attachBtn.onclick = (e) => {
      e.stopPropagation();
      openAttachMenu(attachBtn);
    };
  }
  // Rechts wie in der App: leer das Mikrofon in einem abgerundeten Quadrat, mit Text (oder beim Bearbeiten) Senden im
  // Kreis – beide am selben Platz auf einer Fläche, die ihre Form wechselt; composerChanged() schaltet um.
  const voiceTitle = lockTitle(voiceFeature, t('record_voice'));
  const mic = h('button', { class: 'mic-btn', id: 'mic-btn', title: voiceTitle, 'aria-label': voiceTitle, disabled: !connected || !canUse(voiceFeature), onclick: () => startRecording() }, icon('mic'));
  const sendTitle = S.editing ? t('save') : t('send');
  const sendBtn = h(
    'button',
    { class: 'send', id: 'send-btn', title: sendTitle, 'aria-label': sendTitle, disabled: !connected, onclick: () => (S.editing ? saveEdit(MeshEmoticons.finishField(input), fieldMentions(input)) : send()) },
    icon(S.editing ? 'check' : 'send'),
  );
  // Rechtsklick auf Senden (wie langer Druck in der App): „Senden planen“ (extras.js).
  sendBtn.oncontextmenu = (e) => openSendMenu(sendBtn, e);
  const action = h('div', { class: 'compose-action', id: 'compose-action' }, mic, sendBtn);
  // Neu gezeichnet (nach dem Senden, Bearbeiten, Antworten …): vom bisherigen Knopf aus umschalten, damit
  // der Senden-Knopf auch dann sichtbar aus- bzw. einblendet.
  const wasReady = !!box.querySelector('.compose-action.ready');
  // Fokus war hier (getippt, mit Enter oder per Klick gesendet): im neuen Feld weiterschreiben, wie bei Element X.
  const active = document.activeElement;
  const keepFocus = active !== document.body && box.contains(active);
  const caret = active?.id === 'input' && active.value === input.value ? [active.selectionStart, active.selectionEnd] : [input.value.length, input.value.length];
  // Das Feld als hohe Pille; die Antwort- bzw. Bearbeiten-Leiste steht oben darin (placeComposerTop).
  const field = h('div', { class: 'compose-field' }, h('div', { class: 'compose-box' }, emojiBtn, input));
  const row = h('div', { class: 'compose-row' }, formatBar(input), attachBtn, field, action);
  box.replaceChildren(row);
  placeComposerTop(field, oldTop, box._top === topSig);
  box._top = topSig;
  if (wasReady) {
    action.classList.add('ready');
    void action.offsetWidth;
  }
  composerChanged();
  if (keepFocus && connected) {
    input.focus();
    input.setSelectionRange(...caret);
    updateEmojiSuggest(input);
  }
  requestAnimationFrame(() => autosize(input));
  watchInputWidth(input);
}

// ------------------------------------------------------------------ Formatieren wie bei WhatsApp

/** Tastenkürzel: Strg+B fett, Strg+I kursiv, Strg+Umschalt+X durchgestrichen, Strg+Umschalt+M Monospace (Mac: ⌘). */
const FORMATS = [
  { marker: '*', key: 'b', shift: false, label: 'B', title: 'format_bold' },
  { marker: '_', key: 'i', shift: false, label: 'I', title: 'format_italic' },
  { marker: '~', key: 'x', shift: true, label: 'S', title: 'format_strike' },
  { marker: '```', key: 'm', shift: true, label: '</>', title: 'format_mono' },
];
const shortcutLabel = (f) => `${/Mac/.test(navigator.platform) ? '⌘' : 'Ctrl+'}${f.shift ? 'Shift+' : ''}${f.key.toUpperCase()}`;

function formatShortcut(e) {
  if (!(e.ctrlKey || e.metaKey) || e.altKey || e.isComposing) return null;
  const key = (e.key || '').toLowerCase();
  return FORMATS.find((f) => f.key === key && f.shift === e.shiftKey)?.marker || null;
}

/**
 * Auswahl im Feld umschließen bzw. die Markierung entfernen (MeshTextFormat.toggle). Ersetzt wird nur der geänderte
 * Teil per insertText – so bleibt Strg+Z möglich, und das input-Ereignis merkt den Entwurf und schaltet den Knopf um.
 */
function applyFormat(input, marker) {
  const before = input.value;
  const r = MeshTextFormat.toggle(before, input.selectionStart, input.selectionEnd, marker);
  input.focus();
  if (r.text !== before) {
    let from = 0;
    while (from < before.length && from < r.text.length && before[from] === r.text[from]) from++;
    let endOld = before.length;
    let endNew = r.text.length;
    while (endOld > from && endNew > from && before[endOld - 1] === r.text[endNew - 1]) {
      endOld--;
      endNew--;
    }
    input.setSelectionRange(from, endOld);
    const done = document.execCommand('insertText', false, r.text.slice(from, endNew));
    if (!done || input.value !== r.text) {
      input.value = r.text;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }
  input.setSelectionRange(r.start, r.end);
  updateFormatBar(input);
}

/** Kleine Formatleiste über dem Feld, solange darin Text markiert ist. */
function formatBar(input) {
  const bar = h(
    'div',
    { class: 'format-bar', id: 'format-bar', hidden: true, role: 'toolbar', 'aria-label': t('format') },
    FORMATS.map((f) =>
      h(
        'button',
        {
          class: `fmt-btn fmt-${f.title}`,
          title: `${t(f.title)} (${shortcutLabel(f)})`,
          'aria-label': t(f.title),
          // Fokus und Auswahl im Feld behalten.
          onmousedown: (e) => e.preventDefault(),
          onclick: () => applyFormat(input, f.marker),
        },
        f.label,
      ),
    ),
  );
  return bar;
}

function updateFormatBar(input) {
  const bar = document.getElementById('format-bar');
  if (!bar) return;
  bar.hidden = !(document.activeElement === input && input.selectionStart !== input.selectionEnd && input.value.slice(input.selectionStart, input.selectionEnd).trim());
}

/**
 * Eingabefeld geändert – getippt oder von hier aus gesetzt (Emoji, Senden, Entwurf, Bearbeiten). Den Text
 * als Entwurf merken (so überlebt er jedes Neuzeichnen) und rechts umschalten: leer das Mikrofon, mit
 * Text der Senden-Knopf. Nur Leerzeichen und Zeilenumbrüche zählen als leer. Wer input.value selbst
 * setzt, ruft das hier auf – ein input-Ereignis gibt es dann nicht.
 */
function composerChanged() {
  const input = document.getElementById('input');
  const action = document.getElementById('compose-action');
  if (!input || !action) return;
  if (S.open && !S.editing) saveDraftOf(draftKey(), input);
  // Ein Netz ohne Sprachnachrichten (netcaps.js): immer der Senden-Knopf statt des Mikrofons.
  const ready = !!S.editing || !!input.value.trim() || !MeshNetCaps.allows(currentChat(), 'voice');
  action.classList.toggle('ready', ready);
  // Der ausgeblendete Knopf ist sofort weder klick- noch fokussierbar, auch während er noch ausblendet.
  document.getElementById('mic-btn').inert = ready;
  document.getElementById('send-btn').inert = !ready;
}

/** Farben der Anhang-Knöpfe wie in der App (AttachColors, wie bei WhatsApp). */
const ATTACH_COLORS = Object.freeze({ image: '#007BFC', doc: '#7F66FF', poll: '#FFB300', place: '#1DAA61' });

/**
 * „+“ neben dem Eingabefeld wie die Anhang-Leiste der App: runde farbige Knöpfe mit weißem Symbol, darunter die
 * Beschriftung; die Fläche fährt von unten links auf, unter dem Zeiger wird der Kreis zum abgerundeten Quadrat.
 */
function openAttachMenu(anchor) {
  if (toggledShut('.menu.attach-menu')) return;
  const chat = currentChat();
  const content = (name, label) => {
    const dot = h('span', { class: 'attach-dot' }, icon(name));
    dot.style.setProperty('--dot', ATTACH_COLORS[name] || 'var(--accent)');
    return [dot, h('span', { class: 'attach-label' }, label)];
  };
  const item = (name, label, fn) => h('button', { onclick: () => { closeFloating(); fn(); } }, ...content(name, label));
  const lockedItem = (name, label, feature, fn) =>
    h('button', { disabled: !canUse(feature), title: canUse(feature) ? null : lockTitle(feature, label), onclick: () => { closeFloating(); fn(); } }, ...content(name, label));
  const menu = h(
    'div',
    { class: 'menu attach-menu' },
    // Netz-Chats: nur, was das Netz laut Fähigkeiten annimmt (netcaps.js).
    MeshNetCaps.media(chat) ? item('image', t('photos_videos'), () => pickAndSend(false)) : null,
    MeshNetCaps.allows(chat, 'files') ? item('doc', t('document'), () => pickAndSend(true)) : null,
    // Umfragen nicht an Broadcast-Listen (abgestimmt würde in jedem Einzelchat für sich); in Netz-Chats ab Stufe 12, ohne Laufzeit.
    chat?.broadcast || !MeshNetCaps.allows(chat, 'poll') ? null : chat?.network ? lockedItem('poll', t('poll'), 'netPolls', () => pollDialog()) : item('poll', t('poll'), () => pollDialog()),
    // Bitte um den Live-Standort: nur in Einzelchats; mit älterer App auf dem Handy gesperrt (Stufe 7).
    // Nicht im Thread – die Bitte gehört in den Chat selbst.
    canRequestLiveLocation() && !currentChat()?.network && !S.thread ? lockedItem('place', t('locreq_request'), 'locationRequest', () => requestLiveLocation()) : null,
  );
  placeNear(menu, anchor, true);
  // Linksbündig am „+“ (die Fläche ist breiter als der Knopf) – sie geht nach rechts über das Gespräch auf, nicht über die
  // Chatliste; wächst von unten links.
  const a = anchor.getBoundingClientRect();
  const left = Math.max(8, Math.min(a.left - 6, window.innerWidth - menu.offsetWidth - 8));
  menu.style.left = `${left}px`;
  menu.style.transformOrigin = `${Math.round(Math.max(0, a.left + a.width / 2 - left))}px 100%`;
}

/** Tipp-Signal wie in der App: höchstens alle 3 s „tippt“, beim Leeren „fertig“. */
function onInputChanged(text) {
  if (!S.open || !S.app.connected || S.editing) return;
  const now = Date.now();
  if (text.trim() && now - S.lastTyping > 3000) {
    S.lastTyping = now;
    api.rpc('typing', { chat: S.open, typing: true }).catch(() => {});
  } else if (!text.trim() && S.lastTyping) {
    stopTyping();
  }
}

function stopTyping() {
  if (!S.lastTyping || !S.open) return;
  S.lastTyping = 0;
  if (S.app.connected) api.rpc('typing', { chat: S.open, typing: false }).catch(() => {});
}

function replyText(m) {
  const card = cardPreview(m);
  if (card) return card;
  if (isSticker(m)) return stickerPreview(m);
  if (m.kind === KIND.IMAGE) return `📷 ${m.text || t('photo')}`;
  if (m.kind === KIND.VOICE && m.voice?.radio) return `📻 ${t('radio_message')}`;
  if (m.kind === KIND.VOICE) return `🎤 ${t('voice_message', { duration: duration(m.voice?.ms) })}`;
  if (m.kind === KIND.LOCATION) return `📍 ${t('location')}`;
  if (m.kind === KIND.LOCATION_REQUEST && m.locationRequest) return m.outgoing ? t('locreq_preview_out') : t('locreq_preview_in');
  if (MeshVideoNoteState.isVideoNote(m)) return `📹 ${t('video_note')}`;
  if (m.kind === KIND.FILE && isVideoFile(m)) return `🎥 ${m.text || t('video')}`;
  if (m.kind === KIND.FILE && isAudioFile(m)) return m.text ? `🎵 ${m.text}` : musicPreview(m);
  if (m.kind === KIND.FILE) return `📎 ${m.file?.name || t('file')}`;
  return m.text || '';
}

function autosize(el) {
  el.style.height = 'auto';
  el.style.height = `${Math.min(140, el.scrollHeight)}px`;
}

/** Eingabefeld: Ändert sich seine Breite (Fenster, Leiste rechts), bricht der Text anders um – Höhe neu anpassen. */
const inputWidth = new ResizeObserver((entries) => {
  for (const { target, contentRect } of entries) {
    const width = Math.round(contentRect.width);
    if (!width || width === inputWidth.last) continue;
    inputWidth.last = width;
    autosize(target);
  }
});

function watchInputWidth(input) {
  inputWidth.disconnect();
  inputWidth.last = 0;
  inputWidth.observe(input);
}

async function send() {
  const input = document.getElementById('input');
  if (!input || !S.open) return;
  // Getippte Emoticons, die noch dastehen (etwa am Ende), werden vorher zu Emojis (emoticons.js).
  const raw = MeshEmoticons.finishField(input);
  // Erwähnungen rücken mit, wenn außen Leerraum wegfällt (wie auf dem Handy).
  const { text, mentions } = MeshMentions.trimmed(raw, fieldMentions(input), raw.length);
  if (!text) return;
  const chat = S.open;
  const replyTo = S.replyTo?.id || null;
  // Im Thread (Stufe 36): thread = Wurzel; den Rückfall für Geräte ohne Threads setzt das Handy selbst.
  const thread = threadRootNow();
  const draft = draftKey();
  input.value = '';
  setFieldMentions(input, []);
  autosize(input);
  S.drafts.delete(draft);
  S.draftMentions.delete(draft);
  S.replyTo = null;
  stopTyping();
  closeFloating();
  // Sofort anzeigen; die echte Nachricht kommt gleich mit dem nächsten Ereignis vom Handy.
  S.msgs = [...S.msgs, { id: `pending-${Date.now()}`, outgoing: true, sender: t('you'), senderKey: '', kind: KIND.TEXT, text, time: Date.now(), status: STATUS.PENDING, reactions: [], ...(thread ? { thread } : {}) }];
  renderComposer();
  renderMessages(true, { animate: true });
  // Das Feld ist leer: Eine Bearbeitung, die vorhin nicht gespeichert wurde, kommt jetzt zurück (actions.js).
  resumeFailedEdit();
  try {
    // Stufe 21: mit Erwähnungen; ältere Handys überlesen sie und senden nur den Text.
    await api.rpc('send', { chat, text, replyTo, ...threadParams(thread), ...(mentions.length ? { mentions } : {}) });
  } catch (e) {
    toast(t('send_failed', { error: errorText(e) }));
    const here = S.open === chat && threadRootNow() === thread;
    const drop = () => {
      S.msgs = S.msgs.filter((m) => !(m.id.startsWith('pending-') && m.text === text));
    };
    // Die wartende Blase weg – nur in ihrem Chat (inzwischen ein Thread davor: in der Haupt-Timeline dahinter), nicht eine
    // gleichlautende im Chat, der jetzt offen ist.
    if (here) drop();
    else if (S.open === chat && !thread && S.thread) withMain(drop);
    // Der Text kommt zurück – vor das, was inzwischen im Feld steht (mentions.js restored), statt es zu ersetzen. Ist das Feld
    // gerade nicht das dieses Chats (anderer Chat offen, Aufnahme, eine Nachricht wird bearbeitet), in seinen Entwurf.
    const box = here && !S.editing ? document.getElementById('input') : null;
    if (box) {
      const r = MeshMentions.restored(text, mentions, box.value, fieldMentions(box));
      box.value = r.text;
      setFieldMentions(box, r.mentions);
      autosize(box);
      composerChanged();
    } else {
      const r = MeshMentions.restored(text, mentions, S.drafts.get(draft) || '', S.draftMentions.get(draft) || []);
      S.drafts.set(draft, r.text);
      if (r.mentions.length) S.draftMentions.set(draft, r.mentions);
      else S.draftMentions.delete(draft);
    }
    if (here) renderMessages();
  }
}

// ------------------------------------------------------------------ Daten vom Handy

function onChats(all, lockedHint) {
  // Stufe 45: Die Communitys selbst gehören nicht in die Chatliste (communities.js) – ihre Gruppen schon.
  const { chats, spaces } = MeshCommunities.split(all);
  S.spaces = spaces;
  // Stufe 34: Hinweis auf gesperrte Chats (fehlt er, bleibt der bisherige – ältere Handys schicken ihn nie).
  if (typeof lockedHint === 'boolean') S.lockedHint = lockedHint;
  // Nicht melden, was das Fenster gerade zeigt, während es vorn ist.
  const visible = S.focused ? S.open : null;
  const r = S.notifier.update(chats, { visible });
  r.close.forEach((id) => api.closeNotifications?.(id));
  // Einstellungen → Benachrichtigungen (nav.js): ganz aus bzw. ohne den Text der Nachricht.
  const prefs = notifyPrefs();
  for (const { chat: c, key, unread } of prefs.messages ? r.notify : []) {
    // Ohne Markierungszeichen der Formatierung – Benachrichtigungen können nicht formatieren. Je Chat eine: Mit
    // mehreren Ungelesenen steht ihre Zahl hinter dem Namen.
    const title = unread > 1 ? `${c.title} (${unread > 99 ? '99+' : unread})` : c.title;
    const line = prefs.preview ? plainPreview(c.lastText, c.lastKind) || t('new_message') : t('new_message');
    // Erwähnt (Stufe 21): „@“ davor – so meldet sich auch ein stummer Chat (notifyrules.js).
    const body = c.mention ? t('mention_notify', { text: line }) : line;
    // Stufe 36: Steht die Nachricht in einem Thread, öffnet ein Klick ihn (threads.js lastThread).
    const thread = MeshThreads.lastThread(c);
    api.notify({ title, body, chat: c.id, key, avatarId: c.avatarId || null, ...(thread ? { thread } : {}) });
  }
  api.badge(r.badge);
  const openBefore = S.chats.find((c) => c.id === S.open);
  const unreadBefore = openBefore?.unread;
  S.chats = chats;
  S.chatsLoaded = true;
  // Neuere letzte Nachricht im offenen Chat: Kommt sie nicht bald auch im Verlauf an, den Chat am Handy neu öffnen.
  watchTimelineSync();
  // Offene Netz-Info eines Einzelchats: Online-Status und – bei Steam – das Spiel folgen dem Stand wie in der App (sonst
  // stand dort „spielt …“ von gestern, bis man die Info neu öffnet).
  const openNow = currentChat();
  if (S.panel === 'info' && openNow?.network && !openNow.group && openBefore && openBefore.status !== openNow.status) reloadInfo(S.open);
  // Stufe 42: im Netz blockiert bzw. freigegeben (auch am Handy des Netzes) – Eingabe bzw. Hinweis und offene Info nachziehen.
  if (openBefore && openNow && (MeshNetBlock.signature(openBefore) !== MeshNetBlock.signature(openNow) || MeshCommunities.writeSignature(openBefore) !== MeshCommunities.writeSignature(openNow))) {
    renderComposer();
    if (S.panel === 'info') reloadInfo(S.open);
  }
  // Stufe 34: Der offene Chat ist nicht mehr in der Liste (am Handy gesperrt bzw. gelöscht) – zu.
  if (S.open && canUse('lockedChats') && !chats.some((c) => c.id === S.open)) closeChat();
  // Gezeichnet wird erst, wenn man hinsieht (whenShown); Benachrichtigungen und Zähler gelten sofort.
  whenShown('chats', () => {
    renderChatList();
    refreshRail();
    // Stufe 46: Leiste „Communitys“ nachziehen, wenn sich dort etwas geändert hat.
    onCommunitiesChanged();
    updateConversationHead();
    // Tippt bzw. nimmt das Gegenüber jetzt auf (oder nicht mehr): die Blase mit den Punkten unten im Verlauf.
    const now = currentChat();
    const typing = now?.typing ? (now.recording ? 'rec' : 'typing') : null;
    if (S.open && !S.thread && document.getElementById('messages')?._typing !== typing) renderMessages();
  });
  MeshBoot.done();
  syncNetWatch();
  // Neues bzw. Gelesenes im offenen Chat: Die Liste der Threads (Zähler, Ungelesenes der Haupt-Timeline) ist alt.
  if (S.open && threadsSupported() && currentChat()?.unread !== unreadBefore) scheduleThreadList();
  if (S.open && S.focused && currentChat()?.unread > 0) markRead();
}

/**
 * Neue Sitzung: Profil laden, Chatliste und Anrufliste nur, wenn das Handy sie nicht ohnehin gleich schickt
 * (sessionpush.js) – vorher kam jede doppelt.
 */
async function loadAll() {
  const since = S.session;
  MeshSessionPush.need('chats', since, () => loadChats());
  // Anrufliste (Stufe 16) im Hintergrund – für den Zähler verpasster Anrufe an der Leiste.
  MeshSessionPush.need('calls', since, () => loadCalls(true));
  // Eigene Listen (Stufe 45): das Handy schickt sie beim Verbinden selbst.
  if (canUse('chatLists')) MeshSessionPush.need('chatLists', since, () => loadChatLists());
  // Einladungen zu Communitys (Stufe 51, communities.js): das Handy schickt sie beim Verbinden selbst.
  if (canUse('communityInvites')) MeshSessionPush.need('communityInvites', since, () => loadCommunityInvites());
  // Feed (Stufe 62, feed.js): Zahl neuer Beiträge für den Punkt an der Leiste – das Handy schickt sie beim Verbinden selbst.
  if (canUse('feed')) MeshSessionPush.need('feed', since, () => loadFeedFresh());
  // KI-Assistent, „In Text umwandeln“ und „Vorlesen“ (Stufe 69, assistant.js): das Handy schickt den Stand beim Verbinden selbst.
  if (canUse('assistant')) MeshSessionPush.need('assistant', since, () => MeshAssistant.load());
  // Status gleich beim Verbinden: Ringe an Chatliste und Chat-Kopf wie in der App (das Handy schickt sie erst bei Änderungen).
  if (canUse('status')) loadStories({ quiet: true });
  try {
    S.profile = await api.rpc('profile');
    preloadOwnAvatar();
    renderSidebar();
    // Der offene Chat kommt am Handy wieder dazu – im Hintergrund erst beim Sichtbarwerden und nie als gelesen.
    if (S.open) reopenChat();
    else renderComposer();
  } catch (e) {
    MeshBoot.done();
    toast(t('load_failed', { error: errorText(e) }));
  }
}

/** Chatliste anfragen (das Handy hat sie nach dem Verbinden nicht geschickt bzw. die Oberfläche hat es verpasst). */
async function loadChats() {
  const seq = S.chatsSeq;
  try {
    const chats = await api.rpc('chats');
    // Inzwischen kam eine Liste per Ereignis – sie ist mindestens so neu wie diese Antwort (sonst wüsste die
    // Oberfläche kurz einen älteren Stand: schon Gelesenes als ungelesen, eine zweite Benachrichtigung).
    if (S.chatsSeq === seq) {
      S.chatsSeq++;
      onChats(chats.chats, chats.lockedHint);
    }
  } catch (e) {
    MeshBoot.done();
    toast(t('load_failed', { error: errorText(e) }));
  }
}

function onEvent(m) {
  if (m.e === 'progress') onSendProgress(m);
  else if (m.e === 'stories') {
    S.stories = m.authors;
    whenShown('stories', () => {
      if (S.sideMode === 'status') renderSidebar();
      else refreshRail();
      // Ringe an Chatliste, Chat-Kopf und Info (panels.js).
      refreshStoryRings();
    });
  } else if (m.e === 'calls') {
    onCallsEvent(m.calls || []);
  } else if (m.e === 'storyUpload') {
    onStoryUploadEvent(m.progress);
  } else if (m.e === 'stickers') {
    stickersChanged();
  } else if (m.e === 'chatLists') {
    // Stufe 45: eigene Listen (chatlists.js) – Chips, Filter und die offene Seite; ab Stufe 54 mit der Reihenfolge aller Chips.
    onChatListsEvent(m.lists, m.filters);
  } else if (m.e === 'assistant') {
    MeshAssistant.update(m);
  } else if (m.e === 'feed') {
    // Stufe 62: Feed (feed.js) – neue Beiträge an der Leiste, die offene Seite neu holen.
    onFeedEvent(m);
  } else if (m.e === 'feedNotice') {
    // Stufe 63: Hinweis des Feeds (neuer Follower, Kommentar, Antwort, Reaktion, Erwähnung) als Benachrichtigung (feed.js).
    onFeedNotice(m);
  } else if (m.e === 'communityInvites') {
    // Stufe 51: Einladungen zu Communitys (communities.js) – oben in der Leiste, Zähler am Symbol.
    onCommunityInvitesEvent(m.invites);
  } else if (m.e === 'liveMap') {
    // Laufende Live-Standorte (Stufe 24, map.js): offene Karte und „Live-Standorte“ im Menü.
    onLiveMapEvent(m.live);
  } else if (m.e === 'chats') {
    // Stufe 28: nur Geändertes samt Reihenfolge (partial.js); passt es nicht zum Stand hier, die ganze Liste anfragen.
    // Stufe 46: Die Reihenfolge nennt auch die Communitys (S.spaces, communities.js).
    const chats = m.partial ? MeshPartial.chats(MeshCommunities.withSpaces(S.chats, S.spaces), m.chats, m.order) : m.chats;
    if (!chats) {
      loadChats();
      return;
    }
    S.chatsSeq++;
    onChats(chats, m.lockedHint);
  } else if (m.e === 'session') {
    // Neue Verbindung zum Handy (vor ihrem ersten Ereignis): Die nächste Chatliste ist der Rückstau.
    S.notifier.connected(m.since);
    stickersChanged();
    // Fortschritt aus der vorigen Verbindung gilt nicht mehr (ersetzt, ohne dass „getrennt“ dazwischen ankam).
    clearSending();
    storyProgressLost();
  } else if (m.e === 'threadMessages') {
    // Stufe 36: der offene Thread (threadview.js).
    onThreadMessagesEvent(m);
  } else if (m.e === 'messages' && m.chat === S.open && S.thread) {
    // Haupt-Timeline hinter dem offenen Thread (threadview.js).
    onMainMessagesInThread(m);
  } else if (m.e === 'messages' && m.chat === S.open) {
    const threadsBefore = threadsSupported() ? MeshThreads.signature(S.msgs) : null;
    // Stufe 28: nur geänderte Nachrichten und die gelöschten (partial.js); sonst die neueste Seite.
    if (m.partial) S.msgs = MeshPartial.messages(S.msgs, m.messages, m.removed, MeshDelivery.stillPending);
    else mergeLatest(m.messages);
    S.loading = null;
    // Neue Antworten in einem Thread (threadInfo an der Wurzel): Liste der Threads nachziehen.
    if (threadsBefore != null && MeshThreads.signature(S.msgs) !== threadsBefore) scheduleThreadList();
    // Im Hintergrund nur der Stand; gezeichnet wird beim Sichtbarwerden (mit den Leisten des letzten Ereignisses).
    whenShown('messages', () => {
      // Inzwischen ein anderer Chat offen (aus einer Benachrichtigung): Dessen Stand kommt mit „open“.
      if (m.chat !== S.open) return;
      renderMessages(false, { animate: true });
      applyChatExtras(m);
      // Neue Stimmen: offene Abstimmungsdetails nachziehen (actions.js).
      pollMessages(m.messages);
      // Stern gesetzt oder entfernt: offene Listen markierter Nachrichten nachziehen.
      if (S.sideMode === 'starred') refreshStarred();
      if (S.panel === 'starred') renderPanel();
      // Neue Häkchen: offene Nachrichteninfo nachziehen.
      if (S.panel === 'msginfo') renderPanel();
    });
    markRead(true);
  } else if (m.e === 'profile') {
    S.profile = m;
    preloadOwnAvatar();
    whenShown('sidebar', renderSidebar);
  } else if (/^call/.test(m.e)) {
    onCallMessage(m);
  }
}

/** Fenster bzw. Tab wieder sichtbar oder vorn: Was im Hintergrund liegen blieb, nachholen. */
function onPageShown() {
  if (pageHidden()) return;
  clearTimeout(BG.timer);
  const jobs = [...DEFERRED.values()];
  DEFERRED.clear();
  for (const fn of jobs) fn();
  if (S.reopen && S.reopen === S.open && S.app?.connected) openChat(S.open, { reopen: true });
}

/** Was Seitenleiste und Sperren betrifft – ändert es sich, wird nachgezogen. */
function linkSignature(st) {
  return JSON.stringify([st?.link?.state, st?.link?.wake?.at, st?.outdated, st?.phoneApi, st?.phoneVersion, st?.otherPhone?.name, st?.canWake]);
}

/** Knöpfe im Chatkopf nach der Funktionsstufe des Handys sperren bzw. freigeben. */
function refreshLocks() {
  const connected = !!S.app?.connected;
  const search = document.getElementById('conv-search');
  if (search) {
    search.disabled = !connected || !canUse('search');
    search.title = lockTitle('search', t('search_in_chat'));
  }
  const menu = document.getElementById('conv-menu');
  if (menu) {
    menu.disabled = !connected || !canUse('manage');
    menu.title = lockTitle('manage', t('menu'));
  }
  refreshCallHead();
}

/** Ladebildschirm (boot.js): was gerade passiert – beim Koppeln weg, sonst bis die Chatliste da ist. */
function bootStep(st) {
  if (!MeshBoot.active) return;
  if (!st.paired) return MeshBoot.done();
  if (st.connected) return MeshBoot.step(0.7, t('boot_chats'));
  if (st.link?.state === 'node') return MeshBoot.step(0.3, t('boot_node'));
  return MeshBoot.step(0.45, t('boot_phone', { phone: st.phone?.name || t('your_phone') }));
}

function onState(st) {
  const wasConnected = S.app?.connected;
  const wasPaired = S.app?.paired;
  const before = linkSignature(S.app);
  S.app = st;
  // Neue Sitzung – auch eine, die die bisherige ersetzt (anderer Weg, das Handy hat neu verbunden): alles neu laden.
  const session = st.connected ? st.link?.since || -1 : null;
  const fresh = !!st.connected && (!wasConnected || session !== S.session);
  S.session = session;
  // Abgemeldet bzw. ein anderes Handy als beim letzten Mal: dauerhaft Gemerktes des bisherigen Kontos weg (noteAccount).
  noteAccount(st.paired ? st.phone?.key : null);
  refreshRelinkDialog();
  // Ohne Handy kein Anruf am Computer (das Handy schickt den Stand nach dem Verbinden neu).
  if (wasConnected && !st.connected) {
    onCallDisconnected();
    // Was gerade gesendet bzw. auf dem Handy vorbereitet wurde: Dessen Ende erfährt der Computer nicht mehr (media.js, sendview.js).
    clearSending();
    storyProgressLost();
  }
  bootStep(st);
  if (!st.paired) {
    // Abgemeldet (auch vom Handy aus) mitten in einer Aufnahme: Das Mikrofon bliebe sonst an, bis die Höchstdauer erreicht ist.
    stopRecording(true);
    S.profile = null;
    S.chats = [];
    S.spaces = [];
    S.lockedHint = false;
    S.chatsLoaded = false;
    S.open = null;
    S.thread = null;
    S.threadList = null;
    S.msgs = [];
    S.msgCache.clear();
    CL.rows.clear();
    S.session = null;
    // Abgemeldet: keine Benachrichtigung und kein Zähler bleiben stehen.
    S.notifier.reset();
    api.closeNotifications?.(null);
    api.badge(0);
    renderPairing();
    return;
  }
  if (S.layout !== 'main' || wasConnected !== st.connected || !wasPaired) {
    renderMain();
  } else if (before !== linkSignature(st)) {
    renderSidebar();
    refreshLocks();
  }
  // Neues Fenster während eines Anrufs: Stand aus dem Hauptprozess übernehmen.
  if (st.connected && st.call) onCallSnapshot(st.call);
  renderComposer();
  if (fresh) {
    if (st.link?.since) S.notifier.connected(st.link.since);
    loadAll();
    // Laufende Live-Standorte (Stufe 24, maplive.js): „Live-Standorte“ im Menü und die Karte – schickt das Handy selbst.
    MeshSessionPush.need('liveMap', S.session, loadLiveMap);
  }
}

document.addEventListener('click', (e) => {
  if (!e.target.closest('.popover, .menu, .emoji-panel')) closeFloating();
});

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') {
    // Was gerade ausblendet (.leaving), zählt nicht mehr – Escape gilt dem, was darunter offen ist.
    const layers = [...document.querySelectorAll('.viewer:not(.leaving), .overlay:not(.leaving)')];
    if (layers.length) {
      // Von oben nach unten schließen; ein Dialog mit Eingabe (requestClose) fragt stattdessen erst nach,
      // etwa „Umfrage verwerfen?“ – und dessen Rückfrage schließt Escape allein.
      for (const el of layers.reverse()) {
        if (el.requestClose) {
          el.requestClose();
          break;
        }
        el.remove();
      }
    } else if (document.querySelector('.popover:not(.leaving), .menu:not(.leaving), .emoji-panel:not(.leaving)')) {
      closeFloating();
    } else if (callLayerOpen()) {
      minimizeCall();
    } else if (S.recording) {
      stopRecording(true);
    } else if (S.editing) {
      S.editing = null;
      renderComposer();
      // Wartet hier noch eine Bearbeitung, die nicht gespeichert wurde (actions.js): Jetzt ist das Feld frei.
      resumeFailedEdit();
    } else if (S.replyTo) {
      S.replyTo = null;
      renderComposer();
    } else if (S.panel) {
      closePanel();
    } else if (S.thread) {
      // Aus dem Thread zurück in den Chat (threadview.js).
      closeThread();
    } else if (S.sideMode === 'settings' && S.settingsPage) {
      S.settingsPage = null;
      renderSidebar();
    } else if (S.sideMode === 'listEdit') {
      // „Neue Liste erstellen“ bzw. „Liste bearbeiten“ (chatlists.js): ohne Speichern zurück.
      closeChatListEditor();
    } else if (S.sideMode === 'communities' && clearCommunitySearch()) {
      // Esc im Suchfeld der Communitys leert erst die Suche (communities.js); das nächste Esc wirkt wie bisher.
    } else if (communityPageOpen()) {
      // Seite einer Community: zurück zur Übersicht (communities.js).
      closeCommunityPage();
    } else if (feedPageOpen()) {
      // Seite im Feed (Beitrag, Konto, Personen, Hashtag): eine zurück (feed.js).
      closeFeedPage();
    } else if (S.sideMode === 'contacts' || S.sideMode === 'starred' || S.sideMode === 'archived') {
      // Unteransichten der Chats; Bereiche der Leiste (Status, Anrufe …) bleiben offen.
      S.sideMode = 'chats';
      renderSidebar();
    } else {
      closeChat();
    }
  } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
    e.preventDefault();
    // Im Bereich Communitys das Suchfeld der Übersicht bzw. der offenen Community (communities.js).
    (S.sideMode === 'communities' ? communitySearchInput() : document.getElementById('search'))?.focus();
  }
});

darkMode.addEventListener('change', () => {
  // Folgt das Design dem System, zeichnet ein Wechsel dort alles neu (Namens- und Initialenfarben).
  if (themeChoice === 'system' && S.layout === 'main') renderMain();
});

setInterval(() => {
  // Zeitangaben („Heute“, „Gestern“) und den QR-Code-Countdown aktuell halten – im Hintergrund erst beim Sichtbarwerden.
  if (S.layout === 'pair') whenShown('pairing', () => S.layout === 'pair' && renderPairing());
  else whenShown('chats-time', renderChatList);
}, 60000);

(async () => {
  MeshBoot.step(0.15, t('boot_loading'));
  api.onState(onState);
  api.onEvent(onEvent);
  api.onTransfer(onTransfer);
  // Aus einer Benachrichtigung: Chat-ID bzw. {chat, thread} – eine Thread-Nachricht öffnet ihren Thread (Stufe 36).
  api.onOpenChat((v) => {
    const target = MeshThreads.openTarget(v);
    if (!target) return;
    if (target.thread && threadsSupported()) openThread(target.chat, target.thread);
    else if (S.thread && S.open === target.chat) closeThread();
    else openChat(target.chat);
  });
  // Aus einer Benachrichtigung des Feeds (Stufe 63): der Beitrag bzw. der Feed des Kontos (feed.js).
  api.onOpenFeed?.((v) => openFeedTarget(v));
  // Knopf „Gefällt mir“ bzw. „Antworten“ an einer solchen Benachrichtigung: {action, target}.
  api.onFeedNoteAction?.((v) => onFeedNoteAction(v?.action, v?.target));
  api.onFocus((focused) => {
    S.focused = focused;
    if (focused) onPageShown();
    if (focused) markRead(true);
    syncNetWatch();
  });
  document.addEventListener('visibilitychange', () => {
    if (pageHidden()) onPageHidden();
    else onPageShown();
    syncNetWatch();
  });
  for (const type of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart']) {
    document.addEventListener(type, noteInput, { capture: true, passive: true });
  }
  if (pageHidden()) onPageHidden();
  onState(await api.state());
})();
