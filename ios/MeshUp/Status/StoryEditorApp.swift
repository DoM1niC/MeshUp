import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

// Status-Editor in der App: Umgebung aus AppModel, StatusModel, NetworksModel und StickerModel, die bisherigen Einstiege
// (PhotoStoryComposer, VideoStoryComposer – auch aus dem Chat, Chats/ChatViewExtras.swift) und die Kamera für einen Status.

extension StoryEditorContext {
    /// Umgebung der App: Erwähnen, wer den Status sehen darf, eigene Sticker, „Auch als WhatsApp-Status“, Status-Datenschutz,
    /// Zuschneiden; gepostet wird über den Kern, danach ggf. auch ins Netz.
    @MainActor static func app() -> StoryEditorContext {
        StoryEditorContext(
            mentionPeople: { await AppModel.shared.messenger?.storyMentionPeople() ?? [:] },
            stickers: {
                await StickerModel.shared.reload()
                return StickerModel.shared.stickers
            },
            stickerImage: { await StickerModel.shared.image($0) },
            stickersUsed: { ids in
                Task {
                    for id in ids { await AppModel.shared.messenger?.noteStickerUsed(id) }
                    await StickerModel.shared.reload()
                }
            },
            netTarget: NetworksModel.shared.statusTargetName,
            accent: MeshTheme.accent,
            onAccent: MeshTheme.onAccent,
            netDefault: NetworksModel.shared.statusDefault,
            privacy: { StatusModel.shared.privacy.mode },
            privacySheet: { AnyView(StoryPrivacyView()) },
            trimSheet: { url, range, done in AnyView(VideoTrimView(url: url, range: range, done: done)) },
            avatar: { key, name in AnyView(AvatarView(key: key, name: name, size: 36)) },
            post: { try await StatusModel.shared.post($0) }
        )
    }
}

/// Neuer Fotostatus im Editor (aus der Mediathek, der Kamera, einer Collage oder dem Chat).
struct PhotoStoryComposer: View {
    @Environment(\.dismiss) private var dismiss
    @State private var image: UIImage?
    private let caption: String
    /// Nach dem Posten statt Schließen (StoryQueueComposer).
    private let posted: (() -> Void)?

    init(data: Data, caption: String = "", posted: (() -> Void)? = nil) {
        _image = State(initialValue: UIImage(data: data))
        self.caption = caption
        self.posted = posted
    }

    init(image: UIImage, caption: String = "") {
        _image = State(initialValue: image)
        self.caption = caption
        posted = nil
    }

    var body: some View {
        if let image {
            StoryEditorView(source: .photo(image), context: .app(), initialCaption: caption, close: { dismiss() }, done: posted ?? { dismiss() })
        } else {
            Color.black.ignoresSafeArea().onAppear { dismiss() }
        }
    }
}

/// Neuer Videostatus im Editor: Vorschau in Schleife, zuschneiden (höchstens 90 s wie bei WhatsApp), Ebenen, Bildunterschrift,
/// „Auch als WhatsApp-Status“. Gesendet wird umgewandelt auf 720p.
struct VideoStoryComposer: View {
    let url: URL
    var caption = ""
    var posted: (() -> Void)?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        StoryEditorView(source: .video(url), context: .app(), initialCaption: caption, close: { dismiss() }, done: posted ?? { dismiss() })
    }
}
