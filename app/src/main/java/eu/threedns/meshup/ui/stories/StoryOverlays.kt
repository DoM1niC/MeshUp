package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.toSize
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.ui.chat.formatted
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Text, Emoji oder Sticker auf einem Status. Position ist die Mitte relativ zum Bild (0..1), damit Vorschau
 * und fertiges Bild bzw. Video dieselbe Lage haben – egal in welcher Auflösung. Gesetzt wird in der
 * Schriftgröße [size] (Regler beim Schreiben, nur Text: ändert die Zeilenumbrüche bei gleicher
 * Zeilenbreite); [scale] (Pinch) und [rotation] (Grad, im Uhrzeigersinn) kommen als Transformation
 * darüber – sie vergrößern bzw. drehen die fertige Ebene als Ganzes. [format]: Schrift, Schnitt und Ausrichtung;
 * [highlight]: Effekt wie Umrandung, Kasten oder Neon (nur Text; ohne Angabe keiner, wie bisher). [sticker]: ID eines Stickers
 * aus der eigenen Sammlung statt Text – sein Bild hält der Editor ([drawStoryOverlays]).
 *
 * [canvas]: Text auf einer Farbfläche statt auf einem Foto. Er verhält sich wie ein Textstatus: Größe nach Länge ([size] ist
 * dann relativ dazu), *fett* und _kursiv_ wie in Nachrichten, Erwähnungen ([mentions]) und ohne gewählte Farbe ([color] = null)
 * eine lesbare zum Hintergrund. [StoryCanvas.shown] rechnet das für die Anzeige aus.
 */
data class StoryOverlay(
    val id: Int,
    val text: String,
    val color: Int?,
    val emoji: Boolean,
    val x: Float = 0.5f,
    val y: Float = 0.45f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val size: Float = 1f,
    val highlight: TextHighlight = TextHighlight(),
    val sticker: String? = null,
    val format: StoryTextFormat = StoryTextFormat(),
    val canvas: Boolean = false,
    val mentions: List<Mention> = emptyList(),
    /** Zeilenbreite relativ zur Bildbreite (bei Größe 1). */
    val wrap: Float = StoryOverlayStyle.TEXT_WIDTH,
) {
    /** Eine Textebene – nur die lässt sich antippen und neu schreiben. */
    val isText: Boolean get() = !emoji && sticker == null

    /** Farbe der Schrift – ohne eigene Wahl weiß. */
    val textColor: Int get() = color ?: 0xFFFFFFFF.toInt()
}

/** Pinsel beim Zeichnen; [width]: Strichbreite im Verhältnis zur eingestellten. */
enum class StoryBrush(val width: Float) {
    PEN(1f),

    /** Breit und durchscheinend. */
    MARKER(2.6f),

    /** Heller Kern, der in der gewählten Farbe leuchtet. */
    NEON(1f),

    /** Nimmt Gezeichnetes wieder weg – nie das Foto darunter. */
    ERASER(2.6f),
}

/** Pinselstrich in Bildkoordinaten (0..1); [width] relativ zur Bildbreite. */
data class StoryStroke(val color: Int, val width: Float, val points: List<Offset>, val brush: StoryBrush = StoryBrush.PEN)

object StoryOverlayStyle {
    /** Schriftgröße relativ zur Bildbreite (bei Größe 1). */
    const val TEXT_SIZE = 0.075f
    const val EMOJI_SIZE = 0.16f
    /** Längste Seite eines Stickers relativ zur Bildbreite (bei Maßstab 1). */
    const val STICKER_SIZE = 0.4f
    /** Längste Textzeile relativ zur Bildbreite (bei Größe 1). */
    const val TEXT_WIDTH = 0.86f
    const val STROKE_WIDTH = 0.012f

    /** Zeilenabstand auf einer Farbfläche, wie im Textstatus ([TextStoryLayout.style]). */
    private const val CANVAS_LINE_HEIGHT = 1.2f

    val COLORS = listOf(
        0xFFFFFFFF, 0xFF000000, 0xFFE53935, 0xFFFB8C00, 0xFFFDD835,
        0xFF43A047, 0xFF1E88E5, 0xFF8E24AA, 0xFFEC407A,
    ).map { it.toInt() }

    /** Schriftgröße in Pixeln bei Maßstab 1 für ein Bild der Breite [width]; [size] vom Regler (nur Text). */
    fun fontPx(emoji: Boolean, width: Int, size: Float = 1f): Float = if (emoji) EMOJI_SIZE * width else TEXT_SIZE * width * size

    /** Größe eines Stickers ([w]×[h] Pixel) bei Maßstab 1 auf einem Bild der Breite [width] – längste Seite [STICKER_SIZE]. */
    fun stickerSize(width: Int, w: Int, h: Int): Size {
        val scale = STICKER_SIZE * width / max(max(w, h), 1)
        return Size(w * scale, h * scale)
    }

    /** Zeilenbreite in Pixeln bei Maßstab 1 – in Vorschau und Einbrennen dieselbe Rundung. */
    fun wrapPx(width: Int, wrap: Float = TEXT_WIDTH): Int = (wrap * width).toInt().coerceAtLeast(1)

    /**
     * Schrift einer Ebene bei Schriftgröße [fontPx]: einfacher Zeilenumbruch ohne Silbentrennung, auf Fotos ohne Effekt mit
     * leichtem Schatten (weißer Text bleibt auch auf hellem Bild lesbar; auf einer Farbfläche unnötig). Bewusst ohne
     * LocalTextStyle – dort stünden Zeilenhöhe und Laufweite aus dem Theme.
     */
    fun textStyle(
        emoji: Boolean,
        color: Int,
        fontPx: Float,
        density: Density,
        highlight: TextHighlight.Kind = TextHighlight.Kind.NONE,
        format: StoryTextFormat = StoryTextFormat(),
        canvas: Boolean = false,
    ): TextStyle {
        val px = if (emoji) fontPx else fontPx * format.font.scale
        return TextStyle(
            color = Color(color),
            fontSize = with(density) { px.toSp() },
            lineHeight = if (canvas) CANVAS_LINE_HEIGHT.em else TextUnit.Unspecified,
            fontFamily = if (emoji) null else format.font.family,
            fontWeight = if (emoji) FontWeight.Bold else format.font.weight(format.bold),
            fontStyle = if (format.italic) FontStyle.Italic else FontStyle.Normal,
            textDecoration = TextDecoration.combine(
                listOfNotNull(TextDecoration.Underline.takeIf { format.underline }, TextDecoration.LineThrough.takeIf { format.strike }),
            ),
            textAlign = when (format.align) {
                StoryAlign.LEFT -> TextAlign.Left
                StoryAlign.CENTER -> TextAlign.Center
                StoryAlign.RIGHT -> TextAlign.Right
            },
            lineBreak = LineBreak.Simple,
            hyphens = Hyphens.None,
            shadow = if (!canvas && StoryHighlight.shadow(emoji, highlight)) Shadow(Color(0x66000000), Offset(0f, fontPx * 0.04f), fontPx * 0.08f) else null,
        )
    }
}

/** Eine gesetzte Text- bzw. Emoji-Ebene bei Maßstab 1: [margin] Pixel rundherum gehören dem Effekt. */
class StoryTextLayout(val text: TextLayoutResult, val overlay: StoryOverlay, val fontPx: Float) {
    val highlight: TextHighlight = StoryHighlight.of(overlay)
    val margin: Int = StoryHighlight.marginPx(highlight, fontPx)
    val width: Int get() = text.size.width + 2 * margin
    val height: Int get() = text.size.height + 2 * margin
}

/** Setzt [o] für ein Bild der Breite [width] – dasselbe Layout für die Vorschau und beim Einbrennen, nur in anderer Auflösung. */
fun layoutStoryText(measurer: TextMeasurer, density: Density, o: StoryOverlay, width: Int): StoryTextLayout {
    val fontPx = StoryOverlayStyle.fontPx(o.emoji, width, o.size)
    val text = if (o.canvas) formatted(o.text, Color.Unspecified, Color(0x33000000), links = false, compact = true) else AnnotatedString(o.text)
    val style = StoryOverlayStyle.textStyle(o.emoji, o.textColor, fontPx, density, StoryHighlight.of(o).kind, o.format, o.canvas)
    // Höhe unbegrenzt: Ein langer Text auf einem Querformat wird ganz gesetzt.
    val layout = measurer.measure(text, style, constraints = Constraints(maxWidth = StoryOverlayStyle.wrapPx(width, o.wrap)), density = density)
    return StoryTextLayout(layout, o, fontPx)
}

/** Zeichnet eine gesetzte Ebene samt Effekt, oben links bei [topLeft] (Rand für den Effekt eingerechnet). */
fun DrawScope.drawStoryText(layout: StoryTextLayout, topLeft: Offset = Offset.Zero) {
    val at = topLeft + Offset(layout.margin.toFloat(), layout.margin.toFloat())
    drawTextHighlight(layout.text, layout.highlight, layout.overlay.textColor, layout.fontPx, layout.overlay.format.font, at)
    // Schatten und Füllung ausdrücklich: Ohne Angabe behielte der Pinsel, was der Effekt davor eingestellt hat – die Umrandung malte
    // die Buchstaben mit ihrem dicken Strich zu.
    drawText(layout.text, topLeft = at, shadow = layout.text.layoutInput.style.shadow ?: Shadow.None, drawStyle = Fill)
}

/**
 * Effekt hinter dem Text ([layout], oben links bei [topLeft]): Umrandung als Strich um dieselben Buchstaben (die innere Hälfte
 * deckt der Text darüber), ein Kasten hinter jeder Zeile, Leuchten bzw. Schatten aus denselben Buchstaben. Alles deckend in einer
 * eigenen Ebene, die als Ganzes die Deckkraft bekommt – so werden Stellen, an denen sich Striche oder Kästen überlappen, nicht dunkler.
 */
fun DrawScope.drawTextHighlight(layout: TextLayoutResult, highlight: TextHighlight, textColor: Int, fontPx: Float, font: StoryFont, topLeft: Offset = Offset.Zero) {
    if (highlight.kind == TextHighlight.Kind.NONE) return
    val color = Color(StoryHighlight.color(highlight, textColor))
    val bounds = Rect(topLeft, layout.size.toSize()).inflate(StoryHighlight.marginPx(highlight, fontPx).toFloat())
    val layer = Paint().apply { alpha = StoryHighlight.alpha255(highlight.alpha) / 255f }
    drawContext.canvas.saveLayer(bounds, layer)
    when (highlight.kind) {
        TextHighlight.Kind.OUTLINE -> drawText(
            layout,
            color = color,
            topLeft = topLeft,
            shadow = Shadow.None,
            drawStyle = Stroke(width = StoryHighlight.strokePx(highlight, fontPx), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        TextHighlight.Kind.BOX -> {
            val lines = (0 until layout.lineCount).map { StoryHighlight.Line(layout.getLineLeft(it), layout.getLineRight(it), layout.getLineBaseline(it)) }
            val radius = CornerRadius(StoryHighlight.boxRadius(fontPx))
            StoryHighlight.boxes(lines, fontPx, font.ascent * font.scale, font.descent * font.scale).forEach { drawRoundRect(color, it.topLeft + topLeft, it.size, radius) }
        }
        TextHighlight.Kind.NEON -> {
            // Außen weit und weich, innen eng und kräftig – zusammen wirkt es wie eine Röhre.
            val reach = highlight.weight.glow * fontPx
            for (blur in floatArrayOf(reach, reach * 0.6f, reach * 0.3f)) drawText(layout, color = color, topLeft = topLeft, shadow = Shadow(color, Offset.Zero, blur), drawStyle = Fill)
        }
        TextHighlight.Kind.SHADOW -> {
            val depth = highlight.weight.depth * fontPx
            for (i in StoryHighlight.SHADOW_STEPS downTo 1) {
                val d = depth * i / StoryHighlight.SHADOW_STEPS
                drawText(layout, color = color, topLeft = topLeft + Offset(d, d), shadow = Shadow.None, drawStyle = Fill)
            }
        }
        TextHighlight.Kind.NONE -> Unit
    }
    drawContext.canvas.restore()
}

/** Zeichnet die Pinselstriche über die ganze Fläche. Sie liegen in einer eigenen Ebene: Der Radierer nimmt nur Striche weg. */
fun DrawScope.drawStoryStrokes(strokes: List<StoryStroke>) {
    if (strokes.isEmpty()) return
    val erases = strokes.any { it.brush == StoryBrush.ERASER }
    if (erases) drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val path = Path()
        s.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * size.width, p.y * size.height) else path.lineTo(p.x * size.width, p.y * size.height) }
        if (s.points.size == 1) path.lineTo(s.points[0].x * size.width + 0.1f, s.points[0].y * size.height)
        val color = Color(s.color)
        val width = s.width * s.brush.width * size.width
        fun line(color: Color, factor: Float = 1f, blend: BlendMode = BlendMode.SrcOver) =
            drawPath(path, color, style = Stroke(width = width * factor, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
        when (s.brush) {
            StoryBrush.PEN -> line(color)
            StoryBrush.MARKER -> line(color.copy(alpha = 0.45f))
            StoryBrush.NEON -> {
                line(color.copy(alpha = 0.12f), 3.6f)
                line(color.copy(alpha = 0.18f), 2.6f)
                line(color.copy(alpha = 0.35f), 1.8f)
                line(color, 1.15f)
                line(Color.White.copy(alpha = 0.92f), 0.55f)
            }
            StoryBrush.ERASER -> line(Color.Black, blend = BlendMode.Clear)
        }
    }
    if (erases) drawContext.canvas.restore()
}

/**
 * Zeichnet Striche, Texte, Emojis und Sticker auf die ganze Fläche – für das fertige Foto bzw. das durchsichtige Overlay über
 * einem Video. Jede Ebene wird wie in der Vorschau bei Maßstab 1 gesetzt ([layoutStoryText]) und dann um ihre Mitte gedreht und
 * vergrößert – so bricht ein großer Text an denselben Stellen um wie im Editor.
 * [stickers]: Bilder der Sticker-Ebenen nach ID (Standbild; animierte mit ihrem ersten Bild).
 */
fun DrawScope.drawStoryOverlays(measurer: TextMeasurer, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap> = emptyMap()) {
    val width = size.width.toInt()
    drawStoryStrokes(strokes)
    for (o in overlays) {
        val sticker = o.sticker?.let { stickers[it] }
        if (o.sticker != null && sticker == null) continue
        withTransform({
            translate(o.x * size.width, o.y * size.height)
            rotate(o.rotation, Offset.Zero)
            scale(o.scale, o.scale, Offset.Zero)
        }) {
            if (sticker != null) {
                val s = StoryOverlayStyle.stickerSize(width, sticker.width, sticker.height)
                val out = IntSize(s.width.roundToInt().coerceAtLeast(1), s.height.roundToInt().coerceAtLeast(1))
                translate(-s.width / 2, -s.height / 2) {
                    drawImage(sticker.asImageBitmap(), dstSize = out, filterQuality = FilterQuality.High)
                }
            } else {
                val layout = layoutStoryText(measurer, this, o, width)
                drawStoryText(layout, Offset(-layout.width / 2f, -layout.height / 2f))
            }
        }
    }
}

/** Brennt die Ebenen in [target] ein; [fonts]: Schriften der App (createFontFamilyResolver bzw. LocalFontFamilyResolver). */
private fun burn(target: Bitmap, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap>, fonts: FontFamily.Resolver) {
    // Maße hängen nur an der Bildbreite – Dichte und Schriftgröße des Geräts spielen keine Rolle.
    val density = Density(1f, 1f)
    val measurer = TextMeasurer(fonts, density, LayoutDirection.Ltr, 0)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(target.asImageBitmap()), Size(target.width.toFloat(), target.height.toFloat())) {
        drawStoryOverlays(measurer, overlays, strokes, stickers)
    }
}

/** Foto mit eingebrannten Overlays (neues Bitmap); [stickers] wie bei [drawStoryOverlays]. */
fun renderStoryImage(base: Bitmap, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap>, fonts: FontFamily.Resolver): Bitmap {
    val out = base.copy(Bitmap.Config.ARGB_8888, true)
    burn(out, overlays, strokes, stickers, fonts)
    return out
}

/** Durchsichtiges Overlay für ein Video im Seitenverhältnis [aspect] (Breite/Höhe); null = nichts zu zeichnen. */
fun renderVideoOverlay(aspect: Float, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap>, fonts: FontFamily.Resolver): Bitmap? {
    if (overlays.isEmpty() && strokes.isEmpty()) return null
    val width = if (aspect >= 1f) 1280 else 720
    val height = (width / aspect).toInt().coerceAtLeast(2)
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    burn(out, overlays, strokes, stickers, fonts)
    return out
}

/**
 * Gesten für Text-, Emoji- und Sticker-Ebenen auf der ganzen Editorfläche, wie bei Instagram und WhatsApp: Der erste Finger
 * auf einer Ebene wählt sie ([onPress]), der zweite darf irgendwo liegen – zwei Finger verschieben, vergrößern und
 * drehen sie, einer zieht sie. Liegt der erste Finger daneben, macht erst ein zweiter daraus eine Geste: auf der
 * Ebene unter ihm, sonst auf der zuletzt gewählten ([selected]); gibt es keine, passiert nichts.
 *
 * Knöpfe und Eingabefelder haben Vorrang: Den ersten Finger sieht die Geste erst nach ihnen (Hauptdurchgang). Gehört
 * die Geste einer Ebene, verbraucht sie alle Finger schon im ersten Durchgang – ein zweiter Finger auf „Senden“ löst
 * dann nichts aus. Ohne Bewegung ist es ein Antippen ([onTap], nur mit einem Finger auf einer Ebene; daneben [onTapEmpty]).
 */
suspend fun PointerInputScope.detectLayerGestures(
    hitTest: (Offset) -> Int?,
    selected: () -> Int?,
    onPress: (Int) -> Unit,
    onStart: (Int) -> Unit,
    onGesture: (LayerMotion) -> Unit,
    onEnd: () -> Unit,
    onTap: (Int) -> Unit,
    onTapEmpty: () -> Unit = {},
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val touched = hitTest(down.position)
        var target = touched
        var anchored = touched != null
        if (touched != null) {
            onPress(touched)
            down.consume()
        }
        var moved = false
        var fingers = 1
        var zoom = 1f
        var rotation = 0f
        var pan = Offset.Zero
        // Bewegung bis zur Berührungstoleranz, als ein Schritt gesammelt: Beim Überschreiten kommt sie auf einmal
        // hinzu – so bleibt die Ebene genau unter dem Finger, statt um die Toleranz hinterherzuhinken.
        var pending: LayerMotion? = null
        while (true) {
            val event = awaitPointerEvent(if (target != null) PointerEventPass.Initial else PointerEventPass.Main)
            fingers = maxOf(fingers, event.changes.count { it.pressed })
            if (target == null) {
                // Erster Finger daneben: ein zweiter, den kein Knopf genommen hat, startet die Geste.
                val second = event.changes.firstOrNull { it.changedToDown() && it.id != down.id && !it.isConsumed }
                if (second != null) {
                    target = hitTest(second.position)?.also {
                        anchored = true
                        onPress(it)
                    } ?: selected()
                }
                if (target == null) {
                    if (event.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop || it.isConsumed }) moved = true
                    if (event.changes.none { it.pressed }) break
                    continue
                }
            }
            val stepZoom = event.calculateZoom()
            val stepRotation = event.calculateRotation()
            val stepPan = event.calculatePan()
            val from = event.calculateCentroid(useCurrent = false)
            val to = event.calculateCentroid(useCurrent = true)
            val step = if (from.isSpecified && to.isSpecified) LayerMotion(from, to, stepZoom, stepRotation, anchored) else null
            if (!moved) {
                // Erst ab der Berührungstoleranz – sonst wäre jedes Antippen schon ein kleines Verschieben.
                zoom *= stepZoom
                rotation += stepRotation
                pan += stepPan
                if (step != null) pending = pending?.let { StoryLayers.chain(it, step) } ?: step
                val span = event.calculateCentroidSize(useCurrent = false)
                val slop = viewConfiguration.touchSlop
                if (abs(1 - zoom) * span > slop || abs(rotation * PI.toFloat() * span / 180f) > slop || pan.getDistance() > slop) {
                    moved = true
                    onStart(target)
                    pending?.let { onGesture(it.copy(anchored = anchored)) }
                }
            } else if (step != null && (stepZoom != 1f || stepRotation != 0f || stepPan != Offset.Zero)) {
                onGesture(step)
            }
            event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) break
        }
        val finished = target
        if (finished == null) {
            if (!moved && fingers == 1) onTapEmpty()
            return@awaitEachGesture
        }
        if (moved) onEnd() else if (touched != null && fingers == 1) onTap(finished)
    }
}
