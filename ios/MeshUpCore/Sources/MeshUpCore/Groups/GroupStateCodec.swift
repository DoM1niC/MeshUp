import Foundation

/// Signierte Gruppenstände (mesh/protocol/GroupState.kt): Gruppen-ID mit Gründer, kanonische Bodies der Formate 1–4 und der
/// Moderation, Etiketten und Signaturen – ohne Regeln (die stehen in [GroupAuth]).
///
/// Kanonisch heißt wie `Cbor { encodeDefaults = true; useDefiniteLengthEncoding = true; alwaysUseByteString = true }`: Maps
/// und Listen mit bestimmter Länge, jedes Feld (null = F6), jedes ByteArray als Byte-String, Ganzzahlen so kurz wie möglich.
/// Listen von Schlüsseln und Mitgliedern sind nach Schlüssel sortiert (vorzeichenlos, Byte für Byte); Texte und Nodes bleiben,
/// wie sie im Stand stehen.
public enum GroupStateCodec {
    public static let format = 1
    public static let nonceSize = 16
    public static let keySize = 32
    /// Längste Beschreibung (Zeichen, UTF-16 wie Kotlins String.length).
    public static let maxDescription = 2048

    static let idLabel = Data("MeshUp-group-id/1".utf8)
    static let stateLabels = [1: Data("MeshUp-group-state/1".utf8), 2: Data("MeshUp-group-state/2".utf8),
                              3: Data("MeshUp-group-state/3".utf8), 4: Data("MeshUp-group-state/4".utf8)]
    static let modLabel = Data("MeshUp-group-mod/1".utf8)
    static let adminLabel = Data("MeshUp-group-admin/1".utf8)

    /// ID einer neuen, signierten Gruppe mit Gründer [founder] und Zufall [nonce]: UUID Version 8 aus SHA-256.
    public static func groupId(founder: Data, nonce: Data) -> String {
        precondition(founder.count == keySize && nonce.count == nonceSize, "Gründer 32 Byte, Zufall 16 Byte")
        var b = Crypto.sha256(idLabel, founder, nonce).bytes(0..<16)
        b[6] = (b[6] & 0x0f) | 0x80
        b[8] = (b[8] & 0x3f) | 0x80
        let h = b.hex
        let c = Array(h)
        return String(c[0..<8]) + "-" + String(c[8..<12]) + "-" + String(c[12..<16]) + "-" + String(c[16..<20]) + "-" + String(c[20...])
    }

    /// Gruppen-IDs sind kleingeschriebene UUIDs (GroupInvite.isValidGroupId) – so kollidieren sie nie mit einem Schlüssel.
    public static func isValidGroupId(_ id: String) -> Bool {
        let u = Array(id.utf8)
        guard u.count == 36 else { return false }
        for (i, c) in u.enumerated() {
            if i == 8 || i == 13 || i == 18 || i == 23 {
                if c != UInt8(ascii: "-") { return false }
            } else if !((48...57).contains(c) || (97...102).contains(c)) {
                return false
            }
        }
        return true
    }

    /// Neue Gruppe mit signierten Ständen (Version 8, RFC-Variante)? Ältere Gruppen haben zufällige IDs (Version 4).
    public static func isSignedId(_ id: String) -> Bool {
        guard isValidGroupId(id) else { return false }
        let u = Array(id.utf8)
        return u[14] == UInt8(ascii: "8") && "89ab".utf8.contains(u[19])
    }

    /// Passen Gründer und Zufall zur ID?
    public static func binds(_ groupId: String, founder: Data?, nonce: Data?) -> Bool {
        guard let founder, let nonce, founder.count == keySize, nonce.count == nonceSize else { return false }
        return self.groupId(founder: founder, nonce: nonce) == groupId
    }

    /// Die 16 Byte einer gültigen Gruppen-ID.
    public static func idBytes(_ groupId: String) -> Data {
        Data(hex: groupId.replacingOccurrences(of: "-", with: "")) ?? Data()
    }

    /// Vorzeichenlos, Byte für Byte (DeviceListCodec.compareBytes); kürzere zuerst bei gleichem Anfang.
    static func less(_ a: Data, _ b: Data) -> Bool {
        for (x, y) in zip(a, b) where x != y { return x < y }
        return a.count < b.count
    }

    // ---------------------------------------------------------------- Bodies

    /// Kanonischer Body nach Format [format] (1–4) des Stands [u], gesetzt von Admin [by].
    public static func body(_ u: GroupUpdate, by: Data, format: Int) -> Data {
        var w = CBORWriter()
        let count = [1: 12, 2: 15, 3: 16, 4: 17][format] ?? 12
        w.mapHeader(count)
        w.text("format")
        w.int(Int64(format))
        w.text("groupId")
        w.text(u.groupId)
        w.text("version")
        w.int(u.version)
        w.text("by")
        w.bytes(by)
        w.text("name")
        w.text(u.name)
        w.text("members")
        writeMembers(u.members, &w)
        w.text("admins")
        writeKeys(u.admins, &w)
        w.text("anonymous")
        writeKeys(u.anonymous, &w)
        w.text("banned")
        writeMembers(u.banned, &w)
        w.text("avatarHash")
        w.optionalBytes(u.avatarHash)
        w.text("bannerHash")
        w.optionalBytes(u.bannerHash)
        w.text("pinAdminsOnly")
        w.optionalBool(u.pinAdminsOnly)
        if format >= 2 {
            w.text("description")
            if let d = u.description { w.text(d) } else { w.null() }
            w.text("announce")
            w.optionalBool(u.announce)
            w.text("communityId")
            if let c = u.communityId { w.text(c) } else { w.null() }
        }
        if format >= 3 {
            w.text("calls")
            w.optionalBool(u.calls)
        }
        if format >= 4 {
            w.text("moderators")
            if let m = u.moderators { writeKeys(m, &w) } else { w.null() }
        }
        return w.data
    }

    /// Was die Signatur des Formats [format] signiert: Etikett ‖ Body.
    public static func stateMessage(_ u: GroupUpdate, by: Data, format: Int) -> Data {
        stateLabels[format]! + body(u, by: by, format: format)
    }

    /// Trägt [u] Felder von Format 2 bzw. schon sig2?
    public static func needsFormat2(_ u: GroupUpdate) -> Bool {
        u.description != nil || u.announce != nil || u.communityId != nil || u.auth?.sig2 != nil
    }

    public static func needsFormat3(_ u: GroupUpdate) -> Bool { u.calls != nil || u.auth?.sig3 != nil }

    public static func needsFormat4(_ u: GroupUpdate) -> Bool { u.moderators != nil || u.auth?.sig4 != nil }

    /// Kanonischer Body einer Moderations-Aktion (ohne Signatur, Gerätelisten, Stand und Geheimnis) – `by` steht nach `version`.
    public static func moderationBody(_ m: GroupModeration) -> Data {
        var w = CBORWriter()
        w.mapHeader(10)
        w.text("format")
        w.int(1)
        w.text("groupId")
        w.text(m.groupId)
        w.text("base")
        w.int(m.base)
        w.text("version")
        w.int(m.version)
        w.text("by")
        w.bytes(m.by)
        w.text("remove")
        writeKeys(m.remove, &w)
        w.text("ban")
        writeMembers(m.ban, &w)
        w.text("unban")
        writeKeys(m.unban, &w)
        w.text("add")
        writeMembers(m.add, &w)
        w.text("anonymous")
        writeKeys(m.anonymous, &w)
        return w.data
    }

    public static func moderationMessage(_ m: GroupModeration) -> Data { modLabel + moderationBody(m) }

    /// Was eine Ernennung signiert: feste Länge (Etikett, 16 + 32 + 32 Byte).
    public static func certMessage(_ groupId: String, admin: Data, by: Data) -> Data {
        adminLabel + idBytes(groupId) + admin + by
    }

    private static func writeKeys(_ keys: [Data], _ w: inout CBORWriter) {
        let sorted = keys.sorted(by: less)
        w.arrayHeader(sorted.count)
        for k in sorted { w.bytes(k) }
    }

    private static func writeMembers(_ members: [GroupMember], _ w: inout CBORWriter) {
        let sorted = members.sorted { less($0.key, $1.key) }
        w.arrayHeader(sorted.count)
        for m in sorted {
            w.mapHeader(3)
            w.text("key")
            w.bytes(m.key)
            w.text("name")
            w.text(m.name)
            w.text("nodes")
            w.arrayHeader(m.nodes.count)
            for n in m.nodes { w.text(n) }
        }
    }

    // ---------------------------------------------------------------- Signieren

    /// Signatur des Formats [format] über [u] als Admin [by] mit [keys] (by selbst bzw. ein Gerät von by).
    public static func signState(_ u: GroupUpdate, by: Data, keys: KeyPair, format: Int, random: Data = Crypto.randomBytes(64)) throws -> Data {
        try XEdDSA.sign(privateKey: keys.privateKey, message: stateMessage(u, by: by, format: format), random: random)
    }

    /// [by] ernennt [admin] – signiert mit [keys]; signiert ein anderes Gerät als by, steht es in [AdminCert.signer].
    public static func cert(_ groupId: String, admin: Data, by: Data, keys: KeyPair, random: Data = Crypto.randomBytes(64)) throws -> AdminCert {
        AdminCert(admin: admin, by: by, signer: keys.publicKey == by ? nil : keys.publicKey,
                  sig: try XEdDSA.sign(privateKey: keys.privateKey, message: certMessage(groupId, admin: admin, by: by), random: random))
    }
}

extension CBORWriter {
    /// Kopf einer Map bzw. Liste mit bestimmter Länge (kanonische Bodies).
    mutating func mapHeader(_ count: Int) { head(5, UInt64(count)) }

    mutating func arrayHeader(_ count: Int) { head(4, UInt64(count)) }

    mutating func optionalBytes(_ b: Data?) {
        if let b { bytes(b) } else { null() }
    }

    mutating func optionalBool(_ b: Bool?) {
        if let b { bool(b) } else { null() }
    }
}
