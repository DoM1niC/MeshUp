package eu.threedns.meshup.data

import java.io.ByteArrayOutputStream

/**
 * Entfernt Metadaten (EXIF, XMP, Kommentare) aus einem JPEG, ohne die Bilddaten neu zu
 * kodieren. Farbprofil (ICC) und JFIF/Adobe-Segmente bleiben, sonst kippen die Farben.
 */
object JpegMetadata {
    fun strip(jpeg: ByteArray): ByteArray {
        if (jpeg.size < 4 || jpeg[0] != FF || jpeg[1] != SOI) return jpeg
        val out = ByteArrayOutputStream(jpeg.size)
        out.write(jpeg, 0, 2)
        var i = 2
        while (i + 4 <= jpeg.size) {
            // Unerwarteter Aufbau: lieber unverändert lassen als ein kaputtes Bild liefern.
            if (jpeg[i] != FF) return jpeg
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xFF) {
                i++
                continue
            }
            if (marker == SOS) {
                out.write(jpeg, i, jpeg.size - i)
                return out.toByteArray()
            }
            val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (length < 2 || i + 2 + length > jpeg.size) return jpeg
            if (keep(marker, jpeg, i + 4, length - 2)) out.write(jpeg, i, 2 + length)
            i += 2 + length
        }
        return jpeg
    }

    private fun keep(marker: Int, data: ByteArray, offset: Int, size: Int): Boolean = when (marker) {
        0xE0, 0xEE -> true
        0xE2 -> startsWith(data, offset, size, "ICC_PROFILE")
        in 0xE1..0xEF, 0xFE -> false
        else -> true
    }

    private fun startsWith(data: ByteArray, offset: Int, size: Int, prefix: String): Boolean =
        size >= prefix.length && prefix.indices.all { data[offset + it] == prefix[it].code.toByte() }

    private const val FF = 0xFF.toByte()
    private const val SOI = 0xD8.toByte()
    private const val SOS = 0xDA
}
