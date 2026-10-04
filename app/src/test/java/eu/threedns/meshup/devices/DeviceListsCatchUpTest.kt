package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: Gerätelisten und die Nachlieferung – das Gerät, das gerade gekoppelt wird, bekommt den Abgleich ab
 * dem Schnappschuss vorab ([DeviceLists.syncDevices]).
 */
class DeviceListsCatchUpTest {
    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val b = KeyPair.generate()
    private val bId = b.publicKey.toHex()
    private val c = KeyPair.generate()
    private val cId = c.publicKey.toHex()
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
    fun theDeviceBeingPairedGetsTheSyncFromTheSnapshotOn() = runBlocking {
        primary.ensureOwn()
        // Nur ein Gerät: niemand bekommt den Abgleich.
        assertTrue(primary.syncDevices().isEmpty())
        // Kopplung mit C läuft (ab dem Schnappschuss): C bekommt ihn vorab, obwohl es noch nicht in der Liste steht.
        primary.pairingDevice = cId
        assertEquals(listOf(cId), primary.syncDevices())
        assertTrue(primary.otherOwnDevices().isEmpty())
        // Mit einem Zweitgerät B: beide.
        primary.addDevice(bId, DeviceKind.PHONE, proof(b))
        assertEquals(listOf(bId, cId), primary.syncDevices())
        // C ist fertig gekoppelt (steht in der Liste): nicht doppelt.
        primary.addDevice(cId, DeviceKind.PHONE, proof(c))
        assertEquals(listOf(bId, cId).sorted(), primary.syncDevices().sorted())
        assertEquals(2, primary.syncDevices().size)
        // Kopplung vorbei.
        primary.pairingDevice = null
        assertEquals(primary.otherOwnDevices(), primary.syncDevices())
    }

    @Test
    fun onlyThePrimaryHandsTheSyncToADeviceBeingPaired() = runBlocking {
        primary.ensureOwn()
        val withB = (primary.addDevice(bId, DeviceKind.PHONE, proof(b)) as DeviceLists.Change.Done).list
        val secondary = lists(MemoryDeviceListStore(), LocalIdentity.secondary(account.publicKey, b))
        secondary.adoptOwn(withB.signed)
        secondary.pairingDevice = cId
        assertEquals(listOf(accountId), secondary.syncDevices())
        // Nie an sich selbst.
        primary.pairingDevice = accountId
        assertEquals(listOf(bId), primary.syncDevices())
    }
}
