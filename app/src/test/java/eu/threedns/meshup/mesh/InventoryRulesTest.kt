package eu.threedns.meshup.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inventar über Verbindungen, die nicht in der Nähe sind: nur noch, was das Gegenüber öffnen könnte (Nebenbefund 1.5). */
class InventoryRulesTest {
    private val pseudonymTag = "p".repeat(32)
    private val hidden = setOf(pseudonymTag)

    @Test
    fun nearbyGetsEverythingAsBefore() {
        assertTrue(InventoryRules.offer(own = true, tag = "a", nearby = true, ownDevice = false, hiddenTags = emptySet()))
        // Fremde Umschläge zum Weiterreichen nur in der Nähe.
        assertTrue(InventoryRules.offer(own = false, tag = "a", nearby = true, ownDevice = false, hiddenTags = emptySet()))
        assertFalse(InventoryRules.offer(own = false, tag = pseudonymTag, nearby = false, ownDevice = true, hiddenTags = hidden))
    }

    @Test
    fun remoteOnlyPseudonymsOrOwnDevices() {
        // Eigener Umschlag an ein anderes Gerät (echter Schlüssel): über den Mesh-Node nützt sein Kopf niemandem.
        assertFalse(InventoryRules.offer(own = true, tag = "b", nearby = false, ownDevice = false, hiddenTags = hidden))
        // An ein Pseudonym: Das Gegenüber könnte es sein – weiter anbieten (Tarnung, siehe CoverRules).
        assertTrue(InventoryRules.offer(own = true, tag = pseudonymTag, nearby = false, ownDevice = false, hiddenTags = hidden))
        // Ein eigenes Gerät bekommt alles Eigene (Zustellschlüssel der Pseudonyme sieht man dem Tag nicht an).
        assertTrue(InventoryRules.offer(own = true, tag = "b", nearby = false, ownDevice = true, hiddenTags = emptySet()))
    }

    @Test
    fun groupMessageOverTunnelsNoLongerQuadratic() {
        // Ankündigung an 306 Geräte, je ein Tunnel: bisher bekam jeder Tunnel die 305 anderen Köpfe im Inventar.
        val tags = List(306) { "%032x".format(it) }
        fun offered(rule: (String, String) -> Boolean) = tags.sumOf { peer -> tags.count { it != peer && rule(it, peer) } }
        val before = offered { _, _ -> true }
        val after = offered { tag, _ -> InventoryRules.offer(own = true, tag = tag, nearby = false, ownDevice = false, hiddenTags = emptySet()) }
        assertEquals(306 * 305, before)
        assertEquals(0, after)
        // 32 Byte je Kopf, summiert über alle Tunnel.
        assertEquals(2_986_560, (before - after) * 32)
    }
}
