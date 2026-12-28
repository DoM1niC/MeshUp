package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import androidx.annotation.StringRes
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.core.text.util.LocalePreferences
import eu.threedns.meshup.R
import eu.threedns.meshup.integrations.Weather
import eu.threedns.meshup.integrations.WeatherKind
import eu.threedns.meshup.util.Strings
import kotlin.math.cos
import kotlin.math.sin

/**
 * Karte mit dem Wetter eines Orts, eingebrannt wie die Musikkarte ([MusicCard]): eine Ebene im Editor ([ID]), ein Tipp wechselt
 * zwischen breit und 1:1.
 */
internal object WeatherCard {
    const val ID = "wetter-karte"

    private const val WIDTH = 960
    private const val HEIGHT = 240
    private const val PAD = 32f
    private const val SQUARE_PAD = 64f
    private const val SOFT = 0xE0FFFFFF.toInt()

    @StringRes
    fun label(kind: WeatherKind): Int = when (kind) {
        WeatherKind.CLEAR -> R.string.weather_clear
        WeatherKind.PARTLY_CLOUDY -> R.string.weather_partly_cloudy
        WeatherKind.CLOUDY -> R.string.weather_cloudy
        WeatherKind.FOG -> R.string.weather_fog
        WeatherKind.WIND -> R.string.weather_wind
        WeatherKind.RAIN -> R.string.weather_rain
        WeatherKind.SLEET -> R.string.weather_sleet
        WeatherKind.SNOW -> R.string.weather_snow
        WeatherKind.HAIL -> R.string.weather_hail
        WeatherKind.THUNDER -> R.string.weather_thunder
    }

    /** Grad in der Einheit, die am Gerät eingestellt bzw. im Land üblich ist. */
    private fun degrees(celsius: Double): String {
        val fahrenheit = LocalePreferences.getTemperatureUnit() == LocalePreferences.TemperatureUnit.FAHRENHEIT
        return "${Weather.degrees(celsius, fahrenheit)}°".replace('-', '−')
    }

    private fun range(weather: Weather): String = listOfNotNull(weather.high?.let { "↑ ${degrees(it)}" }, weather.low?.let { "↓ ${degrees(it)}" }).joinToString("  ")

    fun render(weather: Weather, square: Boolean): Bitmap = if (square) renderSquare(weather) else renderWide(weather)

    private fun renderWide(weather: Weather): Bitmap {
        val out = createBitmap(WIDTH, HEIGHT)
        val canvas = Canvas(out)
        background(canvas, weather, RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()), 52f)
        val side = HEIGHT - 2 * PAD
        WeatherIcon.draw(canvas, weather.kind, weather.night, RectF(PAD, PAD, PAD + side, PAD + side))
        val now = MusicCard.line(degrees(weather.celsius), 116f, bold = true, color = android.graphics.Color.WHITE, 400, 1, Layout.Alignment.ALIGN_NORMAL)
        val nowLeft = PAD + side + 20f
        canvas.withTranslation(nowLeft, (HEIGHT - now.height) / 2f) { now.draw(this) }
        val left = nowLeft + now.getLineWidth(0) + 32f
        val room = (WIDTH - left - PAD).toInt()
        // Lange Ortsnamen kleiner auf zwei Zeilen statt abgeschnitten.
        val short = MusicCard.width(weather.place.name, 52f, bold = true) <= room
        val lines = listOf(
            MusicCard.line(weather.place.name, if (short) 52f else 42f, bold = true, color = android.graphics.Color.WHITE, room, if (short) 1 else 2, Layout.Alignment.ALIGN_NORMAL),
            MusicCard.line(Strings.get(label(weather.kind)), 38f, bold = false, color = SOFT, room, 1, Layout.Alignment.ALIGN_NORMAL),
            MusicCard.line(range(weather), 38f, bold = false, color = SOFT, room, 1, Layout.Alignment.ALIGN_NORMAL),
        ).filter { it.text.isNotEmpty() }
        var y = (HEIGHT - lines.sumOf { it.height }) / 2f
        for (l in lines) {
            canvas.withTranslation(left, y) { l.draw(this) }
            y += l.height
        }
        return out
    }

    private fun renderSquare(weather: Weather): Bitmap {
        val out = createBitmap(WIDTH, WIDTH)
        val canvas = Canvas(out)
        val side = WIDTH.toFloat()
        background(canvas, weather, RectF(0f, 0f, side, side), 72f)
        val room = (side - 2 * SQUARE_PAD).toInt()
        val place = MusicCard.line(weather.place.name, 76f, bold = true, color = android.graphics.Color.WHITE, room, 2, Layout.Alignment.ALIGN_NORMAL)
        val kind = MusicCard.line(Strings.get(label(weather.kind)), 54f, bold = false, color = SOFT, room, 1, Layout.Alignment.ALIGN_NORMAL)
        val range = MusicCard.line(range(weather), 54f, bold = false, color = SOFT, room, 1, Layout.Alignment.ALIGN_NORMAL)
        val now = MusicCard.line(degrees(weather.celsius), 250f, bold = true, color = android.graphics.Color.WHITE, room, 1, Layout.Alignment.ALIGN_NORMAL)
        // Ohne Ortsnamen rückt die Wetterlage nach oben.
        val placeHeight = if (weather.place.name.isEmpty()) 0 else place.height + 4
        canvas.withTranslation(SQUARE_PAD, SQUARE_PAD) { place.draw(this) }
        canvas.withTranslation(SQUARE_PAD, SQUARE_PAD + placeHeight) { kind.draw(this) }
        val rangeTop = side - SQUARE_PAD - range.height
        canvas.withTranslation(SQUARE_PAD, rangeTop) { range.draw(this) }
        val nowTop = rangeTop - now.height
        canvas.withTranslation(SQUARE_PAD, nowTop) { now.draw(this) }
        // Das Symbol rechts daneben, unter den Zeilen oben und höchstens so breit, wie neben der Temperatur Platz ist.
        val top = SQUARE_PAD + placeHeight + kind.height + 24
        val size = minOf(side - SQUARE_PAD - top, room - now.getLineWidth(0) - 24, 440f)
        val iconTop = (top + side - SQUARE_PAD - size) / 2
        WeatherIcon.draw(canvas, weather.kind, weather.night, RectF(side - SQUARE_PAD - size, iconTop, side - SQUARE_PAD, iconTop + size))
        return out
    }

    private fun background(canvas: Canvas, weather: Weather, box: RectF, radius: Float) {
        val (from, to) = colors(weather.kind, weather.night)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(box.left, box.top, box.right, box.bottom, from, to, Shader.TileMode.CLAMP) }
        canvas.drawRoundRect(box, radius, radius, paint)
    }

    /** Himmel zur Wetterlage, dunkel genug für weiße Schrift. */
    fun colors(kind: WeatherKind, night: Boolean): Pair<Int, Int> = when (kind) {
        WeatherKind.CLEAR -> if (night) 0xFF0B1437 to 0xFF2B3A7A else 0xFF1566C4 to 0xFF3C8FDB
        WeatherKind.PARTLY_CLOUDY -> if (night) 0xFF141B38 to 0xFF3A4569 else 0xFF2A659F to 0xFF5788B4
        WeatherKind.CLOUDY -> if (night) 0xFF1D2530 to 0xFF3C4858 else 0xFF475869 to 0xFF6C7F90
        WeatherKind.FOG -> if (night) 0xFF232A31 to 0xFF48525B else 0xFF55616C to 0xFF76838E
        WeatherKind.WIND -> if (night) 0xFF14252F to 0xFF35525F else 0xFF33637A to 0xFF55869B
        WeatherKind.RAIN, WeatherKind.HAIL -> if (night) 0xFF101C2C to 0xFF2D4560 else 0xFF28455F to 0xFF4D7090
        WeatherKind.SLEET, WeatherKind.SNOW -> if (night) 0xFF1A2A45 to 0xFF44608A else 0xFF406285 to 0xFF688CAE
        WeatherKind.THUNDER -> if (night) 0xFF15122A to 0xFF3B3158 else 0xFF2A2540 to 0xFF5A4B7A
    }.let { (a, b) -> a.toInt() to b.toInt() }
}

/** Wettersymbole im Stil von wetter.3xd.eu, gezeichnet auf einem Feld von 64 × 64. */
private object WeatherIcon {
    private const val FIELD = 64f
    private const val SUN = 0xFFFFD93D.toInt()
    private const val MOON = 0xFFF1E3A0.toInt()
    private const val CLOUD = 0xFFE8EEF2.toInt()
    private const val CLOUD_BACK = 0xFFB4C2CC.toInt()
    private const val CLOUD_DARK = 0xFFA9B8C3.toInt()
    private const val DROP = 0xFF63CDFA.toInt()
    private const val FLAKE = 0xFFFFFFFF.toInt()
    private const val MIST = 0xFFDDE5EA.toInt()

    private const val CLOUD_LOW = "M20 52h30a10 10 0 0 0-2-19.8A14 14 0 0 0 22 36a8 8 0 0 0-2 16z"
    private const val CLOUD_HIGH = "M14 36h34a11 11 0 0 0-2.3-21.7A15 15 0 0 0 16 20a9 9 0 0 0-2 16z"

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    @Synchronized
    fun draw(canvas: Canvas, kind: WeatherKind, night: Boolean, box: RectF) {
        canvas.save()
        canvas.translate(box.left, box.top)
        canvas.scale(box.width() / FIELD, box.height() / FIELD)
        when (kind) {
            WeatherKind.CLEAR -> if (night) canvas.shape("M36 12a20 20 0 1 0 16 32A16 16 0 0 1 36 12z", MOON) else canvas.sun(32f, 32f, 12f, 18f, 26f, 3f)
            WeatherKind.PARTLY_CLOUDY -> {
                if (night) canvas.shape("M30 8a14 14 0 1 0 11 22A11 11 0 0 1 30 8z", MOON) else canvas.sun(26f, 22f, 10f, 13f, 17f, 2.5f)
                canvas.shape(CLOUD_LOW, CLOUD)
            }
            WeatherKind.CLOUDY -> {
                canvas.shape("M28 38h24a9 9 0 0 0-2-17.8A12 12 0 0 0 27 24a7 7 0 0 0 1 14z", CLOUD_BACK)
                canvas.shape("M16 50h34a12 12 0 0 0-2.5-23.7A16 16 0 0 0 18 32a10 10 0 0 0-2 18z", CLOUD)
            }
            WeatherKind.FOG -> listOf(10f to 24f, 14f to 32f, 10f to 40f, 18f to 48f).forEach { (x, y) -> canvas.stroke(x, y, FIELD - x, y, MIST, 3f) }
            WeatherKind.WIND -> listOf("M8 24h32a6 6 0 1 0-6-6", "M12 34h36a5 5 0 1 1-5 5", "M8 44h28a4 4 0 1 0-4-4").forEach { canvas.outline(it, MIST, 3f) }
            WeatherKind.RAIN -> {
                listOf(22f, 32f, 42f).forEach { canvas.stroke(it, 42f, it - 4, 54f, DROP, 2.8f) }
                canvas.shape(CLOUD_HIGH, CLOUD_DARK)
            }
            WeatherKind.SLEET -> {
                listOf(20f, 36f).forEach { canvas.stroke(it, 42f, it - 2, 50f, DROP, 2.5f) }
                canvas.dots(FLAKE, 28f to 50f, 44f to 48f, radius = 2.7f)
                canvas.shape(CLOUD_HIGH, CLOUD_DARK)
            }
            WeatherKind.SNOW -> {
                canvas.dots(FLAKE, 20f to 44f, 32f to 42f, 44f to 45f, 26f to 52f, 38f to 53f, radius = 2.7f)
                canvas.shape(CLOUD_HIGH, CLOUD_BACK)
            }
            WeatherKind.HAIL -> {
                canvas.dots(0xFFB3E5FC.toInt(), 20f to 44f, 32f to 48f, 44f to 43f, 26f to 55f, radius = 3.2f)
                canvas.shape(CLOUD_HIGH, CLOUD_DARK)
            }
            WeatherKind.THUNDER -> {
                canvas.shape("M30 34L24 48L30 48L26 60L40 44L34 44L38 34z", SUN)
                canvas.shape(CLOUD_HIGH, CLOUD_DARK)
            }
        }
        canvas.restore()
    }

    private fun Canvas.shape(data: String, color: Int) = drawPath(PathParser.createPathFromPathData(data), fill.apply { this.color = color })

    private fun Canvas.outline(data: String, color: Int, width: Float) =
        drawPath(PathParser.createPathFromPathData(data), stroke.apply { this.color = color; strokeWidth = width })

    private fun Canvas.stroke(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) =
        drawLine(x1, y1, x2, y2, stroke.apply { this.color = color; strokeWidth = width })

    private fun Canvas.dots(color: Int, vararg at: Pair<Float, Float>, radius: Float) {
        fill.color = color
        at.forEach { (x, y) -> drawCircle(x, y, radius, fill) }
    }

    private fun Canvas.sun(x: Float, y: Float, radius: Float, from: Float, to: Float, width: Float) {
        for (i in 0 until 8) {
            val angle = i * Math.PI / 4
            val dx = cos(angle).toFloat()
            val dy = sin(angle).toFloat()
            stroke(x + dx * from, y + dy * from, x + dx * to, y + dy * to, SUN, width)
        }
        dots(SUN, x to y, radius = radius)
    }
}
