package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fehler „falsches Video beim Abspielen“: Fotos in Originalqualität (Datei mit Bild-MIME) im Album trugen ein
 * Abspielsymbol, und die Lightbox kannte sie nicht – sie ging auf Seite 0 auf und spielte das älteste Video des
 * Chats ab.
 */
class LightboxRulesTest {
    @Test
    fun originalPhotosAreInTheLightbox() {
        assertTrue(LightboxRules.shows(MessageKind.FILE, "thumb.jpg", "image/jpeg"))
        assertTrue(LightboxRules.shows(MessageKind.FILE, null, "image/heic"))
        assertTrue(LightboxRules.shows(MessageKind.FILE, "thumb.jpg", "video/mp4"))
        assertTrue(LightboxRules.shows(MessageKind.IMAGE, "bild.jpg", null))
        // Dokumente, Fotos ohne Bild und alles andere öffnet der Chat auf eigenem Weg.
        assertFalse(LightboxRules.shows(MessageKind.FILE, null, "application/pdf"))
        assertFalse(LightboxRules.shows(MessageKind.FILE, null, null))
        assertFalse(LightboxRules.shows(MessageKind.IMAGE, null, null))
        assertFalse(LightboxRules.shows(MessageKind.TEXT, null, null))
    }

    @Test
    fun neverOpensAnotherMedium() {
        val ids = listOf("video-7", "video-8", "foto-1", "foto-2", "foto-3")
        assertEquals(3, LightboxRules.pageOf(ids, "foto-2"))
        assertEquals(0, LightboxRules.pageOf(ids, "video-7"))
        // Fehlt die angetippte Nachricht, gibt es keine Seite – früher Seite 0, also „video-7“.
        assertNull(LightboxRules.pageOf(ids, "dokument"))
        assertNull(LightboxRules.pageOf(emptyList(), "foto-1"))
    }

    @Test
    fun onlyVideosGetThePlayIcon() {
        assertFalse(LightboxRules.tileIsVideo(MessageKind.FILE, "image/jpeg", 0))
        assertTrue(LightboxRules.tileIsVideo(MessageKind.FILE, "video/mp4", 5_000))
        assertFalse(LightboxRules.tileIsVideo(MessageKind.IMAGE, null, 0))
        // Typ noch unbekannt (Datei-Status lädt): Videos haben eine Dauer, Fotos nicht.
        assertTrue(LightboxRules.tileIsVideo(MessageKind.FILE, null, 5_000))
        assertFalse(LightboxRules.tileIsVideo(MessageKind.FILE, null, 0))
        // Ein bekannter Bild-Typ gewinnt auch gegen eine (falsche) Dauer.
        assertFalse(LightboxRules.tileIsVideo(MessageKind.FILE, "image/jpeg", 3_000))
    }
}
