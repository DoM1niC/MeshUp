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
    }

    fun isMine(key: String?): Boolean = key != null && (local.isOwnKey(key) || pseudonyms.containsKey(key))

    /**
     * Schlüssel für eine Identität. Fehlt ein Pseudonym (z. B. Keystore-Problem), gibt es
     * null — niemals still die Hauptidentität, das würde die anonyme Gruppe aufdecken.
     */
    fun keyPair(key: String?): KeyPair? = if (key == null || key == mainKey) main else pseudonyms[key]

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
