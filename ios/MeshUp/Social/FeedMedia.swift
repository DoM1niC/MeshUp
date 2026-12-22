import AVFoundation
import ImageIO
import MeshUpCore
import UIKit

/// Videos, GIFs und Fotos in hoher Qualität für eigene Feed-Beiträge vorbereiten (FeedRepository.postVideo/postGif/
/// preparePhotos der App). Die Ergebnisse liegen als temporäre Dateien vor; der Kern kopiert sie beim Posten in seine Ablage.
enum FeedMedia {
    /// Größtes GIF als Datei (GifMedia.MAX_ANIMATED_BYTES).
    static let maxGifBytes = 24 * 1024 * 1024

    /// Video aus der Mediathek: höchstens FeedRules.maxVideoMs (ein längeres wird auf den Anfang gekürzt), dann wie im Chat in
    /// mittlerer Qualität (720p, VideoEncoder) mit Vorschaubild, Maßen und Dauer.
    static func video(_ source: URL) async throws -> FileDraft {
        let asset = AVURLAsset(url: source)
        let duration = try await asset.load(.duration)
        guard duration.seconds * 1000 > Double(FeedRules.maxVideoMs) else { return try await VideoEncoder.prepare(source, level: .medium) }
        let trimmed = try await trim(asset, ms: FeedRules.maxVideoMs)
        defer { remove([trimmed]) }
        return try await VideoEncoder.prepare(trimmed, level: .medium)
    }

    /// Den Anfang ([ms]) ohne Umwandeln herausschneiden.
    private static func trim(_ asset: AVAsset, ms: Int) async throws -> URL {
        guard let session = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else {
            throw MediaError(String(localized: "Video lässt sich nicht umwandeln"))
        }
        let out = FileManager.default.temporaryDirectory.appendingPathComponent("feed-clip-\(UUID().uuidString).mov")
        session.timeRange = CMTimeRange(start: .zero, duration: CMTime(value: CMTimeValue(ms), timescale: 1000))
        if #available(iOS 18, *) {
            try await session.export(to: out, as: .mov)
        } else {
            session.outputURL = out
            session.outputFileType = .mov
            await session.export()
            guard session.status == .completed else { throw session.error ?? MediaError(String(localized: "Video lässt sich nicht umwandeln")) }
        }
        return out
    }

    /// Animiertes GIF (höchstens [maxGifBytes]) als Datei „image/gif“ mit dem ersten Bild als Vorschau – es läuft bei den
    /// Empfängern in Schleife. nil = keine Animation (dann als gewöhnliches Foto).
    static func gif(_ data: Data) -> FileDraft? {
        guard data.count <= maxGifBytes, data.starts(with: Data("GIF8".utf8)),
              let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetCount(source) > 1,
              let first = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("feed-\(UUID().uuidString).gif")
        guard (try? data.write(to: url)) != nil else { return nil }
        return FileDraft(url: url, name: "Feed.gif", mime: FeedRules.gifMime, thumbnail: PhotoQuality.thumbnail(UIImage(cgImage: first)),
                         width: first.width, height: first.height)
    }

    /// „Fotos in hoher Qualität“: je Foto die Datei wie „Hoch“ im Chat (2560 px). Leer, wenn eins nicht taugt.
    static func highQuality(_ photos: [Data]) -> [FileDraft] {
        var out = [FileDraft]()
        for data in photos {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("feed-hq-\(UUID().uuidString).jpg")
            guard let encoded = PhotoQuality.encode(data, level: .high), (try? encoded.jpeg.write(to: url)) != nil else {
                remove(out.map(\.url))
                return []
            }
            out.append(FileDraft(url: url, name: "Feed.jpg", mime: "image/jpeg", width: encoded.width, height: encoded.height))
        }
        return out
    }

    static func remove(_ urls: [URL]) {
        for url in urls { try? FileManager.default.removeItem(at: url) }
    }

    /// Bild aus einer Datei, für die Anzeige verkleinert (längste Seite höchstens [side] px) – volle Fotos bleiben so klein im
    /// Speicher; GIFs als Animation.
    static func image(_ url: URL, side: CGFloat) -> UIImage? {
        CGImageSourceCreateWithURL(url as CFURL, nil).flatMap { image($0, side: side) }
    }

    static func image(_ data: Data, side: CGFloat) -> UIImage? {
        CGImageSourceCreateWithData(data as CFData, nil).flatMap { image($0, side: side) }
    }

    private static func image(_ source: CGImageSource, side: CGFloat) -> UIImage? {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: side,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    /// Alle Bilder eines GIFs mit ihren Pausen als Animation (höchstens [side] px).
    static func animation(_ url: URL, side: CGFloat = 720) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let count = min(CGImageSourceGetCount(source), 300)
        guard count > 1 else { return image(url, side: side) }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: side,
        ]
        var frames = [UIImage]()
        var total = 0.0
        for i in 0..<count {
            guard let cg = CGImageSourceCreateThumbnailAtIndex(source, i, options as CFDictionary) else { continue }
            frames.append(UIImage(cgImage: cg))
            let props = CGImageSourceCopyPropertiesAtIndex(source, i, nil) as? [CFString: Any]
            let gif = props?[kCGImagePropertyGIFDictionary] as? [CFString: Any]
            let delay = (gif?[kCGImagePropertyGIFUnclampedDelayTime] as? Double) ?? (gif?[kCGImagePropertyGIFDelayTime] as? Double) ?? 0.1
            total += delay < 0.02 ? 0.1 : delay
        }
        return UIImage.animatedImage(with: frames, duration: total)
    }
}
