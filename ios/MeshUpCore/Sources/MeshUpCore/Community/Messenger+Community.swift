import Foundation

/// MeshUp-Communitys (docs/communities-meshup.md, data/MeshCommunities.kt und data/CommunityInvites.kt der App): eine Community
/// ist ein signierter Stand wie eine Gruppe; ihre Mitglieder sind die Mitglieder ihrer Ankündigungsgruppe A (nur Admins senden),
/// dazu verknüpfte Gruppen. Hier: Empfang und Übernahme der Stände, Verteilen, Anlegen, Gruppen verknüpfen, Einladungen, Beitritt
/// über Link, Einladung bzw. Nachweis, Verlassen und Auflösen. „Reaktionen nur an die Admins“ (Payload.Tally) steht in
/// Community/Tallies.swift; mehrere eigene Geräte kennt iOS nicht.
extension Messenger {
    /// Kennung für Ereignisse, die nur Communitys betreffen (Reiter „Communitys“).
    public static let communityEventChat = "~community"

    /// Eingang der Inhalte des Bereichs Communitys, Broadcast-Listen und Netze. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onCommunityPayload(_ sender: String, _ payload: CommunityPayload, arrival: EnvelopeArrival) async throws {
        guard sender != myKey, !isBlocked(sender) else { return }
        switch payload {
        case .update(let c): await onCommunityUpdate(sender, c)
        case .inviteAnswer(let a): onCommunityInviteAnswer(sender, a)
        // Stand der Reaktionen und Stimmen in Ankündigungsgruppen (Community/Tallies.swift) – an Pseudonyme kommt er nie hierher.
        case .tally(let t): onTally(sender, t)
        }
    }

    // ---------------------------------------------------------------- Lesen

    /// Communitys im Reiter, nach Namen: in denen ich Mitglied bin (bzw. auf Aufnahme warte) oder noch in einer ihrer Gruppen,
    /// dazu aufgelöste, bis man sie aus der Liste nimmt.
    public func communities() -> [CommunityInfo] {
        store.communities().filter { c in
            guard !c.archived else { return false }
            guard c.active else { return true }
            if let a = c.announcement, let g = store.group(a), g.active || g.version == 0 { return true }
            return c.linked.contains { store.group($0.groupId).map { $0.active && $0.communityId == c.id } == true }
        }.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    public func community(_ id: String) -> CommunityInfo? { store.community(id) }

    public func communityAvatar(_ id: String) -> Data? { store.communityAvatar(id) }

    /// Vorschaubild einer Gruppe laut Community-Stand (für nicht beigetretene Gruppen).
    public func communityGroupThumb(_ id: String, groupId: String) -> Data? { store.communityGroupThumb(id, groupId) }

    public func isCommunityAdmin(_ id: String) -> Bool { store.community(id)?.admins.contains { $0.key == myKey } == true }

    /// Mitglied der Ankündigungsgruppe (= der Community)?
    public func isCommunityMember(_ id: String) -> Bool {
        guard let a = store.community(id)?.announcement, let g = store.group(a) else { return false }
        return g.active && g.version > 0
    }

    /// Mitglieder der Community = Mitglieder ihrer Ankündigungsgruppe: ich zuerst, dann Admins, dann nach Namen.
    public func communityMembers(_ id: String) -> [GroupMemberInfo] {
        guard let a = store.community(id)?.announcement else { return [] }
        return store.groupMembers(a).sorted { x, y in
            if (x.key == myKey) != (y.key == myKey) { return x.key == myKey }
            if x.admin != y.admin { return x.admin }
            return displayName(x.key, fallback: x.name).localizedCaseInsensitiveCompare(displayName(y.key, fallback: y.name)) == .orderedAscending
        }
    }

    /// Die Community, deren Ankündigungsgruppe [groupId] ist; nil = keine.
    public func communityOfAnnouncement(_ groupId: String) -> String? {
        store.communitiesNaming(groupId).first { $0.announcement && store.community($0.community) != nil }?.community
    }

    /// Community, zu der die Gruppe [groupId] gehört (Hinweis „Community · …“ im Chatkopf und in der Gruppeninfo): verknüpfte
    /// Gruppe laut ihrer communityId, sonst die Community, deren Ankündigungsgruppe sie ist – auch eine aufgelöste. nil = keine.
    public func communityOfGroup(_ groupId: String) -> CommunityInfo? {
        if let id = store.group(groupId)?.communityId, let c = store.community(id) { return c }
        return communityOfAnnouncement(groupId).flatMap { store.community($0) }
    }

    /// [communityOfGroup] für alle Gruppen auf diesem Gerät (Gruppen-ID → Community), ohne Gruppen ohne Community.
    public func groupCommunities() -> [String: CommunityInfo] {
        var out = [String: CommunityInfo]()
        for g in store.groups() {
            if let c = communityOfGroup(g.id) { out[g.id] = c }
        }
        return out
    }

    /// Gruppen, die sich der Community hinzufügen lassen: eigene signierte Gruppen, in denen ich Admin bin, ohne Community und
    /// keine Ankündigungsgruppe – nie eine, in der ich unter einem Pseudonym bin (MeshCommunities: selfKey == null).
    public func linkableGroups(_ id: String) -> [GroupInfo] {
        store.groups().filter { g in
            g.active && g.version > 0 && g.signed && g.communityId == nil && g.id != id && g.selfKey == nil && isGroupAdmin(g.id)
                && !store.communitiesNaming(g.id).contains { $0.announcement }
        }.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func communityKnown(_ id: String) -> CommunityRules.Known? {
        store.community(id).map { CommunityRules.Known(version: $0.version, admins: Set($0.admins.map(\.key)), dissolved: !$0.active) }
    }

    // ---------------------------------------------------------------- Empfang des Stands

    /// Community-Stand [c] von [sender] (Kontakt bzw. eigenes Gerät mit [own], dort zählt nur die Version); [intro] = lag dem eben
    /// übernommenen Stand der Gruppe [intro] bei, die dieselbe Community nennt (Einführung, auch von einem Gruppen-Admin ohne
    /// Community-Rechte).
    func onCommunityUpdate(_ sender: String, _ c: CommunityUpdate, own: Bool = false, intro: String? = nil) async {
        guard CommunityCodec.isValidId(c.communityId), GroupStateCodec.isValidGroupId(c.announcement) else { return }
        let existing = store.community(c.communityId)
        let trust = store.communityTrust(c.communityId) ?? GroupTrust()
        let known = communityKnown(c.communityId)
        let announcement = store.group(c.announcement)
        // Die genannte Ankündigungsgruppe muss, wenn es sie hier gibt, selbst zu dieser Community gehören. Eigene Geräte: Dort kann
        // der Stand der Community vor dem der Gruppe ankommen.
        if !own, let a = announcement, !CommunityRules.announcementFits(communityId: c.communityId, isGroup: true, version: a.version, parentId: a.communityId) {
            log.warning("Community-Stand \(String(c.communityId.prefix(8)), privacy: .public): Ankündigungsgruppe gehört nicht dazu")
            return
        }
        let welcome = intro != nil || announcement.map { $0.active || $0.version == 0 } == true
        let decision = CommunityRules.decide(c, known: known, own: own, welcome: welcome, now: Store.now(), isRevokedDevice: revokedDevice)
        if case .reject(let reason, let suspicious, _, let chained) = decision {
            if suspicious { log.warning("Community-Stand \(String(c.communityId.prefix(8)), privacy: .public) von \(String(sender.prefix(8)), privacy: .public) abgelehnt: \(reason, privacy: .public)") }
            if chained, let known, existing != nil { store.saveCommunityTrust(c.communityId, trust.adoptCommunity(c.communityId, auth: c.auth, admins: known.admins)) }
            return
        }
        applyCommunity(c, existing: existing, trust: trust)
        if c.dissolved {
            // Ein anderes eigenes Gerät hat aufgelöst: dort gingen die Stände der Gruppen schon hinaus.
            await afterCommunityDissolved(c.communityId, by: c.auth?.by?.hex, publish: !own)
            emit(.changed(chat: Messenger.communityEventChat))
            return
        }
        // Eingeladen und inzwischen drin: die Einladungen sind erledigt.
        if isCommunityMember(c.communityId) {
            for i in store.communityInvites(of: c.communityId, outgoing: false) { store.deleteCommunityInvite(i.id) }
        }
        // Wer schon in Gruppen der Community ist, aber nicht in ihrer Ankündigungsgruppe: jetzt beitreten.
        for g in c.groups where store.group(g.groupId).map({ $0.active && $0.communityId == c.communityId }) == true {
            await maybeJoinAnnouncement(c.communityId, groupId: g.groupId)
        }
        emit(.changed(chat: Messenger.communityEventChat))
    }

    private func applyCommunity(_ c: CommunityUpdate, existing: CommunityInfo?, trust: GroupTrust) {
        let id = c.communityId
        let now = Store.now()
        var info = existing ?? CommunityInfo(id: id, name: "", version: 0, createdAt: now)
        info.name = CommunityRules.cleanName(c.name) ?? String(localized: "Community")
        info.description = CommunityRules.cleanDescription(c.description)
        info.version = c.version
        info.active = !c.dissolved
        info.archived = false
        let image: Data??
        (info.avatarHash, image) = Messenger.groupImage(hash: c.avatarHash, bytes: c.avatar, oldHash: existing?.avatarHash, limit: Messenger.groupImageMax)
        var seen = Set<String>()
        info.admins = c.admins.filter { $0.key.count == GroupStateCodec.keySize && seen.insert($0.key.hex).inserted }
            .map { GroupMemberInfo(key: $0.key.hex, name: String($0.name.prefix(Messenger.maxName)), admin: true) }
        var linkedSeen = Set<String>()
        let linked = c.dissolved ? [] : c.groups.prefix(CommunityCodec.maxGroups).filter {
            GroupStateCodec.isSignedId($0.groupId) && $0.groupId != c.announcement && linkedSeen.insert($0.groupId).inserted
        }
        info.groups = [CommunityGroupEntry(groupId: c.announcement, name: info.name, admins: info.admins.map(\.key).sorted(),
                                           members: store.groupMembers(c.announcement).count, announcement: true, position: 0)]
            + linked.enumerated().map { i, g in
                CommunityGroupEntry(groupId: g.groupId, name: String(g.name.prefix(Messenger.maxName)),
                                    admins: Array(g.admins.filter { $0.count == GroupStateCodec.keySize }.map(\.hex).prefix(CommunityCodec.maxGroupAdmins)),
                                    members: min(max(g.members, 0), 100_000), announcement: false, position: i + 1,
                                    thumbHash: g.avatarHash.flatMap { $0.count == CommunityCodec.thumbHashSize ? $0 : nil })
            }
        store.saveCommunity(info)
        if case .some(let bytes) = image { store.setCommunityAvatar(id, bytes) }
        // Vorschaubilder nur mit passenden Bytes; sonst bleibt der Hash ohne Bild, bis ein Stand mit Bild kommt.
        for g in linked {
            guard let hash = g.avatarHash, hash.count == CommunityCodec.thumbHashSize, let bytes = g.avatar,
                  bytes.count <= CommunityCodec.maxGroupThumbBytes, Messenger.imageHash(bytes) == hash else { continue }
            store.setCommunityGroupThumb(id, g.groupId, bytes)
        }
        var adopted = trust.adoptCommunity(id, auth: c.auth, admins: Set(info.admins.map(\.key)))
        adopted.lastBy = c.auth?.by?.hex ?? adopted.lastBy
        if c.auth?.sig != nil { adopted.adminState = Messenger.encodeCommunity(Messenger.bareCommunity(c)) }
        store.saveCommunityTrust(id, adopted)
        log.info("Community \(String(id.prefix(8)), privacy: .public) Version \(c.version) übernommen\(c.dissolved ? " – aufgelöst" : "", privacy: .public)")
    }

    // ---------------------------------------------------------------- Hooks aus den Gruppen

    /// Ein Gruppenstand wurde übernommen (Groups/Messenger+Groups.swift, applyGroupState; [signed] = vom Admin signiert): aus der
    /// Ankündigungsgruppe entfernt → Community vergessen; gehört die Gruppe zu einer Community, einen beigelegten Community-Stand
    /// übernehmen und – neu in einer Gruppe, aber nicht in der Ankündigungsgruppe – dort mit Nachweis beitreten.
    func afterCommunityGroupState(_ sender: String, _ signed: GroupUpdate, member: Bool) async {
        if !member {
            communityRemovedFrom(signed.groupId)
            return
        }
        guard let id = signed.communityId, GroupStateCodec.isSignedId(signed.groupId), signed.auth?.sig2 != nil else { return }
        if let c = signed.community, c.communityId == id { await onCommunityUpdate(sender, c, intro: signed.groupId) }
        await maybeJoinAnnouncement(id, groupId: signed.groupId, preferred: sender)
    }

    /// Stand der Community für neue Mitglieder einer ihrer Gruppen (broadcastGroup, sendGroupStateTo) – mit Bild; nur, wenn die
    /// Community die Gruppe nennt.
    func communityAttachment(for groupId: String) -> CommunityUpdate? {
        guard let id = store.group(groupId)?.communityId, let info = store.community(id), info.active,
              info.groups.contains(where: { $0.groupId == groupId }), let state = signedCommunityState(id) else { return nil }
        return communityWithImages(id, state)
    }

    /// Nach einer eigenen Admin-Aktion in Gruppe [groupId] (broadcastGroup): als Admin der Community deren Stand nachziehen – bei
    /// der Ankündigungsgruppe die Admins, sonst Name, Admins und Bild der Gruppe; ihre Mitglieder kommen in die Ankündigungsgruppe.
    func communityGroupChanged(_ groupId: String) async {
        guard let g = store.group(groupId), let id = g.communityId, let info = store.community(id), info.active,
              let entry = info.groups.first(where: { $0.groupId == groupId }) else { return }
        if entry.announcement {
            // Aufgenommen: die Einladungen an sie sind erledigt.
            let members = Set(store.groupMembers(groupId).map(\.key))
            for i in store.communityInvites(of: id, outgoing: true) where members.contains(i.peerKey) { store.deleteCommunityInvite(i.id) }
            await syncCommunityAdmins(id, announcement: groupId)
            return
        }
        guard isCommunityAdmin(id), let fresh = communityEntry(id, groupId: groupId, position: entry.position) else { return }
        if fresh.name != entry.name || fresh.admins != entry.admins || fresh.thumbHash != entry.thumbHash {
            var next = info
            next.groups = info.groups.map { $0.groupId == groupId ? fresh.entry : $0 }
            next.version = max(Store.now(), info.version + 1)
            store.saveCommunity(next)
            store.setCommunityGroupThumb(id, groupId, fresh.thumb)
            await broadcastCommunity(id, imagesChanged: fresh.thumbHash != entry.thumbHash && fresh.thumbHash != nil)
        } else if fresh.members != entry.members {
            // Nur die Zahl: merken, sie geht mit dem nächsten Stand mit.
            store.setCommunityGroupMembers(id, groupId, fresh.members)
        }
        await addToAnnouncement(id, from: groupId)
    }

    /// Beitrittsanfrage [r] an Gruppe [g], in der ich Admin bzw. Moderator bin (Groups onJoinRequest): nil = wie bisher über das
    /// Einladungsgeheimnis; true = aufnehmen ohne Geheimnis (über die Community bzw. mit offener Einladung); false = erledigt.
    func communityJoinGate(_ g: GroupInfo, requester: String, _ r: JoinRequest, admin: Bool, isMember: Bool) async -> Bool? {
        if !isMember, communityOfAnnouncement(g.id) != nil, store.groupMembers(g.id).count >= CommunityRules.maxMembers {
            await rejectJoin(g.id, requester: requester, reason: JoinRejection.full)
            return false
        }
        if r.secret.isEmpty, r.community != nil {
            guard admin else { return false }
            switch communityJoinDecision(g, requester: requester, r) {
            case .accept: return true
            case .reject(let reason, let why, let silent):
                log.info("Beitrittsanfrage über die Community für \(String(g.id.prefix(8)), privacy: .public) abgelehnt: \(why, privacy: .public)")
                if !silent && !isMember { await rejectJoin(g.id, requester: requester, reason: reason) }
                return isMember
            }
        }
        // Angenommene Einladung: gilt, solange sie hier offen ist – auch nach „Link zurücksetzen“.
        if admin, !r.anonymous, let invite = r.invite, CommunityInviteRules.isValidId(invite),
           CommunityInviteRules.admits(store.communityInvite(invite), groupId: g.id, requester: requester, now: Store.now()) {
            return true
        }
        return nil
    }

    private func communityJoinDecision(_ g: GroupInfo, requester: String, _ r: JoinRequest) -> CommunityRules.Join {
        let info = r.community.flatMap { store.community($0) }.flatMap { $0.active ? $0 : nil }
        let announcement = info?.announcement
        let linked = Set(info?.linked.map(\.groupId) ?? [])
        let sources: Set<String> = g.id == announcement ? linked : Set([announcement].compactMap { $0 })
        var local = Set<String>()
        var versions = [String: Int64]()
        for s in sources {
            guard let sg = store.group(s), sg.version > 0, sg.communityId == info?.id else { continue }
            versions[s] = sg.version
            if sg.active { local.formUnion(store.groupMembers(s).filter { !$0.anonymous }.map(\.key)) }
        }
        let ctx = CommunityRules.JoinContext(
            targetId: g.id, targetCommunity: g.communityId, community: info?.id, announcement: announcement, groups: linked,
            localMembers: local, localVersions: versions, banned: store.groupBans(g.id).contains { $0.key == requester },
            memberCount: store.groupMembers(g.id).count)
        return CommunityRules.join(r, requester: requester, ctx: ctx, isRevokedDevice: revokedDevice)
    }

    /// Ich bin nicht (mehr) Mitglied der Gruppe [groupId]: War es die Ankündigungsgruppe, ist die Community hier weg – außer ich
    /// bin noch in einer ihrer Gruppen. Aufgelöste bleiben als Grabstein.
    func communityRemovedFrom(_ groupId: String) {
        for e in store.communitiesNaming(groupId) where e.announcement {
            guard let info = store.community(e.community), info.active else { continue }
            let stillIn = info.linked.contains { store.group($0.groupId).map { $0.active && $0.communityId == info.id } == true }
            if !stillIn {
                store.deleteCommunity(info.id)
                emit(.changed(chat: Messenger.communityEventChat))
            }
        }
    }

    /// [key] hat die Ankündigungsgruppe [groupId] verlassen: War er Admin der Community, ist er es hier nicht mehr – wie bei
    /// Gruppen ohne neuen Stand (der nächste Stand eines Admins nennt ihn ohnehin nicht mehr).
    func communityMemberLeft(_ groupId: String, key: String) {
        for e in store.communitiesNaming(groupId) where e.announcement {
            guard var info = store.community(e.community), info.admins.count > 1, info.admins.contains(where: { $0.key == key }) else { continue }
            info.admins.removeAll { $0.key == key }
            store.saveCommunity(info)
            emit(.changed(chat: Messenger.communityEventChat))
        }
    }

    // ---------------------------------------------------------------- Stand bauen und verteilen

    /// Der Stand der Community [id], wie er hier gilt (ohne Bild-Bytes und Signatur).
    private func communityStateOf(_ id: String) -> CommunityUpdate? {
        guard let info = store.community(id), let a = info.announcement else { return nil }
        let admins = info.admins.sorted { $0.key < $1.key }.compactMap { m in Data(hex: m.key).map { GroupMember(key: $0, name: m.name) } }
        var u = CommunityUpdate(communityId: id, name: info.name, version: info.version, admins: admins, announcement: a)
        u.groups = info.active ? info.linked.sorted { $0.position < $1.position }.map {
            CommunityGroupInfo(groupId: $0.groupId, name: $0.name, admins: $0.admins.compactMap { Data(hex: $0) }, members: $0.members, avatarHash: $0.thumbHash)
        } : []
        u.description = info.description
        u.avatarHash = info.avatarHash
        u.dissolved = !info.active
        return u
    }

    /// Signierter Stand: als Admin frisch signiert (Ernennungen gemerkt), sonst der zuletzt angenommene – so kann ihn auch ein
    /// Gruppen-Admin ohne Community-Rechte weitergeben. Auf einem Zweitgerät mit dem Geräteschlüssel samt eigener Liste
    /// (Groups/Messenger+GroupDevices.swift).
    func signedCommunityState(_ id: String) -> CommunityUpdate? {
        guard let u = communityStateOf(id), let trust = store.communityTrust(id), let founder = trust.founder, let nonce = trust.nonce,
              CommunityCodec.binds(id, founder: founder, nonce: nonce) else { return nil }
        guard isCommunityAdmin(id) else { return storedCommunityState(id) }
        guard let signer = accountSigner,
              let signed = (try? CommunityAuth.sign(u, founder: founder, nonce: nonce, signer: signer, known: trust.certs, lists: trust.lists,
                                                     isRevokedDevice: revokedDevice)) ?? nil else {
            if !isPrimary && feedSignerList == nil { log.warning("Community \(String(id.prefix(8)), privacy: .public): Stand nicht signiert (Geräteliste fehlt)") }
            return storedCommunityState(id)
        }
        if !signed.unchained.isEmpty {
            log.warning("Community \(String(id.prefix(8)), privacy: .public): \(signed.unchained.count) Admins ohne Ernennung bis zum Gründer")
        }
        var next = trust
        next.certs = signed.certs
        next.lists = signed.lists
        next.lastBy = myKey
        next.adminState = Messenger.encodeCommunity(signed.update)
        store.saveCommunityTrust(id, next.pruned(Set(u.admins.map(\.key.hex))))
        return signed.update
    }

    private func storedCommunityState(_ id: String) -> CommunityUpdate? {
        guard let data = store.communityTrust(id)?.adminState, case .community(.update(let c)) = try? Payload.decode(data), c.communityId == id else { return nil }
        return c
    }

    /// Stand mit Bildern: das der Community und die Vorschaubilder der Gruppen (zusammen höchstens maxGroupThumbsTotal).
    private func communityWithImages(_ id: String, _ state: CommunityUpdate) -> CommunityUpdate {
        var out = state
        var budget = CommunityCodec.maxGroupThumbsTotal
        out.groups = state.groups.map { g in
            guard let hash = g.avatarHash, let bytes = store.communityGroupThumb(id, g.groupId), bytes.count <= budget,
                  Messenger.imageHash(bytes) == hash else { return g }
            budget -= bytes.count
            var with = g
            with.avatar = bytes
            return with
        }
        out.avatar = state.avatarHash != nil ? store.communityAvatar(id) : nil
        return out
    }

    /// Stand an alle Mitglieder der Ankündigungsgruppe (außer anonymen) und [extra]; Bilder nur bei Änderung bzw. an [imagesFor].
    func broadcastCommunity(_ id: String, extra: [String] = [], imagesFor: [String] = [], imagesChanged: Bool = false) async {
        guard let state = signedCommunityState(id) else {
            log.warning("Community \(String(id.prefix(8)), privacy: .public): kein signierter Stand – nichts verteilt")
            return
        }
        let full = imagesChanged || !imagesFor.isEmpty ? communityWithImages(id, state) : state
        let members = store.community(id)?.announcement.map { store.groupMembers($0).filter { !$0.anonymous }.map(\.key) } ?? []
        var seen = Set<String>()
        var ids = [String]()
        let recipients = (members + extra).filter { $0 != myKey && $0.isMeshKey && seen.insert($0).inserted }
        // Derselbe Stand an viele: für die Sammel-Ablage merken (Fan/).
        let fan = recipients.count >= FanPlan.minItems
        for r in recipients {
            let payload = imagesChanged || imagesFor.contains(r) ? full : state
            if let e = try? seal(.community(.update(payload)), to: r, messageId: nil, fan: fan) { ids.append(e) }
        }
        // Eigene Geräte: mit Bildern (falls neu) – dort zählt nur die Version (MeshCommunities.broadcast).
        syncOwnCommunity(id, imagesChanged ? full : state)
        await engine.announce(ids)
        emit(.changed(chat: Messenger.communityEventChat))
    }

    static func bareCommunity(_ c: CommunityUpdate) -> CommunityUpdate {
        var b = c
        b.avatar = nil
        b.groups = c.groups.map { var g = $0; g.avatar = nil; return g }
        return b
    }

    static func encodeCommunity(_ c: CommunityUpdate) -> Data? { try? Payload.community(.update(c)).encode() }

    // ---------------------------------------------------------------- Anlegen und Bearbeiten

    /// Neue Community „[name]“ mit Ankündigungsgruppe (nur Admins senden, einziges Mitglied und Admin: ich). [avatar] = JPEG wie
    /// ein Gruppenbild. Liefert die ID der Community.
    @discardableResult
    public func createCommunity(name: String, description: String? = nil, avatar: Data? = nil) async throws -> String {
        guard let clean = CommunityRules.cleanName(name) else { throw ProtocolError("Community ohne Namen") }
        let nonce = Crypto.randomBytes(GroupStateCodec.nonceSize)
        // Gründer ist das Konto, auch auf einem Zweitgerät (MeshCommunities.create).
        let id = CommunityCodec.communityId(founder: founderKey, nonce: nonce)
        let a = try await createGroup(name: clean, members: [], announce: true, communityId: id)
        let now = Store.now()
        var info = CommunityInfo(id: id, name: clean, version: now, createdAt: now)
        info.description = CommunityRules.cleanDescription(description)
        info.admins = [GroupMemberInfo(key: myKey, name: profileName, admin: true)]
        info.groups = [CommunityGroupEntry(groupId: a, name: clean, admins: [myKey], members: 1, announcement: true, position: 0)]
        info.avatarHash = avatar.map(Messenger.imageHash)
        store.saveCommunity(info)
        if let avatar { store.setCommunityAvatar(id, avatar) }
        store.saveCommunityTrust(id, GroupTrust(founder: founderKey, nonce: nonce, lastBy: myKey))
        addSocialNote(a, SocialNote(.communityCreated, text: clean))
        // Signierter Stand – mit Mitgliedern erst später, die eigenen anderen Geräte bekommen ihn gleich (MeshCommunities.create).
        await broadcastCommunity(id, imagesChanged: true)
        log.info("Community \(String(id.prefix(8)), privacy: .public) mit Ankündigungsgruppe \(String(a.prefix(8)), privacy: .public) angelegt")
        emit(.changed(chat: a))
        emit(.changed(chat: Messenger.communityEventChat))
        return id
    }

    /// Name, Beschreibung (leer = keine) bzw. Bild der Community ändern (nur Admins); nil = so lassen. [avatar]: .some(nil) = entfernen.
    public func updateCommunity(_ id: String, name: String? = nil, description: String? = nil, avatar: Data?? = .none) async {
        guard var info = store.community(id), info.active, isCommunityAdmin(id) else { return }
        let before = info
        if let name, let clean = CommunityRules.cleanName(name) {
            info.name = clean
            info.groups = info.groups.map { var g = $0; if g.announcement { g.name = clean }; return g }
        }
        if let description { info.description = CommunityRules.cleanDescription(description) }
        if case .some(let image) = avatar { info.avatarHash = image.map(Messenger.imageHash) }
        guard info != before else { return }
        info.version = max(Store.now(), info.version + 1)
        store.saveCommunity(info)
        if case .some(let image) = avatar { store.setCommunityAvatar(id, image) }
        await broadcastCommunity(id, imagesChanged: info.avatarHash != before.avatarHash)
    }

    // ---------------------------------------------------------------- Gruppen

    /// Neue Gruppe „[name]“ mit [members] in der Community (nur ihre Admins); ihre Mitglieder kommen in die Ankündigungsgruppe.
    @discardableResult
    public func createCommunityGroup(_ id: String, name: String, members: [String]) async throws -> String {
        guard let info = store.community(id), info.active, isCommunityAdmin(id) else { throw ProtocolError("Keine Admin-Rechte in der Community") }
        guard info.linked.count < CommunityCodec.maxGroups else { throw ProtocolError("Zu viele Gruppen") }
        guard let clean = CommunityRules.cleanName(name) else { throw ProtocolError("Gruppe ohne Namen") }
        let groupId = try await createGroup(name: clean, members: members, communityId: id)
        await addCommunityEntry(id, groupId: groupId)
        await addToAnnouncement(id, from: groupId)
        return groupId
    }

    /// Vorhandene Gruppe (ich bin dort Admin, [linkableGroups]) der Community hinzufügen.
    @discardableResult
    public func linkCommunityGroup(_ id: String, groupId: String) async -> Bool {
        guard let info = store.community(id), info.active, isCommunityAdmin(id), info.linked.count < CommunityCodec.maxGroups,
              linkableGroups(id).contains(where: { $0.id == groupId }) else { return false }
        guard await setGroupCommunity(groupId, id) else { return false }
        await addCommunityEntry(id, groupId: groupId)
        await addToAnnouncement(id, from: groupId)
        return true
    }

    /// Gruppe aus der Community nehmen: Die Community nennt sie nicht mehr; bin ich ihr Admin, löst ihr Stand die Community.
    @discardableResult
    public func unlinkCommunityGroup(_ id: String, groupId: String) async -> Bool {
        guard var info = store.community(id), info.active, isCommunityAdmin(id),
              info.linked.contains(where: { $0.groupId == groupId }) else { return false }
        info.groups = info.groups.filter { $0.groupId != groupId }.enumerated().map { i, g in var e = g; e.position = g.announcement ? 0 : i; return e }
        info.version = max(Store.now(), info.version + 1)
        store.saveCommunity(info)
        if let a = info.announcement { addSocialNote(a, SocialNote(.communityGroupRemoved, text: store.group(groupId)?.name)) }
        await broadcastCommunity(id)
        if isGroupAdmin(groupId), store.group(groupId)?.communityId == id { _ = await setGroupCommunity(groupId, nil) }
        return true
    }

    /// Als Admin der Gruppe ihre Community setzen bzw. lösen – neuer, signierter Stand an alle.
    private func setGroupCommunity(_ groupId: String, _ community: String?) async -> Bool {
        guard var g = store.group(groupId), g.active, g.signed, isGroupAdmin(groupId) else { return false }
        guard g.communityId != community else { return true }
        let name = community.flatMap { store.community($0)?.name }
        g.communityId = community
        g.version = nextGroupVersion(g)
        store.upsertGroup(g)
        addSocialNote(groupId, community != nil ? SocialNote(.groupLinked, text: name) : SocialNote(.groupUnlinked))
        await broadcastGroup(groupId)
        emit(.changed(chat: groupId))
        return true
    }

    /// Gruppe in den Stand der Community aufnehmen bzw. ihren Eintrag auffrischen – und den Stand verteilen.
    private func addCommunityEntry(_ id: String, groupId: String) async {
        guard var info = store.community(id) else { return }
        let position = info.groups.first(where: { $0.groupId == groupId })?.position ?? info.groups.count
        guard let fresh = communityEntry(id, groupId: groupId, position: position) else { return }
        let isNew = !info.groups.contains { $0.groupId == groupId }
        info.groups = isNew ? info.groups + [fresh.entry] : info.groups.map { $0.groupId == groupId ? fresh.entry : $0 }
        info.version = max(Store.now(), info.version + 1)
        store.saveCommunity(info)
        store.setCommunityGroupThumb(id, groupId, fresh.thumb)
        if isNew, let a = info.announcement { addSocialNote(a, SocialNote(.communityGroupAdded, text: fresh.name)) }
        await broadcastCommunity(id, imagesChanged: fresh.thumbHash != nil)
    }

    private struct FreshEntry {
        var entry: CommunityGroupEntry
        var thumb: Data?
        var name: String { entry.name }
        var admins: [String] { entry.admins }
        var members: Int { entry.members }
        var thumbHash: Data? { entry.thumbHash }
    }

    /// Eintrag der Gruppe aus ihrem eigenen Stand hier: Name, Admins (höchstens 8), Mitgliederzahl, Vorschaubild ihres Bilds.
    private func communityEntry(_ id: String, groupId: String, position: Int) -> FreshEntry? {
        guard let g = store.group(groupId) else { return nil }
        let members = store.groupMembers(groupId)
        let admins = Array(members.filter { $0.admin && !$0.anonymous }.map(\.key).sorted().prefix(CommunityCodec.maxGroupAdmins))
        let thumb = store.groupImages(groupId).avatar.flatMap { CommunityThumbs.make($0) }
        return FreshEntry(entry: CommunityGroupEntry(groupId: groupId, name: g.name, admins: admins, members: members.count, announcement: false,
                                                     position: position, thumbHash: thumb.map(Messenger.imageHash)), thumb: thumb)
    }

    /// Mitglieder (nicht anonym) der Gruppe [groupId] in die Ankündigungsgruppe – als deren Admin.
    private func addToAnnouncement(_ id: String, from groupId: String) async {
        guard let a = store.community(id)?.announcement, a != groupId, isGroupAdmin(a) else { return }
        let inA = Set(store.groupMembers(a).map(\.key))
        let banned = Set(store.groupBans(a).map(\.key))
        let room = max(CommunityRules.maxMembers - inA.count, 0)
        let add = store.groupMembers(groupId).filter { !$0.anonymous && !inA.contains($0.key) && !banned.contains($0.key) && $0.key != myKey }
            .map(\.key).prefix(room)
        if !add.isEmpty { await addGroupMembers(a, keys: Array(add)) }
    }

    /// Admins der Community = Admins der Ankündigungsgruppe – als einer von ihnen.
    private func syncCommunityAdmins(_ id: String, announcement: String) async {
        let wanted = store.groupMembers(announcement).filter { $0.admin && !$0.anonymous }
        guard wanted.contains(where: { $0.key == myKey }), var info = store.community(id), isCommunityAdmin(id) else { return }
        guard Set(info.admins.map(\.key)) != Set(wanted.map(\.key)) else { return }
        info.admins = wanted.map { GroupMemberInfo(key: $0.key, name: $0.key == myKey ? profileName : $0.name, admin: true) }
        info.groups = info.groups.map { var g = $0; if g.announcement { g.admins = wanted.map(\.key).sorted() }; return g }
        info.version = max(Store.now(), info.version + 1)
        store.saveCommunity(info)
        await broadcastCommunity(id)
    }

    // ---------------------------------------------------------------- Link und Beitritt

    /// Community-Link (nur Admins): das Einladungsgeheimnis der Ankündigungsgruppe.
    public func communityLink(_ id: String) async -> CommunityLink? {
        guard let info = store.community(id), info.active, isCommunityAdmin(id), let a = info.announcement,
              let invite = await groupInvite(a) else { return nil }
        return CommunityLink(communityId: id, groupId: a, secret: invite.secret, adminKey: myKey, name: info.name)
    }

    /// Neuer Community-Link – der alte gilt danach nicht mehr.
    public func resetCommunityLink(_ id: String) async {
        guard isCommunityAdmin(id), let a = store.community(id)?.announcement else { return }
        await resetGroupInvite(a)
    }

    /// Über den Community-Link beitreten: Beitrittsanfrage für die Ankündigungsgruppe an den Admin aus dem Link (nie anonym); der
    /// Stand der Community kommt mit dem ersten Stand der Ankündigungsgruppe. Liefert deren ID.
    @discardableResult
    public func joinCommunity(_ link: CommunityLink, inviteId: String? = nil, name: String? = nil) async throws -> String {
        guard CommunityCodec.isValidId(link.communityId), GroupStateCodec.isValidGroupId(link.groupId), link.adminKey.isMeshKey,
              link.adminKey != myKey, let secret = Data(hex: link.secret), secret.count == 16 else { throw ProtocolError("Ungültiger Community-Link") }
        if isCommunityMember(link.communityId) { return link.groupId }
        if let existing = store.group(link.groupId), existing.active, existing.version > 0 { return existing.id }
        if store.community(link.communityId)?.active == false { throw ProtocolError("Die Community wurde aufgelöst") }
        let now = Store.now()
        var g = store.group(link.groupId) ?? GroupInfo(id: link.groupId, name: "", version: 0, active: false, createdAt: now)
        g.name = CommunityRules.cleanName(link.name) ?? String(localized: "Community")
        g.version = 0
        g.active = false
        g.peerKey = link.adminKey
        g.communityId = link.communityId
        g.announce = true
        store.upsertGroup(g)
        addGroupNote(g.id, GroupNote(.joinRequested))
        ensureContact(link.adminKey)
        // [name]: wie ich dort heißen will (JoinCommunityDialog der App), sonst der eigene Name.
        let wanted = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var request = JoinRequest(groupId: link.groupId, secret: secret, name: wanted.isEmpty ? profileName : wanted, anonymous: false)
        request.invite = inviteId
        var ids = (try? await profileIfNeeded(link.adminKey)) ?? []
        ids.append(try seal(.group(.join(request)), to: link.adminKey, messageId: nil))
        await engine.announce(ids)
        await refreshWanted()
        await contactsChanged()
        emit(.changed(chat: g.id))
        emit(.changed(chat: Messenger.communityEventChat))
        return g.id
    }

    /// Einer Gruppe der Community beitreten (als Mitglied der Ankündigungsgruppe): Anfrage an einen ihrer Admins laut Stand, mit
    /// dem Stand der Ankündigungsgruppe als Nachweis. false = geht nicht.
    @discardableResult
    public func joinCommunityGroup(_ id: String, groupId: String) async -> Bool {
        guard let info = store.community(id), info.active, let entry = info.linked.first(where: { $0.groupId == groupId }),
              let a = info.announcement, isCommunityMember(id) else { return false }
        if let existing = store.group(groupId), existing.active, existing.version > 0 { return true }
        guard let admin = pickCommunityAdmin(entry.admins), let proof = communityProof(a) else { return false }
        let now = Store.now()
        var g = store.group(groupId) ?? GroupInfo(id: groupId, name: "", version: 0, active: false, createdAt: now)
        g.name = entry.name.nilIfEmpty ?? String(localized: "Gruppe")
        g.version = 0
        g.active = false
        g.peerKey = admin
        g.communityId = id
        store.upsertGroup(g)
        addGroupNote(groupId, GroupNote(.joinRequested))
        await sendCommunityJoin(groupId, to: admin, community: id, proof: proof)
        emit(.changed(chat: groupId))
        emit(.changed(chat: Messenger.communityEventChat))
        return true
    }

    /// Mitglied der Gruppe [groupId] der Community, aber nicht ihrer Ankündigungsgruppe: dort beitreten (einmal).
    private func maybeJoinAnnouncement(_ id: String, groupId: String, preferred: String? = nil) async {
        guard let info = store.community(id), info.active, let a = info.announcement, a != groupId,
              info.groups.contains(where: { $0.groupId == groupId }), store.group(groupId)?.active == true else { return }
        // Schon drin, Anfrage unterwegs, abgelehnt oder selbst gegangen: nichts.
        guard store.group(a) == nil else { return }
        guard let admin = pickCommunityAdmin(info.admins.map(\.key), preferred: preferred), let proof = communityProof(groupId) else { return }
        var g = GroupInfo(id: a, name: info.name, version: 0, active: false, createdAt: Store.now())
        g.peerKey = admin
        g.communityId = id
        g.announce = true
        store.upsertGroup(g)
        addSocialNote(a, SocialNote(.communityJoinPending, text: info.name))
        await sendCommunityJoin(a, to: admin, community: id, proof: proof)
        log.info("Neu in Gruppe \(String(groupId.prefix(8)), privacy: .public) der Community \(String(id.prefix(8)), privacy: .public): Beitrittsanfrage für die Ankündigungsgruppe")
        emit(.changed(chat: a))
    }

    private func sendCommunityJoin(_ groupId: String, to admin: String, community: String, proof: GroupUpdate) async {
        var request = JoinRequest(groupId: groupId, secret: Data(), name: profileName, anonymous: false)
        request.community = community
        request.proof = proof
        ensureContact(admin)
        var ids = (try? await profileIfNeeded(admin)) ?? []
        if let e = try? seal(.group(.join(request)), to: admin, messageId: nil) { ids.append(e) }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Ein Admin, an den eine Anfrage geht: [preferred], dann gespeicherte Kontakte, nie ich.
    private func pickCommunityAdmin(_ keys: [String], preferred: String? = nil) -> String? {
        let candidates = keys.filter { $0 != myKey && $0.isMeshKey }
        if let preferred, candidates.contains(preferred) { return preferred }
        return candidates.first { store.contact($0)?.saved == true } ?? candidates.first
    }

    /// Gespeicherter, vom Admin signierter Stand der Gruppe als Nachweis.
    private func communityProof(_ groupId: String) -> GroupUpdate? {
        Messenger.decodeAdminState(store.groupTrust(groupId)?.adminState, groupId: groupId).map(CommunityRules.proofOf)
    }

    // ---------------------------------------------------------------- Verlassen und Auflösen

    /// Community verlassen: als letzter Admin vorher ein anderes Mitglied der Ankündigungsgruppe zum Admin machen, dann die
    /// Ankündigungsgruppe verlassen – mit [alsoGroups] auch alle Gruppen der Community. Hier ist sie danach weg.
    public func leaveCommunity(_ id: String, alsoGroups: Bool) async {
        guard let info = store.community(id) else { return }
        guard info.active else {
            dismissCommunity(id)
            return
        }
        let a = info.announcement
        if let a, isCommunityAdmin(id), isGroupAdmin(a), info.admins.allSatisfy({ $0.key == myKey }) {
            let others = store.groupMembers(a).filter { !$0.anonymous && $0.key != myKey }
            if let successor = others.sorted(by: { ($0.admin ? 0 : 1, $0.key) < ($1.admin ? 0 : 1, $1.key) }).first {
                await setGroupAdmin(a, key: successor.key, admin: true)
            }
        }
        if alsoGroups {
            for g in info.linked where store.group(g.groupId)?.active == true { try? await leaveGroup(g.groupId) }
        }
        if let a, store.group(a)?.active == true { try? await leaveGroup(a) }
        store.deleteCommunity(id)
        for i in store.communityInvites(of: id, outgoing: true) { store.deleteCommunityInvite(i.id) }
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Community auflösen (nur Admins): letzter, signierter Stand mit „aufgelöst“ an alle; die Ankündigungsgruppe endet, die
    /// Gruppen bleiben als gewöhnliche Gruppen. Endgültig.
    @discardableResult
    public func dissolveCommunity(_ id: String) async -> Bool {
        guard var info = store.community(id), info.active, isCommunityAdmin(id) else { return false }
        info.groups = info.groups.filter(\.announcement)
        info.active = false
        info.version = max(Store.now(), info.version + 1)
        store.saveCommunity(info)
        await broadcastCommunity(id)
        await afterCommunityDissolved(id, by: myKey, publish: true)
        emit(.changed(chat: Messenger.communityEventChat))
        return true
    }

    /// Nach dem Auflösen: Gruppen ohne Community (als ihr Admin mit neuem Stand, sonst nur hier), Ankündigungsgruppe beendet samt
    /// Hinweis, Einladungen weg.
    private func afterCommunityDissolved(_ id: String, by: String?, publish: Bool) async {
        guard let info = store.community(id) else { return }
        let a = info.announcement
        for g in store.groups() where g.communityId == id && g.id != a {
            if publish, g.active, g.signed, isGroupAdmin(g.id), await setGroupCommunity(g.id, nil) { continue }
            var plain = g
            plain.communityId = nil
            store.upsertGroup(plain)
        }
        if let a, var ann = store.group(a) {
            if ann.active || ann.version <= 0 {
                ann.active = false
                ann.announce = true
                ann.communityId = id
                ann.inviteSecret = nil
                store.upsertGroup(ann)
            }
            let who = by.flatMap { key in key == myKey ? nil : displayName(key, fallback: info.admins.first { $0.key == key }?.name ?? "") }
            addSocialNote(a, SocialNote(.communityDissolved, text: info.name, by: by == myKey ? GroupNote.me : who))
            emit(.changed(chat: a))
        }
        for i in store.communityInvites(of: id, outgoing: true) + store.communityInvites(of: id, outgoing: false) { store.deleteCommunityInvite(i.id) }
    }

    /// Aufgelöste Community aus dem Reiter nehmen – der Grabstein bleibt, damit kein älterer Stand sie zurückbringt.
    public func dismissCommunity(_ id: String) {
        guard var info = store.community(id), !info.active else { return }
        info.archived = true
        store.saveCommunity(info)
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Darf ich Mitglieder aus der Community entfernen? Ihre Admins (die auch Admin der Ankündigungsgruppe sind) und deren Moderatoren.
    public func canRemoveCommunityMembers(_ id: String) -> Bool {
        guard let info = store.community(id), info.active, let a = info.announcement else { return false }
        return (isCommunityAdmin(id) && isGroupAdmin(a)) || isGroupModerator(a)
    }

    /// Wen ich gerade entfernen darf: nie mich, nie Admins der Community; als Moderator nur gewöhnliche Mitglieder.
    public func removableCommunityMembers(_ id: String) -> Set<String> {
        guard canRemoveCommunityMembers(id), let info = store.community(id), let a = info.announcement else { return [] }
        let admins = Set(info.admins.map(\.key)), any = isGroupAdmin(a)
        return Set(store.groupMembers(a).filter { !isMine($0.key) && !admins.contains($0.key) && (any || (!$0.admin && !$0.moderator)) }.map(\.key))
    }

    /// Gruppen der Community, aus denen ich [key] mit entfernen kann: als Admin, als Moderator nur gewöhnliche Mitglieder.
    public func removableCommunityGroups(_ id: String, key: String) -> [String] {
        (store.community(id)?.linked ?? []).map(\.groupId).filter { g in
            guard let info = store.group(g), info.active, info.selfKey == nil, info.communityId == id,
                  let target = store.groupMembers(g).first(where: { $0.key == key }) else { return false }
            return isGroupAdmin(g) || (isGroupModerator(g) && !target.admin && !target.moderator)
        }
    }

    /// Mitglied aus der Community entfernen: aus der Ankündigungsgruppe, mit [alsoGroups] auch aus allen Gruppen der Community, in denen
    /// ich es darf ([removableCommunityGroups]); [ban] = erneuten Beitritt sperren. false = geht nicht ([removableCommunityMembers]).
    @discardableResult
    public func removeCommunityMember(_ id: String, key: String, alsoGroups: Bool, ban: Bool) async -> Bool {
        guard removableCommunityMembers(id).contains(key), let a = store.community(id)?.announcement else { return false }
        if alsoGroups { for g in removableCommunityGroups(id, key: key) { await removeGroupMember(g, key: key) } }
        if ban { await banGroupMember(a, key: key) } else { await removeGroupMember(a, key: key) }
        await revokeCommunityInvite(id, key: key)
        return true
    }
}

extension GroupTrust {
    /// Wie [adopt], nur gebunden an die Community-ID (anderes Etikett als bei Gruppen).
    func adoptCommunity(_ id: String, auth: GroupAuthInfo?, admins: Set<String>) -> GroupTrust {
        guard let auth, CommunityCodec.binds(id, founder: auth.founder, nonce: auth.nonce) else { return pruned(admins) }
        var r = self
        if !CommunityCodec.binds(id, founder: founder, nonce: nonce) {
            r.founder = auth.founder
            r.nonce = auth.nonce
        }
        r.certs = Array(auth.certs.prefix(GroupAuth.maxCerts)) + certs
        r.lists = Array(auth.lists.prefix(GroupAuth.maxLists)) + lists
        return r.pruned(admins)
    }
}
