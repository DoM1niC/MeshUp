package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.StickerPacks
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.OwnStickerFavorite
import eu.threedns.meshup.mesh.protocol.OwnStickerPack
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import eu.threedns.meshup.mesh.protocol.StickerPackFile
import eu.threedns.meshup.mesh.protocol.StickerPackShare
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah eine Nachricht auf dem Draht vor den Sticker-Paketen aus (Auszug mit gleichen Namen). */
@Serializable
private sealed class PrePackPayload {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val groupId: String? = null, val text: String? = null, val replyTo: String? = null, val forwarded: Boolean = false) : PrePackPayload()
}

/**
 * Sticker-Pakete im Protokoll: [Payload.Message.stickerPack] übersteht die Kodierung, ältere Versionen sehen nur den Hinweis im
 * Text, Nachrichten ohne Paket bleiben Byte für Byte gleich; der Abgleich der eigenen Sammlung ([Payload.OwnStickers]) gilt nur
 * zwischen eigenen Geräten; ein kleines Paket passt in einen Umschlag, ein großes nicht (dann P2P-Datei).
 */
class StickerPackProtocolTest {
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private fun webp(seed: Int, size: Int): ByteArray {
        val b = ByteArray(size)
        "RIFF".toByteArray().copyInto(b, 0)
        "WEBPVP8X".toByteArray().copyInto(b, 8)
        b[20] = 0x10
        val r = java.util.Random(seed.toLong())
        for (i in 30 until b.size) b[i] = r.nextInt(256).toByte()
        return b
    }

    private fun packFile(count: Int, size: Int) = StickerPackFile(
        "3f2c1a9e-1111-2222-3333-444455556666", "Katzen", null, count,
        (1..count).map { webp(it, size).let { b -> StickerPacks.pack(Stickers.idOf(b), Stickers.MIME_WEBP, b, null, "😺") } },
    )

    private val offer = FileOffer(ByteArray(16) { it.toByte() }, "Katzen.stickers", StickerPacks.MIME, 4_000_000, 256 * 1024, ByteArray(32), ByteArray(64))

    @Test
    fun packMessageRoundTrips() {
        val data = StickerPacks.encode(packFile(2, 500))
        val msg = Payload.Message(id = "m1", sentAt = 7, text = "Sticker-Paket „Katzen“ mit 2 Stickern", stickerPack = StickerPackShare(data, offer))
        val back = Codec.decodePayload(Codec.encodePayload(msg)) as Payload.Message
        assertArrayEquals(data, back.stickerPack!!.data)
        assertEquals(StickerPacks.MIME, back.stickerPack!!.file!!.mime)
        assertArrayEquals(offer.fileId, back.stickerPack!!.file!!.fileId)
        assertEquals("Katzen", StickerPacks.decode(back.stickerPack!!.data)!!.name)
        // Die Paketdatei steckt als Byte-String im Umschlag: kaum größer als die Sticker selbst.
        assertTrue(Codec.encodePayload(msg).size < data.size + 1000)
    }

    @Test
    fun olderVersionsSeeOnlyTheHint() {
        val text = "Sticker-Paket „Katzen“ mit 2 Stickern – zum Hinzufügen MeshUp aktualisieren"
        val msg = Payload.Message(id = "m1", sentAt = 7, text = text, replyTo = "r1", stickerPack = StickerPackShare(StickerPacks.encode(packFile(2, 400))))
        val old = oldCbor.decodeFromByteArray(PrePackPayload.serializer(), Codec.encodePayload(msg)) as PrePackPayload.Message
        assertEquals(text, old.text)
        assertEquals("r1", old.replyTo)
    }

    @Test
    fun withoutPackTheBytesStayTheSame() {
        val plain = Payload.Message(id = "t1", sentAt = 1, text = "Hallo")
        val old = PrePackPayload.Message(id = "t1", sentAt = 1, text = "Hallo")
        assertArrayEquals(oldCbor.encodeToByteArray(PrePackPayload.serializer(), old), Codec.encodePayload(plain))
        assertNull((Codec.decodePayload(oldCbor.encodeToByteArray(PrePackPayload.serializer(), old)) as Payload.Message).stickerPack)
    }

    @Test
    fun smallPacksTravelInTheEnvelopeLargeOnesAsFile() {
        fun probe(count: Int) = Payload.Message(
            id = "3f1c2a9e-0000-4000-8000-000000000001",
            sentAt = 1_790_000_000_000,
            groupId = "3f1c2a9e-0000-4000-8000-0000000000ff",
            text = "Sticker-Paket „Katzen“ mit $count Stickern – zum Hinzufügen MeshUp aktualisieren",
            expiresInMs = 7 * 24 * 3600_000L,
            stickerPack = StickerPackShare(StickerPacks.encode(packFile(count, 60 * 1024))),
        )
        // Eigene Sticker sind WebP ≤ 100 KiB, meist deutlich kleiner: ein Dutzend mit je 60 KiB passt …
        assertTrue(PayloadBudget.fits(probe(12)))
        // … zwei Dutzend nicht mehr – dann geht das Paket als Datei, die Nachricht trägt die Vorschau.
        assertFalse(PayloadBudget.fits(probe(24)))
    }

    @Test
    fun ownStickersRoundTripAndStayBetweenOwnDevices() {
        val sticker = webp(1, 900).let { StickerPacks.pack(Stickers.idOf(it), Stickers.MIME_WEBP, it, null, "😺") }
        val p = Payload.OwnStickers(
            packs = listOf(
                OwnStickerPack("p1", at = 10, name = "Katzen", nameAt = 11, items = listOf(sticker.id), itemsAt = 12, createdAt = 5),
                OwnStickerPack("p2", at = 20, deleted = true),
            ),
            order = listOf("p1"),
            orderAt = 13,
            favorites = listOf(OwnStickerFavorite(sticker.id, 14, true)),
            stickers = listOf(sticker),
            want = listOf("b".repeat(64)),
            merge = true,
            reply = true,
        )
        val back = Codec.decodePayload(Codec.encodePayload(p)) as Payload.OwnStickers
        assertEquals(p.packs, back.packs)
        assertEquals(p.order, back.order)
        assertEquals(13, back.orderAt)
        assertEquals(p.favorites, back.favorites)
        assertEquals(p.want, back.want)
        assertTrue(back.merge && back.reply)
        assertArrayEquals(sticker.data, back.stickers.single().data)
        assertNotNull(StickerPacks.unpack(back.stickers.single()))
        // Unverändertes bleibt weg: ohne Reihenfolge null.
        assertNull((Codec.decodePayload(Codec.encodePayload(Payload.OwnStickers())) as Payload.OwnStickers).order)
        assertTrue(DeviceRouting.ownOnly(p))
        assertFalse(DeviceRouting.bridgeable(p))
        assertFalse(DeviceRouting.relayable(p))
    }
}
