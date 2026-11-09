package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Moderatoren in Netz-Gruppen und -Communitys (Bridge-Link 1.30, „member“ moderator/unmoderator – nur Matrix): angeboten nur, wo
 * `caps.communityCmds` die Namen nennt (ohne Liste nie, anders als promote/demote); Aktionen am Mitglied in den Blättern der
 * Gruppeninfo und der Community; das Warten auf den neuen Stand.
 */
class NetModeratorsTest {
    private val features = listOf(NetCommunity.FEATURE)
    private val matrixCaps = """{"community":true,"communityCmds":["promote","demote","moderator","unmoderator"]}"""

    @Test
    fun onlyWhereTheNetworkNamesIt() {
        // WhatsApp (ohne Liste): Admins ja, Moderatoren nie – WhatsApp kennt nur Admins.
        assertTrue(NetCommunity.can(NetCommunity.PROMOTE, features, """{"community":true}"""))
        assertFalse(NetCommunity.can(NetCommunity.MODERATOR, features, """{"community":true}"""))
        assertFalse(NetCommunity.can(NetCommunity.UNMODERATOR, features, """{"community":true}"""))
        assertTrue(NetCommunity.can(NetCommunity.MODERATOR, features, matrixCaps))
        assertTrue(NetCommunity.can(NetCommunity.UNMODERATOR, features, matrixCaps))
        assertEquals(setOf(NetCommunity.MODERATOR), NetCommunity.commands("""{"community":true,"communityCmds":["moderator"]}"""))
        assertFalse("ohne community.v1 nie", NetCommunity.can(NetCommunity.MODERATOR, emptyList(), matrixCaps))
    }

    @Test
    fun groupSheetActions() {
        val caps = NetCaps.parse("""{"member_actions":{"invite":2,"kick":2,"ban":2}}""")
        val o = NetMembers.options(true, true, true, caps, NetMembers.Role.ADMIN, community = true, moderators = true)
        assertTrue(o.moderators)
        assertEquals(listOf("kick", "ban", "unban", "invite", "revoke", "promote", "demote", "moderator", "unmoderator"), o.list())
        // Mitglied ohne Rolle: Admin oder Moderator; Moderator: Admin oder Rolle weg (nicht „Als Admin entfernen“); Admin: absetzen.
        assertEquals(listOf("promote", "moderator", "kick", "ban"), NetMembers.actionsFor(o, mine = false, banned = false))
        assertEquals(listOf("promote", "unmoderator", "kick", "ban"), NetMembers.actionsFor(o, mine = false, banned = false, admin = true, moderator = true))
        assertEquals(listOf("demote", "kick", "ban"), NetMembers.actionsFor(o, mine = false, banned = false, admin = true))
        assertTrue(NetMembers.actionsFor(o, mine = true, banned = false, admin = true, moderator = true).isEmpty())
        // Ohne die Fähigkeit wie bisher; als einfaches Mitglied nie.
        val old = NetMembers.options(true, true, true, caps, NetMembers.Role.ADMIN, community = true)
        assertFalse(old.moderators)
        assertEquals(listOf("demote", "kick", "ban"), NetMembers.actionsFor(old, mine = false, banned = false, admin = true, moderator = true))
        assertFalse(NetMembers.options(true, true, true, caps, NetMembers.Role.MEMBER, community = true, moderators = true).moderators)
        assertTrue(NetMembers.isAction(NetMembers.SET_MODERATOR) && NetMembers.isAction(NetMembers.UNSET_MODERATOR))
        assertTrue(NetMembers.SET_MODERATOR in NetMembers.ROLE_ACTIONS && NetMembers.KICK !in NetMembers.ROLE_ACTIONS)
    }

    @Test
    fun settledAndTexts() {
        val joined = setOf("a")
        assertTrue(NetMembers.settled(NetMembers.SET_MODERATOR, "a", joined, emptySet(), admins = setOf("a"), moderators = setOf("a")))
        assertFalse(NetMembers.settled(NetMembers.SET_MODERATOR, "a", joined, emptySet()))
        assertTrue(NetMembers.settled(NetMembers.UNSET_MODERATOR, "a", joined, emptySet()))
        // Vom Moderator zum Admin: erst, wenn er kein Moderator mehr ist (Moderatoren tragen admin).
        assertFalse(NetMembers.settled(NetMembers.PROMOTE, "a", joined, emptySet(), admins = setOf("a"), moderators = setOf("a")))
        assertTrue(NetMembers.settled(NetMembers.PROMOTE, "a", joined, emptySet(), admins = setOf("a")))
        assertEquals(R.string.net_member_moderator_failed, NetMembers.failedRes(NetMembers.SET_MODERATOR))
        assertEquals(R.string.net_member_unmoderator_failed, NetMembers.failedRes(NetMembers.UNSET_MODERATOR))
        assertEquals(
            """{"chatId":"!g:b","member":"@x:y","action":"moderator"}""",
            NetMembers.args("!g:b", "@x:y", NetMembers.SET_MODERATOR).toString(),
        )
    }

    @Test
    fun communityRoleActions() {
        val member = CommunityMembers.Member("k1", "Anna", CommunityMembers.Role.MEMBER, mine = false)
        val mod = member.copy(role = CommunityMembers.Role.MODERATOR)
        val admin = member.copy(role = CommunityMembers.Role.ADMIN)
        val P = NetMembers.PROMOTE
        // Matrix-Space mit Moderatoren.
        assertEquals(listOf(P, NetMembers.SET_MODERATOR), CommunityMembers.roleActions(member, admin = true, native = false, netCan = true, netModerators = true))
        assertEquals(listOf(P, NetMembers.UNSET_MODERATOR), CommunityMembers.roleActions(mod, admin = true, native = false, netCan = true, netModerators = true))
        assertEquals(listOf(NetMembers.DEMOTE), CommunityMembers.roleActions(admin, admin = true, native = false, netCan = true, netModerators = true))
        // Nur Moderatoren, kein promote: ohne „Zum Admin machen“.
        assertEquals(listOf(NetMembers.SET_MODERATOR), CommunityMembers.roleActions(member, admin = true, native = false, netCan = false, netModerators = true))
        // Ohne Moderatoren wie bisher (Stufe 58); MeshUp-Communitys bekommen keine Netz-Moderatoren.
        assertEquals(listOf(P, NetMembers.DEMOTE), CommunityMembers.roleActions(mod, admin = true, native = false, netCan = true))
        assertEquals(listOf(P), CommunityMembers.roleActions(member, admin = true, native = true, netCan = false, netModerators = true))
        assertTrue(CommunityMembers.roleActions(member, admin = false, native = false, netCan = true, netModerators = true).isEmpty())
        assertTrue(CommunityMembers.roleActions(member.copy(mine = true), admin = true, native = false, netCan = true, netModerators = true).isEmpty())
    }
}
