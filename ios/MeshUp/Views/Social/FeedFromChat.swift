import MeshUpCore
import Observation
import SwiftUI

/// Was „Im Feed posten“ gerade öffnet: der Inhalt für den Composer bzw. der Hinweis, dass ein Foto oder Video nicht ging.
@MainActor
@Observable
final class FeedFromChat {
    static let shared = FeedFromChat()
    var seed: FeedSeed?
    var failed = false
}

/// „Im Feed posten“ im Menü einer Nachricht: Text, Foto, Album aus Fotos oder ein geladenes Video. Öffnet den Composer über
/// FeedFromChat.seed (siehe [feedFromChat]).
struct FeedFromChatButton: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage

    /// Taugt [m] für einen Beitrag? Nicht: gelöscht, Einmal-Medium, Sticker, Umfrage, Karte, Standort, Sprachnachricht, Datei.
    static func eligible(_ m: ChatMessage) -> Bool {
        guard !m.deleted, m.kind == .text, m.poll == nil, m.storyId == nil else { return false }
        if let media = m.media {
            if media.viewOnce != nil || media.sticker != nil || media.voice != nil || media.card != nil || media.location != nil
                || media.locationRequest != nil || media.stickerPack != nil { return false }
            if let file = media.file { return file.isVideo }
        }
        return m.hasImage || !m.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        if Self.eligible(message) {
            Button { Task { await seed() } } label: { Label("Im Feed posten", systemImage: "newspaper") }
        }
    }

    private func seed() async {
        let m = message
        let state = FeedFromChat.shared
        if m.media?.file?.isVideo == true {
            // Nur ein ganz geladenes Video (wie die App); die Bildunterschrift wird der Text.
            guard let url = await model.fileURL(m) else {
                state.failed = true
                return
            }
            state.seed = FeedSeed(text: m.text.trimmingCharacters(in: .whitespacesAndNewlines), videoURL: url)
            return
        }
        // Album: alle Fotos davon (wie die App höchstens vier).
        let parts = m.media?.album.map { album in model.messages.filter { $0.media?.album?.id == album.id && $0.hasImage } } ?? []
        let photos = parts.count > 1 ? Array(parts.prefix(FeedRules.maxImages)) : (m.hasImage ? [m] : [])
        guard !photos.isEmpty else {
            state.seed = FeedSeed(text: m.text)
            return
        }
        var data = [Data]()
        for p in photos {
            guard let d = await model.imageData(p) else {
                state.failed = true
                return
            }
            data.append(d)
        }
        // Bildunterschrift der (ersten) Nachricht als Text des Beitrags.
        let caption = photos.map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty } ?? ""
        state.seed = FeedSeed(text: caption, photos: data)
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
