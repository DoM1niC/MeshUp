package eu.threedns.meshup.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fotos in Chat-Benachrichtigungen: Je Nachricht und Quelle eine Kopie – kommt das ganze Foto nach seiner Vorschau, ist es
 * eine neue Datei (Android lädt sonst das alte Bild aus seinem Cache), dieselbe Quelle findet die vorhandene wieder.
 */
class NotificationImagesTest {
    @Test
    fun sameMessageAndSourceGiveTheSameFile() {
        val a = NotificationImages.fileName("m1", "/data/media/m1.jpg", 1234, png = false)
        assertEquals(a, NotificationImages.fileName("m1", "/data/media/m1.jpg", 1234, png = false))
        assertTrue(a.endsWith(".jpg"))
    }

    @Test
    fun fullPhotoAfterPreviewIsANewFile() {
        val preview = NotificationImages.fileName("m1", "/data/media/m1_thumb.jpg", 8_000, png = false)
        val full = NotificationImages.fileName("m1", "/data/files/m1.jpg", 2_400_000, png = false)
        assertNotEquals(preview, full)
        // Dieselbe Datei, inzwischen größer (fertig geladen), ebenso.
        assertNotEquals(full, NotificationImages.fileName("m1", "/data/files/m1.jpg", 2_500_000, png = false))
    }

    @Test
    fun transparentImagesStayPng() {
        assertTrue(NotificationImages.fileName("m1", "/s.webp", 10, png = true).endsWith(".png"))
    }

    @Test
    fun messageIdsAreSafeFileNames() {
        val name = NotificationImages.fileName("\$evt:matrix.org/../x", "/s.jpg", 10, png = false)
        assertTrue(name, name.matches(Regex("[A-Za-z0-9-]+_[0-9a-f]+\\.jpg")))
        assertTrue(NotificationImages.fileName("", "/s.jpg", 10, png = false).startsWith("m_"))
    }
}
