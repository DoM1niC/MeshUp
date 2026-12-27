package eu.threedns.meshup.data

import android.util.Log
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.EnvelopeEntity
import eu.threedns.meshup.data.db.OwnRelayEntity
import eu.threedns.meshup.devices.DeliveryTargets
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.NodeHints
import eu.threedns.meshup.mesh.protocol.AwayInfo
import eu.threedns.meshup.mesh.protocol.BroadcastRef
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.NetIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Versiegelt Inhalte für einen Empfänger und legt sie in den Umschlagspeicher.
 *
 * Mehrgeräte: Empfänger ist ein Konto. Kennen wir seine geprüfte Geräteliste und hat er mehrere Geräte, bekommt
 * jedes einen eigenen Umschlag (mit eigener Zustellquittung), der Inhalt steckt dann in der Mehrgeräte-Hülle
 * [Payload.MultiDevice]. Sonst – ohne Liste oder nur mit D0 = A – genau ein Umschlag an das Konto, Byte für Byte
 * wie vor den Mehrgeräten. Pseudonyme versiegeln immer nur an den einen Schlüssel.
 *
 * Phase 3: Was dieses Gerät in einem Chat schickt, bekommen auch die anderen eigenen Geräte ([sealToChat], Abgleich in
 * [Payload.Own]). Ein Zweitgerät schickt Konten, die seine Absender-Hülle nicht verstehen, nichts direkt – es reicht
 * den Inhalt seinem Hauptgerät, das ihn als Konto neu versiegelt ([Payload.Own.relay]); bis das Hauptgerät ihn abholt,
 * „wartet“ er dort (own_relays).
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
    private val local get() = deviceLists.local

    /**
     * Postfach (mesh.Mailbox): Hinweise auf die eigenen Postfächer samt Ablage-Token für einen Kontakt (Konto) – für Profil und
     * Node-Hinweis. Leer = keins (mehr); null = nichts sagen. Setzt der AppContainer.
     */
    var mailboxHints: suspend (String) -> List<eu.threedns.meshup.mesh.protocol.MailboxHint>? = { null }

    /**
     * Sammel-Ablage (mesh.FanStore, docs/plan-sender-keys.md Etappe 1): Inhalte, die an mehrere Geräte gehen, merkt sie sich einmal
     * verschlüsselt – die Mailbox legt sie für nicht verbundene Geräte dann gesammelt ab. null = aus. Setzt der AppContainer.
     */
    var fans: eu.threedns.meshup.mesh.FanStore? = null

    /**
     * Postfach-Hinweise für [recipientKey] – nur, wenn der Umschlag direkt von diesem Gerät kommt: Über das Hauptgerät
     * weitergereicht, hielte der Empfänger sie für die des Hauptgeräts.
     */
    suspend fun mailboxHintsFor(recipientKey: String): List<eu.threedns.meshup.mesh.protocol.MailboxHint>? =
        if (needsRelay(recipientKey)) null else mailboxHints(recipientKey)

    /**
     * Ergebnis von [sealWithProfile]: [main] = der Umschlag an das Konto bzw. sein erstes Gerät, [devices] = die an
     * weitere Geräte desselben Empfängers, [all] = alle erzeugten IDs samt Profil und Geräteliste. [viaPrimary] = Zweitgerät:
     * [main] geht an das eigene Hauptgerät, das an den Empfänger weiterreicht – seine Quittung heißt noch nicht zugestellt.
     */
    data class Sealed(val main: String, val all: List<String>, val devices: List<String> = emptyList(), val viaPrimary: Boolean = false)

    /**
     * Ergebnis von [sealToChat]: je direkt erreichtem Empfänger seine Umschläge ([direct]), die Empfänger, die das
     * Hauptgerät erreicht ([viaPrimary], nur auf Zweitgeräten), und alle IDs zum Verschicken.
     */
    class ChatSealed(val direct: Map<String, Sealed>, val viaPrimary: List<String>, val all: List<String>)

    /**
     * Legt die Umschläge ab, verschickt sie aber noch nicht (siehe [announce]). Liefert ihre IDs: einen je Gerät
     * des Empfängers, ohne Mehrgeräte-Liste genau einen. Auf einem Zweitgerät geht der Inhalt an Konten, die seine
     * Absender-Hülle nicht verstehen, über das Hauptgerät (ein Umschlag dorthin).
     */
    suspend fun seal(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = device,
        ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS,
    ): List<String> {
        // Netze über eine Bridge: Kontakte dort (x:…) haben keinen Schlüssel – an sie geht nie ein Umschlag.
        if (!NetIds.isKey(recipientKey)) {
            Log.w(TAG, "Kein Umschlag an ${recipientKey.take(12)}: kein MeshUp-Schlüssel")
            return emptyList()
        }
        val own = sender === device
        if (own && needsRelay(recipientKey)) {
            sealRelay(listOf(recipientKey), Codec.encodePayload(payload), messageId, ttlMillis, chat = null, mirror = false)?.let { return listOf(it) }
        }
        return sealDirect(recipientKey, payload, messageId, sender, ttlMillis)
    }

    /**
     * Wie [seal], aber nie über das Hauptgerät. [fan] = derselbe Inhalt geht an mehrere (Gruppe, Stand): ihn zusätzlich für die
     * Sammel-Ablage merken ([fans]) – je Gerät mit dem kleinen Inhalt [Payload.Shared], der auf diesen Umschlag verweist.
     */
    private suspend fun sealDirect(
        recipientKey: String,
        payload: Payload,
        messageId: String?,
        sender: KeyPair,
        ttlMillis: Long,
        fan: Boolean = false,
    ): List<String> {
        val own = sender === device
        val targets = if (own) deviceLists.targetsFor(recipientKey) else DeliveryTargets.single(recipientKey)
        // Zweitgerät: alles in der Absender-Hülle, dazu die eigene Geräteliste (und Push-Adresse dieses Geräts), bis der
        // Empfänger sie bestätigt hat – so ordnet er dieses Gerät dem Konto zu, auch wenn der Umschlag als erster ankommt.
        // Pseudonyme nie.
        val secondary = own && !local.isPrimary
        val list = if (secondary) deviceLists.senderListFor(recipientKey) else null
        val hull = if (secondary) DeviceEnvelopes.Sender(deviceLists.ownVersion(), list?.signed, devicePushEndpoint()) else null
        val inner = Codec.encodePayload(payload)
        // Sammel-Ablage nur von der Hauptidentität (Pseudonyme legen nie im Postfach ab) und nur mit eingeschaltetem Postfach.
        val store = fans?.takeIf { fan && own && settings.settings.value.mailboxEnabled }
        val content = store?.let { s -> runCatching { withContext(Dispatchers.Default) { s.contentFor(inner) } }.getOrNull() }
        val ids = DeviceEnvelopes.plan(targets, inner, hull).map { (deviceKey, bytes) ->
            val sealed = sealOneFull(deviceKey, recipientKey, bytes, messageId, sender, ttlMillis)
            if (store != null && content != null) {
                runCatching {
                    val pointer = Codec.encodePayload(eu.threedns.meshup.mesh.SharedContent.pointer(content.blob, sealed.id.hexToBytes(), sealed.ack))
                    val small = DeviceEnvelopes.plan(targets, pointer, hull).first { it.first == deviceKey }.second
                    store.add(eu.threedns.meshup.mesh.FanStore.Ref(sealed.id, content.key, deviceKey, small, sealed.expiresAt, sealed.hops))
                }.onFailure { Log.w(TAG, "Sammel-Ablage nicht vorbereitet: ${it.message}") }
            }
            sealed.id
        }
        if (list != null && ids.isNotEmpty()) deviceLists.markSent(recipientKey, list.version, ids.first())
        return ids
    }

    /**
     * Sammel-Ablage: der kleine Umschlag zu [ref] an dessen Gerät (frisch versiegelt, gilt so lange wie der gewöhnliche) – für das
     * Postfach (mesh.Mailbox). null, wenn der gewöhnliche gleich abläuft.
     */
    suspend fun sealShared(ref: eu.threedns.meshup.mesh.FanStore.Ref, now: Long = System.currentTimeMillis()): ByteArray? {
        val ttl = ref.expiresAt - now
        if (ttl < MIN_SHARED_TTL_MS || !NetIds.isKey(ref.device)) return null
        val sealed = withContext(Dispatchers.Default) {
            EnvelopeCrypto.seal(sender = device, recipientKey = ref.device.hexToBytes(), payload = ref.payload, createdAt = now, ttlMillis = ttl)
        }
        return sealed.envelope.withHops(Crypto.random.nextInt(INITIAL_HOPS)).encode()
    }

    /**
     * Zweitgerät: Muss [recipientKey] über das Hauptgerät erreicht werden? Ja für Konten, die die Absender-Hülle nicht
     * verstehen oder deren Fähigkeiten unbekannt sind (siehe [DeviceRouting.viaPrimary]). Nie auf dem Hauptgerät, nie an
     * das eigene Konto.
     */
    suspend fun needsRelay(recipientKey: String): Boolean {
        if (!NetIds.isKey(recipientKey)) return false
        if (local.isPrimary || local.isOwnKey(recipientKey) || deviceLists.isOwnDevice(recipientKey)) return false
        if (deviceLists.primaryDevice() == null) return false
        val features = contacts.get(recipientKey)?.features ?: 0
        return DeviceRouting.viaPrimary(features, deviceLists.targetsFor(recipientKey).keys.size)
    }

    /** Ein versiegelter eigener Umschlag: ID, Quittungsgeheimnis, Ablauf und Startwert der Weiterreichungen. */
    private class SealedOne(val id: String, val ack: ByteArray, val expiresAt: Long, val hops: Int)

    /**
     * Ein Umschlag an Gerät [deviceKey] des Kontos [recipientKey] (auf dessen Hauptgerät derselbe Schlüssel). [storedDevice] =
     * welches Gerät im Speicher steht (Weckruf, Tunnel am Mesh-Node) – sonst [deviceKey].
     */
    private suspend fun sealOne(
        deviceKey: String,
        recipientKey: String,
        payload: ByteArray,
        messageId: String?,
        sender: KeyPair,
        ttlMillis: Long,
        storedDevice: String = deviceKey,
    ): String = sealOneFull(deviceKey, recipientKey, payload, messageId, sender, ttlMillis, storedDevice).id

    private suspend fun sealOneFull(
        deviceKey: String,
        recipientKey: String,
        payload: ByteArray,
        messageId: String?,
        sender: KeyPair,
        ttlMillis: Long,
        storedDevice: String = deviceKey,
    ): SealedOne {
        // Letzte Sicherung: Eine x:-ID (Netze über eine Bridge) ergäbe sonst stillschweigend falsche Schlüsselbytes.
        if (!NetIds.isKey(deviceKey)) throw eu.threedns.meshup.mesh.protocol.ProtocolException("Kein MeshUp-Schlüssel: ${deviceKey.take(12)}")
        val now = System.currentTimeMillis()
        // X25519 und Verschlüsselung nie auf dem Main-Thread (Aufrufe aus der Oberfläche, Live-Standort).
        val sealed = withContext(Dispatchers.Default) {
            EnvelopeCrypto.seal(
                sender = sender,
                recipientKey = deviceKey.hexToBytes(),
                payload = payload,
                createdAt = now,
                ttlMillis = ttlMillis,
            )
        }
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
                deviceKey = storedDevice,
                // Postfach (mesh.Mailbox): nie für Pseudonyme – das Ablage-Token gehört zur Hauptidentität.
                mailbox = if (sender === device) eu.threedns.meshup.mesh.MailboxState.OPEN else eu.threedns.meshup.mesh.MailboxState.NEVER,
            ),
        )
        return SealedOne(id, sealed.ackSecret, e.expiresAt, e.hops)
    }

    /**
     * Mehrgeräte Phase 7: Pseudonym-Abgleich [payload] von Pseudonym [sender] an den Zustellschlüssel [deliveryKey] des eigenen
     * Geräts [device]. Im Speicher steht der Umschlag wie jeder Abgleich an dieses Gerät (Weckruf und Tunnel wie für jedes
     * eigene Gerät) – den Zustellschlüssel erfährt so kein Mesh-Node und kein Push-Dienst, nur der Empfänger-Tag im Kopf
     * gehört zu ihm.
     */
    suspend fun sealToPseudonymDevice(sender: KeyPair, deliveryKey: String, device: String, payload: Payload): String =
        sealOne(deliveryKey, local.accountId, Codec.encodePayload(payload), null, sender, MeshEngine.ENVELOPE_TTL_MS, storedDevice = device)

    /**
     * Wie [seal], schickt aber vorher das eigene Profil, falls der Empfänger es in dieser Version noch nicht
     * bekommen hat, und die eigene Geräteliste, solange er sie nicht bestätigt hat. Pseudonyme verschicken
     * beides nie — das würde sie verraten. Über das Hauptgerät gehen weder Profil noch Liste (es schickt seine selbst).
     */
    suspend fun sealWithProfile(
        recipientKey: String,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = device,
        fan: Boolean = false,
    ): Sealed {
        if (sender === device && needsRelay(recipientKey)) {
            val ids = seal(recipientKey, payload, messageId)
            return Sealed(main = ids.first(), all = ids, viaPrimary = true)
        }
        val ids = mutableListOf<String>()
        if (sender === device) {
            profileIfNeeded(recipientKey)?.let { ids += it }
            ids += deviceListIfNeeded(recipientKey)
        }
        val sealed = sealDirect(recipientKey, payload, messageId, sender, MeshEngine.ENVELOPE_TTL_MS, fan)
        ids += sealed
        return Sealed(main = sealed.first(), all = ids, devices = sealed.drop(1))
    }

    /**
     * Inhalt an alle [recipients] eines Chats – und an die anderen eigenen Geräte. Direkt erreichte Empfänger bekommen
     * ihre Umschläge wie mit [seal] (mit [withProfile] wie mit [sealWithProfile]); auf einem Zweitgerät gehen die
     * übrigen gesammelt über das Hauptgerät (ein Umschlag, [Payload.Own.relay]). [chat] = Chat für den Abgleich
     * ([Payload.Own]); null = kein Abgleich. [mirror] = abgleichen, auch ohne Chat (eigener Status, Phase 4). Pseudonyme
     * gleichen nie ab und reichen nie weiter (Phase 7: anonyme Gruppen gleichen sich über ChatRepository.pseudonyms ab, nicht
     * hier). Der Abgleich ist ein Zusatz: Scheitert nur er, gehen die Umschläge an die Empfänger trotzdem raus. [broadcast] =
     * Kopie einer Rundnachricht (Phase 7, [Payload.Own.broadcast]).
     */
    suspend fun sealToChat(
        chat: String?,
        recipients: List<String>,
        payload: Payload,
        messageId: String? = null,
        sender: KeyPair = device,
        ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS,
        withProfile: Boolean = false,
        mirror: Boolean = chat != null,
        broadcast: BroadcastRef? = null,
    ): ChatSealed {
        // Netze über eine Bridge: Teilnehmer dort (x:…) bekommen nichts direkt – dorthin geht es als NetSend an die Bridge.
        val recipients = recipients.filter { NetIds.isKey(it) }
        val own = sender === device
        val relayed = if (own) recipients.filter { needsRelay(it) }.toSet() else emptySet()
        val plan = DeviceRouting.chatPlan(
            recipients = recipients,
            relayed = relayed,
            chat = chat.takeIf { own },
            // Phase 5b: auch an ein Gerät, das gerade gekoppelt wird (es bekommt nach, was nach dem Schnappschuss geschah).
            ownDevices = if (own) deviceLists.syncDevices() else emptyList(),
            primary = deviceLists.primaryDevice(),
            maxRelay = MAX_RELAY_RECIPIENTS,
            mirror = own && mirror,
        )
        val direct = LinkedHashMap<String, Sealed>()
        val all = mutableListOf<String>()
        // Derselbe Inhalt an mehrere: für die Sammel-Ablage merken (mesh.FanStore) – im Postfach dann einmal statt je Gerät.
        val fan = plan.direct.size >= eu.threedns.meshup.mesh.FanPlan.MIN_ITEMS
        for (r in plan.direct) {
            val sealed = if (withProfile && own) {
                sealWithProfile(r, payload, messageId, sender, fan)
            } else {
                sealDirect(r, payload, messageId, sender, ttlMillis, fan).let { Sealed(it.first(), it, it.drop(1)) }
            }
            direct[r] = sealed
            all += sealed.all
        }
        if (own && (plan.relay.isNotEmpty() || plan.ownDevices.isNotEmpty())) {
            val inner = Codec.encodePayload(payload)
            // Ans Hauptgerät: weiterreichen und – wenn es ein Chat ist – zugleich abgleichen (ein Umschlag mit dem Inhalt; in
            // großen Gruppen mehrere, damit die Liste der Empfänger in die Reserve des Umschlags passt).
            plan.relay.forEachIndexed { i, chunk ->
                all += listOfNotNull(sealRelay(chunk, inner, messageId, ttlMillis, chat, mirror = plan.mirrorWithRelay && i == 0, broadcast = broadcast))
            }
            if (plan.ownDevices.isNotEmpty()) {
                all += runCatching { sealOwnTo(plan.ownDevices, chat, inner, messageId, ttlMillis, broadcast) }
                    .onFailure { Log.w(TAG, "Abgleich an eigene Geräte nicht versiegelt: ${it.message}") }
                    .getOrDefault(emptyList())
            }
        }
        return ChatSealed(direct, plan.relay.flatten(), all)
    }

    /**
     * Abgleich an die anderen eigenen Geräte ([Payload.Own], als eigenes Ereignis zu übernehmen) – nichts mit nur einem Gerät.
     * Phase 5b: auch an ein Gerät, das gerade gekoppelt wird ([DeviceLists.syncDevices]).
     */
    suspend fun sealOwn(
        chat: String?,
        inner: ByteArray,
        tag: String? = null,
        ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS,
    ): List<String> = sealOwnTo(deviceLists.syncDevices(), chat, inner, tag, ttlMillis)

    /** Phase 5b: Abgleich-Ereignis [payload] nur an das eigene Gerät [device] (etwa laufende Status an ein neues Gerät). */
    suspend fun syncOwnTo(device: String, chat: String?, payload: Payload, tag: String? = null, ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS): List<String> =
        sealOwnTo(listOf(device), chat, Codec.encodePayload(payload), tag, ttlMillis)

    private suspend fun sealOwnTo(
        devices: List<String>,
        chat: String?,
        inner: ByteArray,
        tag: String?,
        ttlMillis: Long,
        broadcast: BroadcastRef? = null,
    ): List<String> {
        if (devices.isEmpty()) return emptyList()
        val own = Codec.encodePayload(Payload.Own(chat = chat, inner = inner, tag = tag, push = devicePushEndpoint(), broadcast = broadcast))
        // Reine Abgleich-Umschläge zählen nicht als Zustellweg der Nachricht (Fehlschlag, Löschen, Erneut senden).
        val envelopeTag = tag?.let { OWN_TAG_PREFIX + it }
        return devices.map { sealToOwnDevice(it, own, envelopeTag, ttlMillis) }
    }

    /** Abgleich-Ereignis [payload] (etwa [Payload.DeleteForMe]) an die anderen eigenen Geräte. */
    suspend fun syncOwn(chat: String?, payload: Payload, tag: String? = null): List<String> =
        sealOwn(chat, Codec.encodePayload(payload), tag)

    /** [payload] unverändert an jedes andere eigene Gerät (Brücke: [Payload.Bridged]). */
    suspend fun sealToOwnDevices(payload: Payload, ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS): List<String> {
        val others = deviceLists.otherOwnDevices()
        if (others.isEmpty()) return emptyList()
        val bytes = Codec.encodePayload(payload)
        return others.map { sealToOwnDevice(it, bytes, null, ttlMillis) }
    }

    /** Phase 5b: [payload] unverändert an das eigene Gerät [device] (Brücke an ein Gerät, das gerade gekoppelt wird). */
    suspend fun sealToOwnDevice(device: String, payload: Payload, ttlMillis: Long = MeshEngine.ENVELOPE_TTL_MS): String =
        sealToOwnDevice(device, Codec.encodePayload(payload), null, ttlMillis)

    /**
     * Zweitgerät: [inner] für [recipients] ans Hauptgerät, das als Konto neu versiegelt; [mirror] = zugleich als eigenes
     * Ereignis in [chat] übernehmen. Merkt sich je Empfänger, dass der Umschlag „auf das Hauptgerät wartet“. null ohne
     * Hauptgerät in der Liste.
     */
    private suspend fun sealRelay(
        recipients: List<String>,
        inner: ByteArray,
        tag: String?,
        ttlMillis: Long,
        chat: String?,
        mirror: Boolean,
        broadcast: BroadcastRef? = null,
    ): String? {
        val primary = deviceLists.primaryDevice() ?: return null
        // Eine Bestätigung trägt keine Nachrichten-ID: Das Hauptgerät versiegelt sie neu wie jede andere (ohne Zustellstand).
        val messageTag = tag.takeIf { it != RECEIPT_TAG }
        val own = Payload.Own(
            chat = chat,
            inner = inner,
            mirror = mirror,
            relay = recipients,
            tag = messageTag,
            ttl = ttlMillis.takeIf { it != MeshEngine.ENVELOPE_TTL_MS } ?: 0,
            push = devicePushEndpoint(),
            broadcast = broadcast.takeIf { mirror },
        )
        val id = sealToOwnDevice(primary, Codec.encodePayload(own), tag, ttlMillis)
        val now = System.currentTimeMillis()
        db.ownRelays().insertAll(recipients.map { OwnRelayEntity(id, it, messageTag, origin = null, createdAt = now) })
        Log.i(TAG, "Über das Hauptgerät an ${recipients.size} Empfänger (${recipients.joinToString { it.take(8) }})")
        return id
    }

    /** Ein Umschlag an das eigene Gerät [deviceKey] (Hülle wie an jedes Gerät des eigenen Kontos). */
    private suspend fun sealToOwnDevice(deviceKey: String, payload: ByteArray, messageId: String?, ttlMillis: Long): String {
        val me = local.accountId
        val targets = DeliveryTargets(me, listOf(deviceKey), deviceLists.ownVersion())
        val hull = if (!local.isPrimary) DeviceEnvelopes.Sender(deviceLists.ownVersion(), null) else null
        val (key, bytes) = DeviceEnvelopes.plan(targets, payload, hull).single()
        return sealOne(key, me, bytes, messageId, device, ttlMillis)
    }

    suspend fun profileIfNeeded(recipientKey: String): List<String>? {
        if (!NetIds.isKey(recipientKey)) return null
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
        // Die Geräteliste geht nur an MeshUp-Konten, nie an x:-IDs (Netze über eine Bridge).
        if (!NetIds.isKey(recipientKey)) return emptyList()
        val own = deviceLists.pendingFor(recipientKey) ?: return emptyList()
        val ids = seal(recipientKey, Payload.DeviceList.of(own.signed))
        if (ids.isNotEmpty()) deviceLists.markSent(recipientKey, own.version, ids.first())
        return ids
    }

    /**
     * Vorstellung nach dem Hinzufügen — immer, auch wenn das Profil schon bekannt ist; dazu die Geräteliste.
     * [viaDirectory]: gefunden über Telefonnummer/E-Mail im Adressbuch (die Gegenseite erfährt es). [viaGroup]: Anfrage aus
     * dieser MeshUp-Gruppe heraus (data.ContactRequests.viaGroup).
     */
    suspend fun introduce(recipientKey: String, viaDirectory: Boolean = false, viaGroup: String? = null): List<String> {
        // Blockiert: keine Vorstellung (sie käme bei ihm als „hat dich hinzugefügt“ an).
        if (!NetIds.isKey(recipientKey) || contacts.get(recipientKey)?.blocked == true) return emptyList()
        val ids = seal(recipientKey, profilePayload(recipientKey, intro = true, viaDirectory = viaDirectory, viaGroup = viaGroup))
        contacts.setProfileSent(recipientKey, settings.profile.value.version)
        return ids + deviceListIfNeeded(recipientKey)
    }

    /**
     * Eigenes Profil für [recipientKey] — Profilbild, Banner und Info nur, wenn er sie sehen darf. [viaDirectory] und [viaGroup]
     * (Herkunft einer Kontaktanfrage) gehen nur mit [intro] mit. Blockierte bekommen nur den Namen: ohne Bilder und Info (sie
     * löschen die bisherigen), ohne Push-Adresse und ohne eigene Mesh-Nodes – wecken und als Gast erreichen sollen sie uns nicht.
     */
    suspend fun profilePayload(recipientKey: String, intro: Boolean = false, viaDirectory: Boolean = false, viaGroup: String? = null): Payload.Profile {
        val profile = settings.profile.value
        val privacy = settings.settings.value
        val blocked = contacts.get(recipientKey)?.blocked == true
        val photo = visibleTo(recipientKey, privacy.profilePhotoVisibility)
        return Payload.Profile(
            name = profile.name,
            about = if (visibleTo(recipientKey, privacy.aboutVisibility)) profile.about else "",
            avatar = if (photo) media.read(profile.avatarPath) else null,
            banner = if (photo) media.read(profile.bannerPath) else null,
            version = profile.version,
            intro = intro,
            pushEndpoint = accountPushEndpoint().takeUnless { blocked },
            viaDirectory = intro && viaDirectory,
            // Eigene Mesh-Nodes: Wer keinen davon nutzt, erreicht uns als Gast darüber (mesh.NodeHints).
            nodes = if (blocked) emptyList() else NodeHints.advertised(privacy.meshNodesEnabled, privacy.meshNodes),
            viaGroup = viaGroup?.takeIf { intro && GroupInvite.isValidGroupId(it) },
            // Eigene Postfächer mit Ablage-Token nur für ihn (mesh.Mailbox).
            mailboxes = mailboxHintsFor(recipientKey),
            // Abwesenheit (data.Away) – Blockierte erfahren nichts davon und verlieren eine frühere.
            away = privacy.away.info()?.let { if (blocked) AwayInfo(version = it.version) else it },
        )
    }

    /**
     * Push-Adresse im Profil (Umschlag), mit der Kontakte das Konto wecken: auf dem Hauptgerät die eigene, auf einem
     * Zweitgerät die des Hauptgeräts vom Koppeln – Kontakte übernehmen sie ohnehin nur vom Hauptgerät. Die Adressen der
     * Zweitgeräte gehen je Gerät in ihrer Absender-Hülle mit ([devicePushEndpoint], Phase 3).
     */
    fun accountPushEndpoint(): String? {
        val privacy = settings.settings.value
        return if (local.isPrimary) privacy.advertisedPushEndpoint else privacy.primaryPushEndpoint
    }

    /** Push-Adresse dieses Geräts (ntfy oder FCM), wie es sie verteilt; null = nicht weckbar. */
    fun devicePushEndpoint(): String? = settings.settings.value.advertisedPushEndpoint

    /**
     * Darf [key] etwas mit dieser Sichtbarkeit sehen? „Meine Kontakte" = gespeicherte Kontakte. Blockierte nie – auch nicht bei
     * „Alle“ (wie bei WhatsApp: kein Profilbild, keine Info, kein „zuletzt online“).
     */
    suspend fun visibleTo(key: String?, visibility: Int): Boolean {
        val contact = key?.let { contacts.get(it) }
        if (contact?.blocked == true) return false
        return when (visibility) {
            Visibility.EVERYONE -> true
            Visibility.CONTACTS -> contact?.saved == true
            else -> false
        }
    }

    fun announce(ids: List<String>) = engine().announce(ids)

    /** Neues Profil sofort an direkt verbundene Geräte; Kontakte bekommen es mit der nächsten Nachricht. */
    fun broadcastProfile() = engine().broadcastProfile()

    /** Eben blockiert: Verbindungen zu allen Geräten des Kontos [account] trennen, vorher Profil und Status wie für Blockierte. */
    fun shutOut(account: String) = engine().shutOut(account)

    companion object {
        private const val TAG = "Outbox"
        private const val INITIAL_HOPS = 4

        /** Kennung reiner Abgleich-Umschläge im Speicher: „own:“ + Nachrichten-ID. */
        const val OWN_TAG_PREFIX = "own:"

        /**
         * Kennung reiner Bestätigungen im Speicher (Lesebestätigung, „Abgespielt“, Zustellweg): Für sie weckt die App
         * niemanden per Push und bleibt danach nicht wach – sie gehen beim nächsten Kontakt mit (push.WakeWait).
         * Bleibt lokal: Ans Hauptgerät geht sie nicht mit ([sealRelay]).
         */
        const val RECEIPT_TAG = "receipt"

        /**
         * Kennung der „zuletzt online“-Hinweise im Speicher ([Payload.LastSeen], data.SeenNotes): je Empfänger nur der neueste
         * (ein neuer ersetzt den alten, auch im Postfach am Node). Für sie weckt niemand, kein Tunnel wird ihretwegen angefragt
         * (envelopes.observePendingDevices), abgelegt wird nur an Nodes mit Plätzen (mesh.MailboxRules.slot).
         */
        const val SEEN_TAG = "seen"

        /** Höchstens so viele Empfänger je Umschlag ans Hauptgerät (je ~70 Byte, siehe PayloadBudget.RESERVE). */
        const val MAX_RELAY_RECIPIENTS = 40

        /** Kürzer gültig lohnt keine Sammel-Ablage mehr. */
        private const val MIN_SHARED_TTL_MS = 10 * 60_000L
    }
}

