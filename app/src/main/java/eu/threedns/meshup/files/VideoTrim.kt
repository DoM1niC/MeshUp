package eu.threedns.meshup.files

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Ausschnitt eines Videos in ms der Quelle: ab [startMs] bis [endMs] (ohne). Ohne Android – prüfbar. */
data class ClipRange(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
}

/**
 * Videos zuschneiden – Anfang und Ende –, für Status und Chat: was umgewandelt wird ([effective], [forStatus]), wie ein
 * Wunsch vom Computer geprüft wird ([check]) und wie die Auswahl im Editor auf Ziehen reagiert ([dragStart], [dragEnd],
 * [moved]). Ohne Android – prüfbar.
 */
object VideoTrim {
    /** Kürzester Ausschnitt im Editor; kürzere Videos bleiben ganz. */
    const val MIN_MS = 1_000L

    /**
     * So viel darf das gewünschte Ende hinter der Länge laut Handy liegen ([check]): Computer bzw. Browser messen die Länge
     * selbst und runden anders (Ton- und Bildspur sind selten gleich lang). Es gilt dann die Länge laut Handy.
     */
    const val END_SLACK_MS = 500L

    /** Kürzester möglicher Ausschnitt eines Videos der Länge [durationMs]. */
    fun minLength(durationMs: Long): Long = min(MIN_MS, max(0L, durationMs))

    /** Auswahl beim Öffnen des Editors: das ganze Video, mit Höchstlänge [maxMs] (Status) dessen Anfang. */
    fun initial(durationMs: Long, maxMs: Long? = null): ClipRange {
        val d = max(0L, durationMs)
        return ClipRange(0, if (maxMs != null) min(d, maxMs) else d)
    }

    /**
     * Auswahl beim Öffnen des Editors, wenn schon einmal geschnitten wurde ([previous]): die bisherige (in den Grenzen des
     * Videos, höchstens [maxMs] lang), sonst wie [initial].
     */
    fun opening(previous: ClipRange?, durationMs: Long, maxMs: Long? = null): ClipRange {
        val clip = effective(previous, durationMs) ?: return initial(durationMs, maxMs)
        return if (maxMs != null && clip.lengthMs > maxMs) ClipRange(clip.startMs, clip.startMs + maxMs) else clip
    }

    /**
     * Was wirklich geschnitten wird: [range] in den Grenzen des Videos; null = nichts zu schneiden (keine Auswahl oder das
     * ganze Video). Ist die Länge unbekannt (≤ 0), bleibt der Wunsch, wie er ist.
     */
    fun effective(range: ClipRange?, durationMs: Long): ClipRange? {
        val r = range ?: return null
        if (durationMs <= 0) return r.takeIf { it.startMs >= 0 && it.endMs > it.startMs }
        val start = r.startMs.coerceIn(0, durationMs)
        val end = r.endMs.coerceIn(start, durationMs)
        if (end <= start) return null
        return if (start <= 0 && end >= durationMs) null else ClipRange(start, end)
    }

    /**
     * Status: der gewünschte Ausschnitt [requested], höchstens [maxMs] lang (ein zu langer wird hinten gekürzt); ohne Wunsch
     * wie bisher die ersten [maxMs] eines längeren Videos. null = das ganze Video.
     */
    fun forStatus(requested: ClipRange?, durationMs: Long, maxMs: Long): ClipRange? {
        val r = requested ?: return if (durationMs > maxMs) ClipRange(0, maxMs) else null
        val capped = if (r.lengthMs > maxMs) ClipRange(r.startMs, r.startMs + maxMs) else r
        val clip = effective(capped, durationMs)
        // Nichts zu schneiden – ein langes Video wird trotzdem nicht länger als erlaubt.
        return clip ?: if (durationMs > maxMs) ClipRange(0, maxMs) else null
    }

    /**
     * Wunsch vom Computer prüfen ([startMs], [endMs] in ms der Quelle, je null = nicht angegeben): 0 ≤ Anfang < Ende ≤ Länge
     * (mit [END_SLACK_MS] Spielraum, dann bis zur Länge), mit [maxMs] (Status) höchstens so lang. Ohne Anfang ab 0, ohne
     * Ende bis zum Schluss bzw. – beim Status – höchstens [maxMs] ab dem Anfang. Bei unbekannter Länge (≤ 0) muss das Ende
     * angegeben sein. null = ungültig.
     */
    fun check(startMs: Long?, endMs: Long?, durationMs: Long, maxMs: Long?): ClipRange? {
        val start = startMs ?: 0L
        if (start < 0) return null
        val known = durationMs > 0
        val end = when {
            endMs != null -> endMs
            !known -> return null
            maxMs != null -> min(durationMs, start + maxMs)
            else -> durationMs
        }
        if (known && end > durationMs + END_SLACK_MS) return null
        val clamped = if (known) min(end, durationMs) else end
        if (clamped <= start) return null
        if (maxMs != null && clamped - start > maxMs) return null
        return ClipRange(start, clamped)
    }

    /** Millisekunden aus einer Zahl vom Computer (auch mit Nachkommastellen); null = keine endliche Zahl. */
    fun msOf(value: Double): Long? = if (value.isFinite() && value in -1e15..1e15) value.roundToLong() else null

    /**
     * Vorab-Infos eines Videos, als wäre es schon auf [range] zugeschnitten: Länge und (anteilig) Größe – für die Schätzung
     * im Sendedialog und den Plan der Umwandlung ([VideoPresets.plan]).
     */
    fun trimmedInfo(info: VideoInfo, range: ClipRange?): VideoInfo {
        val clip = effective(range, info.durationMs) ?: return info
        if (info.durationMs <= 0) return info.copy(durationMs = clip.lengthMs)
        val size = if (info.size > 0) (info.size.toDouble() * clip.lengthMs / info.durationMs).toLong() else info.size
        return info.copy(durationMs = clip.lengthMs, size = size)
    }

    /** Ergebnis einer Bewegung im Editor: die neue Auswahl, [atMax] = die Höchstlänge hat sie aufgehalten. */
    data class Drag(val range: ClipRange, val atMax: Boolean)

    /**
     * Linken Griff an [toMs] gezogen: Das Ende bleibt; nie kürzer als [minLength], nie vor 0, mit [maxMs] nie länger –
     * dann bleibt der Griff stehen und [Drag.atMax] meldet es (Rückmeldung im Editor).
     */
    fun dragStart(range: ClipRange, toMs: Long, durationMs: Long, maxMs: Long? = null): Drag {
        val lowest = if (maxMs != null) max(0L, range.endMs - maxMs) else 0L
        val highest = max(lowest, range.endMs - minLength(durationMs))
        val start = toMs.coerceIn(lowest, highest)
        return Drag(ClipRange(start, range.endMs), maxMs != null && lowest > 0 && toMs < lowest)
    }

    /** Rechten Griff an [toMs] gezogen – wie [dragStart], der Anfang bleibt. */
    fun dragEnd(range: ClipRange, toMs: Long, durationMs: Long, maxMs: Long? = null): Drag {
        val d = max(0L, durationMs)
        val highest = if (maxMs != null) min(d, range.startMs + maxMs) else d
        val lowest = min(highest, range.startMs + minLength(d))
        val end = toMs.coerceIn(lowest, highest)
        return Drag(ClipRange(range.startMs, end), maxMs != null && toMs > highest && highest < d)
    }

    /**
     * Linken Griff in einem Lied an [toMs] gezogen: wie [dragStart], aber an der Höchstlänge [maxMs] kommt das Ende mit – die
     * Auswahl ist dort meist nur ein schmales Stück, jeder Zug soll sie an die gewünschte Stelle bringen.
     */
    fun pushStart(range: ClipRange, toMs: Long, durationMs: Long, maxMs: Long): ClipRange {
        val start = toMs.coerceIn(0L, max(0L, range.endMs - minLength(durationMs)))
        return ClipRange(start, min(range.endMs, start + maxMs))
    }

    /** Rechten Griff in einem Lied gezogen – wie [pushStart], der Anfang kommt mit. */
    fun pushEnd(range: ClipRange, toMs: Long, durationMs: Long, maxMs: Long): ClipRange {
        val d = max(0L, durationMs)
        val end = toMs.coerceIn(min(d, range.startMs + minLength(d)), d)
        return ClipRange(max(range.startMs, end - maxMs), end)
    }

    /** Ganze Auswahl verschoben, sodass sie bei [startMs] beginnt – gleich lang, nie über die Ränder. */
    fun moved(range: ClipRange, startMs: Long, durationMs: Long): ClipRange {
        val length = range.lengthMs
        val start = startMs.coerceIn(0L, max(0L, durationMs - length))
        return ClipRange(start, start + length)
    }

    /**
     * So viele Bilder hat der Filmstreifen: nebeneinander über [widthPx], je [heightPx] hoch im Seitenverhältnis [aspect]
     * des Videos (sehr breite bzw. hohe begrenzt), mindestens eins, höchstens [MAX_FRAMES].
     */
    fun frameCount(widthPx: Int, heightPx: Int, aspect: Float): Int {
        if (widthPx <= 0 || heightPx <= 0) return 1
        val a = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.5f, 2f) else 1f
        return ceil(widthPx / (heightPx * a)).toInt().coerceIn(1, MAX_FRAMES)
    }

    /** Höchstens so viele Bilder im Filmstreifen (jedes kostet einen Griff ins Video). */
    const val MAX_FRAMES = 16

    /** Zeitpunkte der Bilder im Filmstreifen: je die Mitte ihres Abschnitts. */
    fun frameTimes(durationMs: Long, count: Int): List<Long> =
        if (count <= 0) emptyList() else List(count) { i -> ((i + 0.5) * max(0L, durationMs) / count).toLong() }

    /** Zeit für die Anzeige: „0:12“, ab einer Stunde „1:02:03“ – auf ganze Sekunden gerundet. */
    fun clock(ms: Long): String {
        val s = (max(0L, ms) + 500) / 1000
        return if (s >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        } else {
            String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
        }
    }

    /** Auswahl als Text: „0:12 – 1:42 · 1:30“ (Anfang – Ende · Länge). */
    fun label(range: ClipRange): String = "${clock(range.startMs)} – ${clock(range.endMs)} · ${clock(range.lengthMs)}"
}
