import MeshUpCore
import SwiftUI
import UIKit

// Status weiterleiten (wie ui/stories/StoryForward.kt): Der Status geht als ganz normales Foto bzw. Video in die gewählten
// Chats – die Bildunterschrift geht mit, Videos unverändert (nicht neu komprimiert), Textstatus als Bild wie beim
// Speichern. Anders als beim Teilen sehen ihn dort alle, auch nach 24 Stunden.

enum StoryForward {
    enum Result {
        case sent, notLoaded, gone, failed
    }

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

    /// An alle [chats] senden. Lädt das Video bzw. Foto noch, geht es hinaus, sobald es da ist ([waiting] sagt Bescheid).
    @MainActor
    static func send(_ story: Story, to chats: [String], waiting: () -> Void) async -> Result {
        guard let m = AppModel.shared.messenger, await m.story(story.id) != nil else { return .gone }
        let caption = story.kind == StoryKind.text ? "" : (story.text ?? "")
        if story.kind == StoryKind.video {
            guard let url = await StoryKeep.file(story, waiting: waiting) else { return await missing(story, m) }
            guard let draft = try? await VideoEncoder.prepare(url, level: .original, caption: caption) else { return .failed }
            var sent = false
            for chat in chats {
                let id = try? await m.sendFile(draft, to: chat, replyTo: nil, viewOnce: false)
                sent = sent || id != nil
            }
            return sent ? .sent : .failed
        }
        let data: Data?
        if story.kind == StoryKind.text {
            data = render(story)?.jpegData(compressionQuality: 0.92)
        } else if story.file != nil {
            guard let url = await StoryKeep.file(story, waiting: waiting) else { return await missing(story, m) }
            data = try? Data(contentsOf: url)
        } else {
            data = await m.storyImage(story.id)
        }
        guard let data, let encoded = await Task.detached(operation: { PhotoEncoder.encode(data) }).value else { return .failed }
        var draft = OutgoingMessage(text: caption)
        draft.image = encoded.jpeg
        draft.imageWidth = encoded.width
        draft.imageHeight = encoded.height
        var sent = false
        for chat in chats {
            let id = try? await m.send(draft, to: chat)
            sent = sent || id != nil
        }
        return sent ? .sent : .failed
    }

    private static func missing(_ story: Story, _ m: Messenger) async -> Result { await m.story(story.id) == nil ? .gone : .notLoaded }

    /// Weiterleiten im Hintergrund – läuft weiter, auch wenn der Betrachter schon zu ist – und am Ende melden, was daraus wurde.
    @MainActor
    static func run(_ story: Story, to chats: [String]) {
        Task {
            let result = await send(story, to: chats) {
                ChatManage.shared.show(String(localized: "Lädt noch – wird weitergeleitet, sobald es da ist"))
            }
            switch result {
            case .sent: ChatManage.shared.show(String(localized: "Weitergeleitet"))
            case .notLoaded: ChatManage.shared.show(String(localized: "Der Status ließ sich nicht laden und wurde nicht weitergeleitet"))
            case .gone: ChatManage.shared.show(String(localized: "Der Status ist nicht mehr da"))
            case .failed: ChatManage.shared.show(String(localized: "Weiterleiten nicht möglich"))
            }
        }
    }
}

/// Auswahl der Chats wie beim Weiterleiten von Nachrichten.
struct StoryForwardSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let story: Story
    @State private var selected = Set<String>()
    @State private var search = ""

    var body: some View {
        let own = story.author == model.myKey
        let chats = model.chats.filter { !$0.settings.archived && !$0.contact.blocked }
            .filter { search.isEmpty || $0.contact.displayName.localizedCaseInsensitiveContains(search) }
        NavigationStack {
            List(selection: $selected) {
                Section {
                    ForEach(chats) { chat in
                        HStack(spacing: 10) {
                            AvatarView(key: chat.contact.key, name: chat.contact.displayName, size: 32)
                            Text(chat.contact.displayName)
                        }
                        .tag(chat.contact.key)
                    }
                } header: {
                    // Anders als beim Teilen: dort gilt der Status-Datenschutz nicht mehr.
                    Text(own
                         ? "Dein Status geht als Foto bzw. Video in die Chats. Dort sehen ihn alle, auch wer ihn laut Status-Datenschutz nicht sehen darf, und er bleibt nach 24 Stunden erhalten."
                         : "Der Status geht als Foto bzw. Video in die Chats. Dort sehen ihn alle, und er bleibt nach 24 Stunden erhalten.")
                        .textCase(nil)
                        .font(.footnote)
                }
            }
            .environment(\.editMode, .constant(.active))
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Suchen")
            .navigationTitle("Status weiterleiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        StoryForward.run(story, to: Array(selected))
                        dismiss()
                    }
                    .disabled(selected.isEmpty)
                    .accessibilityIdentifier("story.forward.send")
                }
            }
        }
    }
}
