import MeshUpCore
import SwiftUI
import UIKit

// Status weiterleiten (wie ui/stories/StoryForward.kt): Der Status geht als ganz normales Foto bzw. Video in die gewählten
// Chats – die Bildunterschrift geht mit, Videos unverändert (nicht neu komprimiert), Textstatus als Bild wie beim
// Speichern. Anders als beim Teilen sehen ihn dort alle, auch nach 24 Stunden.

enum StoryForward {
    /// Textstatus als Bild (1080 × 1920, so wie angezeigt).
    @MainActor
    static func render(_ story: Story) -> UIImage? {
        let view = TextStoryView(text: story.text ?? "", background: story.background, font: story.font, textScale: story.textScale)
            .frame(width: 1080 / 3, height: 1920 / 3)
            .environment(\.colorScheme, .dark)
        let renderer = ImageRenderer(content: view)
        renderer.scale = 3
        return renderer.uiImage
    }

    /// Bild des Status (Textstatus gerendert, Foto in voller Größe, Video: nil).
    @MainActor
    static func image(_ story: Story, shown: UIImage?) async -> UIImage? {
        if story.kind == StoryKind.text { return render(story) }
        if story.kind == StoryKind.image {
            if let data = await AppModel.shared.messenger?.storyImage(story.id), let full = UIImage(data: data) { return full }
            return shown
        }
        return nil
    }

    /// An alle [chats] senden; false, wenn etwas fehlt (etwa das Video noch nicht geladen ist).
    @MainActor
    static func send(_ story: Story, shown: UIImage?, to chats: [String]) async -> Bool {
        guard let m = AppModel.shared.messenger else { return false }
        let caption = story.kind == StoryKind.text ? "" : (story.text ?? "")
        if story.kind == StoryKind.video {
            guard let url = await m.storyVideoURL(story.id),
                  let draft = try? await VideoEncoder.prepare(url, level: .original, caption: caption) else { return false }
            for chat in chats { _ = try? await m.sendFile(draft, to: chat, replyTo: nil, viewOnce: false) }
            return true
        }
        guard let image = await image(story, shown: shown), let data = image.jpegData(compressionQuality: 0.92) else { return false }
        guard let encoded = await Task.detached(operation: { PhotoEncoder.encode(data) }).value else { return false }
        for chat in chats {
            var draft = OutgoingMessage(text: caption)
            draft.image = encoded.jpeg
            draft.imageWidth = encoded.width
            draft.imageHeight = encoded.height
            _ = try? await m.send(draft, to: chat)
        }
        return true
    }

    /// Textstatus als Bild in Fotos sichern.
    @MainActor
    static func saveText(_ story: Story) -> Bool {
        guard let image = render(story) else { return false }
        UIImageWriteToSavedPhotosAlbum(image, nil, nil, nil)
        return true
    }
}

/// Auswahl der Chats wie beim Weiterleiten von Nachrichten.
struct StoryForwardSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let story: Story
    let shown: UIImage?
    let done: (Bool) -> Void
    @State private var selected = Set<String>()
    @State private var sending = false

    var body: some View {
        NavigationStack {
            List(model.chats.filter { !$0.settings.archived && !$0.contact.blocked }, selection: $selected) { chat in
                HStack(spacing: 10) {
                    AvatarView(key: chat.contact.key, name: chat.contact.displayName, size: 32)
                    Text(chat.contact.displayName)
                }
                .tag(chat.contact.key)
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Weiterleiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if sending {
                        ProgressView()
                    } else {
                        Button("Senden") {
                            sending = true
                            let targets = Array(selected)
                            Task {
                                let ok = await StoryForward.send(story, shown: shown, to: targets)
                                done(ok)
                                dismiss()
                            }
                        }
                        .disabled(selected.isEmpty)
                        .accessibilityIdentifier("story.forward.send")
                    }
                }
            }
        }
    }
}
