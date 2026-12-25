import Foundation
import os

/// Zeiten des Postfachs (MailboxRules in der App); in Tests kürzer.
public struct MailboxPolicy: Sendable {
    /// Inhalte erst ablegen, wenn der Empfänger so lange nicht verbunden war (ein geweckter meldet sich meist binnen Sekunden).
    public var contentDelay: TimeInterval = 60
    /// Bestätigungen und Hinweise erst nach so langer Zeit.
    public var receiptDelay: TimeInterval = 180
    /// So oft nachsehen, was abzulegen ist.
    public var courierInterval: TimeInterval = 15

    public init(contentDelay: TimeInterval = 60, receiptDelay: TimeInterval = 180, courierInterval: TimeInterval = 15) {
        self.contentDelay = contentDelay
        self.receiptDelay = receiptDelay
        self.courierInterval = courierInterval
    }
}

/// Postfach auf dem Mesh-Node (mesh/Mailbox.kt, relay/src/mailbox.js): Was der Absender nicht zustellen kann, legt er im
/// Postfach des Nodes ab, an dem der Empfänger hängt; der Empfänger holt beim nächsten Verbinden ab, bestätigt, und der Node
/// löscht sofort. Danach laufen Quittung (über den Zustellweg) und Lesebestätigungen wie gewohnt.
///
/// Eigenes Postfach: auf jedem eigenen Node, der es anbietet („mbox“), bei jedem Verbinden eingerichtet (mbox-open) – mit
/// Kennung und Schlüssel aus einem Geheimnis dieses Geräts ([MailboxKeys]) und den Labels blockierter Kontakte, ohne Push-Adresse
/// (iOS hat keine, die der Node wecken könnte). Kontakte bekommen Kennung, Label und Ablage-Token nur für sie im Profil bzw. im
/// Node-Hinweis ([hints]).
actor Mailbox {
    struct Opened: Codable, Equatable {
        var nodeKey: String
        var id: String
    }

    private let master: Data
    let relay: RelayTransport
    let engine: MeshEngine
    let store: Store
    private let policy: MailboxPolicy
    private let allowLocalNodes: Bool
    let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Mailbox")
    /// Sammel-Ablage (Fan/): Inhalte an mehrere, einmal verschlüsselt – nur im Speicher.
    nonisolated let fans = FanStore()
    /// Sammel-Ablage ist bald dran (Fan/Mailbox+Fan.swift).
    var soon: Task<Void, Never>?
    /// Ablage-Durchgänge nacheinander (courierLock der App): Der Actor wartet zwischendurch auf die Nodes – ein zweiter Durchgang
    /// dazwischen legte dieselben Umschläge noch einmal einzeln ab, auch neben einer laufenden Sammel-Ablage.
    private var depositing = false
    private var depositQueue = [CheckedContinuation<Void, Never>]()

    /// Eingerichtete eigene Postfächer je Node (Schreibweise wie in den Hinweisen) – auch ohne Verbindung (für Profile).
    private var opened: [String: Opened]
    /// Je Node: womit er in dieser Verbindung schon eingerichtet ist (Kennung, Sperren) – nicht doppelt.
    private var openedWith = [String: String]()
    private var fetching = Set<String>()
    /// Während einer Abholung kam die nächste Meldung: danach noch einmal nachsehen.
    private var fetchAgain = Set<String>()
    /// Nodes, auf denen gerade eingerichtet wird (zwischen mbox-open und dem ersten Abholen).
    private var opening = Set<String>()
    var retryAt = [String: Date]()
    var pausedUntil = [String: Date]()
    private var courier: Task<Void, Never>?

    /// Umschlag liegt im Postfach (✓).
    var onDeposited: (@Sendable (String) async -> Void)?
    /// Eigene Postfächer haben sich geändert – Kontakte bekommen einen neuen Hinweis.
    private var onHintsChanged: (@Sendable () async -> Void)?
    /// Konten blockierter Kontakte (ihre Labels gehen beim Einrichten als gesperrt mit).
    private var blocked = Set<String>()
    /// Eigene Push-Adresse (APNs über den Node) – nur an Nodes, die dorthin wecken dürfen.
    private var push: String?

    func setPush(_ endpoint: String?) async {
        guard endpoint != push else { return }
        push = endpoint
        openedWith.removeAll()
        await nodesChanged(await relay.connectedNodes)
    }

    /// VoIP-Token (PushKit, Hex) für Anrufe – nur an Nodes mit eigenem APNs-Gateway (relay/src/callwake.js).
    private var voip: String?

    func setVoip(_ token: String?) async {
        guard token != voip else { return }
        voip = token
        openedWith.removeAll()
        await nodesChanged(await relay.connectedNodes)
    }

    private static let openedSetting = "mailbox.opened"
    /// So lange (Sekunden) bleibt ein Umschlag mit Verweis für die Sammel-Ablage der Sammel-Ablage vorbehalten, bevor er doch einzeln
    /// abgelegt wird (die App legt einzeln ohnehin erst nach contentDelay ab).
    static let fanGrace: TimeInterval = 2
    /// Schalter „Postfach auf dem Mesh-Node“ (mailboxEnabled in der App), Standard an.
    static let enabledSetting = "mailbox.enabled"
    /// Ausgeschaltet, aber noch nicht überall geschlossen: Nodes, denen beim nächsten Verbinden mbox-close gilt.
    private static let closingSetting = "mailbox.closing"
    private var enabled: Bool
    /// Je Node: in welcher Verbindung (Kennung des Nodes) schon geschlossen wurde – nicht doppelt.
    private var closedIn = [String: String]()
    /// Was den Kontakten zuletzt gemeldet wurde (FanRules.fingerprint).
    private static let announcedSetting = "mailbox.announced"

    init(master: Data, relay: RelayTransport, engine: MeshEngine, store: Store, policy: MailboxPolicy, allowLocalNodes: Bool) {
        self.master = master
        self.relay = relay
        self.engine = engine
        self.store = store
        self.policy = policy
        self.allowLocalNodes = allowLocalNodes
        opened = store.setting(Mailbox.openedSetting).flatMap { try? JSONDecoder().decode([String: Opened].self, from: Data($0.utf8)) } ?? [:]
        enabled = store.setting(Mailbox.enabledSetting) != "0"
    }

    /// Postfach an bzw. aus (mesh.Mailbox.syncOwn): Aus – Kontakte erfahren sofort, dass es keins mehr gibt (neue Hinweise ohne
    /// Postfach), die Nodes schließen es beim nächsten Verbinden; nichts wird mehr abgeholt oder bei anderen abgelegt. An – beim
    /// nächsten Verbinden wieder eingerichtet (dieselbe Kennung).
    func setEnabled(_ on: Bool) async {
        guard on != enabled else { return }
        enabled = on
        store.setSetting(Mailbox.enabledSetting, on ? "1" : "0")
        openedWith.removeAll()
        closedIn.removeAll()
        if on {
            store.setSetting(Mailbox.closingSetting, nil)
        } else if !opened.isEmpty {
            setClosing(closing.union(opened.keys))
            save([:])
            await onHintsChanged?()
        }
        await nodesChanged(await relay.connectedNodes)
    }

    var isEnabled: Bool { enabled }

    private var closing: Set<String> {
        Set(store.setting(Mailbox.closingSetting).flatMap { try? JSONDecoder().decode([String].self, from: Data($0.utf8)) } ?? [])
    }

    private func setClosing(_ nodes: Set<String>) {
        store.setSetting(Mailbox.closingSetting, nodes.isEmpty ? nil : (try? JSONEncoder().encode(nodes.sorted())).map { String(decoding: $0, as: UTF8.self) })
    }

    func setCallbacks(deposited: @escaping @Sendable (String) async -> Void, hintsChanged: @escaping @Sendable () async -> Void) {
        onDeposited = deposited
        onHintsChanged = hintsChanged
    }

    func start() {
        courier?.cancel()
        let interval = policy.courierInterval
        courier = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(interval * 1_000_000_000))
                _ = await self?.deposit(beforeSleep: false)
            }
        }
    }

    func stop() {
        courier?.cancel()
        courier = nil
        openedWith.removeAll()
    }

    /// Nach einem abgebrochenen Umzug: auf allen verbundenen Nodes neu einrichten und abholen, was liegen blieb.
    func reopen() async {
        openedWith.removeAll()
        await nodesChanged(await relay.connectedNodes)
    }

    /// Nodes, auf denen das eigene Postfach eingerichtet ist.
    var openedNodes: [String] { opened.keys.sorted() }

    func setBlocked(_ keys: Set<String>) async {
        guard keys != blocked else { return }
        blocked = keys
        // Mit den neuen Sperren neu einrichten.
        openedWith.removeAll()
        await nodesChanged(await relay.connectedNodes)
    }

    // ---------------------------------------------------------------- eigenes Postfach

    /// Verbundene eigene Nodes haben sich geändert: dort einrichten bzw. erneuern und Wartendes abholen.
    func nodesChanged(_ nodes: [String: NodeInfo]) async {
        for node in openedWith.keys where nodes[node] == nil { openedWith[node] = nil }
        for node in closedIn.keys where nodes[node] == nil { closedIn[node] = nil }
        // Konto zieht um (MeshEngine.holding): das Postfach gehört gleich dem neuen Handy mit demselben Schlüssel – nicht
        // einrichten (der Node zöge sonst dessen Inhalt zurück in dieses). Bricht der Umzug ab, richtet [reopen] es wieder ein.
        if await engine.holding { return }
        guard enabled else {
            // Ausgeschaltet: wo noch eins steht, schließen (der Node löscht es samt Inhalt).
            for (node, info) in nodes where info.hasMailbox && closing.contains(node) && closedIn[node] != info.nodeKey.hex {
                closedIn[node] = info.nodeKey.hex
                if await relay.mailboxCall(node, RelayMessage(["t": "mbox-close"]), last: "mbox-closed") != nil {
                    log.info("Postfach auf \(node, privacy: .public) geschlossen")
                    setClosing(closing.subtracting([node]))
                }
            }
            return
        }
        for (node, info) in nodes where info.hasMailbox && info.nodeKey.count == 32 {
            opening.insert(node)
            defer { opening.remove(node) }
            let id = MailboxKeys.boxId(master: master, nodeKey: info.nodeKey)
            let key = MailboxKeys.boxKey(master: master, nodeKey: info.nodeKey)
            let revoked = blocked.compactMap { Data(hex: $0) }.map { MailboxKeys.label(master: master, nodeKey: info.nodeKey, contact: $0).hex }.sorted()
            let wakePush = push.flatMap { p in Mailbox.pushAllowed(p, hosts: info.wakeHosts) ? p : nil }
            let voipToken = info.apnsHosts.isEmpty ? nil : voip
            let signature = id.hex + revoked.joined() + (wakePush ?? "") + (voipToken ?? "")
            if openedWith[node] == signature { continue }
            // Mit Push-Adresse (APNs über den Node, relay/src/apns.js) weckt der Node uns nach einer Ablage; ohne – kein APNs am
            // Node – antwortet er Absendern wake: false, und abgeholt wird beim nächsten Öffnen der App.
            var open: [String: Any] = ["t": "mbox-open", "id": id.hex, "key": key.hex, "revoked": revoked]
            if let wakePush { open["push"] = wakePush }
            if let voipToken { open["voip"] = voipToken }
            guard let reply = await relay.mailboxCall(node, RelayMessage(open), last: "mbox-opened")?.last else { continue }
            openedWith[node] = signature
            guard reply.bool("ok") == true else {
                log.warning("Postfach auf \(node, privacy: .public) nicht eingerichtet: \(reply.string("error") ?? "?", privacy: .public)")
                if opened[node] != nil {
                    save(opened.filter { $0.key != node })
                    await announceIfChanged()
                }
                continue
            }
            let box = Opened(nodeKey: info.nodeKey.hex, id: id.hex)
            if opened[node] != box {
                log.info("Postfach auf \(node, privacy: .public) eingerichtet")
                var next = opened
                next[node] = box
                save(next)
            }
            await announceIfChanged()
            if (reply.int("count") ?? 0) > 0 { await fetch(node) }
        }
    }

    /// Eigene Postfächer geändert (eingerichtet, anderer Node) oder seit dem Update noch nicht mit „shared“ gemeldet: Kontakte
    /// bekommen einen neuen Hinweis – nicht bei jedem Start (Mailbox.announcements der App).
    private func announceIfChanged() async {
        let print = FanRules.fingerprint(opened.mapValues(\.id))
        let announced = store.setting(Mailbox.announcedSetting)
        guard print != announced else { return }
        store.setSetting(Mailbox.announcedSetting, print)
        // Noch nie etwas gemeldet und noch kein Postfach: nichts zu sagen.
        if announced == nil && print.isEmpty { return }
        await onHintsChanged?()
    }

    /// Für einen kurzen Abruf (Notification Service Extension): auf jedem verbundenen Node mit Postfach eingerichtet, und nichts
    /// wird gerade eingerichtet oder abgeholt.
    func settled(_ nodes: [String: NodeInfo]) -> Bool {
        // Ohne Postfach gibt es nichts abzuholen.
        guard enabled else { return true }
        let boxes = nodes.filter { $0.value.hasMailbox && $0.value.nodeKey.count == 32 }.keys
        return !boxes.isEmpty && boxes.allSatisfy { openedWith[$0] != nil } && opening.isEmpty && fetching.isEmpty
    }

    /// Darf der Node an diese Push-Adresse wecken? (MailboxRules.pushAllowed in der App)
    static func pushAllowed(_ push: String, hosts: Set<String>) -> Bool {
        guard !hosts.isEmpty, let url = URL(string: push), url.scheme == "https", var host = url.host?.lowercased() else { return false }
        while host.hasSuffix(".") { host.removeLast() }
        return hosts.contains(url.port.map { "\(host):\($0)" } ?? host)
    }

    private func save(_ boxes: [String: Opened]) {
        opened = boxes
        store.setSetting(Mailbox.openedSetting, (try? JSONEncoder().encode(boxes)).map { String(decoding: $0, as: UTF8.self) })
    }

    /// Eigenes Postfach auf [node] leeren: abholen, an die Engine geben und bestätigen – was gerade nicht angenommen wird,
    /// bleibt liegen. In Runden (der Node liefert höchstens einige Umschläge je Runde), weiter ab dem letzten.
    func fetch(_ node: String) async {
        guard !(await engine.holding), enabled else { return }
        guard !fetching.contains(node) else {
            fetchAgain.insert(node)
            return
        }
        fetching.insert(node)
        defer {
            fetching.remove(node)
            fetchAgain.remove(node)
        }
        repeat {
            fetchAgain.remove(node)
            await fetchRounds(node)
        } while enabled && fetchAgain.contains(node)
    }

    private func fetchRounds(_ node: String) async {
        var after: (String, Int64)?
        var total = 0
        for _ in 0..<50 {
            var message: [String: Any] = ["t": "mbox-fetch"]
            if let (id, at) = after {
                message["after"] = id
                message["afterAt"] = at
            }
            guard let replies = await relay.mailboxCall(node, RelayMessage(message), last: "mbox-fetched"), let done = replies.last else { break }
            let items = replies.filter { $0.type == "mbox-item" }
            var ack = [String]()
            for item in items {
                guard let id = item.string("id"), let env = item.string("env").flatMap({ Data(base64Encoded: $0) }) else { continue }
                // Sammel-Ablage: der Blob kommt mit dem Eintrag.
                let blob = item.string("blob").flatMap { Data(base64Encoded: $0) }
                if await engine.receiveFromMailbox(env, blob: blob) != .held { ack.append(id) }
            }
            if !ack.isEmpty {
                _ = await relay.mailboxCall(node, RelayMessage(["t": "mbox-ack", "ids": ack]), last: "mbox-acked")
                total += ack.count
            }
            if done.bool("busy") == true {
                try? await Task.sleep(nanoseconds: UInt64(min(max(done.int("retryAfter") ?? 2, 1), 30)) * 1_000_000_000)
                continue
            }
            guard done.bool("more") == true, let last = items.last, let id = last.string("id") else { break }
            after = (id, last.int64("at") ?? 0)
        }
        if total > 0 { log.info("\(total) Umschläge aus dem Postfach auf \(node, privacy: .public) abgeholt") }
    }

    /// Hinweise auf die eigenen Postfächer für Kontakt [contact]: Kennung und ein Ablage-Token nur für ihn. Nie an Blockierte.
    func hints(for contact: String) -> [MailboxHint] {
        guard enabled, let key = Data(hex: contact), key.count == 32, !blocked.contains(contact) else { return [] }
        return opened.sorted { $0.key < $1.key }.compactMap { node, box in
            guard let nodeKey = Data(hex: box.nodeKey), NodeAddress.normalize(node, allowLocal: allowLocalNodes) != nil else { return nil }
            return MailboxKeys.hint(master: master, node: node, nodeKey: nodeKey, contact: key)
        }
    }

    // ---------------------------------------------------------------- bei anderen ablegen

    /// Eigene Umschläge an Kontakte, die eine Weile nicht verbunden waren, in deren Postfach an einem verbundenen Node ablegen – einem
    /// eigenen oder einem Gast-Node („Nodes von Kontakten nutzen“) – ([beforeSleep]: alles, was wartet – die App geht gleich in den
    /// Hintergrund). Jeder Umschlag höchstens einmal; liefert die Anzahl. Mit ausgeschaltetem Postfach nichts.
    @discardableResult
    func deposit(beforeSleep: Bool) async -> Int {
        guard enabled else { return 0 }
        await enterDeposit()
        defer { leaveDeposit() }
        return await runDeposit(beforeSleep: beforeSleep)
    }

    private func enterDeposit() async {
        guard depositing else {
            depositing = true
            return
        }
        // Der laufende Durchgang gibt beim Verlassen direkt an den nächsten weiter (depositing bleibt gesetzt).
        await withCheckedContinuation { depositQueue.append($0) }
    }

    private func leaveDeposit() {
        if depositQueue.isEmpty {
            depositing = false
        } else {
            depositQueue.removeFirst().resume()
        }
    }

    /// Keine Antwort vom Node: nicht mit jedem weiteren Umschlag erneut darauf warten. Riss nur die Verbindung ab, keine Pause –
    /// nach dem Neuverbinden geht es gleich weiter.
    func pauseSilent(_ node: String) async {
        guard await relay.mailboxNodes[node] != nil else { return }
        pausedUntil[node] = Date().addingTimeInterval(60)
    }

    private func runDeposit(beforeSleep: Bool) async -> Int {
        // Konto zieht um (MeshEngine.holding): nichts mehr ablegen.
        guard enabled, !(await engine.holding) else { return 0 }
        let nodes = await relay.mailboxNodes.filter { $0.value.hasMailbox }
        guard !nodes.isEmpty else { return 0 }
        let now = Date()
        let linked = await engine.linkedKeys
        // Sammel-Ablagen zuerst (Fan/Mailbox+Fan.swift) – sofort, nicht erst nach einer Minute; was dort nicht ging, kommt unten
        // einzeln dran (sofern es so weit ist).
        var stored = await fanOut(nodes: nodes, linked: linked)
        // „Zuletzt online“ zuletzt: Nachrichten gehen vor (Contacts/Messenger+SeenNotes.swift).
        let notes = store.seenNoteRecipients(now: Store.now())
        let pending = store.pendingRecipients(now: Store.now()).map { ($0, false) } + notes.map { ($0, true) }
        for (recipient, seen) in pending where !linked.contains(recipient) {
            // Ein Gerät eines Kontakts (je Gerät versiegelt) hat eigene Postfächer (Devices/DeviceListStore.swift).
            let contact = store.contact(recipient)
            guard let boxes = contact.map({ $0.blocked ? nil : $0.mailboxes }) ?? store.deviceMailboxes(recipient) else { continue }
            let usable = Set(nodes.keys.filter { (pausedUntil[$0] ?? .distantPast) <= now && (!seen || nodes[$0]?.mailboxSlots == true) })
            guard let hint = boxes.first(where: { usable.contains($0.node) }), let info = nodes[hint.node] else { continue }
            envelopes: for e in store.mailboxCandidates(recipient: recipient, now: Store.now()) where (e.messageId == seenTag) == seen {
                if (retryAt[e.id] ?? .distantPast) > now { continue }
                let delay = e.messageId == receiptTag || seen ? policy.receiptDelay : policy.contentDelay
                let age = now.timeIntervalSince1970 - Double(e.storedAt) / 1000
                guard beforeSleep || age >= delay else { continue }
                // Sonst ginge, während die übrigen Empfänger desselben Inhalts noch versiegelt werden, der erste schon einzeln hinaus.
                if !beforeSleep, age < Mailbox.fanGrace, fans.ref(e.id) != nil { continue }
                if await engine.hasLink(recipient) { break }
                if info.mailboxMax > 0 && e.data.count > info.mailboxMax {
                    retryAt[e.id] = .distantFuture
                    continue
                }
                var put: [String: Any] = [
                    "t": "mbox-put", "id": hint.id.hex, "label": hint.label.hex, "token": hint.token.hex,
                    "env": e.data.base64EncodedString(), "wake": FanRules.wakes(e.messageId),
                ]
                if seen { put["slot"] = seenTag }
                let reply = await relay.mailboxCall(hint.node, RelayMessage(put), last: "mbox-stored")?.last
                switch reply?.string("status") {
                case "stored", "duplicate":
                    store.setMailbox(e.id, reply?.bool("wake") == true ? MailboxState.deposited : MailboxState.depositedSelfWake)
                    retryAt[e.id] = nil
                    fans.done(e.id, viaFan: false)
                    stored += 1
                    await onDeposited?(e.id)
                case "gone", "denied":
                    // Dieses Postfach gilt nicht mehr – vergessen, bis das Gegenüber ein neues nennt.
                    log.info("Ein Postfach auf \(hint.node, privacy: .public) gilt nicht mehr")
                    // Neu lesen: Während der Ablage können Name, Profil oder andere Hinweise dazugekommen sein.
                    if var c = store.contact(recipient) {
                        c.mailboxes.removeAll { $0.node == hint.node }
                        store.upsert(c)
                    } else {
                        store.dropDeviceMailbox(recipient, node: hint.node)
                    }
                    break envelopes
                case "too-large", "invalid":
                    retryAt[e.id] = .distantFuture
                case "limited":
                    pausedUntil[hint.node] = now.addingTimeInterval(TimeInterval(min(max(reply?.int("retryAfter") ?? 60, 1), 3600)))
                    break envelopes
                case nil:
                    await pauseSilent(hint.node)
                    break envelopes
                default:
                    retryAt[e.id] = now.addingTimeInterval(30 * 60)
                }
            }
        }
        if stored > 0 { log.info("\(stored) Umschläge im Postfach abgelegt\(beforeSleep ? " (vor dem Einschlafen)" : "", privacy: .public)") }
        return stored
    }
}
