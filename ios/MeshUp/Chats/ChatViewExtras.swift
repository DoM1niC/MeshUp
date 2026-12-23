import MeshUpCore
import SwiftUI

/// Zustand der Chat-Ansicht (Chat, Thread, Broadcast-Liste): Suche, Sprung zu einer Nachricht, offene Blätter (Info, Reaktionen,
/// Markierte, Threads, Medien, Hintergrund), schwebendes Datum, Pfeil nach unten, eigene Tipp-Anzeige. Der Verlauf selbst steht in
/// Chats/ChatTimeline.swift.
@MainActor
@Observable
final class ChatExtras {
    var searching = false
    var query = ""
    /// Treffer der Suche, älteste zuerst, und der gezeigte.
    var hits = [String]()
    var hitIndex = 0
    /// Sprungziel (Suche, Markierte, Antwortzitat) und kurz hervorgehobene Zeile.
    var jump: String?
    private(set) var flashed: String?
    var info: ChatMessage?
    var reactions: ChatMessage?
    var picker: ChatMessage?
    var forwarding: MessageBatch?
    /// „Nachricht löschen?“ (Chats/MessageMenu.swift).
    var deleting: MessageBatch?
    /// „Umfrage beenden?“
    var closingPoll: ChatMessage?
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
    /// Tag der obersten Zeile (ms), solange gescrollt wird schwebt er oben.
    private(set) var topDay: Int64?
    private(set) var scrolling = false
    var atBottom = true
    var newBelow = 0
    var loadingOlder = false
    /// Auswahl mehrerer Nachrichten (Chats/MessageSelection.swift); leer = keine.
    var selection = Set<String>()
    var selecting: Bool { !selection.isEmpty }
    @ObservationIgnored private var scrollEnd: Task<Void, Never>?
    @ObservationIgnored private var flashEnd: Task<Void, Never>?
    @ObservationIgnored private var lastTyping: Date?

    struct ThreadRoot: Identifiable {
        let id: String
    }

    /// Nachrichten zum Weiterleiten bzw. Löschen (ein Album zählt mit allen Teilen).
    struct MessageBatch: Identifiable {
        let id = UUID()
        let messages: [ChatMessage]
    }

    /// Eine andere Zeile ist oben: gerade wird gescrollt.
    func scrolled(day: Int64?) {
        if day != topDay { topDay = day }
        if !scrolling { withAnimation(.easeOut(duration: 0.15)) { scrolling = true } }
        scrollEnd?.cancel()
        scrollEnd = Task {
            try? await Task.sleep(for: .seconds(1.4))
            if !Task.isCancelled { withAnimation { scrolling = false } }
        }
    }

    func reachedBottom() {
        atBottom = true
        if newBelow != 0 { newBelow = 0 }
    }

    func flash(_ row: String) {
        withAnimation(.easeOut(duration: 0.2)) { flashed = row }
        flashEnd?.cancel()
        flashEnd = Task {
            try? await Task.sleep(for: .seconds(1.6))
            if !Task.isCancelled { withAnimation(.easeOut(duration: 0.9)) { flashed = nil } }
        }
    }

    /// „tippt …“ an den Chat wie die App: höchstens alle 3 s „ja“, beim Leeren „nein“.
    func typed(_ text: String, chat: String) {
        guard let m = AppModel.shared.messenger else { return }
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

// ---------------------------------------------------------------- Menüs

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
                ChatLightbox(chat: chat, startId: start.id) { m in
                    extras.lightbox = nil
                    extras.jump = m.id
                }
            }
            .sheet(item: $extras.info) { m in MessageInfoView(message: m) }
            // Wer reagiert hat – in Ankündigungsgruppen mit „N weitere Mitglieder“ (Views/Social/TallyViews.swift).
            .sheet(item: $extras.reactions) { m in MessageDetailsSheet(details: .reactions(m.id), chat: m.chat) }
            .sheet(item: $extras.picker) { m in
                EmojiPickerSheet(title: "Reagieren") { e in Task { await model.react(e, to: m) } }
            }
            .sheet(item: $extras.forwarding, onDismiss: { extras.selection = [] }) { batch in ForwardTargetsSheet(messages: batch.messages) }
            .modifier(DeleteMessagesDialog(batch: $extras.deleting) { extras.selection = [] })
            .alert("Umfrage beenden?", isPresented: Binding(get: { extras.closingPoll != nil }, set: { if !$0 { extras.closingPoll = nil } }),
                   presenting: extras.closingPoll) { m in
                Button("Abbrechen", role: .cancel) {}
                Button("Beenden", role: .destructive) { Task { await model.closePoll(m) } }
            } message: { _ in Text("Danach kann niemand mehr abstimmen.") }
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

/// Geplante Nachrichten des offenen Chats über der Eingabe (ScheduledChip der App): die nächste mit Zeitpunkt, mehrere aufklappbar.
struct ScheduledRows: View {
    @Environment(AppModel.self) private var model
    @State private var open = false

    var body: some View {
        let list = model.openScheduled
        VStack(spacing: 0) {
            if let first = list.first {
                VStack(spacing: 0) {
                    row(first, more: list.count - 1)
                    if open {
                        ForEach(list.dropFirst()) { s in
                            Divider().padding(.leading, 44)
                            row(s, more: 0)
                        }
                    }
                }
                .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous))
                .padding(.horizontal, 10)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy(duration: 0.25), value: list.map(\.id))
    }

    private func row(_ s: ScheduledMessage, more: Int) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "clock").foregroundStyle(MeshTheme.accent)
            ScheduledRowLabel(scheduled: s)
            Spacer(minLength: 4)
            Text(Date(timeIntervalSince1970: Double(s.sendAt) / 1000), format: .dateTime.day().month().hour().minute())
                .font(.caption).foregroundStyle(.secondary)
            if more > 0 {
                Button { withAnimation(.snappy) { open.toggle() } } label: {
                    HStack(spacing: 2) {
                        if !open { Text("+\(more)") }
                        Image(systemName: open ? "chevron.down" : "chevron.up")
                    }
                    .font(.caption.weight(.semibold))
                    .frame(minHeight: 32)
                    .contentShape(Rectangle())
                }
                .accessibilityLabel(open ? "Weniger" : "Alle geplanten Nachrichten")
            }
            Button { Task { await model.cancelScheduled(s.id) } } label: {
                Image(systemName: "xmark").font(.footnote.weight(.bold)).foregroundStyle(.secondary).frame(width: 28, height: 32).contentShape(Rectangle())
            }
            .accessibilityLabel("Geplante Nachricht verwerfen")
        }
        .buttonStyle(.plain)
        .font(.footnote)
        .padding(.leading, 14)
        .padding(.trailing, 8)
        .padding(.vertical, 6)
        .modifier(ScheduledRowActions(scheduled: s))
    }
}
