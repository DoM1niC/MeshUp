package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kontaktanfrage aus einer Gruppe heraus (data.ContactRequests): wann das Blatt „Kontaktanfrage senden“ statt der Kontakt-Info
 * kommt, welche Gruppe in der Vorstellung steht und was der Empfänger daraus macht.
 */
class ContactRequestsTest {
    private val groupId = "6f1c3c1e-0000-4000-8000-000000000001"
    private val otherGroup = "6f1c3c1e-0000-4000-8000-000000000002"
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val pseudonym = "c".repeat(64)

    private val group = ConversationEntity(id = groupId, type = ConversationType.GROUP, title = "Familie", createdAt = 0, lastActivity = 0)

    private fun member(key: String = ben, anonymous: Boolean = false, id: String = groupId) = GroupMemberEntity(id, key, "Ben aus der Gruppe", admin = false, anonymous = anonymous)

    private fun contact(saved: Boolean = false, blocked: Boolean = false) = ContactEntity(ben, name = "Ben", saved = saved, blocked = blocked, createdAt = 1)

    @Test
    fun offeredForMembersThatAreNoSavedContact() {
        assertTrue(ContactRequests.offer(group, member(), contact(), mine = false))
        assertTrue("noch gar kein Kontakt hier", ContactRequests.offer(group, member(), null, mine = false))
        // Gespeicherte Kontakte und Blockierte: wie bisher gleich die Kontakt-Info.
        assertFalse(ContactRequests.offer(group, member(), contact(saved = true), mine = false))
        assertFalse(ContactRequests.offer(group, member(), contact(blocked = true), mine = false))
    }

    @Test
    fun neverForMeAnonymousMembersOrWhenIAmAPseudonym() {
        assertFalse("nicht ich", ContactRequests.offer(group, member(anna), null, mine = true))
        assertFalse("nicht anonyme Mitglieder", ContactRequests.offer(group, member(pseudonym, anonymous = true), null, mine = false))
        // Ich selbst trete hier als Pseudonym auf: Die Anfrage käme von meinem Konto und verknüpfte beides.
        assertFalse(ContactRequests.offer(group.copy(selfKey = pseudonym), member(), contact(), mine = false))
        assertNull(ContactRequests.viaGroup(group.copy(selfKey = pseudonym)))
    }

    @Test
    fun neverOutsideMeshUpGroups() {
        // Netz-Gruppe (WhatsApp …) und Kontakte im Netz: keine MeshUp-Nutzer.
        val net = ConversationEntity(id = "x:ac8bed5d:room", type = ConversationType.NETWORK, createdAt = 0, lastActivity = 0)
        assertFalse(ContactRequests.offer(net, member(id = net.id), null, mine = false))
        assertFalse(ContactRequests.offer(group, member("x:ac8bed5d:wa-gerda"), null, mine = false))
        // Einzelchat, Broadcast-Liste, kein Mitglied dieser Gruppe, kein Chat.
        val direct = ConversationEntity(id = ben, type = ConversationType.DIRECT, peerKey = ben, createdAt = 0, lastActivity = 0)
        assertFalse(ContactRequests.offer(direct, member(id = ben), null, mine = false))
        val broadcast = ConversationEntity(id = groupId, type = ConversationType.BROADCAST, createdAt = 0, lastActivity = 0)
        assertFalse(ContactRequests.offer(broadcast, member(), null, mine = false))
        assertFalse(ContactRequests.offer(group, member(id = otherGroup), null, mine = false))
        assertFalse(ContactRequests.offer(group, null, null, mine = false))
        assertFalse(ContactRequests.offer(null, member(), null, mine = false))
    }

    @Test
    fun viaGroupOnlyFromAMeshUpGroupUnderMyAccount() {
        assertEquals(groupId, ContactRequests.viaGroup(group))
        assertNull(ContactRequests.viaGroup(null))
        assertNull(ContactRequests.viaGroup(group.copy(type = ConversationType.DIRECT)))
        assertNull("keine gültige Gruppen-ID", ContactRequests.viaGroup(group.copy(id = "familie")))
    }

    @Test
    fun receiverNamesOnlyAGroupItKnowsWithTheSenderInIt() {
        val members = listOf(member(anna), member())
        assertEquals("Familie", ContactRequests.groupTitle(groupId, group, members, senderKey = ben))
        // Unbekannte Gruppe bzw. andere ID als behauptet.
        assertNull(ContactRequests.groupTitle(groupId, null, members, senderKey = ben))
        assertNull(ContactRequests.groupTitle(otherGroup, group, members, senderKey = ben))
        assertNull(ContactRequests.groupTitle(null, group, members, senderKey = ben))
        // Absender dort nicht (bzw. nur anonym) Mitglied.
        assertNull(ContactRequests.groupTitle(groupId, group, listOf(member(anna)), senderKey = ben))
        assertNull(ContactRequests.groupTitle(groupId, group, listOf(member(ben, anonymous = true)), senderKey = ben))
        assertNull(ContactRequests.groupTitle(groupId, group, listOf(member(id = otherGroup)), senderKey = ben))
        // Ich bin dort nur als Pseudonym: Über die Gruppe kann er mein Konto nicht gefunden haben.
        assertNull(ContactRequests.groupTitle(groupId, group.copy(selfKey = pseudonym), members, senderKey = ben))
        // Netz-Gruppe mit derselben ID gibt es nicht; ohne Namen der bisherige Text.
        assertNull(ContactRequests.groupTitle(groupId, group.copy(type = ConversationType.NETWORK), members, senderKey = ben))
        assertNull(ContactRequests.groupTitle(groupId, group.copy(title = " "), members, senderKey = ben))
        // Der Name kommt aus der eigenen Datenbank – auch wenn ich die Gruppe anders kenne als der Absender.
        assertEquals("Wandergruppe", ContactRequests.groupTitle(groupId, group.copy(title = "Wandergruppe"), members, senderKey = ben))
    }

    @Test
    fun receiverTexts() {
        val en = ResourceTexts.ENGLISH
        val de = ResourceTexts.GERMAN
        assertEquals("Ben added you as a contact from the group “Familie”", ContactRequests.introText("Ben", "Familie", viaDirectory = false, en))
        assertEquals("Ben hat dich über die Gruppe „Familie“ als Kontakt hinzugefügt", ContactRequests.introText("Ben", "Familie", viaDirectory = false, de))
        // Ohne bekannte Gruppe wie bisher.
        assertEquals("Ben added you as a contact", ContactRequests.introText("Ben", null, viaDirectory = false, en))
        assertEquals("Ben hat dich als Kontakt hinzugefügt", ContactRequests.introText("Ben", null, viaDirectory = false, de))
        assertEquals(
            "Ben hat dich über deine Telefonnummer oder E-Mail-Adresse gefunden und als Kontakt hinzugefügt",
            ContactRequests.introText("Ben", null, viaDirectory = true, de),
        )
        // Die geprüfte Gruppe geht vor.
        assertEquals("Ben added you as a contact from the group “Familie”", ContactRequests.introText("Ben", "Familie", viaDirectory = true, en))
    }

    @Test
    fun theOriginSurvivesTheWayOverThePrimaryDevice() {
        // Zweitgerät → Hauptgerät (OwnSync.relay) baut das Profil neu: die Herkunft der Anfrage muss mit.
        val ownSync = File("src/main/java/eu/threedns/meshup/data/OwnSync.kt").readText()
        assertTrue(ownSync.contains("viaDirectory = inner.viaDirectory, viaGroup = inner.viaGroup"))
        val incoming = File("src/main/java/eu/threedns/meshup/data/IncomingHandler.kt").readText()
        assertTrue(incoming.contains("ContactRequests.groupTitle(id, conversations.get(id), groups.members(id), senderKey)"))
    }
}
