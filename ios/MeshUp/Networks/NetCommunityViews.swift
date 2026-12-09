import MeshUpCore
import SwiftUI

/// Communitys aus den Netzen im Reiter „Communitys“ (ui/communities der App, Netz-Zweige): je Community eine Gruppe – Kopf mit
/// Bild, Name und „Community · N Gruppen“, „Ankündigungen“, bis zu drei beigetretene Gruppen, „Alle ansehen“.
struct NetCommunitiesSection: View {
    @State private var nets = NetworksModel.shared

    var body: some View {
        ForEach(nets.communities) { block in
            Section {
                NavigationLink { NetCommunityView(space: block.space.id) } label: { NetCommunityHeader(block: block) }
                    .accessibilityIdentifier("communities.net")
                if let a = block.announcements {
                    NetCommunityChatRow(chat: a, announcement: true)
                }
                ForEach(block.preview) { NetCommunityChatRow(chat: $0, announcement: false) }
                if block.groups.count > block.preview.count {
                    NavigationLink { NetCommunityView(space: block.space.id) } label: {
                        Text("Alle ansehen").foregroundStyle(.tint)
                    }
                }
            }
        }
    }
}

/// Kopf einer Community aus dem Netz: Bild, Name, „Community · N Gruppen“ und das Netz.
private struct NetCommunityHeader: View {
    @State private var nets = NetworksModel.shared
    let block: NetCommunityBlock

    var body: some View {
        let count = block.groups.count + (block.announcements == nil ? 0 : 1)
        let unread = nets.unread(block)
        HStack(spacing: 12) {
            AvatarView(key: block.space.id, name: block.space.title, size: 52)
                .clipShape(RoundedRectangle(cornerRadius: 12))
            VStack(alignment: .leading, spacing: 2) {
                Text(block.space.title).font(.headline).lineLimit(1)
                Text(NetCommunityText.subtitle(groups: count)).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                if let badge = nets.badge(for: block.space.id) {
                    Text(badge).font(.caption2).foregroundStyle(.secondary)
                }
            }
            Spacer()
            if unread > 0 {
                Text("\(unread)")
                    .font(.caption.bold())
                    .foregroundStyle(.white)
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

    var body: some View {
        let summary = app.chats.first { $0.id == chat.id }
        Button { app.pendingChat = chat.id } label: {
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
                    Text(announcement ? String(localized: "Ankündigungen") : chat.title).foregroundStyle(.primary).lineLimit(1)
                    if let last = summary?.last, !last.text.isEmpty {
                        Text(last.text).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    if let last = summary?.last {
                        Text(Date(timeIntervalSince1970: Double(last.receivedAt) / 1000), format: .dateTime.hour().minute())
                            .font(.caption2).foregroundStyle(.secondary)
                    }
                    if let n = summary?.unread, n > 0 {
                        Text("\(n)").font(.caption2.bold()).foregroundStyle(.white)
                            .padding(.horizontal, 6).padding(.vertical, 1)
                            .background(Capsule().fill(.tint))
                    }
                }
            }
        }
        .accessibilityIdentifier(announcement ? "communities.netAnnouncements" : "communities.netGroup")
    }
}

/// Seite einer Community aus dem Netz: Bild, Name, Beschreibung und „Gruppen in dieser Community“ – beigetretene und (über
/// community_groups) die übrigen. Beitreten nur, wo das Netz community_join kann; sonst „am Handy beitreten“.
struct NetCommunityView: View {
    @State private var nets = NetworksModel.shared
    let space: String
    @State private var remote: [NetCommunityGroup]?
    @State private var remoteError: String?
    @State private var canJoin = false
    @State private var joining: String?
    @State private var notice: String?

    var body: some View {
        let block = nets.communities.first { $0.id == space }
        List {
            if let block {
                let network = NetText.networkName(block.space.network, bridge: nets.bridge(block.space.bridge))
                Section {
                    VStack(spacing: 8) {
                        AvatarView(key: block.space.id, name: block.space.title, size: 88)
                            .clipShape(RoundedRectangle(cornerRadius: 20))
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
                Section("Gruppen in dieser Community") {
                    if let a = block.announcements { NetCommunityChatRow(chat: a, announcement: true) }
                    ForEach(block.groups) { NetCommunityChatRow(chat: $0, announcement: false) }
                    ForEach(others(block)) { g in remoteRow(g, network: network) }
                    if remote == nil && remoteError == nil && nets.bridge(block.space.bridge)?.has(NetCommunityRules.feature) == true {
                        HStack { ProgressView(); Text("Gruppen werden geladen …").foregroundStyle(.secondary) }
                    }
                    if let remoteError { Text(remoteError).font(.footnote).foregroundStyle(.secondary) }
                }
                if !block.space.members.isEmpty {
                    Section(String(localized: "\(max(block.space.memberCount, block.space.members.count)) Mitglieder")) {
                        ForEach(block.space.members.prefix(200), id: \.key) { m in
                            HStack {
                                AvatarView(key: m.key, name: m.name, size: 32)
                                Text(m.key == AppModel.shared.myKey ? String(localized: "Du") : (m.name.isEmpty ? String(localized: "Unbekannt") : m.name))
                                Spacer()
                                if Self.isAdmin(m.role) { Text("Admin").font(.caption).foregroundStyle(.secondary) }
                                else if m.role == "moderator" { Text("Moderator").font(.caption).foregroundStyle(.secondary) }
                            }
                        }
                    }
                }
            } else {
                Text("Diese Community gibt es nicht mehr.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle(block?.space.title ?? String(localized: "Community"))
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .alert(notice ?? "", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) {
            Button("OK", role: .cancel) { notice = nil }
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
                AppModel.shared.pendingChat = id
            case .failed(let e):
                notice = NetText.errorText(e)
            }
        }
    }

    static func isAdmin(_ role: String?) -> Bool { ["admin", "owner", "superadmin", "creator"].contains(role?.lowercased() ?? "") }
}

enum NetCommunityText {
    static func subtitle(groups: Int) -> String {
        groups == 1 ? String(localized: "Community · 1 Gruppe") : String(localized: "Community · \(groups) Gruppen")
    }
}
