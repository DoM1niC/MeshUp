package eu.threedns.meshup.data

import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Suche in .vcf/.ics, die als Datei kamen: nach den Namen bzw. dem Titel darin, wie bei Karten-Nachrichten. */
class CardFileSearchTest {
    private fun hit(id: String, time: Long, text: String? = null, kind: Int = MessageKind.TEXT) =
        SearchHit(id, "chat", text, kind, time, outgoing = false, title = null, type = ConversationType.DIRECT, peerName = "Ben", peerAlias = null)

    @Test
    fun `findet Namen in jeder Zeile, groß und klein egal`() {
        val summary = "Max Mustermann\nErika Musterfrau"
        assertTrue(CardFileSearch.matches(summary, "mustermann"))
        assertTrue("zweiter Kontakt", CardFileSearch.matches(summary, " Erika "))
        assertFalse(CardFileSearch.matches(summary, "Zoë"))
        assertFalse("leere Suche findet nichts", CardFileSearch.matches(summary, "  "))
    }

    @Test
    fun `Treffer sieht aus wie eine Karten-Nachricht`() {
        val file = hit("f1", 10, text = null, kind = MessageKind.FILE)
        val card = CardFileSearch.asCard(file, MessageKind.CONTACT, "Max Mustermann\nErika Musterfrau")
        assertEquals(MessageKind.CONTACT, card.kind)
        assertEquals("👤 Max Mustermann, Erika Musterfrau", Cards.searchText(card.kind, card.text))
        assertEquals("f1", card.id)
    }

    @Test
    fun `Treffer der Datenbank und aus Dateien nach der Zeit, ohne doppelte`() {
        val db = listOf(hit("a", 30, "Max kommt"), hit("b", 10, "Gruß an Max"))
        val files = listOf(hit("f", 20, "Max", MessageKind.CONTACT), hit("a", 30, "Max", MessageKind.CONTACT))
        val merged = CardFileSearch.merge(db, files, limit = 100)
        assertEquals(listOf("a", "f", "b"), merged.map { it.id })
        assertEquals("die der Datenbank bleiben", "Max kommt", merged.first().text)
        assertEquals(listOf("a", "f"), CardFileSearch.merge(db, files, limit = 2).map { it.id })
        assertEquals("ohne Dateien unverändert", db, CardFileSearch.merge(db, emptyList(), limit = 1))
    }
}
