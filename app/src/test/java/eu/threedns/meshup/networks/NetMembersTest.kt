package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mitglieder einer Netz-Gruppe verwalten (Bridge-Link 1.14, member.v1): Was die App anbietet (Feature der Bridge,
 * member_actions des Chats, meine Rolle), wie der Befehl aussieht, wann der neue Stand da ist und wie Fehler erklärt werden.
 */
class NetMembersTest {

    /** member_actions wie bei mautrix-whatsapp (capabilities.go): hinzufügen, entfernen, verlassen – kein Bann. */
    private val whatsapp = NetCaps.parse("""{"reply":2,"member_actions":{"invite":2,"kick":2,"leave":2}}""")

    /** Ein Matrix-Raum wie von der Bridge (Vektor net-chat-member-matrix): auch bannen (entbannen nennt mautrix nicht – es geht mit). */
    private val matrix = NetCaps.parse("""{"reply":2,"member_actions":{"ban":2,"invite":2,"kick":2,"leave":2,"revoke_invite":2}}""")

    private fun options(caps: NetCaps, role: NetMembers.Role, supported: Boolean = true, group: Boolean = true, active: Boolean = true) =
        NetMembers.options(supported, group, active, caps, role)

    @Test
    fun memberActionsFromTheRoomFeatures() {
        assertEquals(setOf("invite", "kick", "leave"), whatsapp.memberActions)
        assertEquals(setOf("invite", "kick", "ban", "leave", "revoke_invite", "unban"), matrix.memberActions)
        // Live kommen die Stufen mitunter als Kommazahl.
        assertEquals(setOf("invite", "kick"), NetCaps.parse("""{"member_actions":{"invite":2.0,"kick":1.0,"ban":0.0}}""").memberActions)
        // Ausdrücklich ohne Entbannen bzw. Stufe 0 (bridgev2 lässt sie meist weg) heißt „geht nicht“.
        assertEquals(setOf("ban"), NetCaps.parse("""{"member_actions":{"ban":1,"unban":0}}""").memberActions)
        assertEquals(setOf("unban"), NetCaps.parse("""{"member_actions":{"ban":-1,"unban":2}}""").memberActions)
        assertEquals(emptySet<String>(), NetCaps.parse("""{"member_actions":{"kick":0,"invite":-2}}""").memberActions)
        // Ohne Angabe nichts – auch ohne Fähigkeiten überhaupt (ältere Bridge, Chat noch ohne Stand).
        assertEquals(emptySet<String>(), NetCaps.parse("""{"reply":2}""").memberActions)
        assertEquals(emptySet<String>(), NetCaps.parse(null).memberActions)
        assertEquals(emptySet<String>(), NetCaps.DEFAULT.memberActions)
    }

    @Test
    fun rolesFromTheBridge() {
        for (r in listOf("admin", "Admin", "owner", "creator", "superadmin", "moderator")) assertEquals(r, NetMembers.Role.ADMIN, NetMembers.roleOf(r))
        for (r in listOf("member", "user")) assertEquals(r, NetMembers.Role.MEMBER, NetMembers.roleOf(r))
        for (r in listOf(null, "", " ", "irgendwas")) assertEquals("$r", NetMembers.Role.UNKNOWN, NetMembers.roleOf(r))
        assertTrue(NetMembers.isAdmin("admin"))
        assertTrue(NetMembers.isAdmin("owner"))
        assertFalse(NetMembers.isAdmin("member"))
        assertFalse(NetMembers.isAdmin(null))
    }

    @Test
    fun ownRoleFromTheLastNetChatElseFromTheStoredList() {
        assertEquals(NetMembers.Role.ADMIN, NetMembers.ownRole("admin", storedAdmin = false))
        assertEquals(NetMembers.Role.MEMBER, NetMembers.ownRole("member", storedAdmin = true))
        // Die Bridge nannte keine Rolle: unbekannt, auch wenn gespeichert „kein Admin“ steht.
        assertEquals(NetMembers.Role.UNKNOWN, NetMembers.ownRole("", storedAdmin = false))
        // Seit dem Start noch kein NetChat: die gespeicherte Liste.
        assertEquals(NetMembers.Role.ADMIN, NetMembers.ownRole(null, storedAdmin = true))
        assertEquals(NetMembers.Role.MEMBER, NetMembers.ownRole(null, storedAdmin = false))
        assertEquals(NetMembers.Role.UNKNOWN, NetMembers.ownRole(null, storedAdmin = null))
    }

    @Test
    fun whatIsOfferedDependsOnFeatureCapsAndRole() {
        // WhatsApp als Admin: entfernen und hinzufügen, kein Bannen, kein Grund.
        val wa = options(whatsapp, NetMembers.Role.ADMIN)
        assertEquals(NetMembers.Options(kick = true, ban = false, unban = false, invite = true, revoke = true), wa)
        assertFalse(wa.reason)
        assertEquals(listOf("kick", "invite", "revoke"), wa.list())
        // Matrix als Admin: alles, mit Grund.
        val mx = options(matrix, NetMembers.Role.ADMIN)
        assertEquals(listOf("kick", "ban", "unban", "invite", "revoke"), mx.list())
        assertTrue(mx.reason)
        // Rolle unbekannt: trotzdem anbieten (die Bridge sagt not_allowed, wenn nicht).
        assertEquals(mx, options(matrix, NetMembers.Role.UNKNOWN))
        // Sicher kein Admin: nur hinzufügen bzw. einladen (bei Matrix dürfen das oft alle) – kein Entfernen, Bannen, Zurückziehen.
        assertEquals(NetMembers.Options(kick = false, ban = false, unban = false, invite = true, revoke = false), options(matrix, NetMembers.Role.MEMBER))
        assertEquals(listOf("invite"), options(whatsapp, NetMembers.Role.MEMBER).list())
        assertFalse(options(matrix, NetMembers.Role.MEMBER).reason)
        // Bridge ohne member.v1, Einzelchat, nicht mehr dabei: nichts.
        assertEquals(NetMembers.Options.NONE, options(matrix, NetMembers.Role.ADMIN, supported = false))
        assertEquals(NetMembers.Options.NONE, options(matrix, NetMembers.Role.ADMIN, group = false))
        assertEquals(NetMembers.Options.NONE, options(matrix, NetMembers.Role.ADMIN, active = false))
        assertFalse(NetMembers.Options.NONE.any)
        // Ohne member_actions (ältere Bridge, Snapchat): nichts.
        assertFalse(options(NetCaps.parse("""{"reply":2}"""), NetMembers.Role.ADMIN).any)
    }

    @Test
    fun onlyGroupsAreManaged() {
        assertTrue(NetMembers.isGroup("group", null))
        assertTrue("ältere Einträge ohne Art", NetMembers.isGroup(null, null))
        for (kind in listOf("dm", "status", "channel", "space")) assertFalse(kind, NetMembers.isGroup(kind, null))
        assertFalse(NetMembers.isGroup("group", "x:12345678:whatsapp:lid-1"))
    }

    @Test
    fun actionsPerMember() {
        val mx = options(matrix, NetMembers.Role.ADMIN)
        assertEquals(listOf("kick", "ban"), NetMembers.actionsFor(mx, mine = false, banned = false))
        assertEquals(listOf("unban"), NetMembers.actionsFor(mx, mine = false, banned = true))
        assertEquals(emptyList<String>(), NetMembers.actionsFor(mx, mine = true, banned = false))
        // Eingeladen (Matrix): nur die Einladung zurückziehen – als kick.
        assertEquals(listOf("kick"), NetMembers.actionsFor(mx, mine = false, banned = false, invited = true))
        assertEquals(emptyList<String>(), NetMembers.actionsFor(options(matrix, NetMembers.Role.MEMBER), mine = false, banned = false, invited = true))
        val wa = options(whatsapp, NetMembers.Role.ADMIN)
        assertEquals(listOf("kick"), NetMembers.actionsFor(wa, mine = false, banned = false))
        assertEquals(emptyList<String>(), NetMembers.actionsFor(wa, mine = false, banned = true))
        assertEquals(emptyList<String>(), NetMembers.actionsFor(NetMembers.Options.NONE, mine = false, banned = false))
    }

    @Test
    fun commandArgsLikeTheContract() {
        val ghost = "@matrix_carl=3aexample.org:bridge.meshup.invalid"
        val kick = NetMembers.args("!raum:bridge.meshup.invalid", ghost, NetMembers.KICK)
        assertEquals(setOf("chatId", "member", "action"), kick.keys)
        assertEquals("!raum:bridge.meshup.invalid", kick.getValue("chatId").jsonPrimitive.content)
        assertEquals(ghost, kick.getValue("member").jsonPrimitive.content)
        assertEquals("kick", kick.getValue("action").jsonPrimitive.content)
        val ban = NetMembers.args("!raum:bridge.meshup.invalid", ghost, NetMembers.BAN, "  Spam  ")
        assertEquals("Spam", ban.getValue("reason").jsonPrimitive.content)
        // Leerer Grund fehlt ganz, zu langer wird gekürzt.
        assertFalse("reason" in NetMembers.args("!r:x", ghost, NetMembers.BAN, "   ").keys)
        assertEquals(NetMembers.MAX_REASON, NetMembers.args("!r:x", ghost, NetMembers.BAN, "x".repeat(1000)).getValue("reason").jsonPrimitive.content.length)
        assertEquals("""{"chatId":"!r:x","member":"$ghost","action":"invite"}""", NetMembers.args("!r:x", ghost, NetMembers.INVITE).toString())
        assertTrue(NetMembers.isAction("unban"))
        assertFalse(NetMembers.isAction("leave"))
        assertFalse(NetMembers.isAction(null))
    }

    @Test
    fun newStateArrived() {
        val joined = setOf("x:a", "x:b")
        val banned = setOf("x:c")
        assertTrue(NetMembers.settled(NetMembers.KICK, "x:z", joined, banned))
        assertFalse(NetMembers.settled(NetMembers.KICK, "x:a", joined, banned))
        assertTrue(NetMembers.settled(NetMembers.BAN, "x:c", joined, banned))
        assertFalse(NetMembers.settled(NetMembers.BAN, "x:b", joined, banned))
        assertTrue(NetMembers.settled(NetMembers.UNBAN, "x:a", joined, banned))
        assertFalse(NetMembers.settled(NetMembers.UNBAN, "x:c", joined, banned))
        assertTrue(NetMembers.settled(NetMembers.INVITE, "x:a", joined, banned))
        assertFalse(NetMembers.settled(NetMembers.INVITE, "x:new", joined, banned))
        // Matrix: Eingeladen ist auch angekommen; eine zurückgezogene Einladung erst, wenn sie weg ist.
        assertTrue(NetMembers.settled(NetMembers.INVITE, "x:new", joined, banned, invited = setOf("x:new")))
        assertFalse(NetMembers.settled(NetMembers.KICK, "x:new", joined, banned, invited = setOf("x:new")))
        assertTrue(NetMembers.settled(NetMembers.KICK, "x:new", joined, banned, invited = emptySet()))
    }

    @Test
    fun errorsOfTheBridge() {
        // Keine Rechte: die Meldung der Bridge wörtlich, ohne sie der eigene Text.
        val denied = NetMembers.errorText(NetMembers.KICK, "not_allowed", " Nur Admins dürfen Mitglieder entfernen ")
        assertEquals(R.string.net_member_error_not_allowed, denied?.res)
        assertEquals("Nur Admins dürfen Mitglieder entfernen", denied?.bridgeMessage)
        assertNull(NetMembers.errorText(NetMembers.KICK, "not_allowed", "")?.bridgeMessage)
        // Beispiele der Bridge (Vektoren result-member-*): die Meldung wörtlich.
        assertEquals("Zum Bannen brauchst du in diesem Raum Machtstufe 50, du hast 0.", NetMembers.errorText(NetMembers.BAN, "not_allowed", "Zum Bannen brauchst du in diesem Raum Machtstufe 50, du hast 0.")?.bridgeMessage)
        assertEquals(
            NetMembers.ErrorText(R.string.net_member_error_unsupported, "WhatsApp kann in diesem Chat keine Mitglieder bannen."),
            NetMembers.errorText(NetMembers.BAN, "unsupported", "WhatsApp kann in diesem Chat keine Mitglieder bannen."),
        )
        assertEquals("Dave ist nicht in dieser Gruppe.", NetMembers.errorText(NetMembers.KICK, "not_found", "Dave ist nicht in dieser Gruppe.")?.bridgeMessage)
        // Die Bridge kann member.v1 nicht (Meldung des Gateways): eigener Text mit dem Netz.
        assertEquals(NetMembers.ErrorText(R.string.net_member_error_unsupported), NetMembers.errorText(NetMembers.BAN, "unsupported", "Das kann die Bridge für WhatsApp nicht (member.v1)"))
        assertEquals(R.string.net_member_error_not_found, NetMembers.errorText(NetMembers.KICK, "not_found", "")?.res)
        assertEquals(R.string.net_member_error_unknown_person, NetMembers.errorText(NetMembers.INVITE, "not_found", null)?.res)
        assertEquals(NetMembers.ErrorText(R.string.net_member_error_failed, "kaputt"), NetMembers.errorText(NetMembers.INVITE, "bad_request", "kaputt"))
        // Alles andere wie bei anderen Befehlen (Networks.errorText).
        assertNull(NetMembers.errorText(NetMembers.KICK, "network_error", "x"))
        assertNull(NetMembers.errorText(NetMembers.KICK, null, null))
        assertEquals(R.string.net_member_kick_failed, NetMembers.failedRes(NetMembers.KICK))
        assertEquals(R.string.net_member_ban_failed, NetMembers.failedRes(NetMembers.BAN))
        assertEquals(R.string.net_member_unban_failed, NetMembers.failedRes(NetMembers.UNBAN))
        assertEquals(R.string.net_member_invite_failed, NetMembers.failedRes(NetMembers.INVITE))
        assertEquals(R.string.net_member_revoke_failed, NetMembers.failedRes(NetMembers.REVOKE))
    }
}
