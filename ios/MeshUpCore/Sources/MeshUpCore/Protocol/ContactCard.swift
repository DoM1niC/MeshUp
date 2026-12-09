import Foundation

/// Eine Kontaktkarte (contact/ContactCard.kt): öffentlicher Schlüssel + Anzeigename, dazu die eigenen Mesh-Nodes. Dasselbe
/// Format steckt im QR-Code und im Einladungstext:
///
///   meshup://add?k=<Schlüssel, base64url ohne Padding>&n=<Name, URL-kodiert>[&r=<Nodes host:port, kommagetrennt, URL-kodiert>][&f=1]
///
/// f=1 ist ein „Folge mir“-Link der Android-App (nach dem Hinzufügen dem Feed des Kontos folgen); iOS liest und schreibt das
/// Flag, damit es beim Weitergeben einer Karte nicht verloren geht.
/// Der Name ist nur ein Vorschlag; maßgeblich ist der Schlüssel.
public struct ContactCard: Equatable, Sendable, Identifiable {
    public static let scheme = "meshup"
    public static let host = "add"

    public var key: String
    public var name: String
    public var nodes: [String]
    public var follow: Bool

    public var id: String { key }

    public init(key: String, name: String, nodes: [String] = [], follow: Bool = false) {
        self.key = key
        self.name = name
        self.nodes = nodes
        self.follow = follow
    }

    public func toUri(allowLocalNodes: Bool = false) -> String {
        let k = (Data(hex: key) ?? Data()).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        // Wie Kotlins take(64): 64 UTF-16-Einheiten.
        let n = ContactCard.formEncode(String(utf16CodeUnits: Array(name.utf16.prefix(64)), count: min(64, name.utf16.count)))
        let cleaned = NodeAddress.clean(nodes, allowLocal: allowLocalNodes)
        let r = cleaned.isEmpty ? "" : "&r=" + ContactCard.formEncode(cleaned.joined(separator: ","))
        return "\(ContactCard.scheme)://\(ContactCard.host)?k=\(k)&n=\(n)\(r)" + (follow ? "&f=1" : "")
    }

    /// Einladungstext zum Teilen, mit dem Link am Ende (Wortlaut wie contact_invitation in der App).
    public func invitation(german: Bool = true) -> String {
        if german {
            return "Hallo! Schreib mir auf MeshUp – direkt von Gerät zu Gerät, ganz ohne Server.\n"
                + "Öffne den Link oder füge ihn in MeshUp unter „Kontakt hinzufügen“ ein:\n" + toUri()
        }
        return "Hi! Message me on MeshUp – straight from device to device, no server involved.\n"
            + "Open the link or paste it in MeshUp under “Add contact”:\n" + toUri()
    }

    /// Findet die erste Karte in beliebigem Text (Einladung, QR-Inhalt).
    public static func find(_ text: String, allowLocalNodes: Bool = false) -> ContactCard? {
        let pattern = #"meshup://add\?[A-Za-z0-9_\-%.~=&+]+"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let ns = text as NSString
        for m in regex.matches(in: text, range: NSRange(location: 0, length: ns.length)) {
            if let card = parse(ns.substring(with: m.range), allowLocalNodes: allowLocalNodes) { return card }
        }
        return nil
    }

    public static func parse(_ uri: String, allowLocalNodes: Bool = false) -> ContactCard? {
        let trimmed = uri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.lowercased().hasPrefix("\(scheme)://\(host)?"), let q = trimmed.firstIndex(of: "?") else { return nil }
        var params = [String: String]()
        for part in trimmed[trimmed.index(after: q)...].split(separator: "&", omittingEmptySubsequences: false) {
            guard let eq = part.firstIndex(of: "="), eq != part.startIndex else { continue }
            params[String(part[..<eq])] = String(part[part.index(after: eq)...])
        }
        guard let k = params["k"], let key = base64UrlDecode(k), key.count == 32 else { return nil }
        let name = formDecode(params["n"] ?? "") ?? ""
        let nodes = params["r"].flatMap(formDecode)?.split(separator: ",").map(String.init) ?? []
        let shortName = String(utf16CodeUnits: Array(name.utf16.prefix(64)), count: min(64, name.utf16.count))
        return ContactCard(
            key: key.hex,
            name: shortName.trimmingCharacters(in: .whitespacesAndNewlines),
            nodes: NodeAddress.clean(nodes, allowLocal: allowLocalNodes),
            follow: params["f"] == "1"
        )
    }

    /// Wie java.net.URLEncoder (UTF-8) mit „+“ → „%20“: frei bleiben nur A–Z, a–z, 0–9 und „.-*_“.
    static func formEncode(_ s: String) -> String {
        var out = ""
        for b in s.utf8 {
            switch b {
            case UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "a")...UInt8(ascii: "z"), UInt8(ascii: "0")...UInt8(ascii: "9"),
                 UInt8(ascii: "."), UInt8(ascii: "-"), UInt8(ascii: "*"), UInt8(ascii: "_"):
                out.append(Character(UnicodeScalar(b)))
            default:
                out += String(format: "%%%02X", b)
            }
        }
        return out
    }

    /// Wie java.net.URLDecoder: „+“ ist ein Leerzeichen, %XX ein Byte; nil bei kaputter Kodierung.
    static func formDecode(_ s: String) -> String? {
        var bytes = [UInt8]()
        var it = Array(s.utf8)[...]
        while let c = it.popFirst() {
            switch c {
            case UInt8(ascii: "+"): bytes.append(UInt8(ascii: " "))
            case UInt8(ascii: "%"):
                guard it.count >= 2, let v = UInt8(String(decoding: it.prefix(2), as: UTF8.self), radix: 16) else { return nil }
                bytes.append(v)
                it = it.dropFirst(2)
            default: bytes.append(c)
            }
        }
        return String(bytes: bytes, encoding: .utf8)
    }

    /// Base64url mit oder ohne Padding (wie Base64.getUrlDecoder).
    static func base64UrlDecode(_ s: String) -> Data? {
        var t = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while t.count % 4 != 0 { t += "=" }
        return Data(base64Encoded: t)
    }
}
