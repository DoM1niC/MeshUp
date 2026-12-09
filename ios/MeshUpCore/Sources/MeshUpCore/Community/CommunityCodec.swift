import Foundation

/// Signierte Stände einer MeshUp-Community (mesh/protocol/CommunityState.kt): ID mit Gründer, kanonische Bodies der Formate 1 und 2,
/// Etiketten und Signaturen – ohne Regeln (die stehen in [CommunityAuth] und [CommunityRules]).
///
///     ID    = SHA-256("MeshUp-community-id/1" ‖ Gründer ‖ Zufall)[0..16) als UUID Version 8
///     sig   = XEdDSA(Admin, "MeshUp-community-state/1" ‖ body)
///     sig2  = XEdDSA(Admin, "MeshUp-community-state/2" ‖ body2)
///     cert  = XEdDSA(X, "MeshUp-community-admin/1" ‖ ID ‖ admin ‖ X)
///
/// Kanonisch wie bei Gruppen (GroupStateCodec): Maps und Listen mit bestimmter Länge, jedes Feld (null = F6), Bytes als
/// Byte-String; Admins nach Schlüssel, Gruppen nach ID, die Admins jeder Gruppe nach Schlüssel sortiert.
public enum CommunityCodec {
    public static let maxGroupThumbBytes = 4 * 1024
    public static let maxGroupThumbsTotal = 120 * 1024
    public static let maxGroups = 50
    public static let maxAdmins = 32
    public static let maxGroupAdmins = 8
    /// Länge der Prüfsumme eines Vorschaubilds (wie die Bilder der Gruppen: 16 Byte).
    public static let thumbHashSize = 16

    static let idLabel = Data("MeshUp-community-id/1".utf8)
    static let stateLabel = Data("MeshUp-community-state/1".utf8)
    static let stateLabel2 = Data("MeshUp-community-state/2".utf8)
    static let adminLabel = Data("MeshUp-community-admin/1".utf8)

    /// ID einer neuen Community mit Gründer [founder] und Zufall [nonce].
    public static func communityId(founder: Data, nonce: Data) -> String {
        precondition(founder.count == GroupStateCodec.keySize && nonce.count == GroupStateCodec.nonceSize, "Gründer 32 Byte, Zufall 16 Byte")
        var b = Crypto.sha256(idLabel, founder, nonce).bytes(0..<16)
        b[6] = (b[6] & 0x0f) | 0x80
        b[8] = (b[8] & 0x3f) | 0x80
        let c = Array(b.hex)
        return String(c[0..<8]) + "-" + String(c[8..<12]) + "-" + String(c[12..<16]) + "-" + String(c[16..<20]) + "-" + String(c[20...])
    }

    public static func isValidId(_ id: String) -> Bool { GroupStateCodec.isSignedId(id) }

    public static func binds(_ communityId: String, founder: Data?, nonce: Data?) -> Bool {
        guard let founder, let nonce, founder.count == GroupStateCodec.keySize, nonce.count == GroupStateCodec.nonceSize else { return false }
        return self.communityId(founder: founder, nonce: nonce) == communityId
    }

    /// Kanonischer Body nach Format [format] (1 oder 2) des Stands [c], gesetzt von Admin [by].
    public static func body(_ c: CommunityUpdate, by: Data, format: Int) -> Data {
        var w = CBORWriter()
        w.mapHeader(format >= 2 ? 11 : 10)
        w.text("format")
        w.int(Int64(format))
        w.text("communityId")
        w.text(c.communityId)
        w.text("version")
        w.int(c.version)
        w.text("by")
        w.bytes(by)
        w.text("name")
        w.text(c.name)
        w.text("description")
        if let d = c.description { w.text(d) } else { w.null() }
        w.text("admins")
        let admins = c.admins.sorted { GroupStateCodec.less($0.key, $1.key) }
        w.arrayHeader(admins.count)
        for m in admins {
            w.mapHeader(3)
            w.text("key")
            w.bytes(m.key)
            w.text("name")
            w.text(m.name)
            w.text("nodes")
            w.arrayHeader(m.nodes.count)
            for n in m.nodes { w.text(n) }
        }
        w.text("announcement")
        w.text(c.announcement)
        w.text("groups")
        let groups = c.groups.sorted { $0.groupId < $1.groupId }
        w.arrayHeader(groups.count)
        for g in groups {
            w.mapHeader(format >= 2 ? 5 : 4)
            w.text("groupId")
            w.text(g.groupId)
            w.text("name")
            w.text(g.name)
            w.text("admins")
            let keys = g.admins.sorted(by: GroupStateCodec.less)
            w.arrayHeader(keys.count)
            for k in keys { w.bytes(k) }
            w.text("members")
            w.int(Int64(g.members))
            if format >= 2 {
                w.text("avatarHash")
                w.optionalBytes(g.avatarHash)
            }
        }
        w.text("avatarHash")
        w.optionalBytes(c.avatarHash)
        if format >= 2 {
            w.text("dissolved")
            w.bool(c.dissolved)
        }
        return w.data
    }

    /// Was die Signatur des Formats [format] signiert: Etikett ‖ Body.
    public static func stateMessage(_ c: CommunityUpdate, by: Data, format: Int) -> Data {
        (format >= 2 ? stateLabel2 : stateLabel) + body(c, by: by, format: format)
    }

    /// Trägt der Stand etwas aus Format 2 (aufgelöst, Vorschaubilder der Gruppen, sig2)? Dann muss sig2 stimmen.
    public static func needsFormat2(_ c: CommunityUpdate) -> Bool {
        c.dissolved || c.groups.contains { $0.avatarHash != nil } || c.auth?.sig2 != nil
    }

    /// Was eine Ernennung in einer Community signiert: feste Länge (Etikett, 16 + 32 + 32 Byte).
    public static func certMessage(_ communityId: String, admin: Data, by: Data) -> Data {
        adminLabel + GroupStateCodec.idBytes(communityId) + admin + by
    }

    public static func signState(_ c: CommunityUpdate, by: Data, keys: KeyPair, format: Int, random: Data = Crypto.randomBytes(64)) throws -> Data {
        try XEdDSA.sign(privateKey: keys.privateKey, message: stateMessage(c, by: by, format: format), random: random)
    }

    /// [by] ernennt [admin] zum Admin der Community – signiert mit [keys] (by selbst).
    public static func cert(_ communityId: String, admin: Data, by: Data, keys: KeyPair, random: Data = Crypto.randomBytes(64)) throws -> AdminCert {
        AdminCert(admin: admin, by: by, signer: keys.publicKey == by ? nil : keys.publicKey,
                  sig: try XEdDSA.sign(privateKey: keys.privateKey, message: certMessage(communityId, admin: admin, by: by), random: random))
    }
}

/// Community-Stände prüfen und signieren (GroupAuth.verifyCommunity/signCommunity der App) – mit dem Ernennungs-Prüfer der Gruppen,
/// aber eigenem Etikett: Eine Ernennung in einer Gruppe taugt nie für eine Community. Wie bei Gruppen erkennt iOS Stände, die ein
/// Zweitgerät eines Admins signiert hat, nicht an (keine Gerätelisten).
public enum CommunityAuth {
    /// Prüft Stand [c]; [chain] = auch die Kette bis zum Gründer verlangen.
    public static func verify(_ c: CommunityUpdate, chain: Bool) -> GroupAuth.Check {
        guard let a = c.auth else { return .invalid("unsigniert") }
        guard let by = a.by else { return .invalid("ohne Admin") }
        guard a.sig != nil else { return .invalid("ohne Signatur") }
        guard by.count == GroupStateCodec.keySize else { return .invalid("Länge") }
        if let s = a.signer, s.count != GroupStateCodec.keySize { return .invalid("Länge des Geräts") }
        guard GroupStateCodec.isSignedId(c.communityId) else { return .invalid("keine signierte Community-ID") }
        guard CommunityCodec.binds(c.communityId, founder: a.founder, nonce: a.nonce) else { return .invalid("Gründer passt nicht zur Community-ID") }
        if a.certs.count > GroupAuth.maxCerts || a.lists.count > GroupAuth.maxLists { return .invalid("zu viele Ernennungen") }
        if let problem = structureProblem(c) { return .invalid(problem) }
        guard c.admins.contains(where: { $0.key == by }) else { return .invalid("kein Admin im eigenen Stand") }
        let verifier = GroupAuth.Verifier(groupId: c.communityId, certs: a.certs, budget: GroupAuth.maxChecks, label: CommunityCodec.adminLabel, lists: a.lists)
        let signer = a.signer.flatMap { $0 == by ? nil : $0 }
        if let signer, !verifier.deviceOf(account: by, device: signer) { return .invalid("Gerät gehört nicht zum Admin") }
        var required: [(Data?, Int)] = [(a.sig, 1)]
        if CommunityCodec.needsFormat2(c) { required.append((a.sig2, 2)) }
        for (sig, format) in required {
            guard let sig else { return .invalid("ohne Signatur (Format 2)") }
            guard sig.count == XEdDSA.signatureSize else { return .invalid("Länge") }
            guard XEdDSA.verify(publicKey: signer ?? by, message: CommunityCodec.stateMessage(c, by: by, format: format), signature: sig) else {
                return .invalid("Signatur ungültig")
            }
        }
        if chain && verifier.chain(admin: by, founder: a.founder) == nil { return .invalid("keine Kette von Ernennungen bis zum Gründer") }
        return .valid(by: by.hex, chained: chain)
    }

    /// Aufbau eines Community-Stands (communityStructureProblem): Admins 32 Byte, nicht doppelt, 1…32; Ankündigungsgruppe und
    /// Gruppen mit signierter ID, keine doppelt; höchstens 50 Gruppen mit je höchstens 8 Admins; Vorschaubild-Hash 16 Byte.
    public static func structureProblem(_ c: CommunityUpdate) -> String? {
        if c.admins.contains(where: { $0.key.count != GroupStateCodec.keySize }) { return "Schlüssellänge" }
        if Set(c.admins.map(\.key.hex)).count != c.admins.count { return "Admin doppelt" }
        if c.admins.isEmpty || c.admins.count > CommunityCodec.maxAdmins { return "Zahl der Admins" }
        if !GroupStateCodec.isSignedId(c.announcement) { return "Ankündigungsgruppe" }
        if c.groups.count > CommunityCodec.maxGroups { return "zu viele Gruppen" }
        let ids = c.groups.map(\.groupId)
        if Set(ids).count != ids.count || ids.contains(c.announcement) { return "Gruppe doppelt" }
        if ids.contains(where: { !GroupStateCodec.isSignedId($0) }) { return "Gruppen-ID" }
        if c.groups.contains(where: { g in g.admins.count > CommunityCodec.maxGroupAdmins || g.admins.contains { $0.count != GroupStateCodec.keySize } }) {
            return "Admins einer Gruppe"
        }
        if c.groups.contains(where: { g in g.avatarHash.map { $0.count != CommunityCodec.thumbHashSize } ?? false }) { return "Vorschaubild einer Gruppe" }
        if let d = c.description, d.utf16.count > GroupStateCodec.maxDescription { return "Beschreibung zu lang" }
        return nil
    }

    /// Ergebnis von [sign]: Stand mit Signaturen, was dieses Gerät danach an Ernennungen weiß, Admins ohne Kette.
    public struct Signed: Sendable {
        public var update: CommunityUpdate
        public var certs: [AdminCert]
        public var unchained: [String]
    }

    /// Stand [c] als Admin (Konto [keys]) signieren – wie GroupAuth.signCommunity der App: Ketten aller Admins mitschicken, Admins
    /// ohne Kette selbst ernennen (sofern man selbst eine hat), dann sig und sig2. nil = keine Community-ID, Gründer passt nicht
    /// oder man ist im Stand kein Admin.
    public static func sign(_ c: CommunityUpdate, founder: Data, nonce: Data, keys: KeyPair, known: [AdminCert],
                            random: () -> Data = { Crypto.randomBytes(64) }) throws -> Signed? {
        guard CommunityCodec.isValidId(c.communityId), CommunityCodec.binds(c.communityId, founder: founder, nonce: nonce) else { return nil }
        let by = keys.publicKey
        guard c.admins.contains(where: { $0.key == by }) else { return nil }
        var certs = [AdminCert]()
        var seen = Set<Data>()
        for cert in known {
            let own = cert.by == by && cert.signer != nil
                ? try CommunityCodec.cert(c.communityId, admin: cert.admin, by: by, keys: keys, random: random()) : cert
            if seen.insert(own.sig).inserted { certs.append(own) }
        }
        let verifier = GroupAuth.Verifier(groupId: c.communityId, certs: certs, budget: Int.max, label: CommunityCodec.adminLabel)
        let ownChain = verifier.chain(admin: by, founder: founder)
        var chains = [(String, AdminCert)]()
        var unchained = [String]()
        for admin in c.admins.map(\.key).sorted(by: GroupStateCodec.less) {
            var chain = verifier.chain(admin: admin, founder: founder)
            if chain == nil, let ownChain, admin != by {
                let issued = try CommunityCodec.cert(c.communityId, admin: admin, by: by, keys: keys, random: random())
                certs.append(issued)
                verifier.trust(issued)
                chain = [issued] + ownChain
            }
            if let chain {
                for cert in chain where !chains.contains(where: { $0.0 == cert.sig.hex }) { chains.append((cert.sig.hex, cert)) }
            } else {
                unchained.append(admin.hex)
            }
        }
        var bare = c
        bare.auth = nil
        var auth = GroupAuthInfo(founder: founder, nonce: nonce, by: by, signer: nil, certs: Array(chains.map(\.1).prefix(GroupAuth.maxCerts)), lists: [])
        auth.sig = try CommunityCodec.signState(bare, by: by, keys: keys, format: 1, random: random())
        auth.sig2 = try CommunityCodec.signState(bare, by: by, keys: keys, format: 2, random: random())
        var signed = c
        signed.auth = auth
        return Signed(update: signed, certs: certs, unchained: unchained)
    }
}
