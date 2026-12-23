import MeshUpCore
import PhotosUI
import SwiftUI

/// Inhalt für einen neuen Beitrag aus einem Chat („Im Feed posten“, ChatScreen der App): Text bzw. Bildunterschrift, Fotos
/// (höchstens FeedRules.maxImages) oder ein Video (die geladene Datei des Chats – der Composer wandelt eine Kopie um).
struct FeedSeed: Identifiable {
    let id = UUID()
    var text: String
    var photos: [Data] = []
    var videoURL: URL?
    var mentions: [Mention] = []
    /// Kommentar statt Beitrag: zu welchem Beitrag, auf welchen Kommentar und wessen Beitrag es ist.
    var reply: Reply?

    struct Reply {
        let ref: FeedRef
        var quote: FeedRef?
        let author: String
    }
}

/// Neuer Beitrag (FeedComposeScreen der App): Text, bis zu vier Fotos oder ein Video bzw. GIF (ein Video lässt sich vorher
/// zuschneiden) und auf Wunsch eine Umfrage (die Frage ist der Text) – sofort oder „Später posten“ (Schnellwahl bzw. Datum und
/// Uhrzeit). Mit [scheduled] bearbeitet er einen geplanten Beitrag: alles, was geplant ist, steht im Editor; „Speichern“ behält
/// den Zeitpunkt (liegt er schon hinter uns, wird ein neuer gewählt), die Uhr plant ihn neu. Mit [FeedSeed.reply] wird es ein
/// Kommentar mit Fotos oder Video – ohne Umfrage und Zeitplan.
struct FeedComposerView: View {
    /// „Im Feed posten“ aus einem Chat: Text, Fotos bzw. Video vorab (ohne Entwurf).
    var seed: FeedSeed?
    /// Geplanten Beitrag bearbeiten (ohne Entwurf).
    var scheduled: FeedScheduledPost?
    /// Gepostet (der Kommentar im Feld darunter wird dann geleert).
    var done: () -> Void = {}
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    /// Erwähnungen im Text (nach „@“ aus den Followern gewählt).
    @State private var mentions: [Mention] = []
    @State private var loaded = false
    @State private var picked: [PhotosPickerItem] = []
    @State private var photos: [Photo] = []
    /// Video bzw. GIF – fertig vorbereitet; ein Beitrag hat Fotos oder ein Video, nicht beides.
    @State private var video: FileDraft?
    /// Gehört [video] dem Editor (sonst ist es die Kopie des geplanten Beitrags, die dem Kern bleibt)?
    @State private var ownsVideo = true
    /// Quelle des Videos zum Zuschneiden und ob sie dem Editor gehört (aus der Mediathek kopiert) – nicht die Datei des Chats
    /// bzw. die Kopie des geplanten Beitrags.
    @State private var videoSource: URL?
    @State private var ownsSource = false
    /// Gewählter Ausschnitt der Quelle (Sekunden); nil = ganz.
    @State private var clip: ClosedRange<Double>?
    @State private var trimming = false
    /// Geplanter Beitrag: Zeitpunkt und ob Fotos bzw. Video geändert wurden (sonst bleiben die Kopien, wie sie sind).
    @State private var plannedAt: Date?
    @State private var mediaChanged = false
    @State private var preparing = false
    @State private var posted = false
    @State private var pollOn = false
    @State private var options = ["", ""]
    @State private var days = 1
    @State private var multi = false
    @State private var sending = false
    @State private var failed = false
    @State private var scheduleFailed = false
    @State private var pickingTime = false

    private struct Photo: Identifiable {
        let id = UUID()
        let data: Data
        let image: UIImage
    }

    private var reply: FeedSeed.Reply? { seed?.reply }

    private var body_: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// Text und Erwähnungen, wie sie gepostet werden (Leerraum außen weg, Bereiche rücken mit).
    private var outgoing: (text: String, mentions: [Mention]) { MentionEditing.trimmed(text, mentions, maxLength: FeedRules.maxText) }

    private var poll: FeedPoll? {
        pollOn ? FeedRules.newPoll(options, days: days, now: Int64(Date().timeIntervalSince1970 * 1000), multi: multi) : nil
    }

    private var canPost: Bool {
        if sending || preparing { return false }
        if pollOn { return !body_.isEmpty && poll != nil }
        return !body_.isEmpty || !photos.isEmpty || video != nil
    }

    var body: some View {
        NavigationStack {
            Form {
                if let plannedAt {
                    Section {
                        Text("Wird gepostet: \(plannedAt.formatted(.dateTime.weekday(.abbreviated).day().month().hour().minute()))")
                            .font(.subheadline.bold()).foregroundStyle(.tint)
                    }
                }
                Section {
                    MentionField(text: $text, mentions: $mentions)
                } header: {
                    if let reply { Text("Kommentar zu einem Beitrag von \(reply.author)").textCase(nil) }
                } footer: {
                    if reply == nil {
                        Text("Deine Beiträge sieht jeder, der dir folgt. Sie sind nicht vertraulich wie ein Chat: Follower können sie teilen.")
                    }
                }
                Section {
                    if !photos.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack {
                                ForEach(photos) { photo in
                                    Image(uiImage: photo.image)
                                        .resizable()
                                        .scaledToFill()
                                        .frame(width: 84, height: 84)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                        .overlay(alignment: .topTrailing) {
                                            Button {
                                                photos.removeAll { $0.id == photo.id }
                                                mediaChanged = true
                                            } label: {
                                                Image(systemName: "xmark.circle.fill").symbolRenderingMode(.palette)
                                                    .foregroundStyle(.white, .black.opacity(0.6))
                                            }
                                            .buttonStyle(.borderless)
                                            .padding(4)
                                            .accessibilityLabel("Entfernen")
                                        }
                                }
                            }
                        }
                    }
                    if let video {
                        videoPreview(video)
                        if video.mime != FeedRules.gifMime && videoSource != nil && !preparing {
                            Button { trimming = true } label: {
                                Label(clip != nil ? "Zugeschnitten" : "Zuschneiden", systemImage: "scissors")
                            }
                            .accessibilityIdentifier("feed.compose.trim")
                        }
                    }
                    if preparing {
                        HStack {
                            ProgressView()
                            Text("Video wird vorbereitet …").foregroundStyle(.secondary)
                        }
                    } else if video == nil && photos.count < FeedRules.maxImages {
                        PhotosPicker(selection: $picked, maxSelectionCount: FeedRules.maxImages - photos.count,
                                     matching: .any(of: [.images, .videos])) {
                            Label("Fotos oder Video hinzufügen", systemImage: "photo.on.rectangle")
                        }
                    }
                }
                if reply == nil { Section {
                    Toggle("Umfrage", isOn: $pollOn.animation())
                    if pollOn {
                        ForEach(options.indices, id: \.self) { i in
                            HStack {
                                TextField("Antwort \(i + 1)", text: $options[i])
                                if options.count > FeedRules.minPollOptions {
                                    Button { options.remove(at: i) } label: { Image(systemName: "minus.circle.fill") }
                                        .buttonStyle(.borderless)
                                        .foregroundStyle(.red)
                                        .accessibilityLabel("Antwort entfernen")
                                }
                            }
                        }
                        if options.count < FeedRules.maxPollOptions {
                            Button("Antwort hinzufügen") { options.append("") }
                        }
                        Picker("Laufzeit", selection: $days) {
                            ForEach(FeedRules.pollDays, id: \.self) { d in
                                Text(d == 0 ? String(localized: "Ohne Ende") : d == 1 ? String(localized: "1 Tag") : String(localized: "\(d) Tage")).tag(d)
                            }
                        }
                        Toggle(isOn: $multi) {
                            VStack(alignment: .leading) {
                                Text("Mehrfachauswahl")
                                Text("Es dürfen mehrere Antworten gewählt werden.").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: {
                    if pollOn { Text("Die Frage ist der Text des Beitrags.") }
                } }
            }
            .navigationTitle(scheduled != nil ? "Geplanten Beitrag bearbeiten" : reply != nil ? "Kommentar" : "Neuer Beitrag")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    // Als Symbol: Neben Uhr und „Posten“ passte der Titel sonst nicht mehr.
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("Abbrechen")
                }
                ToolbarItem(placement: .confirmationAction) {
                    if sending { ProgressView() } else {
                        if scheduled != nil {
                            Button("Speichern") { save() }.disabled(!canPost || !loaded).accessibilityIdentifier("feed.compose.save")
                        } else {
                            Button("Posten") { post() }.disabled(!canPost).accessibilityIdentifier("feed.compose.post")
                        }
                    }
                }
                if reply == nil { ToolbarItem(placement: .topBarTrailing) { scheduleMenu } }
            }
            .sheet(isPresented: $pickingTime) {
                FeedScheduleTimeSheet(initial: plannedAt.flatMap { $0.timeIntervalSinceNow > 60 ? $0 : nil }) { date in schedule(at: date) }
            }
            .fullScreenCover(isPresented: $trimming) {
                if let source = videoSource {
                    VideoTrimView(url: source, range: clip) { range in Task { await trim(range) } }
                }
            }
            .alert("Der Beitrag konnte nicht geplant werden.", isPresented: $scheduleFailed) { Button("OK") {} }
            .onChange(of: picked) { _, items in
                guard !items.isEmpty else { return }
                picked = []
                Task { await add(items) }
            }
            .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") {} }
            .interactiveDismissDisabled(sending || preparing)
            .task { await load() }
            .onDisappear {
                if !posted, ownsVideo, let video { FeedMedia.remove([video.url]) }
                if ownsSource, let videoSource { FeedMedia.remove([videoSource]) }
                // Entwurf (nur Text) für den gewöhnlichen neuen Beitrag – bleibt, bis er gepostet oder geleert wird.
                if seed == nil && scheduled == nil && loaded { Task { await FeedModel.shared.saveDraft(posted ? "" : text) } }
            }
        }
    }

    /// Beim Öffnen: Entwurf, Inhalt aus dem Chat bzw. der geplante Beitrag übernehmen.
    private func load() async {
        guard !loaded else { return }
        defer { loaded = true }
        if let scheduled {
            await loadScheduled(scheduled.id)
            return
        }
        guard let seed else {
            text = await FeedModel.shared.draft()
            return
        }
        text = seed.text
        mentions = Mention.clean(seed.mentions, text: text)
        photos = seed.photos.prefix(FeedRules.maxImages).compactMap { data in UIImage(data: data).map { Photo(data: data, image: $0) } }
        if let url = seed.videoURL {
            preparing = true
            defer { preparing = false }
            if let draft = try? await FeedMedia.video(url) {
                setVideo(draft)
                videoSource = url
            } else {
                failed = true
            }
        }
    }

    /// Geplanten Beitrag laden: Text, Erwähnungen, Umfrage, Zeitpunkt und die Kopien der Fotos bzw. des Videos. Gibt es ihn
    /// nicht mehr (oder wird er gerade gepostet), schließt der Editor.
    private func loadScheduled(_ id: String) async {
        guard let draft = await FeedModel.shared.scheduledDraft(id) else {
            dismiss()
            return
        }
        let c = draft.post.content
        text = draft.post.text
        mentions = Mention.clean(draft.mentions, text: text)
        plannedAt = Date(timeIntervalSince1970: Double(draft.post.sendAt) / 1000)
        photos = draft.images.compactMap { url in
            guard let data = try? Data(contentsOf: url), let image = UIImage(data: data) else { return nil }
            return Photo(data: data, image: image)
        }
        if let v = draft.video {
            video = v
            ownsVideo = false
            if v.mime != FeedRules.gifMime { videoSource = v.url }
        }
        pollOn = c.hasPoll
        if c.hasPoll { options = c.pollOptions.count >= FeedRules.minPollOptions ? c.pollOptions : c.pollOptions + [""] }
        days = FeedRules.pollDays.contains(c.pollDays) ? c.pollDays : FeedRules.pollDays.first { $0 >= c.pollDays } ?? c.pollDays
        multi = c.pollMulti
    }

    /// Ausschnitt gewählt: aus der Quelle neu vorbereiten (höchstens FeedRules.maxVideoMs – ein längerer Ausschnitt wird auf seinen
    /// Anfang gekürzt, wie die Auswahl der App es begrenzt); nil = das ganze Video.
    private func trim(_ range: ClosedRange<Double>?) async {
        guard let source = videoSource, range != clip else { return }
        let max = Double(FeedRules.maxVideoMs) / 1000
        let picked = range.map { $0.upperBound - $0.lowerBound > max ? $0.lowerBound...($0.lowerBound + max) : $0 }
        preparing = true
        defer { preparing = false }
        do {
            let draft: FileDraft
            if let picked {
                let cut = try await VideoTrim.export(source, range: picked)
                defer { FeedMedia.remove([cut]) }
                draft = try await FeedMedia.video(cut)
            } else {
                draft = try await FeedMedia.video(source)
            }
            setVideo(draft, keepSource: true)
            clip = picked
        } catch {
            failed = true
        }
    }

    /// Ausgewähltes übernehmen: Fotos dazu; ein Video bzw. animiertes GIF ersetzt alles andere (Video umgewandelt, höchstens
    /// drei Minuten).
    private func add(_ items: [PhotosPickerItem]) async {
        for item in items {
            let types = item.supportedContentTypes
            if types.contains(where: { $0.conforms(to: .movie) }) {
                preparing = true
                defer { preparing = false }
                guard let movie = try? await item.loadTransferable(type: PickedMovie.self) else { continue }
                guard let draft = try? await FeedMedia.video(movie.url) else {
                    FeedMedia.remove([movie.url])
                    failed = true
                    continue
                }
                setVideo(draft)
                // Die Kopie aus der Mediathek bleibt zum Zuschneiden, bis der Editor schließt.
                videoSource = movie.url
                ownsSource = true
                return
            }
            guard let data = try? await item.loadTransferable(type: Data.self) else { continue }
            if types.contains(where: { $0.conforms(to: .gif) }), let gif = await Task.detached(operation: { FeedMedia.gif(data) }).value {
                setVideo(gif)
                return
            }
            guard photos.count < FeedRules.maxImages, let image = UIImage(data: data) else { continue }
            photos.append(Photo(data: data, image: image))
            mediaChanged = true
        }
    }

    /// Neues Video bzw. GIF (gehört dem Editor); ein neues aus der Mediathek bringt seine eigene Quelle mit, ein zugeschnittenes
    /// behält sie ([keepSource]).
    private func setVideo(_ draft: FileDraft, keepSource: Bool = false) {
        if let old = video, ownsVideo { FeedMedia.remove([old.url]) }
        if !keepSource { dropSource() }
        photos = []
        video = draft
        ownsVideo = true
        mediaChanged = true
    }

    private func dropSource() {
        if ownsSource, let videoSource { FeedMedia.remove([videoSource]) }
        videoSource = nil
        ownsSource = false
        clip = nil
    }

    private func videoPreview(_ draft: FileDraft) -> some View {
        ZStack {
            Color.black.opacity(0.85)
            if let thumb = draft.thumbnail.flatMap(UIImage.init(data:)) { Image(uiImage: thumb).resizable().scaledToFill() }
            Image(systemName: draft.mime == FeedRules.gifMime ? "photo.stack" : "play.circle.fill").font(.title).foregroundStyle(.white)
        }
        .frame(width: 120, height: 120)
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .overlay(alignment: .topTrailing) {
            Button {
                if ownsVideo { FeedMedia.remove([draft.url]) }
                dropSource()
                video = nil
                ownsVideo = true
                mediaChanged = true
            } label: {
                Image(systemName: "xmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .black.opacity(0.6))
            }
            .buttonStyle(.borderless)
            .padding(4)
            .accessibilityLabel("Entfernen")
        }
        .overlay(alignment: .bottomLeading) {
            Text(draft.mime == FeedRules.gifMime ? "GIF" : FeedTime.duration(draft.durationMs))
                .font(.caption2.bold()).padding(.horizontal, 5).padding(.vertical, 2)
                .background(.black.opacity(0.5), in: Capsule()).foregroundStyle(.white)
                .padding(6)
        }
    }

    /// Später posten: Schnellwahl wie Android („Heute um 20 Uhr“ nur, solange es mehr als zehn Minuten hin ist) oder Datum und
    /// Uhrzeit.
    private var scheduleMenu: some View {
        Menu {
            // Die Zeitpunkte gelten ab dem Antippen, nicht ab dem Öffnen des Editors.
            let calendar = Calendar.current
            let tonight = { calendar.date(bySettingHour: 20, minute: 0, second: 0, of: Date()) ?? Date() }
            let tomorrow = { calendar.date(byAdding: .day, value: 1, to: Date()).flatMap { calendar.date(bySettingHour: 8, minute: 0, second: 0, of: $0) } ?? Date() }
            Button("In 1 Stunde") { schedule(at: Date().addingTimeInterval(3600)) }
            if tonight().timeIntervalSinceNow > 600 { Button("Heute um 20 Uhr") { schedule(at: tonight()) } }
            Button("Morgen um 8 Uhr") { schedule(at: tomorrow()) }
            Button("In 24 Stunden") { schedule(at: Date().addingTimeInterval(24 * 3600)) }
            Button("Datum und Uhrzeit wählen …") { pickingTime = true }
        } label: {
            Image(systemName: "clock")
        }
        .disabled(!canPost)
        .accessibilityLabel("Später posten")
        .accessibilityIdentifier("feed.compose.schedule")
    }

    private func schedule(at date: Date) {
        if scheduled != nil {
            saveScheduled(at: date)
            return
        }
        sending = true
        let (text, mentions) = outgoing
        let data = photos.map(\.data)
        let video = video
        let options = pollOn ? options : []
        let days = days
        let multi = multi && pollOn
        Task {
            if await FeedModel.shared.schedule(text: text, photos: data, video: video, mentions: mentions, pollOptions: options, pollDays: days,
                                               pollMulti: multi, at: date) {
                posted = true
                dismiss()
            } else {
                scheduleFailed = true
            }
            sending = false
        }
    }

    /// „Speichern“ am geplanten Beitrag: Zeitpunkt behalten – liegt er schon (fast) hinter uns, einen neuen wählen.
    private func save() {
        if let plannedAt, plannedAt.timeIntervalSinceNow > 60 { saveScheduled(at: plannedAt) } else { pickingTime = true }
    }

    /// Geplanten Beitrag ändern: ohne neue Medien an Ort und Stelle (die Kopien bleiben), sonst als Ersatz mit den neuen.
    private func saveScheduled(at date: Date) {
        guard let id = scheduled?.id else { return }
        sending = true
        let (text, mentions) = outgoing
        let data = photos.map(\.data)
        let video = video
        let keepVideo = !ownsVideo
        let options = pollOn ? options : []
        let days = days
        let multi = multi && pollOn
        let changed = mediaChanged
        Task {
            let ok = if changed {
                await FeedModel.shared.schedule(text: text, photos: data, video: video, mentions: mentions, pollOptions: options, pollDays: days,
                                                pollMulti: multi, at: date, replaces: id, keepVideo: keepVideo)
            } else {
                await FeedModel.shared.updateScheduled(id, text: text, mentions: mentions, pollOptions: options, pollDays: days, pollMulti: multi,
                                                       at: date, keepMedia: true)
            }
            if ok {
                posted = true
                dismiss()
            } else {
                scheduleFailed = true
            }
            sending = false
        }
    }

    private func post() {
        sending = true
        let (text, mentions) = outgoing
        let data = photos.map(\.data)
        let poll = poll
        let video = video
        let reply = reply
        Task {
            let ok = if let video {
                await FeedModel.shared.postVideo(text: text, video: video, poll: poll, reply: reply?.ref, quote: reply?.quote, mentions: mentions)
            } else {
                await FeedModel.shared.post(text: text, photos: data, poll: poll, reply: reply?.ref, quote: reply?.quote, mentions: mentions)
            }
            if ok {
                posted = true
                done()
                dismiss()
            } else {
                failed = true
            }
            sending = false
        }
    }
}

/// „Datum und Uhrzeit wählen …“ für einen geplanten Beitrag: ab jetzt bis ein Jahr hin (FeedSchedule.maxAheadMs).
struct FeedScheduleTimeSheet: View {
    @Environment(\.dismiss) private var dismiss
    let pick: (Date) -> Void
    @State private var date: Date

    /// [initial]: der bisherige Zeitpunkt eines geplanten Beitrags (sonst in einer Stunde).
    init(initial: Date? = nil, pick: @escaping (Date) -> Void) {
        self.pick = pick
        _date = State(initialValue: initial ?? Date().addingTimeInterval(3600))
    }

    var body: some View {
        let now = Date()
        NavigationStack {
            Form {
                DatePicker("", selection: $date, in: now.addingTimeInterval(60)...now.addingTimeInterval(Double(FeedSchedule.maxAheadMs) / 1000 - 60))
                    .datePickerStyle(.graphical)
                    .labelsHidden()
            }
            .navigationTitle("Später posten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Planen") {
                        dismiss()
                        pick(date)
                    }
                }
            }
        }
        .presentationDetents([.large])
    }
}

/// Text eines eigenen Beitrags bzw. Kommentars ändern; Erwähnungen bleiben (und lassen sich ergänzen).
struct FeedEditView: View {
    let item: FeedItem
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var mentions: [Mention] = []
    @State private var saving = false

    var body: some View {
        NavigationStack {
            Form {
                MentionField(text: $text, mentions: $mentions, identifier: "feed.edit.text")
            }
            .navigationTitle("Bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") {
                        saving = true
                        let (body, spans) = MentionEditing.trimmed(text, mentions, maxLength: FeedRules.maxText)
                        Task {
                            _ = await FeedModel.shared.edit(item, text: body, mentions: spans)
                            dismiss()
                        }
                    }
                    .disabled(saving || text == (item.text ?? "") && mentions == item.mentions)
                }
            }
            .onAppear {
                text = item.text ?? ""
                mentions = Mention.clean(item.mentions, text: text)
            }
        }
    }
}

/// Fremden Beitrag im eigenen Feed teilen, auf Wunsch mit einem Satz dazu.
struct FeedBoostView: View {
    let item: FeedItem
    @Environment(\.dismiss) private var dismiss
    @State private var comment = ""
    @State private var sending = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.boost?.name ?? item.authorName).font(.subheadline.bold())
                        if let text = item.text { Text(text).lineLimit(4).foregroundStyle(.secondary) }
                    }
                } footer: {
                    Text("Diesen Beitrag mit deinen Followern teilen?")
                }
                TextField("Kommentar dazu (optional)", text: $comment, axis: .vertical).lineLimit(1...6)
            }
            .navigationTitle("Im Feed teilen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Teilen") {
                        sending = true
                        Task {
                            if await FeedModel.shared.boost(item, comment: comment) { dismiss() } else { failed = true }
                            sending = false
                        }
                    }
                    .disabled(sending)
                }
            }
            .alert("Dieser Beitrag lässt sich nicht teilen", isPresented: $failed) { Button("OK") { dismiss() } }
        }
        .presentationDetents([.medium, .large])
    }
}
