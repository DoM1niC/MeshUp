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
    @State private var draft = ""
    @State private var focused = false
    @State private var replyTo: ChatMessage?
    @State private var editing: ChatMessage?
    @State private var forwarding: ChatMessage?
    @State private var mentions = ComposerMentions()
    @State private var linkDraft = DraftLinkPreview()

    private var group: GroupInfo? { model.openGroup(chat) }
    private var showsSenders: Bool { group != nil || NetworksModel.shared.showsSenders(chat) }
    private var lastReply: String? { model.messages.last { $0.thread == root && $0.id != root }?.id }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ChatTimelineList(chat: chat, extras: extras, showsSenders: showsSenders, menu: { menu(for: $0) }, reply: startReply,
                                 edit: startEdit, thread: root)
                context
                if extras.selecting {
                    MessageSelectionBar(chat: chat, extras: extras, thread: root, reply: startReply, edit: startEdit)
                } else if let notice = model.groupComposerNotice(chat) {
                    Text(notice)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(14)
                        .background(.bar)
                } else {
                    ComposerAccessories(chat: chat, canMention: group != nil && !MediaModel.shared.recorder.active, mentions: mentions,
                                        link: linkDraft, draft: $draft)
                    inputBar
                }
            }
            .background(ChatWallpaperView(chat: chat).ignoresSafeArea())
            .chatExtras(chat: chat, title: title, extras: extras)
            .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
            .mediaErrors()
            .onChange(of: draft) { _, text in linkDraft.update(editing == nil ? text : "") }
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
                if let showInChat {
                    ToolbarItem(placement: .primaryAction) {
                        Button { showInChat(); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                    }
                }
            }
            .task {
                ChatsModel.shared.openThread = root
                await ChatsModel.shared.markThreadRead(chat, root: root)
            }
            .onDisappear { if ChatsModel.shared.openThread == root { ChatsModel.shared.openThread = nil } }
        }
    }

    // ---------------------------------------------------------------- Menü einer Nachricht

    /// Wie im Chat (Views/ChatView.swift), ohne Anpinnen und ohne weiteren Thread.
    @ViewBuilder
    private func menu(for m: ChatMessage) -> some View {
        if m.kind != .system && !m.deleted {
            Section {
                ForEach(["👍", "❤️", "😂", "😮", "😢", "🙏"], id: \.self) { e in
                    Button(e) { Task { await model.react(e, to: m) } }
                }
            }
            ChatMessageMenuExtras(message: m, extras: extras, thread: root)
            Button { startReply(m) } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
            Button { UIPasteboard.general.string = m.text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
            if m.media?.viewOnce == nil {
                Button { forwarding = m } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
            }
            ShareOutButton(message: m)
            if ChatTimelineList<EmptyView>.editable(m) {
                Button { startEdit(m) } label: { Label("Bearbeiten", systemImage: "pencil") }
            }
            if m.outgoing && m.poll != nil && !m.pollClosed {
                Button { Task { await model.closePoll(m) } } label: { Label("Umfrage beenden", systemImage: "checkmark.circle") }
            }
            if m.outgoing {
                Button(role: .destructive) { Task { await model.deleteForAll(m) } } label: { Label("Für alle löschen", systemImage: "trash") }
            } else if model.mayModerateDelete(m) {
                Button(role: .destructive) { Task { await model.moderateDelete(m) } } label: { Label("Für alle löschen", systemImage: "trash") }
            }
        }
        Button(role: .destructive) { Task { await model.deleteForMe(m) } } label: { Label("Für mich löschen", systemImage: "trash.slash") }
    }

    private func startReply(_ m: ChatMessage) {
        editing = nil
        replyTo = m
        focused = true
    }

    private func startEdit(_ m: ChatMessage) {
        editing = m
        replyTo = nil
        mentions.set(m.text, mentions: m.mentions)
        draft = m.text
        focused = true
    }

    // ---------------------------------------------------------------- Eingabe

    @ViewBuilder
    private var context: some View {
        if let m = editing ?? replyTo {
            HStack {
                Rectangle().fill(.tint).frame(width: 3)
                VStack(alignment: .leading, spacing: 2) {
                    Text(editing != nil ? "Bearbeiten" : "Antwort an \(model.name(of: m.outgoing ? model.myKey : (m.sender ?? m.chat)))")
                        .font(.caption.bold()).foregroundStyle(.tint)
                    Text(m.summaryText).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    if editing != nil {
                        draft = ""
                        mentions.set("")
                    }
                    editing = nil
                    replyTo = nil
                } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                .accessibilityLabel("Abbrechen")
            }
            .frame(height: 40)
            .padding(.horizontal, 12)
            .background(.bar)
        }
    }

    private var inputBar: some View {
        HStack(alignment: .bottom, spacing: 8) {
            if MediaModel.shared.recorder.active {
                RecordingBar()
            } else {
                AttachmentButton(draft: $draft, replyTo: $replyTo)
                ComposerField(text: $draft, focused: $focused, placeholder: String(localized: "Im Thread antworten"), identifier: "thread.input",
                              mentions: mentions, onSubmit: send)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
                    .overlay(alignment: .bottomTrailing) { if draft.isEmpty && editing == nil { ChatCameraButton(replyTo: $replyTo) } }
            }
            if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && editing == nil {
                VoiceRecordButton(replyTo: $replyTo)
            } else {
                Button(action: send) {
                    Image(systemName: editing != nil ? "checkmark.circle.fill" : "arrow.up.circle.fill").font(.system(size: 34))
                }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityLabel("Senden")
                .accessibilityIdentifier("thread.send")
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(.bar)
    }

    private func send() {
        let (text, spans) = mentions.finished(draft, memo: ComposerMemo.current)
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        draft = ""
        mentions.set("")
        if let m = editing {
            editing = nil
            Task { await model.edit(m, text: text, mentions: spans) }
            return
        }
        let link = linkDraft.take(for: text)
        // Echte Antwort im Thread oder – ohne – der Rückfall auf die Wurzel für Geräte ohne Threads (replyFallback).
        let reply = replyTo?.id ?? root
        replyTo = nil
        Task { await model.send(text, replyTo: reply, thread: root, mentions: spans, link: link) }
    }
}

/// Kopf des Threads im Verlauf (Chats/ChatViewExtras.swift): die Wurzel – bzw. „Ursprüngliche Nachricht nicht verfügbar“ – und
/// darunter „N Antworten“, sobald es welche gibt (ChatItems.ThreadHeader der App).
struct ThreadRootRows<Row: View>: View {
    let root: String
    let messages: [ChatMessage]
    @ViewBuilder let row: (ChatMessage) -> Row

    var body: some View {
        if let r = messages.first(where: { $0.id == root }) {
            row(r)
        } else {
            Text("Ursprüngliche Nachricht nicht verfügbar").font(.footnote).italic().foregroundStyle(.secondary).padding()
        }
        let n = messages.filter { $0.thread == root && $0.id != root }.count
        if n > 0 {
            Text(n == 1 ? String(localized: "1 Antwort") : String(localized: "\(n) Antworten"))
                .font(.caption.bold())
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 6)
                .accessibilityIdentifier("thread.replies")
        }
    }
}
