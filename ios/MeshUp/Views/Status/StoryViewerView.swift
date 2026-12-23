import MeshUpCore
import SwiftUI

/// Betrachter für die Status eines Verfassers (StoryViewerScreen der App): Fortschrittsbalken, Fotos und Texte je 6 s, tippen
/// links/rechts blättert. Fremde: ansehen (gesehen), liken, antworten – auch mit schnellen Reaktionen, die als Text gehen –,
/// teilen, speichern (wenn erlaubt), stummschalten. Eigene: wer angesehen bzw. geliket hat, teilen, löschen.
struct StoryViewerView: View {
    let target: StatusModel.ViewerTarget
    @Environment(\.dismiss) private var dismiss
    @State private var index = 0
    @State private var progress: Double = 0
    @State private var image: UIImage?
    @State private var liked = false
    @State private var reply = ""
    @State private var note: String?
    @State private var showViewers = false
    @State private var showShare = false
    @State private var confirmDelete = false
    @State private var confirmMute = false
    @State private var showMenu = false
    /// Gedrückt halten hält an; Loslassen läuft weiter, ohne zu blättern (StoryTaps.kt).
    @State private var holding = false
    @State private var heldAt: Date?
    @State private var showForward = false
    /// „×“ an der Linkvorschau über Foto bzw. Video: ausgeblendet, bis der Status das nächste Mal gezeigt wird (StoryViewerScreen).
    @State private var linkHidden = false
    @FocusState private var replyFocused: Bool
    /// Erwähnte im aktuellen Status (Status/StoryMentionText.swift) und die geöffnete Kontakt-Info.
    @State private var mentionPeople = StoryMentionPeople()
    @State private var mentionContact: StoryMentionTarget?

    init(target: StatusModel.ViewerTarget) {
        self.target = target
        _index = State(initialValue: Self.startIndex(target))
    }

    private var status: StatusModel { StatusModel.shared }
    private var stories: [Story] { status.stories(of: target.author) }
    private var current: Story? { stories.indices.contains(index) ? stories[index] : nil }
    private var mine: Bool { target.author == AppModel.shared.myKey }
    private var paused: Bool { replyFocused || showViewers || showShare || confirmDelete || confirmMute || showMenu || holding || showForward || mentionContact != nil }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let story = current {
                GeometryReader { geo in
                    page(story)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .contentShape(Rectangle())
                        .gesture(SpatialTapGesture().onEnded { tap in
                            if holding || heldAt.map({ Date().timeIntervalSince($0) < 0.5 }) == true {
                                // Loslassen nach dem Halten blättert nicht.
                                holding = false
                            } else if replyFocused {
                                replyFocused = false
                            } else if tap.location.x < geo.size.width / 3 {
                                previous()
                            } else {
                                next()
                            }
                        })
                        .simultaneousGesture(LongPressGesture(minimumDuration: 0.25, maximumDistance: 40)
                            .sequenced(before: DragGesture(minimumDistance: 0))
                            .onChanged { value in if case .second(true, _) = value { holding = true } }
                            .onEnded { _ in
                                if holding { heldAt = Date() }
                                holding = false
                            })
                }
                VStack(spacing: 0) {
                    header(story)
                    Spacer()
                    if let note { Text(note).font(.footnote).padding(8).background(.ultraThinMaterial, in: Capsule()).padding(.bottom, 8) }
                    footer(story)
                }
            }
        }
        .preferredColorScheme(.dark)
        .onChange(of: stories.map(\.id)) { _, ids in
            // Gelöscht bzw. abgelaufen: weiter mit dem nächsten, ohne Status zu.
            if ids.isEmpty { dismiss() } else if index >= ids.count { index = ids.count - 1 }
        }
        .task(id: current?.id) { await show() }
        .task(id: current.map { $0.id + $0.mentions.map(\.id).joined() }) { await mentionPeople.load(current) }
        // Erwähnung antippen: Kontakt-Info (nur gespeicherte Kontakte); Links öffnet das System.
        .mentionTaps { key in if mentionPeople.openable(key) { mentionContact = StoryMentionTarget(key: key) } }
        .sheet(item: $mentionContact) { t in
            ContactInfoView(key: t.key, name: AppModel.shared.name(of: t.key),
                            verified: AppModel.shared.chats.first { $0.id == t.key }?.contact.verified ?? false) { dismiss() }
                .environment(AppModel.shared)
        }
        .sheet(isPresented: $showViewers) {
            if let story = current {
                // Antippen eines Betrachters öffnet den Chat mit ihm (wie WhatsApp).
                StoryViewersSheet(storyId: story.id) { key in
                    showViewers = false
                    AppModel.shared.pendingChat = key
                    StatusModel.shared.tab = .chats
                    dismiss()
                }
            }
        }
        .sheet(isPresented: $showShare) { if let story = current { StoryShareSheet(storyId: story.id, own: mine) } }
        .sheet(isPresented: $showForward) {
            if let story = current {
                StoryForwardSheet(story: story, shown: image) { ok in
                    flash(ok ? String(localized: "Weitergeleitet") : String(localized: "Weiterleiten nicht möglich – ist das Video schon geladen?"))
                }
            }
        }
        .confirmationDialog("Dieses Status-Update bei allen löschen, die es bekommen haben?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) {
                if let story = current { Task { await status.delete(story.id) } }
            }
        }
        .confirmationDialog(status.muted.contains(target.author) ? "Stummschaltung für \(AppModel.shared.name(of: target.author)) aufheben?" : "Status von \(AppModel.shared.name(of: target.author)) stummschalten?",
                            isPresented: $confirmMute, titleVisibility: .visible) {
            Button(status.muted.contains(target.author) ? "Stummschaltung aufheben" : "Stummschalten") {
                let author = target.author
                let muted = status.muted.contains(author)
                Task { await status.setMuted(author, !muted) }
            }
        } message: {
            Text(status.muted.contains(target.author)
                 ? "Neue Status von \(AppModel.shared.name(of: target.author)) erscheinen wieder oben in der Liste."
                 : "Neue Status von \(AppModel.shared.name(of: target.author)) erscheinen nicht mehr oben in der Liste. Ansehen kannst du sie weiterhin.")
        }
    }

    // ---------------------------------------------------------------- Seite

    @ViewBuilder
    private func page(_ story: Story) -> some View {
        switch story.kind {
        case StoryKind.text:
            VStack(spacing: 12) {
                TextStoryView(text: story.text ?? "", background: story.background, font: story.font, textScale: story.textScale,
                              rich: { StoryMentionText.attributed(story, people: mentionPeople.people, myKey: AppModel.shared.myKey, font: $0) })
                    .overlay(alignment: .bottom) {
                        if let link = story.link { LinkCard(link: link).padding(.horizontal, 24).padding(.bottom, 110) }
                    }
            }
            .ignoresSafeArea()
        default:
            ZStack {
                if let image {
                    Image(uiImage: image).resizable().scaledToFit()
                } else if story.hasImage {
                    ProgressView()
                }
                // Video: abspielen, sobald die Datei da ist (Status/StoryVideo.swift).
                if story.kind == StoryKind.video { StoryVideoView(story: story, paused: paused, progress: $progress) { next() } }
                VStack {
                    Spacer()
                    // Sie liegt über dem Foto bzw. Video – „×“ blendet sie aus (am Status ändert sich nichts).
                    if let link = story.link, !linkHidden {
                        LinkCard(link: link)
                            .overlay(alignment: .topTrailing) {
                                Button { linkHidden = true } label: {
                                    Image(systemName: "xmark.circle.fill").font(.title2).symbolRenderingMode(.palette)
                                        .foregroundStyle(.white, .black.opacity(0.55))
                                }
                                .padding(6)
                                .accessibilityLabel("Linkvorschau ausblenden")
                                .accessibilityIdentifier("story.link.hide")
                            }
                            .padding(.horizontal, 24)
                    }
                    if let caption = story.text, !caption.isEmpty {
                        Text(StoryMentionText.attributed(story, people: mentionPeople.people, myKey: AppModel.shared.myKey) { w in w.map { Font.body.weight($0) } ?? .body })
                            .accessibilityIdentifier("story.caption")
                            .foregroundStyle(.white)
                            .tint(.white)
                            .multilineTextAlignment(.center)
                            .padding(10)
                            .frame(maxWidth: .infinity)
                            .background(.black.opacity(0.45))
                    }
                }
                .padding(.bottom, 110)
            }
        }
    }

    private func header(_ story: Story) -> some View {
        VStack(spacing: 10) {
            HStack(spacing: 3) {
                ForEach(Array(stories.enumerated()), id: \.element.id) { i, _ in
                    GeometryReader { geo in
                        Capsule().fill(.white.opacity(0.35))
                            .overlay(alignment: .leading) {
                                Capsule().fill(.white).frame(width: geo.size.width * (i < index ? 1 : i == index ? progress : 0))
                            }
                    }
                    .frame(height: 3)
                }
            }
            HStack(spacing: 10) {
                AvatarView(key: target.author, name: AppModel.shared.name(of: target.author), size: 36)
                VStack(alignment: .leading, spacing: 0) {
                    Text(mine ? String(localized: "Mein Status") : AppModel.shared.name(of: target.author)).font(.subheadline.bold())
                    Text(Date(timeIntervalSince1970: Double(story.createdAt) / 1000), format: .relative(presentation: .named)).font(.caption).foregroundStyle(.secondary)
                    // Status aus einem Netz: „über WhatsApp“ bzw. eigener „In WhatsApp gepostet“.
                    if let net = NetworksModel.shared.storyNetwork(story.id) {
                        Text(mine ? String(localized: "In \(net) gepostet") : NetText.via(net)).font(.caption).foregroundStyle(.secondary)
                    } else if mine, let nets = NetworksModel.shared.storySends[story.id] {
                        Text("Auch auf \(nets.formatted(.list(type: .and)))").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                menu(story)
                Button { dismiss() } label: { Image(systemName: "xmark").font(.title3) }
                    .accessibilityLabel("Schließen")
                    .accessibilityIdentifier("story.close")
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
        .padding(.top, 8)
    }

    /// Menü als Dialog – solange er offen ist, steht der Status.
    private func menu(_ story: Story) -> some View {
        Button { showMenu = true } label: {
            Image(systemName: "ellipsis").font(.title3).frame(width: 32, height: 32)
        }
        .accessibilityLabel("Menü")
        .accessibilityIdentifier("story.menu")
        .confirmationDialog("Status", isPresented: $showMenu) {
            // Status aus einem Netz lassen sich nicht in MeshUp-Chats teilen (die Empfänger haben ihn nicht).
            if !target.author.isNetChat && NetworksModel.shared.storyLinks[story.id] == nil {
                Button("In Chat teilen") { showShare = true }
            }
            // Als normales Foto bzw. Video in Chats (Status/StoryForward.swift); wie Speichern nur, wenn erlaubt.
            if mine || !story.noSave {
                Button("Weiterleiten") { showForward = true }
            }
            if story.kind == StoryKind.text && (mine || !story.noSave) {
                Button("Speichern") { flash(StoryForward.saveText(story) ? String(localized: "Gespeichert") : String(localized: "Speichern nicht möglich")) }
            }
            // Speichern nur, wenn der Verfasser es erlaubt (noSave) – eigene immer.
            if story.kind == StoryKind.image && (mine || !story.noSave), let image {
                Button("Speichern") {
                    UIImageWriteToSavedPhotosAlbum(image, nil, nil, nil)
                    flash(String(localized: "Gespeichert"))
                }
            }
            if story.kind == StoryKind.video && (mine || !story.noSave) {
                Button("Speichern") {
                    Task { flash(await StoryVideoView.save(story) ? String(localized: "Gespeichert") : String(localized: "Speichern nicht möglich")) }
                }
            }
            if mine {
                Button("Löschen", role: .destructive) { confirmDelete = true }
            } else {
                Button("Chat öffnen") {
                    let author = target.author
                    if author.isNetChat {
                        // Kontakt im Netz: sein Einzelchat dort (legt die Bridge notfalls an).
                        Task {
                            if let chat = await NetworksModel.shared.directChat(with: author) {
                                AppModel.shared.pendingChat = chat
                                StatusModel.shared.tab = .chats
                            }
                        }
                    } else {
                        AppModel.shared.pendingChat = author
                        StatusModel.shared.tab = .chats
                    }
                    dismiss()
                }
                Button(status.muted.contains(target.author) ? "Stummschaltung aufheben" : "Stummschalten") { confirmMute = true }
            }
        }
    }

    @ViewBuilder
    private func footer(_ story: Story) -> some View {
        if mine {
            Button { showViewers = true } label: {
                Label("Angesehen von", systemImage: "eye").font(.subheadline.bold())
            }
            .padding(.bottom, 24)
            .foregroundStyle(.white)
            .accessibilityIdentifier("story.viewers")
        } else {
            VStack(spacing: 10) {
                HStack(spacing: 14) {
                    ForEach(StoryRules.quickReactions, id: \.self) { e in
                        Button(e) { send(e, story) }.font(.title2)
                    }
                }
                HStack(spacing: 10) {
                    TextField("Antworten", text: $reply, axis: .vertical)
                        .lineLimit(1...4)
                        .focused($replyFocused)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 9)
                        .background(.white.opacity(0.15), in: RoundedRectangle(cornerRadius: 20))
                        .accessibilityIdentifier("story.reply")
                    if reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        // Status aus einem Netz kennen keine Likes.
                        if !target.author.isNetChat { likeButton(story) }
                    } else {
                        Button { send(reply, story) } label: { Image(systemName: "arrow.up.circle.fill").font(.title) }
                            .accessibilityLabel("Senden")
                    }
                }
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .padding(.bottom, 12)
        }
    }

    private func likeButton(_ story: Story) -> some View {
        Button {
            let now = !liked
            liked = now
            Task { await status.setLiked(story.id, now) }
        } label: {
            Image(systemName: liked ? "heart.fill" : "heart").font(.title2).foregroundStyle(liked ? .red : .white)
        }
        .accessibilityLabel(liked ? "Geliket" : "Gefällt mir")
        .accessibilityIdentifier("story.like")
    }

    // ---------------------------------------------------------------- Ablauf

    /// Erste Seite: der gewünschte Status, sonst bei Fremden der erste noch nicht angesehene.
    private static func startIndex(_ target: StatusModel.ViewerTarget) -> Int {
        let stories = StatusModel.shared.stories(of: target.author)
        if let start = target.start, let i = stories.firstIndex(where: { $0.id == start }) { return i }
        if target.author != AppModel.shared.myKey, let i = stories.firstIndex(where: { !$0.viewed }) { return i }
        return 0
    }

    /// Seite zeigen: Bild laden, als angesehen melden, dann 6 s laufen lassen (angehalten, solange man antwortet oder ein Menü
    /// offen ist) und weiterblättern.
    private func show() async {
        guard let story = current else { return }
        progress = 0
        image = nil
        linkHidden = false
        if story.hasImage { image = await status.image(story.id) }
        if Task.isCancelled { return }
        if !mine {
            liked = await status.liked(story.id)
            await status.markViewed(story.id)
        }
        // Videos treiben den Balken selbst und blättern am Ende weiter.
        if story.kind == StoryKind.video { return }
        let step = 0.05
        while progress < 1 {
            try? await Task.sleep(nanoseconds: UInt64(step * 1_000_000_000))
            if Task.isCancelled { return }
            if !paused { progress = min(1, progress + step * 1000 / Double(StoryRules.imageShowMs)) }
        }
        next()
    }

    private func next() {
        if index + 1 < stories.count { index += 1 } else { dismiss() }
    }

    private func previous() {
        if index > 0 { index -= 1 } else { progress = 0 }
    }

    private func send(_ text: String, _ story: Story) {
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !body.isEmpty else { return }
        reply = ""
        replyFocused = false
        Task {
            let ok = await status.reply(story.id, text: body)
            flash(ok ? String(localized: "Antwort gesendet") : String(localized: "Antwort nicht gesendet"))
        }
    }

    private func flash(_ text: String) {
        note = text
        Task {
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            note = nil
        }
    }
}

/// Wer einen eigenen Status angesehen bzw. geliket hat.
struct StoryViewersSheet: View {
    let storyId: String
    var openChat: (String) -> Void = { _ in }
    @Environment(\.dismiss) private var dismiss
    @State private var viewers: [StoryViewer] = []

    var body: some View {
        NavigationStack {
            List {
                if viewers.isEmpty {
                    Text("Noch keine Aufrufe").foregroundStyle(.secondary)
                } else {
                    Section {
                        ForEach(viewers) { v in
                            Button { openChat(v.viewer) } label: {
                            HStack(spacing: 12) {
                                AvatarView(key: v.viewer, name: AppModel.shared.name(of: v.viewer), size: 36)
                                VStack(alignment: .leading) {
                                    Text(AppModel.shared.name(of: v.viewer))
                                    Text(Date(timeIntervalSince1970: Double(v.viewedAt) / 1000), format: .dateTime.hour().minute())
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if v.liked { Image(systemName: "heart.fill").foregroundStyle(.red).accessibilityLabel("Gefällt mir") }
                            }
                            .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityHint("Chat öffnen")
                        }
                    } footer: {
                        let likes = viewers.filter(\.liked).count
                        Text("\(viewers.count) Aufrufe · \(likes) Likes")
                    }
                }
            }
            .navigationTitle("Angesehen von")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task { viewers = await StatusModel.shared.viewers(storyId) }
        }
        .presentationDetents([.medium, .large])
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
