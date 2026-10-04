@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** So kennt ein eigenes Gerät mit Phase 3/4 die Brücke: ohne [Payload.Bridged.quiet]. */
@Serializable
private sealed class PayloadBefore5b {
    @Serializable
    @SerialName("bridged")
    data class Bridged(val from: String, val device: String, @ByteString val inner: ByteArray, val features: Int = 0) : PayloadBefore5b()
}

/** Nachlieferung nach dem Koppeln (Mehrgeräte Phase 5b) auf dem Draht und in der Kopplungsdatei. */
class CatchUpProtocolTest {
    private val before5b = Cbor { ignoreUnknownKeys = true }
    private val anna = "a".repeat(64)

    @Test
    fun aQuietBridgeIsReadByOlderOwnDevicesAsAnOrdinaryOne() {
        val inner = Codec.encodePayload(Payload.Message("m1", 1, text = "Hallo"))
        val quiet = Payload.Bridged(anna, anna, inner, features = 4, quiet = true)
        val bytes = Codec.encodePayload(quiet)
        assertEquals(quiet.copy(inner = inner), (Codec.decodePayload(bytes) as Payload.Bridged).let { it.copy(inner = inner) })
        assertTrue((Codec.decodePayload(bytes) as Payload.Bridged).quiet)
        // Ältere eigene Geräte überlesen das Feld (und benachrichtigen wie bisher).
        val old = before5b.decodeFromByteArray(PayloadBefore5b.serializer(), bytes) as PayloadBefore5b.Bridged
        assertEquals(anna, old.from)
        assertArrayEquals(inner, old.inner)
        // Ohne das Feld: nicht still – dieselben Bytes wie vor Phase 5b.
        val ordinary = Payload.Bridged(anna, anna, inner, 4)
        assertFalse((Codec.decodePayload(Codec.encodePayload(ordinary)) as Payload.Bridged).quiet)
        assertArrayEquals(before5b.encodeToByteArray(PayloadBefore5b.serializer(), PayloadBefore5b.Bridged(anna, anna, inner, 4)), Codec.encodePayload(ordinary))
    }

    @Test
    fun theSnapshotTimeTravelsWithTheAccountSettingsAndOlderFilesReadAsUnknown() {
        val json = AccountBackup.json
        val pending = PairingArchive.PendingSettings(AccountSettings(name = "Anna"), "/data", mapOf("k" to "Pixel"), snapshotAt = 1_234_567L)
        val text = json.encodeToString(PairingArchive.PendingSettings.serializer(), pending)
        assertEquals(1_234_567L, json.decodeFromString(PairingArchive.PendingSettings.serializer(), text).snapshotAt)
        // Kopplungsdatei eines Hauptgeräts vor Phase 5b: unbekannt (0).
        val older = text.replace(",\"snapshotAt\":1234567", "")
        assertFalse(older.contains("snapshotAt"))
        assertEquals(0L, json.decodeFromString(PairingArchive.PendingSettings.serializer(), older).snapshotAt)
    }
}
