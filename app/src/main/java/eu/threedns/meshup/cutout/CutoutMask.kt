package eu.threedns.meshup.cutout

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Maske eines ausgeschnittenen Motivs (Deckkraft 0…255 je Pixel, Zeile für Zeile) – ohne Android, damit sie sich in
 * Unit-Tests prüfen lässt. Das Modell ([SubjectSegmenter]) liefert eine kleine Maske (etwa 320×320); [fromModel] skaliert sie
 * auf das Bild hoch und glättet die Kanten, [select] behält bei mehreren Motiven das angetippte, [brush] radiert bzw. stellt
 * mit dem Pinsel wieder her, [apply] setzt sie als Alphakanal in die Pixel.
 */
class CutoutMask(val width: Int, val height: Int, val alpha: ByteArray = ByteArray(width * height)) {
    init {
        require(width > 0 && height > 0 && alpha.size == width * height) { "Maske ${width}x$height passt nicht zu ${alpha.size}" }
    }

    operator fun get(x: Int, y: Int): Int = alpha[y * width + x].toInt() and 0xFF

    fun copy(): CutoutMask = CutoutMask(width, height, alpha.copyOf())

    /** Anteil der sichtbaren Pixel (Deckkraft ≥ 128). */
    fun coverage(): Float = alpha.count { (it.toInt() and 0xFF) >= 128 }.toFloat() / alpha.size

    /** Ganz voll (alles sichtbar) – Ausgangslage vor dem Freistellen. */
    fun fill(value: Int = 255): CutoutMask {
        alpha.fill(value.coerceIn(0, 255).toByte())
        return this
    }

    /**
     * Mit dem Pinsel bei ([cx], [cy]) im Radius [radius] (Pixel der Maske): [restore] = wieder sichtbar machen, sonst radieren.
     * Weicher Rand über [soft] (Anteil des Radius), damit die Kante nicht ausfranst.
     */
    fun brush(cx: Float, cy: Float, radius: Float, restore: Boolean, soft: Float = 0.25f) {
        if (radius <= 0f) return
        val inner = radius * (1f - soft.coerceIn(0f, 1f))
        val x0 = max(0, floor(cx - radius).toInt())
        val x1 = min(width - 1, (cx + radius).toInt() + 1)
        val y0 = max(0, floor(cy - radius).toInt())
        val y1 = min(height - 1, (cy + radius).toInt() + 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5f - cx
                val dy = y + 0.5f - cy
                val d = sqrt(dx * dx + dy * dy)
                if (d > radius) continue
                val strength = if (d <= inner) 1f else (radius - d) / (radius - inner).coerceAtLeast(1e-3f)
                val i = y * width + x
                val old = alpha[i].toInt() and 0xFF
                val new = if (restore) (old + (255 - old) * strength).roundToInt() else (old * (1f - strength)).roundToInt()
                alpha[i] = new.coerceIn(0, 255).toByte()
            }
        }
    }

    /** Pinselstrich von ([ax], [ay]) nach ([bx], [by]) – Abdrücke dicht genug, dass keine Lücken bleiben. */
    fun stroke(ax: Float, ay: Float, bx: Float, by: Float, radius: Float, restore: Boolean) {
        val dx = bx - ax
        val dy = by - ay
        val length = sqrt(dx * dx + dy * dy)
        val steps = max(1, (length / max(1f, radius / 3f)).toInt())
        for (s in 0..steps) {
            val t = s.toFloat() / steps
            brush(ax + dx * t, ay + dy * t, radius, restore)
        }
    }

    /**
     * Zusammenhängende Flächen (8er-Nachbarschaft) der sichtbaren Pixel (Deckkraft ≥ [threshold]) – je Pixel die Nummer seiner
     * Fläche (1…), 0 = Hintergrund. Für „Motiv antippen“: Bei mehreren Motiven behält [select] nur die angetippten.
     */
    fun components(threshold: Int = 128): IntArray {
        val labels = IntArray(width * height)
        var next = 0
        val stack = IntArray(width * height)
        for (start in labels.indices) {
            if (labels[start] != 0 || (alpha[start].toInt() and 0xFF) < threshold) continue
            next++
            var top = 0
            stack[top++] = start
            labels[start] = next
            while (top > 0) {
                val p = stack[--top]
                val px = p % width
                val py = p / width
                for (ny in max(0, py - 1)..min(height - 1, py + 1)) {
                    for (nx in max(0, px - 1)..min(width - 1, px + 1)) {
                        val q = ny * width + nx
                        if (labels[q] == 0 && (alpha[q].toInt() and 0xFF) >= threshold) {
                            labels[q] = next
                            stack[top++] = q
                        }
                    }
                }
            }
        }
        return labels
    }

    /** Wie viele getrennte Motive (Flächen ab [minShare] der Bildfläche – Krümel zählen nicht). */
    fun subjectCount(minShare: Float = 0.005f): Int {
        val labels = components()
        val counts = HashMap<Int, Int>()
        for (l in labels) if (l != 0) counts[l] = (counts[l] ?: 0) + 1
        val min = (width * height * minShare).toInt()
        return counts.values.count { it >= min }
    }

    /**
     * Nur das Motiv unter ([x], [y]) behalten (bzw. das nächstgelegene im Umkreis [reach], wenn daneben getippt wurde); der
     * weiche Rand ringsum (Deckkraft unter der Schwelle) bleibt, soweit er an dieses Motiv grenzt. false = dort ist keins.
     */
    fun select(x: Int, y: Int, reach: Int = max(width, height) / 20): Boolean {
        val labels = components()
        val label = nearestLabel(labels, x, y, reach) ?: return false
        // Halo: weiche Kantenpixel, die an das gewählte Motiv grenzen, bleiben; alles andere wird durchsichtig.
        val keep = BooleanArray(alpha.size) { labels[it] == label }
        val grown = keep.copyOf()
        repeat(3) {
            val before = grown.copyOf()
            for (i in alpha.indices) {
                if (before[i] || labels[i] != 0 || alpha[i].toInt() == 0) continue
                val px = i % width
                val py = i / width
                var near = false
                for (ny in max(0, py - 1)..min(height - 1, py + 1)) {
                    for (nx in max(0, px - 1)..min(width - 1, px + 1)) if (before[ny * width + nx]) near = true
                }
                if (near) grown[i] = true
            }
        }
        for (i in alpha.indices) if (!grown[i]) alpha[i] = 0
        return true
    }

    private fun nearestLabel(labels: IntArray, x: Int, y: Int, reach: Int): Int? {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        labels[cy * width + cx].takeIf { it != 0 }?.let { return it }
        var best: Int? = null
        var bestD = Int.MAX_VALUE
        for (ny in max(0, cy - reach)..min(height - 1, cy + reach)) {
            for (nx in max(0, cx - reach)..min(width - 1, cx + reach)) {
                val l = labels[ny * width + nx]
                if (l == 0) continue
                val d = (nx - cx) * (nx - cx) + (ny - cy) * (ny - cy)
                if (d < bestD && d <= reach * reach) {
                    bestD = d
                    best = l
                }
            }
        }
        return best
    }

    /** [other] hinzunehmen (pixelweises Maximum) – mehrere angetippte Motive. */
    fun union(other: CutoutMask) {
        require(other.width == width && other.height == height)
        for (i in alpha.indices) {
            val o = other.alpha[i].toInt() and 0xFF
            if (o > (alpha[i].toInt() and 0xFF)) alpha[i] = o.toByte()
        }
    }

    /** Pixel (ARGB, Zeile für Zeile, gleiche Größe) mit dieser Maske als Deckkraft – vorhandene Transparenz bleibt erhalten. */
    fun apply(pixels: IntArray): IntArray {
        require(pixels.size == alpha.size)
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val a = ((pixels[i] ushr 24) * (alpha[i].toInt() and 0xFF) + 127) / 255
            out[i] = (a shl 24) or (pixels[i] and 0x00FFFFFF)
        }
        return out
    }

    /** Ausschnitt ([left], [top], [w] × [h]) als neue Maske – nach dem Zuschneiden. */
    fun crop(left: Int, top: Int, w: Int, h: Int): CutoutMask {
        val out = CutoutMask(w, h)
        for (y in 0 until h) {
            val sy = (top + y).coerceIn(0, height - 1)
            for (x in 0 until w) out.alpha[y * w + x] = alpha[sy * width + (left + x).coerceIn(0, width - 1)]
        }
        return out
    }

    /** Um 90° im Uhrzeigersinn gedreht (wie das Bild beim Zuschneiden). */
    fun rotated(): CutoutMask {
        val out = CutoutMask(height, width)
        for (y in 0 until height) for (x in 0 until width) out.alpha[x * height + (height - 1 - y)] = alpha[y * width + x]
        return out
    }

    companion object {
        /**
         * Maske des Modells ([prob]: Wahrscheinlichkeit Vordergrund 0…1 je Pixel, [mw]×[mh]) auf das Bild ([width]×[height])
         * hochskaliert: bilinear vergrößert und mit einer weichen Schwelle ([low]…[high]) zu Deckkraft – so bleiben Kanten glatt,
         * ohne dass Hintergrund halb durchscheint. Nicht auf 0…1 gestreckt (anders als rembg): Ohne Motiv bliebe sonst Rauschen.
         */
        fun fromModel(prob: FloatArray, mw: Int, mh: Int, width: Int, height: Int, low: Float = 0.1f, high: Float = 0.9f): CutoutMask {
            require(prob.size == mw * mh)
            val out = CutoutMask(width, height)
            val sx = mw.toFloat() / width
            val sy = mh.toFloat() / height
            for (y in 0 until height) {
                val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (mh - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = min(mh - 1, y0 + 1)
                val ty = fy - y0
                for (x in 0 until width) {
                    val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (mw - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = min(mw - 1, x0 + 1)
                    val tx = fx - x0
                    val top = prob[y0 * mw + x0] * (1 - tx) + prob[y0 * mw + x1] * tx
                    val bottom = prob[y1 * mw + x0] * (1 - tx) + prob[y1 * mw + x1] * tx
                    val v = top * (1 - ty) + bottom * ty
                    out.alpha[y * width + x] = (smoothstep(low, high, v) * 255f).roundToInt().coerceIn(0, 255).toByte()
                }
            }
            return out
        }

        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }
    }
}
