package eu.threedns.meshup.data

import eu.threedns.meshup.data.FilePreview.Details
import eu.threedns.meshup.data.FilePreview.Type
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zeile einer Datei-Nachricht in Chatliste, Benachrichtigung, Zitat und am Computer. */
class FilePreviewTest {
    private val de = ResourceTexts.GERMAN

    @Test
    fun `Musik mit Titel und Interpret aus den Tags`() {
        val p = FilePreview.of(null, "track01.mp3", "audio/mpeg", de, Details("Bohemian Rhapsody", "Queen"))
        assertEquals(Type.MUSIC, p.type)
        assertEquals("Bohemian Rhapsody – Queen", p.text)
        assertEquals("🎵 Bohemian Rhapsody – Queen", p.line)
    }

    @Test
    fun `Musik ohne Tags heißt wie die Datei`() {
        assertEquals("🎵 track01", FilePreview.of(null, "track01.mp3", "audio/mpeg", de).line)
        assertEquals("nur Titel", "🎵 Bohemian Rhapsody", FilePreview.of(null, "track01.mp3", "audio/mpeg", de, Details("Bohemian Rhapsody", null)).line)
        // Ohne brauchbaren MIME an der Endung erkannt.
        assertEquals("🎵 Lied", FilePreview.of(null, "Lied.flac", "application/octet-stream", de).line)
    }

    @Test
    fun `Bildunterschrift geht vor`() {
        assertEquals("🎵 Hör mal!", FilePreview.of(" Hör mal! ", "track01.mp3", "audio/mpeg", de, Details("Bohemian Rhapsody", "Queen")).line)
        assertEquals("📎 Die Rechnung", FilePreview.of("Die Rechnung", "Rechnung.pdf", "application/pdf", de).line)
        assertEquals("leere zählt nicht", "📎 Rechnung.pdf", FilePreview.of("  ", "Rechnung.pdf", "application/pdf", de).line)
    }

    @Test
    fun `Videos und andere Dateien wie bisher`() {
        assertEquals("🎬 Urlaub.mp4", FilePreview.of(null, "Urlaub.mp4", "video/mp4", de).line)
        assertEquals("📎 Rechnung.pdf", FilePreview.of(null, "Rechnung.pdf", "application/pdf", de).line)
        assertEquals("ohne Namen", "📎 Datei", FilePreview.of(null, null, null, de).line)
        // Wiedergabelisten sind keine Musik.
        assertEquals(Type.FILE, FilePreview.of(null, "Liste.m3u", "audio/x-mpegurl", de).type)
    }

    @Test
    fun `nur Musik wird dafür gelesen`() {
        assertTrue(FilePreview.readsFile("track01.mp3", "audio/mpeg"))
        assertTrue(FilePreview.readsFile("Lied.flac", null))
        assertFalse(FilePreview.readsFile("Urlaub.mp4", "video/mp4"))
        assertFalse(FilePreview.readsFile("Rechnung.pdf", "application/pdf"))
    }
}
