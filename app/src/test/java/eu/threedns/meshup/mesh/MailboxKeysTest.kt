package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.toHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Postfach: Ableitung von Kennung, Schlüssel, Label und Token – Byte für Byte wie der Node sie prüft (gemeinsamer Vektor mit
 * meshup_node/internal/mailbox, „Token: Ableitung wie in der App“).
 */
class MailboxKeysTest {
    private val master = ByteArray(32) { 1 }
    private val nodeKey = ByteArray(32) { 2 }
    private val contact = ByteArray(32) { 3 }

    @Test
    fun matchesTheNodeVector() {
        assertEquals("e1350b5f29265fc6fe63a4731361c2280127702936e62128691025809713ab80", MailboxKeys.boxKey(master, nodeKey).toHex())
        assertEquals("57bb4dd960e0db2efc1767520c77d205", MailboxKeys.boxId(master, nodeKey).toHex())
        val label = MailboxKeys.label(master, nodeKey, contact)
        assertEquals("16d26e9bd3dd745f8fbd31bba8d67ce3", label.toHex())
        assertEquals("3a04e2cd2928c53eac8c84473e62ceef", MailboxKeys.token(MailboxKeys.boxKey(master, nodeKey), label).toHex())
    }

    @Test
    fun hintCarriesIdLabelAndTokenForOneContact() {
        val hint = MailboxKeys.hint(master, "mesh-node1.3xd.eu:47480", nodeKey, contact)
        assertEquals("mesh-node1.3xd.eu:47480", hint.node)
        assertArrayEquals(MailboxKeys.boxId(master, nodeKey), hint.id)
        assertArrayEquals(MailboxKeys.label(master, nodeKey, contact), hint.label)
        assertEquals("3a04e2cd2928c53eac8c84473e62ceef", hint.token.toHex())
        assertEquals(16, hint.id.size)
        assertEquals(16, hint.label.size)
        assertEquals(16, hint.token.size)
    }

    @Test
    fun differsPerContactPerNodeAndPerDevice() {
        val other = ByteArray(32) { 4 }
        val a = MailboxKeys.hint(master, "n:1", nodeKey, contact)
        val b = MailboxKeys.hint(master, "n:1", nodeKey, other)
        // Ein Postfach, je Kontakt eigenes Label und Token – ein Token gilt nicht für ein anderes Label.
        assertArrayEquals(a.id, b.id)
        assertFalse(a.label.contentEquals(b.label))
        assertFalse(a.token.contentEquals(b.token))
        assertFalse(MailboxKeys.token(MailboxKeys.boxKey(master, nodeKey), b.label).contentEquals(a.token))
        // Anderer Node: andere Kennung, anderer Schlüssel – was ein Node sieht, nützt bei keinem anderen.
        val otherNode = ByteArray(32) { 5 }
        assertFalse(MailboxKeys.boxId(master, otherNode).contentEquals(a.id))
        assertFalse(MailboxKeys.label(master, otherNode, contact).contentEquals(a.label))
        // Anderes Gerät (anderes Geheimnis): alles anders.
        val otherDevice = ByteArray(32) { 6 }
        assertFalse(MailboxKeys.boxId(otherDevice, nodeKey).contentEquals(a.id))
        assertFalse(MailboxKeys.boxKey(otherDevice, nodeKey).contentEquals(MailboxKeys.boxKey(master, nodeKey)))
    }
}
