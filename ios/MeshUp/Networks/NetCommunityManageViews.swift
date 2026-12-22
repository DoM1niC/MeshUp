import MeshUpCore
import SwiftUI

// Communitys der Netze verwalten (ui/communities der App: CommunityEditScreens.kt, CommunityMembersUi.kt, CommunityInvitesUi.kt):
// bearbeiten, Gruppen anlegen und hinzufügen, Mitglieder, Einladungslink, eingehende Einladungen. Befehle: NetManage.swift.

/// Name mit der Grenze des Netzes (WhatsApp 25 Zeichen, sonst 100) und Zähler.
struct NetNameField: View {
    let title: LocalizedStringKey
    let network: String
    @Binding var name: String

    var body: some View {
        HStack {
            TextField(title, text: Binding(get: { name }, set: { name = NetCommunityRules.limitName($0, network: network) }))
            Text("\(name.unicodeScalars.count)/\(NetCommunityRules.maxName(network))")
                .font(.caption2).foregroundStyle(.secondary).monospacedDigit()
        }
    }
}

/// „Netz“ unter „Neue Community“: MeshUp oder ein verbundenes Netz, das Communitys kann; ohne eins nichts.
struct NetCommunityTargetPicker: View {
    @State private var nets = NetworksModel.shared
    @Binding var target: NetCommunityTarget?

    var body: some View {
        if !nets.communityTargets.isEmpty {
            Section {
                Picker("Netz", selection: $target) {
                    Text("MeshUp").tag(NetCommunityTarget?.none)
                    ForEach(nets.communityTargets) { t in
                        Text([t.name, t.account].compactMap { $0 }.joined(separator: " · ")).tag(Optional(t))
                    }
                }
                .accessibilityIdentifier("community.network")
            }
        }
    }
}

/// „Community bearbeiten“: Bild (gleich), Name und Beschreibung (mit „Speichern“).
struct NetCommunityEditView: View {
    @Environment(\.dismiss) private var dismiss
    let space: NetChatInfo
    @State private var name = ""
    @State private var description = ""
    @State private var loaded = false
    @State private var busy = false
    @State private var notice: String?

    var body: some View {
        let hasPicture = ProfileModel.shared.avatar(space.id) != nil
        NavigationStack {
            Form {
                Section {
                    VStack(spacing: 10) {
                        AvatarView(key: space.id, name: space.title, size: 88).clipShape(RoundedRectangle(cornerRadius: 20))
                        HStack {
                            CroppedPhotoPicker(aspect: 1, title: String(localized: "Bild zuschneiden"), circle: false) { picture($0) } label: { Text("Bild ändern") }
                                .accessibilityIdentifier("netCommunity.picture")
                            if hasPicture { Button("Bild entfernen", role: .destructive) { picture(nil) } }
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    NetNameField(title: "Name der Community", network: space.network, name: $name)
                        .accessibilityIdentifier("netCommunity.name")
                    TextField("Beschreibung", text: Binding(get: { description }, set: { description = String($0.prefix(NetCommunityRules.maxTopic)) }),
                              prompt: Text("Worum geht es in dieser Community?"), axis: .vertical)
                        .lineLimit(3...8)
                        .accessibilityIdentifier("netCommunity.description")
                }
            }
            .disabled(busy)
            .navigationTitle("Community bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else {
                        Button("Speichern") { save() }
                            .disabled(NetCommunityRules.cleanName(name, network: space.network) == nil)
                            .accessibilityIdentifier("netCommunity.save")
                    }
                }
            }
            .netNotice($notice)
            .onAppear {
                guard !loaded else { return }
                loaded = true
                name = space.title
                description = space.topic ?? ""
            }
        }
        .interactiveDismissDisabled(busy)
    }

    private func save() {
        let newName = name == space.title ? nil : name
        let newText = description == (space.topic ?? "") ? nil : description
        guard newName != nil || newText != nil else { return dismiss() }
        busy = true
        Task {
            let text = await NetworksModel.shared.setInfo(space.id, name: newName, description: newText)
            busy = false
            if let text { notice = text } else { dismiss() }
        }
    }

    private func picture(_ image: UIImage?) {
        busy = true
        Task {
            notice = await NetworksModel.shared.setPicture(space.id, image)
            busy = false
        }
    }
}

/// „Gruppen hinzufügen“: neue Gruppe in der Community bzw. eine eigene, in der ich Admin bin und die noch zu keiner gehört.
struct NetCommunityAddGroupsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var nets = NetworksModel.shared
    let space: NetChatInfo
    let options: NetManageOptions
    @State private var groups: [NetChatInfo] = []
    @State private var confirm: NetChatInfo?
    @State private var busy: String?
    @State private var notice: String?

    var body: some View {
        let network = NetText.networkName(space.network, bridge: nets.bridge(space.bridge))
        NavigationStack {
            List {
                if options.createGroup {
                    Section {
                        NavigationLink { NetCommunityNewGroupView(space: space) { dismiss() } } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Label("Neue Gruppe erstellen", systemImage: "person.3")
                                Text("In dieser Community").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        .accessibilityIdentifier("netCommunity.newGroup")
                    }
                }
                if options.link {
                    Section {
                        if groups.isEmpty { Text("Keine Gruppen zum Hinzufügen").foregroundStyle(.secondary) }
                        ForEach(groups) { g in
                            Button { confirm = g } label: {
                                HStack(spacing: 12) {
                                    AvatarView(key: g.id, name: g.title, size: 36)
                                    Text(g.title.isEmpty ? String(localized: "Gruppe") : g.title).foregroundStyle(.primary).lineLimit(1)
                                    Spacer()
                                    if busy == g.id { ProgressView() } else { Image(systemName: "plus") }
                                }
                            }
                            .disabled(busy != nil)
                            .accessibilityIdentifier("netCommunity.linkGroup")
                        }
                    } header: {
                        Text("Vorhandene Gruppe hinzufügen")
                    } footer: {
                        Text("Gruppen bei \(network), in denen du Admin bist und die noch zu keiner Community gehören.")
                    }
                }
            }
            .navigationTitle("Gruppen hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() }.disabled(busy != nil) } }
            .task(id: nets.chats.count) { await load() }
            .alert(String(localized: "„\(confirm?.title ?? "")“ zu „\(space.title)“ hinzufügen?"), isPresented: Binding(
                get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { g in
                Button("Abbrechen", role: .cancel) {}
                Button("Hinzufügen") { link(g) }
            } message: { _ in
                Text("Alle Mitglieder der Gruppe sehen dann die Community und ihre Ankündigungen.")
            }
            .netNotice($notice)
        }
        .interactiveDismissDisabled(busy != nil)
    }

    private func load() async { groups = await AppModel.shared.messenger?.netLinkableGroups(space: space.id) ?? [] }

    private func link(_ g: NetChatInfo) {
        busy = g.id
        Task {
            notice = await nets.setLinked(space: space.id, group: g, true)
            busy = nil
            await load()
        }
    }
}

/// „Neue Gruppe“ in der Community: Name und mindestens ein Kontakt des Netzes (WhatsApp legt keine leere Gruppe an).
struct NetCommunityNewGroupView: View {
    @State private var nets = NetworksModel.shared
    let space: NetChatInfo
    let done: () -> Void
    @State private var name = ""
    @State private var query = ""
    @State private var people: [NetPerson] = []
    @State private var loading = true
    @State private var error: String?
    @State private var selected: [String] = []
    @State private var busy = false
    @State private var notice: String?

    var body: some View {
        let network = NetText.networkName(space.network, bridge: nets.bridge(space.bridge))
        Form {
            Section {
                NetNameField(title: "Name der Gruppe", network: space.network, name: $name)
                    .accessibilityIdentifier("netCommunity.groupName")
            } footer: {
                Text("In „\(space.title)“")
            }
            Section {
                NetPeoplePicker(network: network, people: people, loading: loading, error: error, query: query, selected: $selected, disabled: busy)
            } header: {
                Text(selected.isEmpty ? String(localized: "Mitglieder aus \(network)") : String(localized: "\(selected.count) ausgewählt"))
            }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Name oder Nummer suchen")
        .navigationTitle("Neue Gruppe")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(busy)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                if busy { ProgressView() } else {
                    Button("Gruppe erstellen") { create() }
                        .disabled(NetCommunityRules.cleanName(name, network: space.network) == nil || selected.isEmpty)
                        .accessibilityIdentifier("netCommunity.createGroup")
                }
            }
        }
        .task {
            guard let r = await AppModel.shared.messenger?.netContacts(bridge: space.bridge, network: space.network) else { return }
            loading = false
            people = r.items
            error = r.error.map { NetText.errorText($0) }
        }
        .netNotice($notice)
    }

    private func create() {
        busy = true
        Task {
            let r = await nets.createGroup(space: space.id, name: name, participants: people.filter { selected.contains($0.id) })
            busy = false
            if let text = r.error { notice = text } else { done() }
        }
    }
}

// ---------------------------------------------------------------- Mitglieder

/// Mitglieder einer Community mit Namen und Rollen (ich, Admins, Moderatoren, nach Namen; Eingeladene zuletzt).
@MainActor
private enum NetCommunityPeople {
    static func list(_ space: NetChatInfo, ghosts: [String: NetGhostInfo]) -> [NetCommunityMembers.Member] {
        let me = AppModel.shared.myKey
        return NetCommunityMembers.list(space, me: me) { m in
            if m.key == me { return String(localized: "Du") }
            if let name = ghosts[m.key]?.name, !name.isEmpty { return name }
            return m.name.isEmpty ? String(localized: "Die Person") : m.name
        }
    }

    static func ghosts(_ space: NetChatInfo) async -> [String: NetGhostInfo] {
        await AppModel.shared.messenger?.netGhosts(space.members.map(\.key) + (space.invited ?? []).map(\.key)) ?? [:]
    }

    static func role(_ m: NetCommunityMembers.Member) -> String? {
        switch m.role {
        case .admin: String(localized: "Admin")
        case .moderator: String(localized: "Moderator")
        case .member: nil
        }
    }

    static func target(_ m: NetCommunityMembers.Member, space: NetChatInfo, options: NetManageOptions) -> NetMemberTarget {
        var actions = NetCommunityMembers.roleActions(m, admin: space.selfAdmin, netCan: options.admins, moderators: options.moderators)
        if options.remove && !m.invited { actions.append(.kick) }
        return NetMemberTarget(chat: space.id, group: space.title, key: m.key, name: m.name, role: role(m), actions: actions, message: !m.invited, community: true)
    }
}

private struct NetCommunityMemberRow: View {
    let member: NetCommunityMembers.Member
    let space: NetChatInfo
    let options: NetManageOptions
    @Binding var target: NetMemberTarget?

    var body: some View {
        NetMemberRow(key: member.key, name: member.name, detail: member.invited ? String(localized: "Eingeladen") : nil, role: NetCommunityPeople.role(member),
                     busy: NetworksModel.shared.memberOps[space.id]?[member.key] != nil,
                     open: member.mine ? nil : { target = NetCommunityPeople.target(member, space: space, options: options) })
    }
}

/// Die ersten Mitglieder auf der Seite der Community, der Rest unter „Alle ansehen“.
struct NetCommunityMembersSection: View {
    let space: NetChatInfo
    let options: NetManageOptions
    @Binding var target: NetMemberTarget?
    var close: (() -> Void)?
    @State private var ghosts: [String: NetGhostInfo] = [:]

    var body: some View {
        let list = NetCommunityPeople.list(space, ghosts: ghosts)
        let count = NetCommunityMembers.count(reported: space.memberCount, list: list)
        Section {
            if list.isEmpty { Text("Noch keine Mitglieder bekannt").foregroundStyle(.secondary) }
            ForEach(list.prefix(NetCommunityMembers.preview)) { m in
                NetCommunityMemberRow(member: m, space: space, options: options, target: $target)
            }
            if NetCommunityMembers.hasMore(list, count: count) {
                NavigationLink { NetCommunityMembersView(space: space.id, options: options, close: close) } label: {
                    Text("Alle ansehen").foregroundStyle(.tint)
                }
                .accessibilityIdentifier("netCommunity.allMembers")
            }
        } header: {
            Text(count > 0 ? CommunityText.members(count) : String(localized: "Mitglieder"))
        }
        .task(id: space.members.count + (space.invited?.count ?? 0)) { ghosts = await NetCommunityPeople.ghosts(space) }
    }
}

/// Alle Mitglieder der Community mit Suche.
struct NetCommunityMembersView: View {
    @State private var nets = NetworksModel.shared
    let space: String
    let options: NetManageOptions
    var close: (() -> Void)?
    @State private var ghosts: [String: NetGhostInfo] = [:]
    @State private var query = ""
    @State private var target: NetMemberTarget?

    var body: some View {
        List {
            if let c = nets.chats[space] {
                let bridge = nets.bridge(c.bridge)
                let list = NetCommunityPeople.list(c, ghosts: ghosts)
                let count = NetCommunityMembers.count(reported: c.memberCount, list: list)
                let shown = NetCommunityMembers.search(list, query)
                Section {
                    MemberSearchField(query: $query)
                    if shown.isEmpty {
                        Text(list.isEmpty ? String(localized: "Noch keine Mitglieder bekannt") : String(localized: "Keine Mitglieder gefunden"))
                            .foregroundStyle(.secondary)
                    }
                    ForEach(shown) { m in NetCommunityMemberRow(member: m, space: c, options: options, target: $target) }
                    let hidden = count - list.filter { !$0.invited }.count
                    if hidden > 0 && query.isEmpty {
                        Text(NetManageText.more(hidden)).font(.subheadline).foregroundStyle(.secondary)
                    }
                } header: {
                    Text(CommunityText.members(count))
                } footer: {
                    if !NetCommunityRules.membersSupported(features: bridge?.features ?? [], networkCaps: bridge?.network(c.network)?.caps) {
                        Text("\(NetText.networkName(c.network, bridge: bridge)) nennt hier nur einen Teil der Mitglieder – die Bridge braucht ein Update.")
                    }
                }
                .task(id: c.members.count + (c.invited?.count ?? 0)) { ghosts = await NetCommunityPeople.ghosts(c) }
            }
        }
        .navigationTitle("Mitglieder")
        .navigationBarTitleDisplayMode(.inline)
        .netMemberSheet($target, close: close)
    }
}

// ---------------------------------------------------------------- Einladungslink

/// „Einladungslink“: QR-Code, kopieren, teilen; zurücksetzen nur, wo das Netz es kann (WhatsApp).
struct NetCommunityLinkView: View {
    @Environment(\.dismiss) private var dismiss
    let space: NetChatInfo
    @State private var link: NetInviteLink?
    @State private var busy = false
    @State private var copied = false
    @State private var notice: String?
    @State private var failed = false

    var body: some View {
        NavigationStack {
            Form {
                if let link {
                    Section {
                        QRCodeView(text: link.link)
                            .accessibilityLabel("QR-Code des Einladungslinks")
                            .frame(width: 220, height: 220)
                            .padding(12)
                            .background(.white, in: RoundedRectangle(cornerRadius: 16))
                            .frame(maxWidth: .infinity)
                            .listRowBackground(Color.clear)
                    }
                }
                Section {
                    if let link {
                        Text(link.link).font(.footnote).textSelection(.enabled).accessibilityIdentifier("netCommunity.linkText")
                        Button {
                            UIPasteboard.general.string = link.link
                            copied = true
                        } label: {
                            Label(copied ? "Einladungslink kopiert" : "Kopieren", systemImage: copied ? "checkmark" : "doc.on.doc")
                        }
                        if let url = URL(string: link.link) {
                            ShareLink(item: url) { Label("Teilen", systemImage: "square.and.arrow.up") }
                        }
                        if link.resettable {
                            Button(role: .destructive) { load(reset: true) } label: { Label("Zurücksetzen", systemImage: "arrow.counterclockwise") }
                                .disabled(busy)
                        }
                    } else if !failed {
                        ProgressView().frame(maxWidth: .infinity)
                    }
                } footer: {
                    if let link {
                        Text(link.inviteOnly ? String(localized: "Über diesen Link kommt nur hinein, wer eingeladen wurde.")
                            : String(localized: "Wer den Link öffnet, kann der Community beitreten."))
                    }
                }
            }
            .navigationTitle("Einladungslink")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task { load() }
            .alert(notice ?? "", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) {
                Button("OK", role: .cancel) { if failed { dismiss() } }
            }
        }
    }

    private func load(reset: Bool = false) {
        guard !busy else { return }
        busy = true
        Task {
            let r = await NetworksModel.shared.inviteLink(space.id, reset: reset)
            busy = false
            if let new = r.link {
                link = new
                copied = false
                if reset { notice = String(localized: "Neuer Link erstellt — der alte gilt nicht mehr") }
            } else {
                failed = link == nil
                notice = r.error
            }
        }
    }
}

// ---------------------------------------------------------------- Einladungen in Communitys

/// Oben im Reiter „Communitys“: Einladungen in Communitys der Netze – annehmen bzw. ablehnen; angenommen wartet die Karte,
/// bis die Community da ist.
struct NetSpaceInvitesSection: View {
    @State private var nets = NetworksModel.shared

    var body: some View {
        if !nets.spaceInvites.isEmpty {
            Section("Einladungen") {
                ForEach(nets.spaceInvites) { NetSpaceInviteCard(invite: $0) }
            }
        }
    }
}

private struct NetSpaceInviteCard: View {
    let invite: NetSpaceInvite
    @State private var busy = false
    private var nets: NetworksModel { .shared }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            let name = invite.name.isEmpty ? String(localized: "Community") : invite.name
            AvatarView(key: invite.id, name: name, size: 48).clipShape(RoundedRectangle(cornerRadius: 12))
            VStack(alignment: .leading, spacing: 4) {
                Text("Einladung zu \(name)").font(.headline)
                if let from = invite.inviterName, !from.isEmpty { Text("von \(from)").font(.subheadline).foregroundStyle(.secondary) }
                if let topic = invite.topic, !topic.isEmpty { Text(topic).font(.footnote).lineLimit(3) }
                if invite.members > 0 { Text(CommunityText.members(invite.members)).font(.footnote).foregroundStyle(.secondary) }
                Text(NetText.via(NetText.networkName(invite.network, bridge: nets.bridge(invite.bridge)))).font(.caption).foregroundStyle(.secondary)
                if invite.accepted {
                    HStack { ProgressView(); Text("Wird beigetreten …").font(.footnote).foregroundStyle(.secondary) }
                } else {
                    HStack {
                        Button("Ablehnen") { answer(false) }
                            .buttonStyle(.bordered)
                            .accessibilityIdentifier("netInvite.decline")
                        Button("Annehmen") { answer(true) }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("netInvite.accept")
                        if busy { ProgressView() }
                    }
                    .controlSize(.small)
                    .disabled(busy)
                    .padding(.top, 2)
                }
            }
        }
        .padding(.vertical, 4)
    }

    private func answer(_ accept: Bool) {
        busy = true
        Task {
            let text = await nets.answer(invite, accept: accept)
            busy = false
            CommunityModel.shared.notice = text ?? (accept ? nil : String(localized: "Einladung abgelehnt"))
        }
    }
}
