import Foundation

/// Eine MeshUp-Community auf diesem Gerät (ConversationEntity vom Typ COMMUNITY der App). [active] = nicht aufgelöst;
/// aufgelöste bleiben als Grabstein, bis man sie aus der Liste nimmt ([archived]).
public struct CommunityInfo: Sendable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var description: String?
    public var version: Int64
    public var active = true
    public var archived = false
    public var avatarHash: Data?
    public var createdAt: Int64
    /// Admins laut Stand (Schlüssel → Name).
    public var admins: [GroupMemberInfo] = []
    /// Ankündigungsgruppe und verknüpfte Gruppen laut Stand, in Reihenfolge (Ankündigungsgruppe zuerst).
    public var groups: [CommunityGroupEntry] = []

    public init(id: String, name: String, version: Int64, createdAt: Int64) {
        self.id = id
        self.name = name
        self.version = version
        self.createdAt = createdAt
    }

    public var announcement: String? { groups.first(where: \.announcement)?.groupId }
    public var linked: [CommunityGroupEntry] { groups.filter { !$0.announcement } }
    public var dissolved: Bool { !active }
}

/// Eine Gruppe laut Community-Stand (community_groups der App).
public struct CommunityGroupEntry: Sendable, Equatable, Identifiable {
    public var groupId: String
    public var name: String
    public var admins: [String]
    public var members: Int
    public var announcement: Bool
    public var position: Int
    public var thumbHash: Data?

    public var id: String { groupId }

    public init(groupId: String, name: String, admins: [String], members: Int, announcement: Bool, position: Int, thumbHash: Data? = nil) {
        self.groupId = groupId
        self.name = name
        self.admins = admins
        self.members = members
        self.announcement = announcement
        self.position = position
        self.thumbHash = thumbHash
    }
}

/// Einladung in eine Community (community_invites der App) – eingehend bzw. ausgehend ([outgoing]).
public struct CommunityInviteInfo: Sendable, Equatable, Identifiable {
    public enum State: Int, Sendable {
        case open = 0
        case accepted = 1
        case declined = 2
    }

    public var id: String
    public var communityId: String
    public var outgoing: Bool
    /// Einladender bzw. Eingeladener.
    public var peerKey: String
    public var peerName: String
    public var name: String
    public var description: String?
    public var members: Int
    public var announcement: String?
    /// Einladungsgeheimnis der Ankündigungsgruppe (Hex) – nur eingehend.
    public var secret: String?
    public var state: State = .open
    public var sentAt: Int64
    /// Ende in der eigenen Uhr; 0 = ohne Ablauf.
    public var until: Int64
    public var updatedAt: Int64

    public init(id: String, communityId: String, outgoing: Bool, peerKey: String, peerName: String, name: String, description: String? = nil,
                members: Int = 0, announcement: String? = nil, secret: String? = nil, state: State = .open, sentAt: Int64, until: Int64,
                updatedAt: Int64) {
        self.id = id
        self.communityId = communityId
        self.outgoing = outgoing
        self.peerKey = peerKey
        self.peerName = peerName
        self.name = name
        self.description = description
        self.members = members
        self.announcement = announcement
        self.secret = secret
        self.state = state
        self.sentAt = sentAt
        self.until = until
        self.updatedAt = updatedAt
    }
}
