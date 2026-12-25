package eu.threedns.meshup.mesh.transport

import org.junit.Assert.assertEquals
import org.junit.Test

/** Verknüpfte Computer am Mesh-Node (MeshUp im Browser): Beobachten, Aufteilen, Reihenfolge der Nodes. */
class RelayLinksTest {
    private val me = "00".repeat(32)
    private val browser = "b1".repeat(32)
    private val contact = "c1".repeat(32)

    @Test
    fun linkedComputersAreWatchedFirstAndNeverCutOff() {
        val contacts = (1..10).map { "%064x".format(it) }.toSet()
        assertEquals(listOf(browser) + contacts.take(2), RelayLinks.watchList(contacts, setOf(browser), me, 3))
        assertEquals("eigener Schlüssel nie", listOf(contact), RelayLinks.watchList(setOf(me, contact), emptySet(), me, 10))
        assertEquals("nicht doppelt", listOf(browser), RelayLinks.watchList(setOf(browser), setOf(browser), me, 10))
    }

    @Test
    fun reportedKeysAreSplitIntoComputersAndMeshDevices() {
        val (computers, peers) = RelayLinks.split(listOf(contact, browser), setOf(browser))
        assertEquals(setOf(browser), computers)
        assertEquals(setOf(contact), peers)
    }

    @Test
    fun tunnelGoesFirstViaTheNodeWhereTheComputerIs() {
        val online = mapOf("node-b:47480" to setOf(browser))
        assertEquals(listOf("node-b:47480", "node-a:47480"), RelayLinks.nodeOrder(online, listOf("node-a:47480", "node-b:47480"), browser))
        assertEquals("unbekannt: der Reihe nach (Koppeln)", listOf("node-a:47480", "node-b:47480"), RelayLinks.nodeOrder(online, listOf("node-a:47480", "node-b:47480"), contact))
    }

    @Test
    fun everyMailboxReplyOfTheNodeReachesTheWaitingRequest() {
        // Alle Antworten aus meshup_node/internal/mailbox – fehlte „mbox-fanned“, lief jede Sammel-Ablage 90 s in die Zeitüberschreitung.
        val replies = setOf("mbox-opened", "mbox-closed", "mbox-item", "mbox-fetched", "mbox-acked", "mbox-stored", "mbox-fanned")
        assertEquals(replies, RelayTransport.MAILBOX_REPLIES)
    }
}
