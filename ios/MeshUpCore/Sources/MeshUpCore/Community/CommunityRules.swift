import Foundation

/// MeshUp-Communitys (docs/communities-meshup.md, groups/CommunityRules.kt der App) – reine Regeln: wann ein Gerät einen
/// Community-Stand übernimmt ([decide]), ob die genannte Ankündigungsgruppe dazu passt ([announcementFits]) und ob ein Admin eine
/// Beitrittsanfrage über die Community annimmt ([join], [proves]).
public enum CommunityRules {
    /// Höchstens so viele Mitglieder in der Ankündigungsgruppe: Jede Ankündigung geht einzeln an jedes (Fan-out).
    public static let maxMembers = 256

    /// Was dieses Gerät über die Community weiß. Schlüssel als Hex; [dissolved] = hier schon aufgelöst (endgültig).
    public struct Known: Equatable, Sendable {
        public var version: Int64
        public var admins: Set<String>
        public var dissolved = false

        public init(version: Int64, admins: Set<String>, dissolved: Bool = false) {
            self.version = version
            self.admins = admins
            self.dissolved = dissolved
        }
    }

    /// Stand [c]. [known] = nil, wenn die Community hier unbekannt ist; [own] = von einem eigenen Gerät (nur die Version zählt);
    /// [welcome] = eine unbekannte Community darf kommen (Mitglied bzw. wartend in ihrer Ankündigungsgruppe, oder der Stand lag
    /// einem eben übernommenen Gruppenstand bei, der dieselbe Community nennt). Wer zustellt, ist egal – es zählt die Signatur
    /// eines Admins (beim ersten Stand mit Kette bis zum Gründer). Aufgelöst bleibt aufgelöst.
    public static func decide(_ c: CommunityUpdate, known: Known?, own: Bool, welcome: Bool, now: Int64,
                              isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> GroupStateRules.Decision {
        guard CommunityCodec.isValidId(c.communityId) else { return .reject(reason: "Community-ID") }
        guard GroupStateCodec.isValidGroupId(c.announcement) else { return .reject(reason: "Ankündigungsgruppe") }
        if c.version > now + GroupStateRules.maxVersionSkewMs { return .reject(reason: "Version in der Zukunft") }
        if known?.dissolved == true { return .reject(reason: "aufgelöst") }
        let first = known == nil
        if own {
            if let known, c.version <= known.version { return .reject(reason: "nicht neuer") }
            return .accept(first: first)
        }
        let by: String
        switch CommunityAuth.verify(c, chain: first, isRevokedDevice: isRevokedDevice) {
        case .invalid(let reason): return .reject(reason: reason, suspicious: true)
        case .valid(let signer, _): by = signer
        }
        if let known {
            if !known.admins.contains(by) {
                if case .valid = CommunityAuth.verify(c, chain: true, isRevokedDevice: isRevokedDevice) {
                    return .reject(reason: "laut eigenem Stand kein Admin", chained: true)
                }
                return .reject(reason: "laut eigenem Stand kein Admin")
            }
            if c.version <= known.version { return .reject(reason: "nicht neuer") }
        } else if !welcome {
            return .reject(reason: "nicht Mitglied")
        }
        return .accept(first: first)
    }

    /// Passt die genannte Ankündigungsgruppe zu dem, was dieses Gerät über sie weiß ([isGroup], [version] ihres Stands, [parentId] =
    /// ihre Community laut eigenem Stand)? Eine Gruppe mit Stand muss die Community selbst nennen; ein Platzhalter darf noch ohne
    /// sein – sonst könnte jeder eine fremde Gruppe zur Ankündigungsgruppe seiner Community erklären und sie mit „aufgelöst“ beenden.
    public static func announcementFits(communityId: String, isGroup: Bool, version: Int64, parentId: String?) -> Bool {
        isGroup && (parentId == communityId || (version <= 0 && parentId == nil))
    }

    /// Darf ein Mitglied in einer Gruppe mit [announce] Nachrichten schicken? Nur Admins (Reaktionen und Stimmen alle).
    public static func mayPost(announce: Bool, senderIsAdmin: Bool) -> Bool { !announce || senderIsAdmin }

    // MARK: Beitritt über die Community

    /// Was ein Admin über die Community weiß, an deren Gruppe [targetId] eine Anfrage geht.
    public struct JoinContext: Sendable {
        public var targetId: String
        /// Community laut signiertem Stand der Zielgruppe; nil = keine.
        public var targetCommunity: String?
        /// Community, Ankündigungsgruppe und Gruppen laut eigenem Stand der Community; nil = hier unbekannt.
        public var community: String?
        public var announcement: String?
        public var groups: Set<String>
        /// Mitglieder der nachweisenden Gruppen laut eigenen Ständen (Hex).
        public var localMembers: Set<String>
        /// Eigene Stände der nachweisenden Gruppen (ID → Version): Ein Nachweis muss neuer sein.
        public var localVersions: [String: Int64] = [:]
        public var banned: Bool
        public var memberCount: Int

        public init(targetId: String, targetCommunity: String?, community: String?, announcement: String?, groups: Set<String>,
                    localMembers: Set<String>, localVersions: [String: Int64] = [:], banned: Bool, memberCount: Int) {
            self.targetId = targetId
            self.targetCommunity = targetCommunity
            self.community = community
            self.announcement = announcement
            self.groups = groups
            self.localMembers = localMembers
            self.localVersions = localVersions
            self.banned = banned
            self.memberCount = memberCount
        }
    }

    public enum Join: Equatable, Sendable {
        case accept
        /// Ablehnen mit [reason] (JoinRejection) bzw. [silent] ohne Antwort (kaputte Anfrage).
        case reject(reason: Int, why: String, silent: Bool = false)
    }

    /// Beitrittsanfrage [r] von [requester] über die Community (leeres Geheimnis): Zur Ankündigungsgruppe weist eine verknüpfte
    /// Gruppe nach, zu einer verknüpften Gruppe die Ankündigungsgruppe – laut eigenem Stand oder mit [JoinRequest.proof].
    public static func join(_ r: JoinRequest, requester: String, ctx: JoinContext, isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Join {
        guard let community = r.community else { return .reject(reason: JoinRejection.invalidLink, why: "ohne Community", silent: true) }
        guard let known = ctx.community, known == community, let announcement = ctx.announcement else {
            return .reject(reason: JoinRejection.notInCommunity, why: "Community hier unbekannt")
        }
        if ctx.targetCommunity != community { return .reject(reason: JoinRejection.notInCommunity, why: "Gruppe gehört nicht zur Community") }
        if r.anonymous { return .reject(reason: JoinRejection.notInCommunity, why: "anonym über die Community") }
        let toAnnouncement = ctx.targetId == announcement
        if !toAnnouncement && !ctx.groups.contains(ctx.targetId) { return .reject(reason: JoinRejection.notInCommunity, why: "Gruppe nicht in der Community") }
        if ctx.banned { return .reject(reason: JoinRejection.banned, why: "gesperrt") }
        if toAnnouncement && ctx.memberCount >= maxMembers { return .reject(reason: JoinRejection.full, why: "voll") }
        if ctx.localMembers.contains(requester) { return .accept }
        let sources = toAnnouncement ? ctx.groups : [announcement]
        return proves(r.proof, requester: requester, groupIds: sources, communityId: community, knownVersions: ctx.localVersions,
                      isRevokedDevice: isRevokedDevice)
            ? .accept : .reject(reason: JoinRejection.notInCommunity, why: "kein Nachweis")
    }

    /// Weist [proof] nach, dass [requester] Mitglied einer der Gruppen [groupIds] der Community [communityId] ist? Nur signierte
    /// Stände mit Format 2 und Kette bis zum Gründer; kennt das Gerät die Gruppe selbst, zählt nur ein neuerer Stand.
    public static func proves(_ proof: GroupUpdate?, requester: String, groupIds: Set<String>, communityId: String,
                              knownVersions: [String: Int64] = [:], isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> Bool {
        guard let proof, groupIds.contains(proof.groupId), proof.communityId == communityId else { return false }
        if let known = knownVersions[proof.groupId], proof.version <= known { return false }
        guard GroupStateCodec.isSignedId(proof.groupId), proof.auth?.sig2 != nil else { return false }
        guard case .valid = GroupAuth.verify(proof, chain: true, isRevokedDevice: isRevokedDevice) else { return false }
        return proof.members.contains { $0.key.hex == requester } && !proof.anonymous.contains { $0.hex == requester }
    }

    /// Ein Gruppenstand als Nachweis: ohne Einladungsgeheimnis, Bilder und beigelegten Community-Stand.
    public static func proofOf(_ u: GroupUpdate) -> GroupUpdate {
        var p = u
        p.invite = nil
        p.avatar = nil
        p.banner = nil
        p.community = nil
        return p
    }

    /// Name ohne Zeilenumbrüche und Leerraum außen, höchstens [Messenger.maxName] Zeichen; nil = leer.
    public static func cleanName(_ name: String?) -> String? {
        guard let name else { return nil }
        let flat = name.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        return String(flat.unicodeScalars.prefix(Messenger.maxName).map(Character.init)).trimmingCharacters(in: .whitespaces).nilIfEmpty
    }

    /// Beschreibung ohne Leerraum außen, höchstens GroupStateCodec.maxDescription Zeichen; nil = keine.
    public static func cleanDescription(_ text: String?) -> String? {
        guard let t = text?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        return String(t.utf16.prefix(GroupStateCodec.maxDescription))?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
    }
}

/// Einladungen zu Communitys (groups/CommunityInviteRules.kt der App) – reine Regeln.
public enum CommunityInviteRules {
    /// So lange gilt eine Einladung (beim Empfänger ab Empfang, beim Einladenden ab dem Senden).
    public static let ttlMs: Int64 = 30 * 24 * 3_600_000
    /// Höchstens so viele offene eingehende Einladungen (älteste fallen weg).
    public static let maxIncoming = 50
    public static let maxPerSend = CommunityRules.maxMembers

    public static func isValidId(_ id: String) -> Bool { id.range(of: #"^[A-Za-z0-9-]{1,64}$"#, options: .regularExpression) != nil }

    /// Eingehende Einladung [i] von [sender]: gültig, wenn sie den Link vollständig trägt, ihr Stand gültig signiert ist (Kette bis
    /// zum Gründer), [sender] darin Admin ist und – kennt das Gerät die Community – auch laut eigenem Stand. nil = gültig, sonst der
    /// Grund.
    public static func check(_ i: CommunityInvitation, sender: String, known: CommunityRules.Known?, member: Bool, now: Int64,
                             isRevokedDevice: @escaping (String) -> Bool = { _ in false }) -> String? {
        guard isValidId(i.id) else { return "ID" }
        guard CommunityCodec.isValidId(i.communityId) else { return "Community-ID" }
        guard GroupStateCodec.isSignedId(i.announcement), GroupStateCodec.isValidGroupId(i.announcement), i.announcement != i.communityId else {
            return "Ankündigungsgruppe"
        }
        guard i.secret?.count == 16 else { return "Geheimnis" }
        guard let state = i.state else { return "ohne Stand" }
        guard state.communityId == i.communityId, state.announcement == i.announcement else { return "Stand passt nicht" }
        if state.version > now + GroupStateRules.maxVersionSkewMs { return "Version in der Zukunft" }
        guard case .valid = CommunityAuth.verify(state, chain: true, isRevokedDevice: isRevokedDevice) else { return "Signatur" }
        guard state.admins.contains(where: { $0.key.hex == sender }) else { return "Absender kein Admin" }
        if let known, !known.admins.contains(sender) { return "laut eigenem Stand kein Admin" }
        if known?.dissolved == true || state.dissolved { return "aufgelöst" }
        if member { return "schon Mitglied" }
        return nil
    }

    /// Ende einer eingehenden Einladung in der eigenen Uhr: Restlaufzeit laut Absender (höchstens [ttlMs]) ab Empfang.
    public static func localUntil(until: Int64, sentAt: Int64, now: Int64) -> Int64 { now + min(max(Messenger.difference(until, sentAt), 0), ttlMs) }

    public static func alive(_ row: CommunityInviteInfo, now: Int64) -> Bool { row.until <= 0 || row.until > now }

    public static func open(_ row: CommunityInviteInfo, now: Int64) -> Bool { row.state == .open && alive(row, now: now) }

    /// Was oben im Reiter steht: eingehende, offene bzw. angenommene, nicht abgelaufene – je Community die neueste.
    public static func shown(_ rows: [CommunityInviteInfo], now: Int64) -> [CommunityInviteInfo] {
        var seen = Set<String>()
        return rows.filter { !$0.outgoing && $0.state != .declined && alive($0, now: now) }
            .sorted { $0.sentAt > $1.sentAt }
            .filter { seen.insert($0.communityId).inserted }
    }

    /// „Eingeladen“ bzw. „Abgelehnt“ in der Mitgliederliste: ausgehende, nicht abgelaufene, je Person die neueste – ohne Mitglieder.
    public static func pending(_ rows: [CommunityInviteInfo], members: Set<String>, now: Int64) -> [CommunityInviteInfo] {
        var seen = Set<String>()
        return rows.filter { $0.outgoing && $0.state != .accepted && alive($0, now: now) && !members.contains($0.peerKey) }
            .sorted { $0.sentAt > $1.sentAt }
            .filter { seen.insert($0.peerKey).inserted }
    }

    /// Gilt die Antwort [answer] von [sender] für [row]? „abgelehnt“ nur vom Eingeladenen einer eigenen Einladung, „zurückgezogen“
    /// nur vom Einladenden einer eingehenden.
    /// [own]: von einem anderen eigenen Gerät im Abgleich – dann gilt jede der drei Antworten.
    public static func answerApplies(_ row: CommunityInviteInfo, sender: String, answer: Int, own: Bool = false) -> Bool {
        if own { return [CommunityInviteAnswer.accepted, CommunityInviteAnswer.declined, CommunityInviteAnswer.revoked].contains(answer) }
        return switch answer {
        case CommunityInviteAnswer.declined: row.outgoing && row.peerKey == sender
        case CommunityInviteAnswer.revoked: !row.outgoing && row.peerKey == sender
        default: false
        }
    }

    /// Nimmt der Einladende [requester] für die Ankündigungsgruppe [groupId] mit der Einladung [row] auf, auch wenn das
    /// Geheimnis nicht mehr stimmt? Nur eine eigene, offene, nicht abgelaufene Einladung an genau ihn für diese Gruppe.
    public static func admits(_ row: CommunityInviteInfo?, groupId: String, requester: String, now: Int64) -> Bool {
        guard let row else { return false }
        return row.outgoing && row.peerKey == requester && row.announcement == groupId && open(row, now: now)
    }

    /// Wen „Kontakte einladen“ anbietet: weder Mitglied noch gesperrt noch offen eingeladen, nie ich selbst.
    public static func candidates(_ contacts: [String], members: Set<String>, banned: Set<String>, invited: Set<String>, me: String) -> [String] {
        var seen = Set<String>()
        return contacts.filter { !members.contains($0) && !banned.contains($0) && !invited.contains($0) && $0 != me && seen.insert($0).inserted }
    }
}
