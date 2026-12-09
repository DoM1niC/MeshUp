import MeshUpCore
import SwiftUI

/// Filter der Chatliste (ChatsTab der App): Alle, Ungelesen, Favoriten, Gruppen, eigene Listen. Die Wahl bleibt gemerkt.
@MainActor
@Observable
final class ChatListFilter {
    static let shared = ChatListFilter()

    enum Choice: Hashable {
        case all, unread, favorites, groups
        case list(String)
    }

    var choice: Choice {
        didSet { UserDefaults.standard.set(Self.key(choice), forKey: "chats.filter") }
    }
    var editing: ChatList?
    var creating = false

    private init() {
        let raw = UserDefaults.standard.string(forKey: "chats.filter") ?? ""
        switch raw {
        case "unread": choice = .unread
        case "favorites": choice = .favorites
        case "groups": choice = .groups
        default: choice = raw.hasPrefix("list:") ? .list(String(raw.dropFirst(5))) : .all
        }
    }

    private static func key(_ c: Choice) -> String {
        switch c {
        case .all: return "all"
        case .unread: return "unread"
        case .favorites: return "favorites"
        case .groups: return "groups"
        case .list(let id): return "list:" + id
        }
    }

    /// Chats nach dem gewählten Filter (die Liste wählt danach Archiv und Sperre wie bisher).
    func apply(_ chats: [ChatSummary]) -> [ChatSummary] {
        let model = ChatsModel.shared
        switch choice {
        case .all: return chats
        case .unread: return chats.filter { $0.unread > 0 || model.hasUnreadMark($0.id) }
        case .favorites: return chats.filter { model.isFavorite($0.id) }
        case .groups: return chats.filter { $0.group != nil }
        case .list(let id):
            guard let list = model.lists.first(where: { $0.id == id }) else { return chats }
            let set = Set(list.chats)
            return chats.filter { set.contains($0.id) }
        }
    }

    /// Gelöschte Liste: zurück auf „Alle“.
    func validate() {
        if case .list(let id) = choice, !ChatsModel.shared.lists.contains(where: { $0.id == id }) { choice = .all }
    }
}

/// Farben der eigenen Listen (wie chatListColor der App): grün, petrol, blau, indigo, lila, pink, rot, orange, bernstein, braun.
@MainActor
enum ChatListColors {
    static let all: [UInt32] = [0xFF3A_9D5D, 0xFF0F_9D93, 0xFF34_78F6, 0xFF55_63DE, 0xFF8E_57D4, 0xFFD9_508E, 0xFFD9_483B, 0xFFE8_772E, 0xFFD9_A21B, 0xFF8D_6E63]
    static let names: [LocalizedStringKey] = ["Grün", "Petrol", "Blau", "Indigo", "Lila", "Pink", "Rot", "Orange", "Bernstein", "Braun"]

    static func color(_ i: Int) -> Color { Color(argb: all[min(max(0, i), all.count - 1)]) }
}

// ---------------------------------------------------------------- Chips

/// Chips über der Chatliste mit Zahlen; „+“ legt eine neue Liste an, langes Drücken auf eine Liste bearbeitet bzw. löscht sie.
struct ChatFilterChips: View {
    @Environment(AppModel.self) private var model
    @State private var filter = ChatListFilter.shared
    @State private var chats = ChatsModel.shared
    @State private var deleting: ChatList?

    var body: some View {
        let visible = model.chats.filter { !$0.settings.archived }
        ScrollViewReader { proxy in
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip("Alle", count: 0, .all)
                chip("Ungelesen", count: visible.filter { $0.unread > 0 || chats.hasUnreadMark($0.id) }.count, .unread)
                chip("Favoriten", count: 0, .favorites)
                if visible.contains(where: { $0.group != nil }) { chip("Gruppen", count: 0, .groups) }
                ForEach(chats.lists) { l in
                    chip(LocalizedStringKey(l.emoji.isEmpty ? l.name : "\(l.emoji) \(l.name)"), count: 0, .list(l.id), tint: ChatListColors.color(l.color))
                        .contextMenu {
                            Button { filter.editing = l } label: { Label("Liste bearbeiten", systemImage: "pencil") }
                            Button(role: .destructive) { deleting = l } label: { Label("Liste löschen", systemImage: "trash") }
                        }
                }
                Button { filter.creating = true } label: {
                    Image(systemName: "plus").font(.subheadline.bold()).padding(.horizontal, 12).padding(.vertical, 7)
                        .background(Capsule().strokeBorder(Color.secondary.opacity(0.4)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Neue Liste")
                .accessibilityIdentifier("chats.newList")
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
        }
        // Gewählter Chip bleibt sichtbar (z. B. eine neue Liste ganz rechts).
        .onAppear { proxy.scrollTo(filter.choice, anchor: .center) }
        .onChange(of: filter.choice) { _, c in withAnimation { proxy.scrollTo(c, anchor: .center) } }
        }
        .listRowInsets(EdgeInsets())
        .listRowSeparator(.hidden)
        .onChange(of: chats.lists) { _, _ in filter.validate() }
        .sheet(isPresented: $filter.creating) { ChatListEditor(list: nil) }
        .sheet(item: $filter.editing) { l in ChatListEditor(list: l) }
        .confirmationDialog("Liste „\(deleting?.name ?? "")“ löschen?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                            titleVisibility: .visible) {
            Button("Löschen", role: .destructive) {
                if let l = deleting { Task { await chats.deleteList(l.id); await chats.changed(nil) } }
            }
        } message: {
            Text("Die Chats bleiben erhalten.")
        }
    }

    private func chip(_ title: LocalizedStringKey, count: Int, _ choice: ChatListFilter.Choice, tint: Color? = nil) -> some View {
        let on = filter.choice == choice
        return Button { filter.choice = on && choice != .all ? .all : choice } label: {
            HStack(spacing: 4) {
                if on { Image(systemName: "checkmark").font(.caption.bold()) }
                Text(title)
                if count > 0 { Text("\(count)").font(.caption.bold()) }
            }
            .font(.subheadline.weight(.medium))
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(Capsule().fill(on ? AnyShapeStyle((tint ?? .accentColor).opacity(0.25)) : AnyShapeStyle((tint ?? .secondary).opacity(0.12))))
            .foregroundStyle(on ? AnyShapeStyle(tint ?? .accentColor) : AnyShapeStyle(.primary))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
        .id(choice)
    }
}

// ---------------------------------------------------------------- Liste anlegen bzw. bearbeiten

/// „Neue Liste erstellen“ bzw. „Liste bearbeiten“: Name mit Emoji, Farbe, Vorschläge, enthaltene Chats.
struct ChatListEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let list: ChatList?
    @State private var name = ""
    @State private var emoji = ""
    @State private var color = 0
    @State private var selected = Set<String>()

    private static let suggestions: [(LocalizedStringKey, String, Int)] = [
        ("Familie", "👨‍👩‍👧", 5), ("Freunde", "🧑‍🤝‍🧑", 2), ("Arbeit", "💼", 3), ("Wichtig", "❗", 6),
        ("Später lesen", "🔖", 8), ("Verein", "⚽", 0), ("Nachbarn", "🏡", 1), ("Schule", "🎒", 7),
    ]

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        TextField("😀", text: $emoji)
                            .frame(width: 44)
                            .multilineTextAlignment(.center)
                            .onChange(of: emoji) { _, e in if e.count > 1 { emoji = String(e.suffix(1)) } }
                            .accessibilityLabel("Emoji")
                        TextField("Listenname", text: $name)
                            .accessibilityIdentifier("chatlist.name")
                    }
                }
                Section("Farbe") {
                    HStack {
                        ForEach(ChatListColors.all.indices, id: \.self) { i in
                            Button { color = i } label: {
                                Circle().fill(ChatListColors.color(i)).frame(width: 26, height: 26)
                                    .overlay { if color == i { Image(systemName: "checkmark").font(.caption2.bold()).foregroundStyle(.white) } }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(Text(ChatListColors.names[i]))
                        }
                    }
                }
                if list == nil {
                    Section("Vorschläge") {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack {
                                ForEach(Self.suggestions.indices, id: \.self) { i in
                                    let s = Self.suggestions[i]
                                    Button {
                                        name = String(localized: String.LocalizationValue(Self.suggestionKey(i)))
                                        emoji = s.1
                                        color = s.2
                                    } label: {
                                        Text("\(s.1) ").font(.subheadline) + Text(s.0).font(.subheadline)
                                    }
                                    .buttonStyle(.bordered)
                                }
                            }
                        }
                    }
                }
                Section("Enthalten") {
                    ForEach(model.chats.filter { !$0.contact.blocked }) { c in
                        Button {
                            if selected.contains(c.id) { selected.remove(c.id) } else { selected.insert(c.id) }
                        } label: {
                            HStack {
                                Image(systemName: selected.contains(c.id) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(selected.contains(c.id) ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                                Text(c.contact.displayName)
                                Spacer()
                                if c.group != nil { Image(systemName: "person.3").foregroundStyle(.secondary) }
                            }
                            // Ganze Zeile antippbar (mit .plain zählten sonst nur Text und Symbole).
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(selected.contains(c.id) ? .isSelected : [])
                        .accessibilityIdentifier("chatlist.chat")
                    }
                }
            }
            .navigationTitle(list == nil ? "Neue Liste erstellen" : "Liste bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(list == nil ? "Erstellen" : "Sichern") { save() }
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear {
                guard let list else { return }
                name = list.name
                emoji = list.emoji
                color = list.color
                selected = Set(list.chats)
            }
        }
    }

    private static func suggestionKey(_ i: Int) -> String {
        ["Familie", "Freunde", "Arbeit", "Wichtig", "Später lesen", "Verein", "Nachbarn", "Schule"][i]
    }

    private func save() {
        let chats = ChatsModel.shared
        let position = list?.position ?? ((chats.lists.map(\.position).max() ?? -1) + 1)
        let l = ChatList(id: list?.id ?? UUID().uuidString.lowercased(), name: name.trimmingCharacters(in: .whitespaces), emoji: emoji,
                         color: color, position: position, chats: model.chats.map(\.id).filter(selected.contains))
        Task {
            await chats.saveList(l)
            await chats.changed(nil)
            if list == nil { ChatListFilter.shared.choice = .list(l.id) }
            dismiss()
        }
    }
}

// ---------------------------------------------------------------- Zeilen

/// Menü einer Zeile (langes Drücken): Favorit, gelesen/ungelesen, zu Liste hinzufügen.
struct ChatRowMenuItems: View {
    let chat: ChatSummary
    @State private var chats = ChatsModel.shared

    var body: some View {
        let favorite = chats.isFavorite(chat.id)
        Button { Task { await chats.setFavorite(chat.id, !favorite); await chats.changed(nil) } } label: {
            Label(favorite ? "Aus Favoriten entfernen" : "Zu Favoriten", systemImage: favorite ? "heart.slash" : "heart")
        }
        ChatReadButton(chat: chat)
        if !chats.lists.isEmpty {
            Menu {
                ForEach(chats.lists) { l in
                    let inList = l.chats.contains(chat.id)
                    Button {
                        Task {
                            var changed = l
                            if inList { changed.chats.removeAll { $0 == chat.id } } else { changed.chats.append(chat.id) }
                            await chats.saveList(changed)
                            await chats.changed(nil)
                        }
                    } label: {
                        if inList { Label("\(l.emoji) \(l.name)", systemImage: "checkmark") } else { Text("\(l.emoji) \(l.name)") }
                    }
                }
            } label: { Label("Zu Liste hinzufügen", systemImage: "text.badge.plus") }
        }
    }
}

/// Gelesen bzw. ungelesen (Wischen nach rechts und Menü).
struct ChatReadButton: View {
    let chat: ChatSummary
    @State private var chats = ChatsModel.shared

    var body: some View {
        let unread = chat.unread > 0 || chats.hasUnreadMark(chat.id)
        Button {
            Task {
                if unread { await chats.markRead(chat.id) } else { await chats.markUnread(chat.id) }
                await AppModel.shared.refresh()
            }
        } label: {
            Label(unread ? "Gelesen" : "Ungelesen", systemImage: unread ? "envelope.open" : "envelope.badge")
        }
        .tint(.blue)
    }
}

/// Punkt für „als ungelesen markiert“ und Herz für Favoriten in der Zeile.
struct ChatRowMarks: View {
    let chat: ChatSummary
    @State private var chats = ChatsModel.shared

    var body: some View {
        if chats.isFavorite(chat.id) {
            Image(systemName: "heart.fill").font(.caption2).foregroundStyle(.secondary).accessibilityLabel("Favorit")
        }
        if chat.unread == 0 && chats.hasUnreadMark(chat.id) {
            Circle().fill(.tint).frame(width: 12, height: 12).accessibilityLabel("Als ungelesen markiert")
        }
    }
}

/// Vorschau eines Chats beim langen Drücken: die letzten Nachrichten als kleine Blasen – nichts gilt als gelesen.
struct ChatPeekView: View {
    @Environment(AppModel.self) private var model
    let chat: ChatSummary
    @State private var messages: [ChatMessage] = []

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(chat.contact.displayName).font(.headline).lineLimit(1)
                Spacer()
            }
            .padding(12)
            .background(.bar)
            VStack(spacing: 4) {
                Spacer(minLength: 0)
                ForEach(messages.suffix(8)) { m in
                    HStack {
                        if m.outgoing { Spacer(minLength: 40) }
                        Text(ChatText.plain(MessageText.preview(m)))
                            .font(.footnote)
                            .lineLimit(3)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(RoundedRectangle(cornerRadius: 12).fill(m.outgoing ? AnyShapeStyle(.tint.opacity(0.18)) : AnyShapeStyle(Color(.secondarySystemGroupedBackground))))
                        if !m.outgoing { Spacer(minLength: 40) }
                    }
                }
            }
            .padding(10)
            .frame(maxHeight: .infinity)
            .background(ChatWallpaperView(chat: chat.id))
            Text("Nur Vorschau – gilt nicht als gelesen").font(.caption).foregroundStyle(.secondary).padding(8)
        }
        .frame(width: 320, height: 420)
        .task {
            guard let m = model.messenger else { return }
            messages = await m.messages(chat: chat.id).filter { ($0.thread == nil || $0.thread == $0.id) && !$0.deleted }
        }
    }
}

extension View {
    /// Menü mit Vorschau an einer Zeile der Chatliste.
    func chatRowMenu(_ chat: ChatSummary, open: @escaping () -> Void) -> some View {
        contextMenu {
            Button(action: open) { Label("Chat öffnen", systemImage: "bubble.left") }
            ChatRowMenuItems(chat: chat)
        } preview: {
            ChatPeekView(chat: chat).environment(AppModel.shared)
        }
    }
}
