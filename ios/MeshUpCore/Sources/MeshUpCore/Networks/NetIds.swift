import Foundation

/// IDs der verbundenen Netze hier (networks/NetIds.kt der App): Chats „x:<bridge8>:<chat>“, Kontakte im Netz
/// „x:<bridge8>:<netz>:<nutzer>“ – stabil, ohne Doppelpunkte im letzten Teil, zu lange bzw. ungewöhnliche Teile als Prüfsumme.
public enum NetIds {
    public static let prefix = "x:"
    public static let server = "bridge.meshup.invalid"

    public static func isExternal(_ id: String?) -> Bool { id?.hasPrefix(prefix) == true }

    /// Erste 8 Hex-Zeichen des Bridge-Schlüssels.
    public static func bridgeTag(_ bridgeKey: String) -> String { String(bridgeKey.prefix(8)).lowercased() }

    public static func chat(_ bridgeKey: String, _ chatId: String) -> String {
        "\(prefix)\(bridgeTag(bridgeKey)):\(part(localpart(chatId, "!")))"
    }

    public static func ghost(_ bridgeKey: String, _ network: String, _ ghostId: String) -> String {
        let net = cleanNetwork(network)
        let local = localpart(ghostId, "@")
        var user = local.hasPrefix("\(net)_") ? String(local.dropFirst(net.count + 1)) : local
        if user.isEmpty { user = local }
        return "\(prefix)\(bridgeTag(bridgeKey)):\(net):\(part(user))"
    }

    /// Ghost-ID der Bridge zu einer Kontakt-ID (x:<b8>:<netz>:<id>), soweit sie sich umkehren lässt; nil bei einer Prüfsumme.
    public static func ghostId(of id: String) -> String? {
        guard isExternal(id) else { return nil }
        let parts = id.dropFirst(prefix.count).split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 3, !parts[2].isEmpty, cleanNetwork(String(parts[1])) == parts[1],
              parts[2].range(of: "^[0-9a-f]{32}$", options: .regularExpression) == nil else { return nil }
        return "@\(parts[1])_\(parts[2]):\(server)"
    }

    /// Bridge-Kürzel einer x:-ID.
    public static func tagOf(_ id: String) -> String? {
        guard isExternal(id) else { return nil }
        let tag = id.dropFirst(prefix.count).prefix { $0 != ":" }
        return tag.count == 8 ? String(tag) : nil
    }

    /// Das eigene Konto der Bridge (NetHello.owner); ältere Bridges nennen es nicht – dann „@a_…“.
    public static func isOwner(_ id: String, owner: String = "") -> Bool {
        owner.isEmpty ? id.hasPrefix("@a_") && id.hasSuffix(":\(server)") : id == owner
    }

    /// Kennung des Netzes: [a-z0-9]{1,32}, sonst „net“.
    public static func cleanNetwork(_ network: String) -> String {
        let n = network.lowercased()
        return n.range(of: "^[a-z0-9]{1,32}$", options: .regularExpression) != nil ? n : "net"
    }

    static func localpart(_ id: String, _ sigil: String) -> String {
        var s = id
        if s.hasPrefix(sigil) { s.removeFirst(sigil.count) }
        if s.hasSuffix(":\(server)") { s.removeLast(server.count + 1) }
        return s
    }

    static func part(_ raw: String) -> String {
        if raw.range(of: "^[A-Za-z0-9._=\\-]{1,96}$", options: .regularExpression) != nil { return raw }
        return String(Crypto.sha256(Data(raw.utf8)).hex.prefix(32))
    }
}

extension String {
    /// Chat bzw. Kontakt eines verbundenen Netzes (x:…).
    public var isNetChat: Bool { hasPrefix(NetIds.prefix) }
}

/// Kopplungslink einer Bridge (networks/BridgePairing.kt): meshup://bridge?k=<Schlüssel>&s=<Geheimnis>&a=<host:port,…>&n=<Name>&v=1,
/// Schlüssel und Geheimnis base64url.
public struct BridgeLink: Equatable, Sendable {
    public var key: Data
    public var secret: Data
    public var addresses: [String]
    public var name: String

    public var keyHex: String { key.hex }

    public static let scheme = "meshup://bridge"

    public static func looksLike(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("\(scheme)?")
    }

    public static func parse(_ text: String, defaultName: String = "Bridge") -> BridgeLink? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("\(scheme)?") else { return nil }
        var query = [String: String]()
        for item in trimmed.dropFirst(scheme.count + 1).split(separator: "&") where !item.isEmpty {
            let pair = item.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            // Wie URLDecoder mit „+“ → „%2B“: ein Plus bleibt ein Plus.
            func decode(_ s: Substring) -> String {
                String(s).replacingOccurrences(of: "+", with: "%2B").removingPercentEncoding ?? String(s)
            }
            query[decode(pair[0])] = pair.count > 1 ? decode(pair[1]) : ""
        }
        guard (query["v"] ?? "1") == "1", let k = query["k"].flatMap(base64url), let s = query["s"].flatMap(base64url),
              k.count == 32, s.count == 16 else { return nil }
        let addresses = (query["a"] ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.contains(":") && $0.count <= 255 }.prefix(8)
        let name = String((query["n"] ?? "").trimmingCharacters(in: .whitespaces).prefix(64))
        return BridgeLink(key: k, secret: s, addresses: Array(addresses), name: name.isEmpty ? defaultName : name)
    }

    static func base64url(_ s: String) -> Data? {
        var b = s.trimmingCharacters(in: CharacterSet(charactersIn: "=")).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b.count % 4 != 0 { b += "=" }
        return Data(base64Encoded: b)
    }
}
