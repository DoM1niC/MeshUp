package eu.threedns.meshup.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class BoundedReadTest {
    private fun bytes(n: Int) = ByteArray(n) { (it * 7).toByte() }

    /** Liefert je Aufruf höchstens [step] Bytes – wie ein Strom aus einem Anbieter, der stückweise liest. */
    private class Trickle(private val data: ByteArray, private val step: Int) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, step, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    @Test
    fun `kurzer Strom kommt ganz`() {
        val data = bytes(1000)
        assertArrayEquals(data, ByteArrayInputStream(data).readAtMost(5000))
    }

    @Test
    fun `langer Strom wird an der Grenze abgeschnitten`() {
        val data = bytes(100_000)
        assertArrayEquals(data.copyOf(40_001), ByteArrayInputStream(data).readAtMost(40_001))
    }

    @Test
    fun `genau so lang wie die Grenze`() {
        val data = bytes(4096)
        assertArrayEquals(data, ByteArrayInputStream(data).readAtMost(4096))
    }

    @Test
    fun `stueckweise gelieferte Bytes werden gesammelt`() {
        val data = bytes(50_000)
        assertArrayEquals(data.copyOf(33_333), Trickle(data, 7).readAtMost(33_333))
        assertArrayEquals(data, Trickle(data, 1000).readAtMost(60_000))
    }

    @Test
    fun `leer und Grenze null`() {
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readAtMost(10).size)
        assertEquals(0, ByteArrayInputStream(bytes(10)).readAtMost(0).size)
    }
}
