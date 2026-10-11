'use strict';
/* global S, h, icon, t, api, toast, errorText, canUse, loadMedia, mediaSource, setImageSource, openPanel, renderPanel, openViewer, openMessageFile,
   saveMessageFile, jumpTo, closePanel, bytes, duration, isVideo, KIND, MeshImageFile, MeshI18n */

/*
 * „Medien, Links und Doks“ eines Chats wie in der App (ui/chat/MediaGalleryScreen.kt): in der Info rechts eine Karte mit
 * Anzahl und den neuesten Fotos, ein Klick öffnet die Übersicht in derselben Leiste – Reiter Medien (Raster nach Monaten),
 * Dokumente und Links. Die Einträge kommen seitenweise vom Handy (Stufe 16, Anfrage „gallery“, neueste zuerst); Fotos und
 * Videos öffnen das Vollbild zum Durchblättern, mit „Im Chat zeigen“.
 */

const GALLERY_PAGE = 60;

/** Karte in der Kontakt-, Gruppen- bzw. Netz-Info: Titel, Anzahl, bis zu vier neueste Fotos und Videos. */
function galleryCard(chat) {
  if (!chat || !canUse('gallery')) return null;
  const count = h('span', { class: 'info-value' });
  const strip = h('div', { class: 'gallery-strip', hidden: true });
  const card = h(
    'div',
    { class: 'info-card gallery-card' },
    h('button', { class: 'info-action', onclick: () => openGallery('media') }, icon('gallery'), h('span', {}, t('media_links_docs')), count, icon('right', 'set-chev')),
    strip,
  );
  api
    .rpc('gallery', { chat, tab: 'media', limit: 4 })
    .then((r) => {
      if (r.counts) count.textContent = String(r.counts.total);
      if (!r.items?.length) return;
      strip.hidden = false;
      strip.replaceChildren(...r.items.map((m) => galleryTile(m, () => openGallery('media', m.id))));
    })
    .catch(() => {});
  return card;
}

/** Übersicht öffnen (Reiter tab); openId: danach gleich dieses Foto bzw. Video im Vollbild. */
function openGallery(tab, openId = null) {
  S.gallery = { chat: S.open, tab, items: [], more: true, loading: false, counts: S.gallery?.chat === S.open ? S.gallery.counts : null, seq: 0, openId };
  openPanel('gallery');
}

function renderGalleryPanel(panel) {
  const g = S.gallery;
  if (!g || g.chat !== S.open) {
    S.panel = 'info';
    renderPanel();
    return;
  }
  const tabs = [
    ['media', t('gallery_media'), g.counts?.media],
    ['docs', t('gallery_docs'), g.counts?.docs],
    ['links', t('gallery_links'), g.counts?.links],
  ];
  const body = h('div', { class: 'panel-body gallery-body', id: 'gallery-body', onscroll: (e) => nearEnd(e.currentTarget) && loadGallery() });
  panel.replaceChildren(
    h(
      'div',
      { class: 'panel-head' },
      h('button', { class: 'icon-btn', title: t('back'), 'aria-label': t('back'), onclick: () => openPanel('info') }, icon('back')),
      h('h3', {}, t('media_links_docs')),
    ),
    h(
      'div',
      { class: 'gallery-tabs', role: 'tablist' },
      tabs.map(([key, label, n]) =>
        h(
          'button',
          { class: g.tab === key ? 'on' : '', role: 'tab', 'aria-selected': String(g.tab === key), onclick: () => switchGalleryTab(key) },
          label,
          typeof n === 'number' ? h('span', { class: 'gallery-n' }, String(n)) : null,
        ),
      ),
    ),
    body,
  );
  fillGallery(body);
  if (!g.items.length && g.more && !g.loading) loadGallery();
}

function switchGalleryTab(tab) {
  const g = S.gallery;
  if (!g || g.tab === tab) return;
  S.gallery = { ...g, tab, items: [], more: true, loading: false, seq: g.seq + 1, openId: null };
  renderPanel();
}

const nearEnd = (el) => el.scrollTop + el.clientHeight > el.scrollHeight - 400;

/** Nächste Seite vom Handy – hinter dem ältesten geladenen Eintrag. */
async function loadGallery() {
  const g = S.gallery;
  if (!g || g.loading || !g.more) return;
  g.loading = true;
  const seq = g.seq;
  const last = g.items.at(-1);
  const params = { chat: g.chat, tab: g.tab, limit: GALLERY_PAGE };
  if (last) Object.assign(params, { beforeTime: last.time, beforeId: last.id });
  const body = document.getElementById('gallery-body');
  if (body && !g.items.length) body.replaceChildren(h('div', { class: 'spinner center' }));
  try {
    const r = await api.rpc('gallery', params);
    if (S.gallery !== g || g.seq !== seq) return;
    g.items.push(...(r.items || []));
    g.more = !!r.more;
    if (r.counts) {
      const fresh = !g.counts;
      g.counts = r.counts;
      // Erste Zahlen: Reiter mit Anzahl neu zeichnen (die Liste bleibt).
      if (fresh && S.panel === 'gallery') {
        g.loading = false;
        renderPanel();
        return;
      }
    }
  } catch (e) {
    g.more = false;
    toast(errorText(e));
  }
  g.loading = false;
  const el = document.getElementById('gallery-body');
  if (!el || S.gallery !== g) return;
  fillGallery(el);
  if (g.openId) {
    const id = g.openId;
    g.openId = null;
    openGalleryViewer(id);
  }
  // Füllt die erste Seite die Leiste nicht, gleich weiterladen.
  if (g.more && nearEnd(el)) loadGallery();
}

/**
 * Einträge in die Übersicht bringen. Neue Seiten werden nur angehängt (Monat bzw. Liste fortgesetzt) – vorher entstanden
 * bei jeder Seite alle Kacheln neu. body._shown zählt, was schon steht; ein neuer Aufbau der Leiste beginnt von vorn.
 */
function fillGallery(body) {
  const g = S.gallery;
  body.querySelector(':scope > .gallery-more')?.remove();
  if (!g.items.length) {
    body._shown = 0;
    body.replaceChildren(g.more ? h('div', { class: 'spinner center' }) : h('div', { class: 'empty-list' }, t(`gallery_empty_${g.tab}`)));
    return;
  }
  if (!body._shown || body._tab !== g.tab || body._shown > g.items.length) {
    body._shown = 0;
    body._tab = g.tab;
    body.replaceChildren();
  }
  const fresh = g.items.slice(body._shown);
  body._shown = g.items.length;
  if (g.tab === 'media') appendMediaSections(body, fresh);
  else {
    const list = body.querySelector(':scope > .gallery-list') || body.appendChild(h('div', { class: 'gallery-list' }));
    list.append(...fresh.map(g.tab === 'docs' ? docRow : linkRow));
  }
  if (g.more) body.append(h('div', { class: 'gallery-more' }, h('div', { class: 'spinner center' })));
}

const galleryMonth = new Intl.DateTimeFormat(MeshI18n.locale, { month: 'long', year: 'numeric' });

/** Raster je Monat, neueste zuerst – wie die Galerie am Handy; ein angefangener Monat wird fortgesetzt. */
function appendMediaSections(body, items) {
  let grid = [...body.querySelectorAll(':scope > .gallery-grid')].pop() || null;
  let label = grid?._label ?? null;
  for (const m of items) {
    const month = galleryMonth.format(new Date(m.time));
    if (month !== label) {
      label = month;
      grid = h('div', { class: 'gallery-grid' });
      grid._label = month;
      body.append(h('div', { class: 'list-label gallery-month' }, month), grid);
    }
    grid.append(galleryTile(m, () => openGalleryViewer(m.id)));
  }
}

function isGalleryVideo(m) {
  return m.kind === KIND.FILE && isVideo(m.file?.mime);
}

/**
 * Bilder der Übersicht laden: nur Kacheln, die (gleich) zu sehen sind, und höchstens GALLERY_PARALLEL zugleich – mit
 * 60 Fotos auf einmal liefen Anfragen sonst ins Zeitlimit und Kacheln blieben leer. Schlägt eins fehl, noch einmal nach
 * kurzer Zeit; danach steht ein Symbol da, ein Klick versucht es erneut.
 */
const GALLERY_PARALLEL = 4;
const GQ = { running: 0, queue: [], observer: null };

function galleryObserver() {
  if (!GQ.observer) {
    GQ.observer = new IntersectionObserver(
      (entries) => {
        for (const e of entries) {
          if (!e.isIntersecting) continue;
          GQ.observer.unobserve(e.target);
          e.target.loadTile?.();
        }
      },
      { rootMargin: '300px' },
    );
  }
  return GQ.observer;
}

function pumpGallery() {
  while (GQ.running < GALLERY_PARALLEL && GQ.queue.length) {
    const job = GQ.queue.shift();
    // Inzwischen weg (anderer Reiter, Leiste zu): nicht mehr laden.
    if (!job.tile.isConnected) continue;
    GQ.running++;
    job.run().finally(() => {
      GQ.running--;
      pumpGallery();
    });
  }
}

/**
 * Bild einer Kachel: Fotos verkleinert vom Handy, Dateien und Videos ihr Vorschaubild, GIFs ohne Vorschaubild die Datei –
 * dieselben wie im Chat (mediaSource, app.js), also aus demselben Zwischenspeicher. null, wenn es keins gibt.
 */
function tileSource(m) {
  const source = mediaSource(m);
  return source ? () => source.load(false) : null;
}

/** Quadratische Kachel: Foto bzw. Vorschaubild, Videos mit Dauer; ohne Bild ein Symbol. */
function galleryTile(m, onClick) {
  const img = h('img', { alt: '' });
  const video = isGalleryVideo(m);
  const tile = h(
    'button',
    { class: 'gallery-tile loading', title: m.text || '' },
    h('span', { class: 'gallery-ph' }, icon(video ? 'video' : 'image')),
    img,
    video ? h('span', { class: 'gallery-video' }, icon('video'), m.file?.ms ? duration(m.file.ms) : null) : null,
  );
  const source = tileSource(m);
  let tries = 0;
  const load = () => {
    if (!source) {
      tile.classList.replace('loading', 'broken');
      return;
    }
    tile.classList.remove('broken');
    tile.classList.add('loading');
    GQ.queue.push({
      tile,
      run: () =>
        source()
          .then((url) => {
            setImageSource(img, url);
            tile.classList.remove('loading', 'broken');
          })
          .catch(() => {
            tries++;
            if (tries < 2) setTimeout(load, 1500);
            else tile.classList.replace('loading', 'broken');
          }),
    });
    pumpGallery();
  };
  tile.loadTile = load;
  tile.onclick = (e) => {
    // Ohne Bild: noch einmal versuchen; das Vollbild öffnet trotzdem (es lädt selbst).
    if (tile.classList.contains('broken') && source) {
      tries = 0;
      load();
    }
    onClick(e);
  };
  galleryObserver().observe(tile);
  return tile;
}

/** Vollbild über die geladenen Fotos und Videos der Übersicht (älteste zuerst, wie im Chat), mit „Im Chat zeigen“. */
function openGalleryViewer(id) {
  const chat = S.gallery?.chat;
  openViewer(id, {
    items: () => [...(S.gallery?.items || [])].filter((m) => m.kind === KIND.IMAGE || isGalleryVideo(m) || MeshImageFile.showsAsImage(m)).reverse(),
    showInChat: (m) => {
      closePanel();
      jumpTo(chat, m.id, m.thread, m.time);
    },
  });
}

function fileExt(name) {
  const m = /\.([a-z0-9]{1,5})$/i.exec(name || '');
  return m ? m[1].toUpperCase() : '';
}

function galleryDate(time) {
  return new Date(time).toLocaleDateString(MeshI18n.locale, { day: 'numeric', month: 'short', year: 'numeric' });
}

/** „Im Chat zeigen“ an einer Zeile (Dokumente, Links). */
function showInChatBtn(m) {
  const chat = S.gallery?.chat;
  return h(
    'button',
    {
      class: 'icon-btn',
      title: t('show_in_chat'),
      'aria-label': t('show_in_chat'),
      onclick: (e) => {
        e.stopPropagation();
        closePanel();
        jumpTo(chat, m.id, m.thread, m.time);
      },
    },
    icon('open'),
  );
}

function docRow(m) {
  const f = m.file || {};
  const ext = fileExt(f.name);
  return h(
    'div',
    { class: 'gallery-row', role: 'button', tabindex: '0', title: f.name || '', onclick: () => openMessageFile(m), onkeydown: (e) => e.key === 'Enter' && openMessageFile(m) },
    h('span', { class: 'gallery-doc' }, icon('doc'), ext ? h('b', {}, ext) : null),
    h('span', { class: 'gallery-text' }, h('span', { class: 'gallery-title' }, f.name || t('file')), h('span', { class: 'gallery-sub' }, [f.size ? bytes(f.size) : null, galleryDate(m.time)].filter(Boolean).join(' · '))),
    h(
      'button',
      {
        class: 'icon-btn',
        title: t('save_as'),
        'aria-label': t('save_as'),
        onclick: (e) => {
          e.stopPropagation();
          saveMessageFile(m);
        },
      },
      icon('download'),
    ),
    showInChatBtn(m),
  );
}

function linkRow(m) {
  const link = m.link || {};
  let host = link.url || '';
  try {
    host = new URL(link.url).hostname.replace(/^www\./, '');
  } catch {
    // keine gültige Adresse – dann eben so, wie sie ist
  }
  const thumb = h('span', { class: 'gallery-link-img' }, icon('link'));
  if (link.hasImage) {
    loadMedia(`${m.id}#link`, { message: m.id, link: true })
      .then((url) => {
        const img = h('img', { alt: '' });
        setImageSource(img, url);
        thumb.replaceChildren(img);
      })
      .catch(() => {});
  }
  const open = () => link.url && api.openExternal(link.url);
  return h(
    'div',
    { class: 'gallery-row link', role: 'button', tabindex: '0', title: link.url || '', onclick: open, onkeydown: (e) => e.key === 'Enter' && open() },
    thumb,
    h(
      'span',
      { class: 'gallery-text' },
      h('span', { class: 'gallery-title' }, link.title || host),
      link.description ? h('span', { class: 'gallery-desc' }, link.description) : null,
      h('span', { class: 'gallery-sub accent' }, host),
    ),
    showInChatBtn(m),
  );
}
