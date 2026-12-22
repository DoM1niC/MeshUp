import Foundation

/// Was beim Umzug auf ein Android-Handy über Chats, Kontakte, Netze und Feed hinaus mitgeht (Gegenstück zu AndroidAccountExtras.swift):
/// eigene Pseudonyme, MeshUp-Communitys, laufende Status, Geplantes samt Medien, Bilder eigener Emoji, Hintergründe, Notrufe und der
/// Stand der Zustellung. Dieses iPhone setzt sich danach zurück – was hier fehlt, ist weg und gehört in den Hinweis vor dem Umzug
/// (MoveOutView).
extension Messenger {
    // ---------------------------------------------------------------- Pseudonyme

    /// Eigene Pseudonyme: Der private Schlüssel geht nur in den Eintrag keys/pseudonyms.json des verschlüsselten Archivs
    /// ([RoomExportResult.pseudonyms]), nie in die Datenbank; die App versiegelt ihn beim Übernehmen mit ihrem Keystore.
    func roomPseudonyms(_ sink: RoomSink) throws -> [(key: String, privateKey: Data)] {
        var out = [(key: String, privateKey: Data)]()
        for p in store.pseudonyms() {
            guard let publicKey = Data(hex: p.key), let keys = PseudonymSeal.open(p.sealed, publicKey: publicKey, identity: identity) else { continue }
            try sink.writer.insert("identities", ["key": .text(p.key), "name": .text(p.name), "groupId": .text(p.groupId), "createdAt": .int(p.createdAt)])
            out.append((p.key, keys.privateKey))
            // Zustellschlüssel nur der anderen eigenen Geräte; den eigenen legt das neue Handy neu an.
            for d in store.pseudonymDevices(p.key) where d.device != myDevice {
                try sink.writer.insert("pseudonym_devices", ["pseudonym": .text(p.key), "deliveryKey": .text(d.delivery), "deviceKey": .text(d.device), "addedAt": .int(d.addedAt)])
            }
        }
        return out
    }

    // ---------------------------------------------------------------- Communitys

    func roomCommunities(_ sink: RoomSink) throws {
        let w = sink.writer
        for c in store.communities() {
            let image = try sink.image("avatars", owner: c.id, store.communityAvatar(c.id))
            try w.insert("conversations", [
                "id": .text(c.id), "type": .int(4), "title": .text(c.name), "description": .text(c.description), "groupVersion": .int(c.version), "active": .bool(c.active),
                "archived": .bool(c.archived), "avatarPath": .text(image?.path), "avatarHash": .text(image == nil ? nil : c.avatarHash?.hex ?? image?.hash),
                "createdAt": .int(max(1, c.createdAt)), "lastActivity": .int(max(1, c.createdAt)),
            ])
            for a in c.admins {
                try w.insert("group_members", ["groupId": .text(c.id), "memberKey": .text(a.key), "name": .text(a.name), "admin": .bool(true), "anonymous": .bool(false)])
            }
            for g in c.groups {
                let thumb = try sink.image("avatars", owner: "cg_" + g.groupId, store.communityGroupThumb(c.id, g.groupId))
                try w.insert("community_groups", [
                    "communityId": .text(c.id), "groupId": .text(g.groupId), "name": .text(g.name), "admins": .text(g.admins.joined(separator: ",")), "members": .int(g.members),
                    "announcement": .bool(g.announcement), "position": .int(g.position), "avatarHash": .text(thumb == nil ? nil : g.thumbHash?.hex), "avatarPath": .text(thumb?.path),
                ])
            }
            if let trust = store.communityTrust(c.id) {
                try w.insert("group_trust", ["groupId": .text(c.id), "data": .blob(RoomExport.androidGroupTrust(trust, community: true)), "updatedAt": .int(sink.options.now)])
            }
        }
        for i in store.communityInvites() {
            let image = try sink.image("avatars", owner: "ci_" + i.id, store.communityInviteAvatar(i.id))
            try w.insert("community_invites", [
                "id": .text(i.id), "communityId": .text(i.communityId), "outgoing": .bool(i.outgoing), "peerKey": .text(i.peerKey), "peerName": .text(i.peerName), "name": .text(i.name),
                "description": .text(i.description), "avatarPath": .text(image?.path), "members": .int(i.members), "announcement": .text(i.announcement), "secret": .text(i.secret),
                "state": .int(i.state.rawValue), "sentAt": .int(i.sentAt), "until": .int(i.until), "updatedAt": .int(i.updatedAt),
            ])
        }
    }

    // ---------------------------------------------------------------- Status

    /// Laufende Status mit Aufrufen und Likes. Ihre Fotos gehen auch ohne „Medien“ mit: Nachladen lassen sie sich nicht, und nach
    /// 24 Stunden sind sie weg.
    func roomStories(_ sink: RoomSink) throws {
        let w = sink.writer
        for s in store.stories(now: sink.options.now) {
            let base = "media/story_" + RoomExport.safe(s.id)
            let image = try store.storyImage(s.id).map { try sink.save(base + ".jpg", $0) }
            if s.kind == StoryKind.image && image == nil { continue }
            var file: String?
            if let f = s.file {
                file = try store.file(f.fileId.hex).flatMap { try roomFile(sink, $0, messageId: StoryRules.envelopeTag(s.id)) }
                if file == nil { continue }
            }
            let link = try s.link?.image.flatMap { $0.isEmpty ? nil : try sink.save(base + "_link.jpg", $0) }
            let net = store.netStory(s.id)
            try w.insert("stories", [
                "id": .text(s.id), "authorKey": .text(s.author), "kind": .int(s.kind), "text": .text(s.text), "background": .int(s.background), "font": .int(s.font),
                "textScale": .real(Double(s.textScale)), "mediaPath": .text(image), "fileId": .text(file), "width": .int(s.width), "height": .int(s.height),
                "durationMs": .int(s.durationMs), "createdAt": .int(s.createdAt), "sentAt": .int(s.sentAt), "expiresAt": .int(s.expiresAt), "viewed": .bool(s.viewed),
                "network": .text(net?.network), "netChatId": .text(net?.chat), "netEventId": .text(net?.eventId), "linkUrl": .text(s.link?.url), "linkTitle": .text(s.link?.title),
                "linkDescription": .text(s.link?.description), "linkImagePath": .text(link), "noSave": .bool(s.noSave), "mentions": .text(RoomExport.mentionsJSON(s.mentions)),
            ])
            for v in store.storyViewers(s.id) {
                try w.insert("story_views", ["storyId": .text(s.id), "viewerKey": .text(v.viewer), "viewedAt": .int(v.viewedAt), "liked": .bool(v.liked), "likedAt": .int(v.likedAt)])
            }
            for n in store.netStorySends(story: s.id) {
                try w.insert("story_net_links", ["storyId": .text(s.id), "netChatId": .text(n.chat), "txn": .text(n.txn), "netEventId": .text(n.eventId)])
            }
        }
    }

    // ---------------------------------------------------------------- Geplantes

    /// Geplante Nachrichten mit Antwort, Erwähnungen und Medien (auch ohne „Medien“ – sie gibt es sonst nirgends). Was hier nicht mehr
    /// von selbst hinausgeht (ScheduledMessage.held), darf es auch dort nicht: Medien gelten als zweimal versucht, ein Text steht als
    /// nicht gesendet im Chat – so hält es die App mit Geplantem, das sie aufgibt.
    func roomScheduled(_ sink: RoomSink, chats: inout [String: RoomChat]) throws {
        let now = sink.options.now
        for s in store.scheduled() {
            guard var chat = chats[s.chat] else { continue }
            if s.held && s.media == nil {
                let id = UUID().uuidString.lowercased()
                try sink.writer.insert("messages", [
                    "id": .text(id), "conversationId": .text(chat.id), "senderKey": .text(chat.me ?? myKey), "outgoing": .bool(true), "kind": .int(GapRules.Kind.text), "text": .text(s.text),
                    "replyToId": .text(s.replyTo.map { chat.ids[$0] ?? $0 }), "threadRootId": .text(s.thread.map { chat.ids[$0] ?? $0 }), "timestamp": .int(now), "sentAt": .int(now),
                    "status": .int(GapRules.Status.failed), "read": .bool(true), "mentions": .text(RoomExport.mentionsJSON(s.mentions)), "broadcastId": .text(chat.type == 2 ? id : nil),
                    "netTxn": .text(chat.net ? id : nil),
                ])
                chat.lastActivity = now
                chat.lastMessageId = id
                chats[s.chat] = chat
                continue
            }
            var media: String?
            if let m = s.media {
                guard let json = try roomScheduledMedia(sink, s, m) else { continue }
                media = json
            }
            try sink.writer.insert("scheduled_messages", [
                "id": .text(s.id), "conversationId": .text(chat.id), "text": .text(s.text), "replyToId": .text(s.replyTo.map { chat.ids[$0] ?? $0 }), "sendAt": .int(s.sendAt),
                "createdAt": .int(s.createdAt > 0 ? s.createdAt : now), "mentions": .text(RoomExport.mentionsJSON(s.mentions)), "media": .text(media),
                "threadRootId": .text(s.thread.map { chat.ids[$0] ?? $0 }),
            ])
        }
    }

    /// ScheduledMedia der App: dieselben Teile, ihre Dateien unter scheduled/<ID>/; nil = keine Datei mehr da.
    private func roomScheduledMedia(_ sink: RoomSink, _ s: ScheduledMessage, _ m: ScheduledMedia) throws -> String? {
        var parts = [String]()
        for p in m.parts {
            guard let url = scheduledFile(s.id, p.file) else { continue }
            try sink.copy(url, to: "scheduled/\(s.id)/\(p.file)")
            var f: [(String, RoomExport.JSONValue)] = [("file", .string(p.file)), ("kind", .string(p.kind))]
            if let v = p.name { f.append(("name", .string(v))) }
            if let v = p.mime { f.append(("mime", .string(v))) }
            f.append(("size", .int(Int(AccountBackup.fileSize(url)))))
            if let v = p.caption { f.append(("caption", .string(v))) }
            if let v = RoomExport.mentionsJSON(p.mentions) { f.append(("mentions", .string(v))) }
            if p.gif { f.append(("gif", .bool(true))) }
            if let c = p.clip { f += [("clipStartMs", .int(Int(c.startMs))), ("clipEndMs", .int(Int(c.endMs)))] }
            parts.append(RoomExport.json(f))
        }
        guard !parts.isEmpty else { return nil }
        return RoomExport.json([("quality", .string(m.quality.uppercased())), ("viewOnce", .bool(m.viewOnce)), ("parts", .raw("[" + parts.joined(separator: ",") + "]")),
                                ("attempts", .int(s.held ? ScheduledMedia.maxAttempts : m.attempts))])
    }

    /// Geplante Beiträge (FeedSchedule.Content der App) samt Fotos bzw. Video unter scheduled/<ID>/ – die Fotos in hoher Qualität, wo es
    /// sie gibt: Die App verkleinert selbst.
    func roomFeedScheduled(_ sink: RoomSink) throws {
        for s in store.feedScheduled() {
            let dir = feedScheduledDir(s.id)
            func copy(_ name: String) throws -> Bool {
                let url = dir.appendingPathComponent(name)
                guard Messenger.safeFolder(name), FileManager.default.fileExists(atPath: url.path) else { return false }
                try sink.copy(url, to: "scheduled/\(s.id)/\(name)")
                return true
            }
            let c = s.content
            var f = [(String, RoomExport.JSONValue)]()
            if let video = c.video, try copy(video) {
                f.append(("video", .string(video)))
                if c.gif { f.append(("gif", .bool(true))) }
                if let clip = c.clip { f += [("clipStartMs", .int(Int(clip.startMs))), ("clipEndMs", .int(Int(clip.endMs)))] }
            } else {
                let images = try (c.photos.count == c.images.count && !c.photos.isEmpty ? c.photos : c.images).filter { try copy($0) }
                if !images.isEmpty { f.append(("images", .strings(images))) }
            }
            if !c.pollOptions.isEmpty { f += [("pollOptions", .strings(c.pollOptions)), ("pollDays", .int(c.pollDays)), ("pollMulti", .bool(c.pollMulti))] }
            if let mentions = c.mentions { f.append(("mentions", .string(mentions))) }
            guard !s.text.isEmpty || f.contains(where: { $0.0 == "images" || $0.0 == "video" }) else { continue }
            try sink.writer.insert("feed_scheduled", ["id": .text(s.id), "sendAt": .int(s.sendAt), "createdAt": .int(s.createdAt), "text": .text(s.text),
                                                      "content": .text(f.isEmpty ? nil : RoomExport.json(f)), "attempts": .int(s.attempts)])
        }
    }

    // ---------------------------------------------------------------- Bilder eigener Emoji, Hintergründe

    func roomEmoji(_ sink: RoomSink) throws {
        guard let dir = sideFolder("emoji") else { return }
        for name in ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).sorted() where CustomEmojis.isFile(name) {
            try sink.copy(dir.appendingPathComponent(name), to: "emoji/" + name)
        }
    }

    /// Hintergründe: der aller Chats in den DataStore (Rückgabe), die einzelner nach chat_wallpapers.
    func roomWallpapers(_ sink: RoomSink, chats: [String: RoomChat]) throws -> [(String, DataStorePreferences.Value)] {
        var preferences = [(String, DataStorePreferences.Value)]()
        for item in sink.options.app.wallpapers {
            let w = item.wallpaper
            guard let own = w.chat else {
                if let jpeg = item.jpeg { preferences.append(("chat_wallpaper", .string(try sink.save("wallpaper/wallpaper.jpg", jpeg)))) }
                preferences += [("chat_wallpaper_dim", .int(Int32(min(max(w.dim, 0), 80)))), ("chat_wallpaper_pattern", .bool(w.pattern))]
                continue
            }
            guard let chat = chats[own] else { continue }
            var image: String?
            if let jpeg = item.jpeg {
                let name = RoomExport.safe(chat.id) + ".jpg"
                try sink.save("wallpaper/chats/" + name, jpeg)
                image = name
            }
            try sink.writer.insert("chat_wallpapers", ["conversationId": .text(chat.id), "image": .text(image), "color": w.color.map { .int(Int64(Int32(bitPattern: $0))) } ?? .null,
                                                       "pattern": .bool(w.pattern), "dim": .int(min(max(w.dim, 0), 80)), "updatedAt": .int(sink.options.now)])
        }
        return preferences
    }

    // ---------------------------------------------------------------- Zustellung, Notrufe

    /// Noch nicht zugestellte Umschläge Byte für Byte unter derselben ID – neu verschlüsselt wird nichts –, Grabsteine und was der
    /// Abgleich mit den eigenen Geräten noch erwartet.
    func roomDelivery(_ sink: RoomSink) throws {
        let w = sink.writer
        let now = sink.options.now
        for r in (try? store.db.query("SELECT id FROM envelopes WHERE expires_at > ? ORDER BY stored_at", [.int(now)])) ?? [] {
            guard let e = r.text("id").flatMap({ store.envelope($0) }) else { continue }
            let account = store.accountOf(e.recipient)
            try w.insert("envelopes", [
                "id": .text(e.id), "tag": .text(e.tag), "ackHash": .text(e.ackHash), "createdAt": .int(e.createdAt), "expiresAt": .int(e.expiresAt), "hops": .int(e.hops),
                "size": .int(e.data.count), "data": .blob(e.data), "own": .bool(true), "messageId": .text(roomEnvelopeMessage(e.messageId)), "recipientKey": .text(account),
                "storedAt": .int(e.storedAt), "transmitted": .bool(e.transmitted), "deviceKey": .text(account == e.recipient ? nil : e.recipient), "mailbox": .int(e.mailbox),
            ])
        }
        for r in (try? store.db.query("SELECT * FROM tombstones WHERE expires_at > ?", [.int(now)])) ?? [] {
            guard let id = r.text("id") else { continue }
            try w.insert("tombstones", ["id": .text(id), "ackSecret": .blob(r.blob("ack_secret")), "createdAt": .int(r.int("received_at")), "expiresAt": .int(r.int("expires_at"))])
        }
        for r in (try? store.db.query("SELECT * FROM own_pending")) ?? [] {
            guard let id = r.text("message_id") else { continue }
            let recipient = r.text("recipient") ?? ""
            try w.insert("own_pending", ["messageId": .text(id), "kind": .int(r.int("kind")), "recipient": .text(recipient), "at": .int(r.int("at")), "createdAt": .int(r.int("created_at"))])
        }
        for r in (try? store.db.query("SELECT * FROM own_relays")) ?? [] {
            guard let id = r.text("envelope_id"), store.envelope(id) != nil else { continue }
            try w.insert("own_relays", ["envelopeId": .text(id), "recipientKey": .text(r.text("recipient") ?? ""), "messageId": .text(r.text("message_id")), "origin": .text(r.text("origin") ?? ""),
                                        "createdAt": .int(r.int("created_at"))])
        }
    }

    /// Bei Gruppen steht hier der Chat davor (groupEnvelopeTag); an Umschlägen für die Bridge merkt sich die App keine Nachricht.
    private func roomEnvelopeMessage(_ tag: String?) -> String? {
        guard let tag else { return nil }
        if let (_, id) = Messenger.groupEnvelopeTag(tag) { return id }
        return store.netRef(txn: tag) == nil ? tag : nil
    }

    /// Einstellungen des Notrufs samt Notfallkontakten für den DataStore der App.
    func roomSosPreferences() -> [(String, DataStorePreferences.Value)] {
        typealias Key = RoomAccount.Key
        let s = sosSettings()
        return [(Key.sosEnabled, .bool(s.enabled)), (Key.sosContacts, .strings(s.contacts)), (Key.sosNearbyDefault, .bool(s.nearbyDefault)),
                (Key.sosReceiveNearby, .bool(s.receiveNearby)), (Key.sosRelay, .bool(s.relay))]
    }

    /// Verlauf der Notrufe. Ein eigener, der noch läuft, endet: Das neue Handy kennt weder Taste noch Standort dazu.
    func roomSos(_ sink: RoomSink) throws {
        for r in (try? store.db.query("SELECT DISTINCT id FROM sos")) ?? [] {
            guard let s = r.text("id").flatMap({ store.sosRecord($0) }) else { continue }
            try sink.writer.insert("sos_alerts", [
                "id": .text(s.id), "senderKey": .text(s.senderKey), "name": .text(s.name), "own": .bool(s.own), "text": .text(s.text), "startedAt": .int(s.startedAt),
                "receivedAt": .int(s.receivedAt), "updatedAt": .int(s.updatedAt), "seq": .int(s.seq), "latitude": .real(s.latitude), "longitude": .real(s.longitude),
                "accuracy": .real(Double(s.accuracy)), "locatedAt": .int(s.locatedAt), "endedAt": .int(s.own && s.endedAt == 0 ? sink.options.now : s.endedAt), "direct": .bool(s.direct),
                "nearby": .bool(s.nearby), "hops": .int(s.hops), "response": .int(s.response), "seenAt": .int(s.seenAt > 0 ? s.seenAt : sink.options.now),
                "recipients": .text(s.recipients.joined(separator: ",")),
            ])
            for x in s.responses {
                try sink.writer.insert("sos_responses", ["sosId": .text(s.id), "responderKey": .text(x.key), "name": .text(x.name), "kind": .int(x.kind), "at": .int(x.at)])
            }
        }
    }
}

extension RoomSink {
    /// Vorhandene Datei [url] als [relative] (unter files/) mitgeben – kopiert, nicht gelesen (auf demselben Volume ein Klon).
    func copy(_ url: URL, to relative: String) throws {
        let target = root.appendingPathComponent(relative)
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: target)
        try FileManager.default.copyItem(at: url, to: target)
        note(relative, AccountBackup.fileSize(target))
    }
}
