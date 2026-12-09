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
    /// Netz-Chats (ID → Chat) für Plaketten, Zähler und Benachrichtigungen.
    private(set) var chats: [String: NetChatInfo] = [:]

    /// Offener Netz-Chat (nil = der offene Chat ist keiner).
    private(set) var open: NetChatInfo?
    private(set) var openPresence: NetPresence?
    private(set) var openMayWrite = true
    /// Einladungen und Sendefehler der Nachrichten im offenen Chat.
    private(set) var openExtras = NetMessageExtras()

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
    }

    private func observe() {
        withObservationTracking {
            _ = AppModel.shared.chats
            _ = AppModel.shared.messages
            _ = AppModel.shared.openChat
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
        let chats = Dictionary(list.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        if self.chats != chats { self.chats = chats }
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
    func composerNotice(_ chat: String) -> String? {
        guard let c = open, c.id == chat else { return nil }
        let network = NetText.networkName(c.network, bridge: bridge(c.bridge))
        if bridge(c.bridge)?.paired != true { return String(localized: "Bridge gerade nicht gekoppelt") }
        if c.blocked { return String(localized: "Du hast \(c.title) blockiert. Freigeben geht im Menü oben.") }
        if !c.active { return String(localized: "Du kannst in diesem Chat bei \(network) nicht mehr schreiben.") }
        guard !openMayWrite else { return nil }
        if c.kind == "channel" { return String(localized: "Kanal – nur lesen") }
        switch c.sendRole {
        case "moderator": return String(localized: "Nur Admins und Moderatoren können Nachrichten senden")
        case "admin": return String(localized: "Nur Admins können Nachrichten senden")
        default: return c.announce ? String(localized: "Nur Admins können Nachrichten senden") : String(localized: "Kein Recht, hier zu schreiben")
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
        guard let m = AppModel.shared.messenger else { return (nil, nil) }
        let network = networkName(of: chat) ?? NetText.genericNetwork
        let result = await m.joinNetInvite(chat: chat, messageId: messageId)
        await refresh()
        switch result {
        case .joined(let id): return (nil, id)
        case .pending: return (String(localized: "Beitrittsanfrage gestellt – ein Admin muss dich freigeben."), nil)
        case .failed(let e) where e?.code == "unsupported":
            return (String(localized: "Beitreten aus MeshUp geht mit dieser Bridge nicht – bitte in \(network) am Handy beitreten."), nil)
        case .failed(let e): return (NetText.errorText(e), nil)
        }
    }

    func requestBackfill(_ chat: String) async {
        await AppModel.shared.messenger?.requestNetBackfill(chat)
    }
}
