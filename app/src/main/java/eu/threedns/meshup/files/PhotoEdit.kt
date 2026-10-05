package eu.threedns.meshup.files

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ausschnitt eines Fotos in Bruchteilen (0..1) der Fläche, wie sie gerade gedreht dasteht: links, oben, rechts, unten.
 * In Bruchteilen statt Pixeln, weil der Editor eine verkleinerte Vorschau zeigt, gerechnet aber das größere Bild wird.
 * Ohne Android – prüfbar.
 */
data class CropBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2
    val centerY: Float get() = (top + bottom) / 2

    /** Um [dx], [dy] verschoben, ohne über den Rand zu gehen. */
    fun moved(dx: Float, dy: Float): CropBox {
        val x = (left + dx).coerceIn(0f, max(0f, 1f - width))
        val y = (top + dy).coerceIn(0f, max(0f, 1f - height))
        return CropBox(x, y, x + width, y + height)
    }

    /**
     * An [handle] um [dx], [dy] gezogen (Bruchteile). Kleiner als [minWidth] × [minHeight] wird der Ausschnitt nicht, über den
     * Rand geht er nicht. [ratio] = festes Seitenverhältnis in Bruchteilen (Breite / Höhe, siehe [CropAspect.ratioIn]);
     * dann zählen nur die Ecken, die gegenüberliegende bleibt stehen.
     */
    fun resized(handle: CropHandle, dx: Float, dy: Float, minWidth: Float, minHeight: Float, ratio: Float? = null): CropBox {
        if (handle == CropHandle.MOVE) return moved(dx, dy)
        if (ratio != null) return resizedLocked(handle, dx, dy, minWidth, minHeight, ratio)
        var l = left
        var t = top
        var r = right
        var b = bottom
        // Grenzen nie verkehrt herum (coerceIn wirft sonst) – etwa wenn der Ausschnitt schon kleiner als das Minimum ist.
        if (handle.left) l = (l + dx).coerceIn(0f, max(0f, r - minWidth))
        if (handle.right) r = (r + dx).coerceIn(min(1f, l + minWidth), 1f)
        if (handle.top) t = (t + dy).coerceIn(0f, max(0f, b - minHeight))
        if (handle.bottom) b = (b + dy).coerceIn(min(1f, t + minHeight), 1f)
        return CropBox(l, t, r, b)
    }

    private fun resizedLocked(handle: CropHandle, dx: Float, dy: Float, minWidth: Float, minHeight: Float, ratio: Float): CropBox {
        if (!handle.corner) return this
        // Die gegenüberliegende Ecke bleibt; die gezogene folgt dem Finger, soweit das Verhältnis es zulässt.
        val anchorX = if (handle.left) right else left
        val anchorY = if (handle.top) bottom else top
        val x = (if (handle.left) left else right) + dx
        val y = (if (handle.top) top else bottom) + dy
        var w = max(0f, if (handle.left) anchorX - x else x - anchorX)
        var h = max(0f, if (handle.top) anchorY - y else y - anchorY)
        if (w / ratio < h) h = w / ratio else w = h * ratio
        if (w < minWidth) {
            w = minWidth
            h = w / ratio
        }
        if (h < minHeight) {
            h = minHeight
            w = h * ratio
        }
        val maxW = if (handle.left) anchorX else 1f - anchorX
        val maxH = if (handle.top) anchorY else 1f - anchorY
        if (w > maxW) {
            w = maxW
            h = w / ratio
        }
        if (h > maxH) {
            h = maxH
            w = h * ratio
        }
        val l = if (handle.left) anchorX - w else anchorX
        val t = if (handle.top) anchorY - h else anchorY
        return CropBox(l, t, l + w, t + h)
    }

    /** Größter Ausschnitt mit [ratio] (Bruchteile, Breite / Höhe) um die bisherige Mitte, ganz im Bild. */
    fun withRatio(ratio: Float): CropBox {
        val w = min(1f, ratio)
        val h = w / ratio
        val l = (centerX - w / 2).coerceIn(0f, max(0f, 1f - w))
        val t = (centerY - h / 2).coerceIn(0f, max(0f, 1f - h))
        return CropBox(l, t, l + w, t + h)
    }

    /** Derselbe Ausschnitt, nachdem das Bild um 90° im Uhrzeigersinn gedreht wurde. */
    fun rotatedClockwise(): CropBox = CropBox(1f - bottom, left, 1f - top, right)

    /** Welcher Griff liegt bei [x], [y]? [rx], [ry] = Fangbereich in Bruchteilen; [edges] = auch die Kanten. */
    fun handleAt(x: Float, y: Float, rx: Float, ry: Float, edges: Boolean = true): CropHandle? {
        fun distance(h: CropHandle): Float {
            val ex = (x - cornerX(h)) / rx
            val ey = (y - cornerY(h)) / ry
            return ex * ex + ey * ey
        }
        val corner = CropHandle.entries
            .filter { it.corner && abs(x - cornerX(it)) <= rx && abs(y - cornerY(it)) <= ry }
            .minByOrNull(::distance)
        if (corner != null) return corner
        if (edges) {
            val inX = x in left..right
            val inY = y in top..bottom
            when {
                inX && abs(y - top) <= ry -> return CropHandle.TOP
                inX && abs(y - bottom) <= ry -> return CropHandle.BOTTOM
                inY && abs(x - left) <= rx -> return CropHandle.LEFT
                inY && abs(x - right) <= rx -> return CropHandle.RIGHT
            }
        }
        return if (x in left..right && y in top..bottom) CropHandle.MOVE else null
    }

    private fun cornerX(h: CropHandle) = if (h.left) left else right
    private fun cornerY(h: CropHandle) = if (h.top) top else bottom

    companion object {
        val FULL = CropBox(0f, 0f, 1f, 1f)
    }
}

/** Woran der Ausschnitt gezogen wird: Ecken, Kanten oder das Innere (verschieben). */
enum class CropHandle(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    TOP_LEFT(true, true, false, false),
    TOP_RIGHT(false, true, true, false),
    BOTTOM_RIGHT(false, false, true, true),
    BOTTOM_LEFT(true, false, false, true),
    TOP(false, true, false, false),
    RIGHT(false, false, true, false),
    BOTTOM(false, false, false, true),
    LEFT(true, false, false, false),
    MOVE(false, false, false, false),
    ;

    val corner: Boolean get() = (left || right) && (top || bottom)
}

/** Seitenverhältnis des Ausschnitts zur Wahl. */
enum class CropAspect(private val width: Int, private val height: Int) {
    FREE(0, 0),

    /** Wie das (gedrehte) Foto selbst. */
    ORIGINAL(0, 0),
    SQUARE(1, 1),
    LANDSCAPE_4_3(4, 3),
    PORTRAIT_3_4(3, 4),
    LANDSCAPE_16_9(16, 9),
    PORTRAIT_9_16(9, 16),
    ;

    /** Verhältnis in Bruchteilen der Fläche (Breite / Höhe) bei einem Bild mit [imageAspect] (Breite / Höhe in Pixeln); null = frei. */
    fun ratioIn(imageAspect: Float): Float? = when (this) {
        FREE -> null
        ORIGINAL -> 1f
        else -> width.toFloat() / height / imageAspect
    }

    /** Nach dem Drehen um 90°: Hoch- wird Querformat und umgekehrt. */
    fun rotated(): CropAspect = when (this) {
        LANDSCAPE_4_3 -> PORTRAIT_3_4
        PORTRAIT_3_4 -> LANDSCAPE_4_3
        LANDSCAPE_16_9 -> PORTRAIT_9_16
        PORTRAIT_9_16 -> LANDSCAPE_16_9
        else -> this
    }
}

/** Pixel-Ausschnitt im ungedrehten Bild. */
data class PixelBox(val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * Drehen und Zuschneiden eines Fotos vor dem Senden: erst um [rotation] Grad im Uhrzeigersinn (0, 90, 180, 270) drehen,
 * dann auf [crop] zuschneiden (Bruchteile des gedrehten Bildes).
 */
data class PhotoEdit(val rotation: Int = 0, val crop: CropBox = CropBox.FULL) {
    /** Nichts geändert – das Foto geht, wie es ist. */
    val unchanged: Boolean get() = rotation == 0 && crop == CropBox.FULL

    /** Um weitere 90° im Uhrzeigersinn gedreht; der Ausschnitt dreht mit. */
    fun rotatedClockwise(): PhotoEdit = PhotoEdit((rotation + 90) % 360, crop.rotatedClockwise())

    /** Abmessungen des gedrehten Bildes zu einem ungedrehten mit [width] × [height]. */
    fun rotatedSize(width: Int, height: Int): Pair<Int, Int> = if (rotation % 180 == 0) width to height else height to width

    /** Der Ausschnitt in Bruchteilen des ungedrehten Bildes. */
    fun sourceBox(): CropBox = with(crop) {
        when (rotation) {
            90 -> CropBox(top, 1f - right, bottom, 1f - left)
            180 -> CropBox(1f - right, 1f - bottom, 1f - left, 1f - top)
            270 -> CropBox(1f - bottom, left, 1f - top, right)
            else -> this
        }
    }

    /** Der Ausschnitt in Pixeln eines ungedrehten Bildes mit [width] × [height] – mindestens ein Pixel, nie über den Rand. */
    fun sourcePixels(width: Int, height: Int): PixelBox {
        val box = sourceBox()
        val x = (box.left * width).roundToInt().coerceIn(0, width - 1)
        val y = (box.top * height).roundToInt().coerceIn(0, height - 1)
        val r = (box.right * width).roundToInt().coerceIn(x + 1, width)
        val b = (box.bottom * height).roundToInt().coerceIn(y + 1, height)
        return PixelBox(x, y, r - x, b - y)
    }
}
