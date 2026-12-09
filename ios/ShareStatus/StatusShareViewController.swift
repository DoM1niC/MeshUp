import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Zweite Teilen-Erweiterung „Als Status teilen“ (ShareActivity mit status=true der App): Text oder Fotos aus einer anderen App
/// direkt als eigenen Status posten. Wie die Teilen-Erweiterung mit Kern, Datenbank und Identität aus dem gemeinsamen Bereich.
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
        case posting
        case noAccount
        case nothing
        case notPossible
    }

    private(set) var phase = Phase.loading
    private(set) var photos: [Data] = []
    /// Bildunterschrift je Foto – jedes wird ein eigener Status (nacheinander, wie im Status-Editor der App).
    var captions: [String] = []
    var text = ""
    var background = 0

    private let context: NSExtensionContext?
    private var messenger: Messenger?

    init(context: NSExtensionContext?) {
        self.context = context
    }

    var canPost: Bool { phase == .ready && StatusPosting.canPost(text: text, photos: photos.count, others: 0) }

    func load() async {
        var others = 0
        var texts = [String]()
        let providers = (context?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        for provider in providers.prefix(ShareAdditions.maxItems) {
            if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                if let data = await Self.data(provider, .image) { photos.append(data) }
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
        // Mit Fotos: geteilter Text bzw. Link als Bildunterschrift des ersten.
        captions = photos.indices.map { $0 == 0 ? text : "" }
        if others > 0 {
            phase = .notPossible
            return
        }
        guard StatusPosting.canPost(text: text, photos: photos.count, others: 0) else {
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
        phase = .ready
    }

    func nextBackground() {
        background = (background + 1) % StoryRules.backgrounds.count
    }

    func post() async {
        guard canPost, let m = messenger else { return }
        phase = .posting
        await StatusPosting.post(text: photos.isEmpty ? text : "", photos: photos, captions: captions,
                                 background: StoryRules.backgrounds[background], with: m)
        // Status gehen nur direkt an Kontakte, die gerade erreichbar sind; den Rest liefert die App später nach.
        if !AppGroup.appActive { await m.deliverOnce(timeout: 20) }
        context?.completeRequest(returningItems: nil)
    }

    func cancel() {
        context?.cancelRequest(withError: NSError(domain: "eu.threedns.meshup.ios.sharestatus", code: NSUserCancelledError))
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

struct StatusShareView: View {
    @Environment(StatusShareModel.self) private var model

    var body: some View {
        @Bindable var model = model
        NavigationStack {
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
                    ContentUnavailableView("Als Status gehen auf dem iPhone nur Text und Fotos", systemImage: "circle.dashed")
                case .ready, .posting:
                    Form {
                        if model.photos.isEmpty {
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
                        } else {
                            Section {
                                ForEach(model.photos.indices, id: \.self) { i in
                                    HStack(alignment: .top, spacing: 12) {
                                        if let image = UIImage(data: model.photos[i]) {
                                            Image(uiImage: image).resizable().scaledToFill()
                                                .frame(width: 72, height: 96).clipShape(.rect(cornerRadius: 8))
                                        }
                                        TextField("Bildunterschrift", text: $model.captions[i], axis: .vertical).lineLimit(1...4)
                                    }
                                }
                            } footer: {
                                if model.photos.count > 1 {
                                    Text("Jedes Foto wird ein eigener Status mit seiner Bildunterschrift.")
                                }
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
