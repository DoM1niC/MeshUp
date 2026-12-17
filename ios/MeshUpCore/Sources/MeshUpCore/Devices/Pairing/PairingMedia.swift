import Foundation
import ImageIO

/// Nachlade-Datei (PairingArchive.writeMedia/readMedia/applyMedia der App, Mehrgeräte Phase 5a): Fotos und Sprachnachrichten in
/// voller Größe zu einer Runde [MediaFetch], an den Geräteschlüssel des anfragenden Geräts verschlüsselt (Container wie Backups,
/// [BackupFormat.recipientForKey]). ZIP-Einträge:
/// ```
/// media.json         [Entry]: welche Nachricht (id, kind = Foto 1 bzw. Sprachnachricht 3) welche Datei bekommt
/// files/media/…      Fotos
/// files/voice/…      Sprachnachrichten
/// ```
/// Unter iOS stehen Fotos und Ton in der Datenbank (Tabellen media und attachments): Beim Bauen gehen sie über eine Arbeitsdatei
/// in die Nachlade-Datei, beim Übernehmen ersetzt das Foto die Vorschau vom Koppeln, der Ton kommt zur Sprachnachricht ohne Ton –
/// beides nur, solange `pair_missing` sie noch als fehlend führt. Die Datei eines Android-Geräts liest iOS genauso (Namen wie
/// `files/media/<ID>-<zufällig>.jpg`); was nicht Foto oder Sprachnachricht ist, packt es nicht aus.
enum PairingMedia {
    static let index = "media.json"
    /// Größtes Foto bzw. größte Sprachnachricht, die iOS aus einer Nachlade-Datei übernimmt.
    static let maxItem: Int64 = 64 * 1024 * 1024

    /// Eintrag der Nachlade-Datei (MediaEntry der App): welche Nachricht ([id], [kind]) welche Datei ([entry]) bekommt.
    struct Entry: Codable, Equatable, Sendable {
        var id: String
        var kind: Int
        var entry: String
    }

    /// Foto oder Sprachnachricht in voller Größe (fullMediaEntry der App) – [relative] = Pfad unterhalb des App-Ordners auf dem
    /// Gerät mit den Dateien. nil für alles andere (Vorschauen, Video- und Linkbilder, Dateien).
    static func fullMediaEntry(id: String, kind: Int, relative: String) -> Entry? {
        guard relative.filter({ $0 == "/" }).count == 1 else { return nil }
        let ok: Bool
        switch kind {
        case GapRules.Kind.image:
            ok = relative.hasPrefix("media/") && !relative.hasSuffix(Messenger.androidPreviewSuffix) && !relative.hasSuffix("_thumb.jpg")
                && !relative.hasSuffix("_link.jpg")
        case GapRules.Kind.voice:
            ok = relative.hasPrefix("voice/")
        default:
            ok = false
        }
        return ok ? Entry(id: id, kind: kind, entry: "files/" + relative) : nil
    }

    /// Darf beim Lesen ausgepackt werden (allowedEntry der App, dazu nur Fotos und Sprachnachrichten)?
    static func readable(_ name: String) -> Bool {
        let parts = name.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count >= 3, parts[0] == "files", parts[1] == "media" || parts[1] == "voice", !name.contains("\\") else { return false }
        return !parts.contains { $0.isEmpty || $0 == "." || $0 == ".." }
    }

    /// Darf in die Nachlade-Datei (writeMedia der App lehnt sonst ab – etwa Schlüssel).
    static func writable(_ name: String) -> Bool { readable(name) }

    // ---------------------------------------------------------------- Schreiben

    /// Schreibt die Nachlade-Datei an [device] verschlüsselt nach [sink] (writeMedia der App): zuerst das Verzeichnis, dann die
    /// Dateien ungepackt (Fotos und Ton sind schon komprimiert).
    static func write(device: Data, entries: [(Entry, URL)], now: Int64 = Store.now(), to sink: @escaping (Data) throws -> Void) throws {
        for (entry, _) in entries where !writable(entry.entry) {
            throw BackupError(.corrupt, "\(entry.entry) gehört nicht in die Nachlade-Datei")
        }
        let writer = try BackupWriter(recipient: BackupFormat.recipientForKey(device), sink: sink)
        let zip = ZipWriter { try writer.write($0) }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        try zip.add(index, data: try encoder.encode(entries.map(\.0)), time: now)
        for (entry, file) in entries {
            try Task.checkCancellation()
            let input = try FileHandle(forReadingFrom: file)
            defer { try? input.close() }
            try zip.add(entry.entry, time: now, compress: false) { write in
                while let chunk = try input.read(upToCount: 256 * 1024), !chunk.isEmpty { try write(chunk) }
            }
        }
        try zip.finish()
        try writer.finish()
    }

    /// Gerät mit den Dateien (exportMedia der App): Nachlade-Datei für Gerät [device] mit den Fotos und Sprachnachrichten in voller
    /// Größe zu [ids] nach [target]. Liefert die Zahl der Einträge; 0 = nichts davon da (dann gibt es keine Datei). Ohne gelöschte
    /// Nachrichten, „Einmal ansehen“ und anonyme Gruppen ([skipChat]); was hier selbst nur als Vorschau bzw. ohne Ton liegt
    /// (`pair_missing`), gilt nicht als volle Größe.
    static func export(store: Store, device: Data, target: URL, ids: [String], skipChat: (String) -> Bool) throws -> Int {
        let fm = FileManager.default
        try? fm.removeItem(at: target)
        let work = fm.temporaryDirectory.appendingPathComponent("media-export-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: work) }
        var entries = [(Entry, URL)]()
        var seen = Set<String>()
        for id in ids where seen.insert(id).inserted {
            guard let chat = store.chatOfMessage(id), !skipChat(chat), let m = store.message(id, chat: chat), !m.deleted,
                  m.media?.viewOnce == nil, !store.isPairMissing(chat: chat, id: id) else { continue }
            let kind = Messenger.gapKind(hasImage: m.hasImage, hasPoll: m.poll != nil, media: m.media)
            let data: Data?
            let relative: String
            switch kind {
            case GapRules.Kind.image:
                data = m.hasImage ? store.image(chat: chat, id: id) : nil
                relative = "media/\(fileName(id)).\(data.map(imageExtension) ?? "jpg")"
            case GapRules.Kind.voice:
                data = m.media?.file == nil ? store.attachment(chat: chat, id: id, kind: "audio") : nil
                relative = "voice/\(fileName(id)).ogg"
            default:
                continue
            }
            guard let data, !data.isEmpty, let entry = fullMediaEntry(id: id, kind: kind, relative: relative) else { continue }
            let file = work.appendingPathComponent("\(entries.count)")
            try data.write(to: file)
            entries.append((entry, file))
        }
        guard !entries.isEmpty else { return 0 }
        try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        fm.createFile(atPath: target.path, contents: nil)
        do {
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            try write(device: device, entries: entries) { try out.write(contentsOf: $0) }
            try out.synchronize()
        } catch {
            try? fm.removeItem(at: target)
            throw error
        }
        return entries.count
    }

    /// Dateiname wie applyMedia der App: Buchstaben, Ziffern und „-“ der ID, dazu etwas Zufall.
    static func fileName(_ id: String) -> String {
        let clean = String(id.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) && $0.isASCII || $0 == "-" }.prefix(80))
        return "\(clean.isEmpty ? "m" : clean)-\(Crypto.randomBytes(6).hex)"
    }

    /// Endung nach den ersten Bytes (die App nimmt die Endung der Datei).
    static func imageExtension(_ data: Data) -> String {
        let b = [UInt8](data.prefix(12))
        if b.starts(with: [0x89, 0x50, 0x4E, 0x47]) { return "png" }
        if b.starts(with: [0x47, 0x49, 0x46, 0x38]) { return "gif" }
        if b.count >= 12, b.starts(with: [0x52, 0x49, 0x46, 0x46]), b[8...11].elementsEqual([0x57, 0x45, 0x42, 0x50]) { return "webp" }
        if b.count >= 12, b[4...7].elementsEqual([0x66, 0x74, 0x79, 0x70]) { return "heic" }
        return "jpg"
    }

    // ---------------------------------------------------------------- Lesen und übernehmen

    /// Nachlade-Datei [file] mit [privateKey] öffnen und nach [dir] auspacken (readMedia der App) – nur Fotos und
    /// Sprachnachrichten, nie außerhalb. Liefert die Einträge, deren Datei da ist.
    static func read(_ file: URL, privateKey: Data, into dir: URL) throws -> [(Entry, URL)] {
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        let plain = try BackupFormat.open { n in try handle.read(upToCount: n) ?? Data() }.decrypt(privateKey: privateKey)
        let zip = ZipReader { try plain.read($0) }
        var entries = [Entry]()
        var files = [String: URL]()
        while let e = try zip.next() {
            if e.isDirectory { continue }
            if e.name == index {
                entries = try JSONDecoder().decode([Entry].self, from: try zip.readAll(limit: 4 << 20))
            } else if readable(e.name) {
                let target = try AccountBackup.safeTarget(dir, e.name)
                try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
                FileManager.default.createFile(atPath: target.path, contents: nil)
                let out = try FileHandle(forWritingTo: target)
                defer { try? out.close() }
                try zip.read { try out.write(contentsOf: $0) }
                files[e.name] = target
            }
        }
        // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
        try plain.drain()
        return entries.compactMap { e in files[e.entry].map { (e, $0) } }
    }

    /// Anfragendes Gerät (applyMedia der App): Nachlade-Datei [file] übernehmen – Fotos ersetzen ihre Vorschau vom Koppeln,
    /// Sprachnachrichten bekommen ihren Ton; jeweils nur, solange `pair_missing` sie noch als fehlend führt. Liefert die
    /// Nachrichten, die etwas bekamen.
    static func apply(_ file: URL, privateKey: Data, store: Store) throws -> [(chat: String, id: String)] {
        let fm = FileManager.default
        let work = fm.temporaryDirectory.appendingPathComponent("media-fetch-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: work) }
        var applied = [(chat: String, id: String)]()
        for (entry, source) in try read(file, privateKey: privateKey, into: work) {
            guard let missing = store.pairMissingEntry(entry.id), missing.kind == entry.kind,
                  let m = store.message(entry.id, chat: missing.chat), !m.deleted else { continue }
            let size = AccountBackup.fileSize(source)
            guard size > 0, size <= maxItem, let data = try? Data(contentsOf: source) else { continue }
            switch entry.kind {
            case GapRules.Kind.image:
                guard let (width, height) = imageSize(data) else { continue }
                store.replacePairPreview(chat: missing.chat, id: entry.id, data: data,
                                         width: m.imageWidth > 0 ? m.imageWidth : width, height: m.imageHeight > 0 ? m.imageHeight : height)
            case GapRules.Kind.voice:
                if store.attachment(chat: missing.chat, id: entry.id, kind: "audio") == nil {
                    store.setAttachment(chat: missing.chat, id: entry.id, kind: "audio", data)
                }
            default:
                continue
            }
            store.clearPairMissing(chat: missing.chat, id: entry.id)
            applied.append((missing.chat, entry.id))
        }
        return applied
    }

    /// Breite und Höhe eines Bildes; nil = kein lesbares Bild.
    static func imageSize(_ data: Data) -> (Int, Int)? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetCount(source) > 0,
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] else { return nil }
        let w = (props[kCGImagePropertyPixelWidth] as? Int) ?? 0
        let h = (props[kCGImagePropertyPixelHeight] as? Int) ?? 0
        return w > 0 && h > 0 ? (w, h) : nil
    }
}
