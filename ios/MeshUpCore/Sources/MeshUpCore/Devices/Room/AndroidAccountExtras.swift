import Foundation

/// Was Backup und Umzug der App außer Chats, Kontakten, Netzen und Feed mitbringen: eigene Pseudonyme, MeshUp-Communitys, Status,
/// geplante Nachrichten und Beiträge, Einstellungen des Feeds, Hintergründe der Chats, Notrufe und der Stand der Zustellung.
/// Welche Tabelle der App wohin kommt bzw. warum nicht, steht in RoomCoverage.swift.
extension AndroidMoveImport {
    /// Schlüsselpaare der eigenen Pseudonyme (`keys/pseudonyms.json`): Liste aus {"key": Hex, "privateKey": Hex}.
    static let pseudonymEntry = "keys/pseudonyms.json"
    static let maxPseudonyms = 4096

    /// Nur Paare, die zusammenpassen; öffentlicher Schlüssel (Hex) → privater.
    static func pseudonyms(_ data: Data) -> [String: Data] {
        var out = [String: Data]()
        for o in AndroidJSON.objects(String(data: data, encoding: .utf8)).prefix(maxPseudonyms) {
            guard let key = o["key"] as? String, key.isMeshKey, let hex = o["privateKey"] as? String, let raw = Data(hex: hex), raw.count == 32,
                  let pair = try? KeyPair.fromPrivate(raw), pair.publicKey.hex == key else { continue }
            out[key] = raw
        }
        return out
    }
}

extension Messenger {
    // ---------------------------------------------------------------- Pseudonyme (anonyme Gruppen)

    /// Eigene Pseudonyme mit den Schlüsseln aus dem Archiv – hier wie sonst nur versiegelt gespeichert (Groups/Pseudonyms.swift).
    /// Der Keystore-Umschlag der App (sealedPrivateKey) gehört ihrem Gerät und ist hier wertlos.
    ///
    /// Zustellschlüssel: nur die der anderen eigenen Geräte (öffentlich). Den eigenen legt dieses iPhone neu an und gibt ihn
    /// bekannt (startPseudonymDevices) – der des alten Handys bleibt dessen Sache.
    func importAndroidPseudonyms(_ source: AndroidPairSource, keys: [String: Data]) throws {
        for r in source.rows("SELECT key, name, groupId, createdAt FROM identities") {
            guard let key = r.text("key"), let raw = keys[key], let group = r.text("groupId") else { continue }
            let pair = try KeyPair.fromPrivate(raw)
            store.insertPseudonym(PseudonymRecord(key: key, sealed: try PseudonymSeal.seal(pair, identity: identity),
                                                  name: String((r.text("name") ?? "").prefix(Messenger.maxName)), groupId: group, createdAt: r.int("createdAt")))
        }
        for r in source.rows("SELECT pseudonym, deliveryKey, deviceKey, addedAt FROM pseudonym_devices") {
            guard let pseudonym = r.text("pseudonym"), store.pseudonym(pseudonym) != nil, let delivery = r.text("deliveryKey"), delivery.isMeshKey,
                  let device = r.text("deviceKey"), device != myKey, isOwnDevice(device) else { continue }
            store.upsertPseudonymDevice(PseudonymDeviceRow(pseudonym: pseudonym, delivery: delivery, device: device, sealed: nil, addedAt: r.int("addedAt")))
        }
    }

    // ---------------------------------------------------------------- MeshUp-Communitys

    /// Communitys (Unterhaltungen der Art 4) samt Admins, Gruppen laut Stand, Bildern und Vertrauensdaten – damit nimmt dieses
    /// Gerät ihre signierten Stände an und kann sie als Admin fortschreiben – und Einladungen.
    func importAndroidCommunities(_ source: AndroidPairSource) {
        for r in source.rows("SELECT * FROM conversations WHERE type = 4 AND network IS NULL") {
            guard let id = r.text("id"), GroupStateCodec.isValidGroupId(id) else { continue }
            var c = CommunityInfo(id: id, name: r.text("title") ?? "", version: r.int("groupVersion"), createdAt: r.int("createdAt"))
            c.description = r.text("description")
            c.active = r.bool("active")
            c.archived = r.bool("archived")
            c.avatarHash = r.text("avatarHash").flatMap { Data(hex: $0) }
            c.admins = source.rows("SELECT memberKey, name FROM group_members WHERE groupId = ? AND admin = 1 ORDER BY rowid", [.text(id)]).compactMap { m in
                guard let key = m.text("memberKey"), key.isMeshKey else { return nil }
                return GroupMemberInfo(key: key, name: m.text("name") ?? "", admin: true)
            }
            let groups = source.rows("SELECT * FROM community_groups WHERE communityId = ? ORDER BY announcement DESC, position", [.text(id)])
            c.groups = groups.compactMap { g in
                guard let group = g.text("groupId"), GroupStateCodec.isValidGroupId(group) else { return nil }
                return CommunityGroupEntry(groupId: group, name: g.text("name") ?? "",
                                           admins: (g.text("admins") ?? "").split(separator: ",").map(String.init).filter(\.isMeshKey), members: Int(g.int("members")),
                                           announcement: g.bool("announcement"), position: Int(g.int("position")), thumbHash: g.text("avatarHash").flatMap { Data(hex: $0) })
            }
            store.saveCommunity(c)
            if let image = source.read(r.text("avatarPath"), limit: 1 << 20) { store.setCommunityAvatar(id, image) }
            for g in groups {
                if let group = g.text("groupId"), let thumb = source.read(g.text("avatarPath"), limit: 256 << 10) { store.setCommunityGroupThumb(id, group, thumb) }
            }
            if let data = source.rows("SELECT data FROM group_trust WHERE groupId = ?", [.text(id)]).first?.blob("data"), let trust = Messenger.androidGroupTrust(data) {
                store.saveCommunityTrust(id, trust)
            }
        }
        for r in source.rows("SELECT * FROM community_invites WHERE network IS NULL") {
            guard let id = r.text("id"), !id.isEmpty, let community = r.text("communityId"), GroupStateCodec.isValidGroupId(community),
                  let peer = r.text("peerKey"), peer.isMeshKey, let state = CommunityInviteInfo.State(rawValue: Int(r.int("state"))) else { continue }
            store.saveCommunityInvite(CommunityInviteInfo(id: id, communityId: community, outgoing: r.bool("outgoing"), peerKey: peer, peerName: r.text("peerName") ?? "",
                                                          name: r.text("name") ?? "", description: r.text("description"), members: Int(r.int("members")),
                                                          announcement: r.text("announcement"), secret: r.text("secret"), state: state, sentAt: r.int("sentAt"),
                                                          until: r.int("until"), updatedAt: r.int("updatedAt")),
                                      avatar: source.read(r.text("avatarPath"), limit: 1 << 20))
        }
    }

    // ---------------------------------------------------------------- Status

    /// Laufende Status, eigene wie empfangene, mit Aufrufen und Likes. Fotostatus ohne ihr Foto (Backup ohne Medien) bleiben weg:
    /// Nachladen lässt es sich nicht. Videos hängen als Datei daran und kommen mit den Dateien ([importAndroidFiles]) bzw. vom
    /// Verfasser.
    func importAndroidStories(_ source: AndroidPairSource, now: Int64) async -> Int {
        var count = 0
        for r in source.rows("SELECT *, CAST(textScale AS TEXT) AS scale_text FROM stories WHERE expiresAt > ? ORDER BY createdAt", [.int(now)]) {
            guard let id = r.text("id"), GapItems.validMessageId(id), let author = r.text("authorKey"), author.isMeshKey || NetIds.isExternal(author) else { continue }
            let kind = Int(r.int("kind"))
            var s = Story(id: id, author: author, kind: kind, createdAt: min(r.int("createdAt"), now), sentAt: r.int("sentAt"),
                          expiresAt: min(r.int("expiresAt"), now + StoryRules.ttlMs))
            s.text = r.text("text")
            s.background = Int(r.int("background"))
            s.font = NetStoryRules.font(Int(r.int("font")))
            s.textScale = r.text("scale_text").flatMap(Float.init) ?? 1
            s.width = Int(r.int("width"))
            s.height = Int(r.int("height"))
            s.durationMs = Int(r.int("durationMs"))
            s.noSave = r.bool("noSave")
            s.viewed = author == myKey || r.bool("viewed")
            if let url = r.text("linkUrl") {
                s.link = LinkPreview(url: url, title: r.text("linkTitle"), description: r.text("linkDescription"),
                                     image: source.read(r.text("linkImagePath"), limit: Messenger.gapMaxLinkImage))
            }
            if let raw = r.text("mentions") { s.mentions = Array(((try? JSONDecoder().decode([Mention].self, from: Data(raw.utf8))) ?? []).prefix(StoryRules.maxMentions)) }
            let image = source.read(r.text("mediaPath"), limit: StoryRules.maxReceivedImage)
            let netChat = r.text("netChatId").flatMap { store.netChat($0) }
            let foreignNet = r.text("network") != nil && author != myKey
            // Status eines Kontakts im Netz ohne seine Bridge hat niemanden mehr, der ihn löscht oder beantwortet.
            if foreignNet && netChat == nil { continue }
            switch kind {
            case StoryKind.text:
                guard s.text?.isEmpty == false else { continue }
            case StoryKind.image, StoryKind.video:
                // Große Fotos aus einem Netz haben wie Videos eine Datei, kleine Fotos nur das Bild.
                let row = r.text("fileId").flatMap { source.rows("SELECT * FROM files WHERE fileId = ?", [.text($0)]).first }
                guard var offer = row.flatMap({ Messenger.androidFileOffer($0, message: nil) }) else {
                    if kind == StoryKind.image, image != nil { break }
                    continue
                }
                offer.thumbnail = image.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
                offer.width = s.width
                offer.height = s.height
                offer.durationMs = s.durationMs
                var w = CBORWriter()
                offer.write(&w)
                guard await files.registerIncoming(offer, chat: foreignNet ? netChat?.id ?? author : author, messageId: StoryRules.envelopeTag(id), autoDownload: false,
                                                   verifyByKey: foreignNet) != nil, let file = try? StoryFile(encoded: w.data) else { continue }
                s.file = file
            default:
                continue
            }
            guard store.insertStory(s, image: image) else { continue }
            count += 1
            if foreignNet, let netChat, let event = r.text("netEventId") {
                store.setNetStory(NetStoryLink(storyId: id, bridge: netChat.bridge, chat: netChat.id, eventId: event, network: r.text("network") ?? netChat.network))
            }
            for v in source.rows("SELECT * FROM story_views WHERE storyId = ?", [.text(id)]) {
                guard let viewer = v.text("viewerKey"), viewer.isMeshKey || NetIds.isExternal(viewer) else { continue }
                store.upsertStoryView(id, StoryViewer(viewer: viewer, viewedAt: v.int("viewedAt"), liked: v.bool("liked"), likedAt: v.int("likedAt")))
            }
            for l in source.rows("SELECT * FROM story_net_links WHERE storyId = ?", [.text(id)]) {
                guard let chat = l.text("netChatId"), store.netChat(chat) != nil, let txn = l.text("txn") else { continue }
                store.addNetStorySend(NetStorySend(storyId: id, chat: chat, txn: txn, eventId: l.text("netEventId")))
            }
        }
        return count
    }

    // ---------------------------------------------------------------- Feed: Einstellungen, Entwurf

    /// `feed-settings` (je Zeile Name=Wert) und `feed-draft` der App. Welche Benachrichtigungen des Feeds kommen, stellt man auf
    /// jedem Gerät selbst ein.
    func importAndroidFeedState(_ source: AndroidPairSource) {
        var values = [String: String]()
        for line in (source.stateFile("feed-settings") ?? "").split(whereSeparator: \.isNewline) {
            guard let eq = line.firstIndex(of: "=") else { continue }
            values[line[..<eq].trimmingCharacters(in: .whitespaces)] = line[line.index(after: eq)...].trimmingCharacters(in: .whitespaces)
        }
        if let days = values["keepDays"].flatMap({ Int($0) }), FeedPrefs.keepChoices.contains(days) { store.setSetting("feed.keepDays", String(days)) }
        func flag(_ name: String, _ key: String) { if let v = values[name], v == "true" || v == "false" { store.setSetting(key, v == "true" ? "1" : "0") } }
        flag("autoplayVideos", "feed.autoplay")
        flag("hqPhotos", "feed.hq")
        flag("autoFollowContacts", "feed.autoFollow")
        if let draft = source.stateFile("feed-draft"), !draft.isEmpty { saveFeedDraft(draft) }
    }

    // ---------------------------------------------------------------- Geplantes

    /// Geplante Nachrichten mit Antwort, Thread, Erwähnungen und Medien. Fotos und Videos liegen bei der App als Original; hier
    /// bereitet sie die Oberfläche nach der Übernahme vor (Chats/RawMedia.swift).
    ///
    /// Aus einem Backup ([moved] = false) geht Überfälliges nicht von selbst hinaus: Das alte Handy hat es längst gesendet oder
    /// sendet es noch – es bleibt in der Liste stehen (ScheduledMessage.held).
    func importAndroidScheduled(_ source: AndroidPairSource, chats: [String: AndroidChat], to dir: URL, moved: Bool, now: Int64) throws {
        for r in source.rows("SELECT * FROM scheduled_messages ORDER BY createdAt") {
            guard let id = r.text("id"), Messenger.safeFolder(id), let c = r.text("conversationId"), let chat = chats[c], chat.kind != .list || r.text("media") == nil else { continue }
            var s = ScheduledMessage(id: id, chat: chat.id, text: String((r.text("text") ?? "").prefix(Messenger.maxText)), sendAt: r.int("sendAt"))
            s.replyTo = r.text("replyToId")
            s.thread = r.text("threadRootId")
            s.mentions = r.text("mentions").flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
            s.createdAt = r.int("createdAt")
            s.held = !moved && s.sendAt <= now
            if let json = r.text("media") {
                guard let media = try androidScheduledMedia(source, id: id, json, to: dir.appendingPathComponent("scheduled", isDirectory: true)) else { continue }
                s.media = media
            } else if s.text.isEmpty {
                continue
            }
            store.saveScheduled(s)
        }
    }

    /// Medien einer geplanten Nachricht; ihre Dateien wandern nach scheduled/<ID>/. Fehlt eine (Backup ohne Medien), bleibt der Teil
    /// weg; ohne einen einzigen gibt es nichts zu senden (nil).
    private func androidScheduledMedia(_ source: AndroidPairSource, id: String, _ json: String, to root: URL) throws -> ScheduledMedia? {
        guard let o = AndroidJSON.object(json) else { return nil }
        var media = ScheduledMedia(quality: (o["quality"] as? String ?? "medium").lowercased(), viewOnce: AndroidJSON.bool(o["viewOnce"]),
                                   attempts: AndroidJSON.int(o["attempts"]))
        for case let p as [String: Any] in (o["parts"] as? [Any] ?? []).prefix(ScheduledMedia.maxParts) {
            guard let file = p["file"] as? String, let size = try moveAndroidCopy(source, folder: id, file, to: root.appendingPathComponent(id, isDirectory: true)) else { continue }
            var part = ScheduledMedia.Part(file: file, kind: p["kind"] as? String ?? ScheduledMedia.file)
            guard [ScheduledMedia.image, ScheduledMedia.video, ScheduledMedia.file].contains(part.kind) else { continue }
            part.name = p["name"] as? String
            part.mime = p["mime"] as? String
            part.size = size
            part.caption = p["caption"] as? String
            part.mentions = (p["mentions"] as? String).flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
            part.gif = AndroidJSON.bool(p["gif"])
            part.raw = part.visual
            if part.kind == ScheduledMedia.video, let start = p["clipStartMs"], let end = p["clipEndMs"] {
                (part.clipStartMs, part.clipEndMs) = (AndroidJSON.int64(start), AndroidJSON.int64(end))
            }
            media.parts.append(part)
        }
        return media.parts.isEmpty ? nil : media
    }

    /// Geplante Beiträge des Feeds (feed_scheduled; ältere Versionen: Datei „feed-scheduled“, je Zeile ID, Zeit, Text in Base64).
    func importAndroidFeedScheduled(_ source: AndroidPairSource, to dir: URL, moved: Bool, now: Int64) throws {
        let root = dir.appendingPathComponent("feed-scheduled", isDirectory: true)
        for r in source.rows("SELECT * FROM feed_scheduled ORDER BY sendAt") {
            guard let id = r.text("id"), Messenger.safeFolder(id), store.feedScheduled(id) == nil else { continue }
            var post = FeedScheduledPost(id: id, sendAt: r.int("sendAt"), createdAt: r.int("createdAt"), text: r.text("text") ?? "",
                                         content: FeedSchedule.decode(r.text("content")), attempts: Int(r.int("attempts")))
            let to = root.appendingPathComponent(id, isDirectory: true)
            var images = [String]()
            for name in post.content.images.prefix(FeedRules.maxImages) where try moveAndroidCopy(source, folder: id, name, to: to) != nil { images.append(name) }
            post.content.images = images
            if let video = post.content.video, try moveAndroidCopy(source, folder: id, video, to: to) == nil { post.content.video = nil }
            // Nur ein Text, eine Umfrage oder was von den Medien da ist; sonst bleibt nichts zu posten.
            guard !post.text.isEmpty || post.content.hasMedia else { continue }
            post.content.raw = post.content.hasMedia
            if !moved && post.sendAt <= now { post.attempts = FeedSchedule.maxAttempts }
            try store.insertFeedScheduled(post)
        }
        let old = (try? String(contentsOf: source.files.appendingPathComponent("feed-scheduled"), encoding: .utf8)) ?? ""
        for line in old.split(whereSeparator: \.isNewline) {
            let parts = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 3, FeedRules.validId(parts[0]), store.feedScheduled(parts[0]) == nil, let at = Int64(parts[1]),
                  let text = Data(base64Encoded: parts[2]).flatMap({ String(data: $0, encoding: .utf8) }), !text.isEmpty else { continue }
            try store.insertFeedScheduled(FeedScheduledPost(id: parts[0], sendAt: at, createdAt: min(at, now), text: text, content: .init(),
                                                            attempts: !moved && at <= now ? FeedSchedule.maxAttempts : 0))
        }
    }

    /// Name, der gefahrlos als Ordner bzw. Datei taugt.
    static func safeFolder(_ name: String) -> Bool {
        !name.isEmpty && name.utf8.count <= 128 && !name.hasPrefix(".") && name.unicodeScalars.allSatisfy { $0.isASCII && (CharacterSet.alphanumerics.contains($0) || "-_.".unicodeScalars.contains($0)) }
    }

    /// Kopie files/scheduled/<folder>/<name> der App nach [to] verschieben; Größe, nil = nicht da.
    private func moveAndroidCopy(_ source: AndroidPairSource, folder: String, _ name: String, to: URL) throws -> Int64? {
        guard Messenger.safeFolder(name) else { return nil }
        let from = source.files.appendingPathComponent("scheduled", isDirectory: true).appendingPathComponent(folder, isDirectory: true).appendingPathComponent(name)
        guard FileManager.default.fileExists(atPath: from.path) else { return nil }
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        try FileManager.default.moveItem(at: from, to: to.appendingPathComponent(name))
        return AccountBackup.fileSize(to.appendingPathComponent(name))
    }

    // ---------------------------------------------------------------- Bilder eigener Emoji, Hintergründe

    /// Bilder eigener Emoji der Netze (files/emoji) in denselben Ordner hier.
    func importAndroidEmoji(_ source: AndroidPairSource, to dir: URL) throws {
        let from = source.files.appendingPathComponent("emoji", isDirectory: true)
        let names = ((try? FileManager.default.contentsOfDirectory(atPath: from.path)) ?? []).filter(CustomEmojis.isFile)
        guard !names.isEmpty else { return }
        let to = dir.appendingPathComponent("emoji", isDirectory: true)
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        for name in names { try FileManager.default.moveItem(at: from.appendingPathComponent(name), to: to.appendingPathComponent(name)) }
    }

    /// Hintergründe der Chats gehören hier der Oberfläche: Sie liegen bis zu ihrem ersten Start in [WallpaperHandover].
    func importAndroidWallpapers(_ source: AndroidPairSource, _ preferences: [String: DataStorePreferences.Value], chats: [String: AndroidChat], to dir: URL) throws {
        var list = [WallpaperHandover]()
        var images = [(name: String, data: Data)]()
        func add(chat: String?, path: String?, color: Int64?, pattern: Bool, dim: Int64) {
            var w = WallpaperHandover(chat: chat, color: color.map { UInt32(truncatingIfNeeded: $0) }, pattern: pattern, dim: Int(min(max(dim, 0), 100)))
            if let path {
                guard let data = source.read(path, limit: 8 << 20) else { return }
                let name = "\(images.count).jpg"
                images.append((name, data))
                w.image = name
            }
            if w.image != nil || w.color != nil || chat == nil && !pattern { list.append(w) }
        }
        var path: String?
        if case .string(let p)? = preferences["chat_wallpaper"], !p.isEmpty { path = p }
        var dim: Int64 = 30
        if case .int(let d)? = preferences["chat_wallpaper_dim"] { dim = Int64(d) }
        var pattern = true
        if case .bool(let b)? = preferences["chat_wallpaper_pattern"] { pattern = b }
        add(chat: nil, path: path, color: nil, pattern: pattern, dim: dim)
        for r in source.rows("SELECT * FROM chat_wallpapers") {
            guard let c = r.text("conversationId"), let chat = chats[c]?.id else { continue }
            var color: Int64?
            if case .int(let v)? = r.value("color") { color = v }
            add(chat: chat, path: r.text("image").map { source.filesDir + "/wallpaper/chats/" + $0 }, color: color, pattern: r.bool("pattern"), dim: r.int("dim"))
        }
        try WallpaperHandover.write(list, images: images, to: dir.appendingPathComponent(WallpaperHandover.directory, isDirectory: true))
    }

    // ---------------------------------------------------------------- Zustellung

    /// Eigene Umschläge, die noch unterwegs sind: Sie gehen so weiter, wie sie das alte Handy versiegelt hat – Byte für Byte, unter
    /// derselben ID. Neu verschlüsselt wird nichts (jeder Umschlag hat seinen eigenen flüchtigen Schlüssel, Ketten oder Zähler, die das
    /// alte Handy weiterdrehen könnte, gibt es nicht), und wer ihn schon hat, erkennt ihn an der ID. Fremde Umschläge, die das alte
    /// Handy nur weiterträgt, bleiben dort. Grabsteine kommen mit, damit Bekanntes nicht noch einmal ankommt.
    ///
    /// Eigene Nachrichten, die noch warteten und keinen Umschlag mehr haben, gelten als nicht gesendet.
    func importAndroidDelivery(_ source: AndroidPairSource, chats: [String: AndroidChat], now: Int64) throws {
        for r in source.rows("SELECT rowid AS seq FROM envelopes WHERE own = 1 AND expiresAt > ? ORDER BY storedAt", [.int(now)]) {
            guard let e = source.rows("SELECT * FROM envelopes WHERE rowid = ?", [.int(r.int("seq"))]).first, let id = e.text("id"), let data = e.blob("data"),
                  let recipient = e.text("deviceKey") ?? e.text("recipientKey"), recipient.isMeshKey, data.count <= Envelope.maxSize else { continue }
            try store.insert(StoredEnvelope(id: id, tag: e.text("tag") ?? "", ackHash: e.text("ackHash") ?? "", createdAt: e.int("createdAt"), expiresAt: e.int("expiresAt"),
                                            hops: Int(e.int("hops")), data: data, recipient: recipient, messageId: androidEnvelopeMessage(source, e.text("messageId"), chats: chats),
                                            storedAt: e.int("storedAt"), transmitted: e.bool("transmitted"), mailbox: Int(e.int("mailbox"))))
        }
        for r in source.rows("SELECT * FROM tombstones WHERE expiresAt > ?", [.int(now)]) {
            if let id = r.text("id") { store.insertTombstone(id: id, ackSecret: r.blob("ackSecret"), now: r.int("createdAt"), expiresAt: r.int("expiresAt")) }
        }
        try store.db.execute("""
            UPDATE messages SET status = ? WHERE outgoing = 1 AND status = ? AND kind != ? AND chat NOT LIKE 'x:%' AND chat NOT LIKE 'bc-%'
              AND NOT EXISTS (SELECT 1 FROM envelopes e WHERE e.message_id = messages.id OR e.message_id = messages.chat || '/' || messages.id)
            """, [.int(Int64(MessageStatus.failed.rawValue)), .int(Int64(MessageStatus.pending.rawValue)), .int(Int64(MessageKind.system.rawValue))])
        for r in source.rows("SELECT * FROM own_pending") {
            guard let id = r.text("messageId") else { continue }
            try store.db.execute("INSERT OR REPLACE INTO own_pending(message_id, kind, recipient, at, created_at) VALUES(?, ?, ?, ?, ?)",
                                 [.text(id), .int(r.int("kind")), .text(r.text("recipient") ?? ""), .int(r.int("at")), .int(r.int("createdAt"))])
        }
        // Im Auftrag eines anderen eigenen Geräts Versiegeltes: Dessen Häkchen findet nur so zurück.
        for r in source.rows("SELECT * FROM own_relays") {
            guard let id = r.text("envelopeId"), store.envelope(id) != nil, let origin = r.text("origin"), isOwnDevice(origin) else { continue }
            try store.db.execute("INSERT OR REPLACE INTO own_relays(envelope_id, recipient, message_id, origin, created_at) VALUES(?, ?, ?, ?, ?)",
                                 [.text(id), .text(r.text("recipientKey") ?? ""), .optionalText(r.text("messageId")), .text(origin), .int(r.int("createdAt"))])
        }
        for r in source.rows("SELECT id, at FROM call_deletions") {
            guard let id = r.text("id") else { continue }
            try store.db.execute("INSERT OR REPLACE INTO call_deletions(id, at) VALUES(?, ?)", [.text(id), .int(r.int("at"))])
        }
    }

    /// Zu welcher Nachricht ein Umschlag gehört: hier bei Gruppen mit dem Chat davor (groupEnvelopeTag); Bestätigungen, Status und Feed
    /// heißen auf beiden Seiten gleich.
    private func androidEnvelopeMessage(_ source: AndroidPairSource, _ id: String?, chats: [String: AndroidChat]) -> String? {
        guard let id else { return nil }
        if id == receiptTag || id == seenTag || id.hasPrefix("story:") || id.hasPrefix("feed:") || id.hasPrefix("feednote:") { return id }
        guard let c = source.rows("SELECT conversationId FROM messages WHERE id = ?", [.text(id)]).first?.text("conversationId"), let chat = chats[c],
              store.message(id, chat: chat.id) != nil else { return nil }
        return chat.kind == .group ? Messenger.groupEnvelopeTag(chat: chat.id, messageId: id) : id
    }

    // ---------------------------------------------------------------- Notrufe

    /// Notruf: eingeschaltet, Notfallkontakte, Nähe (SettingsRepository der App) – wer umzieht, soll sie nicht erst im Notfall vermissen.
    func importAndroidSosSettings(_ p: [String: DataStorePreferences.Value]) {
        typealias Key = RoomAccount.Key
        func flag(_ key: String, _ fallback: Bool) -> Bool { if case .bool(let b)? = p[key] { return b } else { return fallback } }
        var s = sosSettings()
        s.enabled = flag(Key.sosEnabled, s.enabled)
        s.receiveNearby = flag(Key.sosReceiveNearby, s.receiveNearby)
        s.relay = flag(Key.sosRelay, s.relay)
        s.nearbyDefault = flag(Key.sosNearbyDefault, s.nearbyDefault)
        if case .strings(let keys)? = p[Key.sosContacts] { s.contacts = keys.filter { store.contact($0) != nil }.sorted() }
        if s != sosSettings() { setSosSettings(s) }
    }

    /// Verlauf der Notrufe. Ein eigener, der dort noch läuft, endet hier: Dieses iPhone kennt weder Taste noch Standort dazu – das alte
    /// Handy beendet ihn selbst, solange es noch lebt. Empfangene gelten als gesehen, kein Alarm geht los.
    func importAndroidSos(_ source: AndroidPairSource, now: Int64) {
        for r in source.rows("""
            SELECT *, CAST(latitude AS TEXT) AS lat_text, CAST(longitude AS TEXT) AS lon_text, CAST(accuracy AS TEXT) AS acc_text FROM sos_alerts ORDER BY startedAt
            """) {
            guard let id = r.text("id"), !id.isEmpty, let sender = r.text("senderKey"), sender.isMeshKey else { continue }
            var s = SosRecord(id: id, senderKey: sender, name: r.text("name") ?? "", own: r.bool("own"), text: r.text("text"), startedAt: r.int("startedAt"),
                              receivedAt: r.int("receivedAt"), updatedAt: r.int("updatedAt"))
            s.seq = Int(r.int("seq"))
            s.latitude = r.text("lat_text").flatMap(Double.init)
            s.longitude = r.text("lon_text").flatMap(Double.init)
            s.accuracy = r.text("acc_text").flatMap(Float.init) ?? 0
            s.locatedAt = r.int("locatedAt")
            s.endedAt = r.int("endedAt") > 0 || !s.own ? r.int("endedAt") : now
            s.direct = r.bool("direct")
            s.nearby = r.bool("nearby")
            s.hops = Int(r.int("hops"))
            s.response = Int(r.int("response"))
            s.seenAt = r.int("seenAt") > 0 ? r.int("seenAt") : now
            s.recipients = (r.text("recipients") ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter(\.isMeshKey)
            s.responses = source.rows("SELECT * FROM sos_responses WHERE sosId = ? ORDER BY at", [.text(id)]).compactMap { x in
                x.text("responderKey").map { SosResponse(key: $0, name: x.text("name") ?? "", kind: Int(x.int("kind")), at: x.int("at")) }
            }
            store.upsertSos(s)
        }
    }
}
