import MeshUpCore
import SwiftUI

/// Info zu einem Netz-Chat (ui/networks/NetInfoScreen.kt der App): Bild, Name, Netz und Kennungen, Beschreibung, Medien und
/// markierte Nachrichten, Einstellungen des Chats, Community und Gruppeneinstellungen, Teilnehmer mit Verwaltung, Eingeladene und
/// Gebannte, exportieren, leeren, blockieren. Keine Sicherheitsnummer – die Kennzeichnung sagt, was die Bridge sieht.
struct NetChatInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var nets = NetworksModel.shared
    let chat: String
    @State private var options = NetManageOptions()
    @State private var ghosts: [String: NetGhostInfo] = [:]
    @State private var query = ""
    @State private var member: NetMemberTarget?
    @State private var sheet: InfoSheet?
    @State private var confirmBlock = false
    @State private var viewing: ViewedImage?
    @State private var settingBusy = false
    @State private var notice: String?

    private enum InfoSheet: String, Identifiable {
        case export, add
        var id: String { rawValue }
    }

    var body: some View {
        NavigationStack {
            List {
                if let c = nets.chats[chat] ?? nets.open, c.id == chat {
                    let bridge = nets.bridge(c.bridge)
                    let network = NetText.networkName(c.network, bridge: bridge)
                    header(c, network: network)
                    if let text = infoText(c) {
                        Section(infoTitle(c)) { Text(text).textSelection(.enabled) }
                    }
                    ChatInfoContent(chat: chat, title: c.title) { dismiss() }
                    ChatInfoSettings(chat: chat, storyAuthor: c.isDirect ? c.peer : nil)
                    archiveSection(c, network)
                    if let space = community(c) {
                        Section("Community") {
                            NavigationLink { NetCommunityView(space: space.id) { dismiss() } } label: {
                                HStack(spacing: 12) {
                                    AvatarView(key: space.id, name: space.title, size: 32).clipShape(RoundedRectangle(cornerRadius: 8))
                                    Text(space.title).lineLimit(1)
                                }
                            }
                            .accessibilityIdentifier("net.info.community")
                        }
                    }
                    if options.settings { groupSettings(c) }
                    if NetMembers.isGroup(c) || !c.members.isEmpty { members(c) }
                    others(c)
                    security(c, bridge: bridge, network: network)
                    actions(c)
                }
            }
            .navigationTitle((nets.chats[chat] ?? nets.open)?.isDirect == false ? String(localized: "Gruppeninfo") : String(localized: "Kontaktinfo"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task(id: nets.chats[chat]) { await load() }
            .task { await model.messenger?.refreshNetGhost(chat: chat) }
            .sheet(item: $sheet) { content($0) }
            .netMemberSheet($member) { dismiss() }
            .imageViewer($viewing)
            .modifier(NetBlockConfirmation(chat: chat, isPresented: $confirmBlock, notice: $notice))
            .clearChatConfirmation(chat)
        }
    }

    private func load() async {
        guard let c = nets.chats[chat] else { return }
        options = await nets.options(chat)
        let ids = c.members.map(\.key) + (c.invited ?? []).map(\.key) + (c.banned ?? []).map(\.key) + [c.peer].compactMap { $0 }
        ghosts = await model.messenger?.netGhosts(ids) ?? [:]
    }

    @ViewBuilder
    private func content(_ s: InfoSheet) -> some View {
        switch s {
        case .export: ChatExportSheet(chat: chat)
        case .add: NetAddMembersView(chat: chat)
        }
    }

    // ---------------------------------------------------------------- Kopf und Einstellungen

    private func header(_ c: NetChatInfo, network: String) -> some View {
        Section {
            VStack(spacing: 6) {
                let author = StatusModel.shared.author(ofChat: c.id)
                let ring = c.isDirect ? StatusModel.shared.ring(for: author) : .none
                AvatarView(key: c.id, name: c.title, size: 96, ring: ring)
                    .onTapGesture {
                        if ring != .none {
                            ChatJump.after({ dismiss() }) { StatusModel.shared.open(author: author) }
                        } else {
                            viewing = ProfileModel.shared.avatar(c.id).map { ViewedImage(image: $0) }
                        }
                    }
                Text(c.title).font(.title2.bold()).multilineTextAlignment(.center)
                Text(NetText.via(network)).font(.subheadline).foregroundStyle(.secondary)
                let ids = NetManageText.identifiers(c.peer.flatMap { ghosts[$0] })
                if !ids.isEmpty {
                    Text(ids.joined(separator: " · ")).font(.subheadline).foregroundStyle(.secondary).textSelection(.enabled)
                }
                if c.isDirect, let business = c.peer.flatMap({ ghosts[$0]?.business }) {
                    Text("Unternehmen: \(business)").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                if c.isDirect { NetChatSubtitle(chat: c.id) } else {
                    Text("\(memberCount(c)) Teilnehmer").font(.subheadline).foregroundStyle(.secondary)
                }
                if c.kind == "channel" { Text("Kanal – nur lesen").font(.footnote).foregroundStyle(.secondary) }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            // Wie bei MeshUp-Kontakten: Anrufe nur, wo Bridge und Chat sie können.
            ChatInfoButtons(chat: chat, direct: c.isDirect, add: !c.isDirect && options.members.invite ? { sheet = .add } : nil) { dismiss() }
        }
    }

    /// „Info · 3. Mai 2026“ (Datum nur, wenn das Netz es nennt) bzw. „Beschreibung“.
    private func infoTitle(_ c: NetChatInfo) -> String {
        guard c.isDirect else { return String(localized: "Beschreibung") }
        let label = String(localized: "Info")
        guard let at = c.peer.flatMap({ ghosts[$0]?.aboutAt }), at > 0 else { return label }
        return label + " · " + Date(timeIntervalSince1970: Double(at) / 1000).formatted(date: .abbreviated, time: .omitted)
    }

    /// Beschreibung der Gruppe bzw. Info-Text des Kontakts.
    private func infoText(_ c: NetChatInfo) -> String? {
        let text = c.isDirect ? c.peer.flatMap { ghosts[$0]?.about } : c.topic
        return text?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false ? text : nil
    }

    /// Nur im Netz – die Liste hier hat ihr eigenes Archiv.
    private func archiveSection(_ c: NetChatInfo, _ network: String) -> some View {
        Section {
            Toggle(isOn: Binding(get: { c.netArchived ?? false }, set: { on in Task { await nets.setArchived(chat, on) } })) {
                Label("In \(network) archiviert", systemImage: "archivebox")
            }
            .accessibilityIdentifier("net.info.archived")
        }
    }

    private func community(_ c: NetChatInfo) -> NetChatInfo? {
        c.parent.flatMap { nets.chats[$0] }.flatMap { $0.kind == NetCommunityRules.kindSpace ? $0 : nil }
    }

    /// „Nur Admins …“ – die Ankündigungsgruppe einer Community ist immer nur für Admins (die Bridge lehnt es dort ab).
    private func groupSettings(_ c: NetChatInfo) -> some View {
        Section("Gruppeneinstellungen") {
            if !(c.defaultSub && c.parent != nil) {
                setting("Nur Admins dürfen senden", "Mitglieder können lesen, aber nicht schreiben", on: c.announce) { await nets.setGroupSettings(chat, announce: $0) }
                    .accessibilityIdentifier("net.info.announce")
            }
            setting("Nur Admins dürfen die Gruppeninfo ändern", "Name, Beschreibung und Bild", on: c.locked) { await nets.setGroupSettings(chat, locked: $0) }
                .accessibilityIdentifier("net.info.locked")
        }
        .disabled(settingBusy)
    }

    private func setting(_ title: LocalizedStringKey, _ text: LocalizedStringKey, on: Bool, change: @escaping (Bool) async -> String?) -> some View {
        Toggle(isOn: Binding(get: { on }, set: { value in
            settingBusy = true
            Task {
                notice = await change(value)
                settingBusy = false
            }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(text).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    // ---------------------------------------------------------------- Teilnehmer

    private func memberCount(_ c: NetChatInfo) -> Int { max(c.memberCount, c.members.count) }

    private func name(_ m: NetMemberInfo) -> String {
        if m.key == model.myKey { return String(localized: "Du") }
        if !m.name.isEmpty { return m.name }
        return ghosts[m.key]?.name?.nonEmpty ?? String(localized: "Unbekannt")
    }

    /// Admins zuerst, dann nach Namen; ab MemberSearch.minMembers mit Suche (Name, Name im Netz, Kennungen).
    private func sorted(_ c: NetChatInfo) -> [NetMemberInfo] {
        let list = c.members.map { (admin: NetMembers.isAdmin($0.role), name: name($0).lowercased(), member: $0) }
            .sorted { $0.admin != $1.admin ? $0.admin : $0.name < $1.name }
            .map(\.member)
        guard MemberSearch.shows(list.count) else { return list }
        return MemberSearch.filter(list, query: query) { [name($0), $0.name, ghosts[$0.key]?.name] + NetManageText.identifiers(ghosts[$0.key]) }
    }

    @ViewBuilder
    private func members(_ c: NetChatInfo) -> some View {
        let shown = sorted(c)
        let hidden = memberCount(c) - c.members.count
        let running = nets.memberOps[chat] ?? [:]
        if options.members.invite || !c.members.isEmpty {
            Section("Teilnehmer") {
                if options.members.invite {
                    Button { sheet = .add } label: { Label("Mitglieder hinzufügen", systemImage: "person.badge.plus") }
                        .accessibilityIdentifier("net.info.add")
                }
                if MemberSearch.shows(c.members.count) {
                    MemberSearchField(query: $query)
                    if shown.isEmpty { Text("Keine Mitglieder gefunden").font(.subheadline).foregroundStyle(.secondary) }
                }
                ForEach(shown, id: \.key) { m in
                    let mine = m.key == model.myKey
                    let admin = NetMembers.isAdmin(m.role), moderator = NetMembers.isModerator(m.role)
                    let role = moderator ? String(localized: "Moderator") : (admin ? String(localized: "Admin") : nil)
                    NetMemberRow(key: m.key, name: name(m), role: role, busy: running[m.key] != nil, open: mine ? nil : {
                        member = NetMemberTarget(chat: chat, group: c.title, key: m.key, name: name(m), role: role,
                                                 actions: NetMembers.actions(options.members, mine: false, admin: admin, moderator: moderator),
                                                 reason: options.members.reason)
                    })
                }
                if hidden > 0 && query.isEmpty {
                    Text(NetManageText.more(hidden)).font(.subheadline).foregroundStyle(.secondary)
                }
            }
        }
    }

    /// Eingeladene (Matrix, zählen nicht als Mitglieder) und Gebannte.
    @ViewBuilder
    private func others(_ c: NetChatInfo) -> some View {
        let running = nets.memberOps[chat] ?? [:]
        if let invited = c.invited, !invited.isEmpty {
            Section("Eingeladen (\(invited.count))") {
                ForEach(invited, id: \.key) { m in
                    NetSideRow(name: name(m), banned: false, busy: running[m.key] != nil,
                               action: options.members.revoke ? { change(m, .kick, revoke: true) } : nil)
                }
            }
        }
        if let banned = c.banned, !banned.isEmpty {
            Section {
                ForEach(banned, id: \.key) { m in
                    NetSideRow(name: name(m), detail: NetManageText.identifiers(ghosts[m.key]).first, banned: true, busy: running[m.key] != nil,
                               action: options.members.unban ? { change(m, .unban) } : nil)
                }
            } header: {
                Text("Gebannt (\(banned.count))")
            } footer: {
                Text("Gebannte können der Gruppe nicht wieder beitreten, bis der Bann aufgehoben ist.")
            }
        }
    }

    private func change(_ m: NetMemberInfo, _ action: NetMembers.Action, revoke: Bool = false) {
        Task { notice = await nets.memberAction(chat, member: m.key, name: name(m), action, revoke: revoke) }
    }

    // ---------------------------------------------------------------- Verschlüsselung, exportieren, leeren, blockieren

    private func security(_ c: NetChatInfo, bridge: NetBridge?, network: String) -> some View {
        Section {
            Label(NetText.security(network: c.network, networkName: network), systemImage: "lock")
                .font(.footnote)
            Text("Kontakte in anderen Netzen haben keine Sicherheitsnummer und lassen sich nicht über MeshUp bestätigen.")
                .font(.footnote).foregroundStyle(.secondary)
            if let bridge { Text("Über deine Bridge „\(bridge.name)“").font(.footnote).foregroundStyle(.secondary) }
        } header: {
            Text("Verschlüsselt bis zu deiner Bridge")
        }
    }

    private func actions(_ c: NetChatInfo) -> some View {
        Section {
            Button { sheet = .export } label: { Label("Chat exportieren", systemImage: "square.and.arrow.up") }
                .accessibilityIdentifier("net.info.export")
            ClearChatButton(chat: chat)
            if c.isDirect, nets.bridge(c.bridge)?.has("block.v1") == true {
                Button(role: .destructive) {
                    if c.blocked { Task { notice = await nets.setBlocked(chat, false) } } else { confirmBlock = true }
                } label: {
                    Label(c.blocked ? "\(c.title) freigeben" : "\(c.title) blockieren", systemImage: c.blocked ? "hand.raised.slash" : "hand.raised")
                }
                .accessibilityIdentifier("net.info.block")
            }
        }
    }
}

/// Zeile mit Symbol, Titel und Unterzeile (das Symbol steht neben beiden).
struct NetCaptionLabel: View {
    let title: LocalizedStringKey
    let text: String
    let icon: String

    init(_ title: LocalizedStringKey, _ text: String, icon: String) {
        self.title = title
        self.text = text
        self.icon = icon
    }

    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(text).font(.caption).foregroundStyle(.secondary)
            }
        } icon: {
            Image(systemName: icon)
        }
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}
