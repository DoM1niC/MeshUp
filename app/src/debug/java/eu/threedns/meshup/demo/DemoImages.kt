package eu.threedns.meshup.demo

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Nur Debug-Builds: Bilder für die Demodaten, vollständig selbst gemalt (Landschaften und abstrakte Profilbilder) –
 * keine Fotos, keine Gesichter, keine fremden Rechte. Gleicher [seed] = gleiches Bild, so sehen Bildschirmfotos bei
 * jeder Runde gleich aus.
 */
object DemoImages {
    /** [SNOW]: fast ganz weiß (Himmel und Schneefeld) – zum Prüfen der Bedienelemente des Status-Betrachters auf Hellem. */
    enum class Scene { LAKE_SUNSET, ALPINE_DAY, BEACH, CITY_NIGHT, FOREST_FOG, AURORA, SNOW }

    /** Motive für Profilbilder (Gruppen bekommen eigene, passend zum Thema). */
    enum class Motif { SUN_HILLS, PEAK, FLOWER, WAVES, PLANET, LEAF, MOON, BOKEH, HEART, MUSIC, HOUSE }

    fun jpeg(bitmap: Bitmap, quality: Int = 88): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    // ------------------------------------------------------------------ Landschaften

    fun scene(scene: Scene, width: Int, height: Int, seed: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = Random(seed)
        when (scene) {
            Scene.LAKE_SUNSET -> lakeSunset(c, width.toFloat(), height.toFloat(), r)
            Scene.ALPINE_DAY -> alpineDay(c, width.toFloat(), height.toFloat(), r)
            Scene.BEACH -> beach(c, width.toFloat(), height.toFloat(), r)
            Scene.CITY_NIGHT -> cityNight(c, width.toFloat(), height.toFloat(), r)
            Scene.FOREST_FOG -> forestFog(c, width.toFloat(), height.toFloat(), r)
            Scene.AURORA -> aurora(c, width.toFloat(), height.toFloat(), r)
            Scene.SNOW -> snow(c, width.toFloat(), height.toFloat(), r)
        }
        grain(c, width, height, r)
        return bmp
    }

    private fun paint(color: Int = Color.BLACK) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun vertical(c: Canvas, top: Float, bottom: Float, w: Float, colors: IntArray, positions: FloatArray? = null) {
        val p = paint().apply { shader = LinearGradient(0f, top, 0f, bottom, colors, positions, Shader.TileMode.CLAMP) }
        c.drawRect(0f, top, w, bottom, p)
    }

    private fun glow(c: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        val p = paint().apply {
            shader = RadialGradient(x, y, radius, intArrayOf(color, Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))), null, Shader.TileMode.CLAMP)
        }
        c.drawCircle(x, y, radius, p)
    }

    /**
     * Bergkamm als Höhenprofil (Mittelpunktverschiebung): [base] = mittlere Höhe des Kamms (y), [rough] = Ausschlag in
     * Pixeln. Liefert 2^[detail] + 1 Punkte über die ganze Breite.
     */
    private fun ridge(w: Float, base: Float, rough: Float, r: Random, detail: Int = 8, peaks: Float = 1f): FloatArray {
        val n = (1 shl detail) + 1
        val y = FloatArray(n)
        y[0] = base + (r.nextFloat() - 0.5f) * rough
        y[n - 1] = base + (r.nextFloat() - 0.5f) * rough
        var step = n - 1
        var amp = rough * peaks
        while (step > 1) {
            val half = step / 2
            var i = half
            while (i < n) {
                y[i] = (y[i - half] + y[i + half]) / 2 + (r.nextFloat() - 0.5f) * amp
                i += step
            }
            amp *= 0.55f
            step = half
        }
        return y
    }

    private fun ridgePath(w: Float, h: Float, ys: FloatArray, bottom: Float = h): Path {
        val path = Path()
        path.moveTo(0f, bottom)
        ys.forEachIndexed { i, y -> path.lineTo(w * i / (ys.size - 1), y) }
        path.lineTo(w, bottom)
        path.close()
        return path
    }

    private fun mix(a: Int, b: Int, t: Float): Int = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    private fun pine(c: Canvas, x: Float, ground: Float, height: Float, color: Int) {
        val p = paint(color)
        val path = Path()
        val layers = 5
        val width = height * 0.42f
        for (i in 0 until layers) {
            val top = ground - height + i * height * 0.17f
            val bottom = top + height * 0.34f
            val half = width * (0.35f + i * 0.16f) / 2
            path.moveTo(x, top)
            path.lineTo(x + half, bottom)
            path.lineTo(x - half, bottom)
            path.close()
        }
        c.drawPath(path, p)
        c.drawRect(x - height * 0.025f, ground - height * 0.12f, x + height * 0.025f, ground, p)
    }

    private fun lakeSunset(c: Canvas, w: Float, h: Float, r: Random) {
        val horizon = h * 0.6f
        vertical(c, 0f, horizon, w, intArrayOf(0xFF1B2450.toInt(), 0xFF5B3A78.toInt(), 0xFFD9667A.toInt(), 0xFFFFB35C.toInt()), floatArrayOf(0f, 0.38f, 0.75f, 1f))
        // Ein paar zarte Wolkenbänder im Abendlicht.
        val cloud = paint(0x55FFC7A0).apply { maskFilter = BlurMaskFilter(h * 0.012f, BlurMaskFilter.Blur.NORMAL) }
        repeat(5) {
            val y = h * (0.12f + r.nextFloat() * 0.3f)
            val x = w * r.nextFloat()
            c.drawRoundRect(RectF(x - w * 0.25f, y, x + w * 0.25f, y + h * 0.012f), h, h, cloud)
        }
        val sunX = w * 0.62f
        val sunY = horizon - h * 0.07f
        glow(c, sunX, sunY, h * 0.42f, 0x66FFD08A)
        glow(c, sunX, sunY, h * 0.16f, 0xAAFFE2A8.toInt())
        c.drawCircle(sunX, sunY, h * 0.055f, paint(0xFFFFF1C9.toInt()))
        // Drei Bergketten, hinten blass, vorn dunkel.
        val ridges = listOf(
            Triple(horizon - h * 0.16f, h * 0.18f, 0xFF8A5A88.toInt()),
            Triple(horizon - h * 0.09f, h * 0.14f, 0xFF5C3F6E.toInt()),
            Triple(horizon - h * 0.035f, h * 0.08f, 0xFF35284C.toInt()),
        )
        val shapes = ridges.map { (base, rough, color) -> ridge(w, base, rough, r) to color }
        shapes.forEach { (ys, color) -> c.drawPath(ridgePath(w, horizon, ys, horizon), paint(color)) }
        // See mit Spiegelung.
        vertical(c, horizon, h, w, intArrayOf(0xFFE89A72.toInt(), 0xFF6B4A7A.toInt(), 0xFF1E1F3E.toInt()), floatArrayOf(0f, 0.45f, 1f))
        c.save()
        c.scale(1f, -1f, 0f, horizon)
        shapes.forEach { (ys, color) ->
            c.drawPath(ridgePath(w, horizon, ys, horizon), paint(mix(color, 0x00000000, 0.55f)))
        }
        c.restore()
        // Glitzerstreifen der Sonne auf dem Wasser.
        val shimmer = paint()
        for (i in 0 until 46) {
            val t = i / 46f
            val y = horizon + (h - horizon) * t * t + 4
            val len = w * (0.02f + 0.16f * (1 - t)) * (0.4f + r.nextFloat())
            val x = sunX + (r.nextFloat() - 0.5f) * w * 0.12f * (1 + t * 2)
            shimmer.color = Color.argb((200 * (1 - t)).toInt().coerceIn(30, 200), 255, 226, 170)
            shimmer.strokeWidth = h * 0.004f * (1 + t)
            c.drawLine(x - len / 2, y, x + len / 2, y, shimmer)
        }
        // Ufer mit Tannen im Vordergrund.
        val shore = ridge(w, h * 0.93f, h * 0.05f, r, detail = 6)
        c.drawPath(ridgePath(w, h, shore), paint(0xFF120F22.toInt()))
        for (i in 0 until 9) {
            val x = if (i < 5) w * (0.01f + i * 0.045f + r.nextFloat() * 0.02f) else w * (0.82f + (i - 5) * 0.05f + r.nextFloat() * 0.02f)
            val ground = shore[(x / w * (shore.size - 1)).toInt().coerceIn(0, shore.size - 1)] + h * 0.01f
            pine(c, x, ground, h * (0.16f + r.nextFloat() * 0.14f), 0xFF0E0B1C.toInt())
        }
    }

    private fun alpineDay(c: Canvas, w: Float, h: Float, r: Random) {
        // Größen nach der kürzeren Seite – das Motiv taugt so für Foto, Hochformat (Status) und Banner.
        val u = min(w, h)
        val horizon = h * 0.62f
        vertical(c, 0f, horizon, w, intArrayOf(0xFF2F7FD0.toInt(), 0xFF7DB8EC.toInt(), 0xFFD5ECFA.toInt()), floatArrayOf(0f, 0.6f, 1f))
        val sunX = w * 0.2f
        val sunY = horizon * 0.22f
        glow(c, sunX, sunY, u * 0.35f, 0x66FFFFFF)
        c.drawCircle(sunX, sunY, u * 0.06f, paint(0xFFFFFDF2.toInt()))
        // Weiche Wolken aus überlappenden Kreisen.
        val cloud = paint(0xE6FFFFFF.toInt()).apply { maskFilter = BlurMaskFilter(u * 0.008f, BlurMaskFilter.Blur.NORMAL) }
        repeat(3) {
            val cx = w * (0.4f + r.nextFloat() * 0.55f)
            val cy = horizon * (0.12f + r.nextFloat() * 0.3f)
            val s = u * (0.035f + r.nextFloat() * 0.025f)
            for (k in 0 until 5) c.drawCircle(cx + (k - 2f) * s * 0.95f, cy + (if (k % 2 == 0) 0f else -s * 0.45f), s * (0.8f + r.nextFloat() * 0.4f), cloud)
        }
        // Gipfelkette mit Schneekappen, die dem Grat folgen; zum Tal hin dunstig.
        val far = ridge(w, horizon - u * 0.27f, u * 0.4f, r, detail = 6, peaks = 1.2f)
        c.drawPath(ridgePath(w, horizon, far, horizon), paint(0xFF8193AD.toInt()))
        val snowLine = horizon - u * 0.22f
        val snow = Path()
        far.forEachIndexed { i, y -> if (i == 0) snow.moveTo(0f, y) else snow.lineTo(w * i / (far.size - 1), y) }
        for (i in far.indices.reversed()) {
            val y = far[i]
            val depth = if (y < snowLine) (snowLine - y) * 0.55f + h * 0.01f * r.nextFloat() else 0f
            snow.lineTo(w * i / (far.size - 1), y + depth)
        }
        snow.close()
        c.drawPath(snow, paint(0xFFF3F7FB.toInt()))
        vertical(c, horizon - u * 0.25f, horizon, w, intArrayOf(0x00D5ECFA, 0x88D5ECFA.toInt()))
        val mid = ridge(w, horizon - u * 0.05f, u * 0.1f, r, detail = 7)
        c.drawPath(ridgePath(w, horizon + 2, mid, horizon + 2), paint(0xFF4F7A5A.toInt()))
        // Almwiese mit Hügeln.
        vertical(c, horizon, h, w, intArrayOf(0xFF6FAF4E.toInt(), 0xFF3E8A3A.toInt()))
        val hill = ridge(w, horizon + (h - horizon) * 0.2f, h * 0.06f, r, detail = 6)
        c.drawPath(ridgePath(w, h, hill), paint(0xFF5C9E43.toInt()))
        // Wanderweg in Fluchtperspektive: vorn breit, zum Berg hin schmal.
        val way = Path().apply {
            moveTo(w * 0.36f, h)
            cubicTo(w * 0.5f, h - (h - horizon) * 0.35f, w * 0.44f, horizon + (h - horizon) * 0.3f, w * 0.53f, horizon + (h - horizon) * 0.08f)
            lineTo(w * 0.545f, horizon + (h - horizon) * 0.08f)
            cubicTo(w * 0.5f, horizon + (h - horizon) * 0.3f, w * 0.64f, h - (h - horizon) * 0.35f, w * 0.6f, h)
            close()
        }
        c.drawPath(way, paint(0xFFE3D19C.toInt()))
        val near = ridge(w, h - (h - horizon) * 0.25f, h * 0.04f, r, detail = 6)
        c.save()
        c.clipPath(ridgePath(w, h, near))
        vertical(c, horizon, h, w, intArrayOf(0x00000000, 0x33183A16))
        c.restore()
        // Blumen in der Wiese, vorn größer.
        val colors = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFD54F.toInt(), 0xFFE57373.toInt(), 0xFFBA68C8.toInt())
        repeat((w * h / 9000).toInt()) {
            val t = r.nextFloat()
            val y = horizon + (h - horizon) * (0.15f + t * 0.85f)
            c.drawCircle(w * r.nextFloat(), y, u * 0.0035f * (0.6f + t * 2f), paint(colors[r.nextInt(colors.size)]))
        }
        repeat(4) {
            val x = w * (0.02f + r.nextFloat() * 0.22f)
            pine(c, x, h - (h - horizon) * (0.05f + r.nextFloat() * 0.2f), min(h * 0.3f, u * (0.28f + r.nextFloat() * 0.12f)), 0xFF1F4D2B.toInt())
        }
        repeat(3) {
            val x = w * (0.8f + r.nextFloat() * 0.18f)
            pine(c, x, h - (h - horizon) * (0.05f + r.nextFloat() * 0.2f), min(h * 0.3f, u * (0.3f + r.nextFloat() * 0.12f)), 0xFF1A4426.toInt())
        }
    }

    private fun beach(c: Canvas, w: Float, h: Float, r: Random) {
        val horizon = h * 0.48f
        vertical(c, 0f, horizon, w, intArrayOf(0xFF3A9AD9.toInt(), 0xFF8FD0F2.toInt(), 0xFFFBE7C6.toInt()), floatArrayOf(0f, 0.7f, 1f))
        glow(c, w * 0.72f, horizon - h * 0.1f, h * 0.35f, 0x55FFF3D6)
        c.drawCircle(w * 0.72f, horizon - h * 0.1f, h * 0.05f, paint(0xFFFFF8E7.toInt()))
        // Meer: tiefblau am Horizont, türkis zum Strand.
        val shore = h * 0.74f
        vertical(c, horizon, shore, w, intArrayOf(0xFF1F6FA8.toInt(), 0xFF2BA6B8.toInt(), 0xFF6FD6CF.toInt()), floatArrayOf(0f, 0.55f, 1f))
        val wave = paint(0x66FFFFFF).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        for (i in 0 until 26) {
            val t = i / 26f
            val y = horizon + (shore - horizon) * t
            wave.strokeWidth = h * (0.002f + 0.004f * t)
            val x = w * r.nextFloat()
            c.drawLine(x, y, x + w * (0.05f + 0.15f * t), y, wave)
        }
        // Sand mit Schaumkante.
        val sandTop = ridge(w, shore, h * 0.03f, r, detail = 6)
        c.drawPath(ridgePath(w, h, sandTop), paint().apply { shader = LinearGradient(0f, shore, 0f, h, 0xFFF3DDB0.toInt(), 0xFFE2BE86.toInt(), Shader.TileMode.CLAMP) })
        val foam = Path()
        sandTop.forEachIndexed { i, y -> if (i == 0) foam.moveTo(0f, y) else foam.lineTo(w * i / (sandTop.size - 1), y) }
        c.drawPath(foam, paint(0xDDFFFFFF.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = h * 0.012f })
        // Palme links im Vordergrund.
        val trunk = paint(0xFF5A3E2B.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = h * 0.028f; strokeCap = Paint.Cap.ROUND }
        val baseX = w * 0.12f
        val topX = w * 0.2f
        val topY = h * 0.2f
        c.drawPath(Path().apply { moveTo(baseX, h * 0.98f); quadTo(w * 0.06f, h * 0.55f, topX, topY) }, trunk)
        val leaf = paint(0xFF2E6B3A.toInt())
        for (k in 0 until 7) {
            val a = (-160 + k * 38) * PI / 180
            val len = h * (0.2f + r.nextFloat() * 0.06f)
            val ex = topX + cos(a).toFloat() * len
            val ey = topY + sin(a).toFloat() * len * 0.6f + len * 0.25f
            val p = Path().apply {
                moveTo(topX, topY)
                quadTo((topX + ex) / 2, topY - len * 0.25f, ex, ey)
                quadTo((topX + ex) / 2 + len * 0.05f, topY + len * 0.02f, topX, topY + h * 0.01f)
            }
            c.drawPath(p, leaf)
        }
        // Segelboot am Horizont.
        val boat = paint(0xFFFFFFFF.toInt())
        val bx = w * 0.58f
        val by = horizon + h * 0.04f
        c.drawPath(Path().apply { moveTo(bx, by - h * 0.08f); lineTo(bx + w * 0.03f, by - h * 0.01f); lineTo(bx, by - h * 0.01f); close() }, boat)
        c.drawRect(bx - w * 0.02f, by - h * 0.008f, bx + w * 0.035f, by, paint(0xFF22394D.toInt()))
    }

    private fun cityNight(c: Canvas, w: Float, h: Float, r: Random) {
        val horizon = h * 0.7f
        vertical(c, 0f, horizon, w, intArrayOf(0xFF070B22.toInt(), 0xFF1A1F4A.toInt(), 0xFF5A3C7A.toInt(), 0xFFB0577A.toInt()), floatArrayOf(0f, 0.45f, 0.8f, 1f))
        val star = paint(Color.WHITE)
        repeat(160) {
            star.alpha = 80 + r.nextInt(175)
            c.drawCircle(w * r.nextFloat(), horizon * 0.65f * r.nextFloat(), h * 0.0015f * (1 + r.nextFloat()), star)
        }
        glow(c, w * 0.8f, h * 0.16f, h * 0.15f, 0x55E8ECFF)
        c.drawCircle(w * 0.8f, h * 0.16f, h * 0.04f, paint(0xFFF2F4FF.toInt()))
        // Hochhäuser in zwei Reihen mit erleuchteten Fenstern.
        fun skyline(baseColor: Int, minH: Float, maxH: Float, windowAlpha: Int) {
            var x = -w * 0.02f
            while (x < w) {
                val bw = w * (0.04f + r.nextFloat() * 0.06f)
                val bh = h * (minH + r.nextFloat() * (maxH - minH))
                val top = horizon - bh
                c.drawRect(x, top, x + bw, horizon, paint(baseColor))
                if (r.nextFloat() < 0.25f) c.drawRect(x + bw * 0.45f, top - h * 0.04f, x + bw * 0.55f, top, paint(baseColor))
                val win = paint()
                val cols = (bw / (w * 0.012f)).toInt().coerceAtLeast(2)
                val rows = (bh / (h * 0.022f)).toInt()
                for (row in 0 until rows) for (col in 0 until cols) {
                    if (r.nextFloat() < 0.42f) {
                        win.color = if (r.nextFloat() < 0.8f) 0xFFFFD27A.toInt() else 0xFFBFE3FF.toInt()
                        win.alpha = windowAlpha - r.nextInt(60)
                        val wx = x + bw * (col + 0.3f) / cols
                        val wy = top + h * 0.012f + row * h * 0.022f
                        c.drawRect(wx, wy, wx + bw * 0.4f / cols, wy + h * 0.011f, win)
                    }
                }
                x += bw + w * 0.004f
            }
        }
        skyline(0xFF1C1E3C.toInt(), 0.18f, 0.4f, 150)
        skyline(0xFF0D0F24.toInt(), 0.08f, 0.26f, 230)
        // Fluss mit Spiegelung der Lichter.
        vertical(c, horizon, h, w, intArrayOf(0xFF2A2350.toInt(), 0xFF070A1C.toInt()))
        val light = paint()
        repeat(220) {
            val y = horizon + (h - horizon) * r.nextFloat()
            light.color = if (r.nextBoolean()) 0xFFFFC66B.toInt() else 0xFFE58AB0.toInt()
            light.alpha = (160 * (1 - (y - horizon) / (h - horizon))).toInt().coerceAtLeast(20)
            light.strokeWidth = h * 0.003f
            val x = w * r.nextFloat()
            c.drawLine(x, y, x + w * (0.005f + r.nextFloat() * 0.02f), y, light)
        }
    }

    private fun forestFog(c: Canvas, w: Float, h: Float, r: Random) {
        vertical(c, 0f, h, w, intArrayOf(0xFFF3E3C8.toInt(), 0xFFD9D2C3.toInt(), 0xFFB9C4BC.toInt()), floatArrayOf(0f, 0.5f, 1f))
        glow(c, w * 0.7f, h * 0.25f, h * 0.45f, 0x88FFF2D0.toInt())
        // Reihen von Tannen, jede weiter vorn dunkler und weniger im Nebel.
        val rows = 5
        for (row in 0 until rows) {
            val t = row / (rows - 1f)
            val ground = h * (0.5f + t * 0.42f)
            val color = mix(0xFFB6BDB6.toInt(), 0xFF1E3326.toInt(), t)
            val hill = ridge(w, ground, h * 0.05f, r, detail = 6)
            c.drawPath(ridgePath(w, h, hill), paint(color))
            var x = -w * 0.02f
            while (x < w * 1.02f) {
                val i = (x / w * (hill.size - 1)).toInt().coerceIn(0, hill.size - 1)
                pine(c, x, hill[i] + h * 0.01f, h * (0.12f + t * 0.22f) * (0.7f + r.nextFloat() * 0.5f), color)
                x += w * (0.025f + (1 - t) * 0.01f + r.nextFloat() * 0.03f)
            }
            // Nebelschleier zwischen den Reihen.
            vertical(c, ground - h * 0.12f, ground + h * 0.08f, w, intArrayOf(0x00F0EEE6, 0x55F0EEE6, 0x00F0EEE6))
        }
        // Sonnenstrahlen durch den Nebel.
        val ray = paint(0x22FFF4D6)
        for (k in 0 until 6) {
            val x = w * (0.45f + k * 0.08f)
            c.drawPath(Path().apply { moveTo(w * 0.7f, h * 0.25f); lineTo(x - w * 0.15f, h); lineTo(x - w * 0.08f, h); close() }, ray)
        }
    }

    private fun aurora(c: Canvas, w: Float, h: Float, r: Random) {
        vertical(c, 0f, h, w, intArrayOf(0xFF020815.toInt(), 0xFF07203A.toInt(), 0xFF0B2E3E.toInt()), floatArrayOf(0f, 0.6f, 1f))
        val star = paint(Color.WHITE)
        repeat(260) {
            star.alpha = 60 + r.nextInt(195)
            c.drawCircle(w * r.nextFloat(), h * 0.75f * r.nextFloat(), min(w, h) * 0.0018f * (1 + r.nextFloat()), star)
        }
        // Polarlicht: weiche, senkrecht verlaufende Vorhänge entlang einer Welle.
        val bands = listOf(0xFF3DFFB0.toInt() to 0.32f, 0xFF39D7FF.toInt() to 0.22f, 0xFFB46CFF.toInt() to 0.42f)
        for ((color, baseY) in bands) {
            val phase = r.nextFloat() * 6f
            val curtain = paint().apply { maskFilter = BlurMaskFilter(w * 0.01f, BlurMaskFilter.Blur.NORMAL) }
            val steps = 90
            for (i in 0 until steps) {
                val x = w * i / steps
                val y = h * baseY + sin(i * 0.11f + phase) * h * 0.06f + sin(i * 0.37f + phase) * h * 0.015f
                val height = h * (0.12f + 0.1f * (0.5f + 0.5f * sin(i * 0.23f + phase * 2)))
                curtain.shader = LinearGradient(0f, y - height, 0f, y, intArrayOf(0x00000000, mix(0x00000000, color, 0.35f), mix(0x00000000, color, 0.85f)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(x, y - height, x + w / steps * 1.6f, y + h * 0.01f, curtain)
            }
        }
        // Berge und gefrorener See.
        val ridgeY = ridge(w, h * 0.72f, h * 0.16f, r, peaks = 1.2f)
        c.drawPath(ridgePath(w, h, ridgeY), paint(0xFF07111C.toInt()))
        vertical(c, h * 0.84f, h, w, intArrayOf(0xFF0D3346.toInt(), 0xFF041019.toInt()))
        for (i in 0 until 7) pine(c, w * (0.04f + i * 0.04f + r.nextFloat() * 0.02f), h * (0.86f + r.nextFloat() * 0.03f), h * (0.08f + r.nextFloat() * 0.06f), 0xFF030A12.toInt())
    }

    /** Feines Korn – gemalte Flächen wirken sonst wie Vektorgrafik. */
    /**
     * Verschneite Ebene bei Hochnebel: oben weißer Himmel, unten weißes Schneefeld, dazwischen blasse Hügel und ein paar
     * dunkle Tannen – oben und unten fast reines Weiß, wo im Status-Betrachter Balken, Name und Antwortfeld liegen.
     */
    private fun snow(c: Canvas, w: Float, h: Float, r: Random) {
        val u = min(w, h)
        val horizon = h * 0.55f
        vertical(c, 0f, horizon, w, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFDFEFF.toInt(), 0xFFEEF3F8.toInt()), floatArrayOf(0f, 0.55f, 1f))
        val far = ridge(w, horizon - u * 0.08f, u * 0.12f, r, detail = 6)
        c.drawPath(ridgePath(w, horizon, far, horizon), paint(0xFFDCE3EB.toInt()))
        val near = ridge(w, horizon - u * 0.02f, u * 0.06f, r, detail = 6)
        c.drawPath(ridgePath(w, horizon + 2, near, horizon + 2), paint(0xFFE7ECF2.toInt()))
        vertical(c, horizon, h, w, intArrayOf(0xFFF1F5F9.toInt(), 0xFFFFFFFF.toInt()), floatArrayOf(0f, 0.35f))
        // Tannen am Horizont, nach hinten kleiner und blasser.
        repeat(9) {
            val x = w * (0.08f + r.nextFloat() * 0.84f)
            val size = u * (0.07f + r.nextFloat() * 0.09f)
            pine(c, x, horizon + size * 0.08f, size, mix(0xFF2E4636.toInt(), 0xFFB7C4BE.toInt(), r.nextFloat() * 0.6f))
        }
        // Schneeverwehungen: zarte bläuliche Schatten auf dem Feld.
        val drift = paint(0x22A9BCD0).apply { maskFilter = BlurMaskFilter(u * 0.02f, BlurMaskFilter.Blur.NORMAL) }
        repeat(4) {
            val y = horizon + (h - horizon) * (0.12f + r.nextFloat() * 0.3f)
            val x = w * r.nextFloat()
            c.drawOval(RectF(x - w * 0.35f, y, x + w * 0.35f, y + u * 0.025f), drift)
        }
    }

    private fun grain(c: Canvas, w: Int, h: Int, r: Random) {
        val p = paint()
        repeat(w * h / 90) {
            p.color = if (r.nextBoolean()) 0x0CFFFFFF else 0x0C000000
            c.drawPoint(r.nextFloat() * w, r.nextFloat() * h, p)
        }
    }

    // ------------------------------------------------------------------ Profilbilder

    /** Quadratisches Profilbild mit [motif] auf einem Verlauf aus [from] nach [to]. */
    fun avatar(motif: Motif, from: Int, to: Int, size: Int = 384, seed: Int = 1): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = size.toFloat()
        val r = Random(seed)
        c.drawRect(0f, 0f, s, s, paint().apply { shader = LinearGradient(0f, 0f, s, s, from, to, Shader.TileMode.CLAMP) })
        val white = paint(0xF2FFFFFF.toInt())
        val soft = paint(0x55FFFFFF)
        when (motif) {
            Motif.SUN_HILLS -> {
                glow(c, s * 0.5f, s * 0.46f, s * 0.42f, 0x66FFF3C4)
                c.drawCircle(s * 0.5f, s * 0.46f, s * 0.16f, paint(0xFFFFF0C2.toInt()))
                c.drawPath(ridgePath(s, s, ridge(s, s * 0.66f, s * 0.12f, r, detail = 5)), paint(mix(to, Color.BLACK, 0.25f)))
                c.drawPath(ridgePath(s, s, ridge(s, s * 0.78f, s * 0.08f, r, detail = 5)), paint(mix(to, Color.BLACK, 0.5f)))
            }
            Motif.PEAK -> {
                val p = Path().apply { moveTo(s * 0.08f, s * 0.82f); lineTo(s * 0.42f, s * 0.3f); lineTo(s * 0.56f, s * 0.48f); lineTo(s * 0.68f, s * 0.38f); lineTo(s * 0.95f, s * 0.82f); close() }
                c.drawPath(p, paint(mix(to, Color.BLACK, 0.35f)))
                val cap = Path().apply { moveTo(s * 0.42f, s * 0.3f); lineTo(s * 0.51f, s * 0.44f); lineTo(s * 0.46f, s * 0.42f); lineTo(s * 0.41f, s * 0.47f); lineTo(s * 0.35f, s * 0.41f); close() }
                c.drawPath(cap, white)
                c.drawCircle(s * 0.74f, s * 0.24f, s * 0.07f, paint(0xFFFFF4D0.toInt()))
            }
            Motif.FLOWER -> {
                val petal = paint(0xF2FFFFFF.toInt())
                for (k in 0 until 8) {
                    c.save()
                    c.rotate(k * 45f, s / 2, s / 2)
                    c.drawOval(RectF(s * 0.43f, s * 0.16f, s * 0.57f, s * 0.48f), petal)
                    c.restore()
                }
                c.drawCircle(s / 2, s / 2, s * 0.1f, paint(0xFFFFC542.toInt()))
            }
            Motif.WAVES -> {
                val wave = paint().apply { style = Paint.Style.STROKE; strokeWidth = s * 0.06f; strokeCap = Paint.Cap.ROUND }
                for (k in 0 until 4) {
                    wave.color = Color.argb(240 - k * 45, 255, 255, 255)
                    val y = s * (0.32f + k * 0.13f)
                    val path = Path().apply {
                        moveTo(s * 0.1f, y)
                        for (i in 0 until 4) rQuadTo(s * 0.1f, if (i % 2 == 0) -s * 0.07f else s * 0.07f, s * 0.2f, 0f)
                    }
                    c.drawPath(path, wave)
                }
            }
            Motif.PLANET -> {
                c.drawCircle(s / 2, s / 2, s * 0.22f, paint(0xFFFFE3B3.toInt()))
                c.drawCircle(s * 0.44f, s * 0.44f, s * 0.07f, paint(0x33FFFFFF))
                val ring = paint(0xEEFFFFFF.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = s * 0.035f }
                c.save()
                c.rotate(-20f, s / 2, s / 2)
                c.drawOval(RectF(s * 0.14f, s * 0.42f, s * 0.86f, s * 0.58f), ring)
                c.restore()
                repeat(12) { c.drawCircle(s * r.nextFloat(), s * r.nextFloat(), s * 0.008f, white) }
            }
            Motif.LEAF -> {
                val leaf = Path().apply { moveTo(s * 0.25f, s * 0.78f); cubicTo(s * 0.2f, s * 0.35f, s * 0.55f, s * 0.18f, s * 0.8f, s * 0.2f); cubicTo(s * 0.82f, s * 0.5f, s * 0.6f, s * 0.8f, s * 0.25f, s * 0.78f); close() }
                c.drawPath(leaf, white)
                c.drawPath(Path().apply { moveTo(s * 0.25f, s * 0.78f); quadTo(s * 0.5f, s * 0.5f, s * 0.74f, s * 0.26f) }, paint(mix(to, Color.WHITE, 0.2f)).apply { style = Paint.Style.STROKE; strokeWidth = s * 0.025f })
            }
            Motif.MOON -> {
                c.drawCircle(s * 0.5f, s * 0.5f, s * 0.24f, paint(0xFFFFF4D6.toInt()))
                c.drawCircle(s * 0.6f, s * 0.42f, s * 0.21f, paint().apply { shader = LinearGradient(0f, 0f, s, s, from, to, Shader.TileMode.CLAMP) })
                repeat(9) { c.drawCircle(s * (0.1f + r.nextFloat() * 0.8f), s * (0.1f + r.nextFloat() * 0.8f), s * (0.008f + r.nextFloat() * 0.01f), white) }
            }
            Motif.BOKEH -> repeat(9) {
                soft.color = Color.argb(70 + r.nextInt(90), 255, 255, 255)
                c.drawCircle(s * r.nextFloat(), s * r.nextFloat(), s * (0.08f + r.nextFloat() * 0.16f), soft)
            }
            Motif.HEART -> {
                val heart = Path().apply {
                    moveTo(s * 0.5f, s * 0.78f)
                    cubicTo(s * 0.12f, s * 0.52f, s * 0.2f, s * 0.2f, s * 0.5f, s * 0.36f)
                    cubicTo(s * 0.8f, s * 0.2f, s * 0.88f, s * 0.52f, s * 0.5f, s * 0.78f)
                    close()
                }
                c.drawPath(heart, white)
            }
            Motif.MUSIC -> {
                val note = paint(0xF2FFFFFF.toInt())
                c.drawOval(RectF(s * 0.24f, s * 0.6f, s * 0.42f, s * 0.74f), note)
                c.drawOval(RectF(s * 0.56f, s * 0.52f, s * 0.74f, s * 0.66f), note)
                c.drawRect(s * 0.385f, s * 0.3f, s * 0.42f, s * 0.67f, note)
                c.drawRect(s * 0.705f, s * 0.22f, s * 0.74f, s * 0.59f, note)
                c.drawPath(Path().apply { moveTo(s * 0.385f, s * 0.3f); lineTo(s * 0.74f, s * 0.22f); lineTo(s * 0.74f, s * 0.3f); lineTo(s * 0.385f, s * 0.38f); close() }, note)
            }
            Motif.HOUSE -> {
                val house = paint(0xF2FFFFFF.toInt())
                c.drawRect(s * 0.28f, s * 0.48f, s * 0.72f, s * 0.78f, house)
                c.drawPath(Path().apply { moveTo(s * 0.2f, s * 0.5f); lineTo(s * 0.5f, s * 0.24f); lineTo(s * 0.8f, s * 0.5f); close() }, house)
                c.drawRect(s * 0.45f, s * 0.6f, s * 0.55f, s * 0.78f, paint(mix(to, Color.BLACK, 0.2f)))
                c.drawPath(ridgePath(s, s, ridge(s, s * 0.84f, s * 0.04f, r, detail = 4)), paint(0x66FFFFFF))
            }
        }
        return bmp
    }
}
