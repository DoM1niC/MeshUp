import MeshUpCore
import SwiftUI

/// Reiter „Anrufe“ (CallsTab der App): neueste zuerst; verpasste rot. Tippen ruft zurück (wie zuvor, mit oder ohne Video),
/// das Info-Symbol öffnet den Chat. Wischen löscht aus der Liste (der Hinweis im Chat bleibt, wie in der App).
struct CallLogView: View {
    @Environment(AppModel.self) private var model
    @State private var calls = CallController.shared
    @State private var openChat: String?
    @State private var confirmClear = false

    var body: some View {
        NavigationStack {
            List {
                if calls.log.isEmpty {
                    ContentUnavailableView("Noch keine Anrufe", systemImage: "phone",
                                           description: Text("Rufe einen Kontakt aus seinem Chat an – mit oder ohne Video."))
                        .listRowSeparator(.hidden)
                }
                ForEach(calls.log, id: \.id) { entry in
                    row(entry)
                        .swipeActions {
                            Button("Löschen", role: .destructive) { Task { await calls.delete([entry.id]) } }
                        }
                }
            }
            .listStyle(.plain)
            .navigationTitle("Anrufe")
            .toolbar {
                if !calls.log.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Button("Anrufliste löschen", systemImage: "trash", role: .destructive) { confirmClear = true }
                        } label: {
                            Image(systemName: "ellipsis.circle")
                        }
                    }
                }
            }
            .confirmationDialog("Anrufliste löschen?", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Anrufliste löschen", role: .destructive) { Task { await calls.delete(calls.log.map(\.id)) } }
            } message: {
                Text("Alle Anrufe verschwinden aus der Anrufliste. Die Hinweise in den Chats bleiben.")
            }
            .navigationDestination(item: $openChat) { chat in ChatView(chat: chat) }
            .task { await calls.refreshLog() }
            .onAppear { calls.markSeen() }
            .onChange(of: calls.unseenMissed) { _, n in if n > 0 { calls.markSeen() } }
        }
    }

    private func row(_ entry: CallLogEntry) -> some View {
        let name = model.name(of: entry.peerKey)
        let missed = entry.status == .missed && !entry.outgoing
        return HStack(spacing: 12) {
            AvatarView(key: entry.peerKey, name: name, size: 44, online: model.isOnline(entry.peerKey))
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.body.weight(.medium)).foregroundStyle(missed ? .red : .primary).lineLimit(1)
                HStack(spacing: 4) {
                    Image(systemName: entry.outgoing ? "arrow.up.right" : "arrow.down.left")
                        .foregroundStyle(entry.status == .completed ? Color.green : Color.red)
                    Text(CallText.when(entry.startedAt))
                    if entry.status == .completed && entry.durationSec > 0 { Text("· \(CallText.duration(entry.durationSec))") }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
            Spacer()
            Button {
                Task { await calls.start(entry.peerKey, video: entry.video) }
            } label: {
                Image(systemName: entry.video ? "video" : "phone").font(.title3)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(entry.video ? Text("Videoanruf") : Text("Sprachanruf"))
            Button { openChat = entry.peerKey } label: {
                Image(systemName: "info.circle").font(.title3)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Chat öffnen")
        }
        .contentShape(Rectangle())
    }
}
