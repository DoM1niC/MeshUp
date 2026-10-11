package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 31: Kontaktanfrage aus einer Gruppe heraus am Computer („contactRequest“, `request` an den Mitgliedern). */
class DesktopLevel31Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val mentions = File("../desktop/src/renderer/mentionsuggest.js").readText()

    private val groupId = "6f1c3c1e-0000-4000-8000-000000000001"
    private val ben = "b".repeat(64)
    private val group = ConversationEntity(id = groupId, type = ConversationType.GROUP, title = "Familie", createdAt = 0, lastActivity = 0)
    private val member = GroupMemberEntity(groupId, ben, "Ben", admin = false)

    @Test
    fun level31OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 31)
        assertEquals(31, DesktopContactRequest.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 31)
        assertTrue(compat.contains("contactRequest: 31,"))
        assertTrue(compat.contains("const LEVEL_31 = 'contactRequest';"))
        assertTrue(api.contains("DesktopContactRequest.REQUEST -> contactRequest(request)"))
        // Ältere Handys: wie bisher gleich die Info zum Mitglied.
        assertTrue(mentions.contains("canUse('contactRequest')"))
    }

    @Test
    fun membersSayWhetherARequestIsOffered() {
        // „chatInfo“ der Gruppe und „memberInfo“ tragen request – nach derselben Regel wie die App (data.ContactRequests).
        val chatInfo = api.substringAfter("private suspend fun chatInfo(").substringBefore("private suspend fun contactInfo(")
        assertTrue(chatInfo.contains("\"request\" to DesktopContactRequest.offer(conv, mm, c, repo.identities.isMine(mm.memberKey))"))
        val memberInfo = api.substringAfter("private suspend fun memberInfo(").substringBefore("private suspend fun contactRequest(")
        assertTrue(memberInfo.contains("\"request\" to JsonPrimitive(request)"))
        assertTrue(DesktopContactRequest.offer(group, member, null, mine = false))
        assertFalse(DesktopContactRequest.offer(group, member, ContactEntity(ben, "Ben", saved = true, createdAt = 1), mine = false))
    }

    @Test
    fun outcomeOfTheRequest() {
        val stranger = ContactEntity(ben, "Ben", createdAt = 1)
        assertEquals(DesktopContactRequest.Outcome.SEND, DesktopContactRequest.outcome(group, member, stranger, mine = false))
        assertEquals(DesktopContactRequest.Outcome.SEND, DesktopContactRequest.outcome(group, member, null, mine = false))
        // Inzwischen gespeichert (anderes Gerät, zweiter Klick): nichts zu senden, kein Fehler.
        assertEquals(DesktopContactRequest.Outcome.SAVED, DesktopContactRequest.outcome(group, member, stranger.copy(saved = true), mine = false))
        // Sonst nicht erlaubt – auch gespeichert nicht, wenn die Anfrage gar nicht ginge.
        assertEquals(DesktopContactRequest.Outcome.NOT_ALLOWED, DesktopContactRequest.outcome(group, member, stranger.copy(blocked = true), mine = false))
        assertEquals(DesktopContactRequest.Outcome.NOT_ALLOWED, DesktopContactRequest.outcome(group, member.copy(anonymous = true), null, mine = false))
        assertEquals(DesktopContactRequest.Outcome.NOT_ALLOWED, DesktopContactRequest.outcome(group, member, null, mine = true))
        assertEquals(DesktopContactRequest.Outcome.NOT_ALLOWED, DesktopContactRequest.outcome(group, null, null, mine = false))
        val pseudonym = group.copy(selfKey = "c".repeat(64))
        assertEquals(DesktopContactRequest.Outcome.NOT_ALLOWED, DesktopContactRequest.outcome(pseudonym, member, stranger.copy(saved = true), mine = false))
        // Die Herkunft legt das Handy selbst fest (aus „chat“), der Computer schickt keine.
        val handler = api.substringAfter("private suspend fun contactRequest(").substringBefore("\n    }\n")
        assertTrue(handler.contains("viaGroup = ContactRequests.viaGroup(conv)"))
    }
}
