package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.EnvelopeEntity
import eu.threedns.meshup.devices.DeliveryTargets
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Versiegelt Inhalte für einen Empfänger und legt sie in den Umschlagspeicher.
 *
 * Mehrgeräte: Empfänger ist ein Konto. Kennen wir seine geprüfte Geräteliste und hat er mehrere Geräte, bekommt
 * jedes einen eigenen Umschlag (mit eigener Zustellquittung), der Inhalt steckt dann in der Mehrgeräte-Hülle
 * [Payload.MultiDevice]. Sonst – ohne Liste oder nur mit D0 = A – genau ein Umschlag an das Konto, Byte für Byte
 * wie vor den Mehrgeräten. Pseudonyme versiegeln immer nur an den einen Schlüssel.
 */
class Outbox(
    private val db: AppDatabase,
    private val device: KeyPair,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val deviceLists: DeviceLists,
    private val engine: () -> MeshEngine,
) {
    private val envelopes = db.envelopes()
    private val contacts = db.contacts()

    /**
     * Ergebnis von [sealWithProfile]: [main] = der Umschlag an das Konto bzw. sein erstes Gerät, [devices] = die an
     * weitere Geräte desselben Empfängers, [all] = alle erzeugten IDs samt Profil und Geräteliste.
     */
    data class Sealed(val main: String, val all: List<String>, val devices: List<String> = emptyList())

    /**
     * Legt die Umschläge ab, verschickt sie aber noch nicht (siehe [announce]). Liefert ihre IDs: einen je Gerät
     * des Empfängers, ohne Mehrgeräte-Liste genau einen.
     */
    suspend fun seal(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = device,
        ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS,
    ): List<String> {
        val own = sender === device
        val targets = if (own) deviceLists.targetsFor(recipientKey) else DeliveryTargets.single(recipientKey)
        // Zweitgerät: alles in der Absender-Hülle, dazu die eigene Geräteliste, bis der Empfänger sie bestätigt hat –
        // so ordnet er dieses Gerät dem Konto zu, auch wenn der Umschlag als erster ankommt. Pseudonyme nie.
        val list = if (own && !deviceLists.local.isPrimary) deviceLists.senderListFor(recipientKey) else null
        val hull = if (own && !deviceLists.local.isPrimary) DeviceEnvelopes.Sender(deviceLists.ownVersion(), list?.signed) else null
        val ids = DeviceEnvelopes.plan(targets, Codec.encodePayload(payload), hull).map { (deviceKey, bytes) ->
            sealOne(deviceKey, recipientKey, bytes, messageId, sender, ttlMillis)
        }
        if (list != null && ids.isNotEmpty()) deviceLists.markSent(recipientKey, list.version, ids.first())
        return ids
    }

    /** Ein Umschlag an Gerät [deviceKey] des Kontos [recipientKey] (auf dessen Hauptgerät derselbe Schlüssel). */
    private suspend fun sealOne(
        deviceKey: String,
        recipientKey: String,
        payload: ByteArray,
        messageId: String?,
        sender: KeyPair,
        ttlMillis: Long,
    ): String {
        val now = System.currentTimeMillis()
        val sealed = EnvelopeCrypto.seal(
            sender = sender,
            recipientKey = deviceKey.hexToBytes(),
            payload = payload,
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
     * Wie [seal], schickt aber vorher das eigene Profil, falls der Empfänger es in dieser Version noch nicht
     * bekommen hat, und die eigene Geräteliste, solange er sie nicht bestätigt hat. Pseudonyme verschicken
     * beides nie — das würde sie verraten.
     */
    suspend fun sealWithProfile(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = device,
    ): Sealed {
        val ids = mutableListOf<String>()
        if (sender === device) {
            profileIfNeeded(recipientKey)?.let { ids += it }
            ids += deviceListIfNeeded(recipientKey)
        }
        val sealed = seal(recipientKey, payload, messageId, sender)
        ids += sealed
        return Sealed(main = sealed.first(), all = ids, devices = sealed.drop(1))
    }

    suspend fun profileIfNeeded(recipientKey: String): List<String>? {
        val profile = settings.profile.value
        val contact = contacts.get(recipientKey)
        if (contact != null && contact.profileSentVersion >= profile.version) return null
        val ids = seal(recipientKey, profilePayload(recipientKey))
        contacts.setProfileSent(recipientKey, profile.version)
        return ids
    }

    /**
     * Eigene signierte Geräteliste an einen Kontakt, solange er die aktuelle Version nicht bestätigt hat und keine
     * mehr unterwegs ist (Entscheidung 10: nur Kontakte und Gruppenmitglieder). Ältere Versionen verwerfen sie still
     * und quittieren trotzdem – danach geht sie dort nicht noch einmal hin.
     */
    suspend fun deviceListIfNeeded(recipientKey: String): List<String> {
        val own = deviceLists.pendingFor(recipientKey) ?: return emptyList()
        val ids = seal(recipientKey, Payload.DeviceList.of(own.signed))
        deviceLists.markSent(recipientKey, own.version, ids.first())
        return ids
    }

    /**
     * Vorstellung nach dem Hinzufügen — immer, auch wenn das Profil schon bekannt ist; dazu die Geräteliste.
     * [viaDirectory]: gefunden über Telefonnummer/E-Mail im Adressbuch (die Gegenseite erfährt es).
     */
    suspend fun introduce(recipientKey: String, viaDirectory: Boolean = false): List<String> {
        val ids = seal(recipientKey, profilePayload(recipientKey, intro = true, viaDirectory = viaDirectory))
        contacts.setProfileSent(recipientKey, settings.profile.value.version)
        return ids + deviceListIfNeeded(recipientKey)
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
            pushEndpoint = accountPushEndpoint(),
            viaDirectory = intro && viaDirectory,
        )
    }

    /**
     * Push-Adresse, die Kontakte zum Wecken des Kontos bekommen: auf dem Hauptgerät die eigene, auf einem Zweitgerät die
     * des Hauptgeräts vom Koppeln – Kontakte merken sich je Konto nur eine (Push je Gerät folgt mit Phase 3).
     */
    fun accountPushEndpoint(): String? {
        val privacy = settings.settings.value
        return if (deviceLists.local.isPrimary) privacy.advertisedPushEndpoint else privacy.primaryPushEndpoint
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
