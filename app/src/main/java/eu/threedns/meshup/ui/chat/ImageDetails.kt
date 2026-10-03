package eu.threedns.meshup.ui.chat

import androidx.annotation.StringRes
import androidx.exifinterface.media.ExifInterface
import eu.threedns.meshup.R
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.util.Strings
import java.io.File
import java.text.DecimalFormatSymbols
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
    fun add(@StringRes label: Int, value: String?) {
        if (!value.isNullOrBlank()) camera += Strings.get(label) to value.trim()
    }
    if (exif != null) {
        val datePattern = Strings.get(R.string.chat_exif_date_pattern)
        add(R.string.chat_exif_taken, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { ExifFormat.dateTime(it, datePattern) })
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        add(R.string.chat_camera, ExifFormat.camera(make, model))
        add(R.string.chat_exif_lens, exif.getAttribute(ExifInterface.TAG_LENS_MODEL))
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { add(R.string.chat_exif_exposure, ExifFormat.exposure(it)) }
        exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { add(R.string.chat_exif_aperture, ExifFormat.aperture(it)) }
        exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }?.let { add(R.string.chat_exif_iso, it.toString()) }
        exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let {
            val mm35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
            add(R.string.chat_exif_focal, ExifFormat.focal(it, mm35, Strings.get(R.string.chat_exif_focal_35mm)))
        }
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, 0.0).takeIf { it != 0.0 }?.let { add(R.string.chat_exif_bias, ExifFormat.bias(it)) }
        exif.getAttribute(ExifInterface.TAG_FLASH)?.toIntOrNull()?.let {
            add(R.string.chat_exif_flash, Strings.get(if (it and 1 == 1) R.string.chat_exif_flash_fired else R.string.chat_exif_flash_not_fired))
        }
        exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE)?.toIntOrNull()?.let {
            add(R.string.chat_exif_white_balance, Strings.get(if (it == 1) R.string.chat_exif_wb_manual else R.string.chat_exif_wb_auto))
        }
        add(R.string.chat_exif_software, exif.getAttribute(ExifInterface.TAG_SOFTWARE))
        add(R.string.chat_exif_artist, exif.getAttribute(ExifInterface.TAG_ARTIST))
        add(R.string.chat_exif_copyright, exif.getAttribute(ExifInterface.TAG_COPYRIGHT))
        add(R.string.chat_exif_description, exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
    }
    // Auflösung wie angezeigt: ein gedrehtes Hochformat ist 3000 × 4000, nicht 4000 × 3000.
    val header = runCatching { OrientedImages.header(f) }.getOrNull()
    val fileRows = buildList {
        if (header != null) add(Strings.get(R.string.chat_exif_resolution) to ExifFormat.resolution(header.width, header.height))
        if (f.exists()) add(Strings.get(R.string.chat_exif_file_size) to Format.bytes(f.length()))
        header?.mimeType?.let { add(Strings.get(R.string.chat_exif_format) to it.removePrefix("image/").uppercase()) }
    }
    val latLong = exif?.latLong?.takeIf { it.size == 2 && !(it[0] == 0.0 && it[1] == 0.0) }
    return ImageDetails(
        camera = camera,
        file = fileRows,
        location = latLong?.let { it[0] to it[1] },
        altitude = exif?.getAltitude(Double.NaN)?.takeIf { !it.isNaN() },
    )
}

/**
 * Formatierung der Kameradaten wie in Galerie-Apps — Zahlen nach [Locale] (Vorgabe: Systemsprache).
 * Ohne Android-Ressourcen, damit es sich im JVM-Test prüfen lässt: Sprachabhängige Vorlagen
 * kommen als Parameter herein.
 */
object ExifFormat {
    fun exposure(seconds: Double, locale: Locale = Locale.getDefault()): String = when {
        seconds >= 1 -> "${decimal(seconds, 1, locale)} s"
        else -> "1/${(1 / seconds).roundToInt()} s"
    }

    fun aperture(f: Double, locale: Locale = Locale.getDefault()): String = "f/${decimal(f, 1, locale)}"

    /** [equivalent] = Vorlage für die Kleinbild-Angabe mit Brennweite und Kleinbild-mm, z. B. „%1$s (entspricht %2$d mm)“. */
    fun focal(mm: Double, mm35: Int, equivalent: String, locale: Locale = Locale.getDefault()): String {
        val text = "${decimal(mm, 1, locale)} mm"
        return if (mm35 > 0) String.format(locale, equivalent, text, mm35) else text
    }

    fun bias(ev: Double, locale: Locale = Locale.getDefault()): String = (if (ev > 0) "+" else "−") + "${decimal(abs(ev), 1, locale)} EV"

    fun resolution(width: Int, height: Int, locale: Locale = Locale.getDefault()): String =
        "$width × $height (${decimal(width.toDouble() * height / 1_000_000, 1, locale)} MP)"

    /** „Apple iPhone 15" bleibt, „samsung" + „SM-S918B" wird „samsung SM-S918B", „Google" + „Pixel 9" wird „Google Pixel 9". */
    fun camera(make: String?, model: String?): String? = when {
        model.isNullOrBlank() -> make?.takeIf { it.isNotBlank() }
        make.isNullOrBlank() || model.startsWith(make, ignoreCase = true) -> model
        else -> "$make $model"
    }

    /** EXIF „2026:10:01 16:21:05" mit [pattern] „dd.MM.yyyy, HH:mm" → „01.10.2026, 16:21". */
    fun dateTime(raw: String, pattern: String, locale: Locale = Locale.getDefault()): String? = runCatching {
        val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).apply { isLenient = false }.parse(raw.trim()) ?: return null
        SimpleDateFormat(pattern, locale).format(date)
    }.getOrNull()

    /** Dezimalzahl mit Trennzeichen der Sprache; eine Null am Ende („,0“ bzw. „.0“) fällt weg. */
    private fun decimal(v: Double, digits: Int, locale: Locale): String {
        val text = String.format(locale, "%.${digits}f", v)
        val zero = "${DecimalFormatSymbols.getInstance(locale).decimalSeparator}0"
        return if (text.endsWith(zero)) text.dropLast(zero.length) else text
    }
}
