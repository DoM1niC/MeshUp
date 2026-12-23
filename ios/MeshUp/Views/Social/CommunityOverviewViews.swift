import MeshUpCore
import SwiftUI

// Übersicht im Reiter „Communitys“ (CommunitiesTab der App): je Community eine Karte (Kopf „Community · 3 Gruppen“,
// Ankündigungen, bis zu drei Gruppen, „Alle ansehen“), darüber Suche und die Chips „Alle“/„Ungelesen“, darunter beim Suchen
// die „Nachrichten in Communitys“. Sortierung, Filter und Suche (gefaltet: „sud“ findet „Süd“) stehen im Kern
// (Community/CommunityFilter.swift).

extension CommunityModel {
    /// Karten der Übersicht aus den Communitys und den Chats; gesperrte Chats bleiben draußen.
    func overview(_ chats: [ChatSummary]) -> [CommunityBlock] {
        let account = AccountModel.shared
        let hidden = Set(chats.map(\.id).filter(account.isLocked))
        return CommunityFilter.overview(communities, chats: chats, hidden: hidden)
    }

    /// Dieselbe Übersicht samt den Communitys der Netze.
    func entries(_ chats: [ChatSummary]) -> [CommunityEntry] {
        let nets = NetworksModel.shared
        return CommunityFilter.merge(overview(chats), nets.communities.map { ($0, nets.unread($0)) })
    }

    /// Nachrichten mit [query] in den Chats [chats] (Ankündigungen und Gruppen der gezeigten Communitys), neueste zuerst.
    func searchMessages(_ query: String, in chats: Set<String>) async -> [ChatMessage] {
        guard CommunityFilter.searchesMessages(query), !chats.isEmpty, let m = AppModel.shared.messenger else { return [] }
        let account = AccountModel.shared
        return await m.searchCommunityMessages(query.trimmingCharacters(in: .whitespacesAndNewlines), in: chats)
            .filter { !account.isLocked($0.chat) || account.chatsUnlocked }
    }
}

/// Treffer der Suche im Text hervorheben – gefaltet gesucht (TextFold), markiert wird die Stelle im Originaltext.
enum FoldHighlight {
    @MainActor
    static func text(_ text: String, _ query: String) -> AttributedString {
        var out = AttributedString(text)
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return out }
        for match in TextFold.findAll(text, q) {
            guard let range = TextFold.range(of: match, in: text), let r = Range<AttributedString.Index>(range, in: out) else { continue }
            out[r].foregroundColor = MeshTheme.accent
            out[r].inlinePresentationIntent = .stronglyEmphasized
        }
        return out
    }
}

/// Inhalt der Liste im Reiter: Chips, Einladungen, Karten, „Keine Communitys gefunden“ und die Nachrichten-Treffer.
struct CommunityOverviewSections: View {
    let blocks: [CommunityEntry]
    let invites: [CommunityInviteInfo]
    let query: String
    @Binding var filterKey: String
    let messageHits: [ChatMessage]
    /// „Filter zurücksetzen“: Suche leeren und „Alle“.
    let reset: () -> Void

    var body: some View {
        let sources = CommunityFilter.sources(blocks, label: CommunityFilterChips.network)
        let active = CommunityFilter.active(filterKey, sources: sources)
        let shown = CommunityFilter.apply(blocks, key: active, query: query)
        let searching = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        if blocks.count > 1 {
            Section {
                CommunityFilterChips(blocks: blocks, sources: sources, active: active) { filterKey = $0 }
            }
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
            .listSectionSpacing(.compact)
        }
        if !invites.isEmpty && !searching {
            Section("Einladungen") {
                ForEach(invites) { CommunityInviteCard(invite: $0) }
            }
        }
        // Einladungen in Communitys der Netze (Networks/NetCommunityManageViews.swift).
        if !searching { NetSpaceInvitesSection() }
        ForEach(shown) { entry in
            switch entry {
            case .mesh(let block): CommunityCard(block: block, query: query)
            case .net(let block, let unread): NetCommunityCard(block: block, unread: unread, query: query)
            }
        }
        if !blocks.isEmpty && shown.isEmpty {
            Section {
                VStack(spacing: 8) {
                    Text("Keine Communitys gefunden")
                        .font(.subheadline)
                        .foregroundStyle(Color.secondary)
                    if searching || active != CommunityFilter.all {
                        Button("Filter zurücksetzen", action: reset)
                            .accessibilityIdentifier("communities.reset")
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .listRowBackground(Color.clear)
            }
        }
        if !messageHits.isEmpty {
            Section("Nachrichten in Communitys") {
                ForEach(messageHits) { CommunityMessageHitRow(message: $0, query: query) }
            }
        }
    }
}

/// „Alle“, „Ungelesen“ und – aus mehr als einer Quelle – „MeshUp“ und je Netz einer, mit der Zahl der Communitys mit Ungelesenem; erneut
/// antippen geht zurück zu „Alle“.
struct CommunityFilterChips: View {
    let blocks: [CommunityEntry]
    let sources: [String]
    let active: String
    let choose: (String) -> Void

    var body: some View {
        let unread = CommunityFilter.unreadBySource(blocks)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip(String(localized: "Alle"), key: CommunityFilter.all)
                chip(String(localized: "Ungelesen"), key: CommunityFilter.unread, count: CommunityFilter.unreadCount(blocks))
                ForEach(sources, id: \.self) { key in
                    let network = CommunityFilter.network(of: key)
                    chip(network.map(Self.network) ?? "MeshUp", key: key, count: unread[key] ?? 0, icon: network == nil ? "person.3.fill" : "point.3.connected.trianglepath.dotted")
                }
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 4)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Communitys filtern")
    }

    /// Name eines Netzes, wie ihn seine Bridge nennt.
    static func network(_ id: String) -> String {
        let nets = NetworksModel.shared
        return NetText.networkName(id, bridge: nets.communities.first { $0.space.network == id }.flatMap { nets.bridge($0.space.bridge) })
    }

    private func chip(_ label: String, key: String, count: Int = 0, icon: String? = nil) -> some View {
        let selected = active == key
        return Button { choose(selected ? CommunityFilter.all : key) } label: {
            FilterChipLabel(title: Text(label), selected: selected, count: count, icon: icon)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("communities.filter." + key)
    }
}

/// Eine Community als Karte: Kopf (öffnet die Seite), Ankündigungen, bis zu drei Gruppen – beim Suchen die passenden, auch
/// nicht beigetretene –, „Alle ansehen“. Antippen eines Chats öffnet ihn im Reiter „Chats“.
struct CommunityCard: View {
    let block: CommunityBlock
    let query: String
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        let c = block.community
        let hits = CommunityFilter.hits(block, query: query)
        Section {
            NavigationLink(value: CommunityRoute.community(c.id)) {
                HStack(spacing: 12) {
                    CommunityImageView(source: .community(c.id), seed: c.id, hash: c.avatarHash, size: 48)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(FoldHighlight.text(c.name, query)).font(.headline).lineLimit(1)
                        if block.dissolved {
                            Text("Community wurde aufgelöst").font(.subheadline).foregroundStyle(.red)
                        } else {
                            Text("Community · \(CommunityText.groups(block.count))").font(.subheadline).foregroundStyle(Color.secondary)
                        }
                    }
                }
                .padding(.vertical, 2)
            }
            .accessibilityIdentifier("community.card")
            if let a = block.announcement {
                Button { model.openChat(a.id) } label: {
                    CommunityChatRow(title: String(localized: "Ankündigungen"), chat: a) { AnnouncementIcon() }
                }
                .accessibilityIdentifier("community.card.announcements")
            }
            ForEach(hits?.groups ?? block.preview) { chat in
                Button { model.openChat(chat.id) } label: {
                    CommunityChatRow(title: CommunityFilter.title(chat), chat: chat, query: query) {
                        if let g = chat.group { GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: 40) }
                    }
                }
            }
            ForEach(hits?.unjoined ?? []) { g in
                NavigationLink(value: CommunityRoute.community(c.id)) {
                    CommunityChatRow(title: g.name, chat: nil, query: query,
                                     subtitle: g.pending ? String(localized: "Angefragt · wartet auf einen Admin") : String(localized: "Nicht beigetreten")) {
                        CommunityImageView(source: .groupThumb(c.id, g.groupId), seed: g.groupId, hash: g.thumbHash, size: 40)
                    }
                }
            }
            NavigationLink(value: CommunityRoute.community(c.id)) {
                Text("Alle ansehen").foregroundStyle(.tint)
            }
            .accessibilityIdentifier("community.card.all")
        }
    }
}

/// Megafon auf getönter Fläche in der Form des Community-Bilds („Ankündigungen“).
struct AnnouncementIcon: View {
    var size: CGFloat = 40

    var body: some View {
        Image(systemName: "megaphone.fill")
            .font(.system(size: size * 0.42))
            .foregroundStyle(MeshTheme.onAccent)
            .frame(width: size, height: size)
            .background(RoundedRectangle(cornerRadius: size * 0.26, style: .continuous).fill(.tint))
            .accessibilityHidden(true)
    }
}

/// Ein Chat der Community als Zeile (CommunityChatRow der App): links [leading], Name (Suchtreffer hervorgehoben), letzte
/// Nachricht bzw. [subtitle], Zeit und Zahl der Ungelesenen. Feste Farben (Color.primary), weil ein Knopf in der Liste .primary
/// sonst in der Akzentfarbe zeichnet.
struct CommunityChatRow<Leading: View>: View {
    let title: String
    let chat: ChatSummary?
    var query = ""
    var subtitle: String?
    @ViewBuilder let leading: () -> Leading

    var body: some View {
        let unread = chat?.unread ?? 0
        HStack(spacing: 12) {
            leading()
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline) {
                    Text(FoldHighlight.text(title, query)).font(.body.weight(.medium)).foregroundStyle(Color.primary).lineLimit(1)
                    Spacer(minLength: 8)
                    if let last = chat?.last {
                        Text(MessageText.time(last.receivedAt))
                            .font(.caption)
                            .foregroundStyle(unread > 0 ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.secondary))
                    }
                }
                HStack(spacing: 6) {
                    Text(line).font(.subheadline).foregroundStyle(Color.secondary).lineLimit(1)
                    Spacer(minLength: 0)
                    if unread > 0 {
                        Text(unread > 99 ? "99+" : "\(unread)")
                            .font(.caption.bold())
                            .foregroundStyle(MeshTheme.onAccent)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(.tint))
                    }
                }
            }
        }
        .padding(.vertical, 2)
    }

    private var line: String {
        if let subtitle { return subtitle }
        guard let chat, let last = chat.last else { return String(localized: "Noch keine Nachrichten") }
        return GroupNoteText.preview(chat, last)
    }
}

/// Treffer unter „Nachrichten in Communitys“: Chat, Zeit und der Text mit hervorgehobenem Suchtext; öffnet den Chat.
struct CommunityMessageHitRow: View {
    @Environment(AppModel.self) private var app
    let message: ChatMessage
    let query: String

    var body: some View {
        Button { CommunityModel.shared.openChat(message.chat) } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline) {
                    Text(app.name(of: message.chat)).font(.headline).foregroundStyle(Color.primary).lineLimit(1)
                    Spacer(minLength: 8)
                    Text(MessageText.time(message.receivedAt)).font(.caption).foregroundStyle(Color.secondary)
                }
                Text(FoldHighlight.text(message.text, query)).font(.subheadline).foregroundStyle(Color.secondary).lineLimit(2)
            }
        }
        .accessibilityIdentifier("communities.messageHit")
    }
}

// ---------------------------------------------------------------- Seite und Mitglieder

/// Suchfeld in einer Liste (etwa „Gruppen suchen“ auf der Seite einer Community ab CommunityFilter.pageSearchMin Einträgen).
struct InlineSearchField: View {
    let prompt: LocalizedStringKey
    @Binding var text: String
    var identifier = ""

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Color.secondary)
            TextField(prompt, text: $text)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .accessibilityIdentifier(identifier)
            if !text.isEmpty {
                Button { text = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Color.secondary) }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Abbrechen")
            }
        }
    }
}

/// Angetipptes Mitglied einer Community (Seite bzw. „Alle Mitglieder“).
struct CommunityMemberTarget: Identifiable {
    let member: GroupMemberInfo
    let name: String
    var id: String { member.key }

    /// Antippbar: nicht ich und nicht anonym (wie in der App).
    @MainActor static func tappable(_ m: GroupMemberInfo) -> Bool { m.key != CommunityModel.shared.myKey && !m.anonymous }
}

extension View {
    /// Mitglied angetippt ([target]): Auswahl „Nachricht an …“ (Chat im Reiter „Chats“), „Info anzeigen“ (Kontakt-Info) und
    /// [more] – etwa die Admin-Aktionen unter „Alle Mitglieder“ (MemberSheet der App).
    func communityMemberActions<More: View>(_ target: Binding<CommunityMemberTarget?>,
                                            @ViewBuilder more: @escaping (CommunityMemberTarget) -> More = { _ in EmptyView() }) -> some View {
        modifier(CommunityMemberActions(target: target, more: more))
    }
}

private struct CommunityMemberActions<More: View>: ViewModifier {
    @Environment(AppModel.self) private var app
    @Binding var target: CommunityMemberTarget?
    let more: (CommunityMemberTarget) -> More
    @State private var info: CommunityMemberTarget?

    func body(content: Content) -> some View {
        content
            .confirmationDialog(Text(target?.name ?? ""), isPresented: Binding(get: { target != nil }, set: { if !$0 { target = nil } }),
                                titleVisibility: .visible, presenting: target) { t in
                Button("Nachricht an \(t.name)") { app.openDirectChat(t.member.key) }
                Button("Info anzeigen") { info = t }
                more(t)
            }
            .sheet(item: $info) { t in
                ContactInfoView(key: t.member.key, name: t.name, verified: app.chats.first { $0.id == t.member.key }?.contact.verified ?? false)
            }
    }
}
