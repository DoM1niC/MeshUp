package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.CustomEmojis
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 41: eigene Emoji der Netze am Computer ([DesktopCustomEmojis]) – `emojis` an Nachrichten mit den vereinbarten Feldern
 * (nur Bereiche, die zum Text passen), `image` an Reaktionen und die Anfrage „customEmoji“ (nur gültige Kennungen). Die Seite
 * des Computers prüft desktop/test/customemoji.test.js.
 */
class DesktopLevel41Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val hash = "ab".repeat(32)

    @Test
    fun level41() {
        assertTrue(DesktopProtocol.API_LEVEL >= 41)
        assertEquals(41, DesktopCustomEmojis.API)
        assertEquals("customEmoji", DesktopCustomEmojis.MEDIA)
    }

    @Test
    fun messageJsonHasTheAgreedKeys() {
        val text = "gg :steamhappy: 😀 :sad:"
        val encoded = CustomEmojis.encode(
            listOf(
                CustomEmojis.Span(3, 12, ":steamhappy:", "$hash.gif", 54, 54, animated = true),
                CustomEmojis.Span(19, 5, ":sad:", "$hash.png", 18, 18),
                // Passt nicht (mehr) zum Text: fällt weg.
                CustomEmojis.Span(0, 5, ":xyz:", "$hash.png"),
            ),
        )
        val json = DesktopCustomEmojis.json(encoded, text)!!
        assertEquals(2, json.size)
        val first = json[0].jsonObject
        assertEquals(listOf("start", "length", "name", "id", "animated", "w", "h"), first.keys.toList())
        assertEquals(JsonPrimitive(3), first["start"])
        assertEquals(JsonPrimitive(12), first["length"])
        assertEquals(JsonPrimitive(":steamhappy:"), first["name"])
        assertEquals(JsonPrimitive(hash), first["id"])
        assertEquals(JsonPrimitive(true), first["animated"])
        assertEquals(JsonPrimitive(19), json[1].jsonObject["start"])
        assertNull(DesktopCustomEmojis.json(null, text))
        assertNull(DesktopCustomEmojis.json(encoded, "anders"))
    }

    @Test
    fun reactionsAndRequests() {
        assertEquals(hash, DesktopCustomEmojis.reactionImage("$hash.webp"))
        assertNull(DesktopCustomEmojis.reactionImage(null))
        assertNull(DesktopCustomEmojis.reactionImage("../x.png"))
        val request = { s: String -> Json.parseToJsonElement(s).jsonObject }
        assertEquals(hash, DesktopCustomEmojis.idOf(request("""{"emoji": "${hash.uppercase()}"}""")))
        assertNull(DesktopCustomEmojis.idOf(request("""{"emoji": "../../identity.bin"}""")))
        assertNull(DesktopCustomEmojis.idOf(request("""{"emoji": 5}""")))
        assertNull(DesktopCustomEmojis.idOf(request("""{}""")))
        assertEquals(listOf("$hash.png", "$hash.gif", "$hash.webp", "$hash.jpg"), DesktopCustomEmojis.candidates(hash))
        assertTrue(DesktopCustomEmojis.candidates(hash).all { CustomEmojis.isFile(it) })
    }

    @Test
    fun requestsAreWired() {
        assertTrue(api.contains("DesktopCustomEmojis.MEDIA -> customEmojiMedia(request)"))
        assertTrue(api.contains("\"emojis\" to if (cardText == null) DesktopCustomEmojis.json(m.emojis, m.text) else null"))
        assertTrue(api.contains("\"image\" to list.firstNotNullOfOrNull { DesktopCustomEmojis.reactionImage(it.emojiImage) }"))
        assertTrue(api.contains("\"image\" to DesktopCustomEmojis.reactionImage(r.emojiImage)"))
    }
}
