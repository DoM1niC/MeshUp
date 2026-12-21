import CryptoKit
import Foundation
import ImageIO

/// Eigene Emoji der Netze („Custom Emoji“: Steam-Emoticons, Discord-/Matrix-Emoji) – Regeln wie CustomEmojis.kt der App. Im
/// Protokoll steht der Kurzname („:steamhappy:“) im Text, dazu je Stelle ein Bereich mit dem Bild (MessagePayload.emojis,
/// [CustomEmoji]); eine Reaktion trägt das Bild in Reaction.emojiImage, eine Bearbeitung neue Bereiche in Edit.emojis. Alles kommt
/// nur vom Gateway aus Netz-Chats – von MeshUp-Kontakten überliest der Kern es, und er schickt selbst nie welche.
///
/// Beim Empfang ([accept]): Fehlt einem Eintrag das Bild, gilt das des ersten früheren Eintrags derselben Nachricht mit demselben
/// Namen. Ein Bereich liegt ganz im Text (UTF-16), ist mindestens eine Einheit lang, dort steht genau sein Name, er überlappt
/// keinen anderen; höchstens [max] je Nachricht. Das Bild ist PNG (auch APNG), GIF, WebP oder notfalls JPEG, höchstens
/// [maxImageBytes]; lässt es sich nicht dekodieren, fällt der Bereich weg – der Text mit „:name:“ bleibt.
///
/// Gespeichert wird jedes Bild nur einmal, nach Inhalt benannt („<SHA-256 hex>.<endung>“ im Ordner [dir] neben der Datenbank); an
/// der Nachricht stehen die Bereiche als JSON ([Span], Spalte messages.cv_emojis), die Bilder der Reaktionen je Kurzname
/// (messages.cv_reaction_images).
public enum CustomEmojis {
    /// Höchstens so viele je Nachricht (wie die Erwähnungen).
    public static let max = 100
    /// Bild höchstens (wie im Gateway).
    public static let maxImageBytes = 256 * 1024
    /// Name höchstens (UTF-16-Einheiten, samt Doppelpunkten).
    public static let maxName = 100
    /// Längere Seite eines Bildes höchstens (Pixel) – größere sind keine Emoji.
    public static let maxSide = 2048
    /// Ordner neben der Datenbank.
    public static let dir = "emoji"
    /// So hoch wie die Zeile: 1,25 × Schriftgröße (CUSTOM_EMOJI_EM der App).
    public static let lineScale: Double = 1.25

    /// Gespeichertes Emoji an einer Nachricht: Bereich im Rohtext, Name, Datei im Ordner [dir], Maße in Pixeln und ob animiert.
    public struct Span: Decodable, Equatable, Hashable, Sendable {
        public var start: Int
        public var length: Int
        public var name: String
        public var file: String
        public var w: Int
        public var h: Int
        public var animated: Bool

        public init(start: Int, length: Int, name: String, file: String, w: Int = 0, h: Int = 0, animated: Bool = false) {
            self.start = start
            self.length = length
            self.name = name
            self.file = file
            self.w = w
            self.h = h
            self.animated = animated
        }

        public var end: Int { start + length }

        /// Breite zu Höhe, begrenzt auf 1:2 bis 3:1 (unbekannt = quadratisch).
        public var ratio: Double { w > 0 && h > 0 ? Swift.min(Swift.max(Double(w) / Double(h), 0.5), 3) : 1 }

        private enum Keys: String, CodingKey { case start, length, name, file, w, h, animated }

        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: Keys.self)
            start = try c.decode(Int.self, forKey: .start)
            length = try c.decode(Int.self, forKey: .length)
            name = try c.decode(String.self, forKey: .name)
            file = try c.decode(String.self, forKey: .file)
            w = try c.decodeIfPresent(Int.self, forKey: .w) ?? 0
            h = try c.decodeIfPresent(Int.self, forKey: .h) ?? 0
            animated = try c.decodeIfPresent(Bool.self, forKey: .animated) ?? false
        }
    }

    /// Geprüfter Eintrag mit seinem Bild, noch nicht gespeichert; [imageKey] ist bei gleichem Bild gleich (Index des Eintrags,
    /// der es mitbrachte – in der App dasselbe Array).
    public struct Accepted: Equatable, Sendable {
        public var start: Int
        public var length: Int
        public var name: String
        public var image: Data
        public var imageKey: Int
        public var mime: String
        public var animated: Bool
    }

    /// Gespeichertes Bild: Dateiname im Ordner [dir] und Maße in Pixeln.
    public struct Stored: Equatable, Sendable {
        public var file: String
        public var w: Int
        public var h: Int

        public init(file: String, w: Int, h: Int) {
            self.file = file
            self.w = w
            self.h = h
        }
    }

    /// Brauchbarer Name: nicht leer, höchstens [maxName] Einheiten, eine Zeile.
    public static func validName(_ name: String) -> Bool {
        !name.isEmpty && name.utf16.count <= maxName && !name.utf16.contains { $0 == 0x0A || $0 == 0x0D }
    }

    /// Typ eines Bildes, das als Emoji taugt (PNG/APNG, GIF, WebP, notfalls JPEG, höchstens [maxImageBytes]); nil = keins.
    public static func imageMime(_ image: Data?) -> String? {
        guard let image, !image.isEmpty, image.count <= maxImageBytes, let mime = MediaSniffer.imageMime(image) else { return nil }
        return extensions.contains { $0.mime == mime } ? mime : nil
    }

    /// Könnte es laufen? GIF bzw. animiertes WebP laut Kopf (GifMedia.looksAnimated der App); APNG erkennt nur der Absender.
    public static func looksAnimated(_ image: Data) -> Bool {
        let h = [UInt8](image.prefix(32))
        func ascii(_ from: Int, _ s: String) -> Bool { h.count >= from + s.utf8.count && Array(h[from..<(from + s.utf8.count)]) == Array(s.utf8) }
        if ascii(0, "GIF87a") || ascii(0, "GIF89a") { return true }
        return h.count >= 21 && ascii(0, "RIFF") && ascii(8, "WEBP") && ascii(12, "VP8X") && h[20] & 0x02 != 0
    }

    /// Dateiname nach Inhalt: SHA-256 als Hex und die Endung des Typs.
    public static func fileName(_ image: Data, mime: String) -> String {
        SHA256.hash(data: image).map { String(format: "%02x", $0) }.joined() + "." + (extensions.first { $0.mime == mime }?.ext ?? "png")
    }

    /// Ein Dateiname, wie [fileName] ihn bildet (nichts anderes wird gelesen)?
    public static func isFile(_ name: String?) -> Bool {
        guard let name, let dot = name.firstIndex(of: ".") else { return false }
        let hash = name[..<dot]
        let ext = name[name.index(after: dot)...]
        return hash.utf8.count == 64 && hash.utf8.allSatisfy { ($0 >= 0x30 && $0 <= 0x39) || ($0 >= 0x61 && $0 <= 0x66) }
            && extensions.contains { $0.ext == ext }
    }

    /// Typ zur Datei; nil = kein gültiger Name.
    public static func mimeOf(_ file: String?) -> String? {
        guard isFile(file), let file else { return nil }
        return extensions.first { file.hasSuffix("." + $0.ext) }?.mime
    }

    /// Kennung eines Bildes: der Hash ohne Endung.
    public static func idOf(_ file: String) -> String { String(file.prefix { $0 != "." }) }

    /// Kann das Bild laufen (GIF, WebP)? APNG zeigt die App als Standbild.
    public static func canAnimate(_ file: String?) -> Bool { file.map { $0.hasSuffix(".gif") || $0.hasSuffix(".webp") } ?? false }

    /// Empfangene Emoji einer Nachricht prüfen (siehe oben) – ohne zu dekodieren und zu speichern. Nach Lage sortiert, ohne
    /// Überlappung, höchstens [max].
    public static func accept(_ emojis: [CustomEmoji], text: String?, max: Int = CustomEmojis.max) -> [Accepted] {
        guard !emojis.isEmpty, let text, !text.isEmpty else { return [] }
        let units = Array(text.utf16)
        // Bild je Name: das erste, das bis zu einem Eintrag kam. Auch ein Eintrag, der selbst wegfällt, liefert es für später.
        var images = [String: Int]()
        var resolved = [(entry: Int, source: Int)]()
        for (i, e) in emojis.enumerated() {
            let source = e.image != nil ? i : images[e.name]
            if e.image != nil && images[e.name] == nil { images[e.name] = i }
            if let source { resolved.append((i, source)) }
        }
        var mimes = [Int: String]()
        var candidates = [(index: Int, accepted: Accepted)]()
        for (index, r) in resolved.enumerated() {
            let e = emojis[r.entry]
            let source = emojis[r.source]
            guard let image = source.image else { continue }
            let name = Array(e.name.utf16)
            guard validName(e.name), e.start >= 0, e.length >= 1, e.length == name.count, e.start <= units.count - e.length else { continue }
            guard Array(units[e.start..<(e.start + e.length)]) == name else { continue }
            let mime: String
            if let known = mimes[r.source] { mime = known } else if let found = imageMime(image) { mime = found; mimes[r.source] = found } else { continue }
            // Animiert laut Absender oder laut Kopf (GIF, animiertes WebP).
            candidates.append((index, Accepted(start: e.start, length: e.length, name: e.name, image: image, imageKey: r.source, mime: mime,
                                               animated: source.animated || e.animated || looksAnimated(image))))
        }
        var out = [Accepted]()
        for c in candidates.sorted(by: { ($0.accepted.start, $0.index) < ($1.accepted.start, $1.index) }) {
            if let last = out.last, c.accepted.start < last.start + last.length { continue }
            out.append(c.accepted)
            if out.count >= max { break }
        }
        return out
    }

    /// Geprüfte Emoji speichern: [save] legt jedes Bild einmal ab und liefert Datei und Maße – nil (bzw. ein Fehler), wenn es
    /// sich nicht dekodieren lässt; dann fällt der Bereich weg.
    public static func store(_ accepted: [Accepted], save: (Data, String) throws -> Stored?) -> [Span] {
        var saved = [Int: Stored?]()
        return accepted.compactMap { a in
            let s: Stored?
            if let known = saved[a.imageKey] { s = known } else {
                s = try? save(a.image, a.mime)
                saved[a.imageKey] = .some(s)
            }
            return s.map { Span(start: a.start, length: a.length, name: a.name, file: $0.file, w: $0.w, h: $0.h, animated: a.animated) }
        }
    }

    /// Für die Datenbank: JSON wie in der App (Felder in dieser Reihenfolge, Standardwerte weggelassen), nil = keine.
    public static func encode(_ spans: [Span]) -> String? {
        guard !spans.isEmpty else { return nil }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.withoutEscapingSlashes]
        func quoted(_ s: String) -> String { (try? encoder.encode(s)).map { String(decoding: $0, as: UTF8.self) } ?? "\"\"" }
        let items = spans.map { s in
            var fields = ["\"start\":\(s.start)", "\"length\":\(s.length)", "\"name\":" + quoted(s.name), "\"file\":" + quoted(s.file)]
            if s.w != 0 { fields.append("\"w\":\(s.w)") }
            if s.h != 0 { fields.append("\"h\":\(s.h)") }
            if s.animated { fields.append("\"animated\":true") }
            return "{" + fields.joined(separator: ",") + "}"
        }
        return "[" + items.joined(separator: ",") + "]"
    }

    /// Aus der Datenbank; Unlesbares = keine.
    public static func decode(_ text: String?) -> [Span] {
        guard let text, !text.isEmpty, let data = text.data(using: .utf8) else { return [] }
        return (try? JSONDecoder().decode([Span].self, from: data)) ?? []
    }

    /// Zur Anzeige: nur Bereiche, die zum (angezeigten) [text] passen – gültige Datei, ganz im Text, dort der Name, ohne
    /// Überlappung, nach Lage sortiert, höchstens [max].
    public static func clean(_ spans: [Span], text: String?) -> [Span] {
        guard !spans.isEmpty, let text, !text.isEmpty else { return [] }
        let units = Array(text.utf16)
        var out = [Span]()
        for s in spans.sorted(by: { $0.start < $1.start }) {
            let name = Array(s.name.utf16)
            guard isFile(s.file), validName(s.name), s.start >= 0, s.length == name.count, s.start <= units.count - s.length else { continue }
            guard Array(units[s.start..<s.end]) == name else { continue }
            if let last = out.last, s.start < last.end { continue }
            out.append(s)
            if out.count >= max { break }
        }
        return out
    }

    /// Aus der Datenbank direkt zur Anzeige: [decode] und [clean].
    public static func shown(_ encoded: String?, text: String?) -> [Span] {
        guard let encoded, !encoded.isEmpty else { return [] }
        return clean(decode(encoded), text: text)
    }

    /// Bereiche in einem Text, in dem Erwähnungen anders angezeigt werden: [from] = die Erwähnungen im Rohtext, [to] = dieselben
    /// im angezeigten Text. Alles dahinter rückt mit; ein Emoji, das eine Erwähnung überlappt, fällt weg.
    public static func shift(_ spans: [Span], from: [Mention], to: [Mention]) -> [Span] {
        guard !spans.isEmpty, !from.isEmpty else { return spans }
        guard from.count == to.count else { return [] }
        return spans.compactMap { s in
            if from.contains(where: { $0.start < s.end && s.start < $0.start + $0.length }) { return nil }
            var delta = 0
            for i in from.indices where from[i].start + from[i].length <= s.start { delta += to[i].length - from[i].length }
            var moved = s
            moved.start += delta
            return moved
        }
    }

    /// Dateinamen, auf die die Datenbank zeigt (Bereiche als JSON bzw. ein Dateiname) – fürs Aufräumen.
    public static func referencedFiles(_ rows: [String]) -> Set<String> {
        Set(rows.flatMap { isFile($0) ? [$0] : decode($0).map(\.file) })
    }

    /// Text ohne die Bereiche – zum Zählen „nur Emoji?“: jede Stelle wird zu [placeholder].
    public static func replaced(_ text: String, spans: [Span], placeholder: String) -> String {
        guard !spans.isEmpty else { return text }
        let units = Array(text.utf16)
        var out = [UInt16]()
        out.reserveCapacity(units.count)
        var pos = 0
        for s in spans {
            if s.start < pos || s.end > units.count { continue }
            out += units[pos..<s.start]
            out += Array(placeholder.utf16)
            pos = s.end
        }
        out += units[pos...]
        return String(decoding: out, as: UTF16.self)
    }

    /// Wo die Bilder im angezeigten Text stehen (CustomEmojiTextTest der App): je Bereich, dessen Kurzname dort unverändert steht,
    /// Index in [spans] und Stelle in [parsed].display (UTF-16). Liest die Formatierung im Namen eine Markierung (etwa „:_x_:“),
    /// bleibt er Text; Überlappendes und was außerhalb liegt, fällt weg.
    public static func displayRanges(_ parsed: TextFormat.Parsed, spans: [Span]) -> [(index: Int, start: Int, end: Int)] {
        let display = Array(parsed.display.utf16)
        var used = [Bool](repeating: false, count: display.count)
        var out = [(index: Int, start: Int, end: Int)]()
        for (i, e) in spans.enumerated() where e.start >= 0 && e.length > 0 && e.end <= parsed.text.utf16.count {
            let a = parsed.toDisplay(e.start)
            let b = parsed.toDisplay(e.end)
            guard a >= 0, b <= display.count, b - a == e.length, Array(display[a..<b]) == Array(e.name.utf16), !used[a..<b].contains(true) else { continue }
            for k in a..<b { used[k] = true }
            out.append((i, a, b))
        }
        return out
    }

    /// Wie EmojiOnly.count, dazu eigene Emoji ([custom], geprüft, im Rohtext): Jedes zählt wie ein Emoji.
    public static func emojiOnlyCount(_ text: String?, custom: [Span], max: Int = 3) -> Int {
        guard !custom.isEmpty, let text else { return EmojiOnly.count(text, max: max) }
        return EmojiOnly.count(replaced(text, spans: custom, placeholder: "\u{1F600}"), max: max)
    }

    private static let extensions: [(mime: String, ext: String)] = [("image/png", "png"), ("image/gif", "gif"), ("image/webp", "webp"), ("image/jpeg", "jpg")]
}

/// Was das Gateway zusätzlich in Reaktion und Bearbeitung schickt (Reaction.emojiImage, Edit.emojis) – direkt aus dem inneren
/// Inhalt gelesen, damit Payload unverändert bleibt.
enum NetEmojiWire {
    /// Bild einer Reaktion mit eigenem Emoji (Kurzname in emoji); nil = keins.
    static func reactionImage(_ inner: Data) -> Data? {
        guard let o = object(inner, type: "react") else { return nil }
        return try? o.bytes("emojiImage")
    }

    /// Neue Bereiche einer Bearbeitung (leer = keine – die bisherigen fallen weg).
    static func editEmojis(_ inner: Data) -> [CustomEmoji] {
        guard let o = object(inner, type: "edit") else { return [] }
        return (try? CustomEmoji.readList(o.list("emojis"))) ?? []
    }

    private static func object(_ inner: Data, type: String) -> KotlinxObject? {
        guard case .array(let parts)? = try? CBORDecoder.decode(inner), parts.count == 2, case .text(type) = parts[0] else { return nil }
        return try? KotlinxObject(parts[1], context: type)
    }
}

extension Store {
    /// Spalten der eigenen Emoji (messages.cv_emojis: Bereiche als JSON, messages.cv_reaction_images: Kurzname → Datei).
    static let customEmojiMigrations: [(name: String, statements: [String])] = [
        ("chatview.2-emoji", [
            "ALTER TABLE messages ADD COLUMN cv_emojis TEXT",
            "ALTER TABLE messages ADD COLUMN cv_reaction_images TEXT",
        ]),
    ]

    func setCustomEmojis(chat: String, id: String, _ spans: [CustomEmojis.Span]) {
        try? db.execute("UPDATE messages SET cv_emojis = ? WHERE chat = ? AND id = ?", [.optionalText(CustomEmojis.encode(spans)), .text(chat), .text(id)])
    }

    /// Bild zum Kurznamen einer Reaktion merken (das erste bleibt, wie „knownReactionImage“ der App).
    func setReactionImage(chat: String, id: String, emoji: String, file: String) {
        try? db.transaction {
            let r = try db.query("SELECT cv_reaction_images FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]).first
            var map = Store.reactionImages(r?.text("cv_reaction_images"))
            guard map[emoji] == nil else { return }
            map[emoji] = file
            let text = (try? JSONEncoder().encode(map)).map { String(decoding: $0, as: UTF8.self) }
            try db.execute("UPDATE messages SET cv_reaction_images = ? WHERE chat = ? AND id = ?", [.optionalText(text), .text(chat), .text(id)])
        }
    }

    static func reactionImages(_ text: String?) -> [String: String] {
        guard let text, let data = text.data(using: .utf8) else { return [:] }
        return ((try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]).filter { CustomEmojis.isFile($0.value) }
    }

    /// Alle Dateien, auf die noch etwas zeigt (fürs Aufräumen des Ordners).
    func referencedCustomEmojis() -> Set<String> {
        let rows = (try? db.query("SELECT cv_emojis, cv_reaction_images FROM messages WHERE deleted = 0 AND (cv_emojis IS NOT NULL OR cv_reaction_images IS NOT NULL)")) ?? []
        var out = Set<String>()
        for r in rows {
            out.formUnion(CustomEmojis.decode(r.text("cv_emojis")).map(\.file))
            out.formUnion(Store.reactionImages(r.text("cv_reaction_images")).values)
        }
        return out
    }
}

extension Messenger {
    /// Ordner der Bilder eigener Emoji (neben der Datenbank; ohne Datenbank ein eigener im Temp-Ordner).
    public var customEmojiDirectory: URL {
        if let path = configuration.databasePath {
            return URL(fileURLWithPath: path).deletingLastPathComponent().appendingPathComponent(CustomEmojis.dir, isDirectory: true)
        }
        return FileManager.default.temporaryDirectory.appendingPathComponent("meshup-emoji-\(myKey.prefix(16))", isDirectory: true)
    }

    /// Bild eines eigenen Emojis speichern: einmal je Inhalt, vorher geprüft, dass es sich dekodieren lässt (Maße höchstens
    /// [CustomEmojis.maxSide], ein kleines Probebild). nil = unbrauchbar. Liegt es schon da, bekommt die Datei eine frische Zeit.
    func saveCustomEmoji(_ bytes: Data, mime: String) -> CustomEmojis.Stored? {
        guard let source = CGImageSourceCreateWithData(bytes as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int,
              w > 0, h > 0, Swift.max(w, h) <= CustomEmojis.maxSide else { return nil }
        // Probe in klein: Nur der Kopf ließe sich auch bei kaputtem Inhalt lesen.
        let probe: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 32]
        guard CGImageSourceCreateThumbnailAtIndex(source, 0, probe as CFDictionary) != nil else { return nil }
        let name = CustomEmojis.fileName(bytes, mime: mime)
        let fm = FileManager.default
        let dir = customEmojiDirectory
        let file = dir.appendingPathComponent(name)
        if let size = (try? fm.attributesOfItem(atPath: file.path))?[.size] as? Int, size == bytes.count {
            try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
        } else {
            do {
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                // Atomar: Wer gerade dekodiert, sieht nie eine halbe Datei.
                try bytes.write(to: file, options: .atomic)
            } catch { return nil }
        }
        return .init(file: name, w: w, h: h)
    }

    /// Eigene Emoji an einer Nachricht aus einem Netz-Chat (MessagePayload.emojis bzw. Edit.emojis) prüfen, Bilder speichern,
    /// Bereiche merken – leer löscht die bisherigen (eine Bearbeitung ersetzt sie).
    func applyNetCustomEmojis(chat: String, id: String, _ emojis: [CustomEmoji], text: String) {
        let spans = emojis.isEmpty ? [] : CustomEmojis.store(CustomEmojis.accept(emojis, text: text)) { saveCustomEmoji($0, mime: $1) }
        store.setCustomEmojis(chat: chat, id: id, spans)
        if !spans.isEmpty { sweepCustomEmojisIfDue() }
    }

    /// Bild einer Reaktion mit eigenem Emoji (Reaction.emojiImage) speichern und zum Kurznamen merken; Unbrauchbares bleibt weg
    /// (dann gilt ein schon bekanntes Bild desselben Kurznamens an der Nachricht).
    func applyNetReactionImage(chat: String, id: String, emoji: String, image: Data) {
        guard !emoji.isEmpty, let mime = CustomEmojis.imageMime(image), let stored = saveCustomEmoji(image, mime: mime) else { return }
        store.setReactionImage(chat: chat, id: id, emoji: emoji, file: stored.file)
        sweepCustomEmojisIfDue()
    }

    /// Höchstens einmal am Tag aufräumen (beim Speichern neuer Bilder).
    private func sweepCustomEmojisIfDue() {
        let key = "cv_emoji_sweep_at"
        let now = Store.now()
        if let last = store.setting(key).flatMap(Int64.init), now - last < 86_400_000, last <= now { return }
        store.setSetting(key, String(now))
        sweepCustomEmojis()
    }

    /// Bilder im Ordner, auf die nichts mehr zeigt (auch nur gelöschte Nachrichten) und die älter als eine Stunde sind, löschen.
    func sweepCustomEmojis() {
        let fm = FileManager.default
        let dir = customEmojiDirectory
        guard let names = try? fm.contentsOfDirectory(atPath: dir.path), !names.isEmpty else { return }
        let keep = store.referencedCustomEmojis()
        let cutoff = Date().addingTimeInterval(-3600)
        for name in names where !keep.contains(name) {
            let url = dir.appendingPathComponent(name)
            let modified = (try? fm.attributesOfItem(atPath: url.path))?[.modificationDate] as? Date ?? .distantPast
            if modified < cutoff { try? fm.removeItem(at: url) }
        }
    }
}

extension Messenger {
    /// Bearbeitung einer Nachricht im Netz-Chat (vom Absender): neue eigene Emoji (Edit.emojis) ersetzen die bisherigen – nur an
    /// Text bzw. Bildunterschrift (nicht an Karte, Umfrage, Standort, Sticker).
    func applyNetEditEmojis(chat: String, _ m: ChatMessage, inner: Data, text: String) {
        guard m.poll == nil, m.media?.card == nil, m.media?.location == nil, m.media?.sticker == nil else { return }
        applyNetCustomEmojis(chat: chat, id: m.id, NetEmojiWire.editEmojis(inner), text: text)
    }
}
