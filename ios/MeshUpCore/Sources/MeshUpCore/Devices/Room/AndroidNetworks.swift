import Foundation

/// Verbundene Netze (eigene Bridge) aus Backup und Umzug der App: Bridge samt Kopplung – sie gilt dem Konto, ein neues Handy mit
/// demselben Schlüssel braucht keinen neuen Link –, Konten im Netz, Kontakte, Chats, Spaces, Lesestände und Einladungen. Die
/// Nachrichten kommen danach mit dem übrigen Verlauf (AndroidMessages.swift). Was die Bridge inzwischen anders weiß, berichtigt ihr
/// Schnappschuss nach dem ersten Verbinden.
///
/// Zugangsdaten zu den Netzen gibt es hier nicht: Sie liegen nur in der Bridge.
extension Messenger {
    /// Gekoppelte Bridges mit Konten, Kontakten und Chats; ergänzt [chats] (Unterhaltung der App → Chat hier, dieselbe x:-ID).
    func importAndroidNetworks(_ source: AndroidPairSource, chats: inout [String: AndroidChat], counts: inout AndroidPairCounts) {
        // Eine begonnene Kopplung (pairedAt = 0) gilt nicht: Ihr Geheimnis steht nur im Link.
        for r in source.rows("SELECT * FROM bridges WHERE pairedAt > 0 ORDER BY createdAt") {
            guard let key = r.text("key"), key.isMeshKey, key != myKey, store.netBridge(tag: NetIds.bridgeTag(key)) == nil else { continue }
            importAndroidBridge(source, r, key: key)
        }
        let bridges = Dictionary(uniqueKeysWithValues: store.netBridges().map { ($0.key, $0) })
        guard !bridges.isEmpty else { return }
        for r in source.rows("SELECT * FROM net_logins") {
            guard let bridge = r.text("bridgeKey"), bridges[bridge] != nil, let login = r.text("loginId"), !login.isEmpty else { continue }
            store.upsertNetLogin(NetLogin(bridge: bridge, login: login, network: r.text("network") ?? "", remoteName: r.text("remoteName"), phone: r.text("remoteProfile"),
                                          state: r.text("state") ?? "", error: r.text("stateError"), message: r.text("stateMessage"),
                                          phoneLastSeen: r.int("phoneLastSeen"), updatedAt: r.int("updatedAt")))
        }
        for r in source.rows("SELECT * FROM ext_contacts") {
            guard let bridge = r.text("bridgeKey"), bridges[bridge] != nil, let id = r.text("id"), NetIds.tagOf(id) == NetIds.bridgeTag(bridge),
                  let remote = r.text("remoteUserId"), !remote.isEmpty else { continue }
            var g = NetGhostInfo(id: id, bridge: bridge, network: r.text("network") ?? "", remoteId: remote)
            g.name = r.text("name").map { String($0.prefix(Messenger.maxName)) }
            g.identifiers = Array(AndroidJSON.strings(r.text("identifiers")).prefix(16))
            g.isBot = r.bool("isBot")
            g.about = r.text("about")
            g.aboutAt = r.int("aboutAt") > 0 ? r.int("aboutAt") : nil
            g.business = r.text("business")?.nilIfEmpty
            g.lastSeen = r.int("lastSeen")
            // Mit Bild hier gilt seine Adresse als geholt; ohne holt es der nächste Stand der Bridge.
            if let image = source.read(r.text("avatarPath"), limit: 1 << 20) {
                g.avatar = r.text("avatar")
                store.setAvatar(id, image)
            }
            store.upsertNetGhost(g)
        }
        importAndroidNetChats(source, bridges: bridges, chats: &chats, counts: &counts)
        importAndroidSpaceInvites(source, bridges: bridges)
    }

    private func importAndroidBridge(_ source: AndroidPairSource, _ r: SQLiteDatabase.Row, key: String) {
        var b = NetBridge(key: key, name: String((r.text("name") ?? "").prefix(64)), createdAt: r.int("createdAt"))
        b.addresses = (r.text("addresses") ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        b.pairedAt = r.int("pairedAt")
        b.lastSeen = r.int("lastSeen")
        b.version = r.text("version") ?? ""
        b.gateway = r.text("gateway") ?? ""
        b.sourceUrl = r.text("sourceUrl") ?? ""
        b.upstream = (AndroidJSON.object(r.text("upstream")) ?? [:]).compactMap { k, v in (v as? String).map { NetKeyValue(key: k, value: $0) } }.sorted { $0.key < $1.key }
        b.networks = AndroidJSON.objects(r.text("networks")).compactMap(Messenger.androidNetwork)
        b.features = AndroidJSON.strings(r.text("features"))
        b.connected = r.bool("connected")
        b.owner = r.text("remoteOwner") ?? ""
        store.upsertNetBridge(b)
        // Die Bridge ist ein gespeicherter, bestätigter Kontakt ohne Chat (wie nach dem Koppeln, pairBridge).
        var c = store.contact(key) ?? Contact(key: key, name: b.name, saved: true, createdAt: b.createdAt)
        c.saved = true
        c.verified = true
        c.blocked = false
        if c.name.isEmpty { c.name = b.name }
        if c.nodes.isEmpty { c.nodes = NodeAddress.clean(b.addresses, allowLocal: configuration.allowLocalNodes) }
        store.upsert(c)
    }

    /// Ein Netz der Bridge (Payload.NetNetwork als JSON).
    static func androidNetwork(_ o: [String: Any]) -> NetNetwork? {
        guard let id = o["id"] as? String, !id.isEmpty else { return nil }
        let flows = (o["loginFlows"] as? [Any] ?? []).compactMap { f -> NetLoginFlow? in
            guard let f = f as? [String: Any], let id = f["id"] as? String else { return nil }
            return NetLoginFlow(id: id, name: f["name"] as? String ?? id, description: f["description"] as? String ?? "")
        }
        return NetNetwork(id: id, displayName: o["displayName"] as? String ?? id, loginFlows: flows, caps: o["caps"] as? String)
    }

    private func importAndroidNetChats(_ source: AndroidPairSource, bridges: [String: NetBridge], chats: inout [String: AndroidChat], counts: inout AndroidPairCounts) {
        var members = [String: [SQLiteDatabase.Row]]()
        for m in source.rows("SELECT m.* FROM group_members m JOIN conversations c ON c.id = m.groupId WHERE c.network IS NOT NULL ORDER BY m.rowid") {
            if let g = m.text("groupId") { members[g, default: []].append(m) }
        }
        var bans = [String: [NetMemberInfo]]()
        for b in source.rows("SELECT b.* FROM group_bans b JOIN conversations c ON c.id = b.groupId WHERE c.network IS NOT NULL ORDER BY b.rowid") {
            guard let g = b.text("groupId"), let key = b.text("memberKey"), NetIds.isExternal(key) else { continue }
            bans[g, default: []].append(NetMemberInfo(key: key, name: b.text("name") ?? ""))
        }
        for r in source.rows("SELECT * FROM conversations WHERE network IS NOT NULL AND bridgeKey IS NOT NULL") {
            guard let id = r.text("id"), let bridge = r.text("bridgeKey"), let b = bridges[bridge], NetIds.tagOf(id) == NetIds.bridgeTag(bridge),
                  let remote = r.text("remoteChatId"), !remote.isEmpty, let network = r.text("network") else { continue }
            let kind = r.text("netKind") ?? ""
            let peer = r.text("peerKey").flatMap { NetIds.isExternal($0) ? $0 : nil }
            var c = NetChatInfo(id: id, bridge: bridge, remoteId: remote, network: network, kind: kind, login: r.text("netLogin"),
                                title: "", topic: r.text("netTopic")?.nilIfEmpty, peer: peer, parent: r.text("parentId"), caps: r.text("capabilities"),
                                createdAt: r.int("createdAt"))
            c.title = r.text("title")?.nilIfEmpty ?? peer.flatMap { store.netGhost($0)?.name } ?? b.network(network)?.displayName ?? network
            c.active = r.bool("active")
            c.blocked = r.bool("netBlocked")
            c.announce = r.bool("netAnnounce")
            c.locked = r.bool("netLocked")
            c.selfAdmin = r.bool("netSelfAdmin")
            c.defaultSub = r.bool("netDefaultSub")
            if case .int(let v)? = r.value("netReadOnly") { c.readOnly = v != 0 }
            c.sendRole = r.text("netSendRole")
            c.memberCount = Int(r.int("netMemberCount"))
            c.threadReplies = r.bool("netThreadReplies")
            var joins = [String: Int64]()
            for m in (members[id] ?? []).prefix(Messenger.netMaxMembers) {
                guard let key = m.text("memberKey"), key == myKey || NetIds.isExternal(key) else { continue }
                c.members.append(NetMemberInfo(key: key, name: String((m.text("name") ?? "").prefix(Messenger.maxName)),
                                               // Moderatoren gelten in der App zugleich als Admin.
                                               role: m.bool("moderator") ? "moderator" : (m.bool("admin") ? "admin" : nil)))
                joins[key] = m.int("joinedAt")
            }
            c.banned = bans[id]
            store.upsertNetChat(c)
            if !c.isDirect && !c.hidden { store.setNetMemberJoins(chat: id, joins) }
            // Die Adresse des Bilds kennt die App nicht mehr – die Bridge nennt sie wieder, bis dahin gilt dieses.
            let image = source.read(r.text("avatarPath"), limit: 1 << 20) ?? (c.isDirect ? peer.flatMap { store.avatar(of: $0) } : nil)
            if let image { store.setAvatar(id, image) }
            importAndroidSwitches(r, chat: id, scope: .account)
            chats[id] = AndroidChat(id: id, kind: .network(direct: c.isDirect), me: myKey)
            if !c.hidden { counts.networkChats += 1 }
        }
        for r in source.rows("SELECT * FROM net_read_marks") {
            guard let id = r.text("conversationId"), chats[id]?.isNet == true, let reader = r.text("readerKey"), NetIds.isExternal(reader),
                  let message = r.text("messageId") else { continue }
            store.advanceNetReadMark(chat: id, NetReadMark(member: reader, upTo: r.int("messageTime"), messageId: message, readAt: r.int("readAt")))
        }
    }

    /// Einladungen in Spaces (community_invites mit Netz): offen oder angenommen, bis der Space als Chat kommt.
    private func importAndroidSpaceInvites(_ source: AndroidPairSource, bridges: [String: NetBridge]) {
        for r in source.rows("SELECT * FROM community_invites WHERE network IS NOT NULL AND outgoing = 0") {
            guard let id = r.text("id"), let bridge = r.text("bridgeKey"), bridges[bridge] != nil, NetIds.tagOf(id) == NetIds.bridgeTag(bridge),
                  store.netChat(id) == nil, let remote = r.text("remoteChatId"), let network = r.text("network"),
                  r.int("state") != Int64(CommunityInviteInfo.State.declined.rawValue) else { continue }
            var i = NetSpaceInvite(id: id, bridge: bridge, remoteId: remote, network: network, name: String((r.text("name") ?? "").prefix(Messenger.maxName)),
                                   topic: r.text("description"), members: max(0, Int(r.int("members"))),
                                   inviter: r.text("peerKey").flatMap { NetIds.isExternal($0) ? $0 : nil }, inviterName: r.text("peerName")?.nilIfEmpty,
                                   avatar: nil, sentAt: r.int("sentAt"))
            i.accepted = r.int("state") == Int64(CommunityInviteInfo.State.accepted.rawValue)
            if let image = source.read(r.text("avatarPath"), limit: 1 << 20) {
                i.avatar = r.text("avatarUri")
                store.setAvatar(id, image)
            }
            store.upsertNetSpaceInvite(i)
        }
    }
}
