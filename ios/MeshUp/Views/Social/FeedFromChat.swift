import MeshUpCore
import Observation
import SwiftUI

/// „Im Feed posten“ aus dem Chat: der Inhalt für den Composer bzw. der Hinweis, dass ein Foto oder Video nicht ging. Öffnet den Composer
/// über [seed] (siehe feedFromChat).
@MainActor
@Observable
final class FeedFromChat {
    static let shared = FeedFromChat()
    var seed: FeedSeed?
    var failed = false

    /// Taugt das für einen Beitrag? Eine Textnachricht, bis zu vier Fotos (auch ein Album) oder ein Video.
    static func eligible(_ messages: [ChatMessage]) -> Bool {
        guard let m = messages.first else { return false }
        if messages.allSatisfy(StoryFromChat.fits) {
            return messages.count == 1 || (messages.count <= FeedRules.maxImages && !messages.contains(where: GalleryMedia.isVideo))
        }
        return messages.count == 1 && !m.deleted && m.kind == .text && m.media == nil && m.poll == nil && m.storyId == nil
            && !m.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    func open(_ messages: [ChatMessage]) async {
        let list = messages.sorted { $0.receivedAt < $1.receivedAt }
        guard let first = list.first else { return }
        // Bildunterschrift der ersten Nachricht mit Text als Text des Beitrags.
        let text = list.map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty } ?? ""
        if GalleryMedia.isVideo(first) {
            // Nur ein ganz geladenes Video (wie die App).
            guard let url = await AppModel.shared.fileURL(first) else {
                failed = true
                return
            }
            seed = FeedSeed(text: text, videoURL: url)
            return
        }
        var photos = [Data]()
        for m in list where StoryFromChat.fits(m) {
            guard let data = await GalleryMedia.imageData(m) else {
                failed = true
                return
            }
            photos.append(data)
        }
        seed = photos.isEmpty ? FeedSeed(text: first.text) : FeedSeed(text: text, photos: photos)
    }
}

extension View {
    /// Composer für „Im Feed posten“ (FeedFromChat.seed), am Chat angehängt.
    func feedFromChat() -> some View { modifier(FeedFromChatPresenter()) }
}

private struct FeedFromChatPresenter: ViewModifier {
    @State private var state = FeedFromChat.shared

    func body(content: Content) -> some View {
        content
            .sheet(item: $state.seed) { seed in FeedComposerView(seed: seed) }
            .alert("Foto bzw. Video ließ sich nicht öffnen", isPresented: $state.failed) { Button("OK", role: .cancel) {} }
    }
}
