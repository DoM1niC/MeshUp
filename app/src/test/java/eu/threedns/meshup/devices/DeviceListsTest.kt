package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.DeviceListEntity
import eu.threedns.meshup.data.db.DeviceListShareEntity
import eu.threedns.meshup.data.db.RevokedDeviceEntity
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speicher wie die Datenbank, nur im RAM – mit denselben Regeln (Geräteschlüssel als Primärschlüssel, IGNORE). */
private class MemoryStore : DeviceListStore {
    val lists = HashMap<String, DeviceListEntity>()
    val devices = MutableStateFlow<Map<String, DeviceEntity>>(emptyMap())
    val revoked = HashMap<Pair<String, String>, RevokedDeviceEntity>()
    val shares = HashMap<String, DeviceListShareEntity>()

    /** Kontakte: Schlüssel → blockiert. */
    val contacts = HashMap<String, Boolean>()
    val envelopes = HashSet<String>()

    override suspend fun list(account: String) = lists[account]
    override suspend fun allLists() = lists.values.toList()
    override suspend fun allDevices() = devices.value.values.toList()
    override suspend fun devicesOf(account: String) = devices.value.values.filter { it.accountKey == account }
    override suspend fun revokedOf(account: String) = revoked.values.filter { it.accountKey == account }.map { it.deviceKey }
    override suspend fun revokedDevices() = revoked.values.filter { it.wasDevice }.map { it.deviceKey }
    override suspend fun ownerOf(key: String) =
        devices.value[key]?.accountKey ?: revoked.values.firstOrNull { it.deviceKey == key && it.wasDevice }?.accountKey

    override suspend fun replace(list: DeviceListEntity, devices: List<DeviceEntity>, revoked: List<RevokedDeviceEntity>) {
        lists[list.accountKey] = list
        val map = this.devices.value.filterValues { it.accountKey != list.accountKey }.toMutableMap()
        devices.forEach { map.putIfAbsent(it.deviceKey, it) }
        this.devices.value = map
        revoked.forEach { this.revoked.putIfAbsent(it.accountKey to it.deviceKey, it) }
    }

    override suspend fun share(account: String) = shares[account]
    override suspend fun upsertShare(share: DeviceListShareEntity) {
        shares[share.accountKey] = share
    }

    override suspend fun confirmEnvelope(envelopeId: String): Int {
        val hit = shares.values.filter { it.envelopeId == envelopeId }
        hit.forEach { shares[it.accountKey] = it.copy(ackedVersion = maxOf(it.ackedVersion, it.sentVersion), envelopeId = null) }
        return hit.size
    }

    override suspend fun contactBlocked(account: String) = contacts[account]
    override suspend fun envelopeExists(id: String) = id in envelopes
    override fun observeDevices(account: String): Flow<List<DeviceEntity>> =
        devices.map { map -> map.values.filter { it.accountKey == account } }
}

/** Gerätelisten im Zusammenspiel: eigene Liste, Anfragen über die Verbindung, Empfang, Zuordnung, Verteilen. */
class DeviceListsTest {
    private val me = KeyPair.generate()
    private val local = LocalIdentity.primary(me)
    private val store = MemoryStore()
    private var now = 1_000_000L
    private val sent = mutableListOf<Triple<String, Int, ByteArray>>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val lists = newLists()

    private val ben = TestAccount()
    private val carol = TestAccount()

    private fun newLists() = DeviceLists(store, local, DeviceKind.PHONE, scope, send = { peer, type, body ->
        sent += Triple(peer, type, body)
        true
    }, clock = { now })

    private fun hello(version: Long, features: Int = Hello.FEATURE_DEVICE_LISTS) = Hello(name = "x", devices = version, features = features)

    @Test
    fun ownListIsTheAccountAsPrimary() = runBlocking {
        lists.ensureOwn()
        val own = assertNotNull(lists.own).let { lists.own!! }
        assertEquals(1L, own.version)
        assertEquals(1L, lists.ownVersion())
        assertEquals(listOf(local.accountId), own.devices.map { it.key })
        assertTrue(own.devices.single().primary)
        assertEquals(DeviceKind.PHONE, own.devices.single().kind)
        assertTrue(DeviceListRules.check(local.accountId, own.signed) is DeviceListRules.Check.Valid)
        // Beim nächsten Start bleibt sie, wie sie ist (keine neue Signatur, keine neue Version).
        val again = newLists()
        again.load()
        again.ensureOwn()
        assertEquals(1L, again.ownVersion())
        assertArrayEquals(own.signed.sig, again.own!!.signed.sig)
        // D0 = A: das eigene Gerät gehört zum eigenen Konto.
        assertEquals(local.accountId, lists.accountOf(local.deviceId))
    }

    @Test
    fun brokenOwnListIsReplacedWithAHigherVersion() = runBlocking {
        store.lists[local.accountId] = DeviceListEntity(local.accountId, 3, 0, byteArrayOf(1, 2), ByteArray(64), 0)
        lists.ensureOwn()
        assertEquals(4L, lists.ownVersion())
    }

    @Test
    fun withoutAListEverythingStaysAsBefore() {
        assertEquals(0L, lists.ownVersion())
        assertEquals(ben.id, lists.accountOf(ben.id))
        assertTrue(lists.targetsFor(ben.id).single)
        assertFalse(lists.isRevokedDevice(ben.id))
    }

    @Test
    fun contactsListIsRequestedOverTheLinkAndStored() = runBlocking {
        store.contacts[ben.id] = false
        lists.linkUp(ben.id, hello(1))
        assertEquals(FrameType.DEVICES_REQUEST, sent.single().second)
        lists.frame(ben.id, FrameType.DEVICES, DeviceListCodec.encode(ben.signed()))
        assertEquals(1L, lists.versionOf(ben.id))
        assertEquals(listOf(ben.id), lists.observe(ben.id).first().map { it.key })
        assertTrue(lists.targetsFor(ben.id).single)
        // Gleiche Version im nächsten Hello: nicht noch einmal fragen.
        sent.clear()
        lists.linkUp(ben.id, hello(1))
        assertTrue(sent.isEmpty())
        lists.linkUp(ben.id, hello(2))
        assertEquals(1, sent.size)
    }

    @Test
    fun strangersAndOlderVersionsAreNotAsked() = runBlocking {
        lists.linkUp(carol.id, hello(1)) // kein Kontakt
        store.contacts[ben.id] = false
        lists.linkUp(ben.id, hello(1, features = 0)) // ältere Version
        lists.linkUp(ben.id, hello(0)) // ohne Liste
        store.contacts[carol.id] = true
        lists.linkUp(carol.id, hello(1)) // blockiert
        assertTrue(sent.isEmpty())
    }

    @Test
    fun ownListGoesOnlyToContactsAndNotTooOften() = runBlocking {
        lists.ensureOwn()
        lists.frame(carol.id, FrameType.DEVICES_REQUEST, ByteArray(0)) // kein Kontakt
        store.contacts[carol.id] = true
        lists.frame(carol.id, FrameType.DEVICES_REQUEST, ByteArray(0)) // blockiert
        assertTrue(sent.isEmpty())
        store.contacts[ben.id] = false
        lists.frame(ben.id, FrameType.DEVICES_REQUEST, ByteArray(0))
        val (peer, type, body) = sent.single()
        assertEquals(ben.id, peer)
        assertEquals(FrameType.DEVICES, type)
        assertArrayEquals(lists.own!!.signed.body, DeviceListCodec.decode(body)!!.body)
        // Über die Verbindung ausgeliefert = bestätigt: In Umschlägen muss sie nicht mehr mit.
        assertEquals(1L, store.shares[ben.id]!!.ackedVersion)
        assertNull(lists.pendingFor(ben.id))
        // Dauerfragen: höchstens alle 30 s.
        lists.frame(ben.id, FrameType.DEVICES_REQUEST, ByteArray(0))
        assertEquals(1, sent.size)
        now += 31_000
        lists.frame(ben.id, FrameType.DEVICES_REQUEST, ByteArray(0))
        assertEquals(2, sent.size)
    }

    @Test
    fun severalDevicesAreMappedToTheAccountAndEachGetsAnEnvelope() = runBlocking {
        val d1 = KeyPair.generate()
        val d1Key = d1.publicKey.toHex()
        assertTrue(lists.receive(ben.id, ben.signed(version = 2, devices = listOf(ben.self(), ben.device(d1, kind = DeviceKind.TABLET)))))
        assertEquals(ben.id, lists.accountOf(d1Key))
        val targets = lists.targetsFor(ben.id)
        assertFalse(targets.single)
        assertEquals(listOf(ben.id, d1Key), targets.keys)
        assertEquals(2L, targets.listVersion)
        // Auch das Zweitgerät darf die Liste seines Kontos überbringen.
        val d2 = KeyPair.generate()
        assertTrue(lists.receive(d1Key, ben.signed(version = 3, devices = listOf(ben.self(), ben.device(d1), ben.device(d2)))))
        assertEquals(ben.id, lists.accountOf(d2.publicKey.toHex()))
    }

    @Test
    fun aListOnlyCountsFromItsAccountOrItsDevices() = runBlocking {
        // Carol reicht Bens Liste weiter: Absender passt nicht – nicht übernehmen.
        assertFalse(lists.receive(carol.id, ben.signed()))
        assertEquals(0L, lists.versionOf(ben.id))
        // Die eigene Liste kommt nie von außen.
        lists.ensureOwn()
        val forged = SignedDeviceList(lists.own!!.signed.body, lists.own!!.signed.sig)
        assertFalse(lists.receive(local.accountId, forged))
        // Von Blockierten nichts.
        store.contacts[ben.id] = true
        assertFalse(lists.receive(ben.id, ben.signed()))
    }

    @Test
    fun revokedDevicesSpeakForNobody() = runBlocking {
        val d1 = KeyPair.generate()
        val d1Key = d1.publicKey.toHex()
        assertTrue(lists.receive(ben.id, ben.signed(version = 1, devices = listOf(ben.self(), ben.device(d1)))))
        assertTrue(lists.receive(ben.id, ben.signed(version = 2, revoked = listOf(d1.publicKey))))
        assertTrue(lists.isRevokedDevice(d1Key))
        assertEquals(d1Key, lists.accountOf(d1Key))
        assertTrue(lists.targetsFor(ben.id).single)
        // Fällt der Widerruf später aus der Liste und taucht d1 wieder auf: bleibt gesperrt.
        assertTrue(lists.receive(ben.id, ben.signed(version = 3, devices = listOf(ben.self(), ben.device(d1)))))
        assertTrue(lists.isRevokedDevice(d1Key))
        assertTrue(lists.targetsFor(ben.id).single)
        // Ältere Liste: ignoriert.
        assertFalse(lists.receive(ben.id, ben.signed(version = 2)))
    }

    @Test
    fun revokingSomeoneElsesKeyDoesNotBlockIt() = runBlocking {
        // Carol „widerruft“ einen Schlüssel, den sie nie als Gerät hatte – Ben kann ihn danach trotzdem aufnehmen.
        val d1 = KeyPair.generate()
        assertTrue(lists.receive(carol.id, carol.signed(revoked = listOf(d1.publicKey))))
        assertFalse(lists.isRevokedDevice(d1.publicKey.toHex()))
        assertTrue(lists.receive(ben.id, ben.signed(devices = listOf(ben.self(), ben.device(d1)))))
        assertEquals(ben.id, lists.accountOf(d1.publicKey.toHex()))
    }

    @Test
    fun aDeviceKeyStaysWithItsFirstAccount() = runBlocking {
        val d1 = KeyPair.generate()
        val d1Key = d1.publicKey.toHex()
        assertTrue(lists.receive(ben.id, ben.signed(devices = listOf(ben.self(), ben.device(d1)))))
        // Dasselbe Gerät stimmt auch Carol zu: übernommen wird Carols Liste, d1 bleibt bei Ben.
        assertTrue(lists.receive(carol.id, carol.signed(devices = listOf(carol.self(), carol.device(d1)))))
        assertEquals(ben.id, lists.accountOf(d1Key))
        assertEquals(listOf(carol.id), lists.targetsFor(carol.id).keys)
        // Bens Kontoschlüssel kann niemand als Gerät ausgeben.
        store.contacts[ben.id] = false
        val bensKeyAsDevice = DeviceEntry(ben.keys.publicKey, DeviceKind.PHONE, 0, 1, DeviceListCodec.proof(ben.keys.privateKey, carol.keys.publicKey))
        assertTrue(lists.receive(carol.id, carol.signed(version = 2, devices = listOf(carol.self(), bensKeyAsDevice))))
        assertEquals(ben.id, lists.accountOf(ben.id))
    }

    @Test
    fun ownListRidesAlongInEnvelopesUntilConfirmed() = runBlocking {
        lists.ensureOwn()
        assertNull(lists.pendingFor(ben.id)) // noch kein Kontakt
        store.contacts[ben.id] = false
        assertEquals(1L, lists.pendingFor(ben.id)!!.version)
        lists.markSent(ben.id, 1, "e1")
        store.envelopes += "e1"
        assertNull(lists.pendingFor(ben.id)) // unterwegs
        store.envelopes -= "e1" // abgelaufen, ohne Quittung
        assertNotNull(lists.pendingFor(ben.id))
        lists.markSent(ben.id, 1, "e2")
        lists.onEnvelopeDelivered("e2")
        assertEquals(1L, store.shares[ben.id]!!.ackedVersion)
        assertNull(lists.pendingFor(ben.id))
        // Blockierte und das eigene Konto bekommen nichts.
        store.contacts[carol.id] = true
        assertNull(lists.pendingFor(carol.id))
        assertNull(lists.pendingFor(local.accountId))
    }

    @Test
    fun loadRestoresEverything() = runBlocking {
        lists.ensureOwn()
        val d1 = KeyPair.generate()
        val d2 = KeyPair.generate()
        lists.receive(ben.id, ben.signed(version = 1, devices = listOf(ben.self(), ben.device(d1), ben.device(d2))))
        lists.receive(ben.id, ben.signed(version = 2, devices = listOf(ben.self(), ben.device(d1)), revoked = listOf(d2.publicKey)))
        val fresh = newLists()
        fresh.load()
        assertEquals(1L, fresh.ownVersion())
        assertEquals(ben.id, fresh.accountOf(d1.publicKey.toHex()))
        assertTrue(fresh.isRevokedDevice(d2.publicKey.toHex()))
        assertEquals(2L, fresh.targetsFor(ben.id).listVersion)
        assertEquals(2, fresh.targetsFor(ben.id).keys.size)
    }
}
