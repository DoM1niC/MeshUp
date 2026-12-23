import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Laufzeitstand der verbundenen Netze (nur im Speicher): wartende Befehle, laufende Anmeldungen, Abgleich, Online-Status.
final class NetRuntime {
    var waiting = [String: CheckedContinuation<NetResult?, Never>]()
    /// Verschickte Befehle, auf die noch niemand wartet – und Antworten, die in dieser Lücke schon kamen.
    var sending = Set<String>()
    var early = [String: NetResult]()
    var logins = [String: NetLoginView]()
    var sync = [String: NetSync]()
    /// Nachladen älterer Nachrichten je Chat.
    var backfills = [String: NetBackfillView]()
    var presence = [String: NetPresence]()
    var fetchingAvatars = Set<String>()
    var avatarBackoff = NetAvatarBackoff()
    /// Eigene Bearbeitungen, Reaktionen, Löschungen und Stimmen, bis die Bridge sie bestätigt (txn → Art und Chat).
    var pendingOps = [String: (kind: String, chat: String, undo: NetOpUndo?)]()
    /// Änderungen an eigenen Nachrichten, die die Bridge noch nicht bestätigt hat (Nachrichten-ID → Inhalte): gehen danach hinaus.
    var deferred = [String: [(payload: Payload, undo: NetOpUndo?)]]()
    /// Einstellungen von Chats, die das Netz ablehnte – bis die Oberfläche sie zeigt.
    var chatProblems = [NetChatProblem]()
    var watchTask: Task<Void, Never>?
    var watched: String?
    /// Medien, die die Bridge nicht holen konnte (Datei-ID → Fehler; NetResult „file:<id>“).
    var mediaProblems = [String: NetError]()
    /// Datei-ID → wann zuletzt geprüft wurde, ob das Gateway ihr Medium wiederherstellen muss (nur im Speicher).
    var restoreChecked = [String: Date]()
    /// Umfrageergebnisse über die Bridge (Networks/NetPollResults.swift).
    var polls = NetPollResultCache()
    /// Man selbst je Bridge (eigenes Konto, weitere eigene Nummern) – kurz zwischengespeichert.
    var ownKeys = [String: (at: Date, keys: Set<String>)]()
    /// Kontaktlisten der Netze (Bridge|Netz → Liste, Zeit), zehn Minuten frisch (NetContactBook).
    var contactBooks = [String: (at: Date, people: [NetPerson])]()
    /// Laufende Löschungen eigener Status im Netz (txn → Netz), für den Hinweis bei Ablehnung.
    var statusDeletes = [String: String]()
    /// Eigene Status, die das Netz nicht annahm bzw. nicht löschte – bis die Oberfläche sie zeigt.
    var statusProblems = [NetStatusProblem]()
    /// Kontakte, deren Info („ghost_info“) für ein fehlendes Profilbild erfragt wurde – wann (Share/ChatTargets.swift).
    var infoAsked = [String: Date]()
    /// Laufende Aktionen an Mitgliedern: Chat → Mitglied → Aktion (Messenger+NetMembers).
    var memberOps = [String: [String: NetMembers.Action]]()
    /// Zähler je Netz-Chat, wächst mit jedem NetChat – darauf wartet eine Einladung.
    var chatVersions = [String: Int]()
    /// Ghost-IDs zu x:-IDs, die sich nicht umkehren lassen.
    var memberGhosts = [String: String]()
    /// Chats und Befehle („Chat/Befehl“), die die Bridge mit „unsupported“ abgelehnt hat.
    var unsupported = Set<String>()
}

/// Laufende Anmeldung bei einer Bridge (LoginView der App): Netz, Weg, Vorgang, aktueller Schritt, Fehler (Code).
public struct NetLoginView: Sendable, Equatable {
    public var network: String
    public var flow: String
    public var process: String?
    public var step: NetLoginStep?
    public var error: NetError?

    /// Fertig bzw. gescheitert – die Bridge hat den Vorgang beendet.
    public var finished: Bool { ["complete", "error", "cancelled"].contains(step?.type ?? "") }
}

/// Ergebnis von „Bridge koppeln“.
public enum NetPairResult: Sendable, Equatable {
    case sent
    case already
    case own
    case invalid
}

/// Ergebnis von „Beitreten“ zu einer Einladung aus dem Netz.
public enum NetJoinResult: Sendable, Equatable {
    case joined(chat: String?)
    /// Beitrittsanfrage gestellt – ein Admin muss freigeben.
    case pending
    case failed(NetError?)
}

/// Verbundene Netze (networks/Networks.kt der App): eigene Bridge koppeln, Logins, Chats und Kontakte im Netz, Ereignisse,
/// Senden, Lesen, Tippen, Online-Status, Blockieren, Einladungen. Bewusst unauffällig: Ohne gekoppelte Bridge passiert nichts.
///
/// Chats eines Netzes heißen hier „x:<bridge8>:<chat>“ (NetIds); ihre Nachrichten liegen in messages wie andere, die Ereignis-ID
/// bzw. eigene Kennung (txn) in net_messages. Eingehende tragen die Ereignis-ID als ID; eigene behalten ihre ID, die Ereignis-ID
/// kommt mit dem Echo bzw. der Quittung dazu.
extension Messenger {
    /// Hello.FEATURE_NETWORKS | FEATURE_NET_CALLS | FEATURE_NET_BATCH: Diese Geräte verstehen net-*, Anrufe über die eigene
    /// Bridge (CallSignal.net, Calls/Messenger+NetCalls) und gebündelte Schnappschüsse.
    static let netHelloFeatures = 32 | 64 | 128

    static let netPairId = "net-pair"
    static let netLoginStartId = "net-login-start"
    static let netLoginSubmitId = "net-login-submit"
    static let netLogoutId = "net-logout"
    static let netPairTtlMs: Int64 = 15 * 60_000
    static let netLoginTtlMs: Int64 = 10 * 60_000
    static let netCommandTimeout: TimeInterval = 30
    /// Beitreten und Blockieren: Das Netz selbst antwortet oft erst spät (JOIN_INVITE_TIMEOUT_MS der App).
    static let netSlowTimeout: TimeInterval = 70
    static let netMaxBackfill = 2000
    static let netMaxMembers = 1024
    static let netTypingMs: Int64 = 6_000
    static let netWatchInterval: UInt64 = 30_000_000_000

    // ---------------------------------------------------------------- Abfragen für die Oberfläche

    public func netBridges() -> [NetBridge] { store.netBridges() }
    public func netLogins(of bridge: String) -> [NetLogin] { store.netLogins(bridge) }
    public func netLoginView(_ bridge: String) -> NetLoginView? { net.logins[bridge] }
    public func netSync(_ bridge: String) -> NetSync? { net.sync[bridge] }
    public func netBackfills() -> [String: NetBackfillView] { net.backfills }
    public func netChat(_ id: String) -> NetChatInfo? { store.netChat(id) }
    public func netGhost(_ id: String) -> NetGhostInfo? { store.netGhost(id) }
    public func netInvite(chat: String, id: String) -> NetGroupInvite? { store.netInvite(chat: chat, id: id) }
    public func netSendError(chat: String, id: String) -> String? { store.netSendError(chat: chat, id: id) }
    public func netBridge(of chat: String) -> NetBridge? { store.netChat(chat).flatMap { store.netBridge($0.bridge) } }
    /// Alle Netz-Chats (auch ausgeblendete) – für Plaketten und Zähler der Oberfläche.
    public func netChatList() -> [NetChatInfo] { store.netChats() }
    public func netExtras(chat: String) -> NetMessageExtras { store.netExtras(chat: chat) }

    /// Online-Status des Gegenübers eines Einzelchats (nur, solange der Chat offen ist und die Bridge presence.v1 kann).
    public func netPresence(_ chat: String) -> NetPresence? {
        store.netChat(chat)?.peer.flatMap { net.presence[$0] }
    }

    /// Namen der Absender in einem Netz-Chat (Mitglieder und Kontakte im Netz) für die Absenderzeile.
    public func netNames(_ chat: String) -> [String: String] {
        guard let c = store.netChat(chat) else { return [:] }
        var out = [String: String]()
        for m in c.members where !m.name.isEmpty { out[m.key] = m.name }
        for key in store.senders(chat: chat) where out[key] == nil {
            if let name = store.netGhost(key)?.name, !name.isEmpty { out[key] = name }
        }
        return out
    }

    // ---------------------------------------------------------------- Andockstellen im Kern

    /// Beim Start: Frames der Bridge (NET_SIGNAL, NET_PRESENCE) anbinden.
    func startNetworks() async {
        await engine.setNetFrames { [weak self] peer, type, body in await self?.onNetFrame(peer, type, body) }
    }

    /// Chatliste: Netz-Chats dazu, die Bridge selbst (ein gespeicherter Kontakt ohne Chat) heraus.
    func mergeNetChats(_ chats: [ChatSummary]) -> [ChatSummary] {
        let bridges = Set(store.netBridges().map(\.key))
        guard !bridges.isEmpty else { return chats }
        let net = store.netSummaries()
        return (chats.filter { !bridges.contains($0.id) } + net).sorted {
            if $0.settings.pinned != $1.settings.pinned { return $0.settings.pinned }
            return ($0.last?.receivedAt ?? $0.contact.createdAt) > ($1.last?.receivedAt ?? $1.contact.createdAt)
        }
    }

    /// Attrappe als Kontakt für einen Netz-Chat (Titel, blockiert) – wie bei Gruppen steht er nicht in contacts.
    func netContact(_ key: String) -> Contact? {
        guard let c = store.netChat(key) else { return nil }
        var contact = Contact(key: key, name: c.title, saved: true, createdAt: c.createdAt)
        contact.blocked = c.blocked
        return contact
    }

    // ---------------------------------------------------------------- Kopplung

    /// Bridge über ihren Kopplungslink koppeln: B als gespeicherter, bestätigter Kontakt ohne Chat, Vorstellung und NetPair.
    /// Die Antwort (NetResult „net-pair“, NetHello, Schnappschuss) bestätigt die Kopplung.
    public func pairBridge(_ link: String) async -> NetPairResult {
        guard let p = BridgeLink.parse(link) else { return .invalid }
        let key = p.keyHex
        if key == myKey { return .own }
        let now = Store.now()
        if let existing = store.netBridge(key), existing.paired {
            // Noch einmal anstoßen: Die Bridge schickt den Schnappschuss neu.
            await sendToBridge(key, .pair(secret: p.secret, name: profileName), ttlMs: Messenger.netPairTtlMs)
            return .already
        }
        var b = store.netBridge(key) ?? NetBridge(key: key, name: p.name, createdAt: now)
        b.name = p.name
        b.addresses = p.addresses
        b.pairError = nil
        store.upsertNetBridge(b)
        var c = store.contact(key) ?? Contact(key: key, name: p.name, saved: true, createdAt: now)
        c.saved = true
        c.verified = true
        c.blocked = false
        if c.name.isEmpty { c.name = p.name }
        let nodes = NodeAddress.clean(p.addresses, allowLocal: configuration.allowLocalNodes)
        if !nodes.isEmpty { c.nodes = nodes }
        store.upsert(c)
        await contactsChanged()
        // Vorstellung (Profil mit Postfach-Hinweisen) zuerst, dann das Geheimnis.
        var ids = (try? await profileIfNeeded(key)) ?? []
        if let id = try? seal(.net(.pair(secret: p.secret, name: profileName)), to: key, messageId: nil, ttlMs: Messenger.netPairTtlMs) { ids.append(id) }
        await engine.announce(ids)
        await refreshWanted()
        emit(.changed(chat: nil))
        log.info("Kopplung mit Bridge \(key.prefix(8), privacy: .public) angestoßen")
        return .sent
    }

    /// Kopplung aufheben: NetUnpair an die Bridge, hier alles vergessen (im Netz selbst ändert sich nichts).
    public func unpairBridge(_ key: String) async {
        guard let b = store.netBridge(key) else { return }
        if b.paired { await sendToBridge(key, .unpair(at: Store.now())) }
        for c in store.netChats(bridge: key) {
            store.deleteNetChat(c.id)
            if let peer = c.peer { store.setAvatar(peer, nil) }
            store.setAvatar(c.id, nil)
        }
        for n in Set(b.networks.map(\.id) + store.netLogins(key).map(\.network)) {
            net.contactBooks["\(key)|\(n)"] = nil
            store.setSetting(Messenger.netBookKey(key, n), nil)
        }
        store.deleteNetLogins(key)
        store.deleteNetGhosts(key)
        forgetNetStories(bridge: key)
        for i in store.netSpaceInvites() where i.bridge == key { forgetNetSpaceInvite(i.id) }
        store.deleteNetBridge(key)
        net.logins[key] = nil
        net.sync[key] = nil
        let mine = "x:\(NetIds.bridgeTag(key)):"
        net.presence = net.presence.filter { !$0.key.hasPrefix(mine) }
        net.backfills = net.backfills.filter { !$0.key.hasPrefix(mine) }
        if var c = store.contact(key) {
            c.saved = false
            c.verified = false
            store.upsert(c)
        }
        await contactsChanged()
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Anmeldung in einem Netz

    /// Anmeldung beginnen; [override] = bestehendes Konto neu verbinden („Neu verbinden“).
    public func startNetLogin(bridge: String, network: String, flow: String, override: String? = nil) async {
        net.logins[bridge] = NetLoginView(network: network, flow: flow)
        emit(.changed(chat: nil))
        await sendToBridge(bridge, .loginStart(flow: flow, network: network, override: override), ttlMs: Messenger.netLoginTtlMs)
    }

    /// Eingaben des aktuellen Schritts (Feld-ID → Wert); beim Cookie-Login (Schritt „cookies“) die gesammelten Werte als [cookies].
    public func submitNetLogin(bridge: String, input: [NetKeyValue] = [], cookies: [NetKeyValue] = []) async {
        guard var view = net.logins[bridge], let process = view.process ?? view.step?.process else { return }
        view.error = nil
        net.logins[bridge] = view
        emit(.changed(chat: nil))
        await sendToBridge(bridge, .loginSubmit(NetLoginSubmit(process: process, input: input, cookies: cookies)), ttlMs: Messenger.netLoginTtlMs)
    }

    /// Anmeldung schließen: läuft sie noch, bei der Bridge abbrechen.
    public func closeNetLogin(bridge: String) async {
        guard let view = net.logins.removeValue(forKey: bridge) else { return }
        emit(.changed(chat: nil))
        if !view.finished, let process = view.process ?? view.step?.process {
            await sendToBridge(bridge, .loginCancel(process: process), ttlMs: Messenger.netLoginTtlMs)
        }
    }

    /// Konto im Netz entfernen (abmelden); mit [deleteChats] auch seine Chats hier.
    public func removeNetLogin(bridge: String, login: String, deleteChats: Bool) async {
        await sendToBridge(bridge, .logout(login: login))
        let network = store.netLogin(bridge, login)?.network
        store.deleteNetLogins(bridge, login: login)
        if deleteChats {
            let alone = !store.netLogins(bridge).contains { $0.network == network }
            for c in store.netChats(bridge: bridge) where c.login == login || (c.login == nil && alone && c.network == network) {
                store.deleteNetChat(c.id)
            }
        }
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Befehle

    /// Befehl an die Bridge (NetCommand) und auf die Antwort warten; nil = keine Antwort.
    func netCommand(_ bridge: String, _ cmd: String, _ args: [String: Any]? = nil, timeout: TimeInterval = Messenger.netCommandTimeout) async -> NetResult? {
        let id = "\(cmd):\(UUID().uuidString.lowercased())"
        let json = args.flatMap { try? JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }.flatMap { String(data: $0, encoding: .utf8) }
        net.sending.insert(id)
        let sent = await sendToBridge(bridge, .command(id: id, cmd: cmd, args: json))
        net.sending.remove(id)
        if let result = net.early.removeValue(forKey: id) { return result }
        guard sent else { return nil }
        let wait = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
            await self?.resolveNetCommand(id, nil)
        }
        defer { wait.cancel() }
        return await withCheckedContinuation { (c: CheckedContinuation<NetResult?, Never>) in
            net.waiting[id] = c
        }
    }

    private func resolveNetCommand(_ id: String, _ result: NetResult?) {
        if let waiting = net.waiting.removeValue(forKey: id) {
            waiting.resume(returning: result)
        } else if let result, net.sending.contains(id) {
            net.early[id] = result
        }
    }

    static func netData(_ r: NetResult?) -> [String: Any]? {
        r?.data.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    }

    /// Kontakt im Netz blockieren bzw. freigeben (block.v1); nil = erledigt, sonst der Fehler.
    public func setNetBlocked(_ chat: String, _ blocked: Bool, reportSpam: Bool = false) async -> NetError? {
        guard let c = store.netChat(chat), c.isDirect, let b = store.netBridge(c.bridge), b.has("block.v1") else {
            return NetError(code: "unsupported")
        }
        var args: [String: Any] = ["chatId": c.remoteId, "block": blocked]
        if blocked && reportSpam { args["reportSpam"] = true }
        let r = await netCommand(b.key, "block", args, timeout: Messenger.netSlowTimeout)
        guard let r else { return NetError(code: "timeout") }
        guard r.ok else { return r.error ?? NetError(code: "unknown") }
        if var now = store.netChat(chat) {
            now.blocked = (Messenger.netData(r)?["blocked"] as? Bool) ?? blocked
            store.upsertNetChat(now)
        }
        emit(.changed(chat: chat))
        return nil
    }

    /// Einladung aus einer Nachricht annehmen (groupinvite.v1).
    public func joinNetInvite(chat: String, messageId: String) async -> NetJoinResult {
        guard let c = store.netChat(chat), let invite = store.netInvite(chat: chat, id: messageId), let b = store.netBridge(c.bridge),
              b.has("groupinvite.v1") else { return .failed(NetError(code: "unsupported")) }
        var args: [String: Any] = ["chatId": c.remoteId, "jid": invite.jid, "code": invite.code]
        if invite.expiresAt > 0 { args["expiresAt"] = invite.expiresAt }
        if let inviter = invite.inviter { args["inviter"] = inviter }
        return await joinNet(c, args, name: invite.name, parent: invite.parent)
    }

    /// Über einen Einladungslink im Text beitreten ([NetGroupInvites.link]).
    public func joinNetInvite(chat: String, link: String) async -> NetJoinResult {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.has("groupinvite.v1") else { return .failed(NetError(code: "unsupported")) }
        return await joinNet(c, ["chatId": c.remoteId, "link": link], name: nil, parent: false)
    }

    private func joinNet(_ c: NetChatInfo, _ args: [String: Any], name: String?, parent: Bool) async -> NetJoinResult {
        guard let r = await netCommand(c.bridge, "join_invite", args, timeout: Messenger.netSlowTimeout) else { return .failed(NetError(code: "timeout")) }
        guard r.ok else { return .failed(r.error) }
        let data = Messenger.netData(r)
        if data?["pending"] as? Bool == true { return .pending }
        guard let remote = data?["chatId"] as? String else { return .joined(chat: nil) }
        let id = NetIds.chat(c.bridge, remote)
        // Bis die Bridge ihren Stand schickt, steht der Chat schon mit dem Namen aus der Einladung da.
        if store.netChat(id) == nil {
            store.upsertNetChat(NetChatInfo(id: id, bridge: c.bridge, remoteId: remote, network: c.network, kind: parent ? NetCommunityRules.kindSpace : "group",
                                            login: c.login, title: name.map { String($0.prefix(Messenger.maxName)) } ?? c.network, createdAt: Store.now()))
            emit(.changed(chat: id))
        }
        return .joined(chat: id)
    }

    /// Ältere Nachrichten eines Chats bei der Bridge anfordern (beim Hochscrollen). Kommen als NetBackfill, bei WhatsApp erst, wenn das
    /// Handy geantwortet hat. Gibt es nichts Älteres, fragt die App eine Stunde lang nicht mehr.
    public func requestNetBackfill(_ chat: String) async {
        guard let c = store.netChat(chat) else { return }
        let now = Store.now()
        if let s = net.backfills[chat], now - s.at < (s.loading ? NetBackfillView.loadingMs : NetBackfillView.doneMs) { return }
        net.backfills[chat] = NetBackfillView(loading: true, at: now)
        emit(.changed(chat: chat))
        let r = await netCommand(c.bridge, "backfill", ["chatId": c.remoteId], timeout: Double(NetBackfillView.loadingMs) / 1000)
        // Inzwischen kam der Verlauf schon (NetBackfill) oder jemand hat neu gefragt.
        guard net.backfills[chat]?.at == now else { return }
        if NetBackfillView.isDone(r) {
            net.backfills[chat] = NetBackfillView(done: true, at: Store.now())
        } else if NetBackfillView.isPending(r) {
            // Läuft beim Handy weiter: Die Anzeige bleibt, bis der Verlauf kommt oder die Frist abläuft.
            Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(NetBackfillView.loadingMs))
                await self?.endNetBackfill(chat, startedAt: now)
            }
        } else {
            net.backfills[chat] = nil
        }
        emit(.changed(chat: chat))
    }

    private func endNetBackfill(_ chat: String, startedAt: Int64) {
        guard let s = net.backfills[chat], s.loading, s.at == startedAt else { return }
        net.backfills[chat] = nil
        emit(.changed(chat: chat))
    }

    // ---------------------------------------------------------------- Eingang

    /// Eingang der Inhalte des Bereichs verbundene Netze (net-*, über eine eigene Bridge). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onNetPayload(_ sender: String, _ payload: NetPayload, arrival: EnvelopeArrival) async throws {
        // Nur von einer selbst gekoppelten Bridge; sonst still verwerfen (wie eine ältere Version).
        guard var b = store.netBridge(sender) else { return }
        let now = Store.now()
        var pairFailed = false
        if case .result(let r) = payload, r.id == Messenger.netPairId, !r.ok { pairFailed = true }
        var changed = false
        if !b.paired && !pairFailed {
            b.pairedAt = now
            b.pairError = nil
            changed = true
            log.info("Bridge \(sender.prefix(8), privacy: .public) gekoppelt")
        }
        if now - b.lastSeen >= 60_000 {
            b.lastSeen = now
            changed = true
        }
        if changed {
            store.upsertNetBridge(b)
            emit(.changed(chat: nil))
        }
        try await handleNet(b, payload, nested: false)
    }

    /// Wirft, wenn die Datenbank eine Nachricht nicht speichern konnte: Der Umschlag bleibt unquittiert, die Bridge schickt ihn wieder.
    private func handleNet(_ b: NetBridge, _ payload: NetPayload, nested: Bool) async throws {
        switch payload {
        case .hello(let h): onNetHello(b, h)
        case .result(let r): onNetResult(b, r)
        case .state(let s): onNetState(b, s)
        case .loginStep(let s): onNetLoginStep(b, s)
        case .chat(let c): await onNetChat(b, c)
        case .chatGone(let chatId, _):
            let id = NetIds.chat(b.key, chatId)
            store.deleteNetChat(id)
            forgetNetSpaceInvite(id)
            emit(.changed(chat: id))
        case .ghost(let g): await onNetGhost(b, g)
        case .event(let e): try await onNetEvent(b, e, backfill: false)
        case .backfill(let bf):
            for var e in bf.events.prefix(Messenger.netMaxBackfill) {
                e.chatId = bf.chatId
                try await onNetEvent(b, e, backfill: true)
            }
            // Ältere Nachrichten auf Abruf (rückwärts): Der Chat lädt nicht mehr.
            let id = NetIds.chat(b.key, bf.chatId)
            if !bf.forward, !bf.more, net.backfills.removeValue(forKey: id) != nil { emit(.changed(chat: id)) }
        case .receipt(let r): onNetReceipt(b, r)
        case .ack(let a): onNetAck(b, a)
        case .sync(let s):
            net.sync[b.key] = s
            emit(.changed(chat: nil))
        case .batch(let items):
            // Gebündelt (Schnappschuss): der Reihe nach wie einzeln – nicht verschachtelt.
            guard !nested else { return }
            for data in NetPayload.unpack(items) {
                guard case .net(let inner)? = try? Payload.decode(data) else { continue }
                if case .batch = inner { continue }
                try await handleNet(store.netBridge(b.key) ?? b, inner, nested: true)
            }
        case .loginStart, .loginSubmit, .loginCancel, .logout, .send, .read, .command, .pair, .unpair:
            // Nur Geräte → Bridge; von einer Bridge sinnlos.
            break
        }
    }

    private func onNetHello(_ b: NetBridge, _ h: NetHello) {
        var n = store.netBridge(b.key) ?? b
        n.version = h.version
        n.gateway = h.gateway
        n.upstream = h.upstream
        n.sourceUrl = h.sourceUrl
        n.networks = h.networks
        n.features = h.features
        n.connected = h.connected
        if !h.owner.isEmpty { n.owner = h.owner }
        let name = String(h.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
        if !name.isEmpty { n.name = name }
        store.upsertNetBridge(n)
        emit(.changed(chat: nil))
    }

    private func onNetResult(_ b: NetBridge, _ r: NetResult) {
        if net.waiting[r.id] != nil || net.sending.contains(r.id) {
            resolveNetCommand(r.id, r)
            return
        }
        if r.id.hasPrefix(Messenger.netFileResult) {
            onNetFileResult(String(r.id.dropFirst(Messenger.netFileResult.count)), r)
            return
        }
        switch r.id {
        case Messenger.netPairId:
            guard !r.ok, var n = store.netBridge(b.key) else { return }
            n.pairError = r.error?.message ?? r.error?.code ?? "unknown"
            store.upsertNetBridge(n)
        case Messenger.netLoginStartId, Messenger.netLoginSubmitId:
            guard var view = net.logins[b.key] else { return }
            if !r.ok {
                view.error = r.error ?? NetError(code: "unknown")
            } else if r.id == Messenger.netLoginStartId, let process = Messenger.netData(r)?["process"] as? String {
                view.process = process
            }
            net.logins[b.key] = view
        default:
            return
        }
        emit(.changed(chat: nil))
    }

    private func onNetState(_ b: NetBridge, _ s: NetState) {
        let now = Store.now()
        let at = (1...now).contains(s.at) ? s.at : now
        let old = store.netLogin(b.key, s.login)
        // Gerade abgemeldet: späte Zustände legen das Konto nicht wieder an.
        if old == nil, ["LOGGED_OUT", "DELETED"].contains(s.state) { return }
        store.upsertNetLogin(NetLogin(bridge: b.key, login: s.login, network: s.network, remoteName: s.remoteName ?? old?.remoteName,
                                      phone: s.phone ?? old?.phone, state: s.state, error: s.error?.nilIfEmpty, message: s.message?.nilIfEmpty,
                                      phoneLastSeen: (1...now).contains(s.phoneLastSeen) ? s.phoneLastSeen : (old?.phoneLastSeen ?? 0), updatedAt: at))
        emit(.changed(chat: nil))
    }

    private func onNetLoginStep(_ b: NetBridge, _ s: NetLoginStep) {
        var view = net.logins[b.key] ?? NetLoginView(network: s.network, flow: s.flow)
        // Schritte eines anderen (alten) Vorgangs zählen nicht.
        if let process = view.process, process != s.process { return }
        view.process = s.process
        view.step = s
        view.error = s.type == "error" ? (s.error ?? NetError(code: "login_failed")) : nil
        net.logins[b.key] = view
        emit(.changed(chat: nil))
    }

    private func onNetChat(_ b: NetBridge, _ c: NetChat) async {
        // Einladung in einen Space (spaceinvite.v1): noch kein Chat (Messenger+NetCommunities).
        if let invite = c.invite {
            onNetSpaceInvite(b, c, invite)
            return
        }
        let id = NetIds.chat(b.key, c.chatId)
        let existing = store.netChat(id)
        let now = Store.now()
        let dm = c.kind == "dm"
        let peer = dm ? c.dmWith.map { NetIds.ghost(b.key, c.network, $0) } : nil
        let owner = b.owner
        var info = NetChatInfo(id: id, bridge: b.key, remoteId: c.chatId, network: c.network, kind: c.kind, title: "", createdAt: existing?.createdAt ?? now)
        info.login = c.login?.nilIfEmpty ?? existing?.login
        let name = c.name?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty.map { String($0.prefix(Messenger.maxName)) }
        info.title = name ?? existing?.title ?? peer.flatMap { store.netGhost($0)?.name } ?? b.network(c.network)?.displayName ?? c.network
        info.topic = c.topic?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
        info.avatar = c.avatar?.nilIfEmpty
        info.peer = peer
        info.parent = c.parent.map { NetIds.chat(b.key, $0) }
        info.caps = c.caps ?? existing?.caps
        info.active = c.members.isEmpty || c.members.contains { NetIds.isOwner($0.id, owner: owner) && $0.membership == "join" }
        info.blocked = dm && c.blocked
        info.announce = !dm && c.announce
        info.locked = !dm && c.locked
        info.selfAdmin = !dm && (c.selfAdmin || Messenger.netIsAdmin(c.members.first { NetIds.isOwner($0.id, owner: owner) }?.role))
        info.defaultSub = c.defaultSub
        info.readOnly = c.readOnly
        info.sendRole = c.sendRole
        info.memberCount = max(0, c.memberCount)
        info.threadReplies = c.readOnly == true && c.threadReplies
        info.netArchived = c.userLocal?.archived ?? false
        info.netFavorite = c.userLocal?.favorite ?? existing?.netFavorite
        info.members = c.members.filter { $0.membership == "join" }.prefix(Messenger.netMaxMembers).map { m in
            let key = NetIds.isOwner(m.id, owner: owner) ? myKey : NetIds.ghost(b.key, c.network, m.id)
            if key != myKey, NetIds.ghostIdOf(key) != m.id { net.memberGhosts[key] = m.id }
            return NetMemberInfo(key: key, name: String((m.name ?? "").prefix(Messenger.maxName)), role: m.role)
        }
        info.invited = netOthers(b, c, NetMembers.membershipInvite)
        info.banned = netOthers(b, c, NetMembers.membershipBan)
        net.chatVersions[id, default: 0] += 1
        forgetNetSpaceInvite(id)
        // Teilnehmer, die die Bridge (noch) nicht als Ghost gemeldet hat: wenigstens mit dem Namen aus der Mitgliederliste.
        for m in c.members.prefix(Messenger.netMaxMembers) where !NetIds.isOwner(m.id, owner: owner) {
            guard let name = m.name?.nilIfEmpty else { continue }
            store.insertNetGhostIfMissing(NetGhostInfo(id: NetIds.ghost(b.key, c.network, m.id), bridge: b.key, network: c.network, remoteId: m.id, name: name))
        }
        if info != existing { store.upsertNetChat(info) }
        if !dm && info.kind != NetStoryRules.kindStatus && info.kind != NetCommunityRules.kindSpace { updateNetMemberJoins(info) }
        // Was nur das eigene Konto einstellt, kommt aus dem Netz (immer der ganze Stand).
        let local = c.userLocal
        let muteUntil: Int64 = local.map { $0.mutedUntil == -1 ? Int64.max / 2 : ($0.mutedUntil > now ? $0.mutedUntil : 0) } ?? 0
        let current = store.chatSettings(id)
        // Archiviert ist getrennt: Was am Handy im Archiv liegt, verschwindet hier nicht aus der Liste.
        if current.mutedUntil != muteUntil || current.pinned != (local?.pinned ?? false) || current.disappearingMs != max(0, c.disappearingMs) {
            store.updateChatSettings(id) {
                $0.mutedUntil = muteUntil
                $0.pinned = local?.pinned ?? false
                $0.disappearingMs = max(0, c.disappearingMs)
            }
        }
        if !info.hidden { applyNetFlags(id, local, lastFavorite: existing?.netFavorite ?? false) }
        // Gelesen bis … (auf einem anderen Gerät bzw. im Netz).
        if let upTo = local?.readUpTo, let mid = store.netMessageId(chat: id, eventOrTxn: upTo), let m = store.message(mid, chat: id) {
            store.markNetRead(chat: id, upTo: m)
        }
        if info != existing { emit(.changed(chat: id)) }
        // Bild: Gruppen haben ihr eigenes, Einzelchats zeigen das des Gegenübers (kommt mit dessen NetGhost).
        if !dm {
            if let uri = info.avatar, uri != existing?.avatar || store.avatar(of: id) == nil {
                fetchNetAvatar(b.key, uri: uri, owners: [id])
            } else if info.avatar == nil, existing?.avatar != nil {
                if store.setAvatar(id, nil) { emit(.changed(chat: id)) }
            }
        } else if let peer, let uri = store.netGhost(peer)?.avatar, store.avatar(of: id) == nil {
            fetchNetAvatar(b.key, uri: uri, owners: [peer, id])
        }
    }

    static func netIsAdmin(_ role: String?) -> Bool { NetMembers.isAdmin(role) }

    /// Eingeladene bzw. Gebannte eines Chats (für Gruppeninfo und Mitgliederverwaltung); nil = keine.
    private func netOthers(_ b: NetBridge, _ c: NetChat, _ membership: String) -> [NetMemberInfo]? {
        var seen = Set<String>()
        let list = c.members.filter { $0.membership == membership && !NetIds.isOwner($0.id, owner: b.owner) }.prefix(Messenger.netMaxMembers).compactMap { m in
            let key = NetIds.ghost(b.key, c.network, m.id)
            guard seen.insert(key).inserted else { return nil as NetMemberInfo? }
            if NetIds.ghostIdOf(key) != m.id { net.memberGhosts[key] = m.id }
            return NetMemberInfo(key: key, name: String((m.name ?? "").prefix(Messenger.maxName)), role: m.role)
        }
        return list.isEmpty ? nil : list
    }

    private func onNetGhost(_ b: NetBridge, _ g: NetGhost) async {
        let id = NetIds.ghost(b.key, g.network, g.ghostId)
        let old = store.netGhost(id)
        let avatar = g.avatar?.nilIfEmpty
        let info = g.infoAt > 0
        var ghost = NetGhostInfo(id: id, bridge: b.key, network: g.network, remoteId: g.ghostId)
        ghost.name = g.name?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty.map { String($0.prefix(Messenger.maxName)) } ?? old?.name
        ghost.avatar = avatar
        ghost.identifiers = Array(g.identifiers.prefix(16))
        ghost.isBot = g.isBot
        ghost.about = info ? g.about : old?.about
        ghost.aboutAt = info ? (g.aboutAt > 0 ? g.aboutAt : nil) : old?.aboutAt
        ghost.business = info ? g.business?.nilIfEmpty.map { String($0.prefix(Messenger.maxName)) } : old?.business
        ghost.lastSeen = info ? max(g.lastSeen, old?.lastSeen ?? 0) : (old?.lastSeen ?? 0)
        guard ghost != old else { return }
        store.upsertNetGhost(ghost)
        // Einzelchats mit diesem Kontakt: Name (falls die Bridge keinen nennt) und Bild.
        let chats = store.netChats(bridge: b.key).filter { $0.peer == id }
        for var c in chats where c.title == old?.name || c.title == c.network || c.title.isEmpty {
            if let name = ghost.name, name != c.title {
                c.title = name
                store.upsertNetChat(c)
            }
        }
        if let avatar {
            if avatar != old?.avatar || (!chats.isEmpty && store.avatar(of: id) == nil) {
                fetchNetAvatar(b.key, uri: avatar, owners: [id] + chats.map(\.id))
            }
        } else if old?.avatar != nil {
            store.setAvatar(id, nil)
            for c in chats { store.setAvatar(c.id, nil) }
        }
        emit(.changed(chat: chats.first?.id))
    }

    /// Absender eines Ereignisses: das eigene Konto oder die x:-ID des Kontakts im Netz.
    private func netSender(_ b: NetBridge, _ e: NetEvent, network: String) -> String {
        e.fromMe || NetIds.isOwner(e.sender, owner: b.owner) ? myKey : NetIds.ghost(b.key, e.network.isEmpty ? network : e.network, e.sender)
    }

    private func netChatFor(_ b: NetBridge, _ e: NetEvent) -> NetChatInfo {
        let id = NetIds.chat(b.key, e.chatId)
        if let c = store.netChat(id) { return c }
        // Ereignis in einem Chat, den die Bridge noch nicht gemeldet hat: vorläufig, NetChat ergänzt ihn.
        let network = e.network.isEmpty ? "net" : e.network
        let c = NetChatInfo(id: id, bridge: b.key, remoteId: e.chatId, network: network, kind: "", login: e.login,
                            title: b.network(network)?.displayName ?? network, createdAt: Store.now())
        store.upsertNetChat(c)
        return c
    }

    private func onNetEvent(_ b: NetBridge, _ e: NetEvent, backfill: Bool) async throws {
        let chat = netChatFor(b, e)
        let sender = netSender(b, e, network: chat.network)
        let decoded = e.inner.flatMap { try? Payload.decode($0) }
        // Status-Chat: Status der Kontakte im Netz (bzw. eigene, im Netz gepostete) – Messenger+NetStories.
        var isStory = false
        if case .status(.story)? = decoded { isStory = true }
        if chat.kind == NetStoryRules.kindStatus || isStory {
            await onNetStatusEvent(b, chat, e, decoded, sender: sender)
            if e.fromMe, let txn = e.txn { finishNetOp(txn, ok: true, error: nil) }
            return
        }
        // Space-Hüllen haben keinen Verlauf.
        guard !chat.hidden else { return }
        let quiet = backfill || e.silent
        defer { if e.fromMe, let txn = e.txn { finishNetOp(txn, ok: true, error: nil) } }
        if let call = e.call {
            // Anrufe im Netz: Anrufliste und Eintrag im Chat (Calls/Messenger+NetCalls); geführt werden sie über den CallManager.
            onNetCallEvent(b, chat, e, call, sender: sender, quiet: quiet)
            return
        }
        guard let innerData = e.inner else {
            if e.notice?.kind == "view_once_unavailable" {
                onNetViewOnceElsewhere(b, chat, e, sender: sender, quiet: quiet, backfill: backfill)
            } else if let notice = e.notice {
                insertNetNotice(chat.id, id: e.eventId, at: e.at, text: "notice|\(notice.kind)|\(notice.text)")
            }
            return
        }
        guard let inner = decoded else { return }
        switch inner {
        case .message(let m):
            try await onNetMessage(b, chat, e, m, innerData: innerData, sender: sender, quiet: quiet, backfill: backfill)
        case .edit(let id, let text, let editedAt, let mentions):
            guard let mid = store.netMessageId(chat: chat.id, eventOrTxn: id), let m = store.message(mid, chat: chat.id), !m.deleted else { return }
            // Nur der Absender bearbeitet (die Bridge prüft das im Netz; hier gegen Verwechslungen).
            guard m.outgoing ? sender == myKey : (m.sender ?? peerOf(chat)) == sender else { return }
            await applyNetEdit(b, chat, m, text: String(text.prefix(Messenger.maxText)), editedAt: editedAt > 0 ? editedAt : e.at, mentions: mentions, inner: innerData)
        case .delete(let ids):
            let local = ids.prefix(100).compactMap { store.netMessageId(chat: chat.id, eventOrTxn: $0) }
            store.deleteOwn(chat: chat.id, ids: local)
            store.deleteMessages(chat: chat.id, ids: local)
            emit(.changed(chat: chat.id))
        case .reaction(let messageId, let emoji, _, let at):
            guard let mid = store.netMessageId(chat: chat.id, eventOrTxn: messageId) else { return }
            // Eigenes Emoji des Netzes mit Bild: Der Kurzname bleibt die Kennung – länger als ein gewöhnliches Emoji.
            let image = NetEmojiWire.reactionImage(innerData)
            let emoji = String(emoji.prefix(image != nil ? CustomEmojis.maxName : 16))
            // Auf eine eigene Nachricht: Benachrichtigung wie in MeshUp-Chats (Notifications/ReactionNotice.swift).
            let who = chat.isDirect ? nil : netNames(chat.id)[sender] ?? store.netGhost(sender)?.name ?? "?"
            if applyReaction(chat: chat.id, messageId: mid, from: sender, emoji: emoji, at: at > 0 ? at : e.at, quiet: quiet,
                             net: (title: chat.title, who: who)) {
                if let image { applyNetReactionImage(chat: chat.id, id: mid, emoji: emoji, image: image) }
                emit(.changed(chat: chat.id))
            }
        case .vote(let pollId, let choices, _, let at):
            guard let mid = store.netMessageId(chat: chat.id, eventOrTxn: pollId) else { return }
            if store.setVote(chat: chat.id, pollId: mid, voter: sender, choices: choices, at: at > 0 ? at : e.at) { emit(.changed(chat: chat.id)) }
        case .timer(_, let ms, let at):
            if backfill {
                store.updateChatSettings(chat.id) { $0.disappearingMs = max(0, ms) }
            } else {
                applyTimer(chat: chat.id, ms: ms, at: at, byMe: sender == myKey)
            }
        default:
            break
        }
    }

    /// Gegenüber eines Einzelchats (Absender ohne sender-Feld).
    private func peerOf(_ chat: NetChatInfo) -> String { chat.peer ?? chat.id }

    private func onNetMessage(_ b: NetBridge, _ chat: NetChatInfo, _ e: NetEvent, _ raw: MessagePayload, innerData: Data, sender: String,
                              quiet: Bool, backfill: Bool) async throws {
        // Echo einer eigenen Sendung (von hier bzw. einem anderen eigenen Gerät): Ereignis-ID übernehmen, „gesendet“.
        if e.fromMe, let txn = e.txn, var ref = store.netRef(txn: txn), ref.chat == chat.id {
            ref.eventId = e.eventId
            ref.error = nil
            store.setNetRef(ref)
            store.raiseStatus(chat: chat.id, ids: [ref.id], to: .sent)
            emit(.changed(chat: chat.id))
            sendDeferredNetControls(ref.id, chat: chat.id)
            return
        }
        if store.netMessageId(chat: chat.id, eventOrTxn: e.eventId) != nil { return }
        let now = Store.now()
        let outgoing = sender == myKey
        var m = raw
        m.id = e.eventId
        // Datei-Angebote des Gateways kommen oft ohne Prüfsummen (die Bridge holt das Medium erst auf Abruf): Blöcke werden dann
        // über den AEAD-Tag geprüft. Nur ein kaputtes Angebot bleibt ein Hinweis mit dem Namen.
        var fileHint: String?
        if let offer = m.file {
            let count = offer.chunkSize > 0 ? Int((offer.size + Int64(offer.chunkSize) - 1) / Int64(offer.chunkSize)) : 0
            if count == 0 || (!offer.hashes.isEmpty && offer.hashes.count != count * 32) {
                fileHint = "📎 " + offer.name
                m.file = nil
            }
        }
        let invite = NetGroupInvite.from(inner: innerData)
        // Der Verlauf lädt nie von selbst.
        guard var incoming = await incomingMedia(chat.id, m, now: now, verifyByKey: true, autoDownload: !backfill && netMediaAuto && !(e.fromMe && m.viewOnce != nil)) else {
            return
        }
        var text = incoming.text ?? m.text ?? ""
        if let fileHint { text = [text, fileHint].filter { !$0.isEmpty }.joined(separator: "\n") }
        if let invite, text.isEmpty { text = invite.name ?? invite.jid }
        if let poll = m.poll, (m.text ?? "").isEmpty { text = poll.options.joined(separator: " / ") }
        // Live-Standort im Netz: nur die Startposition, gekennzeichnet – nie „live“.
        if let l = m.location, incoming.media?.location != nil { incoming.media?.location?.liveUntil = l.liveInNetwork ? MessageMedia.Location.inNetwork : 0 }
        guard !text.isEmpty || m.image != nil || incoming.media != nil else { return }
        let at = min(max(e.at, 1), now)
        // Thread geprüft und nie verschachtelt, Rückfall-Antwort auf die Wurzel (Chats/ThreadRules.swift).
        let thread = ThreadRules.incoming(m.thread, messageId: e.eventId, story: m.storyId != nil).map { t in
            let local = store.netMessageId(chat: chat.id, eventOrTxn: t) ?? t
            return ThreadRules.normalize(local, known: store.message(local, chat: chat.id))
        }
        let read = outgoing || backfill || (reads(chat.id) && thread == nil)
        // Selbstlöschend ab ihrer eigenen Zeit: Nachgeladener Verlauf lebt nicht noch einmal die volle Dauer, schon Abgelaufenes kommt nicht.
        let expiresAt = Messenger.expiry(from: at, after: m.expiresInMs)
        if expiresAt > 0 && expiresAt <= now { return }
        let quoted = m.replyTo.flatMap { store.netMessageId(chat: chat.id, eventOrTxn: $0) ?? $0 }
        let reply = ThreadRules.fallback(m.replyFallback, replyTo: quoted, thread: thread) ? thread : quoted
        var message = ChatMessage(id: e.eventId, chat: chat.id, outgoing: outgoing, kind: .text, text: String(text.prefix(Messenger.maxText)), sentAt: e.at,
                                  receivedAt: incoming.receivedAt ?? at, status: outgoing ? .sent : .delivered, read: read, replyTo: reply,
                                  expiresAt: expiresAt, edited: false, deleted: false)
        message.sender = outgoing || chat.isDirect ? nil : sender
        guard try store.insertNew(message) else { return }
        store.setNetRef(NetMessageRef(chat: chat.id, id: e.eventId, eventId: e.eventId, txn: e.txn))
        if let invite { store.setNetInvite(chat: chat.id, id: e.eventId, invite) }
        let link = m.link.flatMap { $0.url.hasPrefix("https://") || $0.url.hasPrefix("http://") ? $0 : nil }
        let poll = m.poll.flatMap { p in (m.text ?? "").isEmpty || p.options.count < 2 ? nil : PollInfo(options: Array(p.options.prefix(12)), multiple: p.multiple, endsAt: p.endsAt) }
        if poll != nil || link != nil || thread != nil || m.forwarded {
            store.setExtras(chat: chat.id, id: e.eventId, poll: poll, link: link, thread: thread, forwarded: m.forwarded)
        }
        if let image = m.image, image.count <= Envelope.maxSize {
            store.setImage(chat: chat.id, id: e.eventId, data: image, width: m.imageWidth, height: m.imageHeight)
        }
        // Erwähnungen (Bridge-Link 1.13): nur in Gruppen, nicht an Karten, Umfragen, Standorten und Stickern.
        if !chat.isDirect, !m.mentions.isEmpty, m.poll == nil, incoming.media?.card == nil, incoming.media?.location == nil, incoming.media?.sticker == nil {
            store.setMentions(chat: chat.id, id: e.eventId, Mention.clean(mentionsFromNet(m.mentions, bridge: b, network: chat.network), text: message.text))
        }
        await applyIncomingMedia(chat.id, e.eventId, incoming, now: now)
        // Eigene Emoji des Netzes am Text bzw. an der Bildunterschrift (Chats/CustomEmojis.swift).
        if !m.emojis.isEmpty, m.poll == nil, incoming.media?.card == nil, incoming.media?.location == nil, incoming.media?.sticker == nil {
            applyNetCustomEmojis(chat: chat.id, id: e.eventId, m.emojis, text: message.text)
        }
        emit(.changed(chat: chat.id))
        if read && !outgoing && !backfill { readAlong(chat.id, id: e.eventId) }
        guard !read, !quiet, mayNotify(chat.id, message: e.eventId) else { return }
        let body = ThreadRules.preview(m.poll != nil ? "📊 " + text : (incoming.preview ?? text), thread: thread)
        let preview = chat.isDirect ? body : "\(Messenger.plainLabel(netNames(chat.id)[sender] ?? store.netGhost(sender)?.name ?? "?")): \(body)"
        emit(.incoming(chat: chat.id, messageId: e.eventId, sender: chat.title, preview: preview))
    }

    /// Hinweis im Verlauf (Systemnachricht „net:<art>|…“ – die Oberfläche macht daraus den Satz).
    private func insertNetNotice(_ chat: String, id: String, at: Int64, text: String) {
        let now = Store.now()
        let time = min(max(at, 1), now)
        if store.insert(ChatMessage(id: id, chat: chat, outgoing: false, kind: .system, text: "net:" + text, sentAt: at, receivedAt: time,
                                    status: .read, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)) {
            emit(.changed(chat: chat))
        }
    }

    private func onNetReceipt(_ b: NetBridge, _ r: NetReceipt) {
        let chatId = NetIds.chat(b.key, r.chatId)
        if store.netChat(chatId)?.kind == NetStoryRules.kindStatus {
            onNetStatusReceipt(b, chatId, r)
            return
        }
        guard let chat = store.netChat(chatId), !chat.hidden, let mid = store.netMessageId(chat: chatId, eventOrTxn: r.upTo),
              let m = store.message(mid, chat: chatId) else { return }
        if r.played || r.opened, !r.delivered { return onNetOpened(b, chat, r, m) }
        if NetIds.isOwner(r.reader, owner: b.owner) || r.reader == "self" {
            store.markNetRead(chat: chatId, upTo: m)
        } else if r.delivered {
            store.raiseStatus(chat: chatId, ids: [mid], to: .delivered)
            recordNetReceipt(b, chat, r, upTo: m, delivered: true)
        } else if acceptsReceipts {
            recordNetReceipt(b, chat, r, upTo: m, delivered: false)
            // Wie bei MeshUp: Wer selbst keine Lesebestätigungen sendet, sieht auch keine. Einzelchat: blau, sobald das Gegenüber
            // gelesen hat; Gruppe: erst, wenn alle gelesen haben (Messenger+NetExtras).
            if chat.isDirect {
                _ = store.markReadByPeer(chat: chatId, ids: [mid])
            } else {
                onNetGroupRead(b, chat, reader: r.reader, message: m, at: r.at)
            }
        }
        emit(.changed(chat: chatId))
    }

    private func onNetAck(_ b: NetBridge, _ a: NetAck) {
        let chatId = NetIds.chat(b.key, a.chatId)
        // Eigener Status bzw. seine Löschung im Status-Chat (Networks/Messenger+NetExtras).
        if let txn = a.txn, onNetStatusAck(b, a, txn: txn) {
            finishNetOp(txn, ok: a.ok, error: a.error)
            return
        }
        if let txn = a.txn, var ref = store.netRef(txn: txn) {
            if a.ok {
                if let ev = a.eventId?.nilIfEmpty { ref.eventId = ev }
                ref.error = nil
                store.setNetRef(ref)
                store.raiseStatus(chat: ref.chat, ids: [ref.id], to: a.deliveredTo.isEmpty ? .sent : .delivered)
                confirmNetAck(b, chat: ref.chat, id: ref.id, a)
                sendDeferredNetControls(ref.id, chat: ref.chat)
            } else {
                ref.error = a.error?.code ?? "unknown"
                net.deferred[ref.id] = nil
                store.setNetRef(ref)
                store.raiseStatus(chat: ref.chat, ids: [ref.id], to: .failed)
                log.warning("Sendung von der Bridge abgelehnt: \(a.error?.code ?? "?", privacy: .public)")
            }
            emit(.changed(chat: ref.chat))
        }
        if let txn = a.txn { finishNetOp(txn, ok: a.ok, error: a.error) }
        _ = chatId
    }

    /// Eigene Bearbeitung, Reaktion, Löschung bzw. Stimme abgelehnt: als Hinweis im Chat sagen, woran es lag.
    private func finishNetOp(_ txn: String, ok: Bool, error: NetError?) {
        guard let op = net.pendingOps.removeValue(forKey: txn), !ok else { return }
        if let undo = op.undo { revertNetOp(op.kind, chat: op.chat, undo) }
        insertNetNotice(op.chat, id: "op-\(txn)", at: Store.now(), text: "op-failed|\(op.kind)|\(error?.code ?? "unknown")")
    }

    // ---------------------------------------------------------------- Frames

    func onNetFrame(_ peer: String, _ type: UInt8, _ body: Data) async {
        guard let b = store.netBridge(peer) else { return }
        switch type {
        case NetFrame.signal:
            guard let s = try? NetSignal.decode(body) else { return }
            // Eigenes Tippen (auf dem Handy im Netz) nicht anzeigen.
            if let user = s.user, NetIds.isOwner(user, owner: b.owner) { return }
            let chat = NetIds.chat(b.key, s.chatId)
            guard store.netChat(chat) != nil else { return }
            let ttl = (1...30_000).contains(s.timeoutMs) ? s.timeoutMs : Messenger.netTypingMs
            let user = s.user.map { NetIds.ghost(b.key, NetIds.networkOf($0) ?? "net", $0) } ?? ""
            setTyping(chat, user: user, typing: s.typing, recording: s.recording, ttl: TimeInterval(ttl) / 1000)
        case NetFrame.presence:
            guard netPresenceAllowed, let p = try? NetPresence.decode(body) else { return }
            let network = store.netChats(bridge: b.key).first?.network ?? "net"
            let local = String(NetIds.localpart(p.ghostId, "@").prefix { $0 != "_" })
            let id = NetIds.ghost(b.key, NetIds.cleanNetwork(local) == local ? local : network, p.ghostId)
            net.presence[id] = p
            noteNetLastSeen(id, p)
            emit(.changed(chat: store.netChats(bridge: b.key).first { $0.peer == id }?.id))
        default:
            break
        }
    }

    /// Chat geöffnet bzw. geschlossen: der Bridge sagen, dass er offen ist (NET_WATCH alle 30 s), für Online-Status und Tippen.
    func netOpenChatChanged(_ chat: String?) async {
        let previous = net.watched
        guard previous != chat else { return }
        net.watchTask?.cancel()
        net.watchTask = nil
        net.watched = nil
        if let previous, let c = store.netChat(previous) {
            _ = await engine.sendFrame(to: c.bridge, NetFrame.watch, NetWatch(chatId: c.remoteId, watching: false).encode())
            leaveNetPresence(c)
        }
        guard let chat, let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.has("presence.v1"), netPresenceAllowed else { return }
        net.watched = chat
        let frame = NetWatch(chatId: c.remoteId, watching: true).encode()
        let engine = self.engine
        net.watchTask = Task {
            while !Task.isCancelled {
                _ = await engine.sendFrame(to: b.key, NetFrame.watch, frame)
                try? await Task.sleep(nanoseconds: Messenger.netWatchInterval)
            }
        }
    }

    // ---------------------------------------------------------------- Senden

    /// Payload an die Bridge (Umschlag wie an jeden Kontakt); false = nicht versiegelt.
    @discardableResult
    func sendToBridge(_ bridge: String, _ p: NetPayload, ttlMs: Int64 = Envelope.ttlMs) async -> Bool {
        guard let id = try? seal(.net(p), to: bridge, messageId: nil, ttlMs: ttlMs) else { return false }
        await engine.announce([id])
        await refreshWanted()
        return true
    }

    /// Darf ich hier schreiben? (readonly.v1, Ankündigungsgruppe, verlassene Gruppe, blockierter Kontakt.)
    /// [inThread]: Kommentare in der Ankündigungsgruppe einer WhatsApp-Community gehen auch ohne Schreibrecht (threadreplies.v1).
    public func netMayWrite(_ chat: String, inThread: Bool = false) -> Bool {
        guard let c = store.netChat(chat), c.active, !c.blocked else { return false }
        if inThread && c.threadReplies { return true }
        if let readOnly = c.readOnly { return !readOnly }
        if c.announce || c.kind == "channel" { return c.selfAdmin }
        return true
    }

    /// Nachricht in einen Netz-Chat (aus Messenger.send): wie in MeshUp-Chats gespeichert, als NetSend an die Bridge.
    func sendNet(_ draft: OutgoingMessage, to chat: String) async throws -> String {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired else { throw ProtocolError("Netz-Chat ohne Bridge") }
        guard netMayWrite(chat, inThread: draft.thread != nil) else { throw ProtocolError("Kein Recht, hier zu schreiben") }
        let trimmed = draft.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || draft.image != nil else { throw ProtocolError("Leere Nachricht") }
        let body = netText(draft.text, c)
        let id = UUID().uuidString.lowercased()
        let now = Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: now, status: .pending,
                                 read: true, replyTo: draft.replyTo, expiresAt: ttl > 0 ? now + ttl : 0, edited: false, deleted: false))
        store.setExtras(chat: chat, id: id, poll: draft.poll, link: draft.link, thread: draft.thread, forwarded: draft.forwarded)
        let spans = c.isDirect || draft.storyId != nil ? [] : Mention.clean(draft.mentions, text: body)
        if !spans.isEmpty { store.setMentions(chat: chat, id: id, spans) }
        store.updateChatSettings(chat) { $0.draft = "" }
        if let image = draft.image { store.setImage(chat: chat, id: id, data: image, width: draft.imageWidth, height: draft.imageHeight) }
        store.setNetRef(NetMessageRef(chat: chat, id: id, eventId: nil, txn: id))
        // Antwort auf einen Status aus dem Netz: Zitat des Status hier, im Netz die Antwort auf sein Ereignis.
        let storyLink = draft.storyId.flatMap { store.netStory($0) }
        if let storyLink { store.setStoryRef(chat: chat, id: id, storyId: storyLink.storyId, shared: false) }
        emit(.changed(chat: chat))
        var payload = MessagePayload(id: id, sentAt: now, text: draft.image != nil && body.isEmpty ? nil : body,
                                     replyTo: draft.replyTo.map { store.netEventId(chat: chat, id: $0) ?? $0 } ?? storyLink?.eventId, expiresInMs: ttl)
        payload.image = draft.image
        payload.imageWidth = draft.imageWidth
        payload.imageHeight = draft.imageHeight
        payload.forwarded = draft.forwarded
        payload.mentions = mentionsToNet(spans, bridge: b)
        if b.has("preview.v1") { payload.link = draft.link }
        payload.poll = draft.poll
        payload.thread = draft.thread.map { store.netEventId(chat: chat, id: $0) ?? $0 }
        payload.replyFallback = draft.thread != nil && draft.replyTo == draft.thread
        try await sendNetPayload(b, c, txn: id, .message(payload), messageId: id)
        return id
    }

    /// Medien-Nachricht in einen Netz-Chat (aus Messenger.sendMediaMessage).
    func sendNetMedia(id: String, to chat: String, text: String, replyTo: String?, sentAt: Int64?, media: MessageMedia,
                      image: (data: Data, width: Int, height: Int)?, attachments: [IncomingMedia.Attachment], mentions: [Mention] = [],
                      build: (inout MessagePayload) -> Void) async throws -> String {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired else { throw MediaError("Netz-Chat ohne Bridge") }
        guard netMayWrite(chat, inThread: mediaThread(chat) != nil) else { throw MediaError("Kein Recht, hier zu schreiben") }
        let body = netText(text, c)
        let now = sentAt ?? Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        var payload = MessagePayload(id: id, sentAt: now, text: body.isEmpty ? nil : body, replyTo: replyTo.map { store.netEventId(chat: chat, id: $0) ?? $0 },
                                     expiresInMs: ttl)
        build(&payload)
        let spans = c.isDirect ? [] : Mention.clean(mentions, text: body)
        payload.mentions = mentionsToNet(spans, bridge: b)
        // Im Thread gesendet (Chats/ThreadRules.swift): Wurzel als Ereignis-ID.
        let root = mediaThread(chat)
        let reply = applyMediaThread(root, replyTo: replyTo, chat: chat, id: id, payload: &payload)
        guard Messenger.fitsEnvelope(.message(payload)) else { throw MediaError("Zu groß für eine Nachricht") }
        let stored = Store.now()
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: max(stored, now), status: .pending,
                                 read: true, replyTo: reply, expiresAt: ttl > 0 ? stored + ttl : 0, edited: false, deleted: false))
        if let image { store.setImage(chat: chat, id: id, data: image.data, width: image.width, height: image.height) }
        for a in attachments { store.setAttachment(chat: chat, id: id, kind: a.kind, a.data) }
        store.setMedia(chat: chat, id: id, media)
        if !spans.isEmpty { store.setMentions(chat: chat, id: id, spans) }
        if let root { store.setThread(chat: chat, id: id, root) }
        store.setNetRef(NetMessageRef(chat: chat, id: id, eventId: nil, txn: id))
        emit(.changed(chat: chat))
        try await sendNetPayload(b, c, txn: id, .message(payload), messageId: id)
        return id
    }

    func sendNetPayload(_ b: NetBridge, _ c: NetChatInfo, txn: String, _ inner: Payload, messageId: String?) async throws {
        let p = NetPayload.send(NetSend(chatId: c.remoteId, txn: txn, inner: try inner.encode(), login: c.login))
        let id = try seal(.net(p), to: b.key, messageId: messageId)
        await engine.announce([id])
        await refreshWanted()
    }

    /// Reaktion, Bearbeitung, Löschen, Stimme in einem Netz-Chat (aus Messenger.sendControl): Ziel ist die Ereignis-ID.
    func sendNetControl(_ payload: Payload, to chat: String, undo: NetOpUndo? = nil) async throws {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired else { return }
        let ev = { (id: String) in self.store.netEventId(chat: chat, id: id) }
        // Eben erst gesendet: Die Bridge nennt die Kennung im Netz gleich – bis dahin wartet die Änderung.
        if let undo, ev(undo.id) == nil, store.message(undo.id, chat: chat)?.status == .pending {
            net.deferred[undo.id, default: []].append((payload, undo))
            return
        }
        let inner: Payload
        let kind: String
        switch payload {
        case .reaction(let messageId, let emoji, _, let at):
            guard let target = ev(messageId) else { return }
            inner = .reaction(messageId: target, emoji: emoji, at: at)
            kind = "react"
        case .edit(let id, let text, let editedAt, let mentions):
            guard let target = ev(id) else { return }
            inner = .edit(id: target, text: text, editedAt: editedAt, mentions: mentionsToNet(mentions, bridge: b))
            kind = "edit"
        case .delete(let ids):
            let targets = ids.compactMap(ev)
            guard !targets.isEmpty else { return }
            inner = .delete(ids: targets)
            kind = "delete"
        case .vote(let pollId, let choices, _, let at):
            guard let target = ev(pollId) else { return }
            inner = .vote(pollId: target, choices: choices, at: at)
            kind = "vote"
        default:
            // Anpinnen (die App bietet es in Netz-Chats nicht an, der Bridge-Link kennt es nicht), Selbstlöschen, Umfrage beenden:
            // geht nicht über die Bridge.
            return
        }
        let txn = UUID().uuidString.lowercased()
        net.pendingOps[txn] = (kind, chat, undo)
        try await sendNetPayload(b, c, txn: txn, inner, messageId: nil)
    }

    /// „tippt …“ (aus Messenger.sendTyping) – nur über eine bestehende Verbindung zur Bridge.
    func sendNetTyping(_ chat: String, typing: Bool, recording: Bool = false) async {
        guard let c = store.netChat(chat) else { return }
        _ = await engine.sendFrame(to: c.bridge, NetFrame.signal, NetSignal(chatId: c.remoteId, typing: typing, recording: recording).encode())
    }

    // ---------------------------------------------------------------- Profilbilder aus dem Netz

    /// Bild über die Bridge holen (Befehl „avatar“) und unter allen [owners] ablegen (profiles – wie Profilbilder von Kontakten).
    func fetchNetAvatar(_ bridge: String, uri: String, owners: [String]) {
        guard let owner = owners.first, !net.fetchingAvatars.contains(uri), net.avatarBackoff.mayFetch(owner, uri: uri) else { return }
        net.fetchingAvatars.insert(uri)
        Task { [weak self] in
            guard let self else { return }
            let r = await self.netCommand(bridge, "avatar", ["uri": uri])
            await self.storeNetAvatar(uri: uri, result: r, owners: owners)
        }
    }

    private func storeNetAvatar(uri: String, result: NetResult?, owners: [String]) {
        net.fetchingAvatars.remove(uri)
        guard let result, result.ok, let image = (Messenger.netData(result)?["image"] as? String).flatMap({ Data(base64Encoded: $0) }),
              let jpeg = Messenger.netThumbnail(image, side: 256) else {
            if let owner = owners.first { net.avatarBackoff.failed(owner, uri: uri) }
            return
        }
        if let owner = owners.first { net.avatarBackoff.succeeded(owner, uri: uri) }
        var changed = false
        for key in owners where store.setAvatar(key, jpeg) { changed = true }
        if changed { emit(.changed(chat: nil)) }
    }

    /// Verkleinert (längste Seite [side] px) als JPEG – mit ImageIO, ohne UIKit.
    static func netThumbnail(_ data: Data, side: Int) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: side,
                                        kCGImageSourceCreateThumbnailWithTransform: true]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }
}

extension Store {
    /// Fremde Nachrichten bis [m] als gelesen (auf einem anderen Gerät bzw. im Netz gelesen) – nur in ihrer Timeline: Wer den Hauptverlauf
    /// liest, hat die Antworten in Threads noch nicht gesehen und umgekehrt.
    func markNetRead(chat: String, upTo m: ChatMessage) {
        let thread = m.thread.flatMap { $0 == m.id ? nil : $0 }
        let line = thread == nil ? "(thread IS NULL OR thread = id)" : "thread = ? AND thread != id"
        try? db.execute("UPDATE messages SET read = 1 WHERE chat = ? AND outgoing = 0 AND read = 0 AND received_at <= ? AND \(line)",
                        [.text(chat), .int(m.receivedAt)] + (thread.map { [.text($0)] } ?? []))
    }
}
