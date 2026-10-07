package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.networks.NetCaps
import eu.threedns.meshup.networks.NetMembers
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 22: Mitglieder einer Netz-Gruppe am Computer verwalten – „chatInfo“, „netMember“ und „netMemberCandidates“. */
class DesktopLevel22Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private val matrix = NetMembers.options(true, true, true, NetCaps.parse("""{"member_actions":{"kick":2,"ban":2,"invite":2}}"""), NetMembers.Role.ADMIN)
    private val whatsapp = NetMembers.options(true, true, true, NetCaps.parse("""{"member_actions":{"kick":2,"invite":2,"leave":2}}"""), NetMembers.Role.ADMIN)

    @Test
    fun netMembersCameWithLevel22() {
        assertTrue(DesktopProtocol.API_LEVEL >= 22)
        assertEquals(22, DesktopNetMembers.API)
        assertEquals("netMember", DesktopNetMembers.MEMBER)
        assertEquals("netMemberCandidates", DesktopNetMembers.CANDIDATES)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
        // Die Antwort kommt vor dem Zeitlimit des Computers (20 s, desktop/src/shared/link.js).
        assertTrue(DesktopNetMembers.WAIT_MS < 20_000)
        assertEquals("MEMBER_FAILED", DesktopApi.ERROR_CODES[R.string.desktop_error_member_failed])
    }

    @Test
    fun requestsAreChecked() {
        assertEquals("ban", DesktopNetMembers.action(obj("action" to "ban")))
        assertNull(DesktopNetMembers.action(obj("action" to "leave")))
        assertNull(DesktopNetMembers.action(obj()))
        assertTrue(DesktopNetMembers.allowed(matrix, "ban"))
        assertTrue(DesktopNetMembers.allowed(matrix, "unban"))
        // WhatsApp kennt keinen Bann – auch nicht vom Computer aus.
        assertFalse(DesktopNetMembers.allowed(whatsapp, "ban"))
        assertTrue(DesktopNetMembers.allowed(whatsapp, "kick"))
        assertFalse(DesktopNetMembers.allowed(NetMembers.Options.NONE, "kick"))
        // Einladung zurückziehen: „kick“ an einem Eingeladenen – auch wenn ich niemanden entfernen dürfte.
        val revokeOnly = NetMembers.Options(kick = false, ban = false, unban = false, invite = true, revoke = true)
        assertTrue(DesktopNetMembers.allowed(revokeOnly, "kick", invited = true))
        assertFalse(DesktopNetMembers.allowed(revokeOnly, "kick"))
        assertEquals("@gast:example.org", DesktopNetMembers.identifier(obj("identifier" to "  @gast:example.org ")))
        assertNull(DesktopNetMembers.identifier(obj("identifier" to "   ")))
        assertNull(DesktopNetMembers.identifier(obj("identifier" to "x".repeat(DesktopNetMembers.MAX_IDENTIFIER + 1))))
        assertNull(DesktopNetMembers.identifier(obj()))
    }

    @Test
    fun chatInfoCarriesActionsBannedAndCount() {
        val fields = obj(*DesktopNetMembers.infoFields(matrix, 1234, listOf(obj("key" to "x:12345678:matrix:dora", "name" to "Dora", "detail" to null))))
        assertEquals(listOf("kick", "ban", "unban", "invite", "revoke"), fields.getValue("memberActions").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(true, fields.getValue("reason").jsonPrimitive.boolean)
        assertEquals(1234, fields.getValue("memberCount").jsonPrimitive.int)
        assertEquals(1, fields.getValue("banned").jsonArray.size)
        assertEquals(0, fields.getValue("invited").jsonArray.size)
        val wa = obj(*DesktopNetMembers.infoFields(whatsapp, 0, emptyList()))
        assertEquals(listOf("kick", "invite", "revoke"), wa.getValue("memberActions").jsonArray.map { (it as JsonPrimitive).content })
        assertEquals(false, wa.getValue("reason").jsonPrimitive.boolean)
    }

    @Test
    fun apiAnswersTheRequests() {
        assertTrue(api.contains("DesktopNetMembers.MEMBER -> netMember(request)"))
        assertTrue(api.contains("DesktopNetMembers.CANDIDATES -> netMemberCandidates(session, request)"))
        // Nur, was ich in der App auch dürfte; die Antwort nennt nie „id“ (das ist die Kennung der Antwort).
        val body = api.substringAfter("private suspend fun netMember(").substringBefore("\n    }\n")
        assertTrue(body.contains("if (!DesktopNetMembers.allowed(options, action, invited)) fail(R.string.desktop_error_not_allowed)"))
        assertTrue(body.contains("withTimeoutOrNull(DesktopNetMembers.WAIT_MS)"))
        val candidates = api.substringAfter("private suspend fun netMemberCandidates(").substringBefore("\n    }\n")
        assertFalse(candidates.contains("\"id\" to"))
    }

    @Test
    fun computerKnowsLevel22() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 22)
        assertEquals("netMember netMemberCandidates", Regex("""const LEVEL_22 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bnetMembers: 22,""").containsMatchIn(compat))
        val e2e = File("../desktop/tools/netmember-e2e.js").readText()
        assertTrue(e2e.contains("req.t === 'netMember'") && e2e.contains("req.t === 'netMemberCandidates'"))
    }
}
