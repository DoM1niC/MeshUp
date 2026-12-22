import Foundation

/// JSON in den Spalten der App (kotlinx-serialization): Vorgabewerte fehlen, Unbekanntes wird überlesen, Kaputtes ergibt nil bzw.
/// eine leere Liste – eine Zeile mit unlesbarem Zusatz kommt ohne ihn mit.
enum AndroidJSON {
    static func object(_ text: String?) -> [String: Any]? {
        guard let data = text?.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    static func objects(_ text: String?) -> [[String: Any]] {
        guard let data = text?.data(using: .utf8) else { return [] }
        return ((try? JSONSerialization.jsonObject(with: data)) as? [Any] ?? []).compactMap { $0 as? [String: Any] }
    }

    static func strings(_ text: String?) -> [String] {
        guard let data = text?.data(using: .utf8) else { return [] }
        return ((try? JSONSerialization.jsonObject(with: data)) as? [Any] ?? []).compactMap { $0 as? String }
    }

    static func int64(_ v: Any?) -> Int64 { (v as? NSNumber)?.int64Value ?? 0 }
    static func int(_ v: Any?) -> Int { Int(clamping: int64(v)) }
    static func bool(_ v: Any?) -> Bool { (v as? NSNumber)?.boolValue ?? false }

    /// Postfächer (MailboxRules.encodeHints: node, id, label, token in Hex, shared).
    static func mailboxHints(_ text: String?) -> [MailboxHint] {
        objects(text).compactMap { o in
            func hex(_ key: String) -> Data? { (o[key] as? String).flatMap { Data(hex: $0) } }
            guard let node = o["node"] as? String, let id = hex("id"), let label = hex("label"), let token = hex("token") else { return nil }
            return MailboxHint(node: node, id: id, label: label, token: token, shared: bool(o["shared"]))
        }
    }

    /// Einladung in eine Gruppe eines Netzes (messages.netInvite: NetGroupInvite).
    static func netInvite(_ text: String?) -> NetGroupInvite? {
        guard let o = object(text), let jid = o["jid"] as? String, let code = o["code"] as? String else { return nil }
        var i = NetGroupInvite(jid: jid, code: code)
        i.expiresAt = int64(o["expiresAt"])
        i.name = o["name"] as? String
        i.inviter = o["inviter"] as? String
        i.parent = bool(o["parent"])
        i.caption = o["caption"] as? String
        return i
    }
}
