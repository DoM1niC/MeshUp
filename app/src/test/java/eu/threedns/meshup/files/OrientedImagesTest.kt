package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * Die Orientierungs-Matrizen gegen die EXIF-Norm (TIFF 6.0, Tag 274) und gegen echte Testbilder. Die Bilder unter
 * resources/orientation sind aufrecht 48 × 64 (oben links rot, oben rechts grün, unten links blau, unten rechts gelb),
 * je Orientierung 1–8 so abgelegt, dass erst die Orientierung sie wieder aufrichtet (erzeugt mit Pillow). ImageIO
 * liest nur die gespeicherten Pixel – gedreht wird hier allein mit den Matrizen aus [ImageOrientation].
 */
class OrientedImagesTest {
    /** Wohin ein gespeicherter Pixel (x, y) nach der Matrix wandert (doppelte Koordinaten um die Bildmitte). */
    private fun ImageOrientation.mapPixel(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int> {
        val cx = 2 * x + 1 - w
        val cy = 2 * y + 1 - h
        val (ow, oh) = orientedSize(w, h)
        return (a * cx + b * cy + ow - 1) / 2 to (c * cx + d * cy + oh - 1) / 2
    }

    /**
     * Die Norm in Worten: „Die 0. Zeile ist visuell …, die 0. Spalte ist visuell …“ – als Abbildung gespeichert
     * (x, y) → angezeigt, unabhängig von den Matrizen aufgeschrieben.
     */
    private val spec: Map<Int, (x: Int, y: Int, w: Int, h: Int) -> Pair<Int, Int>> = mapOf(
        1 to { x, y, _, _ -> x to y },                 // Zeile 0 oben, Spalte 0 links
        2 to { x, y, w, _ -> (w - 1 - x) to y },       // Zeile 0 oben, Spalte 0 rechts
        3 to { x, y, w, h -> (w - 1 - x) to (h - 1 - y) }, // Zeile 0 unten, Spalte 0 rechts
        4 to { x, y, _, h -> x to (h - 1 - y) },       // Zeile 0 unten, Spalte 0 links
        5 to { x, y, _, _ -> y to x },                 // Zeile 0 links, Spalte 0 oben
        6 to { x, y, _, h -> (h - 1 - y) to x },       // Zeile 0 rechts, Spalte 0 oben
        7 to { x, y, w, h -> (h - 1 - y) to (w - 1 - x) }, // Zeile 0 rechts, Spalte 0 unten
        8 to { x, y, w, _ -> y to (w - 1 - x) },       // Zeile 0 links, Spalte 0 unten
    )

    @Test
    fun matricesFollowTheExifSpecForAllEightValues() {
        for (exif in 1..8) {
            val o = ImageOrientation.of(exif)
            assertEquals(exif, o.exif)
            // Nicht quadratisch und ungerade, damit Vertauschungen und Rundung auffallen.
            val w = 5
            val h = 3
            val seen = HashSet<Pair<Int, Int>>()
            for (y in 0 until h) for (x in 0 until w) {
                val got = o.mapPixel(x, y, w, h)
                assertEquals("Orientierung $exif, Pixel ($x, $y)", spec.getValue(exif)(x, y, w, h), got)
                seen += got
            }
            assertEquals("Orientierung $exif trifft jeden Pixel genau einmal", w * h, seen.size)
        }
    }

    @Test
    fun orientedSizeSwapsOnlyForRotationsAndDiagonals() {
        for (exif in 1..4) assertEquals(4000 to 3000, ImageOrientation.of(exif).orientedSize(4000, 3000))
        for (exif in 5..8) assertEquals(3000 to 4000, ImageOrientation.of(exif).orientedSize(4000, 3000))
        assertFalse(ImageOrientation.NORMAL.swapsSides)
        assertTrue(ImageOrientation.ROTATE_90.swapsSides)
    }

    @Test
    fun unknownOrMissingOrientationCountsAsNormal() {
        // 0 = „undefiniert“ – so schrieb ExifInterface es bisher in neu kodierte Fotos.
        for (exif in listOf(0, -1, 9, 65535)) assertEquals(ImageOrientation.NORMAL, ImageOrientation.of(exif))
    }

    @Test
    fun matrixValuesAreTheAffineFormForAndroid() {
        // android.graphics.Matrix: [scaleX, skewX, transX, skewY, scaleY, transY, persp0, persp1, persp2]
        assertEquals(listOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), ImageOrientation.ROTATE_90.matrixValues().toList())
        assertEquals(listOf(-1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), ImageOrientation.FLIP_HORIZONTAL.matrixValues().toList())
        for (o in ImageOrientation.entries) {
            val det = o.a * o.d - o.b * o.c
            assertTrue("${o.name}: Drehung oder Spiegelung, keine Verzerrung", det == 1 || det == -1)
        }
    }

    @Test
    fun mirroredOrientationsAreFlipPlusRotation() {
        // Norm: 5 = waagrecht spiegeln + 270° im Uhrzeigersinn, 7 = waagrecht spiegeln + 90° im Uhrzeigersinn.
        assertEquals(ImageOrientation.TRANSPOSE, ImageOrientation.FLIP_HORIZONTAL.then(ImageOrientation.ROTATE_270))
        assertEquals(ImageOrientation.TRANSVERSE, ImageOrientation.FLIP_HORIZONTAL.then(ImageOrientation.ROTATE_90))
        assertEquals(ImageOrientation.ROTATE_180, ImageOrientation.ROTATE_90.then(ImageOrientation.ROTATE_90))
        for (o in ImageOrientation.entries) {
            assertTrue("${o.name} lässt sich umkehren", ImageOrientation.entries.any { o.then(it) == ImageOrientation.NORMAL })
        }
    }

    @Test
    fun testImagesStandUprightAfterTheirOrientation() {
        for (exif in 1..8) {
            val stored = ImageIO.read(javaClass.classLoader!!.getResource("orientation/jpeg_exif$exif.jpg")!!)
            val shown = display(stored, ImageOrientation.of(exif))
            assertEquals("Orientierung $exif: Breite", 48, shown.width)
            assertEquals("Orientierung $exif: Höhe", 64, shown.height)
            assertEquals("Orientierung $exif: oben links", 'R', shown.corner(0, 0))
            assertEquals("Orientierung $exif: oben rechts", 'G', shown.corner(1, 0))
            assertEquals("Orientierung $exif: unten links", 'B', shown.corner(0, 1))
            assertEquals("Orientierung $exif: unten rechts", 'Y', shown.corner(1, 1))
        }
    }

    @Test
    fun withoutOrientationTheStoredPixelsLieSideways() {
        // Gegenprobe: so sah es aus, solange BitmapFactory die Orientierung überging – Hochformat quer.
        val stored = ImageIO.read(javaClass.classLoader!!.getResource("orientation/jpeg_exif6.jpg")!!)
        assertEquals(64, stored.width)
        assertEquals(48, stored.height)
        // 90° gegen den Uhrzeigersinn abgelegt: Grün (eigentlich oben rechts) steht oben links, Rot unten links.
        val raw = display(stored, ImageOrientation.NORMAL)
        assertEquals('G', raw.corner(0, 0))
        assertEquals('R', raw.corner(0, 1))
    }

    @Test
    fun sampleSizeKeepsTheLongSideAtLeastTheTarget() {
        assertEquals(2, OrientedImages.sampleSize(4000, 3000, 1600))
        assertEquals(1, OrientedImages.sampleSize(600, 800, 480))
        assertEquals(8, OrientedImages.sampleSize(100, 8000, 1000))
        assertEquals(1, OrientedImages.sampleSize(4000, 3000, 0))
        for (target in listOf(160, 480, 900, 2048)) {
            val s = OrientedImages.sampleSize(4032, 3024, target)
            assertTrue(4032 / s >= target)
            assertTrue(4032 / (s * 2) < target)
        }
    }

    @Test
    fun imagesWithImpossibleDimensionsAreNotUnpacked() {
        assertTrue(OrientedImages.decodable(16320, 12240, "image/jpeg"))
        assertTrue(OrientedImages.decodable(16320, 12240, "image/heic"))
        assertFalse(OrientedImages.decodable(65500, 65500, "image/jpeg"))
        assertTrue(OrientedImages.decodable(1440, 30000, "image/png"))
        assertFalse(OrientedImages.decodable(12000, 12000, "image/gif"))
        assertFalse(OrientedImages.decodable(12000, 12000, null))
        // Das Produkt läuft als Int über.
        assertFalse(OrientedImages.decodable(65536, 65536, "image/png"))
    }

    @Test
    fun fitInsideKeepsAspectAndNeverEnlarges() {
        assertEquals(1200 to 1600, OrientedImages.fitInside(3000, 4000, 1600))
        assertEquals(480 to 360, OrientedImages.fitInside(4000, 3000, 480))
        assertEquals(600 to 800, OrientedImages.fitInside(600, 800, 1080))
        assertEquals(100 to 1, OrientedImages.fitInside(10_000, 3, 100))
        assertEquals(4000 to 3000, OrientedImages.fitInside(4000, 3000, 0))
    }

    @Test
    fun fitOutsideKeepsShorterSideForSquareThumbnails() {
        // Bildschirmfoto hoch: die kürzere Seite (Breite) wird 270, die Höhe folgt.
        assertEquals(270 to 600, OrientedImages.fitOutside(1080, 2400, 270))
        // Quer: die Höhe ist die kürzere.
        assertEquals(600 to 270, OrientedImages.fitOutside(2400, 1080, 270))
        assertEquals(300 to 300, OrientedImages.fitOutside(1000, 1000, 300))
        // Schon klein genug: nie vergrößern.
        assertEquals(200 to 500, OrientedImages.fitOutside(200, 500, 270))
        assertEquals(4000 to 3000, OrientedImages.fitOutside(4000, 3000, 0))
        // Extrem schmal: mindestens 1 px, die kürzere Seite bleibt.
        assertEquals(100 to 333_333, OrientedImages.fitOutside(300, 1_000_000, 100))
    }

    @Test
    fun coverSizeFillsTheBubbleExactly() {
        // Foto 1600 × 1200 in einer 825 px breiten Blase (Seitenverhältnis des Fotos): genau 825 breit statt 1600 (Zweierpotenz).
        assertEquals(825 to 619, OrientedImages.coverSize(1600, 1200, 825, minRatio = 0.6f, maxRatio = 1.9f))
        // Hochformat 3 : 4 – die Blase wird höher als breit, die Breite bestimmt.
        assertEquals(825 to 1100, OrientedImages.coverSize(3000, 4000, 825, minRatio = 0.6f, maxRatio = 1.9f))
        // Panorama 4 : 1 – die Blase hat höchstens 1,9 : 1, das Bild füllt die Höhe und wird seitlich beschnitten.
        val (w, h) = OrientedImages.coverSize(8000, 2000, 950, minRatio = 0.6f, maxRatio = 1.9f)!!
        assertEquals(500, h)
        assertEquals(2000, w)
        // Feste Rahmenhöhe (Seitenverhältnis aus der Nachricht): beide Seiten gedeckt.
        val (cw, ch) = OrientedImages.coverSize(1000, 1000, 400, boxHeight = 600)!!
        assertTrue(cw >= 400 && ch >= 600)
        // Kleiner als der Rahmen: nie vergrößern; ohne Angaben nichts.
        assertNull(OrientedImages.coverSize(640, 480, 825))
        assertNull(OrientedImages.coverSize(0, 480, 825))
    }

    private class Pixels(val width: Int, val height: Int, val argb: IntArray) {
        /** Farbe der Ecke ([cx], [cy] je 0 oder 1), etwas nach innen versetzt. */
        fun corner(cx: Int, cy: Int): Char {
            val x = if (cx == 0) 2 else width - 3
            val y = if (cy == 0) 2 else height - 3
            val c = argb[y * width + x]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            return when {
                r > 180 && g < 100 && b < 100 -> 'R'
                g > 120 && r < 100 && b < 130 -> 'G'
                b > 150 && r < 100 && g < 140 -> 'B'
                r > 190 && g > 150 && b < 100 -> 'Y'
                else -> '?'
            }
        }
    }

    private fun display(stored: BufferedImage, o: ImageOrientation): Pixels {
        val (w, h) = o.orientedSize(stored.width, stored.height)
        val out = IntArray(w * h)
        for (y in 0 until stored.height) for (x in 0 until stored.width) {
            val (nx, ny) = o.mapPixel(x, y, stored.width, stored.height)
            out[ny * w + nx] = stored.getRGB(x, y)
        }
        return Pixels(w, h, out)
    }
}
