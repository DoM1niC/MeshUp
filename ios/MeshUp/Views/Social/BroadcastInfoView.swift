import MeshUpCore
import SwiftUI

/// Broadcast-Info (BroadcastInfoScreen der App): Name (antippen ändert ihn), Suchen und Empfänger bearbeiten, Medien und Markierte,
/// Hintergrund und Sperre, darunter die Empfänger – antippen: Nachricht, Kontakt ansehen, entfernen.
struct BroadcastInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let list: String
    /// Liste gelöscht: auch den Verlauf schließen.
    let deleted: () -> Void
    @State private var info: BroadcastInfo?
    @State private var contacts = [String: Contact]()
    @State private var editing = false
    @State private var renaming = false
    @State private var newName = ""
    @State private var confirmDelete = false
    @State private var contact: Recipient?

    private struct Recipient: Identifiable {
        let id: String
    }

    private var title: String { info?.title ?? String(localized: "Broadcast-Liste") }
    private var recipients: [String] {
        (info?.recipients ?? []).sorted { model.name(of: $0).localizedCaseInsensitiveCompare(model.name(of: $1)) == .orderedAscending }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    header
                    ChatInfoButtons(chat: list, direct: false, add: { editing = true }, leave: { dismiss() })
                }
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                ChatInfoContent(chat: list, title: title, leave: { dismiss() })
                ChatInfoSettings(chat: list, incoming: false)
                Section {
                    Button { editing = true } label: { Label("Empfänger bearbeiten", systemImage: "person.badge.plus") }
                        .accessibilityIdentifier("broadcast.recipients.edit")
                    ForEach(recipients, id: \.self) { row($0) }
                } header: {
                    Text("\(recipients.count) Empfänger")
                } footer: {
                    Text("Jeder Empfänger bekommt die Nachricht einzeln von dir, Antworten kommen im Einzelchat an – niemand sieht die anderen Empfänger. Wer dich nicht als Kontakt gespeichert hat, bekommt sie wie eine Nachricht von Unbekannten und kann dich hinzufügen oder blockieren.")
                }
                Section {
                    ChatExportButton(chat: list)
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Broadcast-Liste löschen", systemImage: "trash") }
                        .accessibilityIdentifier("broadcast.delete")
                }
            }
            .navigationTitle("Broadcast-Info")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
                ToolbarItem(placement: .topBarLeading) {
                    Button { rename() } label: { Label("Listennamen ändern", systemImage: "pencil") }
                        .accessibilityIdentifier("broadcast.rename")
                }
            }
            .alert("Listennamen ändern", isPresented: $renaming) {
                TextField("Name der Liste", text: $newName)
                Button("Abbrechen", role: .cancel) {}
                Button("Sichern") { save(name: newName) }
            } message: {
                Text("Bleibt das Feld leer, heißt die Liste „\(BroadcastRules.title("", recipients: recipients.count))“.")
            }
            .alert("„\(title)“ löschen?", isPresented: $confirmDelete) {
                Button("Abbrechen", role: .cancel) {}
                Button("Löschen", role: .destructive) {
                    Task {
                        await model.deleteBroadcastList(list)
                        dismiss()
                        deleted()
                    }
                }
            } message: {
                Text("Die Liste und ihre Nachrichten hier verschwinden. Die Nachrichten in den Einzelchats mit den Empfängern bleiben.")
            }
            .sheet(isPresented: $editing) {
                BroadcastEditView(list: info) { _ in
                    editing = false
                    Task { await load() }
                }
            }
            .sheet(item: $contact) { c in
                ContactInfoView(key: c.id, name: model.name(of: c.id), verified: contacts[c.id]?.verified ?? false, leave: { dismiss() })
            }
            .chatNotices(bottom: 16)
            .task { await load() }
        }
    }

    private var header: some View {
        VStack(spacing: 10) {
            BroadcastAvatar(size: 104)
            Button(action: rename) { Text(title).font(.title2.bold()).multilineTextAlignment(.center) }
                .buttonStyle(.plain)
                .accessibilityHint("Listennamen ändern")
            // Heißt die Liste automatisch „3 Empfänger“, steht die Zahl schon im Namen.
            Text(info?.name.isEmpty == false ? String(localized: "Broadcast-Liste · \(recipients.count) Empfänger") : String(localized: "Broadcast-Liste"))
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
    }

    private func row(_ key: String) -> some View {
        let name = model.name(of: key)
        return Menu {
            Button { ChatJump.open(key, leave: { dismiss() }) } label: { Label("Nachricht an \(name)", systemImage: "message") }
            Button { contact = Recipient(id: key) } label: { Label("\(name) ansehen", systemImage: "info.circle") }
            Button(role: .destructive) { remove(key, name: name) } label: { Label("\(name) entfernen", systemImage: "person.badge.minus") }
        } label: {
            HStack(spacing: 12) {
                AvatarView(key: key, name: name, size: 40)
                VStack(alignment: .leading, spacing: 1) {
                    Text(name).foregroundStyle(Color.primary).lineLimit(1)
                    let about = ProfileModel.shared.about(of: key)
                    if !about.isEmpty { Text(about).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("broadcast.recipient")
    }

    private func load() async {
        info = await model.broadcastList(list)
        let all = await model.messenger?.contacts() ?? []
        contacts = Dictionary(all.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
    }

    private func rename() {
        newName = info?.name ?? ""
        renaming = true
    }

    private func save(name: String) {
        guard let info else { return }
        Task {
            await model.updateBroadcastList(list, name: name.trimmingCharacters(in: .whitespacesAndNewlines), recipients: info.recipients)
            await load()
        }
    }

    private func remove(_ key: String, name: String) {
        guard let info else { return }
        Task {
            await model.updateBroadcastList(list, name: info.name, recipients: info.recipients.filter { $0 != key })
            await load()
            ChatManage.shared.show(String(localized: "\(name) entfernt"))
        }
    }
}
