package eu.threedns.meshup.devices

import android.util.Log
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.DeviceListEntity
import eu.threedns.meshup.data.db.DeviceListShareEntity
import eu.threedns.meshup.data.db.RevokedDeviceEntity
import eu.threedns.meshup.mesh.DeviceListHandler
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Was [DeviceLists] speichert und nachschlägt – in der App die Datenbank ([RoomDeviceListStore]), in Tests der RAM. */
interface DeviceListStore {
    suspend fun list(account: String): DeviceListEntity?
    suspend fun allLists(): List<DeviceListEntity>
    suspend fun allDevices(): List<DeviceEntity>
    suspend fun devicesOf(account: String): List<DeviceEntity>
    suspend fun revokedOf(account: String): List<String>

    /** Widerrufene Schlüssel, die hier als Gerät ihres Kontos bekannt waren. */
    suspend fun revokedDevices(): List<String>

    /** Wem ein Schlüssel als Gerät (oder widerrufenes Gerät) einer Liste schon gehört. */
    suspend fun ownerOf(key: String): String?

    /** Liste, ihre wirksamen Geräte und neue Widerrufe eines Kontos in einem Schritt ersetzen bzw. ergänzen. */
    suspend fun replace(list: DeviceListEntity, devices: List<DeviceEntity>, revoked: List<RevokedDeviceEntity>)

    suspend fun share(account: String): DeviceListShareEntity?
    suspend fun upsertShare(share: DeviceListShareEntity)
    suspend fun confirmEnvelope(envelopeId: String): Int

    /** Kontakt (auch Gruppenmitglied oder jemand, der geschrieben hat): blockiert? null = gar nicht bekannt. */
    suspend fun contactBlocked(account: String): Boolean?

    /** Liegt dieser eigene Umschlag noch im Speicher (unterwegs, nicht quittiert, nicht abgelaufen)? */
    suspend fun envelopeExists(id: String): Boolean

    fun observeDevices(account: String): Flow<List<DeviceEntity>>
}

/**
 * Gerätelisten (Mehrgeräte Phase 1): die eigene veröffentlichen, die der Kontakte prüfen und speichern,
 * Geräteschlüssel ihrem Konto zuordnen und sagen, an welche Geräte ein Inhalt geht.
 *
 * Verteilen: Das Hello nennt die Version der eigenen Liste ([ownVersion]); wer eine ältere hat, fragt über die
 * Verbindung nach ([FrameType.DEVICES_REQUEST]) und bekommt sie nur als Kontakt oder Gruppenmitglied
 * (Entscheidung 10). Zusätzlich geht sie in Umschlägen mit ([pendingFor], siehe data.Outbox), bis die
 * Zustellquittung sie bestätigt.
 *
 * Auf dem einzigen Gerät steht nur D0 = A als Hauptgerät in der Liste – Zustellung und Zuordnung bleiben dann
 * genau wie vor den Mehrgeräten.
 */
class DeviceLists(
    private val store: DeviceListStore,
    private val local: LocalIdentity,
    /** Art dieses Geräts (mesh.protocol.DeviceKind). */
    private val ownKind: Int,
    private val scope: CoroutineScope,
    /** Gerätelisten-Frame an ein verbundenes Gerät (MeshEngine.sendDevicesFrame). */
    private val send: (peerKey: String, type: Int, body: ByteArray) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) : DeviceListHandler {
    private val lock = Mutex()

    /** Geräteschlüssel → Konto, aus den wirksamen Geräten aller geprüften Listen. */
    private val accounts = ConcurrentHashMap<String, String>()

    /** Wirksame Geräte und Listenversion je Konto – für die Zustellung. */
    private val lists = ConcurrentHashMap<String, Pair<Long, List<ListedDevice>>>()

    /** Widerrufene Geräte: sprechen für niemanden mehr. */
    private val revoked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Wann ein Gerät zuletzt unsere Liste über die Verbindung bekam (gegen Dauerfragen). */
    private val served = ConcurrentHashMap<String, Long>()

    /** Die eigene, signierte Liste (nur auf dem Hauptgerät vorhanden). */
    @Volatile
    var own: VerifiedDeviceList? = null
        private set

    /** Version der eigenen Liste fürs Hello; 0 = keine. */
    fun ownVersion(): Long = own?.version ?: 0

    suspend fun load() {
        val versions = store.allLists().associate { it.accountKey to it.version }
        accounts.clear()
        lists.clear()
        store.allDevices().groupBy { it.accountKey }.forEach { (account, rows) ->
            rows.forEach { accounts[it.deviceKey] = account }
            lists[account] = (versions[account] ?: 0L) to rows.map { it.listed() }
        }
        revoked.clear()
        revoked += store.revokedDevices()
        own = store.list(local.accountId)?.let { stored(it) }
    }

    /**
     * Auf dem Hauptgerät die eigene Liste anlegen, falls es keine (gültige) gibt: D0 = A als Hauptgerät. Signiert
     * wird mit dem Kontoschlüssel; danach nennt das Hello ihre Version.
     */
    suspend fun ensureOwn() = lock.withLock {
        val account = local.account ?: return@withLock
        val stored = store.list(local.accountId)
        val valid = stored?.let { DeviceListRules.check(local.accountId, SignedDeviceList(it.body, it.signature)) as? DeviceListRules.Check.Valid }
        if (valid != null) {
            own = valid.list
            return@withLock
        }
        val now = clock()
        val body = DeviceListBody(
            format = DeviceListCodec.FORMAT,
            account = local.accountKey,
            version = (stored?.version ?: 0L) + 1,
            issuedAt = now,
            devices = listOf(DeviceEntry(local.device.publicKey, ownKind, DeviceEntry.PRIMARY, now)),
        )
        val signed = DeviceListCodec.sign(account.privateKey, body)
        val check = DeviceListRules.check(local.accountId, signed) as? DeviceListRules.Check.Valid ?: return@withLock
        // Eine neue eigene Liste ersetzt die alte ohne Rückfrage – es gibt nur dieses Hauptgerät.
        save(check.list, check.list.devices, emptySet(), emptySet())
        own = check.list
        Log.i(TAG, "Eigene Geräteliste Version ${check.list.version} angelegt (D0 = Konto)")
    }

    /** Konto hinter einem Geräteschlüssel; unbekannte Schlüssel und Hauptgeräte (D0 = A) bleiben, wie sie sind. */
    fun accountOf(deviceKey: String): String = accounts[deviceKey] ?: deviceKey

    /** Von seinem Konto widerrufenes Gerät – was es schickt, gilt nicht mehr. */
    fun isRevokedDevice(key: String): Boolean = key in revoked && !accounts.containsKey(key)

    /** An welche Geräte ein Inhalt für [account] geht. Ohne geprüfte Liste oder mit nur D0 = A: ein Umschlag wie bisher. */
    fun targetsFor(account: String): DeliveryTargets {
        val (version, devices) = lists[account] ?: return DeliveryTargets.single(account)
        return DeliveryTargets.of(account, devices, version)
    }

    /** Version der gespeicherten Liste eines Kontos, 0 = keine. */
    fun versionOf(account: String): Long = lists[account]?.first ?: 0

    /** Wirksame Geräte eines Kontos für die Kontaktinfo – leer, solange keine geprüfte Liste vorliegt. */
    fun observe(account: String): Flow<List<ListedDevice>> = store.observeDevices(account).map { rows -> rows.map { it.listed() } }

    /**
     * Liste von Gerät [fromDevice] (über eine Verbindung oder in einem Umschlag). Gilt nur, wenn sie von ihrem
     * Konto signiert ist und der Absender das Konto selbst oder eines seiner Geräte ist. true = übernommen.
     */
    suspend fun receive(fromDevice: String, signed: SignedDeviceList): Boolean = lock.withLock {
        val claimed = DeviceListCodec.decodeBody(signed.body)?.account?.takeIf { it.size == 32 }?.toHex() ?: return@withLock false
        // Die eigene Liste kommt nicht von außen (von eigenen Zweitgeräten erst mit Phase 2).
        if (claimed == local.accountId) return@withLock false
        if (store.contactBlocked(claimed) == true) return@withLock false
        val list = when (val check = DeviceListRules.check(claimed, signed)) {
            is DeviceListRules.Check.Valid -> check.list
            is DeviceListRules.Check.Invalid -> {
                Log.w(TAG, "Geräteliste von ${claimed.take(8)} abgelehnt: ${check.reason}")
                return@withLock false
            }
        }
        val sender = fromDevice == claimed || list.devices.any { it.key == fromDevice } || accounts[fromDevice] == claimed
        if (!sender) {
            Log.w(TAG, "Geräteliste von ${claimed.take(8)} kam von fremdem Gerät ${fromDevice.take(8)}")
            return@withLock false
        }
        apply(list)
    }

    private suspend fun apply(list: VerifiedDeviceList): Boolean {
        val account = list.account
        val current = store.list(account)?.let { stored(it) }
        val before = store.devicesOf(account).map { it.deviceKey }.toSet()
        val known = DeviceListRules.Known(current, store.revokedOf(account).toSet())
        val owners = (list.devices.map { it.key } + list.revoked + current?.devices.orEmpty().map { it.key })
            .distinct().associateWith { ownerOf(it) }
        return when (val decision = DeviceListRules.decide(list, known, owners::get)) {
            is DeviceListRules.Decision.Accept -> {
                val wasDevice = decision.newlyRevoked.filter { it in before }.toSet()
                save(list, decision.devices, decision.newlyRevoked, wasDevice)
                Log.i(TAG, "Geräteliste von ${account.take(8)} übernommen: Version ${list.version}, ${decision.devices.size} Gerät(e)")
                true
            }
            is DeviceListRules.Decision.Conflict -> {
                Log.w(TAG, "Geräteliste von ${account.take(8)} nicht übernommen: ${decision.reason}")
                false
            }
            else -> false
        }
    }

    /** Konto, dem [key] schon gehört: als Gerät einer Liste oder weil er selbst ein bekanntes Konto ist. */
    private suspend fun ownerOf(key: String): String? =
        store.ownerOf(key) ?: key.takeIf { it == local.accountId || store.contactBlocked(it) != null || store.list(it) != null }

    private suspend fun save(list: VerifiedDeviceList, devices: List<ListedDevice>, newlyRevoked: Set<String>, wasDevice: Set<String>) {
        val now = clock()
        val account = list.account
        store.replace(
            DeviceListEntity(account, list.version, list.issuedAt, list.signed.body, list.signed.sig, now),
            devices.map { DeviceEntity(it.key, account, it.kind, it.flags, it.addedAt) },
            newlyRevoked.map { RevokedDeviceEntity(account, it, now, wasDevice = it in wasDevice) },
        )
        accounts.entries.removeIf { it.value == account }
        // Wie in der Datenbank: Ein Schlüssel, der schon einem anderen Konto gehört, bleibt dort.
        devices.forEach { accounts.putIfAbsent(it.key, account) }
        lists[account] = list.version to devices
        revoked += wasDevice
    }

    /** Gespeicherte Liste – beim Speichern geprüft, hier nur gelesen. */
    private fun stored(entity: DeviceListEntity): VerifiedDeviceList? {
        val body = DeviceListCodec.decodeBody(entity.body) ?: return null
        return VerifiedDeviceList(
            account = entity.accountKey,
            version = entity.version,
            issuedAt = entity.issuedAt,
            devices = body.devices.map { ListedDevice(it.key.toHex(), it.kind, it.flags, it.addedAt) },
            revoked = body.revoked.map { it.toHex() },
            signed = SignedDeviceList(entity.body, entity.signature),
        )
    }

    // ---------------------------------------------------------------- Verteilen

    /**
     * Eigene Liste für [account], wenn sie mit dem nächsten Umschlag mitgehen soll: Kontakt (nicht blockiert), hat
     * die aktuelle Version noch nicht bestätigt, und kein Umschlag mit ihr ist mehr unterwegs.
     */
    suspend fun pendingFor(account: String): VerifiedDeviceList? {
        val mine = own ?: return null
        if (account == local.accountId || store.contactBlocked(account) != false) return null
        val share = store.share(account)
        if (share != null && share.ackedVersion >= mine.version) return null
        if (share != null && share.sentVersion >= mine.version && share.envelopeId != null && store.envelopeExists(share.envelopeId)) return null
        return mine
    }

    /** Liste in Version [version] ist im Umschlag [envelopeId] an [account] unterwegs. */
    suspend fun markSent(account: String, version: Long, envelopeId: String) {
        val share = store.share(account) ?: DeviceListShareEntity(account)
        store.upsertShare(share.copy(sentVersion = version, envelopeId = envelopeId))
    }

    /** Zustellquittung – trug der Umschlag die eigene Liste, hat der Kontakt sie jetzt. */
    suspend fun onEnvelopeDelivered(envelopeId: String) {
        store.confirmEnvelope(envelopeId)
    }

    private suspend fun markAcked(account: String, version: Long) {
        val share = store.share(account) ?: DeviceListShareEntity(account)
        if (share.ackedVersion < version) store.upsertShare(share.copy(ackedVersion = version))
    }

    // ---------------------------------------------------------------- Verbindungen

    override fun onDevicesLinkUp(peerKey: String, hello: Hello) {
        if (!hello.supports(Hello.FEATURE_DEVICE_LISTS) || hello.devices <= 0) return
        scope.launch { linkUp(peerKey, hello) }
    }

    override fun onDevicesFrame(peerKey: String, type: Int, body: ByteArray) {
        scope.launch { frame(peerKey, type, body) }
    }

    /** Hello nennt eine neuere Liste als die gespeicherte: anfragen (nur bei Kontakten). */
    suspend fun linkUp(peerKey: String, hello: Hello) {
        if (!hello.supports(Hello.FEATURE_DEVICE_LISTS)) return
        val account = accountOf(peerKey)
        if (account == local.accountId || store.contactBlocked(account) != false) return
        if (hello.devices > versionOf(account)) {
            Log.i(TAG, "Geräteliste von ${account.take(8)} angefragt (Version ${hello.devices}, gespeichert ${versionOf(account)})")
            send(peerKey, FrameType.DEVICES_REQUEST, ByteArray(0))
        }
    }

    suspend fun frame(peerKey: String, type: Int, body: ByteArray) {
        when (type) {
            FrameType.DEVICES_REQUEST -> serve(peerKey)
            FrameType.DEVICES -> DeviceListCodec.decode(body)?.let { receive(peerKey, it) }
        }
    }

    /** Eigene Liste an ein verbundenes Gerät – nur an Kontakte und Gruppenmitglieder, höchstens alle 30 s. */
    private suspend fun serve(peerKey: String) {
        val mine = own ?: return
        val account = accountOf(peerKey)
        if (account == local.accountId || store.contactBlocked(account) != false) return
        val now = clock()
        val last = served[peerKey]
        if (last != null && now - last in 0 until SERVE_INTERVAL_MS) return
        served[peerKey] = now
        if (send(peerKey, FrameType.DEVICES, DeviceListCodec.encode(mine.signed))) {
            Log.i(TAG, "Eigene Geräteliste an ${account.take(8)} geliefert")
            markAcked(account, mine.version)
        }
    }

    private fun DeviceEntity.listed() = ListedDevice(deviceKey, kind, flags, addedAt)

    companion object {
        private const val TAG = "Devices"
        private const val SERVE_INTERVAL_MS = 30_000L
    }
}
