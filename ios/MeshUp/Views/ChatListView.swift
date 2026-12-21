import MeshUpCore
import SwiftUI

/// Chatliste: neueste zuerst, mit letzter Nachricht, Haken und Ungelesen-Zähler. Oben: Kontakt hinzufügen, Einstellungen.
struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var path: [String] = []
    @State private var showAdd = false
    @State private var showSettings = false
    @State private var showArchive = false
    @State private var query = ""
    @State private var hits: [ChatMessage] = []
    /// Mehrfachauswahl (Chats/ChatListTools.swift).
    @State private var selection = ChatSelection.shared

    var body: some View {
        @Bindable var model = model
        NavigationStack(path: $path) {
            // Auswählbar nur beim Auswählen – sonst öffnet Antippen den Chat (Chats/ChatListTools.swift).
            List(selection: selection.active ? $selection.ids : nil) {
                if !query.isEmpty {
                    // Chats nach Namen, darunter die Nachrichten mit Sprung (Chats/ChatListTools.swift).
                    ChatSearchResults(query: query, hits: hits) { path = [$0] }
                } else if model.chats.isEmpty {
                    emptyState
                } else {
                    // Filter-Chips und eigene Listen (Chats/ChatListExtras.swift).
                    ChatFilterChips()
                    // Einmal fragen: „Telefonnummer verknüpfen?“ (Chats/DiscoveryPromptCard.swift).
                    DiscoveryPromptCard()
                    LockedChatsRow()
                    let archived = model.chats.filter(\.settings.archived)
                    if !archived.isEmpty {
                        Button { showArchive.toggle() } label: {
                            Label(showArchive ? "Archiv ausblenden" : "Archiviert (\(archived.count))", systemImage: "archivebox")
                        }
                    }
                    ForEach(ChatListFilter.shared.apply(model.chats.filter { $0.settings.archived == showArchive && !AccountModel.shared.isLocked($0.contact.key) })) { chat in
                        NavigationLink(value: chat.contact.key) {
                            ChatRow(chat: chat, online: model.isOnline(chat.contact.key), typing: model.typing.contains(chat.contact.key))
                                .accessibilityIdentifier("chats.row")
                        }
                        .chatRowMenu(chat) { path = [chat.contact.key] }
                        .swipeActions(edge: .leading) {
                            ChatReadButton(chat: chat)
                            Button { Task { await model.updateChat(chat.contact.key) { $0.pinned.toggle() } } } label: {
                                Label(chat.settings.pinned ? "Lösen" : "Anheften", systemImage: "pin")
                            }
                            .tint(.orange)
                        }
                        .swipeActions(edge: .trailing) {
                            Button { Task { await model.updateChat(chat.contact.key) { $0.archived.toggle() } } } label: {
                                Label(chat.settings.archived ? "Zurückholen" : "Archivieren", systemImage: "archivebox")
                            }
                            .tint(.gray)
                            Button { Task { await model.updateChat(chat.contact.key) { $0.mutedUntil = $0.muted ? 0 : Int64.max / 2 } } } label: {
                                Label(chat.settings.muted ? "Stumm aus" : "Stumm", systemImage: "bell.slash")
                            }
                            .tint(.indigo)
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
                if BroadcastRules.isListId(key) { BroadcastChatView(list: key) } else { ChatView(chat: key) }
            }
            .lockedChatsDestination()
            .chatListSelection()
            .toolbar {
                if !selection.active {
                ToolbarItem(placement: .topBarLeading) {
                    Button { showSettings = true } label: {
                        Image(systemName: "gearshape")
                    }
                    .accessibilityLabel("Einstellungen")
                    .accessibilityIdentifier("chats.settings")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    // Notruf (Calls/SosView), nur wenn eingeschaltet.
                    SosToolbarButton()
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showAdd = true } label: {
                        Image(systemName: "person.badge.plus")
                    }
                    .accessibilityLabel("Kontakt hinzufügen")
                    .accessibilityIdentifier("chats.add")
                }
                ToolbarItem(placement: .bottomBar) {
                    ConnectionBadge(status: model.status)
                }
                }
            }
            .sheet(isPresented: $showAdd) {
                AddContactView { chat in
                    showAdd = false
                    path = [chat]
                }
            }
            .sheet(isPresented: $showSettings) {
                SettingsView()
            }
            .onChange(of: model.pendingChat) { _, chat in
                if let chat {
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
            .modifier(SocialListAdditions(path: $path))
            .modifier(NetListAdditions(path: $path))
            .modifier(LiveMapListAdditions())
        }
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "qrcode")
                .font(.system(size: 44))
                .foregroundStyle(.secondary)
            Text("Noch keine Chats")
                .font(.headline)
            Text("Zeig deinen QR-Code oder scanne den eines Kontakts – über „Kontakt hinzufügen“ oben rechts.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Kontakt hinzufügen") { showAdd = true }
                .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 60)
        .listRowSeparator(.hidden)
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
                AvatarView(key: chat.contact.key, name: chat.contact.displayName, online: online, ring: StatusModel.shared.ring(for: chat.contact.key))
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
                        ChatRowTyping(chat: chat.contact.key)
                    } else if !chat.settings.draft.isEmpty {
                        Text("Entwurf: \(chat.settings.draft)").foregroundStyle(.red).lineLimit(1)
                    } else if let last = chat.last {
                        if last.outgoing && last.kind != .system { StatusTicks(status: last.status) }
                        Text(ChatText.plain(GroupNoteText.preview(chat, last)))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    } else if !chat.contact.saved {
                        Text("Kontaktanfrage")
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    ChatRowMarks(chat: chat)
                    if chat.unread > 0 {
                        Text("\(chat.unread)")
                            .font(.caption.bold())
                            .foregroundStyle(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(.tint))
                    }
                }
                .font(.subheadline)
            }
        }
        .padding(.vertical, 4)
    }
}

/// Runder Platzhalter mit Initialen; die Farbe hängt am Schlüssel. Grüner Punkt = gerade verbunden.
struct Avatar: View {
    let name: String
    let key: String
    var online = false
    var size: CGFloat = 48

    var body: some View {
        let hue = Double(key.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
        Circle()
            .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
            .frame(width: size, height: size)
            .overlay(
                Text(initials)
                    .font(.system(size: size * 0.38, weight: .semibold))
                    .foregroundStyle(.white)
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

    private var initials: String {
        let parts = name.split(separator: " ").prefix(2)
        let letters = parts.compactMap(\.first).map { String($0) }.joined()
        return letters.isEmpty ? "?" : letters.uppercased()
    }
}

/// Verbindungsstand unten in der Liste: Mesh-Node verbunden (mit Postfach) oder nicht.
struct ConnectionBadge: View {
    let status: ConnectionStatus

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(status.nodes.isEmpty ? Color.orange : Color.green)
                .frame(width: 8, height: 8)
            if status.nodes.isEmpty {
                Text("Kein Mesh-Node verbunden")
            } else if status.mailboxNodes.isEmpty {
                Text("Mesh-Node verbunden")
            } else {
                Text("Mesh-Node verbunden · Postfach aktiv")
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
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

    static func preview(_ m: ChatMessage) -> String {
        if m.deleted { return String(localized: "Diese Nachricht wurde gelöscht.") }
        if m.sharedStory { return String(localized: "Hat einen Status geteilt") }
        if m.poll != nil { return "📊 " + m.text }
        if let media = m.media?.preview(text: m.text, outgoing: m.outgoing) { return media }
        if m.hasImage { return "📷 " + (m.text.isEmpty ? String(localized: "Foto") : m.text) }
        switch m.kind {
        case .system:
            if let note = GroupNoteText.text(m.text) { return note }
            if let call = CallText.chat(m.text, outgoing: m.outgoing) { return call }
            if let intro = IntroText.text(m.text) { return intro }
            return m.text.hasPrefix("timer:") ? TimerChoice.text(Int64(m.text.dropFirst(6)) ?? 0) : String(localized: "hat dich als Kontakt hinzugefügt")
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
    @State private var recording = false

    var body: some View {
        HStack(spacing: 0) {
            if recording { RecordingMic().padding(.trailing, 4) }
            TypingDots().padding(.trailing, 6)
            Text(recording ? "nimmt Sprachnachricht auf" : "schreibt").lineLimit(1)
        }
        .foregroundStyle(.tint)
        .task(id: chat) {
            // Ob aufgenommen wird, weiß nur der Kern (wie TypingLabel im Kopf des Chats)
            while !Task.isCancelled {
                recording = await model.isRecording(chat)
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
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
