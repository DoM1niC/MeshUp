package eu.threedns.meshup.desktop

import androidx.compose.ui.geometry.Offset
import eu.threedns.meshup.ui.stories.StoryHighlight
import eu.threedns.meshup.ui.stories.StoryLayers
import eu.threedns.meshup.ui.stories.StoryOverlay
import eu.threedns.meshup.ui.stories.StoryOverlayStyle
import eu.threedns.meshup.ui.stories.StoryStroke
import eu.threedns.meshup.ui.stories.TextHighlight
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stufe 40: Text, Emojis, Sticker und Zeichnungen auf einem Foto- bzw. Video-Status vom Computer – wie im Status-Editor der
 * App (ui.stories.StoryEditorScreen). Der Computer zeigt die Ebenen mit denselben Maßen wie die App ([StoryOverlayStyle],
 * desktop/src/renderer/storylayers.js) und schickt sie mit „storyPost“; das Handy brennt sie genau wie der Editor ein
 * (Foto: [eu.threedns.meshup.ui.stories.renderStoryImage], Video: Overlay aus
 * [eu.threedns.meshup.ui.stories.renderVideoOverlay] beim Umwandeln). Ohne Android, damit es sich testen lässt.
 *
 * „storyPost“ nimmt dazu (beide optional, ältere Computer schicken nichts – dann wie bisher):
 *  - `overlays` = Ebenen von hinten nach vorn: `{kind: "text"|"emoji"|"sticker", text?, sticker?, color, x, y, scale,
 *    rotation, size, highlight?}` – `x`/`y` die Mitte relativ zum fertigen Bild (0..1), `scale` Vergrößerung, `rotation`
 *    Grad im Uhrzeigersinn, `size` Schriftgröße vom Regler (nur Text), `color` ARGB als Zahl (mit oder ohne Vorzeichen),
 *    `highlight` = `{kind: "none"|"outline"|"box", color?, alpha?, weight?: "thin"|"medium"|"thick"}` wie [TextHighlight]
 *    (ohne `color`: automatisch im Kontrast zur Schrift). `sticker` ist die ID aus der eigenen Sammlung des Handys
 *    („stickers“, Stufe 35) – fehlt der Sticker dort, fällt die Ebene beim Einbrennen weg.
 *  - `strokes` = Pinselstriche `{color, width, points: [[x, y], …]}` – `width` relativ zur Bildbreite, Punkte 0..1.
 *
 * Gelesen wird nachsichtig ([parse]): Unbekannte Arten, Ebenen ohne Text bzw. Sticker und Striche ohne Punkte fallen weg,
 * Zahlen außerhalb der Grenzen werden auf sie gesetzt, mehr als [MAX_LAYERS] Ebenen, [MAX_STROKES] Striche bzw.
 * [MAX_POINTS] Punkte je Strich werden abgeschnitten, Text auf [MAX_TEXT] Zeichen gekürzt. Ein Feld, das keine Liste ist,
 * gilt als nicht da.
 */
internal object DesktopStoryOverlays {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js Funktion `storyEditor`). */
    const val API = 40

    const val OVERLAYS = "overlays"
    const val STROKES = "strokes"

    /** Grenzen einer Anfrage. */
    const val MAX_LAYERS = 40
    const val MAX_TEXT = 700
    const val MAX_STROKES = 200
    const val MAX_POINTS = 2000

    /** Längste Sticker-ID (SHA-256 als Hex hat 64 Zeichen; Luft für andere Formen). */
    const val MAX_STICKER_ID = 128

    /** Strichbreite relativ zur Bildbreite: dünnste und dickste. */
    const val STROKE_MIN = 0.002f
    const val STROKE_MAX = 0.1f

    private const val OPAQUE = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Gelesene Ebenen und Striche; [stickers] = IDs der Sticker-Ebenen (ohne Doppelte, in Reihenfolge). */
    data class Layers(val overlays: List<StoryOverlay>, val strokes: List<StoryStroke>) {
        val isEmpty: Boolean get() = overlays.isEmpty() && strokes.isEmpty()
        val stickers: List<String> get() = overlays.mapNotNull { it.sticker }.distinct()
    }

    val NONE = Layers(emptyList(), emptyList())

    /** `overlays` und `strokes` aus „storyPost“ – nachsichtig, siehe oben. */
    fun parse(request: JsonObject): Layers {
        val overlays = (request[OVERLAYS] as? JsonArray).orEmpty()
            .asSequence()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { overlay(it) }
            .take(MAX_LAYERS)
            .mapIndexed { i, o -> o.copy(id = i + 1) }
            .toList()
        val strokes = (request[STROKES] as? JsonArray).orEmpty()
            .asSequence()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { stroke(it) }
            .take(MAX_STROKES)
            .toList()
        return if (overlays.isEmpty() && strokes.isEmpty()) NONE else Layers(overlays, strokes)
    }

    /** Eine Ebene; null = unbekannte Art bzw. ohne Inhalt. */
    private fun overlay(o: JsonObject): StoryOverlay? {
        val x = number(o["x"])?.coerceIn(0.0, 1.0)?.toFloat() ?: 0.5f
        val y = number(o["y"])?.coerceIn(0.0, 1.0)?.toFloat() ?: 0.5f
        val scale = number(o["scale"])?.toFloat()?.takeIf { it > 0f }?.coerceIn(StoryLayers.MIN_SCALE, StoryLayers.MAX_SCALE) ?: 1f
        val rotation = number(o["rotation"])?.let { (it % 360.0).toFloat() } ?: 0f
        return when (string(o["kind"])) {
            "text" -> {
                val text = text(o["text"], MAX_TEXT) ?: return null
                val color = color(o["color"])?.let { it or OPAQUE } ?: WHITE
                val size = number(o["size"])?.toFloat()?.coerceIn(StoryLayers.SIZE_MIN, StoryLayers.SIZE_MAX) ?: 1f
                StoryOverlay(0, text, color, emoji = false, x = x, y = y, scale = scale, rotation = rotation, size = size, highlight = highlight(o["highlight"]))
            }
            // Emojis wie in der App: weiß gesetzt (die Farbe hat das Emoji selbst), ohne Größe und Hervorhebung.
            "emoji" -> StoryOverlay(0, text(o["text"], MAX_TEXT) ?: return null, WHITE, emoji = true, x = x, y = y, scale = scale, rotation = rotation)
            "sticker" -> {
                val id = string(o["sticker"])?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_STICKER_ID } ?: return null
                StoryOverlay(0, "", WHITE, emoji = false, x = x, y = y, scale = scale, rotation = rotation, sticker = id)
            }
            else -> null
        }
    }

    /** Hervorhebung eines Textes; ohne bzw. unbekannt: keine (wie bisher, Text mit Schatten). */
    private fun highlight(e: JsonElement?): TextHighlight {
        val o = e as? JsonObject ?: return TextHighlight()
        val kind = when (string(o["kind"])) {
            "outline" -> TextHighlight.Kind.OUTLINE
            "box" -> TextHighlight.Kind.BOX
            else -> return TextHighlight()
        }
        val weight = when (string(o["weight"])) {
            "thin" -> TextHighlight.Weight.THIN
            "thick" -> TextHighlight.Weight.THICK
            else -> TextHighlight.Weight.MEDIUM
        }
        val alpha = number(o["alpha"])?.toFloat()?.let { StoryHighlight.snapAlpha(it) } ?: StoryHighlight.defaultAlpha(kind)
        return TextHighlight(kind, color(o["color"])?.let { it or OPAQUE }, alpha, weight)
    }

    /** Ein Pinselstrich; null ohne gültige Punkte. */
    private fun stroke(o: JsonObject): StoryStroke? {
        val points = (o["points"] as? JsonArray).orEmpty()
            .asSequence()
            .mapNotNull { p ->
                val xy = p as? JsonArray ?: return@mapNotNull null
                if (xy.size < 2) return@mapNotNull null
                val px = number(xy[0]) ?: return@mapNotNull null
                val py = number(xy[1]) ?: return@mapNotNull null
                Offset(px.coerceIn(0.0, 1.0).toFloat(), py.coerceIn(0.0, 1.0).toFloat())
            }
            .take(MAX_POINTS)
            .toList()
        if (points.isEmpty()) return null
        val width = number(o["width"])?.toFloat()?.takeIf { it > 0f }?.coerceIn(STROKE_MIN, STROKE_MAX) ?: StoryOverlayStyle.STROKE_WIDTH
        val color = color(o["color"])?.let { it or OPAQUE } ?: StoryOverlayStyle.COLORS[2]
        return StoryStroke(color, width, points)
    }

    /** Endliche Zahl (kein Text, kein Wahrheitswert); sonst null. */
    private fun number(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun string(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** ARGB als Zahl – mit Vorzeichen (wie Kotlin-Int) oder ohne (0xFFFFFFFF); anderes: null. */
    private fun color(e: JsonElement?): Int? {
        val v = number(e) ?: return null
        if (v < Int.MIN_VALUE.toDouble() || v > 0xFFFFFFFFL.toDouble()) return null
        return v.toLong().toInt()
    }

    /** Text ohne Leerraum außen, höchstens [max] Zeichen (kein halbes Zeichenpaar am Ende); leer: null. */
    private fun text(e: JsonElement?, max: Int): String? {
        val text = string(e)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (text.length <= max) return text
        val cut = if (Character.isHighSurrogate(text[max - 1])) max - 1 else max
        return text.substring(0, cut).trimEnd().takeIf { it.isNotEmpty() }
    }
}
