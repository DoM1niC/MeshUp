package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.StoryViewEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Status-Likes: Aufrufe und Likes zusammenführen, „letzte Änderung gewinnt“. */
class StoryLikesTest {
    private val story = "3f1c2a9e-0000-4000-8000-000000000001"
    private val ben = "b".repeat(64)
    private val now = 1_000_000L

    /** Wendet die StoryViews in der Reihenfolge ihrer Ankunft an. */
    private fun apply(vararg views: Pair<Long, Boolean?>, start: StoryViewEntity? = null): StoryViewEntity? =
        views.fold(start) { old, (at, liked) -> Stories.mergeView(old, story, ben, at, liked, now) }

    @Test
    fun `erster Aufruf ohne Like`() {
        val v = apply(500L to null)!!
        assertEquals(StoryViewEntity(story, ben, 500L, liked = false, likedAt = 0), v)
    }

    @Test
    fun `liken, zurücknehmen und wieder liken`() {
        assertTrue(apply(500L to null, 600L to true)!!.liked)
        assertFalse(apply(500L to null, 600L to true, 700L to false)!!.liked)
        val again = apply(500L to null, 600L to true, 700L to false, 800L to true)!!
        assertTrue(again.liked)
        assertEquals(800L, again.likedAt)
        // Der Aufruf bleibt beim ersten Mal.
        assertEquals(500L, again.viewedAt)
    }

    @Test
    fun `Reihenfolge der Ankunft ist egal – die letzte Änderung gewinnt`() {
        val changes = listOf(600L to true, 700L to false, 800L to true, 500L to null)
        val inOrder = apply(*changes.sortedBy { it.first }.toTypedArray())
        // Alle Reihenfolgen ergeben denselben Stand.
        permutations(changes).forEach { order -> assertEquals(order.toString(), inOrder, apply(*order.toTypedArray())) }
        assertTrue(inOrder!!.liked)
        assertEquals(500L, inOrder.viewedAt)
    }

    @Test
    fun `ein überholtes Like nimmt das Zurücknehmen nicht zurück`() {
        // Zurückgenommen (700) kommt vor dem Like (600) an.
        val v = apply(700L to false, 600L to true)!!
        assertFalse(v.liked)
        assertEquals(700L, v.likedAt)
    }

    @Test
    fun `ein Like zählt auch als Aufruf`() {
        val v = apply(600L to true)!!
        assertTrue(v.liked)
        assertEquals(600L, v.viewedAt)
        // Kommt das „angesehen“ später an, gilt dessen frühere Zeit.
        assertEquals(500L, apply(500L to null, start = v)!!.viewedAt)
    }

    @Test
    fun `ältere Versionen schicken nur Aufrufe – das ändert kein Like`() {
        val liked = apply(600L to true)!!
        val afterOld = apply(900L to null, start = liked)!!
        assertTrue(afterOld.liked)
        assertEquals(600L, afterOld.likedAt)
    }

    @Test
    fun `doppelt zugestellt ändert nichts`() {
        val v = apply(500L to null, 600L to true, 700L to false)
        assertEquals(v, apply(700L to false, start = v))
        assertEquals(v, apply(600L to true, start = v))
    }

    @Test
    fun `vorgehende Uhr des Zuschauers – Anzeige begrenzt, Reihenfolge bleibt`() {
        // Uhr des Zuschauers zehn Minuten vor: Die Aufrufzeit wird nicht zur Zukunft …
        val ahead = now + 600_000L
        val liked = apply(ahead to true)!!
        assertEquals(now, liked.viewedAt)
        // … die Like-Zeiten bleiben roh, so überholt ein späteres Zurücknehmen nicht das Like davor.
        val unliked = apply(ahead + 1_000L to false, start = liked)!!
        assertFalse(unliked.liked)
        assertFalse(apply(ahead + 500L to true, start = unliked)!!.liked)
    }

    @Test
    fun `eigene Like-Zeiten steigen immer`() {
        assertEquals(5_000L, Stories.nextLikeAt(last = 0, now = 5_000L))
        assertEquals(5_001L, Stories.nextLikeAt(last = 5_000L, now = 5_000L))
        // Uhr zurückgestellt: trotzdem nach der letzten Änderung.
        assertEquals(9_001L, Stories.nextLikeAt(last = 9_000L, now = 4_000L))
    }

    private fun <T> permutations(list: List<T>): List<List<T>> =
        if (list.size <= 1) listOf(list) else list.flatMap { x -> permutations(list - x).map { listOf(x) + it } }
}
