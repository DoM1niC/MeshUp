import Foundation

/// Ein Medium in „Speicher verwalten“ (storage/StorageItems.kt): was es belegt und ob es sich nur auf diesem Gerät löschen lässt.
public struct StorageItem: Identifiable, Sendable, Equatable {
    public enum Kind: String, Sendable, CaseIterable {
        case photo, video, voice, audio, document, other
    }

    /// „chat/Nachricht/Art“ – eindeutig.
    public var id: String
    public var chat: String
    public var messageId: String
    /// nil = nur Beiwerk (Vorschaubilder, kurze Sprachnachricht im Umschlag, Linkbild): zählt, lässt sich aber nicht löschen.
    public var kind: Kind?
    public var bytes: Int64
    public var at: Int64
    public var forwarded: Bool
    public var deletable: Bool
    public var fileId: String?
    public var name: String?
    public var mime: String?
    public var durationMs = 0
}

/// Ein Chat mit seinen Medien, nach Größe.
public struct StorageChat: Identifiable, Sendable, Equatable {
    public var chat: String
    public var bytes: Int64
    public var count: Int
    public var id: String { chat }
}

/// Belegung insgesamt (der Balken oben) und je Chat.
public struct StorageReport: Sendable, Equatable {
    public var items: [StorageItem]
    public var chats: [StorageChat]
    /// Alle Medien (ohne Datenbank).
    public var mediaBytes: Int64
    /// Datenbank und sonstige Dateien von MeshUp.
    public var appBytes: Int64
    /// Zwischenspeicher (temporäre Dateien), separat zu leeren.
    public var cacheBytes: Int64
    /// Profilbilder aus Netzen (stehen in der Datenbank, zählen zu [appBytes]) – die App holt sie wieder, sobald man sie sieht.
    public var netAvatarBytes: Int64 = 0
    public var deviceTotal: Int64
    public var deviceFree: Int64
    public var scannedAt: Int64

    /// „Größer als 5 MB“.
    public var large: [StorageItem] { items.filter { $0.kind != nil && $0.bytes > StorageRules.largeBytes } }
    public var forwarded: [StorageItem] { items.filter { $0.kind != nil && $0.forwarded } }
}

public enum StorageSort: Sendable, CaseIterable {
    case newest, oldest, largest
}

public enum StorageRules {
    public static let largeBytes: Int64 = 5 * 1024 * 1024
    /// Temporäre Dateien, die jünger sind, könnten gerade benutzt werden (Teilen, Aufnahme …) – sie bleiben.
    public static let cacheMinAgeSec: TimeInterval = 3600

    public static func sort(_ items: [StorageItem], _ sort: StorageSort) -> [StorageItem] {
        switch sort {
        case .newest: return items.sorted { $0.at > $1.at }
        case .oldest: return items.sorted { $0.at < $1.at }
        case .largest: return items.sorted { $0.bytes > $1.bytes }
        }
    }

    /// Was das Löschen freigäbe (je Datei einmal).
    public static func freed(_ items: [StorageItem]) -> Int64 {
        var seen = Set<String>()
        var sum: Int64 = 0
        for i in items where i.deletable && seen.insert(i.fileId ?? i.id).inserted { sum += i.bytes }
        return sum
    }

    /// Je Chat zusammengezählt, größte zuerst (Dateien, die in mehreren Nachrichten stecken, nur einmal).
    static func chats(_ items: [StorageItem]) -> [StorageChat] {
        var bytes = [String: Int64]()
        var counts = [String: Int]()
        var seen = Set<String>()
        for i in items {
            if let f = i.fileId, !seen.insert(i.chat + "/" + f).inserted { continue }
            bytes[i.chat, default: 0] += i.bytes
            if i.kind != nil { counts[i.chat, default: 0] += 1 }
        }
        return bytes.map { StorageChat(chat: $0.key, bytes: $0.value, count: counts[$0.key] ?? 0) }
            .filter { $0.bytes > 0 }
            .sorted { $0.bytes != $1.bytes ? $0.bytes > $1.bytes : $0.chat < $1.chat }
    }

    static func kind(mime: String, name: String, voice: Bool, videoNote: Bool) -> StorageItem.Kind {
        if voice { return .voice }
        if videoNote || mime.hasPrefix("video/") { return .video }
        if mime.hasPrefix("image/") { return .photo }
        let ref = MessageMedia.FileRef(fileId: "", name: name, mime: mime, size: 0)
        if ref.isAudio { return .audio }
        return .document
    }
}

extension Store {
    /// Alle Medien mit ihrer Größe laut Datenbank – Fotos, Anhänge (Ton, Vorschaubilder, Einmal-Medien), P2P-Dateien.
    func storageItems() -> [StorageItem] {
        var items = [StorageItem]()
        // Fotos (Tabelle media): löschbar außer „Einmal ansehen“; die Nachricht zeigt danach einen Platzhalter.
        for r in (try? db.query("""
            SELECT m.chat, m.id, m.received_at, m.forwarded, m.media, length(x.data) AS bytes FROM media x
            JOIN messages m ON m.chat = x.chat AND m.id = x.id
            """)) ?? [] {
            let media = Store.decodeMedia(r.text("media"))
            let sticker = media?.sticker != nil
            items.append(StorageItem(id: "\(r.text("chat") ?? "")/\(r.text("id") ?? "")/p", chat: r.text("chat") ?? "", messageId: r.text("id") ?? "",
                                     kind: sticker ? nil : .photo, bytes: r.int("bytes"), at: r.int("received_at"), forwarded: r.bool("forwarded"),
                                     deletable: !sticker && media?.viewOnce == nil))
        }
        // Anhänge: kurze Sprachnachrichten im Umschlag, Vorschaubilder, Einmal-Medien, Sticker-Pakete – nur Beiwerk.
        for r in (try? db.query("""
            SELECT a.chat, a.id, a.kind, length(a.data) AS bytes, m.received_at, m.forwarded FROM attachments a
            JOIN messages m ON m.chat = a.chat AND m.id = a.id
            """)) ?? [] {
            items.append(StorageItem(id: "\(r.text("chat") ?? "")/\(r.text("id") ?? "")/a-\(r.text("kind") ?? "")", chat: r.text("chat") ?? "",
                                     messageId: r.text("id") ?? "", kind: nil, bytes: r.int("bytes"), at: r.int("received_at"),
                                     forwarded: r.bool("forwarded"), deletable: false))
        }
        // P2P-Dateien: Größe anteilig zu den vorhandenen Blöcken; eigene, noch nicht zugestellte bleiben (sonst holt sie niemand).
        for r in (try? db.query("""
            SELECT f.file_id, f.chat, f.message_id, f.name, f.mime, f.size, f.chunk_count, f.have_count, f.complete, f.own,
                   m.received_at, m.forwarded, m.outgoing, m.status, m.media FROM files f
            JOIN messages m ON m.chat = f.chat AND m.id = f.message_id
            """)) ?? [] {
            let size = r.int("size")
            let chunks = max(1, r.int("chunk_count"))
            let stored = r.bool("complete") || r.bool("own") ? size : size * min(max(0, r.int("have_count")), chunks) / chunks
            let media = Store.decodeMedia(r.text("media"))
            let ownPending = r.bool("own") && r.bool("outgoing") && r.int("status") < Int64(MessageStatus.delivered.rawValue)
            let kind = StorageRules.kind(mime: r.text("mime") ?? "", name: r.text("name") ?? "", voice: media?.voice != nil,
                                         videoNote: media?.file?.videoNote ?? false)
            items.append(StorageItem(id: "\(r.text("chat") ?? "")/\(r.text("message_id") ?? "")/f", chat: r.text("chat") ?? "",
                                     messageId: r.text("message_id") ?? "", kind: kind, bytes: stored, at: r.int("received_at"),
                                     forwarded: r.bool("forwarded"), deletable: media?.viewOnce == nil && !ownPending && stored > 0,
                                     fileId: r.text("file_id"), name: r.text("name"), mime: r.text("mime"),
                                     durationMs: media?.file?.durationMs ?? media?.voice?.durationMs ?? 0))
        }
        // Linkbilder (im JSON der Nachricht): Beiwerk.
        for r in (try? db.query("SELECT chat, id, received_at, forwarded, length(link) AS bytes FROM messages WHERE link IS NOT NULL AND link LIKE '%\"image\"%'")) ?? [] {
            items.append(StorageItem(id: "\(r.text("chat") ?? "")/\(r.text("id") ?? "")/l", chat: r.text("chat") ?? "", messageId: r.text("id") ?? "",
                                     kind: nil, bytes: r.int("bytes"), at: r.int("received_at"), forwarded: r.bool("forwarded"), deletable: false))
        }
        return items
    }

    /// Foto nur auf diesem Gerät löschen: die Bytes weg, die Nachricht bleibt mit Platzhalter (has_image bleibt).
    func deletePhotoBytes(chat: String, id: String) {
        try? db.execute("DELETE FROM media WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
    }

    /// Profilbilder unter IDs aus Netzen („x:…“) mit ihrer Größe.
    func netAvatarSizes() -> [(key: String, bytes: Int64)] {
        ((try? db.query("SELECT key, LENGTH(avatar) AS n FROM profiles WHERE avatar IS NOT NULL AND key LIKE 'x:%'")) ?? [])
            .compactMap { r in r.text("key").map { ($0, r.int("n")) } }
    }

    /// Datei gilt wieder als „nicht geladen“.
    func resetFile(_ fileId: String) {
        try? db.execute("UPDATE files SET have = NULL, have_count = 0, complete = 0, wanted = 0 WHERE file_id = ? AND own = 0", [.text(fileId)])
    }
}

extension FileTransfers {
    /// Lokale Kopie einer empfangenen Datei verwerfen (Speicher verwalten): Klartext und Teildatei weg, Blöcke vergessen – das
    /// Manifest bleibt, Antippen lädt sie wieder von Geräten, die sie noch haben.
    func evict(_ fileId: String) {
        forget(fileId)
        try? FileManager.default.removeItem(at: partURL(fileId))
        try? FileManager.default.removeItem(at: dir.appendingPathComponent(fileId, isDirectory: true))
    }
}

extension Messenger {
    /// Zählen (aus der Datenbank, Größen der Dateien von dort) – schnell genug, um es beim Öffnen zu rechnen.
    public func storageReport() -> StorageReport {
        let items = store.storageItems()
        let media = items.reduce(Int64(0)) { $0 + $1.bytes }
        let fm = FileManager.default
        var app: Int64 = 0
        if let path = configuration.databasePath {
            for suffix in ["", "-wal", "-shm"] { app += Messenger.fileSize(URL(fileURLWithPath: path + suffix)) }
        }
        let files = Messenger.directorySize(Messenger.mediaDirectory(configuration.databasePath))
        let fileMedia = items.filter { $0.fileId != nil }.reduce(Int64(0)) { $0 + $1.bytes }
        app += max(0, files - fileMedia)
        let cache = Messenger.directorySize(fm.temporaryDirectory)
        let values = try? URL(fileURLWithPath: NSHomeDirectory()).resourceValues(forKeys: [.volumeTotalCapacityKey, .volumeAvailableCapacityForImportantUsageKey])
        return StorageReport(items: items, chats: StorageRules.chats(items), mediaBytes: media, appBytes: app, cacheBytes: cache,
                             netAvatarBytes: refetchableNetAvatars().reduce(0) { $0 + $1.bytes }, deviceTotal: Int64(values?.volumeTotalCapacity ?? 0), deviceFree: values?.volumeAvailableCapacityForImportantUsage ?? 0,
                             scannedAt: Store.now())
    }

    /// Ausgewählte Medien nur auf diesem Gerät löschen; liefert die freigegebenen Bytes. Nicht Löschbares wird übersprungen.
    @discardableResult
    public func deleteStorage(_ items: [StorageItem]) async -> Int64 {
        var freed: Int64 = 0
        var chats = Set<String>()
        var done = Set<String>()
        for item in items where item.deletable {
            if let fileId = item.fileId {
                guard done.insert(fileId).inserted else { continue }
                await files.evict(fileId)
                store.resetFile(fileId)
            } else if item.kind == .photo {
                store.deletePhotoBytes(chat: item.chat, id: item.messageId)
            } else {
                continue
            }
            freed += item.bytes
            chats.insert(item.chat)
        }
        for chat in chats { emit(.changed(chat: chat)) }
        return freed
    }

    /// Bilder von Kontakten aus Netzen, die sich über die Bridge wieder holen lassen – beim Kontakt und bei seinem Einzelchat
    /// (CacheKind.NET_AVATARS der App).
    private func refetchableNetAvatars() -> [(key: String, bytes: Int64)] {
        let stored = store.netAvatarSizes()
        guard !stored.isEmpty else { return [] }
        var keys = Set<String>()
        for b in store.netBridges() { for g in store.netGhosts(bridge: b.key) where g.avatar != nil { keys.insert(g.id) } }
        for c in store.netChats() where c.isDirect { if let peer = c.peer, keys.contains(peer) { keys.insert(c.id) } }
        return stored.filter { keys.contains($0.key) }
    }

    /// „Profilbilder aus Netzen“ leeren; liefert die freigegebenen Bytes.
    @discardableResult
    public func clearNetAvatars() -> Int64 {
        let gone = refetchableNetAvatars()
        for a in gone { store.setAvatar(a.key, nil) }
        if !gone.isEmpty { emit(.changed(chat: nil)) }
        return gone.reduce(0) { $0 + $1.bytes }
    }

    /// Zwischenspeicher leeren: temporäre Dateien, die älter als eine Stunde sind. Liefert die freigegebenen Bytes.
    @discardableResult
    public nonisolated func clearCache() -> Int64 {
        let fm = FileManager.default
        let cutoff = Date().addingTimeInterval(-StorageRules.cacheMinAgeSec)
        var freed: Int64 = 0
        let items = (try? fm.contentsOfDirectory(at: fm.temporaryDirectory, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        for url in items {
            let modified = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            guard modified < cutoff else { continue }
            let size = Messenger.directorySize(url) + Messenger.fileSize(url)
            if (try? fm.removeItem(at: url)) != nil { freed += size }
        }
        return freed
    }

    static func fileSize(_ url: URL) -> Int64 {
        Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
    }

    static func directorySize(_ url: URL) -> Int64 {
        guard let e = FileManager.default.enumerator(at: url, includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey]) else { return 0 }
        var sum: Int64 = 0
        for case let f as URL in e {
            let v = try? f.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
            if v?.isRegularFile == true { sum += Int64(v?.fileSize ?? 0) }
        }
        return sum
    }
}
