package eu.threedns.meshup.ui.stories

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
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

    /** Bewusst ohne LocalTextStyle (dort stünde die Laufweite aus dem Theme, die das Eingabefeld nicht hat). */
    fun style(text: String, font: Int, scale: Float, color: Color = Color.White): TextStyle {
        val size = textStorySize(text) * scale
        return TextStyle(
            color = color,
            fontSize = size,
            lineHeight = size * 1.2f,
            fontFamily = storyFont(font),
            fontWeight = if (font == 0) FontWeight.Medium else FontWeight.Normal,
            textAlign = TextAlign.Center,
        )
    }

    /**
     * Größter Maßstab bis [wanted], bei dem [text] in [width] × [height] Pixel passt – mindestens
     * [Stories.TEXT_SCALE_MIN]. Im Editor begrenzt das den Pinch auf das, was sichtbar bleibt; im Betrachter
     * verkleinert es nur, wenn ein anderes Gerät weniger Platz hat (auf demselben Gerät passt es dort immer, der
     * Editor hat mit Tastatur weniger Fläche).
     */
    fun fit(measurer: TextMeasurer, text: String, font: Int, wanted: Float, width: Int, height: Int): Float {
        if (width <= 0 || height <= 0) return wanted
        fun fits(scale: Float) = measurer.measure(text, style(text, font, scale), constraints = Constraints(maxWidth = width)).size.height <= height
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
