package eu.threedns.meshup.ui.chat

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import eu.threedns.meshup.ui.components.Format
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Lesbare Angaben zu einem Bild: Kameradaten aus EXIF plus Größe; [location] = GPS (Breite, Länge). */
class ImageDetails(
    val camera: List<Pair<String, String>>,
    val file: List<Pair<String, String>>,
    val location: Pair<Double, Double>?,
    val altitude: Double?,
)

fun readImageDetails(path: String): ImageDetails {
    val f = File(path)
    val exif = runCatching { ExifInterface(f) }.getOrNull()
    val camera = mutableListOf<Pair<String, String>>()
    fun add(label: String, value: String?) {
        if (!value.isNullOrBlank()) camera += label to value.trim()
    }
    if (exif != null) {
        add("Aufgenommen", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(ExifFormat::dateTime))
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        add("Kamera", ExifFormat.camera(make, model))
        add("Objektiv", exif.getAttribute(ExifInterface.TAG_LENS_MODEL))
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { add("Belichtungszeit", ExifFormat.exposure(it)) }
        exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { add("Blende", ExifFormat.aperture(it)) }
        exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }?.let { add("ISO", it.toString()) }
        exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let {
            add("Brennweite", ExifFormat.focal(it, exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)))
        }
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, 0.0).takeIf { it != 0.0 }?.let { add("Belichtungskorrektur", ExifFormat.bias(it)) }
        exif.getAttribute(ExifInterface.TAG_FLASH)?.toIntOrNull()?.let { add("Blitz", if (it and 1 == 1) "Ausgelöst" else "Nicht ausgelöst") }
        exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE)?.toIntOrNull()?.let { add("Weißabgleich", if (it == 1) "Manuell" else "Automatisch") }
        add("Software", exif.getAttribute(ExifInterface.TAG_SOFTWARE))
        add("Urheber", exif.getAttribute(ExifInterface.TAG_ARTIST))
        add("Copyright", exif.getAttribute(ExifInterface.TAG_COPYRIGHT))
        add("Beschreibung", exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeFile(path, bounds) }
    val fileRows = buildList {
        if (bounds.outWidth > 0) add("Auflösung" to ExifFormat.resolution(bounds.outWidth, bounds.outHeight))
        if (f.exists()) add("Dateigröße" to Format.bytes(f.length()))
        bounds.outMimeType?.let { add("Format" to it.removePrefix("image/").uppercase()) }
    }
    val latLong = exif?.latLong?.takeIf { it.size == 2 && !(it[0] == 0.0 && it[1] == 0.0) }
    return ImageDetails(
        camera = camera,
        file = fileRows,
        location = latLong?.let { it[0] to it[1] },
        altitude = exif?.getAltitude(Double.NaN)?.takeIf { !it.isNaN() },
    )
}

/** Formatierung der Kameradaten — deutsch, wie in Galerie-Apps üblich. */
object ExifFormat {
    fun exposure(seconds: Double): String = when {
        seconds >= 1 -> "${decimal(seconds, 1)} s"
        else -> "1/${(1 / seconds).roundToInt()} s"
    }

    fun aperture(f: Double): String = "f/${decimal(f, 1)}"

    fun focal(mm: Double, mm35: Int): String = "${decimal(mm, 1)} mm" + if (mm35 > 0) " (entspricht $mm35 mm)" else ""

    fun bias(ev: Double): String = (if (ev > 0) "+" else "−") + "${decimal(abs(ev), 1)} EV"

    fun resolution(width: Int, height: Int): String = "$width × $height (${decimal(width.toDouble() * height / 1_000_000, 1)} MP)"

    /** „Apple iPhone 15" bleibt, „samsung" + „SM-S918B" wird „samsung SM-S918B", „Google" + „Pixel 9" wird „Google Pixel 9". */
    fun camera(make: String?, model: String?): String? = when {
        model.isNullOrBlank() -> make?.takeIf { it.isNotBlank() }
        make.isNullOrBlank() || model.startsWith(make, ignoreCase = true) -> model
        else -> "$make $model"
    }

    /** EXIF „2026:10:01 16:21:05" → „01.10.2026, 16:21". */
    fun dateTime(raw: String): String? = runCatching {
        val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).apply { isLenient = false }.parse(raw.trim()) ?: return null
        SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY).format(date)
    }.getOrNull()

    private fun decimal(v: Double, digits: Int): String =
        String.format(Locale.GERMANY, "%.${digits}f", v).let { if (it.endsWith(",0")) it.dropLast(2) else it }
}
