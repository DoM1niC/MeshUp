import MeshUpCore
import SwiftUI

/// Navigation im Reiter „Communitys“.
enum CommunityRoute: Hashable {
    case community(String)
    case members(String)
    case link(String)
}

/// Reiter „Communitys“ (CommunitiesTab der App): Suche und Chips, oben die Einladungen, darunter je Community eine Karte
/// (Views/Social/CommunityOverviewViews.swift); „Neue Community“ legt eine an oder tritt über einen eingefügten Link bei.
struct CommunitiesView: View {
    @Environment(AppModel.self) private var app
    @State private var creating = false
    /// Link aus „Neue Community“ – wird gezeigt, wenn dieses Blatt zu ist.
    @State private var pendingLink: CommunityLink?
    @State private var query = ""
    /// Gewählter Chip – gemerkt über Neustarts wie in der App.
    @AppStorage("communities.filter") private var filterKey = CommunityFilter.all
    @State private var messageHits: [ChatMessage] = []
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        @Bindable var model = model
        let blocks = model.overview(app.chats)
        let hitChats = CommunityFilter.chatIds(blocks.filter { CommunityFilter.passes($0, key: CommunityFilter.active(filterKey)) })
        NavigationStack(path: $model.path) {
            List {
                CommunityOverviewSections(blocks: blocks, invites: model.invites, query: query, filterKey: $filterKey,
                                          messageHits: CommunityFilter.searchesMessages(query) ? messageHits : []) {
                    query = ""
                    filterKey = CommunityFilter.all
                }
                // Einladungen in Communitys der Netze und diese selbst (Networks/NetCommunityManageViews.swift, NetCommunityViews.swift).
                NetSpaceInvitesSection()
                NetCommunitiesSection()
            }
            .searchable(text: $query, prompt: "Communitys suchen")
            // Nachrichten erst nach einer kurzen Pause beim Tippen suchen (gedrosselt wie in der App).
            .task(id: MessageQuery(query: query, chats: hitChats, revision: model.revision)) {
                guard CommunityFilter.searchesMessages(query) else { return messageHits = [] }
                try? await Task.sleep(for: .milliseconds(250))
                guard !Task.isCancelled else { return }
                messageHits = await model.searchMessages(query, in: hitChats)
            }
            .overlay {
                if model.invites.isEmpty && model.communities.isEmpty && NetworksModel.shared.communities.isEmpty && NetworksModel.shared.spaceInvites.isEmpty {
                    ContentUnavailableView {
                        Label("Bleib mit deinen Communitys in Verbindung", systemImage: "person.3.sequence")
                    } description: {
                        Text("Communitys fassen Gruppen zu einem Thema zusammen – mit einer Ankündigungsgruppe für alle.")
                    } actions: {
                        Button("Neue Community") { creating = true }
                            .prominentButton()
                    }
                }
            }
            .navigationTitle("Communitys")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { creating = true } label: { Image(systemName: "plus") }
                        .accessibilityLabel("Neue Community")
                        .accessibilityIdentifier("communities.new")
                }
            }
            .navigationDestination(for: CommunityRoute.self) { route in
                switch route {
                case .community(let id): if id.isNetChat { NetCommunityView(space: id) } else { CommunityDetailView(id: id) }
                case .members(let id): CommunityMembersView(id: id)
                case .link(let id): CommunityLinkView(id: id)
                }
            }
            .sheet(isPresented: $creating, onDismiss: {
                if let pendingLink { model.incomingLink = pendingLink }
                pendingLink = nil
            }) {
                NewCommunityView { id in
                    creating = false
                    if let id { model.path = [.community(id)] }
                } join: { link in
                    pendingLink = link
                    creating = false
                }
            }
            .sheet(item: $model.incomingLink) { link in
                JoinCommunityView(link: link) { model.incomingLink = nil }
            }
        }
        .overlay(alignment: .bottom) { CommunityNoticeView() }
    }

    /// Wann die Nachrichten-Treffer neu gesucht werden.
    private struct MessageQuery: Equatable {
        let query: String
        let chats: Set<String>
        let revision: Int
    }
}

/// Eingehende Einladung (Karte oben im Reiter): annehmen bzw. ablehnen; angenommen wartet sie auf den Einladenden.
struct CommunityInviteCard: View {
    let invite: CommunityInviteInfo
    @State private var busy = false
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            CommunityImageView(source: .invite(invite.id), seed: invite.communityId, hash: nil, size: 48)
            VStack(alignment: .leading, spacing: 4) {
                Text("Einladung zu \(invite.name)").font(.headline)
                Text("von \(invite.peerName)").font(.subheadline).foregroundStyle(.secondary)
                if let text = invite.description { Text(text).font(.footnote).lineLimit(3) }
                if invite.members > 0 { Text(CommunityText.members(invite.members)).font(.footnote).foregroundStyle(.secondary) }
                if invite.state == .accepted {
                    Text("Beitritt angefragt – wartet auf \(invite.peerName)").font(.footnote).foregroundStyle(.secondary)
                } else {
                    HStack {
                        Button("Ablehnen") { act { await model.decline(invite) } }
                            .buttonStyle(.bordered)
                        Button("Annehmen") { act { await model.accept(invite) } }
                            .prominentButton()
                            .accessibilityIdentifier("community.invite.accept")
                    }
                    .controlSize(.small)
                    .disabled(busy)
                    .padding(.top, 2)
                }
            }
        }
        .padding(.vertical, 4)
    }

    private func act(_ action: @escaping @MainActor () async -> Void) {
        busy = true
        Task {
            await action()
            busy = false
        }
    }
}

/// Neue Community (NewCommunityScreen der App): Bild, Name, Beschreibung – oder einem Community-Link beitreten.
struct NewCommunityView: View {
    let done: (String?) -> Void
    let join: (CommunityLink) -> Void
    @State private var name = ""
    @State private var description = ""
    @State private var image: Data?
    @State private var link = ""
    @State private var linkError: String?
    @State private var error: String?
    @State private var busy = false
    /// Netz, in dem die Community entsteht (Networks/NetManage.swift); nil = MeshUp.
    @State private var target: NetCommunityTarget?

    var body: some View {
        let picked = image
        NavigationStack {
            Form {
                NetCommunityTargetPicker(target: $target)
                if target == nil { Section {
                    HStack {
                        Spacer()
                        // Zuschneiden wie Gruppenbild und Banner (Views/GroupImageViews.swift).
                        CroppedPhotoPicker(aspect: 1, title: String(localized: "Bild zuschneiden"), circle: false) { cropped in
                            image = cropped.jpegData(compressionQuality: 0.9)
                        } label: {
                            CommunityPhotoPreview(data: picked, size: 88)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Bild ändern")
                        Spacer()
                    }
                    .listRowBackground(Color.clear)
                } }
                Section {
                    if let target {
                        NetNameField(title: "Name der Community", network: target.network, name: $name)
                            .accessibilityIdentifier("community.name")
                    } else {
                        TextField("Name der Community", text: $name)
                            .accessibilityIdentifier("community.name")
                    }
                    TextField("Beschreibung", text: $description, prompt: Text("Worum geht es in dieser Community?"), axis: .vertical)
                        .lineLimit(1...4)
                } footer: {
                    if target == nil {
                        Text("Ohne Server: Eine Ankündigungsgruppe für alle Mitglieder entsteht von selbst – dort schreiben nur Admins. Gruppen fügst du danach hinzu.")
                    } else {
                        Text("Eine Ankündigungsgruppe für alle Mitglieder entsteht von selbst. Gruppen fügst du danach hinzu.")
                    }
                }
                if let error {
                    Section { Text(error).font(.footnote).foregroundStyle(.red) }
                }
                Section {
                    HStack {
                        TextField("meshup://community?…", text: $link)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .accessibilityIdentifier("community.joinLink")
                        Button("Beitreten") {
                            if let parsed = CommunityLink.find(link) { join(parsed) } else { linkError = String(localized: "Kein gültiger Community-Link.") }
                        }
                        .disabled(link.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    if let linkError { Text(linkError).font(.footnote).foregroundStyle(.red) }
                } header: {
                    Text("Community beitreten")
                } footer: {
                    Text("Community-Link einfügen, den dir ein Admin geschickt hat.")
                }
            }
            .navigationTitle("Neue Community")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Community erstellen") {
                        busy = true
                        Task {
                            if let target {
                                let r = await NetworksModel.shared.createCommunity(target, name: name, description: description)
                                busy = false
                                error = r.error
                                if let id = r.id { done(id) }
                                return
                            }
                            let id = await CommunityModel.shared.create(name: name, description: description, photo: image)
                            busy = false
                            if let id { done(id) } else { error = String(localized: "Community ließ sich nicht erstellen: \(String(localized: "Hat nicht geklappt"))") }
                        }
                    }
                    .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("community.create")
                }
            }
        }
    }
}

/// Bestätigung vor dem Beitritt über einen Community-Link (JoinCommunityDialog der App).
struct JoinCommunityView: View {
    let link: CommunityLink
    let done: () -> Void
    @State private var member = false
    /// Wie ich in der Community heiße – vorbelegt mit dem eigenen Namen.
    @State private var myName = AppModel.shared.myName
    @State private var error: String?
    @State private var busy = false
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        let name = link.name.isEmpty ? String(localized: "Community") : link.name
        VStack(spacing: 16) {
            CommunityImageView(source: .community(link.communityId), seed: link.communityId, hash: nil, size: 72)
                .padding(.top, 24)
            Text("Community beitreten?").font(.title3.bold())
            Text("„\(name)“").font(.headline).multilineTextAlignment(.center)
            if member {
                Text("Du bist schon Mitglied dieser Community.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button("Öffnen") {
                    model.path = [.community(link.communityId)]
                    done()
                }
                .prominentButton()
            } else {
                Text("Du bittest einen Admin von „\(name)“, dich aufzunehmen. Die Community erscheint, sobald ein Admin annimmt.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
                TextField("Dein Name in der Community", text: $myName)
                    .textFieldStyle(.roundedBorder)
                    .textContentType(.name)
                    .submitLabel(.done)
                    .padding(.horizontal)
                    .accessibilityIdentifier("community.join.name")
                if let error { Text(error).font(.footnote).foregroundStyle(.red).multilineTextAlignment(.center) }
                HStack {
                    Button("Abbrechen") { done() }
                        .buttonStyle(.bordered)
                    Button("Beitreten") {
                        busy = true
                        Task {
                            do {
                                try await model.join(link, name: myName)
                                done()
                            } catch {
                                self.error = CommunityText.message(error)
                                busy = false
                            }
                        }
                    }
                    .prominentButton()
                    .disabled(busy || myName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("community.join")
                }
            }
            Spacer()
        }
        .padding()
        .presentationDetents([.medium, .large])
        .task {
            member = await model.isMember(link.communityId)
            if myName.isEmpty { myName = await AppModel.shared.profileName() }
        }
    }
}

/// Bild einer Community (abgerundetes Quadrat wie in der App) bzw. Vorschaubild einer Gruppe (rund); ohne Bild Farbe und Symbol.
struct CommunityImageView: View {
    enum Source: Hashable {
        case community(String)
        case invite(String)
        /// Vorschaubild einer Gruppe laut Stand der Community (Community, Gruppe).
        case groupThumb(String, String)
    }

    let source: Source
    /// Grundlage der Farbe ohne Bild.
    let seed: String
    let hash: Data?
    var size: CGFloat = 48
    @State private var image: UIImage?

    private struct LoadKey: Hashable {
        let source: Source
        let hash: Data?
    }

    var body: some View {
        let colors = MeshTheme.chat.initials(for: seed)
        let shape = isGroup ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: size * 0.26, style: .continuous))
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Rectangle()
                    .fill(colors.background)
                    .overlay(Image(systemName: isGroup ? "person.3.fill" : "person.3.sequence.fill")
                        .font(.system(size: size * 0.3))
                        .foregroundStyle(colors.text))
            }
        }
        .frame(width: size, height: size)
        .clipShape(shape)
        .accessibilityHidden(true)
        .task(id: LoadKey(source: source, hash: hash)) {
            let model = CommunityModel.shared
            var data: Data?
            switch source {
            case .community(let id): if hash != nil { data = await model.avatar(id) }
            case .invite(let id): data = await model.inviteAvatar(id)
            case .groupThumb(let id, let groupId): if hash != nil { data = await model.groupThumb(id, groupId: groupId) }
            }
            image = data.flatMap(UIImage.init(data:))
        }
    }

    private var isGroup: Bool {
        if case .groupThumb = source { return true }
        return false
    }
}

/// Gewähltes Bild beim Anlegen bzw. Bearbeiten, sonst ein Platzhalter mit Kamera.
struct CommunityPhotoPreview: View {
    let data: Data?
    var size: CGFloat = 88

    var body: some View {
        Group {
            if let image = data.flatMap(UIImage.init(data:)) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Rectangle()
                    .fill(Color(.secondarySystemFill))
                    .overlay(Image(systemName: "camera.fill").font(.system(size: size * 0.3)).foregroundStyle(.secondary))
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size * 0.26, style: .continuous))
    }
}

/// Kurzer Hinweis unten (wie die Snackbar der App), verschwindet nach drei Sekunden.
struct CommunityNoticeView: View {
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        if let text = model.notice {
            Text(text)
                .font(.footnote)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(.thinMaterial, in: Capsule())
                .padding(.bottom, 12)
                .padding(.horizontal)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .task(id: text) {
                    try? await Task.sleep(for: .seconds(3))
                    if model.notice == text { withAnimation { model.notice = nil } }
                }
        }
    }
}

/// Texte mit Zahlen (die Pluralformen der App) und Fehlermeldungen des Kerns.
enum CommunityText {
    static func groups(_ n: Int) -> String {
        n == 1 ? String(localized: "1 Gruppe") : String(localized: "\(n) Gruppen")
    }

    static func members(_ n: Int) -> String {
        n == 1 ? String(localized: "1 Mitglied") : String(localized: "\(n) Mitglieder")
    }

    static func message(_ error: Error) -> String {
        (error as? ProtocolError)?.description ?? error.localizedDescription
    }
}

/// Zeile in der Gruppeninfo einer Gruppe, die zu einer Community gehört („Community: Name“, group_in_community der App):
/// öffnet die Seite der Community im Reiter „Communitys“; [close] schließt vorher die Gruppeninfo.
struct CommunityGroupLink: View {
    let group: GroupInfo
    let close: () -> Void
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        if let c = model.groupCommunities[group.id] {
            Button {
                close()
                model.openCommunity(c.id)
            } label: {
                Label("Community: \(c.name)", systemImage: "person.3")
                    .font(.subheadline)
            }
            .buttonStyle(.borderless)
            .accessibilityIdentifier("groupInfo.community")
        }
    }
}
