package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.DeviceListEntity
import eu.threedns.meshup.data.db.DeviceListShareEntity
import eu.threedns.meshup.data.db.RevokedDeviceEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Speicher wie die Datenbank, nur im RAM – mit denselben Regeln (Geräteschlüssel als Primärschlüssel, IGNORE). */
internal class MemoryDeviceListStore : DeviceListStore {
    val lists = HashMap<String, DeviceListEntity>()
    val devices = MutableStateFlow<Map<String, DeviceEntity>>(emptyMap())

    /** In Reihenfolge des Eintragens – revokedOf liefert die neuesten zuerst, wie die Abfrage in der Datenbank. */
    val revoked = LinkedHashMap<Pair<String, String>, RevokedDeviceEntity>()
    val shares = HashMap<String, DeviceListShareEntity>()

    /** Kontakte: Schlüssel → blockiert. */
    val contacts = HashMap<String, Boolean>()
    val envelopes = HashSet<String>()

    override suspend fun list(account: String) = lists[account]
    override suspend fun allLists() = lists.values.toList()
    override suspend fun allDevices() = devices.value.values.toList()
    override suspend fun devicesOf(account: String) = devices.value.values.filter { it.accountKey == account }
    override suspend fun revokedOf(account: String) = revoked.values.filter { it.accountKey == account }.map { it.deviceKey }.reversed()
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
