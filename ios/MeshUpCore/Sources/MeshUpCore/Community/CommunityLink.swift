import Foundation

/// Einladung in eine MeshUp-Community als Link oder QR-Code (contact/CommunityInvite.kt):
///
///   meshup://community?c=<Community-ID>&g=<Ankündigungsgruppe>&s=<Geheimnis>&a=<Admin-Schlüssel>&n=<Name>
///
/// Das Geheimnis ist das Einladungsgeheimnis der Ankündigungsgruppe: Wer den Link öffnet, schickt dem Admin eine
/// Beitrittsanfrage für sie (wie GroupInvite); dessen Gerät nimmt automatisch an und legt den Community-Stand bei.
public struct CommunityLink: Equatable, Sendable, Identifiable {
    public static let host = "community"

    public var communityId: String
    /// Ankündigungsgruppe.
    public var groupId: String
    /// Geheimnis (Hex, 16 Byte).
    public var secret: String
    /// Admin, der die Anfrage annimmt (Hex).
    public var adminKey: String
    public var name: String

    public var id: String { "\(communityId)/\(secret)" }

    public init(communityId: String, groupId: String, secret: String, adminKey: String, name: String) {
        self.communityId = communityId
        self.groupId = groupId
        self.secret = secret
        self.adminKey = adminKey
        self.name = name
    }

    /// Die Einladung in die Ankündigungsgruppe – sie läuft über den Weg der Gruppenlinks.
    public var group: GroupInvite { GroupInvite(groupId: groupId, secret: secret, adminKey: adminKey, name: name) }

    public func toUri() -> String {
        let n = GroupInvite.formEncode(GroupInvite.prefixUtf16(name, GroupInvite.nameMax)).replacingOccurrences(of: "+", with: "%20")
        return "\(GroupInvite.scheme)://\(CommunityLink.host)?c=\(GroupInvite.formEncode(communityId))&g=\(GroupInvite.formEncode(groupId))"
            + "&s=\(GroupInvite.base64Url(Data(hex: secret) ?? Data()))&a=\(GroupInvite.base64Url(Data(hex: adminKey) ?? Data()))&n=\(n)"
    }

    /// Erster gültiger Community-Link in [text].
    public static func find(_ text: String) -> CommunityLink? {
        guard let regex = try? NSRegularExpression(pattern: "meshup://community\\?[A-Za-z0-9_\\-%.~=&+]+") else { return nil }
        let ns = text as NSString
        for match in regex.matches(in: text, range: NSRange(location: 0, length: ns.length)) {
            if let link = parse(ns.substring(with: match.range)) { return link }
        }
        return nil
    }

    /// nil = kein Community-Link bzw. kaputt (IDs, Geheimnis 16 Byte, Admin 32 Byte).
    public static func parse(_ uri: String) -> CommunityLink? {
        let trimmed = uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = "\(GroupInvite.scheme)://\(host)?"
        guard trimmed.lowercased().hasPrefix(prefix) else { return nil }
        let query = trimmed[trimmed.index(trimmed.startIndex, offsetBy: prefix.count)...]
        var params = [String: String]()
        for part in query.split(separator: "&", omittingEmptySubsequences: false) {
            guard let i = part.firstIndex(of: "="), i != part.startIndex else { continue }
            params[String(part[..<i])] = String(part[part.index(after: i)...])
        }
        guard let c = params["c"], let communityId = GroupInvite.formDecode(c), let g = params["g"], let groupId = GroupInvite.formDecode(g),
              let s = params["s"], let secret = GroupInvite.base64UrlDecode(s), let a = params["a"], let admin = GroupInvite.base64UrlDecode(a)
        else { return nil }
        guard CommunityCodec.isValidId(communityId), GroupStateCodec.isValidGroupId(groupId), groupId != communityId,
              secret.count == 16, admin.count == 32 else { return nil }
        let name = params["n"].flatMap(GroupInvite.formDecode) ?? ""
        return CommunityLink(communityId: communityId, groupId: groupId, secret: secret.hex, adminKey: admin.hex,
                             name: GroupInvite.prefixUtf16(name, GroupInvite.nameMax).trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// Text zum Teilen, mit dem Link am Ende (R.string.community_invitation).
    public func invitationText() -> String {
        String(localized: "Tritt meiner MeshUp-Community „\(name)“ bei:\n\(toUri())")
    }
}
