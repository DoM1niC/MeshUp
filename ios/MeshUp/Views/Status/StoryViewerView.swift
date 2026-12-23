import MeshUpCore
import SwiftUI

/// Betrachter für Status (StoryViewerScreen der App): Fortschrittsbalken, Fotos und Texte je 6 s. Tippen links/rechts blättert, halten
/// hält an, nach unten wischen schließt, zur Seite wischen springt zum nächsten bzw. vorigen Kontakt; Fotos zoomen mit zwei Fingern und
/// federn zurück. Nach dem letzten Status geht es mit dem nächsten Kontakt aus der Liste weiter. Fremde: ansehen (gesehen), liken,
/// antworten – auch mit schnellen Reaktionen, die als Text gehen –, teilen, speichern (wenn erlaubt), stummschalten. Eigene: wer
/// angesehen bzw. geliket hat, teilen, löschen.
struct StoryViewerView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var authors: StoryAuthors
    @State private var index = 0
    @State private var progress: Double = 0
    @State private var image: UIImage?
    @State private var liked = false
    @State private var reply = ""
    @State private var viewers: [StoryViewer] = []
    /// Eigener, im Netz geposteter Status: über welche Nummer (nur bei mehreren).
    @State private var account: String?
    @State private var showViewers = false
    @State private var showShare = false
    @State private var confirmDelete = false
    @State private var confirmMute = false
    @State private var showMenu = false
    /// Gedrückt halten hält an; Loslassen läuft weiter, ohne zu blättern (StoryTaps.kt).
    @State private var holding = false
    @State private var heldAt: Date?
    @State private var showForward = false
    /// Nach unten ziehen: so weit ist die Seite schon unten.
    @State private var dragY: CGFloat = 0
    @State private var zoom: CGFloat = 1
    @State private var zoomAnchor = UnitPoint.center
    /// „×“ an der Linkvorschau über Foto bzw. Video: ausgeblendet, bis der Status das nächste Mal gezeigt wird (StoryViewerScreen).
    @State private var linkHidden = false
    @FocusState private var replyFocused: Bool
    /// Erwähnte im aktuellen Status (Status/StoryMentionText.swift) und die geöffnete Kontakt-Info.
    @State private var mentionPeople = StoryMentionPeople()
    @State private var mentionContact: StoryMentionTarget?
    /// Bis zu welchem eigenen Status (createdAt) ich sie auf diesem Gerät schon gesehen habe (OwnStorySeen).
    @AppStorage(StoryViewerView.ownSeenKey) private var ownSeenUpTo = 0

    private static let ownSeenKey = "status.ownSeenUpTo"

    init(target: StatusModel.ViewerTarget) {
        _authors = State(initialValue: StoryAuthors(current: target.author, past: target.past, next: target.next))
        _index = State(initialValue: Self.startIndex(target.author, start: target.start))
    }

    private var status: StatusModel { StatusModel.shared }
    private var nets: NetworksModel { NetworksModel.shared }
    private var author: String { authors.current }
    private var stories: [Story] { status.stories(of: author) }
    private var current: Story? { stories.indices.contains(index) ? stories[index] : nil }
    private var mine: Bool { author == AppModel.shared.myKey }
    private var name: String { AppModel.shared.name(of: author) }
    private var paused: Bool {
        replyFocused || showViewers || showShare || confirmDelete || confirmMute || showMenu || holding || showForward || mentionContact != nil
            || dragY > 0 || zoom > 1 || scenePhase != .active
    }
    /// Heller Textstatus (etwa Gelb aus WhatsApp): Schrift und Symbole dunkel (StoryChrome.of) – beim Antworten ist er abgedunkelt.
    private var onLight: Bool { current.map { $0.kind == StoryKind.text && StoryContrast.isLight($0.background) } == true && !replyFocused }
    private var ink: Color { onLight ? .storyInk(on: current?.background ?? 0) : .white }

    var body: some View {
        ZStack {
            Color.black.opacity(dragY > 0 ? max(0.2, 1 - dragY / 500) : 1).ignoresSafeArea()
            if let story = current {
                GeometryReader { geo in
                    ZStack {
                        page(story)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .overlay { if replyFocused { Color.black.opacity(0.55).allowsHitTesting(false) } }
                            .ignoresSafeArea()
                        VStack(spacing: 0) {
                            header(story)
                            Spacer(minLength: 0)
                            bottom(story)
                        }
                        .opacity(zoom > 1 ? 0 : 1)
                    }
                    .contentShape(Rectangle())
                    .gesture(taps(width: geo.size.width))
                    .simultaneousGesture(hold)
                    .simultaneousGesture(swipe)
                    .simultaneousGesture(pinch, including: story.kind == StoryKind.image ? .all : .subviews)
                }
                .clipShape(RoundedRectangle(cornerRadius: dragY > 0 ? 28 : 0, style: .continuous))
                .scaleEffect(1 - min(dragY, 400) / 2500)
                .offset(y: dragY)
            }
        }
        .animation(.easeOut(duration: 0.2), value: replyFocused)
        .animation(.easeOut(duration: 0.2), value: zoom > 1)
        .presentationBackground(.clear)
        .preferredColorScheme(onLight ? .light : .dark)
        .chatNotices(bottom: 120)
        // Solange die Status laufen, bleibt das Display an.
        .onChange(of: paused, initial: true) { _, p in UIApplication.shared.isIdleTimerDisabled = !p }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: stories.map(\.id)) { _, ids in
            // Gelöscht bzw. abgelaufen: weiter mit dem nächsten, ohne Status zum nächsten Kontakt bzw. zu.
            if ids.isEmpty { nextAuthor() } else if index >= ids.count { index = ids.count - 1 }
        }
        .task(id: current?.id) { await show() }
        .task(id: current.map { $0.id + $0.mentions.map(\.id).joined() }) { await mentionPeople.load(current) }
        // Neue Aufrufe und Likes, während der eigene Status offen ist.
        .onChange(of: status.revision) { Task { await loadViewers() } }
        // Erwähnung antippen: Kontakt-Info (nur gespeicherte Kontakte); Links öffnet das System.
        .mentionTaps { key in if mentionPeople.openable(key) { mentionContact = StoryMentionTarget(key: key) } }
        .sheet(item: $mentionContact) { t in
            ContactInfoView(key: t.key, name: AppModel.shared.name(of: t.key),
                            verified: AppModel.shared.chats.first { $0.id == t.key }?.contact.verified ?? false) { dismiss() }
                .environment(AppModel.shared)
        }
        .sheet(isPresented: $showViewers) {
            // Antippen eines Betrachters öffnet den Chat mit ihm (wie WhatsApp).
            StoryViewersSheet(viewers: viewers) { key in
                showViewers = false
                openChat(with: key)
            }
        }
        .sheet(isPresented: $showShare) { if let story = current { StoryShareSheet(storyId: story.id, own: mine) } }
        .sheet(isPresented: $showForward) { if let story = current { StoryForwardSheet(story: story).environment(AppModel.shared) } }
        .confirmationDialog(deleteText, isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) {
                if let story = current { Task { await status.delete(story.id) } }
            }
        }
        .confirmationDialog(status.muted.contains(author) ? "Stummschaltung für \(name) aufheben?" : "Status von \(name) stummschalten?",
                            isPresented: $confirmMute, titleVisibility: .visible) {
            Button(status.muted.contains(author) ? "Stummschaltung aufheben" : "Stummschalten") {
                let author = author
                let muted = status.muted.contains(author)
                Task { await status.setMuted(author, !muted) }
            }
        } message: {
            Text(status.muted.contains(author)
                 ? "Neue Status von \(name) erscheinen wieder oben in der Liste."
                 : "Neue Status von \(name) erscheinen nicht mehr oben in der Liste. Ansehen kannst du sie weiterhin.")
        }
    }

    /// Im Netz gepostet: dort mit löschen – geht das gerade nicht, nur in MeshUp, mit Hinweis.
    private var deleteText: String {
        guard let story = current, let link = nets.storyLinks[story.id], let net = nets.storyNetwork(story.id) else {
            return String(localized: "Dieses Status-Update bei allen löschen, die es bekommen haben?")
        }
        return nets.statusTargets.contains { $0.network == link.network }
            ? String(localized: "Diesen Status auch bei \(net) löschen?")
            : String(localized: "\(net) ist gerade nicht erreichbar. Den Status nur in MeshUp entfernen? Bei \(net) bleibt er bestehen.")
    }

    // ---------------------------------------------------------------- Gesten

    private func taps(width: CGFloat) -> some Gesture {
        SpatialTapGesture().onEnded { tap in
            if holding || heldAt.map({ Date().timeIntervalSince($0) < 0.5 }) == true {
                // Loslassen nach dem Halten blättert nicht.
                holding = false
            } else if replyFocused {
                replyFocused = false
            } else if tap.location.x < width / 3 {
                previous()
            } else {
                next()
            }
        }
    }

    private var hold: some Gesture {
        LongPressGesture(minimumDuration: 0.25, maximumDistance: 40)
            .sequenced(before: DragGesture(minimumDistance: 0))
            .onChanged { value in if case .second(true, _) = value { holding = true } }
            .onEnded { _ in
                if holding { heldAt = Date() }
                holding = false
            }
    }

    private var swipe: some Gesture {
        DragGesture(minimumDistance: 16)
            .onChanged { value in
                guard !replyFocused, zoom == 1 else { return }
                let t = value.translation
                if dragY > 0 || (t.height > 0 && t.height > abs(t.width)) { dragY = max(0, t.height) }
            }
            .onEnded { value in
                let t = value.translation
                if dragY > 0 {
                    if dragY > 110 || value.predictedEndTranslation.height > 320 { return dismiss() }
                    withAnimation(.spring(duration: 0.3)) { dragY = 0 }
                } else if zoom == 1, replyFocused {
                    if t.height > 40 { replyFocused = false }
                } else if zoom == 1, abs(t.width) > 60, abs(t.width) > abs(t.height) * 1.5 {
                    if t.width < 0 { nextAuthor() } else { previousAuthor() }
                }
            }
    }

    private var pinch: some Gesture {
        MagnifyGesture()
            .onChanged { value in
                if zoom == 1 { zoomAnchor = value.startAnchor }
                zoom = min(4, max(1, value.magnification))
            }
            .onEnded { _ in withAnimation(.spring(duration: 0.35)) { zoom = 1 } }
    }

    // ---------------------------------------------------------------- Seite

    @ViewBuilder
    private func page(_ story: Story) -> some View {
        switch story.kind {
        case StoryKind.text:
            TextStoryView(text: story.text ?? "", background: story.background, font: story.font, textScale: story.textScale,
                          rich: { StoryMentionText.attributed(story, people: mentionPeople.people, myKey: AppModel.shared.myKey, color: .storyInk(on: story.background), font: $0) })
        default:
            ZStack {
                if let image {
                    Image(uiImage: image).resizable().scaledToFit().scaleEffect(zoom, anchor: zoomAnchor)
                } else if story.hasImage {
                    ProgressView().tint(.white)
                }
                // Video: abspielen, sobald die Datei da ist (Status/StoryVideo.swift).
                if story.kind == StoryKind.video { StoryVideoView(story: story, paused: paused, progress: $progress) { next() } }
            }
        }
    }

    /// Verlauf hinter Kopf bzw. Fuß: über Fotos und Videos kräftiger, auf Textstatus dezent, auf hellen keiner.
    private func scrim(_ story: Story, top: Bool) -> some View {
        let strength = onLight ? 0 : story.kind == StoryKind.text ? 0.3 : 0.55
        return LinearGradient(colors: [.black.opacity(strength), .clear], startPoint: top ? .top : .bottom, endPoint: top ? .bottom : .top)
            .ignoresSafeArea()
            .allowsHitTesting(false)
    }

    private func header(_ story: Story) -> some View {
        VStack(spacing: 10) {
            HStack(spacing: 3) {
                ForEach(Array(stories.enumerated()), id: \.element.id) { i, _ in
                    GeometryReader { geo in
                        Capsule().fill(ink.opacity(onLight ? 0.2 : 0.4))
                            .overlay(alignment: .leading) {
                                Capsule().fill(ink).frame(width: geo.size.width * (i < index ? 1 : i == index ? progress : 0))
                            }
                    }
                    .frame(height: 3)
                }
            }
            HStack(spacing: 10) {
                // Kopf antippen: Chat mit dem Verfasser (eigene: nichts).
                Button { openChat(with: author) } label: { title(story) }
                    .buttonStyle(.plain)
                    .disabled(mine)
                    .accessibilityHint(mine ? Text(verbatim: "") : Text("Chat öffnen"))
                    .accessibilityIdentifier("story.author")
                Spacer(minLength: 0)
                GlassGroup(spacing: 8) {
                    HStack(spacing: 8) {
                        if story.kind == StoryKind.video { StorySoundButton().modifier(StoryChromeButton()) }
                        menu(story).modifier(StoryChromeButton())
                        Button { dismiss() } label: { Image(systemName: "xmark") }
                            .modifier(StoryChromeButton())
                            .accessibilityLabel("Schließen")
                            .accessibilityIdentifier("story.close")
                    }
                }
            }
        }
        .foregroundStyle(ink)
        .padding(.horizontal, 12)
        .padding(.top, 8)
        .padding(.bottom, 24)
        .background { scrim(story, top: true) }
    }

    private func title(_ story: Story) -> some View {
        HStack(spacing: 10) {
            AvatarView(key: author, name: name, size: 38)
            VStack(alignment: .leading, spacing: 0) {
                Text(mine ? String(localized: "Mein Status") : name).font(.subheadline.bold()).lineLimit(1)
                HStack(spacing: 6) {
                    Text(Date(timeIntervalSince1970: Double(story.createdAt) / 1000), format: .relative(presentation: .named))
                    // Status aus einem Netz: „über WhatsApp“ bzw. eigener „In WhatsApp gepostet“, bei mehreren Nummern mit der Nummer.
                    if let net = nets.storyNetwork(story.id) {
                        if !mine { Text(NetText.via(net)) } else if let account { Text("In \(net) gepostet · \(account)") } else { Text("In \(net) gepostet") }
                    } else if mine, let sent = nets.storySends[story.id] {
                        Text("Auch auf \(sent.formatted(.list(type: .and)))")
                    }
                }
                .font(.caption)
                .lineLimit(1)
                .opacity(0.85)
            }
            .shadow(color: .black.opacity(onLight ? 0 : 0.6), radius: 3, y: 1)
        }
        .contentShape(Rectangle())
    }

    /// Menü als Dialog – solange er offen ist, steht der Status.
    private func menu(_ story: Story) -> some View {
        Button { showMenu = true } label: { Image(systemName: "ellipsis") }
            .accessibilityLabel("Menü")
            .accessibilityIdentifier("story.menu")
            .confirmationDialog("Status", isPresented: $showMenu) {
                // Speichern und als Foto bzw. Video weiterleiten: eigene immer, fremde nur, wenn der Verfasser es erlaubt (noSave).
                if mine || !story.noSave {
                    Button("Speichern") { save(story) }
                    Button("Weiterleiten") { showForward = true }
                }
                // Status aus einem Netz lassen sich nicht in MeshUp-Chats teilen (die Empfänger haben ihn nicht).
                if !author.isNetChat && nets.storyLinks[story.id] == nil {
                    Button("In Chat teilen") { showShare = true }
                }
                if mine {
                    Button("Löschen", role: .destructive) { confirmDelete = true }
                } else {
                    Button("Chat öffnen") { openChat(with: author) }
                    Button(status.muted.contains(author) ? "Stummschaltung aufheben" : "Stummschalten") { confirmMute = true }
                }
            }
    }

    /// Linkvorschau, Bildunterschrift und darunter Antwortfeld bzw. Aufrufe – auf einem Verlauf, der nach oben ausläuft.
    private func bottom(_ story: Story) -> some View {
        VStack(spacing: 12) {
            // Über dem Foto bzw. Video blendet „×“ sie aus (am Status ändert sich nichts).
            if let link = story.link, !linkHidden {
                LinkCard(link: link)
                    .overlay(alignment: .topTrailing) {
                        if story.kind != StoryKind.text {
                            Button { linkHidden = true } label: {
                                Image(systemName: "xmark.circle.fill").font(.title2).symbolRenderingMode(.palette)
                                    .foregroundStyle(.white, .black.opacity(0.55))
                            }
                            .padding(6)
                            .accessibilityLabel("Linkvorschau ausblenden")
                            .accessibilityIdentifier("story.link.hide")
                        }
                    }
                    .padding(.horizontal, 24)
            }
            if story.kind != StoryKind.text, let caption = story.text, !caption.isEmpty {
                Text(StoryMentionText.attributed(story, people: mentionPeople.people, myKey: AppModel.shared.myKey) { w in w.map { Font.body.weight($0) } ?? .body })
                    .accessibilityIdentifier("story.caption")
                    .foregroundStyle(.white)
                    .tint(.white)
                    .shadow(color: .black.opacity(0.6), radius: 3, y: 1)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 24)
                    .frame(maxWidth: .infinity)
            }
            footer(story)
        }
        .padding(.top, 40)
        .background { scrim(story, top: false) }
    }

    @ViewBuilder
    private func footer(_ story: Story) -> some View {
        if mine {
            // Aufrufe und Likes wie bei WhatsApp; Antippen zeigt, von wem.
            let likes = viewers.filter(\.liked).count
            Button { showViewers = true } label: {
                HStack(spacing: 14) {
                    Label(StoryViewersSheet.views(viewers.count), systemImage: "eye")
                    if likes > 0 {
                        Label { Text(verbatim: "\(likes)") } icon: { Image(systemName: "heart.fill").foregroundStyle(.red) }
                            .accessibilityLabel(StoryViewersSheet.likes(likes))
                    }
                }
                .font(.subheadline.bold())
                .foregroundStyle(ink)
                .padding(.horizontal, 18)
                .padding(.vertical, 11)
                .glassSurface(Capsule(), interactive: true)
                .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .padding(.bottom, 14)
            .accessibilityIdentifier("story.viewers")
        } else {
            VStack(spacing: 14) {
                // Schnelle Antworten beim Antworten, über der Tastatur.
                if replyFocused {
                    HStack(spacing: 18) {
                        ForEach(StoryRules.quickReactions, id: \.self) { e in
                            Button(e) { send(e, story) }.font(.system(size: 34))
                        }
                    }
                    .transition(.scale(scale: 0.8).combined(with: .opacity))
                }
                GlassGroup(spacing: 10) {
                    HStack(alignment: .bottom, spacing: 10) {
                        TextField("Antworten", text: $reply, axis: .vertical)
                            .lineLimit(1...4)
                            .focused($replyFocused)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 11)
                            .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous), interactive: true)
                            .accessibilityIdentifier("story.reply")
                        if !reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            Button { send(reply, story) } label: {
                                Image(systemName: "arrow.up").font(.headline).foregroundStyle(MeshTheme.onAccent).frame(width: 44, height: 44)
                                    .glassSurface(Circle(), tint: MeshTheme.accent, interactive: true)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Senden")
                        } else if !author.isNetChat {
                            // Status aus einem Netz kennen keine Likes.
                            likeButton(story)
                        }
                    }
                }
            }
            .foregroundStyle(ink)
            .padding(.horizontal, 12)
            .padding(.bottom, 10)
            // Neben Feld und Herz tippen blättert nicht.
            .contentShape(Rectangle())
            .onTapGesture {}
        }
    }

    private func likeButton(_ story: Story) -> some View {
        Button {
            let now = !liked
            liked = now
            Task { await status.setLiked(story.id, now) }
        } label: {
            Image(systemName: liked ? "heart.fill" : "heart").font(.title3).foregroundStyle(liked ? .red : ink)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 44, height: 44)
                .glassSurface(Circle(), interactive: true)
        }
        .buttonStyle(.plain)
        .sensoryFeedback(.impact(weight: .light), trigger: liked) { _, now in now }
        .accessibilityLabel(liked ? "Geliket" : "Gefällt mir")
        .accessibilityIdentifier("story.like")
    }

    // ---------------------------------------------------------------- Ablauf

    /// Erste Seite: der gewünschte Status, sonst der erste noch nicht angesehene – bei eigenen der erste, den ich hier noch nicht hatte.
    private static func startIndex(_ author: String, start: String? = nil) -> Int {
        let stories = StatusModel.shared.stories(of: author)
        if let start, let i = stories.firstIndex(where: { $0.id == start }) { return i }
        if author == AppModel.shared.myKey {
            return StoryLists.firstUnseen(own: stories, seenUpTo: Int64(UserDefaults.standard.integer(forKey: ownSeenKey)))
        }
        return stories.firstIndex { !$0.viewed } ?? 0
    }

    /// Seite zeigen: Bild laden, als angesehen melden, dann 6 s laufen lassen (angehalten, solange man antwortet oder ein Menü
    /// offen ist) und weiterblättern.
    private func show() async {
        guard let story = current else { return }
        progress = 0
        image = nil
        linkHidden = false
        zoom = 1
        viewers = []
        account = nil
        if story.hasImage { image = await status.image(story.id) }
        if Task.isCancelled { return }
        if mine {
            ownSeenUpTo = max(ownSeenUpTo, Int(story.createdAt))
            await loadViewers()
            account = await status.netAccount(story.id)
        } else {
            liked = await status.liked(story.id)
            await status.markViewed(story.id)
        }
        // Videos treiben den Balken selbst und blättern am Ende weiter.
        if story.kind == StoryKind.video { return }
        // Foto aus einem Netz, das als Angebot kam: jetzt holen – bis dahin die Vorschau.
        var full = story.kind == StoryKind.image && story.file != nil
        if full { await AppModel.shared.messenger?.loadStoryFile(story.id) }
        let step = 0.05
        var ticks = 0
        while progress < 1 {
            try? await Task.sleep(nanoseconds: UInt64(step * 1_000_000_000))
            if Task.isCancelled { return }
            ticks += 1
            if full, ticks % 8 == 0, let url = await AppModel.shared.messenger?.storyVideoURL(story.id) {
                full = false
                if let loaded = await Task.detached(operation: { UIImage(contentsOfFile: url.path) }).value, !Task.isCancelled { image = loaded }
            }
            if !paused { progress = min(1, progress + step * 1000 / Double(StoryRules.imageShowMs)) }
        }
        next()
    }

    private func loadViewers() async {
        guard mine, let id = current?.id else { return }
        let list = await status.viewers(id)
        if id == current?.id { viewers = list }
    }

    private func hasStories(_ key: String) -> Bool { !status.stories(of: key).isEmpty }

    private func next() {
        if index + 1 < stories.count { index += 1 } else { nextAuthor() }
    }

    private func previous() {
        if index > 0 { index -= 1 } else { previousAuthor() }
    }

    private func nextAuthor() {
        guard let to = authors.forward(hasStories) else { return dismiss() }
        go(to, index: Self.startIndex(to.current))
    }

    /// Auf dem ersten Status zum vorigen Kontakt, dort beim letzten; gibt es keinen, von vorn.
    private func previousAuthor() {
        guard let to = authors.backward(hasStories) else {
            progress = 0
            return
        }
        go(to, index: max(0, status.stories(of: to.current).count - 1))
    }

    private func go(_ to: StoryAuthors, index i: Int) {
        reply = ""
        replyFocused = false
        authors = to
        index = i
    }

    /// Chat mit dem Verfasser bzw. einem Betrachter; der Betrachter schließt dabei.
    private func openChat(with key: String) {
        guard key.isNetChat else {
            AppModel.shared.pendingChat = key
            StatusModel.shared.tab = .chats
            return dismiss()
        }
        // Kontakt im Netz: sein Einzelchat dort (legt die Bridge notfalls an).
        Task {
            guard let chat = await nets.directChat(with: key) else {
                ChatManage.shared.show(String(localized: "Chat lässt sich nicht öffnen"))
                return
            }
            AppModel.shared.pendingChat = chat
            StatusModel.shared.tab = .chats
            dismiss()
        }
    }

    /// Speichern läuft weiter, auch wenn der Betrachter schon zu ist (ein Video auf Abruf kann noch laden).
    private func save(_ story: Story) {
        Task {
            let result = await StoryKeep.save(story) {
                ChatManage.shared.show(String(localized: "Lädt noch – wird gespeichert, sobald es da ist"))
            }
            switch result {
            case .saved: ChatManage.shared.show(String(localized: "Gespeichert"))
            case .notLoaded: ChatManage.shared.show(String(localized: "Der Status ließ sich nicht laden und wurde nicht gespeichert"))
            case .failed: ChatManage.shared.show(String(localized: "Speichern nicht möglich"))
            }
        }
    }

    private func send(_ text: String, _ story: Story) {
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !body.isEmpty else { return }
        reply = ""
        replyFocused = false
        Task {
            let ok = await status.reply(story.id, text: body)
            ChatManage.shared.show(ok ? String(localized: "Antwort gesendet") : String(localized: "Antwort nicht gesendet"))
        }
    }
}

/// Runder Knopf im Kopf des Betrachters.
private struct StoryChromeButton: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.body.weight(.semibold))
            .buttonStyle(StoryChromeStyle())
    }

    private struct StoryChromeStyle: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label
                .frame(width: 40, height: 40)
                .glassSurface(Circle(), interactive: true)
                .contentShape(Circle())
                .opacity(configuration.isPressed ? 0.7 : 1)
        }
    }
}

/// Wer einen eigenen Status angesehen bzw. geliket hat – oben die Zahlen, MeshUp-Kontakte und Betrachter aus einem Netz gemischt.
struct StoryViewersSheet: View {
    let viewers: [StoryViewer]
    var openChat: (String) -> Void = { _ in }
    @Environment(\.dismiss) private var dismiss

    static func views(_ n: Int) -> String { n == 1 ? String(localized: "1 Aufruf") : String(localized: "\(n) Aufrufe") }
    static func likes(_ n: Int) -> String { n == 1 ? String(localized: "Gefällt 1 Person") : String(localized: "Gefällt \(n) Personen") }

    var body: some View {
        let likes = viewers.filter(\.liked).count
        NavigationStack {
            List {
                if !AccountModel.shared.privacy.readReceipts {
                    Text("Lesebestätigungen sind aus – deshalb siehst du keine Aufrufe.").foregroundStyle(.secondary)
                } else if viewers.isEmpty {
                    Text("Noch keine Aufrufe").foregroundStyle(.secondary)
                } else {
                    ForEach(viewers) { v in
                        Button { openChat(v.viewer) } label: { row(v) }
                            .buttonStyle(.plain)
                            .accessibilityHint("Chat öffnen")
                    }
                }
            }
            .navigationTitle("Angesehen von")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    HStack(spacing: 12) {
                        Label { Text(verbatim: "\(viewers.count)") } icon: { Image(systemName: "eye") }
                            .accessibilityLabel(Self.views(viewers.count))
                        if likes > 0 {
                            Label { Text(verbatim: "\(likes)") } icon: { Image(systemName: "heart.fill").foregroundStyle(.red) }
                                .accessibilityLabel(Self.likes(likes))
                        }
                    }
                    .labelStyle(.titleAndIcon)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize()
                }
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func row(_ v: StoryViewer) -> some View {
        HStack(spacing: 12) {
            AvatarView(key: v.viewer, name: AppModel.shared.name(of: v.viewer), size: 40)
            VStack(alignment: .leading, spacing: 1) {
                Text(AppModel.shared.name(of: v.viewer))
                if let net = NetworksModel.shared.networkName(ofGhost: v.viewer) {
                    Text(NetText.via(net)).font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            if v.liked { Image(systemName: "heart.fill").foregroundStyle(.red).accessibilityLabel("Gefällt mir") }
            Text(Date(timeIntervalSince1970: Double(v.viewedAt) / 1000), format: .dateTime.hour().minute())
                .font(.caption).foregroundStyle(.secondary)
        }
        .contentShape(Rectangle())
    }
}

/// Status in Chats teilen (SharedStories): Die Nachricht trägt nur die ID – die Vorschau sieht nur, wer den Status selbst hat.
struct StoryShareSheet: View {
    let storyId: String
    let own: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var selected = Set<String>()

    var body: some View {
        NavigationStack {
            List(selection: $selected) {
                Section {
                    // Nicht in anonyme Gruppen: der Status verriete die eigene Identität.
                    ForEach(AppModel.shared.chats.filter { !$0.contact.blocked && $0.group?.anonymous != true }) { chat in
                        HStack(spacing: 10) {
                            AvatarView(key: chat.contact.key, name: chat.contact.displayName, size: 32)
                            Text(chat.contact.displayName)
                        }
                        .tag(chat.contact.key)
                    }
                } footer: {
                    Text(own
                         ? "Die Vorschau im Chat sieht nur, wer deinen Status sehen darf (Status-Datenschutz) – für alle anderen ist er nicht verfügbar."
                         : "Die Vorschau im Chat sieht nur, wer diesen Status sehen darf – für alle anderen ist er nicht verfügbar. Der Status selbst wird nicht mitgeschickt.")
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Status teilen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let targets = Array(selected)
                        Task {
                            await StatusModel.shared.share(storyId, to: targets)
                            dismiss()
                        }
                    }
                    .disabled(selected.isEmpty)
                }
            }
        }
    }
}
