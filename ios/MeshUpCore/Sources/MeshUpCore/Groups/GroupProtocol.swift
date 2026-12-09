import Foundation

// Gruppen auf dem Draht (mesh/protocol/Payload.kt, GroupState.kt): Gruppenstand, Moderation, Beitritt, Absage, Verlassen – kodiert
// wie kotlinx (Codec.cbor): Maps unbestimmter Länge, Felder in Deklarationsreihenfolge, Vorgabewerte fehlen. ByteArray ohne
// @ByteString als Zahlenliste (Schlüssel, Prüfsummen, Einladungsgeheimnis im Stand), mit @ByteString als Byte-String
// (Vertrauensdaten, Moderator, via). Gelesen wird beides; die Felder bleiben genau so, wie sie kamen – die Signaturen gelten über
// die gelesenen Werte (nichts kürzen oder vereinheitlichen, bevor geprüft ist).

/// Mitglied bzw. Sperre (GroupMember): Schlüssel 32 Byte, Name, Mesh-Nodes laut Admin (nie für anonyme).
public struct GroupMember: Equatable, Sendable, Codable, Hashable {
    public var key: Data
    public var name: String
    public var nodes: [String]

    public init(key: Data, name: String, nodes: [String] = []) {
        self.key = key
        self.name = name
        self.nodes = nodes
    }

    init(_ o: KotlinxObject) throws {
        guard let key = try o.bytes("key") else { throw CBORError("\(o.context).key fehlt") }
        self.key = key
        name = try o.requiredString("name")
        nodes = try o.stringList("nodes") ?? []
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("key")
        w.intBytes(key)
        w.text("name")
        w.text(name)
        if !nodes.isEmpty {
            w.text("nodes")
            w.textList(nodes)
        }
        w.end()
    }

    static func readList(_ items: [CBOR]?, context: String) throws -> [GroupMember] {
        try (items ?? []).map { try GroupMember(KotlinxObject($0, context: context)) }
    }

    static func writeList(_ items: [GroupMember], _ w: inout CBORWriter) {
        w.startArray()
        for m in items { m.write(&w) }
        w.end()
    }
}

/// Ernennung (AdminCert): [by] ernennt [admin]; [signer] = Gerät von by, das signiert hat (nil = by selbst).
public struct AdminCert: Equatable, Sendable, Codable, Hashable {
    public var admin: Data
    public var by: Data
    public var signer: Data?
    public var sig: Data

    public init(admin: Data, by: Data, signer: Data? = nil, sig: Data) {
        self.admin = admin
        self.by = by
        self.signer = signer
        self.sig = sig
    }

    init(_ o: KotlinxObject) throws {
        guard let admin = try o.bytes("admin"), let by = try o.bytes("by"), let sig = try o.bytes("sig") else {
            throw CBORError("\(o.context): Ernennung unvollständig")
        }
        self.admin = admin
        self.by = by
        signer = try o.bytes("signer")
        self.sig = sig
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("admin")
        w.bytes(admin)
        w.text("by")
        w.bytes(by)
        if let signer {
            w.text("signer")
            w.bytes(signer)
        }
        w.text("sig")
        w.bytes(sig)
        w.end()
    }
}

/// Von einem Konto signierte Geräteliste (SignedDeviceList) – iOS prüft sie nicht (kein Mehrgeräte-Port), reicht sie aber weiter.
public struct SignedDeviceList: Equatable, Sendable, Codable, Hashable {
    public var body: Data
    public var sig: Data

    public init(body: Data, sig: Data) {
        self.body = body
        self.sig = sig
    }

    init(_ o: KotlinxObject) throws {
        guard let body = try o.bytes("body"), let sig = try o.bytes("sig") else { throw CBORError("\(o.context): Geräteliste unvollständig") }
        self.body = body
        self.sig = sig
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("body")
        w.bytes(body)
        w.text("sig")
        w.bytes(sig)
        w.end()
    }
}

/// Vertrauensdaten eines signierten Stands (GroupAuthInfo): Gründer und Zufall der ID, setzender Admin, Signaturen der Formate 1–4,
/// Ernennungen bis zum Gründer.
public struct GroupAuthInfo: Equatable, Sendable, Codable {
    public var founder: Data
    public var nonce: Data
    public var by: Data?
    public var signer: Data?
    public var sig: Data?
    public var certs: [AdminCert] = []
    public var lists: [SignedDeviceList] = []
    public var sig2: Data?
    public var sig3: Data?
    public var sig4: Data?

    public init(founder: Data, nonce: Data, by: Data? = nil, signer: Data? = nil, sig: Data? = nil, certs: [AdminCert] = [], lists: [SignedDeviceList] = [],
                sig2: Data? = nil, sig3: Data? = nil, sig4: Data? = nil) {
        self.founder = founder
        self.nonce = nonce
        self.by = by
        self.signer = signer
        self.sig = sig
        self.certs = certs
        self.lists = lists
        self.sig2 = sig2
        self.sig3 = sig3
        self.sig4 = sig4
    }

    init(_ o: KotlinxObject) throws {
        guard let founder = try o.bytes("founder"), let nonce = try o.bytes("nonce") else { throw CBORError("\(o.context): Gründer fehlt") }
        self.founder = founder
        self.nonce = nonce
        by = try o.bytes("by")
        signer = try o.bytes("signer")
        sig = try o.bytes("sig")
        certs = try (o.list("certs") ?? []).map { try AdminCert(KotlinxObject($0, context: "\(o.context).certs")) }
        lists = try (o.list("lists") ?? []).map { try SignedDeviceList(KotlinxObject($0, context: "\(o.context).lists")) }
        sig2 = try o.bytes("sig2")
        sig3 = try o.bytes("sig3")
        sig4 = try o.bytes("sig4")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("founder")
        w.bytes(founder)
        w.text("nonce")
        w.bytes(nonce)
        if let by {
            w.text("by")
            w.bytes(by)
        }
        if let signer {
            w.text("signer")
            w.bytes(signer)
        }
        if let sig {
            w.text("sig")
            w.bytes(sig)
        }
        if !certs.isEmpty {
            w.text("certs")
            w.startArray()
            for c in certs { c.write(&w) }
            w.end()
        }
        if !lists.isEmpty {
            w.text("lists")
            w.startArray()
            for l in lists { l.write(&w) }
            w.end()
        }
        for (name, value) in [("sig2", sig2), ("sig3", sig3), ("sig4", sig4)] {
            if let value {
                w.text(name)
                w.bytes(value)
            }
        }
        w.end()
    }
}

/// Vollständiger Gruppenstand (Payload.GroupUpdate, „group“). Nur Admins setzen ihn; in Gruppen mit signierter ID gilt er nur mit
/// gültiger Signatur ([auth], GroupAuth). [community] = beigelegter Community-Stand (nicht von der Gruppe signiert, Community/).
public struct GroupUpdate: Equatable, Sendable {
    public var groupId: String
    public var name: String
    public var members: [GroupMember]
    public var admins: [Data]
    public var version: Int64
    public var anonymous: [Data] = []
    public var banned: [GroupMember] = []
    /// Einladungsgeheimnis (16 Byte) – nur an Admins und Moderatoren.
    public var invite: Data?
    public var avatarHash: Data?
    public var avatar: Data?
    public var bannerHash: Data?
    public var banner: Data?
    public var pinAdminsOnly: Bool?
    public var auth: GroupAuthInfo?
    // Format 2
    public var description: String?
    public var announce: Bool?
    public var communityId: String?
    /// Nicht Teil der Signatur der Gruppe: beigelegter Community-Stand (selbst signiert) für neue Mitglieder.
    public var community: CommunityUpdate?
    // Format 3
    public var calls: Bool?
    // Format 4
    public var moderators: [Data]?

    public init(groupId: String, name: String, members: [GroupMember], admins: [Data], version: Int64) {
        self.groupId = groupId
        self.name = name
        self.members = members
        self.admins = admins
        self.version = version
    }

    init(_ o: KotlinxObject) throws {
        groupId = try o.requiredString("groupId")
        name = try o.requiredString("name")
        guard let members = try o.list("members") else { throw CBORError("\(o.context).members fehlt") }
        self.members = try GroupMember.readList(members, context: "\(o.context).members")
        guard let admins = try o.list("admins") else { throw CBORError("\(o.context).admins fehlt") }
        self.admins = try admins.map { try KotlinxObject.bytes($0, context: "\(o.context).admins") }
        version = try o.requiredInt64("version")
        anonymous = try (o.list("anonymous") ?? []).map { try KotlinxObject.bytes($0, context: "\(o.context).anonymous") }
        banned = try GroupMember.readList(o.list("banned"), context: "\(o.context).banned")
        invite = try o.bytes("invite")
        avatarHash = try o.bytes("avatarHash")
        avatar = try o.bytes("avatar")
        bannerHash = try o.bytes("bannerHash")
        banner = try o.bytes("banner")
        pinAdminsOnly = try o.bool("pinAdminsOnly")
        auth = try o.object("auth").map(GroupAuthInfo.init)
        description = try o.string("description")
        announce = try o.bool("announce")
        communityId = try o.string("communityId")
        community = try o.object("community").map(CommunityUpdate.init)
        calls = try o.bool("calls")
        moderators = try o.list("moderators").map { try $0.map { try KotlinxObject.bytes($0, context: "\(o.context).moderators") } }
    }

    /// Als Map (ohne [Typ, Map]-Hülle) – so steht er auch in groupmod.state und join.proof.
    func writeMap(_ w: inout CBORWriter) {
        w.startMap()
        writeFields(&w)
        w.end()
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("groupId")
        w.text(groupId)
        w.text("name")
        w.text(name)
        w.text("members")
        GroupMember.writeList(members, &w)
        w.text("admins")
        GroupUpdate.writeKeys(admins, &w)
        w.text("version")
        w.int(version)
        if !anonymous.isEmpty {
            w.text("anonymous")
            GroupUpdate.writeKeys(anonymous, &w)
        }
        if !banned.isEmpty {
            w.text("banned")
            GroupMember.writeList(banned, &w)
        }
        for (name, value) in [("invite", invite), ("avatarHash", avatarHash), ("avatar", avatar), ("bannerHash", bannerHash), ("banner", banner)] {
            if let value {
                w.text(name)
                w.intBytes(value)
            }
        }
        if let pinAdminsOnly {
            w.text("pinAdminsOnly")
            w.bool(pinAdminsOnly)
        }
        if let auth {
            w.text("auth")
            auth.write(&w)
        }
        w.optionalText("description", description)
        if let announce {
            w.text("announce")
            w.bool(announce)
        }
        w.optionalText("communityId", communityId)
        if let community {
            w.text("community")
            community.writeMap(&w)
        }
        if let calls {
            w.text("calls")
            w.bool(calls)
        }
        if let moderators {
            w.text("moderators")
            GroupUpdate.writeKeys(moderators, &w)
        }
    }

    /// Liste von Schlüsseln ohne @ByteString: je Schlüssel eine Zahlenliste.
    static func writeKeys(_ keys: [Data], _ w: inout CBORWriter) {
        w.startArray()
        for k in keys { w.intBytes(k) }
        w.end()
    }
}

/// Moderations-Aktion (Payload.GroupModeration, „groupmod“, docs/gruppen-moderatoren.md): signiert vom Moderator [by].
public struct GroupModeration: Equatable, Sendable {
    public var groupId: String
    public var base: Int64
    public var version: Int64
    public var remove: [Data] = []
    public var ban: [GroupMember] = []
    public var unban: [Data] = []
    public var add: [GroupMember] = []
    public var anonymous: [Data] = []
    public var by: Data
    public var signer: Data?
    public var sig: Data
    public var lists: [SignedDeviceList] = []
    /// Admin-signierter Stand für neue Mitglieder (als Map ohne Hülle).
    public var state: GroupUpdate?
    /// Einladungsgeheimnis nur für Moderatoren – hier als Byte-String (anders als im Gruppenstand).
    public var invite: Data?

    public init(groupId: String, base: Int64, version: Int64, by: Data, sig: Data = Data()) {
        self.groupId = groupId
        self.base = base
        self.version = version
        self.by = by
        self.sig = sig
    }

    init(_ o: KotlinxObject) throws {
        groupId = try o.requiredString("groupId")
        base = try o.requiredInt64("base")
        version = try o.requiredInt64("version")
        remove = try (o.list("remove") ?? []).map { try KotlinxObject.bytes($0, context: "\(o.context).remove") }
        ban = try GroupMember.readList(o.list("ban"), context: "\(o.context).ban")
        unban = try (o.list("unban") ?? []).map { try KotlinxObject.bytes($0, context: "\(o.context).unban") }
        add = try GroupMember.readList(o.list("add"), context: "\(o.context).add")
        anonymous = try (o.list("anonymous") ?? []).map { try KotlinxObject.bytes($0, context: "\(o.context).anonymous") }
        guard let by = try o.bytes("by"), let sig = try o.bytes("sig") else { throw CBORError("\(o.context): Moderator oder Signatur fehlt") }
        self.by = by
        signer = try o.bytes("signer")
        self.sig = sig
        lists = try (o.list("lists") ?? []).map { try SignedDeviceList(KotlinxObject($0, context: "\(o.context).lists")) }
        state = try o.object("state").map(GroupUpdate.init)
        invite = try o.bytes("invite")
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("groupId")
        w.text(groupId)
        w.text("base")
        w.int(base)
        w.text("version")
        w.int(version)
        if !remove.isEmpty {
            w.text("remove")
            GroupUpdate.writeKeys(remove, &w)
        }
        if !ban.isEmpty {
            w.text("ban")
            GroupMember.writeList(ban, &w)
        }
        if !unban.isEmpty {
            w.text("unban")
            GroupUpdate.writeKeys(unban, &w)
        }
        if !add.isEmpty {
            w.text("add")
            GroupMember.writeList(add, &w)
        }
        if !anonymous.isEmpty {
            w.text("anonymous")
            GroupUpdate.writeKeys(anonymous, &w)
        }
        w.text("by")
        w.bytes(by)
        if let signer {
            w.text("signer")
            w.bytes(signer)
        }
        w.text("sig")
        w.bytes(sig)
        if !lists.isEmpty {
            w.text("lists")
            w.startArray()
            for l in lists { l.write(&w) }
            w.end()
        }
        if let state {
            w.text("state")
            state.writeMap(&w)
        }
        if let invite {
            w.text("invite")
            w.bytes(invite)
        }
    }
}

/// Beitrittsanfrage über einen Einladungslink (Payload.JoinRequest, „join“) – bzw. mit [via] die Rückfrage nach einer Aufnahme durch
/// einen Moderator (Geheimnis leer).
public struct JoinRequest: Equatable, Sendable {
    public var groupId: String
    /// Zahlenliste, immer geschrieben (leer = 9F FF).
    public var secret: Data
    public var name: String
    public var anonymous: Bool
    public var community: String?
    public var proof: GroupUpdate?
    public var invite: String?
    public var via: Data?

    public init(groupId: String, secret: Data, name: String, anonymous: Bool = false, via: Data? = nil) {
        self.groupId = groupId
        self.secret = secret
        self.name = name
        self.anonymous = anonymous
        self.via = via
    }

    init(_ o: KotlinxObject) throws {
        groupId = try o.requiredString("groupId")
        guard let secret = try o.bytes("secret") else { throw CBORError("\(o.context).secret fehlt") }
        self.secret = secret
        name = try o.requiredString("name")
        guard let anonymous = try o.bool("anonymous") else { throw CBORError("\(o.context).anonymous fehlt") }
        self.anonymous = anonymous
        community = try o.string("community")
        proof = try o.object("proof").map(GroupUpdate.init)
        invite = try o.string("invite")
        via = try o.bytes("via")
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("groupId")
        w.text(groupId)
        w.text("secret")
        w.intBytes(secret)
        w.text("name")
        w.text(name)
        w.text("anonymous")
        w.bool(anonymous)
        w.optionalText("community", community)
        if let proof {
            w.text("proof")
            proof.writeMap(&w)
        }
        w.optionalText("invite", invite)
        if let via {
            w.text("via")
            w.bytes(via)
        }
    }
}

/// Gründe einer Absage (Payload.JoinRejected).
public enum JoinRejection {
    public static let invalidLink = 1
    public static let banned = 2
    public static let full = 3
    public static let notInCommunity = 4
    public static let notConfirmed = 5
}
