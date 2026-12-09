import MeshUpCore
import PhotosUI
import SwiftUI

/// Navigation im Reiter „Communitys“.
enum CommunityRoute: Hashable {
    case community(String)
    case members(String)
    case link(String)
}

/// Reiter „Communitys“ (CommunitiesScreen der App): oben die Einladungen, darunter die Communitys; „Neue Community“ legt eine
/// an oder tritt über einen eingefügten Link bei.
struct CommunitiesView: View {
    @State private var creating = false
    /// Link aus „Neue Community“ – wird gezeigt, wenn dieses Blatt zu ist.
    @State private var pendingLink: CommunityLink?
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        @Bindable var model = model
        NavigationStack(path: $model.path) {
            List {
                if !model.invites.isEmpty {
                    Section("Einladungen") {
                        ForEach(model.invites) { CommunityInviteCard(invite: $0) }
                    }
                }
                if !model.communities.isEmpty {
                    Section {
                        ForEach(model.communities) { c in
                            NavigationLink(value: CommunityRoute.community(c.id)) { CommunityRow(community: c) }
                        }
                    }
                }
            }
            .overlay {
                if model.invites.isEmpty && model.communities.isEmpty {
                    ContentUnavailableView {
                        Label("Bleib mit deinen Communitys in Verbindung", systemImage: "person.3.sequence")
                    } description: {
                        Text("Communitys fassen Gruppen zu einem Thema zusammen – mit einer Ankündigungsgruppe für alle.")
                    } actions: {
                        Button("Neue Community") { creating = true }
                            .buttonStyle(.borderedProminent)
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
                case .community(let id): CommunityDetailView(id: id)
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
}

/// Eine Community in der Liste: Bild, Name, Zahl der Gruppen bzw. „aufgelöst“, ungelesene Nachrichten ihrer Gruppen.
struct CommunityRow: View {
    @Environment(AppModel.self) private var app
    let community: CommunityInfo

    var body: some View {
        let ids = Set(community.groups.map(\.groupId))
        let unread = app.chats.filter { ids.contains($0.id) }.reduce(0) { $0 + $1.unread }
        HStack(spacing: 12) {
            CommunityImageView(source: .community(community.id), seed: community.id, hash: community.avatarHash, size: 52)
            VStack(alignment: .leading, spacing: 2) {
                Text(community.name).font(.headline).lineLimit(1)
                Text(subtitle).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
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

    private var subtitle: String {
        if community.dissolved { return String(localized: "Community wurde aufgelöst") }
        return CommunityText.groups(community.linked.count)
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
                            .buttonStyle(.borderedProminent)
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
    @State private var photo: PhotosPickerItem?
    @State private var image: Data?
    @State private var link = ""
    @State private var linkError: String?
    @State private var error: String?
    @State private var busy = false

    var body: some View {
        let picked = image
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Spacer()
                        PhotosPicker(selection: $photo, matching: .images) {
                            CommunityPhotoPreview(data: picked, size: 88)
                        }
                        .accessibilityLabel("Bild ändern")
                        Spacer()
                    }
                    .listRowBackground(Color.clear)
                }
                Section {
                    TextField("Name der Community", text: $name)
                        .accessibilityIdentifier("community.name")
                    TextField("Beschreibung", text: $description, prompt: Text("Worum geht es in dieser Community?"), axis: .vertical)
                        .lineLimit(1...4)
                } footer: {
                    Text("Ohne Server: Eine Ankündigungsgruppe für alle Mitglieder entsteht von selbst – dort schreiben nur Admins. Gruppen fügst du danach hinzu.")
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
                            let id = await CommunityModel.shared.create(name: name, description: description, photo: image)
                            busy = false
                            if let id { done(id) } else { error = String(localized: "Community ließ sich nicht erstellen: \(String(localized: "Hat nicht geklappt"))") }
                        }
                    }
                    .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("community.create")
                }
            }
            .onChange(of: photo) { _, item in
                guard let item else { return }
                photo = nil
                Task { if let data = try? await item.loadTransferable(type: Data.self) { image = data } }
            }
        }
    }
}

/// Bestätigung vor dem Beitritt über einen Community-Link (JoinCommunityDialog der App).
struct JoinCommunityView: View {
    let link: CommunityLink
    let done: () -> Void
    @State private var member = false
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
                .buttonStyle(.borderedProminent)
            } else {
                Text("Du bittest einen Admin von „\(name)“, dich aufzunehmen. Die Community erscheint, sobald ein Admin annimmt.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
                if let error { Text(error).font(.footnote).foregroundStyle(.red).multilineTextAlignment(.center) }
                HStack {
                    Button("Abbrechen") { done() }
                        .buttonStyle(.bordered)
                    Button("Beitreten") {
                        busy = true
                        Task {
                            do {
                                try await model.join(link)
                                done()
                            } catch {
                                self.error = CommunityText.message(error)
                                busy = false
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(busy)
                    .accessibilityIdentifier("community.join")
                }
            }
            Spacer()
        }
        .padding()
        .presentationDetents([.medium])
        .task { member = await model.isMember(link.communityId) }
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
        let hue = Double(seed.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
        let shape = isGroup ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: size * 0.26, style: .continuous))
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Rectangle()
                    .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
                    .overlay(Image(systemName: isGroup ? "person.3.fill" : "person.3.sequence.fill")
                        .font(.system(size: size * 0.3))
                        .foregroundStyle(.white))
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
