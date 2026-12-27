package eu.threedns.meshup.ui.stories

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import eu.threedns.meshup.ui.chat.formatted
import eu.threedns.meshup.ui.chat.linkPills
import org.junit.Assert.assertEquals
import org.junit.Test

/** Gekürzte Links im Textstatus mit Linkvorschau ([StoryLinkText], ui.chat.linkPills). */
class StoryLinkTextTest {
    @Test
    fun shortens() {
        assertEquals("primal.fm", StoryLinkText.short("https://primal.fm"))
        assertEquals("primal.fm", StoryLinkText.short("https://www.primal.fm/"))
        assertEquals("primal.fm/live", StoryLinkText.short("primal.fm/live"))
        assertEquals("meshtube.eu/live/@dom1n…", StoryLinkText.short("https://meshtube.eu/live/@dom1nic"))
        assertEquals("example.org?q=1", StoryLinkText.short("HTTPS://example.org?q=1"))
    }

    /** Der Server steht immer ganz da, auch wenn er länger ist – und nichts davor täuscht einen anderen vor. */
    @Test
    fun alwaysShowsTheHost() {
        assertEquals("boese.example/x", StoryLinkText.short("https://bank.de@boese.example/x"))
        val long = "bank.de.anmelden.konto.sicher.boese.example"
        assertEquals(long, StoryLinkText.short("https://$long"))
        assertEquals("$long…", StoryLinkText.short("https://$long/pfad"))
    }

    /** Nicht mitten in einem Emoji abschneiden. */
    @Test
    fun keepsSurrogatesWhole() {
        val short = StoryLinkText.short("https://example.org/abcdefghij" + "\uD83E\uDD73".repeat(4))
        assertEquals("example.org/abcdefghij…", short)
    }

    /** Nur der Link wird kürzer; Text und Formatierung daneben bleiben, und er öffnet die ganze Adresse. */
    @Test
    fun pillsKeepTheRest() {
        val full = formatted("*Live* https://meshtube.eu/live/@dom1nic heute", Color.White, Color.Black, compact = true)
        val text = linkPills(full, StoryLinkText::short)
        assertEquals("Live meshtube.eu/live/@dom1n… heute", text.text)
        assertEquals(listOf("https://meshtube.eu/live/@dom1nic"), text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Url).url })
        val bold = text.spanStyles.single { it.item.fontWeight != null }
        assertEquals("Live", text.text.substring(bold.start, bold.end))
        val mail = formatted("info@example.org", Color.White, Color.Black, compact = true)
        assertEquals("info@example.org", linkPills(mail, StoryLinkText::short).text)
    }
}
