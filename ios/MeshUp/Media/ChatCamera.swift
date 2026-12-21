import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Kamera im Chat für Fotos und Videos (CameraScreen der App, Modi „Video · Foto“). Annahme (iOS): die Kamera des Systems
/// (UIImagePickerController) – sie bringt Foto/Video, Front-/Rückkamera und Blitz selbst mit; danach geht die Aufnahme in
/// denselben Sendedialog wie Fotos aus der Mediathek (Bildunterschrift samt Erwähnungen, Zuschneiden, Qualität, Planen).
/// Videos nicht als Pseudonym (anonyme Gruppen: nur Fotos, wie CameraModes.forChat). Videonotizen bleiben im Anhangmenü.
enum CapturedMedia {
    case photo(UIImage)
    case video(URL)
}

struct ChatCameraPicker: UIViewControllerRepresentable {
    @Environment(\.dismiss) private var dismiss
    /// Videos erlaubt (nicht in anonymen Gruppen).
    let videos: Bool
    let captured: (CapturedMedia) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = videos ? [UTType.image.identifier, UTType.movie.identifier] : [UTType.image.identifier]
        picker.cameraCaptureMode = .photo
        if UIImagePickerController.isCameraDeviceAvailable(.rear) { picker.cameraDevice = .rear }
        if UIImagePickerController.isFlashAvailable(for: picker.cameraDevice) { picker.cameraFlashMode = .auto }
        picker.videoQuality = .typeHigh
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: ChatCameraPicker

        init(_ parent: ChatCameraPicker) { self.parent = parent }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            // Ein Video liegt nur bis zum Ende dieses Aufrufs bereit: kopieren.
            var result: CapturedMedia?
            if let url = info[.mediaURL] as? URL {
                let target = FileManager.default.temporaryDirectory.appendingPathComponent("camera-\(UUID().uuidString).\(url.pathExtension)")
                if (try? FileManager.default.copyItem(at: url, to: target)) != nil { result = .video(target) }
            } else if let image = info[.originalImage] as? UIImage {
                result = .photo(image)
            }
            let done = result
            MainActor.assumeIsolated {
                parent.dismiss()
                if let done { parent.captured(done) }
            }
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            MainActor.assumeIsolated { parent.dismiss() }
        }
    }
}

/// Kamera öffnen und die Aufnahme im Sendedialog zeigen; gesendet wird wie ein Album aus der Mediathek.
struct ChatCameraFlow: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var isPresented: Bool
    @Binding var replyTo: ChatMessage?
    @State private var pick: AttachmentPick?

    func body(content: Content) -> some View {
        content
            .fullScreenCover(isPresented: Binding(get: { isPresented && ChatCameraFlow.available }, set: { isPresented = $0 })) {
                ChatCameraPicker(videos: model.openChat.map { model.anonymousName($0) == nil } ?? true) { media in
                    pick = AttachmentPick(items: [MediaSendItem(captured: media)], replyTo: replyTo?.id)
                }
                .ignoresSafeArea()
            }
            .fullScreenCover(item: $pick) { p in
                MediaSendView(items: p.items, send: { items, level in
                    replyTo = nil
                    Task { await AttachmentPick.send(items, level: level, replyTo: p.replyTo) }
                }, schedule: { items, level, date in
                    replyTo = nil
                    Task { await AttachmentPick.schedule(items, level: level, replyTo: p.replyTo, at: date) }
                })
            }
            .onChange(of: isPresented) { _, open in
                // Ohne Kamera (Simulator, eingeschränkt): Hinweis wie die App.
                if open && !ChatCameraFlow.available {
                    isPresented = false
                    MediaModel.shared.error = String(localized: "Kamera nicht verfügbar")
                }
            }
    }

    static var available: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }
}

extension View {
    func chatCamera(isPresented: Binding<Bool>, replyTo: Binding<ChatMessage?>) -> some View {
        modifier(ChatCameraFlow(isPresented: isPresented, replyTo: replyTo))
    }
}

/// Kamera-Knopf im leeren Eingabefeld (ChatInput der App: nur ohne Text und nicht beim Bearbeiten).
struct ChatCameraButton: View {
    @Binding var replyTo: ChatMessage?
    @State private var open = false

    var body: some View {
        Button { open = true } label: {
            Image(systemName: "camera").font(.system(size: 18)).foregroundStyle(.secondary).padding(.horizontal, 10).padding(.vertical, 9)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Kamera")
        .accessibilityIdentifier("chat.camera")
        .chatCamera(isPresented: $open, replyTo: $replyTo)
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
