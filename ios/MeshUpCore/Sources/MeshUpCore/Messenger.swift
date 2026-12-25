import Foundation
import os

/// Einstellungen des Kerns. [nodes] = eigene Mesh-Nodes („host:port“); [allowLocalNodes] nur für Tests mit einem Node auf
/// diesem Rechner (sonst nennt die App solche Adressen niemandem, wie NodeHints in der App).
public struct MessengerConfiguration: Sendable {
    public var databasePath: String?
    public var nodes: [String]
    public var allowLocalNodes: Bool
    public var mailbox: MailboxPolicy
    /// WLAN (Bonjour, TCP 47474) – braucht auf iOS die Freigabe für das lokale Netz.
    public var lanEnabled: Bool
    /// Port im WLAN (0 = ein freier) und ob per Bonjour angemeldet und gesucht wird (aus: nur für Tests).
    public var lanPort: UInt16 = 47474
    public var lanBonjour = true
    /// Bluetooth LE zu Geräten in der Nähe (Transport/BleTransport.swift) – braucht die Bluetooth-Erlaubnis, nur im Vordergrund.
    public var bluetoothEnabled = false
    /// Nur Tests und Debug: Node-Name → Adresse zum Wählen, wie ein Eintrag in /etc/hosts. Der Name (etwa „10.0.2.2:47610“,
    /// wie ihn der Android-Emulator nennt) steht in Profil und Postfach-Hinweisen, gewählt wird die Adresse (etwa 127.0.0.1).
    public var nodeAliases: [String: String] = [:]
    /// Im Hintergrund starten (Notification Service Extension): Kontakte sehen die App nicht als „offen“.
    public var background = false
    /// Nur Tests: das Netz fürs automatische Laden gilt als getaktet bzw. nicht; nil = wie es ist (Media/AutoDownload.swift).
    public var metered: Bool?

    public static let defaultNode = "mesh-node1.3xd.eu:47480"

    public init(databasePath: String?, nodes: [String] = [defaultNode], allowLocalNodes: Bool = false, mailbox: MailboxPolicy = MailboxPolicy(), lanEnabled: Bool = false) {
        self.databasePath = databasePath
        self.nodes = nodes
        self.allowLocalNodes = allowLocalNodes
        self.mailbox = mailbox
        self.lanEnabled = lanEnabled
    }
}

/// Was sich geändert hat – die Oberfläche lädt daraufhin neu.
public enum MessengerEvent: Sendable, Equatable {
    /// Chatliste bzw. ein Chat (Schlüssel des Gegenübers; nil = mehrere bzw. unbekannt).
    case changed(chat: String?)
    /// Verbindungen: verbundene Nodes und direkt verbundene Kontakte.
    case connectivity(ConnectionStatus)
    /// Neue Nachricht von [chat] – für Benachrichtigungen (nicht, wenn der Chat gerade offen ist).
    case incoming(chat: String, messageId: String, sender: String, preview: String)
    case typing(chat: String, typing: Bool)
}

public struct ConnectionStatus: Sendable, Equatable {
    public var nodes: [String] = []
    /// Direkt verbunden – unabhängig vom Online-Status.
    public var linked: Set<String> = []
    /// Davon gerade in der App und für mich sichtbar („online“; wer den eigenen Status verbirgt, sieht auch den der anderen nicht).
    public var online: Set<String> = []
    /// Konten mit mindestens einem verbundenen Gerät ([linked] nennt die Geräte selbst).
    public var accounts: Set<String> = []
    public var mailboxNodes: [String] = []

    public init(nodes: [String] = [], linked: Set<String> = [], online: Set<String> = [], accounts: Set<String> = [], mailboxNodes: [String] = []) {
        self.nodes = nodes
        self.linked = linked
        self.online = online
        self.accounts = accounts
        self.mailboxNodes = mailboxNodes
    }
}

/// Die Logik eines Einzelchats mit Text (ChatRepository, IncomingHandler und Outbox der App, im Umfang des MVP): Kontakte aus
/// Kontaktkarten und Vorstellungen, Nachrichten senden und empfangen, Zustell- und Lesestand, Profil mit Nodes und
/// Postfach-Hinweisen, Zustellweg-Meldungen für Abgeholtes. Darunter laufen [MeshEngine], [RelayTransport] und [Mailbox].
public actor Messenger: MeshEngineDelegate {
    public nonisolated let myKey: String
    public nonisolated let store: Store
    public nonisolated let events: AsyncStream<MessengerEvent>
    let eventSink: AsyncStream<MessengerEvent>.Continuation
    let identity: KeyPair
    var configuration: MessengerConfiguration
    let engine: MeshEngine
    let relay: RelayTransport
    let mailbox: Mailbox
    /// Medien (Media/Messenger+Media.swift): Dateiübertragungen, Aufnahme-Signale.
    let media: MediaRuntime
    /// Anrufe, Funkgerät und Notruf (Calls/Messenger+Calls.swift).
    let callRuntime: CallRuntime
    /// Verbundene Netze (Networks/Messenger+Networks.swift).
    let net = NetRuntime()
    /// Eigene Geräte und Gerätelisten (Devices/Messenger+OwnDevices.swift).
    let devices = DeviceRuntime()
    /// „In der Nähe“, feste Adressen, Netzwechsel (Engine/Messenger+Nearby.swift).
    let nearby = NearbyRuntime()
    /// Zählstände in Ankündigungsgruppen entprellen (Community/Tallies.swift).
    var tallyDebounce = TallyDebounce()
    /// Konto umziehen (Devices/Move/Messenger+Move.swift).
    let moves = MoveRuntime()
    /// Eigene Geräte koppeln (Devices/Pairing/Messenger+Pairing.swift).
    let pairings = PairRuntime()
    /// Hauptgerät übertragen, übernehmen, ersetzt (Devices/Handover/Messenger+Handover.swift).
    let handovers = HandoverRuntime()
    /// Geplante Medien, die noch umzuwandeln sind (Chats/RawMedia.swift).
    let rawMedia = RawMediaRuntime()
    var lan: LanTransport?
    /// Bluetooth (Transport/Messenger+Bluetooth.swift).
    var ble: BleTransport?
    let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Messenger")

    private(set) var running = false
    var foreground = true
    var openChat: String?
    /// Im offenen Chat steht man unten ([setReading]).
    var reading = true
    var presence = [String: PresenceSignal]()
    /// Im offenen Chat Mitgelesenes, das gleich gebündelt gemeldet wird (Chats/Messenger+LiveRead.swift).
    var liveReads = [String: [String]]()
    var liveReadTask: Task<Void, Never>?
    private var pendingRoutes = [String: [RouteInfo]]()
    private var housekeeping: Task<Void, Never>?
    /// Wer in welchem Chat gerade tippt bzw. aufnimmt ([typists]).
    private var typing = [String: [String: Typist]]()

    /// Länger nimmt der MVP Namen und Texte nicht an (wie ChatRepository.MAX_NAME/MAX_TEXT).
    static let maxName = 64
    static let maxText = 65_536
    /// Längste Dauer selbstlöschender Nachrichten (IncomingHandler.MAX_TIMER_MS).
    static let maxTimerMs: Int64 = 90 * 24 * 3600 * 1000
    /// So viele IDs je Löschung bzw. Lesebestätigung nehmen Empfänger an (ChatRepository.MAX_DELETE_IDS/MAX_READ_IDS): mehr geht in Teilen.
    static let maxDeleteIds = 200
    static let maxReadIds = 500
    private static let messageId = #"^[A-Za-z0-9-]{1,64}$"#
    private static let routeTtlMs: Int64 = 3 * 24 * 3600 * 1000

    /// [account]: Zweitgerät (Devices/Pairing/SecondaryIdentity.swift) – das Konto (Hex), [identity] ist dann der Geräteschlüssel.
    public init(identity: KeyPair, account: String? = nil, mailboxSecret: Data, configuration: MessengerConfiguration) throws {
        self.identity = identity
        self.configuration = configuration
        myKey = account ?? identity.publicKey.hex
        store = try Store(path: configuration.databasePath)
        (events, eventSink) = AsyncStream.makeStream(of: MessengerEvent.self, bufferingPolicy: .unbounded)
        engine = MeshEngine(identity: identity, store: store)
        relay = RelayTransport(identity: identity, engine: engine, allowLocalNodes: configuration.allowLocalNodes, aliases: configuration.nodeAliases)
        mailbox = Mailbox(master: mailboxSecret, relay: relay, engine: engine, store: store, policy: configuration.mailbox,
                          allowLocalNodes: configuration.allowLocalNodes)
        media = MediaRuntime(files: FileTransfers(store: store, engine: engine, dir: Messenger.mediaDirectory(configuration.databasePath),
                                                  metered: configuration.metered))
        callRuntime = CallRuntime(engine: engine, relay: relay, myKey: identity.publicKey.hex)
    }

    /// Kern mit Identität aus [secrets] – nil, wenn es noch keine gibt (Einrichtung).
    public static func open(secrets: SecretStore, configuration: MessengerConfiguration) throws -> Messenger? {
        // Haupt- bzw. Zweitgerät (Devices/Pairing/SecondaryIdentity.swift).
        try openIdentity(IdentityStore(secrets: secrets), configuration: configuration)
    }

    // ---------------------------------------------------------------- Ablauf

    public func start() async {
        guard !running else { return }
        running = true
        if configuration.background { foreground = false }
        await engine.setDelegate(self)
        // Konto zieht um bzw. ist umgezogen (Marke neben der Datenbank): gleich halten (Devices/Move/Messenger+Move.swift).
        await applyMoveMarkers()
        // Rollenwechsel übernehmen; ein ersetztes Hauptgerät verbindet sich nicht mehr (Devices/Handover/Messenger+Handover.swift).
        if startHandovers() { return }
        await startFan()
        await startPseudonyms()
        await startMedia()
        await startCalls()
        await startNetworks()
        await startDevices()
        failInterruptedSends()
        await engine.start()
        let blocked = blockedKeys()
        let refused = refusedDevices(blocked)
        await engine.setRefused(refused)
        await relay.setRefused(refused)
        await mailbox.setBlocked(blocked)
        await relay.setCallbacks(
            nodesChanged: { [weak self] nodes in await self?.nodesChanged(nodes) },
            mailboxNews: { [weak self] node in await self?.mailboxNews(node) }
        )
        await mailbox.setCallbacks(
            deposited: { [weak self] id in await self?.envelopeDeposited(id) },
            hintsChanged: { [weak self] in await self?.announceMailboxes() }
        )
        await relay.setWatch(watchKeys())
        await relay.start(nodes: configuration.nodes)
        await mailbox.start()
        if configuration.lanEnabled {
            let lan = LanTransport(myShortId: shortIdOf(identity.publicKey), engine: engine, port: configuration.lanPort, advertise: configuration.lanBonjour)
            self.lan = lan
            await lan.start()
        }
        if configuration.bluetoothEnabled { startBluetooth() }
        await startNearby()
        await refreshWanted()
        await startGuestNodes()
        housekeeping = Task { [weak self] in
            var ticks = 0
            while !Task.isCancelled {
                await self?.sendDueScheduled()
                await self?.socialHousekeeping(tick: ticks)
                if ticks % 6 == 0 { await self?.cleanup() }
                ticks += 1
                try? await Task.sleep(nanoseconds: 10_000_000_000)
            }
        }
    }

    public func stop() async {
        running = false
        housekeeping?.cancel()
        await stopMedia()
        await stopCalls()
        await mailbox.stop()
        await relay.stop()
        await lan?.stop()
        lan = nil
        stopBluetooth()
        stopNearby()
        await engine.stop()
    }

    /// Die App geht in den Hintergrund: alles Wartende ins Postfach, dann ruhen (iOS hält Verbindungen nicht offen).
    public func willSleep() async -> Int {
        // Nach einem Abruf im Hintergrund war niemand in der App: „zuletzt online“ bleibt, wie es war.
        let left = foreground
        if left { noteActive() }
        foreground = false
        await flushLiveReads()
        await netOpenChatChanged(nil)
        await engine.broadcastPresence()
        if left { await leaveSeenNotes() }
        return await mailbox.deposit(beforeSleep: true)
    }

    /// Die App ist vorn und zu sehen (nicht unter der App-Sperre): online, Neues im offenen Chat gilt als gelesen.
    public func didWake() async {
        foreground = true
        await reconnect()
        if let openChat, openChat.isNetChat { await netOpenChatChanged(openChat) }
        if let openChat, reading { await markRead(chat: openChat) }
    }

    /// Nur die Verbindungen aufwecken (Abruf im Hintergrund, Anruf-Push): niemand sieht hin – nichts gilt als gelesen, ich bin nicht online.
    public func reconnect() async {
        // Nach dem Ruhen sind Verbindungen oft tot, ohne dass es jemand merkte: still gewordene gleich neu aufbauen.
        await relay.reconnectQuiet()
        await engine.broadcastPresence()
        await refreshWanted()
    }

    /// Vor dem Start bekannt: im Hintergrund gestartet bzw. unter der App-Sperre.
    public func startUnseen() { foreground = false }

    /// Eigene Push-Adresse aus dem APNs-Geräte-Token: https://<APNs-Name des eigenen Nodes>/apns/<Token>. Ohne Node mit APNs
    /// keine. Neue Adresse: ins Postfach (der Node weckt) und ins Profil (Kontakte wecken selbst) – neue Profilversion.
    public func setPushToken(_ token: Data?) async {
        store.setSetting("apns.token", token?.hex)
        await updatePushEndpoint(await relay.connectedNodes)
    }

    /// Adresse an Token und verbundene Nodes anpassen (Transport/PushAddress.swift) – nach einem neuen Token und wenn ein Node kommt.
    private func updatePushEndpoint(_ nodes: [String: NodeInfo]) async {
        let own = Set(configuration.nodes.compactMap(NodeAddress.normalizeOwn))
        let endpoint = PushAddress.next(current: pushEndpoint, token: store.setting("apns.token"),
                                        offered: nodes.sorted { $0.key < $1.key }.flatMap { $0.value.apnsHosts },
                                        allConnected: nodes.count >= own.count)
        guard endpoint != pushEndpoint else { return }
        store.setSetting("push.endpoint", endpoint)
        store.setSetting("profile.version", String(max(Store.now(), profileVersion + 1)))
        await mailbox.setPush(endpoint)
        // Kontakte erfahren die Adresse mit dem nächsten Profil (profileIfNeeded) – gespeicherte gleich.
        var ids = [String]()
        for c in store.contacts() where c.saved && !c.blocked {
            if let more = try? await profileIfNeeded(c.key) { ids += more }
        }
        await engine.announce(ids)
    }

    public var pushEndpoint: String? { store.setting("push.endpoint") }

    public func setNodes(_ nodes: [String]) async {
        configuration.nodes = nodes
        await relay.setNodes(nodes)
        await announceMailboxes()
    }

    public var nodes: [String] { configuration.nodes }

    /// Port, auf dem im WLAN gelauscht wird – nil, solange (noch) nicht.
    public func lanPort() async -> UInt16? { await lan?.listeningPort }

    // ---------------------------------------------------------------- Profil

    public var profileName: String { store.setting("profile.name") ?? "" }

    var profileVersion: Int64 { Int64(store.setting("profile.version") ?? "") ?? 0 }

    public func setProfileName(_ name: String) {
        let clean = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        guard clean != profileName else { return }
        store.setSetting("profile.name", clean)
        // Wie SettingsRepository der App: neue Version = max(jetzt, alte + 1) – Empfänger übernehmen nur größere.
        store.setSetting("profile.version", String(max(Store.now(), profileVersion + 1)))
    }

    /// Eigene Kontaktkarte (QR-Code, Einladungslink).
    public func contactCard() -> ContactCard {
        ContactCard(key: myKey, name: profileName, nodes: advertisedNodes())
    }

    /// Eigene Nodes, die die App anderen nennt (NodeHints.advertised).
    func advertisedNodes() -> [String] {
        NodeAddress.clean(configuration.nodes.sorted(), allowLocal: configuration.allowLocalNodes)
    }

    func profilePayload(for recipient: String, intro: Bool) async -> ProfilePayload {
        var p = ProfilePayload(name: profileName, version: profileVersion, intro: intro, nodes: advertisedNodes(), mailboxes: await mailbox.hints(for: recipient))
        p.pushEndpoint = store.contact(recipient)?.blocked == true ? nil : pushEndpoint
        fillProfile(&p, for: recipient)
        return p
    }

    // ---------------------------------------------------------------- Kontakte

    public func contacts() -> [Contact] { store.contacts() }

    public func contact(_ key: String) -> Contact? { store.contact(key) ?? netContact(key) }

    /// Kontakt aus einer Karte speichern und sich vorstellen (Profil mit „hinzugefügt“). Liefert den Schlüssel (= Chat).
    /// [verified] = persönlich ausgetauscht (QR-Code mit der Kamera gescannt): gilt dann als verifiziert (AddContactScreen.onCard).
    @discardableResult
    public func addContact(_ card: ContactCard, verified: Bool = false) async throws -> String {
        guard card.key.isMeshKey, card.key != myKey else { throw ProtocolError("Ungültiger Schlüssel") }
        // Neuer Chat: mit der Standard-Nachrichtendauer beginnen (Privacy/Messenger+DefaultTimer.swift).
        let fresh = isNewChat(card.key)
        var c = store.contact(card.key) ?? Contact(key: card.key, name: String(card.name.prefix(Messenger.maxName)), saved: true, createdAt: Store.now())
        let wasSaved = c.saved && store.contact(card.key) != nil
        let released = c.blocked
        c.saved = true
        c.blocked = false
        if verified { c.verified = true }
        if c.name.isEmpty { c.name = String(card.name.prefix(Messenger.maxName)) }
        if !card.nodes.isEmpty && c.nodes.isEmpty { c.nodes = card.nodes }
        store.upsert(c)
        syncContact(c.key, saved: true, blocked: false, verified: verified ? true : nil) // Devices/Messenger+OwnSyncSend.swift
        if released { await blockChanged(c.key, false) }
        if !wasSaved { try await introduce(c.key) }
        if fresh { await applyDefaultTimer(c.key) }
        await contactsChanged()
        emit(.changed(chat: c.key))
        return c.key
    }

    /// Kontaktanfrage annehmen: speichern und vorstellen.
    public func acceptRequest(_ key: String) async throws {
        guard var c = store.contact(key) else { return }
        let released = c.blocked
        c.saved = true
        c.blocked = false
        store.upsert(c)
        syncContact(key, saved: true, blocked: false)
        if released { await blockChanged(key, false) }
        try await introduce(key)
        await contactsChanged()
        emit(.changed(chat: key))
    }

    public func setBlocked(_ key: String, _ blocked: Bool) async {
        guard var c = store.contact(key) else { return }
        guard c.blocked != blocked else { return }
        // Gespeichert bleibt er: Nach dem Freigeben ist alles wie vorher (ChatRepository.setBlocked).
        c.blocked = blocked
        store.upsert(c)
        syncContact(key, blocked: blocked)
        await blockChanged(key, blocked)
        emit(.changed(chat: nil))
    }

    /// Kontakt hier oder auf einem anderen eigenen Gerät blockiert bzw. freigegeben (ChatRepository.onBlockChanged).
    func blockChanged(_ key: String, _ blocked: Bool) async {
        if blocked {
            for pin in liveLocations() where pin.outgoing && pin.chat == key { await stopLiveLocation(pin.messageId, in: key) }
            // Laufende Status zurückziehen (Messenger+Status), Profil und Online-Status zurücknehmen und trennen (Messenger+Profile).
            await withdrawStories(from: key)
            await shutOut(key)
            // Feed: kein Folgen mehr, seine Beiträge verschwinden (Messenger+FeedExtras).
            feedBlocked(key)
        }
        await contactsChanged()
        if blocked { await engine.disconnect(key) }
        // Ohne Verbindung erfährt er es über das Profil: blockiert das eingeschränkte (ohne Bild und Info), freigegeben wieder das volle –
        // mit neuer Version, sonst nähme er es nicht an. Nur, wenn er es schon einmal hatte: ungefragt stellt man sich nicht vor.
        guard isPrimary, let c = store.contact(key), c.profileSentVersion > 0 else { return }
        bumpProfileVersion()
        guard let ids = try? await profileIfNeeded(key), !ids.isEmpty else { return }
        await engine.announce(ids)
        await refreshWanted()
    }

    public func rename(_ key: String, alias: String?) {
        guard var c = store.contact(key) else { return }
        c.alias = alias?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
        store.upsert(c)
        syncContact(key, alias: c.alias ?? "")
        emit(.changed(chat: key))
    }

    /// Sicherheitsnummer verglichen: bestätigt und damit auch gespeichert (ChatRepository.setVerified).
    public func markVerified(_ key: String) async {
        guard var c = store.contact(key) else { return }
        let fresh = !c.saved
        c.verified = true
        c.saved = true
        store.upsert(c)
        syncContact(key, saved: fresh ? true : nil, verified: true)
        emit(.changed(chat: key))
        guard fresh else { return }
        try? await introduce(key)
        await contactsChanged()
    }

    /// Sicherheitsnummer mit [key] (12 Fünfergruppen).
    public func safetyNumber(with key: String) throws -> [String] { try SafetyNumber.of(myKey, key) }

    func blockedKeys() -> Set<String> { Set(store.contacts().filter(\.blocked).map(\.key)) }

    /// Beobachtet werden alle nicht blockierten Kontakte (der Node meldet sie nur, wenn sie uns auch beobachten).
    func watchKeys() -> [String] { store.contacts().filter { !$0.blocked }.map(\.key) }

    func contactsChanged() async {
        let blocked = blockedKeys()
        let refused = refusedDevices(blocked)
        await engine.setRefused(refused)
        await relay.setRefused(refused)
        await relay.setWatch(watchKeys())
        await mailbox.setBlocked(blocked)
        // Neu gespeicherte bzw. entsperrte Kontakte bekommen die laufenden Status nachgeliefert (Messenger+Status).
        await statusContactsChanged()
    }

    @discardableResult
    func ensureContact(_ key: String, name: String = "") -> Contact {
        if let c = store.contact(key) { return c }
        let c = Contact(key: key, name: String(name.prefix(Messenger.maxName)), saved: false, createdAt: Store.now())
        store.upsert(c)
        return c
    }

    // ---------------------------------------------------------------- Chats

    public func chats() -> [ChatSummary] { mergeNetChats(mergeBroadcastChats(mergeGroupChats(store.chatSummaries()))) }

    /// Die neuesten [limit] Nachrichten eines Chats, älteste zuerst.
    public func messages(chat: String, limit: Int = 500) -> [ChatMessage] {
        BroadcastRules.isListId(chat) ? broadcastMessages(chat, limit: limit) : store.messages(chat: chat, limit: limit)
    }

    public func connectionStatus() async -> ConnectionStatus {
        let nodes = await relay.connectedNodes
        // Postfach ausgeschaltet (Transport/Messenger+Connections.swift): keins eingerichtet.
        let boxes = await mailbox.isEnabled ? nodes.filter { $0.value.hasMailbox }.keys.sorted() : []
        let linked = await engine.linkedKeys
        let online = privacy.canSeeOnline ? activeAccounts(of: linked) : []
        return ConnectionStatus(nodes: nodes.keys.sorted(), linked: linked, online: online, accounts: accounts(of: linked), mailboxNodes: boxes)
    }

    public func isOnline(_ key: String) async -> Bool {
        guard privacy.canSeeOnline else { return false }
        return activeAccounts(of: await engine.linkedKeys).contains(key)
    }

    /// Steht man im offenen Chat unten? Liest man weiter oben im Verlauf, bleibt Neues ungelesen, bis man wieder unten ist (LiveRead der
    /// App): Eine Lesebestätigung soll heißen, dass die Nachricht auf dem Bildschirm war.
    public func setReading(_ on: Bool, chat: String) async {
        guard openChat == chat, reading != on else { return }
        reading = on
        if on && foreground { await markRead(chat: chat) }
    }

    /// Hat man die Haupt-Timeline von [chat] gerade vor sich? Dann gilt Neues darin sofort als gelesen.
    func reads(_ chat: String) -> Bool { openChat == chat && foreground && reading }

    /// Chat [chat] ist offen (bzw. keiner): Eingehendes darin gilt sofort als gelesen, solange man unten steht ([setReading]).
    public func setOpenChat(_ chat: String?) async {
        openChat = chat
        reading = true
        await netOpenChatChanged(chat)
        await guestsMayChange()
        if let chat, foreground { await markRead(chat: chat) }
    }

    /// Textnachricht senden; liefert die Nachrichten-ID.
    @discardableResult
    public func sendText(_ text: String, to chat: String, replyTo: String? = nil) async throws -> String {
        try await send(OutgoingMessage(text: text, replyTo: replyTo), to: chat)
    }

    /// Nachricht mit allem, was Phase 1 kann: Antwort, Thread, Weitergeleitet, Linkvorschau, Umfrage. Selbstlöschend nach dem
    /// Timer des Chats. Liefert die ID.
    @discardableResult
    public func send(_ draft: OutgoingMessage, to chat: String) async throws -> String {
        var draft = draft
        // Im Thread geht das Antwortziel immer mit: echt oder als Rückfall auf die Wurzel für Geräte ohne Threads (replyFallback).
        if draft.replyTo == nil { draft.replyTo = draft.thread }
        if chat.isNetChat { return try await sendNet(draft, to: chat) }
        if BroadcastRules.isListId(chat) { return try await sendBroadcast(draft, list: chat) }
        try refuseBlocked(chat)
        let trimmed = draft.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || draft.image != nil, chat.isMeshKey || mayPostInGroup(chat) else { throw ProtocolError("Leere Nachricht") }
        let body = String(draft.text.prefix(Messenger.maxText))
        let id = UUID().uuidString.lowercased()
        let now = Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        if !isGroupChat(chat) { ensureContact(chat) }
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: now, status: .pending,
                                 read: true, replyTo: draft.replyTo, expiresAt: ttl > 0 ? now + ttl : 0, edited: false, deleted: false))
        store.setExtras(chat: chat, id: id, poll: draft.poll, link: draft.link, thread: draft.thread, forwarded: draft.forwarded)
        if let story = draft.sharedStory ?? draft.storyId { store.setStoryRef(chat: chat, id: id, storyId: story, shared: draft.sharedStory != nil) }
        store.updateChatSettings(chat) { $0.draft = "" }
        emit(.changed(chat: chat))
        if let image = draft.image { store.setImage(chat: chat, id: id, data: image, width: draft.imageWidth, height: draft.imageHeight) }
        var payload = MessagePayload(id: id, sentAt: now, text: draft.image != nil && body.isEmpty ? nil : body, replyTo: draft.replyTo, expiresInMs: ttl)
        payload.image = draft.image
        payload.imageWidth = draft.imageWidth
        payload.imageHeight = draft.imageHeight
        payload.forwarded = draft.forwarded
        payload.link = draft.link
        payload.poll = draft.poll
        payload.thread = draft.thread
        payload.replyFallback = draft.thread != nil && draft.replyTo == draft.thread
        payload.storyId = draft.storyId
        payload.sharedStory = draft.sharedStory
        if isGroupChat(chat) {
            try await sendGroupMessage(payload, draft: draft, chat: chat)
            return id
        }
        var ids = try await profileIfNeeded(chat)
        ids.append(try seal(.message(payload), to: chat, messageId: id))
        await engine.announce(ids)
        await refreshWanted()
        return id
    }

    /// Reagieren (leer = zurücknehmen).
    public func react(_ emoji: String, to messageId: String, in chat: String) async throws {
        // Dieselbe Regel wie beim Empfang: Was die anderen verwerfen, stünde sonst nur hier.
        guard ReactionRules.accepts(emoji) else { return }
        let now = Store.now()
        let undo = netUndo(chat, messageId)
        store.setReaction(chat: chat, messageId: messageId, from: chatSelfKey(chat), emoji: emoji, at: now)
        emit(.changed(chat: chat))
        try await sendControl(.reaction(messageId: messageId, emoji: emoji, at: now), to: chat, undo: undo)
    }

    /// Eigene Textnachricht bearbeiten; [mentions] = Erwähnungen im neuen Text (nur in Gruppen, Groups/Messenger+Mentions.swift).
    public func edit(_ messageId: String, in chat: String, text: String, mentions: [Mention] = []) async throws {
        if BroadcastRules.isListId(chat) { return try await editBroadcast(messageId, list: chat, text: text) }
        guard let m = store.message(messageId, chat: chat), m.outgoing, !m.deleted, m.poll == nil else { return }
        // Nach der Frist verwerfen die Empfänger die Änderung – dann stünde bei mir etwas anderes als bei ihnen.
        guard abilities(chat).canEdit(m) else { throw EditTooLate() }
        let body = store.netChat(chat).map { netText(text, $0) } ?? String(text.prefix(Messenger.maxText))
        guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, body != m.text || mentions != m.mentions else { return }
        let spans = allowsMentions(chat) ? Mention.clean(mentions, text: body) : []
        let undo = netUndo(chat, messageId)
        store.editOwn(chat: chat, id: messageId, text: body)
        if allowsMentions(chat) { store.setMentions(chat: chat, id: messageId, spans) }
        emit(.changed(chat: chat))
        try await sendControl(.edit(id: messageId, text: body, editedAt: nextEdit(messageId, in: chat), mentions: spans), to: chat, undo: undo)
    }

    /// Zeitpunkt für eine Bearbeitung, immer nach der vorigen (LogicalClock wie die App): Empfänger übernehmen nur eine neuere – zwei in
    /// derselben Millisekunde oder nach einer von einem eigenen Gerät mit vorgehender Uhr gingen sonst verloren.
    func nextEdit(_ messageId: String, in chat: String) -> Int64 {
        let at = LogicalClock.next(Store.now(), previous: store.editedAt(messageId))
        // In Netz-Chats zählt die Uhr des Netzes (applyNetEdit).
        if !chat.isNetChat { store.noteEdited(messageId, at: at) }
        return at
    }

    /// Eigene Nachrichten für alle löschen.
    public func deleteForAll(_ ids: [String], in chat: String) async throws {
        if BroadcastRules.isListId(chat) { return try await deleteBroadcast(ids, list: chat) }
        let can = abilities(chat)
        let own = ids.filter { store.message($0, chat: chat).map { $0.outgoing && (can.net == nil || can.canDeleteForAll($0)) } == true }
        guard !own.isEmpty else { return }
        store.deleteOwn(chat: chat, ids: own)
        withdrawEnvelopes(own, chat: chat)
        emit(.changed(chat: chat))
        for chunk in own.chunks(of: Messenger.maxDeleteIds) { try await sendControl(.delete(ids: chunk), to: chat) }
    }

    /// Nur auf diesem Gerät löschen.
    public func deleteForMe(_ ids: [String], in chat: String) {
        withdrawEnvelopes(ids, chat: chat)
        store.removeMessages(chat: chat, ids: ids)
        syncDeleteForMe(ids, chat: chat)
        emit(.changed(chat: chat))
    }

    /// An einen blockierten Kontakt geht nichts hinaus – auch nichts Geplantes, Weitergeleitetes oder aus einer Benachrichtigung.
    func refuseBlocked(_ chat: String) throws {
        if chat.isMeshKey, store.contact(chat)?.blocked == true { throw ProtocolError("Kontakt ist blockiert") }
    }

    /// Weiterleiten: als neue Nachricht mit „Weitergeleitet“ in die Ziel-Chats.
    public func forward(_ messageId: String, from chat: String, to targets: [String]) async throws {
        guard let m = store.message(messageId, chat: chat), !m.deleted, !m.text.isEmpty else { return }
        for target in targets {
            var d = OutgoingMessage(text: m.text)
            d.forwarded = true
            d.link = m.link
            try await send(d, to: target)
        }
    }

    /// In der Umfrage [pollId] abstimmen (vollständige Auswahl, leer = zurückziehen).
    public func vote(_ choices: [Int], poll pollId: String, in chat: String) async throws {
        let now = Store.now()
        let me = chatSelfKey(chat)
        let undo = netUndo(chat, pollId)
        guard store.setVote(chat: chat, pollId: pollId, voter: me, choices: choices, at: now) else { return }
        emit(.changed(chat: chat))
        let stored = store.message(pollId, chat: chat)?.votes[me]?.choices ?? []
        try await sendControl(.vote(pollId: pollId, choices: stored, at: now), to: chat, undo: undo)
    }

    /// Eigene Umfrage beenden – mit dem Endstand, den alle übernehmen.
    public func closePoll(_ pollId: String, in chat: String) async throws {
        guard let m = store.message(pollId, chat: chat), m.outgoing, m.poll != nil, !m.pollClosed else { return }
        let now = Store.now()
        store.closePoll(chat: chat, pollId: pollId, votes: m.votes, at: now)
        emit(.changed(chat: chat))
        let votes = m.votes.compactMap { key, v in Data(hex: key).map { PollVote(voter: $0, choices: v.choices, at: v.at) } }.sorted { $0.voter.hex < $1.voter.hex }
        try await sendControl(.pollClose(pollId: pollId, closedAt: now, votes: votes), to: chat)
    }

    /// Nachricht für beide anpinnen ([durationMs] > 0) bzw. lösen (0).
    public func pin(_ messageId: String, in chat: String, durationMs: Int64) async throws {
        // Höchstens drei, ältere Änderungen überholen nicht (Chats/Messenger+Pins.swift) – die eigene gilt immer, auch wenn die Uhr
        // eines anderen vorging.
        let at = max(Store.now(), (store.pinEntry(chat: chat, id: messageId)?.changedAt ?? 0) + 1)
        guard applyPin(chat: chat, id: messageId, durationMs: durationMs, at: at) else { return }
        emit(.changed(chat: chat))
        try await sendControl(.pin(messageId: messageId, durationMs: durationMs, at: at), to: chat)
    }

    /// Selbstlöschende Nachrichten im Chat an (Dauer in ms) bzw. aus (0) – gilt für beide Seiten.
    public func setTimer(_ ms: Int64, in chat: String) async throws {
        let now = ownEvents.timer(chat, fallback: Store.now())
        applyTimer(chat: chat, ms: ms, at: now, byMe: true)
        try await sendControl(.timer(disappearingMs: ms, at: now), to: chat)
    }

    /// Ablauf einer Nachricht ab [base]; die Dauer kommt vom Absender – ungekürzt liefe die Summe über (Absturz).
    static func expiry(from base: Int64, after ms: Int64) -> Int64 { ms > 0 ? base + min(ms, maxTimerMs) : 0 }

    /// a − b ohne Überlauf: Beide Zeitpunkte kommen vom Absender.
    static func difference(_ a: Int64, _ b: Int64) -> Int64 {
        let result = a.subtractingReportingOverflow(b)
        guard result.overflow else { return result.partialValue }
        return a > b ? .max : .min
    }

    func applyTimer(chat: String, ms: Int64, at sentAt: Int64, byMe: Bool) {
        // Wie die App: eine unmögliche Dauer gilt nicht; ein Zeitpunkt in der Zukunft sperrte sonst jede spätere Änderung.
        guard ms <= Messenger.maxTimerMs else { return }
        // Die eigene Uhr (ownEvents) darf dagegen vorgehen: Sie zählt über einen solchen alten Stand hinaus.
        let at = byMe ? sentAt : min(sentAt, Store.now())
        let current = store.chatSettings(chat)
        guard at == 0 || at >= current.timerAt, current.disappearingMs != ms else { return }
        store.updateChatSettings(chat) {
            $0.disappearingMs = max(0, ms)
            $0.timerAt = at
        }
        let now = Store.now()
        store.insert(ChatMessage(id: "timer-\(now)", chat: chat, outgoing: byMe, kind: .system, text: "timer:\(max(0, ms))", sentAt: now,
                                 receivedAt: now, status: .read, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        emit(.changed(chat: chat))
    }

    /// Steuerinhalt (Reaktion, Bearbeitung, Löschen …) an den Chat – wie die App als gewöhnlicher Umschlag.
    /// [undo]: worauf es zurückgeht, wenn ein Netz es ablehnt.
    func sendControl(_ payload: Payload, to chat: String, undo: NetOpUndo? = nil) async throws {
        if chat.isNetChat { return try await sendNetControl(payload, to: chat, undo: undo) }
        if isGroupChat(chat) { return try await sendGroupControl(payload, to: chat) }
        guard let c = store.contact(chat), !c.blocked else { return }
        let id = try seal(payload, to: chat, messageId: nil)
        await engine.announce([id])
        await refreshWanted()
    }

    // ---------------------------------------------------------------- Chat-Einstellungen, Entwürfe, Suche, Geplantes

    public func chatSettings(_ chat: String) -> ChatSettings { store.chatSettings(chat) }

    public func updateChat(_ chat: String, _ change: @Sendable (inout ChatSettings) -> Void) {
        let before = store.chatSettings(chat)
        store.updateChatSettings(chat, change)
        if chat.isNetChat { netChatSettingsChanged(chat, from: before) }
        syncChatSettings(chat, before: before)
        emit(.changed(chat: chat))
    }

    /// Entwurf im Eingabefeld, samt Erwähnungen („@Name“ in Gruppen).
    public func saveDraft(_ text: String, mentions: [Mention] = [], chat: String) {
        store.setSetting(Messenger.draftMentions + chat, mentions.isEmpty || text.isEmpty ? nil : (try? JSONEncoder().encode(mentions)).map { String(decoding: $0, as: UTF8.self) })
        guard store.chatSettings(chat).draft != text else { return }
        store.updateChatSettings(chat) { $0.draft = text }
        emit(.changed(chat: nil))
    }

    public func draft(_ chat: String) -> (text: String, mentions: [Mention]) {
        let text = store.chatSettings(chat).draft
        return (text, store.draftMentions(chat, text: text))
    }

    static let draftMentions = "draft.mentions."

    public func search(_ query: String, chat: String? = nil) -> [ChatMessage] { store.search(query, chat: chat) }

    public func image(of message: ChatMessage) -> Data? { store.image(chat: message.chat, id: message.id) }

    public func scheduled(chat: String? = nil) -> [ScheduledMessage] { store.scheduled(chat: chat) }

    /// Nachricht für später planen; sie geht um [at] hinaus (die App muss dann laufen, sonst beim nächsten Start).
    public func schedule(_ text: String, to chat: String, at: Int64) {
        store.schedule(ScheduledMessage(id: UUID().uuidString.lowercased(), chat: chat, text: text, sendAt: at))
        store.updateChatSettings(chat) { $0.draft = "" }
        emit(.changed(chat: chat))
    }

    public func cancelScheduled(_ id: String) {
        guard !isSendingScheduled(id) else { return }
        store.unschedule(id)
        removeScheduledFiles(id) // Kopien geplanter Medien (Chats/Messenger+ScheduledMedia.swift)
        emit(.changed(chat: nil))
    }

    /// Fällige geplante Nachrichten jetzt senden – Text samt Antwort und Erwähnungen, Medien (Chats/Messenger+ScheduledMedia.swift).
    public func sendDueScheduled() async {
        await sendDueScheduledMessages()
    }

    /// Ungelesenes im Chat als gelesen markieren und dem Absender bestätigen (Lesebestätigung). Annahme: Der MVP hat keinen
    /// Schalter für Lesebestätigungen und schickt sie immer; die App zeigt sie nur, wenn sie selbst welche sendet.
    public func markRead(chat: String) async {
        let ids = store.markRead(chat: chat)
        guard !ids.isEmpty else { return }
        emit(.changed(chat: chat))
        syncRead(chat: chat, ids: ids)
        if chat.isNetChat { return await sendNetRead(chat) }
        if isGroupChat(chat) { return await sendGroupReadReceipts(chat, ids: ids) }
        guard let c = store.contact(chat), !c.blocked else { return }
        await sendReadReceipts(ids, to: chat)
    }

    /// Lesebestätigungen an einen Kontakt, je Nachricht höchstens so viele, wie die Gegenseite annimmt.
    func sendReadReceipts(_ ids: [String], to chat: String) async {
        let now = Store.now()
        let sealed = ids.chunks(of: Messenger.maxReadIds).compactMap { try? seal(.readReceipt(ids: $0, at: now), to: chat, messageId: receiptTag) }
        guard !sealed.isEmpty else { return }
        await engine.announce(sealed)
        await refreshWanted()
    }

    public func sendTyping(to chat: String, typing: Bool) async {
        // Tipp-Anzeige abgeschaltet (Privacy/Messenger+Privacy.swift): nichts senden.
        guard sendsTyping else { return }
        await sendTypingSignal(to: chat, typing: typing, recording: false)
    }

    /// „Tippt …“ bzw. „nimmt auf …“: im Einzelchat ans Gegenüber, in der Gruppe an alle Mitglieder, im Netz-Chat an die Bridge. Läuft über
    /// direkte Verbindungen mit der eigenen Identität – als Pseudonym deshalb nie.
    func sendTypingSignal(to chat: String, typing: Bool, recording: Bool) async {
        if chat.isNetChat { return await sendNetTyping(chat, typing: typing, recording: recording) }
        guard !BroadcastRules.isListId(chat) else { return }
        guard isGroupChat(chat) else { return await engine.sendTyping(to: [chat], TypingSignal(typing: typing, recording: recording)) }
        guard let g = store.group(chat), g.active, !g.anonymous else { return }
        let members = Set(store.groupMembers(chat).map(\.key)).subtracting([myKey])
        await engine.sendTyping(to: members, TypingSignal(typing: typing, groupId: chat, recording: recording))
    }

    // ---------------------------------------------------------------- Versiegeln

    /// Inhalt an [recipient] versiegeln und als eigenen Umschlag ablegen (verschickt wird mit [MeshEngine.announce]). [sender]: ein
    /// Pseudonym (anonyme Gruppe, Groups/Pseudonyms.swift) statt der Hauptidentität – dann nie ins Postfach. [fan]: derselbe Inhalt
    /// geht an mehrere – zusätzlich für die Sammel-Ablage merken (Fan/Messenger+Fan.swift), nie für Pseudonyme.
    func seal(_ payload: Payload, to recipient: String, messageId: String?, ttlMs: Int64 = Envelope.ttlMs, from sender: KeyPair? = nil,
              fan: Bool = false) throws -> String {
        // Lesebestätigungen aus: Bestätigungen gar nicht erst versiegeln (Privacy/Messenger+Privacy.swift).
        try checkPrivacy(payload)
        if let sender, sender != identity {
            // Pseudonym (anonyme Gruppe): direkt an den Schlüssel, ohne Geräte-Hülle, nie ins Postfach und nie in die
            // Sammel-Ablage (Outbox.sealDirect mit fremdem Absender: DeliveryTargets.single).
            guard let key = Data(hex: recipient), key.count == 32 else { throw ProtocolError("Kein MeshUp-Schlüssel") }
            let now = Store.now()
            let sealed = try EnvelopeCrypto.seal(sender: sender, recipientKey: key, payload: try payload.encode(), createdAt: now, ttlMs: ttlMs)
            // Zufälliger Start-Hop: ein Umschlag mit 0 Hops verriete sonst, wer ihn geschrieben hat (Outbox.INITIAL_HOPS).
            let e = sealed.envelope.withHops(Int.random(in: 0..<4))
            try store.insert(StoredEnvelope(
                id: e.idHex, tag: e.tag.hex, ackHash: e.ackHash.hex, createdAt: e.createdAt, expiresAt: e.expiresAt, hops: e.hops,
                data: e.encode(), recipient: recipient, messageId: messageId, storedAt: now, transmitted: false, mailbox: MailboxState.never
            ))
            return e.idHex
        }
        // Je Gerät des Empfängers, über das Hauptgerät bzw. gespiegelt an die eigenen Geräte (Devices/Messenger+DeviceRouting.swift);
        // [fan]: je Gerät zusätzlich für die Sammel-Ablage merken (Fan/Messenger+Fan.swift).
        return try sealRouted(payload, to: recipient, messageId: messageId, ttlMs: ttlMs, fan: fan)
    }

    /// Eigenes Profil, falls [recipient] es in dieser Version noch nicht hat (Outbox.profileIfNeeded).
    func profileIfNeeded(_ recipient: String) async throws -> [String] {
        guard var c = store.contact(recipient), c.profileSentVersion < profileVersion else { return [] }
        let id = try seal(.profile(await profilePayload(for: recipient, intro: false)), to: recipient, messageId: nil)
        c.profileSentVersion = profileVersion
        store.upsert(c)
        return [id]
    }

    /// Vorstellung nach dem Hinzufügen – immer, auch wenn das Profil schon bekannt ist (Outbox.introduce). [viaGroup] = als
    /// Kontaktanfrage aus dieser MeshUp-Gruppe heraus (Contacts/ContactRequests.swift).
    func introduce(_ recipient: String, viaGroup: String? = nil) async throws {
        var profile = await profilePayload(for: recipient, intro: true)
        profile.viaGroup = viaGroup
        let id = try seal(.profile(profile), to: recipient, messageId: nil)
        if var c = store.contact(recipient) {
            c.profileSentVersion = profileVersion
            store.upsert(c)
        }
        await engine.announce([id])
        await refreshWanted()
    }

    /// Eigene Postfächer haben sich geändert (eingerichtet, anderer Node): den Kontakten ein kleiner Hinweis (Payload.Nodes).
    private func announceMailboxes() async {
        let version = Store.now()
        var ids = [String]()
        var done = Set<String>()
        for c in store.contacts() where !c.blocked && c.profileSentVersion > 0 {
            let hint = NodesPayload(nodes: advertisedNodes(), version: version, mailboxes: await mailbox.hints(for: c.key))
            if let id = try? seal(.nodes(hint), to: c.key, messageId: receiptTag) { ids.append(id) }
            done.insert(c.key)
        }
        // Admins, denen wir das Postfach genannt haben (Fan/Messenger+Fan.swift): auch ohne Profil.
        for a in hintedAdmins() where !done.contains(a) && store.contact(a)?.blocked != true {
            let hint = NodesPayload(nodes: advertisedNodes(), version: version, mailboxes: await mailbox.hints(for: a))
            if let id = try? seal(.nodes(hint), to: a, messageId: receiptTag) { ids.append(id) }
        }
        await engine.announce(ids)
    }

    /// Wer etwas Wartendes hat und nicht verbunden ist: zu ihm fragt der Node einen Tunnel an.
    func refreshWanted() async {
        let linked = await engine.linkedKeys
        // Auch zu Kontakten, von denen eine Datei geladen wird (Media/FileTransfers).
        await relay.setWanted(store.wantedRecipients(now: Store.now()).union(await fileSources()).subtracting(linked))
        await guestsMayChange()
    }

    // ---------------------------------------------------------------- MeshEngineDelegate

    func currentHello() async -> Hello {
        // Info und Prüfsummen der Bilder nach Datenschutz, „reicht für andere weiter“ nach Einstellung (Messenger+Profile).
        var hello = profileHello()
        applyDeviceHello(&hello)
        return hello
    }

    func peerConnected(_ key: String, hello: Hello) async -> Bool {
        noteDeviceHello(key, hello)
        notePeerFeatures(key, hello.features)
        // Verbunden ist ein Gerät; Name, Info und Bilder gehören seinem Konto (Contacts/Messenger+Presence.swift).
        if belongsToBlocked(key, hello: hello) { return false }
        let key = store.accountOf(key)
        guard let c = store.contact(key) else { return true }
        let name = String(hello.name.prefix(Messenger.maxName))
        var changed = applyHelloProfile(key, hello)
        if !name.isEmpty && name != c.name {
            var u = c
            u.name = name
            store.upsert(u)
            changed = true
        }
        if changed { emit(.changed(chat: key)) }
        return true
    }

    func peersChanged(_ keys: Set<String>) async {
        dropPresence(except: keys)
        dropNetPresence(linked: keys)
        await files.peersChanged(keys)
        await callsPeersChanged(keys)
        await devicesPeersChanged(keys)
        await refreshWanted()
        emit(.connectivity(await connectionStatus()))
    }

    func envelopeSent(_ id: String, direct: Bool) async {
        await noteEnvelopeSent(id, direct: direct)
        await envelopeLeft(id)
    }

    /// Auf dem Weg = ein Haken: übergeben, zum Weiterreichen mitgegeben oder im Postfach abgelegt.
    private func envelopeLeft(_ id: String) async {
        // Je Gerät versiegelt: Status gilt dem Konto (Devices/Messenger+DeviceRouting.swift).
        guard let e = store.envelope(id).map({ accountEnvelope($0) }), let messageId = e.messageId, messageId != receiptTag, messageId != seenTag else { return }
        if groupEnvelopeStatus(e, .sent) { return }
        store.raiseStatus(chat: e.recipient, ids: [messageId], to: .sent)
        emit(.changed(chat: e.recipient))
    }

    func envelopeDelivered(_ raw: StoredEnvelope) async {
        deviceEnvelopeDelivered(raw)
        let e = accountEnvelope(raw)
        noteEnvelopeDelivered(e)
        if let messageId = e.messageId, messageId != receiptTag, messageId != seenTag, !groupEnvelopeStatus(e, .delivered) {
            store.raiseStatus(chat: e.recipient, ids: [messageId], to: .delivered)
            emit(.changed(chat: e.recipient))
        }
        await refreshWanted()
    }

    /// Im Postfach abgelegt = ✓ wie „an ein Gerät übergeben“.
    private func envelopeDeposited(_ id: String) async {
        await noteEnvelopeSent(id, deposited: true)
        await envelopeLeft(id)
    }

    func presence(for key: String) async -> PresenceSignal? {
        // „Online“ und „zuletzt online“ nach Datenschutz (Privacy/Messenger+Privacy.swift).
        privacyPresence(for: key)
    }

    func peerPresence(_ key: String, _ signal: PresenceSignal) async {
        presence[key] = signal
        // Ohne Angabe teilt er „zuletzt online“ nicht (mehr).
        noteLastSeen(key, at: signal.lastActiveAgoMs.map { Store.now() - max(0, $0) } ?? 0)
        emit(.changed(chat: store.accountOf(key)))
        emit(.connectivity(await connectionStatus()))
    }

    func peerTyping(_ key: String, _ signal: TypingSignal) async {
        let account = store.accountOf(key)
        if let group = signal.groupId {
            // Nur von Mitgliedern – sonst könnte jeder Kontakt in jeder Gruppe „tippen“.
            guard store.group(group)?.active == true, store.groupMembers(group).contains(where: { $0.key == account }) else { return }
            setTyping(group, user: account, typing: signal.typing, recording: signal.recording)
        } else {
            setTyping(account, user: account, typing: signal.typing, recording: signal.recording)
        }
    }

    /// Wer in einem Chat gerade tippt bzw. eine Sprachnachricht aufnimmt.
    public struct Typist: Equatable, Sendable {
        /// Schlüssel des Mitglieds bzw. Kontakts; in Netz-Gruppen dessen Kennung im Netz, leer = unbekannt.
        public var key: String
        public var recording: Bool
        var until: Date
    }

    public func typists(_ chat: String) -> [Typist] {
        (typing[chat] ?? [:]).values.filter { $0.until > Date() }.sorted { $0.key < $1.key }
    }

    public func isTyping(_ chat: String) -> Bool { !typists(chat).isEmpty }

    /// Nimmt in [chat] gerade jemand eine Sprachnachricht auf?
    public func isRecording(_ chat: String) -> Bool { typists(chat).contains(where: \.recording) }

    /// Bleibt das nächste Lebenszeichen aus, endet die Anzeige nach [ttl] von selbst.
    func setTyping(_ chat: String, user: String, typing on: Bool, recording: Bool, ttl: TimeInterval = 6) {
        // Ohne Namen beendet (Netz): dann tippt dort niemand mehr.
        if !on && user.isEmpty { typing[chat] = nil } else {
            typing[chat, default: [:]][user] = on ? Typist(key: user, recording: recording, until: Date().addingTimeInterval(ttl)) : nil
        }
        emit(.typing(chat: chat, typing: isTyping(chat)))
        guard on else { return }
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(ttl * 1_000_000_000) + 20_000_000)
            await self?.expireTyping(chat)
        }
    }

    private func expireTyping(_ chat: String) {
        guard let users = typing[chat] else { return }
        let left = users.filter { $0.value.until > Date() }
        guard left.count != users.count else { return }
        typing[chat] = left.isEmpty ? nil : left
        emit(.typing(chat: chat, typing: !left.isEmpty))
    }

    func peerProfile(_ device: String, _ profile: LinkProfile) async {
        if isOwnDevice(device) { return }
        let key = store.accountOf(device)
        guard var c = store.contact(key) else { return }
        if !profile.name.isEmpty {
            c.name = String(profile.name.prefix(Messenger.maxName))
            store.upsert(c)
        }
        _ = applyLinkProfile(key, profile, primary: device == key)
        emit(.changed(chat: key))
    }

    func linkProfile(for key: String) async -> LinkProfile {
        ownLinkProfile(for: key)
    }

    func envelopeOpened(sender: String, payload: Data, arrival: EnvelopeArrival) async throws {
        var content: Payload
        do {
            content = try Payload.decode(payload)
        } catch {
            log.warning("Unlesbarer Inhalt von \(String(sender.prefix(8)), privacy: .public): \(String(describing: error), privacy: .public)")
            return
        }
        // An ein eigenes Pseudonym: nur, was zu dessen Gruppe gehört (Groups/Pseudonyms.swift) – ohne Mehrgeräte-Hülle.
        if let recipient = arrival.recipient, recipient != myKey {
            return try await onPseudonymContent(sender, content, recipient: recipient, arrival: arrival, raw: payload)
        }
        // Mehrgeräte-Hülle: der Inhalt steckt darin (verschachtelt nie).
        if case .multiDevice(let listVersion, let inner, let features) = content {
            guard let unwrapped = try? Payload.decode(inner) else { return }
            if case .multiDevice = unwrapped { return }
            content = unwrapped
            // Fähigkeiten, eigene Geräte, Weitergabe an Zweitgeräte (Devices/Messenger+OwnSync.swift).
            if try await multiDeviceOpened(sender, content, inner: inner, listVersion: listVersion, features: features, arrival: arrival) { return }
        } else if try await plainOpened(sender, content, raw: payload, arrival: arrival) {
            return
        }
        // Sammel-Ablage: Der Inhalt liegt im Blob, der mit dem Umschlag aus dem Postfach kam (Fan/Messenger+Fan.swift).
        if case .shared(let s) = content { return try await onShared(sender, s, arrival: arrival) }
        if isMine(sender) { return }
        if let c = store.contact(sender), c.blocked {
            // Einzelnachricht: nicht quittieren – bei ihm bleibt es bei einem Haken. Alles andere still verwerfen.
            if case .message(let m) = content, m.groupId == nil { throw EnvelopeRefused() }
            return
        }
        if try await groupContent(sender, content) { return }
        switch content {
        case .message(let m): try await onMessage(sender, m, arrival: arrival)
        case .readReceipt(let ids, let at):
            // Wer selbst keine Lesebestätigungen sendet, sieht auch keine (Privacy/).
            guard acceptsReceipts else { return }
            noteRead(sender, ids: ids, at: at)
            if store.markReadByPeer(chat: sender, ids: Array(ids.prefix(500))) { emit(.changed(chat: sender)) }
        case .profile(let p): onProfile(sender, p)
        case .nodes(let n): onNodes(sender, n)
        case .lastSeen(let at):
            // 0 = er teilt es nicht mehr.
            noteLastSeen(sender, at: at)
        case .route(let entries): await onRoute(sender, entries)
        case .delete(let ids):
            store.deleteMessages(chat: sender, ids: ids)
            emit(.changed(chat: sender))
        case .edit: try directChange(sender, content)
        case .reaction(let messageId, let emoji, let groupId, let at):
            guard groupId == nil, ReactionRules.accepts(emoji) else { return }
            // Mit Benachrichtigung bei Reaktionen auf eigene Nachrichten (Notifications/ReactionNotice.swift).
            if applyReaction(chat: sender, messageId: messageId, from: sender, emoji: emoji, at: at) { emit(.changed(chat: sender)) }
        case .vote(let pollId, let choices, let groupId, let at):
            guard groupId == nil else { return }
            if store.setVote(chat: sender, pollId: pollId, voter: sender, choices: choices, at: at) { emit(.changed(chat: sender)) }
        case .pollClose: try directChange(sender, content)
        case .timer(let groupId, let disappearingMs, let at):
            guard groupId == nil else { return }
            applyTimer(chat: sender, ms: disappearingMs, at: at, byMe: false)
        case .pin(let messageId, let durationMs, let groupId, let at):
            guard groupId == nil else { return }
            if applyPin(chat: sender, id: messageId, durationMs: durationMs, at: at, by: displayName(sender)) { emit(.changed(chat: sender)) }
        case .addLinkPreview(let id, let link):
            guard link.url.hasPrefix("https://") || link.url.hasPrefix("http://") else { return }
            if store.addLinkPreview(chat: sender, id: id, link: link, own: false) { emit(.changed(chat: sender)) }
        case .group(let p): try await onGroupPayload(sender, p, arrival: arrival)
        case .media(let p): try await onMediaPayload(sender, p, arrival: arrival)
        case .status(let p): try await onStatusPayload(sender, p, arrival: arrival)
        case .call(let p): try await onCallPayload(sender, p, arrival: arrival)
        case .device(let p): try await onDevicePayload(sender, p, arrival: arrival)
        case .community(let p): try await onCommunityPayload(sender, p, arrival: arrival)
        case .feed(let p): try await onFeedPayload(sender, p, arrival: arrival)
        case .net(let p): try await onNetPayload(sender, p, arrival: arrival)
        case .multiDevice, .shared, .unknown:
            // Wie ältere Versionen der App: unbekannte Inhalte still verwerfen – der Umschlag wird trotzdem quittiert.
            break
        }
    }

    /// Bearbeitung bzw. Umfrage-Ende im Einzelchat mit [sender] – auch nachgeholt, wenn es vor der Nachricht kam ([applyEarly]).
    func directChange(_ sender: String, _ content: Payload) throws {
        switch content {
        case .edit(let id, let text, let editedAt, _):
            // Beide Zeitpunkte stammen aus der Uhr des Absenders – das Zeitfenster lässt sich also prüfen. Kommen zwei Bearbeitungen
            // vertauscht an, gilt die neuere. Was noch gar nicht hier ist, hat sich onGroupEdit schon gemerkt.
            guard let m = store.message(id, chat: sender), !m.outgoing, !m.deleted, m.kind == .text, m.poll == nil,
                  Messenger.difference(editedAt, m.sentAt) <= Messenger.editWindowMs + 60_000, editedAt > store.editedAt(id) else { return }
            let body = String(text.prefix(Messenger.maxText))
            guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
            store.editMessage(chat: sender, id: id, text: body)
            store.noteEdited(id, at: editedAt)
            emit(.changed(chat: sender))
        case .pollClose(let pollId, let groupId, let closedAt, let votes):
            // Nur der Ersteller beendet: im Einzelchat eine Umfrage des Absenders.
            guard groupId == nil else { return }
            guard let poll = store.message(pollId, chat: sender) else { return try rememberEarlyPollClose(sender, content) }
            guard !poll.outgoing, poll.poll != nil else { return }
            var final = [String: ChatMessage.Vote]()
            for v in votes where v.voter.count == 32 { final[v.voter.hex] = .init(choices: v.choices, at: v.at) }
            store.closePoll(chat: sender, pollId: pollId, votes: final, at: closedAt)
            emit(.changed(chat: sender))
        default: break
        }
    }

    func onMessage(_ sender: String, _ m: MessagePayload, arrival: EnvelopeArrival) async throws {
        guard m.id.range(of: Messenger.messageId, options: .regularExpression) != nil else { return }
        // Einladung in eine MeshUp-Community: eine Anfrage im Reiter „Communitys“, keine Nachricht im Chat (Community/).
        if m.communityInvite != nil && m.groupId == nil { return onCommunityInvite(sender, m) }
        // Gruppen kennt der MVP nicht. Annahme: Gruppennachrichten kommen nur, wenn man Mitglied ist – das geht hier nicht;
        // käme doch eine, wird sie verworfen und (wie unbekannte Inhalte in der App) trotzdem quittiert.
        guard m.groupId == nil else { return }
        // „Für alle gelöscht“ war schneller hier als die Nachricht selbst: gar nicht erst übernehmen (Chats/EarlyChanges.swift).
        if store.earlyDeleted(sender: sender, id: m.id) { return }
        let now = Store.now()
        // Medien (Media/Messenger+Media.swift): prüfen, Einmal-Medium auspacken, Datei-Angebot übernehmen; nil = verwerfen.
        guard let incoming = await incomingMedia(sender, m, now: now) else { return }
        let contact = ensureContact(sender)
        let kind: MessageKind
        // Was der Kern noch nicht kennt, zeigt er als Hinweis – eine Bildunterschrift bleibt als Text dabei.
        let text = String((incoming.text ?? m.text ?? "").prefix(Messenger.maxText))
        kind = m.unsupported.isEmpty ? .text : .unsupported
        // Live gehörter Funkspruch (Calls/RadioManager): still und als gehört.
        let heardLive = radioHeardLive(m, incoming)
        // Auf einem anderen eigenen Gerät schon gelesen bzw. gelöscht (Devices/Messenger+OwnSyncSend.swift).
        let ahead = ownArrival(m.id)
        if ahead.drop { return }
        // Thread geprüft und nie verschachtelt, Rückfall-Antwort auf die Wurzel (Chats/ThreadRules.swift).
        let (thread, replyTo) = incomingThread(m, chat: sender, id: m.id)
        // Thread-Antworten liest erst der offene Thread (Chats/Messenger+Chats.swift), nicht die Haupt-Timeline.
        let read = (reads(sender) && thread == nil) || heardLive || ahead.read
        let inserted = try store.insertNew(ChatMessage(
            id: m.id, chat: sender, outgoing: false, kind: kind, text: text, sentAt: m.sentAt,
            receivedAt: store.arrivalTime(chat: sender, now: now), status: .delivered,
            read: read, replyTo: replyTo, expiresAt: Messenger.expiry(from: now, after: m.expiresInMs), edited: false, deleted: false
        ))
        guard inserted else { return }
        let link = m.link.flatMap { $0.url.hasPrefix("https://") || $0.url.hasPrefix("http://") ? $0 : nil }
        let poll = m.poll.flatMap { p in (m.text ?? "").isEmpty || p.options.count < 2 ? nil : PollInfo(options: Array(p.options.prefix(12)), multiple: p.multiple, endsAt: p.endsAt) }
        if poll != nil || link != nil || thread != nil || m.forwarded {
            store.setExtras(chat: sender, id: m.id, poll: poll, link: link, thread: thread, forwarded: m.forwarded)
        }
        // Antwort auf einen eigenen Status bzw. geteilter Status (Messenger+Status).
        noteStoryRef(sender, m)
        // Foto: höchstens so groß wie ein Umschlag es zulässt (die App schickt bis 400 KiB).
        if let image = m.image, image.count <= Envelope.maxSize {
            store.setImage(chat: sender, id: m.id, data: image, width: m.imageWidth, height: m.imageHeight)
        }
        await applyIncomingMedia(sender, m.id, incoming, now: now)
        ownArrived(chat: sender, id: m.id, ahead)
        if heardLive { markRadioHeard(chat: sender, id: m.id) }
        // Bearbeitet bzw. beendet, bevor sie hier ankam: gleich in der neuen Fassung.
        let edited = try await applyEarly(sender, id: m.id, stored: m.id, chat: sender)
        emit(.changed(chat: sender))
        if !read && !store.chatSettings(sender).muted && !DeviceBridge.quiet {
            let preview = m.poll != nil ? "📊 " + (edited ?? text) : (edited ?? incoming.preview ?? text)
            emit(.incoming(chat: sender, messageId: m.id, sender: contact.displayName, preview: ThreadRules.preview(preview, thread: thread)))
        }
        // Weitergereicht bzw. aus dem Postfach angekommen: dem Absender den Weg melden (mit Quittung, wenn aus dem Postfach).
        if contact.saved && (!arrival.fromSender || arrival.mailbox) { reportRoute(sender, arrival) }
        if read && !ahead.read { readAlong(sender, id: m.id) }
        if read, let id = try? seal(.readReceipt(ids: [m.id], at: now), to: sender, messageId: receiptTag) {
            await engine.announce([id])
        }
    }

    private func onProfile(_ sender: String, _ p: ProfilePayload) {
        let existed = store.contact(sender) != nil
        var c = ensureContact(sender, name: p.name)
        if p.version > c.profileVersion || c.name.isEmpty {
            c.name = String(p.name.prefix(Messenger.maxName))
            c.profileVersion = p.version
            applyProfilePayload(sender, p)
        }
        // Hat uns gerade hinzugefügt und steht schon bei uns: jetzt darf er die laufenden Status sehen (Messenger+Status).
        if p.intro && c.saved && !c.blocked { Task { await self.shareActiveStories(with: sender) } }
        if p.nodes != nil || p.mailboxes != nil, store.acceptNodes(of: sender, version: p.version) {
            if let nodes = p.nodes { c.nodes = NodeAddress.clean(nodes, allowLocal: configuration.allowLocalNodes) }
            if let hints = p.mailboxes { c.mailboxes = cleanHints(hints) }
        }
        store.upsert(c)
        if p.intro && !c.saved && (!existed || store.messages(chat: sender, limit: 1).isEmpty) {
            // Kontaktanfrage: Chat mit Hinweis anlegen (mit „Hinzufügen/Blockieren“) – samt Herkunft (Gruppe bzw. Verzeichnis).
            let now = Store.now()
            let id = "intro-\(now)", text = introSystemText(sender, p)
            store.insert(ChatMessage(id: id, chat: sender, outgoing: false, kind: .system, text: text, sentAt: now, receivedAt: now,
                                     status: .delivered, read: false, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
            if !DeviceBridge.quiet { emit(.incoming(chat: sender, messageId: id, sender: c.displayName, preview: text)) }
        }
        emit(.changed(chat: sender))
        Task { await self.contactsChanged() }
    }

    private func onNodes(_ sender: String, _ n: NodesPayload) {
        guard var c = store.contact(sender), store.acceptNodes(of: sender, version: n.version) else { return }
        c.nodes = NodeAddress.clean(n.nodes, allowLocal: configuration.allowLocalNodes)
        if let hints = n.mailboxes { c.mailboxes = cleanHints(hints) }
        store.upsert(c)
    }

    /// Gültige Postfach-Hinweise: Node vereinheitlicht, Kennung, Label und Token je 16 Byte; je Node einer, höchstens drei.
    func cleanHints(_ hints: [MailboxHint]) -> [MailboxHint] {
        var out = [MailboxHint]()
        for h in hints where h.id.count == 16 && h.label.count == 16 && h.token.count == 16 {
            guard let node = NodeAddress.normalize(h.node, allowLocal: configuration.allowLocalNodes), !out.contains(where: { $0.node == node }) else { continue }
            out.append(MailboxHint(node: node, id: h.id, label: h.label, token: h.token, shared: h.shared))
            if out.count == NodeAddress.maxPerPeer { break }
        }
        return out
    }

    /// Zustellweg vom Empfänger: Aus dem Postfach Abgeholtes bringt sein Quittungsgeheimnis mit – an die Engine wie DONE.
    private func onRoute(_ sender: String, _ entries: [RouteInfo]) async {
        var acks = [(String, Data)]()
        for e in entries.prefix(200) where e.via == RouteInfo.Via.mailbox && e.envelope.count == 16 {
            guard let ack = e.ack, ack.count == 32, let stored = store.envelope(e.envelope.hex), stored.recipient == sender else { continue }
            acks.append((e.envelope.hex, ack))
        }
        if !acks.isEmpty { await engine.confirmAcks(acks) }
        noteRoute(sender, entries)
    }

    /// Zustellweg-Meldungen an Absender, gesammelt je Absender (RouteReports): Bringt der Node mehrere auf einmal, geht nur
    /// eine Meldung zurück.
    func reportRoute(_ sender: String, _ arrival: EnvelopeArrival) {
        guard let id = Data(hex: arrival.envelopeId) else { return }
        let info = arrival.mailbox
            ? RouteInfo(envelope: id, via: RouteInfo.Via.mailbox, hops: arrival.hops, ack: arrival.ack)
            : RouteInfo(envelope: id, via: arrival.via.deliveryPath, hops: arrival.hops)
        let first = pendingRoutes[sender] == nil
        pendingRoutes[sender, default: []].append(info)
        guard first else { return }
        Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            await self.flushRoutes(sender)
        }
    }

    private func flushRoutes(_ sender: String) async {
        guard let entries = pendingRoutes.removeValue(forKey: sender), !entries.isEmpty else { return }
        if let id = try? seal(.route(Array(entries.prefix(200))), to: sender, messageId: receiptTag, ttlMs: Messenger.routeTtlMs) {
            await engine.announce([id])
            await refreshWanted()
        }
    }

    // ---------------------------------------------------------------- Postfach und Aufräumen

    private func nodesChanged(_ nodes: [String: NodeInfo]) async {
        // Eine Push-Adresse gibt es erst mit einem Node, der APNs anbietet – nachholen, sobald er verbunden ist.
        await updatePushEndpoint(nodes)
        await mailbox.setPush(pushEndpoint)
        await mailbox.nodesChanged(nodes)
        await refreshWanted()
        emit(.connectivity(await connectionStatus()))
    }

    private func mailboxNews(_ node: String) async {
        await mailbox.fetch(node)
    }

    /// Notification Service Extension: verbinden, das eigene Postfach leeren (das Einrichten holt ab, was liegt), Zustellwege
    /// melden, Wartendes ablegen und wieder trennen – höchstens [timeout] Sekunden. Liefert, ob ein Node mit Postfach erreicht
    /// wurde. Neue Nachrichten kommen wie sonst als [MessengerEvent.incoming].
    @discardableResult
    public func fetchOnce(timeout: TimeInterval) async -> Bool {
        await start()
        let deadline = Date().addingTimeInterval(timeout)
        var reached = false
        while Date() < deadline {
            if await mailbox.settled(await relay.connectedNodes) {
                reached = true
                break
            }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        // Wer gerade online ist, stellt vielleicht direkt per Tunnel zu – kurz zuhören.
        if reached { try? await Task.sleep(nanoseconds: UInt64(min(1.5, max(0, deadline.timeIntervalSinceNow)) * 1_000_000_000)) }
        for sender in Array(pendingRoutes.keys) { await flushRoutes(sender) }
        _ = await mailbox.deposit(beforeSleep: true)
        await stop()
        return reached
    }

    /// Share Extension: verbinden, kurz auf direkte Zustellung warten (Empfänger online), den Rest ins Postfach legen und wieder
    /// trennen – höchstens [timeout] Sekunden. Liefert, ob alles übertragen oder abgelegt ist.
    @discardableResult
    public func deliverOnce(timeout: TimeInterval) async -> Bool {
        await start()
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline, await relay.connectedNodes.isEmpty {
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        await refreshWanted()
        let direct = min(deadline, Date().addingTimeInterval(4))
        while Date() < direct, !store.unsentRecipients(now: Store.now()).isEmpty {
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        _ = await mailbox.deposit(beforeSleep: true)
        let waiting = !store.unsentRecipients(now: Store.now()).isEmpty
        await stop()
        return !waiting
    }

    /// Die App handelt im Hintergrund (Antwort oder „Als gelesen“ aus der Benachrichtigung, Kurzbefehl) und schläft gleich wieder:
    /// zustellen, was seit [since] zu senden ist, und so lange warten – höchstens [timeout] Sekunden. Anders als [deliverOnce] läuft
    /// der Kern schon, womöglich mit Verbindungen von vor dem Schlaf: Die werden erst geprüft. Liefert, ob alles quittiert ist oder im
    /// Postfach liegt.
    @discardableResult
    public func deliverNow(since: Int64, timeout: TimeInterval = 20) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        var left = store.undelivered(since: since, now: Store.now())
        guard running, left > 0 else { return left == 0 }
        async let nodes: Void = relay.wake(within: 2)
        async let peers: Void = engine.dropSilent(within: 3)
        _ = await (nodes, peers)
        while Date() < deadline, await relay.connectedNodes.isEmpty, await engine.linkedKeys.isEmpty {
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        await refreshWanted()
        // Wer gerade online ist, bekommt es direkt – kurz warten, dann ins Postfach. Mehrmals: Ein Gast-Node verbindet sich
        // vielleicht erst noch.
        let mailbox = self.mailbox
        let courier = Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            while !Task.isCancelled {
                await mailbox.deposit(beforeSleep: true)
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
        }
        defer { courier.cancel() }
        // Geht nichts mehr voran (Empfänger ohne Postfach und nicht da), nicht die ganze Zeit wach bleiben.
        var idle = Date().addingTimeInterval(8)
        while Date() < min(deadline, idle) {
            let now = store.undelivered(since: since, now: Store.now())
            if now == 0 { return true }
            if now != left { idle = Date().addingTimeInterval(8) }
            left = now
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    /// Nach einem Weckruf bzw. beim Öffnen: eigenes Postfach auf allen verbundenen Nodes leeren.
    public func fetchMailboxes() async {
        for (node, info) in await relay.connectedNodes where info.hasMailbox { await mailbox.fetch(node) }
    }

    /// Nodes, auf denen das eigene Postfach eingerichtet ist (Kontakte bekommen dafür Hinweise).
    public func ownMailboxes() async -> [String] { await mailbox.openedNodes }

    /// Jetzt ablegen, was wartet (sonst alle paar Sekunden von selbst).
    @discardableResult
    public func depositNow(beforeSleep: Bool = false) async -> Int {
        await mailbox.deposit(beforeSleep: beforeSleep)
    }

    private func cleanup() async {
        let now = Store.now()
        for raw in store.removeExpiredEnvelopes(now: now) {
            let e = accountEnvelope(raw)
            if let m = e.messageId, m != receiptTag, m != seenTag, !groupEnvelopeStatus(e, .failed) { store.raiseStatus(chat: e.recipient, ids: [m], to: .failed) }
        }
        await engine.cleanupRelay(now: now)
        await groupHousekeeping()
        store.deleteExpiredMessages(now: now)
        sweepOwnViewOnce(now: now)
        await cleanupMedia()
    }

    func emit(_ e: MessengerEvent) {
        eventSink.yield(e)
    }
}

extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}

/// Was der Nutzer abschickt (Phase 1): Text samt Antwort, Thread, Weitergeleitet, Linkvorschau oder Umfrage.
public struct OutgoingMessage: Sendable {
    public var text: String
    public var replyTo: String?
    public var thread: String?
    public var forwarded = false
    public var link: LinkPreview?
    public var poll: PollInfo?
    /// Foto als JPEG (die App: längste Seite höchstens 1600 px, höchstens 350 KiB) mit seinen Maßen.
    public var image: Data?
    public var imageWidth = 0
    public var imageHeight = 0
    /// Antwort auf einen Status des Empfängers (dessen ID) bzw. geteilter Status (Messenger+Status).
    public var storyId: String?
    public var sharedStory: String?
    /// Erwähnungen „@Name“ in [text] (nur Gruppen, Groups/).
    public var mentions: [Mention] = []

    public init(text: String, replyTo: String? = nil, thread: String? = nil, link: LinkPreview? = nil, poll: PollInfo? = nil) {
        self.text = text
        self.replyTo = replyTo
        self.thread = thread
        self.link = link
        self.poll = poll
    }
}

extension Store {
    /// Erwähnungen im Entwurf eines Chats, soweit sie noch zum Text passen.
    func draftMentions(_ chat: String, text: String) -> [Mention] {
        let mentions = setting(Messenger.draftMentions + chat).flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
        return Mention.clean(mentions, text: text)
    }
}
