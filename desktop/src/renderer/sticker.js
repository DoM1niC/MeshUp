'use strict';
/* global h, icon, t, KIND, canUse, MeshLazy, MeshMediaLoad, senderEl, noteHeadEl, reactionsEl, broadcastMark, statusTick, fmtTime, MeshImageFile, MeshStickerView, MeshStickerPanel, MeshStickerEditor, api, toast, errorText, lazyImage, loadMedia */

// Sticker (Stufe 35): nur der Rahmen ohne Blase; Bild, Ansicht, Menü, Auswahl, Editor und Vertrag kommen nach (sticker*.js).
const isSticker = (m) => !!m?.sticker && canUse('stickers');
const stickerPreview = (m) => `${m.sticker.emoji || ''} ${t('sticker')}`.trim();

function stickerEl(m, showSender) {
  const open = (e) => {
    e.stopPropagation();
    MeshLazy.run('stickers', () => MeshStickerPanel.view(m));
  };
  const title = String(m.sticker.label || '').trim() || stickerPreview(m);
  const box = h('div', { class: 'sticker', 'data-emoji': m.sticker.emoji, role: 'button', tabindex: '0', title, onclick: open, onkeydown: (e) => e.key === 'Enter' && open(e) }, h('img', { draggable: 'false' }));
  // Das Bild setzt stickerview.js – beim ersten Sticker erst, wenn er zu sehen ist (dann nachgeladen).
  if (MeshLazy.ready('stickerView')) MeshStickerView.fill(box, m);
  else MeshMediaLoad.whenVisible(box, () => MeshLazy.run('stickerView', () => MeshStickerView.fill(box, m, true)));
  const star = m.starred && h('span', { class: 'star', title: t('starred') }, icon('star'));
  const meta = h('span', { class: 'emoji-meta' }, star, broadcastMark(m), fmtTime.format(m.time), m.outgoing && statusTick(m));
  return h('div', { class: 'note-col' }, showSender && senderEl(m), noteHeadEl(m), box, h('div', { class: 'note-meta-row' }, meta), reactionsEl(m));
}

const stickersChanged = () => typeof MeshStickerPanel !== 'undefined' && MeshStickerPanel.refresh();

// Foto (auch als Datei): „Motiv ausschneiden“ im Sticker-Editor.
const canCutOut = (m) => !m.deleted && !m.viewOnce && !m.sticker && canUse('stickers') && (m.kind === KIND.IMAGE ? !!m.image : MeshImageFile.showsAsImage(m));
const cutOutPhoto = (m) => MeshLazy.run('stickerEditor', () => MeshStickerEditor.open({ photo: m, cutout: true }));

// Geteiltes Sticker-Paket (Stufe 39): Karte wie in der App – die ersten Sticker, „Sticker-Paket“, Name, Zahl und „Hinzufügen“;
// das Paket landet bei den Stickern auf dem Handy. Ältere Handys schicken kein stickerPack, dann bleibt es der Text.
const STICKER_PACK_PREVIEWS = 4;

function stickerPackEl(m) {
  const p = m.stickerPack;
  const previews = h('div', { class: 'sticker-pack-previews' });
  for (let i = 0; i < Math.min(STICKER_PACK_PREVIEWS, Number(p.previews) || 0); i++) {
    const img = h('img', { draggable: 'false', alt: '' });
    previews.append(img);
    const key = `${m.id}#pack${i}`;
    lazyImage(img, key, () => loadMedia(key, { message: m.id, pack: i }, { urgent: false }), (url) => {
      img.src = url;
    });
  }
  if (!previews.childElementCount) previews.append(icon('sticker'));
  const count = t(p.count === 1 ? 'sticker_pack_count_one' : 'sticker_pack_count', { count: p.count });
  const button = h('button', { class: 'sticker-pack-add', type: 'button' });
  const state = () => {
    button.textContent = p.added ? t('sticker_pack_is_added') : t('sticker_pack_add');
    button.disabled = !!p.added;
  };
  button.onclick = async (e) => {
    e.stopPropagation();
    if (p.added || button.disabled) return;
    button.disabled = true;
    try {
      const r = await api.rpc('stickerPackAdd', { message: m.id });
      p.added = true;
      toast(t('sticker_pack_add_done', { name: r?.name || p.name }));
    } catch (err) {
      // Als Datei: Das Handy lädt das Paket erst – danach noch einmal.
      toast(err?.code === 'FILE_INCOMPLETE' ? t('sticker_pack_loading_phone') : t('sticker_pack_add_failed', { error: errorText(err) }));
    }
    state();
  };
  state();
  return h(
    'div',
    { class: 'card sticker-pack-card' },
    h(
      'div',
      { class: 'card-head' },
      h(
        'div',
        { class: 'card-body' },
        previews,
        h('span', { class: 'card-sub' }, t('sticker_pack')),
        h('span', { class: 'card-title' }, p.name),
        h('span', { class: 'card-sub' }, p.publisher ? `${count} · ${t('sticker_pack_by', { name: p.publisher })}` : count),
      ),
    ),
    canUse('stickerPacks') ? h('div', { class: 'card-actions' }, button) : null,
  );
}
