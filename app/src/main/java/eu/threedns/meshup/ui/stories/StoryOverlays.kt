package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/**
 * Text, Emoji oder Sticker auf einem Status. Position ist die Mitte relativ zum Bild (0..1), damit Vorschau
 * und fertiges Bild bzw. Video dieselbe Lage haben – egal in welcher Auflösung. Gesetzt wird in der
 * Schriftgröße [size] (Regler beim Schreiben, nur Text: ändert die Zeilenumbrüche bei gleicher
 * Zeilenbreite); [scale] (Pinch) und [rotation] (Grad, im Uhrzeigersinn) kommen als Transformation
 * darüber – sie vergrößern bzw. drehen die fertige Ebene als Ganzes. [highlight]: Umrandung bzw.
 * Kasten hinter dem Text (nur Text; ohne Angabe keine, wie bisher). [sticker]: ID eines Stickers aus
 * der eigenen Sammlung statt Text – sein Bild hält der Editor ([drawStoryOverlays]).
 */
data class StoryOverlay(
    val id: Int,
    val text: String,
    val color: Int,
    val emoji: Boolean,
    val x: Float = 0.5f,
    val y: Float = 0.45f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val size: Float = 1f,
    val highlight: TextHighlight = TextHighlight(),
    val sticker: String? = null,
) {
    /** Eine Textebene – nur die lässt sich antippen und neu schreiben. */
    val isText: Boolean get() = !emoji && sticker == null
}

/** Pinselstrich in Bildkoordinaten (0..1); [width] relativ zur Bildbreite. */
data class StoryStroke(val color: Int, val width: Float, val points: List<Offset>)

object StoryOverlayStyle {
    /** Schriftgröße relativ zur Bildbreite (bei Größe 1). */
    const val TEXT_SIZE = 0.075f
    const val EMOJI_SIZE = 0.16f
    /** Längste Seite eines Stickers relativ zur Bildbreite (bei Maßstab 1). */
    const val STICKER_SIZE = 0.4f
    /** Längste Textzeile relativ zur Bildbreite (bei Größe 1). */
    const val TEXT_WIDTH = 0.86f
    const val STROKE_WIDTH = 0.012f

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
    fun wrapPx(width: Int): Int = (TEXT_WIDTH * width).toInt().coerceAtLeast(1)

    /**
     * Schrift einer Ebene in der Vorschau, genau wie in [drawStoryOverlays]: fett, mittig, einfacher Zeilenumbruch
     * ohne Silbentrennung, Text ohne Hervorhebung ([highlight]) mit leichtem Schatten. Bewusst ohne LocalTextStyle
     * (dort stünden Zeilenhöhe und Laufweite aus dem Theme, die das Einbrennen nicht kennt).
     */
    fun textStyle(
        emoji: Boolean,
        color: Int,
        fontPx: Float,
        density: Density,
        highlight: TextHighlight.Kind = TextHighlight.Kind.NONE,
    ): TextStyle = TextStyle(
        color = Color(color),
        fontSize = with(density) { fontPx.toSp() },
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        lineBreak = LineBreak.Simple,
        hyphens = Hyphens.None,
        shadow = if (StoryHighlight.shadow(emoji, highlight)) Shadow(Color(0x66000000), Offset(0f, fontPx * 0.04f), fontPx * 0.08f) else null,
    )
}

/**
 * Hervorhebung hinter dem Text der Vorschau ([layout], oben links bei [topLeft]) – genau wie beim Einbrennen in
 * [drawStoryOverlays]: Umrandung als Strich um dieselben Buchstaben (die innere Hälfte deckt der Text darüber) bzw. ein
 * Kasten hinter jeder Zeile. Beides deckend in einer eigenen Ebene, die als Ganzes die Deckkraft bekommt – so werden
 * Stellen, an denen sich Striche oder Kästen überlappen, nicht dunkler.
 */
fun DrawScope.drawTextHighlight(layout: TextLayoutResult, highlight: TextHighlight, textColor: Int, fontPx: Float, topLeft: Offset = Offset.Zero) {
    if (highlight.kind == TextHighlight.Kind.NONE) return
    val color = Color(StoryHighlight.color(highlight, textColor))
    val bounds = Rect(topLeft, layout.size.toSize()).inflate(StoryHighlight.marginPx(highlight, fontPx).toFloat())
    val layer = androidx.compose.ui.graphics.Paint().apply { alpha = StoryHighlight.alpha255(highlight.alpha) / 255f }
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
            StoryHighlight.boxes(lines, fontPx).forEach { drawRoundRect(color, it.topLeft + topLeft, it.size, radius) }
        }
        TextHighlight.Kind.NONE -> Unit
    }
    drawContext.canvas.restore()
}

/** Hervorhebung beim Einbrennen, wie [drawTextHighlight] in der Vorschau – [layout] liegt oben links bei (0, 0). */
private fun drawTextHighlight(canvas: Canvas, layout: StaticLayout, paint: TextPaint, highlight: TextHighlight, textColor: Int, fontPx: Float) {
    if (highlight.kind == TextHighlight.Kind.NONE) return
    val color = StoryHighlight.color(highlight, textColor)
    val margin = StoryHighlight.marginPx(highlight, fontPx).toFloat()
    canvas.saveLayerAlpha(-margin, -margin, layout.width + margin, layout.height + margin, StoryHighlight.alpha255(highlight.alpha))
    when (highlight.kind) {
        TextHighlight.Kind.OUTLINE -> {
            // Dasselbe Layout noch einmal als Strich: gleiche Umbrüche, gleiche Lage. Layout.draw liest den Paint erst jetzt.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = StoryHighlight.strokePx(highlight, fontPx)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = color
            layout.draw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = textColor
        }
        TextHighlight.Kind.BOX -> {
            val lines = (0 until layout.lineCount).map { StoryHighlight.Line(layout.getLineLeft(it), layout.getLineRight(it), layout.getLineBaseline(it).toFloat()) }
            val radius = StoryHighlight.boxRadius(fontPx)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            StoryHighlight.boxes(lines, fontPx).forEach { canvas.drawRoundRect(it.left, it.top, it.right, it.bottom, radius, radius, fill) }
        }
        TextHighlight.Kind.NONE -> Unit
    }
    canvas.restore()
}

/**
 * Zeichnet Striche, Texte, Emojis und Sticker in [canvas] der Größe [width]×[height] – für das fertige
 * Foto bzw. das durchsichtige Overlay über einem Video. Jede Ebene wird wie in der Vorschau bei
 * Maßstab 1 gesetzt (Zeilen bis [StoryOverlayStyle.TEXT_WIDTH], Schrift nach [StoryOverlay.size])
 * und dann um ihre Mitte gedreht und vergrößert – so bricht ein großer Text an denselben Stellen
 * um wie im Editor. Die Hervorhebung ([StoryOverlay.highlight]) liegt darunter und dreht sich mit.
 * [stickers]: Bilder der Sticker-Ebenen nach ID (Standbild; animierte mit ihrem ersten Bild).
 */
fun drawStoryOverlays(
    canvas: Canvas,
    width: Int,
    height: Int,
    overlays: List<StoryOverlay>,
    strokes: List<StoryStroke>,
    stickers: Map<String, Bitmap> = emptyMap(),
) {
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        stroke.color = s.color
        stroke.strokeWidth = s.width * width
        val path = Path()
        s.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * width, p.y * height) else path.lineTo(p.x * width, p.y * height) }
        if (s.points.size == 1) path.lineTo(s.points[0].x * width + 0.1f, s.points[0].y * height)
        canvas.drawPath(path, stroke)
    }
    val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    for (o in overlays) {
        if (o.sticker != null) {
            val bitmap = stickers[o.sticker] ?: continue
            val size = StoryOverlayStyle.stickerSize(width, bitmap.width, bitmap.height)
            canvas.save()
            canvas.translate(o.x * width, o.y * height)
            canvas.rotate(o.rotation)
            canvas.scale(o.scale, o.scale)
            canvas.drawBitmap(bitmap, null, RectF(-size.width / 2, -size.height / 2, size.width / 2, size.height / 2), image)
            canvas.restore()
            continue
        }
        val highlight = StoryHighlight.of(o)
        val fontPx = StoryOverlayStyle.fontPx(o.emoji, width, o.size)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = o.color
            textSize = fontPx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            // Leichter Schatten, damit weißer Text auch auf hellem Bild lesbar bleibt (mit Hervorhebung nicht nötig).
            if (StoryHighlight.shadow(o.emoji, highlight.kind)) setShadowLayer(textSize * 0.08f, 0f, textSize * 0.04f, 0x66000000)
        }
        val wrap = StoryOverlayStyle.wrapPx(width)
        // Wie Compose-Text: Zeilenhöhe auch aus Ersatzschriften (Emojis), einfacher Umbruch, keine Silbentrennung.
        val layout = StaticLayout.Builder.obtain(o.text, 0, o.text.length, paint, wrap)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        canvas.save()
        canvas.translate(o.x * width, o.y * height)
        canvas.rotate(o.rotation)
        canvas.scale(o.scale, o.scale)
        // Jede Zeile steht mittig in der vollen Zeilenbreite – also mittig unter der Position.
        canvas.translate(-wrap / 2f, -layout.height / 2f)
        drawTextHighlight(canvas, layout, paint, highlight, o.color, fontPx)
        layout.draw(canvas)
        canvas.restore()
    }
}

/** Foto mit eingebrannten Overlays (neues Bitmap); [stickers] wie bei [drawStoryOverlays]. */
fun renderStoryImage(base: Bitmap, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap> = emptyMap()): Bitmap {
    val out = base.copy(Bitmap.Config.ARGB_8888, true)
    drawStoryOverlays(Canvas(out), out.width, out.height, overlays, strokes, stickers)
    return out
}

/** Durchsichtiges Overlay für ein Video im Seitenverhältnis [aspect] (Breite/Höhe); null = nichts zu zeichnen. */
fun renderVideoOverlay(aspect: Float, overlays: List<StoryOverlay>, strokes: List<StoryStroke>, stickers: Map<String, Bitmap> = emptyMap()): Bitmap? {
    if (overlays.isEmpty() && strokes.isEmpty()) return null
    val width = if (aspect >= 1f) 1280 else 720
    val height = (width / aspect).toInt().coerceAtLeast(2)
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    drawStoryOverlays(Canvas(out), width, height, overlays, strokes, stickers)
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
 * dann nichts aus. Ohne Bewegung ist es ein Antippen ([onTap], nur mit einem Finger auf einer Ebene).
 */
suspend fun PointerInputScope.detectLayerGestures(
    hitTest: (Offset) -> Int?,
    selected: () -> Int?,
    onPress: (Int) -> Unit,
    onStart: (Int) -> Unit,
    onGesture: (LayerMotion) -> Unit,
    onEnd: () -> Unit,
    onTap: (Int) -> Unit,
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
        val finished = target ?: return@awaitEachGesture
        if (moved) onEnd() else if (touched != null && fingers == 1) onTap(finished)
    }
}
