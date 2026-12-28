package eu.threedns.meshup.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import eu.threedns.meshup.data.Stickers
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Bilder für Sticker (data.Stickers): Motiv auf 512×512 einpassen, weißer Rand, als WebP mit Transparenz unter 100 KiB, PNG
 * für Zwischenablage und Galerie, Standbild animierter Sticker. Alles auf dem Gerät, nicht im Hauptthread aufrufen.
 */
object StickerImages {
    /** Rand um das Motiv im fertigen Sticker (px bei 512). */
    const val MARGIN = 16

    /** Breite des weißen Rands (Sticker-Look) bei 512 px. */
    const val OUTLINE = 10

    /** Pixel mit weniger Deckkraft zählen nicht zum Motiv (Zuschnitt auf das Motiv). */
    private const val ALPHA_MIN = 12

    /** Rechteck der sichtbaren Pixel (Deckkraft ≥ [ALPHA_MIN]); null = alles durchsichtig. */
    fun opaqueBounds(bitmap: Bitmap): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        var top = -1
        var bottom = -1
        var left = w
        var right = -1
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var first = -1
            var last = -1
            for (x in 0 until w) {
                if ((row[x] ushr 24) >= ALPHA_MIN) {
                    if (first < 0) first = x
                    last = x
                }
            }
            if (first >= 0) {
                if (top < 0) top = y
                bottom = y
                left = min(left, first)
                right = max(right, last)
            }
        }
        if (top < 0) return null
        return Rect(left, top, right + 1, bottom + 1)
    }

    /**
     * Fertiger Sticker: das Motiv aus [src] (durchsichtiger Hintergrund) auf das sichtbare Rechteck zugeschnitten, mittig in
     * [Stickers.SIDE]² mit [MARGIN] Rand eingepasst, auf Wunsch mit weißem Rand ([outline]). Ein ganz durchsichtiges Bild
     * bleibt leer.
     */
    fun compose(src: Bitmap, outline: Boolean = false): Bitmap {
        val side = Stickers.SIDE
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val bounds = opaqueBounds(src) ?: return out
        val border = if (outline) OUTLINE else 0
        val room = (side - 2 * MARGIN - 2 * border).toFloat()
        val scale = min(room / bounds.width(), room / bounds.height())
        val w = bounds.width() * scale
        val h = bounds.height() * scale
        val target = RectF((side - w) / 2f, (side - h) / 2f, (side + w) / 2f, (side + h) / 2f)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (border > 0) {
            // Weißer Rand: die Silhouette ringsum versetzt in Weiß (Kreis aus Stempeln) – darüber das Motiv.
            val white = Paint(paint).apply { colorFilter = PorterDuffColorFilter(android.graphics.Color.WHITE, PorterDuff.Mode.SRC_IN) }
            val steps = 24
            for (r in listOf(border * 0.5f, border.toFloat())) {
                for (i in 0 until steps) {
                    val a = 2 * Math.PI * i / steps
                    val dx = (r * cos(a)).toFloat()
                    val dy = (r * sin(a)).toFloat()
                    canvas.drawBitmap(src, bounds, RectF(target.left + dx, target.top + dy, target.right + dx, target.bottom + dy), white)
                }
            }
        }
        canvas.drawBitmap(src, bounds, target, paint)
        return out
    }

    /**
     * Als WebP mit Transparenz, höchstens [maxBytes]: Qualität schrittweise herunter, bis es passt (statische Sticker ≤ 100 KiB
     * wie bei WhatsApp). Ein Sticker mit wenigen Farben wird verlustfrei oft kleiner – das zuerst, wenn das Gerät es kann.
     */
    fun encodeWebp(bitmap: Bitmap, maxBytes: Int = Stickers.MAX_STATIC_BYTES): ByteArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val lossless = compress(bitmap, Bitmap.CompressFormat.WEBP_LOSSLESS, 100)
            if (lossless.size <= maxBytes / 2) return lossless
        }
        var best: ByteArray? = null
        for (q in intArrayOf(90, 82, 75, 68, 60, 50, 40, 30, 20)) {
            val bytes = compress(bitmap, lossyFormat(), q)
            best = bytes
            if (bytes.size <= maxBytes) return bytes
        }
        // Auch bei 20 zu groß (sehr unruhiges Motiv): kleiner rechnen.
        val smaller = Bitmap.createScaledBitmap(bitmap, bitmap.width * 3 / 4, bitmap.height * 3 / 4, true)
        val canvas = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(canvas).drawBitmap(smaller, null, RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        val again = compress(canvas, lossyFormat(), 30)
        return if (again.size <= maxBytes) again else best ?: again
    }

    @Suppress("DEPRECATION")
    private fun lossyFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    private fun compress(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray =
        ByteArrayOutputStream(64 * 1024).also { bitmap.compress(format, quality, it) }.toByteArray()

    /** PNG mit Transparenz (Zwischenablage, Teilen, Galerie). */
    fun encodePng(bitmap: Bitmap): ByteArray = compress(bitmap, Bitmap.CompressFormat.PNG, 100)

    /** Erstes Bild eines (animierten) Stickers, längste Seite höchstens [maxSide]; null = nicht lesbar. */
    fun decodeFirstFrame(bytes: ByteArray, maxSide: Int = Stickers.SIDE): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            OrientedImages.requireDecodable(info)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > maxSide) {
                val s = maxSide.toFloat() / longest
                decoder.setTargetSize((info.size.width * s).roundToInt().coerceAtLeast(1), (info.size.height * s).roundToInt().coerceAtLeast(1))
            }
        }
    }.getOrNull()

    /** Standbild eines animierten Stickers als kleines WebP (Vorschau im Datei-Angebot, Sticker-Reiter am Computer). */
    fun still(bytes: ByteArray, side: Int = 256): ByteArray? = decodeFirstFrame(bytes, side)?.let { encodeWebp(it, 48 * 1024) }

    /**
     * Ein Bild vom Computer bzw. aus einer anderen App als Sticker: animiertes WebP bis 500 KiB bleibt, wie es ist; alles andere
     * wird eingepasst (ohne Zuschnitt auf das Motiv, falls der Hintergrund nicht durchsichtig ist) und als statisches WebP
     * kodiert. null = kein lesbares Bild.
     */
    fun normalize(bytes: ByteArray): Pair<ByteArray, Boolean>? {
        val head = bytes.copyOf(min(bytes.size, MediaSniffer.HEAD_BYTES))
        if (Stickers.isAnimatedWebp(head) && bytes.size <= Stickers.MAX_ANIMATED_BYTES) return bytes to true
        val decoded = decodeFirstFrame(bytes, 2048) ?: return null
        val argb = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, false)
        // Schon ein fertiger Sticker (512², klein genug, WebP): unverändert.
        if (Stickers.isWebp(head) && argb.width == Stickers.SIDE && argb.height == Stickers.SIDE && bytes.size <= Stickers.MAX_STATIC_BYTES) return bytes to false
        return encodeWebp(compose(argb)) to false
    }
}
