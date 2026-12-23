import MeshUpCore
import SwiftUI
import UniformTypeIdentifiers

/// Geplante Fotos, Videos, Dateien und Musik (Scheduled.kt, SharedFilesDialog und AudioSendDialog der App): im Sendedialog
/// und im Dialog für Dateien „Senden planen“ (langer Druck bzw. Menü am Senden-Knopf), in der Liste über dem Eingabefeld mit
/// Vorschaubild und Art, Bearbeiten der Bildunterschriften samt Zeitpunkt. Kern: Chats/Messenger+ScheduledMedia.swift.
extension AppModel {
    /// Text samt Erwähnungen, Antwort und Thread planen.
    func scheduleText(_ text: String, mentions: [Mention], replyTo: String?, thread: String?, at date: Date) async {
        guard let m = messenger, let chat = openChat else { return }
        let id = await m.scheduleText(text, mentions: mentions, to: chat, at: Int64(date.timeIntervalSince1970 * 1000), replyTo: replyTo, thread: thread)
        if id == nil { MediaModel.shared.error = ScheduleTexts.invalidTime }
    }

    /// Vorbereitete Teile planen ([documents]: als Dateien, nie im Album).
    func scheduleMedia(_ items: [AlbumItem], mentions: [[Mention]], documents: Bool = false, replyTo: String?, viewOnce: Bool = false,
                       quality: String = "medium", at date: Date) async {
        guard let m = messenger, let chat = openChat else { return }
        do {
            let id = try await m.scheduleMedia(items, mentions: mentions, documents: documents, to: chat, at: Int64(date.timeIntervalSince1970 * 1000),
                                               replyTo: replyTo, viewOnce: viewOnce, quality: quality)
            if id == nil { MediaModel.shared.error = ScheduleTexts.invalidTime }
        } catch {
            MediaModel.shared.error = String(localized: "Planen nicht möglich: \(error.localizedDescription)")
        }
    }
}

enum ScheduleTexts {
    static var invalidTime: String { String(localized: "Bitte einen Zeitpunkt in der Zukunft wählen (höchstens ein Jahr voraus).") }

    /// Was geplant ist: „Foto“, „Video“, der Name einer Datei bzw. „2 Fotos, 1 Video“ – „Einmal ansehen“ dahinter.
    static func label(_ media: ScheduledMedia) -> String {
        if media.parts.count == 1, let p = media.parts.first {
            let kind: String
            switch p.kind {
            case ScheduledMedia.image: kind = String(localized: "Foto")
            case ScheduledMedia.video: kind = String(localized: "Video")
            default: kind = p.name?.isEmpty == false ? p.name! : String(localized: "Datei")
            }
            return media.viewOnce ? kind + " · " + String(localized: "Einmal ansehen") : kind
        }
        let photos = media.count(ScheduledMedia.image), videos = media.count(ScheduledMedia.video), files = media.count(ScheduledMedia.file)
        return [
            photos == 0 ? nil : (photos == 1 ? String(localized: "1 Foto") : String(localized: "\(photos) Fotos")),
            videos == 0 ? nil : (videos == 1 ? String(localized: "1 Video") : String(localized: "\(videos) Videos")),
            files == 0 ? nil : (files == 1 ? String(localized: "1 Datei") : String(localized: "\(files) Dateien")),
        ].compactMap { $0 }.joined(separator: ", ")
    }

    /// Ein Teil in der Bearbeitung: „Foto 1/3“, „Video 2/3“ bzw. der Dateiname.
    static func partName(_ media: ScheduledMedia, _ index: Int) -> String {
        let p = media.parts[index]
        let counter = "\(index + 1)/\(media.parts.count)"
        switch p.kind {
        case ScheduledMedia.image: return String(localized: "Foto") + " " + counter
        case ScheduledMedia.video: return String(localized: "Video") + " " + counter
        default: return p.name?.isEmpty == false ? p.name! : String(localized: "Datei") + " " + counter
        }
    }
}

/// Zeile der Liste über dem Eingabefeld: Vorschaubild, Art bzw. Text.
struct ScheduledRowLabel: View {
    @Environment(AppModel.self) private var model
    let scheduled: ScheduledMessage
    @State private var thumb: UIImage?

    var body: some View {
        HStack(spacing: 6) {
            // Geht nicht mehr von selbst hinaus: zweimal gescheitert bzw. beim Wiederherstellen schon überfällig.
            if scheduled.held || scheduled.media?.retryable == false {
                Image(systemName: "exclamationmark.circle").foregroundStyle(.red).accessibilityLabel("Nicht gesendet")
            }
            content
        }
    }

    @ViewBuilder
    private var content: some View {
        if let media = scheduled.media {
            HStack(spacing: 6) {
                ZStack {
                    Color(.tertiarySystemFill)
                    if let thumb {
                        Image(uiImage: thumb).resizable().scaledToFill()
                    } else {
                        Image(systemName: media.parts.first?.kind == ScheduledMedia.video ? "video" : (media.parts.first?.kind == ScheduledMedia.image ? "photo" : "doc"))
                            .font(.caption2)
                    }
                }
                .frame(width: 22, height: 22)
                .clipShape(RoundedRectangle(cornerRadius: 4))
                Text(media.firstCaption.map { ScheduleTexts.label(media) + " · " + $0 } ?? ScheduleTexts.label(media)).lineLimit(1)
            }
            .task(id: scheduled.id) {
                guard let url = await model.messenger?.scheduledThumbnail(scheduled) else { return }
                thumb = await Task.detached { UIImage(contentsOfFile: url.path)?.preparingThumbnail(of: CGSize(width: 66, height: 66)) }.value
            }
        } else {
            Text(scheduled.text).lineLimit(1)
        }
    }
}

/// Zeitpunkt wählen (Datum und Uhrzeit, höchstens ein Jahr voraus); vorgeschlagen die übernächste volle Stunde.
struct SchedulePickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    var summary: String?
    let schedule: (Date) -> Void
    @State private var date = Date(timeIntervalSince1970: Double(Scheduling.suggestion(now: Store.now())) / 1000)

    var body: some View {
        NavigationStack {
            Form {
                if let summary { Text(summary).lineLimit(3) }
                DatePicker("Senden am", selection: $date, in: Date()...Date().addingTimeInterval(Double(Scheduling.maxAheadMs) / 1000))
                    .accessibilityIdentifier("schedule.date")
            }
            .navigationTitle("Senden planen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Planen") {
                        schedule(date)
                        dismiss()
                    }
                    .accessibilityIdentifier("schedule.confirm")
                }
            }
        }
        .presentationDetents([.medium])
    }
}

/// Geplante Medien bearbeiten: Bildunterschrift je Teil (bei „Einmal ansehen“ keine), Zeitpunkt, „Jetzt senden“.
struct ScheduledMediaEditSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let scheduled: ScheduledMessage
    @State private var captions: [String] = []
    @State private var date = Date()

    var body: some View {
        let media = scheduled.media ?? ScheduledMedia()
        NavigationStack {
            Form {
                Section {
                    if media.viewOnce {
                        Text("Bei „Einmal ansehen“ ohne Bildunterschrift").font(.footnote).foregroundStyle(.secondary)
                    } else {
                        ForEach(captions.indices, id: \.self) { i in
                            TextField(media.parts.count == 1 ? String(localized: "Bildunterschrift hinzufügen …")
                                      : String(localized: "Bildunterschrift zu \(ScheduleTexts.partName(media, i))"),
                                      text: $captions[i], axis: .vertical)
                                .lineLimit(1...4)
                                .accessibilityIdentifier("scheduled.caption")
                        }
                    }
                } header: {
                    Text(ScheduleTexts.label(media))
                }
                DatePicker("Senden am", selection: $date, in: Date()...Date().addingTimeInterval(Double(Scheduling.maxAheadMs) / 1000))
                Button {
                    Task { await model.messenger?.sendScheduledNow(scheduled.id) }
                    dismiss()
                } label: { Label("Jetzt senden", systemImage: "paperplane") }
            }
            .navigationTitle("Geplante Nachricht bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") {
                        let ms = Int64(date.timeIntervalSince1970 * 1000)
                        let edited: [String?] = media.viewOnce ? [] : captions.map { Optional($0) }
                        Task { await model.messenger?.updateScheduled(scheduled.id, captions: edited, at: ms) }
                        dismiss()
                    }
                    .accessibilityIdentifier("scheduled.save")
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            captions = media.parts.map { $0.caption ?? "" }
            date = Date(timeIntervalSince1970: Double(scheduled.sendAt) / 1000)
        }
    }
}

// ---------------------------------------------------------------- Dateien und Musik senden bzw. planen

/// Gewählte Dateien, vorbereitet für den Dialog.
struct PickedFiles: Identifiable {
    let id = UUID()
    let drafts: [FileDraft]
    /// Über „Audio“ gewählt: Dialog wie AudioSendDialog.
    let audio: Bool
    let replyTo: String?
}

/// „Datei senden?“ bzw. „3 Dateien senden?“ (SharedFilesDialog) und „Audio senden?“ (AudioSendDialog): die Dateien, eine
/// Bildunterschrift (in Gruppen mit Erwähnungen) für die erste, Senden – langer Druck bzw. Menü: „Senden planen“.
struct FilesSendSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let picked: PickedFiles
    /// Gesendet bzw. geplant: Entwurf und Antwort im Chat leeren.
    let done: () -> Void
    @State private var caption: String
    @State private var mentions: [Mention] = []
    @State private var people: [String: MentionPerson] = [:]
    @State private var scheduling = false

    static let maxListed = 5

    init(picked: PickedFiles, caption: String, done: @escaping () -> Void = {}) {
        self.picked = picked
        self.done = done
        _caption = State(initialValue: caption)
    }

    private var title: String {
        if picked.audio { return String(localized: "Audio senden?") }
        return picked.drafts.count == 1 ? String(localized: "Datei senden?") : String(localized: "\(picked.drafts.count) Dateien senden?")
    }

    private var chatTitle: String {
        guard let chat = model.openChat else { return "" }
        return model.openGroup(chat)?.name ?? model.openContact?.displayName ?? String(chat.prefix(8))
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(Array(picked.drafts.prefix(Self.maxListed).enumerated()), id: \.offset) { _, d in row(d) }
                    if picked.drafts.count > Self.maxListed {
                        Text("+\(picked.drafts.count - Self.maxListed) weitere").foregroundStyle(.secondary)
                    }
                } header: {
                    if picked.audio { Text("An \(chatTitle)") }
                }
                Section {
                    if people.isEmpty {
                        TextField("Bildunterschrift hinzufügen …", text: $caption, axis: .vertical)
                            .lineLimit(1...4)
                            .accessibilityIdentifier("files.caption")
                    } else {
                        CaptionMentionField(text: $caption, mentions: $mentions, people: people, placeholder: "Bildunterschrift hinzufügen …",
                                            identifier: "files.caption")
                    }
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Menu {
                        Button { scheduling = true } label: { Label("Senden planen", systemImage: "clock") }
                    } label: {
                        Text("Senden")
                    } primaryAction: {
                        send()
                    }
                    .accessibilityIdentifier("files.send")
                }
            }
            .sheet(isPresented: $scheduling) {
                SchedulePickerSheet(summary: title) { date in
                    let (parts, spans) = prepared()
                    let reply = picked.replyTo
                    Task { await model.scheduleMedia(parts, mentions: spans, documents: true, replyTo: reply, at: date) }
                    done()
                    dismiss()
                }
            }
            .task {
                if let chat = model.openChat, let m = model.messenger { people = await m.mentionPeople(chat) }
            }
        }
    }

    private func row(_ d: FileDraft) -> some View {
        HStack(spacing: 12) {
            ZStack {
                Color(.tertiarySystemFill)
                if let t = d.thumbnail, let image = UIImage(data: t) {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: d.mime.hasPrefix("audio/") ? "music.note" : "doc").foregroundStyle(.secondary)
                }
            }
            .frame(width: picked.audio ? 56 : 40, height: picked.audio ? 56 : 40)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            VStack(alignment: .leading, spacing: 2) {
                Text(d.name).lineLimit(2)
                Text(details(d)).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func details(_ d: FileDraft) -> String {
        let size = ((try? FileManager.default.attributesOfItem(atPath: d.url.path)[.size]) as? NSNumber)?.int64Value ?? 0
        let bytes = ByteCountFormatter.string(fromByteCount: size, countStyle: .file)
        guard d.durationMs > 0 else { return bytes }
        return MessageMedia.duration(Int64(d.durationMs)) + " · " + bytes
    }

    /// Teile wie beim Senden: die Bildunterschrift (ohne Leerraum außen, Erwähnungen rücken mit) an der ersten Datei.
    private func prepared() -> ([AlbumItem], [[Mention]]) {
        let c = MentionEditing.trimmed(caption, mentions, maxLength: Messenger.maxChatText)
        var parts = [AlbumItem]()
        var spans = [[Mention]]()
        for (i, d) in picked.drafts.enumerated() {
            var draft = d
            draft.caption = i == 0 ? c.text : ""
            draft.mentions = i == 0 ? c.mentions : []
            parts.append(.file(draft))
            spans.append(draft.mentions)
        }
        return (parts, spans)
    }

    private func send() {
        let (parts, _) = prepared()
        let reply = picked.replyTo
        Task {
            for (i, part) in parts.enumerated() {
                guard case .file(let draft) = part else { continue }
                await model.sendFile(draft, replyTo: i == 0 ? reply : nil)
            }
        }
        done()
        dismiss()
    }
}

extension AttachmentPick {
    /// Album aus dem Sendedialog vorbereiten und für [date] planen (erster Teil trägt die Antwort).
    @MainActor
    static func schedule(_ items: [MediaSendItem], level: PhotoQuality.Level, replyTo: String?, viewOnce: Bool = false, at date: Date) async {
        MediaModel.shared.preparing += 1
        var parts = [AlbumItem]()
        var mentions = [[Mention]]()
        for item in items {
            do {
                // „Einmal ansehen“ ohne Bildunterschrift, Fotos nie im Original.
                let caption: (text: String, mentions: [Mention]) = viewOnce ? ("", []) : MentionEditing.trimmed(item.caption, item.captionMentions, maxLength: Messenger.maxChatText)
                if var part = try await item.prepare(level: viewOnce && !item.isVideo && level == .original ? .high : level, caption: caption.text) {
                    if case .file(var draft) = part {
                        draft.mentions = caption.mentions
                        part = .file(draft)
                    }
                    parts.append(part)
                    mentions.append(caption.mentions)
                }
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
        MediaModel.shared.preparing -= 1
        guard !parts.isEmpty else {
            if MediaModel.shared.error == nil { MediaModel.shared.error = String(localized: "Fotos bzw. Videos ließen sich nicht laden") }
            return
        }
        await AppModel.shared.scheduleMedia(parts, mentions: mentions, replyTo: replyTo, viewOnce: viewOnce, quality: level.rawValue, at: date)
    }
}
