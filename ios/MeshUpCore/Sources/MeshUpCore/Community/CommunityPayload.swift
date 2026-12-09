import Foundation

/// Eigene Inhalte des Bereichs Communitys, Broadcast-Listen und Netze – als Fall von Payload (.community).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
/// Broadcast-Listen haben kein eigenes Format: Ihre Kopien sind gewöhnliche Nachrichten im Einzelchat.
public enum CommunityPayload: Equatable, Sendable {
    /// Stand einer MeshUp-Community (Payload.CommunityUpdate, „community“), signiert wie ein Gruppenstand.
    case update(CommunityUpdate)
    /// Antwort auf eine Einladung (Payload.CommunityInviteAnswer): abgelehnt (vom Eingeladenen) bzw. zurückgezogen (vom Einladenden).
    case inviteAnswer(CommunityInviteAnswer)
    /// Stand der Reaktionen und Stimmen zu einer Ankündigung (Payload.Tally), vom Verfasser an die Mitglieder.
    case tally(Tally)

    var serialName: String {
        switch self {
        case .update: return "community"
        case .inviteAnswer: return "community-invite-answer"
        case .tally: return "tally"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .update(let c): c.writeFields(&w)
        case .inviteAnswer(let a):
            w.text("id")
            w.text(a.id)
            w.text("communityId")
            w.text(a.communityId)
            w.text("answer")
            w.int(Int64(a.answer))
            w.text("at")
            w.int(a.at)
        case .tally(let t): t.writeFields(&w)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> CommunityPayload? {
        switch type {
        case "community": return .update(try CommunityUpdate(o))
        case "community-invite-answer":
            return .inviteAnswer(CommunityInviteAnswer(id: try o.requiredString("id"), communityId: try o.requiredString("communityId"),
                                                       answer: try o.requiredInt("answer"), at: try o.requiredInt64("at")))
        case "tally": return .tally(try Tally(o))
        default: return nil
        }
    }
}

/// Stand einer MeshUp-Community (Payload.CommunityUpdate, docs/communities-meshup.md): Admins, Ankündigungsgruppe, verknüpfte
/// Gruppen, Bild (Hash immer, Bytes nur bei Änderung und für neue Mitglieder), Signaturen in [auth]. Format 2: [dissolved] und
/// Vorschaubilder der Gruppen. Felder bleiben, wie sie kamen – die Signaturen gelten über die gelesenen Werte.
public struct CommunityUpdate: Equatable, Sendable {
    public var communityId: String
    public var name: String
    public var version: Int64
    /// Admins (Schlüssel und Name, ohne Nodes).
    public var admins: [GroupMember]
    /// ID der Ankündigungsgruppe.
    public var announcement: String
    public var groups: [CommunityGroupInfo] = []
    public var description: String?
    public var avatarHash: Data?
    public var avatar: Data?
    public var auth: GroupAuthInfo?
    public var dissolved = false

    public init(communityId: String, name: String, version: Int64, admins: [GroupMember], announcement: String) {
        self.communityId = communityId
        self.name = name
        self.version = version
        self.admins = admins
        self.announcement = announcement
    }

    init(_ o: KotlinxObject) throws {
        communityId = try o.requiredString("communityId")
        name = try o.requiredString("name")
        version = try o.requiredInt64("version")
        guard let admins = try o.list("admins") else { throw CBORError("\(o.context).admins fehlt") }
        self.admins = try GroupMember.readList(admins, context: "\(o.context).admins")
        announcement = try o.requiredString("announcement")
        groups = try (o.list("groups") ?? []).map { try CommunityGroupInfo(KotlinxObject($0, context: "\(o.context).groups")) }
        description = try o.string("description")
        avatarHash = try o.bytes("avatarHash")
        avatar = try o.bytes("avatar")
        auth = try o.object("auth").map(GroupAuthInfo.init)
        dissolved = try o.bool("dissolved") ?? false
    }

    /// Als Map (ohne [Typ, Map]-Hülle) – so liegt er einem Gruppenstand bzw. einer Einladung bei.
    func writeMap(_ w: inout CBORWriter) {
        w.startMap()
        writeFields(&w)
        w.end()
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("communityId")
        w.text(communityId)
        w.text("name")
        w.text(name)
        w.text("version")
        w.int(version)
        w.text("admins")
        GroupMember.writeList(admins, &w)
        w.text("announcement")
        w.text(announcement)
        if !groups.isEmpty {
            w.text("groups")
            w.startArray()
            for g in groups { g.write(&w) }
            w.end()
        }
        w.optionalText("description", description)
        w.optionalIntBytes("avatarHash", avatarHash)
        w.optionalIntBytes("avatar", avatar)
        if let auth {
            w.text("auth")
            auth.write(&w)
        }
        w.optionalTrue("dissolved", dissolved)
    }

    /// Der Stand ohne Bild-Bytes (auch die Vorschaubilder der Gruppen) – zum Speichern bzw. als Teil eines Gruppenstands.
    public var bare: CommunityUpdate {
        var c = self
        c.avatar = nil
        c.groups = groups.map { var g = $0; g.avatar = nil; return g }
        return c
    }
}

/// Eine Gruppe im Community-Stand (CommunityGroupInfo): so, wie der Community-Admin sie zuletzt kannte. [members] 0 = unbekannt;
/// [avatarHash] (Format 2) = Prüfsumme eines kleinen Vorschaubilds, [avatar] die Bytes dazu (nur bei Änderung, nicht signiert).
public struct CommunityGroupInfo: Equatable, Sendable {
    public var groupId: String
    public var name: String
    public var admins: [Data] = []
    public var members = 0
    public var avatarHash: Data?
    public var avatar: Data?

    public init(groupId: String, name: String, admins: [Data] = [], members: Int = 0, avatarHash: Data? = nil, avatar: Data? = nil) {
        self.groupId = groupId
        self.name = name
        self.admins = admins
        self.members = members
        self.avatarHash = avatarHash
        self.avatar = avatar
    }

    init(_ o: KotlinxObject) throws {
        groupId = try o.requiredString("groupId")
        name = try o.requiredString("name")
        admins = try (o.list("admins") ?? []).map { try KotlinxObject.bytes($0, context: "\(o.context).admins") }
        members = try o.int("members") ?? 0
        avatarHash = try o.bytes("avatarHash")
        avatar = try o.bytes("avatar")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("groupId")
        w.text(groupId)
        w.text("name")
        w.text(name)
        if !admins.isEmpty {
            w.text("admins")
            GroupUpdate.writeKeys(admins, &w)
        }
        w.optionalInt("members", Int64(members))
        w.optionalIntBytes("avatarHash", avatarHash)
        w.optionalIntBytes("avatar", avatar)
        w.end()
    }
}

/// Einladung in eine MeshUp-Community (CommunityInvitation, Payload.Message.communityInvite): was der Community-Link trägt
/// (Community, Ankündigungsgruppe, deren Einladungsgeheimnis; Admin = Absender), dazu der signierte Stand [state] (mit Bild) und die
/// Mitgliederzahl laut Absender. [until] = Ablauf in der Uhr des Absenders.
public struct CommunityInvitation: Equatable, Sendable {
    public var id: String
    public var communityId: String
    public var announcement: String
    public var secret: Data?
    public var until: Int64
    public var state: CommunityUpdate?
    public var members = 0

    public init(id: String, communityId: String, announcement: String, secret: Data?, until: Int64, state: CommunityUpdate?, members: Int = 0) {
        self.id = id
        self.communityId = communityId
        self.announcement = announcement
        self.secret = secret
        self.until = until
        self.state = state
        self.members = members
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        communityId = try o.requiredString("communityId")
        announcement = try o.requiredString("announcement")
        secret = try o.bytes("secret")
        until = try o.requiredInt64("until")
        state = try o.object("state").map(CommunityUpdate.init)
        members = try o.int("members") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("communityId")
        w.text(communityId)
        w.text("announcement")
        w.text(announcement)
        if let secret {
            w.text("secret")
            w.bytes(secret)
        }
        w.text("until")
        w.int(until)
        if let state {
            w.text("state")
            state.writeMap(&w)
        }
        w.optionalInt("members", Int64(members))
        w.end()
    }
}

/// Antwort auf eine Einladung (Payload.CommunityInviteAnswer).
public struct CommunityInviteAnswer: Equatable, Sendable {
    public static let accepted = 1
    public static let declined = 2
    public static let revoked = 3

    public var id: String
    public var communityId: String
    public var answer: Int
    public var at: Int64

    public init(id: String, communityId: String, answer: Int, at: Int64) {
        self.id = id
        self.communityId = communityId
        self.answer = answer
        self.at = at
    }
}

/// Stand einer Ankündigung (Payload.Tally): Zähler je Emoji, je Antwort einer Umfrage und die Zahl der Abstimmenden – ohne Namen.
public struct Tally: Equatable, Sendable {
    public struct Count: Equatable, Sendable {
        public var emoji: String
        public var n: Int

        public init(emoji: String, n: Int) {
            self.emoji = emoji
            self.n = n
        }
    }

    public var messageId: String
    public var groupId: String
    public var at: Int64
    public var reactions: [Count] = []
    public var votes: [Int] = []
    public var voters = 0

    public init(messageId: String, groupId: String, at: Int64, reactions: [Count] = [], votes: [Int] = [], voters: Int = 0) {
        self.messageId = messageId
        self.groupId = groupId
        self.at = at
        self.reactions = reactions
        self.votes = votes
        self.voters = voters
    }

    init(_ o: KotlinxObject) throws {
        messageId = try o.requiredString("messageId")
        groupId = try o.requiredString("groupId")
        at = try o.requiredInt64("at")
        reactions = try (o.list("reactions") ?? []).map {
            let c = try KotlinxObject($0, context: "\(o.context).reactions")
            return Count(emoji: try c.requiredString("emoji"), n: try c.requiredInt("n"))
        }
        votes = try o.intList("votes") ?? []
        voters = try o.int("voters") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("messageId")
        w.text(messageId)
        w.text("groupId")
        w.text(groupId)
        w.text("at")
        w.int(at)
        if !reactions.isEmpty {
            w.text("reactions")
            w.startArray()
            for r in reactions {
                w.startMap()
                w.text("emoji")
                w.text(r.emoji)
                w.text("n")
                w.int(Int64(r.n))
                w.end()
            }
            w.end()
        }
        if !votes.isEmpty {
            w.text("votes")
            w.intList(votes)
        }
        w.optionalInt("voters", Int64(voters))
    }
}
