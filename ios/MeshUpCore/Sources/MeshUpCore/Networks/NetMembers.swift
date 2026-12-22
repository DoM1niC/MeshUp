import Foundation

/// Mitglieder einer Netz-Gruppe verwalten (networks/NetMembers.kt der App; Bridge-Link 1.14, member.v1): entfernen, bannen und
/// entbannen (nur wo das Netz Banne kennt), hinzufügen bzw. einladen, Admins und Moderatoren. Ohne Zustand, damit es sich
/// testen lässt.
///
/// Befehl „member“ mit `{chatId, member (Ghost-ID), action, reason?}`; der neue Stand kommt als NetChat. Angeboten wird nur, was
/// Bridge, Netz (member_actions des Chats) und – soweit bekannt – meine Rolle zulassen; ist sie unbekannt, entscheidet die Bridge.
public enum NetMembers {
    public static let feature = "member.v1"
    static let command = "member"
    /// Längster Grund (Zeichen wie in Kotlin: UTF-16), den die App mitschickt.
    public static let maxReason = 300
    static let membershipBan = "ban"
    static let membershipInvite = "invite"
    static let revokeInvite = "revoke_invite"

    public enum Action: String, Sendable, CaseIterable {
        case kick, ban, unban, invite, promote, demote, moderator, unmoderator

        /// Rollen ändern sich ohne Rückfrage (wie bei WhatsApp), anders als Entfernen und Bannen.
        public var changesRole: Bool { [.promote, .demote, .moderator, .unmoderator].contains(self) }
    }

    public enum Role: Sendable { case admin, member, unknown }

    private static let adminRoles: Set = ["admin", "owner", "creator", "superadmin", "super_admin", "moderator"]
    private static let memberRoles: Set = ["member", "user", "default"]

    private static func clean(_ role: String?) -> String { (role ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }

    public static func role(_ role: String?) -> Role {
        let r = clean(role)
        return adminRoles.contains(r) ? .admin : (memberRoles.contains(r) ? .member : .unknown)
    }

    /// Darf andere verwalten (auch ein Moderator).
    public static func isAdmin(_ role: String?) -> Bool { self.role(role) == .admin }

    /// Moderator laut Bridge (Matrix-Stufe 50 bis unter 100) – hat Rechte wie ein Admin, heißt aber „Moderator“.
    public static func isModerator(_ role: String?) -> Bool { clean(role) == "moderator" }

    /// Gruppe, deren Mitglieder sich verwalten lassen (kein Einzelchat, Status, Kanal oder Bereich)?
    public static func isGroup(_ c: NetChatInfo) -> Bool { c.peer == nil && (c.kind == "group" || c.kind.isEmpty) }

    /// Aktionen in „member_actions“ der Fähigkeiten ab Stufe 1; „unban“ ohne eigene Angabe wie „ban“.
    static func memberActions(_ caps: String?) -> Set<String> {
        guard let actions = NetCommunityRules.json(caps)?["member_actions"] as? [String: Any] else { return [] }
        var out = Set(actions.filter { ($0.value as? NSNumber).map { $0.doubleValue >= 1 } ?? false }.keys)
        if out.contains("ban"), actions["unban"] == nil { out.insert("unban") }
        return out
    }

    /// Was ich an Mitgliederverwaltung anbieten kann; [revoke] = Einladungen zurückziehen (als kick an das eingeladene Mitglied).
    public struct Options: Sendable, Equatable {
        public var kick = false
        public var ban = false
        public var unban = false
        public var invite = false
        public var revoke = false
        public var admins = false
        public var moderators = false

        public init(kick: Bool = false, ban: Bool = false, unban: Bool = false, invite: Bool = false, revoke: Bool = false,
                    admins: Bool = false, moderators: Bool = false) {
            self.kick = kick
            self.ban = ban
            self.unban = unban
            self.invite = invite
            self.revoke = revoke
            self.admins = admins
            self.moderators = moderators
        }

        public var any: Bool { self != Options() }
        /// Ein Grund lässt sich nur in Netzen mit Bann mitgeben (Matrix) – WhatsApp kennt keinen.
        public var reason: Bool { ban }
    }

    /// Hinzufügen immer, wenn das Netz es erlaubt (bei Matrix dürfen das oft alle); alles andere nicht mit [Role.member].
    /// [community] = die Bridge kann im Netz Admins ernennen (community.v1), [moderators] = auch Moderatoren (Matrix).
    public static func options(supported: Bool, group: Bool, active: Bool, caps: String?, role: Role, community: Bool = false,
                               moderators: Bool = false) -> Options {
        guard supported, group, active else { return Options() }
        let a = memberActions(caps)
        let manage = role != .member
        return Options(kick: manage && a.contains("kick"), ban: manage && a.contains("ban"), unban: manage && a.contains("unban"),
                       invite: a.contains("invite"), revoke: manage && (a.contains(revokeInvite) || a.contains("kick")),
                       admins: manage && (community || a.contains("promote") || a.contains("demote")), moderators: manage && moderators)
    }

    /// Aktionen am Mitglied: nie bei mir selbst, bei Gebannten nur Entbannen, bei Eingeladenen nur Zurückziehen (kick), sonst
    /// Rollen vor dem Entfernen und Bannen. [admin] = hat Rechte (auch ein Moderator), [moderator] = Moderator (Matrix).
    public static func actions(_ o: Options, mine: Bool, banned: Bool = false, invited: Bool = false, admin: Bool = false,
                               moderator: Bool = false) -> [Action] {
        if mine { return [] }
        if banned { return o.unban ? [.unban] : [] }
        if invited { return o.revoke ? [.kick] : [] }
        var out = [Action]()
        if moderator && o.moderators {
            if o.admins { out.append(.promote) }
            out.append(.unmoderator)
        } else {
            if o.admins { out.append(admin ? .demote : .promote) }
            if o.moderators && !admin { out.append(.moderator) }
        }
        if o.kick { out.append(.kick) }
        if o.ban { out.append(.ban) }
        return out
    }

    /// Grund ohne Leerraum außen, höchstens [maxReason] Zeichen; leer = keiner.
    static func cleanReason(_ text: String?) -> String? {
        let t = ProfileRules.prefixUTF16((text ?? "").trimmingCharacters(in: .whitespacesAndNewlines), maxReason)
        return t.isEmpty ? nil : t
    }

    static func args(chatId: String, member: String, action: Action, reason: String? = nil) -> [String: Any] {
        var out: [String: Any] = ["chatId": chatId, "member": member, "action": action.rawValue]
        if let reason = cleanReason(reason) { out["reason"] = reason }
        return out
    }

    /// Ist die Aktion im Stand des Chats angekommen?
    static func settled(_ action: Action, member: String, in c: NetChatInfo) -> Bool {
        let entry = c.members.first { $0.key == member }
        let invited = (c.invited ?? []).contains { $0.key == member }
        switch action {
        case .kick, .ban: return entry == nil && !invited
        case .unban: return !(c.banned ?? []).contains { $0.key == member }
        case .invite: return entry != nil || invited
        case .promote: return isAdmin(entry?.role) && !isModerator(entry?.role)
        case .demote: return !isAdmin(entry?.role)
        case .moderator: return isModerator(entry?.role)
        case .unmoderator: return !isModerator(entry?.role)
        }
    }
}

/// Warum ein Befehl zur Verwaltung (Mitglieder, Communitys) nicht ging – den Satz dazu macht die Oberfläche (NetText).
public enum NetManageError: Error, Sendable, Equatable {
    /// Keine Antwort der Bridge.
    case silent
    case refused(NetError?)
    case emptyName
    case noParticipants
    case tooLarge
    /// Diese Person gibt es im Netz nicht.
    case unknownPerson
    case unknown
}

/// Mitglieder einer Community für ihre Seite (networks/CommunityMembers.kt der App): Rollen, Reihenfolge, Zahl, Suche.
public enum NetCommunityMembers {
    /// So viele zeigt die Community-Seite selbst, der Rest steht unter „Alle ansehen“.
    public static let preview = 5

    public enum Role: Sendable { case admin, moderator, member }

    public struct Member: Sendable, Equatable, Identifiable {
        public var key: String
        public var name: String
        public var role: Role
        public var mine: Bool
        /// Eingeladen, noch nicht beigetreten (Matrix).
        public var invited: Bool
        public var id: String { key }

        public init(key: String, name: String, role: Role, mine: Bool = false, invited: Bool = false) {
            self.key = key
            self.name = name
            self.role = role
            self.mine = mine
            self.invited = invited
        }
    }

    public static func role(_ role: String?) -> Role {
        NetMembers.isModerator(role) ? .moderator : (NetMembers.isAdmin(role) ? .admin : .member)
    }

    /// Mitglieder und Eingeladene des Space [c]: ich, Admins, Moderatoren, dann nach Namen; Eingeladene zuletzt.
    public static func list(_ c: NetChatInfo, me: String, name: (NetMemberInfo) -> String) -> [Member] {
        var seen = Set<String>()
        var out = [Member]()
        for m in c.members where seen.insert(m.key).inserted {
            out.append(Member(key: m.key, name: name(m), role: role(m.role), mine: m.key == me))
        }
        for m in c.invited ?? [] where m.key != me && seen.insert(m.key).inserted {
            out.append(Member(key: m.key, name: name(m), role: .member, invited: true))
        }
        return sorted(out)
    }

    public static func sorted(_ list: [Member]) -> [Member] {
        list.map { (rank($0), fold($0.name), $0) }.sorted { a, b in
            if a.0 != b.0 { return a.0 < b.0 }
            return a.1 != b.1 ? a.1 < b.1 : a.2.key < b.2.key
        }.map(\.2)
    }

    private static func rank(_ m: Member) -> Int {
        if m.mine { return 0 }
        if m.invited { return 4 }
        switch m.role {
        case .admin: return 1
        case .moderator: return 2
        case .member: return 3
        }
    }

    /// Zahl in der Überschrift: laut Bridge ([reported], 0 = unbekannt) bzw. so viele, wie in der Liste stehen.
    public static func count(reported: Int, list: [Member]) -> Int { max(reported, list.filter { !$0.invited }.count) }

    public static func hasMore(_ list: [Member], count: Int) -> Bool { list.count > preview || count > list.count }

    /// Teile des Namens, ohne Groß-/Kleinschreibung und Akzente; leer = alle.
    public static func search(_ list: [Member], _ query: String) -> [Member] {
        let words = fold(query).split(separator: " ")
        guard !words.isEmpty else { return list }
        return list.filter { m in
            let name = fold(m.name)
            return words.allSatisfy { name.contains($0) }
        }
    }

    /// Rollen, die ein Admin der Community ([admin]) am Mitglied ändern kann: [netCan] = das Netz ernennt Admins, [moderators] =
    /// auch Moderatoren (Matrix). Nie an mir selbst und an Eingeladenen.
    public static func roleActions(_ m: Member, admin: Bool, netCan: Bool, moderators: Bool) -> [NetMembers.Action] {
        guard admin, !m.mine, !m.invited, netCan || moderators else { return [] }
        switch m.role {
        case .admin: return netCan ? [.demote] : []
        case .moderator: return moderators ? (netCan ? [.promote] : []) + [.unmoderator] : [.promote, .demote]
        case .member: return (netCan ? [.promote] : []) + (moderators ? [.moderator] : [])
        }
    }

    private static func fold(_ s: String) -> String {
        s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().folding(options: .diacriticInsensitive, locale: nil)
    }
}
