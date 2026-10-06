package eu.threedns.meshup.data

import eu.threedns.meshup.data.FilePreview.Details
import eu.threedns.meshup.data.FilePreview.Type
import eu.threedns.meshup.data.db.MessageKind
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
    fun `Videonotiz heißt Videonotiz, nie nach der Datei`() {
        val note = FilePreview.of(null, "PTV_20261006_120000.mp4", "video/mp4", de, videoNote = true)
        assertEquals(Type.VIDEO_NOTE, note.type)
        assertEquals("📹 Videonotiz", note.line)
        assertEquals("auch ohne Dateistand (Zitat)", "📹 Videonotiz", FilePreview.of(null, null, null, de, videoNote = true).line)
        assertEquals("📹 Video note", FilePreview.of("egal", "x.mp4", "video/mp4", ResourceTexts.ENGLISH, videoNote = true).line)
        // Ohne Kennzeichen bleibt es ein Video.
        assertEquals("🎬 PTV_20261006_120000.mp4", FilePreview.of(null, "PTV_20261006_120000.mp4", "video/mp4", de).line)
    }

    @Test
    fun `als Karte erkannte vcf zeigt den Namen des Kontakts`() {
        val one = FilePreview.of(null, "kontakt.vcf", "text/x-vcard", de, Details(cardKind = MessageKind.CONTACT, cardText = "Max Mustermann"))
        assertEquals(Type.CONTACT, one.type)
        assertEquals("👤 Max Mustermann", one.line)
        val three = Details(cardKind = MessageKind.CONTACT, cardText = "Max Mustermann\nErika Musterfrau\nZoë Weiß")
        assertEquals("👤 Max Mustermann und 2 weitere", FilePreview.of(null, "alle.vcf", "text/vcard", de, three).line)
        assertEquals("📅 Teamtreffen", FilePreview.of(null, "einladung.ics", "text/calendar", de, Details(cardKind = MessageKind.EVENT, cardText = "Teamtreffen")).line)
        assertEquals("mit Bildunterschrift", "👤 Für dich", FilePreview.of("Für dich", "kontakt.vcf", "text/x-vcard", de, Details(cardKind = MessageKind.CONTACT, cardText = "Max")).line)
        // Noch nicht gelesen bzw. keine Karte (kaputt, zu groß): wie jede Datei.
        assertEquals("📎 kontakt.vcf", FilePreview.of(null, "kontakt.vcf", "text/x-vcard", de).line)
    }

    @Test
    fun `nur Musik und kleine vcf und ics werden dafür gelesen`() {
        assertTrue(FilePreview.readsFile("track01.mp3", "audio/mpeg", 4_000_000))
        assertTrue(FilePreview.readsFile("Lied.flac", null, 4_000_000))
        assertTrue(FilePreview.readsFile("kontakt.vcf", "text/x-vcard", 2_000))
        assertTrue(FilePreview.readsFile("einladung.ics", "application/octet-stream", 2_000))
        assertFalse("zu groß für eine Karte", FilePreview.readsFile("adressbuch.vcf", "text/x-vcard", 5_000_000))
        assertFalse("Größe unbekannt", FilePreview.readsFile("kontakt.vcf", "text/x-vcard", 0))
        assertFalse(FilePreview.readsFile("Urlaub.mp4", "video/mp4", 4_000_000))
        assertFalse(FilePreview.readsFile("Rechnung.pdf", "application/pdf", 2_000))
    }
}
