package eu.threedns.meshup.cutout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Maske des Sticker-Editors ([CutoutMask]): Pinsel, Motive wählen, Zuschnitt, Drehung, Hochskalieren. */
class CutoutMaskTest {
    /** Zwei getrennte Quadrate (links 10×10 ab 5,5, rechts 6×6 ab 30,20) in 50×40. */
    private fun twoSubjects(): CutoutMask {
        val m = CutoutMask(50, 40)
        for (y in 5 until 15) for (x in 5 until 15) m.alpha[y * 50 + x] = 255.toByte()
        for (y in 20 until 26) for (x in 30 until 36) m.alpha[y * 50 + x] = 255.toByte()
        return m
    }

    @Test
    fun eraseAndRestoreWithASoftEdge() {
        val m = CutoutMask(40, 40).fill()
        m.brush(20f, 20f, 8f, restore = false)
        assertEquals(0, m[20, 20])
        assertEquals(255, m[0, 0])
        // Am Rand des Pinsels nur teilweise radiert.
        val edge = m[27, 20]
        assertTrue("Rand $edge", edge in 1..254)
        m.brush(20f, 20f, 8f, restore = true)
        assertEquals(255, m[20, 20])
    }

    @Test
    fun strokesLeaveNoGaps() {
        val m = CutoutMask(100, 20).fill()
        m.stroke(5f, 10f, 95f, 10f, 3f, restore = false)
        for (x in 5..95) assertEquals("x=$x", 0, m[x, 10])
    }

    @Test
    fun countsSubjectsAndKeepsOnlyTheTappedOne() {
        val m = twoSubjects()
        assertEquals(2, m.subjectCount())
        assertTrue(m.select(32, 22))
        assertEquals(0, m[10, 10])
        assertEquals(255, m[32, 22])
        assertEquals(1, m.subjectCount())
    }

    @Test
    fun aTapNextToASubjectStillFindsIt() {
        val m = twoSubjects()
        assertTrue(m.select(16, 10, reach = 3))
        assertEquals(255, m[10, 10])
        assertEquals(0, m[32, 22])
        assertFalse(twoSubjects().select(45, 2, reach = 2))
    }

    @Test
    fun cropAndRotateFollowTheImage() {
        val m = twoSubjects()
        val c = m.crop(30, 20, 6, 6)
        assertEquals(36, c.alpha.count { it == 255.toByte() })
        val r = CutoutMask(3, 2, byteArrayOf(1, 2, 3, 4, 5, 6)).rotated()
        assertEquals(2, r.width)
        assertEquals(3, r.height)
        // Im Uhrzeigersinn: die linke Spalte (von unten nach oben) wird die oberste Zeile.
        assertArrayEquals(byteArrayOf(4, 1, 5, 2, 6, 3), r.alpha)
    }

    @Test
    fun applySetsAlphaAndKeepsColor() {
        val m = CutoutMask(2, 1, byteArrayOf(0, 255.toByte()))
        val out = m.apply(intArrayOf(0xFF112233.toInt(), 0x80445566.toInt()))
        assertEquals(0x00112233, out[0])
        assertEquals(0x80445566.toInt(), out[1])
    }

    @Test
    fun unionTakesTheMaximum() {
        val a = CutoutMask(2, 1, byteArrayOf(10, 200.toByte()))
        a.union(CutoutMask(2, 1, byteArrayOf(100, 50)))
        assertArrayEquals(byteArrayOf(100, 200.toByte()), a.alpha)
    }

    @Test
    fun modelMaskIsScaledWithASoftThreshold() {
        // Links Hintergrund, rechts Motiv – hochskaliert auf 40×10.
        val prob = floatArrayOf(0f, 0f, 1f, 1f)
        val m = CutoutMask.fromModel(prob, 4, 1, 40, 10)
        assertEquals(0, m[0, 5])
        assertEquals(255, m[39, 5])
        // Dazwischen ein weicher Übergang, keine Stufe.
        val mid = (0 until 40).map { m[it, 5] }
        assertTrue(mid.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(mid.any { it in 1..254 })
        // Ohne Motiv bleibt alles durchsichtig (kein Strecken auf 0…1 wie bei rembg).
        val none = CutoutMask.fromModel(FloatArray(4) { 0.05f }, 2, 2, 8, 8)
        assertEquals(0f, none.coverage(), 0f)
    }
}
