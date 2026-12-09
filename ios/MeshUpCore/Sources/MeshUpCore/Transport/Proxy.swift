import Foundation
import Network
import os

/// Art des Proxys (net.ProxyType in der App): SOCKS5 (RFC 1928, Anmeldung RFC 1929) oder HTTP mit CONNECT.
public enum ProxyType: String, Sendable, Codable, CaseIterable {
    case socks5
    case http

    public var scheme: String { rawValue }
}

/// Ein Proxy für alle Internet-Verbindungen der App (net.ProxyConfig). [user] leer = ohne Anmeldung. Als Text gilt dieselbe Form
/// wie in der App, am Computer, am Gateway und in der Bridge: `socks5://[user[:pass]@]host:port` bzw. `http://…`.
public struct ProxyConfig: Sendable, Equatable, CustomStringConvertible {
    public var type: ProxyType
    public var host: String
    public var port: Int
    public var user: String
    public var password: String

    public init(type: ProxyType, host: String, port: Int, user: String = "", password: String = "") {
        self.type = type
        self.host = host
        self.port = port
        self.user = user
        self.password = password
    }

    public var hasAuth: Bool { !user.isEmpty }

    /// Für Anzeigen, ohne Zugangsdaten: „SOCKS5 · 127.0.0.1:9050“.
    public var label: String { "\(type == .socks5 ? "SOCKS5" : "HTTP") · \(ProxyConfig.bracketed(host)):\(port)" }

    /// Als URL (Zugangsdaten prozentkodiert).
    public func toUrl() -> String {
        let auth = hasAuth ? ProxyConfig.encode(user) + (password.isEmpty ? "" : ":" + ProxyConfig.encode(password)) + "@" : ""
        return "\(type.scheme)://\(auth)\(ProxyConfig.bracketed(host)):\(port)"
    }

    /// Ohne Passwort – für Logs.
    public var description: String { "ProxyConfig(\(label)\(hasAuth ? ", mit Anmeldung" : ""))" }

    /// `socks5://…`, `socks5h://…` (dasselbe: DNS immer beim Proxy), `socks://…` oder `http://…`; ohne Port bzw. sonst
    /// ungültig → nil.
    public static func parse(_ text: String) -> ProxyConfig? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let schemeEnd = t.range(of: "://") else { return nil }
        let type: ProxyType
        switch t[..<schemeEnd.lowerBound].lowercased() {
        case "socks5", "socks5h", "socks": type = .socks5
        case "http": type = .http
        default: return nil
        }
        var rest = String(t[schemeEnd.upperBound...])
        // Pfad: nur „/“ oder keiner (java.net.URI: rawPath).
        if let slash = rest.firstIndex(of: "/") {
            guard rest[slash...] == "/" else { return nil }
            rest = String(rest[..<slash])
        }
        guard !rest.contains("?"), !rest.contains("#") else { return nil }
        var info = ""
        if let at = rest.lastIndex(of: "@") {
            info = String(rest[..<at])
            rest = String(rest[rest.index(after: at)...])
        }
        // Rechner und Port: „host:port“ oder „[IPv6]:port“ – ein Port ist Pflicht.
        let host: String
        let portText: Substring
        if rest.hasPrefix("[") {
            guard let end = rest.firstIndex(of: "]") else { return nil }
            host = String(rest[rest.index(after: rest.startIndex)..<end])
            let after = rest[rest.index(after: end)...]
            guard after.hasPrefix(":") else { return nil }
            portText = after.dropFirst()
            guard host.contains(":") else { return nil }
        } else {
            guard let colon = rest.lastIndex(of: ":"), !rest[..<colon].contains(":") else { return nil }
            host = String(rest[..<colon])
            portText = rest[rest.index(after: colon)...]
        }
        guard !portText.isEmpty, portText.allSatisfy(\.isASCII), portText.allSatisfy(\.isNumber), let port = Int(portText),
              (1...65535).contains(port), validHost(host) else { return nil }
        let rawUser = info.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let rawPassword = info.contains(":") ? String(info[info.index(after: info.firstIndex(of: ":")!)...]) : ""
        guard let user = decode(rawUser), let password = decode(rawPassword) else { return nil }
        return ProxyConfig(type: type, host: host, port: port, user: user, password: password)
    }

    /// Nutzername bzw. Passwort: höchstens 255 Byte (UTF-8, wie SOCKS5 es zulässt), ohne Steuerzeichen.
    public static func validCredential(_ s: String) -> Bool {
        s.utf8.count <= 255 && !s.unicodeScalars.contains { $0.properties.generalCategory == .control }
    }

    /// Rechnername oder IP-Adresse (IPv6 ohne Klammern), ohne Leer- und Sonderzeichen.
    public static func validHost(_ host: String) -> Bool {
        guard !host.isEmpty, host.count <= 253 else { return false }
        if host.contains(":") { return NetProxy.ipLiteral(host) != nil }
        return host.allSatisfy { $0.isLetter || $0.isNumber || $0 == "." || $0 == "-" || $0 == "_" } && !host.hasPrefix(".") && !host.hasPrefix("-")
    }

    static func bracketed(_ host: String) -> String { host.contains(":") ? "[\(host)]" : host }

    private static func encode(_ s: String) -> String {
        var out = ""
        for b in s.utf8 {
            let c = Character(Unicode.Scalar(b))
            if b < 0x80 && (c.isLetter || c.isNumber || "-._~".contains(c)) {
                out.append(c)
            } else {
                out += String(format: "%%%02X", b)
            }
        }
        return out
    }

    private static func decode(_ s: String) -> String? {
        var bytes = [UInt8]()
        var i = s.startIndex
        while i < s.endIndex {
            if s[i] == "%" {
                guard let end = s.index(i, offsetBy: 3, limitedBy: s.endIndex), let b = UInt8(s[s.index(after: i)..<end], radix: 16) else { return nil }
                bytes.append(b)
                i = end
            } else {
                bytes.append(contentsOf: Array(String(s[i]).utf8))
                i = s.index(after: i)
            }
        }
        return String(bytes: bytes, encoding: .utf8)
    }
}

/// Proxy-Einstellungen, wie sie auf der Seite stehen (net.ProxyPrefs); wirksam ist nur [active]. Je Gerät gespeichert, nicht im
/// Backup und nicht im Abgleich der eigenen Geräte – in der App Group, damit auch die Erweiterungen (Benachrichtigungen,
/// Teilen) darüber gehen.
public struct ProxyPrefs: Sendable, Equatable, Codable {
    public var enabled = false
    public var type = ProxyType.socks5
    public var host = ""
    public var port = 0
    public var user = ""
    public var password = ""

    public init(enabled: Bool = false, type: ProxyType = .socks5, host: String = "", port: Int = 0, user: String = "", password: String = "") {
        self.enabled = enabled
        self.type = type
        self.host = host
        self.port = port
        self.user = user
        self.password = password
    }

    /// Vollständig genug, um eingeschaltet zu werden.
    public var complete: Bool {
        ProxyConfig.validHost(host) && (1...65535).contains(port) && ProxyConfig.validCredential(user) && ProxyConfig.validCredential(password)
    }

    /// Der Proxy, über den alles geht – nil = direkt. Eingeschaltet, aber unvollständig heißt trotzdem Proxy: Die Verbindungen
    /// scheitern dann, statt still direkt zu gehen.
    public var active: ProxyConfig? { enabled ? ProxyConfig(type: type, host: host, port: port, user: user, password: password) : nil }

    /// Die eingetragenen Werte als Proxy, auch ausgeschaltet (zum Testen vor dem Einschalten).
    public var config: ProxyConfig? { complete ? ProxyConfig(type: type, host: host, port: port, user: user, password: password) : nil }

    private static let key = "proxy.settings"

    /// Gespeicherte Einstellungen (App Group).
    public static func load(_ defaults: UserDefaults = AppGroup.defaults) -> ProxyPrefs {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(ProxyPrefs.self, from: $0) } ?? ProxyPrefs()
    }

    /// Alles auf einmal speichern (eingeschaltet nur, wenn [complete]) und sofort wirksam machen ([NetProxy.update]).
    public static func save(_ prefs: ProxyPrefs, _ defaults: UserDefaults = AppGroup.defaults) {
        var p = prefs
        p.host = prefs.host.trimmingCharacters(in: .whitespaces)
        p.enabled = prefs.enabled && p.complete
        defaults.set(try? JSONEncoder().encode(p), forKey: key)
        NetProxy.update(p.active)
    }
}

/// Warum der Weg über den Proxy scheiterte (net.ProxyFailure) – die Oberfläche macht daraus einen Satz.
public enum ProxyFailure: Sendable, Equatable {
    /// Proxy selbst nicht erreichbar (Adresse, Port, Netz).
    case unreachable
    /// Proxy verlangt eine Anmeldung, es ist aber keine eingetragen.
    case authRequired
    /// Nutzername oder Passwort abgelehnt.
    case authFailed
    /// Proxy erreichbar, aber er kommt nicht zum Ziel bzw. verweigert es.
    case targetFailed
    /// Antwort passt nicht zum Protokoll (falsche Art eingestellt?).
    case `protocol`
}

public struct ProxyError: Error, Sendable, CustomStringConvertible {
    public let failure: ProxyFailure
    public let message: String

    init(_ failure: ProxyFailure, _ message: String) {
        self.failure = failure
        self.message = message
    }

    public var description: String { message }
}

/// Proxy für alles, was MeshUp ins Internet schickt (net.NetProxy): Mesh-Nodes (eigene und Gast-Nodes, Steuer- und Datenverbindungen,
/// damit auch Postfach, Verzeichnis und Netze), Linkvorschauen, Weckrufe und die Anmeldeseite der Netze. Ist einer eingestellt
/// ([current]), geht nichts davon direkt – scheitert der Proxy, scheitert die Verbindung (nie still am Proxy vorbei). Das Ziel geht
/// als Name an den Proxy: kein DNS auf dem Gerät, .onion-Adressen gehen über Tor.
///
/// Direkt bleiben die lokalen Wege: WLAN, Bluetooth – und Ziele mit lokaler IP-Adresse ([isLocalLiteral]), etwa ein Node im eigenen
/// Netz. Die Verbindungen über TCP baut [dial] selbst auf (SOCKS5- bzw. CONNECT-Handschlag wie die App, mit denselben Fehlerarten);
/// URLSession und WKWebView bekommen den Proxy über Network.framework ([proxyConfigurations], ohne Ausweichen auf direkt).
public enum NetProxy {
    private final class State: @unchecked Sendable {
        let lock = NSLock()
        var loaded = false
        var config: ProxyConfig?
        var lastFailure: ProxyFailure?
    }

    private static let state = State()
    private static let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Proxy")

    /// Eingestellter Proxy (nil = direkt). Beim ersten Zugriff aus der App Group geladen – in jedem Prozess, also auch in den
    /// Erweiterungen –, danach folgt er [update].
    public static var current: ProxyConfig? {
        state.lock.withLock {
            if !state.loaded {
                state.loaded = true
                state.config = ProxyPrefs.load().active
            }
            return state.config
        }
    }

    /// Neuer Proxy (nil = direkt). Bestehende Verbindungen zu den Nodes trennt der Messenger ([Messenger.proxyChanged]).
    public static func update(_ config: ProxyConfig?) {
        state.lock.withLock {
            state.loaded = true
            state.config = config
            state.lastFailure = nil
        }
    }

    /// Scheiterte zuletzt der Weg über den Proxy zu einem eigenen Mesh-Node? (Anzeige „Proxy nicht erreichbar“, wie
    /// mesh_relay_proxy_failed in der App.) nil = nicht bzw. kein Proxy.
    public static var lastFailure: ProxyFailure? { state.lock.withLock { state.config == nil ? nil : state.lastFailure } }

    private static func note(_ failure: ProxyFailure?) {
        state.lock.withLock { state.lastFailure = failure }
    }

    /// Proxy für eine Verbindung zu [host]: nil = direkt (kein Proxy oder lokales Ziel).
    public static func forHost(_ host: String, _ config: ProxyConfig? = NetProxy.current) -> ProxyConfig? {
        guard let config, !isLocalLiteral(host) else { return nil }
        return config
    }

    // ---------------------------------------------------------------- Verbinden

    /// TCP zu [host]:[port] – über den Proxy, wenn einer eingestellt ist (ohne Rückfall auf direkt), sonst direkt. [guest]: Die
    /// Adresse stammt von anderen (Gast-Node) – direkt nie aufs eigene Gerät oder ins lokale Segment (Loopback, Link-local,
    /// Multicast); über den Proxy löst erst er den Namen auf. [own]: eine eigene Node-Verbindung – ihr Ausgang zählt für
    /// [lastFailure].
    static func dial(host: String, port: Int, timeout: TimeInterval = 8, guest: Bool = false, own: Bool = false) async throws -> TCPStream {
        if let proxy = forHost(host) {
            do {
                let stream = try await connect(proxy, host: host, port: port, timeout: timeout)
                if own { note(nil) }
                return stream
            } catch let e as ProxyError {
                if own { note(e.failure) }
                throw e
            }
        }
        guard guest else { return try await TCPStream.connect(host: host, port: port, timeout: timeout) }
        var last: Error = StreamClosed("Keine Adresse für \(host)")
        for address in await resolve(host) where !blockedForGuest(address) {
            do {
                return try await TCPStream.connect(host: address, port: port, timeout: timeout)
            } catch {
                last = error
            }
        }
        throw last
    }

    /// TCP-Verbindung zu [host]:[port] durch den Proxy [config]; danach ist der Strom ein Tunnel zum Ziel. [timeout] gilt für den
    /// Aufbau zum Proxy und für den Handschlag.
    public static func connect(_ config: ProxyConfig, host: String, port: Int, timeout: TimeInterval = 15) async throws -> TCPStream {
        guard ProxyConfig.validHost(config.host), (1...65535).contains(config.port) else {
            throw ProxyError(.unreachable, "Proxy \(config.label): Adresse ungültig")
        }
        guard ProxyConfig.validCredential(config.user), ProxyConfig.validCredential(config.password) else {
            throw ProxyError(.authFailed, "Proxy \(config.label): Zugangsdaten ungültig")
        }
        let stream: TCPStream
        do {
            stream = try await TCPStream.connect(host: config.host, port: config.port, timeout: timeout)
        } catch {
            throw ProxyError(.unreachable, "Proxy \(config.label) nicht erreichbar: \(error)")
        }
        do {
            try await withDeadline(seconds: timeout, onTimeout: { stream.close() }) {
                switch config.type {
                case .socks5: try await socks5(stream, config, host: host, port: port)
                case .http: try await httpConnect(stream, config, host: host, port: port)
                }
            }
            return stream
        } catch let e as ProxyError {
            stream.close()
            throw e
        } catch {
            stream.close()
            throw ProxyError(.protocol, "Proxy \(config.label): \(error)")
        }
    }

    /// Ergebnis von „Verbindung testen“: Tunnel zu [host]:[port] über [config] aufbauen und gleich wieder schließen.
    public enum TestResult: Sendable, Equatable {
        case ok(milliseconds: Int)
        case failed(ProxyFailure, String)
    }

    public static func test(_ config: ProxyConfig, host: String, port: Int, timeout: TimeInterval = 15) async -> TestResult {
        let start = Date()
        do {
            try await connect(config, host: host, port: port, timeout: timeout).close()
            return .ok(milliseconds: Int(Date().timeIntervalSince(start) * 1000))
        } catch let e as ProxyError {
            return .failed(e.failure, e.message)
        } catch {
            return .failed(.unreachable, "\(error)")
        }
    }

    // ---------------------------------------------------------------- SOCKS5

    private static func socks5(_ s: TCPStream, _ config: ProxyConfig, host: String, port: Int) async throws {
        // Begrüßung: ohne Anmeldung, mit Benutzername/Passwort nur, wenn eingetragen.
        s.send(Data(config.hasAuth ? [5, 2, 0, 2] : [5, 1, 0]))
        let hello = try await s.read(exactly: 2)
        guard hello[0] == 5 else { throw ProxyError(.protocol, "Proxy \(config.label) spricht kein SOCKS5") }
        switch hello[1] {
        case 0:
            break
        case 2:
            guard config.hasAuth else { throw ProxyError(.authRequired, "Proxy \(config.label) verlangt eine Anmeldung") }
            let u = Data(config.user.utf8)
            let p = Data(config.password.utf8)
            guard u.count <= 255, p.count <= 255 else { throw ProxyError(.authFailed, "Nutzername oder Passwort zu lang") }
            s.send(Data([1, UInt8(u.count)]) + u + Data([UInt8(p.count)]) + p)
            let status = try await s.read(exactly: 2)
            guard status[1] == 0 else { throw ProxyError(.authFailed, "Proxy \(config.label): Anmeldung abgelehnt") }
        case 0xff:
            throw ProxyError(config.hasAuth ? .authFailed : .authRequired, "Proxy \(config.label) nimmt keine der Anmeldearten an")
        default:
            throw ProxyError(.protocol, "Proxy \(config.label): unbekannte Anmeldeart")
        }
        s.send(Data([5, 1, 0]) + (try socksAddress(host)) + Data([UInt8(port >> 8 & 0xff), UInt8(port & 0xff)]))
        let reply = try await s.read(exactly: 4)
        guard reply[0] == 5 else { throw ProxyError(.protocol, "Proxy \(config.label): ungültige Antwort") }
        let code = Int(reply[1])
        // Gebundene Adresse überlesen – erst danach beginnt der Tunnel.
        let skip: Int
        switch reply[3] {
        case 1: skip = 4
        case 4: skip = 16
        case 3: skip = Int(try await s.read(exactly: 1)[0])
        default: throw ProxyError(.protocol, "Proxy \(config.label): unbekannte Adressart")
        }
        _ = try await s.read(exactly: skip + 2)
        guard code == 0 else { throw ProxyError(.targetFailed, "Proxy \(config.label): \(socksReason(code)) (\(host):\(port))") }
    }

    /// Ziel für die SOCKS5-Anfrage: IP-Adressen als solche, alles andere als Name (DNS beim Proxy).
    static func socksAddress(_ host: String) throws -> Data {
        if let ip = ipLiteral(host) { return Data([ip.count == 4 ? 1 : 4]) + ip }
        let name = Data(host.utf8)
        guard !name.isEmpty, name.count <= 255, host.allSatisfy(\.isASCII) else { throw ProxyError(.targetFailed, "Ungültiger Rechnername") }
        return Data([3, UInt8(name.count)]) + name
    }

    private static func socksReason(_ code: Int) -> String {
        switch code {
        case 1: return "Fehler im Proxy"
        case 2: return "Regeln des Proxys verbieten das Ziel"
        case 3: return "Netz nicht erreichbar"
        case 4: return "Ziel nicht erreichbar"
        case 5: return "Ziel lehnt ab"
        case 6: return "Zeit abgelaufen"
        case 7: return "Befehl nicht unterstützt"
        case 8: return "Adressart nicht unterstützt"
        default: return "Fehler \(code)"
        }
    }

    // ---------------------------------------------------------------- HTTP CONNECT

    private static func httpConnect(_ s: TCPStream, _ config: ProxyConfig, host: String, port: Int) async throws {
        let target = "\(ProxyConfig.bracketed(host)):\(port)"
        var request = "CONNECT \(target) HTTP/1.1\r\nHost: \(target)\r\n"
        if config.hasAuth {
            request += "Proxy-Authorization: Basic \(Data("\(config.user):\(config.password)".utf8).base64EncodedString())\r\n"
        }
        request += "\r\n"
        s.send(Data(request.utf8))
        // Statuszeile und Kopfzeilen bis zur Leerzeile – byteweise, damit nichts vom Tunnel verloren geht.
        var head = Data()
        while !head.ends(with: [0x0d, 0x0a, 0x0d, 0x0a]) {
            head.append(try await s.read(exactly: 1))
            guard head.count <= 16 * 1024 else { throw ProxyError(.protocol, "Antwort des Proxys zu lang") }
        }
        let text = String(decoding: head, as: UTF8.self)
        guard let range = text.range(of: #"^HTTP/1\.[01] \d{3}"#, options: .regularExpression), let status = Int(text[range].suffix(3)) else {
            throw ProxyError(.protocol, "Proxy \(config.label) spricht kein HTTP")
        }
        switch status {
        case 200...299:
            return
        case 407:
            throw ProxyError(config.hasAuth ? .authFailed : .authRequired, "Proxy \(config.label): Anmeldung \(config.hasAuth ? "abgelehnt" : "verlangt")")
        default:
            throw ProxyError(.targetFailed, "Proxy \(config.label): HTTP \(status) (\(target))")
        }
    }

    // ---------------------------------------------------------------- URLSession, WKWebView

    /// Der Proxy für Network.framework (URLSession, WKWebsiteDataStore): ohne Ausweichen auf direkt. Leer = direkt.
    public static func proxyConfigurations(_ config: ProxyConfig? = NetProxy.current) -> [ProxyConfiguration] {
        guard let config, let port = NWEndpoint.Port(rawValue: UInt16(clamping: config.port)) else { return [] }
        let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(config.host), port: port)
        var proxy = config.type == .socks5 ? ProxyConfiguration(socksv5Proxy: endpoint) : ProxyConfiguration(httpCONNECTProxy: endpoint)
        proxy.allowFailover = false
        if config.hasAuth { proxy.applyCredential(username: config.user, password: config.password) }
        return [proxy]
    }

    /// Sitzung für Anfragen ins Internet (Linkvorschau, Weckrufe): mit Proxy darüber, sonst wie [URLSession.shared].
    public static func session() -> URLSession {
        guard let config = current else { return .shared }
        let c = URLSessionConfiguration.ephemeral
        c.proxyConfigurations = proxyConfigurations(config)
        return URLSession(configuration: c)
    }

    // ---------------------------------------------------------------- Adressen

    /// IPv4- oder IPv6-Literal als Bytes, sonst nil – ohne DNS (Namen bleiben Namen).
    public static func ipLiteral(_ host: String) -> Data? {
        var h = host
        if h.hasPrefix("[") && h.hasSuffix("]") { h = String(h.dropFirst().dropLast()) }
        if h.range(of: #"^\d{1,3}(\.\d{1,3}){3}$"#, options: .regularExpression) != nil {
            let parts = h.split(separator: ".").compactMap { Int($0) }
            guard parts.count == 4, parts.allSatisfy({ $0 <= 255 }) else { return nil }
            return Data(parts.map { UInt8($0) })
        }
        guard h.contains(":"), h.allSatisfy({ $0.isHexDigit || $0 == ":" || $0 == "." || $0 == "%" }) else { return nil }
        let bare = String(h.split(separator: "%", maxSplits: 1).first ?? "")
        var v6 = in6_addr()
        guard inet_pton(AF_INET6, bare, &v6) == 1 else { return nil }
        return withUnsafeBytes(of: &v6) { Data($0) }
    }

    /// Lokales Ziel, das ohne Proxy erreichbar bleibt: „localhost“ und IP-Adressen aus Loopback, privaten Netzen (RFC 1918,
    /// fc00::/7), Link-local und dem Bereich für Carrier-NAT bzw. VPNs wie Tailscale (100.64.0.0/10). Namen zählen nie als lokal.
    public static func isLocalLiteral(_ host: String) -> Bool {
        if host.lowercased() == "localhost" { return true }
        guard let ip = ipLiteral(host) else { return false }
        let b = [UInt8](ip)
        if b.count == 4 { return localV4(b) }
        // IPv4 in IPv6 (::ffff:a.b.c.d)
        if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff { return localV4(Array(b[12..<16])) }
        return (b[0..<15].allSatisfy { $0 == 0 } && b[15] == 1) || (b[0] & 0xfe) == 0xfc || (b[0] == 0xfe && (b[1] & 0xc0) == 0x80)
    }

    private static func localV4(_ b: [UInt8]) -> Bool {
        b[0] == 127 || b[0] == 10 || (b[0] == 172 && (16...31).contains(b[1])) || (b[0] == 192 && b[1] == 168)
            || (b[0] == 169 && b[1] == 254) || (b[0] == 100 && (64...127).contains(b[1]))
    }

    /// Adressen eines Gast-Nodes, die nie gewählt werden (Loopback, unbestimmt, Link-local, Multicast).
    static func blockedForGuest(_ address: String) -> Bool {
        guard let ip = ipLiteral(address) else { return true }
        let b = [UInt8](ip)
        if b.count == 4 { return b[0] == 127 || b == [0, 0, 0, 0] || (b[0] == 169 && b[1] == 254) || (224...239).contains(b[0]) }
        if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff { return blockedForGuest(Array(b[12..<16]).map(String.init).joined(separator: ".")) }
        return b[0..<15].allSatisfy { $0 == 0 } || (b[0] == 0xfe && (b[1] & 0xc0) == 0x80) || b[0] == 0xff
    }

    /// Alle Adressen zu [host] (Literale unverändert) – für Gast-Nodes, deren Adressen vor dem Wählen geprüft werden.
    static func resolve(_ host: String) async -> [String] {
        if ipLiteral(host) != nil { return [host.hasPrefix("[") ? String(host.dropFirst().dropLast()) : host] }
        return await withCheckedContinuation { (c: CheckedContinuation<[String], Never>) in
            DispatchQueue.global(qos: .userInitiated).async {
                var hints = addrinfo(ai_flags: 0, ai_family: AF_UNSPEC, ai_socktype: SOCK_STREAM, ai_protocol: IPPROTO_TCP,
                                     ai_addrlen: 0, ai_canonname: nil, ai_addr: nil, ai_next: nil)
                var list: UnsafeMutablePointer<addrinfo>?
                guard getaddrinfo(host, nil, &hints, &list) == 0 else {
                    c.resume(returning: [])
                    return
                }
                defer { freeaddrinfo(list) }
                var out = [String]()
                var p = list
                while let ai = p {
                    var buffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(ai.pointee.ai_addr, ai.pointee.ai_addrlen, &buffer, socklen_t(buffer.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let bytes = buffer.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }
                        let text = String(decoding: bytes, as: UTF8.self).split(separator: "%").first.map(String.init) ?? ""
                        if !text.isEmpty && !out.contains(text) { out.append(text) }
                    }
                    p = ai.pointee.ai_next
                }
                c.resume(returning: out)
            }
        }
    }
}

private extension Data {
    func ends(with suffix: [UInt8]) -> Bool {
        count >= suffix.count && Array(self.suffix(suffix.count)) == suffix
    }
}
