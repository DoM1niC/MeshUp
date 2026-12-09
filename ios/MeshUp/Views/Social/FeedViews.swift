import MeshUpCore
import SwiftUI

/// Reiter „Aktuelles“ wie in der App (HomeScreen, UPDATES): oben die Wahl zwischen Status und Feed („Feed (n)“ mit neuen
/// Beiträgen), darunter die jeweilige Liste.
struct UpdatesView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        @Bindable var feed = feed
        VStack(spacing: 0) {
            Picker("Aktuelles", selection: $feed.section) {
                Text("Status").tag(UpdatesSection.status)
                Text(feed.newCount > 0 ? "Feed (\(feed.newCount))" : "Feed").tag(UpdatesSection.feed)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 6)
            .accessibilityIdentifier("updates.section")
            switch feed.section {
            case .status: StatusListView()
            case .feed: FeedView()
            }
        }
    }
}

/// Feed (FeedScreen der App): Beiträge derer, denen ich folge, und die eigenen, neueste zuerst. Oben rechts Personen und
/// „Neuer Beitrag“, Suche nach Text und Hashtags.
struct FeedView: View {
    @State private var composing = false
    @State private var query = ""
    @State private var results: [FeedItem] = []
    @State private var visible = false
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        @Bindable var feed = feed
        NavigationStack(path: $feed.path) {
            List {
                if query.isEmpty {
                    if !feed.scheduled.isEmpty { scheduledRow }
                    if !feed.tags.isEmpty { tagRow }
                    ForEach(feed.items) { FeedCard(item: $0) }
                } else {
                    ForEach(results) { FeedCard(item: $0) }
                }
            }
            .listStyle(.plain)
            .overlay {
                if query.isEmpty && feed.items.isEmpty && feed.scheduled.isEmpty {
                    ContentUnavailableView {
                        Label("Noch nichts hier", systemImage: "newspaper")
                    } description: {
                        Text("Folge Kontakten, um ihre Beiträge hier zu sehen, oder schreib deinen ersten Beitrag.")
                    } actions: {
                        Button("Personen finden") { feed.path.append(.people) }
                    }
                } else if !query.isEmpty && results.isEmpty {
                    ContentUnavailableView.search(text: query)
                }
            }
            .navigationTitle("Feed")
            .searchable(text: $query, prompt: "Beiträge durchsuchen")
            .task(id: query) {
                try? await Task.sleep(for: .milliseconds(250))
                guard !Task.isCancelled else { return }
                results = await feed.search(query)
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { feed.path.append(.people) } label: { Image(systemName: "person.2") }
                        .accessibilityLabel("Personen")
                        .badge(feed.requests.count)
                }
                ToolbarItem(placement: .topBarLeading) {
                    Button { feed.path.append(.settings) } label: { Image(systemName: "gearshape") }
                        .accessibilityLabel("Feed-Einstellungen")
                        .accessibilityIdentifier("feed.settings")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { composing = true } label: { Image(systemName: "square.and.pencil") }
                        .accessibilityLabel("Neuer Beitrag")
                        .accessibilityIdentifier("feed.compose")
                }
            }
            .refreshable { await feed.refresh() }
            .navigationDestination(for: FeedRoute.self) { route in
                switch route {
                case .post(let ref): FeedPostView(ref: ref)
                case .person(let key): FeedProfileView(key: key)
                case .people: FeedPeopleView()
                case .tag(let tag): FeedTagView(tag: tag)
                case .settings: FeedSettingsView()
                case .scheduled: FeedScheduledView()
                }
            }
            .sheet(isPresented: $composing) { FeedComposerView() }
            // Solange der Feed sichtbar ist, gelten neue Beiträge als gesehen.
            .onAppear {
                visible = true
                Task { await feed.markSeen() }
            }
            .onDisappear { visible = false }
            .onChange(of: feed.newCount) { _, count in
                if visible && count > 0 { Task { await feed.markSeen() } }
            }
        }
    }

    /// Geplante Beiträge: Hinweis oben im Feed, öffnet die Liste „Geplant“.
    private var scheduledRow: some View {
        Button { feed.path.append(.scheduled) } label: {
            HStack {
                Label("Geplant", systemImage: "clock")
                Spacer()
                Text("\(feed.scheduled.count)").foregroundStyle(.secondary)
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
            }
        }
        .accessibilityIdentifier("feed.scheduled")
    }

    private var tagRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                ForEach(feed.tags, id: \.self) { tag in
                    Button("#" + tag) { feed.path.append(.tag(tag)) }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                }
            }
        }
        .listRowSeparator(.hidden)
    }
}

/// Beiträge mit einem Hashtag.
struct FeedTagView: View {
    let tag: String
    @State private var items: [FeedItem] = []
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List(items) { FeedCard(item: $0) }
            .listStyle(.plain)
            .overlay {
                if items.isEmpty { ContentUnavailableView("Keine Beiträge mit diesem Hashtag.", systemImage: "number") }
            }
            .navigationTitle("#" + tag)
            .task(id: feed.revision) { items = await feed.search("#" + tag) }
    }
}

/// Ein Beitrag in Liste oder Detail: Verfasser, Text, Fotos, Link, Umfrage und die Leiste mit Reaktion, Kommentaren, Teilen
/// und „Mehr“.
struct FeedCard: View {
    let item: FeedItem
    var detail = false

    @State private var confirmDelete = false
    @State private var confirmRemove = false
    @State private var editing = false
    @State private var boosting = false
    @State private var showLikers = false
    private var feed: FeedModel { FeedModel.shared }

    static let reactions = ["❤️", "👍", "😂", "😮", "😢", "🙏", "🔥", "👏"]

    /// Wessen Inhalt gezeigt wird (geteilt: das Original).
    private var shownAuthor: String { item.boost?.author ?? item.author }
    private var shownName: String { item.boost?.name ?? item.authorName }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if item.boost != nil {
                Label(item.mine ? String(localized: "Du hast geteilt") : String(localized: "\(item.authorName) hat geteilt"),
                      systemImage: "arrow.2.squarepath")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .onTapGesture { open(.person(item.author)) }
                if let comment = item.comment { Text(comment) }
            }
            header
            content
                .contentShape(Rectangle())
                .onTapGesture { if !detail { open(.post(item.reply ?? item.target)) } }
            actions
        }
        .padding(.vertical, 6)
        .alert("Diesen Beitrag für alle löschen?", isPresented: $confirmDelete) {
            Button("Löschen", role: .destructive) { Task { await feed.delete(item) } }
            Button("Abbrechen", role: .cancel) {}
        }
        .alert("Diesen Kommentar unter deinem Beitrag für dich und deine Follower entfernen?", isPresented: $confirmRemove) {
            Button("Löschen", role: .destructive) { Task { await feed.removeComment(item) } }
            Button("Abbrechen", role: .cancel) {}
        }
        .sheet(isPresented: $editing) { FeedEditView(item: item) }
        .sheet(isPresented: $boosting) { FeedBoostView(item: item) }
        .sheet(isPresented: $showLikers) { FeedLikersView(id: item.postId) }
    }

    private var header: some View {
        HStack(spacing: 10) {
            AvatarView(key: shownAuthor, name: shownName, size: 40)
            VStack(alignment: .leading, spacing: 1) {
                Text(shownAuthor == feed.myKey ? String(localized: "Du") : shownName).font(.subheadline.bold()).lineLimit(1)
                HStack(spacing: 4) {
                    Text(FeedTime.text(item.boost?.sentAt ?? item.at))
                    if item.edited { Text("· bearbeitet") }
                    if let via = item.via { Text("· über \(feed.name(via))").lineLimit(1) }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        .onTapGesture { open(.person(shownAuthor)) }
    }

    @ViewBuilder
    private var content: some View {
        if let quote = item.quoteName, item.isComment {
            Text("Antwort an \(quote)").font(.caption).foregroundStyle(.secondary)
        }
        if let text = item.text {
            Text(FeedText.styled(text))
                .lineLimit(detail ? nil : 12)
                .textSelection(.enabled)
        }
        if item.imageCount > 0 { FeedPhotosView(item: item) }
        if let video = item.video { FeedVideoView(item: item, video: video) }
        if let link = item.link, let url = URL(string: link.url) {
            Link(destination: url) {
                VStack(alignment: .leading, spacing: 2) {
                    if let title = link.title { Text(title).font(.subheadline.bold()).lineLimit(2) }
                    Text(url.host() ?? link.url).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10))
            }
            .buttonStyle(.plain)
        }
        if let poll = item.poll { FeedPollView(item: item, poll: poll) }
    }

    private var actions: some View {
        HStack(spacing: 22) {
            Menu {
                ForEach(Self.reactions, id: \.self) { emoji in
                    Button(emoji) { react(emoji) }
                }
                if item.myReaction != nil {
                    Button("Gefällt mir nicht mehr", role: .destructive) { react(nil) }
                }
            } label: {
                HStack(spacing: 4) {
                    if let mine = item.myReaction { Text(mine) } else { Image(systemName: "heart") }
                    let others = item.reactions.prefix(3).map(\.emoji).filter { $0 != item.myReaction }
                    if !others.isEmpty { Text(others.joined()).font(.caption) }
                    if item.likes > 0 { Text("\(item.likes)").font(.caption) }
                }
            } primaryAction: {
                react(item.myReaction == nil ? FeedRules.defaultReaction : nil)
            }
            .accessibilityLabel(item.myReaction == nil ? "Gefällt mir" : "Gefällt mir nicht mehr")
            if !item.isComment {
                Button { open(.post(item.target)) } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "bubble.right")
                        if item.replies > 0 { Text("\(item.replies)").font(.caption) }
                    }
                }
                .accessibilityLabel("Kommentieren")
            }
            if item.canBoost {
                Button { boosting = true } label: { Image(systemName: "arrow.2.squarepath") }
                    .accessibilityLabel("Im Feed teilen")
            }
            Spacer()
            moreMenu
        }
        .buttonStyle(.borderless)
        .foregroundStyle(.secondary)
        .font(.callout)
    }

    private var moreMenu: some View {
        Menu {
            if item.mine && item.likes > 0 && item.boost == nil {
                Button { showLikers = true } label: { Label("Reaktionen", systemImage: "heart.text.square") }
            }
            if item.mine && item.boost == nil {
                Button { editing = true } label: { Label("Bearbeiten", systemImage: "pencil") }
            }
            if item.mine {
                Button(role: .destructive) { confirmDelete = true } label: { Label("Löschen", systemImage: "trash") }
            } else {
                Button { open(.person(item.author)) } label: { Label("Feed von \(item.authorName) öffnen", systemImage: "person.crop.circle") }
                if item.reply?.author == feed.myKey {
                    Button(role: .destructive) { confirmRemove = true } label: { Label("Löschen", systemImage: "trash") }
                }
                if feed.person(item.author).map({ $0.following != .none }) ?? false {
                    Button { Task { await feed.setMuted(item.author, true) } } label: {
                        Label("Beiträge von \(item.authorName) ausblenden", systemImage: "eye.slash")
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis").frame(minWidth: 28, minHeight: 24)
        }
        .accessibilityLabel("Mehr")
    }

    private func react(_ emoji: String?) {
        Task { await feed.react(item, emoji: emoji) }
    }

    private func open(_ route: FeedRoute) {
        if feed.path.last != route { feed.path.append(route) }
    }
}

/// Zeitangaben im Feed.
enum FeedTime {
    static func text(_ at: Int64) -> String {
        let date = Date(timeIntervalSince1970: Double(at) / 1000)
        if Date().timeIntervalSince(date) < 60 { return String(localized: "gerade eben") }
        return date.formatted(.relative(presentation: .named, unitsStyle: .abbreviated))
    }

    static func duration(_ ms: Int) -> String {
        let s = ms / 1000
        return String(format: "%d:%02d", s / 60, s % 60)
    }
}

/// Text eines Beitrags mit hervorgehobenen Hashtags.
enum FeedText {
    static func styled(_ text: String) -> AttributedString {
        var out = AttributedString(text)
        let ns = text as NSString
        guard let regex = try? NSRegularExpression(pattern: #"(?<![\p{L}\p{N}_#])#[\p{L}\p{N}_]{2,50}"#) else { return out }
        for m in regex.matches(in: text, range: NSRange(location: 0, length: ns.length)) {
            guard let r = Range(m.range, in: text), let a = Range(r, in: out) else { continue }
            out[a].foregroundColor = .accentColor
        }
        return out
    }
}

/// Fotos eines Beitrags: eins in voller Breite, mehrere im Raster; Tipp öffnet sie groß. Fotos in hoher Qualität zeigen die
/// volle Datei, sobald sie da ist – bis dahin die Vorschau mit der Marke „HD“.
struct FeedPhotosView: View {
    let item: FeedItem
    @State private var images: [UIImage] = []
    @State private var full: [Int: UIImage] = [:]
    @State private var progress: [Int: FileProgress] = [:]
    @State private var viewer: Viewer?

    private struct Viewer: Identifiable {
        let start: Int
        var id: Int { start }
    }

    @ViewBuilder
    private func badge(_ i: Int) -> some View {
        if i < item.photoFiles.count, full[i] == nil { FeedHDBadge(progress: progress[i]) }
    }

    var body: some View {
        Group {
            if images.count == 1, let image = images.first {
                let ratio = item.width > 0 && item.height > 0 ? CGFloat(item.width) / CGFloat(item.height) : image.size.width / max(image.size.height, 1)
                Color.clear
                    .aspectRatio(max(ratio, 0.6), contentMode: .fit)
                    .overlay { Image(uiImage: full[0] ?? image).resizable().scaledToFill() }
                    .overlay(alignment: .bottomTrailing) { badge(0) }
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .contentShape(Rectangle())
                    .onTapGesture { viewer = Viewer(start: 0) }
            } else if images.count > 1 {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 4), GridItem(.flexible(), spacing: 4)], spacing: 4) {
                    ForEach(images.indices, id: \.self) { i in
                        Color.clear
                            .aspectRatio(1, contentMode: .fit)
                            .overlay { Image(uiImage: full[i] ?? images[i]).resizable().scaledToFill() }
                            .overlay(alignment: .bottomTrailing) { badge(i) }
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                            .contentShape(Rectangle())
                            .onTapGesture { viewer = Viewer(start: i) }
                            .accessibilityLabel("Foto \(i + 1) von \(images.count)")
                    }
                }
            } else {
                RoundedRectangle(cornerRadius: 12).fill(.quaternary).frame(height: 160)
            }
        }
        .task(id: item.id) { images = await FeedModel.shared.images(item) }
        .feedFullPhotos(item.photoFiles, side: 1200, $full, $progress)
        .fullScreenCover(item: $viewer) { v in FeedPhotoViewer(images: images, start: v.start, files: item.photoFiles) }
    }
}

/// Fotos groß, zum Durchblättern. Fotos in hoher Qualität laden hier spätestens (wie im Bildbetrachter der App) und
/// ersetzen die Vorschau, sobald sie da sind.
struct FeedPhotoViewer: View {
    let images: [UIImage]
    @State var start: Int
    var files: [String] = []
    @State private var full: [Int: UIImage] = [:]
    @State private var progress: [Int: FileProgress] = [:]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            TabView(selection: $start) {
                ForEach(images.indices, id: \.self) { i in
                    Image(uiImage: full[i] ?? images[i]).resizable().scaledToFit().tag(i)
                        .overlay(alignment: .bottom) {
                            if i < files.count, full[i] == nil, progress[i]?.wanted == true {
                                Label("Volle Qualität lädt", systemImage: "arrow.down.circle")
                                    .font(.caption).padding(8)
                                    .background(.black.opacity(0.55), in: Capsule()).foregroundStyle(.white)
                                    .padding(.bottom, 40)
                            }
                        }
                }
            }
            .feedFullPhotos(files, side: 2560, $full, $progress)
            .task { for id in files { await FeedModel.shared.startDownload(id) } }
            .tabViewStyle(.page(indexDisplayMode: images.count > 1 ? .always : .never))
            .background(.black)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("Schließen")
                }
                if images.count > 1 {
                    ToolbarItem(placement: .principal) { Text("Foto \(start + 1) von \(images.count)").foregroundStyle(.white) }
                }
            }
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
        }
    }
}

/// Umfrage eines Beitrags: Antworten zum Antippen, nach der Stimme (bzw. am Ende, beim Verfasser) mit Anteilen.
struct FeedPollView: View {
    let item: FeedItem
    let poll: FeedPoll
    @State private var confirmEnd = false
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let chosen = Set(FeedRules.chosen(item.myVote))
        let total = FeedRules.voters(item.pollCounts, voters: item.pollVoters, multi: poll.multi)
        let results = !chosen.isEmpty || item.pollEnded || item.mine
        VStack(alignment: .leading, spacing: 6) {
            if poll.multi { Text("Umfrage · Mehrfachauswahl").font(.caption).foregroundStyle(.secondary) }
            ForEach(poll.options.indices, id: \.self) { i in
                let share = FeedRules.share(item.pollCounts, index: i, total: poll.multi ? total : nil)
                Button { Task { await feed.vote(item, index: i) } } label: {
                    HStack {
                        Image(systemName: chosen.contains(i) ? (poll.multi ? "checkmark.square.fill" : "checkmark.circle.fill")
                                                             : (poll.multi ? "square" : "circle"))
                        Text(poll.options[i]).multilineTextAlignment(.leading)
                        Spacer()
                        if results { Text("\(Int((share * 100).rounded())) %").monospacedDigit() }
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(alignment: .leading) {
                        GeometryReader { g in
                            RoundedRectangle(cornerRadius: 8)
                                .fill(chosen.contains(i) ? AnyShapeStyle(.tint.opacity(0.25)) : AnyShapeStyle(.quaternary.opacity(0.6)))
                                .frame(width: results ? g.size.width * share : 0)
                        }
                    }
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(.quaternary))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .foregroundStyle(.primary)
                .disabled(item.pollEnded)
            }
            HStack(spacing: 4) {
                Text(total == 0 ? String(localized: "Noch keine Stimmen") : total == 1 ? String(localized: "1 Stimme") : String(localized: "\(total) Stimmen"))
                if item.pollEnded {
                    Text("· Umfrage beendet")
                } else if poll.endsAt > 0 {
                    Text("· Endet: \(Date(timeIntervalSince1970: Double(poll.endsAt) / 1000).formatted(date: .abbreviated, time: .shortened))")
                }
                Spacer()
                if item.mine && item.boost == nil && !item.pollEnded {
                    Button("Umfrage beenden") { confirmEnd = true }.buttonStyle(.borderless)
                }
            }
            .font(.caption)
            .foregroundStyle(.secondary)
        }
        .alert("Umfrage beenden?", isPresented: $confirmEnd) {
            Button("Umfrage beenden", role: .destructive) { Task { await feed.endPoll(item) } }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Der Stand jetzt wird zum Endstand. Danach kann niemand mehr abstimmen oder seine Stimme ändern.")
        }
    }
}

/// Ein Beitrag mit seinen Kommentaren; unten das Feld für einen neuen Kommentar bzw. eine Antwort auf einen Kommentar.
struct FeedPostView: View {
    let ref: FeedRef
    @State private var item: FeedItem?
    @State private var loaded = false
    @State private var comments: [FeedItem] = []
    @State private var draft = ""
    @State private var answering: FeedItem?
    @State private var sending = false
    @State private var failed = false
    @FocusState private var focused: Bool
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List {
            if let item {
                FeedCard(item: item, detail: true)
                Section("Kommentare") {
                    if comments.isEmpty {
                        Text("Noch keine Kommentare.").foregroundStyle(.secondary)
                    }
                    ForEach(comments) { comment in
                        VStack(alignment: .leading, spacing: 2) {
                            FeedCard(item: comment, detail: true)
                            Button("Antworten") {
                                answering = comment
                                focused = true
                            }
                            .buttonStyle(.borderless)
                            .font(.caption)
                        }
                    }
                }
            } else if loaded {
                ContentUnavailableView("Dieser Beitrag liegt hier nicht vor.", systemImage: "doc.questionmark",
                                       description: Text("Du siehst nur Beiträge von Personen, denen du folgst."))
            }
        }
        .listStyle(.plain)
        .navigationTitle("Beitrag")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: feed.revision) {
            item = await feed.item(ref)
            comments = await feed.comments(ref)
            loaded = true
        }
        .safeAreaInset(edge: .bottom) {
            if item != nil { commentBar }
        }
        .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") {} }
    }

    private var commentBar: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let answering {
                HStack {
                    Text("Antwort an \(answering.authorName)").font(.caption).foregroundStyle(.secondary)
                    Spacer()
                    Button { self.answering = nil } label: { Image(systemName: "xmark.circle.fill") }
                        .foregroundStyle(.secondary)
                        .accessibilityLabel("Abbrechen")
                }
            }
            HStack(alignment: .bottom) {
                TextField("Kommentar schreiben …", text: $draft, axis: .vertical)
                    .lineLimit(1...5)
                    .textFieldStyle(.roundedBorder)
                    .focused($focused)
                    .accessibilityIdentifier("feed.comment")
                Button {
                    send()
                } label: {
                    Image(systemName: "paperplane.fill")
                }
                .disabled(sending || draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityLabel("Kommentieren")
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(.bar)
    }

    private func send() {
        let text = draft
        let quote = answering?.ref
        sending = true
        Task {
            if await feed.post(text: text, reply: ref, quote: quote) {
                draft = ""
                answering = nil
            } else {
                failed = true
            }
            sending = false
        }
    }
}

/// Feed eines Kontos: Folgen, Ausblenden und seine Beiträge.
struct FeedProfileView: View {
    let key: String
    @State private var posts: [FeedItem] = []
    @State private var name = ""
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let person = feed.person(key)
        let following = person?.following ?? FeedPerson.Following.none
        List {
            Section {
                HStack(spacing: 14) {
                    AvatarView(key: key, name: name, size: 64)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(key == feed.myKey ? String(localized: "Du") : name).font(.title3.bold())
                        if person?.follower == true { Text("Folgt dir").font(.caption).foregroundStyle(.secondary) }
                    }
                }
                if key != feed.myKey {
                    switch following {
                    case .none:
                        Button("Folgen") { Task { await feed.follow(key) } }
                            .accessibilityIdentifier("feed.follow")
                    case .requested, .following:
                        Menu(following == .requested ? "Angefragt" : "Folge ich") {
                            Button("Nicht mehr folgen", role: .destructive) { Task { await feed.unfollow(key) } }
                        }
                    }
                    if person?.follower == true {
                        Button("Follower entfernen", role: .destructive) { Task { await feed.removeFollower(key) } }
                    }
                    if following != .none {
                        Button(person?.muted == true ? "Beiträge wieder in meinem Feed zeigen" : "Beiträge in meinem Feed ausblenden") {
                            Task { await feed.setMuted(key, !(person?.muted ?? false)) }
                        }
                    }
                }
            }
            if key == feed.myKey && !feed.scheduled.isEmpty {
                Section("Geplant") {
                    ForEach(feed.scheduled) { FeedScheduledRow(post: $0) }
                }
            }
            Section("Beiträge") {
                if posts.isEmpty {
                    Text(following == .none && key != feed.myKey ? "Folge, um neue Beiträge zu sehen." : "Noch keine Beiträge.")
                        .foregroundStyle(.secondary)
                }
                ForEach(posts) { FeedCard(item: $0) }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle(key == feed.myKey ? String(localized: "Du") : name)
        .navigationBarTitleDisplayMode(.inline)
        .task(id: feed.revision) {
            name = await feed.loadName(key)
            posts = await feed.posts(of: key)
        }
    }
}

/// Wer wie auf einen eigenen Beitrag reagiert hat.
struct FeedLikersView: View {
    let id: String
    @State private var likers: [FeedLiker] = []
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(likers) { liker in
                HStack {
                    AvatarView(key: liker.key, name: liker.name, size: 32)
                    Text(liker.name)
                    Spacer()
                    Text(liker.emoji)
                }
            }
            .navigationTitle("Reaktionen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task { likers = await FeedModel.shared.likers(id) }
        }
        .presentationDetents([.medium, .large])
    }
}
