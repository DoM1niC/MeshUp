import Foundation

/// Communitys der Netze verwalten (networks/NetCommunity.kt der App, docs/communities.md): was Bridge und Netz können
/// (`caps.communityCmds`), Namen und Bilder prüfen, Antworten lesen.
extension NetCommunityRules {
    static let createCommand = "community_create"
    static let createGroupCommand = "create_group"
    static let linkCommand = "community_link"
    static let unlinkCommand = "community_unlink"
    static let settingsCommand = "group_settings"
    static let infoCommand = "group_info"
    static let inviteCommand = "invite"
    static let inviteLinkCommand = "community_invite_link"
    static let removeCommand = "remove"
    static let promoteCommand = "promote"
    static let moderatorCommand = "moderator"
    /// Mitglieder einer Community sehen und einladen (Bridge-Link 1.26).
    static let membersFeature = "communitymembers.v1"
    /// Einladungen in Spaces (Bridge-Link 1.27).
    static let invitesFeature = "spaceinvite.v1"
    static let inviteAcceptCommand = "community_invite_accept"
    static let inviteDeclineCommand = "community_invite_decline"

    /// Ohne `communityCmds` nie (sonst gilt dann alles).
    private static let optIn: Set = [joinCommand, removeCommand, moderatorCommand, "unmoderator"]
    /// Brauchen dazu [membersFeature] und `caps.communityMembers`.
    private static let memberCommands: Set = [inviteCommand, inviteLinkCommand]

    public static let maxTopic = 2048
    /// Bild einer Community bzw. Gruppe: höchstens so groß (Bytes vor Base64), Seite in Pixeln.
    public static let maxAvatarBytes = 512 * 1024
    public static let avatarSide = 640
    private static let maxLink = 2048

    /// WhatsApp lehnt mehr als 25 Zeichen ab, sonst 100.
    public static func maxName(_ network: String?) -> Int { network == "whatsapp" ? 25 : 100 }

    /// Zeigt der NetChat des Space die Mitglieder der Community (sonst kennt die Bridge nur einen Teil)?
    public static func membersSupported(features: [String], networkCaps: String?) -> Bool {
        supported(features: features, networkCaps: networkCaps) && features.contains(membersFeature)
            && (json(networkCaps)?["communityMembers"] as? Bool) == true
    }

    /// Kann das Netz [cmd]? Ohne Liste der Befehle alles außer [optIn].
    static func can(_ cmd: String, features: [String], networkCaps: String?) -> Bool {
        if memberCommands.contains(cmd) {
            return membersSupported(features: features, networkCaps: networkCaps) && (commands(networkCaps)?.contains(cmd) ?? true)
        }
        return supported(features: features, networkCaps: networkCaps) && (commands(networkCaps)?.contains(cmd) ?? !optIn.contains(cmd))
    }

    /// Name ohne Leerraum außen und ohne Zeilenumbrüche, höchstens [maxName] Codepoints; nil = leer.
    public static func cleanName(_ name: String?, network: String?) -> String? {
        let t = (name ?? "").split(whereSeparator: \.isWhitespace).joined(separator: " ")
        let cut = truncate(t, maxName(network))
        return cut.isEmpty ? nil : cut
    }

    static func cleanDescription(_ text: String?) -> String {
        truncate((text ?? "").trimmingCharacters(in: .whitespacesAndNewlines), maxTopic).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Für das Eingabefeld: nicht länger als erlaubt, ohne Zeilenumbrüche.
    public static func limitName(_ text: String, network: String?) -> String {
        truncate(text.filter { !$0.isNewline }, maxName(network))
    }

    /// Nach Codepoints kürzen – ein Emoji am Ende bleibt lesbar.
    private static func truncate(_ s: String, _ max: Int) -> String {
        s.unicodeScalars.count <= max ? s : String(String.UnicodeScalarView(s.unicodeScalars.prefix(max)))
    }

    /// JPEG oder PNG bis [maxAvatarBytes]; leer = Bild entfernen.
    static func avatarOk(_ data: Data) -> Bool {
        if data.isEmpty { return true }
        guard data.count >= 4, data.count <= maxAvatarBytes else { return false }
        return data.starts(with: [0xFF, 0xD8]) || data.starts(with: [0x89, 0x50, 0x4E, 0x47])
    }

    /// „Mitglieder einladen“ anbieten? Bei WhatsApp nur Admins der Community; bei Matrix entscheidet der Space (meist dürfen alle).
    static func inviteOffered(network: String, selfAdmin: Bool) -> Bool { selfAdmin || network == "matrix" }

    /// Gruppen für „Vorhandene Gruppe hinzufügen“: eigene desselben Logins, in denen ich Admin bin, noch ohne Community.
    static func linkable(_ space: NetChatInfo, chats: [NetChatInfo]) -> [NetChatInfo] {
        chats.filter { c in
            c.id != space.id && c.bridge == space.bridge && c.network == space.network
                && (c.login == nil || space.login == nil || c.login == space.login)
                && NetMembers.isGroup(c) && c.parent == nil && c.selfAdmin && c.active && !isAnnouncement(c)
        }.sorted { $0.title.lowercased() < $1.title.lowercased() }
    }

    /// Antwort auf community_invite_link; nil = kein gültiger Link (nur https).
    static func parseInviteLink(_ data: [String: Any]?) -> NetInviteLink? {
        guard let link = (data?["link"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), link.hasPrefix("https://"),
              link.count <= maxLink else { return nil }
        let rule = (data?["joinRule"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        return NetInviteLink(link: link, resettable: data?["resettable"] as? Bool ?? false, inviteOnly: rule == "invite")
    }
}

/// Einladungslink einer Netz-Community: [resettable] = lässt sich zurücksetzen (WhatsApp), [inviteOnly] = Matrix: hinein kommt
/// nur, wer eingeladen ist.
public struct NetInviteLink: Sendable, Equatable {
    public var link: String
    public var resettable: Bool
    public var inviteOnly: Bool
}

/// Netz, in dem sich eine Community anlegen lässt; [account] = Nummer, wenn es dort mehrere eigene gibt.
public struct NetCommunityTarget: Sendable, Equatable, Identifiable, Hashable {
    public var bridge: String
    public var network: String
    public var login: String
    public var name: String
    public var account: String?
    public var id: String { bridge + "|" + login }
}

/// Was die Oberfläche in einem Netz-Chat (Gruppe bzw. Community) zur Verwaltung anbieten kann.
public struct NetManageOptions: Sendable, Equatable {
    public var members = NetMembers.Options()
    /// Name, Beschreibung und Bild ändern (group_info).
    public var info = false
    /// „Nachrichten senden“ und „Gruppeninfo bearbeiten“ (group_settings).
    public var settings = false
    /// Nur Community: neue Gruppe, vorhandene hinzufügen bzw. herausnehmen.
    public var createGroup = false
    public var link = false
    public var unlink = false
    /// Nur Community: Kontakte einladen, Einladungslink, Mitglieder entfernen, Admins und Moderatoren ernennen.
    public var invite = false
    public var inviteLink = false
    public var remove = false
    public var admins = false
    public var moderators = false

    public init() {}
}

/// Einladung in einen Space (spaceinvite.v1), noch nicht beantwortet bzw. angenommen, bis die Community da ist.
public struct NetSpaceInvite: Codable, Sendable, Equatable, Identifiable {
    /// x:-ID des Space.
    public var id: String
    public var bridge: String
    public var remoteId: String
    public var network: String
    public var name: String
    public var topic: String?
    public var members: Int
    public var inviter: String?
    public var inviterName: String?
    public var avatar: String?
    public var sentAt: Int64
    public var accepted = false
}
