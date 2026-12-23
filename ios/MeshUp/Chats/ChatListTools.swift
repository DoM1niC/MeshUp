import MeshUpCore
import SwiftUI

/// Mehrfachauswahl der Chatliste wie die App (HomeScreen/ChatSelectionToolbar, ArchivedChatsScreen): Langes Drücken →
/// „Auswählen“, dann unten anheften, stummschalten, archivieren bzw. zurückholen, als gelesen markieren, löschen und im Menü
/// Favoriten, „Zu Liste hinzufügen“, sperren und „Als ungelesen markieren“. Dazu die Suche nach Namen mit den Nachrichten als
/// Treffer darunter (Sprung zur Nachricht im Chat) und „Gesperrte Chats“ mit eigener Auswahl.
@MainActor
@Observable
final class ChatSelection {
    static let shared = ChatSelection()

    var active = false
    /// Auswahl auf der Seite „Archiviert“ statt in der Chatliste.
    private(set) var inArchive = false
    var ids = Set<String>()
    var deleting: [String]?
    var addToList: [String]?

    func start(_ chat: String?, archive: Bool = false) {
        ids = chat.map { [$0] } ?? []
        inArchive = archive
        active = true
    }

    func end() {
        active = false
        ids = []
    }
}

/// Aktionen für gewählte Chats (auch bei den gesperrten Chats).
@MainActor
enum ChatBulk {
    private static var messenger: Messenger? { AppModel.shared.messenger }

    static func summaries(_ ids: Set<String>) -> [ChatSummary] { AppModel.shared.chats.filter { ids.contains($0.id) } }

    static func setPinned(_ ids: Set<String>, _ on: Bool) async {
        for id in ids { await messenger?.updateChat(id) { $0.pinned = on } }
        await AppModel.shared.refresh()
    }

    static func setMuted(_ ids: Set<String>, _ on: Bool) async {
        for id in ids { await messenger?.updateChat(id) { $0.mutedUntil = on ? Int64.max / 2 : 0 } }
        await AppModel.shared.refresh()
    }

    static func setArchived(_ ids: Set<String>, _ on: Bool) async {
        for id in ids { await messenger?.updateChat(id) { $0.archived = on } }
        await AppModel.shared.refresh()
    }

    /// Archivieren bzw. zurückholen mit „Rückgängig“ (home_archived_done / home_unarchived_done).
    static func archive(_ ids: Set<String>, _ on: Bool) async {
        await setArchived(ids, on)
        let n = ids.count
        let text = on ? (n == 1 ? String(localized: "Chat archiviert") : String(localized: "\(n) Chats archiviert"))
            : (n == 1 ? String(localized: "Chat aus dem Archiv geholt") : String(localized: "\(n) Chats aus dem Archiv geholt"))
        ChatManage.shared.show(text) { await setArchived(ids, !on) }
    }

    static func markRead(_ ids: Set<String>) async {
        for id in ids { await messenger?.markChatRead(id) }
        await AppModel.shared.refresh()
    }

    static func markUnread(_ ids: Set<String>) async {
        for id in ids { await messenger?.markUnread(id) }
        await AppModel.shared.refresh()
    }

    static func setFavorite(_ ids: Set<String>, _ on: Bool) async {
        for id in ids { await messenger?.setFavorite(id, on) }
        await AppModel.shared.refresh()
    }

    /// Sperren bzw. entsperren – höchstens einmal Face ID bzw. Gerätecode für alle.
    @discardableResult
    static func setLocked(_ ids: Set<String>, _ on: Bool) async -> Bool {
        let n = ids.count
        let reason = on ? (n == 1 ? String(localized: "Chat sperren") : String(localized: "Chats sperren"))
            : (n == 1 ? String(localized: "Chat entsperren") : String(localized: "Chats entsperren"))
        guard await AccountModel.shared.mayChangeLock(on, reason: reason) else { return false }
        for id in ids { await messenger?.setChatLocked(id, on) }
        await AccountModel.shared.refresh()
        await AppModel.shared.refresh()
        return true
    }
}

// ---------------------------------------------------------------- Auswahl in der Chatliste

extension View {
    /// Auswahl-Leiste und Bestätigungen an der Chatliste (Views/ChatListView.swift).
    func chatListSelection(archive: Bool = false) -> some View {
        modifier(ChatListSelectionModifier(archive: archive))
    }
}

private struct ChatListSelectionModifier: ViewModifier {
    let archive: Bool
    @Environment(AppModel.self) private var model
    @State private var selection = ChatSelection.shared
    @State private var chats = ChatsModel.shared

    /// Nur, was hier ausgewählt wurde: Liste und Archiv liegen übereinander.
    private var on: Bool { selection.active && selection.inArchive == archive }

    func body(content: Content) -> some View {
        content
            .environment(\.editMode, Binding(get: { on ? .active : .inactive }, set: { if $0 != .active { selection.end() } }))
            .toolbar {
                if on {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Fertig") { selection.end() }
                            .accessibilityIdentifier("chats.selectDone")
                    }
                    ToolbarItem(placement: .principal) {
                        Text(selection.ids.isEmpty ? String(localized: "Chats auswählen") : String(localized: "\(selection.ids.count) ausgewählt"))
                            .font(.headline)
                    }
                    ToolbarItemGroup(placement: .bottomBar) { bar }
                }
            }
            // Die Leiste unten läge sonst hinter der Tableiste (wie bei WhatsApp verschwindet sie beim Auswählen).
            .toolbar(on ? .hidden : .automatic, for: .tabBar)
            .navigationBarBackButtonHidden(on)
            .deleteChatsConfirmation(Binding(get: { selection.inArchive == archive ? selection.deleting : nil }, set: { selection.deleting = $0 })) { selection.end() }
            .sheet(isPresented: Binding(get: { selection.addToList != nil && selection.inArchive == archive }, set: { if !$0 { selection.addToList = nil } })) {
                AddToChatListSheet(chats: selection.addToList ?? []) { selection.end() }
            }
            .chatNotices()
    }

    @ViewBuilder private var bar: some View {
        let ids = selection.ids
        let selected = ChatBulk.summaries(ids)
        let any = !selected.isEmpty
        let allPinned = any && selected.allSatisfy(\.settings.pinned)
        let allMuted = any && selected.allSatisfy(\.settings.muted)
        let allArchived = any && selected.allSatisfy(\.settings.archived)
        let allFavorite = any && selected.allSatisfy { chats.isFavorite($0.id) }
        // Archiv: kein Anheften (wie ArchivedChatsScreen der App).
        if !allArchived {
            Button { finish { await ChatBulk.setPinned(ids, !allPinned) } } label: {
                Label(allPinned ? "Lösen" : "Anheften", systemImage: allPinned ? "pin.slash" : "pin")
            }
            .disabled(!any)
        }
        Spacer()
        Button { finish { await ChatBulk.setMuted(ids, !allMuted) } } label: {
            Label(allMuted ? "Stummschaltung aufheben" : "Stummschalten", systemImage: allMuted ? "bell" : "bell.slash")
        }
        .disabled(!any)
        Spacer()
        Button { finish { await ChatBulk.archive(ids, !allArchived) } } label: {
            Label(allArchived ? "Aus dem Archiv holen" : "Archivieren", systemImage: allArchived ? "tray.and.arrow.up" : "archivebox")
        }
        .disabled(!any)
        Spacer()
        Button { finish { await ChatBulk.markRead(ids) } } label: {
            Label("Als gelesen markieren", systemImage: "checkmark.message")
        }
        .disabled(!any)
        Spacer()
        Button(role: .destructive) { selection.deleting = Array(ids) } label: {
            Label("Löschen", systemImage: "trash")
        }
        .disabled(!any)
        .accessibilityIdentifier("chats.selectDelete")
        Spacer()
        Menu {
            Button { finish { await ChatBulk.setFavorite(ids, !allFavorite) } } label: {
                Label(allFavorite ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", systemImage: allFavorite ? "heart.slash" : "heart")
            }
            Button { selection.addToList = Array(ids) } label: {
                Label("Zu Liste hinzufügen", systemImage: "text.badge.plus")
            }
            Button {
                Task {
                    guard await ChatBulk.setLocked(ids, true) else { return }
                    selection.end()
                    let n = ids.count
                    ChatManage.shared.show(n == 1 ? String(localized: "Chat gesperrt – oben unter „Gesperrte Chats“")
                                                  : String(localized: "\(n) Chats gesperrt – oben unter „Gesperrte Chats“"))
                }
            } label: {
                Label(ids.count == 1 ? "Chat sperren" : "Chats sperren", systemImage: "lock")
            }
            // Wie bei WhatsApp: nur, wenn keiner der gewählten schon Ungelesenes hat; Broadcast-Listen nie.
            if any && selected.allSatisfy({ $0.unread == 0 && $0.broadcast == nil }) {
                Button { finish { await ChatBulk.markUnread(ids) } } label: {
                    Label("Als ungelesen markieren", systemImage: "envelope.badge")
                }
            }
        } label: {
            Label("Menü", systemImage: "ellipsis.circle")
        }
        .disabled(!any)
        .accessibilityIdentifier("chats.selectMenu")
    }

    private func finish(_ action: @escaping () async -> Void) {
        selection.end()
        Task { await action() }
    }
}

/// „Zu Liste hinzufügen“ (AddToChatListSheet der App): je Liste an- bzw. abwählen (alle gewählten auf einmal), „Neue Liste“.
struct AddToChatListSheet: View {
    let chats: [String]
    var done: () -> Void = {}
    @Environment(\.dismiss) private var dismiss
    @State private var model = ChatsModel.shared
    @State private var creating = false

    var body: some View {
        NavigationStack {
            List {
                if model.lists.isEmpty {
                    Text("Noch keine Listen").foregroundStyle(.secondary)
                }
                ForEach(model.lists) { l in
                    let count = chats.filter(l.chats.contains).count
                    Button {
                        Task {
                            var changed = l
                            if count == chats.count {
                                changed.chats.removeAll { chats.contains($0) }
                            } else {
                                for c in chats where !changed.chats.contains(c) { changed.chats.append(c) }
                            }
                            await model.saveList(changed)
                            await model.changed(nil)
                        }
                    } label: {
                        HStack {
                            if l.emoji.isEmpty {
                                Circle().fill(ChatListColors.color(l.color)).frame(width: 12, height: 12)
                            } else {
                                Text(l.emoji)
                            }
                            Text(l.name).foregroundStyle(Color.primary)
                            Spacer()
                            Image(systemName: count == chats.count ? "checkmark.square.fill" : count > 0 ? "minus.square.fill" : "square")
                                .foregroundStyle(count > 0 ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(count == chats.count ? .isSelected : [])
                }
                Button { creating = true } label: { Label("Neue Liste", systemImage: "plus") }
            }
            .navigationTitle("Zu Liste hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        done()
                        dismiss()
                    }
                }
            }
            .sheet(isPresented: $creating) { ChatListEditor(list: nil, preselected: chats) }
        }
        .presentationDetents([.medium, .large])
    }
}

// ---------------------------------------------------------------- Suche

/// Suche in der Chatliste (ChatsTab der App): Chats nach Namen bzw. letzter Nachricht (Groß-/Kleinschreibung und Akzente egal,
/// „sud“ findet „Süd“; archivierte eingeschlossen, gesperrte nur entsperrt), darunter ab zwei Zeichen die Nachrichten – ein
/// Treffer öffnet den Chat an der Nachricht.
struct ChatSearchResults: View {
    /// Ausschnitt rund um den Treffer, damit er auch in langen Nachrichten zu sehen ist, der Treffer hervorgehoben; eigene mit „Du: …“
    /// (SearchHitRow der App).
    static func snippet(_ m: ChatMessage, _ query: String) -> AttributedString {
        // Karten: alle Namen in einer Zeile.
        let text = ChatText.plain(m.text).replacingOccurrences(of: "\n", with: m.media?.card == nil ? "\n" : ", ")
        let ns = text as NSString
        var from = 0
        if let at = TextFold.find(text, query)?.start, at > 40 { from = ns.rangeOfComposedCharacterSequence(at: at - 30).location }
        let shown = (from > 0 ? "…" : "") + ns.substring(from: from)
        var out = AttributedString(shown)
        for hit in TextFold.findAll(shown, query) {
            guard let r = Range(NSRange(location: hit.start, length: hit.end - hit.start), in: shown), let a = Range(r, in: out) else { continue }
            out[a].foregroundColor = MeshTheme.accent
            out[a].inlinePresentationIntent = .stronglyEmphasized
        }
        return m.outgoing ? AttributedString(String(localized: "Du: ")) + out : out
    }

    @Environment(AppModel.self) private var model
    let query: String
    let hits: [ChatMessage]
    let open: (String) -> Void

    var body: some View {
        let q = query.trimmingCharacters(in: .whitespaces)
        let account = AccountModel.shared
        let allowed = { (chat: String) in !account.isLocked(chat) || account.chatsUnlocked }
        let chats = model.chats.filter { c in
            allowed(c.id) && (c.contact.displayName.localizedStandardContains(q)
                || c.last.map { !$0.deleted && TextFormat.matches($0.text, q) } == true)
        }
        let messages = q.count >= 2 ? hits.filter { allowed($0.chat) } : []
        ForEach(chats) { chat in
            NavigationLink(value: chat.id) {
                ChatRow(chat: chat, online: model.isOnline(chat.id), typing: model.typing[chat.id] != nil)
            }
            .accessibilityIdentifier("chats.searchChat")
        }
        if !messages.isEmpty {
            Section("Nachrichten") {
                ForEach(messages) { m in
                    Button {
                        ChatJump.shared.pending[m.chat] = m.id
                        open(m.chat)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            HStack {
                                Text(model.name(of: m.chat)).font(.headline).lineLimit(1)
                                Spacer()
                                Text(MessageText.time(m.receivedAt)).font(.caption).foregroundStyle(.secondary)
                            }
                            Text(Self.snippet(m, q)).lineLimit(2).foregroundStyle(.secondary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("chats.searchHit")
                }
            }
        }
        if chats.isEmpty && messages.isEmpty {
            Text("Keine Treffer").foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.vertical, 24).listRowSeparator(.hidden)
        }
    }
}

/// Sprung zu einer Nachricht beim Öffnen eines Chats (Chat(jumpTo) der App): Die Suche der Chatliste legt das Ziel ab, der Chat
/// springt hin, sobald die Nachricht geladen ist.
@MainActor
@Observable
final class ChatJump {
    static let shared = ChatJump()
    var pending = [String: String]()
    /// Beim Öffnen des Chats gleich diesen Thread zeigen (Wurzel) – aus einer Benachrichtigung.
    var threads = [String: String]()
    /// Beim Öffnen gleich suchen bzw. die Info zeigen (Kontakt- und Gruppeninfo).
    var searching = Set<String>()
    var details = Set<String>()

    /// Aus einem Blatt in den Chat: [leave] schließt, was darüber liegt, danach wechselt die Chatliste dorthin – ist er schon offen,
    /// kommt er nur wieder zum Vorschein.
    static func open(_ chat: String, search: Bool = false, details: Bool = false, leave: () -> Void) {
        after(leave) {
            if search { shared.searching.insert(chat) }
            if details { shared.details.insert(chat) }
            if AppModel.shared.openChat != chat { AppModel.shared.pendingChat = chat }
        }
    }

    /// [action], sobald das mit [leave] geschlossene Blatt weg ist – sonst bleibt darunter, was sie öffnet.
    static func after(_ leave: () -> Void, _ action: @escaping @MainActor () -> Void) {
        leave()
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            action()
        }
    }
}

extension View {
    /// Im Chat: abgelegtes Sprungziel aus der Suche der Chatliste anspringen; ein gelöschter Chat steht beim Öffnen wieder in der
    /// Liste (Views/ChatView.swift).
    func chatListJump(chat: String, extras: ChatExtras) -> some View {
        modifier(ChatListJump(chat: chat, extras: extras))
    }
}

private struct ChatListJump: ViewModifier {
    @Environment(AppModel.self) private var model
    let chat: String
    let extras: ChatExtras

    func body(content: Content) -> some View {
        content.task(id: model.openChat == chat && !model.messages.isEmpty ? ChatJump.shared.pending[chat] : nil) {
            guard let id = ChatJump.shared.pending[chat], model.openChat == chat, !model.messages.isEmpty else { return }
            // Erst nach dem Aufbau des Verlaufs (sonst springt er gleich wieder ans Ende).
            try? await Task.sleep(for: .milliseconds(400))
            guard !Task.isCancelled else { return }
            ChatJump.shared.pending[chat] = nil
            extras.jump = id
        }
        // Aus der Benachrichtigung einer Antwort im Thread: gleich dorthin.
        .onChange(of: model.openChat == chat ? ChatJump.shared.threads[chat] : nil, initial: true) { _, root in
            guard let root else { return }
            ChatJump.shared.threads[chat] = nil
            extras.thread = .init(id: root)
        }
        .onChange(of: model.openChat == chat && ChatJump.shared.searching.contains(chat), initial: true) { _, on in
            guard on else { return }
            ChatJump.shared.searching.remove(chat)
            extras.searching = true
        }
        // Einen gelöschten Chat wieder öffnen (Suche, Mitglied, Kontaktinfo) holt ihn zurück in die Liste – wie startChat der App.
        .task {
            if ChatsModel.shared.hidden.contains(chat) { await model.messenger?.showChat(chat) }
        }
    }
}

// ---------------------------------------------------------------- Gesperrte Chats: Auswahl und „Jetzt sperren“

extension View {
    /// Auswahl (entsperren, stummschalten, löschen) und „Jetzt sperren“ bei den gesperrten Chats (LockedChatsScreen der App).
    func lockedChatsTools(selection: Binding<Set<String>>, editing: Binding<Bool>) -> some View {
        modifier(LockedChatsTools(selection: selection, editing: editing))
    }
}

private struct LockedChatsTools: ViewModifier {
    @Binding var selection: Set<String>
    @Binding var editing: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var deleting: [String]?

    func body(content: Content) -> some View {
        content
            .environment(\.editMode, Binding(get: { editing ? .active : .inactive }, set: { editing = $0 == .active }))
            .toolbar(editing ? .hidden : .automatic, for: .tabBar)
            .toolbar {
                if editing {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Fertig") {
                            editing = false
                            selection = []
                        }
                    }
                    ToolbarItemGroup(placement: .bottomBar) {
                        let ids = selection
                        let allMuted = !ids.isEmpty && ChatBulk.summaries(ids).allSatisfy(\.settings.muted)
                        Button {
                            Task {
                                guard await ChatBulk.setLocked(ids, false) else { return }
                                done()
                                let n = ids.count
                                ChatManage.shared.show(n == 1 ? String(localized: "Chat entsperrt") : String(localized: "\(n) Chats entsperrt"))
                            }
                        } label: {
                            Label(ids.count == 1 ? "Chat entsperren" : "Chats entsperren", systemImage: "lock.open")
                        }
                        Spacer()
                        Button {
                            done()
                            Task { await ChatBulk.setMuted(ids, !allMuted) }
                        } label: {
                            Label(allMuted ? "Stummschaltung aufheben" : "Stummschalten", systemImage: allMuted ? "bell" : "bell.slash")
                        }
                        Spacer()
                        Button(role: .destructive) { deleting = Array(ids) } label: { Label("Löschen", systemImage: "trash") }
                            .accessibilityIdentifier("locked.delete")
                    }
                } else {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Button { editing = true } label: { Label("Auswählen", systemImage: "checkmark.circle") }
                            // „Jetzt sperren“: Liste zu, die gesperrten Chats wieder zu.
                            Button {
                                dismiss()
                                AccountModel.shared.lockChatsNow()
                            } label: { Label("Jetzt sperren", systemImage: "lock") }
                        } label: {
                            Label("Menü", systemImage: "ellipsis.circle")
                        }
                        .accessibilityIdentifier("locked.menu")
                    }
                }
            }
            .deleteChatsConfirmation($deleting) { done() }
            .chatNotices()
    }

    private func done() {
        editing = false
        selection = []
    }
}
