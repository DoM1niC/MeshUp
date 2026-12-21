import AVFoundation
import Contacts
import ContactsUI
import CoreLocation
import MapKit
import MeshUpCore
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

// ---------------------------------------------------------------- Anhänge

/// Anhang im Eingabefeld (Anhang-Menü der App): Fotos und Videos (bis 30, mehrere = Album), Datei, Standort, Kontakt, Termin,
/// Videonotiz und „Einmal ansehen“. Der Entwurf wird zur Bildunterschrift des ersten Teils.
struct AttachmentButton: View {
    @Environment(AppModel.self) private var model
    @Binding var draft: String
    @Binding var replyTo: ChatMessage?
    @State private var showPhotos = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var showOnce = false
    @State private var onceItem: PhotosPickerItem?
    @State private var showNoteLibrary = false
    @State private var noteItem: PhotosPickerItem?
    @State private var showCamera = false
    /// Kamera für Fotos und Videos (Media/ChatCamera.swift).
    @State private var showPhotoCamera = false
    @State private var showFiles = false
    /// „Audio“ statt „Dokument“; gewählte Dateien im Dialog (Chats/ScheduledMediaViews.swift).
    @State private var filesAudio = false
    @State private var files: PickedFiles?
    @State private var showLocation = false
    @State private var showContacts = false
    /// Gewählte Kontakte vor dem Senden (Felder abwählen, Media/CardShareViews.swift).
    @State private var contactCards: ContactCardsPick?
    @State private var showEvent = false
    /// Auswahl im Sendedialog (Chats/MediaSendView.swift).
    @State private var pick: AttachmentPick?
    /// Sticker-Fach (Chats/Stickers.swift).
    @State private var showStickers = false

    var body: some View {
        Menu {
            Button { showPhotoCamera = true } label: { Label("Kamera", systemImage: "camera") }
            Button { showPhotos = true } label: { Label("Fotos und Videos", systemImage: "photo.on.rectangle") }
            Button { filesAudio = false; showFiles = true } label: { Label("Dokument", systemImage: "doc") }
            Button { filesAudio = true; showFiles = true } label: { Label("Audio", systemImage: "music.note") }
            Button { showLocation = true } label: { Label("Standort", systemImage: "location") }
            Button { showContacts = true } label: { Label("Kontakt", systemImage: "person.crop.circle") }
            Button { showEvent = true } label: { Label("Termin", systemImage: "calendar") }
            Button {
                if UIImagePickerController.isSourceTypeAvailable(.camera) { showCamera = true } else { showNoteLibrary = true }
            } label: { Label("Videonotiz", systemImage: "video.circle") }
            Button { showOnce = true } label: { Label("Einmal ansehen", systemImage: "1.circle") }
            Button { showStickers = true } label: { Label("Sticker", systemImage: "face.smiling") }
        } label: {
            Group {
                if MediaModel.shared.preparing > 0 {
                    ProgressView().frame(width: 26, height: 26)
                } else {
                    Image(systemName: "plus.circle").font(.system(size: 24))
                }
            }
            .padding(.bottom, 5)
        }
        .accessibilityLabel("Anhang")
        .accessibilityIdentifier("chat.attach")
        .modifier(StickerPanelPresenter(isPresented: $showStickers))
        .chatCamera(isPresented: $showPhotoCamera, replyTo: $replyTo)
        .photosPicker(isPresented: $showPhotos, selection: $photos, maxSelectionCount: 30, selectionBehavior: .ordered,
                      matching: .any(of: [.images, .videos]), preferredItemEncoding: .current)
        .onChange(of: photos) { _, items in
            guard !items.isEmpty else { return }
            photos = []
            // Erst der Sendedialog (Bildunterschriften, Zuschneiden, Zeichnen, Video schneiden); der Entwurf wird zur ersten.
            let caption = draft.trimmingCharacters(in: .whitespacesAndNewlines)
            pick = AttachmentPick(items: items.enumerated().map { MediaSendItem($1, caption: $0 == 0 ? caption : "") }, replyTo: replyTo?.id)
        }
        .fullScreenCover(item: $pick) { p in
            MediaSendView(items: p.items, send: { items, level in
                _ = take()
                Task { await AttachmentPick.send(items, level: level, replyTo: p.replyTo) }
            }, schedule: { items, level, date in
                _ = take()
                Task { await AttachmentPick.schedule(items, level: level, replyTo: p.replyTo, at: date) }
            })
        }
        .photosPicker(isPresented: $showOnce, selection: $onceItem, matching: .any(of: [.images, .videos]))
        .onChange(of: onceItem) { _, item in
            guard let item else { return }
            onceItem = nil
            Task { await sendViewOnce(item) }
        }
        .photosPicker(isPresented: $showNoteLibrary, selection: $noteItem, matching: .videos)
        .onChange(of: noteItem) { _, item in
            guard let item else { return }
            noteItem = nil
            Task {
                guard let movie = try? await item.loadTransferable(type: PickedMovie.self) else { return }
                await sendVideoNote(movie.url)
            }
        }
        .fileImporter(isPresented: $showFiles, allowedContentTypes: filesAudio ? [.audio] : [.item], allowsMultipleSelection: !filesAudio) { result in
            guard case .success(let urls) = result, !urls.isEmpty else { return }
            let audio = filesAudio
            let reply = replyTo?.id
            Task { await pickFiles(urls, audio: audio, replyTo: reply) }
        }
        // Erst der Dialog „Datei senden?“ bzw. „Audio senden?“ mit Bildunterschrift und „Senden planen“; der Entwurf wird zur
        // Bildunterschrift und ist erst nach dem Senden bzw. Planen weg.
        .sheet(item: $files) { p in
            FilesSendSheet(picked: p, caption: draft.trimmingCharacters(in: .whitespacesAndNewlines)) { _ = take() }
        }
        .fullScreenCover(isPresented: $showCamera) {
            VideoNoteCamera { url in Task { await sendVideoNote(url) } }.ignoresSafeArea()
        }
        .sheet(isPresented: $showLocation) { LocationSheet() }
        // Termin aus dem Kalender (selbst eingeben geht dort auch).
        .sheet(isPresented: $showEvent) { EventPickerSheet() }
        .sheet(item: $contactCards) { p in ContactShareSheet(cards: p.cards) }
        .background(ContactPickerPresenter(isPresented: $showContacts) { contacts in
            pickContacts(contacts)
        })
    }

    /// Entwurf als Bildunterschrift und die Antwort übernehmen (beide danach leer).
    private func take() -> (String, String?) {
        let caption = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        let reply = replyTo?.id
        draft = ""
        replyTo = nil
        return (caption, reply)
    }

    private func preparing<T>(_ body: () async throws -> T) async rethrows -> T {
        MediaModel.shared.preparing += 1
        defer { MediaModel.shared.preparing -= 1 }
        return try await body()
    }

    /// „Einmal ansehen“: Foto immer inline in hoher Qualität, Video als Datei ohne Vorschaubild; ohne Bildunterschrift.
    private func sendViewOnce(_ item: PhotosPickerItem) async {
        await preparing {
            do {
                if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                    guard let movie = try await item.loadTransferable(type: PickedMovie.self) else { return }
                    let level = MediaModel.shared.quality == .original ? PhotoQuality.Level.high : MediaModel.shared.quality
                    let draft = try await VideoEncoder.prepare(movie.url, level: level)
                    await model.sendFile(draft, replyTo: nil, viewOnce: true)
                } else {
                    guard let data = try await item.loadTransferable(type: Data.self),
                          let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: .high) }).value else { return }
                    await model.sendViewOncePhoto(photo)
                }
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
    }

    private func sendVideoNote(_ url: URL) async {
        await preparing {
            do {
                let draft = try await VideoEncoder.prepare(url, level: .medium, videoNote: true)
                await model.sendFile(draft, replyTo: nil)
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
    }

    /// Gewählte Dateien vorbereiten (Kopie, Vorschaubild, Dauer) und im Dialog zeigen.
    private func pickFiles(_ urls: [URL], audio: Bool, replyTo: String?) async {
        var drafts = [FileDraft]()
        for url in urls {
            guard let draft = await preparing({ await DocumentFiles.prepare(url) }) else {
                MediaModel.shared.error = String(localized: "„\(url.lastPathComponent)“ lässt sich nicht lesen")
                continue
            }
            drafts.append(draft)
        }
        if !drafts.isEmpty { files = PickedFiles(drafts: drafts, audio: audio, replyTo: replyTo) }
    }

    /// Gewählte Kontakte als Karten in die Vorschau, dort lassen sich Felder abwählen (ShareContactsScreen der App).
    private func pickContacts(_ contacts: [CNContact]) {
        guard !contacts.isEmpty else { return }
        let cards = contacts.compactMap(ContactCards.card)
        guard !cards.isEmpty else {
            MediaModel.shared.error = String(localized: "Kontakt ließ sich nicht lesen")
            return
        }
        // Kurz warten, bis die Auswahl des Systems weg ist – sonst lässt sich das Sheet nicht zeigen.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { contactCards = ContactCardsPick(cards: cards) }
    }
}

/// Foto oder Video aus der Mediathek als Teil eines Albums (sendAlbum der App): Video umgewandelt als Datei, GIF und
/// „Original“ als Datei, sonst JPEG im Umschlag in der gewählten Qualität.
enum PickedMedia {
    static func prepare(_ item: PhotosPickerItem, level: PhotoQuality.Level, caption: String) async throws -> AlbumItem? {
        let types = item.supportedContentTypes
        if types.contains(where: { $0.conforms(to: .movie) }) {
            guard let movie = try await item.loadTransferable(type: PickedMovie.self) else { return nil }
            return .file(try await VideoEncoder.prepare(movie.url, level: level, caption: caption))
        }
        guard let data = try await item.loadTransferable(type: Data.self) else { return nil }
        let gif = types.contains { $0.conforms(to: .gif) }
        if gif || level == .original {
            let type = types.first { $0.conforms(to: .image) } ?? .jpeg
            let ext = type.preferredFilenameExtension ?? "jpg"
            let name = "IMG_\(Date().formatted(.iso8601.year().month().day().dateSeparator(.omitted)))_\(UUID().uuidString.prefix(6)).\(ext)"
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("pick-\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let url = dir.appendingPathComponent(name)
            try data.write(to: url)
            let image = UIImage(data: data)
            return .file(FileDraft(url: url, name: name, mime: type.preferredMIMEType ?? "image/jpeg", caption: caption,
                                   thumbnail: image.flatMap { PhotoQuality.thumbnail($0) },
                                   width: image.map { Int($0.size.width * $0.scale) } ?? 0, height: image.map { Int($0.size.height * $0.scale) } ?? 0))
        }
        guard let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: level) }).value else { return nil }
        return .photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption)
    }
}

// ---------------------------------------------------------------- Kontakte wählen

/// Kontaktauswahl des Systems (braucht keinen Kontaktzugriff). Sie lässt sich nicht in ein Sheet packen, daher präsentiert sie
/// ein unsichtbarer Controller selbst.
struct ContactPickerPresenter: UIViewControllerRepresentable {
    @Binding var isPresented: Bool
    let picked: ([CNContact]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIViewController { UIViewController() }

    func updateUIViewController(_ host: UIViewController, context: Context) {
        context.coordinator.parent = self
        guard isPresented, host.presentedViewController == nil else { return }
        let picker = CNContactPickerViewController()
        picker.delegate = context.coordinator
        DispatchQueue.main.async { host.present(picker, animated: true) }
    }

    @MainActor
    final class Coordinator: NSObject, @preconcurrency CNContactPickerDelegate {
        var parent: ContactPickerPresenter

        init(_ parent: ContactPickerPresenter) { self.parent = parent }

        func contactPicker(_ picker: CNContactPickerViewController, didSelect contacts: [CNContact]) {
            parent.isPresented = false
            parent.picked(Array(contacts.prefix(Cards.maxContacts)))
        }

        func contactPickerDidCancel(_ picker: CNContactPickerViewController) {
            parent.isPresented = false
        }
    }
}

// ---------------------------------------------------------------- Videonotiz aufnehmen

/// Videonotiz mit der Frontkamera (höchstens eine Minute); danach quadratisch 480 × 480.
struct VideoNoteCamera: UIViewControllerRepresentable {
    @Environment(\.dismiss) private var dismiss
    let recorded: (URL) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = [UTType.movie.identifier]
        picker.cameraCaptureMode = .video
        if UIImagePickerController.isCameraDeviceAvailable(.front) { picker.cameraDevice = .front }
        picker.videoMaximumDuration = 60
        picker.videoQuality = .typeHigh
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: VideoNoteCamera

        init(_ parent: VideoNoteCamera) { self.parent = parent }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            // Die Aufnahme liegt nur bis zum Ende dieses Aufrufs bereit.
            var copy: URL?
            if let url = info[.mediaURL] as? URL {
                let target = FileManager.default.temporaryDirectory.appendingPathComponent("note-\(UUID().uuidString).\(url.pathExtension)")
                if (try? FileManager.default.copyItem(at: url, to: target)) != nil { copy = target }
            }
            MainActor.assumeIsolated {
                parent.dismiss()
                if let copy { parent.recorded(copy) }
            }
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            MainActor.assumeIsolated { parent.dismiss() }
        }
    }
}

// ---------------------------------------------------------------- Standort senden

/// Standort senden (LocationPicker der App): aktuelle Position, Live-Standort für 15 min, 1 h bzw. 8 h, oder um den
/// Live-Standort des anderen bitten.
struct LocationSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var location: CLLocation?
    @State private var locating = true
    @State private var confirmLive: LiveDuration?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if let location {
                        Map(initialPosition: .region(MKCoordinateRegion(center: location.coordinate, latitudinalMeters: 500, longitudinalMeters: 500))) {
                            Marker("Du", coordinate: location.coordinate)
                        }
                        .id("\(location.coordinate.latitude),\(location.coordinate.longitude)")
                        .frame(height: 220)
                        .listRowInsets(EdgeInsets())
                    } else if locating {
                        HStack { ProgressView(); Text("Wird bestimmt …") }
                    } else {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Standort konnte nicht bestimmt werden.")
                            Text("Zum Teilen deines Standorts braucht MeshUp die Standortberechtigung.").font(.footnote).foregroundStyle(.secondary)
                            Button("Erneut versuchen") { Task { await locate() } }
                        }
                    }
                } footer: {
                    if let location { Text("Genauigkeit: ±\(Int(location.horizontalAccuracy)) m") }
                }
                Section {
                    Button { send(0) } label: { Label("Aktuellen Standort senden", systemImage: "mappin.circle") }
                        .disabled(location == nil)
                }
                // Broadcast-Listen: nur der aktuelle Standort (Live-Standort und die Bitte darum gehen nicht an Listen, wie in der App);
                // Gruppen ebenso (Annahme, Groups/Messenger+GroupMedia.swift).
                if !BroadcastRules.isListId(model.openChat ?? ""), model.openGroup(model.openChat ?? "") == nil {
                    Section {
                        ForEach(LiveDuration.all, id: \.ms) { d in
                            Button { confirmLive = d } label: { Label(d.title, systemImage: "location.fill.viewfinder") }
                        }
                        .disabled(location == nil)
                    } header: {
                        Text("Live-Standort teilen")
                    } footer: {
                        Text("Bis du es beendest oder die Zeit abläuft")
                    }
                    Section {
                        Button {
                            Task {
                                await model.requestLiveLocation()
                                dismiss()
                            }
                        } label: { Label("Um Live-Standort bitten", systemImage: "location.circle") }
                    }
                }
            }
            .navigationTitle("Standort senden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button { Task { await locate() } } label: { Image(systemName: "arrow.clockwise") }.accessibilityLabel("Neu bestimmen")
                }
            }
            .alert("Live-Standort teilen", isPresented: Binding(get: { confirmLive != nil }, set: { if !$0 { confirmLive = nil } }), presenting: confirmLive) { d in
                Button("Abbrechen", role: .cancel) {}
                Button("Teilen") { send(d.ms) }
            } message: { _ in
                Text("Die Teilnehmer dieses Chats sehen deinen Standort, solange du ihn teilst — auch wenn die App geschlossen ist.")
            }
            .task { await locate() }
        }
    }

    private func locate() async {
        locating = true
        location = await MediaModel.shared.live.current()
        locating = false
    }

    private func send(_ liveForMs: Int64) {
        guard let location else { return }
        Task {
            await model.sendLocation(location, liveForMs: liveForMs)
            dismiss()
        }
    }
}

// ---------------------------------------------------------------- Termin anlegen

/// Termin selbst eingeben (aus „Termin zum Senden“): Titel, Beginn/Ende bzw. ganztägig, Ort, Notiz – geht als iCalendar in
/// der Zone des Geräts hinaus.
struct EventComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Nach dem Senden (schließt auch die Terminauswahl).
    var sent: (() -> Void)?
    @State private var title = ""
    @State private var allDay = false
    @State private var start = EventComposer.nextHour()
    @State private var end = EventComposer.nextHour().addingTimeInterval(3600)
    @State private var place = ""
    @State private var notes = ""

    init(sent: (() -> Void)? = nil) { self.sent = sent }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Titel", text: $title)
                    TextField("Ort", text: $place)
                }
                Section {
                    Toggle("Ganztägig", isOn: $allDay)
                    DatePicker("Beginn", selection: $start, displayedComponents: allDay ? [.date] : [.date, .hourAndMinute])
                    DatePicker("Ende", selection: $end, in: start..., displayedComponents: allDay ? [.date] : [.date, .hourAndMinute])
                }
                Section("Notiz") { TextField("Notiz", text: $notes, axis: .vertical).lineLimit(2...6) }
            }
            .onChange(of: start) { old, new in
                // Ende rückt mit, die Dauer bleibt.
                end = new.addingTimeInterval(max(0, end.timeIntervalSince(old)))
            }
            .navigationTitle("Termin")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let event = makeEvent()
                        Task {
                            await model.sendEvent(event)
                            dismiss()
                            sent?()
                        }
                    }
                    .disabled(title.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }

    private func makeEvent() -> Cards.Event {
        let calendar = Calendar.current
        let place = place.trimmingCharacters(in: .whitespacesAndNewlines)
        let notes = notes.trimmingCharacters(in: .whitespacesAndNewlines)
        // Ganztägig: Ende ist der Tag danach (DTEND exklusiv wie in iCalendar).
        let s = allDay ? calendar.startOfDay(for: start) : start
        let e = allDay ? calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: end)) ?? end : end
        return Cards.Event(title: title.trimmingCharacters(in: .whitespacesAndNewlines), start: s, end: e, allDay: allDay, timeZone: .current,
                           location: place.isEmpty ? nil : place, description: notes.isEmpty ? nil : notes)
    }

    private static func nextHour() -> Date {
        let calendar = Calendar.current
        let now = Date()
        return calendar.date(bySettingHour: calendar.component(.hour, from: now), minute: 0, second: 0, of: now)?.addingTimeInterval(3600) ?? now
    }
}

// ---------------------------------------------------------------- Sprachnachricht aufnehmen

/// Aufnehmen und Senden (VoiceRecorder der App): Status an den Chat, bei der Höchstdauer automatisch senden.
@MainActor
enum VoiceComposer {
    static func begin(model: AppModel, replyTo: Binding<ChatMessage?>) async -> Bool {
        let recorder = MediaModel.shared.recorder
        VoiceViewOnce.shared.on = false
        guard await recorder.start() else { return false }
        recorder.onLimit = { Task { await send(model: model, replyTo: replyTo) } }
        recorder.signal = Task {
            while !Task.isCancelled {
                await model.sendRecording(true)
                try? await Task.sleep(nanoseconds: 4_000_000_000)
            }
        }
        return true
    }

    static func send(model: AppModel, replyTo: Binding<ChatMessage?>) async {
        let recorder = MediaModel.shared.recorder
        guard recorder.active else { return }
        let reply = replyTo.wrappedValue?.id
        // „Einmal ansehen“ nur, wenn festgestellt gesendet (Media/VoiceViewOnce.swift).
        let viewOnce = VoiceViewOnce.shared.take(locked: recorder.state == .recording(locked: true))
        let recording = await recorder.finish()
        await model.sendRecording(false)
        guard let recording else { return }
        replyTo.wrappedValue = nil
        await model.sendVoice(recording, replyTo: reply, viewOnce: viewOnce)
    }

    static func discard(model: AppModel) {
        MediaModel.shared.recorder.cancel()
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
        Task { await model.sendRecording(false) }
    }
}

/// Mikrofon statt „Senden“, solange das Feld leer ist: gedrückt halten = aufnehmen, loslassen = senden, nach oben ziehen =
/// feststellen, nach links ziehen = verwerfen; kurz tippen = festgestellt aufnehmen.
struct VoiceRecordButton: View {
    @Environment(AppModel.self) private var model
    @Binding var replyTo: ChatMessage?
    @State private var pressedAt: Date?
    @State private var drag = CGSize.zero
    @State private var discarded = false

    private var recorder: VoiceRecorder { MediaModel.shared.recorder }

    var body: some View {
        if recorder.state == .recording(locked: true) {
            Button { Task { await VoiceComposer.send(model: model, replyTo: $replyTo) } } label: {
                Image(systemName: "arrow.up.circle.fill").font(.system(size: 34))
            }
            .accessibilityLabel("Sprachnachricht senden")
            .accessibilityIdentifier("chat.voice.send")
        } else {
            Image(systemName: recorder.active ? "mic.circle.fill" : "mic.circle")
                .font(.system(size: 34))
                .foregroundStyle(recorder.active ? Color.red : Color.accentColor)
                .scaleEffect(recorder.active ? 1.3 : 1)
                .offset(x: recorder.active ? min(0, drag.width) : 0, y: recorder.active ? min(0, drag.height) / 3 : 0)
                .animation(.spring(duration: 0.2), value: recorder.active)
                .overlay(alignment: .top) {
                    if recorder.active {
                        Image(systemName: "lock")
                            .padding(8)
                            .background(.bar, in: Capsule())
                            .offset(y: -64)
                            .accessibilityHidden(true)
                    }
                }
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0).onChanged(changed).onEnded(ended))
                .accessibilityElement()
                .accessibilityLabel("Sprachnachricht aufnehmen")
                .accessibilityHint("Gedrückt halten zum Aufnehmen, loslassen zum Senden")
                .accessibilityAddTraits(.isButton)
                .accessibilityAction {
                    Task { if await VoiceComposer.begin(model: model, replyTo: $replyTo) { recorder.lock() } }
                }
                .accessibilityIdentifier("chat.voice")
        }
    }

    private func changed(_ value: DragGesture.Value) {
        if pressedAt == nil {
            pressedAt = Date()
            discarded = false
            Task {
                guard await VoiceComposer.begin(model: model, replyTo: $replyTo) else { return }
                // Schon losgelassen (Erlaubnis-Dialog bzw. kurzes Tippen): festgestellt weiter aufnehmen.
                if pressedAt == nil && !discarded { recorder.lock() }
            }
        }
        drag = value.translation
        guard recorder.state == .recording(locked: false) else { return }
        if value.translation.height < -70 {
            recorder.lock()
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            pressedAt = nil
            drag = .zero
        } else if value.translation.width < -110 {
            discarded = true
            VoiceComposer.discard(model: model)
        }
    }

    private func ended(_ value: DragGesture.Value) {
        let held = Date().timeIntervalSince(pressedAt ?? Date())
        pressedAt = nil
        drag = .zero
        guard !discarded, recorder.state == .recording(locked: false) else { return }
        if held < 0.35 {
            recorder.lock()
        } else {
            Task { await VoiceComposer.send(model: model, replyTo: $replyTo) }
        }
    }
}

/// Anstelle von Anhang und Textfeld, solange aufgenommen wird: Dauer, Live-Wellenform, Hinweise bzw. Verwerfen.
struct RecordingBar: View {
    @Environment(AppModel.self) private var model
    @State private var blink = false

    var body: some View {
        let recorder = MediaModel.shared.recorder
        let locked = recorder.state == .recording(locked: true)
        HStack(spacing: 8) {
            if locked {
                Button(role: .destructive) { VoiceComposer.discard(model: model) } label: { Image(systemName: "trash").font(.title3) }
                    .accessibilityLabel("Verwerfen")
            }
            Circle().fill(.red).frame(width: 10, height: 10).opacity(blink ? 0.2 : 1)
                .animation(.easeInOut(duration: 0.6).repeatForever(), value: blink)
                .onAppear { blink = true }
            Text(MessageMedia.duration(Int64(recorder.elapsed * 1000))).monospacedDigit()
            WaveformView(levels: recorder.levels, progress: 0).frame(height: 24)
            if locked { VoiceViewOnceToggle(chat: model.openChat) }
            if !locked {
                Text("‹ Verwerfen").font(.caption).foregroundStyle(.secondary).fixedSize()
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Aufnahme läuft")
    }
}

// ---------------------------------------------------------------- Kopfzeile, Fehler

/// „schreibt …“ bzw. „nimmt Sprachnachricht auf …“ unter dem Namen.
struct TypingLabel: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @State private var recording = false

    var body: some View {
        Text(recording ? "nimmt Sprachnachricht auf …" : "schreibt …")
            .font(.caption)
            .foregroundStyle(.tint)
            .task(id: chat) {
                while !Task.isCancelled {
                    recording = await model.isRecording(chat)
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                }
            }
    }
}

/// Fehler beim Senden von Medien als Hinweis.
struct MediaErrorAlert: ViewModifier {
    func body(content: Content) -> some View {
        let media = MediaModel.shared
        content.alert("Medien", isPresented: Binding(get: { media.error != nil }, set: { if !$0 { media.error = nil } })) {
            Button("OK", role: .cancel) { media.error = nil }
        } message: {
            Text(media.error ?? "")
        }
    }
}

extension View {
    func mediaErrors() -> some View { modifier(MediaErrorAlert()) }
}

// ---------------------------------------------------------------- Einstellungen

/// Qualität für Fotos und Videos (Einstellungen der App: Niedrig, Standard, Hoch, Original als Datei).
struct MediaSettingsSection: View {
    var body: some View {
        let media = MediaModel.shared
        Section {
            Picker("Fotos und Videos", selection: Binding(get: { media.quality }, set: { media.quality = $0 })) {
                ForEach(PhotoQuality.Level.allCases, id: \.self) { level in Text(level.title).tag(level) }
            }
        } header: {
            Text("Medien")
        } footer: {
            if media.quality == .original {
                Text("Unverändert als Datei, mit allen Metadaten (z. B. Aufnahmeort) — P2P von Gerät zu Gerät")
            } else {
                Text("Fotos gehen verkleinert und ohne Aufnahmeort hinaus. Dateien und Videos gehen direkt von Gerät zu Gerät; bis 50 MB lädt MeshUp sie automatisch.")
            }
        }
    }
}
