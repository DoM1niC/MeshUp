'use strict';

/*
 * Regeln des Feeds am Computer (feed.js, Funktionsstufe 62; ab 63 Bearbeiten, GIFs, Zuschneiden,
 * Erwähnungen und Hinweise; ab 64 Folge-Anfragen, Suche, Einstellungen, Teilen mit Kommentar, Entwurf und Videos in der
 * Karte) ohne Oberfläche – dieselben wie in der App (data.Feeds,
 * ui.feed.FeedParts, docs/feeds.md): geteilte Beiträge im Chat erkennen, Hashtags und Links im Text, Bildraster, Reaktionen,
 * Seiten der Zeitleiste. Die Daten selbst kommen vom Handy (Anfrage „feed“, DesktopFeeds.kt).
 *
 * Läuft in der Oberfläche (window.MeshFeed) und unter Node (test/feed.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshFeed = api;
})(globalThis, () => {
  /** Unter diesem Link geht ein Beitrag als gewöhnliche Nachricht in einen Chat (Feeds.shareUrl). */
  const SHARE_PREFIX = 'https://meshup.3xd.eu/p/';
  const MAX_TEXT = 2000;
  const MAX_IMAGES = 4;
  /** Höchstens so viele Erwähnungen je Beitrag (Feeds.MAX_MENTIONS). */
  const MAX_MENTIONS = 20;
  /** Längstes Video eines Beitrags (Feeds.MAX_VIDEO_MS) – so viel lässt sich beim Zuschneiden höchstens wählen. */
  const MAX_VIDEO_MS = 3 * 60000;
  /** Reaktion ohne Angabe: das Herz. */
  const DEFAULT_REACTION = '❤️';
  /** So viele Beiträge je Seite (das Handy gibt höchstens MAX_PAGE auf einmal). */
  const PAGE = 30;
  const MAX_PAGE = 100;

  const KEY = /^[0-9a-f]{64}$/;
  const ID = /^[A-Za-z0-9-]{1,64}$/;
  // Wie Feeds.TAG: „#Wort“ ab zwei Zeichen, nicht mitten im Wort und nicht nach einem weiteren „#“.
  const TAG = /(?<![\p{L}\p{N}_#])#([\p{L}\p{N}_]{2,50})/gu;
  // Wie FeedParts.LINK: Adressen mit http(s), Satzzeichen am Ende gehören nicht dazu.
  const LINK = /https?:\/\/[^\s<>"]+/g;

  const validKey = (key) => typeof key === 'string' && KEY.test(key);
  const validId = (id) => typeof id === 'string' && ID.test(id);

  function shareUrl(author, id) {
    return `${SHARE_PREFIX}${author}/${id}`;
  }

  /** Der Beitrag hinter einem geteilten Link ({author, id}) oder null, wenn es keiner ist (Feeds.parseShareUrl). */
  function parseShareUrl(url) {
    if (typeof url !== 'string' || !url.startsWith(SHARE_PREFIX)) return null;
    const parts = url.slice(SHARE_PREFIX.length).split('?')[0].split('#')[0].split('/');
    if (parts.length !== 2 || !validKey(parts[0]) || !validId(parts[1])) return null;
    return { author: parts[0], id: parts[1] };
  }

  /**
   * Ist die Chat-Nachricht m ein geteilter Beitrag? Dann {author, id, onlyLink} – onlyLink: Der Text ist nur der Link (die
   * Karte zeigt ihn dann nicht noch einmal). Erkannt an der Linkvorschau bzw. – ohne sie – am Text, der nur der Link ist.
   */
  function shareOf(m) {
    if (!m || m.deleted) return null;
    const text = String(m.text || '').trim();
    const fromText = parseShareUrl(text);
    const ref = parseShareUrl(m.link?.url || '') || fromText;
    if (!ref) return null;
    return { ...ref, onlyLink: !!fromText || text === '' };
  }

  /** Zeile der Chatliste: Ist die letzte Nachricht nur der Link eines geteilten Beitrags? Dann steht dort „Beitrag im Feed“. */
  function isShareText(text) {
    return !!parseShareUrl(String(text || '').trim());
  }

  /** Stellen der Hashtags in text: [{start, end, tag}] – tag klein, ohne „#“ (Feeds.tagRanges). */
  function tagRanges(text) {
    return [...String(text || '').matchAll(TAG)].map((m) => ({ start: m.index, end: m.index + m[0].length, tag: m[1].toLowerCase() }));
  }

  /** Hashtags in text, klein, je einmal, in der Reihenfolge des Texts (Feeds.tags). */
  function tags(text) {
    return [...new Set(tagRanges(text).map((r) => r.tag))];
  }

  /** Brauchbare Erwähnungen in text (Stufe 63): mit „@“ am Anfang, ganz im Text, ohne Überlappung, nach Lage (Mentions.clean). */
  function mentionRanges(text, mentions) {
    const s = String(text || '');
    const out = [];
    for (const m of [...(Array.isArray(mentions) ? mentions : [])].filter(Boolean).sort((a, b) => a.start - b.start)) {
      if (typeof m.id !== 'string' || !m.id || !Number.isInteger(m.start) || !Number.isInteger(m.length)) continue;
      if (m.start < 0 || m.length < 2 || m.start + m.length > s.length || s[m.start] !== '@') continue;
      if (out.length && m.start < out[out.length - 1].end) continue;
      out.push({ start: m.start, end: m.start + m.length, mention: m.id });
      if (out.length >= MAX_MENTIONS) break;
    }
    return out;
  }

  /**
   * Text eines Beitrags in Stücken: {text} | {text, url} | {text, tag} | {text, mention} – Links, Hashtags und (Stufe 63)
   * Erwähnungen der Reihe nach; ein „#“ in einem Link (Anker) bleibt Teil des Links, eine Erwähnung geht vor (wie
   * FeedParts.feedText).
   */
  function textParts(text, mentions = null) {
    const s = String(text || '');
    const people = mentionRanges(s, mentions);
    const covered = (r, list) => list.some((l) => r.start < l.end && r.end > l.start);
    const links = [...s.matchAll(LINK)]
      .map((m) => {
        const url = m[0].replace(/[.,;:!?)]+$/, '');
        return { start: m.index, end: m.index + url.length, url };
      })
      .filter((r) => !covered(r, people));
    const hash = tagRanges(s).filter((r) => !links.some((l) => r.start >= l.start && r.start < l.end) && !covered(r, people));
    const out = [];
    let last = 0;
    for (const r of [...links, ...hash, ...people].sort((a, b) => a.start - b.start)) {
      if (r.start < last) continue;
      if (r.start > last) out.push({ text: s.slice(last, r.start) });
      const part = s.slice(r.start, r.end);
      out.push(r.url ? { text: part, url: r.url } : r.mention ? { text: part, mention: r.mention } : { text: part, tag: r.tag });
      last = r.end;
    }
    if (last < s.length) out.push({ text: s.slice(last) });
    return out;
  }

  /** Filter-Chips über der Zeitleiste: die häufigsten Hashtags, der gewählte bleibt vorn stehen, auch wenn er selten wird. */
  function tagChips(top, selected) {
    return [...new Set([...(selected ? [selected] : []), ...(top || [])])];
  }

  const keyOf = (p) => `${p.author}/${p.id}`;

  /** Der Beitrag, dem Reaktionen und Kommentare gelten: bei einem geteilten das Original. */
  function target(p) {
    return p.boost ? { author: p.boost.author, id: p.boost.id } : { author: p.author, id: p.id };
  }

  /** Wer im Kopf der Karte steht: bei einem geteilten Beitrag der Verfasser des Originals mit dessen Zeit. */
  function head(p) {
    if (p.boost) return { key: p.boost.author, name: p.boost.name, avatarId: p.boost.avatarId ?? null, at: p.boost.at, contact: !!p.boost.contact };
    return { key: p.author, name: p.name, avatarId: p.avatarId ?? null, at: p.at, contact: !!p.contact };
  }

  /**
   * Chips unter dem Beitrag: je Emoji mit Zahl, die eigene markiert, häufigste zuerst. Nur Herzen: keine – die Zahl am Herz
   * genügt (FeedParts.FeedReactionChips).
   */
  function reactionChips(p) {
    const list = (p.reactions || []).filter((r) => r && r.count > 0);
    if (!list.length || (list.length === 1 && list[0].emoji === DEFAULT_REACTION)) return [];
    return list.map((r) => ({ emoji: r.emoji, count: r.count, mine: r.emoji === p.myReaction }));
  }

  /** Was „emoji antippen“ schickt: dieselbe Reaktion noch einmal nimmt sie zurück (null). */
  function toggleReaction(p, emoji) {
    return emoji === p.myReaction ? null : emoji;
  }

  /** Das Herz: setzen bzw. die eigene Reaktion (welche auch immer) zurücknehmen. */
  function heartReaction(p) {
    return p.myReaction ? null : DEFAULT_REACTION;
  }

  /** Beitrag, nachdem ich auf emoji (null = keine) gewechselt habe – sofort sichtbar, bis das Handy den Stand schickt (Feeds.switchReaction). */
  function withReaction(p, emoji) {
    const counts = new Map((p.reactions || []).map((r) => [r.emoji, r.count]));
    if (p.myReaction) counts.set(p.myReaction, (counts.get(p.myReaction) || 0) - 1);
    if (emoji) counts.set(emoji, (counts.get(emoji) || 0) + 1);
    const reactions = [...counts].filter(([, n]) => n > 0).map(([e, count]) => ({ emoji: e, count }));
    return { ...p, reactions, likes: reactions.reduce((n, r) => n + r.count, 0), myReaction: emoji || null };
  }

  /** Raster der Fotos: 1 groß, 2 nebeneinander, 3 = eins breit über zweien, 4 im Quadrat (FeedParts.FeedImages). */
  function gridKind(count) {
    return ['none', 'one', 'two', 'three', 'four'][Math.max(0, Math.min(4, count | 0))];
  }

  /** Seitenverhältnis eines einzelnen Fotos bzw. Videos: wie es ist, aber nicht extremer als 0,7 … 2,4. */
  function ratio(w, h, fallback = 1.5) {
    return w > 0 && h > 0 ? Math.min(2.4, Math.max(0.7, w / h)) : fallback;
  }

  /** Länge eines Videos als „m:ss“. */
  function videoTime(ms) {
    const sec = Math.floor((Number(ms) || 0) / 1000);
    return `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, '0')}`;
  }

  /** Verweis auf das Video eines Beitrags für „fileInfo“/„fileChunk“ ({feed: "<Konto>/<ID>"}). */
  function fileRef(p) {
    return { feed: keyOf(p) };
  }

  /** Zustand des Knopfs „Folgen“: none | requested | following (FeedFollowState). */
  function followState(person) {
    return person?.following === 2 ? 'following' : person?.following === 1 ? 'requested' : 'none';
  }

  /** Bezug eines Kommentars auf einen anderen: {name, text} – text null, wenn der Kommentar hier nicht (mehr) liegt. */
  function quoteOf(reply, replies) {
    if (!reply?.quote) return null;
    const q = (replies || []).find((r) => r.id === reply.quote.id && r.author === reply.quote.author);
    return { name: q?.name || reply.quote.name || '', text: q ? q.text || '' : null };
  }

  /** Angaben für die nächste Seite hinter posts. */
  function cursorOf(posts) {
    const last = posts?.[posts.length - 1];
    return last ? { beforeAt: last.at, beforeId: last.id } : {};
  }

  /** Seite page an old hängen, ohne Doppelte (ein Beitrag kann zwischen zwei Anfragen gewandert sein). */
  function mergePage(old, page) {
    const seen = new Set((old || []).map(keyOf));
    return [...(old || []), ...(page || []).filter((p) => !seen.has(keyOf(p)))];
  }

  /** So viele Beiträge fragt ein Auffrischen an, damit das schon Geladene stehen bleibt. */
  function refreshLimit(loaded) {
    return Math.min(MAX_PAGE, Math.max(PAGE, loaded | 0));
  }

  /** Lässt sich aus Text und Anhängen etwas posten? Zu viele Fotos bzw. zu langer Text nicht. */
  function canPost(text, images, video) {
    const body = String(text || '').trim();
    if (body.length > MAX_TEXT || (images || 0) > MAX_IMAGES) return false;
    return body.length > 0 || (images || 0) > 0 || !!video;
  }

  /**
   * Gewählte Dateien für einen neuen Beitrag: ein Video ersetzt alles (ein Beitrag hat Fotos oder ein Video), sonst kommen
   * die Fotos dazu, höchstens MAX_IMAGES (wie FeedComposeScreen). files/have: [{mime, …}]; liefert {images, video, dropped}.
   * allowGif (Stufe 63): Eine GIF-Datei zählt wie ein Video (steht dann in video).
   */
  function pickMedia(have, files, allowVideo = true, allowGif = false) {
    const list = files || [];
    // Stufe 63: Eine GIF-Datei geht unverändert und allein mit, wie ein Video (FeedComposeScreen) – ältere Handys machen ein Foto daraus.
    const video = allowVideo ? list.find((f) => /^video\//.test(f.mime || '') || (allowGif && isGif(f.mime))) : null;
    if (video) return { images: [], video, dropped: list.length - 1 };
    const photos = list.filter((f) => /^image\//.test(f.mime || ''));
    // Nichts Brauchbares dabei: Was schon gewählt ist, bleibt.
    if (!photos.length) return { images: have?.images || [], video: have?.video || null, dropped: list.length };
    const all = [...(have?.images || []), ...photos];
    return { images: all.slice(0, MAX_IMAGES), video: null, dropped: list.length - photos.length + Math.max(0, all.length - MAX_IMAGES) };
  }

  /**
   * „Im Feed posten“ aus dem Chat (wie die App, ChatScreen): parts = die Nachricht bzw. alle Teile ihres Albums, kindOf(m) =
   * 'image' | 'video' | null (storymedia.js fromMessage; Sticker und „Einmal ansehen“ null). Liefert {text} für eine
   * Textnachricht, {media: [...], video, text} für bis zu vier Fotos (Text = Bildunterschrift des ersten) oder ein Video – sonst null.
   */
  function fromChat(parts, kindOf, textKind = 0) {
    const list = (parts || []).filter(Boolean);
    if (!list.length) return null;
    const kinds = list.map((m) => kindOf(m));
    if (kinds.every(Boolean)) {
      const photos = kinds.every((k) => k === 'image');
      if (!(photos && list.length <= MAX_IMAGES) && list.length !== 1) return null;
      const caption = list.find((m) => String(m.text || '').trim())?.text || '';
      return { media: list, video: !photos, text: String(caption).slice(0, MAX_TEXT) };
    }
    const m = list.length === 1 ? list[0] : null;
    if (!m || m.deleted || m.viewOnce || m.kind !== textKind || !String(m.text || '').trim()) return null;
    return { text: String(m.text).slice(0, MAX_TEXT) };
  }

  /** GIF-Datei? */
  function isGif(mime) {
    return String(mime || '').split(';')[0].trim().toLowerCase() === 'image/gif';
  }

  /** Was ein Beitrag an Medien zeigt: 'gif' (Stufe 63, läuft in Schleife) | 'video' | 'images' | null. */
  function mediaKind(p) {
    if (p?.gif) return 'gif';
    if (p?.video) return 'video';
    return p?.images?.length ? 'images' : null;
  }

  /** Lässt sich der Text von p ändern? Eigene Beiträge und Kommentare, kein geteiltes Abbild – das Handy sagt es (canEdit, Stufe 63). */
  function canEdit(p) {
    return !!p?.canEdit && !!p.mine && !p.boost;
  }

  /**
   * Lässt sich die Änderung speichern? Text oder Erwähnungen (mentions = die im neuen Text, null = unverändert) müssen sich
   * geändert haben, und – ohne Fotos, Video oder GIF – muss Text übrig bleiben (FeedRepository.edit).
   */
  function canSaveEdit(p, text, mentions = null) {
    const body = String(text || '').trim();
    if (body.length > MAX_TEXT) return false;
    const ids = (list, s) => JSON.stringify(mentionRanges(s, list).map((m) => [m.mention, m.start, m.end]));
    const same = body === String(p?.text || '').trim() && (mentions == null || ids(mentions, body) === ids(p?.mentions, body));
    if (same) return false;
    return body.length > 0 || !!mediaKind(p);
  }

  /** Zuschnitt eines Videos für „send“ (Stufe 63): {trimStartMs, trimEndMs} oder {} – nur ein gültiger Abschnitt, höchstens MAX_VIDEO_MS. */
  function trimFields(range) {
    const s = Number(range?.startMs);
    const e = Number(range?.endMs);
    if (!range || !Number.isFinite(s) || !Number.isFinite(e) || s < 0 || e <= s || e - s > MAX_VIDEO_MS) return {};
    return { trimStartMs: Math.round(s), trimEndMs: Math.round(e) };
  }

  /** Follower aus „mentionable“ als Einträge für die Vorschläge (mentionsuggest.js): {id, mentionName, name, avatarId}. */
  function mentionPeople(people) {
    return (people || []).filter((p) => p && validKey(p.key) && !p.mine).map((p) => ({ id: p.key, mentionName: p.name, name: p.name, detail: null, avatarId: p.avatarId ?? null, me: false }));
  }

  /** Zahl an der Leiste „Feed“ wie am Reiter der App („Feed (3)“): 0 = keine. */
  function freshCount(n) {
    return Math.max(0, Math.floor(Number(n) || 0));
  }

  const NOTICE_KINDS = Object.freeze(['follow', 'request', 'comment', 'answer', 'reaction', 'mention']);

  /**
   * Hinweis des Feeds (Ereignis „feedNotice“, Stufe 63) als Benachrichtigung – wie Notifier.notifyFeed der App: {title: Schlüssel
   * des Texts, params, body, target, tag}. target = {author, id} (Beitrag öffnen) bzw. {key} (Feed des Kontos); tag = eine
   * Benachrichtigung je Beitrag und Art. preview false: ohne den Text des Kommentars. null = unbrauchbar.
   */
  function notice(m, preview = true) {
    if (!m || !NOTICE_KINDS.includes(m.kind) || !validKey(m.key)) return null;
    const post = validKey(m.author) && validId(m.post) ? { author: m.author, id: m.post } : null;
    const text = typeof m.text === 'string' ? m.text.trim() : '';
    const reaction = m.kind === 'reaction';
    // Mehrere Reaktionen auf denselben Beitrag fassen sich zusammen: „Anna und 2 weitere haben reagiert“.
    const others = reaction ? freshCount(m.others) : 0;
    return {
      title: others > 0 ? 'feed_notice_reaction_more' : `feed_notice_${m.kind}`,
      params: { name: String(m.name || '').trim() || '?', emoji: reaction ? text || DEFAULT_REACTION : '', count: others },
      body: preview && !reaction && m.kind !== 'follow' && m.kind !== 'request' ? text.slice(0, 200) : '',
      target: post || { key: m.key },
      tag: `feed:${m.kind}:${post ? post.id : m.key}`,
    };
  }

  /** Ziel einer Feed-Benachrichtigung prüfen (kommt über den Hauptprozess zurück): {author, id} | {key} | null. */
  function noticeTarget(v) {
    if (validKey(v?.author) && validId(v?.id)) return { author: v.author, id: v.id };
    return validKey(v?.key) ? { key: v.key } : null;
  }

  // ---------------------------------------------------------------- Stufe 64

  /** Längster Suchtext der Zeitleiste (DesktopFeeds.MAX_QUERY). */
  const MAX_QUERY = 100;
  /** Bis zu dieser Größe holt der Computer ein fertiges Video von selbst, um es in der Karte abzuspielen. */
  const VIDEO_INLINE_MAX = 20 * 1024 * 1024;
  /** Aufbewahrung fremder Beiträge in Tagen, wenn das Handy keine Auswahl nennt (FeedPrefs.KEEP_CHOICES; 0 = für immer). */
  const KEEP_CHOICES = Object.freeze([30, 90, 365, 0]);
  const PREF_FLAGS = Object.freeze(['autoplayVideos', 'notifyFollowers', 'notifyComments', 'notifyReactions', 'notifyMentions']);
  const POLICIES = Object.freeze(['everyone', 'contacts', 'approve']);

  /** Suchtext für „timeline“ (query): ohne Rand, höchstens MAX_QUERY Zeichen; null = keiner. */
  function searchQuery(text) {
    const q = String(text ?? '').trim().slice(0, MAX_QUERY);
    return q || null;
  }

  /** Offene Folge-Anfragen aus „people“ (requests), neueste zuerst – nur brauchbare Konten, wer schon folgt, fällt weg. */
  function requestsOf(view) {
    return (Array.isArray(view?.requests) ? view.requests : [])
      .filter((p) => p && validKey(p.key) && !p.follower)
      .sort((a, b) => (Number(b.requestAt) || 0) - (Number(a.requestAt) || 0));
  }

  /** Liste „Follower“ ohne die, deren Anfrage noch offen ist (sie stehen darüber). */
  function followersWithoutRequests(view) {
    const open = new Set(requestsOf(view).map((p) => p.key));
    return (view?.followers || []).filter((p) => !open.has(p.key));
  }

  /**
   * Läuft das Video von p stumm in der Karte? Wenn es am Handy ganz vorliegt (ready), die Einstellung „Videos automatisch
   * abspielen“ an ist (autoplay) und es nicht größer als max ist (unbekannte Größe: nein) – wie FeedParts.FeedVideo.
   */
  function inlineVideo(p, autoplay, max = VIDEO_INLINE_MAX) {
    const v = p?.video;
    if (!v || p.gif || autoplay !== true || v.ready !== true) return false;
    const size = Number(v.size) || 0;
    return size > 0 && size <= max;
  }

  /** Felder für „boost“ (Stufe 64): {comment} mit dem eigenen Text dazu – oder {} ohne. */
  function boostFields(comment) {
    const text = String(comment ?? '').trim().slice(0, MAX_TEXT);
    return text ? { comment: text } : {};
  }

  /** Text des Entwurfs, wie ihn das Handy ablegt (FeedRepository.saveDraft): höchstens MAX_TEXT, nur Leerraum = keiner. */
  function draftText(text) {
    const s = String(text ?? '').slice(0, MAX_TEXT);
    return s.trim() ? s : '';
  }

  /**
   * Antwort von „prefs“ für die Seite der Einstellungen: {keepDays, keepChoices, policy, autoplayVideos, notify…} – Unbekanntes
   * fällt auf die Vorgaben der App zurück (FeedPrefs).
   */
  function prefsOf(r) {
    const p = r?.prefs || {};
    const choices = (Array.isArray(r?.keepChoices) ? r.keepChoices : []).filter((d) => Number.isInteger(d) && d >= 0);
    const keepChoices = choices.length ? choices : [...KEEP_CHOICES];
    const out = { keepDays: keepChoices.includes(p.keepDays) ? p.keepDays : 90, keepChoices, policy: POLICIES.includes(r?.policy) ? r.policy : 'everyone' };
    for (const f of PREF_FLAGS) out[f] = p[f] !== false;
    return out;
  }

  /** Eine Änderung für „setPrefs“: {keepDays} (nur eine der Wahlmöglichkeiten) bzw. {<Schalter>: bool}; null = unbrauchbar. */
  function prefsPatch(field, value, choices = KEEP_CHOICES) {
    if (field === 'keepDays') return choices.includes(value) ? { keepDays: value } : null;
    return PREF_FLAGS.includes(field) && typeof value === 'boolean' ? { [field]: value } : null;
  }

  /** Text der Mitteilung zum „Folge mir“-Link (zum Kopieren): nur ein meshup://add-Link mit f=1 – sonst null. */
  function followLink(link) {
    const s = String(link ?? '').trim();
    return /^meshup:\/\/add\?[A-Za-z0-9_\-%.~=&+]+$/.test(s) && /[?&]f=1(&|$)/.test(s) ? s : null;
  }

  /** Rückfrage vor dem Löschen: eigener Beitrag bzw. Kommentar – oder ein fremder Kommentar unter einem eigenen Beitrag. */
  function deleteKind(p) {
    if (!p?.canDelete && !p?.mine) return null;
    return p.mine ? 'own' : 'comment';
  }

  return Object.freeze({
    fromChat,
    deleteKind,
    SHARE_PREFIX,
    MAX_TEXT,
    MAX_IMAGES,
    DEFAULT_REACTION,
    PAGE,
    MAX_PAGE,
    validKey,
    validId,
    shareUrl,
    parseShareUrl,
    shareOf,
    isShareText,
    tagRanges,
    tags,
    textParts,
    tagChips,
    keyOf,
    target,
    head,
    reactionChips,
    toggleReaction,
    heartReaction,
    withReaction,
    gridKind,
    ratio,
    videoTime,
    fileRef,
    followState,
    quoteOf,
    cursorOf,
    mergePage,
    refreshLimit,
    canPost,
    pickMedia,
    MAX_MENTIONS,
    MAX_VIDEO_MS,
    mentionRanges,
    isGif,
    mediaKind,
    canEdit,
    canSaveEdit,
    trimFields,
    mentionPeople,
    freshCount,
    notice,
    noticeTarget,
    MAX_QUERY,
    VIDEO_INLINE_MAX,
    KEEP_CHOICES,
    searchQuery,
    requestsOf,
    followersWithoutRequests,
    inlineVideo,
    boostFields,
    draftText,
    prefsOf,
    prefsPatch,
    followLink,
  });
});
