import MeshUpCore
import SwiftUI

/// Filter der Chatliste (ChatsTab der App): Alle, Ungelesen, Favoriten, Gruppen, je Netz ein Chip, eigene Listen. Die Wahl bleibt
/// gemerkt; ein ausgeblendeter gewählter Chip gilt als „Alle“ (ChatFilterOrder.effective).
@MainActor
@Observable
final class ChatListFilter {
    static let shared = ChatListFilter()

    enum Choice: Hashable {
        case all, unread, favorites, groups
        case network(String)
        case list(String)

        /// Schlüssel in der Reihenfolge der Chips (ChatFilterOrder); nil für „Alle“.
        var key: String? {
            switch self {
            case .all: return nil
            case .unread: return ChatFilterOrder.unread
            case .favorites: return ChatFilterOrder.favorites
            case .groups: return ChatFilterOrder.groups
            case .network(let n): return ChatFilterOrder.netKey(n)
            case .list(let id): return id
            }
        }

        init(key: String) {
            switch key {
            case ChatFilterOrder.unread: self = .unread
            case ChatFilterOrder.favorites: self = .favorites
            case ChatFilterOrder.groups: self = .groups
            default: self = ChatFilterOrder.networkOf(key).map { .network($0) } ?? .list(key)
            }
        }
    }

    var choice: Choice {
        didSet { UserDefaults.standard.set(Self.key(choice), forKey: "chats.filter") }
    }
    var editing: ChatList?
    var creating = false
    var ordering = false

    private init() {
        let raw = UserDefaults.standard.string(forKey: "chats.filter") ?? ""
        switch raw {
        case "unread": choice = .unread
        case "favorites": choice = .favorites
        case "groups": choice = .groups
        default:
            if raw.hasPrefix("list:") {
                choice = .list(String(raw.dropFirst(5)))
            } else if raw.hasPrefix("net:") {
                choice = .network(String(raw.dropFirst(4)))
            } else {
                choice = .all
            }
        }
    }

    private static func key(_ c: Choice) -> String {
        switch c {
        case .all: return "all"
        case .unread: return "unread"
        case .favorites: return "favorites"
        case .groups: return "groups"
        case .network(let n): return "net:" + n
        case .list(let id): return "list:" + id
        }
    }

    /// Gewählter Chip, wie er gilt: ausgeblendet „Alle“.
    var effective: Choice {
        guard let key = choice.key else { return .all }
        return ChatFilterOrder.effective(key, hidden: ChatsModel.shared.filters.hidden) == nil ? .all : choice
    }

    /// Chats nach dem gewählten Filter (die Liste wählt danach Archiv und Sperre wie bisher).
    func apply(_ all: [ChatSummary]) -> [ChatSummary] {
        let model = ChatsModel.shared
        // Gelöschte Chats fehlen bis zur nächsten Nachricht (Messenger.hiddenChats).
        let chats = model.hidden.isEmpty ? all : all.filter { !model.hidden.contains($0.id) }
        switch effective {
        case .all: return chats
        case .unread: return chats.filter { $0.unread > 0 || model.hasUnreadMark($0.id) }
        case .favorites: return chats.filter { model.isFavorite($0.id) }
        // Gruppen auch aus einem Netz (dort ohne Gegenüber).
        case .groups: return chats.filter { $0.group != nil || NetworksModel.shared.chats[$0.id].map { !$0.isDirect } == true }
        case .network(let n): return chats.filter { NetworksModel.shared.chats[$0.id]?.network == n }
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

    /// Netze mit Chats, in der Reihenfolge der Chatliste (je eines ein Chip).
    static func networks(_ chats: [ChatSummary]) -> [String] {
        var seen = Set<String>()
        let hidden = ChatsModel.shared.hidden
        return chats.compactMap { c in
            guard c.id.isNetChat, !hidden.contains(c.id), let n = NetworksModel.shared.chats[c.id]?.network, !n.isEmpty, seen.insert(n).inserted else { return nil }
            return n
        }
    }

    /// Name eines Chips (eingebaut, Netz oder Liste).
    static func title(_ key: String) -> String {
        switch key {
        case ChatFilterOrder.unread: return String(localized: "Ungelesen")
        case ChatFilterOrder.favorites: return String(localized: "Favoriten")
        case ChatFilterOrder.groups: return String(localized: "Gruppen")
        default:
            if let n = ChatFilterOrder.networkOf(key) {
                let nets = NetworksModel.shared
                return NetText.networkName(n, bridge: nets.chats.values.first { $0.network == n }.flatMap { nets.bridge($0.bridge) })
            }
            return ChatsModel.shared.lists.first { $0.id == key }?.name ?? ""
        }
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

/// Chips über der Chatliste wie bei WhatsApp (ChatsTab der App): „Alle“ vorn, dann eingebaute, Netze und eigene Listen in ihrer
/// gemeinsamen Reihenfolge (ChatFilterOrder), ausgeblendete nicht; „+“ legt eine neue Liste an. Langes Drücken: „Listen ordnen“,
/// bei eingebauten und Netzen „Ausblenden“, bei Listen bearbeiten bzw. löschen.
struct ChatFilterChips: View {
    @Environment(AppModel.self) private var model
    @State private var filter = ChatListFilter.shared
    @State private var chats = ChatsModel.shared
    @State private var deleting: ChatList?

    var body: some View {
        let visible = model.chats.filter { !$0.settings.archived && !AccountModel.shared.isLocked($0.id) }
        let networks = ChatListFilter.networks(model.chats)
        let order = ChatFilterOrder.order(chats.lists.map { ($0.id, Int64($0.position)) }, stored: chats.filters.positions, networks: networks)
        let shown = ChatFilterOrder.visible(order, hidden: chats.filters.hidden)
        let unread = visible.filter { $0.unread > 0 || chats.hasUnreadMark($0.id) }
        ScrollViewReader { proxy in
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip("Alle", count: 0, .all)
                ForEach(shown, id: \.self) { key in
                    if let l = chats.lists.first(where: { $0.id == key }) {
                        chip(LocalizedStringKey(l.emoji.isEmpty ? l.name : "\(l.emoji) \(l.name)"), count: 0, .list(l.id), tint: ChatListColors.color(l.color)) {
                            Button { filter.editing = l } label: { Label("Liste bearbeiten", systemImage: "pencil") }
                            Button(role: .destructive) { deleting = l } label: { Label("Liste löschen", systemImage: "trash") }
                            orderButton
                        }
                    } else if ChatFilterOrder.isFixed(key) {
                        let choice = ChatListFilter.Choice(key: key)
                        let network = ChatFilterOrder.networkOf(key)
                        let count = network.map { n in unread.filter { NetworksModel.shared.chats[$0.id]?.network == n }.count } ?? (choice == .unread ? unread.count : 0)
                        chip(LocalizedStringKey(ChatListFilter.title(key)), count: count, choice, icon: network == nil ? nil : "point.3.connected.trianglepath.dotted") {
                            orderButton
                            Button { hide(key) } label: { Label("Ausblenden", systemImage: "eye.slash") }
                        }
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
        .onAppear { proxy.scrollTo(filter.effective, anchor: .center) }
        .onChange(of: filter.choice) { _, c in withAnimation { proxy.scrollTo(c, anchor: .center) } }
        }
        .listRowInsets(EdgeInsets())
        .listRowSeparator(.hidden)
        .onChange(of: chats.lists) { _, _ in filter.validate() }
        .sheet(isPresented: $filter.creating) { ChatListEditor(list: nil) }
        .sheet(item: $filter.editing) { l in ChatListEditor(list: l) }
        .sheet(isPresented: $filter.ordering) { ChatFilterOrderView(networks: networks) }
        .confirmationDialog("Liste „\(deleting?.name ?? "")“ löschen?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                            titleVisibility: .visible) {
            Button("Löschen", role: .destructive) {
                if let l = deleting { Task { await chats.deleteList(l.id); await chats.changed(nil) } }
            }
        } message: {
            Text("Die Chats bleiben erhalten.")
        }
    }

    private var orderButton: some View {
        Button { filter.ordering = true } label: { Label("Listen ordnen", systemImage: "arrow.up.arrow.down") }
    }

    /// Ausblenden mit „Rückgängig“ (chatlists_hidden_done bzw. chatlists_hidden_net_done).
    private func hide(_ key: String) {
        guard let m = model.messenger else { return }
        let name = ChatListFilter.title(key)
        Task {
            await m.setChatFilterHidden(key, true)
            await chats.changed(nil)
            let text = ChatFilterOrder.isNetwork(key) ? String(localized: "„\(name)“ ausgeblendet – die Chats bleiben unter „Alle“")
                : String(localized: "„\(name)“ ausgeblendet")
            ChatManage.shared.show(text) {
                await m.setChatFilterHidden(key, false)
                await chats.changed(nil)
            }
        }
    }

    /// Chip mit Menü bei langem Druck: als Menü mit Hauptaktion – Kontextmenüs mehrerer Chips in einer Zeile der Liste fielen
    /// sonst zu einem zusammen (das des ersten Chips).
    private func chip<M: View>(_ title: LocalizedStringKey, count: Int, _ choice: ChatListFilter.Choice, tint: Color? = nil, icon: String? = nil,
                               @ViewBuilder menu: () -> M) -> some View {
        let on = filter.effective == choice
        return Menu {
            menu()
        } label: {
            chipLabel(title, count: count, on: on, tint: tint, icon: icon)
        } primaryAction: {
            filter.choice = on ? .all : choice
        }
        .menuStyle(.button)
        .menuIndicator(.hidden)
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
        .accessibilityIdentifier("chats.chip")
        .id(choice)
    }

    private func chip(_ title: LocalizedStringKey, count: Int, _ choice: ChatListFilter.Choice, tint: Color? = nil, icon: String? = nil) -> some View {
        let on = filter.effective == choice
        return Button { filter.choice = on && choice != .all ? .all : choice } label: {
            chipLabel(title, count: count, on: on, tint: tint, icon: icon)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
        .accessibilityIdentifier("chats.chip")
        .id(choice)
    }

    private func chipLabel(_ title: LocalizedStringKey, count: Int, on: Bool, tint: Color?, icon: String?) -> some View {
        FilterChipLabel(title: Text(title), selected: on, count: count, icon: icon, tint: tint)
    }
}

// ---------------------------------------------------------------- Liste anlegen bzw. bearbeiten

/// „Neue Liste erstellen“ bzw. „Liste bearbeiten“: Name mit Emoji, Farbe, Vorschläge, enthaltene Chats.
struct ChatListEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let list: ChatList?
    /// Neue Liste aus der Auswahl der Chatliste („Zu Liste hinzufügen“ → „Neue Liste“).
    var preselected: [String] = []
    @State private var name = ""
    @State private var emoji = ""
    @State private var color = 0
    @State private var query = ""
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
                    ForEach(shown) { c in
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
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: Text("Chats suchen"))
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
                guard let list else {
                    selected = Set(preselected)
                    return
                }
                name = list.name
                emoji = list.emoji
                color = list.color
                selected = Set(list.chats)
            }
        }
    }

    /// Gesperrte Chats verraten sich hier nicht; schon enthaltene bleiben beim Sichern trotzdem in der Liste.
    private var shown: [ChatSummary] {
        let account = AccountModel.shared
        let q = query.trimmingCharacters(in: .whitespaces)
        return model.chats.filter {
            !$0.contact.blocked && (account.chatsUnlocked || !account.isLocked($0.id)) && (q.isEmpty || ChatTargets.title($0).localizedCaseInsensitiveContains(q))
        }
    }

    private static func suggestionKey(_ i: Int) -> String {
        ["Familie", "Freunde", "Arbeit", "Wichtig", "Später lesen", "Verein", "Nachbarn", "Schule"][i]
    }

    private func save() {
        let chats = ChatsModel.shared
        let l0 = ChatList(id: list?.id ?? UUID().uuidString.lowercased(), name: name.trimmingCharacters(in: .whitespaces), emoji: emoji,
                         color: color, position: list?.position ?? 0, chats: model.chats.map(\.id).filter(selected.contains))
        Task {
            var l = l0
            // Neue Liste: hinter allen Chips, auch hinter verschobenen eingebauten und Netzen (ChatFilterOrder.newPosition).
            if list == nil, let m = model.messenger { l.position = await m.newChatListPosition() }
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
        // Broadcast-Listen nur gelesen – dort kommt nie etwas Ungelesenes an.
        if unread || chat.broadcast == nil { button(unread) }
    }

    private func button(_ unread: Bool) -> some View {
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

/// Punkt für „als ungelesen markiert“, Herz für Favoriten und „@“ für eine ungelesene Erwähnung in der Zeile.
struct ChatRowMarks: View {
    let chat: ChatSummary
    @State private var chats = ChatsModel.shared

    var body: some View {
        if chats.isFavorite(chat.id) {
            Image(systemName: "heart.fill").font(.caption2).foregroundStyle(.secondary).accessibilityLabel("Favorit")
        }
        // Ungelesene Erwähnung (persönlich oder „@alle“): rundes „@“ vor der Zahl wie bei WhatsApp.
        if chats.mentions.contains(chat.id) {
            Text("@")
                .font(.caption.bold())
                .foregroundStyle(MeshTheme.onAccent)
                .frame(width: 20, height: 20)
                .background(Circle().fill(.tint))
                .accessibilityLabel("Du wurdest erwähnt")
                .accessibilityIdentifier("chats.mention")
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
            // Mehrfachauswahl (langes Drücken in der App, Chats/ChatListTools.swift).
            Button { ChatSelection.shared.start(chat.id, archive: chat.settings.archived) } label: { Label("Auswählen", systemImage: "checkmark.circle") }
            ChatRowMenuItems(chat: chat)
        } preview: {
            ChatPeekView(chat: chat).environment(AppModel.shared)
        }
    }
}
