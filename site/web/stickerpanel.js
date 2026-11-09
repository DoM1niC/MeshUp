/*! MeshUp im Browser 0.1.0+6fabc57b – nachgeladen */

// ---- src/renderer/stickerpanel.js ----
'use strict';
/* global api, S, h, icon, t, toast, errorText, closeFloating, placeNear, overlayRoot, renderComposer, setImageSource, loadMedia, cachedMedia, fetchMedia, KIND, MeshMediaLoad,
   MeshLazy, MeshEmoji, MeshStickerMask, MeshStickerEditor, MeshStickerView, stickerPreview, menuButton, b64ToBlob, lottie, threadParams, threadRootNow */

/*
 * Sticker am Computer, nachgeladen (renderer/lazy.js, Teil „stickers“) – wie bei WhatsApp. Im Start steht nur sticker.js
 * (der Rahmen im Verlauf), das Bild setzt stickerview.js; alles andere ist hier bzw. im Editor (stickereditor.js):
 *
 *  - Reiter „Sticker“ in der Emoji-Auswahl am Eingabefeld (mount): Suche nach Emoji bzw. Wort, „Zuletzt benutzt“, Favoriten
 *    und die Pakete vom Handy („stickers“), Bilder einzeln über „stickerMedia“ (im Speicher bzw. am Computer auf der Platte).
 *    Ein Klick sendet den Sticker in den offenen Chat („stickerSend“) – als Antwort, wenn eine offen ist; Rechtsklick: zu bzw.
 *    aus den Favoriten. „Erstellen“ öffnet den Editor (stickereditor.js).
 *  - Ansicht eines Stickers aus dem Chat (view): groß, mit Emoji, Paket und Ersteller, „Zu Favoriten“ bzw. „Aus Favoriten
 *    entfernen“.
 *  - „Zu Sticker-Paket hinzufügen“ (addToPack): Paket wählen oder neues anlegen („stickerToPack“).
 *  - Lottie abspielen (playLottie): lottie-web (lottie_light, SVG, ohne Ausdrücke) – nur, solange der Sticker zu sehen ist;
 *    verschwundene werden aufgeräumt.
 *  - Menüpunkte einer Sticker-Nachricht (menuItems): „Zu Favoriten“ bzw. „Aus Favoriten entfernen“, „Zu Sticker-Paket
 *    hinzufügen“ – kommen in das schon offene Menü (actions.js).
 *
 * Vertrag mit dem Handy (Stufe 35, phonecompat.js; Handy: DesktopStickers.kt):
 *  - Nachrichten der Art 1 (Foto, Medium im Umschlag) bzw. 5 (Datei: großes animiertes WebP, Lottie) tragen
 *    sticker {id, emoji, animated, lottie, pack: {id, name, publisher} | null, fav, ready, label} – id = SHA-256 des Stickers
 *    auf dem Handy, ready = das Medium liegt dort ganz vor (sonst kommt die Nachricht erneut, sobald es geladen ist), label =
 *    Beschreibung aus dem Netz (Ersatztext). Ältere Computer sehen nur image bzw. file.
 *  - „media“ {message, sticker: true} → {mime, data}: das Medium (WebP, PNG, APNG, GIF bzw. application/x-lottie+json); noch
 *    nicht auf dem Handy: Fehler, das Handy lädt es. Standbild einer Datei wie bisher mit thumb.
 *  - „stickers“ → {recent, favorites, packs: [{id, name, publisher, stickers}]} mit Einträgen {id, emoji, animated, lottie}.
 *  - „stickerMedia“ {sticker, still?} → {mime, data} (still: Standbild animierter bzw. Lottie).
 *  - „stickerSend“ {chat, sticker, replyTo?} → {}; „stickerFav“ {fav, sticker | message} → {}; „stickerToPack“ {message,
 *    pack | newPack} → {pack}; „stickerCreate“ {upload, size, name, emoji?, pack? | newPack?, fav?, send?, replyTo?} →
 *    {sticker} (am Computer erstellt, vorher per „upload“; ohne Ziel in die Favoriten).
 *  - Die Sticker-ID heißt in Anfragen und Antworten sticker – id ist im Protokoll die Nummer der Anfrage; nur in Listen und
 *    an Nachrichten heißt sie id.
 *  - Ereignis „stickers“ (ohne Inhalt) bei jeder Änderung an Favoriten, Paketen und „Zuletzt benutzt“ – die Liste hier gilt
 *    dann nicht mehr (refresh, auch bei einer neuen Verbindung).
 */

const MeshStickerPanel = (() => {
  const M = MeshStickerMask;
  /**
   * data: Liste vom Handy ({recent, favorites, packs}) bis zum nächsten Ereignis „stickers“; seq zählt diese Ereignisse – eine
   * Antwort auf eine ältere Anfrage gilt dann nicht mehr.
   */
  const SP = { data: null, seq: 0, loading: null, view: null };

  // ------------------------------------------------------------------ Hilfen

  /** Gespeicherter Sticker (Favoriten, Pakete, Zuletzt) als Adresse. */
  const loadById = (id, urgent = true) => cachedMedia(`st:${id}`, () => fetchMedia('stickerMedia', { sticker: id }), { urgent });

  /** Bytes eines Stickers (Lottie): am Computer von der Platte, sonst direkt vom Handy. */
  async function stickerBytes(t, params) {
    if (api.mediaCachedBytes) return api.mediaCachedBytes(t, params);
    const r = await api.rpc(t, params);
    return new Uint8Array(await b64ToBlob(r.data || '', r.mime || 'application/octet-stream').arrayBuffer());
  }

  /** Zu bzw. aus den Favoriten – per Sticker-ID ({sticker}) oder aus einer Nachricht ({message}); m: an ihr gleich mitziehen. */
  async function setFav(ref, fav, m = null) {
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

  /** Menüpunkte einer Sticker-Nachricht ins offene Menü (actions.js) – vor „Löschen“; ragt es dann unten hinaus, rückt es hoch. */
  function menuItems(m, menu) {
    if (!menu.isConnected) return;
    const fav = !!m.sticker?.fav;
    const before = menu.querySelector(':scope > button.danger');
    menu.insertBefore(menuButton(fav ? t('sticker_fav_remove') : t('sticker_fav_add'), 'star', () => setFav({ message: m.id }, !fav, m), false, 'stickers'), before);
    menu.insertBefore(menuButton(t('sticker_to_pack'), 'sticker', () => addToPack(m), false, 'stickers'), before);
    const r = menu.getBoundingClientRect();
    if (r.bottom > window.innerHeight - 8) menu.style.top = `${Math.max(8, window.innerHeight - 8 - r.height)}px`;
  }

  // ------------------------------------------------------------------ Liste vom Handy

  const listOf = (a) => (Array.isArray(a) ? a.filter((s) => s && typeof s.id === 'string' && s.id) : []);

  /** {recent, favorites, packs: [{id, name, publisher, stickers}]} – gemerkt bzw. frisch vom Handy. */
  function sets() {
    if (SP.data) return Promise.resolve(SP.data);
    if (!SP.loading) {
      const seq = SP.seq;
      SP.loading = api
        .rpc('stickers')
        .then((r) => {
          const data = {
            recent: listOf(r?.recent),
            favorites: listOf(r?.favorites),
            packs: (Array.isArray(r?.packs) ? r.packs : [])
              .filter((p) => p && typeof p.id === 'string')
              .map((p) => ({ id: p.id, name: String(p.name || ''), publisher: p.publisher ? String(p.publisher) : null, stickers: listOf(p.stickers) })),
          };
          if (seq === SP.seq) SP.data = data;
          return data;
        })
        .finally(() => {
          SP.loading = null;
        });
    }
    return SP.loading;
  }

  /** Ereignis „stickers“ bzw. neue Verbindung (sticker.js stickersChanged): neu holen; eine offene Auswahl zeichnet sich neu. */
  function refresh() {
    SP.seq++;
    SP.data = null;
    if (SP.view?.isConnected) SP.view.reload();
  }

  const isFavorite = (id) => !!SP.data?.favorites.some((s) => s.id === id);

  // ------------------------------------------------------------------ Lottie

  /** Lottie-Daten (Text) je Sticker – wenige gemerkt, sie sind klein. */
  const LOTTIE = { texts: new Map(), anims: new Set(), observer: null, timer: 0 };
  const LOTTIE_KEEP = 24;

  /** Lottie als Text: Bytes vom Handy, gzip (wie Telegram-Sticker, .tgs) entpackt. */
  async function lottieText(key, load) {
    if (LOTTIE.texts.has(key)) return LOTTIE.texts.get(key);
    let bytes = await load();
    if (M.isGzip(bytes)) bytes = new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer());
    const text = new TextDecoder().decode(bytes);
    LOTTIE.texts.set(key, text);
    if (LOTTIE.texts.size > LOTTIE_KEEP) LOTTIE.texts.delete(LOTTIE.texts.keys().next().value);
    return text;
  }

  /** Läuft nur, solange es zu sehen ist; aus dem DOM verschwundene werden alle paar Sekunden aufgeräumt. */
  function track(entry) {
    LOTTIE.anims.add(entry);
    LOTTIE.observer ??= new IntersectionObserver((list) => {
      for (const x of list) {
        const e = x.target.stkLottie;
        if (!e) continue;
        e.visible = x.isIntersecting;
        if (e.visible && (e.autoplay || e.hover)) e.anim.play();
        else e.anim.pause();
      }
    });
    entry.holder.stkLottie = entry;
    LOTTIE.observer.observe(entry.holder);
    if (!LOTTIE.timer) LOTTIE.timer = setInterval(sweepLottie, 4000);
  }

  function sweepLottie() {
    for (const e of LOTTIE.anims) {
      if (e.holder.isConnected) continue;
      LOTTIE.observer.unobserve(e.holder);
      e.anim.destroy();
      LOTTIE.anims.delete(e);
    }
    if (!LOTTIE.anims.size) {
      clearInterval(LOTTIE.timer);
      LOTTIE.timer = 0;
    }
  }

  /**
   * Lottie in box abspielen (über bzw. statt img); autoplay: false spielt nur, solange die Maus darüber ist (hovered: sie ist
   * schon darüber).
   */
  async function mountLottie(box, img, text, { autoplay = true, hovered = false } = {}) {
    if (typeof lottie === 'undefined') await MeshLazy.file('vendor/lottie_light.min.js');
    if (!box.isConnected) return null;
    box.querySelector(':scope > .stk-lottie')?.remove();
    const holder = h('div', { class: 'stk-lottie', 'aria-hidden': 'true' });
    box.append(holder);
    const anim = lottie.loadAnimation({ container: holder, renderer: 'svg', loop: true, autoplay: false, animationData: JSON.parse(text), rendererSettings: { preserveAspectRatio: 'xMidYMid meet', progressiveLoad: true } });
    const entry = { anim, holder, autoplay, hover: hovered, visible: false };
    anim.addEventListener('DOMLoaded', () => {
      // Erstes Bild steht: das Standbild darunter verschwindet.
      img?.classList.add('under-lottie');
      box.classList.remove('missing');
      if (!autoplay && !entry.hover) anim.goToAndStop(0, true);
    });
    if (!autoplay) {
      box.addEventListener('mouseenter', () => {
        entry.hover = true;
        if (entry.visible) anim.play();
      });
      box.addEventListener('mouseleave', () => {
        entry.hover = false;
        anim.goToAndStop(0, true);
      });
    }
    track(entry);
    return anim;
  }

  /** Lottie-Sticker im Chat (sticker.js): Daten über „media“ mit sticker, dann in Schleife, solange zu sehen. */
  async function playLottie(box, img, m) {
    try {
      const text = await lottieText(m.sticker.id ? `st:${m.sticker.id}` : `m:${m.id}`, () => stickerBytes('media', { message: m.id, sticker: true }));
      await mountLottie(box, img, text);
    } catch {
      if (!img.getAttribute('src')) {
        box.classList.add('missing');
        box.title = t('sticker_unavailable');
      }
    }
  }

  // ------------------------------------------------------------------ Reiter „Sticker“ in der Emoji-Auswahl

  /**
   * Bild eines gespeicherten Stickers in cell – erst, wenn es (gleich) zu sehen ist. Lottie: das Standbild vom Handy
   * („stickerMedia“ mit still), unter der Maus läuft er; ohne Standbild steht Lottie selbst auf dem ersten Bild.
   */
  function cellImage(cell, s) {
    const img = h('img', { alt: '', draggable: 'false' });
    cell.append(img);
    MeshMediaLoad.whenVisible(cell, () => {
      if (s.lottie) {
        const animate = (hovered = false) =>
          lottieText(`st:${s.id}`, () => stickerBytes('stickerMedia', { sticker: s.id }))
            .then((text) => mountLottie(cell, img, text, { autoplay: false, hovered }))
            .catch(() => !img.getAttribute('src') && cell.classList.add('missing'));
        cachedMedia(`st:${s.id}#still`, () => fetchMedia('stickerMedia', { sticker: s.id, still: true }), { urgent: false })
          .then((url) => {
            setImageSource(img, url);
            cell.addEventListener('mouseenter', () => !cell.querySelector('.stk-lottie') && animate(true), { once: true });
          })
          .catch(() => animate());
        return;
      }
      loadById(s.id, false)
        .then((url) => setImageSource(img, url))
        .catch(() => cell.classList.add('missing'));
    });
  }

  /** Sticker senden: in den offenen Chat (bzw. Thread, Stufe 36), als Antwort, wenn eine offen ist. */
  async function send(s) {
    const chat = S.open;
    if (!chat) return;
    const replyTo = S.replyTo?.id || null;
    const thread = threadRootNow();
    try {
      await api.rpc('stickerSend', { chat, sticker: s.id, replyTo, ...threadParams(thread) });
      if (replyTo && S.replyTo?.id === replyTo && S.open === chat) {
        S.replyTo = null;
        renderComposer();
      }
    } catch (e) {
      toast(t('sticker_send_failed', { error: errorText(e) }));
    }
  }

  /** Rechtsklick auf einen Sticker in der Auswahl: zu bzw. aus den Favoriten. */
  function cellMenu(s, anchor, point) {
    const fav = isFavorite(s.id);
    const item = h('button', { onclick: () => {
      menu.remove();
      setFav({ sticker: s.id }, !fav);
    } }, icon('star'), h('span', {}, fav ? t('sticker_fav_remove') : t('sticker_fav_add')));
    const menu = h('div', { class: 'menu with-icons stk-menu', onclick: (e) => e.stopPropagation() }, item);
    document.querySelector('.stk-menu')?.remove();
    placeNear(menu, point ? { left: point.x, top: point.y, width: 0, height: 0, bottom: point.y, right: point.x } : anchor, false);
    const away = (e) => {
      if (menu.contains(e.target)) return;
      menu.remove();
      document.removeEventListener('pointerdown', away, true);
    };
    document.addEventListener('pointerdown', away, true);
  }

  /** Emojis zu einem Suchwort (Emoji-Suche, Daten wie in der Auswahl – lazy.js „emoji“). */
  function emojiSearch(q) {
    if (!MeshEmoji.ready()) return [];
    return MeshEmoji.search(q, { limit: 24 }).map((x) => x.entry.emoji);
  }

  /**
   * Reiter „Sticker“ in panel (der Emoji-Auswahl) vor kinds (der Leiste Emoji | Sticker) zeigen. pick(sticker): statt zu
   * senden wählen (Status-Editor) – dann ohne „Erstellen“.
   */
  function mount(panel, kinds, pick = null) {
    let view = panel.querySelector(':scope > .stk-view');
    if (!view) {
      view = build(pick);
      panel.insertBefore(view, kinds);
    } else {
      view.reload();
    }
    panel.classList.add('stickers');
    SP.view = view;
    view.querySelector('.stk-search')?.focus();
  }

  function build(pick = null) {
    const search = h('input', { class: 'ep-search stk-search', type: 'search', placeholder: t('sticker_search'), 'aria-label': t('sticker_search'), spellcheck: 'false', autocomplete: 'off' });
    const create = pick
      ? null
      : h('button', { class: 'stk-create', title: t('sticker_create_title'), onclick: () => {
          closeFloating();
          MeshLazy.run('stickerEditor', () => MeshStickerEditor.open({}));
        } }, icon('add'), h('span', {}, t('create')));
    const body = h('div', { class: 'stk-body', role: 'list' });
    const view = h('div', { class: 'stk-view' }, h('div', { class: 'ep-top' }, search, create), body);
    let data = null;
    let failed = false;

    const section = (key, title, list, note = null) =>
      h(
        'section',
        { class: 'stk-section', 'data-key': key },
        h('div', { class: 'ep-title' }, title, note ? h('span', { class: 'stk-note' }, ` · ${note}`) : null),
        h(
          'div',
          { class: 'stk-grid' },
          list.map((s) => {
            const cell = h('button', { class: 'stk-cell', 'data-id': s.id, title: s.emoji || '', 'aria-label': s.emoji ? `${t('sticker')} ${s.emoji}` : t('sticker') });
            cellImage(cell, s);
            cell.onclick = () => (pick ? pick(s) : send(s));
            cell.oncontextmenu = (e) => {
              e.preventDefault();
              cellMenu(s, cell, { x: e.clientX, y: e.clientY });
            };
            return cell;
          }),
        ),
      );

    function render() {
      const q = search.value.trim();
      if (failed && !data) {
        body.replaceChildren(h('div', { class: 'ep-empty' }, t('sticker_list_failed'), h('button', { class: 'stk-retry', onclick: () => reload() }, t('retry_load'))));
        return;
      }
      if (!data) {
        body.replaceChildren(h('div', { class: 'stk-loading' }, h('span', { class: 'spinner' })));
        return;
      }
      if (q) {
        const hits = M.searchStickers([data.recent, data.favorites, ...data.packs.map((p) => p.stickers)], q, emojiSearch);
        body.replaceChildren(hits.length ? section('search', t('sticker_results'), hits) : h('div', { class: 'ep-empty' }, t('sticker_no_results')));
        return;
      }
      const parts = [];
      if (data.recent.length) parts.push(section('recent', t('sticker_recent'), data.recent));
      if (data.favorites.length) parts.push(section('favorites', t('sticker_favorites'), data.favorites));
      for (const p of data.packs) if (p.stickers.length) parts.push(section(`pack:${p.id}`, p.name || t('stickers'), p.stickers, p.publisher));
      body.replaceChildren(...(parts.length ? parts : [h('div', { class: 'ep-empty stk-none' }, h('b', {}, t('sticker_none')), h('p', {}, t('sticker_none_hint')))]));
    }

    function reload() {
      failed = false;
      data = SP.data;
      render();
      sets()
        .then((d) => {
          data = d;
          render();
        })
        .catch(() => {
          failed = true;
          render();
        });
    }

    search.addEventListener('input', () => {
      // Suche nach Wörtern braucht die Emoji-Daten (im Browser nachgeladen).
      if (search.value.trim() && !MeshStickerMask.hasEmoji(search.value) && !MeshEmoji.ready()) MeshLazy.run('emoji', render);
      render();
      body.scrollTop = 0;
    });
    search.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        body.querySelector('.stk-cell')?.click();
      } else if (e.key === 'ArrowDown') {
        e.preventDefault();
        body.querySelector('.stk-cell')?.focus();
      }
    });
    // Pfeiltasten im Raster (vier Spalten), wie bei den Emojis.
    body.addEventListener('keydown', (e) => {
      const cell = e.target.closest?.('.stk-cell');
      if (!cell) return;
      const cells = [...body.querySelectorAll('.stk-cell')];
      const i = cells.indexOf(cell);
      const cols = Math.max(1, Math.round(body.querySelector('.stk-grid').clientWidth / cell.offsetWidth));
      const next = { ArrowRight: i + 1, ArrowLeft: i - 1, ArrowDown: i + cols, ArrowUp: i - cols }[e.key];
      if (next == null) return;
      e.preventDefault();
      if (next < 0) search.focus();
      else cells[Math.min(next, cells.length - 1)]?.focus();
    });
    view.reload = reload;
    reload();
    return view;
  }

  // ------------------------------------------------------------------ Sticker groß (Klick im Chat)

  function view(m) {
    closeFloating();
    document.querySelector('.stk-sheet-overlay')?.remove();
    const s = m.sticker;
    const img = h('img', { alt: String(s.label || '').trim() || stickerPreview(m), draggable: 'false' });
    const big = h('div', { class: 'stk-big' }, img);
    const close = () => {
      overlay.remove();
      document.removeEventListener('keydown', onKey, true);
    };
    const onKey = (e) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      close();
    };
    let fav = !!s.fav;
    const favBtn = h('button', { class: 'primary' }, fav ? t('sticker_fav_remove') : t('sticker_fav_add'));
    favBtn.onclick = async () => {
      favBtn.disabled = true;
      if (await setFav({ message: m.id }, !fav, m)) {
        fav = !fav;
        favBtn.textContent = fav ? t('sticker_fav_remove') : t('sticker_fav_add');
      }
      favBtn.disabled = false;
    };
    const pack = s.pack?.name ? h('div', { class: 'stk-pack' }, h('b', {}, s.pack.name), s.pack.publisher ? h('span', {}, s.pack.publisher) : null) : null;
    const overlay = h(
      'div',
      { class: 'overlay stk-sheet-overlay', onclick: (e) => e.target === overlay && close() },
      h(
        'div',
        { class: 'dialog stk-sheet', role: 'dialog', 'aria-label': t('sticker') },
        big,
        s.emoji ? h('div', { class: 'stk-emoji' }, s.emoji) : null,
        pack,
        s.ready ? null : h('div', { class: 'stk-note' }, t('sticker_loading_phone')),
        h('div', { class: 'buttons' }, h('button', { onclick: close }, t('close')), favBtn),
      ),
    );
    overlayRoot().append(overlay);
    document.addEventListener('keydown', onKey, true);
    favBtn.focus();
    // Standbild einer Datei, bis das Medium da ist (bzw. unter Lottie bis zum ersten Bild).
    if (m.kind === KIND.FILE && m.file?.thumb) {
      loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }).then((url) => !img.dataset.full && setImageSource(img, url), () => {});
    }
    if (!s.ready) return;
    if (s.lottie) {
      playLottie(big, img, m);
      return;
    }
    MeshStickerView.load(m).then(
      (url) => {
        img.dataset.full = '1';
        setImageSource(img, url);
      },
      () => big.classList.add('missing'),
    );
  }

  // ------------------------------------------------------------------ Zu Sticker-Paket hinzufügen

  async function addToPack(m) {
    closeFloating();
    let data = SP.data;
    const list = h('div', { class: 'stk-packs', role: 'radiogroup', 'aria-label': t('sticker_to_pack') });
    const name = h('input', { class: 'stk-pack-name', type: 'text', maxlength: '64', placeholder: t('sticker_pack_name'), 'aria-label': t('sticker_pack_name') });
    let choice = 'new';
    const add = h('button', { class: 'primary' }, t('add'));
    const radio = (value, label, sub) => {
      const input = h('input', { type: 'radio', name: 'stk-pack', value });
      input.onchange = () => {
        choice = value;
        name.hidden = value !== 'new';
        if (value === 'new') name.focus();
      };
      return h('label', { class: 'stk-pack-row' }, input, h('span', {}, h('b', {}, label), sub ? h('small', {}, sub) : null));
    };
    const fill = () => {
      const packs = data?.packs || [];
      list.replaceChildren(...packs.map((p) => radio(p.id, p.name || t('stickers'), p.publisher)), radio('new', t('sticker_pack_new')));
      const first = list.querySelector('input');
      if (packs.length) {
        first.checked = true;
        choice = first.value;
        name.hidden = true;
      } else {
        list.querySelector('input[value="new"]').checked = true;
        choice = 'new';
        name.hidden = false;
      }
    };
    const close = () => overlay.remove();
    add.onclick = async () => {
      const newPack = name.value.trim();
      if (choice === 'new' && !newPack) {
        toast(t('sticker_pack_name_missing'));
        name.focus();
        return;
      }
      add.disabled = true;
      try {
        const r = await api.rpc('stickerToPack', choice === 'new' ? { message: m.id, newPack } : { message: m.id, pack: choice });
        const packName = choice === 'new' ? newPack : data?.packs.find((p) => p.id === (r?.pack || choice))?.name || '';
        toast(t('sticker_pack_added', { pack: packName }));
        close();
      } catch (e) {
        toast(errorText(e));
        add.disabled = false;
      }
    };
    name.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') add.click();
    });
    const overlay = h(
      'div',
      { class: 'overlay', onclick: (e) => e.target === overlay && close() },
      h('div', { class: 'dialog stk-pack-dialog', role: 'dialog' }, h('h3', {}, t('sticker_to_pack')), list, name, h('div', { class: 'buttons' }, h('button', { onclick: close }, t('cancel')), add)),
    );
    overlay.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') close();
    });
    list.append(h('span', { class: 'spinner small' }));
    overlayRoot().append(overlay);
    try {
      data = await sets();
    } catch {
      data = data || { packs: [] };
    }
    fill();
    if (!data.packs.length) list.prepend(h('p', { class: 'stk-note' }, t('sticker_pack_none')));
    (choice === 'new' ? name : list.querySelector('input:checked'))?.focus();
  }

  return Object.freeze({ sets, refresh, mount, view, addToPack, menuItems, playLottie, mountLottie, isFavorite });
})();

