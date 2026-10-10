package eu.threedns.meshup.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wann die App als Gast an den Mesh-Node eines Gegenübers geht – und wann nicht. */
class GuestNodesTest {
    private val own = setOf("mesh-node1.3xd.eu:47480")
    private val ben = "b1".repeat(32)
    private val cleo = "c1".repeat(32)
    private val dora = "d1".repeat(32)
    private val now = 100 * 60 * 60_000L
    private val nodes = mapOf(
        ben to listOf("node-b.example:47480"),
        cleo to listOf("mesh-node1.3xd.eu:47480", "node-c.example:47480"),
        dora to listOf("node-d1.example:47480", "node-d2.example:47480"),
    )

    private fun plan(inputs: GuestNodes.Inputs) = GuestNodes.plan(inputs) { nodes[it].orEmpty() }

    @Test
    fun aFreshMessageForSomeoneOnAnotherNodeOpensAGuestNode() {
        assertEquals(mapOf("node-b.example:47480" to setOf(ben)), plan(GuestNodes.Inputs(own, pending = mapOf(ben to now - 1000), now = now)))
    }

    @Test
    fun sharedNodesLinkedPeersAndUnknownNodesNeedNoGuest() {
        val unknown = "e1".repeat(32)
        assertEquals(emptyMap<String, Set<String>>(), plan(GuestNodes.Inputs(own, pending = mapOf(cleo to now, unknown to now), now = now)))
        assertEquals(emptyMap<String, Set<String>>(), plan(GuestNodes.Inputs(own, pending = mapOf(ben to now), linked = setOf(ben), now = now)))
    }

    @Test
    fun callsAndTheOpenChatAlwaysCount() {
        assertEquals(setOf("node-b.example:47480"), plan(GuestNodes.Inputs(own, calls = setOf(ben), now = now)).keys)
        assertEquals(setOf("node-b.example:47480"), plan(GuestNodes.Inputs(own, focus = setOf(ben), now = now)).keys)
    }

    @Test
    fun oldMessagesOnlyInWakeAndRetryWindows() {
        val old = now - GuestNodes.HOLD_MS - 5 * 60_000L
        assertTrue(plan(GuestNodes.Inputs(own, pending = mapOf(ben to old), now = now)).isEmpty())
        assertEquals("frisch geweckt", setOf(ben), plan(GuestNodes.Inputs(own, pending = mapOf(ben to old), woken = mapOf(ben to now - 60_000L), now = now)).values.single())
        val retry = now - GuestNodes.RETRY_EVERY_MS * 3 - 30_000L
        assertEquals("im Wiederholfenster", setOf(ben), plan(GuestNodes.Inputs(own, pending = mapOf(ben to retry), now = now)).values.single())
    }

    @Test
    fun aDownNodeFallsBackToTheNextOfTheContact() {
        val inputs = GuestNodes.Inputs(own, pending = mapOf(dora to now), down = setOf("node-d1.example:47480"), now = now)
        assertEquals(setOf("node-d2.example:47480"), plan(inputs).keys)
    }

    @Test
    fun receiptsRideAlongButOpenNothing() {
        assertTrue(plan(GuestNodes.Inputs(own, pending = mapOf(ben to 0L), now = now)).isEmpty())
        val withCall = plan(GuestNodes.Inputs(own, calls = setOf(dora), pending = mapOf(ben to 0L, dora to 0L), now = now))
        assertEquals(mapOf("node-d1.example:47480" to setOf(dora)), withCall)
    }

    @Test
    fun atMostSoManyGuestNodes() {
        val many = (1..20).associate { "%064x".format(it) to listOf("n$it.example:47480") }
        val inputs = GuestNodes.Inputs(own, pending = many.keys.associateWith { now }, now = now)
        assertEquals(GuestNodes.MAX_NODES, GuestNodes.plan(inputs) { many[it].orEmpty() }.size)
    }
}
