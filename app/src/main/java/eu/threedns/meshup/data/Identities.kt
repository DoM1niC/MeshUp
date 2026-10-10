package eu.threedns.meshup.data

import android.util.Log
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.IdentityEntity
import java.util.concurrent.ConcurrentHashMap

/**
 * Hauptidentität plus Pseudonyme. Ein Pseudonym ist ein eigenes Schlüsselpaar
 * für genau eine Gruppe, der man anonym beigetreten ist: die anderen Mitglieder
 * sehen nur diesen Schlüssel und einen Fantasienamen — kein Profilbild, kein
 * Banner, keine Verbindung zur Hauptidentität.
 *
 * Die Hauptidentität ist nach außen das Konto ([mainKey] = A); versiegelt und geöffnet wird mit dem
 * Schlüssel dieses Geräts ([main], siehe [LocalIdentity] – auf dem Hauptgerät D0 = A).
 *
 * Mehrgeräte Phase 7: Ein Pseudonym kann auf mehreren eigenen Geräten liegen (übergeben nur über eine direkte Verbindung,
 * siehe [PseudonymDevices]). Dazu hat jedes Gerät je Pseudonym einen eigenen Zustellschlüssel ([deliveryKey]), über den die
 * anderen Geräte mit P ihm weiterreichen, was an P ging – er verlässt das Gerät nie.
 */
class Identities(
    val local: LocalIdentity,
    private val db: AppDatabase,
    private val store: IdentityStore,
) {
    /** Schlüssel, mit dem dieses Gerät für das Konto versiegelt und öffnet. */
    val main: KeyPair = local.device

    /** Das Konto, wie Kontakte und Gruppen es kennen. */
    val mainKey: String = local.accountId
    private val pseudonyms = ConcurrentHashMap<String, KeyPair>()

    /** Zustellschlüssel dieses Geräts (Hex) → Pseudonym und Schlüsselpaar. */
    private val delivery = ConcurrentHashMap<String, Pair<String, KeyPair>>()

    /** Wird für jede geladene oder neue Identität aufgerufen (Engine registriert den Empfänger-Tag). */
    var onIdentity: ((KeyPair) -> Unit)? = null

    suspend fun load() {
        for (entity in db.identities().all()) {
            runCatching { KeyPair.fromPrivate(store.decrypt(entity.sealedPrivateKey)) }
                .onSuccess { keys ->
                    pseudonyms[entity.key] = keys
                    onIdentity?.invoke(keys)
                }
                .onFailure { Log.e(TAG, "Pseudonym ${entity.key.take(8)} nicht lesbar", it) }
        }
        for (row in db.pseudonymDevices().all()) {
            if (row.deviceKey != local.deviceId || row.sealedPrivateKey == null || !pseudonyms.containsKey(row.pseudonym)) continue
            runCatching { KeyPair.fromPrivate(store.decrypt(row.sealedPrivateKey)) }
                .onSuccess { keys ->
                    delivery[row.deliveryKey] = row.pseudonym to keys
                    onIdentity?.invoke(keys)
                }
                .onFailure { Log.w(TAG, "Zustellschlüssel für ${row.pseudonym.take(8)} nicht lesbar – wird neu erzeugt", it) }
        }
    }

    /**
     * Alle geladenen Schlüssel außer dem des Geräts: Pseudonyme und Zustellschlüssel. Für den Start – [load] läuft im
     * Hintergrund, womöglich bevor [onIdentity] gesetzt ist; danach meldet der AppContainer sie damit der Engine nach.
     */
    fun loadedKeys(): List<KeyPair> = pseudonyms.values.toList() + delivery.values.map { it.second }

    fun isMine(key: String?): Boolean = key != null && (local.isOwnKey(key) || pseudonyms.containsKey(key))

    /**
     * Schlüssel für eine Identität. Fehlt ein Pseudonym (z. B. Keystore-Problem), gibt es
     * null — niemals still die Hauptidentität, das würde die anonyme Gruppe aufdecken.
     */
    fun keyPair(key: String?): KeyPair? = if (key == null || key == mainKey) main else pseudonyms[key]

    /** Pseudonyme auf diesem Gerät (Hex). */
    fun pseudonymKeys(): Set<String> = pseudonyms.keys.toSet()

    /** Zu welchem Pseudonym gehört der Zustellschlüssel [key] dieses Geräts? null = keiner. */
    fun pseudonymOfDelivery(key: String): String? = delivery[key]?.first

    /** Zustellschlüssel dieses Geräts für Pseudonym [pseudonym] (Hex) – null, solange es keinen gibt. */
    fun deliveryKey(pseudonym: String): String? = delivery.entries.firstOrNull { it.value.first == pseudonym }?.key

    /**
     * Zustellschlüssel dieses Geräts für [pseudonym] – neu erzeugt, falls er fehlt (auch, wenn der alte nach einem
     * Wiederherstellen nicht mehr lesbar ist). [created] erfährt, ob er neu ist.
     */
    suspend fun ensureDeliveryKey(pseudonym: String, created: (Boolean) -> Unit = {}): String {
        deliveryKey(pseudonym)?.let { created(false); return it }
        val keys = KeyPair.generate()
        val key = keys.publicKey.toHex()
        val dao = db.pseudonymDevices()
        dao.of(pseudonym).filter { it.deviceKey == local.deviceId }.forEach { dao.delete(pseudonym, it.deliveryKey) }
        dao.upsert(
            listOf(
                eu.threedns.meshup.data.db.PseudonymDeviceEntity(
                    pseudonym = pseudonym,
                    deliveryKey = key,
                    deviceKey = local.deviceId,
                    sealedPrivateKey = store.encrypt(keys.privateKey),
                    addedAt = System.currentTimeMillis(),
                ),
            ),
        )
        delivery[key] = pseudonym to keys
        onIdentity?.invoke(keys)
        created(true)
        return key
    }

    /**
     * Mehrgeräte Phase 7: Pseudonym von einem anderen eigenen Gerät übernehmen (privater Schlüssel [privateKey], nur über eine
     * direkte Verbindung gekommen). null = der Schlüssel passt nicht zu [publicKey].
     */
    suspend fun importPseudonym(publicKey: String, privateKey: ByteArray, name: String, groupId: String, createdAt: Long): KeyPair? {
        pseudonyms[publicKey]?.let { return it }
        val keys = runCatching { KeyPair.fromPrivate(privateKey) }.getOrNull() ?: return null
        if (keys.publicKey.toHex() != publicKey) return null
        db.identities().insert(IdentityEntity(publicKey, store.encrypt(keys.privateKey), name, groupId, createdAt))
        pseudonyms[publicKey] = keys
        onIdentity?.invoke(keys)
        return keys
    }

    /** Pseudonym [key] dieses Geräts: Name und Gruppe (für die Übergabe an ein anderes eigenes Gerät). */
    suspend fun pseudonymEntity(key: String): IdentityEntity? = db.identities().all().firstOrNull { it.key == key }

    suspend fun createPseudonym(name: String, groupId: String): KeyPair {
        val keys = KeyPair.generate()
        val key = keys.publicKey.toHex()
        db.identities().insert(
            IdentityEntity(
                key = key,
                sealedPrivateKey = store.encrypt(keys.privateKey),
                name = name,
                groupId = groupId,
                createdAt = System.currentTimeMillis(),
            ),
        )
        pseudonyms[key] = keys
        onIdentity?.invoke(keys)
        return keys
    }

    companion object {
        private const val TAG = "Identities"
    }
}
