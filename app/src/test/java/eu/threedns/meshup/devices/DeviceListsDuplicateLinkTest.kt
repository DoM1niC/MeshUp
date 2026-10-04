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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Feinschliff zu Phase 8 („ersetzt“ im selben WLAN): Listenvergleich über eine zweite, überflüssige Verbindung desselben
 * Schlüssels, die eine andere Version der Liste ihres Kontos nennt – über genau diese Verbindung, bevor sie getrennt wird.
 */
class DeviceListsDuplicateLinkTest {
    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val b = KeyPair.generate()
    private val bId = b.publicKey.toHex()
    private var now = 1_790_000_000_000L
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val sent = mutableListOf<Triple<String, Int, ByteArray>>()

    private fun lists(store: DeviceListStore, local: LocalIdentity) = DeviceLists(store, local, DeviceKind.PHONE, scope, send = { peer, type, body ->
        sent += Triple(peer, type, body)
        true
    }, clock = { now })

    private fun proof(k: KeyPair) = DeviceListCodec.proof(k.privateKey, account.publicKey)

    private val primary = lists(MemoryDeviceListStore(), LocalIdentity.primary(account))

    @Test
    fun aDuplicateConnectionWithAnOlderListGetsTheStoredOneOverThatVeryConnection() = runBlocking {
        primary.ensureOwn()
        val v2 = (primary.addDevice(bId, DeviceKind.PHONE, proof(b)) as DeviceLists.Change.Done).list
        val contactStore = MemoryDeviceListStore().apply { contacts[accountId] = false }
        val contact = lists(contactStore, LocalIdentity.primary(KeyPair.generate()))
        assertTrue(contact.receive(accountId, v2.signed))
        // Zweite Verbindung desselben Schlüssels mit Liste 1 (das ersetzte Hauptgerät): über genau diese Verbindung zurück.
        val overDuplicate = mutableListOf<Pair<Int, ByteArray>>()
        sent.clear()
        contact.duplicateLinkUp(accountId, Hello(name = "A", devices = 1, features = Hello.FEATURE_DEVICE_LISTS)) { type, body ->
            overDuplicate += type to body
            true
        }
        assertTrue("nicht über die bestehende Verbindung", sent.isEmpty())
        val (type, body) = overDuplicate.single()
        assertEquals(FrameType.DEVICES, type)
        assertArrayEquals(v2.signed.body, DeviceListCodec.decode(body)!!.body)
        // Nicht ständig.
        overDuplicate.clear()
        contact.duplicateLinkUp(accountId, Hello(name = "A", devices = 1, features = Hello.FEATURE_DEVICE_LISTS)) { t, b -> overDuplicate += t to b; true }
        assertTrue(overDuplicate.isEmpty())
        // Gleiche Version (ein Gerät, zwei Verbindungen) oder ohne Gerätelisten: nichts.
        now += 60_000
        contact.duplicateLinkUp(accountId, Hello(name = "A", devices = 2, features = Hello.FEATURE_DEVICE_LISTS)) { t, b -> overDuplicate += t to b; true }
        contact.duplicateLinkUp(accountId, Hello(name = "A", devices = 1)) { t, b -> overDuplicate += t to b; true }
        assertTrue(overDuplicate.isEmpty())
    }

    @Test
    fun aDuplicateConnectionWithANewerListIsAskedAndTheStaleOneLearnsOfIt() = runBlocking {
        primary.ensureOwn()
        val v1 = primary.own!!
        val v2 = (primary.addDevice(bId, DeviceKind.PHONE, proof(b)) as DeviceLists.Change.Done).list
        val contactStore = MemoryDeviceListStore().apply { contacts[accountId] = false }
        val contact = lists(contactStore, LocalIdentity.primary(KeyPair.generate()))
        assertTrue(contact.receive(accountId, v1.signed))
        // Die überflüssige Verbindung nennt Liste 2: dort anfragen.
        val overDuplicate = mutableListOf<Int>()
        contact.duplicateLinkUp(accountId, Hello(name = "A", devices = 2, features = Hello.FEATURE_DEVICE_LISTS)) { t, _ -> overDuplicate += t; true }
        assertEquals(listOf(FrameType.DEVICES_REQUEST), overDuplicate)
        // Sie kommt über diese Verbindung: übernommen – und an das Gerät der bestehenden Verbindung (es nannte Liste 1) zurück.
        sent.clear()
        contact.duplicateFrame(accountId, FrameType.DEVICES, DeviceListCodec.encode(v2.signed)) { _, _ -> true }
        assertEquals(2L, contact.versionOf(accountId))
        val (to, type, body) = sent.single()
        assertEquals(accountId, to)
        assertEquals(FrameType.DEVICES, type)
        assertArrayEquals(v2.signed.body, DeviceListCodec.decode(body)!!.body)
    }
}
