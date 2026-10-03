package eu.threedns.meshup.devices

import android.util.Log
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Verteilt eine geänderte eigene Geräteliste (Hauptgerät, Mehrgeräte Phase 2) wie in Phase 1 – nur an Kontakte und
 * Gruppenmitglieder (Entscheidung 10), aber sofort statt erst mit der nächsten Nachricht: Ein Widerruf soll schnell
 * wirken.
 *
 * 1. Verbundene Kontakte, eigene und eben entfernte Geräte bekommen sie gleich über die Verbindung (FrameType.DEVICES).
 * 2. Eigene Geräte – auch das eben entfernte, das so erfährt, dass es nicht mehr dazugehört – per Umschlag.
 * 3. Gespeicherte Kontakte und Mitglieder eigener Gruppen per Umschlag, solange sie die Version nicht bestätigt haben
 *    (Outbox.deviceListIfNeeded).
 */
class DeviceListDistribution(
    private val lists: DeviceLists,
    private val db: AppDatabase,
    private val outbox: Outbox,
    private val engine: () -> MeshEngine,
    private val scope: CoroutineScope,
) {
    fun publish(list: VerifiedDeviceList, dropped: Set<String>) {
        scope.launch {
            runCatching { distribute(list, dropped) }.onFailure { Log.w(TAG, "Geräteliste verteilen", it) }
        }
    }

    private suspend fun distribute(list: VerifiedDeviceList, dropped: Set<String>) {
        val me = lists.local
        var direct = 0
        for (peer in engine().connectedKeys()) if (lists.pushTo(peer, dropped)) direct++
        val own = (list.devices.map { it.key } + dropped).distinct().filter { it != me.deviceId && it != me.accountId }
        for (key in own) outbox.announce(outbox.seal(key, Payload.DeviceList.of(list.signed)))
        val contacts = (db.contacts().savedUnblocked().map { it.key } + db.groups().activeMemberKeys())
            .distinct().filter { it != me.accountId && !lists.isOwnDevice(it) }
        var queued = 0
        for (key in contacts) {
            val ids = outbox.deviceListIfNeeded(key)
            if (ids.isNotEmpty()) {
                outbox.announce(ids)
                queued++
            }
        }
        Log.i(TAG, "Geräteliste Version ${list.version} verteilt: $direct direkt, ${own.size} eigene Geräte, $queued Kontakte per Umschlag")
    }

    private companion object {
        const val TAG = "Devices"
    }
}
