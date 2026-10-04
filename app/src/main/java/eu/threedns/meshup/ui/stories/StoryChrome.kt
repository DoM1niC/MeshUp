package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.data.db.StoryKind
import kotlin.math.pow

/**
 * Hell oder dunkel? Die Regel für Textstatus im Betrachter, ohne Android – für Tests. Gleiche Schwelle am Computer
 * (storymedia.js, isLightBackground).
 */
object StoryContrast {
    /**
     * Ab dieser relativen Leuchtdichte (WCAG, 0 schwarz … 1 weiß) gilt ein Hintergrund als hell: Schrift und Symbole
     * darauf werden dunkel. Alle Farben des Status-Editors liegen weit darunter (die hellste, Orange, bei etwa 0,23) und
     * behalten weiße Schrift; Weiß, Gelb, Hellgrau und Pastell, wie sie aus WhatsApp kommen, liegen darüber.
     */
    const val LIGHT_LUMINANCE = 0.45

    /** Dunkle Schrift auf hellem Grund (Text eines Textstatus, auch im gespeicherten Bild). */
    const val DARK_TEXT = 0xFF1C1C1C.toInt()

    /** Relative Leuchtdichte nach WCAG 2 einer Farbe (ARGB; Alpha zählt nicht – Textstatus sind deckend). */
    fun luminance(argb: Int): Double {
        fun channel(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)
    }

    /** Heller Hintergrund: Schrift und Symbole darauf dunkel statt weiß. */
    fun isLight(argb: Int): Boolean = luminance(argb) >= LIGHT_LUMINANCE

    /** Schrift eines Textstatus auf [background]: weiß wie bisher, auf Hellem dunkel. */
    fun textColor(background: Int): Int = if (isLight(background)) DARK_TEXT else 0xFFFFFFFF.toInt()
}

/**
 * Farben der Bedienelemente über einem Status (Balken, Kopf, Symbole, Bildunterschrift, Aufrufe, Antwortfeld) – lesbar
 * auf jedem Hintergrund, wie bei WhatsApp und Instagram: über Fotos und Videos weiß mit weichem Schatten über einem
 * dunklen Verlauf ([scrim] = Deckkraft am Rand), auf Textstatus in kräftigen Farben mit schwächerem Verlauf, auf hellen
 * Textstatus dunkel ohne Verlauf und Schatten ([light]).
 */
@Immutable
class StoryChrome private constructor(
    /** Symbole, Name, Bildunterschrift, Aufrufe, Antworttext; ausgefüllter Teil der Balken. */
    val content: Color,
    /** Zeit, „In … gepostet“, Hinweis im Antwortfeld. */
    val secondary: Color,
    /** Leerer Teil der Balken. */
    val track: Color,
    /** Dunkler Rand um die Balken (durchsichtig = keiner). */
    val trackEdge: Color,
    /** Antwortfeld und Herz-Knopf: Fläche und Rand. */
    val field: Color,
    val fieldBorder: Color,
    /** Schatten unter Schrift und Symbolen (durchsichtig = keiner). */
    val shade: Color,
    val scrim: Float,
    /** Dunkle Elemente auf hellem Grund – dann auch dunkle Symbole in den Systemleisten. */
    val light: Boolean,
) {
    val hasShade: Boolean get() = shade.alpha > 0f

    private fun withScrim(alpha: Float) = StoryChrome(content, secondary, track, trackEdge, field, fieldBorder, shade, alpha, light)

    companion object {
        val OnMedia = StoryChrome(
            content = Color.White,
            secondary = Color.White.copy(alpha = 0.85f),
            track = Color.White.copy(alpha = 0.4f),
            trackEdge = Color.Black.copy(alpha = 0.28f),
            field = Color.Black.copy(alpha = 0.35f),
            fieldBorder = Color.White.copy(alpha = 0.5f),
            shade = Color.Black.copy(alpha = 0.6f),
            scrim = 0.55f,
            light = false,
        )

        /** Textstatus auf kräftiger Farbe: die Farbe ist für weiße Schrift gemacht, der Verlauf bleibt dezent. */
        val OnColor = OnMedia.withScrim(0.3f)

        val OnLight = StoryChrome(
            content = Color(StoryContrast.DARK_TEXT),
            secondary = Color(StoryContrast.DARK_TEXT).copy(alpha = 0.7f),
            track = Color.Black.copy(alpha = 0.2f),
            trackEdge = Color.Transparent,
            field = Color.Black.copy(alpha = 0.06f),
            fieldBorder = Color.Black.copy(alpha = 0.35f),
            shade = Color.Transparent,
            scrim = 0f,
            light = true,
        )

        /** Für einen Status der Art [kind] auf [background] (nur Textstatus); [dimmed]: beim Antworten abgedunkelt. */
        fun of(kind: Int, background: Int, dimmed: Boolean): StoryChrome = when {
            dimmed || kind != StoryKind.TEXT -> OnMedia
            StoryContrast.isLight(background) -> OnLight
            else -> OnColor
        }
    }
}

/** Weicher Schatten unter Schrift (null ohne) – wie unter den Symbolen ([ChromeIcon]). */
@Composable
fun StoryChrome.textShadow(): Shadow? {
    if (!hasShade) return null
    val density = LocalDensity.current
    return with(density) { Shadow(shade, Offset(0f, 1.dp.toPx()), 4.dp.toPx()) }
}

/**
 * Symbol in [StoryChrome.content] mit weichem dunklem Rand ([StoryChrome.shade]) – so bleibt ein weißes Symbol auch auf
 * Weiß sichtbar. Gezeichnet als leicht versetzte, halbdurchsichtige Kopien rundherum (und eine etwas tiefer, wie ein
 * Schatten) – ohne Unschärfe-Effekt, also auf jedem Gerät gleich und ohne eigene Grafikebene.
 */
@Composable
fun ChromeIcon(icon: ImageVector, description: String?, chrome: StoryChrome, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color = chrome.content) {
    val painter = rememberVectorPainter(icon)
    val halo = if (chrome.hasShade) Modifier.drawBehind { drawHalo(painter, chrome.shade) } else Modifier
    Icon(painter, description, modifier = modifier.size(size).then(halo), tint = tint)
}

/** Versatz der Kopien für den Rand eines Symbols, in Vielfachen von 0,75 dp: rundherum, dazu eine tiefer. */
private val HALO = listOf(-1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f, -0.7f to -0.7f, 0.7f to -0.7f, -0.7f to 0.7f, 0.7f to 0.7f, 0f to 2f)

private fun DrawScope.drawHalo(painter: Painter, shade: Color) {
    val step = 0.75.dp.toPx()
    // Je Kopie wenig Deckkraft: Wo sich mehrere überlagern (dicht am Symbol), wird es dunkler, nach außen weich.
    val filter = ColorFilter.tint(shade.copy(alpha = 1f))
    val alpha = shade.alpha / 3f
    for ((dx, dy) in HALO) {
        translate(dx * step, dy * step) {
            with(painter) { draw(size, alpha, filter) }
        }
    }
}

/**
 * Balken eines Status, [fill] 0..1 (erst beim Zeichnen gelesen – der Fortschritt zeichnet nur neu). Der leere Teil ist
 * halbdurchsichtig mit dunklem Rand (eine etwas größere dunkle Fläche darunter), damit er auch auf Weiß zu sehen ist.
 * Höhe 2,5 dp plus Rand (zusammen 4 dp, alles innerhalb der eigenen Fläche) – der Aufrufer gibt nur die Breite vor.
 */
@Composable
fun StoryProgressBar(fill: () -> Float, chrome: StoryChrome, modifier: Modifier = Modifier) {
    Canvas(modifier.height(BAR_HEIGHT + BAR_EDGE * 2)) {
        val edge = BAR_EDGE.toPx()
        if (chrome.trackEdge.alpha > 0f) drawRoundRect(chrome.trackEdge, cornerRadius = CornerRadius(size.height / 2))
        val bar = Size(size.width - 2 * edge, size.height - 2 * edge)
        val radius = CornerRadius(bar.height / 2)
        translate(edge, edge) {
            drawRoundRect(chrome.track, size = bar, cornerRadius = radius)
            val filled = bar.width * fill().coerceIn(0f, 1f)
            if (filled > 0f) clipRect(right = filled, bottom = bar.height) { drawRoundRect(chrome.content, size = bar, cornerRadius = radius) }
        }
    }
}

private val BAR_HEIGHT = 2.5.dp
private val BAR_EDGE = 0.75.dp

/**
 * Verlauf hinter den Bedienelementen oben: hinter ihnen fast so dunkel wie am Rand ([alpha]), darunter weich über [fade]
 * auslaufend – so liegen Balken, Name und Symbole immer auf genug Dunkel, das Bild bleibt darunter frei.
 */
fun Modifier.storyTopScrim(alpha: Float, fade: Dp = 72.dp): Modifier = if (alpha <= 0f) this else drawBehind {
    val extra = fade.toPx()
    // Hinter den Bedienelementen vom Rand auf 84 %, darunter weich (ungefähr ease-out) auf null.
    drawRect(Brush.verticalGradient(listOf(black(alpha), black(alpha * 0.84f)), startY = 0f, endY = size.height), size = size)
    drawRect(
        Brush.verticalGradient(*SCRIM_FADE.map { (at, a) -> at to black(alpha * a) }.toTypedArray(), startY = size.height, endY = size.height + extra),
        topLeft = Offset(0f, size.height),
        size = Size(size.width, extra),
    )
}

/** Wie [storyTopScrim] für unten (Bildunterschrift, Aufrufe, Antwortfeld): nach oben über [fade] auslaufend. */
fun Modifier.storyBottomScrim(alpha: Float, fade: Dp = 72.dp): Modifier = if (alpha <= 0f) this else drawBehind {
    val extra = fade.toPx()
    drawRect(Brush.verticalGradient(listOf(black(alpha * 0.84f), black(alpha)), startY = 0f, endY = size.height), size = size)
    drawRect(
        // Gespiegelt: dieselben Stufen von unten nach oben.
        Brush.verticalGradient(*SCRIM_FADE.map { (at, a) -> (1f - at) to black(alpha * a) }.reversed().toTypedArray(), startY = -extra, endY = 0f),
        topLeft = Offset(0f, -extra),
        size = Size(size.width, extra),
    )
}

private fun black(alpha: Float) = Color.Black.copy(alpha = alpha)

/**
 * Auslaufen des Verlaufs jenseits der Bedienelemente (0 = an ihrem Rand, 1 = Ende), als Anteil der Deckkraft am Rand:
 * höchstens drei Stufen je Fläche – mit mehr brach der Software-Renderer des Emulators (SwiftShader) beim Zeichnen ab,
 * und zwei Flächen mit je drei Stufen sehen genauso weich aus.
 */
private val SCRIM_FADE = listOf(0f to 0.84f, 0.4f to 0.4f, 1f to 0f)
