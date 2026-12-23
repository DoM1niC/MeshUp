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
    @State private var memberTarget: GroupMemberTarget?

    private var group: GroupInfo? { model.openGroup(chat) }
    private var showsSenders: Bool { group != nil || NetworksModel.shared.showsSenders(chat) }
    private var lastReply: String? { model.messages.last { $0.thread == root && $0.id != root }?.id }

    var body: some View {
        NavigationStack {
            ChatTimelineList(chat: chat, extras: extras, showsSenders: showsSenders, menu: { menu(for: $0) }, reply: composer.reply,
                             edit: composer.edit,
                             senderTap: { m in if showsSenders, let key = m.sender { memberTarget = GroupMemberTarget(key: key, group: chat) } }, thread: root)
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
                .chatMembers($memberTarget, chat: chat, title: title, enabled: showsSenders) { dismiss() }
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
                    if let draft = ThreadDrafts.take(chat, root), composer.isEmpty { composer.set(draft.text, mentions: draft.mentions) }
                    // Leerer Thread (gerade „Im Thread antworten“): gleich schreiben.
                    if lastReply == nil, model.chatNotice(chat, inThread: true) == nil { composer.focused = true }
                    await ChatsModel.shared.markThreadRead(chat, root: root)
                }
                .onDisappear {
                    ThreadDrafts.put(chat, root, composer.draft)
                    if ChatsModel.shared.openThread == root { ChatsModel.shared.openThread = nil }
                }
        }
    }

    /// Wie im Chat, ohne Anpinnen und ohne weiteren Thread.
    private func menu(for m: ChatMessage) -> some View {
        MessageMenu(message: m, extras: extras, abilities: model.openAbilities, writable: model.chatNotice(chat, inThread: true) == nil, thread: root,
                    reply: composer.reply, edit: composer.edit)
    }
}

/// Entwürfe in Threads (ThreadDrafts der App): nur im Speicher, je Chat und Wurzel – der gespeicherte Entwurf des Chats (Chatliste, eigene
/// Geräte) bleibt der des Hauptverlaufs. Höchstens [max], die ältesten fallen weg.
@MainActor
enum ThreadDrafts {
    private static let max = 32
    private static var drafts = [(key: String, text: String, mentions: [Mention])]()

    static func put(_ chat: String, _ root: String, _ draft: (text: String, mentions: [Mention])) {
        let key = chat + "/" + root
        drafts.removeAll { $0.key == key }
        guard !draft.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        drafts.append((key, draft.text, draft.mentions))
        if drafts.count > max { drafts.removeFirst(drafts.count - max) }
    }

    static func take(_ chat: String, _ root: String) -> (text: String, mentions: [Mention])? {
        drafts.first { $0.key == chat + "/" + root }.map { ($0.text, $0.mentions) }
    }
}
