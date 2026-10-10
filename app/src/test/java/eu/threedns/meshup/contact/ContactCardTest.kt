package eu.threedns.meshup.contact

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ResourceTexts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactCardTest {
    private val key = KeyPair.generate().publicKey.toHex()

    @Test
    fun roundTripWithUmlautsAndSpaces() {
        val card = ContactCard(key, "Jürgen Müller & Co")
        val parsed = ContactCard.parse(card.toUri())
        assertEquals(card, parsed)
    }

    @Test
    fun findsLinkInsideInvitationText() {
        val card = ContactCard(key, "Anna")
        for (texts in listOf(ResourceTexts.GERMAN, ResourceTexts.ENGLISH)) {
            assertEquals(card, ContactCard.find("Bla bla\n" + card.toInvitation(texts) + "\nGruß"))
        }
        assertEquals(
            "Hallo! Schreib mir auf MeshUp – direkt von Gerät zu Gerät, ganz ohne Server.\n" +
                "Öffne den Link oder füge ihn in MeshUp unter „Kontakt hinzufügen“ ein:\n" + card.toUri(),
            card.toInvitation(ResourceTexts.GERMAN),
        )
    }

    @Test
    fun carriesMeshNodesSoContactsOnOtherNodesCanReachUs() {
        val card = ContactCard(key, "Anna", listOf("mesh-node1.3xd.eu:47480", "[2001:db8::1]:47480"))
        val uri = card.toUri()
        assertEquals(listOf("mesh-node1.3xd.eu:47480", "[2001:db8:0:0:0:0:0:1]:47480"), ContactCard.parse(uri)?.nodes)
        assertEquals("im Einladungstext gefunden", card.nodes.size, ContactCard.find("Hallo $uri !")?.nodes?.size)
        // Ohne Nodes bleibt der Link wie bisher; ungültige Nodes fallen weg, die Karte bleibt gültig.
        assertEquals(ContactCard(key, "Anna").toUri(), ContactCard(key, "Anna", listOf("localhost")).toUri())
        val broken = ContactCard(key, "Anna").toUri() + "&r=127.0.0.1%2Cnode.example"
        assertEquals(listOf("node.example:47480"), ContactCard.parse(broken)?.nodes)
    }

    @Test
    fun rejectsGarbage() {
        assertNull(ContactCard.parse("meshup://add?k=abc&n=x"))
        assertNull(ContactCard.parse("https://example.com"))
        assertNull(ContactCard.find("kein Link hier"))
    }

    @Test
    fun type4TagIsReadableViaApdus() {
        val ndef = ByteArray(700) { it.toByte() } // größer als ein READ-BINARY-Block
        val tag = NdefTag(ndef)
        val read = NdefTag.readVia { tag.process(it) }
        assertArrayEquals(ndef, read)
    }

    @Test
    fun tagAnswersCapabilityContainer() {
        val tag = NdefTag(ByteArray(10))
        assertArrayEquals(NdefTag.SW_OK, tag.process(NdefTag.selectAid()))
        assertArrayEquals(NdefTag.SW_OK, tag.process(NdefTag.selectFile(NdefTag.CC_FILE_ID)))
        val cc = tag.process(NdefTag.readBinary(0, 15))
        assertEquals(17, cc.size)
        assertEquals(0x20, cc[2].toInt())
    }
}

class SafetyNumberTest {
    @Test
    fun symmetricAndStable() {
        val a = KeyPair.generate().publicKey.toHex()
        val b = KeyPair.generate().publicKey.toHex()
        val ab = eu.threedns.meshup.crypto.SafetyNumber.of(a, b)
        assertEquals(ab, eu.threedns.meshup.crypto.SafetyNumber.of(b, a))
        assertEquals(12, ab.size)
        ab.forEach { assertEquals(5, it.length) }
    }
}

class GroupInviteTest {
    @Test
    fun roundTrip() {
        val invite = GroupInvite(
            groupId = java.util.UUID.randomUUID().toString(),
            secret = eu.threedns.meshup.crypto.Crypto.randomBytes(16).toHex(),
            adminKey = KeyPair.generate().publicKey.toHex(),
            name = "Wandergruppe Süd & Co",
        )
        assertEquals(invite, GroupInvite.parse(invite.toUri()))
        for (texts in listOf(ResourceTexts.GERMAN, ResourceTexts.ENGLISH)) {
            assertEquals(invite, GroupInvite.find("Hi!\n" + invite.toInvitation(texts)))
            assertNull(ContactCard.find(invite.toInvitation(texts)))
        }
        assertEquals(
            "Tritt meiner MeshUp-Gruppe „Wandergruppe Süd & Co“ bei — auch anonym möglich:\n" + invite.toUri(),
            invite.toInvitation(ResourceTexts.GERMAN),
        )
    }
}
