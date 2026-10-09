package eu.threedns.meshup.ui.stories

import kotlin.math.abs
import kotlin.math.max

/**
 * Collage für einen Status wie „Layout“ bei WhatsApp (ui.stories.StoryCollageScreen): 2 bis [MAX_PHOTOS] Fotos in einem
 * Raster im Hochformat 9:16, jedes Feld zeigt sein Foto bildfüllend und lässt sich verschieben und zoomen. Ohne Android,
 * damit es sich testen lässt.
 *
 * Felder ([Cell]) sind Anteile 0…1 der Fläche; zwischen ihnen liegt eine feine Linie ([GAP], Anteil der Breite), außen
 * keine. Die Lage eines Fotos im Feld ([Pan]) ist größenunabhängig: Zoom relativ zu „füllt das Feld gerade“ und Versatz als
 * Anteil der Feldgröße – so sieht das fertige Bild aus wie die Vorschau, gleich in welcher Auflösung.
 */
object Collage {
    const val MIN_PHOTOS = 2
    const val MAX_PHOTOS = 6

    /** Größe des fertigen Bilds (Hochformat wie ein Status). */
    const val WIDTH = 1080
    const val HEIGHT = 1920

    /** Linie zwischen den Feldern: 4 px bei 1080 px Breite. */
    const val GAP = 4f / WIDTH

    const val MAX_ZOOM = 5f

    /** Ein Feld: Anteile der Fläche. */
    data class Cell(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** Lage eines Fotos im Feld: [zoom] ≥ 1 (1 = füllt das Feld), Versatz [x], [y] als Anteil von Feldbreite bzw. -höhe. */
    data class Pan(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f)

    /** Rechteck in Pixeln. */
    data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
        val right: Float get() = left + width
        val bottom: Float get() = top + height
    }

    private fun rows(n: Int, top: Float = 0f, bottom: Float = 1f, left: Float = 0f, right: Float = 1f): List<Cell> =
        List(n) { i -> Cell(left, top + (bottom - top) * i / n, right, top + (bottom - top) * (i + 1) / n) }

    private fun cols(n: Int, top: Float = 0f, bottom: Float = 1f, left: Float = 0f, right: Float = 1f): List<Cell> =
        List(n) { i -> Cell(left + (right - left) * i / n, top, left + (right - left) * (i + 1) / n, bottom) }

    private fun grid(c: Int, r: Int, top: Float = 0f, bottom: Float = 1f): List<Cell> =
        rows(r, top, bottom).flatMap { row -> cols(c, row.top, row.bottom) }

    /**
     * Layouts für [count] Fotos (in Lesereihenfolge belegt); das erste ist die Vorgabe. Weniger als zwei bzw. mehr als
     * [MAX_PHOTOS]: keine.
     */
    fun layouts(count: Int): List<List<Cell>> = when (count) {
        2 -> listOf(rows(2), cols(2))
        3 -> listOf(
            rows(1, 0f, 0.5f) + cols(2, 0.5f, 1f),
            rows(3),
            cols(2, 0f, 0.5f) + rows(1, 0.5f, 1f),
            cols(1, right = 0.5f) + rows(2, left = 0.5f),
            cols(3),
        )
        4 -> listOf(
            grid(2, 2),
            rows(1, 0f, 0.5f) + cols(3, 0.5f, 1f),
            rows(4),
            cols(1, right = 0.5f) + rows(3, left = 0.5f),
        )
        5 -> listOf(
            cols(2, 0f, 0.5f) + cols(3, 0.5f, 1f),
            cols(3, 0f, 0.5f) + cols(2, 0.5f, 1f),
            rows(1, 0f, 0.4f) + grid(2, 2, 0.4f, 1f),
            rows(5),
        )
        6 -> listOf(
            grid(2, 3),
            grid(3, 2),
            rows(1, 0f, 0.4f) + cols(2, 0.4f, 0.7f) + cols(3, 0.7f, 1f),
            cols(3, 0f, 0.3f) + cols(2, 0.3f, 0.6f) + rows(1, 0.6f, 1f),
        )
        else -> emptyList()
    }

    /** Feld [cell] auf einer Fläche [w] × [h] in Pixeln – innen um die halbe Linie eingerückt, am Rand nicht. */
    fun box(cell: Cell, w: Float, h: Float): Box {
        val g = GAP * w / 2
        val l = cell.left * w + if (cell.left > EPS) g else 0f
        val t = cell.top * h + if (cell.top > EPS) g else 0f
        val r = cell.right * w - if (cell.right < 1 - EPS) g else 0f
        val b = cell.bottom * h - if (cell.bottom < 1 - EPS) g else 0f
        return Box(l, t, max(0f, r - l), max(0f, b - t))
    }

    /** Wie weit sich ein Foto [iw] × [ih] bei [zoom] im Feld [cw] × [ch] verschieben lässt (Anteil von Feldbreite bzw. -höhe). */
    private fun room(cw: Float, ch: Float, iw: Float, ih: Float, zoom: Float): Pair<Float, Float> {
        if (cw <= 0 || ch <= 0 || iw <= 0 || ih <= 0) return 0f to 0f
        val scale = max(cw / iw, ch / ih) * zoom
        return max(0f, (iw * scale / cw - 1) / 2) to max(0f, (ih * scale / ch - 1) / 2)
    }

    /** [pan] so begrenzt, dass das Foto das Feld immer ganz ausfüllt (Zoom 1 … [MAX_ZOOM]). */
    fun clamp(pan: Pan, cw: Float, ch: Float, iw: Float, ih: Float): Pan {
        val zoom = pan.zoom.coerceIn(1f, MAX_ZOOM)
        val (rx, ry) = room(cw, ch, iw, ih, zoom)
        return Pan(zoom, pan.x.coerceIn(-rx, rx), pan.y.coerceIn(-ry, ry))
    }

    /** Wo das Foto [iw] × [ih] mit [pan] im Feld [cell] (Pixel) gezeichnet wird – größer als das Feld, darauf beschnitten. */
    fun place(cell: Box, iw: Float, ih: Float, pan: Pan): Box {
        val p = clamp(pan, cell.width, cell.height, iw, ih)
        val scale = max(cell.width / iw, cell.height / ih) * p.zoom
        val dw = iw * scale
        val dh = ih * scale
        return Box(cell.left + (cell.width - dw) / 2 + p.x * cell.width, cell.top + (cell.height - dh) / 2 + p.y * cell.height, dw, dh)
    }

    /** Geste im Feld [cell] (Pixel): um [dx], [dy] verschoben und um [zoom] gezoomt – neue, begrenzte Lage. */
    fun gesture(pan: Pan, cell: Box, iw: Float, ih: Float, dx: Float, dy: Float, zoom: Float): Pan {
        if (cell.width <= 0 || cell.height <= 0) return pan
        return clamp(Pan(pan.zoom * zoom, pan.x + dx / cell.width, pan.y + dy / cell.height), cell.width, cell.height, iw, ih)
    }

    /** Welches Feld liegt unter ([x], [y]) einer Fläche [w] × [h]? -1 = keines (auf einer Linie). */
    fun hit(cells: List<Cell>, w: Float, h: Float, x: Float, y: Float): Int = cells.indexOfFirst { c ->
        val b = box(c, w, h)
        x >= b.left && x < b.right && y >= b.top && y < b.bottom
    }

    /** Die Felder decken die Fläche ohne Lücken und Überlappung ab (für Tests). */
    fun covers(cells: List<Cell>): Boolean {
        val area = cells.sumOf { ((it.right - it.left) * (it.bottom - it.top)).toDouble() }
        val inside = cells.all { it.left >= 0 && it.top >= 0 && it.right <= 1 + EPS && it.bottom <= 1 + EPS && it.right > it.left && it.bottom > it.top }
        val overlap = cells.indices.any { i ->
            (i + 1 until cells.size).any { j ->
                val a = cells[i]
                val b = cells[j]
                minOf(a.right, b.right) - maxOf(a.left, b.left) > EPS && minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > EPS
            }
        }
        return inside && !overlap && abs(area - 1.0) < 1e-4
    }

    private const val EPS = 1e-4f
}
