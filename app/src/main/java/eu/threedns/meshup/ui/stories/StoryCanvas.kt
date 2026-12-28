package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.net.firstUrl
import kotlin.math.abs

/** Hintergrund eines Status ohne Foto: eine Farbe oder ein Verlauf von oben links nach unten rechts. */
data class StoryFill(val colors: List<Int>) {
    constructor(color: Int) : this(listOf(color))

    val solid: Int? get() = colors.singleOrNull()

    /** Mittlere Farbe – danach richtet sich die Schrift. */
    val average: Int
        get() {
            fun channel(shift: Int) = colors.sumOf { it ushr shift and 0xFF } / colors.size
            return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }

    fun brush(size: Size): Brush =
        Brush.linearGradient(colors.map { Color(it) }.let { if (it.size == 1) it + it else it }, start = Offset.Zero, end = Offset(size.width, size.height))
}

/**
 * Status ohne Foto: Text, Emojis, Sticker, Fotos und Zeichnungen auf einer Farbfläche im Editor ([StoryEditorScreen]). Bleibt
 * es bei schlichtem Text auf einer Farbe, geht er als echter Textstatus raus ([plain]) – klein, überall scharf und mit
 * antippbaren Links, auch bei WhatsApp. Alles andere kennt dort niemand; es wird zum Bild und sieht überall gleich aus.
 */
object StoryCanvas {
    const val ASPECT = 9f / 16f
    const val WIDTH = 1080
    const val HEIGHT = 1920

    /** Höchstens so viel der Höhe nimmt ein Text ein, bevor er kleiner wird. */
    const val MAX_TEXT_HEIGHT = 0.8f

    /** Zuerst die Farben des Textstatus, dann Verläufe, zuletzt Schwarz und Weiß. */
    val FILLS: List<StoryFill> = Stories.BACKGROUNDS.map { StoryFill(it) } + listOf(
        listOf(0xFFFEDA75, 0xFFD62976, 0xFF4F5BD5),
        listOf(0xFFFF512F, 0xFFDD2476),
        listOf(0xFFFF9966, 0xFFFF5E62),
        listOf(0xFFF7971E, 0xFFFFD200),
        listOf(0xFF11998E, 0xFF38EF7D),
        listOf(0xFF00C6FF, 0xFF0072FF),
        listOf(0xFF4776E6, 0xFF8E54E9),
        listOf(0xFFDA22FF, 0xFF9733EE),
        listOf(0xFFFFAFBD, 0xFFC9FFBF),
        listOf(0xFF0F2027, 0xFF2C5364),
        listOf(0xFF434343, 0xFF000000),
        listOf(0xFF000000),
        listOf(0xFFFFFFFF),
    ).map { colors -> StoryFill(colors.map { it.toInt() }) }

    /** Schlichter Text für einen echten Textstatus. */
    data class Plain(val text: String, val background: Int, val font: Int, val mentions: List<Mention>)

    /**
     * Ist das alles nur ein schlichter Text, wie ihn ein Textstatus darstellen kann? Genau eine Textebene in der Mitte – nicht
     * verschoben, gedreht oder vergrößert, Größe automatisch –, in einer seiner drei Schriften ohne Schnitt, Effekt oder
     * eigene Farbe, auf einer seiner Farben, ohne Zeichnung und Musik. Sonst null.
     */
    fun plain(overlays: List<StoryOverlay>, strokes: List<StoryStroke>, fill: StoryFill, music: Boolean): Plain? {
        val o = overlays.singleOrNull() ?: return null
        val background = fill.solid?.takeIf { it in Stories.BACKGROUNDS } ?: return null
        val font = o.format.font.plain ?: return null
        val simple = o.isText && o.canvas && o.color == null && o.size == 1f && o.scale == 1f && o.rotation == 0f && o.x == 0.5f && o.y == 0.5f &&
            o.highlight.kind == TextHighlight.Kind.NONE && o.format == StoryTextFormat.CANVAS.copy(font = o.format.font)
        if (!simple || strokes.any { it.brush != StoryBrush.ERASER } || music) return null
        return Plain(o.text, background, font, o.mentions)
    }

    /**
     * Bildunterschrift zu einem Bild aus [overlays]: alle Texte mit einem Link oder einer Erwähnung, denn im Bild lässt sich beides
     * nicht antippen. Die anderen Texte stehen schon im Bild. Leer = keine.
     */
    fun caption(overlays: List<StoryOverlay>): Pair<String, List<Mention>> {
        val text = StringBuilder()
        val mentions = mutableListOf<Mention>()
        for (o in overlays) {
            if (!o.isText || (o.mentions.isEmpty() && firstUrl(o.text) == null)) continue
            if (text.isNotEmpty()) text.append('\n')
            val at = text.length
            text.append(o.text)
            o.mentions.mapTo(mentions) { it.copy(start = it.start + at) }
        }
        return text.toString() to mentions
    }

    /** Höhe für einen neuen Text: die Mitte, sonst die erste Stelle, an der noch keine Ebene sitzt. */
    fun freeSpot(overlays: List<StoryOverlay>): Float =
        listOf(0.5f, 0.7f, 0.3f, 0.85f, 0.15f).firstOrNull { y -> overlays.none { abs(it.y - y) < 0.12f } } ?: 0.5f

    /**
     * Höhe für eine Ebene, die um [half] nach oben und unten reicht: die erste der [wanted], an der nichts von [taken] (belegte Bereiche)
     * liegt, sonst die mit der kleinsten Überdeckung.
     */
    fun freeSpot(taken: List<ClosedFloatingPointRange<Float>>, half: Float, wanted: List<Float>): Float =
        wanted.minBy { y -> taken.sumOf { maxOf(0f, minOf(it.endInclusive, y + half) - maxOf(it.start, y - half)).toDouble() } }

    /** Größter Faktor bis 1, bei dem [height] (Höhe des Textes bei diesem Faktor) in [limit] passt; mindestens [MIN_FIT]. */
    fun fit(limit: Int, height: (Float) -> Int): Float {
        if (height(1f) <= limit) return 1f
        var low = MIN_FIT
        if (height(low) > limit) return low
        var high = 1f
        repeat(8) {
            val mid = (low + high) / 2
            if (height(mid) <= limit) low = mid else high = mid
        }
        return low
    }

    private const val MIN_FIT = 0.3f

    /**
     * Eine Ebene so, wie sie gezeichnet wird: Text auf der Farbfläche in der Größe eines Textstatus ([autoSize] mal Regler;
     * passt er in der Höhe nicht, kleiner) und ohne eigene Farbe in einer lesbaren zu [fill]. Alles andere bleibt, wie es ist.
     */
    fun shown(o: StoryOverlay, fill: StoryFill, autoSize: (String) -> Float, measurer: TextMeasurer): StoryOverlay {
        if (!o.canvas) return o
        val sized = o.copy(size = o.size * autoSize(o.text), color = o.color ?: StoryContrast.textColor(fill.average))
        val density = Density(1f, 1f)
        val factor = fit((HEIGHT * MAX_TEXT_HEIGHT).toInt()) { layoutStoryText(measurer, density, sized.copy(size = sized.size * it), WIDTH).height }
        return if (factor == 1f) sized else sized.copy(size = sized.size * factor)
    }

    /** Leere Fläche in [fill] als Bild – darauf brennt [renderStoryImage] die Ebenen ein. */
    fun background(fill: StoryFill): Bitmap {
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val size = Size(WIDTH.toFloat(), HEIGHT.toFloat())
        CanvasDrawScope().draw(Density(1f, 1f), LayoutDirection.Ltr, Canvas(out.asImageBitmap()), size) { drawRect(fill.brush(size)) }
        return out
    }
}
