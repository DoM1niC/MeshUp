import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Teilen aus anderen Apps an MeshUp-Chats (Text, Links, Fotos, Videos, Dateien): Chats auswählen, optional ein Kommentar, senden. Gesendet wird
/// mit Kern, Datenbank und Identität aus dem gemeinsamen Bereich (App Group, Schlüsselbund-Gruppe) – die Erweiterung verbindet
/// sich kurz, stellt zu bzw. legt ins Postfach und trennt wieder.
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
    private(set) var chats: [ChatSummary] = []
    private(set) var images: [Data] = []
    /// Videos und Dateien (eigene Kopien; Media/SharedFiles.swift).
    private(set) var files: [URL] = []
    private(set) var sharedText = ""
    var selected = Set<String>()
    /// „Mein Status“ (ShareStatus/ShareAdditions.swift).
    var asStatus = false
    var comment = ""
    var query = ""

    private let context: NSExtensionContext?
    private var messenger: Messenger?

    init(context: NSExtensionContext?) {
        self.context = context
    }

    var visibleChats: [ChatSummary] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return chats }
        return chats.filter { $0.contact.displayName.localizedCaseInsensitiveContains(q) }
    }

    var canSend: Bool { phase == .ready && (!selected.isEmpty || asStatus) && (!images.isEmpty || !files.isEmpty || !messageText.isEmpty) }

    var canPostStatus: Bool { StatusPosting.canPost(text: messageText, photos: images.count, others: files.count) }

    /// Kommentar und geteilter Text bzw. Link in einer Nachricht (der Link zuletzt, damit die Vorschau passt).
    var messageText: String {
        [comment.trimmingCharacters(in: .whitespacesAndNewlines), sharedText].filter { !$0.isEmpty }.joined(separator: "\n")
    }

    func load() async {
        await readAttachments()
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
        // Gesperrte Chats verraten sich nicht – hier gar nicht (zum Entsperren braucht es die App, Account/ChatLockViews.swift).
        let locked = await m.lockedChats()
        chats = await m.chats().filter { !$0.contact.blocked && !$0.settings.archived && !locked.contains($0.contact.key) }
        // Vorschlag aus dem Teilen-Menü: dieser Chat ist schon ausgewählt.
        if let chat = ShareAdditions.suggestedChat(context), chats.contains(where: { $0.contact.key == chat }) { selected.insert(chat) }
        phase = .ready
    }

    func toggle(_ chat: String) {
        if selected.contains(chat) { selected.remove(chat) } else { selected.insert(chat) }
    }

    func send() async {
        guard canSend, let m = messenger else { return }
        phase = .sending
        let text = messageText
        let link = LinkPreviews.firstURL(in: text) != nil ? await LinkPreviews.fetch(for: text) : nil
        let photos = await Task.detached { [images] in images.compactMap { PhotoEncoder.encode($0) } }.value
        var drafts = [FileDraft]()
        for url in files { if let draft = await SharedFiles.prepare(url) { drafts.append(draft) } }
        if asStatus && canPostStatus { await StatusPosting.post(text: text, photos: images, with: m) }
        for chat in selected {
            // Fotos einzeln, die Bildunterschrift am ersten; Text ohne Foto als eigene Nachricht mit Linkvorschau.
            // Dateien danach (die Bildunterschrift am ersten, wenn es keine Fotos gibt); liefern kann sie später auch die App.
            for (i, var draft) in drafts.enumerated() {
                draft.caption = photos.isEmpty && i == 0 ? text : ""
                _ = try? await m.sendFile(draft, to: chat)
            }
            if photos.isEmpty && drafts.isEmpty {
                var draft = OutgoingMessage(text: text)
                draft.link = link
                _ = try? await m.send(draft, to: chat)
            }
            for (i, photo) in photos.enumerated() {
                var draft = OutgoingMessage(text: i == 0 ? text : "")
                draft.image = photo.jpeg
                draft.imageWidth = photo.width
                draft.imageHeight = photo.height
                _ = try? await m.send(draft, to: chat)
            }
        }
        // Ist die App vorn, stellt sie selbst zu (der Node hält je Gerät nur eine Steuerverbindung).
        if !AppGroup.appActive { await m.deliverOnce(timeout: 20) }
        context?.completeRequest(returningItems: nil)
    }

    func cancel() {
        context?.cancelRequest(withError: NSError(domain: "eu.threedns.meshup.ios.share", code: NSUserCancelledError))
    }

    // ---------------------------------------------------------------- geteilte Inhalte

    private func readAttachments() async {
        var texts = [String]()
        let providers = (context?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        for provider in providers.prefix(ShareAdditions.maxItems) {
            if let type = SharedFiles.fileType(provider) {
                if let url = await SharedFiles.load(provider, type: type) { files.append(url) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                if let data = await Self.data(provider, .image) { images.append(data) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                if let url = await Self.url(provider) { texts.append(url.absoluteString) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                if let text = await Self.text(provider) { texts.append(text) }
            }
        }
        sharedText = texts.joined(separator: "\n")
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
        @Bindable var model = model
        NavigationStack {
            Group {
                switch model.phase {
                case .loading:
                    ProgressView()
                case .noAccount:
                    ContentUnavailableView("MeshUp ist noch nicht eingerichtet", systemImage: "person.crop.circle.badge.questionmark",
                                           description: Text("Öffne MeshUp einmal und richte dein Profil ein."))
                case .ready, .sending:
                    List {
                        if !model.images.isEmpty || !model.files.isEmpty || !model.sharedText.isEmpty {
                            Section {
                                if !model.images.isEmpty {
                                    ScrollView(.horizontal, showsIndicators: false) {
                                        HStack {
                                            ForEach(Array(model.images.enumerated()), id: \.offset) { _, data in
                                                if let image = UIImage(data: data) {
                                                    Image(uiImage: image).resizable().scaledToFill().frame(width: 64, height: 64).clipShape(.rect(cornerRadius: 8))
                                                }
                                            }
                                        }
                                    }
                                }
                                ForEach(model.files, id: \.self) { url in
                                    Label(url.lastPathComponent, systemImage: "doc").lineLimit(1)
                                }
                                if !model.sharedText.isEmpty {
                                    Text(model.sharedText).font(.callout).foregroundStyle(.secondary).lineLimit(4)
                                }
                                TextField("Kommentar hinzufügen", text: $model.comment, axis: .vertical)
                            }
                        }
                        Section("Senden an") {
                            StatusShareRow(isOn: $model.asStatus, possible: model.canPostStatus)
                            if model.chats.isEmpty {
                                Text("Noch keine Chats").foregroundStyle(.secondary)
                            }
                            ForEach(model.visibleChats) { chat in
                                Button {
                                    model.toggle(chat.contact.key)
                                } label: {
                                    HStack {
                                        Text(chat.contact.displayName).foregroundStyle(.primary)
                                        Spacer()
                                        Image(systemName: model.selected.contains(chat.contact.key) ? "checkmark.circle.fill" : "circle")
                                            .foregroundStyle(model.selected.contains(chat.contact.key) ? Color.accentColor : .secondary)
                                    }
                                }
                            }
                        }
                    }
                    .searchable(text: $model.query, prompt: Text("Chats durchsuchen"))
                    .disabled(model.phase == .sending)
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
