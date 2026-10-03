package eu.threedns.meshup.share

import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareOutTest {
    private fun message(kind: Int, text: String? = null, media: String? = null, fileId: String? = null, deleted: Boolean = false, lat: Double? = null, lon: Double? = null) =
        MessageEntity(
            id = "m1",
            conversationId = "c1",
            senderKey = "k",
            outgoing = false,
            kind = kind,
            text = text,
            mediaPath = media,
            fileId = fileId,
            timestamp = 1,
            sentAt = 1,
            deleted = deleted,
            latitude = lat,
            longitude = lon,
        )

    private fun file(id: String, complete: Boolean, own: Boolean = false) =
        FileStatus(id, "a.pdf", "application/pdf", 10, 2, if (complete) 2 else 1, complete, wanted = true, own = own)

    @Test
    fun textMediaFilesAndLocationsAreShareable() {
        assertTrue(canShare(message(MessageKind.TEXT, text = "Hallo")))
        assertTrue(canShare(message(MessageKind.IMAGE, media = "/data/m.jpg")))
        assertTrue(canShare(message(MessageKind.VOICE, media = "/data/v.ogg")))
        assertTrue(canShare(message(MessageKind.LOCATION, lat = 52.5, lon = 13.4)))
        assertTrue(canShare(message(MessageKind.FILE, fileId = "f1"), file("f1", complete = true)))
        // Eigene Dateien liegen vollständig vor, auch wenn der Stand noch nicht „complete“ meldet.
        assertTrue(canShare(message(MessageKind.FILE, fileId = "f1"), file("f1", complete = false, own = true)))
        // Kontakte und Termine als .vcf bzw. .ics – solange die Datei da ist.
        assertTrue(canShare(message(MessageKind.CONTACT, media = "/data/cards/a.vcf")))
        assertTrue(canShare(message(MessageKind.EVENT, media = "/data/cards/a.ics")))
        assertFalse(canShare(message(MessageKind.EVENT)))
    }

    @Test
    fun deletedCallsAndIncompleteFilesAreNot() {
        assertFalse(canShare(message(MessageKind.TEXT, text = "x", deleted = true)))
        assertFalse(canShare(message(MessageKind.CALL, text = "Verpasster Anruf")))
        assertFalse(canShare(message(MessageKind.SYSTEM, text = "Gruppe erstellt")))
        assertFalse(canShare(message(MessageKind.POLL, text = "Frage?")))
        assertFalse(canShare(message(MessageKind.TEXT, text = "  ")))
        assertFalse(canShare(message(MessageKind.IMAGE)))
        assertFalse(canShare(message(MessageKind.LOCATION)))
        assertFalse(canShare(message(MessageKind.FILE, fileId = "f1"), file("f1", complete = false)))
        // Ohne bekannten Dateistand lieber nicht teilen – und nie mit dem Stand einer anderen Datei.
        assertFalse(canShare(message(MessageKind.FILE, fileId = "f1")))
        assertFalse(canShare(message(MessageKind.FILE, fileId = "f1"), file("f2", complete = true)))
    }

    @Test
    fun commonMimeForMultipleFiles() {
        assertEquals("image/jpeg", ShareOutRules.commonMime(listOf("image/jpeg")))
        assertEquals("image/jpeg", ShareOutRules.commonMime(listOf("image/jpeg", "IMAGE/JPEG")))
        assertEquals("image/*", ShareOutRules.commonMime(listOf("image/jpeg", "image/png")))
        assertEquals("*/*", ShareOutRules.commonMime(listOf("image/jpeg", "video/mp4")))
        assertEquals("*/*", ShareOutRules.commonMime(emptyList()))
    }

    @Test
    fun locationLinkUsesDotsWhateverTheLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals(
                "https://www.openstreetmap.org/?mlat=52.520000&mlon=13.405000#map=17/52.520000/13.405000",
                ShareOutRules.locationLink(52.52, 13.405),
            )
        } finally {
            java.util.Locale.setDefault(before)
        }
    }
}
