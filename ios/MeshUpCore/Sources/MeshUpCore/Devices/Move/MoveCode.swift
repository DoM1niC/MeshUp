import Foundation

/// Inhalt des QR-Codes, den ein neues Handy beim Konto-Umzug zeigt (devices/MoveCode.kt der App):
///
///     meshup://move?v=1&d=<Geräteschlüssel>&s=<Geheimnis>&a=<Adressen>&n=<Name>&k=<Art>[&w=<SSID>&p=<Passwort>&t=<Sicherheit>]
///
/// d, s base64url ohne Padding; a = „host:port“ im lokalen Netz, kommagetrennt; w, p, t = Hotspot, den ein neues Android-Handy
/// für den Umzug geöffnet hat (ein iPhone kann keinen öffnen und nennt nie einen). Eigenes Präfix: Ein Kopplungscode startet nie
/// einen Umzug und umgekehrt.
public struct MoveCode: Sendable, Equatable {
    /// Hotspot des neuen Handys; [wpa3] = nur WPA3.
    public struct Hotspot: Sendable, Equatable {
        public var ssid: String
        public var passphrase: String
        public var wpa3: Bool

        public init(ssid: String, passphrase: String, wpa3: Bool = false) {
            self.ssid = ssid
            self.passphrase = passphrase
            self.wpa3 = wpa3
        }
    }

    public static let version = 1
    public static let keySize = 32
    public static let secretSize = 16
    public static let maxName = 64
    public static let maxAddresses = 8
    /// DeviceKind der App.
    public static let phone = 1
    public static let tablet = 2
    public static let desktop = 3
    static let prefix = "meshup://move"
    private static let securityWpa2 = 2
    private static let securityWpa3 = 3
    private static let maxSsid = 32
    private static let maxPassphrase = 63

    public var device: Data
    public var secret: Data
    public var addresses: [String]
    public var name: String
    public var kind: Int
    public var hotspot: Hotspot?

    public init(device: Data, secret: Data, addresses: [String], name: String, kind: Int = MoveCode.phone, hotspot: Hotspot? = nil) {
        precondition(device.count == MoveCode.keySize && secret.count == MoveCode.secretSize)
        self.device = device
        self.secret = secret
        self.addresses = addresses
        self.name = name
        self.kind = kind
        self.hotspot = hotspot
    }

    public var deviceKey: String { device.hex }

    public func toUri() -> String {
        var s = "\(MoveCode.prefix)?v=\(MoveCode.version)"
        s += "&d=" + MoveCode.encode(device)
        s += "&s=" + MoveCode.encode(secret)
        if !addresses.isEmpty { s += "&a=" + MoveCode.escape(addresses.joined(separator: ",")) }
        s += "&n=" + MoveCode.escape(name)
        s += "&k=\(kind)"
        if let hotspot {
            s += "&w=" + MoveCode.escape(hotspot.ssid)
            s += "&p=" + MoveCode.escape(hotspot.passphrase)
            s += "&t=\(hotspot.wpa3 ? MoveCode.securityWpa3 : MoveCode.securityWpa2)"
        }
        return s
    }

    public static func looksLike(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("\(prefix)?")
    }

    /// nil für alles, was kein gültiger Umzugscode (Version 1) ist.
    public static func parse(_ text: String) -> MoveCode? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("\(prefix)?") else { return nil }
        var params = [String: String]()
        for part in trimmed.dropFirst(prefix.count + 1).split(separator: "&", omittingEmptySubsequences: false) {
            guard let i = part.firstIndex(of: "="), i > part.startIndex else { continue }
            // Wie URLDecoder: „+“ ist ein Leerzeichen, eine kaputte %-Folge macht den ganzen Code ungültig.
            guard let value = String(part[part.index(after: i)...]).replacingOccurrences(of: "+", with: " ").removingPercentEncoding else {
                return nil
            }
            params[String(part[..<i])] = value
        }
        guard params["v"].flatMap({ Int($0) }) == version,
              let device = params["d"].flatMap(decode), let secret = params["s"].flatMap(decode),
              device.count == keySize, secret.count == secretSize else { return nil }
        var addresses = [String]()
        for a in (params["a"] ?? "").split(separator: ",", omittingEmptySubsequences: false) {
            let address = a.trimmingCharacters(in: .whitespaces)
            if validAddress(address), !addresses.contains(address) { addresses.append(address) }
        }
        let name = clean(params["n"] ?? "")
        guard !name.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let kind = params["k"].flatMap { Int($0) }.flatMap { (phone...desktop).contains($0) ? $0 : nil } ?? phone
        let ssid = params["w"].flatMap { s in
            !s.isEmpty && s.utf16.count <= maxSsid && !s.unicodeScalars.contains(where: isControl) ? s : nil
        }
        let pass = params["p"].flatMap { (8...maxPassphrase).contains($0.utf16.count) ? $0 : nil }
        let hotspot = ssid.flatMap { s in pass.map { Hotspot(ssid: s, passphrase: $0, wpa3: params["t"].flatMap { Int($0) } == securityWpa3) } }
        return MoveCode(device: device, secret: secret, addresses: Array(addresses.prefix(maxAddresses)), name: name, kind: kind, hotspot: hotspot)
    }

    /// Gerätenamen ohne Steuerzeichen, höchstens [maxName] Zeichen (PairCode.clean).
    public static func clean(_ name: String) -> String {
        let filtered = String(String.UnicodeScalarView(name.unicodeScalars.filter { !isControl($0) }))
        return String(filtered.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxName))
    }

    /// „host:port“ bzw. „[IPv6]:port“ mit gültigem Port (PairCode.validAddress).
    public static func validAddress(_ text: String) -> Bool {
        guard let i = text.lastIndex(of: ":"), i > text.startIndex, text.index(after: i) < text.endIndex,
              let port = Int(text[text.index(after: i)...]), (1...65535).contains(port) else { return false }
        let host = text[..<i]
        return !host.trimmingCharacters(in: .whitespaces).isEmpty && !host.contains { $0.isWhitespace || $0 == "," || $0 == "/" }
    }

    /// Char.isISOControl: U+0000–U+001F und U+007F–U+009F.
    static func isControl(_ s: Unicode.Scalar) -> Bool { s.value < 0x20 || (0x7f...0x9f).contains(s.value) }

    /// Wie URLEncoder (UTF-8), nur mit „%20“ statt „+“.
    static func escape(_ text: String) -> String {
        var allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        allowed.insert(charactersIn: ".-*_")
        return text.addingPercentEncoding(withAllowedCharacters: allowed) ?? text
    }

    static func encode(_ bytes: Data) -> String {
        bytes.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func decode(_ text: String) -> Data? {
        guard !text.contains(where: { $0 == "+" || $0 == "/" }) else { return nil }
        var b = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard !b.dropLast(2).contains("=") else { return nil }
        while b.count % 4 != 0 { b += "=" }
        return Data(base64Encoded: b)
    }
}
