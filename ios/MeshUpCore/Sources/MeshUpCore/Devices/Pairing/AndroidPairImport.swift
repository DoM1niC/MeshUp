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
/// logischen Uhren des Abgleichs. Was bleibt, steht in ios/README.md („Eigene Geräte koppeln“). Backup und Umzug gehen denselben
/// Weg und nehmen den Rest dazu (Devices/Room/AndroidMoveImport.swift).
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
        var linkPreviews: Bool?
        var mapPreviews: Bool?
        var storyPrivacy: Int?
        var storyExcept: [String]?
        var storyOnly: [String]?
        var storyAllowSave: Bool?
        var storyMuted: [String]?
        /// Filter-Chips der Chatliste: Zahl je Chip und ausgeblendete (ChatFilterOrder).
        var chatFilterPositions: [String: Int64]?
        var chatFiltersHidden: [String]?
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

    /// Fehlt eine Tabelle oder Spalte (ältere Datenbank), ist das Ergebnis leer; ist die Datei beschädigt, merkt es sich [db].
    func rows(_ sql: String, _ params: [SQLiteDatabase.Value] = []) -> [SQLiteDatabase.Row] {
        (try? db.query(sql, params)) ?? []
    }

    /// Zustandsdatei des Feeds (files/feed-seen usw.).
    func stateFile(_ name: String) -> String? {
        (try? String(contentsOf: files.appendingPathComponent(name), encoding: .utf8))?.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// Wie viel eine Übernahme mitnimmt.
enum AndroidImportScope: Sendable {
    /// Zweitgerät: was CLEANUP der App übrig lässt und ein weiteres Gerät braucht.
    case pairing
    /// Backup oder Umzug: das ganze Konto.
    case account
}

/// Was übernommen wurde (für Log und Tests).
struct AndroidPairCounts: Sendable, Equatable {
    var contacts = 0
    var groups = 0
    var lists = 0
    var messages = 0
    var posts = 0
    var stickers = 0
    var networkChats = 0
    var stories = 0
    /// Nachrichten, mit denen hier nichts anzufangen war.
    var skipped = 0
}

extension Messenger {
    /// Übernimmt [source] in diesen (nicht gestarteten) Kern über dem Bereitstellungsordner. [pending] = PendingSettings;
    /// [now] = eigene Uhr (was bis dahin abgelaufen ist, etwa eine angepinnte Nachricht, kommt nicht mit).
    func importAndroidPair(_ source: AndroidPairSource, pending: AndroidPairSource.Pending, now: Int64 = Store.now()) async -> AndroidPairCounts {
        var counts = AndroidPairCounts()
        importAndroidDeviceLists(source)
        counts.contacts = importAndroidContacts(source)
        importAndroidProfile(source, pending.account)
        let chats = importAndroidChats(source, scope: .pairing, counts: &counts)
        counts.messages = await importAndroidMessages(source, chats: chats, now: now)
        importAndroidPins(source, chats: chats, now: now)
        importAndroidCalls(source, scope: .pairing)
        counts.stickers = importAndroidStickers(source)
        importAndroidChatLists(source, chats: chats)
        counts.posts = await importAndroidFeed(source, now: now)
        importAndroidClocks(source)
        try? store.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        return counts
    }

    /// Logische Uhren des Abgleichs – zuletzt: Was sonst eine Uhr gesetzt hat, darf die des alten Geräts nicht überdecken.
    func importAndroidClocks(_ source: AndroidPairSource) {
        for r in source.rows("SELECT item, at FROM own_clocks") {
            guard let item = r.text("item") else { continue }
            let at = r.int("at")
            if (store.ownClock(item) ?? Int64.min) < at { store.setOwnClocks([item], at: at) }
        }
    }

    // ---------------------------------------------------------------- Gerätelisten

    /// Geprüfte Listen (auch die eigene vor dem Koppeln – die neue kommt beim Übernehmen), Widerrufe, Push-Adressen der Geräte.
    func importAndroidDeviceLists(_ source: AndroidPairSource) {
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
    func importAndroidContacts(_ source: AndroidPairSource) -> Int {
        var nodes = [String: (nodes: [String], mailboxes: [MailboxHint])]()
        for r in source.rows("SELECT key, nodes, mailboxes FROM peer_nodes") {
            guard let key = r.text("key") else { continue }
            let list = (r.text("nodes") ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            nodes[key] = (list, AndroidJSON.mailboxHints(r.text("mailboxes")))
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
    func importAndroidProfile(_ source: AndroidPairSource, _ a: AndroidPairSource.AccountSettings) {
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
            (AccountSync.linkPreviews, flag(a.linkPreviews)),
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
        if a.chatFilterPositions != nil || a.chatFiltersHidden != nil {
            var chips = store.chatFilterSettings()
            for (key, position) in a.chatFilterPositions ?? [:] { chips = ChatFilterSync.decode(chips, ChatFilterSync.posKey(key), String(position)) ?? chips }
            for key in a.chatFiltersHidden ?? [] { chips = ChatFilterSync.decode(chips, ChatFilterSync.hiddenKey(key), "1") ?? chips }
            store.setChatFilterSettings(chips)
        }
    }

    // ---------------------------------------------------------------- Chats, Gruppen, Broadcast-Listen

    /// Unterhaltungen der App → Chat hier (Einzelchat = Schlüssel, Gruppe = ID, Broadcast-Liste = „bc-“ + ID). Anonyme Gruppen
    /// hat beim Koppeln CLEANUP schon entfernt; Netz-Chats und Communitys bleiben dann auf dem Hauptgerät (Backup und Umzug:
    /// AndroidNetworks.swift, AndroidAccountExtras.swift).
    func importAndroidChats(_ source: AndroidPairSource, scope: AndroidImportScope, counts: inout AndroidPairCounts) -> [String: AndroidChat] {
        var chats = [String: AndroidChat]()
        var members = [String: [SQLiteDatabase.Row]]()
        for r in source.rows("SELECT * FROM group_members ORDER BY rowid") {
            if let g = r.text("groupId") { members[g, default: []].append(r) }
        }
        for r in source.rows("SELECT * FROM conversations WHERE type IN (0, 1, 2) AND network IS NULL") {
            guard let id = r.text("id") else { continue }
            // Anonyme Gruppe: Hier spricht mein Pseudonym.
            let pseudonym = r.text("selfKey")
            if pseudonym != nil && (scope == .pairing || r.int("type") != 1) { continue }
            let chat: String
            let kind: AndroidChat.Kind
            switch r.int("type") {
            case 0:
                guard let key = r.text("peerKey"), key.isMeshKey, key != myKey, store.contact(key) != nil else { continue }
                chat = key
                kind = .direct
            case 1:
                guard GroupStateCodec.isValidGroupId(id) else { continue }
                importAndroidGroup(source, r, members: members[id] ?? [])
                chat = id
                kind = .group
                counts.groups += 1
            default:
                guard ChatListSync.validId(id) else { continue }
                chat = BroadcastRules.idPrefix + id
                kind = .list
                var recipients = [String]()
                for m in members[id] ?? [] {
                    guard let k = m.text("memberKey"), k.isMeshKey, k != myKey, !recipients.contains(k) else { continue }
                    if store.contact(k) == nil { _ = ensureContact(k, name: m.text("name") ?? "") }
                    recipients.append(k)
                }
                store.saveBroadcastList(BroadcastInfo(id: chat, name: r.text("title") ?? "", recipients: recipients, createdAt: r.int("createdAt")))
                counts.lists += 1
            }
            chats[id] = AndroidChat(id: chat, kind: kind, me: pseudonym ?? myKey)
            importAndroidSwitches(r, chat: chat, scope: scope)
        }
        return chats
    }

    /// Schalter eines Chats: angeheftet, archiviert, stumm, Nachrichtendauer, Favorit, gesperrt; bei Backup und Umzug auch der
    /// Entwurf und „als ungelesen markiert“.
    func importAndroidSwitches(_ r: SQLiteDatabase.Row, chat: String, scope: AndroidImportScope) {
        store.updateChatSettings(chat) { s in
            s.pinned = r.bool("pinned")
            s.archived = r.bool("archived") || r.bool("netArchived")
            s.mutedUntil = r.bool("muted") ? Int64.max / 2 : 0
            s.disappearingMs = r.int("disappearingMs")
            if scope == .account, let draft = r.text("draft") { s.draft = String(draft.prefix(Messenger.maxText)) }
        }
        if scope == .account, r.text("draft")?.isEmpty == false, let mentions = r.text("draftMentions")?.nilIfEmpty { store.setSetting(Messenger.draftMentions + chat, mentions) }
        if r.bool("favorite") || r.bool("netFavorite") { store.updateChatFlags(chat) { $0.favorite = true } }
        if r.bool("locked") { store.setChatLocked(chat, true) }
    }

    /// Gruppe samt Mitgliedern (Admins, Moderatoren), Sperren, Vertrauensdaten (GroupTrust der App, CBOR) und Bildern.
    func importAndroidGroup(_ source: AndroidPairSource, _ r: SQLiteDatabase.Row, members: [SQLiteDatabase.Row]) {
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
        if let me = r.text("selfKey") {
            g.selfKey = me
            // Ohne den Schlüssel des Pseudonyms bleibt nur der Verlauf: Senden und Austreten kann hier niemand mehr als dieses Mitglied.
            if store.pseudonym(me) == nil { g.active = false }
        }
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

    /// GroupTrust der App (kotlinx-CBOR, Felder mit Namen) → hier. Den signierten Stand einer Community (state) merkt sich iOS im
    /// selben Feld wie den einer Gruppe (adminState).
    static func androidGroupTrust(_ data: Data) -> GroupTrust? {
        guard let o = try? KotlinxObject(data: data, context: "GroupTrust") else { return nil }
        var t = GroupTrust(founder: try? o.bytes("founder"), nonce: try? o.bytes("nonce"))
        t.certs = ((try? o.list("certs")) ?? []).compactMap { c in (try? KotlinxObject(c, context: "certs")).flatMap { try? AdminCert($0) } }
        t.lastBy = try? o.string("lastBy")
        t.warned = ((try? o.stringList("warned")) ?? []).suffix(GroupTrust.maxWarned).map { $0 }
        t.lists = ((try? o.list("lists")) ?? []).compactMap { l in (try? KotlinxObject(l, context: "lists")).flatMap { try? SignedDeviceList($0) } }
        t.adminState = (try? o.bytes("adminState")) ?? (try? o.bytes("state"))
        t.admittedBy = try? o.string("admittedBy")
        t.admittedVersion = (try? o.int64("admittedVersion")).flatMap { $0 } ?? 0
        return t
    }

    // ---------------------------------------------------------------- Verlauf (Devices/Room/AndroidMessages.swift)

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
    func importAndroidPins(_ source: AndroidPairSource, chats: [String: AndroidChat], now: Int64) {
        for r in source.rows("SELECT * FROM pins WHERE until > ?", [.int(now)]) {
            guard let c = r.text("conversationId"), let chat = chats[c]?.id, let id = r.text("messageId"), store.message(id, chat: chat) != nil else { continue }
            store.setPinned(chat: chat, id: id, until: r.int("until"))
            // Reihenfolge und Ablösen der ältesten hängen daran (Chats/Messenger+Pins.swift).
            store.setPinEntry(chat: chat, id: id, pinnedAt: r.int("pinnedAt"), changedAt: r.int("changedAt"))
        }
    }

    /// Anrufliste (calls der App): beim Koppeln samt Eintrag im Chat, wie ein Anruf aus dem Abgleich; bei Backup und Umzug bringt
    /// der Verlauf seine Einträge selbst mit – vor ihm aufzurufen, damit er sie als Kachel zeigt.
    func importAndroidCalls(_ source: AndroidPairSource, scope: AndroidImportScope) {
        for r in source.rows("SELECT * FROM calls ORDER BY startedAt") {
            guard let id = r.text("id"), !id.isEmpty, id.count <= 64, let peer = r.text("peerKey"), peer.isMeshKey || NetIds.isExternal(peer),
                  let status = CallStatus(rawValue: Int(r.int("status"))) else { continue }
            let group = r.text("groupId")
            if let group {
                guard isGroupChat(group) || store.netChat(group) != nil else { continue }
            } else {
                guard peer.isMeshKey, peer != myKey, !isOwnDevice(peer), store.contact(peer) != nil else { continue }
            }
            let logged = store.logCall(CallLogEntry(id: id, peerKey: peer, outgoing: r.bool("outgoing"), startedAt: max(r.int("startedAt"), 1),
                                                    durationSec: max(0, min(Int(r.int("durationSec")), 86_400)), status: status, video: r.bool("video"),
                                                    groupId: group))
            if scope == .pairing { store.writeCallMessage(logged) }
        }
    }

    /// Eigene Sticker (Favoriten, zuletzt benutzt, Pakete) mit ihren Dateien aus files/stickers/.
    func importAndroidStickers(_ source: AndroidPairSource) -> Int {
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
    func importAndroidChatLists(_ source: AndroidPairSource, chats: [String: AndroidChat]) {
        for l in source.rows("SELECT * FROM chat_lists WHERE deleted = 0 ORDER BY position") {
            guard let id = l.text("id"), ChatListSync.validId(id) else { continue }
            let members = source.rows("SELECT conversationId FROM chat_list_members WHERE listId = ?", [.text(id)])
                .compactMap { $0.text("conversationId").flatMap { chats[$0]?.id } }
            store.saveChatList(ChatList(id: id, name: ChatListSync.cleanName(l.text("name") ?? ""), emoji: ChatListSync.cleanEmoji(l.text("emoji")) ?? "",
                                        color: ChatListSync.colorIndex(ChatListSync.cleanColor(l.text("color"))), position: Int(l.int("position")),
                                        chats: members.sorted()))
        }
    }

    // ---------------------------------------------------------------- Feed

    /// Feed (docs/feeds.md#mehrere-geräte): Personen, Beiträge (wie der Verfasser sie signiert hat – das Archiv trägt Fotos,
    /// Vorschau- und Linkbilder unverändert), Reaktionen und Stimmen an eigenen Beiträgen, gesehen bis, Regel fürs Folgen.
    func importAndroidFeed(_ source: AndroidPairSource, now: Int64) async -> Int {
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
