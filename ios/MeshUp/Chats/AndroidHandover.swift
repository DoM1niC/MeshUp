import AVFoundation
import MeshUpCore
import UIKit
import UniformTypeIdentifiers

/// Was nach einem Android-Backup oder -Umzug nur die Oberfläche erledigen kann: Hintergründe der Chats übernehmen und Fotos und
/// Videos geplanter Nachrichten und Beiträge umwandeln – die App tut das erst beim Senden, dieses iPhone beim Planen.
@MainActor
enum AndroidHandover {
    static func attached(_ m: Messenger, dataDirectory: URL) async {
        takeWallpapers(dataDirectory)
        await m.setRawMediaPreparer(RawMediaPreparation())
    }

    private static func takeWallpapers(_ directory: URL) {
        let prefs = ChatPreferences.shared
        WallpaperHandover.take(dataDirectory: directory) { w, data in
            let image = data.flatMap { UIImage(data: $0) }
            guard data == nil || image.map({ prefs.storeImage($0, for: w.chat) }) == true else { return }
            let wallpaper = Wallpaper(image: image != nil, color: w.color ?? 0, pattern: w.pattern, dim: min(max(w.dim, 0), 80))
            if let chat = w.chat { prefs.setWallpaper(wallpaper, for: chat) } else { prefs.wallpaper = wallpaper }
        }
    }
}

extension AndroidHandover {
    /// Gegenrichtung, beim Umzug auf ein Android-Handy: Hintergründe dieses iPhones und die Sätze zu den Hinweisen im Verlauf.
    static func content() -> MoveAppContent {
        let prefs = ChatPreferences.shared
        func item(_ w: Wallpaper, _ chat: String?) -> MoveAppContent.WallpaperImage {
            MoveAppContent.WallpaperImage(WallpaperHandover(chat: chat, color: w.color == 0 ? nil : w.color, pattern: w.pattern, dim: w.dim),
                                          jpeg: w.image ? try? Data(contentsOf: ChatPreferences.imageURL(chat)) : nil)
        }
        return MoveAppContent(wallpapers: [item(prefs.wallpaper, nil)] + prefs.chatWallpapers.map { item($0.value, $0.key) }) { MessageText.preview($0) }
    }
}

/// Umwandeln wie beim sofortigen Senden (PickedMedia, MediaSendItem.prepare) bzw. wie der Feed-Editor.
struct RawMediaPreparation: RawMediaPreparing {
    func message(_ url: URL, part: ScheduledMedia.Part, quality: String, viewOnce: Bool, anonymous: Bool) async throws -> AlbumItem {
        let chosen = PhotoQuality.Level(rawValue: quality) ?? .medium
        let caption = part.caption ?? ""
        if part.kind == ScheduledMedia.video {
            // „Einmal ansehen“ geht nie als Original.
            let level = viewOnce && chosen == .original ? PhotoQuality.Level.high : chosen
            var draft = try await cut(url, part.clip) { try await VideoEncoder.prepare($0, level: level, caption: caption) }
            if let name = part.name, !name.isEmpty {
                let ext = draft.url.pathExtension
                draft.name = (name as NSString).deletingPathExtension + (ext.isEmpty ? "" : "." + ext)
            }
            return .file(draft)
        }
        if !viewOnce, part.gif && !anonymous || !part.gif && chosen == .original {
            let mime = part.mime ?? UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "image/jpeg"
            let image = await Task.detached { FeedMedia.image(url, side: 480) }.value
            let size = Self.pixels(url)
            return .file(FileDraft(url: url, name: part.name.flatMap { $0.isEmpty ? nil : $0 } ?? url.lastPathComponent, mime: mime, caption: caption,
                                   thumbnail: image.flatMap { PhotoQuality.thumbnail($0) }, width: size.width, height: size.height))
        }
        guard let photo = await Task.detached(operation: { (try? Data(contentsOf: url)).flatMap { PhotoQuality.encode($0, level: viewOnce ? .high : chosen) } }).value else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return .photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption)
    }

    func feedPhotos(_ urls: [URL], high: Bool) async throws -> (images: [(data: Data, width: Int, height: Int)], photos: [FileDraft]) {
        try await Task.detached {
            let limit = high ? FeedRules.previewLimit : FeedRules.imageLimit(urls.count)
            var images = [(data: Data, width: Int, height: Int)]()
            var photos = [FileDraft]()
            for url in urls {
                let data = try Data(contentsOf: url)
                guard let e = FeedPhotos.encode(data, maxBytes: limit) else { throw CocoaError(.fileReadCorruptFile) }
                images.append((e.jpeg, e.width, e.height))
                if high { photos += FeedMedia.highQuality([data]) }
            }
            // „In hoher Qualität“ nur für alle Fotos eines Beitrags oder keins.
            guard !high || photos.count == images.count else {
                FeedMedia.remove(photos.map(\.url))
                throw CocoaError(.fileReadCorruptFile)
            }
            return (images, photos)
        }.value
    }

    func feedVideo(_ url: URL, gif: Bool, clip: (startMs: Int64, endMs: Int64)?) async throws -> FileDraft {
        if gif {
            guard let draft = await Task.detached(operation: { (try? Data(contentsOf: url)).flatMap(FeedMedia.gif) }).value else { throw CocoaError(.fileReadCorruptFile) }
            return draft
        }
        return try await cut(url, clip) { try await FeedMedia.video($0) }
    }

    /// [body] mit dem Ausschnitt [clip] von [url] (ohne: ganz); die Zwischendatei verschwindet, sofern sie nicht das Ergebnis ist.
    private func cut(_ url: URL, _ clip: (startMs: Int64, endMs: Int64)?, _ body: (URL) async throws -> FileDraft) async throws -> FileDraft {
        guard let clip else { return try await body(url) }
        let part = try await VideoTrim.export(url, range: Double(clip.startMs) / 1000...Double(clip.endMs) / 1000)
        do {
            let draft = try await body(part)
            if draft.url != part { FeedMedia.remove([part.deletingLastPathComponent()]) }
            return draft
        } catch {
            FeedMedia.remove([part.deletingLastPathComponent()])
            throw error
        }
    }

    private static func pixels(_ url: URL) -> (width: Int, height: Int) {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let p = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int else { return (0, 0) }
        // Ab Ausrichtung 5 liegt das Bild auf der Seite.
        return (p[kCGImagePropertyOrientation] as? Int ?? 1) >= 5 ? (h, w) : (w, h)
    }
}
