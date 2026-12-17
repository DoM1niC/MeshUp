import Foundation

/// Was ein Gerät über die Vertrauensdaten einer Gruppe weiß (groups/GroupTrust.kt; Tabelle group_trust, hier JSON).
///
/// In Gruppen mit signierter ID: Gründer und Zufall der ID, die Ernennungen der Admins und die Gerätelisten, die sie brauchen
/// (Ernennungen, die ein Zweitgerät eines Admins signiert hat) – damit signiert das Gerät, sobald es Admin ist. In allen Gruppen
/// außerdem, wer den geltenden Stand gesetzt hat ([lastBy]) und vor wem schon gewarnt wurde ([warned]).
public struct GroupTrust: Codable, Equatable, Sendable {
    public static let maxWarned = 32

    public var founder: Data?
    public var nonce: Data?
    public var certs: [AdminCert] = []
    /// Gerätelisten der Konten, deren Geräte Ernennungen signiert haben (fehlt in früher gespeicherten Ständen).
    public var lists: [SignedDeviceList] = []
    /// Admin (Hex), von dem der geltende Stand kam; nil = unbekannt.
    public var lastBy: String?
    /// Absender widersprüchlicher Stände, vor denen schon gewarnt wurde (Hex).
    public var warned: [String] = []
    /// Zuletzt angenommener, von einem Admin signierter Stand (Payload-Kodierung, ohne Bilder und Geheimnis) – ein Moderator legt
    /// ihn neuen Mitgliedern bei.
    public var adminState: Data?
    /// Von einem Moderator aufgenommen: wer (Hex) und mit welcher Version der Aktion.
    public var admittedBy: String?
    public var admittedVersion: Int64 = 0

    public init(founder: Data? = nil, nonce: Data? = nil, certs: [AdminCert] = [], lists: [SignedDeviceList] = [], lastBy: String? = nil) {
        self.founder = founder
        self.nonce = nonce
        self.certs = certs
        self.lists = lists
        self.lastBy = lastBy
    }

    private enum CodingKeys: String, CodingKey {
        case founder, nonce, certs, lists, lastBy, warned, adminState, admittedBy, admittedVersion
    }

    /// Früher gespeicherte Stände kennen [lists] noch nicht.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        founder = try c.decodeIfPresent(Data.self, forKey: .founder)
        nonce = try c.decodeIfPresent(Data.self, forKey: .nonce)
        certs = try c.decodeIfPresent([AdminCert].self, forKey: .certs) ?? []
        lists = try c.decodeIfPresent([SignedDeviceList].self, forKey: .lists) ?? []
        lastBy = try c.decodeIfPresent(String.self, forKey: .lastBy)
        warned = try c.decodeIfPresent([String].self, forKey: .warned) ?? []
        adminState = try c.decodeIfPresent(Data.self, forKey: .adminState)
        admittedBy = try c.decodeIfPresent(String.self, forKey: .admittedBy)
        admittedVersion = try c.decodeIfPresent(Int64.self, forKey: .admittedVersion) ?? 0
    }

    /// Steht die Bestätigung einer Aufnahme durch einen Admin noch aus?
    public func admissionOpen(adminStateVersion: Int64?) -> Bool { admittedBy != nil && (adminStateVersion ?? 0) < admittedVersion }

    public func anchored(_ groupId: String) -> Bool { GroupStateCodec.binds(groupId, founder: founder, nonce: nonce) }

    /// Vertrauensdaten aus einem angenommenen Stand dazunehmen (Admins als Hex): Gründer und Zufall, falls sie zur ID passen;
    /// Ernennungen und Gerätelisten vereinigt, dann auf das Nötige gekürzt.
    public func adopt(_ groupId: String, auth: GroupAuthInfo?, admins: Set<String>) -> GroupTrust {
        guard let auth, GroupStateCodec.binds(groupId, founder: auth.founder, nonce: auth.nonce) else { return pruned(admins) }
        var r = self
        if !anchored(groupId) {
            r.founder = auth.founder
            r.nonce = auth.nonce
        }
        r.certs = Array(auth.certs.prefix(GroupAuth.maxCerts)) + certs
        r.lists = Array(auth.lists.prefix(GroupAuth.maxLists)) + lists
        return r.pruned(admins)
    }

    /// Nur die Vertrauensdaten ohne Signatur (GroupTrust.info der App) – etwa für die eigenen Geräte; nil ohne Gründer.
    public func info() -> GroupAuthInfo? {
        guard let founder, let nonce else { return nil }
        return GroupAuthInfo(founder: founder, nonce: nonce, certs: certs, lists: lists)
    }

    /// Nur Ernennungen, die von einem Admin aus rückwärts erreichbar sind (ungeprüft), je Ernennung einmal, vom Konto selbst
    /// signierte vor denen eines Geräts; Gerätelisten nur der Konten, deren Geräte darin signiert haben, die neuesten zuerst.
    public func pruned(_ admins: Set<String>) -> GroupTrust {
        var seenSig = Set<Data>()
        let bySig = certs.filter { seenSig.insert($0.sig).inserted }
        let ordered = bySig.filter { $0.signer == nil } + bySig.filter { $0.signer != nil }
        var seenPair = Set<String>()
        let unique = ordered.filter { seenPair.insert($0.admin.hex + "/" + $0.by.hex).inserted }
        var byAdmin = [String: [AdminCert]]()
        for c in unique { byAdmin[c.admin.hex, default: []].append(c) }
        var reached = Set<String>()
        var keep = [AdminCert]()
        var keepSigs = Set<Data>()
        var queue = admins.sorted()
        var head = 0
        while head < queue.count {
            let key = queue[head]
            head += 1
            if !reached.insert(key).inserted { continue }
            for c in byAdmin[key] ?? [] {
                if keepSigs.insert(c.sig).inserted { keep.append(c) }
                queue.append(c.by.hex)
            }
        }
        var r = self
        r.certs = Array(keep.prefix(GroupAuth.maxCerts))
        let deviceAccounts = Set(r.certs.filter { $0.signer != nil }.map(\.by))
        var seenList = Set<Data>()
        let kept = lists.filter { seenList.insert($0.sig).inserted }
            .compactMap { l in (try? DeviceListBody.decode(l.body)).map { ($0, l) } }
            .filter { deviceAccounts.contains($0.0.account) }
        // Stabil absteigend nach Version (wie sortedByDescending der App).
        r.lists = Array(kept.enumerated().sorted { a, b in
            a.element.0.version != b.element.0.version ? a.element.0.version > b.element.0.version : a.offset < b.offset
        }.map(\.element.1).prefix(GroupAuth.maxLists))
        return r
    }

    public func warnedAbout(_ key: String) -> GroupTrust {
        var r = self
        r.warned = Array((warned.filter { $0 != key } + [key]).suffix(Self.maxWarned))
        return r
    }

    public func encode() -> Data { (try? JSONEncoder().encode(self)) ?? Data() }

    public static func decode(_ data: Data?) -> GroupTrust? {
        guard let data, !data.isEmpty else { return nil }
        return try? JSONDecoder().decode(GroupTrust.self, from: data)
    }
}
