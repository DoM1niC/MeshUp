package eu.threedns.meshup.data

import androidx.room3.withWriteTransaction
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.PollEntity
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceLimits
import eu.threedns.meshup.cards.CardPhotos
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExpiredEnvelope
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.GroupSync
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.groups.CommunityRules
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.groups.GroupModRules
import eu.threedns.meshup.groups.GroupStateRules
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.delivery.DeliveryPath
import eu.threedns.meshup.delivery.DeliveryRoute
import eu.threedns.meshup.delivery.RouteReports
import eu.threedns.meshup.mesh.EnvelopeArrival
import eu.threedns.meshup.mesh.MeshCallbacks
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.AboutSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.LinkProfile
import eu.threedns.meshup.mesh.NodeHints
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PresenceSignal
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Verarbeitet, was aus dem Mesh ankommt, und liefert der Engine Profil und Einstellungen. */
class IncomingHandler(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val activeConversation: StateFlow<String?>,
    /** Mitlesen im offenen Chat: Neues gilt gleich als gelesen und wird gebündelt bestätigt. */
    private val liveRead: LiveRead,
    private val transfers: () -> FileTransfers,
    private val presence: AppPresence,
    private val stories: StoryRepository,
    /** Funkspruch zur Sprachnachricht mit dieser ID schon live gehört (siehe radio.RadioManager.heardLive)? */
    private val radioHeard: (String) -> Boolean = { false },
    /** Notrufe von Kontakten und Antworten auf den eigenen (siehe sos.SosManager). */
    private val sos: () -> eu.threedns.meshup.sos.SosManager? = { null },
    /** Mehrgeräte: Gerätelisten – Geräteschlüssel → Konto, eigene Liste fürs Hello, Listen der Kontakte. */
    private val devices: DeviceLists,
    /** Mehrgeräte Phase 4: Zustand der eigenen Geräte abgleichen (Lesestand, Kontakte, Einstellungen …). */
    private val ownState: OwnState? = null,
    /**
     * Mehrgeräte Phase 7: für Entscheidungen mit Wartezeit (Beitrittsanfragen auf einem Zweitgerät); null = gleich
     * entscheiden.
     */
    private val scope: kotlinx.coroutines.CoroutineScope? = null,
    /** Mehrgeräte Phase 7: Pseudonyme auf mehreren eigenen Geräten – Zustellschlüssel und Übergabe. */
    private val pseudonymDevices: PseudonymDevices? = null,
    /** Mehrgeräte Phase 7: an die anderen eigenen Geräte mit einem Pseudonym weiterreichen, was an es ging. */
    private val pseudonymFanout: PseudonymFanout? = null,
) : MeshCallbacks {
    /** Netze über eine Bridge (Net*-Payloads gekoppelter Bridges); kommt nach dem Aufbau dazu (AppContainer). */
    var networks: eu.threedns.meshup.networks.Networks? = null

    /** Abgleich der eigenen Sticker-Sammlung (Payload.OwnStickers); kommt nach dem Aufbau dazu (AppContainer). */
    var stickerSync: StickerSync? = null

    /** Eigene Listen der Chatliste (Payload.OwnChatList); kommen nach dem Aufbau dazu (AppContainer). */
    var chatLists: ChatLists? = null

    /** MeshUp-Communitys (Payload.CommunityUpdate, Beitritt über die Community); kommen nach dem Aufbau dazu (AppContainer). */
    var communities: MeshCommunities? = null

    /** Einladungen zu Communitys (Payload.Message.communityInvite, Payload.CommunityInviteAnswer); setzt der AppContainer. */
    var invites: CommunityInvites? = null

    /** Feed (Payload.FeedPost, Folgen, Herzen; data.FeedRepository); setzt der AppContainer. */
    var feeds: FeedRepository? = null

    /**
     * Postfach (mesh.Mailbox): Quittungen, die ein Empfänger im Zustellweg mitschickt, weil er unsere Umschläge aus dem Postfach
     * eines Mesh-Nodes abgeholt hat – an die Engine (MeshEngine.confirmAcks). Setzt der AppContainer.
     */
    var mailboxAcks: ((List<Pair<String, ByteArray>>) -> Unit)? = null

    private val contacts = db.contacts()
    private val conversations = db.conversations()
    private val groups = db.groups()
    private val messages = db.messages()
    private val receipts = db.receipts()
    private val myKey get() = repo.myKey
    private val local get() = repo.identities.local

    /**
     * Mehrgeräte Phase 3: Abgleich mit den eigenen anderen Geräten und Weiterreichen im Auftrag eines Zweitgeräts; ab Phase 4
     * auch der Zustand der Geräte ([OwnState]).
     */
    private val ownSync = OwnSync(
        db, repo, media, outbox, notifier, transfers, devices,
        groupUpdate = { u, self -> onGroupUpdate(self, u, self, own = true) },
        state = ownState,
        ownGroup = { onOwnGroup(it) },
        netStory = { stories.receiveNetFromOwn(it) },
        stickers = { from, p -> stickerSync?.apply(from, p) },
        chatList = { chatLists?.apply(it) },
        community = { communities?.onUpdate(myKey, it, own = true) },
        groupLeft = { communities?.ownLeft(it) },
        communityInvite = { chat, m -> invites?.ownSent(chat, m) },
        communityInviteAnswer = { invites?.onAnswer(myKey, it, own = true) },
        feed = { chat, p -> onOwnFeed(chat, p) },
    )

    /** Zustellweg an Absender, wenn ihr Umschlag weitergereicht ankam (Nachrichteninfo). */
    private val routes = RouteReports.via(outbox)

    /** Endstände von Umfragen, die vor der Umfrage kamen ([PendingPollCloses]) – in einer kleinen Datei. */
    private val pollClosesFile = media.stateFile(POLL_CLOSES_FILE)
    private val pollCloses by lazy { PendingPollCloses.decode(runCatching { pollClosesFile.readText() }.getOrNull(), System.currentTimeMillis()) }

    /** Löschungen und Bearbeitungen, die vor ihrer Nachricht kamen ([PendingChanges]) – ebenso. */
    private val changesFile = media.stateFile(CHANGES_FILE)
    private val changes by lazy { PendingChanges.decode(runCatching { changesFile.readText() }.getOrNull(), System.currentTimeMillis()) }

    /** Geräteschlüssel → Konto; unbekannte Schlüssel und Hauptgeräte (D0 = A) bleiben, wie sie sind. */
    private fun accountOf(deviceKey: String): String = devices.accountOf(deviceKey)

    // ---------------------------------------------------------------- Profil & Einstellungen

    override fun currentHello(): Hello {
        val p = settings.profile.value
        // Der Gruß geht an jedes Gerät in Reichweite — eingeschränkte Info nur per Profil an Kontakte.
        val aboutPublic = settings.settings.value.aboutVisibility == Visibility.EVERYONE
        // Bei „Niemand“ fehlt die Prüfsumme: Gegenstellen löschen ein altes Bild schon beim Verbinden.
        // Bei „Meine Kontakte“ fragen sie per PROFILE_REQUEST nach und bekommen es nur, wenn sie dürfen.
        val photoShared = settings.settings.value.profilePhotoVisibility != Visibility.NOBODY
        return Hello(
            name = p.name,
            about = if (aboutPublic) p.about else "",
            aboutHidden = !aboutPublic,
            avatarHash = if (photoShared) p.avatarHash?.hexToBytes() else null,
            bannerHash = if (photoShared) p.bannerHash?.hexToBytes() else null,
            relay = settings.settings.value.relayEnabled,
            devices = devices.ownVersion(),
            features = Hello.FEATURES,
            // Zweitgerät: das Konto nennen, damit Kontakte die Liste anfragen und dieses Gerät zuordnen.
            account = repo.identities.local.takeUnless { it.isPrimary }?.accountKey,
        )
    }

    override suspend fun linkProfile(peerKey: String): LinkProfile {
        val account = accountOf(peerKey)
        val p = settings.profile.value
        val privacy = settings.settings.value
        val photo = outbox.visibleTo(account, privacy.profilePhotoVisibility)
        // Die Push-Adresse nur an bekannte Kontakte und die eigenen Geräte, nicht an jedes Gerät in Reichweite. Über die
        // Verbindung spricht dieses Gerät selbst: seine eigene Adresse (Push je Gerät); ältere Versionen übernehmen sie nur
        // vom Hauptgerät (D0 = Konto), wo sie dieselbe ist wie bisher.
        val known = devices.isOwnDevice(peerKey) || contacts.get(account)?.let { !it.blocked } == true
        return LinkProfile(
            name = p.name,
            about = if (outbox.visibleTo(account, privacy.aboutVisibility)) p.about else "",
            avatar = if (photo) media.read(p.avatarPath) else null,
            banner = if (photo) media.read(p.bannerPath) else null,
            pushEndpoint = outbox.devicePushEndpoint()?.takeIf { known },
        )
    }

    override suspend fun presenceFor(peerKey: String): PresenceSignal {
        val s = settings.settings.value
        val account = accountOf(peerKey)
        // Blockiert: nie online, kein „zuletzt online“ – auch nicht bei „Alle“ (die Gegenseite löscht den bisherigen).
        if (contacts.get(account)?.blocked == true) return PresenceSignal(active = false, lastActiveAgoMs = null)
        val lastSeen = outbox.visibleTo(account, s.lastSeenVisibility)
        val online = lastSeen || s.onlineVisibility == OnlineVisibility.EVERYONE
        val active = presence.active.value
        val last = presence.lastActive
        return PresenceSignal(
            active = active && online,
            lastActiveAgoMs = when {
                !lastSeen || last <= 0 -> null
                active -> 0
                else -> (System.currentTimeMillis() - last).coerceAtLeast(0)
            },
        )
    }

    override suspend fun aboutFor(peerKey: String): AboutSignal {
        val visible = outbox.visibleTo(accountOf(peerKey), settings.settings.value.aboutVisibility)
        return if (visible) AboutSignal(settings.profile.value.about) else AboutSignal(hidden = true)
    }

    override suspend fun onPeerAbout(device: String, about: AboutSignal) {
        // Wie die Info im Hello: nur für bekannte Kontakte übernehmen, und „verborgen“ lässt die gespeicherte stehen.
        if (about.hidden) return
        val key = accountOf(device)
        val c = contacts.get(key)?.takeIf { !it.blocked } ?: return
        val text = about.about.take(ChatRepository.MAX_ABOUT)
        if (text != c.about) db.changeContact(key) { it.copy(about = text) }
    }

    override suspend fun onPeerPresence(key: String, active: Boolean, lastActive: Long) {
        // „Zuletzt online“ kommt nur noch vom Gegenüber selbst; 0 = es teilt ihn nicht. Erst ab einer Minute Unterschied
        // geschrieben – jede Online-Meldung ließe sonst Chatliste und Kontakt-Flows neu laufen.
        contacts.touch(accountOf(key), lastActive, minStep = LAST_SEEN_STEP_MS)
    }

    /**
     * „Zuletzt online“ aus dem Postfach (data.SeenNotes) – kam an, während wir nicht verbunden waren. Nur nach vorn
     * (ContactDao.raiseLastSeen): Ein älterer Hinweis nach einer direkten Verbindung ändert nichts. 0 = er teilt es nicht mehr.
     */
    private suspend fun onLastSeenNote(senderKey: String, note: Payload.LastSeen) {
        if (note.at <= 0) contacts.touch(senderKey, 0)
        else contacts.raiseLastSeen(senderKey, note.at.coerceAtMost(System.currentTimeMillis()), LAST_SEEN_STEP_MS)
    }

    /** Abwesenheit eines Kontakts (data.Away) – aus dem Hinweis oder dem Profil, es gilt die neueste. */
    private suspend fun onAway(senderKey: String, info: eu.threedns.meshup.mesh.protocol.AwayInfo) {
        db.changeContact(senderKey) { if (it.blocked) it else it.withAway(info) }
    }

    override fun relayEnabled() = settings.settings.value.relayEnabled
    override suspend fun hiddenRecipients(): Set<String> = groups.anonymousMemberKeys().toHashSet()
    override fun relayLimitBytes() = settings.settings.value.relayLimitMb * 1024L * 1024L

    // ---------------------------------------------------------------- Verbindungen

    override suspend fun onPeerConnected(device: String, hello: Hello): Boolean {
        // Verbunden ist ein Gerät; Name, Info und Bilder gehören seinem Konto (D0 = A: derselbe Schlüssel).
        val key = accountOf(device)
        // Fähigkeiten merken, auch wenn es (noch) kein Kontakt ist – übernommen mit seinem ersten Umschlag.
        // Wer sich mit immer neuen Schlüsseln verbindet, soll die Merkliste nicht füllen: Voll fängt sie neu an (Kontakte haben ihre
        // Fähigkeiten in der Datenbank, alle anderen nennen sie beim nächsten Verbinden wieder).
        if (helloFeatures.size >= MAX_HELLO_FEATURES && !helloFeatures.containsKey(key)) helloFeatures.clear()
        helloFeatures.merge(key, hello.features) { a, b -> a or b }
        // Ein Zweitgerät, dessen Liste wir (noch) nicht kennen, nennt sein Konto im Hello: Ist das blockiert, auch abweisen –
        // Listen blockierter Konten nehmen wir nicht an, ein neues Gerät von ihm wäre sonst ein Fremder.
        if (hello.account?.let { contacts.get(it.toHex())?.blocked } == true) return false
        val c = contacts.get(key) ?: return true
        if (c.blocked) return false
        // Bilder, die die Gegenseite entfernt hat, auch hier entfernen.
        val noAvatar = hello.avatarHash == null && c.avatarPath != null
        val noBanner = hello.bannerHash == null && c.bannerPath != null
        if (noAvatar) media.deleteAvatar(key)
        if (noBanner) media.deleteBanner(key)
        // Schreibt nur bei einer Änderung: Jede Verbindung schrieb sonst zweimal die Zeile (und Chatliste, Kontakte liefen neu).
        db.changeContact(key) {
            it.copy(
                name = hello.name.take(ChatRepository.MAX_NAME).ifBlank { it.name },
                about = if (hello.aboutHidden) it.about else hello.about.take(ChatRepository.MAX_ABOUT),
                avatarPath = if (noAvatar) null else it.avatarPath,
                avatarHash = if (noAvatar) null else it.avatarHash,
                bannerPath = if (noBanner) null else it.bannerPath,
                bannerHash = if (noBanner) null else it.bannerHash,
            )
        }
        // Mehrgeräte: Was das Konto versteht – ein Zweitgerät schickt nur Konten mit „mdd“ direkt, sonst über das Hauptgerät.
        learnFeatures(key, hello.features, primaryHello = device == key)
        return true
    }

    override suspend fun onPeerDisconnected(key: String) = Unit

    override suspend fun needsProfileMedia(device: String, avatarHash: String?, bannerHash: String?): Boolean {
        val c = contacts.get(accountOf(device)) ?: return false
        return (avatarHash != null && c.avatarHash != avatarHash) || (bannerHash != null && c.bannerHash != bannerHash)
    }

    override suspend fun onPeerProfile(device: String, profile: LinkProfile) {
        val key = accountOf(device)
        // Eigenes Gerät: nur seine Push-Adresse (damit die eigenen Geräte einander wecken).
        if (devices.isOwnDevice(device)) {
            if (device != local.deviceId) ownSync.storeDevicePush(device, myKey, profile.pushEndpoint)
            return
        }
        val c = contacts.get(key) ?: return
        // Das Profil über die Verbindung ist immer vollständig und schon nach Datenschutz gefiltert:
        // fehlt das Bild, darf man es (nicht mehr) sehen.
        applyProfile(c, profile.name, profile.about, profile.avatar, profile.banner, complete = true)
        // Push je Gerät: Über die Verbindung spricht das Gerät selbst. Die Adresse des Hauptgeräts (D0 = A) steht am
        // Kontakt wie bisher, die eines Zweitgeräts gilt nur für dieses Gerät.
        if (device == key) storePushEndpoint(key, profile.pushEndpoint) else ownSync.storeDevicePush(device, key, profile.pushEndpoint)
    }

    /** Hello-Fähigkeiten verbundener Konten (seit dem Start), auch solange sie noch keine Kontakte sind. */
    private val helloFeatures = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Fähigkeiten eines Kontos dazulernen (siehe [ContactEntity.features]); nur für bekannte Kontakte. */
    private suspend fun learnFeatures(account: String, learned: Int, primaryHello: Boolean = false) {
        if (learned == 0 && !primaryHello) return
        val c = contacts.get(account) ?: return
        val merged = eu.threedns.meshup.devices.DeviceRouting.mergeFeatures(c.features, learned, primaryHello)
        if (merged != c.features) contacts.setFeatures(account, merged)
    }

    /** [complete] = vollständiges Profil: fehlende Bilder bedeuten „entfernt" bzw. „nicht sichtbar". */
    private suspend fun applyProfile(
        c: ContactEntity,
        name: String,
        about: String,
        avatar: ByteArray?,
        banner: ByteArray?,
        version: Long? = null,
        complete: Boolean = version != null,
    ) {
        // Bilder zuerst (Dateien), dann nur die Felder des Profils in der frisch gelesenen Zeile: Mit dem Stand von vorher
        // überschriebe das Profil, was der Nutzer inzwischen geändert hat (blockiert, umbenannt, gespeichert).
        var pictures: (ContactEntity) -> ContactEntity = { it }
        if (avatar != null && avatar.size <= MediaFiles.MAX_AVATAR_BYTES * 2) {
            val (path, hash) = media.saveAvatar(c.key, avatar)
            pictures = { it.copy(avatarPath = path, avatarHash = hash) }
        } else if (avatar == null && complete) {
            media.deleteAvatar(c.key)
            pictures = { it.copy(avatarPath = null, avatarHash = null) }
        }
        val withAvatar = pictures
        if (banner != null && banner.size <= MediaFiles.MAX_BANNER_BYTES * 2) {
            val (path, hash) = media.saveBanner(c.key, banner)
            pictures = { withAvatar(it).copy(bannerPath = path, bannerHash = hash) }
        } else if (banner == null && complete) {
            media.deleteBanner(c.key)
            pictures = { withAvatar(it).copy(bannerPath = null, bannerHash = null) }
        }
        db.changeContact(c.key) {
            pictures(it).copy(
                name = name.take(ChatRepository.MAX_NAME).ifBlank { it.name },
                about = about.take(ChatRepository.MAX_ABOUT),
                profileVersion = version ?: it.profileVersion,
            )
        }
    }

    // ---------------------------------------------------------------- Zustellstand

    // Quittungen gelten je Umschlag. Mit mehreren Geräten beim Empfänger hat jedes seinen eigenen (receipt_envelopes):
    // ✓ = an irgendein Gerät übergeben, ✓✓ = ein Gerät hat geöffnet, blau = auf einem Gerät gelesen.

    override suspend fun onEnvelopeSent(envelopeId: String, via: TransportKind, direct: Boolean, hops: Int) =
        markSent(envelopeId, DeliveryPath.of(via), direct, hops)

    /**
     * Postfach (mesh.Mailbox): Umschlag [envelopeId] liegt im Postfach des Mesh-Nodes, an dem der Empfänger hängt – ✓ wie „an ein
     * Gerät übergeben“, Zustellweg „im Postfach des Mesh-Nodes abgelegt“ (bis der Empfänger meldet, wie er wirklich ankam).
     */
    suspend fun onEnvelopeDeposited(envelopeId: String, hops: Int) = markSent(envelopeId, DeliveryPath.MAILBOX, direct = true, hops = hops)

    private suspend fun markSent(envelopeId: String, path: Int, direct: Boolean, hops: Int) {
        val now = System.currentTimeMillis()
        // In einem Zug: fünf einzelne Updates je Umschlag ließen sonst den offenen Chat fünfmal neu abfragen.
        db.withWriteTransaction {
            receipts.markSent(envelopeId, now)
            receipts.markSentByDevice(envelopeId, now)
            // Zustellweg für die Nachrichteninfo: direkt an ein Gerät des Empfängers, anderen zum Weiterreichen mitgegeben oder
            // im Postfach abgelegt.
            receipts.markSentPath(envelopeId, path, direct, hops)
            receipts.markSentPathByDevice(envelopeId, path, direct)
            receipts.setDeviceStartHops(envelopeId, hops)
            (receipts.forEnvelope(envelopeId) ?: receipts.forDeviceEnvelope(envelopeId))?.let { repo.refreshStatus(it.messageId) }
        }
    }

    override suspend fun onEnvelopeDelivered(envelopeId: String) {
        val now = System.currentTimeMillis()
        // In einem Zug wie markSent – sonst fragte der offene Chat je Quittung dreimal neu ab.
        val receipt = db.withWriteTransaction {
            receipts.markDelivered(envelopeId, now)
            receipts.markDeliveredByDevice(envelopeId, now)
            (receipts.forEnvelope(envelopeId) ?: receipts.forDeviceEnvelope(envelopeId))?.also { repo.refreshStatus(it.messageId) }
        }
        // Mehrgeräte Phase 4: Die Quittung bekommt nur dieses Gerät – die anderen eigenen erfahren es gesammelt (✓✓ überall).
        if (receipt != null) ownState?.delivered(receipt.messageId, receipt.recipientKey)
        // Trug der Umschlag die eigene Geräteliste, hat der Kontakt sie jetzt.
        devices.onEnvelopeDelivered(envelopeId)
        // Mehrgeräte: über das Hauptgerät an ältere Gegenüber (abgeholt bzw. zugestellt).
        ownSync.onEnvelopeDelivered(envelopeId)
    }

    override suspend fun onEnvelopesExpired(envelopes: List<ExpiredEnvelope>) {
        envelopes.mapNotNull { it.messageId }.distinct().forEach { repo.markFailed(it) }
        ownSync.onEnvelopesExpired(envelopes.map { it.id })
    }

    // ---------------------------------------------------------------- Inhalte

    override suspend fun onEnvelopeOpened(senderDevice: String, payload: ByteArray, recipient: String, arrival: EnvelopeArrival) {
        // Mehrgeräte Phase 5b: Während der Einrichtung (Verknüpfen mit einem Konto) nimmt dieses Gerät nichts an. Das
        // Hauptgerät schickt schon während der Kopplung, was nach dem Schnappschuss geschieht – hier quittiert, wäre es
        // verworfen. Unquittiert bleibt es unterwegs und kommt nach dem Neustart als Zweitgerät noch einmal.
        if (!settings.settings.value.onboarded) throw eu.threedns.meshup.mesh.EnvelopeHeldBack()
        val decoded = runCatching { Codec.decodePayload(payload) }.getOrElse {
            Log.w(TAG, "Unbekannter Inhalt von ${senderDevice.take(8)}: ${it.message}")
            return
        }
        // Mehrgeräte Phase 7: an den Zustellschlüssel eines eigenen Pseudonyms – nur der Abgleich zwischen den Geräten mit P.
        repo.identities.pseudonymOfDelivery(recipient)?.let { p ->
            onPseudonymSync(p, senderDevice, decoded)
            return
        }
        // Ein widerrufenes Gerät spricht nicht mehr für sein Konto.
        if (devices.isRevokedDevice(senderDevice)) return
        // An dieses Gerät adressiert heißt: an das Konto.
        val recipientKey = local.accountFor(recipient)
        // An ein Pseudonym adressiert: nur, was zu dessen Gruppe gehört. Direktnachrichten
        // und Profile würden die anonyme Identität mit einer echten verknüpfen.
        val pseudonym = recipientKey != myKey
        // Mehrgeräte-Hüllen gehen nur an die Hauptidentität, verschachtelt nie.
        if ((decoded is Payload.MultiDevice || decoded is Payload.FromDevice) && pseudonym) return
        // Umschläge kommen von Geräten, alles Weitere sieht das Konto dahinter (auf Hauptgeräten D0 = A). Ein Zweitgerät
        // schickt in der Absender-Hülle seine Geräteliste mit: erst sie übernehmen, dann zuordnen – sonst entstünde für den
        // Geräteschlüssel ein eigener Kontakt, und die Liste könnte das Gerät danach nicht mehr übernehmen.
        val senderKey = DeviceEnvelopes.senderOf(devices, senderDevice, decoded) ?: run {
            Log.w(TAG, "Inhalt von Gerät ${senderDevice.take(8)} ohne zuzuordnendes Konto – verworfen")
            return
        }
        // Mehrgeräte-Hülle: Der Absender hat für jedes unserer Geräte einen eigenen Umschlag versiegelt – das ist
        // unserer, der Inhalt steckt darin.
        val unwrapped = DeviceEnvelopes.unwrap(decoded) ?: run {
            Log.w(TAG, "Unlesbarer Inhalt in Mehrgeräte-Hülle von ${senderDevice.take(8)}")
            return
        }
        // Sammel-Ablage: Der Inhalt liegt im Blob, der mit dem Umschlag aus dem Postfach kam – er gilt wie direkt von diesem
        // Absender; Zustellweg und Grabstein für den gewöhnlichen Umschlag, den er ersetzt.
        val shared = (unwrapped as? Payload.Shared)?.let { openShared(it, arrival, senderDevice, pseudonym) ?: return }
        val content = shared?.content ?: unwrapped
        @Suppress("NAME_SHADOWING") val arrival = shared?.arrival ?: arrival
        // Eigenes Konto (andere eigene Geräte der aktuellen Liste): Geräteliste, Abmeldung eines Zweitgeräts, Abgleich
        // eigener Nachrichten und Brücke vom Hauptgerät. Nie für Pseudonyme.
        if (repo.identities.isMine(senderKey)) {
            if (pseudonym) return
            devices.onOwnDevicePayload(senderDevice, content)
            when (content) {
                is Payload.Own -> ownSync.onOwn(senderDevice, content)
                is Payload.Bridged -> onBridged(senderDevice, content)
                else -> Unit
            }
            return
        }
        // Abgleich und Brücke gelten nur von eigenen Geräten.
        if (eu.threedns.meshup.devices.DeviceRouting.ownOnly(content)) return
        val sender = contacts.get(senderKey)
        if (sender?.blocked == true) {
            // Einzelnachricht: nicht quittieren – bei ihm bleibt es wie bei WhatsApp bei einem Haken. Alles andere (auch
            // Gruppen, wo er sonst als Einziger keinen Empfang sähe) verwerfen wir still wie bisher, mit Quittung.
            if (content is Payload.Message && content.groupId == null) throw eu.threedns.meshup.mesh.EnvelopeRefused()
            return
        }
        // Brücke: Kam es ohne Mehrgeräte-Hülle oder für eine ältere eigene Liste, hat es nur dieses Hauptgerät – an die
        // übrigen eigenen Geräte weiterreichen. Vor der eigenen Verarbeitung: Ein „gelesen“, das sie auslöst (Chat offen),
        // kommt dort so nach der Nachricht an.
        if (!pseudonym && local.isPrimary && eu.threedns.meshup.devices.DeviceRouting.needsBridge(decoded, devices.ownVersion())) {
            bridge(senderKey, senderDevice, content, arrival.expiresAt)
        }
        val features = if (pseudonym) 0 else eu.threedns.meshup.devices.DeviceRouting.featuresOf(decoded) or (helloFeatures[senderKey] ?: 0)
        dispatch(senderKey, senderDevice, content, recipientKey, arrival = arrival, features = features)
        if (!pseudonym) {
            // Was der Umschlag über den Absender verrät: Fähigkeiten (versteht er „mdd“?) und die Push-Adresse seines Geräts.
            // Erst jetzt – beim ersten Kontakt gibt es ihn danach schon.
            learnFeatures(senderKey, features)
            // Ankündigung, deren Verfasser den Stand der Reaktionen verteilt (data.Tallies): merken – auch ohne direkte Verbindung.
            if (content is Payload.Message && content.tally && content.groupId != null) learnFeatures(senderKey, Hello.FEATURE_ANNOUNCE_TALLY)
            if (decoded is Payload.FromDevice && decoded.push != null) ownSync.storeDevicePush(senderDevice, senderKey, decoded.push)
        } else {
            // Mehrgeräte Phase 7: an die anderen eigenen Geräte mit diesem Pseudonym (gesammelt, zeitlich entkoppelt).
            pseudonymFanout?.forward(recipientKey, senderKey, content)
        }
        // Erst nach der Verarbeitung: Kommt der gewöhnliche Umschlag noch direkt, geht nur die Quittung zurück.
        shared?.replaced?.let { (id, ack) -> db.tombstones().insert(eu.threedns.meshup.data.db.TombstoneEntity(id, ack, System.currentTimeMillis(), arrival.expiresAt)) }
    }

    /** Geöffnete Sammel-Ablage: [content] aus dem Blob, [arrival] für den Zustellweg, [replaced] = ersetzter Umschlag (ID, Quittung). */
    private class OpenedShared(val content: Payload, val arrival: EnvelopeArrival, val replaced: Pair<String, ByteArray>?)

    /**
     * Sammel-Ablage ([Payload.Shared], docs/plan-sender-keys.md Etappe 1): Blob prüfen (ID, Größe, Schlüssel) und öffnen. Ersetzt sie
     * einen gewöhnlichen Umschlag, der schon da war (Grabstein), ist nichts mehr zu tun (null – der kleine wird trotzdem quittiert).
     * Sonst meldet der Zustellweg den gewöhnlichen samt Quittungsgeheimnis: Der Absender verwirft ihn damit wie nach jeder Quittung.
     * Nie für Pseudonyme, nie ohne Blob, nie verschachtelt.
     */
    private suspend fun openShared(s: Payload.Shared, arrival: EnvelopeArrival, senderDevice: String, pseudonym: Boolean): OpenedShared? {
        if (pseudonym) return null
        val blob = arrival.blob ?: run {
            Log.w(TAG, "Sammel-Ablage von ${senderDevice.take(8)} ohne Blob – verworfen")
            return null
        }
        val inner = eu.threedns.meshup.mesh.SharedContent.open(s, blob)?.let { eu.threedns.meshup.mesh.SharedContent.innerOf(it) } ?: run {
            Log.w(TAG, "Blob der Sammel-Ablage von ${senderDevice.take(8)} passt nicht – verworfen")
            return null
        }
        val replaces = s.replaces?.takeIf { it.size == 16 }?.toHex()
        val ack = s.ack?.takeIf { it.size == 32 }
        if (replaces == null || ack == null) return OpenedShared(inner, arrival, null)
        // Nur mit derselben Quittung ist es wirklich dieser Umschlag – eine andere hat jemand zu dessen ID erfunden.
        if (db.tombstones().get(replaces)?.let { eu.threedns.meshup.mesh.SharedContent.sameEnvelope(it.ackSecret, ack) } == true) return null
        return OpenedShared(inner, arrival.copy(envelopeId = replaces, ack = ack), replaces to ack)
    }

    /**
     * Mehrgeräte Phase 7: Abgleich von Pseudonym [pseudonym] – ein anderes eigenes Gerät mit P reicht weiter, was es als P
     * geschickt oder bekommen hat. Gilt nur, wenn der Umschlag von P selbst kam ([senderDevice]): Den privaten Schlüssel haben
     * nur die eigenen Geräte, denen er über eine direkte Verbindung übergeben wurde. Von Mitgliedern Kommendes läuft wie direkt
     * empfangen (auch die Benachrichtigung), eigenes wie der Abgleich des Kontos ([OwnSync.onPseudonymOwn]).
     */
    private suspend fun onPseudonymSync(pseudonym: String, senderDevice: String, decoded: Payload) {
        if (senderDevice != pseudonym) {
            Log.w(TAG, "Pseudonym-Abgleich nicht vom Pseudonym selbst – verworfen")
            return
        }
        val sync = decoded as? Payload.PseudonymSync ?: return
        sync.devices?.let { pseudonymDevices?.learnDevices(pseudonym, it) }
        val group = conversations.getBySelfKey(pseudonym)?.id ?: return
        var n = 0
        for (item in sync.items.take(MAX_PSEUDONYM_ITEMS)) {
            if (item.chat != group) continue
            val inner = DeviceEnvelopes.innerOf(item.inner) ?: continue
            val from = item.from?.let { OwnSync.normalizeKey(it) ?: continue }
            if (from == null) {
                ownSync.onPseudonymOwn(pseudonym, group, inner)
            } else {
                if (from == pseudonym || repo.identities.isMine(from) || devices.isOwnDevice(from)) continue
                if (!eu.threedns.meshup.devices.PseudonymRules.forwardable(inner)) continue
                if (contacts.get(from)?.blocked == true) continue
                dispatch(from, from, inner, pseudonym)
            }
            n++
        }
        if (n > 0) Log.i(TAG, "Pseudonym ${pseudonym.take(8)}: $n Einträge von einem anderen eigenen Gerät")
    }

    /**
     * Inhalt von Konto [senderKey] (Gerät [senderDevice]), an [recipientKey] (Hauptidentität oder Pseudonym) – direkt
     * empfangen oder vom Hauptgerät weitergereicht ([bridged]). [arrival] = wie der Umschlag hier ankam (nur direkt
     * empfangen; für den Zustellweg, den der Absender in seiner Nachrichteninfo sieht).
     */
    private suspend fun dispatch(
        senderKey: String,
        senderDevice: String,
        content: Payload,
        recipientKey: String,
        bridged: Boolean = false,
        arrival: EnvelopeArrival? = null,
        features: Int = 0,
        quiet: Boolean = false,
    ) {
        val pseudonym = recipientKey != myKey
        when (content) {
            is Payload.Message -> if (!pseudonym || content.groupId != null) {
                onMessage(senderKey, content, recipientKey, quiet)
                // Weitergereicht angekommen: dem Absender sagen, wie (Nachrichteninfo) – nicht unter Pseudonym, nicht an Fremde.
                if (!pseudonym && arrival != null && (content.groupId != null || contacts.get(senderKey)?.saved == true)) {
                    routes.report(senderKey, arrival)
                }
            }
            is Payload.ReadReceipt -> onReadReceipt(senderKey, content)
            is Payload.Profile -> if (!pseudonym) {
                onProfile(senderKey, content, fromPrimary = senderDevice == senderKey)
                // Seine Nodes gelten für das Gerät, das spricht (auf dem Hauptgerät D0 = Konto); ältere Versionen sagen nichts.
                content.nodes?.let { repo.peerNodes.learn(senderDevice, it, NodeHints.SOURCE_SELF, content.version) }
                // Ebenso seine Postfächer samt Ablage-Token für uns (mesh.Mailbox).
                content.mailboxes?.let { repo.peerNodes.learnMailboxes(senderDevice, it, content.version) }
            }
            is Payload.Nodes -> if (!pseudonym) {
                repo.peerNodes.learn(senderDevice, content.nodes, NodeHints.SOURCE_SELF, content.version)
                content.mailboxes?.let { repo.peerNodes.learnMailboxes(senderDevice, it, content.version) }
            }
            // Abwesenheit (data.Away): das Banner im Einzelchat – nur von bekannten Kontakten.
            is Payload.Away -> if (!pseudonym) onAway(senderKey, content.info)
            is Payload.LastSeen -> if (!pseudonym) onLastSeenNote(senderKey, content)
            is Payload.GroupUpdate -> onGroupUpdate(senderKey, content, recipientKey)
            // Moderatoren (Format 4, docs/gruppen-moderatoren.md): signierte Aktion statt eines Gruppenstands.
            is Payload.GroupModeration -> onGroupModeration(senderKey, content, recipientKey)
            is Payload.GroupLeave -> onGroupLeave(senderKey, content, recipientKey)
            // MeshUp-Communitys: nur mit der Hauptidentität (anonym gibt es keine Community).
            is Payload.CommunityUpdate -> if (!pseudonym) communities?.onUpdate(senderKey, content)
            // Einladung abgelehnt (vom Eingeladenen) bzw. zurückgezogen (vom Einladenden) – nur zwischen Hauptidentitäten.
            is Payload.CommunityInviteAnswer -> if (!pseudonym) invites?.onAnswer(senderKey, content, own = false)
            is Payload.Delete -> onDelete(senderKey, content)
            is Payload.Edit -> onEdit(senderKey, content)
            is Payload.AddLinkPreview -> onAddLinkPreview(senderKey, content)
            // Beitrittsanfragen erscheinen auf allen eigenen Geräten (Phase 7), entschieden werden sie genau einmal
            // (devices.GroupSync.joinAction); den neuen Gruppenstand bekommen die anderen eigenen Geräte im Abgleich.
            is Payload.JoinRequest -> onJoinRequest(senderKey, content, recipientKey, bridged, features, arrival)
            is Payload.JoinRejected -> onJoinRejected(senderKey, content, recipientKey)
            is Payload.LocationUpdate -> onLocationUpdate(senderKey, content, recipientKey)
            is Payload.ChatTimer -> onChatTimer(senderKey, content, recipientKey)
            is Payload.Reaction -> onReaction(senderKey, content, recipientKey, quiet)
            is Payload.Vote -> onVote(senderKey, content, recipientKey)
            is Payload.Tally -> if (!pseudonym) onTally(senderKey, content, recipientKey)
            // Antwort auf eine eigene Bitte um den Live-Standort – nur zwischen Hauptidentitäten (Einzelchat).
            is Payload.LocationRequestAnswer -> if (!pseudonym) onLocationRequestAnswer(senderKey, content)
            // Endstand einer Umfrage: senderKey ist schon das Konto (bzw. Pseudonym) – verglichen wird mit dem Ersteller.
            is Payload.PollClose -> onPollClose(senderKey, content, recipientKey)
            // Neuer Status; erwähnt er mich, eine Benachrichtigung wie bei WhatsApp („… hat dich in einem Status erwähnt“).
            is Payload.Story -> if (!pseudonym) {
                stories.receive(senderKey, content)?.takeIf { Stories.mentionsMe(it, myKey) }?.let { notifier.notifyStoryMention(it) }
            }
            is Payload.StoryView -> if (!pseudonym) stories.receiveView(senderKey, content)
            is Payload.StoryDelete -> if (!pseudonym) stories.receiveDelete(senderKey, content)
            // Feed (docs/feeds.md): nur zwischen Hauptidentitäten.
            is Payload.FeedPost -> if (!pseudonym) feeds?.receive(senderKey, content)
            is Payload.FeedFollow -> if (!pseudonym) feeds?.receiveFollow(senderKey, content)
            is Payload.FeedFollowed -> if (!pseudonym) feeds?.receiveFollowed(senderKey, content)
            is Payload.FeedLike -> if (!pseudonym) feeds?.receiveLike(senderKey, content)
            is Payload.FeedVote -> if (!pseudonym) feeds?.receiveVote(senderKey, content)
            is Payload.FeedPollEnd -> if (!pseudonym) feeds?.receivePollEnd(senderKey, content)
            is Payload.FeedDelete -> if (!pseudonym) feeds?.receiveDelete(senderKey, content)
            is Payload.FeedStats -> if (!pseudonym) feeds?.receiveStats(senderKey, content)
            is Payload.FeedEdit -> if (!pseudonym) feeds?.receiveEdit(senderKey, content)
            // Nur im Abgleich zwischen eigenen Geräten.
            is Payload.FeedOwn -> Unit
            is Payload.Pin -> onPin(senderKey, content, recipientKey)
            is Payload.Opened -> onOpened(senderKey, content)
            is Payload.Sos -> if (!pseudonym) sos()?.onContactSos(senderKey, content)
            is Payload.SosReply -> if (!pseudonym) sos()?.onReply(senderKey, content)
            // Geräteliste des Absender-Kontos: prüfen und übernehmen (nur zwischen Hauptidentitäten).
            is Payload.DeviceList -> if (!pseudonym) devices.receive(senderDevice, content.signed())
            // Hüllen sind ausgepackt; abmelden, abgleichen und weiterreichen gibt es nur zwischen eigenen Geräten (oben).
            is Payload.MultiDevice, is Payload.FromDevice, is Payload.DeviceLeave,
            is Payload.Own, is Payload.Bridged, is Payload.DeleteForMe, is Payload.OwnReceipt,
            is Payload.OwnContact, is Payload.OwnChat, is Payload.OwnSettings, is Payload.OwnCall, is Payload.OwnCallDelete, is Payload.OwnNetStory, is Payload.OwnReceipts,
            is Payload.OwnStickers, is Payload.OwnGroup, is Payload.OwnBroadcast, is Payload.OwnChatList, is Payload.PseudonymSync -> Unit
            // Sammel-Ablage: schon in onEnvelopeOpened geöffnet – verschachtelt bzw. ohne Blob (Brücke, Abgleich) gilt sie nicht.
            is Payload.Shared -> Unit
            is Payload.Route -> if (!pseudonym) onRoute(senderKey, content)
            // Netze über eine Bridge: nur von einer selbst gekoppelten Bridge (networks.Networks), nie unter einem Pseudonym.
            is Payload.NetHello, is Payload.NetState, is Payload.NetLoginStep, is Payload.NetChat, is Payload.NetChatGone,
            is Payload.NetGhost, is Payload.NetEvent, is Payload.NetReceipt, is Payload.NetAck, is Payload.NetBackfill,
            is Payload.NetResult, is Payload.NetSync -> if (!pseudonym) networks?.onPayload(senderKey, content)
            // Gebündelt (Schnappschuss, Hello.FEATURE_NET_BATCH): der Reihe nach wie einzeln – nur, was eine Bridge schickt.
            is Payload.NetBatch -> if (!pseudonym) {
                for (bytes in Payload.NetBatch.unpack(content.items)) {
                    when (val inner = runCatching { Codec.decodePayload(bytes) }.getOrNull()) {
                        is Payload.NetHello, is Payload.NetState, is Payload.NetLoginStep, is Payload.NetChat, is Payload.NetChatGone,
                        is Payload.NetGhost, is Payload.NetEvent, is Payload.NetReceipt, is Payload.NetAck, is Payload.NetBackfill,
                        is Payload.NetResult, is Payload.NetSync -> networks?.onPayload(senderKey, inner)
                        else -> Unit
                    }
                }
            }
            // Gerät → Bridge: an ein Gerät gerichtet sinnlos.
            is Payload.NetLoginStart, is Payload.NetLoginSubmit, is Payload.NetLoginCancel, is Payload.NetLogout, is Payload.NetSend,
            is Payload.NetRead, is Payload.NetCommand, is Payload.NetPair, is Payload.NetUnpair -> Unit
        }
        if (bridged) Log.d(TAG, "Vom Hauptgerät weitergereicht: ${content::class.simpleName} von ${senderKey.take(8)}")
    }

    /** Feed von einem anderen eigenen Gerät: eigener Beitrag, gelöscht, gefolgt ([chat] = das Konto) bzw. ein eigenes Herz. */
    private suspend fun onOwnFeed(chat: String?, p: Payload) {
        val f = feeds ?: return
        when (p) {
            is Payload.FeedPost -> f.receiveOwnPost(p)
            is Payload.FeedDelete -> f.receiveOwnDelete(p)
            is Payload.FeedFollow -> OwnSync.normalizeKey(chat)?.let { f.receiveOwnFollow(it, p) }
            is Payload.FeedLike -> f.receiveOwnLike(p)
            is Payload.FeedVote -> f.receiveOwnVote(p)
            is Payload.FeedPollEnd -> f.receiveOwnPollEnd(p)
            is Payload.FeedOwn -> f.receiveOwnState(OwnSync.normalizeKey(chat), p)
            is Payload.FeedEdit -> f.receiveOwnEdit(p)
            else -> Unit
        }
    }

    /**
     * Zustellweg vom Empfänger [senderKey]: je eigenem Umschlag, der weitergereicht bei ihm ankam, der Weg der letzten
     * Strecke und – mit dem Startwert unseres Umschlags – die Zahl der Stationen. Nur für Umschläge, die an ihn gingen.
     * Aus dem Postfach Abgeholtes ([DeliveryPath.MAILBOX]) bringt sein Quittungsgeheimnis mit: an die Engine wie DONE.
     */
    private suspend fun onRoute(senderKey: String, r: Payload.Route) {
        val acks = mutableListOf<Pair<String, ByteArray>>()
        for (entry in r.entries.take(MAX_ROUTE_ENTRIES)) {
            val mailbox = entry.via == DeliveryPath.MAILBOX
            if (entry.envelope.size != 16 || !(mailbox || DeliveryPath.isTransport(entry.via))) continue
            val id = entry.envelope.toHex()
            val main = receipts.forEnvelope(id)
            val device = if (main == null) receipts.deviceEnvelope(id) else null
            val messageId = main?.messageId ?: device?.messageId ?: continue
            val recipient = main?.recipientKey ?: device?.recipientKey ?: continue
            if (recipient != senderKey) continue
            val start = main?.startHops ?: device?.startHops ?: -1
            val stations = if (mailbox) -1 else DeliveryRoute.stations(entry.hops.coerceAtMost(255), start)
            receipts.setRoute(messageId, recipient, entry.via, stations)
            entry.ack?.takeIf { mailbox && it.size == 32 }?.let { acks += id to it }
        }
        if (acks.isNotEmpty()) mailboxAcks?.invoke(acks)
    }

    /**
     * Hauptgerät, Brücke: [content] von [senderKey] an die übrigen eigenen Geräte weiterreichen – der Absender hat eine
     * ältere Version oder eine veraltete Liste dieses Kontos. Die Umschläge leben so lange wie das Original. Phase 5b: auch an
     * ein Gerät, das gerade gekoppelt wird ([DeviceLists.pairingDevice]) – dort ohne Benachrichtigung ([Payload.Bridged.quiet]).
     */
    private suspend fun bridge(senderKey: String, senderDevice: String, content: Payload, expiresAt: Long) {
        if (!eu.threedns.meshup.devices.DeviceRouting.bridgeable(content)) return
        val others = devices.otherOwnDevices()
        val pairing = devices.syncDevices().firstOrNull { it !in others }
        if (others.isEmpty() && pairing == null) return
        val now = System.currentTimeMillis()
        val ttl = eu.threedns.meshup.devices.DeviceRouting.bridgeTtl(expiresAt, now, eu.threedns.meshup.mesh.MeshEngine.ENVELOPE_TTL_MS)
        val bridged = Payload.Bridged(senderKey, senderDevice, Codec.encodePayload(content), contacts.get(senderKey)?.features ?: 0)
        val ids = runCatching { outbox.sealToOwnDevices(bridged, ttl) + listOfNotNull(pairing?.let { outbox.sealToOwnDevice(it, bridged.copy(quiet = true), ttl) }) }
            .onFailure { Log.w(TAG, "Brücke für ${content::class.simpleName} von ${senderKey.take(8)} gescheitert: ${it.message}") }
            .getOrDefault(emptyList())
        if (ids.isNotEmpty()) {
            outbox.announce(ids)
            Log.i(TAG, "Brücke: ${content::class.simpleName} von ${senderKey.take(8)} an ${ids.size} eigene Geräte")
        }
    }

    /**
     * Vom eigenen Gerät [fromDevice] weitergereicht (Brücke): verarbeiten, als käme es von [Payload.Bridged.from]. Dem
     * eigenen Hauptgerät wird geglaubt, dass es vom genannten Konto stammt; eigene Konten und Geräte nie.
     */
    private suspend fun onBridged(fromDevice: String, b: Payload.Bridged) {
        val from = OwnSync.normalizeKey(b.from) ?: return
        val device = OwnSync.normalizeKey(b.device) ?: from
        if (repo.identities.isMine(from) || devices.isOwnDevice(from) || devices.isOwnDevice(device)) return
        val content = DeviceEnvelopes.innerOf(b.inner) ?: return
        if (!eu.threedns.meshup.devices.DeviceRouting.bridgeable(content)) return
        if (contacts.get(from)?.blocked == true) return
        learnFeatures(from, b.features)
        Log.i(TAG, "Brücke von ${fromDevice.take(8)}: ${content::class.simpleName} von ${from.take(8)}${if (b.quiet) " (nachgeliefert)" else ""}")
        dispatch(from, device, content, myKey, bridged = true, quiet = b.quiet)
    }

    /**
     * Mehrgeräte Phase 5b: Abgleich-Ereignis vom eigenen Gerät [fromDevice], das der Lückenfüller direkt über die Verbindung
     * brachte (devices.GapPeer) – verarbeitet wie ein Abgleich im Umschlag. Ob das Gerät dazugehört, prüft der Aufrufer.
     */
    suspend fun applyOwn(fromDevice: String, own: Payload.Own) = ownSync.onOwn(fromDevice, own)

    /**
     * Ein Empfänger hat „Einmal ansehen“ geöffnet bzw. eine Sprachnachricht abgespielt. Wie bei
     * Lesebestätigungen: Wer selbst keine sendet, sieht auch keine. Haben alle „Einmal ansehen“
     * geöffnet, steht „Geöffnet“ an der Nachricht; „Abgespielt“ zeigt die Nachrichteninfo.
     */
    private suspend fun onOpened(senderKey: String, o: Payload.Opened) {
        if (!settings.settings.value.readReceipts) return
        val now = System.currentTimeMillis()
        for (id in o.ids.take(100)) {
            val m = messages.get(id)
            if (m == null) {
                if (MESSAGE_ID.matches(id)) ownState?.receiptAhead(id, senderKey, eu.threedns.meshup.devices.OwnPending.OPENED_BY, o.at)
                continue
            }
            if (!m.outgoing || !(ChatRepository.isViewOnce(m) || m.kind == MessageKind.VOICE)) continue
            // Nur wer die Nachricht bekommen hat, kann sie geöffnet haben.
            if (receipts.markOpened(id, senderKey, minOf(now, maxOf(o.at, m.timestamp))) == 0) continue
            repo.refreshStatus(id)
            repo.refreshOpened(id)
        }
    }

    /** Gruppenbild aus einem Gruppenstand: Hash null = entfernt; ein neues Bild nur mit passenden Bytes. */
    private fun groupImage(
        groupId: String,
        hash: ByteArray?,
        bytes: ByteArray?,
        oldPath: String?,
        oldHash: String?,
        banner: Boolean,
    ): Pair<String?, String?> {
        if (hash == null) {
            if (banner) media.deleteBanner(groupId) else media.deleteAvatar(groupId)
            return null to null
        }
        val hex = hash.toHex()
        if (hex == oldHash) return oldPath to oldHash
        val limit = if (banner) MediaFiles.MAX_BANNER_BYTES * 2 else MediaFiles.MAX_AVATAR_BYTES * 2
        if (bytes == null || bytes.size > limit || MediaFiles.avatarHash(bytes) != hex) return oldPath to oldHash
        return if (banner) media.saveBanner(groupId, bytes) else media.saveAvatar(groupId, bytes)
    }

    /** Darf [senderKey] uns neu in eine Gruppe aufnehmen? (Datenschutz → Gruppen) */
    private suspend fun mayAddToGroup(senderKey: String): Boolean =
        settings.settings.value.groupsAddPolicy == Visibility.EVERYONE || contacts.get(senderKey)?.saved == true

    /** Gruppe, in der [self] unsere Identität ist — sonst null. */
    private suspend fun groupFor(groupId: String, self: String): ConversationEntity? {
        val conv = conversations.get(groupId) ?: return null
        if (conv.type != ConversationType.GROUP || repo.selfOf(conv) != self) return null
        return conv
    }

    /**
     * [quiet] = nachgeliefert (Phase 5b, kam während der Kopplung am Hauptgerät an) bzw. zu lange zurückgehalten: ungelesen,
     * aber ohne Benachrichtigung. [notify] = false: nicht selbst benachrichtigen (beim Übernehmen zurückgehaltener Nachrichten
     * gesammelt, siehe [adoptHeld]). Liefert true, wenn die Nachricht gespeichert ist und benachrichtigen soll.
     */
    private suspend fun onMessage(senderKey: String, raw: Payload.Message, self: String, quiet: Boolean = false, notify: Boolean = true): Boolean {
        // Einladung in eine MeshUp-Community (data.CommunityInvites): eine Anfrage im Reiter „Communitys“, keine Nachricht im
        // Chat – nur im Einzelchat mit der Hauptidentität (sonst bleibt es der Text, wie ihn ältere Versionen zeigen).
        if (raw.communityInvite != null && raw.groupId == null && self == myKey) {
            val handler = invites
            if (handler != null) {
                handler.receive(senderKey, raw)
                return false
            }
        }
        // „Einmal ansehen“: Medium aus seinem eigenen Feld holen; steckt nicht genau eins drin, verwerfen.
        val m = ViewOnce.unwrap(raw) ?: return false
        val viewOnce = raw.viewOnce != null
        if (!MESSAGE_ID.matches(m.id)) return false
        if (m.groupId != null && !GroupInvite.isValidGroupId(m.groupId)) return false
        // „Für alle gelöscht“ war schneller hier als die Nachricht selbst: gar nicht erst übernehmen.
        if (changes.isDeleted(m.id, senderKey, System.currentTimeMillis())) return false
        // Gruppen: nur von Mitgliedern einer Gruppe mit gültigem Stand. Kam der Gruppenstand noch nicht (neues Mitglied
        // schreibt sofort, man ist selbst gerade erst dazugekommen), wartet die Nachricht ohne Benachrichtigung darauf.
        val group = m.groupId?.let { conversations.get(it) }
        if (m.groupId != null) {
            val sender = group?.let { g -> groups.members(g.id).firstOrNull { it.memberKey == senderKey } }
            val action = GroupArrival.decide(
                known = group != null,
                ours = group != null && group.type == ConversationType.GROUP && repo.selfOf(group) == self,
                banned = group != null && groups.bans(group.id).any { it.memberKey == senderKey },
                member = sender != null,
                version = group?.groupVersion ?: 0L,
                main = self == myKey,
                // MeshUp-Communitys: In Gruppen mit „nur Admins senden“ gelten Nachrichten nur von Admins (Reaktionen, Stimmen weiter).
                announce = group?.type == ConversationType.GROUP && group.announce,
                // Format 4: Moderatoren schreiben dort wie Admins.
                admin = sender?.admin == true || sender?.moderator == true,
            )
            when (action) {
                GroupArrival.Action.STORE -> Unit
                GroupArrival.Action.HOLD -> {
                    hold(senderKey, raw, m.groupId, self, quiet)
                    return false
                }
                GroupArrival.Action.DROP -> return false
            }
        }
        // Mehrgeräte Phase 4: Was ein anderes eigenes Gerät schon damit getan hat, bevor sie hier ankam – gelesen,
        // abgespielt bzw. geöffnet oder für mich gelöscht.
        val ahead = ownState?.arrival(m.id) ?: eu.threedns.meshup.devices.OwnPending.NONE
        if (ahead.drop) {
            ownState?.arrived(m.id, own = false)
            return false
        }
        val conv: ConversationEntity = group ?: run {
            repo.ensureContact(senderKey)
            repo.ensureDirectConversation(senderKey)
        }

        // Thread (data.Threads): Wurzel in diesem Chat, nie verschachtelt; nie an einer Antwort auf einen Status.
        val thread = Threads.incoming(m.thread, m.id, story = m.storyId != null)
            ?.let { root -> Threads.normalize(root, messages.get(root)?.takeIf { it.conversationId == conv.id }) }
        // Chat offen: keine Benachrichtigung. Steht man dort unten in der Liste, gilt sie gleich als gelesen – gespeichert wird
        // sie trotzdem erst ungelesen (ohne Zähler), damit markRead sie findet und dem Absender bestätigt (LiveRead). Eine
        // Thread-Nachricht nur im offenen Thread, eine der Haupt-Timeline nur dort.
        val arrival = liveRead.arrival(conv.id, thread)
        // Große Datei: Manifest übernehmen. In anonymen Gruppen kein automatischer Download —
        // die Blöcke liefen über Verbindungen mit der Hauptidentität.
        val fileId = m.file?.let { offer ->
            val auto = conv.selfKey == null && offer.size <= AUTO_DOWNLOAD_BYTES
            transfers().registerIncoming(offer, m.id, auto) ?: return false
        }
        val voice = m.audio != null && m.audio.size <= MediaFiles.MAX_VOICE_BYTES
        // Lange Sprachnachricht: kam als Datei (VoiceLimits) – trotzdem eine Sprachnachricht mit Wellenform. Die
        // Tondatei legt ChatRepository.materializeVoices an, sobald die Blöcke da sind.
        val voiceFile = fileId != null && VoiceLimits.isVoiceFile(m.file.mime, m.file.size, m.audioDurationMs, inlineAudio = m.audio != null)
        // Funkspruch, der hier schon live zu hören war: still und als gehört in den Verlauf.
        val heardLive = m.radio && voice && radioHeard(m.id)
        val now = System.currentTimeMillis()
        val location = m.location?.takeIf { fileId == null && !voice && m.image == null && validCoordinates(it.lat, it.lon) }
        val link = m.link?.takeIf { it.url.length <= 2048 && (it.url.startsWith("https://") || it.url.startsWith("http://")) }
        // Umfrage: nur als reine Textnachricht mit Frage und gültigen Antworten.
        val pollOptions = m.poll?.takeIf { fileId == null && !voice && m.image == null && location == null && !m.text.isNullOrBlank() }
            ?.let { Polls.cleanOptions(it.options) }
        // Bitte um den Live-Standort: nur im Einzelchat und als reine Textnachricht – sonst bleibt es der Text (wie bei Älteren).
        val locationRequest = m.locationRequest?.takeIf { m.groupId == null && fileId == null && !voice && m.image == null && location == null && pollOptions == null }
        // Geteilte Kontakte bzw. ein Termin: nur als reine Nachricht und nur, wenn die Karte taugt – sonst bleibt der
        // lesbare Text, wie ihn ältere Versionen zeigen.
        val card = if (fileId == null && !voice && m.image == null && location == null && pollOptions == null && (m.vcard != null || m.ics != null)) {
            Cards.receive(m.vcard, m.ics, CardPhotos::windowsZone)
        } else {
            null
        }
        // Geteilter Status (SharedStories): nur als reine Nachricht – sonst bleibt es der Text, wie ihn ältere Versionen zeigen.
        val sharedStory = m.sharedStory?.takeIf {
            MESSAGE_ID.matches(it) && !viewOnce && fileId == null && !voice && m.image == null && location == null && pollOptions == null &&
                locationRequest == null && card == null
        }
        // Geteiltes Sticker-Paket (StickerPacks.accept): nur als reine Nachricht – sonst bleibt der Text, wie ihn ältere Versionen
        // zeigen. Zu groß für den Umschlag, kommt das Paket als Datei (wie ein Video); die Nachricht trägt dann nur die Vorschau.
        val pack = m.stickerPack?.takeIf {
            !viewOnce && fileId == null && !voice && m.image == null && location == null && pollOptions == null && locationRequest == null &&
                card == null && sharedStory == null
        }?.let { StickerPacks.accept(it) }
        val packFileId = pack?.offer?.let { offer ->
            transfers().registerIncoming(offer, m.id, conv.selfKey == null && offer.size <= StickerPacks.AUTO_DOWNLOAD_BYTES) ?: return false
        }
        val mediaPath = when {
            voice -> media.saveVoice(m.id, m.audio)
            m.image != null -> media.saveMessageImage(m.id, m.image)
            m.file?.thumbnail != null && m.file.thumbnail.size <= 200 * 1024 && !voiceFile -> media.saveThumbnail(m.id, m.file.thumbnail)
            card != null -> media.saveCard(m.id, card.data, contact = card.kind == MessageKind.CONTACT)
            pack != null -> media.saveStickerPack(m.id, pack.data)
            else -> null
        }
        // Sticker (Stickers.accept): nur mit Foto bzw. Datei-Angebot, nie „Einmal ansehen“ – sonst bleibt es ein Foto bzw. eine
        // Datei wie bei älteren Versionen. Ohne Text und Album.
        val sticker = if (!viewOnce && !voice && !voiceFile && card == null) Stickers.accept(m.sticker, m.image, m.file?.takeIf { fileId != null }) else null
        // Album: Teile, die später kommen (Videos werden erst umkodiert), reihen sich hinter die
        // schon empfangenen ein – so bleibt das Raster beisammen.
        val album = m.album?.takeIf {
            MESSAGE_ID.matches(it.id) && it.index in 0 until MAX_ALBUM && (mediaPath != null || fileId != null) && !voice && !voiceFile && card == null && sticker == null && pack == null
        }
        val timestamp = album?.let { a ->
            messages.albumMember(conv.id, a.id, senderKey)?.let { it.timestamp - it.albumIndex + a.index }
        } ?: now
        // Erwähnungen: nur in Gruppen und nur, wo der Text der Text der Nachricht ist (nicht bei Karten, Umfragen, Anfragen).
        // Geteilter Status: eigener Hinweis in der Sprache dieses Geräts statt des Rückfalltextes für ältere Versionen.
        val text = if (sharedStory != null) {
            SharedStories.fallbackText()
        } else if (pack != null) {
            // Sticker-Paket: „Sticker-Paket „Name““ in der Sprache dieses Geräts (Suche, Chatliste, Zitate).
            StickerPacks.label(pack.file.name)
        } else if (sticker != null) {
            // Der Text eines Stickers ist nur der Hinweis für ältere Versionen (Lottie aus Netzen).
            null
        } else {
            card?.summary ?: (m.text ?: locationRequest?.let { LocationRequests.fallbackText() })?.take(if (pollOptions != null) Polls.MAX_QUESTION else ChatRepository.MAX_TEXT)
        }
        val mentions = if (m.groupId != null && card == null && pollOptions == null && sharedStory == null && sticker == null && pack == null) eu.threedns.meshup.util.Mentions.clean(m.mentions, text) else emptyList()
        val entity = MessageEntity(
            id = m.id,
            conversationId = conv.id,
            senderKey = senderKey,
            outgoing = false,
            kind = when {
                voiceFile -> MessageKind.VOICE
                fileId != null -> MessageKind.FILE
                voice -> MessageKind.VOICE
                // Vor dem Foto: Auch die Karte liegt als Datei in mediaPath.
                card != null -> card.kind
                // Ebenso die Paketdatei eines Sticker-Pakets.
                pack != null -> MessageKind.STICKER_PACK
                mediaPath != null -> MessageKind.IMAGE
                location != null -> MessageKind.LOCATION
                pollOptions != null -> MessageKind.POLL
                locationRequest != null -> MessageKind.LOCATION_REQUEST
                sharedStory != null -> MessageKind.STORY
                else -> MessageKind.TEXT
            },
            // Karte: Namen bzw. Titel (für Suche und Vorschau) statt des Rückfalltextes für ältere Versionen.
            text = text,
            mediaPath = mediaPath,
            mediaWidth = if (fileId != null && !voiceFile) m.file.width else m.imageWidth,
            mediaHeight = if (fileId != null && !voiceFile) m.file.height else m.imageHeight,
            mediaDuration = when {
                voice -> m.audioDurationMs.coerceIn(0, 30 * 60_000)
                voiceFile -> m.audioDurationMs.coerceIn(0, VoiceLimits.MAX_RECEIVED_MS)
                fileId != null -> m.file.durationMs.coerceAtLeast(0)
                else -> 0
            },
            fileId = fileId ?: packFileId,
            waveform = if (voice || voiceFile) m.waveform?.take(WAVEFORM_MAX)?.toByteArray() else null,
            played = heardLive || (ahead.opened && !viewOnce),
            replyToId = m.replyTo,
            timestamp = timestamp,
            sentAt = m.sentAt,
            status = MessageStatus.DELIVERED,
            read = heardLive || ahead.read,
            forwarded = m.forwarded,
            linkUrl = link?.url,
            linkTitle = link?.title?.take(MAX_LINK_TITLE),
            linkDescription = link?.description?.take(MAX_LINK_DESCRIPTION),
            linkImagePath = link?.image?.takeIf { it.size <= MAX_LINK_IMAGE }?.let { media.saveLinkImage(m.id, it) },
            latitude = location?.lat,
            longitude = location?.lon,
            accuracy = location?.accuracy?.coerceIn(0f, 100_000f) ?: 0f,
            // Restlaufzeit statt Absenderuhr: Geräte mit falsch gehender Uhr verfälschen sonst die Dauer.
            liveUntil = location?.liveUntil?.takeIf { it > 0 }?.let { now + (it - m.sentAt).coerceIn(0, MAX_LIVE_MS) } ?: 0,
            locationUpdatedAt = if (location != null) now else 0,
            expiresAt = if (m.expiresInMs > 0) now + m.expiresInMs.coerceAtMost(MAX_TIMER_MS) else 0,
            // Antwort auf einen eigenen Status – nur im Einzelchat; geteilter Status – in jedem Chat.
            storyId = sharedStory ?: m.storyId?.takeIf { m.groupId == null && MESSAGE_ID.matches(it) },
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            viewOnce = viewOnce,
            radio = m.radio && voice,
            requestUntil = locationRequest?.let { LocationRequests.localUntil(it.until, m.sentAt, now) } ?: 0,
            // Videonotiz: rund im Chat; ältere Absender kennen das Kennzeichen nicht – dann ein gewöhnliches Video.
            videoNote = fileId != null && eu.threedns.meshup.files.VideoNote.accepts(m.file, voiceFile, viewOnce),
            gif = fileId != null && eu.threedns.meshup.files.GifMedia.acceptsVideo(m.file, voiceFile, viewOnce),
            mentions = eu.threedns.meshup.util.Mentions.encode(mentions),
            // Gemeint bin ich unter der Identität, mit der ich in dieser Gruppe auftrete – auf jedem eigenen Gerät gleich.
            mentionsMe = repo.mentionsMe(conv, mentions),
            sticker = sticker?.let(Stickers::encode),
            threadRootId = thread,
            replyFallback = Threads.fallback(m.replyFallback, m.replyTo, thread),
        )
        if (entity.text == null && mediaPath == null && fileId == null && location == null) return false
        var stored = entity
        val countUnread = arrival != LiveRead.Arrival.READ && !heardLive && !ahead.read
        if (!repo.insertIncoming(stored, countUnread = countUnread)) {
            val existing = messages.get(m.id)
            // Gleiche ID von einem anderen Absender: nicht verwerfen (sonst könnte ein Mitglied
            // Nachrichten anderer „wegfangen"), sondern unter eigener ID ablegen.
            val inserted = existing != null && existing.senderKey != senderKey &&
                repo.insertIncoming(entity.copy(id = "${m.id}~${senderKey.take(8)}").also { stored = it }, countUnread = countUnread)
            if (!inserted) {
                media.delete(mediaPath)
                media.delete(entity.linkImagePath)
                return false
            }
        }
        if (pollOptions != null) {
            // Ende in der Uhr des Erstellers; liegt es schon zurück, ist die Umfrage hier gleich zu Ende.
            db.polls().insert(PollEntity(stored.id, Polls.encodeOptions(pollOptions), m.poll.multiple, endsAt = m.poll.endsAt?.takeIf { it > 0 } ?: 0))
            applyEarlyPollClose(m.id, senderKey)
        }
        // Bearbeitet, bevor sie hier ankam: gleich in der neuen Fassung.
        if (stored.id == m.id) {
            changes.takeEdit(m.id, senderKey, now)?.let {
                saveChanges()
                onEdit(senderKey, it)
            }
        }
        if (locationRequest != null) {
            // Eine neue Anfrage löst die offenen älteren desselben Kontakts ab – je Chat ist höchstens eine offen.
            messages.replaceIncomingRequests(conv.id, exceptId = stored.id)
            // Teile ich hier schon (die Anfrage hat meinen Live-Standort unterwegs gekreuzt): damit beantwortet.
            if (messages.ownLiveIn(conv.id, now) > 0) messages.answerRequest(stored.id, eu.threedns.meshup.data.db.RequestState.SHARED)
        }
        // Live-Standort des Gegenübers: Die eigene offene Anfrage in diesem Chat ist damit erledigt („geteilt“).
        if (stored.liveUntil > 0 && conv.type == ConversationType.DIRECT) messages.markOutgoingRequestsShared(conv.id, now, m.location?.requestId)
        // Ohne brauchbare Wellenform (ältere Version, altes Format): aus der Tondatei nachrechnen.
        repo.voiceWaves.request(stored)
        // Lange Sprachnachricht schon vollständig da (z. B. vom selben Gerät schon geladen): gleich abspielbar machen.
        if (voiceFile) repo.materializeVoices(fileId)
        if (ahead.any) {
            // „Einmal ansehen“, das anderswo schon geöffnet wurde: auch hier nur noch „Geöffnet“.
            if (ahead.opened && viewOnce) ownState?.openedHereFromOther(stored, System.currentTimeMillis())
            ownState?.arrived(m.id, own = false)
        }
        if (stored.id != m.id) android.util.Log.w(TAG, "Nachrichten-ID ${m.id} doppelt vergeben, gespeichert als ${stored.id}")
        when (arrival) {
            // Mitgelesen: gleich gelesen und gebündelt bestätigt – auch an die anderen eigenen Geräte (markRead).
            LiveRead.Arrival.READ -> {
                if (!stored.read) liveRead.readSoon(conv.id, thread)
                return false
            }
            // Offen, aber man liest weiter oben: ungelesen ohne Benachrichtigung, bis man wieder unten ist (ChatViewModel).
            LiveRead.Arrival.SILENT -> return false
            LiveRead.Arrival.NOTIFY -> Unit
        }
        val notifies = eu.threedns.meshup.devices.GapItems.notifies(heardLive, readElsewhere = ahead.read, catchUp = quiet)
        if (notifies && notify) notifier.notifyConversation(conv.id)
        return notifies
    }

    // ---------------------------------------------------------------- Vor dem Gruppenstand

    /** Gruppennachrichten, die auf ihren Gruppenstand warten ([PendingGroupMessages]) – in einer Datei. */
    private val heldFile = media.stateFile(HELD_MESSAGES_FILE)
    private val held by lazy {
        PendingGroupMessages.decode(runCatching { heldFile.takeIf { it.exists() }?.readBytes() }.getOrNull(), System.currentTimeMillis())
    }

    /** Nachricht [raw] von [senderKey] für Gruppe [groupId] kam vor dem Gruppenstand, der ihn als Mitglied nennt: zurückhalten. */
    private suspend fun hold(senderKey: String, raw: Payload.Message, groupId: String, self: String, quiet: Boolean) {
        val now = System.currentTimeMillis()
        val entry = PendingGroupMessages.Entry(groupId, senderKey, self, raw.id, Codec.encodePayload(raw), now, quiet)
        if (!held.add(entry, now)) {
            Log.w(TAG, "Nachricht ${raw.id.take(8)} von ${senderKey.take(8)} vor dem Gruppenstand – zu groß zum Zurückhalten, verworfen")
            return
        }
        saveHeld()
        Log.i(TAG, "Nachricht ${raw.id.take(8)} von ${senderKey.take(8)} für Gruppe ${groupId.take(8)} kam vor dem Gruppenstand – zurückgehalten (${held.size} warten)")
    }

    /**
     * Gruppe [groupId] hat einen neuen Stand: Zurückgehaltene Nachrichten von jetzt bestätigten Mitgliedern übernehmen –
     * ohne selbst zu benachrichtigen. Liefert true, wenn eine davon benachrichtigen soll (frisch, nicht nachgeliefert, Chat
     * nicht offen); dann benachrichtigt der Aufrufer einmal für alle ([notifyAdopted] bzw. mit seinem eigenen Hinweis).
     */
    private suspend fun adoptHeld(groupId: String, self: String): Boolean {
        if (held.isEmpty()) return false
        val now = System.currentTimeMillis()
        val conv = groupFor(groupId, self)?.takeIf { it.active && it.groupVersion > 0L }
        if (conv == null) {
            if (held.prune(now)) saveHeld()
            return false
        }
        val members = groups.members(groupId).map { it.memberKey }.toSet()
        val banned = groups.bans(groupId).map { it.memberKey }.toSet()
        val ready = held.take(groupId, self, members, banned, now)
        if (ready.isEmpty()) {
            saveHeld()
            return false
        }
        var notifies = false
        // Die Datei erst danach neu schreiben: Beendet Android die App mitten in der Schleife, stehen alle noch drin (was schon im
        // Chat ist, erkennt onMessage an der ID). Was scheitert, wartet auf den nächsten Gruppenstand, statt verloren zu gehen –
        // der Absender hat seine Quittung längst.
        val open = ArrayDeque(ready)
        val failed = mutableListOf<PendingGroupMessages.Entry>()
        try {
            while (open.isNotEmpty()) {
                val e = open.first()
                val raw = runCatching { Codec.decodePayload(e.payload) }.getOrNull() as? Payload.Message
                if (raw != null && raw.id == e.messageId && raw.groupId == groupId && !(self == myKey && contacts.get(e.senderKey)?.blocked == true)) {
                    try {
                        val fresh = PendingGroupMessages.notifies(e, now)
                        if (onMessage(e.senderKey, raw, self, quiet = !fresh, notify = false)) notifies = true
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (x: Exception) {
                        Log.w(TAG, "Zurückgehaltene Nachricht ${e.messageId.take(8)} nicht übernommen – bleibt zurückgehalten", x)
                        failed += e
                    }
                }
                open.removeFirst()
            }
        } finally {
            (failed + open).forEach { held.add(it, now) }
            withContext(kotlinx.coroutines.NonCancellable) { saveHeld() }
        }
        Log.i(TAG, "Gruppe ${groupId.take(8)}: ${ready.size - failed.size} zurückgehaltene Nachrichten übernommen${if (notifies) "" else " (still)"}")
        return notifies
    }

    /** Nach [adoptHeld] ohne eigenen Hinweis: einmal für alle übernommenen benachrichtigen. */
    private suspend fun notifyAdopted(groupId: String, self: String) {
        if (adoptHeld(groupId, self)) notifier.notifyConversation(groupId)
    }

    private val heldWrite = kotlinx.coroutines.sync.Mutex()

    private suspend fun saveHeld() = withContext(Dispatchers.IO) {
        heldWrite.withLock { writeHeld() }
    }

    private fun writeHeld() {
        val data = held.encode()
        runCatching {
            if (data.isEmpty()) {
                heldFile.delete()
            } else {
                val tmp = java.io.File(heldFile.path + ".tmp")
                tmp.writeBytes(data)
                tmp.renameTo(heldFile)
            }
        }.onFailure { Log.w(TAG, "Zurückgehaltene Gruppennachrichten nicht gespeichert", it) }
    }

    private suspend fun onReadReceipt(senderKey: String, r: Payload.ReadReceipt) {
        // Wie bei WhatsApp: wer selbst keine Lesebestätigungen sendet, sieht auch keine.
        if (!settings.settings.value.readReceipts) return
        val now = System.currentTimeMillis()
        val newest = mutableMapOf<String, MessageEntity>()
        // In einem Zug: je ID zwei Schreibvorgänge ließen sonst Chatliste und offenen Chat bis zu 1000-mal neu abfragen.
        db.withWriteTransaction {
            val ids = r.ids.take(500)
            val known = messages.getMany(ids).associateBy { it.id }
            for (id in ids) {
                val m = known[id]
                if (m == null) {
                    // Mehrgeräte: eigene Nachricht eines anderen eigenen Geräts, deren Abgleich noch unterwegs ist.
                    if (MESSAGE_ID.matches(id)) ownState?.receiptAhead(id, senderKey, eu.threedns.meshup.devices.OwnPending.READ_BY, r.at)
                    continue
                }
                if (!m.outgoing) continue
                receipts.markRead(id, senderKey, minOf(now, maxOf(r.at, m.timestamp)))
                repo.refreshStatus(id)
                if ((newest[m.conversationId]?.timestamp ?: Long.MIN_VALUE) < m.timestamp) newest[m.conversationId] = m
            }
            // Wer den Chat öffnet, liest alles darin. Ging eine frühere Bestätigung unterwegs verloren,
            // bliebe eine ältere, längst zugestellte Nachricht sonst für immer ungelesen.
            for (m in newest.values) {
                for (id in receipts.deliveredUnreadBefore(m.conversationId, senderKey, m.timestamp)) {
                    receipts.markRead(id, senderKey, minOf(now, r.at))
                    repo.refreshStatus(id)
                }
            }
        }
    }

    /** Neue Position eines Live-Standorts — nur vom ursprünglichen Absender, nie verlängert. */
    private suspend fun onLocationUpdate(senderKey: String, u: Payload.LocationUpdate, self: String) {
        val m = messages.get(u.messageId) ?: return
        if (m.outgoing || m.senderKey != senderKey || m.kind != MessageKind.LOCATION || m.deleted || m.liveUntil == 0L) return
        val conv = conversations.get(m.conversationId) ?: return
        if (repo.selfOf(conv) != self || !validCoordinates(u.lat, u.lon)) return
        val now = System.currentTimeMillis()
        // Updates überholen sich unterwegs: nur neuere übernehmen.
        if (u.at <= m.sentAt + (m.locationUpdatedAt - m.timestamp).coerceAtLeast(0) && m.locationUpdatedAt > m.timestamp) return
        val ended = u.liveUntil <= u.at
        val liveUntil = if (ended) minOf(m.liveUntil, now) else m.liveUntil
        messages.updateLocation(m.id, u.lat, u.lon, u.accuracy.coerceIn(0f, 100_000f), now, liveUntil)
    }

    /** Reaktion eines Chat-Teilnehmers; ältere Änderungen überholen neuere nicht. [quiet] = nachgeliefert, ohne Benachrichtigung. */
    private suspend fun onReaction(senderKey: String, r: Payload.Reaction, self: String, quiet: Boolean = false) {
        if (!MESSAGE_ID.matches(r.messageId) || r.emoji.length > MAX_EMOJI || r.emoji.any { it.isLetter() }) return
        val m = messages.get(r.messageId) ?: return
        if (m.deleted || m.kind == MessageKind.SYSTEM || m.kind == MessageKind.CALL) return
        val conv = conversations.get(m.conversationId) ?: return
        if (repo.selfOf(conv) != self) return
        val allowed = if (conv.type == ConversationType.GROUP) {
            r.groupId == conv.id && groups.members(conv.id).any { it.memberKey == senderKey }
        } else {
            r.groupId == null && conv.id == senderKey
        }
        if (!allowed) return
        val reactions = db.reactions()
        val existing = reactions.get(m.id, senderKey)
        if (existing != null && existing.at > r.at) return
        // Ankündigungsgruppe, eigene Nachricht: Stand entprellt an alle (data.Tallies).
        if (Tallies.distributes(conv.announce, m.outgoing, local.isPrimary, conv.selfKey != null)) repo.tallyChanged(m.id)
        if (r.emoji.isEmpty()) {
            reactions.delete(m.id, senderKey)
            // Zurückgenommen: Die Benachrichtigung darüber verschwindet.
            if (existing != null) notifier.onReactionRemoved(conv.id, m.id, senderKey)
            return
        }
        val now = System.currentTimeMillis()
        reactions.upsert(eu.threedns.meshup.data.db.ReactionEntity(m.id, senderKey, r.emoji, minOf(r.at, now)))
        if (m.outgoing && existing?.emoji != r.emoji && activeConversation.value != conv.id && !quiet) {
            // Ohne Markierungszeichen der Formatierung (*fett* …) – Benachrichtigungen zeigen sie nie.
            notifier.notifyReaction(conv.id, senderKey, r.emoji, eu.threedns.meshup.notifications.reactionPreview(m), m.id)
        }
    }

    /**
     * Stimme in einer Umfrage: nur von Teilnehmern des Chats, nur gültige Auswahl, nur neuere ersetzen ältere – und nur
     * bis zum Ende: Was danach ankommt (beendet oder nach der Uhr dieses Geräts abgelaufen), zählt nicht.
     */
    private suspend fun onVote(senderKey: String, v: Payload.Vote, self: String) {
        if (!MESSAGE_ID.matches(v.pollId) || v.choices.size > Polls.MAX_OPTIONS) return
        val m = messages.get(v.pollId) ?: return
        if (m.deleted || m.kind != MessageKind.POLL) return
        val conv = conversations.get(m.conversationId) ?: return
        if (repo.selfOf(conv) != self) return
        val allowed = if (conv.type == ConversationType.GROUP) {
            v.groupId == conv.id && groups.members(conv.id).any { it.memberKey == senderKey }
        } else {
            v.groupId == null && conv.id == senderKey
        }
        if (!allowed) return
        val now = System.currentTimeMillis()
        // Prüfen und Speichern in einem Zug: Beendet der Ersteller gerade, ist die Stimme im Endstand oder gar nicht da.
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (poll.isEnded(now) || !Polls.validChoices(v.choices, poll.optionList().size, poll.multiple)) return@withWriteTransaction
            val existing = db.polls().vote(m.id, senderKey)
            val at = minOf(v.at, now)
            if (existing != null && existing.at >= at) return@withWriteTransaction
            db.polls().upsertVote(PollVoteEntity(m.id, senderKey, Polls.encodeChoices(v.choices), at))
        }
        // Ankündigungsgruppe, eigene Umfrage: Stand entprellt an alle (data.Tallies).
        if (Tallies.distributes(conv.announce, m.outgoing, local.isPrimary, conv.selfKey != null)) repo.tallyChanged(m.id)
    }

    /**
     * Stand einer Ankündigung (data.Tallies, Payload.Tally): nur vom Verfasser der Nachricht, der dort Admin bzw. Moderator ist
     * (Moderatoren schreiben auch dort, docs/gruppen-moderatoren.md), nur in einer Gruppe
     * mit „nur Admins senden“ und nur, wenn man selbst kein Admin ist (Admins bekommen die Reaktionen selbst, mit Namen). Ersetzt die
     * Reaktionen bzw. Stimmen der anderen durch Platzhalter; die eigene bleibt (und zählt nicht doppelt). Ältere Stände nicht.
     */
    private suspend fun onTally(senderKey: String, t: Payload.Tally, self: String) {
        if (!MESSAGE_ID.matches(t.messageId) || t.reactions.size > MAX_TALLY_EMOJI || t.votes.size > Polls.MAX_OPTIONS) return
        val m = messages.get(t.messageId)?.takeIf { it.senderKey == senderKey } ?: messages.get("${t.messageId}~${senderKey.take(8)}") ?: return
        if (m.deleted || m.outgoing || m.senderKey != senderKey) return
        val conv = conversations.get(m.conversationId) ?: return
        if (conv.type != ConversationType.GROUP || !conv.announce || t.groupId != conv.id || conv.selfKey != null || repo.selfOf(conv) != self) return
        val members = groups.members(conv.id)
        if (members.none { it.memberKey == senderKey && (it.admin || it.moderator) } || members.any { it.memberKey == self && it.admin }) return
        val limit = members.size.coerceIn(1, Tallies.MAX_ROWS)
        val now = System.currentTimeMillis()
        db.withWriteTransaction<Unit> {
            val reactions = db.reactions()
            val last = maxOf(reactions.tallyAt(m.id) ?: 0L, db.polls().tallyAt(m.id) ?: 0L)
            if (!Tallies.newer(t, last, now)) return@withWriteTransaction
            val mine = reactions.get(m.id, self)
            reactions.deleteOthers(m.id, self)
            reactions.upsertAll(Tallies.reactionRows(m.id, t, mine, limit))
            if (m.kind == MessageKind.POLL) {
                val poll = db.polls().get(m.id)
                // Beendet: Der Endstand (PollClose, mit Namen) gilt.
                if (poll != null && poll.closedAt == 0L) {
                    val own = db.polls().vote(m.id, self)
                    db.polls().deleteOtherVotes(m.id, self)
                    db.polls().insertVotes(Tallies.voteRows(m.id, t, own, poll.optionList().size, poll.multiple, limit))
                }
            }
        }
    }

    /**
     * Endstand einer Umfrage – nur vom Ersteller (Konto, in anonymen Gruppen sein Pseudonym), nur aus dem Chat der
     * Umfrage und nur einmal. Er ersetzt die eigene Auszählung verbindlich: So landen alle beim selben Ergebnis, auch
     * wenn unterwegs Stimmen fehlten. Fehlt die Umfrage (noch), wird der Endstand gemerkt ([PendingPollCloses]) und
     * angewendet, sobald sie kommt ([applyEarlyPollClose]) – mit denselben Prüfungen.
     */
    private suspend fun onPollClose(senderKey: String, c: Payload.PollClose, self: String) {
        if (!MESSAGE_ID.matches(c.pollId) || c.votes.size > MAX_POLL_VOTES) return
        // Gleiche ID von einem anderen Absender liegt unter eigener ID (siehe onMessage).
        val m = messages.get(c.pollId)?.takeIf { it.senderKey == senderKey } ?: messages.get("${c.pollId}~${senderKey.take(8)}")
        if (m == null) {
            if (!pollCloses.add(PendingPollCloses.Entry(senderKey, self, c, System.currentTimeMillis()), System.currentTimeMillis())) return
            savePollCloses()
            Log.i(TAG, "Endstand der Umfrage ${c.pollId} vor der Umfrage angekommen – gemerkt")
            return
        }
        if (m.deleted || m.kind != MessageKind.POLL || !Polls.acceptsClose(m.senderKey, m.outgoing, senderKey)) return
        val conv = conversations.get(m.conversationId) ?: return
        if (repo.selfOf(conv) != self) return
        val inChat = if (conv.type == ConversationType.GROUP) c.groupId == conv.id else c.groupId == null && conv.id == senderKey
        if (!inChat) return
        val now = System.currentTimeMillis()
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (poll.closedAt > 0) return@withWriteTransaction
            val votes = Polls.finalVotes(m.id, c.votes, poll.optionList().size, poll.multiple, now)
            db.polls().deleteVotes(m.id)
            if (votes.isNotEmpty()) db.polls().insertVotes(votes)
            db.polls().close(m.id, c.closedAt.coerceIn(1, now))
        }
    }

    /** Kam der Endstand der eben eingetroffenen Umfrage [pollId] von [senderKey] schon vorher, gilt er jetzt. */
    private suspend fun applyEarlyPollClose(pollId: String, senderKey: String) {
        val early = pollCloses.take(pollId, senderKey, System.currentTimeMillis()) ?: return
        savePollCloses()
        onPollClose(early.senderKey, early.close, early.self)
    }

    private suspend fun savePollCloses() = withContext(Dispatchers.IO) {
        val text = pollCloses.encode()
        runCatching {
            if (text.isEmpty()) {
                pollClosesFile.delete()
            } else {
                val tmp = java.io.File(pollClosesFile.path + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(pollClosesFile)
            }
        }.onFailure { Log.w(TAG, "Vorgezogene Umfrage-Enden nicht gespeichert", it) }
    }

    /**
     * Antwort auf eine eigene Bitte um den Live-Standort: nur vom Gefragten (Konto, nicht Gerät – [senderKey] ist schon
     * das Konto), also aus dessen Einzelchat. Ein „Abgelehnt“ gilt auch, wenn die Anfrage hier schon abgelaufen ist.
     * Dazu leise „Ben hat abgelehnt“ – nicht, wenn der Chat gerade offen ist (dort zeigt es die Blase).
     */
    private suspend fun onLocationRequestAnswer(senderKey: String, a: Payload.LocationRequestAnswer) {
        if (!MESSAGE_ID.matches(a.requestId) || a.answer != Payload.LocationRequestAnswer.DECLINED) return
        val m = messages.get(a.requestId) ?: return
        if (!LocationRequests.acceptsAnswer(m, senderKey)) return
        if (messages.answerRequest(m.id, eu.threedns.meshup.data.db.RequestState.DECLINED) == 0) return
        if (activeConversation.value != m.conversationId) notifier.notifyLocationDeclined(m.conversationId, senderKey, m.id)
    }

    /** Selbstlöschende Nachrichten: im Direktchat vom Gegenüber, in Gruppen nur von Admins. */
    private suspend fun onChatTimer(senderKey: String, t: Payload.ChatTimer, self: String) {
        if (t.disappearingMs !in 0..MAX_TIMER_MS) return
        val conv = if (t.groupId == null) {
            if (self != myKey) return
            conversations.get(senderKey)?.takeIf { it.type == ConversationType.DIRECT } ?: return
        } else {
            val group = groupFor(t.groupId, self) ?: return
            if (groups.members(group.id).none { it.memberKey == senderKey && it.admin }) return
            group
        }
        // Mehrgeräte: Eine ältere Umstellung eines eigenen Geräts, die noch unterwegs ist, gilt danach nicht mehr.
        ownState?.timerTouched(conv.id)
        if (conv.disappearingMs == t.disappearingMs) return
        conversations.setDisappearing(conv.id, t.disappearingMs)
        repo.addSystemMessage(conv.id, ChatRepository.timerText(repo.displayName(senderKey), t.disappearingMs), senderKey)
    }

    /**
     * Angepinnt bzw. gelöst: im Einzelchat vom Gegenüber, in Gruppen von Mitgliedern – ist die Gruppe
     * auf Admins beschränkt, nur von Admins. Ältere Änderungen überholen neuere nicht; beim vierten
     * Pin fällt wie beim Absender der älteste weg. Fehlt die Nachricht noch, gilt der Pin trotzdem –
     * die Leiste zeigt ihn, sobald sie ankommt.
     */
    private suspend fun onPin(senderKey: String, p: Payload.Pin, self: String) {
        if (!MESSAGE_ID.matches(p.messageId)) return
        val now = System.currentTimeMillis()
        val until = Pins.untilFor(p.durationMs, now) ?: return
        var anonymousName: String? = null
        val conv = if (p.groupId == null) {
            if (self != myKey) return
            conversations.get(senderKey)?.takeIf { it.type == ConversationType.DIRECT } ?: return
        } else {
            val group = groupFor(p.groupId, self) ?: return
            val member = groups.members(group.id).firstOrNull { it.memberKey == senderKey } ?: return
            if (!Pins.mayPin(group = true, member = true, admin = member.admin, adminsOnly = group.pinAdminsOnly)) return
            if (member.anonymous) anonymousName = anonymousLabel(member.name)
            group
        }
        val local = messages.get(p.messageId)
        if (local != null && (local.conversationId != conv.id || (until > 0 && !Pins.canPin(local)))) return
        val pinDao = db.pins()
        val existing = pinDao.get(p.messageId)
        if (existing != null && existing.conversationId != conv.id) return
        if (!Pins.isNewer(existing, p.at)) return
        when {
            until > 0 -> {
                Pins.displaced(pinDao.active(conv.id, now), p.messageId).forEach { pinDao.upsert(it.copy(until = 0, changedAt = p.at)) }
                pinDao.upsert(eu.threedns.meshup.data.db.PinEntity(p.messageId, conv.id, senderKey, now, until, p.at))
                val who = anonymousName ?: repo.displayName(senderKey)
                repo.addSystemMessage(conv.id, Pins.pinnedText(who), senderKey, refersTo = p.messageId)
            }
            existing != null -> pinDao.upsert(existing.copy(byKey = senderKey, until = 0, changedAt = p.at))
            // Gelöst, bevor wir vom Anpinnen erfahren haben: merken, damit ein verspätetes Anpinnen nicht mehr greift.
            else -> pinDao.upsert(eu.threedns.meshup.data.db.PinEntity(p.messageId, conv.id, senderKey, now, 0, p.at))
        }
    }

    /** Push-Adresse eines Kontakts merken (nur gültige https-Adressen; null = keine mehr). */
    private suspend fun storePushEndpoint(key: String, endpoint: String?) {
        val valid = eu.threedns.meshup.push.PushManager.validEndpoint(endpoint)
        if (contacts.get(key)?.pushEndpoint != valid) contacts.setPushEndpoint(key, valid)
    }

    private fun validCoordinates(lat: Double, lon: Double) =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    /** [fromPrimary] = vom Hauptgerät des Kontos (D0 = A); nur dessen Push-Adresse gilt (siehe [onPeerProfile]). */
    private suspend fun onProfile(senderKey: String, p: Payload.Profile, fromPrimary: Boolean) {
        val c = repo.ensureContact(senderKey, p.name)
        if (p.version > c.profileVersion || c.name.isBlank()) {
            applyProfile(c, p.name, p.about, p.avatar, p.banner, p.version)
            if (fromPrimary) storePushEndpoint(senderKey, p.pushEndpoint)
        }
        p.away?.let { onAway(senderKey, it) }
        if (!p.intro) return
        if (c.saved) {
            // Hat uns gerade hinzugefügt und steht schon bei uns: jetzt darf er unsere laufenden Status sehen.
            stories.shareActiveWith(senderKey)
            return
        }
        // Kontaktanfrage: Chat anlegen, damit sie in der Liste auftaucht (mit „Hinzufügen/Blockieren").
        val existed = conversations.get(senderKey) != null
        val conv = repo.ensureDirectConversation(senderKey)
        if (!existed) {
            // Über die eigene Nummer/E-Mail bzw. aus einer Gruppe heraus: sagen, woher die Anfrage kommt – ob man die Person
            // kennt, entscheidet man selbst. Die Gruppe nur, wenn man sie kennt und er dort Mitglied ist, mit dem eigenen Namen
            // für sie (ContactRequests.groupTitle).
            val group = p.viaGroup?.takeIf { GroupInvite.isValidGroupId(it) }
                ?.let { id -> ContactRequests.groupTitle(id, conversations.get(id), groups.members(id), senderKey) }
            val text = ContactRequests.introText(repo.displayName(senderKey), group, p.viaDirectory)
            repo.addSystemMessage(conv.id, text, senderKey)
            notifier.notifyConversation(conv.id, force = true, fallbackText = text)
        }
    }

    /**
     * Gruppenstand von Admin [senderKey]. [own] = von einem eigenen anderen Gerät (Mehrgeräte, Abgleich): Das Konto ist
     * selbst Admin – der Stand gilt, sobald er neuer ist, auch ohne „Wer darf mich hinzufügen“, und die Hinweise heißen
     * „Du hast …“.
     *
     * Ob er gilt, entscheidet groups.GroupStateRules: wie bisher (Admin laut Stand und laut eigenem Stand, neuere Version, erster
     * Stand nur vom Admin aus dem Link bzw. von jemandem, der einen hinzufügen darf), in Gruppen mit signierter ID zusätzlich nur
     * mit gültiger Signatur und – für den ersten Stand – mit Ernennungen bis zum Gründer (groups.GroupAuth). Widersprüchliche
     * Stände bekommen einen Hinweis im Verlauf.
     */
    private suspend fun onGroupUpdate(senderKey: String, u: Payload.GroupUpdate, self: String, own: Boolean = false) {
        if (!GroupInvite.isValidGroupId(u.groupId)) return
        val existing = conversations.get(u.groupId)
        if (existing != null && (existing.type != ConversationType.GROUP || repo.selfOf(existing) != self)) return
        val oldMembers = groups.members(u.groupId)
        val trust = repo.groupTrust(u.groupId) ?: GroupTrust()
        val known = existing?.let {
            GroupStateRules.Known(
                version = it.groupVersion,
                admins = oldMembers.filter { m -> m.admin }.map { m -> m.memberKey }.toSet(),
                linkAdmin = it.peerKey,
                lastBy = trust.lastBy,
                warned = trust.warned.toSet(),
            )
        }
        val now = System.currentTimeMillis()
        val mayAdd = existing == null && !own && mayAddToGroup(senderKey)
        val decision = GroupStateRules.decide(u, senderKey, self, known, own, mayAdd, now, repo::isRevokedDevice)
        if (decision is GroupStateRules.Decision.Reject) {
            if (decision.suspicious) Log.w(TAG, "Gruppenstand ${u.groupId.take(8)} von ${senderKey.take(8)} abgelehnt: ${decision.reason}")
            // Gültig verkettet, nur nicht von einem Admin des eigenen Stands: seine Ernennungen für die eigenen Admins merken
            // (geprüft wird jede erst beim Verwenden).
            val adopted = if (decision.chained && known != null) trust.adopt(u.groupId, u.auth, known.admins) else trust
            if (adopted !== trust) repo.saveGroupTrust(u.groupId, adopted)
            if (decision.conflict && existing != null) warnConflict(existing.id, senderKey, u, adopted)
            return
        }
        applyGroupState(senderKey, u, self, own, existing, oldMembers, trust, lastBy = senderKey, signed = u)
    }

    /**
     * Angenommenen Gruppenstand [u] von [senderKey] übernehmen (nach GroupStateRules bzw., für neue Mitglieder, nach einer
     * Moderations-Aktion mit beigelegtem Stand – dann ist [u] der Admin-Stand [signed] samt Aufnahme). [lastBy] = Admin, von dem
     * der geltende Stand kam; [signed] = der signierte Stand (Nachweis, GroupTrust.adminState).
     */
    private suspend fun applyGroupState(
        senderKey: String,
        u: Payload.GroupUpdate,
        self: String,
        own: Boolean,
        existing: ConversationEntity?,
        oldMembers: List<GroupMemberEntity>,
        trust: GroupTrust,
        lastBy: String,
        signed: Payload.GroupUpdate,
    ) {
        val now = System.currentTimeMillis()
        val newMembers = u.members.filter { it.key.size == 32 }.associate { it.key.toHex() to it.name.take(ChatRepository.MAX_NAME) }
        val admins = u.admins.filter { it.size == 32 }.map { it.toHex() }.toSet()
        val anonymous = u.anonymous.filter { it.size == 32 }.map { it.toHex() }.toSet()
        // Format 4: Moderatoren laut Stand; ältere Versionen (null) lassen sie, wie sie sind. Nie Admins, nur Mitglieder.
        val moderators = (u.moderators?.filter { it.size == 32 }?.map { it.toHex() }?.toSet() ?: oldMembers.filter { it.moderator && !it.admin }.map { it.memberKey }.toSet())
            .filter { it in newMembers && it !in admins }.toSet()
        val oldModerators = oldMembers.filter { it.moderator && !it.admin }.map { it.memberKey }.toSet()
        // Mehrgeräte Phase 7: Stand davor, für die Uhren der Einträge, die ein anderer Admin ändert.
        val clockKeeper = ownState?.takeIf { !own && self == myKey && it.hasOthers() }
        val stateBefore = if (clockKeeper != null && existing != null && existing.groupVersion > 0) repo.groupSyncState(u.groupId) else null
        val iAmMember = self in newMembers
        val iAmAdmin = self in admins
        val (avatarPath, avatarHash) = groupImage(u.groupId, u.avatarHash, u.avatar, existing?.avatarPath, existing?.avatarHash, banner = false)
        val (bannerPath, bannerHash) = groupImage(u.groupId, u.bannerHash, u.banner, existing?.bannerPath, existing?.bannerHash, banner = true)
        val conv = (existing ?: ConversationEntity(
            id = u.groupId,
            type = ConversationType.GROUP,
            createdAt = now,
            lastActivity = now,
            selfKey = self.takeIf { it != myKey },
        )).copy(
            title = u.name.take(ChatRepository.MAX_NAME).ifBlank { Strings.get(R.string.data_group) },
            groupVersion = u.version,
            active = iAmMember,
            peerKey = null,
            // Admins und (Format 4) Moderatoren kennen das Einladungsgeheimnis.
            inviteSecret = if (iAmAdmin || self in moderators) u.invite?.takeIf { it.size == 16 }?.toHex() ?: existing?.inviteSecret else null,
            avatarPath = avatarPath,
            avatarHash = avatarHash,
            bannerPath = bannerPath,
            bannerHash = bannerHash,
            // Ältere Admins kennen die Einstellung nicht (null): dann bleibt sie, wie sie ist.
            pinAdminsOnly = u.pinAdminsOnly ?: existing?.pinAdminsOnly ?: false,
            // Format 2 (MeshUp-Communitys): nur von neuen Versionen (announce gesetzt) – sonst bleibt alles, wie es ist.
            description = if (u.announce != null) u.description?.trim()?.take(GroupStateCodec.MAX_DESCRIPTION)?.ifBlank { null } else existing?.description,
            announce = u.announce ?: existing?.announce ?: false,
            parentId = if (u.announce != null) communityOf(u) else existing?.parentId,
            // Format 3: Gruppenanrufe. Ohne (ältere Version) bleibt es – nur „nur Admins senden“ neu an schaltet sie wie hier aus.
            callsOff = eu.threedns.meshup.groups.GroupCalls.offAfter(u.calls, u.announce, existing?.callsOff, existing?.announce),
        )
        // In einem Zug: Endete der Prozess zwischen Löschen und Eintragen der Mitglieder, stünde die Gruppe ohne Mitglieder da.
        // Und die Zeile des Chats behält, was seit dem Lesen von [existing] nur hier geschah (Zähler, Entwurf, Sperre …,
        // [withLocalStateOf]) – dazwischen lagen Signaturprüfung und das Speichern der Bilder.
        db.withWriteTransaction {
            conversations.upsert(conv.withLocalStateOf(conversations.get(u.groupId)))
            groups.deleteAll(u.groupId)
            groups.upsertAll(newMembers.map { (key, name) -> GroupMemberEntity(u.groupId, key, name, key in admins, key in anonymous, moderator = key in moderators) })
            groups.deleteBans(u.groupId)
            groups.upsertBans(
                u.banned.filter { it.key.size == 32 }.map { GroupBanEntity(u.groupId, it.key.toHex(), it.name.take(ChatRepository.MAX_NAME), now) },
            )
        }
        // Signierte Gruppen: Gründer und Ernennungen merken (zum Signieren, sobald man selbst Admin ist); in allen Gruppen, von
        // wem der geltende Stand kam (Widersprüche erkennen). Moderatoren: den signierten Stand für neue Mitglieder merken.
        val adopted = trust.adopt(u.groupId, signed.auth, admins)
        repo.saveGroupTrust(u.groupId, adopted.copy(lastBy = lastBy, adminState = (if (!own) repo.adminStateOf(signed) else null) ?: adopted.adminState))
        // Namen der Mitglieder kennen; anonyme bewusst nicht als Kontakt anlegen.
        newMembers.forEach { (key, name) -> if (!repo.identities.isMine(key) && key !in anonymous) repo.ensureContact(key, name) }
        // Nodes der Mitglieder laut Admin: nur, solange nichts Besseres bekannt ist (NodeHints.merge) – nie für anonyme.
        u.members.forEach { m ->
            val key = m.key.takeIf { it.size == 32 }?.toHex() ?: return@forEach
            if (m.nodes.isNotEmpty() && key !in anonymous && !repo.identities.isMine(key)) repo.peerNodes.learn(key, m.nodes, NodeHints.SOURCE_GROUP, now = now)
        }
        // Mehrgeräte Phase 7: Was ein anderer Admin geändert hat, trägt seine Version als Uhr – eine ältere eigene Änderung,
        // die noch unterwegs ist, überholt es dann nicht.
        if (clockKeeper != null) {
            repo.groupSyncState(u.groupId)?.let { after -> clockKeeper.raiseItemClocks(u.groupId, GroupSync.changedItems(stateBefore, after), u.version) }
        }
        // MeshUp-Communitys: Nachweis merken, beigelegten Community-Stand übernehmen, ggf. der Ankündigungsgruppe beitreten.
        if (!own && conv.parentId != null && iAmMember && signed === u) {
            runCatching { communities?.afterGroupState(senderKey, u, self) }.onFailure { Log.w(TAG, "Community zu Gruppe ${u.groupId.take(8)} nicht übernommen", it) }
        }
        // Aus der Ankündigungsgruppe einer Community entfernt (MeshCommunities.removeMember): dann auch aus der Community.
        if (!own && !iAmMember && existing?.active == true && self == myKey) {
            runCatching { communities?.removedFrom(u.groupId) }.onFailure { Log.w(TAG, "Community nach dem Entfernen nicht aufgeräumt", it) }
        }
        // Sammel-Ablage: Die Admins brauchen unser Postfach (samt „shared“), um uns Ankündigungen und Stände gesammelt abzulegen –
        // einmal je Admin, danach mit jeder Änderung (ChatRepository.shareMailboxWithAdmins). Nie unter Pseudonym.
        if (!own && iAmMember && self == myKey) {
            runCatching { repo.shareMailboxWithAdmins(admins) }.onFailure { Log.w(TAG, "Postfach an die Admins von ${u.groupId.take(8)}", it) }
        }

        val by = memberLabel(senderKey, newMembers, anonymous)
        val oldKeys = oldMembers.map { it.memberKey }.toSet()
        // Neue Mitglieder, von denen dieses Gerät erst jetzt erfährt (nicht beim ersten eigenen Stand).
        val joinedNow = if (existing == null || existing.groupVersion <= 0L) emptyList() else (newMembers.keys - oldKeys).filter { !repo.identities.isMine(it) }
        if (own) {
            ownGroupNotes(existing, conv, oldMembers, newMembers, anonymous, u.banned.map { it.key.toHex() }.toSet())
            catchUpNewMembers(u.groupId, joinedNow, u.version)
            notifyAdopted(u.groupId, self)
            return
        }
        if (existing == null || existing.groupVersion <= 0L) {
            if (iAmMember) {
                // Ein inaktiver Platzhalter stammt aus einer eigenen Beitrittsanfrage.
                val joinedViaLink = existing != null && !existing.active
                val text = if (joinedViaLink) {
                    Strings.get(R.string.data_sys_group_joined_you, conv.title.orEmpty())
                } else {
                    Strings.get(R.string.data_sys_group_added_you, by, conv.title.orEmpty())
                }
                repo.addSystemMessage(u.groupId, text, senderKey)
                // Was Mitglieder schon vor diesem ersten Stand geschrieben haben, steht jetzt hinter dem Hinweis – die
                // Benachrichtigung zeigt es mit.
                adoptHeld(u.groupId, self)
                notifier.notifyConversation(u.groupId, force = true, fallbackText = text)
            }
            return
        }
        if (existing.title != conv.title) {
            repo.addSystemMessage(u.groupId, Strings.get(R.string.data_sys_group_renamed, by, conv.title.orEmpty()), senderKey)
        }
        if (existing.avatarHash != conv.avatarHash) {
            val icon = if (conv.avatarHash != null) R.string.data_sys_group_icon_changed else R.string.data_sys_group_icon_removed
            repo.addSystemMessage(u.groupId, Strings.get(icon, by), senderKey)
        }
        if (existing.pinAdminsOnly != conv.pinAdminsOnly) {
            repo.addSystemMessage(u.groupId, Pins.policyText(by, conv.pinAdminsOnly), senderKey)
        }
        if (existing.description != conv.description) {
            val text = if (conv.description != null) R.string.data_sys_group_description else R.string.data_sys_group_description_removed
            repo.addSystemMessage(u.groupId, Strings.get(text, by), senderKey)
        }
        if (existing.announce != conv.announce) {
            repo.addSystemMessage(u.groupId, Strings.get(if (conv.announce) R.string.data_sys_group_announce_on else R.string.data_sys_group_announce_off, by), senderKey)
        }
        if (existing.callsOff != conv.callsOff) {
            repo.addSystemMessage(u.groupId, Strings.get(if (conv.callsOff) R.string.data_sys_group_calls_off else R.string.data_sys_group_calls_on, by), senderKey)
        }
        // Format 4: Moderatoren ernannt bzw. abgesetzt (nicht, wer die Gruppe verlassen hat oder Admin wurde).
        for (key in (moderators - oldModerators)) {
            val text = if (key == self) Strings.get(R.string.data_sys_moderator_on_me, by) else Strings.get(R.string.data_sys_moderator_on, by, memberLabel(key, newMembers, anonymous))
            repo.addSystemMessage(u.groupId, text, senderKey)
        }
        for (key in (oldModerators - moderators).filter { it in newMembers && it !in admins }) {
            val text = if (key == self) Strings.get(R.string.data_sys_moderator_off_me, by) else Strings.get(R.string.data_sys_moderator_off, by, memberLabel(key, newMembers, anonymous))
            repo.addSystemMessage(u.groupId, text, senderKey)
        }
        val added = newMembers.keys - oldKeys
        val removed = oldKeys - newMembers.keys
        if (added.isNotEmpty()) {
            val names = added.map { if (it == self) Strings.get(R.string.data_you_object) else memberLabel(it, newMembers, anonymous) }
            repo.addSystemMessage(u.groupId, Strings.get(R.string.data_sys_members_added, by, names.joinToString()), senderKey)
        }
        if (removed.isNotEmpty()) {
            val oldNames = oldMembers.associate { it.memberKey to it.name }
            val names = removed.map { if (it == self) Strings.get(R.string.data_you_object) else oldNames[it]?.ifBlank { null } ?: repo.displayName(it) }
            val bannedKeys = u.banned.map { it.key.toHex() }.toSet()
            val text = if (removed.all { it in bannedKeys }) R.string.data_sys_members_removed_banned else R.string.data_sys_members_removed
            repo.addSystemMessage(u.groupId, Strings.get(text, by, names.joinToString()), senderKey)
        }
        catchUpNewMembers(u.groupId, joinedNow, u.version)
        // Nachrichten neuer Mitglieder, die vor diesem Stand ankamen: jetzt hinter „… hat … hinzugefügt“.
        notifyAdopted(u.groupId, self)
    }

    /**
     * Moderations-Aktion (docs/gruppen-moderatoren.md, groups.GroupModRules): Ein Moderator entfernt, sperrt, entsperrt bzw. nimmt
     * normale Mitglieder auf. Kennt dieses Gerät die Gruppe, prüft es gegen den eigenen Stand und übernimmt nur Mitglieder und
     * Sperren. Neu Aufgenommene kennen sie nicht: Sie brauchen den beigelegten, admin-signierten Stand (Kette bis zum Gründer),
     * der den Moderator nennt – und wie bei Admins die Erlaubnis, aufgenommen zu werden (Kontakt bzw. Einstellung) oder den Link
     * genau dieses Moderators.
     */
    private suspend fun onGroupModeration(senderKey: String, m: Payload.GroupModeration, self: String) {
        if (!GroupStateCodec.isSignedId(m.groupId)) return
        val existing = conversations.get(m.groupId)
        if (existing != null && (existing.type != ConversationType.GROUP || repo.selfOf(existing) != self)) return
        val now = System.currentTimeMillis()
        // Früher Mitglied (entfernt bzw. gegangen – die Gruppe steht hier noch, nur inaktiv) und jetzt wieder aufgenommen: Der
        // eigene Stand ist dann veraltet (der Aufnehmende wurde vielleicht erst danach Moderator). Liegt ein neuerer Stand eines
        // Admins bei, gilt der – geprüft wie bei einem Neuen. Ein beigelegter Stand, der nicht neuer ist, sagt dagegen nichts.
        val rejoin = existing != null && existing.groupVersion > 0 && !existing.active &&
            m.state?.let { it.groupId == m.groupId && it.version > existing.groupVersion } == true &&
            m.add.any { it.key.size == 32 && it.key.toHex() == self }
        if (existing != null && existing.groupVersion > 0 && !rejoin) {
            val members = groups.members(m.groupId)
            val bans = groups.bans(m.groupId)
            val known = GroupModRules.Known(
                version = existing.groupVersion,
                members = members.map { it.memberKey }.toSet(),
                admins = members.filter { it.admin }.map { it.memberKey }.toSet(),
                moderators = members.filter { it.moderator && !it.admin }.map { it.memberKey }.toSet(),
                banned = bans.map { it.memberKey }.toSet(),
            )
            when (val d = GroupModRules.decide(m, senderKey, known, now, repo::isRevokedDevice)) {
                is GroupModRules.Decision.Reject -> {
                    if (d.suspicious) Log.w(TAG, "Moderation in ${m.groupId.take(8)} von ${senderKey.take(8)} abgelehnt: ${d.reason}")
                    else Log.i(TAG, "Moderation in ${m.groupId.take(8)} von ${senderKey.take(8)} nicht übernommen: ${d.reason}")
                }
                is GroupModRules.Decision.Accept -> applyModeration(existing, members, bans, d.changes, m, senderKey, self)
            }
            return
        }
        // Neu aufgenommen: nur mit Admin-Stand und nur, wenn ich dabei bin.
        val base = m.state?.takeIf { it.groupId == m.groupId } ?: run {
            Log.i(TAG, "Moderation in unbekannter Gruppe ${m.groupId.take(8)} ohne Stand – wirkt, sobald ein Admin den Stand setzt")
            return
        }
        if (m.add.none { it.key.size == 32 && it.key.toHex() == self }) return
        val placeholder = existing != null && existing.groupVersion <= 0
        val viaLink = placeholder && existing?.peerKey == senderKey
        if (existing != null && !placeholder && !rejoin) return
        if (!viaLink && (placeholder || !mayAddToGroup(senderKey))) {
            Log.i(TAG, "Aufnahme in ${m.groupId.take(8)} durch ${senderKey.take(8)} nicht erlaubt")
            return
        }
        val check = GroupAuth.verify(base, chain = true, isRevokedDevice = repo::isRevokedDevice)
        if (check !is GroupAuth.Check.Valid) {
            Log.w(TAG, "Aufnahme in ${m.groupId.take(8)}: beigelegter Stand ungültig (${(check as GroupAuth.Check.Invalid).reason})")
            return
        }
        val d = GroupModRules.decide(m, senderKey, GroupModRules.Known.of(base), now, repo::isRevokedDevice)
        if (d !is GroupModRules.Decision.Accept) {
            Log.w(TAG, "Aufnahme in ${m.groupId.take(8)} abgelehnt: ${(d as GroupModRules.Decision.Reject).reason}")
            return
        }
        val merged = GroupModRules.applied(base, d.changes, m.version).copy(invite = null)
        val trust = repo.groupTrust(m.groupId) ?: GroupTrust()
        applyGroupState(senderKey, merged, self, own = false, existing, groups.members(m.groupId), trust, lastBy = check.by, signed = base)
        askAdmission(m, base, self)
    }

    /**
     * Nach der Aufnahme durch einen Moderator: merken, wer aufgenommen hat (GroupTrust.admittedBy – übersteht Neustarts), und
     * bei den Admins aus dem beigelegten Stand [base] nachfragen ([sendAdmissionAsk]).
     */
    private suspend fun askAdmission(m: Payload.GroupModeration, base: Payload.GroupUpdate, self: String) {
        val conv = conversations.get(m.groupId)?.takeIf { it.active && it.groupVersion == m.version } ?: return
        val by = m.by.toHex()
        val trust = repo.groupTrust(m.groupId) ?: GroupTrust()
        repo.saveGroupTrust(m.groupId, trust.copy(admittedBy = by, admittedVersion = m.version))
        sendAdmissionAsk(conv, by, base.admins.filter { it.size == 32 }.map { it.toHex() }, self)
    }

    /**
     * Rückfrage an die Admins ([Payload.JoinRequest.via], groups.GroupModRules.confirm): Der beigelegte Stand ist gültig
     * signiert, kann aber alt sein – ein längst abgesetzter Moderator legte sonst einen vor, in dem er es noch ist. Antwort:
     * der geltende Stand, eine Absage ([onAdmissionDenied]) oder nichts (ältere Version): dann bleibt es bei der Aufnahme, und
     * [reaskAdmissions] fragt später noch einmal. Umschläge leben 14 Tage – ein Admin, der gerade nicht da ist, antwortet,
     * sobald er wieder da ist.
     */
    private suspend fun sendAdmissionAsk(conv: ConversationEntity, by: String, adminKeys: List<String>, self: String) {
        val sender = repo.identities.keyPair(conv.selfKey) ?: return
        val admins = adminKeys.filter { it != by && it != self }.distinct().take(MAX_ADMISSION_ASKS)
        if (admins.isEmpty()) return
        val request = Payload.JoinRequest(conv.id, ByteArray(0), "", anonymous = conv.selfKey != null, via = by.hexToBytes())
        admins.forEach { admin ->
            runCatching { outbox.announce(outbox.seal(admin, request, sender = sender)) }
                .onFailure { Log.w(TAG, "Rückfrage zur Aufnahme in ${conv.id.take(8)} an ${admin.take(8)} nicht gesendet", it) }
        }
        Log.i(TAG, "Aufnahme in ${conv.id.take(8)} durch ${by.take(8)}: Rückfrage an ${admins.size} Admin(s)")
    }

    /** Version des zuletzt angenommenen, von einem Admin signierten Stands (GroupTrust.adminState); null = keiner. */
    private fun adminStateVersion(trust: GroupTrust): Long? =
        trust.adminState?.let { runCatching { Codec.decodePayload(it) as? Payload.GroupUpdate }.getOrNull() }?.version

    /**
     * Aufnahmen durch einen Moderator, die noch kein Admin bestätigt hat, erneut nachfragen (einmal am Tag, AppContainer): Ein
     * Admin mit älterer App-Version beantwortet die Rückfrage nicht – nach seinem Update schon. Erledigt ist es, sobald ein
     * Stand eines Admins ankam (dann nennt er einen oder nicht) oder die Gruppe hier nicht mehr läuft.
     */
    suspend fun reaskAdmissions() {
        for (id in groups.trustIds()) {
            val trust = repo.groupTrust(id) ?: continue
            val by = trust.admittedBy ?: continue
            val conv = conversations.get(id)
            if (conv == null || conv.type != ConversationType.GROUP || !conv.active || !trust.admissionOpen(adminStateVersion(trust))) {
                // Bestätigt, beendet oder weg: nicht mehr nachfragen.
                repo.saveGroupTrust(id, trust.copy(admittedBy = null, admittedVersion = 0))
                continue
            }
            sendAdmissionAsk(conv, by, groups.members(id).filter { it.admin }.map { it.memberKey }, repo.selfOf(conv))
        }
    }

    /**
     * Absage eines Admins auf die Rückfrage: Der Aufnehmende ist bei ihm kein Moderator. Zählt nur, solange die Aufnahme
     * unbestätigt ist (GroupTrust.admissionOpen – kam inzwischen ein Stand eines Admins, hat der entschieden), und nur von
     * jemandem, der hier Admin der Gruppe ist. Dann ist man nicht (mehr) dabei – die Gruppe bleibt mit einem Hinweis stehen.
     */
    private suspend fun onAdmissionDenied(senderKey: String, conv: ConversationEntity) {
        if (!conv.active) return
        val trust = repo.groupTrust(conv.id) ?: return
        if (!trust.admissionOpen(adminStateVersion(trust))) return
        if (groups.members(conv.id).none { it.memberKey == senderKey && it.admin }) return
        repo.saveGroupTrust(conv.id, trust.copy(admittedBy = null, admittedVersion = 0))
        db.withWriteTransaction { conversations.get(conv.id)?.let { conversations.upsert(it.copy(active = false, inviteSecret = null)) } }
        val text = Strings.get(R.string.data_sys_admission_not_confirmed)
        repo.addSystemMessage(conv.id, text, senderKey)
        notifier.notifyConversation(conv.id, force = true, fallbackText = text)
        Log.w(TAG, "Aufnahme in ${conv.id.take(8)} von Admin ${senderKey.take(8)} nicht bestätigt – Gruppe hier beendet")
    }

    /**
     * Angenommene Moderations-Aktion [m] mit den Änderungen [c] hier übernehmen: Mitglieder und Sperren, Version, Hinweise
     * („Mara hat Tom entfernt“). Selbst entfernt: nicht mehr Mitglied (bei der Ankündigungsgruppe einer Community auch aus der
     * Community). Als Admin (Hauptgerät) danach gedrosselt einen neuen signierten Stand – nur, falls bis dahin keiner kam.
     */
    private suspend fun applyModeration(
        conv: ConversationEntity,
        members: List<GroupMemberEntity>,
        bans: List<GroupBanEntity>,
        c: GroupModRules.Changes,
        m: Payload.GroupModeration,
        senderKey: String,
        self: String,
    ) {
        val now = System.currentTimeMillis()
        val removedMe = self in c.removed
        val addedMe = self in c.added
        val moderatorHere = members.any { it.memberKey == self && it.moderator && !it.admin }
        db.withWriteTransaction {
            c.removed.forEach { groups.delete(conv.id, it) }
            if (c.banned.isNotEmpty()) groups.upsertBans(c.banned.map { (k, n) -> GroupBanEntity(conv.id, k, n, now) })
            c.unbanned.forEach { groups.deleteBan(conv.id, it) }
            if (c.added.isNotEmpty()) {
                groups.upsertAll(c.added.map { (k, a) -> GroupMemberEntity(conv.id, k, a.name.take(ChatRepository.MAX_NAME), false, anonymous = k in c.anonymous) })
            }
            conversations.upsert(
                conv.copy(
                    groupVersion = m.version,
                    // Wieder aufgenommen (nach Entfernen bzw. Verlassen kennt dieses Gerät die Gruppe noch, nur inaktiv): wieder
                    // dabei – wie nach dem Stand eines Admins, der einen wieder nennt.
                    active = !removedMe && (conv.active || addedMe),
                    inviteSecret = if (removedMe) null else if (moderatorHere) m.invite?.takeIf { it.size == 16 }?.toHex() ?: conv.inviteSecret else conv.inviteSecret,
                    // Was seit dem Lesen der Zeile nur hier geschah (Zähler, Entwurf …), bleibt – dazwischen lag die Signaturprüfung.
                ).withLocalStateOf(conversations.get(conv.id)),
            )
        }
        val names = members.associate { it.memberKey to it.name } + c.added.mapValues { it.value.name } + bans.associate { it.memberKey to it.name }
        val anonymous = members.filter { it.anonymous }.map { it.memberKey }.toSet() + c.anonymous
        val by = memberLabel(senderKey, names, anonymous)
        suspend fun label(k: String) = if (k == self) Strings.get(R.string.data_you_object) else names[k]?.ifBlank { null }?.let { if (k in anonymous) anonymousLabel(it) else contacts.get(k)?.displayName() ?: it } ?: repo.displayName(k)
        val removedOnly = c.removed - c.banned.keys
        if (removedOnly.isNotEmpty()) repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_members_removed, by, removedOnly.map { label(it) }.joinToString()), senderKey)
        val bannedMembers = c.banned.keys.filter { it in c.removed }
        if (bannedMembers.isNotEmpty()) repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_members_removed_banned, by, bannedMembers.map { label(it) }.joinToString()), senderKey)
        val bannedOthers = c.banned.keys - c.removed
        if (bannedOthers.isNotEmpty()) repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_members_banned, by, bannedOthers.map { label(it) }.joinToString()), senderKey)
        c.unbanned.forEach { repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_member_unbanned, by, label(it)), senderKey) }
        if (c.added.isNotEmpty()) repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_members_added, by, c.added.keys.map { label(it) }.joinToString()), senderKey)
        // Neue Mitglieder kennen und erreichen (Nodes laut Moderator, nie für anonyme).
        c.added.forEach { (k, a) ->
            if (repo.identities.isMine(k) || k in c.anonymous) return@forEach
            repo.ensureContact(k, a.name.take(ChatRepository.MAX_NAME))
            if (a.nodes.isNotEmpty()) repo.peerNodes.learn(k, a.nodes, NodeHints.SOURCE_GROUP, now = now)
        }
        if (removedMe && self == myKey) {
            runCatching { communities?.removedFrom(conv.id) }.onFailure { Log.w(TAG, "Community nach dem Entfernen nicht aufgeräumt", it) }
        }
        catchUpNewMembers(conv.id, c.added.keys.filter { !repo.identities.isMine(it) }, m.version)
        notifyAdopted(conv.id, self)
        // Admin (Hauptgerät der Hauptidentität): Ergebnis als neuen signierten Stand nachziehen – zufällig verzögert, damit nicht
        // alle Admins zugleich senden; kam bis dahin ein neuerer Stand, entfällt es.
        val s = scope
        if (s != null && self == myKey && conv.selfKey == null && local.isPrimary && members.any { it.memberKey == self && it.admin }) {
            val delayMs = MODERATION_REPUBLISH_MIN_MS + kotlin.random.Random.nextLong(MODERATION_REPUBLISH_SPREAD_MS)
            s.launch {
                kotlinx.coroutines.delay(delayMs)
                runCatching { repo.republishModerated(conv.id, m.version, c.removed, c.added.keys, renewInvite = c.banned.isNotEmpty()) }
                    .onFailure { Log.w(TAG, "Stand nach Moderation in ${conv.id.take(8)} nicht nachgezogen", it) }
            }
        }
    }

    /**
     * Community laut Stand [u] (Format 2): nur in Gruppen mit signierter ID – dort hat GroupAuth die zweite Signatur geprüft. Ist
     * sie hier aufgelöst (docs/communities-meshup.md „Löschen“), gehört die Gruppe zu keiner mehr – nur die beendete
     * Ankündigungsgruppe behält sie (für den Hinweis im Chat).
     */
    private suspend fun communityOf(u: Payload.GroupUpdate): String? {
        val id = u.communityId?.takeIf { GroupStateCodec.isSignedId(u.groupId) && CommunityCodec.isValidId(it) && it != u.groupId } ?: return null
        val c = conversations.get(id)
        if (c != null && c.type == ConversationType.COMMUNITY && !c.active && communities?.announcementOf(id) != u.groupId) return null
        return id
    }

    /**
     * Widersprüchlicher Gruppenstand (groups.GroupStateRules): [senderKey] ist laut eigenem Stand kein Admin, laut seinem schon,
     * und wer den eigenen Stand gesetzt hat, ist dort keiner. Nicht übernommen – einmal je Absender ein Hinweis im Verlauf, ohne
     * Benachrichtigung.
     */
    private suspend fun warnConflict(groupId: String, senderKey: String, u: Payload.GroupUpdate, trust: GroupTrust) {
        Log.w(TAG, "Widersprüchlicher Gruppenstand ${groupId.take(8)} von ${senderKey.take(8)} – nicht übernommen")
        repo.saveGroupTrust(groupId, trust.warnedAbout(senderKey))
        val members = u.members.filter { it.key.size == 32 }.associate { it.key.toHex() to it.name.take(ChatRepository.MAX_NAME) }
        val anonymous = u.anonymous.filter { it.size == 32 }.map { it.toHex() }.toSet()
        repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_group_state_conflict, memberLabel(senderKey, members, anonymous)), senderKey)
    }

    /**
     * Neue Mitglieder [keys] von Gruppe [groupId], von denen dieses Gerät erst mit dem Stand der Version [since] erfährt:
     * Eigene Nachrichten, die seitdem nur an die alte Mitgliederliste gingen, an sie nachreichen (ChatRepository).
     */
    private suspend fun catchUpNewMembers(groupId: String, keys: List<String>, since: Long) {
        if (keys.isEmpty()) return
        runCatching { repo.catchUpNewMembers(groupId, keys, since) }
            .onSuccess { if (it > 0) Log.i(TAG, "Gruppe ${groupId.take(8)}: $it eigene Nachrichten an ${keys.size} neue Mitglieder nachgereicht") }
            .onFailure { Log.w(TAG, "Nachreichen an neue Mitglieder von ${groupId.take(8)} gescheitert", it) }
    }

    /**
     * Hinweise im Verlauf zu einem Gruppenstand von einem eigenen anderen Gerät – wie beim Admin selbst („Du hast …“), ohne
     * Benachrichtigung. [joined] = über den Einladungslink aufgenommen (Phase 7) – dann wie beim entscheidenden Gerät.
     */
    private suspend fun ownGroupNotes(
        existing: ConversationEntity?,
        conv: ConversationEntity,
        oldMembers: List<GroupMemberEntity>,
        newMembers: Map<String, String>,
        anonymous: Set<String>,
        bannedKeys: Set<String>,
        joined: Set<String> = emptySet(),
    ) {
        val groupId = conv.id
        if (existing == null || existing.groupVersion <= 0L) {
            repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_group_created_you, conv.title.orEmpty()))
            return
        }
        if (existing.title != conv.title) repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_group_renamed_you, conv.title.orEmpty()))
        if (existing.avatarHash != conv.avatarHash) {
            repo.addSystemMessage(groupId, Strings.get(if (conv.avatarHash != null) R.string.data_sys_group_icon_changed_you else R.string.data_sys_group_icon_removed_you))
        }
        if (existing.pinAdminsOnly != conv.pinAdminsOnly) repo.addSystemMessage(groupId, Pins.policyText(null, conv.pinAdminsOnly))
        if (existing.description != conv.description) {
            repo.addSystemMessage(groupId, Strings.get(if (conv.description != null) R.string.data_sys_group_description_you else R.string.data_sys_group_description_removed_you))
        }
        if (existing.announce != conv.announce) {
            repo.addSystemMessage(groupId, Strings.get(if (conv.announce) R.string.data_sys_group_announce_on_you else R.string.data_sys_group_announce_off_you))
        }
        if (existing.callsOff != conv.callsOff) {
            repo.addSystemMessage(groupId, Strings.get(if (conv.callsOff) R.string.data_sys_group_calls_off_you else R.string.data_sys_group_calls_on_you))
        }
        val oldKeys = oldMembers.map { it.memberKey }.toSet()
        val added = newMembers.keys - oldKeys
        val removed = oldKeys - newMembers.keys
        val viaLink = added.filter { it in joined }
        val byMe = added - viaLink.toSet()
        if (byMe.isNotEmpty()) {
            repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_members_added_you, byMe.map { memberLabel(it, newMembers, anonymous) }.joinToString()))
        }
        for (key in viaLink) {
            repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_member_joined_link, memberLabel(key, newMembers, anonymous)), key)
        }
        if (removed.isNotEmpty()) {
            val oldNames = oldMembers.associate { it.memberKey to it.name }
            for (key in removed) {
                val name = oldNames[key]?.ifBlank { null } ?: repo.displayName(key)
                repo.addSystemMessage(groupId, Strings.get(if (key in bannedKeys) R.string.data_sys_member_removed_banned_you else R.string.data_sys_member_removed_you, name))
            }
        }
    }

    private suspend fun memberLabel(key: String, members: Map<String, String>, anonymous: Set<String>): String {
        if (repo.identities.isMine(key)) return Strings.get(R.string.data_you)
        val name = members[key]?.ifBlank { null }
        if (key in anonymous) return anonymousLabel(name)
        return contacts.get(key)?.displayName() ?: name ?: ChatRepository.fallbackName(key)
    }

    /** „Laura (anonym)“ – ohne Namen „Anonym (anonym)“. */
    private fun anonymousLabel(name: String?): String =
        Strings.get(R.string.data_anonymous_member, name?.ifBlank { null } ?: Strings.get(R.string.data_anonymous))

    private suspend fun onGroupLeave(senderKey: String, l: Payload.GroupLeave, self: String) {
        if (!GroupInvite.isValidGroupId(l.groupId)) return
        val conv = groupFor(l.groupId, self) ?: return
        val members = groups.members(l.groupId)
        val leaving = members.firstOrNull { it.memberKey == senderKey } ?: return
        groups.delete(l.groupId, senderKey)
        val rest = members.filter { it.memberKey != senderKey }
        // Ohne Admin wird die Gruppe sonst unveränderlich: dann sind alle Admin – nur nicht, wo nur Admins senden (Ankündigungen):
        // Dort dürften sonst alle schreiben; der letzte Admin ernennt vor dem Gehen selbst einen Nachfolger (MeshCommunities.leave).
        if (rest.isNotEmpty() && rest.none { it.admin } && !conv.announce) groups.upsertAll(rest.map { it.copy(admin = true) })
        if (leaving.admin && self == myKey) communities?.memberLeft(l.groupId, senderKey)
        val name = if (leaving.anonymous) anonymousLabel(leaving.name) else repo.displayName(senderKey)
        repo.addSystemMessage(l.groupId, Strings.get(R.string.data_sys_member_left, name), senderKey)
    }

    /**
     * Beitrittsanfrage über den Einladungslink: wir sind Admin, das Geheimnis
     * stimmt und die Person ist nicht gesperrt → aufnehmen und neuen Stand verteilen.
     *
     * Mehrgeräte Phase 7: Die Anfrage erscheint auf allen eigenen Geräten (mit der Geräteliste je Gerät, sonst über die Brücke
     * des Hauptgeräts) und wird genau einmal entschieden (devices.GroupSync.joinAction): Das Hauptgerät gleich (kam sie
     * verspätet, weil es aus war, nach einer kurzen Wartezeit); ein Zweitgerät, das sie direkt bekam, nach einer kurzen
     * Wartezeit – hat ein anderes Gerät inzwischen entschieden (sein Abgleich ist da), bleibt es dabei; was über die Brücke
     * kam, entscheidet das Hauptgerät. Entschieden ist entschieden: Wer schon
     * Mitglied ist, wird nicht noch einmal aufgenommen, eine Absage geht höchstens einmal je Stunde raus – auch über die
     * eigenen Geräte hinweg. [features] = was der Umschlag über den Anfragenden verrät (für die Zustellung danach).
     */
    private suspend fun onJoinRequest(
        senderKey: String,
        r: Payload.JoinRequest,
        self: String,
        bridged: Boolean = false,
        features: Int = 0,
        arrival: EnvelopeArrival? = null,
    ) {
        if (!GroupInvite.isValidGroupId(r.groupId)) return
        val conv = groupFor(r.groupId, self) ?: return
        if (!conv.active || !repo.canModerate(conv.id)) return
        if (self == myKey) {
            // Alter der Anfrage aus dem Umschlag (Beitrittsanfragen leben wie jeder Umschlag 14 Tage).
            val age = arrival?.expiresAt?.takeIf { it > 0 }?.let { System.currentTimeMillis() - (it - eu.threedns.meshup.mesh.MeshEngine.ENVELOPE_TTL_MS) } ?: 0
            val wait = when (GroupSync.joinAction(local.isPrimary, bridged, age, devices.otherOwnDevices().isNotEmpty())) {
                GroupSync.JoinAction.PRIMARY_DECIDES -> {
                    Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} über die Brücke – entscheidet das Hauptgerät")
                    return
                }
                GroupSync.JoinAction.AFTER_DELAY -> GroupSync.SECONDARY_JOIN_DELAY_MS
                GroupSync.JoinAction.LATE -> GroupSync.PRIMARY_LATE_DELAY_MS
                GroupSync.JoinAction.NOW -> 0
            }
            val s = scope
            if (wait > 0 && s != null) {
                Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} – wartet ${wait / 1000} s, ob ein anderes eigenes Gerät schon entschieden hat")
                s.launch {
                    kotlinx.coroutines.delay(wait)
                    runCatching { decideJoin(senderKey, r, self, features, afterWait = true) }
                        .onFailure { Log.w(TAG, "Beitrittsanfrage von ${senderKey.take(8)} nicht entschieden", it) }
                }
                return
            }
        }
        decideJoin(senderKey, r, self, features, afterWait = false)
    }

    private suspend fun decideJoin(senderKey: String, r: Payload.JoinRequest, self: String, features: Int, afterWait: Boolean) {
        val conv = groupFor(r.groupId, self)?.takeIf { it.active } ?: return
        val admin = repo.isAdmin(conv.id)
        // Rückfrage eines von einem Moderator Aufgenommenen ([askAdmission] bei ihm): keine Beitrittsanfrage – nur Admins antworten.
        val askedVia = r.via
        if (askedVia != null && r.secret.isEmpty() && r.community == null) {
            if (admin && askedVia.size == 32) confirmAdmission(conv, senderKey, askedVia.toHex())
            return
        }
        // Moderatoren (Format 4) nehmen Anfragen über ihren Link an – als Moderations-Aktion; den Weg über die Community nicht.
        if (!admin && (!repo.isModerator(conv.id) || r.secret.isEmpty())) return
        val members = groups.members(conv.id)
        val isMember = members.any { it.memberKey == senderKey }
        if (afterWait && GroupSync.alreadyDecided(isMember, rejectedAt[senderKey], System.currentTimeMillis())) {
            Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} hat ein anderes eigenes Gerät schon entschieden")
            return
        }
        if (r.secret.isEmpty() && r.community != null && self == myKey) {
            // MeshUp-Communitys: ohne Link, mit Nachweis der Mitgliedschaft in einer anderen Gruppe der Community.
            val check = communities?.checkJoin(conv, senderKey, r) ?: return
            if (check is CommunityRules.Join.Reject) {
                Log.i(TAG, "Beitrittsanfrage über die Community für ${conv.id.take(8)} von ${senderKey.take(8)} abgelehnt: ${check.why}")
                if (!check.silent && !isMember) reject(conv, senderKey, check.reason)
                if (!isMember) return
            }
        } else {
            val secret = conv.inviteSecret?.hexToBytes()
            val linkOk = secret != null && Crypto.constantTimeEquals(secret, r.secret)
            // Angenommene Einladung in eine Community (data.CommunityInvites): gilt, solange sie hier offen ist – auch nach
            // „Link zurücksetzen“.
            val invited = !linkOk && self == myKey && !r.anonymous && invites?.admits(conv.id, senderKey, r.invite) == true
            if (!linkOk && !invited) {
                if (secret == null) return
                Log.i(TAG, "Beitrittsanfrage mit ungültigem Link für ${conv.id}")
                reject(conv, senderKey, Payload.JoinRejected.INVALID_LINK)
                return
            }
            if (invited) Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} mit offener Einladung")
        }
        if (groups.bans(conv.id).any { it.memberKey == senderKey }) {
            Log.i(TAG, "Gesperrter Schlüssel ${senderKey.take(8)} wollte ${conv.id} beitreten")
            reject(conv, senderKey, Payload.JoinRejected.BANNED)
            return
        }
        if (isMember) {
            // Schon aufgenommen – auch von einem anderen eigenen Gerät: kein zweites Aufnehmen, kein Hinweis, nur ihm den
            // aktuellen Stand (etwa nach einer Neuinstallation).
            Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)}: schon Mitglied von ${conv.id.take(8)} – nur der Stand an ihn")
            if (admin) repo.sendGroupStateTo(conv.id, senderKey)
            return
        }
        // Ankündigungsgruppe einer Community: höchstens CommunityRules.MAX_MEMBERS (Fan-out je Ankündigung).
        if (communities?.announcementFull(conv.id) == true) {
            Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)}: Ankündigungsgruppe ${conv.id.take(8)} ist voll")
            reject(conv, senderKey, Payload.JoinRejected.FULL)
            return
        }
        val name = r.name.trim().take(ChatRepository.MAX_NAME).ifBlank { Strings.get(R.string.data_anonymous) }
        if (!admin) {
            val ok = repo.acceptJoinAsModerator(conv.id, senderKey, name, r.anonymous)
            Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} als Moderator ${if (ok) "angenommen" else "nicht angenommen (kein Admin-Stand)"}")
            if (ok && !r.anonymous && self == myKey) learnFeatures(senderKey, features)
            if (ok) notifyAdopted(conv.id, self)
            return
        }
        val before = repo.groupSyncState(conv.id)
        // In einem Zug, und mit dem, was seit dem Lesen der Zeile nur hier geschah (dazwischen lag die Prüfung des Nachweises,
        // [withLocalStateOf]).
        db.withWriteTransaction {
            groups.upsertAll(listOf(GroupMemberEntity(conv.id, senderKey, name, admin = false, anonymous = r.anonymous)))
            conversations.upsert(conv.copy(groupVersion = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)).withLocalStateOf(conversations.get(conv.id)))
        }
        val label = if (r.anonymous) anonymousLabel(name) else contacts.get(senderKey)?.displayName() ?: name
        val via = if (r.secret.isEmpty() && r.community != null) R.string.data_sys_member_joined_community else R.string.data_sys_member_joined_link
        repo.addSystemMessage(conv.id, Strings.get(via, label), senderKey)
        // Mehrgeräte: Was der Umschlag über den Anfragenden verriet, gleich merken – ein Zweitgerät erreicht neuere Versionen
        // dann direkt statt über das Hauptgerät.
        if (!r.anonymous && self == myKey) {
            repo.ensureContact(senderKey, name)
            learnFeatures(senderKey, features)
        }
        repo.broadcastGroup(conv.id, imagesFor = listOf(senderKey), before = before, touch = true, joined = listOf(senderKey))
        Log.i(TAG, "Beitrittsanfrage von ${senderKey.take(8)} für ${conv.id.take(8)} angenommen")
        // Eingeladen und jetzt drin: „Eingeladen“ in der Mitgliederliste ist erledigt.
        if (self == myKey && !r.anonymous) runCatching { invites?.memberJoined(conv.id, senderKey) }
        // Schrieb der Neue schon (etwa an ein anderes eigenes Gerät, das ihn zuerst aufnahm): jetzt übernehmen.
        notifyAdopted(conv.id, self)
    }

    /** Höchstens eine Absage je Person und Stunde — sonst ließe sich der Admin als Spam-Schleuder nutzen. */
    private val rejectedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Als Admin auf die Rückfrage eines von [via] Aufgenommenen antworten (groups.GroupModRules.confirm). */
    private suspend fun confirmAdmission(conv: ConversationEntity, requester: String, via: String) {
        val members = groups.members(conv.id)
        val known = GroupModRules.Known(
            version = conv.groupVersion,
            members = members.map { it.memberKey }.toSet(),
            admins = members.filter { it.admin }.map { it.memberKey }.toSet(),
            moderators = members.filter { it.moderator && !it.admin }.map { it.memberKey }.toSet(),
            banned = groups.bans(conv.id).map { it.memberKey }.toSet(),
        )
        when (GroupModRules.confirm(known, requester, via)) {
            GroupModRules.Confirm.STATE -> repo.sendGroupStateTo(conv.id, requester)
            GroupModRules.Confirm.DENY -> {
                Log.w(TAG, "Rückfrage von ${requester.take(8)} zu ${conv.id.take(8)}: ${via.take(8)} ist hier kein Moderator – Absage")
                reject(conv, requester, Payload.JoinRejected.NOT_CONFIRMED)
            }
            GroupModRules.Confirm.WAIT -> Log.i(TAG, "Rückfrage von ${requester.take(8)} zu ${conv.id.take(8)}: Aufnahme durch ${via.take(8)} noch nicht hier")
        }
    }

    private suspend fun reject(conv: ConversationEntity, requester: String, reason: Int) {
        val now = System.currentTimeMillis()
        val last = rejectedAt[requester]
        if (last != null && now - last < GroupSync.REJECTION_WINDOW_MS) return
        // Abgelaufene Absagen gelten nicht mehr (GroupSync.alreadyDecided) – sonst wüchse die Liste mit jedem Abgelehnten.
        rejectedAt.values.removeIf { now - it >= GroupSync.REJECTION_WINDOW_MS }
        rejectedAt[requester] = now
        val sender = repo.identities.keyPair(conv.selfKey) ?: return
        outbox.announce(outbox.seal(requester, Payload.JoinRejected(conv.id, reason), sender = sender))
        // Mehrgeräte Phase 7: entschieden – die anderen eigenen Geräte schicken keine zweite Absage.
        if (conv.selfKey == null) repo.syncGroupToOwnDevices(conv.id, before = null, rejected = listOf(requester))
    }

    /**
     * Mehrgeräte Phase 7: Gruppenstand mit Uhren von einem anderen eigenen Gerät (devices.GroupSync) – Eintrag für Eintrag
     * zusammengeführt, so dass gleichzeitige Admin-Aktionen beide gelten. Hinweise wie beim Admin selbst („Du hast …“,
     * über den Link Aufgenommene wie beim entscheidenden Gerät), ohne Benachrichtigung. Fehlt dem Stand, der bei den
     * Mitgliedern gilt, danach etwas, schickt das Hauptgerät den zusammengeführten Stand mit neuer Version.
     */
    private suspend fun onOwnGroup(g: Payload.OwnGroup) {
        val u = g.group
        if (!GroupInvite.isValidGroupId(u.groupId)) return
        val now = System.currentTimeMillis()
        if (u.version > now + MAX_VERSION_SKEW_MS) return
        val existing = conversations.get(u.groupId)
        if (existing != null && (existing.type != ConversationType.GROUP || existing.selfKey != null)) return
        val admins = u.admins.filter { it.size == 32 }.map { it.toHex() }.toSet()
        val anonymousKeys = u.anonymous.filter { it.size == 32 }.map { it.toHex() }.toSet()
        // Format 4: Moderatoren; von einer älteren eigenen Version (null) bleiben sie, wie sie sind.
        val moderatorKeys = u.moderators?.filter { it.size == 32 }?.map { it.toHex() }?.toSet()
            ?: groups.members(u.groupId).filter { it.moderator && !it.admin }.map { it.memberKey }.toSet()
        val format2 = u.announce != null
        val remote = GroupSync.State(
            name = u.name.take(ChatRepository.MAX_NAME),
            avatarHash = u.avatarHash?.toHex(),
            bannerHash = u.bannerHash?.toHex(),
            pinAdminsOnly = u.pinAdminsOnly,
            invite = u.invite?.takeIf { it.size == 16 }?.toHex(),
            // Format 2; von einer älteren eigenen Version (announce null) bleibt es hier, wie es ist.
            description = if (format2) u.description?.take(GroupStateCodec.MAX_DESCRIPTION) else existing?.description,
            announce = u.announce ?: existing?.announce,
            communityId = if (format2) communityOf(u) else existing?.parentId,
            // Format 3; von einer älteren eigenen Version (calls null) bleibt es hier, wie es ist.
            calls = u.calls ?: existing?.let { !it.callsOff },
            members = u.members.filter { it.key.size == 32 }.associate {
                val key = it.key.toHex()
                key to GroupSync.Member(it.name.take(ChatRepository.MAX_NAME), key in admins, key in anonymousKeys, moderator = key in moderatorKeys && key !in admins)
            },
            bans = u.banned.filter { it.key.size == 32 }.associate { it.key.toHex() to it.name.take(ChatRepository.MAX_NAME) },
        )
        val placeholder = existing == null || existing.groupVersion <= 0
        val here = if (placeholder) null else repo.groupSyncState(u.groupId)
        val localVersion = existing?.groupVersion?.coerceAtLeast(0) ?: 0
        val localClocks = ownState?.itemClocks(u.groupId, GroupSync::validItem).orEmpty()
        val remoteClocks = eu.threedns.meshup.devices.ItemMerge.clocksOf(g.clocks, GroupSync::validItem, GroupSync.MAX_CLOCKS)
        val merge = GroupSync.merge(here, localClocks, localVersion, remote, remoteClocks, u.version)
        val m = merge.state
        val version = maxOf(localVersion, u.version)
        val oldMembers = groups.members(u.groupId)
        val (avatarPath, avatarHash) = groupImage(u.groupId, m.avatarHash?.hexToBytes(), u.avatar, existing?.avatarPath, existing?.avatarHash, banner = false)
        val (bannerPath, bannerHash) = groupImage(u.groupId, m.bannerHash?.hexToBytes(), u.banner, existing?.bannerPath, existing?.bannerHash, banner = true)
        val conv = (existing ?: ConversationEntity(id = u.groupId, type = ConversationType.GROUP, createdAt = now, lastActivity = now)).copy(
            title = m.name.ifBlank { Strings.get(R.string.data_group) },
            groupVersion = version,
            active = myKey in m.members,
            peerKey = null,
            inviteSecret = if (m.members[myKey]?.let { it.admin || it.moderator } == true) m.invite ?: existing?.inviteSecret else null,
            avatarPath = avatarPath,
            avatarHash = avatarHash,
            bannerPath = bannerPath,
            bannerHash = bannerHash,
            pinAdminsOnly = m.pinAdminsOnly ?: existing?.pinAdminsOnly ?: false,
            description = m.description?.ifBlank { null },
            announce = m.announce ?: existing?.announce ?: false,
            parentId = m.communityId,
            callsOff = eu.threedns.meshup.groups.GroupCalls.offAfterSync(m.calls, m.announce, existing?.callsOff),
        )
        // In einem Zug (wie applyGroupState): Endete der Prozess zwischen Löschen und Eintragen, stünde die Gruppe ohne Mitglieder
        // da. Und die Zeile des Chats behält, was seit dem Lesen von [existing] nur hier geschah ([withLocalStateOf]) – dazwischen
        // lag das Speichern der Bilder.
        db.withWriteTransaction {
            conversations.upsert(conv.withLocalStateOf(conversations.get(u.groupId)))
            groups.deleteAll(u.groupId)
            groups.upsertAll(m.members.map { (key, member) -> GroupMemberEntity(u.groupId, key, member.name, member.admin, member.anonymous, moderator = member.moderator && !member.admin) })
            groups.deleteBans(u.groupId)
            groups.upsertBans(m.bans.map { (key, name) -> GroupBanEntity(u.groupId, key, name, now) })
        }
        ownState?.setItemClocks(u.groupId, merge.clocks)
        // Signierte Gruppen: Gründer, Zufall und Ernennungen vom eigenen Gerät (ohne Signatur – es ist das eigene Konto).
        val trust = (repo.groupTrust(u.groupId) ?: GroupTrust()).adopt(u.groupId, u.auth, m.members.filterValues { it.admin }.keys)
        repo.saveGroupTrust(u.groupId, if (u.version > localVersion) trust.copy(lastBy = myKey) else trust)
        m.members.forEach { (key, member) -> if (!repo.identities.isMine(key) && !member.anonymous) repo.ensureContact(key, member.name) }
        val joined = g.joined.mapNotNull { OwnSync.normalizeKey(it) }.toSet()
        g.rejected.mapNotNull { OwnSync.normalizeKey(it) }.forEach { rejectedAt[it] = now }
        ownGroupNotes(
            existing.takeUnless { placeholder },
            conv,
            oldMembers,
            m.members.mapValues { it.value.name },
            m.members.filterValues { it.anonymous }.keys,
            m.bans.keys,
            joined,
        )
        if (merge.changed.isNotEmpty()) {
            Log.i(TAG, "Gruppe ${u.groupId.take(8)} von einem anderen eigenen Gerät: ${merge.changed.size} Einträge${if (merge.keptLocal.isNotEmpty()) ", ${merge.keptLocal.size} von hier behalten" else ""}")
        }
        if (GroupSync.needsRebroadcast(local.isPrimary, m, here, localVersion, remote, u.version)) {
            // Mit dem, was inzwischen nur hier geschah (die Hinweise oben sind schon die letzte Nachricht des Chats).
            db.withWriteTransaction { conversations.upsert(conv.copy(groupVersion = maxOf(now, version + 1)).withLocalStateOf(conversations.get(u.groupId))) }
            Log.i(TAG, "Gruppe ${u.groupId.take(8)}: gleichzeitige Admin-Aktionen zusammengeführt – das Hauptgerät schickt den Stand neu")
            repo.broadcastGroup(u.groupId)
        }
        if (!placeholder) {
            val oldKeys = oldMembers.map { it.memberKey }.toSet()
            catchUpNewMembers(u.groupId, (m.members.keys - oldKeys).filter { !repo.identities.isMine(it) }, u.version)
        }
        notifyAdopted(u.groupId, myKey)
    }

    private suspend fun onJoinRejected(senderKey: String, r: Payload.JoinRejected, self: String) {
        if (!GroupInvite.isValidGroupId(r.groupId)) return
        val conv = groupFor(r.groupId, self) ?: return
        if (r.reason == Payload.JoinRejected.NOT_CONFIRMED) {
            onAdmissionDenied(senderKey, conv)
            return
        }
        // Nur gültig, solange wir auf Aufnahme warten — und nur vom Admin aus dem Link.
        if (conv.active || conv.groupVersion != 0L) return
        if (conv.peerKey != null && conv.peerKey != senderKey) return
        val text = Strings.get(
            when (r.reason) {
                Payload.JoinRejected.BANNED -> R.string.data_sys_join_rejected_banned
                Payload.JoinRejected.FULL -> R.string.data_sys_join_rejected_full
                Payload.JoinRejected.NOT_IN_COMMUNITY -> R.string.data_sys_join_rejected_community
                else -> R.string.data_sys_join_rejected_invalid_link
            },
        )
        conversations.upsert(conv.copy(groupVersion = -1))
        repo.addSystemMessage(conv.id, text, senderKey)
        notifier.notifyConversation(conv.id, force = true, fallbackText = text)
        // Aus einer angenommenen Einladung: die Karte „Beitritt angefragt“ ist weg.
        if (self == myKey) runCatching { invites?.joinRejected(conv.id) }
    }

    private suspend fun onDelete(senderKey: String, d: Payload.Delete) {
        val ids = d.ids.take(200)
        val known = messages.getMany(ids).associateBy { it.id }
        val missing = ids.filter { it !in known }
        val own = ids.mapNotNull { known[it] }.filter { it.senderKey == senderKey && !it.outgoing }
        // Moderation (docs/gruppen-moderatoren.md): Admins löschen in MeshUp-Gruppen jede fremde Nachricht für alle, Moderatoren
        // die normaler Mitglieder (und eigene) – geprüft gegen den eigenen Stand. Ältere Versionen nehmen nur eigene an.
        val moderated = ids.mapNotNull { known[it] }.filter { it.senderKey != senderKey && it.kind != MessageKind.SYSTEM && !it.deleted }
            .groupBy { it.conversationId }
            .flatMap { (convId, list) ->
                val conv = conversations.get(convId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return@flatMap emptyList()
                val members = groups.members(convId)
                val deleter = members.firstOrNull { it.memberKey == senderKey } ?: return@flatMap emptyList()
                val privileged = members.filter { it.admin || it.moderator }.map { it.memberKey }.toSet()
                val mine = repo.selfOf(conv)
                list.filter { msg ->
                    val author = if (msg.outgoing) mine else msg.senderKey
                    deleter.admin || (deleter.moderator && GroupStateCodec.isSignedId(convId) && author !in privileged)
                }
            }
        val deleted = own + moderated
        // Mit dem ganzen Inhalt: Foto bzw. Sprachnachricht, Vorschau- und Linkbild, die Datei samt laufender Übertragung.
        repo.applyDeletedByOthers(deleted)
        // Benachrichtigungen, die den Text noch zeigen, still auffrischen oder entfernen – nicht neu klingeln.
        deleted.groupBy { it.conversationId }.forEach { (conv, list) -> notifier.onMessagesDeleted(conv, list.map { it.id }) }
        // Noch vor dem Gruppenstand zurückgehalten: gar nicht erst übernehmen.
        if (missing.isNotEmpty() && !held.isEmpty() && held.remove(senderKey, missing)) saveHeld()
        // Noch gar nicht hier (anderer Weg, später nachgereicht): merken, sonst erschiene sie danach doch noch.
        val early = missing.filter { MESSAGE_ID.matches(it) }
        if (early.isNotEmpty()) {
            changes.addDeleted(senderKey, early, System.currentTimeMillis())
            saveChanges()
        }
    }

    private suspend fun saveChanges() = withContext(Dispatchers.IO) {
        changesWrite.withLock {
            val text = changes.encode()
            runCatching {
                if (text.isEmpty()) {
                    changesFile.delete()
                } else {
                    val tmp = java.io.File(changesFile.path + ".tmp")
                    tmp.writeText(text)
                    tmp.renameTo(changesFile)
                }
            }.onFailure { Log.w(TAG, "Vorgezogene Änderungen nicht gespeichert", it) }
        }
    }

    private val changesWrite = kotlinx.coroutines.sync.Mutex()

    private suspend fun onEdit(senderKey: String, e: Payload.Edit) {
        val m = messages.get(e.id) ?: run {
            // Vor der Nachricht angekommen: merken und anwenden, sobald sie da ist (onMessage) – mit denselben Prüfungen.
            if (MESSAGE_ID.matches(e.id) && e.text.length <= ChatRepository.MAX_TEXT && changes.addEdit(senderKey, e, System.currentTimeMillis())) saveChanges()
            return
        }
        if (m.senderKey != senderKey || m.outgoing || m.deleted) return
        // Text oder Bildunterschrift (Foto, Video, Datei); Versionen vor 2026-12-25 übernehmen sie bei Videos und Dateien nicht.
        if (!ChatRepository.hasEditableText(m)) return
        // Beide Zeitpunkte stammen aus der Uhr des Absenders – das Zeitfenster lässt sich also prüfen.
        if (e.editedAt - m.sentAt > ChatRepository.EDIT_WINDOW_MS + 60_000 || e.editedAt <= m.editedAt) return
        val text = e.text.take(ChatRepository.MAX_TEXT).takeIf { it.isNotBlank() } ?: return
        repo.applyEdit(m, text, e.editedAt, e.mentions)
        // Wie beim Löschen: eine Benachrichtigung, die den alten Text zeigt, still auffrischen – nicht neu klingeln.
        notifier.onMessagesEdited(m.conversationId, listOf(m.id))
    }

    /** Nachgereichte Linkvorschau zu einer Textnachricht desselben Absenders – nur, solange sie noch keine hat. */
    private suspend fun onAddLinkPreview(senderKey: String, p: Payload.AddLinkPreview) {
        val m = messages.get(p.id) ?: return
        if (m.senderKey != senderKey || m.outgoing || m.deleted || m.kind != MessageKind.TEXT || m.linkUrl != null) return
        // Nur zum Link, der wirklich im Text steht.
        if (m.text?.let { firstUrl(it) } != p.link.url) return
        val link = LinkPreviewInfo(
            p.link.url,
            p.link.title?.take(MAX_LINK_TITLE),
            p.link.description?.take(MAX_LINK_DESCRIPTION),
            p.link.image?.takeIf { it.size <= MAX_LINK_IMAGE },
        )
        repo.applyLinkPreview(m.id, link)
    }

    companion object {
        private const val TAG = "Incoming"

        /**
         * „Zuletzt online“ (Kontakte, Kontakte in Netzen) erst ab so viel Unterschied neu schreiben – auf die Minute genau
         * reicht für die Anzeige, und jede Online-Meldung ließe sonst Chatliste und Kontakt-Flows neu laufen.
         */
        const val LAST_SEEN_STEP_MS = 60_000L
        private const val WAVEFORM_MAX = 128
        private const val MAX_VERSION_SKEW_MS = 24 * 3600_000L

        /** Admin-Geräte ziehen den Stand nach einer Moderations-Aktion nach so viel plus zufällig bis zu [MODERATION_REPUBLISH_SPREAD_MS] nach. */
        private const val MODERATION_REPUBLISH_MIN_MS = 3_000L

        /** Rückfrage nach einer Aufnahme durch einen Moderator: an höchstens so viele Admins. */
        private const val MAX_ADMISSION_ASKS = 8
        private const val MODERATION_REPUBLISH_SPREAD_MS = 12_000L

        /** Nachrichten-IDs: UUIDs und Ähnliches — keine Pfadzeichen, nichts Exotisches. */
        private val MESSAGE_ID = Regex("^[A-Za-z0-9-]{1,64}$")
        /** Höchstens so viele Teile je Album (wie die Auswahl beim Senden). */
        private const val MAX_ALBUM = 100

        /** Höchstens so viele Einträge je Zustellweg-Meldung (RouteReports schickt bis zu 200). */
        private const val MAX_ROUTE_ENTRIES = 500

        /** Mehrgeräte Phase 7: höchstens so viele Einträge je Pseudonym-Abgleich. */
        private const val MAX_PSEUDONYM_ITEMS = 200

        /** Bis zu dieser Größe laden Dateien automatisch; größere auf Antippen (Videos streamen). */
        const val AUTO_DOWNLOAD_BYTES = 50L * 1024 * 1024

        /** Längste Reaktion – auch für die eigene ([ChatRepository.react]). */
        internal const val MAX_EMOJI = 16

        /** Endstand einer Umfrage: höchstens so viele Stimmen (Gruppen haben weniger Mitglieder). */
        private const val MAX_POLL_VOTES = 1024

        /** Gemerkte Fähigkeiten verbundener Konten ([helloFeatures]). */
        private const val MAX_HELLO_FEATURES = 4096

        /** Höchstens so viele Emoji im Stand einer Ankündigung (data.Tallies). */
        private const val MAX_TALLY_EMOJI = 64

        /** Endstände von Umfragen, die vor der Umfrage kamen (PendingPollCloses). */
        private const val POLL_CLOSES_FILE = "pending-poll-closes.json"
        private const val CHANGES_FILE = "pending-changes.json"

        /** Gruppennachrichten, die vor ihrem Gruppenstand kamen (PendingGroupMessages). */
        private const val HELD_MESSAGES_FILE = "pending-group-messages.cbor"

        private const val MAX_LINK_TITLE = 200
        private const val MAX_LINK_DESCRIPTION = 300
        private const val MAX_LINK_IMAGE = 64 * 1024
        /** Längste Live-Standort-Freigabe (8 Stunden) plus Spielraum. */
        const val MAX_LIVE_MS = 8 * 3600_000L + 60_000L
        /** Längste Dauer für selbstlöschende Nachrichten (90 Tage). */
        const val MAX_TIMER_MS = 90 * 24 * 3600_000L
    }
}
