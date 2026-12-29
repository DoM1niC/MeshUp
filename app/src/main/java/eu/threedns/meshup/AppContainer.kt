package eu.threedns.meshup

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.audio.AudioSources
import eu.threedns.meshup.audio.AudioTagReader
import eu.threedns.meshup.audio.MusicPlayer
import eu.threedns.meshup.audio.VoiceMediaSession
import eu.threedns.meshup.audio.VoicePlayer
import eu.threedns.meshup.audio.VoiceRecorder
import eu.threedns.meshup.call.CallManager
import eu.threedns.meshup.call.CallPhase
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.data.AppPresence
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Identities
import eu.threedns.meshup.data.IdentityStore
import eu.threedns.meshup.data.IncomingHandler
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.RoomDeviceListStore
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.AwakeStatus
import eu.threedns.meshup.mesh.Grace
import eu.threedns.meshup.mesh.SleepPolicy
import eu.threedns.meshup.mesh.WakeLog
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.InternetState
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.mesh.transport.defaultNetworkChanges
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.push.OfflineCheckJob
import eu.threedns.meshup.push.PushManager
import eu.threedns.meshup.push.WakeAlarm
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import eu.threedns.meshup.desktop.DesktopBridge

/** Gast-Nodes neu planen (Halte- und Wiederholfenster in mesh.GuestNodes). */
private const val GUEST_PLAN_TICK_MS = 30_000L

/** Eigene Nodes erst so lange nach dem Start melden – nicht in den Stau der ersten Sekunden. */
private const val NODES_ANNOUNCE_DELAY_MS = 10_000L

/** Handgemachte Abhängigkeiten — überschaubar genug ohne DI-Framework. */
class AppContainer(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + eu.threedns.meshup.util.BackgroundErrors)

    /** Versiegelt Schlüssel mit dem Android Keystore (auch für die Kontoübertragung). */
    val identityStore = IdentityStore(app)

    /**
     * Konto und dieses Gerät. Auf dem Hauptgerät D0 = A, ein Schlüssel in beiden Rollen wie vor den Mehrgeräten; ein
     * gekoppeltes Zweitgerät hat einen eigenen Geräteschlüssel und kennt A nur öffentlich. Verbindungen, Umschläge,
     * Kurz-ID im Funk, Mesh-Node und Push laufen über [LocalIdentity.device], Kontakte, Chats, Gruppen und Anzeige über
     * das Konto.
     */
    val local: LocalIdentity = identityStore.loadLocal()

    /** Kontoschlüssel samt privatem Teil – nur auf dem Hauptgerät (Backup, Kontoübertragung, Notruf-Bake), sonst null. */
    val identity: KeyPair? = local.account

    /** Das Konto als Hex – Kontakt-ID, Chat-ID, Gruppenmitglied. */
    val myKey: String = local.accountId

    /** Kurz-ID des Kontos für die Anzeige (Einstellungen, eigener QR-Code). */
    val myShortId: String = local.accountShortId

    val db: AppDatabase = AppDatabase.create(app)
    val settings = SettingsRepository(app, appScope)

    /** Proxy für alles Ausgehende ins Internet (net.NetProxy) – je Gerät, vor dem ersten Verbindungsaufbau geladen. */
    val proxy = eu.threedns.meshup.net.ProxySettings(app, appScope)

    /** Mehrgeräte: Namen und „zuletzt aktiv“ der eigenen Geräte (nur hier; die Liste nennt keine Namen). */
    val ownDeviceNotes = eu.threedns.meshup.devices.OwnDeviceNotes(settings)

    /** App-Sperre (Sperrbildschirm in MainActivity). */
    val appLock = eu.threedns.meshup.lock.AppLock(settings.settings, appScope, android.os.SystemClock::elapsedRealtime) {
        eu.threedns.meshup.lock.LockPrompt.deviceSecure(app)
    }
    val media = MediaFiles(app)

    /** App-Shortcuts und Direct Share: die letzten Chats im Launcher und im Teilen-Menü. */
    val shortcuts: eu.threedns.meshup.share.ConversationShortcuts = eu.threedns.meshup.share.ConversationShortcuts(app, db, appScope) { peer: String ->
        val contact: eu.threedns.meshup.data.db.ExtContactEntity? = db.net().extContact(peer)
        if (contact != null) networks.ensureAvatar(contact)
    }
    val notifier: Notifier = Notifier(app, db, settings, shortcuts) { peer: String ->
        val contact: eu.threedns.meshup.data.db.ExtContactEntity? = db.net().extContact(peer)
        if (contact != null) networks.ensureAvatar(contact)
    }

    /** Update in der App aus dem Nightly-Release (prüft selbst beim Start und beim Öffnen). */
    val updater = eu.threedns.meshup.update.AppUpdater(app, settings, appScope)

    /** Verschlüsselte Backups: von Hand und automatisch in einen gewählten Ordner. */
    val backups = eu.threedns.meshup.backup.BackupManager(this)

    /** Gerade geöffneter Chat — dort gibt es keine Benachrichtigung; steht man unten, gilt Neues sofort als gelesen ([liveRead]). */
    val activeConversation = MutableStateFlow<String?>(null)

    /**
     * Wer [activeConversation] gesetzt hat (der offene Chat bzw. Thread, ui.chat.ChatViewModel): Zwischen Chat und seinem Thread
     * (data.Threads) ist es derselbe Chat – nur wer ihn gesetzt hat, nimmt ihn beim Verlassen wieder weg.
     */
    @Volatile
    var activeChatOwner: Any? = null

    val identities = Identities(local, db, identityStore)

    // lateinit mit Absicht: Die Lambdas oben und unten lesen die Felder erst später, sind aber schon vor der Zuweisung da –
    // ein zu früher Zugriff fällt so laut auf statt still null zu liefern (radioRef/sosRef fragen isInitialized).
    @Suppress("UNNECESSARY_LATEINIT")
    private lateinit var engineRef: MeshEngine

    /**
     * Mehrgeräte: Gerätelisten – die eigene (auf dem Hauptgerät D0 = A) veröffentlichen, die der Kontakte prüfen,
     * Geräte ihrem Konto zuordnen. Die Liste fragen Kontakte über die Verbindung an, sie geht aber auch in Umschlägen mit.
     */
    val deviceLists = DeviceLists(
        RoomDeviceListStore(db),
        local,
        if (app.resources.configuration.smallestScreenWidthDp >= 600) DeviceKind.TABLET else DeviceKind.PHONE,
        appScope,
        send = { peer, type, body -> engineRef.sendDevicesFrame(peer, type, body) },
    )

    /**
     * Start: Datenbank öffnen (nach einem Update samt Migrationen), Pseudonyme entsiegeln, Gerätelisten laden und die eigene
     * prüfen – im Hintergrund, während der Hauptthread die übrigen Teile baut. Der Start-Block unten wartet darauf, bevor
     * irgendetwas verbindet oder Listen braucht (siehe dort).
     */
    private val preload = appScope.async(Dispatchers.IO) {
        identities.load()
        deviceLists.load()
        deviceLists.ensureOwn()
    }
    val outbox = Outbox(db, local.device, settings, media, deviceLists) { engineRef }
    val compressor = MediaCompressor(app)
    val mediaExport = MediaExport(app)

    /** Videos umwandeln und große Dateien vorbereiten: Vordergrunddienst mit Fortschritt und „Abbrechen“. */
    val mediaPrep = eu.threedns.meshup.files.MediaPreparation(app, appScope, settings, db)
    @Suppress("UNNECESSARY_LATEINIT")
    private lateinit var transfersRef: FileTransfers
    @Suppress("UNNECESSARY_LATEINIT")
    private lateinit var radioRef: eu.threedns.meshup.radio.RadioManager
    @Suppress("UNNECESSARY_LATEINIT")
    private lateinit var sosRef: eu.threedns.meshup.sos.SosManager
    val repository = ChatRepository(db, identities, settings, media, outbox, compressor, mediaExport, mediaPrep) { transfersRef }

    /** Mitlesen im offenen Chat: Neues gilt gleich als gelesen und wird gebündelt bestätigt (wie bei WhatsApp). */
    val liveRead = eu.threedns.meshup.data.LiveRead(
        activeConversation,
        interactive = { app.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false },
        scope = appScope,
    ) { chat, timeline -> repository.markRead(chat, timeline = timeline) }.also { live ->
        // Verpasster Anruf, während man den Chat unten vor sich hat: gleich gelesen wie eine Nachricht, die man mitliest.
        repository.onUnreadCall = { chat -> if (live.arrival(chat) == eu.threedns.meshup.data.LiveRead.Arrival.READ) live.readSoon(chat) }
    }

    /** Linkvorschauen, die beim Senden noch nicht fertig waren, hinterher nachreichen. */
    private val latePreviews = eu.threedns.meshup.data.LatePreviews(repository, settings, appScope)

    /** App geöffnet? Daraus wird „online“ bei anderen. */
    val presence = AppPresence(settings, appScope)
    /** Status (Stories) von mir und meinen Kontakten. */
    val stories = StoryRepository(db, settings, identities, outbox, media, compressor, mediaPrep) { transfersRef }

    /** Feed (docs/feeds.md): eigene Beiträge und die derer, denen ich folge. */
    val feeds = eu.threedns.meshup.data.FeedRepository(
        db, settings, identities, outbox, media, appScope, compressor, mediaPrep, { transfersRef },
        ownList = { deviceLists.own?.signed },
        isRevokedDevice = { deviceLists.isRevokedDevice(it) },
        notify = { kind, actor, name, postAuthor, postId, text, others, itemId ->
            // Auch an verbundene Computer (Stufe 63, DesktopFeeds.NOTICE) – unabhängig davon, ob das Handy selbst benachrichtigt.
            desktop.feedNotice(kind, actor, name, postAuthor, postId, text, others, itemId)
            notifier.notifyFeed(kind, actor, name, postAuthor, postId, text, others, itemId)
        },
    )

    /**
     * Mehrgeräte Phase 4: Zustand der eigenen Geräte abgleichen – Lesestand und Benachrichtigungen, Kontakte, Chats,
     * Konto-Einstellungen, Profil, Status, Anrufliste, Häkchen. Ohne weitere eigene Geräte schickt es nichts.
     */
    val ownState = eu.threedns.meshup.data.OwnState(db, repository, stories, settings, media, outbox, notifier, deviceLists, appScope)

    /** Chats sperren (gleicht sich mit den eigenen Handys ab) und eigener Hintergrund je Chat (nur auf diesem Gerät). */
    val chatLocks = eu.threedns.meshup.data.ChatLocks(app, db, notifier, appScope) { ownState }
    val chatWallpapers = eu.threedns.meshup.data.ChatWallpapers(app, db, appScope)

    /**
     * Mehrgeräte Phase 7: anonyme Gruppen auf allen eigenen Geräten – ein Pseudonym geht nur über eine direkte Verbindung an
     * die anderen eigenen Geräte ([pseudonymDevices]); danach reichen sie einander weiter, was an P ging ([pseudonymFanout]).
     */
    val pseudonymFanout = eu.threedns.meshup.data.PseudonymFanout(db, identities, outbox, deviceLists, media.stateFile("pseudonym-outbox"), appScope)
    val pseudonymDevices = eu.threedns.meshup.data.PseudonymDevices(db, identities, repository, media, deviceLists, pseudonymFanout, { engineRef }, appScope)
    private val incoming = IncomingHandler(
        db, repository, settings, media, outbox, notifier, activeConversation, liveRead, { transfersRef }, presence, stories,
        radioHeard = { id -> ::radioRef.isInitialized && radioRef.heardLive(id) },
        sos = { if (::sosRef.isInitialized) sosRef else null },
        devices = deviceLists,
        ownState = ownState,
        // Mehrgeräte Phase 7: Beitrittsanfragen auf einem Zweitgerät mit kurzer Wartezeit entscheiden.
        scope = appScope,
        pseudonymDevices = pseudonymDevices,
        pseudonymFanout = pseudonymFanout,
    )

    /** Konten blockierter Kontakte: Ihre Geräte weist die Engine ab, Tunnel zu ihnen fragt die App nicht an. */
    private val blockedAccounts: StateFlow<Set<String>> = db.contacts().observeBlockedKeys()
        .map { it.toSet() }
        .distinctUntilChanged()
        .stateIn(appScope, SharingStarted.Eagerly, emptySet())

    val engine: MeshEngine = MeshEngine(
        local.device,
        db,
        incoming,
        transportEnabled = { kind ->
            val s = settings.settings.value
            when (kind) {
                TransportKind.BLUETOOTH -> s.bluetoothEnabled
                TransportKind.RELAY -> s.meshNodesEnabled
                else -> s.lanEnabled
            }
        },
        // Mehrgeräte: Tippen, Online-Status und verbundene Geräte gelten je Konto.
        accountOf = { deviceLists.accountOf(it) },
    ).also {
        engineRef = it
        it.devices = deviceLists
        it.refusing = { key ->
            val blocked = blockedAccounts.value
            blocked.isNotEmpty() && (key in blocked || deviceLists.accountOf(key) in blocked)
        }
    }

    val transfers = FileTransfers(app, db, engine).also {
        transfersRef = it
        // Über Mobilfunk nur, was die Einstellung erlaubt (Fotos und Sprachnachrichten), im WLAN alles bis zur Größengrenze.
        it.autoAllowed = { offer ->
            val kind = eu.threedns.meshup.files.AutoDownload.kindOf(offer)
            eu.threedns.meshup.files.AutoDownload.allowed(kind, eu.threedns.meshup.files.AutoDownload.metered(app), settings.settings.value.mobileAutoDownload)
        }
    }

    /** Sticker auf diesem Gerät: Favoriten, eigene Pakete, zuletzt benutzt (data.StickerStore). */
    val stickers = eu.threedns.meshup.data.StickerStore(app, db, repository, { transfers }, appScope)

    /** Pakete und Favoriten auf allen eigenen Handys (data.StickerSync); ohne weitere eigene Geräte schickt es nichts. */
    val stickerSync = eu.threedns.meshup.data.StickerSync(db, stickers, outbox, deviceLists, appScope).also {
        stickers.sync = it
        incoming.stickerSync = it
    }

    /** Eigene Listen der Chatliste (data.ChatLists) – auf allen eigenen Handys und am Computer gleich. */
    val chatLists = eu.threedns.meshup.data.ChatLists(db, outbox, deviceLists, settings).also { incoming.chatLists = it }

    init {
        incoming.feeds = feeds
    }

    /** MeshUp-Communitys ohne Server (docs/communities-meshup.md) – Ankündigungsgruppe, Gruppen, Einladen, Mehrgeräte. */
    val meshCommunities = eu.threedns.meshup.data.MeshCommunities(db, repository, outbox, media, settings).also {
        incoming.communities = it
        repository.communities = it
    }

    /**
     * Netze über eine Bridge (Plan „MeshUp-Bridges“): Kopplung, Logins, Netz-Chats. Unauffällig – ohne gekoppelte Bridge
     * zeigt die App davon nichts.
     */
    val networks = eu.threedns.meshup.networks.Networks(db, repository, outbox, notifier, settings, { engineRef }, liveRead, appScope, media, { transfers }, stories)
        // Status in beide Richtungen über eine Bridge (P6): eigene auch ins Netz, „gesehen“ für die von dort.
        .also { stories.net = it }

    /**
     * Einladungen zu Communitys als Anfrage (docs/communities-meshup.md „Einladungen“): MeshUp-Einladungen und – über die Bridge
     * (Bridge-Link 1.27) – Einladungen in Matrix-Spaces, oben im Reiter „Communitys“, als Benachrichtigung und am Computer.
     */
    val communityInvites = eu.threedns.meshup.data.CommunityInvites(db, repository, outbox, media, settings, meshCommunities, notifier).also {
        incoming.invites = it
        meshCommunities.invites = it
        networks.invites = it
        it.netAnswer = { row, accept -> networks.answerSpaceInvite(row, accept) }
    }

    /** Dienste auf eigenen Servern (Einstellungen → Erweitert): 3DNS Music und KI-Assistent – je Gerät, Token versiegelt. */
    val integrations = eu.threedns.meshup.integrations.IntegrationSettings(app, appScope, identityStore)

    /** Sprachnachrichten als Text, vom selben Server: auf Antippen und für den Assistenten. */
    val transcripts = eu.threedns.meshup.integrations.Transcripts(media, integrations.assistant, appScope)

    /** KI-Assistent: antwortet in den Chats, in denen ihn der Nutzer eingeschaltet hat. */
    val assistant = eu.threedns.meshup.integrations.Assistant(
        db, integrations.assistant, settings, repository, networks, { engineRef }, { local.isPrimary }, identities::isMine, transcripts, { transfers.startDownload(it) }, appScope,
    )

    /** Kontaktliste des Netzes für „Senden an …“ und „Weiterleiten“ (zwischengespeichert). */
    val netContactBook = eu.threedns.meshup.networks.NetContactBook(networks, appScope)

    /** Nachrichten über das Teilen-Menü von Android an andere Apps. */
    val shareOut by lazy { eu.threedns.meshup.share.ShareOut(app, db) { transfers } }

    /** An MeshUp Geteiltes (Text, Fotos, Videos, Dateien) bis zum Senden. */
    val shareInbox = eu.threedns.meshup.share.ShareInbox(app, appScope)

    /** Hinweise beim Teilen und Weiterleiten – im Hintergrund als stille Benachrichtigung statt eines verworfenen Toasts. */
    val shareHints by lazy { eu.threedns.meshup.share.ShareHints(app) }

    /** Teilen an mehrere Chats auf einmal – läuft im Hintergrund weiter. */
    val shareSender by lazy { eu.threedns.meshup.share.ShareSender(app, repository, settings, shareInbox, mediaPrep, appScope, shareHints) }

    /** Startbildschirm-Widgets: Daten als Flow, gedrosselt aktualisiert bei jeder Änderung (nur, wenn es Widgets gibt). */
    val widgets = eu.threedns.meshup.widget.WidgetSource(app, db, stories, settings, appScope, repository.sharedChatList)

    /** Räumt einmal am Tag verwaiste Dateien und alte entschlüsselte Kopien auf. */
    val janitor = eu.threedns.meshup.data.StorageJanitor(app, db) { transfers }

    /** „Chat exportieren“ (Text bzw. ZIP mit Medien, im Hintergrund unter der Benachrichtigung des Vorbereitens). */
    val chatExporter by lazy { eu.threedns.meshup.export.ChatExporter(app, db, identities, settings, { transfers }, mediaPrep, appScope) }

    /** „Speicher verwalten“: Medien je Chat, Löschen nur auf diesem Gerät, Zwischenspeicher. */
    val storageUsage by lazy {
        eu.threedns.meshup.storage.StorageUsage(
            app,
            db,
            { transfers },
            appScope,
            eu.threedns.meshup.storage.StorageCaches(app, db, { chatExporter }) { mediaPrep.busy },
            { feeds },
        )
    }

    val tcp = TcpTransport(app, engine) { settings.settings.value.manualPeers }
    val ble = BleTransport(app, engine)

    /**
     * Mesh-Nodes: Kontakte über das Internet erreichen, wenn WLAN und Bluetooth nicht reichen. Beobachtet werden die
     * Konten der Kontakte, alle ihre Geräte und die eigenen anderen Geräte (Mehrgeräte) – Tunnel gehen je Gerät.
     */
    val relay = RelayTransport(
        local.device,
        engine,
        nodes = { settings.settings.value.meshNodes.toList() },
        watchKeys = combine(db.contacts().observeRelayWatch(), db.deviceLists().observeAllDevices()) { accounts, devices ->
            eu.threedns.meshup.devices.DeviceRouting.watchKeys(accounts.toSet(), devices, local.accountId, local.deviceId) { key ->
                identities.isMine(key) && !local.isOwnKey(key)
            }
        }.distinctUntilChanged(),
        // Ohne Status-Umschläge: an viele Kontakte zugleich würden sie das Anfragelimit des Nodes
        // aufbrauchen. Kontakte sind beobachtet und bekommen ihren Status, sobald beide am Node sind.
        // Bloße Bestätigungen zählen mit: Für sie weckt niemand, aber sind beide am Node, gehen sie mit.
        wanted = db.envelopes().observePendingDevices().map { rows -> rows.mapTo(HashSet()) { it.device } }.distinctUntilChanged(),
        networkChanges = defaultNetworkChanges(app),
    )

    /**
     * Mehrgeräte Phase 5b: Was gerade zwischen den eigenen Geräten läuft (Koppeln, Fotos nachladen, Lückenfüller) – solange
     * etwas läuft, hält der Vordergrunddienst die App im Hintergrund wach.
     */
    val syncWork = eu.threedns.meshup.devices.DeviceSyncWork { eu.threedns.meshup.devices.DeviceSyncService.start(app) }

    /**
     * Mehrgeräte: ein neues Gerät mit diesem Konto koppeln (Hauptgerät) bzw. dieses Gerät mit einem bestehenden Konto
     * verknüpfen (Einrichtung); dazu Abmelden eines Zweitgeräts.
     */
    val pairing = eu.threedns.meshup.devices.PairingManager(this)

    /**
     * Mehrgeräte Phase 5b: Lückenfüller – bei jeder Verbindung zu einem anderen eigenen Gerät vergleichen beide je Chat und Tag,
     * was fehlt, und holen es nach (direkt vollständig, über den Mesh-Node nur Text), dazu Kontakte, Chats und Einstellungen.
     */
    val gaps = eu.threedns.meshup.devices.GapManager(this) { device, own -> incoming.applyOwn(device, own) }.also { engine.gaps = it }

    /**
     * Mehrgeräte Phase 8: Hauptgerät übertragen, übernehmen (aus dem Backup) und ersetzt werden – samt Rollenwechsel beim
     * ersten Start danach.
     */
    val handover = eu.threedns.meshup.devices.HandoverManager(this)

    /**
     * Konto umziehen: das ganze Konto per WLAN, Hotspot oder Bluetooth auf ein neues Handy; das alte setzt sich danach
     * zurück (devices.MoveProtocol).
     */
    val move = eu.threedns.meshup.devices.MoveManager(this)

    /** Mehrgeräte: geänderte eigene Geräteliste sofort an Kontakte, Gruppenmitglieder und eigene Geräte. */
    private val deviceListDistribution = eu.threedns.meshup.devices.DeviceListDistribution(deviceLists, db, outbox, { engineRef }, appScope)

    /** Freiwilliges Verzeichnis der Mesh-Nodes: über Telefonnummer/E-Mail finden und gefunden werden. */
    val discovery = eu.threedns.meshup.discovery.Discovery(app, settings, relay, repository, appScope, mayRegister = local.isPrimary)

    /** Wecken per Push (UnifiedPush/ntfy, sonst FCM) – unabhängig vom Dauer-Dienst („Dauerhaft verbunden“). */
    val push = PushManager(app, settings, db, engine, appScope)

    /**
     * Postfach auf dem Mesh-Node: Umschläge an nicht erreichbare Kontakte beim Node ihres Geräts ablegen, die eigenen beim eigenen
     * abholen (mesh.Mailbox, meshup_node/internal/mailbox).
     */
    /**
     * Sammel-Ablage (docs/plan-sender-keys.md Etappe 1): Inhalte an mehrere Geräte einmal verschlüsselt im Speicher – die Mailbox legt
     * sie für nicht verbundene Geräte gesammelt ab (mbox-fan).
     */
    private val fans = eu.threedns.meshup.mesh.FanStore()

    val mailbox = eu.threedns.meshup.mesh.Mailbox(
        engine,
        relay,
        db,
        settings,
        repository.peerNodes,
        app.getSharedPreferences(eu.threedns.meshup.mesh.Mailbox.PREFS, android.content.Context.MODE_PRIVATE),
        appScope,
        fans = fans,
        sealShared = { ref -> outbox.sealShared(ref) },
    )

    /** „Zuletzt online“ beim Schließen in die Postfächer der Kontakte der letzten Einzelchats (data.SeenNotes). */
    val seenNotes = eu.threedns.meshup.data.SeenNotes(
        db,
        outbox,
        settings,
        identities,
        deviceLists,
        repository.peerNodes,
        presence,
        app.getSharedPreferences(eu.threedns.meshup.data.SeenNotes.PREFS, android.content.Context.MODE_PRIVATE),
        appScope,
    )

    init {
        // Kontakte mit anderen Mesh-Nodes: bei Bedarf als Gast an einen von ihren (mesh.GuestNodes).
        relay.setGuests(guestNodePlan())
    }

    /**
     * Wofür die App als Gast an fremde Mesh-Nodes geht (mesh.GuestNodes): Gegenüber im Anruf, im offenen Chat, mit wartenden
     * Nachrichten bzw. frisch geweckt, mit denen sie keinen eigenen Node teilt. Die Nodes eines Geräts sind seine eigenen,
     * sonst die seines Kontos. Alle [GUEST_PLAN_TICK_MS] neu, damit Halte- und Wiederholfenster auch ohne Ereignis enden.
     */
    private fun guestNodePlan(): kotlinx.coroutines.flow.Flow<Map<String, Set<String>>> {
        val ticker = kotlinx.coroutines.flow.flow {
            while (true) {
                emit(Unit)
                delay(GUEST_PLAN_TICK_MS)
            }
        }
        val prefs = settings.settings.map { s -> (s.meshNodesEnabled && s.contactNodes) to eu.threedns.meshup.mesh.NodeHints.clean(s.meshNodes).toSet() }
            .distinctUntilChanged()
        val presence = combine(engine.peers, engine.callPeers, activeConversation) { peers, calls, open ->
            Triple(peers.mapTo(HashSet()) { it.key }, calls, open)
        }
        val timing = combine(push.wakes, relay.guestDown, ticker) { wakes, down, _ -> wakes to down }
        return combine(prefs, db.envelopes().observePendingDevices(), repository.peerNodes.observe(), presence, timing) { (enabled, own), pending, hints, (linked, calls, open), (wakes, down) ->
            if (!enabled) return@combine emptyMap()
            val focus = open?.takeIf { eu.threedns.meshup.networks.NetIds.isKey(it) }?.let { setOf(it) }.orEmpty()
            val inputs = eu.threedns.meshup.mesh.GuestNodes.Inputs(
                own = own,
                calls = calls,
                focus = focus,
                // Für Blockierte nicht als Gast an ihren Node (Tunnel zu ihnen fragt die App ohnehin nicht an).
                pending = pending.filterNot { engine.refuses(it.device) }.associate { it.device to it.latest },
                woken = wakes,
                linked = linked,
                down = down,
                now = System.currentTimeMillis(),
            )
            eu.threedns.meshup.mesh.GuestNodes.plan(inputs) { key -> hints[key] ?: hints[deviceLists.accountOf(key)].orEmpty() }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    /** Akku-Optimierung: Stand, direkte Anfrage, Nachfrage beim Öffnen, wenn die Ausnahme wieder weg ist. */
    val battery = eu.threedns.meshup.mesh.BatteryOptimization(app, settings, push, appScope)

    /** Internet (von Android geprüft) auf dem Standardnetz – ohne darf die Engine im Push-Modus nicht schlafen. */
    val internet = InternetState(app)

    /** Immer nur eine Tonquelle: Sprachnachrichten, Musik und Videos halten sich gegenseitig an. */
    val audioSources = AudioSources()
    val voicePlayer = VoicePlayer(app)

    /** Nachrichten vorlesen, gesprochen vom Server des KI-Assistenten. */
    val readAloud by lazy { eu.threedns.meshup.integrations.ReadAloud(app, integrations.assistant, audioSources, appScope) }

    /** Titel, Interpret und Cover von Tondateien – aus der Datei gelesen, nur im Speicher gemerkt. */
    val audioTags = AudioTagReader(transfers)

    /** Was Chatliste, Benachrichtigung und Zitat aus Dateien lesen („🎵 Titel – Interpret“, Namen aus einer .vcf). */
    val fileDetails = eu.threedns.meshup.data.FileDetails(audioTags) { transfers }.also { notifier.fileDetails = it }

    /** Musik und andere Tondateien aus Datei-Nachrichten (ExoPlayer, auch während sie noch laden). */
    val musicPlayer = MusicPlayer(app, transfers, audioSources)
    val voiceSession = VoiceMediaSession(app, voicePlayer, musicPlayer, audioTags, repository, settings)
    val voiceRecorder by lazy { VoiceRecorder(app, media) }
    /**
     * Anrufe. Mehrgeräte: Es klingelt auf allen passenden Geräten eines Kontos, Signale von Zweitgeräten gelten für ihr
     * Konto; die gespeicherten Fähigkeiten der Kontakte sagen, wer Mehrgeräte-Anrufe versteht.
     */
    val calls = CallManager(
        eu.threedns.meshup.call.MeshCallNet(
            engine,
            deviceLists,
            push,
            db.contacts().observeAll().map { list -> list.associate { it.key to it.features } },
            appScope,
            // Anrufe über eine Bridge (Stufe 3): B ist die Gegenstelle; Tunnel zu B sofort anfragen.
            bridges = networks::isBridge,
            callMedia = networks::supportsCallMedia,
            tunnel = relay::connectTo,
        ),
        eu.threedns.meshup.call.RepoCallDirectory(repository, settings, outbox, db.net(), networks),
        eu.threedns.meshup.call.AndroidCallPlatform(app, notifier, voicePlayer),
    ).also { calls ->
        // Ein automatisches Update beendet den Prozess: nie mitten in einem Anruf – und nie, solange ein eigener Notruf oder
        // ein Live-Standort läuft (beide Dienste starten erst beim nächsten Öffnen der App wieder, die Empfänger sähen so lange
        // nichts mehr) oder Dateien bzw. Videos vorbereitet, geladen oder geliefert werden.
        updater.installBlocked = {
            calls.state.value != null ||
                eu.threedns.meshup.sos.SosService.running ||
                eu.threedns.meshup.location.LiveLocationService.running ||
                mediaPrep.busy ||
                transfers.busy ||
                // Musik bzw. eine Sprachnachricht läuft (auch bei ausgeschaltetem Bildschirm): nicht mitten im Stück beenden.
                voicePlayer.state.value.playing ||
                musicPlayer.state.value.playing
        }
    }

    /** Geplante Nachrichten (Senden zum Zeitpunkt per AlarmManager). */
    val scheduler = eu.threedns.meshup.data.ScheduledMessages(app, db, repository, appScope).also {
        // Geplante Feed-Beiträge hängen am selben Wecker (data.ScheduledExtra).
        feeds.planner = it
    }

    /** Ende eigener Umfragen: Endstand zum Ende der Laufzeit (Wecker wie bei den geplanten Nachrichten). */
    val pollEnds = eu.threedns.meshup.data.PollEnds(app, db, repository, appScope)

    /** Funkgerät (Push-to-Talk) in Chats. */
    val radio = eu.threedns.meshup.radio.RadioManager(app, engine, repository, settings, notifier, calls, media, activeConversation)
        .also { radioRef = it }

    /** Notruf (SOS): an Notfallkontakte und – mit Erlaubnis – an alle Geräte in der Nähe. */
    val sosNotifications = eu.threedns.meshup.sos.SosNotifications(app, notifier)
    // Die Bake signiert das Konto; ein Zweitgerät hat A nicht privat und signiert mit seinem Geräteschlüssel – Kontakte
    // ordnen es über die geprüfte Geräteliste dem Konto zu (Phase 8, siehe SosManager).
    val sos = eu.threedns.meshup.sos.SosManager(
        app, local.account ?: local.device, engine, db, repository, outbox, settings, sosNotifications,
        accountOf = { deviceLists.accountOf(it) },
        ownAccount = local.accountId,
    ).also { sosRef = it }

    /** Warum eigene Nachrichten noch unterwegs sind (Uhr an der Nachricht, Nachrichteninfo, „In der Nähe“). */
    val delivery = eu.threedns.meshup.delivery.PendingDeliveries(internet, db, engine, deviceLists, push, relay, settings)
    val desktop: DesktopBridge = DesktopBridge(app, local.device, myKey, settings, repository, db, engine, myShortId, transfers, stories, calls, scheduler, sos, notifier, delivery, relay, netContactBook, stickers, chatLists, feeds, integrations, transcripts, assistant, local.isPrimary)
    val controller = MeshController(this)

    init {
        // Pseudonyme vor dem ersten Verbindungsaufbau kennen, sonst würden an sie
        // adressierte Umschläge als fremde weitergeleitet statt geöffnet.
        identities.onIdentity = { engine.addIdentity(it) }
        repository.onSentWithoutPreview = latePreviews::add
        repository.onMessagesDeleted = { conv, ids -> appScope.launch { notifier.onMessagesDeleted(conv, ids) } }
        stories.onSettled = { id -> runCatching { notifier.cancelStoryMention(id) } }
        repository.onChatMuted = { conv -> appScope.launch { runCatching { notifier.onChatMuted(conv) } } }
        // Mehrgeräte Phase 4: Änderungen an Kontakten, Chats, Lesestand und Profil auch an die anderen eigenen Geräte.
        repository.ownState = ownState
        ownState.start()
        stickerSync.start()
        // Mehrgeräte Phase 7: anonyme Gruppen auf allen eigenen Geräten.
        repository.pseudonyms = pseudonymFanout
        // Signierte Gruppenstände: Zweitgeräte signieren mit Geräteschlüssel und eigener Liste, widerrufene Geräte zählen nicht.
        repository.devices = deviceLists
        // Netze über eine Bridge: Eingang (Net*-Payloads, NET_SIGNAL) und Ausgang (Netz-Chats).
        incoming.networks = networks
        repository.networks = networks
        engine.netSignals = networks
        engine.pseudonyms = pseudonymDevices
        // Phase 8: neuere eigene Listen, die nicht dieses Gerät signiert hat (übertragen, übernommen, ersetzt).
        deviceLists.ownListGuard = handover::guard
        // Quittungs-Stand je Gegenstelle über Neustarts hinweg (MeshEngine.doneSyncFile) – vor dem ersten Verbinden.
        engine.doneSyncFile = media.stateFile("done-sync")
        // Tarnabruf über den Mesh-Node: im Mobilfunk nur Kleines (mesh.CoverRules).
        engine.metered = { eu.threedns.meshup.files.AutoDownload.metered(app) }
        val handoverChanged = runBlocking {
            // Pseudonyme und Gerätelisten (preload, im Hintergrund begonnen) vor dem ersten Verbindungsaufbau: Geräte zuordnen
            // können, das Hello nennt die eigene Liste, an Pseudonyme adressierte Umschläge werden geöffnet statt
            // weitergeleitet. Meist ist das längst fertig; erst danach geht es hier weiter (Engine, Transporte, Dienste).
            preload.await()
            // Was vor dem Setzen von onIdentity geladen wurde, der Engine nachmelden (doppelt schadet nicht).
            identities.loadedKeys().forEach { engine.addIdentity(it) }
            // Erster Start nach dem Koppeln: neue Liste mit diesem Gerät und die Konto-Einstellungen des Hauptgeräts.
            eu.threedns.meshup.devices.PairingArchive.applyPending(this@AppContainer, ownDeviceNotes)
            // Erster Start nach einem Wechsel des Hauptgeräts bzw. dem Wiederherstellen eines Backups des Hauptgeräts.
            runCatching { handover.applyAtStart() }.onFailure { Log.e("MeshUp", "Wechsel des Hauptgeräts nicht übernommen", it) }.getOrDefault(false)
        }
        engine.pairing = pairing
        pseudonymDevices.start()
        pseudonymFanout.start()
        deviceLists.onOwnListChanged = deviceListDistribution::publish
        // Neue eigene Liste nach einem Wechsel des Hauptgeräts: gleich an Kontakte und die eigenen Geräte.
        if (handoverChanged) deviceLists.own?.let { deviceListDistribution.publish(it, emptySet()) }
        // Neue Liste: verbundene Geräte unter ihrem Konto zeigen.
        deviceLists.onListsChanged = { engine.refreshAccounts() }
        if (!local.isPrimary) appScope.launch { runCatching { shareDevicePush() }.onFailure { Log.w("MeshUp", "Push-Adresse dieses Geräts", it) } }
        // Verknüpfte Geräte: „zuletzt aktiv“ der eigenen Geräte, solange sie verbunden sind.
        appScope.launch {
            engine.peers.collect { peers ->
                peers.filter { it.key != local.deviceId && deviceLists.isOwnDevice(it.key) }
                    .forEach { ownDeviceNotes.touch(it.key, System.currentTimeMillis()) }
            }
        }
        engine.registerTransport(tcp)
        engine.registerTransport(ble)
        engine.registerTransport(relay)
        discovery.start()
        desktop.start()
        // Ein Computer hat sich verbunden: im Hintergrund wach bleiben, solange er da ist.
        appScope.launch(Dispatchers.Main) {
            desktop.connected.map { it.isNotEmpty() }.distinctUntilChanged().collect { if (it) controller.onDesktopConnected() }
        }
        push.onWake = { controller.onPushWake() }
        push.start()
        controller.start()
        // Postfach: Häkchen nach dem Ablegen, Hinweise samt Token in Profil und Node-Hinweis, Quittungen aus dem Zustellweg.
        mailbox.onDeposited = { id, hops -> incoming.onEnvelopeDeposited(id, hops) }
        mailbox.onHintsChanged = {
            val s = settings.settings.value
            repository.announceNodes(eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes))
        }
        outbox.mailboxHints = { contact -> mailbox.hintsFor(contact) }
        // Sammel-Ablage: Outbox merkt sich gemeinsame Inhalte, die Engine schickt eben Abgelegtes nicht noch über einen Tunnel.
        outbox.fans = fans
        engine.deferRemote = { id -> fans.recentlyFanned(id) }
        repository.hintedAdmins = { mailbox.hintedAdmins() }
        repository.markHinted = { keys -> mailbox.markHinted(keys) }
        incoming.mailboxAcks = { acks -> engine.confirmAcks(acks) }
        mailbox.start()
        assistant.start()
        // Push ohne „Dauerhaft verbunden“ verteilt jetzt auch die Adresse: einmal das Profil neu, damit Kontakte sie bekommen.
        appScope.launch { runCatching { settings.migratePushWithoutBackground() }.onFailure { Log.w("MeshUp", "Push ohne Hintergrund", it) } }
        appScope.launch {
            settings.settings
                .map { listOf(it.lanEnabled, it.bluetoothEnabled, it.relayEnabled, it.meshNodesEnabled) }
                .distinctUntilChanged()
                .drop(1)
                .collect { engine.applyTransportSettings() }
        }
        appScope.launch {
            settings.settings.map { it.meshNodes }.distinctUntilChanged().drop(1)
                .collect { engine.restartTransport(TransportKind.RELAY) }
        }
        // Proxy an, aus oder anders: Verbindungen zu den Nodes und die Tunnel darüber neu – nichts läuft am neuen Weg vorbei weiter.
        appScope.launch {
            eu.threedns.meshup.net.NetProxy.config.drop(1).collect {
                engine.restartTransport(TransportKind.RELAY)
                engine.disconnectKind(TransportKind.RELAY)
                // Ebenso zu festen Adressen: Eine vor dem Einschalten aufgebaute ginge sonst weiter direkt ins Internet.
                engine.disconnectKind(TransportKind.DIRECT)
            }
        }
        // Eigene Mesh-Nodes geändert (oder nach dem Update noch nie gemeldet): den Kontakten einen kleinen Hinweis schicken,
        // damit sie uns auch über die neuen erreichen (mesh.NodeHints). Nicht in den Start-Stau, und Neueres überholt Älteres.
        appScope.launch {
            settings.settings.map { eu.threedns.meshup.mesh.NodeHints.advertised(it.meshNodesEnabled, it.meshNodes) to it.nodesAnnounced }
                .distinctUntilChanged()
                .collectLatest { (nodes, announced) ->
                    val text = eu.threedns.meshup.mesh.NodeHints.encode(nodes)
                    if (text == announced) return@collectLatest
                    delay(NODES_ANNOUNCE_DELAY_MS)
                    runCatching { repository.announceNodes(nodes) }
                        .onSuccess { settings.setNodesAnnounced(text) }
                        .onFailure { Log.w("MeshUp", "Eigene Nodes melden", it) }
                }
        }
        voicePlayer.onStarted = { id -> appScope.launch { repository.markPlayed(id) } }
        watchSoundSources()
        // Datenschutz geändert: verbundene Geräte sehen das sofort, nicht erst beim nächsten Verbinden.
        appScope.launch {
            settings.settings
                .map { it.lastSeenVisibility to it.onlineVisibility }
                .distinctUntilChanged()
                .drop(1)
                .collect { engine.broadcastPresence() }
        }
        appScope.launch {
            settings.settings
                .map { it.profilePhotoVisibility to it.aboutVisibility }
                .distinctUntilChanged()
                .drop(1)
                .collect { runCatching { repository.onProfilePrivacyChanged() }.onFailure { Log.w("MeshUp", "Profil nach Datenschutz-Änderung", it) } }
        }
        appScope.launch { stories.shareWithNewContacts() }
        // Mehrgeräte: Laufende Status aus den Netzen (WhatsApp …) schickt das Gateway einem eigenen Gerät erst ab seiner
        // Kopplung – das Hauptgerät reicht jedem einmal nach, was gerade läuft (auch Geräten, die schon gekoppelt sind).
        if (local.isPrimary) {
            appScope.launch {
                delay(MAINTENANCE_DELAY_MS)
                deviceLists.observe(local.accountId)
                    .map { list -> list.filter { !it.desktop && it.key != local.deviceId }.map { it.key }.toSet() }
                    .distinctUntilChanged()
                    .collect { devices -> devices.forEach { handOverNetStories(it) } }
            }
        }
        // Feed: gespeicherten Kontakten von selbst folgen (Einstellung „Kontakten automatisch folgen“).
        appScope.launch { runCatching { feeds.autoFollow() }.onFailure { Log.w("MeshUp", "Automatisch folgen", it) } }
        // Blockieren und Freigeben – hier, am Computer oder auf einem anderen eigenen Gerät: Wer blockiert ist, sieht weder
        // Profilbild noch Info, Online-Status oder laufende Status (ChatRepository.onBlockChanged). Der erste Stand gilt als bekannt.
        appScope.launch {
            var known: Set<String>? = null
            db.contacts().observeBlockedKeys().map { it.toSet() }.distinctUntilChanged().collect { now ->
                val before = known
                known = now
                if (before == null) return@collect
                for (key in now - before) {
                    runCatching { repository.onBlockChanged(key, blocked = true) }.onFailure { Log.w("MeshUp", "Blockieren", it) }
                    runCatching { notifier.onContactBlocked(key) }
                    if (local.isPrimary) runCatching { stories.withdrawFrom(key) }.onFailure { Log.w("MeshUp", "Status zurückziehen", it) }
                    runCatching { feeds.onBlocked(key) }.onFailure { Log.w("MeshUp", "Feed nach dem Blockieren", it) }
                }
                for (key in before - now) runCatching { repository.onBlockChanged(key, blocked = false) }.onFailure { Log.w("MeshUp", "Freigeben", it) }
            }
        }
        // Lange Sprachnachrichten kommen als Datei: vollständig geladen, werden sie zur abspielbaren Tondatei (die beim Start
        // fertigen, während die App nicht lief, holt die Wartung unten nach). Musik ganz da: Eine Benachrichtigung, die sie
        // zeigt, bekommt Titel und Interpret. Bilder aus Netz-Chats ohne Vorschaubild bekommen eine.
        // Alte Medien aus Netz-Chats, die das Gateway nicht mehr kennt, wiederherstellen lassen (sonst blieben sie bei 0 %).
        transfers.onQueried = { fileIds -> networks.mediaQueried(fileIds) }
        transfers.onComplete = { fileId ->
            appScope.launch { runCatching { repository.materializeVoices(fileId) }.onFailure { Log.w("MeshUp", "Sprachnachricht", it) } }
            appScope.launch { runCatching { notifier.onFileComplete(fileId) }.onFailure { Log.w("MeshUp", "Benachrichtigung", it) } }
            appScope.launch { runCatching { networks.onFileComplete(fileId) }.onFailure { Log.w("MeshUp", "Vorschau aus dem Netz", it) } }
        }
        // Geplante Nachrichten: nach dem Senden kurz verbinden (Verpasstes beim Start sendet die Wartung unten).
        scheduler.onSent = { controller.onScheduledSend() }
        // Umfragen mit Laufzeit: Endstand nach dem Schicken gleich zustellen.
        pollEnds.onClosed = { controller.onScheduledSend() }
        // Video im Hintergrund fertig vorbereitet: kurz verbinden, damit es gleich rausgeht – im Push-Modus schläft die
        // Engine nach dem Verlassen der App sonst womöglich schon. Der Vordergrunddienst des Vorbereitens läuft da noch.
        mediaPrep.onFinished = { controller.onScheduledSend() }
        pollEnds.start()
        shortcuts.start()
        notifier.start(appScope)
        widgets.start()
        // Akku-Optimierung in den Android-Einstellungen geändert: Die Dienst-Benachrichtigung folgt (Android meldet es nicht).
        battery.refresh()
        // Wartung, solange der Prozess lebt (Vordergrunddienst) – erst nach dem Start, damit die erste Chatliste und die
        // Verbindungen nicht mit gut 20 Datenbank-Aufgaben um die Datenbank anstehen. Dann alle 30 Sekunden: Selbstlöschendes,
        // geplante Nachrichten und Umfragen (beim ersten Mal auch Verpasstes samt Wecker – vorher lief das gleich doppelt);
        // Seltenes einmal am Tag.
        val startedAt = System.currentTimeMillis()
        appScope.launch {
            // Gleich zu Beginn, bevor etwas erneut gesendet wird: Was beim letzten Mal mitten im Senden abbrach, ist nicht gesendet.
            runCatching { repository.failInterruptedSends(startedAt) }.onFailure { Log.w("MeshUp", "Abgebrochene Nachrichten", it) }
            delay(MAINTENANCE_DELAY_MS)
            // „Einmal ansehen“: Was beim Ansehen liegen blieb (App währenddessen beendet), löschen.
            runCatching { repository.purgeOpenedViewOnce() }.onFailure { Log.w("MeshUp", "Aufräumen „Einmal ansehen“", it) }
            // Feed: fremde Beiträge, die länger als 90 Tage hier liegen.
            runCatching { feeds.cleanup() }.onFailure { Log.w("MeshUp", "Aufräumen Feed", it) }
            // Lange Sprachnachrichten, deren Blöcke fertig wurden, während die App nicht lief.
            runCatching { repository.materializeVoices() }.onFailure { Log.w("MeshUp", "Sprachnachrichten", it) }
            // Kopien geplanter Fotos, Videos und Dateien, zu denen es keine geplante Nachricht mehr gibt (Chat gelöscht, beim
            // Kopieren beendet, Teil zum „Erneut senden“ aufgehoben).
            runCatching { scheduler.sweepFiles() }.onFailure { Log.w("MeshUp", "Kopien geplanter Medien", it) }
            // Hintergründe gelöschter Chats und Bilder ohne Zeile (etwa nach einem Wiederherstellen).
            chatWallpapers.cleanUp()
            var first = true
            while (true) {
                runCatching { repository.deleteExpired() }.onFailure { Log.w("MeshUp", "Aufräumen abgelaufener Nachrichten", it) }
                runCatching { stories.deleteExpired() }.onFailure { Log.w("MeshUp", "Aufräumen abgelaufener Status", it) }
                // Solange die App läuft, auch ohne Wecker pünktlich (auf 30 Sekunden); beim ersten Mal den Wecker stellen.
                runCatching { scheduler.sendDue(rearm = first) }.onFailure { Log.w("MeshUp", "Geplante Nachrichten", it) }
                runCatching { pollEnds.closeDue() }.onFailure { Log.w("MeshUp", "Umfragen beenden", it) }
                // Eigene „Einmal ansehen“ (nach 14 Tagen) und verwaiste Dateien: einmal am Tag reicht.
                daily(DAILY_VIEW_ONCE) { repository.sweepViewOnce() }
                // Von einem Moderator aufgenommen und noch von keinem Admin bestätigt: einmal am Tag erneut nachfragen.
                daily(DAILY_ADMISSIONS) { incoming.reaskAdmissions() }
                daily(DAILY_STORAGE) {
                    janitor.sweep()
                    // Exporte, die nach einem Tag noch im Cache liegen, braucht niemand mehr (geteilt bzw. gespeichert ist längst).
                    chatExporter.clean()
                }
                if (!first) battery.refresh()
                first = false
                delay(30_000)
            }
        }
        // Entwicklerhilfe: eigene Kontaktkarte im Log (nur Debug-Builds), z. B. für Tests per Deep-Link.
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            appScope.launch {
                settings.profile.map { it.name }.distinctUntilChanged().collect { name ->
                    Log.i("MeshUp", "Kontaktkarte: ${ContactCard(myKey, name).toUri()}")
                }
            }
        }
    }

    /**
     * Immer nur eine Tonquelle: Beginnt eine Sprachnachricht, halten Musik und Videos an; beginnt Musik oder ein Video,
     * endet die Sprachnachricht. Bei Anrufen hält die Musik an (Sprachnachrichten beendet der CallManager selbst), und
     * gelöschte Musik – von mir oder für alle – spielt nicht weiter.
     */
    /** Eigene Geräte, die die laufenden Status aus den Netzen schon bekommen haben ([handOverNetStories]) → wann. */
    private val netStoryHandoff by lazy { app.getSharedPreferences("net_story_handoff", android.content.Context.MODE_PRIVATE) }

    /**
     * Mehrgeräte: die laufenden Status aus den Netzen einmal an das eigene Gerät [device] (StoryRepository
     * .shareNetStoriesWithOwnDevice) – beim Koppeln (PairingManager) bzw. für schon gekoppelte Geräte nach dem Start. Danach
     * bekommt es neue vom Gateway selbst.
     */
    suspend fun handOverNetStories(device: String) {
        if (netStoryHandoff.contains(device)) return
        netStoryHandoff.edit().putLong(device, System.currentTimeMillis()).apply()
        val ids = runCatching { stories.shareNetStoriesWithOwnDevice(device) }
            .onFailure { Log.w("MeshUp", "Status aus den Netzen an ${device.take(8)}", it) }
            .getOrDefault(emptyList())
        if (ids.isNotEmpty()) outbox.announce(ids)
    }

    /** Letzte Läufe der täglichen Wartung ([daily]) – über Neustarts des Prozesses hinweg (im Push-Modus startet er oft). */
    private val maintenance by lazy { app.getSharedPreferences("maintenance", android.content.Context.MODE_PRIVATE) }

    /** [task] höchstens einmal am Tag; auch ein Fehlschlag zählt als Lauf (sonst alle 30 Sekunden neu). */
    private suspend fun daily(key: String, task: suspend () -> Unit) {
        val now = System.currentTimeMillis()
        if (!eu.threedns.meshup.data.StorageRules.due(maintenance.getLong(key, 0), now, eu.threedns.meshup.data.StorageRules.DAY_MS)) return
        maintenance.edit().putLong(key, now).apply()
        runCatching { task() }.onFailure { Log.w("MeshUp", "Tägliche Wartung ($key)", it) }
    }

    private companion object {
        /** Wartung erst so lange nach dem Start (erste Chatliste, Verbindungen zuerst). */
        const val MAINTENANCE_DELAY_MS = 8_000L

        /** Schlüssel der täglichen Wartung ([daily]). */
        const val DAILY_VIEW_ONCE = "view_once_sweep"
        const val DAILY_ADMISSIONS = "admission_asks"
        const val DAILY_STORAGE = "storage_sweep"
    }

    private fun watchSoundSources() {
        audioSources.register(voicePlayer) { voicePlayer.stop() }
        appScope.launch(Dispatchers.Main.immediate) {
            voicePlayer.state.map { it.playing }.distinctUntilChanged().collect { if (it) audioSources.claim(voicePlayer) }
        }
        appScope.launch(Dispatchers.Main) {
            calls.state.map { it != null && it.phase != CallPhase.ENDED }.distinctUntilChanged().collect {
                if (it) {
                    musicPlayer.pause()
                    readAloud.stop()
                }
            }
        }
        appScope.launch(Dispatchers.Main) {
            musicPlayer.state.map { it.messageId }.distinctUntilChanged()
                .flatMapLatest { id -> if (id == null) flowOf(null) else db.messages().observe(id).map { m -> id to (m == null || m.deleted) } }
                .collect { gone -> if (gone != null && gone.second && musicPlayer.state.value.messageId == gone.first) musicPlayer.stop() }
        }
    }
}

/**
 * Zweitgerät (Mehrgeräte): Push je Gerät. Die eigene Adresse geht in der Absender-Hülle an die Kontakte, bis jeder sie
 * bestätigt hat – ändert sie sich (neues FCM-Token, anderer Verteiler), geht die neue wieder mit. Die Adresse des
 * Hauptgeräts kennt dieses Gerät vom Koppeln, bis das Hauptgerät selbst eine neuere nennt.
 */
private suspend fun AppContainer.shareDevicePush() {
    val primary = deviceLists.primaryDevice()
    val known = settings.settings.value.primaryPushEndpoint
    if (primary != null && known != null && db.pushEndpoints().get(primary) == null) {
        db.pushEndpoints().upsert(eu.threedns.meshup.data.db.PushEndpointEntity(primary, local.accountId, known, System.currentTimeMillis()))
    }
    settings.settings.map { it.advertisedPushEndpoint }.distinctUntilChanged().collect { endpoint ->
        if (endpoint.orEmpty() == settings.devicePushShared().orEmpty()) return@collect
        db.deviceLists().resetAcks()
        settings.setDevicePushShared(endpoint)
        Log.i("MeshUp", "Push-Adresse dieses Geräts geändert – geht wieder an alle Kontakte")
    }
}

/**
 * Wann die Engine läuft: im Vordergrund immer. Im Hintergrund entweder dauerhaft (Vordergrunddienst)
 * oder – wenn Push eingerichtet ist (ntfy oder FCM) – nur kurz: nach dem Schließen, nach einem Weckruf
 * und solange etwas läuft (Anruf, Funkgerät, Notruf, Live-Standort, Dateiübertragung, eben geweckte
 * Kontakte, verbundener Computer). Auch ohne „Dauerhaft verbunden“ bleibt sie wach, solange ein
 * Computer verbunden ist – sonst wäre er beim Ausschalten des Bildschirms weg.
 *
 * Die beiden Schalter sind unabhängig: „Dauerhaft verbunden“ ist der Vordergrunddienst (ohne Push
 * dauerhaft, mit Push solange kein Weckruf ankommt), Push weckt – auch ohne „Dauerhaft verbunden“.
 * Sind beide aus, läuft im Hintergrund nichts (außer Anruf, Funkgerät, Computer und Co.).
 *
 * Ein verknüpfter Computer hält den Dienst nur, solange er ihn braucht (LinkKeepAwake): verbunden immer;
 * ist er weg und kann er das Handy per Push wecken, noch 10 Minuten, dann schläft die App – kommt er
 * wieder, weckt er sie. Kennt er die aktuelle Push-Adresse nicht, höchstens 30 Minuten; ganz ohne Push
 * höchstens einen Tag – nie ohne Ende. Kommt das Handy ohne Weckruf zurück ins Netz des Computers,
 * verbindet es sich beim Netzwechsel (solange der Prozess läuft) bzw. bei der Prüfung im Schlaf ([onPeriodicCheck]).
 *
 * Warum die App gerade wach ist und die letzten Wach-Phasen zeigt „Im Hintergrund wach“ unter Einstellungen →
 * Verbindungen ([awakeStatus], [wakeLog]).
 *
 * Push schont den Akku nur, wenn ein Weckruf ankommen kann: Ohne Internet oder ohne Mesh-Node schläft
 * die Engine nicht ein, der Vordergrunddienst läuft ganz normal (Geräte in der Nähe erreichen uns über
 * WLAN und Bluetooth). Geschlafen wird erst wieder, wenn beides eine Weile stabil da ist – die Regeln
 * stehen in [SleepPolicy]. Fällt das Internet weg, während die Engine schon schläft, weckt sie
 * [onInternetLost] – über den Netz-Rückruf, solange Android den Prozess nicht eingefroren hat, sonst über
 * die Prüfung alle 15 Minuten ([onPeriodicCheck]); Grenzen siehe push/BackgroundWake.kt.
 */
class MeshController(private val c: AppContainer) {
    @Volatile
    private var foreground = false

    @Volatile
    private var awakeUntil = 0L
    private var sleepJob: Job? = null

    /** Engine aus (im Push-Modus: schlafend, bis ein Weckruf oder Netzverlust kommt) – auch in einem frisch gestarteten Prozess. */
    private val asleep: Boolean get() = !c.engine.running

    private val reachability = SleepPolicy.Reachability()
    private var offlineJob: Job? = null

    /** Die letzten Wach-Phasen im Hintergrund (nur lokal) – für „Im Hintergrund wach“ → Details. */
    val wakeLog = WakeLog(c.app.getSharedPreferences(WakeLog.PREFS, android.content.Context.MODE_PRIVATE))

    /** Wodurch die laufende Schonfrist begann ([awakeUntil]). */
    @Volatile
    private var grace: Grace? = null

    /** Bis dahin läuft die Prüfung im Schlaf (samt Nachlauf für Rückrufe): Wacht die App dabei auf, war sie der Auslöser. */
    @Volatile
    private var checkingUntil = 0L

    @Volatile
    private var lastReason: SleepPolicy.Reason? = null

    private val pushMode: Boolean get() = c.push.active

    /** Schläft die Engine im Hintergrund, sobald nichts mehr läuft (Push-Modus – mit oder ohne Hintergrund – oder ohne beides)? */
    val sleepsInBackground: Boolean get() = pushMode || !c.settings.settings.value.runInBackground

    /** Internet und Mesh-Node verfolgen (Hysterese). */
    fun start() {
        c.appScope.launch {
            combine(
                c.internet.online,
                c.relay.state,
                c.settings.settings.map { it.meshNodesEnabled && it.meshNodes.isNotEmpty() }.distinctUntilChanged(),
            ) { online, relay, nodeNeeded ->
                online to (!nodeNeeded || relay is TransportState.Active)
            }.distinctUntilChanged().collect { (online, node) ->
                reachability.update(online && node, System.currentTimeMillis())
                if (online) offlineJob?.cancel() else confirmOffline()
            }
        }
        // Push aus: Die Prüfung im Schlaf wird nicht mehr gebraucht.
        c.appScope.launch {
            c.settings.settings.map { it.onboarded && it.advertisedPushEndpoint != null }.distinctUntilChanged().collect { push ->
                if (!push) OfflineCheckJob.cancel(c.app)
            }
        }
        // Neue Push-Adresse (oder Push aus), die ein verknüpfter Computer noch nicht kennt: Er könnte die schlafende
        // App nicht wecken – Dienst wieder an, bis er sie beim nächsten Verbinden bekommt (LinkKeepAwake).
        c.appScope.launch(Dispatchers.Main) {
            c.settings.settings.map { it.advertisedPushEndpoint }.distinctUntilChanged().drop(1).collect {
                val s = c.settings.settings.value
                // Nur, solange er eben noch da war (LinkKeepAwake begrenzt das) – ein ausgeschalteter Computer weckt nichts.
                if (s.onboarded && !foreground && asleep && sleepsInBackground && c.desktop.keepAwake()) {
                    Log.i(TAG, "Push-Adresse geändert, der Computer kennt sie noch nicht – Dienst hält die Verbindung")
                    woke(WakeLog.Trigger.DESKTOP)
                    holdForDesktop()
                }
            }
        }
    }

    fun onAppForeground() {
        foreground = true
        sleepJob?.cancel()
        if (c.presence.set(true)) c.engine.broadcastPresence()
        if (!c.settings.settings.value.onboarded) return
        woke(WakeLog.Trigger.APP)
        wakeLog.hold(SleepPolicy.Reason.FOREGROUND)
        c.push.sync()
        if (!MeshService.start(c.app)) c.engine.start()
        // Verbindungen, über die länger nichts kam (Standby, Netzwechsel), gleich prüfen – eine tote ist dann ersetzt, bevor
        // man die erste Nachricht schreibt (sonst fiel sie erst beim Senden auf).
        c.engine.checkLinks()
        c.relay.check()
        // Verknüpfte Computer: sofort verbinden bzw. prüfen, ob die Verbindung den Standby überlebt hat.
        c.desktop.nudge()
        // Laufende Live-Standorte und einen eigenen Notruf nach einem Neustart des Prozesses wieder aufnehmen.
        c.appScope.launch {
            if (c.repository.ownLiveLocations().isNotEmpty()) eu.threedns.meshup.location.LiveLocationService.start(c.app)
            val sos = c.sos.activeOwn()
            if (sos != null && !eu.threedns.meshup.sos.SosService.running && eu.threedns.meshup.location.LocationProvider(c.app).hasPermission()) {
                eu.threedns.meshup.sos.SosService.start(c.app, sos.receivedAt)
            }
        }
    }

    fun onAppBackground() {
        foreground = false
        if (c.presence.set(false)) {
            c.engine.broadcastPresence()
            // Kontakte, die gerade nicht verbunden sind, erfahren „zuletzt online“ über ihr Postfach am Mesh-Node.
            c.seenNotes.closed()
        }
        val s = c.settings.settings.value
        if (s.runInBackground && !pushMode) return
        if (pushMode) {
            // Schonfrist; danach entscheidet SleepPolicy (ohne Internet oder Node bleibt der Dienst – nur mit Hintergrund).
            stayAwake(BACKGROUND_GRACE_MS, Grace.CLOSED)
            return
        }
        // Anruf oder Funkgerät im Hintergrund: Die Verbindungen bleiben offen – bis SleepPolicy keinen Grund mehr sieht
        // (vorher lief der Dienst nach dem Anruf ohne Einschlaf-Prüfung weiter).
        if (c.calls.state.value != null || c.radio.listensInBackground) {
            stayAwake(0)
            return
        }
        // Computer verbunden bzw. eben weg: wach bleiben, solange er den Dienst braucht (stayAwake prüft regelmäßig).
        if (c.desktop.keepAwake()) {
            stayAwake(0)
            return
        }
        // Vor dem Abschalten: Was noch an nicht erreichbare Kontakte wartet, im Postfach ihres Mesh-Nodes ablegen.
        c.appScope.launch {
            withTimeoutOrNull(MAILBOX_FLUSH_MS) { c.mailbox.flush() }
            withContext(Dispatchers.Main) {
                if (foreground) return@withContext
                MeshService.stop(c.app)
                c.engine.stop()
                wakeLog.end()
            }
        }
    }

    /**
     * Weckruf per Push (ntfy oder FCM): kurz verbinden, Nachrichten und Anrufe annehmen, dann wieder schlafen – auch
     * ohne „Dauerhaft verbunden“ (der Schalter ist der Dauer-Dienst, Push weckt unabhängig davon).
     */
    fun onPushWake() {
        val s = c.settings.settings.value
        // Push und Hintergrund aus: ein verspäteter Weckruf an die alte Adresse – im Hintergrund läuft dann nichts.
        if (!s.onboarded || (!pushMode && !s.runInBackground)) return
        // Bis die Verbindungen stehen, darf die CPU nicht gleich wieder schlafen (sonst stehen Wartezeiten wie Backoff und
        // Handshake still) – mit fester Grenze statt Freigabe von Hand; danach hält der Dienst bzw. SleepPolicy die App wach.
        runCatching {
            c.app.getSystemService(android.os.PowerManager::class.java)
                ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:push-wake")
                ?.acquire(30_000L)
        }
        woke(WakeLog.Trigger.PUSH)
        // Der Verteiler bzw. eine FCM-Nachricht hoher Priorität erlaubt für einige Sekunden den Start des Dienstes.
        if (!MeshService.start(c.app)) c.engine.start()
        // Vielleicht weckt der eigene Mesh-Node, weil etwas im Postfach liegt: dort nachsehen (stand die Verbindung schon).
        c.mailbox.poke()
        // Schlafen erst nach WAKE_MS – und nur, wenn Internet und Node stabil da sind (SleepPolicy).
        if (!foreground && pushMode) stayAwake(WAKE_MS, Grace.WAKE)
        // Vielleicht weckt gerade ein Computer (desktop/wake.js): sofort verbinden.
        c.desktop.nudge()
    }

    /**
     * Android hat den Dienst nach dem Ende des Prozesses selbst neu gestartet (mit Akku-Ausnahme auch aus dem
     * Hintergrund): wie nach einem Weckruf kurz wach bleiben, dann entscheidet SleepPolicy – sonst bliebe der
     * Dienst ohne Einschlaf-Prüfung dauerhaft unter „Aktive Apps“.
     */
    fun onServiceRestarted() {
        if (foreground || !c.settings.settings.value.onboarded || !sleepsInBackground) return
        Log.i(TAG, "Dienst von Android neu gestartet – schlafe nach der Schonfrist wieder ein")
        woke(WakeLog.Trigger.RESTART)
        stayAwake(WAKE_MS, Grace.RESTART)
    }

    /**
     * Der Dienst ist gestartet (MeshService.onStartCommand) – Sicherheitsnetz: Wer ihn im Hintergrund auch startet (etwa das
     * Funkgerät beim Umschalten, ein Abgleich von einem anderen Gerät), die Einschlaf-Prüfung läuft danach, sonst bliebe der
     * Dienst ohne Ende unter „Aktive Apps“. Nach einem Weckruf, für den Computer usw. läuft sie längst; dann ändert das nichts.
     */
    fun onServiceStarted() {
        if (foreground || !c.settings.settings.value.onboarded || !sleepsInBackground) return
        woke(WakeLog.Trigger.SERVICE)
        stayAwake(0)
    }

    /**
     * Ein Computer hat sich verbunden: Im Hintergrund wach bleiben, solange er verbunden ist. Kam die Verbindung
     * ohne Weckruf zustande (Netzwechsel, Prüfung im Schlaf), verweigert Android den Dienst aus dem Hintergrund –
     * dann startet ihn ein exakter Wecker ([onWakeAlarm]).
     */
    fun onDesktopConnected() {
        if (foreground || !sleepsInBackground) return
        woke(WakeLog.Trigger.DESKTOP)
        holdForDesktop()
    }

    /**
     * Dienst für einen Computer – aus dem Hintergrund notfalls über einen exakten Wecker. Geht beides nicht, kappt
     * Android die Verbindung nach Sekunden (Hintergrund ohne Dienst); der Computer merkt das und weckt das Handy
     * per Push, dann darf der Dienst starten. Nur die Engine zu starten brächte nichts – und hielte die Prüfung im
     * Schlaf an, die nur bei schlafender Engine nachsieht.
     */
    private fun holdForDesktop() {
        when {
            MeshService.start(c.app) -> stayAwake(0)
            WakeAlarm.schedule(c.app) -> Log.i(TAG, "Dienst für den Computer aus dem Hintergrund verweigert – starte ihn über einen exakten Wecker")
            else -> Log.i(TAG, "Dienst für den Computer aus dem Hintergrund verweigert – er weckt das Handy per Push, sobald die Verbindung abreißt")
        }
    }

    fun onBoot() {
        val s = c.settings.settings.value
        if (!s.onboarded) return
        if ((s.runInBackground && !c.push.active) || s.radioListening) {
            woke(WakeLog.Trigger.BOOT)
            MeshService.start(c.app)
            // Funkgerät im Push-Modus: Hört es nicht mehr mit, soll die App auch wieder einschlafen.
            if (sleepsInBackground) stayAwake(BOOT_GRACE_MS, Grace.BOOT)
        } else if (c.desktop.keepAwake()) {
            // Verknüpfter Computer (eben noch da): auch im Push-Modus bzw. ohne Hintergrund verbunden bleiben.
            woke(WakeLog.Trigger.BOOT)
            if (!MeshService.start(c.app)) c.engine.start()
            stayAwake(0)
        } else if (pushMode && s.runInBackground) {
            // Push-Modus nach dem Neustart: Das Netz steht meist noch nicht. Nach dem Booten darf der Dienst
            // starten; er läuft, bis Internet und Mesh-Node stabil da sind, dann schläft die Engine ein.
            // Nur Push (ohne Hintergrund): nichts – der erste Weckruf startet die App.
            woke(WakeLog.Trigger.BOOT)
            if (!MeshService.start(c.app)) c.engine.start()
            stayAwake(BOOT_GRACE_MS, Grace.BOOT)
        }
    }

    /**
     * Eine geplante Nachricht ist verschickt (Wecker): wie bei einem Weckruf kurz verbinden, damit sie
     * gleich zugestellt wird – auch nur mit Push. Push und „Dauerhaft verbunden“ aus: Sie wartet im
     * Postausgang, bis die App wieder offen ist. Nach einem exakten Wecker erlaubt Android den Start des Dienstes.
     */
    fun onScheduledSend() {
        val s = c.settings.settings.value
        if (!s.onboarded || foreground || (!s.runInBackground && !pushMode)) return
        woke(WakeLog.Trigger.SCHEDULED)
        if (!MeshService.start(c.app)) c.engine.start()
        if (pushMode) stayAwake(WAKE_MS, Grace.SCHEDULED)
    }

    // ---------------------------------------------------------------- ohne Internet aufwachen

    /** Internet weg (Rückruf im laufenden Prozess): kurz abwarten – bei einem Netzwechsel kommt es gleich wieder. */
    private fun confirmOffline() {
        if (offlineJob?.isActive == true) return
        offlineJob = c.appScope.launch {
            delay(OFFLINE_CONFIRM_MS)
            if (!c.internet.current()) onInternetLost()
        }
    }

    /**
     * Kein Internet mehr, während die Engine im Push-Modus schläft: Ein Weckruf käme nicht an, also den
     * Vordergrunddienst starten, damit uns Geräte in der Nähe erreichen. Aus dem Hintergrund erlaubt
     * Android das nur mit Ausnahme (ab Android 12) – sonst über einen exakten Wecker ([onWakeAlarm]),
     * und geht auch das nicht, läuft wenigstens die Engine, solange der Prozess wach ist. Nur mit
     * „Dauerhaft verbunden“ – ohne will der Nutzer keinen Dauer-Dienst (Hinweis in den Einstellungen).
     */
    fun onInternetLost() {
        val s = c.settings.settings.value
        if (!s.onboarded) return
        if (!SleepPolicy.wakeForOffline(asleep, foreground, pushMode, c.internet.current(), s.runInBackground)) return
        Log.i(TAG, "Kein Internet – Vordergrunddienst, damit Geräte in der Nähe uns erreichen")
        woke(WakeLog.Trigger.OFFLINE)
        when {
            MeshService.start(c.app) -> stayAwake(0)
            WakeAlarm.schedule(c.app) -> Log.i(TAG, "Dienst aus dem Hintergrund verweigert – starte ihn über einen exakten Wecker")
            else -> {
                Log.w(TAG, "Dienst nicht erlaubt (Akku-Optimierung, „Wecker und Erinnerungen“) – nur die Engine, solange der Prozess läuft")
                c.engine.start()
                stayAwake(0)
            }
        }
    }

    /** Der exakte Wecker aus [onInternetLost] bzw. [onDesktopConnected]: Jetzt darf der Dienst starten. */
    fun onWakeAlarm() {
        val s = c.settings.settings.value
        if (!s.onboarded || foreground) return
        // Computer verbunden bzw. eben gefunden: den Dienst nachholen – auch ohne „Dauerhaft verbunden“ und bei laufender Engine.
        val desktop = sleepsInBackground && c.desktop.keepAwake()
        if (!desktop && (!s.runInBackground || !asleep)) return
        woke(WakeLog.Trigger.ALARM)
        if (!MeshService.start(c.app)) c.engine.start()
        stayAwake(0)
    }

    /**
     * Prüfung im Schlaf (OfflineCheckJob, etwa alle 15 Minuten): Ist das Internet weg, wie [onInternetLost].
     * Ein Netzwechsel dauert ein paar Sekunden – so lange warten, bevor wir aufwachen.
     */
    suspend fun onPeriodicCheck() {
        if (!asleep || foreground || !pushMode) {
            if (!pushMode) OfflineCheckJob.cancel(c.app)
            return
        }
        c.internet.refresh()
        checkingUntil = System.currentTimeMillis() + OFFLINE_CONFIRM_MS + DESKTOP_PROBE_MS + CHECK_TAIL_MS
        try {
            val online = c.internet.current() || withTimeoutOrNull(OFFLINE_CONFIRM_MS) { c.internet.online.first { it } } == true
            if (!online) {
                Log.i(TAG, "Prüfung im Schlaf: kein Internet")
                onInternetLost()
                return
            }
            // Vielleicht ist das Handy wieder im Netz eines verknüpften Computers (WLAN gewechselt), ohne dass er
            // geweckt hat – kurz versuchen; verbunden hält onDesktopConnected die App wach.
            if (c.desktop.tryBriefly(DESKTOP_PROBE_MS)) Log.i(TAG, "Prüfung im Schlaf: Computer wieder erreichbar")
            if (asleep && c.push.rewakeDue()) deliverPending()
        } finally {
            // Verbunden meldet sich der Computer über einen eigenen Rückruf (onDesktopConnected) – kurz danach noch zählen.
            checkingUntil = System.currentTimeMillis() + CHECK_TAIL_MS
        }
    }

    /**
     * Nachrichten warten auf Kontakte, die schlafen (Prüfung im Schlaf): Der Mesh-Node bewahrt nichts auf, und kam der
     * Kontakt nach dem ersten Weckruf nicht (Handy im Tiefschlaf, Weckruf verspätet), schlief auch diese App wieder ein –
     * die Nachricht blieb mit der Uhr liegen, bis jemand MeshUp öffnete. Jetzt kurz verbinden: PushManager weckt den
     * Kontakt erneut (wachsende Abstände, WakeWait.gap), SleepPolicy hält die App wach, bis er abgeholt hat (höchstens
     * WakeWait.STAY_MS nach dem Weckruf). Ohne Vordergrunddienst – der Auftrag hält den Prozess so lange wach.
     */
    private suspend fun deliverPending() {
        Log.i(TAG, "Prüfung im Schlaf: Nachrichten warten auf schlafende Kontakte – verbinden und erneut wecken")
        woke(WakeLog.Trigger.CHECK)
        c.engine.start()
        c.push.wakeSleepersNow()
        stayAwake(PENDING_GRACE_MS, Grace.PENDING)
        withTimeoutOrNull(PENDING_HOLD_MS) { while (!asleep) delay(2_000) }
    }

    // ---------------------------------------------------------------- schlafen

    /**
     * Die App ist eben aufgewacht bzw. wird gerade geweckt: neue Phase für „Im Hintergrund wach“ ([wakeLog]) – außer sie
     * war schon wach. Während der Prüfung im Schlaf zählt die als Auslöser.
     */
    private fun woke(trigger: WakeLog.Trigger) {
        if (wakeLog.open) {
            // Schon wach – oder eben erst geweckt, und der Dienst kommt gleich nach (etwa über den exakten Wecker).
            if (c.engine.running || wakeLog.aliveWithin(SAME_PHASE_MS)) return
            // Die Engine schlief schon, ohne dass die Einschlaf-Prüfung es merkte (Dienst beendet).
            wakeLog.end(stale = true)
        }
        wakeLog.begin(if (System.currentTimeMillis() < checkingUntil) WakeLog.Trigger.CHECK else trigger)
    }

    /**
     * Was die App im Hintergrund wach hält – wie [SleepPolicy.reason], nur ohne den Vordergrund (die Einstellungen sind ja
     * offen), samt Einzelheiten für den Klartext ([eu.threedns.meshup.mesh.AwakeTexts]): Computer, geweckte Kontakte, Fristen.
     */
    suspend fun awakeStatus(): AwakeStatus {
        val state = sleepState().copy(foreground = false)
        val reason = SleepPolicy.reason(state)
        val waiting = if (reason == SleepPolicy.Reason.WOKEN_CONTACTS) c.push.waitingFor() else null
        val names = waiting?.first.orEmpty().map { key ->
            val account = c.deviceLists.accountOf(key)
            c.db.contacts().get(account)?.displayName() ?: eu.threedns.meshup.data.ChatRepository.fallbackName(account)
        }.distinct().sorted()
        return AwakeStatus(
            reason = reason,
            now = state.now,
            graceUntil = awakeUntil,
            grace = grace,
            desktop = if (reason == SleepPolicy.Reason.DESKTOP) c.desktop.hold() else null,
            woken = names,
            wokenUntil = waiting?.second ?: 0,
            settledAt = (reachability.since ?: state.now) + SleepPolicy.STABLE_MS,
            pushMode = pushMode,
        )
    }

    /** Wach bleiben, mindestens [ms] (Schonfrist, begonnen durch [cause]), danach solange [SleepPolicy] einen Grund nennt. */
    @Synchronized
    private fun stayAwake(ms: Long, cause: Grace? = null) {
        val until = System.currentTimeMillis() + ms
        if (ms > 0 && until > awakeUntil) grace = cause
        awakeUntil = maxOf(awakeUntil, until)
        if (sleepJob?.isActive == true) return
        sleepJob = c.appScope.launch {
            while (true) {
                // Für „Im Hintergrund wach“: was die App bis zur nächsten Prüfung wach hält (etwa die Schonfrist).
                if (!foreground) wakeLog.hold(SleepPolicy.reason(sleepState()))
                delay((awakeUntil - System.currentTimeMillis()).coerceAtLeast(CHECK_MS))
                if (foreground || !sleepsInBackground) return@launch
                val reason = SleepPolicy.reason(sleepState())
                wakeLog.hold(reason)
                if (reason != lastReason) {
                    lastReason = reason
                    if (SleepPolicy.unreachable(reason)) Log.i(TAG, "Bleibe wach (${reason.name}): ein Weckruf käme jetzt nicht an")
                }
                if (reason != SleepPolicy.Reason.NONE) continue
                // Postfach: Was noch an nicht erreichbare Kontakte wartet, beim Mesh-Node ablegen – sonst käme es nicht an, wenn
                // sie aufwachen, während wir schlafen.
                withTimeoutOrNull(MAILBOX_FLUSH_MS) { c.mailbox.flush() }
                if (foreground || !sleepsInBackground) return@launch
                // Inzwischen etwas Neues (Anruf, Weckruf …)? Dann weiter wach.
                if (SleepPolicy.reason(sleepState()) != SleepPolicy.Reason.NONE) continue
                Log.i(TAG, "Keine Arbeit mehr – schlafen bis zum nächsten Weckruf")
                MeshService.stop(c.app)
                c.engine.stop()
                wakeLog.end()
                // Im Schlaf ab und zu nachsehen, ob noch Internet da ist (eingefroren meldet Android es nicht).
                if (pushMode) OfflineCheckJob.schedule(c.app)
                lastReason = null
                return@launch
            }
        }
    }

    private fun sleepState(): SleepPolicy.State {
        val s = c.settings.settings.value
        return SleepPolicy.State(
            foreground = foreground,
            runInBackground = s.runInBackground,
            pushMode = pushMode,
            now = System.currentTimeMillis(),
            awakeUntil = awakeUntil,
            call = c.calls.state.value != null,
            radio = c.radio.listensInBackground,
            sos = eu.threedns.meshup.sos.SosService.running,
            liveLocation = eu.threedns.meshup.location.LiveLocationService.running,
            transfers = c.transfers.busy,
            assistant = c.assistant.busy,
            wokenContacts = c.push.waitingForWoken(),
            desktop = c.desktop.keepAwake(),
            online = c.internet.online.value,
            nodeNeeded = s.meshNodesEnabled && s.meshNodes.isNotEmpty(),
            nodeConnected = c.relay.state.value is TransportState.Active,
            reachableSince = reachability.since,
        )
    }

    private companion object {
        const val TAG = "MeshUp"
        const val BACKGROUND_GRACE_MS = 30_000L
        const val WAKE_MS = 60_000L
        const val BOOT_GRACE_MS = 60_000L

        /** Schonfrist für wartende Nachrichten: Mesh-Node verbinden und den Kontakt wecken (danach WOKEN_CONTACTS). */
        const val PENDING_GRACE_MS = 30_000L

        /** So lange hält die Prüfung im Schlaf den Prozess höchstens für wartende Nachrichten wach (der Auftrag darf 10 min). */
        const val PENDING_HOLD_MS = 4 * 60_000L
        const val CHECK_MS = 10_000L

        /** Internet so lange weg, bevor eine schlafende Engine aufwacht (Netzwechsel überbrücken). */
        const val OFFLINE_CONFIRM_MS = 15_000L

        /** So lange wartet die Prüfung im Schlaf auf eine Verbindung zum Computer. */
        const val DESKTOP_PROBE_MS = 10_000L

        /** Nachlauf der Prüfung im Schlaf: Rückrufe so kurz danach gehören noch zu ihr. */
        const val CHECK_TAIL_MS = 5_000L

        /** Eben geweckt, der Dienst startet erst noch (exakter Wecker): bis dahin dieselbe Wach-Phase. */
        const val SAME_PHASE_MS = 60_000L

        /** Höchstens so lange vor dem Einschlafen im Postfach ablegen (mesh.Mailbox.flush). */
        const val MAILBOX_FLUSH_MS = 15_000L

    }
}
