package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Kleines Vorschaubild aus dem Bild einer Gruppe bzw. eines Kontakts: wie stark es schon beim Dekodieren verkleinert wird. */
class MediaFilesTest {
    @Test
    fun usualPicturesAreDecodedAtUsefulSize() {
        assertEquals(1, MediaFiles.thumbSample(MediaFiles.GROUP_THUMB_SIZE, MediaFiles.GROUP_THUMB_SIZE))
        assertEquals(4, MediaFiles.thumbSample(MediaFiles.AVATAR_SIZE, MediaFiles.AVATAR_SIZE))
        assertEquals(1, MediaFiles.thumbSample(40, 40))
        assertEquals(8, MediaFiles.thumbSample(1200, 800))
    }

    @Test
    fun hugePicturesNeverFillTheMemory() {
        // Einfarbig passt das in wenige Kilobyte – ganz dekodiert wären es 1,6 GB.
        assertEquals(128, MediaFiles.thumbSample(20_000, 20_000))
        // Extrem schmal hilft Verkleinern nicht: kein Vorschaubild.
        assertNull(MediaFiles.thumbSample(95, 1_000_000))
        assertNull(MediaFiles.thumbSample(1_000_000, 95))
        assertNull(MediaFiles.thumbSample(-1, -1))
    }
}
