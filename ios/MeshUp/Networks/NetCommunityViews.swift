import MeshUpCore
import SwiftUI

/// Community aus einem Netz als Karte im Reiter „Communitys“ (ui/communities der App, Netz-Zweige): Kopf mit Bild, Name und
/// „Community · N Gruppen“, „Ankündigungen“, bis zu drei beigetretene Gruppen – beim Suchen die passenden –, „Alle ansehen“.
struct NetCommunityCard: View {
    let block: NetCommunityBlock
    let unread: Int
    let query: String

    var body: some View {
        let groups = CommunityFilter.hits(block, query: query) ?? block.preview
        Section {
            NavigationLink { NetCommunityView(space: block.space.id) } label: { NetCommunityHeader(block: block, unread: unread, query: query) }
                .accessibilityIdentifier("communities.net")
            if let a = block.announcements {
                NetCommunityChatRow(chat: a, announcement: true)
            }
            ForEach(groups) { NetCommunityChatRow(chat: $0, announcement: false, query: query) }
            if block.groups.count > groups.count {
                NavigationLink { NetCommunityView(space: block.space.id) } label: {
                    Text("Alle ansehen").foregroundStyle(.tint)
                }
            }
        }
    }
}

/// Kopf einer Community aus dem Netz: Bild, Name, „Community · N Gruppen“ und das Netz.
private struct NetCommunityHeader: View {
    @State private var nets = NetworksModel.shared
    let block: NetCommunityBlock
    let unread: Int
    let query: String

    var body: some View {
        let count = block.chats.count
        HStack(spacing: 12) {
            AvatarView(key: block.space.id, name: block.space.title, size: 52)
                .clipShape(RoundedRectangle(cornerRadius: 12))
            VStack(alignment: .leading, spacing: 2) {
                Text(FoldHighlight.text(block.space.title, query)).font(.headline).lineLimit(1)
                Text(NetCommunityText.subtitle(groups: count)).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                if let badge = nets.badge(for: block.space.id) {
                    Text(badge).font(.caption2).foregroundStyle(.secondary)
                }
            }
            Spacer()
            if unread > 0 {
                Text("\(unread)")
                    .font(.caption.bold())
                    .foregroundStyle(MeshTheme.onAccent)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(Capsule().fill(.tint))
            }
        }
        .padding(.vertical, 2)
    }
}

/// Eine Gruppe (bzw. die Ankündigungen) einer Community: letzte Nachricht, Zeit, Ungelesene; antippen öffnet den Chat.
private struct NetCommunityChatRow: View {
    @Environment(AppModel.self) private var app
    let chat: NetChatInfo
    let announcement: Bool
    var query = ""
    /// Schließt ein Blatt davor, bevor der Chat aufgeht.
    var close: (() -> Void)?

    var body: some View {
        let summary = app.chats.first { $0.id == chat.id }
        Button { NetworksModel.shared.openChat(chat.id, closing: close) } label: {
            HStack(spacing: 12) {
                if announcement {
                    Image(systemName: "megaphone.fill")
                        .foregroundStyle(.tint)
                        .frame(width: 36, height: 36)
                        .background(RoundedRectangle(cornerRadius: 9).fill(.tint.opacity(0.15)))
                } else {
                    AvatarView(key: chat.id, name: chat.title, size: 36)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(announcement ? AttributedString(String(localized: "Ankündigungen")) : FoldHighlight.text(chat.title, query)).foregroundStyle(Color.primary).lineLimit(1)
                    if let summary, let last = summary.last {
                        Text(ChatText.plain(GroupNoteText.preview(summary, last))).font(.caption).foregroundStyle(Color.secondary).lineLimit(1)
                    }
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    if let last = summary?.last {
                        Text(Date(timeIntervalSince1970: Double(last.receivedAt) / 1000), format: .dateTime.hour().minute())
                            .font(.caption2).foregroundStyle(Color.secondary)
                    }
                    if let n = summary?.unread, n > 0 {
                        Text("\(n)").font(.caption2.bold()).foregroundStyle(MeshTheme.onAccent)
                            .padding(.horizontal, 6).padding(.vertical, 1)
                            .background(Capsule().fill(.tint))
                    }
                }
            }
        }
        .accessibilityIdentifier(announcement ? "communities.netAnnouncements" : "communities.netGroup")
    }
}

/// Seite einer Community aus dem Netz (ui/communities/CommunityScreen.kt der App): Bild, Name, Beschreibung, für Admins verwalten
/// (NetCommunityManageViews.swift), „Mitglieder einladen“, „Gruppen in dieser Community“ – beigetretene und (über
/// community_groups) die übrigen – und die Mitglieder. Beitreten nur, wo das Netz community_join kann; sonst „am Handy beitreten“.
struct NetCommunityView: View {
    @State private var nets = NetworksModel.shared
    let space: String
    /// Schließt das Blatt, in dem die Seite steht (Gruppeninfo), bevor ein Chat aufgeht.
    var close: (() -> Void)?
    @State private var options = NetManageOptions()
    @State private var remote: [NetCommunityGroup]?
    @State private var remoteError: String?
    @State private var canJoin = false
    @State private var joining: String?
    @State private var notice: String?
    @State private var sheet: CommunitySheet?
    @State private var member: NetMemberTarget?
    @State private var removing: NetChatInfo?
    @State private var viewing: ViewedImage?

    private enum CommunitySheet: String, Identifiable {
        case edit, addGroups, addMembers, link
        var id: String { rawValue }
    }

    var body: some View {
        let block = nets.communities.first { $0.id == space }
        List {
            if let block {
                let network = NetText.networkName(block.space.network, bridge: nets.bridge(block.space.bridge))
                Section {
                    VStack(spacing: 8) {
                        AvatarView(key: block.space.id, name: block.space.title, size: 88)
                            .clipShape(RoundedRectangle(cornerRadius: 20))
                            .onTapGesture { viewing = ProfileModel.shared.avatar(space).map { ViewedImage(image: $0) } }
                        Text(block.space.title).font(.title2.bold()).multilineTextAlignment(.center)
                        Text(NetCommunityText.subtitle(groups: block.groups.count + (block.announcements == nil ? 0 : 1)))
                            .font(.subheadline).foregroundStyle(.secondary)
                        Text(NetText.via(network)).font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                if let topic = block.space.topic, !topic.isEmpty {
                    Section("Beschreibung") { Text(topic).textSelection(.enabled) }
                }
                manageSection(block.space)
                inviteSection(network: network)
                Section("Gruppen in dieser Community") {
                    if let a = block.announcements { NetCommunityChatRow(chat: a, announcement: true, close: close) }
                    ForEach(block.groups) { g in groupRow(g) }
                    ForEach(others(block)) { g in remoteRow(g, network: network) }
                    if remote == nil && remoteError == nil && nets.bridge(block.space.bridge)?.has(NetCommunityRules.feature) == true {
                        HStack { ProgressView(); Text("Gruppen werden geladen …").foregroundStyle(.secondary) }
                    }
                    if let remoteError { Text(remoteError).font(.footnote).foregroundStyle(.secondary) }
                }
                NetCommunityMembersSection(space: block.space, options: options, target: $member, close: close)
            } else {
                Text("Diese Community gibt es nicht mehr.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle(block?.space.title ?? String(localized: "Community"))
        .navigationBarTitleDisplayMode(.inline)
        .task(id: block?.groups.count) { await load() }
        .task(id: block?.space) { options = await nets.options(space) }
        .sheet(item: $sheet) { s in
            if let c = block?.space {
                switch s {
                case .edit: NetCommunityEditView(space: c)
                case .addGroups: NetCommunityAddGroupsView(space: c, options: options)
                case .addMembers: NetAddMembersView(chat: space)
                case .link: NetCommunityLinkView(space: c)
                }
            }
        }
        .netMemberSheet($member, close: close)
        .imageViewer($viewing)
        .alert(String(localized: "„\(removing?.title ?? "")“ aus „\(block?.space.title ?? "")“ entfernen?"), isPresented: Binding(
            get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { g in
            Button("Abbrechen", role: .cancel) {}
            Button("Entfernen", role: .destructive) { Task { notice = await nets.setLinked(space: space, group: g, false) } }
        } message: { _ in
            Text("Die Gruppe bleibt bestehen, gehört aber nicht mehr zur Community. Ihre Mitglieder bleiben in der Gruppe.")
        }
        .netNotice($notice)
    }

    /// Für Admins: „Gruppen hinzufügen“ und „Community bearbeiten“ – nur, was Bridge und Netz können.
    @ViewBuilder
    private func manageSection(_ c: NetChatInfo) -> some View {
        if c.selfAdmin {
            if nets.bridge(c.bridge)?.has(NetCommunityRules.feature) != true {
                Section { Text("Deine Bridge kann Communitys noch nicht verwalten.").font(.footnote).foregroundStyle(.secondary) }
            } else if options.createGroup || options.link || options.info {
                Section {
                    if options.createGroup || options.link {
                        Button { sheet = .addGroups } label: { Label("Gruppen hinzufügen", systemImage: "person.3") }
                            .accessibilityIdentifier("netCommunity.addGroups")
                    }
                    if options.info {
                        Button { sheet = .edit } label: { Label("Community bearbeiten", systemImage: "pencil") }
                            .accessibilityIdentifier("netCommunity.edit")
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func inviteSection(network: String) -> some View {
        if options.invite || options.inviteLink {
            Section("Mitglieder einladen") {
                if options.invite {
                    row("Kontakte hinzufügen", String(localized: "Aus deinen Kontakten bei \(network)"), icon: "person.badge.plus") { sheet = .addMembers }
                        .accessibilityIdentifier("netCommunity.invite")
                }
                if options.inviteLink {
                    row("Einladungslink", String(localized: "Link oder QR-Code teilen"), icon: "link") { sheet = .link }
                        .accessibilityIdentifier("netCommunity.link")
                }
            }
        }
    }

    private func row(_ title: LocalizedStringKey, _ text: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { NetCaptionLabel(title, text, icon: icon) }
    }

    /// Beigetretene Gruppe; als Admin mit „Aus der Community entfernen“ (Menü bzw. lange drücken).
    @ViewBuilder
    private func groupRow(_ g: NetChatInfo) -> some View {
        if options.unlink {
            HStack {
                NetCommunityChatRow(chat: g, announcement: false, close: close)
                Menu {
                    Button(role: .destructive) { removing = g } label: { Label("Aus der Community entfernen", systemImage: "minus.circle") }
                } label: { Image(systemName: "ellipsis.circle") }
                    .accessibilityLabel("Aktionen für \(g.title)")
                    .accessibilityIdentifier("netCommunity.groupMenu")
            }
            .buttonStyle(.borderless)
        } else {
            NetCommunityChatRow(chat: g, announcement: false, close: close)
        }
    }

    /// Gruppen, die nur die Bridge kennt (nicht beigetreten bzw. noch nicht übertragen) – Ankündigungen zuerst, sonst nach Namen.
    private func others(_ block: NetCommunityBlock) -> [NetCommunityGroup] {
        let known = Set(([block.announcements].compactMap { $0 } + block.groups).map(\.id))
        return (remote ?? []).filter { $0.chat == nil || !known.contains($0.chat!) }
            .sorted { $0.defaultSub != $1.defaultSub ? $0.defaultSub : $0.name.lowercased() < $1.name.lowercased() }
    }

    private func remoteRow(_ g: NetCommunityGroup, network: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: g.defaultSub ? "megaphone" : "person.3")
                .foregroundStyle(.secondary)
                .frame(width: 36, height: 36)
                .background(RoundedRectangle(cornerRadius: 9).fill(Color(.tertiarySystemFill)))
            VStack(alignment: .leading, spacing: 2) {
                Text(g.name.isEmpty ? String(localized: "Gruppe ohne Namen") : g.name).lineLimit(1)
                if g.joined {
                    Text("Beigetreten – wird übertragen").font(.caption).foregroundStyle(.secondary)
                } else if !canJoin {
                    Text("Am Handy in \(network) beitreten").font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            if !g.joined && canJoin {
                Button(joining == g.id ? String(localized: "Trete bei …") : String(localized: "Beitreten")) { join(g) }
                    .buttonStyle(.bordered)
                    .disabled(joining != nil)
            }
        }
    }

    private func load() async {
        guard let m = AppModel.shared.messenger else { return }
        canJoin = await m.netCanJoinCommunityGroups(space: space)
        let result = await m.netCommunityGroups(space: space)
        if let e = result.error {
            if e.code != "unsupported" { remoteError = NetText.errorText(e) }
            remote = []
        } else {
            remote = result.items
        }
    }

    private func join(_ g: NetCommunityGroup) {
        guard joining == nil, let m = AppModel.shared.messenger else { return }
        joining = g.id
        Task {
            let result = await m.joinNetCommunityGroup(space: space, group: g.id)
            joining = nil
            switch result {
            case .chat(let id):
                await AppModel.shared.refresh()
                nets.openChat(id, closing: close)
            case .failed(let e):
                notice = NetText.errorText(e)
            }
        }
    }
}

enum NetCommunityText {
    static func subtitle(groups: Int) -> String {
        groups == 1 ? String(localized: "Community · 1 Gruppe") : String(localized: "Community · \(groups) Gruppen")
    }
}
