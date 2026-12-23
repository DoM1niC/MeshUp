import AVFoundation
import LocalAuthentication
import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Teilen aus anderen Apps an MeshUp-Chats (Text, Links, Fotos, Videos, Dateien; ui/share/ShareScreen.kt): oben was geteilt wird –
/// Fotos und Videos mit eigener Bildunterschrift und Qualitätswahl, sonst der Text zum Bearbeiten (wie im Eingabefeld des Chats) –,
/// darunter „Mein Status“ und die Chats in Abschnitten („Zuletzt kontaktiert“, „Weitere Chats“) mit Bild, Suche und Mehrfachauswahl.
/// Gesendet wird mit Kern, Datenbank und Identität aus dem gemeinsamen Bereich (App Group, Schlüsselbund-Gruppe): Die Nachrichten
/// stehen sofort im Chat, die Erweiterung schließt sich, und zugestellt wird im Hintergrund (ProcessInfo.performExpiringActivity) –
/// was dabei nicht hinausgeht, liefert später die App bzw. das Postfach.
final class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        let model = ShareModel(context: extensionContext)
        let host = UIHostingController(rootView: ShareView().environment(model))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)
        Task { await model.load() }
    }
}

/// Ein geteiltes Foto oder Video – Teil des Albums, mit eigener Bildunterschrift und Bearbeitung (PendingMedia der App).
struct SharedMedia: Identifiable {
    enum Kind {
        case photo(Data, UTType)
        case video(URL)
    }

    let id = UUID()
    let kind: Kind
    var preview: UIImage?
    var caption = ""
    /// Zugeschnitten, gedreht bzw. bemalt (JPEG – fertig als Datei im Speicher bleibt die Erweiterung klein).
    var edited: Data?
    /// Ausschnitt des Videos in Sekunden (nil = ganz).
    var trim: ClosedRange<Double>?

    var isVideo: Bool {
        if case .video = kind { return true }
        return false
    }

    var videoURL: URL? { if case .video(let url) = kind { url } else { nil } }
    var isEdited: Bool { edited != nil || trim != nil }

    /// Foto zum Bearbeiten, verkleinert: Einer Erweiterung lässt iOS nur wenig Speicher.
    func editable() async -> UIImage? {
        guard case .photo(let data, _) = kind else { return nil }
        let source = edited ?? data
        return await Task.detached { UIImage(data: source)?.scaledDown(maxSide: 2048) }.value
    }
}

@MainActor
@Observable
final class ShareModel {
    enum Phase: Equatable {
        case loading
        case ready
        case sending
        case noAccount
    }

    private(set) var phase = Phase.loading
    private(set) var groups: [TargetGroup] = []
    /// Fotos und Videos (Album).
    var media: [SharedMedia] = []
    /// Übrige Dateien (eigene Kopien; Media/SharedFiles.swift).
    private(set) var files: [URL] = []
    /// Nachricht bzw. Bildunterschrift der ersten Datei – vorbelegt mit geteiltem Text und Link, frei zu bearbeiten.
    var text = ""
    var quality = PhotoQuality.Level.medium
    var selected = Set<String>()
    /// „Mein Status“ (ShareStatus/ShareAdditions.swift).
    var asStatus = false
    var query = ""
    /// So viele Teile ließen sich nicht übernehmen (mehr als 30, nicht lesbar).
    private(set) var skipped = 0
    /// Gewählte Kontakte aus den Netzen ohne Chat – ihn legt erst das Senden an.
    var selectedPeople: [NetPerson] = []
    /// Es gibt gesperrte Chats, die noch fehlen („Gesperrte Chats zeigen“).
    private(set) var offersLocked = false
    /// Hinweis nach dem Senden bzw. warum es nicht ging; [closing] = danach schließen.
    var notice: String?
    private var closing = false
    /// „Einmal ansehen“: ein einzelnes Foto oder Video an einen einzelnen Chat, der das kann.
    var viewOnceChosen = false
    private(set) var viewOncePossible = false
    private(set) var avatars: [String: UIImage] = [:]

    private let context: NSExtensionContext?
    private var messenger: Messenger?
    private var loadingAvatars = Set<String>()

    init(context: NSExtensionContext?) {
        self.context = context
    }

    var visibleGroups: [TargetGroup] { ChatTargets.filter(groups, query: query) }

    private var trimmedText: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var canSend: Bool {
        phase == .ready && (!selected.isEmpty || !selectedPeople.isEmpty || asStatus) && (!media.isEmpty || !files.isEmpty || !trimmedText.isEmpty)
    }

    var viewOnce: Bool { viewOnceChosen && viewOncePossible }

    /// Ohne Suche der Hinweis, dass es über sie mehr gibt (chat_forward_search_hint).
    var searchHint: Bool { query.trimmingCharacters(in: .whitespaces).isEmpty && groups.contains(where: \.searchOnly) }

    /// Status: Text bzw. Fotos – je Foto ein Status mit seiner Bildunterschrift (wie nacheinander im Status-Editor der App).
    private var statusText: String { media.isEmpty ? text : "" }
    private var statusPhotoItems: [(data: Data, caption: String)] {
        media.compactMap { if case .photo(let data, _) = $0.kind { return ($0.edited ?? data, $0.caption) } else { return nil } }
    }

    var canPostStatus: Bool {
        StatusPosting.canPost(text: statusText, photos: statusPhotoItems.count, others: files.count + media.filter(\.isVideo).count)
    }

    func load() async {
        let shared = await readAttachments()
        if let first = media.indices.first { media[first].caption = shared } else { text = shared }
        quality = AppGroup.defaults.string(forKey: "mediaQuality").flatMap(PhotoQuality.Level.init(rawValue:)) ?? .medium
        var config = MessengerConfiguration(
            databasePath: AppGroup.dataDirectory().appendingPathComponent("meshup.sqlite").path,
            nodes: AppGroup.defaults.stringArray(forKey: "nodes") ?? [MessengerConfiguration.defaultNode],
            lanEnabled: false
        )
        config.background = true
        guard let m = try? Messenger.open(secrets: AppGroup.secretStore(), configuration: config), await !m.profileName.isEmpty else {
            phase = .noAccount
            return
        }
        messenger = m
        // Gesperrte Chats fehlen, bis man sich ausweist ([showLocked]).
        groups = await m.chatTargets()
        offersLocked = await m.offersLockedTargets
        // Vorschlag aus dem Teilen-Menü: dieser Chat ist schon ausgewählt.
        if let chat = ShareAdditions.suggestedChat(context), groups.contains(where: { $0.chats.contains { $0.id == chat } }) { selected.insert(chat) }
        phase = .ready
    }

    func toggle(_ chat: String) {
        if selected.contains(chat) { selected.remove(chat) } else { selected.insert(chat) }
    }

    func toggle(_ person: NetPerson) {
        if let i = selectedPeople.firstIndex(where: { $0.id == person.id }) { selectedPeople.remove(at: i) } else { selectedPeople.append(person) }
    }

    /// „Gesperrte Chats zeigen“ (LockedChatsPickerRow der App): erst mit Face ID, Touch ID bzw. Code.
    func showLocked() async {
        guard let m = messenger else { return }
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil),
              (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "Gesperrte Chats zeigen"))) == true else { return }
        groups = await m.chatTargets(includeLocked: true)
        offersLocked = false
    }

    /// Nach jeder Änderung der Auswahl: Geht „Einmal ansehen“?
    func checkViewOnce() async {
        guard media.count == 1, files.isEmpty, !asStatus, selectedPeople.isEmpty, selected.count == 1, let chat = selected.first, let m = messenger else {
            viewOncePossible = false
            return
        }
        viewOncePossible = await m.abilities(chat).viewOnce.contains(media[0].isVideo ? .video : .photo)
    }

    func remove(_ item: SharedMedia) { media.removeAll { $0.id == item.id } }

    /// Bearbeitetes Foto übernehmen: als JPEG merken, Vorschau neu.
    func setEdited(_ id: UUID, _ image: UIImage) async {
        let data = await Task.detached { image.jpegData(compressionQuality: 0.92) }.value
        guard let data, let i = media.firstIndex(where: { $0.id == id }) else { return }
        media[i].edited = data
        media[i].preview = await Task.detached { ShareModel.thumbnail(data, side: 160) }.value ?? media[i].preview
    }

    func setTrim(_ id: UUID, _ range: ClosedRange<Double>?) {
        guard let i = media.firstIndex(where: { $0.id == id }) else { return }
        media[i].trim = range
    }

    func noticeRead() {
        notice = nil
        if closing { complete() }
    }

    private func complete() { context?.completeRequest(returningItems: nil) }

    /// Profil- bzw. Gruppenbild eines Ziels, klein und einmal geladen.
    func loadAvatar(_ chat: ChatSummary) async {
        guard chat.broadcast == nil, avatars[chat.id] == nil, !loadingAvatars.contains(chat.id), let m = messenger else { return }
        loadingAvatars.insert(chat.id)
        let data = chat.group != nil ? m.store.groupImages(chat.id).avatar : m.store.avatar(of: chat.id)
        await show(data, for: chat.id)
    }

    func loadAvatar(_ person: NetPerson) async {
        guard avatars[person.id] == nil, !loadingAvatars.contains(person.id), let m = messenger else { return }
        loadingAvatars.insert(person.id)
        await show(m.store.avatar(of: person.id), for: person.id)
    }

    private func show(_ data: Data?, for id: String) async {
        guard let data else { return }
        if let image = await Task.detached(operation: { ShareModel.thumbnail(data, side: 96) }).value { avatars[id] = image }
    }

    func send() async {
        guard canSend, let m = messenger else { return }
        phase = .sending
        var targets = Array(selected)
        var problem: String?
        if !selectedPeople.isEmpty {
            // Kontakte im Netz ohne Chat bekommen ihn jetzt über die Bridge; scheitert das, geht es trotzdem an die übrigen.
            await m.start()
            let resolved = await m.resolveTargets(chats: targets, people: selectedPeople)
            targets = resolved.chats
            if let first = resolved.failed.first {
                let names = resolved.failed.map(\.person.name).joined(separator: ", ")
                problem = String(localized: "Chat mit \(names) nicht möglich: \(ShareModel.reason(first.error))")
            }
            if targets.isEmpty && !asStatus {
                await m.stop()
                notice = problem
                phase = .ready
                return
            }
        }
        let level = quality
        let text = trimmedText
        if viewOnce, let chat = targets.first, let item = media.first {
            guard await sendOnce(item, level: level, to: chat, m) else {
                notice = String(localized: "Fotos bzw. Videos ließen sich nicht laden")
                phase = .ready
                return
            }
            if !AppGroup.appActive { ShareModel.deliverInBackground(m) }
            complete()
            return
        }
        // Fotos und Videos als Album: je Teil einmal vorbereitet (Videos umgewandelt, Fotos verkleinert bzw. im Original als Datei).
        var parts = [AlbumItem]()
        for item in media {
            let caption = item.caption.trimmingCharacters(in: .whitespacesAndNewlines)
            switch item.kind {
            case .photo(let original, let type):
                let data = item.edited ?? original
                if item.edited == nil && (level == .original || type.conforms(to: .gif)) {
                    if let draft = SharedFiles.originalPhoto(data, type: type, caption: caption) { parts.append(.file(draft)) }
                } else if let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: level == .original ? .high : level) }).value {
                    parts.append(.photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption))
                }
            case .video(let url):
                if let source = await ShareModel.cut(url, item.trim), let draft = await SharedFiles.prepare(source, level: level, caption: caption) {
                    parts.append(.file(draft))
                }
            }
        }
        var documents = [AlbumItem]()
        for (i, url) in files.enumerated() {
            // Bildunterschrift an der ersten Datei, wenn es keine Fotos und Videos gibt (ShareSender).
            if let draft = await SharedFiles.prepare(url, level: level, caption: media.isEmpty && i == 0 ? text : "") { documents.append(.file(draft)) }
        }
        if asStatus && canPostStatus {
            let items = statusPhotoItems
            await StatusPosting.post(text: statusText, photos: items.map(\.data), captions: items.map(\.caption), with: m)
        }
        if media.isEmpty && files.isEmpty && !text.isEmpty {
            // Nur Text: eine Nachricht mit Linkvorschau je Chat.
            let link = LinkPreviews.firstURL(in: text) != nil ? await LinkPreviews.fetch(for: text) : nil
            for chat in targets {
                var draft = OutgoingMessage(text: text)
                draft.link = link
                _ = try? await m.send(draft, to: chat)
            }
        }
        var failed = (media.count - parts.count) + (files.count - documents.count)
        failed += await m.sendShared(parts, to: targets, asAlbum: true)
        failed += await m.sendShared(documents, to: targets, asAlbum: false)
        if failed > 0, problem == nil {
            problem = failed == 1 ? String(localized: "1 Teil ließ sich nicht senden") : String(localized: "\(failed) Teile ließen sich nicht senden")
        }
        // Alles steht in den Chats: schließen und im Hintergrund zustellen. Ist die App vorn, stellt sie selbst zu (der Node hält
        // je Gerät nur eine Steuerverbindung).
        if !AppGroup.appActive { ShareModel.deliverInBackground(m) }
        if let problem {
            closing = true
            notice = problem
        } else {
            complete()
        }
    }

    /// „Einmal ansehen“: Foto im Umschlag (nie im Original), Video als Datei; ohne Bildunterschrift.
    private func sendOnce(_ item: SharedMedia, level: PhotoQuality.Level, to chat: String, _ m: Messenger) async -> Bool {
        switch item.kind {
        case .photo(let original, _):
            let data = item.edited ?? original
            guard let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: level == .original ? .high : level) }).value else { return false }
            return (try? await m.sendViewOncePhoto(jpeg: photo.jpeg, width: photo.width, height: photo.height, to: chat)) != nil
        case .video(let url):
            guard let source = await ShareModel.cut(url, item.trim), let draft = await SharedFiles.prepare(source, level: level) else { return false }
            return (try? await m.sendFile(draft, to: chat, viewOnce: true)) != nil
        }
    }

    /// Ausschnitt des Videos; nil = ließ sich nicht schneiden (dann lieber nicht ganz senden).
    private static func cut(_ url: URL, _ range: ClosedRange<Double>?) async -> URL? {
        guard let range else { return url }
        return try? await VideoTrim.export(url, range: range)
    }

    /// Warum es keinen Chat im Netz gab (NetText.startError der App, kurz).
    private static func reason(_ e: NetError) -> String {
        switch e.code {
        case "bad_request", "not_found": return String(localized: "Diese Nummer ist nicht im Netz")
        case "timeout": return String(localized: "Die Bridge antwortet nicht")
        default: return e.message ?? e.code
        }
    }

    func cancel() {
        context?.cancelRequest(withError: NSError(domain: "eu.threedns.meshup.ios.share", code: NSUserCancelledError))
    }

    /// Zustellen, nachdem sich die Erweiterung geschlossen hat: iOS gibt ihr dafür etwas Zeit; läuft sie ab, bleibt der Rest für
    /// die App und das Postfach.
    nonisolated static func deliverInBackground(_ m: Messenger) {
        ProcessInfo.processInfo.performExpiringActivity(withReason: "MeshUp stellt Geteiltes zu") { expired in
            guard !expired else { return }
            let done = DispatchSemaphore(value: 0)
            Task.detached {
                _ = await m.deliverOnce(timeout: 20)
                done.signal()
            }
            _ = done.wait(timeout: .now() + 25)
        }
    }

    // ---------------------------------------------------------------- geteilte Inhalte

    /// Liest Fotos, Videos, Dateien, Links und Text; liefert Text und Links zusammen.
    private func readAttachments() async -> String {
        var texts = [String]()
        let providers = (context?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        skipped = max(0, providers.count - ShareAdditions.maxItems)
        for provider in providers.prefix(ShareAdditions.maxItems) {
            if let type = SharedFiles.fileType(provider) {
                guard let url = await SharedFiles.load(provider, type: type) else {
                    skipped += 1
                    continue
                }
                if type.conforms(to: .movie) {
                    media.append(SharedMedia(kind: .video(url), preview: await ShareModel.videoPreview(url)))
                } else {
                    files.append(url)
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                let type = provider.registeredContentTypes.first { $0.conforms(to: .image) } ?? .jpeg
                if let data = await Self.data(provider, .image) {
                    let preview = await Task.detached(operation: { ShareModel.thumbnail(data, side: 160) }).value
                    media.append(SharedMedia(kind: .photo(data, type), preview: preview))
                } else {
                    skipped += 1
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                if let url = await Self.url(provider) { texts.append(url.absoluteString) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                if let text = await Self.text(provider) { texts.append(text) }
            } else {
                skipped += 1
            }
        }
        return texts.joined(separator: "\n")
    }

    nonisolated static func thumbnail(_ data: Data, side: CGFloat) -> UIImage? {
        guard let image = UIImage(data: data) else { return nil }
        return image.preparingThumbnail(of: CGSize(width: side, height: side * image.size.height / max(1, image.size.width))) ?? image
    }

    private static func videoPreview(_ url: URL) async -> UIImage? {
        let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 320, height: 320)
        return (try? await generator.image(at: .zero)).map { UIImage(cgImage: $0.image) }
    }

    private static func data(_ provider: NSItemProvider, _ type: UTType) async -> Data? {
        await withCheckedContinuation { (c: CheckedContinuation<Data?, Never>) in
            _ = provider.loadDataRepresentation(for: type) { data, _ in c.resume(returning: data) }
        }
    }

    private static func url(_ provider: NSItemProvider) async -> URL? {
        await withCheckedContinuation { (c: CheckedContinuation<URL?, Never>) in
            _ = provider.loadObject(ofClass: URL.self) { url, _ in c.resume(returning: url) }
        }
    }

    private static func text(_ provider: NSItemProvider) async -> String? {
        await withCheckedContinuation { (c: CheckedContinuation<String?, Never>) in
            _ = provider.loadObject(ofClass: String.self) { text, _ in c.resume(returning: text) }
        }
    }
}

struct ShareView: View {
    @Environment(ShareModel.self) private var model

    var body: some View {
        page.alert(model.notice ?? "", isPresented: Binding(get: { model.notice != nil }, set: { if !$0 { model.noticeRead() } })) {
            Button("OK", role: .cancel) {}
        }
    }

    private var page: some View {
        NavigationStack {
            Group {
                switch model.phase {
                case .loading:
                    ProgressView()
                case .noAccount:
                    ContentUnavailableView("MeshUp ist noch nicht eingerichtet", systemImage: "person.crop.circle.badge.questionmark",
                                           description: Text("Öffne MeshUp einmal und richte dein Profil ein."))
                case .ready, .sending:
                    ShareList()
                }
            }
            .navigationTitle("Teilen mit MeshUp")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Abbrechen") { model.cancel() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if model.phase == .sending {
                        ProgressView()
                    } else {
                        Button("Senden") { Task { await model.send() } }.disabled(!model.canSend)
                    }
                }
            }
        }
    }
}

/// Inhalt und Auswahl der Chats.
private struct ShareList: View {
    @Environment(ShareModel.self) private var model
    /// Teil im Editor, mit dem geladenen Bild.
    private struct Editing: Identifiable {
        let id: UUID
        let image: UIImage
    }
    @State private var cropping: Editing?
    @State private var marking: Editing?
    @State private var trimming: SharedMedia?

    /// Woran „Einmal ansehen“ hängt.
    private var choice: String { "\(model.selected.sorted().joined())|\(model.selectedPeople.count)|\(model.media.count)|\(model.asStatus)" }

    var body: some View {
        @Bindable var model = model
        List {
            content
            Section("Senden an") {
                StatusShareRow(isOn: $model.asStatus, possible: model.canPostStatus)
                if model.groups.isEmpty {
                    Text("Noch keine Chats").foregroundStyle(.secondary)
                }
            }
            ForEach(model.visibleGroups, id: \.section) { group in
                Section(Self.title(group.section)) {
                    ForEach(group.chats) { chat in
                        TargetRow(chat: chat, selected: model.selected.contains(chat.id)) { model.toggle(chat.id) }
                            .task(id: chat.id) { await model.loadAvatar(chat) }
                    }
                    ForEach(group.people) { person in
                        PersonRow(person: person, selected: model.selectedPeople.contains { $0.id == person.id }) { model.toggle(person) }
                            .task(id: person.id) { await model.loadAvatar(person) }
                    }
                }
            }
            if model.searchHint || model.offersLocked {
                Section {
                    if model.offersLocked {
                        Button { Task { await model.showLocked() } } label: { Label("Gesperrte Chats zeigen", systemImage: "lock") }
                            .accessibilityIdentifier("share.locked")
                    }
                } footer: {
                    if model.searchHint { Text("Kontakte aus deinen Netzen ohne Chat findest du über die Suche.") }
                }
            }
        }
        .task(id: choice) { await model.checkViewOnce() }
        .fullScreenCover(item: $cropping) { e in
            CropEditorView(image: e.image) { cut in Task { await model.setEdited(e.id, cut) } }
        }
        .fullScreenCover(item: $marking) { e in
            PhotoMarkupView(image: e.image) { out in Task { await model.setEdited(e.id, out) } }
        }
        .fullScreenCover(item: $trimming) { item in
            if let url = item.videoURL {
                VideoTrimView(url: url, range: item.trim) { range in model.setTrim(item.id, range) }
            }
        }
        .searchable(text: $model.query, prompt: Text("Chats durchsuchen"))
        .disabled(model.phase == .sending)
    }

    private static func title(_ section: TargetSection) -> String {
        switch section {
        case .contacted: return String(localized: "Zuletzt kontaktiert")
        case .chats: return String(localized: "Weitere Chats")
        case .network(let name): return String(localized: "Über \(name)")
        }
    }

    /// Bearbeiten wie im Sendedialog der App: Fotos zuschneiden, drehen, bemalen und beschriften, Videos kürzen.
    @ViewBuilder
    private func tools(_ item: SharedMedia) -> some View {
        if item.isVideo {
            Button { trimming = item } label: { Label("Video zuschneiden", systemImage: "scissors") }
        } else {
            Button { Task { if let image = await item.editable() { cropping = Editing(id: item.id, image: image) } } } label: {
                Label("Zuschneiden und drehen", systemImage: "crop.rotate")
            }
            Button { Task { if let image = await item.editable() { marking = Editing(id: item.id, image: image) } } } label: {
                Label("Zeichnen und Text", systemImage: "pencil.tip.crop.circle")
            }
        }
        if model.media.count > 1 {
            Button(role: .destructive) { model.remove(item) } label: { Label("Entfernen", systemImage: "trash") }
        }
    }

    /// Was geteilt wird: Fotos und Videos je mit Bildunterschrift, Dateien, sonst der Text zum Bearbeiten; Qualität bei Medien.
    @ViewBuilder
    private var content: some View {
        @Bindable var model = model
        if !model.media.isEmpty || !model.files.isEmpty || !model.text.isEmpty || model.skipped > 0 {
            Section {
                ForEach($model.media) { $item in
                    HStack(spacing: 12) {
                        ZStack(alignment: .bottomLeading) {
                            if let preview = item.preview {
                                Image(uiImage: preview).resizable().scaledToFill()
                            } else {
                                Color(.secondarySystemFill)
                            }
                            if item.isVideo || item.isEdited {
                                Image(systemName: item.trim != nil ? "scissors" : item.isVideo ? "video.fill" : "pencil")
                                    .font(.caption2).foregroundStyle(.white).padding(4)
                                    .shadow(radius: 2)
                            }
                        }
                        .frame(width: 56, height: 56)
                        .clipShape(.rect(cornerRadius: 12))
                        if model.viewOnce {
                            Text("Bei „Einmal ansehen“ ohne Bildunterschrift").font(.subheadline).foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        } else {
                            TextField("Bildunterschrift", text: $item.caption, axis: .vertical).lineLimit(1...4)
                        }
                        Menu { tools(item) } label: {
                            Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("Bearbeiten")
                        .accessibilityIdentifier("share.edit")
                    }
                }
                ForEach(model.files, id: \.self) { url in
                    Label(url.lastPathComponent, systemImage: "doc").lineLimit(1)
                }
                if model.media.isEmpty {
                    TextField(model.files.isEmpty ? "Nachricht" : "Bildunterschrift", text: $model.text, axis: .vertical).lineLimit(1...8)
                }
                if !model.media.isEmpty {
                    Picker("Qualität", selection: $model.quality) {
                        ForEach(PhotoQuality.Level.allCases, id: \.self) { level in Text(level.title).tag(level) }
                    }
                }
                if model.viewOncePossible {
                    Toggle("Einmal ansehen", systemImage: "1.circle", isOn: $model.viewOnceChosen)
                        .accessibilityIdentifier("share.viewOnce")
                }
            } footer: {
                if model.skipped > 0 {
                    Label(model.skipped == 1 ? "1 Teil konnte nicht übernommen werden" : "\(model.skipped) Teile konnten nicht übernommen werden",
                          systemImage: "exclamationmark.triangle")
                        .foregroundStyle(.red)
                }
            }
        }
    }
}

/// Ein Kontakt aus einem Netz ohne Chat: Bild, Name, Nummer und Auswahl.
private struct PersonRow: View {
    @Environment(ShareModel.self) private var model
    let person: NetPerson
    let selected: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(spacing: 12) {
                Group {
                    if let image = model.avatars[person.id] {
                        Image(uiImage: image).resizable().scaledToFill()
                    } else {
                        Placeholder(id: person.id, symbol: "person.fill")
                    }
                }
                .frame(width: 40, height: 40)
                .clipShape(Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(person.name).foregroundStyle(.primary).lineLimit(1)
                    if let line = person.line { Text(line).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer()
                SelectionMark(selected: selected)
            }
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct SelectionMark: View {
    let selected: Bool

    var body: some View {
        Image(systemName: selected ? "checkmark.circle.fill" : "circle")
            .foregroundStyle(selected ? Color.accentColor : .secondary)
            .accessibilityHidden(true)
    }
}

/// Farbiger Kreis mit Zeichen, solange es kein Bild gibt.
private struct Placeholder: View {
    let id: String
    let symbol: String

    var body: some View {
        let hue = Double(id.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
        Circle()
            .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
            .overlay { Image(systemName: symbol).font(.system(size: 16)).foregroundStyle(.white) }
    }
}

/// Ein Chat: Bild, Name (Gruppe bzw. Broadcast-Liste darunter) und Auswahl.
private struct TargetRow: View {
    @Environment(ShareModel.self) private var model
    let chat: ChatSummary
    let selected: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(spacing: 12) {
                avatar.frame(width: 40, height: 40).clipShape(Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(ChatTargets.title(chat)).foregroundStyle(.primary).lineLimit(1)
                    if chat.broadcast != nil {
                        Text("Broadcast-Liste").font(.caption).foregroundStyle(.secondary)
                    } else if chat.group != nil {
                        Text("Gruppe").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                SelectionMark(selected: selected)
            }
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder
    private var avatar: some View {
        if let image = model.avatars[chat.id] {
            Image(uiImage: image).resizable().scaledToFill()
        } else {
            Placeholder(id: chat.id, symbol: chat.broadcast != nil ? "megaphone.fill" : chat.group != nil ? "person.3.fill" : "person.fill")
        }
    }
}
