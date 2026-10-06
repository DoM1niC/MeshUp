'use strict';
/* global api, S, h, setChildren, icon, t, toast, errorText, closeFloating, KIND, loadMedia, bytes, duration, renderComposer, renderMessages, fmtTime, senderOf, overlayRoot, MeshVoiceWave,
   videoTransfer, viewerVideo, leaveViewerVideo, toggleViewerVideo, videoEscape, MeshVoiceLimits, currentChat, MeshMusicInfo, MeshMotion, setImageSource,
   MeshEmoticons, MeshImageFile */

/*
 * Medien am Computer: Fotos, Videos und Dateien senden (Auswahl, Ziehen & Ablegen, Einfügen aus der
 * Zwischenablage), Sprachnachrichten aufnehmen, Dateien vom Handy öffnen und speichern, Bilder
 * kopieren und die Vollbildansicht. Übertragen wird im Hauptprozess (src/main/files.js).
 */

const QUALITIES = MeshImageFile.QUALITIES;
const MAX_ATTACH = 30;

const isVideo = (mime) => /^video\//.test(mime || '');

/** Anhang vor dem Senden: lokale Datei (token) oder Bytes (z. B. Bild aus der Zwischenablage). */
function attachment(file, asDocument = false) {
  return { ...file, as: MeshImageFile.attachmentKind(file.mime, asDocument), caption: '' };
}

/** Dateien aus einem Drop- oder Einfügen-Ereignis: mit Pfad über den Hauptprozess, sonst als Bytes. */
async function fromFileList(list) {
  const withPath = [];
  const out = [];
  for (const f of Array.from(list || []).slice(0, MAX_ATTACH)) {
    const p = api.pathOf(f);
    if (p) {
      withPath.push(p);
    } else {
      const data = new Uint8Array(await f.arrayBuffer());
      const name = f.name || `${t('pasted_image')}.${(f.type.split('/')[1] || 'png').replace('jpeg', 'jpg')}`;
      out.push({ bytes: data, name, size: data.length, mime: f.type || 'application/octet-stream', url: URL.createObjectURL(f) });
    }
  }
  if (withPath.length) out.unshift(...(await api.registerPaths(withPath)));
  return out;
}

/** Einfügen (Strg+V) im Eingabefeld: Bilder und kopierte Dateien werden zu Anhängen. */
async function onPaste(e) {
  if (!S.open || !S.app.connected) return;
  const items = e.clipboardData?.files;
  if (items && items.length) {
    e.preventDefault();
    const files = await fromFileList(items);
    if (files.length) openSendDialog(files.map((f) => attachment(f)));
    return;
  }
  // Im Dateimanager kopierte Dateien liefert Chromium nicht immer mit – dann selbst nachsehen. Dabei liegt oft nur der Pfad
  // als Text bzw. als file://-Adresse in der Zwischenablage: Den lesen darf der Browser nicht, die Desktop-App schon.
  const text = e.clipboardData?.getData('text/plain') || '';
  const copied = copiedFilePaths(e.clipboardData?.getData('text/uri-list') || '', text);
  if (text && !copied) return;
  e.preventDefault();
  const input = e.target;
  try {
    const clip = await api.clipboardFiles();
    if (clip.files?.length) {
      openSendDialog(clip.files.map((f) => attachment(f)));
    } else if (clip.image) {
      const data = new Uint8Array(clip.image);
      const blob = new Blob([data], { type: 'image/png' });
      openSendDialog([attachment({ bytes: data, name: `${t('pasted_image')}.png`, size: data.length, mime: 'image/png', url: URL.createObjectURL(blob) })]);
    } else if (copied) {
      toast(t(S.app?.web ? 'paste_files_browser' : 'paste_files_failed'));
      // Ein Pfad als Text (etwa aus dem Terminal kopiert) bleibt einfügbar; eine file://-Liste aus dem Dateimanager nicht.
      if (copied === 'text' && input?.isConnected) document.execCommand('insertText', false, text);
    }
  } catch (err) {
    toast(errorText(err));
  }
}

/**
 * Sieht die Zwischenablage nach kopierten Dateien aus (Dateimanager): 'uris' bei einer file://-Liste, 'text' bei Text aus
 * lauter Pfaden mit Dateiendung, sonst null.
 */
function copiedFilePaths(uriList, text) {
  const lines = (s) => s.split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));
  const uris = lines(uriList);
  if (uris.length && uris.every((u) => u.startsWith('file://'))) return 'uris';
  const paths = lines(text);
  if (paths.length && paths.every((l) => /^(file:\/\/|\/)\S.*\.[A-Za-z0-9]{2,5}$/.test(l))) return 'text';
  return null;
}

/** Ziehen & Ablegen auf das Gespräch. */
function wireDrop(el) {
  let depth = 0;
  const hint = () => el.querySelector('.drop-hint');
  el.addEventListener('dragenter', (e) => {
    if (!S.open || !S.app.connected || !e.dataTransfer?.types?.includes('Files')) return;
    e.preventDefault();
    if (depth++ === 0 && !hint()) el.append(h('div', { class: 'drop-hint' }, h('div', {}, icon('attach'), t('drop_here'))));
  });
  el.addEventListener('dragover', (e) => {
    if (e.dataTransfer?.types?.includes('Files')) e.preventDefault();
  });
  el.addEventListener('dragleave', () => {
    if (--depth <= 0) {
      depth = 0;
      hint()?.remove();
    }
  });
  el.addEventListener('drop', async (e) => {
    depth = 0;
    hint()?.remove();
    if (!S.open || !e.dataTransfer?.files?.length) return;
    e.preventDefault();
    try {
      const files = await fromFileList(e.dataTransfer.files);
      if (files.length) openSendDialog(files.map((f) => attachment(f)));
    } catch (err) {
      toast(errorText(err));
    }
  });
}

async function pickAndSend(asDocument) {
  closeFloating();
  try {
    const files = await api.pickFiles({ media: !asDocument });
    if (files.length) openSendDialog(files.map((f) => attachment(f, asDocument)));
  } catch (err) {
    toast(errorText(err));
  }
}

function previewEl(item, big = false) {
  if (item.as === 'image' && item.url) return h('img', { src: item.url, alt: '', draggable: 'false' });
  if (item.as === 'video' && item.url) {
    const v = h('video', { src: item.url, muted: true, preload: 'metadata' });
    if (big) v.controls = true;
    return v;
  }
  const ext = (item.name.split('.').pop() || '').slice(0, 4).toUpperCase();
  // Tondatei: gleich anhören, die Dauer zeigt der Spieler.
  const audio = big && item.url && MeshMusicInfo.isAudio(item.mime, item.name) ? h('audio', { class: 'sd-audio', src: item.url, controls: true, preload: 'metadata' }) : null;
  return h(
    'div',
    { class: 'doc-preview' },
    h('div', { class: 'file-icon big' }, ext || t('file')),
    big ? h('div', { class: 'a-name' }, item.name) : null,
    big ? h('div', { class: 'a-sub' }, bytes(item.size || 0)) : null,
    audio,
  );
}

/**
 * Vorschau vor dem Senden wie bei WhatsApp: großes Bild, Bildunterschrift je Teil, Leiste mit allen
 * Teilen (hinzufügen, entfernen) und Qualität wie in der App. Mehrere Fotos/Videos werden ein Album.
 */
function openSendDialog(initial) {
  const chat = S.open;
  if (!chat) return;
  closeFloating();
  document.querySelector('.send-dialog')?.remove();
  const items = initial.slice(0, MAX_ATTACH);
  let index = 0;
  // Wie in der App: jedes Mal die Vorauswahl aus den Einstellungen des Handys – eine Wahl gilt nur für diesen Dialog
  // (früher merkte sich der Computer sie für die ganze Sitzung, nach einmal „Original“ ging jedes Bild als Datei).
  let quality = MeshImageFile.defaultQuality(S.profile);
  const replyTo = S.replyTo?.id || null;

  const stage = h('div', { class: 'sd-stage' });
  const caption = h('input', {
    class: 'sd-caption',
    type: 'text',
    placeholder: t('add_caption'),
    maxlength: '4000',
    oninput: (e) => {
      items[index].caption = e.target.value;
    },
    onkeydown: (e) => {
      if (e.key === 'Enter' && !e.isComposing) {
        e.preventDefault();
        submit();
      }
    },
  });
  // Emoticons wie „:)“ beim Tippen zu Emojis wie im Eingabefeld (emoticons.js, gleiche Einstellung); was beim Wechsel zu
  // einem anderen Teil bzw. beim Senden noch dasteht (etwa „:D“ am Ende), wird dann ersetzt (leave, submit).
  MeshEmoticons.attach(caption);
  const strip = h('div', { class: 'sd-strip' });
  const qualityRow = h('div', { class: 'sd-quality' });
  const sendBtn = h('button', { class: 'send', title: t('send'), onclick: () => submit() }, icon('send'));
  const counter = h('span', { class: 'sd-count' });
  const overlay = h(
    'div',
    { class: 'send-dialog', role: 'dialog' },
    h('div', { class: 'sd-head' }, h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => close() }, icon('close')), h('span', { class: 'sd-title' }, currentTitle())),
    stage,
    h('div', { class: 'sd-bottom' }, caption, qualityRow, h('div', { class: 'sd-row' }, strip, h('div', { class: 'sd-send' }, counter, sendBtn))),
  );

  function currentTitle() {
    return S.chats.find((c) => c.id === chat)?.title || '';
  }

  /** Bildunterschrift des gezeigten Teils abschließen (Emoticons am Ende ersetzen), bevor ein anderer Teil kommt. */
  function leave() {
    if (items[index]) items[index].caption = MeshEmoticons.finishField(caption);
  }

  function close() {
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
  }

  function onKey(e) {
    if (e.key === 'Escape') {
      e.stopPropagation();
      close();
    }
  }

  function render() {
    if (!items.length) return close();
    index = Math.min(index, items.length - 1);
    const item = items[index];
    stage.replaceChildren(previewEl(item, true));
    caption.value = item.caption || '';
    counter.textContent = items.length > 1 ? String(items.length) : '';
    const visual = items.some((it) => it.as !== 'file');
    qualityRow.replaceChildren(
      ...(visual
        ? [
            h('span', {}, t('quality')),
            ...QUALITIES.map((q) =>
              h('button', { class: q === quality ? 'on' : '', onclick: () => { quality = q; render(); } }, t(`quality_${q}`)),
            ),
          ]
        : []),
    );
    // Bei voller Auswahl ohne „+“ – setChildren lässt den leeren Platz weg (replaceChildren machte daraus „null“).
    setChildren(
      strip,
      ...items.map((it, i) =>
        h(
          'div',
          { class: `sd-thumb${i === index ? ' on' : ''}`, onclick: () => { if (i !== index) leave(); index = i; render(); } },
          previewEl(it),
          h('button', { class: 'sd-remove', title: t('remove'), onclick: (e) => { e.stopPropagation(); items.splice(i, 1); render(); } }, icon('close')),
        ),
      ),
      items.length < MAX_ATTACH
        ? h('button', { class: 'sd-add', title: t('add_more'), onclick: () => addMore() }, icon('add'))
        : null,
    );
    caption.focus();
  }

  async function addMore() {
    leave();
    try {
      const files = await api.pickFiles({ media: items.every((it) => it.as !== 'file') });
      for (const f of files) if (items.length < MAX_ATTACH) items.push(attachment(f, items.every((it) => it.as === 'file')));
      index = items.length - 1;
      render();
    } catch (err) {
      toast(errorText(err));
    }
  }

  async function submit() {
    if (!items.length) return;
    leave();
    const list = items.map((it) => ({ token: it.token, bytes: it.bytes, name: it.name, size: it.size, mime: it.mime, as: it.as, caption: (it.caption || '').trim() }));
    close();
    if (S.replyTo?.id === replyTo) S.replyTo = null;
    renderComposer();
    setSending(chat, { label: t('uploading'), progress: 0 });
    try {
      await api.sendMedia({ chat, items: list, quality, replyTo });
    } catch (err) {
      setSending(chat, null);
      toast(t('send_failed', { error: errorText(err) }));
    }
  }

  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  render();
}

// ------------------------------------------------------------------ Fortschritt beim Senden

/** Karte über der Eingabe wie in der App: was gerade gesendet wird, mit Fortschritt. */
function setSending(chat, value) {
  if (value) S.sending.set(chat, { ...S.sending.get(chat), ...value });
  else S.sending.delete(chat);
  if (chat === S.open) renderSendingCard();
}

/**
 * Die Karte blendet ein und am Ende wieder aus (motion.js). Solange sie steht, werden nur Text und Balken nachgezogen –
 * so gleitet der Balken (vorher wurde er bei jedem Schritt neu gebaut und sprang).
 */
function renderSendingCard() {
  const box = document.getElementById('sending-card');
  if (!box) return;
  const s = S.open && S.sending.get(S.open);
  if (!s) {
    MeshMotion.hide(box, () => box.replaceChildren());
    return;
  }
  const pct = Math.round((s.progress || 0) * 100);
  if (box.hidden || !box.querySelector('.sc-label')) {
    box.replaceChildren(h('div', { class: 'sc-text' }, h('span', { class: 'sc-label' }), h('span', { class: 'sc-pct' })), h('div', { class: 'wavy' }, h('i')));
  }
  box.querySelector('.sc-label').textContent = s.label || t('sending');
  box.querySelector('.sc-pct').textContent = `${pct} %`;
  box.querySelector('.wavy i').style.width = `${pct}%`;
  MeshMotion.show(box);
}

function onTransfer(ev) {
  if (ev.kind === 'upload' && ev.chat) {
    if (ev.done) setSending(ev.chat, { label: t('preparing'), progress: 0 });
    else if (ev.total > 0) setSending(ev.chat, { label: t('uploading'), progress: ev.sent / ev.total });
    return;
  }
  if (ev.kind === 'download' && ev.ref) {
    const key = refKey(ev.ref);
    if (ev.done) S.downloads.delete(key);
    else S.downloads.set(key, ev.total > 0 ? ev.received / ev.total : 0);
    for (const el of document.querySelectorAll(`[data-dl="${CSS.escape(key)}"]`)) el.style.width = `${Math.round((S.downloads.get(key) || 0) * 100)}%`;
    for (const el of document.querySelectorAll(`[data-dl-wrap="${CSS.escape(key)}"]`)) el.hidden = !S.downloads.has(key);
    // Ladekreis und Ladeanzeige der Videos (video.js).
    videoTransfer(ev);
  }
}

/** Fortschritt und Ergebnis vom Handy (Umkodieren, Album …). */
function onSendProgress(m) {
  if (m.done) {
    setSending(m.chat, null);
    if (m.error) toast(t('send_failed', { error: m.error }));
    return;
  }
  setSending(m.chat, { label: m.label, progress: m.progress });
}

const refKey = (ref) => (ref.message ? `m:${ref.message}` : `s:${ref.story}`);

// ------------------------------------------------------------------ Dateien vom Handy

/** Laufende Übertragung zum Computer als Balken im Element. */
function downloadBar(ref) {
  const key = refKey(ref);
  return h('div', { class: 'dl-bar', 'data-dl-wrap': key, hidden: !S.downloads.has(key) }, h('i', { 'data-dl': key, style: { width: `${Math.round((S.downloads.get(key) || 0) * 100)}%` } }));
}

async function openMessageFile(m) {
  try {
    await api.openFile({ message: m.id }, m.file?.name || 'file');
  } catch (err) {
    toast(errorText(err));
  }
}

async function saveMessageFile(m) {
  try {
    // Foto bzw. Sprachnachricht (Ogg/Opus, auch Funksprüche): dieselben Bytes wie zum Anzeigen bzw. Abspielen, benannt wie
    // beim Speichern in der App (ChatRepository.saveMedia). Im Browser lädt saveBytes als Blob herunter.
    if (m.kind === KIND.IMAGE || m.kind === KIND.VOICE) {
      const data = await mediaBytes(m.id, { message: m.id });
      const name = m.kind === KIND.VOICE ? `MeshUp_Sprachnachricht_${stamp(m.time)}.ogg` : `MeshUp_${stamp(m.time)}.jpg`;
      const saved = await api.saveBytes(data, name);
      if (saved) toast(t('saved_to', { path: saved }));
      return;
    }
    const saved = await api.saveFile({ message: m.id }, m.file?.name || 'file');
    if (saved) toast(t('saved_to', { path: saved }));
  } catch (err) {
    toast(errorText(err));
  }
}

/** Datei liegt beim Empfänger noch nicht auf dem Handy: dort laden lassen. */
async function fetchToPhone(m) {
  try {
    await api.rpc('download', { message: m.id });
    toast(t('downloading_on_phone'));
  } catch (err) {
    toast(errorText(err));
  }
}

function stamp(time) {
  const d = new Date(time || Date.now());
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

/** Bytes eines vom Handy geladenen Bildes (aus dem Zwischenspeicher der Oberfläche). */
async function mediaBytes(key, params) {
  await loadMedia(key, params);
  const blob = S.blobs.get(key);
  if (!blob) throw new Error(t('photo_unavailable'));
  return new Uint8Array(await blob.arrayBuffer());
}

async function copyImageMessage(m) {
  try {
    await api.copyImage(await mediaBytes(m.id, { message: m.id }));
    toast(t('image_copied'));
  } catch (err) {
    toast(errorText(err));
  }
}

/** Bild (Bytes eines beliebigen anzeigbaren Formats) als PNG – über eine Bitmap, ohne Netz und ohne die CSP zu berühren. */
async function pngBytes(bytes) {
  const bitmap = await createImageBitmap(new Blob([bytes]));
  try {
    const canvas = document.createElement('canvas');
    canvas.width = bitmap.width;
    canvas.height = bitmap.height;
    canvas.getContext('2d').drawImage(bitmap, 0, 0);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/png'));
    if (!blob) throw new Error(t('photo_unavailable'));
    return new Uint8Array(await blob.arrayBuffer());
  } finally {
    bitmap.close();
  }
}

/**
 * „Bild kopieren“ bei einem Foto als Datei (Qualität „Original“): die Datei selbst, sobald sie im Vollbild geladen ist
 * (fullLoaded), sonst das Vorschaubild vom Handy. Formate, die die Zwischenablage am Computer nicht nimmt (WebP, GIF …),
 * gehen als PNG.
 */
async function copyImageFileMessage(m, fullLoaded) {
  try {
    let bytes = null;
    let mime = 'image/jpeg';
    if (MeshImageFile.copySource(m.file, fullLoaded) === 'file') {
      bytes = await api.mediaBytes({ message: m.id }, m.file.name || 'image').catch(() => null);
      if (bytes) mime = m.file.mime;
    }
    if (!bytes) bytes = await mediaBytes(`${m.id}#thumb`, { message: m.id, thumb: true });
    await api.copyImage(MeshImageFile.needsPng(mime) ? await pngBytes(bytes) : bytes);
    toast(t('image_copied'));
  } catch (err) {
    toast(errorText(err));
  }
}

// ------------------------------------------------------------------ Vollbild

/** Fotos (auch als Datei, etwa in „Original“) und Videos des geöffneten Chats, chronologisch – zum Durchblättern. */
function galleryItems() {
  return S.msgs.filter((m) => !m.deleted && ((m.kind === KIND.IMAGE && m.image) || (m.kind === KIND.FILE && isVideo(m.file?.mime)) || MeshImageFile.showsAsImage(m)));
}

/**
 * Vollbild zum Durchblättern; Videos spielen darin mit derselben Leiste wie in der Blase (video.js) –
 * kommt eins aus der Blase, läuft es an derselben Stelle weiter und beim Schließen dort weiter.
 */
function openViewer(messageId, source = null) {
  closeFloating();
  document.querySelector('.viewer')?.closeViewer?.();
  document.querySelector('.viewer')?.remove();
  // source (gallery.js): eigene Liste zum Blättern – etwa „Medien, Links und Doks“ mit älteren, nicht geladenen Fotos –
  // und „Im Chat zeigen“.
  const items = source?.items || galleryItems;
  let list = items();
  // Nur das angetippte Medium: Fehlt es in der Liste, lieber nichts öffnen als ein anderes (früher das erste des Chats).
  let index = list.findIndex((m) => m.id === messageId);
  if (index < 0) return;
  const body = h('div', { class: 'v-body' });
  const info = h('div', { class: 'v-info' });
  const tools = h('div', { class: 'v-tools' });
  const prev = h('button', { class: 'v-nav prev', title: t('previous'), onclick: (e) => { e.stopPropagation(); go(-1); } }, icon('left'));
  const next = h('button', { class: 'v-nav next', title: t('next'), onclick: (e) => { e.stopPropagation(); go(1); } }, icon('right'));
  const overlay = h('div', { class: 'viewer', onclick: (e) => { if (e.target === overlay || e.target === body) close(); } }, h('div', { class: 'v-head' }, info, tools), body, prev, next);

  function close() {
    leaveViewerVideo(true);
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
  }
  overlay.closeViewer = close;

  function onKey(e) {
    const onSeekBar = !!e.target.closest?.('.vp-seek');
    // Escape verlässt erst das echte Vollbild eines Videos, dann die Ansicht.
    if (e.key === 'Escape') {
      if (!videoEscape()) close();
    } else if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && onSeekBar) {
      return; // auf der Leiste spulen die Pfeile
    } else if (e.key === 'ArrowLeft') {
      go(-1);
    } else if (e.key === 'ArrowRight') {
      go(1);
    } else if (!(e.key === ' ' && !e.target.closest?.('button') && toggleViewerVideo())) {
      return;
    }
    e.preventDefault();
    e.stopPropagation();
  }

  function go(d) {
    list = items();
    const at = list.findIndex((m) => m.id === current.id);
    const n = (at < 0 ? index : at) + d;
    if (n < 0 || n >= list.length) return;
    index = n;
    show();
  }

  let current = list[index];
  function show() {
    current = list[index];
    const m = current;
    // Weitergeblättert: ein Video von vorhin hält an (und geht zurück in seine Blase).
    leaveViewerVideo(false);
    prev.hidden = index === 0;
    next.hidden = index === list.length - 1;
    info.replaceChildren(h('b', {}, senderOf(m)), h('span', {}, fmtTime.format(m.time)));
    const save = h('button', { class: 'icon-btn', title: t('save_as'), onclick: () => saveMessageFile(m) }, icon('download'));
    const imageFile = MeshImageFile.showsAsImage(m);
    // Foto als Datei: kopiert wird die Datei, sobald das Vollbild sie geladen hat, vorher das Vorschaubild.
    const shown = imageFile ? viewerImageFile(m, () => current === m) : null;
    const copy = m.kind === KIND.IMAGE || imageFile
      ? h('button', { class: 'icon-btn', title: t('copy_image'), onclick: () => (imageFile ? copyImageFileMessage(m, shown.fullLoaded()) : copyImageMessage(m)) }, icon('copy'))
      : null;
    const inChat = source?.showInChat
      ? h('button', { class: 'icon-btn', title: t('show_in_chat'), onclick: () => { close(); source.showInChat(m); } }, icon('open'))
      : null;
    tools.replaceChildren(...[inChat, copy, save, h('button', { class: 'icon-btn', title: t('close'), onclick: close }, icon('close'))].filter(Boolean));
    if (m.kind === KIND.IMAGE) {
      const img = h('img', { alt: '' });
      body.replaceChildren(img);
      loadMedia(m.id, { message: m.id }).then((url) => { if (current === m) setImageSource(img, url); }).catch(() => body.replaceChildren(h('div', { class: 'v-msg' }, t('photo_unavailable'))));
    } else if (imageFile) {
      body.replaceChildren(shown.img);
    } else {
      body.replaceChildren(viewerVideo(m));
    }
  }

  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  show();
}

/**
 * Foto als Datei im Vollbild: sofort das Vorschaubild vom Handy, dann die Datei selbst in voller Größe (liegt sie noch
 * nicht auf dem Handy oder kann der Browser das Format nicht anzeigen, bleibt es beim Vorschaubild). still() sagt, ob
 * dieses Foto noch gezeigt wird. Liefert das Bild und fullLoaded() – zeigt es schon die Datei (für „Bild kopieren“)?
 */
function viewerImageFile(m, still) {
  // Durchsichtiges (PNG) auf Schachbrett statt auf dem abgedunkelten Chat dahinter.
  const img = h('img', { alt: '', class: 'v-checker' });
  let full = false;
  loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true })
    .then((url) => { if (still() && !full) setImageSource(img, url); })
    .catch(() => {});
  if (MeshImageFile.fullImage(m.file)) {
    api.mediaFile({ message: m.id }, m.file.name || 'image')
      .then(({ url }) => {
        if (!still()) return;
        full = true;
        setImageSource(img, url);
      })
      .catch(() => {});
  }
  return { img, fullLoaded: () => full };
}

/** Profilbild groß (Kontakt-, Gruppen- und Netz-Info) – in derselben Ansicht wie Fotos, ohne Blättern. */
function openAvatarViewer(avatarId, title) {
  const loading = loadAvatar(avatarId);
  if (!loading) return;
  closeFloating();
  document.querySelector('.viewer')?.closeViewer?.();
  document.querySelector('.viewer')?.remove();
  const img = h('img', { alt: '' });
  const body = h('div', { class: 'v-body' }, img);
  const onKey = (e) => {
    if (e.key !== 'Escape') return;
    e.preventDefault();
    e.stopPropagation();
    close();
  };
  const close = () => {
    overlay.remove();
    document.removeEventListener('keydown', onKey, true);
  };
  const tools = h('div', { class: 'v-tools' }, h('button', { class: 'icon-btn', title: t('close'), onclick: close }, icon('close')));
  const overlay = h(
    'div',
    { class: 'viewer', onclick: (e) => { if (e.target === overlay || e.target === body) close(); } },
    h('div', { class: 'v-head' }, h('div', { class: 'v-info' }, h('b', {}, title || '')), tools),
    body,
  );
  overlay.closeViewer = close;
  document.addEventListener('keydown', onKey, true);
  overlayRoot().append(overlay);
  loading.then((url) => { img.src = url; }).catch(() => body.replaceChildren(h('div', { class: 'v-msg' }, t('photo_unavailable'))));
}

// ------------------------------------------------------------------ Sprachnachrichten aufnehmen

/** So viele Live-Pegel hält die Anzeige vor (8 s; mehr passt nicht in die Leiste). */
const LIVE_LEVELS = 160;

/**
 * Aufnahme läuft: Leiste statt Eingabe mit Zeit, mitlaufender Wellenform, Abbrechen und Senden. Wie in der
 * App höchstens 30 Minuten, in anonymen Gruppen 3 (voicelimits.js) – 15 s vorher ein Hinweis, am Ende wird
 * gesendet.
 */
async function startRecording() {
  if (S.recording || !S.open) return;
  const chat = S.open;
  const limit = MeshVoiceLimits.forChat(!!currentChat()?.anonymous);
  let stream;
  try {
    // Ohne automatische Lautstärkeregelung, wie bei Anrufen: die Aufnahme bleibt so laut, wie gesprochen wird.
    stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: false } });
  } catch {
    toast(t('mic_denied'));
    return;
  }
  const ctx = new AudioContext();
  ctx.resume().catch(() => {});
  const analyser = ctx.createAnalyser();
  // Länger als ein Fenster von 50 ms (auch bei 96 kHz) – so entgeht der Spitze nichts.
  analyser.fftSize = 8192;
  ctx.createMediaStreamSource(stream).connect(analyser);
  const samples = new Float32Array(analyser.fftSize);
  const recorder = new MediaRecorder(stream, { mimeType: 'audio/webm;codecs=opus', audioBitsPerSecond: limit.bitrate, audioBitrateMode: limit.mode });
  const chunks = [];
  const started = performance.now();
  const rec = { chat, recorder, stream, ctx, started, limit, bytes: 0, warned: false, full: false, frames: [], live: [], liveAt: started, cancelled: false, replyTo: S.replyTo?.id || null };
  S.recording = rec;
  // Wie in der App: Die Gegenseite sieht „nimmt Sprachnachricht auf …“ (Signal läuft nach 6 s ab).
  const announce = () => api.rpc('typing', { chat, typing: true, recording: true }).catch(() => {});
  announce();
  rec.signal = setInterval(announce, 3000);
  recorder.ondataavailable = (e) => {
    if (!e.data.size) return;
    chunks.push(e.data);
    rec.bytes += e.data.size;
  };
  recorder.onstop = async () => {
    clearInterval(rec.timer);
    clearInterval(rec.signal);
    cancelAnimationFrame(rec.raf);
    api.rpc('typing', { chat, typing: false }).catch(() => {});
    stream.getTracks().forEach((tr) => tr.stop());
    ctx.close().catch(() => {});
    S.recording = null;
    renderComposer();
    if (rec.cancelled) return;
    const ms = Math.round(performance.now() - started);
    if (ms < 700) {
      toast(t('voice_too_short'));
      return;
    }
    const blob = new Blob(chunks, { type: 'audio/webm' });
    const data = new Uint8Array(await blob.arrayBuffer());
    setSending(chat, { label: t('sending_voice'), progress: 0.5 });
    try {
      // Wellenform aus der fertigen Aufnahme (genau wie in der App), sonst aus den Live-Pegeln.
      const wave = (await MeshVoiceWave.analyzeAudio(data.buffer.slice(0))) || MeshVoiceWave.fromFrames(rec.frames);
      await api.sendVoice({ chat, bytes: data, durationMs: Math.min(ms, limit.ms), waveform: MeshVoiceWave.toBase64(wave), replyTo: rec.replyTo });
      if (S.replyTo?.id === rec.replyTo) S.replyTo = null;
      renderComposer();
      if (rec.full) toast(t('voice_limit_sent'));
    } catch (err) {
      toast(t('send_failed', { error: errorText(err) }));
    } finally {
      setSending(chat, null);
    }
  };
  const perFrame = Math.min(samples.length, Math.round((ctx.sampleRate * MeshVoiceWave.FRAME_MS) / 1000));
  rec.timer = setInterval(() => {
    analyser.getFloatTimeDomainData(samples);
    // Spitze der letzten 50 ms.
    let peak = 0;
    for (let i = samples.length - perFrame; i < samples.length; i++) peak = Math.max(peak, Math.abs(samples[i]));
    rec.frames.push(peak);
    rec.live.push(MeshVoiceWave.liveLevel(peak));
    if (rec.live.length > LIVE_LEVELS) rec.live.shift();
    rec.liveAt = performance.now();
    const elapsed = performance.now() - started;
    const el = document.getElementById('rec-time');
    if (el) el.textContent = duration(elapsed);
    // Kurz vor dem Ende Bescheid sagen (wie die App), am Ende senden.
    const left = MeshVoiceLimits.warning(elapsed, limit);
    if (left && !rec.warned) {
      rec.warned = true;
      toast(t('voice_near_limit', { seconds: left, max: duration(limit.ms) }));
    }
    if (!rec.full && MeshVoiceLimits.reached(elapsed, rec.bytes, limit) && recorder.state !== 'inactive') {
      rec.full = true;
      recorder.stop();
    }
  }, MeshVoiceWave.FRAME_MS);
  const draw = () => {
    drawLiveWave(rec);
    rec.raf = requestAnimationFrame(draw);
  };
  rec.raf = requestAnimationFrame(draw);
  recorder.start(250);
  renderComposer();
}

/**
 * Mitlaufende Wellenform wie in der App: neuester Pegel rechts, zwischen zwei Messungen gleitet alles
 * weich nach links, ältere Balken blenden links aus.
 */
function drawLiveWave(rec) {
  const canvas = document.getElementById('rec-wave');
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  if (!width || !height) return;
  if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
  }
  const g = canvas.getContext('2d');
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, width, height);
  const color = getComputedStyle(canvas).color;
  const bar = 3;
  const slot = bar + 2;
  const shift = Math.min(1, (performance.now() - rec.liveAt) / MeshVoiceWave.FRAME_MS);
  const fade = width * 0.22;
  g.fillStyle = color;
  for (let k = 0; k < rec.live.length; k++) {
    const x = width - bar - (k + shift) * slot;
    if (x < -bar) break;
    const grow = k === 0 ? 0.45 + 0.55 * Math.min(1, shift * 3) : 1;
    const hgt = Math.max(bar, rec.live[rec.live.length - 1 - k] * height * grow);
    g.globalAlpha = x < fade ? Math.max(0, x / fade) * 0.85 + 0.15 : 1;
    g.beginPath();
    g.roundRect(x, (height - hgt) / 2, bar, hgt, bar / 2);
    g.fill();
  }
  g.globalAlpha = 1;
}

function stopRecording(cancel) {
  const rec = S.recording;
  if (!rec) return;
  rec.cancelled = !!cancel;
  if (rec.recorder.state !== 'inactive') rec.recorder.stop();
}

function recordingBar() {
  return h(
    'div',
    { class: 'compose-row recording' },
    h('button', { class: 'icon-btn', title: t('cancel'), onclick: () => stopRecording(true) }, icon('delete')),
    h('div', { class: 'rec-box' }, h('span', { class: 'rec-dot' }), h('span', { id: 'rec-time' }, '0:00'), h('canvas', { id: 'rec-wave', class: 'rec-wave' })),
    h('button', { class: 'send', title: t('send'), onclick: () => stopRecording(false) }, icon('send')),
  );
}
