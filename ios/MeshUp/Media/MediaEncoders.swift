import AVFoundation
import CoreTransferable
import Foundation
import MeshUpCore
import UIKit
import UniformTypeIdentifiers

/// Fotoqualität wie die App (MediaFiles, seit 2026-10-02): LOW 1280 px q72 ≤200 KiB, MEDIUM 1600 px q82 ≤350 KiB,
/// HIGH 2560 px q90 ≤400 KiB – Seite und Qualität sinken, bis es passt; EXIF fällt beim Neukodieren weg. ORIGINAL = als Datei.
enum PhotoQuality {
    enum Level: String, CaseIterable, Sendable {
        case low, medium, high, original

        var title: String {
            switch self {
            case .low: return String(localized: "Niedrig")
            case .medium: return String(localized: "Standard")
            case .high: return String(localized: "Hoch")
            case .original: return String(localized: "Original (als Datei)")
            }
        }

        var maxSide: CGFloat { self == .low ? 1280 : (self == .high ? 2560 : 1600) }
        var quality: CGFloat { self == .low ? 0.72 : (self == .high ? 0.90 : 0.82) }
        var maxBytes: Int { self == .low ? 200 * 1024 : (self == .high ? 400 * 1024 : 350 * 1024) }
    }

    struct Encoded: Sendable {
        let jpeg: Data
        let width: Int
        let height: Int
    }

    static func encode(_ data: Data, level: Level) -> Encoded? {
        guard let source = UIImage(data: data) else { return nil }
        return encode(source, level: level == .original ? .high : level)
    }

    static func encode(_ source: UIImage, level: Level) -> Encoded? {
        var side = level.maxSide
        var quality = level.quality
        while true {
            let scale = min(1, side / max(source.size.width, source.size.height))
            let size = CGSize(width: (source.size.width * scale).rounded(), height: (source.size.height * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let image = UIGraphicsImageRenderer(size: size, format: format).image { _ in source.draw(in: CGRect(origin: .zero, size: size)) }
            guard let jpeg = image.jpegData(compressionQuality: quality) else { return nil }
            if jpeg.count <= level.maxBytes || (quality <= 0.5 && side <= 800) {
                return Encoded(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
            }
            if quality > 0.5 { quality -= 0.08 } else { side *= 0.8 }
        }
    }

    /// Vorschaubild für Datei-Angebote: längste Seite höchstens [side] px, JPEG q70 (MediaCompressor.thumbnail).
    static func thumbnail(_ image: UIImage, side: CGFloat = 480, quality: CGFloat = 0.7) -> Data? {
        let scale = min(1, side / max(image.size.width, image.size.height))
        let size = CGSize(width: max(1, (image.size.width * scale).rounded()), height: max(1, (image.size.height * scale).rounded()))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
            .jpegData(compressionQuality: quality)
    }
}

/// Video aus der Mediathek als Datei (Transferable lädt es in eine temporäre Kopie).
struct PickedMovie: Transferable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .movie) { movie in
            SentTransferredFile(movie.url)
        } importing: { received in
            let target = FileManager.default.temporaryDirectory.appendingPathComponent("pick-\(UUID().uuidString)")
                .appendingPathExtension(received.file.pathExtension.isEmpty ? "mov" : received.file.pathExtension)
            try FileManager.default.copyItem(at: received.file, to: target)
            return PickedMovie(url: target)
        }
    }
}

/// Videos senden (MediaCompressor der App): H.264/AAC in MP4, nach Qualität verkleinert (LOW 480p, MEDIUM 720p, HIGH 1080p),
/// Vorschaubild aus dem ersten Bild (≤480 px, JPEG q70), Maße samt Drehung, Dauer. ORIGINAL schickt die Datei unverändert.
/// Videonotiz: quadratisch 480 × 480, höchstens 60 s.
enum VideoEncoder {
    /// Umwandeln läuft weiter, wenn man die App kurz verlässt (iOS gibt dafür begrenzt Zeit, meist etwa 30 s).
    /// [progress]: 0…1, solange umgewandelt wird.
    static func prepare(_ source: URL, level: PhotoQuality.Level, caption: String = "", videoNote: Bool = false,
                        progress: (@Sendable (Double) -> Void)? = nil) async throws -> FileDraft {
        try await BackgroundTime.run("Video umwandeln") {
            try await prepareNow(source, level: level, caption: caption, videoNote: videoNote, progress: progress)
        }
    }

    private static func prepareNow(_ source: URL, level: PhotoQuality.Level, caption: String, videoNote: Bool,
                                   progress: (@Sendable (Double) -> Void)?) async throws -> FileDraft {
        let asset = AVURLAsset(url: source)
        let duration = try await asset.load(.duration)
        let durationMs = Int(duration.seconds * 1000)
        guard let track = try await asset.loadTracks(withMediaType: .video).first else { throw MediaError(String(localized: "Kein Video")) }
        let natural = try await track.load(.naturalSize)
        let transform = try await track.load(.preferredTransform)
        let shown = natural.applying(transform)
        var width = Int(abs(shown.width).rounded())
        var height = Int(abs(shown.height).rounded())
        let thumb = await thumbnail(asset)
        let base = (source.deletingPathExtension().lastPathComponent.hasPrefix("pick-") ? "video" : source.deletingPathExtension().lastPathComponent)
        if videoNote {
            guard durationMs <= 60_000 else { throw MediaError(String(localized: "Videonotizen sind höchstens eine Minute lang")) }
            let out = try await export(asset, preset: AVAssetExportPreset960x540, square: (track, natural, transform), progress: progress)
            return FileDraft(url: out, name: "videonotiz.mp4", mime: "video/mp4", caption: "", thumbnail: thumb, width: 480, height: 480,
                             durationMs: durationMs, videoNote: true)
        }
        if level == .original {
            let ext = source.pathExtension.lowercased()
            let mime = UTType(filenameExtension: ext)?.preferredMIMEType ?? "video/quicktime"
            return FileDraft(url: source, name: "\(base).\(ext.isEmpty ? "mov" : ext)", mime: mime, caption: caption, thumbnail: thumb,
                             width: width, height: height, durationMs: durationMs)
        }
        let preset: String
        let shortSide: CGFloat
        switch level {
        case .low: (preset, shortSide) = (AVAssetExportPreset640x480, 480)
        case .high: (preset, shortSide) = (AVAssetExportPreset1920x1080, 1080)
        default: (preset, shortSide) = (AVAssetExportPreset1280x720, 720)
        }
        let out = try await export(asset, preset: preset, square: nil, progress: progress)
        let short = CGFloat(min(width, height))
        if short > shortSide {
            let scale = shortSide / short
            width = Int((CGFloat(width) * scale).rounded())
            height = Int((CGFloat(height) * scale).rounded())
        }
        return FileDraft(url: out, name: "\(base).mp4", mime: "video/mp4", caption: caption, thumbnail: thumb, width: width, height: height,
                         durationMs: durationMs)
    }

    static func thumbnail(_ asset: AVAsset) async -> Data? {
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 480, height: 480)
        guard let image = try? await generator.image(at: .zero).image else { return nil }
        return PhotoQuality.thumbnail(UIImage(cgImage: image))
    }

    /// Umwandeln nach [out] (MP4) und den Fortschritt melden.
    static func run(_ session: AVAssetExportSession, to out: URL, progress: (@Sendable (Double) -> Void)?) async throws {
        if #available(iOS 18, *) {
            let watch = progress.map { report in
                let states = session.states(updateInterval: 0.25)
                return Task { for await s in states { if case .exporting(let p) = s { report(p.fractionCompleted) } } }
            }
            defer { watch?.cancel() }
            try await session.export(to: out, as: .mp4)
        } else {
            session.outputURL = out
            session.outputFileType = .mp4
            // Bis iOS 17 nur abfragbar; die Sitzung ist dafür gedacht, während sie läuft gelesen zu werden.
            nonisolated(unsafe) let running = session
            let watch = progress.map { report in
                Task { while !Task.isCancelled { report(Double(running.progress)); try? await Task.sleep(for: .milliseconds(250)) } }
            }
            defer { watch?.cancel() }
            await session.export()
            guard session.status == .completed else { throw session.error ?? MediaError(String(localized: "Video lässt sich nicht umwandeln")) }
        }
    }

    private static func export(_ asset: AVAsset, preset: String, square: (AVAssetTrack, CGSize, CGAffineTransform)?,
                               progress: (@Sendable (Double) -> Void)?) async throws -> URL {
        guard let session = AVAssetExportSession(asset: asset, presetName: preset) else { throw MediaError(String(localized: "Video lässt sich nicht umwandeln")) }
        let out = FileManager.default.temporaryDirectory.appendingPathComponent("video-\(UUID().uuidString).mp4")
        session.shouldOptimizeForNetworkUse = true
        if let (track, natural, transform) = square {
            // Mitte als Quadrat, auf 480 × 480 gebracht.
            let shown = natural.applying(transform)
            let side = min(abs(shown.width), abs(shown.height))
            let scale = 480 / side
            let composition = AVMutableVideoComposition()
            composition.renderSize = CGSize(width: 480, height: 480)
            composition.frameDuration = CMTime(value: 1, timescale: 30)
            let instruction = AVMutableVideoCompositionInstruction()
            instruction.timeRange = CMTimeRange(start: .zero, duration: try await asset.load(.duration))
            let layer = AVMutableVideoCompositionLayerInstruction(assetTrack: track)
            let dx = (abs(shown.width) - side) / 2
            let dy = (abs(shown.height) - side) / 2
            let t = transform.concatenating(CGAffineTransform(translationX: -dx, y: -dy)).concatenating(CGAffineTransform(scaleX: scale, y: scale))
            layer.setTransform(t, at: .zero)
            instruction.layerInstructions = [layer]
            composition.instructions = [instruction]
            session.videoComposition = composition
        }
        try await run(session, to: out, progress: progress)
        return out
    }
}

/// Musik und andere Tondateien: Dauer, Cover als Vorschaubild (384 px, JPEG q80; AudioFiles der App). Maße bleiben 0.
enum AudioFileInfo {
    static func prepare(_ url: URL, name: String, mime: String) async -> FileDraft {
        let asset = AVURLAsset(url: url)
        let duration = (try? await asset.load(.duration))?.seconds ?? 0
        var cover: Data?
        if let items = try? await asset.load(.commonMetadata),
           let art = AVMetadataItem.metadataItems(from: items, filteredByIdentifier: .commonIdentifierArtwork).first,
           let data = try? await art.load(.dataValue), let image = UIImage(data: data) {
            cover = PhotoQuality.thumbnail(image, side: 384, quality: 0.8)
        }
        return FileDraft(url: url, name: name, mime: mime, thumbnail: cover, durationMs: duration.isFinite ? Int(duration * 1000) : 0)
    }

    /// Titel und Interpret aus den Tags (für die Anzeige beim Empfänger); ohne Interpret der des Albums.
    static func titleAndArtist(_ url: URL) async -> (title: String?, artist: String?) {
        let asset = AVURLAsset(url: url)
        guard let items = try? await asset.load(.commonMetadata) else { return (nil, nil) }
        func text(_ items: [AVMetadataItem], _ ids: [AVMetadataIdentifier]) async -> String? {
            for id in ids {
                guard let item = AVMetadataItem.metadataItems(from: items, filteredByIdentifier: id).first, let value = try? await item.load(.stringValue) else { continue }
                let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
                if !clean.isEmpty { return clean }
            }
            return nil
        }
        let title = await text(items, [.commonIdentifierTitle])
        if let artist = await text(items, [.commonIdentifierArtist]) { return (title, artist) }
        guard let all = try? await asset.load(.metadata) else { return (title, nil) }
        return (title, await text(all, [.id3MetadataBand, .iTunesMetadataAlbumArtist]))
    }
}

/// Datei aus „Dokumente“ für das Senden vorbereiten: Kopie im temporären Ordner (der Zugriff auf das Original endet), MIME-Typ
/// nach der Endung; Bilder und Videos mit Vorschaubild, Musik mit Cover und Dauer.
enum DocumentFiles {
    static func prepare(_ picked: URL) async -> FileDraft? {
        let scoped = picked.startAccessingSecurityScopedResource()
        defer { if scoped { picked.stopAccessingSecurityScopedResource() } }
        let name = picked.lastPathComponent
        let target = FileManager.default.temporaryDirectory.appendingPathComponent("doc-\(UUID().uuidString)", isDirectory: true)
            .appendingPathComponent(name)
        do {
            try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            try FileManager.default.copyItem(at: picked, to: target)
        } catch {
            return nil
        }
        let type = UTType(filenameExtension: picked.pathExtension)
        let mime = type?.preferredMIMEType ?? "application/octet-stream"
        if type?.conforms(to: .audio) == true { return await AudioFileInfo.prepare(target, name: name, mime: mime) }
        if type?.conforms(to: .movie) == true, let draft = try? await VideoEncoder.prepare(target, level: .original) {
            return FileDraft(url: target, name: name, mime: mime, thumbnail: draft.thumbnail, width: draft.width, height: draft.height,
                             durationMs: draft.durationMs)
        }
        if type?.conforms(to: .image) == true, let image = UIImage(contentsOfFile: target.path) {
            return FileDraft(url: target, name: name, mime: mime, thumbnail: PhotoQuality.thumbnail(image), width: Int(image.size.width * image.scale),
                             height: Int(image.size.height * image.scale))
        }
        return FileDraft(url: target, name: name, mime: mime)
    }
}

/// Zusätzliche Zeit im Hintergrund für eine laufende Arbeit (wie der Vordergrunddienst der App beim Umwandeln, nur
/// so lange, wie iOS sie gewährt). performExpiringActivity geht auch in der Teilen-Erweiterung.
enum BackgroundTime {
    static func run<T>(_ name: String, _ work: () async throws -> T) async rethrows -> T {
        let done = DispatchSemaphore(value: 0)
        ProcessInfo.processInfo.performExpiringActivity(withReason: name) { expired in
            // Der Block hält die Aktivität, bis die Arbeit fertig ist; läuft die Zeit ab, kommt er mit expired = true.
            if !expired { done.wait() }
        }
        defer { done.signal() }
        return try await work()
    }
}
