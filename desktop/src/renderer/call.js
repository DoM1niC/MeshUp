'use strict';
/* global api, S, h, icon, t, toast, errorText, avatar, closeFloating, currentChat, MeshCallAudio, MeshCallTones, MeshVideoCall */

/*
 * Anrufe am Computer. Der Anruf läuft im CallManager des Handys (Signalisierung, Verbindung,
 * Verschlüsselung); der Computer ist nur Mikrofon, Lautsprecher, Kamera und Bildschirm. Das Handy
 * meldet den Stand mit dem Ereignis „call“; Ton und Bild gehen als „ca“/„cv“ hin und her
 * (callaudio.js, callvideo.js). Es klingelt auf Handy und Computer – wo angenommen wird, laufen
 * Ton und Bild, und das lässt sich während des Anrufs wechseln.
 *
 * Hier: Anrufknöpfe im Chatkopf, „Beitreten“ bei einem laufenden Gruppenanruf, die Anrufansicht
 * (ganzes Fenster oder schmale Leiste oben) und welche Geräte gerade laufen.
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
};

/** Phasen, in denen Ton (und Bild) laufen, wenn der Anruf hier ist. */
const CALL_LIVE = ['calling', 'ringing', 'connected', 'reconnecting'];
/** Teilnehmer, die nicht (mehr) dabei sind – abgeblendet, ihr Tonpuffer wird frei. */
const CALL_GONE = ['declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Zustände mit Text; das Handy kann weitere schicken, die bleiben dann ohne Text. */
const CALL_STATES = ['invited', 'ringing', 'connecting', 'reconnecting', 'declined', 'busy', 'noanswer', 'unreachable', 'left'];
/** Ab diesem mittleren Pegel (0 … 32768) „spricht gerade“; QUIET_LEVEL der App ist 330. */
const SPEAKING_LEVEL = 600;
const SPEAKING_HOLD_MS = 450;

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
  remoteCamera: false,
  /** Wer zuletzt laut war: Schlüssel (bzw. 'me') → performance.now(). */
  loud: new Map(),
  endTimer: null,
  ticker: null,
  canvas: null,
  preview: null,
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

/** Mikrofon und Lautsprecher schon vorbereiten – dann klappt es sofort, wenn das Handy umschaltet. */
async function claimAudio() {
  CALL.claiming = true;
  clearTimeout(CALL.claimTimer);
  CALL.claimTimer = setTimeout(() => {
    CALL.claiming = false;
    syncCallMedia();
  }, 15000);
  try {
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

/** Anruf aus dem Chatkopf: 1:1 als Sprach- oder Videoanruf, in Gruppen ein Gruppenanruf (nur Ton). */
async function startCall(chat, video) {
  if (!chat || callBusy() || !callsAvailable()) return;
  closeFloating();
  CALL.pending = { chat: chat.id, name: chat.title, avatar: chat.avatarId, colorKey: chat.group ? chat.id : chat.peerKey || chat.id, group: !!chat.group, video: !!video && !chat.group };
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
  if (await callRpc('callStart', { chat: chat.id, video: !!video && !chat.group })) {
    expectCall();
  } else {
    CALL.pending = null;
    releaseClaim();
  }
  renderCall();
  refreshCallHead();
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
  MeshCallAudio.setSending(false);
  MeshCallTones.set(null);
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

async function joinCall(chat) {
  if (!chat?.groupCall || callBusy()) return;
  CALL.pending = { chat: chat.id, name: chat.title, avatar: chat.avatarId, colorKey: chat.id, group: true, video: false, join: true };
  CALL.expanded = true;
  renderCall();
  refreshCallHead();
  await claimAudio();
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

// ------------------------------------------------------------------ Ereignisse vom Handy

/** Ereignisse „call“, „callKeyframe“, „callSlow“, „callVideoDrop“. */
function onCallMessage(m) {
  if (m.e === 'call') onCallUpdate(m.call || null);
  else if (m.e === 'callKeyframe') CALL.video?.requestKeyframe();
  else if (m.e === 'callSlow') CALL.video?.onRemoteSlow();
  else if (m.e === 'callVideoDrop') CALL.video?.onDropped();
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
    CALL.remoteCamera = false;
    if (CALL.expanded) document.activeElement?.blur?.();
  } else if (call && prev && call.phase !== 'ended' && (prev.here !== call.here || (prev.phase === 'incoming' && call.phase !== 'incoming'))) {
    // Gerät gewechselt bzw. angenommen: hier groß, auf dem Handy nur die Leiste.
    CALL.expanded = !!call.here;
  }
  if (call && call.elapsed != null && (call.phase === 'connected' || call.phase === 'reconnecting')) {
    // Abstand zum Empfang statt Uhrzeit des Handys; kleine Schwankungen nicht nachführen.
    const at = performance.now() - call.elapsed;
    if (CALL.connectedAt === null || Math.abs(at - CALL.connectedAt) > 1500) CALL.connectedAt = at;
  }
  // Teilnehmer, die nicht mehr dabei sind, brauchen keinen Puffer mehr.
  for (const p of prev?.participants || []) {
    const now = call?.participants?.find((x) => x.key === p.key);
    if (!now || CALL_GONE.includes(now.state)) MeshCallAudio.drop(p.key);
  }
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
  const live = !!c && CALL_LIVE.includes(c.phase);
  const here = live && !!c.here;
  if (here || CALL.claiming) MeshCallAudio.start().catch((e) => console.warn('Ton nicht verfügbar:', e?.message || e));
  else MeshCallAudio.stop();
  MeshCallAudio.setSending(here && (c.phase === 'connected' || c.phase === 'reconnecting') && !c.muted);
  let tone = null;
  if (c?.phase === 'incoming' && CALL.answered !== c.id) tone = 'ring';
  else if (here && c.phase === 'ringing') tone = 'ringback';
  else if (here && c.phase === 'reconnecting') tone = 'reconnect';
  MeshCallTones.set(tone);
  syncCallVideo(here ? c : null);
}

function syncCallVideo(c) {
  if (!c || !c.video || c.group) {
    if (CALL.video) {
      CALL.video.release();
      CALL.video = null;
    }
    CALL.remoteCamera = false;
    return;
  }
  if (!CALL.video) {
    CALL.video = new MeshVideoCall.VideoCall({
      sendFrame: (fragments) => api.callVideo(fragments),
      sendSignal: (type) => api.rpc('callSignal', { type }).catch(() => {}),
      onChange: () => renderCallVideo(),
      onError: onVideoError,
    });
    CALL.video.attachCanvas(CALL.canvas);
  }
  const v = CALL.video;
  // Kein Video über Bluetooth: Profil null (wie VideoProfile.forTransport in der App).
  v.setProfile(c.profile);
  v.setCamera(c.cameraOn && !videoBlocked(c));
  v.setSending(c.phase === 'connected' && c.cameraOn && !!c.profile);
  if (CALL.remoteCamera && !c.remoteCamera) v.remoteStopped();
  CALL.remoteCamera = !!c.remoteCamera;
}

function onVideoError(kind) {
  if (kind === 'receive') {
    toast(t('call_video_unavailable'));
    return;
  }
  toast(t(kind === 'camera' ? 'call_camera_unavailable' : 'call_video_unavailable'));
  // Ohne eigenes Bild weiter – das Handy meldet der Gegenseite „Kamera aus“.
  const c = CALL.call;
  if (c?.cameraOn) {
    c.cameraOn = false;
    syncCallMedia();
    renderCall();
    api.rpc('callCamera', { on: false }).catch(() => {});
  }
}

/** Ton und Bild vom Handy (main/call.js schickt sie als Bytes, ohne Umweg über JSON). */
function onCallMedia(kind, key, data) {
  if (kind === 'a') MeshCallAudio.receive(key, data);
  else if (kind === 'v') CALL.video?.receive(data);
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
      return t(c.video ? 'call_incoming_video' : 'call_incoming_voice');
    case 'connected':
      return CALL.connectedAt === null ? t('call_connected') : callDuration(performance.now() - CALL.connectedAt);
    case 'reconnecting':
      return t('call_reconnecting');
    default:
      return c.endReason || t('call_ended');
  }
}

/** Wo der Anruf gerade läuft, wenn nicht hier. */
function elsewhereText(c) {
  return c.device === 'desktop' ? t('call_on_other_computer') : t('call_on_phone');
}

function participantState(p) {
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
  const shown = !!document.getElementById('call-layer');
  document.getElementById('call-layer')?.remove();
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
  if (view !== 'full') CALL.video?.attachCanvas(null);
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
  const videoHere = here && c.video && !c.group;
  const group = c ? !!c.group : CALL.pending.group;
  const layer = h('div', { class: `call-layer${videoHere ? ' video' : ''}${group ? ' group' : ''}`, id: 'call-layer', role: 'dialog', 'aria-label': subject.name });
  const head = h(
    'div',
    { class: 'call-head' },
    h('div', { class: 'call-lock' }, icon('lock'), h('span', {}, t('call_e2e'))),
    c && c.phase !== 'ended' ? h('button', { class: 'call-icon-btn', title: t('call_minimize'), onclick: minimizeCall }, callIcon('minimize')) : null,
  );
  layer.append(head, callStage(c, subject, here, videoHere), h('div', { class: 'call-controls' }, callControls(c)));
  return layer;
}

/** Profilbild mit pulsierendem Ring, solange es klingelt, und Ring beim Sprechen. */
function callHero(c, subject, size = 160) {
  const ringing = !c || ['calling', 'ringing', 'incoming'].includes(c.phase);
  const status = c ? callStatusText(c) : t('call_connecting');
  const sub = [];
  if (c && c.phase !== 'ended' && c.phase !== 'incoming' && !c.here) sub.push(elsewhereText(c));
  else if (c?.transport && c.phase !== 'ended') sub.push(t('call_via', { transport: c.transport }));
  const notice = c && c.video && !c.group && c.here && videoBlocked(c) && c.phase !== 'ended' ? t('call_bluetooth') : null;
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
    stage.append(groupStage(c, subject));
    return stage;
  }
  if (!videoHere) {
    stage.append(callHero(c, subject));
    return stage;
  }
  // Videoanruf hier: Bild der Gegenseite, solange es läuft – sonst Profilbild mit Hinweis.
  if (!CALL.canvas) CALL.canvas = h('canvas', { class: 'call-remote' });
  if (!CALL.preview) CALL.preview = h('video', { class: 'call-preview', autoplay: true, muted: true, playsinline: true });
  CALL.video?.attachCanvas(CALL.canvas);
  const info = h('div', { class: 'call-video-info' }, h('b', {}, subject.name), h('span', { class: 'call-status-text' }, callStatusText(c)));
  const placeholder = callHero(c, subject, 120);
  placeholder.classList.add('call-placeholder');
  const remoteNote = c.phase === 'connected' && !c.remoteCamera ? h('div', { class: 'call-notice' }, t(c.remotePaused ? 'call_remote_paused' : 'call_remote_camera_off')) : null;
  if (remoteNote) placeholder.append(remoteNote);
  stage.append(CALL.canvas, placeholder, info, CALL.preview);
  renderCallVideo(stage);
  return stage;
}

/** Bild der Gegenseite bzw. Platzhalter und die eigene Vorschau umschalten, ohne alles neu zu bauen. */
function renderCallVideo(stage = document.querySelector('#call-layer .call-stage')) {
  if (!stage || !CALL.canvas) return;
  const v = CALL.video;
  const remote = !!v?.remote && !!CALL.call?.remoteCamera;
  CALL.canvas.hidden = !remote;
  stage.querySelector('.call-placeholder')?.toggleAttribute('hidden', remote);
  stage.querySelector('.call-video-info')?.toggleAttribute('hidden', !remote);
  const stream = v?.stream || null;
  if (CALL.preview.srcObject !== stream) CALL.preview.srcObject = stream;
  CALL.preview.hidden = !stream;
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
        h('div', { class: `call-tile-avatar${['invited', 'ringing', 'connecting'].includes(p.state) ? ' pulse' : ''}` }, avatar(p.avatar, 88, p.name, p.key)),
        h('div', { class: 'call-tile-name' }, p.name || '…'),
        h('div', { class: 'call-tile-state' }, participantState(p)),
      ),
    ),
  ];
  const sub = c.phase !== 'ended' && !c.here ? elsewhereText(c) : c.transport && c.phase !== 'ended' ? t('call_via', { transport: c.transport }) : null;
  return h(
    'div',
    { class: 'call-group' },
    h('div', { class: 'call-group-head' }, avatar(subject.avatar, 44, subject.name, subject.colorKey, true), h('div', {}, h('h2', { class: 'call-name' }, subject.name), h('div', { class: 'call-status call-status-text' }, callStatusText(c)), sub ? h('div', { class: 'call-sub' }, sub) : null)),
    h('div', { class: `call-grid n${Math.min(tiles.length, 8)}` }, tiles),
  );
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
  if (c.video && !c.group) out.push(callControl(c.cameraOn ? 'video' : 'videoOff', t('call_camera'), toggleCamera, c.cameraOn ? '' : 'on', videoBlocked(c)));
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

/** Anrufknöpfe für den Chatkopf: 1:1 Video und Sprache, in Gruppen ein Gruppenanruf. */
function callButtons(chat) {
  if (!chat || !callsAvailable()) return [];
  const blocked = !!chat.blocked || (chat.group && chat.active === false);
  const disabled = callBusy() || blocked;
  const title = (label) => (callBusy() ? t('call_busy') : label);
  const btn = (name, label, video) => h('button', { class: 'icon-btn', title: title(label), disabled, onclick: () => startCall(chat, video) }, callIcon(name));
  return chat.group ? [btn('call', t('call_start_group'), false)] : [btn('video', t('call_start_video'), true), btn('call', t('call_start_voice'), false)];
}

/** Hinweis im Gruppenchat: Hier läuft ein Gruppenanruf – beitreten. */
function joinBanner(chat) {
  const gc = chat?.group ? chat.groupCall : null;
  if (!gc || !callsAvailable() || CALL.call?.id === gc.id) return null;
  return h(
    'div',
    { class: 'call-join' },
    h('span', { class: 'call-join-icon' }, callIcon('call')),
    h('div', { class: 'call-join-text' }, h('b', {}, t('call_group_running')), h('span', {}, t('call_participants', { count: gc.count || 0 }))),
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
MeshCallAudio.onPacket((data) => api.callAudio(data));
MeshCallAudio.onLevels(onCallLevels);
