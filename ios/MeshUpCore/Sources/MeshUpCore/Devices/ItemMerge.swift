import Foundation

/// Zustand als Einträge (Name → Wert, fehlt = nil) mit logischer Uhr je Eintrag – zusammengeführt Eintrag für Eintrag
/// (devices.ItemMerge der App): Die neuere Uhr gewinnt, bei gleicher Uhr der Stand mit der höheren Version. Gleiche Werte
/// sind kein Widerspruch; sie behalten die neuere Uhr. Grundlage für Gruppen, Broadcast-Listen und eigene Listen.
public enum ItemMerge {
    public struct Result: Equatable {
        public var values: [String: String]
        public var clocks: [String: Int64]
        /// Einträge, die sich hier dadurch ändern.
        public var fromRemote: Set<String>
        /// Einträge, in denen dieser Stand dem anderen etwas voraushat.
        public var keptLocal: Set<String>
    }

    public static func merge(local: [String: String], localClocks: [String: Int64], localVersion: Int64,
                             remote: [String: String], remoteClocks: [String: Int64], remoteVersion: Int64) -> Result {
        var out = Result(values: [:], clocks: [:], fromRemote: [], keptLocal: [])
        let items = Set(local.keys).union(remote.keys).union(localClocks.keys).union(remoteClocks.keys)
        for item in items {
            let l = local[item], r = remote[item]
            let cl = localClocks[item] ?? 0, cr = remoteClocks[item] ?? 0
            let remoteWins: Bool
            if l == r { remoteWins = false } else if cr != cl { remoteWins = cr > cl } else { remoteWins = remoteVersion > localVersion }
            if let value = remoteWins ? r : l { out.values[item] = value }
            let clock = l == r ? max(cl, cr) : (remoteWins ? cr : cl)
            if clock > 0 { out.clocks[item] = clock }
            if remoteWins { out.fromRemote.insert(item) } else if l != r { out.keptLocal.insert(item) }
        }
        return out
    }

    /// Uhren aus dem Abgleich: nur gültige Namen mit Zeit, höchstens [max].
    public static func clocksOf(_ list: [OwnClockInfo], valid: (String) -> Bool, max: Int) -> [String: Int64] {
        var out = [String: Int64]()
        for c in list where c.at > 0 && valid(c.item) {
            guard out.count < max else { break }
            out[c.item] = c.at
        }
        return out
    }

    /// Uhren als Liste, nach Namen sortiert (gleiche Bytes für gleichen Stand).
    public static func clockList(_ clocks: [String: Int64]) -> [OwnClockInfo] {
        clocks.sorted { $0.key < $1.key }.map { OwnClockInfo(item: $0.key, at: $0.value) }
    }
}

/// Eine logische Uhr im Abgleich (OwnClockInfo der App).
public struct OwnClockInfo: Equatable, Sendable {
    public var item: String
    public var at: Int64

    public init(item: String, at: Int64) {
        self.item = item
        self.at = at
    }
}

/// Gruppen-Admin von jedem eigenen Gerät (devices.GroupSync der App): Zwischen den eigenen Geräten trägt der Abgleich
/// („own-group“) eine logische Uhr je Eintrag, so gelten gleichzeitige Admin-Aktionen beide; fehlt dem Stand bei den
/// Mitgliedern danach etwas, schickt das Hauptgerät den zusammengeführten Stand neu ([needsRebroadcast]).
public enum GroupSync {
    public static let name = "g.name"
    public static let avatar = "g.avatar"
    public static let banner = "g.banner"
    public static let pin = "g.pin"
    public static let invite = "g.invite"
    public static let description = "g.desc"
    public static let announce = "g.announce"
    public static let community = "g.community"
    public static let calls = "g.calls"
    static let memberPrefix = "g.m."
    static let banPrefix = "g.b."

    public static func member(_ key: String) -> String { memberPrefix + key }
    public static func ban(_ key: String) -> String { banPrefix + key }

    /// Höchstens so viele Uhren je Gruppe im Abgleich.
    public static let maxClocks = 2048

    public static func validItem(_ item: String) -> Bool {
        switch item {
        case name, avatar, banner, pin, invite, description, announce, community, calls: return true
        default:
            if item.hasPrefix(memberPrefix) { return String(item.dropFirst(memberPrefix.count)).isMeshKey }
            if item.hasPrefix(banPrefix) { return String(item.dropFirst(banPrefix.count)).isMeshKey }
            return false
        }
    }

    public struct Member: Equatable, Sendable {
        public var name: String
        public var admin: Bool
        public var anonymous: Bool
        public var moderator = false

        public init(name: String, admin: Bool, anonymous: Bool, moderator: Bool = false) {
            self.name = name
            self.admin = admin
            self.anonymous = anonymous
            self.moderator = moderator
        }
    }

    /// Gruppenstand ohne Version und ohne Bild-Bytes; Schlüssel als Hex.
    public struct State: Equatable, Sendable {
        public var name: String
        public var avatarHash: String?
        public var bannerHash: String?
        public var pinAdminsOnly: Bool?
        public var invite: String?
        public var members: [String: Member] = [:]
        public var bans: [String: String] = [:]
        public var description: String?
        public var announce: Bool?
        public var communityId: String?
        public var calls: Bool?

        public init(name: String, avatarHash: String? = nil, bannerHash: String? = nil, pinAdminsOnly: Bool? = nil, invite: String? = nil,
                    members: [String: Member] = [:], bans: [String: String] = [:], description: String? = nil, announce: Bool? = nil,
                    communityId: String? = nil, calls: Bool? = nil) {
            self.name = name
            self.avatarHash = avatarHash
            self.bannerHash = bannerHash
            self.pinAdminsOnly = pinAdminsOnly
            self.invite = invite
            self.members = members
            self.bans = bans
            self.description = description
            self.announce = announce
            self.communityId = communityId
            self.calls = calls
        }

        /// Die Einträge mit ihrem Wert (Namen von Mitgliedern und Sperren zählen nicht als Widerspruch).
        public func items() -> [String: String] {
            var map = [GroupSync.name: name]
            if let avatarHash { map[GroupSync.avatar] = avatarHash }
            if let bannerHash { map[GroupSync.banner] = bannerHash }
            if let pinAdminsOnly { map[GroupSync.pin] = pinAdminsOnly ? "1" : "0" }
            if let invite { map[GroupSync.invite] = invite }
            if let description { map[GroupSync.description] = description }
            if let announce { map[GroupSync.announce] = announce ? "1" : "0" }
            if let communityId { map[GroupSync.community] = communityId }
            if let calls { map[GroupSync.calls] = calls ? "1" : "0" }
            for (key, m) in members { map[GroupSync.member(key)] = (m.admin ? "a" : m.moderator ? "o" : "m") + (m.anonymous ? "x" : "") }
            for key in bans.keys { map[GroupSync.ban(key)] = "1" }
            return map
        }

        public func sameAs(_ other: State) -> Bool { items() == other.items() }
    }

    /// Stand aus Einträgen [values]; [nameOf] = Name eines Mitglieds bzw. einer Sperre.
    public static func stateOf(_ values: [String: String], nameOf: (String) -> String) -> State {
        var members = [String: Member]()
        var bans = [String: String]()
        for (item, value) in values {
            if item.hasPrefix(memberPrefix) {
                let key = String(item.dropFirst(memberPrefix.count))
                members[key] = Member(name: nameOf(key), admin: value.hasPrefix("a"), anonymous: value.hasSuffix("x"), moderator: value.hasPrefix("o"))
            } else if item.hasPrefix(banPrefix) {
                let key = String(item.dropFirst(banPrefix.count))
                bans[key] = nameOf(key)
            }
        }
        return State(name: values[name] ?? "", avatarHash: values[avatar], bannerHash: values[banner], pinAdminsOnly: values[pin].map { $0 == "1" },
                     invite: values[invite], members: members, bans: bans, description: values[description],
                     announce: values[announce].map { $0 == "1" }, communityId: values[community], calls: values[calls].map { $0 == "1" })
    }

    public struct Merge: Equatable {
        public var state: State
        public var clocks: [String: Int64]
        public var changed: Set<String>
        public var keptLocal: Set<String>
    }

    /// Abgleich [remote] eines anderen eigenen Geräts auf den Stand hier ([local], nil = Gruppe hier noch unbekannt).
    public static func merge(local: State?, localClocks: [String: Int64], localVersion: Int64,
                             remote: State, remoteClocks: [String: Int64], remoteVersion: Int64) -> Merge {
        guard let local else {
            return Merge(state: remote, clocks: remoteClocks.filter { validItem($0.key) }, changed: Set(remote.items().keys), keptLocal: [])
        }
        let r = ItemMerge.merge(local: local.items(), localClocks: localClocks, localVersion: localVersion,
                                remote: remote.items(), remoteClocks: remoteClocks, remoteVersion: remoteVersion)
        // Namen: Was der andere Stand gewinnt, bringt seinen Namen mit; sonst bleibt der hiesige (fehlt er, der andere).
        let localNames = local.members.mapValues(\.name).merging(local.bans) { _, b in b }
        let remoteNames = remote.members.mapValues(\.name).merging(remote.bans) { _, b in b }
        let preferRemote = Set(r.fromRemote.map { String($0.split(separator: ".").last ?? "") })
        let state = stateOf(r.values) { key in
            let (first, second) = preferRemote.contains(key) ? (remoteNames, localNames) : (localNames, remoteNames)
            if let n = first[key], !n.trimmingCharacters(in: .whitespaces).isEmpty { return n }
            return second[key] ?? ""
        }
        return Merge(state: state, clocks: r.clocks, changed: r.fromRemote, keptLocal: r.keptLocal)
    }

    /// Muss dieses Gerät den zusammengeführten Stand neu an die Mitglieder schicken? Nur das Hauptgerät, und nur wenn dem
    /// Stand mit der höheren Version etwas fehlt.
    public static func needsRebroadcast(primary: Bool, merged: State, local: State?, localVersion: Int64, remote: State, remoteVersion: Int64) -> Bool {
        guard primary else { return false }
        let top = (local == nil || remoteVersion > localVersion) ? remote : local!
        return !merged.sameAs(top)
    }

    /// Einträge, die sich von [old] zu [new] geändert haben – sie bekommen eine neue Uhr.
    public static func changedItems(_ old: State?, _ new: State) -> Set<String> {
        let before = old?.items() ?? [:]
        let after = new.items()
        return Set(Set(before.keys).union(after.keys).filter { before[$0] != after[$0] })
    }

    public enum JoinAction: Equatable {
        /// Gleich entscheiden – auf dem Hauptgerät.
        case now
        /// Hauptgerät, aber die Anfrage ist älter als die Wartezeit eines Zweitgeräts: kurz warten, dann selbst.
        case late
        /// Zweitgerät, direkt angekommen: kurz warten, ob das Hauptgerät schon entschieden hat.
        case afterDelay
        /// Über die Brücke des Hauptgeräts angekommen: Das Hauptgerät entscheidet.
        case primaryDecides
    }

    public static func joinAction(primary: Bool, bridged: Bool, ageMs: Int64 = 0, otherDevices: Bool = false) -> JoinAction {
        if primary && otherDevices && ageMs > secondaryJoinDelayMs { return .late }
        if primary { return .now }
        return bridged ? .primaryDecides : .afterDelay
    }

    public static let secondaryJoinDelayMs: Int64 = 20_000
    public static let primaryLateDelayMs: Int64 = 15_000
    public static let rejectionWindowMs: Int64 = 3600_000

    /// Schon entschieden: Mitglied, oder ein eigenes Gerät hat eben abgelehnt.
    public static func alreadyDecided(isMember: Bool, rejectedAt: Int64?, now: Int64) -> Bool {
        if isMember { return true }
        guard let rejectedAt else { return false }
        return (0..<rejectionWindowMs).contains(now - rejectedAt)
    }
}

/// Broadcast-Listen im Abgleich der eigenen Geräte (devices.BroadcastSync der App, „own-broadcast“).
public enum BroadcastSync {
    public static let name = "bc.name"
    static let recipientPrefix = "bc.r."

    public static func recipient(_ key: String) -> String { recipientPrefix + key }

    public static let maxClocks = 1024

    public static func validItem(_ item: String) -> Bool {
        item == name || (item.hasPrefix(recipientPrefix) && String(item.dropFirst(recipientPrefix.count)).isMeshKey)
    }

    /// Liste ohne Rundnachrichten: Name ("" = automatisch) und Empfänger (Konto → Name).
    public struct State: Equatable, Sendable {
        public var name: String
        public var recipients: [String: String]

        public init(name: String, recipients: [String: String]) {
            self.name = name
            self.recipients = recipients
        }

        public func items() -> [String: String] {
            var map = [BroadcastSync.name: name]
            for key in recipients.keys { map[BroadcastSync.recipient(key)] = "1" }
            return map
        }
    }

    public struct Merge: Equatable {
        public var state: State
        public var clocks: [String: Int64]
        public var changed: Set<String>
    }

    public static func merge(local: State?, localClocks: [String: Int64], remote: State, remoteClocks: [String: Int64]) -> Merge {
        guard let local else { return Merge(state: remote, clocks: remoteClocks.filter { validItem($0.key) }, changed: Set(remote.items().keys)) }
        let r = ItemMerge.merge(local: local.items(), localClocks: localClocks, localVersion: 0, remote: remote.items(), remoteClocks: remoteClocks, remoteVersion: 0)
        var recipients = [String: String]()
        for item in r.values.keys where item.hasPrefix(recipientPrefix) {
            let key = String(item.dropFirst(recipientPrefix.count))
            if let n = local.recipients[key], !n.trimmingCharacters(in: .whitespaces).isEmpty { recipients[key] = n } else { recipients[key] = remote.recipients[key] ?? "" }
        }
        return Merge(state: State(name: r.values[name] ?? local.name, recipients: recipients), clocks: r.clocks, changed: r.fromRemote)
    }

    public static func changedItems(_ old: State?, _ new: State) -> Set<String> {
        let before = old?.items() ?? [:]
        let after = new.items()
        return Set(Set(before.keys).union(after.keys).filter { before[$0] != after[$0] })
    }
}
