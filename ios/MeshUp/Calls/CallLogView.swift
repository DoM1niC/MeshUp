import MeshUpCore
import SwiftUI

/// Reiter „Anrufe“ (CallsTab der App): neueste zuerst, verpasste rot; gleiche Anrufe nacheinander am selben Tag als
/// „Anna (3)“. Der Knopf rechts ruft zurück – Videoanrufe per Video, Gruppen über „Gruppenanruf starten“ bzw. Beitreten,
/// Netz-Chats über die Bridge (nur Sprache, nur wenn der Chat es kann). Gedrückt halten → „Auswählen“, dann löscht der
/// Papierkorb die gewählten Zeilen samt allen Anrufen darin; „Anrufliste löschen“ im Menü. Nur die Liste: Die Hinweise in
/// den Chats bleiben.
struct CallLogView: View {
    @Environment(AppModel.self) private var model
    @State private var calls = CallController.shared
    @State private var openChat: String?
    @State private var confirmClear = false
    @State private var editMode = EditMode.inactive
    @State private var selection = Set<String>()
    /// Netz-Chats mit Rückruf über die Bridge; Gruppen, in denen Anrufe gerade gehen.
    @State private var netCallable = Set<String>()
    @State private var groupCallable = Set<String>()

    /// Aufeinanderfolgende gleiche Anrufe mit derselben Person bzw. Gruppe (WhatsApp: „Name (2)“); [ids]: alle Anrufe der Zeile.
    struct Row: Identifiable {
        var entry: CallLogEntry
        var ids: [String]
        var id: String { entry.id }
    }

    static func rows(_ log: [CallLogEntry]) -> [Row] {
        var out = [Row]()
        let calendar = Calendar.current
        for e in log {
            if let last = out.last?.entry, last.peerKey == e.peerKey, last.groupId == e.groupId, last.outgoing == e.outgoing,
               (last.status == .missed) == (e.status == .missed), last.video == e.video,
               calendar.isDate(Date(timeIntervalSince1970: TimeInterval(last.startedAt) / 1000),
                               inSameDayAs: Date(timeIntervalSince1970: TimeInterval(e.startedAt) / 1000)) {
                out[out.count - 1].ids.append(e.id)
            } else {
                out.append(Row(entry: e, ids: [e.id]))
            }
        }
        return out
    }

    var body: some View {
        let rows = Self.rows(calls.log)
        NavigationStack {
            List(selection: $selection) {
                if calls.log.isEmpty {
                    ContentUnavailableView("Noch keine Anrufe", systemImage: "phone",
                                           description: Text("Rufe einen Kontakt aus seinem Chat an – mit oder ohne Video."))
                        .listRowSeparator(.hidden)
                }
                ForEach(rows) { r in
                    row(r)
                        .tag(r.id)
                        .swipeActions {
                            Button("Löschen", role: .destructive) { Task { await calls.delete(r.ids) } }
                        }
                        .contextMenu {
                            Button("Auswählen", systemImage: "checkmark.circle") {
                                selection = [r.id]
                                withAnimation { editMode = .active }
                            }
                            Button("Löschen", systemImage: "trash", role: .destructive) { Task { await calls.delete(r.ids) } }
                        }
                }
            }
            .listStyle(.plain)
            .environment(\.editMode, $editMode)
            .navigationTitle(editMode.isEditing ? Text(selectionTitle) : Text("Anrufe"))
            .toolbar {
                if editMode.isEditing {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Fertig") { endSelection() }
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(role: .destructive) {
                            let ids = rows.filter { selection.contains($0.id) }.flatMap(\.ids)
                            endSelection()
                            Task { await calls.delete(ids) }
                        } label: {
                            Image(systemName: "trash")
                        }
                        .disabled(selection.isEmpty)
                        .accessibilityLabel("Löschen")
                    }
                } else {
                    // „Neuer Anruf“ mit Kontaktauswahl (Calls/NewCallPicker.swift).
                    ToolbarItem(placement: .topBarTrailing) { NewCallButton() }
                }
                if !editMode.isEditing && !calls.log.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Button("Auswählen", systemImage: "checkmark.circle") { withAnimation { editMode = .active } }
                            Button("Anrufliste löschen", systemImage: "trash", role: .destructive) { confirmClear = true }
                        } label: {
                            Image(systemName: "ellipsis.circle")
                        }
                    }
                }
            }
            .confirmationDialog("Anrufliste löschen?", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Anrufliste löschen", role: .destructive) { Task { await calls.clearLog() } }
            } message: {
                Text("Alle Anrufe verschwinden aus der Anrufliste. Die Hinweise in den Chats bleiben.")
            }
            .navigationDestination(item: $openChat) { chat in ChatView(chat: chat) }
            .task { await calls.refreshLog() }
            .task(id: calls.log.map(\.id)) { await refreshCallable() }
            .onAppear { calls.markSeen() }
            .onChange(of: calls.unseenMissed) { _, n in if n > 0 { calls.markSeen() } }
            .onChange(of: calls.log.isEmpty) { _, empty in if empty { endSelection() } }
        }
    }

    private var selectionTitle: String {
        selection.isEmpty ? String(localized: "Auswählen") : String(localized: "\(selection.count) ausgewählt")
    }

    private func endSelection() {
        selection = []
        withAnimation { editMode = .inactive }
    }

    /// Welche Netz-Chats und Gruppen der Liste sich gerade anrufen lassen.
    private func refreshCallable() async {
        guard let m = AppModel.shared.messenger else { return }
        var net = Set<String>()
        var groups = Set<String>()
        for chat in Set(calls.log.compactMap(\.groupId)) {
            if chat.isNetChat {
                if await m.netCallable(chat) { net.insert(chat) }
            } else if await m.groupCallsAvailable(chat) {
                groups.insert(chat)
            }
        }
        netCallable = net
        groupCallable = groups
    }

    private func row(_ r: Row) -> some View {
        let entry = r.entry
        let chat = entry.groupId ?? entry.peerKey
        let net = entry.groupId?.isNetChat == true
        let base = entry.groupCall && model.name(of: chat) == String(chat.prefix(8)) ? String(localized: "Gruppenanruf") : model.name(of: chat)
        let name = r.ids.count > 1 ? "\(base) (\(r.ids.count))" : base
        let missed = entry.status == .missed && !entry.outgoing
        return HStack(spacing: 12) {
            ChatAvatarView(id: chat, name: base, size: 44, online: entry.groupId == nil && model.isOnline(entry.peerKey))
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(name).font(.body.weight(.medium)).foregroundStyle(missed ? .red : .primary).lineLimit(1)
                    if net, let badge = NetworksModel.shared.badge(for: chat) {
                        Text(badge).font(.caption2).padding(.horizontal, 5).padding(.vertical, 1)
                            .background(Capsule().fill(Color.secondary.opacity(0.15))).foregroundStyle(.secondary)
                    }
                }
                HStack(spacing: 4) {
                    Image(systemName: entry.outgoing ? "arrow.up.right" : "arrow.down.left")
                        .foregroundStyle(entry.status == .completed ? Color.green : Color.red)
                    if entry.groupCall { Image(systemName: "person.3.fill").accessibilityLabel("Gruppenanruf") }
                    if net && entry.video { Image(systemName: "video").accessibilityLabel("Videoanruf") }
                    Text(CallText.when(entry.startedAt))
                    if entry.durationSec > 0 { Text("· \(CallText.duration(entry.durationSec))") }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
            Spacer()
            if !editMode.isEditing {
                callBackButton(entry, chat: chat, net: net)
                Button { openChat = chat } label: {
                    Image(systemName: "info.circle").font(.title3)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Chat öffnen")
            }
        }
        .contentShape(Rectangle())
    }

    /// Zurückrufen wie zuletzt; Gruppen ohne erlaubte Anrufe und Netz-Chats, die es nicht können, ohne Knopf.
    @ViewBuilder
    private func callBackButton(_ entry: CallLogEntry, chat: String, net: Bool) -> some View {
        if net {
            if netCallable.contains(chat) {
                Button { Task { await calls.start(chat, video: false) } } label: {
                    Image(systemName: "phone").font(.title3)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Über \(netLabel(chat) ?? "Netz") anrufen")
            }
        } else if entry.groupCall {
            if groupCallable.contains(chat) {
                Button { Task { await calls.callBack(chat, video: entry.video) } } label: {
                    Image(systemName: "phone.badge.plus").font(.title3)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Gruppenanruf")
            }
        } else {
            Button { Task { await calls.start(entry.peerKey, video: entry.video) } } label: {
                Image(systemName: entry.video ? "video" : "phone").font(.title3)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(entry.video ? Text("Videoanruf") : Text("Sprachanruf"))
        }
    }

    /// „WhatsApp“ o. Ä. für Anrufe aus einem Netz.
    private func netLabel(_ chat: String) -> String? {
        NetworksModel.shared.networkName(of: chat)
    }
}
