package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.StickerData
import eu.threedns.meshup.mesh.protocol.StickerPackFile
import eu.threedns.meshup.mesh.protocol.StickerPackShare
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sticker-Pakete teilen ([StickerPacks]): Paketdatei lesen und säubern, ein empfangenes Paket annehmen, jeden Sticker beim
 * Hinzufügen prüfen (ID nachgerechnet, Lottie gepackt und begrenzt), Paket-ID beim Empfänger, Aufteilen auf Umschläge.
 */
class StickerPacksTest {
    private fun webp(seed: Int, size: Int = 300): ByteArray {
        val b = ByteArray(size)
        "RIFF".toByteArray().copyInto(b, 0)
        "WEBPVP8X".toByteArray().copyInto(b, 8)
        b[20] = 0x10
        for (i in 30 until b.size) b[i] = (i * 7 + seed).toByte()
        return b
    }

    private val lottie = ("{\"v\":\"5.7.4\",\"fr\":30,\"ip\":0,\"op\":60,\"w\":512,\"h\":512,\"layers\":[" +
        (1..200).joinToString(",") { "{\"ty\":4,\"ind\":$it,\"nm\":\"Ebene $it\"}" } + "]}").toByteArray()

    private fun data(bytes: ByteArray, emoji: String? = null) = StickerPacks.pack(Stickers.idOf(bytes), Stickers.MIME_WEBP, bytes, null, emoji)

    private fun file(count: Int, preview: Boolean = false) =
        StickerPackFile("3f2c1a9e-1111-2222-3333-444455556666", "Katzen", "Anna", count, (1..count).map { data(webp(it)) }, preview)

    private fun offer(mime: String = StickerPacks.MIME, size: Long = 2_000_000) =
        FileOffer(ByteArray(16), "Katzen.stickers", mime, size, 256 * 1024, ByteArray(32), ByteArray(32))

    private val texts = object : TextSource {
        override fun get(id: Int, vararg args: Any) = "Sticker-Paket „${args[0]}“"
        override fun plural(id: Int, count: Int, vararg args: Any) = "Sticker-Paket „${args[0]}“ mit ${args[1]} Stickern – zum Hinzufügen MeshUp aktualisieren"
    }

    @Test
    fun packFileRoundTripsAndIsCleaned() {
        val f = file(3).copy(name = "  Katzen  ", publisher = "  ")
        val back = StickerPacks.decode(StickerPacks.encode(f))!!
        assertEquals("Katzen", back.name)
        assertNull(back.publisher)
        assertEquals(3, back.count)
        assertEquals(3, back.stickers.size)
        assertArrayEquals(f.stickers[1].data, back.stickers[1].data)
        // Ein ganzes Paket zählt genau seine Sticker – was der Absender als Zahl angibt, zählt nicht.
        assertEquals(3, StickerPacks.decode(StickerPacks.encode(file(3).copy(count = 99)))!!.count)
    }

    @Test
    fun unusablePackFilesAreRejected() {
        assertNull(StickerPacks.decode(null))
        assertNull(StickerPacks.decode("kein Paket".toByteArray()))
        assertNull("ohne Namen", StickerPacks.decode(StickerPacks.encode(file(2).copy(name = "   "))))
        assertNull("ohne Sticker", StickerPacks.decode(StickerPacks.encode(file(0))))
        assertNull("ungültige ID", StickerPacks.decode(StickerPacks.encode(file(1).copy(id = "../x"))))
        assertNull("zu viele", StickerPacks.decode(StickerPacks.encode(file(Stickers.MAX_PER_PACK + 1))))
        // Vorschau: höchstens PREVIEW_COUNT Bilder, die Zahl nennt das ganze Paket.
        val preview = file(StickerPacks.PREVIEW_COUNT, preview = true).copy(count = 40)
        assertEquals(40, StickerPacks.decode(StickerPacks.encode(preview))!!.count)
        assertNull(StickerPacks.decode(StickerPacks.encode(file(StickerPacks.PREVIEW_COUNT + 1, preview = true).copy(count = 40))))
        assertNull(StickerPacks.decode(StickerPacks.encode(preview.copy(count = Stickers.MAX_PER_PACK + 1))))
    }

    @Test
    fun aSharedPackIsAcceptedOnlyWhenItFits() {
        val full = StickerPacks.encode(file(3))
        val inline = StickerPacks.accept(StickerPackShare(full))!!
        assertNull(inline.offer)
        assertEquals("Katzen", inline.file.name)
        val preview = StickerPacks.encode(file(2, preview = true).copy(count = 30))
        assertNotNull("Vorschau mit Datei", StickerPacks.accept(StickerPackShare(preview, offer())))
        assertNull("Vorschau ohne Datei", StickerPacks.accept(StickerPackShare(preview)))
        assertNull("falscher Typ", StickerPacks.accept(StickerPackShare(preview, offer(mime = "video/mp4"))))
        assertNull("zu groß", StickerPacks.accept(StickerPackShare(preview, offer(size = StickerPacks.MAX_FILE_BYTES + 1L))))
        assertNull(StickerPacks.accept(StickerPackShare("x".toByteArray())))
        assertNull(StickerPacks.accept(null))
    }

    @Test
    fun everyStickerIsCheckedWhenAdded() {
        val bytes = webp(1)
        val ok = StickerPacks.unpack(data(bytes, emoji = " 😺 "))!!
        assertEquals(Stickers.idOf(bytes), ok.id)
        assertEquals(Stickers.MIME_WEBP, ok.mime)
        assertEquals("😺", ok.emoji)
        // Die ID muss zum Medium passen (sonst könnte ein Paket einen fremden Sticker „überschreiben“).
        assertNull(StickerPacks.unpack(StickerData("a".repeat(64), Stickers.MIME_WEBP, bytes)))
        assertNull("kein Bild", StickerPacks.unpack(data("hallo".toByteArray())))
        assertNull("zu groß", StickerPacks.unpack(data(webp(2, Stickers.MAX_RECEIVED_IMAGE_BYTES + 1))))
    }

    @Test
    fun lottieTravelsPackedAndIsLimited() {
        val still = webp(9)
        val packed = StickerPacks.pack(Stickers.idOf(lottie), Stickers.MIME_LOTTIE, lottie, still, "🐘")
        assertTrue(packed.deflated)
        assertTrue("gepackt deutlich kleiner", packed.data.size * 3 < lottie.size)
        val back = StickerPacks.unpack(packed)!!
        assertArrayEquals(lottie, back.bytes)
        assertEquals(Stickers.MIME_LOTTIE, back.mime)
        assertArrayEquals(still, back.still)
        // Bilder gehen, wie sie sind (ohne Standbild).
        val image = StickerPacks.pack(Stickers.idOf(still), Stickers.MIME_WEBP, still, still, null)
        assertFalse(image.deflated)
        assertNull(image.still)
        // Entpackt größer als erlaubt bzw. kaputt: weg.
        val bomb = StickerPacks.deflate(ByteArray(Stickers.MAX_LOTTIE_BYTES + 10) { '{'.code.toByte() })
        assertNull(StickerPacks.unpack(StickerData("a".repeat(64), Stickers.MIME_LOTTIE, bomb, deflated = true)))
        assertNull(StickerPacks.inflate("kein deflate".toByteArray(), 1000))
        assertNull(StickerPacks.inflate(StickerPacks.deflate(ByteArray(5000)), 4000))
    }

    @Test
    fun localIdDependsOnSenderAndPack() {
        val a = StickerPacks.localId("aa".repeat(32), "p1")
        assertEquals(a, StickerPacks.localId("aa".repeat(32), "p1"))
        assertNotEquals(a, StickerPacks.localId("bb".repeat(32), "p1"))
        assertNotEquals(a, StickerPacks.localId("aa".repeat(32), "p2"))
        assertNotEquals("p1", a)
        assertTrue(StickerPacks.validPackId(a))
    }

    @Test
    fun stickersAreSplitIntoEnvelopes() {
        val items = listOf(100, 200, 300, 900, 150).mapIndexed { i, n -> data(webp(i, n)) }
        val chunks = StickerPacks.chunks(items, 700)
        // 900 passt allein nicht und fällt weg; sonst in Reihenfolge, je höchstens 700 Byte (mit Zuschlag je Sticker).
        assertEquals(listOf(listOf(100, 200), listOf(300), listOf(150)), chunks.map { c -> c.map { it.data.size } })
        assertTrue(StickerPacks.chunks(emptyList(), 600).isEmpty())
    }

    @Test
    fun textsAndFileNames() {
        assertEquals("Sticker-Paket „Katzen“", StickerPacks.label("Katzen", texts))
        assertEquals("Sticker-Paket „Katzen“ mit 12 Stickern – zum Hinzufügen MeshUp aktualisieren", StickerPacks.fallbackText("Katzen", 12, texts))
        assertEquals("Katzen_Hunde.stickers", StickerPacks.fileName("Katzen/Hunde"))
        assertEquals("Sticker.stickers", StickerPacks.fileName("  "))
    }
}
