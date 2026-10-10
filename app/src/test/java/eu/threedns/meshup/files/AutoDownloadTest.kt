package eu.threedns.meshup.files

import eu.threedns.meshup.files.AutoDownload.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatisch laden je Netz: im WLAN alles, über Mobilfunk nur die erlaubten Arten. */
class AutoDownloadTest {
    @Test
    fun kinds() {
        assertEquals(Kind.PHOTO, AutoDownload.kindOf("image/jpeg"))
        assertEquals("GIF als Video ist ein Foto", Kind.PHOTO, AutoDownload.kindOf("video/mp4", gif = true))
        assertEquals(Kind.PHOTO, AutoDownload.kindOf("image/gif"))
        assertEquals(Kind.AUDIO, AutoDownload.kindOf("audio/ogg"))
        assertEquals("Videonotiz wie eine Sprachnachricht", Kind.AUDIO, AutoDownload.kindOf("video/mp4", videoNote = true))
        assertEquals(Kind.VIDEO, AutoDownload.kindOf("video/mp4"))
        assertEquals(Kind.DOCUMENT, AutoDownload.kindOf("application/pdf"))
    }

    @Test
    fun wifiLoadsEverythingMobileOnlyWhatIsAllowed() {
        Kind.entries.forEach { assertTrue(AutoDownload.allowed(it, metered = false, mobile = emptySet())) }
        assertTrue(AutoDownload.allowed(Kind.PHOTO, metered = true, mobile = AutoDownload.MOBILE_DEFAULT))
        assertTrue(AutoDownload.allowed(Kind.AUDIO, metered = true, mobile = AutoDownload.MOBILE_DEFAULT))
        assertFalse(AutoDownload.allowed(Kind.VIDEO, metered = true, mobile = AutoDownload.MOBILE_DEFAULT))
        assertFalse(AutoDownload.allowed(Kind.DOCUMENT, metered = true, mobile = AutoDownload.MOBILE_DEFAULT))
    }
}
