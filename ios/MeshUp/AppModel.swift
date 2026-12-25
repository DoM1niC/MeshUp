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
    /// Start gescheitert, weil der Schlüsselbund den eigenen Schlüssel nicht herausgibt (Views/StartErrorView.swift); wie oft schon von Hand
    /// erneut versucht.
    private(set) var keyUnreadable = false
    private(set) var startRetries = 0
    private(set) var myKey = ""
    private(set) var myName = ""
    private(set) var card: ContactCard?
    private(set) var chats: [ChatSummary] = []
    private(set) var status = ConnectionStatus()
    private(set) var nodes: [String] = []
    /// Schalter „Mesh-Nodes“ aus: die Liste, die beim Einschalten wiederkommt (sonst nil).
    private(set) var pausedNodes: [String]? = AppGroup.defaults.stringArray(forKey: "nodes.paused")
    /// Wer gerade tippt bzw. aufnimmt, je Chat (nur Chats, in denen es jemand tut).
    private(set) var typing: [String: [Messenger.Typist]] = [:]

    /// Offener Chat und sein Verlauf: die neuesten Nachrichten, älteste zuerst; beim Hochscrollen kommen ältere dazu (AppModel+History).
    private(set) var openChat: String?
    private(set) var messages: [ChatMessage] = []
    /// Es gibt noch ältere, die nicht geladen sind.
    private(set) var hasOlder = false
    /// Der Verlauf des offenen Chats ist gelesen – auch ein leerer zeigt dann oben den Hinweis zur Verschlüsselung.
    private(set) var historyLoaded = false
    /// Zitierte Nachrichten, die älter sind als das Geladene, je ID.
    private(set) var quoted: [String: ChatMessage] = [:]
    /// Beim Öffnen Ungelesenes der Haupt-Timeline (Trenner).
    private(set) var openUnread: (count: Int, oldest: String)?
    /// Zählt hoch, wenn sich am Verlauf etwas geändert hat (Chats/ChatTimeline.swift baut ihn nur dann neu).
    private(set) var historyVersion = 0
    /// So viele Nachrichten sind geladen (höchstens).
    @ObservationIgnored private var window = AppModel.page
    /// Zählt die Öffnungen: Ein spätes Schließen des vorigen Bildschirms trifft nicht den neuen (close).
    @ObservationIgnored private var opening = 0
    /// Nachrichten je Stück (PAGE der App).
    static let page = 150
    private(set) var openContact: Contact?
    private(set) var openSettings = ChatSettings()
    private(set) var openScheduled: [ScheduledMessage] = []
    /// Was im offenen Chat geht (Anhänge, Reaktionen, Umfragen … – Chats/ChatAbilities.swift im Kern).
    private(set) var openAbilities = ChatAbilities()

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
    @ObservationIgnored private var loading: Task<Void, Never>?
    private var eventTask: Task<Void, Never>?
    /// Gemeldete Änderungen, noch nicht geladen: einzelne Chats bzw. alles.
    @ObservationIgnored private var dirtyChats = Set<String>()
    @ObservationIgnored private var dirtyAll = false
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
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

    /// Beim Start wollen womöglich mehrere zugleich laden (Fenster, Benachrichtigung, Anruf, Kurzbefehl): einmal laden, alle warten.
    /// Steht danach wieder „lädt“ (reloadAfterRestore während des Ladens), noch einmal.
    func load() async {
        while let loading { await loading.value }
        guard phase == .loading else { return }
        let task = Task {
            await loadOnce()
            loading = nil
        }
        loading = task
        await task.value
    }

    private func loadOnce() async {
        #if DEBUG
        // UI-Tests: frisch beginnen (der Schlüsselbund überlebt im Simulator sogar das Löschen der App).
        if defaults.bool(forKey: "MeshUpResetForTesting") {
            try? IdentityStore(secrets: secrets).reset()
            for suffix in ["", "-wal", "-shm"] { try? FileManager.default.removeItem(atPath: databaseURL.path + suffix) }
        }
        #endif
        // Vor dem ersten Entsperren nach einem Neustart geweckt (Anruf, Push): Der Schlüsselbund ist noch zu – nichts anfassen, beim
        // Öffnen noch einmal versuchen ([retryStart]).
        do {
            _ = try secrets.read(IdentityStore.names[0])
        } catch {
            keyUnreadable = true
            phase = .failed(String(describing: error))
            return
        }
        keyUnreadable = false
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

    /// Start gescheitert: noch einmal versuchen – von Hand (Views/StartErrorView.swift) und bei jedem Öffnen.
    func retryStart(byHand: Bool = false) async {
        guard case .failed = phase else { return }
        if byHand { startRetries += 1 }
        phase = .loading
        await load()
    }

    /// „Mit neuem Schlüssel neu beginnen“ (MeshUpApp.startOver der App): Der unlesbare Schlüssel bleibt zur Seite gelegt, die Chats
    /// bleiben auf dem Gerät.
    func startOverWithNewKey() async {
        guard keyUnreadable else { return }
        do {
            try secrets.setAside(IdentityStore.names)
            _ = try IdentityStore(secrets: secrets).create()
        } catch {
            phase = .failed(String(describing: error))
            return
        }
        await retryStart(byHand: true)
    }

    /// Einrichtung: Identität anlegen (Schlüsselbund), Profilnamen setzen, starten.
    /// [photo]: gleich als Profilbild; [link]: Nummer bzw. E-Mail zum Finden (nil = nicht gefragt).
    func createIdentity(name: String, photo: Data? = nil, link: (phone: String?, email: String?)? = nil) async {
        do {
            let identities = IdentityStore(secrets: secrets)
            let keys = try identities.create()
            let m = try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: configuration)
            await m.setProfileName(name)
            if let photo { await m.updateProfile(name: name, about: "", avatar: .set(photo)) }
            if link != nil { await m.setDiscoveryAsked() }
            await attach(m)
            // Prüfsummen rechnen dauert; eingetragen wird, sobald ein Node verbunden ist.
            if let link, link.phone != nil || link.email != nil {
                Task { _ = await m.setDiscovery(phone: link.phone, email: link.email, discoverable: true, countryIso: Locale.current.region?.identifier.lowercased()) }
            }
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
        refreshTask?.cancel()
        refreshTask = nil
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
        // Vom Hintergrundabruf bzw. einem Anruf geweckt oder noch unter der App-Sperre: niemand sieht hin.
        if locked || UIApplication.shared.applicationState == .background { await m.startUnseen() }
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
            if let chat { dirtyChats.insert(chat) } else { dirtyAll = true }
            if chat != nil { NotificationCleanup.shared.contentChanged() }
            refreshChanged()
        case .connectivity(let s):
            status = s
        case .incoming(let chat, let messageId, let sender, let preview):
            await notify(chat: chat, messageId: messageId, sender: sender, preview: preview)
        case .typing(let chat, _):
            // Der Kern meldet auch das Ende von selbst.
            let list = await messenger?.typists(chat) ?? []
            typing[chat] = list.isEmpty ? nil : list
        }
    }

    /// Lädt nach, was sich geändert hat – das Erste sofort, was währenddessen und kurz danach kommt, gebündelt: Beim Abholen des Postfachs
    /// oder beim Nachholen einer Gruppe meldet der Kern viele Änderungen hintereinander.
    private func refreshChanged() {
        guard refreshTask == nil else { return }
        refreshTask = Task {
            while !Task.isCancelled, dirtyAll || !dirtyChats.isEmpty {
                let chats: Set<String>? = dirtyAll ? nil : dirtyChats
                dirtyAll = false
                dirtyChats = []
                await reload(chats)
                try? await Task.sleep(for: .milliseconds(80))
            }
            if !Task.isCancelled { refreshTask = nil }
        }
    }

    /// [chats]: nur diese haben sich geändert; nil = alles.
    private func reload(_ chats: Set<String>?) async {
        await refreshChats()
        if let open = openChat, chats?.contains(open) ?? true { await refreshOpenChat() }
        await ProfileModel.shared.refresh()
        await StatusModel.shared.refresh()
        await AccountModel.shared.refresh()
        await FeedModel.shared.changed(chats)
        await CommunityModel.shared.changed(chats)
        await ChatsModel.shared.changed(chats)
        await PairModel.shared.changed()
        await HandoverModel.shared.changed()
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
        let list = await m.chats()
        if list != chats { chats = list }
    }

    private func refreshOpenChat() async {
        guard let m = messenger, let chat = openChat else { return }
        let limit = window
        let list = await m.messages(chat: chat, limit: limit)
        let known = Set(list.lazy.map(\.id))
        let missing = Set(list.lazy.compactMap(\.replyTo)).subtracting(known)
        let older = missing.isEmpty ? [] : await m.messages(chat: chat, ids: Array(missing))
        let contact = await m.contact(chat)
        let settings = await m.chatSettings(chat)
        let scheduled = await m.scheduled(chat: chat)
        let abilities = await m.abilities(chat)
        // Inzwischen anderer Chat bzw. mehr geladen: Dann ist das hier veraltet, der andere Aufruf bringt den richtigen Stand.
        guard chat == openChat, limit == window else { return }
        let quotes = Dictionary(older.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        if list != messages || quotes != quoted || !historyLoaded {
            messages = list
            quoted = quotes
            historyLoaded = true
            historyVersion += 1
        }
        if hasOlder != (list.count >= limit) { hasOlder = list.count >= limit }
        if contact != openContact { openContact = contact }
        if settings != openSettings { openSettings = settings }
        if scheduled != openScheduled { openScheduled = scheduled }
        if abilities != openAbilities { openAbilities = abilities }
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
        // Art ausgeschaltet (Einstellungen → Benachrichtigungen → Netze, Feed …).
        guard NotificationSounds.isOn(chat: chat, eventId: messageId, store: messenger?.store) else { return }
        if let notice = SocialNotice(messageId: messageId) { return await SocialNotifications.post(notice, title: sender, body: preview, prefs: prefs) }
        // Reaktionen auf eigene Nachrichten (Notifications/ReactionNotifications.swift).
        if let notice = ReactionNotice(chat: chat, eventId: messageId) {
            return await ReactionNotifications.post(notice, title: sender, body: preview, prefs: prefs, store: messenger?.store, myKey: myKey)
        }
        // Bitte um den Live-Standort abgelehnt: leise, ohne Inhalt (App-Sperre) gar nicht.
        if let notice = LocationDeclinedNotice(chat: chat, eventId: messageId) {
            guard !prefs.hideContent else { return }
            let content = UNMutableNotificationContent()
            NotificationContent.fill(content, notice, title: sender, body: preview)
            return await NotificationContent.add(UNNotificationRequest(identifier: notice.notificationId, content: content, trigger: nil))
        }
        let active = UIApplication.shared.applicationState == .active
        if active && openChat == chat && !messageId.hasPrefix("story:") { return }
        let concealed = prefs.hideContent || AccountModel.shared.isLocked(chat)
        let content = UNMutableNotificationContent()
        // Ton je Art: Netz, Einzel- bzw. Gruppenchat (Notifications/NotificationSounds.swift).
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
            content.categoryIdentifier = messenger?.store.notificationCategory(chat: chat, id: messageId) ?? NotificationKeys.messageCategory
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

    /// Direktantwort aus der Benachrichtigung zur Nachricht [messageId]: im Thread, wenn sie in einem steht.
    func reply(_ text: String, to chat: String, about messageId: String?) async {
        guard let messenger = await messengerForAction() else { return }
        let since = Store.now()
        let thread = await thread(of: messageId, in: chat)
        // Erst gelesen, dann die Antwort: So kommen beim Gegenüber auch die blauen Haken zuerst an.
        await messenger.markRead(chat: chat)
        if let thread { await messenger.markThreadRead(chat: chat, root: thread) }
        let sent = await messenger.sendOrKeep(OutgoingMessage(text: text, thread: thread), to: chat)
        NotificationCleanup.remove(chat: chat)
        if sent == nil { await NotificationContent.replyFailed(chat: chat) }
        await deliverUnattended(since: since)
    }

    /// „Als gelesen markieren“ aus der Benachrichtigung: gelesen, Lesebestätigung gleich los (bzw. ins Postfach), Benachrichtigungen
    /// des Chats weg.
    func markReadFromNotification(_ chat: String, about messageId: String?) async {
        guard let messenger = await messengerForAction() else { return }
        let since = Store.now()
        await messenger.markRead(chat: chat)
        if let thread = await thread(of: messageId, in: chat) { await messenger.markThreadRead(chat: chat, root: thread) }
        NotificationCleanup.remove(chat: chat)
        await deliverUnattended(since: since)
    }

    /// Kern für eine Aktion ohne offene App (Benachrichtigung, Kurzbefehl): laden, auch nach einem gescheiterten Start (vor dem ersten
    /// Entsperren geweckt). Fertig gestartet – der Start erklärt unterbrochene Sendungen für gescheitert.
    func messengerForAction() async -> Messenger? {
        await retryStart()
        await load()
        return messenger
    }

    /// Was seit [since] zu senden ist, loswerden, bevor iOS die App wieder schlafen legt – das tut es, sobald die Aktion fertig meldet;
    /// was dann noch hier liegt, ginge erst beim nächsten Öffnen hinaus. Ist die App vorn, läuft das ohnehin.
    func deliverUnattended(since: Int64) async {
        guard let messenger, UIApplication.shared.applicationState != .active else { return }
        let task = BackgroundTask(name: "Zustellen")
        // Kein Netz: Der Hintergrundabruf versucht es wieder.
        if await !messenger.deliverNow(since: since) { AppDelegate.schedule() }
        task.end()
    }

    /// „Teilen · 1 Stunde“ an einer Bitte um den Live-Standort: ihren Chat öffnen und dort teilen (LocationRequestShare der App).
    func shareLocationFromNotification(_ chat: String, request: String) async {
        await fetchNow()
        await openFromNotification(chat, about: request)
        guard let m = messenger else { return }
        guard m.store.hasOpenLocationRequest(chat: chat, id: request) else {
            return ChatManage.shared.show(String(localized: "Die Anfrage ist nicht mehr offen."))
        }
        guard let location = await MediaModel.shared.live.current() else {
            return ChatManage.shared.show(String(localized: "Dein Standort ließ sich nicht bestimmen – versuch es im Chat erneut."))
        }
        await sendLocation(location, liveForMs: 3_600_000, requestId: request, in: chat)
        NotificationCleanup.remove(chat: chat)
    }

    /// Wurzel des Threads, in dem die Nachricht [messageId] steht; nil = im Hauptchat.
    private func thread(of messageId: String?, in chat: String) async -> String? {
        guard let messageId, let m = await messenger?.messages(chat: chat, ids: [messageId]).first, m.thread != m.id else { return nil }
        return m.thread
    }

    /// Benachrichtigung zur Nachricht [messageId] angetippt: ihr Chat, bei einer Antwort im Thread gleich dieser.
    func openFromNotification(_ chat: String, about messageId: String?) async {
        if let root = await thread(of: messageId, in: chat) { ChatJump.shared.threads[chat] = root }
        pendingChat = chat
    }

    func fetchNow() async {
        await messenger?.fetchMailboxes()
    }

    /// Hintergrundabruf (BGAppRefreshTask): verbinden, Postfach abholen, kurz auf Tunnel warten, Wartendes ablegen.
    func backgroundRefresh() async {
        if phase == .loading { await load() }
        guard let m = messenger else { return }
        await m.reconnect()
        try? await Task.sleep(nanoseconds: 3_000_000_000)
        await m.fetchMailboxes()
        await m.sendDueScheduled()
        await m.closeDuePolls()
        try? await Task.sleep(nanoseconds: 10_000_000_000)
        // Inzwischen geöffnet: dann ist die App wach und bleibt es.
        if UIApplication.shared.applicationState != .active { _ = await m.willSleep() }
    }

    // ---------------------------------------------------------------- Lebenszyklus

    /// Vordergrund: Verbindungen und Postfach; Hintergrund: Wartendes ins Postfach, solange iOS die App noch lässt.
    func scenePhaseChanged(active: Bool) async {
        // „Automatisch sperren“: sofort beim Verlassen bzw. beim Zurückkehren nach der Frist (Account/AppLockDelay.swift).
        if AppLockTimer.shouldLock(active: active, enabled: appLock) { locked = true }
        AccountModel.shared.sceneChanged(active: active)
        if active { await retryStart() }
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
            // Unter der App-Sperre nur verbinden: gelesen und online erst nach dem Entsperren (unlock).
            if locked { await m.reconnect() } else { await m.didWake() }
            await m.fetchMailboxes()
            await refresh()
            // Fälliges automatisches Backup nachholen (Account/AutoBackup.swift).
            AutoBackup.shared.appBecameActive()
            // Adressbuch höchstens einmal am Tag abgleichen (Account/FindContactsView.swift); die Nodes sind erst kurz nach dem Öffnen verbunden.
            Task {
                try? await Task.sleep(for: .seconds(8))
                if UIApplication.shared.applicationState == .active { await AddressBook.syncIfDue(m) }
            }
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

    /// Entsperren mit Face ID/Touch ID bzw. Gerätecode. Hat das Gerät keine Sperre mehr, gibt es nichts zu prüfen: Die App-Sperre geht aus
    /// (sichtbar in den Einstellungen), statt nur so zu tun.
    /// App-Sperre einschalten: erst, wenn man sich einmal ausgewiesen hat – sonst sperrt man sich womöglich selbst aus. false =
    /// das iPhone hat keinen Code, die Sperre wäre wirkungslos (PrivacyScreen der App).
    func enableAppLock() async -> Bool {
        #if targetEnvironment(simulator)
        // Der Simulator hat keinen Gerätecode (UI-Tests).
        appLock = true
        return true
        #else
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { return false }
        if (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "App-Sperre einschalten"))) == true { appLock = true }
        return true
        #endif
    }

    func unlock() async {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            // Nur, wenn wirklich kein Code eingerichtet ist – nicht bei einem vorübergehenden Fehler.
            guard error?.code == LAError.passcodeNotSet.rawValue else { return }
            appLock = false
            await opened()
            return
        }
        let ok = (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "MeshUp entsperren"))) ?? false
        if ok { await opened() }
    }

    /// Entsperrt: Jetzt sieht jemand hin – online, und der offene Chat gilt als gelesen.
    private func opened() async {
        locked = false
        if UIApplication.shared.applicationState != .background { await messenger?.didWake() }
    }

    // ---------------------------------------------------------------- Chats

    /// Öffnet einen Chat; der Rückgabewert gehört zu [close].
    @discardableResult
    func open(chat: String) async -> Int {
        opening += 1
        let token = opening
        if openChat != chat { forgetOpenChat() }
        openChat = chat
        // Name und Bild sofort aus der Liste, der Rest kommt gleich nach.
        if openContact == nil { openContact = chats.first { $0.contact.key == chat }?.contact }
        // Vor setOpenChat: das liest die Ungelesenen.
        let unread = await messenger?.unreadInMain(chat: chat)
        guard token == opening else { return token }
        openUnread = unread
        // Der Verlauf steht, bevor Lesebestätigungen und Netz drankommen.
        await refreshOpenChat()
        guard token == opening else { return token }
        await messenger?.setOpenChat(chat)
        guard token == opening else { return token }
        await refreshOpenChat()
        guard token == opening else { return token }
        await ChatsModel.shared.open(chat)
        return token
    }

    /// Schließt den Chat aus [open] – nur, wenn seither kein Chat (auch nicht derselbe noch einmal) geöffnet wurde.
    func close(_ token: Int) async {
        guard token == opening, openChat != nil else { return }
        openChat = nil
        forgetOpenChat()
        await messenger?.setOpenChat(nil)
        await ChatsModel.shared.open(nil)
    }

    private func forgetOpenChat() {
        messages = []
        quoted = [:]
        openUnread = nil
        openContact = nil
        openSettings = ChatSettings()
        openScheduled = []
        openAbilities = ChatAbilities()
        hasOlder = false
        historyLoaded = false
        window = Self.page
        historyVersion += 1
        groups.reset()
    }

    // ---------------------------------------------------------------- Verlauf in Stücken

    /// Nächstes Stück älterer Nachrichten; false = alles Lokale ist geladen.
    func loadOlder() async -> Bool {
        guard hasOlder else { return false }
        window += Self.page
        await refreshOpenChat()
        return true
    }

    /// Lädt so weit zurück, dass [id] mit etwas Verlauf darüber dabei ist; false = gibt es im offenen Chat nicht (mehr).
    func ensureLoaded(_ id: String) async -> Bool {
        if messages.contains(where: { $0.id == id }) { return true }
        guard let m = messenger, let chat = openChat, let position = await m.position(of: id, chat: chat), chat == openChat else { return false }
        window = max(window, position + Self.page / 2)
        await refreshOpenChat()
        return messages.contains { $0.id == id }
    }

    /// Nachricht des offenen Chats – auch eine zitierte, die älter ist als das Geladene.
    func message(_ id: String) -> ChatMessage? { messages.last { $0.id == id } ?? quoted[id] }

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

    func imageData(_ message: ChatMessage) async -> Data? { await messenger?.image(of: message) }

    func react(_ emoji: String, to message: ChatMessage) async {
        let mine = message.reactions[chatSelfKey(message.chat)]?.emoji
        try? await messenger?.react(mine == emoji ? "" : emoji, to: message.id, in: message.chat)
    }

    func edit(_ message: ChatMessage, text: String, mentions: [Mention] = []) async {
        do {
            try await messenger?.edit(message.id, in: message.chat, text: text, mentions: mentions)
        } catch is EditTooLate {
            MediaModel.shared.error = message.chat.isNetChat ? String(localized: "Nicht geändert – die Frist zum Bearbeiten ist abgelaufen.")
                : String(localized: "Nicht geändert – Bearbeiten geht nur 15 Minuten lang")
        } catch {}
    }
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

    /// Zeile im Kopf der offenen Gruppe („Anna, Bea nehmen Sprachnachrichten auf …“) bzw. im Einzelchat; Aufnehmen vor Tippen. nil = niemand.
    func typingText(_ chat: String) -> String? {
        guard let list = typing[chat], !list.isEmpty else { return nil }
        let recorders = list.filter(\.recording)
        guard openGroup(chat) != nil || NetworksModel.shared.showsSenders(chat) else {
            return recorders.isEmpty ? String(localized: "schreibt …") : String(localized: "nimmt Sprachnachricht auf …")
        }
        let names = (recorders.isEmpty ? list : recorders).map { groups.names[$0.key] ?? String(localized: "Jemand") }.joined(separator: ", ")
        if recorders.isEmpty { return String(localized: "\(names) schreibt …") }
        return recorders.count == 1 ? String(localized: "\(names) nimmt eine Sprachnachricht auf …") : String(localized: "\(names) nehmen Sprachnachrichten auf …")
    }

    func isOnline(_ key: String) -> Bool { status.online.contains(key) }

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

    func unblock(_ key: String) async {
        await messenger?.setBlocked(key, false)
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

    /// Verbindung über das Internet ganz aus bzw. wieder an (settings_mesh_nodes der App) – die Liste bleibt gemerkt.
    func setNodesEnabled(_ on: Bool) async {
        guard on == (pausedNodes != nil) else { return }
        let list = pausedNodes ?? nodes
        pausedNodes = on ? nil : list
        if on { shared.removeObject(forKey: "nodes.paused") } else { shared.set(list, forKey: "nodes.paused") }
        await setNodes(on ? list : [])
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
