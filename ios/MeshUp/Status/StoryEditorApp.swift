import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

// Status-Editor in der App: Umgebung aus AppModel, StatusModel, NetworksModel und StickerModel, die bisherigen Einstiege
// (PhotoStoryComposer, VideoStoryComposer – auch aus dem Chat, Chats/ChatViewExtras.swift) und die Kamera für einen Status.

extension StoryEditorContext {
    /// Umgebung der App: Erwähnen, wer den Status sehen darf, eigene Sticker, „Auch als WhatsApp-Status“, Status-Datenschutz,
    /// Zuschneiden; gepostet wird über den Kern, danach ggf. auch ins Netz.
    @MainActor static func app() -> StoryEditorContext {
        StoryEditorContext(
            mentionPeople: { await AppModel.shared.messenger?.storyMentionPeople() ?? [:] },
            stickers: {
                await StickerModel.shared.reload()
                return StickerModel.shared.stickers
            },
            stickerImage: { await StickerModel.shared.image($0) },
            stickersUsed: { ids in
                Task {
                    for id in ids { await AppModel.shared.messenger?.noteStickerUsed(id) }
                    await StickerModel.shared.reload()
                }
            },
            netTarget: NetworksModel.shared.statusTargetName,
            accent: MeshTheme.accent,
            onAccent: MeshTheme.onAccent,
            netDefault: NetworksModel.shared.statusDefault,
            privacy: { StatusModel.shared.privacy.mode },
            privacySheet: { AnyView(StoryPrivacyView()) },
            trimSheet: { url, range, done in AnyView(VideoTrimView(url: url, range: range, done: done)) },
            avatar: { key, name in AnyView(AvatarView(key: key, name: name, size: 36)) },
            post: { out in
                guard let m = AppModel.shared.messenger else { return }
                let id = try await StoryEditorPost.post(out, with: m)
                // „Auch als WhatsApp-Status“ (Networks/): danach, ohne darauf zu warten.
                if out.alsoNet { Task { await NetworksModel.shared.postStory(id) } }
                await StatusModel.shared.refresh()
            }
        )
    }
}

/// Neuer Fotostatus im Editor (aus der Mediathek, der Kamera, einer Collage oder dem Chat).
struct PhotoStoryComposer: View {
    @Environment(\.dismiss) private var dismiss
    @State private var image: UIImage?
    private let caption: String

    init(data: Data, caption: String = "") {
        _image = State(initialValue: UIImage(data: data))
        self.caption = caption
    }

    init(image: UIImage, caption: String = "") {
        _image = State(initialValue: image)
        self.caption = caption
    }

    var body: some View {
        if let image {
            StoryEditorView(source: .photo(image), context: .app(), initialCaption: caption, close: { dismiss() }, done: { dismiss() })
        } else {
            Color.black.ignoresSafeArea().onAppear { dismiss() }
        }
    }
}

/// Neuer Videostatus im Editor: Vorschau in Schleife, zuschneiden (höchstens 90 s wie bei WhatsApp), Ebenen, Bildunterschrift,
/// „Auch als WhatsApp-Status“. Gesendet wird umgewandelt auf 720p.
struct VideoStoryComposer: View {
    let url: URL
    var caption = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        StoryEditorView(source: .video(url), context: .app(), initialCaption: caption, close: { dismiss() }, done: { dismiss() })
    }
}

/// Kamera für einen Status (CameraModes.STATUS der App): Foto oder Video, danach der Editor. Annahme (iOS): die Kamera des Systems
/// wie im Chat (UIImagePickerController) – Videos höchstens so lang wie ein Status-Video.
struct StoryCameraPicker: UIViewControllerRepresentable {
    @Environment(\.dismiss) private var dismiss
    /// Gleich im Videomodus („Video“), sonst Foto („Kamera“).
    let video: Bool
    let captured: (CapturedMedia) -> Void

    static var available: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = [UTType.image.identifier, UTType.movie.identifier]
        picker.cameraCaptureMode = video ? .video : .photo
        picker.videoMaximumDuration = TimeInterval(StoryRules.maxVideoMs) / 1000
        picker.videoQuality = .typeHigh
        if UIImagePickerController.isCameraDeviceAvailable(.rear) { picker.cameraDevice = .rear }
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: StoryCameraPicker

        init(_ parent: StoryCameraPicker) { self.parent = parent }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            // Ein Video liegt nur bis zum Ende dieses Aufrufs bereit: kopieren.
            var result: CapturedMedia?
            if let url = info[.mediaURL] as? URL {
                let target = FileManager.default.temporaryDirectory.appendingPathComponent("status-camera-\(UUID().uuidString).\(url.pathExtension)")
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
