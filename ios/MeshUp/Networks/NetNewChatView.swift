import MeshUpCore
import SwiftUI

/// In der Chatliste: „Neuer Chat im Netz“ – nur, wenn eine gekoppelte Bridge ein verbundenes Konto hat.
struct NetListAdditions: ViewModifier {
    @State private var nets = NetworksModel.shared
    @Binding var path: [String]
    @State private var showNew = false

    func body(content: Content) -> some View {
        content
            .toolbar {
                if !nets.targets.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showNew = true } label: { Image(systemName: "globe") }
                            .accessibilityLabel("Neuer Chat im Netz")
                            .accessibilityIdentifier("chats.newNetChat")
                    }
                }
            }
            .sheet(isPresented: $showNew) {
                NetNewChatView { chat in
                    showNew = false
                    if let chat { path = [chat] }
                }
            }
    }
}

/// „Neuer Chat“ in einem verbundenen Netz (ui/networks/NetNewChat.kt der App): oben das Netz, darunter „per Telefonnummer“ bzw.
/// „per ID“, Favoriten und die Kontaktliste der Bridge; mit Suche – in Netzen mit search.v1 auch die Treffer der Bridge.
struct NetNewChatView: View {
    @State private var nets = NetworksModel.shared
    let done: (String?) -> Void

    @State private var target: NetTarget?
    @State private var options = NetNewChatOptions()
    @State private var contacts: [NetPerson] = []
    @State private var loading = false
    @State private var listError: String?
    @State private var query = ""
    @State private var hits: [NetPerson] = []
    @State private var searching = false
    @State private var searchError: String?
    @State private var busy: String?
    @State private var failure: String?
    @State private var askPhone = false
    @State private var askId = false
    @State private var entry = ""

    var body: some View {
        NavigationStack {
            List {
                if nets.targets.count > 1 {
                    Section {
                        Picker("Netz", selection: $target) {
                            ForEach(nets.targets) { Text($0.name).tag(Optional($0)) }
                        }
                        .pickerStyle(.segmented)
                        .listRowBackground(Color.clear)
                    }
                }
                if let target {
                    actions(target)
                    contactSections(target)
                    searchSection(target)
                } else {
                    Text("Kein verbundenes Konto in einem Netz").foregroundStyle(.secondary)
                }
            }
            .searchable(text: $query, prompt: Text(target.map { String(localized: "In \($0.name) suchen") } ?? String(localized: "Suchen")))
            .navigationTitle(target.map { String(localized: "Neuer Chat über \($0.name)") } ?? String(localized: "Neuer Chat im Netz"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } } }
            .task { if target == nil { target = nets.targets.first } }
            .task(id: target) { await load() }
            .task(id: "\(target?.id ?? "")|\(query)") { await search() }
            .alert(String(localized: "Neuer Chat über \(target?.name ?? "")"), isPresented: $askPhone) {
                TextField("+49 170 1234567", text: $entry).keyboardType(.phonePad)
                Button("Chat beginnen") { start(identifier: entry, name: nil, key: "phone") }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                Text("Telefonnummer im internationalen Format, etwa +49 170 1234567.")
            }
            .alert(String(localized: "Neuer Chat über \(target?.name ?? "")"), isPresented: $askId) {
                TextField(options.idHint ?? "", text: $entry).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Chat beginnen") { start(identifier: entry, name: nil, key: "id") }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                if let hint = options.idHint {
                    Text("Die Kennung der Person bei \(target?.name ?? ""), etwa \(hint).")
                } else {
                    Text("Die Kennung der Person bei \(target?.name ?? "").")
                }
            }
            .alert(failure ?? "", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                Button("OK", role: .cancel) { failure = nil }
            }
        }
    }

    // ---------------------------------------------------------------- Abschnitte

    @ViewBuilder
    private func actions(_ t: NetTarget) -> some View {
        if options.phone || options.id {
            Section {
                if options.phone {
                    Button {
                        entry = ""
                        askPhone = true
                    } label: {
                        row(title: String(localized: "Neuer Chat per Telefonnummer"), subtitle: String(localized: "Alle bei \(t.name)"), systemImage: "phone.circle.fill",
                            busy: busy == "phone")
                    }
                    .accessibilityIdentifier("netNewChat.phone")
                }
                if options.id {
                    Button {
                        entry = ""
                        askId = true
                    } label: {
                        row(title: String(localized: "Neuer Chat per \(t.name)-ID"), subtitle: options.idHint ?? String(localized: "Alle bei \(t.name)"),
                            systemImage: "at.circle.fill", busy: busy == "id")
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func contactSections(_ t: NetTarget) -> some View {
        let shown = filtered
        let favorites = shown.filter(\.favorite)
        if !favorites.isEmpty {
            Section("Favoriten") { ForEach(favorites) { person($0, hit: false) } }
        }
        if options.contacts {
            Section(String(localized: "Über \(t.name)")) {
                if loading && contacts.isEmpty {
                    HStack { ProgressView(); Text("Kontakte werden geladen …").foregroundStyle(.secondary) }
                } else if let listError, contacts.isEmpty {
                    Text(listError).foregroundStyle(.secondary)
                } else if shown.isEmpty {
                    Text(query.isEmpty ? String(localized: "Keine Kontakte über \(t.name)") : String(localized: "Keine Treffer"))
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(shown.filter { !$0.favorite }.prefix(500)) { person($0, hit: false) }
                }
            }
        }
    }

    @ViewBuilder
    private func searchSection(_ t: NetTarget) -> some View {
        if options.search {
            Section(String(localized: "Weitere Treffer in \(t.name)")) {
                if NetSearchRules.clean(query) == nil {
                    Text(query.isEmpty ? String(localized: "Suche nach einem Namen, um Personen in \(t.name) zu finden.")
                         : String(localized: "Für die Suche in \(t.name) mindestens 2 Zeichen eingeben."))
                        .font(.footnote).foregroundStyle(.secondary)
                } else if searching {
                    HStack { ProgressView(); Text("Suche in \(t.name) …").foregroundStyle(.secondary) }
                } else if let searchError {
                    Text(searchError).font(.footnote).foregroundStyle(.secondary)
                } else {
                    let known = Set(contacts.map(\.id))
                    let more = hits.filter { !known.contains($0.id) }
                    if more.isEmpty {
                        Text("Keine weiteren Treffer in \(t.name)").font(.footnote).foregroundStyle(.secondary)
                    } else {
                        ForEach(more) { person($0, hit: true) }
                    }
                }
            }
        }
    }

    private func person(_ p: NetPerson, hit: Bool) -> some View {
        Button { start(person: p, hit: hit) } label: {
            HStack(spacing: 12) {
                AvatarView(key: p.id, name: p.name, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(p.name).foregroundStyle(.primary).lineLimit(1)
                        if p.isBot { Text("Bot").font(.caption2).foregroundStyle(.secondary) }
                    }
                    if let line = p.line { Text(line).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer()
                if busy == p.id { ProgressView() }
            }
        }
        .disabled(busy != nil)
        .task { await AppModel.shared.messenger?.ensureNetAvatar(p.id) }
        .accessibilityIdentifier("netNewChat.contact")
    }

    private func row(title: String, subtitle: String, systemImage: String, busy: Bool) -> some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage).font(.title).foregroundStyle(.tint)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundStyle(.primary)
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if busy { ProgressView() }
        }
    }

    // ---------------------------------------------------------------- Laden, Suchen, Beginnen

    /// Kontakte nach Name bzw. Nummer („0170 123“ findet „+49 170 1234567“).
    private var filtered: [NetPerson] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !q.isEmpty else { return contacts }
        var digits = q.filter(\.isNumber)
        while digits.hasPrefix("0") { digits.removeFirst() }
        return contacts.filter { p in
            p.name.lowercased().contains(q) || p.identifiers.contains { $0.lowercased().contains(q) }
                || (digits.count >= 3 && p.identifiers.contains { $0.filter(\.isNumber).contains(digits) })
        }
    }

    private func load() async {
        guard let t = target, let m = AppModel.shared.messenger else { return }
        options = await m.netNewChatOptions(bridge: t.bridge, network: t.network)
        contacts = []
        listError = nil
        hits = []
        guard options.contacts else { return }
        loading = true
        let result = await m.netContacts(bridge: t.bridge, network: t.network)
        guard target == t else { return }
        loading = false
        contacts = result.items
        if let e = result.error, e.code != "unsupported" { listError = NetText.errorText(e) }
        if result.error?.code == "unsupported" { options.contacts = false }
    }

    private func search() async {
        guard let t = target, options.search, let q = NetSearchRules.clean(query), let m = AppModel.shared.messenger else {
            hits = []
            searching = false
            return
        }
        // Entprellt: erst nach einer kurzen Pause beim Tippen.
        try? await Task.sleep(for: .milliseconds(400))
        guard !Task.isCancelled else { return }
        searching = true
        searchError = nil
        let result = await m.searchNet(bridge: t.bridge, network: t.network, query: q)
        guard !Task.isCancelled else { return }
        searching = false
        hits = result.items
        searchError = result.error.map { $0.code == "timeout" ? String(localized: "\(t.name)-Bridge antwortet nicht") : NetText.errorText($0) }
    }

    private func start(person p: NetPerson, hit: Bool) {
        guard busy == nil, let t = target, let m = AppModel.shared.messenger else { return }
        busy = p.id
        Task {
            let result = await m.startNetChat(with: p, searchHit: hit)
            finish(result, network: t.name)
        }
    }

    private func start(identifier: String, name: String?, key: String) {
        guard busy == nil, let t = target, let m = AppModel.shared.messenger else { return }
        let ident = identifier.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !ident.isEmpty else { return }
        busy = key
        Task {
            let result = await m.startNetChat(bridge: t.bridge, network: t.network, identifier: ident, name: name)
            finish(result, network: t.name)
        }
    }

    private func finish(_ result: NetChatStart, network: String) {
        busy = nil
        switch result {
        case .chat(let id):
            Task { await AppModel.shared.refresh() }
            done(id)
        case .failed(let e):
            failure = NetText.startError(e, network: network)
        }
    }
}
