package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged

/**
 * Text oder Emoji auf einem Status. Position ist die Mitte relativ zum Bild (0..1), damit Vorschau
 * und fertiges Bild bzw. Video dieselbe Lage haben – egal in welcher Auflösung.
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
)

/** Pinselstrich in Bildkoordinaten (0..1); [width] relativ zur Bildbreite. */
data class StoryStroke(val color: Int, val width: Float, val points: List<Offset>)

object StoryOverlayStyle {
    /** Schriftgröße relativ zur Bildbreite (bei Größe 1). */
    const val TEXT_SIZE = 0.075f
    const val EMOJI_SIZE = 0.16f
    /** Längste Textzeile relativ zur Bildbreite. */
    const val TEXT_WIDTH = 0.86f
    const val STROKE_WIDTH = 0.012f

    val COLORS = listOf(
        0xFFFFFFFF, 0xFF000000, 0xFFE53935, 0xFFFB8C00, 0xFFFDD835,
        0xFF43A047, 0xFF1E88E5, 0xFF8E24AA, 0xFFEC407A,
    ).map { it.toInt() }
}

/**
 * Zeichnet Striche, Texte und Emojis in [canvas] der Größe [width]×[height] – für das fertige
 * Foto bzw. das durchsichtige Overlay über einem Video.
 */
fun drawStoryOverlays(canvas: Canvas, width: Int, height: Int, overlays: List<StoryOverlay>, strokes: List<StoryStroke>) {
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
    for (o in overlays) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = o.color
            textSize = (if (o.emoji) StoryOverlayStyle.EMOJI_SIZE else StoryOverlayStyle.TEXT_SIZE) * width * o.scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            // Leichter Schatten, damit weißer Text auch auf hellem Bild lesbar bleibt.
            if (!o.emoji) setShadowLayer(textSize * 0.08f, 0f, textSize * 0.04f, 0x66000000)
        }
        val maxWidth = (StoryOverlayStyle.TEXT_WIDTH * width * maxOf(1f, o.scale)).toInt().coerceAtLeast(1)
        val textWidth = o.text.lines().maxOf { paint.measureText(it) }.toInt().coerceIn(1, maxWidth)
        val layout = StaticLayout.Builder.obtain(o.text, 0, o.text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(o.x * width, o.y * height)
        canvas.rotate(o.rotation)
        canvas.translate(-layout.width / 2f, -layout.height / 2f)
        layout.draw(canvas)
        canvas.restore()
    }
}

/** Foto mit eingebrannten Overlays (neues Bitmap). */
fun renderStoryImage(base: Bitmap, overlays: List<StoryOverlay>, strokes: List<StoryStroke>): Bitmap {
    val out = base.copy(Bitmap.Config.ARGB_8888, true)
    drawStoryOverlays(Canvas(out), out.width, out.height, overlays, strokes)
    return out
}

/** Durchsichtiges Overlay für ein Video im Seitenverhältnis [aspect] (Breite/Höhe); null = nichts zu zeichnen. */
fun renderVideoOverlay(aspect: Float, overlays: List<StoryOverlay>, strokes: List<StoryStroke>): Bitmap? {
    if (overlays.isEmpty() && strokes.isEmpty()) return null
    val width = if (aspect >= 1f) 1280 else 720
    val height = (width / aspect).toInt().coerceAtLeast(2)
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    drawStoryOverlays(Canvas(out), width, height, overlays, strokes)
    return out
}

/**
 * Wie detectTransformGestures (verschieben, zoomen, drehen), aber mit Ende – zum Löschen per
 * Ziehen auf den Papierkorb.
 */
suspend fun PointerInputScope.detectOverlayGestures(
    onStart: () -> Unit,
    onGesture: (pan: Offset, zoom: Float, rotation: Float) -> Unit,
    onEnd: () -> Unit,
    onTap: () -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var moved = false
        onStart()
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.any { it.pressed }
            if (!pressed) break
            val zoom = event.calculateZoom()
            val rotation = event.calculateRotation()
            val pan = event.calculatePan()
            if (pan != Offset.Zero || zoom != 1f || rotation != 0f) {
                if (!moved && pan.getDistance() < viewConfiguration.touchSlop / 2 && zoom == 1f && rotation == 0f) continue
                moved = true
                onGesture(pan, zoom, rotation)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
        if (moved) onEnd() else onTap()
    }
}
