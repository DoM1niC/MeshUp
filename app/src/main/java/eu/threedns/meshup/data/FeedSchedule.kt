package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.FeedScheduledEntity
import eu.threedns.meshup.files.ClipRange
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * Geplante Feed-Beiträge (docs/feeds.md „Geplante Beiträge“): Regeln ohne Datenbank und Android, damit sie sich prüfen lassen.
 * Die Zeilen stehen in feed_scheduled (FeedScheduledEntity), die Kopien der Fotos bzw. des Videos bis zum Posten unter
 * filesDir/scheduled/<ID>/ ([ScheduledFiles]); gepostet wird über denselben Wecker wie geplante Nachrichten
 * ([ScheduledMessages], [ScheduledExtra]) – auch wenn die App gerade nicht läuft, und nach einem Neustart des Geräts.
 *
 * Verkleinert, umgewandelt und signiert wird erst beim Posten (FeedRepository.post, postVideo, postGif): So gelten Zeit,
 * Einstellung „Fotos in hoher Qualität“ und die Follower von dann, und das Ende einer Umfrage zählt ab dem Posten.
 */
object FeedSchedule {
    /** So oft wird das Posten von selbst begonnen (der zweite Versuch nach einem Fehler bzw. einem Ende des Prozesses mittendrin). */
    const val MAX_ATTEMPTS = 2

    /** Was außer dem Text zum geplanten Beitrag gehört (feed_scheduled.content als JSON). */
    @Serializable
    data class Content(
        /** Dateinamen der Kopien der Fotos im Ordner des geplanten Beitrags (höchstens Feeds.MAX_IMAGES). */
        val images: List<String> = emptyList(),
        /** Dateiname der Kopie des Videos bzw. GIFs ([gif]); dann keine Fotos. */
        val video: String? = null,
        val gif: Boolean = false,
        /** Ausschnitt des Videos (ms der Quelle), geschnitten wird beim Posten. */
        val clipStartMs: Long? = null,
        val clipEndMs: Long? = null,
        /** Antworten der Umfrage (leer = keine) und ihre Laufzeit in Tagen ab dem Posten (0 = ohne Ende). */
        val pollOptions: List<String> = emptyList(),
        val pollDays: Int = 0,
        /** Mehrfachauswahl (FeedPoll.multi). */
        val pollMulti: Boolean = false,
        /** Erwähnungen im Text (util.Mentions.encode); null = keine. */
        val mentions: String? = null,
    ) {
        val clip: ClipRange? get() = if (clipStartMs != null && clipEndMs != null && clipEndMs > clipStartMs) ClipRange(clipStartMs, clipEndMs) else null
        val hasMedia: Boolean get() = images.isNotEmpty() || video != null
        val hasPoll: Boolean get() = pollOptions.isNotEmpty()
        val isEmpty: Boolean get() = !hasMedia && !hasPoll && mentions == null
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Für die Datenbank; null = nur Text. */
    fun encode(content: Content): String? = if (content.isEmpty) null else json.encodeToString(Content.serializer(), content)

    /** Aus der Datenbank; Unlesbares gilt als „nur Text“. */
    fun decode(stored: String?): Content =
        if (stored.isNullOrEmpty()) Content() else runCatching { json.decodeFromString(Content.serializer(), stored) }.getOrDefault(Content())

    /**
     * Lässt sich das planen? Zeitpunkt in der Zukunft und höchstens ein Jahr hin ([Scheduling.isValid]), dazu etwas zu posten:
     * Text, Fotos oder ein Video – eine Umfrage braucht ihre Frage (den Text) und 2 bis 6 Antworten.
     */
    fun valid(text: String, images: Int, video: Boolean, pollOptions: List<String>, at: Long, now: Long): Boolean {
        if (!Scheduling.isValid(at, now)) return false
        if (images > Feeds.MAX_IMAGES || images > 0 && video) return false
        if (pollOptions.isNotEmpty() && (text.isBlank() || Feeds.newPoll(pollOptions, 0, now) == null)) return false
        return text.isNotBlank() || images > 0 || video
    }

    /**
     * Inhalt eines geplanten Beitrags nach dem Bearbeiten an Ort und Stelle (FeedRepository.updateScheduled): Umfrage und
     * Erwähnungen neu; die Kopien der Fotos bzw. des Videos samt Ausschnitt bleiben ([keepMedia]) oder fallen weg.
     */
    fun edited(old: Content, keepMedia: Boolean, pollOptions: List<String>, pollDays: Int, pollMulti: Boolean, mentions: String?): Content {
        val video = old.video.takeIf { keepMedia }
        return Content(
            images = if (keepMedia && video == null) old.images else emptyList(),
            video = video,
            gif = old.gif && video != null,
            clipStartMs = old.clipStartMs.takeIf { video != null && !old.gif },
            clipEndMs = old.clipEndMs.takeIf { video != null && !old.gif },
            pollOptions = pollOptions,
            pollDays = pollDays.coerceIn(0, 30),
            pollMulti = pollMulti && pollOptions.isNotEmpty(),
            mentions = mentions,
        )
    }

    /** Ist [post] zum Zeitpunkt [now] von selbst zu posten? Fällig und noch nicht aufgegeben ([MAX_ATTEMPTS]). */
    fun due(post: FeedScheduledEntity, now: Long): Boolean = post.sendAt <= now && post.attempts < MAX_ATTEMPTS

    /** Aufgegeben: Das Posten begann schon [MAX_ATTEMPTS]-mal und kam nicht ans Ende – bleibt mit „Jetzt posten“ in der Liste. */
    fun failed(post: FeedScheduledEntity): Boolean = post.attempts >= MAX_ATTEMPTS

    // ---------------------------------------------------------------- Frühere Ablage (Datei „feed-scheduled“, nur Text)

    /** Ein geplanter Text-Beitrag aus der früheren Datei. */
    data class Item(val id: String, val at: Long, val text: String)

    /** Frühere Ablage lesen: je Zeile ID, Zeit und Text (Base64). FeedRepository übernimmt sie einmal in die Tabelle. */
    fun decodeLegacy(stored: String?): List<Item> = stored.orEmpty().lines().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3 || !Feeds.validId(parts[0])) return@mapNotNull null
        val at = parts[1].toLongOrNull() ?: return@mapNotNull null
        val text = runCatching { String(Base64.getDecoder().decode(parts[2]), Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Item(parts[0], at, text)
    }.sortedBy { it.at }

    /** Wie die frühere Ablage schrieb – nur noch für Tests der Übernahme. */
    fun encodeLegacy(list: List<Item>): String =
        list.joinToString("\n") { "${it.id}\t${it.at}\t" + Base64.getEncoder().encodeToString(it.text.toByteArray(Charsets.UTF_8)) }
}
