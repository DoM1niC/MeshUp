import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Fotos in Chat-Benachrichtigungen (notifications/NotificationImages.kt): wie bei WhatsApp aufgeklappt groß unter dem Namen.
/// Statt der Originaldatei geht eine verkleinerte, richtig gedrehte Kopie hinaus (UNNotificationAttachment verschiebt sie in
/// seinen eigenen Speicher – daher je Benachrichtigung eine neue Datei). Kopien, die liegen geblieben sind, räumt jedes neue
/// Bild nach ein paar Tagen weg.
public enum NotificationImages {
    /// Lange Seite höchstens so groß – mehr zeigt keine Benachrichtigung.
    public static let maxSide = 1080
    static let keepSeconds: TimeInterval = 3 * 24 * 3600

    /// Woher das Bild kommt: aus der Datenbank (Fotos) bzw. als Datei (als Datei geschickte Fotos – nie ganz in den Speicher).
    public enum Source: Sendable {
        case data(Data)
        case file(URL)
    }

    /// Dateiname der Kopie: Nachricht (nur Buchstaben, Ziffern und Bindestrich) und ein Zufallsteil.
    static func fileName(messageId: String, png: Bool) -> String {
        let stem = String(messageId.filter { ($0.isLetter || $0.isNumber || $0 == "-") && $0.isASCII }.prefix(64))
        return "\(stem.isEmpty ? "m" : stem)_\(UUID().uuidString.prefix(8).lowercased()).\(png ? "png" : "jpg")"
    }

    /// Kopie für die Nachricht [messageId] in [directory]; nil, wenn es kein lesbares Bild ist.
    public static func prepare(_ source: Source, messageId: String, directory: URL) -> URL? {
        let options = [kCGImageSourceShouldCache: false] as CFDictionary
        let imageSource: CGImageSource?
        switch source {
        case .data(let data): imageSource = CGImageSourceCreateWithData(data as CFData, options)
        case .file(let url): imageSource = CGImageSourceCreateWithURL(url as CFURL, options)
        }
        guard let imageSource, CGImageSourceGetCount(imageSource) > 0,
              let image = CGImageSourceCreateThumbnailAtIndex(imageSource, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  // EXIF-Drehung gleich anwenden: Die Benachrichtigung zeigt das Bild so, wie es im Chat steht.
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: maxSide,
                  kCGImageSourceShouldCacheImmediately: true,
              ] as CFDictionary) else { return nil }
        let png = hasAlpha(image)
        let fm = FileManager.default
        try? fm.createDirectory(at: directory, withIntermediateDirectories: true)
        clean(directory)
        let target = directory.appendingPathComponent(fileName(messageId: messageId, png: png))
        let type = (png ? UTType.png : UTType.jpeg).identifier as CFString
        guard let destination = CGImageDestinationCreateWithURL(target as CFURL, type, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, png ? nil : [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else {
            try? fm.removeItem(at: target)
            return nil
        }
        return target
    }

    static func hasAlpha(_ image: CGImage) -> Bool {
        switch image.alphaInfo {
        case .none, .noneSkipFirst, .noneSkipLast: return false
        default: return true
        }
    }

    /// Liegengebliebene Kopien (älter als ein paar Tage) löschen.
    static func clean(_ directory: URL, now: Date = Date()) {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        for file in files {
            let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? now
            if now.timeIntervalSince(modified) > keepSeconds { try? fm.removeItem(at: file) }
        }
    }
}

extension Messenger {
    /// Foto einer empfangenen Nachricht für ihre Benachrichtigung (Notifier.notificationImage): Fotos selbst und als Datei
    /// geschickte Fotos (ganz da: die Datei, sonst ihre Vorschau). Nie bei eigenen, gelöschten und „Einmal ansehen“-Nachrichten,
    /// Stickern (das durchsichtige Bild stünde schwarz hinterlegt da), Videos, Videonotizen und anderen Dateien.
    func notificationImageSource(_ m: ChatMessage) async -> NotificationImages.Source? {
        guard !m.outgoing, !m.deleted, m.media?.viewOnce == nil, m.media?.sticker == nil else { return nil }
        if m.hasImage { return store.image(chat: m.chat, id: m.id).map { .data($0) } }
        guard let f = m.media?.file, f.isImage, !f.videoNote, !f.isVideo else { return nil }
        if let url = await fileURL(of: m), FileManager.default.fileExists(atPath: url.path) { return .file(url) }
        return f.thumbnail ? thumbnail(of: m).map { .data($0) } : nil
    }

    /// Verkleinerte, richtig gedrehte Kopie des Fotos der Nachricht [messageId] in [chat] für ihre Benachrichtigung (in
    /// [directory]); nil = ohne Bild.
    public func notificationImage(chat: String, messageId: String, directory: URL) async -> URL? {
        guard let m = store.message(messageId, chat: chat), let source = await notificationImageSource(m) else { return nil }
        return NotificationImages.prepare(source, messageId: messageId, directory: directory)
    }
}
