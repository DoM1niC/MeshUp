import Foundation

/// Communitys der Netze verwalten (networks/NetCommunities.kt der App): anlegen, Gruppen anlegen bzw. verknüpfen, Name, Bild und
/// Einstellungen, Einladungslink, Einladungen in Spaces. Regeln und Befehle: NetCommunityRules.
extension Messenger {
    /// Netze, in denen sich eine Community anlegen lässt: je verbundenem Login einer gekoppelten Bridge.
    public func netCommunityTargets() -> [NetCommunityTarget] {
        store.netBridges().filter(\.paired).flatMap { b -> [NetCommunityTarget] in
            let logins = store.netLogins(b.key).filter { $0.state == "CONNECTED" }
            return logins.compactMap { l in
                let network = b.network(l.network)
                guard NetCommunityRules.can(NetCommunityRules.createCommand, features: b.features, networkCaps: network?.caps) else { return nil }
                let several = logins.filter { $0.network == l.network }.count > 1
                return NetCommunityTarget(bridge: b.key, network: l.network, login: l.login, name: network?.displayName.nilIfEmpty ?? l.network.capitalized,
                                          account: several ? (l.remoteName ?? l.phone ?? l.login) : nil)
            }
        }.sorted { ($0.name.lowercased(), $0.account ?? "") < ($1.name.lowercased(), $1.account ?? "") }
    }

    /// Neue Community; liefert ihre x:-ID – sie steht gleich da, der NetChat ergänzt sie.
    public func createNetCommunity(_ target: NetCommunityTarget, name: String, description: String?) async -> Result<String, NetManageError> {
        guard let name = NetCommunityRules.cleanName(name, network: target.network) else { return .failure(.emptyName) }
        let topic = NetCommunityRules.cleanDescription(description).nilIfEmpty
        var args: [String: Any] = ["name": name, "network": target.network, "login": target.login]
        if let topic { args["description"] = topic }
        switch await netManage(target.bridge, NetCommunityRules.createCommand, args) {
        case .failure(let e): return .failure(e)
        case .success(let data):
            guard let chat = (data?["chatId"] as? String)?.nilIfEmpty else { return .failure(.unknown) }
            var c = NetChatInfo(id: NetIds.chat(target.bridge, chat), bridge: target.bridge, remoteId: chat, network: target.network,
                                kind: NetCommunityRules.kindSpace, title: name, createdAt: Store.now())
            c.login = target.login
            c.selfAdmin = true
            c.topic = topic
            return .success(insertNetPlaceholder(c))
        }
    }

    /// Neue Gruppe in der Community [space] mit [participants] (mindestens einer – WhatsApp legt keine leere an).
    public func createNetGroup(space: String, name: String, participants: [NetPerson]) async -> Result<String, NetManageError> {
        guard let s = store.netChat(space) else { return .failure(.refused(NetError(code: "no_such_chat"))) }
        guard let name = NetCommunityRules.cleanName(name, network: s.network) else { return .failure(.emptyName) }
        var seen = Set<String>()
        let ghosts = participants.map(\.ghostId).filter { seen.insert($0).inserted }
        guard !ghosts.isEmpty else { return .failure(.noParticipants) }
        var args: [String: Any] = ["name": name, "participants": ghosts, "parent": s.remoteId]
        if let login = s.login { args["login"] = login }
        switch await netManage(s.bridge, NetCommunityRules.createGroupCommand, args, chat: space) {
        case .failure(let e): return .failure(e)
        case .success(let data):
            guard let chat = (data?["chatId"] as? String)?.nilIfEmpty else { return .failure(.unknown) }
            var c = NetChatInfo(id: NetIds.chat(s.bridge, chat), bridge: s.bridge, remoteId: chat, network: s.network, kind: "group", title: name,
                                createdAt: Store.now())
            c.login = s.login
            c.parent = space
            c.selfAdmin = true
            return .success(insertNetPlaceholder(c))
        }
    }

    /// Eigene Gruppen, die sich der Community hinzufügen lassen.
    public func netLinkableGroups(space: String) -> [NetChatInfo] {
        guard let s = store.netChat(space) else { return [] }
        return NetCommunityRules.linkable(s, chats: store.netChats(bridge: s.bridge))
    }

    /// Gruppe [group] der Community hinzufügen ([linked]) bzw. aus ihr nehmen (sie bleibt als eigene Gruppe bestehen).
    public func setNetGroupLinked(space: String, group: String, _ linked: Bool) async -> NetManageError? {
        guard let s = store.netChat(space), let g = store.netChat(group), g.bridge == s.bridge else { return .refused(NetError(code: "no_such_chat")) }
        let cmd = linked ? NetCommunityRules.linkCommand : NetCommunityRules.unlinkCommand
        if case .failure(let e) = await netManage(s.bridge, cmd, ["parent": s.remoteId, "chatId": g.remoteId], chat: space) { return e }
        updateNetChat(group) { $0.parent = linked ? space : nil }
        return nil
    }

    /// „Nachrichten senden“ bzw. „Gruppeninfo bearbeiten“ nur für Admins (group_settings); nil = so lassen.
    public func setNetGroupSettings(_ chat: String, announce: Bool? = nil, locked: Bool? = nil) async -> NetManageError? {
        guard let c = store.netChat(chat) else { return .refused(NetError(code: "no_such_chat")) }
        guard announce != nil || locked != nil else { return nil }
        var args: [String: Any] = ["chatId": c.remoteId]
        if let announce { args["announce"] = announce }
        if let locked { args["locked"] = locked }
        if case .failure(let e) = await netManage(c.bridge, NetCommunityRules.settingsCommand, args, chat: chat) { return e }
        updateNetChat(chat) {
            if let announce { $0.announce = announce }
            if let locked { $0.locked = locked }
        }
        return nil
    }

    /// Name, Beschreibung (leer = löschen) bzw. Bild (JPEG/PNG, leer = entfernen) ändern (group_info); nil = so lassen.
    public func setNetInfo(_ chat: String, name: String? = nil, description: String? = nil, avatar: Data? = nil) async -> NetManageError? {
        guard let c = store.netChat(chat) else { return .refused(NetError(code: "no_such_chat")) }
        var args: [String: Any] = ["chatId": c.remoteId]
        var title: String?
        if let name {
            guard let clean = NetCommunityRules.cleanName(name, network: c.network) else { return .emptyName }
            args["name"] = clean
            title = clean
        }
        let topic = description.map { NetCommunityRules.cleanDescription($0) }
        if let topic { args["description"] = topic }
        if let avatar {
            guard NetCommunityRules.avatarOk(avatar) else { return .tooLarge }
            args["avatar"] = avatar.base64EncodedString()
        }
        guard args.count > 1 else { return nil }
        if case .failure(let e) = await netManage(c.bridge, NetCommunityRules.infoCommand, args, chat: chat) { return e }
        updateNetChat(chat) {
            if let title { $0.title = title }
            if let topic { $0.topic = topic.nilIfEmpty }
        }
        return nil
    }

    /// Einladungslink der Community; [reset] = neuen erzeugen (der alte gilt danach nicht mehr).
    public func netInviteLink(_ space: String, reset: Bool = false) async -> Result<NetInviteLink, NetManageError> {
        guard let s = store.netChat(space) else { return .failure(.refused(NetError(code: "no_such_chat"))) }
        var args: [String: Any] = ["chatId": s.remoteId]
        if reset { args["reset"] = true }
        switch await netManage(s.bridge, NetCommunityRules.inviteLinkCommand, args, chat: space) {
        case .failure(let e): return .failure(e)
        case .success(let data): return NetCommunityRules.parseInviteLink(data).map { .success($0) } ?? .failure(.unknown)
        }
    }

    // ---------------------------------------------------------------- Einladungen in Spaces (spaceinvite.v1)

    /// Offene und angenommene Einladungen in Communitys der Netze, neueste zuerst.
    public func netSpaceInvites() -> [NetSpaceInvite] { store.netSpaceInvites() }

    /// NetChat mit Einladung: noch kein Chat, nur eine Karte im Reiter „Communitys“.
    func onNetSpaceInvite(_ b: NetBridge, _ c: NetChat, _ inv: NetInvite) {
        let id = NetIds.chat(b.key, c.chatId)
        guard c.kind == NetCommunityRules.kindSpace, store.netChat(id) == nil else { return }
        let now = Store.now()
        let old = store.netSpaceInvite(id)
        let inviter = inv.by.flatMap { $0.isEmpty || NetIds.isOwner($0, owner: b.owner) ? nil : NetIds.ghost(b.key, c.network, $0) }
        let trimmed = { (s: String?, max: Int) in s?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty.map { String($0.prefix(max)) } }
        var row = NetSpaceInvite(id: id, bridge: b.key, remoteId: c.chatId, network: c.network, name: trimmed(c.name, Messenger.maxName) ?? "",
                                 topic: trimmed(c.topic, NetCommunityRules.maxTopic), members: max(0, c.memberCount), inviter: inviter,
                                 inviterName: trimmed(inv.byName, Messenger.maxName) ?? inviter.flatMap { store.netGhost($0)?.name },
                                 avatar: c.avatar.flatMap { $0.hasPrefix("mxc://") ? $0 : nil }, sentAt: old?.sentAt ?? ((1...now).contains(inv.at) ? inv.at : now))
        row.accepted = old?.accepted ?? false
        guard row != old else { return }
        store.upsertNetSpaceInvite(row)
        if let uri = row.avatar, uri != old?.avatar || store.avatar(of: id) == nil { fetchNetAvatar(b.key, uri: uri, owners: [id]) }
        emit(.changed(chat: nil))
    }

    /// Einladung annehmen bzw. ablehnen. Angenommen bleibt sie als „Beitritt angefragt“, bis der Space als Chat kommt.
    public func answerNetSpaceInvite(_ id: String, accept: Bool) async -> NetManageError? {
        guard let row = store.netSpaceInvite(id), !row.accepted else { return nil }
        let cmd = accept ? NetCommunityRules.inviteAcceptCommand : NetCommunityRules.inviteDeclineCommand
        if case .failure(let e) = await netManage(row.bridge, cmd, ["chatId": row.remoteId]) { return e }
        if accept {
            // Kam der Space schon vor der Antwort, ist die Einladung bereits weg.
            if var now = store.netSpaceInvite(id) {
                now.accepted = true
                store.upsertNetSpaceInvite(now)
            }
        } else {
            forgetNetSpaceInvite(id)
        }
        emit(.changed(chat: nil))
        return nil
    }

    /// Einladung ist erledigt (angenommen, abgelehnt, zurückgezogen); ihr Bild nur, wenn es keinen Chat dazu gibt.
    func forgetNetSpaceInvite(_ id: String) {
        guard store.netSpaceInvite(id) != nil else { return }
        store.deleteNetSpaceInvite(id)
        if store.netChat(id) == nil { store.setAvatar(id, nil) }
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Hilfen

    /// Befehl senden und die Antwort prüfen. Lehnt die Bridge ihn für [chat] mit „unsupported“ ab, bietet die App ihn dort nicht
    /// mehr an (netManageOptions).
    private func netManage(_ bridge: String, _ cmd: String, _ args: [String: Any], chat: String? = nil) async -> Result<[String: Any]?, NetManageError> {
        guard let r = await netCommand(bridge, cmd, args, timeout: Messenger.netCommunityTimeout) else { return .failure(.silent) }
        guard r.ok else {
            if r.error?.code == "unsupported", let chat {
                net.unsupported.insert("\(chat)/\(cmd)")
                emit(.changed(chat: nil))
            }
            log.warning("Befehl \(cmd, privacy: .public) abgelehnt: \(r.error?.code ?? "?", privacy: .public)")
            return .failure(.refused(r.error))
        }
        return .success(Messenger.netData(r))
    }

    private func updateNetChat(_ id: String, _ change: (inout NetChatInfo) -> Void) {
        guard var c = store.netChat(id) else { return }
        change(&c)
        store.upsertNetChat(c)
        emit(.changed(chat: id))
    }

    /// Neuer Chat steht gleich da – außer der NetChat kam schon vor der Antwort.
    private func insertNetPlaceholder(_ c: NetChatInfo) -> String {
        if store.netChat(c.id) == nil {
            store.upsertNetChat(c)
            emit(.changed(chat: c.id))
        }
        return c.id
    }
}
