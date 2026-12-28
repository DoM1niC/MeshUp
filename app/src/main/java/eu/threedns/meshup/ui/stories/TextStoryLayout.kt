package eu.threedns.meshup.ui.stories

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.data.Stories

/**
 * Schrift eines Textstatus – im Editor und im Betrachter dieselbe, damit die Vorschau das Ergebnis ist: automatische
 * Größe nach Länge ([textStorySize]) mal dem per Pinch gewählten Maßstab, gleicher Rand, gleiche Zeilenhöhe.
 */
object TextStoryLayout {
    /** Rand links und rechts. */
    val PADDING_H = 32.dp

    /** Oben und unten frei – im Editor für Knöpfe, im Betrachter für Balken und Antwortfeld. */
    val RESERVED_V = 96.dp

    /** Text neben einer Linkvorschau: höchstens so groß – die Karte ist der Blickfang, der Text steht darunter (wie WhatsApp). */
    private val WITH_CARD = 22.sp

    /** Automatische Größe nach Länge; [card]: mit Linkvorschau. */
    fun autoSize(text: String, card: Boolean): TextUnit = textStorySize(text).let { if (card && it > WITH_CARD) WITH_CARD else it }

    /** Bewusst ohne LocalTextStyle (dort stünde die Laufweite aus dem Theme, die das Eingabefeld nicht hat). */
    fun style(text: String, font: Int, scale: Float, color: Color = Color.White, card: Boolean = false): TextStyle {
        val size = autoSize(text, card) * scale
        return TextStyle(
            color = color,
            fontSize = size,
            lineHeight = size * 1.2f,
            fontFamily = storyFont(font),
            fontWeight = if (font == 0 && !card) FontWeight.Medium else FontWeight.Normal,
            textAlign = TextAlign.Center,
        )
    }

    /**
     * Größter Maßstab bis [wanted], bei dem [text] in [width] × [height] Pixel passt – mindestens
     * [Stories.TEXT_SCALE_MIN]. Im Editor begrenzt das den Pinch auf das, was sichtbar bleibt; im Betrachter
     * verkleinert es nur, wenn ein anderes Gerät weniger Platz hat (auf demselben Gerät passt es dort immer, der
     * Editor hat mit Tastatur weniger Fläche). [card]: mit Linkvorschau ([style]).
     */
    fun fit(measurer: TextMeasurer, text: String, font: Int, wanted: Float, width: Int, height: Int, card: Boolean = false): Float {
        // Noch nicht gemessen. Bleibt dagegen keine Höhe, gilt der kleinste Maßstab – nicht der volle, der alles überdeckt.
        if (width <= 0) return wanted
        if (height <= 0) return minOf(Stories.TEXT_SCALE_MIN, wanted)
        fun fits(scale: Float) = measurer.measure(text, style(text, font, scale, card = card), constraints = Constraints(maxWidth = width)).size.height <= height
        if (fits(wanted)) return wanted
        var low = minOf(Stories.TEXT_SCALE_MIN, wanted)
        if (!fits(low)) return low
        var high = wanted
        repeat(10) {
            val mid = (low + high) / 2
            if (fits(mid)) low = mid else high = mid
        }
        return low
    }
}

/** Links im Textstatus mit Linkvorschau: kurz wie bei WhatsApp – ohne „https://“ und „www.“, Langes endet mit „…“. */
object StoryLinkText {
    /** So viele Zeichen passen in der Größe neben der Karte etwa in eine Zeile. */
    const val MAX = 24

    /**
     * Anzeige für den Link [shown] (wie er im Text steht). Der Name des Servers steht immer ganz da, und nur er – ohne
     * „nutzer@“ davor: Gekürzt sähe „https://bank.de@boese.example“ sonst aus wie ein Link zur Bank.
     */
    fun short(shown: String): String {
        val rest = shown.replaceFirst(SCHEME, "")
        val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val host = rest.substring(0, end).substringAfterLast('@').removePrefix("www.")
        val full = host + rest.substring(end).let { if (it == "/") "" else it }
        if (full.length <= maxOf(MAX, host.length)) return full
        val cut = full.take(maxOf(MAX - 1, host.length))
        return (if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut) + "…"
    }

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
}
