package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.PushTarget
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 3: wohin etwas geht (direkt oder über das Hauptgerät), was die Brücke weiterreicht, was ein Umschlag
 * über den Absender verrät, wen man weckt und wen man am Mesh-Node beobachtet.
 */
class DeviceRoutingTest {
    private fun key() = KeyPair.generate().publicKey.toHex()
    private val text = Codec.encodePayload(Payload.Message(id = "0123456789abcdef", sentAt = 1, text = "Hallo"))

    @Test
    fun aSecondaryReachesOlderAccountsOnlyThroughItsPrimary() {
        // Unbekannt, Phase 0 und Phase 1 (Gerätelisten, aber keine Absender-Hülle): über das Hauptgerät.
        assertTrue(DeviceRouting.viaPrimary(features = 0, devices = 1))
        assertTrue(DeviceRouting.viaPrimary(features = Hello.FEATURE_DEVICE_LISTS, devices = 1))
        // Ab Phase 2 versteht das Gegenüber „mdd“: direkt.
        assertFalse(DeviceRouting.viaPrimary(features = Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE, devices = 1))
        assertFalse(DeviceRouting.viaPrimary(features = Hello.FEATURES, devices = 1))
        // Ein Konto mit mehreren Geräten hat gekoppelt – das gibt es erst ab Phase 2: direkt, auch ohne bekannte Fähigkeiten.
        assertFalse(DeviceRouting.viaPrimary(features = 0, devices = 2))
        assertTrue(DeviceRouting.understandsFromDevice(Hello.FEATURES))
        assertFalse(DeviceRouting.understandsFromDevice(Hello.FEATURE_DEVICE_LISTS))
    }

    @Test
    fun thePrimaryBridgesWhatOnlyItReceived() {
        val ownVersion = 3L
        // Ohne Hülle (ältere Version, Liste unbekannt): weiterreichen.
        assertTrue(DeviceRouting.needsBridge(Payload.Message(id = "x", sentAt = 1, text = "a"), ownVersion))
        // Hülle für die aktuelle Liste: jedes Gerät hat seinen eigenen Umschlag.
        assertFalse(DeviceRouting.needsBridge(Payload.MultiDevice(3, text), ownVersion))
        // Hülle für eine ältere Liste: Geräte, die erst später dazukamen, fehlen.
        assertTrue(DeviceRouting.needsBridge(Payload.MultiDevice(2, text), ownVersion))
        // Absender-Hülle eines Zweitgeräts: 0 = ein Umschlag an das Konto.
        assertTrue(DeviceRouting.needsBridge(Payload.FromDevice(0, text, 5), ownVersion))
        assertTrue(DeviceRouting.needsBridge(Payload.FromDevice(2, text, 5), ownVersion))
        assertFalse(DeviceRouting.needsBridge(Payload.FromDevice(3, text, 5), ownVersion))
        // Abgleich und Brücke selbst werden nie weitergereicht.
        assertFalse(DeviceRouting.needsBridge(Payload.Own(chat = null, inner = text), ownVersion))
        assertFalse(DeviceRouting.needsBridge(Payload.Bridged(key(), key(), text), ownVersion))
    }

    @Test
    fun whatTheBridgeAndTheRelayCarry() {
        val message = Payload.Message(id = "x", sentAt = 1, text = "a")
        assertTrue(DeviceRouting.bridgeable(message))
        assertTrue(DeviceRouting.bridgeable(Payload.ReadReceipt(listOf("x"), 1)))
        assertTrue(DeviceRouting.bridgeable(Payload.Profile("Carl", version = 1)))
        // Phase 7: Beitrittsanfragen erscheinen auf allen Geräten des Admins (entschieden wird trotzdem nur einmal).
        assertTrue(DeviceRouting.bridgeable(Payload.JoinRequest("g", ByteArray(16), "Carl", false)))
        assertFalse(DeviceRouting.bridgeable(Payload.DeleteForMe(listOf("x"))))
        // Weiterreichen an ältere Gegenüber: Inhalte ja, Profil ersetzt das Hauptgerät durch seins, die Liste nie.
        assertTrue(DeviceRouting.relayable(message))
        assertTrue(DeviceRouting.relayable(Payload.Profile("Anna", version = 1)))
        assertFalse(DeviceRouting.relayable(Payload.DeviceList(ByteArray(4), ByteArray(64))))
        assertFalse(DeviceRouting.relayable(Payload.OwnReceipt(listOf("x"), key(), delivered = 1)))
    }

    @Test
    fun envelopesTellWhatTheSenderUnderstands() {
        // Phase 1 und 2 nennen keine Fähigkeiten: die Hülle selbst verrät, was sie mindestens können.
        assertEquals(Hello.FEATURE_DEVICE_LISTS, DeviceRouting.featuresOf(Payload.MultiDevice(1, text)))
        val fromDevice = DeviceRouting.featuresOf(Payload.FromDevice(0, text, 1))
        assertTrue(DeviceRouting.understandsFromDevice(fromDevice))
        // Ab Phase 3 stehen sie in der Hülle.
        assertEquals(Hello.FEATURES, DeviceRouting.featuresOf(Payload.MultiDevice(1, text, Hello.FEATURES)))
        assertEquals(0, DeviceRouting.featuresOf(Payload.Message(id = "x", sentAt = 1, text = "a")))
        // Dazulernen; nur das Hello des Hauptgeräts darf zurückstufen (Wechsel auf eine ältere Version).
        assertEquals(Hello.FEATURES, DeviceRouting.mergeFeatures(Hello.FEATURE_DEVICE_LISTS, Hello.FEATURES, primaryHello = false))
        assertEquals(Hello.FEATURES, DeviceRouting.mergeFeatures(Hello.FEATURES, 0, primaryHello = false))
        assertEquals(0, DeviceRouting.mergeFeatures(Hello.FEATURES, 0, primaryHello = true))
    }

    @Test
    fun bridgedEnvelopesLiveAsLongAsTheOriginal() {
        val max = 14 * 24 * 3600_000L
        assertEquals(5 * 3600_000L, DeviceRouting.bridgeTtl(expiresAt = 1_000 + 5 * 3600_000L, now = 1_000, max = max))
        assertEquals(DeviceRouting.MIN_BRIDGE_TTL_MS, DeviceRouting.bridgeTtl(expiresAt = 1_000, now = 1_000, max = max))
        assertEquals(max, DeviceRouting.bridgeTtl(expiresAt = Long.MAX_VALUE / 2, now = 0, max = max))
    }

    @Test
    fun tunnelTargetsAreAllDevicesOfContactsAndTheOwnOthers() {
        val me = key()
        val myTablet = key()
        val carl = key()
        val carlTablet = key()
        val stranger = key()
        val strangerTablet = key()
        val pseudonym = key()
        val devices = listOf(
            DeviceEntity(me, me, DeviceKind.PHONE, 1, 1),
            DeviceEntity(myTablet, me, DeviceKind.TABLET, 0, 2),
            DeviceEntity(carl, carl, DeviceKind.PHONE, 1, 1),
            DeviceEntity(carlTablet, carl, DeviceKind.TABLET, 0, 2),
            DeviceEntity(stranger, stranger, DeviceKind.PHONE, 1, 1),
            DeviceEntity(strangerTablet, stranger, DeviceKind.PHONE, 0, 2),
        )
        // Auf dem Hauptgerät: Carl samt Tablet und das eigene Tablet – nicht sich selbst, nicht Fremde, keine Pseudonyme.
        assertEquals(setOf(carl, carlTablet, myTablet), DeviceRouting.watchKeys(setOf(carl, pseudonym), devices, me, me) { it == pseudonym })
        // Auf dem Tablet: das Hauptgerät (D0 = Konto) gehört dazu.
        assertEquals(setOf(carl, carlTablet, me), DeviceRouting.watchKeys(setOf(carl), devices, me, myTablet) { false })
        // Ohne Mehrgeräte genau die Konten wie bisher.
        assertEquals(setOf(carl, stranger), DeviceRouting.watchKeys(setOf(carl, stranger), emptyList(), me, me) { false })
    }

    @Test
    fun everyDeviceIsWokenWithItsOwnAddress() {
        val carl = key()
        val carlTablet = key()
        val myTablet = key()
        val targets = DeviceRouting.wakeTargets(
            listOf(
                PushTarget(carl, "https://push.example.org/carl"),
                PushTarget(carlTablet, "https://mesh-node1.3xd.eu/fcm/tablet"),
                PushTarget(myTablet, "https://push.example.org/mine"),
                // Doppelt (Kontakt und Gerätetabelle): die erste Zeile gilt.
                PushTarget(carl, "https://push.example.org/old"),
            ),
        )
        assertEquals("https://push.example.org/carl", targets[carl])
        assertEquals("https://mesh-node1.3xd.eu/fcm/tablet", targets[carlTablet])
        assertEquals("https://push.example.org/mine", targets[myTablet])
        assertEquals(3, targets.size)
    }

    @Test
    fun primaryWritesToAGroup() {
        // Hauptgerät: alle direkt (je Gerät, siehe DeliveryTargets), der Abgleich an das eigene Tablet.
        val tablet = key()
        val plan = DeviceRouting.chatPlan(listOf("ben", "carl"), emptySet(), chat = "g", ownDevices = listOf(tablet), primary = "me", maxRelay = 40)
        assertEquals(listOf("ben", "carl"), plan.direct)
        assertTrue(plan.relay.isEmpty())
        assertFalse(plan.mirrorWithRelay)
        assertEquals(listOf(tablet), plan.ownDevices)
    }

    @Test
    fun secondaryWritesToNewAndOldContacts() {
        // Zweitgerät: Ben versteht „mdd“, Olaf nicht – Olaf über das Hauptgerät, das zugleich abgleicht (Inhalt nur einmal).
        val plan = DeviceRouting.chatPlan(listOf("ben", "olaf"), setOf("olaf"), chat = "g", ownDevices = listOf("me", "phone2"), primary = "me", maxRelay = 40)
        assertEquals(listOf("ben"), plan.direct)
        assertEquals(listOf(listOf("olaf")), plan.relay)
        assertTrue(plan.mirrorWithRelay)
        assertEquals(listOf("phone2"), plan.ownDevices)
        // Ohne ältere Empfänger bekommt das Hauptgerät einen eigenen Abgleich.
        val direct = DeviceRouting.chatPlan(listOf("ben"), emptySet(), chat = "ben", ownDevices = listOf("me"), primary = "me", maxRelay = 40)
        assertEquals(listOf("me"), direct.ownDevices)
    }

    @Test
    fun withoutAChatThereIsNoMirror() {
        // Status, Lesebestätigung an einen Absender …: weiterreichen ja, abgleichen nein.
        val plan = DeviceRouting.chatPlan(listOf("ben", "olaf"), setOf("olaf"), chat = null, ownDevices = listOf("me"), primary = "me", maxRelay = 40)
        assertEquals(listOf("ben"), plan.direct)
        assertEquals(listOf(listOf("olaf")), plan.relay)
        assertFalse(plan.mirrorWithRelay)
        assertTrue(plan.ownDevices.isEmpty())
    }

    @Test
    fun manyOldMembersAreSplitIntoSeveralRelayEnvelopes() {
        val old = (1..85).map { "old$it" }
        val plan = DeviceRouting.chatPlan(old + "ben", old.toSet(), chat = "g", ownDevices = listOf("me"), primary = "me", maxRelay = 40)
        assertEquals(listOf(40, 40, 5), plan.relay.map { it.size })
        assertEquals(old, plan.relay.flatten())
        assertEquals(listOf("ben"), plan.direct)
        // Nur der erste Umschlag ans Hauptgerät gleicht ab; einen eigenen Abgleich braucht es nicht.
        assertTrue(plan.mirrorWithRelay)
        assertTrue(plan.ownDevices.isEmpty())
    }

    @Test
    fun singleDeviceUsersSendExactlyAsBefore() {
        // Kein eigenes weiteres Gerät, niemand über ein Hauptgerät: nur die Empfänger.
        val plan = DeviceRouting.chatPlan(listOf("ben"), emptySet(), chat = "ben", ownDevices = emptyList(), primary = "me", maxRelay = 40)
        assertEquals(DeviceRouting.ChatPlan(listOf("ben"), emptyList(), false, emptyList()), plan)
    }
}
