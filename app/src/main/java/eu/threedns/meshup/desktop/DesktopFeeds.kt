package eu.threedns.meshup.desktop

import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedLikeEntity
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Feed am Computer (Funktionsstufe 62, desktop/src/renderer/feed.js) – wie der Feed der App (docs/feeds.md, data.FeedRepository,
 * ui.feed). Ohne Android, damit es sich testen lässt; beantwortet in [DesktopApi]. Der Computer hält nichts selbst: Jede Ansicht
 * fragt das Handy, das Ereignis [EVENT] sagt, wann sie neu zu holen ist.
 *
 * [REQUEST] `{action, …}` – ein Beitrag heißt in Anfragen `author` (Konto) + `post` (seine ID; „id“ ist die Nummer der Anfrage):
 *  - [TIMELINE] `{limit?, beforeAt?, beforeId?, tag?}` → `{posts, more, tags, new}`: die Zeitleiste, neueste zuerst, seitenweise
 *    ([limit] höchstens [MAX_PAGE]; weiter mit `at`/`id` des letzten Beitrags). `tag` (klein, ohne „#“) filtert nach Hashtag,
 *    `tags` sind die häufigsten der ganzen Zeitleiste (Filter-Chips), `new` die Zahl neuer fremder Beiträge seit dem letzten Blick.
 *  - [AUTHOR] `{key, limit?, beforeAt?, beforeId?}` → `{person, posts, more, followers, following}`: Beiträge eines Kontos
 *    (ohne Kommentare); die beiden Zahlen nur beim eigenen Konto.
 *  - [POST] `{author, post}` → `{found: true, post, replies}` bzw. `{found: false, person}`: ein Beitrag (oder ein Abbild, mit
 *    dem ihn jemand geteilt hat) samt Kommentaren, älteste zuerst – sie gelten dem Original.
 *  - [PEOPLE] `{}` → `{following, followers, suggestions, muted, policy}`: je eine Liste von Personen (Vorschläge = gespeicherte,
 *    nicht blockierte MeshUp-Kontakte, wem ich noch nicht folge zuerst); `policy` = wer mir folgen darf ([POLICIES]).
 *  - [POLICY] `{policy}` → `{}`: „Wer darf mir folgen“ setzen – `everyone`, `contacts` oder `approve` (gilt für neue Anfragen).
 *  - [SEND] `{text?, uploads?: [{upload, size, mime?}], reply?: {author, id}, quote?: {author, id}}` → `{post}`: neuer Beitrag
 *    bzw. Kommentar (auch Kommentare und Antworten mit Fotos oder Video). Bis zu vier Fotos (vorher per „upload“) oder ein Video (`mime` video/… bzw. am Kopf der Datei erkannt –
 *    umgewandelt wie in der App, das dauert; der Computer wartet lange genug, geht die Verbindung vorher verloren, wird er
 *    trotzdem fertig). `quote` = Antwort auf diesen Kommentar. Fehler NO_TEXT (nichts zu posten), IMAGE, VIDEO, SEND_FAILED.
 *  - [REACT] `{author, post, emoji}` → `{}`: eigene Reaktion setzen, `emoji: null` nimmt sie zurück (auch am eigenen Beitrag).
 *  - [BOOST] `{author, post}` → `{post}`: im eigenen Feed teilen (NOT_ALLOWED: eigener Beitrag, Kommentar, Video noch nicht da).
 *  - [DELETE] `{post, author?}` → `{}`: eigenen Beitrag bzw. Kommentar bei allen löschen; mit `author` = Konto eines anderen
 *    dessen Kommentar unter einem eigenen Beitrag entfernen (bei mir und meinen Followern). Sonst NOT_ALLOWED.
 *  - [FOLLOW] `{key, follow}` → `{}`, [REMOVE_FOLLOWER] `{key}` → `{}`, [MUTE] `{key, muted}` → `{}` (ausblenden, nur am Handy
 *    und seinen Computern).
 *  - [SHARE] `{author, post, targets}` → wie „forward“ mit `targets` (`{sent, skipped, reason, chats, failed}`): als Nachricht
 *    mit Linkvorschau in Chats (Ziele aus „forwardTargets“; Broadcast-Listen und Chats unter einem Pseudonym fallen weg).
 *  - [LIKERS] `{post}` → `{likers: [{key, name, avatarId, emoji, at}]}`: wer auf meinen Beitrag reagiert hat.
 *  - [SEEN] `{}` → `{}`: Feed angesehen – der Punkt am Reiter der App und an der Leiste des Computers geht aus.
 *
 * Stufe 63 ([EXTRAS_API]) – was in der App seit Stufe 62 dazukam:
 *  - [EDIT] `{post, text, mentions?}` → `{}`: Text eines eigenen Beitrags bzw. Kommentars ändern (FeedRepository.edit; Fotos,
 *    Video und Bezug bleiben; `mentions` = die Erwähnungen im neuen Text, wie bei [SEND]). NOT_ALLOWED: nicht meiner bzw. ein geteiltes Abbild; NO_TEXT: ohne Text bliebe
 *    nichts zu zeigen. Am Beitrag stehen dazu `canEdit` und `editedAt` (0 = nie bearbeitet).
 *  - [MENTIONABLE] `{}` → `{people}`: wen ich in einem Beitrag erwähnen kann – meine Follower (nicht blockiert), nach Name.
 *  - [SEND] nimmt `mentions: [{id, start, length}]` (wie „send“ im Chat, [DesktopMentions.parse]; erwähnt bleibt, wer mir
 *    folgt), für ein Video `trimStartMs`/`trimEndMs` ([DesktopVideoTrim], höchstens
 *    [Feeds.MAX_VIDEO_MS]) und eine einzelne GIF-Datei (`mime` image/gif bzw. am Kopf erkannt): Sie geht unverändert als
 *    Datei (FeedRepository.postGif) und läuft bei den Empfängern in Schleife.
 *  - Am Beitrag `mentions: [{id, start, length}]` (Bereiche im `text`, ein Klick öffnet den Feed des Kontos) und
 *    `gif: {w, h, thumbId, size} | null` – die Datei per „fileInfo“/„fileChunk“ mit `feed` wie ein Video. Ein GIF steht
 *    nicht in `video`; sein erstes Bild steht zusätzlich in `images`, damit ältere Computer ein Standbild zeigen.
 *  - Ereignis [NOTICE] `{kind, key, name, avatarId, author, post, text, others}` ([noticeJson]): Hinweis wie die
 *    Benachrichtigung der App (Notifier.notifyFeed) – `kind` follow | request | comment | answer | reaction | mention, `key`/`name` = wer,
 *    `author` + `post` = der Beitrag, den ein Klick öffnet (null: der Feed von `key`), `text` = Text des Kommentars bzw. das
 *    Emoji, `others` = so viele weitere haben auf denselben Beitrag reagiert. Es gelten die Schalter des Handys unter Feed →
 *    Einstellungen (FeedPrefs: Follower, Kommentare, Reaktionen, Erwähnungen). Nur während der Verbindung, nichts wird
 *    nachgereicht.
 *
 * Stufe 64 ([MORE_API]) – was die App schon konnte, der Computer aber noch nicht:
 *  - [PEOPLE] nennt dazu `requests`: offene Folge-Anfragen (neueste zuerst; an der Person `requestAt`), [ANSWER_REQUEST]
 *    `{key, accept}` → `{}` nimmt eine an bzw. lehnt sie ab (FeedRepository.answerRequest). [TIMELINE] und – beim eigenen
 *    Konto – [AUTHOR] nennen ihre Zahl als `requests`.
 *  - [FOLLOW_LINK] `{}` → `{link}`: mein „Folge mir“-Link (Kontaktkarte mit `f=1`, [followLink]) – der Computer zeigt ihn
 *    als Link und QR-Code.
 *  - [TIMELINE] nimmt `query` (Suche im Text, höchstens [MAX_QUERY] Zeichen); `tag` und `query` fragen die Datenbank
 *    (FeedRepository.observeFiltered) wie in der App.
 *  - [PREFS] `{}` → `{prefs: {keepDays, autoplayVideos, notifyFollowers, notifyComments, notifyReactions, notifyMentions},
 *    keepChoices, policy}` und [SET_PREFS] `{keepDays?, autoplayVideos?, notify…?}` → dasselbe: die Einstellungen des Feeds
 *    am Handy (FeedPrefs; „Wer darf mir folgen“ bleibt [POLICY]). BAD_REQUEST: `keepDays` nicht aus `keepChoices`.
 *  - [BOOST] nimmt `comment`: Teilen mit eigenem Text; am Beitrag steht er als `comment` (über dem Original gezeigt).
 *  - [DRAFT] `{}` → `{text}` und [SAVE_DRAFT] `{text}` → `{}`: der angefangene neue Beitrag des Handys (nur Text; leer = keiner).
 *  - [BLOCK] `{key}` → `{}`: Konto blockieren (ChatRepository.setBlocked wie in der App – es folgt nicht mehr, ich ihm
 *    nicht mehr, seine Beiträge und Kommentare verschwinden). NOT_ALLOWED beim eigenen Konto.
 *  - Am Video eines Beitrags `ready` (liegt am Handy ganz vor) und `size` (Bytes, 0 = unbekannt); [TIMELINE], [AUTHOR] und
 *    [POST] nennen `autoplay` (FeedPrefs.autoplayVideos): Dann läuft ein fertiges Video stumm in Schleife in der Karte.
 *  - Das Ereignis [EVENT] kommt auch, wenn sich die Einstellungen des Feeds ändern.
 *
 * Beitrag ([postJson]): `{author, id, name, avatarId, mine, at, text, images: [{id, w, h}], video: {ms, w, h, thumbId} | null,
 * link: {url, title, description, imageId} | null, reply: {author, id} | null, quote: {author, id, name} | null, boost: {author, id,
 * name, avatarId, contact, at} | null, likes, replies, reactions: [{emoji, count}], myReaction, canBoost, canDelete, contact}`
 * – ab Stufe 64 dazu `comment` und am Video `ready`, `size`
 * (`contact`: der Verfasser ist ein gespeicherter Kontakt – „Profil öffnen“; `canDelete`: eigener Beitrag bzw. fremder Kommentar
 * unter einem eigenen). Bei einem geteilten Beitrag
 * sind `author`/`name` der, der teilt, und `boost` das Original (ihm gelten Reaktionen und Kommentare). Bilder (`images[].id`,
 * `thumbId`, `imageId`, `avatarId`) holt der Computer per [MEDIA] `{image}`; das Video per „fileInfo“/„fileChunk“/„download“ mit
 * `feed: "<author>/<id>"`.
 *
 * Person ([personJson]): `{key, name, avatarId, mine, contact, following (0 nein, 1 angefragt, 2 ja), follower, muted}` – ab
 * Stufe 64 dazu `requestAt`.
 *
 * Ereignis [EVENT] `{new}` beim Verbinden und bei jeder Änderung am Feed (Beiträge, Kommentare, Reaktionen, Folgen).
 *
 * Computer vor Stufe 64 überlesen `requests`, `comment`, `ready`, `size` und `autoplay`; Handys vor Stufe 64 kennen die
 * neuen Aktionen nicht (BAD_REQUEST) und überlesen `query` und `comment` – der Computer bietet das alles erst ab
 * [MORE_API] an.
 *
 * Ältere Computer (Stufe 62) bekommen [NOTICE] nicht und überlesen die neuen Felder; ältere Handys kennen die neuen Aktionen
 * nicht (BAD_REQUEST) – der Computer bietet sie erst ab [EXTRAS_API] an.
 *
 * Handys vor Stufe 62 kennen nichts davon – der Computer zeigt die Leiste „Feed“ dann gesperrt (phonecompat.js, `feed`), geteilte
 * Beiträge im Chat bleiben dort Link und Linkvorschau.
 */
internal object DesktopFeeds {
    /** Ab dieser Stufe des Handys gibt es den Feed am Computer (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 62

    const val REQUEST = "feed"
    const val EVENT = "feed"

    /** Bild eines Beitrags (Foto, Vorschaubild eines Videos, Bild der Linkvorschau): `{image}` → `{mime, data}`. */
    const val MEDIA = "feedMedia"

    const val TIMELINE = "timeline"
    const val AUTHOR = "author"
    const val POST = "post"
    const val PEOPLE = "people"
    const val SEND = "send"
    const val REACT = "react"
    const val BOOST = "boost"
    const val DELETE = "delete"
    const val FOLLOW = "follow"
    const val REMOVE_FOLLOWER = "removeFollower"
    const val MUTE = "mute"
    const val SHARE = "share"
    const val LIKERS = "likers"
    const val SEEN = "seen"
    const val POLICY = "policy"

    /**
     * Ab dieser Stufe: Bearbeiten ([EDIT]), Erwähnungen ([MENTIONABLE], `mentions`), GIFs, Videos zuschneiden und das Ereignis
     * [NOTICE] (phonecompat.js `feedEdit`, `feedMentions`, `feedGif`, `feedTrim`, `feedNotices`).
     */
    const val EXTRAS_API = 63
    const val EDIT = "edit"
    const val MENTIONABLE = "mentionable"

    /** Hinweis des Feeds (neuer Follower, Kommentar, Antwort, Reaktion, Erwähnung) – [noticeJson]. */
    const val NOTICE = "feedNotice"

    /**
     * Ab dieser Stufe: Folge-Anfragen ([ANSWER_REQUEST]), „Folge mir“-Link ([FOLLOW_LINK]), Suche (`query`), Einstellungen
     * ([PREFS], [SET_PREFS]), Teilen mit Kommentar, Entwurf ([DRAFT], [SAVE_DRAFT]), Blockieren ([BLOCK]) und Videos in der
     * Karte (phonecompat.js `feedRequests`, `feedFollowLink`, `feedSearch`, `feedSettings`, `feedBoostComment`, `feedDraft`,
     * `feedBlock`, `feedInlineVideo`).
     */
    const val MORE_API = 64
    const val ANSWER_REQUEST = "answerRequest"
    const val FOLLOW_LINK = "followLink"
    const val PREFS = "prefs"
    const val SET_PREFS = "setPrefs"
    const val DRAFT = "draft"
    const val SAVE_DRAFT = "saveDraft"
    const val BLOCK = "block"

    val ACTIONS = setOf(
        TIMELINE, AUTHOR, POST, PEOPLE, SEND, REACT, BOOST, DELETE, FOLLOW, REMOVE_FOLLOWER, MUTE, SHARE, LIKERS, SEEN, POLICY, EDIT, MENTIONABLE,
        ANSWER_REQUEST, FOLLOW_LINK, PREFS, SET_PREFS, DRAFT, SAVE_DRAFT, BLOCK,
    )

    /** Längster Suchtext der Zeitleiste. */
    const val MAX_QUERY = 100

    /** Suchtext aus [TIMELINE] (Stufe 64): ohne Rand, höchstens [MAX_QUERY] Zeichen; null = keiner. */
    fun query(request: JsonObject): String? = request.str("query")?.trim()?.take(MAX_QUERY)?.takeIf { it.isNotEmpty() }

    /** Mein „Folge mir“-Link (Stufe 64) wie FeedViewModel.followLink: die Kontaktkarte mit `f=1`. */
    fun followLink(myKey: String, name: String, nodes: List<String>): String = ContactCard(myKey, name, nodes, follow = true).toUri()

    /** Einstellungen des Feeds für den Computer (Stufe 64, [PREFS]). */
    fun prefsJson(p: FeedPrefs, policy: Int): JsonObject = obj(
        "prefs" to obj(
            "keepDays" to p.keepDays,
            "autoplayVideos" to p.autoplayVideos,
            "notifyFollowers" to p.notifyFollowers,
            "notifyComments" to p.notifyComments,
            "notifyReactions" to p.notifyReactions,
            "notifyMentions" to p.notifyMentions,
        ),
        "keepChoices" to JsonArray(FeedPrefs.KEEP_CHOICES.map(::JsonPrimitive)),
        "policy" to policyName(policy),
    )

    /**
     * Änderung aus [SET_PREFS] auf [old]: nur die genannten Felder; null = `keepDays` ist keine der Wahlmöglichkeiten bzw. ein
     * Schalter ist kein Wahrheitswert (BAD_REQUEST). Was der Computer nicht kennt (etwa „Fotos in hoher Qualität“), bleibt.
     */
    fun prefsChange(request: JsonObject, old: FeedPrefs): FeedPrefs? {
        fun given(field: String) = request[field].let { it != null && it !is JsonNull }
        fun flag(field: String, now: Boolean): Boolean? = if (!given(field)) now else (request[field] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
        val keep = if (!given("keepDays")) old.keepDays else request.int("keepDays")?.takeIf { it in FeedPrefs.KEEP_CHOICES } ?: return null
        return old.copy(
            keepDays = keep,
            autoplayVideos = flag("autoplayVideos", old.autoplayVideos) ?: return null,
            notifyFollowers = flag("notifyFollowers", old.notifyFollowers) ?: return null,
            notifyComments = flag("notifyComments", old.notifyComments) ?: return null,
            notifyReactions = flag("notifyReactions", old.notifyReactions) ?: return null,
            notifyMentions = flag("notifyMentions", old.notifyMentions) ?: return null,
        )
    }

    /** Bekommt der Computer das Ereignis [NOTICE]? Ältere kennen es nicht. */
    fun noticeWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= EXTRAS_API

    /**
     * Hinweis, wie ihn FeedRepository meldet (Notifier.notifyFeed): Art, wer, Name laut Beitrag, Beitrag und Text bzw. Emoji;
     * [others] = so viele weitere haben auf denselben Beitrag reagiert („Anna und 2 weitere haben reagiert“).
     */
    data class Notice(val kind: Int, val actor: String, val name: String?, val postAuthor: String?, val postId: String?, val text: String?, val others: Int = 0)

    /** Arten der Hinweise beim Namen (Notifier.FEED_FOLLOW … FEED_REQUEST; „request“ = möchte mir folgen, wartet auf Bestätigung). */
    val NOTICE_KINDS = mapOf(0 to "follow", 1 to "comment", 2 to "answer", 3 to "reaction", 4 to "mention", 5 to "request")

    /** So viel Text eines Kommentars geht im Hinweis mit (wie die Benachrichtigung der App). */
    const val NOTICE_TEXT = 200

    /** Ereignis [NOTICE]; null = unbekannte Art bzw. ungültiges Konto. [face] = Name und Bild von [Notice.actor]. */
    fun noticeJson(n: Notice, face: Face, register: (String) -> String): JsonObject? {
        val kind = NOTICE_KINDS[n.kind] ?: return null
        if (!Feeds.validKey(n.actor)) return null
        val post = n.postId?.takeIf(Feeds::validId)
        val author = n.postAuthor?.takeIf(Feeds::validKey)
        return obj(
            "t" to "event",
            "e" to NOTICE,
            "kind" to kind,
            "key" to n.actor,
            "name" to face.name,
            "avatarId" to face.avatarPath?.let(register),
            "author" to author.takeIf { post != null },
            "post" to post.takeIf { author != null },
            "text" to n.text?.take(NOTICE_TEXT)?.takeIf { kind != "follow" && kind != "request" && it.isNotBlank() },
            "others" to n.others.coerceAtLeast(0),
        )
    }

    /** Ist die hochgeladene Datei ein GIF? Nach `mime` bzw. am Kopf der Datei („GIF8“). */
    fun isGif(mime: String?, head: ByteArray): Boolean =
        mime?.substringBefore(';')?.trim()?.equals("image/gif", ignoreCase = true) == true ||
            (head.size >= 4 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() && head[3] == '8'.code.toByte())

    /** Darf ich [p] bearbeiten? Eigene Beiträge und Kommentare, kein geteiltes Abbild (FeedRepository.edit). */
    fun canEdit(p: FeedPostEntity, myKey: String): Boolean = p.authorKey == myKey && !p.isBoost

    /** Erwähnungen eines Beitrags für den Computer: nur brauchbare Bereiche im Text (wie FeedParts.feedText). */
    fun mentionsJson(p: FeedPostEntity): JsonArray = JsonArray(
        Mentions.clean(Mentions.decode(p.mentions), p.text, Feeds.MAX_MENTIONS).map { obj("id" to it.id, "start" to it.start, "length" to it.length) },
    )

    /**
     * „Wer darf mir folgen“ beim Namen, wie der Computer es nennt → FeedRepository.FOLLOW_EVERYONE, FOLLOW_CONTACTS bzw.
     * FOLLOW_APPROVE („approve“ = jede Anfrage bestätigen; Computer bieten es ab Stufe 63 an, annehmen und ablehnen lässt sich
     * eine Anfrage dort ab Stufe 64, [ANSWER_REQUEST]).
     */
    val POLICIES = mapOf("everyone" to 0, "contacts" to 1, "approve" to 2)

    /** Name der gespeicherten Einstellung; Unbekanntes gilt als „alle“. */
    fun policyName(policy: Int): String = POLICIES.entries.firstOrNull { it.value == policy }?.key ?: "everyone"

    /** Einstellung aus [POLICY]; null = fehlt bzw. unbekannt (BAD_REQUEST). */
    fun policy(request: JsonObject): Int? = request.str("policy")?.let { POLICIES[it] }

    const val PAGE = 30
    const val MAX_PAGE = 100

    /** So viele Hashtags stehen als Filter-Chips über der Zeitleiste (wie ui.feed.FeedTab). */
    const val TOP_TAGS = 12

    /** Bekommt der Computer das Ereignis [EVENT]? Ältere kennen es nicht. */
    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    fun action(request: JsonObject): String? = request.str("action")?.takeIf { it in ACTIONS }

    fun limit(request: JsonObject): Int = (request.int("limit") ?: PAGE).coerceIn(1, MAX_PAGE)

    /** Stelle, hinter der die nächste Seite beginnt: Zeit und ID des letzten Beitrags der vorigen. */
    data class Cursor(val at: Long, val id: String)

    fun cursor(request: JsonObject): Cursor? {
        val at = request.long("beforeAt") ?: return null
        return Cursor(at, request.str("beforeId").orEmpty())
    }

    /** Hashtag-Filter der Anfrage: klein, ohne „#“; null = keiner. */
    fun tag(request: JsonObject): String? = request.str("tag")?.trim()?.removePrefix("#")?.lowercase()?.takeIf { it.isNotEmpty() }

    /**
     * Eine Seite aus [posts] (sortiert wie FeedDao.observeTimeline: neueste zuerst, bei gleicher Zeit nach ID): was hinter
     * [cursor] kommt, höchstens [limit] – und ob danach noch etwas folgt.
     */
    fun page(posts: List<FeedPostEntity>, cursor: Cursor?, limit: Int): Pair<List<FeedPostEntity>, Boolean> {
        val rest = if (cursor == null) posts else posts.filter { it.at < cursor.at || (it.at == cursor.at && it.id > cursor.id) }
        return rest.take(limit) to (rest.size > limit)
    }

    /** Beiträge mit dem Hashtag [tag]; null = alle (wie ui.feed.FeedLists.withTag). */
    fun withTag(posts: List<FeedPostEntity>, tag: String?): List<FeedPostEntity> = if (tag == null) posts else posts.filter { tag in Feeds.tags(it.text) }

    /** Verweis auf einen Beitrag aus den Feldern [authorField] und [idField]; null = fehlt bzw. ungültig. */
    fun ref(request: JsonObject, authorField: String = "author", idField: String = "post"): FeedRef? {
        val author = request.str(authorField)?.takeIf(Feeds::validKey) ?: return null
        val id = request.str(idField)?.takeIf(Feeds::validId) ?: return null
        return FeedRef(author, id)
    }

    /** Eingebetteter Verweis `{author, id}` (reply, quote); null = fehlt, [INVALID] = da, aber ungültig. */
    fun nestedRef(request: JsonObject, field: String): FeedRef? = when (val o = request[field]) {
        null, JsonNull -> null
        is JsonObject -> ref(o, "author", "id") ?: INVALID
        else -> INVALID
    }

    /** Platzhalter für einen Verweis, der angegeben, aber unbrauchbar ist (BAD_REQUEST). */
    val INVALID = FeedRef("", "")

    /** Konto aus `key`; null = fehlt bzw. kein MeshUp-Konto. */
    fun key(request: JsonObject): String? = request.str("key")?.takeIf(Feeds::validKey)

    /** Hochgeladene Datei eines neuen Beitrags. */
    data class Upload(val id: String, val size: Long?, val mime: String?)

    /** `uploads` aus [SEND]; null = keine Liste bzw. ein Eintrag ohne `upload` (BAD_REQUEST). Höchstens [Feeds.MAX_IMAGES]. */
    fun uploads(request: JsonObject): List<Upload>? {
        val list = when (val raw = request["uploads"]) {
            null, JsonNull -> return emptyList()
            is JsonArray -> raw
            else -> return null
        }
        val out = list.map { e ->
            val o = e as? JsonObject ?: return null
            Upload(o.str("upload") ?: return null, o.long("size"), o.str("mime"))
        }
        return out.takeIf { it.size <= Feeds.MAX_IMAGES }
    }

    /**
     * Reaktion aus [REACT]: `emoji` fehlt bzw. null = zurücknehmen (Ergebnis null), sonst das geprüfte Emoji ([Feeds.reaction],
     * Unsinn wird zum Herz wie in der App).
     */
    fun reaction(request: JsonObject): String? =
        (request["emoji"] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }?.let(Feeds::reaction)

    /** Name und Bild zu einem Konto – wie ui.feed.FeedLists.person. */
    class Face(val name: String, val avatarPath: String?, val contact: Boolean = false)

    /** Darf ich [p] löschen? Eigene Beiträge und Kommentare – und fremde Kommentare unter einem eigenen Beitrag (entfernen). */
    fun canDelete(p: FeedPostEntity, myKey: String): Boolean = p.authorKey == myKey || (p.isReply && p.replyAuthor == myKey)

    /**
     * Ein Beitrag für den Computer. [face] liefert Name und Bild zu einem Konto (mit dem Namen laut Beitrag als Ausweg),
     * [register] meldet ein Bild für [MEDIA] an und liefert seine Kennung.
     */
    fun postJson(
        p: FeedPostEntity,
        myKey: String,
        face: (key: String, hint: String?) -> Face,
        register: (String) -> String,
        /** Größe der Datei, wenn [FeedPostEntity.fileId] ein GIF ist (MIME image/gif) – sonst null: ein Video. */
        gifSize: Long? = null,
        /** Stufe 64: Das Video liegt am Handy ganz vor (FileEntity.complete bzw. own) – und wie groß es ist (0 = unbekannt). */
        videoReady: Boolean = false,
        videoSize: Long = 0,
    ): JsonObject {
        val who = face(p.authorKey, p.authorName)
        val gif = p.fileId != null && gifSize != null
        val video = p.fileId != null && !gif
        // Ein GIF zeigt älteren Computern sein erstes Bild als Foto.
        val images = if (video || p.mediaPath == null) emptyList() else listOf(Feeds.Media(p.mediaPath, p.width, p.height)) + if (gif) emptyList() else Feeds.decodeMedia(p.moreMedia)
        return obj(
            "author" to p.authorKey,
            "id" to p.id,
            "name" to who.name,
            "avatarId" to who.avatarPath?.let(register),
            "mine" to (p.authorKey == myKey),
            "at" to p.at,
            "text" to p.text,
            "images" to JsonArray(images.take(Feeds.MAX_IMAGES).map { obj("id" to register(it.path), "w" to it.width, "h" to it.height) }),
            "video" to if (video) obj("ms" to p.durationMs, "w" to p.width, "h" to p.height, "thumbId" to p.mediaPath?.let(register), "ready" to videoReady, "size" to videoSize.coerceAtLeast(0)) else null,
            "link" to p.linkUrl?.let { obj("url" to it, "title" to p.linkTitle, "description" to p.linkDescription, "imageId" to p.linkImagePath?.let(register)) },
            "reply" to p.replyId?.let { obj("author" to p.replyAuthor, "id" to it) },
            "quote" to p.quoteId?.let { id -> p.quoteAuthor?.let { obj("author" to it, "id" to id, "name" to face(it, null).name) } },
            "boost" to p.boostId?.let { id ->
                p.boostAuthor?.let { key ->
                    val original = face(key, p.boostName)
                    obj("author" to key, "id" to id, "name" to original.name, "avatarId" to original.avatarPath?.let(register), "contact" to original.contact, "at" to p.boostAt)
                }
            },
            "likes" to p.likes,
            "replies" to p.replies,
            "reactions" to JsonArray(Feeds.decodeReactions(p.reactions).map { (emoji, count) -> obj("emoji" to emoji, "count" to count) }),
            "myReaction" to p.myReaction,
            // Wie die App: teilen lässt sich, was nicht von mir stammt und kein Kommentar ist.
            "canBoost" to (p.targetAuthor != myKey && !p.isReply),
            "canDelete" to canDelete(p, myKey),
            "contact" to who.contact,
            // Stufe 63.
            "gif" to if (gif) obj("w" to p.width, "h" to p.height, "thumbId" to p.mediaPath?.let(register), "size" to gifSize) else null,
            "mentions" to mentionsJson(p),
            "editedAt" to p.editedAt,
            "canEdit" to canEdit(p, myKey),
            // Stufe 64: eigener Text des Teilenden an einem geteilten Beitrag – steht über dem Original.
            "comment" to p.comment?.takeIf { p.isBoost && it.isNotBlank() },
        )
    }

    fun personJson(key: String, myKey: String, face: Face, state: FeedPersonEntity?, contact: Boolean, register: (String) -> String): JsonObject = obj(
        "key" to key,
        "name" to face.name,
        "avatarId" to face.avatarPath?.let(register),
        "mine" to (key == myKey),
        "contact" to contact,
        "following" to (state?.following ?: FeedFollowState.NONE),
        "follower" to (state?.follower == true),
        "muted" to (state?.muted == true),
        // Stufe 64: offene Folge-Anfrage von diesem Konto (Uhr der Anfrage; 0 = keine).
        "requestAt" to (state?.requestAt?.takeIf { !state.follower } ?: 0L),
    )

    fun likerJson(like: FeedLikeEntity, face: Face, register: (String) -> String): JsonObject =
        obj("key" to like.likerKey, "name" to face.name, "avatarId" to face.avatarPath?.let(register), "emoji" to like.emoji, "at" to like.at)

    /** Datei-Verweis `feed: "<author>/<id>"` an „fileInfo“, „fileChunk“ und „download“ (Video eines Beitrags). */
    fun fileRef(value: String?): FeedRef? {
        val parts = value?.split('/') ?: return null
        if (parts.size != 2 || !Feeds.validKey(parts[0]) || !Feeds.validId(parts[1])) return null
        return FeedRef(parts[0], parts[1])
    }

    /** Ereignis [EVENT]: [new] = neue fremde Beiträge seit dem letzten Blick in den Feed. */
    fun event(new: Int): JsonObject = obj("t" to "event", "e" to EVENT, "new" to new)
}
