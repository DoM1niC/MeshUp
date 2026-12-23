import MeshUpCore
import SwiftUI

/// Reiter „Aktuelles“ wie in der App (HomeScreen, UPDATES): oben die Wahl zwischen Status und Feed („Feed (n)“ mit neuen
/// Beiträgen), darunter die jeweilige Liste.
struct UpdatesView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        switch feed.section {
        case .status: StatusListView()
        case .feed: FeedView()
        }
    }
}

/// Umschalter „Status | Feed“ in der Mitte der Titelleiste beider Seiten – auf Unterseiten des Feeds steht dort deren Titel.
struct UpdatesPicker: ToolbarContent {
    var body: some ToolbarContent {
        ToolbarItem(placement: .principal) {
            @Bindable var feed = FeedModel.shared
            Picker("Aktuelles", selection: $feed.section) {
                Text("Status").tag(UpdatesSection.status)
                Text(feed.newCount > 0 ? "Feed (\(feed.newCount))" : "Feed").tag(UpdatesSection.feed)
            }
            .pickerStyle(.segmented)
            .frame(width: 190)
            .accessibilityIdentifier("updates.section")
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
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, prompt: "Beiträge durchsuchen")
            .task(id: query) {
                try? await Task.sleep(for: .milliseconds(250))
                guard !Task.isCancelled else { return }
                results = await feed.search(query)
            }
            .toolbar {
                UpdatesPicker()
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
            .feedDestinations()
            .chatNotices(bottom: 12)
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
                Text("\(feed.scheduled.count)").foregroundStyle(Color.secondary)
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
    /// Kommentar, auf den dieser antwortet, für das Zitat darüber; nil = liegt hier nicht vor.
    var quotedText: String?

    @State private var confirmDelete = false
    @State private var confirmRemove = false
    @State private var editing = false
    @State private var boosting = false
    @State private var showLikers = false
    @State private var sharing = false
    @State private var showVoters = false
    @State private var confirmBlock = false
    /// „Beliebiges Emoji“ (FeedEmojiDialog der App): jedes Emoji aus dem Katalog als Reaktion.
    @State private var pickingEmoji = false
    /// „Profil öffnen“ am Verfasser: die Kontaktinfo wie im Chat.
    @State private var contact: FeedContact?
    @Environment(\.feedOpen) private var feedOpen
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
        .alert("\(item.authorName) blockieren?", isPresented: $confirmBlock) {
            Button("Blockieren", role: .destructive) { Task { await feed.block(item.author) } }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("\(item.authorName) blockieren? Er kann dir nicht mehr folgen oder schreiben, und seine Beiträge und Kommentare verschwinden hier.")
        }
        .sheet(isPresented: $pickingEmoji) {
            EmojiPickerSheet(title: "Reagieren", accepts: { FeedRules.reaction($0) == $0 }) { react($0) }
        }
        .sheet(isPresented: $editing) { FeedEditView(item: item) }
        .sheet(isPresented: $boosting) { FeedBoostView(item: item) }
        .feedContactInfo($contact)
        .sheet(isPresented: $showLikers) { FeedLikersView(id: item.postId) }
        .sheet(isPresented: $sharing) { FeedShareSheet(item: item) }
        .sheet(isPresented: $showVoters) {
            if let poll = item.poll { FeedVotersView(item: item, poll: poll).environment(\.feedOpen, feedOpen) }
        }
    }

    /// Eigene Umfrage (nicht geteilt): nur der Verfasser sieht, wer wie gestimmt hat.
    private var ownPoll: Bool { item.mine && item.boost == nil && item.poll != nil }

    /// Verfasser antippen: bei Kontakten „Profil öffnen“ oder „Beiträge ansehen“; ich selbst und Unbekannte haben nur den Feed.
    @ViewBuilder
    private var header: some View {
        if shownAuthor != feed.myKey && feed.contacts.contains(shownAuthor) {
            Menu {
                Button { contact = FeedContact(key: shownAuthor, name: shownName) } label: { Label("Profil öffnen", systemImage: "person.crop.circle") }
                Button { open(.person(shownAuthor)) } label: { Label("Beiträge ansehen", systemImage: "newspaper") }
            } label: { byline }
                .buttonStyle(.plain)
                .foregroundStyle(Color.primary)
        } else {
            byline.onTapGesture { open(.person(shownAuthor)) }
        }
    }

    private var byline: some View {
        HStack(spacing: 10) {
            AvatarView(key: shownAuthor, name: shownName, size: item.isComment ? 32 : 40)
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
    }

    @ViewBuilder
    private var content: some View {
        if let quote = item.quoteName, item.isComment {
            // Bezug wie ein Zitat im Chat: Name und eine Zeile des Kommentars, auf den dieser antwortet.
            VStack(alignment: .leading, spacing: 2) {
                Text(quote).font(.caption.bold()).foregroundStyle(.tint)
                if let quotedText, !quotedText.isEmpty { Text(quotedText).font(.caption).foregroundStyle(.secondary) }
            }
            .lineLimit(1)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Antwort an \(quote)")
            .accessibilityValue(quotedText ?? "")
        }
        if let text = item.text {
            // Erwähnungen hervorgehoben und antippbar (öffnen das Profil im Feed), Hashtags öffnen ihre Beiträge, Links den Browser.
            Text(FeedText.styled(text, mentions: item.mentions))
                .lineLimit(detail ? nil : 12)
                .textSelection(.enabled)
                .environment(\.openURL, OpenURLAction { url in
                    if let key = FeedText.person(url) { open(.person(key)) } else if let tag = FeedText.tag(url) { open(.tag(tag)) } else { return .systemAction }
                    return .handled
                })
        }
        if item.imageCount > 0 { FeedPhotosView(item: item) }
        if let video = item.video { FeedVideoView(item: item, video: video) }
        if let link = item.link, let url = URL(string: link.url) { FeedLinkCard(link: link, url: url) }
        if let poll = item.poll { FeedPollView(item: item, poll: poll, showVoters: ownPoll ? { showVoters = true } : nil) }
        FeedReactionChips(item: item) { emoji in react(item.myReaction == emoji ? nil : emoji) }
    }

    private var actions: some View {
        HStack(spacing: 22) {
            Menu {
                ForEach(Self.reactions, id: \.self) { emoji in
                    Button(emoji) { react(emoji) }
                }
                Button { pickingEmoji = true } label: {
                    Label("Beliebiges Emoji", systemImage: "plus")
                }
                .accessibilityIdentifier("feed.react.more")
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
            Button { sharing = true } label: { Label("In Chat teilen", systemImage: "paperplane") }
            if ownPoll {
                Button { showVoters = true } label: { Label("Stimmen ansehen", systemImage: "list.bullet.rectangle") }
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
                // Blockieren wie in der App nur an Beiträgen, nicht an Kommentaren.
                if !item.isComment {
                    Button(role: .destructive) { confirmBlock = true } label: {
                        Label("\(item.authorName) blockieren", systemImage: "hand.raised")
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

    private func open(_ route: FeedRoute) { feed.open(route, sheet: feedOpen) }
}

/// Linkvorschau eines Beitrags (FeedLinkCard der App): Bild links, Titel, Beschreibung und Adresse.
struct FeedLinkCard: View {
    let link: LinkPreview
    let url: URL

    var body: some View {
        Link(destination: url) {
            HStack(alignment: .top, spacing: 10) {
                if let data = link.image, let image = UIImage(data: data) {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                        .frame(width: 76, height: 76)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    if let title = link.title { Text(title).font(.subheadline.bold()).lineLimit(2) }
                    if let text = link.description { Text(text).font(.caption).lineLimit(2) }
                    Text(url.host() ?? link.url).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
    }
}

/// Reaktionen je Emoji unter dem Beitrag (FeedReactionChips der App): die eigene hervorgehoben, antippen setzt sie bzw. nimmt
/// sie zurück. Nur Herzen: die Zahl am Herz genügt.
struct FeedReactionChips: View {
    let item: FeedItem
    let pick: (String) -> Void

    var body: some View {
        let counts = item.reactions.filter { $0.count > 0 }
        if !counts.isEmpty && !(counts.count == 1 && counts[0].emoji == FeedRules.defaultReaction) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(counts, id: \.emoji) { r in
                        let own = r.emoji == item.myReaction
                        Button { pick(r.emoji) } label: {
                            HStack(spacing: 4) {
                                Text(r.emoji)
                                Text("\(r.count)").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 4)
                            .background(own ? AnyShapeStyle(.tint.opacity(0.2)) : AnyShapeStyle(.quaternary.opacity(0.6)), in: Capsule())
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("\(r.emoji) \(r.count)")
                    }
                }
            }
        }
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

/// Text eines Beitrags mit hervorgehobenen Hashtags und Erwähnungen (fett, antippbar über einen Link auf die Person).
enum FeedText {
    private static let personScheme = "meshup-feed-person"
    private static let tagScheme = "meshup-feed-tag"

    @MainActor
    static func styled(_ text: String, mentions: [Mention] = []) -> AttributedString {
        var out = AttributedString(text)
        // Links zuerst: Ein „#“ darin (Anker) bleibt Teil des Links.
        let links = ChatLinks.find(text).filter { $0.url.hasPrefix("http") }
        for l in links {
            guard let r = Range(NSRange(location: l.start, length: l.end - l.start), in: text), let a = Range(r, in: out), let url = URL(string: l.url) else { continue }
            out[a].foregroundColor = MeshTheme.accent
            out[a].link = url
        }
        for (range, tag) in FeedRules.tagRanges(text) {
            let start = NSRange(range, in: text).location
            guard !links.contains(where: { start >= $0.start && start < $0.end }), let a = Range(range, in: out) else { continue }
            var c = URLComponents()
            c.scheme = tagScheme
            c.host = "tag"
            c.queryItems = [URLQueryItem(name: "t", value: tag)]
            out[a].foregroundColor = MeshTheme.accent
            out[a].link = c.url
        }
        for m in Mention.clean(mentions, text: text) {
            guard let r = Range(NSRange(location: m.start, length: m.length), in: text), let a = Range(r, in: out) else { continue }
            out[a].foregroundColor = MeshTheme.accent
            out[a].inlinePresentationIntent = .stronglyEmphasized
            if m.id != Mention.all { out[a].link = URL(string: "\(personScheme)://\(m.id)") }
        }
        return out
    }

    /// Hashtag (klein, ohne „#“) hinter einem Link aus [styled], sonst nil.
    static func tag(_ url: URL) -> String? {
        guard url.scheme == tagScheme else { return nil }
        return URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "t" }?.value
    }

    /// Schlüssel hinter einem Erwähnungs-Link aus [styled], sonst nil.
    static func person(_ url: URL) -> String? {
        guard url.scheme == personScheme, let key = url.host(), FeedRules.validKey(key) else { return nil }
        return key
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
    @State private var note: String?
    @State private var full: [Int: UIImage] = [:]
    @State private var progress: [Int: FileProgress] = [:]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            TabView(selection: $start) {
                ForEach(images.indices, id: \.self) { i in
                    ZoomableImage(image: full[i] ?? images[i]).ignoresSafeArea().tag(i)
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
                if images.indices.contains(start) {
                    let shown = Image(uiImage: full[start] ?? images[start])
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        ShareLink(item: shown, preview: SharePreview("Foto", image: shown)) { Image(systemName: "square.and.arrow.up") }
                            .accessibilityLabel("Teilen")
                        Button {
                            let image = full[start] ?? images[start]
                            Task { note = await GalleryMedia.saveToPhotos(image) ? String(localized: "In Fotos gesichert") : String(localized: "Sichern nicht möglich") }
                        } label: { Image(systemName: "square.and.arrow.down") }
                            .accessibilityLabel("In Fotos sichern")
                    }
                }
            }
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .overlay {
                if let note {
                    Text(note).font(.footnote).padding(.horizontal, 14).padding(.vertical, 8).glassSurface(Capsule())
                        .task {
                            try? await Task.sleep(for: .seconds(2))
                            self.note = nil
                        }
                }
            }
        }
    }
}

extension FeedPollView {
    /// Bei Mehrfachauswahl zählen die Personen, nicht ihre Stimmen.
    static func votes(_ n: Int, multi: Bool) -> String {
        if n == 0 { return String(localized: "Noch keine Stimmen") }
        if multi { return n == 1 ? String(localized: "1 Person hat abgestimmt") : String(localized: "\(n) Personen haben abgestimmt") }
        return n == 1 ? String(localized: "1 Stimme") : String(localized: "\(n) Stimmen")
    }
}

/// Umfrage eines Beitrags: Antworten zum Antippen, nach der Stimme (bzw. am Ende, beim Verfasser) mit Anteilen.
struct FeedPollView: View {
    let item: FeedItem
    let poll: FeedPoll
    /// Eigene Umfrage: „Stimmen ansehen“ (die Zahl der Stimmen antippen).
    var showVoters: (() -> Void)?
    @State private var confirmEnd = false
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let chosen = Set(FeedRules.chosen(item.myVote))
        let total = FeedRules.voters(item.pollCounts, voters: item.pollVoters, multi: poll.multi)
        VStack(alignment: .leading, spacing: 6) {
            Label {
                Text(item.pollEnded ? "Umfrage beendet" : poll.multi ? "Umfrage · Mehrfachauswahl" : "Umfrage")
            } icon: {
                Image(systemName: item.pollEnded ? "lock.fill" : "chart.bar.xaxis")
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(.tint)
            ForEach(poll.options.indices, id: \.self) { i in
                let share = FeedRules.share(item.pollCounts, index: i, total: poll.multi ? total : nil)
                Button { Task { await feed.vote(item, index: i) } } label: {
                    HStack(spacing: 10) {
                        Image(systemName: chosen.contains(i) ? (poll.multi ? "checkmark.square.fill" : "checkmark.circle.fill")
                                                             : (poll.multi ? "square" : "circle"))
                            .foregroundStyle(chosen.contains(i) ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                        Text(poll.options[i]).fontWeight(chosen.contains(i) ? .semibold : .regular).multilineTextAlignment(.leading)
                        Spacer(minLength: 0)
                        Text("\(Int((share * 100).rounded())) %").font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
                        Text(verbatim: "\(item.pollCounts.indices.contains(i) ? item.pollCounts[i] : 0)").font(.subheadline.weight(.medium)).monospacedDigit()
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .frame(minHeight: 44)
                    .background(alignment: .leading) {
                        GeometryReader { g in
                            Rectangle()
                                .fill(chosen.contains(i) ? AnyShapeStyle(.tint.opacity(0.25)) : AnyShapeStyle(.quaternary.opacity(0.6)))
                                .frame(width: g.size.width * share)
                        }
                        .animation(.easeOut(duration: 0.3), value: share)
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(.quaternary))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .foregroundStyle(Color.primary)
                .disabled(item.pollEnded)
                .accessibilityAddTraits(chosen.contains(i) ? .isSelected : [])
            }
            // Stimmen, darunter das Ende – daneben „Umfrage beenden“.
            let votes = Text(Self.votes(total, multi: poll.multi))
            let ends = !item.pollEnded && poll.endsAt > 0 ? Text("Endet: \(Date(timeIntervalSince1970: Double(poll.endsAt) / 1000).dayAndClock())") : nil
            let line = VStack(alignment: .leading, spacing: 2) {
                if let showVoters, total > 0 {
                    Button(action: showVoters) { votes.underline() }
                        .buttonStyle(.borderless)
                        .accessibilityHint("Stimmen ansehen")
                } else {
                    votes
                }
                ends
            }
            HStack(alignment: .top, spacing: 8) {
                line
                Spacer(minLength: 0)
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
    /// Erwähnungen im Kommentar (nach „@“ aus den Followern gewählt, wie im Composer).
    @State private var mentions: [Mention] = []
    @State private var caret = 0
    /// „Antworten“: das Feld bekommt den Fokus.
    @State private var focus = 0
    @State private var answering: FeedItem?
    @State private var sending = false
    @State private var failed = false
    /// Büroklammer: Kommentar mit Fotos oder Video im großen Editor – Text und Bezug gehen mit.
    @State private var composing: FeedSeed?
    /// Rollen: bekannte Zahl der Kommentare, sichtbare Zeilen, gerade selbst kommentiert.
    @State private var scroll = CommentScroll()
    private var feed: FeedModel { FeedModel.shared }

    private final class CommentScroll {
        var known = -1
        var visible = Set<String>()
        var own = false
    }

    var body: some View {
        ScrollViewReader { proxy in
            list
                .onChange(of: comments.map(\.id)) { old, new in follow(old, new, proxy) }
                // Antwort auf einen Kommentar: Er steht über dem Eingabefeld, damit man sieht, worauf man antwortet; sonst die letzten.
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidShowNotification)) { _ in
                    guard composing == nil, let id = answering?.id ?? comments.last?.id else { return }
                    withAnimation { proxy.scrollTo(id, anchor: .bottom) }
                }
                .onChange(of: answering?.id) { _, id in
                    guard let id else { return }
                    Task {
                        try? await Task.sleep(for: .milliseconds(80))
                        withAnimation { proxy.scrollTo(id, anchor: .bottom) }
                    }
                }
                .task(id: loaded ? feed.jump : nil) { await jump(proxy) }
        }
    }

    /// Neuer Kommentar (eben abgeschickt oder eingetroffen, während das Ende zu sehen ist): dorthin rollen.
    private func follow(_ old: [String], _ new: [String], _ proxy: ScrollViewProxy) {
        let grew = scroll.known >= 0 && new.count > scroll.known
        let atEnd = old.last.map(scroll.visible.contains) ?? true
        scroll.known = new.count
        guard let last = new.last, scroll.own || (grew && atEnd) else { return }
        scroll.own = false
        withAnimation { proxy.scrollTo(last, anchor: .bottom) }
    }

    /// Aus einer Benachrichtigung: zum gemeinten Kommentar, sobald er geladen ist, bzw. ohne ihn an den Anfang.
    private func jump(_ proxy: ScrollViewProxy) async {
        guard loaded, let jump = feed.jump, jump.post == ref else { return }
        defer { if feed.jump == jump { feed.jump = nil } }
        guard let target = jump.item else {
            if let item { proxy.scrollTo(item.id, anchor: .top) }
            return
        }
        for _ in 0..<25 {
            if let id = comments.first(where: { $0.ref == target })?.id {
                try? await Task.sleep(for: .milliseconds(60))
                withAnimation { proxy.scrollTo(id, anchor: .top) }
                return
            }
            guard (try? await Task.sleep(for: .milliseconds(200))) != nil else { return }
        }
    }

    /// Text des Kommentars, auf den [comment] antwortet (nil = liegt hier nicht vor).
    private func quoted(_ comment: FeedItem) -> String? {
        comment.quote.flatMap { q in comments.first { $0.ref == q }?.text }?.replacingOccurrences(of: "\n", with: " ")
    }

    private var list: some View {
        List {
            if let item {
                FeedCard(item: item, detail: true).id(item.id)
                Section("Kommentare") {
                    if comments.isEmpty {
                        Text("Noch keine Kommentare.").foregroundStyle(.secondary)
                    }
                    ForEach(comments) { comment in
                        VStack(alignment: .leading, spacing: 2) {
                            FeedCard(item: comment, detail: true, quotedText: quoted(comment))
                            Button("Antworten") {
                                answering = comment
                                focus += 1
                            }
                            .buttonStyle(.borderless)
                            .font(.caption)
                        }
                        .id(comment.id)
                        .onAppear { scroll.visible.insert(comment.id) }
                        .onDisappear { scroll.visible.remove(comment.id) }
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
        // Beitrag offen: Benachrichtigungen dazu sind gesehen (Notifications/NotificationCleanup.swift).
        .task(id: ref.id) { NotificationCleanup.feedPostOpened(ref.id) }
        .task(id: feed.revision) {
            item = await feed.item(ref)
            comments = await feed.comments(ref)
            loaded = true
        }
        .safeAreaInset(edge: .bottom) {
            if item != nil { commentBar }
        }
        .sheet(item: $composing) { seed in
            FeedComposerView(seed: seed) {
                draft = ""
                mentions = []
                answering = nil
            }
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
            if let query = MentionEditing.query(draft, cursor: caret, mentions: mentions) {
                MentionSuggestions(query: query) { person, name in
                    let inserted = MentionEditing.insert(draft, mentions: mentions, query: query, id: person.key, name: name)
                    mentions = inserted.mentions
                    caret = inserted.caret
                    draft = inserted.text
                }
                .buttonStyle(.borderless)
            }
            GlassGroup(spacing: 8) {
                HStack(alignment: .bottom, spacing: 8) {
                    Button { attach() } label: {
                        Image(systemName: "plus").font(.title3.weight(.medium)).frame(width: 44, height: 44).glassSurface(Circle(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Fotos oder Video hinzufügen")
                    .accessibilityIdentifier("feed.comment.attach")
                    MentionTextView(text: $draft, mentions: $mentions, caret: $caret, minHeight: 36, maxHeight: 120, identifier: "feed.comment",
                                    focusToken: focus)
                        .padding(.horizontal, 12)
                        .overlay(alignment: .leading) {
                            if draft.isEmpty {
                                Text("Kommentar schreiben …").foregroundStyle(.secondary).padding(.horizontal, 12).allowsHitTesting(false)
                            }
                        }
                        .padding(.vertical, 4)
                        .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous), interactive: true)
                    let empty = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    Button { send() } label: {
                        Image(systemName: "arrow.up").font(.headline).foregroundStyle(empty ? AnyShapeStyle(.secondary) : AnyShapeStyle(MeshTheme.onAccent))
                            .frame(width: 44, height: 44)
                            .glassSurface(Circle(), tint: empty ? nil : MeshTheme.accent, interactive: true)
                    }
                    .buttonStyle(.plain)
                    .disabled(sending || empty)
                    .accessibilityLabel("Kommentieren")
                    .accessibilityIdentifier("feed.comment.send")
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }

    private func attach() {
        guard let item else { return }
        composing = FeedSeed(text: draft, mentions: mentions,
                             reply: FeedSeed.Reply(ref: ref, quote: answering?.ref, author: item.mine ? AppModel.shared.myName : item.authorName))
    }

    private func send() {
        let (text, spans) = MentionEditing.trimmed(draft, mentions, maxLength: FeedRules.maxText)
        let quote = answering?.ref
        sending = true
        Task {
            scroll.own = true
            if await feed.post(text: text, reply: ref, quote: quote, mentions: spans) {
                draft = ""
                mentions = []
                answering = nil
            } else {
                scroll.own = false
                failed = true
            }
            sending = false
        }
    }
}

/// Feed eines Kontos: Folgen, Ausblenden und seine Beiträge.
struct FeedProfileView: View {
    let key: String
    @Environment(\.feedOpen) private var feedOpen
    @State private var contact: FeedContact?
    @State private var followLink = false
    @State private var posts: [FeedItem] = []
    @State private var name = ""
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let person = feed.person(key)
        let following = person?.following ?? FeedPerson.Following.none
        List {
            Section {
                // Bild und Name führen wie im Chat zur Info des Kontakts.
                Button { contact = FeedContact(key: key, name: name) } label: {
                    HStack(spacing: 14) {
                        AvatarView(key: key, name: name, size: 64)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(key == feed.myKey ? String(localized: "Du") : name).font(.title3.bold())
                            if key == feed.myKey {
                                Text(String(localized: "\(feed.followers.count) Follower") + " · " + String(localized: "folgt \(feed.following.count)")).font(.subheadline).foregroundStyle(.secondary)
                            } else if person?.follower == true {
                                Text("Folgt dir").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(key == feed.myKey || !feed.contacts.contains(key))
                if key == feed.myKey {
                    Button { feed.open(.people, sheet: feedOpen) } label: { Label("Personen", systemImage: "person.2") }
                        .accessibilityIdentifier("feed.profile.people")
                    Button { followLink = true } label: { Label("„Folge mir“-Link", systemImage: "qrcode") }
                        .accessibilityIdentifier("feed.profile.link")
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
        .feedContactInfo($contact)
        .sheet(isPresented: $followLink) { FeedFollowLinkSheet() }
        // Feed des Kontos offen: „folgt dir jetzt“, Folge-Anfrage und „angenommen“ sind gesehen.
        .task(id: key) { NotificationCleanup.feedPersonOpened(key) }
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
