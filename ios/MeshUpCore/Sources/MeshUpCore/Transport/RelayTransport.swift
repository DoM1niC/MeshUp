import Foundation
import os

/// Verbindung über Mesh-Nodes (mesh/transport/RelayTransport.kt, im Umfang des MVP): je eigenem Node eine Steuerverbindung,
/// darüber Erreichbarkeit der Kontakte (watch), Tunnel zu ihnen (connect/ready/incoming) und die Postfach-Anfragen (mbox-*).
/// In den Tunneln läuft die normale Geräteverbindung der Engine; der Node sieht nur Chiffretext.
///
/// Gast-Nodes (Nodes von Kontakten, die man selbst nicht nutzt): Erweiterung am Ende dieser Datei. Nicht im MVP: verknüpfte
/// Computer.
actor RelayTransport {
    private let identity: KeyPair
    private let myKey: String
    private let engine: MeshEngine
    private let allowLocalNodes: Bool
    /// Node-Name → Adresse zum Wählen (nur Tests: Emulator und Simulator erreichen denselben Node unter verschiedenen Adressen).
    private let aliases: [String: String]
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Relay")

    /// Eine laufende Steuerverbindung samt offener Anfragen.
    private final class NodeLink {
        let control: RelayControl
        var nextRef = 1
        /// Tunnel-Anfragen: ref → Schlüssel.
        var tunnelRefs = [Int: String]()
        /// Postfach-Anfragen: ref → (letzter Typ, gesammelte Antworten, Fortsetzung).
        var calls = [Int: (last: String, items: [RelayMessage], done: CheckedContinuation<[RelayMessage]?, Never>)]()
        var pendingSince = [String: Date]()
        var online = Set<String>()
        var lastHeard = Date()
        /// Netzwechsel: seit wann eine Nachfrage läuft (Antwort binnen 5 s, sonst neu verbinden).
        var probeAt: Date?

        init(control: RelayControl) { self.control = control }

        func ref() -> Int {
            defer { nextRef += 1 }
            return nextRef
        }
    }

    private var nodes = [String]()
    private var runners = [String: Task<Void, Never>]()
    private var links = [String: NodeLink]()
    private var watchKeys = [String]()
    private var wanted = Set<String>()
    /// Gegenüber im laufenden Anruf (auch solange es klingelt): ohne Verbindung alle 5 s ein Tunnel (CALL_TUNNEL_RETRY_MS).
    private var callPeers = Set<String>()
    private var refused = Set<String>()
    private var running = false
    /// Nodes (eigene und Gast), die gerade nur die Wartezeit bis zum nächsten Versuch absitzen.
    private var resting = Set<String>()

    // Gast-Nodes („Nodes von Kontakten nutzen“, Erweiterung am Ende dieser Datei).
    /// Verbundene Gast-Nodes – getrennt von [links], die nur eigene Nodes halten.
    private var guestLinks = [String: NodeLink]()
    private var guestRunners = [String: Task<Void, Never>]()
    private var guestStops = [String: Task<Void, Never>]()
    /// Schlüssel je laufendem Gast-Node (auch in der Nachlaufzeit) – nur sie werden dort beobachtet und angefragt.
    private var guestKeys = [String: Set<String>]()
    /// Gast-Nodes, die gerade nicht erreichbar sind – der Plan nimmt dann den nächsten Node des Gegenübers.
    private var guestDown = Set<String>()
    /// Eigene Nodes, deren letzter Verbindungsversuch scheiterte (für „Nicht erreichbar“).
    private var ownDown = Set<String>()
    private var guestPlanner: (@Sendable () async -> [String: Set<String>])?
    private var guestPlannerTask: Task<Void, Never>?

    /// Verbundene Nodes haben sich geändert (Name wie in den Postfach-Hinweisen → Angaben) – für das Postfach.
    private var onNodesChanged: (@Sendable ([String: NodeInfo]) async -> Void)?
    /// Der eigene Node meldet „etwas abgelegt“ (mbox-new).
    private var onMailboxNews: (@Sendable (String) async -> Void)?

    static let pingInterval: TimeInterval = 25
    static let silentTimeout: TimeInterval = 75
    static let tunnelRetry: TimeInterval = 30
    static let callTunnelRetry: TimeInterval = 5
    static let secondSideDelay: TimeInterval = 4
    static let recheckInterval: TimeInterval = 15
    static let mailboxTimeout: TimeInterval = 90

    init(identity: KeyPair, engine: MeshEngine, allowLocalNodes: Bool, aliases: [String: String] = [:]) {
        self.identity = identity
        myKey = identity.publicKey.hex
        self.engine = engine
        self.allowLocalNodes = allowLocalNodes
        var normalized = [String: String]()
        for (name, dial) in aliases { normalized[NodeAddress.normalizeOwn(name) ?? name] = dial }
        self.aliases = normalized
    }

    func setCallbacks(nodesChanged: @escaping @Sendable ([String: NodeInfo]) async -> Void, mailboxNews: @escaping @Sendable (String) async -> Void) {
        onNodesChanged = nodesChanged
        onMailboxNews = mailboxNews
    }

    /// Schreibweise eines eigenen Nodes, wie sie in den Postfach-Hinweisen steht (NodeHintsKey in der App).
    func key(of node: String) -> String { NodeAddress.normalize(node, allowLocal: allowLocalNodes) ?? node }

    func start(nodes: [String]) {
        running = true
        setNodes(nodes)
    }

    func stop() {
        running = false
        for t in runners.values { t.cancel() }
        runners.removeAll()
        resting.removeAll()
        for node in Array(links.keys) { dropLink(node) }
        stopGuests()
    }

    func setNodes(_ list: [String]) {
        nodes = list.compactMap(NodeAddress.normalizeOwn)
        guard running else { return }
        for (node, task) in runners where !nodes.contains(node) {
            task.cancel()
            dropLink(node)
            runners[node] = nil
        }
        for node in nodes where runners[node] == nil {
            runners[node] = Task { [weak self] in await self?.run(node) }
        }
        // Ein Gast-Node, der jetzt ein eigener ist, endet als Gast.
        for node in guestRunners.keys where nodes.contains(node) { endGuest(node) }
    }

    func setWatch(_ keys: [String]) {
        watchKeys = Array(keys.filter { $0 != myKey && $0.isMeshKey }.prefix(5000))
        for l in links.values { l.control.send(["t": "watch", "keys": watchKeys]) }
    }

    /// Schlüssel, für die etwas wartet: sofort einen Tunnel anfragen, wenn sie neu dazukommen.
    func setWanted(_ keys: Set<String>) async {
        let added = keys.subtracting(wanted)
        wanted = keys
        for key in added {
            for node in Array(links.keys) + Array(guestLinks.keys) { await requestTunnel(node, key) }
        }
    }

    /// Anruf: zu [keys] sofort und dann bei jedem Takt einen Tunnel anfragen, solange keine Verbindung steht.
    func setCallPeers(_ keys: Set<String>) async {
        let added = keys.subtracting(callPeers)
        callPeers = keys
        for key in added {
            for node in Array(links.keys) + Array(guestLinks.keys) { await requestTunnel(node, key, retry: RelayTransport.callTunnelRetry) }
        }
    }

    func setRefused(_ keys: Set<String>) { refused = keys }

    /// Kopplung (Devices/Pairing): über jeden eigenen Node einen Tunnel zu [key] anfragen – der Aufrufer wiederholt (relay.connectTo
    /// der App).
    func connectTo(_ key: String) async {
        for node in Array(links.keys) { await requestTunnel(node, key, retry: RelayTransport.callTunnelRetry) }
    }

    /// Nach dem Aufwachen: Steuerverbindungen, von denen länger nichts kam, gleich neu aufbauen (iOS hält sie im Hintergrund
    /// nicht offen); die anderen fragen kurz nach.
    func reconnectQuiet() {
        retryResting()
        for l in links.values {
            let quiet = Date().timeIntervalSince(l.lastHeard)
            if quiet > 40 { l.control.close() } else if quiet > 10 { l.control.send(["t": "ping"]) }
        }
    }

    /// Geweckt, um etwas loszuwerden (Messenger.deliverNow): Eine Verbindung aus der Zeit vor dem Schlaf ist oft tot, ohne dass es
    /// jemand merkte – schon die Erweiterung, die den Weckruf bearbeitet, meldet sich mit demselben Schlüssel an, und der Node trennt
    /// dann die ältere. Jede nachfragen; was binnen [seconds] nicht antwortet, wird durch eine neue ersetzt.
    func wake(within seconds: TimeInterval) async {
        guard running else { return }
        retryResting()
        let asked = Date()
        for l in Array(links.values) + Array(guestLinks.values) { l.control.send(["t": "ping"]) }
        // Eine neue Verbindung gilt als eben gehört.
        while Date().timeIntervalSince(asked) < seconds, (Array(links.values) + Array(guestLinks.values)).contains(where: { $0.lastHeard < asked }) {
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        guard running else { return }
        for (node, l) in links where l.lastHeard < asked {
            log.info("Mesh-Node \(node, privacy: .public) nach dem Schlaf stumm – neu verbinden")
            dropLink(node)
            resting.insert(node)
        }
        for (node, l) in guestLinks where l.lastHeard < asked {
            dropGuestLink(node, l.control)
            resting.insert(node)
        }
        retryResting()
    }

    /// Wartezeit bis zum nächsten Versuch; [retryResting] kürzt sie ab.
    private func rest(_ node: String, _ seconds: TimeInterval) async {
        resting.insert(node)
        try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        if !Task.isCancelled { resting.remove(node) }
    }

    /// Wer nur wartet, versucht es sofort wieder.
    private func retryResting() {
        let waiting = resting
        resting.removeAll()
        guard running else { return }
        for node in waiting {
            if let task = runners[node] {
                task.cancel()
                runners[node] = Task { [weak self] in await self?.run(node) }
            } else if let task = guestRunners[node], guestStops[node] == nil {
                task.cancel()
                guestRunners[node] = Task { [weak self] in await self?.runGuest(node) }
            }
        }
    }

    var connectedNodes: [String: NodeInfo] {
        var out = [String: NodeInfo]()
        for (node, l) in links { out[key(of: node)] = l.control.info }
        return out
    }

    // ---------------------------------------------------------------- Steuerverbindung

    private func run(_ node: String) async {
        var backoff: TimeInterval = 3
        while running && !Task.isCancelled {
            let started = Date()
            do {
                let control = try await RelayControl.connect(node: node, dial: aliases[node], identity: identity)
                guard running && !Task.isCancelled else {
                    // Während des Verbindens beendet bzw. entfernt.
                    control.close()
                    return
                }
                ownDown.remove(node)
                log.info("Mesh-Node \(node, privacy: .public) verbunden (\(control.info.features.sorted().joined(separator: ","), privacy: .public))")
                await serve(node, control)
            } catch {
                guard !Task.isCancelled else { return }
                ownDown.insert(node)
                log.info("Mesh-Node \(node, privacy: .public) nicht erreichbar: \(String(describing: error), privacy: .public)")
            }
            // Beendet: Die Verbindung haben stop bzw. setNodes schon entfernt – unter dem Namen kann inzwischen eine neue stehen.
            if !Task.isCancelled { dropLink(node) }
            await notifyNodes(connectedNodes)
            guard running && !Task.isCancelled else { return }
            if Date().timeIntervalSince(started) > 10 { backoff = 0.5 }
            await rest(node, backoff)
            backoff = min(max(backoff * 2, 3), 120)
        }
    }

    private func serve(_ node: String, _ control: RelayControl) async {
        let link = NodeLink(control: control)
        dropLink(node)
        links[node] = link
        // Tunnel zu uns erst nach unserer Zusage melden (Node-Fähigkeit „gate“) – sonst verriete schon „ready“ an einen
        // Blockierten, dass wir am Node sind.
        control.send(["t": "gate"])
        control.send(["t": "watch", "keys": watchKeys])
        // Nicht abwarten: Das Postfach fragt den Node gleich an, und die Antworten liest erst die Schleife unten.
        let nodes = connectedNodes
        Task { [weak self] in await self?.notifyNodes(nodes) }
        let ticker = Task { [weak self] in
            var ticks = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                ticks += 1
                guard let self, await self.tick(node, control: control, ticks: ticks) else { return }
            }
        }
        defer { ticker.cancel() }
        while !Task.isCancelled {
            do {
                let m = try await control.receive()
                await handle(node, control, m)
            } catch {
                return
            }
        }
    }

    private func mailboxNews(_ node: String) async {
        await onMailboxNews?(node)
    }

    private func notifyNodes(_ nodes: [String: NodeInfo]) async {
        await onNodesChanged?(nodes)
    }

    private func dropLink(_ node: String) {
        guard let l = links[node] else { return }
        l.control.close()
        for (_, call) in l.calls { call.done.resume(returning: nil) }
        l.calls.removeAll()
        links[node] = nil
    }

    /// Alle 5 s: Lebenszeichen, abgerissene Tunnel zu erreichbaren Kontakten, Wartendes. false = Verbindung vorbei.
    private func tick(_ node: String, control: RelayControl, ticks: Int) async -> Bool {
        guard let l = link(node), l.control === control else { return false }
        let quiet = Date().timeIntervalSince(l.lastHeard)
        if quiet > RelayTransport.silentTimeout {
            log.info("Mesh-Node \(node, privacy: .public) antwortet nicht – neu verbinden")
            control.close()
            return false
        }
        if let probe = l.probeAt, l.lastHeard < probe, Date().timeIntervalSince(probe) >= 5 {
            log.info("Mesh-Node \(node, privacy: .public) nach Netzwechsel stumm – neu verbinden")
            control.close()
            return false
        }
        if quiet > RelayTransport.pingInterval { control.send(["t": "ping"]) }
        if ticks % 3 == 0 {
            for key in l.online { await onPeerOnline(node, key) }
        }
        if ticks % 12 == 0 {
            for key in wanted { await requestTunnel(node, key) }
        }
        for key in callPeers { await requestTunnel(node, key, retry: RelayTransport.callTunnelRetry) }
        return true
    }

    private func handle(_ node: String, _ control: RelayControl, _ m: RelayMessage) async {
        guard let l = link(node), l.control === control else { return }
        l.lastHeard = Date()
        switch m.type {
        case "ping":
            control.send(["t": "pong"])
        case "online":
            l.online = Set(m.strings("keys"))
            for key in l.online { await onPeerOnline(node, key) }
        case "presence":
            guard let key = m.string("key") else { return }
            if m.bool("online") == true {
                l.online.insert(key)
                l.pendingSince[key] = nil
                await onPeerOnline(node, key)
            } else {
                l.online.remove(key)
            }
        case "ready":
            guard let ref = m.ref, let key = l.tunnelRefs.removeValue(forKey: ref), let token = m.string("token") else { return }
            let engine = self.engine
            let dial = aliases[node] ?? node
            // Gast-Node: Adresse vor dem Wählen prüfen (außer in Tests mit einem Node auf diesem Rechner).
            let guest = guestLinks[node] === l && !allowLocalNodes
            Task { [weak self] in
                if let stream = try? await RelayControl.openData(node: dial, tokenBase64: token, guest: guest) {
                    let remote = await engine.accept(stream: stream, kind: .relay, initiator: true)
                    if remote != key { self?.logMismatch(key, remote) }
                }
                await self?.tunnelDone(node, key)
            }
        case "incoming":
            guard let token = m.string("token") else { return }
            // Blockierte: ablehnen – mit „gate“ hört der Anfragende nur „unavailable“, wie wenn wir nicht da wären.
            guard let from = m.string("from"), !refused.contains(from) else {
                control.send(["t": "decline", "token": token])
                return
            }
            let engine = self.engine
            let dial = aliases[node] ?? node
            // Gast-Node: Adresse vor dem Wählen prüfen (außer in Tests mit einem Node auf diesem Rechner).
            let guest = guestLinks[node] === l && !allowLocalNodes
            Task {
                if let stream = try? await RelayControl.openData(node: dial, tokenBase64: token, guest: guest) {
                    await engine.accept(stream: stream, kind: .relay, initiator: false)
                }
            }
        case "unavailable":
            if let ref = m.ref, let key = l.tunnelRefs.removeValue(forKey: ref) { l.pendingSince[key] = nil }
        case "mbox-new":
            // Abholen in einer eigenen Aufgabe: Es wartet auf Antworten, die erst diese Schleife liest.
            let name = key(of: node)
            Task { [weak self] in await self?.mailboxNews(name) }
        // dir-*: Antworten des Verzeichnisses (Discovery/Messenger+Discovery.swift) über denselben Aufruf.
        case "mbox-opened", "mbox-closed", "mbox-item", "mbox-fetched", "mbox-acked", "mbox-stored", "mbox-fanned", "dir-registered", "dir-removed", "dir-result":
            guard let ref = m.ref, var call = l.calls[ref] else { return }
            call.items.append(m)
            if m.type == call.last {
                l.calls[ref] = nil
                call.done.resume(returning: call.items)
            } else {
                l.calls[ref] = call
            }
        default:
            break
        }
    }

    nonisolated private func logMismatch(_ key: String, _ remote: String?) {
        Logger(subsystem: "eu.threedns.meshup.ios", category: "Relay")
            .warning("Tunnel zu \(String(key.prefix(8)), privacy: .public) landete bei \(String(remote?.prefix(8) ?? "niemandem"), privacy: .public)")
    }

    private func tunnelDone(_ node: String, _ key: String) {
        link(node)?.pendingSince[key] = nil
    }

    /// Beide sehen einander: nur das Gerät mit dem kleineren Schlüssel fragt sofort an, das andere nach einer Weile.
    private func onPeerOnline(_ node: String, _ key: String) async {
        if await engine.hasLink(key) { return }
        if myKey < key {
            await requestTunnel(node, key)
        } else {
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(RelayTransport.secondSideDelay * 1_000_000_000))
                await self?.requestTunnel(node, key)
            }
        }
    }

    private func requestTunnel(_ node: String, _ key: String, retry: TimeInterval = RelayTransport.tunnelRetry) async {
        guard key != myKey, key.isMeshKey, !refused.contains(key), let l = link(node) else { return }
        // Als Gast nur die Schlüssel, derentwegen die App dort ist – sonst erführe der fremde Node, wen wir alles suchen.
        if links[node] == nil && !(guestKeys[node]?.contains(key) ?? false) { return }
        if await engine.hasLink(key) { return }
        if let since = l.pendingSince[key], Date().timeIntervalSince(since) < retry { return }
        l.pendingSince[key] = Date()
        let ref = l.ref()
        l.tunnelRefs[ref] = key
        l.control.send(["t": "connect", "key": key, "ref": ref])
    }

    // ---------------------------------------------------------------- Postfach

    /// Anfrage an den Node [node] (Schreibweise wie [connectedNodes]); liefert alle Antworten mit derselben ref bis
    /// einschließlich der vom Typ [last] – nil ohne Verbindung oder Antwort.
    func mailboxCall(_ node: String, _ message: RelayMessage, last: String) async -> [RelayMessage]? {
        guard let (name, l) = links.first(where: { key(of: $0.key) == node }) ?? guestLinks.first(where: { key(of: $0.key) == node }) else { return nil }
        let ref = l.ref()
        var msg = message.fields
        msg["ref"] = ref
        let control = l.control
        let timeout = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(RelayTransport.mailboxTimeout * 1_000_000_000))
            await self?.expireCall(name, ref)
        }
        defer { timeout.cancel() }
        return await withCheckedContinuation { (c: CheckedContinuation<[RelayMessage]?, Never>) in
            l.calls[ref] = (last, [], c)
            control.send(msg)
        }
    }

    private func expireCall(_ node: String, _ ref: Int) {
        guard let call = link(node)?.calls.removeValue(forKey: ref) else { return }
        call.done.resume(returning: nil)
    }
}

// ---------------------------------------------------------------- Gast-Nodes, Proxy-Wechsel

/// Gast-Nodes („Nodes von Kontakten nutzen“, mesh.GuestNodes und RelayTransport.setGuests in der App): Nutzt ein Gegenüber einen
/// Node, den wir nicht haben, verbindet sich die App bei Bedarf als Gast mit seinem ([GuestNodes.plan]). Dort beobachtet und fragt
/// sie nur nach den Schlüsseln, derentwegen sie da ist (unsere übrige Kontaktliste erfährt der fremde Node nicht), richtet kein
/// eigenes Postfach ein und meldet sich nicht im Verzeichnis an – legt aber Umschläge in Postfächer dort ab ([mailboxNodes]). Fällt
/// ein Gast-Node aus dem Plan, bleibt die Verbindung noch [guestLinger] (Antworten, Quittungen) und endet dann.
extension RelayTransport {
    static let guestLinger: TimeInterval = 90
    /// So oft wird der Plan neu berechnet, damit Halte- und Wiederholfenster auch ohne Ereignis enden (GUEST_PLAN_TICK_MS).
    static let guestPlanInterval: TimeInterval = 30

    /// Eigene oder Gast-Verbindung zu [node].
    private func link(_ node: String) -> NodeLink? { links[node] ?? guestLinks[node] }

    /// Verbundene Nodes mit Postfach – eigene und Gast-Nodes (Schreibweise wie in den Postfach-Hinweisen); zum Ablegen bei anderen.
    var mailboxNodes: [String: NodeInfo] {
        var out = connectedNodes
        for (node, l) in guestLinks where out[key(of: node)] == nil { out[key(of: node)] = l.control.info }
        return out
    }

    /// Verbundene Gast-Nodes (Anzeige „als Gast bei …“).
    var guestNodes: [String] { guestLinks.keys.map { key(of: $0) }.sorted() }

    /// Gast-Nodes, die gerade nicht erreichbar sind (für den Plan).
    var unreachableGuests: Set<String> { guestDown }

    /// Eigene Nodes in der Schreibweise der Hinweise (für den Plan: dort ist man nie Gast).
    var ownNodeKeys: Set<String> { Set(nodes.map { key(of: $0) }) }

    /// Gegenüber im laufenden Anruf (für den Plan).
    var callPeerKeys: Set<String> { callPeers }

    /// Plan für Gast-Nodes: [planner] liefert Node → Schlüssel; berechnet alle [guestPlanInterval] und bei [replanGuests].
    func setGuestPlanner(_ planner: @escaping @Sendable () async -> [String: Set<String>]) {
        guestPlanner = planner
        guestPlannerTask?.cancel()
        guestPlannerTask = Task { [weak self] in
            while !Task.isCancelled {
                await self?.replanGuests()
                try? await Task.sleep(nanoseconds: UInt64(RelayTransport.guestPlanInterval * 1_000_000_000))
            }
        }
    }

    /// Plan jetzt neu berechnen (etwas wartet neu, ein Chat ist offen, ein Anruf beginnt).
    func replanGuests() async {
        guard running, let planner = guestPlanner else { return }
        let plan = await planner()
        await setGuests(plan)
    }

    /// Gast-Nodes nach [plan] (Node → Schlüssel) starten und beenden. Eigene Nodes sind nie Gast. Fällt ein Node aus dem Plan, läuft
    /// er noch [guestLinger] weiter (mit seinen bisherigen Schlüsseln) – kommt er bis dahin wieder vor, bleibt er einfach.
    func setGuests(_ plan: [String: Set<String>]) async {
        guard running else { return }
        let own = Set(nodes.map { key(of: $0) })
        let wanted = plan.filter { !own.contains(key(of: $0.key)) && !nodes.contains($0.key) }
        for (node, keys) in wanted {
            guestStops.removeValue(forKey: node)?.cancel()
            let added = keys.subtracting(guestKeys[node] ?? [])
            guestKeys[node] = keys
            if guestRunners[node] == nil {
                guestRunners[node] = Task { [weak self] in await self?.runGuest(node) }
            } else if !added.isEmpty, let l = guestLinks[node] {
                l.control.send(["t": "watch", "keys": guestWatchList(node)])
                // Neu eingeplante Schlüssel gleich anfragen (wartende Nachrichten, Anruf) – nicht erst in der nächsten Runde.
                for key in added where self.wanted.contains(key) || callPeers.contains(key) { await requestTunnel(node, key) }
            }
        }
        for node in guestRunners.keys where wanted[node] == nil && guestStops[node] == nil {
            guestStops[node] = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(RelayTransport.guestLinger * 1_000_000_000))
                guard !Task.isCancelled else { return }
                await self?.endGuest(node)
            }
        }
    }

    private func endGuest(_ node: String) {
        guestStops.removeValue(forKey: node)?.cancel()
        guestRunners.removeValue(forKey: node)?.cancel()
        dropGuestLink(node, nil)
        guestKeys[node] = nil
        guestDown.remove(node)
    }

    private func stopGuests() {
        guestPlannerTask?.cancel()
        guestPlannerTask = nil
        for node in Array(guestRunners.keys) + Array(guestStops.keys) { endGuest(node) }
    }

    private func guestWatchList(_ node: String) -> [String] {
        Array((guestKeys[node] ?? []).filter { $0 != myKey && $0.isMeshKey }.sorted().prefix(5000))
    }

    /// Verbindung zum Gast-Node [node] halten, solange er im Plan (bzw. in der Nachlaufzeit) ist.
    private func runGuest(_ node: String) async {
        var backoff: TimeInterval = 3
        while running && !Task.isCancelled {
            let started = Date()
            do {
                let control = try await RelayControl.connect(node: node, dial: aliases[node], identity: identity, guest: !allowLocalNodes)
                guard !Task.isCancelled else {
                    control.close()
                    return
                }
                guestDown.remove(node)
                log.info("Mesh-Node \(node, privacy: .public) als Gast verbunden")
                await serveGuest(node, control)
                dropGuestLink(node, control)
            } catch {
                guestDown.insert(node)
                log.info("Mesh-Node \(node, privacy: .public) (Gast) nicht erreichbar: \(String(describing: error), privacy: .public)")
            }
            guard running && !Task.isCancelled else { return }
            if Date().timeIntervalSince(started) > 10 { backoff = 0.5 }
            await rest(node, backoff)
            backoff = min(max(backoff * 2, 3), 120)
        }
    }

    private func serveGuest(_ node: String, _ control: RelayControl) async {
        let link = NodeLink(control: control)
        guestLinks[node]?.control.close()
        guestLinks[node] = link
        // Tunnel zu uns erst nach unserer Zusage (Node-Fähigkeit „gate“) – sonst verriete schon „ready“ an einen Blockierten, dass
        // wir am Node sind. Beobachtet werden nur die Schlüssel, derentwegen wir hier sind.
        control.send(["t": "gate"])
        control.send(["t": "watch", "keys": guestWatchList(node)])
        for key in guestKeys[node] ?? [] where wanted.contains(key) || callPeers.contains(key) { await requestTunnel(node, key) }
        let ticker = Task { [weak self] in
            var ticks = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                ticks += 1
                guard let self, await self.tick(node, control: control, ticks: ticks) else { return }
            }
        }
        defer { ticker.cancel() }
        while !Task.isCancelled {
            do {
                let m = try await control.receive()
                await handle(node, control, m)
            } catch {
                return
            }
        }
    }

    /// Gast-Verbindung zu [node] beenden – mit [control] nur, wenn sie noch dieselbe ist.
    private func dropGuestLink(_ node: String, _ control: RelayControl?) {
        guard let l = guestLinks[node], control == nil || l.control === control else { return }
        l.control.close()
        for (_, call) in l.calls { call.done.resume(returning: nil) }
        l.calls.removeAll()
        guestLinks[node] = nil
    }

    /// Proxy geändert (Transport/Proxy.swift): alle Verbindungen zu Nodes trennen – sie bauen sich gleich über den neuen Weg neu
    /// auf. Wer gerade zwischen zwei Versuchen wartet, versucht es sofort wieder.
    /// Lage der eigenen Mesh-Nodes („In der Nähe“, Zustellgründe; PendingDeliveries.nodeState der App).
    func nodeState() -> MeshNodeState {
        guard !nodes.isEmpty else { return .off }
        let up = nodes.filter { links[$0] != nil }
        if !up.isEmpty { return .connected(up.map { key(of: $0) }) }
        return nodes.allSatisfy(ownDown.contains) ? .unreachable : .connecting
    }

    /// Netzwechsel (NWPathMonitor, Transport/NetworkPath.swift): bestehende Steuerverbindungen kurz nachfragen (stumm nach 5 s:
    /// neu), Nodes ohne Verbindung sofort neu versuchen statt nach der Wartezeit.
    func networkChanged() {
        guard running else { return }
        let now = Date()
        for l in links.values {
            l.probeAt = now
            l.control.send(["t": "ping"])
        }
        for (node, task) in runners where links[node] == nil {
            task.cancel()
            runners[node] = Task { [weak self] in await self?.run(node) }
        }
    }

    func reconnectAll() {
        guard running else { return }
        for l in links.values { l.control.close() }
        for l in guestLinks.values { l.control.close() }
        for (node, task) in runners where links[node] == nil {
            task.cancel()
            runners[node] = Task { [weak self] in await self?.run(node) }
        }
        for (node, task) in guestRunners where guestLinks[node] == nil && guestStops[node] == nil {
            task.cancel()
            guestRunners[node] = Task { [weak self] in await self?.runGuest(node) }
        }
    }
}
