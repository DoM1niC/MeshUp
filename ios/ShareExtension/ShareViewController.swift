import AVFoundation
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

/// Ein geteiltes Foto oder Video – Teil des Albums, mit eigener Bildunterschrift (PendingMedia der App).
struct SharedMedia: Identifiable {
    enum Kind {
        case photo(Data, UTType)
        case video(URL)
    }

    let id = UUID()
    let kind: Kind
    let preview: UIImage?
    var caption = ""

    var isVideo: Bool {
        if case .video = kind { return true }
        return false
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
    private(set) var avatars: [String: UIImage] = [:]

    private let context: NSExtensionContext?
    private var messenger: Messenger?
    private var loadingAvatars = Set<String>()

    init(context: NSExtensionContext?) {
        self.context = context
    }

    var visibleGroups: [TargetGroup] { ChatTargets.filter(groups, query: query) }

    private var trimmedText: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var canSend: Bool { phase == .ready && (!selected.isEmpty || asStatus) && (!media.isEmpty || !files.isEmpty || !trimmedText.isEmpty) }

    /// Status: Text bzw. Fotos – je Foto ein Status mit seiner Bildunterschrift (wie nacheinander im Status-Editor der App).
    private var statusText: String { media.isEmpty ? text : "" }
    private var statusPhotoItems: [(data: Data, caption: String)] {
        media.compactMap { if case .photo(let data, _) = $0.kind { return (data, $0.caption) } else { return nil } }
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
        // Gesperrte Chats fehlen – entsperren lassen sie sich nur in der App.
        groups = await m.chatTargets()
        // Vorschlag aus dem Teilen-Menü: dieser Chat ist schon ausgewählt.
        if let chat = ShareAdditions.suggestedChat(context), groups.contains(where: { $0.chats.contains { $0.id == chat } }) { selected.insert(chat) }
        phase = .ready
    }

    func toggle(_ chat: String) {
        if selected.contains(chat) { selected.remove(chat) } else { selected.insert(chat) }
    }

    /// Profil- bzw. Gruppenbild eines Ziels, klein und einmal geladen.
    func loadAvatar(_ chat: ChatSummary) async {
        guard chat.broadcast == nil, avatars[chat.id] == nil, !loadingAvatars.contains(chat.id), let m = messenger else { return }
        loadingAvatars.insert(chat.id)
        let data = chat.group != nil ? m.store.groupImages(chat.id).avatar : m.store.avatar(of: chat.id)
        guard let data else { return }
        if let image = await Task.detached(operation: { ShareModel.thumbnail(data, side: 96) }).value { avatars[chat.id] = image }
    }

    func send() async {
        guard canSend, let m = messenger else { return }
        phase = .sending
        let targets = Array(selected)
        let level = quality
        let text = trimmedText
        // Fotos und Videos als Album: je Teil einmal vorbereitet (Videos umgewandelt, Fotos verkleinert bzw. im Original als Datei).
        var parts = [AlbumItem]()
        for item in media {
            let caption = item.caption.trimmingCharacters(in: .whitespacesAndNewlines)
            switch item.kind {
            case .photo(let data, let type):
                if level == .original || type.conforms(to: .gif) {
                    if let draft = SharedFiles.originalPhoto(data, type: type, caption: caption) { parts.append(.file(draft)) }
                } else if let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: level) }).value {
                    parts.append(.photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption))
                }
            case .video(let url):
                if let draft = await SharedFiles.prepare(url, level: level, caption: caption) { parts.append(.file(draft)) }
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
        await m.sendShared(parts, to: targets, asAlbum: true)
        await m.sendShared(documents, to: targets, asAlbum: false)
        // Alles steht in den Chats: schließen und im Hintergrund zustellen. Ist die App vorn, stellt sie selbst zu (der Node hält
        // je Gerät nur eine Steuerverbindung).
        if !AppGroup.appActive { ShareModel.deliverInBackground(m) }
        context?.completeRequest(returningItems: nil)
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
        for provider in providers.prefix(ShareAdditions.maxItems) {
            if let type = SharedFiles.fileType(provider) {
                guard let url = await SharedFiles.load(provider, type: type) else { continue }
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
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                if let url = await Self.url(provider) { texts.append(url.absoluteString) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                if let text = await Self.text(provider) { texts.append(text) }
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
                Section(group.section == .contacted ? "Zuletzt kontaktiert" : "Weitere Chats") {
                    ForEach(group.chats) { chat in
                        TargetRow(chat: chat, selected: model.selected.contains(chat.id)) { model.toggle(chat.id) }
                            .task(id: chat.id) { await model.loadAvatar(chat) }
                    }
                }
            }
        }
        .searchable(text: $model.query, prompt: Text("Chats durchsuchen"))
        .disabled(model.phase == .sending)
    }

    /// Was geteilt wird: Fotos und Videos je mit Bildunterschrift, Dateien, sonst der Text zum Bearbeiten; Qualität bei Medien.
    @ViewBuilder
    private var content: some View {
        @Bindable var model = model
        if !model.media.isEmpty || !model.files.isEmpty || !model.text.isEmpty {
            Section {
                ForEach($model.media) { $item in
                    HStack(alignment: .top, spacing: 12) {
                        ZStack(alignment: .bottomLeading) {
                            if let preview = item.preview {
                                Image(uiImage: preview).resizable().scaledToFill()
                            } else {
                                Color(.secondarySystemFill)
                            }
                            if item.isVideo {
                                Image(systemName: "video.fill").font(.caption2).foregroundStyle(.white).padding(4)
                            }
                        }
                        .frame(width: 56, height: 56)
                        .clipShape(.rect(cornerRadius: 8))
                        TextField("Bildunterschrift", text: $item.caption, axis: .vertical).lineLimit(1...4)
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
            }
        }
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
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? Color.accentColor : .secondary)
            }
        }
    }

    @ViewBuilder
    private var avatar: some View {
        if let image = model.avatars[chat.id] {
            Image(uiImage: image).resizable().scaledToFill()
        } else {
            let hue = Double(chat.id.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
            Circle()
                .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
                .overlay {
                    Image(systemName: chat.broadcast != nil ? "megaphone.fill" : chat.group != nil ? "person.3.fill" : "person.fill")
                        .font(.system(size: 16))
                        .foregroundStyle(.white)
                }
        }
    }
}
