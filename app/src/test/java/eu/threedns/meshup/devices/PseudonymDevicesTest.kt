package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PseudonymDevice
import eu.threedns.meshup.mesh.protocol.PseudonymItem
import eu.threedns.meshup.mesh.protocol.PseudonymTransfer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Mehrgeräte Phase 7: anonyme Gruppen (Pseudonyme) auf allen eigenen Geräten. Der Schlüssel P geht nur über eine direkte
 * Verbindung in der Nähe und zeitlich entkoppelt an die eigenen Geräte; danach reichen sie einander über Zustellschlüssel
 * weiter – ohne dass ein Umschlag Pseudonym und Konto verknüpft.
 */
class PseudonymDevicesTest {
    private val account = KeyPair.generate() // Konto A = Hauptgerät D0
    private val deviceB = KeyPair.generate() // Zweitgerät
    private val pseudonym = KeyPair.generate() // P, beigetreten auf A
    private val qA = KeyPair.generate() // Zustellschlüssel von P auf A
    private val qB = KeyPair.generate() // … auf B
    private val carl = KeyPair.generate() // Mitglied der anonymen Gruppe

    // ---------------------------------------------------------------- Übergabe nur direkt, zeitlich entkoppelt

    @Test
    fun thePseudonymOnlyTravelsOverNearbyLinksToOwnDevices() {
        fun may(nearby: Boolean = true, own: Boolean = true, supports: Boolean = true, have: List<String> = emptyList(), active: Boolean = true, peer: String = "b") =
            PseudonymRules.mayOffer(peer, "a", nearby, own, supports, have, active)
        assertTrue(may())
        // Über einen Mesh-Node nie – auch nicht als Ende-zu-Ende verschlüsselter Tunnel.
        assertFalse(TransportKind.RELAY.nearby)
        assertTrue(TransportKind.LAN.nearby && TransportKind.BLUETOOTH.nearby && TransportKind.DIRECT.nearby)
        assertFalse(may(nearby = false))
        assertFalse(may(own = false)) // nur Geräte der eigenen aktuellen Liste
        assertFalse(may(supports = false)) // nur, wer es versteht (Hello)
        assertFalse(may(have = listOf("b"))) // hat es schon
        assertFalse(may(active = false)) // Gruppe verlassen bzw. Beitritt noch offen
        assertFalse(may(peer = "a")) // nicht an sich selbst
        assertFalse(may(have = listOf("c", "d", "e"))) // höchstens vier Geräte je Pseudonym
        assertTrue(Hello(name = "x", features = Hello.FEATURES).supports(Hello.FEATURE_DEVICE_GROUPS))
        // Annehmen ebenso nur direkt, nur vom eigenen Gerät, nie über eine Gruppe unter anderer Identität.
        assertTrue(PseudonymRules.mayAccept(nearby = true, ownDevice = true, conflictingGroup = false))
        assertFalse(PseudonymRules.mayAccept(nearby = false, ownDevice = true, conflictingGroup = false))
        assertFalse(PseudonymRules.mayAccept(nearby = true, ownDevice = false, conflictingGroup = false))
        assertFalse(PseudonymRules.mayAccept(nearby = true, ownDevice = true, conflictingGroup = true))
    }

    @Test
    fun theTransferIsNeitherAnEnvelopeNorAnAccountSyncEvent() {
        // Die Übergabe ist ein Frame der Verbindung (wie Hello), kein Inhalt: Sie lässt sich nicht in einen Umschlag stecken
        // und läuft so weder über Weiterleiter noch über einen Mesh-Node.
        assertFalse(Payload::class.java.isAssignableFrom(PseudonymTransfer::class.java))
        val offer = PseudonymTransfer(
            kind = PseudonymTransfer.OFFER,
            pseudonym = pseudonym.publicKey,
            privateKey = pseudonym.privateKey,
            name = "Wanderer",
            groupId = "0b8a9c1e-1111-4222-8333-944445555666",
            createdAt = 5,
            group = Codec.encodePayload(Payload.GroupUpdate("0b8a9c1e-1111-4222-8333-944445555666", "G", listOf(GroupMember(pseudonym.publicKey, "Wanderer")), emptyList(), 9)),
            devices = listOf(PseudonymDevice(qA.publicKey, account.publicKey)),
        )
        val back = Codec.cbor.decodeFromByteArray(PseudonymTransfer.serializer(), Codec.cbor.encodeToByteArray(PseudonymTransfer.serializer(), offer))
        assertArrayEquals(pseudonym.privateKey, back.privateKey)
        assertEquals("Wanderer", back.name)
        assertArrayEquals(qA.publicKey, back.devices.single().delivery)
        // Der Abgleich danach gilt nur an Zustellschlüssel, nie von Kontakten und nie über die Brücke.
        val sync = Payload.PseudonymSync(listOf(PseudonymItem("g", byteArrayOf(1))))
        assertTrue(DeviceRouting.ownOnly(sync))
        assertFalse(DeviceRouting.bridgeable(sync))
        assertFalse(DeviceRouting.relayable(sync))
    }

    @Test
    fun theTransferWaitsAfterJoiningAndAfterTheLinkComesUp() {
        val joined = 1_000_000L
        // Gleich nach dem Beitritt verbunden: frühestens nach der Mindestzeit.
        assertEquals(joined + PseudonymRules.MIN_AGE_MS, PseudonymRules.offerAt(joined, joined + 5_000, 60_000))
        // Längst beigetreten: erst nach der zufälligen Wartezeit ab dem Verbindungsaufbau – nicht im selben Moment.
        val link = joined + 3_600_000
        assertEquals(link + 60_000, PseudonymRules.offerAt(joined, link, 60_000))
        val random = Random(7)
        repeat(200) {
            val d = PseudonymRules.offerDelay(random)
            assertTrue(d in PseudonymRules.OFFER_DELAY_MIN_MS..PseudonymRules.OFFER_DELAY_MAX_MS)
            val f = PseudonymRules.fanoutDelay(random)
            assertTrue(f in PseudonymRules.FANOUT_DELAY_MIN_MS..PseudonymRules.FANOUT_DELAY_MAX_MS)
        }
        // Wirklich zufällig, nicht fest.
        assertTrue((0 until 50).map { PseudonymRules.offerDelay(random) }.toSet().size > 40)
        assertTrue(PseudonymRules.MIN_AGE_MS >= 5 * 60_000)
    }

    // ---------------------------------------------------------------- Weiterreichen ohne Konto-Verknüpfung

    @Test
    fun membersReachAllDevicesOfAPseudonymThroughOneEnvelope() {
        // Carl kennt nur P und schickt genau einen Umschlag an P – keine Geräteliste, kein zweiter Schlüssel.
        val msg = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, groupId = "g", text = "Hallo"))
        val toP = EnvelopeCrypto.seal(carl, pseudonym.publicKey, msg, 1_000, 60_000).envelope
        assertArrayEquals(EnvelopeCrypto.tagFor(pseudonym.publicKey), toP.tag)
        // Das Modell der Weiterleiter: Wer zuerst öffnet, quittiert – danach ist der Umschlag überall weg. Mit P allein
        // bekäme also nur ein Gerät die Nachricht.
        val net = Mesh()
        net.put(toP)
        val deviceAHasP = Holder(listOf(pseudonym))
        val deviceBHasP = Holder(listOf(pseudonym))
        assertEquals(1, net.deliver(deviceAHasP).size)
        assertTrue(net.deliver(deviceBHasP).isEmpty())
        // Deshalb reicht das Gerät, das geöffnet hat, weiter: von P an den Zustellschlüssel von B.
        val sync = Payload.PseudonymSync(listOf(PseudonymItem("g", msg, from = carl.publicKey.toHex())))
        val fanout = EnvelopeCrypto.seal(pseudonym, qB.publicKey, Codec.encodePayload(sync), 2_000, 60_000).envelope
        net.put(fanout)
        val atB = net.deliver(Holder(listOf(pseudonym, qB)))
        assertEquals(1, atB.size)
        val opened = atB.single()
        // B weiß: von P (nur die eigenen Geräte haben P) an seinen Zustellschlüssel – und der Inhalt kam von Carl.
        assertArrayEquals(pseudonym.publicKey, opened.first.senderKey)
        assertArrayEquals(qB.publicKey, opened.second.publicKey)
        val item = (Codec.decodePayload(opened.first.payload) as Payload.PseudonymSync).items.single()
        assertEquals(carl.publicKey.toHex(), item.from)
        assertEquals("Hallo", (Codec.decodePayload(item.inner) as Payload.Message).text)
    }

    @Test
    fun theFanoutNeverShowsAnAccountOrDeviceKey() {
        val sync = Payload.PseudonymSync(
            items = listOf(PseudonymItem("g", Codec.encodePayload(Payload.Message(id = "m2", sentAt = 1, groupId = "g", text = "x")))),
            devices = listOf(PseudonymDevice(qA.publicKey, account.publicKey), PseudonymDevice(qB.publicKey, deviceB.publicKey)),
        )
        val envelope = EnvelopeCrypto.seal(pseudonym, qB.publicKey, Codec.encodePayload(sync), 1_000, 60_000).envelope
        // Was Weiterleiter sehen (Kopf): der Tag eines Schlüssels, den außerhalb der eigenen Geräte niemand kennt – weder
        // Konto noch Gerät noch P selbst.
        for (k in listOf(account, deviceB, pseudonym)) assertFalse(EnvelopeCrypto.tagFor(k.publicKey).contentEquals(envelope.tag))
        // Und nirgends im Umschlag stehen Konto- oder Geräteschlüssel im Klartext (auch nicht in der Geräteliste von P).
        val bytes = envelope.encode()
        for (k in listOf(account, deviceB, qA, qB)) assertFalse(contains(bytes, k.publicKey))
        // Nur der Zustellschlüssel öffnet ihn – nicht der Geräteschlüssel desselben Geräts, nicht das Konto.
        assertTrue(runCatching { EnvelopeCrypto.open(deviceB, Envelope.decode(bytes)) }.isFailure)
        assertTrue(runCatching { EnvelopeCrypto.open(account, Envelope.decode(bytes)) }.isFailure)
        assertArrayEquals(pseudonym.publicKey, EnvelopeCrypto.open(qB, Envelope.decode(bytes)).senderKey)
        // Zwei Geräte mit P haben verschiedene Zustellschlüssel: Jeder Umschlag landet bei genau einem.
        assertNotEquals(qA.publicKey.toHex(), qB.publicKey.toHex())
    }

    @Test
    fun whoGetsTheFanoutAndWhat() {
        val rows = mapOf("qa" to "devA", "qb" to "devB", "qc" to "devC")
        // An die anderen Geräte, nicht an sich selbst und nicht an widerrufene (nicht mehr in der eigenen Liste).
        assertEquals(listOf("qb"), PseudonymRules.fanoutTargets(rows, "devA", listOf("devA", "devB")))
        assertEquals(listOf("qa", "qb", "qc"), PseudonymRules.fanoutTargets(rows, "devX", listOf("devA", "devB", "devC")))
        // Was von Mitgliedern kommt: die Gruppe betreffend – Beitrittsanfragen entscheidet das Gerät, das sie öffnete.
        assertTrue(PseudonymRules.forwardable(Payload.Message(id = "m", sentAt = 1, groupId = "g", text = "x")))
        assertFalse(PseudonymRules.forwardable(Payload.Message(id = "m", sentAt = 1, text = "direkt")))
        assertTrue(PseudonymRules.forwardable(Payload.Reaction("m", "👍", "g", 1)))
        assertFalse(PseudonymRules.forwardable(Payload.JoinRequest("g", ByteArray(16), "Neu", true)))
        assertFalse(PseudonymRules.forwardable(Payload.Profile("Carl", version = 1)))
        assertFalse(PseudonymRules.forwardable(Payload.DeviceList(ByteArray(4), ByteArray(64))))
        // Was P selbst geschickt hat: wie der Abgleich des Kontos, nur für die Gruppe.
        assertTrue(PseudonymRules.mirrorable(Payload.GroupLeave("g", 1)))
        assertTrue(PseudonymRules.mirrorable(Payload.ReadReceipt(listOf("m"), 1)))
        assertFalse(PseudonymRules.mirrorable(Payload.OwnContact("k", 1, saved = true)))
        assertFalse(PseudonymRules.mirrorable(Payload.Story("s", 1, 0, expiresInMs = 1)))
    }

    @Test
    fun batchesFitTheEnvelope() {
        assertEquals(listOf(0..2), PseudonymRules.batches(listOf(10, 10, 10)) { it <= 100 })
        assertEquals(listOf(0..1, 2..2), PseudonymRules.batches(listOf(40, 40, 40)) { it <= 100 })
        // Ein Eintrag, der allein nicht passt, geht allein (das Versiegeln lehnt ihn dann ab).
        assertEquals(listOf(0..0, 1..1), PseudonymRules.batches(listOf(500, 10)) { it <= 100 })
        assertTrue(PseudonymRules.batches(emptyList()) { true }.isEmpty())
    }

    // ---------------------------------------------------------------- Hilfen

    /** Ein Gerät mit diesen eigenen Schlüsseln (Konto bzw. Gerät, Pseudonyme, Zustellschlüssel). */
    private class Holder(val keys: List<KeyPair>)

    /** Weiterleiter im Modell: Umschläge nach ID, gelöscht, sobald einer quittiert hat (wie FrameType.DONE). */
    private class Mesh {
        private val envelopes = LinkedHashMap<String, Envelope>()

        fun put(e: Envelope) {
            envelopes[e.id.toHex()] = e
        }

        /** Alles, was [h] öffnen kann, öffnen und quittieren. */
        fun deliver(h: Holder): List<Pair<eu.threedns.meshup.mesh.protocol.OpenedEnvelope, KeyPair>> {
            val out = mutableListOf<Pair<eu.threedns.meshup.mesh.protocol.OpenedEnvelope, KeyPair>>()
            for ((id, e) in envelopes.toMap()) {
                val owner = h.keys.firstOrNull { EnvelopeCrypto.tagFor(it.publicKey).contentEquals(e.tag) } ?: continue
                out += EnvelopeCrypto.open(owner, e) to owner
                envelopes.remove(id)
            }
            return out
        }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean =
        (0..haystack.size - needle.size).any { i -> needle.indices.all { haystack[i + it] == needle[it] } }
}
