package eu.threedns.meshup.audio

import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Titel, Interpret und Album einer WAV-Datei aus dem RIFF-Abschnitt LIST/INFO (INAM, IART, IPRD) – den liest
 * MediaMetadataRetriever unter Android nicht. Der Abschnitt steht meist vor den Tondaten, manchmal dahinter; gelesen
 * wird nur, was [readAt] liefert (Kopf der Abschnitte und die INFO-Liste selbst). Rein, geprüft in WavInfoTest.
 */
object WavInfo {
    data class Info(val title: String?, val artist: String?, val album: String?)

    /** Höchstens so viele Abschnitte durchsehen und so viel INFO lesen. */
    private const val MAX_CHUNKS = 64
    private const val MAX_INFO = 64 * 1024

    /** [size]: Dateigröße; [readAt] liefert [length] Bytes ab [offset] (oder null). Null, wenn keine WAV mit INFO. */
    fun read(size: Long, readAt: (offset: Long, length: Int) -> ByteArray?): Info? {
        val head = readAt(0, 12) ?: return null
        if (head.size < 12 || ascii(head, 0) != "RIFF" || ascii(head, 8) != "WAVE") return null
        var pos = 12L
        repeat(MAX_CHUNKS) {
            if (pos + 8 > size) return null
            val header = readAt(pos, 8)?.takeIf { it.size == 8 } ?: return null
            val length = uint32(header, 4)
            if (ascii(header, 0) == "LIST" && length >= 4) {
                val type = readAt(pos + 8, 4)
                if (type != null && type.size == 4 && ascii(type, 0) == "INFO") {
                    val body = readAt(pos + 12, minOf(length - 4, MAX_INFO.toLong()).toInt()) ?: return null
                    return parse(body)
                }
            }
            // Abschnitte sind auf gerade Längen aufgefüllt.
            pos += 8 + length + (length and 1)
        }
        return null
    }

    /** Einträge der INFO-Liste: Kennung (4), Länge (4, little endian), Text (mit Null am Ende, aufgefüllt). */
    fun parse(body: ByteArray): Info? {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var i = 0
        while (i + 8 <= body.size) {
            val id = ascii(body, i)
            val length = uint32(body, i + 4)
            val end = minOf(body.size.toLong(), i + 8 + length).toInt()
            val text = text(body, i + 8, end)
            when (id) {
                "INAM" -> title = text
                "IART" -> artist = text
                "IPRD" -> album = text
            }
            val next = i.toLong() + 8 + length + (length and 1)
            if (next > body.size) break
            i = next.toInt()
        }
        return if (title == null && artist == null && album == null) null else Info(title, artist, album)
    }

    /** Text bis zur ersten Null; UTF-8, sonst Latin-1 (ältere Programme). */
    private fun text(bytes: ByteArray, from: Int, to: Int): String? {
        var end = from
        while (end < to && bytes[end] != 0.toByte()) end++
        if (end <= from) return null
        val raw = bytes.copyOfRange(from, end)
        val decoded = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(raw))
                .toString()
        } catch (e: CharacterCodingException) {
            String(raw, Charsets.ISO_8859_1)
        }
        return decoded.trim().takeIf { it.isNotEmpty() }
    }

    private fun ascii(bytes: ByteArray, at: Int): String =
        if (bytes.size < at + 4) "" else String(bytes, at, 4, Charsets.ISO_8859_1)

    private fun uint32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xff) or ((bytes[at + 1].toLong() and 0xff) shl 8) or
            ((bytes[at + 2].toLong() and 0xff) shl 16) or ((bytes[at + 3].toLong() and 0xff) shl 24)
}
