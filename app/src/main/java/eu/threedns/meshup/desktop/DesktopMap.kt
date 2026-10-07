package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MapLocationRow
import eu.threedns.meshup.location.MapTiles

/**
 * Karte am Computer (Funktionsstufe 24) wie die in der App (ui.location.LocationViewScreen): Ein Klick auf einen Standort
 * öffnet sie statt OpenStreetMap im Browser, „Live-Standorte“ zeigt alle, die gerade ihren Standort mit mir teilen. Ohne
 * Android, damit es sich testen lässt; beantwortet wird in [DesktopApi], das Ereignis startet DesktopBridge.
 *
 *  - `{t: "mapTile", z, x, y}` → `{mime: "image/png", data}`: eine OSM-Kachel – der Computer lädt nichts selbst aus dem
 *    Netz, das Handy nimmt seinen Kachel-Speicher (location.StaticMap, nach den Regeln der OSM-Server). MAPS_OFF, wenn
 *    „Kartenausschnitte laden“ aus ist (dann zeigt der Computer ein neutrales Raster wie die App).
 *  - `{t: "liveStop", message?}` → `{}`: eigenen Live-Standort beenden wie „Beenden“ in der App – den der Nachricht
 *    [message], ohne sie alle eigenen.
 *  - `{t: "liveMap"}` → `{live: […]}` und das Ereignis `{t: "event", e: "liveMap", live: […]}`: laufende Live-Standorte
 *    (eigene und die, die andere mit mir teilen – wie ChatRepository.observeLiveMap). Das Ereignis kommt gleich beim
 *    Verbinden und bei jeder Änderung, nur an Computer ab Stufe [API] ([eventWanted]); die Anfrage für den Stand, wenn die
 *    Oberfläche das erste verpasst hat (etwa beim Neuladen). Je Eintrag ([entry]): `message`, `chat`, `key`, `name`,
 *    `avatarId`, `own`, `lat`, `lon`, `accuracy`, `updated` (letzte Position), `until` (Ende der Freigabe). Wer veraltet
 *    ist und wie es zusammengefasst wird, rechnet der Computer wie ui.location.MapPeople (mappeople.js).
 */
internal object DesktopMap {
    /** Ab dieser Stufe des Handys gibt es Anfragen und Ereignis (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 24

    const val TILE = "mapTile"
    const val STOP = "liveStop"

    /** Anfrage und Ereignis heißen gleich. */
    const val LIVE = "liveMap"
    const val EVENT = LIVE

    /** Neue Anfragen dieser Stufe (für den Abgleich mit phonecompat.js). */
    val REQUESTS = listOf(TILE, STOP, LIVE)

    /** Bekommt dieser Computer ([remoteApi] aus seiner Info im Handshake) das Ereignis? */
    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    /** Gibt es die Kachel [z]/[x]/[y] überhaupt (Zoom 0–19, x und y innerhalb der Weltkarte)? */
    fun validTile(z: Int?, x: Int?, y: Int?): Boolean =
        z != null && x != null && y != null && z in 0..MapTiles.MAX_ZOOM && x in 0 until MapTiles.tileCount(z) && MapTiles.isValidTileY(y, z)

    /** Was ins Ereignis kommt: nur, was jetzt ([now]) noch läuft und eine Position hat. */
    fun running(rows: List<MapLocationRow>, now: Long): List<MapLocationRow> =
        rows.filter { it.message.liveUntil > now && it.message.latitude != null && it.message.longitude != null }

    /** Ein Eintrag; [avatarId] = Profilbild des Absenders (eigene: das eigene). */
    fun entry(row: MapLocationRow, avatarId: String?): Map<String, Any?> {
        val m = row.message
        return mapOf(
            "message" to m.id,
            "chat" to m.conversationId,
            "key" to m.senderKey,
            "name" to (row.senderName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(m.senderKey)),
            "avatarId" to avatarId,
            "own" to m.outgoing,
            "lat" to m.latitude,
            "lon" to m.longitude,
            "accuracy" to m.accuracy,
            "updated" to (m.locationUpdatedAt.takeIf { it > 0 } ?: m.timestamp),
            "until" to m.liveUntil,
        )
    }
}
