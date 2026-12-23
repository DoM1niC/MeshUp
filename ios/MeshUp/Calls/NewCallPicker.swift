import MeshUpCore
import SwiftUI

/// Knopf „Neuer Anruf“ im Reiter „Anrufe“ (HomeScreen/CallsTab der App): öffnet die Kontaktauswahl.
struct NewCallButton: View {
    @State private var picking = false

    var body: some View {
        Button { picking = true } label: {
            Image(systemName: "phone.badge.plus")
        }
        .accessibilityLabel("Neuer Anruf")
        .accessibilityIdentifier("calls.new")
        .sheet(isPresented: $picking) { NewCallPicker() }
    }
}

/// „Anruf starten“ (NewChatScreen(forCall) der App): die eigenen Kontakte ohne Bridges – antippen ruft an (Sprache); darunter je
/// Netz die Einzelchats, die sich über ihre Bridge anrufen lassen. Suche nach Namen.
struct NewCallPicker: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var contacts: [Contact] = []
    @State private var netTargets: [(network: String, chats: [NetChatInfo])] = []
    @State private var query = ""

    var body: some View {
        let q = query.trimmingCharacters(in: .whitespaces)
        let shown = q.isEmpty ? contacts : contacts.filter { $0.displayName.localizedStandardContains(q) }
        let net = netTargets.map { ($0.network, q.isEmpty ? $0.chats : $0.chats.filter { $0.title.localizedStandardContains(q) }) }
            .filter { !$0.1.isEmpty }
        NavigationStack {
            List {
                if shown.isEmpty && net.isEmpty {
                    Text(q.isEmpty ? "Noch keine Kontakte. Scanne den QR-Code eines Freundes, haltet die Handys per NFC aneinander oder schickt euch einen Einladungslink."
                                   : "Keine Treffer")
                        .foregroundStyle(.secondary)
                }
                if !shown.isEmpty {
                    Section {
                        ForEach(shown) { c in contactRow(c) }
                    } header: {
                        Text(shown.count == 1 ? String(localized: "1 Kontakt") : String(localized: "\(shown.count) Kontakte"))
                    }
                }
                ForEach(net, id: \.0) { network, chats in
                    Section(network) {
                        ForEach(chats, id: \.id) { c in
                            row(name: c.title.isEmpty ? network : c.title, key: c.id, subtitle: NetText.via(network), online: false) {
                                call(c.id)
                            }
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "Suchen")
            .navigationTitle("Anruf starten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
            .task { await load() }
        }
    }

    private func contactRow(_ c: Contact) -> some View {
        let online = model.isOnline(c.key)
        let about = ProfileModel.shared.about(of: c.key)
        let subtitle = !about.isEmpty ? about : online ? String(localized: "In der Nähe") : String(localized: "Hey, ich nutze MeshUp!")
        return row(name: c.displayName, key: c.key, subtitle: subtitle, online: online) { call(c.key) }
            .accessibilityIdentifier("calls.pick")
    }

    private func row(name: String, key: String, subtitle: String, online: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                AvatarView(key: key, name: name, size: 44, online: online)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.body.weight(.medium)).foregroundStyle(Color.primary).lineLimit(1)
                    Text(subtitle).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer()
                Image(systemName: "phone").foregroundStyle(MeshTheme.accent)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("\(name) anrufen"))
    }

    private func call(_ chat: String) {
        dismiss()
        Task { await CallController.shared.start(chat, video: false) }
    }

    private func load() async {
        guard let m = model.messenger else { return }
        let nets = NetworksModel.shared
        // Nie die Bridge selbst: Sie ist kein Gesprächspartner, ihre Kontakte stehen unter ihrem Netz.
        contacts = await m.contacts()
            .filter { $0.saved && !$0.blocked && $0.key != model.myKey && $0.key.isMeshKey && nets.bridge($0.key) == nil }
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
        var byNetwork = [String: [NetChatInfo]]()
        for c in nets.chats.values where c.isDirect {
            guard await m.netCallable(c.id) else { continue }
            byNetwork[nets.networkName(of: c.id) ?? String(localized: "Netz"), default: []].append(c)
        }
        netTargets = byNetwork.keys.sorted().map { key in
            (key, byNetwork[key]!.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending })
        }
    }
}
