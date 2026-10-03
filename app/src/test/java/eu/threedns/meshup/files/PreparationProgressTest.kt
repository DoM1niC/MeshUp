package eu.threedns.meshup.files

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.files.PreparationProgress.Kind
import eu.threedns.meshup.files.PreparationProgress.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Benachrichtigung beim Vorbereiten: Fortschritt über mehrere Teile, ab wann sie erscheint, Texte auf Deutsch und Englisch. */
class PreparationProgressTest {
    private fun part(
        kind: Kind = Kind.VIDEO,
        chat: String? = "anna",
        index: Int = 0,
        total: Int = 1,
        progress: Float = 0f,
        startedAt: Long = 1_000,
        chats: Int = 1,
    ) = Part(kind, chat, chats, index, total, progress, startedAt)

    @Test
    fun singleVideoShowsItsOwnProgress() {
        val s = PreparationProgress.summarize(listOf(part(progress = 0.45f)))!!
        assertEquals(1, s.position)
        assertEquals(1, s.total)
        assertEquals(45, s.percent)
        assertEquals(Kind.VIDEO, s.kind)
        assertEquals("anna", s.conversationId)
    }

    @Test
    fun albumCountsPartsAndNeverJumpsBack() {
        // Teil 2 von 5 zu 45 %: insgesamt (1 + 0,45) / 5.
        val s = PreparationProgress.summarize(listOf(part(kind = Kind.MEDIA, index = 1, total = 5, progress = 0.45f)))!!
        assertEquals(2, s.position)
        assertEquals(5, s.total)
        assertEquals(29, s.percent)
        // Über alle Teile steigt der Gesamtfortschritt nur – auch beim Wechsel zum nächsten Teil.
        var last = -1f
        for (index in 0 until 5) {
            for (p in listOf(0f, 0.3f, 0.99f, 1f)) {
                val f = PreparationProgress.summarize(listOf(part(index = index, total = 5, progress = p)))!!.fraction
                assertTrue("Teil $index bei $p: $f < $last", f >= last)
                last = f
            }
        }
        assertEquals(1f, last, 0f)
    }

    @Test
    fun severalVideosAtOnceAddUp() {
        // Zwei einzelne Videos gleichzeitig (z. B. eins im Chat, eins vom Computer): „1 von 2“, nach dem ersten „2 von 2“.
        val both = PreparationProgress.summarize(listOf(part(progress = 0.5f), part(chat = "ben", progress = 0.1f, startedAt = 2_000)))!!
        assertEquals(1, both.position)
        assertEquals(2, both.total)
        assertEquals(30, both.percent)
        // Verschiedene Chats: keiner wird genannt (Antippen öffnet die App).
        assertNull(both.conversationId)
        val second = PreparationProgress.summarize(listOf(part(chat = "ben", progress = 0.1f, startedAt = 2_000)), done = 1)!!
        assertEquals(2, second.position)
        assertEquals(2, second.total)
        assertEquals(55, second.percent)
        assertEquals("ben", second.conversationId)
    }

    @Test
    fun titleComesFromTheOldestPart() {
        val s = PreparationProgress.summarize(listOf(part(kind = Kind.FILE, startedAt = 5_000), part(kind = Kind.VIDEO, startedAt = 3_000)))!!
        assertEquals(Kind.VIDEO, s.kind)
        assertEquals(3_000, s.startedAt)
        assertNull(PreparationProgress.summarize(emptyList()))
    }

    @Test
    fun shortJobsStayHidden() {
        val s = PreparationProgress.summarize(listOf(part(startedAt = 10_000)))!!
        // Kurz nach dem Start noch verborgen, ab der Schwelle zu sehen (ohne Fortschritt lässt sich nichts schätzen).
        assertTrue(PreparationProgress.hiddenFor(s, 10_000) > 0)
        assertEquals(1, PreparationProgress.hiddenFor(s, 10_000 + PreparationProgress.SHOW_AFTER_MS - 1))
        assertEquals(0, PreparationProgress.hiddenFor(s, 10_000 + PreparationProgress.SHOW_AFTER_MS))
        assertEquals(0, PreparationProgress.hiddenFor(s, 60_000))
        // Ein bis zwei Sekunden – kurze Clips blitzen nicht auf; spätestens nach vier Sekunden, weit innerhalb der fünf
        // Sekunden, in denen Android den Start eines Vordergrunddienstes nach dem Verlassen der App noch zulässt.
        assertTrue(PreparationProgress.SHOW_AFTER_MS in 1_000..2_000)
        assertTrue(PreparationProgress.SHOW_LATEST_MS < 5_000)
    }

    @Test
    fun almostDoneStaysHidden() {
        // 4-s-Clip auf dem Emulator (2,7 s insgesamt): nach 2 s bei 60 %, nach 2,5 s bei 80 % – keine Benachrichtigung.
        val clip = PreparationProgress.summarize(listOf(part(progress = 0.6f, startedAt = 0)))!!
        assertTrue(PreparationProgress.hiddenFor(clip, 2_000) > 0)
        val almost = PreparationProgress.summarize(listOf(part(progress = 0.8f, startedAt = 0)))!!
        assertTrue(PreparationProgress.hiddenFor(almost, 2_500) > 0)
        // Langes Video: nach 2 s bei 3 % – gleich zeigen.
        val long = PreparationProgress.summarize(listOf(part(progress = 0.03f, startedAt = 0)))!!
        assertEquals(0, PreparationProgress.hiddenFor(long, 2_000))
        // Halb fertig nach 2,5 s: noch 2,5 s – zeigen.
        val half = PreparationProgress.summarize(listOf(part(progress = 0.5f, startedAt = 0)))!!
        assertEquals(0, PreparationProgress.hiddenFor(half, 2_500))
        // Bleibt es bei 99 % hängen, kommt sie spätestens nach SHOW_LATEST_MS.
        val stuck = PreparationProgress.summarize(listOf(part(progress = 0.99f, startedAt = 0)))!!
        assertTrue(PreparationProgress.hiddenFor(stuck, 3_000) in 1..1_000)
        assertEquals(0, PreparationProgress.hiddenFor(stuck, PreparationProgress.SHOW_LATEST_MS))
        // Bei 100 % geht nur noch die Nachricht hinaus (im Emulator gesehen: 12 ms später fertig) – nicht mehr zeigen.
        val done = PreparationProgress.summarize(listOf(part(progress = 1f, startedAt = 0)))!!
        assertTrue(PreparationProgress.hiddenFor(done, 3_000) > 0)
        assertEquals(0, PreparationProgress.hiddenFor(done, PreparationProgress.SHOW_LATEST_MS))
    }

    @Test
    fun germanTexts() {
        val de = ResourceTexts.GERMAN
        val video = PreparationProgress.summarize(listOf(part(progress = 0.45f)))!!
        assertEquals("Video wird vorbereitet … 45 %", PreparationProgress.title(video, de))
        assertEquals("Anna", PreparationProgress.text(video, "Anna", hidden = false, de))
        val album = PreparationProgress.summarize(listOf(part(kind = Kind.MEDIA, index = 1, total = 5)))!!
        assertEquals("Medien werden vorbereitet … 20 %", PreparationProgress.title(album, de))
        assertEquals("Anna · 2 von 5", PreparationProgress.text(album, "Anna", hidden = false, de))
        val share = PreparationProgress.summarize(listOf(part(kind = Kind.SHARE, chat = null, index = 1, total = 6, chats = 3)))!!
        assertEquals("Wird an 3 Chats gesendet … 16 %", PreparationProgress.title(share, de))
        assertEquals("2 von 6", PreparationProgress.text(share, null, hidden = false, de))
        val one = PreparationProgress.summarize(listOf(part(kind = Kind.SHARE, chats = 1)))!!
        assertEquals("Wird an 1 Chat gesendet … 0 %", PreparationProgress.title(one, de))
        assertEquals("Datei wird vorbereitet … 0 %", PreparationProgress.title(PreparationProgress.summarize(listOf(part(kind = Kind.FILE)))!!, de))
        assertEquals("Foto wird vorbereitet … 0 %", PreparationProgress.title(PreparationProgress.summarize(listOf(part(kind = Kind.PHOTO)))!!, de))
        assertEquals("Status wird vorbereitet … 100 %", PreparationProgress.title(PreparationProgress.summarize(listOf(part(kind = Kind.STATUS, progress = 1f)))!!, de))
        // Karte im Chat: ohne Prozent (die stehen daneben), „2 von 5“ vorn wie beim Album im Chat selbst.
        assertEquals("Video wird vorbereitet …", PreparationProgress.label(video, de))
        assertEquals("2 von 5 · Medien werden vorbereitet …", PreparationProgress.label(album, de))
    }

    @Test
    fun englishTexts() {
        val en = ResourceTexts.ENGLISH
        val video = PreparationProgress.summarize(listOf(part(index = 1, total = 5, progress = 0.45f)))!!
        assertEquals("Preparing video… 29%", PreparationProgress.title(video, en))
        assertEquals("Anna · 2 of 5", PreparationProgress.text(video, "Anna", hidden = false, en))
        val share = PreparationProgress.summarize(listOf(part(kind = Kind.SHARE, chat = null, chats = 2)))!!
        assertEquals("Sending to 2 chats… 0%", PreparationProgress.title(share, en))
        assertEquals("Preparing file… 0%", PreparationProgress.title(PreparationProgress.summarize(listOf(part(kind = Kind.FILE)))!!, en))
        assertEquals("2 of 5 · Preparing video…", PreparationProgress.label(video, en))
        assertEquals("Preparing file…", PreparationProgress.label(PreparationProgress.summarize(listOf(part(kind = Kind.FILE)))!!, en))
    }

    @Test
    fun hiddenContentNeverNamesTheChat() {
        val de = ResourceTexts.GERMAN
        val single = PreparationProgress.summarize(listOf(part()))!!
        assertNull(PreparationProgress.text(single, "Anna", hidden = true, de))
        val album = PreparationProgress.summarize(listOf(part(index = 2, total = 3)))!!
        assertEquals("3 von 3", PreparationProgress.text(album, "Anna", hidden = true, de))
        // Ohne Namen (Status, mehrere Chats) bleibt nur die Zählung.
        assertNull(PreparationProgress.text(single, null, hidden = false, de))
    }

    @Test
    fun kindFollowsMimeType() {
        assertEquals(Kind.VIDEO, PreparationProgress.kindOf("video/mp4"))
        assertEquals(Kind.PHOTO, PreparationProgress.kindOf("image/jpeg"))
        assertEquals(Kind.FILE, PreparationProgress.kindOf("application/pdf"))
        assertEquals(Kind.FILE, PreparationProgress.kindOf(null))
    }

    @Test
    fun stringsMatchInBothLanguages() {
        val en = raw("values")
        val de = raw("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix mediaprep_", it.startsWith("mediaprep_")) }
        val placeholder = Regex("""%(\d+\$)?[a-z]""")
        en.forEach { (name, text) ->
            assertEquals(name, placeholder.findAll(text).map { it.value }.sorted().toList(), placeholder.findAll(de.getValue(name)).map { it.value }.sorted().toList())
        }
        for ((lang, texts) in listOf("en" to en, "de" to de)) {
            texts.forEach { (name, text) ->
                assertTrue("$lang/$name: ' nicht maskiert", !Regex("""(?<!\\)'""").containsMatchIn(text))
                assertTrue("$lang/$name: % ohne Format", !Regex("""%(?!(\d+\$)?[a-z]|%)""").containsMatchIn(text.replace("%%", "")))
            }
        }
    }

    /** Name → Text aus strings_mediaprep.xml; Pluralformen als „name/quantity“. */
    private fun raw(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_mediaprep.xml")).documentElement
        val strings = root.elements("string").associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.elements("plurals").flatMap { p ->
            p.elements("item").map { "${p.getAttribute("name")}/${it.getAttribute("quantity")}" to it.textContent.trim() }
        }
        return strings + plurals
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
