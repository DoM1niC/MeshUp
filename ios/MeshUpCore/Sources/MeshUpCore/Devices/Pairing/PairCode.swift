import Foundation

/// Inhalt des QR-Codes, den ein neues Gerät beim Verknüpfen mit einem bestehenden Konto zeigt (devices/PairCode.kt der App):
///
///     meshup://pair?v=1&d=<Geräteschlüssel>&s=<Geheimnis>&a=<Adressen>&n=<Name>&k=<Art>
///
/// - d: öffentlicher X25519-Schlüssel des neuen Geräts (32 Byte) – das Hauptgerät prüft ihn im Noise-Handshake.
/// - s: Geheimnis (16 Byte), nur in diesem Code. Das Hauptgerät beweist damit, den Code gescannt zu haben ([PairProtocol.mac],
///   gebunden an Konto und beide Geräteschlüssel).
/// - a: Adressen „host:port“ im lokalen Netz, kommagetrennt; dürfen fehlen – dann über Bluetooth oder den Mesh-Node.
/// - n: Gerätename (höchstens 64 Zeichen), k: Art (1 Handy, 2 Tablet, 3 Computer).
///
/// d und s sind base64url ohne Auffüllen. Eigenes Präfix: Ein Umzugscode ([MoveCode]) koppelt nie und umgekehrt.
public struct PairCode: Sendable, Equatable {
    public static let version = 1
    public static let keySize = 32
    public static let secretSize = 16
    public static let maxName = 64
    public static let maxAddresses = 8
    static let prefix = "meshup://pair"

    public var device: Data
    public var secret: Data
    public var addresses: [String]
    public var name: String
    public var kind: Int

    public init(device: Data, secret: Data, addresses: [String], name: String, kind: Int = MoveCode.phone) {
        precondition(device.count == PairCode.keySize && secret.count == PairCode.secretSize)
        self.device = device
        self.secret = secret
        self.addresses = addresses
        self.name = name
        self.kind = kind
    }

    /// Geräteschlüssel als Hex, wie überall im Kern.
    public var deviceKey: String { device.hex }

    public func toUri() -> String {
        var s = "\(PairCode.prefix)?v=\(PairCode.version)"
        s += "&d=" + MoveCode.encode(device)
        s += "&s=" + MoveCode.encode(secret)
        if !addresses.isEmpty { s += "&a=" + MoveCode.escape(addresses.joined(separator: ",")) }
        s += "&n=" + MoveCode.escape(name)
        s += "&k=\(kind)"
        return s
    }

    /// Sieht nach einem Kopplungscode aus (für Scanner und Link, bevor geprüft wird)?
    public static func looksLike(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("\(prefix)?")
    }

    /// nil für alles, was kein gültiger Kopplungscode (Version 1) ist.
    public static func parse(_ text: String) -> PairCode? {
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
              let device = params["d"].flatMap(MoveCode.decode), let secret = params["s"].flatMap(MoveCode.decode),
              device.count == keySize, secret.count == secretSize else { return nil }
        var addresses = [String]()
        for a in (params["a"] ?? "").split(separator: ",", omittingEmptySubsequences: false) {
            let address = a.trimmingCharacters(in: .whitespaces)
            if validAddress(address), !addresses.contains(address) { addresses.append(address) }
        }
        let name = clean(params["n"] ?? "")
        guard !name.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let kind = params["k"].flatMap { Int($0) }.flatMap { (MoveCode.phone...MoveCode.desktop).contains($0) ? $0 : nil } ?? MoveCode.phone
        return PairCode(device: device, secret: secret, addresses: Array(addresses.prefix(maxAddresses)), name: name, kind: kind)
    }

    /// Gerätenamen ohne Steuerzeichen und Zeilenumbrüche, höchstens [maxName] Zeichen.
    public static func clean(_ name: String) -> String { MoveCode.clean(name) }

    /// „host:port“ bzw. „[IPv6]:port“ mit gültigem Port.
    public static func validAddress(_ text: String) -> Bool { MoveCode.validAddress(text) }
}

/// Was beim Koppeln mitkommt (PairContent der App). Videos und Dateien nie: Die lädt das neue Gerät bei Bedarf per P2P.
public enum PairContent: Int, Sendable, Equatable, CaseIterable {
    /// Texte und Vorschaubilder (Standard): Fotos verkleinert, Video- und Linkbilder wie sie sind, ohne Sprachnachrichten.
    case previews = 0
    /// Dazu Fotos und Sprachnachrichten in voller Größe – nur über WLAN oder Bluetooth, nie über den Mesh-Node.
    case full = 1

    public var wire: Int { rawValue }

    public static func of(_ wire: Int) -> PairContent { PairContent(rawValue: wire) ?? .previews }
}

/// Ungefähre Größe der Kopplungsdatei je Auswahl – steht da, bevor gewählt wird.
public struct PairSizes: Sendable, Equatable {
    public var previews: Int64
    public var full: Int64

    public init(previews: Int64, full: Int64) {
        self.previews = previews
        self.full = full
    }

    public func of(_ content: PairContent) -> Int64 { content == .full ? full : previews }
}

/// Teil einer abgebrochenen Übertragung, den das neue Gerät schon hat ([size] = ganze Datei).
public struct PairResume: Sendable, Equatable {
    public var content: PairContent
    public var have: Int64
    public var size: Int64

    public var remaining: Int64 { max(0, size - have) }
}

/// Was das Hauptgerät bei „Gerät … hinzufügen?“ zeigt: Größe je Auswahl, ob nur über den Mesh-Node verbunden (dann nur Texte und
/// Vorschaubilder) und ob sich ein abgebrochener Versuch fortsetzen lässt.
public struct PairRequest: Sendable, Equatable {
    public var sizes: PairSizes
    public var relay: Bool
    public var resume: PairResume?
}

extension PairProtocol {
    static let macLabel = Data("MeshUp-pair/1".utf8)

    /// Höchstens so viele Nachrichten je FETCH (eine Runde; die Nachricht bleibt klein).
    public static let fetchMax = 100

    /// Beweis, den Code gescannt zu haben: an Konto [account], Hauptgerät [primary] und neues Gerät [device] gebunden.
    public static func mac(secret: Data, account: Data, primary: Data, device: Data) -> Data {
        Crypto.hmacSha256(key: secret, macLabel, account, primary, device)
    }

    public static func verifyMac(secret: Data, account: Data, primary: Data, device: Data, mac: Data?) -> Bool {
        guard let mac else { return false }
        return Crypto.constantTimeEquals(PairProtocol.mac(secret: secret, account: account, primary: primary, device: device), mac)
    }
}

extension PairMessage {
    /// Die mitgeschickte Geräteliste, falls vorhanden.
    var list: (body: Data, sig: Data)? {
        guard let listBody, let listSig else { return nil }
        return (listBody, listSig)
    }
}
