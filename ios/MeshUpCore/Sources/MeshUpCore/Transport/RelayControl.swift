import Foundation

/// Eine JSON-Nachricht der Steuerverbindung (`{t: …}`), unveränderlich nach dem Lesen.
struct RelayMessage: @unchecked Sendable {
    let fields: [String: Any]

    init(_ fields: [String: Any]) { self.fields = fields }

    var type: String { fields["t"] as? String ?? "" }
    var ref: Int? { (fields["ref"] as? NSNumber)?.intValue }

    func string(_ k: String) -> String? { fields[k] as? String }
    func int(_ k: String) -> Int? { (fields[k] as? NSNumber)?.intValue }
    func int64(_ k: String) -> Int64? { (fields[k] as? NSNumber)?.int64Value }
    func bool(_ k: String) -> Bool? { fields[k] as? Bool }
    func strings(_ k: String) -> [String] { (fields[k] as? [Any])?.compactMap { $0 as? String } ?? [] }
    func object(_ k: String) -> [String: Any]? { fields[k] as? [String: Any] }
}

/// Was ein Node in Handshake-Nachricht 2 über sich sagt (`{name, version, features, mbox?, wake?}`), dazu sein Schlüssel.
public struct NodeInfo: Sendable, Equatable {
    public let name: String
    public let features: Set<String>
    /// Schlüssel des Nodes aus dem Handshake – für das Postfach (MailboxKeys).
    public let nodeKey: Data
    /// Postfach: größter Umschlag (Byte, 0 = unbekannt), Plätze für „zuletzt online“.
    public let mailboxMax: Int
    public let mailboxSlots: Bool
    /// Weckrufe: Rechner, an deren Push-Adressen der Node weckt (`wake.hosts`), und unter welchem Namen er APNs-Adressen
    /// annimmt (`wake.apns`, relay/src/apns.js) – daraus bildet die App ihre Push-Adresse https://<name>/apns/<Token>.
    public var wakeHosts: Set<String> = []
    public var apnsHosts: [String] = []
    /// Sammel-Ablage (`mbox.fan`, Fan/FanOut.swift) – nil bei Nodes ohne diese Fähigkeit.
    public var fan: FanLimits?

    public var hasMailbox: Bool { features.contains("mbox") }
}

/// Steuerverbindung zu einem Mesh-Node (RelayControl in RelayTransport.kt): „MSHR“ 0x01, Noise_XX mit Prolog
/// „MeshUp-relay/1“ und dem eigenen Schlüssel, danach JSON in verschlüsselten Stücken (`u16 Länge | Chiffretext`, Klartext
/// `Flag | ≤ 60000 Byte`).
final class RelayControl: @unchecked Sendable {
    static let magicControl = Data([0x4d, 0x53, 0x48, 0x52, 0x01]) // „MSHR“ 1
    static let magicData = Data([0x4d, 0x53, 0x48, 0x52, 0x02]) // „MSHR“ 2
    static let prologue = Data("MeshUp-relay/1".utf8)
    static let chunk = 60_000
    /// Postfach: ein Umschlag bis 768 KiB als Base64 samt JSON drumherum.
    static let maxMessage = 1280 * 1024

    let node: String
    let info: NodeInfo
    private let stream: ByteStream
    private let send: CipherState
    private let recv: CipherState
    private let writeLock = NSLock()

    private init(node: String, stream: ByteStream, send: CipherState, recv: CipherState, info: NodeInfo) {
        self.node = node
        self.stream = stream
        self.send = send
        self.recv = recv
        self.info = info
    }

    /// [dial] = Adresse, unter der der Node tatsächlich erreicht wird, wenn sie vom Namen abweicht (siehe nodeAliases). Mit Proxy
    /// (Transport/Proxy.swift) geht der Name an den Proxy, nie direkt daran vorbei; [guest] = Gast-Node (Adresse von anderen).
    static func connect(node: String, dial: String? = nil, identity: KeyPair, guest: Bool = false) async throws -> RelayControl {
        guard let (host, port) = NodeAddress.parse(dial ?? node) else { throw ProtocolError("Ungültige Adresse \(node)") }
        let stream = try await NetProxy.dial(host: host, port: port, guest: guest, own: !guest)
        do {
            return try await withDeadline(seconds: 10, onTimeout: { stream.close() }) {
                let hs = try HandshakeState(pattern: .xx, initiator: true, prologue: prologue, localStatic: identity)
                stream.send(magicControl + SecureLink.frame(try hs.writeMessage()))
                let infoBytes = try hs.readMessage(try await SecureLink.readNoiseMessage(stream))
                stream.send(SecureLink.frame(try hs.writeMessage(Data(#"{"version":1}"#.utf8))))
                let (send, recv) = try hs.split()
                let json = (try? JSONSerialization.jsonObject(with: infoBytes)) as? [String: Any] ?? [:]
                let mbox = json["mbox"] as? [String: Any]
                var info = NodeInfo(
                    name: json["name"] as? String ?? "",
                    features: Set((json["features"] as? [Any])?.compactMap { $0 as? String } ?? []),
                    nodeKey: hs.remoteStaticKey ?? Data(),
                    mailboxMax: min((mbox?["max"] as? NSNumber)?.intValue ?? 0, Envelope.maxSize),
                    mailboxSlots: mbox?["slots"] as? Bool ?? false
                )
                let wake = json["wake"] as? [String: Any]
                info.wakeHosts = Set((wake?["hosts"] as? [Any])?.compactMap { ($0 as? String)?.lowercased() } ?? [])
                info.apnsHosts = (wake?["apns"] as? [Any])?.compactMap { ($0 as? String)?.lowercased() } ?? []
                info.fan = FanLimits(mbox?["fan"] as? [String: Any])
                return RelayControl(node: node, stream: stream, send: send, recv: recv, info: info)
            }
        } catch {
            stream.close()
            throw error
        }
    }

    /// Datenverbindung zum Token: danach ein durchgereichter Tunnel zum anderen Gerät. [guest]: dieselbe Adressprüfung wie für die
    /// Steuerverbindung eines Gast-Nodes – der Name wird neu aufgelöst und könnte inzwischen woandershin zeigen.
    static func openData(node: String, tokenBase64: String, guest: Bool = false) async throws -> ByteStream {
        guard let (host, port) = NodeAddress.parse(node), let token = Data(base64Encoded: tokenBase64) else {
            throw ProtocolError("Ungültiges Tunnel-Token")
        }
        let stream = try await NetProxy.dial(host: host, port: port, guest: guest)
        stream.send(magicData + token)
        return stream
    }

    func send(_ message: [String: Any]) {
        guard let bytes = try? JSONSerialization.data(withJSONObject: message) else { return }
        writeLock.lock()
        defer { writeLock.unlock() }
        var offset = 0
        repeat {
            let n = min(RelayControl.chunk, bytes.count - offset)
            var plain = Data([offset + n >= bytes.count ? 1 : 0])
            plain.append(bytes.bytes(offset..<(offset + n)))
            guard let cipher = try? send.encryptWithAd(Data(), plain) else {
                stream.close()
                return
            }
            stream.send(SecureLink.frame(cipher))
            offset += n
        } while offset < bytes.count
    }

    func receive() async throws -> RelayMessage {
        var buffer = Data()
        while true {
            let plain = try recv.decryptWithAd(Data(), try await SecureLink.readNoiseMessage(stream))
            guard !plain.isEmpty else { throw ProtocolError("Leeres Stück") }
            buffer.append(plain.bytes(1..<plain.count))
            guard buffer.count <= RelayControl.maxMessage else { throw ProtocolError("Nachricht zu groß") }
            if plain[plain.startIndex] & 1 == 1 { break }
        }
        guard let obj = try JSONSerialization.jsonObject(with: buffer) as? [String: Any] else { throw ProtocolError("Keine JSON-Nachricht") }
        return RelayMessage(obj)
    }

    func close() {
        stream.close()
    }
}
