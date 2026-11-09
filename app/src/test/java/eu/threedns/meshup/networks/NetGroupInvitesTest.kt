package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupInviteInfo
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Einladungen in Gruppen eines Netzes (Bridge-Link 1.28, groupinvite.v1, NetGroupInvites): Prüfen und Speichern der Einladung, Zeile
 * für Chatliste und Suche, wann „Beitreten“ geht, die Argumente und die Antwort von join_invite, Einladungslinks im Text.
 */
class NetGroupInvitesTest {
    private val info = GroupInviteInfo(
        jid = "120363401234567890@g.us",
        code = "AbCdEfGh1234",
        expiresAt = 1_795_255_200_000,
        name = "  Wandergruppe ",
        inviter = "227100908883975@lid",
        caption = " Wir wandern am Samstag! ",
        thumbnail = byteArrayOf(-1, -40, -1),
    )

    @Test
    fun acceptsAndStoresTheInvite() {
        val inv = NetGroupInvites.accept(info)!!
        assertEquals("Wandergruppe", inv.name)
        assertEquals("Wir wandern am Samstag!", inv.caption)
        assertEquals(1_795_255_200_000, inv.expiresAt)
        assertEquals(inv, NetGroupInvites.decode(NetGroupInvites.encode(inv)))
        assertNull(NetGroupInvites.decode("kaputt"))
        assertNull(NetGroupInvites.decode(null))
        // Unbrauchbares: ohne JID bzw. Code keine Karte; Leerraum, zu lang, leerer Name fallen weg.
        assertNull(NetGroupInvites.accept(info.copy(code = "")))
        assertNull(NetGroupInvites.accept(info.copy(jid = "a b@g.us")))
        assertNull(NetGroupInvites.accept(info.copy(jid = "1".repeat(201))))
        assertNull(NetGroupInvites.accept(null))
        val thin = NetGroupInvites.accept(info.copy(name = "  ", inviter = "x y", caption = "", expiresAt = -5))!!
        assertNull(thin.name)
        assertNull(thin.inviter)
        assertNull(thin.caption)
        assertEquals(0, thin.expiresAt)
        assertEquals(4000, NetGroupInvites.accept(info.copy(caption = "x".repeat(9000)))!!.caption!!.length)
    }

    @Test
    fun summaryAndJoinable() {
        val inv = NetGroupInvites.accept(info)!!
        assertEquals("Einladung zur WhatsApp-Gruppe „Wandergruppe“\nWir wandern am Samstag!", NetGroupInvites.summary(inv, "Einladung zur WhatsApp-Gruppe"))
        assertEquals("Einladung", NetGroupInvites.summary(inv.copy(name = null, caption = null), "Einladung"))
        val before = inv.expiresAt - 1
        assertTrue(NetGroupInvites.joinable(inv, outgoing = false, now = before))
        assertFalse("eigene", NetGroupInvites.joinable(inv, outgoing = true, now = before))
        assertFalse("abgelaufen", NetGroupInvites.joinable(inv, outgoing = false, now = inv.expiresAt))
        assertTrue("ohne Ablauf nie abgelaufen", NetGroupInvites.joinable(inv.copy(expiresAt = 0), outgoing = false, now = Long.MAX_VALUE))
        assertFalse("ohne Einladenden", NetGroupInvites.joinable(inv.copy(inviter = null), outgoing = false, now = before))
    }

    @Test
    fun joinArgsAndResult() {
        val inv = NetGroupInvites.accept(info)!!
        val args = NetGroupInvites.joinArgs("!dm:bridge", inv)
        assertEquals("!dm:bridge", args["chatId"]!!.jsonPrimitive.content)
        assertEquals(inv.jid, args["jid"]!!.jsonPrimitive.content)
        assertEquals(inv.code, args["code"]!!.jsonPrimitive.content)
        assertEquals(inv.expiresAt, args["expiresAt"]!!.jsonPrimitive.long)
        assertEquals(inv.inviter, args["inviter"]!!.jsonPrimitive.content)
        assertFalse("ohne Ablauf fehlt expiresAt", "expiresAt" in NetGroupInvites.joinArgs("!dm:bridge", inv.copy(expiresAt = 0)))
        assertEquals(setOf("chatId", "link"), NetGroupInvites.linkArgs("!dm:bridge", "https://chat.whatsapp.com/X").keys)

        assertEquals(NetGroupInvites.JoinResult("!grp:bridge", false), NetGroupInvites.result(buildJsonObject { put("chatId", "!grp:bridge") }))
        assertEquals(NetGroupInvites.JoinResult(null, true), NetGroupInvites.result(buildJsonObject { put("pending", true) }))
        assertEquals(NetGroupInvites.JoinResult(null, false), NetGroupInvites.result(null))
        assertEquals(NetGroupInvites.JoinResult(null, false), NetGroupInvites.result(Json.parseToJsonElement("""{"chatId": ""}""").jsonObject))
    }

    @Test
    fun inviteLinks() {
        val caps = """{"inviteLinks": ["https://chat.whatsapp.com/", 5, "ftp://x/", "http://kurz"], "status": true}"""
        val prefixes = NetGroupInvites.linkPrefixes(caps)
        assertEquals(listOf("https://chat.whatsapp.com/"), prefixes)
        assertEquals(emptyList<String>(), NetGroupInvites.linkPrefixes(null))
        assertEquals(emptyList<String>(), NetGroupInvites.linkPrefixes("""{"inviteLinks": "https://chat.whatsapp.com/"}"""))
        assertEquals("https://chat.whatsapp.com/AbC123", NetGroupInvites.inviteLinkIn("Komm dazu: https://chat.whatsapp.com/AbC123!", prefixes))
        assertEquals("https://chat.whatsapp.com/AbC123", NetGroupInvites.inviteLinkIn("(https://chat.whatsapp.com/AbC123)", prefixes))
        assertNull(NetGroupInvites.inviteLinkIn("https://chat.whatsapp.com/", prefixes))
        assertNull(NetGroupInvites.inviteLinkIn("https://chat.whatsapp.com/abc/def?x=1", prefixes))
        assertNull(NetGroupInvites.inviteLinkIn("https://example.org/AbC123", prefixes))
        assertNull(NetGroupInvites.inviteLinkIn("https://chat.whatsapp.com/AbC123", emptyList()))
        assertNull(NetGroupInvites.inviteLinkIn(null, prefixes))
    }

    @Test
    fun payloadRoundTrip() {
        val msg = Payload.Message(id = "\$inv", sentAt = 1, text = "This invitation …", groupInvite = info)
        val back = Codec.decodePayload(Codec.encodePayload(msg)) as Payload.Message
        assertEquals(info, back.groupInvite)
        assertArrayEquals(info.thumbnail, back.groupInvite!!.thumbnail)
        // Ohne Einladung dieselben Bytes wie bisher (das Feld fehlt).
        val plain = Payload.Message(id = "\$m", sentAt = 1, text = "Hallo")
        assertNull((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.Message).groupInvite)
    }
}
