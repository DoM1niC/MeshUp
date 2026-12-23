import MeshUpCore
import SwiftUI

// Mitglieder einer Netz-Gruppe bzw. Community (ui/networks/NetMembersUi.kt der App): Zeile, Blatt mit den Aktionen, Rückfrage
// vor dem Entfernen und Bannen, „Mitglieder hinzufügen“. Regeln: NetMembers im Kern, Befehle: NetManage.swift.

/// Angetipptes Mitglied: was das Blatt zeigt und anbietet.
struct NetMemberTarget: Identifiable, Equatable {
    /// Gruppe bzw. Space und ihr Name (für die Rückfrage).
    let chat: String
    let group: String
    let key: String
    let name: String
    var role: String?
    var actions: [NetMembers.Action] = []
    /// „Nachricht an …“ – nicht bei Eingeladenen einer Community.
    var message = true
    /// Ein Grund lässt sich mitgeben (Netze mit Bann).
    var reason = false
    /// Mitglied einer Community: eigene Sätze.
    var community = false
    var id: String { key }
}

/// Zeile eines Mitglieds: Bild, Name, Rolle bzw. laufende Aktion; Bild erst holen, wenn die Zeile zu sehen ist.
struct NetMemberRow: View {
    let key: String
    let name: String
    var detail: String?
    var role: String?
    var busy = false
    /// nil = nicht antippbar (ich selbst).
    var open: (() -> Void)?

    var body: some View {
        Button { open?() } label: {
            HStack(spacing: 12) {
                AvatarView(key: key, name: name, size: 36)
                VStack(alignment: .leading, spacing: 1) {
                    Text(name).foregroundStyle(Color.primary).lineLimit(1)
                    if let detail { Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer(minLength: 8)
                if busy {
                    ProgressView()
                } else if let role {
                    Text(role).font(.caption).foregroundStyle(.tint)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .allowsHitTesting(open != nil && !busy)
        .task {
            guard key.isNetChat else { return }
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            await AppModel.shared.messenger?.ensureNetAvatar(key)
        }
        .accessibilityIdentifier("net.member")
    }
}

/// Eingeladene („Zurückziehen“) bzw. Gebannte („Entbannen“) unter den Teilnehmern.
struct NetSideRow: View {
    let name: String
    var detail: String?
    let banned: Bool
    var busy = false
    /// nil = nur ansehen.
    var action: (() -> Void)?

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: banned ? "hand.raised.fill" : "envelope")
                .foregroundStyle(banned ? Color.red : Color.secondary)
                .frame(width: 36)
            VStack(alignment: .leading, spacing: 1) {
                Text(name).lineLimit(1)
                if let detail { Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
            Spacer(minLength: 8)
            if busy {
                ProgressView()
            } else if let action {
                Button(banned ? String(localized: "Entbannen") : String(localized: "Zurückziehen"), action: action)
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .accessibilityIdentifier(banned ? "net.unban" : "net.revoke")
            }
        }
    }
}

/// Blatt eines Mitglieds: Kennungen und Info, „Nachricht an …“, Rollen, Entfernen und Bannen (mit Rückfrage).
private struct NetMemberSheet: View {
    @Environment(\.dismiss) private var dismiss
    let target: NetMemberTarget
    let run: (NetMembers.Action, String?) -> Void
    let message: () -> Void
    @State private var ghost: NetGhostInfo?
    @State private var confirm: NetMembers.Action?
    @State private var reason = ""

    var body: some View {
        List {
            Section {
                VStack(spacing: 6) {
                    AvatarView(key: target.key, name: target.name, size: 72)
                    Text(target.name).font(.title3.bold()).multilineTextAlignment(.center)
                    if let role = target.role { Text(role).font(.subheadline).foregroundStyle(.tint) }
                    let ids = NetManageText.identifiers(ghost)
                    if !ids.isEmpty {
                        Text(ids.joined(separator: " · ")).font(.subheadline).foregroundStyle(.secondary).textSelection(.enabled)
                    }
                    if let business = ghost?.business {
                        Text("Unternehmen: \(business)").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    if let about = ghost?.about, !about.isEmpty {
                        Text(about).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
            }
            if target.message {
                Button {
                    dismiss()
                    message()
                } label: { Label("Nachricht an \(target.name)", systemImage: "bubble.left") }
                .accessibilityIdentifier("net.member.message")
            }
            ForEach(target.actions, id: \.self) { a in
                Button(role: a == .ban || (target.community && a == .kick) ? .destructive : nil) {
                    if a.changesRole {
                        dismiss()
                        run(a, nil)
                    } else {
                        reason = ""
                        confirm = a
                    }
                } label: {
                    Label(target.community && a == .kick ? String(localized: "Aus Community entfernen") : NetManageText.label(a),
                          systemImage: NetManageText.icon(a))
                }
                .accessibilityIdentifier("net.member.\(a.rawValue)")
            }
        }
        .presentationDetents([.medium, .large])
        .task { ghost = await AppModel.shared.messenger?.netGhosts([target.key])[target.key] }
        .alert(title, isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { a in
            if target.reason {
                TextField("Grund (optional)", text: $reason)
            }
            Button("Abbrechen", role: .cancel) {}
            Button(a == .ban ? String(localized: "Bannen") : String(localized: "Entfernen"), role: .destructive) {
                let why = reason
                dismiss()
                run(a, why)
            }
        } message: { a in
            if a == .ban {
                Text("Die Person kann der Gruppe nicht wieder beitreten, bis du den Bann aufhebst.")
            } else if target.community {
                Text("\(target.name) wird aus der Community entfernt.")
            }
        }
    }

    private var title: String {
        confirm == .ban ? String(localized: "\(target.name) bannen?") : String(localized: "\(target.name) aus „\(target.group)“ entfernen?")
    }
}

/// Blatt des Mitglieds samt Aktionen und Hinweisen; [close] schließt die Ansicht darunter, bevor der Chat aufgeht (nil = keine).
private struct NetMemberSheets: ViewModifier {
    @Binding var target: NetMemberTarget?
    let close: (() -> Void)?
    @State private var notice: String?

    func body(content: Content) -> some View {
        content
            .sheet(item: $target) { t in
                NetMemberSheet(target: t, run: { a, reason in run(t, a, reason) }, message: { message(t) })
            }
            .netNotice($notice)
    }

    private func run(_ t: NetMemberTarget, _ a: NetMembers.Action, _ reason: String?) {
        Task {
            let nets = NetworksModel.shared
            let text = t.community ? await nets.communityMemberAction(t.chat, member: t.key, name: t.name, a)
                : await nets.memberAction(t.chat, member: t.key, name: t.name, a, reason: reason)
            await show(text)
        }
    }

    private func message(_ t: NetMemberTarget) {
        Task {
            if let chat = await NetworksModel.shared.directChat(with: t.key) {
                NetworksModel.shared.openChat(chat, closing: close)
            } else {
                await show(String(localized: "Chat mit \(t.name) ließ sich nicht öffnen"))
            }
        }
    }

    /// Erst, wenn das Blatt weg ist – vorher ginge die Meldung verloren.
    private func show(_ text: String?) async {
        guard let text else { return }
        try? await Task.sleep(for: .milliseconds(500))
        notice = text
    }
}

extension View {
    func netMemberSheet(_ target: Binding<NetMemberTarget?>, close: (() -> Void)? = nil) -> some View {
        modifier(NetMemberSheets(target: target, close: close))
    }
}

// ---------------------------------------------------------------- Kontakte des Netzes wählen

extension [NetPerson] {
    /// Kontakte nach Name bzw. Nummer („0170 123“ findet „+49 170 1234567“); leer = alle.
    func matching(_ query: String) -> [NetPerson] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !q.isEmpty else { return self }
        var digits = q.filter(\.isNumber)
        while digits.hasPrefix("0") { digits.removeFirst() }
        return filter { p in
            p.name.lowercased().contains(q) || p.identifiers.contains { $0.lowercased().contains(q) }
                || (digits.count >= 3 && p.identifiers.contains { $0.filter(\.isNumber).contains(digits) })
        }
    }
}

/// Kontaktliste eines Netzes zum Auswählen (mehrere).
struct NetPeoplePicker: View {
    let network: String
    let people: [NetPerson]
    let loading: Bool
    let error: String?
    let query: String
    @Binding var selected: [String]
    var disabled = false

    var body: some View {
        if loading && people.isEmpty {
            HStack { ProgressView(); Text("Kontakte werden geladen …").foregroundStyle(.secondary) }
        } else if let error, people.isEmpty {
            Text(error).foregroundStyle(.secondary)
        } else if people.isEmpty {
            Text("Keine weiteren Kontakte bei \(network)").foregroundStyle(.secondary)
        } else {
            ForEach(people.matching(query)) { p in
                let on = selected.contains(p.id)
                Button { if on { selected.removeAll { $0 == p.id } } else { selected.append(p.id) } } label: {
                    HStack(spacing: 12) {
                        AvatarView(key: p.id, name: p.name, size: 40)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(p.name).foregroundStyle(Color.primary).lineLimit(1)
                            Text(p.line ?? NetText.via(network)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        Image(systemName: on ? "checkmark.circle.fill" : "circle").foregroundStyle(on ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(disabled)
                .accessibilityAddTraits(on ? .isSelected : [])
                .accessibilityIdentifier("net.pick")
                .task { await AppModel.shared.messenger?.ensureNetAvatar(p.id) }
            }
        }
    }
}

/// „Mitglieder hinzufügen“ in einer Netz-Gruppe bzw. Community: Kontakte des Netzes, je nach Netz per Telefonnummer oder ID.
/// Jeder Gewählte geht einzeln an die Bridge (WhatsApp fügt hinzu, Matrix lädt ein); wer nicht ging, bleibt gewählt.
struct NetAddMembersView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var nets = NetworksModel.shared
    let chat: String
    @State private var people: [NetPerson] = []
    @State private var options = NetNewChatOptions()
    @State private var loading = true
    @State private var error: String?
    @State private var selected: [String] = []
    @State private var query = ""
    @State private var busy = false
    @State private var askPhone = false
    @State private var askId = false
    @State private var entry = ""
    @State private var notice: String?

    var body: some View {
        let network = nets.networkName(of: chat) ?? NetText.genericNetwork
        NavigationStack {
            List {
                if options.phone || options.id {
                    Section {
                        if options.phone {
                            Button { entry = ""; askPhone = true } label: { Label("Per Telefonnummer hinzufügen", systemImage: "phone") }
                                .accessibilityIdentifier("net.addPhone")
                        }
                        if options.id {
                            Button { entry = ""; askId = true } label: { Label("Per \(network)-ID hinzufügen", systemImage: "at") }
                                .accessibilityIdentifier("net.addId")
                        }
                    }
                    .disabled(busy)
                }
                Section {
                    NetPeoplePicker(network: network, people: people, loading: loading, error: error, query: query, selected: $selected, disabled: busy)
                } header: {
                    Text(selected.isEmpty ? String(localized: "Über \(network)") : String(localized: "\(selected.count) ausgewählt"))
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Name oder Nummer suchen")
            .navigationTitle("Mitglieder hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else {
                        Button("Hinzufügen") { add() }
                            .disabled(selected.isEmpty)
                            .accessibilityIdentifier("net.addConfirm")
                    }
                }
            }
            .task { await load() }
            .alert("Per Telefonnummer hinzufügen", isPresented: $askPhone) {
                TextField("+49 170 1234567", text: $entry).keyboardType(.phonePad)
                Button("Abbrechen", role: .cancel) {}
                Button("Hinzufügen") { add(phone: entry) }
            } message: {
                Text("Telefonnummer im internationalen Format, etwa +49 170 1234567.")
            }
            .alert("Per \(network)-ID hinzufügen", isPresented: $askId) {
                TextField(options.idHint ?? "", text: $entry).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Abbrechen", role: .cancel) {}
                Button("Hinzufügen") { add(id: entry) }
            } message: {
                if let hint = options.idHint {
                    Text("Die Kennung der Person bei \(network), etwa \(hint).")
                } else {
                    Text("Die Kennung der Person bei \(network).")
                }
            }
            .netNotice($notice)
        }
        .interactiveDismissDisabled(busy)
    }

    private func load() async {
        guard let m = AppModel.shared.messenger, let c = nets.chats[chat] else { return }
        options = await m.netNewChatOptions(bridge: c.bridge, network: c.network)
        let result = await m.netMemberCandidates(chat)
        loading = false
        people = result.people
        error = result.error.map { NetText.errorText($0) }
    }

    private func add() {
        let chosen = people.filter { selected.contains($0.id) }
        guard !busy, !chosen.isEmpty else { return }
        busy = true
        Task {
            let failed = await nets.invite(chat, chosen)
            busy = false
            if failed.isEmpty { return dismiss() }
            selected = failed.map(\.person.id)
            notice = failed.first?.text
        }
    }

    /// Mindestens sechs Ziffern bzw. drei Zeichen, wie die App.
    private func add(phone: String) {
        let number = phone.filter { $0.isNumber || $0 == "+" }
        guard number.filter(\.isNumber).count >= 6 else { return invalid() }
        add(identifier: number)
    }

    private func add(id: String) {
        let ident = id.trimmingCharacters(in: .whitespacesAndNewlines)
        guard ident.count >= 3 else { return invalid() }
        add(identifier: ident)
    }

    private func invalid() {
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            notice = NetManageText.reason(.unknownPerson, network: nets.networkName(of: chat) ?? NetText.genericNetwork)
        }
    }

    private func add(identifier: String) {
        guard !busy else { return }
        busy = true
        Task {
            let text = await nets.invite(chat, identifier: identifier)
            busy = false
            if let text { notice = text } else { dismiss() }
        }
    }
}
