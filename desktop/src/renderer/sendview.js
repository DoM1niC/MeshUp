'use strict';
/* global S, h, icon, t, api, toast, errorText, canUse, lockTitle, closeFloating, setChildren, overlayRoot, renderComposer,
   setSending, previewEl, attachment, MeshEmoticons, MeshImageFile, openEmojiPanel, insertIntoField, loadStories,
   storyPrivacyDialog, storyPrivacyLabel, QUALITIES, MAX_ATTACH, setToggle, MeshMentions, attachMentionSuggest,
   setFieldMentions, fieldMentions, mentionChatOf, placeNear, scheduleDialog, scheduledLabel, scheduledMediaLabel, threadParams, threadRootNow,
   MeshStoryEditor, fromFileList, releaseFiles, copiedFilePaths, MeshNetCaps, MeshLazy, dialog */

/*
 * Fotos, Videos und Dateien vor dem Senden – bzw. Fotos und Videos für einen Status – wie bei WhatsApp Web: oben die
 * Werkzeuge (Zuschneiden und drehen, Qualität, Teil entfernen), in der Mitte groß das gewählte Teil, darunter die
 * Bildunterschrift als Pille mit Emoji-Knopf, unten alle Teile mit „+“ und rechts der runde Senden-Knopf. Für einen Chat
 * liegt die Ansicht über dem Gespräch (Kopf und Chatliste bleiben zu sehen), für einen Status über dem ganzen Fenster –
 * dort unten links, wer ihn sieht (Status-Datenschutz wie in der App) und ob er auch ins Netz einer Bridge geht.
 *
 * Zuschneiden und drehen wie in der App (ui/chat/PhotoEditDialog.kt): Rahmen mit Griffen, Drittel-Linien, außen
 * abgedunkelt, drehen in 90°-Schritten, Seitenverhältnis frei, 1:1, 4:3, 3:4 oder 16:9. Das Ergebnis ist eine neue
 * Bilddatei (PNG bleibt PNG, sonst JPEG) und geht als Bytes hinaus wie ein eingefügtes Bild; das Original bleibt
 * zum erneuten Bearbeiten.
 *
 * Erwähnungen in der Bildunterschrift wie im Eingabefeld (mentionsuggest.js): In Gruppen zeigt „@“ die Mitglieder, gewählt
 * steht „@Name “ im Text; je Teil merkt sich die Ansicht die Erwähnungen (items[i].mentions) und schickt sie mit der
 * Bildunterschrift an „sendMedia“ – erst ab Stufe 29 des Handys (captionMentions), ältere senden nur den Text.
 * Rechtsklick auf Senden (wie im Eingabefeld): „Senden planen“ – dieselben Teile samt Bildunterschriften, Qualität und
 * Zuschnitt gehen zum gewählten Zeitpunkt vom Handy raus („scheduleMedia“, ab Stufe 30 des Handys; ältere: kein Menü).
 * „Einmal ansehen“ wie in der App (ab Stufe 48 des Handys): die Eins rechts in der Bildunterschrift, nur für ein einzelnes
 * Foto oder Video und nur, wo der Chat es annimmt (MeshNetCaps.viewOnce – Netz-Chats laut netCaps.viewOnce). An ist sie
 * ohne Bildunterschrift, mit Hinweis darüber, Fotos nie im Original; „sendMedia“/„scheduleMedia“ bekommen viewOnce: true.
 *
 * Für einen Status sieht die Ansicht aus wie der Status-Editor der App (ui/stories/StoryEditorScreen.kt): schwarz, das Teil
 * groß in der Mitte, oben links Schließen und rechts runde Werkzeuge (Zuschneiden bzw. Video zuschneiden, Emojis und Sticker,
 * Text, Zeichnen, Rückgängig), unten die Bildunterschrift, wer den Status sieht, „Auch als …-Status“ und der runde
 * Senden-Knopf. Was darauf kommt (Texte, Emojis, Sticker, Fotos, Wetter, Musik, Zeichnungen), macht storyeditor.js: Fotos
 * zeichnet der Computer selbst fertig, das geht mit jedem Handy; Videos wandelt das Handy um (ab Stufe 40, alles erst ab 68).
 * Zuschneiden und drehen nur, solange nichts darauf liegt (wie in der App: sonst verrutschten die Ebenen).
 *
 * Status ohne Foto (textStatusDialog in panels.js): dieselbe Ansicht mit einer Farbfläche (as: 'canvas') statt eines Fotos, sie
 * öffnet sich gleich zum Schreiben. Bleibt es bei schlichtem Text auf einer Farbe, geht er als echter Textstatus hinaus, sonst
 * als Bild bzw. mit Musik als Video. Wer etwas Angefangenes schließt, wird vorher gefragt.
 */

/** Seitenverhältnisse beim Zuschneiden: Breite/Höhe in Pixeln, null = frei. */
const CROP_RATIOS = [
  ['free', null],
  ['1:1', 1],
  ['4:3', 4 / 3],
  ['3:4', 3 / 4],
  ['16:9', 16 / 9],
];
/** Kleinster Rahmen (Anteil der Bildbreite bzw. -höhe). */
const CROP_MIN = 0.06;
const FULL_CROP = Object.freeze({ x: 0, y: 0, w: 1, h: 1 });

/**
 * Ansicht öffnen. items: Anhänge (attachment in media.js); status: für einen Status statt den offenen Chat (nur Fotos und
 * Videos, jedes wird ein eigener Status); alsoNet: Vorauswahl „auch ins Netz“; quality/viewOnce: Wahl aus der vorigen
 * Ansicht, wenn das Senden scheiterte (reopen).
 */
function openSendView({ items: initial, status = false, alsoNet, editorTried = false, quality: chosenQuality, viewOnce: chosenOnce = false } = {}) {
  const chat = status ? null : S.open;
  if (!status && !chat) return;
  // Im Browser kommt der Status-Editor erst beim ersten Status nach (lazy.js „storyEditor“) – schlägt das fehl (offline), geht
  // der Status ohne Editor.
  if (status && !editorTried && !MeshLazy.ready('storyEditor')) {
    MeshLazy.load('storyEditor')
      .catch((e) => console.warn(e?.message || e))
      .finally(() => {
        // Eine Farbfläche gibt es nur mit Editor.
        if (!MeshLazy.ready('storyEditor') && initial.some((it) => it.as === 'canvas')) toast(t('story_editor_failed'));
        else openSendView({ items: initial, status, alsoNet, editorTried: true });
      });
    return;
  }
  const storyEditor = typeof MeshStoryEditor !== 'undefined' ? MeshStoryEditor : null;
  closeFloating();
  // Was gerade ausblendet (.leaving), ist schon zu – noch einmal geschlossen gäbe es die Vorschau-Adressen von reopen frei.
  document.querySelector('.send-dialog:not(.leaving)')?.closeView?.();
  document.querySelector('.send-dialog:not(.leaving)')?.remove();
  const items = initial.slice(0, MAX_ATTACH);
  if (!items.length) return;
  let index = 0;
  // Wie in der App: jedes Mal die Vorauswahl aus den Einstellungen des Handys – eine Wahl gilt nur für diese Ansicht.
  let quality = chosenQuality || MeshImageFile.defaultQuality(S.profile);
  let net = alsoNet ?? !!S.storiesNet?.default;
  let crop = null; // Zuschneiden läuft: Zustand des Editors
  let trim = null; // Video zuschneiden läuft (videotrim.js)
  let trimInfo = null; // Auswahl und Länge für den Kopf des Video-Editors
  let player = null; // eigener Player der Vorschau (videotrim.js)
  let editor = null; // Status-Editor auf dem gezeigten Teil (storyeditor.js)
  let viewOnce = chosenOnce; // „Einmal ansehen“ gewählt (gilt nur, solange es geht – siehe viewOnceOn)
  let sending = false; // Status wird gerade fertig gezeichnet (submit)
  let closed = false; // Ansicht ist zu (close)
  const captionsBefore = new Map(items.map((it) => [it, it.caption || '']));
  // Längste Status-Videos: aus dem Profil (Stufe 18: 30 s, ab Stufe 19 90 s wie in der App).
  const storyMax = () => S.profile?.storyVideoMaxMs || 30000;
  const reply = status ? null : S.replyTo || null;
  const replyTo = reply?.id || null;
  // Im Thread geöffnet (Stufe 36, threadview.js): Die Teile gehen in diesen Thread – auch wenn er inzwischen zu ist.
  const thread = status ? null : threadRootNow();

  const stage = h('div', { class: 'sd-stage' });
  const caption = h('input', {
    class: 'sd-caption',
    type: 'text',
    placeholder: t('add_caption'),
    maxlength: status ? '700' : '4000',
    oninput: (e) => {
      items[index].caption = e.target.value;
      // Die Erwähnungen sind schon mitgewandert (mentionsuggest.js hört vorher, capture).
      items[index].mentions = fieldMentions(caption);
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
  // Erwähnungen (mentionsuggest.js): nur für einen Chat, in dem man jemanden erwähnen kann, und ab Stufe 29 des Handys. Eine
  // Gruppe mit älterem Handy: einmal je Sitzung der Hinweis, warum nach „@“ nichts kommt.
  const chatObj = () => S.chats.find((c) => c.id === chat) || null;
  attachMentionSuggest(caption, {
    box: () => caption.closest('.sd-capbox') || caption,
    chat: () => (status || !canUse('captionMentions') ? null : mentionChatOf(chatObj())),
    blocked: () => !status && !canUse('captionMentions') && !!mentionChatOf(chatObj()),
  });
  const emojiBtn = h('button', { class: 'icon-btn sd-emoji', type: 'button', title: t('emoji'), 'aria-label': t('emoji') }, icon('emoji'));
  emojiBtn.onclick = (e) => {
    e.stopPropagation();
    if (document.querySelector('.emoji-panel:not(.leaving)')) return closeFloating();
    openEmojiPanel({ anchor: emojiBtn, keepOpen: true, onPick: (emoji) => insertIntoField(caption, emoji), onClose: () => caption.focus() });
  };
  // „Einmal ansehen“ (Stufe 48): die Eins wie im Sendedialog der App, an = gefüllt in der Akzentfarbe.
  const voBtn = h('button', { class: 'icon-btn sd-vo', type: 'button', role: 'switch', 'aria-checked': 'false', hidden: true }, h('span', { class: 'vo-icon' }, '1'));
  voBtn.onclick = (e) => {
    e.stopPropagation();
    if (!viewOnceOffered()) return;
    leave();
    viewOnce = !viewOnce;
    // Wie in der App: „Einmal ansehen“-Fotos nie im Original.
    if (viewOnceOn() && quality === 'original' && isImage(items[0])) quality = 'high';
    render();
  };
  const head = h('div', { class: 'sd-head' });
  const strip = h('div', { class: 'sd-strip' });
  const sendBtn = h(
    'button',
    { class: 'send', title: t(status ? 'post' : 'send'), 'aria-label': t(status ? 'post' : 'send'), onclick: () => submit(), oncontextmenu: (e) => openScheduleMenu(e) },
    icon('send'),
  );
  const counter = h('span', { class: 'sd-count' });
  const audience = h('div', { class: 'sd-audience' });
  // Status-Video: Wie die App kürzt das Handy auf die ersten Sekunden (storyVideoMaxMs im Profil, Stufe 18).
  const note = h('div', { class: 'sd-note', hidden: true });
  const bottom = h(
    'div',
    { class: 'sd-bottom' },
    note,
    h('div', { class: 'sd-capbox' }, caption, emojiBtn, voBtn),
    h('div', { class: 'sd-row' }, audience, strip, h('div', { class: 'sd-send' }, counter, sendBtn)),
  );
  const overlay = h('div', { class: `send-dialog${status ? ' sd-status' : ''}`, role: 'dialog', 'aria-label': t(status ? 'status' : 'send') }, head, stage, bottom);

  // Status: eingefügtes Bild (Strg+V) ersetzt das gezeigte – Bildunterschrift, Schalter und was darauf liegt bleiben.
  if (status) {
    overlay.addEventListener('paste', (e) => {
      // Beim Schreiben eines Textes auf dem Bild gilt Strg+V dem Text – nur ein Bild ohne Text kommt auf die Farbfläche.
      const writing = e.target instanceof Element && e.target.closest('.ste-text');
      if (writing && (!isCanvas(items[index]) || e.clipboardData?.getData('text/plain'))) return;
      pasteStatusImage(e, (file) => {
        // Auf einer Farbfläche kommt das Bild als Ebene dazu.
        if (isCanvas(items[index])) return editor?.addPhoto(file);
        const keep = items[index].caption || caption.value;
        const old = items[index];
        items[index] = { ...attachment(file), caption: keep, story: old.story };
        captionsBefore.set(items[index], captionsBefore.get(old) || '');
        render();
        // Erst nach dem Zeichnen: Bis dahin zeigt die Ansicht noch das bisherige Bild.
        release(old);
        releaseFiles([old]);
        return undefined;
      });
    });
  } else {
    overlay.addEventListener('paste', (e) => pasteMore(e));
  }

  /** Bildunterschrift des gezeigten Teils abschließen (Emoticons am Ende ersetzen), bevor ein anderer Teil kommt. */
  function leave() {
    if (!items[index]) return;
    // „Einmal ansehen“: Das Feld ist leer und gesperrt – die Bildunterschrift bleibt für „aus“ gemerkt.
    if (viewOnceOn()) return;
    items[index].caption = MeshEmoticons.finishField(caption);
    items[index].mentions = fieldMentions(caption);
  }

  /**
   * Eigene blob:-Adressen eines Teils freigeben (imagefile.js ownedBlobUrls), dazu das zum Zuschneiden entpackte Original
   * (sourceBitmap – bei 12 Megapixeln fast 50 MB) – er wird nicht mehr gezeigt.
   */
  function release(item) {
    for (const url of MeshImageFile.ownedBlobUrls(item)) URL.revokeObjectURL(url);
    for (const part of [item, item.original]) {
      if (!part?.bitmap) continue;
      part.bitmap.close();
      delete part.bitmap;
    }
  }

  /** keep: Die Dateien werden noch gesendet – ihre Kennungen gibt dann erst der Absender frei (submit, submitStatus). */
  function close(keep = false) {
    if (closed) return;
    closed = true;
    editor?.destroy();
    editor = null;
    player?.destroy();
    trim?.destroy();
    crop?.dispose();
    crop = null;
    resizer.disconnect();
    window.removeEventListener('resize', place);
    document.removeEventListener('keydown', onKey, true);
    overlay.remove();
    // Gesendet wird aus Bytes bzw. Kennungen (submit) – die Vorschau-Adressen braucht danach niemand mehr.
    items.forEach(release);
    if (!keep) releaseFiles(items);
  }
  overlay.closeView = () => close();

  function onKey(e) {
    // Offene Vorschläge zu „@“ und „:“ schließt Esc selbst (mentionsuggest.js, emojisuggest), nicht die Ansicht.
    if (e.key !== 'Escape' || document.querySelector('.emoji-panel:not(.leaving), .menu:not(.leaving), .overlay:not(.leaving), .mention-suggest, .emoji-suggest')) return;
    e.stopPropagation();
    if (crop) endCrop(false);
    else if (trim) endTrim(false);
    // Status-Editor: erst Text bzw. Zeichnen beenden und die Auswahl aufheben.
    else if (editor?.escape()) return;
    else askClose();
  }

  /** Schließen: Ist an einem Status schon etwas angefangen (etwas darauf, Bildunterschrift geändert), erst nachfragen. */
  function askClose() {
    if (sending) return;
    if (status && items[index]) leave();
    const begun = status && items.some((it) => (storyEditor && storyEditor.started(it)) || (it.caption || '') !== (captionsBefore.get(it) || ''));
    if (!begun) return close();
    dialog({ title: t('story_discard_title'), confirm: t('story_discard'), cancel: t('story_discard_keep'), danger: true, onConfirm: () => close() });
  }

  /** Für einen Chat über dem Gespräch unter dessen Kopf (wie WhatsApp Web), im schmalen Fenster und für Status ganz. */
  function place() {
    const conv = document.getElementById('conversation');
    if (status || !conv || window.innerWidth <= 720) {
      overlay.classList.remove('in-chat');
      overlay.style.removeProperty('top');
      overlay.style.removeProperty('left');
      overlay.style.removeProperty('width');
      overlay.style.removeProperty('height');
      return;
    }
    const r = conv.getBoundingClientRect();
    const top = conv.querySelector('.conv-head')?.getBoundingClientRect().bottom ?? r.top;
    overlay.classList.add('in-chat');
    Object.assign(overlay.style, { top: `${top}px`, left: `${r.left}px`, width: `${r.width}px`, height: `${Math.max(0, r.bottom - top)}px` });
  }
  const resizer = new ResizeObserver(() => place());

  const isImage = (it) => it.as === 'image' && !!it.url;
  const isVideo = (it) => it.as === 'video' && !!it.url;
  /** Status ohne Foto: eine Farbfläche. */
  const isCanvas = (it) => it?.as === 'canvas';
  /** „Einmal ansehen“ anbieten: Chat (nicht Status), Handy ab Stufe 48, genau ein Foto bzw. Video, das der Chat so annimmt. */
  const viewOnceOffered = () => !status && canUse('viewOnceSend') && items.length === 1 && MeshNetCaps.viewOnce(chatObj(), items[0].as);
  const viewOnceOn = () => viewOnce && viewOnceOffered();

  /** Schalter und Bildunterschrift je nach „Einmal ansehen“: an = ohne Bildunterschrift (wie in der App). */
  function renderViewOnce() {
    const offered = viewOnceOffered();
    const on = offered && viewOnce;
    voBtn.hidden = !offered;
    voBtn.classList.toggle('on', on);
    voBtn.setAttribute('aria-checked', String(on));
    const label = t(on ? 'vo_toggle_on' : 'vo_toggle_off');
    voBtn.title = label;
    voBtn.setAttribute('aria-label', label);
    caption.disabled = on;
    caption.placeholder = on ? t('vo_caption_off') : t('add_caption');
    if (on) caption.value = '';
    emojiBtn.hidden = on;
  }

  /** Werkzeugleiste oben – beim Zuschneiden die des Editors. */
  function renderHead() {
    const item = items[index];
    if (trim) {
      head.replaceChildren(
        h('button', { class: 'icon-btn', title: t('cancel'), 'aria-label': t('cancel'), onclick: () => endTrim(false) }, icon('close')),
        h('div', { class: 'sd-tools' }, h('span', { class: 'sd-trim-title' }, icon('trim'), t('video_trim'))),
        h('button', { class: 'sd-done', onclick: () => endTrim(true) }, icon('check'), h('span', {}, t('crop_apply'))),
      );
      return;
    }
    if (crop) {
      head.replaceChildren(
        h('button', { class: 'icon-btn', title: t('cancel'), 'aria-label': t('cancel'), onclick: () => endCrop(false) }, icon('close')),
        h(
          'div',
          { class: 'sd-tools' },
          h('button', { class: 'icon-btn', title: t('rotate_left'), 'aria-label': t('rotate_left'), onclick: () => crop.rotate() }, icon('rotateLeft')),
          h(
            'div',
            { class: 'sd-ratios', role: 'radiogroup', 'aria-label': t('aspect_ratio') },
            CROP_RATIOS.map(([key, ratio]) =>
              h('button', { class: crop.ratioKey === key ? 'on' : '', role: 'radio', 'aria-checked': String(crop.ratioKey === key), onclick: () => crop.setRatio(key, ratio) }, key === 'free' ? t('crop_free') : key),
            ),
          ),
          h('button', { class: 'icon-btn', title: t('crop_reset'), 'aria-label': t('crop_reset'), onclick: () => crop.reset() }, icon('replay')),
        ),
        h('button', { class: 'sd-done', onclick: () => endCrop(true) }, icon('check'), h('span', {}, t('crop_apply'))),
      );
      return;
    }
    if (status) {
      // Wie oben im Editor der App: links Schließen, rechts die runden Werkzeuge.
      const layered = !!editor?.hasLayers();
      head.replaceChildren(
        h('button', { class: 'icon-btn ste-tool', title: t('close'), 'aria-label': t('close'), onclick: () => askClose() }, icon('close')),
        h(
          'div',
          { class: 'sd-tools ste-tools' },
          ...(editor ? editor.tools() : []),
          // Zuschneiden und drehen nur ohne Ebenen (wie „Drehen“ in der App) – sonst verrutschte, was darauf liegt.
          isImage(item) && !layered ? h('button', { class: 'icon-btn ste-tool', title: t('crop_rotate'), 'aria-label': t('crop_rotate'), onclick: () => startCrop() }, icon('crop')) : null,
          isVideo(item)
            ? h('button', { class: 'icon-btn ste-tool', title: lockTitle('videoTrim', t('video_trim')), 'aria-label': t('video_trim'), disabled: !canUse('videoTrim'), onclick: () => startTrim() }, icon('trim'))
            : null,
        ),
      );
      return;
    }
    const visual = !status && items.some((it) => it.as !== 'file');
    head.replaceChildren(
      h('button', { class: 'icon-btn', title: t('cancel'), 'aria-label': t('cancel'), onclick: () => close() }, icon('close')),
      h(
        'div',
        { class: 'sd-tools' },
        isImage(item) ? h('button', { class: 'icon-btn', title: t('crop_rotate'), 'aria-label': t('crop_rotate'), onclick: () => startCrop() }, icon('crop')) : null,
        // Video zuschneiden: geschnitten wird auf dem Handy beim Umrechnen (Stufe 19).
        isVideo(item)
          ? h('button', { class: 'icon-btn', title: lockTitle('videoTrim', t('video_trim')), 'aria-label': t('video_trim'), disabled: !canUse('videoTrim'), onclick: () => startTrim() }, icon('trim'))
          : null,
      ),
      h(
        'div',
        { class: 'sd-right' },
        // Qualität wie in der App (vier Stufen; Fotos in „Original“ gehen als Datei).
        // „Einmal ansehen“-Fotos nie im Original (wie in der App) – die Stufe ist dann gesperrt.
        visual ? h('div', { class: 'sd-quality', role: 'radiogroup', 'aria-label': t('quality') }, QUALITIES.map((q) => h('button', { class: q === quality ? 'on' : '', role: 'radio', 'aria-checked': String(q === quality), title: t(`quality_${q}`), disabled: q === 'original' && viewOnceOn() && isImage(item), onclick: () => { quality = q; renderHead(); } }, t(`quality_${q}`)))) : null,
        h('button', { class: 'icon-btn', title: t('remove'), 'aria-label': t('remove'), onclick: () => removeItem(index) }, icon('delete')),
      ),
    );
  }

  function renderAudience() {
    if (!status) return audience.replaceChildren();
    const who = h(
      'button',
      { class: 'sd-pill', title: canUse('storyPrivacy') ? t('status_privacy') : lockTitle('storyPrivacy', t('status_privacy')), disabled: !canUse('storyPrivacy'), onclick: () => storyPrivacyDialog(() => renderAudience()) },
      icon('status'),
      h('span', {}, storyPrivacyLabel()),
    );
    const sn = S.storiesNet;
    const alsoNetBtn = sn
      ? h('button', { class: `sd-pill${net ? ' on' : ''}`, role: 'switch', 'aria-checked': String(net), title: t('also_net_hint', { name: sn.label }), onclick: () => { net = !net; renderAudience(); } }, icon(net ? 'check' : 'bridge'), h('span', {}, t('also_net_status', { name: sn.label })))
      : null;
    setChildren(audience, who, alsoNetBtn);
  }

  /** Status-Editor schreibt bzw. zeichnet (mode) oder ist fertig (null): danach zurück in die Bildunterschrift. */
  function onMode(mode) {
    if (!mode) renderHead();
  }

  function render() {
    if (!items.length) return close();
    index = Math.min(index, items.length - 1);
    const item = items[index];
    overlay.classList.toggle('cropping', !!crop || !!trim);
    overlay.classList.toggle('sd-canvas', isCanvas(item));
    renderHead();
    if (!crop && !trim) {
      editor?.destroy();
      editor = null;
      player?.destroy();
      player = null;
      if (isVideo(item)) {
        // Eigener Player (videotrim.js); zugeschnitten nur der gewählte Abschnitt. Als Status wie in der App gleich in
        // Schleife (stumm – der Ton lässt sich unten einschalten), darüber der Editor.
        player = localPlayer(item.url, { range: item.trim || null, loop: status });
        stage.replaceChildren(player.el);
        player.video.addEventListener('loadedmetadata', () => {
          paintNote(item, player.video.duration * 1000);
          // Seitenverhältnis für das Bild, das der Editor darüberlegt.
          if (status && storyEditor && player.video.videoHeight) storyEditor.draftOf(item).aspect = player.video.videoWidth / player.video.videoHeight;
        }, { once: true });
        if (status) {
          const p = player;
          p.video.muted = true;
          p.video.play().catch(() => {});
        }
        if (status && storyEditor) {
          const p = player;
          editor = storyEditor.attach({ item, media: { frame: p.el.querySelector('.lp-frame'), video: p.video }, host: overlay, onMode, onChange: () => renderHead(), onEmptyClick: () => p.video.click() });
        }
      } else if (isCanvas(item)) {
        editor = storyEditor.attach({ item, media: { fill: true }, host: overlay, onMode, onChange: () => renderHead(), onPost: () => submit() });
        stage.replaceChildren(editor.el);
      } else if (status && storyEditor && isImage(item)) {
        editor = storyEditor.attach({ item, media: { img: previewEl(item, true) }, host: overlay, onMode, onChange: () => renderHead() });
        stage.replaceChildren(editor.el);
      } else {
        stage.replaceChildren(previewEl(item, true));
      }
      renderHead();
    }
    caption.value = item.caption || '';
    setFieldMentions(caption, item.mentions);
    renderViewOnce();
    counter.textContent = items.length > 1 ? String(items.length) : '';
    paintNote(item, null);
    renderAudience();
    // Bei voller Auswahl ohne „+“ – setChildren lässt den leeren Platz weg. Eine Farbfläche steht allein.
    if (isCanvas(item)) setChildren(strip);
    else setChildren(
      strip,
      ...items.map((it, i) =>
        h(
          'div',
          {
            class: `sd-thumb${i === index ? ' on' : ''}${it.edit || it.trim ? ' edited' : ''}`,
            role: 'button',
            tabindex: '0',
            onclick: () => {
              if (i === index) return;
              leave();
              index = i;
              render();
            },
          },
          previewEl(it),
          h('button', { class: 'sd-remove', title: t('remove'), onclick: (e) => { e.stopPropagation(); removeItem(i); } }, icon('close')),
        ),
      ),
      items.length < MAX_ATTACH ? h('button', { class: 'sd-add', title: t('add_more'), 'aria-label': t('add_more'), onclick: () => addMore() }, icon('add')) : null,
    );
    if (!crop && !isCanvas(item)) caption.focus({ preventScroll: true });
  }

  /** Hinweis über der Bildunterschrift: Status-Video länger als erlaubt und nicht zugeschnitten – das Handy kürzt. */
  function paintNote(item, lengthMs) {
    const long = status && isVideo(item) && !item.trim && (lengthMs == null ? item.durationMs : lengthMs) > storyMax();
    if (lengthMs != null) item.durationMs = lengthMs;
    // „Einmal ansehen“ (Stufe 48): der Hinweis der App über der Bildunterschrift.
    const once = !long && viewOnceOn();
    note.hidden = !long && !once;
    note.textContent = long ? t(canUse('videoTrim') ? 'status_video_trim_pick' : 'status_video_trim', { count: Math.round(storyMax() / 1000) }) : once ? t('vo_send_hint') : '';
  }

  function removeItem(i) {
    if (i === index) leave();
    const gone = items.splice(i, 1);
    gone.forEach(release);
    releaseFiles(gone);
    if (i < index) index--;
    render();
  }

  /** Status: nur Fotos und Videos; im Chat Dokumente nur zu Dokumenten (sind alle Teile Dokumente, kommen weitere so dazu). */
  function docsOnly() {
    return !status && items.every((it) => it.as === 'file');
  }

  /** Dateien als weitere Teile anhängen (höchstens MAX_ATTACH) und die letzte zeigen. */
  function addFiles(files) {
    const docs = docsOnly();
    let added = 0;
    const used = new Set();
    for (const f of files.filter((x) => !status || /^(image|video)\//.test(x.mime))) {
      if (items.length >= MAX_ATTACH) break;
      items.push(attachment(f, docs));
      used.add(f);
      added++;
    }
    releaseFiles(files.filter((f) => !used.has(f)));
    if (!added) return;
    index = items.length - 1;
    render();
  }

  async function addMore() {
    leave();
    try {
      addFiles(await api.pickFiles({ media: !docsOnly() }));
    } catch (err) {
      toast(errorText(err));
    }
  }

  /**
   * Chat: Strg+V hängt Dateien bzw. ein Bild aus der Zwischenablage als weitere Teile an – wie „+“ und wie im Eingabefeld
   * (media.js onPaste): Dateien aus dem Ereignis, sonst die Zwischenablage der Desktop-App (im Dateimanager kopiert,
   * Bildschirmfoto). Text bleibt Text und landet in der Bildunterschrift. Während des Zuschneidens nicht.
   */
  function pasteMore(e) {
    if (crop) return;
    const list = e.clipboardData?.files;
    const text = e.clipboardData?.getData('text/plain') || '';
    const copied = copiedFilePaths(e.clipboardData?.getData('text/uri-list') || '', text);
    if (!list?.length && text && !copied) return;
    e.preventDefault();
    e.stopPropagation();
    leave();
    (async () => {
      if (list?.length) return addFiles(await fromFileList(list));
      const clip = (await api.clipboardFiles?.()) || {};
      if (clip.files?.length) return addFiles(clip.files);
      if (clip.image) {
        const data = new Uint8Array(clip.image);
        const url = URL.createObjectURL(new Blob([data], { type: 'image/png' }));
        return addFiles([{ bytes: data, name: `${t('pasted_image')}.png`, size: data.length, mime: 'image/png', url }]);
      }
      if (copied) toast(t(S.app?.web ? 'paste_files_browser' : 'paste_files_failed'));
    })().catch((err) => toast(errorText(err)));
  }

  // ---------------------------------------------------------------- Zuschneiden

  async function startCrop() {
    const item = items[index];
    if (!isImage(item)) return;
    leave();
    stage.replaceChildren(h('div', { class: 'spinner center' }));
    try {
      const bitmap = await sourceBitmap(item);
      // Inzwischen geschlossen (Chat gewechselt): Es gibt nichts mehr zuzuschneiden.
      if (closed) return release(item);
      crop = cropEditor(stage, bitmap, item.edit, () => renderHead());
      render();
    } catch (err) {
      if (closed) return;
      crop = null;
      toast(errorText(err));
      render();
    }
  }

  async function endCrop(apply) {
    const c = crop;
    const item = items[index];
    crop = null;
    if (apply && c) {
      try {
        await applyEdit(item, c.bitmap, c.state());
      } catch (err) {
        toast(errorText(err));
      }
    }
    c?.dispose();
    // Währenddessen geschlossen: Der Zuschnitt hat gerade eine neue Vorschau-Adresse bekommen.
    if (closed) return release(item);
    render();
  }

  // ---------------------------------------------------------------- Video zuschneiden

  function startTrim() {
    const item = items[index];
    if (!isVideo(item)) return;
    leave();
    player?.destroy();
    player = null;
    trim = trimEditor(stage, item.url, { start: item.trim || null, maxMs: status ? storyMax() : null, onChange: (info) => (trimInfo = info) });
    render();
  }

  function endTrim(apply) {
    const tr = trim;
    trim = null;
    if (apply && tr) items[index].trim = tr.range;
    tr?.destroy();
    render();
  }

  // ---------------------------------------------------------------- Senden

  /** at: geplant für diesen Zeitpunkt („scheduleMedia“) statt gleich. */
  async function submit(at = null) {
    if (!items.length || crop || trim || editor?.mode || sending) return;
    leave();
    if (status) return submitStatus();
    // trimStartMs/trimEndMs (Stufe 19): den Abschnitt schneidet das Handy beim Umrechnen heraus; mentions (Stufe 29) nur, wo
    // man jemanden erwähnen kann.
    const mentions = !status && !!mentionChatOf(chatObj()) && canUse('captionMentions');
    // „Einmal ansehen“ (Stufe 48): ohne Bildunterschrift, das Handy sendet Fotos dann nie im Original.
    const once = viewOnceOn();
    const list = items.map((it) => ({
      token: it.token,
      bytes: it.bytes,
      name: it.name,
      size: it.size,
      mime: it.mime,
      as: it.as,
      ...(once ? {} : MeshMentions.captionFields(it.caption, mentions ? it.mentions : null)),
      ...(it.trim ? { trimStartMs: it.trim.startMs, trimEndMs: it.trim.endMs } : {}),
    }));
    close(true);
    if (S.replyTo?.id === replyTo) S.replyTo = null;
    renderComposer();
    setSending(chat, { label: t('uploading'), progress: 0 });
    try {
      await api.sendMedia({ chat, items: list, quality, replyTo, ...threadParams(thread), ...(at ? { at } : {}), ...(once ? { viewOnce: true } : {}) });
      // Geplant: Fortschritt gibt es vom Handy keinen mehr – das Hochladen ist fertig.
      if (at) {
        setSending(chat, null);
        toast(t('sched_done', { time: scheduledLabel(at) }));
      }
      releaseFiles(items);
    } catch (err) {
      setSending(chat, null);
      toast(t(at ? 'sched_failed' : 'send_failed', { error: errorText(err) }));
      if (!reopen()) releaseFiles(items);
    }
  }

  /**
   * Status: erst alles fertig zeichnen (storyeditor.js render) – klappt etwas davon nicht, bleibt die Ansicht mit einem Hinweis
   * offen –, dann schließen und nacheinander posten. Scheitert das, kommt sie mit den übrigen Teilen wieder.
   */
  async function submitStatus() {
    if (isCanvas(items[0]) && !storyEditor.started(items[0])) return;
    sending = true;
    sendBtn.disabled = true;
    const list = [];
    try {
      for (const it of items) {
        const file = { token: it.token, bytes: it.bytes, name: it.name, size: it.size, mime: it.mime, caption: it.caption?.trim() ? it.caption : null, ...(it.trim ? { trimStartMs: it.trim.startMs, trimEndMs: it.trim.endMs } : {}) };
        list.push({ ...file, ...((await storyEditor?.render(it)) || {}) });
      }
    } catch (err) {
      sending = false;
      sendBtn.disabled = false;
      toast(errorText(err));
      return;
    }
    if (closed) return;
    close(true);
    const left = await postStatuses(list, net);
    const again = left && !document.querySelector('.send-dialog:not(.leaving)') ? items.slice(-left) : [];
    releaseFiles(items.filter((it) => !again.includes(it)));
    if (again.length) openSendView({ items: renewUrls(again), status: true, alsoNet: net });
  }

  /** close hat die eigenen Vorschau-Adressen freigegeben (release): aus den Bytes neue anlegen. */
  function renewUrls(list) {
    for (const part of list.flatMap((it) => [it, it.original])) {
      if (part?.bytes && !part.token) part.url = URL.createObjectURL(new Blob([part.bytes], { type: part.mime }));
    }
    return list;
  }

  /**
   * Senden gescheitert (Handy weg, Hochladen abgebrochen): die Anhänge samt Bildunterschriften wieder zeigen, statt sie zu
   * verlieren – solange der Chat noch offen ist und dort nicht schon etwas anderes verschickt wird (sonst false).
   */
  function reopen() {
    if (S.open !== chat || threadRootNow() !== thread || document.querySelector('.send-dialog:not(.leaving)')) return false;
    renewUrls(items);
    if (reply && !S.replyTo) S.replyTo = reply;
    renderComposer();
    openSendView({ items, quality, viewOnce });
    return true;
  }

  /** Rechtsklick auf Senden: „Senden planen“ – nicht für Status und erst ab Stufe 30 des Handys (sonst kein Menü). */
  function openScheduleMenu(e) {
    if (status || !canUse('scheduleMedia') || !items.length || crop || trim) return;
    e.preventDefault();
    closeFloating();
    const menu = h(
      'div',
      { class: 'menu with-icons' },
      h(
        'button',
        {
          onclick: () => {
            closeFloating();
            leave();
            scheduleDialog({
              title: t('schedule_send'),
              text: scheduledMediaLabel(items.map((it) => ({ kind: it.as, name: it.name })), viewOnceOn()),
              confirm: t('sched_confirm'),
              onConfirm: (at) => submit(at),
            });
          },
        },
        icon('schedule'),
        h('span', {}, t('schedule_send')),
      ),
    );
    placeNear(menu, sendBtn, true);
  }

  document.addEventListener('keydown', onKey, true);
  window.addEventListener('resize', place);
  overlayRoot().append(overlay);
  const conv = document.getElementById('conversation');
  if (conv) resizer.observe(conv);
  place();
  render();
  // Status: wer ihn sieht, frisch vom Handy (in der App lässt es sich inzwischen geändert haben).
  if (status) loadStoryPrivacy().then(() => overlay.isConnected && renderAudience());
  // Wetter und Musik: ob sie am Handy an sind, dazu die zuletzt gewählten Orte (Stufe 68).
  if (status && canUse('storyTools')) {
    api
      .rpc('storyTools')
      .then((r) => {
        S.storyTools = r;
        if (overlay.isConnected && !crop && !trim) renderHead();
      })
      .catch(() => {});
  }
}

/**
 * Fortschritt eines eigenen Status wie in der App (Ring an „Mein Status“, „Wird gesendet … 42 %“): erst das Hochladen
 * vom Computer zum Handy (Ereignis „transfer“ mit story), dann das Vorbereiten auf dem Handy (Ereignis „storyUpload“ –
 * auch für Status, die man am Handy postet). null = nichts unterwegs.
 */
const SP = { upload: null, phone: null };

function storyProgress() {
  if (SP.phone != null) return { phase: 'phone', p: SP.phone };
  if (SP.upload != null) return { phase: 'upload', p: SP.upload };
  return null;
}

/**
 * Hochladen eines Status vom Computer (media.js, onTransfer). Nur solange ein Upload läuft: Ein verspätetes Ereignis
 * (etwa „fertig“ nach der Antwort des Handys) setzte den Ring sonst wieder auf 100 % – und er blieb stehen.
 */
function onStoryTransfer(ev) {
  if (!SP.posting || SP.upload == null) return;
  if (ev.done) SP.upload = 1;
  else if (ev.total > 0) SP.upload = Math.min(1, ev.sent / ev.total);
  paintStoryProgress();
}

/** Ereignis „storyUpload“ vom Handy: 0…1 beim Vorbereiten, null = fertig. */
function onStoryUploadEvent(progress) {
  SP.phone = typeof progress === 'number' ? progress : null;
  if (SP.phone == null && !SP.posting) loadStories();
  paintStoryProgress();
}

/** Verbindung zum Handy weg bzw. neu: Vom Vorbereiten dort kommt kein „fertig“ mehr – der Ring bliebe sonst stehen. */
function storyProgressLost() {
  if (SP.phone == null) return;
  SP.phone = null;
  paintStoryProgress();
}

/** Die Status-Übersicht zeigt den Ring; anderswo steht nichts davon. */
function paintStoryProgress() {
  if (S.sideMode === 'status') renderSidebar();
}

/**
 * Jeder Teil wird ein eigener Status, nacheinander: schlichter Text als Textstatus, sonst Foto bzw. Video (Videos erst ab Stufe
 * 18). Liefert, wie viele am Ende der Liste nicht gesendet sind (0 = alles, auch wenn das Handy keine Videos kann).
 */
async function postStatuses(list, alsoNet) {
  const media = list.filter((it) => it.text != null || /^image\//.test(it.mime) || (/^video\//.test(it.mime) && canUse('storyVideo')));
  if (media.length < list.length) toast(lockTitle('storyVideo', t('status_video')));
  if (!media.length) return 0;
  let posted = 0;
  SP.posting = true;
  for (const it of media) {
    toast(media.length > 1 ? t('status_posting_n', { n: posted + 1, count: media.length }) : t('status_posting'));
    SP.upload = 0;
    paintStoryProgress();
    try {
      if (it.text != null) await api.rpc('storyPost', { text: it.text, background: it.background, font: it.font, ...(alsoNet && S.storiesNet ? { alsoNet: true } : {}) });
      else {
        await api.postStoryImage({
          token: it.token,
          bytes: it.bytes,
          name: it.name,
          mime: it.mime,
          size: it.size,
          caption: it.caption,
          alsoNet,
          trimStartMs: it.trimStartMs,
          trimEndMs: it.trimEndMs,
          overlays: it.overlays,
          strokes: it.strokes,
          overlay: it.overlay,
          music: it.music,
          linkCard: it.linkCard,
        });
      }
      posted++;
    } catch (e) {
      toast(errorText(e));
      break;
    } finally {
      SP.upload = null;
    }
  }
  SP.posting = false;
  SP.phone = null;
  paintStoryProgress();
  if (posted === media.length) toast(t('status_posted'));
  if (posted) loadStories();
  return posted < media.length ? list.length - list.indexOf(media[posted]) : 0;
}

// ------------------------------------------------------------------ Bild laden und bearbeiten

/** Ein Anhang, wie er jetzt ist (also zugeschnitten), als Bild zum Zeichnen – nie aus einer fremden Adresse (sonst ließe das Canvas nichts heraus). */
async function itemBitmap(o) {
  let blob = null;
  if (o.bytes) blob = new Blob([o.bytes], { type: o.mime });
  else if (o.token && api.localBytes) blob = new Blob([await api.localBytes(o.token)], { type: o.mime });
  if (blob) return createImageBitmap(blob, { imageOrientation: 'from-image' });
  // Im Browser: blob:-Adresse derselben Seite.
  const img = new Image();
  img.src = o.url;
  await img.decode();
  return createImageBitmap(img);
}

/** Das Original eines Anhangs als Bild zum Zuschneiden. */
async function sourceBitmap(item) {
  const o = item.original || item;
  if (o.bitmap) return o.bitmap;
  const bitmap = await itemBitmap(o);
  o.bitmap = bitmap;
  if (!item.original) item.original = o === item ? { token: item.token, bytes: item.bytes, url: item.url, name: item.name, mime: item.mime, size: item.size, bitmap } : o;
  return bitmap;
}

/** Breite und Höhe nach Drehung um rot Vierteldrehungen im Uhrzeigersinn. */
function rotatedSize(bitmap, rot) {
  return rot % 2 ? [bitmap.height, bitmap.width] : [bitmap.width, bitmap.height];
}

/** Gedrehtes Bild ins Canvas (Kontext g), Ursprung oben links des gedrehten Bildes. */
function drawRotated(g, bitmap, rot, scale = 1) {
  const [rw, rh] = rotatedSize(bitmap, rot);
  g.save();
  g.scale(scale, scale);
  if (rot === 1) {
    g.translate(rw, 0);
    g.rotate(Math.PI / 2);
  } else if (rot === 2) {
    g.translate(rw, rh);
    g.rotate(Math.PI);
  } else if (rot === 3) {
    g.translate(0, rh);
    g.rotate(-Math.PI / 2);
  }
  g.drawImage(bitmap, 0, 0);
  g.restore();
}

/**
 * Zuschnitt übernehmen: neue Bilddatei aus dem Original (gedreht, zugeschnitten). Unverändert (ganzes Bild, nicht gedreht)
 * gilt wieder das Original.
 */
async function applyEdit(item, bitmap, { rot, crop, ratioKey }) {
  const o = item.original;
  const untouched = rot === 0 && crop.x <= 0.0005 && crop.y <= 0.0005 && crop.w >= 0.999 && crop.h >= 0.999;
  if (untouched) {
    if (item.url && item.url !== o.url) URL.revokeObjectURL(item.url);
    Object.assign(item, { token: o.token, bytes: o.bytes, url: o.url, name: o.name, mime: o.mime, size: o.size, edit: null });
    return;
  }
  const [rw, rh] = rotatedSize(bitmap, rot);
  const sx = Math.round(crop.x * rw);
  const sy = Math.round(crop.y * rh);
  const sw = Math.max(1, Math.round(crop.w * rw));
  const sh = Math.max(1, Math.round(crop.h * rh));
  const canvas = document.createElement('canvas');
  canvas.width = sw;
  canvas.height = sh;
  const g = canvas.getContext('2d');
  g.translate(-sx, -sy);
  drawRotated(g, bitmap, rot);
  const png = o.mime === 'image/png';
  const blob = await new Promise((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error(t('photo_unavailable')))), png ? 'image/png' : 'image/jpeg', 0.92));
  const data = new Uint8Array(await blob.arrayBuffer());
  if (item.url && item.url !== o.url) URL.revokeObjectURL(item.url);
  const base = (o.name || 'image').replace(/\.[^.]*$/, '');
  Object.assign(item, { token: undefined, bytes: data, url: URL.createObjectURL(blob), mime: blob.type, size: data.length, name: `${base}.${png ? 'png' : 'jpg'}`, edit: { rot, crop: { ...crop }, ratioKey } });
}

/**
 * Editor zum Zuschneiden und Drehen in host: Bild als Canvas, darüber der Rahmen (Anteile 0…1 des gedrehten Bildes).
 * Ziehen im Rahmen verschiebt ihn, an Ecken und Kanten ändert es die Größe (mit festem Seitenverhältnis nur an den Ecken).
 */
function cropEditor(host, bitmap, edit, onChange) {
  let rot = edit?.rot || 0;
  let rect = { ...(edit?.crop || FULL_CROP) };
  let ratioKey = edit?.ratioKey || 'free';
  let ratio = CROP_RATIOS.find(([k]) => k === ratioKey)?.[1] ?? null;
  const canvas = h('canvas', { class: 'crop-canvas' });
  // Abgedunkelt wird in einer eigenen, beschnittenen Ebene – die Griffe am Rahmen dürfen über den Bildrand ragen.
  const hole = h('div', { class: 'crop-hole' });
  const box = h('div', { class: 'crop-box' });
  const wrap = h('div', { class: 'crop-wrap' }, canvas, h('div', { class: 'crop-shade' }, hole), box);
  host.replaceChildren(wrap);

  /** Anteil der Höhe je Anteil der Breite bei festem Seitenverhältnis. */
  const k = () => {
    const [rw, rh] = rotatedSize(bitmap, rot);
    return rw / (rh * ratio);
  };
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  /** Größter Rahmen mit dem Seitenverhältnis, mittig im Bild (bzw. um die Mitte des bisherigen). */
  function fitRatio() {
    if (!ratio) return;
    const kk = k();
    let w = 1;
    let hh = kk;
    if (hh > 1) {
      hh = 1;
      w = 1 / kk;
    }
    const cx = rect.x + rect.w / 2;
    const cy = rect.y + rect.h / 2;
    rect = { x: clamp(cx - w / 2, 0, 1 - w), y: clamp(cy - hh / 2, 0, 1 - hh), w, h: hh };
  }

  function layout() {
    const [rw, rh] = rotatedSize(bitmap, rot);
    // Platz der Fläche, nicht des Bildes: Die Fläche wächst nicht mit (style.css: minmax(0, 1fr), overflow hidden).
    const maxW = Math.max(80, host.clientWidth - 64);
    const maxH = Math.max(80, host.clientHeight - 48);
    const scale = Math.min(maxW / rw, maxH / rh);
    const cw = Math.round(rw * scale);
    const ch = Math.round(rh * scale);
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    canvas.width = Math.round(cw * dpr);
    canvas.height = Math.round(ch * dpr);
    canvas.style.width = `${cw}px`;
    canvas.style.height = `${ch}px`;
    wrap.style.width = `${cw}px`;
    wrap.style.height = `${ch}px`;
    const g = canvas.getContext('2d');
    g.clearRect(0, 0, canvas.width, canvas.height);
    drawRotated(g, bitmap, rot, scale * dpr);
    paint();
  }

  function paint() {
    const pos = { left: `${rect.x * 100}%`, top: `${rect.y * 100}%`, width: `${rect.w * 100}%`, height: `${rect.h * 100}%` };
    Object.assign(box.style, pos);
    Object.assign(hole.style, pos);
    box.classList.toggle('fixed', !!ratio);
  }

  // Griffe: Ecken immer, Kanten nur frei; dazu die Drittel-Linien.
  box.append(
    h('i', { class: 'crop-grid v1' }),
    h('i', { class: 'crop-grid v2' }),
    h('i', { class: 'crop-grid h1' }),
    h('i', { class: 'crop-grid h2' }),
    ...['nw', 'ne', 'sw', 'se', 'n', 'e', 's', 'w'].map((d) => h('span', { class: `crop-handle ${d}`, 'data-drag': d })),
  );

  function drag(kind, start, dx, dy) {
    let { x, y, w, h: hh } = start;
    if (kind === 'move') {
      return { x: clamp(x + dx, 0, 1 - w), y: clamp(y + dy, 0, 1 - hh), w, h: hh };
    }
    let l = x;
    let tp = y;
    let r = x + w;
    let b = y + hh;
    if (kind.includes('w')) l = clamp(l + dx, 0, r - CROP_MIN);
    if (kind.includes('e')) r = clamp(r + dx, l + CROP_MIN, 1);
    if (kind.includes('n')) tp = clamp(tp + dy, 0, b - CROP_MIN);
    if (kind.includes('s')) b = clamp(b + dy, tp + CROP_MIN, 1);
    if (ratio && kind.length === 2) {
      // Fest: Höhe aus der Breite, die gegenüberliegende Ecke bleibt stehen; stößt es oben bzw. unten an, schrumpft die Breite.
      const kk = k();
      let nw = r - l;
      let nh = nw * kk;
      const top = kind.includes('n');
      const left = kind.includes('w');
      const limitH = top ? b : 1 - tp;
      if (nh > limitH) {
        nh = limitH;
        nw = nh / kk;
      }
      if (nw < CROP_MIN) {
        nw = CROP_MIN;
        nh = nw * kk;
      }
      if (left) l = r - nw;
      else r = l + nw;
      if (top) tp = b - nh;
      else b = tp + nh;
    }
    return { x: l, y: tp, w: r - l, h: b - tp };
  }

  let active = null;
  wrap.addEventListener('pointerdown', (e) => {
    const kind = e.target.dataset?.drag || (e.target === box || box.contains(e.target) ? 'move' : null);
    if (!kind || (ratio && kind.length === 1 && kind !== 'move' && ['n', 'e', 's', 'w'].includes(kind))) return;
    e.preventDefault();
    wrap.setPointerCapture(e.pointerId);
    active = { kind, x: e.clientX, y: e.clientY, start: { ...rect } };
  });
  wrap.addEventListener('pointermove', (e) => {
    if (!active) return;
    const dx = (e.clientX - active.x) / wrap.clientWidth;
    const dy = (e.clientY - active.y) / wrap.clientHeight;
    rect = drag(active.kind, active.start, dx, dy);
    paint();
  });
  const end = () => {
    active = null;
  };
  wrap.addEventListener('pointerup', end);
  wrap.addEventListener('pointercancel', end);

  const resize = new ResizeObserver(() => layout());
  resize.observe(host);
  if (ratio) fitRatio();
  layout();

  return {
    bitmap,
    get ratioKey() {
      return ratioKey;
    },
    state: () => ({ rot, crop: { ...rect }, ratioKey }),
    /** Gegen den Uhrzeigersinn: Ein Punkt (u, v) wandert nach (v, 1 − u) – der Rahmen mit. */
    rotate() {
      rot = (rot + 3) % 4;
      rect = { x: rect.y, y: 1 - rect.x - rect.w, w: rect.h, h: rect.w };
      if (ratio) fitRatio();
      layout();
    },
    setRatio(key, value) {
      ratioKey = key;
      ratio = value;
      if (ratio) fitRatio();
      paint();
      onChange();
    },
    reset() {
      rot = 0;
      rect = { ...FULL_CROP };
      ratioKey = 'free';
      ratio = null;
      layout();
      onChange();
    },
    dispose() {
      resize.disconnect();
    },
  };
}

// ------------------------------------------------------------------ Status-Datenschutz (Stufe 18)

/** Wer meine Status sieht – vom Handy (wie „Status-Datenschutz“ in der App); null, solange unbekannt. */
async function loadStoryPrivacy() {
  if (!canUse('storyPrivacy')) return null;
  try {
    S.storyPrivacy = await api.rpc('storyPrivacy');
  } catch {
    // Ältere App oder keine Verbindung: Die Pille sagt dann nur „Status (Kontakte)“.
  }
  return S.storyPrivacy;
}

/** Beschriftung der Pille unten links: „Status (Kontakte)“, „… außer 3“, „Status (nur 2)“. */
function storyPrivacyLabel() {
  const p = S.storyPrivacy;
  if (p?.mode === 'except' && p.except?.length) return t('status_to_except', { count: p.except.length });
  if (p?.mode === 'only') return t('status_to_only', { count: p.only?.length || 0 });
  return t('status_to_contacts');
}

/**
 * „Status-Datenschutz“ wie in der App: Meine Kontakte, Meine Kontakte außer …, Nur teilen mit … – die Auswahl der
 * Kontakte gleich dazu. Gespeichert auf dem Handy (gilt auch für Status, die man dort postet); danach onChange.
 */
async function storyPrivacyDialog(onChange = () => {}) {
  closeFloating();
  const [privacy, contacts] = await Promise.all([loadStoryPrivacy(), api.rpc('contacts').then((r) => r.contacts.filter((c) => !c.blocked)).catch(() => [])]);
  if (!privacy) {
    toast(lockTitle('storyPrivacy', t('status_privacy')));
    return;
  }
  const save = async (next) => {
    try {
      await api.rpc('storyPrivacySet', next);
      S.storyPrivacy = { ...S.storyPrivacy, ...next };
      onChange();
    } catch (e) {
      toast(errorText(e));
    }
  };
  const row = (mode, title, sub) =>
    h(
      'label',
      { class: 'set-row radio sp-row' },
      h('input', {
        type: 'radio',
        name: 'story-privacy',
        checked: privacy.mode === mode,
        onchange: () => {
          if (mode === 'contacts') {
            overlay.remove();
            save({ mode, except: privacy.except || [], only: privacy.only || [] });
            return;
          }
          overlay.remove();
          const list = mode === 'except' ? privacy.except || [] : privacy.only || [];
          // Gespeicherte Einträge, die die Kontaktliste nicht (mehr) zeigt (gelöschte Kontakte), bleiben – wie in der App.
          const hidden = list.filter((key) => !contacts.some((c) => c.key === key));
          pickContacts(
            t(mode === 'except' ? 'status_except_title' : 'status_only_title'),
            contacts,
            (keys) => save({ mode, ...(mode === 'except' ? { except: [...keys, ...hidden] } : { only: [...keys, ...hidden] }) }),
            t('done'),
            { selected: list, allowEmpty: mode === 'except' },
          );
        },
      }),
      h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, title), h('span', { class: 'set-sub' }, sub)),
      mode !== 'contacts' ? icon('right', 'set-chev') : null,
    );
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog sp-dialog', role: 'dialog' },
      h('h3', {}, t('status_privacy')),
      // Gruppen wie in den Einstellungen bzw. in der App (StoryPrivacyScreen): die Frage als Titel über der Auswahl.
      h(
        'div',
        { class: 'settings-list', 'data-page': 'status-privacy' },
        h('div', { class: 'list-label' }, t('status_privacy_question')),
        h(
          'div',
          { class: 'set-choice', role: 'radiogroup', 'aria-label': t('status_privacy_question') },
          row('contacts', t('status_privacy_contacts'), t('status_privacy_contacts_sub')),
          row('except', t('status_privacy_except'), privacy.except?.length ? t('status_privacy_n_excluded', { count: privacy.except.length }) : t('status_privacy_except_sub')),
          row('only', t('status_privacy_only'), privacy.only?.length ? t('status_privacy_n_included', { count: privacy.only.length }) : t('status_privacy_only_sub')),
        ),
        // Speichern und Weiterleiten (nur, wenn das Handy es kennt – ältere schicken allowSave nicht mit).
        typeof privacy.allowSave === 'boolean'
          ? setToggle({
              title: t('status_allow_save'),
              sub: t('status_allow_save_sub'),
              checked: privacy.allowSave,
              cls: 'sp-save',
              onChange: (v) => {
                privacy.allowSave = v;
                save({ mode: privacy.mode, allowSave: v });
              },
            })
          : null,
        h('p', { class: 'sp-note' }, t('status_privacy_note')),
      ),
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('close'))),
    ),
  );
  overlayRoot().append(overlay);
}

