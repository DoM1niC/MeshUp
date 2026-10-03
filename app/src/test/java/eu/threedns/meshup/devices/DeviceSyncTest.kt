package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 3: Zustellung je Gerät (auch in Gruppen), Häkchen über alle Umschläge eines Empfängers, Abgleich der
 * eigenen Geräte mit logischer Uhr und idempotente Übernahme.
 */
class DeviceSyncTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val message = Codec.encodePayload(Payload.Message(id = "0123456789abcdef0123456789abcdef", sentAt = 42, groupId = null, text = "Hallo"))

    private fun lists(local: LocalIdentity, store: DeviceListStore = MemoryDeviceListStore()) =
        DeviceLists(store, local, DeviceKind.PHONE, scope, send = { _, _, _ -> true }, clock = { 5_000_000L })

    // ---------------------------------------------------------------- Zustellung je Gerät

    @Test
    fun aGroupMessageGoesToEveryDeviceOfEveryMemberAndToTheOwnOthers() = runBlocking {
        val account = KeyPair.generate()
        val anna = lists(LocalIdentity.primary(account))
        anna.ensureOwn()
        val tablet = KeyPair.generate()
        anna.addDevice(tablet.publicKey.toHex(), DeviceKind.TABLET, DeviceListCodec.proof(tablet.privateKey, account.publicKey))
        val ben = TestAccount()
        val benTablet = KeyPair.generate()
        anna.receive(ben.id, ben.signed(version = 2, devices = listOf(ben.self(), ben.device(benTablet, kind = DeviceKind.TABLET))))
        val carl = TestAccount() // ohne bekannte Liste: wie bisher ein Umschlag an das Konto

        val members = listOf(ben.id, carl.id)
        val plan = members.associateWith { DeviceEnvelopes.plan(anna.targetsFor(it), message) }
        assertEquals(listOf(ben.id, benTablet.publicKey.toHex()), plan.getValue(ben.id).map { it.first })
        assertTrue(plan.getValue(ben.id).all { Codec.decodePayload(it.second) is Payload.MultiDevice })
        // Carl bekommt Byte für Byte dasselbe wie vor den Mehrgeräten.
        assertEquals(listOf(carl.id), plan.getValue(carl.id).map { it.first })
        assertArrayEquals(message, plan.getValue(carl.id).single().second)
        // Die eigenen anderen Geräte (ohne dieses): das Tablet.
        assertEquals(listOf(tablet.publicKey.toHex()), anna.otherOwnDevices())
        assertEquals(account.publicKey.toHex(), anna.primaryDevice())
    }

    @Test
    fun aSingleDeviceAccountHasNoOwnOthers() = runBlocking {
        val anna = lists(LocalIdentity.primary(KeyPair.generate()))
        anna.ensureOwn()
        assertTrue(anna.otherOwnDevices().isEmpty())
    }

    @Test
    fun theSecondaryHullNamesItsFeaturesAndCarriesPushOnlyWithItsList() {
        val ben = TestAccount()
        val targets = DeliveryTargets.single(ben.id)
        val list = TestAccount().signed()
        val withList = Codec.decodePayload(DeviceEnvelopes.plan(targets, message, DeviceEnvelopes.Sender(2, list, "https://push.example.org/b")).single().second) as Payload.FromDevice
        assertEquals("https://push.example.org/b", withList.push)
        assertEquals(Hello.FEATURES, withList.features)
        // Bestätigt der Kontakt die Liste, geht auch die Adresse nicht mehr mit.
        val confirmed = Codec.decodePayload(DeviceEnvelopes.plan(targets, message, DeviceEnvelopes.Sender(2, null, "https://push.example.org/b")).single().second) as Payload.FromDevice
        assertNull(confirmed.push)
        assertNull(confirmed.listBody)
        // Die Mehrgeräte-Hülle eines Hauptgeräts nennt seine Fähigkeiten.
        val two = DeliveryTargets.of(ben.id, ben.verified(devices = listOf(ben.self(), ben.device(KeyPair.generate()))).devices, 2)
        val md = Codec.decodePayload(DeviceEnvelopes.plan(two, message).first().second) as Payload.MultiDevice
        assertEquals(Hello.FEATURES, md.features)
    }

    @Test
    fun syncAndBridgeAreNeverNested() {
        assertTrue(DeviceEnvelopes.innerOf(message) is Payload.Message)
        assertNull(DeviceEnvelopes.innerOf(Codec.encodePayload(Payload.Own(inner = message))))
        assertNull(DeviceEnvelopes.innerOf(Codec.encodePayload(Payload.Bridged("a", "b", message))))
        assertNull(DeviceEnvelopes.innerOf(Codec.encodePayload(Payload.MultiDevice(1, message))))
        assertNull(DeviceEnvelopes.innerOf(byteArrayOf(0x42, 0x13)))
    }

    // ---------------------------------------------------------------- Häkchen

    /**
     * Zustand je Empfänger wie in der Datenbank: Der erste Umschlag steht in receipts.envelopeId, weitere an Geräte
     * desselben Empfängers in receipt_envelopes; jeder bringt den Empfänger weiter (ReceiptDao.markSentByDevice …).
     */
    private class Book {
        val rows = LinkedHashMap<String, ReceiptStatus.Row>()
        val envelopes = HashMap<String, String>()

        fun add(recipient: String, vararg envelopeIds: String) {
            rows[recipient] = ReceiptStatus.Row(null, null, null)
            envelopeIds.forEach { envelopes[it] = recipient }
        }

        fun sent(envelope: String, at: Long) = update(envelope) { it.copy(sent = it.sent ?: at) }
        fun delivered(envelope: String, at: Long) = update(envelope) { it.copy(sent = it.sent ?: at, delivered = it.delivered ?: at) }

        /** Lesebestätigung kommt vom Konto (egal von welchem Gerät). */
        fun read(recipient: String, at: Long) {
            rows[recipient] = rows.getValue(recipient).let { it.copy(sent = it.sent ?: at, delivered = it.delivered ?: at, read = it.read ?: at) }
        }

        private fun update(envelope: String, f: (ReceiptStatus.Row) -> ReceiptStatus.Row) {
            val r = envelopes[envelope] ?: return
            rows[r] = f(rows.getValue(r))
        }

        fun status() = ReceiptStatus.of(rows.values.toList())
    }

    @Test
    fun ticksSummarizeAllEnvelopesOfARecipient() {
        val book = Book()
        book.add("ben", "ben-phone", "ben-tablet")
        assertEquals(MessageStatus.PENDING, book.status())
        // ✓ = an irgendein Gerät übergeben – hier zuerst das Tablet.
        book.sent("ben-tablet", 10)
        assertEquals(MessageStatus.SENT, book.status())
        // ✓✓ = ein Gerät hat geöffnet; das zweite ändert nichts mehr.
        book.delivered("ben-tablet", 20)
        assertEquals(MessageStatus.DELIVERED, book.status())
        book.delivered("ben-phone", 30)
        assertEquals(20L, book.rows.getValue("ben").delivered)
        // Blau = auf einem Gerät gelesen.
        book.read("ben", 40)
        assertEquals(MessageStatus.READ, book.status())
    }

    @Test
    fun inAGroupTheSlowestMemberCounts() {
        val book = Book()
        book.add("ben", "ben-phone", "ben-tablet")
        book.add("carl", "carl")
        book.delivered("ben-phone", 1)
        book.sent("carl", 1)
        assertEquals(MessageStatus.SENT, book.status())
        book.delivered("carl", 2)
        assertEquals(MessageStatus.DELIVERED, book.status())
        // Fremde Umschläge (etwa ein Abgleich an eigene Geräte) zählen bei keinem Empfänger.
        book.delivered("own:tablet", 3)
        assertEquals(MessageStatus.DELIVERED, book.status())
    }

    @Test
    fun ticksNeverGoBackAndFailedStaysUntilSomethingIsUnderway() {
        assertEquals(MessageStatus.DELIVERED, ReceiptStatus.next(MessageStatus.DELIVERED, MessageStatus.SENT))
        assertEquals(MessageStatus.READ, ReceiptStatus.next(MessageStatus.SENT, MessageStatus.READ))
        assertEquals(MessageStatus.FAILED, ReceiptStatus.next(MessageStatus.FAILED, MessageStatus.PENDING))
        assertEquals(MessageStatus.SENT, ReceiptStatus.next(MessageStatus.FAILED, MessageStatus.SENT))
        assertNull(ReceiptStatus.of(emptyList()))
    }

    // ---------------------------------------------------------------- Abgleich mit logischer Uhr

    /** Reaktionen je (Nachricht, Person) wie in der Datenbank, übernommen nach [LogicalClock.wins]. */
    private class Reactions {
        val map = HashMap<String, Pair<String, Long>>()
        var changes = 0

        fun apply(messageId: String, emoji: String, at: Long) {
            if (!LogicalClock.wins(at, map[messageId]?.second)) return
            map[messageId] = emoji to at
            changes++
        }

        fun react(messageId: String, emoji: String, now: Long): Long {
            val at = LogicalClock.next(now, map[messageId]?.second)
            apply(messageId, emoji, at)
            return at
        }
    }

    @Test
    fun theLastChangeWinsEvenWhenAClockIsWrong() {
        // Anna reagiert auf ihrem Handy (Uhr 10 Minuten vor), dann auf dem Tablet (Uhr richtig) – das Tablet hat den
        // Abgleich vom Handy schon bekommen.
        val phone = Reactions()
        val tablet = Reactions()
        val carl = Reactions() // Empfänger ordnet wie bisher nach dem Zeitstempel
        val first = phone.react("m1", "👍", now = 1_000_000 + 600_000)
        tablet.apply("m1", "👍", first)
        carl.apply("m1", "👍", first)
        val second = tablet.react("m1", "❤️", now = 1_000_000)
        assertTrue("Zeitstempel $second nach $first", second > first)
        phone.apply("m1", "❤️", second)
        carl.apply("m1", "❤️", second)
        assertEquals("❤️", phone.map.getValue("m1").first)
        assertEquals("❤️", tablet.map.getValue("m1").first)
        assertEquals("❤️", carl.map.getValue("m1").first)
        // Eine verspätet ankommende ältere Änderung überholt die neuere nicht.
        carl.apply("m1", "👍", first)
        assertEquals("❤️", carl.map.getValue("m1").first)
    }

    @Test
    fun concurrentChangesEndTheSameOnEveryDevice() {
        // Beide Geräte offline, beide ändern: Nach dem Abgleich (in beliebiger Reihenfolge) steht überall dasselbe.
        val phone = Reactions()
        val tablet = Reactions()
        val a = phone.react("m1", "👍", now = 5_000)
        val b = tablet.react("m1", "😂", now = 6_000)
        phone.apply("m1", "😂", b)
        tablet.apply("m1", "👍", a)
        assertEquals(phone.map, tablet.map)
        assertEquals("😂", phone.map.getValue("m1").first)
    }

    @Test
    fun mirroringTheSameEventTwiceChangesNothing() {
        val tablet = Reactions()
        tablet.apply("m1", "👍", 100)
        tablet.apply("m1", "👍", 100) // derselbe Abgleich noch einmal (etwa direkt und über die Brücke)
        assertEquals(1, tablet.changes)
        assertFalse(LogicalClock.wins(100, 100))
        assertTrue(LogicalClock.wins(101, 100))
        assertTrue(LogicalClock.wins(1, null))
        // Bearbeiten: eine Fassung mit gleichem Zeitstempel ist schon bekannt.
        assertEquals(1_001L, LogicalClock.next(now = 500, previous = 1_000))
        assertEquals(2_000L, LogicalClock.next(now = 2_000, previous = 1_000))
        assertEquals(2_000L, LogicalClock.next(now = 2_000, previous = null))
    }
}
