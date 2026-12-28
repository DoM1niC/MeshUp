package eu.threedns.meshup.devices

import android.util.Log
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.DeviceListEntity
import eu.threedns.meshup.data.db.DeviceListShareEntity
import eu.threedns.meshup.data.db.RevokedDeviceEntity
import eu.threedns.meshup.mesh.DeviceListHandler
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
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

    /** Widerrufe eines Kontos, die neuesten zuerst. */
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
 * Gerätelisten (Mehrgeräte): die eigene veröffentlichen und – auf dem Hauptgerät – ändern, die der Kontakte prüfen und
 * speichern, Geräteschlüssel ihrem Konto zuordnen und sagen, an welche Geräte ein Inhalt geht.
 *
 * Verteilen: Das Hello nennt die Version der eigenen Liste ([ownVersion]); wer eine ältere hat, fragt über die
 * Verbindung nach ([FrameType.DEVICES_REQUEST]) und bekommt sie nur als Kontakt oder Gruppenmitglied
 * (Entscheidung 10) – oder als eigenes Gerät. Zusätzlich geht sie in Umschlägen mit ([pendingFor], siehe data.Outbox),
 * bis die Zustellquittung sie bestätigt; ein Zweitgerät legt sie seinen Umschlägen in der Absender-Hülle bei
 * ([senderListFor]).
 *
 * Eigene Liste (Phase 2): Nur das Hauptgerät signiert sie ([addDevice], [removeDevice]). Zweitgeräte übernehmen neuere
 * Versionen von eigenen Geräten ([receive]); nennt die Liste dieses Gerät nicht mehr, ist es entfernt ([removed]).
 *
 * Hauptgerät wechseln (Phase 8, siehe [Handover]): Liste für die Übertragung ([transferList]), Liste eines Geräts, das
 * eben Hauptgerät geworden ist ([becomePrimary]), und eine neuere eigene Liste, die dieses Hauptgerät nicht signiert hat
 * ([ownListGuard]: übertragen oder ersetzt). Ein Gerät, das eine ältere Liste seines Kontos nennt als die hier gespeicherte,
 * bekommt sie zurück – so erfährt auch ein ersetztes Hauptgerät ohne Zweitgeräte über seine Kontakte davon.
 *
 * Auf dem einzigen Gerät steht nur D0 = A als Hauptgerät in der Liste – Zustellung und Zuordnung bleiben dann
 * genau wie vor den Mehrgeräten.
 */
class DeviceLists(
    private val store: DeviceListStore,
    val local: LocalIdentity,
    /** Art dieses Geräts (mesh.protocol.DeviceKind). */
    private val ownKind: Int,
    private val scope: CoroutineScope,
    /** Gerätelisten-Frame an ein verbundenes Gerät (MeshEngine.sendDevicesFrame). */
    private val send: (peerKey: String, type: Int, body: ByteArray) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Ab so vielen gespeicherten Listen kommen keine neuen von Unbekannten mehr dazu (Kontakte immer). */
    private val maxLists: Int = MAX_LISTS,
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

    /** Wann ein Gerät eines Kontakts zuletzt die Liste seines eigenen Kontos von hier zurückbekam (Phase 8). */
    private val returned = ConcurrentHashMap<String, Long>()

    /** Die eigene, signierte Liste: auf dem Hauptgerät selbst signiert, auf einem Zweitgerät übernommen. */
    @Volatile
    var own: VerifiedDeviceList? = null
        private set

    private val _removed = MutableStateFlow(false)

    /**
     * Zweitgerät: Die eigene Liste nennt dieses Gerät nicht mehr – das Hauptgerät hat es entfernt. Es spricht dann für
     * niemanden mehr; die App bietet an, die Kontodaten zu löschen.
     */
    val removed: StateFlow<Boolean> = _removed.asStateFlow()

    /**
     * Die eigene Liste hat sich geändert (Hauptgerät: Gerät hinzugefügt oder entfernt; [dropped] = eben entfernte Geräte).
     * Die App verteilt sie dann an Kontakte, Gruppenmitglieder und die eigenen Geräte (siehe DeviceListDistribution).
     */
    @Volatile
    var onOwnListChanged: ((VerifiedDeviceList, Set<String>) -> Unit)? = null

    /** Irgendeine Liste wurde übernommen – die Zuordnung Gerät → Konto kann sich geändert haben (Anzeige verbundener Geräte). */
    @Volatile
    var onListsChanged: (() -> Unit)? = null

    /**
     * Phase 8: eine gültige, neuere eigene Liste, die nicht wie sonst übernommen wird. Auf dem Hauptgerät jede – es hat sie
     * nicht selbst signiert: Die eigene Übertragung ist bestätigt, oder ein anderes Gerät hat übernommen (ersetzt). Auf einem
     * Zweitgerät, bevor es sie übernimmt – die Liste einer laufenden Übertragung an dieses Gerät schließt diese ab, statt es
     * als entfernt zu zeigen. true = erledigt, nicht als eigene übernehmen. Läuft unter der Sperre: kurz halten.
     */
    @Volatile
    var ownListGuard: ((fromDevice: String, list: VerifiedDeviceList) -> Boolean)? = null

    private val _delivered = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Zustellquittungen eigener Umschläge (Envelope-IDs) – etwa für die Abmeldung eines Zweitgeräts. */
    val delivered: SharedFlow<String> = _delivered.asSharedFlow()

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
        updateRemoved()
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

    /** Ein (wirksames) Gerät des eigenen Kontos, auch dieses selbst. */
    fun isOwnDevice(key: String): Boolean = accounts[key] == local.accountId

    /** Wirksame Geräte des eigenen Kontos laut eigener Liste. */
    fun ownDevices(): List<ListedDevice> = lists[local.accountId]?.second.orEmpty()

    /**
     * Die anderen eigenen Geräte (ohne dieses), an die der Abgleich geht – leer mit nur einem Gerät und auf einem
     * entfernten Zweitgerät. Computer gehören (noch) nicht dazu: Sie sind über die Verknüpfung angebunden.
     */
    fun otherOwnDevices(): List<String> =
        if (_removed.value) emptyList() else ownDevices().filter { it.key != local.deviceId && !it.desktop }.map { it.key }

    /**
     * Mehrgeräte Phase 5b, Hauptgerät: das Gerät, das gerade gekoppelt wird – vom Schnappschuss der Kopplungsdatei bis zum
     * Ende der Kopplung (bzw. solange ein abgebrochener Versuch fortgesetzt werden kann). Es bekommt Abgleich und Brücke
     * schon vorab ([syncDevices]): Die Umschläge warten hier, bis es als Zweitgerät läuft – vorher hält es sie zurück. So
     * kommt alles nach, was nach dem Schnappschuss am Hauptgerät ankam oder entstand. null = keine Kopplung.
     */
    @Volatile
    var pairingDevice: String? = null

    /**
     * Wer den Abgleich der eigenen Geräte bekommt: die anderen eigenen Geräte ([otherOwnDevices]) und auf dem Hauptgerät
     * ein Gerät, das gerade gekoppelt wird ([pairingDevice]).
     */
    fun syncDevices(): List<String> {
        val others = otherOwnDevices()
        val pairing = pairingDevice?.takeIf { local.isPrimary && it != local.deviceId && it !in others } ?: return others
        return others + pairing
    }

    /** Hauptgerät des eigenen Kontos laut Liste (D0 = Konto); null ohne Liste. */
    fun primaryDevice(): String? = ownDevices().firstOrNull { it.primary }?.key

    /** An welche Geräte ein Inhalt für [account] geht. Ohne geprüfte Liste oder mit nur D0 = A: ein Umschlag wie bisher. */
    fun targetsFor(account: String): DeliveryTargets {
        val (version, devices) = lists[account] ?: return DeliveryTargets.single(account)
        // An das eigene Konto (etwa die Abmeldung eines Zweitgeräts): an die anderen eigenen Geräte, nie an dieses selbst.
        val others = if (account == local.accountId) devices.filter { it.key != local.deviceId } else devices
        return DeliveryTargets.of(account, others, version)
    }

    /**
     * Geräte eines Kontos, die Anrufe annehmen können (Phase 6): Handys und Tablets der geprüften Liste, das Konto (D0 = A)
     * zuerst; Computer nicht – die nehmen über ihr Handy an. Ohne Liste wie bisher nur das Konto.
     */
    fun callDevicesOf(account: String): List<String> {
        val devices = lists[account]?.second.orEmpty().filter { !it.desktop }.map { it.key }.distinct()
        if (devices.isEmpty()) return listOf(account)
        return devices.filter { it == account } + devices.filter { it != account }.sorted()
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
        if (claimed == local.accountId) return@withLock receiveOwn(fromDevice, signed)
        val blocked = store.contactBlocked(claimed)
        if (blocked == true) return@withLock false
        // Unbekannte Konten kosten den Absender nur einen Schlüssel – ohne Grenze füllte er damit Speicher und Datenbank.
        if (blocked == null && !lists.containsKey(claimed) && lists.size >= maxLists) {
            Log.w(TAG, "Geräteliste von ${claimed.take(8)} abgelehnt – zu viele Unbekannte")
            return@withLock false
        }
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
        apply(list) != null
    }

    /**
     * Die eigene Liste von außen. Das Hauptgerät signiert sie selbst und übernimmt keine: Eine gültige höhere Version hat ein
     * anderes Gerät mit A signiert – nach der eigenen Übertragung oder weil es übernommen hat (Risiko R8). Das entscheidet
     * [ownListGuard]; wer sie überbringt, ist egal (die Signatur zählt), oft ist es ein Kontakt. Ein Zweitgerät übernimmt
     * neuere Versionen von eigenen Geräten – auch vom Hauptgerät selbst (D0 = A) und von Geräten, die erst die neue Liste
     * nennt.
     */
    private suspend fun receiveOwn(fromDevice: String, signed: SignedDeviceList): Boolean {
        if (local.isPrimary) {
            val version = DeviceListCodec.decodeBody(signed.body)?.version ?: 0
            if (version <= ownVersion()) return false
            val list = (DeviceListRules.check(local.accountId, signed) as? DeviceListRules.Check.Valid)?.list
            if (list == null) {
                Log.w(TAG, "Eigene Geräteliste Version $version von ${fromDevice.take(8)} ungültig")
                return false
            }
            Log.w(TAG, "Eigene Geräteliste Version $version von ${fromDevice.take(8)} – nicht von diesem Hauptgerät signiert")
            ownListGuard?.invoke(fromDevice, list)
            return false
        }
        val list = when (val check = DeviceListRules.check(local.accountId, signed)) {
            is DeviceListRules.Check.Valid -> check.list
            is DeviceListRules.Check.Invalid -> {
                Log.w(TAG, "Eigene Geräteliste von ${fromDevice.take(8)} abgelehnt: ${check.reason}")
                return false
            }
        }
        val sender = fromDevice == local.accountId || fromDevice == local.deviceId || isOwnDevice(fromDevice) ||
            list.devices.any { it.key == fromDevice }
        if (!sender) {
            Log.w(TAG, "Eigene Geräteliste kam von fremdem Gerät ${fromDevice.take(8)}")
            return false
        }
        if (list.version > ownVersion() && ownListGuard?.invoke(fromDevice, list) == true) return false
        if (apply(list) == null) return false
        own = list
        updateRemoved()
        if (_removed.value) Log.w(TAG, "Dieses Gerät steht nicht mehr in der Liste des Kontos (Version ${list.version}) – entfernt")
        return true
    }

    /**
     * Zweitgerät nach dem Koppeln: die vom Hauptgerät signierte Liste mit diesem Gerät übernehmen (kam über die
     * Kopplung, nicht von außen). true = übernommen bzw. schon bekannt.
     */
    suspend fun adoptOwn(signed: SignedDeviceList): Boolean = lock.withLock {
        val list = (DeviceListRules.check(local.accountId, signed) as? DeviceListRules.Check.Valid)?.list ?: return@withLock false
        if (list.devices.none { it.key == local.deviceId }) return@withLock false
        val current = own
        if (current != null && current.version == list.version && current.signed.body.contentEquals(list.signed.body)) {
            updateRemoved()
            return@withLock true
        }
        if (apply(list) == null) return@withLock false
        own = list
        updateRemoved()
        Log.i(TAG, "Eigene Geräteliste Version ${list.version} vom Hauptgerät übernommen (${list.devices.size} Geräte)")
        true
    }

    /** Entscheidung über eine geprüfte Liste und – bei Übernahme – gespeichert. null = nicht übernommen. */
    private suspend fun apply(list: VerifiedDeviceList): DeviceListRules.Decision? {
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
                decision
            }
            is DeviceListRules.Decision.Conflict -> {
                Log.w(TAG, "Geräteliste von ${account.take(8)} nicht übernommen: ${decision.reason}")
                null
            }
            else -> null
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
        onListsChanged?.invoke()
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

    /** Zweitgerät mit eigener Liste, die es nicht (mehr) nennt: entfernt. */
    private fun updateRemoved() {
        val mine = own
        _removed.value = !local.isPrimary && mine != null && ownDevices().none { it.key == local.deviceId }
    }

    // ---------------------------------------------------------------- Eigene Liste ändern (Hauptgerät)

    /** Ergebnis von [addDevice]. */
    sealed interface Change {
        /** Neue (oder schon gültige) Liste mit dem Gerät; [added] = eben neu signiert. */
        data class Done(val list: VerifiedDeviceList, val added: Boolean) : Change

        /** Nicht aufgenommen, [reason] wie PairProtocol.Reason. */
        data class Refused(val reason: Int) : Change
    }

    /**
     * Hauptgerät: Gerät [key] mit seiner Zustimmung [proof] in die eigene Liste aufnehmen – eine neue Version, signiert
     * mit dem Kontoschlüssel. Steht es schon darin (erneuter Versuch einer Kopplung), bleibt die Liste, wie sie ist.
     * Abgelehnt werden widerrufene Schlüssel (ein Widerruf gilt dauerhaft: neu koppeln heißt neuer Schlüssel), Schlüssel
     * anderer Konten und mehr als 4 Handys/Tablets bzw. 2 Computer.
     */
    suspend fun addDevice(key: String, kind: Int, proof: ByteArray): Change = lock.withLock {
        val account = local.account ?: return@withLock Change.Refused(PairProtocol.Reason.NOT_PRIMARY)
        val current = own ?: return@withLock Change.Refused(PairProtocol.Reason.FAILED)
        if (current.devices.any { it.key == key }) return@withLock Change.Done(current, added = false)
        refusal(key, kind, proof)?.let { return@withLock Change.Refused(it) }
        val body = DeviceListCodec.decodeBody(current.signed.body) ?: return@withLock Change.Refused(PairProtocol.Reason.FAILED)
        val now = clock()
        val entry = DeviceEntry(key.hexToBytes(), kind, 0, now, proof)
        val next = body.copy(version = current.version + 1, issuedAt = now, devices = body.devices + entry)
        val list = signOwn(account.privateKey, next) ?: return@withLock Change.Refused(PairProtocol.Reason.FAILED)
        Log.i(TAG, "Gerät ${key.take(8)} hinzugefügt: eigene Liste Version ${list.version}")
        onOwnListChanged?.invoke(list, emptySet())
        Change.Done(list, added = true)
    }

    /** Lässt sich [key] aufnehmen? null = ja, sonst der Grund (PairProtocol.Reason). Ohne Änderung an der Liste. */
    suspend fun refusal(key: String, kind: Int, proof: ByteArray?): Int? {
        if (local.account == null) return PairProtocol.Reason.NOT_PRIMARY
        val current = own ?: return PairProtocol.Reason.FAILED
        if (current.devices.any { it.key == key }) return null
        if (key == local.accountId || key.length != 64) return PairProtocol.Reason.FAILED
        if (key in store.revokedOf(local.accountId)) return PairProtocol.Reason.REVOKED
        val owner = ownerOf(key)
        if (owner != null && owner != local.accountId) return PairProtocol.Reason.FOREIGN
        if (proof != null && !DeviceListCodec.verifyProof(key.hexToBytes(), local.accountKey, proof)) return PairProtocol.Reason.BAD_PROOF
        val desktop = kind == DeviceKind.DESKTOP
        val same = current.devices.count { it.desktop == desktop }
        if (same >= if (desktop) DeviceListRules.MAX_DESKTOP else DeviceListRules.MAX_HANDHELD) return PairProtocol.Reason.LIMIT
        return null
    }

    /**
     * Hauptgerät: Gerät [key] entfernen – neue Version ohne das Gerät, sein Schlüssel unter den Widerrufen (die neuesten
     * 32). Danach spricht es für niemanden mehr; erneut koppeln geht nur mit einem frischen Schlüssel. null = nichts
     * geändert (kein Hauptgerät, unbekanntes Gerät, das Hauptgerät selbst).
     */
    suspend fun removeDevice(key: String): VerifiedDeviceList? = lock.withLock {
        val account = local.account ?: return@withLock null
        val current = own ?: return@withLock null
        if (key == local.accountId || key == local.deviceId) return@withLock null
        val body = DeviceListCodec.decodeBody(current.signed.body) ?: return@withLock null
        if (body.devices.none { it.key.toHex() == key }) return@withLock null
        val revokedKeys = (listOf(key) + store.revokedOf(local.accountId) + body.revoked.map { it.toHex() }).distinct().take(DeviceListRules.MAX_REVOKED)
        val next = body.copy(
            version = current.version + 1,
            issuedAt = clock(),
            devices = body.devices.filter { it.key.toHex() != key },
            revoked = revokedKeys.map { it.hexToBytes() },
        )
        val list = signOwn(account.privateKey, next) ?: return@withLock null
        Log.i(TAG, "Gerät ${key.take(8)} entfernt: eigene Liste Version ${list.version}")
        onOwnListChanged?.invoke(list, setOf(key))
        list
    }

    // ---------------------------------------------------------------- Hauptgerät wechseln (Phase 8)

    /**
     * Hauptgerät: neue Liste für die Übertragung an das Zweitgerät [target] ([Handover.transferBody]) – signiert und
     * geprüft, aber noch nicht übernommen: Dieses Gerät bleibt Hauptgerät, bis das Zielgerät die Kopie abgelegt hat.
     * [newKey]/[newProof] = frischer Geräteschlüssel dieses Geräts mit Zustimmung. null = geht nicht.
     */
    suspend fun transferList(target: String, newKey: ByteArray, newProof: ByteArray): VerifiedDeviceList? = lock.withLock {
        val account = local.account ?: return@withLock null
        val current = own ?: return@withLock null
        if (current.devices.none { it.key == target && !it.primary && !it.desktop }) return@withLock null
        val body = DeviceListCodec.decodeBody(current.signed.body) ?: return@withLock null
        val revoked = store.revokedOf(local.accountId).map { it.hexToBytes() }
        val next = Handover.transferBody(body, target.hexToBytes(), newKey, newProof, clock(), revoked) ?: return@withLock null
        when (val check = DeviceListRules.check(local.accountId, DeviceListCodec.sign(account.privateKey, next))) {
            is DeviceListRules.Check.Valid -> check.list
            is DeviceListRules.Check.Invalid -> {
                Log.e(TAG, "Liste für die Übertragung ungültig: ${check.reason}")
                null
            }
        }
    }

    /**
     * Dieses Gerät ist eben Hauptgerät geworden, ohne die Liste von einem Hauptgerät zu bekommen – übernommen (aus einem
     * Backup oder einer unbestätigten Übertragung) oder nach dem Wiederherstellen eines Backups des Hauptgeräts. Neue Liste
     * mit A als Hauptgerät dieses Handys ([Handover.becomePrimaryBody]) und einer Version über alles Bekannte hinaus
     * ([DeviceListRules.takeoverVersion]): [base] = Liste, auf der sie aufbaut, wenn sie neuer ist als die gespeicherte;
     * [previous] = bisheriger Geräteschlüssel dieses Handys (fällt weg, gilt als widerrufen). null = nicht signiert.
     */
    suspend fun becomePrimary(base: SignedDeviceList?, previous: String?): VerifiedDeviceList? = lock.withLock {
        val account = local.account ?: return@withLock null
        val stored = own
        val baseList = base?.let { (DeviceListRules.check(local.accountId, it) as? DeviceListRules.Check.Valid)?.list }
        val start = listOfNotNull(stored, baseList).maxByOrNull { it.version }
        val body = start?.let { DeviceListCodec.decodeBody(it.signed.body) }
        val now = clock()
        val addedAt = body?.devices?.firstOrNull { previous != null && it.key.toHex() == previous }?.addedAt
            ?: body?.devices?.firstOrNull { it.key.contentEquals(local.accountKey) }?.addedAt
            ?: now
        val version = DeviceListRules.takeoverVersion(maxOf(start?.version ?: 0, store.list(local.accountId)?.version ?: 0), now)
        val next = Handover.becomePrimaryBody(body, local.accountKey, ownKind, addedAt, previous?.takeIf { it != local.accountId }?.hexToBytes(), version, now)
        val list = signOwn(account.privateKey, next) ?: return@withLock null
        Log.i(TAG, "Dieses Gerät ist Hauptgerät: eigene Liste Version ${list.version} (${list.devices.size} Geräte)")
        list
    }

    /** Signiert, prüft und speichert eine neue Version der eigenen Liste. */
    private suspend fun signOwn(accountPrivateKey: ByteArray, body: DeviceListBody): VerifiedDeviceList? {
        val signed = DeviceListCodec.sign(accountPrivateKey, body)
        val list = when (val check = DeviceListRules.check(local.accountId, signed)) {
            is DeviceListRules.Check.Valid -> check.list
            is DeviceListRules.Check.Invalid -> {
                Log.e(TAG, "Eigene Geräteliste ungültig: ${check.reason}")
                return null
            }
        }
        if (apply(list) == null) return null
        own = list
        return list
    }

    // ---------------------------------------------------------------- Von eigenen Geräten

    /**
     * Inhalt von einem anderen eigenen Gerät (Umschlag, Absender gehört zum eigenen Konto): hier die Geräteliste und die
     * Abmeldung eines Zweitgeräts; den Abgleich eigener Nachrichten und die Brücke übernimmt data.OwnSync (Phase 3).
     */
    suspend fun onOwnDevicePayload(fromDevice: String, payload: Payload?) {
        when (payload) {
            is Payload.DeviceList -> receive(fromDevice, payload.signed())
            // Ein Zweitgerät meldet sich ab: nur das Hauptgerät kann es entfernen, nur das Gerät selbst darf darum bitten.
            is Payload.DeviceLeave -> if (local.isPrimary && isOwnDevice(fromDevice) && fromDevice != local.deviceId) {
                Log.i(TAG, "Gerät ${fromDevice.take(8)} meldet sich ab")
                removeDevice(fromDevice)
            }
            else -> Unit
        }
    }

    // ---------------------------------------------------------------- Verteilen

    /**
     * Eigene Liste für [account], wenn sie mit dem nächsten Umschlag mitgehen soll: Kontakt (nicht blockiert), hat
     * die aktuelle Version noch nicht bestätigt, und kein Umschlag mit ihr ist mehr unterwegs. Nur das Hauptgerät
     * schickt sie so; ein Zweitgerät legt sie seinen Umschlägen bei ([senderListFor]).
     */
    suspend fun pendingFor(account: String): VerifiedDeviceList? {
        if (!local.isPrimary) return null
        val mine = own ?: return null
        if (account == local.accountId || store.contactBlocked(account) != false) return null
        val share = store.share(account)
        if (share != null && share.ackedVersion >= mine.version) return null
        if (share != null && share.sentVersion >= mine.version && share.envelopeId != null && store.envelopeExists(share.envelopeId)) return null
        return mine
    }

    /**
     * Zweitgerät: die eigene Liste für die Absender-Hülle an [account] – solange er die aktuelle Version nicht bestätigt
     * hat, in jedem Umschlag (jeder kann zuerst ankommen). null auf dem Hauptgerät, ohne Liste oder wenn sie bestätigt ist.
     */
    suspend fun senderListFor(account: String): VerifiedDeviceList? {
        if (local.isPrimary || account == local.accountId) return null
        val mine = own ?: return null
        val share = store.share(account)
        return mine.takeIf { share == null || share.ackedVersion < mine.version }
    }

    /** Liste in Version [version] ist im Umschlag [envelopeId] an [account] unterwegs. */
    suspend fun markSent(account: String, version: Long, envelopeId: String) {
        val share = store.share(account) ?: DeviceListShareEntity(account)
        store.upsertShare(share.copy(sentVersion = version, envelopeId = envelopeId))
    }

    /** Zustellquittung – trug der Umschlag die eigene Liste, hat der Kontakt sie jetzt. */
    suspend fun onEnvelopeDelivered(envelopeId: String) {
        store.confirmEnvelope(envelopeId)
        _delivered.tryEmit(envelopeId)
    }

    private suspend fun markAcked(account: String, version: Long) {
        val share = store.share(account) ?: DeviceListShareEntity(account)
        if (share.ackedVersion < version) store.upsertShare(share.copy(ackedVersion = version))
    }

    /**
     * Eigene Liste gleich an ein verbundenes Gerät (nach einer Änderung): an Kontakte und Gruppenmitglieder, an eigene
     * Geräte und an eben entfernte – die erfahren so, dass sie nicht mehr dazugehören. true = gesendet.
     */
    suspend fun pushTo(peerKey: String, dropped: Set<String> = emptySet()): Boolean {
        val mine = own ?: return false
        val account = accountOf(peerKey)
        val ownDevice = account == local.accountId || peerKey in dropped
        if (!ownDevice && store.contactBlocked(account) != false) return false
        if (!send(peerKey, FrameType.DEVICES, DeviceListCodec.encode(mine.signed))) return false
        served[peerKey] = clock()
        if (!ownDevice) markAcked(account, mine.version)
        return true
    }

    // ---------------------------------------------------------------- Verbindungen

    override fun onDevicesLinkUp(peerKey: String, hello: Hello) {
        if (!hello.supports(Hello.FEATURE_DEVICE_LISTS) || hello.devices <= 0) return
        scope.launch { linkUp(peerKey, hello) }
    }

    override fun onDevicesFrame(peerKey: String, type: Int, body: ByteArray) {
        scope.launch { frame(peerKey, type, body) }
    }

    override fun onDuplicateLink(peerKey: String, hello: Hello, send: (type: Int, body: ByteArray) -> Boolean) {
        scope.launch { duplicateLinkUp(peerKey, hello, send) }
    }

    override fun onDuplicateFrame(peerKey: String, type: Int, body: ByteArray, send: (type: Int, body: ByteArray) -> Boolean) {
        scope.launch { duplicateFrame(peerKey, type, body, send) }
    }

    /** Wann eine Liste zuletzt über eine zweite Verbindung (Schlüssel und genannte Version) zurückging – gegen Dauerschleifen. */
    private val duplicateReturned = ConcurrentHashMap<String, Long>()

    /**
     * Phase 8/5b: Zwei Geräte mit demselben Schlüssel [peerKey] – die zweite Verbindung (gleich wieder getrennt) nennt eine
     * andere Version der Liste ihres Kontos als die bestehende. Nennt sie eine ältere als die hier gespeicherte, geht die
     * gespeicherte genau über diese Verbindung zurück (so erfährt ein ersetztes Hauptgerät davon, auch wenn ein Kontakt seine
     * Verbindung neben der des neuen Hauptgeräts für überflüssig hält); nennt sie eine neuere, wird sie dort angefragt.
     */
    suspend fun duplicateLinkUp(peerKey: String, hello: Hello, send: (type: Int, body: ByteArray) -> Boolean) {
        if (!hello.supports(Hello.FEATURE_DEVICE_LISTS) || hello.devices <= 0) return
        val claimed = hello.account?.takeIf { it.size == 32 }?.toHex()
        val known = accountOf(peerKey)
        val account = if (known != peerKey) known else claimed ?: peerKey
        if (account == local.accountId || store.contactBlocked(account) != false) return
        val stored = versionOf(account)
        if (hello.devices > stored) {
            Log.i(TAG, "Zweite Verbindung zu ${peerKey.take(8)} nennt Liste ${hello.devices} (gespeichert $stored) – angefragt")
            send(FrameType.DEVICES_REQUEST, ByteArray(0))
        } else if (hello.devices < stored && (peerKey == account || accounts[peerKey] == account)) {
            val entity = store.list(account) ?: return
            val key = "$peerKey:${hello.devices}"
            val now = clock()
            val last = duplicateReturned[key]
            if (last != null && now - last in 0 until SERVE_INTERVAL_MS) return
            // Die Version nennt die Gegenseite: Abgelaufenes gleich wegräumen, sonst wüchse die Liste mit jeder neuen.
            duplicateReturned.values.removeIf { now - it !in 0 until SERVE_INTERVAL_MS }
            duplicateReturned[key] = now
            if (send(FrameType.DEVICES, DeviceListCodec.encode(SignedDeviceList(entity.body, entity.signature)))) {
                Log.i(TAG, "Geräteliste Version ${entity.version} über die zweite Verbindung an ${peerKey.take(8)} (nennt ${hello.devices}) zurückgegeben")
            }
        }
    }

    /**
     * Gerätelisten-Frame über eine solche zweite Verbindung. Eine neuere Liste übernehmen und dann auch dem Gerät der
     * bestehenden Verbindung zurückgeben – es nannte die ältere (ein ersetztes Hauptgerät erfährt so davon).
     */
    suspend fun duplicateFrame(peerKey: String, type: Int, body: ByteArray, send: (type: Int, body: ByteArray) -> Boolean) {
        when (type) {
            FrameType.DEVICES -> {
                val signed = DeviceListCodec.decode(body) ?: return
                val account = DeviceListCodec.decodeBody(signed.body)?.account?.takeIf { it.size == 32 }?.toHex() ?: return
                val before = versionOf(account)
                if (!receive(peerKey, signed) || versionOf(account) <= before) return
                if (peerKey == account || accounts[peerKey] == account) {
                    returned.remove(peerKey)
                    returnList(peerKey, account)
                }
            }
            FrameType.DEVICES_REQUEST -> {
                val mine = own ?: return
                val account = accountOf(peerKey)
                if (account != local.accountId && store.contactBlocked(account) != false) return
                send(FrameType.DEVICES, DeviceListCodec.encode(mine.signed))
            }
        }
    }

    /**
     * Hello nennt eine neuere Liste als die gespeicherte: anfragen (nur bei Kontakten und eigenen Geräten). Ein
     * Zweitgerät nennt sein Konto im Hello ([Hello.account]) – so fragt man auch bei einem noch unbekannten Gerät die
     * Liste des Kontos an; zugeordnet wird es erst, wenn sie es nennt.
     */
    suspend fun linkUp(peerKey: String, hello: Hello) {
        if (!hello.supports(Hello.FEATURE_DEVICE_LISTS)) return
        val claimed = hello.account?.takeIf { it.size == 32 }?.toHex()
        val known = accountOf(peerKey)
        val account = if (known != peerKey) known else claimed ?: peerKey
        if (account == local.accountId) {
            ownLinkUp(peerKey, hello)
            return
        }
        if (store.contactBlocked(account) != false) return
        val stored = versionOf(account)
        if (hello.devices > stored) {
            Log.i(TAG, "Geräteliste von ${account.take(8)} angefragt (Version ${hello.devices}, gespeichert $stored)")
            send(peerKey, FrameType.DEVICES_REQUEST, ByteArray(0))
        } else if (hello.devices in 1 until stored && (peerKey == account || accounts[peerKey] == account)) {
            // Phase 8: Ein Gerät des Kontos nennt eine ältere Liste als die hier – etwa ein Hauptgerät, das ein anderes ersetzt
            // hat. Die Liste gehört seinem Konto: zurückgeben, damit es davon erfährt (höchstens alle 30 s).
            returnList(peerKey, account)
        }
    }

    /** Die gespeicherte Liste von [account] an dessen eigenes Gerät [peerKey], das eine ältere kennt. */
    private suspend fun returnList(peerKey: String, account: String) {
        val entity = store.list(account) ?: return
        val now = clock()
        val last = returned[peerKey]
        if (last != null && now - last in 0 until SERVE_INTERVAL_MS) return
        returned[peerKey] = now
        if (send(peerKey, FrameType.DEVICES, DeviceListCodec.encode(SignedDeviceList(entity.body, entity.signature)))) {
            Log.i(TAG, "Geräteliste Version ${entity.version} an Gerät ${peerKey.take(8)} ihres Kontos zurückgegeben")
        }
    }

    /**
     * Verbunden mit einem (früheren) eigenen Gerät: Die ältere Seite holt die neuere Liste. Ein Zweitgerät fragt nach,
     * das Hauptgerät schickt sie von sich aus – auch an eben entfernte Geräte, die sonst nie erführen, dass sie raus sind.
     * Nennt ein eigenes Gerät eine neuere als dieses Hauptgerät, fragt es ebenfalls (Phase 8: übertragen oder ersetzt).
     */
    private suspend fun ownLinkUp(peerKey: String, hello: Hello) {
        val mine = ownVersion()
        when {
            hello.devices > mine -> {
                Log.i(TAG, "Eigene Geräteliste von ${peerKey.take(8)} angefragt (Version ${hello.devices}, hier $mine)")
                send(peerKey, FrameType.DEVICES_REQUEST, ByteArray(0))
            }
            hello.devices < mine && (isOwnDevice(peerKey) || peerKey in store.revokedOf(local.accountId)) -> {
                if (pushTo(peerKey, dropped = setOf(peerKey))) Log.i(TAG, "Eigene Geräteliste Version $mine an eigenes Gerät ${peerKey.take(8)}")
            }
        }
    }

    suspend fun frame(peerKey: String, type: Int, body: ByteArray) {
        when (type) {
            FrameType.DEVICES_REQUEST -> serve(peerKey)
            FrameType.DEVICES -> DeviceListCodec.decode(body)?.let { receive(peerKey, it) }
        }
    }

    /**
     * Eigene Liste an ein verbundenes Gerät – nur an Kontakte und Gruppenmitglieder sowie an (frühere) eigene Geräte,
     * höchstens alle 30 s.
     */
    private suspend fun serve(peerKey: String) {
        val mine = own ?: return
        val account = accountOf(peerKey)
        val ownDevice = account == local.accountId || peerKey in store.revokedOf(local.accountId)
        if (!ownDevice && store.contactBlocked(account) != false) return
        val now = clock()
        val last = served[peerKey]
        if (last != null && now - last in 0 until SERVE_INTERVAL_MS) return
        served[peerKey] = now
        if (send(peerKey, FrameType.DEVICES, DeviceListCodec.encode(mine.signed))) {
            Log.i(TAG, "Eigene Geräteliste an ${account.take(8)} geliefert")
            if (!ownDevice) markAcked(account, mine.version)
        }
    }

    private fun DeviceEntity.listed() = ListedDevice(deviceKey, kind, flags, addedAt)

    companion object {
        private const val TAG = "Devices"
        private const val SERVE_INTERVAL_MS = 30_000L
        private const val MAX_LISTS = 5_000
    }
}
