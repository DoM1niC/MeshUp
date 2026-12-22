'use strict';
/* global api, S, h, icon, t, toast, errorText, avatar, closeFloating, currentChat, overlayRoot, MeshCallAudio, MeshCallTones, MeshVideoCall, MeshLazy,
   pauseVideos, canUse, lockTitle, MeshMotion, MeshCallUpgrade */

/*
 * Anrufe am Computer. Der Anruf läuft im CallManager des Handys (Signalisierung, Verbindung,
 * Verschlüsselung); der Computer ist nur Mikrofon, Lautsprecher, Kamera und Bildschirm. Das Handy
 * meldet den Stand mit dem Ereignis „call“; Ton und Bild gehen als „ca“/„cv“ hin und her
 * (callaudio.js, callvideo.js). Es klingelt auf Handy und Computer – wo angenommen wird, laufen
 * Ton und Bild, und das lässt sich während des Anrufs wechseln.
 *
 * Hier: Anrufknöpfe im Chatkopf samt Auswahl für Gruppenanrufe, „Beitreten“ bei einem laufenden
 * Gruppenanruf, die Anrufansicht (ganzes Fenster oder schmale Leiste oben) – im Gruppen-Videoanruf
 * ein Raster mit Kachel je Teilnehmer –, Bildschirm teilen und welche Geräte gerade laufen. Im
 * Sprachanruf „Video“: Wechsel zu Video wie in der App (callupgrade.js, Stufe 32).
 */

const CALL_ICONS = {
  callEnd:
    'M12 9c-1.6 0-3.15.25-4.6.72v3.1c0 .39-.23.74-.56.9-.98.49-1.87 1.12-2.66 1.85-.18.18-.43.28-.7.28-.28 0-.53-.11-.71-.29L.29 13.08a.956.956 0 0 1-.29-.7c0-.28.11-.53.29-.71C3.34 8.78 7.46 7 12 7s8.66 1.78 11.71 4.67c.18.18.29.43.29.71 0 .28-.11.53-.29.71l-2.48 2.48c-.18.18-.43.29-.71.29-.27 0-.52-.11-.7-.28a11.27 11.27 0 0 0-2.67-1.85.996.996 0 0 1-.56-.9v-3.1C15.15 9.25 13.6 9 12 9z',
  micOff:
    'M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23c.56-.98.9-2.09.9-3.28zm-4.02.17c0-.06.02-.11.02-.17V5c0-1.66-1.34-3-3-3S9 3.34 9 5v.18l5.98 5.99zM4.27 3 3 4.27l6.01 6.01V11c0 1.66 1.33 3 2.99 3 .22 0 .44-.03.65-.08l1.66 1.66c-.71.33-1.5.52-2.31.52-2.76 0-5.3-2.1-5.3-5.1H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c.91-.13 1.77-.45 2.54-.9L19.73 21 21 19.73 4.27 3z',
  videoOff:
    'M21 6.5l-4 4V7c0-.55-.45-1-1-1H9.82L21 17.18V6.5zM3.27 2 2 3.27 4.73 6H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.21 0 .39-.08.54-.18L19.73 21 21 19.73 3.27 2z',
  computer: 'M21 2H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h7v2H8v2h8v-2h-2v-2h7c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm0 14H3V4h18v12z',
  minimize: 'M22 3.41 16.71 8.7H20v2h-7v-7h2v3.29L20.29 2 22 3.41zM3.41 22l5.29-5.29V20h2v-7h-7v2h3.29L2 20.29 3.41 22z',
  expand: 'M21 11V3h-8l3.29 3.29-10 10L3 13v8h8l-3.29-3.29 10-10z',
  screen: 'M20 18c1.1 0 1.99-.9 1.99-2L22 6c0-1.11-.9-2-2-2H4c-1.11 0-2 .89-2 2v10c0 1.1.89 2 2 2H0v2h24v-2h-4zm-7-3.53v-2.19c-2.78 0-4.61.85-6 2.72.56-2.67 2.11-5.33 6-5.87V7l4 3.73-4 3.74z',
  stopScreen:
    'M21.22 18.02l2 2H24v-2h-2.78zm.77-2l.01-10c0-1.11-.9-2-2-2H7.22l5.23 5.23c.18-.04.36-.07.55-.1V7.02l4 3.73-1.58 1.47 5.54 5.54c.61-.33 1.03-.99 1.03-1.74zM2.39 1.73L1.11 3l1.54 1.54c-.4.36-.65.89-.65 1.48v10c0 1.1.89 2 2 2H0v2h18.13l2.71 2.71 1.27-1.27L2.39 1.73zM7 15.02c.31-1.48.92-2.95 2.07-4.06l1.59 1.59c-1.54.38-2.7 1.18-3.66 2.47z',
  window: 'M19 4H5c-1.11 0-2 .9-2 2v12c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V6c0-1.1-.89-2-2-2zm0 14H5V8h14v10z',
};

/** Phasen, in denen Ton (und Bild) laufen, wenn der Anruf hier ist. */
const CALL_LIVE = ['calling', 'ringing', 'connected', 'reconnecting'];
/** Teilnehmer, die nicht (mehr) dabei sind – abgeblendet, ihr Tonpuffer wird frei. */
const CALL_GONE = ['declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Zustände mit Text; das Handy kann weitere schicken, die bleiben dann ohne Text. */
const CALL_STATES = ['invited', 'ringing', 'connecting', 'reconnecting', 'declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Noch nicht drin: im Gruppen-Videoanruf klein unter dem Raster. */
const CALL_WAITING = ['invited', 'ringing', 'connecting'];
/** Ab diesem mittleren Pegel (0 … 32768) „spricht gerade“; QUIET_LEVEL der App ist 330. */
const SPEAKING_LEVEL = 600;
const SPEAKING_HOLD_MS = 450;
/** Andere Teilnehmer höchstens (CallManager.MAX_GROUP_CALL − 1 bzw. MAX_GROUP_VIDEO − 1). */
const GROUP_CALL_MAX = 7;
const GROUP_VIDEO_MAX = 3;

const CALL = {
  /** Stand vom Handy (Ereignis „call“) oder null. */
  call: null,
  /** Hier gestartet, das Handy hat den Anruf noch nicht gemeldet: {chat, name, avatar, colorKey, group, video}. */
  pending: null,
  pendingTimer: null,
  /** Ton soll hierher (starten, annehmen, beitreten, holen) – bis das Handy „here“ meldet. */
  claiming: false,
  claimTimer: null,
  /** Ganze Ansicht (true) oder Leiste oben. */
  expanded: true,
  /** performance.now() bei „verbunden“, aus elapsed (die Uhren von Handy und Computer weichen ab). */
  connectedAt: null,
  /** Bild eines Videoanrufs hier (MeshVideoCall.VideoCall) oder null. */
  video: null,
  /** Von wem gerade Bild kommt (Gegenseite bzw. Teilnehmer mit camera) – wer ausschaltet, beginnt neu. */
  cameras: new Set(),
  /** Bildschirm teilen hier: {stream (null, solange gewählt wird), camera: danach wieder Kamera?} oder null. */
  screen: null,
  /** Wer zuletzt laut war: Schlüssel (bzw. 'me') → performance.now(). */
  loud: new Map(),
  endTimer: null,
  ticker: null,
  canvas: null,
  preview: null,
  /** Zeichenflächen der Kacheln im Gruppen-Videoanruf je Teilnehmer – bleiben beim Neuaufbau erhalten. */
  tiles: new Map(),
  /** Angenommen bzw. abgelehnt (Anruf-ID): kein Klingeln mehr, Knöpfe gesperrt, bis das Handy umschaltet. */
  answered: null,
  /** „Hierher holen“ läuft. */
  busy: false,
};

function callIcon(name, cls = '') {
  if (!CALL_ICONS[name]) return icon(name, cls);
  const svg = icon('call', cls);
  svg.firstChild.setAttribute('d', CALL_ICONS[name]);
  return svg;
}

/** Kann das Handy Anrufe über den Computer führen (Hello mit „calls“)? */
function callsAvailable() {
  return !!S.app?.connected && Number(S.app?.calls) >= 1;
}

/** Läuft gerade ein Anruf (oder startet einer)? Dann keine neuen Anrufe. */
function callBusy() {
  return !!CALL.pending || (!!CALL.call && CALL.call.phase !== 'ended');
}

function callDuration(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  const hh = Math.floor(s / 3600);
  const mm = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, '0');
  return hh ? `${hh}:${String(mm).padStart(2, '0')}:${ss}` : `${mm}:${ss}`;
}

// ------------------------------------------------------------------ Bedienung

/**
 * Ton, Klingeltöne und Bild der Anrufe (callaudio.js, callvideo.js samt callcodec.js): im Browser erst nachgeladen, wenn
 * ein Anruf kommt bzw. beginnt (lazy.js, „callMedia“) – am Computer stehen sie schon da. Einmal da, hängen sie sich an.
 */
let callMediaWired = false;
function callMediaReady() {
  if (!MeshLazy.ready('callMedia')) return false;
  if (!callMediaWired) {
    callMediaWired = true;
    MeshCallAudio.onPacket((data) => api.callAudio(data));
    MeshCallAudio.onLevels(onCallLevels);
  }
  return true;
}

/** Ton und Bild nachladen (falls nötig); danach then() – etwa syncCallMedia mit dem dann aktuellen Stand. */
function loadCallMedia(then = null) {
  return MeshLazy.load('callMedia').then(() => {
    callMediaReady();
    then?.();
  });
}

/** Mikrofon und Lautsprecher schon vorbereiten – dann klappt es sofort, wenn das Handy umschaltet. */
async function claimAudio() {
  CALL.claiming = true;
  clearTimeout(CALL.claimTimer);
  CALL.claimTimer = setTimeout(() => {
    CALL.claiming = false;
    syncCallMedia();
  }, 15000);
  try {
    await loadCallMedia();
    const mic = await MeshCallAudio.start();
    if (!mic) toast(t('mic_denied'));
  } catch (e) {
    toast(errorText(e));
  }
}

function releaseClaim() {
  CALL.claiming = false;
  clearTimeout(CALL.claimTimer);
  syncCallMedia();
}

/** Meldet das Handy nach dem Starten bzw. Beitreten keinen Anruf, nicht ewig „Verbinde …“ zeigen. */
function expectCall() {
  clearTimeout(CALL.pendingTimer);
  if (!CALL.pending) return;
  CALL.pendingTimer = setTimeout(() => {
    CALL.pending = null;
    if (!CALL.call) releaseClaim();
    renderCall();
    refreshCallHead();
  }, 10000);
}

/** Anfrage ans Handy; Fehler als Hinweis – beim Starten, Annehmen und Beitreten mit „Anruf nicht möglich“. */
async function callRpc(t_, params = {}) {
  try {
    await api.rpc(t_, params);
    return true;
  } catch (e) {
    toast(['callStart', 'callAccept', 'callJoin'].includes(t_) ? t('call_failed', { error: errorText(e) }) : errorText(e));
    return false;
  }
}

/**
 * Anruf aus dem Chatkopf: 1:1 als Sprach- oder Videoanruf, in Gruppen (über groupCallDialog) mit den
 * gewählten Teilnehmern. Das Handy lehnt zu viele ab – die Meldung erscheint als Hinweis.
 */
async function startCall(chat, video, members = null) {
  if (!chat || callBusy() || !callsAvailable()) return;
  closeFloating();
  const pending = {
    chat: chat.id,
    name: chat.title,
    avatar: chat.avatarId,
    colorKey: chat.group ? chat.id : chat.peerKey || chat.id,
    group: !!chat.group,
    video: !!video,
    // Netz-Chat (Stufe 25): „über WhatsApp“ statt „Ende-zu-Ende-verschlüsselt“, schon bevor das Handy antwortet.
    netLabel: chat.network ? chat.netLabel || chat.network : null,
  };
  CALL.pending = pending;
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
  // Während der Mikrofon-Abfrage aufgelegt (oder es kam ein Anruf herein): nicht doch noch anrufen.
  if (CALL.pending !== pending) return;
  const params = { chat: chat.id, video: !!video };
  if (members) params.members = members;
  if (await callRpc('callStart', params)) {
    expectCall();
  } else {
    CALL.pending = null;
    releaseClaim();
  }
  renderCall();
  refreshCallHead();
}

/**
 * Gruppenanruf starten wie GroupCallDialog in der App: wen anrufen (anfangs alle bis zur Höchstzahl;
 * Pseudonyme lassen sich nicht anrufen), dann als Video- oder Sprachanruf.
 */
async function groupCallDialog(chat) {
  if (!chat?.group || callBusy() || !callsAvailable()) return;
  if (groupCallsOff(chat)) {
    toast(t('group_calls_off_hint'));
    return;
  }
  closeFloating();
  let info;
  try {
    info = await api.rpc('chatInfo', { chat: chat.id });
  } catch (e) {
    toast(t('call_failed', { error: errorText(e) }));
    return;
  }
  const members = (info.members || []).filter((m) => !m.me && !m.anonymous);
  if (!members.length) {
    toast(t('call_failed', { error: t('call_group_nobody') }));
    return;
  }
  const selected = new Set(members.slice(0, GROUP_CALL_MAX).map((m) => m.key));
  const list = h('div', { class: 'pick-list' });
  const start = (video) => {
    overlay.remove();
    startCall(chat, video, members.filter((m) => selected.has(m.key)).map((m) => m.key));
  };
  const videoBtn = h('button', { class: 'start-video', onclick: () => start(true) }, t('call_start_video'));
  const voiceBtn = h('button', { class: 'start-voice', onclick: () => start(false) }, t('call_start_voice'));
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog pick group-call-pick', role: 'dialog', 'aria-label': t('call_group_start_title') },
      h('div', { class: 'pick-head' }, h('h3', {}, t('call_group_start_title')), h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => overlay.remove() }, icon('close'))),
      h('div', { class: 'group-call-text' }, h('p', {}, t('call_group_start_text', { count: GROUP_CALL_MAX })), h('small', {}, t('call_group_video_hint', { count: GROUP_VIDEO_MAX + 1 }))),
      list,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel')), videoBtn, voiceBtn),
    ),
  );
  function render() {
    list.replaceChildren(
      ...members.map((m) => {
        const checked = selected.has(m.key);
        const enabled = checked || selected.size < GROUP_CALL_MAX;
        const name = m.name || `~${m.key.slice(0, 8)}`;
        return h(
          'label',
          { class: `pick-row${enabled ? '' : ' off'}`, 'data-key': m.key },
          h('input', {
            type: 'checkbox',
            checked,
            disabled: !enabled,
            onchange: (e) => {
              if (e.target.checked) selected.add(m.key);
              else selected.delete(m.key);
              render();
            },
          }),
          avatar(m.avatarId, 40, name, m.key),
          h('span', { class: 'pick-title' }, name),
        );
      }),
    );
    videoBtn.disabled = selected.size === 0 || selected.size > GROUP_VIDEO_MAX;
    voiceBtn.disabled = selected.size === 0;
  }
  overlayRoot().append(overlay);
  render();
}

async function acceptCall(camera) {
  const c = CALL.call;
  if (!c || c.phase !== 'incoming' || CALL.answered === c.id) return;
  // Klingeln sofort aus; bis das Handy umschaltet, sind die Knöpfe gesperrt.
  CALL.answered = c.id;
  CALL.expanded = true;
  syncCallMedia();
  renderCall();
  await claimAudio();
  if (!(await callRpc('callAccept', c.video ? { camera: !!camera } : {}))) {
    CALL.answered = null;
    releaseClaim();
  }
  renderCall();
}

async function declineCall() {
  const c = CALL.call;
  if (!c || CALL.answered === c.id) return;
  CALL.answered = c.id;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callDecline'))) {
    CALL.answered = null;
    syncCallMedia();
    renderCall();
  }
}

function hangUp() {
  // Sofort still – das Handy bestätigt gleich mit „ended“.
  if (callMediaReady()) {
    MeshCallAudio.setSending(false);
    MeshCallTones.set(null);
  }
  if (!CALL.call) {
    // Noch nicht gemeldet: vielleicht gibt es den Anruf auf dem Handy schon.
    CALL.pending = null;
    releaseClaim();
    renderCall();
    refreshCallHead();
    api.rpc('callHangUp').catch(() => {});
    return;
  }
  callRpc('callHangUp');
}

async function toggleMute() {
  const c = CALL.call;
  if (!c) return;
  const muted = !c.muted;
  c.muted = muted;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callMute', { muted })) && CALL.call === c) {
    c.muted = !muted;
    syncCallMedia();
    renderCall();
  }
}

async function toggleCamera() {
  const c = CALL.call;
  if (!c || !c.video) return;
  if (CALL.screen?.stream) {
    // Beim Bildschirm teilen gilt der Knopf für danach: zurück zur Kamera oder ohne Bild (wie in der App).
    CALL.screen.camera = !CALL.screen.camera;
    renderCall();
    return;
  }
  const on = !c.cameraOn;
  c.cameraOn = on;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callCamera', { on })) && CALL.call === c) {
    c.cameraOn = !on;
    syncCallMedia();
    renderCall();
  }
}

/** Laufenden Anruf auf diesen Computer holen. */
async function takeCall() {
  if (!CALL.call || CALL.busy) return;
  CALL.busy = true;
  CALL.expanded = true;
  renderCall();
  await claimAudio();
  const ok = await callRpc('callTake');
  CALL.busy = false;
  if (!ok) releaseClaim();
  renderCall();
}

/** Ton und Bild zurück aufs Handy. */
function transferCall() {
  callRpc('callTransfer');
}

// ------------------------------------------------------------------ Wechsel zu Video (Stufe 32, callupgrade.js)

/** „Video“ im Sprachanruf: im 1:1-Anruf fragen (die eigene Kamera läuft als Vorschau), im Gruppenanruf Kamera an. */
function requestVideoSwitch() {
  if (!CALL.call?.here) return;
  callRpc('callVideoRequest');
}

/** Eigene Anfrage zurückziehen – es bleibt beim Ton. */
function cancelVideoSwitch() {
  if (!CALL.call?.here) return;
  callRpc('callVideoRequest', { cancel: true });
}

/** Anfrage des Gegenübers beantworten; angenommen läuft der Anruf mit Kamera weiter (ohne Erlaubnis ohne eigenes Bild). */
function answerVideoSwitch(accept) {
  if (!CALL.call?.here) return;
  callRpc('callVideoAnswer', { accept: !!accept });
}

/** Knopf „Video“ im Sprachanruf (callupgrade.js: videoButton) – gesperrt erklärt er beim Klick, warum. */
function videoSwitchControl(b) {
  switch (b.kind) {
    case 'request':
      return callControl('video', t('call_video_switch'), requestVideoSwitch, 'video-switch');
    case 'camera':
      return callControl('videoOff', t('call_camera'), requestVideoSwitch, 'camera on');
    case 'cancel':
      return callControl('videoOff', t('call_video_cancel'), cancelVideoSwitch, 'camera on');
    case 'accept':
      return callControl('video', t('call_video_accept'), () => answerVideoSwitch(true), 'video-switch go');
    default: {
      const hint = b.hint || t('call_video_switch_unavailable');
      return h('div', { class: 'call-ctl locked' }, h('button', { title: hint, 'aria-label': hint, onclick: () => toast(hint) }, callIcon('video')), h('span', {}, t('call_video_switch')));
    }
  }
}

/** „<Name> möchte zu einem Videoanruf wechseln“ mit „Ablehnen“ und „Wechseln“ über der Anrufansicht. */
function videoRequestCard(c, subject) {
  return h(
    'div',
    { class: 'call-vreq', role: 'alertdialog', 'aria-label': t('call_video_request_from', { name: subject.name }) },
    h('span', { class: 'call-vreq-icon' }, callIcon('video')),
    h('div', { class: 'call-vreq-text' }, t('call_video_request_from', { name: subject.name })),
    h(
      'div',
      { class: 'call-vreq-btns' },
      h('button', { class: 'decline', onclick: () => answerVideoSwitch(false) }, t('call_video_decline')),
      h('button', { class: 'accept', onclick: () => answerVideoSwitch(true) }, t('call_video_accept')),
    ),
  );
}

/** Laufendem Gruppenanruf beitreten – ob mit Bild, sagt danach der Stand vom Handy (call.video). */
async function joinCall(chat) {
  if (!chat?.groupCall || callBusy()) return;
  const pending = { chat: chat.id, name: chat.title, avatar: chat.avatarId, colorKey: chat.id, group: true, video: false, join: true };
  CALL.pending = pending;
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
  if (CALL.pending !== pending) return;
  if (await callRpc('callJoin', { chat: chat.id })) {
    expectCall();
  } else {
    CALL.pending = null;
    releaseClaim();
  }
  renderCall();
  refreshCallHead();
}

function minimizeCall() {
  CALL.expanded = false;
  renderCall();
}

function expandCall() {
  CALL.expanded = true;
  renderCall();
}

/** Escape in der ganzen Ansicht: nur verkleinern. */
function callLayerOpen() {
  return !!document.getElementById('call-layer');
}

// ------------------------------------------------------------------ Bildschirm teilen

/** Geht Bildschirm teilen gerade: Videoanruf hier, verbunden und mit Bild (nicht über Bluetooth)? */
function canShareScreen(c) {
  return !!c && !!c.here && !!c.video && c.phase === 'connected' && !!c.profile && typeof navigator.mediaDevices?.getDisplayMedia === 'function';
}

/**
 * Bildschirm statt Kamera teilen (1:1 und Gruppe). Was geteilt wird, wählt man in pickScreenSource
 * (Windows, X11) bzw. in der Auswahl des Systems (Wayland); der Encoder sendet dann mit dem
 * Bildschirm-Profil, und das Handy meldet den anderen „Bild an“ (callCamera mit screen).
 */
async function startScreenShare() {
  const c = CALL.call;
  if (!canShareScreen(c) || CALL.screen || !CALL.video) return;
  const share = { stream: null, camera: !!c.cameraOn };
  CALL.screen = share;
  renderCall();
  let stream;
  try {
    stream = await navigator.mediaDevices.getDisplayMedia(MeshVideoCall.screenConstraints(c.profile));
  } catch (e) {
    if (CALL.screen === share) {
      CALL.screen = null;
      // Auswahl abgebrochen (AbortError) ist kein Fehler.
      if (e?.name !== 'AbortError') toast(t('call_screen_failed'));
      renderCall();
    }
    return;
  }
  if (CALL.screen !== share || !CALL.video || !CALL.call?.here) {
    // Inzwischen aufgelegt oder das Gerät gewechselt.
    stream.getTracks().forEach((track) => track.stop());
    return;
  }
  share.stream = stream;
  CALL.video.sender.setScreen(stream);
  const now = CALL.call;
  now.cameraOn = false;
  now.screenSharing = true;
  syncCallMedia();
  renderCall();
  if (!(await callRpc('callCamera', { on: true, screen: true })) && CALL.screen === share) stopScreenShare(false);
}

/**
 * Teilen beenden – per Knopf oder weil die Aufnahme von außen endete: zurück zur Kamera, wenn sie
 * vorher an war (oder beim Teilen eingeschaltet wurde), sonst ohne Bild.
 */
function stopScreenShare(notify = true) {
  const share = CALL.screen;
  if (!share?.stream) return;
  CALL.screen = null;
  CALL.video?.sender.setScreen(null);
  const c = CALL.call;
  if (c) {
    c.cameraOn = share.camera;
    c.screenSharing = false;
  }
  syncCallMedia();
  renderCall();
  if (notify && c?.here) api.rpc('callCamera', share.camera ? { on: true, screen: false } : { on: false }).catch((e) => toast(errorText(e)));
}

function toggleScreenShare() {
  if (CALL.screen?.stream) stopScreenShare();
  else startScreenShare();
}

/** Offene Auswahl, was geteilt wird: {id, close}; der Hauptprozess wartet auf die Antwort. */
let screenPick = null;

/**
 * Was geteilt wird: Bildschirme und Fenster mit Vorschaubild (desktopCapturer im Hauptprozess,
 * main/call.js). Unter Wayland wählt man in der Auswahl des Systems – dann kommt diese gar nicht.
 */
function pickScreenSource({ id, sources }) {
  closeScreenPicker();
  let chosen = null;
  const shareBtn = h('button', { class: 'share', disabled: true, onclick: () => done(chosen) }, t('call_screen_share_btn'));
  const done = (source) => {
    if (screenPick?.id !== id) return;
    screenPick = null;
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
    window.meshup.screenPicked(id, source || null);
  };
  // Vor der Escape-Behandlung von app.js (die würde den Anruf verkleinern): nur abbrechen.
  const onKey = (e) => {
    if (e.key !== 'Escape') return;
    e.preventDefault();
    e.stopImmediatePropagation();
    done(null);
  };
  const card = (s) =>
    h(
      'button',
      {
        class: 'screen-src',
        title: s.name,
        'data-id': s.id,
        onclick: (e) => {
          chosen = s.id;
          for (const el of overlay.querySelectorAll('.screen-src')) el.classList.toggle('on', el === e.currentTarget);
          shareBtn.disabled = false;
        },
        ondblclick: () => done(s.id),
      },
      h('div', { class: 'screen-thumb' }, s.thumbnail ? h('img', { src: s.thumbnail, alt: '' }) : callIcon(s.screen ? 'computer' : 'window')),
      h('div', { class: 'screen-src-name' }, s.icon ? h('img', { src: s.icon, alt: '' }) : null, h('span', {}, s.name || '…')),
    );
  const section = (label, list) => (list.length ? [h('div', { class: 'screen-pick-label' }, label), h('div', { class: 'screen-pick-grid' }, list.map(card))] : []);
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && done(null) },
    h(
      'div',
      { class: 'dialog screen-pick', role: 'dialog', 'aria-label': t('call_screen_pick_title') },
      h('h3', {}, t('call_screen_pick_title')),
      h('div', { class: 'screen-pick-body' }, ...section(t('call_screen_screens'), sources.filter((s) => s.screen)), ...section(t('call_screen_windows'), sources.filter((s) => !s.screen))),
      h('div', { class: 'buttons' }, h('button', { onclick: () => done(null) }, t('cancel')), shareBtn),
    ),
  );
  screenPick = { id, close: () => done(null) };
  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
}

function closeScreenPicker() {
  screenPick?.close();
}

// ------------------------------------------------------------------ Ereignisse vom Handy

/** Ereignisse „call“, „callKeyframe“, „callSlow“, „callVideoDrop“ – die drei letzten gelten dem eigenen Bild. */
function onCallMessage(m) {
  if (m.e === 'call') onCallUpdate(m.call || null);
  else if (m.e === 'callKeyframe') CALL.video?.sender.requestKeyframe();
  else if (m.e === 'callSlow') CALL.video?.sender.onRemoteSlow();
  else if (m.e === 'callVideoDrop') CALL.video?.sender.onDropped();
}

function onCallUpdate(call) {
  const prev = CALL.call;
  CALL.call = call;
  if (call) {
    CALL.pending = null;
    clearTimeout(CALL.pendingTimer);
  }
  if (!call || call.here || call.phase === 'ended') {
    // Hier angekommen – oder vorbei: Mikrofon nicht länger auf Verdacht offen halten.
    CALL.claiming = false;
    clearTimeout(CALL.claimTimer);
  }
  if (call && (!prev || prev.id !== call.id)) {
    // Neuer Anruf: ganze Ansicht, wenn es hier klingelt oder hier läuft; auf dem Handy nur die Leiste.
    CALL.expanded = call.phase === 'incoming' || !!call.here;
    CALL.connectedAt = null;
    CALL.loud.clear();
    CALL.cameras = new Set();
    if (CALL.expanded) document.activeElement?.blur?.();
  } else if (call && prev && call.phase !== 'ended' && (prev.here !== call.here || (prev.phase === 'incoming' && call.phase !== 'incoming'))) {
    // Gerät gewechselt bzw. angenommen: hier groß, auf dem Handy nur die Leiste.
    CALL.expanded = !!call.here;
  }
  // Klingelt es hier oder kommt der Anruf hierher, halten Videos mit Ton an (video.js).
  if (call && call.phase !== 'ended' && CALL.expanded && (!prev || prev.id !== call.id || prev.here !== call.here)) pauseVideos();
  if (call?.here && CALL.screen?.stream) {
    // Ein Stand von vor callCamera kann noch unterwegs sein; beim Teilen zählt, was hier gesendet wird.
    call.cameraOn = false;
    call.screenSharing = true;
  }
  if (call && call.elapsed != null && (call.phase === 'connected' || call.phase === 'reconnecting')) {
    // Abstand zum Empfang statt Uhrzeit des Handys; kleine Schwankungen nicht nachführen.
    const at = performance.now() - call.elapsed;
    if (CALL.connectedAt === null || Math.abs(at - CALL.connectedAt) > 1500) CALL.connectedAt = at;
  }
  // Teilnehmer, die nicht mehr dabei sind, brauchen keinen Puffer mehr.
  for (const p of prev?.participants || []) {
    const now = call?.participants?.find((x) => x.key === p.key);
    if ((!now || CALL_GONE.includes(now.state)) && callMediaReady()) MeshCallAudio.drop(p.key);
  }
  // Wechsel zu Video abgelehnt bzw. ohne Antwort: kurzer Hinweis (nur, wo der Anruf läuft).
  const notice = MeshCallUpgrade.newNotice(prev, call);
  if (notice && call?.here) toast(notice);
  syncCallMedia();
  renderCall();
  refreshCallHead();
  clearTimeout(CALL.endTimer);
  if (call?.phase === 'ended') {
    // Kurz „Anruf beendet“ zeigen; meldet das Handy danach nicht selbst null, trotzdem schließen.
    CALL.endTimer = setTimeout(() => {
      if (CALL.call?.id === call.id && CALL.call.phase === 'ended') onCallUpdate(null);
    }, 4000);
  }
}

/** Stand aus dem Hauptprozess (neues Fenster): nur übernehmen, wenn hier noch keiner bekannt ist. */
function onCallSnapshot(call) {
  if (!CALL.call && call.phase !== 'ended') onCallUpdate(call);
}

/** Verbindung zum Handy weg: Der Anruf läuft (wenn überhaupt) nur noch dort. */
function onCallDisconnected() {
  CALL.pending = null;
  CALL.claiming = false;
  if (CALL.call) onCallUpdate(null);
  else {
    syncCallMedia();
    renderCall();
  }
}

/**
 * Kein Video über diese Verbindung? profile = null heißt „gerade kein Video (Bluetooth)“ – aber nur,
 * wenn die Verbindung schon feststeht; beim Wählen ohne Verbindung läuft die Vorschau schon (wie
 * cameraInUse in der App).
 */
function videoBlocked(c) {
  return !c.profile && !!c.transport;
}

/** Mikrofon, Lautsprecher, Töne und Kamera passend zum Stand. */
function syncCallMedia() {
  const c = CALL.call;
  // Ohne Anruf gibt es nichts zu tun – und nichts nachzuladen; mit einem lädt der Browser Ton und Bild jetzt nach.
  if (!callMediaReady()) {
    if ((c && c.phase !== 'ended') || CALL.claiming) loadCallMedia(syncCallMedia).catch((e) => console.warn('Anrufe nicht geladen:', e?.message || e));
    return;
  }
  const live = !!c && CALL_LIVE.includes(c.phase);
  const here = live && !!c.here;
  if (here || CALL.claiming) MeshCallAudio.start().catch((e) => console.warn('Ton nicht verfügbar:', e?.message || e));
  else MeshCallAudio.stop();
  // Gehalten (das Handy telefoniert gerade woanders): nichts senden, keine Töne.
  MeshCallAudio.setSending(here && (c.phase === 'connected' || c.phase === 'reconnecting') && !c.muted && !c.held);
  let tone = null;
  if (c?.phase === 'incoming' && CALL.answered !== c.id) tone = 'ring';
  else if (here && c.held) tone = null;
  else if (here && c.phase === 'ringing') tone = 'ringback';
  else if (here && c.phase === 'reconnecting') tone = 'reconnect';
  MeshCallTones.set(tone);
  syncCallVideo(here ? c : null);
}

/**
 * Bild passend zum Stand: ein Sender (Kamera bzw. geteilter Bildschirm) und je Absender ein
 * Empfänger – im 1:1-Anruf die Gegenseite, im Gruppen-Videoanruf jeder, von dem „cv“ kommt.
 */
function syncCallVideo(c) {
  // Während meiner Anfrage, zu Video zu wechseln, läuft schon die Vorschau der Kamera (callupgrade.js) – gesendet wird erst danach.
  if (!MeshCallUpgrade.wantsVideo(c)) {
    releaseCallVideo();
    return;
  }
  if (!CALL.video) {
    CALL.video = new MeshVideoCall.VideoCall({
      sendFrame: (fragments) => api.callVideo(fragments),
      // Schlüsselbild bzw. „langsamer“ an genau diesen Absender (im 1:1-Anruf ist „to“ dem Handy gleich).
      sendSignal: (key, type) => api.rpc('callSignal', { type, to: key }).catch(() => {}),
      onChange: () => renderCallVideo(),
      onError: onVideoError,
      onScreenEnded: () => stopScreenShare(),
      // Lippensynchronität: Das Bild eines Absenders wartet so lange wie sein Ton im Jitterpuffer.
      audioBufferMs: (key) => MeshCallAudio.bufferMs(key),
    });
  }
  const v = CALL.video;
  const sharing = !!CALL.screen?.stream;
  // Kein Video über Bluetooth: Profil null (wie VideoProfile.forTransport in der App).
  v.sender.setProfile(c.profile);
  v.sender.setCamera(c.cameraOn && !videoBlocked(c));
  v.sender.setSending(MeshCallUpgrade.sending(c, sharing));
  // Wer seine Kamera ausschaltet (oder pausiert), beginnt danach neu mit einem Schlüsselbild.
  const people = c.participants || [];
  const cameras = new Set(c.group ? people.filter((p) => p.camera).map((p) => p.key) : c.remoteCamera && c.peerKey ? [c.peerKey] : []);
  for (const key of CALL.cameras) if (!cameras.has(key)) v.remoteStopped(key);
  CALL.cameras = cameras;
  if (c.group) {
    // Wer nicht mehr dabei ist, braucht keinen Decoder mehr.
    const present = new Set(people.filter((p) => !CALL_GONE.includes(p.state)).map((p) => p.key));
    for (const key of [...v.receivers.keys()]) {
      if (present.has(key)) continue;
      v.drop(key);
      CALL.tiles.delete(key);
    }
  }
}

function releaseCallVideo() {
  closeScreenPicker();
  // Läuft getDisplayMedia noch, verwirft es sein Ergebnis selbst (CALL.screen passt nicht mehr).
  CALL.screen = null;
  if (CALL.video) {
    CALL.video.release();
    CALL.video = null;
  }
  CALL.cameras = new Set();
  CALL.tiles.clear();
  CALL.spotlight = null;
  CALL.spotlightShared = false;
}

function onVideoError(kind) {
  if (kind === 'receive') {
    toast(t('call_video_unavailable'));
    return;
  }
  toast(t(kind === 'camera' ? 'call_camera_unavailable' : 'call_video_unavailable'));
  // Ohne eigenes Bild weiter – das Handy meldet den anderen „Kamera aus“.
  if (CALL.screen?.stream) {
    CALL.screen.camera = false;
    stopScreenShare();
    return;
  }
  const c = CALL.call;
  if (MeshCallUpgrade.waiting(c)) {
    // Ohne Kamera keine Anfrage, zu Video zu wechseln.
    cancelVideoSwitch();
    return;
  }
  if (c?.cameraOn) {
    c.cameraOn = false;
    syncCallMedia();
    renderCall();
    api.rpc('callCamera', { on: false }).catch(() => {});
  }
}

/** Ton und Bild vom Handy (main/call.js schickt sie als Bytes, ohne Umweg über JSON); key = Absender. */
function onCallMedia(kind, key, data) {
  if (kind === 'a') {
    if (callMediaReady()) MeshCallAudio.receive(key, data);
  }
  else if (kind === 'v') CALL.video?.receive(key, data);
}

/** Pegel aus dem Worklet: wer spricht gerade? */
function onCallLevels(m) {
  const now = performance.now();
  if (m.mic > SPEAKING_LEVEL && MeshCallAudio.sending) CALL.loud.set('me', now);
  for (const [key, level] of m.peers) if (level > SPEAKING_LEVEL) CALL.loud.set(key, now);
  for (const el of document.querySelectorAll('[data-call-key]')) {
    const at = CALL.loud.get(el.dataset.callKey);
    el.classList.toggle('speaking', at !== undefined && now - at < SPEAKING_HOLD_MS);
  }
}

// ------------------------------------------------------------------ Texte

function callStatusText(c) {
  switch (c.phase) {
    case 'calling':
      return t('call_connecting');
    case 'ringing':
      return t('call_ringing');
    case 'incoming':
      if (c.group) return c.caller ? t('call_group_caller', { name: c.caller }) : t('call_incoming_group');
      if (c.network) return t(c.video ? 'call_incoming_net_video' : 'call_incoming_net', { network: c.netLabel || c.network });
      return t(c.video ? 'call_incoming_video' : 'call_incoming_voice');
    case 'connected':
      if (c.held) return t('call_held');
      if (c.remoteHeld) return t('call_held_remote');
      return CALL.connectedAt === null ? t('call_connected') : callDuration(performance.now() - CALL.connectedAt);
    case 'reconnecting':
      return t('call_reconnecting');
    default:
      return c.endReason || t('call_ended');
  }
}

/**
 * Weg des Anrufs: bei Anrufen über eine Bridge das Netz („über WhatsApp“), sonst die Verbindung zum Gegenüber
 * („über WLAN“ …); null ohne Angabe bzw. nach dem Ende.
 */
function viaText(c) {
  if (!c || c.phase === 'ended') return null;
  if (c.network) return t('call_via', { transport: c.netLabel || c.network });
  return c.transport ? t('call_via', { transport: c.transport }) : null;
}

/** Anruf über eine Bridge (Stufe 25) – auch der gerade gestartete, bevor das Handy antwortet. */
function netCallLabel() {
  const c = CALL.call;
  return c ? (c.network ? c.netLabel || c.network : null) : CALL.pending?.netLabel || null;
}

/** Wo der Anruf gerade läuft, wenn nicht hier. */
function elsewhereText(c) {
  return c.device === 'desktop' ? t('call_on_other_computer') : t('call_on_phone');
}

function participantState(p) {
  if (p.state === 'joined' && p.held) return t('call_held');
  return CALL_STATES.includes(p.state) ? t(`call_state_${p.state}`) : '';
}

// ------------------------------------------------------------------ Darstellung

/** 'full' (ganze Ansicht), 'bar' (Leiste oben) oder null. */
function callView() {
  const c = CALL.call;
  if (!c && !CALL.pending) return null;
  if (!c) return 'full';
  return CALL.expanded ? 'full' : 'bar';
}

function renderCall() {
  const view = callView();
  const old = document.getElementById('call-layer');
  const shown = !!old;
  // Neu gezeichnet ersetzt die alte Ansicht sofort; verkleinert bzw. beendet blendet sie aus (motion.js).
  if (view === 'full') old?.remove();
  else if (old) MeshMotion.leave(old);
  document.getElementById('call-bar')?.remove();
  document.body.classList.toggle('has-call-bar', view === 'bar');
  if (view === 'full') {
    const layer = callLayer();
    // Nur beim Öffnen einblenden, nicht bei jeder Änderung des Anrufs.
    if (!shown) layer.classList.add('enter');
    document.body.append(layer);
  } else if (view === 'bar') {
    document.body.append(callBar());
  }
  // Verkleinert: weiter dekodieren, aber nirgends zeichnen.
  if (view !== 'full') CALL.video?.detachCanvases();
  // Zeit im Anruf weiterzählen.
  if (view && !CALL.ticker) {
    CALL.ticker = setInterval(() => {
      const c = CALL.call;
      if (!c) return;
      for (const el of document.querySelectorAll('.call-status-text')) el.textContent = callStatusText(c);
    }, 1000);
  } else if (!view && CALL.ticker) {
    clearInterval(CALL.ticker);
    CALL.ticker = null;
  }
}

/** Runder Knopf mit Beschriftung darunter (wie in der App). */
function callControl(name, label, onClick, cls = '', disabled = false) {
  return h('div', { class: `call-ctl ${cls}`.trim() }, h('button', { title: label, 'aria-label': label, disabled, onclick: onClick }, callIcon(name)), h('span', {}, label));
}

/** Wen die Ansicht zeigt: Gegenüber bzw. Gruppe, aus dem Anruf oder dem gerade gestarteten. */
function callSubject() {
  const c = CALL.call;
  if (c) return { name: c.name || '…', avatar: c.avatar, colorKey: c.group ? c.chat || c.id : c.peerKey || c.chat || c.id, group: !!c.group };
  const p = CALL.pending;
  return { name: p.name || '…', avatar: p.avatar, colorKey: p.colorKey, group: p.group };
}

function callLayer() {
  const c = CALL.call;
  const subject = callSubject();
  const here = !!c && !!c.here && CALL_LIVE.includes(c.phase);
  // Videoanruf hier – bzw. ich frage, ob wir zu Video wechseln: dann schon mit der Vorschau.
  const videoHere = here && !c.group && MeshCallUpgrade.wantsVideo(c);
  const group = c ? !!c.group : CALL.pending.group;
  const groupVideo = here && c.video && group && c.phase !== 'incoming';
  const layer = h('div', { class: `call-layer${videoHere ? ' video' : ''}${group ? ' group' : ''}${groupVideo ? ' group-video' : ''}`, id: 'call-layer', role: 'dialog', 'aria-label': subject.name });
  const head = h(
    'div',
    { class: 'call-head' },
    groupVideo ? callHeadWho(c, subject) : null,
    // Anrufe über eine Bridge sind nicht Ende-zu-Ende-verschlüsselt: Der Ton wird auf der eigenen Bridge umgewandelt.
    netCallLabel()
      ? h('div', { class: 'call-lock net' }, icon('bridge'), h('span', {}, t('call_net_bridge')))
      : h('div', { class: 'call-lock' }, icon('lock'), h('span', {}, t('call_e2e'))),
    c && c.phase !== 'ended' ? h('button', { class: 'call-icon-btn', title: t('call_minimize'), onclick: minimizeCall }, callIcon('minimize')) : null,
  );
  layer.append(head, callStage(c, subject, here, videoHere), h('div', { class: 'call-controls' }, callControls(c)));
  if (MeshCallUpgrade.requestShown(c, canUse('videoSwitch'))) layer.append(videoRequestCard(c, subject));
  else if (c?.held && c.phase !== 'ended') layer.append(heldCard());
  return layer;
}

/** Das Handy hält den Anruf (dort läuft ein anderes Gespräch): „Fortsetzen“ hält dafür das andere an. */
function heldCard() {
  return h(
    'div',
    { class: 'call-vreq held', role: 'status' },
    h('span', { class: 'call-vreq-icon' }, icon('pause')),
    h('div', { class: 'call-vreq-text' }, t('call_held_hint')),
    h('div', { class: 'call-vreq-btns' }, h('button', { class: 'accept', onclick: () => callRpc('callResume') }, t('call_resume'))),
  );
}

/** Gruppen-Videoanruf: Name und Stand oben links in der Kopfzeile (wie in der App) – die Höhe bleibt den Kacheln. */
function callHeadWho(c, subject) {
  const via = viaText(c) ? ` · ${viaText(c)}` : '';
  return h(
    'div',
    { class: 'call-head-who' },
    avatar(subject.avatar, 36, subject.name, subject.colorKey, true),
    h('div', {}, h('b', {}, subject.name), h('span', {}, h('span', { class: 'call-status-text' }, callStatusText(c)), via)),
  );
}

/** Profilbild mit pulsierendem Ring, solange es klingelt, und Ring beim Sprechen. */
function callHero(c, subject, size = 160) {
  const ringing = !c || ['calling', 'ringing', 'incoming'].includes(c.phase);
  const status = c ? callStatusText(c) : t('call_connecting');
  const sub = [];
  if (c?.group && c.video && c.phase === 'incoming') sub.push(t('call_group_video'));
  if (c && c.phase !== 'ended' && c.phase !== 'incoming' && !c.here) sub.push(elsewhereText(c));
  else if (viaText(c)) sub.push(viaText(c));
  else if (!c && CALL.pending?.netLabel) sub.push(t('call_via', { transport: CALL.pending.netLabel }));
  let notice = c && c.video && !c.group && c.here && videoBlocked(c) && c.phase !== 'ended' ? t('call_bluetooth') : null;
  if (MeshCallUpgrade.waiting(c) && c.here) notice = t('call_video_waiting', { name: subject.name });
  return h(
    'div',
    { class: 'call-hero' },
    h('h2', { class: 'call-name' }, subject.name),
    h('div', { class: 'call-status call-status-text' }, status),
    sub.length ? h('div', { class: 'call-sub' }, sub.join(' · ')) : null,
    notice ? h('div', { class: 'call-notice' }, notice) : null,
    h('div', { class: `call-avatar${ringing ? ' pulse' : ''}`, 'data-call-key': !subject.group && c?.peerKey ? c.peerKey : null, style: { width: `${size + 40}px`, height: `${size + 40}px` } }, avatar(subject.avatar, size, subject.name, subject.colorKey, subject.group)),
  );
}

function callStage(c, subject, here, videoHere) {
  const stage = h('div', { class: 'call-stage' });
  if (c?.group && c.phase !== 'incoming') {
    stage.append(here && c.video ? groupVideoStage(c, subject) : groupStage(c, subject));
    return stage;
  }
  if (!videoHere) {
    stage.append(callHero(c, subject));
    return stage;
  }
  // Videoanruf hier: Bild der Gegenseite, solange es läuft – sonst Profilbild mit Hinweis.
  if (!CALL.canvas) CALL.canvas = h('canvas', { class: 'call-remote' });
  if (c.peerKey) CALL.video?.attachCanvas(c.peerKey, CALL.canvas);
  const info = h('div', { class: 'call-video-info' }, h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c)));
  const placeholder = callHero(c, subject, 120);
  placeholder.classList.add('call-placeholder');
  const remoteNote = c.video && c.phase === 'connected' && !c.remoteCamera ? h('div', { class: 'call-notice' }, t(c.remotePaused ? 'call_remote_paused' : 'call_remote_camera_off')) : null;
  if (remoteNote) placeholder.append(remoteNote);
  // Ohne geteilten Bildschirm kein Hinweis – leere Plätze heraus, append machte aus null sonst den Text „null“.
  stage.append(...[CALL.canvas, placeholder, info, preview('call-preview'), CALL.screen?.stream ? screenPill() : null].filter(Boolean));
  renderCallVideo(stage);
  return stage;
}

/** Eigene Kamera als Vorschau (gespiegelt): ein Element für die Ecke im 1:1-Anruf und die eigene Kachel. */
function preview(cls) {
  if (!CALL.preview) CALL.preview = h('video', { autoplay: true, muted: true, playsinline: true });
  CALL.preview.className = cls;
  CALL.preview.hidden = false;
  const stream = CALL.video?.sender.stream || null;
  if (CALL.preview.srcObject !== stream) CALL.preview.srcObject = stream;
  return CALL.preview;
}

/** Hinweis, solange der eigene Bildschirm geteilt wird, mit „Teilen beenden“ (ScreenSharingPill der App). */
function screenPill() {
  return h('div', { class: 'call-screen-pill', role: 'status' }, callIcon('screen'), h('span', {}, t('call_screen_sharing')), h('button', { onclick: () => stopScreenShare() }, t('call_screen_stop')));
}

/** Bilder bzw. Platzhalter und die eigene Vorschau umschalten, ohne alles neu zu bauen. */
function renderCallVideo(stage = document.querySelector('#call-layer .call-stage')) {
  const c = CALL.call;
  const v = CALL.video;
  if (!stage || !c || !v) return;
  const stream = v.sender.stream || null;
  if (CALL.preview && CALL.preview.srcObject !== stream) CALL.preview.srcObject = stream;
  const sharing = !!CALL.screen?.stream;
  if (c.group) {
    // Spotlight vorbei (Person weg, Kamera aus, Teilen beendet): zurück ins Raster.
    if (checkSpotlight(c)) {
      renderCall();
      return;
    }
    for (const tile of stage.querySelectorAll('.call-vtile')) {
      const key = tile.dataset.callKey;
      if (key === 'me') tile.classList.toggle('has-video', !!stream && !sharing);
      else tile.classList.toggle('has-video', !!c.participants?.find((p) => p.key === key)?.camera && !!v.receiver(key)?.remote);
    }
    return;
  }
  if (!CALL.canvas) return;
  const remote = !!v.receiver(c.peerKey)?.remote && !!c.remoteCamera;
  CALL.canvas.hidden = !remote;
  stage.querySelector('.call-placeholder')?.toggleAttribute('hidden', remote);
  stage.querySelector('.call-video-info')?.toggleAttribute('hidden', !remote);
  if (CALL.preview) CALL.preview.hidden = !stream || sharing;
}

function groupStage(c, subject) {
  const me = S.profile;
  const tiles = [
    h(
      'div',
      { class: 'call-tile me', 'data-call-key': 'me' },
      h('div', { class: 'call-tile-avatar' }, avatar(me?.avatarId, 88, me?.name, me?.key)),
      h('div', { class: 'call-tile-name' }, t('you')),
      h('div', { class: 'call-tile-state' }, c.muted ? [callIcon('micOff'), t('call_muted')] : c.here ? '' : elsewhereText(c)),
    ),
    ...(c.participants || []).map((p) =>
      h(
        'div',
        { class: `call-tile${CALL_GONE.includes(p.state) ? ' gone' : ''}`, 'data-call-key': p.key, 'data-state': p.state },
        h('div', { class: `call-tile-avatar${CALL_WAITING.includes(p.state) ? ' pulse' : ''}` }, avatar(p.avatar, 88, p.name, p.key)),
        h('div', { class: 'call-tile-name' }, p.name || '…'),
        h('div', { class: 'call-tile-state' }, participantState(p)),
      ),
    ),
  ];
  const where = c.phase !== 'ended' && !c.here ? elsewhereText(c) : viaText(c);
  const sub = [c.video ? t('call_group_video') : null, where].filter(Boolean).join(' · ');
  return h(
    'div',
    { class: 'call-group' },
    h('div', { class: 'call-group-head' }, avatar(subject.avatar, 44, subject.name, subject.colorKey, true), h('div', {}, h('h2', { class: 'call-name' }, subject.name), h('div', { class: 'call-status call-status-text' }, callStatusText(c)), sub ? h('div', { class: 'call-sub' }, sub) : null)),
    h('div', { class: `call-grid n${Math.min(tiles.length, 8)}` }, tiles),
  );
}

/**
 * Gruppen-Videoanruf hier (wie GroupVideoScreen in der App): Kachel je Teilnehmer, ich zuerst, dann
 * wer drin ist, je zwei pro Reihe. Wessen Bild kommt, dessen Kachel zeigt es, sonst Profilbild;
 * unten links Name und Stumm-Symbol, beim Sprechen ein Ring. Wer noch klingelt oder verbindet,
 * steht klein darunter.
 */
function groupVideoStage(c, subject) {
  const people = c.participants || [];
  const inCall = people.filter((p) => p.state === 'joined' || p.state === 'reconnecting');
  const waiting = people.filter((p) => CALL_WAITING.includes(p.state));
  checkSpotlight(c);
  // Zu zweit (ich und eine Person) zeigt das Raster ohnehin beide groß – Spotlight erst ab drei Kacheln.
  const tiles = [selfTile(c), ...inCall.map((p) => peerTile(p, inCall.length >= 2))];
  const spot = CALL.spotlight ? tiles.find((tile) => tile.dataset.callKey === CALL.spotlight) : null;
  const notes = [];
  if (CALL.screen?.stream) notes.push(screenPill());
  if (videoBlocked(c) && c.phase !== 'ended') notes.push(h('div', { class: 'call-notice' }, t('call_bluetooth')));
  // Name und Stand stehen in der Kopfzeile (callHeadWho).
  const stage = h(
    'div',
    { class: 'call-group video', 'aria-label': subject.name },
    notes.length ? h('div', { class: 'call-vnotes' }, notes) : null,
    spot
      ? h('div', { class: 'call-spot' }, h('div', { class: 'call-spot-main' }, spot), h('div', { class: 'call-spot-strip' }, tiles.filter((tile) => tile !== spot)))
      : h('div', { class: 'call-vgrid-box' }, h('div', { class: `call-vgrid n${Math.min(tiles.length, 4)}` }, tiles)),
    waiting.length
      ? h(
          'div',
          { class: 'call-waiting' },
          waiting.map((p) => h('div', { class: 'call-waiting-item', 'data-call-key': p.key, title: participantState(p) }, h('div', { class: 'call-waiting-avatar pulse' }, avatar(p.avatar, 36, p.name, p.key)), h('span', {}, p.name || '…'))),
        )
      : null,
  );
  return stage;
}

/**
 * Spotlight im Gruppen-Videoanruf (nur in der eigenen Ansicht): eine Person bzw. ihr geteilter Bildschirm groß, die anderen
 * klein daneben. Er endet, wenn sie geht, ihre Kamera ausschaltet oder ihr Teilen endet (wer gerade teilt, als er groß
 * geholt wurde bzw. wird, kommt beim Ende des Teilens zurück ins Raster). Liefert true, wenn er eben geendet hat.
 */
function checkSpotlight(c) {
  const key = CALL.spotlight;
  if (!key) return false;
  const inCall = (c.participants || []).filter((x) => x.state === 'joined' || x.state === 'reconnecting');
  const p = inCall.find((x) => x.key === key);
  const shares = !!CALL.video?.receiver(key)?.remote?.screen;
  if (inCall.length < 2 || !p || !p.camera || (CALL.spotlightShared && !shares)) {
    CALL.spotlight = null;
    CALL.spotlightShared = false;
    return true;
  }
  if (shares) CALL.spotlightShared = true;
  return false;
}

/** Kachel antippen: groß holen bzw. zurück ins Raster. */
function toggleSpotlight(key) {
  CALL.spotlight = CALL.spotlight === key ? null : key;
  CALL.spotlightShared = false;
  renderCall();
}

/** Eigene Kachel: Kamera (gespiegelt), beim Teilen das Bildschirm-Symbol, sonst das Profilbild. */
function selfTile(c) {
  const me = S.profile;
  const sharing = !!CALL.screen?.stream;
  const camera = !sharing && !!CALL.video?.sender.stream;
  return h(
    'div',
    { class: `call-vtile me${camera ? ' has-video' : ''}${sharing ? ' sharing' : ''}`, 'data-call-key': 'me' },
    preview('call-vtile-video self'),
    h('div', { class: 'call-vtile-avatar' }, avatar(me?.avatarId, 96, me?.name, me?.key)),
    sharing ? h('div', { class: 'call-vtile-screen', title: t('call_screen_sharing') }, callIcon('screen')) : null,
    tileLabel(t('you'), c.muted, null),
  );
}

/** Kachel eines Teilnehmers; seine Zeichenfläche bleibt über den Neuaufbau erhalten. [spotlightable]: ab drei Kacheln. */
function peerTile(p, spotlightable) {
  let canvas = CALL.tiles.get(p.key);
  if (!canvas) {
    canvas = h('canvas', { class: 'call-vtile-video' });
    CALL.tiles.set(p.key, canvas);
  }
  CALL.video?.attachCanvas(p.key, canvas);
  const video = !!p.camera && !!CALL.video?.receiver(p.key)?.remote;
  const spotlit = CALL.spotlight === p.key;
  const clickable = !!p.camera && spotlightable;
  return h(
    'div',
    {
      class: `call-vtile${video ? ' has-video' : ''}${clickable ? ' clickable' : ''}${spotlit ? ' spotlit' : ''}`,
      'data-call-key': p.key,
      'data-state': p.state,
      title: clickable ? t(spotlit ? 'call_spotlight_off' : 'call_spotlight') : null,
      onclick: clickable ? () => toggleSpotlight(p.key) : null,
    },
    canvas,
    h('div', { class: 'call-vtile-avatar' }, avatar(p.avatar, 96, p.name, p.key)),
    tileLabel(p.name || '…', false, p.state === 'reconnecting' || p.held ? participantState(p) : null),
  );
}

function tileLabel(name, muted, state) {
  return h('div', { class: 'call-vtile-label' }, muted ? callIcon('micOff') : null, h('span', {}, state ? `${name} · ${state}` : name));
}

function callControls(c) {
  if (!c) return [callControl('callEnd', t('call_hang_up'), hangUp, 'end')];
  if (c.phase === 'ended') return [];
  if (c.phase === 'incoming') {
    const answered = CALL.answered === c.id;
    const out = [callControl('callEnd', t('call_decline'), declineCall, 'decline', answered)];
    if (c.video) out.push(callControl('call', t('call_accept_audio'), () => acceptCall(false), 'audio-only', answered));
    out.push(callControl(c.video ? 'video' : 'call', t('call_accept'), () => acceptCall(true), 'accept', answered));
    return out;
  }
  if (!c.here) {
    return [callControl('computer', t('call_take'), takeCall, 'take', CALL.busy), callControl('callEnd', c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'end')];
  }
  const out = [callControl(c.muted ? 'micOff' : 'mic', c.muted ? t('call_muted') : t('call_microphone'), toggleMute, c.muted ? 'on' : '')];
  const switchButton = MeshCallUpgrade.videoButton(c, canUse('videoSwitch'));
  if (switchButton) out.push(videoSwitchControl(switchButton));
  if (c.video) {
    // Beim Teilen zeigt der Kamera-Knopf, ob danach die Kamera wieder angeht.
    const sharing = !!CALL.screen?.stream;
    const camera = sharing ? CALL.screen.camera : c.cameraOn;
    out.push(callControl(camera ? 'video' : 'videoOff', t('call_camera'), toggleCamera, camera ? 'camera' : 'camera on', videoBlocked(c)));
    out.push(callControl(sharing ? 'stopScreen' : 'screen', t(sharing ? 'call_screen_stop' : 'call_screen_share'), toggleScreenShare, sharing ? 'screen on' : 'screen', !sharing && (!canShareScreen(c) || !!CALL.screen)));
  }
  out.push(callControl('phone', t('call_to_phone'), transferCall));
  out.push(callControl('callEnd', c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'end'));
  return h('div', { class: 'call-pill' }, out);
}

/** Schmale Leiste oben: Anruf läuft (hier oder auf dem Handy), klingelt oder ist verkleinert. */
function callBar() {
  const c = CALL.call;
  const subject = callSubject();
  const pill = (label, onClick, cls = '', name = null, disabled = false) => h('button', { class: `call-bar-btn ${cls}`.trim(), title: label, disabled, onclick: (e) => { e.stopPropagation(); onClick(); } }, name ? callIcon(name) : null, h('span', {}, label));
  const round = (name, label, onClick, cls = '') => h('button', { class: `call-bar-icon ${cls}`.trim(), title: label, 'aria-label': label, onclick: (e) => { e.stopPropagation(); onClick(); } }, callIcon(name));
  let text;
  let actions;
  if (c.phase === 'incoming') {
    text = [h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c))];
    const answered = CALL.answered === c.id;
    actions = [pill(t('call_decline'), declineCall, 'danger', 'callEnd', answered), pill(t('call_accept'), () => acceptCall(true), 'accept', c.video ? 'video' : 'call', answered)];
  } else if (MeshCallUpgrade.requestShown(c, canUse('videoSwitch'))) {
    text = [h('b', {}, subject.name), h('span', {}, t('call_video_request_short'))];
    actions = [pill(t('call_video_decline'), () => answerVideoSwitch(false), 'danger', 'videoOff'), pill(t('call_video_accept'), () => answerVideoSwitch(true), 'accept', 'video')];
  } else if (!c.here && c.phase !== 'ended') {
    text = [h('b', {}, elsewhereText(c)), h('span', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c))];
    actions = [pill(t('call_take'), takeCall, '', 'computer', CALL.busy), pill(c.group ? t('call_leave') : t('call_hang_up'), hangUp, 'danger', 'callEnd')];
  } else {
    text = [h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c)), c.muted ? h('span', { class: 'call-bar-muted' }, callIcon('micOff'), t('call_muted')) : null];
    actions = c.phase === 'ended' ? [] : [round(c.muted ? 'micOff' : 'mic', c.muted ? t('call_muted') : t('call_microphone'), toggleMute, c.muted ? 'on' : ''), pill(t('call_back'), expandCall, '', 'expand'), round('callEnd', t('call_hang_up'), hangUp, 'danger')];
  }
  return h(
    'div',
    { class: `call-bar${c.phase === 'incoming' ? ' ringing' : ''}`, id: 'call-bar', role: 'status', title: t('call_back'), onclick: expandCall },
    h('span', { class: 'call-bar-dot' }),
    h('div', { class: 'call-bar-text' }, text),
    h('div', { class: 'call-bar-actions' }, actions),
  );
}

// ------------------------------------------------------------------ Chatkopf und Gruppen

/** Anrufknöpfe für den Chatkopf: 1:1 Video und Sprache, in Gruppen einer mit Auswahl (groupCallDialog). */
function callButtons(chat) {
  // Broadcast-Listen: keine Anrufe. Netz-Chats (über eine Bridge): nur Sprache, wenn das Handy sie anrufbar meldet.
  if (!chat || chat.broadcast) return [];
  if (chat.network) return netCallButtons(chat);
  // Gruppenanrufe aus (Stufe 56, nur Admins schalten es um – in Ankündigungsgruppen zunächst aus): gar kein Knopf, auch für Admins.
  if (groupCallsOff(chat)) return [];
  // App auf dem Handy zu alt für Anrufe am Computer: Knöpfe gesperrt, mit Erklärung im Tooltip.
  if (S.app?.connected && !canUse('calls')) {
    const locked = (name, label) => h('button', { class: 'icon-btn', title: lockTitle('calls', label), disabled: true }, callIcon(name));
    return chat.group ? [locked('call', t('call_start_group'))] : [locked('video', t('call_start_video')), locked('call', t('call_start_voice'))];
  }
  if (!callsAvailable()) return [];
  const blocked = !!chat.blocked || (chat.group && chat.active === false);
  const disabled = callBusy() || blocked;
  const title = (label) => (callBusy() ? t('call_busy') : label);
  const btn = (name, label, onClick) => h('button', { class: 'icon-btn', title: title(label), disabled, onclick: onClick }, callIcon(name));
  return chat.group ? [btn('call', t('call_start_group'), () => groupCallDialog(chat))] : [btn('video', t('call_start_video'), () => startCall(chat, true)), btn('call', t('call_start_voice'), () => startCall(chat, false))];
}

/**
 * Netz-Einzelchat (WhatsApp über die eigene Bridge, Stufe 25): ein Knopf für einen Sprachanruf, wenn das Handy den Chat als
 * anrufbar meldet (canCall). Ältere Handys schicken canCall nicht – dann wie bisher keine Knöpfe.
 */
function netCallButtons(chat) {
  if (!netCallable(chat)) return [];
  const network = chat.netLabel || chat.network;
  const btn = (name, label, video) =>
    h('button', { class: 'icon-btn', title: callBusy() ? t('call_busy') : label, disabled: callBusy(), onclick: () => startCall(chat, video) }, callIcon(name));
  // Video nur, wo die Bridge es für den Chat anbietet (canVideo, ohne neue Stufe – ältere Handys schicken es nicht).
  const out = chat.canVideo === true ? [btn('video', t('call_start_net_video', { network }), true)] : [];
  out.push(btn('call', t('call_start_net', { network }), false));
  return out;
}

/** MeshUp-Gruppe mit Gruppenanrufen aus (callsOff an „chats“, Stufe 56)? Ältere Handys schicken es nicht – dann nein. */
function groupCallsOff(chat) {
  return !!chat?.group && !chat.network && chat.callsOff === true;
}

/** Lässt sich der Netz-Chat bzw. Anruf-Eintrag [x] von hier anrufen (canCall vom Handy, Stufe 25)? */
function netCallable(x) {
  return !!x && !x.group && x.canCall === true && canUse('netCalls') && callsAvailable();
}

/** Hinweis im Gruppenchat: Hier läuft ein Gruppenanruf – beitreten. */
function joinBanner(chat) {
  const gc = chat?.group ? chat.groupCall : null;
  if (!gc || !callsAvailable() || CALL.call?.id === gc.id) return null;
  return h(
    'div',
    { class: 'call-join' },
    h('span', { class: 'call-join-icon' }, callIcon(gc.video ? 'video' : 'call')),
    h('div', { class: 'call-join-text' }, h('b', {}, t(gc.video ? 'call_group_video_running' : 'call_group_running')), h('span', {}, t('call_participants', { count: gc.count || 0 }))),
    h('button', { class: 'call-join-btn', disabled: callBusy(), title: callBusy() ? t('call_busy') : t('call_join'), onclick: () => joinCall(chat) }, t('call_join')),
  );
}

/** Knöpfe und Hinweis im geöffneten Chat auffrischen (Anrufstand, Chats oder Verbindung geändert). */
function refreshCallHead() {
  const chat = currentChat();
  document.getElementById('call-btns')?.replaceChildren(...callButtons(chat));
  const slot = document.getElementById('call-join');
  if (slot) slot.replaceChildren(...[joinBanner(chat)].filter(Boolean));
}

window.meshup.onCallMedia(onCallMedia);
window.meshup.onScreenPick(pickScreenSource);
// Am Computer gleich anhängen (im Browser, sobald nachgeladen – callMediaReady).
callMediaReady();
