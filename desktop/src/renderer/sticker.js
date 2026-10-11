'use strict';
/* global api, S, h, icon, t, KIND, canUse, cachedMedia, cachedUrl, fetchMedia, loadMedia, lazyImage, b64ToBlob, MeshMediaLoad, MeshLazy,
   setImageSource, senderEl, noteHeadEl, reactionsEl, broadcastMark, statusTick, fmtTime, menuButton, toast, errorText, mediaBytesOf,
   MeshImageFile, MeshStickerPanel, MeshStickerEditor */

/*
 * Sticker im Chat wie in der App (Stufe 35, phonecompat.js): ohne Blase, gut 160 px groß und durchsichtig auf dem Hintergrund
 * des Chats, darunter Uhrzeit und Haken als kleine Pille. Statische und animierte WebP zeigt ein <img> (animierte laufen von
 * selbst), Lottie spielt lottie-web ab (stickerpanel.js) – bis dahin das Standbild vom Handy. Ein Klick zeigt den Sticker groß
 * mit „Zu Favoriten“; im Menü der Nachricht stehen „Zu Favoriten“ und „Zu Sticker-Paket hinzufügen“ statt der Punkte für
 * Fotos. Hier steht nur, was der Start braucht (Verlauf, Menü, Zitat, Ereignis); Auswahl, Ansicht und Editor kommen erst bei
 * Bedarf (renderer/lazy.js: stickerpanel.js, stickereditor.js).
 *
 * Das Handy schickt Sticker als Foto (Art 1, Medium im Umschlag) bzw. Datei (Art 5: großes animiertes WebP, Lottie) mit
 * sticker {id, emoji, animated, lottie, pack, fav, ready, label} (label: Beschreibung für den Bildschirmleser, etwa aus WhatsApp
 * oder der Name eines Discord-Stickers). Das Medium (WebP, PNG, APNG, GIF bzw. Lottie) kommt über „media“ mit sticker: true; liegt es noch nicht
 * auf dem Handy (ready: false), lädt das Handy es und schickt die Nachricht danach erneut – erst dann wird es geholt. Ältere
 * Handys schicken kein sticker: Dann bleibt es ein Foto bzw. eine Datei wie bisher.
 */

/** Symbol „Sticker“: Blatt mit umgeschlagener Ecke (wie sticky_note_2 der Material Icons) und Gesicht – Auswahl, Menüs. */
const STICKER_ICON =
  'M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h10l6-6V5c0-1.1-.9-2-2-2zM5 5h14v9h-5v5H5V5zm3.5 5a1.25 1.25 0 1 0 0-2.5 1.25 1.25 0 0 0 0 2.5zm5 0a1.25 1.25 0 1 0 0-2.5 1.25 1.25 0 0 0 0 2.5zM7.5 11.5h1.4a2.1 2.1 0 0 0 4.2 0h1.4a3.5 3.5 0 0 1-7 0z';
/** Wann ein Sticker, der nicht kam, frühestens wieder gefragt wird (neu gezeichnete Zeilen fragen sonst jedes Mal). */
const STICKER_RETRY_MS = 30000;
/** Nachricht → {at, ready}: zuletzt gescheitert (bzw. ans Handy zum Laden gegeben) – mit dem Stand von ready damals. */
const stickerFailed = new Map();

/** Wird m hier als Sticker gezeigt? Nur ab Stufe 35 und nur, was als Foto bzw. Datei käme. */
function isSticker(m) {
  return !!m?.sticker && !m.deleted && !m.viewOnce && (m.kind === KIND.IMAGE || m.kind === KIND.FILE) && canUse('stickers');
}

/** Schlüssel im Bildspeicher: je Sticker (SHA-256) einmal – dieselben Sticker in vielen Nachrichten laden nur einmal. */
function stickerKey(m) {
  return m.sticker?.id ? `st:${m.sticker.id}` : `${m.id}#st`;
}

/** Medium eines Stickers in einer Nachricht (WebP/PNG) als Adresse – am Computer von der Platte, sonst aus dem Speicher. */
function loadStickerMedia(m, urgent = true) {
  return cachedMedia(stickerKey(m), () => fetchMedia('media', { message: m.id, sticker: true }), { urgent });
}

/**
 * Gespeicherter Sticker (Favoriten, Pakete, Zuletzt) als Adresse – „stickerMedia“ mit seiner ID im Feld sticker (nicht „id“:
 * das ist im Protokoll die Nummer der Anfrage).
 */
function loadStickerById(id, urgent = true) {
  return cachedMedia(`st:${id}`, () => fetchMedia('stickerMedia', { sticker: id }), { urgent });
}

/** Bytes eines Stickers (Lottie zum Abspielen): t/params wie „media“ bzw. „stickerMedia“. */
async function stickerBytes(t, params) {
  if (api.mediaCachedBytes) return api.mediaCachedBytes(t, params);
  const r = await api.rpc(t, params);
  return new Uint8Array(await b64ToBlob(r.data || '', r.mime || 'application/octet-stream').arrayBuffer());
}

/** Schon einmal gescheitert, ohne dass sich seitdem etwas geändert hat? Dann (noch) nicht neu fragen. */
function stickerBlocked(m) {
  const f = stickerFailed.get(m.id);
  return !!f && f.ready === !!m.sticker.ready && Date.now() - f.at < STICKER_RETRY_MS;
}

/** Ein noch nicht geladenes Medium beim Handy anfragen: Es lädt es dann und schickt die Nachricht mit ready erneut. */
function askPhoneForSticker(m) {
  if (stickerBlocked(m)) return;
  stickerFailed.set(m.id, { at: Date.now(), ready: false });
  api.rpc('media', { message: m.id, sticker: true }).catch(() => {});
}

/** Was ein Zitat bzw. eine Übersicht von einem Sticker zeigt ({key, load}) – Lottie nur mit Standbild; null = nichts. */
function stickerSource(m) {
  const s = m.sticker;
  if (!s.lottie && (s.ready || cachedUrl(stickerKey(m)))) return { key: stickerKey(m), load: (urgent) => loadStickerMedia(m, urgent) };
  if (m.kind === KIND.FILE && m.file?.thumb) return { key: `${m.id}#thumb`, load: (urgent) => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent }) };
  return null;
}

/** „😀 Sticker“ – im Zitat, in der Antwort-Leiste und in der Nachrichteninfo (die Chatliste schreibt das Handy). */
function stickerPreview(m) {
  return m.sticker?.emoji ? `${m.sticker.emoji} ${t('sticker')}` : t('sticker');
}

/** Ersatztext des Bildes: die Beschreibung aus dem Netz (label), sonst „😀 Sticker“. */
function stickerLabel(s) {
  const label = typeof s?.label === 'string' ? s.label.trim() : '';
  return label || (s?.emoji ? `${s.emoji} ${t('sticker')}` : t('sticker'));
}

/** Sticker als Zeile im Verlauf: Absender (Gruppen), Weitergeleitet bzw. Zitat, der Sticker, Uhrzeit und Haken, Reaktionen. */
function stickerEl(m, showSender) {
  const col = h('div', { class: 'sticker-col' });
  if (showSender) col.append(senderEl(m));
  const head = noteHeadEl(m);
  if (head) col.append(head);
  col.append(stickerBox(m));
  const star = m.starred ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null;
  col.append(h('span', { class: 'emoji-meta sticker-meta' }, star, broadcastMark(m), fmtTime.format(m.time), m.outgoing ? statusTick(m) : null));
  const reactions = reactionsEl(m);
  if (reactions) col.append(reactions);
  return col;
}

/** Der Sticker selbst: Bild bzw. Lottie, bis dahin das Standbild; ein Klick öffnet ihn groß (stickerpanel.js). */
function stickerBox(m) {
  const s = m.sticker;
  const label = stickerLabel(s);
  const img = h('img', { class: 'sticker-img', alt: label, draggable: 'false' });
  const box = h('div', { class: 'sticker', role: 'button', tabindex: '0', 'aria-label': label, 'data-sticker': m.id }, img);
  const open = (e) => {
    e.stopPropagation();
    openStickerView(m);
  };
  box.addEventListener('click', open);
  box.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' && e.key !== ' ') return;
    e.preventDefault();
    open(e);
  });
  const missing = () => {
    box.classList.add('missing');
    box.title = s.ready ? t('sticker_unavailable') : t('sticker_loading_phone');
    if (s.emoji && !box.querySelector('.sticker-emoji')) box.append(h('span', { class: 'sticker-emoji', 'aria-hidden': 'true' }, s.emoji));
  };
  const show = (url) => {
    box.classList.remove('missing');
    img.dataset.full = '1';
    setImageSource(img, url);
  };
  const ready = !s.lottie ? cachedUrl(stickerKey(m)) : null;
  if (ready) {
    show(ready);
    return box;
  }
  // Standbild einer Datei (großes animiertes WebP, Lottie), bis das Medium da ist.
  if (m.kind === KIND.FILE && m.file?.thumb) {
    lazyImage(box, `${m.id}#thumb`, () => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }), (url) => {
      if (!img.dataset.full) setImageSource(img, url);
    });
  } else if (!s.ready) {
    missing();
  }
  MeshMediaLoad.whenVisible(box, () => {
    if (!s.ready) {
      askPhoneForSticker(m);
      return;
    }
    if (s.lottie) {
      MeshLazy.run('stickers', () => MeshStickerPanel.playLottie(box, img, m));
      return;
    }
    if (stickerBlocked(m)) {
      if (!img.getAttribute('src')) missing();
      return;
    }
    loadStickerMedia(m, false).then(show, () => {
      stickerFailed.set(m.id, { at: Date.now(), ready: true });
      if (!img.getAttribute('src')) missing();
    });
  });
  return box;
}

/** Klick auf einen Sticker: groß, mit Emoji, Paket und „Zu Favoriten“ (stickerpanel.js, erst jetzt geladen). */
function openStickerView(m) {
  MeshLazy.run('stickers', () => MeshStickerPanel.view(m));
}

/** Punkte im Menü eines Stickers (actions.js): Favoriten und Pakete. */
function stickerMenuItems(m) {
  const fav = !!m.sticker?.fav;
  return [
    menuButton(fav ? t('sticker_fav_remove') : t('sticker_fav_add'), 'star', () => setStickerFav({ message: m.id }, !fav, m), false, 'stickers'),
    menuButton(t('sticker_to_pack'), 'sticker', () => MeshLazy.run('stickers', () => MeshStickerPanel.addToPack(m)), false, 'stickers'),
  ];
}

/** Zu bzw. aus den Favoriten – per Sticker-ID ({sticker}) oder aus einer Nachricht ({message}); m: an ihr gleich mitziehen. */
async function setStickerFav(ref, fav, m = null) {
  try {
    await api.rpc('stickerFav', { fav, ...ref });
    if (m?.sticker) m.sticker = { ...m.sticker, fav };
    toast(fav ? t('sticker_fav_added') : t('sticker_fav_removed'));
    return true;
  } catch (e) {
    toast(errorText(e));
    return false;
  }
}

/** Ereignis „stickers“ (Favoriten, Pakete, Zuletzt geändert): Liste neu holen, sobald sie gebraucht wird – offene Auswahl gleich. */
function onStickersEvent() {
  S.stickerSets = null;
  if (typeof MeshStickerPanel !== 'undefined') MeshStickerPanel.refresh();
}

/** Foto bzw. Foto als Datei: „Motiv ausschneiden“ öffnet den Sticker-Editor mit dem Bild und stellt gleich frei. */
function canCutOut(m) {
  return !!m && !m.deleted && !m.viewOnce && !isSticker(m) && canUse('stickers') && ((m.kind === KIND.IMAGE && !!m.image) || MeshImageFile.showsAsImage(m));
}

function cutOutPhoto(m) {
  const bytes = async () => {
    if (m.kind === KIND.IMAGE) return mediaBytesOf(m.id, { message: m.id });
    // Foto als Datei: die Datei selbst (liegt sie nicht auf dem Handy, das Vorschaubild).
    const file = await api.mediaBytes({ message: m.id }, m.file?.name || 'image').catch(() => null);
    return file || mediaBytesOf(`${m.id}#thumb`, { message: m.id, thumb: true });
  };
  openStickerEditor({ bytes, cutout: true });
}

/** Sticker-Editor (stickereditor.js, erst jetzt geladen); source: {bytes: () => Promise<Uint8Array>, cutout}. */
function openStickerEditor(source = {}) {
  MeshLazy.run('stickerEditor', () => MeshStickerEditor.open(source));
}
