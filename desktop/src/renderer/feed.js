'use strict';
/* global S, h, icon, t, api, avatar, toast, errorText, canUse, closeFloating, renderSidebar, refreshRail, chatTime, placeNear, dialog, simpleDialog,
   forwardDialog, sectionHead, subHead, whenShown, lazyImage, cachedMedia, fetchMedia, setImageSource, openViewer, openEmojiPanel, emojiUsed, QUICK,
   overlayRoot, fromFileList, releaseFiles, pngBytes, MEDIA, MeshFeed, MeshMediaLoad, openChat, pageHidden, setChildren, openPanel, albumOf, mediaBytes, stamp,
   MeshStoryMedia, isSticker, KIND, showSection, MeshMentions, attachMentionSuggest, fieldMentions, setFieldMentions, mentionSources,
   trimEditor, MeshImageFile, notifyPrefs, cachedUrl, setToggle, setChoice, scheduleDialog, scheduledLabel, bytes */

/*
 * Feed am Computer (Funktionsstufe 62 des Handys, docs/feeds.md) – wie der Feed der App (ui.feed): Bereich „Feed“ in der
 * Leiste links mit der Zeitleiste, darüber „Was gibt's Neues?“ und die Hashtag-Chips; Seiten für einen Beitrag mit
 * Kommentaren, den Feed eines Kontos, die Personen und einen Hashtag; „Neuer Beitrag“ als Dialog (Text, bis zu vier Fotos
 * oder ein Video – per Auswahl, Ablegen oder Einfügen). Der Computer hält nichts selbst: Jede Seite fragt das Handy
 * (Anfrage „feed“, DesktopFeeds.kt), das Ereignis „feed“ sagt, wann sie neu zu holen ist. Regeln ohne Oberfläche in
 * feedlogic.js (MeshFeed).
 *
 * Ab Stufe 63 des Handys wie in der App seither: eigene Beiträge und Kommentare bearbeiten („bearbeitet“ an der Karte), GIFs
 * posten und abspielen, ein Video vor dem Posten zuschneiden (videotrim.js), Follower erwähnen (mentionsuggest.js) und
 * Benachrichtigungen zu neuen Followern, Kommentaren, Antworten, Reaktionen und Erwähnungen (Ereignis „feedNotice“).
 *
 * Ab Stufe 64, was die App schon länger kann: Folge-Anfragen annehmen bzw. ablehnen (Personen → Follower), der „Folge
 * mir“-Link mit QR-Code (eigener Feed), Suche über der Zeitleiste, die Feed-Einstellungen des Handys (Zahnrad), Teilen mit
 * eigenem Kommentar, der Entwurf des Handys für einen neuen Beitrag, „… blockieren“ am Beitrag und fertig geladene Videos,
 * die stumm in der Karte laufen.
 *
 * Ab Stufe 65: Umfragen (in der Karte mit Balken, Prozent und Zahl – abstimmen, ändern, zurücknehmen, auch an geteilten
 * Abbildern; beim Verfassen 2 bis 6 Antworten und die Laufzeit), geplante Beiträge („Später posten“ im Dialog, Liste
 * „Geplant“ im eigenen Feed mit „Jetzt posten“ und „Löschen“) und Fotos in hoher Qualität (Schalter in den
 * Feed-Einstellungen; Karte und Vollbild zeigen die volle Datei, sobald das Handy sie hat, sonst die Vorschau mit Hinweis).
 *
 * Ab Stufe 66, was die App seither dazubekam: Umfragen mit Mehrfachauswahl (eckige Kästchen, „N Personen haben
 * abgestimmt“, Anteile bezogen auf die Abstimmenden; Schalter beim Verfassen und Planen), die eigene Umfrage vorzeitig
 * beenden und „Stimmen ansehen“ (⋮ am Beitrag bzw. ein Klick auf die Zahl der Stimmen), geplante Beiträge bearbeiten
 * („Bearbeiten“ in der Liste „Geplant“ – Text, Erwähnungen, Umfrage, Zeitpunkt; die Kopien der Medien am Handy bleiben,
 * fallen weg oder werden durch neue Dateien ersetzt). Unabhängig von der Stufe: Was die Karte nicht von selbst lädt (Fotos
 * in hoher Qualität über 8 MB, Videos über 20 MB, Fotos, die das Handy selbst noch nicht hat), trägt einen Knopf mit der
 * Größe – ein Klick lädt es mit Fortschritt in die Karte (feedLoadButton).
 *
 * Im Chat wird aus einer Nachricht, deren Link ein geteilter Beitrag ist, die Karte „Beitrag im Feed“ (feedShareEl, app.js
 * bubbleEl) – ein Klick öffnet den Beitrag hier.
 */

const FEED = {
  /** Seiten über der Zeitleiste: {kind: 'thread', author, id} | {kind: 'profile', key} | {kind: 'people'} | {kind: 'tag', tag} | {kind: 'settings'}. */
  stack: [],
  /** Neue fremde Beiträge seit dem letzten Blick (Punkt an der Leiste). */
  fresh: 0,
  /** Gewählter Hashtag-Chip über der Zeitleiste. */
  tag: null,
  /** Daten je Seite (Schlüssel feedPageKey) – die Antwort des Handys, dazu sig (zum Vergleichen) und loading/error. */
  views: new Map(),
  /** Reiter der Personen-Seite: 0 Folge ich, 1 Follower, 2 Kontakte, 3 Ausgeblendete; null = noch nicht gewählt. */
  peopleTab: null,
  /** Entwürfe der Kommentare je Beitrag: {text, answering}. */
  drafts: new Map(),
  /** Nach dem nächsten Zeichnen ans Ende der Kommentare rollen (eigener Kommentar abgeschickt). */
  scrollEnd: null,
  /** Läuft gerade „Mehr laden“ (Schlüssel der Seite)? */
  more: null,
  /** Stufe 64 – Suche über der Zeitleiste: was im Feld steht (input) und wonach gerade gefragt wird (query). */
  input: '',
  query: '',
  searchTimer: null,
  /** Stufe 64: „Videos automatisch abspielen“ laut Handy (autoplay an den Antworten) – dann laufen fertige Videos in der Karte. */
  autoplay: false,
  /** Stufe 64: Konten, deren Folge-Anfrage gemeldet wurde – ein Klick auf die Benachrichtigung führt zu den Anfragen. */
  asked: new Set(),
};

const FEED_TIMELINE = Object.freeze({ kind: 'timeline' });

function feedPage() {
  return FEED.stack[FEED.stack.length - 1] || FEED_TIMELINE;
}

function feedPageKey(page) {
  if (page.kind === 'thread') return `thread:${page.author}/${page.id}`;
  if (page.kind === 'profile') return `profile:${page.key}`;
  if (page.kind === 'tag') return `tag:${page.tag}`;
  if (page.kind === 'people') return 'people';
  if (page.kind === 'settings') return 'settings';
  return `timeline:${FEED.tag || ''}${FEED.query ? `?${FEED.query}` : ''}`;
}

/** Bereich „Feed“ öffnen (nav.js showSection): immer zuerst die Zeitleiste. */
function showFeed() {
  closeFloating();
  FEED.stack = [];
  S.sideMode = 'feed';
  renderSidebar();
  loadFeedPage();
}

/** Offen ist eine Seite über der Zeitleiste (Esc führt zurück, app.js). */
function feedPageOpen() {
  return S.sideMode === 'feed' && FEED.stack.length > 0;
}

function openFeedPage(page) {
  closeFloating();
  const top = feedPage();
  if (S.sideMode !== 'feed' || feedPageKey(top) !== feedPageKey(page)) FEED.stack.push(page);
  S.sideMode = 'feed';
  renderSidebar();
  loadFeedPage();
}

function closeFeedPage() {
  // „Ausgeblendete“ ist eine eigene Liste ohne Reiter – Zurück führt erst zu den Reitern (wie in der App).
  if (feedPage().kind === 'people' && FEED.peopleTab === 3) {
    FEED.peopleTab = 0;
    renderSidebar();
    return;
  }
  FEED.stack.pop();
  renderSidebar();
  loadFeedPage();
}

/** Beitrag im Feed öffnen – auch aus dem Chat (Karte „Beitrag im Feed“). */
function openFeedPost(author, id) {
  openFeedPage({ kind: 'thread', author, id });
}

function openFeedProfile(key) {
  openFeedPage({ kind: 'profile', key });
}

function openFeedTag(tag) {
  openFeedPage({ kind: 'tag', tag });
}

/** Anfrage „feed“ ans Handy. */
function feedRpc(action, params = {}) {
  return api.rpc('feed', { action, ...params }).then((r) => {
    // Stufe 64: Zeitleiste, Feed eines Kontos und Beitrag nennen „Videos automatisch abspielen“ des Handys.
    if (typeof r?.autoplay === 'boolean') FEED.autoplay = r.autoplay;
    return r;
  });
}

/** Ereignis „feed“ vom Handy: Zahl der neuen Beiträge, und die offene Seite neu holen. */
function onFeedEvent(m) {
  FEED.fresh = Number(m.new) || 0;
  if (S.sideMode === 'feed') whenShown('feed', () => S.sideMode === 'feed' && loadFeedPage({ quiet: true }));
  else refreshRail();
  // „Feed“ in der Info eines Kontakts (Leiste rechts) zieht nach.
  whenShown('feedInfo', refreshFeedInfo);
}

/**
 * Ereignis „feedNotice“ (Stufe 63): neuer Follower, Kommentar, Antwort, Reaktion oder Erwähnung – als Benachrichtigung wie in
 * der App, nach den Einstellungen dieses Computers (aus bzw. ohne Text). Je Beitrag und Art eine; ein Klick öffnet den
 * Beitrag bzw. den Feed des Kontos (openFeedTarget). Was das Fenster gerade zeigt (Feed offen und vorn), meldet sich nicht.
 */
function onFeedNotice(m) {
  if (!canUse('feedNotices')) return;
  const prefs = notifyPrefs();
  if (!prefs.messages) return;
  const n = MeshFeed.notice(m, prefs.preview);
  if (!n) return;
  // Stufe 64: Eine Anfrage lässt sich hier beantworten – der Klick führt dann zu Personen → Follower.
  if (m.kind === 'request') FEED.asked.add(m.key);
  if (S.focused && S.sideMode === 'feed' && !pageHidden()) return;
  // Knöpfe „Gefällt mir“ und „Antworten“ (Kommentar, Antwort, Erwähnung) – wo die Benachrichtigungen des Systems sie können.
  const act = n.act ? { ...n.act, labels: { like: t('feed_like'), reply: t('feed_reply'), hint: t('feed_comment_hint') } } : null;
  api.notify({ title: t(n.title, n.params), body: n.body, feed: n.target, tag: n.tag, avatarId: m.avatarId || null, ...(act ? { act } : {}) });
}

/**
 * Knopf an einer Benachrichtigung des Feeds (app.js onFeedNoteAction): „Gefällt mir“ setzt ❤️ auf den Kommentar bzw. Beitrag,
 * „Antworten“ schickt den dort getippten Text – ohne Text (Linux kennt keine Direktantwort) öffnet es den Beitrag.
 */
function onFeedNoteAction(v, target) {
  const a = MeshFeed.noticeAction(v);
  if (!a) return;
  if (a.kind === 'like') {
    feedRpc('react', { author: a.like.author, post: a.like.id, emoji: MeshFeed.DEFAULT_REACTION }).catch((e) => toast(errorText(e)));
  } else if (a.text) {
    feedRpc('send', { text: a.text, ...a.send })
      .then(() => S.sideMode === 'feed' && loadFeedPage({ quiet: true }))
      .catch((e) => toast(t('feed_post_failed_reason', { error: errorText(e) })));
  } else openFeedTarget(target);
}

/** Aus einer Benachrichtigung des Feeds (app.js onOpenFeed): den Beitrag bzw. den Feed des Kontos öffnen. */
function openFeedTarget(v) {
  const target = MeshFeed.noticeTarget(v);
  if (!target || !S.app?.connected || !canUse('feed')) return;
  if (target.id) openFeedPost(target.author, target.id);
  else if (FEED.asked.has(target.key) && canUse('feedRequests')) openFeedRequests();
  else openFeedProfile(target.key);
}

/** Personen → Follower: Dort stehen offene Folge-Anfragen obenan (Stufe 64). */
function openFeedRequests() {
  FEED.peopleTab = 1;
  openFeedPage({ kind: 'people' });
}

/** Zahl neuer Beiträge nachfragen, wenn das Ereignis „feed“ dieser Verbindung verpasst wurde (Seite neu geladen; app.js loadAll). */
async function loadFeedFresh() {
  try {
    FEED.fresh = Number((await feedRpc('timeline', { limit: 1 })).new) || 0;
    refreshRail();
  } catch {
    // dann beim nächsten Ereignis
  }
}

/** Was eine Seite vom Handy braucht. */
function feedRequest(page, loaded = 0) {
  const limit = MeshFeed.refreshLimit(loaded);
  if (page.kind === 'thread') return ['post', { author: page.author, post: page.id }];
  if (page.kind === 'profile') return ['author', { key: page.key, limit }];
  if (page.kind === 'people') return ['people', {}];
  if (page.kind === 'settings') return ['prefs', {}];
  if (page.kind === 'tag') return ['timeline', { tag: page.tag, limit }];
  // Stufe 64: Suchtext – Hashtag und Suche fragt das Handy in seiner Datenbank ab.
  return ['timeline', { limit, ...(FEED.tag ? { tag: FEED.tag } : {}), ...(FEED.query && canUse('feedSearch') ? { query: FEED.query } : {}) }];
}

/** Geladene Seite aufheben – höchstens MeshFeed.MAX_VIEWS, die offenen und ihre Vorgänger immer. */
function storeFeedView(key, view) {
  MeshFeed.storeView(FEED.views, key, view, [FEED_TIMELINE, ...FEED.stack].map(feedPageKey));
}

/**
 * Die offene Seite vom Handy holen und – nur wenn sich etwas geändert hat – neu zeichnen. quiet: ohne Meldung, wenn es nicht
 * geht (Auffrischen nach einem Ereignis).
 */
async function loadFeedPage({ quiet = false } = {}) {
  if (!S.app?.connected || !canUse('feed')) return;
  const page = feedPage();
  const key = feedPageKey(page);
  const old = FEED.views.get(key);
  const [action, params] = feedRequest(page, old?.posts?.length || 0);
  try {
    const r = await feedRpc(action, params);
    const sig = JSON.stringify(r);
    const changed = sig !== old?.sig;
    storeFeedView(key, { ...r, sig, error: null });
    // Die Zeitleiste ist angesehen, sobald sie hier steht (wie in der App): Der Punkt geht aus, auch am Handy.
    if (page.kind === 'timeline' && S.sideMode === 'feed' && !pageHidden()) markFeedSeen(r.new);
    if (changed && S.sideMode === 'feed' && feedPageKey(feedPage()) === key) renderSidebar();
  } catch (e) {
    if (!old) {
      storeFeedView(key, { error: errorText(e) });
      if (S.sideMode === 'feed' && feedPageKey(feedPage()) === key) renderSidebar();
    } else if (!quiet) {
      toast(errorText(e));
    }
  }
}

function markFeedSeen(count) {
  if (!(count > 0) && !(FEED.fresh > 0)) return;
  FEED.fresh = 0;
  refreshRail();
  feedRpc('seen').catch(() => {});
}

/** Weitere Beiträge hinter den geladenen (Zeitleiste, Hashtag, Feed eines Kontos). */
async function loadMoreFeed() {
  const page = feedPage();
  const key = feedPageKey(page);
  const view = FEED.views.get(key);
  if (!view?.more || !view.posts?.length || FEED.more === key) return;
  FEED.more = key;
  try {
    const [action, params] = feedRequest(page);
    const r = await feedRpc(action, { ...params, limit: MeshFeed.PAGE, ...MeshFeed.cursorOf(view.posts) });
    const now = FEED.views.get(key);
    if (now) FEED.views.set(key, { ...now, posts: MeshFeed.mergePage(now.posts, r.posts), more: !!r.more, sig: '' });
  } catch (e) {
    toast(errorText(e));
  } finally {
    FEED.more = null;
    if (S.sideMode === 'feed' && feedPageKey(feedPage()) === key) renderSidebar();
  }
}

/** Einen Beitrag in allen geladenen Seiten ersetzen (sofort sichtbar, bis das Handy den Stand schickt). */
function patchFeedPost(next) {
  const key = MeshFeed.keyOf(next);
  const swap = (p) => (p && MeshFeed.keyOf(p) === key ? next : p);
  for (const [k, v] of FEED.views) {
    if (v.posts) FEED.views.set(k, { ...v, posts: v.posts.map(swap), sig: '' });
    else if (v.post) FEED.views.set(k, { ...v, post: swap(v.post), replies: (v.replies || []).map(swap), sig: '' });
  }
  if (S.sideMode === 'feed') renderSidebar();
}

// ------------------------------------------------------------------ Bilder und Videos

function loadFeedImage(id, opts = {}) {
  return cachedMedia(`feed:${id}`, () => fetchMedia('feedMedia', { image: id }), opts);
}

/** Bild eines Beitrags in box, sobald es (gleich) zu sehen ist. */
function feedImageInto(box, id) {
  if (!id) return;
  lazyImage(box, `feed:${id}`, () => loadFeedImage(id, { urgent: false }), (url) => {
    const img = h('img', { alt: '' });
    setImageSource(img, url);
    box.prepend(img);
  });
}

async function feedImageBytes(id) {
  await loadFeedImage(id);
  const blob = MEDIA.cache.peek(`feed:${id}`)?.blob;
  if (blob) return new Uint8Array(await blob.arrayBuffer());
  if (api.mediaCachedBytes) return api.mediaCachedBytes('feedMedia', { image: id });
  throw new Error(t('photo_unavailable'));
}

/** Stufe 65 – Fotos in hoher Qualität: Schlüssel und Dateiname der vollen Datei des Fotos i von p. */
function feedFullKey(p, i) {
  return `feedfull:${MeshFeed.keyOf(p)}#${i}`;
}

function feedFullName(p, i) {
  return `MeshUp-Feed-${p.id.slice(0, 8)}-${i + 1}.jpg`;
}

/** Hat das Foto i von p eine Datei in voller Qualität ({ready, size})? Nur ab Stufe 65 des Handys – sonst null. */
function feedFullOf(p, i) {
  return canUse('feedHqPhotos') ? MeshFeed.fullPhoto(p.images?.[i]) : null;
}

/**
 * Die volle Datei eines Fotos vom Handy (Datei-Anfragen mit feed + photo, wie das Video eines Beitrags) – gemerkt wie ein
 * GIF. Hat das Handy sie selbst noch nicht ganz, stößt die Anfrage dort das Laden an und scheitert (FILE_INCOMPLETE).
 */
function loadFeedFull(p, i, urgent = true) {
  const ref = MeshFeed.photoRef(p, i);
  const name = feedFullName(p, i);
  return cachedMedia(
    feedFullKey(p, i),
    async () => {
      // Im Browser gehört die blob:-Adresse von mediaFile dem Datei-Speicher (src/web/files.js) – dann eine eigene.
      if (S.app?.web) {
        const blob = new Blob([await api.mediaBytes(ref, name)], { type: 'image/jpeg' });
        return { url: URL.createObjectURL(blob), size: blob.size, blob };
      }
      return { url: (await api.mediaFile(ref, name)).url, size: 0 };
    },
    { urgent },
  );
}

/** Bytes des Fotos i zum Speichern bzw. Kopieren: die volle Datei, wenn sie hier schon geladen ist – sonst die Vorschau. */
async function feedPhotoBytes(p, i) {
  if (feedFullOf(p, i) && cachedUrl(feedFullKey(p, i))) return api.mediaBytes(MeshFeed.photoRef(p, i), feedFullName(p, i));
  return feedImageBytes(p.images[i].id);
}

/** So oft fragt das Vollbild nach der vollen Datei, während das Handy sie noch lädt (alle 3 s). */
const FEED_FULL_TRIES = 40;

/**
 * Stufe 66 – Dateien, die der Nutzer in einer Karte angefordert hat (Schlüssel wie cachedMedia: feedfull:…, feedinline:…).
 * Für sie gilt die Grenze „von selbst laden“ nicht mehr, und die Anforderung übersteht das Neuzeichnen der Seite.
 */
const FEED_WANTED = new Set();
/** Fotos, auf deren volle Datei gerade gewartet wird (Schlüssel → bisherige Versuche) – je Datei nur ein Nachfragen. */
const FEED_WAITING = new Map();

function feedLoadBusy(button, busy) {
  button.classList.toggle('loading', busy);
  button.setAttribute('aria-busy', String(busy));
  if (!busy) setChildren(button.querySelector('.feed-load-pct'));
}

/**
 * Stufe 66 – Knopf „auf Klick laden“ an einer Kachel (liegt neben ihr in der Zelle, nicht in ihr: Die Kachel ist selbst ein
 * Knopf). label = was es kostet („HD · 12 MB“), dl = Kennung der Übertragung (MeshFeed.transferKey) für den Fortschritt,
 * busy = lädt schon (nach dem Neuzeichnen). Während des Ladens dreht der Kreis und der Anteil steht dabei (onFeedTransfer).
 */
function feedLoadButton({ dl, label, title, busy = false, onClick }) {
  const button = h(
    'button',
    { class: 'feed-load', type: 'button', title, 'aria-label': title, 'data-feed-dl': dl || '' },
    h('span', { class: 'feed-load-icon' }, icon('download')),
    h('span', { class: 'spinner small' }),
    h('span', { class: 'feed-load-label' }, label),
    h('span', { class: 'feed-load-pct' }),
  );
  button.onclick = (e) => {
    e.stopPropagation();
    if (button.classList.contains('loading')) return;
    feedLoadBusy(button, true);
    onClick(button);
  };
  if (busy) feedLoadBusy(button, true);
  return button;
}

/** Fortschritt einer Datei eines Beitrags vom Handy (media.js onTransfer, ref {feed, photo?}) an ihrem Knopf in der Karte. */
function onFeedTransfer(ev) {
  const key = MeshFeed.transferKey(ev.ref);
  if (!key) return;
  const percent = ev.done ? null : MeshFeed.transferPercent(ev);
  for (const el of document.querySelectorAll(`.feed-load[data-feed-dl="${CSS.escape(key)}"]`)) {
    const out = el.querySelector('.feed-load-pct');
    if (out) out.textContent = percent == null ? '' : t('feed_load_percent', { percent });
  }
}

/** Die volle Datei eines Fotos steht in seiner Kachel: Vorschau ersetzen, Marke und Knopf weg. */
function feedTileFull(tile, url) {
  let img = tile.querySelector(':scope > img');
  if (!img) {
    img = h('img', { alt: '' });
    tile.prepend(img);
  }
  setImageSource(img, url);
  tile.dataset.full = '1';
  delete tile.dataset.pending;
  tile.parentElement?.querySelector(':scope > .feed-load')?.remove();
}

/**
 * Die angeforderte volle Datei des Fotos i holen und in alle Kacheln setzen, die es gerade zeigen (auch nach einem
 * Neuzeichnen). retries > 0: Das Handy hat sie selbst noch nicht – die Anfrage stößt das Laden dort an, danach wird alle
 * 3 s nachgefragt (ab Stufe 66 meldet es das Handy auch selbst, dann zeichnet die Seite neu). Scheitert es endgültig,
 * steht der Knopf wieder da.
 */
function feedAwaitFull(p, i, retries = 0) {
  const key = feedFullKey(p, i);
  if (FEED_WAITING.has(key)) return;
  FEED_WAITING.set(key, 0);
  const tiles = () => document.querySelectorAll(`.feed-tile[data-full-key="${CSS.escape(key)}"]`);
  const attempt = () => {
    loadFeedFull(p, i).then(
      (url) => {
        FEED_WAITING.delete(key);
        for (const tile of tiles()) feedTileFull(tile, url);
      },
      (e) => {
        const tries = (FEED_WAITING.get(key) || 0) + 1;
        if (tries <= retries && S.app?.connected) {
          FEED_WAITING.set(key, tries);
          setTimeout(attempt, 3000);
          return;
        }
        FEED_WAITING.delete(key);
        FEED_WANTED.delete(key);
        let shown = false;
        for (const tile of tiles()) {
          const button = tile.parentElement?.querySelector(':scope > .feed-load');
          if (button) feedLoadBusy(button, false);
          shown = true;
        }
        if (shown) toast(retries > 0 ? t('feed_hq_unavailable') : errorText(e));
      },
    );
  };
  attempt();
}

/**
 * Foto in hoher Qualität im Vollbild (Stufe 65, media.js custom.view): sofort die Vorschau, dann die volle Datei. Liegt sie
 * am Handy noch nicht ganz vor, lädt das Handy sie jetzt (wie der Bildbetrachter der App) – bis dahin steht „Volle Qualität
 * lädt …“ unter der Vorschau, und es wird alle paar Sekunden nachgefragt. still() sagt, ob dieses Foto noch gezeigt wird.
 */
function feedPhotoView(p, i, still) {
  const img = h('img', { alt: '' });
  const hint = h('div', { class: 'feed-hq-loading', hidden: true }, h('span', { class: 'spinner small' }), h('span', {}, t('feed_hq_loading')));
  const wrap = h('div', { class: 'feed-photo-view' }, img, hint);
  const ready = cachedUrl(feedFullKey(p, i));
  if (ready) {
    setImageSource(img, ready);
    wrap.dataset.full = '1';
    return wrap;
  }
  let tries = 0;
  loadFeedImage(p.images[i].id).then((url) => { if (!wrap.dataset.full && still()) setImageSource(img, url); }).catch(() => {});
  const load = () => {
    if (!still() || (tries > 0 && !wrap.isConnected)) return;
    loadFeedFull(p, i)
      .then((url) => {
        hint.hidden = true;
        if (!still()) return;
        wrap.dataset.full = '1';
        setImageSource(img, url);
      })
      .catch(() => {
        if (!still()) return;
        if (tries++ < FEED_FULL_TRIES) {
          hint.hidden = false;
          setTimeout(load, 3000);
        } else {
          // Das Handy erreicht die Datei gerade nicht: Es bleibt bei der Vorschau.
          setChildren(hint, t('feed_hq_unavailable'));
        }
      });
  };
  load();
  return wrap;
}

/** Einträge für die Vollbildansicht (media.js openViewer mit custom): die Fotos eines Beitrags zum Durchblättern. */
function feedViewerItems(p) {
  const who = MeshFeed.head(p);
  return (p.images || []).map((img, i) => ({
    id: `feed:${img.id}`,
    custom: {
      title: who.name,
      time: who.at,
      load: () => loadFeedImage(img.id),
      // Stufe 65: Foto in hoher Qualität – erst die Vorschau, dann die volle Datei (feedPhotoView).
      ...(feedFullOf(p, i) ? { view: (still) => feedPhotoView(p, i, still) } : {}),
      save: async () => api.saveBytes(await feedPhotoBytes(p, i), feedFullName(p, i)),
      copy: async () => api.copyImage(await pngBytes(await feedPhotoBytes(p, i))),
    },
  }));
}

/**
 * Foto i von p in seine Kachel (cell = ihre Zelle im Raster): die Vorschau aus dem Umschlag („feedMedia“) – und ab Stufe 65,
 * wenn das Handy die Datei in voller Qualität schon ganz hat, diese: bis MeshFeed.PHOTO_INLINE_MAX von selbst, größere auf
 * Klick (Knopf „HD · Größe“ an der Kachel, mit Fortschritt). Hat das Handy sie selbst noch nicht, steht die Marke „HD“ wie
 * in der App dort – als Knopf: Ein Klick lässt das Handy sie laden, die Kachel zeigt sie, sobald sie da ist.
 */
function feedPhotoInto(tile, p, i, cell = null) {
  const img = p.images[i];
  const full = feedFullOf(p, i);
  const key = feedFullKey(p, i);
  const show = (url) => {
    // Kam die volle Datei schon, bleibt sie.
    if (tile.dataset.full) return;
    let el = tile.querySelector(':scope > img');
    if (!el) {
      el = h('img', { alt: '' });
      tile.prepend(el);
    }
    setImageSource(el, url);
  };
  const ready = full ? cachedUrl(key) : null;
  if (ready) {
    feedTileFull(tile, ready);
    return;
  }
  if (img.id) lazyImage(tile, `feed:${img.id}`, () => loadFeedImage(img.id, { urgent: false }), show);
  if (!full) return;
  tile.dataset.fullKey = key;
  const wanted = FEED_WANTED.has(key);
  const mode = MeshFeed.photoMode(img, wanted);
  if (mode === 'pending') tile.dataset.pending = '1';
  if (mode === 'auto' && !wanted) {
    MeshMediaLoad.whenVisible(tile, () => loadFeedFull(p, i, false).then((url) => tile.isConnected && feedTileFull(tile, url), () => {}));
    return;
  }
  if (!cell) return;
  // Angefordert (auch vor einem Neuzeichnen): lädt – am Handy noch nicht da: dort anstoßen und nachfragen.
  const retries = full.ready ? 0 : FEED_FULL_TRIES;
  const title = t(mode === 'pending' ? 'feed_hq_pending' : 'feed_hq_load');
  const label = full.ready && full.size > 0 ? t('feed_hq_size', { size: bytes(full.size) }) : t('feed_hq_mark');
  cell.append(
    feedLoadButton({
      dl: MeshFeed.transferKey(MeshFeed.photoRef(p, i)),
      label,
      title,
      busy: wanted,
      onClick: () => {
        FEED_WANTED.add(key);
        feedAwaitFull(p, i, retries);
      },
    }),
  );
  if (wanted) feedAwaitFull(p, i, retries);
}

/** Video eines Beitrags für die Vollbildansicht: lädt vom Handy; liegt es dort noch nicht ganz, wird es angestoßen und nachgefragt. */
function feedVideoView(p) {
  const wrap = h('div', { class: 'feed-video-view' }, h('div', { class: 'v-msg' }, h('div', { class: 'spinner' })));
  let tries = 0;
  const load = () => {
    api.mediaFile(MeshFeed.fileRef(p), `MeshUp-Feed-${p.id.slice(0, 8)}.mp4`)
      .then(({ url }) => {
        if (!wrap.isConnected) return;
        wrap.replaceChildren(h('video', { class: 'v-custom', src: url, controls: true, autoplay: true, playsinline: true }));
      })
      .catch((e) => {
        if (!wrap.isConnected) return;
        // Das Handy hat das Video selbst noch nicht ganz (große kommen erst beim Abspielen): Es lädt jetzt – gleich noch einmal.
        if (tries++ < 40) {
          setChildren(wrap, h('div', { class: 'v-msg' }, h('div', { class: 'spinner' }), h('div', {}, tries > 1 ? t('feed_video_loading') : '')));
          setTimeout(() => wrap.isConnected && load(), 3000);
          return;
        }
        setChildren(wrap, h('div', { class: 'v-msg' }, errorText(e)));
      });
  };
  // Erst laden, wenn die Ansicht steht (isConnected).
  queueMicrotask(load);
  return wrap;
}

function openFeedVideo(p) {
  const who = MeshFeed.head(p);
  const item = { id: `feedvideo:${MeshFeed.keyOf(p)}`, custom: { title: who.name, time: who.at, video: () => feedVideoView(p) } };
  openViewer(item.id, { items: () => [item] });
}

/** Fotos eines Beitrags: eins groß, zwei nebeneinander, drei bzw. vier im Raster – ein Klick öffnet die Vollbildansicht. */
function feedImagesEl(p, compact = false) {
  const images = (p.images || []).slice(0, MeshFeed.MAX_IMAGES);
  if (!images.length) return null;
  const items = feedViewerItems(p);
  return h(
    'div',
    { class: `feed-media grid-${MeshFeed.gridKind(images.length)}` },
    images.map((img, i) => {
      const tile = h('button', {
        class: 'feed-tile',
        type: 'button',
        title: t('feed_open_photo'),
        'aria-label': t('feed_open_photo'),
        style: images.length === 1 ? { aspectRatio: String(MeshFeed.ratio(img.w, img.h, 1.5, compact)) } : null,
        onclick: (e) => {
          e.stopPropagation();
          openViewer(items[i].id, { items: () => items });
        },
      });
      // Stufe 66: Die Kachel sitzt in einer Zelle – daneben hat der Knopf „laden“ Platz (ein Knopf im Knopf geht nicht).
      const cell = h('div', { class: 'feed-cell' }, tile);
      feedPhotoInto(tile, p, i, cell);
      return cell;
    }),
  );
}

/** Video eines Beitrags als Datei für die Karte (Stufe 64) – gemerkt wie ein GIF (cachedMedia), im Browser als eigene blob:-Adresse. */
function loadFeedVideo(p, urgent = false) {
  const ref = MeshFeed.fileRef(p);
  const name = `MeshUp-Feed-${p.id.slice(0, 8)}.mp4`;
  return cachedMedia(
    `feedinline:${MeshFeed.keyOf(p)}`,
    async () => {
      if (S.app?.web) {
        const blob = new Blob([await api.mediaBytes(ref, name)], { type: 'video/mp4' });
        return { url: URL.createObjectURL(blob), size: blob.size, blob };
      }
      return { url: (await api.mediaFile(ref, name)).url, size: 0 };
    },
    { urgent },
  );
}

/** Videos in den Karten laufen nur, solange sie zu sehen sind. */
const feedVideoWatch =
  typeof IntersectionObserver === 'function'
    ? new IntersectionObserver((entries) => {
        for (const e of entries) {
          if (e.isIntersecting) e.target.play?.().catch(() => {});
          else e.target.pause?.();
        }
      })
    : null;

/**
 * Stufe 64: Das Video läuft stumm in Schleife direkt in der Karte, wenn es am Handy ganz vorliegt und dort „Videos
 * automatisch abspielen“ an ist (MeshFeed.videoMode) – bis MeshFeed.VIDEO_INLINE_MAX von selbst geholt, sobald die Karte zu
 * sehen ist; größere auf Klick (Knopf mit der Größe an der Karte, mit Fortschritt – cell = die Zelle um das Video). Der
 * Klick aufs Video öffnet weiter die Vollbildansicht mit Ton. Scheitert das Laden, bleibt das Vorschaubild mit Abspielknopf.
 */
function feedInlineVideo(box, p, cell = null) {
  if (!canUse('feedInlineVideo')) return;
  const key = `feedinline:${MeshFeed.keyOf(p)}`;
  const wanted = FEED_WANTED.has(key);
  const mode = MeshFeed.videoMode(p, FEED.autoplay, wanted);
  if (mode === 'none') return;
  const show = (url) => {
    cell?.querySelector(':scope > .feed-load')?.remove();
    if (box.dataset.inline) return;
    const video = h('video', { class: 'feed-inline-video', src: url, loop: true, playsinline: true, preload: 'auto', 'aria-hidden': 'true', tabindex: '-1' });
    // Stumm, sonst dürfte es nicht von selbst anlaufen.
    video.muted = true;
    video.defaultMuted = true;
    video.autoplay = true;
    video.addEventListener('playing', () => { box.dataset.playing = '1'; }, { once: true });
    video.addEventListener('error', () => { delete box.dataset.inline; delete box.dataset.playing; video.remove(); }, { once: true });
    box.dataset.inline = '1';
    box.append(video, h('span', { class: 'feed-video-muted', title: t('feed_video_muted'), 'aria-label': t('feed_video_muted') }, icon('muted')));
    if (feedVideoWatch) feedVideoWatch.observe(video);
    else video.play().catch(() => {});
  };
  const ready = cachedUrl(key);
  if (ready) {
    show(ready);
    return;
  }
  if (mode === 'auto' && !wanted) {
    MeshMediaLoad.whenVisible(box, () => loadFeedVideo(p).then((url) => box.isConnected && show(url), () => {}));
    return;
  }
  if (!cell) return;
  // Stufe 66: zu groß, um es von selbst zu holen – auf Klick, danach läuft es in der Karte.
  const size = Number(p.video.size) || 0;
  let button = null;
  const start = () =>
    loadFeedVideo(p, true).then(
      (url) => box.isConnected && show(url),
      (e) => {
        FEED_WANTED.delete(key);
        if (!button.isConnected) return;
        feedLoadBusy(button, false);
        toast(errorText(e));
      },
    );
  button = feedLoadButton({
    dl: MeshFeed.transferKey(MeshFeed.fileRef(p)),
    label: size > 0 ? bytes(size) : t('feed_video_load'),
    title: t('feed_video_load_title'),
    busy: wanted,
    onClick: () => {
      FEED_WANTED.add(key);
      start();
    },
  });
  cell.append(button);
  if (wanted) start();
}

/** Video eines Beitrags: Vorschaubild mit Abspielknopf und Länge – ab Stufe 64 läuft ein fertiges gleich in der Karte (feedInlineVideo). */
function feedVideoEl(p, compact = false) {
  const v = p.video;
  const box = h(
    'button',
    {
      class: 'feed-video',
      type: 'button',
      title: t('feed_play_video'),
      'aria-label': t('feed_play_video'),
      style: { aspectRatio: String(MeshFeed.ratio(v.w, v.h, 16 / 9, compact)) },
      onclick: (e) => {
        e.stopPropagation();
        openFeedVideo(p);
      },
    },
    h('span', { class: 'feed-play' }, icon('play')),
    v.ms > 0 ? h('span', { class: 'feed-duration' }, MeshFeed.videoTime(v.ms)) : null,
  );
  feedImageInto(box, v.thumbId);
  // Stufe 66: in einer Zelle – daneben hat der Knopf „laden“ eines großen Videos Platz.
  const cell = h('div', { class: 'feed-media feed-cell' }, box);
  feedInlineVideo(box, p, cell);
  return cell;
}

/**
 * GIF eines Beitrags (Stufe 63) als Datei, ganz – das Bild-Element spielt es ab (stumm in Schleife, wie im Chat app.js
 * gifFile). Was scheitert (das Handy hat die Datei selbst noch nicht), wird erst nach FEED_GIF_RETRY_MS bzw. auf Klick
 * neu angefragt.
 */
const FEED_GIF_RETRY_MS = 60000;
const feedGifFailed = new Map();

function feedGifKey(p) {
  return `feedgif:${MeshFeed.keyOf(p)}`;
}

function loadFeedGif(p, urgent = true) {
  const key = feedGifKey(p);
  const failed = feedGifFailed.get(key);
  if (failed && Date.now() - failed < FEED_GIF_RETRY_MS) return Promise.reject(new Error('gif'));
  const ref = MeshFeed.fileRef(p);
  const name = `MeshUp-Feed-${p.id.slice(0, 8)}.gif`;
  const load = async () => {
    // Im Browser gehört die blob:-Adresse von mediaFile dem Datei-Speicher (src/web/files.js) – dann eine eigene.
    if (S.app?.web) {
      const blob = new Blob([await api.mediaBytes(ref, name)], { type: 'image/gif' });
      return { url: URL.createObjectURL(blob), size: blob.size, blob };
    }
    return { url: (await api.mediaFile(ref, name)).url, size: 0 };
  };
  const promise = cachedMedia(key, load, { urgent });
  promise.then(() => feedGifFailed.delete(key), () => feedGifFailed.set(key, Date.now()));
  return promise;
}

/**
 * GIF in der Karte: läuft in Schleife, sobald die Datei da ist (bis MeshImageFile.GIF_INLINE_MAX von selbst, sonst auf
 * Klick); bis dahin das erste Bild mit „GIF“. Ein Klick auf das laufende GIF öffnet die Vollbildansicht.
 */
function feedGifEl(p, compact = false) {
  const g = p.gif;
  const key = feedGifKey(p);
  const box = h(
    'button',
    { class: 'feed-media feed-video feed-gif', type: 'button', title: t('feed_gif_play'), 'aria-label': t('feed_gif_play'), style: { aspectRatio: String(MeshFeed.ratio(g.w, g.h, 4 / 3, compact)) } },
    h('span', { class: 'feed-duration feed-gif-badge' }, 'GIF'),
  );
  let img = null;
  const show = (url, animated) => {
    if (!img) {
      img = h('img', { alt: '' });
      box.prepend(img);
    }
    setImageSource(img, url);
    if (animated) box.dataset.gif = '1';
  };
  const play = (urgent) => {
    box.classList.add('loading');
    return loadFeedGif(p, urgent)
      .then((url) => show(url, true))
      .catch(() => {})
      .finally(() => box.classList.remove('loading'));
  };
  const ready = cachedUrl(key);
  if (ready) {
    show(ready, true);
  } else {
    if (g.thumbId) {
      // Kam das GIF schon, bleibt es.
      lazyImage(box, `feed:${g.thumbId}`, () => loadFeedImage(g.thumbId, { urgent: false }), (url) => !box.dataset.gif && show(url, false));
    }
    if ((Number(g.size) || 0) <= MeshImageFile.GIF_INLINE_MAX) MeshMediaLoad.whenVisible(box, () => play(false));
  }
  box.onclick = (e) => {
    e.stopPropagation();
    if (!box.dataset.gif) {
      feedGifFailed.delete(key);
      play(true);
      return;
    }
    const who = MeshFeed.head(p);
    const item = {
      id: key,
      custom: {
        title: who.name,
        time: who.at,
        load: () => loadFeedGif(p),
        save: async () => api.saveBytes(await api.mediaBytes(MeshFeed.fileRef(p), `MeshUp-Feed-${p.id.slice(0, 8)}.gif`), `MeshUp-Feed-${p.id.slice(0, 8)}.gif`),
      },
    };
    openViewer(item.id, { items: () => [item] });
  };
  return box;
}

/** Linkvorschau an einem Beitrag: eingelassene Karte wie im Chat. */
function feedLinkEl(link) {
  let host = link.url;
  try {
    host = new URL(link.url).hostname.replace(/^www\./, '');
  } catch {
    // dann die Adresse selbst
  }
  const slot = link.imageId ? h('div', { class: 'lc-img' }) : null;
  if (slot) feedImageInto(slot, link.imageId);
  return h(
    'a',
    {
      class: 'link-card feed-link',
      href: '#',
      onclick: (e) => {
        e.preventDefault();
        e.stopPropagation();
        api.openExternal(link.url);
      },
    },
    slot,
    h('div', { class: 'lc-body' }, link.title ? h('div', { class: 'lc-title' }, link.title) : null, link.description ? h('div', { class: 'lc-desc' }, link.description) : null, h('div', { class: 'lc-host' }, host)),
  );
}

/** Text eines Beitrags mit anklickbaren Links, Hashtags und (Stufe 63) Erwähnungen – ein Klick darauf öffnet den Feed des Kontos. */
function feedTextEl(text, mentions = null) {
  return h(
    'div',
    { class: 'feed-text' },
    MeshFeed.textParts(text, mentions).map((part) => {
      if (part.mention) {
        return h('a', { href: '#', class: 'mention feed-mention', 'data-mention': part.mention, onclick: (e) => { e.preventDefault(); e.stopPropagation(); openFeedProfile(part.mention); } }, part.text);
      }
      if (part.url) {
        return h('a', { href: '#', onclick: (e) => { e.preventDefault(); e.stopPropagation(); api.openExternal(part.url); } }, part.text);
      }
      if (part.tag) {
        return h('a', { href: '#', class: 'feed-tag', 'data-tag': part.tag, onclick: (e) => { e.preventDefault(); e.stopPropagation(); openFeedTag(part.tag); } }, part.text);
      }
      return part.text;
    }),
  );
}

// ------------------------------------------------------------------ Beitragskarte

/** Reaktion setzen bzw. zurücknehmen (emoji null): sofort sichtbar, das Handy schickt danach den Stand. */
function feedReact(p, emoji) {
  if (emoji) emojiUsed(emoji);
  if ((p.myReaction || null) === (emoji || null)) return;
  patchFeedPost(MeshFeed.withReaction(p, emoji));
  feedRpc('react', { author: p.author, post: p.id, emoji: emoji || null }).catch((e) => {
    toast(errorText(e));
    loadFeedPage({ quiet: true });
  });
}

/**
 * Stufe 65: in der Umfrage von p abstimmen – votes = die ganze Stimme (die gewählten Antworten, leer nimmt sie zurück).
 * Sofort mitgezählt, das Handy schickt danach den Stand. Ab Stufe 66 geht sie als options (Mehrfachauswahl), sonst als option.
 */
function feedVote(p, votes) {
  patchFeedPost(MeshFeed.withVotes(p, votes));
  feedRpc('vote', { author: p.author, post: p.id, ...MeshFeed.voteFields(votes, canUse('feedPollMulti')) })
    .catch((e) => toast(errorText(e)))
    // Auch ohne Ereignis (nichts geändert, etwa inzwischen beendet) steht danach der Stand des Handys da.
    .finally(() => loadFeedPage({ quiet: true }));
}

/** „12.03.26, 18:30“ bzw. „heute, 18:30“ für das Ende einer Umfrage. */
function feedPollEnds(ms) {
  return scheduledLabel(ms);
}

/** Stufe 66: die Umfrage an meinem Beitrag vorzeitig beenden – mit Rückfrage wie in der App; der Stand jetzt ist der Endstand. */
function feedEndPollDialog(p) {
  dialog({
    title: t('feed_poll_end_title'),
    text: t('feed_poll_end_text'),
    confirm: t('feed_poll_end'),
    onConfirm: () =>
      feedRpc('endPoll', { post: p.id })
        .then(() => {
          // Sofort gesperrt, bis das Handy den Stand schickt.
          if (p.poll) patchFeedPost({ ...p, poll: { ...p.poll, ended: true, closedAt: p.poll.closedAt || Date.now() } });
        })
        .catch((e) => toast(errorText(e)))
        .finally(() => loadFeedPage({ quiet: true })),
  });
}

/**
 * Stufe 66: „Stimmen ansehen“ – je Antwort, wer sie gewählt hat (nur der Verfasser hat das; wie FeedVotersSheet der App).
 * Ein Klick auf einen Namen öffnet dessen Feed.
 */
async function feedVotersDialog(p) {
  try {
    const view = MeshFeed.votersOf(await feedRpc('voters', { post: p.id }));
    const rows = view.groups.flatMap((g) => [
      h('div', { class: 'list-label feed-voters-option' }, t('feed_poll_votes_option', { option: g.text, count: g.people.length })),
      ...g.people.map((v) => h('button', { class: 'feed-person-row feed-voter-row', type: 'button', onclick: () => { overlay.remove(); openFeedProfile(v.key); } }, avatar(v.avatarId, 40, v.name, v.key), h('span', { class: 'feed-row-name' }, v.name))),
    ]);
    const overlay = simpleDialog(t('feed_poll_votes_view'), rows.length ? rows : [h('div', { class: 'empty-list' }, t('feed_poll_no_votes'))]);
    overlay.classList.add('feed-voters-overlay');
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Stufe 65: Umfrage eines Beitrags wie in der App (FeedParts.FeedPoll, im Stil der Umfragen im Chat): je Antwort eine Zeile,
 * die der Anteil füllt, mit Prozent und Zahl; die eigene Wahl ist hervorgehoben, noch einmal anklicken nimmt sie zurück.
 * Darunter die Zahl der Stimmen und „Endet: …“, nach Ablauf „Umfrage beendet“ (Zeilen gesperrt). Ab Stufe 66 wie die App:
 * Mehrfachauswahl mit eckigen Kästchen (jede Antwort schaltet für sich um, die Anteile beziehen sich auf alle, die
 * abgestimmt haben – darunter „N Personen haben abgestimmt“), vom Verfasser vorzeitig beendet = beendet, und an der
 * eigenen Umfrage öffnet die Zeile mit der Zahl der Stimmen „Stimmen ansehen“.
 */
function feedPollEl(p) {
  if (!canUse('feedPolls')) return null;
  const poll = MeshFeed.pollOf(p);
  if (!poll) return null;
  const rows = MeshFeed.pollRows(poll).map((r, i) => {
    const label = poll.ended ? null : t(r.mine ? 'feed_poll_unvote' : 'feed_poll_vote');
    const row = h(
      'button',
      {
        class: `poll-opt feed-poll-opt${r.mine ? ' mine' : ''}`,
        type: 'button',
        disabled: poll.ended,
        title: label,
        // Einfachauswahl rund wie ein Auswahlknopf, Mehrfachauswahl eckig wie ein Kästchen.
        ...(poll.multi ? { role: 'checkbox', 'aria-checked': String(r.mine) } : { 'aria-pressed': String(r.mine) }),
        'data-option': String(i),
        onclick: (e) => {
          e.stopPropagation();
          const votes = MeshFeed.voteNext(poll, i);
          if (votes !== undefined) feedVote(p, votes);
        },
      },
      h('span', { class: 'poll-mark' }, r.mine ? icon('check') : null),
      h('span', { class: 'poll-text' }, r.text),
      h('span', { class: 'poll-count feed-poll-count' }, h('b', {}, t('feed_poll_share', { percent: r.percent })), h('span', {}, String(r.count))),
    );
    row.style.setProperty('--share', `${r.percent}%`);
    return row;
  });
  const votes = poll.multi ? t('feed_poll_voters_n', { count: poll.voters }) : t('votes_n', { count: poll.total });
  const end = !poll.ended && poll.endsAt > 0 ? ` · ${t('feed_poll_ends', { time: feedPollEnds(poll.endsAt) })}` : '';
  // Wer wie gestimmt hat, sieht nur der Verfasser – bei ihm öffnet die Zeile die Liste (sobald es Stimmen gibt).
  const canView = poll.own && canUse('feedPollVoters') && (poll.multi ? poll.voters : poll.total) > 0;
  const foot = canView
    ? h('button', { class: 'feed-poll-foot feed-poll-votes', type: 'button', title: t('feed_poll_votes_view'), onclick: (e) => { e.stopPropagation(); feedVotersDialog(p); } }, votes + end)
    : h('div', { class: 'feed-poll-foot' }, votes + end);
  return h(
    'div',
    { class: `feed-poll${poll.ended ? ' ended' : ''}${poll.multi ? ' multi' : ''}`, role: 'group', 'aria-label': t('feed_poll') },
    h('div', { class: 'feed-poll-label' }, icon('poll'), h('span', {}, t(poll.ended ? 'feed_poll_ended' : poll.multi ? 'feed_poll_multi_label' : 'feed_poll'))),
    h('div', { class: 'poll-opts' }, rows),
    foot,
  );
}

/** Schnellauswahl wie im Chat: sechs Emoji, „+“ öffnet die ganze Auswahl. */
function openFeedReactions(p, anchor) {
  if (feedShut(anchor)) return;
  const mine = p.myReaction || null;
  const pop = h(
    'div',
    { class: 'popover feed-reactions-pop' },
    QUICK.map((emoji) =>
      h(
        'button',
        {
          class: emoji === mine ? 'mine' : '',
          title: emoji === mine ? t('remove_reaction') : t('react'),
          onclick: () => {
            closeFloating();
            feedReact(p, MeshFeed.toggleReaction(p, emoji));
          },
        },
        emoji,
      ),
    ),
    h(
      'button',
      {
        class: 'more',
        title: t('emoji_more'),
        'aria-label': t('emoji_more'),
        onclick: (e) => {
          e.stopPropagation();
          openEmojiPanel({ anchor, current: mine, onPick: (emoji) => feedReact(p, MeshFeed.toggleReaction(p, emoji)) });
        },
      },
      icon('add'),
    ),
  );
  feedPlace(pop, anchor, true);
}

function feedReactionChips(p) {
  const chips = MeshFeed.reactionChips(p);
  if (!chips.length) return null;
  return h(
    'div',
    { class: 'reactions feed-chips', role: 'group', 'aria-label': t('reactions') },
    chips.map((r) =>
      h(
        'button',
        {
          class: `reaction${r.mine ? ' mine' : ''}`,
          type: 'button',
          title: r.mine ? t('remove_reaction') : t('react_with', { emoji: r.emoji }),
          'aria-pressed': String(r.mine),
          onclick: (e) => {
            e.stopPropagation();
            feedReact(p, MeshFeed.toggleReaction(p, r.emoji));
          },
        },
        h('span', { class: 'r-emoji' }, r.emoji),
        h('span', { class: 'r-count' }, String(r.count)),
      ),
    ),
  );
}

/** „In Chat teilen“: Auswahl wie beim Weiterleiten – der Beitrag geht als Nachricht mit Karte in die Chats. */
function feedShareDialog(p) {
  forwardDialog(null, {
    title: t('feed_share_title'),
    send: (targets) => feedRpc('share', { author: p.author, post: p.id, targets }),
    done: (r) => (r.sent > 0 ? (r.skipped || r.failed?.length ? t('feed_share_partial', { sent: r.sent }) : t('feed_share_done')) : t('feed_share_failed')),
  });
}

function feedBoostDialog(p) {
  // Stufe 64: eigener Text dazu (optional) – er steht bei den Followern über dem Original.
  const withComment = canUse('feedBoostComment');
  const input = withComment ? h('textarea', { class: 'feed-boost-comment-input', rows: '3', maxlength: String(MeshFeed.MAX_TEXT), placeholder: t('feed_boost_comment'), 'aria-label': t('feed_boost_comment') }) : null;
  dialog({
    title: t('feed_boost_confirm'),
    confirm: t('feed_boost'),
    extra: input,
    onConfirm: () =>
      feedRpc('boost', { author: p.author, post: p.id, ...(input ? MeshFeed.boostFields(input.value) : {}) })
        .then(() => toast(t('feed_boosted')))
        .catch((e) => toast(errorText(e))),
  });
  input?.focus();
}

/** Stufe 64: „… blockieren“ am Beitrag (mit Rückfrage) – das Konto folgt nicht mehr, ich ihm nicht mehr, seine Beiträge verschwinden. */
function feedBlockDialog(p) {
  dialog({
    title: t('feed_block', { name: p.name }),
    text: t('feed_block_confirm', { name: p.name }),
    confirm: t('feed_block_action'),
    danger: true,
    onConfirm: () =>
      feedRpc('block', { key: p.author })
        .then(() => {
          toast(t('feed_blocked_done', { name: p.name }));
          // Der offene Beitrag bzw. Feed dieses Kontos ist damit weg: zurück zur Zeitleiste.
          const top = feedPage();
          if ((top.kind === 'thread' && top.author === p.author) || (top.kind === 'profile' && top.key === p.author)) closeFeedPage();
          else loadFeedPage({ quiet: true });
        })
        .catch((e) => toast(errorText(e))),
  });
}

function feedDeleteDialog(p) {
  const own = MeshFeed.deleteKind(p) === 'own';
  dialog({
    // Eigener Beitrag: bei allen löschen; fremder Kommentar unter einem eigenen Beitrag: bei mir und meinen Followern entfernen.
    title: t(own ? 'feed_delete_confirm' : 'feed_remove_comment_confirm'),
    confirm: t('feed_delete'),
    danger: true,
    onConfirm: () =>
      feedRpc('delete', own ? { post: p.id } : { post: p.id, author: p.author })
        .then(() => {
          // Der offene Beitrag ist weg: zurück, statt „liegt hier nicht vor“.
          const top = feedPage();
          if (top.kind === 'thread' && top.author === p.author && top.id === p.id) closeFeedPage();
          else loadFeedPage({ quiet: true });
        })
        .catch((e) => toast(errorText(e))),
  });
}

function feedMute(key, muted) {
  feedRpc('mute', { key, muted })
    .then(() => {
      if (muted) toast(t('feed_muted_done'));
      loadFeedPage({ quiet: true });
    })
    .catch((e) => toast(errorText(e)));
}

/** Wer auf meinen Beitrag reagiert hat. */
async function feedLikersDialog(p) {
  try {
    const r = await feedRpc('likers', { post: p.id });
    const rows = (r.likers || []).map((l) =>
      h(
        'button',
        { class: 'feed-person-row', type: 'button', onclick: () => { overlay.remove(); openFeedProfile(l.key); } },
        avatar(l.avatarId, 40, l.name, l.key),
        h('span', { class: 'feed-row-name' }, l.name),
        h('span', { class: 'feed-liker-emoji' }, l.emoji),
      ),
    );
    const overlay = simpleDialog(t('feed_liked_by'), rows.length ? rows : [h('div', { class: 'empty-list' }, t('feed_no_reactions'))]);
  } catch (e) {
    toast(errorText(e));
  }
}

/**
 * Umschalter für die Menüs im Feed: Hängt das offene Menü an genau diesem Knopf, schließt der erneute Klick es nur
 * (true = nicht neu öffnen). Anders als toggledShut() je Knopf – der „⋮“ eines anderen Beitrags öffnet gleich seines.
 */
function feedShut(anchor) {
  const open = anchor?._feedFloat;
  const was = !!open && open.isConnected && !open.classList.contains('leaving');
  closeFloating();
  return was;
}

function feedPlace(el, anchor, above) {
  placeNear(el, anchor, above);
  if (anchor instanceof Element) anchor._feedFloat = el;
}

function openFeedPostMenu(p, anchor, comment) {
  if (feedShut(anchor)) return;
  const item = (label, onClick, danger = false) => h('button', { class: danger ? 'danger' : '', onclick: () => { closeFloating(); onClick(); } }, label);
  // Stufe 66: an der eigenen Umfrage „Stimmen ansehen“ und – solange sie läuft – „Umfrage beenden“ (wie in der App).
  const poll = !comment && canUse('feedPolls') ? MeshFeed.pollOf(p) : null;
  const ownPoll = !!poll?.own && p.mine && !p.boost;
  const menu = h(
    'div',
    { class: 'menu feed-menu' },
    item(t('feed_share_chat'), () => feedShareDialog(p)),
    p.mine && !p.boost && p.likes > 0 ? item(t('feed_liked_by'), () => feedLikersDialog(p)) : null,
    ownPoll && canUse('feedPollVoters') ? item(t('feed_poll_votes_view'), () => feedVotersDialog(p)) : null,
    ownPoll && !poll.ended && canUse('feedPollEnd') ? item(t('feed_poll_end'), () => feedEndPollDialog(p)) : null,
    // Stufe 63: Text eines eigenen Beitrags bzw. Kommentars ändern (wie „Bearbeiten“ in der App).
    MeshFeed.canEdit(p) && canUse('feedEdit') ? item(t('edit'), () => openFeedCompose({ edit: p })) : null,
    MeshFeed.deleteKind(p) ? item(t('feed_delete'), () => feedDeleteDialog(p), true) : null,
    // Beiträge dieses Kontos aus der eigenen Zeitleiste nehmen (rückgängig unter Personen → ⋮ → Ausgeblendete).
    !comment && !p.mine ? item(t('feed_mute', { name: p.name }), () => feedMute(p.author, true)) : null,
    // Stufe 64: wie in der App direkt darunter „… blockieren“ (mit Rückfrage).
    !comment && !p.mine && canUse('feedBlock') ? item(t('feed_block', { name: p.name }), () => feedBlockDialog(p), true) : null,
  );
  feedPlace(menu, anchor, false);
}

/** Am Bild bzw. Namen eines Kontakts: „Profil öffnen“ (sein Chat mit der Info rechts) oder „Beiträge ansehen“. */
function openFeedPersonMenu(key, anchor) {
  if (feedShut(anchor)) return;
  const item = (label, onClick) => h('button', { onclick: () => { closeFloating(); onClick(); } }, label);
  feedPlace(h('div', { class: 'menu feed-menu feed-person-menu' }, item(t('feed_open_contact'), () => feedOpenChat(key, true)), item(t('feed_open_posts'), () => openFeedProfile(key))), anchor, false);
}

/**
 * Ein Beitrag als Karte: Kopf (wer, wann, bei einem geteilten „… hat geteilt“), Text, Fotos bzw. Video, Linkkarte, Reaktionen
 * und die Leiste mit Kommentieren, Im Feed teilen, Gefällt mir und In Chat teilen. open: Klick auf die Karte öffnet die
 * Unterhaltung (null = schon dort). comment: schlichter, als Kommentar unter einem Beitrag (onReply = „Antworten“, quote =
 * Bezug auf einen anderen Kommentar). inProfile: im Feed des Verfassers – Bild und Name führen dann nirgendwohin.
 */
function feedCard(p, { open = null, comment = false, inProfile = false, quote = null, onReply = null } = {}) {
  const who = MeshFeed.head(p);
  const action = (iconName, label, count, onClick, cls = '') => {
    const b = h('button', { class: `feed-action${cls ? ` ${cls}` : ''}`, type: 'button', title: label, 'aria-label': label }, icon(iconName), count > 0 ? h('span', {}, String(count)) : null);
    b.onclick = (e) => {
      e.stopPropagation();
      onClick(b);
    };
    return b;
  };
  const heart = action(p.myReaction ? 'heart' : 'heartOutline', t(p.myReaction ? 'feed_unlike' : 'feed_like'), p.likes, () => feedReact(p, MeshFeed.heartReaction(p)), p.myReaction ? 'feed-heart on' : 'feed-heart');
  // Wie „lange drücken“ in der App: Rechtsklick aufs Herz öffnet die Schnellauswahl.
  heart.oncontextmenu = (e) => {
    e.preventDefault();
    e.stopPropagation();
    openFeedReactions(p, heart);
  };
  const card = h(
    'article',
    { class: `feed-card${comment ? ' comment' : ''}${open ? ' clickable' : ''}${inProfile ? ' compact-media' : ''}`, 'data-post': MeshFeed.keyOf(p) },
    p.boost ? h('div', { class: 'feed-boosted' }, icon('repeat'), h('span', {}, p.mine ? t('feed_boosted_by_me') : t('feed_boosted_by', { name: p.name }))) : null,
    // Stufe 64: geteilt mit eigenem Kommentar – der Text des Teilenden über dem Original (wie FeedParts).
    p.boost && p.comment ? h('div', { class: 'feed-boost-comment' }, feedTextEl(p.comment)) : null,
    h(
      'div',
      { class: 'feed-head' },
      h(
        'button',
        {
          class: 'feed-person',
          type: 'button',
          disabled: inProfile,
          onclick: (e) => {
            e.stopPropagation();
            // Kontakte: Auswahl „Profil öffnen“ oder „Beiträge ansehen“; ich selbst und Unbekannte haben nur den Feed (wie die App).
            if (who.contact && who.key !== S.profile?.key) openFeedPersonMenu(who.key, e.currentTarget);
            else openFeedProfile(who.key);
          },
        },
        avatar(who.avatarId, comment ? 32 : 40, who.name, who.key),
        h('span', { class: 'feed-who' }, h('span', { class: 'feed-name' }, who.name), h('span', { class: 'feed-time' }, chatTime(who.at), !p.boost && p.editedAt > 0 ? h('span', { class: 'feed-edited' }, ` · ${t('feed_edited')}`) : null)),
      ),
      h('button', { class: 'icon-btn feed-more', type: 'button', title: t('feed_more'), 'aria-label': t('feed_more'), onclick: (e) => { e.stopPropagation(); openFeedPostMenu(p, e.currentTarget, comment); } }, icon('more')),
    ),
    h(
      'div',
      { class: 'feed-body' },
      quote ? h('div', { class: 'feed-quote' }, h('div', { class: 'feed-quote-name' }, quote.name), quote.text ? h('div', { class: 'feed-quote-text' }, quote.text) : null) : null,
      p.text ? feedTextEl(p.text, p.mentions) : null,
      // Stufe 65: die Umfrage – ihre Frage ist der Text darüber.
      comment ? null : feedPollEl(p),
      // In Profilen flacher: Hochformat wird beschnitten, ein Klick zeigt es ganz.
      p.gif ? feedGifEl(p, inProfile) : p.video ? feedVideoEl(p, inProfile) : feedImagesEl(p, inProfile),
      p.link ? feedLinkEl(p.link) : null,
    ),
    feedReactionChips(p),
    h(
      'div',
      { class: 'feed-actions' },
      comment ? null : action('chat', t('feed_comment'), p.replies, () => (open ? open() : document.getElementById('feed-comment')?.focus())),
      !comment && p.canBoost ? action('repeat', t('feed_boost'), 0, () => feedBoostDialog(p)) : null,
      heart,
      action('addReaction', t('feed_react'), 0, (b) => openFeedReactions(p, b), 'feed-react'),
      h('span', { class: 'feed-space' }),
      onReply ? h('button', { class: 'feed-reply', type: 'button', onclick: (e) => { e.stopPropagation(); onReply(); } }, t('feed_reply')) : null,
      comment ? null : action('send', t('feed_share_chat'), 0, () => feedShareDialog(p), 'feed-share'),
    ),
  );
  if (open) {
    card.addEventListener('click', (e) => {
      if (e.target.closest('a, button, .feed-media') || String(window.getSelection() || '').trim()) return;
      open();
    });
  }
  return card;
}

// ------------------------------------------------------------------ Seiten

/** Liste der offenen Seite; die Stelle bleibt beim Neuzeichnen stehen (gleiche Seite), neue Seiten beginnen oben. */
function feedListEl(key, cls, ...children) {
  const old = document.getElementById('feed-list');
  const top = old && old.dataset.page === key ? old.scrollTop : 0;
  const list = h('div', { class: `chat-list feed-list ${cls}`, id: 'feed-list', 'data-page': key, onscroll: () => { if (list.scrollHeight - list.scrollTop - list.clientHeight < 600) loadMoreFeed(); } }, ...children);
  const end = FEED.scrollEnd === key;
  if (end) FEED.scrollEnd = null;
  queueMicrotask(() => {
    list.scrollTop = end ? list.scrollHeight : top;
  });
  return list;
}

function feedLoadingEl(view) {
  if (view?.error) return h('div', { class: 'empty-list feed-error' }, view.error);
  return h('div', { class: 'empty-list' }, h('div', { class: 'spinner center' }));
}

function feedMoreEl(view, key) {
  if (!view?.more) return null;
  return h('button', { class: 'pill feed-more-btn', type: 'button', disabled: FEED.more === key, onclick: () => loadMoreFeed() }, FEED.more === key ? t('feed_loading') : t('feed_load_more'));
}

function feedPostCards(posts, opts = {}) {
  return posts.map((p) => feedCard(p, { open: () => openFeedPost(p.author, p.id), ...opts }));
}

/** Seitenleiste des Bereichs (app.js renderSidebar). */
function feedSidebar() {
  // Wer gerade einen Kommentar tippt, tippt nach dem Neuzeichnen (neuer Stand vom Handy) dort weiter.
  // Ebenso im Suchfeld über der Zeitleiste (Stufe 64).
  const typing = ['feed-comment', 'feed-search'].includes(document.activeElement?.id) ? document.activeElement : null;
  if (typing) {
    const caret = [typing.selectionStart, typing.selectionEnd];
    const field = typing.id;
    queueMicrotask(() => {
      const input = document.getElementById(field);
      input?.focus({ preventScroll: true });
      input?.setSelectionRange(...caret);
    });
  }
  const page = feedPage();
  if (page.kind === 'thread') return feedThreadEls(page);
  if (page.kind === 'profile') return feedProfileEls(page);
  if (page.kind === 'people') return feedPeopleEls();
  if (page.kind === 'tag') return feedTagEls(page);
  if (page.kind === 'settings') return feedSettingsEls();
  return feedTimelineEls();
}

/** Stufe 64: Suchtext übernehmen und die Zeitleiste damit holen – gezeichnet wird, sobald das Handy geantwortet hat. */
function applyFeedSearch() {
  clearTimeout(FEED.searchTimer);
  FEED.searchTimer = null;
  const next = MeshFeed.searchQuery(FEED.input) || '';
  if (next === FEED.query) return;
  // Das Ergebnis der vorigen Suche wird nicht aufgehoben.
  if (FEED.query) FEED.views.delete(feedPageKey(FEED_TIMELINE));
  FEED.query = next;
  if (S.sideMode !== 'feed' || feedPage().kind !== 'timeline') return;
  if (FEED.views.has(feedPageKey(FEED_TIMELINE))) renderSidebar();
  loadFeedPage();
}

/** Stufe 64: Suchfeld über der Zeitleiste – sucht im Text der Beiträge (am Handy, wie die Suche der App). */
function feedSearchEl() {
  if (!canUse('feedSearch')) return null;
  const input = h('input', { id: 'feed-search', type: 'search', maxlength: String(MeshFeed.MAX_QUERY), placeholder: t('feed_search_hint'), 'aria-label': t('feed_search_hint'), value: FEED.input });
  input.oninput = () => {
    FEED.input = input.value;
    clearTimeout(FEED.searchTimer);
    FEED.searchTimer = setTimeout(applyFeedSearch, input.value ? 300 : 0);
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      applyFeedSearch();
    } else if (e.key === 'Escape' && input.value) {
      // Escape leert erst die Suche.
      e.stopPropagation();
      input.value = '';
      FEED.input = '';
      applyFeedSearch();
    }
  };
  return h('label', { class: 'search feed-search' }, icon('search'), input);
}

/** Die Zeitleiste: oben „Was gibt's Neues?“ und der Weg zu den Personen, darunter die Hashtag-Chips und die Beiträge. */
function feedTimelineEls() {
  const key = feedPageKey(FEED_TIMELINE);
  const view = FEED.views.get(key);
  const me = S.profile;
  const composeRow = h(
    'div',
    { class: 'feed-compose-row' },
    h('button', { class: 'feed-me', type: 'button', title: t('feed_my_posts'), 'aria-label': t('feed_my_posts'), disabled: !me?.key, onclick: () => openFeedProfile(me.key) }, avatar(me?.avatarId, 44, me?.name, me?.key)),
    h('button', { class: 'feed-prompt', type: 'button', onclick: () => openFeedCompose() }, t('feed_compose_prompt')),
  );
  // Die Chips und die Zahl der Anfragen stehen auch da, solange eine Suche noch lädt (letzter bekannter Stand).
  const known = view || [...FEED.views].filter(([k]) => k.startsWith('timeline:')).map(([, v]) => v).filter((v) => v.tags).at(-1);
  const asking = canUse('feedRequests') ? MeshFeed.freshCount(known?.requests) : 0;
  const chips = MeshFeed.tagChips(known?.tags, FEED.tag);
  const setTag = (tag) => {
    FEED.tag = FEED.tag === tag ? null : tag;
    renderSidebar();
    loadFeedPage();
  };
  const filters = chips.length
    ? h(
        'div',
        { class: 'filters feed-tags', role: 'toolbar', 'aria-label': t('feed_tags') },
        chips.map((tag) => h('button', { class: `chip${tag === FEED.tag ? ' on' : ''}`, type: 'button', 'aria-pressed': String(tag === FEED.tag), 'data-tag': tag, onclick: () => setTag(tag) }, tag === FEED.tag ? icon('check', 'chip-icon') : null, h('span', {}, `#${tag}`))),
      )
    : null;
  let body;
  if (!view?.posts) {
    body = [feedLoadingEl(view)];
  } else if (!view.posts.length) {
    body = [
      FEED.query
        ? h('div', { class: 'empty-list feed-search-empty' }, t('feed_search_empty'))
        : FEED.tag
        ? h('div', { class: 'empty-list' }, t('feed_tag_empty'))
        : h('div', { class: 'feed-empty' }, h('b', {}, t('feed_empty_title')), h('span', {}, t('feed_empty_text')), h('button', { class: 'pill', type: 'button', onclick: () => openFeedPage({ kind: 'people' }) }, t('feed_find_people'))),
    ];
  } else {
    body = [...feedPostCards(view.posts), feedMoreEl(view, key)];
  }
  return [
    sectionHead(
      t('feed_title'),
      // Stufe 64: offene Folge-Anfragen als Zahl an „Personen“ – der Klick führt dann gleich zu den Followern.
      h(
        'button',
        { class: 'icon-btn feed-people-btn', title: asking ? t('feed_requests_open', { count: asking }) : t('feed_people'), 'aria-label': asking ? t('feed_requests_open', { count: asking }) : t('feed_people'), onclick: () => (asking ? openFeedRequests() : openFeedPage({ kind: 'people' })) },
        icon('group'),
        asking ? h('span', { class: 'feed-requests-badge' }, String(asking)) : null,
      ),
      canUse('feedSettings') ? h('button', { class: 'icon-btn feed-settings-btn', title: t('feed_settings'), 'aria-label': t('feed_settings'), onclick: () => openFeedPage({ kind: 'settings' }) }, icon('settings')) : null,
      h('button', { class: 'icon-btn feed-new', title: t('feed_new_post'), 'aria-label': t('feed_new_post'), onclick: () => openFeedCompose() }, icon('addCircle')),
    ),
    feedListEl(key, 'feed-timeline', composeRow, feedSearchEl(), filters, ...body),
  ];
}

/** Beiträge der eigenen Zeitleiste mit einem Hashtag. */
function feedTagEls(page) {
  const key = feedPageKey(page);
  const view = FEED.views.get(key);
  const body = !view?.posts ? [feedLoadingEl(view)] : view.posts.length ? [...feedPostCards(view.posts), feedMoreEl(view, key)] : [h('div', { class: 'empty-list' }, t('feed_tag_empty'))];
  return [subHead(`#${page.tag}`, () => closeFeedPage()), feedListEl(key, 'feed-tag-page', ...body)];
}

function feedFollowButton(person, onDone = null) {
  const state = MeshFeed.followState(person);
  const follow = state === 'none';
  return h(
    'button',
    {
      class: `pill feed-follow ${state}`,
      type: 'button',
      'data-follow': state,
      title: follow ? t('feed_follow') : t('feed_unfollow'),
      onclick: (e) => {
        e.stopPropagation();
        feedRpc('follow', { key: person.key, follow })
          .then(() => (onDone ? onDone() : loadFeedPage({ quiet: true })))
          .catch((err) => toast(errorText(err)));
      },
    },
    t(state === 'none' ? 'feed_follow' : state === 'requested' ? 'feed_requested' : 'feed_following'),
  );
}

/** Feed eines Kontos: Kopf mit Bild, Name und „Folgen“ (beim eigenen: Follower und der Weg zu den Personen), darunter seine Beiträge. */
function feedProfileEls(page) {
  const key = feedPageKey(page);
  const view = FEED.views.get(key);
  if (!view?.person) return [subHead(t('feed_title'), () => closeFeedPage()), feedListEl(key, 'feed-profile', feedLoadingEl(view))];
  const person = view.person;
  const me = person.mine;
  const sub = me ? t('feed_profile_counts', { followers: view.followers || 0, following: view.following || 0 }) : person.follower ? t('feed_follows_you') : null;
  const hero = h(
    'div',
    { class: 'feed-hero' },
    // Bild und Name führen wie im Chat zum Profil des Kontakts (beim eigenen zum eigenen Profil) – wie in der App.
    h(
      me || person.contact ? 'button' : 'div',
      { class: 'feed-hero-top', type: me || person.contact ? 'button' : null, title: me || person.contact ? t('feed_open_contact') : null, onclick: me ? () => showSection('profile') : person.contact ? () => feedOpenChat(person.key, true) : null },
      avatar(person.avatarId, 72, person.name, person.key),
      h('div', { class: 'feed-hero-text' }, h('h2', {}, person.name), sub ? h('span', {}, sub) : null),
    ),
    me
      ? h(
          'div',
          { class: 'feed-hero-actions' },
          h('button', { class: 'pill wide', type: 'button', onclick: () => openFeedPage({ kind: 'people' }) }, t('feed_people')),
          h('button', { class: 'pill wide primary', type: 'button', onclick: () => openFeedCompose() }, t('feed_new_post')),
          // Stufe 64: „Folge mir“-Link als Link zum Kopieren und QR-Code (wie im eigenen Feed der App).
          canUse('feedFollowLink') ? h('button', { class: 'feed-text-btn feed-link-btn', type: 'button', onclick: () => feedFollowLinkDialog() }, t('feed_follow_link')) : null,
        )
      : h(
          'div',
          { class: 'feed-hero-actions column' },
          feedFollowButton(person),
          // Seine Beiträge aus der eigenen Zeitleiste nehmen bzw. wieder zeigen – hier im Profil bleiben sie sichtbar.
          h('button', { class: 'feed-text-btn', type: 'button', onclick: () => feedMute(person.key, !person.muted) }, t(person.muted ? 'feed_unmute_long' : 'feed_mute_long')),
          person.contact ? h('button', { class: 'feed-text-btn', type: 'button', onclick: () => feedOpenChat(person.key) }, t('feed_open_chat')) : null,
        ),
  );
  const posts = view.posts || [];
  return [
    subHead(t('feed_title'), () => closeFeedPage()),
    feedListEl(
      key,
      'feed-profile',
      hero,
      // Stufe 65: im eigenen Feed die geplanten Beiträge (wie FeedProfileScreen).
      me ? feedScheduledEls(view) : null,
      h('div', { class: 'list-label' }, t('feed_profile_posts')),
      posts.length ? null : h('div', { class: 'feed-none' }, t(me || person.following ? 'feed_profile_empty' : 'feed_profile_empty_follow')),
      ...feedPostCards(posts, { inProfile: true }),
      feedMoreEl(view, key),
    ),
  ];
}

/** Was an einem geplanten Beitrag hängt: „2 Fotos · Umfrage“. */
function feedScheduledPartsText(s) {
  return MeshFeed.scheduledParts(s)
    .map((part) => (part.kind === 'photos' ? t('feed_scheduled_photos', { count: part.count }) : t({ photo: 'feed_scheduled_photo', video: 'feed_scheduled_video', gif: 'feed_scheduled_gif', poll: 'feed_poll' }[part.kind])))
    .join(' · ');
}

/**
 * Stufe 65: Liste „Geplant“ im eigenen Feed – je Beitrag Zeitpunkt, Vorschaubild, Text und was dranhängt, dazu „Jetzt
 * posten“, (Stufe 66) „Bearbeiten“ und „Löschen“. Geplant und gepostet wird am Handy (derselbe Wecker wie für geplante Nachrichten); das Ereignis
 * „feed“ hält die Liste aktuell. Leer: nichts.
 */
function feedScheduledEls(view) {
  if (!canUse('feedSchedule')) return null;
  const list = MeshFeed.scheduledOf(view);
  if (!list.length) return null;
  const failed = (e) => {
    toast(errorText(e));
    loadFeedPage({ quiet: true });
  };
  const postNow = (s, button) => {
    button.disabled = true;
    feedRpc('postScheduled', { scheduled: s.id })
      .then(() => {
        toast(t('feed_scheduled_posting'));
        loadFeedPage({ quiet: true });
      })
      .catch(failed);
  };
  const remove = (s) =>
    dialog({
      title: t('feed_scheduled_delete_confirm'),
      text: s.text ? s.text.slice(0, 200) : feedScheduledPartsText(s),
      confirm: t('feed_delete'),
      danger: true,
      onConfirm: () =>
        feedRpc('cancelScheduled', { scheduled: s.id })
          .then(() => loadFeedPage({ quiet: true }))
          .catch(failed),
    });
  const row = (s) => {
    const parts = feedScheduledPartsText(s);
    const thumb = s.thumbId ? h('div', { class: 'feed-scheduled-thumb' }) : null;
    if (thumb) feedImageInto(thumb, s.thumbId);
    const now = h('button', { class: 'pill primary feed-scheduled-now', type: 'button', onclick: () => postNow(s, now) }, t('feed_scheduled_now'));
    // Stufe 66: „Bearbeiten“ öffnet „Neuer Beitrag“ mit allem, was geplant ist (wie FeedCompose.scheduledId der App).
    const edit = canUse('feedScheduleEdit') ? h('button', { class: 'pill outline feed-scheduled-edit', type: 'button', onclick: () => openFeedCompose({ scheduled: s }) }, t('edit')) : null;
    return h(
      'div',
      { class: `feed-scheduled-row${s.failed ? ' failed' : ''}`, 'data-scheduled': s.id },
      h(
        'div',
        { class: 'feed-scheduled-top' },
        thumb,
        h(
          'div',
          { class: 'feed-scheduled-main' },
          h('div', { class: 'feed-scheduled-when' }, icon('schedule'), h('span', {}, s.failed ? t('feed_scheduled_failed') : t('feed_scheduled_at', { time: scheduledLabel(s.at) }))),
          s.text ? h('div', { class: 'feed-scheduled-text' }, s.text) : null,
          parts ? h('div', { class: 'feed-scheduled-parts' }, parts) : null,
        ),
      ),
      h('div', { class: 'feed-scheduled-actions' }, h('button', { class: 'pill outline feed-scheduled-delete', type: 'button', onclick: () => remove(s) }, t('feed_delete')), edit, now),
    );
  };
  return h(
    'div',
    { class: 'feed-scheduled' },
    h('div', { class: 'list-label' }, t('feed_scheduled')),
    // Ohne „Wecker und Erinnerungen“ am Handy kann es bis zu 10 Minuten später werden (wie der Hinweis der App).
    view.exactAlarms === false ? h('p', { class: 'set-note feed-scheduled-hint' }, t('feed_scheduled_exact_hint')) : null,
    list.map(row),
  );
}

/**
 * Stufe 64: mein „Folge mir“-Link (Kontaktkarte mit f=1 vom Handy) als QR-Code und Link zum Kopieren – wer ihn scannt oder
 * öffnet, fügt mich in MeshUp hinzu und folgt gleich meinem Feed.
 */
async function feedFollowLinkDialog() {
  let link;
  try {
    link = MeshFeed.followLink((await feedRpc('followLink')).link);
    if (!link) throw new Error(t('feed_follow_link_failed'));
  } catch (e) {
    toast(errorText(e));
    return null;
  }
  const qr = h('img', { class: 'feed-link-qr', alt: t('qr_alt') });
  const field = h('input', { class: 'feed-link-field', type: 'text', readonly: true, value: link, 'aria-label': t('feed_follow_link'), onfocus: (e) => e.target.select() });
  const copy = (text, done) => api.copyText(text).then(() => toast(t(done)), (e) => toast(errorText(e)));
  const overlay = simpleDialog(t('feed_follow_link'), [
    h(
      'div',
      { class: 'feed-link-box' },
      h('div', { class: 'qr feed-link-code' }, qr),
      h('p', { class: 'feed-link-hint' }, t('feed_follow_link_hint')),
      field,
      h(
        'div',
        { class: 'buttons' },
        h('button', { class: 'feed-link-copy-text', type: 'button', onclick: () => copy(t('feed_follow_link_text', { link }), 'feed_follow_link_copied') }, t('feed_follow_link_copy_text')),
        h('button', { class: 'primary feed-link-copy', type: 'button', onclick: () => copy(link, 'feed_follow_link_copied') }, t('feed_follow_link_copy')),
      ),
    ),
  ]);
  overlay.querySelector('.dialog')?.classList.add('feed-link-dialog');
  // Der QR-Code kommt nach (im Browser erst mit seiner Bibliothek) – der Link steht schon da.
  Promise.resolve(api.textQr ? api.textQr(link) : Promise.reject(new Error('qr')))
    .then((svg) => { if (qr.isConnected) qr.src = svg; })
    .catch(() => qr.closest('.feed-link-code')?.remove());
  return overlay;
}

/** Aus dem Feed in den Chat mit einem Kontakt (wie „Profil öffnen“ der App – hier der Chat, dessen Kopf zur Info führt). */
async function feedOpenChat(key, info = false) {
  try {
    const r = await api.rpc('startChat', { key });
    if (!r?.chat) return;
    await openChat(r.chat);
    if (info) openPanel('info');
  } catch (e) {
    toast(errorText(e));
  }
}

/** „Wer darf mir folgen“: alle oder nur meine Kontakte – gilt für neue Anfragen (wie in der App unter Personen → ⋮). */
function feedPolicyDialog(current) {
  const pick = (policy) => {
    overlay.remove();
    if (policy === current) return;
    feedRpc('policy', { policy })
      .then(() => loadFeedPage({ quiet: true }))
      .catch((e) => toast(errorText(e)));
  };
  const row = (policy, label) =>
    h(
      'button',
      { class: `feed-choice${policy === current ? ' on' : ''}`, type: 'button', role: 'radio', 'aria-checked': String(policy === current), 'data-policy': policy, onclick: () => pick(policy) },
      h('span', { class: 'feed-radio' }),
      h('span', {}, label),
    );
  const overlay = h(
    'div',
    { class: 'overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h(
      'div',
      { class: 'dialog feed-policy', role: 'dialog' },
      h('h3', {}, t('feed_policy_title')),
      // Stufe 63: „Jede Anfrage bestätigen“ – annehmen bzw. ablehnen lässt sich eine Anfrage hier ab Stufe 64, sonst am Handy.
      h('div', { role: 'radiogroup', 'aria-label': t('feed_policy_title') }, row('everyone', t('feed_policy_everyone')), row('contacts', t('feed_policy_contacts')), canUse('feedNotices') ? row('approve', t('feed_policy_approve')) : null),
      h('p', {}, t('feed_policy_note')),
      canUse('feedNotices') ? h('p', { class: 'feed-policy-approve-note' }, t(canUse('feedRequests') ? 'feed_policy_approve_here' : 'feed_policy_approve_note')) : null,
      h('div', { class: 'buttons' }, h('button', { onclick: () => overlay.remove() }, t('cancel'))),
    ),
  );
  overlayRoot().append(overlay);
}

/** Personen: wem ich folge, wer mir folgt, Kontakte als Vorschläge; „Ausgeblendete“ aus dem Menü ⋮. */
function feedPeopleEls() {
  const view = FEED.views.get('people');
  if (!view?.following) return [subHead(t('feed_people'), () => closeFeedPage()), feedListEl('people', 'feed-people', feedLoadingEl(view))];
  // Wer noch niemandem folgt, landet gleich bei den Kontakten; danach bleibt der Reiter stehen.
  if (FEED.peopleTab == null) FEED.peopleTab = view.following.length ? 0 : 2;
  const tab = FEED.peopleTab;
  // Stufe 64: offene Folge-Anfragen stehen über den Followern (wie in der App).
  const requests = canUse('feedRequests') ? MeshFeed.requestsOf(view) : [];
  const asking = new Set(requests.map((p) => p.key));
  const list = tab === 1 ? [...requests, ...MeshFeed.followersWithoutRequests({ ...view, requests })] : [view.following, view.followers, view.suggestions, view.muted][tab] || [];
  const answer = (p, accept) =>
    feedRpc('answerRequest', { key: p.key, accept })
      .then(() => {
        FEED.asked.delete(p.key);
        if (accept) toast(t('feed_request_accepted', { name: p.name }));
        loadFeedPage({ quiet: true });
      })
      .catch((err) => toast(errorText(err)));
  const setTab = (i) => {
    FEED.peopleTab = i;
    renderSidebar();
  };
  const more = h('button', {
    class: 'icon-btn',
    title: t('feed_more'),
    'aria-label': t('feed_more'),
    onclick: (e) => {
      e.stopPropagation();
      if (feedShut(e.currentTarget)) return;
      feedPlace(
        h(
          'div',
          { class: 'menu feed-menu' },
          h('button', { onclick: () => { closeFloating(); setTab(3); } }, t('feed_muted_title')),
          h('button', { onclick: () => { closeFloating(); feedPolicyDialog(view.policy); } }, t('feed_policy_title')),
          canUse('feedSettings') ? h('button', { onclick: () => { closeFloating(); openFeedPage({ kind: 'settings' }); } }, t('feed_settings')) : null,
        ),
        e.currentTarget,
        false,
      );
    },
  }, icon('more'));
  const head = subHead(t(tab === 3 ? 'feed_muted_title' : 'feed_people'), () => closeFeedPage());
  if (tab !== 3) head.append(h('span', { class: 'feed-space' }), more);
  const tabs = tab === 3
    ? null
    : h(
        'div',
        { class: 'seg-buttons feed-tabs', role: 'radiogroup', 'aria-label': t('feed_people') },
        ['feed_tab_following', 'feed_tab_followers', 'feed_tab_contacts'].map((label, i) =>
          h('button', { type: 'button', role: 'radio', 'aria-checked': String(tab === i), class: tab === i ? 'on' : '', onclick: () => setTab(i) }, h('span', {}, t(label)), i === 1 && requests.length ? h('span', { class: 'feed-requests-badge' }, String(requests.length)) : null),
        ),
      );
  const requestRow = (p) =>
    h(
      'div',
      { class: 'feed-person-row feed-request-row', 'data-key': p.key, 'data-request': '1', role: 'button', tabindex: '0', onclick: () => openFeedProfile(p.key) },
      avatar(p.avatarId, 44, p.name, p.key),
      h('span', { class: 'feed-row-name' }, h('span', {}, p.name), h('small', { class: 'feed-request-wants' }, t('feed_request_wants'))),
      // Die Knöpfe stehen in einer eigenen Zeile darunter – neben dem Namen wäre die Leiste zu schmal.
      h(
        'div',
        { class: 'feed-request-actions' },
        h('button', { class: 'pill outline feed-request-decline', type: 'button', onclick: (e) => { e.stopPropagation(); answer(p, false); } }, t('feed_request_decline')),
        h('button', { class: 'pill primary feed-request-accept', type: 'button', onclick: (e) => { e.stopPropagation(); answer(p, true); } }, t('feed_request_accept')),
      ),
    );
  const row = (p) =>
    tab === 1 && asking.has(p.key) ? requestRow(p) :
    h(
      'div',
      { class: 'feed-person-row', 'data-key': p.key, role: 'button', tabindex: '0', onclick: () => openFeedProfile(p.key) },
      avatar(p.avatarId, 44, p.name, p.key),
      h('span', { class: 'feed-row-name' }, h('span', {}, p.name), p.follower && tab !== 1 ? h('small', {}, t('feed_follows_you')) : null),
      tab === 3
        ? h('button', { class: 'pill outline', type: 'button', onclick: (e) => { e.stopPropagation(); feedMute(p.key, false); } }, t('feed_unmute'))
        : feedFollowButton(p),
      tab === 1
        ? h('button', {
            class: 'icon-btn small',
            title: t('feed_more'),
            'aria-label': t('feed_more'),
            onclick: (e) => {
              e.stopPropagation();
              if (feedShut(e.currentTarget)) return;
              const remove = () => {
                closeFloating();
                feedRpc('removeFollower', { key: p.key })
                  .then(() => loadFeedPage({ quiet: true }))
                  .catch((err) => toast(errorText(err)));
              };
              feedPlace(h('div', { class: 'menu feed-menu' }, h('button', { class: 'danger', onclick: remove }, t('feed_remove_follower'))), e.currentTarget, false);
            },
          }, icon('more'))
        : null,
    );
  const empty = ['feed_people_empty_following', 'feed_people_empty_followers', 'feed_people_empty_contacts', 'feed_muted_empty'][tab];
  return [head, tabs, feedListEl('people', `feed-people tab-${tab}`, list.length ? h('div', { class: 'feed-person-list' }, list.map(row)) : h('div', { class: 'feed-none' }, t(empty)))];
}

/**
 * Stufe 64: Einstellungen des Feeds – die des Handys (FeedPrefs; dort unter Feed → Einstellungen), im Stil der übrigen
 * Einstellungen: wer mir folgen darf, wie lange Beiträge anderer bleiben, Videos von selbst abspielen, Benachrichtigungen je
 * Art. Jede Änderung geht sofort ans Handy („setPrefs“ bzw. „policy“).
 */
function feedSettingsEls() {
  const view = FEED.views.get('settings');
  const head = subHead(t('feed_settings'), () => closeFeedPage());
  if (!view?.prefs) return [head, h('div', { class: 'chat-list settings-list feed-settings', 'data-page': 'feed' }, feedLoadingEl(view))];
  const prefs = MeshFeed.prefsOf(view);
  const store = (r) => {
    const now = FEED.views.get('settings');
    FEED.views.set('settings', { ...now, ...r, sig: '' });
  };
  const failed = (e) => {
    toast(errorText(e));
    loadFeedPage({ quiet: true });
  };
  const set = (field, value) => {
    const patch = MeshFeed.prefsPatch(field, value, prefs.keepChoices);
    if (!patch) return;
    // Sofort sichtbar; das Handy bestätigt mit dem neuen Stand.
    store({ prefs: { ...view.prefs, ...patch } });
    if (field === 'autoplayVideos') FEED.autoplay = value;
    feedRpc('setPrefs', patch).then(store, failed).finally(() => feedPage().kind === 'settings' && renderSidebar());
  };
  const setPolicy = (policy) => {
    store({ policy });
    // Nach der Bestätigung noch einmal: Die Antwort auf eine Änderung kurz davor („setPrefs“) bringt noch die alte Wahl mit.
    feedRpc('policy', { policy }).then(() => store({ policy }), failed).finally(() => feedPage().kind === 'settings' && renderSidebar());
  };
  const keepLabel = (days) => (days > 0 ? t('feed_keep_days', { count: days }) : t('feed_keep_forever'));
  const toggle = (field, title, sub = null) => setToggle({ title, sub, checked: prefs[field], cls: `feed-pref-${field}`, onChange: (v) => set(field, v) });
  return [
    head,
    h(
      'div',
      { class: 'chat-list settings-list feed-settings', 'data-page': 'feed' },
      h('div', { class: 'list-label' }, t('feed_policy_title')),
      setChoice('feed-policy', prefs.policy, [['everyone', t('feed_policy_everyone')], ['contacts', t('feed_policy_contacts')], ['approve', t('feed_policy_approve')]], setPolicy),
      h('p', { class: 'set-note' }, t('feed_policy_note')),
      // „Kontakten automatisch folgen“ – nur, wenn das Handy den Schalter kennt (er steht dann in „prefs“).
      prefs.autoFollowContacts === null ? null : toggle('autoFollowContacts', t('feed_auto_follow'), t('feed_auto_follow_sub')),
      h('div', { class: 'list-label' }, t('feed_keep_title')),
      setChoice('feed-keep', String(prefs.keepDays), prefs.keepChoices.map((d) => [String(d), keepLabel(d)]), (d) => set('keepDays', Number(d))),
      h('p', { class: 'set-note' }, t('feed_keep_note')),
      h('div', { class: 'list-label' }, t('feed_settings_videos')),
      toggle('autoplayVideos', t('feed_autoplay'), t('feed_autoplay_sub')),
      // Stufe 65: „Fotos in hoher Qualität“ – gilt auch für Beiträge vom Computer (das Handy bereitet die Fotos auf).
      canUse('feedHqPhotos') ? h('div', { class: 'list-label' }, t('feed_settings_media')) : null,
      canUse('feedHqPhotos') ? toggle('hqPhotos', t('feed_hq'), t('feed_hq_sub')) : null,
      h('div', { class: 'list-label' }, t('settings_notifications')),
      toggle('notifyFollowers', t('feed_notify_followers')),
      toggle('notifyComments', t('feed_notify_comments')),
      toggle('notifyReactions', t('feed_notify_reactions')),
      toggle('notifyMentions', t('feed_notify_mentions')),
      h('p', { class: 'set-note' }, t('feed_notify_note')),
    ),
  ];
}

/** Ein Beitrag mit seinen Kommentaren; unten das Feld für einen eigenen. */
function feedThreadEls(page) {
  const key = feedPageKey(page);
  const view = FEED.views.get(key);
  const head = subHead(t('feed_thread_title'), () => closeFeedPage());
  if (!view || (!view.post && view.found !== false)) return [head, feedListEl(key, 'feed-thread', feedLoadingEl(view))];
  if (!view.post) {
    // Gelöscht, oder ich folge dem Verfasser nicht: Dann liegt der Beitrag hier nicht.
    return [
      head,
      feedListEl(
        key,
        'feed-thread',
        h(
          'div',
          { class: 'feed-empty feed-unavailable' },
          h('b', {}, t('feed_unavailable')),
          h('span', {}, t('feed_unavailable_hint')),
          h('button', { class: 'pill', type: 'button', onclick: () => { FEED.stack.pop(); openFeedProfile(page.author); } }, t('feed_open_profile', { name: view.person?.name || '' })),
        ),
      ),
    ];
  }
  const post = view.post;
  const replies = view.replies || [];
  const draft = FEED.drafts.get(key) || { text: '', answering: null };
  const setDraft = (next) => FEED.drafts.set(key, { ...draft, ...next });
  const target = MeshFeed.target(post);
  const input = h('textarea', {
    id: 'feed-comment',
    rows: '1',
    maxlength: String(MeshFeed.MAX_TEXT),
    placeholder: t('feed_comment_hint'),
    'aria-label': t('feed_comment_hint'),
  });
  input.value = draft.text;
  // Stufe 63: Follower erwähnen (Vorschläge über dem Feld) – die Bereiche bleiben im Entwurf.
  const mentionsOn = canUse('feedMentions');
  if (mentionsOn) {
    attachMentionSuggest(input, { box: () => input.parentElement, chat: () => FEED_MENTIONS });
    setFieldMentions(input, draft.mentions || []);
  }
  const sendBtn = h('button', { class: 'send feed-send', type: 'button', title: t('feed_post'), 'aria-label': t('feed_post'), disabled: !draft.text.trim() }, icon('send'));
  const grow = () => {
    input.style.height = 'auto';
    input.style.height = `${Math.min(input.scrollHeight, 120)}px`;
  };
  input.oninput = () => {
    draft.text = input.value;
    if (mentionsOn) draft.mentions = fieldMentions(input);
    FEED.drafts.set(key, draft);
    sendBtn.disabled = !input.value.trim();
    grow();
  };
  const send = async () => {
    const { text, mentions } = MeshMentions.trimmed(input.value, mentionsOn ? fieldMentions(input) : [], MeshFeed.MAX_TEXT);
    if (!text || sendBtn.dataset.busy) return;
    sendBtn.dataset.busy = '1';
    sendBtn.disabled = true;
    const quote = draft.answering ? { author: draft.answering.author, id: draft.answering.id } : null;
    try {
      await feedRpc('send', { text, reply: target, ...(quote ? { quote } : {}), ...(mentions.length ? { mentions } : {}) });
      FEED.drafts.delete(key);
      FEED.scrollEnd = key;
      await loadFeedPage({ quiet: true });
      if (feedPageKey(feedPage()) === key) renderSidebar();
    } catch (e) {
      toast(t('feed_post_failed_reason', { error: errorText(e) }));
      delete sendBtn.dataset.busy;
      sendBtn.disabled = false;
    }
  };
  sendBtn.onclick = send;
  // Kommentar bzw. Antwort mit Fotos oder Video: im Dialog wie ein neuer Beitrag – Text und Bezug gehen mit.
  const withMedia = (files = []) =>
    openFeedCompose({
      files,
      text: input.value,
      mentions: mentionsOn ? fieldMentions(input) : [],
      reply: target,
      replyName: MeshFeed.head(post).name,
      quote: draft.answering ? { author: draft.answering.author, id: draft.answering.id } : null,
      onPosted: () => {
        FEED.drafts.delete(key);
        FEED.scrollEnd = key;
      },
    });
  const attach = h('button', { class: 'icon-btn feed-attach', type: 'button', title: t('feed_add_photo'), 'aria-label': t('feed_add_photo'), onclick: () => withMedia() }, icon('image'));
  input.onpaste = (e) => {
    const images = Array.from(e.clipboardData?.files || []).filter((f) => /^(image|video)\//.test(f.type));
    if (!images.length) return;
    e.preventDefault();
    e.stopPropagation();
    fromFileList(images).then(withMedia).catch((err) => toast(errorText(err)));
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      send();
    } else if (e.key === 'Escape' && draft.answering) {
      e.stopPropagation();
      setDraft({ answering: null });
      renderSidebar();
    }
  };
  queueMicrotask(grow);
  const answering = draft.answering
    ? h(
        'div',
        { class: 'feed-answering' },
        h('div', {}, h('b', {}, t('feed_replying_to', { name: draft.answering.name })), draft.answering.text ? h('span', {}, draft.answering.text) : null),
        h('button', { class: 'icon-btn small', title: t('cancel'), 'aria-label': t('cancel'), onclick: () => { setDraft({ answering: null }); renderSidebar(); } }, icon('close')),
      )
    : null;
  const reply = (r) => () => {
    FEED.drafts.set(key, { text: document.getElementById('feed-comment')?.value ?? draft.text, mentions: draft.mentions, answering: { author: r.author, id: r.id, name: r.name, text: r.text || '' } });
    renderSidebar();
    queueMicrotask(() => {
      document.getElementById('feed-comment')?.focus();
      // Der Kommentar, auf den man antwortet, bleibt über dem Eingabefeld sichtbar.
      document.querySelector(`#feed-list [data-post="${CSS.escape(MeshFeed.keyOf(r))}"]`)?.scrollIntoView({ block: 'end' });
    });
  };
  return [
    head,
    feedListEl(
      key,
      'feed-thread',
      feedCard(post),
      h('div', { class: 'list-label' }, t('feed_comments')),
      replies.length ? null : h('div', { class: 'feed-none' }, t('feed_no_comments')),
      ...replies.map((r) => feedCard(r, { comment: true, quote: MeshFeed.quoteOf(r, replies), onReply: reply(r) })),
    ),
    answering,
    h('div', { class: 'feed-composer' }, attach, input, sendBtn),
  ];
}

// ------------------------------------------------------------------ Neuer Beitrag

/** Vorschau einer gewählten Datei (Foto bzw. Video) mit „Entfernen“. */
function feedDraftTile(f, onRemove, { onTrim = null, trim = null } = {}) {
  const video = /^video\//.test(f.mime || '');
  const gif = MeshFeed.isGif(f.mime);
  const media = video ? h('video', { src: f.url, muted: true, preload: 'metadata' }) : h('img', { src: f.url, alt: '' });
  return h(
    'div',
    { class: `feed-draft${video ? ' video' : ''}${gif ? ' gif' : ''}` },
    media,
    video ? h('span', { class: 'feed-play small' }, icon('play')) : null,
    gif ? h('span', { class: 'feed-duration feed-gif-badge' }, 'GIF') : null,
    // Stufe 63: nur ein Abschnitt des Videos (videotrim.js) – gewählt steht er an der Kachel.
    video && trim ? h('span', { class: 'feed-duration feed-trim-range' }, `${MeshFeed.videoTime(trim.startMs)} – ${MeshFeed.videoTime(trim.endMs)}`) : null,
    video && onTrim ? h('button', { class: 'feed-draft-trim', type: 'button', title: t('video_trim'), 'aria-label': t('video_trim'), onclick: onTrim }, icon('trim')) : null,
    h('button', { class: 'feed-draft-remove', type: 'button', title: t('feed_remove_photo'), 'aria-label': t('feed_remove_photo'), onclick: onRemove }, icon('close')),
  );
}

/**
 * Stufe 66 – die Medien eines geplanten Beitrags beim Bearbeiten: eine Kachel mit seinem Vorschaubild und dem, was am Handy
 * als Kopie liegt („3 Fotos“, „Video“ samt Ausschnitt). Sie bleiben, wie sie sind – „Entfernen“ nimmt sie alle weg, neue
 * Dateien ersetzen sie.
 */
function feedKeptTile(s, onRemove) {
  const parts = feedScheduledPartsText({ ...s, poll: [] });
  const range = s.video && s.trim ? ` · ${MeshFeed.videoTime(s.trim.startMs)} – ${MeshFeed.videoTime(s.trim.endMs)}` : '';
  const box = h(
    'div',
    { class: `feed-draft kept${s.video ? ' video' : ''}${s.gif ? ' gif' : ''}`, title: t('feed_scheduled_media_kept') },
    s.video ? h('span', { class: 'feed-play small' }, icon('play')) : null,
    h('span', { class: 'feed-duration feed-kept-label' }, parts + range),
    h('button', { class: 'feed-draft-remove', type: 'button', title: t('feed_scheduled_media_remove'), 'aria-label': t('feed_scheduled_media_remove'), onclick: onRemove }, icon('close')),
  );
  feedImageInto(box, s.thumbId);
  return box;
}

/** Kennung der Vorschläge „Follower erwähnen“ (mentionsuggest.js mentionSources) – statt der ID eines Chats. */
const FEED_MENTIONS = '@feed';
mentionSources.set(FEED_MENTIONS, () => feedRpc('mentionable').then((r) => MeshFeed.mentionPeople(r.people)));

/**
 * Video eines neuen Beitrags zuschneiden (Stufe 63) – derselbe Editor wie beim Status (videotrim.js): Filmstreifen mit zwei
 * Griffen, höchstens MeshFeed.MAX_VIDEO_MS. onDone(range | null): null = das ganze Video. Geschnitten wird am Handy.
 */
function feedTrimDialog(file, range, onDone) {
  const stage = h('div', { class: 'feed-trim-stage' });
  let editor = null;
  const close = () => {
    editor?.destroy();
    overlay.remove();
  };
  const done = h('button', { class: 'primary feed-trim-done', type: 'button', onclick: () => { const r = editor?.range || null; close(); onDone(r); } }, t('done'));
  const overlay = h(
    'div',
    { class: 'overlay feed-trim-overlay' },
    h('div', { class: 'dialog feed-trim', role: 'dialog', 'aria-label': t('video_trim') }, h('h3', {}, t('video_trim')), stage, h('div', { class: 'buttons' }, h('button', { type: 'button', onclick: close }, t('cancel')), done)),
  );
  overlay.requestClose = close;
  overlayRoot().append(overlay);
  editor = trimEditor(stage, file.url, { start: range, maxMs: MeshFeed.MAX_VIDEO_MS });
  return overlay;
}

/**
 * „Neuer Beitrag“: Text, dazu bis zu vier Fotos oder ein Video – per Auswahl, Ablegen oder Einfügen (Strg+V). Fotos gehen
 * hoch und das Handy verkleinert sie, bis alle in einen Umschlag passen; ein Video wandelt das Handy um (das dauert – der
 * Dialog schließt gleich, der Beitrag erscheint, sobald er fertig ist). Ab Stufe 63: eine GIF-Datei geht unverändert mit
 * (allein, wie ein Video), ein Video lässt sich vorher zuschneiden, „@“ schlägt Follower zum Erwähnen vor (mentions = schon
 * gesetzte Bereiche im text) – und edit = ein eigener Beitrag: Dann ändert der Dialog nur dessen Text („Bearbeiten“; Fotos,
 * Video und Bezug bleiben, die Erwähnungen wandern mit dem Text mit wie in der App). Ab Stufe 64 bleibt ein angefangener
 * neuer Beitrag als Entwurf – derselbe wie am Handy (nur Text, „draft“/„saveDraft“): Ein leerer Dialog füllt sich damit,
 * Schließen bewahrt den Text auf (keine Rückfrage, solange keine Fotos gewählt sind), Posten leert ihn. Ab Stufe 65 – nur am
 * neuen Beitrag, nicht an Kommentaren und beim Bearbeiten: eine Umfrage (2 bis 6 Antworten, Laufzeit; die Frage ist der Text)
 * und „Später posten“ (Schnellwahl bzw. Datum und Uhrzeit wie bei geplanten Nachrichten – das Handy postet zum Zeitpunkt).
 * Ab Stufe 66: an der Umfrage der Schalter „Mehrfachauswahl“ – und scheduled = ein geplanter Beitrag aus der Liste
 * „Geplant“ (MeshFeed.scheduledOf): Dann bearbeitet der Dialog ihn wie der Editor der App (Text, Erwähnungen, Umfrage;
 * „Speichern“ behält den Zeitpunkt bzw. fragt nach einem neuen, wenn er schon hinter uns liegt, die Uhr wählt einen
 * neuen). Seine Fotos bzw. sein Video liegen als Kopie am Handy und bleiben dort (eine Kachel mit dem Vorschaubild) –
 * „Entfernen“ nimmt sie weg, neu gewählte Dateien ersetzen sie.
 */
function openFeedCompose({ files = [], text = '', mentions = [], reply = null, replyName = '', quote = null, onPosted = null, edit = null, scheduled = null } = {}) {
  closeFloating();
  if (!S.app?.connected) return null;
  document.querySelector('.overlay.feed-compose-overlay:not(.leaving)')?.closeCompose();
  let media = { images: [], video: null };
  /** Gewählter Abschnitt des Videos ({startMs, endMs}) oder null = ganz. */
  let trim = null;
  let sending = false;
  let closed = false;
  /** Alle Dateien, die je im Dialog lagen: Ist er zu und nichts mehr unterwegs, gibt er sie frei (media.js releaseFiles). */
  const taken = new Set();
  /** Stufe 65 – Umfrage am neuen Beitrag: {options: [Text je Feld], days, multi} oder null = keine. */
  let poll = null;
  const pollsOn = !edit && !reply && canUse('feedPolls');
  const scheduleOn = !edit && !reply && canUse('feedSchedule');
  const multiOn = canUse('feedPollMulti');
  /** Stufe 66 – der geplante Beitrag, der bearbeitet wird (null = ein neuer); kept: Seine Kopien am Handy bleiben. */
  const plan = scheduled && !edit && !reply && scheduleOn && canUse('feedScheduleEdit') ? scheduled : null;
  let kept = false;
  const me = S.profile;
  if (plan) {
    const start = MeshFeed.scheduledDraft(plan);
    text = start.text;
    mentions = start.mentions;
    poll = pollsOn ? start.poll : null;
    kept = start.kept;
  }
  if (edit) {
    text = edit.text || '';
    mentions = MeshFeed.mentionRanges(text, edit.mentions).map((m) => ({ id: m.mention, start: m.start, length: m.end - m.start }));
  }
  // Stufe 64: Entwurf nur für den schlichten neuen Beitrag (wie FeedComposeScreen „plain“) – nicht für Kommentare, das
  // Bearbeiten und vorbelegte Dialoge („Im Feed posten“, abgelegte Dateien).
  const drafting = !edit && !reply && !plan && !text && !files.length && canUse('feedDraft');
  let draftSaved = null;
  let draftTimer = null;
  const comment = edit ? !!edit.reply : !!reply;
  const title = t(plan ? 'feed_scheduled_edit' : edit ? (comment ? 'feed_edit_comment' : 'feed_edit_post') : reply ? 'feed_new_comment' : 'feed_new_post');
  const hint = t(comment ? 'feed_comment_hint' : 'feed_compose_hint');
  const mentionsOn = canUse('feedMentions');
  const refs = reply ? { reply, ...(quote ? { quote } : {}) } : {};
  const input = h('textarea', { class: 'feed-compose-text', maxlength: String(MeshFeed.MAX_TEXT), placeholder: hint, 'aria-label': hint, rows: '4' });
  input.value = text.slice(0, MeshFeed.MAX_TEXT);
  if (mentionsOn) {
    attachMentionSuggest(input, { box: () => input, chat: () => FEED_MENTIONS });
    setFieldMentions(input, mentions);
  }
  const tiles = h('div', { class: 'feed-drafts' });
  const counter = h('span', { class: 'feed-counter' });
  const add = h('button', { class: 'icon-btn feed-add-photo', type: 'button', title: t('feed_add_photo'), 'aria-label': t('feed_add_photo') }, icon('image'));
  const post = h('button', { class: 'primary feed-post', type: 'button' }, t('feed_post'));
  const cancel = h('button', { type: 'button' }, t('cancel'));
  const pollBtn = pollsOn ? h('button', { class: 'icon-btn feed-add-poll', type: 'button', title: t('feed_poll_add'), 'aria-label': t('feed_poll_add'), 'aria-pressed': 'false' }, icon('poll')) : null;
  const laterLabel = t(plan ? 'feed_scheduled_retime' : 'feed_schedule');
  const later = scheduleOn ? h('button', { class: 'icon-btn feed-later', type: 'button', title: laterLabel, 'aria-label': laterLabel }, icon('schedule')) : null;
  const pollBox = h('div', { class: 'feed-poll-edit', hidden: true });
  /** Felder der Umfrage neu aufbauen (nur beim Hinzufügen bzw. Entfernen – beim Tippen bleiben sie stehen). */
  const paintPoll = (focus = -1) => {
    pollBox.hidden = !poll;
    if (pollBtn) {
      pollBtn.title = t(poll ? 'feed_poll_remove' : 'feed_poll_add');
      pollBtn.setAttribute('aria-label', pollBtn.title);
      pollBtn.setAttribute('aria-pressed', String(!!poll));
      pollBtn.classList.toggle('on', !!poll);
    }
    if (!poll) {
      setChildren(pollBox);
      return;
    }
    const fields = poll.options.map((value, i) => {
      const field = h('input', { class: 'poll-input feed-poll-input', type: 'text', maxlength: String(MeshFeed.POLL_OPTION_MAX), placeholder: t('feed_poll_option', { n: i + 1 }), 'aria-label': t('feed_poll_option', { n: i + 1 }) });
      field.value = value;
      field.oninput = () => {
        poll.options[i] = field.value;
        paint();
      };
      field.onkeydown = (e) => {
        if (e.key !== 'Enter' || e.ctrlKey || e.metaKey || e.isComposing) return;
        // Enter führt ins nächste Feld bzw. legt eins an.
        e.preventDefault();
        e.stopPropagation();
        if (i + 1 < poll.options.length) pollBox.querySelectorAll('.feed-poll-input')[i + 1]?.focus();
        else if (poll.options.length < MeshFeed.POLL_MAX && field.value.trim()) addOption();
      };
      const remove = poll.options.length > MeshFeed.POLL_MIN
        ? h('button', { class: 'icon-btn small feed-poll-option-remove', type: 'button', title: t('feed_poll_option_remove'), 'aria-label': t('feed_poll_option_remove'), onclick: () => { poll.options.splice(i, 1); paintPoll(); paint(); } }, icon('close'))
        : null;
      return h('div', { class: 'feed-poll-field' }, field, remove);
    });
    const addOption = () => {
      if (poll.options.length >= MeshFeed.POLL_MAX) return;
      poll.options.push('');
      paintPoll(poll.options.length - 1);
      paint();
    };
    const days = (d) => (d === 0 ? t('feed_poll_no_end') : d === 1 ? t('feed_poll_1day') : t('feed_poll_days', { count: d }));
    setChildren(
      pollBox,
      h('div', { class: 'feed-poll-edit-head' }, icon('poll'), h('b', {}, t('feed_poll')), h('span', {}, t('feed_poll_hint'))),
      fields,
      poll.options.length < MeshFeed.POLL_MAX ? h('button', { class: 'feed-text-btn feed-poll-option-add', type: 'button', onclick: addOption }, t('feed_poll_option_add')) : null,
      h('div', { class: 'feed-poll-duration-label' }, t('feed_poll_duration')),
      h(
        'div',
        { class: 'seg-buttons feed-poll-duration', role: 'radiogroup', 'aria-label': t('feed_poll_duration') },
        MeshFeed.POLL_DAYS.map((d) => h('button', { type: 'button', role: 'radio', 'aria-checked': String(poll.days === d), class: poll.days === d ? 'on' : '', 'data-days': String(d), onclick: () => { poll.days = d; paintPoll(); } }, days(d))),
      ),
      // Stufe 66: Mehrfachauswahl – es dürfen mehrere Antworten gewählt werden (wie der Schalter im Editor der App).
      multiOn ? setToggle({ title: t('feed_poll_multi'), sub: t('feed_poll_multi_sub'), checked: poll.multi === true, cls: 'feed-poll-multi', onChange: (on) => { poll.multi = on; } }) : null,
    );
    if (focus >= 0) pollBox.querySelectorAll('.feed-poll-input')[focus]?.focus();
  };
  if (pollBtn) {
    pollBtn.onclick = () => {
      if (sending) return;
      poll = poll ? null : { options: ['', ''], days: MeshFeed.POLL_DEFAULT_DAYS, multi: false };
      paintPoll(poll ? 0 : -1);
      paint();
    };
  }
  /** Lässt sich posten bzw. planen? Mit Umfrage braucht es die Frage (den Text) und 2 bis 6 Antworten. */
  const postable = () => MeshFeed.canPost(input.value, media.images.length, !!media.video || kept) && (!poll || MeshFeed.canPostPoll(input.value, poll.options));
  /** Stufe 66 – Stand des Dialogs beim Bearbeiten eines geplanten Beitrags, zum Vergleichen (hat sich etwas geändert?). */
  const planState = () => JSON.stringify([input.value.trim(), kept, media.images.length, !!media.video, poll ? [poll.options.map((o) => o.trim()), poll.days, poll.multi === true] : null]);
  const planStart = plan ? planState() : null;
  /** Erwähnungen im Feld, bezogen auf den gekürzten Text (wie er gesendet wird). */
  const editMentions = () => MeshMentions.trimmed(input.value, fieldMentions(input), MeshFeed.MAX_TEXT).mentions;
  const dirty = () =>
    plan ? planState() !== planStart : edit ? input.value.trim() !== String(edit.text || '').trim() : !!input.value.trim() || media.images.length > 0 || !!media.video || !!poll?.options.some((o) => o.trim());
  /** Entwurf ans Handy, wenn er sich geändert hat (text '' leert ihn). */
  const saveDraft = (value) => {
    clearTimeout(draftTimer);
    draftTimer = null;
    if (!drafting) return;
    const next = MeshFeed.draftText(value);
    // Solange das Handy den Entwurf noch nicht genannt hat, wird nur geleert (nach dem Posten), nichts überschrieben.
    if (draftSaved == null ? next !== '' : next === draftSaved) return;
    draftSaved = next;
    feedRpc('saveDraft', { text: next }).catch(() => {});
  };
  const close = () => {
    closed = true;
    overlay.remove();
    if (!sending) releaseFiles([...taken]);
  };
  const paint = () => {
    const list = media.video ? [media.video] : media.images;
    const trimmable = !!media.video && !MeshFeed.isGif(media.video.mime) && canUse('feedTrim');
    // Stufe 66: die Kopien eines geplanten Beitrags am Handy – eine Kachel, solange sie bleiben.
    const keptTiles = kept ? [feedKeptTile(plan, () => { if (!sending) { kept = false; paint(); } })] : [];
    setChildren(tiles, keptTiles, list.map((f) => feedDraftTile(
      f,
      () => {
        media = media.video ? { images: [], video: null } : { images: media.images.filter((x) => x !== f), video: null };
        trim = null;
        paint();
      },
      trimmable && !sending ? { trim, onTrim: () => feedTrimDialog(f, trim, (range) => { trim = range; paint(); }) } : { trim: trimmable ? trim : null },
    )));
    tiles.className = `feed-drafts count-${list.length + keptTiles.length}`;
    counter.textContent = `${input.value.length} / ${MeshFeed.MAX_TEXT}`;
    add.disabled = sending || !!media.video || media.images.length >= MeshFeed.MAX_IMAGES;
    if (edit) {
      post.disabled = sending || !MeshFeed.canSaveEdit(edit, input.value, mentionsOn ? editMentions() : null);
      post.textContent = t('save');
      return;
    }
    post.disabled = sending || !postable();
    post.textContent = plan ? t('save') : sending ? t('feed_posting') : t('feed_post');
    if (later) later.disabled = post.disabled;
    if (pollBtn) pollBtn.disabled = sending;
  };
  const take = (list) => {
    for (const f of list) taken.add(f);
    if (edit) return;
    // Stufe 63: eine GIF-Datei allein und unverändert (wie ein Video); ältere Handys bekommen sie als Foto.
    const next = MeshFeed.pickMedia(media, list, true, canUse('feedGif'));
    if (next.dropped > 0) toast(t('feed_media_limit'));
    if (next.video !== media.video) trim = null;
    media = { images: next.images, video: next.video };
    // Stufe 66: Neue Dateien ersetzen die Kopien des geplanten Beitrags (mischen lässt sich beides nicht).
    if (kept && (media.images.length || media.video)) {
      kept = false;
      toast(t('feed_scheduled_media_replaced'));
    }
    paint();
  };
  add.onclick = async () => {
    try {
      take(await api.pickFiles({ media: true }));
    } catch (e) {
      toast(errorText(e));
    }
  };
  input.oninput = () => {
    paint();
    if (drafting && draftSaved != null) {
      clearTimeout(draftTimer);
      draftTimer = setTimeout(() => saveDraft(input.value), 1500);
    }
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey) && !post.disabled) submit();
  };
  /** Posten – bzw. mit at (Stufe 65, „Später posten“) für diesen Zeitpunkt planen. */
  const submit = async (at = null) => {
    if (post.disabled) return;
    sending = true;
    paint();
    if (edit) {
      try {
        // Die Erwähnungen gelten für den neuen Text; ohne Stufe „feedMentions“ gar keine Angabe.
        const next = MeshMentions.trimmed(input.value, mentionsOn ? fieldMentions(input) : [], MeshFeed.MAX_TEXT);
        await feedRpc('edit', { post: edit.id, text: next.text, ...(mentionsOn ? { mentions: next.mentions } : {}) });
        close();
        if (S.sideMode === 'feed') loadFeedPage({ quiet: true });
      } catch (e) {
        toast(t('feed_edit_failed', { error: errorText(e) }));
        sending = false;
        if (overlay.isConnected) paint();
      }
      return;
    }
    const trimmed = MeshMentions.trimmed(input.value, mentionsOn ? fieldMentions(input) : [], MeshFeed.MAX_TEXT);
    const body = trimmed.text;
    const list = (media.video ? [media.video] : media.images).map((f) => ({ token: f.token, bytes: f.bytes, name: f.name, mime: f.mime, size: f.size }));
    // Ein GIF wandelt das Handy nicht um – der Dialog wartet wie bei Fotos.
    const isVideo = !!media.video && !MeshFeed.isGif(media.video.mime);
    // Geplant wird nur kopiert, umgewandelt erst zum Zeitpunkt – dann wartet der Dialog auch bei einem Video.
    const planned = at != null && scheduleOn;
    const video = isVideo && !planned;
    // Erwähnungen gehen wie in der App mit jedem Beitrag mit (auch mit Video oder GIF), der Zuschnitt nur mit einem Video.
    const extra = {
      ...(trimmed.mentions.length ? { mentions: trimmed.mentions } : {}),
      ...(isVideo && canUse('feedTrim') ? MeshFeed.trimFields(trim) : {}),
      // Stufe 65: die Umfrage – ihr Ende zählt ab dem Posten.
      ...(poll && pollsOn ? MeshFeed.pollFields(poll.options, poll.days, multiOn && poll.multi === true) : {}),
    };
    // Ein Video wandelt das Handy erst um – das dauert; der Dialog wartet nicht darauf.
    if (video) {
      close();
      toast(t('feed_video_posting'));
    }
    try {
      if (plan) {
        // Stufe 66: geplanten Beitrag ändern – ohne neue Dateien an Ort und Stelle (die Kopien am Handy bleiben bzw. fallen
        // weg), mit neuen ersetzt das Handy den Plan samt Medien.
        if (list.length) await api.feedPost({ text: body, files: list, at, scheduled: plan.id, ...extra });
        else await feedRpc('editScheduled', { ...MeshFeed.editScheduledFields(plan.id, kept), text: body, at, ...extra });
        toast(t('feed_scheduled_saved'));
      } else if (planned) {
        if (list.length) await api.feedPost({ text: body, files: list, at, ...extra });
        else await feedRpc('schedule', { text: body, at, ...extra });
        toast(t('feed_schedule_done'));
      } else if (list.length) await api.feedPost({ text: body, files: list, ...refs, ...extra });
      else await feedRpc('send', { text: body, ...refs, ...extra });
      onPosted?.();
      // Gepostet bzw. geplant: Der Entwurf ist verbraucht.
      saveDraft('');
      if (!video) close();
      else toast(t('feed_video_posted'));
      if (S.sideMode === 'feed') loadFeedPage({ quiet: true });
    } catch (e) {
      toast(t(plan ? 'feed_scheduled_save_failed' : planned ? 'feed_schedule_failed' : 'feed_post_failed_reason', { error: errorText(e) }));
      sending = false;
      if (overlay.isConnected) paint();
    }
    // Schon zu (gepostet bzw. ein Video, auf das der Dialog nicht wartet): Jetzt ist auch das Hochladen vorbei.
    if (closed) releaseFiles([...taken]);
  };
  const pickTime = () => feedScheduleDialog((at) => overlay.isConnected && submit(at), input.value.trim().slice(0, 200), laterLabel);
  // Stufe 66 – „Speichern“ behält den Zeitpunkt; liegt er schon hinter uns („Nicht gepostet“), braucht es einen neuen.
  post.onclick = () => (!plan ? submit() : post.disabled ? null : MeshFeed.validScheduleTime(plan.at) ? submit(plan.at) : pickTime());
  if (later) later.onclick = () => !later.disabled && pickTime();
  const requestClose = () => {
    if (sending) return;
    // Stufe 64: Der Text bleibt als Entwurf (auch geleert) – nachgefragt wird nur noch, wenn Fotos bzw. ein Video verloren gingen.
    if (drafting && draftSaved != null) {
      const keep = MeshFeed.draftText(input.value);
      const changed = keep !== draftSaved;
      saveDraft(input.value);
      if (!media.images.length && !media.video) {
        if (keep && changed) toast(t('feed_draft_saved'));
        return close();
      }
    }
    if (!dirty()) return close();
    dialog({ title: t(plan ? 'feed_scheduled_discard' : 'feed_discard'), text: drafting && draftSaved ? t('feed_discard_draft_kept') : null, confirm: t('feed_discard_confirm'), danger: true, onConfirm: close });
  };
  cancel.onclick = requestClose;
  const box = h(
    'div',
    { class: `dialog feed-compose${comment ? ' comment' : ''}${edit ? ' edit' : ''}${plan ? ' planned' : ''}`, role: 'dialog', 'aria-label': title, 'data-scheduled': plan ? plan.id : null },
    h('div', { class: 'pick-head' }, h('h3', {}, title), h('button', { class: 'icon-btn', title: t('close'), 'aria-label': t('close'), onclick: requestClose }, icon('close'))),
    reply ? h('div', { class: 'feed-reply-to' }, t('feed_reply_to', { name: replyName })) : null,
    plan
      ? h('div', { class: `feed-reply-to feed-compose-when${MeshFeed.validScheduleTime(plan.at) ? '' : ' failed'}` }, MeshFeed.validScheduleTime(plan.at) ? t('feed_scheduled_at', { time: scheduledLabel(plan.at) }) : t('feed_scheduled_overdue'))
      : null,
    h(
      'div',
      { class: 'feed-compose-body' },
      avatar(me?.avatarId, 40, me?.name, me?.key),
      // Der Hinweis „nicht vertraulich“ steht nur am eigenen Beitrag (wie in der App).
      h('div', { class: 'feed-compose-main' }, input, pollsOn ? pollBox : null, tiles, edit || reply ? null : h('p', { class: 'feed-compose-note' }, t('feed_compose_note'))),
    ),
    h('div', { class: 'feed-compose-foot' }, edit ? null : add, pollBtn, counter, h('span', { class: 'feed-space' }), h('div', { class: 'buttons' }, cancel, later, post)),
  );
  const overlay = h('div', { class: 'overlay feed-compose-overlay', onclick: (e) => e.target === overlay && requestClose() }, box);
  // Escape fragt erst nach, wenn schon etwas eingegeben ist (app.js).
  overlay.requestClose = requestClose;
  overlay.closeCompose = close;
  // Einfügen (Strg+V): Bilder werden Anhänge, Text landet wie gewohnt im Feld.
  overlay.addEventListener('paste', (e) => {
    const images = Array.from(e.clipboardData?.files || []).filter((f) => /^(image|video)\//.test(f.type));
    if (!images.length) return;
    e.preventDefault();
    fromFileList(images).then(take).catch((err) => toast(errorText(err)));
  });
  overlay.addEventListener('dragover', (e) => {
    if (!e.dataTransfer?.types?.includes('Files')) return;
    e.preventDefault();
    e.stopPropagation();
    e.dataTransfer.dropEffect = 'copy';
    box.classList.add('dropping');
  });
  overlay.addEventListener('dragleave', () => box.classList.remove('dropping'));
  overlay.addEventListener('drop', (e) => {
    box.classList.remove('dropping');
    if (!e.dataTransfer?.files?.length) return;
    e.preventDefault();
    e.stopPropagation();
    fromFileList(e.dataTransfer.files).then(take).catch((err) => toast(errorText(err)));
  });
  overlayRoot().append(overlay);
  paint();
  if (poll) paintPoll();
  if (files.length) take(files);
  input.focus();
  if (drafting) {
    // Der Entwurf des Handys füllt das Feld, solange noch nichts getippt ist; erst danach wird gespeichert.
    feedRpc('draft')
      .then((r) => {
        const saved = MeshFeed.draftText(r?.text);
        if (!overlay.isConnected) return;
        if (saved && !input.value) {
          input.value = saved;
          input.setSelectionRange(saved.length, saved.length);
          overlay.dataset.draft = '1';
          draftSaved = saved;
          paint();
        } else {
          draftSaved = saved;
          if (input.value) saveDraft(input.value);
        }
      })
      .catch(() => {
        // Ohne Antwort kein Entwurf – der Dialog arbeitet wie bisher.
      });
  }
  return overlay;
}

/**
 * Stufe 65 – „Später posten“: Schnellwahl wie in der App (in 1 Stunde, heute 20 Uhr, morgen 8 Uhr, in 24 Stunden) oder
 * „Datum und Uhrzeit wählen …“ mit dem Dialog der geplanten Nachrichten (extras.js scheduleDialog). onPick(Zeitpunkt in ms).
 */
function feedScheduleDialog(onPick, preview = '', title = t('feed_schedule')) {
  const pick = (at) => {
    overlay.remove();
    if (!MeshFeed.validScheduleTime(at)) {
      toast(t('sched_past'));
      return;
    }
    onPick(at);
  };
  const row = (key, at) =>
    h('button', { class: 'feed-choice feed-schedule-choice', type: 'button', 'data-choice': key, onclick: () => pick(at) }, icon('schedule'), h('span', { class: 'feed-schedule-label' }, t(`feed_schedule_${key}`)), h('small', {}, scheduledLabel(at)));
  const custom = h(
    'button',
    {
      class: 'feed-choice feed-schedule-choice feed-schedule-pick',
      type: 'button',
      'data-choice': 'pick',
      onclick: () => {
        overlay.remove();
        // captions: [] – kein Text nötig (ein Beitrag kann nur aus Fotos bestehen), keine Felder.
        scheduleDialog({ title, text: preview, captions: [], confirm: t('feed_schedule_confirm'), onConfirm: (ms) => pick(ms) });
      },
    },
    icon('edit'),
    h('span', { class: 'feed-schedule-label' }, t('feed_schedule_pick')),
  );
  const overlay = h(
    'div',
    { class: 'overlay feed-schedule-overlay', onclick: (e) => e.target === overlay && overlay.remove() },
    h('div', { class: 'dialog feed-schedule', role: 'dialog', 'aria-label': title }, h('h3', {}, title), h('div', { class: 'feed-schedule-choices' }, MeshFeed.scheduleChoices().map((c) => row(c.key, c.at)), custom), h('div', { class: 'buttons' }, h('button', { type: 'button', onclick: () => overlay.remove() }, t('cancel')))),
  );
  overlayRoot().append(overlay);
  return overlay;
}

/** Ablegen in der Zeitleiste (nicht in einem Dialog): Fotos bzw. ein Video öffnen „Neuer Beitrag“ damit. */
function feedDropZone(target) {
  if (S.sideMode !== 'feed' || !S.app?.connected || !canUse('feed') || !(target instanceof Element)) return null;
  if (document.querySelector('.overlay:not(.leaving), .viewer')) return null;
  return target.closest('#sidebar') || (!S.open && target.closest('#conversation')) || null;
}

function feedDropHint(zone) {
  for (const el of document.querySelectorAll('.feed-drop-hint')) if (el.parentElement !== zone) el.remove();
  if (zone && !zone.querySelector(':scope > .feed-drop-hint')) zone.append(h('div', { class: 'drop-hint status-drop-hint feed-drop-hint' }, h('div', {}, icon('gallery'), t('feed_drop'))));
}

document.addEventListener('dragover', (e) => {
  if (!e.dataTransfer?.types?.includes('Files')) return;
  const zone = feedDropZone(e.target);
  feedDropHint(zone);
  if (!zone) return;
  e.preventDefault();
  e.dataTransfer.dropEffect = 'copy';
});
document.addEventListener('dragleave', (e) => {
  if (!e.relatedTarget) feedDropHint(null);
});
document.addEventListener('drop', (e) => {
  feedDropHint(null);
  const zone = feedDropZone(e.target);
  if (!zone || !e.dataTransfer?.files?.length) return;
  e.preventDefault();
  const media = Array.from(e.dataTransfer.files).filter((f) => /^(image|video)\//.test(f.type));
  if (!media.length) {
    toast(t('feed_drop_none'));
    return;
  }
  fromFileList(media)
    .then((files) => files.length && openFeedCompose({ files }))
    .catch((err) => toast(errorText(err)));
});
// Strg+V in der Zeitleiste (nicht in einem Eingabefeld, kein Dialog offen): eingefügtes Bild als neuer Beitrag.
document.addEventListener('paste', (e) => {
  if (S.sideMode !== 'feed' || !S.app?.connected || !canUse('feed')) return;
  if (document.querySelector('.overlay:not(.leaving), .viewer')) return;
  const el = e.target;
  if (el instanceof Element && el.closest('input, textarea, [contenteditable="true"], [contenteditable=""]')) return;
  const images = Array.from(e.clipboardData?.files || []).filter((f) => /^image\//.test(f.type));
  if (!images.length) return;
  e.preventDefault();
  fromFileList(images)
    .then((files) => files.length && openFeedCompose({ files }))
    .catch((err) => toast(errorText(err)));
});

// ------------------------------------------------------------------ Im Chat: „Beitrag im Feed“

/**
 * Karte „Beitrag im Feed“ statt Link und Linkvorschau (app.js bubbleEl) für eine Nachricht, deren Link ein geteilter Beitrag
 * ist (MeshFeed.shareOf): Verfasser, Text und Bild aus der Linkvorschau; ein Klick öffnet den Beitrag im Bereich „Feed“.
 * Nur ab Stufe 62 des Handys – sonst bleibt es bei Link und Linkvorschau.
 */
function feedShareEl(m, ref) {
  const link = m.link;
  // Leerer Titel: Der Beitrag wurde gelöscht (das Handy leert dann die Karte, FeedDao.clearShared).
  const gone = link?.title === '';
  const slot = link?.hasImage && !gone ? h('div', { class: 'lc-img' }) : null;
  const card = h(
    'button',
    { class: `link-card feed-share-card${gone ? ' gone' : ''}`, type: 'button', 'data-feed-post': `${ref.author}/${ref.id}`, title: t(gone ? 'feed_shared_gone' : 'feed_shared_open'), onclick: (e) => { e.stopPropagation(); openFeedPost(ref.author, ref.id); } },
    slot,
    h(
      'div',
      { class: 'lc-body' },
      h('div', { class: 'lc-host feed-share-label' }, icon('feed'), t('feed_shared_label')),
      link?.title ? h('div', { class: 'lc-title' }, link.title) : null,
      link?.description ? h('div', { class: 'lc-desc' }, link.description) : null,
      h('div', { class: 'feed-share-open' }, t(gone ? 'feed_shared_gone' : 'feed_shared_open')),
    ),
  );
  if (slot) {
    const key = `${m.id}#link`;
    const show = (url) => {
      const img = h('img', { alt: '' });
      setImageSource(img, url);
      slot.replaceChildren(img);
    };
    lazyImage(slot, key, () => cachedMedia(key, () => fetchMedia('media', { message: m.id, link: true }), { urgent: false }), show, { onError: () => slot.remove() });
  }
  return card;
}

/** Geteilter Beitrag in der Nachricht m, wenn das Handy den Feed kann – sonst null (Link und Linkvorschau wie bisher). */
function feedShareOf(m) {
  return canUse('feed') ? MeshFeed.shareOf(m) : null;
}

// ------------------------------------------------------------------ Aus dem Chat: „Im Feed posten“

/** Was sich aus der Nachricht m (bzw. ihrem Album) in den Feed posten lässt (MeshFeed.fromChat) – sonst null. */
function feedFromChat(m) {
  if (!canUse('feed') || !m || m.deleted) return null;
  return MeshFeed.fromChat(albumOf(m) || [m], (x) => (isSticker(x) ? null : MeshStoryMedia.fromMessage(x)), KIND.TEXT);
}

/**
 * „Im Feed posten“ im Menü einer Nachricht (actions.js) wie in der App: öffnet „Neuer Beitrag“ vorbelegt – mit dem Text, mit bis
 * zu vier Fotos (samt Bildunterschrift des ersten) oder mit einem Video. Fotos und Videos kommen dafür vom Handy.
 */
async function messageFeedPost(m) {
  const from = feedFromChat(m);
  if (!from) return;
  if (!from.media) {
    openFeedCompose({ text: from.text });
    return;
  }
  try {
    if (from.video) toast(t('status_from_chat_loading'));
    const files = [];
    for (const x of from.media) {
      if (x.kind === KIND.IMAGE) {
        const bytes = await mediaBytes(x.id, { message: x.id });
        files.push({ bytes, name: `MeshUp_${stamp(x.time)}.jpg`, size: bytes.length, mime: 'image/jpeg', url: URL.createObjectURL(new Blob([bytes], { type: 'image/jpeg' })) });
      } else {
        const local = await api.mediaLocal({ message: x.id }, x.file.name || 'file');
        if (!local) throw new Error(t('photo_unavailable'));
        files.push({ ...local, name: x.file.name || local.name, mime: x.file.mime || local.mime });
      }
    }
    openFeedCompose({ files, text: from.text });
  } catch (e) {
    toast(errorText(e));
  }
}

// ------------------------------------------------------------------ Im Profil eines Kontakts: „Feed“

/** So viele Beiträge zeigt die Info eines Kontakts direkt; der Rest steht hinter „Alle Beiträge“ (wie FeedProfileSection). */
const FEED_INFO_POSTS = 3;

/**
 * Der Feed des Kontos key in der Info eines Kontakts (panels.js contactInfoEl) wie in der App: „Folgen“, seine neuesten
 * Beiträge und der Weg zu allen. Füllt sich, sobald das Handy geantwortet hat; null, wenn das Handy den Feed nicht kann.
 */
function feedInfoGroup(key) {
  if (!canUse('feed') || !MeshFeed.validKey(key) || key === S.profile?.key) return null;
  const box = h('div', { class: 'feed-info', 'data-key': key });
  fillFeedInfo(box);
  return box;
}

async function fillFeedInfo(box) {
  const key = box.dataset.key;
  let r;
  try {
    r = await feedRpc('author', { key, limit: FEED_INFO_POSTS + 1 });
  } catch {
    return;
  }
  if (!box.isConnected && box.dataset.filled) return;
  const sig = JSON.stringify(r);
  if (box.dataset.sig === sig) return;
  box.dataset.sig = sig;
  box.dataset.filled = '1';
  const person = r.person;
  const posts = r.posts || [];
  const line = person.follower ? t('feed_follows_you') : posts.length ? t('feed_profile_posts') : t(person.following ? 'feed_profile_empty' : 'feed_profile_empty_follow');
  setChildren(
    box,
    // Eine Zeile auf eigener Fläche wie die übrigen Optionen der Info: Symbol, „Feed“, Stand – rechts „Folgen“; ein Klick
    // öffnet seinen Feed.
    h(
      'div',
      { class: 'feed-info-head', role: 'button', tabindex: '0', onclick: () => openFeedProfile(key) },
      icon('feed'),
      h('span', { class: 'feed-info-text' }, h('b', {}, t('feed_title')), h('small', {}, line)),
      feedFollowButton(person, () => fillFeedInfo(box)),
    ),
    posts.slice(0, FEED_INFO_POSTS).map((p) => feedCard(p, { open: () => openFeedPost(p.author, p.id), inProfile: true })),
    posts.length > FEED_INFO_POSTS || r.more ? h('button', { class: 'feed-text-btn feed-info-all', type: 'button', onclick: () => openFeedProfile(key) }, t('feed_profile_all')) : null,
  );
}

function refreshFeedInfo() {
  for (const box of document.querySelectorAll('.feed-info[data-key]')) fillFeedInfo(box);
}
