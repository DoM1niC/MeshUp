import Foundation
import UIKit

/// Fotos für den Umschlag wie in der Android-App (data/MediaFiles.kt, Qualität „Standard“): längste Seite höchstens 1600 px,
/// JPEG ab Qualität 0,82, solange kleiner bis höchstens 350 KiB. EXIF fällt beim Neukodieren weg (kein Standort im Foto).
enum PhotoEncoder {
    static let maxSide: CGFloat = 1600
    static let maxBytes = 350 * 1024

    struct Encoded: Sendable {
        let jpeg: Data
        let width: Int
        let height: Int
    }

    static func encode(_ data: Data) -> Encoded? {
        guard let source = UIImage(data: data) else { return nil }
        var side = maxSide
        var quality: CGFloat = 0.82
        while true {
            let scale = min(1, side / max(source.size.width, source.size.height))
            let size = CGSize(width: (source.size.width * scale).rounded(), height: (source.size.height * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let image = UIGraphicsImageRenderer(size: size, format: format).image { _ in source.draw(in: CGRect(origin: .zero, size: size)) }
            guard let jpeg = image.jpegData(compressionQuality: quality) else { return nil }
            if jpeg.count <= maxBytes || (quality <= 0.5 && side <= 800) {
                return Encoded(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
            }
            if quality > 0.5 { quality -= 0.1 } else { side *= 0.8 }
        }
    }
}
