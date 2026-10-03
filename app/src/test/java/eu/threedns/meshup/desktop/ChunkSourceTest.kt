package eu.threedns.meshup.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class ChunkSourceTest {
    /** 10 Bytes in Blöcken zu 4: [0..3] [4..7] [8, 9]. */
    private val bytes = ByteArray(10) { it.toByte() }
    private val reads = mutableListOf<Int>()
    private val source = ChunkSource(bytes.size.toLong(), 4) { i ->
        reads += i
        bytes.copyOfRange(i * 4, minOf(bytes.size, i * 4 + 4))
    }

    private fun read(position: Long, length: Int, offset: Int = 0): Pair<Int, ByteArray> {
        val buffer = ByteArray(offset + length)
        return source.readAt(position, buffer, offset, length) to buffer
    }

    @Test
    fun readsAcrossChunkBoundaries() {
        val (n, buffer) = read(2, 7, offset = 1)
        assertEquals(7, n)
        assertArrayEquals(byteArrayOf(0, 2, 3, 4, 5, 6, 7, 8), buffer)
        assertEquals(listOf(0, 1, 2), reads)
    }

    @Test
    fun keepsTheLastChunk() {
        read(4, 2)
        read(6, 2)
        assertEquals(listOf(1), reads)
        assertEquals(10L, source.getSize())
    }

    @Test
    fun stopsAtTheEnd() {
        val (n, buffer) = read(8, 5)
        assertEquals(2, n)
        assertArrayEquals(byteArrayOf(8, 9, 0, 0, 0), buffer)
        assertEquals(-1, read(10, 4).first)
        assertEquals(0, read(3, 0).first)
    }

    @Test(expected = IOException::class)
    fun missingChunkFails() {
        ChunkSource(10, 4) { null }.readAt(0, ByteArray(4), 0, 4)
    }
}
