package eu.threedns.meshup.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fotos richtig gedreht lesen – der eine Weg für alles, was in der App Bilder dekodiert (Senden, Vorschaubilder,
 * Anzeige, Zuschnitt, Status, Computer).
 *
 * Kameras legen die Pixel oft quer ab und vermerken nur, wie das Bild zu drehen ist: JPEG, WebP und PNG über die
 * EXIF-Orientierung (acht Werte, auch gespiegelt), HEIC/HEIF und AVIF über Drehung und Spiegelung im Container
 * (`irot`, `imir`). BitmapFactory wendet nichts davon an – ein Hochformat erschien dann quer. Dekodiert wird deshalb
 * mit ImageDecoder (ab Android 9, minSdk ist 29), der die EXIF-Orientierung und `irot` selbst anwendet; bei HEIF zählt
 * dabei wie in der Norm nur der Container, nicht das EXIF darin. `imir` übergehen ältere Android-Versionen: Spiegelt
 * ein HEIF, liest [HeifTransforms] Drehung und Spiegelung selbst, und das Bild wird ohne ImageDecoder gedreht.
 * Scheitert ImageDecoder, liest BitmapFactory die Pixel und ExifInterface die Orientierung aus einer seekbaren Quelle
 * (Dateideskriptor statt Datenstrom – sonst bleibt HEIF oft ungelesen), gedreht wird mit [ImageOrientation].
 *
 * Bewegte Fotos (Motion Photo: JPEG/HEIC mit angehängtem MP4) liefern ihr Standbild. Ergebnisse sind immer
 * Software-Bitmaps (komprimieren, zeichnen, drehen geht), ihre Breite und Höhe gelten wie angezeigt. Wer daraus neu
 * kodiert, schreibt keine Orientierung mit (oder „normal“) – die Pixel stehen schon richtig.
 */
object OrientedImages {
    /** Größe wie angezeigt (Drehung berücksichtigt) und erkanntes Format, ohne die Pixel zu dekodieren. */
    data class Header(val width: Int, val height: Int, val mimeType: String?)

    /**
     * Bild hinter [uri] (content://, file://), richtig gedreht. [maxSide] > 0 verkleinert schon beim Dekodieren:
     * Die längere Seite wird höchstens [maxSide] (nie vergrößert). [sampleOnly] verkleinert nur in Zweierpotenzen
     * (wie inSampleSize) – die längere Seite bleibt dann mindestens [maxSide], gut zum Zoomen. null = nicht lesbar.
     */
    fun decode(context: Context, uri: Uri, maxSide: Int = 0, sampleOnly: Boolean = false): Bitmap? {
        val resolver = context.contentResolver
        return decodeOr(
            { ImageDecoder.createSource(resolver, uri) },
            fitInside(maxSide, sampleOnly),
            open = { resolver.openInputStream(uri) },
            exif = {
                // Dateideskriptor: ExifInterface kann springen und liest so auch HEIF zuverlässig.
                val fromDescriptor = runCatching {
                    resolver.openFileDescriptor(uri, "r")?.use { ExifInterface(it.fileDescriptor).orientation() }
                }.getOrNull()
                fromDescriptor ?: resolver.openInputStream(uri)?.use { ExifInterface(it).orientation() }
            },
        )
    }

    /** Wie [decode] für eine Datei. */
    fun decode(file: File, maxSide: Int = 0, sampleOnly: Boolean = false): Bitmap? = decodeOr(
        { ImageDecoder.createSource(file) },
        fitInside(maxSide, sampleOnly),
        open = { file.inputStream() },
        exif = { ExifInterface(file).orientation() },
    )

    /**
     * Wie [decode], aber genau so groß, dass das Bild einen Rahmen von [boxWidth] × [boxHeight] px füllt (zugeschnitten wie
     * ContentScale.Crop, siehe [coverSize]) – etwa ein Foto in der Blase. [boxHeight] 0 = aus dem Seitenverhältnis des
     * Bilds, begrenzt auf [minRatio]…[maxRatio]. Nie größer als das Bild; die Drehung bleibt wie bei [decode].
     */
    fun decodeToCover(file: File, boxWidth: Int, boxHeight: Int = 0, minRatio: Float = 0f, maxRatio: Float = Float.MAX_VALUE): Bitmap? = decodeOr(
        { ImageDecoder.createSource(file) },
        Fit(sampleOnly = false) { w, h -> coverSize(w, h, boxWidth, boxHeight, minRatio, maxRatio) },
        open = { file.inputStream() },
        exif = { ExifInterface(file).orientation() },
    )

    /** Wie [decode] für Bytes im Speicher (z. B. ein geladenes Linkvorschau-Bild). */
    fun decode(bytes: ByteArray, maxSide: Int = 0, sampleOnly: Boolean = false): Bitmap? = decodeOr(
        { ImageDecoder.createSource(ByteBuffer.wrap(bytes)) },
        fitInside(maxSide, sampleOnly),
        open = { ByteArrayInputStream(bytes) },
        exif = { ExifInterface(ByteArrayInputStream(bytes)).orientation() },
    )

    /** Größe wie angezeigt und Format einer Datei; null = kein lesbares Bild. */
    fun header(file: File): Header? = headerOr(
        { ImageDecoder.createSource(file) },
        open = { file.inputStream() },
        exif = { ExifInterface(file).orientation() },
    )

    /**
     * Wie [header] für ein Bild hinter [uri] (content://, file://) – etwa die echten Maße eines Fotos, das unverändert
     * als Datei geht (Qualität „Original“), ohne es ganz zu dekodieren.
     */
    fun header(context: Context, uri: Uri): Header? {
        val resolver = context.contentResolver
        return headerOr(
            { ImageDecoder.createSource(resolver, uri) },
            open = { resolver.openInputStream(uri) },
            exif = {
                val fromDescriptor = runCatching {
                    resolver.openFileDescriptor(uri, "r")?.use { ExifInterface(it.fileDescriptor).orientation() }
                }.getOrNull()
                fromDescriptor ?: resolver.openInputStream(uri)?.use { ExifInterface(it).orientation() }
            },
        )
    }

    private fun headerOr(source: () -> ImageDecoder.Source, open: () -> InputStream?, exif: () -> Int?): Header? {
        var header: Header? = null
        try {
            ImageDecoder.decodeBitmap(source()) { _, info, _ ->
                header = Header(info.size.width, info.size.height, info.mimeType)
                // Nur den Kopf: hier abbrechen, bevor Pixel dekodiert werden.
                throw HeaderRead()
            }
        } catch (_: HeaderRead) {
        } catch (e: Exception) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { open()?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val heif = runCatching { open()?.use { HeifTransforms.read(it) } }.getOrNull()
            val orientation = heif?.orientation?.exif
                ?: runCatching { exif() }.getOrNull()
                ?: ExifInterface.ORIENTATION_NORMAL
            val (w, h) = ImageOrientation.of(orientation).orientedSize(bounds.outWidth, bounds.outHeight)
            return Header(w, h, bounds.outMimeType)
        }
        return header
    }

    /** Dreht bzw. spiegelt [bitmap] nach einer EXIF-Orientierung (1–8); bei „normal“ dasselbe Objekt. */
    fun applyOrientation(bitmap: Bitmap, exifOrientation: Int): Bitmap {
        val t = ImageOrientation.of(exifOrientation)
        if (t == ImageOrientation.NORMAL) return bitmap
        val matrix = Matrix().apply { setValues(t.matrixValues()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /** Zweierpotenz für inSampleSize bzw. setTargetSampleSize: die längere Seite bleibt mindestens [target]. */
    fun sampleSize(width: Int, height: Int, target: Int): Int {
        var sample = 1
        if (target <= 0) return sample
        while (max(width, height) / (sample * 2) >= target) sample *= 2
        return sample
    }

    /** Auf die längere Seite [maxSide] verkleinert (nie vergrößert), Seitenverhältnis bleibt, mindestens 1 px. */
    fun fitInside(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val longest = max(width, height)
        if (maxSide <= 0 || longest <= maxSide) return width to height
        return if (width >= height) {
            maxSide to (height.toLong() * maxSide / width.toDouble()).roundToInt().coerceAtLeast(1)
        } else {
            (width.toLong() * maxSide / height.toDouble()).roundToInt().coerceAtLeast(1) to maxSide
        }
    }

    /**
     * Zielgröße, mit der ein Bild von [width] × [height] (wie angezeigt) einen Rahmen von [boxWidth] × [boxHeight] gerade
     * füllt – wie ContentScale.Crop, aufgerundet, damit kein Pixel fehlt. [boxHeight] 0 = aus dem Seitenverhältnis des
     * Bilds, begrenzt auf [minRatio]…[maxRatio] (so begrenzt die Blase ihre Fotos). null = nicht verkleinern (das Bild ist
     * nicht größer als nötig) bzw. keine Angaben.
     */
    fun coverSize(width: Int, height: Int, boxWidth: Int, boxHeight: Int = 0, minRatio: Float = 0f, maxRatio: Float = Float.MAX_VALUE): Pair<Int, Int>? {
        if (width <= 0 || height <= 0 || boxWidth <= 0) return null
        val box = if (boxHeight > 0) boxHeight.toFloat() else boxWidth / (width.toFloat() / height).coerceIn(minRatio, maxRatio)
        val scale = max(boxWidth.toFloat() / width, box / height)
        if (scale >= 1f) return null
        // Aufrunden, aber Rechenungenauigkeit (825,00002) nicht zu einem ganzen Pixel mehr machen.
        return ceil(width * scale - 0.01f).toInt().coerceIn(1, width) to ceil(height * scale - 0.01f).toInt().coerceIn(1, height)
    }

    /**
     * Auf die kürzere Seite [minSide] verkleinert (nie vergrößert), Seitenverhältnis bleibt, mindestens 1 px – für
     * Vorschaubilder, die auf ein Quadrat zugeschnitten werden (Anhangsraster).
     */
    fun fitOutside(width: Int, height: Int, minSide: Int): Pair<Int, Int> {
        val shortest = min(width, height)
        if (minSide <= 0 || shortest <= minSide) return width to height
        return if (width <= height) {
            minSide to (height.toLong() * minSide / width.toDouble()).roundToInt().coerceAtLeast(1)
        } else {
            (width.toLong() * minSide / height.toDouble()).roundToInt().coerceAtLeast(1) to minSide
        }
    }

    /**
     * Darf ein Bild mit diesen Maßen (Format [mime]) überhaupt ausgepackt werden? Wenige Kilobyte können Hunderte Millionen Pixel
     * enthalten. JPEG, HEIC und AVIF kommen aus Kameras, auch mit 200 Megapixeln, und dürfen entsprechend groß sein; bei allem
     * anderen (GIF, PNG, WebP …) muss das Bild unter Umständen erst ganz in den Speicher, auch für eine kleine Vorschau.
     */
    fun decodable(width: Int, height: Int, mime: String?): Boolean {
        val camera = mime == "image/jpeg" || mime == "image/heic" || mime == "image/heif" || mime == "image/avif"
        return width.toLong() * height <= if (camera) MAX_CAMERA_PIXELS else MAX_PIXELS
    }

    private const val MAX_CAMERA_PIXELS = 256_000_000L
    private const val MAX_PIXELS = 8192L * 8192L

    /** Für den Kopf-Listener von ImageDecoder: bricht ab, bevor ein Bild mit unmöglichen Maßen ausgepackt wird. */
    fun requireDecodable(info: ImageDecoder.ImageInfo) {
        if (!decodable(info.size.width, info.size.height, info.mimeType)) throw IllegalArgumentException("Bild zu groß: ${info.size}")
    }

    /**
     * Wie groß dekodiert wird: [size] gibt zur Größe wie angezeigt die Zielgröße (null = unverändert); [sampleOnly] verkleinert
     * dorthin nur in Zweierpotenzen (die längere Seite bleibt mindestens so lang wie die des Ziels).
     */
    private class Fit(val sampleOnly: Boolean, val size: (Int, Int) -> Pair<Int, Int>?)

    /** Längere Seite höchstens [maxSide] (0 = Originalgröße). */
    private fun fitInside(maxSide: Int, sampleOnly: Boolean) = Fit(sampleOnly) { w, h ->
        if (maxSide > 0 && max(w, h) > maxSide) fitInside(w, h, maxSide) else null
    }

    private fun decodeOr(
        source: () -> ImageDecoder.Source,
        fit: Fit,
        open: () -> InputStream?,
        exif: () -> Int?,
    ): Bitmap? {
        // HEIF/AVIF: Drehung und Spiegelung aus dem Container (bei anderen Formaten liest das nur die ersten Bytes).
        val heif = runCatching { open()?.use { HeifTransforms.read(it) } }.getOrNull()
        if (heif != null && heif.mirrored) {
            // Ältere ImageDecoder drehen nur nach irot und übergehen imir: BitmapFactory wendet nichts an, also alles selbst.
            runCatching { decodeLegacy(fit, open) { heif.orientation.exif } }.getOrNull()?.let { return it }
        }
        return decodeWithImageDecoder(source, fit)
            ?: runCatching { decodeLegacy(fit, open) { heif?.orientation?.exif ?: exif() } }.getOrNull()
    }

    private fun decodeWithImageDecoder(source: () -> ImageDecoder.Source, fit: Fit): Bitmap? = try {
        ImageDecoder.decodeBitmap(source()) { decoder, info, _ ->
            requireDecodable(info)
            // Software: Aufrufer komprimieren, zeichnen darauf oder drehen weiter (Hardware-Bitmaps können das nicht).
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Abgeschnittene Datei: zeigen, was da ist (wie BitmapFactory), statt ganz zu scheitern.
            decoder.setOnPartialImageListener { true }
            // Größe wie angezeigt: ImageDecoder rechnet die Drehung (EXIF bzw. irot) schon ein.
            val w = info.size.width
            val h = info.size.height
            val target = fit.size(w, h)
            if (target != null) {
                if (fit.sampleOnly) {
                    decoder.setTargetSampleSize(sampleSize(w, h, max(target.first, target.second)))
                } else {
                    decoder.setTargetSize(target.first, target.second)
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "ImageDecoder gescheitert, versuche BitmapFactory: ${e.message}")
        null
    }

    /** Ersatzweg: BitmapFactory (wendet nichts an) plus EXIF-Orientierung von [exif], selbst gedreht. */
    private fun decodeLegacy(fit: Fit, open: () -> InputStream?, exif: () -> Int?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || !decodable(bounds.outWidth, bounds.outHeight, bounds.outMimeType)) return null
        val orientation = runCatching { exif() }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        // Ziel nach der Größe wie angezeigt (gedreht); die Seiten tauschen nur, die längere bleibt dieselbe.
        val (shownW, shownH) = ImageOrientation.of(orientation).orientedSize(bounds.outWidth, bounds.outHeight)
        val target = fit.size(shownW, shownH)
        val sample = if (target != null) sampleSize(shownW, shownH, max(target.first, target.second)) else 1
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val oriented = applyOrientation(decoded, orientation)
        if (target == null || fit.sampleOnly) return oriented
        val (tw, th) = fit.size(oriented.width, oriented.height) ?: return oriented
        return if (tw == oriented.width && th == oriented.height) oriented else Bitmap.createScaledBitmap(oriented, tw, th, true)
    }

    private fun ExifInterface.orientation(): Int = getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)

    /** Bricht das Dekodieren nach dem Kopf ab (ohne Stacktrace – kein Fehler). */
    private class HeaderRead : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private const val TAG = "OrientedImages"
}

/**
 * Die acht EXIF-Orientierungen als ganzzahlige 2×2-Matrix (Bildmitte als Ursprung, y nach unten): Ein gespeicherter
 * Pixel (x, y) landet in der Anzeige bei (a·x + b·y, c·x + d·y). Rein rechnerisch, damit es sich ohne Android
 * prüfen lässt; [OrientedImages.applyOrientation] macht daraus eine android.graphics.Matrix.
 */
enum class ImageOrientation(val exif: Int, val a: Int, val b: Int, val c: Int, val d: Int) {
    NORMAL(1, 1, 0, 0, 1),
    FLIP_HORIZONTAL(2, -1, 0, 0, 1),
    ROTATE_180(3, -1, 0, 0, -1),
    FLIP_VERTICAL(4, 1, 0, 0, -1),

    /** An der Hauptdiagonale gespiegelt (= waagrecht spiegeln, dann 270° im Uhrzeigersinn drehen). */
    TRANSPOSE(5, 0, 1, 1, 0),
    ROTATE_90(6, 0, -1, 1, 0),

    /** An der Nebendiagonale gespiegelt (= waagrecht spiegeln, dann 90° im Uhrzeigersinn drehen). */
    TRANSVERSE(7, 0, -1, -1, 0),
    ROTATE_270(8, 0, 1, -1, 0),
    ;

    /** Breite und Höhe tauschen (Drehung um 90° bzw. 270°, Diagonalspiegelung). */
    val swapsSides: Boolean get() = a == 0

    /** Größe nach der Anwendung (gespeichert [width] × [height]). */
    fun orientedSize(width: Int, height: Int): Pair<Int, Int> = if (swapsSides) height to width else width to height

    /** Werte für android.graphics.Matrix.setValues (ohne Verschiebung – Bitmap.createBitmap rückt das Ergebnis zurecht). */
    fun matrixValues(): FloatArray = floatArrayOf(a.toFloat(), b.toFloat(), 0f, c.toFloat(), d.toFloat(), 0f, 0f, 0f, 1f)

    /** Erst diese, dann [next] anwenden – wieder eine der acht. */
    fun then(next: ImageOrientation): ImageOrientation {
        val na = next.a * a + next.b * c
        val nb = next.a * b + next.b * d
        val nc = next.c * a + next.d * c
        val nd = next.c * b + next.d * d
        return entries.first { it.a == na && it.b == nb && it.c == nc && it.d == nd }
    }

    companion object {
        /** EXIF-Wert (1–8) → Orientierung; unbekannt, 0 oder fehlend = [NORMAL]. */
        fun of(exif: Int): ImageOrientation = entries.firstOrNull { it.exif == exif } ?: NORMAL
    }
}

/**
 * Drehung und Spiegelung des Hauptbilds aus einem HEIF/AVIF-Container (ISO-BMFF): `irot` und `imir` des primären
 * Elements (`pitm`) in der Reihenfolge ihrer Zuordnung (`ipma`) – so wendet die Norm sie an. Liest nur bis zum Ende der
 * `meta`-Box; bei allem anderen (kein HEIF, kaputt, unvollständig, zu groß) kommt null.
 */
internal object HeifTransforms {
    /** [orientation] = alles zusammen; [mirrored] = es kommt ein `imir` vor (ältere ImageDecoder übergehen es). */
    data class Transform(val orientation: ImageOrientation, val mirrored: Boolean)

    fun read(input: InputStream): Transform? = runCatching { readMeta(DataInputStream(input))?.let(::parseMeta) }.getOrNull()

    /** Die Nutzdaten der meta-Box; die erste Box muss ftyp sein, große Boxen (mdat) werden übersprungen. */
    private fun readMeta(input: DataInputStream): ByteArray? {
        repeat(MAX_TOP_LEVEL_BOXES) { index ->
            val size32 = input.readInt().toLong() and 0xFFFFFFFFL
            val type = input.readInt()
            if (index == 0 && type != FTYP) return null
            val (header, size) = when (size32) {
                0L -> return null // reicht bis zum Dateiende – dahinter kommt keine meta-Box mehr
                1L -> 16L to input.readLong()
                else -> 8L to size32
            }
            val payload = size - header
            if (payload < 0) return null
            if (type == META) {
                if (payload > MAX_META_BYTES) return null
                return ByteArray(payload.toInt()).also { input.readFully(it) }
            }
            var left = payload
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped > 0) {
                    left -= skipped
                } else {
                    if (input.read() < 0) return null
                    left--
                }
            }
        }
        return null
    }

    private fun parseMeta(meta: ByteArray): Transform? {
        var primary = -1L
        val properties = ArrayList<IntArray>() // je ipco-Kind: Typ, Anfang und Ende der Nutzdaten
        val associations = HashMap<Long, MutableList<Int>>()
        // meta ist eine FullBox: Version und Flags überspringen.
        boxes(meta, 4, meta.size) { type, start, end ->
            when (type) {
                PITM -> primary = if (meta.u8(start, end) == 0) meta.u16(start + 4, end).toLong() else meta.u32(start + 4, end)
                IPRP -> boxes(meta, start, end) { t, s, e ->
                    when (t) {
                        IPCO -> boxes(meta, s, e) { pt, ps, pe -> properties += intArrayOf(pt, ps, pe) }
                        IPMA -> parseIpma(meta, s, e, associations)
                    }
                }
            }
        }
        val indices = associations[primary] ?: return null
        var orientation = ImageOrientation.NORMAL
        var mirrored = false
        for (index in indices) {
            val (type, start, end) = properties.getOrNull(index - 1) ?: continue
            if (end <= start) continue
            val value = meta.u8(start, end)
            when (type) {
                // Winkel in Vierteldrehungen gegen den Uhrzeigersinn.
                IROT -> orientation = orientation.then(
                    when (value and 3) {
                        1 -> ImageOrientation.ROTATE_270
                        2 -> ImageOrientation.ROTATE_180
                        3 -> ImageOrientation.ROTATE_90
                        else -> ImageOrientation.NORMAL
                    },
                )
                // „mode“ (HEIF Amd. 2, wie libheif und libavif): 0 = oben↔unten, 1 = links↔rechts.
                IMIR -> {
                    mirrored = true
                    val flip = if ((value and 1) == 0) ImageOrientation.FLIP_VERTICAL else ImageOrientation.FLIP_HORIZONTAL
                    orientation = orientation.then(flip)
                }
            }
        }
        return Transform(orientation, mirrored)
    }

    private fun parseIpma(buf: ByteArray, start: Int, end: Int, out: MutableMap<Long, MutableList<Int>>) {
        val version = buf.u8(start, end)
        val wideIndex = (buf.u24(start + 1, end) and 1) == 1
        var p = start + 4
        var entries = buf.u32(p, end)
        p += 4
        // Eine erfundene Anzahl endet spätestens am Ende der Box (u8/u16 werfen dann).
        while (entries-- > 0) {
            val item = if (version < 1) buf.u16(p, end).toLong().also { p += 2 } else buf.u32(p, end).also { p += 4 }
            val count = buf.u8(p++, end)
            val list = out.getOrPut(item) { ArrayList() }
            repeat(count) {
                list += if (wideIndex) (buf.u16(p, end) and 0x7FFF).also { p += 2 } else (buf.u8(p++, end) and 0x7F)
            }
        }
    }

    /** Ruft [block] für jede Box in buf[from, to) mit Typ und Nutzdatenbereich auf. */
    private inline fun boxes(buf: ByteArray, from: Int, to: Int, block: (type: Int, start: Int, end: Int) -> Unit) {
        var i = from
        while (i + 8 <= to) {
            val size32 = buf.u32(i, to)
            val type = buf.u32(i + 4, to).toInt()
            val (header, size) = when (size32) {
                0L -> 8 to (to - i).toLong()
                1L -> 16 to buf.u64(i + 8, to)
                else -> 8 to size32
            }
            // Mit dem Rest verglichen statt addiert: Eine erfundene Größe nahe Long.MAX_VALUE liefe sonst über, und es ginge
            // rückwärts weiter – endlos.
            if (size < header || size > to - i) return
            block(type, i + header, (i + size).toInt())
            i += size.toInt()
        }
    }

    private fun ByteArray.u8(at: Int, end: Int): Int {
        if (at < 0 || at >= end) throw IndexOutOfBoundsException("HEIF-Box zu kurz")
        return this[at].toInt() and 0xFF
    }

    private fun ByteArray.u16(at: Int, end: Int): Int = (u8(at, end) shl 8) or u8(at + 1, end)

    private fun ByteArray.u24(at: Int, end: Int): Int = (u8(at, end) shl 16) or u16(at + 1, end)

    private fun ByteArray.u32(at: Int, end: Int): Long = (u16(at, end).toLong() shl 16) or u16(at + 2, end).toLong()

    private fun ByteArray.u64(at: Int, end: Int): Long = (u32(at, end) shl 32) or u32(at + 4, end)

    private fun fourcc(s: String): Int = s.fold(0) { acc, c -> (acc shl 8) or c.code }

    private val FTYP = fourcc("ftyp")
    private val META = fourcc("meta")
    private val PITM = fourcc("pitm")
    private val IPRP = fourcc("iprp")
    private val IPCO = fourcc("ipco")
    private val IPMA = fourcc("ipma")
    private val IROT = fourcc("irot")
    private val IMIR = fourcc("imir")

    /** iPhone-HEIC mit vielen Kacheln haben meta-Boxen von einigen 10 KB; mehr ist kein Foto. */
    private const val MAX_META_BYTES = 4L * 1024 * 1024
    private const val MAX_TOP_LEVEL_BOXES = 32
}
