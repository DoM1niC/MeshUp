package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.EnvelopeEntity
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload

/** Versiegelt Inhalte für einen Empfänger und legt sie in den Umschlagspeicher. */
class Outbox(
    private val db: AppDatabase,
    private val identity: KeyPair,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val engine: () -> MeshEngine,
) {
    private val envelopes = db.envelopes()
    private val contacts = db.contacts()

    /** Legt den Umschlag ab, verschickt ihn aber noch nicht (siehe [announce]). */
    suspend fun seal(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = identity,
        ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS,
    ): String {
        val now = System.currentTimeMillis()
        val sealed = EnvelopeCrypto.seal(
            sender = sender,
            recipientKey = recipientKey.hexToBytes(),
            payload = Codec.encodePayload(payload),
            createdAt = now,
            ttlMillis = ttlMillis,
        )
        // Zufälliger Start-Hop: ein Umschlag mit 0 Hops verriete sonst, wer ihn geschrieben hat.
        val e = sealed.envelope.withHops(Crypto.random.nextInt(INITIAL_HOPS))
        val id = e.id.toHex()
        envelopes.insert(
            EnvelopeEntity(
                id = id,
                tag = e.tag.toHex(),
                ackHash = e.ackHash.toHex(),
                createdAt = e.createdAt,
                expiresAt = e.expiresAt,
                hops = e.hops,
                size = e.size,
                data = e.encode(),
                own = true,
                messageId = messageId,
                recipientKey = recipientKey,
                storedAt = now,
            ),
        )
        return id
    }

    /**
     * Wie [seal], schickt aber vorher das eigene Profil, falls der Empfänger es
     * in dieser Version noch nicht bekommen hat. Liefert alle erzeugten IDs.
     * Pseudonyme verschicken nie ein Profil — das würde sie verraten.
     */
    suspend fun sealWithProfile(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = identity,
    ): Pair<String, List<String>> {
        val ids = mutableListOf<String>()
        if (sender === identity) profileIfNeeded(recipientKey)?.let { ids += it }
        val main = seal(recipientKey, payload, messageId, sender)
        ids += main
        return main to ids
    }

    suspend fun profileIfNeeded(recipientKey: String): String? {
        val profile = settings.profile.value
        val contact = contacts.get(recipientKey)
        if (contact != null && contact.profileSentVersion >= profile.version) return null
        val id = seal(recipientKey, profilePayload(recipientKey))
        contacts.setProfileSent(recipientKey, profile.version)
        return id
    }

    /**
     * Vorstellung nach dem Hinzufügen — immer, auch wenn das Profil schon bekannt ist.
     * [viaDirectory]: gefunden über Telefonnummer/E-Mail im Adressbuch (die Gegenseite erfährt es).
     */
    suspend fun introduce(recipientKey: String, viaDirectory: Boolean = false): String {
        val id = seal(recipientKey, profilePayload(recipientKey, intro = true, viaDirectory = viaDirectory))
        contacts.setProfileSent(recipientKey, settings.profile.value.version)
        return id
    }

    /** Eigenes Profil für [recipientKey] — Profilbild, Banner und Info nur, wenn er sie sehen darf. */
    suspend fun profilePayload(recipientKey: String, intro: Boolean = false, viaDirectory: Boolean = false): Payload.Profile {
        val profile = settings.profile.value
        val privacy = settings.settings.value
        val photo = visibleTo(recipientKey, privacy.profilePhotoVisibility)
        return Payload.Profile(
            name = profile.name,
            about = if (visibleTo(recipientKey, privacy.aboutVisibility)) profile.about else "",
            avatar = if (photo) media.read(profile.avatarPath) else null,
            banner = if (photo) media.read(profile.bannerPath) else null,
            version = profile.version,
            intro = intro,
            pushEndpoint = privacy.advertisedPushEndpoint,
            viaDirectory = intro && viaDirectory,
        )
    }

    /** Darf [key] etwas mit dieser Sichtbarkeit sehen? „Meine Kontakte" = gespeicherte Kontakte. */
    suspend fun visibleTo(key: String?, visibility: Int): Boolean = when (visibility) {
        Visibility.EVERYONE -> true
        Visibility.CONTACTS -> key != null && contacts.get(key)?.saved == true
        else -> false
    }

    fun announce(ids: List<String>) = engine().announce(ids)

    /** Neues Profil sofort an direkt verbundene Geräte; Kontakte bekommen es mit der nächsten Nachricht. */
    fun broadcastProfile() = engine().broadcastProfile()

    companion object {
        private const val INITIAL_HOPS = 4
    }
}
