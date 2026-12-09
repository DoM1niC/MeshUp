import MeshUpCore
import PhotosUI
import SwiftUI

/// Neuer Beitrag (FeedComposeScreen der App): Text, bis zu vier Fotos oder ein Video bzw. GIF und auf Wunsch eine Umfrage (die
/// Frage ist der Text) – sofort oder „Später posten“ (Schnellwahl bzw. Datum und Uhrzeit).
struct FeedComposerView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var picked: [PhotosPickerItem] = []
    @State private var photos: [Photo] = []
    /// Video bzw. GIF – fertig vorbereitet; ein Beitrag hat Fotos oder ein Video, nicht beides.
    @State private var video: FileDraft?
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

    private var body_: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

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
                Section {
                    TextField("Schreib etwas …", text: $text, axis: .vertical)
                        .lineLimit(4...14)
                        .accessibilityIdentifier("feed.compose.text")
                } footer: {
                    Text("Deine Beiträge sieht jeder, der dir folgt. Sie sind nicht vertraulich wie ein Chat: Follower können sie teilen.")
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
                                            Button { photos.removeAll { $0.id == photo.id } } label: {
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
                    if let video { videoPreview(video) }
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
                Section {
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
                }
            }
            .navigationTitle("Neuer Beitrag")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if sending { ProgressView() } else {
                        Button("Posten") { post() }.disabled(!canPost).accessibilityIdentifier("feed.compose.post")
                    }
                }
                ToolbarItem(placement: .topBarTrailing) { scheduleMenu }
            }
            .sheet(isPresented: $pickingTime) {
                FeedScheduleTimeSheet { date in schedule(at: date) }
            }
            .alert("Der Beitrag konnte nicht geplant werden.", isPresented: $scheduleFailed) { Button("OK") {} }
            .onChange(of: picked) { _, items in
                guard !items.isEmpty else { return }
                picked = []
                Task { await add(items) }
            }
            .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") {} }
            .interactiveDismissDisabled(sending || preparing)
            .onDisappear { if !posted, let video { FeedMedia.remove([video.url]) } }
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
                defer { FeedMedia.remove([movie.url]) }
                guard let draft = try? await FeedMedia.video(movie.url) else {
                    failed = true
                    continue
                }
                setVideo(draft)
                return
            }
            guard let data = try? await item.loadTransferable(type: Data.self) else { continue }
            if types.contains(where: { $0.conforms(to: .gif) }), let gif = await Task.detached(operation: { FeedMedia.gif(data) }).value {
                setVideo(gif)
                return
            }
            guard photos.count < FeedRules.maxImages, let image = UIImage(data: data) else { continue }
            photos.append(Photo(data: data, image: image))
        }
    }

    private func setVideo(_ draft: FileDraft) {
        if let old = video { FeedMedia.remove([old.url]) }
        photos = []
        video = draft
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
                FeedMedia.remove([draft.url])
                video = nil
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
        sending = true
        let text = body_
        let data = photos.map(\.data)
        let video = video
        let options = pollOn ? options : []
        let days = days
        let multi = multi && pollOn
        Task {
            if await FeedModel.shared.schedule(text: text, photos: data, video: video, pollOptions: options, pollDays: days, pollMulti: multi, at: date) {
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
        let text = body_
        let data = photos.map(\.data)
        let poll = poll
        let video = video
        Task {
            let ok = if let video {
                await FeedModel.shared.postVideo(text: text, video: video, poll: poll)
            } else {
                await FeedModel.shared.post(text: text, photos: data, poll: poll)
            }
            if ok {
                posted = true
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
    @State private var date = Date().addingTimeInterval(3600)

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

/// Text eines eigenen Beitrags bzw. Kommentars ändern.
struct FeedEditView: View {
    let item: FeedItem
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var saving = false

    var body: some View {
        NavigationStack {
            Form {
                TextField("Schreib etwas …", text: $text, axis: .vertical).lineLimit(4...14)
            }
            .navigationTitle("Bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") {
                        saving = true
                        Task {
                            _ = await FeedModel.shared.edit(item, text: text)
                            dismiss()
                        }
                    }
                    .disabled(saving || text == (item.text ?? ""))
                }
            }
            .onAppear { text = item.text ?? "" }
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
