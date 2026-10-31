package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lesestand je Mitglied wie bei Element ([NetReadMarks]): nur Matrix-Gruppen, nur nach vorn, „+N“ ab dem fünften Leser. */
class NetReadMarksTest {
    private fun chat(network: String?, peerKey: String? = null, netKind: String? = null, type: Int = ConversationType.NETWORK) =
        ConversationEntity(id = "x:ac8bed5d:chat", type = type, peerKey = peerKey, createdAt = 0, lastActivity = 0, network = network, netKind = netKind)

    @Test
    fun onlyMatrixGroups() {
        assertTrue(NetReadMarks.shown(chat("matrix")))
        // Einzelchat, Status, andere Netze (Bestätigung nur an den Absender), MeshUp-Gruppen: nicht.
        assertFalse(NetReadMarks.shown(chat("matrix", peerKey = "x:ac8bed5d:matrix:@bob:3dns.eu")))
        assertFalse(NetReadMarks.shown(chat("matrix", netKind = NetStories.KIND_STATUS)))
        assertFalse(NetReadMarks.shown(chat("whatsapp")))
        assertFalse(NetReadMarks.shown(chat("signal")))
        assertFalse(NetReadMarks.shown(chat(null)))
        assertFalse(NetReadMarks.shown(chat("matrix", type = ConversationType.GROUP)))
        assertFalse(NetReadMarks.shown(null))
    }

    @Test
    fun onlyForward() {
        assertTrue(NetReadMarks.advances(null, 100))
        assertTrue(NetReadMarks.advances(100, 101))
        // Dieselbe Nachricht noch einmal behält die erste Lesezeit; eine ältere setzt nicht zurück.
        assertFalse(NetReadMarks.advances(100, 100))
        assertFalse(NetReadMarks.advances(100, 99))
    }

    @Test
    fun overflowAfterFourFaces() {
        assertEquals(4, NetReadMarks.MAX_FACES)
        assertEquals(0, NetReadMarks.overflow(0))
        assertEquals(0, NetReadMarks.overflow(4))
        assertEquals(1, NetReadMarks.overflow(5))
        assertEquals(17, NetReadMarks.overflow(21))
    }
}
