package eu.threedns.meshup.devices

import androidx.room3.withWriteTransaction
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.DeviceListEntity
import eu.threedns.meshup.data.db.DeviceListShareEntity
import eu.threedns.meshup.data.db.RevokedDeviceEntity
import kotlinx.coroutines.flow.Flow

/** Gerätelisten in der Datenbank (Tabellen seit Version 14). */
class RoomDeviceListStore(private val db: AppDatabase) : DeviceListStore {
    private val dao = db.deviceLists()

    override suspend fun list(account: String) = dao.list(account)
    override suspend fun allLists() = dao.allLists()
    override suspend fun allDevices() = dao.allDevices()
    override suspend fun devicesOf(account: String) = dao.devicesOf(account)
    override suspend fun revokedOf(account: String) = dao.revokedOf(account)
    override suspend fun revokedDevices() = dao.revokedDevices()
    override suspend fun ownerOf(key: String) = dao.ownerOf(key)

    override suspend fun replace(list: DeviceListEntity, devices: List<DeviceEntity>, revoked: List<RevokedDeviceEntity>) {
        db.withWriteTransaction {
            dao.upsertList(list)
            dao.deleteDevices(list.accountKey)
            dao.insertDevices(devices)
            dao.insertRevoked(revoked)
        }
    }

    override suspend fun share(account: String) = dao.share(account)
    override suspend fun upsertShare(share: DeviceListShareEntity) = dao.upsertShare(share)
    override suspend fun confirmEnvelope(envelopeId: String) = dao.confirmEnvelope(envelopeId)
    override suspend fun contactBlocked(account: String) = db.contacts().get(account)?.blocked
    override suspend fun envelopeExists(id: String) = db.envelopes().existingIds(listOf(id)).isNotEmpty()
    override fun observeDevices(account: String): Flow<List<DeviceEntity>> = dao.observeDevices(account)
}
