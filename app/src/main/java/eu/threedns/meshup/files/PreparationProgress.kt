package eu.threedns.meshup.files

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import kotlin.math.floor

/**
 * Was beim Vorbereiten gerade läuft, zusammengefasst für die Benachrichtigung von [MediaPreparation] –
 * reine Logik ohne Android (Unit-Tests): Fortschritt über mehrere Teile, ab wann die Benachrichtigung
 * erscheint, ihre Texte.
 */
object PreparationProgress {
    /**
     * Erst ab dieser Dauer erscheinen Benachrichtigung und Vordergrunddienst – kurze Clips und kleine Dateien
     * sind vorher fertig, die Benachrichtigung blitzte sonst nur auf. Statt vorherzusagen, was „groß“ ist (die
     * Dauer hängt am Encoder des Geräts, nicht an Länge oder Größe allein), zählt, wie lange es wirklich dauert.
     */
    const val SHOW_AFTER_MS = 2_000L

    /**
     * Sagt der Fortschritt nach [SHOW_AFTER_MS], dass es in weniger als dieser Zeit fertig ist, bleibt sie verborgen –
     * so steht eine Benachrichtigung, wenn überhaupt, etwa zwei Sekunden da. Gemessen auf dem Emulator (Software-
     * Encoder, Stufe „Mittel“): ein 4-s-Clip in 1080p braucht je nach Last 2,7–4,2 s, ein 40-s-Clip ~20 s, 2:30 min
     * ~70 s; mit 1,5 s stand die Benachrichtigung beim 4-s-Clip noch 1,2–1,4 s da. Ein Handy mit Hardware-Encoder ist
     * mit kurzen Clips meist vor der Schwelle fertig. Die Schätzung aus dem bisherigen Tempo fällt eher zu lang aus
     * (Vorschaubild und Start des Encoders zählen mit, ohne Fortschritt) – daher großzügig.
     */
    const val ALMOST_DONE_MS = 2_000L

    /**
     * Spätestens dann erscheint sie, auch wenn der Fortschritt anderes verspricht (etwa bei 99 % hängen bleibt). Liegt
     * innerhalb der fünf Sekunden, in denen Android den Start eines Vordergrunddienstes nach dem Verlassen der App
     * noch erlaubt.
     */
    const val SHOW_LATEST_MS = 4_000L

    /** Was gerade vorbereitet wird – bestimmt den Titel. [EXPORT]: „Chat exportieren“ (export.ChatExporter). */
    enum class Kind { VIDEO, PHOTO, FILE, STATUS, MEDIA, SHARE, EXPORT }

    /**
     * Ein Vorgang: ein einzelnes Video bzw. eine Datei ([total] = 1) oder mehrere Teile – Album, Teilen an
     * mehrere Chats, mehrere Dateien vom Computer.
     */
    data class Part(
        val kind: Kind,
        /** Ziel-Chat; null bei mehreren Chats oder ohne Chat (Status). */
        val conversationId: String?,
        /** Beim Teilen: an so viele Chats. */
        val chats: Int,
        /** Laufender Teil, ab 0. */
        val index: Int,
        val total: Int,
        /** Fortschritt im laufenden Teil, 0..1. */
        val progress: Float,
        /** Beginn ([android.os.SystemClock.elapsedRealtime]). */
        val startedAt: Long,
    )

    data class Summary(
        val kind: Kind,
        val conversationId: String?,
        val chats: Int,
        /** Laufender Teil über alle Vorgänge, ab 1. */
        val position: Int,
        val total: Int,
        /** Gesamtfortschritt 0..1 – steigt über alle Teile, springt nicht bei jedem Teil zurück. */
        val fraction: Float,
        /** Beginn des ältesten laufenden Vorgangs. */
        val startedAt: Long,
    ) {
        val percent: Int get() = floor(fraction * 100).toInt().coerceIn(0, 100)
    }

    /**
     * Alle laufenden Vorgänge als eine Benachrichtigung; null, wenn nichts läuft. [done] = Teile, die in dieser
     * Runde schon fertig sind, während andere noch laufen (zählen bei „2 von 5“ mit). Titel und Chat kommen vom
     * ältesten Vorgang, der Chat nur, wenn alle in denselben gehen.
     */
    fun summarize(parts: List<Part>, done: Int = 0): Summary? {
        if (parts.isEmpty()) return null
        val first = parts.minBy { it.startedAt }
        var total = done.coerceAtLeast(0)
        var finished = total
        var running = 0.0
        for (p in parts) {
            val n = p.total.coerceAtLeast(1)
            total += n
            finished += p.index.coerceIn(0, n - 1)
            running += p.progress.coerceIn(0f, 1f)
        }
        val conversation = parts.map { it.conversationId }.distinct().singleOrNull()
        return Summary(
            kind = first.kind,
            conversationId = conversation,
            chats = first.chats.coerceAtLeast(1),
            position = (finished + 1).coerceAtMost(total),
            total = total,
            fraction = ((finished + running) / total).toFloat().coerceIn(0f, 1f),
            startedAt = first.startedAt,
        )
    }

    /**
     * So lange (ms) bleibt die Benachrichtigung noch verborgen; ≤ 0 = jetzt zeigen. Erst nach [SHOW_AFTER_MS]; bis
     * [SHOW_LATEST_MS] nicht, wenn es nach dem bisherigen Tempo in weniger als [ALMOST_DONE_MS] fertig ist (dann
     * bald noch einmal nachsehen) – auch nicht bei 100 %, wenn nur noch die Nachricht hinausgeht. Ohne Fortschritt
     * lässt sich nichts schätzen – dann zeigen.
     */
    fun hiddenFor(summary: Summary, now: Long): Long {
        val elapsed = now - summary.startedAt
        if (elapsed < SHOW_AFTER_MS) return SHOW_AFTER_MS - elapsed
        if (elapsed >= SHOW_LATEST_MS) return 0
        val f = summary.fraction
        if (f <= 0f) return 0
        val remaining = if (f >= 1f) 0L else (elapsed * (1 - f) / f).toLong()
        return if (remaining < ALMOST_DONE_MS) minOf(RECHECK_MS, SHOW_LATEST_MS - elapsed) else 0
    }

    /** Fast fertig und doch noch nicht: so bald wieder nachsehen. */
    private const val RECHECK_MS = 250L

    /** „Video wird vorbereitet … 45 %“. */
    fun title(s: Summary, texts: TextSource): String = texts.get(R.string.mediaprep_title_percent, kindLabel(s, texts), s.percent)

    /**
     * Für die Karte über dem Eingabefeld (die Prozent stehen dort daneben): „2 von 5 · Video wird vorbereitet …“ –
     * wenn der Chat nicht selbst weiß, was läuft (wieder geöffnet, „Erneut senden“, vom Computer).
     */
    fun label(s: Summary, texts: TextSource): String {
        val kind = kindLabel(s, texts)
        return if (s.total > 1) texts.get(R.string.mediaprep_position, s.position, s.total) + " · " + kind else kind
    }

    private fun kindLabel(s: Summary, texts: TextSource): String = when (s.kind) {
        Kind.VIDEO -> texts.get(R.string.mediaprep_video)
        Kind.PHOTO -> texts.get(R.string.mediaprep_photo)
        Kind.FILE -> texts.get(R.string.mediaprep_file)
        Kind.STATUS -> texts.get(R.string.mediaprep_status)
        Kind.MEDIA -> texts.get(R.string.mediaprep_media)
        Kind.SHARE -> texts.plural(R.plurals.mediaprep_share, s.chats, s.chats)
        Kind.EXPORT -> texts.get(R.string.mediaprep_export)
    }

    /**
     * Zweite Zeile: „Anna · 2 von 5“. Mit App-Sperre und verborgenen Inhalten ([hidden]) ohne Chat-Namen;
     * null, wenn nichts zu sagen ist.
     */
    fun text(s: Summary, chatName: String?, hidden: Boolean, texts: TextSource): String? {
        val name = chatName?.takeIf { !hidden && it.isNotBlank() }
        val position = if (s.total > 1) texts.get(R.string.mediaprep_position, s.position, s.total) else null
        return listOfNotNull(name, position).joinToString(" · ").ifEmpty { null }
    }

    /** Art eines einzelnen Teils nach seinem MIME-Typ. */
    fun kindOf(mime: String?): Kind = when {
        mime == null -> Kind.FILE
        mime.startsWith("video/") -> Kind.VIDEO
        mime.startsWith("image/") -> Kind.PHOTO
        else -> Kind.FILE
    }
}
