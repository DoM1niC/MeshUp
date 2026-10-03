package eu.threedns.meshup.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/** WAV: Titel, Interpret und Album aus LIST/INFO – vor oder hinter den Tondaten, UTF-8 oder Latin-1. */
class WavInfoTest {
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun chunk(id: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write(le32(body.size))
        out.write(body)
        if (body.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun info(vararg entries: Pair<String, ByteArray>): ByteArray =
        chunk("LIST", "INFO".toByteArray() + entries.fold(ByteArray(0)) { acc, (id, text) -> acc + chunk(id, text + 0.toByte()) })

    private fun wav(vararg chunks: ByteArray): ByteArray {
        val body = "WAVE".toByteArray() + chunks.fold(ByteArray(0)) { acc, c -> acc + c }
        return "RIFF".toByteArray() + le32(body.size) + body
    }

    private val fmt = chunk("fmt ", ByteArray(16))
    private val data = chunk("data", ByteArray(1001) { (it % 7).toByte() })

    private fun read(bytes: ByteArray) = WavInfo.read(bytes.size.toLong()) { offset, length ->
        if (offset >= bytes.size) null else bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + length))
    }

    @Test
    fun infoBeforeTheData() {
        val file = wav(fmt, info("IART" to "Mikro Mesh".toByteArray(), "INAM" to "Studio Take 16".toByteArray(), "ISFT" to "Lavf".toByteArray()), data)
        assertEquals(WavInfo.Info("Studio Take 16", "Mikro Mesh", null), read(file))
    }

    @Test
    fun infoBehindTheDataAndOddLengths() {
        // Ungerade Länge der Tondaten (aufgefüllt) und ein Album.
        val file = wav(fmt, data, info("INAM" to "Nachspann".toByteArray(), "IPRD" to "Hörspiel".toByteArray(Charsets.UTF_8)))
        assertEquals(WavInfo.Info("Nachspann", null, "Hörspiel"), read(file))
    }

    @Test
    fun latin1FromOlderPrograms() {
        val file = wav(fmt, info("INAM" to "Größe".toByteArray(Charsets.ISO_8859_1)), data)
        assertEquals("Größe", read(file)?.title)
    }

    @Test
    fun nothingWithoutInfo() {
        assertNull(read(wav(fmt, data)))
        assertNull(read("ID3".toByteArray() + ByteArray(40)))
        assertNull(read(ByteArray(0)))
        // Nur Software-Angabe, keine Titel: nichts.
        assertNull(read(wav(fmt, info("ISFT" to "Lavf".toByteArray()), data)))
    }
}
