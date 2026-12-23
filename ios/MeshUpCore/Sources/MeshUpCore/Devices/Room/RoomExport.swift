import CryptoKit
import Foundation
import ImageIO

/// Was [Messenger.roomExport] schreibt und wofür.
struct RoomExportOptions: Sendable {
    enum Purpose: Sendable, Equatable {
        /// Kopplungsdatei für ein Android-Zweitgerät (PairingArchive.export der App): bereinigt wie CLEANUP und feedCleanup,
        /// Dateien nach [PairContent] wie PairingArchive.mediaCopy.
        case pair(PairContent)
        /// Konto-Umzug auf ein Android-Handy (AccountBackup.export der App): alles, mit Medien nach Wahl.
        case move(media: Bool, videos: Bool)
    }

    var purpose: Purpose
    /// App-Ordner, mit dem die Pfade in der Datenbank beginnen (Manifest.filesDir) – das Zielgerät schreibt sie auf seinen um.
    var filesDir = RoomExport.filesDir
    /// Eigene Uhr: Abgelaufenes (selbstlöschende Nachrichten, Anheften) kommt nicht mit.
    var now = Store.now()
    /// Beim Umzug: was nur die Oberfläche kennt.
    var app = MoveAppContent()

    var pairing: Bool { if case .pair = purpose { return true } else { return false } }
}

/// Ergebnis: die Datenbank und die Dateien unter [filesRoot] (Pfade relativ, wie unter files/ im Archiv).
struct RoomExportResult: Sendable {
    var database: URL
    var filesRoot: URL
    var files: [String]
    /// Klartext-Byte aller Dateien samt Datenbank (Manifest.bytes).
    var bytes: Int64
    /// Geschriebene Zeilen je Tabelle.
    var rows: [String: Int]
    /// Nicht übertragbare Nachrichten (Hinweise im Verlauf, Abgelaufenes, Doppeltes).
    var skippedMessages: Int
    /// Eigenes Profil und Konto-Einstellungen (Bilder schon unter files/).
    var account: RoomAccount
    /// Noch zu versiegelnde P2P-Dateien ([RoomExport.export] erledigt sie außerhalb des Kerns).
    var seals: [RoomSeal]
    /// Umzug: Schlüssel der eigenen Pseudonyme – nur für keys/pseudonyms.json im verschlüsselten Archiv.
    var pseudonyms: [(key: String, privateKey: Data)] = []
    /// Umzug: weitere Einträge für den DataStore (Hintergrund aller Chats).
    var preferences: [(String, DataStorePreferences.Value)] = []
}

/// Eine fertige P2P-Datei, die als files/<ID>.bin mitgeht – versiegelt nach dem Export.
struct RoomSeal: Sendable {
    var plain: URL
    /// Pfad unter files/.
    var relative: String
    var fileId: Data
    var key: Data
    var size: Int64
    var chunkSize: Int
    var hashes: Data
}

/// Room-Datenbank der Android-App aus diesem iPhone (Gegenstück zu [AndroidPairSource]/[Messenger.importAndroidPair]):
/// Kontakte samt Nodes, Postfächern, Profilen und Gerätelisten, Einzelchats, Gruppen (Stand, Mitglieder, Admins, Moderatoren,
/// Sperren, Vertrauensdaten, Bilder), Broadcast-Listen, der Verlauf (je Nachricht wie die App sie beim Lückenfüller anlegt –
/// devices.GapItems.entity – mit Reaktionen, Umfragen, Häkchen, Erwähnungen, Antworten, Threads, Alben, Dateiangeboten),
/// Anheften, Anrufliste, eigene Sticker und Pakete, Chatlisten, Feed und die logischen Uhren des Abgleichs.
///
/// Beim Umzug dazu alles, was nur das Hauptgerät hat (RoomExport+Networks.swift, RoomExport+Extras.swift): anonyme Gruppen samt
/// Pseudonymen, verbundene Netze, MeshUp-Communitys, Status, Geplantes mit Medien, Hinweise im Verlauf, noch nicht geöffnete
/// Einmal-Medien, Hintergründe, Notrufe, Umschläge.
///
/// Beim Koppeln bleibt das auf dem Hauptgerät (Gruppen behalten den Bezug zu ihrer Community), dazu wie in der App: Entwürfe,
/// Sterne; ältere Beiträge anderer im Feed (die neuesten 100 bleiben). In beiden Fällen enden eigene Live-Standorte.
enum RoomExport {
    /// App-Ordner der App auf einem Android-Handy (Context.filesDir, Benutzer 0).
    static let filesDir = "/data/user/0/eu.threedns.meshup/files"
    static let databaseName = "meshup.db"
    /// Endung der Foto-Vorschauen (PairingArchive.PREVIEW_SUFFIX der App).
    static let previewSuffix = Messenger.androidPreviewSuffix
    /// So viele Beiträge anderer kommen beim Koppeln mit (FEED_TIMELINE_LIMIT der App).
    static let feedTimelineLimit = 100
    /// Höchstens so viele Byte Wellenform (WAVEFORM_MAX der App).
    static let waveformMax = 128

    /// Teil eines Dateinamens aus einer ID (MediaFiles.safe der App): nur Buchstaben, Ziffern und „-“, höchstens 80 Zeichen.
    static func safe(_ s: String) -> String {
        String(s.filter { ($0.isLetter || $0.isNumber || $0 == "-") && $0.isASCII }.prefix(80))
    }

    /// Prüfsumme eines Profilbilds wie MediaFiles.avatarHash der App (Hex der ersten 16 Byte von SHA-256).
    static func imageHash(_ data: Data) -> String { ProfileRules.hash(data).hex }

    /// Endung eines eigenen Stickers (StickerStore.extension der App).
    static func stickerExtension(_ mime: String) -> String {
        switch mime {
        case "application/x-lottie+json": return ".json"
        case "image/png": return ".png"
        case "image/jpeg": return ".jpg"
        case "image/gif": return ".gif"
        default: return ".webp"
        }
    }

    /// Bewegter Sticker? Lottie, animiertes WebP (Chunk „ANIM“) oder GIF – wie StickerStore der App am Kopf erkannt.
    static func animated(_ data: Data, mime: String) -> Bool {
        if mime == "application/x-lottie+json" { return true }
        let head = Data(data.prefix(64))
        if head.starts(with: Data("GIF8".utf8)) { return true }
        return head.starts(with: Data("RIFF".utf8)) && head.range(of: Data("ANIM".utf8)) != nil
    }

    /// Ein JSON-Wert für [json].
    enum JSONValue {
        case string(String)
        case int(Int)
        case bool(Bool)
        case strings([String])
        /// Schon fertiges JSON (verschachteltes Objekt).
        case raw(String)
    }

    /// JSON-Objekt mit Feldern in dieser Reihenfolge – wie kotlinx.serialization sie schreibt (Deklarationsreihenfolge).
    static func json(_ fields: [(String, JSONValue)]) -> String {
        func quoted(_ s: String) -> String {
            let data = (try? JSONSerialization.data(withJSONObject: [s], options: [.withoutEscapingSlashes])) ?? Data("[\"\"]".utf8)
            return String(String(decoding: data, as: UTF8.self).dropFirst().dropLast())
        }
        return "{" + fields.map { name, value in
            let v: String
            switch value {
            case .string(let s): v = quoted(s)
            case .int(let i): v = String(i)
            case .bool(let b): v = b ? "true" : "false"
            case .strings(let list): v = "[" + list.map(quoted).joined(separator: ",") + "]"
            case .raw(let json): v = json
            }
            return quoted(name) + ":" + v
        }.joined(separator: ",") + "}"
    }

    /// Erwähnungen wie Mentions.encode der App (null = keine).
    static func mentionsJSON(_ mentions: [Mention]) -> String? {
        mentions.isEmpty ? nil : "[" + mentions.map { json([("id", .string($0.id)), ("start", .int($0.start)), ("length", .int($0.length))]) }
            .joined(separator: ",") + "]"
    }

    /// Breite und Höhe eines Bilds (0, 0 = unbekannt).
    static func imageSize(_ data: Data) -> (Int, Int) {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let p = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] else { return (0, 0) }
        return ((p[kCGImagePropertyPixelWidth] as? Int) ?? 0, (p[kCGImagePropertyPixelHeight] as? Int) ?? 0)
    }

    /// GroupTrust wie die App (kotlinx-CBOR mit Feldnamen, Vorgabewerte weggelassen) – Gegenstück zu
    /// [Messenger.androidGroupTrust]. [community] = die Community selbst: Deren signierten Stand merkt sich die App in state, iOS wie
    /// bei einer Gruppe in adminState. [inCommunity] = Gruppe einer Community: Die App hält denselben Stand zusätzlich in state,
    /// ihr Nachweis für Beitrittsanfragen an die anderen Gruppen (CommunityRules.proofOf lässt dasselbe weg wie adminStateOf).
    static func androidGroupTrust(_ t: GroupTrust, community: Bool = false, inCommunity: Bool = false) -> Data {
        var w = CBORWriter()
        w.startMap()
        if let v = t.founder {
            w.text("founder")
            w.bytes(v)
        }
        if let v = t.nonce {
            w.text("nonce")
            w.bytes(v)
        }
        if !t.certs.isEmpty {
            w.text("certs")
            w.startArray()
            for c in t.certs { c.write(&w) }
            w.end()
        }
        if !t.lists.isEmpty {
            w.text("lists")
            w.startArray()
            for l in t.lists { l.write(&w) }
            w.end()
        }
        w.optionalText("lastBy", t.lastBy)
        if !t.warned.isEmpty {
            w.text("warned")
            w.textList(t.warned)
        }
        if let v = t.adminState {
            if community || inCommunity {
                w.text("state")
                w.bytes(v)
            }
            if !community {
                w.text("adminState")
                w.bytes(v)
            }
        }
        w.optionalText("admittedBy", t.admittedBy)
        if t.admittedVersion != 0 {
            w.text("admittedVersion")
            w.int(t.admittedVersion)
        }
        w.end()
        return w.data
    }

    /// Text des Anrufs im Verlauf wie ChatRepository.logCall der App (deutsche Texte aus values-de).
    static func callText(status: CallStatus, outgoing: Bool, video: Bool, group: Bool) -> String {
        if group {
            switch status {
            case .missed: return outgoing ? "Keine Antwort" : "Verpasster Gruppenanruf"
            case .declined: return "Gruppenanruf abgelehnt"
            case .failed: return "Anruf fehlgeschlagen"
            default: return "Gruppenanruf"
            }
        }
        switch status {
        case .missed: return outgoing ? "Keine Antwort" : (video ? "Verpasster Videoanruf" : "Verpasster Sprachanruf")
        case .declined: return outgoing ? "Abgelehnt" : (video ? "Videoanruf abgelehnt" : "Sprachanruf abgelehnt")
        case .failed: return "Anruf fehlgeschlagen"
        default: return video ? "Videoanruf" : "Sprachanruf"
        }
    }
}

/// Ablage während des Exports: Room-Datenbank und Dateien unter files/.
final class RoomSink {
    let writer: RoomWriter
    let root: URL
    let options: RoomExportOptions
    private(set) var files = [String]()
    private(set) var bytes: Int64 = 0
    private(set) var seals = [RoomSeal]()
    var skippedMessages = 0
    /// Schalter der Chats, einmal gelesen.
    var flags = [String: Store.ChatFlags]()
    var locked = Set<String>()

    init(writer: RoomWriter, root: URL, options: RoomExportOptions) {
        self.writer = writer
        self.root = root
        self.options = options
    }

    /// Fotos (und Vorschauen, Link- und Vorschaubilder, Paketdateien) unter media/: beim Koppeln immer, beim Umzug mit Medien.
    var mediaDir: Bool {
        if case .move(let media, _) = options.purpose { return media }
        return true
    }

    /// Fotos in voller Größe statt als Vorschau.
    var fullImages: Bool {
        switch options.purpose {
        case .pair(let content): return content == .full
        case .move(let media, _): return media
        }
    }

    /// Sprachnachrichten (voice/): mit voller Größe bzw. mit Medien.
    var voice: Bool { fullImages }

    /// Ganze P2P-Datei (files/<ID>.bin) mitgeben? Koppeln: nur Fotos in voller Größe; Umzug: mit Medien, Videos nach Wahl
    /// (eigene immer – sie sind die Quelle für andere).
    func p2p(mime: String, own: Bool) -> Bool {
        switch options.purpose {
        case .pair(let content): return content == .full && mime.hasPrefix("image/")
        case .move(let media, let videos): return media && (videos || own || !mime.hasPrefix("video/"))
        }
    }

    /// Absoluter Pfad der App zu [relative].
    func path(_ relative: String) -> String { options.filesDir + "/" + relative }

    /// Datei [relative] (unter files/) schreiben; liefert den Pfad, wie er in der Datenbank steht.
    @discardableResult
    func save(_ relative: String, _ data: Data) throws -> String {
        let url = root.appendingPathComponent(relative)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: url)
        note(relative, Int64(data.count))
        return path(relative)
    }

    func note(_ relative: String, _ size: Int64) {
        files.append(relative)
        bytes += size
    }

    func seal(_ job: RoomSeal) { seals.append(job) }

    /// Profil- bzw. Gruppenbild unter [dir] (avatars, banners) wie MediaFiles.saveAvatar: „<Besitzer>_<Prüfsumme>.jpg“.
    func image(_ dir: String, owner: String, _ data: Data?) throws -> (path: String, hash: String)? {
        guard let data, !data.isEmpty else { return nil }
        let hash = RoomExport.imageHash(data)
        return (try save("\(dir)/\(RoomExport.safe(owner))_\(hash.prefix(12)).jpg", data), hash)
    }
}

extension RoomExport {
    /// Room-Datenbank und Dateien des Kerns [messenger] nach [work]: die Zeilen im Kern ([Messenger.roomExport]), das Versiegeln
    /// der P2P-Dateien danach hier – große Dateien halten den Kern so nicht auf. Eine Datei, die sich nicht (mehr) passend
    /// versiegeln lässt, gilt in der Datenbank als nicht geladen.
    static func export(_ messenger: Messenger, into work: URL, options: RoomExportOptions) async throws -> RoomExportResult {
        var result = try await messenger.roomExport(into: work, options: options)
        try seal(&result)
        return result
    }

    /// Die P2P-Dateien von [result] versiegeln; was scheitert, setzt die Zeile in files auf „nicht geladen“ zurück.
    static func seal(_ result: inout RoomExportResult) throws {
        var failed = [RoomSeal]()
        for job in result.seals {
            try Task.checkCancellation()
            let target = result.filesRoot.appendingPathComponent(job.relative)
            if !sealFile(plain: job.plain, to: target, fileId: job.fileId, key: job.key, size: job.size, chunkSize: job.chunkSize, hashes: job.hashes) {
                failed.append(job)
            }
        }
        result.seals = []
        guard !failed.isEmpty else { return }
        let db = try SQLiteDatabase(path: result.database.path)
        for job in failed {
            try db.execute("UPDATE files SET have = X'', haveCount = 0, complete = 0, own = 0 WHERE fileId = ?", [.text(job.fileId.hex)])
            result.files.removeAll { $0 == job.relative }
            result.bytes -= job.size + Int64(FileCrypto.chunkCount(size: job.size, chunkSize: job.chunkSize) * FileCrypto.tagSize)
        }
    }
}

extension Messenger {
    /// Schreibt die Room-Datenbank ([RoomExport.databaseName]) und ihre Dateien (files/…) nach [work] – ohne die P2P-Dateien
    /// zu versiegeln (das tut [RoomExport.export]).
    func roomExport(into work: URL, options: RoomExportOptions) throws -> RoomExportResult {
        let fm = FileManager.default
        try fm.createDirectory(at: work, withIntermediateDirectories: true)
        let database = work.appendingPathComponent(RoomExport.databaseName)
        let root = work.appendingPathComponent("files", isDirectory: true)
        try? fm.removeItem(at: root)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        let writer = try RoomWriter(url: database)
        let sink = RoomSink(writer: writer, root: root, options: options)
        let faults = store.db.faults

        let account = try roomAccount(sink)
        try roomDeviceLists(sink)
        try roomContacts(sink)
        var pseudonyms = [(key: String, privateKey: Data)]()
        var preferences = [(String, DataStorePreferences.Value)]()
        if !options.pairing { pseudonyms = try roomPseudonyms(sink) }
        var chats = try roomChats(sink, pseudonyms: Set(pseudonyms.map(\.key)))
        if !options.pairing {
            try roomNetworks(sink, chats: &chats)
            try roomCommunities(sink)
            // Vor dem Verlauf: Er schreibt die Unterhaltungen mit ihrer letzten Nachricht.
            try roomScheduled(sink, chats: &chats)
        }
        try roomMessages(sink, chats: &chats)
        try roomCalls(sink, chats: chats)
        try roomStickers(sink)
        try roomChatLists(sink, chats: chats)
        try roomFeed(sink)
        if !options.pairing {
            try roomFeedScheduled(sink)
            try roomStories(sink)
            try roomEmoji(sink)
            preferences = try roomWallpapers(sink, chats: chats) + roomSosPreferences()
            try roomSos(sink)
            try roomDelivery(sink)
        }
        for r in (try? store.db.query("SELECT item, at FROM own_clocks")) ?? [] {
            guard let item = r.text("item") else { continue }
            try writer.insert("own_clocks", ["item": .text(item), "at": .int(r.int("at"))])
        }
        // Nach dem Umzug setzt sich dieses iPhone zurück: Was sich nicht lesen ließ, darf nicht still fehlen.
        if !options.pairing, store.db.faults != faults { throw store.db.fault ?? BackupError(.corrupt, "Datenbank nicht lesbar") }
        let rows = writer.written
        try writer.finish()
        return RoomExportResult(database: database, filesRoot: root, files: sink.files, bytes: sink.bytes + AccountBackup.fileSize(database),
                                rows: rows, skippedMessages: sink.skippedMessages, account: account, seals: sink.seals, pseudonyms: pseudonyms, preferences: preferences)
    }

    // ---------------------------------------------------------------- Gerätelisten

    /// Geprüfte Listen, wirksame Geräte, Widerrufe, wem welche eigene Liste ging, Push-Adressen und Nodes der Geräte.
    private func roomDeviceLists(_ sink: RoomSink) throws {
        let w = sink.writer
        for r in (try? store.db.query("SELECT account, version, body, sig, at FROM device_lists")) ?? [] {
            guard let account = r.text("account"), let body = r.blob("body"), let sig = r.blob("sig") else { continue }
            try w.insert("device_lists", ["accountKey": .text(account), "version": .int(r.int("version")),
                                          "issuedAt": .int(store.deviceList(account)?.issuedAt ?? r.int("at")), "body": .blob(body),
                                          "signature": .blob(sig), "verifiedAt": .int(r.int("at"))])
        }
        for (account, devices) in store.allListedDevices() {
            for d in devices {
                try w.insert("devices", ["deviceKey": .text(d.key), "accountKey": .text(account), "kind": .int(d.kind), "flags": .int(d.flags),
                                         "addedAt": .int(d.addedAt)])
            }
        }
        for r in (try? store.db.query("SELECT account, key, at, was_device FROM device_revocations")) ?? [] {
            guard let account = r.text("account"), let key = r.text("key") else { continue }
            try w.insert("revoked_devices", ["accountKey": .text(account), "deviceKey": .text(key), "revokedAt": .int(r.int("at")),
                                             "wasDevice": .bool(r.bool("was_device"))])
        }
        for r in (try? store.db.query("SELECT account, sent_version, envelope_id, acked_version FROM device_list_shares")) ?? [] {
            guard let account = r.text("account") else { continue }
            try w.insert("device_list_shares", ["accountKey": .text(account), "sentVersion": .int(r.int("sent_version")),
                                                "envelopeId": .text(r.text("envelope_id")), "ackedVersion": .int(r.int("acked_version"))])
        }
        for r in (try? store.db.query("SELECT key, account, nodes, mailboxes, push, at FROM device_hints")) ?? [] {
            guard let key = r.text("key"), let account = r.text("account"), let hint = store.deviceHint(key) else { continue }
            if let push = hint.push, !push.isEmpty {
                try w.insert("push_endpoints", ["deviceKey": .text(key), "accountKey": .text(account), "endpoint": .text(push),
                                                "updatedAt": .int(r.int("at"))])
            }
            if key != myDevice { try roomPeerNodes(sink, key: key, nodes: hint.nodes, mailboxes: hint.mailboxes, at: r.int("at")) }
        }
    }

    /// Nodes und Postfächer eines Gegenübers (peer_nodes der App; NodeHints.SOURCE_SELF – aus seinen eigenen Angaben).
    private func roomPeerNodes(_ sink: RoomSink, key: String, nodes: [String], mailboxes: [MailboxHint], at: Int64) throws {
        guard !nodes.isEmpty || !mailboxes.isEmpty else { return }
        // MailboxRules.encodeHints der App: Felder in ihrer Reihenfolge, „shared“ nur, wenn gesetzt.
        let hints = mailboxes.filter { $0.id.count == 16 && $0.label.count == 16 && $0.token.count == 16 }.map { h in
            RoomExport.json([("node", .string(h.node)), ("id", .string(h.id.hex)), ("label", .string(h.label.hex)), ("token", .string(h.token.hex))]
                + (h.shared ? [("shared", .bool(true))] : []))
        }
        let json = hints.isEmpty ? nil : "[" + hints.joined(separator: ",") + "]"
        try sink.writer.insert("peer_nodes", ["key": .text(key), "nodes": .text(nodes.joined(separator: ",")), "source": .int(3),
                                              "version": .int(0), "updatedAt": .int(max(at, 1)), "mailboxes": .text(json)])
    }

    // ---------------------------------------------------------------- Kontakte

    /// Alle Kontakte (gespeicherte, blockierte, aus Chats und Gruppen) samt Profil; Personen im Feed, die kein Kontakt sind, mit
    /// Name und kleinem Bild (die App merkt sie sich so).
    private func roomContacts(_ sink: RoomSink) throws {
        var written = Set<String>()
        for c in store.contacts() {
            guard c.key.isMeshKey, c.key != myKey, !isOwnDevice(c.key) else { continue }
            let profile = store.peerProfile(c.key)
            let avatar = try sink.image("avatars", owner: c.key, store.avatar(of: c.key))
            let banner = try sink.image("banners", owner: c.key, store.banner(of: c.key))
            try sink.writer.insert("contacts", [
                "key": .text(c.key), "name": .text(c.name), "alias": .text(c.alias), "about": .text(profile.about),
                "avatarPath": .text(avatar?.path), "avatarHash": .text(avatar?.hash), "bannerPath": .text(banner?.path), "bannerHash": .text(banner?.hash),
                "profileVersion": .int(c.profileVersion), "saved": .bool(c.saved), "verified": .bool(c.verified), "blocked": .bool(c.blocked),
                "lastSeen": .int(c.lastSeen), "createdAt": .int(c.createdAt), "profileSentVersion": .int(c.profileSentVersion),
                "pushEndpoint": .text(profile.pushEndpoint), "features": .int(store.deviceHint(c.key)?.features ?? 0),
            ])
            written.insert(c.key)
            try roomPeerNodes(sink, key: c.key, nodes: c.nodes, mailboxes: c.mailboxes, at: sink.options.now)
        }
        for p in store.feedPeople() where !written.contains(p.key) && p.key != myKey && p.key.isMeshKey {
            // Wie FeedRepository.learn der App: „feed_“ + die ersten 16 Zeichen des Schlüssels.
            let avatar = try sink.image("avatars", owner: "feed_" + p.key.prefix(16), p.avatar)
            try sink.writer.insert("contacts", [
                "key": .text(p.key), "name": .text(p.name ?? ""), "about": .text(""), "avatarPath": .text(avatar?.path),
                "avatarHash": .text(avatar?.hash), "createdAt": .int(sink.options.now),
            ])
        }
    }

    // ---------------------------------------------------------------- Chats

    /// Unterhaltungen der App je Chat hier (Einzelchat = Schlüssel, Gruppe = ID, Broadcast-Liste = ID ohne „bc-“) – noch ohne
    /// Zeilen in conversations: die schreibt [roomMessages] mit letzter Nachricht und Ungelesenem.
    struct RoomChat {
        var id: String
        var type: Int
        var values: [String: RoomValue]
        var lastActivity: Int64 = 0
        var lastMessageId: String?
        var unread = 0
        /// Als ungelesen markiert, ohne dass eine Nachricht es ist.
        var unreadMark = false
        var createdAt: Int64?
        /// Ich in diesem Chat, wenn es nicht das Konto ist (Pseudonym).
        var me: String?
        /// Steht der Absender an der Nachricht? Sonst ist es das Gegenüber ([peer], nil = der Chat selbst).
        var named = false
        var peer: String?
        var net = false
        /// Nachrichten, die in der App anders heißen (Netz-Chats).
        var ids = [String: String]()
    }

    /// Schalter eines Chats: angeheftet, stumm, archiviert, Nachrichtendauer, Favorit, gesperrt.
    func roomSwitches(_ chat: String, _ sink: RoomSink) -> [String: RoomValue] {
        let s = store.chatSettings(chat)
        var v: [String: RoomValue] = [
            "pinned": .bool(s.pinned), "muted": .bool(s.mutedUntil > sink.options.now), "archived": .bool(s.archived),
            "disappearingMs": .int(s.disappearingMs), "favorite": .bool(sink.flags[chat]?.favorite ?? false), "locked": .bool(sink.locked.contains(chat)),
        ]
        // Entwürfe bleiben beim Koppeln auf dem Hauptgerät (CLEANUP der App), beim Umzug kommen sie mit.
        if !sink.options.pairing, !s.draft.isEmpty {
            v["draft"] = .text(s.draft)
            v["draftMentions"] = .text(RoomExport.mentionsJSON(store.draftMentions(chat, text: s.draft)))
        }
        return v
    }

    /// [pseudonyms] = eigene Pseudonyme, deren Schlüssel mitgehen (Umzug).
    private func roomChats(_ sink: RoomSink, pseudonyms: Set<String>) throws -> [String: RoomChat] {
        let w = sink.writer
        let settings = store.allChatSettings()
        sink.flags = store.chatFlags()
        sink.locked = store.lockedChats()
        let move = !sink.options.pairing
        let now = sink.options.now
        var chats = [String: RoomChat]()
        func common(_ chat: String) -> [String: RoomValue] { roomSwitches(chat, sink) }

        // Einzelchats: mit Verlauf oder Einstellungen, mit einem Kontakt (kein eigenes Gerät, kein Pseudonym).
        var direct = Set(((try? store.db.query("SELECT DISTINCT chat FROM messages")) ?? []).compactMap { $0.text("chat") })
        direct.formUnion(settings.keys)
        direct.formUnion(sink.flags.keys)
        direct.formUnion(sink.locked)
        for chat in direct where chat.isMeshKey && chat != myKey && !isOwnDevice(chat) {
            guard let c = store.contact(chat) else { continue }
            var v = common(chat)
            v["peerKey"] = .text(chat)
            v["active"] = .bool(true)
            chats[chat] = RoomChat(id: chat, type: 0, values: v, lastActivity: c.createdAt)
        }
        // Anonyme Gruppen bleiben beim Koppeln wie in der App auf diesem Gerät; beim Umzug gehen sie mit ihrem Pseudonym mit.
        for g in store.groups() where g.selfKey == nil || move {
            var v = common(g.id)
            v["selfKey"] = .text(g.selfKey)
            let images = store.groupImages(g.id)
            let avatar = try sink.image("avatars", owner: g.id, images.avatar)
            let banner = try sink.image("banners", owner: g.id, images.banner)
            v["peerKey"] = .text(g.peerKey)
            v["title"] = .text(g.name)
            v["groupVersion"] = .int(g.version)
            // Ohne den Schlüssel des Pseudonyms bleibt dort nur der Verlauf.
            v["active"] = .bool(g.active && (g.selfKey.map(pseudonyms.contains) ?? true))
            v["inviteSecret"] = .text(g.inviteSecret)
            v["avatarPath"] = .text(avatar?.path)
            v["avatarHash"] = .text(avatar == nil ? nil : g.avatarHash?.hex ?? avatar?.hash)
            v["bannerPath"] = .text(banner?.path)
            v["bannerHash"] = .text(banner == nil ? nil : g.bannerHash?.hex ?? banner?.hash)
            v["pinAdminsOnly"] = .bool(g.pinAdminsOnly)
            v["parentId"] = .text(g.communityId)
            v["description"] = .text(g.description)
            v["announce"] = .bool(g.announce)
            v["callsOff"] = .bool(g.callsOff)
            var chat = RoomChat(id: g.id, type: 1, values: v, lastActivity: g.createdAt)
            chat.me = g.selfKey
            chat.named = true
            chats[g.id] = chat
            for m in store.groupMembers(g.id) where m.key.isMeshKey {
                try w.insert("group_members", ["groupId": .text(g.id), "memberKey": .text(m.key), "name": .text(m.name), "admin": .bool(m.admin),
                                               "anonymous": .bool(m.anonymous), "moderator": .bool(m.moderator)])
            }
            for b in (try? store.db.query("SELECT key, name, at FROM group_bans WHERE group_id = ? ORDER BY rowid", [.text(g.id)])) ?? [] {
                guard let key = b.text("key") else { continue }
                try w.insert("group_bans", ["groupId": .text(g.id), "memberKey": .text(key), "name": .text(b.text("name") ?? ""), "bannedAt": .int(b.int("at"))])
            }
            if let trust = store.groupTrust(g.id) {
                try w.insert("group_trust", ["groupId": .text(g.id), "data": .blob(RoomExport.androidGroupTrust(trust, inCommunity: g.communityId != nil)), "updatedAt": .int(now)])
            }
        }
        // Broadcast-Listen: Empfänger als Mitglieder (wie die App sie führt).
        for list in store.broadcastLists() {
            let id = String(list.id.dropFirst(BroadcastRules.idPrefix.count))
            guard BroadcastRules.isListId(list.id), ChatListSync.validId(id) else { continue }
            var v = common(list.id)
            v["title"] = .text(list.name.isEmpty ? nil : list.name)
            v["active"] = .bool(true)
            chats[list.id] = RoomChat(id: id, type: 2, values: v, lastActivity: list.createdAt)
            for key in list.recipients {
                let name = store.contact(key)?.name ?? ""
                try w.insert("group_members", ["groupId": .text(id), "memberKey": .text(key), "name": .text(name), "admin": .bool(false),
                                               "anonymous": .bool(false)])
            }
        }
        if move { for (chat, f) in sink.flags where f.unreadMark { chats[chat]?.unreadMark = true } }
        return chats
    }

    // ---------------------------------------------------------------- Anrufe, Sticker, Chatlisten

    /// Anrufliste (calls der App) und was aus ihr gelöscht ist.
    private func roomCalls(_ sink: RoomSink, chats: [String: RoomChat]) throws {
        for r in (try? store.db.query("SELECT * FROM calls ORDER BY started_at")) ?? [] {
            guard let id = r.text("id"), let peer = r.text("peer") else { continue }
            let group = r.text("group_id")
            if let group, chats[group] == nil { continue }
            try sink.writer.insert("calls", ["id": .text(id), "peerKey": .text(peer), "outgoing": .bool(r.bool("outgoing")), "startedAt": .int(r.int("started_at")),
                                             "durationSec": .int(r.int("duration")), "status": .int(r.int("status")), "video": .bool(r.bool("video")),
                                             "groupId": .text(group)])
        }
        for r in (try? store.db.query("SELECT id, at FROM call_deletions")) ?? [] {
            guard let id = r.text("id") else { continue }
            try sink.writer.insert("call_deletions", ["id": .text(id), "at": .int(r.int("at"))])
        }
    }

    /// Eigene Sticker (Favoriten, zuletzt benutzt) mit ihren Dateien unter stickers/ und eigene Pakete.
    private func roomStickers(_ sink: RoomSink) throws {
        for s in store.myStickers() {
            guard let data = store.myStickerData(s.id) else { continue }
            try sink.save("stickers/\(s.id)\(RoomExport.stickerExtension(s.mime))", data)
            // Lottie: die App braucht das Standbild daneben (StickerStore.still).
            if s.lottie, let still = store.myStickerStill(s.id) ?? StickerStill.render(data) { try sink.save("stickers/\(s.id)_still.webp", still) }
            let (width, height) = s.lottie ? (512, 512) : RoomExport.imageSize(data)
            try sink.writer.insert("stickers", ["id": .text(s.id), "mime": .text(s.mime), "width": .int(width), "height": .int(height),
                                                "size": .int(Int64(data.count)), "animated": .bool(RoomExport.animated(data, mime: s.mime)),
                                                "emoji": .text(s.emoji), "favoriteAt": .int(s.favorite ? max(s.addedAt, 1) : 0), "usedAt": .int(s.usedAt),
                                                "addedAt": .int(s.addedAt)])
        }
        for p in (try? store.db.query("SELECT * FROM my_sticker_packs")) ?? [] {
            guard let id = p.text("id") else { continue }
            let at = p.int("created_at")
            try sink.writer.insert("sticker_packs", ["id": .text(id), "name": .text(p.text("name") ?? ""), "publisher": .text(p.text("publisher")),
                                                     "position": .int(p.int("position")), "createdAt": .int(at), "updatedAt": .int(at)])
            for i in (try? store.db.query("SELECT sticker, position FROM my_sticker_pack_items WHERE pack = ?", [.text(id)])) ?? [] {
                guard let sticker = i.text("sticker") else { continue }
                try sink.writer.insert("sticker_pack_items", ["packId": .text(id), "stickerId": .text(sticker), "position": .int(i.int("position")),
                                                              "addedAt": .int(at)])
            }
        }
    }

    /// Eigene Chatlisten mit den übertragenen Chats (Farbe als Name wie in der App).
    private func roomChatLists(_ sink: RoomSink, chats: [String: RoomChat]) throws {
        for l in store.chatLists() {
            try sink.writer.insert("chat_lists", ["id": .text(l.id), "name": .text(l.name), "emoji": .text(l.emoji.isEmpty ? nil : l.emoji),
                                                  "color": .text(ChatListSync.colorName(l.color)), "position": .int(l.position),
                                                  "createdAt": .int(sink.options.now)])
            for chat in l.chats {
                guard let c = chats[chat] else { continue }
                try sink.writer.insert("chat_list_members", ["listId": .text(l.id), "conversationId": .text(c.id), "addedAt": .int(sink.options.now)])
            }
        }
    }
}
