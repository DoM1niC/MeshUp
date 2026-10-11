'use strict';
/* global h, icon, t, KIND, canUse, MeshLazy, MeshMediaLoad, senderEl, noteHeadEl, reactionsEl, broadcastMark, statusTick, fmtTime, MeshImageFile, MeshStickerView, MeshStickerPanel, MeshStickerEditor */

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
