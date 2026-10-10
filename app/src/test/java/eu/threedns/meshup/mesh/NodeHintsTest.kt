package eu.threedns.meshup.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mesh-Nodes anderer: Adressen prüfen und vereinheitlichen, was gilt (Gegenüber vor Karte vor Gruppenstand). */
class NodeHintsTest {
    @Test
    fun addressesAreNormalizedWithPort() {
        assertEquals("mesh-node1.3xd.eu:47480", NodeHints.normalize("mesh-node1.3xd.eu"))
        assertEquals("mesh-node1.3xd.eu:47480", NodeHints.normalize(" Mesh-Node1.3XD.eu:47480 "))
        assertEquals("node.example.org:5000", NodeHints.normalize("node.example.org.:5000"))
        assertEquals("1.2.3.4:5000", NodeHints.normalize("1.2.3.4:5000"))
        assertEquals("10.0.0.8:47480", NodeHints.normalize("10.0.0.8"))
        assertEquals("[2001:db8:0:0:0:0:0:1]:47480", NodeHints.normalize("[2001:db8::1]:47480"))
        assertEquals("[2001:db8:0:0:0:0:0:1]:47480", NodeHints.normalize("2001:db8::1"))
    }

    @Test
    fun localAndBrokenAddressesAreRejected() {
        listOf(
            "localhost", "foo.localhost:47480", "127.0.0.1", "[::1]:47480", "169.254.1.1", "[fe80::1]:47480", "224.0.0.1",
            "0.0.0.0", "bad host!", "host:0", "host:70000", "", "a".repeat(300), "user@host", "host/path", "-start.example",
        ).forEach { assertNull(it, NodeHints.normalize(it)) }
    }

    @Test
    fun cleanDeduplicatesAndCaps() {
        val nodes = listOf("a.example", "A.example:47480", "b.example", "localhost", "c.example", "d.example")
        assertEquals(listOf("a.example:47480", "b.example:47480", "c.example:47480"), NodeHints.clean(nodes))
    }

    @Test
    fun advertisedOnlyWhenEnabled() {
        assertEquals(emptyList<String>(), NodeHints.advertised(false, setOf("mesh-node1.3xd.eu:47480")))
        assertEquals(listOf("a.example:47480", "b.example:1"), NodeHints.advertised(true, setOf("b.example:1", "a.example")))
    }

    @Test
    fun encodeRoundTrip() {
        val nodes = listOf("a.example:47480", "[2001:db8:0:0:0:0:0:1]:47480")
        assertEquals(nodes, NodeHints.decode(NodeHints.encode(nodes)))
        assertEquals(emptyList<String>(), NodeHints.decode(""))
        assertEquals(emptyList<String>(), NodeHints.decode(null))
    }

    @Test
    fun theContactItselfWinsCardsReplaceGroupsOnlyFillGaps() {
        val a = listOf("a.example:47480")
        val b = listOf("b.example:47480")
        // Das Gegenüber selbst: ersetzt alles, auch durch „keine Nodes“; Gleiches nicht doppelt.
        assertEquals(b, NodeHints.merge(a, NodeHints.SOURCE_CARD, b, NodeHints.SOURCE_SELF))
        assertEquals(emptyList<String>(), NodeHints.merge(a, NodeHints.SOURCE_SELF, emptyList(), NodeHints.SOURCE_SELF))
        assertNull(NodeHints.merge(a, NodeHints.SOURCE_SELF, a, NodeHints.SOURCE_SELF))
        assertEquals("gleiche Nodes, aber jetzt vom Gegenüber selbst", a, NodeHints.merge(a, NodeHints.SOURCE_CARD, a, NodeHints.SOURCE_SELF))
        // Karte: ersetzt, aber nie durch nichts.
        assertEquals(b, NodeHints.merge(a, NodeHints.SOURCE_SELF, b, NodeHints.SOURCE_CARD))
        assertNull(NodeHints.merge(a, NodeHints.SOURCE_SELF, emptyList(), NodeHints.SOURCE_CARD))
        // Gruppenstand: nur, solange nichts Besseres da ist.
        assertEquals(a, NodeHints.merge(null, 0, a, NodeHints.SOURCE_GROUP))
        assertEquals(b, NodeHints.merge(a, NodeHints.SOURCE_GROUP, b, NodeHints.SOURCE_GROUP))
        assertNull(NodeHints.merge(a, NodeHints.SOURCE_SELF, b, NodeHints.SOURCE_GROUP))
        assertNull(NodeHints.merge(emptyList(), NodeHints.SOURCE_SELF, b, NodeHints.SOURCE_GROUP))
        assertNull(NodeHints.merge(a, NodeHints.SOURCE_CARD, b, NodeHints.SOURCE_GROUP))
    }
}
