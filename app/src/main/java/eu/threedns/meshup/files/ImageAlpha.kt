package eu.threedns.meshup.files

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.SequenceInputStream

/**
 * Kann ein Bild durchsichtige Stellen haben? Nur am Dateikopf, ohne die Pixel zu dekodieren – für das Anhangsraster:
 * Die Vorschaubilder des Systems sind JPEGs, Durchsichtiges erscheint darin schwarz. Nur Bilder, die wirklich einen
 * Alphakanal tragen, bekommen ein eigenes Vorschaubild; alle anderen behalten das schnelle des Systems.
 *
 * - PNG: Farbtyp mit Alpha (Graustufen+Alpha, RGBA) oder ein `tRNS`-Block vor den Bilddaten (durchsichtige Palette bzw.
 *   eine durchsichtige Farbe).
 * - WebP: verlustbehaftet ohne Alpha („VP8 “) nein; verlustfrei („VP8L“) nach dem Alpha-Bit im Kopf; erweitert („VP8X“)
 *   nach dem Alpha-Flag (auch bewegte WebP).
 * - Alles andere (JPEG, HEIF …): nein.
 *
 * Im Zweifel (Kopf abgeschnitten, ungewöhnlich viele Blöcke) ja – dann dekodiert die App selbst, das kostet nur Zeit.
 * Ohne Android – prüfbar.
 */
object ImageAlpha {
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)

    /** So viele Blöcke vor den Bilddaten liest [mayHaveAlpha] höchstens, danach gilt „vielleicht“. */
    private const val MAX_PNG_CHUNKS = 64

    /** Formate, für die sich die Frage stellt (MIME aus dem MediaStore). */
    fun candidate(mime: String?): Boolean = mime.equals("image/png", ignoreCase = true) || mime.equals("image/webp", ignoreCase = true)

    /** Liest nur den Kopf aus [input] (schließt ihn nicht). */
    fun mayHaveAlpha(input: InputStream): Boolean {
        val data = DataInputStream(input)
        val head = ByteArray(12)
        val read = data.readUpTo(head)
        return when {
            read >= 8 && head.copyOf(8).contentEquals(PNG_SIGNATURE) -> png(data, head.copyOfRange(8, read))
            read == 12 && head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WEBP" -> webp(data)
            else -> false
        }
    }

    /** PNG ab dem ersten Block; [already] = schon gelesene Bytes nach der Signatur. */
    private fun png(rest: DataInputStream, already: ByteArray): Boolean = try {
        val input = DataInputStream(SequenceInputStream(already.inputStream(), rest))
        var result: Boolean? = null
        var chunks = 0
        while (result == null && chunks++ < MAX_PNG_CHUNKS) {
            val length = input.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { input.readFully(it) }.ascii(0, 4)
            when (type) {
                "IHDR" -> {
                    val ihdr = ByteArray(13)
                    input.readFully(ihdr)
                    // Farbtyp 4 = Graustufen mit Alpha, 6 = RGBA; 0, 2 und 3 nur mit tRNS durchsichtig.
                    val colorType = ihdr[9].toInt()
                    if (colorType == 4 || colorType == 6) result = true
                    input.skipFully(length - 13 + 4)
                }
                "tRNS" -> result = true
                "IDAT", "IEND" -> result = false
                else -> input.skipFully(length + 4) // Daten und Prüfsumme
            }
        }
        result ?: true
    } catch (_: EOFException) {
        true
    }

    /** WebP ab dem ersten Block nach „RIFF….WEBP“. */
    private fun webp(input: DataInputStream): Boolean = try {
        val header = ByteArray(8).also { input.readFully(it) }
        when (header.ascii(0, 4)) {
            "VP8 " -> false
            "VP8L" -> {
                // Signatur 0x2f, dann 14 Bit Breite−1, 14 Bit Höhe−1, 1 Bit „Alpha benutzt“ (Little Endian).
                val b = ByteArray(5).also { input.readFully(it) }
                if (b[0] != 0x2f.toByte()) {
                    true
                } else {
                    val bits = (b[1].toInt() and 0xFF) or ((b[2].toInt() and 0xFF) shl 8) or ((b[3].toInt() and 0xFF) shl 16) or ((b[4].toInt() and 0xFF) shl 24)
                    (bits ushr 28) and 1 == 1
                }
            }
            "VP8X" -> (input.readUnsignedByte() and 0x10) != 0
            else -> true
        }
    } catch (_: EOFException) {
        true
    }

    private fun ByteArray.ascii(from: Int, count: Int) = String(this, from, count, Charsets.ISO_8859_1)

    private fun DataInputStream.readUpTo(buffer: ByteArray): Int {
        var read = 0
        while (read < buffer.size) {
            val n = read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    private fun DataInputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                // skip() darf 0 liefern, ohne am Ende zu sein: ein Byte lesen klärt es.
                if (read() < 0) throw EOFException()
                left--
            }
        }
    }
}
