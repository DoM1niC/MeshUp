import MeshUpCore
import UIKit

/// Bild bzw. GIF aus der Zwischenablage oder der Tastatur: gleich gesendet, ohne Sendedialog (receiveContent der App). Fotos in der
/// gewählten Qualität, GIFs unverändert als Datei, damit sie sich weiter bewegen.
enum PastedImage {
    @MainActor
    static func send(_ data: Data, gif: Bool, replyTo: String?) async {
        MediaModel.shared.preparing += 1
        defer { MediaModel.shared.preparing -= 1 }
        if gif {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("paste-\(UUID().uuidString).gif")
            if (try? data.write(to: url)) != nil {
                defer { try? FileManager.default.removeItem(at: url) }
                let image = UIImage(data: data)
                let draft = FileDraft(url: url, name: "GIF.gif", mime: "image/gif", thumbnail: image.flatMap { PhotoQuality.thumbnail($0) },
                                      width: Int(image?.size.width ?? 0), height: Int(image?.size.height ?? 0), gif: true)
                return await AppModel.shared.sendFile(draft, replyTo: replyTo)
            }
        }
        let level = MediaModel.shared.quality
        guard let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: level) }).value else {
            MediaModel.shared.error = String(localized: "Das Bild ließ sich nicht lesen.")
            return
        }
        await AppModel.shared.sendAlbum([.photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: "")], replyTo: replyTo)
    }
}
