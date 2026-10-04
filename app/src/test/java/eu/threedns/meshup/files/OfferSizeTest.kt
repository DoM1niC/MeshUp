package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Test

/** Maße im Datei-Angebot: echte Maße statt der des Vorschaubilds (an die Bridge und damit an WhatsApp). */
class OfferSizeTest {
    @Test
    fun originalPhotoCarriesItsRealSizeNotTheThumbnails() {
        // Der Fall aus WhatsApp: 640×420 als „Original“, Vorschaubild 480×315 – angekommen war 480×315.
        assertEquals(640 to 420, OfferSize.of(video = null, image = 640 to 420, thumb = 480 to 315))
        // Groß: Vorschaubild höchstens 480 an der längeren Seite, das Angebot nennt das Foto selbst.
        assertEquals(4032 to 3024, OfferSize.of(null, 4032 to 3024, 480 to 360))
        // Kleiner als das Vorschaubild-Maß: beide gleich.
        assertEquals(64 to 48, OfferSize.of(null, 64 to 48, 64 to 48))
    }

    @Test
    fun portraitStaysPortraitLikeTheThumbnail() {
        // Kopf ohne Drehung gelesen (Seiten vertauscht), das Vorschaubild ist richtig gedreht: wie das Vorschaubild.
        assertEquals(3024 to 4032, OfferSize.of(null, 4032 to 3024, 360 to 480))
        assertEquals(3024 to 4032, OfferSize.of(null, 3024 to 4032, 360 to 480))
        // Quadratisch hier oder dort: nichts zu drehen.
        assertEquals(1000 to 1000, OfferSize.of(null, 1000 to 1000, 480 to 470))
        assertEquals(1200 to 800, OfferSize.of(null, 1200 to 800, 480 to 480))
    }

    @Test
    fun videosKeepTheVideoSize() {
        assertEquals(1920 to 1080, OfferSize.of(1920 to 1080, null, 480 to 270))
        assertEquals(1080 to 1920, OfferSize.of(1080 to 1920, 999 to 999, 270 to 480))
    }

    @Test
    fun withoutRealSizeTheThumbnailOrNothing() {
        // Kopf nicht lesbar (etwa ein Format, das nur das Vorschaubild kann): wie bisher das Vorschaubild.
        assertEquals(480 to 315, OfferSize.of(null, null, 480 to 315))
        assertEquals(480 to 315, OfferSize.of(0 to 0, 0 to 0, 480 to 315))
        // Musik-Cover meldet 0×0, Dokumente haben gar nichts.
        assertEquals(0 to 0, OfferSize.of(null, null, 0 to 0))
        assertEquals(0 to 0, OfferSize.of(null, null, null))
        // Nur der Kopf, ohne Vorschaubild („Einmal ansehen“ hat keins): die echten Maße.
        assertEquals(640 to 420, OfferSize.of(null, 640 to 420, null))
        assertEquals(640 to 420, OfferSize.of(null, 640 to 420, -1 to 5))
    }
}
