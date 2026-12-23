import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Vorschaubild einer Gruppe im Community-Stand (MediaFiles.groupThumb der App): mittig quadratisch, 96 px, JPEG bis 4 KiB.
enum CommunityThumbs {
    static let size = 96

    static func make(_ jpeg: Data, maxBytes: Int = CommunityCodec.maxGroupThumbBytes) -> Data? {
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        let side = min(image.width, image.height)
        guard side > 0, let square = image.cropping(to: CGRect(x: (image.width - side) / 2, y: (image.height - side) / 2, width: side, height: side)),
              let context = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        context.interpolationQuality = .high
        context.draw(square, in: CGRect(x: 0, y: 0, width: size, height: size))
        guard let small = context.makeImage() else { return nil }
        var quality = 0.8
        while quality >= 0.3 {
            if let out = encode(small, quality: quality), out.count <= maxBytes { return out }
            quality -= 0.1
        }
        return nil
    }

    private static func encode(_ image: CGImage, quality: Double) -> Data? {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(destination) ? data as Data : nil
    }
}
