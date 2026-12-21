import MeshUpCore
import SwiftUI

/// Zustand der Chat-Ansicht für den Bereich Chats (eigene Datei, damit ChatView.swift nur Einzeiler braucht): Suche, Sprung zu
/// einer Nachricht, offene Blätter (Info, Reaktionen, Markierte, Threads, Medien, Hintergrund), schwebendes Datum, Pfeil nach
/// unten, Tipp-Anzeige.
@MainActor
@Observable
final class ChatExtras {
    /// Beim Öffnen ungelesen (für den Trenner); nil = noch nicht erfasst.
    var openedUnread: Int?
    var searching = false
    var query = ""
    var hitIndex = 0
    /// Sprungziel (Suche, Markierte, Antwortzitat) und kurz hervorgehobene Nachricht.
    var jump: String?
    var flash: String?
    var info: ChatMessage?
    var reactions: ChatMessage?
    var picker: ChatMessage?
    var showStarred = false
    var showThreads = false
    var showMedia = false
    var showWallpaper = false
    /// „Motiv ausschneiden“ (Sticker erstellen) und „Als Status posten“ aus einer Nachricht.
    var cutout: IdentifiedImage?
    var story: StoryFromChat?
    var thread: ThreadRoot?
    /// Großansicht aller Fotos und Videos, aufgegangen beim angetippten (Chats/MediaLightbox.swift).
    var lightbox: ChatMediaView.LightboxStart?
    var top: TopRow?
    var scrolling = false
    var atBottom = true
    var newBelow = 0
    /// Auswahl mehrerer Nachrichten (Chats/MessageSelection.swift); leer = keine.
    var selection = Set<String>()
    var selecting: Bool { !selection.isEmpty }
    private var scrollEnd: Task<Void, Never>?
    private var lastTyping: Date?

    struct ThreadRoot: Identifiable {
        let id: String
    }

    /// Treffer der Suche (älteste zuerst), nur Nachrichten der Haupt-Timeline.
    func hits(_ messages: [ChatMessage]) -> [String] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard searching, !q.isEmpty else { return [] }
        return messages.filter { !$0.deleted && $0.kind != .system && TextFormat.matches($0.text, q) }.map(\.id)
    }

    func scrolled(_ row: TopRow?) {
        guard row != top else { return }
        top = row
        scrolling = true
        scrollEnd?.cancel()
        scrollEnd = Task {
            try? await Task.sleep(for: .seconds(1.4))
            if !Task.isCancelled { withAnimation { scrolling = false } }
        }
    }

    /// „tippt …“ an den Chat wie die App: höchstens alle 3 s „ja“, beim Leeren „nein“ (Einzel- und Netz-Chats).
    func typed(_ text: String, chat: String, group: Bool) {
        guard !group, let m = AppModel.shared.messenger else { return }
        if !text.isEmpty {
            if let last = lastTyping, Date().timeIntervalSince(last) < 3 { return }
            lastTyping = Date()
            Task { await m.sendTyping(to: chat, typing: true) }
        } else if lastTyping != nil {
            lastTyping = nil
            Task { await m.sendTyping(to: chat, typing: false) }
        }
    }

    func stopTyping(_ chat: String) {
        guard lastTyping != nil, let m = AppModel.shared.messenger else { return }
        lastTyping = nil
        Task { await m.sendTyping(to: chat, typing: false) }
    }
}

// ---------------------------------------------------------------- Verlauf

/// Verlauf des Chats: Datums-Chips, Ungelesen-Trenner, Thread-Zusammenfassungen, wischen zum Antworten/Bearbeiten, schwebendes
/// Datum, Pfeil nach unten, Suche und Sprung zu Nachrichten.
struct ChatTimelineList<RowMenu: View>: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @Bindable var extras: ChatExtras
    let showsSenders: Bool
    let menu: (ChatMessage) -> RowMenu
    let reply: (ChatMessage) -> Void
    let edit: (ChatMessage) -> Void
    /// Gruppen: Name über der Blase angetippt (Kontaktanfrage bzw. Kontakt-Info, Contacts/ContactRequestSheet.swift).
    var senderTap: ((ChatMessage) -> Void)? = nil
    /// Thread-Ansicht (Chats/ThreadChatView.swift): nur dessen Antworten, oben die Wurzel mit „N Antworten“.
    var thread: String? = nil
    @State private var chats = ChatsModel.shared
    @State private var prefs = ChatPreferences.shared

    var body: some View {
        let messages = model.messages
        let items = TimelineItem.build(messages, unread: thread == nil ? extras.openedUnread ?? 0 : 0, thread: thread)
        let hits = extras.hits(messages)
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 4) {
                    if let thread { ThreadRootRows(root: thread, messages: messages) { row($0, messages) } }
                    ForEach(items) { item in
                        switch item {
                        case .day(let d):
                            DateChip(day: d)
                        case .unread(let n):
                            UnreadSeparator(count: n).id("unread")
                        case .message(let m):
                            if !AlbumLayout.hidden(m, in: messages) { row(m, messages) }
                        }
                    }
                    Color.clear.frame(height: 1).id("bottom")
                        .onAppear { extras.atBottom = true; extras.newBelow = 0 }
                        .onDisappear { extras.atBottom = false }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
            }
            .coordinateSpace(name: "timeline")
            .defaultScrollAnchor(.bottom)
            .scrollDismissesKeyboard(.interactively)
            .onPreferenceChange(TopRowKey.self) { row in
                MainActor.assumeIsolated { extras.scrolled(row) }
            }
            .overlay(alignment: .top) { FloatingDate(day: extras.top?.day, visible: extras.scrolling && !extras.atBottom) }
            .overlay(alignment: .bottomTrailing) {
                if !extras.atBottom {
                    ScrollDownButton(count: extras.newBelow) {
                        withAnimation { proxy.scrollTo("bottom", anchor: .bottom) }
                        extras.newBelow = 0
                    }
                    .padding(14)
                    .transition(.scale.combined(with: .opacity))
                }
            }
            .safeAreaInset(edge: .top, spacing: 0) {
                if extras.searching {
                    ChatSearchBar(query: $extras.query, hits: hits, index: $extras.hitIndex, jump: { extras.jump = $0 }) {
                        extras.searching = false
                        extras.query = ""
                    }
                }
            }
            .onChange(of: last(messages)?.id) { old, id in
                guard let id else { return }
                if extras.atBottom || last(messages)?.outgoing == true || old == nil {
                    withAnimation { proxy.scrollTo(AlbumLayout.visibleId(of: id, in: messages), anchor: .bottom) }
                } else if let last = last(messages), !last.outgoing, thread != nil || last.thread == nil || last.thread == last.id {
                    extras.newBelow += 1
                }
            }
            .onChange(of: extras.jump) { _, id in
                guard let id else { return }
                extras.jump = nil
                guard let m = messages.first(where: { $0.id == id }) else { return }
                // Antworten im Thread stehen nicht im Haupt-Verlauf: den Thread öffnen.
                if thread == nil, let root = m.thread, root != m.id {
                    extras.thread = .init(id: root)
                    return
                }
                withAnimation { proxy.scrollTo(AlbumLayout.visibleId(of: id, in: messages), anchor: .center) }
                extras.flash = id
                Task {
                    try? await Task.sleep(for: .seconds(1.6))
                    if extras.flash == id { withAnimation { extras.flash = nil } }
                }
            }
        }
        .environment(\.chatStarred, chats.starred)
        .environment(\.chatHighlight, extras.searching ? extras.query : nil)
        .onAppear {
            if extras.openedUnread == nil {
                let summary = model.chats.first { $0.contact.key == chat }
                extras.openedUnread = summary?.unread ?? 0
            }
        }
    }

    @ViewBuilder
    private func row(_ m: ChatMessage, _ messages: [ChatMessage]) -> some View {
        let quoted = m.replyTo.flatMap { id in messages.first { $0.id == id } }
        let album = AlbumLayout.parts(of: m, in: messages)
        // Eigener Schlüssel im Chat: in einer anonymen Gruppe das Pseudonym (AppModel+Groups.chatSelfKey).
        MessageRow(message: m, quoted: quoted, myKey: model.chatSelfKey(chat),
                   album: album,
                   sender: showsSenders && !m.outgoing ? model.senderName(m) : nil,
                   quotedSender: showsSenders ? quoted.map(model.senderName) : nil,
                   memberLinks: showsSenders) { choices in
            Task { await model.vote(m, choices: choices) }
        } onSender: {
            senderTap?(m)
        }
        .background {
            if extras.flash == m.id {
                RoundedRectangle(cornerRadius: 16).fill(Color.accentColor.opacity(0.18)).padding(-4).transition(.opacity)
            }
        }
        .id(m.id)
        .timelineRow(m)
        .swipeToReply(reply: extras.selecting || m.kind == .system || m.deleted ? nil : { reply(m) },
                      edit: !extras.selecting && prefs.swipeToEdit && Self.editable(m) ? { edit(m) } : nil)
        .contextMenu { if !extras.selecting { menu(m) } }
        // Auswahl mehrerer Nachrichten: Antippen schaltet um (Chats/MessageSelection.swift).
        .messageSelection(m, parts: album, extras: extras)
        NetMessageAddons(message: m)
        // Matrix-Gruppen: wer bis hier gelesen hat (Chats/ReadMarksViews.swift).
        if chat.isNetChat { NetReadMarksRow(chat: chat, ids: album.count > 1 ? album.map(\.id) : [m.id]) }
        if thread == nil, let summary = chats.threads[m.id], summary.replies > 0 {
            HStack {
                if m.outgoing { Spacer(minLength: 48) }
                ThreadSummaryRow(summary: summary, name: senderName) { extras.thread = .init(id: m.id) }
                if !m.outgoing { Spacer(minLength: 48) }
            }
        }
    }

    private func senderName(_ m: ChatMessage) -> String { m.outgoing ? String(localized: "Du") : model.senderName(m) }

    /// Jüngste Nachricht dieses Verlaufs (Haupt-Timeline bzw. Thread).
    private func last(_ messages: [ChatMessage]) -> ChatMessage? {
        guard let thread else { return messages.last }
        return messages.last { $0.thread == thread && $0.id != thread }
    }

    /// Bearbeiten geht bei eigenen Textnachrichten (wie im Menü).
    static func editable(_ m: ChatMessage) -> Bool {
        m.outgoing && !m.deleted && m.poll == nil && m.kind == .text && MediaContent.editable(m)
    }
}

// ---------------------------------------------------------------- Menüs

/// Zusätzliche Einträge im Menü einer Nachricht: weitere Reaktionen, Markieren, Thread, Reaktionen ansehen, Info.
struct ChatMessageMenuExtras: View {
    let message: ChatMessage
    let extras: ChatExtras
    /// In der Thread-Ansicht (Chats/ThreadChatView.swift): kein „Thread öffnen“ – keine verschachtelten Threads.
    var thread: String? = nil
    @State private var chats = ChatsModel.shared

    var body: some View {
        if message.kind != .system && !message.deleted {
            Button { extras.picker = message } label: { Label("Weitere Reaktionen", systemImage: "face.smiling") }
            let starred = chats.starred.contains(message.id)
            Button {
                Task { await chats.setStarred(message, !starred) }
            } label: { Label(starred ? "Markierung entfernen" : "Markieren", systemImage: starred ? "star.slash" : "star") }
            if thread == nil, let s = chats.threads[message.id], s.replies > 0 {
                Button { extras.thread = .init(id: message.id) } label: { Label("Thread öffnen", systemImage: "bubble.left.and.text.bubble.right") }
            }
            if !message.reactions.isEmpty {
                Button { extras.reactions = message } label: { Label("Reaktionen ansehen", systemImage: "heart.text.square") }
            }
            if message.outgoing {
                Button { extras.info = message } label: { Label("Info", systemImage: "info.circle") }
            }
            if let sticker = message.media?.sticker, !sticker.lottie {
                Button { Task { await AppModel.shared.messenger?.saveSticker(from: message, favorite: true); await StickerModel.shared.reload() } } label: {
                    Label("Zu Favoriten", systemImage: "star.circle")
                }
            }
            if GalleryMedia.isVisual(message) {
                if !GalleryMedia.isVideo(message) {
                    Button { Task { if let i = await GalleryMedia.image(message) { extras.cutout = IdentifiedImage(image: i) } } } label: {
                        Label("Motiv ausschneiden", systemImage: "scissors")
                    }
                }
                Button { Task { extras.story = await StoryFromChat.make(message) } } label: { Label("Als Status posten", systemImage: "circle.dashed") }
            }
        }
        // Mehrere Nachrichten auswählen (Chats/MessageSelection.swift).
        MessageSelectButton(message: message, extras: extras)
    }
}

/// Foto bzw. Video einer Nachricht für den Status-Editor (wie ui/stories/StoryFromChat.kt) – nur, was ganz auf dem Gerät liegt.
struct StoryFromChat: Identifiable {
    let id = UUID()
    var photo: Data?
    var video: URL?

    @MainActor
    static func make(_ m: ChatMessage) async -> StoryFromChat? {
        if GalleryMedia.isVideo(m) {
            guard let url = await AppModel.shared.fileURL(m) else { MediaModel.shared.error = String(localized: "Das Video ist noch nicht geladen"); return nil }
            return StoryFromChat(video: url)
        }
        guard let data = await GalleryMedia.imageData(m) else { MediaModel.shared.error = String(localized: "Das Foto ist noch nicht geladen"); return nil }
        return StoryFromChat(photo: data)
    }
}

/// Zusätzliche Einträge im ⋮-Menü des Chats: Suchen, Medien, Markierte, Threads (mit Zahl ungelesener), Hintergrund.
struct ChatMenuExtras: View {
    let chat: String
    let extras: ChatExtras
    @State private var chats = ChatsModel.shared

    var body: some View {
        Button { extras.searching = true } label: { Label("Suchen", systemImage: "magnifyingglass") }
        Button { extras.showMedia = true } label: { Label("Medien, Links und Doks", systemImage: "photo.on.rectangle") }
        Button { extras.showStarred = true } label: { Label("Markierte Nachrichten", systemImage: "star") }
        Button { extras.showThreads = true } label: {
            let n = chats.unreadThreads
            Label(n > 0 ? String(localized: "Threads (\(n) ungelesen)") : String(localized: "Threads"), systemImage: "bubble.left.and.text.bubble.right")
        }
        Button { extras.showWallpaper = true } label: { Label("Hintergrund", systemImage: "paintbrush") }
    }
}

// ---------------------------------------------------------------- Blätter

struct ChatExtrasSheets: ViewModifier {
    @Environment(AppModel.self) private var model
    let chat: String
    let title: String
    @Bindable var extras: ChatExtras

    func body(content: Content) -> some View {
        content
            // Foto bzw. Video in einer Blase angetippt: Großansicht mit allen Medien des Chats (Chats/MediaLightbox.swift).
            .environment(\.chatLightbox) { m in extras.lightbox = .init(id: m.id) }
            .fullScreenCover(item: $extras.lightbox) { start in
                MediaLightbox(items: model.messages.filter(LightboxRules.shows), startId: start.id, chat: chat) { m in
                    extras.lightbox = nil
                    extras.jump = m.id
                }
            }
            .sheet(item: $extras.info) { m in MessageInfoView(message: m) }
            // Wer reagiert hat – in Ankündigungsgruppen mit „N weitere Mitglieder“ (Views/Social/TallyViews.swift).
            .sheet(item: $extras.reactions) { m in MessageDetailsSheet(details: .reactions(m.id), chat: m.chat) }
            .sheet(item: $extras.picker) { m in
                ReactionPicker { e in Task { await model.react(e, to: m) } }
            }
            .sheet(isPresented: $extras.showStarred) {
                NavigationStack {
                    StarredMessagesView(chat: chat) { m in extras.jump = m.id }
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { extras.showStarred = false } } }
                }
            }
            .sheet(isPresented: $extras.showThreads) {
                ThreadsListView(chat: chat) { root in
                    Task {
                        try? await Task.sleep(for: .milliseconds(400))
                        extras.thread = .init(id: root)
                    }
                }
            }
            .sheet(item: $extras.thread) { t in
                ThreadView(chat: chat, root: t.id, title: title) { extras.jump = t.id }
            }
            .sheet(isPresented: $extras.showMedia) {
                ChatMediaView(chat: chat, title: title) { m in extras.jump = m.id }
            }
            .sheet(isPresented: $extras.showWallpaper) {
                NavigationStack {
                    WallpaperEditorView(chat: chat)
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { extras.showWallpaper = false } } }
                }
            }
            .fullScreenCover(item: $extras.cutout) { c in StickerCreatorView(image: c.image, chat: chat) }
            .fullScreenCover(item: $extras.story) { s in
                if let url = s.video { VideoStoryComposer(url: url) } else if let data = s.photo { PhotoStoryComposer(data: data) }
            }
            .onDisappear { extras.stopTyping(chat) }
    }
}

extension View {
    func chatExtras(chat: String, title: String, extras: ChatExtras) -> some View {
        modifier(ChatExtrasSheets(chat: chat, title: title, extras: extras))
    }
}

/// „Anpinnen“ mit Dauer wie in der App (ui/chat/Pinned.kt): 24 Stunden, 7 Tage (Vorgabe) oder 30 Tage; angepinnt „Lösen“.
struct PinMenu: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage

    static let days: [(days: Int64, title: LocalizedStringKey)] = [(1, "24 Stunden"), (7, "7 Tage"), (30, "30 Tage")]

    var body: some View {
        if message.pinnedUntil > Store.now() {
            Button { Task { await model.pin(message, on: false) } } label: { Label("Lösen", systemImage: "pin.slash") }
        } else {
            Menu {
                ForEach(Self.days, id: \.days) { choice in
                    Button(choice.title) {
                        Task { try? await model.messenger?.pin(message.id, in: message.chat, durationMs: choice.days * 86_400_000) }
                    }
                }
            } label: { Label("Anpinnen", systemImage: "pin") }
        }
    }
}

/// Geplante Nachricht über dem Eingabefeld: Antippen bearbeitet (Text und Zeitpunkt), langer Druck: „Jetzt senden“,
/// „Bearbeiten“, „Löschen“ (Kern: Chats/Messenger+Scheduled.swift).
struct ScheduledRowActions: ViewModifier {
    @Environment(AppModel.self) private var model
    let scheduled: ScheduledMessage
    @State private var editing = false

    func body(content: Content) -> some View {
        content
            .contentShape(Rectangle())
            .onTapGesture { editing = true }
            .contextMenu {
                Button { Task { await model.messenger?.sendScheduledNow(scheduled.id) } } label: {
                    Label("Jetzt senden", systemImage: "paperplane")
                }
                Button { editing = true } label: { Label("Bearbeiten", systemImage: "pencil") }
                Button(role: .destructive) { Task { await model.cancelScheduled(scheduled.id) } } label: {
                    Label("Löschen", systemImage: "trash")
                }
            }
            .accessibilityAction(named: "Jetzt senden") { Task { await model.messenger?.sendScheduledNow(scheduled.id) } }
            .sheet(isPresented: $editing) {
                // Geplante Medien: Bildunterschriften je Teil (Chats/ScheduledMediaViews.swift).
                if scheduled.media != nil { ScheduledMediaEditSheet(scheduled: scheduled) } else { ScheduledEditSheet(scheduled: scheduled) }
            }
    }
}

struct ScheduledEditSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let scheduled: ScheduledMessage
    @State private var text = ""
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            Form {
                TextField("Nachricht", text: $text, axis: .vertical).lineLimit(2...8)
                    .accessibilityIdentifier("scheduled.text")
                DatePicker("Senden am", selection: $date, in: Date()...)
                Button { Task { await model.messenger?.sendScheduledNow(scheduled.id); dismiss() } } label: {
                    Label("Jetzt senden", systemImage: "paperplane")
                }
            }
            .navigationTitle("Geplante Nachricht")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Sichern") {
                        let ms = Int64(date.timeIntervalSince1970 * 1000)
                        Task { await model.messenger?.updateScheduled(scheduled.id, text: text, at: ms) }
                        dismiss()
                    }
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            text = scheduled.text
            date = Date(timeIntervalSince1970: Double(scheduled.sendAt) / 1000)
        }
    }
}

/// Punkt am ⋮-Menü, solange Threads des Chats ungelesene Antworten haben (wie die App).
struct ThreadUnreadDot: View {
    @State private var chats = ChatsModel.shared

    var body: some View {
        if chats.unreadThreads > 0 {
            Circle().fill(.tint).frame(width: 8, height: 8).offset(x: 2, y: -2)
                .accessibilityLabel("Ungelesene Antworten in Threads")
        }
    }
}
