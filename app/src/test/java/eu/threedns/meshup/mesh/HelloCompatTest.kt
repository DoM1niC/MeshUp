@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah das Hello vor den Mehrgeräten aus (gleiche Namen auf dem Draht). */
@Serializable
private data class OldHello(
    val name: String,
    val about: String = "",
    val avatarHash: ByteArray? = null,
    val bannerHash: ByteArray? = null,
    val relay: Boolean = true,
    val protocol: Int = 1,
    val aboutHidden: Boolean = false,
)

/** Hello mit Geräteliste und Fähigkeiten – ältere Versionen müssen es weiter lesen, neue das alte. */
class HelloCompatTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    @Test
    fun withoutDeviceListTheHelloIsByteForByteTheOldOne() {
        // Standardwerte schreibt CBOR nicht: Ohne Liste und Fähigkeiten ändert sich auf dem Draht nichts.
        val hash = ByteArray(32) { it.toByte() }
        val new = Codec.cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Anna", about = "hi", avatarHash = hash, relay = false))
        val old = oldCbor.encodeToByteArray(OldHello.serializer(), OldHello(name = "Anna", about = "hi", avatarHash = hash, relay = false))
        assertArrayEquals(old, new)
    }

    @Test
    fun olderVersionsIgnoreTheNewFields() {
        val hello = Hello(name = "Ben", aboutHidden = true, devices = 7, features = Hello.FEATURE_DEVICE_LISTS)
        val old = oldCbor.decodeFromByteArray(OldHello.serializer(), Codec.cbor.encodeToByteArray(Hello.serializer(), hello))
        assertEquals("Ben", old.name)
        assertTrue(old.aboutHidden)
        assertTrue(old.relay)
        assertEquals(Hello.PROTOCOL_VERSION, old.protocol)
    }

    @Test
    fun newVersionReadsTheOldHello() {
        val bytes = oldCbor.encodeToByteArray(OldHello.serializer(), OldHello(name = "Carla", relay = false))
        val hello = Codec.cbor.decodeFromByteArray(Hello.serializer(), bytes)
        assertEquals("Carla", hello.name)
        assertFalse(hello.relay)
        assertEquals(0L, hello.devices)
        assertEquals(0, hello.features)
        assertFalse(hello.supports(Hello.FEATURE_DEVICE_LISTS))
    }

    @Test
    fun accountOfASecondaryIsReadByNewAndSkippedByOlderVersions() {
        val account = ByteArray(32) { (it + 1).toByte() }
        val hello = Hello(name = "Eva", devices = 2, features = Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE, account = account)
        val bytes = Codec.cbor.encodeToByteArray(Hello.serializer(), hello)
        val old = oldCbor.decodeFromByteArray(OldHello.serializer(), bytes)
        assertEquals("Eva", old.name)
        val back = Codec.cbor.decodeFromByteArray(Hello.serializer(), bytes)
        assertArrayEquals(account, back.account)
        assertTrue(back.supports(Hello.FEATURE_MULTI_DEVICE))
        // Hauptgeräte nennen kein Konto: das Feld fehlt auf dem Draht.
        val primary = Codec.cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Eva", devices = 2, features = hello.features))
        assertEquals(null, Codec.cbor.decodeFromByteArray(Hello.serializer(), primary).account)
        assertTrue(primary.size < bytes.size - 32)
    }

    @Test
    fun featuresRoundTrip() {
        val hello = Hello(name = "Dora", devices = 3, features = Hello.FEATURE_DEVICE_LISTS or 0x40)
        val back = Codec.cbor.decodeFromByteArray(Hello.serializer(), Codec.cbor.encodeToByteArray(Hello.serializer(), hello))
        assertEquals(3L, back.devices)
        assertTrue(back.supports(Hello.FEATURE_DEVICE_LISTS))
        assertTrue(back.supports(0x40))
        assertFalse(back.supports(0x2))
    }

    @Test
    fun responderHelloWithoutAboutKeepsTheStoredOneAtOlderPeers() {
        // Als Antwortender ohne Info (sie folgt per FrameType.ABOUT): ältere Versionen lesen „verborgen“ und behalten die
        // gespeicherte Info, statt sie zu löschen.
        val bytes = Codec.cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Anna", about = "hi").copy(about = "", aboutHidden = true))
        val old = oldCbor.decodeFromByteArray(OldHello.serializer(), bytes)
        assertEquals("", old.about)
        assertTrue(old.aboutHidden)
        // Die Info selbst: „verborgen“ ist nicht „gelöscht“; ein leeres Signal liest sich als verborgen nur mit dem Merker.
        val about = eu.threedns.meshup.mesh.protocol.AboutSignal(hidden = true)
        val decoded = Codec.cbor.decodeFromByteArray(eu.threedns.meshup.mesh.protocol.AboutSignal.serializer(), Codec.cbor.encodeToByteArray(eu.threedns.meshup.mesh.protocol.AboutSignal.serializer(), about))
        assertTrue(decoded.hidden)
        assertEquals("", decoded.about)
    }
}
