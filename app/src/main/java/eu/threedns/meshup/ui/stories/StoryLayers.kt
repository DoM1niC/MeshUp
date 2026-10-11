package eu.threedns.meshup.ui.stories

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ein Schritt einer Ebenen-Geste: Schwerpunkt der Finger vorher ([from]) und jetzt ([to]), Abstand mal [zoom],
 * Winkel plus [rotation] Grad; [anchored]: ein Finger liegt auf der Ebene (siehe [StoryLayers.transform]).
 */
data class LayerMotion(val from: Offset, val to: Offset, val zoom: Float, val rotation: Float, val anchored: Boolean)

/**
 * Geometrie der Text-, Emoji- und Sticker-Ebenen im Status-Editor, ohne Android – für Tests. „Bildschirm“ heißt hier: Pixel der
 * ganzen Editorfläche, auf der die Geste liegt; „Bild“: 0..1 relativ zum Foto bzw. Video wie in [StoryOverlay].
 *
 * Eine Ebene wird ungedreht bei Maßstab 1 gesetzt (Schrift und Zeilenbreite relativ zur Bildbreite), Lage, Größe und
 * Drehung kommen als Transformation darüber – in der Vorschau wie beim Einbrennen ([drawStoryOverlays]). So bleiben
 * die Zeilenumbrüche beim Zoomen gleich, und die Vorschau ist das Ergebnis.
 */
object StoryLayers {
    /** Grenzen der Vergrößerung einer Ebene. */
    const val MIN_SCALE = 0.3f
    const val MAX_SCALE = 6f

    /** Winkel rastet bei Vielfachen von 90° ein, bis so viel Grad daneben. */
    const val SNAP_DEGREES = 5f

    /** Schriftgröße vom Regler beim Schreiben ([StoryOverlay.size]): kleinste und größte, logarithmisch dazwischen. */
    const val SIZE_MIN = 0.5f
    const val SIZE_MAX = 3f

    /** Wo das Bild auf der Editorfläche liegt (Pixel). */
    data class Frame(val left: Float, val top: Float, val width: Float, val height: Float) {
        /** Bildschirm → Bild (0..1, außerhalb des Bildes darüber hinaus). */
        fun toImage(p: Offset) = Offset((p.x - left) / width, (p.y - top) / height)

        /** Bild (0..1) → Bildschirm. */
        fun toScreen(x: Float, y: Float) = Offset(left + x * width, top + y * height)
    }

    /** Dreht [v] um [degrees] im Uhrzeigersinn auf dem Bildschirm (y zeigt nach unten) – wie graphicsLayer und Canvas.rotate. */
    fun rotate(v: Offset, degrees: Float): Offset {
        val r = degrees * PI.toFloat() / 180f
        val c = cos(r)
        val s = sin(r)
        return Offset(v.x * c - v.y * s, v.x * s + v.y * c)
    }

    /**
     * Liegt [p] auf der Ebene [o]? [size] ist ihre ungedrehte Größe bei Maßstab 1 in Bildschirmpixeln. Kleine Ebenen
     * (ein Emoji, ein kurzes Wort) zählen mindestens als [minTouch] × [minTouch] – gedreht mit der Ebene.
     */
    fun hits(o: StoryOverlay, size: Size, frame: Frame, p: Offset, minTouch: Float): Boolean {
        val local = rotate(p - frame.toScreen(o.x, o.y), -o.rotation)
        return abs(local.x) <= max(size.width * o.scale, minTouch) / 2 && abs(local.y) <= max(size.height * o.scale, minTouch) / 2
    }

    /** Oberste Ebene unter [p] – [overlays] ist von hinten nach vorn geordnet; Ebenen ohne gemessene Größe zählen nicht. */
    fun hitTest(overlays: List<StoryOverlay>, sizes: Map<Int, Size>, frame: Frame, p: Offset, minTouch: Float): StoryOverlay? =
        overlays.lastOrNull { o -> sizes[o.id]?.let { hits(o, it, frame, p, minTouch) } == true }

    /**
     * Ein Schritt der Geste: Der Schwerpunkt der Finger wandert von [from] nach [to], ihr Abstand ändert sich um den
     * Faktor [zoom], ihr Winkel um [rotation] Grad. [anchored]: Ein Finger liegt auf der Ebene – sie hängt dann an den
     * Fingern wie ein Foto in der Galerie (der Punkt unter dem Finger bleibt dort, auch wenn der zweite weit daneben
     * liegt). Sonst (die gewählte Ebene, beide Finger daneben) dreht und wächst sie um ihre eigene Mitte und wandert mit
     * dem Schwerpunkt. Größe in [MIN_SCALE]..[MAX_SCALE], die Mitte bleibt im Bild.
     */
    fun transform(o: StoryOverlay, frame: Frame, from: Offset, to: Offset, zoom: Float, rotation: Float, anchored: Boolean): StoryOverlay {
        val scale = (o.scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        // An den Grenzen wächst die Ebene nicht mehr mit – dann auch ihre Mitte nicht.
        val applied = scale / o.scale
        val center = frame.toScreen(o.x, o.y)
        val moved = if (anchored) to + rotate(center - from, rotation) * applied else center + (to - from)
        val image = frame.toImage(moved)
        return o.copy(x = image.x.coerceIn(0f, 1f), y = image.y.coerceIn(0f, 1f), scale = scale, rotation = o.rotation + rotation)
    }

    /**
     * Zwei Schritte einer Geste als einer: erst [first], dann [second]. Ein Schritt bildet p auf
     * to + zoom · R(rotation) · (p − from) ab; hintereinander ist das wieder einer – mit dem Ausgangspunkt des ersten,
     * dem Produkt der Faktoren und der Summe der Winkel.
     */
    fun chain(first: LayerMotion, second: LayerMotion): LayerMotion = LayerMotion(
        from = first.from,
        to = second.to + rotate(first.to - second.from, second.rotation) * second.zoom,
        zoom = first.zoom * second.zoom,
        rotation = first.rotation + second.rotation,
        anchored = second.anchored,
    )

    /** Ergebnis des Einrastens: die Ebene und was gerade eingerastet ist (Hilfslinie senkrecht bzw. waagerecht, Winkel). */
    data class Snapped(val overlay: StoryOverlay, val centerX: Boolean, val centerY: Boolean, val angle: Boolean)

    /**
     * Leichtes Einrasten wie bei Instagram: in der Mitte (bis [distance] Bildschirmpixel daneben, je Richtung) und bei
     * Vielfachen von 90° (bis [SNAP_DEGREES] daneben). [raw] ist die Lage ohne Einrasten – die Geste rechnet damit
     * weiter, so löst sich die Ebene wieder, sobald man weiterzieht oder weiterdreht.
     */
    fun snap(raw: StoryOverlay, frame: Frame, distance: Float): Snapped {
        val centerX = abs((raw.x - 0.5f) * frame.width) <= distance
        val centerY = abs((raw.y - 0.5f) * frame.height) <= distance
        val turn = (raw.rotation / 90f).roundToInt() * 90f
        val angle = abs(raw.rotation - turn) <= SNAP_DEGREES
        return Snapped(
            raw.copy(x = if (centerX) 0.5f else raw.x, y = if (centerY) 0.5f else raw.y, rotation = if (angle) turn else raw.rotation),
            centerX,
            centerY,
            angle,
        )
    }

    /** Mitte der Ebene über dem Papierkorb (unten in der Mitte des Bildes)? Dort losgelassen, ist sie weg. */
    fun overTrash(o: StoryOverlay): Boolean = o.y > 0.86f && abs(o.x - 0.5f) < 0.18f

    /** Stellung des Reglers (0 unten … 1 oben) → Schriftgröße, logarithmisch: gleiche Wege, gleiche Faktoren. */
    fun sliderSize(fraction: Float): Float = SIZE_MIN * (SIZE_MAX / SIZE_MIN).pow(fraction.coerceIn(0f, 1f))

    /** Schriftgröße → Stellung des Reglers; außerhalb seines Bereichs am Rand. */
    fun sliderFraction(size: Float): Float =
        if (size <= SIZE_MIN) 0f else (ln(size / SIZE_MIN) / ln(SIZE_MAX / SIZE_MIN)).coerceIn(0f, 1f)
}
