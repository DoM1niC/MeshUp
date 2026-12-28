package eu.threedns.meshup.desktop

import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.integrations.MusicPrefs
import eu.threedns.meshup.integrations.MusicTrack
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.Weather
import eu.threedns.meshup.integrations.WeatherPlace
import eu.threedns.meshup.integrations.WeatherPrefs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Status-Editor am Computer wie in der App (Funktionsstufe 68). Fotos und Farbflächen zeichnet der Computer selbst fertig und
 * schickt sie als gewöhnliches Foto; das Handy braucht er für das, was nur hier geht: Videos und Ton umwandeln, das Wetter und
 * 3DNS Music. Adresse und Token der Musik bleiben am Handy, auch in Fehlertexten; der Computer fragt keinen der beiden Dienste
 * selbst (wie bei der Karte, [DesktopMap]). Ohne Android, damit es sich testen lässt; beantwortet wird in [DesktopApi].
 *
 *  - `{t: "storyTools"}` → `{weather: {enabled, places}, music: {enabled}}`: die Schalter aus Einstellungen → Erweitert; `places` =
 *    zuletzt gewählte Orte `{name, details}` – ohne Koordinaten, einer davon kann der eigene Standort sein.
 *  - `{t: "storyWeather", action: "search", query}` → `{places: [{name, details, lat, lon}]}`; `{action: "weather", name, details,
 *    lat, lon}` (ohne `lat`/`lon`: ein zuletzt gewählter Ort) bzw. `{action: "here"}` (ungefährer Standort des Handys) → `{weather:
 *    {name, kind, celsius, low, high, night, fahrenheit}, places}`; `kind` = WeatherKind in Kleinbuchstaben. WEATHER_OFF, wenn
 *    „Wetter im Status“ aus ist.
 *  - `{t: "storyMusic", action: "start"}` → `{now, liked}`; `{action: "search", query}` → `{tracks}`; je Titel `{id, title, artist,
 *    album, seconds}`. `{action: "cover", track, side}` → `{mime, data}`, ohne Cover `{}`. `{action: "load", track, seconds}` →
 *    `{ready, progress}`: holt den Titel ans Handy, der Computer fragt bis `ready` nach und liest ihn dann mit „fileInfo“ und
 *    „fileChunk“ (`storyMusic` = Titel). `track` heißt so, weil „id“ die Nummer der Anfrage ist. MUSIC_OFF, wenn 3DNS Music nicht
 *    eingeschaltet ist.
 *  - „storyPost“ nimmt dazu `overlay` + `overlaySize` (Upload: durchsichtiges Bild, liegt über dem Video), `music` `{track: {id, …},
 *    startMs, endMs}` (ein Foto wird mit diesem Ton zum Video, ein Video bekommt ihn statt seines eigenen) und `linkCard: false`
 *    (keine Linkkarte: Unter dem Bild einer Farbfläche steht nur der Link daraus).
 *
 * Ältere Handys kennen die Anfragen nicht und überlesen die Felder – der Computer bietet dort Wetter und Musik nicht an und schickt
 * die Ebenen eines Videos als Daten ([DesktopStoryOverlays]).
 */
internal object DesktopStoryTools {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js Funktionen `storyTools` und `storyOverlay`). */
    const val API = 68

    const val TOOLS = "storyTools"
    const val WEATHER = "storyWeather"

    /** Anfrage und Feld an „fileInfo“/„fileChunk“ heißen gleich. */
    const val MUSIC = "storyMusic"

    /** Neue Anfragen dieser Stufe (für den Abgleich mit phonecompat.js). */
    val REQUESTS = listOf(TOOLS, WEATHER, MUSIC)

    const val OVERLAY = "overlay"
    const val OVERLAY_SIZE = "overlaySize"
    const val MUSIC_FIELD = "music"
    const val LINK_CARD = "linkCard"

    /** Kürzeste Suchen wie in der App (WeatherPicker, MusicPicker). */
    const val WEATHER_QUERY_MIN = 3
    const val MUSIC_QUERY_MIN = 2
    const val QUERY_MAX = 100

    /** Längste Seite eines Covers, das der Computer verlangen kann (Karte: 800). */
    const val COVER_MAX = 1000

    /** Stücke eines Titels für „fileChunk“. */
    const val CHUNK = 512 * 1024

    /** Größte Seite des Bildes über einem Video (der Computer schickt 1280 bzw. 720 breit, sehr hohe Videos entsprechend mehr). */
    const val OVERLAY_MAX_SIDE = 4096

    fun tools(weather: WeatherPrefs, music: MusicPrefs): JsonObject = obj(
        "weather" to obj("enabled" to weather.enabled, "places" to recentJson(weather)),
        "music" to obj("enabled" to music.active),
    )

    /** Zuletzt gewählte Orte – die Koordinaten bleiben hier. */
    fun recentJson(weather: WeatherPrefs): JsonArray =
        JsonArray(if (weather.enabled) weather.places.map { obj("name" to it.name, "details" to it.details) } else emptyList())

    fun placeJson(p: WeatherPlace): JsonObject = obj("name" to p.name, "details" to p.details, "lat" to p.lat, "lon" to p.lon)

    /** Ort aus „storyWeather“ `weather`: mit Koordinaten aus der Suche, sonst einer der zuletzt gewählten ([recent]); null = keiner. */
    fun place(request: JsonObject, recent: List<WeatherPlace>): WeatherPlace? {
        val name = request.str("name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= NAME_MAX } ?: return null
        val details = request.str("details")?.trim()?.take(NAME_MAX).orEmpty()
        if (!given(request, "lat") && !given(request, "lon")) return recent.firstOrNull { it.name == name && it.details == details }
        val lat = number(request, "lat")?.takeIf { it in -90.0..90.0 } ?: return null
        val lon = number(request, "lon")?.takeIf { it in -180.0..180.0 } ?: return null
        return WeatherPlace(name, details, lat, lon)
    }

    /** Was auf der Karte steht – ohne Koordinaten; [fahrenheit]: so zeigt dieses Handy Temperaturen. */
    fun weatherJson(w: Weather, fahrenheit: Boolean): JsonObject = obj(
        "name" to w.place.name,
        "kind" to w.kind.name.lowercase(),
        "celsius" to w.celsius,
        "low" to w.low,
        "high" to w.high,
        "night" to w.night,
        "fahrenheit" to fahrenheit,
    )

    fun trackJson(t: MusicTrack): JsonObject = obj("id" to t.id, "title" to t.title, "artist" to t.artist, "album" to t.album, "seconds" to t.seconds)

    fun tracksJson(tracks: List<MusicTrack>): JsonArray = JsonArray(tracks.map(::trackJson))

    /** Titel aus „storyMusic“ `cover` bzw. `load`: Zum Holen genügen Nummer und Länge. */
    fun track(request: JsonObject): MusicTrack? =
        request.long("track")?.takeIf { it > 0 }?.let { MusicTrack(it, "", "", "", request.int("seconds")?.coerceIn(0, SECONDS_MAX) ?: 0) }

    /** Musik unter einem Status: Titel und Ausschnitt. */
    data class Sound(val track: MusicTrack, val clip: ClipRange)

    /** Ist an „storyPost“ Musik? Dann muss [sound] sie auch lesen können (sonst BAD_REQUEST). */
    fun hasSound(request: JsonObject): Boolean = given(request, MUSIC_FIELD)

    /** `music` aus „storyPost“; null = fehlt bzw. unbrauchbar. Zu Langes kürzt StoryRepository auf die Länge eines Status. */
    fun sound(request: JsonObject): Sound? {
        val music = request[MUSIC_FIELD] as? JsonObject ?: return null
        val t = music["track"] as? JsonObject ?: return null
        val id = t.long("id")?.takeIf { it > 0 } ?: return null
        val start = music.long("startMs")?.takeIf { it >= 0 } ?: return null
        val end = music.long("endMs")?.takeIf { it > start } ?: return null
        val track = MusicTrack(id, t.str("title").orEmpty(), t.str("artist").orEmpty(), t.str("album").orEmpty(), t.int("seconds")?.coerceIn(0, SECONDS_MAX) ?: 0)
        return Sound(track, ClipRange(start, end))
    }

    /** Linkkarte unter einem Foto laden wie bisher? Nur `linkCard: false` stellt sie ab. */
    fun linkCard(request: JsonObject): Boolean = request.bool(LINK_CARD) != false

    /** So viele Stücke hat eine Datei von [size] Bytes; [chunkLength]: so lang ist Stück [index], 0 = gibt es nicht. */
    fun chunks(size: Long): Int = ((size + CHUNK - 1) / CHUNK).toInt()

    fun chunkLength(size: Long, index: Int): Int = if (index < 0) 0 else (size - index.toLong() * CHUNK).coerceIn(0, CHUNK.toLong()).toInt()

    /** Warum 3DNS Music nicht antwortete – was davon an den Computer darf ([Problem.ADDRESS] statt des Ziels der Weiterleitung). */
    enum class Problem { NO_FILE, ADDRESS, OTHER }

    /** [file]: Es ging um den Titel selbst – Weiterleitung oder 404 heißen dann, dass der Server ihn nicht als Datei hat (wie MusicPicker). */
    fun problem(e: ServerException, file: Boolean): Problem = when {
        file && (e.failure == ServerFailure.MOVED || e.status == 404) -> Problem.NO_FILE
        e.failure == ServerFailure.MOVED -> Problem.ADDRESS
        else -> Problem.OTHER
    }

    private const val NAME_MAX = 300
    private const val SECONDS_MAX = 864_000

    private fun given(json: JsonObject, key: String): Boolean = json[key].let { it != null && it !is JsonNull }

    private fun number(json: JsonObject, key: String): Double? = (json[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
}
