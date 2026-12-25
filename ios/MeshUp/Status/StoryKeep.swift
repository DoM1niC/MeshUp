import MeshUpCore
import Photos
import SwiftUI
import UIKit

/// Status behalten (StorySaver der App): eigene immer, fremde nur, wenn der Verfasser es erlaubt. Fotos und Videos landen in der
/// Mediathek, Textstatus als Bild. Lädt ein Video bzw. Foto noch (etwa „auf Abruf“ aus einem Netz), wird es jetzt geholt und danach
/// gespeichert – auch wenn der Betrachter längst zu ist. Der Verfasser erfährt davon nichts.
@MainActor
enum StoryKeep {
    enum Result {
        case saved, notLoaded, failed
    }

    /// So lange wird auf eine Datei gewartet, die noch lädt.
    static let wait: Duration = .seconds(300)

    /// Ganze Datei eines Status; [waiting] sagt Bescheid, wenn sie erst noch lädt. nil = kam nicht rechtzeitig bzw. der Status ist weg.
    static func file(_ story: Story, waiting: () -> Void) async -> URL? {
        guard story.file != nil, let m = AppModel.shared.messenger else { return nil }
        if let url = await m.storyVideoURL(story.id) { return url }
        await m.loadStoryFile(story.id)
        waiting()
        let end = ContinuousClock.now + wait
        while ContinuousClock.now < end {
            try? await Task.sleep(for: .milliseconds(500))
            if let url = await m.storyVideoURL(story.id) { return url }
            if await m.story(story.id) == nil { return nil }
        }
        return nil
    }

    static func save(_ story: Story, waiting: () -> Void) async -> Result {
        let access = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard access == .authorized || access == .limited else { return .failed }
        if story.kind == StoryKind.text {
            guard let png = StoryForward.render(story)?.pngData() else { return .failed }
            return await add(.photo, data: png)
        }
        if story.file != nil {
            guard let url = await file(story, waiting: waiting) else { return .notLoaded }
            return await add(story.kind == StoryKind.video ? .video : .photo, url: url)
        }
        guard let data = await AppModel.shared.messenger?.storyImage(story.id) else { return .notLoaded }
        return await add(.photo, data: data)
    }

    // @Sendable: Photos ruft den Block auf seiner eigenen Warteschlange auf, nicht am Main Actor.
    private static func add(_ type: PHAssetResourceType, data: Data) async -> Result {
        (try? await PHPhotoLibrary.shared().performChanges { @Sendable in
            PHAssetCreationRequest.forAsset().addResource(with: type, data: data, options: nil)
        }) != nil ? .saved : .failed
    }

    private static func add(_ type: PHAssetResourceType, url: URL) async -> Result {
        (try? await PHPhotoLibrary.shared().performChanges { @Sendable in
            PHAssetCreationRequest.forAsset().addResource(with: type, fileURL: url, options: nil)
        }) != nil ? .saved : .failed
    }
}
