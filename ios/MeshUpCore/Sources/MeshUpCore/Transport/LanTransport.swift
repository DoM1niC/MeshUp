import Foundation
import Network
import os

/// WLAN (mesh/transport/TcpTransport.kt): Bonjour/DNS-SD „_meshup._tcp“ mit dem Dienstnamen
/// „MeshUp-<Kurz-ID>“ und TXT `id`, `v=1`, TCP auf Port 47474 (belegt: ein freier). Wer die kleinere Kurz-ID hat, verbindet
/// sofort, die andere Seite erst nach einer Weile, wenn nichts kam. Darin läuft dieselbe Geräteverbindung wie über den Node.
/// Dazu feste Adressen („host[:port]“) für Netze ohne Gerätesuche (VPN, Tailscale, WireGuard), immer direkt (nie über den Proxy).
///
/// Auf iOS braucht das die Freigabe für das lokale Netz (NSLocalNetworkUsageDescription, NSBonjourServices) und läuft nur,
/// solange die App im Vordergrund ist.
actor LanTransport {
    static let serviceType = "_meshup._tcp"
    static let servicePrefix = "MeshUp-"
    static let defaultPort: UInt16 = 47474
    static let yieldDelay: TimeInterval = 8

    private let myShortId: String
    private let engine: MeshEngine
    private let port: UInt16
    /// false: nur annehmen, nicht per Bonjour anmelden und nicht suchen (Tests ohne Freigabe für das lokale Netz).
    private let advertise: Bool
    private var listener: NWListener?
    /// Port, auf dem tatsächlich gelauscht wird (belegt: ein freier).
    private(set) var listeningPort: UInt16?
    private var browser: NWBrowser?
    private var attempts = [String: Date]()
    /// Feste Adressen (TcpTransport.manualPeers der App) und ihr Wählstand.
    private var fixed = [String]()
    private var fixedState = [String: FixedEndpoint]()
    private var fixedLoop: Task<Void, Never>?

    private struct FixedEndpoint {
        var key: String?
        var failures = 0
        var lastAttempt = Date.distantPast
        var connecting = false
    }

    static let fixedBaseBackoff: TimeInterval = 4
    static let fixedMaxBackoff: TimeInterval = 120
    private let queue = DispatchQueue(label: "meshup.lan")
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "LAN")

    init(myShortId: String, engine: MeshEngine, port: UInt16 = LanTransport.defaultPort, advertise: Bool = true) {
        self.myShortId = myShortId
        self.engine = engine
        self.port = port
        self.advertise = advertise
    }

    func start() {
        startListener(port: port == 0 ? nil : port)
        if advertise { startBrowser() }
        startFixedLoop()
    }

    func stop() {
        fixedLoop?.cancel()
        fixedLoop = nil
        listener?.cancel()
        browser?.cancel()
        listener = nil
        browser = nil
    }

    private func startListener(port: UInt16?) {
        let params = NWParameters.tcp
        params.includePeerToPeer = false
        let l: NWListener
        do {
            l = try port.flatMap(NWEndpoint.Port.init(rawValue:)).map { try NWListener(using: params, on: $0) } ?? NWListener(using: params)
        } catch {
            // Port belegt: einen freien nehmen (wie die App).
            if port != nil { startListener(port: nil) }
            return
        }
        if advertise {
            let txt = NWTXTRecord(["id": myShortId, "v": "1"])
            l.service = NWListener.Service(name: LanTransport.servicePrefix + myShortId, type: LanTransport.serviceType, txtRecord: txt)
        }
        let engine = self.engine
        l.newConnectionHandler = { connection in
            // Adresse der Gegenseite: Eingehende Handshakes sind je Adresse begrenzt (HandshakeGate).
            let host: String? = if case .hostPort(let h, _) = connection.endpoint { "\(h)" } else { nil }
            Task {
                guard let stream = try? await TCPStream.accept(connection) else { return }
                await engine.accept(stream: stream, kind: .lan, initiator: false, gateHost: host)
            }
        }
        l.stateUpdateHandler = { [weak self, weak l] state in
            switch state {
            case .ready:
                let actual = l?.port?.rawValue
                Task { await self?.setListeningPort(actual) }
            case .failed:
                if port != nil { Task { await self?.retryOnFreePort() } }
            default:
                break
            }
        }
        l.start(queue: queue)
        listener = l
    }

    private func setListeningPort(_ port: UInt16?) { listeningPort = port }

    private func retryOnFreePort() {
        listener?.cancel()
        startListener(port: nil)
    }

    private func startBrowser() {
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: LanTransport.serviceType, domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            let found = results.compactMap { r -> (String, NWEndpoint)? in
                guard case .service(let name, _, _, _) = r.endpoint, let id = LanTransport.shortId(fromName: name) else { return nil }
                return (id, r.endpoint)
            }
            Task { await self?.found(found) }
        }
        b.start(queue: queue)
        browser = b
    }

    static func shortId(fromName name: String) -> String? {
        guard name.hasPrefix(servicePrefix) else { return nil }
        let id = String(name.dropFirst(servicePrefix.count).prefix(16))
        return id.count == 16 && id.allSatisfy({ $0.isHexDigit && !$0.isUppercase }) ? id : nil
    }

    private func found(_ endpoints: [(String, NWEndpoint)]) async {
        for (id, endpoint) in endpoints where id != myShortId {
            if await engine.hasLink(shortId: id, kind: .lan) { continue }
            if let last = attempts[id], Date().timeIntervalSince(last) < 15 { continue }
            attempts[id] = Date()
            // Wer bei gleichzeitiger Entdeckung zuerst wählt: das Gerät mit der kleineren Kurz-ID.
            let delay = myShortId < id ? 0 : LanTransport.yieldDelay
            let engine = self.engine
            Task {
                if delay > 0 { try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
                if await engine.hasLink(shortId: id, kind: .lan) { return }
                guard let stream = try? await TCPStream.connect(endpoint: endpoint) else { return }
                await engine.accept(stream: stream, kind: .lan, initiator: true)
            }
        }
    }
}

// ---------------------------------------------------------------- Feste Adressen

extension LanTransport {
    /// Gemerkte feste Adressen: werden gewählt, solange keine Verbindung zum Gerät dahinter steht – mit wachsender Wartezeit nach
    /// Fehlschlägen (4 s bis 2 Min., ConnectSchedule der App).
    func setFixed(_ addresses: [String]) {
        fixed = addresses
        for address in fixedState.keys where !addresses.contains(address) { fixedState[address] = nil }
    }

    /// Netzwechsel: gemerkte Adressen gleich wieder versuchen.
    func retryFixedNow() {
        for address in fixedState.keys {
            fixedState[address]?.failures = 0
            fixedState[address]?.lastAttempt = .distantPast
        }
    }

    /// Verbindet einmal zu [address] („host“, „host:port“, „[IPv6]:port“); liefert den Schlüssel der Gegenseite.
    func connect(address: String) async -> String? {
        guard let (host, port) = LanTransport.parseAddress(address), let nwPort = NWEndpoint.Port(rawValue: port) else { return nil }
        guard let stream = try? await TCPStream.connect(endpoint: .hostPort(host: NWEndpoint.Host(host), port: nwPort)) else { return nil }
        return await engine.accept(stream: stream, kind: .lan, initiator: true, direct: true)
    }

    /// Wie TcpTransport.parseAddress der App: „[IPv6]:port“, „host:port“ oder nur „host“ (Port 47474); nil = unbrauchbar.
    static func parseAddress(_ address: String) -> (String, UInt16)? {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return nil }
        if trimmed.hasPrefix("[") {
            guard let end = trimmed.firstIndex(of: "]") else { return nil }
            let host = String(trimmed[trimmed.index(after: trimmed.startIndex)..<end])
            var rest = trimmed[trimmed.index(after: end)...]
            if rest.hasPrefix(":") { rest = rest.dropFirst() }
            return (host, Int(rest).flatMap { (1...65535).contains($0) ? UInt16($0) : nil } ?? defaultPort)
        }
        let parts = trimmed.split(separator: ":", omittingEmptySubsequences: false)
        if parts.count == 2 {
            guard let p = Int(parts[1]), (1...65535).contains(p) else { return nil }
            return (String(parts[0]), UInt16(p))
        }
        return (trimmed, defaultPort)
    }

    /// Wartezeit nach [failures] Fehlschlägen (ConnectSchedule.backoff der App).
    static func fixedBackoff(_ failures: Int) -> TimeInterval {
        min(fixedMaxBackoff, fixedBaseBackoff * Double(1 << min(failures, 5)))
    }

    private func startFixedLoop() {
        guard fixedLoop == nil else { return }
        fixedLoop = Task { [weak self] in
            while !Task.isCancelled {
                await self?.dialFixed()
                try? await Task.sleep(nanoseconds: 2_000_000_000)
            }
        }
    }

    private func dialFixed() async {
        let now = Date()
        for address in fixed {
            var ep = fixedState[address] ?? FixedEndpoint()
            if ep.connecting { continue }
            if let key = ep.key, await engine.hasLink(key) { continue }
            if now.timeIntervalSince(ep.lastAttempt) < LanTransport.fixedBackoff(ep.failures) { continue }
            ep.connecting = true
            ep.lastAttempt = now
            fixedState[address] = ep
            Task { [weak self] in
                guard let self else { return }
                let key = await self.connect(address: address)
                await self.fixedDialed(address, key: key)
            }
        }
    }

    private func fixedDialed(_ address: String, key: String?) {
        guard var ep = fixedState[address] else { return }
        ep.connecting = false
        if let key { ep.key = key }
        ep.failures = key != nil ? 0 : ep.failures + 1
        fixedState[address] = ep
    }
}

extension TCPStream {
    /// Verbindet zu einem per Bonjour gefundenen Dienst.
    static func connect(endpoint: NWEndpoint, timeout: TimeInterval = 6) async throws -> TCPStream {
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        let connection = NWConnection(to: endpoint, using: NWParameters(tls: nil, tcp: options))
        return try await accept(connection, description: "\(endpoint)", timeout: timeout)
    }
}
