package eu.threedns.meshup.location

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh

/** Kachel-URL des OSM-Standardstils, Platzhalter {z}, {x}, {y}. */
const val OSM_TILE_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"

/** Quellenangabe, die bei jeder Karte aus OSM-Daten sichtbar sein muss. */
const val OSM_ATTRIBUTION = "© OpenStreetMap-Mitwirkende"

/** Lizenz- und Urheberseite, auf die die Quellenangabe verweist. */
const val OSM_COPYRIGHT_URL = "https://www.openstreetmap.org/copyright"

/**
 * Web-Mercator-Rechnung für OSM-Kacheln mit 256 px. Weltpixel zählen ab der
 * Nordwestecke der Weltkarte einer Zoomstufe: x nach Osten, y nach Süden.
 */
object MapTiles {
    const val TILE_SIZE = 256

    /** Höchste Zoomstufe der OSM-Standardkacheln. */
    const val MAX_ZOOM = 19

    /** Grenzbreite der Projektion — bis hierhin ist die Weltkarte quadratisch. */
    const val MAX_LATITUDE = 85.05112878

    /** Kantenlänge der Weltkarte in Pixeln. */
    fun mapSize(zoom: Int): Double = TILE_SIZE.toDouble() * (1L shl zoom)

    /** Kacheln je Achse. */
    fun tileCount(zoom: Int): Int = 1 shl zoom

    fun clampLatitude(lat: Double): Double = lat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE)

    /** Längengrad in [-180, 180). */
    fun wrapLongitude(lon: Double): Double = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** Weltpixel-x in [0, Kartenbreite): über die Datumsgrenze hinaus geht es auf der anderen Seite weiter. */
    fun wrapX(x: Double, zoom: Int): Double {
        val size = mapSize(zoom)
        return (x % size + size) % size
    }

    fun lonToX(lon: Double, zoom: Int): Double = (wrapLongitude(lon) + 180.0) / 360.0 * mapSize(zoom)

    fun latToY(lat: Double, zoom: Int): Double {
        val s = sin(clampLatitude(lat) * PI / 180.0)
        val y = (0.5 - ln((1.0 + s) / (1.0 - s)) / (4.0 * PI)) * mapSize(zoom)
        // An der Grenzbreite landet die Rundung sonst knapp außerhalb der Karte.
        return y.coerceIn(0.0, mapSize(zoom))
    }

    fun xToLon(x: Double, zoom: Int): Double = wrapX(x, zoom) / mapSize(zoom) * 360.0 - 180.0

    fun yToLat(y: Double, zoom: Int): Double {
        val size = mapSize(zoom)
        return atan(sinh(PI * (1.0 - 2.0 * y.coerceIn(0.0, size) / size))) * 180.0 / PI
    }

    /** Kachelindex zu einer Weltpixel-Koordinate, ohne Umbruch (kann negativ oder ≥ 2^zoom sein). */
    fun tileIndex(pixel: Double): Int = floor(pixel / TILE_SIZE).toInt()

    /** Kachel-x in [0, 2^zoom). */
    fun wrapTileX(x: Int, zoom: Int): Int = Math.floorMod(x, tileCount(zoom))

    /** Gibt es diese Kachelzeile? Jenseits der Grenzbreite nicht. */
    fun isValidTileY(y: Int, zoom: Int): Boolean = y in 0 until tileCount(zoom)

    fun tileUrl(zoom: Int, x: Int, y: Int): String =
        OSM_TILE_URL.replace("{z}", zoom.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())
}

/** Deutsche Schreibweise mit fünf Nachkommastellen (≈ 1 m): „51,05040° N, 13,73730° O“. */
fun formatCoordinates(lat: Double, lon: Double): String =
    "${formatAxis(lat, "N", "S")}, ${formatAxis(lon, "O", "W")}"

private fun formatAxis(value: Double, positive: String, negative: String): String {
    val text = "%.5f".format(Locale.GERMANY, abs(value))
    // Was auf null gerundet wird, bekommt kein „S“ oder „W“.
    val hemisphere = if (value < 0 && text.any { it in '1'..'9' }) negative else positive
    return "$text° $hemisphere"
}

/**
 * geo:-URI zum Öffnen in einer Karten-App, etwa `geo:51.0504,13.7373?q=51.0504,13.7373(Treffpunkt)`.
 * Koordinaten mit Punkt und höchstens sechs Nachkommastellen, die Bezeichnung URL-kodiert.
 */
fun geoUri(lat: Double, lon: Double, label: String?): String {
    val point = "${plainDecimal(lat)},${plainDecimal(lon)}"
    val name = label?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { "(" + URLEncoder.encode(it, "UTF-8").replace("+", "%20") + ")" }
        .orEmpty()
    return "geo:$point?q=$point$name"
}

/** Ohne Exponentenschreibweise (kein „1.0E-5“) und ohne überflüssige Nullen. */
private fun plainDecimal(value: Double): String =
    BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
