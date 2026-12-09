import Foundation
import os

/// Verbindung über Mesh-Nodes (mesh/transport/RelayTransport.kt, im Umfang des MVP): je eigenem Node eine Steuerverbindung,
/// darüber Erreichbarkeit der Kontakte (watch), Tunnel zu ihnen (connect/ready/incoming) und die Postfach-Anfragen (mbox-*).
/// In den Tunneln läuft die normale Geräteverbindung der Engine; der Node sieht nur Chiffretext.
///
/// Nicht im MVP: Gast-Nodes (Nodes von Kontakten, die man selbst nicht nutzt), das Verzeichnis, verknüpfte Computer.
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
        for l in links.values { l.control.close() }
        links.removeAll()
    }

    func setNodes(_ list: [String]) {
        nodes = list.compactMap(NodeAddress.normalizeOwn)
        guard running else { return }
        for (node, task) in runners where !nodes.contains(node) {
            task.cancel()
            links[node]?.control.close()
            links[node] = nil
            runners[node] = nil
        }
        for node in nodes where runners[node] == nil {
            runners[node] = Task { [weak self] in await self?.run(node) }
        }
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
            for node in links.keys { await requestTunnel(node, key) }
        }
    }

    /// Anruf: zu [keys] sofort und dann bei jedem Takt einen Tunnel anfragen, solange keine Verbindung steht.
    func setCallPeers(_ keys: Set<String>) async {
        let added = keys.subtracting(callPeers)
        callPeers = keys
        for key in added {
            for node in links.keys { await requestTunnel(node, key, retry: RelayTransport.callTunnelRetry) }
        }
    }

    func setRefused(_ keys: Set<String>) { refused = keys }

    /// Nach dem Aufwachen: Steuerverbindungen, von denen länger nichts kam, gleich neu aufbauen (iOS hält sie im Hintergrund
    /// nicht offen); die anderen fragen kurz nach.
    func reconnectQuiet() {
        for l in links.values {
            let quiet = Date().timeIntervalSince(l.lastHeard)
            if quiet > 40 { l.control.close() } else if quiet > 10 { l.control.send(["t": "ping"]) }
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
                log.info("Mesh-Node \(node, privacy: .public) verbunden (\(control.info.features.sorted().joined(separator: ","), privacy: .public))")
                await serve(node, control)
            } catch {
                log.info("Mesh-Node \(node, privacy: .public) nicht erreichbar: \(String(describing: error), privacy: .public)")
            }
            dropLink(node)
            await notifyNodes(connectedNodes)
            guard running && !Task.isCancelled else { return }
            if Date().timeIntervalSince(started) > 10 { backoff = 0.5 }
            try? await Task.sleep(nanoseconds: UInt64(backoff * 1_000_000_000))
            backoff = min(max(backoff * 2, 3), 120)
        }
    }

    private func serve(_ node: String, _ control: RelayControl) async {
        let link = NodeLink(control: control)
        links[node]?.control.close()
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
        guard let l = links[node], l.control === control else { return false }
        let quiet = Date().timeIntervalSince(l.lastHeard)
        if quiet > RelayTransport.silentTimeout {
            log.info("Mesh-Node \(node, privacy: .public) antwortet nicht – neu verbinden")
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
        guard let l = links[node], l.control === control else { return }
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
            Task { [weak self] in
                if let stream = try? await RelayControl.openData(node: dial, tokenBase64: token) {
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
            Task {
                if let stream = try? await RelayControl.openData(node: dial, tokenBase64: token) {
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
        case "mbox-opened", "mbox-closed", "mbox-item", "mbox-fetched", "mbox-acked", "mbox-stored", "dir-registered", "dir-removed", "dir-result":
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
        links[node]?.pendingSince[key] = nil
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
        guard key != myKey, key.isMeshKey, !refused.contains(key), let l = links[node] else { return }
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
        guard let (name, l) = links.first(where: { key(of: $0.key) == node }) else { return nil }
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
        guard let call = links[node]?.calls.removeValue(forKey: ref) else { return }
        call.done.resume(returning: nil)
    }
}
