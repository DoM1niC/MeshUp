package eu.threedns.meshup.ui.stories

import androidx.annotation.StringRes
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import eu.threedns.meshup.R

/**
 * Schriften für Text im Status-Editor. Die ersten drei kennt auch ein echter Textstatus ([plain] = Nummer dort, siehe [storyFont])
 * – nur mit ihnen bleibt ein Text ohne Schnickschnack Text ([StoryCanvas.plain]). Die übrigen liegen der App bei (docs/lizenzen/schriften.txt)
 * und kommen immer ins Bild eingebrannt an; Zeichen, die ihnen fehlen, nimmt Android aus den eigenen Schriften.
 *
 * [scale]: Ausgleich, damit alle bei gleicher Größe gleich groß wirken. [ascent], [descent]: so weit reicht der Kasten hinter
 * einer Zeile über und unter die Grundlinie (mal Schriftgröße) – samt Umlauten und Unterlängen.
 */
enum class StoryFont(
    @StringRes val label: Int,
    val family: FontFamily,
    val plain: Int? = null,
    val scale: Float = 1f,
    val ascent: Float = StoryHighlight.BOX_ASCENT,
    val descent: Float = StoryHighlight.BOX_DESCENT,
) {
    CLASSIC(R.string.story_font_classic, FontFamily.SansSerif, plain = 0),
    SERIF(R.string.story_font_serif, FontFamily.Serif, plain = 1),
    HAND(R.string.story_font_hand, FontFamily.Cursive, plain = 2),
    POSTER(R.string.story_font_poster, FontFamily(Font(R.font.story_poster)), ascent = 1.1f, descent = 0.24f),
    TYPEWRITER(R.string.story_font_typewriter, FontFamily(Font(R.font.story_typewriter)), scale = 0.95f, ascent = 0.88f, descent = 0.32f),
    BRUSH(R.string.story_font_brush, FontFamily(Font(R.font.story_brush)), scale = 0.92f, ascent = 1.12f, descent = 0.52f),
    COMIC(R.string.story_font_comic, FontFamily(Font(R.font.story_comic)), scale = 1.1f, ascent = 1.06f, descent = 0.2f),
    ELEGANT(R.string.story_font_elegant, FontFamily(Font(R.font.story_elegant)), ascent = 0.95f, descent = 0.32f),
    ROUND(R.string.story_font_round, FontFamily(Font(R.font.story_round)), scale = 1.05f, ascent = 0.95f, descent = 0.28f),
    PIXEL(R.string.story_font_pixel, FontFamily(Font(R.font.story_pixel)), scale = 0.62f, ascent = 1.2f, descent = 0.14f),
    ;

    /** Gewicht: [bold] fett, sonst wie im Textstatus ([TextStoryLayout.style]) – die Grundschrift halbfett, die anderen normal. */
    fun weight(bold: Boolean): FontWeight = if (bold) FontWeight.Bold else if (this == CLASSIC) FontWeight.Medium else FontWeight.Normal
}

/** Ausrichtung der Zeilen eines Textes zueinander. */
enum class StoryAlign { LEFT, CENTER, RIGHT }

/** Schnitt eines Textes auf einem Status, für die ganze Ebene. Der Standard ist der Text auf Fotos wie bisher: Grundschrift, fett, mittig. */
data class StoryTextFormat(
    val font: StoryFont = StoryFont.CLASSIC,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val align: StoryAlign = StoryAlign.CENTER,
) {
    /** Andere Schrift gewählt: Fett ist nur die Grundschrift auf Fotos von sich aus ([boldClassic]) – die anderen sind schon kräftig genug. */
    fun with(font: StoryFont, boldClassic: Boolean): StoryTextFormat = copy(font = font, bold = font == StoryFont.CLASSIC && boldClassic)

    companion object {
        /** Text auf einer Farbfläche: wie ein Textstatus. */
        val CANVAS = StoryTextFormat(bold = false)
    }
}
