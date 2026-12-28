package eu.threedns.meshup.files

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Regeln des PDF-Betrachters ohne Android (in Unit-Tests geprüft). */
object PdfRules {
    const val MIME = "application/pdf"

    /** Breiter zeichnet der Betrachter eine Seite nie (Speicher: 2048 × ~2900 Pixel ≈ 24 MB je Seite). */
    const val MAX_RENDER_WIDTH = 2048

    /** Höchster Zoom mit zwei Fingern. */
    const val MAX_ZOOM = 4f

    /** Zoom beim Doppeltippen. */
    const val DOUBLE_TAP_ZOOM = 2.5f

    /** Ist die Datei ein PDF? Nach dem MIME-Typ – fehlt er bzw. ist er nichtssagend, nach der Endung. */
    fun isPdf(mime: String?, name: String?): Boolean {
        if (mime.equals(MIME, ignoreCase = true)) return true
        val vague = mime.isNullOrBlank() || mime.equals("application/octet-stream", ignoreCase = true)
        return vague && name?.trim()?.endsWith(".pdf", ignoreCase = true) == true
    }

    /** Breite, in der eine Seite gezeichnet wird: anderthalbfache Breite der Ansicht (scharf bis etwa doppeltem Zoom). */
    fun renderWidth(viewWidthPx: Int): Int = (viewWidthPx * 1.5f).toInt().coerceIn(1, MAX_RENDER_WIDTH)

    /** Höhe einer Seite mit den Maßen [pageWidth] × [pageHeight] (Punkt) bei [width] Pixeln Breite. */
    fun pageHeight(width: Int, pageWidth: Int, pageHeight: Int): Int =
        (width.toLong() * pageHeight.coerceAtLeast(1) / pageWidth.coerceAtLeast(1)).toInt().coerceIn(1, 4 * MAX_RENDER_WIDTH)

    /** Wie weit sich die Ansicht bei [scale] (Zoom um die Mitte) seitlich verschieben lässt. */
    fun clampPan(offset: Float, scale: Float, viewWidth: Float): Float {
        val max = (viewWidth * (scale - 1f) / 2f).coerceAtLeast(0f)
        return offset.coerceIn(-max, max)
    }
}

/**
 * Die Seiten eines PDF für den Betrachter in MeshUp (Android-PdfRenderer, ohne fremde App): Zahl und Maße der Seiten
 * ([sizes], in Punkt) und jede Seite als Bild in gewünschter Breite ([render]). PdfRenderer zeichnet nur eine Seite
 * zugleich – Zeichnen und Schließen laufen deshalb nacheinander.
 */
class PdfPages private constructor(
    private val fd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    /** Breite und Höhe jeder Seite in Punkt. */
    val sizes: List<Pair<Int, Int>>,
) {
    private val lock = Mutex()
    private var closed = false

    val count: Int get() = sizes.size

    /** Seite [index] in [widthPx] Breite auf weißem Grund; null, wenn schon geschlossen. */
    suspend fun render(index: Int, widthPx: Int): Bitmap? = lock.withLock {
        if (closed || index !in sizes.indices) return@withLock null
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val width = widthPx.coerceIn(1, PdfRules.MAX_RENDER_WIDTH)
                Bitmap.createBitmap(width, PdfRules.pageHeight(width, page.width, page.height), Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(android.graphics.Color.WHITE)
                    page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    /** Freigeben – wartet ein laufendes Zeichnen ab. */
    suspend fun close() = lock.withLock {
        if (closed) return@withLock
        closed = true
        runCatching { renderer.close() }
        runCatching { fd.close() }
    }

    companion object {
        /**
         * Öffnet [file]; ein geschütztes, beschädigtes oder leeres PDF wirft (SecurityException bzw. IOException). Bricht der
         * Aufrufer inzwischen ab (Betrachter schon wieder zu), verwirft withContext das Ergebnis – es wird dann hier geschlossen.
         */
        suspend fun open(file: File): PdfPages {
            var opened: PdfPages? = null
            try {
                return withContext(Dispatchers.IO) { read(file).also { opened = it } }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { opened?.close() }
                throw e
            }
        }

        private fun read(file: File): PdfPages {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val renderer = PdfRenderer(fd)
                try {
                    val sizes = (0 until renderer.pageCount).map { i -> renderer.openPage(i).use { it.width to it.height } }
                    if (sizes.isEmpty()) throw IOException("PDF ohne Seiten")
                    return PdfPages(fd, renderer, sizes)
                } catch (e: Throwable) {
                    renderer.close()
                    throw e
                }
            } catch (e: Throwable) {
                fd.close()
                throw e
            }
        }
    }
}
