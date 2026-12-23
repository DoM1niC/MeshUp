import Foundation

/// Gruppen – Eingang (IncomingHandler der App: onGroupUpdate, applyGroupState, onGroupModeration, onJoinRequest, onGroupLeave,
/// onJoinRejected und die Gruppenvarianten von Nachricht, Reaktion, Stimme, Pin, Timer, Löschen, Bearbeiten, Lesebestätigung).
///
/// [me] ist jeweils die eigene Identität, an die der Umschlag ging: die Hauptidentität oder ein Pseudonym (anonym beigetreten,
/// Groups/Pseudonyms.swift) – eine Gruppe nimmt nur an, was an ihre eigene Identität ging (ChatRepository.selfOf).
///
/// Annahmen gegenüber der App: keine eigenen weiteren Geräte (Abgleich, Gerätelisten); die Sammel-Ablage steht in Fan/, die
/// Zählstände in Ankündigungsgruppen (Tally) in Community/Tallies.swift. Gruppen aufnehmen darf jeder (wie die Voreinstellung
/// der App, „Datenschutz → Gruppen: Jeder“).
extension Messenger {
    static let groupMessageIdPattern = #"^[A-Za-z0-9-]{1,64}$"#
    /// Fähigkeiten im Hello (Hello.FEATURE_* der App): FEATURE_GROUP_SIGNATURES – iOS signiert Gruppenstände –, was
    /// Communitys und Feed davon verarbeiten (Community/SocialFeatures.swift) und FEATURE_SHARED_CONTENT (Sammel-Ablage, Fan/).
    static let helloFeatures = 256 | socialHelloFeatures | featureSharedContent
    static let groupImageMax = 56 * 1024 * 2
    static let groupBannerMax = 120 * 1024 * 2
    /// Nach einer Moderations-Aktion zieht ein Admin den Stand frühestens so spät nach (zufällig gestreut, wie die App).
    static let moderationRepublishMinMs: UInt64 = 3_000
    static let moderationRepublishSpreadMs: UInt64 = 12_000
    /// Höchstens so viele Admins fragt ein von einem Moderator Aufgenommener nach.
    static let maxAdmissionAsks = 5
    /// Höchstens eine Absage je Person und Stunde.
    static let rejectionWindowMs: Int64 = 3_600_000

    /// Eingang der Inhalte des Bereichs Gruppen (group, groupmod, Beitrittslinks …). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onGroupPayload(_ sender: String, _ payload: GroupPayload, arrival: EnvelopeArrival, me: String? = nil) async throws {
        let me = me ?? myKey
        switch payload {
        case .update(let u): await onGroupUpdate(sender, u, me: me)
        case .moderation(let m): await onGroupModeration(sender, m, me: me)
        case .join(let r): await onJoinRequest(sender, r, me: me, arrival: arrival)
        case .joinRejected(let groupId, let reason): await onJoinRejected(sender, groupId: groupId, reason: reason, me: me)
        case .leave(let groupId, _): await onGroupLeave(sender, groupId: groupId, me: me)
        }
    }

    /// Gehört [g] zur eigenen Identität [me] (an die der Umschlag ging)?
    func ours(_ g: GroupInfo, _ me: String) -> Bool { selfKey(of: g) == me }

    /// Ist [chat] eine Gruppe (UUID, hier bekannt)?
    public nonisolated func isGroupChat(_ chat: String) -> Bool {
        GroupStateCodec.isValidGroupId(chat) && store.isGroup(chat)
    }

    // ---------------------------------------------------------------- Gruppenstand

    func onGroupUpdate(_ sender: String, _ u: GroupUpdate, me: String) async {
        guard GroupStateCodec.isValidGroupId(u.groupId) else { return }
        let existing = store.group(u.groupId)
        // Nur für die Identität, unter der man in der Gruppe ist; ein Pseudonym gibt es nur mit seiner Gruppe.
        if let existing, !ours(existing, me) { return }
        if existing == nil && me != myKey { return }
        let oldMembers = store.groupMembers(u.groupId)
        let trust = store.groupTrust(u.groupId) ?? GroupTrust()
        let known = existing.map {
            GroupStateRules.Known(version: $0.version, admins: Set(oldMembers.filter(\.admin).map(\.key)), linkAdmin: $0.peerKey,
                                  lastBy: trust.lastBy, warned: Set(trust.warned))
        }
        let now = Store.now()
        let decision = GroupStateRules.decide(u, senderKey: sender, me: me, known: known, mayAdd: existing == nil && mayAddToGroup(sender), now: now,
                                              isRevokedDevice: revokedDevice)
        if case .reject(let reason, let suspicious, let conflict, let chained) = decision {
            if suspicious { log.warning("Gruppenstand \(String(u.groupId.prefix(8)), privacy: .public) von \(String(sender.prefix(8)), privacy: .public) abgelehnt: \(reason, privacy: .public)") }
            var adopted = trust
            if chained, let known { adopted = trust.adopt(u.groupId, auth: u.auth, admins: known.admins) }
            if adopted != trust { store.saveGroupTrust(u.groupId, adopted) }
            if conflict, existing != nil { warnConflict(u.groupId, sender: sender, u, trust: adopted, me: me) }
            return
        }
        await applyGroupState(sender, u, existing: existing, oldMembers: oldMembers, trust: trust, lastBy: sender, signed: u, me: me)
    }

    /// Angenommenen Stand [u] übernehmen ([signed] = der signierte Stand des Admins, bei einer Aufnahme durch einen Moderator
    /// ohne die Aufnahme).
    func applyGroupState(_ sender: String, _ u: GroupUpdate, existing: GroupInfo?, oldMembers: [GroupMemberInfo], trust: GroupTrust,
                         lastBy: String, signed: GroupUpdate, me: String) async {
        let now = Store.now()
        var names = [String: String]()
        var order = [String]()
        for m in u.members where m.key.count == 32 {
            let k = m.key.hex
            if names[k] == nil { order.append(k) }
            names[k] = String(m.name.prefix(Messenger.maxName))
        }
        let admins = Set(u.admins.filter { $0.count == 32 }.map(\.hex))
        let anonymous = Set(u.anonymous.filter { $0.count == 32 }.map(\.hex))
        let oldModerators = Set(oldMembers.filter { $0.moderator && !$0.admin }.map(\.key))
        let moderators = (u.moderators.map { Set($0.filter { $0.count == 32 }.map(\.hex)) } ?? oldModerators)
            .filter { names[$0] != nil && !admins.contains($0) }
        let iAmMember = names[me] != nil
        let iAmAdmin = admins.contains(me)
        let main = me == myKey
        var g = existing ?? GroupInfo(id: u.groupId, name: "", version: 0, active: false, createdAt: now)
        let before = existing
        g.name = String(u.name.prefix(Messenger.maxName)).trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty ?? String(localized: "Gruppe")
        g.version = u.version
        g.active = iAmMember
        g.peerKey = nil
        g.inviteSecret = iAmAdmin || moderators.contains(me) ? (u.invite.flatMap { $0.count == 16 ? $0.hex : nil } ?? existing?.inviteSecret) : nil
        g.pinAdminsOnly = u.pinAdminsOnly ?? existing?.pinAdminsOnly ?? false
        if u.announce != nil {
            g.description = u.description.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).utf16.prefix(GroupStateCodec.maxDescription)) ?? "" }?.nilIfEmpty
            g.communityId = u.communityId.flatMap { GroupStateCodec.isSignedId(u.groupId) && GroupStateCodec.isSignedId($0) && $0 != u.groupId ? $0 : nil }
        }
        g.announce = u.announce ?? existing?.announce ?? false
        g.callsOff = GroupCalls.offAfter(calls: u.calls, announce: u.announce, wasOff: existing?.callsOff, wasAnnounce: existing?.announce)
        // Bilder: nur übernehmen, wenn die Bytes zum Hash passen; ohne Hash weg.
        var avatar: Data?? = .none
        var banner: Data?? = .none
        (g.avatarHash, avatar) = Messenger.groupImage(hash: u.avatarHash, bytes: u.avatar, oldHash: existing?.avatarHash, limit: Messenger.groupImageMax)
        (g.bannerHash, banner) = Messenger.groupImage(hash: u.bannerHash, bytes: u.banner, oldHash: existing?.bannerHash, limit: Messenger.groupBannerMax)
        let members = order.map { GroupMemberInfo(key: $0, name: names[$0] ?? "", admin: admins.contains($0), anonymous: anonymous.contains($0), moderator: moderators.contains($0)) }
        var seenBans = Set<String>()
        let bans = u.banned.filter { $0.key.count == 32 && seenBans.insert($0.key.hex).inserted }
            .map { GroupMemberInfo(key: $0.key.hex, name: String($0.name.prefix(Messenger.maxName))) }
        store.saveGroup(g, members: members, bans: bans)
        if case .some(let a) = avatar { store.setGroupAvatar(g.id, a) }
        if case .some(let b) = banner { store.setGroupBanner(g.id, b) }
        // Gründer und Ernennungen merken, von wem der Stand kam, und (für Moderatoren) den signierten Stand.
        var adopted = trust.adopt(u.groupId, auth: signed.auth, admins: admins)
        adopted.lastBy = lastBy
        if let state = Messenger.adminStateOf(signed) { adopted.adminState = state }
        store.saveGroupTrust(u.groupId, adopted)
        // Namen der Mitglieder kennen (anonyme nicht als Kontakt) und ihre Nodes, solange nichts Besseres bekannt ist. Unter einem
        // Pseudonym keine Kontakte: Das echte Konto soll die Mitglieder nicht kennen (Mesh-Nodes sähen sonst, wen es beobachtet).
        for m in u.members where m.key.count == 32 && main {
            let k = m.key.hex
            guard !isMine(k), !anonymous.contains(k) else { continue }
            var c = ensureContact(k, name: names[k] ?? "")
            if c.nodes.isEmpty && !m.nodes.isEmpty {
                c.nodes = NodeAddress.clean(m.nodes, allowLocal: configuration.allowLocalNodes)
                store.upsert(c)
            }
        }
        await contactsChanged()
        // Mitglied: den Admins einmal die eigenen Postfächer nennen (Payload.Nodes) – nie von einem Pseudonym.
        if iAmMember && main { await shareMailboxWithAdmins(admins) }
        // Communitys (Community/): beigelegten Stand übernehmen, über die Gruppe der Ankündigungsgruppe beitreten, entfernt → vergessen.
        // Nur mit der Hauptidentität (anonym gibt es keine Community).
        if main { await afterCommunityGroupState(sender, signed, member: iAmMember) }

        let by = memberLabel(sender, names: names, anonymous: anonymous, me: me)
        let oldKeys = Set(oldMembers.map(\.key))
        guard let before, before.version > 0 else {
            if iAmMember {
                let joinedViaLink = before != nil && !before!.active
                let note = joinedViaLink ? GroupNote(.joinedYou, text: g.name) : GroupNote(.addedYou, by: by, text: g.name)
                addGroupNote(g.id, note, sender: sender)
                _ = await adoptHeld(g.id)
                notifyGroup(g.id, text: groupNoteFallback(note))
            }
            emit(.changed(chat: g.id))
            return
        }
        if before.name != g.name { addGroupNote(g.id, GroupNote(.renamed, by: by, text: g.name), sender: sender) }
        if before.avatarHash != g.avatarHash { addGroupNote(g.id, GroupNote(g.avatarHash != nil ? .iconChanged : .iconRemoved, by: by), sender: sender) }
        if before.pinAdminsOnly != g.pinAdminsOnly { addGroupNote(g.id, GroupNote(g.pinAdminsOnly ? .pinAdmins : .pinAll, by: by), sender: sender) }
        if before.description != g.description {
            addGroupNote(g.id, GroupNote(g.description != nil ? .description : .descriptionRemoved, by: by), sender: sender)
        }
        if before.announce != g.announce { addGroupNote(g.id, GroupNote(g.announce ? .announceOn : .announceOff, by: by), sender: sender) }
        if before.callsOff != g.callsOff { addGroupNote(g.id, GroupNote(g.callsOff ? .callsOff : .callsOn, by: by), sender: sender) }
        for key in moderators.subtracting(oldModerators).sorted() {
            addGroupNote(g.id, key == me ? GroupNote(.moderatorOnMe, by: by) : GroupNote(.moderatorOn, by: by, names: [memberLabel(key, names: names, anonymous: anonymous, me: me)]), sender: sender)
        }
        for key in oldModerators.subtracting(moderators).sorted() where names[key] != nil && !admins.contains(key) {
            addGroupNote(g.id, key == me ? GroupNote(.moderatorOffMe, by: by) : GroupNote(.moderatorOff, by: by, names: [memberLabel(key, names: names, anonymous: anonymous, me: me)]), sender: sender)
        }
        let added = order.filter { !oldKeys.contains($0) }
        let removed = oldMembers.map(\.key).filter { names[$0] == nil }
        if !added.isEmpty {
            addGroupNote(g.id, GroupNote(.membersAdded, by: by, names: added.map { $0 == me ? GroupNote.me : memberLabel($0, names: names, anonymous: anonymous, me: me) }), sender: sender)
        }
        if !removed.isEmpty {
            let oldNames = Dictionary(oldMembers.map { ($0.key, $0.name) }, uniquingKeysWith: { a, _ in a })
            let oldAnonymous = Set(oldMembers.filter(\.anonymous).map(\.key))
            let labels = removed.map { $0 == me ? GroupNote.me : (oldAnonymous.contains($0) ? GroupNote.anonymous(oldNames[$0]?.nilIfEmpty) : (oldNames[$0]?.nilIfEmpty ?? displayName($0))) }
            let bannedKeys = Set(bans.map(\.key))
            addGroupNote(g.id, GroupNote(removed.allSatisfy { bannedKeys.contains($0) } ? .membersRemovedBanned : .membersRemoved, by: by, names: labels), sender: sender)
        }
        await catchUpNewMembers(g.id, added.filter { $0 != me }, since: u.version)
        // Nachrichten neuer Mitglieder, die vor diesem Stand ankamen: jetzt hinter „… hat … hinzugefügt“.
        if await adoptHeld(g.id) { notifyGroup(g.id, text: nil) }
        emit(.changed(chat: g.id))
    }

    /// Bild aus einem Stand: (neuer Hash, neue Bytes – .none = unverändert, .some(nil) = entfernen).
    static func groupImage(hash: Data?, bytes: Data?, oldHash: Data?, limit: Int) -> (Data?, Data??) {
        guard let hash else { return (nil, .some(nil)) }
        if hash == oldHash { return (oldHash, .none) }
        guard let bytes, bytes.count <= limit, Messenger.imageHash(bytes) == hash else { return (oldHash, .none) }
        return (hash, .some(bytes))
    }

    /// Prüfsumme eines Gruppen- bzw. Profilbilds (MediaFiles.avatarHash): die ersten 16 Byte von SHA-256.
    static func imageHash(_ bytes: Data) -> Data { Crypto.sha256(bytes).prefix(16) }

    /// Admin-signierter Stand zum Merken (GroupTrust.adminState) – ohne Bilder und Geheimnis.
    static func adminStateOf(_ u: GroupUpdate) -> Data? {
        guard u.auth?.sig != nil else { return nil }
        var bare = u
        bare.invite = nil
        bare.avatar = nil
        bare.banner = nil
        bare.community = nil
        return try? Payload.group(.update(bare)).encode()
    }

    static func decodeAdminState(_ data: Data?, groupId: String) -> GroupUpdate? {
        guard let data, case .group(.update(let u)) = try? Payload.decode(data), u.groupId == groupId else { return nil }
        return u
    }

    private func warnConflict(_ groupId: String, sender: String, _ u: GroupUpdate, trust: GroupTrust, me: String) {
        log.warning("Widersprüchlicher Gruppenstand \(String(groupId.prefix(8)), privacy: .public) von \(String(sender.prefix(8)), privacy: .public) – nicht übernommen")
        store.saveGroupTrust(groupId, trust.warnedAbout(sender))
        var names = [String: String]()
        for m in u.members where m.key.count == 32 { names[m.key.hex] = String(m.name.prefix(Messenger.maxName)) }
        let anonymous = Set(u.anonymous.filter { $0.count == 32 }.map(\.hex))
        addGroupNote(groupId, GroupNote(.stateConflict, by: memberLabel(sender, names: names, anonymous: anonymous, me: me)), sender: sender)
        emit(.changed(chat: groupId))
    }

    // ---------------------------------------------------------------- Moderation

    func onGroupModeration(_ sender: String, _ m: GroupModeration, me: String) async {
        guard GroupStateCodec.isSignedId(m.groupId) else { return }
        let existing = store.group(m.groupId)
        if let existing, !ours(existing, me) { return }
        if existing == nil && me != myKey { return }
        let now = Store.now()
        let addsMe = m.add.contains { $0.key.count == 32 && $0.key.hex == me }
        // Früher Mitglied und jetzt wieder aufgenommen: ein neuerer beigelegter Admin-Stand gilt – geprüft wie bei einem Neuen.
        let rejoin = existing.map { e in e.version > 0 && !e.active && m.state.map { $0.groupId == m.groupId && $0.version > e.version } == true && addsMe } ?? false
        if let existing, existing.version > 0, !rejoin {
            let members = store.groupMembers(m.groupId)
            let bans = store.groupBans(m.groupId)
            let known = moderationKnown(existing, members: members, bans: bans)
            switch GroupModRules.decide(m, senderKey: sender, known: known, now: now, isRevokedDevice: revokedDevice) {
            case .reject(let reason, let suspicious):
                if suspicious { log.warning("Moderation in \(String(m.groupId.prefix(8)), privacy: .public) abgelehnt: \(reason, privacy: .public)") }
            case .accept(let changes):
                await applyModeration(existing, members: members, bans: bans, changes, m, sender: sender, me: me)
            }
            return
        }
        // Neu aufgenommen: nur mit Admin-Stand und nur, wenn ich dabei bin.
        guard let base = m.state, base.groupId == m.groupId, addsMe else { return }
        let placeholder = existing.map { $0.version <= 0 } ?? false
        let viaLink = placeholder && existing?.peerKey == sender
        if existing != nil && !placeholder && !rejoin { return }
        if !viaLink && placeholder { return }
        // „Wer darf mich hinzufügen: Meine Kontakte“ gilt auch für Moderatoren; wer über einen Link beitritt, will es selbst.
        if !viaLink && me == myKey && !mayAddToGroup(sender) { return }
        guard case .valid(let adminBy, _) = GroupAuth.verify(base, chain: true, isRevokedDevice: revokedDevice) else {
            log.warning("Aufnahme in \(String(m.groupId.prefix(8)), privacy: .public): beigelegter Stand ungültig")
            return
        }
        guard case .accept(let changes) = GroupModRules.decide(m, senderKey: sender, known: .of(base), now: now, isRevokedDevice: revokedDevice) else { return }
        var merged = GroupModRules.applied(base, changes, version: m.version)
        merged.invite = nil
        let trust = store.groupTrust(m.groupId) ?? GroupTrust()
        await applyGroupState(sender, merged, existing: existing, oldMembers: store.groupMembers(m.groupId), trust: trust, lastBy: adminBy, signed: base, me: me)
        await askAdmission(m, base: base)
    }

    func moderationKnown(_ g: GroupInfo, members: [GroupMemberInfo], bans: [GroupMemberInfo]) -> GroupModRules.Known {
        GroupModRules.Known(version: g.version, members: Set(members.map(\.key)), admins: Set(members.filter(\.admin).map(\.key)),
                            moderators: Set(members.filter { $0.moderator && !$0.admin }.map(\.key)), banned: Set(bans.map(\.key)))
    }

    /// Nach der Aufnahme durch einen Moderator: merken, wer aufgenommen hat, und bei den Admins nachfragen.
    private func askAdmission(_ m: GroupModeration, base: GroupUpdate) async {
        guard let g = store.group(m.groupId), g.active, g.version == m.version else { return }
        let by = m.by.hex
        var trust = store.groupTrust(m.groupId) ?? GroupTrust()
        trust.admittedBy = by
        trust.admittedVersion = m.version
        store.saveGroupTrust(m.groupId, trust)
        await sendAdmissionAsk(g.id, by: by, admins: base.admins.filter { $0.count == 32 }.map(\.hex))
    }

    func sendAdmissionAsk(_ groupId: String, by: String, admins: [String]) async {
        guard let g = store.group(groupId), let keys = senderKeys(of: g) else { return }
        let me = selfKey(of: g)
        var seen = Set<String>()
        let targets = admins.filter { $0 != by && $0 != me && seen.insert($0).inserted }.prefix(Messenger.maxAdmissionAsks)
        guard !targets.isEmpty else { return }
        let request = JoinRequest(groupId: groupId, secret: Data(), name: "", anonymous: g.anonymous, via: Data(hex: by))
        var ids = [String]()
        for admin in targets {
            if let id = try? seal(.group(.join(request)), to: admin, messageId: nil, from: keys) { ids.append(id) }
        }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Aufnahmen durch einen Moderator, die noch kein Admin bestätigt hat, erneut nachfragen (beim Start).
    func reaskAdmissions() async {
        for g in store.groups() {
            guard var trust = store.groupTrust(g.id), let by = trust.admittedBy else { continue }
            let adminVersion = Messenger.decodeAdminState(trust.adminState, groupId: g.id)?.version
            if !g.active || !trust.admissionOpen(adminStateVersion: adminVersion) {
                trust.admittedBy = nil
                trust.admittedVersion = 0
                store.saveGroupTrust(g.id, trust)
                continue
            }
            await sendAdmissionAsk(g.id, by: by, admins: store.groupMembers(g.id).filter(\.admin).map(\.key))
        }
    }

    private func onAdmissionDenied(_ sender: String, _ g: GroupInfo) {
        guard g.active, var trust = store.groupTrust(g.id) else { return }
        let adminVersion = Messenger.decodeAdminState(trust.adminState, groupId: g.id)?.version
        guard trust.admissionOpen(adminStateVersion: adminVersion) else { return }
        guard store.groupMembers(g.id).contains(where: { $0.key == sender && $0.admin }) else { return }
        trust.admittedBy = nil
        trust.admittedVersion = 0
        store.saveGroupTrust(g.id, trust)
        var ended = g
        ended.active = false
        ended.inviteSecret = nil
        store.upsertGroup(ended)
        let note = GroupNote(.admissionNotConfirmed)
        addGroupNote(g.id, note, sender: sender)
        notifyGroup(g.id, text: groupNoteFallback(note))
        emit(.changed(chat: g.id))
    }

    private func applyModeration(_ g: GroupInfo, members: [GroupMemberInfo], bans: [GroupMemberInfo], _ c: GroupModRules.Changes,
                                 _ m: GroupModeration, sender: String, me: String) async {
        let removedMe = c.removed.contains(me)
        let addedMe = c.added.contains { $0.key.hex == me }
        let moderatorHere = members.contains { $0.key == me && $0.moderator && !$0.admin }
        let anonymousAdded = Set(c.anonymous.map(\.hex))
        for k in c.removed { store.deleteGroupMember(g.id, k) }
        if !c.banned.isEmpty { store.upsertGroupBans(g.id, c.banned.map { GroupMemberInfo(key: $0.key.hex, name: $0.name) }) }
        for k in c.unbanned { store.deleteGroupBan(g.id, k) }
        if !c.added.isEmpty {
            store.upsertGroupMembers(g.id, c.added.map {
                GroupMemberInfo(key: $0.key.hex, name: String($0.name.prefix(Messenger.maxName)), anonymous: anonymousAdded.contains($0.key.hex))
            })
        }
        var updated = g
        updated.version = m.version
        updated.active = !removedMe && (g.active || addedMe)
        if removedMe {
            updated.inviteSecret = nil
        } else if moderatorHere, let invite = m.invite, invite.count == 16 {
            updated.inviteSecret = invite.hex
        }
        store.upsertGroup(updated)
        var names = Dictionary(members.map { ($0.key, $0.name) }, uniquingKeysWith: { a, _ in a })
        for a in c.added { names[a.key.hex] = a.name }
        for b in bans where names[b.key] == nil { names[b.key] = b.name }
        let anonymous = Set(members.filter(\.anonymous).map(\.key)).union(anonymousAdded)
        let by = memberLabel(sender, names: names, anonymous: anonymous, me: me)
        func label(_ k: String) -> String { k == me ? GroupNote.me : memberLabel(k, names: names, anonymous: anonymous, me: me) }
        let bannedKeys = c.banned.map(\.key.hex)
        let removedOnly = c.removed.subtracting(bannedKeys).sorted()
        if !removedOnly.isEmpty { addGroupNote(g.id, GroupNote(.membersRemoved, by: by, names: removedOnly.map(label)), sender: sender) }
        let bannedMembers = bannedKeys.filter { c.removed.contains($0) }
        if !bannedMembers.isEmpty { addGroupNote(g.id, GroupNote(.membersRemovedBanned, by: by, names: bannedMembers.map(label)), sender: sender) }
        let bannedOthers = bannedKeys.filter { !c.removed.contains($0) }
        if !bannedOthers.isEmpty { addGroupNote(g.id, GroupNote(.membersBanned, by: by, names: bannedOthers.map(label)), sender: sender) }
        for k in c.unbanned.sorted() { addGroupNote(g.id, GroupNote(.memberUnbanned, by: by, names: [label(k)]), sender: sender) }
        if !c.added.isEmpty { addGroupNote(g.id, GroupNote(.membersAdded, by: by, names: c.added.map { label($0.key.hex) }), sender: sender) }
        for a in c.added where me == myKey {
            let k = a.key.hex
            guard !isMine(k), !anonymousAdded.contains(k) else { continue }
            var contact = ensureContact(k, name: String(a.name.prefix(Messenger.maxName)))
            if contact.nodes.isEmpty && !a.nodes.isEmpty {
                contact.nodes = NodeAddress.clean(a.nodes, allowLocal: configuration.allowLocalNodes)
                store.upsert(contact)
            }
        }
        await catchUpNewMembers(g.id, c.added.map(\.key.hex).filter { $0 != me }, since: m.version)
        if await adoptHeld(g.id) { notifyGroup(g.id, text: nil) }
        emit(.changed(chat: g.id))
        // Admin: Ergebnis als neuen signierten Stand nachziehen – zufällig verzögert; kam bis dahin ein neuerer Stand, entfällt es.
        // Mit dem Konto nur das Hauptgerät (IncomingHandler.onGroupModeration), damit nicht jedes eigene Gerät neu verteilt.
        if members.contains(where: { $0.key == me && $0.admin }) && (me != myKey || isPrimary) {
            let delay = Messenger.moderationRepublishMinMs + UInt64.random(in: 0..<Messenger.moderationRepublishSpreadMs)
            let removed = Array(c.removed)
            let added = c.added.map(\.key.hex)
            let renew = !c.banned.isEmpty
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: delay * 1_000_000)
                await self?.republishModerated(g.id, version: m.version, removed: removed, added: added, renewInvite: renew)
            }
        }
    }

    // ---------------------------------------------------------------- Verlassen, Beitritt, Absage

    func onGroupLeave(_ sender: String, groupId: String, me: String) async {
        guard GroupStateCodec.isValidGroupId(groupId), let g = store.group(groupId), ours(g, me) else { return }
        let members = store.groupMembers(groupId)
        guard let leaving = members.first(where: { $0.key == sender }) else { return }
        store.deleteGroupMember(groupId, sender)
        let rest = members.filter { $0.key != sender }
        // Ohne Admin wird die Gruppe sonst unveränderlich: dann sind alle Admin – nur nicht, wo nur Admins senden.
        if !rest.isEmpty && !rest.contains(where: \.admin) && !g.announce {
            store.upsertGroupMembers(groupId, rest.map { var m = $0; m.admin = true; m.moderator = false; return m })
        }
        let name = leaving.anonymous ? GroupNote.anonymous(leaving.name.nilIfEmpty) : displayName(sender)
        addGroupNote(groupId, GroupNote(.memberLeft, names: [name]), sender: sender)
        // Admin einer Community verlässt ihre Ankündigungsgruppe: dort kein Admin mehr (Community/) – nur mit der Hauptidentität.
        if me == myKey { communityMemberLeft(groupId, key: sender) }
        emit(.changed(chat: groupId))
    }

    /// Beitrittsanfrage über den Einladungslink (bzw. Rückfrage oder über die Community). Mit dem Konto erscheint sie auf allen
    /// eigenen Geräten und wird genau einmal entschieden (IncomingHandler.onJoinRequest, Groups/Messenger+GroupDevices.swift):
    /// das Hauptgerät gleich (kam sie verspätet und gibt es weitere Geräte, nach kurzer Wartezeit), ein Zweitgerät, das sie direkt
    /// bekam, nach kurzer Wartezeit – was über die Brücke kam, entscheidet das Hauptgerät.
    func onJoinRequest(_ sender: String, _ r: JoinRequest, me: String, arrival: EnvelopeArrival? = nil) async {
        guard GroupStateCodec.isValidGroupId(r.groupId), let g = store.group(r.groupId), g.active, ours(g, me) else { return }
        guard store.groupMembers(g.id).contains(where: { $0.key == me && ($0.admin || $0.moderator) }) else { return }
        if me == myKey {
            guard let wait = joinWaitMs(arrival: arrival) else {
                log.info("Beitrittsanfrage von \(String(sender.prefix(8)), privacy: .public) für \(String(g.id.prefix(8)), privacy: .public) über die Brücke – entscheidet das Hauptgerät")
                return
            }
            if wait > 0 { return decideJoinLater(sender, r, me: me, waitMs: wait) }
        }
        await decideJoin(sender, r, me: me, afterWait: false)
    }

    /// Entscheiden ([afterWait] = nach der Wartezeit: was ein anderes eigenes Gerät schon entschieden hat, bleibt).
    func decideJoin(_ sender: String, _ r: JoinRequest, me: String, afterWait: Bool) async {
        guard GroupStateCodec.isValidGroupId(r.groupId), let g = store.group(r.groupId), g.active, ours(g, me) else { return }
        let members = store.groupMembers(g.id)
        let admin = members.contains { $0.key == me && $0.admin }
        let moderator = !admin && g.signed && members.contains { $0.key == me && $0.moderator }
        // Rückfrage eines von einem Moderator Aufgenommenen: nur Admins antworten.
        if let via = r.via, r.secret.isEmpty, r.community == nil {
            if admin && via.count == 32 { await confirmAdmission(g, members: members, requester: sender, via: via.hex) }
            return
        }
        if !admin && (!moderator || r.secret.isEmpty) { return }
        let isMember = members.contains { $0.key == sender }
        if afterWait && joinAlreadyDecided(g.id, requester: sender) {
            log.info("Beitrittsanfrage von \(String(sender.prefix(8)), privacy: .public) für \(String(g.id.prefix(8)), privacy: .public) hat ein anderes eigenes Gerät schon entschieden")
            return
        }
        // Communitys (Community/): über die Community mit Nachweis bzw. mit offener Einladung ohne Geheimnis; volle Ankündigungsgruppe.
        // Nur mit der Hauptidentität (anonym gibt es keine Community).
        let gate = me == myKey ? await communityJoinGate(g, requester: sender, r, admin: admin, isMember: isMember) : nil
        if gate == false { return }
        if gate == nil {
            guard let secret = g.inviteSecret.flatMap({ Data(hex: $0) }) else { return }
            guard Crypto.constantTimeEquals(secret, r.secret) else {
                log.info("Beitrittsanfrage mit ungültigem Link für \(String(g.id.prefix(8)), privacy: .public)")
                await rejectJoin(g.id, requester: sender, reason: JoinRejection.invalidLink)
                return
            }
        }
        if store.groupBans(g.id).contains(where: { $0.key == sender }) {
            await rejectJoin(g.id, requester: sender, reason: JoinRejection.banned)
            return
        }
        if isMember {
            // Schon aufgenommen: nur ihm den aktuellen Stand (etwa nach einer Neuinstallation).
            if admin { await sendGroupStateTo(g.id, key: sender) }
            return
        }
        let name = String(r.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName)).nilIfEmpty ?? String(localized: "Anonym")
        if !admin {
            let ok = await acceptJoinAsModerator(g.id, key: sender, name: name, anonymous: r.anonymous)
            if ok, await adoptHeld(g.id) { notifyGroup(g.id, text: nil) }
            return
        }
        store.upsertGroupMembers(g.id, [GroupMemberInfo(key: sender, name: name, anonymous: r.anonymous)])
        var updated = g
        updated.version = nextGroupVersion(g)
        store.upsertGroup(updated)
        let label = r.anonymous ? GroupNote.anonymous(name) : (store.contact(sender)?.displayName.nilIfEmpty ?? name)
        addGroupNote(g.id, GroupNote(.memberJoinedLink, names: [label]), sender: sender)
        if !r.anonymous && me == myKey { ensureContact(sender, name: name) }
        await broadcastGroup(g.id, imagesFor: [sender])
        if await adoptHeld(g.id) { notifyGroup(g.id, text: nil) }
        emit(.changed(chat: g.id))
    }

    private func confirmAdmission(_ g: GroupInfo, members: [GroupMemberInfo], requester: String, via: String) async {
        let known = moderationKnown(g, members: members, bans: store.groupBans(g.id))
        switch GroupModRules.confirm(known, requester: requester, via: via) {
        case .state: await sendGroupStateTo(g.id, key: requester)
        case .deny: await rejectJoin(g.id, requester: requester, reason: JoinRejection.notConfirmed)
        case .wait: break
        }
    }

    /// Absage an [requester] – höchstens eine je Person und Stunde (sonst ließe sich der Admin als Spam-Schleuder nutzen).
    func rejectJoin(_ groupId: String, requester: String, reason: Int) async {
        let key = "groups.rejected.\(requester)"
        let now = Store.now()
        if let last = store.setting(key).flatMap({ Int64($0) }), now - last < Messenger.rejectionWindowMs { return }
        store.setSetting(key, String(now))
        guard let keys = senderKeys(in: groupId) else { return }
        syncJoinRejected(groupId, requester: requester) // entschieden – auch für die eigenen Geräte (Devices/Messenger+OwnSyncLists.swift)
        if let id = try? seal(.group(.joinRejected(groupId: groupId, reason: reason)), to: requester, messageId: nil, from: keys) {
            await engine.announce([id])
            await refreshWanted()
        }
    }

    func onJoinRejected(_ sender: String, groupId: String, reason: Int, me: String) async {
        guard GroupStateCodec.isValidGroupId(groupId), var g = store.group(groupId), ours(g, me) else { return }
        if reason == JoinRejection.notConfirmed {
            onAdmissionDenied(sender, g)
            return
        }
        // Nur gültig, solange wir auf Aufnahme warten – und nur vom Admin aus dem Link.
        if g.active || g.version != 0 { return }
        if let peer = g.peerKey, peer != sender { return }
        let kind: GroupNote.Kind = switch reason {
        case JoinRejection.banned: .joinRejectedBanned
        case JoinRejection.full: .joinRejectedFull
        case JoinRejection.notInCommunity: .joinRejectedCommunity
        default: .joinRejectedInvalidLink
        }
        g.version = -1
        store.upsertGroup(g)
        let note = GroupNote(kind)
        addGroupNote(groupId, note, sender: sender)
        notifyGroup(groupId, text: groupNoteFallback(note))
        emit(.changed(chat: groupId))
    }

    // ---------------------------------------------------------------- Inhalte in Gruppen

    /// Gruppenvarianten der Inhalte aus Messenger.envelopeOpened: true = erledigt (nicht mehr als Einzelchat behandeln).
    func groupContent(_ sender: String, _ content: Payload, me: String? = nil) async throws -> Bool {
        let me = me ?? myKey
        switch content {
        case .message(let m):
            guard m.groupId != nil else { return false }
            try await onGroupMessage(sender, m, quiet: false, me: me)
            // Ankündigung, deren Verfasser den Stand verteilt (Community/Tallies.swift): merken – nie unter einem Pseudonym.
            if m.tally && me == myKey { learnTallyAuthor(sender) }
            return true
        case .reaction(let messageId, let emoji, let groupId, let at):
            guard let groupId else { return false }
            onGroupReaction(sender, groupId: groupId, messageId: messageId, emoji: emoji, at: at, me: me)
            return true
        case .vote(let pollId, let choices, let groupId, let at):
            guard let groupId else { return false }
            guard let m = groupTarget(groupId, pollId, me: me), m.poll != nil, !m.pollClosed, isMember(sender, of: groupId) else { return true }
            let options = m.poll?.options.count ?? 0
            guard choices.allSatisfy({ $0 >= 0 && $0 < options }), Set(choices).count == choices.count, choices.count <= 1 || m.poll?.multiple == true else { return true }
            if store.setVote(chat: groupId, pollId: m.id, voter: sender, choices: choices, at: min(at, Store.now())) {
                emit(.changed(chat: groupId))
                // Ankündigungsgruppe, eigene Umfrage: Stand entprellt an die Mitglieder (Community/Tallies.swift).
                tallyChanged(m)
            }
            return true
        case .pollClose(let pollId, let groupId, let closedAt, let votes):
            guard let groupId else { return false }
            // Nur der Ersteller beendet; gleiche ID eines anderen liegt unter „id~absender“. Fehlt die Umfrage noch (auch, weil der
            // Gruppenstand noch fehlt), wartet der Endstand auf sie (Chats/EarlyChanges.swift).
            let candidates = [pollId, "\(pollId)~\(sender.prefix(8))"].compactMap { store.message($0, chat: groupId) }
            if !candidates.contains(where: { $0.sender == sender || $0.outgoing }) {
                try rememberEarlyPollClose(sender, content)
                return true
            }
            guard let g = store.group(groupId), g.active, ours(g, me) else { return true }
            guard let poll = candidates.first(where: { $0.sender == sender && !$0.outgoing }), poll.poll != nil, !poll.pollClosed else { return true }
            var final = [String: ChatMessage.Vote]()
            for v in votes.prefix(4096) where v.voter.count == 32 { final[v.voter.hex] = .init(choices: v.choices, at: v.at) }
            store.closePoll(chat: groupId, pollId: poll.id, votes: final, at: closedAt)
            emit(.changed(chat: groupId))
            return true
        case .timer(let groupId, let disappearingMs, let at):
            guard let groupId else { return false }
            guard let g = store.group(groupId), ours(g, me), store.groupMembers(groupId).contains(where: { $0.key == sender && $0.admin }) else { return true }
            guard disappearingMs >= 0 else { return true }
            applyTimer(chat: groupId, ms: disappearingMs, at: at, byMe: false)
            return true
        case .pin(let messageId, let durationMs, let groupId, let at):
            guard let groupId else { return false }
            guard let g = store.group(groupId), ours(g, me), let member = store.groupMembers(groupId).first(where: { $0.key == sender }) else { return true }
            if g.pinAdminsOnly && !member.admin { return true }
            if let local = store.message(messageId, chat: groupId), local.deleted || local.kind == .system { return true }
            let who = member.anonymous ? GroupNote.anonymous(member.name.nilIfEmpty) : displayName(sender, fallback: member.name)
            if applyPin(chat: groupId, id: messageId, durationMs: durationMs, at: at, by: who) { emit(.changed(chat: groupId)) }
            return true
        case .delete(let ids):
            try onGroupDelete(sender, ids: Array(ids.prefix(200)), me: me)
            return false
        case .edit(let id, let text, let editedAt, let mentions):
            // Noch in keinem Chat (auch nicht im Einzelchat): merken.
            try rememberEarlyEdit(sender, content)
            onGroupEdit(sender, id: id, text: text, editedAt: editedAt, mentions: mentions, me: me)
            return false
        case .readReceipt(let ids, let at):
            onGroupReadReceipt(sender, ids: Array(ids.prefix(500)), at: at, me: me)
            return false
        case .media(.opened(let ids, _)) where me != myKey:
            // An ein Pseudonym: nur die eigenen Nachrichten der anonymen Gruppe (sonst onMediaPayload).
            onOpened(sender, ids: ids, me: me)
            return true
        case .media(.locationUpdate(let u)):
            // Live-Standort eines Mitglieds: nur vom ursprünglichen Absender, in der Gruppe seiner Nachricht.
            guard let chat = store.chatOfMessage(u.messageId), let g = store.group(chat), ours(g, me) else { return false }
            if store.message(u.messageId, chat: chat)?.sender == sender { applyLocationUpdate(u, chat: chat) }
            return true
        default:
            return false
        }
    }

    func isMember(_ key: String, of groupId: String) -> Bool {
        store.groupMembers(groupId).contains { $0.key == key }
    }

    /// Nachricht [id] in Gruppe [groupId] (auch unter „id~…“ abgelegt); nil = keine bzw. Hinweis oder gelöscht.
    private func groupTarget(_ groupId: String, _ id: String, me: String) -> ChatMessage? {
        guard let g = store.group(groupId), g.active, ours(g, me), id.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil else { return nil }
        guard let m = store.message(id, chat: groupId), !m.deleted, m.kind != .system else { return nil }
        return m
    }

    private func onGroupReaction(_ sender: String, groupId: String, messageId: String, emoji: String, at: Int64, me: String) {
        guard emoji.utf16.count <= 32, !emoji.contains(where: \.isLetter) else { return }
        guard let m = groupTarget(groupId, messageId, me: me), isMember(sender, of: groupId) else { return }
        // Mit Benachrichtigung bei Reaktionen auf eigene Nachrichten (Notifications/ReactionNotice.swift).
        if applyReaction(chat: groupId, messageId: m.id, from: sender, emoji: emoji, at: min(at, Store.now())) {
            emit(.changed(chat: groupId))
            // Ankündigungsgruppe, eigene Nachricht: Stand entprellt an die Mitglieder (Community/Tallies.swift).
            tallyChanged(m)
        }
    }

    /// Löschen für alle in Gruppen: eigene Nachrichten des Absenders; fremde, wenn er Admin ist bzw. (signierte Gruppe)
    /// Moderator und der Verfasser kein Admin oder Moderator.
    private func onGroupDelete(_ sender: String, ids: [String], me: String) throws {
        var changed = Set<String>()
        var missing = [String]()
        for id in ids {
            let found = store.groupMessages(id: id).filter { ($0.id == id || $0.sender == sender) && store.group($0.chat).map { ours($0, me) } == true }
            if found.isEmpty { missing.append(id) }
            for m in found where !m.deleted && m.kind != .system {
                let author = m.outgoing ? me : (m.sender ?? "")
                var allowed = author == sender && !m.outgoing
                if !allowed && author != sender, let g = store.group(m.chat), g.active {
                    let members = store.groupMembers(m.chat)
                    if let deleter = members.first(where: { $0.key == sender }) {
                        let privileged = Set(members.filter { $0.admin || $0.moderator }.map(\.key))
                        allowed = deleter.admin || (deleter.moderator && g.signed && !privileged.contains(author))
                    }
                }
                guard allowed else { continue }
                try? store.db.execute("UPDATE messages SET text = '', deleted = 1 WHERE chat = ? AND id = ?", [.text(m.chat), .text(m.id)])
                changed.insert(m.chat)
            }
        }
        // Noch vor dem Gruppenstand zurückgehalten: gar nicht erst übernehmen.
        if !missing.isEmpty {
            var held = PendingGroupMessages.decode(store.heldGroupMessages(), now: Store.now())
            if held.remove(senderKey: sender, messageIds: missing) { store.saveHeldGroupMessages(held.encode()) }
            // Noch gar nicht hier (anderer Weg, später nachgereicht): merken, sonst erschiene sie danach doch noch.
            try rememberEarlyDeletes(sender, missing)
        }
        for chat in changed { emit(.changed(chat: chat)) }
    }

    private func onGroupEdit(_ sender: String, id: String, text: String, editedAt: Int64, mentions: [Mention], me: String) {
        var edited = false
        // Erst nach allen Gruppen merken: Dieselbe Nachricht kann in mehreren stehen.
        defer { if edited { store.noteEdited(id, at: editedAt) } }
        for m in store.groupMessages(id: id) where m.sender == sender && !m.outgoing && !m.deleted && m.kind == .text {
            guard let g = store.group(m.chat), ours(g, me) else { continue }
            // Beide Zeitpunkte stammen aus der Uhr des Absenders – das Zeitfenster lässt sich also prüfen.
            guard Messenger.difference(editedAt, m.sentAt) <= Messenger.editWindowMs + 60_000, editedAt > store.editedAt(id) else { continue }
            let body = String(text.prefix(Messenger.maxText))
            guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            store.editMessage(chat: m.chat, id: m.id, text: body)
            edited = true
            store.setGroupMessageInfo(chat: m.chat, id: m.id, sender: sender, mentions: Mention.clean(mentions, text: body))
            emit(.changed(chat: m.chat))
        }
    }

    /// Lesebestätigung eines Mitglieds für eigene Gruppennachrichten; wer den Chat öffnet, liest alles darin bis dahin.
    private func onGroupReadReceipt(_ sender: String, ids: [String], at: Int64, me: String) {
        let own = store.ownGroupMessages(ids: ids).filter { store.group($0.chat).map { ours($0, me) } == true }
        guard !own.isEmpty else { return }
        var newest = [String: Int64]()
        for m in own {
            store.raiseGroupReceipt(chat: m.chat, messageId: m.id, member: sender, to: .read)
            refreshGroupStatus(chat: m.chat, messageId: m.id)
            newest[m.chat] = max(newest[m.chat] ?? .min, m.receivedAt)
        }
        for (chat, t) in newest {
            for id in store.deliveredUnreadBefore(chat: chat, member: sender, before: t) {
                store.raiseGroupReceipt(chat: chat, messageId: id, member: sender, to: .read)
                refreshGroupStatus(chat: chat, messageId: id)
            }
            emit(.changed(chat: chat))
        }
    }

    // ---------------------------------------------------------------- Nachrichten

    /// Gruppennachricht: nur von Mitgliedern einer Gruppe mit gültigem Stand; fehlt der Stand noch, wartet sie.
    /// Liefert true, wenn sie gespeichert ist und benachrichtigen würde.
    @discardableResult
    func onGroupMessage(_ sender: String, _ m: MessagePayload, quiet: Bool, notify: Bool = true, me: String? = nil) async throws -> Bool {
        let me = me ?? myKey
        guard let groupId = m.groupId, GroupStateCodec.isValidGroupId(groupId),
              m.id.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil else { return false }
        // „Für alle gelöscht“ war schneller hier als die Nachricht selbst (Chats/EarlyChanges.swift).
        if store.earlyDeleted(sender: sender, id: m.id) { return false }
        let g = store.group(groupId)
        let members = g == nil ? [] : store.groupMembers(groupId)
        let member = members.first { $0.key == sender }
        let action = GroupArrival.decide(
            known: g != nil, ours: g.map { ours($0, me) } ?? false, banned: g != nil && store.groupBans(groupId).contains { $0.key == sender },
            member: member != nil, version: g?.version ?? 0, main: me == myKey, announce: g?.announce ?? false,
            admin: member?.admin == true || member?.moderator == true
        )
        switch action {
        case .store: break
        case .drop: return false
        case .hold:
            try hold(sender, m, groupId: groupId, quiet: quiet, me: me)
            return false
        }
        guard let g else { return false }
        let now = Store.now()
        let text = String((m.text ?? "").prefix(Messenger.maxText))
        // Live gehörter Funkspruch (Calls/Messenger+GroupRadio): still und als gehört. Antworten in einem Thread zählen erst im Thread.
        let heardLive = groupVoiceHeardLive(m)
        // Auf einem anderen eigenen Gerät schon gelesen bzw. gelöscht (Devices/Messenger+OwnSyncSend.swift).
        let ahead = ownArrival(m.id)
        if ahead.drop { return false }
        // Thread geprüft und nie verschachtelt, Rückfall-Antwort auf die Wurzel (Chats/ThreadRules.swift).
        let (thread, replyTo) = incomingThread(m, chat: groupId, id: m.id)
        let read = (reads(groupId) && thread == nil) || heardLive || ahead.read
        var message = ChatMessage(
            id: m.id, chat: groupId, outgoing: false, kind: m.unsupported.isEmpty ? .text : .unsupported, text: text, sentAt: m.sentAt,
            receivedAt: store.arrivalTime(chat: groupId, now: now), status: .delivered, read: read, replyTo: replyTo,
            expiresAt: Messenger.expiry(from: now, after: m.expiresInMs),
            edited: false, deleted: false
        )
        let isNew = try store.insertNew(message)
        if !isNew {
            // Gleiche ID von einem anderen Absender: nicht verwerfen (sonst könnte ein Mitglied Nachrichten anderer „wegfangen“),
            // sondern unter eigener ID ablegen.
            guard let existing = store.message(m.id, chat: groupId), existing.sender != sender, !(existing.outgoing && sender == me) else { return false }
            message.id = "\(m.id)~\(sender.prefix(8))"
            guard try store.insertNew(message) else { return false }
            log.warning("Nachrichten-ID \(m.id, privacy: .public) doppelt vergeben, gespeichert als \(message.id, privacy: .public)")
        }
        let mentions = m.poll == nil ? Mention.clean(m.mentions, text: text) : []
        store.setGroupMessageInfo(chat: groupId, id: message.id, sender: sender, mentions: mentions)
        let link = m.link.flatMap { $0.url.hasPrefix("https://") || $0.url.hasPrefix("http://") ? $0 : nil }
        let poll = m.poll.flatMap { p in text.isEmpty || p.options.count < 2 ? nil : PollInfo(options: Array(p.options.prefix(12)), multiple: p.multiple, endsAt: p.endsAt) }
        if poll != nil || link != nil || thread != nil || m.forwarded {
            store.setExtras(chat: groupId, id: message.id, poll: poll, link: link, thread: thread, forwarded: m.forwarded)
        }
        if let image = m.image, image.count <= Envelope.maxSize {
            store.setImage(chat: groupId, id: message.id, data: image, width: m.imageWidth, height: m.imageHeight)
        }
        // Sprachnachricht im Umschlag (Funkspruch u. a., Calls/Messenger+GroupRadio).
        let voice = await applyGroupVoice(groupId, message.id, m, heard: heardLive)
        // Weitere Medien: Alben, Dateien, Karten, Standort, Sticker, Einmal-Medien (Groups/Messenger+GroupMedia.swift).
        let mediaPreview = await applyGroupMedia(groupId, message.id, m, anonymous: g.anonymous, now: now)
        ownArrived(chat: groupId, id: message.id, ahead)
        // Bearbeitet bzw. beendet, bevor sie hier ankam: gleich in der neuen Fassung.
        let edited = try await applyEarly(sender, id: m.id, stored: message.id, chat: groupId, me: me)
        emit(.changed(chat: groupId))
        let notifies = !read && !quiet
        if notifies && notify && mayNotify(groupId, message: message.id) {
            let name = member.map { $0.anonymous ? GroupNote.anonymous($0.name.nilIfEmpty) : displayName(sender, fallback: $0.name) } ?? displayName(sender)
            let shown = edited ?? text
            let body = m.poll != nil ? "📊 " + shown : (edited == nil ? mediaPreview : nil) ?? (m.image != nil ? "📷 " + shown : voice ?? shown)
            emit(.incoming(chat: groupId, messageId: message.id, sender: g.name, preview: "\(Messenger.plainLabel(name)): \(ThreadRules.preview(body, thread: thread))"))
        }
        if read && !ahead.read { readAlong(groupId, id: message.id) }
        if read { await sendGroupReadReceipts(groupId, ids: [message.id]) }
        return notifies
    }

    /// Wirft, wenn die Datenbank nicht schreiben konnte – dann bleibt der Umschlag unquittiert und kommt wieder.
    private func hold(_ sender: String, _ m: MessagePayload, groupId: String, quiet: Bool, me: String) throws {
        guard let payload = try? Payload.message(m).encode() else { return }
        let now = Store.now()
        var held = PendingGroupMessages.decode(store.heldGroupMessages(), now: now)
        let entry = PendingGroupMessages.Entry(groupId: groupId, senderKey: sender, messageId: m.id, payload: payload, receivedAt: now, quiet: quiet,
                                               selfKey: me == myKey ? nil : me)
        guard held.add(entry, now: now) else { return }
        try store.writeHeldGroupMessages(held.encode())
        log.info("Nachricht \(String(m.id.prefix(8)), privacy: .public) für Gruppe \(String(groupId.prefix(8)), privacy: .public) kam vor dem Gruppenstand – zurückgehalten")
    }

    /// Zurückgehaltene Nachrichten von jetzt bestätigten Mitgliedern übernehmen – ohne selbst zu benachrichtigen; true, wenn eine
    /// davon benachrichtigen soll.
    func adoptHeld(_ groupId: String) async -> Bool {
        guard let data = store.heldGroupMessages(), !data.isEmpty else { return false }
        let now = Store.now()
        var held = PendingGroupMessages.decode(data, now: now)
        guard let g = store.group(groupId), g.active, g.version > 0 else {
            store.saveHeldGroupMessages(held.encode())
            return false
        }
        let members = Set(store.groupMembers(groupId).map(\.key)), banned = Set(store.groupBans(groupId).map(\.key))
        let ready = held.take(groupId, selfKey: g.selfKey, members: members, banned: banned, now: now)
        guard !ready.isEmpty else {
            store.saveHeldGroupMessages(held.encode())
            return false
        }
        // Erst danach neu schreiben: Endet die App mitten in der Schleife, stehen alle noch da (was schon im Chat ist, erkennt
        // onGroupMessage an der ID). Was scheitert, wartet auf den nächsten Gruppenstand – der Absender hat seine Quittung längst.
        var failed = [PendingGroupMessages.Entry]()
        defer {
            // Frisch gelesen: Während der Schleife kann etwas dazugekommen oder gelöscht worden sein.
            var rest = PendingGroupMessages.decode(store.heldGroupMessages(), now: now)
            for e in rest.take(groupId, selfKey: g.selfKey, members: members, banned: banned, now: now) where failed.contains(e) || !ready.contains(e) {
                rest.add(e, now: now)
            }
            store.saveHeldGroupMessages(rest.encode())
        }
        var notifies = false
        for e in ready {
            guard case .message(let m) = try? Payload.decode(e.payload), m.id == e.messageId, m.groupId == groupId else { continue }
            if store.contact(e.senderKey)?.blocked == true { continue }
            let fresh = PendingGroupMessages.notifies(e, now: now)
            do {
                if try await onGroupMessage(e.senderKey, m, quiet: !fresh, notify: false, me: selfKey(of: g)) { notifies = true }
            } catch {
                log.warning("Zurückgehaltene Nachricht \(String(e.messageId.prefix(8)), privacy: .public) nicht übernommen – bleibt zurückgehalten")
                failed.append(e)
            }
        }
        return notifies
    }

    // ---------------------------------------------------------------- Zustellstand

    /// Umschlag einer Gruppennachricht übergeben, zugestellt bzw. abgelaufen (Hooks in Messenger): true = war einer.
    func groupEnvelopeStatus(_ e: StoredEnvelope, _ status: MessageStatus) -> Bool {
        guard let tag = e.messageId, let (chat, messageId) = Messenger.groupEnvelopeTag(tag) else { return false }
        if status == .failed {
            if !e.transmitted { store.raiseStatus(chat: chat, ids: [messageId], to: .failed) }
        } else {
            store.raiseGroupReceipt(chat: chat, messageId: messageId, member: e.recipient, to: status)
            refreshGroupStatus(chat: chat, messageId: messageId)
        }
        emit(.changed(chat: chat))
        return true
    }

    /// Kennung eines Umschlags einer Gruppennachricht: „Gruppen-ID/Nachrichten-ID“.
    static func groupEnvelopeTag(chat: String, messageId: String) -> String { "\(chat)/\(messageId)" }

    static func groupEnvelopeTag(_ tag: String) -> (String, String)? {
        guard let slash = tag.firstIndex(of: "/") else { return nil }
        let chat = String(tag[..<slash])
        guard GroupStateCodec.isValidGroupId(chat) else { return nil }
        return (chat, String(tag[tag.index(after: slash)...]))
    }

    func refreshGroupStatus(chat: String, messageId: String) {
        let states = Array(store.groupReceipts(chat: chat, messageId: messageId).values)
        guard let computed = GroupReceipts.aggregate(states) else { return }
        store.raiseStatus(chat: chat, ids: [messageId], to: computed)
    }

    // ---------------------------------------------------------------- Namen und Hinweise

    /// Name eines Mitglieds für Hinweise: eigener „Du“, anonyme gekennzeichnet, sonst Kontakt- bzw. Gruppenname.
    func memberLabel(_ key: String, names: [String: String], anonymous: Set<String>, me: String? = nil) -> String {
        if key == (me ?? myKey) || isMine(key) { return String(localized: "Du") }
        let name = names[key]?.nilIfEmpty
        if anonymous.contains(key) { return GroupNote.anonymous(name) }
        return store.contact(key)?.displayName.nilIfEmpty.flatMap { $0 == String(key.prefix(8)) ? nil : $0 } ?? name ?? String(key.prefix(8))
    }

    func displayName(_ key: String, fallback: String = "") -> String {
        if let c = store.contact(key) {
            let n = c.displayName
            if n != String(key.prefix(8)) { return n }
        }
        return fallback.nilIfEmpty ?? String(key.prefix(8))
    }

    /// Kennzeichen in Namen ([GroupNote.anonymousPrefix]) als lesbarer Text (Benachrichtigungen).
    static func plainLabel(_ s: String) -> String {
        if s == GroupNote.me { return String(localized: "dich") }
        if s.hasPrefix(GroupNote.anonymousPrefix) {
            let name = String(s.dropFirst(GroupNote.anonymousPrefix.count)).nilIfEmpty ?? String(localized: "Anonym")
            return String(localized: "\(name) (anonym)")
        }
        return s
    }

    /// [refersTo] = Nachricht, zu der Antippen springt.
    func addGroupNote(_ groupId: String, _ note: GroupNote, sender: String? = nil, refersTo: String? = nil) {
        let now = Store.now()
        let id = "g\(now)-\(UInt32.random(in: 0...UInt32.max))"
        store.insert(ChatMessage(id: id, chat: groupId, outgoing: sender == nil, kind: .system, text: note.encoded(), sentAt: now, receivedAt: now,
                                 status: .read, read: true, replyTo: refersTo, expiresAt: 0, edited: false, deleted: false))
        if let sender { store.setGroupMessageInfo(chat: groupId, id: id, sender: sender, mentions: []) }
    }

    /// Kurztext eines Hinweises für Benachrichtigungen (ohne Übersetzung der Oberfläche).
    func groupNoteFallback(_ note: GroupNote) -> String {
        switch note.kind {
        case .addedYou: return String(localized: "\(Messenger.plainLabel(note.by ?? "")) hat dich zur Gruppe „\(note.text ?? "")“ hinzugefügt")
        case .joinedYou: return String(localized: "Du bist der Gruppe „\(note.text ?? "")“ beigetreten")
        case .joinRejectedBanned: return String(localized: "Beitritt abgelehnt — du bist in dieser Gruppe gesperrt.")
        case .joinRejectedFull: return String(localized: "Beitritt abgelehnt — diese Community ist voll.")
        case .joinRejectedCommunity: return String(localized: "Beitritt abgelehnt — der Admin konnte nicht bestätigen, dass du in der Community bist.")
        case .joinRejectedInvalidLink: return String(localized: "Beitritt abgelehnt — der Einladungslink ist ungültig oder wurde zurückgesetzt.")
        case .admissionNotConfirmed:
            return String(localized: "Ein Admin hat deine Aufnahme nicht bestätigt — wer dich aufgenommen hat, ist in dieser Gruppe kein Moderator mehr. Du bist nicht in der Gruppe.")
        default: return ""
        }
    }

    /// Benachrichtigung für die Gruppe (nicht, wenn sie offen ist; stumm nur, wenn ich gemeint bin): [text] = Hinweis, sonst die neueste Nachricht.
    func notifyGroup(_ groupId: String, text: String?) {
        guard let g = store.group(groupId), !(openChat == groupId && foreground) else { return }
        if let text, !text.isEmpty {
            guard !store.chatSettings(groupId).muted else { return }
            emit(.incoming(chat: groupId, messageId: "note-\(Store.now())", sender: g.name, preview: text))
            return
        }
        guard let last = store.messages(chat: groupId, limit: 1).last, !last.outgoing, !last.read, last.kind != .system, mayNotify(groupId, message: last.id) else { return }
        let name = last.sender.map { key in
            store.groupMembers(groupId).first { $0.key == key }.map { $0.anonymous ? Messenger.plainLabel(GroupNote.anonymous($0.name.nilIfEmpty)) : displayName(key, fallback: $0.name) }
                ?? displayName(key)
        } ?? ""
        emit(.incoming(chat: groupId, messageId: last.id, sender: g.name, preview: name.isEmpty ? last.text : "\(name): \(last.text)"))
    }
}
