import Foundation

/// Ergebnis von „Chat exportieren“: die Datei (.txt bzw. .zip) zum Teilen, dazu Medien, die fehlten.
public struct ChatExportResult: Sendable {
    public var url: URL
    public var mime: String
    public var size: Int64
    public var missing: Int
}

/// Vorab: Zahl der Nachrichten, geschätzte Größe von Text und Medien.
public struct ChatExportEstimate: Sendable {
    public var messages: Int
    public var textBytes: Int64
    public var mediaBytes: Int64

    public func bytes(withMedia: Bool) -> Int64 { textBytes + (withMedia ? mediaBytes : 0) }
}

/// „Chat exportieren“ wie die App (export/ChatExporter.kt): Verlauf als .txt bzw. mit Medien als ZIP aus Text und Dateien.
/// „Einmal ansehen“ geht nie mit. Der Text entsteht zeilenweise in einer Datei, Medien gehen blockweise ins ZIP.
extension Messenger {
    /// Grobe Größe einer Zeile – nur für die Schätzung (TEXT_BYTES_PER_MESSAGE).
    static let exportTextBytesPerMessage: Int64 = 80

    public func exportEstimate(chat: String) async -> ChatExportEstimate {
        let messages = store.messages(chat: chat, limit: Int.max)
        var media: Int64 = 0
        for m in messages where !m.deleted && m.media?.viewOnce == nil {
            if m.hasImage { media += Int64(store.image(chat: chat, id: m.id)?.count ?? 0) }
            if m.media?.voice != nil, let audio = store.attachment(chat: chat, id: m.id, kind: "audio") { media += Int64(audio.count) } else if let f = m.media?.file, await files.localURL(f.fileId) != nil { media += f.size }
        }
        return ChatExportEstimate(messages: messages.count, textBytes: Int64(messages.count) * Self.exportTextBytesPerMessage, mediaBytes: media)
    }

    /// Schreibt den Export in [directory] (wird angelegt). [progress] bekommt 0…1.
    public func exportChat(_ chat: String, withMedia: Bool, to directory: URL, clock: ExportClock = .device(),
                           progress: @escaping @Sendable (Double) -> Void = { _ in }) async throws -> ChatExportResult {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let contact = store.contact(chat)
        // Broadcast-Liste: ihr Name bzw. „3 Empfänger“ (ChatExporter.title der App).
        let title = contact?.displayName ?? store.broadcastList(chat)?.title ?? String(chat.prefix(8))
        let own = profileName.trimmingCharacters(in: .whitespacesAndNewlines)
        let ownName = own.isEmpty ? "Du" : own
        var base = ChatExportFormat.safeName("MeshUp-Chat mit \(title)")
        if base.isEmpty { base = "MeshUp" }
        let textName = base + ".txt"
        let now = Store.now()
        let messages = store.messages(chat: chat, now: now, limit: Int.max)
        let byId = Dictionary(messages.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let names = ExportNames(reserved: [textName])
        var parts: [(name: String, time: Int64, source: ExportSource)] = []
        var missing = 0
        var text = ""
        for (i, m) in messages.enumerated() {
            let kind = Self.exportKind(m)
            var extras = ExportExtras()
            let viewOnce = m.media?.viewOnce != nil
            if !m.deleted && !viewOnce {
                extras = await exportExtras(m, kind: kind, withMedia: withMedia, clock: clock, now: now, names: names, number: parts.count + 1) { name, source in
                    parts.append((name, m.receivedAt, source))
                }
                if extras.missing { missing += 1 }
            }
            let sender: String? = kind == .system ? nil : (m.outgoing ? ownName : title)
            var body = kind == .system
                ? Self.systemText(m, contact: title)
                : ChatExportFormat.body(kind: kind, text: m.text, outgoing: m.outgoing, deleted: m.deleted, viewOnce: viewOnce, edited: m.edited,
                                        extras: extras, location: m.media?.location.map { ($0.lat, $0.lon, $0.isLive) })
            if let thread = m.thread {
                let root = byId[thread].flatMap { $0.deleted || $0.media?.viewOnce != nil ? nil : $0.text }
                body = ChatExportFormat.threadMark(root) + " " + body
            }
            text += ChatExportFormat.entry(stamp: clock.stamp(m.receivedAt), sender: sender, body: body)
            if i % 200 == 0 { progress((withMedia ? 0.1 : 1) * Double(i) / Double(max(1, messages.count))) }
        }
        let textURL = directory.appendingPathComponent(textName)
        try Data(text.utf8).write(to: textURL, options: .atomic)
        guard withMedia else {
            progress(1)
            return ChatExportResult(url: textURL, mime: "text/plain", size: Int64(text.utf8.count), missing: 0)
        }
        let zipURL = directory.appendingPathComponent(base + ".zip")
        FileManager.default.createFile(atPath: zipURL.path, contents: nil)
        let handle = try FileHandle(forWritingTo: zipURL)
        defer { try? handle.close() }
        let zip = ZipWriter { try handle.write(contentsOf: $0) }
        try zip.add(textName, data: Data(text.utf8), time: now)
        var failed = 0
        for (i, part) in parts.enumerated() {
            try Task.checkCancellation()
            let compress = !ZipWriter.isCompressed(part.name)
            switch part.source {
            case .data(let data):
                try zip.add(part.name, data: data, time: part.time, compress: compress)
            case .file(let url):
                guard let input = try? FileHandle(forReadingFrom: url) else {
                    failed += 1
                    try zip.add(part.name, data: Data(), time: part.time, compress: compress)
                    continue
                }
                defer { try? input.close() }
                try zip.add(part.name, time: part.time, compress: compress) { write in
                    while let chunk = try input.read(upToCount: 256 * 1024), !chunk.isEmpty { try write(chunk) }
                }
            }
            progress(0.1 + 0.9 * Double(i + 1) / Double(max(1, parts.count)))
        }
        try zip.finish()
        try? handle.synchronize()
        try? FileManager.default.removeItem(at: textURL)
        let size = (try? FileManager.default.attributesOfItem(atPath: zipURL.path)[.size] as? Int64) ?? 0
        progress(1)
        return ChatExportResult(url: zipURL, mime: "application/zip", size: size, missing: missing + failed)
    }

    enum ExportSource {
        case data(Data)
        case file(URL)
    }

    static func exportKind(_ m: ChatMessage) -> ExportKind {
        if m.kind == .system { return .system }
        if m.poll != nil { return .poll }
        if let media = m.media {
            if media.locationRequest != nil { return .locationRequest }
            if media.location != nil { return .location }
            if media.card != nil { return .card }
            if media.voice != nil { return .voice }
            if media.file != nil { return .file }
        }
        return m.hasImage ? .image : .text
    }

    /// Systemnachrichten wie in der App lesbar: Nachrichtendauer, „hat dich als Kontakt hinzugefügt“.
    static func systemText(_ m: ChatMessage, contact: String) -> String {
        if m.text.hasPrefix("timer:") { return ChatExportFormat.timerText(who: m.outgoing ? nil : contact, ms: Int64(m.text.dropFirst(6)) ?? 0) }
        if let origin = ContactRequests.origin(m.text) { return ContactRequests.sentence(origin, name: contact) }
        switch GroupNote.decode(m.text)?.kind {
        case .pinned: return ChatExportFormat.pinnedText(who: contact)
        case .pinnedYou: return ChatExportFormat.pinnedText(who: nil)
        default: return AndroidNote.text(m.text) ?? m.text
        }
    }

    private func exportExtras(_ m: ChatMessage, kind: ExportKind, withMedia: Bool, clock: ExportClock, now: Int64, names: ExportNames, number: Int,
                              add: (String, ExportSource) -> Void) async -> ExportExtras {
        let day = clock.day(m.receivedAt)
        func attach(_ name: String, _ source: ExportSource) -> String {
            let unique = names.unique(name)
            add(unique, source)
            return unique
        }
        switch kind {
        case .image:
            guard withMedia else { return ExportExtras() }
            guard let data = store.image(chat: m.chat, id: m.id) else { return ExportExtras(missing: true) }
            return ExportExtras(attached: attach(ChatExportFormat.attachmentName(kind: .image, number: number, day: day, ext: "jpg"), .data(data)))
        case .voice:
            guard withMedia else { return ExportExtras() }
            if let audio = store.attachment(chat: m.chat, id: m.id, kind: "audio") {
                return ExportExtras(attached: attach(ChatExportFormat.attachmentName(kind: .voice, number: number, day: day, ext: "ogg"), .data(audio)))
            }
            guard let f = m.media?.file, let url = await files.localURL(f.fileId) else { return ExportExtras(missing: true) }
            let ext = ChatExportFormat.extensionOf(name: f.name, mime: f.mime, fallback: "ogg")
            return ExportExtras(attached: attach(ChatExportFormat.attachmentName(kind: .voice, number: number, day: day, ext: ext), .file(url)))
        case .file:
            guard let f = m.media?.file else { return ExportExtras() }
            guard withMedia else { return ExportExtras(fileName: f.name) }
            guard let url = await files.localURL(f.fileId) else { return ExportExtras(missing: true, fileName: f.name) }
            let ext = ChatExportFormat.extensionOf(name: f.name, mime: f.mime, fallback: "bin")
            let name = ChatExportFormat.attachmentName(kind: .file, number: number, day: day, ext: ext, original: f.name, videoNote: f.videoNote, video: f.isVideo)
            return ExportExtras(attached: attach(name, .file(url)), fileName: f.name)
        case .card:
            guard let card = m.media?.card else { return ExportExtras() }
            let readable = m.media?.preview(text: m.text, outgoing: m.outgoing)
            guard withMedia, let content = card.vcard ?? card.ics else { return ExportExtras(card: readable) }
            var label = ChatExportFormat.safeName(readable.map { String($0.drop { !$0.isLetter && !$0.isNumber }) } ?? "", max: 80)
            if label.isEmpty { label = "card" }
            return ExportExtras(attached: attach(label + (card.isContact ? ".vcf" : ".ics"), .data(Data(content.utf8))), card: readable)
        case .poll:
            guard let poll = m.poll else { return ExportExtras() }
            var counts = Array(repeating: 0, count: poll.options.count)
            for vote in m.votes.values {
                for c in Set(vote.choices) where c >= 0 && c < counts.count { counts[c] += 1 }
            }
            let closed = m.pollClosed || (poll.endsAt.map { $0 > 0 && $0 <= now } ?? false)
            return ExportExtras(poll: ExportPoll(options: Array(zip(poll.options, counts)), closed: closed))
        default:
            return ExportExtras()
        }
    }
}
