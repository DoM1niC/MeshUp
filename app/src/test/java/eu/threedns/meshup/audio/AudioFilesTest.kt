package eu.threedns.meshup.audio

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Musik als Datei-Nachricht: erkennen, Texte der Blase, Ziel und Name beim Speichern. */
class AudioFilesTest {

    @Test
    fun recognisedByMime() {
        listOf("audio/mpeg", "audio/x-wav", "audio/wav", "audio/mp4", "audio/aac", "audio/ogg", "audio/opus", "audio/flac", "audio/x-flac")
            .forEach { assertTrue(it, AudioFiles.isAudio(it, "datei")) }
        assertTrue(AudioFiles.isAudio("application/ogg", "lied.ogg"))
        assertTrue(AudioFiles.isAudio("AUDIO/MPEG; charset=binary", null))
        // Wiedergabelisten sind „audio/…“, aber keine Tondateien; Videos und Dokumente erst recht nicht.
        assertFalse(AudioFiles.isAudio("audio/x-mpegurl", "liste.m3u"))
        assertFalse(AudioFiles.isAudio("video/mp4", "clip.mp4"))
        assertFalse(AudioFiles.isAudio("application/pdf", "lied.mp3"))
    }

    @Test
    fun recognisedByExtensionWhenTheMimeSaysNothing() {
        listOf("Lied.mp3", "aufnahme.WAV", "hoerbuch.m4b", "x.m4a", "x.aac", "x.ogg", "x.opus", "x.flac").forEach {
            assertTrue(it, AudioFiles.isAudio("application/octet-stream", it))
            assertTrue(it, AudioFiles.isAudio(null, it))
            assertTrue(it, AudioFiles.isAudio("*/*", it))
        }
        assertFalse(AudioFiles.isAudio("application/octet-stream", "daten.bin"))
        assertFalse(AudioFiles.isAudio("application/octet-stream", ".mp3"))
        assertFalse(AudioFiles.isAudio(null, null))
        assertEquals("audio/flac", AudioFiles.extensionMime("Sinfonie.FLAC"))
        assertNull(AudioFiles.extensionMime("brief.pdf"))
    }

    @Test
    fun typeLabel() {
        assertEquals("MP3", AudioFiles.typeLabel("Lied.mp3", "audio/mpeg"))
        assertEquals("WAV", AudioFiles.typeLabel("take1.wav", "audio/x-wav"))
        assertEquals("FLAC", AudioFiles.typeLabel("a.flac", "application/octet-stream"))
        assertEquals("OPUS", AudioFiles.typeLabel("memo.opus", "audio/ogg"))
        // Ohne Ton-Endung nach dem MIME.
        assertEquals("M4A", AudioFiles.typeLabel("Aufnahme", "audio/mp4"))
        assertEquals("MP3", AudioFiles.typeLabel("Lied.bin", "audio/mpeg"))
        assertEquals("AAC", AudioFiles.typeLabel("Lied", "audio/aac"))
        assertEquals("AUDIO", AudioFiles.typeLabel("Lied", "audio/x-unbekannt"))
    }

    @Test
    fun titleAndArtistFallBackToTheFileName() {
        assertEquals("Bohemian Rhapsody", AudioFiles.title("  Bohemian   Rhapsody ", "track01.mp3"))
        assertEquals("track01", AudioFiles.title(null, "track01.mp3"))
        assertEquals("track01", AudioFiles.title("   ", "track01.mp3"))
        assertEquals("Live.at.Wembley", AudioFiles.title(null, "Live.at.Wembley.flac"))
        assertEquals("ohne_endung", AudioFiles.title(null, "ohne_endung"))
        assertEquals(".mp3", AudioFiles.title(null, ".mp3"))
        assertEquals("Queen", AudioFiles.artist("Queen", "Various"))
        assertEquals("Various", AudioFiles.artist(" ", "Various"))
        assertNull(AudioFiles.artist(null, null))
    }

    @Test
    fun oneLineWithTitleAndArtistOrTheFileName() {
        assertEquals("Bohemian Rhapsody – Queen", AudioFiles.label("Bohemian Rhapsody", "Queen", "track01.mp3"))
        assertEquals("ohne Interpret", "Bohemian Rhapsody", AudioFiles.label("Bohemian Rhapsody", null, "track01.mp3"))
        assertEquals("ohne Titel: Dateiname", "track01 – Queen", AudioFiles.label(null, " Queen ", "track01.mp3"))
        assertEquals("ohne Tags", "track01", AudioFiles.label(null, null, "track01.mp3"))
        assertEquals("Queen", AudioFiles.label(null, "Queen", null))
    }

    @Test
    fun durations() {
        assertEquals("0:00", AudioFiles.duration(0))
        assertEquals("0:42", AudioFiles.duration(42_900))
        assertEquals("3:45", AudioFiles.duration(225_000))
        assertEquals("59:59", AudioFiles.duration(3_599_000))
        assertEquals("1:02:03", AudioFiles.duration(3_723_000))
        assertEquals("0:00", AudioFiles.duration(-5))
        assertEquals("1:23 / 3:45", AudioFiles.progress(83_000, 225_000))
        assertEquals("1:23", AudioFiles.progress(83_000, 0))
    }

    @Test
    fun detailsWithTypeAndSize() {
        assertEquals("MP3 · 4,2 MB", AudioFiles.details("Lied.mp3", "audio/mpeg", (4.2 * 1024 * 1024).toLong(), GERMAN))
        assertEquals("MP3 · 4.2 MB", AudioFiles.details("Lied.mp3", "audio/mpeg", (4.2 * 1024 * 1024).toLong(), ENGLISH))
        assertEquals("WAV · 300 KB", AudioFiles.details("a.wav", "audio/x-wav", 300 * 1024, GERMAN))
        assertEquals("FLAC · 512 B", AudioFiles.details("a.flac", "audio/flac", 512, GERMAN))
    }

    @Test
    fun saveTargetKeepsNameAndMatchesTypeToExtension() {
        val system = mapOf("mp3" to "audio/mpeg", "wav" to "audio/x-wav", "m4a" to "audio/mp4", "flac" to "audio/flac")
        fun target(name: String, mime: String) = AudioFiles.saveTarget(name, mime) { system[it] }

        assertEquals(AudioFiles.SaveTarget("Music/MeshUp", "Lied.mp3", "audio/mpeg"), target("Lied.mp3", "audio/mpeg"))
        // Der Typ folgt der Endung (so will es MediaStore), auch wenn der Absender etwas anderes meldete.
        assertEquals(AudioFiles.SaveTarget("Music/MeshUp", "take.wav", "audio/x-wav"), target("take.wav", "audio/wav"))
        assertEquals("audio/flac", target("Sinfonie.flac", "application/octet-stream").mime)
        // Fehlt die Endung, kommt die des Formats dazu.
        assertEquals(AudioFiles.SaveTarget("Music/MeshUp", "Aufnahme.m4a", "audio/mp4"), target("Aufnahme", "audio/mp4"))
        assertEquals("Lied.bin.mp3", target("Lied.bin", "audio/mpeg").name)
        // Ohne Systemangabe gelten die eigenen Typen.
        assertEquals("audio/ogg", AudioFiles.saveTarget("memo.opus", "audio/ogg").mime)
        // Unbekannter Ton-Typ bleibt, wie er kam; ein leerer Name wird „Audio“.
        assertEquals(AudioFiles.SaveTarget("Music/MeshUp", "alt.wma", "audio/x-ms-wma"), target("alt.wma", "audio/x-ms-wma"))
        assertEquals("Audio.mp3", target("  ", "audio/mpeg").name)
    }

    /** Größen-Texte aus strings_main.xml, formatiert wie Android. */
    private class SizeTexts(private val locale: Locale, folder: String) : TextSource {
        private val strings: Map<String, String> = run {
            // Gradle führt Unit-Tests im Modulordner (app/) aus.
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_main.xml")).documentElement
            val nodes = root.getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
        }

        override fun get(id: Int, vararg args: Any): String {
            val name = when (id) {
                R.string.components_size_bytes -> "components_size_bytes"
                R.string.components_size_kb -> "components_size_kb"
                R.string.components_size_mb -> "components_size_mb"
                else -> error("unerwarteter Text $id")
            }
            return String.format(locale, strings.getValue(name), *args)
        }

        override fun plural(id: Int, count: Int, vararg args: Any): String = error("keine Pluralformen")
    }

    private companion object {
        val GERMAN: TextSource = SizeTexts(Locale.GERMAN, "values-de")
        val ENGLISH: TextSource = SizeTexts(Locale.ENGLISH, "values")
    }
}
