package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Status in einen Chat teilen: Die Nachricht trägt nur die ID; die Vorschau gibt es nur, wo der Status liegt (also wer ihn
 * sehen darf), solange er läuft und der Verfasser nicht blockiert ist. Geteilt wird nur MeshUp-Status, nie in Netz-Chats und
 * nie als Pseudonym.
 */
class SharedStoriesTest {
    private val fx = ChatFixtures
    private val alice = fx.key('a')
    private val now = 1_000_000L

    private fun story(id: String, author: String = alice, expiresAt: Long = now + 60_000, network: String? = null, createdAt: Long = 1) =
        StoryEntity(id, author, StoryKind.IMAGE, createdAt = createdAt, sentAt = createdAt, expiresAt = expiresAt, network = network)

    @Test
    fun foundUnderItsIdOrAfterACollision() {
        val plain = story("s-1")
        val collided = story("s-2~bbbbbbbb", author = fx.key('b'))
        val stories = listOf(plain, collided).associateBy { it.id }
        assertSame(plain, SharedStories.resolve(stories, "s-1"))
        // Beim Empfang unter „ID~Absender8“ abgelegt (gleiche ID von einem anderen Verfasser): trotzdem gefunden.
        assertSame(collided, SharedStories.resolve(stories, "s-2"))
        assertNull(SharedStories.resolve(stories, "s-3"))
        assertNull(SharedStories.resolve(stories, null))
        // Kein Präfix-Treffer ohne Trennzeichen.
        assertNull(SharedStories.resolve(mapOf("s-10" to story("s-10")), "s-1"))
        assertEquals("s-2", SharedStories.sharedId("s-2~bbbbbbbb"))
        assertEquals("s-1", SharedStories.sharedId("s-1"))
    }

    @Test
    fun opensOnlyWhileRunningAndNotBlocked() {
        val s = story("s-1")
        assertSame(s, SharedStories.openable(s, emptySet(), now))
        // Nicht hier (nicht freigegeben, gelöscht), abgelaufen oder Verfasser blockiert: „nicht verfügbar“.
        assertNull(SharedStories.openable(null, emptySet(), now))
        assertNull(SharedStories.openable(story("s-2", expiresAt = now), emptySet(), now))
        assertNull(SharedStories.openable(s, setOf(alice), now))
    }

    @Test
    fun onlyMeshUpStatusAndOnlyWithTheOwnAccount() {
        assertTrue(SharedStories.canShare(story("s-1")))
        assertFalse(SharedStories.canShare(story("n1", network = "whatsapp")))
        assertTrue(SharedStories.canShareIn(fx.direct('a', 1, "Anna").conversation))
        assertTrue(SharedStories.canShareIn(fx.group("g", 1, "Familie").conversation))
        assertTrue(SharedStories.canShareIn(fx.broadcast("b", 1, "Liste").conversation))
        // Kein Netz-Chat, kein Pseudonym, keine verlassene Gruppe.
        assertFalse(SharedStories.canShareIn(fx.netDm("n", fx.ghost("1"), 1, "Netz").conversation))
        assertFalse(SharedStories.canShareIn(fx.netGroup("ng", 1, "Netzgruppe").conversation))
        assertFalse(SharedStories.canShareIn(fx.group("anon", 1, "Anonym", anonymous = true).conversation))
        assertFalse(SharedStories.canShareIn(fx.group("old", 1, "Verlassen", active = false).conversation))
    }

    @Test
    fun fallbackTextSaysNothingAboutTheStatus() {
        val texts = object : TextSource {
            override fun get(id: Int, vararg args: Any): String = if (id == R.string.story_shared_text) "Hat einen Status geteilt" else "?"
            override fun plural(id: Int, count: Int, vararg args: Any): String = "?"
        }
        assertEquals("Hat einen Status geteilt", SharedStories.fallbackText(texts))
    }
}
