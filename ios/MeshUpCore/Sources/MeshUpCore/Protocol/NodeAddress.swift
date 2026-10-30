import Foundation

/// Adressen von Mesh-Nodes („host:port“, „[IPv6]:port“) wie RelayTransport.parseNode und mesh.NodeHints in der App.
public enum NodeAddress {
    public static let defaultPort = 47480
    /// Höchstens so viele Nodes nennt bzw. übernimmt die App je Gegenüber (NodeHints.MAX).
    public static let maxPerPeer = 3
    private static let maxHost = 253

    /// "host", "host:port" oder "[IPv6]:port"; ohne Port gilt der Standard-Port der Nodes.
    public static func parse(_ node: String) -> (host: String, port: Int)? {
        let t = node.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return nil }
        if t.hasPrefix("[") {
            guard let end = t.firstIndex(of: "]") else { return nil }
            let host = String(t[t.index(after: t.startIndex)..<end])
            var rest = String(t[t.index(after: end)...])
            let hasPort = rest.hasPrefix(":")
            if hasPort { rest.removeFirst() }
            guard !host.isEmpty else { return nil }
            // Wie TcpTransport.parseAddress: ein unlesbarer Port fällt auf den Standard zurück.
            return (host, hasPort ? (Int(rest) ?? defaultPort) : defaultPort)
        }
        let colons = t.filter { $0 == ":" }.count
        if colons == 1 {
            let parts = t.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
            guard let p = Int(parts[1]), (1...65535).contains(p), !parts[0].isEmpty else { return nil }
            return (String(parts[0]), p)
        }
        return (t, defaultPort)
    }

    /// Einheitliche Schreibweise zum Speichern, mit Port (RelayTransport.normalizeNode) – ohne weitere Prüfung.
    public static func normalizeOwn(_ node: String) -> String? {
        guard let (h, p) = parse(node) else { return nil }
        return h.contains(":") ? "[\(h)]:\(p)" : "\(h):\(p)"
    }

    /// Eine Adresse von anderen prüfen und vereinheitlichen (NodeHints.normalize); nil = ungültig oder nicht erlaubt. Nichts,
    /// was auf das eigene Gerät oder nur ins eigene Netzsegment zeigt – außer mit [allowLocal] (nur Tests mit einem Node auf
    /// diesem Rechner).
    public static func normalize(_ node: String, allowLocal: Bool = false) -> String? {
        guard node.count <= maxHost + 10, let (host, port) = parse(node) else { return nil }
        guard (1...65535).contains(port), host.count <= maxHost else { return nil }
        if host.contains(":") {
            guard host.allSatisfy({ $0.isHexDigit || $0 == ":" || $0 == "." }), host.filter({ $0 == ":" }).count >= 2 else { return nil }
            return literal(host, port: port, allowLocal: allowLocal)
        }
        if host.range(of: #"^\d{1,3}(\.\d{1,3}){3}$"#, options: .regularExpression) != nil {
            return literal(host, port: port, allowLocal: allowLocal)
        }
        let hostname = #"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\.?$"#
        guard host.range(of: hostname, options: .regularExpression) != nil else { return nil }
        var name = host.lowercased()
        while name.hasSuffix(".") { name.removeLast() }
        if !allowLocal && (name == "localhost" || name.hasSuffix(".localhost")) { return nil }
        return "\(name):\(port)"
    }

    /// Gültige Adressen in einheitlicher Schreibweise, ohne Doppelte, höchstens [maxPerPeer] (NodeHints.clean).
    public static func clean(_ nodes: [String], allowLocal: Bool = false) -> [String] {
        var out = [String]()
        for n in nodes {
            guard let v = normalize(n, allowLocal: allowLocal), !out.contains(v) else { continue }
            out.append(v)
            if out.count == maxPerPeer { break }
        }
        return out
    }

    /// IP-Literal prüfen und so schreiben, wie Java es tut (InetAddress.getHostAddress: IPv6 ohne Verkürzung).
    private static func literal(_ text: String, port: Int, allowLocal: Bool) -> String? {
        var v4 = in_addr()
        var v6 = in6_addr()
        if inet_pton(AF_INET, text, &v4) == 1 {
            return v4Text(withUnsafeBytes(of: &v4) { Array($0) }, port: port, allowLocal: allowLocal)
        }
        guard inet_pton(AF_INET6, text, &v6) == 1 else { return nil }
        let b = withUnsafeBytes(of: &v6) { Array($0) }
        // ::ffff:a.b.c.d ist für Java eine IPv4-Adresse.
        if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff {
            return v4Text(Array(b[12..<16]), port: port, allowLocal: allowLocal)
        }
        if !allowLocal {
            let loopback = b[0..<15].allSatisfy { $0 == 0 } && b[15] == 1
            let any = b.allSatisfy { $0 == 0 }
            let linkLocal = b[0] == 0xfe && (b[1] & 0xc0) == 0x80
            let multicast = b[0] == 0xff
            if loopback || any || linkLocal || multicast { return nil }
        }
        let groups = (0..<8).map { String(UInt16(b[2 * $0]) << 8 | UInt16(b[2 * $0 + 1]), radix: 16) }
        return "[\(groups.joined(separator: ":"))]:\(port)"
    }

    private static func v4Text(_ b: [UInt8], port: Int, allowLocal: Bool) -> String? {
        if !allowLocal {
            let loopback = b[0] == 127
            let any = b.allSatisfy { $0 == 0 }
            let linkLocal = b[0] == 169 && b[1] == 254
            let multicast = (224...239).contains(b[0])
            if loopback || any || linkLocal || multicast { return nil }
        }
        return "\(b.map(String.init).joined(separator: ".")):\(port)"
    }
}
