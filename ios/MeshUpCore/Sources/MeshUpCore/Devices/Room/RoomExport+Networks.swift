import Foundation

/// Verbundene Netze für die Room-Datenbank beim Umzug (Gegenstück zu AndroidNetworks.swift): Bridge samt Kopplung – sie gilt dem
/// Konto, das neue Handy braucht keinen neuen Link –, Konten im Netz, Kontakte mit Bild, Chats, Spaces, Lesestände, Einladungen.
/// Zugangsdaten zu den Netzen gibt es auch hier nicht.
extension Messenger {
    /// Art der Netz-Chats in der App (ConversationType.NETWORK).
    static let roomNetworkType = 3

    /// Ergänzt [chats] um die Netz-Chats, je mit der Zuordnung ihrer Nachrichten-IDs ([roomNetIds]).
    func roomNetworks(_ sink: RoomSink, chats: inout [String: RoomChat]) throws {
        let w = sink.writer
        let now = sink.options.now
        let bridges = store.netBridges().filter(\.paired)
        guard !bridges.isEmpty else { return }
        for b in bridges {
            try w.insert("bridges", [
                "key": .text(b.key), "name": .text(b.name), "addresses": .text(b.addresses.joined(separator: ",")), "ownerAccount": .text(myKey),
                "remoteOwner": .text(b.owner), "pairedAt": .int(b.pairedAt), "version": .text(b.version), "gateway": .text(b.gateway),
                "upstream": .text(RoomExport.json(b.upstream.map { ($0.key, .string($0.value)) })), "sourceUrl": .text(b.sourceUrl),
                "networks": .text("[" + b.networks.map(RoomExport.networkJSON).joined(separator: ",") + "]"), "features": .text(RoomExport.stringsJSON(b.features)),
                "connected": .bool(b.connected), "lastSeen": .int(b.lastSeen), "createdAt": .int(b.createdAt),
            ])
            for l in store.netLogins(b.key) {
                try w.insert("net_logins", [
                    "bridgeKey": .text(b.key), "loginId": .text(l.login), "network": .text(l.network), "remoteName": .text(l.remoteName), "remoteProfile": .text(l.phone),
                    "state": .text(l.state), "stateError": .text(l.error), "stateMessage": .text(l.message), "phoneLastSeen": .int(l.phoneLastSeen), "updatedAt": .int(l.updatedAt),
                ])
            }
        }
        let known = Set(bridges.map(\.key))
        for g in bridges.flatMap({ store.netGhosts(bridge: $0.key) }) {
            let image = try sink.image("avatars", owner: g.id, store.avatar(of: g.id))
            try w.insert("ext_contacts", [
                "id": .text(g.id), "bridgeKey": .text(g.bridge), "network": .text(g.network), "remoteUserId": .text(g.remoteId), "name": .text(g.name),
                // Ohne Bild hier fehlt auch seine Adresse – dann holt die App es mit dem nächsten Stand der Bridge.
                "avatar": .text(image == nil ? nil : g.avatar), "identifiers": .text(RoomExport.stringsJSON(g.identifiers)), "isBot": .bool(g.isBot), "updatedAt": .int(now),
                "avatarPath": .text(image?.path), "about": .text(g.about), "aboutAt": .int(g.aboutAt ?? 0), "business": .text(g.business),
                "lastSeen": .int(g.lastSeen),
            ])
        }
        for c in store.netChats() where known.contains(c.bridge) { chats[c.id] = try roomNetChat(sink, c) }
        for i in store.netSpaceInvites() where known.contains(i.bridge) {
            let image = try sink.image("avatars", owner: i.id, store.avatar(of: i.id))
            try w.insert("community_invites", [
                "id": .text(i.id), "communityId": .text(i.id), "outgoing": .bool(false), "peerKey": .text(i.inviter ?? ""), "peerName": .text(i.inviterName ?? ""),
                "name": .text(i.name), "description": .text(i.topic), "avatarPath": .text(image?.path), "members": .int(i.members), "network": .text(i.network),
                "bridgeKey": .text(i.bridge), "remoteChatId": .text(i.remoteId), "avatarUri": .text(image == nil ? nil : i.avatar),
                "state": .int(i.accepted ? CommunityInviteInfo.State.accepted.rawValue : CommunityInviteInfo.State.open.rawValue), "sentAt": .int(i.sentAt), "updatedAt": .int(i.sentAt),
            ])
        }
    }

    private func roomNetChat(_ sink: RoomSink, _ c: NetChatInfo) throws -> RoomChat {
        let w = sink.writer
        var v = roomSwitches(c.id, sink)
        let image = c.isDirect ? nil : try sink.image("avatars", owner: c.id, store.avatar(of: c.id))
        v["peerKey"] = .text(c.peer)
        // Einzelchats benennt die App nach dem Kontakt.
        v["title"] = .text(c.isDirect ? nil : c.title)
        v["active"] = .bool(c.active)
        v["avatarPath"] = .text(image?.path)
        v["avatarHash"] = .text(image?.hash)
        v["network"] = .text(c.network)
        v["bridgeKey"] = .text(c.bridge)
        v["remoteChatId"] = .text(c.remoteId)
        v["netKind"] = .text(c.kind)
        v["parentId"] = .text(c.parent)
        v["capabilities"] = .text(c.caps)
        v["netLogin"] = .text(c.login)
        v["netMemberCount"] = .int(c.memberCount)
        v["netBlocked"] = .bool(c.blocked)
        v["netAnnounce"] = .bool(c.announce)
        v["netLocked"] = .bool(c.locked)
        v["netDefaultSub"] = .bool(c.defaultSub)
        v["netSelfAdmin"] = .bool(c.selfAdmin)
        v["netTopic"] = .text(c.topic)
        v["netReadOnly"] = c.readOnly.map { .bool($0) } ?? .null
        v["netSendRole"] = .text(c.sendRole)
        v["netThreadReplies"] = .bool(c.threadReplies)
        let joins = store.netMemberJoins(chat: c.id)
        for m in c.members {
            // Moderatoren gelten in der App zugleich als Admin.
            let moderator = m.role == "moderator"
            try w.insert("group_members", ["groupId": .text(c.id), "memberKey": .text(m.key), "name": .text(m.name), "admin": .bool(moderator || m.role == "admin"),
                                           "anonymous": .bool(false), "joinedAt": .int(joins[m.key] ?? 0), "moderator": .bool(moderator)])
        }
        for m in c.banned ?? [] {
            try w.insert("group_bans", ["groupId": .text(c.id), "memberKey": .text(m.key), "name": .text(m.name), "bannedAt": .int(sink.options.now)])
        }
        let ids = roomNetIds(c.id)
        for m in store.netReadMarks(chat: c.id) {
            try w.insert("net_read_marks", ["conversationId": .text(c.id), "readerKey": .text(m.member), "messageId": .text(ids[m.messageId] ?? m.messageId),
                                            "messageTime": .int(m.upTo), "readAt": .int(m.readAt)])
        }
        var chat = RoomChat(id: c.id, type: Messenger.roomNetworkType, values: v, lastActivity: c.createdAt)
        chat.createdAt = c.createdAt
        chat.named = !c.isDirect
        chat.peer = c.peer
        chat.net = true
        chat.ids = ids
        return chat
    }

    /// Nachrichten eines Netz-Chats, die in der App anders heißen: Sie führt eine eigene, sobald die Bridge sie bestätigt hat, unter der
    /// Ereignis-ID (hier bleibt die eigene Kennung).
    private func roomNetIds(_ chat: String) -> [String: String] {
        var out = [String: String]()
        for r in (try? store.db.query("SELECT id, event_id FROM net_messages WHERE chat = ? AND event_id IS NOT NULL AND event_id != id", [.text(chat)])) ?? [] {
            if let id = r.text("id"), let event = r.text("event_id"), !event.isEmpty { out[id] = event }
        }
        return out
    }

    /// Spalten einer Nachricht, die es nur in Netz-Chats gibt.
    func roomNetColumns(_ m: ChatMessage) -> [String: RoomValue] {
        var v = [String: RoomValue]()
        let ref = store.netRef(chat: m.chat, id: m.id)
        // Noch nicht bestätigt: ID und Kennung sind gleich – daran erkennt die App es.
        if m.outgoing { v["netTxn"] = .text(ref?.eventId == nil ? m.id : ref?.txn) }
        v["netError"] = .text(ref?.error)
        guard !m.deleted else { return v }
        if let i = store.netInvite(chat: m.chat, id: m.id) { v["netInvite"] = .text(RoomExport.inviteJSON(i)) }
        v["emojis"] = .text(CustomEmojis.encode(m.customEmojis))
        if m.media?.onceInNetwork == true { v["netViewOnceElsewhere"] = .bool(true) }
        return v
    }
}

extension RoomExport {
    static func stringsJSON(_ list: [String]) -> String {
        let data = (try? JSONSerialization.data(withJSONObject: list, options: [.withoutEscapingSlashes])) ?? Data("[]".utf8)
        return String(decoding: data, as: UTF8.self)
    }

    /// NetNetwork der App (Vorgabewerte weggelassen).
    static func networkJSON(_ n: NetNetwork) -> String {
        var f: [(String, JSONValue)] = [("id", .string(n.id)), ("displayName", .string(n.displayName))]
        if !n.loginFlows.isEmpty {
            f.append(("loginFlows", .raw("[" + n.loginFlows.map { l in
                json([("id", .string(l.id)), ("name", .string(l.name))] + (l.description.isEmpty ? [] : [("description", .string(l.description))]))
            }.joined(separator: ",") + "]")))
        }
        if let caps = n.caps { f.append(("caps", .string(caps))) }
        return json(f)
    }

    /// NetGroupInvite der App.
    static func inviteJSON(_ i: NetGroupInvite) -> String {
        var f: [(String, JSONValue)] = [("jid", .string(i.jid)), ("code", .string(i.code))]
        if i.expiresAt != 0 { f.append(("expiresAt", .int(Int(i.expiresAt)))) }
        if let v = i.name { f.append(("name", .string(v))) }
        if let v = i.inviter { f.append(("inviter", .string(v))) }
        if i.parent { f.append(("parent", .bool(true))) }
        if let v = i.caption { f.append(("caption", .string(v))) }
        return json(f)
    }
}
