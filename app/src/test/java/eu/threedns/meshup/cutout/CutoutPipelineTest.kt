package eu.threedns.meshup.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/** Automatisches Freistellen in zwei Stufen ([CutoutPipeline]) – Flächen, Saatpunkte, Abstände, Auswahl der besten Maske. */
class CutoutPipelineTest {
    private val side = CutoutPipeline.SALIENCY_SIDE

    /** Schätzung mit Rechtecken (links, oben, rechts, unten – exklusiv) als 0,9, sonst 0,1. */
    private fun saliency(vararg rects: IntArray): FloatArray {
        val p = FloatArray(side * side) { 0.1f }
        for (r in rects) for (y in r[1] until r[3]) for (x in r[0] until r[2]) p[y * side + x] = 0.9f
        return p
    }

    @Test
    fun keepsLargeComponentsBiggestFirstAndDropsCrumbs() {
        val p = saliency(intArrayOf(10, 10, 110, 110), intArrayOf(200, 200, 260, 260), intArrayOf(300, 5, 304, 9))
        val parts = CutoutPipeline.components(p, side)
        assertEquals(2, parts.size)
        assertEquals(100 * 100, parts[0].area)
        assertEquals(60 * 60, parts[1].area)
        // Ein Rechteck unter 15 % des größten fällt weg, auch wenn es über 2 % des Bilds liegt.
        val small = CutoutPipeline.components(saliency(intArrayOf(0, 0, 200, 200), intArrayOf(250, 250, 300, 300)), side)
        assertEquals(1, small.size)
        assertTrue(CutoutPipeline.components(FloatArray(side * side), side).isEmpty())
    }

    @Test
    fun distanceTransformMatchesBruteForce() {
        val n = 24
        val inside = BooleanArray(n * n) { i ->
            val x = i % n
            val y = i / n
            (x in 3..18 && y in 2..20) && !(x in 8..10 && y in 8..12)
        }
        val fast = CutoutPipeline.distanceTransform(inside, n)
        for (i in inside.indices) {
            val x = i % n
            val y = i / n
            val expected = if (!inside[i]) {
                0f
            } else {
                var best = Float.MAX_VALUE
                // Außerhalb: alle Pixel ohne Motiv und der Rand um das Bild (−1 und n).
                for (oy in -1..n) for (ox in -1..n) {
                    val outside = ox !in 0 until n || oy !in 0 until n || !inside[oy * n + ox]
                    if (outside) best = minOf(best, sqrt(((ox - x) * (ox - x) + (oy - y) * (oy - y)).toFloat()))
                }
                best
            }
            assertEquals("($x,$y)", expected, fast[i], 1e-4f)
        }
    }

    @Test
    fun seedsLieDeepInsideAndApart() {
        val parts = CutoutPipeline.components(saliency(intArrayOf(20, 100, 300, 160)), side)
        val seeds = CutoutPipeline.seeds(parts[0], side)
        assertEquals(3, seeds.size)
        for ((x, y) in seeds) {
            assertTrue(x * side in 20f..300f)
            assertTrue(y * side in 100f..160f)
        }
        // Der erste Saatpunkt liegt mittig in der Höhe (dort ist der Abstand zum Rand am größten).
        assertEquals(130f, seeds[0].second * side, 1.5f)
        val xs = seeds.map { it.first * side }.sorted()
        assertTrue(xs.zipWithNext().all { (a, b) -> b - a > 20f })
    }

    @Test
    fun withoutMagicTouchTheSaliencyStays() {
        val p = saliency(intArrayOf(100, 100, 200, 200))
        val out = CutoutPipeline.auto(p, { _, _ -> null })
        val t = CutoutPipeline.TOUCH_SIDE
        assertEquals(t * t, out.size)
        assertTrue(out[(t / 2) * t + t / 2] > 0.8f)
        assertTrue(out[5 * t + 5] < 0.2f)
    }

    @Test
    fun picksTheMagicTouchMaskThatMatchesTheComponent() {
        val t = CutoutPipeline.TOUCH_SIDE
        val p = saliency(intArrayOf(100, 100, 220, 220))
        // MagicTouch-Masken: die richtige deckt die Fläche (in 512²) ab, die falsche nur ein Eckchen.
        val good = FloatArray(t * t) { i ->
            val x = i % t * side / t
            val y = i / t * side / t
            if (x in 100 until 220 && y in 100 until 220) 1f else 0f
        }
        val bad = FloatArray(t * t) { i -> if (i % t < 20 && i / t < 20) 1f else 0f }
        var calls = 0
        val out = CutoutPipeline.auto(p, { _, _ -> (if (calls++ == 0) bad else good) })
        assertTrue(calls >= 2)
        assertTrue(out.contentEquals(good))
        assertTrue(CutoutPipeline.iou(good, CutoutPipeline.components(p, side)[0]) > 0.95f)
    }

    @Test
    fun poorMatchesFallBackToTheSaliency() {
        val t = CutoutPipeline.TOUCH_SIDE
        val p = saliency(intArrayOf(100, 100, 220, 220))
        val out = CutoutPipeline.auto(p, { _, _ -> FloatArray(t * t) })
        // Die Fläche bleibt sichtbar, obwohl MagicTouch nichts fand.
        assertTrue(out[(t / 2) * t + t / 2] > 0.8f)
    }
}
