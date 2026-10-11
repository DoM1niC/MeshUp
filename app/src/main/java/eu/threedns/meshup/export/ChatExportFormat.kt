package eu.threedns.meshup.export

import eu.threedns.meshup.R
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.share.ShareOutRules
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Zeitstempel im Export wie bei WhatsApp: „[11.10.26, 14:03:22]“ – Datum und Uhrzeit nach Gerätesprache ([datePattern] etwa
 * „dd.MM.yy“ bzw. „MM/dd/yy“, [timePattern] „HH:mm:ss“ bzw. „h:mm:ss a“), in der Zeitzone des Geräts. Ungültige Muster (etwa
 * Zeichen, die java.time nicht kennt) fallen auf die deutschen zurück.
 */
class ExportClock(datePattern: String, timePattern: String, private val locale: Locale, private val zone: ZoneId) {
    private val date = formatter(datePattern, "dd.MM.yy")
    private val time = formatter(timePattern, "HH:mm:ss")
    private val day = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT).withZone(zone)

    fun stamp(at: Long): String {
        val instant = Instant.ofEpochMilli(at)
        return "[" + date.format(instant) + ", " + time.format(instant) + "]"
    }

    /** Tag für Dateinamen im ZIP: „20261011“. */
    fun day(at: Long): String = day.format(Instant.ofEpochMilli(at))

    private fun formatter(pattern: String, fallback: String): DateTimeFormatter =
        runCatching { DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).also { it.format(Instant.EPOCH) } }
            .getOrElse { DateTimeFormatter.ofPattern(fallback, locale).withZone(zone) }
}

/** Umfrage im Export: Antworten mit ihrer Stimmenzahl, beendet oder nicht. */
data class PollText(val options: List<Pair<String, Int>>, val closed: Boolean)

/** Was zu einer Nachricht im Export steht, außer ihr selbst. */
data class ExportExtras(
    /** Name der beigelegten Datei im ZIP; null = keine beigelegt. */
    val attached: String? = null,
    /** „Medien einbeziehen“, das Medium liegt aber nicht (ganz) auf diesem Gerät. */
    val missing: Boolean = false,
    /** Datei-Nachricht: Name der Datei (aus der Dateitabelle). */
    val fileName: String? = null,
    /** Umfrage: Antworten und Stimmen. */
    val poll: PollText? = null,
    /** Kontakt bzw. Termin lesbar, aus der .vcf bzw. .ics ([Cards.contactsFallback], [Cards.eventFallback]). */
    val card: String? = null,
)

/**
 * Text des Exports, Nachricht für Nachricht – rein, mit [TextSource] (ChatExportFormatTest). Format wie bei WhatsApp:
 * „[TT.MM.JJ, HH:MM:SS] Name: Text“, weitere Zeilen einer Nachricht darunter ohne Stempel, Hinweise ohne Namen; Medien als
 * „<Medien ausgeschlossen>“ bzw. „<angehängt: IMG-20261011-MU0001.jpg>“, Umfragen, Standorte, Kontakte und Termine lesbar.
 */
object ChatExportFormat {
    /** Zeilenende im Export (wie WhatsApp unter Android). */
    const val NEWLINE = "\n"

    /** Eine Nachricht: Stempel, Absender (null = Hinweis ohne Namen) und Text; Zeilenumbrüche vereinheitlicht. */
    fun entry(stamp: String, sender: String?, body: String): String {
        val text = body.replace("\r\n", "\n").replace('\r', '\n').replace(' ', '\n').replace(' ', '\n').trimEnd('\n')
        val head = if (sender != null) "$stamp $sender: " else "$stamp "
        return head + text.replace("\n", NEWLINE) + NEWLINE
    }

    /** Text einer Nachricht (ohne Stempel und Namen). */
    fun body(m: MessageEntity, extras: ExportExtras, texts: TextSource): String {
        if (m.deleted) return texts.get(if (m.outgoing) R.string.export_you_deleted else R.string.export_deleted)
        // „Einmal ansehen“: nie das Medium, nie eine Bildunterschrift.
        if (m.viewOnce) return texts.get(R.string.export_view_once)
        val caption = m.text?.trim()?.takeIf { it.isNotEmpty() }
        val main = when (m.kind) {
            MessageKind.IMAGE, MessageKind.VOICE -> join(media(extras, null, texts), caption.takeIf { m.kind == MessageKind.IMAGE })
            MessageKind.FILE -> join(media(extras, extras.fileName, texts), caption)
            MessageKind.CONTACT, MessageKind.EVENT -> join(
                extras.attached?.let { texts.get(R.string.export_attached, it) },
                extras.card ?: Cards.preview(m.kind, m.text, texts),
            )
            MessageKind.LOCATION -> location(m, texts)
            MessageKind.POLL -> poll(m.text.orEmpty(), extras.poll, texts)
            MessageKind.LOCATION_REQUEST -> LocationRequests.preview(m.outgoing, texts)
            MessageKind.CALL -> call(m.text.orEmpty(), m.mediaDuration, texts)
            else -> m.text.orEmpty()
        }
        return if (m.editedAt > 0) main + " " + texts.get(R.string.export_edited) else main
    }

    /** So viele Zeichen der Wurzel nennt [threadMark]. */
    const val THREAD_ROOT_PREVIEW = 40

    /**
     * Thread-Antwort (data.Threads) – im Export chronologisch zwischen den anderen Nachrichten, davor erkennbar markiert:
     * „(im Thread „Wurzeltext…“)“, die Wurzel gekürzt und einzeilig; ohne Text (Foto, gelöscht, unbekannt) nur „(im Thread)“.
     */
    fun threadMark(rootText: String?, texts: TextSource): String {
        val preview = rootText?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { if (it.length > THREAD_ROOT_PREVIEW) it.take(THREAD_ROOT_PREVIEW).trimEnd() + "…" else it }
        return if (preview != null) texts.get(R.string.export_in_thread, preview) else texts.get(R.string.export_in_thread_plain)
    }

    /** Zeile eines Mediums: beigelegt, nicht auf dem Gerät oder ausgeschlossen – bei Dateien mit ihrem Namen davor. */
    private fun media(extras: ExportExtras, name: String?, texts: TextSource): String {
        extras.attached?.let { return texts.get(R.string.export_attached, it) }
        val note = texts.get(if (extras.missing) R.string.export_not_on_device else R.string.export_media_omitted)
        return name?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it $note" } ?: note
    }

    private fun location(m: MessageEntity, texts: TextSource): String {
        val lat = m.latitude
        val lon = m.longitude
        val live = m.liveUntil > 0
        if (lat == null || lon == null) return texts.get(if (live) R.string.data_live_location else R.string.data_location)
        return texts.get(if (live) R.string.export_live_location else R.string.export_location, ShareOutRules.locationLink(lat, lon))
    }

    /** Wie WhatsApp: „UMFRAGE:“, die Frage, dann je Antwort „OPTION: Pizza (2 Stimmen)“. */
    fun poll(question: String, poll: PollText?, texts: TextSource): String = buildString {
        append(texts.get(R.string.export_poll)).append('\n').append(question.trim())
        if (poll?.closed == true) append(' ').append(texts.get(R.string.export_poll_closed))
        poll?.options?.forEach { (option, votes) -> append('\n').append(texts.plural(R.plurals.export_poll_option, votes, option, votes)) }
    }

    private fun call(text: String, seconds: Int, texts: TextSource): String =
        if (seconds > 0) texts.get(R.string.export_call_duration, text, duration(seconds)) else texts.get(R.string.export_call, text)

    /** Dauer eines Anrufs: „0:42“, „12:05“, „1:02:03“. */
    fun duration(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s % 60) else String.format(Locale.ROOT, "%d:%02d", m, s % 60)
    }

    private fun join(first: String?, second: String?): String = listOfNotNull(first, second).filter { it.isNotEmpty() }.joinToString("\n")

    // ---------------------------------------------------------------- Dateinamen

    /** Name einer Datei bzw. eines Chats als Dateiname: ohne Pfadzeichen und Steuerzeichen, höchstens [max] Zeichen. */
    fun safeName(name: String, max: Int = 100): String =
        name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]"""), "_").replace(Regex("\\s+"), " ").trim().trim('.').take(max).trim()

    /**
     * Name einer beigelegten Datei wie bei WhatsApp unter Android: Fotos „IMG-20261011-MU0001.jpg“, Sprachnachrichten
     * „PTT-…“, Videonotizen „PTV-…“, Videos ohne Namen „VID-…“, andere Dateien ohne Namen „DOC-…“; Dateien mit Namen
     * behalten ihn. [number] zählt die Beilagen ab 1, [extension] ohne Punkt.
     */
    fun attachmentName(kind: Int, number: Int, day: String, extension: String, original: String? = null, videoNote: Boolean = false, video: Boolean = false): String {
        val ext = extension.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }
        val own = original?.let { safeName(it, 120) }?.takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }
        if (own != null && !videoNote && kind != MessageKind.IMAGE && kind != MessageKind.VOICE) return own
        val prefix = when {
            kind == MessageKind.IMAGE -> "IMG"
            kind == MessageKind.VOICE -> "PTT"
            videoNote -> "PTV"
            video -> "VID"
            else -> "DOC"
        }
        return String.format(Locale.ROOT, "%s-%s-MU%04d.%s", prefix, day, number, ext)
    }
}

/**
 * Eindeutige Namen im ZIP: Gleiche Namen (ohne Rücksicht auf Groß- und Kleinschreibung – Windows und macOS unterscheiden sie
 * nicht) bekommen „ (2)“, „ (3)“ … vor der Endung; der Text des Chats ist von Anfang an vergeben.
 */
class ExportNames(reserved: Collection<String> = emptyList()) {
    private val used = reserved.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

    fun unique(name: String): String {
        if (used.add(name.lowercase(Locale.ROOT))) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 2
        while (true) {
            val candidate = "$base ($n)$ext"
            if (used.add(candidate.lowercase(Locale.ROOT))) return candidate
            n++
        }
    }
}
