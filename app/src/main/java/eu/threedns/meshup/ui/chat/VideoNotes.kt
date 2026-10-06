package eu.threedns.meshup.ui.chat

import kotlin.math.max
import kotlin.math.min

/**
 * Videonotizen im Chat ([VideoNoteBubble], [VideoNotePlayback]): wie groß der Kreis ist und welche gerade stumm in Schleife
 * läuft – immer nur eine, die am weitesten sichtbare, nie während gescrollt wird (Akku). Eine angetippte (größer, mit Ton)
 * läuft weiter, solange sie noch zu sehen ist. Ohne Android – prüfbar.
 */
object VideoNotes {
    /** Ab diesem sichtbaren Anteil läuft eine Videonotiz stumm an. */
    const val AUTOPLAY_SHARE = 0.75f

    /** Darunter gilt eine angetippte als weggescrollt: Ton aus, wieder klein. */
    const val KEEP_SHARE = 0.25f

    /** Angetippt wird der Kreis so viel größer. */
    const val EXPANDED_SCALE = 1.14f

    /** Durchmesser: dieser Anteil der Breite – höchstens [HEIGHT_SHARE] der Höhe (Querformat), in Grenzen. */
    const val WIDTH_SHARE = 0.68f
    const val HEIGHT_SHARE = 0.5f
    const val MIN_DIAMETER_DP = 160f
    const val MAX_DIAMETER_DP = 320f

    /** Eine Videonotiz im Bild mit ihrem sichtbaren Anteil (0…1). */
    data class Seen(val id: String, val share: Float)

    /**
     * Sichtbarer Anteil eines Eintrags der Liste ([offset], [size] in px) im Bereich [viewportStart]…[viewportEnd] – gemessen an
     * dem, was davon überhaupt ins Bild passt (ein Eintrag mit Zitat kann höher sein als die Liste); 0, wenn er nicht zu
     * sehen ist.
     */
    fun share(offset: Int, size: Int, viewportStart: Int, viewportEnd: Int): Float {
        if (size <= 0 || viewportEnd <= viewportStart) return 0f
        val visible = min(offset + size, viewportEnd) - max(offset, viewportStart)
        return (visible.toFloat() / min(size, viewportEnd - viewportStart)).coerceIn(0f, 1f)
    }

    /**
     * Welche stumm laufen soll: beim Scrollen keine; sonst die am weitesten sichtbare ab [AUTOPLAY_SHARE] – bei Gleichstand
     * die erste in [seen] (die Liste steht neueste zuerst, also die unterste). null = keine.
     */
    fun autoplay(seen: List<Seen>, scrolling: Boolean): String? {
        if (scrolling) return null
        var best: Seen? = null
        for (s in seen) if (s.share >= AUTOPLAY_SHARE && (best == null || s.share > best.share)) best = s
        return best?.id
    }

    /** Ids, die noch zu sehen sind – eine angetippte läuft dann mit Ton weiter. */
    fun visible(seen: List<Seen>): Set<String> = seen.filter { it.share >= KEEP_SHARE }.mapTo(HashSet()) { it.id }

    /** Durchmesser des Kreises in dp für einen Bildschirm von [widthDp] × [heightDp]. */
    fun diameterDp(widthDp: Int, heightDp: Int): Float {
        val byWidth = widthDp * WIDTH_SHARE
        val byHeight = if (heightDp > 0) heightDp * HEIGHT_SHARE else byWidth
        return min(byWidth, byHeight).coerceIn(MIN_DIAMETER_DP, MAX_DIAMETER_DP)
    }

    /** Zeit unten im Kreis: mit Ton die Stelle, sonst die Länge. */
    fun clockMs(loud: Boolean, positionMs: Long, durationMs: Long): Long = if (loud) max(0L, positionMs) else max(0L, durationMs)

    /** Fortschritt für den Ring (0…1). */
    fun progress(positionMs: Long, durationMs: Long): Float =
        if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}
