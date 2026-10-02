package eu.threedns.meshup.data

import eu.threedns.meshup.ui.chat.ExifFormat
import eu.threedns.meshup.ui.components.initialsOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayOutputStream

class JpegMetadataTest {
    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    private fun jpeg(vararg segments: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        segments.forEach { out.write(it) }
        // Start of Scan mit Bilddaten (dürfen 0xFF enthalten) und End of Image.
        out.write(segment(0xDA, byteArrayOf(1, 2, 3)))
        out.write(byteArrayOf(0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    @Test
    fun removesExifXmpAndCommentsButKeepsImageData() {
        val jfif = segment(0xE0, "JFIF\u0000".toByteArray())
        val exif = segment(0xE1, "Exif\u0000\u0000GPS-Daten".toByteArray())
        val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x/>".toByteArray())
        val icc = segment(0xE2, "ICC_PROFILE\u0000profil".toByteArray())
        val other = segment(0xE2, "MPF\u0000".toByteArray())
        val comment = segment(0xFE, "Kommentar".toByteArray())
        val quant = segment(0xDB, ByteArray(65) { it.toByte() })
        val input = jpeg(jfif, exif, xmp, icc, other, comment, quant)
        val expected = jpeg(jfif, icc, quant)
        assertArrayEquals(expected, JpegMetadata.strip(input))
    }

    @Test
    fun leavesNonJpegAndBrokenDataUnchanged() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        assertSame(png, JpegMetadata.strip(png))
        // Länge zeigt über das Ende hinaus.
        val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x00, 1, 2)
        assertSame(broken, JpegMetadata.strip(broken))
    }
}

class ExifFormatTest {
    private val de = java.util.Locale.GERMANY
    private val en = java.util.Locale.US

    @Test
    fun exposureAperturesAndFocalLengths() {
        assertEquals("1/120 s", ExifFormat.exposure(1.0 / 120, de))
        assertEquals("2 s", ExifFormat.exposure(2.0, de))
        assertEquals("1,5 s", ExifFormat.exposure(1.5, de))
        assertEquals("f/1,8", ExifFormat.aperture(1.8, de))
        assertEquals("f/2", ExifFormat.aperture(2.0, de))
        assertEquals("4,4 mm (entspricht 26 mm)", ExifFormat.focal(4.38, 26, "%1\$s (entspricht %2\$d mm)", de))
        assertEquals("50 mm", ExifFormat.focal(50.0, 0, "%1\$s (entspricht %2\$d mm)", de))
        assertEquals("+0,3 EV", ExifFormat.bias(0.33, de))
        assertEquals("−1 EV", ExifFormat.bias(-1.0, de))
        assertEquals("4032 × 3024 (12,2 MP)", ExifFormat.resolution(4032, 3024, de))
    }

    @Test
    fun englishNumbersUseDecimalPoint() {
        assertEquals("1.5 s", ExifFormat.exposure(1.5, en))
        assertEquals("f/1.8", ExifFormat.aperture(1.8, en))
        assertEquals("f/2", ExifFormat.aperture(2.0, en))
        assertEquals("4.4 mm (26 mm equivalent)", ExifFormat.focal(4.38, 26, "%1\$s (%2\$d mm equivalent)", en))
        assertEquals("+0.3 EV", ExifFormat.bias(0.33, en))
        assertEquals("4032 × 3024 (12.2 MP)", ExifFormat.resolution(4032, 3024, en))
    }

    @Test
    fun cameraAndDate() {
        assertEquals("Google Pixel 9", ExifFormat.camera("Google", "Pixel 9"))
        assertEquals("Apple iPhone 15", ExifFormat.camera("Apple", "Apple iPhone 15"))
        assertEquals("Canon", ExifFormat.camera("Canon", null))
        assertNull(ExifFormat.camera(null, " "))
        assertEquals("01.10.2026, 16:21", ExifFormat.dateTime("2026:10:01 16:21:05", "dd.MM.yyyy, HH:mm", de))
        assertEquals("Oct 1, 2026, 16:21", ExifFormat.dateTime("2026:10:01 16:21:05", "MMM d, yyyy, HH:mm", en))
        assertNull(ExifFormat.dateTime("kein Datum", "dd.MM.yyyy, HH:mm", de))
    }
}

class ChatRulesTest {
    @Test
    fun initials() {
        assertEquals("L", initialsOf("Laura"))
        assertEquals("MS", initialsOf("Michael Schüler"))
        assertEquals("AB", initialsOf("anna maria bauer"))
        assertNull(initialsOf("~1a2b3c4d"))
        assertNull(initialsOf("  "))
        assertNull(initialsOf(null))
    }

    @Test
    fun searchPatternEscapesWildcards() {
        assertEquals("%hallo%", ChatRepository.likePattern("  hallo "))
        assertEquals("%100\\%%", ChatRepository.likePattern("100%"))
        assertEquals("%a\\_b%", ChatRepository.likePattern("a_b"))
        assertEquals("%c:\\\\x%", ChatRepository.likePattern("c:\\x"))
    }

    @Test
    fun disappearingTexts() {
        val day = 24 * 3600_000L
        val de = ResourceTexts.GERMAN
        assertEquals("Aus", ChatRepository.timerLabel(0, de))
        assertEquals("24 Stunden", ChatRepository.timerLabel(day, de))
        assertEquals("7 Tage", ChatRepository.timerLabel(7 * day, de))
        assertEquals("90 Tage", ChatRepository.timerLabel(90 * day, de))
        assertEquals("1 Stunde", ChatRepository.timerLabel(3600_000L, de))
        assertEquals("30 Minuten", ChatRepository.timerLabel(30 * 60_000L, de))
        assertEquals(
            "Du hast selbstlöschende Nachrichten aktiviert. Neue Nachrichten verschwinden nach 24 Stunden.",
            ChatRepository.timerText(null, day, de),
        )
        assertEquals(
            "Anna hat selbstlöschende Nachrichten aktiviert. Neue Nachrichten verschwinden nach 7 Tagen.",
            ChatRepository.timerText("Anna", 7 * day, de),
        )
        assertEquals("Anna hat selbstlöschende Nachrichten deaktiviert.", ChatRepository.timerText("Anna", 0, de))
        assertEquals("Du hast selbstlöschende Nachrichten deaktiviert.", ChatRepository.timerText(null, 0, de))
    }
}
