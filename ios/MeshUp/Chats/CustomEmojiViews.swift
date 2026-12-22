import ImageIO
import MeshUpCore
import SwiftUI
import UIKit

/*
 * Eigene Emoji der Netze (Steam-Emoticons, Discord-/Matrix-Emoji – Regeln in MeshUpCore/Chats/CustomEmojis.swift) in der App
 * (CustomEmojiViews.kt): als Bild in Zeilenhöhe im Text, groß wie bei „nur Emoji“ und in Reaktionen. Fehlt ein Bild oder lässt es
 * sich nicht lesen, steht wieder der Kurzname „:name:“ da. Animierte (GIF, WebP) zeigt iOS als Standbild.
 */

/// Markiert im AttributedString von ChatText.attributed die Zeichen eines eigenen Emojis (Wert: Index des Bereichs).
enum CustomEmojiAttribute: AttributedStringKey {
    typealias Value = Int
    static let name = "meshup.customEmoji"
}

/// Geladene Bilder eigener Emoji: je Datei und Größe einmal verkleinert, klein gehalten; was sich nicht laden ließ, merkt es sich.
@MainActor
final class CustomEmojiImages {
    static let shared = CustomEmojiImages()

    private let cache = NSCache<NSString, UIImage>()
    private var failed = Set<String>()
    private var directory: URL?

    private init() {
        cache.totalCostLimit = 6 * 1024 * 1024
    }

    private func key(_ file: String, _ size: CGSize) -> NSString { "\(file)@\(Int(size.width * 10))x\(Int(size.height * 10))" as NSString }

    func cached(_ file: String, size: CGSize) -> UIImage? { cache.object(forKey: key(file, size)) }

    func failed(_ file: String) -> Bool { failed.contains(file) }

    /// Bild [file] in [size] Punkten (Seitenverhältnis wie das Bild, eingepasst); nil = fehlt bzw. unlesbar.
    func load(_ file: String, size: CGSize, scale: CGFloat) async -> UIImage? {
        if let hit = cached(file, size: size) { return hit }
        guard CustomEmojis.isFile(file), !failed.contains(file) else { return nil }
        if directory == nil { directory = await AppModel.shared.messenger?.customEmojiDirectory }
        guard let url = directory?.appendingPathComponent(file) else { return nil }
        let image = await Task.detached(priority: .utility) { CustomEmojiImages.render(url, size: size, scale: scale) }.value
        guard let image else {
            failed.insert(file)
            return nil
        }
        cache.setObject(image, forKey: key(file, size), cost: Int(size.width * size.height * scale * scale * 4))
        return image
    }

    /// Erstes Bild (bei GIF, WebP, APNG das erste), eingepasst in [size].
    nonisolated private static func render(_ url: URL, size: CGSize, scale: CGFloat) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let longest = max(size.width, size.height) * scale
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                                        kCGImageSourceThumbnailMaxPixelSize: max(8, Int(longest.rounded(.up)))]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        let w = CGFloat(cg.width), h = CGFloat(cg.height)
        guard w > 0, h > 0 else { return nil }
        let fit = min(size.width / w, size.height / h)
        let drawn = CGSize(width: w * fit, height: h * fit)
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in
            UIImage(cgImage: cg).draw(in: CGRect(x: (size.width - drawn.width) / 2, y: (size.height - drawn.height) / 2, width: drawn.width, height: drawn.height))
        }
    }

    /// Leerer Platz in [size], solange das Bild lädt (die Zeile springt dann nicht).
    func placeholder(_ size: CGSize, scale: CGFloat) -> UIImage {
        let k = "placeholder@\(Int(size.width * 10))x\(Int(size.height * 10))" as NSString
        if let hit = cache.object(forKey: k) { return hit }
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: size, format: format).image { _ in }
        cache.setObject(image, forKey: k, cost: 1)
        return image
    }
}

/// Maße eines eigenen Emojis in einer Zeile der Schriftgröße [pointSize]: 1,25 × Schrift hoch, Seitenverhältnis wie das Bild.
private func emojiSize(_ span: CustomEmojis.Span, pointSize: CGFloat) -> CGSize {
    let h = (pointSize * CustomEmojis.lineScale).rounded()
    return CGSize(width: (h * span.ratio).rounded(), height: h)
}

/// Bild im Text, mittig zur Zeile; VoiceOver liest den Kurznamen.
private func emojiText(_ image: UIImage, name: String, font: UIFont) -> Text {
    let offset = (font.ascender + font.descender) / 2 - image.size.height / 2
    let picture = image.cgImage.map { Image($0, scale: image.scale, orientation: .up, label: Text(verbatim: name)) } ?? Image(uiImage: image)
    return Text(picture).baselineOffset(offset)
}

/// Teile zu einem Text zusammensetzen (ohne `+`, ohne Eintrag im String-Katalog).
private func joined(_ parts: [Text]) -> Text {
    var interpolation = LocalizedStringKey.StringInterpolation(literalCapacity: 0, interpolationCount: parts.count)
    for p in parts { interpolation.appendInterpolation(p) }
    return Text(LocalizedStringKey(stringInterpolation: interpolation))
}

/// Text einer Nachricht in der Blase: wie bisher ChatText.attributed, eigene Emoji eines Netzes als Bild.
struct MessageBodyText: View {
    let message: ChatMessage
    let myKey: String
    var highlight: String?
    var accent: Color?
    var memberLinks = false
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.displayScale) private var scale
    @State private var images = [String: UIImage]()
    @State private var failed = Set<String>()

    private var spans: [CustomEmojis.Span] { message.customEmojis.filter { !failed.contains($0.file) } }

    var body: some View {
        let attributed = ChatText.attributed(message.text, mentions: message.mentions, myKey: myKey, highlight: highlight, accent: accent,
                                             memberLinks: memberLinks, emojis: spans)
        if spans.isEmpty {
            Text(attributed)
        } else {
            let font = UIFont.preferredFont(forTextStyle: .body, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(typeSize)))
            composed(attributed, font: font)
                .task(id: TaskKey(spans: spans, pointSize: font.pointSize)) { await load(font.pointSize) }
        }
    }

    private struct TaskKey: Equatable {
        let spans: [CustomEmojis.Span]
        let pointSize: CGFloat
    }

    private func composed(_ attributed: AttributedString, font: UIFont) -> Text {
        let list = spans
        var parts = [Text]()
        for (index, range) in attributed.runs[CustomEmojiAttribute.self] {
            if let index, index < list.count {
                let s = list[index]
                let size = emojiSize(s, pointSize: font.pointSize)
                let image = images[s.file] ?? CustomEmojiImages.shared.cached(s.file, size: size) ?? CustomEmojiImages.shared.placeholder(size, scale: scale)
                parts.append(emojiText(image, name: s.name, font: font))
            } else {
                parts.append(Text(AttributedString(attributed[range])))
            }
        }
        return joined(parts)
    }

    private func load(_ pointSize: CGFloat) async {
        for s in spans where images[s.file] == nil {
            if let image = await CustomEmojiImages.shared.load(s.file, size: emojiSize(s, pointSize: pointSize), scale: scale) {
                images[s.file] = image
            } else {
                failed.insert(s.file)
            }
        }
    }
}

/// „Nur Emoji“ mit eigenen Emoji eines Netzes: groß, die Bilder in der Größe der Schrift.
struct BigCustomEmojiText: View {
    let text: String
    let spans: [CustomEmojis.Span]
    let pointSize: CGFloat
    @Environment(\.displayScale) private var scale
    @State private var images = [String: UIImage]()
    @State private var failed = Set<String>()

    var body: some View {
        let font = UIFont.systemFont(ofSize: pointSize)
        composed(font: font)
            .task(id: spans) {
                for s in spans where images[s.file] == nil {
                    if let image = await CustomEmojiImages.shared.load(s.file, size: emojiSize(s, pointSize: pointSize), scale: scale) {
                        images[s.file] = image
                    } else {
                        failed.insert(s.file)
                    }
                }
            }
    }

    /// Ohne Leerraum außen; die Bereiche rücken mit (emojiOnlyText der App).
    private func composed(font: UIFont) -> Text {
        let units = Array(text.utf16)
        func blank(_ u: UInt16) -> Bool { Unicode.Scalar(u)?.properties.isWhitespace ?? false }
        let lead = units.firstIndex { !blank($0) } ?? 0
        var trail = units.count
        while trail > lead, blank(units[trail - 1]) { trail -= 1 }
        var parts = [Text]()
        var pos = lead
        for s in spans.sorted(by: { $0.start < $1.start }) where s.start >= pos && s.end <= trail {
            if s.start > pos { parts.append(Text(verbatim: String(decoding: units[pos..<s.start], as: UTF16.self))) }
            let size = emojiSize(s, pointSize: pointSize)
            if failed.contains(s.file) {
                parts.append(Text(verbatim: s.name))
            } else {
                let image = images[s.file] ?? CustomEmojiImages.shared.cached(s.file, size: size) ?? CustomEmojiImages.shared.placeholder(size, scale: scale)
                parts.append(emojiText(image, name: s.name, font: font))
            }
            pos = s.end
        }
        if trail > pos { parts.append(Text(verbatim: String(decoding: units[pos..<trail], as: UTF16.self))) }
        return joined(parts).font(.system(size: pointSize))
    }
}

/// Eine Reaktion in der Leiste unter der Blase: eigenes Emoji eines Netzes als Bild ([image], Datei im Emoji-Ordner; VoiceOver
/// liest den Kurznamen), sonst das Emoji als Text wie bisher – mit Anzahl ab zwei.
struct ReactionGlyph: View {
    let emoji: String
    let count: Int
    var image: String?
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.displayScale) private var scale
    @State private var loaded: UIImage?
    @State private var failed = false

    var body: some View {
        if let image, CustomEmojis.isFile(image), !failed {
            let font = UIFont.preferredFont(forTextStyle: .footnote, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(typeSize)))
            let side = (font.pointSize * CustomEmojis.lineScale).rounded()
            let size = CGSize(width: side, height: side)
            HStack(spacing: 1) {
                Image(uiImage: loaded ?? CustomEmojiImages.shared.cached(image, size: size) ?? CustomEmojiImages.shared.placeholder(size, scale: scale))
                    .accessibilityLabel(Text(verbatim: emoji))
                if count > 1 { Text(verbatim: "\(count)").font(.footnote) }
            }
            .task(id: image) {
                loaded = await CustomEmojiImages.shared.load(image, size: size, scale: scale)
                failed = loaded == nil
            }
        } else {
            Text(count > 1 ? "\(emoji)\(count)" : emoji).font(.footnote)
        }
    }
}
