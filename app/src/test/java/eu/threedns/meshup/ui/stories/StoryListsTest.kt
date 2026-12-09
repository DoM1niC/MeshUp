package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Statusliste: Reihenfolge, Abschnitte, stummgeschaltete Kontakte, Punkt am Tab, automatisches Weiterlaufen. */
class StoryListsTest {
    private val me = "0".repeat(64)
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val carl = "c".repeat(64)
    private val dora = "d".repeat(64)
    private val stranger = "e".repeat(64)
    private val visible = setOf(anna, ben, carl, dora)

    private var n = 0
    private fun story(author: String, at: Long, viewed: Boolean = false) =
        StoryEntity(id = "s${n++}", authorKey = author, kind = StoryKind.TEXT, text = "x", createdAt = at, sentAt = at, expiresAt = at + 1_000_000, viewed = viewed)

    private val stories = listOf(
        story(me, 900),
        story(anna, 100, viewed = true),
        story(anna, 500),
        story(ben, 400, viewed = true),
        story(carl, 700),
        story(dora, 300, viewed = true),
        story(stranger, 800),
    )

    @Test
    fun `nur sichtbare Kontakte, ohne eigene, neueste zuerst`() {
        val authors = StoryLists.authors(stories, me, visible, muted = emptySet())
        assertEquals(listOf(carl, anna, ben, dora), authors.map { it.key })
        val a = authors.first { it.key == anna }
        assertTrue(a.unseen)
        assertEquals(500L, a.latest)
        assertEquals(listOf(100L, 500L), a.stories.map { it.createdAt })
    }

    @Test
    fun `ohne Stummgeschaltete wie bisher`() {
        val s = StoryLists.sections(StoryLists.authors(stories, me, visible, muted = emptySet()))
        assertEquals(listOf(carl, anna), s.recent.map { it.key })
        assertEquals(listOf(ben, dora), s.viewed.map { it.key })
        assertTrue(s.muted.isEmpty())
        assertTrue(s.hasNew)
    }

    @Test
    fun `stummgeschaltete kommen in den eigenen Abschnitt – gesehen oder nicht`() {
        val s = StoryLists.sections(StoryLists.authors(stories, me, visible, muted = setOf(carl, ben)))
        assertEquals(listOf(anna), s.recent.map { it.key })
        assertEquals(listOf(dora), s.viewed.map { it.key })
        assertEquals(listOf(carl, ben), s.muted.map { it.key })
        assertTrue(s.muted.all { it.muted })
        // Ansehen bleibt möglich: alle Status sind noch da.
        assertEquals(1, s.muted.first { it.key == carl }.stories.size)
    }

    @Test
    fun `stummgeschaltete zählen nicht zum Punkt am Tab`() {
        // Neue Status haben nur Anna und Carl – beide stummgeschaltet.
        val s = StoryLists.sections(StoryLists.authors(stories, me, visible, muted = setOf(anna, carl)))
        assertFalse(s.hasNew)
        assertFalse(StorySections().hasNew)
    }

    @Test
    fun `stummgeschaltete laufen nicht automatisch nach den anderen`() {
        val all = stories + story(dora, 600)
        val unmuted = StoryLists.sections(StoryLists.authors(all, me, visible, muted = emptySet()))
        assertEquals(listOf(carl, dora, anna), unmuted.recent.map { it.key })
        assertEquals(listOf(dora, anna), StoryLists.queueAfter(unmuted, carl))

        val muted = StoryLists.sections(StoryLists.authors(all, me, visible, muted = setOf(dora)))
        assertEquals(listOf(anna), StoryLists.queueAfter(muted, carl))
        // Von einem Stummgeschalteten aus läuft nichts weiter.
        assertEquals(emptyList<String>(), StoryLists.queueAfter(muted, dora))
    }

    @Test
    fun `Stummschalten gilt nur für sichtbare Kontakte`() {
        // Ein stummgeschalteter, aber gelöschter Kontakt taucht nirgends auf.
        val s = StoryLists.sections(StoryLists.authors(stories, me, visible - ben, muted = setOf(ben)))
        assertTrue(s.muted.isEmpty())
        assertFalse((s.recent + s.viewed).any { it.key == ben })
    }

    @Test
    fun `Ring in der Chatliste – nicht für Stummgeschaltete, auch keinen grauen`() {
        val now = 1_000L
        val all = stories + story(ben, now - 2_000_000) // abgelaufen
        val rings = StoryLists.rings(all, visible, muted = emptySet(), now = now)
        // Nur sichtbare Kontakte mit laufenden Status, je Status gesehen? in zeitlicher Reihenfolge.
        assertEquals(setOf(anna, ben, carl, dora), rings.keys)
        assertEquals(listOf(true, false), rings[anna])
        assertEquals(listOf(true), rings[ben])
        // Stummgeschaltet: gar kein Ring – gesehen (Ben) oder nicht (Carl).
        val muted = StoryLists.rings(all, visible, muted = setOf(ben, carl), now = now)
        assertEquals(setOf(anna, dora), muted.keys)
    }

    @Test
    fun neighboursInTheList() {
        val keys = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "b"), StoryLists.queueBefore(keys, "c"))
        assertEquals(listOf("d"), StoryLists.queueAfter(keys, "c"))
        assertEquals(emptyList<String>(), StoryLists.queueBefore(keys, "a"))
        assertEquals(emptyList<String>(), StoryLists.queueAfter(keys, "d"))
        assertEquals("nicht in der Liste", emptyList<String>(), StoryLists.queueBefore(keys, "x"))
        assertEquals(emptyList<String>(), StoryLists.queueAfter(keys, "x"))
    }

    @Test
    fun backToThePreviousAuthorAndForwardAgain() {
        // Geöffnet bei „c“ (davor „a“, „b“, danach „d“).
        val start = StoryAuthors("c", past = listOf("a", "b"), next = listOf("d"))
        val back = start.backward { true }!!
        assertEquals(StoryAuthors("b", listOf("a"), listOf("c", "d")), back)
        // Und wieder vor: „c“ kommt zurück, die Reihenfolge bleibt.
        assertEquals(start, back.forward())
        // Weiter von „c“: „b“ wandert nach hinten in die Vergangenheit.
        assertEquals(StoryAuthors("d", listOf("a", "b", "c"), emptyList()), start.forward())
        assertEquals(null, StoryAuthors("d", listOf("a"), emptyList()).forward())
    }

    @Test
    fun backSkipsAuthorsWithoutStories() {
        val start = StoryAuthors("c", past = listOf("a", "b"), next = emptyList())
        // „b“ hat inzwischen keine Status mehr: zurück zu „a“, „b“ fällt weg.
        assertEquals(StoryAuthors("a", emptyList(), listOf("c")), start.backward { it != "b" })
        // Niemand davor: null (der erste Status beginnt von vorn).
        assertEquals(null, start.backward { false })
        assertEquals(null, StoryAuthors("a", emptyList(), listOf("b")).backward { true })
    }
}
