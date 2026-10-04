package eu.threedns.meshup.share

import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.networks.Networks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Netz-Teil der Auswahl – dieselbe Zusammenstellung für die App und den Computer („forwardTargets“). */
class PickerSourcesTest {
    private val fx = ChatFixtures
    private val bridge = fx.BRIDGE

    private fun contact(n: String, name: String, phone: String? = null, favorite: Boolean = false) = Networks.NetContact(
        fx.ghost(n), bridge, "whatsapp", "@whatsapp_lid-$n:bridge.meshup.invalid", name, listOfNotNull(phone?.let { "tel:$it" }), "$n@lid", favorite,
    )

    @Test
    fun withoutPairedBridgeNothing() {
        val picks = PickerSources.netPicks(emptySet(), listOf(contact("1", "Anna")), emptyList(), { emptyList() }, emptyMap(), "Netz") { it }
        assertSame(NetPicks.NONE, picks)
    }

    @Test
    fun contactListWithNumbersPicturesAndFavorites() {
        val ext = listOf(
            ExtContactEntity(fx.ghost("1"), bridge, "whatsapp", "@whatsapp_lid-1:bridge.meshup.invalid", name = "Anna", identifiers = "x", updatedAt = 0, avatarPath = "/a.jpg"),
            ExtContactEntity(fx.ghost("9"), bridge, "whatsapp", "@whatsapp_lid-9:bridge.meshup.invalid", name = "Zora", identifiers = "y", updatedAt = 0),
        )
        val identifiers = mapOf("x" to listOf("tel:+491701111111", "lid:1"), "y" to emptyList())
        val book = listOf(contact("1", "Anna", "+491701111111", favorite = true), contact("3", "Carl"))
        val picks = PickerSources.netPicks(setOf(bridge), book, ext, { identifiers[it.identifiers].orEmpty() }, mapOf("whatsapp" to "WhatsApp"), "Netz") { "($it)" }
        assertEquals(setOf(bridge), picks.bridges)
        val anna = picks.people.first()
        assertEquals(listOf("+491701111111"), anna.phones)
        assertEquals("+491701111111", anna.identifier)
        assertEquals("/a.jpg", anna.avatar)
        assertTrue(anna.favorite)
        assertEquals("3@lid", picks.people[1].identifier)
        assertEquals(setOf(fx.ghost("1")), picks.favorites)
        // Einzelchats: Nummer und Bild aus ext_contacts; ohne Nummer die Ghost-ID als Kennung.
        assertEquals("/a.jpg", picks.peers.getValue(fx.ghost("1")).avatar)
        assertEquals("@whatsapp_lid-9:bridge.meshup.invalid", picks.peers.getValue(fx.ghost("9")).identifier)
        assertEquals("WhatsApp", picks.label("whatsapp"))
        assertEquals("(1)", picks.formatPhone("1"))
    }

    @Test
    fun phonesWithoutPrefix() {
        assertEquals(listOf("+49170", "0151"), PickerSources.phonesOf(listOf("tel:+49170", "lid:1", "tel:", "tel:0151")))
    }
}
