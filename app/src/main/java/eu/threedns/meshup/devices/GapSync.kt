@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.mesh.protocol.FileOffer
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Mehrgeräte Phase 5b: Lückenfüller zwischen den eigenen Geräten (Design „Verlauf beim Koppeln“: „ein Lückenfüller
 * vergleicht bei jeder Verbindung je Chat und Tag, was fehlt“). Was ein Gerät verpasst hat – länger als die 14 Tage eines
 * Umschlags offline, beim Wechsel des Hauptgeräts, ein verlorener Abgleich, ein Quittungsstapel, der nur im Speicher lag –,
 * holt es so von einem anderen eigenen Gerät. Läuft direkt über die Verbindung (FrameType.GAP), nie über den
 * Umschlagspeicher; nur zwischen Geräten der eigenen Liste.
 *
 * Ablauf einer Runde (I = Gerät, das sie beginnt; R = das andere):
 * ```
 * I → R  SUMMARY  Zeitraum (gesendet laut Absender – auf allen Geräten gleich), je Chat und Tag Anzahl und Prüfsumme der
 *                 Nachrichten samt Zustand; Prüfsumme der logischen Uhren (Kontakte, Chats, Einstellungen, Profil)
 * R → I  DIFF     die abweichenden Tage mit Rs Einträgen (ID, gesendet, Zustand)
 * R → I  CLOCKS   nur wenn die Uhren abweichen: Rs Uhren, in Abschnitten nach Namen
 * I → R  ITEMS    was R fehlt (ganze Nachrichten) bzw. Is Zustand, wo er abweicht
 * I → R  WANT     was I fehlt, und wo Is Zustand abweicht → R → I  ITEMS
 * I → R  EVENTS   „für mich gelöscht“ für das, was I gelöscht hat und R noch zeigt
 * I ↔ R  EVENTS   je Abschnitt der Uhren: Abgleich-Ereignisse, wo das eigene Gerät neuer ist (Antwort: CLOCKS reply)
 * ```
 * Alles ist idempotent: Nachrichten haben feste IDs, Zustände wachsen nur (gelöscht, gelesen, abgespielt, geöffnet,
 * Häkchen) oder folgen der logischen Uhr (bearbeitet, Kontakte, Chats, Einstellungen). Nachgeliefertes benachrichtigt nie;
 * „für mich gelöscht“ bleibt gelöscht (OwnPending.DELETED), geleerte Chats bleiben leer (Uhr des Leerens).
 *
 * Grenzen ([GapRules]): Zeitraum 90 Tage (über den Mesh-Node 30 und nur Text), Tage, Einträge und Nachrichten je Runde,
 * eine Runde höchstens alle paar Stunden je Gerät – die erste nach dem Koppeln sofort.
 */
object GapProtocol {
    object Type {
        const val SUMMARY = 1
        const val DIFF = 2
        const val WANT = 3
        const val ITEMS = 4
        const val CLOCKS = 5
        const val EVENTS = 6

        /** Antwort auf SUMMARY: gerade nicht (eben erst eine Runde beantwortet). */
        const val BUSY = 7
    }

    val cbor = Cbor { ignoreUnknownKeys = true }

    fun encode(m: GapMessage): ByteArray = cbor.encodeToByteArray(GapMessage.serializer(), m)

    fun decode(bytes: ByteArray): GapMessage? =
        if (bytes.isEmpty()) null else runCatching { cbor.decodeFromByteArray(GapMessage.serializer(), bytes) }.getOrNull()

    /** Höchstens so groß wird ein Frame (die Verbindung trägt 832 KB; ein zu großer Frame trennte sie). */
    const val MAX_FRAME_BYTES = 820 * 1024

    /**
     * Kodiert [m] so, dass es in einen Frame passt: Zu viele Nachrichten in einem ITEMS – die letzten fallen weg (die nächste
     * Runde bringt sie). null = passt gar nicht (nichts senden).
     */
    fun encodeFitting(m: GapMessage, max: Int = MAX_FRAME_BYTES): ByteArray? {
        var message = m
        while (true) {
            val bytes = encode(message)
            if (bytes.size <= max) return bytes
            val items = message.items
            if (items == null || items.size <= 1) return null
            message = message.copy(items = items.subList(0, items.size / 2))
        }
    }
}

/** Eine Nachricht des Lückenfüllers; welche Felder gelten, hängt von [t] ab (siehe [GapProtocol]). */
@Serializable
data class GapMessage(
    val t: Int,
    /** Kennung der Runde (zufällig, vom Gerät, das sie beginnt). */
    val round: Long = 0,
    /** SUMMARY: Zeitraum (gesendet laut Absender, ms). */
    val from: Long = 0,
    val to: Long = 0,
    /** SUMMARY: nur Text (über den Mesh-Node) – Fotos, Sprachnachrichten und Dateien bleiben für eine direkte Verbindung. */
    val text: Boolean = false,
    /** SUMMARY, DIFF: Chats, auf die [days] und [entries] mit ihrer Stelle verweisen. */
    val chats: List<String>? = null,
    /** SUMMARY: je Chat und Tag Anzahl und Prüfsumme. DIFF: die abweichenden Tage (Anzahl hier, Prüfsumme leer). */
    val days: List<GapDay>? = null,
    /** DIFF: Einträge in den abweichenden Tagen. */
    val entries: List<GapWireEntry>? = null,
    /** SUMMARY: Prüfsumme der logischen Uhren. */
    @ByteString val state: ByteArray? = null,
    /** CLOCKS: Uhren (Name, Zeitpunkt) im Abschnitt nach [after] (ausschließlich) bis [upTo] (einschließlich; null = bis zum Ende). */
    val clocks: List<GapClock>? = null,
    val after: String? = null,
    val upTo: String? = null,
    /** CLOCKS: Antwort auf CLOCKS – nicht noch einmal antworten. */
    val reply: Boolean = false,
    /** WANT: ganze Nachrichten bzw. nur ihr Zustand. */
    val ids: List<String>? = null,
    val stateIds: List<String>? = null,
    /** ITEMS. */
    val items: List<GapItem>? = null,
    /** EVENTS: Abgleich-Ereignisse. */
    val events: List<GapEvent>? = null,
    /** DIFF: gedeckelt – eine weitere Runde lohnt sich. */
    val more: Boolean = false,
)

/** [hash] steht immer in den Bytes, auch leer – seit Kotlin 2.5 fiele ein leeres Array sonst weg (KT-75702). */
@Serializable
data class GapDay(
    val chat: Int,
    val day: Int,
    val count: Int,
    @ByteString @EncodeDefault(EncodeDefault.Mode.ALWAYS) val hash: ByteArray = ByteArray(0),
)

@Serializable
data class GapWireEntry(val chat: Int, val id: String, val sentAt: Long, val state: Long)

@Serializable
data class GapClock(val item: String, val at: Long)

/** Ein Abgleich-Ereignis: eine kodierte Payload.Own, verarbeitet wie ein Abgleich im Umschlag. */
@Serializable
data class GapEvent(@ByteString val bytes: ByteArray)

/**
 * Eine Nachricht für den Vergleich: [id] in Chat [chat] (Konto im Einzelchat bzw. Gruppen-ID), gesendet [sentAt] (Uhr des
 * Absenders, auf allen Geräten gleich), Zustand [state] ([GapRules.state]).
 */
data class GapEntry(val id: String, val chat: String, val sentAt: Long, val state: Long)

/**
 * Eine Nachricht, wie sie ein eigenes Gerät liefert – Inhalt und Zustand, wie er dort steht, mit der Zeit dort ([timestamp])
 * und gesendet laut Absender ([sentAt]). [full] = false: nur der Zustand einer Nachricht, die beide haben (gelöscht,
 * bearbeitet, gelesen, abgespielt, geöffnet, Häkchen). Fotos, Sprachnachrichten, Vorschau- und Kartenbilder stecken in
 * [media], das Linkbild in [linkImage] (beides als kompakter CBOR-Byte-String – ein neues Format, ältere Geräte sehen es
 * nie); Dateien und Videos nur als Manifest ([file], ohne Vorschaubild) – die Blöcke kommen per P2P. Sterne, Entwürfe und
 * Rundnachrichten-Listen bleiben je Gerät.
 */
@Serializable
data class GapItem(
    val id: String,
    val chat: String,
    val sender: String,
    val outgoing: Boolean,
    val kind: Int,
    val timestamp: Long,
    val sentAt: Long,
    val full: Boolean = true,
    val text: String? = null,
    @ByteString val media: ByteArray? = null,
    /** [media] ist nur die Vorschau eines Fotos (vom Koppeln) – das volle lässt sich nachladen. */
    val preview: Boolean = false,
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
    val mediaDuration: Int = 0,
    @ByteString val waveform: ByteArray? = null,
    val played: Boolean = false,
    val file: FileOffer? = null,
    val replyTo: String? = null,
    val status: Int = 0,
    val read: Boolean = true,
    val deleted: Boolean = false,
    val forwarded: Boolean = false,
    val linkUrl: String? = null,
    val linkTitle: String? = null,
    val linkDescription: String? = null,
    @ByteString val linkImage: ByteArray? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracy: Float = 0f,
    val liveUntil: Long = 0,
    val locationUpdatedAt: Long = 0,
    val expiresAt: Long = 0,
    val editedAt: Long = 0,
    val storyId: String? = null,
    val albumId: String? = null,
    val albumIndex: Int = 0,
    val viewOnce: Boolean = false,
    val viewedAt: Long = 0,
    val radio: Boolean = false,
    val requestState: Int = 0,
    val requestUntil: Long = 0,
    /** Eigener Live-Standort: welches Gerät ihn teilt (Geräteschlüssel); null = keiner bzw. keins. */
    val liveDevice: String? = null,
    val poll: GapPoll? = null,
    val reactions: List<GapReaction> = emptyList(),
    val receipts: List<GapReceipt> = emptyList(),
    /** Erwähnungen in [text] (wie Payload.Message.mentions); ältere eigene Geräte überlesen sie. */
    val mentions: List<eu.threedns.meshup.mesh.protocol.Mention> = emptyList(),
    /** Sticker (MessageEntity.sticker, JSON wie data.Stickers.encode); ältere eigene Geräte zeigen ein Foto bzw. eine Datei. */
    val sticker: String? = null,
    /** Thread (MessageEntity.threadRootId, data.Threads); ältere eigene Geräte zeigen die Nachricht über [replyTo] als Antwort. */
    val thread: String? = null,
    /** [replyTo] ist nur der Rückfall einer Thread-Nachricht (MessageEntity.replyFallback). */
    val replyFallback: Boolean = false,
)

@Serializable
data class GapPoll(val options: String, val multiple: Boolean, val endsAt: Long = 0, val closedAt: Long = 0, val votes: List<GapVote> = emptyList())

@Serializable
data class GapVote(val voter: String, val choices: String, val at: Long)

@Serializable
data class GapReaction(val reactor: String, val emoji: String, val at: Long)

/** Zustellstand einer eigenen Nachricht bei [recipient]; 0 = (noch) nicht. */
@Serializable
data class GapReceipt(val recipient: String, val sent: Long = 0, val delivered: Long = 0, val read: Long = 0, val opened: Long = 0)

/** Regeln und Grenzen des Lückenfüllers – ohne Android. */
object GapRules {
    const val DAY_MS = 24 * 3600_000L

    /** Zeitraum einer Runde über eine direkte Verbindung (gesendet laut Absender). */
    const val WINDOW_DAYS = 90

    /** Über den Mesh-Node: kürzer und nur Text. */
    const val TEXT_WINDOW_DAYS = 30

    /** Höchstens so viele Tage (Chat × Tag) in einer Zusammenfassung – die neuesten; davor bleibt der Rest für später. */
    const val MAX_DAYS = 4000

    /** Höchstens so viele Einträge in einem DIFF (die neuesten). */
    const val MAX_ENTRIES = 5000

    /** Ganze Nachrichten je Runde und Richtung: direkt bzw. über den Mesh-Node. */
    const val MAX_ITEMS = 1500
    const val MAX_TEXT_ITEMS = 300

    /** Zustände je Runde und Richtung. */
    const val MAX_STATES = 3000

    /** Uhren je CLOCKS-Frame. */
    const val MAX_CLOCKS = 3000

    /** Abgleich-Ereignisse: höchstens so viele Byte je EVENTS-Frame. */
    const val MAX_EVENT_BYTES = 400 * 1024

    /** Eine vollständige Runde mit demselben Gerät höchstens so oft – die erste nach dem Koppeln sofort. */
    const val FULL_INTERVAL_MS = 6 * 3600_000L

    /** Nur Text über den Mesh-Node: seltener. */
    const val TEXT_INTERVAL_MS = 12 * 3600_000L

    /** Weitere Runden in Folge, wenn eine gedeckelt war. */
    const val MAX_ROUNDS = 3

    /** Eine Zusammenfassung desselben Geräts höchstens so oft beantworten. */
    const val MIN_ANSWER_MS = 30_000L

    /**
     * So lange wartet eine eigene Runde auf das DIFF. Danach gilt sie als verloren (Verbindung gerissen, anderes Gerät
     * beendet): Sie hält weder eine neue eigene Runde noch die Runde des anderen Geräts mehr auf.
     */
    const val ROUND_TIMEOUT_MS = 60_000L

    /** Wartezeit nach dem Verbinden: zuerst kommen die Umschläge, die ohnehin unterwegs sind. */
    const val START_DELAY_MS = 15_000L

    private const val STATE_DELETED = 1L
    private const val STATE_READ = 2L
    private const val STATE_PLAYED = 4L
    private const val STATE_VIEWED = 8L

    /**
     * Zustand einer Nachricht als Zahl – nur was sich zwischen den eigenen Geräten angleicht: gelöscht, bearbeitet (Zeit der
     * Bearbeitung), eingehend gelesen, Sprachnachricht abgespielt, „Einmal ansehen“ geöffnet, bei eigenen das Häkchen
     * (zugestellt bzw. gelesen; „unterwegs“ und „gesendet“ zählen gleich, die Geräte erfahren es unterschiedlich früh).
     * Reaktionen zählen nicht: Ein zurückgenommenes Emoji hinterlässt keine Spur – ein Abgleich brächte es zurück.
     */
    fun state(outgoing: Boolean, kind: Int, deleted: Boolean, editedAt: Long, read: Boolean, played: Boolean, viewOnce: Boolean, viewedAt: Long, status: Int): Long {
        var flags = 0L
        if (deleted) flags = flags or STATE_DELETED
        if (!outgoing && read) flags = flags or STATE_READ
        if (!outgoing && kind == MessageKind.VOICE && played) flags = flags or STATE_PLAYED
        if (viewOnce && viewedAt > 0) flags = flags or STATE_VIEWED
        val level = if (!outgoing) 0L else when (status) {
            MessageStatus.READ -> 2L
            MessageStatus.DELIVERED -> 1L
            else -> 0L
        }
        return (editedAt.coerceAtLeast(0) shl 8) or (level shl 4) or flags
    }

    /** Zustand eines gelieferten Eintrags – wie [state]. */
    fun stateOf(item: GapItem): Long =
        state(item.outgoing, item.kind, item.deleted, item.editedAt, item.read, item.played, item.viewOnce, item.viewedAt, item.status)

    fun dayOf(sentAt: Long): Int = Math.floorDiv(sentAt, DAY_MS).toInt()

    /** Zeitraum einer Runde: ab Tagesanfang vor 90 (bzw. 30) Tagen bis einen Tag in die Zukunft (falsch gehende Uhren der Absender). */
    data class Window(val from: Long, val to: Long)

    fun window(now: Long, text: Boolean): Window =
        Window(Math.floorDiv(now - (if (text) TEXT_WINDOW_DAYS else WINDOW_DAYS) * DAY_MS, DAY_MS) * DAY_MS, now + DAY_MS)

    /** Ein Tag eines Chats. */
    data class DayKey(val chat: String, val day: Int)

    /** Zusammenfassung: Chats, je Chat und Tag Anzahl und Prüfsumme, und ab wann sie gilt ([from], gedeckelt ggf. später). */
    class Summary(val chats: List<String>, val days: List<GapDay>, val from: Long, val byKey: Map<DayKey, GapDay>)

    /**
     * [entries] im Zeitraum [window] je Chat und Tag zusammenfassen – höchstens [maxDays] Tage, die neuesten. Fallen ältere
     * weg, beginnt der Zeitraum am ältesten übrigen Tag (die beiden Geräte vergleichen dann denselben).
     */
    fun summarize(entries: List<GapEntry>, window: Window, maxDays: Int = MAX_DAYS): Summary {
        val grouped = entries.filter { it.sentAt in window.from..window.to }.groupBy { DayKey(it.chat, dayOf(it.sentAt)) }
        var keys = grouped.keys.sortedWith(compareByDescending<DayKey> { it.day }.thenBy { it.chat })
        var from = window.from
        if (keys.size > maxDays) {
            // Nur ganze Tage: Fiele der älteste übrige Tag nur teilweise hinein, fällt er ganz weg.
            val cut = keys.take(maxDays)
            val oldest = cut.last().day
            keys = (if (keys[maxDays].day == oldest) cut.filter { it.day > oldest } else cut).ifEmpty { cut }
            from = maxOf(from, keys.minOf { it.day }.toLong() * DAY_MS)
        }
        val chats = keys.map { it.chat }.distinct()
        val index = chats.withIndex().associate { (i, c) -> c to i }
        val byKey = LinkedHashMap<DayKey, GapDay>()
        for (key in keys) {
            val list = grouped.getValue(key)
            byKey[key] = GapDay(index.getValue(key.chat), key.day, list.size, hash(list))
        }
        return Summary(chats, byKey.values.toList(), from, byKey)
    }

    /** Prüfsumme der Einträge eines Tages: unabhängig von der Reihenfolge, mit Zustand. */
    fun hash(entries: List<GapEntry>): ByteArray {
        val text = entries.map { "${it.id}:${it.state}" }.sorted().joinToString("\n")
        return Crypto.sha256(text.toByteArray(Charsets.UTF_8)).copyOf(HASH_BYTES)
    }

    private const val HASH_BYTES = 8

    /** Tage aus einer empfangenen Zusammenfassung (Stellen der Chats aufgelöst); Unbrauchbares fällt weg. */
    fun daysOf(chats: List<String>?, days: List<GapDay>?): Map<DayKey, GapDay> {
        val table = chats.orEmpty()
        val out = LinkedHashMap<DayKey, GapDay>()
        for (d in days.orEmpty()) {
            val chat = table.getOrNull(d.chat) ?: continue
            out[DayKey(chat, d.day)] = d
        }
        return out
    }

    /** Wo meine Tage ([mine]) und ihre ([theirs]) abweichen: andere Anzahl oder Prüfsumme, oder nur auf einer Seite. */
    fun mismatched(mine: Map<DayKey, GapDay>, theirs: Map<DayKey, GapDay>): Set<DayKey> {
        val out = LinkedHashSet<DayKey>()
        for ((key, day) in theirs) {
            val own = mine[key]
            if (own == null || own.count != day.count || !own.hash.contentEquals(day.hash)) out += key
        }
        for (key in mine.keys) if (key !in theirs) out += key
        return out
    }

    /** Einträge in den Tagen [keys], die neuesten zuerst, höchstens [max]; true = gedeckelt. */
    fun entriesIn(entries: List<GapEntry>, keys: Set<DayKey>, max: Int = MAX_ENTRIES): Pair<List<GapEntry>, Boolean> {
        val inKeys = entries.filter { DayKey(it.chat, dayOf(it.sentAt)) in keys }.sortedByDescending { it.sentAt }
        return if (inKeys.size > max) inKeys.take(max) to true else inKeys to false
    }

    /**
     * Was nach einem DIFF zu tun ist: [deliver] = was ich habe und dem anderen fehlt, [want] = was mir fehlt, [states] = was
     * beide haben, aber mit anderem Zustand (beide liefern ihren, beide gleichen an), [deleted] = was mir fehlt, weil ich es
     * „für mich“ gelöscht habe (der andere soll es auch löschen). [more] = gedeckelt – eine weitere Runde lohnt sich.
     */
    data class Plan(val deliver: List<String>, val want: List<String>, val states: List<String>, val deleted: List<String>, val more: Boolean)

    /**
     * Plan aus meinen Einträgen [mine] und ihren [theirs] (dieselben Tage), mit dem, was hier „für mich“ gelöscht ist
     * ([deletedHere]). Neueste zuerst; höchstens [maxItems] ganze Nachrichten je Richtung und [maxStates] Zustände.
     */
    fun plan(mine: List<GapEntry>, theirs: List<GapEntry>, deletedHere: Set<String>, maxItems: Int = MAX_ITEMS, maxStates: Int = MAX_STATES): Plan {
        val my = mine.associateBy { it.id }
        val their = theirs.associateBy { it.id }
        val deliver = mine.filter { it.id !in their }.sortedByDescending { it.sentAt }.map { it.id }
        val missing = theirs.filter { it.id !in my }.sortedByDescending { it.sentAt }.map { it.id }
        val deleted = missing.filter { it in deletedHere }
        val want = missing.filter { it !in deletedHere }
        val states = mine.filter { e -> their[e.id]?.let { it.state != e.state } == true }.sortedByDescending { it.sentAt }.map { it.id }
        val more = deliver.size > maxItems || want.size > maxItems || states.size > maxStates
        return Plan(deliver.take(maxItems), want.take(maxItems), states.take(maxStates), deleted.take(maxItems), more)
    }

    /**
     * Ist eine Runde mit einem eigenen Gerät fällig? [direct] = direkt verbunden (sonst nur Text über den Mesh-Node).
     * [pairedAt] = Kopplung abgeschlossen: die erste Runde danach sofort.
     */
    fun due(now: Long, lastFull: Long, lastText: Long, pairedAt: Long, direct: Boolean): Boolean {
        if (direct) {
            if (lastFull <= 0 || (pairedAt > 0 && lastFull < pairedAt)) return true
            return now - lastFull !in 0 until FULL_INTERVAL_MS
        }
        val last = maxOf(lastFull, lastText)
        if (last <= 0 || (pairedAt > 0 && last < pairedAt)) return true
        return now - last !in 0 until TEXT_INTERVAL_MS
    }

    /** Prüfsumme der logischen Uhren – gleich, wenn beide Geräte dieselben Änderungen kennen. */
    fun clockDigest(clocks: Map<String, Long>): ByteArray {
        val text = clocks.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }
        return Crypto.sha256(text.toByteArray(Charsets.UTF_8)).copyOf(16)
    }

    /** Abschnitt der Uhren (Namen nach [after] bis einschließlich [upTo]; null = ohne Grenze). */
    fun inRange(item: String, after: String?, upTo: String?): Boolean =
        (after == null || item > after) && (upTo == null || item <= upTo)

    /** Uhren in Abschnitte zu höchstens [max] teilen – zusammen decken sie alle Namen ab. */
    fun clockChunks(clocks: Map<String, Long>, after: String? = null, upTo: String? = null, max: Int = MAX_CLOCKS): List<Triple<String?, String?, List<GapClock>>> {
        val sorted = clocks.entries.filter { inRange(it.key, after, upTo) }.sortedBy { it.key }.map { GapClock(it.key, it.value) }
        if (sorted.size <= max) return listOf(Triple(after, upTo, sorted))
        val chunks = sorted.chunked(max)
        return chunks.mapIndexed { i, chunk ->
            val lower = if (i == 0) after else chunks[i - 1].last().item
            val upper = if (i == chunks.lastIndex) upTo else chunk.last().item
            Triple(lower, upper, chunk)
        }
    }

    /** Wo ich im Abschnitt neuer bin als der andere (oder er den Wert gar nicht kennt). */
    fun newerClocks(mine: Map<String, Long>, theirs: Map<String, Long>, after: String?, upTo: String?): List<String> =
        mine.filter { (item, at) -> inRange(item, after, upTo) && (theirs[item]?.let { at > it } ?: true) }.keys.sorted()

    /** Abgleich-Ereignisse in Frames zu höchstens [maxBytes]. */
    fun eventFrames(events: List<ByteArray>, maxBytes: Int = MAX_EVENT_BYTES): List<List<ByteArray>> {
        val frames = mutableListOf<List<ByteArray>>()
        var current = mutableListOf<ByteArray>()
        var size = 0
        for (e in events) {
            if (current.isNotEmpty() && size + e.size > maxBytes) {
                frames += current
                current = mutableListOf()
                size = 0
            }
            current += e
            size += e.size
        }
        if (current.isNotEmpty()) frames += current
        return frames
    }

    /** Über den Mesh-Node nur Text: Fotos, Sprachnachrichten, Dateien und Sticker-Pakete warten auf eine direkte Verbindung. */
    fun textOnly(kind: Int): Boolean = kind != MessageKind.IMAGE && kind != MessageKind.VOICE && kind != MessageKind.FILE && kind != MessageKind.STICKER_PACK
}

/** Was der Lückenfüller vom Gerät braucht (in der App data.OwnGapStore über die Datenbank, in Tests im Speicher). */
interface GapStore {
    /** Nachrichten im Zeitraum (gesendet laut Absender) – ohne Hinweise, Anrufe, anonyme Gruppen, Listen, Abgelaufenes. */
    suspend fun entries(from: Long, to: Long): List<GapEntry>

    /** Welche von [ids] hier „für mich“ gelöscht sind. */
    suspend fun deletedHere(ids: Collection<String>): Set<String>

    /** [ids] in Gruppen, die je einen ITEMS-Frame füllen ([full], nur Text: [text]); was fehlt oder nicht geht, fällt weg. */
    suspend fun batches(ids: List<String>, full: Boolean, text: Boolean): List<List<String>>

    /** Nachrichten [ids] zum Liefern, ganz ([full]) oder nur ihr Zustand. */
    suspend fun items(ids: List<String>, full: Boolean, text: Boolean): List<GapItem>

    /** Gelieferte übernehmen – still, ohne Benachrichtigung. Liefert die IDs, die hier „für mich“ gelöscht sind (verworfen). */
    suspend fun apply(items: List<GapItem>): List<String>

    /** Logische Uhren der abgeglichenen Werte. */
    suspend fun clocks(): Map<String, Long>

    /** Abgleich-Ereignisse (kodierte Payload.Own) mit Wert und gespeicherter Uhr für die Namen [items]. */
    suspend fun events(items: Collection<String>): List<ByteArray>

    /** „Für mich gelöscht“ für [ids] als Abgleich-Ereignis. */
    suspend fun deleteForMe(ids: List<String>): ByteArray

    /** Abgleich-Ereignisse vom anderen Gerät übernehmen. */
    suspend fun applyEvents(events: List<ByteArray>)
}

/** Verbindung zu einem eigenen Gerät für den Lückenfüller. */
interface GapLink {
    /** Direkt verbunden (WLAN, Bluetooth); false = nur über einen Tunnel des Mesh-Nodes – dann nur Text. */
    val direct: Boolean

    /** Nachricht senden; [build] entsteht erst beim Senden (null = nichts senden). false = keine Verbindung. */
    fun send(build: suspend () -> GapMessage?): Boolean
}

/**
 * Lückenfüller mit einem eigenen Gerät [peer] (siehe [GapProtocol]). [start] beginnt eine Runde, [receive] verarbeitet, was
 * kommt – beides nacheinander aufrufen (der GapManager hat je Gerät eine Warteschlange). [self] = eigener Geräteschlüssel:
 * Beginnen beide gleichzeitig, gilt die Runde des Geräts mit dem kleineren Schlüssel.
 */
class GapPeer(
    val peer: String,
    private val self: String,
    private val store: GapStore,
    private val link: GapLink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newRound: () -> Long = { kotlin.random.Random.nextLong() },
) {
    private class Round(val id: Long, val from: Long, val to: Long, val text: Boolean, val startedAt: Long) {
        var answered = false
    }

    /** Eigene Runde (als I). */
    private var mine: Round? = null

    /** Zuletzt beantwortete Runde des anderen (als R): wann und ob nur mit Text. */
    private var lastAnswer = 0L
    private var answerText = false

    /**
     * Zähler fürs Log und die Tests: geliefert (ganze Nachrichten bzw. Zustände), angefordert, empfangen, hier gelöscht und
     * verworfen, Abgleich-Ereignisse, beantwortete Zusammenfassungen des anderen; [more] = gedeckelt.
     */
    data class Stats(
        val delivered: Int = 0,
        val states: Int = 0,
        val wanted: Int = 0,
        val received: Int = 0,
        val dropped: Int = 0,
        val events: Int = 0,
        val answered: Int = 0,
        val more: Boolean = false,
    )

    var stats = Stats()
        private set

    /** Wartet die eigene Runde noch auf ein DIFF? */
    val waiting: Boolean get() = mine?.let { pending(it) } == true

    /** Unbeantwortet und noch nicht verfallen ([GapRules.ROUND_TIMEOUT_MS]) – ein spätes DIFF wird trotzdem noch verarbeitet. */
    private fun pending(round: Round): Boolean = !round.answered && clock() - round.startedAt in 0 until GapRules.ROUND_TIMEOUT_MS

    /** Runde als I beginnen; [text] = nur Text (über den Mesh-Node). false = nicht gesendet. */
    suspend fun start(text: Boolean): Boolean {
        val now = clock()
        val window = GapRules.window(now, text)
        val summary = GapRules.summarize(store.entries(window.from, window.to), window)
        val round = Round(newRound(), summary.from, window.to, text, now)
        mine = round
        stats = Stats()
        val digest = GapRules.clockDigest(store.clocks())
        val message = GapMessage(GapProtocol.Type.SUMMARY, round.id, from = round.from, to = round.to, text = text, chats = summary.chats, days = summary.days, state = digest)
        return link.send { message }.also { if (!it) mine = null }
    }

    suspend fun receive(m: GapMessage) {
        when (m.t) {
            GapProtocol.Type.SUMMARY -> onSummary(m)
            GapProtocol.Type.DIFF -> onDiff(m)
            GapProtocol.Type.WANT -> {
                val text = !link.direct || (if (mine?.id == m.round) mine?.text == true else answerText)
                deliver(m.ids.orEmpty().distinct().take(GapRules.MAX_ITEMS), full = true, text = text, round = m.round)
                deliver(m.stateIds.orEmpty().distinct().take(GapRules.MAX_STATES), full = false, text = text, round = m.round)
            }
            GapProtocol.Type.ITEMS -> onItems(m)
            GapProtocol.Type.CLOCKS -> onClocks(m)
            GapProtocol.Type.EVENTS -> {
                val events = m.events.orEmpty().map { it.bytes }
                if (events.isNotEmpty()) store.applyEvents(events)
                stats = stats.copy(events = stats.events + events.size)
            }
            GapProtocol.Type.BUSY -> if (mine?.id == m.round) mine = null
        }
    }

    private suspend fun onSummary(m: GapMessage) {
        val own = mine
        // Beide haben gleichzeitig begonnen: Es gilt die Runde des kleineren Schlüssels – das andere Gerät verwirft seine.
        // Eine verfallene eigene Runde (nie beantwortet) zählt dabei nicht mehr – sonst bliebe der Abgleich für immer stehen.
        if (own != null && pending(own) && self < peer) return
        mine = null
        val now = clock()
        if (now - lastAnswer in 0 until GapRules.MIN_ANSWER_MS) {
            link.send { GapMessage(GapProtocol.Type.BUSY, m.round) }
            return
        }
        lastAnswer = now
        stats = stats.copy(answered = stats.answered + 1)
        // Den Zeitraum bestimmt I – aber nie weiter zurück als erlaubt (einen Tag Spielraum für falsch gehende Uhren).
        val text = m.text || !link.direct
        answerText = text
        val limit = GapRules.window(now, text)
        val from = m.from.coerceAtLeast(limit.from - GapRules.DAY_MS)
        val to = m.to.coerceAtMost(limit.to + GapRules.DAY_MS)
        val entries = store.entries(from, to)
        val mineDays = GapRules.summarize(entries, GapRules.Window(from, to), Int.MAX_VALUE).byKey
        val theirs = GapRules.daysOf(m.chats, m.days).filterKeys { it.day.toLong() * GapRules.DAY_MS + GapRules.DAY_MS > from }
        val keys = GapRules.mismatched(mineDays, theirs)
        val (inKeys, capped) = GapRules.entriesIn(entries, keys)
        val chats = (keys.map { it.chat } + inKeys.map { it.chat }).distinct()
        val index = chats.withIndex().associate { (i, c) -> c to i }
        val diff = GapMessage(
            GapProtocol.Type.DIFF,
            m.round,
            chats = chats,
            days = keys.map { GapDay(index.getValue(it.chat), it.day, mineDays[it]?.count ?: 0) },
            entries = inKeys.map { GapWireEntry(index.getValue(it.chat), it.id, it.sentAt, it.state) },
            more = capped,
        )
        link.send { diff }
        // Uhren weichen ab: Rs Uhren in Abschnitten – I antwortet je Abschnitt mit seinen.
        val clocks = store.clocks()
        if (m.state == null || !m.state.contentEquals(GapRules.clockDigest(clocks))) sendClocks(m.round, clocks, null, null, reply = false)
    }

    private suspend fun onDiff(m: GapMessage) {
        val own = mine?.takeIf { it.id == m.round && !it.answered } ?: return
        own.answered = true
        val table = m.chats.orEmpty()
        val keys = m.days.orEmpty().mapNotNull { d -> table.getOrNull(d.chat)?.let { GapRules.DayKey(it, d.day) } }.toSet()
        val theirs = m.entries.orEmpty().mapNotNull { e -> table.getOrNull(e.chat)?.let { GapEntry(e.id, it, e.sentAt, e.state) } }
        val mineIn = store.entries(own.from, own.to).filter { GapRules.DayKey(it.chat, GapRules.dayOf(it.sentAt)) in keys }
        val have = mineIn.mapTo(HashSet()) { it.id }
        val missing = theirs.map { it.id }.filter { it !in have }
        val text = own.text || !link.direct
        val plan = GapRules.plan(mineIn, theirs, store.deletedHere(missing), if (text) GapRules.MAX_TEXT_ITEMS else GapRules.MAX_ITEMS)
        stats = stats.copy(more = m.more || plan.more)
        deliver(plan.deliver, full = true, text = text, round = own.id)
        deliver(plan.states, full = false, text = text, round = own.id)
        if (plan.want.isNotEmpty() || plan.states.isNotEmpty()) {
            val want = GapMessage(GapProtocol.Type.WANT, own.id, ids = plan.want, stateIds = plan.states)
            link.send { want }
            stats = stats.copy(wanted = stats.wanted + plan.want.size)
        }
        if (plan.deleted.isNotEmpty()) {
            val event = GapEvent(store.deleteForMe(plan.deleted))
            link.send { GapMessage(GapProtocol.Type.EVENTS, own.id, events = listOf(event)) }
        }
    }

    /** Gedeckelt (beim DIFF oder durch die Grenzen hier): eine weitere Runde lohnt sich. */
    val more: Boolean get() = stats.more

    private suspend fun deliver(ids: List<String>, full: Boolean, text: Boolean, round: Long) {
        if (ids.isEmpty()) return
        val batches = store.batches(ids, full, text)
        for (batch in batches) {
            link.send {
                val items = store.items(batch, full, text)
                if (items.isEmpty()) null else GapMessage(GapProtocol.Type.ITEMS, round, items = items)
            }
        }
        val count = batches.sumOf { it.size }
        stats = if (full) stats.copy(delivered = stats.delivered + count) else stats.copy(states = stats.states + count)
    }

    private suspend fun onItems(m: GapMessage) {
        val items = m.items.orEmpty()
        if (items.isEmpty()) return
        val dropped = store.apply(items)
        stats = stats.copy(received = stats.received + items.size, dropped = stats.dropped + dropped.size)
        // Hier „für mich“ gelöscht: Das andere Gerät soll sie auch löschen, statt sie bei jeder Runde wieder anzubieten.
        if (dropped.isNotEmpty()) {
            val event = GapEvent(store.deleteForMe(dropped))
            link.send { GapMessage(GapProtocol.Type.EVENTS, m.round, events = listOf(event)) }
        }
    }

    private suspend fun onClocks(m: GapMessage) {
        val mine = store.clocks()
        val theirs = m.clocks.orEmpty().associate { it.item to it.at }
        val newer = GapRules.newerClocks(mine, theirs, m.after, m.upTo)
        if (newer.isNotEmpty()) {
            for (frame in GapRules.eventFrames(store.events(newer))) {
                link.send { GapMessage(GapProtocol.Type.EVENTS, m.round, events = frame.map { GapEvent(it) }) }
            }
            stats = stats.copy(events = stats.events + newer.size)
        }
        if (!m.reply) sendClocks(m.round, mine, m.after, m.upTo, reply = true)
    }

    private fun sendClocks(round: Long, clocks: Map<String, Long>, after: String?, upTo: String?, reply: Boolean) {
        for ((lower, upper, chunk) in GapRules.clockChunks(clocks, after, upTo)) {
            val message = GapMessage(GapProtocol.Type.CLOCKS, round, clocks = chunk, after = lower, upTo = upper, reply = reply)
            link.send { message }
        }
    }
}
