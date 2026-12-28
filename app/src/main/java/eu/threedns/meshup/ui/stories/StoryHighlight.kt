package eu.threedns.meshup.ui.stories

import androidx.compose.ui.geometry.Rect
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Effekt eines Textes im Status-Editor, wie bei Instagram: keiner, eine Umrandung um die Buchstaben, ein abgerundeter
 * Kasten hinter jeder Zeile, Neon (Leuchten um die Buchstaben) oder ein harter Schatten mit Tiefe – in Farbe und Deckkraft
 * wählbar, alle außer dem Kasten in drei Stärken. Er wird mit dem Text ins Foto bzw. ins Overlay eingebrannt; Empfänger und
 * Protokoll kennen ihn nicht. Der Standard (keiner) ist der Text wie bisher, auf Fotos mit leichtem Schatten.
 */
data class TextHighlight(
    val kind: Kind = Kind.NONE,
    /** Farbe (ARGB); null = automatisch im Kontrast zur Schrift ([StoryHighlight.autoColor]), auch nach einem Farbwechsel. */
    val color: Int? = null,
    /** Deckkraft [StoryHighlight.ALPHA_MIN]..1 – gilt für Umrandung bzw. Kasten als Ganzes, nicht für den Text. */
    val alpha: Float = StoryHighlight.OUTLINE_ALPHA,
    val weight: Weight = Weight.MEDIUM,
) {
    enum class Kind { NONE, OUTLINE, BOX, NEON, SHADOW }

    /**
     * Stärke relativ zur Schriftgröße: [stroke] Strichbreite der Umrandung (die äußere Hälfte ist zu sehen, die innere deckt der
     * Text), [glow] Reichweite des Leuchtens bei Neon, [depth] Tiefe des Schattens nach rechts unten.
     */
    enum class Weight(val stroke: Float, val glow: Float, val depth: Float) {
        THIN(0.08f, 0.18f, 0.05f),
        MEDIUM(0.14f, 0.32f, 0.09f),
        THICK(0.22f, 0.5f, 0.15f),
    }

    /** Hat der Effekt eine Stärke? Der Kasten nicht. */
    val weighted: Boolean get() = kind != Kind.NONE && kind != Kind.BOX
}

/**
 * Regeln und Maße der Hervorhebung, ohne Android – für Tests. Alle Maße hängen nur an der Schriftgröße und an Grundlinie
 * und Rändern der Zeilen. Vorschau und Einbrennen zeichnen mit demselben Code ([drawStoryText]).
 */
object StoryHighlight {
    /** Deckkraft: kleinste, Schrittweite des Reglers, Standard der Umrandung und des Kastens. */
    const val ALPHA_MIN = 0.1f
    const val ALPHA_STEP = 0.05f
    const val OUTLINE_ALPHA = 1f
    const val BOX_ALPHA = 0.6f

    /** Zwischenschritte des Reglers (10 … 100 % in 5-%-Schritten). */
    val ALPHA_STEPS = ((1f - ALPHA_MIN) / ALPHA_STEP).roundToInt() - 1

    /** Kasten hinter einer Zeile relativ zur Schriftgröße: über und unter der Grundlinie, links und rechts, Rundung. */
    const val BOX_ASCENT = 0.92f
    const val BOX_DESCENT = 0.32f
    const val BOX_PAD = 0.28f
    const val BOX_RADIUS = 0.22f

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Leuchten um weiße, graue oder schwarze Schrift – farbige leuchtet in ihrer eigenen Farbe. */
    const val NEON_COLOR = 0xFFFF2D95.toInt()

    /** So viele Schichten hat der Schatten: dicht genug, dass er wie aus einem Stück wirkt. */
    const val SHADOW_STEPS = 10

    /**
     * Ab dieser Leuchtdichte der Schrift ist Schwarz der stärkere Kontrast, darunter Weiß (WCAG: dort ist das
     * Kontrastverhältnis zu beiden gleich, (L + 0,05)² = 1,05 · 0,05).
     */
    val CONTRAST_SWITCH = sqrt(1.05 * 0.05) - 0.05

    /** Hervorhebung, die eine Ebene bekommt – nur Text, Emojis und Sticker nie. */
    fun of(o: StoryOverlay): TextHighlight = if (o.isText) o.highlight else TextHighlight()

    /** Standardfarbe zur Schrift [textColor]: Schwarz um helle Schrift, Weiß um dunkle – beide aus der Palette. */
    fun autoColor(textColor: Int): Int = if (StoryContrast.luminance(textColor) > CONTRAST_SWITCH) BLACK else WHITE

    /** Standardfarbe des Effekts [kind]: im Kontrast zur Schrift, nur Neon leuchtet in der Farbe der Schrift ([NEON_COLOR] um farblose). */
    fun autoColor(kind: TextHighlight.Kind, textColor: Int): Int {
        if (kind != TextHighlight.Kind.NEON) return autoColor(textColor)
        val channels = listOf(textColor shr 16 and 0xFF, textColor shr 8 and 0xFF, textColor and 0xFF)
        return if (channels.max() - channels.min() < 48) NEON_COLOR else textColor
    }

    /** Farbe, in der [h] gezeichnet wird (deckend; die Deckkraft kommt über die ganze Ebene). */
    fun color(h: TextHighlight, textColor: Int): Int = (h.color ?: autoColor(h.kind, textColor)) or BLACK

    /** Standard-Deckkraft je Art: Umrandung deckend, Kasten durchscheinend wie bei Instagram. */
    fun defaultAlpha(kind: TextHighlight.Kind): Float = if (kind == TextHighlight.Kind.BOX) BOX_ALPHA else OUTLINE_ALPHA

    /** Anderer Effekt gewählt: die Deckkraft springt auf den Standard der neuen Art, Farbe und Stärke bleiben. */
    fun with(h: TextHighlight, kind: TextHighlight.Kind): TextHighlight = if (kind == h.kind) h else h.copy(kind = kind, alpha = defaultAlpha(kind))

    /** Knopf „Stärke“: dünn → mittel → dick → dünn. */
    fun nextWeight(w: TextHighlight.Weight): TextHighlight.Weight = TextHighlight.Weight.entries[(w.ordinal + 1) % TextHighlight.Weight.entries.size]

    /** Deckkraft vom Regler auf 5-%-Schritte in [ALPHA_MIN]..1. */
    fun snapAlpha(a: Float): Float = ((a / ALPHA_STEP).roundToInt() * ALPHA_STEP).coerceIn(ALPHA_MIN, 1f)

    /** Deckkraft in Prozent für die Anzeige. */
    fun percent(a: Float): Int = (a * 100).roundToInt()

    /** Deckkraft als 0..255 – in Vorschau und Einbrennen dieselbe Rundung (wie Compose sie für Paint.alpha nimmt). */
    fun alpha255(a: Float): Int = kotlin.math.round(a.coerceIn(0f, 1f) * 255f).toInt()

    /** Schatten unter dem Text nur ohne Hervorhebung – Umrandung bzw. Kasten sorgen selbst für Kontrast. */
    fun shadow(emoji: Boolean, kind: TextHighlight.Kind): Boolean = !emoji && kind == TextHighlight.Kind.NONE

    /** Strichbreite der Umrandung in Pixeln bei Schriftgröße [fontPx]. */
    fun strokePx(h: TextHighlight, fontPx: Float): Float = h.weight.stroke * fontPx

    /** Rundung des Kastens in Pixeln. */
    fun boxRadius(fontPx: Float): Float = BOX_RADIUS * fontPx

    /**
     * So weit ragt die Hervorhebung über den Text hinaus (Pixel, aufgerundet, ein Pixel Kantenglättung dazu): die äußere
     * Hälfte des Strichs bzw. der Rand des Kastens. Die Vorschau gibt der Ebene rundherum so viel Platz – die
     * Hervorhebung gehört dann zur Trefferfläche und wird beim Verblassen über dem Papierkorb nicht abgeschnitten.
     */
    fun marginPx(h: TextHighlight, fontPx: Float): Int = when (h.kind) {
        TextHighlight.Kind.NONE -> 0
        TextHighlight.Kind.OUTLINE -> ceil(strokePx(h, fontPx) / 2).toInt() + 1
        TextHighlight.Kind.BOX -> ceil(BOX_PAD * fontPx).toInt() + 1
        // Das Leuchten läuft weich aus, darum etwas mehr als seine Reichweite.
        TextHighlight.Kind.NEON -> ceil(h.weight.glow * 1.5f * fontPx).toInt() + 1
        TextHighlight.Kind.SHADOW -> ceil(h.weight.depth * fontPx).toInt() + 1
    }

    /** Eine gesetzte Zeile: linker und rechter Rand der Schrift (ohne Leerzeichen am Ende) und Grundlinie, in Pixeln. */
    data class Line(val left: Float, val right: Float, val baseline: Float)

    /**
     * Kästen hinter den Zeilen: je Zeile von [ascent] über bis [descent] unter der Grundlinie (je Schrift, [StoryFont]) und
     * [BOX_PAD] breiter als die Schrift, alles mal [fontPx]. Höher als der Zeilenabstand üblicher Schriften (etwa 1,17) – Kästen
     * untereinander gehen ineinander über. Leere Zeilen bekommen keinen.
     */
    fun boxes(lines: List<Line>, fontPx: Float, ascent: Float = BOX_ASCENT, descent: Float = BOX_DESCENT): List<Rect> = lines.filter { it.right - it.left > 0.5f }.map {
        Rect(
            left = it.left - BOX_PAD * fontPx,
            top = it.baseline - ascent * fontPx,
            right = it.right + BOX_PAD * fontPx,
            bottom = it.baseline + descent * fontPx,
        )
    }
}
