import MeshUpCore
import SwiftUI

/// „Neuer Chat“ (NewChatScreen.kt der App): oben neue Gruppe, Broadcast-Liste, Kontakt hinzufügen, eigener QR-Code und Einladen, darunter
/// Vorschläge aus dem Adressbuch und die eigenen Kontakte mit Suche – lange Listen nach Buchstaben. Mit verbundenen Netzen steht oben
/// eine Leiste, die zwischen MeshUp und den Netzen wechselt.
struct NewChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Chat öffnen; das Blatt schließt sich selbst.
    let open: (String) -> Void
    @State private var nets = NetworksModel.shared
    @State private var target: NetTarget?
    @State private var query = ""
    @State private var contacts: [Contact] = []
    @State private var matches: [DirectoryMatch] = []
    @State private var step: Step?
    @State private var note: String?

    private enum Step: String, Identifiable {
        case group, broadcast, add, code, find
        var id: String { rawValue }
    }

    var body: some View {
        NavigationStack {
            Group {
                if let target {
                    NetNewChatPage(target: target, query: query) { if let chat = $0 { finish(chat) } }
                } else {
                    list
                }
            }
            .topBar { if !nets.targets.isEmpty { tabs } }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always),
                        prompt: Text(target.map { String(localized: "In \($0.name) suchen") } ?? String(localized: "Kontakte suchen")))
            .navigationTitle("Neuer Chat")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
            .task(id: model.chats.count) { await load() }
            .sheet(item: $step, onDismiss: { Task { await load() } }) { step in
                switch step {
                case .group:
                    NewGroupView { chat in
                        if let chat { finish(chat) } else { self.step = nil }
                    } join: { invite in
                        self.step = nil
                        dismiss()
                        model.groups.incomingInvite = invite
                    }
                case .broadcast:
                    BroadcastEditView(list: nil) { id in
                        if let id { finish(id) } else { self.step = nil }
                    }
                case .add: AddContactView(scan: true, onLeave: leave) { finish($0) }
                case .code: AddContactView(onLeave: leave) { finish($0) }
                case .find:
                    NavigationStack {
                        FindContactsView()
                            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { self.step = nil } } }
                    }
                }
            }
            .alert(note ?? "", isPresented: Binding(get: { note != nil }, set: { if !$0 { note = nil } })) { Button("OK", role: .cancel) {} }
        }
    }

    private func leave() {
        dismiss()
    }

    /// MeshUp und die verbundenen Netze.
    private var tabs: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            GlassGroup {
                HStack(spacing: 8) {
                    tab("MeshUp", nil)
                    ForEach(nets.targets) { t in tab(t.name, t) }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
        }
    }

    private func tab(_ title: String, _ value: NetTarget?) -> some View {
        let on = target == value
        return Button { withAnimation(.snappy(duration: 0.2)) { target = value } } label: {
            Text(title)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(on ? MeshTheme.onAccent : Color.primary)
                .padding(.horizontal, 16)
                .frame(minHeight: 36)
                .glassSurface(Capsule(), tint: on ? MeshTheme.accent : nil, interactive: true)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private var list: some View {
        let q = query.trimmingCharacters(in: .whitespaces)
        let shown = q.isEmpty ? contacts : contacts.filter { $0.displayName.localizedStandardContains(q) }
        let sections = ContactLetters.sections(shown, from: q.isEmpty ? ContactLetters.from : .max) { $0.displayName }
        return List {
            if q.isEmpty {
                Section {
                    action("Neue Gruppe", "person.3.fill", id: "chats.newGroup") { step = .group }
                    action("Neue Broadcast-Liste", "megaphone.fill", id: "chats.newBroadcast") { step = .broadcast }
                    action("Kontakt hinzufügen", "person.badge.plus", subtitle: "Per QR-Code, NFC oder Link", id: "chats.add") { step = .add }
                    action("Mein QR-Code", "qrcode", id: "chats.myCode") { step = .code }
                    if let card = model.card {
                        ShareLink(item: card.invitation(german: Locale.current.language.languageCode?.identifier != "en")) {
                            ActionLabel(title: "Freunde einladen", symbol: "square.and.arrow.up", subtitle: "Einladungslink teilen")
                        }
                        .buttonStyle(.plain)
                    }
                }
                Section {
                    ForEach(matches) { m in matchRow(m) }
                    action("Kontakte finden", "person.crop.circle.badge.questionmark", subtitle: "Über Telefonnummer oder E-Mail", id: "newchat.find") { step = .find }
                } header: {
                    if !matches.isEmpty { Text("Aus deinem Adressbuch") }
                }
            }
            if sections.isEmpty {
                Section {
                    Text(q.isEmpty ? "Noch keine Kontakte. Scanne den QR-Code eines Freundes, haltet die Handys per NFC aneinander oder schickt euch einen Einladungslink."
                                   : "Keine Treffer")
                        .foregroundStyle(.secondary)
                }
            }
            ForEach(sections, id: \.letter) { s in
                Section {
                    ForEach(s.items) { c in row(c) }
                } header: {
                    Text(s.letter ?? String(localized: "Kontakte"))
                }
                .sectionIndex(s.letter)
            }
        }
        .listStyle(.insetGrouped)
        .contentMargins(.top, 8, for: .scrollContent)
    }

    private func action(_ title: LocalizedStringKey, _ symbol: String, subtitle: LocalizedStringKey? = nil, id: String, run: @escaping () -> Void) -> some View {
        Button(action: run) { ActionLabel(title: title, symbol: symbol, subtitle: subtitle) }
            .buttonStyle(.plain)
            .accessibilityIdentifier(id)
    }

    private struct ActionLabel: View {
        let title: LocalizedStringKey
        let symbol: String
        var subtitle: LocalizedStringKey?

        var body: some View {
            HStack(spacing: 14) {
                Image(systemName: symbol)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(MeshTheme.accent)
                    .frame(width: 40, height: 40)
                    .background(MeshTheme.accent.opacity(0.14), in: Circle())
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).foregroundStyle(Color.primary)
                    if let subtitle { Text(subtitle).font(.footnote).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
    }

    private func row(_ c: Contact) -> some View {
        let online = model.isOnline(c.key)
        let about = ProfileModel.shared.about(of: c.key)
        return Button { finish(c.key) } label: {
            HStack(spacing: 14) {
                AvatarView(key: c.key, name: c.displayName, size: 40, online: online)
                VStack(alignment: .leading, spacing: 1) {
                    HStack(spacing: 4) {
                        Text(c.displayName).foregroundStyle(Color.primary).lineLimit(1)
                        if c.verified { Image(systemName: "checkmark.seal.fill").font(.caption).foregroundStyle(MeshTheme.accent).accessibilityLabel("Verifiziert") }
                    }
                    Text(!about.isEmpty ? about : online ? String(localized: "In der Nähe") : String(localized: "Hey, ich nutze MeshUp!"))
                        .font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("newchat.contact")
    }

    private func matchRow(_ m: DirectoryMatch) -> some View {
        HStack(spacing: 14) {
            AvatarView(key: m.key, name: m.name, size: 40)
            VStack(alignment: .leading, spacing: 1) {
                Text(m.name).lineLimit(1)
                Text(m.ambiguous ? "Mehrere Konten zu diesem Eintrag" : "Nutzt MeshUp").font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            Button("Anfragen") {
                Task {
                    do {
                        _ = try await model.messenger?.addDirectoryMatch(m)
                        note = String(localized: "Anfrage an \(m.name) gesendet.")
                    } catch {
                        note = String(localized: "Anfrage ließ sich nicht senden.")
                    }
                    await model.refresh()
                    await load()
                }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
    }

    private func load() async {
        guard let m = model.messenger else { return }
        contacts = await m.contacts().filter { $0.saved && !$0.blocked && $0.key != model.myKey && $0.key.isMeshKey }
        matches = await m.directoryMatches()
    }

    /// Schließt alle Blätter in einem Zug – ohne „Neuer Chat“ dazwischen noch einmal zu zeigen.
    private func finish(_ chat: String) {
        dismiss()
        open(chat)
    }
}

private extension View {
    /// Buchstabenleiste am Rand (ab iOS 26).
    @ViewBuilder
    func sectionIndex(_ letter: String?) -> some View {
        if #available(iOS 26.0, *), let letter { sectionIndexLabel(Text(letter)) } else { self }
    }
}
