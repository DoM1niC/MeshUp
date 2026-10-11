package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 33: aus „Gesehen von“ am eigenen Status in den Chat mit dem Betrachter („storyChat“ mit `viewer`) – wie in der App. */
class DesktopLevel33Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun viewerChatCameWithLevel33() {
        assertTrue(DesktopProtocol.API_LEVEL >= 33)
        assertEquals(33, DesktopStories.VIEWER_CHAT_API)
        // Keine neue Anfrage: „storyChat“ (Stufe 20) nimmt nur ein Feld mehr.
        assertEquals("storyChat", DesktopStories.CHAT)
    }

    @Test
    fun desktopApiOpensTheViewerChatLikeTheApp() {
        val chat = api.substringAfter("private suspend fun storyChat(").substringBefore("\n    }\n")
        // Mit viewer gleich zum Betrachter – vor der Ablehnung des eigenen Status (die gilt nur ohne viewer).
        val viewer = chat.indexOf("request.str(\"viewer\")?.let { return viewerChat(story, it) }")
        assertTrue(viewer >= 0)
        assertTrue(viewer < chat.indexOf("if (story.authorKey == stories.myKey) fail(R.string.desktop_error_not_allowed)"))

        val body = api.substringAfter("private suspend fun viewerChat(").substringBefore("\n    }\n")
        assertTrue("nur am eigenen Status", body.contains("if (story.authorKey != stories.myKey) fail(R.string.desktop_error_not_allowed)"))
        // Derselbe Weg wie das Antippen in „Gesehen von“ in der App (StoriesViewModel.chatForViewer).
        assertTrue(body.contains("repo.chatForViewer(story.id, viewer)"))
        assertTrue("Bridge höchstens 15 s", body.contains("withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS)"))
        assertTrue("kein Chat möglich", body.contains("chat ?: fail(R.string.desktop_error_start_failed)"))
        assertTrue(body.indexOf("catch (e: kotlinx.coroutines.CancellationException)") in 0 until body.indexOf("catch (e: Exception)"))
        assertEquals("START_FAILED", DesktopApi.ERROR_CODES[R.string.desktop_error_start_failed])

        val vm = File("src/main/java/eu/threedns/meshup/ui/stories/StoriesViewModel.kt").readText()
        assertTrue(vm.contains("c.repository.chatForViewer(storyId, viewerKey)"))
    }

    @Test
    fun repositoryOnlyOpensChatsWithRealViewers() {
        val repo = File("src/main/java/eu/threedns/meshup/data/ChatRepository.kt").readText()
        val body = repo.substringAfter("suspend fun chatForViewer(").substringBefore("\n    }\n")
        // Nur eigene Status, nur wer ihn wirklich ansah, nie ich selbst.
        assertTrue(body.contains("?.takeIf { it.authorKey == myKey } ?: return null"))
        assertTrue(body.contains("if (viewerKey == myKey || db.stories().view(story.id, viewerKey) == null) return null"))
        // Netz-Betrachter wie eine Erwähnung (Einzelchat über die Bridge), MeshUp-Kontakte wie „Neuer Chat“.
        assertTrue(body.contains("if (NetIds.isExternal(viewerKey)) networks?.directChatWith(viewerKey) else startChat(viewerKey)"))
    }

    @Test
    fun computerKnowsLevel33() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 33)
        assertTrue(Regex("""\bviewerChat: 33,""").containsMatchIn(compat))
        val panels = File("../desktop/src/renderer/panels.js").readText()
        assertTrue(panels.contains("api.rpc('storyChat', { story: s.id, viewer: v.key })"))
        // Ältere Handys: MeshUp-Kontakte über „startChat“.
        assertTrue(panels.contains("api.rpc('startChat', { key: v.key })"))
        val sim = File("../desktop/tools/phone-sim.js").readText()
        assertTrue(sim.contains("if (req.viewer != null) {"))
    }
}
