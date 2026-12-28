package eu.threedns.meshup.integrations

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Ort für die Wetterkarte; [name] leer = aktueller Standort, den Namen liefert dann der Dienst. [details]: Region und Land. */
data class WeatherPlace(val name: String, val details: String, val lat: Double, val lon: Double) {
    /** Auf zwei Nachkommastellen (rund ein Kilometer): Genauer muss der Dienst es nicht wissen. */
    val query: String get() = String.format(Locale.US, "%.2f,%.2f", lat, lon)
}

/** Wetterlage; [codes] sind die Kennungen von wetter.3xd.eu. Tag und Nacht entscheidet [Daylight], nicht der Dienst. */
enum class WeatherKind(vararg val codes: String) {
    CLEAR("clear-day", "clear-night", "dry"),
    PARTLY_CLOUDY("partly-cloudy-day", "partly-cloudy-night"),
    CLOUDY("cloudy"),
    FOG("fog"),
    WIND("wind"),
    RAIN("rain"),
    SLEET("sleet"),
    SNOW("snow"),
    HAIL("hail"),
    THUNDER("thunderstorm"),
    ;

    companion object {
        fun of(code: String): WeatherKind = entries.firstOrNull { code in it.codes } ?: CLOUDY
    }
}

/** Wetter an einem Ort, Temperaturen in °C; [low]/[high]: heute, null = unbekannt. */
data class Weather(val place: WeatherPlace, val kind: WeatherKind, val celsius: Double, val low: Double?, val high: Double?, val night: Boolean) {
    companion object {
        /** Ganze Grad, wie sie auf der Karte stehen. */
        fun degrees(celsius: Double, fahrenheit: Boolean): Int = (if (fahrenheit) celsius * 9 / 5 + 32 else celsius).roundToInt()
    }
}

/** Antworten von wetter.3xd.eu lesen – rein, für Tests. */
object WeatherJson {
    fun places(json: String): List<WeatherPlace> {
        val results = root(json)["results"] as? JsonArray ?: throw ServerException(ServerFailure.UNEXPECTED, "keine Ortsliste")
        return results.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val name = o.text("name").ifEmpty { return@mapNotNull null }
            val lat = o.number("lat")?.takeIf { it in -90.0..90.0 } ?: return@mapNotNull null
            val lon = o.number("lon")?.takeIf { it in -180.0..180.0 } ?: return@mapNotNull null
            WeatherPlace(name, o.text("full_name").removePrefix(name).trimStart(',', ' '), lat, lon)
        }.distinctBy { it.name to it.details }
    }

    /** [current] = Antwort von `/weather`, [forecast] = die von `/forecast?days=1` (nur für Höchst- und Tiefstwert; darf fehlen). */
    fun weather(place: WeatherPlace, current: String, forecast: String?, now: Long): Weather {
        val root = root(current)
        val values = root["current"] as? JsonObject
        val celsius = values?.number("temperature") ?: throw ServerException(ServerFailure.UNEXPECTED, "keine Temperatur")
        val name = place.name.ifEmpty { placeName(root["location"] as? JsonObject) }
        val today = forecast?.let { runCatching { ((root(it)["daily"] as? JsonArray)?.firstOrNull() as? JsonObject) }.getOrNull() }
        // Vorhersage und Messung kommen aus verschiedenen Quellen: „jetzt 12°, höchstens 11°“ sähe falsch aus.
        return Weather(
            place = place.copy(name = name),
            kind = WeatherKind.of(values.text("condition")),
            celsius = celsius,
            low = today?.number("temperature_min")?.coerceAtMost(celsius),
            high = today?.number("temperature_max")?.coerceAtLeast(celsius),
            night = Daylight.isNight(place.lat, place.lon, now),
        )
    }

    /** Name aus der Antwort von `/api/reverse`; leer = keiner. */
    fun name(json: String): String = placeName(root(json))

    /** Kennt der Dienst den Ort gerade nicht, nennt er die Koordinaten – die gehören nicht auf die Karte: Sie verrieten den Standort. */
    private fun placeName(o: JsonObject?): String = o?.text("name").orEmpty().takeUnless { COORDINATES.matches(it) }.orEmpty()

    private val COORDINATES = Regex("""[-+\d.,;°\s]*""")

    private fun root(json: String): JsonObject = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw ServerException(ServerFailure.UNEXPECTED, "kein JSON")

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
}

/** Steht die Sonne unter dem Horizont? Näherung auf etwa eine Minute genau – für Mond oder Sonne auf der Karte. */
object Daylight {
    fun isNight(lat: Double, lon: Double, epochMs: Long): Boolean {
        // Tage seit dem 1.1.2000, 12 Uhr UTC; Sonnenstand nach der vereinfachten Formel des Astronomical Almanac.
        val n = epochMs / 86_400_000.0 - 10_957.5
        val anomaly = rad(357.529 + 0.98560028 * n)
        val longitude = rad(280.459 + 0.98564736 * n + 1.915 * sin(anomaly) + 0.020 * sin(2 * anomaly))
        val tilt = rad(23.439)
        val declination = asin(sin(tilt) * sin(longitude))
        val ascension = atan2(cos(tilt) * sin(longitude), cos(longitude))
        val hourAngle = rad((18.697374558 + 24.06570982441908 * n) * 15 + lon) - ascension
        val height = asin(sin(rad(lat)) * sin(declination) + cos(rad(lat)) * cos(declination) * cos(hourAngle))
        return height < rad(-0.833)
    }

    private fun rad(degrees: Double) = degrees * PI / 180
}

/** Zuletzt gewählte Orte als Text: je Zeile Breite, Länge, Name und Region, mit Tabulator getrennt. */
object WeatherPlaces {
    const val MAX = 4

    /** [place] nach vorn, ohne Doppelte. */
    fun add(places: List<WeatherPlace>, place: WeatherPlace): List<WeatherPlace> =
        (listOf(place) + places.filter { it.name != place.name || it.details != place.details }).take(MAX)

    fun encode(places: List<WeatherPlace>): String =
        places.joinToString("\n") { "${it.query.replace(',', '\t')}\t${clean(it.name)}\t${clean(it.details)}" }

    fun decode(text: String?): List<WeatherPlace> = text.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 4 || parts[2].isEmpty()) return@mapNotNull null
        WeatherPlace(parts[2], parts[3], parts[0].toDoubleOrNull() ?: return@mapNotNull null, parts[1].toDoubleOrNull() ?: return@mapNotNull null)
    }.take(MAX).toList()

    private fun clean(text: String) = text.replace(Regex("\\s+"), " ").trim()
}

/** Wetterdienst wetter.3xd.eu (3DNS, ohne Schlüssel): Orte suchen und das Wetter dort. Gefragt wird nur auf Wunsch, nie von selbst. */
class WeatherServer(base: String = URL) {
    private val api = ServerApi(base, "")

    suspend fun search(query: String): List<WeatherPlace> = WeatherJson.places(api.get("/api/v1/search?q=" + URLEncoder.encode(query.trim(), "UTF-8")).text)

    suspend fun weather(place: WeatherPlace, now: Long = System.currentTimeMillis()): Weather = coroutineScope {
        // Höchst- und Tiefstwert sind eine Zugabe: Scheitert die Vorhersage, steht nur die aktuelle Temperatur auf der Karte.
        val forecast = async {
            try {
                api.get("/api/v1/forecast/${place.query}?days=1").text
            } catch (e: ServerException) {
                null
            }
        }
        val current = api.get("/api/v1/weather/${place.query}").text
        val weather = WeatherJson.weather(place, current, forecast.await(), now)
        // Ohne Ortsnamen (die Ortssuche war ausgelastet) noch einmal fragen; klappt auch das nicht, steht keiner auf der Karte.
        if (weather.place.name.isNotEmpty()) return@coroutineScope weather
        val name = try {
            val (lat, lon) = place.query.split(',')
            WeatherJson.name(api.get("/api/reverse?lat=$lat&lon=$lon").text)
        } catch (e: ServerException) {
            ""
        }
        weather.copy(place = weather.place.copy(name = name))
    }

    companion object {
        const val URL = "https://wetter.3xd.eu"
    }
}
