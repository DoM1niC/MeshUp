import Foundation
import MeshUpCore
import Observation

/// Verbundene Netze in der Oberfläche (ui/networks der App): Bridges, Konten, laufende Anmeldung, Abgleich und der Stand des
/// offenen Netz-Chats. Lädt neu, wenn sich Chatliste oder offener Chat ändern (beobachtet das AppModel wie Integrations) –
/// ohne gekoppelte Bridge bleibt alles leer und unsichtbar.
@MainActor
@Observable
final class NetworksModel {
    static let shared = NetworksModel()

    private(set) var bridges: [NetBridge] = []
    private(set) var logins: [String: [NetLogin]] = [:]
    /// Laufende Anmeldung je Bridge.
    private(set) var loginViews: [String: NetLoginView] = [:]
    /// Abgleich des Verlaufs je Bridge.
    private(set) var sync: [String: NetSync] = [:]
    /// Nachladen älterer Nachrichten je Chat.
    private(set) var backfills: [String: NetBackfillView] = [:]
    /// Netz-Chats (ID → Chat) für Plaketten, Zähler und Benachrichtigungen.
    private(set) var chats: [String: NetChatInfo] = [:]

    /// Offener Netz-Chat (nil = der offene Chat ist keiner).
    private(set) var open: NetChatInfo?
    private(set) var openPresence: NetPresence?
    private(set) var openMayWrite = true
    /// Einladungen und Sendefehler der Nachrichten im offenen Chat.
    private(set) var openExtras = NetMessageExtras()
    /// Namen der Kontakte im Netz, die gerade Status haben (x:-ID → Name).
    private(set) var ghostNames: [String: String] = [:]
    /// Status aus Netzen (Status-ID → Bridge, Netz, Ereignis).
    private(set) var storyLinks: [String: NetStoryLink] = [:]
    /// Medien, die die Bridge nicht holen konnte (Datei-ID → Fehler).
    private(set) var mediaProblems: [String: NetError] = [:]
    /// Ziele für eigene Status im Netz (meist keins oder WhatsApp über die eigene Bridge).
    private(set) var statusTargets: [NetStatusTarget] = []
    /// Eigene Status, die auch ins Netz gingen (Status-ID → Netze).
    private(set) var storySends: [String: [String]] = [:]
    /// Hinweise zu eigenen Status im Netz, die der Status-Tab noch zeigen muss.
    var statusProblems: [NetStatusProblem] = []
    /// „Status standardmäßig auch an WhatsApp“: Stellung des Schalters in neuen Status.
    var statusDefault = UserDefaults.standard.bool(forKey: NetworksModel.statusDefaultKey) {
        didSet { UserDefaults.standard.set(statusDefault, forKey: NetworksModel.statusDefaultKey) }
    }

    private static let statusDefaultKey = "net.statusDefault"

    /// Einladungen in Communitys der Netze, laufende Aktionen an Mitgliedern (Chat → Mitglied) – Networks/NetManage.swift.
    private(set) var spaceInvites: [NetSpaceInvite] = []
    private(set) var memberOps: [String: [String: NetMembers.Action]] = [:]
    /// Netze, in denen sich eine Community anlegen lässt.
    private(set) var communityTargets: [NetCommunityTarget] = []
    /// „Medien sofort laden“ und „Online-Status austauschen“ samt Netzen, die ihn kennen.
    private(set) var mediaAuto = true
    private(set) var presenceOn = true
    private(set) var presenceNetworks: [String] = []

    /// Kopplungslink aus einem Link (meshup://bridge?…) – wartet auf Bestätigung.
    var incomingLink: String?
    /// Ergebnis der letzten Kopplung bzw. eines Befehls als Satz (Hinweis über der Oberfläche).
    var message: String?

    private var started = false
    private var pending: Task<Void, Never>?

    var hasBridges: Bool { !bridges.isEmpty }

    /// Beim Start der App (IntegrationRootAdditions): beobachten und einmal laden.
    func start() {
        guard !started else { return }
        started = true
        observe()
        Task { await refresh() }
        #if DEBUG
        NetTestHooks.start()
        #endif
    }

    private func observe() {
        withObservationTracking {
            _ = AppModel.shared.chats
            _ = AppModel.shared.messages
            _ = AppModel.shared.openChat
            _ = StatusModel.shared.stories
        } onChange: {
            Task { @MainActor in
                NetworksModel.shared.scheduleRefresh()
                NetworksModel.shared.observe()
            }
        }
    }

    /// Mehrere Änderungen kurz hintereinander zusammenfassen.
    private func scheduleRefresh() {
        pending?.cancel()
        pending = Task {
            try? await Task.sleep(nanoseconds: 80_000_000)
            guard !Task.isCancelled else { return }
            await refresh()
        }
    }

    func refresh() async {
        guard let m = AppModel.shared.messenger else { return }
        let bridges = await m.netBridges()
        var logins = [String: [NetLogin]]()
        var views = [String: NetLoginView]()
        var sync = [String: NetSync]()
        for b in bridges {
            logins[b.key] = await m.netLogins(of: b.key)
            if let v = await m.netLoginView(b.key) { views[b.key] = v }
            if let s = await m.netSync(b.key) { sync[b.key] = s }
        }
        let list = bridges.isEmpty ? [] : await m.netChatList()
        if self.bridges != bridges { self.bridges = bridges }
        if self.logins != logins { self.logins = logins }
        if loginViews != views { loginViews = views }
        if self.sync != sync { self.sync = sync }
        let backfills = bridges.isEmpty ? [:] : await m.netBackfills()
        if self.backfills != backfills { self.backfills = backfills }
        let chats = Dictionary(list.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        if self.chats != chats { self.chats = chats }
        let authors = Set(StatusModel.shared.stories.map(\.author).filter(\.isNetChat))
        let names = authors.isEmpty ? [:] : await m.netGhostNames(authors)
        if ghostNames != names { ghostNames = names }
        let links = bridges.isEmpty ? [:] : await m.netStoryLinks()
        if storyLinks != links { storyLinks = links }
        let problems = bridges.isEmpty ? [:] : await m.netMediaProblems()
        if mediaProblems != problems { mediaProblems = problems }
        let targets = bridges.isEmpty ? [] : await m.netStatusTargets()
        if statusTargets != targets { statusTargets = targets }
        let sends = bridges.isEmpty ? [:] : await m.netStorySendNetworks()
        if storySends != sends { storySends = sends }
        let invites = bridges.isEmpty ? [] : await m.netSpaceInvites()
        if spaceInvites != invites { spaceInvites = invites }
        let ops = await m.netMemberOps()
        if memberOps != ops { memberOps = ops }
        let places = bridges.isEmpty ? [] : await m.netCommunityTargets()
        if communityTargets != places { communityTargets = places }
        let media = await m.netMediaAuto, presence = await m.netPresenceEnabled, presenceNets = bridges.isEmpty ? [] : await m.netPresenceNetworks()
        if mediaAuto != media { mediaAuto = media }
        if presenceOn != presence { presenceOn = presence }
        if presenceNetworks != presenceNets { presenceNetworks = presenceNets }
        let statusNotes = await m.takeNetStatusProblems()
        if !statusNotes.isEmpty { statusProblems += statusNotes }
        // Stumm, angeheftet, archiviert, ungelesen: vom Netz abgelehnt – hier gilt wieder der alte Stand.
        if let p = await m.takeNetChatProblems().last { ChatManage.shared.show(String(localized: "Im Netz nicht übernommen: \(NetText.errorText(p.error))")) }
        await refreshOpen(m)
    }

    private func refreshOpen(_ m: Messenger) async {
        guard let chat = AppModel.shared.openChat, chat.isNetChat, let info = await m.netChat(chat) else {
            if open != nil { open = nil }
            openPresence = nil
            openMayWrite = true
            if openExtras != NetMessageExtras() { openExtras = NetMessageExtras() }
            return
        }
        if open != info { open = info }
        let presence = await m.netPresence(chat)
        if openPresence != presence { openPresence = presence }
        let may = await m.netMayWrite(chat)
        if openMayWrite != may { openMayWrite = may }
        let extras = await m.netExtras(chat: chat)
        if openExtras != extras { openExtras = extras }
    }

    // ---------------------------------------------------------------- Abfragen

    func bridge(_ key: String) -> NetBridge? { bridges.first { $0.key == key } }

    /// Name des Netzes eines Chats, wie ihn seine Bridge nennt („WhatsApp“).
    func networkName(of chat: String) -> String? {
        guard let c = chats[chat] ?? (open?.id == chat ? open : nil) else { return nil }
        return NetText.networkName(c.network, bridge: bridge(c.bridge))
    }

    /// „über WhatsApp“ für Chatliste und Chatkopf; nil = kein Netz-Chat.
    func badge(for chat: String) -> String? {
        networkName(of: chat).map(NetText.via)
    }

    /// Absender über der Blase zeigen? In Gruppen, Communitys und Kanälen eines Netzes.
    func showsSenders(_ chat: String) -> Bool {
        guard chat.isNetChat, let c = open, c.id == chat else { return false }
        return !c.isDirect
    }

    /// Hinweis statt Eingabezeile im offenen Netz-Chat; nil = schreiben erlaubt.
    /// [inThread]: Kommentare in der Ankündigungsgruppe einer WhatsApp-Community gehen auch ohne Schreibrecht.
    func composerNotice(_ chat: String, inThread: Bool = false) -> String? {
        guard let c = open, c.id == chat else { return nil }
        let network = NetText.networkName(c.network, bridge: bridge(c.bridge))
        if bridge(c.bridge)?.paired != true { return String(localized: "Bridge gerade nicht gekoppelt") }
        if c.blocked { return String(localized: "Du hast \(c.title) blockiert. Freigeben geht im Menü oben.") }
        if !c.active { return String(localized: "Du kannst in diesem Chat bei \(network) nicht mehr schreiben.") }
        guard !openMayWrite, !(inThread && c.threadReplies) else { return nil }
        if c.kind == "channel" { return String(localized: "Kanal – nur lesen") }
        switch c.sendRole {
        case "moderator": return String(localized: "Nur Admins und Moderatoren können Nachrichten senden")
        case "admin": return String(localized: "Nur Admins können Nachrichten senden")
        default: return c.announce ? String(localized: "Nur Admins können Nachrichten senden") : String(localized: "Kein Recht, hier zu schreiben")
        }
    }

    /// Dasselbe mit Symbol; ein blockierter Kontakt lässt sich antippen und freigeben, wo die Bridge es kann.
    func chatNotice(_ chat: String, inThread: Bool = false) -> ChatNotice? {
        guard let text = composerNotice(chat, inThread: inThread), let c = open else { return nil }
        guard c.blocked, bridge(c.bridge)?.paired == true else { return ChatNotice(text: text, symbol: c.active ? nil : "person.slash") }
        guard bridge(c.bridge)?.has("block.v1") == true else {
            let network = NetText.networkName(c.network, bridge: bridge(c.bridge))
            return ChatNotice(text: String(localized: "Du hast \(c.title) blockiert. Freigeben geht nur in \(network)."), symbol: "hand.raised")
        }
        return ChatNotice(text: String(localized: "Du hast \(c.title) blockiert. Tippe zum Freigeben."), symbol: "hand.raised") {
            Task { self.message = await self.setBlocked(chat, false) }
        }
    }

    /// Anzahl der Netz-Chats eines Kontos (für „Auch seine Chats löschen“).
    func chatCount(bridge: String, login: NetLogin) -> Int {
        let alone = !(logins[bridge] ?? []).contains { $0.login != login.login && $0.network == login.network }
        return chats.values.filter { $0.bridge == bridge && !$0.hidden && ($0.login == login.login || ($0.login == nil && alone && $0.network == login.network)) }.count
    }

    // ---------------------------------------------------------------- Kopplung

    /// Bridge koppeln; liefert den Satz zum Ergebnis.
    @discardableResult
    func pair(_ link: String) async -> NetPairResult {
        guard let m = AppModel.shared.messenger else { return .invalid }
        let result = await m.pairBridge(link)
        switch result {
        case .sent: message = String(localized: "Kopplung angefragt – warte auf die Bridge …")
        case .already: message = String(localized: "Diese Bridge ist schon gekoppelt – Stand wird neu geholt")
        case .own: message = String(localized: "Das ist dein eigener Code")
        case .invalid: message = String(localized: "Kein gültiger Kopplungscode einer Bridge")
        }
        await AppModel.shared.refresh()
        await refresh()
        return result
    }

    func unpair(_ key: String) async {
        await AppModel.shared.messenger?.unpairBridge(key)
        message = String(localized: "Kopplung aufgehoben")
        await AppModel.shared.refresh()
        await refresh()
    }

    // ---------------------------------------------------------------- Anmeldung

    func startLogin(bridge: String, network: String, flow: String, override: String? = nil) async {
        await AppModel.shared.messenger?.startNetLogin(bridge: bridge, network: network, flow: flow, override: override)
        await refresh()
    }

    func submitLogin(bridge: String, input: [NetKeyValue] = [], cookies: [NetKeyValue] = []) async {
        await AppModel.shared.messenger?.submitNetLogin(bridge: bridge, input: input, cookies: cookies)
        await refresh()
    }

    func closeLogin(bridge: String) async {
        await AppModel.shared.messenger?.closeNetLogin(bridge: bridge)
        await refresh()
    }

    func removeLogin(bridge: String, login: NetLogin, deleteChats: Bool) async {
        await AppModel.shared.messenger?.removeNetLogin(bridge: bridge, login: login.login, deleteChats: deleteChats)
        let network = NetText.networkName(login.network, bridge: self.bridge(bridge))
        message = String(localized: "\(network)-Konto entfernt")
        await AppModel.shared.refresh()
        await refresh()
    }

    // ---------------------------------------------------------------- Chats

    /// Blockieren bzw. freigeben im Netz; liefert einen Fehlersatz oder nil.
    func setBlocked(_ chat: String, _ blocked: Bool, report: Bool = false) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let name = chats[chat]?.title ?? open?.title ?? ""
        let network = networkName(of: chat) ?? NetText.genericNetwork
        let error = await m.setNetBlocked(chat, blocked, reportSpam: report)
        await AppModel.shared.refresh()
        await refresh()
        guard let error else { return nil }
        let reason = NetText.blockError(error, network: network)
        return blocked ? String(localized: "\(name) konnte nicht blockiert werden: \(reason)")
            : String(localized: "\(name) konnte nicht freigegeben werden: \(reason)")
    }

    /// Einer Einladung aus dem Netz folgen; liefert den Satz zum Ergebnis und den Chat, falls schon da.
    func join(chat: String, messageId: String) async -> (text: String?, chat: String?) {
        await join(chat) { await $0.joinNetInvite(chat: chat, messageId: messageId) }
    }

    /// Dasselbe über einen Einladungslink im Text.
    func join(chat: String, link: String) async -> (text: String?, chat: String?) {
        await join(chat) { await $0.joinNetInvite(chat: chat, link: link) }
    }

    /// Einladungslink in einer fremden Nachricht des offenen Chats, dem man hier folgen kann.
    func inviteLink(in message: ChatMessage) -> String? {
        guard !message.outgoing, !message.deleted, message.kind == .text, let c = open, c.id == message.chat, let b = bridge(c.bridge), b.has("groupinvite.v1") else { return nil }
        return NetGroupInvites.link(in: message.text, prefixes: NetGroupInvites.prefixes(b.network(c.network)?.caps))
    }

    private func join(_ chat: String, _ run: @Sendable (Messenger) async -> NetJoinResult) async -> (text: String?, chat: String?) {
        guard let m = AppModel.shared.messenger else { return (nil, nil) }
        let network = networkName(of: chat) ?? NetText.genericNetwork
        let result = await run(m)
        await refresh()
        switch result {
        case .joined(let id): return (nil, id)
        case .pending: return (String(localized: "Beitrittsanfrage gestellt – ein Admin muss dich freigeben."), nil)
        case .failed(let e) where e?.code == "unsupported":
            return (String(localized: "Beitreten aus MeshUp geht mit dieser Bridge nicht – bitte in \(network) am Handy beitreten."), nil)
        case .failed(let e): return (NetText.errorText(e), nil)
        }
    }

    func setArchived(_ chat: String, _ on: Bool) async {
        await AppModel.shared.messenger?.setNetArchived(chat, on)
        await refresh()
    }

    func requestBackfill(_ chat: String) async {
        guard let m = AppModel.shared.messenger else { return }
        let request = Task { await m.requestNetBackfill(chat) }
        // „Ältere Nachrichten werden geladen …“ gleich zeigen, nicht erst mit der Antwort.
        try? await Task.sleep(for: .milliseconds(50))
        await refresh()
        await request.value
        await refresh()
    }

    // ---------------------------------------------------------------- Status, Medien, Neuer Chat, Communitys

    /// Netz eines Status („WhatsApp“); nil = MeshUp-Status.
    func storyNetwork(_ storyId: String) -> String? {
        storyLinks[storyId].map { NetText.networkName($0.network, bridge: bridge($0.bridge)) }
    }

    /// Name der Ziele für eigene Status („WhatsApp“); nil = keins.
    var statusTargetName: String? {
        var names = [String]()
        for t in statusTargets where !names.contains(t.name) { names.append(t.name) }
        return names.isEmpty ? nil : names.formatted(.list(type: .and))
    }

    /// Eigenen Status auch ins Netz (nach dem Posten in MeshUp, ohne darauf zu warten).
    func postStory(_ id: String) async {
        guard let m = AppModel.shared.messenger else { return }
        await m.postNetStory(id)
        await refresh()
    }

    /// Text eines Hinweises zu einem eigenen Status im Netz.
    static func statusProblemText(_ p: NetStatusProblem) -> String {
        p.delete ? String(localized: "Nicht in \(p.target) gelöscht (\(NetText.errorText(p.error))) – der Status bleibt dort.")
            : String(localized: "Status nicht an \(p.target) gesendet: \(NetText.errorText(p.error))")
    }

    /// Netz eines Kontakts im Netz („x:<bridge8>:<netz>:<nutzer>“); nil = keins bekannt.
    func networkName(ofGhost id: String) -> String? {
        guard id.isNetChat else { return nil }
        let parts = id.split(separator: ":")
        guard parts.count >= 3, let b = bridges.first(where: { NetIds.bridgeTag($0.key) == String(parts[1]) }) else { return nil }
        return NetText.networkName(String(parts[2]), bridge: b)
    }

    /// Einzelchat im Netz mit einem Kontakt (für „Chat öffnen“ im Status-Betrachter) – vorhanden oder neu angelegt.
    func directChat(with ghost: String) async -> String? {
        await AppModel.shared.messenger?.netDirectChat(with: ghost)
    }

    /// „Beim Handy nachfordern“; liefert einen Fehlersatz oder nil.
    func requestMedia(_ fileId: String) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let error = await m.requestNetMedia(fileId: fileId)
        await refresh()
        return error.map { NetText.mediaError($0) }
    }

    /// Ziele für „Neuer Chat“: je gekoppelter Bridge die Netze mit einem nicht abgemeldeten Konto.
    var targets: [NetTarget] {
        var out = [NetTarget]()
        for b in bridges where b.paired {
            var seen = Set<String>()
            for l in logins[b.key] ?? [] where !NetText.needsReconnect(NetText.state(l)) && seen.insert(l.network).inserted {
                out.append(NetTarget(bridge: b.key, network: l.network, name: NetText.networkName(l.network, bridge: b)))
            }
        }
        return out
    }

    /// Communitys aus den Netzen (Spaces) mit ihren Gruppen – ohne gesperrte Chats.
    var communities: [NetCommunityBlock] {
        guard chats.values.contains(where: { $0.kind == NetCommunityRules.kindSpace }) else { return [] }
        var activity = [String: Int64]()
        for c in AppModel.shared.chats where c.id.isNetChat { activity[c.id] = c.last?.receivedAt ?? c.contact.createdAt }
        let visible = chats.values.filter { !AccountModel.shared.isLocked($0.id) }
        return NetCommunityRules.overview(Array(visible), activity: activity)
    }

    /// Ungelesene Chats einer Community.
    func unread(_ block: NetCommunityBlock) -> Int {
        let ids = Set(([block.announcements].compactMap { $0 } + block.groups).map(\.id))
        return AppModel.shared.chats.filter { ids.contains($0.id) && $0.unread > 0 }.count
    }
}

/// Ein Netz einer Bridge, in dem ein neuer Chat beginnen kann.
struct NetTarget: Hashable, Identifiable {
    let bridge: String
    let network: String
    let name: String
    var id: String { bridge + "|" + network }
}
