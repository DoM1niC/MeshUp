package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.networks.Networks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 20: aus dem Status-Betrachter in den Chat mit dem Verfasser („storyChat“) – derselbe Weg wie in der App. */
class DesktopLevel20Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun storyChatCameWithLevel20() {
        assertTrue(DesktopProtocol.API_LEVEL >= 20)
        assertEquals(20, DesktopStories.CHAT_API)
        assertEquals("storyChat", DesktopStories.CHAT)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
        // Die neue Anfrage gehört nicht zu den Anfragen der Stufe 18.
        assertTrue(DesktopStories.CHAT !in DesktopStories.REQUESTS)
    }

    @Test
    fun desktopApiOpensTheChatLikeTheApp() {
        assertTrue(api.contains("DesktopStories.CHAT -> storyChat(request)"))
        val body = api.substringAfter("private suspend fun storyChat(").substringBefore("\n    }\n")
        // Derselbe Weg wie Kopfzeile und „Chat öffnen“ im Betrachter der App (StoriesViewModel.chatFor).
        assertTrue(body.contains("repo.chatForStory(story.authorKey, story.id)"))
        assertTrue("eigener Status: nichts", body.contains("if (story.authorKey == stories.myKey) fail(R.string.desktop_error_not_allowed)"))
        assertTrue("Bridge höchstens 15 s", body.contains("withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS)"))
        assertTrue("kein Chat möglich", body.contains("chat ?: fail(R.string.desktop_error_start_failed)"))
        // Abbruch (Verbindung weg) nicht als Fehler schlucken.
        assertTrue(body.indexOf("catch (e: kotlinx.coroutines.CancellationException)") in 0 until body.indexOf("catch (e: Exception)"))
        assertEquals("NOT_ALLOWED", DesktopApi.ERROR_CODES[R.string.desktop_error_not_allowed])
        assertEquals("START_FAILED", DesktopApi.ERROR_CODES[R.string.desktop_error_start_failed])
        assertEquals("STORY_NOT_FOUND", DesktopApi.ERROR_CODES[R.string.desktop_error_story_not_found])
        val vm = File("src/main/java/eu/threedns/meshup/ui/stories/StoriesViewModel.kt").readText()
        assertTrue(vm.contains("c.repository.chatForStory(story.authorKey, story.id)"))
    }

    @Test
    fun answerComesBeforeTheComputerGivesUp() {
        // Wie „startTarget“: höchstens so lange wie beim Anlegen über die Auswahl – der Computer wartet 20 s.
        assertEquals(Networks.PICKER_START_TIMEOUT_MS, DesktopStories.CHAT_TIMEOUT_MS)
        val link = File("../desktop/src/shared/link.js").readText()
        val computerWaits = Regex("""const REQUEST_TIMEOUT_MS = (\d+);""").find(link)!!.groupValues[1].toLong()
        assertTrue(DesktopStories.CHAT_TIMEOUT_MS < computerWaits)
    }

    @Test
    fun computerKnowsLevel20() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 20)
        assertEquals("storyChat", Regex("""const LEVEL_20 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bstoryChat: 20,""").containsMatchIn(compat))
        // Ältere Handys: „startChat“ gibt es seit Stufe 2.
        val level2 = Regex("""const LEVEL_2 =([^;]*);""").find(compat)!!.groupValues[1]
        assertTrue(Regex("""\bstartChat\b""").containsMatchIn(level2))
        // Der Handy-Simulator kennt die Anfrage.
        val sim = File("../desktop/tools/phone-sim.js").readText()
        assertTrue(sim.contains("case 'storyChat':"))
    }
}
