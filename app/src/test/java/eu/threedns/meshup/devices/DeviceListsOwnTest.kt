package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 2: die eigene Liste ändern (Gerät hinzufügen mit proof, entfernen mit Widerruf), sie auf Zweitgeräten
 * von eigenen Geräten annehmen, Abmeldung und das Reihenfolge-Problem (Nachricht eines Zweitgeräts vor seiner Liste).
 */
class DeviceListsOwnTest {
    private val account = KeyPair.generate()
    private val primaryStore = MemoryDeviceListStore()
    private val sent = mutableListOf<Triple<String, Int, ByteArray>>()
    private val changes = mutableListOf<Pair<Long, Set<String>>>()
    private var now = 5_000_000L
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val primary = lists(primaryStore, LocalIdentity.primary(account)).also {
        it.onOwnListChanged = { list, dropped -> changes += list.version to dropped }
    }

    private fun lists(store: DeviceListStore, local: LocalIdentity) = DeviceLists(store, local, DeviceKind.PHONE, scope, send = { peer, type, body ->
        sent += Triple(peer, type, body)
        true
    }, clock = { now })

    private fun proof(device: KeyPair) = DeviceListCodec.proof(device.privateKey, account.publicKey)

    private suspend fun add(device: KeyPair, kind: Int = DeviceKind.PHONE) = primary.addDevice(device.publicKey.toHex(), kind, proof(device))

    @Test
    fun addingADeviceSignsANewVersionWithItsProof() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val change = add(d) as DeviceLists.Change.Done
        assertTrue(change.added)
        val list = change.list
        assertEquals(2L, list.version)
        assertEquals(2L, primary.ownVersion())
        val entry = DeviceListCodec.decodeBody(list.signed.body)!!.devices.single { it.key.contentEquals(d.publicKey) }
        assertFalse(entry.primary)
        assertTrue(DeviceListCodec.verifyProof(d.publicKey, account.publicKey, entry.proof))
        assertTrue(DeviceListRules.check(account.publicKey.toHex(), list.signed) is DeviceListRules.Check.Valid)
        // Das Gerät gehört jetzt zum Konto; Inhalte an das eigene Konto gingen nur an die anderen Geräte.
        assertEquals(primary.local.accountId, primary.accountOf(d.publicKey.toHex()))
        assertTrue(primary.isOwnDevice(d.publicKey.toHex()))
        assertEquals(listOf(d.publicKey.toHex()), primary.targetsFor(primary.local.accountId).keys)
        assertEquals(listOf(2L to emptySet<String>()), changes)
        // Noch einmal (erneuter Versuch der Kopplung): dieselbe Liste, keine neue Version.
        val again = add(d) as DeviceLists.Change.Done
        assertFalse(again.added)
        assertEquals(2L, again.list.version)
        assertEquals(1, changes.size)
    }

    @Test
    fun aDeviceNeedsItsOwnConsent() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val other = KeyPair.generate()
        // Zustimmung zu einem anderen Konto bzw. von einem anderen Gerät: abgelehnt, Liste unverändert.
        val wrongAccount = DeviceListCodec.proof(d.privateKey, other.publicKey)
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.BAD_PROOF), primary.addDevice(d.publicKey.toHex(), DeviceKind.PHONE, wrongAccount))
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.BAD_PROOF), primary.addDevice(d.publicKey.toHex(), DeviceKind.PHONE, proof(other)))
        assertEquals(1L, primary.ownVersion())
    }

    @Test
    fun atMostFourHandheldsAndTwoComputers() = runBlocking {
        primary.ensureOwn()
        repeat(3) { assertTrue(add(KeyPair.generate(), if (it == 1) DeviceKind.TABLET else DeviceKind.PHONE) is DeviceLists.Change.Done) }
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.LIMIT), add(KeyPair.generate()))
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.LIMIT), add(KeyPair.generate(), DeviceKind.TABLET))
        // Computer zählen extra.
        assertTrue(add(KeyPair.generate(), DeviceKind.DESKTOP) is DeviceLists.Change.Done)
        assertTrue(add(KeyPair.generate(), DeviceKind.DESKTOP) is DeviceLists.Change.Done)
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.LIMIT), add(KeyPair.generate(), DeviceKind.DESKTOP))
        assertEquals(6, primary.ownDevices().size)
    }

    @Test
    fun removedDevicesStayRevokedAndANewKeyWorks() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        add(d)
        val list = primary.removeDevice(dKey)!!
        assertEquals(3L, list.version)
        assertEquals(listOf(dKey), list.revoked)
        assertTrue(list.devices.none { it.key == dKey })
        assertTrue(primary.isRevokedDevice(dKey))
        assertEquals(dKey, primary.accountOf(dKey))
        assertEquals(3L to setOf(dKey), changes.last())
        // Derselbe Schlüssel kommt nie wieder hinein …
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.REVOKED), add(d))
        // … erneut koppeln geht mit einem frischen Schlüssel.
        val fresh = KeyPair.generate()
        val change = add(fresh) as DeviceLists.Change.Done
        assertEquals(4L, change.list.version)
        assertEquals(listOf(dKey), change.list.revoked)
        // Das Hauptgerät selbst lässt sich nicht entfernen; Unbekanntes ändert nichts.
        assertNull(primary.removeDevice(primary.local.accountId))
        assertNull(primary.removeDevice(KeyPair.generate().publicKey.toHex()))
        assertEquals(4L, primary.ownVersion())
    }

    @Test
    fun theListKeepsTheNewest32Revocations() = runBlocking {
        primary.ensureOwn()
        val removed = (1..34).map {
            val d = KeyPair.generate()
            add(d)
            now += 1000
            primary.removeDevice(d.publicKey.toHex())
            now += 1000
            d.publicKey.toHex()
        }
        val own = primary.own!!
        assertEquals(DeviceListRules.MAX_REVOKED, own.revoked.size)
        assertTrue(own.revoked.containsAll(removed.takeLast(32)))
        // Auch die aus der Liste gefallenen bleiben hier gesperrt.
        assertTrue(removed.all { primary.isRevokedDevice(it) })
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.REVOKED), primary.addDevice(removed.first(), DeviceKind.PHONE, ByteArray(64)))
    }

    @Test
    fun secondaryAdoptsItsListAndLearnsWhenItIsRemoved() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val withD = (add(d) as DeviceLists.Change.Done).list
        val store = MemoryDeviceListStore()
        val secondary = lists(store, LocalIdentity.secondary(account.publicKey, d))
        secondary.load()
        assertFalse(secondary.removed.value)
        assertEquals(0L, secondary.ownVersion())
        // Nach dem Koppeln: die Liste vom Hauptgerät.
        assertTrue(secondary.adoptOwn(withD.signed))
        assertEquals(2L, secondary.ownVersion())
        assertFalse(secondary.removed.value)
        assertEquals(primary.local.accountId, secondary.accountOf(d.publicKey.toHex()))
        // Ein Fremder kann die eigene Liste nicht überbringen …
        val withoutD = primary.removeDevice(d.publicKey.toHex())!!
        assertFalse(secondary.receive(KeyPair.generate().publicKey.toHex(), withoutD.signed))
        assertEquals(2L, secondary.ownVersion())
        // … das Hauptgerät schon: Danach ist dieses Gerät entfernt.
        assertTrue(secondary.receive(primary.local.accountId, withoutD.signed))
        assertEquals(3L, secondary.ownVersion())
        assertTrue(secondary.removed.value)
        // Auch nach einem Neustart.
        val again = lists(store, LocalIdentity.secondary(account.publicKey, d))
        again.load()
        assertTrue(again.removed.value)
        // Signieren kann ein Zweitgerät nicht.
        assertEquals(DeviceLists.Change.Refused(PairProtocol.Reason.NOT_PRIMARY), again.addDevice(KeyPair.generate().publicKey.toHex(), DeviceKind.PHONE, ByteArray(64)))
    }

    @Test
    fun aListWithoutThisDeviceIsNotAdoptedAfterPairing() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val secondary = lists(MemoryDeviceListStore(), LocalIdentity.secondary(account.publicKey, d))
        assertFalse(secondary.adoptOwn(primary.own!!.signed))
        assertEquals(0L, secondary.ownVersion())
    }

    @Test
    fun primaryIgnoresItsOwnListFromOutside() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        add(d)
        assertFalse(primary.receive(d.publicKey.toHex(), primary.own!!.signed))
        assertEquals(2L, primary.ownVersion())
    }

    @Test
    fun ownDevicesFetchNewerListsAndRemovedOnesGetTheirNotice() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        val withD = (add(d) as DeviceLists.Change.Done).list
        // Zweitgerät mit Version 2 trifft das Hauptgerät, das Version 3 nennt: es fragt nach.
        val secondary = lists(MemoryDeviceListStore(), LocalIdentity.secondary(account.publicKey, d))
        secondary.adoptOwn(withD.signed)
        primary.removeDevice(dKey)
        sent.clear()
        secondary.linkUp(primary.local.accountId, Hello(name = "A", devices = 3, features = Hello.FEATURE_DEVICE_LISTS))
        assertEquals(FrameType.DEVICES_REQUEST, sent.single().second)
        // Das Hauptgerät beliefert auch das eben entfernte Gerät – sonst erführe es nie, dass es raus ist.
        sent.clear()
        primary.frame(dKey, FrameType.DEVICES_REQUEST, ByteArray(0))
        val (to, type, body) = sent.single()
        assertEquals(dKey, to)
        assertEquals(FrameType.DEVICES, type)
        secondary.frame(primary.local.accountId, FrameType.DEVICES, body)
        assertTrue(secondary.removed.value)
        // Verbindet sich das entfernte Gerät mit alter Version, schickt das Hauptgerät die Liste von sich aus.
        sent.clear()
        primary.linkUp(dKey, Hello(name = "A", devices = 2, features = Hello.FEATURE_DEVICE_LISTS, account = account.publicKey))
        assertEquals(listOf(dKey to FrameType.DEVICES), sent.map { it.first to it.second })
    }

    @Test
    fun contactsFindTheSecondaryThroughItsHello() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        val list = (add(d) as DeviceLists.Change.Done).list
        // Bei einem Kontakt des Kontos: Das Zweitgerät meldet sich, seine Liste ist noch unbekannt.
        val contactStore = MemoryDeviceListStore().apply { contacts[account.publicKey.toHex()] = false }
        val contact = lists(contactStore, LocalIdentity.primary(KeyPair.generate()))
        sent.clear()
        contact.linkUp(dKey, Hello(name = "A", devices = 2, features = Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE, account = account.publicKey))
        assertEquals(listOf(dKey to FrameType.DEVICES_REQUEST), sent.map { it.first to it.second })
        assertEquals(dKey, contact.accountOf(dKey))
        contact.frame(dKey, FrameType.DEVICES, DeviceListCodec.encode(list.signed))
        assertEquals(account.publicKey.toHex(), contact.accountOf(dKey))
        assertEquals(listOf(account.publicKey.toHex(), dKey), contact.targetsFor(account.publicKey.toHex()).keys)
        // Wer nur behauptet, zu einem Konto zu gehören, wird nicht zugeordnet.
        val liar = KeyPair.generate().publicKey.toHex()
        contact.frame(liar, FrameType.DEVICES, DeviceListCodec.encode(list.signed))
        assertEquals(liar, contact.accountOf(liar))
    }

    @Test
    fun aSecondaryCanAskToLeave() = runBlocking {
        primary.ensureOwn()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        add(d)
        // Fremde Geräte können niemanden abmelden.
        primary.onOwnDevicePayload(KeyPair.generate().publicKey.toHex(), Payload.DeviceLeave(1))
        assertEquals(2L, primary.ownVersion())
        primary.onOwnDevicePayload(dKey, Payload.DeviceLeave(1))
        assertEquals(3L, primary.ownVersion())
        assertTrue(primary.isRevokedDevice(dKey))
    }

    @Test
    fun aMessageFromASecondaryBeforeItsListIsAssignedToTheAccount() = runBlocking {
        // Reihenfolge-Problem: Die erste Nachricht des Zweitgeräts kommt an, bevor der Kontakt die Liste hat.
        primary.ensureOwn()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        val list = (add(d) as DeviceLists.Change.Done).list
        val secondaryStore = MemoryDeviceListStore()
        val secondary = lists(secondaryStore, LocalIdentity.secondary(account.publicKey, d))
        secondary.adoptOwn(list.signed)
        val contactKey = KeyPair.generate()
        val contactId = contactKey.publicKey.toHex()
        // Das Zweitgerät legt seine Liste bei, solange der Kontakt sie nicht bestätigt hat.
        val attached = secondary.senderListFor(contactId)
        assertNotNull(attached)
        attached!!
        val text = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, text = "Hallo"))
        val plan = DeviceEnvelopes.plan(DeliveryTargets.single(contactId), text, DeviceEnvelopes.Sender(secondary.ownVersion(), attached.signed))
        val (to, bytes) = plan.single()
        assertEquals(contactId, to)
        val hull = Codec.decodePayload(bytes) as Payload.FromDevice
        // Beim Kontakt: erst die Liste, dann der Inhalt – das Gerät gehört zum Konto, kein Kontakt für den Geräteschlüssel.
        val contactStore = MemoryDeviceListStore().apply { contacts[account.publicKey.toHex()] = false }
        val contact = lists(contactStore, LocalIdentity.primary(contactKey))
        assertEquals(account.publicKey.toHex(), DeviceEnvelopes.senderOf(contact, dKey, hull))
        assertEquals("Hallo", (DeviceEnvelopes.unwrap(hull) as Payload.Message).text)
        // Ohne Liste und ohne Zuordnung: verwerfen statt einen Kontakt für den Geräteschlüssel anzulegen.
        val stranger = lists(MemoryDeviceListStore(), LocalIdentity.primary(KeyPair.generate()))
        val bare = hull.copy(listBody = null, listSig = null)
        assertNull(DeviceEnvelopes.senderOf(stranger, dKey, bare))
        // Hat der Kontakt bestätigt, geht die Liste nicht mehr mit.
        secondary.markSent(contactId, list.version, "e1")
        secondary.onEnvelopeDelivered("e1")
        assertNull(secondary.senderListFor(contactId))
        // Hauptgeräte nutzen die Absender-Hülle nie.
        assertNull(primary.senderListFor(contactId))
    }

    @Test
    fun theSenderHullGoesEvenToSingleDeviceAccounts() {
        val text = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, text = "x"))
        val one = DeliveryTargets.single("a".repeat(64))
        // Ohne Zweitgerät: dieselben Bytes wie vor den Mehrgeräten.
        assertTrue(DeviceEnvelopes.plan(one, text).single().second.contentEquals(text))
        // Vom Zweitgerät: immer in der Absender-Hülle – ältere Versionen verwerfen sie.
        val hull = Codec.decodePayload(DeviceEnvelopes.plan(one, text, DeviceEnvelopes.Sender(4, null)).single().second)
        assertTrue(hull is Payload.FromDevice)
        assertEquals(0L, (hull as Payload.FromDevice).listVersion)
        assertEquals(4L, hull.senderVersion)
        // Mehrere Geräte beim Empfänger: je Gerät ein Umschlag, Version der Empfängerliste darin.
        val two = DeliveryTargets("a".repeat(64), listOf("a".repeat(64), "b".repeat(64)), 7)
        val plans = DeviceEnvelopes.plan(two, text, DeviceEnvelopes.Sender(4, null))
        assertEquals(2, plans.size)
        assertEquals(7L, (Codec.decodePayload(plans[0].second) as Payload.FromDevice).listVersion)
        // Verschachtelte Hüllen gelten nicht.
        val nested = Payload.FromDevice(0, plans[0].second, 4)
        assertNull(DeviceEnvelopes.unwrap(nested))
    }
}
