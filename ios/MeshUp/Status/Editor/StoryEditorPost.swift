import AVFoundation
import CoreImage
import MeshUpCore
import UIKit

/// Was der Status-Editor zum Posten abgibt: fertiges Foto (Ebenen schon eingebrannt) bzw. Video mit Ausschnitt und dem
/// durchsichtigen Bild der Ebenen; Bildunterschrift ungekürzt samt Erwähnungen (Messenger.postStory kürzt und rückt mit).
struct StoryEditorOutput: @unchecked Sendable {
    enum Media {
        case photo(UIImage)
        case video(URL, clip: ClosedRange<Double>?, overlay: CGImage?)
    }

    var media: Media
    var caption: String
    var mentions: [Mention]
    /// „Auch als WhatsApp-Status“.
    var alsoNet: Bool
}

/// Posten aus dem Editor – in der App und in der Teilen-Erweiterung „Als Status teilen“ gleich (StoryRepository.postImage bzw.
/// postVideo der App): Foto wie MediaFiles.encodeStory, Video auf 720p mit eingebrannten Ebenen, Linkvorschau zur Bildunterschrift.
enum StoryEditorPost {
    /// Postet [out] als eigenen Status; liefert seine ID. [progress]: 0…1 beim Umwandeln eines Videos.
    static func post(_ out: StoryEditorOutput, with m: Messenger, progress: (@Sendable (Double) -> Void)? = nil) async throws -> String {
        let shown = out.caption.trimmingCharacters(in: .whitespacesAndNewlines)
        let caption = shown.isEmpty ? nil : out.caption
        let link = shown.isEmpty ? nil : await LinkPreviews.fetch(for: shown)
        switch out.media {
        case .photo(let image):
            let photo = Photo(image: image)
            guard let encoded = await Task.detached(operation: { encode(photo.image) }).value else {
                throw MediaError(String(localized: "Status konnte nicht gesendet werden"))
            }
            var draft = StoryDraft.photo(encoded.jpeg, width: encoded.width, height: encoded.height, caption: caption, link: link)
            draft.mentions = out.mentions
            return try await m.postStory(draft)
        case .video(let url, let clip, let overlay):
            let file = try await prepareVideo(url, clip: clip, overlay: overlay.map(Overlay.init), progress: progress)
            var draft = StoryDraft.video(file.url, mime: file.mime, width: file.width, height: file.height, durationMs: file.durationMs,
                                         thumbnail: file.thumbnail, caption: caption)
            draft.link = link
            draft.mentions = out.mentions
            return try await m.postStory(draft)
        }
    }

    // ---------------------------------------------------------------- Foto

    struct Encoded: Sendable {
        let jpeg: Data
        let width: Int
        let height: Int
    }

    private struct Photo: @unchecked Sendable { let image: UIImage }

    /// Wie StoryPhoto (MediaFiles.encodeStory): längste Seite höchstens 1600 px, JPEG ab Qualität 85 in Schritten, bis höchstens
    /// 350 KiB (dann notfalls kleiner). Durchsichtiges ist beim Einbrennen schon auf Weiß gelegt.
    nonisolated static func encode(_ source: UIImage) -> Encoded? {
        guard source.size.width > 0, source.size.height > 0 else { return nil }
        var side = CGFloat(StoryRules.maxPhotoSide)
        while true {
            let scale = min(1, side / max(source.size.width, source.size.height))
            let size = CGSize(width: max(1, (source.size.width * scale).rounded()), height: max(1, (source.size.height * scale).rounded()))
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            let image = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(origin: .zero, size: size))
                source.draw(in: CGRect(origin: .zero, size: size))
            }
            var quality = 85
            while quality >= 40 {
                if let jpeg = image.jpegData(compressionQuality: CGFloat(quality) / 100), jpeg.count <= StoryRules.maxPhotoBytes {
                    return Encoded(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
                }
                quality -= 5
            }
            guard side > 400 else { return nil }
            side *= 0.8
        }
    }

    // ---------------------------------------------------------------- Video

    /// Bild der Ebenen über einem Video; als CIImage einmal angelegt, dann für jedes Bild des Videos.
    final class Overlay: @unchecked Sendable {
        let image: CIImage
        init(_ cg: CGImage) { image = CIImage(cgImage: cg) }
    }

    /// Ohne Ebenen und Ausschnitt wie bisher (720p); sonst erst ausschneiden und die Ebenen einbrennen (StoryRepository.postVideo:
    /// das Overlay beim Umwandeln), danach nur noch Maße und Vorschaubild.
    static func prepareVideo(_ url: URL, clip: ClosedRange<Double>?, overlay: Overlay?,
                             progress: (@Sendable (Double) -> Void)? = nil) async throws -> FileDraft {
        guard overlay != nil || clip != nil else { return try await VideoEncoder.prepare(url, level: .medium, progress: progress) }
        let out = try await BackgroundTime.run("Video umwandeln") { try await export(url, clip: clip, overlay: overlay, progress: progress) }
        return try await VideoEncoder.prepare(out, level: .original)
    }

    private static func export(_ url: URL, clip: ClosedRange<Double>?, overlay: Overlay?, progress: (@Sendable (Double) -> Void)?) async throws -> URL {
        let failed = MediaError(String(localized: "Video lässt sich nicht umwandeln"))
        let asset = AVURLAsset(url: url)
        guard let session = AVAssetExportSession(asset: asset, presetName: AVAssetExportPreset1280x720) else { throw failed }
        session.shouldOptimizeForNetworkUse = true
        if let clip {
            session.timeRange = CMTimeRange(start: CMTime(seconds: clip.lowerBound, preferredTimescale: 600),
                                            end: CMTime(seconds: clip.upperBound, preferredTimescale: 600))
        }
        if let overlay {
            // Jedes Bild aufrecht (die Drehung der Spur ist angewandt), das Overlay auf die volle Größe gezogen darüber.
            session.videoComposition = try await AVMutableVideoComposition.videoComposition(with: asset) { request in
                let source = request.sourceImage
                let extent = source.extent
                let o = overlay.image
                let scaled = o.transformed(by: CGAffineTransform(scaleX: extent.width / max(o.extent.width, 1), y: extent.height / max(o.extent.height, 1))
                    .concatenating(CGAffineTransform(translationX: extent.minX, y: extent.minY)))
                request.finish(with: scaled.composited(over: source).cropped(to: extent), context: nil)
            }
        }
        let out = FileManager.default.temporaryDirectory.appendingPathComponent("status-\(UUID().uuidString).mp4")
        do { try await VideoEncoder.run(session, to: out, progress: progress) } catch { throw failed }
        return out
    }

    /// Länge und Seitenverhältnis (aufrecht) eines Videos.
    static func videoInfo(_ url: URL) async -> (duration: Double, aspect: CGFloat)? {
        let asset = AVURLAsset(url: url)
        guard let duration = try? await asset.load(.duration).seconds, duration.isFinite,
              let track = try? await asset.loadTracks(withMediaType: .video).first,
              let natural = try? await track.load(.naturalSize),
              let transform = try? await track.load(.preferredTransform) else { return nil }
        let shown = natural.applying(transform)
        let w = abs(shown.width)
        let h = abs(shown.height)
        return (duration, h > 0 ? w / h : 9.0 / 16.0)
    }
}
