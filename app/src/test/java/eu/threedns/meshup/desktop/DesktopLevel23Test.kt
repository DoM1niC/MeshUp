package eu.threedns.meshup.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 23: Status in Chats teilen und weiterleiten am Computer wie im Menü ⋮ des Betrachters der App. */
class DesktopLevel23Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun storySharingCameWithLevel23() {
        assertEquals(23, DesktopProtocol.API_LEVEL)
        assertEquals(23, DesktopStories.SHARE_API)
        assertEquals("storyShare", DesktopStories.SHARE)
        assertEquals("storyForward", DesktopStories.FORWARD)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
        // Die Antwort kommt, bevor der Computer aufgibt (20 s).
        assertTrue(DesktopStories.FORWARD_WAIT_MS < 20_000L)
    }

    @Test
    fun phoneAnswersTheNewRequests() {
        assertTrue(api.contains("DesktopStories.SHARE -> storyShare(request)"))
        assertTrue(api.contains("DesktopStories.FORWARD -> storyForward(request)"))
        // Teilen: nur MeshUp-Status, Ziele wie StoryShareScreen; Weiterleiten: fremde nur, wenn der Verfasser es erlaubt.
        assertTrue(api.contains("SharedStories.canShare(story)) fail(R.string.desktop_error_not_allowed)"))
        assertTrue(api.contains("Stories.canCopy(story, stories.myKey)) fail(R.string.desktop_error_not_allowed)"))
        assertTrue(api.contains("ChatTargets.forStoryShare(chats, contacts, \"\""))
        assertTrue(api.contains("storyShare = request.str(\"for\") == DesktopStories.SHARE"))
    }

    @Test
    fun computerKnowsLevel23() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertEquals(23, Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt())
        assertEquals("storyShare storyForward", Regex("""const LEVEL_23 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bstoryShare: 23,""").containsMatchIn(compat))
        val actions = File("../desktop/src/renderer/actions.js").readText()
        assertTrue(actions.contains("api.rpc(share ? 'storyShare' : 'storyForward', { story: story.id, targets })"))
        assertTrue(actions.contains("targetsFor: share ? 'storyShare' : null"))
    }
}
