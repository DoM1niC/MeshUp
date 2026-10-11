package eu.threedns.meshup.ui.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Kontaktlisten nach Anfangsbuchstaben: Sortierung, Umlaute, „#“ am Ende, kurze Listen ohne Titel. */
class ContactLettersTest {
    private val de = Locale.GERMAN

    @Test
    fun letterIgnoresCaseAndAccents() {
        assertEquals("A", ContactLetters.letter("anna"))
        assertEquals("A", ContactLetters.letter("Ärger"))
        assertEquals("E", ContactLetters.letter("  émile"))
        assertEquals("Ж", ContactLetters.letter("жанна"))
        assertEquals(ContactLetters.OTHER, ContactLetters.letter("4711"))
        assertEquals(ContactLetters.OTHER, ContactLetters.letter("😀 Party"))
        assertEquals(ContactLetters.OTHER, ContactLetters.letter("   "))
    }

    @Test
    fun sortsLikePeopleExpect() {
        val names = listOf("zoe", "Ärzte", "Bert", "anna", "Ölaf", "otto")
        assertEquals(listOf("anna", "Ärzte", "Bert", "Ölaf", "otto", "zoe"), ContactLetters.sorted(names, de) { it })
    }

    @Test
    fun shortListsStayOneSectionWithoutTitle() {
        val sections = ContactLetters.sections(listOf("b", "a"), locale = de) { it }
        assertEquals(listOf<Pair<String?, List<String>>>(null to listOf("a", "b")), sections)
        assertTrue(ContactLetters.sections(emptyList<String>(), locale = de) { it }.isEmpty())
    }

    @Test
    fun longListsGetLettersWithOthersLast() {
        val names = listOf("+49 170", "Bert", "anna", "Ärzte", "😀", "Carl")
        val sections = ContactLetters.sections(names, from = 3, locale = de) { it }
        assertEquals(listOf("A", "B", "C", ContactLetters.OTHER), sections.map { it.first })
        assertEquals(listOf("anna", "Ärzte"), sections[0].second)
        assertEquals(setOf("+49 170", "😀"), sections.last().second.toSet())
    }

    @Test
    fun labelAtFindsTheSectionOfAnEntry() {
        // 2 Einträge davor (Aktionen), dann „A“ mit 2, „B“ mit 1: Titel A = 2, Anna = 3, Arne = 4, Titel B = 5, Bert = 6.
        val sections = listOf<Pair<String?, List<String>>>("A" to listOf("Anna", "Arne"), "B" to listOf("Bert"))
        val total = 7
        assertEquals(null, ContactLetters.labelAt(sections, total, 1))
        assertEquals("A", ContactLetters.labelAt(sections, total, 2))
        assertEquals("A", ContactLetters.labelAt(sections, total, 4))
        assertEquals("B", ContactLetters.labelAt(sections, total, 5))
        assertEquals("B", ContactLetters.labelAt(sections, total, 6))
        assertEquals(null, ContactLetters.labelAt(listOf<Pair<String?, List<String>>>(null to listOf("x")), 2, 1))
    }
}
