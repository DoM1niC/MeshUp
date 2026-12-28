package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * Drehung (irot) und Spiegelung (imir) aus HEIF-Containern: echte Dateien von heif-enc (libheif, 48 × 64 aufrecht,
 * unter resources/orientation) und von Hand gebaute Boxen für Reihenfolge, Grenzfälle und kaputte Daten.
 */
class HeifTransformsTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("orientation/$name")!!.use { HeifTransforms.read(it) }

    @Test
    fun readsRotationAndMirroringFromLibheifFiles() {
        // heif-enc --rotate-cw 90: Anzeige 90° im Uhrzeigersinn (irot 270° gegen den Uhrzeigersinn).
        assertEquals(HeifTransforms.Transform(ImageOrientation.ROTATE_90, mirrored = false), resource("heic_irot.heic"))
        // heif-enc --flip-h: imir links↔rechts.
        assertEquals(HeifTransforms.Transform(ImageOrientation.FLIP_HORIZONTAL, mirrored = true), resource("heic_imir.heic"))
        // Erst drehen, dann spiegeln – zusammen die Spiegelung an der Hauptdiagonale (EXIF 5).
        assertEquals(HeifTransforms.Transform(ImageOrientation.TRANSPOSE, mirrored = true), resource("heic_irot_imir.heic"))
        assertEquals(HeifTransforms.Transform(ImageOrientation.NORMAL, mirrored = false), resource("heic_upright.heic"))
    }

    @Test
    fun motionPhotoWithVideoBoxBehindKeepsItsRotation() {
        // Wie Samsung: hinter mdat hängt eine mpvd-Box mit dem Video.
        assertEquals(HeifTransforms.Transform(ImageOrientation.ROTATE_90, mirrored = false), resource("motion_heic.heic"))
    }

    @Test
    fun otherFormatsAreNotHeif() {
        assertNull(resource("jpeg_exif6.jpg"))
        assertNull(HeifTransforms.read(ByteArrayInputStream(ByteArray(0))))
        assertNull(HeifTransforms.read(ByteArrayInputStream("\u0089PNG\r\n\u001a\n".toByteArray(Charsets.ISO_8859_1))))
    }

    @Test
    fun transformsApplyInAssociationOrder() {
        val irot90ccw = box("irot", byteArrayOf(1))
        val imirTopBottom = box("imir", byteArrayOf(0))
        // irot, dann imir: (90° gegen den Uhrzeigersinn, dann oben↔unten) = Hauptdiagonale.
        assertEquals(
            HeifTransforms.Transform(ImageOrientation.TRANSPOSE, mirrored = true),
            read(heif(primary = 1, properties = listOf(irot90ccw, imirTopBottom), associations = mapOf(1 to listOf(1, 2)))),
        )
        // Umgekehrt zugeordnet: Nebendiagonale.
        assertEquals(
            HeifTransforms.Transform(ImageOrientation.TRANSVERSE, mirrored = true),
            read(heif(primary = 1, properties = listOf(irot90ccw, imirTopBottom), associations = mapOf(1 to listOf(2, 1)))),
        )
    }

    @Test
    fun onlyThePrimaryItemCounts() {
        // Element 2 (z. B. das Vorschaubild) hat eine eigene Drehung; das Hauptbild 1 ist aufrecht.
        val transform = read(
            heif(
                primary = 1,
                properties = listOf(box("ispe", ByteArray(12)), box("irot", byteArrayOf(2))),
                associations = mapOf(1 to listOf(1), 2 to listOf(1, 2)),
            ),
        )
        assertEquals(HeifTransforms.Transform(ImageOrientation.NORMAL, mirrored = false), transform)
    }

    @Test
    fun wideIndicesAndLongItemIds() {
        // ipma Version 1 (32-Bit-Element-IDs) mit Flag 1 (15-Bit-Indizes, oberstes Bit = „essentiell“).
        val transform = read(
            heif(
                primary = 70_000,
                properties = listOf(box("irot", byteArrayOf(3))),
                associations = mapOf(70_000 to listOf(0x8001)),
                ipmaVersion = 1,
                wideIndex = true,
            ),
        )
        assertEquals(HeifTransforms.Transform(ImageOrientation.ROTATE_90, mirrored = false), transform)
    }

    @Test
    fun brokenOrTruncatedContainersGiveNull() {
        val good = heif(primary = 1, properties = listOf(box("irot", byteArrayOf(1))), associations = mapOf(1 to listOf(1)))
        assertEquals(HeifTransforms.Transform(ImageOrientation.ROTATE_270, mirrored = false), read(good))
        // ftyp ist 24 Bytes lang, danach beginnt meta (Größe in den ersten vier Bytes).
        val metaEnd = 24 + ByteBuffer.wrap(good).getInt(24)
        for (cut in listOf(4, 12, 30, metaEnd - 2)) assertNull("abgeschnitten bei $cut", read(good.copyOf(cut)))
        // Index zeigt hinter die Eigenschaften: wird übergangen, kein Absturz.
        assertEquals(
            HeifTransforms.Transform(ImageOrientation.NORMAL, mirrored = false),
            read(heif(primary = 1, properties = listOf(box("irot", byteArrayOf(1))), associations = mapOf(1 to listOf(5)))),
        )
        // iprp behauptet, größer als meta zu sein: nicht lesbar.
        assertNull(read(heif(primary = 1, properties = listOf(box("irot", byteArrayOf(1))), associations = mapOf(1 to listOf(1)), lyingIprp = true)))
    }

    /** Eine 64-Bit-Größe nahe Long.MAX_VALUE liefe beim Addieren über und führte zum Anfang zurück – ohne Ende. */
    @Test(timeout = 20_000)
    fun hugeBoxSizesNeverJumpBackwards() {
        // Hinter einer 16 Bytes langen Box: genau an deren Anfang zurück (1 + 15 Bytes).
        val back = ByteBuffer.allocate(16).putInt(1).put("free".toByteArray()).putLong(Long.MAX_VALUE - 15).array()
        val loop = box("free", ByteArray(8)) + back
        val ftyp = box("ftyp", "heic".toByteArray() + ByteArray(4) + "mif1heic".toByteArray())
        assertNull(read(ftyp + fullBox("meta", 0, 0, loop)))
        // Dasselbe unter den Eigenschaften, wo jede Runde einen Eintrag mehr merkte.
        assertNull(read(ftyp + fullBox("meta", 0, 0, box("iprp", box("ipco", loop)))))
    }

    private fun read(bytes: ByteArray) = HeifTransforms.read(ByteArrayInputStream(bytes))

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(8 + payload.size)
            writeBytes(type)
            write(payload)
        }
        return out.toByteArray()
    }

    private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray =
        box(type, byteArrayOf(version.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()) + payload)

    private fun heif(
        primary: Int,
        properties: List<ByteArray>,
        associations: Map<Int, List<Int>>,
        ipmaVersion: Int = 0,
        wideIndex: Boolean = false,
        lyingIprp: Boolean = false,
    ): ByteArray {
        val pitm = fullBox("pitm", if (primary > 0xFFFF) 1 else 0, 0, if (primary > 0xFFFF) int32(primary) else int16(primary))
        val ipco = box("ipco", properties.fold(ByteArray(0)) { acc, p -> acc + p })
        val entries = ByteArrayOutputStream()
        DataOutputStream(entries).apply {
            writeInt(associations.size)
            for ((item, indices) in associations) {
                if (ipmaVersion < 1) writeShort(item) else writeInt(item)
                writeByte(indices.size)
                indices.forEach { if (wideIndex) writeShort(it) else writeByte(it) }
            }
        }
        val ipma = fullBox("ipma", ipmaVersion, if (wideIndex) 1 else 0, entries.toByteArray())
        val iprp = box("iprp", ipco + ipma).also { if (lyingIprp) it[0] = 0x7F }
        val meta = fullBox("meta", 0, 0, fullBox("hdlr", 0, 0, ByteArray(20)) + pitm + iprp)
        val ftyp = box("ftyp", "heic".toByteArray() + ByteArray(4) + "mif1heic".toByteArray())
        return ftyp + meta + box("mdat", ByteArray(16))
    }

    private fun int16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun int32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
}
