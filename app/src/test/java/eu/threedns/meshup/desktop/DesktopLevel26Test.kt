package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 26: Info zu einem Gruppenmitglied am Computer („memberInfo“) – wie „Info anzeigen“ in der App. */
class DesktopLevel26Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private val ben = "b".repeat(64)
    private val me = "a".repeat(64)
    private val anon = "c".repeat(64)
    private val gerda = "x:ac8bed5d:wa-gerda"

    private fun member(key: String, anonymous: Boolean = false) =
        GroupMemberEntity(groupId = "g1", memberKey = key, name = key.take(4), admin = false, anonymous = anonymous)

    @Test
    fun level26OnBothSides() {
        assertEquals(26, DesktopProtocol.API_LEVEL)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopMemberInfo.API)
        assertEquals("26", Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1])
        assertTrue(compat.contains("memberInfo: 26,"))
        assertTrue(compat.contains("const LEVEL_26 = 'memberInfo';"))
        assertTrue(api.contains("DesktopMemberInfo.INFO -> memberInfo(session, request)"))
    }

    @Test
    fun onlyOtherNamedMembers() {
        val people = MentionPeople.of(
            listOf(member(ben), member(me), member(anon, anonymous = true), member(gerda)),
            emptyMap(),
            emptyMap(),
            isMine = { it == me },
        )
        assertTrue(DesktopMemberInfo.allowed(people[ben]))
        assertTrue("Kontakt im Netz (WhatsApp-Gruppe)", DesktopMemberInfo.allowed(people[gerda]))
        assertFalse("nicht ich", DesktopMemberInfo.allowed(people[me]))
        assertFalse("nicht anonyme Mitglieder", DesktopMemberInfo.allowed(people[anon]))
        assertFalse("kein Mitglied", DesktopMemberInfo.allowed(people["d".repeat(64)]))
        assertFalse(DesktopMemberInfo.allowed(MentionPerson(ben, "Ben", openable = false)))
    }

    @Test
    fun noChatIsCreated() {
        // Die Info nennt nur einen vorhandenen Einzelchat; anlegen tun ihn erst „startChat“ bzw. „mentionChat“.
        val body = api.substringAfter("private suspend fun memberInfo(").substringBefore("private suspend fun netMemberInfo(")
        assertFalse(body.contains("startChat"))
        assertFalse(body.contains("directChatWith"))
        val net = api.substringAfter("private suspend fun netMemberInfo(").substringBefore("\n    }\n")
        assertFalse(net.contains("directChatWith"))
        assertTrue(net.contains("\"chat\" to dm?.id"))
    }

    @Test
    fun netSendersOutsideTheShortenedMemberList() {
        // Große Netz-Gruppen kommen mit gekürzter Liste: Absender aus dem Verlauf öffnen ihre Info trotzdem.
        val bridge = "f".repeat(64)
        val group = ConversationEntity(id = "x:ac8bed5d:room", type = ConversationType.NETWORK, createdAt = 0, lastActivity = 0, bridgeKey = bridge)
        val elli = "x:ac8bed5d:matrix:elliptic"
        assertTrue(DesktopMemberInfo.allowedNetSender(group, elli, bridge, mine = false))
        assertFalse("nicht ich", DesktopMemberInfo.allowedNetSender(group, elli, bridge, mine = true))
        assertFalse("unbekannter Kontakt", DesktopMemberInfo.allowedNetSender(group, elli, null, mine = false))
        assertFalse("Kontakt einer anderen Bridge", DesktopMemberInfo.allowedNetSender(group, elli, "e".repeat(64), mine = false))
        assertFalse("kein Kontakt im Netz", DesktopMemberInfo.allowedNetSender(group, ben, bridge, mine = false))
        assertFalse("Netz-Einzelchat", DesktopMemberInfo.allowedNetSender(group.copy(peerKey = elli), elli, bridge, mine = false))
        assertFalse("MeshUp-Gruppe", DesktopMemberInfo.allowedNetSender(group.copy(type = ConversationType.GROUP), elli, bridge, mine = false))
    }
}
