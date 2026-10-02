package eu.threedns.meshup.location

import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Eine Positionsmessung, unabhängig von android.location (für Unit-Tests): Grad (WGS84),
 * Genauigkeit in Metern (0 = unbekannt) und Messzeit in ms seit dem Gerätestart
 * (elapsedRealtime – springt nicht, wenn jemand die Uhr verstellt).
 */
data class Fix(val lat: Double, val lon: Double, val accuracy: Float, val time: Long) {
    /** Unsicherheit für Vergleiche; ohne Angabe wie eine grobe Netzwerkortung. */
    val radius: Float get() = if (accuracy > 0f) accuracy else UNKNOWN_ACCURACY_M

    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && abs(lat) <= 90.0 && abs(lon) <= 180.0 && !(lat == 0.0 && lon == 0.0)

    companion object {
        const val UNKNOWN_ACCURACY_M = 500f
    }
}

private const val EARTH_RADIUS_M = 6_371_008.8

/** Entfernung in Metern auf der Kugel (Haversine) – auf wenige Promille genau, das reicht hier. */
fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = p2 - p1
    val dl = Math.toRadians(lon2 - lon1)
    val h = sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
    return 2 * EARTH_RADIUS_M * asin(sqrt(min(1.0, h)))
}

fun distanceMeters(a: Fix, b: Fix): Double = distanceMeters(a.lat, a.lon, b.lat, b.lon)

/**
 * „40 m“, „350 m“, „1,2 km“ (Deutsch) bzw. „1.2 km“, „12 km“ – grob gerundet, wie man
 * Entfernungen nennt: unter 100 m auf 10 m (nie „0 m“), bis 1 km auf 50 m.
 */
fun formatDistance(meters: Double, locale: Locale = Locale.getDefault()): String {
    val m = meters.coerceAtLeast(0.0)
    return when {
        m < 95 -> "${max(10, (m / 10).roundToInt() * 10)} m"
        m < 975 -> "${(m / 50).roundToInt() * 50} m"
        m < 9_950 -> "%.1f km".format(locale, m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }
}

/**
 * Siebt Messungen, bevor sie zählen: nur neuere; keine deutlich ungenaueren, solange die letzte
 * gute noch frisch ist; keine Sprünge, für die man schneller als ~300 km/h hätte sein müssen.
 * Bestätigen drei zueinander passende „Ausreißer“ hintereinander eine neue Gegend, gilt sie –
 * dann war eher die alte Messung falsch (etwa eine grobe Netzwerkortung vor dem ersten GPS-Fix).
 */
class FixFilter(private val maxSpeedMps: Double = MAX_SPEED_MPS) {
    /** Zuletzt angenommene Messung. */
    var last: Fix? = null
        private set
    private var candidate: Fix? = null
    private var confirmations = 0

    fun accept(fix: Fix): Boolean {
        if (!fix.isValid) return false
        val prev = last ?: return keep(fix)
        val dt = fix.time - prev.time
        if (dt <= 0) return false
        // Deutlich ungenauer als eine frische Messung: bringt nichts, nur Zittern.
        if (dt < FRESH_MS && fix.radius > max(prev.radius * 2, prev.radius + WORSE_MARGIN_M)) return false
        if (plausible(prev, fix)) {
            candidate = null
            confirmations = 0
            return keep(fix)
        }
        val c = candidate
        confirmations = if (c != null && fix.time > c.time && plausible(c, fix)) confirmations + 1 else 1
        candidate = fix
        return if (confirmations >= OUTLIER_CONFIRMATIONS) keep(fix) else false
    }

    fun reset() {
        last = null
        candidate = null
        confirmations = 0
    }

    private fun plausible(from: Fix, to: Fix): Boolean {
        val seconds = (to.time - from.time).coerceAtLeast(0) / 1000.0
        return distanceMeters(from, to) <= from.radius + to.radius + maxSpeedMps * seconds
    }

    private fun keep(fix: Fix): Boolean {
        last = fix
        candidate = null
        confirmations = 0
        return true
    }

    companion object {
        /** ~300 km/h: schnelle Züge ja, Messfehler von mehreren Kilometern in Sekunden nein. */
        const val MAX_SPEED_MPS = 85.0
        /** So lange gilt eine Messung als frisch genug, um schlechtere zu verdrängen. */
        const val FRESH_MS = 120_000L
        const val WORSE_MARGIN_M = 50f
        const val OUTLIER_CONFIRMATIONS = 3
    }
}

/**
 * Live-Standort: welche Position gilt, wann sie an die Chats geht und wie aufwendig gemessen
 * werden muss. In Bewegung genau (GPS, alle 10 s); wer drei Minuten an einem Ort bleibt, wird
 * nur noch sparsam geortet (WLAN/Mobilfunk) – diese groben Messungen dienen dann bloß als
 * Bewegungsmelder und überschreiben die genaue Position nicht. Gesendet wird bei echter
 * Bewegung (mindestens 25 m und mehr als die Messunsicherheit), bei deutlich besserer
 * Genauigkeit und sonst alle zwei Minuten als Lebenszeichen. Zeiten in ms (elapsedRealtime).
 */
class LiveTracker {
    enum class Mode { MOVING, STILL }

    var mode: Mode = Mode.MOVING
        private set

    /** Die Position, die gilt (und gesendet wird). */
    var position: Fix? = null
        private set

    private val filter = FixFilter()
    private var anchor: Fix? = null
    private var anchorSince = 0L
    private var sent: Fix? = null
    private var sentAt = 0L

    /** Neue Messung; true, wenn sie die gültige Position ersetzt hat. */
    fun onFix(fix: Fix): Boolean {
        if (!fix.isValid) return false
        if (mode == Mode.STILL) {
            val here = position
            val moved = here != null && distanceMeters(here, fix) > max(STILL_RADIUS_M, here.radius + fix.radius)
            if (moved) {
                mode = Mode.MOVING
                anchor = null
            } else if (here != null && fix.radius > here.radius) {
                // Grobe Messung am selben Ort: nur Lebenszeichen, die genaue Position bleibt.
                return false
            }
        }
        if (!filter.accept(fix)) return false
        position = fix
        val a = anchor
        if (a == null || distanceMeters(a, fix) > max(STILL_RADIUS_M, fix.radius)) {
            anchor = fix
            anchorSince = fix.time
        }
        return true
    }

    /** Regelmäßig aufrufen: ohne neue Messungen lässt sich Stillstand nur an der Zeit erkennen. */
    fun tick(now: Long) {
        if (mode == Mode.MOVING && anchor != null && now - anchorSince >= STILL_AFTER_MS) mode = Mode.STILL
    }

    /** Ist eine Übertragung fällig? */
    fun shouldSend(now: Long): Boolean {
        val pos = position ?: return false
        val last = sent ?: return true
        val since = now - sentAt
        if (since >= HEARTBEAT_MS) return true
        if (since < MIN_SEND_INTERVAL_MS) return false
        val moved = distanceMeters(last, pos)
        if (moved >= max(MIN_MOVE_M, pos.radius)) return true
        // Deutlich genauer als das, was die anderen sehen (etwa erster GPS-Fix nach WLAN-Ortung).
        return pos.radius <= last.radius / 2 && last.radius - pos.radius >= ACCURACY_GAIN_M
    }

    fun markSent(now: Long) {
        sent = position
        sentAt = now
    }

    companion object {
        const val STILL_RADIUS_M = 30f
        const val STILL_AFTER_MS = 180_000L
        const val HEARTBEAT_MS = 120_000L
        const val MIN_SEND_INTERVAL_MS = 15_000L
        const val MIN_MOVE_M = 25f
        const val ACCURACY_GAIN_M = 20f
    }
}
