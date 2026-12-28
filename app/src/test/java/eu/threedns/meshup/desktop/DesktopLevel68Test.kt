package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.integrations.MusicPrefs
import eu.threedns.meshup.integrations.MusicTrack
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.Weather
import eu.threedns.meshup.integrations.WeatherKind
import eu.threedns.meshup.integrations.WeatherPlace
import eu.threedns.meshup.integrations.WeatherPrefs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 68: Status-Editor am Computer wie in der App ([DesktopStoryTools]) – Wetter und Musik übers Handy, fertige Ebenen über
 * einem Video. Die Seite des Computers prüfen desktop/test/phonesim-stories.test.js und desktop/tools/story-editor-e2e.js.
 */
class DesktopLevel68Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    /** Rumpf einer Funktion der DesktopApi. */
    private fun body(name: String) = api.substringAfter("fun $name(").substringBefore("\n    }\n")

    private val hamburg = WeatherPlace("Hamburg", "Hamburg, Deutschland", 53.55, 9.99)

    @Test
    fun level68OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 68)
        assertEquals(68, DesktopStoryTools.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 68)
        val requests = Regex("""const LEVEL_68 = '([^']+)'""").find(compat)!!.groupValues[1].split(' ')
        assertEquals(DesktopStoryTools.REQUESTS, requests)
        for (feature in listOf("storyTools", "storyOverlay")) assertTrue(feature, compat.contains("$feature: 68"))
        for (name in listOf("TOOLS", "WEATHER", "MUSIC")) assertTrue(name, api.contains("DesktopStoryTools.$name -> "))
        assertEquals("WEATHER_OFF", DesktopApi.ERROR_CODES[R.string.desktop_error_weather_off])
        assertEquals("MUSIC_OFF", DesktopApi.ERROR_CODES[R.string.desktop_error_music_off])
        // Ohne sie an der DesktopApi wäre am Computer beides immer aus.
        assertTrue(File("src/main/java/eu/threedns/meshup/AppContainer.kt").readText().contains("chatLists, feeds, integrations, "))
        assertTrue(File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText().contains("chatLists, feeds, integrations, transcripts, assistant, primary) { message ->"))
    }

    @Test
    fun switchesWithoutAddressTokenOrCoordinates() {
        val music = MusicPrefs(enabled = true, url = "https://musik.example", token = "geheim")
        val tools = DesktopStoryTools.tools(WeatherPrefs(places = listOf(hamburg)), music)
        assertEquals("""{"weather":{"enabled":true,"places":[{"name":"Hamburg","details":"Hamburg, Deutschland"}]},"music":{"enabled":true}}""", tools.toString())
        // Ohne Adresse oder Token gibt es keine Musik, auch wenn der Schalter an ist.
        assertEquals("""{"enabled":false}""", DesktopStoryTools.tools(WeatherPrefs(), music.copy(token = ""))["music"].toString())
        assertEquals("""{"enabled":false,"places":[]}""", DesktopStoryTools.tools(WeatherPrefs(enabled = false, places = listOf(hamburg)), music)["weather"].toString())
    }

    @Test
    fun theTokenAndTheAddressStayOnThePhone() {
        // Beide stehen nur dort, wo das Handy selbst fragt, und im Schlüssel der geladenen Titel.
        val uses = api.lines().filter { "prefs.token" in it || "prefs.url" in it }.map { it.trim() }
        assertTrue(uses.toString(), uses.isNotEmpty() && uses.all { "MusicServer(prefs.url, prefs.token)" in it || "LlmServer(prefs.url, prefs.token)" in it || it.endsWith("= \"\${prefs.url} \$id\"") })
        assertFalse(body("musicError").contains("e.message"))
        // Eine Weiterleitung nennt ihr Ziel nur am Handy; am Titel selbst heißt sie, dass er fehlt (wie in der App).
        val moved = ServerException(ServerFailure.MOVED, "https://anders.example", status = 302)
        assertEquals(DesktopStoryTools.Problem.ADDRESS, DesktopStoryTools.problem(moved, file = false))
        assertEquals(DesktopStoryTools.Problem.NO_FILE, DesktopStoryTools.problem(moved, file = true))
        assertEquals(DesktopStoryTools.Problem.NO_FILE, DesktopStoryTools.problem(ServerException(ServerFailure.UNEXPECTED, "HTTP 404", status = 404), file = true))
        assertEquals(DesktopStoryTools.Problem.OTHER, DesktopStoryTools.problem(ServerException(ServerFailure.DENIED, "HTTP 401", status = 401), file = true))
    }

    @Test
    fun weatherCarriesNoCoordinates() {
        val weather = DesktopStoryTools.weatherJson(Weather(hamburg, WeatherKind.PARTLY_CLOUDY, 7.6, 3.1, null, night = true), fahrenheit = false)
        assertEquals("""{"name":"Hamburg","kind":"partly_cloudy","celsius":7.6,"low":3.1,"high":null,"night":true,"fahrenheit":false}""", weather.toString())
        // Dieselben Wetterlagen wie die Karte am Computer.
        val cards = File("../desktop/src/renderer/storycards.js").readText()
        for (kind in WeatherKind.entries) assertTrue(kind.name, Regex("""\b${kind.name.lowercase()}\b""").containsMatchIn(cards))
    }

    @Test
    fun placesFromTheSearchOrTheRecentOnes() {
        fun place(text: String) = DesktopStoryTools.place(json(text), listOf(hamburg))
        assertEquals(WeatherPlace("Hamm", "NRW", 51.68, 7.82), place("""{"name": "Hamm", "details": "NRW", "lat": 51.68, "lon": 7.82}"""))
        assertEquals("ohne Koordinaten: die gemerkten", hamburg, place("""{"name": "Hamburg", "details": "Hamburg, Deutschland"}"""))
        assertNull("nicht gemerkt", place("""{"name": "Bremen"}"""))
        assertNull(place("""{"name": "", "lat": 1, "lon": 1}"""))
        assertNull(place("""{"name": "x", "lat": 91, "lon": 1}"""))
        assertNull(place("""{"name": "x", "lat": "1", "lon": 1}"""))
        assertNull(place("""{"name": "x", "lat": 1}"""))
    }

    @Test
    fun musicOfAStoryPost() {
        val sound = DesktopStoryTools.sound(json("""{"music": {"track": {"id": 11, "title": "Nordlicht", "artist": "A", "album": "B", "seconds": 24}, "startMs": 2000, "endMs": 17000}}"""))
        assertEquals(DesktopStoryTools.Sound(MusicTrack(11, "Nordlicht", "A", "B", 24), ClipRange(2000, 17000)), sound)
        for (bad in listOf("""{}""", """{"music": 5}""", """{"music": {"track": {"id": 0}, "startMs": 0, "endMs": 5}}""", """{"music": {"track": {"id": 1}, "startMs": 5, "endMs": 5}}""", """{"music": {"track": {"id": 1}, "startMs": -1, "endMs": 5}}""")) {
            assertNull(bad, DesktopStoryTools.sound(json(bad)))
        }
        assertFalse(DesktopStoryTools.hasSound(json("""{"music": null}""")))
        assertTrue("Unlesbares wird abgelehnt, nicht still weggelassen", DesktopStoryTools.hasSound(json("""{"music": 5}""")))
        assertTrue(DesktopStoryTools.linkCard(json("""{}""")))
        assertFalse(DesktopStoryTools.linkCard(json("""{"linkCard": false}""")))
        // „id“ ist die Nummer der Anfrage – der Titel heißt track.
        assertEquals(MusicTrack(12, "", "", "", 200), DesktopStoryTools.track(json("""{"id": 7, "track": 12, "seconds": 200}""")))
        assertNull(DesktopStoryTools.track(json("""{"id": 7}""")))
    }

    @Test
    fun chunksCoverTheWholeTrack() {
        val chunk = DesktopStoryTools.CHUNK
        for (size in listOf(1L, chunk - 1L, chunk.toLong(), chunk + 1L, 5L * chunk + 7)) {
            val lengths = List(DesktopStoryTools.chunks(size)) { DesktopStoryTools.chunkLength(size, it) }
            assertEquals(size, lengths.sumOf { it.toLong() })
            assertTrue(lengths.all { it > 0 })
            assertEquals(0, DesktopStoryTools.chunkLength(size, lengths.size))
        }
        assertEquals(0, DesktopStoryTools.chunkLength(10, -1))
    }

    @Test
    fun postsLikeTheEditorOfTheApp() {
        assertTrue(body("storyStill").contains("stories.postStill(storyImage(bitmap, layers), sound, caption, alsoNet = alsoNet, fetchLink = linkCard)"))
        // Fehlt das Bild über dem Video oder der Ton, geht nichts hinaus und die Datei ist weg.
        val post = body("storyPost")
        assertTrue(post.contains("(if (video) storyOverlay(request) else null) to storySound(request)"))
        assertTrue(body("storyOverlay").contains("fail(R.string.desktop_error_image)"))
        // Den Standort nur auf den Klick, nur mit Freigabe und nur ungefähr.
        assertTrue(body("weatherSpot").contains("LocationProvider.ROUGH"))
        assertTrue(body("weatherSpot").contains("if (!locations.hasPermission()) refuse(R.string.weather_no_permission)"))
    }
}
