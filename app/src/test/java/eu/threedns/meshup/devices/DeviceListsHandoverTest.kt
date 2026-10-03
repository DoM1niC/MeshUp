package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gerätelisten in Phase 8: Liste für die Übertragung, Übernahme (aus dem Backup), neue Liste nach dem Wiederherstellen
 * und wie ein früheres Hauptgerät davon erfährt – über eigene Geräte und über Kontakte.
 */
class DeviceListsHandoverTest {
    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val n = KeyPair.generate()
    private val nId = n.publicKey.toHex()
    private val d3 = KeyPair.generate()
    private val d3Id = d3.publicKey.toHex()
    private var now = 1_790_000_000_000L
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val sent = mutableListOf<Triple<String, Int, ByteArray>>()

    private fun lists(store: DeviceListStore, local: LocalIdentity, kind: Int = DeviceKind.PHONE) = DeviceLists(store, local, kind, scope, send = { peer, type, body ->
        sent += Triple(peer, type, body)
        true
    }, clock = { now })

    private fun proof(k: KeyPair) = DeviceListCodec.proof(k.privateKey, account.publicKey)

    private val hStore = MemoryDeviceListStore()
    private val h = lists(hStore, LocalIdentity.primary(account))

    /** Hauptgerät mit dem Tablet N und dem Handy D3. */
    private suspend fun family(): VerifiedDeviceList {
        h.ensureOwn()
        h.addDevice(nId, DeviceKind.TABLET, proof(n))
        return (h.addDevice(d3Id, DeviceKind.PHONE, proof(d3)) as DeviceLists.Change.Done).list
    }

    @Test
    fun theTransferListIsSignedButNotAdoptedBeforeTheTargetConfirms() = runBlocking {
        family()
        val fresh = KeyPair.generate()
        val list = h.transferList(nId, fresh.publicKey, proof(fresh))!!
        assertEquals(4L, list.version)
        assertEquals(3L, h.ownVersion())
        assertEquals(DeviceKind.TABLET, list.devices.single { it.primary }.kind)
        assertTrue(nId in list.revoked)
        // Nur an ein Handy oder Tablet der Liste, nie an das Hauptgerät selbst oder ein fremdes Gerät.
        assertNull(h.transferList(accountId, fresh.publicKey, proof(fresh)))
        assertNull(h.transferList(KeyPair.generate().publicKey.toHex(), fresh.publicKey, proof(fresh)))
        // Ein Zweitgerät kann nicht übertragen.
        val secondary = lists(MemoryDeviceListStore(), LocalIdentity.secondary(account.publicKey, n))
        assertNull(secondary.transferList(d3Id, fresh.publicKey, proof(fresh)))
    }

    @Test
    fun anotherSecondaryFollowsTheTransferWithoutNoticing() = runBlocking {
        val v3 = family()
        val fresh = KeyPair.generate()
        val v4 = h.transferList(nId, fresh.publicKey, proof(fresh))!!
        val d3Store = MemoryDeviceListStore()
        val other = lists(d3Store, LocalIdentity.secondary(account.publicKey, d3))
        other.adoptOwn(v3.signed)
        // Das bisherige Hauptgerät meldet sich mit dem frischen Schlüssel und überbringt die neue Liste.
        assertTrue(other.receive(fresh.publicKey.toHex(), v4.signed))
        assertEquals(4L, other.ownVersion())
        assertFalse(other.removed.value)
        // Hauptgerät ist weiter A – jetzt auf dem Tablet; das bisherige ist ein Gerät des Kontos, das alte Tablet widerrufen.
        assertEquals(accountId, other.primaryDevice())
        assertTrue(other.isOwnDevice(fresh.publicKey.toHex()))
        assertTrue(other.isRevokedDevice(nId))
    }

    @Test
    fun theTargetHandsTheTransferListToTheGuardInsteadOfBeingRemoved() = runBlocking {
        val v3 = family()
        val fresh = KeyPair.generate()
        val v4 = h.transferList(nId, fresh.publicKey, proof(fresh))!!
        val target = lists(MemoryDeviceListStore(), LocalIdentity.secondary(account.publicKey, n), DeviceKind.TABLET)
        target.adoptOwn(v3.signed)
        val seen = mutableListOf<Long>()
        target.ownListGuard = { _, list ->
            seen += list.version
            Handover.confirmsTransfer(list, fresh.publicKey.toHex(), nId)
        }
        assertFalse(target.receive(fresh.publicKey.toHex(), v4.signed))
        assertEquals(listOf(4L), seen)
        assertEquals(3L, target.ownVersion())
        assertFalse(target.removed.value)
        // Ohne laufende Übertragung (der Wächter sagt nein) wäre es „entfernt“ wie bisher.
        target.ownListGuard = { _, _ -> false }
        assertTrue(target.receive(fresh.publicKey.toHex(), v4.signed))
        assertTrue(target.removed.value)
    }

    @Test
    fun aPrimaryHandsEveryHigherOwnListToTheGuardWhoeverBringsIt() = runBlocking {
        family()
        val seen = mutableListOf<Pair<String, Long>>()
        h.ownListGuard = { from, list ->
            seen += from to list.version
            true
        }
        // Ein anderes Gerät hat mit A übernommen (Version aus der Uhrzeit); ein Kontakt überbringt die Liste.
        val takeover = DeviceListCodec.sign(account.privateKey, Handover.becomePrimaryBody(DeviceListCodec.decodeBody(h.own!!.signed.body), account.publicKey, DeviceKind.TABLET, 1, n.publicKey, 1_790_000_000, now))
        val contact = KeyPair.generate().publicKey.toHex()
        assertFalse(h.receive(contact, takeover))
        assertEquals(listOf(contact to 1_790_000_000L), seen)
        // Die eigene Liste bleibt die eigene; ältere bzw. gefälschte Listen erreichen den Wächter gar nicht.
        assertEquals(3L, h.ownVersion())
        val forged = DeviceListCodec.sign(KeyPair.generate().privateKey, DeviceListCodec.decodeBody(takeover.body)!!)
        assertFalse(h.receive(contact, forged))
        assertFalse(h.receive(contact, h.own!!.signed))
        assertEquals(1, seen.size)
    }

    @Test
    fun aPrimaryAsksItsOwnDevicesWhenTheyKnowANewerList() = runBlocking {
        family()
        sent.clear()
        h.linkUp(d3Id, Hello(name = "D3", devices = 1_790_000_000, features = Hello.FEATURE_DEVICE_LISTS, account = account.publicKey))
        assertEquals(listOf(d3Id to FrameType.DEVICES_REQUEST), sent.map { it.first to it.second })
    }

    @Test
    fun contactsReturnTheNewerListToAStaleDeviceOfTheAccount() = runBlocking {
        val v3 = family()
        val contactKey = KeyPair.generate()
        val contactStore = MemoryDeviceListStore().apply { contacts[accountId] = false }
        val contact = lists(contactStore, LocalIdentity.primary(contactKey))
        assertTrue(contact.receive(accountId, v3.signed))
        // Das (frühere) Hauptgerät verbindet sich mit einer älteren Liste: Der Kontakt gibt ihm die neueste zurück.
        sent.clear()
        contact.linkUp(accountId, Hello(name = "A", devices = 1, features = Hello.FEATURE_DEVICE_LISTS))
        val (to, type, body) = sent.single()
        assertEquals(accountId, to)
        assertEquals(FrameType.DEVICES, type)
        assertArrayEquals(v3.signed.body, DeviceListCodec.decode(body)!!.body)
        // Nicht ständig: höchstens alle 30 Sekunden.
        sent.clear()
        contact.linkUp(accountId, Hello(name = "A", devices = 1, features = Hello.FEATURE_DEVICE_LISTS))
        assertTrue(sent.isEmpty())
        // Wer nur behauptet, zum Konto zu gehören, bekommt nichts (die Liste geht nur an Kontakte und ihre Geräte).
        val liar = KeyPair.generate().publicKey.toHex()
        contact.linkUp(liar, Hello(name = "?", devices = 1, features = Hello.FEATURE_DEVICE_LISTS, account = account.publicKey))
        assertTrue(sent.isEmpty())
        // Gleiche Version: nichts zu tun.
        sent.clear()
        now += 60_000
        contact.linkUp(accountId, Hello(name = "A", devices = 3, features = Hello.FEATURE_DEVICE_LISTS))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aSecondaryTakesOverWithAVersionBeyondEverythingAndRevokesItsOldKey() = runBlocking {
        val v3 = family()
        val nStore = MemoryDeviceListStore()
        val asSecondary = lists(nStore, LocalIdentity.secondary(account.publicKey, n), DeviceKind.TABLET)
        asSecondary.adoptOwn(v3.signed)
        // Nach dem Neustart mit A aus dem Backup: Hauptgerät (D0 = A) auf derselben Datenbank.
        val taker = lists(nStore, LocalIdentity.primary(account), DeviceKind.TABLET)
        taker.load()
        taker.ensureOwn()
        val list = taker.becomePrimary(null, previous = nId)!!
        assertEquals(1_790_000_000L, list.version)
        assertEquals(1_790_000_000L, taker.ownVersion())
        val primary = list.devices.single { it.primary }
        assertEquals(accountId, primary.key)
        assertEquals(DeviceKind.TABLET, primary.kind)
        assertTrue(nId in list.revoked)
        assertTrue(list.devices.any { it.key == d3Id })
        // Kontakte übernehmen sie – auch wenn das alte Hauptgerät nach dem Backup noch Version 5 signiert hätte.
        val contactStore = MemoryDeviceListStore().apply { contacts[accountId] = false }
        val contact = lists(contactStore, LocalIdentity.primary(KeyPair.generate()))
        assertTrue(contact.receive(accountId, v3.signed))
        assertTrue(contact.receive(accountId, list.signed))
        val stale = DeviceListCodec.sign(account.privateKey, DeviceListCodec.decodeBody(v3.signed.body)!!.copy(version = 5))
        assertFalse(contact.receive(accountId, stale))
        assertEquals(1_790_000_000L, contact.versionOf(accountId))
        // Das alte Hauptgerät erfährt es (hier über D3) und gibt es an seinen Wächter: ersetzt.
        var replaced: Long? = null
        h.ownListGuard = { _, l ->
            replaced = l.version
            true
        }
        h.receive(d3Id, list.signed)
        assertEquals(1_790_000_000L, replaced)
    }

    @Test
    fun aForcedTakeoverKeepsTheFreshKeyOfTheOldPrimary() = runBlocking {
        val v3 = family()
        val fresh = KeyPair.generate()
        val v4 = h.transferList(nId, fresh.publicKey, proof(fresh))!!
        val nStore = MemoryDeviceListStore()
        lists(nStore, LocalIdentity.secondary(account.publicKey, n), DeviceKind.TABLET).adoptOwn(v3.signed)
        val taker = lists(nStore, LocalIdentity.primary(account), DeviceKind.TABLET)
        taker.load()
        taker.ensureOwn()
        val list = taker.becomePrimary(v4.signed, previous = nId)!!
        assertTrue(list.version > v4.version)
        assertTrue(list.devices.any { it.key == fresh.publicKey.toHex() })
        assertTrue(Handover.confirmsTransfer(list, fresh.publicKey.toHex(), nId))
    }

    @Test
    fun afterRestoringABackupTheListBeatsWhatTheOldPrimarySignedLater() = runBlocking {
        family()
        // Backup bei Version 3; das alte Hauptgerät koppelt danach noch ein Gerät (Version 4).
        val backup = MemoryDeviceListStore().apply {
            lists.putAll(hStore.lists)
            devices.value = hStore.devices.value
        }
        val e = KeyPair.generate()
        val v4 = (h.addDevice(e.publicKey.toHex(), DeviceKind.PHONE, proof(e)) as DeviceLists.Change.Done).list
        val restored = lists(backup, LocalIdentity.primary(account))
        restored.load()
        restored.ensureOwn()
        assertEquals(3L, restored.ownVersion())
        val list = restored.becomePrimary(null, previous = null)!!
        assertTrue(list.version > v4.version)
        val contactStore = MemoryDeviceListStore().apply { contacts[accountId] = false }
        val contact = lists(contactStore, LocalIdentity.primary(KeyPair.generate()))
        assertTrue(contact.receive(accountId, v4.signed))
        assertTrue(contact.receive(accountId, list.signed))
        assertNotNull(contact.observe(accountId))
    }
}
