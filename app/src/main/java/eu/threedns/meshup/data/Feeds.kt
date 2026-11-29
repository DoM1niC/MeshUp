package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.LinkPreview

/**
 * Feed (docs/feeds.md): Beiträge an alle, die einem folgen – eigenständig neben dem Chat. Hier die Regeln ohne Datenbank und
 * Netz (geprüft in FeedsTest); Ablauf und Speicherung in [FeedRepository].
 */
object Feeds {
    const val MAX_TEXT = 2000

    /** Höchstens so viele Erwähnungen je Beitrag. */
    const val MAX_MENTIONS = 20

    /** So viele eigene Beiträge bekommt ein neuer Follower nachgeliefert. */
    const val CATCH_UP = 20

    /** Höchstens so viele IDs je Löschmeldung. */
    const val MAX_DELETE = 100

    private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
    private val KEY = Regex("^[0-9a-f]{64}$")

    fun validId(id: String): Boolean = ID.matches(id)

    fun validKey(key: String): Boolean = KEY.matches(key)

    /** Höchstens so viele Fotos je Beitrag – sie müssen zusammen in einen Umschlag passen ([IMAGE_BUDGET]). */
    const val MAX_IMAGES = 4

    /** Platz für alle Fotos eines Beitrags zusammen (ein Umschlag fasst 768 KB, dazu Text, Linkvorschau und Hüllen). */
    const val IMAGE_BUDGET = 640 * 1024

    /** Größe, die ein Foto höchstens haben darf, wenn [count] Fotos in den Beitrag sollen. */
    fun imageLimit(count: Int): Int = IMAGE_BUDGET / count.coerceIn(1, MAX_IMAGES)

    /** Höchstlänge eines Videos im Feed; ein längeres wird wie beim Status auf den Anfang gekürzt. */
    const val MAX_VIDEO_MS = 3 * 60_000L

    /** Länge empfangener Videos höchstens (Angabe des Absenders) – Spielraum für spätere Versionen. */
    const val MAX_RECEIVED_VIDEO_MS = MAX_VIDEO_MS * 2

    /** Reaktion ohne Angabe: das Herz. */
    const val DEFAULT_REACTION = "❤️"

    /** Brauchbares Emoji einer Reaktion ([raw] null bzw. Unsinn = Herz): kurz, ohne Leerraum und Trennzeichen. */
    fun reaction(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_REACTION_LENGTH && it.none { c -> c.isWhitespace() || c.isLetterOrDigit() || c == '=' } } ?: DEFAULT_REACTION

    /** Reaktionen je Emoji als Text für die Datenbank („Emoji=Zahl“ je Zeile, häufigste zuerst); null = keine. */
    fun encodeReactions(counts: List<Pair<String, Int>>): String? =
        counts.filter { it.second > 0 }.sortedByDescending { it.second }.take(MAX_REACTION_KINDS).joinToString("\n") { "${it.first}=${it.second}" }.ifEmpty { null }

    fun decodeReactions(stored: String?): List<Pair<String, Int>> = stored.orEmpty().lines().mapNotNull { line ->
        val count = line.substringAfterLast('=', "").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        line.substringBeforeLast('=').takeIf { it.isNotEmpty() }?.let { it to count }
    }

    /** Stand [stored], nachdem ich von [old] auf [new] gewechselt habe (null = keine Reaktion) – bis der Verfasser neu zählt. */
    fun switchReaction(stored: String?, old: String?, new: String?): List<Pair<String, Int>> {
        val counts = LinkedHashMap(decodeReactions(stored).toMap())
        if (old != null) counts[old] = (counts[old] ?: 0) - 1
        if (new != null) counts[new] = (counts[new] ?: 0) + 1
        return counts.filterValues { it > 0 }.toList()
    }

    /** Ein weiteres Foto eines gespeicherten Beitrags (FeedPostEntity.moreMedia). */
    data class Media(val path: String, val width: Int, val height: Int)

    fun encodeMedia(list: List<Media>): String? = list.joinToString("\n") { "${it.path}|${it.width}|${it.height}" }.ifEmpty { null }

    fun decodeMedia(stored: String?): List<Media> = stored.orEmpty().lines().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size != 3 || parts[0].isEmpty()) null else Media(parts[0], parts[1].toIntOrNull() ?: 0, parts[2].toIntOrNull() ?: 0)
    }

    /**
     * Dateien eines gespeicherten Beitrags auf diesem Gerät (Backup, Koppeln, „Speicher verwalten“): Foto bzw. Vorschaubild des
     * Videos, weitere Fotos und das Bild der Linkvorschau. Das Video bzw. GIF selbst liegt als P2P-Datei (FileEntity) woanders.
     */
    fun mediaPaths(mediaPath: String?, moreMedia: String?, linkImagePath: String?): List<String> =
        listOfNotNull(mediaPath) + decodeMedia(moreMedia).map { it.path } + listOfNotNull(linkImagePath)

    private val TAG = Regex("(?<![\\p{L}\\p{N}_#])#([\\p{L}\\p{N}_]{2,50})")

    /** Stellen der Hashtags („#Wort“, ab zwei Zeichen) in [text]: Bereich samt „#“ und das Tag klein geschrieben, ohne „#“. */
    fun tagRanges(text: String): List<Pair<IntRange, String>> = TAG.findAll(text).map { it.range to it.groupValues[1].lowercase() }.toList()

    /** Hashtags in [text], klein geschrieben, je einmal, in der Reihenfolge des Texts. */
    fun tags(text: String?): List<String> = text?.let { t -> tagRanges(t).map { it.second }.distinct() }.orEmpty()

    /** Die häufigsten Hashtags über [texts] (je Beitrag einmal gezählt), häufigste zuerst. */
    fun topTags(texts: List<String?>, limit: Int): List<String> =
        texts.flatMap { tags(it) }.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(limit).map { it.key }

    /** Hashtags eines Beitrags für die Datenbank (FeedPostEntity.tags): „ a b “ mit Leerzeichen außen, damit sich mit LIKE ‘% a %’ genau filtern lässt; null = keine. */
    fun encodeTags(tags: List<String>): String? = tags.takeIf { it.isNotEmpty() }?.joinToString(" ", prefix = " ", postfix = " ")

    /** Suchmuster für LIKE: Sonderzeichen entschärft (ESCAPE '\\'), irgendwo im Text. */
    fun likePattern(query: String): String = "%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    /** Envelope-Kennung: Feed-Umschläge wecken niemanden per Push (EnvelopeDao.observePendingDevices). */
    fun envelopeTag(postId: String) = "feed:$postId"

    fun cleanText(text: String?): String? = text?.trim()?.take(MAX_TEXT)?.ifBlank { null }

    /** Zeit eines empfangenen Beitrags: die Uhr des Verfassers, aber nie in der Zukunft und nie vor 2020. */
    fun clampTime(sentAt: Long, now: Long): Long = if (sentAt in MIN_TIME..now) sentAt else now

    /** Linkvorschau geprüft wie an Nachrichten und Status ([Stories.link]). */
    fun link(raw: LinkPreviewInfo?, text: String?): LinkPreviewInfo? = Stories.link(raw, text)

    /** Wie ein empfangener Beitrag von [sender] einzuordnen ist. */
    enum class Incoming {
        /** Beitrag, geteilter Beitrag oder Kommentar von jemandem, dem ich folge. */
        FOLLOWED,

        /** Kommentar unter einem meiner Beiträge – von wem auch immer (nicht blockiert); wird an meine Follower weitergereicht. */
        COMMENT_ON_MINE,

        /** Kommentar eines Dritten, weitergereicht vom Verfasser des kommentierten Beitrags, dem ich folge. */
        RELAYED,

        /** Nicht für mich bestimmt bzw. nicht erlaubt. */
        DROP,
    }

    /**
     * Einordnung von [p], das [sender] geschickt hat. [following]: folge ich [sender]? (Auch „angefragt“ zählt – die
     * nachgelieferten Beiträge können vor der Bestätigung ankommen.) [me] = mein Konto.
     */
    fun classify(p: Payload.FeedPost, sender: String, me: String, following: Boolean): Incoming {
        if (!validId(p.id) || sender == me) return Incoming.DROP
        val reply = p.reply
        if (reply != null && (!validKey(reply.author) || !validId(reply.id))) return Incoming.DROP
        val boost = p.boost
        if (boost != null && (reply != null || !validKey(boost.author) || !validId(boost.id))) return Incoming.DROP
        // Antwort auf einen Kommentar nur unter einem Beitrag.
        val quote = p.quote
        if (quote != null && (reply == null || !validKey(quote.author) || !validId(quote.id))) return Incoming.DROP
        val relayedFor = p.author
        if (relayedFor != null) {
            // Weiterreichen darf nur der Verfasser des kommentierten Beitrags, und nur Kommentare anderer.
            if (!validKey(relayedFor.key) || relayedFor.key == sender || relayedFor.key == me) return Incoming.DROP
            if (reply == null || reply.author != sender || boost != null) return Incoming.DROP
            return if (following) Incoming.RELAYED else Incoming.DROP
        }
        if (!hasContent(p)) return Incoming.DROP
        if (reply != null && reply.author == me) return Incoming.COMMENT_ON_MINE
        return if (following) Incoming.FOLLOWED else Incoming.DROP
    }

    /** Hat der Beitrag etwas zu zeigen? Ein geteilter braucht den Inhalt des Originals, sonst Text oder Bild. */
    fun hasContent(p: Payload.FeedPost): Boolean {
        val b = p.boost
        return if (b != null) !b.text.isNullOrBlank() || b.image != null || b.file != null else !p.text.isNullOrBlank() || p.image != null || p.file != null
    }

    /** Darf [key] der neue Stand „folgt mir (nicht)“ mit Uhr [at] ersetzen, wenn zuletzt [knownAt] galt? Die spätere Änderung gewinnt. */
    fun newer(at: Long, knownAt: Long): Boolean = at > 0 && at > knownAt

    /** Zeitpunkt der nächsten eigenen Änderung (Folgen, Herz): jetzt, aber immer nach der letzten – auch wenn die Uhr zurückspringt. */
    fun nextAt(last: Long, now: Long): Long = maxOf(now, last + 1)

    /** Verweis auf den Beitrag, dem Herzen und Kommentare zu [post] gelten (bei einem geteilten das Original). */
    fun target(post: FeedPostEntity): FeedRef = FeedRef(post.targetAuthor, post.targetId)

    // ---------------------------------------------------------------- Teilen in den Chat

    /**
     * Link, unter dem ein Beitrag in einen Chat geteilt wird: eine gewöhnliche Nachricht mit Linkvorschau (Verfasser, Text,
     * Bild) – ältere Versionen und der Computer zeigen die Karte, diese Version öffnet den Beitrag beim Antippen in der App.
     */
    fun shareUrl(author: String, id: String): String = "$SHARE_PREFIX$author/$id"

    /** Der Beitrag hinter einem geteilten Link ([shareUrl]) oder null, wenn es keiner ist. */
    fun parseShareUrl(url: String): FeedRef? {
        if (!url.startsWith(SHARE_PREFIX)) return null
        val parts = url.removePrefix(SHARE_PREFIX).substringBefore('?').substringBefore('#').split('/')
        if (parts.size != 2 || !validKey(parts[0]) || !validId(parts[1])) return null
        return FeedRef(parts[0], parts[1])
    }

    /**
     * Text der Chat-Nachricht zu einem geteilten Beitrag: nur der Link – Verfasser, Text und Bild stehen in der Karte darüber
     * ([sharePreview]), doppelt wäre die Blase unnötig lang.
     */
    fun shareText(url: String): String = url

    /** Linkvorschau zum geteilten Beitrag (die Karte im Chat): Titel = Verfasser, Beschreibung = Text, Bild klein. */
    fun sharePreview(url: String, authorName: String, text: String?, image: ByteArray?): LinkPreviewInfo = LinkPreviewInfo(
        url,
        authorName.take(LinkPreview.MAX_TITLE_LENGTH),
        text?.trim()?.take(LinkPreview.MAX_DESCRIPTION_LENGTH)?.ifEmpty { null },
        image?.takeIf { it.size <= Stories.MAX_LINK_IMAGE },
    )

    const val SHARE_PREFIX = "https://meshup.3xd.eu/p/"
    private const val MAX_REACTION_LENGTH = 16
    private const val MAX_REACTION_KINDS = 24
    private const val MIN_TIME = 1_577_836_800_000L
}
