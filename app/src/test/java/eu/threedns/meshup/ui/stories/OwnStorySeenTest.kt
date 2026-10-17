package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Eigener Status im Betrachter: beim ersten, den ich auf diesem Gerät noch nicht hatte – wie bei fremden. */
class OwnStorySeenTest {
    private val me = "a".repeat(64)

    private fun story(id: String, createdAt: Long) =
        StoryEntity(id = id, authorKey = me, kind = StoryKind.TEXT, text = "x", createdAt = createdAt, sentAt = createdAt, expiresAt = createdAt + 86_400_000)

    private val list = listOf(story("s1", 1_000), story("s2", 2_000), story("s3", 3_000))

    @Test
    fun `neu geposteter Status – Betrachter beginnt dort`() {
        assertEquals(2, OwnStorySeen.firstUnseen(list, seenUpTo = 2_000))
    }

    @Test
    fun `mehrere ungesehene – beim ältesten davon`() {
        assertEquals(1, OwnStorySeen.firstUnseen(list, seenUpTo = 1_500))
    }

    @Test
    fun `noch nie angesehen bzw alle gesehen – von vorn`() {
        assertEquals(0, OwnStorySeen.firstUnseen(list, seenUpTo = 0))
        assertEquals(0, OwnStorySeen.firstUnseen(list, seenUpTo = 3_000))
        assertEquals(0, OwnStorySeen.firstUnseen(emptyList(), seenUpTo = 0))
    }
}
