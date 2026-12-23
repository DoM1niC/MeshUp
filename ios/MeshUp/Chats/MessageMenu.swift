import MeshUpCore
import SwiftUI
import UIKit

/// Menü einer Nachricht (langer Druck) – in Chat, Thread und Broadcast-Liste dasselbe: oben die schnellen Reaktionen, dann Antworten bis
/// Weiterleiten, Bearbeiten und Anpinnen, unten Auswählen und Löschen. Gezeigt wird nur, was in diesem Chat geht (ChatAbilities). Ein
/// Album zählt als eine Nachricht.
struct MessageMenu: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let extras: ChatExtras
    let abilities: ChatAbilities
    /// Hier darf man schreiben (sonst kein „Antworten“).
    var writable = true
    /// Thread-Ansicht: dessen Wurzel – kein weiterer Thread, kein Anpinnen.
    var thread: String?
    let reply: (ChatMessage) -> Void
    let edit: (ChatMessage) -> Void
    @State private var chats = ChatsModel.shared

    static let quickReactions = ["👍", "❤️", "😂", "😮", "😢", "🙏"]

    var body: some View {
        let m = message
        let parts = AlbumLayout.parts(of: m, in: model.messages)
        if m.kind != .system && !m.deleted {
            if abilities.canReact(m) { reactions }
            Section {
                if writable && abilities.canReply(m) {
                    Button { reply(m) } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
                }
                if thread == nil && abilities.threads && ThreadRules.canThread(m) { threadButton }
                if let text = SelectionRules.copyText(parts) {
                    Button { UIPasteboard.general.string = text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
                }
                if parts.allSatisfy(SelectionRules.isForwardable) {
                    Button { extras.forwarding = .init(messages: parts) } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
                }
                if abilities.canEdit(m) {
                    Button { edit(m) } label: { Label("Bearbeiten", systemImage: "pencil") }
                }
                if abilities.pollEnd && m.outgoing && m.poll != nil && !m.pollClosed {
                    Button { extras.closingPoll = m } label: { Label("Umfrage beenden", systemImage: "checkmark.circle") }
                }
            }
            Section {
                if SelectionRules.canStar(m) {
                    let starred = chats.starred.contains(m.id)
                    Button {
                        let ids = parts.map(\.id)
                        Task { await model.messenger?.setStarred(ids, in: m.chat, !starred) }
                    } label: { Label(starred ? "Markierung entfernen" : "Markieren", systemImage: starred ? "star.slash" : "star") }
                }
                if thread == nil && abilities.pin && (model.openGroup(m.chat) == nil || model.groups.mayPin) { PinMenu(message: m) }
                if m.outgoing { Button { extras.info = m } label: { Label("Info", systemImage: "info.circle") } }
                if let reacted = parts.first(where: { !$0.reactions.isEmpty }) {
                    Button { extras.reactions = reacted } label: { Label("Reaktionen ansehen", systemImage: "heart.text.square") }
                }
                more(parts)
            }
        }
        Section {
            MessageSelectButton(message: m, extras: extras)
            Button(role: .destructive) { extras.deleting = .init(messages: parts) } label: { Label("Löschen", systemImage: "trash") }
        }
    }

    /// Beim Album der Teil, auf dem die eigene Reaktion schon sitzt.
    private var reactTo: ChatMessage {
        let me = model.chatSelfKey(message.chat)
        return AlbumLayout.parts(of: message, in: model.messages).first { $0.reactions[me] != nil } ?? message
    }

    /// In einer Zeile, darunter „Weitere Reaktionen“ mit allen Emojis: Am Ende der Zeile läge es hinter dem Rand des Menüs.
    @ViewBuilder
    private var reactions: some View {
        ControlGroup {
            ForEach(Self.quickReactions, id: \.self) { e in
                Button { Task { await model.react(e, to: reactTo) } } label: { Text(e) }
            }
        }
        .controlGroupStyle(.palette)
        // Eine Palette lässt das Menü sonst nach dem Antippen offen.
        .menuActionDismissBehavior(.enabled)
        Button { extras.picker = reactTo } label: { Label("Weitere Reaktionen", systemImage: "face.smiling") }
    }

    private var threadButton: some View {
        let root = ThreadRules.rootFor(message)
        let exists = (chats.threads[root]?.replies ?? 0) > 0
        return Button { extras.thread = .init(id: root) } label: {
            Label(exists ? "Thread öffnen" : "Im Thread antworten", systemImage: "bubble.left.and.text.bubble.right")
        }
    }

    /// Seltenes: Teilen, Speichern, Feed, Status, Sticker – ein Album mit allen Teilen.
    @ViewBuilder
    private func more(_ parts: [ChatMessage]) -> some View {
        let shareable = parts.allSatisfy(ShareOut.canShare)
        if shareable || MessagePostItems.offered(parts) {
            Menu {
                if shareable {
                    Button {
                        Task { @MainActor in
                            // Das Menü erst schließen lassen, sonst kann iOS das Teilen-Menü nicht zeigen.
                            try? await Task.sleep(nanoseconds: 350_000_000)
                            if await !ShareOut.share(parts) { ShareOutFailure.shared.show() }
                        }
                    } label: { Label("Teilen", systemImage: "square.and.arrow.up") }
                }
                if parts.contains(where: MediaSave.canSave) {
                    Button {
                        Task { @MainActor in
                            // Wie beim Teilen: erst muss das Menü zu sein.
                            try? await Task.sleep(nanoseconds: 350_000_000)
                            await MediaSave.save(parts)
                        }
                    } label: { Label("Speichern", systemImage: "square.and.arrow.down") }
                }
                MessagePostItems(messages: parts, extras: extras)
            } label: { Label("Teilen und mehr", systemImage: "square.and.arrow.up") }
        }
    }
}

/// „Nachricht löschen?“ mit „Für alle löschen“ (wo es geht) und „Für mich löschen“ – aus dem Menü einer Nachricht wie aus der Auswahl.
struct DeleteMessagesDialog: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var batch: ChatExtras.MessageBatch?
    var done: () -> Void = {}

    func body(content: Content) -> some View {
        let messages = batch?.messages ?? []
        content.confirmationDialog(messages.count <= 1 ? String(localized: "Nachricht löschen?") : String(localized: "\(messages.count) Nachrichten löschen?"),
                                   isPresented: Binding(get: { batch != nil }, set: { if !$0 { batch = nil } }), titleVisibility: .visible, presenting: batch) { b in
            if forEveryone(b.messages) {
                Button("Für alle löschen", role: .destructive) {
                    done()
                    Task { await model.deleteForAll(b.messages) }
                }
            }
            Button("Für mich löschen", role: .destructive) {
                done()
                Task { await model.deleteForMe(b.messages) }
            }
            Button("Abbrechen", role: .cancel) {}
        }
    }

    private func forEveryone(_ messages: [ChatMessage]) -> Bool {
        // Eigene im Netz nur, solange es das noch zulässt; fremde als Admin bzw. Moderator.
        !messages.isEmpty && messages.allSatisfy { $0.outgoing ? model.openAbilities.canDeleteForAll($0) : model.mayModerateDelete($0) }
    }
}

extension AppModel {
    /// Für alle: eigene Nachrichten, dazu fremde, die man als Admin bzw. Moderator löschen darf.
    func deleteForAll(_ messages: [ChatMessage]) async {
        guard let chat = messages.first?.chat else { return }
        let own = messages.filter(\.outgoing).map(\.id)
        if !own.isEmpty { try? await messenger?.deleteForAll(own, in: chat) }
        for m in messages where !m.outgoing { await moderateDelete(m) }
    }

    func deleteForMe(_ messages: [ChatMessage]) async {
        guard let chat = messages.first?.chat else { return }
        await messenger?.deleteForMe(messages.map(\.id), in: chat)
    }
}
