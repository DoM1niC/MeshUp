package eu.threedns.meshup.call

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.MemoryDeviceListStore
import eu.threedns.meshup.devices.TestAccount
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Mehrgeräte-Anrufe auf dem Draht, Anrufliste im Abgleich, Geräte für Anrufe und die Texte dazu. */
class DeviceCallsProtocolTest {
    /** So sieht eine Version vor Phase 6 ein Anruf-Signal. */
    @Serializable
    private data class OldCallSignal(val callId: String, val type: Int, val reason: Int = 0, val groupId: String? = null)

    private fun old(signal: CallSignal) = Codec.cbor.decodeFromByteArray(OldCallSignal.serializer(), Codec.cbor.encodeToByteArray(CallSignal.serializer(), signal))

    @Test
    fun olderVersionsSeeAPlainEndAndIgnoreTheDeviceState() {
        // END „auf anderem Gerät angenommen“ ist für ältere Versionen ein gewöhnliches END (Grund überlesen sie).
        assertEquals(OldCallSignal("c1", CallSignal.END, CallSignal.REASON_ELSEWHERE), old(CallSignal("c1", CallSignal.END, CallSignal.REASON_ELSEWHERE)))
        // DEVICE_STATE ist ein unbekannter Typ (15) – ältere Versionen werten ihn nicht aus.
        val state = old(CallSignal("c1", CallSignal.DEVICE_STATE, CallSignal.DEVICE_BUSY))
        assertEquals(15, state.type)
        assertTrue(state.type !in CallSignal.OFFER..CallSignal.LEAVE)
        // Neue Gründe kollidieren nicht mit den alten.
        assertEquals(setOf(0, 1, 2, 3), setOf(CallSignal.REASON_DECLINED, CallSignal.REASON_BUSY, CallSignal.REASON_ELSEWHERE, CallSignal.REASON_DECLINED_ELSEWHERE))
    }

    @Test
    fun theHelloAnnouncesDeviceCalls() {
        assertEquals(8, Hello.FEATURE_DEVICE_CALLS)
        assertTrue(Hello(name = "A", features = Hello.FEATURES).supports(Hello.FEATURE_DEVICE_CALLS))
        // Ältere Fähigkeiten bleiben, wie sie waren.
        assertTrue(Hello(name = "A", features = Hello.FEATURES).supports(Hello.FEATURE_DEVICE_SYNC))
    }

    // ---------------------------------------------------------------- Anrufliste im Abgleich

    private val peer = KeyPair.generate().publicKey.toHex()
    private val call = CallEntity("3f1c2a9e-1111-4000-8000-000000000001", peer, outgoing = true, startedAt = 1_000, durationSec = 42, status = CallStatus.COMPLETED, video = true)

    @Test
    fun ownCallRoundTripsAndStaysOutOfOlderDevices() {
        val bytes = Codec.encodePayload(OwnCalls.payload(call))
        val back = Codec.decodePayload(bytes) as Payload.OwnCall
        assertEquals(call, OwnCalls.entity(back, now = 5_000))
        // Im Abgleich (Payload.Own) liest ihn DeviceEnvelopes wie jeden Inhalt.
        assertEquals(back, DeviceEnvelopes.innerOf(bytes))
    }

    @Test
    fun ownCallsAreCheckedBeforeTheyReachTheCallList() {
        val p = OwnCalls.payload(call)
        assertNull(OwnCalls.entity(p.copy(peer = "kein Schlüssel"), now = 5_000))
        assertNull(OwnCalls.entity(p.copy(id = "x"), now = 5_000))
        assertNull(OwnCalls.entity(p.copy(status = 9), now = 5_000))
        // Nie in der Zukunft, nie endlos.
        assertEquals(5_000L, OwnCalls.entity(p.copy(startedAt = 99_999), now = 5_000)!!.startedAt)
        assertEquals(24 * 3600, OwnCalls.entity(p.copy(durationSec = Int.MAX_VALUE), now = 5_000)!!.durationSec)
    }

    @Test
    fun theMoreTellingCallWins() {
        val here = call.copy(outgoing = false, durationSec = 0, startedAt = 900)
        // „Auf anderem Gerät angenommen“ (angenommen, 0 s) wird zum Anruf mit Dauer; der Beginn bleibt der eigene.
        val there = call.copy(outgoing = false, durationSec = 65, startedAt = 1_100)
        assertEquals(there.copy(startedAt = 900), OwnCalls.merge(here, there))
        // Kürzer, verpasst oder abgelehnt ändert einen angenommenen Anruf nicht.
        assertNull(OwnCalls.merge(there, here))
        assertNull(OwnCalls.merge(there, there.copy(status = CallStatus.MISSED, durationSec = 0)))
        // Verpasst hier, abgelehnt dort: abgelehnt.
        val missed = here.copy(status = CallStatus.MISSED)
        assertEquals(CallStatus.DECLINED, OwnCalls.merge(missed, missed.copy(status = CallStatus.DECLINED))!!.status)
        // Unbekannt: übernehmen (ausgehend von einem anderen Gerät – zum Zurückrufen).
        assertEquals(call, OwnCalls.merge(null, call))
        // Anderes Gegenüber unter derselben ID: nichts anfassen.
        assertNull(OwnCalls.merge(here, there.copy(peerKey = KeyPair.generate().publicKey.toHex())))
    }

    // ---------------------------------------------------------------- Geräte für Anrufe

    @Test
    fun callDevicesArePhonesAndTabletsWithTheAccountFirst() = runBlocking {
        val lists = DeviceLists(MemoryDeviceListStore(), LocalIdentity.primary(KeyPair.generate()), DeviceKind.PHONE, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> true })
        val ben = TestAccount()
        val tablet = KeyPair.generate()
        val computer = KeyPair.generate()
        // Ohne Liste: nur das Konto, wie bisher.
        assertEquals(listOf(ben.id), lists.callDevicesOf(ben.id))
        lists.receive(ben.id, ben.signed(version = 2, devices = listOf(ben.self(), ben.device(tablet, DeviceKind.TABLET), ben.device(computer, DeviceKind.DESKTOP))))
        // Computer nehmen über ihr Handy an.
        assertEquals(listOf(ben.id, tablet.publicKey.toHex()), lists.callDevicesOf(ben.id))
    }

    // ---------------------------------------------------------------- Texte

    @Test
    fun stringsInBothLanguages() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix call_", it.startsWith("call_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
        // Jeder Text, den der CallManager für mehrere Geräte nennt, steht drin.
        assertTrue(en.keys.containsAll(listOf("call_end_answered_elsewhere", "call_end_declined_elsewhere", "call_error_older_peer")))
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_devicecalls.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }
}
