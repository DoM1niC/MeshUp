package eu.threedns.meshup.ui.stories

import kotlin.math.abs
import kotlin.math.roundToInt

/** Farben zum Schreiben und Zeichnen im Status-Editor, ohne Android – für Tests. */
object StoryPalette {
    /** Vorn die Farben, die auch der Computer hat ([StoryOverlayStyle.COLORS]), dahinter Pastell, kräftige und Erdtöne. */
    val COLORS: List<Int> = StoryOverlayStyle.COLORS + listOf(
        0xFFFF2D95, 0xFF00E5FF, 0xFF76FF03, 0xFFFFEA00, 0xFFFF6D00,
        0xFFFFCDD2, 0xFFFFE0B2, 0xFFFFF9C4, 0xFFC8E6C9, 0xFFB3E5FC, 0xFFD1C4E9,
        0xFFB71C1C, 0xFF1B5E20, 0xFF0D47A1, 0xFF4A148C, 0xFF795548, 0xFF9E9E9E, 0xFF424242,
    ).map { it.toInt() }

    /** Eigene Farbe: [hue] 0..1 rund um den Farbkreis, [shade] 0 = weiß, 0,5 = reine Farbe, 1 = schwarz. */
    fun custom(hue: Float, shade: Float): Int {
        val h = hue.coerceIn(0f, 1f) * 6f
        val s = shade.coerceIn(0f, 1f)
        fun channel(offset: Float): Int {
            val pure = (abs((h + offset).mod(6f) - 3f) - 1f).coerceIn(0f, 1f)
            val mixed = if (s <= 0.5f) 1f + (pure - 1f) * (s * 2f) else pure * (2f - 2f * s)
            return (mixed * 255f).roundToInt()
        }
        return (0xFF shl 24) or (channel(0f) shl 16) or (channel(4f) shl 8) or channel(2f)
    }

    /** Strichbreite: dünnste und dickste, relativ zur Bildbreite. */
    const val WIDTH_MIN = 0.004f
    const val WIDTH_MAX = 0.05f
}
