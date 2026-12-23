import MeshUpCore
import SwiftUI

/// Seltenes im Menü einer Nachricht und im ⋮-Menü der Auswahl: „Im Feed posten“, „Als Status posten“, „Motiv ausschneiden“ und für Sticker
/// „Zu Favoriten“ und „Zu Sticker-Paket hinzufügen“ (StickerMenuItems der App). Ein Album zählt mit allen Teilen.
struct MessagePostItems: View {
    let messages: [ChatMessage]
    let extras: ChatExtras
    /// Vor der Aktion: die Auswahl beenden.
    var done: () -> Void = {}

    static func offered(_ messages: [ChatMessage]) -> Bool {
        FeedFromChat.eligible(messages) || StoryFromChat.offered(messages) || sticker(messages) != nil
    }

    private static func sticker(_ messages: [ChatMessage]) -> ChatMessage? {
        messages.count == 1 ? messages.first { !$0.deleted && $0.media?.sticker != nil && $0.media?.viewOnce == nil } : nil
    }

    /// Ein Foto, aus dem ein Sticker werden kann (GIFs nicht).
    private var photo: ChatMessage? {
        guard messages.count == 1, let m = messages.first, GalleryMedia.isVisual(m), !GalleryMedia.isVideo(m), !m.deleted, m.media?.file?.mime != "image/gif" else { return nil }
        return m
    }

    var body: some View {
        if FeedFromChat.eligible(messages) {
            Button {
                let list = messages
                done()
                Task { await FeedFromChat.shared.open(list) }
            } label: { Label("Im Feed posten", systemImage: "newspaper") }
        }
        if StoryFromChat.offered(messages) {
            Button {
                let list = messages
                done()
                Task { extras.story = await StoryFromChat.make(list) }
            } label: { Label("Als Status posten", systemImage: "circle.dashed") }
        }
        if let photo {
            Button {
                done()
                Task { if let i = await GalleryMedia.image(photo) { extras.cutout = IdentifiedImage(image: i) } }
            } label: { Label("Motiv ausschneiden", systemImage: "scissors") }
        }
        if let sticker = Self.sticker(messages) {
            Button {
                done()
                Task { await StickerModel.shared.addFavorite(sticker) }
            } label: { Label("Zu Favoriten", systemImage: "star.circle") }
            Menu {
                ForEach(StickerModel.shared.packs) { p in
                    Button(p.name) { add(sticker, to: p.id) }
                }
                Button { add(sticker, to: nil) } label: { Label("Neues Paket", systemImage: "plus") }
            } label: { Label("Zu Sticker-Paket hinzufügen", systemImage: "plus.square.on.square") }
        }
    }

    private func add(_ m: ChatMessage, to pack: String?) {
        done()
        Task {
            if let name = await StickerModel.shared.add(m, to: pack) {
                ChatManage.shared.show(String(localized: "Zu „\(name)“ hinzugefügt"))
            } else {
                MediaModel.shared.error = String(localized: "Der Sticker ist (noch) nicht auf diesem Gerät")
            }
        }
    }
}

// ---------------------------------------------------------------- Status aus dem Chat

/// Fotos und Videos aus Nachrichten für den Status-Editor (wie ui/stories/StoryFromChat.kt) – nur, was ganz auf dem Gerät liegt.
struct StoryFromChat: Identifiable {
    enum Item {
        case photo(Data), video(URL)
    }

    let id = UUID()
    let items: [Item]
    /// Höchstens so viele wie in einem Album (MAX_ALBUM_ITEMS der App).
    private static let limit = 30

    static func offered(_ messages: [ChatMessage]) -> Bool {
        !messages.isEmpty && messages.count <= limit && messages.allSatisfy(fits)
    }

    /// Foto oder Video, auch als Videonotiz.
    static func fits(_ m: ChatMessage) -> Bool {
        guard !m.deleted, m.media?.viewOnce == nil, m.media?.sticker == nil else { return false }
        if m.hasImage { return true }
        return m.media?.file.map { $0.isVideo || ($0.isImage && !$0.mime.hasPrefix("image/svg")) } ?? false
    }

    @MainActor
    static func make(_ messages: [ChatMessage]) async -> StoryFromChat? {
        var items = [Item]()
        for m in messages.sorted(by: { $0.receivedAt < $1.receivedAt }) {
            if GalleryMedia.isVideo(m) {
                guard let url = await AppModel.shared.fileURL(m) else {
                    MediaModel.shared.error = String(localized: "Das Video ist noch nicht geladen")
                    return nil
                }
                items.append(.video(url))
            } else {
                guard let data = await GalleryMedia.imageData(m) else {
                    MediaModel.shared.error = String(localized: "Das Foto ist noch nicht geladen")
                    return nil
                }
                items.append(.photo(data))
            }
        }
        return items.isEmpty ? nil : StoryFromChat(items: items)
    }
}

/// Mehrere Fotos und Videos nacheinander im Status-Editor: Nach dem Posten kommt das nächste, Schließen bricht ab.
struct StoryQueueComposer: View {
    let items: [StoryFromChat.Item]
    @Environment(\.dismiss) private var dismiss
    @State private var index = 0

    var body: some View {
        let next = { if index + 1 < items.count { index += 1 } else { dismiss() } }
        Group {
            switch items[index] {
            case .photo(let data): PhotoStoryComposer(data: data, posted: next)
            case .video(let url): VideoStoryComposer(url: url, posted: next)
            }
        }
        .id(index)
    }
}
