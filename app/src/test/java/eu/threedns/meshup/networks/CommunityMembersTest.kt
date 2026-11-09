package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.GroupMemberEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mitglieder einer Community (Bridge-Link 1.26, communitymembers.v1; MeshUp: Ankündigungsgruppe): Rollen Admin/Moderator, Reihenfolge
 * (ich, Admins, Moderatoren, Namen, Eingeladene), Zahl, „Alle ansehen“, Suche; dazu was NetCommunity für Einladen und Einladungslink
 * anbietet bzw. liest.
 */
class CommunityMembersTest {
    private val me = "me"

    private fun m(key: String, name: String, admin: Boolean = false, moderator: Boolean = false, anonymous: Boolean = false) =
        GroupMemberEntity("x:b:space", key, name, admin = admin || moderator, anonymous = anonymous, moderator = moderator)

    @Test
    fun ordersMeAdminsModeratorsThenNames() {
        val stored = listOf(
            m("x:b:w:zoe", "Zoë"),
            m("x:b:w:carl", "Carl", moderator = true),
            m("x:b:w:anna", "anna", admin = true),
            m(me, "Ich", admin = false),
            m("x:b:w:ben", "Ben"),
            m("x:b:w:ben", "Ben doppelt"),
        )
        val list = CommunityMembers.list(stored, listOf("x:b:w:dora" to "Dora", "x:b:w:ben" to "Ben", me to "Ich"), me) { it.name }
        assertEquals(listOf(me, "x:b:w:anna", "x:b:w:carl", "x:b:w:ben", "x:b:w:zoe", "x:b:w:dora"), list.map { it.key })
        assertTrue(list.first().mine)
        assertEquals(CommunityMembers.Role.ADMIN, list[1].role)
        assertEquals(CommunityMembers.Role.MODERATOR, list[2].role)
        assertEquals(CommunityMembers.Role.MEMBER, list[3].role)
        assertTrue("Eingeladene zuletzt", list.last().invited)
        assertEquals(1, list.count { it.key == "x:b:w:ben" })
    }

    @Test
    fun moderatorCountsAsAdminElsewhere() {
        // Bridge: role „moderator“ (Matrix 50–99) – für Rechte wie ein Admin, nur angezeigt als Moderator.
        assertTrue(NetMembers.isAdmin("moderator"))
        assertTrue(NetMembers.isModerator("Moderator "))
        assertFalse(NetMembers.isModerator("admin"))
        assertFalse(NetMembers.isModerator(null))
        assertEquals(CommunityMembers.Role.MODERATOR, CommunityMembers.roleOf(m("k", "K", moderator = true)))
        assertEquals(CommunityMembers.Role.ADMIN, CommunityMembers.roleOf(m("k", "K", admin = true)))
    }

    @Test
    fun countPreviewAndSearch() {
        assertEquals(214, CommunityMembers.count(214, 6))
        assertEquals(6, CommunityMembers.count(0, 6))
        val list = CommunityMembers.list((1..6).map { m("k$it", "Person $it") } + m("k7", "José Müller"), emptyList(), me) { it.name }
        assertTrue(CommunityMembers.hasMore(list, list.size))
        val few = list.take(3)
        assertFalse(CommunityMembers.hasMore(few, 3))
        assertTrue("die Bridge kennt mehr, als sie schickt", CommunityMembers.hasMore(few, 900))
        assertEquals(listOf("k7"), CommunityMembers.search(list, "jose mül").map { it.key })
        assertEquals(listOf("k7"), CommunityMembers.search(list, "MÜLLER").map { it.key })
        assertEquals(list, CommunityMembers.search(list, "  "))
        assertTrue(CommunityMembers.search(list, "niemand").isEmpty())
    }

    @Test
    fun memberCommandsNeedTheNewFeature() {
        val features = listOf(NetCommunity.FEATURE, NetCommunity.FEATURE_MEMBERS)
        val wa = """{"community":true,"communityMembers":true}"""
        // WhatsApp ohne communityCmds: invite und community_invite_link gehen mit communityMembers.
        assertTrue(NetCommunity.can(NetCommunity.INVITE, features, wa))
        assertTrue(NetCommunity.can(NetCommunity.INVITE_LINK, features, wa))
        assertTrue(NetCommunity.membersSupported(features, wa))
        // Ältere Bridge: ohne Feature bzw. ohne caps.communityMembers nie – auch ohne Liste.
        assertFalse(NetCommunity.can(NetCommunity.INVITE, listOf(NetCommunity.FEATURE), wa))
        assertFalse(NetCommunity.can(NetCommunity.INVITE_LINK, features, """{"community":true}"""))
        assertFalse(NetCommunity.membersSupported(features, """{"community":true}"""))
        assertTrue("alte Befehle bleiben", NetCommunity.can(NetCommunity.GROUPS, listOf(NetCommunity.FEATURE), """{"community":true}"""))
        // Matrix mit Liste: was dort steht.
        val mx = """{"community":true,"communityMembers":true,"communityCmds":["community_groups","invite"]}"""
        assertTrue(NetCommunity.can(NetCommunity.INVITE, features, mx))
        assertFalse(NetCommunity.can(NetCommunity.INVITE_LINK, features, mx))
        assertEquals(setOf("community_groups", "invite"), NetCommunity.commands(mx))
        // Angeboten: WhatsApp nur Admins, Matrix auch sonst (die Stufe im Space entscheidet).
        assertTrue(NetCommunity.inviteOffered("whatsapp", selfAdmin = true))
        assertFalse(NetCommunity.inviteOffered("whatsapp", selfAdmin = false))
        assertTrue(NetCommunity.inviteOffered("matrix", selfAdmin = false))
    }

    @Test
    fun inviteLinkArgsAndAnswer() {
        assertEquals("""{"chatId":"!s:b"}""", NetCommunity.inviteLinkArgs("!s:b", reset = false).toString())
        assertEquals("""{"chatId":"!s:b","reset":true}""", NetCommunity.inviteLinkArgs("!s:b", reset = true).toString())
        val json = Json { ignoreUnknownKeys = true }
        val wa = NetCommunity.parseInviteLink(json.parseToJsonElement("""{"link":"https://chat.whatsapp.com/AbC","resettable":true}""").jsonObject)!!
        assertEquals("https://chat.whatsapp.com/AbC", wa.link)
        assertTrue(wa.resettable)
        assertFalse(wa.inviteOnly)
        val mx = NetCommunity.parseInviteLink(json.parseToJsonElement("""{"link":"https://matrix.to/#/#v:x","resettable":false,"joinRule":"invite"}""").jsonObject)!!
        assertFalse(mx.resettable)
        assertTrue(mx.inviteOnly)
        assertNull(NetCommunity.parseInviteLink(json.parseToJsonElement("""{"link":"javascript:alert(1)"}""").jsonObject))
        assertNull(NetCommunity.parseInviteLink(json.parseToJsonElement("""{}""").jsonObject))
        assertNull(NetCommunity.parseInviteLink(null))
    }

    @Test
    fun roleActionsOnlyForAdminsAndNeverOnMyself() {
        val member = CommunityMembers.Member("k1", "Anna", CommunityMembers.Role.MEMBER, mine = false)
        val admin = member.copy(role = CommunityMembers.Role.ADMIN)
        val mod = member.copy(role = CommunityMembers.Role.MODERATOR)
        val P = NetMembers.PROMOTE
        val D = NetMembers.DEMOTE
        // MeshUp: über die Ankündigungsgruppe, immer möglich.
        assertEquals(listOf(P), CommunityMembers.roleActions(member, admin = true, native = true, netCan = false))
        assertEquals(listOf(D), CommunityMembers.roleActions(admin, admin = true, native = true, netCan = false))
        // Netz: nur, wenn die Bridge es kann; Matrix-Moderatoren hoch oder herab.
        assertEquals(emptyList<String>(), CommunityMembers.roleActions(member, admin = true, native = false, netCan = false))
        assertEquals(listOf(P), CommunityMembers.roleActions(member, admin = true, native = false, netCan = true))
        assertEquals(listOf(P, D), CommunityMembers.roleActions(mod, admin = true, native = false, netCan = true))
        assertEquals(listOf(D), CommunityMembers.roleActions(admin, admin = true, native = false, netCan = true))
        // Nicht als Mitglied, nie an mir, Eingeladenen oder anonymen Mitgliedern.
        assertEquals(emptyList<String>(), CommunityMembers.roleActions(member, admin = false, native = true, netCan = true))
        assertEquals(emptyList<String>(), CommunityMembers.roleActions(member.copy(mine = true), admin = true, native = true, netCan = true))
        assertEquals(emptyList<String>(), CommunityMembers.roleActions(member.copy(invited = true), admin = true, native = true, netCan = true))
        assertEquals(emptyList<String>(), CommunityMembers.roleActions(member.copy(anonymous = true), admin = true, native = true, netCan = true))
    }
}
