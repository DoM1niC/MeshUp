import MeshUpCore
import PhotosUI
import SwiftUI
import UIKit

/// Was die Kamera aufgenommen hat (Media/Camera/CameraScreen.swift).
enum CapturedMedia {
    case photo(UIImage)
    case video(URL)
}

/// Kamera im Chat (CameraLauncher der App) mit den Modi „Video · Foto · Videonotiz“. Fotos und Videos gehen in denselben Sendedialog
/// wie aus der Mediathek (Bildunterschrift samt Erwähnungen, Zuschneiden, Qualität, Planen), Videonotizen nach dem Ansehen gleich
/// hinaus. Videos nicht als Pseudonym (anonyme Gruppen: nur Fotos, wie CameraModes.forChat).
struct ChatCameraFlow: ViewModifier {
    @Environment(AppModel.self) private var model
    /// Startmodus; nil = zu.
    @Binding var start: CameraMode?
    @Binding var replyTo: ChatMessage?
    let abilities: ChatAbilities
    @State private var pick: AttachmentPick?
    /// Erst wenn die Kamera ganz zu ist: Aufnahme in den Sendedialog bzw. Galerie öffnen.
    @State private var shot: AttachmentPick?
    @State private var galleryNext = false
    @State private var showGallery = false
    @State private var gallery: [PhotosPickerItem] = []

    func body(content: Content) -> some View {
        content
            .fullScreenCover(item: Binding(get: { ChatCameraFlow.available ? start : nil }, set: { start = $0 }), onDismiss: closed) { mode in
                CameraScreen(modes: CameraModes.forChat(videos: abilities.videos, notes: abilities.videos), start: mode,
                             recipient: model.openChat.map { model.name(of: $0) }) { media in
                    shot = AttachmentPick(items: [MediaSendItem(captured: media)], replyTo: replyTo?.id)
                } noteTaken: { url in
                    let reply = replyTo?.id
                    replyTo = nil
                    Task { await ChatCameraFlow.sendNote(url, replyTo: reply) }
                } gallery: {
                    galleryNext = true
                }
            }
            .photosPicker(isPresented: $showGallery, selection: $gallery, maxSelectionCount: 30, selectionBehavior: .ordered,
                          matching: abilities.videos ? .any(of: [.images, .videos]) : .images, preferredItemEncoding: .current)
            .onChange(of: gallery) { _, items in
                guard !items.isEmpty else { return }
                gallery = []
                pick = AttachmentPick(items: items.map { MediaSendItem($0) }, replyTo: replyTo?.id)
            }
            .fullScreenCover(item: $pick) { p in
                MediaSendView(items: p.items, abilities: abilities, replyTo: p.replyTo) { replyTo = nil }
            }
            .onChange(of: start) { _, open in
                // Ohne Kamera (Simulator, eingeschränkt): Hinweis wie die App.
                if open != nil && !ChatCameraFlow.available {
                    start = nil
                    MediaModel.shared.error = String(localized: "Kamera nicht verfügbar")
                }
            }
    }

    private func closed() {
        if let shot { pick = shot } else if galleryNext { showGallery = true }
        shot = nil
        galleryNext = false
    }

    static var available: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }

    /// Videonotiz: Mitte als Quadrat, 480 × 480 (Media/MediaEncoders.swift).
    @MainActor
    static func sendNote(_ url: URL, replyTo: String?) async {
        MediaModel.shared.preparing += 1
        defer { MediaModel.shared.preparing -= 1 }
        do {
            let draft = try await VideoEncoder.prepare(url, level: .medium, videoNote: true)
            await AppModel.shared.sendFile(draft, replyTo: replyTo)
        } catch {
            MediaModel.shared.error = error.localizedDescription
        }
    }
}

extension View {
    func chatCamera(start: Binding<CameraMode?>, replyTo: Binding<ChatMessage?>, abilities: ChatAbilities) -> some View {
        modifier(ChatCameraFlow(start: start, replyTo: replyTo, abilities: abilities))
    }
}

/// Kamera-Knopf im leeren Eingabefeld (ChatInput der App: nur ohne Text und nicht beim Bearbeiten).
struct ChatCameraButton: View {
    @Binding var replyTo: ChatMessage?
    let abilities: ChatAbilities
    @State private var start: CameraMode?

    var body: some View {
        Button { start = .photo } label: {
            Image(systemName: "camera").font(.system(size: 18)).foregroundStyle(.secondary).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Kamera")
        .accessibilityIdentifier("chat.camera")
        .chatCamera(start: $start, replyTo: $replyTo, abilities: abilities)
    }
}

extension MediaSendItem {
    /// Aufnahme der Kamera im Sendedialog.
    init(captured: CapturedMedia, caption: String = "") {
        switch captured {
        case .photo(let image):
            self.init(source: nil, isVideo: false, caption: caption)
            original = image.scaledDown(maxSide: 4096)
            thumb = original?.preparingThumbnail(of: CGSize(width: 200, height: 200))
            ready = true
        case .video(let url):
            self.init(source: nil, isVideo: true, caption: caption)
            videoURL = url
        }
    }

    /// Aufnahme der Kamera fürs Album: Foto neu kodiert (bzw. als Datei in Originalqualität), Video umgewandelt.
    func prepareCaptured(level: PhotoQuality.Level, caption: String) async throws -> AlbumItem? {
        if let url = videoURL, isVideo {
            return .file(try await VideoEncoder.prepare(url, level: level, caption: caption))
        }
        guard let image = original else { return nil }
        if level == .original {
            guard let jpeg = await Task.detached(operation: { image.jpegData(compressionQuality: 0.95) }).value else { return nil }
            let name = "IMG_\(Date().formatted(.iso8601.year().month().day().dateSeparator(.omitted)))_\(UUID().uuidString.prefix(6)).jpg"
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("camera-\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let url = dir.appendingPathComponent(name)
            try jpeg.write(to: url)
            return .file(FileDraft(url: url, name: name, mime: "image/jpeg", caption: caption, thumbnail: PhotoQuality.thumbnail(image),
                                   width: Int(image.size.width * image.scale), height: Int(image.size.height * image.scale)))
        }
        guard let photo = await Task.detached(operation: { PhotoQuality.encode(image, level: level) }).value else { return nil }
        return .photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption)
    }
}
