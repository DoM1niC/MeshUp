import Foundation
import LinkPresentation
import LocalAuthentication
import MeshUpCore
import Observation
import UIKit
import UserNotifications

/// Zustand der Oberfläche: Einrichtung, Chatliste, offener Chat, Verbindungen. Hält den [Messenger] (Kern) und lädt neu, wenn
/// er etwas meldet. Alles auf dem Main Actor; der Kern arbeitet in seinen eigenen Actors.
@MainActor
@Observable
final class AppModel {
    /// Eine Instanz für App, AppDelegate und Hintergrundabruf.
    static let shared = AppModel()

    enum Phase: Equatable {
        case loading
        case onboarding
        case ready
        case failed(String)
    }

    private(set) var phase: Phase = .loading
    private(set) var myKey = ""
    private(set) var myName = ""
    private(set) var card: ContactCard?
    private(set) var chats: [ChatSummary] = []
    private(set) var status = ConnectionStatus()
    private(set) var nodes: [String] = []
    private(set) var typing = Set<String>()

    /// Offener Chat und sein Verlauf.
    private(set) var openChat: String?
    private(set) var messages: [ChatMessage] = []
    private(set) var openContact: Contact?
    private(set) var openSettings = ChatSettings()
    private(set) var openScheduled: [ScheduledMessage] = []

    /// Kontaktkarte aus einem Link (meshup://add?…) – wartet auf Bestätigung.
    var incomingCard: ContactCard?
    /// Chat aus einer angetippten Benachrichtigung – die Chatliste öffnet ihn.
    var pendingChat: String?
    /// Offene Gruppe und Gruppenlink, der auf Bestätigung wartet (AppModel+Groups.swift).
    let groups = GroupUIState()
    /// App-Sperre (Face ID, Touch ID bzw. Gerätecode) – wie die App-Sperre der Android-App (lock/).
    var appLock: Bool {
        get { defaults.bool(forKey: "appLock") }
        set {
            defaults.set(newValue, forKey: "appLock")
            lockSetting = newValue
        }
    }
    private(set) var lockSetting = UserDefaults.standard.bool(forKey: "appLock")
    private(set) var locked = UserDefaults.standard.bool(forKey: "appLock")
    private(set) var pushEndpoint: String?

    /// Lesbar für die Erweiterungen (ProfileModel, StatusModel, Media/AppModel+Media.swift).
    private(set) var messenger: Messenger?
    private var eventTask: Task<Void, Never>?
    private let secrets = AppGroup.secretStore()
    private let defaults = UserDefaults.standard
    /// Mit den Erweiterungen geteilt: eigene Nodes (die Notification Service Extension holt dort ab).
    private let shared = AppGroup.defaults
    private var heartbeat: Task<Void, Never>?

    /// Eigene Mesh-Nodes; in Debug-Builds hat das Startargument `-MeshUpNode host:port` Vorrang (lokaler Node zum Testen).
    private var configuredNodes: [String] {
        #if DEBUG
        if let override = defaults.string(forKey: "MeshUpNode"), !override.isEmpty { return [override] }
        #endif
        return shared.stringArray(forKey: "nodes") ?? defaults.stringArray(forKey: "nodes") ?? [MessengerConfiguration.defaultNode]
    }

    /// Nur Debug-Builds: Adressen auf diesem Rechner zulassen (`-MeshUpAllowLocalNodes YES`, Node aus ios/tools/demo-peer.js).
    private var allowLocalNodes: Bool {
        #if DEBUG
        return defaults.bool(forKey: "MeshUpAllowLocalNodes")
        #else
        return false
        #endif
    }

    /// Datenbank in der App Group (die Notification Service Extension liest mit), sonst unter Application Support.
    private var databaseURL: URL {
        AppGroup.dataDirectory().appendingPathComponent("meshup.sqlite")
    }

    var configuration: MessengerConfiguration {
        var config = MessengerConfiguration(
            databasePath: databaseURL.path,
            nodes: configuredNodes,
            allowLocalNodes: allowLocalNodes,
            lanEnabled: defaults.object(forKey: "lanEnabled") as? Bool ?? true
        )
        // Bluetooth zu Geräten in der Nähe (Bluetooth/BluetoothSettings.swift).
        config.bluetoothEnabled = BluetoothSetting.enabled
        #if DEBUG
        // Tests mit dem Android-Emulator: `-MeshUpNodeAlias 10.0.2.2:47620=127.0.0.1:47620` – der Node heißt wie im Emulator,
        // gewählt wird der Rechner selbst.
        if let alias = defaults.string(forKey: "MeshUpNodeAlias"), let eq = alias.firstIndex(of: "=") {
            config.nodeAliases = [String(alias[..<eq]): String(alias[alias.index(after: eq)...])]
        }
        #endif
        return config
    }

    // ---------------------------------------------------------------- Start

    func load() async {
        guard phase == .loading else { return }
        #if DEBUG
        // UI-Tests: frisch beginnen (der Schlüsselbund überlebt im Simulator sogar das Löschen der App).
        if defaults.bool(forKey: "MeshUpResetForTesting") {
            try? IdentityStore(secrets: secrets).reset()
            for suffix in ["", "-wal", "-shm"] { try? FileManager.default.removeItem(atPath: databaseURL.path + suffix) }
        }
        #endif
        // Identität aus Versionen ohne gemeinsame Schlüsselbund-Gruppe für die Erweiterungen lesbar machen.
        secrets.adoptAccessGroup(IdentityStore.names)
        // Konto umgezogen: zurücksetzen bzw. übernehmen, bevor ein Kern öffnet (Account/MoveModel.swift).
        MoveModel.prepareLaunch(databasePath: databaseURL.path, secrets: secrets)
        // Fertig gekoppelt: als Zweitgerät übernehmen (Account/PairModel.swift).
        PairModel.prepareLaunch(databasePath: databaseURL.path, secrets: secrets)
        // Rollenwechsel (Hauptgerät übertragen bzw. übernommen): Schlüssel tauschen (Account/HandoverModel.swift).
        HandoverModel.prepareLaunch(databasePath: databaseURL.path, secrets: secrets)
        do {
            // Ohne Profilnamen (etwa nach dem Neuinstallieren – der Schlüssel bleibt im Schlüsselbund) erst die Einrichtung.
            if let m = try Messenger.open(secrets: secrets, configuration: configuration), await !m.profileName.isEmpty {
                await attach(m)
            } else {
                phase = .onboarding
            }
        } catch {
            phase = .failed(String(describing: error))
        }
    }

    /// Einrichtung: Identität anlegen (Schlüsselbund), Profilnamen setzen, starten.
    func createIdentity(name: String) async {
        do {
            let identities = IdentityStore(secrets: secrets)
            let keys = try identities.create()
            let m = try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: configuration)
            await m.setProfileName(name)
            await attach(m)
        } catch {
            phase = .failed(String(describing: error))
        }
    }

    /// Konto und Daten (Account/BackupViews.swift): wo Datenbank und Schlüssel liegen – für Backup und Wiederherstellen.
    var accountStorage: (databasePath: String, secrets: SecretStore) { (databaseURL.path, secrets) }

    /// Wiederherstellen bzw. Konto übernehmen bei laufendem Konto (Account/BackupViews.swift): Messenger anhalten und loslassen,
    /// damit Datenbank und Schlüssel ersetzt werden können; danach reloadAfterRestore().
    func detachForRestore() async {
        guard let m = messenger else { return }
        eventTask?.cancel()
        eventTask = nil
        await m.stop()
        messenger = nil
    }

    /// Nach dem Wiederherstellen eines Backups in der Einrichtung: neu laden.
    func reloadAfterRestore() async {
        guard messenger == nil else { return }
        phase = .loading
        await load()
    }

    private func attach(_ m: Messenger) async {
        messenger = m
        myKey = m.myKey
        nodes = await m.nodes
        // Hauptgerät übertragen und übernehmen braucht Schlüsselbund und Gerätenamen (Account/HandoverModel.swift).
        await m.setHandoverSecrets(secrets, deviceName: MoveModel.deviceName)
        await m.start()
        phase = .ready
        // Konto umziehen (Account/MoveModel.swift): Ablauf fürs alte Handy, „Konto umgezogen“ nach dem Übernehmen.
        await MoveModel.shared.attached(m)
        // Eigene Geräte koppeln, Zweitgerät abmelden bzw. entfernt (Account/PairModel.swift).
        await PairModel.shared.attached(m)
        // Hauptgerät übertragen, übernehmen, ersetzt (Account/HandoverModel.swift).
        await HandoverModel.shared.attached(m)
        // Nicht warten: Bis die Erlaubnis-Abfrage beantwortet ist, kämen sonst keine Ereignisse an (Verlauf stünde still).
        Task { await requestNotifications() }
        // Medien: laufende Live-Standorte nach dem Neustart weiter senden (Media/LiveLocationService.swift).
        await startMedia()
        // Aus einem Android-Backup oder -Umzug: Hintergründe der Chats, Originale geplanter Medien (Chats/AndroidHandover.swift).
        await AndroidHandover.attached(m, dataDirectory: AppGroup.dataDirectory())
        // Anrufe: Stand beobachten, CallKit und Ton (Calls/CallController.swift).
        await CallController.shared.attach(m)
        eventTask = Task { [weak self] in
            for await event in m.events {
                await self?.handle(event)
            }
        }
        await refresh()
    }

    private func handle(_ event: MessengerEvent) async {
        switch event {
        case .changed(let chat):
            await refreshChats()
            if chat == nil || chat == openChat { await refreshOpenChat() }
            await ProfileModel.shared.refresh()
            await StatusModel.shared.refresh()
            await AccountModel.shared.refresh()
            await FeedModel.shared.changed(chat)
            await CommunityModel.shared.changed(chat)
            await ChatsModel.shared.changed(chat)
            await PairModel.shared.changed()
            await HandoverModel.shared.changed()
        case .connectivity(let s):
            status = s
        case .incoming(let chat, let messageId, let sender, let preview):
            await notify(chat: chat, messageId: messageId, sender: sender, preview: preview)
        case .typing(let chat, let isTyping):
            if isTyping { typing.insert(chat) } else { typing.remove(chat) }
            if isTyping {
                Task {
                    try? await Task.sleep(nanoseconds: 6_000_000_000)
                    if let m = messenger, await !m.isTyping(chat) { typing.remove(chat) }
                }
            }
        }
    }

    func refresh() async {
        guard let m = messenger else { return }
        myName = await m.profileName
        card = await m.contactCard()
        status = await m.connectionStatus()
        await refreshChats()
        await refreshOpenChat()
        await ProfileModel.shared.refresh()
        await StatusModel.shared.refresh()
        await AccountModel.shared.refresh()
        await FeedModel.shared.refresh()
        await CommunityModel.shared.refresh()
        await ChatsModel.shared.changed(nil)
    }

    private func refreshChats() async {
        guard let m = messenger else { return }
        chats = await m.chats()
    }

    private func refreshOpenChat() async {
        guard let m = messenger, let chat = openChat else { return }
        messages = await m.messages(chat: chat)
        openContact = await m.contact(chat)
        openSettings = await m.chatSettings(chat)
        openScheduled = await m.scheduled(chat: chat)
        await refreshOpenGroup()
    }

    // ---------------------------------------------------------------- Benachrichtigungen und Push

    /// Erlaubnis für Benachrichtigungen, dann beim System um ein APNs-Token bitten (ohne Apple-Team bzw. im Simulator kommt
    /// keins – dann eben ohne Push).
    private func requestNotifications() async {
        let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        if granted { UIApplication.shared.registerForRemoteNotifications() }
    }

    func setPushToken(_ token: Data?) async {
        await messenger?.setPushToken(token)
        pushEndpoint = await messenger?.pushEndpoint
    }

    /// Lokale Benachrichtigung für eine neue Nachricht (Chat nicht offen oder App im Hintergrund), mit „Antworten“.
    private func notify(chat: String, messageId: String, sender: String, preview: String) async {
        // Benachrichtigungen aus bzw. ohne Namen und Text (App-Sperre ohne Inhalt, gesperrter Chat; Notifications/).
        let prefs = NotificationContent.prefs
        guard prefs.enabled else { return }
        // Hinweise aus Feed und Communitys (Social/SocialNotifications.swift).
        if let notice = SocialNotice(messageId: messageId) { return await SocialNotifications.post(notice, title: sender, body: preview, prefs: prefs) }
        // Reaktionen auf eigene Nachrichten (Notifications/ReactionNotifications.swift).
        if let notice = ReactionNotice(chat: chat, eventId: messageId) {
            return await ReactionNotifications.post(notice, title: sender, body: preview, prefs: prefs, store: messenger?.store, myKey: myKey)
        }
        let active = UIApplication.shared.applicationState == .active
        if active && openChat == chat && !messageId.hasPrefix("story:") { return }
        let concealed = prefs.hideContent || AccountModel.shared.isLocked(chat)
        let content = UNMutableNotificationContent()
        // Ton je Art: Einzel- bzw. Gruppenchat (Notifications/NotificationSounds.swift).
        content.sound = NotificationSounds.sound(chat: chat, eventId: messageId, store: messenger?.store)
        content.threadIdentifier = chat
        if messageId.hasPrefix("story:") {
            // Im Status erwähnt (StoryRepository): Tippen öffnet den Status, keine Direktantwort.
            content.title = String(localized: "\(sender) hat dich in einem Status erwähnt")
            content.body = String(localized: "Tippe, um den Status anzusehen")
            content.userInfo = ["chat": chat, "story": String(messageId.dropFirst(6))]
            content.threadIdentifier = NotificationKeys.storyMentionThread
        } else {
            content.title = sender
            content.body = preview.isEmpty ? String(localized: "Neue Nachricht") : preview
            content.categoryIdentifier = AppDelegate.messageCategory
            content.userInfo = ["chat": chat, NotificationCleanup.marker: NotificationCleanup.message, NotificationKeys.messageIdKey: messageId]
            // Gesperrter Chat: weder Absender noch Inhalt (Account/AccountModel.swift) – und kein Foto.
            AccountModel.shared.protect(content, chat: chat)
            if !concealed, let m = messenger,
               let attachment = await NotificationCleanup.attachment(m, chat: chat, messageId: messageId) {
                content.attachments = [attachment]
            }
        }
        if concealed { NotificationContent.conceal(content) }
        // Gesperrter Chat: keine Unterhaltung mit Absender und Bild (wie die Erweiterung, person: nil).
        let final = concealed ? content
            : messenger.map { CommunicationNotifications.decorate(content, CommunicationNotifications.sender(chat: chat, messageId: messageId, name: sender, store: $0.store, myKey: myKey)) } ?? content
        // Dieselbe Nachricht noch einmal (etwa nach dem Nachholen einer Gruppe): still ersetzen.
        await NotificationContent.add(UNNotificationRequest(identifier: NotificationKeys.message(chat: chat, id: messageId), content: final, trigger: nil))
    }

    /// Direktantwort aus der Benachrichtigung.
    func reply(_ text: String, to chat: String) async {
        if messenger == nil { await load() }
        _ = try? await messenger?.sendText(text, to: chat)
        await messenger?.markRead(chat: chat)
        NotificationCleanup.remove(chat: chat)
        _ = await messenger?.depositNow(beforeSleep: UIApplication.shared.applicationState != .active)
    }

    /// „Als gelesen markieren“ aus der Benachrichtigung: gelesen, Lesebestätigung gleich los (bzw. ins Postfach), Benachrichtigungen
    /// des Chats weg.
    func markReadFromNotification(_ chat: String) async {
        if messenger == nil { await load() }
        await messenger?.markRead(chat: chat)
        NotificationCleanup.remove(chat: chat)
        _ = await messenger?.depositNow(beforeSleep: UIApplication.shared.applicationState != .active)
    }

    func fetchNow() async {
        await messenger?.fetchMailboxes()
    }

    /// Hintergrundabruf (BGAppRefreshTask): verbinden, Postfach abholen, kurz auf Tunnel warten, Wartendes ablegen.
    func backgroundRefresh() async {
        if phase == .loading { await load() }
        guard let m = messenger else { return }
        await m.didWake()
        try? await Task.sleep(nanoseconds: 3_000_000_000)
        await m.fetchMailboxes()
        await m.sendDueScheduled()
        try? await Task.sleep(nanoseconds: 10_000_000_000)
        _ = await m.willSleep()
    }

    // ---------------------------------------------------------------- Lebenszyklus

    /// Vordergrund: Verbindungen und Postfach; Hintergrund: Wartendes ins Postfach, solange iOS die App noch lässt.
    func scenePhaseChanged(active: Bool) async {
        // „Automatisch sperren“: sofort beim Verlassen bzw. beim Zurückkehren nach der Frist (Account/AppLockDelay.swift).
        if AppLockTimer.shouldLock(active: active, enabled: appLock) { locked = true }
        AccountModel.shared.sceneChanged(active: active)
        if active && locked { await unlock() }
        guard let m = messenger else { return }
        if active {
            // Lebenszeichen für die Notification Service Extension: solange die App vorn ist, holt sie selbst ab.
            AppGroup.setAppActive(true)
            heartbeat?.cancel()
            heartbeat = Task {
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 20_000_000_000)
                    if !Task.isCancelled { AppGroup.setAppActive(true) }
                }
            }
            await m.didWake()
            await m.fetchMailboxes()
            await refresh()
            // Fälliges automatisches Backup nachholen (Account/AutoBackup.swift).
            AutoBackup.shared.appBecameActive()
        } else {
            heartbeat?.cancel()
            heartbeat = nil
            let task = BackgroundTask(name: "Postfach")
            _ = await m.willSleep()
            AppGroup.setAppActive(false)
            task.end()
        }
    }

    // ---------------------------------------------------------------- App-Sperre

    /// Entsperren mit Face ID/Touch ID bzw. Gerätecode; ohne eingerichtete Sperre am Gerät bleibt die App offen.
    func unlock() async {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            locked = false
            return
        }
        let ok = (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "MeshUp entsperren"))) ?? false
        if ok { locked = false }
    }

    // ---------------------------------------------------------------- Chats

    func open(chat: String?) async {
        openChat = chat
        messages = []
        openContact = nil
        await messenger?.setOpenChat(chat)
        await refreshOpenChat()
        await ChatsModel.shared.open(chat)
    }

    /// Senden mit Antwort bzw. Thread; enthält der Text einen Link, holt die App vorher eine Vorschau (wie die Android-App: vom
    /// Absender erzeugt, höchstens ein paar Sekunden).
    /// [mentions]: Erwähnungen in Gruppen; [link]: Vorschau aus dem Entwurf (Chats/DraftLinkPreview.swift), sonst wie bisher.
    func send(_ text: String, replyTo: String? = nil, thread: String? = nil, mentions: [Mention] = [], link: DraftLinkPreview.Choice = .fetch) async {
        guard let m = messenger, let chat = openChat else { return }
        var draft = mentions.isEmpty ? OutgoingMessage(text: text, replyTo: replyTo, thread: thread)
            : OutgoingMessage.typed(text, mentions: mentions, replyTo: replyTo, thread: thread)
        switch link {
        case .ready(let p): draft.link = p
        case .none: break
        case .fetch: draft.link = await LinkPreviews.fetch(for: text)
        }
        _ = try? await m.send(draft, to: chat)
    }

    /// Foto senden wie die App: längste Seite höchstens 1600 px, JPEG, höchstens 350 KiB (MediaFiles.MAX_IMAGE_BYTES).
    func sendPhoto(_ data: Data, caption: String) async {
        guard let m = messenger, let chat = openChat, let encoded = await Task.detached(operation: { PhotoEncoder.encode(data) }).value else { return }
        var draft = OutgoingMessage(text: caption)
        draft.image = encoded.jpeg
        draft.imageWidth = encoded.width
        draft.imageHeight = encoded.height
        _ = try? await m.send(draft, to: chat)
    }

    func imageData(_ message: ChatMessage) async -> Data? { await messenger?.image(of: message) }

    func sendPoll(question: String, options: [String], multiple: Bool) async {
        guard let m = messenger, let chat = openChat else { return }
        _ = try? await m.send(OutgoingMessage(text: question, poll: PollInfo(options: options, multiple: multiple)), to: chat)
    }

    func react(_ emoji: String, to message: ChatMessage) async {
        let mine = message.reactions[chatSelfKey(message.chat)]?.emoji
        try? await messenger?.react(mine == emoji ? "" : emoji, to: message.id, in: message.chat)
    }

    func edit(_ message: ChatMessage, text: String, mentions: [Mention] = []) async {
        try? await messenger?.edit(message.id, in: message.chat, text: text, mentions: mentions)
    }
    func deleteForAll(_ message: ChatMessage) async { try? await messenger?.deleteForAll([message.id], in: message.chat) }
    func deleteForMe(_ message: ChatMessage) async { await messenger?.deleteForMe([message.id], in: message.chat) }
    func forward(_ message: ChatMessage, to chats: [String]) async { try? await messenger?.forward(message.id, from: message.chat, to: chats) }
    func vote(_ message: ChatMessage, choices: [Int]) async { try? await messenger?.vote(choices, poll: message.id, in: message.chat) }
    func closePoll(_ message: ChatMessage) async { try? await messenger?.closePoll(message.id, in: message.chat) }

    func pin(_ message: ChatMessage, on: Bool) async {
        try? await messenger?.pin(message.id, in: message.chat, durationMs: on ? 7 * 86_400_000 : 0)
    }

    func setTimer(_ ms: Int64) async {
        guard let chat = openChat else { return }
        try? await messenger?.setTimer(ms, in: chat)
    }

    func updateChat(_ chat: String, _ change: @escaping @Sendable (inout ChatSettings) -> Void) async {
        await messenger?.updateChat(chat, change)
        await refresh()
    }

    func saveDraft(_ text: String, chat: String) async { await messenger?.saveDraft(text, chat: chat) }

    func schedule(_ text: String, at date: Date) async {
        guard let chat = openChat else { return }
        await messenger?.schedule(text, to: chat, at: Int64(date.timeIntervalSince1970 * 1000))
        await refreshOpenChat()
    }

    func cancelScheduled(_ id: String) async {
        await messenger?.cancelScheduled(id)
        await refreshOpenChat()
    }

    func search(_ query: String) async -> [ChatMessage] { await messenger?.search(query) ?? [] }

    func name(of key: String) -> String {
        if key == myKey { return String(localized: "Du") }
        if let member = groups.names[key] { return member }
        // Kontakt im Netz (etwa Verfasser eines Status aus WhatsApp).
        if key.isNetChat, let name = NetworksModel.shared.ghostNames[key] { return name }
        return chats.first { $0.contact.key == key }?.contact.displayName ?? String(key.prefix(8))
    }

    func isOnline(_ key: String) -> Bool { status.linked.contains(key) }

    // ---------------------------------------------------------------- Kontakte

    /// Text aus QR-Code, Link oder Zwischenablage; nil = keine Kontaktkarte darin.
    func card(from text: String) -> ContactCard? {
        ContactCard.find(text, allowLocalNodes: allowLocalNodes)
    }

    /// Speichert den Kontakt und liefert seinen Chat. [verified] = persönlich ausgetauscht (QR-Code mit der Kamera gescannt).
    func add(_ card: ContactCard, verified: Bool = false) async throws -> String {
        guard let m = messenger else { throw CancellationError() }
        guard card.key != myKey else { throw AddContactError.ownCard }
        let chat = try await m.addContact(card, verified: verified)
        // „Folge mir“-Link (f=1): gleich dem Feed folgen.
        if card.follow { await m.follow(card.key) }
        await refresh()
        return chat
    }

    enum AddContactError: LocalizedError {
        case ownCard
        var errorDescription: String? { String(localized: "Das ist deine eigene Kontaktkarte.") }
    }

    func accept(_ key: String) async {
        try? await messenger?.acceptRequest(key)
        await refresh()
    }

    func block(_ key: String) async {
        await messenger?.setBlocked(key, true)
        await refresh()
    }

    func markVerified(_ key: String) async {
        await messenger?.markVerified(key)
        await refresh()
    }

    func safetyNumber(with key: String) async -> [String] {
        (try? await messenger?.safetyNumber(with: key)) ?? []
    }

    // ---------------------------------------------------------------- Einstellungen

    func rename(_ name: String) async {
        await messenger?.setProfileName(name)
        await refresh()
    }

    func setNodes(_ list: [String]) async {
        let clean = list.compactMap { NodeAddress.normalizeOwn($0) }
        shared.set(clean, forKey: "nodes")
        await messenger?.setNodes(clean)
        nodes = clean
        await refresh()
    }
}

/// Etwas Zeit im Hintergrund (iOS gibt meist ~30 s): endet von selbst, wenn die Zeit abläuft.
@MainActor
final class BackgroundTask {
    private var id = UIBackgroundTaskIdentifier.invalid

    init(name: String) {
        id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}
