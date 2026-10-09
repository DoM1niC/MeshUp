package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryMentionsTest {
    private val anna = "a1".repeat(32)
    private val ben = "b2".repeat(32)
    private val me = "ff".repeat(32)

    @Test
    fun onlyThoseWhoMaySeeTheStatusAreMentioned() {
        // „  Mit @Anna und @Ben am See  “: Ben darf den Status nicht sehen (Status-Datenschutz) – er bleibt Text.
        val raw = "  Mit @Anna und @Ben am See  "
        val ms = listOf(Mention(anna, 6, 5), Mention(ben, 16, 4), Mention(Mention.ALL, 2, 3))
        val (text, out) = Stories.outgoingMentions(raw, ms, audience = setOf(anna))
        assertEquals("Mit @Anna und @Ben am See", text)
        assertEquals(listOf(Mention(anna, 4, 5)), out)
        assertEquals("@Anna", text!!.substring(out[0].start, out[0].end))
        // Leerer Text: kein Status-Text, keine Erwähnungen.
        assertEquals(null to emptyList<Mention>(), Stories.outgoingMentions("   ", ms, setOf(anna)))
        assertNull(Stories.outgoingMentions(null, emptyList(), emptySet()).first)
    }

    @Test
    fun receivedMentionsAndNotification() {
        val text = "Hallo @Du und @Anna"
        val received = Stories.receivedMentions(text, listOf(Mention(me, 6, 3), Mention(anna, 14, 5), Mention(Mention.ALL, 0, 5), Mention(ben, 40, 4)))
        assertEquals(listOf(Mention(me, 6, 3), Mention(anna, 14, 5)), received)
        val story = StoryEntity(id = "s", authorKey = anna, kind = 2, text = text, createdAt = 0, sentAt = 0, expiresAt = 1, mentions = Mentions.encode(received))
        assertTrue(Stories.mentionsMe(story, me))
        assertFalse(Stories.mentionsMe(story, ben))
        // Im eigenen Status erwähnt man sich nicht selbst zur Benachrichtigung.
        assertFalse(Stories.mentionsMe(story.copy(authorKey = me), me))
    }
}
