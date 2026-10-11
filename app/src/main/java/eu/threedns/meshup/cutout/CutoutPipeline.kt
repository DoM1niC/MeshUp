package eu.threedns.meshup.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Automatisches Freistellen in zwei Stufen – ohne Android, damit es sich in Unit-Tests prüfen lässt (Vorbild:
 * auto_pipeline_reference.py aus dem Modellvergleich, siehe docs/funktionen.md „Sticker“):
 *
 *  1. U²-Netp (320×320) schätzt, was das Motiv ist ([saliency], Wahrscheinlichkeit je Pixel).
 *  2. Daraus die zusammenhängenden Flächen ([components]: ab 2 % des Bilds bzw. 15 % der größten, höchstens drei) und je Fläche
 *     bis zu drei Saatpunkte ([seeds]: nacheinander die Punkte, die am weitesten im Inneren liegen).
 *  3. MagicTouch (512×512, „Motiv an diesem Punkt“) je Saatpunkt; es zählt der, dessen Maske die Fläche am besten trifft
 *     ([iou]). Unter 0,5 bleibt für diese Fläche die Schätzung aus Schritt 1.
 *  4. Ergebnis = pixelweises Maximum über die Flächen.
 *
 * MagicTouch zeichnet die Kanten (Haare, Fell) viel genauer als U²-Netp; ohne MagicTouch (nicht geladen) bleibt Schritt 1.
 */
object CutoutPipeline {
    /** Kantenlänge der Schätzung (U²-Netp) und der genauen Masken (MagicTouch). */
    const val SALIENCY_SIDE = 320
    const val TOUCH_SIDE = 512

    /** Eine Fläche des Motivs: je Pixel der Schätzung (320²) dazugehörig oder nicht, und ihre Größe. */
    class Component(val pixels: BooleanArray, val area: Int)

    /**
     * Zusammenhängende Flächen (8er-Nachbarschaft) über der Schwelle 0,5 in [prob] ([side]²), größte zuerst: nur die ab
     * [minShare] der Bildfläche und ab [relative] der größten, höchstens [maxCount].
     */
    fun components(prob: FloatArray, side: Int, minShare: Float = 0.02f, relative: Float = 0.15f, maxCount: Int = 3): List<Component> {
        val n = side * side
        require(prob.size == n)
        val labels = IntArray(n)
        val areas = ArrayList<Int>()
        val stack = IntArray(n)
        for (start in 0 until n) {
            if (labels[start] != 0 || prob[start] <= 0.5f) continue
            val label = areas.size + 1
            var top = 0
            var area = 0
            stack[top++] = start
            labels[start] = label
            while (top > 0) {
                val p = stack[--top]
                area++
                val px = p % side
                val py = p / side
                for (ny in max(0, py - 1)..min(side - 1, py + 1)) {
                    for (nx in max(0, px - 1)..min(side - 1, px + 1)) {
                        val q = ny * side + nx
                        if (labels[q] == 0 && prob[q] > 0.5f) {
                            labels[q] = label
                            stack[top++] = q
                        }
                    }
                }
            }
            areas += area
        }
        if (areas.isEmpty()) return emptyList()
        val largest = areas.max()
        val threshold = max(minShare * n, relative * largest)
        return areas.indices.filter { areas[it] >= threshold }.sortedByDescending { areas[it] }.take(maxCount).map { i ->
            val label = i + 1
            Component(BooleanArray(n) { labels[it] == label }, areas[i])
        }
    }

    /**
     * Bis zu [count] Saatpunkte in [component] ([side]²) als Anteile (0…1, Mitte des Pixels): nacheinander der Punkt mit dem
     * größten Abstand zum Rand der Fläche (der Bildrand zählt als Rand); nach jedem wird ein Kreis mit Radius 0,35·√Fläche
     * ausgespart, damit der nächste woanders liegt.
     */
    fun seeds(component: Component, side: Int, count: Int = 3): List<Pair<Float, Float>> {
        val dist = distanceTransform(component.pixels, side)
        val radius = 0.35f * sqrt(component.area.toFloat())
        val out = ArrayList<Pair<Float, Float>>()
        repeat(count) {
            var best = -1
            var bestValue = 0f
            for (i in dist.indices) if (dist[i] > bestValue) {
                bestValue = dist[i]
                best = i
            }
            if (best < 0) return out
            val bx = best % side
            val by = best / side
            out += (bx + 0.5f) / side to (by + 0.5f) / side
            val r2 = radius * radius
            val r = radius.toInt() + 1
            for (y in max(0, by - r)..min(side - 1, by + r)) {
                for (x in max(0, bx - r)..min(side - 1, bx + r)) {
                    val dx = (x - bx).toFloat()
                    val dy = (y - by).toFloat()
                    if (dx * dx + dy * dy <= r2) dist[y * side + x] = 0f
                }
            }
        }
        return out
    }

    /**
     * Euklidischer Abstand jedes Pixels der Fläche zum nächsten Pixel außerhalb (außerhalb des Bilds zählt als außerhalb);
     * exakt nach Felzenszwalb/Huttenlocher in zwei Durchgängen. 0 außerhalb der Fläche.
     */
    fun distanceTransform(inside: BooleanArray, side: Int): FloatArray {
        // Mit Rand von einem Pixel rechnen: Der Bildrand ist Hintergrund.
        val s = side + 2
        val f = FloatArray(s * s) { i ->
            val x = i % s - 1
            val y = i / s - 1
            if (x in 0 until side && y in 0 until side && inside[y * side + x]) INF else 0f
        }
        val column = FloatArray(s)
        val result = FloatArray(s)
        // Spalten, dann Zeilen.
        for (x in 0 until s) {
            for (y in 0 until s) column[y] = f[y * s + x]
            edt1d(column, result, s)
            for (y in 0 until s) f[y * s + x] = result[y]
        }
        for (y in 0 until s) {
            for (x in 0 until s) column[x] = f[y * s + x]
            edt1d(column, result, s)
            for (x in 0 until s) f[y * s + x] = result[x]
        }
        return FloatArray(side * side) { i -> sqrt(f[(i / side + 1) * s + (i % side + 1)]) }
    }

    /**
     * Quadratischer 1D-Abstand (untere Hülle der Parabeln, Felzenszwalb/Huttenlocher). Nur endliche Werte (< [INF]) bilden
     * Parabeln; gibt es keine, bleibt alles [INF].
     */
    private fun edt1d(f: FloatArray, d: FloatArray, n: Int) {
        val v = IntArray(n)
        val z = DoubleArray(n + 1)
        var k = -1
        for (q in 0 until n) {
            if (f[q] >= INF) continue
            if (k < 0) {
                k = 0
                v[0] = q
                z[0] = Double.NEGATIVE_INFINITY
                z[1] = Double.POSITIVE_INFINITY
                continue
            }
            var s = intersection(f, v[k], q)
            while (s <= z[k]) {
                k--
                s = intersection(f, v[k], q)
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = Double.POSITIVE_INFINITY
        }
        if (k < 0) {
            d.fill(INF, 0, n)
            return
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val p = v[k]
            d[q] = ((q - p).toDouble() * (q - p) + f[p]).toFloat()
        }
    }

    private fun intersection(f: FloatArray, p: Int, q: Int): Double =
        ((f[q] + q.toDouble() * q) - (f[p] + p.toDouble() * p)) / (2.0 * q - 2.0 * p)

    private const val INF = 1e12f

    /** Bilinear skaliert ([sw]×[sh] → [dw]×[dh]), Pixelmitten aufeinander. */
    fun resize(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val out = FloatArray(dw * dh)
        val sx = sw.toFloat() / dw
        val sy = sh.toFloat() / dh
        for (y in 0 until dh) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(sh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until dw) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = min(sw - 1, x0 + 1)
                val tx = fx - x0
                val top = src[y0 * sw + x0] * (1 - tx) + src[y0 * sw + x1] * tx
                val bottom = src[y1 * sw + x0] * (1 - tx) + src[y1 * sw + x1] * tx
                out[y * dw + x] = top * (1 - ty) + bottom * ty
            }
        }
        return out
    }

    /** Überdeckung (Schnitt durch Vereinigung) der Maske [touch] (512², > 0,5) mit [component] (320²). */
    fun iou(touch: FloatArray, component: Component): Float {
        val small = resize(touch, TOUCH_SIDE, TOUCH_SIDE, SALIENCY_SIDE, SALIENCY_SIDE)
        var both = 0
        var either = 0
        for (i in small.indices) {
            val a = small[i] > 0.5f
            val b = component.pixels[i]
            if (a && b) both++
            if (a || b) either++
        }
        return both.toFloat() / max(either, 1)
    }

    /** Fläche um [iterations] Pixel erweitert (8er-Nachbarschaft) – Rückfall: die Schätzung nur dort. */
    fun dilate(pixels: BooleanArray, side: Int, iterations: Int = 3): BooleanArray {
        var current = pixels
        repeat(iterations) {
            val next = current.copyOf()
            for (i in current.indices) {
                if (current[i]) continue
                val x = i % side
                val y = i / side
                loop@ for (ny in max(0, y - 1)..min(side - 1, y + 1)) {
                    for (nx in max(0, x - 1)..min(side - 1, x + 1)) {
                        if (current[ny * side + nx]) {
                            next[i] = true
                            break@loop
                        }
                    }
                }
            }
            current = next
        }
        return current
    }

    /**
     * Das ganze Verfahren: [saliency] = Schätzung (320²), [touch] = MagicTouch für einen Saatpunkt (Anteile 0…1) → Maske (512²)
     * bzw. null, wenn es nicht verfügbar ist. Ergebnis: Wahrscheinlichkeit je Pixel in 512² (ohne MagicTouch: die Schätzung
     * hochskaliert).
     */
    fun auto(saliency: FloatArray, touch: (Float, Float) -> FloatArray?, minIou: Float = 0.5f): FloatArray {
        val upscaled = { p: FloatArray -> resize(p, SALIENCY_SIDE, SALIENCY_SIDE, TOUCH_SIDE, TOUCH_SIDE) }
        val parts = components(saliency, SALIENCY_SIDE)
        if (parts.isEmpty()) return upscaled(saliency)
        val acc = FloatArray(TOUCH_SIDE * TOUCH_SIDE)
        for (part in parts) {
            var bestIou = -1f
            var best: FloatArray? = null
            for ((x, y) in seeds(part, SALIENCY_SIDE)) {
                val mask = touch(x, y) ?: break
                val score = iou(mask, part)
                if (score > bestIou) {
                    bestIou = score
                    best = mask
                }
            }
            val chosen = if (best != null && bestIou >= minIou) {
                best
            } else {
                val area = dilate(part.pixels, SALIENCY_SIDE)
                upscaled(FloatArray(saliency.size) { if (area[it]) saliency[it] else 0f })
            }
            for (i in acc.indices) if (chosen[i] > acc[i]) acc[i] = chosen[i]
        }
        return acc
    }
}
