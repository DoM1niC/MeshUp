package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.MapLocationRow
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 24: Karte am Computer wie in der App – Kacheln vom Handy, Live-Standorte, eigenen beenden. */
class DesktopLevel24Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private fun row(id: String, until: Long, outgoing: Boolean = false, lat: Double? = 52.5, updated: Long = 0, name: String? = "Lucas") = MapLocationRow(
        MessageEntity(
            id = id,
            conversationId = "c-$id",
            senderKey = if (outgoing) "me" else "a1".repeat(32),
            outgoing = outgoing,
            kind = MessageKind.LOCATION,
            timestamp = 1_000,
            sentAt = 1_000,
            latitude = lat,
            longitude = 13.4,
            accuracy = 12f,
            liveUntil = until,
            locationUpdatedAt = updated,
        ),
        senderName = name,
        senderAvatar = null,
    )

    @Test
    fun mapCameWithLevel24() {
        assertTrue(DesktopProtocol.API_LEVEL >= 24)
        assertEquals(24, DesktopMap.API)
        assertEquals(listOf("mapTile", "liveStop", "liveMap"), DesktopMap.REQUESTS)
        assertEquals("liveMap", DesktopMap.EVENT)
        assertFalse(DesktopMap.eventWanted(23))
        assertFalse(DesktopMap.eventWanted(null))
        assertTrue(DesktopMap.eventWanted(24))
    }

    @Test
    fun onlyRealTiles() {
        assertTrue(DesktopMap.validTile(0, 0, 0))
        assertTrue(DesktopMap.validTile(19, (1 shl 19) - 1, 0))
        assertFalse(DesktopMap.validTile(20, 0, 0))
        assertFalse(DesktopMap.validTile(-1, 0, 0))
        assertFalse(DesktopMap.validTile(2, 4, 0))
        assertFalse(DesktopMap.validTile(2, 0, -1))
        assertFalse(DesktopMap.validTile(null, 0, 0))
    }

    @Test
    fun eventCarriesRunningLiveLocations() {
        val now = 10_000L
        val rows = listOf(row("a", until = 20_000, updated = 9_000), row("b", until = 9_999), row("c", until = 20_000, lat = null), row("d", until = 30_000, outgoing = true))
        assertEquals(listOf("a", "d"), DesktopMap.running(rows, now).map { it.message.id })
        val e = DesktopMap.entry(rows[0], "av1")
        assertEquals("a", e["message"])
        assertEquals("c-a", e["chat"])
        assertEquals("Lucas", e["name"])
        assertEquals("av1", e["avatarId"])
        assertEquals(false, e["own"])
        assertEquals(52.5, e["lat"])
        assertEquals(12f, e["accuracy"])
        assertEquals(9_000L, e["updated"])
        assertEquals(20_000L, e["until"])
        // Ohne eigene Zeit der Position: die der Nachricht; ohne Namen der Ersatzname wie in der App.
        val plain = DesktopMap.entry(row("x", until = 20_000, name = null), null)
        assertEquals(1_000L, plain["updated"])
        assertTrue((plain["name"] as String).isNotBlank())
    }

    @Test
    fun phoneAnswersTheNewRequests() {
        assertTrue(api.contains("DesktopMap.TILE -> mapTile(request)"))
        assertTrue(api.contains("DesktopMap.STOP -> liveStop(request)"))
        assertTrue(api.contains("DesktopMap.LIVE -> "))
        // „Kartenausschnitte laden“ aus: keine Kacheln, wie in der App.
        assertTrue(api.contains("if (!settings.settings.value.mapPreviews) fail(R.string.desktop_error_maps_off)\n        val z = request.int(\"z\")"))
        val bridge = File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
        assertTrue(bridge.contains("if (DesktopMap.eventWanted(remoteApi)) launch { api.pushLiveMap(this@DesktopSession) }"))
    }

    @Test
    fun computerKnowsLevel24() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 24)
        assertEquals(DesktopMap.REQUESTS.joinToString(" "), Regex("""const LEVEL_24 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bliveMap: 24,""").containsMatchIn(compat))
    }
}
