package eu.threedns.meshup.integrations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

/** Wetterkarte im Status: Antworten von wetter.3xd.eu, Tag und Nacht, zuletzt gewählte Orte. */
class WeatherTest {
    private val frankfurt = WeatherPlace("Frankfurt am Main", "Hessen, Deutschland", 50.1106444, 8.6820917)
    private val noon = at("2026-12-28T11:30:00Z")

    private fun at(time: String) = Instant.parse(time).toEpochMilli()

    private fun current(temperature: String = "5.6", condition: String = "rain") =
        """{"location":{"name":"Frankfurt","lat":50.111,"lon":8.682,"country":"de"},"current":{"temperature":$temperature,"humidity":92,"condition":"$condition","condition_text":"Regen"},"source":"Open-Meteo"}"""

    private val forecast = """{"days":1,"daily":[{"date":"2026-12-28","temperature_min":5.1,"temperature_max":10.7,"condition":"cloudy","hours":[]}]}"""

    @Test
    fun `Wetter samt Hoechst- und Tiefstwert`() {
        val w = WeatherJson.weather(frankfurt, current(), forecast, noon)
        assertEquals(Weather(frankfurt, WeatherKind.RAIN, 5.6, 5.1, 10.7, night = false), w)
        // Aktueller Standort: Den Namen kennt der Dienst.
        assertEquals("Frankfurt", WeatherJson.weather(frankfurt.copy(name = ""), current(), null, noon).place.name)
    }

    @Test
    fun `ohne Vorhersage bleibt die aktuelle Temperatur`() {
        for (broken in listOf(null, "", "{}", """{"daily":[]}""", """{"daily":[{"temperature_min":null}]}""")) {
            val w = WeatherJson.weather(frankfurt, current(), broken, noon)
            assertNull("$broken", w.low)
            assertNull("$broken", w.high)
            assertEquals(5.6, w.celsius, 0.0)
        }
    }

    @Test
    fun `die aktuelle Temperatur liegt nie ausserhalb der Spanne`() {
        assertEquals(12.4, WeatherJson.weather(frankfurt, current("12.4"), forecast, noon).high!!, 0.0)
        assertEquals(-3.0, WeatherJson.weather(frankfurt, current("-3"), forecast, noon).low!!, 0.0)
    }

    @Test
    fun `unbrauchbare Antworten sind Fehler`() {
        for (bad in listOf("", "[]", "<html>", "{}", current("null"), current("\"warm\""))) {
            try {
                WeatherJson.weather(frankfurt, bad, forecast, noon)
                fail(bad)
            } catch (e: ServerException) {
                assertEquals(ServerFailure.UNEXPECTED, e.failure)
            }
        }
    }

    @Test
    fun `jede Kennung des Dienstes hat ein Symbol, unbekannte sind bewoelkt`() {
        val codes = listOf("dry", "fog", "rain", "sleet", "snow", "hail", "thunderstorm", "clear-day", "clear-night", "partly-cloudy-day", "partly-cloudy-night", "wind")
        assertTrue(codes.none { WeatherKind.of(it) == WeatherKind.CLOUDY })
        assertEquals(WeatherKind.CLOUDY, WeatherKind.of("cloudy"))
        assertEquals(WeatherKind.CLOUDY, WeatherKind.of("heuschrecken"))
    }

    @Test
    fun `Tag und Nacht nach dem Stand der Sonne`() {
        val night = { lat: Double, lon: Double, time: String -> Daylight.isNight(lat, lon, at(time)) }
        // Frankfurt am 28.12.: Aufgang 7:24, Untergang 15:29 UTC.
        assertTrue(night(50.11, 8.68, "2026-12-28T07:15:00Z"))
        assertFalse(night(50.11, 8.68, "2026-12-28T07:33:00Z"))
        assertFalse(night(50.11, 8.68, "2026-12-28T15:20:00Z"))
        assertTrue(night(50.11, 8.68, "2026-12-28T15:38:00Z"))
        // Zur selben Zeit Tag in Sydney, Nacht in New York; Tromsø hat Polarnacht und im Juni Mitternachtssonne.
        assertFalse(night(-33.87, 151.21, "2026-12-28T00:30:00Z"))
        assertTrue(night(40.71, -74.01, "2026-12-28T00:30:00Z"))
        assertTrue(night(69.65, 18.96, "2026-12-28T11:00:00Z"))
        assertFalse(night(69.65, 18.96, "2026-06-21T23:00:00Z"))
    }

    @Test
    fun `Orte aus der Suche ohne Doppelte und Unsinn`() {
        val json = """{"query":"Frankfurt","results":[
            {"name":"Frankfurt am Main","full_name":"Frankfurt am Main, Hessen, Deutschland","lat":50.1106444,"lon":8.6820917},
            {"name":"Frankfurt am Main","full_name":"Frankfurt am Main, Hessen, Deutschland","lat":50.12,"lon":8.69},
            {"name":"","full_name":"x","lat":1,"lon":1},{"name":"Nirgends","lat":95,"lon":1},{"name":"Ohne","lat":1},7,
            {"name":"Oder","full_name":"Oder","lat":52.34,"lon":14.55}],"count":7}"""
        assertEquals(listOf(frankfurt, WeatherPlace("Oder", "", 52.34, 14.55)), WeatherJson.places(json))
    }

    @Test
    fun `der Standort geht nur ungefaehr an den Dienst`() {
        assertEquals("50.11,8.68", frankfurt.query)
        assertEquals("-33.87,151.21", WeatherPlace("", "", -33.8688, 151.2093).query)
    }

    @Test
    fun `Koordinaten statt eines Namens kommen nie auf die Karte`() {
        val here = frankfurt.copy(name = "", details = "")
        for (name in listOf("50.11, 8.68", "-33.87,151.21", "50.11", "", " ")) {
            assertEquals(name, "", WeatherJson.weather(here, current().replace("\"Frankfurt\"", "\"$name\""), null, noon).place.name)
            assertEquals(name, "", WeatherJson.name("""{"name":"$name"}"""))
        }
        assertEquals("Å", WeatherJson.name("""{"name":"Å"}"""))
        assertEquals("", WeatherJson.name("{}"))
    }

    @Test
    fun `zuletzt gewaehlte Orte`() {
        val oder = WeatherPlace("Frankfurt (Oder)", "Brandenburg,\tDeutschland", 52.34, 14.55)
        val places = WeatherPlaces.add(WeatherPlaces.add(WeatherPlaces.add(emptyList(), frankfurt), oder), frankfurt)
        assertEquals(listOf(frankfurt, oder), places)
        val read = WeatherPlaces.decode(WeatherPlaces.encode(places))
        assertEquals(listOf(frankfurt.copy(lat = 50.11, lon = 8.68), oder.copy(details = "Brandenburg, Deutschland")), read)
        assertEquals(WeatherPlaces.MAX, (1..9).fold(emptyList<WeatherPlace>()) { list, i -> WeatherPlaces.add(list, frankfurt.copy(name = "Ort $i")) }.size)
        assertEquals(emptyList<WeatherPlace>(), WeatherPlaces.decode("kaputt\n1\t2\t\t\nx\ty\tz\tz"))
        assertEquals(emptyList<WeatherPlace>(), WeatherPlaces.decode(null))
    }

    @Test
    fun `Celsius und Fahrenheit`() {
        assertEquals(6, Weather.degrees(5.6, fahrenheit = false))
        assertEquals(42, Weather.degrees(5.6, fahrenheit = true))
        assertEquals(0, Weather.degrees(-0.4, fahrenheit = false))
    }
}
