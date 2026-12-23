import MeshUpCore
import SwiftUI

/// Chatliste (ChatsTab der App): neueste zuerst, darüber Filter-Chips, „Gesperrte Chats“ und „Archiviert“. Oben Einstellungen und
/// „Mehr“, rechts Notruf und „Neuer Chat“.
struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var path: [String] = []
    @State private var showAdd = false
    @State private var showNew = false
    @State private var showSettings = false
    @State private var showStarred = false
    @State private var query = ""
    @State private var hits: [ChatMessage] = []
    /// Mehrfachauswahl (Chats/ChatListTools.swift).
    @State private var selection = ChatSelection.shared

    /// Ziel „Archiviert“ im Navigationspfad (sonst stehen darin Chat-IDs).
    private static let archive = "archive"

    var body: some View {
        @Bindable var model = model
        let selecting = selection.active && !selection.inArchive
        NavigationStack(path: $path) {
            // Auswählbar nur beim Auswählen – sonst öffnet Antippen den Chat (Chats/ChatListTools.swift).
            List(selection: selecting ? $selection.ids : nil) {
                if !query.isEmpty {
                    // Chats nach Namen, darunter die Nachrichten mit Sprung (Chats/ChatListTools.swift).
                    ChatSearchResults(query: query, hits: hits) { path = [$0] }
                } else if model.chats.isEmpty {
                    emptyState
                } else {
                    // Filter-Chips und eigene Listen (Chats/ChatListExtras.swift).
                    ChatFilterChips()
                    ConnectionHint(status: model.status)
                    // Einmal fragen: „Telefonnummer verknüpfen?“ (Chats/DiscoveryPromptCard.swift).
                    DiscoveryPromptCard()
                    if ChatListFilter.shared.effective == .all {
                        LockedChatsRow()
                        archiveRow
                    }
                    let shown = ChatListFilter.shared.apply(model.chats.filter { !$0.settings.archived && !AccountModel.shared.isLocked($0.id) })
                    ForEach(shown) { chat in ChatListRow(chat: chat) { path = [chat.id] } }
                    if shown.isEmpty, ChatListFilter.shared.effective != .all {
                        if case .list(let id) = ChatListFilter.shared.effective, let list = ChatsModel.shared.lists.first(where: { $0.id == id }) {
                            // Gewählte Liste ohne Chats: gleich zum Hinzufügen.
                            VStack(spacing: 12) {
                                Text("Noch keine Chats in dieser Liste").foregroundStyle(.secondary)
                                Button("Personen oder Gruppen hinzufügen") { ChatListFilter.shared.editing = list }.quietButton()
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 24)
                            .listRowSeparator(.hidden)
                        } else {
                            Text("Keine Chats").foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.vertical, 24).listRowSeparator(.hidden)
                        }
                    }
                }
            }
            .listStyle(.plain)
            .searchable(text: $query, prompt: "Suchen …")
            .onChange(of: query) { _, q in
                Task {
                    hits = await model.search(q)
                    // Geheimcode in der Suche öffnet die gesperrten Chats.
                    if await AccountModel.shared.checkSecret(q) { query = "" }
                }
            }
            .navigationTitle("Chats")
            .navigationDestination(for: String.self) { key in
                if key == Self.archive {
                    ArchivedChatsView { path = [Self.archive, $0] }
                } else if BroadcastRules.isListId(key) {
                    BroadcastChatView(list: key)
                } else {
                    ChatView(chat: key)
                }
            }
            .lockedChatsDestination()
            .chatListSelection()
            .toolbar {
                if !selecting {
                    ToolbarItemGroup(placement: .topBarLeading) {
                        Button { showSettings = true } label: { Image(systemName: "gearshape") }
                            .accessibilityLabel("Einstellungen")
                            .accessibilityIdentifier("chats.settings")
                        Menu {
                            Button { selection.start(nil) } label: { Label("Chats auswählen", systemImage: "checkmark.circle") }
                                .disabled(model.chats.isEmpty)
                            Button { showStarred = true } label: { Label("Markierte Nachrichten", systemImage: "star") }
                            Button { ChatListFilter.shared.ordering = true } label: { Label("Listen ordnen", systemImage: "arrow.up.arrow.down") }
                                .disabled(model.chats.isEmpty)
                        } label: { Image(systemName: "ellipsis") }
                            .accessibilityLabel("Mehr")
                            .accessibilityIdentifier("chats.more")
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        // Notruf (Calls/SosView), nur wenn eingeschaltet.
                        SosToolbarButton()
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showNew = true } label: { Image(systemName: "square.and.pencil") }
                            .accessibilityLabel("Neuer Chat")
                            .accessibilityIdentifier("chats.new")
                    }
                }
            }
            .sheet(isPresented: $showNew) {
                NewChatView { path = [$0] }
            }
            .sheet(isPresented: $showAdd) {
                AddContactView(scan: true) { chat in
                    showAdd = false
                    path = [chat]
                }
            }
            .sheet(isPresented: $showSettings) {
                SettingsView()
            }
            .sheet(isPresented: $showStarred) {
                NavigationStack {
                    StarredMessagesView()
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Fertig") { showStarred = false } } }
                }
            }
            .onChange(of: model.pendingChat) { _, chat in
                if let chat {
                    showStarred = false
                    showSettings = false
                    path = [chat]
                    model.pendingChat = nil
                }
            }
            .sheet(item: $model.incomingCard) { card in
                ConfirmContactView(card: card) { chat in
                    model.incomingCard = nil
                    if let chat { path = [chat] }
                }
            }
            .modifier(GroupListAdditions(path: $path))
            .modifier(LiveMapListAdditions())
        }
    }

    /// „Archiviert“ (ArchivedEntry der App): rechts, wie viele Chats darin Neues haben, sonst wie viele es sind.
    @ViewBuilder private var archiveRow: some View {
        let archived = model.archivedChats
        if !archived.isEmpty {
            let unread = archived.filter { $0.unread > 0 || ChatsModel.shared.hasUnreadMark($0.id) }.count
            NavigationLink(value: Self.archive) {
                HStack {
                    Label("Archiviert", systemImage: "archivebox")
                    Spacer()
                    Text("\(unread > 0 ? unread : archived.count)")
                        .font(.subheadline.weight(unread > 0 ? .bold : .regular))
                        .foregroundStyle(unread > 0 ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                }
            }
            .accessibilityIdentifier("chats.archive")
        }
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "qrcode")
                .font(.system(size: 44))
                .foregroundStyle(.secondary)
            Text("Noch keine Chats")
                .font(.headline)
            Text("Zeig deinen QR-Code oder scanne den eines Kontakts.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Kontakt hinzufügen") { showAdd = true }
                .prominentButton()
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 60)
        .listRowSeparator(.hidden)
    }
}

/// Ein Chat in der Liste bzw. im Archiv: antippen öffnet ihn, gedrückt halten das Menü mit Vorschau; nach rechts wischen
/// gelesen/ungelesen und anheften, nach links archivieren und stummschalten.
struct ChatListRow: View {
    @Environment(AppModel.self) private var model
    let chat: ChatSummary
    let open: () -> Void

    var body: some View {
        NavigationLink(value: chat.id) {
            ChatRow(chat: chat, online: model.isOnline(chat.id), typing: model.typing[chat.id] != nil)
                .accessibilityIdentifier("chats.row")
        }
        .chatRowMenu(chat, open: open)
        .swipeActions(edge: .leading) {
            ChatReadButton(chat: chat)
            // Im Archiv kein Anheften (ArchivedChatsScreen der App).
            if !chat.settings.archived {
                Button { Task { await model.updateChat(chat.id) { $0.pinned.toggle() } } } label: {
                    Label(chat.settings.pinned ? "Lösen" : "Anheften", systemImage: chat.settings.pinned ? "pin.slash" : "pin")
                }
                .tint(.orange)
            }
        }
        .swipeActions(edge: .trailing) {
            Button { Task { await ChatBulk.archive([chat.id], !chat.settings.archived) } } label: {
                Label(chat.settings.archived ? "Zurückholen" : "Archivieren", systemImage: chat.settings.archived ? "tray.and.arrow.up" : "archivebox")
            }
            .tint(.gray)
            Button { Task { await model.updateChat(chat.id) { $0.mutedUntil = $0.muted ? 0 : Int64.max / 2 } } } label: {
                Label(chat.settings.muted ? "Stumm aus" : "Stumm", systemImage: chat.settings.muted ? "bell" : "bell.slash")
            }
            .tint(.indigo)
        }
    }
}

/// „Archiviert“ (ArchivedChatsScreen der App) – mit eigener Mehrfachauswahl.
struct ArchivedChatsView: View {
    @Environment(AppModel.self) private var model
    let open: (String) -> Void
    @State private var selection = ChatSelection.shared

    var body: some View {
        let chats = model.archivedChats
        let selecting = selection.active && selection.inArchive
        List(selection: selecting ? $selection.ids : nil) {
            if chats.isEmpty {
                ContentUnavailableView("Keine archivierten Chats", systemImage: "archivebox")
                    .listRowSeparator(.hidden)
            } else {
                ForEach(chats) { chat in ChatListRow(chat: chat) { open(chat.id) } }
                Text("Archivierte Chats bleiben archiviert, auch wenn neue Nachrichten kommen.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden)
            }
        }
        .listStyle(.plain)
        .navigationTitle("Archiviert")
        .navigationBarTitleDisplayMode(.inline)
        .chatListSelection(archive: true)
        .toolbar {
            if !selecting, !chats.isEmpty {
                ToolbarItem(placement: .primaryAction) { Button("Auswählen") { selection.start(nil, archive: true) } }
            }
        }
        .onDisappear { if selection.inArchive { selection.end() } }
    }
}

extension AppModel {
    /// Archivierte Chats ohne gesperrte (die stehen nur unter „Gesperrte Chats“) und ohne gelöschte.
    var archivedChats: [ChatSummary] {
        chats.filter { $0.settings.archived && !AccountModel.shared.isLocked($0.id) && !ChatsModel.shared.hidden.contains($0.id) }
    }

    /// Chats mit Neuem für die Zahl am Reiter „Chats“ (ohne archivierte und gesperrte – die zählen an ihrem Eintrag).
    var unreadChatCount: Int {
        // Auch die von Hand als ungelesen markierten.
        chats.filter { ($0.unread > 0 || ChatsModel.shared.hasUnreadMark($0.id)) && !$0.settings.archived && !AccountModel.shared.isLocked($0.id) }.count
    }
}

struct ChatRow: View {
    let chat: ChatSummary
    let online: Bool
    let typing: Bool

    var body: some View {
        HStack(spacing: 12) {
            if chat.broadcast != nil {
                BroadcastAvatar()
            } else if let g = chat.group {
                GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash)
            } else {
                let author = StatusModel.shared.author(ofChat: chat.id)
                let ring = StatusModel.shared.ring(for: author)
                let avatar = AvatarView(key: chat.contact.key, name: chat.contact.displayName, online: online, ring: ring)
                if ring == .none {
                    avatar
                } else {
                    // Ring antippen öffnet den Status, die übrige Zeile den Chat.
                    Button { StatusModel.shared.open(author: author) } label: { avatar }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Status von \(chat.contact.displayName) ansehen")
                }
            }
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(chat.contact.displayName)
                        .font(.headline)
                        .lineLimit(1)
                    NetChatBadge(chat: chat.id)
                    if chat.settings.pinned { Image(systemName: "pin.fill").font(.caption).foregroundStyle(.secondary) }
                    if chat.settings.muted { Image(systemName: "bell.slash.fill").font(.caption).foregroundStyle(.secondary) }
                    if chat.contact.verified {
                        Image(systemName: "checkmark.seal.fill")
                            .font(.caption)
                            .foregroundStyle(.tint)
                    }
                    Spacer()
                    if let last = chat.last {
                        Text(MessageText.time(last.receivedAt))
                            .font(.caption)
                            .foregroundStyle(chat.unread > 0 ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                    }
                }
                HStack(spacing: 4) {
                    if typing {
                        ChatRowTyping(chat: chat.contact.key, group: chat.group != nil || NetworksModel.shared.chats[chat.contact.key]?.isDirect == false)
                    } else if !chat.settings.draft.isEmpty {
                        Text("Entwurf: \(chat.settings.draft)").foregroundStyle(.red).lineLimit(1)
                    } else if let last = chat.last {
                        // Symbol und Text (Chats/MessageLine.swift).
                        MessageLine(message: last, sender: GroupNoteText.sender(chat, last), ticks: true)
                    } else if !chat.contact.saved {
                        Text("Kontaktanfrage")
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    ChatRowMarks(chat: chat)
                    if chat.unread > 0 {
                        Text("\(chat.unread)")
                            .font(.caption.bold())
                            .foregroundStyle(MeshTheme.onAccent)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(.tint))
                    }
                }
                .font(.subheadline)
            }
        }
        .padding(.vertical, 4)
        // Einzelchat im Netz ohne Bild (neu bzw. geleert): holen, sobald die Zeile zu sehen ist (Networks.ensureShownAvatar der App).
        .task(id: chat.id) {
            guard chat.id.isNetChat, ProfileModel.shared.avatars[chat.contact.key] == nil else { return }
            await AppModel.shared.messenger?.ensureShownNetAvatar(chat: chat.id)
        }
    }
}

/// Runder Platzhalter mit Initialen; die Farbe hängt am Schlüssel (dieselbe wie auf Android). Grüner Punkt = gerade verbunden.
struct Avatar: View {
    let name: String
    let key: String
    var online = false
    var size: CGFloat = 48

    var body: some View {
        let colors = MeshTheme.chat.initials(for: key)
        Circle()
            .fill(colors.background)
            .frame(width: size, height: size)
            .overlay(
                Group {
                    if let initials {
                        Text(initials).font(.system(size: size * (initials.count > 1 ? 0.36 : 0.42), weight: .medium))
                    } else {
                        Image(systemName: "person.fill").font(.system(size: size * 0.45))
                    }
                }
                .foregroundStyle(colors.text)
            )
            .overlay(alignment: .bottomTrailing) {
                if online {
                    Circle()
                        .fill(.green)
                        .frame(width: size * 0.26, height: size * 0.26)
                        .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 2))
                }
            }
            .accessibilityHidden(true)
    }

    /// „Laura“ → „L“, „Michael Schüler“ → „MS“; Kurzkennungen („~1a2b…“) bekommen keine (initialsOf der App).
    private var initials: String? {
        guard !name.hasPrefix("~") else { return nil }
        let letters = name.split(whereSeparator: \.isWhitespace).compactMap { $0.first { $0.isLetter || $0.isNumber } }
        guard let first = letters.first else { return nil }
        return (letters.count > 1 ? "\(first)\(letters.last!)" : "\(first)").uppercased()
    }
}

/// Hinweis über der Liste, wenn seit ein paar Sekunden kein Mesh-Node verbunden ist (beim Start dauert das kurz).
struct ConnectionHint: View {
    let status: ConnectionStatus
    @State private var shown = false

    var body: some View {
        Group {
            if shown, status.nodes.isEmpty {
                Label("Kein Mesh-Node verbunden", systemImage: "wifi.slash")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden)
                    .accessibilityIdentifier("chats.offline")
            }
        }
        .task(id: status.nodes.isEmpty) {
            shown = false
            guard status.nodes.isEmpty, (try? await Task.sleep(for: .seconds(6))) != nil else { return }
            withAnimation { shown = true }
        }
    }
}

enum MessageText {
    /// Zeit in der Chatliste: heute die Uhrzeit, gestern „Gestern“, sonst das Datum.
    static func time(_ ms: Int64) -> String {
        let date = Date(timeIntervalSince1970: Double(ms) / 1000)
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return date.formatted(date: .omitted, time: .shortened) }
        if calendar.isDateInYesterday(date) { return String(localized: "Gestern") }
        return date.formatted(date: .numeric, time: .omitted)
    }

    /// Hinweis im Verlauf (Gruppe, Netz, Anruf, Selbstlöschen, Kontaktanfrage). Was eine neuere Fassung hineingeschrieben hat und
    /// diese nicht kennt, steht als solches da – nicht als irgendein anderer Hinweis.
    static func system(_ m: ChatMessage) -> String {
        if let note = GroupNoteText.text(m.text) { return note }
        if let call = CallText.chat(m.text, outgoing: m.outgoing) { return call }
        if let intro = IntroText.text(m.text) { return intro }
        if m.text.hasPrefix("timer:") { return TimerChoice.text(Int64(m.text.dropFirst(6)) ?? 0) }
        return String(localized: "Hinweis – in dieser Version noch nicht unterstützt")
    }

    @MainActor
    static func preview(_ m: ChatMessage) -> String {
        if m.deleted { return String(localized: "Diese Nachricht wurde gelöscht.") }
        if m.sharedStory { return String(localized: "Hat einen Status geteilt") }
        if m.poll != nil { return "📊 " + m.text }
        if let media = m.media?.preview(text: m.text, outgoing: m.outgoing, details: FileLabels.shared.details(m)) { return media }
        if m.hasImage { return "📷 " + (m.text.isEmpty ? String(localized: "Foto") : m.text) }
        switch m.kind {
        case .system:
            return system(m)
        case .unsupported: return m.text.isEmpty ? String(localized: "Medien – in dieser Version noch nicht unterstützt") : m.text
        // Geteilter Feed-Beitrag: nicht der lange Link (Views/Social/FeedChatViews.swift).
        case .text: return FeedShareCard.preview(m) ?? m.text
        }
    }
}

/// Vorschauzeile, solange das Gegenüber schreibt bzw. eine Sprachnachricht aufnimmt (wie die Chatliste der App): drei
/// hüpfende Punkte vor „schreibt“, beim Aufnehmen davor das pulsierende rote Mikro – ohne „…“, die Punkte sagen es schon.
struct ChatRowTyping: View {
    @Environment(AppModel.self) private var model
    let chat: String
    /// Gruppe: „jemand schreibt“.
    var group = false

    var body: some View {
        let recording = model.typing[chat]?.contains(where: \.recording) == true
        HStack(spacing: 0) {
            if recording { RecordingMic().padding(.trailing, 4) }
            TypingDots().padding(.trailing, 6)
            Group {
                if group {
                    Text(recording ? "jemand nimmt eine Sprachnachricht auf" : "jemand schreibt")
                } else {
                    Text(recording ? "nimmt Sprachnachricht auf" : "schreibt")
                }
            }
            .lineLimit(1)
        }
        .foregroundStyle(.tint)
    }
}

/// Drei kleine Punkte, die nacheinander hüpfen (TypingDots der App): je Durchgang 1,2 s, um 150 ms versetzt, oben nach
/// 200 ms und 200 ms später wieder unten. Mit „Bewegung reduzieren“ leuchten sie nur auf. Farbe: der Vordergrund.
struct TypingDots: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var dot: CGFloat = 5
    @State private var start = Date()

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30)) { context in
            let elapsed = context.date.timeIntervalSince(start)
            HStack(spacing: 3) {
                ForEach(0..<3, id: \.self) { i in
                    let lift = Self.lift(elapsed, index: i)
                    Circle()
                        .frame(width: dot, height: dot)
                        .opacity(0.5 + 0.5 * lift)
                        .offset(y: reduceMotion ? 0 : -3 * lift)
                }
            }
            // Platz fürs Hüpfen, damit nichts über die Zeile hinausragt
            .frame(height: dot + 3, alignment: .bottom)
        }
        .accessibilityHidden(true)
    }

    /// Höhe (0…1) des Punktes `index` nach `elapsed` Sekunden, linear wie die Keyframes der App.
    static func lift(_ elapsed: TimeInterval, index: Int) -> Double {
        let t = elapsed.truncatingRemainder(dividingBy: 1.2) * 1000 - Double(index) * 150
        if t <= 0 || t >= 400 { return 0 }
        return t < 200 ? t / 200 : (400 - t) / 200
    }
}

/// Rotes Mikro, das sanft pulsiert: Das Gegenüber nimmt eine Sprachnachricht auf (RecordingMic der App, 0,7 s hin und
/// zurück). Mit „Bewegung reduzieren“ nur das Aufleuchten.
struct RecordingMic: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var size: CGFloat = 16
    @State private var start = Date()

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30)) { context in
            let p = 0.5 - 0.5 * cos(2 * Double.pi * context.date.timeIntervalSince(start) / 1.4)
            Image(systemName: "mic.fill")
                .font(.system(size: size * 0.8, weight: .semibold))
                .foregroundStyle(.red)
                .frame(width: size, height: size)
                .scaleEffect(reduceMotion ? 1 : 0.85 + 0.2 * p)
                .opacity(0.45 + 0.55 * p)
        }
        .accessibilityHidden(true)
    }
}
