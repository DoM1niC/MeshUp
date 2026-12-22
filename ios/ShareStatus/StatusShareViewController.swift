import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Zweite Teilen-Erweiterung „Als Status teilen“ (ShareActivity mit status=true der App, ShareScreen.openStatus): Text wird ein
/// Textstatus; Fotos und Videos gehen nacheinander je in den Status-Editor wie in der App (MeshUp/Status/Editor), der geteilte
/// Text ist die Bildunterschrift des ersten. Wie die Teilen-Erweiterung mit Kern, Datenbank und Identität aus dem gemeinsamen
/// Bereich. Annahme (iOS): Ohne Zuschneiden gehen von langen Videos die ersten 90 s.
final class StatusShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        let model = StatusShareModel(context: extensionContext)
        let host = UIHostingController(rootView: StatusShareView().environment(model))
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
final class StatusShareModel {
    enum Phase: Equatable {
        case loading
        case ready
        case editing
        case posting
        case noAccount
        case nothing
        case notPossible
    }

    /// Ein geteiltes Foto bzw. Video – jedes wird im Editor ein eigener Status.
    enum Media {
        case photo(UIImage)
        case video(URL)
    }

    private(set) var phase = Phase.loading
    private(set) var media: [Media] = []
    /// Das Foto bzw. Video im Editor.
    private(set) var index = 0
    private(set) var posted = 0
    var text = ""
    var background = 0
    private(set) var privacy = StoryPrivacy.contacts
    private(set) var netTarget: String?

    private let context: NSExtensionContext?
    private var messenger: Messenger?

    init(context: NSExtensionContext?) {
        self.context = context
    }

    var canPost: Bool { phase == .ready && media.isEmpty && StatusPosting.canPost(text: text, photos: 0, others: 0) }

    func load() async {
        var others = 0
        var texts = [String]()
        let providers = (context?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        for provider in providers.prefix(ShareAdditions.maxItems) {
            if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                if let data = await Self.data(provider, .image), let image = UIImage(data: data) { media.append(.photo(image)) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier) {
                if let url = await Self.movie(provider) { media.append(.video(url)) }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
                      let url = await Self.url(provider), !url.isFileURL {
                texts.append(url.absoluteString)
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                      let t = await Self.text(provider) {
                texts.append(t)
            } else {
                others += 1
            }
        }
        text = texts.joined(separator: "\n")
        if others > 0 {
            phase = .notPossible
            return
        }
        guard StatusPosting.canPost(text: text, photos: media.count, others: 0) else {
            phase = .nothing
            return
        }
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
        privacy = await m.storyPrivacy.mode
        var names = [String]()
        for t in await m.netStatusTargets() where !names.contains(t.name) { names.append(t.name) }
        netTarget = names.isEmpty ? nil : names.formatted(.list(type: .and))
        // Mit Fotos bzw. Videos: gleich in den Editor, der geteilte Text bzw. Link ist die Bildunterschrift des ersten.
        phase = media.isEmpty ? .ready : .editing
    }

    /// Umgebung des Editors aus dem Messenger der Erweiterung – ohne Status-Datenschutz zum Antippen und ohne Zuschneiden.
    var editorContext: StoryEditorContext? {
        guard let m = messenger else { return nil }
        return StoryEditorContext(
            mentionPeople: { await m.storyMentionPeople() },
            stickers: { await m.myStickers() },
            stickerImage: { id in await Task.detached { m.myStickerPicture(id, maxPixel: 512) }.value.map { UIImage(cgImage: $0.image) } },
            stickersUsed: { ids in Task { for id in ids { await m.noteStickerUsed(id) } } },
            netTarget: netTarget,
            privacy: { [weak self] in self?.privacy ?? .contacts },
            post: { [weak self] out in
                let id = try await StoryEditorPost.post(out, with: m)
                if out.alsoNet { await m.postNetStory(id) }
                self?.posted += 1
            }
        )
    }

    /// Nächstes Foto bzw. Video in den Editor, nach dem letzten fertig.
    func next() async {
        if index + 1 < media.count {
            index += 1
        } else {
            await finish()
        }
    }

    /// Editor geschlossen: Was schon gepostet ist, bleibt – dann wie fertig, sonst abbrechen.
    func closeEditor() async {
        if posted > 0 { await finish() } else { cancel() }
    }

    private func finish() async {
        phase = .posting
        // Status gehen nur direkt an Kontakte, die gerade erreichbar sind; den Rest liefert die App später nach.
        if !AppGroup.appActive, let m = messenger { await m.deliverOnce(timeout: 20) }
        context?.completeRequest(returningItems: nil)
    }

    func nextBackground() {
        background = (background + 1) % StoryRules.backgrounds.count
    }

    func post() async {
        guard canPost, let m = messenger else { return }
        phase = .posting
        await StatusPosting.post(text: text, photos: [], background: StoryRules.backgrounds[background], with: m)
        await finish()
    }

    func cancel() {
        context?.cancelRequest(withError: NSError(domain: "eu.threedns.meshup.ios.sharestatus", code: NSUserCancelledError))
    }

    private static func data(_ provider: NSItemProvider, _ type: UTType) async -> Data? {
        await withCheckedContinuation { (c: CheckedContinuation<Data?, Never>) in
            _ = provider.loadDataRepresentation(for: type) { data, _ in c.resume(returning: data) }
        }
    }

    /// Video als eigene Kopie (die Datei des Anbieters gilt nur während des Aufrufs).
    private static func movie(_ provider: NSItemProvider) async -> URL? {
        await withCheckedContinuation { (c: CheckedContinuation<URL?, Never>) in
            _ = provider.loadFileRepresentation(forTypeIdentifier: UTType.movie.identifier) { url, _ in
                guard let url else { return c.resume(returning: nil) }
                let ext = url.pathExtension.isEmpty ? "mov" : url.pathExtension
                let target = FileManager.default.temporaryDirectory.appendingPathComponent("share-\(UUID().uuidString).\(ext)")
                c.resume(returning: (try? FileManager.default.copyItem(at: url, to: target)) != nil ? target : nil)
            }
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

struct StatusShareView: View {
    @Environment(StatusShareModel.self) private var model

    var body: some View {
        if model.phase == .editing, let context = model.editorContext, model.media.indices.contains(model.index) {
            editor(model.media[model.index], context: context).id(model.index)
        } else {
            form
        }
    }

    private func editor(_ media: StatusShareModel.Media, context: StoryEditorContext) -> some View {
        let source: StoryEditorView.Source
        switch media {
        case .photo(let image): source = .photo(image)
        case .video(let url): source = .video(url)
        }
        return StoryEditorView(source: source, context: context, initialCaption: model.index == 0 ? model.text : "",
                               close: { Task { await model.closeEditor() } }, done: { Task { await model.next() } })
    }

    private var form: some View {
        @Bindable var model = model
        return NavigationStack {
            Group {
                switch model.phase {
                case .loading:
                    ProgressView("Wird vorbereitet …")
                case .noAccount:
                    ContentUnavailableView("MeshUp ist noch nicht eingerichtet", systemImage: "person.crop.circle.badge.questionmark",
                                           description: Text("Öffne MeshUp einmal und richte dein Profil ein."))
                case .nothing:
                    ContentUnavailableView("Nichts zum Teilen", systemImage: "square.and.arrow.up")
                case .notPossible:
                    ContentUnavailableView("Als Status gehen nur Text, Fotos und Videos", systemImage: "circle.dashed")
                case .editing:
                    ProgressView()
                case .ready, .posting:
                    Form {
                        if model.media.isEmpty {
                            Section {
                                Text(model.text)
                                    .font(.title3.weight(.semibold))
                                    .foregroundStyle(.white)
                                    .multilineTextAlignment(.center)
                                    .lineLimit(12)
                                    .frame(maxWidth: .infinity, minHeight: 220)
                                    .padding()
                                    .background(StatusPosting.color(StoryRules.backgrounds[model.background]), in: .rect(cornerRadius: 12))
                                    .listRowInsets(EdgeInsets())
                                    .onTapGesture { model.nextBackground() }
                                    .accessibilityAddTraits(.isButton)
                                    .accessibilityHint(Text("Tippen ändert die Hintergrundfarbe"))
                            } footer: {
                                Text("Tippen ändert die Hintergrundfarbe")
                            }
                            Section("Text") {
                                TextField("Text", text: $model.text, axis: .vertical).lineLimit(2...8)
                            }
                        }
                        Section {
                        } footer: {
                            Text("24 Stunden sichtbar für die Kontakte, die deine Status-Einstellungen erlauben.")
                        }
                    }
                    .disabled(model.phase == .posting)
                }
            }
            .navigationTitle("Als Status teilen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Abbrechen") { model.cancel() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if model.phase == .posting {
                        ProgressView()
                    } else {
                        Button("Posten") { Task { await model.post() } }.disabled(!model.canPost)
                    }
                }
            }
        }
    }
}
