import Foundation

/// Wann ein Gerät einen Gruppenstand übernimmt (groups/GroupStateRules.kt) – reine Logik.
///
/// Absender (Umschlag) ist im Stand Admin, die Version ist höher als die bekannte und nicht weit in der Zukunft; wer die Gruppe
/// kennt, nimmt Stände nur von einem Admin seines Stands; den ersten Stand nach einer Beitrittsanfrage nur vom Admin aus dem
/// Link, eine unbekannte Gruppe nur mit eigener Mitgliedschaft und von jemandem, der einen hinzufügen darf. Gruppen mit
/// signierter ID brauchen außerdem eine gültige Signatur des zustellenden Admins, der erste Stand eine Kette bis zum Gründer.
/// Eigene Geräte (Abgleich) gibt es auf iOS nicht.
public enum GroupStateRules {
    /// Versionen weit in der Zukunft würden alle späteren Stände blockieren.
    public static let maxVersionSkewMs: Int64 = 24 * 3_600_000

    /// Was dieses Gerät über die Gruppe weiß. Schlüssel als Hex.
    public struct Known: Sendable {
        /// Version; ≤ 0 = Platzhalter einer eigenen Beitrittsanfrage (bzw. abgelehnt).
        public var version: Int64
        public var admins: Set<String>
        /// Platzhalter: der Admin aus dem Einladungslink – nur er liefert den ersten Stand.
        public var linkAdmin: String?
        public var lastBy: String?
        public var warned: Set<String>

        public init(version: Int64, admins: Set<String>, linkAdmin: String? = nil, lastBy: String? = nil, warned: Set<String> = []) {
            self.version = version
            self.admins = admins
            self.linkAdmin = linkAdmin
            self.lastBy = lastBy
            self.warned = warned
        }

        public var placeholder: Bool { version <= 0 }
    }

    public enum Decision: Equatable, Sendable {
        /// Übernehmen; [first] = erster Stand dieses Geräts (unbekannte Gruppe oder Platzhalter).
        case accept(first: Bool)
        /// Nicht übernehmen: [suspicious] = Signatur/Nachweis stimmt nicht, [conflict] = widersprüchlicher Stand (warnen),
        /// [chained] = signiert mit gültiger Kette, nur nicht von einem Admin des eigenen Stands.
        case reject(reason: String, suspicious: Bool = false, conflict: Bool = false, chained: Bool = false)
    }

    /// Stand [u] von [senderKey] (Hex, aus dem Umschlag) für die eigene Identität [me]; [known] = nil bei unbekannter Gruppe;
    /// [mayAdd] = [senderKey] darf einen in Gruppen aufnehmen; [isRevokedDevice] = hier als widerrufen bekannte Geräteschlüssel.
    public static func decide(_ u: GroupUpdate, senderKey: String, me: String, known: Known?, mayAdd: Bool, now: Int64,
                              isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Decision {
        guard GroupStateCodec.isValidGroupId(u.groupId) else { return .reject(reason: "Gruppen-ID") }
        if u.version > now + maxVersionSkewMs { return .reject(reason: "Version in der Zukunft") }
        let admins = Set(u.admins.filter { $0.count == GroupStateCodec.keySize }.map(\.hex))
        let members = Set(u.members.filter { $0.key.count == GroupStateCodec.keySize }.map(\.key.hex))
        guard admins.contains(senderKey) else { return .reject(reason: "Absender ist im Stand kein Admin") }
        let first = known == nil || known!.placeholder
        let signed = GroupStateCodec.isSignedId(u.groupId)
        if signed {
            switch GroupAuth.verify(u, chain: first, isRevokedDevice: isRevokedDevice) {
            case .invalid(let reason): return .reject(reason: reason, suspicious: true)
            case .valid(let by, _): if by != senderKey { return .reject(reason: "nicht vom Admin selbst zugestellt", suspicious: true) }
            }
        }
        if let known {
            if known.placeholder, let link = known.linkAdmin, link != senderKey { return .reject(reason: "nicht der Admin aus dem Link") }
            if !known.placeholder && !known.admins.contains(senderKey) {
                let chained = signed && GroupAuth.verify(u, chain: true, isRevokedDevice: isRevokedDevice).isValid
                let conflict = conflicting(u, senderKey: senderKey, known: known, admins: admins, signed: signed, chained: chained)
                return .reject(reason: "laut eigenem Stand kein Admin", conflict: conflict, chained: chained)
            }
            if u.version <= known.version { return .reject(reason: "nicht neuer") }
        } else if !members.contains(me) {
            return .reject(reason: "nicht Mitglied")
        } else if !mayAdd {
            return .reject(reason: "darf nicht hinzufügen")
        }
        return .accept(first: first)
    }

    /// Schließen sich [u] und der eigene Stand aus? Nur bei neuerer Version (ältere Stände kommen im Mesh oft verspätet).
    private static func conflicting(_ u: GroupUpdate, senderKey: String, known: Known, admins: Set<String>, signed: Bool, chained: Bool) -> Bool {
        if u.version <= known.version || known.warned.contains(senderKey) { return false }
        guard let last = known.lastBy else { return false }
        if last == senderKey || admins.contains(last) { return false }
        return !signed || chained
    }
}

/// Moderations-Aktionen in Gruppen mit signierter ID (groups/GroupModRules.kt, docs/gruppen-moderatoren.md).
public enum GroupModRules {
    public static let maxChanges = 256
    static let nameMax = 64

    /// Was dieses Gerät über die Gruppe weiß (Hex).
    public struct Known: Sendable {
        public var version: Int64
        public var members: Set<String>
        public var admins: Set<String>
        public var moderators: Set<String>
        public var banned: Set<String>

        public init(version: Int64, members: Set<String>, admins: Set<String>, moderators: Set<String>, banned: Set<String>) {
            self.version = version
            self.members = members
            self.admins = admins
            self.moderators = moderators
            self.banned = banned
        }

        /// Aus einem (admin-signierten) Stand – für neue Mitglieder, die ihn mit der Aktion bekommen.
        public static func of(_ u: GroupUpdate) -> Known {
            Known(version: u.version, members: Set(u.members.map(\.key.hex)), admins: Set(u.admins.map(\.hex)),
                  moderators: Set((u.moderators ?? []).map(\.hex)), banned: Set(u.banned.map(\.key.hex)))
        }
    }

    /// Was sich ändert: entfernt (Hex, auch durch Sperren), gesperrt (mit Namen), entsperrt (Hex), aufgenommen, davon anonym –
    /// jeweils in der Reihenfolge der Aktion.
    public struct Changes: Equatable, Sendable {
        public var removed: Set<String>
        public var banned: [GroupMember]
        public var unbanned: Set<String>
        public var added: [GroupMember]
        public var anonymous: [Data]

        public var isEmpty: Bool { removed.isEmpty && banned.isEmpty && unbanned.isEmpty && added.isEmpty }
    }

    public enum Decision: Equatable, Sendable {
        case accept(Changes)
        case reject(reason: String, suspicious: Bool = false)
    }

    public static func decide(_ m: GroupModeration, senderKey: String, known: Known, now: Int64,
                              isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Decision {
        guard m.by.count == GroupStateCodec.keySize else { return .reject(reason: "Länge", suspicious: true) }
        let by = m.by.hex
        guard by == senderKey else { return .reject(reason: "nicht vom Moderator selbst zugestellt", suspicious: true) }
        guard known.moderators.contains(by) else { return .reject(reason: "laut eigenem Stand kein Moderator") }
        guard m.version > known.version else { return .reject(reason: "nicht neuer") }
        if m.version > now + GroupStateRules.maxVersionSkewMs { return .reject(reason: "Version in der Zukunft") }
        if case .invalid(let reason) = GroupAuth.verifyModeration(m, isRevokedDevice: isRevokedDevice) { return .reject(reason: reason, suspicious: true) }
        if let p = problem(m, known: known) { return .reject(reason: p, suspicious: true) }
        return .accept(changesOf(m, known: known))
    }

    /// Antwort eines Admins auf die Rückfrage eines von einem Moderator Aufgenommenen (JoinRequest.via).
    public enum Confirm: Sendable {
        case state, deny, wait
    }

    public static func confirm(_ known: Known, requester: String, via: String) -> Confirm {
        if known.members.contains(requester) { return .state }
        if known.banned.contains(requester) { return .deny }
        if known.moderators.contains(via) || known.admins.contains(via) { return .wait }
        return .deny
    }

    /// Was an [m] gegenüber [known] nicht erlaubt ist; nil = alles erlaubt.
    public static func problem(_ m: GroupModeration, known: Known) -> String? {
        let keys = m.remove + m.unban + m.ban.map(\.key) + m.add.map(\.key)
        if m.anonymous.contains(where: { $0.count != GroupStateCodec.keySize }) { return "Schlüssellänge" }
        let addKeys = m.add.map(\.key.hex)
        if m.anonymous.map(\.hex).contains(where: { !addKeys.contains($0) }) { return "anonym ohne Aufnahme" }
        if keys.isEmpty { return "leer" }
        if keys.count > maxChanges { return "zu viele Änderungen" }
        if keys.contains(where: { $0.count != GroupStateCodec.keySize }) { return "Schlüssellänge" }
        let by = m.by.hex
        let remove = m.remove.map(\.hex)
        let ban = m.ban.map(\.key.hex)
        let unban = m.unban.map(\.hex)
        let add = addKeys
        if Set(remove).count != remove.count || Set(ban).count != ban.count || Set(unban).count != unban.count || Set(add).count != add.count {
            return "doppelt"
        }
        let privileged = known.admins.union(known.moderators).union([by])
        if (remove + ban).contains(where: { privileged.contains($0) }) { return "Admin bzw. Moderator nicht entfernbar" }
        if remove.contains(where: { !known.members.contains($0) }) { return "kein Mitglied" }
        if unban.contains(where: { !known.banned.contains($0) || ban.contains($0) }) { return "nicht gesperrt" }
        if add.contains(where: { known.members.contains($0) || privileged.contains($0) || remove.contains($0) || ban.contains($0) }) { return "schon Mitglied" }
        if add.contains(where: { known.banned.contains($0) && !unban.contains($0) }) { return "gesperrt" }
        return nil
    }

    public static func changesOf(_ m: GroupModeration, known: Known) -> Changes {
        var banned = [GroupMember]()
        for b in m.ban where !banned.contains(where: { $0.key == b.key }) { banned.append(GroupMember(key: b.key, name: GroupInvite.prefixUtf16(b.name, nameMax))) }
        let removed = Set(m.remove.map(\.hex)).union(banned.map(\.key.hex).filter { known.members.contains($0) })
        var added = [GroupMember]()
        for a in m.add where !added.contains(where: { $0.key == a.key }) { added.append(a) }
        var anonymous = [Data]()
        for a in m.anonymous where !anonymous.contains(a) { anonymous.append(a) }
        return Changes(removed: removed, banned: banned, unbanned: Set(m.unban.map(\.hex)), added: added, anonymous: anonymous)
    }

    /// Stand [u] mit den Änderungen [c] und Version [version] – für die eigene Ansicht, nicht zum Weitergeben (die Signatur gilt
    /// danach nicht mehr; auth bleibt nur als Vertrauensdaten).
    public static func applied(_ u: GroupUpdate, _ c: Changes, version: Int64) -> GroupUpdate {
        var r = u
        let bannedKeys = Set(c.banned.map(\.key.hex))
        r.members = u.members.filter { !c.removed.contains($0.key.hex) } + c.added.filter { a in !u.members.contains { $0.key == a.key } }
        r.banned = u.banned.filter { !c.unbanned.contains($0.key.hex) && !bannedKeys.contains($0.key.hex) } + c.banned
        r.anonymous = u.anonymous.filter { !c.removed.contains($0.hex) } + c.anonymous.filter { !u.anonymous.contains($0) }
        r.version = version
        return r
    }
}

/// Gruppenanrufe ein/aus (groups/GroupCalls.kt): welche Einstellung nach einem Stand gilt.
public enum GroupCalls {
    public static func offAfter(calls: Bool?, announce: Bool?, wasOff: Bool?, wasAnnounce: Bool?) -> Bool {
        if let calls { return !calls }
        return (wasOff ?? false) || (announce == true && wasAnnounce != true)
    }

    public static func offForNew(announce: Bool) -> Bool { announce }
}
