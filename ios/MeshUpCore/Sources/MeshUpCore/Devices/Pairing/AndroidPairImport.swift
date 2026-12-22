import Foundation

/// Kopplungsdatei eines Android-Hauptgeräts (devices/PairingArchive.kt der App) auf einem iPhone/iPad als Zweitgerät: die
/// bereinigte Room-Datenbank (`db/meshup.db`, CLEANUP der App schon angewandt), die Konto-Einstellungen (`account/settings.json`,
/// PendingSettings) und die Dateien unter `files/…` – übertragen auf das iOS-Schema.
///
/// Übernommen wird, was ein Zweitgerät braucht: Profil und die Konto-Einstellungen, die iOS kennt; Kontakte samt Nodes,
/// Postfächern, Profilen und Gerätelisten; Einzelchats, Gruppen (Stand, Mitglieder, Admins, Moderatoren, Sperren,
/// Vertrauensdaten, Bilder) und Broadcast-Listen samt Chat-Schaltern; der Verlauf (über den Weg des Lückenfüllers,
/// [Messenger.gapApply] – dieselbe Zeile, die das Hauptgerät hat, mit Reaktionen, Umfragen, Häkchen, Erwähnungen, Antworten,
/// Threads, Alben, Dateiangeboten); angepinnte Nachrichten, Anrufliste, eigene Sticker und Pakete, Chatlisten, Feed (wem ich
/// folge, wer mir folgt, Ausgeblendete, eigene Beiträge mit Kommentaren und Reaktionen, die neuesten der Zeitleiste) und die
/// logischen Uhren des Abgleichs. Was bleibt, steht in ios/README.md („Eigene Geräte koppeln“).
final class AndroidPairSource: @unchecked Sendable {
    /// Konto-Einstellungen der App (data.AccountSettings) – nur, was iOS liest; alles andere überliest es.
    struct AccountSettings: Decodable, Sendable {
        var name: String?
        var about: String?
        var avatarPath: String?
        var bannerPath: String?
        var profileVersion: Int64?
        var readReceipts: Bool?
        var typingIndicators: Bool?
        var profilePhotoVisibility: Int?
        var aboutVisibility: Int?
        var lastSeenVisibility: Int?
        var onlineVisibility: Int?
        var groupsAddPolicy: Int?
        var silenceUnknownCallers: Bool?
        var defaultDisappearingMs: Int64?
        var mapPreviews: Bool?
        var storyPrivacy: Int?
        var storyExcept: [String]?
        var storyOnly: [String]?
        var storyAllowSave: Bool?
        var storyMuted: [String]?
    }

    /// PendingSettings der App: Einstellungen, App-Ordner des Hauptgeräts, Namen der eigenen Geräte, Zeitpunkt des Schnappschusses.
    struct Pending: Decodable, Sendable {
        var account: AccountSettings
        var filesDir: String
        var names: [String: String]?
        var snapshotAt: Int64?
    }

    /// Höchste Version der Room-Datenbank, die dieser Import kennt (DB_VERSION der App, Stand des Vektors
    /// kotlin-pair-room.json): Eine neuere lehnt das neue Gerät ab wie die App (AccountBackup.checkManifest, NEWER_DATABASE).
    static let maxDbVersion = 59

    let db: SQLiteDatabase
    /// Ausgepackte Dateien (`files/…` des Archivs ohne das „files/“).
    let files: URL
    /// App-Ordner des Hauptgeräts – absolute Pfade in der Datenbank beginnen damit.
    let filesDir: String

    init(database: URL, files: URL, filesDir: String) throws {
        db = try SQLiteDatabase(path: database.path)
        self.files = files
        self.filesDir = filesDir.hasSuffix("/") ? String(filesDir.dropLast()) : filesDir
    }

    /// Eine Room-Datenbank der App (nicht etwa ein iOS-Schnappschuss unter falschem Namen)?
    var isRoom: Bool {
        rows("SELECT COUNT(*) AS n FROM sqlite_master WHERE type = 'table' AND name IN ('conversations', 'messages', 'contacts')").first?.int("n") == 3
    }

    /// Datei zu einem absoluten Pfad der App (nil = nicht im Archiv bzw. außerhalb des App-Ordners).
    func read(_ path: String?, limit: Int = 64 * 1024 * 1024) -> Data? {
        guard let path, path.hasPrefix(filesDir + "/") else { return nil }
        let relative = String(path.dropFirst(filesDir.count + 1))
        guard let url = try? AccountBackup.safeTarget(files, relative), AccountBackup.fileSize(url) <= Int64(limit) else { return nil }
        return try? Data(contentsOf: url)
    }

    func rows(_ sql: String, _ params: [SQLiteDatabase.Value] = []) -> [SQLiteDatabase.Row] {
        (try? db.query(sql, params)) ?? []
    }

    /// Zustandsdatei des Feeds (files/feed-seen usw.).
    func stateFile(_ name: String) -> String? {
        (try? String(contentsOf: files.appendingPathComponent(name), encoding: .utf8))?.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// Was übernommen wurde (für Log und Tests).
struct AndroidPairCounts: Sendable, Equatable {
    var contacts = 0
    var groups = 0
    var lists = 0
    var messages = 0
    var posts = 0
    var stickers = 0
}

extension Messenger {
    /// Übernimmt [source] in diesen (nicht gestarteten) Kern über dem Bereitstellungsordner. [pending] = PendingSettings;
    /// [now] = eigene Uhr (was bis dahin abgelaufen ist, etwa eine angepinnte Nachricht, kommt nicht mit).
    func importAndroidPair(_ source: AndroidPairSource, pending: AndroidPairSource.Pending, now: Int64 = Store.now()) async -> AndroidPairCounts {
        var counts = AndroidPairCounts()
        importAndroidDeviceLists(source)
        counts.contacts = importAndroidContacts(source)
        importAndroidProfile(source, pending.account)
        let chats = importAndroidChats(source, counts: &counts)
        counts.messages = await importAndroidMessages(source, chats: chats, now: now)
        importAndroidPins(source, chats: chats, now: now)
        importAndroidCalls(source)
        counts.stickers = importAndroidStickers(source)
        importAndroidChatLists(source, chats: chats)
        counts.posts = await importAndroidFeed(source, now: now)
        // Zuletzt: Was oben eine Uhr gesetzt hat, darf die des Hauptgeräts nicht überdecken.
        for r in source.rows("SELECT item, at FROM own_clocks") {
            guard let item = r.text("item") else { continue }
            let at = r.int("at")
            if (store.ownClock(item) ?? Int64.min) < at { store.setOwnClocks([item], at: at) }
        }
        try? store.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        return counts
    }

    // ---------------------------------------------------------------- Gerätelisten

    /// Geprüfte Listen (auch die eigene vor dem Koppeln – die neue kommt beim Übernehmen), Widerrufe, Push-Adressen der Geräte.
    private func importAndroidDeviceLists(_ source: AndroidPairSource) {
        var revoked = [String: [(key: String, was: Bool)]]()
        for r in source.rows("SELECT accountKey, deviceKey, wasDevice FROM revoked_devices") {
            guard let a = r.text("accountKey"), let d = r.text("deviceKey") else { continue }
            revoked[a, default: []].append((d, r.bool("wasDevice")))
        }
        for r in source.rows("SELECT accountKey, body, signature FROM device_lists") {
            guard let account = r.text("accountKey"), let body = r.blob("body"), let sig = r.blob("signature"),
                  case .success(let list) = DeviceListRules.check(account: account, body: body, sig: sig) else { continue }
            let gone = revoked[account] ?? []
            store.applyDeviceList(list, devices: list.devices, newlyRevoked: Set(list.revoked + gone.map(\.key)).subtracting([account]),
                                  wasDevice: Set(gone.filter(\.was).map(\.key)))
        }
        for r in source.rows("SELECT deviceKey, accountKey, endpoint FROM push_endpoints") {
            guard let device = r.text("deviceKey"), let account = r.text("accountKey"), let push = r.text("endpoint"), !push.isEmpty,
                  push.count <= 2048, store.deviceOwner(device) == account else { continue }
            store.updateDeviceHint(device, account: account) { $0.push = push }
        }
    }

    // ---------------------------------------------------------------- Kontakte

    /// Gespeicherte, blockierte, mit Einzelchat oder als Empfänger einer Broadcast-Liste – Gruppenmitglieder bleiben (wie in
    /// der App) bloß Mitglieder. Profil (Info, Bilder, Push-Adresse), Nodes und Postfächer kommen mit.
    private func importAndroidContacts(_ source: AndroidPairSource) -> Int {
        var nodes = [String: (nodes: [String], mailboxes: [MailboxHint])]()
        for r in source.rows("SELECT key, nodes, mailboxes FROM peer_nodes") {
            guard let key = r.text("key") else { continue }
            let list = (r.text("nodes") ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            nodes[key] = (list, AndroidImport.mailboxHints(r.text("mailboxes")))
        }
        let wanted = Set(source.rows("""
            SELECT peerKey AS k FROM conversations WHERE type = 0 AND peerKey IS NOT NULL
            UNION SELECT m.memberKey AS k FROM group_members m JOIN conversations c ON c.id = m.groupId WHERE c.type = 2
            """).compactMap { $0.text("k") })
        var count = 0
        for r in source.rows("SELECT * FROM contacts") {
            guard let key = r.text("key"), key.isMeshKey, key != myKey, !isOwnDevice(key) else { continue }
            guard r.bool("saved") || r.bool("blocked") || wanted.contains(key) else { continue }
            var c = Contact(key: key, name: String((r.text("name") ?? "").prefix(Messenger.maxName)), saved: r.bool("saved"), createdAt: r.int("createdAt"))
            c.alias = r.text("alias")
            c.blocked = r.bool("blocked")
            c.verified = r.bool("verified")
            c.lastSeen = r.int("lastSeen")
            c.profileVersion = r.int("profileVersion")
            c.profileSentVersion = r.int("profileSentVersion")
            if let n = nodes[key] {
                c.nodes = n.nodes
                c.mailboxes = n.mailboxes
            }
            store.upsert(c)
            if let about = r.text("about"), !about.isEmpty { store.setAbout(key, ProfileRules.about(about)) }
            if let avatar = source.read(r.text("avatarPath"), limit: 1 << 20) { store.setAvatar(key, avatar) }
            if let banner = source.read(r.text("bannerPath"), limit: 2 << 20) { store.setBanner(key, banner) }
            if let push = r.text("pushEndpoint"), !push.isEmpty, push.count <= 2048 { store.setPushEndpoint(key, push) }
            count += 1
        }
        // Nodes und Postfächer der Geräte von Kontakten (Zweitgeräte schreiben direkt).
        for (key, n) in nodes where store.contact(key) == nil {
            guard let owner = store.deviceOwner(key) else { continue }
            store.updateDeviceHint(key, account: owner) {
                $0.nodes = n.nodes
                $0.mailboxes = n.mailboxes
            }
        }
        return count
    }

    // ---------------------------------------------------------------- Profil und Konto-Einstellungen

    /// Eigenes Profil und die Konto-Einstellungen, die iOS hat (über die Namen des Abgleichs, AccountSync). Pfade der Bilder
    /// beginnen mit dem App-Ordner des Hauptgeräts.
    private func importAndroidProfile(_ source: AndroidPairSource, _ a: AndroidPairSource.AccountSettings) {
        let name = String((a.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        if !name.isEmpty { store.setSetting("profile.name", name) }
        store.setSetting("profile.about", ProfileRules.about((a.about ?? "").trimmingCharacters(in: .whitespacesAndNewlines)).nilIfEmpty)
        if let avatar = source.read(a.avatarPath, limit: 1 << 20) { store.setAvatar(myKey, avatar) }
        if let banner = source.read(a.bannerPath, limit: 2 << 20) { store.setBanner(myKey, banner) }
        if let v = a.profileVersion, v > 0 { store.setSetting("profile.version", String(v)) }
        func flag(_ v: Bool?) -> String? { v.map { $0 ? "1" : "0" } }
        let values: [(String, String?)] = [
            (AccountSync.readReceipts, flag(a.readReceipts)),
            (AccountSync.typing, flag(a.typingIndicators)),
            (AccountSync.photoVisibility, a.profilePhotoVisibility.map(String.init)),
            (AccountSync.aboutVisibility, a.aboutVisibility.map(String.init)),
            (AccountSync.lastSeenVisibility, a.lastSeenVisibility.map(String.init)),
            (AccountSync.onlineVisibility, a.onlineVisibility.map(String.init)),
            (AccountSync.groupsAdd, a.groupsAddPolicy.map(String.init)),
            (AccountSync.silenceUnknown, flag(a.silenceUnknownCallers)),
            (AccountSync.defaultTimer, a.defaultDisappearingMs.map { String($0) }),
            (AccountSync.mapPreviews, flag(a.mapPreviews)),
            (AccountSync.storyPrivacy, a.storyPrivacy.map(String.init)),
            (AccountSync.storyExcept, a.storyExcept.map { $0.sorted().joined(separator: ",") }),
            (AccountSync.storyOnly, a.storyOnly.map { $0.sorted().joined(separator: ",") }),
            (AccountSync.storyAllowSave, flag(a.storyAllowSave)),
        ]
        for (key, value) in values {
            if let value { _ = AccountSync.decode(store, key, value) }
        }
        for author in (a.storyMuted ?? []).prefix(AccountSync.maxEntries) {
            _ = AccountSync.decode(store, AccountSync.storyMutedPrefix + author, "1")
        }
    }

    // ---------------------------------------------------------------- Chats, Gruppen, Broadcast-Listen

    /// Unterhaltungen der App → Chat-ID hier (Einzelchat = Schlüssel, Gruppe = ID, Broadcast-Liste = „bc-“ + ID). Anonyme Gruppen
    /// hat CLEANUP schon entfernt; Netz-Chats und Communitys bleiben auf dem Hauptgerät.
    private func importAndroidChats(_ source: AndroidPairSource, counts: inout AndroidPairCounts) -> [String: String] {
        var chats = [String: String]()
        var members = [String: [SQLiteDatabase.Row]]()
        for r in source.rows("SELECT * FROM group_members ORDER BY rowid") {
            if let g = r.text("groupId") { members[g, default: []].append(r) }
        }
        let locked = Set(source.rows("SELECT id FROM conversations WHERE locked = 1").compactMap { $0.text("id") })
        for r in source.rows("SELECT * FROM conversations WHERE selfKey IS NULL AND type IN (0, 1, 2)") {
            guard let id = r.text("id") else { continue }
            let chat: String
            switch r.int("type") {
            case 0:
                guard let key = r.text("peerKey"), key.isMeshKey, key != myKey, store.contact(key) != nil else { continue }
                chat = key
            case 1:
                guard GroupStateCodec.isValidGroupId(id) else { continue }
                importAndroidGroup(source, r, members: members[id] ?? [])
                chat = id
                counts.groups += 1
            default:
                guard ChatListSync.validId(id) else { continue }
                chat = BroadcastRules.idPrefix + id
                var recipients = [String]()
                for m in members[id] ?? [] {
                    guard let k = m.text("memberKey"), k.isMeshKey, k != myKey, !recipients.contains(k) else { continue }
                    if store.contact(k) == nil { _ = ensureContact(k, name: m.text("name") ?? "") }
                    recipients.append(k)
                }
                store.saveBroadcastList(BroadcastInfo(id: chat, name: r.text("title") ?? "", recipients: recipients, createdAt: r.int("createdAt")))
                counts.lists += 1
            }
            chats[id] = chat
            store.updateChatSettings(chat) { s in
                s.pinned = r.bool("pinned")
                s.archived = r.bool("archived")
                s.mutedUntil = r.bool("muted") ? Int64.max / 2 : 0
                s.disappearingMs = r.int("disappearingMs")
            }
            if r.bool("favorite") { store.updateChatFlags(chat) { $0.favorite = true } }
            if locked.contains(id) { store.setChatLocked(chat, true) }
        }
        return chats
    }

    /// Gruppe samt Mitgliedern (Admins, Moderatoren), Sperren, Vertrauensdaten (GroupTrust der App, CBOR) und Bildern.
    private func importAndroidGroup(_ source: AndroidPairSource, _ r: SQLiteDatabase.Row, members: [SQLiteDatabase.Row]) {
        guard let id = r.text("id") else { return }
        var g = GroupInfo(id: id, name: r.text("title") ?? "", version: r.int("groupVersion"), active: r.bool("active"), createdAt: r.int("createdAt"))
        g.peerKey = r.text("peerKey")
        g.inviteSecret = r.text("inviteSecret")
        g.avatarHash = r.text("avatarHash").flatMap { Data(hex: $0) }
        g.bannerHash = r.text("bannerHash").flatMap { Data(hex: $0) }
        g.pinAdminsOnly = r.bool("pinAdminsOnly")
        g.description = r.text("description")
        g.announce = r.bool("announce")
        g.communityId = r.text("parentId")
        g.callsOff = r.bool("callsOff")
        let list = members.compactMap { m -> GroupMemberInfo? in
            guard let key = m.text("memberKey"), key.isMeshKey else { return nil }
            return GroupMemberInfo(key: key, name: m.text("name") ?? "", admin: m.bool("admin"), anonymous: m.bool("anonymous"), moderator: m.bool("moderator"))
        }
        let bans = source.rows("SELECT memberKey, name FROM group_bans WHERE groupId = ? ORDER BY rowid", [.text(id)]).compactMap { b -> GroupMemberInfo? in
            guard let key = b.text("memberKey"), key.isMeshKey else { return nil }
            return GroupMemberInfo(key: key, name: b.text("name") ?? "")
        }
        store.saveGroup(g, members: list, bans: bans)
        if let avatar = source.read(r.text("avatarPath"), limit: 1 << 20) { store.setGroupAvatar(id, avatar) }
        if let banner = source.read(r.text("bannerPath"), limit: 2 << 20) { store.setGroupBanner(id, banner) }
        if let data = source.rows("SELECT data FROM group_trust WHERE groupId = ?", [.text(id)]).first?.blob("data"),
           let trust = Messenger.androidGroupTrust(data) {
            store.saveGroupTrust(id, trust)
        }
    }

    /// GroupTrust der App (kotlinx-CBOR, Felder mit Namen) → hier. Gerätelisten und der Community-Stand bleiben weg (iOS merkt
    /// sie sich nicht).
    static func androidGroupTrust(_ data: Data) -> GroupTrust? {
        guard let o = try? KotlinxObject(data: data, context: "GroupTrust") else { return nil }
        var t = GroupTrust(founder: try? o.bytes("founder"), nonce: try? o.bytes("nonce"))
        t.certs = ((try? o.list("certs")) ?? []).compactMap { c in (try? KotlinxObject(c, context: "certs")).flatMap { try? AdminCert($0) } }
        t.lastBy = try? o.string("lastBy")
        t.warned = ((try? o.stringList("warned")) ?? []).suffix(GroupTrust.maxWarned).map { $0 }
        t.adminState = try? o.bytes("adminState")
        t.admittedBy = try? o.string("admittedBy")
        t.admittedVersion = (try? o.int64("admittedVersion")).flatMap { $0 } ?? 0
        return t
    }

    // ---------------------------------------------------------------- Verlauf

    /// Nachrichten der Einzelchats und Gruppen als Lieferung des Lückenfüllers (OwnGapStore.item der App) – je Zeile genau die
    /// Nachricht des Hauptgeräts. Danach: Sprachnachrichten ohne Ton und Fotos nur als Vorschau merken (Nachladen), Kopien von
    /// Rundnachrichten mit ihrer Liste verbinden.
    private func importAndroidMessages(_ source: AndroidPairSource, chats: [String: String], now: Int64) async -> Int {
        var files = [String: SQLiteDatabase.Row]()
        for r in source.rows("SELECT * FROM files") { if let id = r.text("fileId") { files[id] = r } }
        var reactions = [String: [GapReaction]]()
        for r in source.rows("SELECT messageId, reactorKey, emoji, at FROM reactions ORDER BY at") {
            guard let id = r.text("messageId"), let from = r.text("reactorKey"), let emoji = r.text("emoji") else { continue }
            reactions[id, default: []].append(GapReaction(reactor: from, emoji: emoji, at: r.int("at")))
        }
        var receipts = [String: [GapReceipt]]()
        for r in source.rows("SELECT * FROM receipts") {
            guard let id = r.text("messageId"), let to = r.text("recipientKey") else { continue }
            receipts[id, default: []].append(GapReceipt(recipient: to, sent: r.int("sentAt"), delivered: r.int("deliveredAt"), read: r.int("readAt"),
                                                        opened: r.int("openedAt")))
        }
        let rows = source.rows("""
            SELECT *, CAST(latitude AS TEXT) AS lat_text, CAST(longitude AS TEXT) AS lon_text, CAST(accuracy AS TEXT) AS acc_text
            FROM messages ORDER BY timestamp, rowid
            """)
        var masters = [String: String]()
        for r in rows {
            guard let c = r.text("conversationId"), let chat = chats[c], BroadcastRules.isListId(chat), let id = r.text("id") else { continue }
            masters[id] = String(chat.dropFirst(BroadcastRules.idPrefix.count))
        }
        var items = [GapItem]()
        var missing = [(chat: String, id: String, kind: Int)]()
        var voiceless = [(chat: String, id: String, durationMs: Int, waveform: Data)]()
        var copies = [(chat: String, id: String, master: String, list: String)]()
        for r in rows {
            guard let conversation = r.text("conversationId"), let chat = chats[conversation], !BroadcastRules.isListId(chat),
                  let id = r.text("id"), let sender = r.text("senderKey") else { continue }
            let kind = Int(r.int("kind"))
            if kind == GapRules.Kind.system || kind == GapRules.Kind.call { continue }
            let deleted = r.bool("deleted")
            let viewOnce = r.bool("viewOnce")
            let content = !deleted && !viewOnce
            let fileId = r.text("fileId")
            let mediaPath = r.text("mediaPath")
            var item = GapItem(id: id, chat: chat, sender: r.bool("outgoing") ? myKey : sender, outgoing: r.bool("outgoing"), kind: kind,
                               timestamp: r.int("timestamp"), sentAt: r.int("sentAt"))
            item.text = deleted ? nil : r.text("text")
            if content, !(kind == GapRules.Kind.voice && fileId != nil) { item.media = source.read(mediaPath) }
            item.preview = item.media != nil && (mediaPath?.hasSuffix(Messenger.androidPreviewSuffix) ?? false)
            item.mediaWidth = Int(r.int("mediaWidth"))
            item.mediaHeight = Int(r.int("mediaHeight"))
            item.mediaDuration = Int(r.int("mediaDuration"))
            item.waveform = content ? r.blob("waveform") : nil
            item.played = r.bool("played")
            if content, let fileId, let f = files[fileId], let offer = Messenger.androidFileOffer(f, message: r) { item.file = offer }
            item.replyTo = r.text("replyToId")
            item.status = Int(r.int("status"))
            item.read = r.bool("read")
            item.deleted = deleted
            item.forwarded = r.bool("forwarded")
            if !deleted {
                item.linkUrl = r.text("linkUrl")
                item.linkTitle = r.text("linkTitle")
                item.linkDescription = r.text("linkDescription")
                item.linkImage = source.read(r.text("linkImagePath"), limit: Messenger.gapMaxLinkImage)
            }
            item.latitude = r.text("lat_text").flatMap(Double.init)
            item.longitude = r.text("lon_text").flatMap(Double.init)
            item.accuracy = r.text("acc_text").flatMap(Float.init) ?? 0
            item.liveUntil = r.int("liveUntil")
            item.locationUpdatedAt = r.int("locationUpdatedAt")
            item.expiresAt = r.int("expiresAt")
            item.editedAt = r.int("editedAt")
            item.storyId = r.text("storyId")
            item.albumId = r.text("albumId")
            item.albumIndex = Int(r.int("albumIndex"))
            item.viewOnce = viewOnce
            item.viewedAt = r.int("viewedAt")
            item.radio = r.bool("radio")
            item.requestState = Int(r.int("requestState"))
            item.requestUntil = r.int("requestUntil")
            if content, kind == GapRules.Kind.poll, let p = source.rows("SELECT * FROM polls WHERE messageId = ?", [.text(id)]).first {
                let votes = source.rows("SELECT voterKey, choices, at FROM poll_votes WHERE messageId = ?", [.text(id)]).compactMap { v -> GapVote? in
                    guard let voter = v.text("voterKey") else { return nil }
                    return GapVote(voter: voter, choices: v.text("choices") ?? "", at: v.int("at"))
                }
                item.poll = GapPoll(options: p.text("options") ?? "[]", multiple: p.bool("multiple"), endsAt: p.int("endsAt"), closedAt: p.int("closedAt"),
                                    votes: votes)
            }
            if content { item.reactions = reactions[id] ?? [] }
            if item.outgoing { item.receipts = receipts[id] ?? [] }
            if !deleted, let raw = r.text("mentions"), let data = raw.data(using: .utf8) {
                item.mentions = (try? JSONDecoder().decode([Mention].self, from: data)) ?? []
            }
            item.sticker = content ? r.text("sticker") : nil
            item.thread = r.text("threadRootId")
            item.replyFallback = r.bool("replyFallback")
            items.append(item)
            if content && fileId == nil {
                if kind == GapRules.Kind.image && item.preview { missing.append((chat, id, kind)) }
                if kind == GapRules.Kind.voice && item.media == nil {
                    missing.append((chat, id, kind))
                    voiceless.append((chat, id, item.mediaDuration, item.waveform ?? Data()))
                }
            }
            if item.outgoing, !GapItems.isGroup(chat), let master = r.text("broadcastId"), master != id, let list = masters[master] {
                copies.append((chat, id, master, list))
            }
        }
        var inserted = 0
        for batch in stride(from: 0, to: items.count, by: 100).map({ Array(items[$0..<min($0 + 100, items.count)]) }) {
            _ = await gapApply(batch, from: "pairing")
            inserted += batch.filter { store.message($0.id, chat: $0.chat) != nil }.count
        }
        for v in voiceless where store.message(v.id, chat: v.chat) != nil {
            // Ton fehlt (mit „Vorschaubildern“ gekoppelt): als Sprachnachricht ohne Ton – Nachladen holt ihn.
            var media = store.media(chat: v.chat, id: v.id) ?? MessageMedia()
            media.voice = MessageMedia.Voice(durationMs: v.durationMs, waveform: v.waveform)
            store.setMedia(chat: v.chat, id: v.id, media)
        }
        for m in missing where store.message(m.id, chat: m.chat) != nil { store.notePairMissing(chat: m.chat, id: m.id, kind: m.kind, at: now) }
        for c in copies {
            guard let copy = store.message(c.id, chat: c.chat) else { continue }
            linkBroadcastCopy(copy, OwnPayload.BroadcastRef(list: c.list, master: c.master))
        }
        return inserted
    }

    /// Endung der Foto-Vorschauen in der Kopplungsdatei der App (PairingArchive.PREVIEW_SUFFIX).
    static let androidPreviewSuffix = "_preview.jpg"

    /// Manifest einer P2P-Datei der App (OwnGapStore.fileOffer) – ohne die Blöcke; das Vorschaubild kommt mit dem Medium.
    static func androidFileOffer(_ f: SQLiteDatabase.Row, message m: SQLiteDatabase.Row?) -> FileOffer? {
        guard let id = f.text("fileId").flatMap({ Data(hex: $0) }), let key = f.blob("key") else { return nil }
        return FileOffer(fileId: id, name: f.text("name") ?? "", mime: f.text("mime") ?? "application/octet-stream", size: f.int("size"),
                         chunkSize: Int(f.int("chunkSize")), key: key, hashes: f.blob("hashes") ?? Data(),
                         width: Int(m?.int("mediaWidth") ?? 0), height: Int(m?.int("mediaHeight") ?? 0), durationMs: Int(m?.int("mediaDuration") ?? 0),
                         videoNote: m?.bool("videoNote") ?? false, gif: m?.bool("gif") ?? false)
    }

    /// Angepinnte Nachrichten (pins der App), solange sie gelten.
    private func importAndroidPins(_ source: AndroidPairSource, chats: [String: String], now: Int64) {
        for r in source.rows("SELECT messageId, conversationId, until FROM pins WHERE until > ?", [.int(now)]) {
            guard let c = r.text("conversationId"), let chat = chats[c], let id = r.text("messageId"), store.message(id, chat: chat) != nil else { continue }
            store.setPinned(chat: chat, id: id, until: r.int("until"))
        }
    }

    /// Anrufliste (calls der App) samt Eintrag im Chat, wie ein Anruf aus dem Abgleich.
    private func importAndroidCalls(_ source: AndroidPairSource) {
        for r in source.rows("SELECT * FROM calls ORDER BY startedAt") {
            guard let id = r.text("id"), !id.isEmpty, id.count <= 64, let peer = r.text("peerKey"), peer.isMeshKey,
                  let status = CallStatus(rawValue: Int(r.int("status"))) else { continue }
            let group = r.text("groupId")
            if let group {
                guard isGroupChat(group) else { continue }
            } else {
                guard peer != myKey, !isOwnDevice(peer), store.contact(peer) != nil else { continue }
            }
            let logged = store.logCall(CallLogEntry(id: id, peerKey: peer, outgoing: r.bool("outgoing"), startedAt: max(r.int("startedAt"), 1),
                                                    durationSec: max(0, min(Int(r.int("durationSec")), 86_400)), status: status, video: r.bool("video"),
                                                    groupId: group))
            store.writeCallMessage(logged)
        }
    }

    /// Eigene Sticker (Favoriten, zuletzt benutzt, Pakete) mit ihren Dateien aus files/stickers/.
    private func importAndroidStickers(_ source: AndroidPairSource) -> Int {
        let dir = source.files.appendingPathComponent("stickers", isDirectory: true)
        let names = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        var count = 0
        for r in source.rows("SELECT * FROM stickers") {
            guard let id = r.text("id"), id.range(of: #"^[0-9a-f]{64}$"#, options: .regularExpression) != nil,
                  let name = names.first(where: { $0 == id || $0.hasPrefix(id + ".") }),
                  let data = try? Data(contentsOf: dir.appendingPathComponent(name)), data.count <= LottieLimits.maxBytes else { continue }
            let mime = r.text("mime") ?? "image/webp"
            // Standbild eines Lottie-Stickers liegt daneben.
            let still = mime == StickerPacking.lottieMime ? try? Data(contentsOf: dir.appendingPathComponent("\(id)_still.webp")) : nil
            store.insertMySticker(id: id, mime: mime, data: data, emoji: r.text("emoji"), favorite: r.int("favoriteAt") > 0,
                                  at: r.int("addedAt") > 0 ? r.int("addedAt") : Store.now(),
                                  still: still.flatMap { $0.count <= Messenger.maxThumbnail && MediaSniffer.imageMime($0) != nil ? $0 : nil })
            if r.int("usedAt") > 0 { store.setMyStickerUsed(id, at: r.int("usedAt")) }
            count += 1
        }
        for p in source.rows("SELECT * FROM sticker_packs ORDER BY position, createdAt") {
            guard let id = p.text("id") else { continue }
            store.insertMyStickerPack(id: id, name: p.text("name") ?? "", publisher: p.text("publisher"), at: p.int("createdAt"))
            for i in source.rows("SELECT stickerId FROM sticker_pack_items WHERE packId = ? ORDER BY position", [.text(id)]) {
                if let s = i.text("stickerId"), store.mySticker(s) != nil { store.addToMyStickerPack(id, sticker: s, max: 10_000) }
            }
        }
        return count
    }

    /// Eigene Chatlisten (ohne gelöschte) mit den übernommenen Chats.
    private func importAndroidChatLists(_ source: AndroidPairSource, chats: [String: String]) {
        for l in source.rows("SELECT * FROM chat_lists WHERE deleted = 0 ORDER BY position") {
            guard let id = l.text("id"), ChatListSync.validId(id) else { continue }
            let members = source.rows("SELECT conversationId FROM chat_list_members WHERE listId = ?", [.text(id)])
                .compactMap { $0.text("conversationId").flatMap { chats[$0] } }
            store.saveChatList(ChatList(id: id, name: ChatListSync.cleanName(l.text("name") ?? ""), emoji: ChatListSync.cleanEmoji(l.text("emoji")) ?? "",
                                        color: ChatListSync.colorIndex(ChatListSync.cleanColor(l.text("color"))), position: Int(l.int("position")),
                                        chats: members.sorted()))
        }
    }

    // ---------------------------------------------------------------- Feed

    /// Feed (docs/feeds.md#mehrere-geräte): Personen, Beiträge (wie der Verfasser sie signiert hat – das Archiv trägt Fotos,
    /// Vorschau- und Linkbilder unverändert), Reaktionen und Stimmen an eigenen Beiträgen, gesehen bis, Regel fürs Folgen.
    private func importAndroidFeed(_ source: AndroidPairSource, now: Int64) async -> Int {
        var contactsRows = [String: SQLiteDatabase.Row]()
        for r in source.rows("SELECT key, name, avatarPath FROM contacts") { if let k = r.text("key") { contactsRows[k] = r } }
        for r in source.rows("SELECT * FROM feed_people") {
            guard let key = r.text("key"), FeedRules.validKey(key), key != myKey else { continue }
            var p = FeedPerson(key: key)
            p.following = FeedPerson.Following(rawValue: Int(r.int("following"))) ?? .none
            p.followingAt = r.int("followingAt")
            p.follower = r.bool("follower")
            p.followerAt = r.int("followerAt")
            p.muted = r.bool("muted")
            p.requestAt = r.int("requestAt")
            if store.contact(key) == nil, let c = contactsRows[key] {
                p.name = c.text("name")?.nilIfEmpty
                p.avatar = source.read(c.text("avatarPath"), limit: 64 * 1024)
            }
            store.saveFeedPerson(p)
        }
        var files = [String: SQLiteDatabase.Row]()
        for r in source.rows("SELECT * FROM files") { if let id = r.text("fileId") { files[id] = r } }
        var count = 0
        for r in source.rows("SELECT * FROM feed_posts ORDER BY at") {
            guard let author = r.text("authorKey"), FeedRules.validKey(author), let id = r.text("id"), FeedRules.validId(id) else { continue }
            let post = androidFeedPost(source, r, files: files)
            let valid: Bool
            if let boost = post.boost {
                valid = FeedAuth.verify(author: boost.author, auth: boost.auth, message: FeedAuth.message(of: boost))
            } else {
                valid = FeedAuth.verify(author: author, auth: post.auth, message: FeedAuth.message(author: author, of: post))
            }
            var row = FeedRow(author: author, id: id, at: r.int("at"), receivedAt: r.int("receivedAt"), post: post)
            row.text = post.boost?.text ?? post.text
            row.via = r.text("via")
            row.authorName = r.text("authorName")
            row.signed = valid
            row.pollClosedAt = r.int("pollClosedAt")
            row.pollCounts = Store.counts(r.text("pollCounts"))
            row.pollVoters = Int(r.int("pollVoters"))
            row.myVote = max(0, Int(r.int("myVote")))
            row.editedAt = r.int("editedAt")
            // Dateien hat sicher der Verfasser bzw. wer teilt; eigene das Hauptgerät (es lädt sie wie jede andere).
            let holder = author == myKey ? (post.boost?.author ?? author) : author
            if let file = post.boost?.file ?? post.file { row.file = await registerFeedVideo(file, postId: id, source: holder) }
            let images = (post.boost?.image ?? post.image) == nil ? 0 : 1 + (post.boost?.images ?? post.images).count
            if images > 0 { row.photoFiles = await registerFeedPhotos(post.boost?.photos ?? post.photos, images: images, postId: id, source: holder) }
            guard store.insertFeedPost(row) else { continue }
            count += 1
            let reactions = r.text("reactions").map(Messenger.androidFeedReactions) ?? []
            if r.int("likes") > 0 || r.int("replies") > 0 || !reactions.isEmpty {
                store.setFeedStats(author, id, likes: Int(r.int("likes")), replies: Int(r.int("replies")), reactions: reactions, at: r.int("statsAt"))
            }
            if r.bool("liked") { store.setFeedMyReaction(author, id, emoji: r.text("myReaction") ?? FeedRules.defaultReaction, at: r.int("likedAt")) }
            if r.int("myVote") > 0 { store.setFeedMyVote(author, id, mask: Int(r.int("myVote")), at: r.int("votedAt")) }
        }
        for r in source.rows("SELECT * FROM feed_likes") {
            guard let post = r.text("postId"), let liker = r.text("likerKey") else { continue }
            store.saveFeedLike(post, liker, liked: r.bool("liked"), at: r.int("at"), emoji: r.text("emoji") ?? FeedRules.defaultReaction)
        }
        for r in source.rows("SELECT * FROM feed_votes") {
            guard let post = r.text("postId"), let voter = r.text("voterKey") else { continue }
            store.saveFeedVote(post, voter, choice: Int(r.int("choice")), at: r.int("at"))
        }
        if let seen = source.stateFile("feed-seen").flatMap({ Int64($0) }) { store.setSetting("feed.seenAt", String(seen)) }
        if let policy = source.stateFile("feed-follow-policy").flatMap({ Int($0) }).flatMap(FeedFollowPolicy.init(rawValue:)) {
            store.setSetting("feed.policy", String(policy.rawValue))
        }
        return count
    }

    /// Beitrag wie der Umschlag des Verfassers (FeedRepository.payloadOf der App): Text, Foto bzw. Vorschaubild des Videos,
    /// weitere Fotos, Link samt Bild, Bezug (Kommentar, Antwort, Abbild), Umfrage, Erwähnungen, Signatur.
    private func androidFeedPost(_ source: AndroidPairSource, _ r: SQLiteDatabase.Row, files: [String: SQLiteDatabase.Row]) -> FeedPost {
        let id = r.text("id") ?? ""
        let sentAt = r.int("sentAt") > 0 ? r.int("sentAt") : r.int("at")
        let fileRow = r.text("fileId").flatMap { files[$0] }
        let media = source.read(r.text("mediaPath"))
        var file: FileOffer?
        if let fileRow {
            file = Messenger.androidFileOffer(fileRow, message: nil)
            file?.thumbnail = media
            file?.width = Int(r.int("width"))
            file?.height = Int(r.int("height"))
            file?.durationMs = Int(r.int("durationMs"))
        }
        let image = fileRow == nil ? media : nil
        let link = r.text("linkUrl").map { LinkPreview(url: $0, title: r.text("linkTitle"), description: r.text("linkDescription"), image: source.read(r.text("linkImagePath"))) }
        let images = (r.text("moreMedia") ?? "").split(separator: "\n").compactMap { line -> FeedImage? in
            let parts = line.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
            guard parts.count == 3, let bytes = source.read(parts[0]) else { return nil }
            return FeedImage(bytes: bytes, width: Int(parts[1]) ?? 0, height: Int(parts[2]) ?? 0)
        }
        let photos = (r.text("photoFiles") ?? "").split(separator: "\n").compactMap { files[String($0)] }.compactMap { Messenger.androidFileOffer($0, message: nil) }
        let options = (r.text("pollOptions") ?? "").split(separator: "\n").map(String.init).filter { !$0.isEmpty }
        let poll = options.isEmpty ? nil : FeedPoll(options: options, endsAt: r.int("pollEndsAt"), multi: r.bool("pollMulti"), closedAt: r.int("pollClosedAt"))
        let auth = FeedSignature.decode(r.blob("auth"))
        if let boostAuthor = r.text("boostAuthor"), let boostId = r.text("boostId") {
            var b = FeedBoost(author: boostAuthor, id: boostId, sentAt: sentAt > 0 ? sentAt : r.int("boostAt"))
            b.name = r.text("boostName") ?? ""
            b.text = r.text("text")
            b.image = image
            b.width = Int(r.int("width"))
            b.height = Int(r.int("height"))
            b.link = link
            b.images = images
            b.file = file
            b.auth = auth
            b.poll = poll
            b.photos = photos
            var p = FeedPost(id: id, sentAt: r.int("at"), text: r.text("comment"))
            p.boost = b
            return p
        }
        var p = FeedPost(id: id, sentAt: sentAt, text: r.text("text"))
        p.image = image
        p.width = Int(r.int("width"))
        p.height = Int(r.int("height"))
        p.link = link
        p.images = images
        p.file = file
        p.auth = auth
        p.poll = poll
        p.photos = photos
        if let a = r.text("replyAuthor"), let rid = r.text("replyId") { p.reply = FeedRef(author: a, id: rid) }
        if let a = r.text("quoteAuthor"), let qid = r.text("quoteId") { p.quote = FeedRef(author: a, id: qid) }
        if let raw = r.text("mentions"), let data = raw.data(using: .utf8) { p.mentions = (try? JSONDecoder().decode([Mention].self, from: data)) ?? [] }
        return p
    }

    /// Reaktionen je Emoji (Feeds.encodeReactions der App: je Zeile „Emoji=Anzahl“).
    static func androidFeedReactions(_ text: String) -> [FeedStats.Reaction] {
        text.split(separator: "\n").compactMap { line in
            guard let eq = line.lastIndex(of: "="), let n = Int(line[line.index(after: eq)...]), n > 0 else { return nil }
            return FeedStats.Reaction(emoji: String(line[..<eq]), count: n)
        }
    }
}
