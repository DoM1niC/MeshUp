package eu.threedns.meshup.mesh.transport

import java.net.ProtocolException
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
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

    @Test
    fun onlyKnownKeysCountAsOnlineAndNeverMoreThanWatched() {
        val flood = (1..10_000).map { "%064x".format(it) }
        assertEquals(50, RelayLinks.reported(flood, { true }, 50).size)
        assertEquals("kein Schlüssel, doppelt", listOf(contact), RelayLinks.reported(listOf("x".repeat(100_000), "", contact, contact), { true }, 50))
        // Als Gast nur die Schlüssel, derentwegen die App dort ist.
        assertEquals(listOf(contact), RelayLinks.reported(flood + contact, { it == contact }, 50))
    }

    @Test
    fun deeplyNestedMessageIsAnErrorNotACrash() {
        assertEquals("ping", RelayLinks.parse("""{"t":"ping"}""")["t"]?.jsonPrimitive?.content)
        try {
            RelayLinks.parse("""{"t":""" + "[".repeat(1_000_000))
            fail("tief verschachtelt")
        } catch (_: ProtocolException) {
        } catch (_: IllegalArgumentException) {
            // Der Parser selbst lehnt ab – auch gut, das fängt die Verbindung.
        }
    }
}
