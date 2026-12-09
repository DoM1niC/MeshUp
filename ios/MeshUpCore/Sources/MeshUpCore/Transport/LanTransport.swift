import Foundation
import Network
import os

/// WLAN (mesh/transport/TcpTransport.kt, ohne feste Adressen): Bonjour/DNS-SD „_meshup._tcp“ mit dem Dienstnamen
/// „MeshUp-<Kurz-ID>“ und TXT `id`, `v=1`, TCP auf Port 47474 (belegt: ein freier). Wer die kleinere Kurz-ID hat, verbindet
/// sofort, die andere Seite erst nach einer Weile, wenn nichts kam. Darin läuft dieselbe Geräteverbindung wie über den Node.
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
    }

    func stop() {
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

extension TCPStream {
    /// Verbindet zu einem per Bonjour gefundenen Dienst.
    static func connect(endpoint: NWEndpoint, timeout: TimeInterval = 6) async throws -> TCPStream {
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        let connection = NWConnection(to: endpoint, using: NWParameters(tls: nil, tcp: options))
        return try await accept(connection, description: "\(endpoint)", timeout: timeout)
    }
}
