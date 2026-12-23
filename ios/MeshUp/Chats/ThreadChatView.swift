import MeshUpCore
import SwiftUI

/// Ein Thread als eigener Unterchat (Threads.kt der App: derselbe Chat-Bildschirm mit threadRoot): Kopf „Thread“ mit dem Chatnamen,
/// ganz oben die Wurzel, „N Antworten“, die Antworten wie im Chat – Medien, Alben, Reaktionen, Bearbeiten, Löschen, Auswahl,
/// „Erneut senden“ – und eine Eingabe mit Anhängen, Kamera und Sprachnachricht, die alles im Thread sendet (Medien über
/// Messenger.outgoingThread, Media/AppModel+Media.swift). Ansehen liest die Antworten (Lesebestätigungen an die Absender).
struct ThreadView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    let root: String
    let title: String
    var showInChat: (() -> Void)?
    @State private var extras = ChatExtras()
    @State private var composer = ComposerState()

    private var group: GroupInfo? { model.openGroup(chat) }
    private var showsSenders: Bool { group != nil || NetworksModel.shared.showsSenders(chat) }
    private var lastReply: String? { model.messages.last { $0.thread == root && $0.id != root }?.id }

    var body: some View {
        NavigationStack {
            ChatTimelineList(chat: chat, extras: extras, showsSenders: showsSenders, menu: { menu(for: $0) }, reply: composer.reply,
                             edit: composer.edit, thread: root)
                .chatNotices(bottom: 12)
                .bottomBar {
                    if extras.selecting {
                        MessageSelectionBar(chat: chat, extras: extras, thread: root, reply: composer.reply, edit: composer.edit)
                    } else if let notice = model.chatNotice(chat, inThread: true) {
                        ComposerNotice(text: notice.text, symbol: notice.symbol, action: notice.action)
                    } else {
                        ChatComposer(chat: chat, state: composer, abilities: model.openAbilities, thread: root,
                                     placeholder: String(localized: "Im Thread antworten"), id: "thread", canMention: showsSenders)
                    }
                }
                .background(ChatWallpaperView(chat: chat).ignoresSafeArea())
                .chatExtras(chat: chat, title: title, extras: extras)
                .mediaErrors()
                .onChange(of: lastReply) { _, _ in Task { await ChatsModel.shared.markThreadRead(chat, root: root) } }
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .principal) {
                        VStack(spacing: 0) {
                            Text("Thread").font(.headline)
                            Text(title).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } }
                    ToolbarItem(placement: .primaryAction) {
                        Menu {
                            if let showInChat {
                                Button { showInChat(); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                            }
                            Button { extras.showThreads = true } label: { Label("Alle Threads", systemImage: "bubble.left.and.text.bubble.right") }
                            Button { extras.searching = true } label: { Label("Suchen", systemImage: "magnifyingglass") }
                        } label: { Image(systemName: "ellipsis") }
                        .accessibilityLabel("Mehr")
                        .accessibilityIdentifier("thread.menu")
                    }
                }
                .task {
                    ChatsModel.shared.openThread = root
                    // Die Wurzel kann weiter zurückliegen als das Geladene.
                    _ = await model.ensureLoaded(root)
                    await ChatsModel.shared.markThreadRead(chat, root: root)
                }
                .onDisappear { if ChatsModel.shared.openThread == root { ChatsModel.shared.openThread = nil } }
        }
    }

    /// Wie im Chat, ohne Anpinnen und ohne weiteren Thread.
    private func menu(for m: ChatMessage) -> some View {
        MessageMenu(message: m, extras: extras, abilities: model.openAbilities, writable: model.chatNotice(chat, inThread: true) == nil, thread: root,
                    reply: composer.reply, edit: composer.edit)
    }
}
