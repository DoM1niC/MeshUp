package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.FeedPoll
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FileOffer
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

    /**
     * „Fotos in hoher Qualität“ (FeedPrefs.hqPhotos): Im Umschlag reist je Foto nur eine Vorschau bis zu dieser Größe, das Foto
     * selbst als P2P-Datei. Vier Vorschauen bleiben weit unter [IMAGE_BUDGET] – so passen auch nachgelieferte Beiträge bequem.
     */
    const val PREVIEW_LIMIT = 64 * 1024

    /** Größte Foto-Datei, die ein Beitrag anbieten darf (Angabe des Absenders) – Spielraum über „Hoch“ hinaus. */
    const val MAX_PHOTO_FILE_BYTES = 16L * 1024 * 1024

    /** Datei-IDs (Hex) der Fotos eines Beitrags in hoher Qualität für die Datenbank (FeedPostEntity.photoFiles): je Zeile eine, in der Reihenfolge der Fotos. */
    fun encodeFiles(ids: List<String>): String? = ids.joinToString("\n").ifEmpty { null }

    fun decodeFiles(stored: String?): List<String> = stored.orEmpty().lines().filter { FILE_ID.matches(it) }

    /**
     * Taugen die Datei-Angebote [offers] als volle Fassungen von [images] Fotos? Genau eins je Foto, jedes ein Bild in
     * vernünftiger Größe – sonst bleiben die Fotos im Umschlag alles (lieber die Vorschau als eine falsch zugeordnete Datei).
     */
    fun photoOffersFit(offers: List<FileOffer>, images: Int): Boolean =
        offers.isNotEmpty() && offers.size == images && images <= MAX_IMAGES &&
            offers.all { it.mime.startsWith("image/") && it.size in 1..MAX_PHOTO_FILE_BYTES } && offers.map { it.fileId.toList() }.distinct().size == offers.size

    // ---------------------------------------------------------------- Umfragen

    const val MIN_POLL_OPTIONS = 2
    const val MAX_POLL_OPTIONS = 6
    const val MAX_POLL_OPTION = 80

    /** Laufzeiten zur Auswahl in Tagen; 0 = ohne Ende. */
    val POLL_DAYS = listOf(1, 3, 7, 0)

    /** Keine Stimme im Netz ([Payload.FeedVote.option] beim Zurücknehmen). */
    const val NO_VOTE = -1

    /**
     * Keine Stimme, wie sie gespeichert wird (FeedPostEntity.myVote, FeedVoteEntity.choice): Eine Stimme ist dort eine Maske
     * mit einem Bit je gewählter Antwort ([maskOf], [chosen]) – so passt die Mehrfachauswahl in dieselbe Spalte. Alles ≤ 0
     * heißt „keine“.
     */
    const val NO_VOTES = 0

    /** Maske aus den gewählten Antworten (Nummern ab 0); was nicht zu [MAX_POLL_OPTIONS] passt, fällt weg. */
    fun maskOf(options: Collection<Int>): Int = options.filter { it in 0 until MAX_POLL_OPTIONS }.fold(0) { mask, i -> mask or (1 shl i) }

    /** Die gewählten Antworten einer gespeicherten Stimme, aufsteigend; leer = keine. */
    fun chosen(mask: Int): List<Int> = if (mask <= 0) emptyList() else (0 until MAX_POLL_OPTIONS).filter { mask and (1 shl it) != 0 }

    /**
     * Die Stimme nach einem Tipp auf Antwort [index]: bei Einfachauswahl diese Antwort bzw. – war sie schon gewählt – keine;
     * bei Mehrfachauswahl ([multi]) kommt sie dazu bzw. fällt weg.
     */
    fun toggle(mask: Int, index: Int, multi: Boolean): Int {
        val bit = 1 shl index
        val now = mask.coerceAtLeast(0)
        return if (multi) now xor bit else if (now == bit) NO_VOTES else bit
    }

    /**
     * Stimme aus dem Netz ([Payload.FeedVote]) als Maske – null, wenn sie nicht zur Umfrage mit [count] Antworten passt: bei
     * Einfachauswahl genau eine Antwort bzw. [NO_VOTE], bei Mehrfachauswahl ([multi]) die Liste [options] (leer: [option] allein).
     */
    fun voteMask(option: Int, options: List<Int>, multi: Boolean, count: Int): Int? {
        if (count <= 0) return null
        val picked = if (multi && options.isNotEmpty()) options else listOfNotNull(option.takeIf { it != NO_VOTE })
        if (picked.any { it !in 0 until count } || picked.distinct().size != picked.size) return null
        if (!multi && (options.size > 1 || options.size == 1 && options[0] != option)) return null
        return maskOf(picked)
    }

    /**
     * Umfrage aus dem Editor: Antworten getrimmt (Zeilenumbrüche werden Leerzeichen), leere fallen weg, höchstens
     * [MAX_POLL_OPTION] Zeichen. null, wenn danach nicht [MIN_POLL_OPTIONS] bis [MAX_POLL_OPTIONS] bleiben. [days] = Laufzeit
     * ab [now] (0 = ohne Ende), [multi] = Mehrfachauswahl.
     */
    fun newPoll(options: List<String>, days: Int, now: Long, multi: Boolean = false): FeedPoll? {
        val clean = options.map { it.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_POLL_OPTION).trim() }.filter { it.isNotEmpty() }
        if (clean.size !in MIN_POLL_OPTIONS..MAX_POLL_OPTIONS) return null
        return FeedPoll(clean, if (days > 0) now + days.coerceAtMost(MAX_POLL_DAYS) * DAY_MS else 0, multi)
    }

    /**
     * Empfangene Umfrage: nur unverändert brauchbar oder gar nicht (null) – die Signatur gilt für genau diese Antworten, eine
     * zurechtgestutzte Fassung ließe sich nicht mehr teilen. Nur [FeedPoll.closedAt] (nicht signiert) wird zurechtgerückt.
     */
    fun validPoll(raw: FeedPoll?): FeedPoll? = raw?.takeIf { p ->
        p.options.size in MIN_POLL_OPTIONS..MAX_POLL_OPTIONS && p.endsAt >= 0 &&
            p.options.all { it.isNotBlank() && it.length <= MAX_POLL_OPTION && it == it.trim() && '\n' !in it && '\r' !in it }
    }?.let { if (it.closedAt < 0) it.copy(closedAt = 0) else it }

    /** Antworten für die Datenbank (FeedPostEntity.pollOptions): je Zeile eine. */
    fun encodeOptions(options: List<String>): String? = options.joinToString("\n").ifEmpty { null }

    fun decodeOptions(stored: String?): List<String> = stored?.split('\n').orEmpty().filter { it.isNotEmpty() }

    /** Die Umfrage eines gespeicherten Beitrags, wie sie signiert wurde (dazu das vorzeitige Ende [closedAt]); null = keine. */
    fun pollOf(options: String?, endsAt: Long, multi: Boolean = false, closedAt: Long = 0): FeedPoll? =
        decodeOptions(options).takeIf { it.isNotEmpty() }?.let { FeedPoll(it, endsAt, multi, closedAt) }

    fun pollOf(post: FeedPostEntity): FeedPoll? = pollOf(post.pollOptions, post.pollEndsAt, post.pollMulti, post.pollClosedAt)

    /**
     * Darf der Beitrag beim Bearbeiten seinen Text verlieren? Nur, wenn danach etwas zu zeigen bleibt (Foto oder Video) – und
     * nie mit Umfrage: Ihre Frage ist der Text.
     */
    fun canLoseText(post: FeedPostEntity): Boolean = (post.mediaPath != null || post.fileId != null) && post.pollOptions == null

    /** Ist die Umfrage zu Ende? Abgelaufen ([endsAt], 0 = ohne Ende) oder vom Verfasser vorzeitig beendet ([closedAt] > 0). */
    fun pollEnded(endsAt: Long, now: Long, closedAt: Long = 0): Boolean = closedAt > 0 || endsAt in 1..now

    fun pollEnded(post: FeedPostEntity, now: Long): Boolean = pollEnded(post.pollEndsAt, now, post.pollClosedAt)

    /**
     * Nimmt der Verfasser eine Stimme an? Nur solange die Umfrage mit [options] Antworten läuft – danach auch kein Zurücknehmen
     * mehr, der Endstand bleibt. (Ob die Stimme zur Umfrage passt, prüft [voteMask].)
     */
    fun acceptVote(options: Int, endsAt: Long, now: Long, closedAt: Long = 0): Boolean = options > 0 && !pollEnded(endsAt, now, closedAt)

    /** Stimmen je Antwort aus den einzelnen Stimmen [votes] (Masken, [chosen]); was nicht zu [options] Antworten passt, zählt nicht. */
    fun tally(options: Int, votes: List<Int>): List<Int> =
        IntArray(options.coerceAtLeast(0)).also { counts -> votes.forEach { vote -> chosen(vote).forEach { if (it in counts.indices) counts[it]++ } } }.toList()

    /** Stand je Antwort für die Datenbank (FeedPostEntity.pollCounts): „3,0,1“; null = noch keiner. */
    fun encodeCounts(counts: List<Int>): String? = counts.takeIf { it.isNotEmpty() }?.joinToString(",") { it.coerceAtLeast(0).toString() }

    /** Stand je Antwort, auf [options] Antworten gebracht (fehlende = 0). */
    fun decodeCounts(stored: String?, options: Int): List<Int> {
        val known = stored.orEmpty().split(',').map { it.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0 }
        return List(options.coerceAtLeast(0)) { known.getOrElse(it) { 0 } }
    }

    /** Stand [counts], nachdem meine Stimme von [old] auf [new] gewechselt hat (Masken) – bis der Verfasser neu zählt. */
    fun switchVote(counts: List<Int>, old: Int, new: Int): List<Int> {
        val before = chosen(old)
        val after = chosen(new)
        return counts.mapIndexed { i, c -> (c - (if (i in before) 1 else 0) + (if (i in after) 1 else 0)).coerceAtLeast(0) }
    }

    /** Wie viele abgestimmt haben, nachdem meine Stimme von [old] auf [new] gewechselt hat. */
    fun switchVoters(voters: Int, old: Int, new: Int): Int = (voters - (if (old > 0) 1 else 0) + (if (new > 0) 1 else 0)).coerceAtLeast(0)

    /**
     * Wie viele Konten abgestimmt haben: bei Einfachauswahl die Summe der Stimmen; bei Mehrfachauswahl die genannte Zahl
     * [voters] – mindestens so viele, wie die meistgewählte Antwort Stimmen hat (ältere Stände nennen keine).
     */
    fun voters(counts: List<Int>, voters: Int, multi: Boolean): Int = if (multi) maxOf(voters, counts.maxOrNull() ?: 0) else counts.sum()

    /** Anteil der Antwort [index] (0..1): an allen Stimmen bzw. bei Mehrfachauswahl an allen, die abgestimmt haben ([total]). */
    fun share(counts: List<Int>, index: Int, total: Int = counts.sum()): Float =
        if (total <= 0) 0f else (counts.getOrElse(index) { 0 }.toFloat() / total).coerceIn(0f, 1f)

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

    /** Envelope-Kennung: Feed-Umschläge wecken niemanden per Push (EnvelopeDao.observePendingDevices) – außer mit [noticeTag]. */
    fun envelopeTag(postId: String) = QUIET_PREFIX + postId

    /** Vorsilbe der Feed-Umschläge, die niemanden wecken – weder die App (observePendingDevices) noch der Node (mesh.MailboxRules.wakes). */
    const val QUIET_PREFIX = "feed:"

    /**
     * Envelope-Kennung für das, was beim Empfänger einen Hinweis auslöst (Reaktion, Kommentar, Antwort, Erwähnung, Folgen): Sie
     * weckt per Push wie eine Nachricht – bewusst ohne die Vorsilbe „feed:“, die EnvelopeDao.observePendingDevices ausnimmt.
     */
    fun noticeTag(postId: String) = "feednote:$postId"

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

    /** So oft bekommt ein Konto beim (erneuten) Folgen je Stunde die letzten Beiträge nachgeliefert bzw. gibt es einen Hinweis. */
    const val WELCOMES_PER_HOUR = 3

    /** So viele Kommentare eines Kontos reicht der Verfasser je Stunde an seine Follower weiter. */
    const val RELAYS_PER_HOUR = 60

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

    private val FILE_ID = Regex("^[0-9a-f]{32}$")
    private const val DAY_MS = 24L * 3600_000
    private const val MAX_POLL_DAYS = 30
    const val SHARE_PREFIX = "https://meshup.3xd.eu/p/"
    private const val MAX_REACTION_LENGTH = 16
    private const val MAX_REACTION_KINDS = 24
    private const val MIN_TIME = 1_577_836_800_000L
}
