package eu.threedns.meshup.ui.location

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import eu.threedns.meshup.location.distanceMeters
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** PERSON: Nadel mit Profilbild. SELF: eigener Standort als blauer Punkt. */
enum class MarkerKind { PERSON, SELF }

/**
 * Ein Punkt auf der Karte. [live] lässt einen Ring pulsieren, [faded] zeigt veraltete oder
 * beendete Standorte grau. Ohne [avatar] erscheinen [initials] auf [initialsColors]
 * (Hintergrund, Schrift), ohne beides eine Silhouette.
 */
data class MapMarker(
    val id: String,
    val lat: Double,
    val lon: Double,
    val title: String,
    val kind: MarkerKind = MarkerKind.PERSON,
    val accuracy: Float = 0f,
    val live: Boolean = false,
    val faded: Boolean = false,
    val avatar: ImageBitmap? = null,
    val initials: String? = null,
    val initialsColors: Pair<Int, Int>? = null,
)

/**
 * Zeichnet Personen und den eigenen Standort direkt in die osmdroid-Karte – im selben
 * Zeichenschritt wie die Kacheln, damit beim Verschieben nichts hinterherschwimmt:
 * Genauigkeitskreise, pulsierende Ringe laufender Live-Standorte, Profilbild-Nadeln und
 * den blauen Punkt. Neue Positionen gleiten in [MOVE_MS] dorthin, statt zu springen.
 */
internal class MarkerOverlay(
    private val map: MapView,
    private val onMarkerClick: (String) -> Unit,
    private val onMapTap: () -> Unit,
    private val onUserGesture: () -> Unit,
) : Overlay() {
    private val density = map.resources.displayMetrics.density
    private val fontScale = map.resources.configuration.fontScale
    private val touchSlop = ViewConfiguration.get(map.context).scaledTouchSlop

    var palette: MarkerPalette? = null
        set(value) {
            if (field == value) return
            field = value
            items.values.forEach { it.pin = null }
            map.invalidate()
        }

    var selectedId: String? = null
        set(value) {
            if (field == value) return
            field = value
            map.invalidate()
        }

    private class Item(var marker: MapMarker) {
        var fromLat = marker.lat
        var fromLon = marker.lon
        var start = 0L
        var lat = marker.lat
        var lon = marker.lon
        var pin: Bitmap? = null
        var pinKey: Any? = null

        /** Gezeichnete Position zum Zeitpunkt [now]; true, solange sie noch gleitet. */
        fun advance(now: Long): Boolean {
            val t = if (start == 0L) 1f else ((now - start).toFloat() / MOVE_MS).coerceIn(0f, 1f)
            val e = 1f - (1f - t) * (1f - t) * (1f - t)
            lat = fromLat + (marker.lat - fromLat) * e
            lon = fromLon + (marker.lon - fromLon) * e
            return t < 1f
        }
    }

    private class Placed(val item: Item, val x: Float, val y: Float)

    private val items = LinkedHashMap<String, Item>()

    /** Zuletzt gezeichnet, in Zeichenreihenfolge – für das Antippen. */
    private var drawn: List<Placed> = emptyList()
    private val point = Point()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }
    private var scheduledAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var gesture = false

    fun update(markers: List<MapMarker>) {
        val now = SystemClock.uptimeMillis()
        val wanted = markers.associateBy { it.id }
        items.keys.retainAll(wanted.keys)
        for (m in markers) {
            val item = items[m.id]
            if (item == null) {
                items[m.id] = Item(m)
                continue
            }
            val old = item.marker
            if (old.lat != m.lat || old.lon != m.lon) {
                item.advance(now)
                // Große Sprünge (neue Gegend) nicht quer über die Karte gleiten lassen.
                val far = distanceMeters(item.lat, item.lon, m.lat, m.lon) > MAX_GLIDE_M
                item.fromLat = if (far) m.lat else item.lat
                item.fromLon = if (far) m.lon else item.lon
                item.start = if (far) 0L else now
            }
            item.marker = m
        }
        map.invalidate()
    }

    /** Wohin der Marker gerade unterwegs ist (für die Kamera). */
    fun target(id: String): MapMarker? = items[id]?.marker

    override fun draw(canvas: Canvas, pj: Projection) {
        val colors = palette
        if (items.isEmpty() || colors == null) {
            drawn = emptyList()
            return
        }
        val now = SystemClock.uptimeMillis()
        var gliding = false
        val placed = items.values.map { item ->
            gliding = item.advance(now) or gliding
            pj.toPixels(GeoPoint(item.lat, item.lon), point)
            Placed(item, point.x.toFloat(), point.y.toFloat())
        }
        val zoom = pj.zoomLevel
        placed.forEach { drawAccuracy(canvas, pj, zoom, it, colors) }

        val phase = ((now % PULSE_PERIOD_MS).toFloat() / PULSE_GROW_MS).takeIf { it < 1f }
        var pulsing = false
        for (p in placed) {
            val m = p.item.marker
            if (!m.live || m.faded) continue
            pulsing = true
            if (phase != null) drawPulse(canvas, p, phase, if (m.kind == MarkerKind.SELF) colors.self else colors.accent)
        }

        val selves = placed.filter { it.item.marker.kind == MarkerKind.SELF }
        val pins = placed.filter { it.item.marker.kind == MarkerKind.PERSON }
            // Südliche Nadeln vorn, die gewählte ganz vorn.
            .sortedWith(compareBy({ it.item.marker.id == selectedId }, { it.y }))
        selves.forEach { drawSelf(canvas, it, colors) }
        pins.forEach { drawPin(canvas, it, colors) }
        (selves + pins).firstOrNull { it.item.marker.id == selectedId }?.let { drawLabel(canvas, it, colors) }
        drawn = selves + pins

        when {
            gliding -> map.postInvalidateOnAnimation()
            pulsing -> schedule(now, if (phase != null) FRAME_MS else PULSE_PERIOD_MS - now % PULSE_PERIOD_MS)
        }
    }

    /** Nächstes Bild anfordern – ohne dass sich bei jedem Zeichnen weitere Aufträge stapeln. */
    private fun schedule(now: Long, delay: Long) {
        val at = now + delay
        if (scheduledAt in (now + 1)..at) return
        scheduledAt = at
        map.postInvalidateDelayed(delay)
    }

    private fun drawAccuracy(canvas: Canvas, pj: Projection, zoom: Double, p: Placed, colors: MarkerPalette) {
        val m = p.item.marker
        if (m.accuracy <= 0f) return
        val radius = pj.metersToPixels(m.accuracy, p.item.lat, zoom)
        // Kleiner als der Punkt bzw. die Nadel: sieht man ohnehin nicht.
        if (radius < 10 * density) return
        val color = when {
            m.kind == MarkerKind.SELF -> colors.self
            m.faded -> colors.faded
            else -> colors.accent
        }
        fill.color = ColorUtils.setAlphaComponent(color, 0x24)
        canvas.drawCircle(p.x, p.y, radius, fill)
        stroke.color = ColorUtils.setAlphaComponent(color, 0x70)
        stroke.strokeWidth = density
        canvas.drawCircle(p.x, p.y, radius, stroke)
    }

    private fun drawPulse(canvas: Canvas, p: Placed, phase: Float, color: Int) {
        val eased = 1f - (1f - phase) * (1f - phase)
        val radius = (PULSE_FROM_DP + (PULSE_TO_DP - PULSE_FROM_DP) * eased) * density
        fill.color = ColorUtils.setAlphaComponent(color, (110 * (1f - phase)).toInt())
        canvas.drawCircle(p.x, p.y, radius, fill)
    }

    private fun drawSelf(canvas: Canvas, p: Placed, colors: MarkerPalette) {
        val selected = p.item.marker.id == selectedId
        val scale = if (selected) SELECTED_SCALE else 1f
        fill.color = colors.selfRing
        fill.setShadowLayer(3 * density, 0f, density, colors.shadow)
        canvas.drawCircle(p.x, p.y, SELF_OUTER_DP * density * scale, fill)
        fill.clearShadowLayer()
        fill.color = colors.self
        canvas.drawCircle(p.x, p.y, SELF_INNER_DP * density * scale, fill)
    }

    private fun drawPin(canvas: Canvas, p: Placed, colors: MarkerPalette) {
        val bitmap = pinFor(p.item, colors)
        val selected = p.item.marker.id == selectedId
        canvas.save()
        if (selected) canvas.scale(SELECTED_SCALE, SELECTED_SCALE, p.x, p.y)
        // Die Spitze der Nadel zeigt genau auf den Ort.
        val tip = (PIN_PAD_DP + 2 * PIN_RADIUS_DP + PIN_TAIL_DP) * density
        canvas.drawBitmap(bitmap, p.x - bitmap.width / 2f, p.y - tip, bitmapPaint)
        canvas.restore()
    }

    private fun drawLabel(canvas: Canvas, p: Placed, colors: MarkerPalette) {
        val m = p.item.marker
        if (m.title.isBlank()) return
        labelPaint.textSize = 13 * density * fontScale
        labelPaint.color = colors.onLabel
        val text = TextUtils.ellipsize(m.title, labelPaint, LABEL_MAX_DP * density, TextUtils.TruncateAt.END).toString()
        val pad = 10 * density
        val height = labelPaint.textSize + 12 * density
        val width = labelPaint.measureText(text) + 2 * pad
        val above = if (m.kind == MarkerKind.SELF) SELF_OUTER_DP * SELECTED_SCALE * density else pinHeight() * SELECTED_SCALE
        val bottom = p.y - above - 6 * density
        val rect = RectF(p.x - width / 2, bottom - height, p.x + width / 2, bottom)
        fill.color = colors.label
        fill.setShadowLayer(4 * density, 0f, density, colors.shadow)
        canvas.drawRoundRect(rect, height / 2, height / 2, fill)
        fill.clearShadowLayer()
        val metrics = labelPaint.fontMetrics
        canvas.drawText(text, p.x, rect.centerY() - (metrics.ascent + metrics.descent) / 2, labelPaint)
    }

    /** Höhe der Nadel von der Spitze bis zum oberen Rand. */
    private fun pinHeight(): Float = (2 * PIN_RADIUS_DP + PIN_TAIL_DP) * density

    private fun pinFor(item: Item, colors: MarkerPalette): Bitmap {
        val m = item.marker
        val key = listOf(m.avatar, m.initials, m.initialsColors, m.faded, colors)
        item.pin?.takeIf { item.pinKey == key }?.let { return it }
        return renderPin(m, colors).also {
            item.pin = it
            item.pinKey = key
        }
    }

    /** Tropfenförmige Nadel in der Akzentfarbe (veraltet: grau) mit Profilbild, Initialen oder Silhouette. */
    private fun renderPin(m: MapMarker, colors: MarkerPalette): Bitmap {
        val d = density
        val r = PIN_RADIUS_DP * d
        val tail = PIN_TAIL_DP * d
        val pad = PIN_PAD_DP * d
        val bitmap = createBitmap(ceil(2 * (r + pad)).toInt(), ceil(2 * r + tail + 2 * pad).toInt())
        val canvas = Canvas(bitmap)
        val cx = bitmap.width / 2f
        val cy = pad + r
        val tipY = cy + r + tail
        // Tangenten vom Kreis zur Spitze ergeben die Tropfenform.
        val angle = acos(r / (r + tail))
        val tx = r * sin(angle)
        val ty = r * cos(angle)
        val body = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        val spike = Path().apply {
            moveTo(cx - tx, cy + ty)
            lineTo(cx, tipY)
            lineTo(cx + tx, cy + ty)
            close()
        }
        // Vereinigen statt nur aneinanderhängen: Das Dreieck lief gegen den Kreis, und die Füllregel (WINDING)
        // ließ ihre Überlappung leer – unten im Ring klaffte ein Spalt, die Nadel sah durchgeschnitten aus.
        body.op(spike, Path.Op.UNION)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (m.faded) colors.faded else colors.accent
        paint.setShadowLayer(2.5f * d, 0f, 1.2f * d, colors.shadow)
        canvas.drawPath(body, paint)
        paint.clearShadowLayer()
        paint.color = colors.pinFill
        canvas.drawCircle(cx, cy, r - PIN_RING_DP * d, paint)
        drawFace(canvas, m, cx, cy, r - (PIN_RING_DP + PIN_GAP_DP) * d)
        return bitmap
    }

    private fun drawFace(canvas: Canvas, m: MapMarker, cx: Float, cy: Float, r: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (m.faded) paint.colorFilter = GRAYSCALE
        val avatar = m.avatar?.asAndroidBitmap()
        if (avatar != null && avatar.config != Bitmap.Config.HARDWARE) {
            val scale = 2 * r / min(avatar.width, avatar.height)
            paint.shader = BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(cx - avatar.width * scale / 2, cy - avatar.height * scale / 2)
                    },
                )
            }
            canvas.drawCircle(cx, cy, r, paint)
            return
        }
        val (background, foreground) = m.initialsColors ?: (0xFFDFE5E7.toInt() to 0xFFFFFFFF.toInt())
        paint.color = background
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = foreground
        val initials = m.initials
        if (initials != null) {
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            paint.textSize = r * if (initials.length > 1) 0.74f else 0.88f
            val metrics = paint.fontMetrics
            canvas.drawText(initials, cx, cy - (metrics.ascent + metrics.descent) / 2, paint)
        } else {
            // Wie der Platzhalter beim Profilbild: Kopf und Schultern.
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
            canvas.drawCircle(cx, cy - r * 0.2f, r * 0.34f, paint)
            canvas.drawOval(RectF(cx - r * 0.64f, cy + r * 0.26f, cx + r * 0.64f, cy + r * 1.3f), paint)
            canvas.restore()
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val hit = hitTest(e.x, e.y)
        if (hit != null) {
            onMarkerClick(hit)
            return true
        }
        onMapTap()
        return false
    }

    /** Oberster Marker unter dem Finger. */
    private fun hitTest(x: Float, y: Float): String? {
        val slop = 6 * density
        for (p in drawn.asReversed()) {
            val m = p.item.marker
            val scale = if (m.id == selectedId) SELECTED_SCALE else 1f
            val hit = when (m.kind) {
                MarkerKind.SELF -> hypot(x - p.x, y - p.y) <= SELF_TOUCH_DP * density
                MarkerKind.PERSON -> {
                    val centerY = p.y - (PIN_RADIUS_DP + PIN_TAIL_DP) * density * scale
                    hypot(x - p.x, y - centerY) <= PIN_RADIUS_DP * density * scale + slop
                }
            }
            if (hit) return m.id
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent, mapView: MapView): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                gesture = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> userGesture()
            MotionEvent.ACTION_MOVE -> if (hypot(event.x - downX, event.y - downY) > touchSlop) userGesture()
        }
        return false
    }

    override fun onDoubleTap(e: MotionEvent, mapView: MapView): Boolean {
        userGesture()
        return false
    }

    /** Der Nutzer bewegt die Karte selbst – dann folgt sie niemandem mehr. */
    private fun userGesture() {
        if (gesture) return
        gesture = true
        onUserGesture()
    }

    companion object {
        const val MOVE_MS = 900L

        /** Weiter springt ein Marker ohne Gleiten. */
        private const val MAX_GLIDE_M = 5_000.0
        private const val PULSE_PERIOD_MS = 2_400L
        private const val PULSE_GROW_MS = 1_600f
        private const val PULSE_FROM_DP = 6f
        private const val PULSE_TO_DP = 34f
        private const val FRAME_MS = 32L
        const val PIN_RADIUS_DP = 21f
        const val PIN_TAIL_DP = 9f

        /** Rand um die Nadel im Bild: Platz für den ganzen Schatten (Unschärfe gut 5 dp, dazu der Versatz nach unten). */
        private const val PIN_PAD_DP = 7f
        private const val PIN_RING_DP = 3f
        private const val PIN_GAP_DP = 1.5f
        private const val SELF_OUTER_DP = 9.5f
        private const val SELF_INNER_DP = 6.5f
        private const val SELF_TOUCH_DP = 22f
        const val SELECTED_SCALE = 1.15f
        private const val LABEL_MAX_DP = 200f

        /** Höhe des Namensschilds samt Abstand über der Nadel. */
        const val LABEL_SPACE_DP = 40f
        private val GRAYSCALE = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
}
