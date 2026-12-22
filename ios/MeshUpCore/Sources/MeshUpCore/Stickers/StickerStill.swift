import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Standbild eines laufenden Stickers als PNG – für Pakete, den Abgleich eigener Geräte, Netze und den Status.
public enum StickerStill {
    /// Zeichnet ein Standbild aus Lottie-Daten, höchstens StickerPacks.MAX_STILL_BYTES groß; nil = nichts zu sehen.
    static func render(_ data: Data) -> Data? {
        guard let frames = StickerFrames.load(data) else { return nil }
        return png(maxBytes: StickerPacking.maxStillBytes, sides: [320, 240, 160, 112, 80]) { frames.still(maxPixel: $0) }
    }

    /// Die größte Fassung aus [sides], die in [maxBytes] passt.
    static func png(maxBytes: Int, sides: [Int], _ image: (Int) -> CGImage?) -> Data? {
        for side in sides {
            guard let i = image(side) else { return nil }
            if let data = encode(i), data.count <= maxBytes { return data }
        }
        return nil
    }

    /// Bild eines Stickers aus einem geteilten Paket (Paketkarte): das Standbild bzw. das Medium, geprüft und verkleinert.
    public static func picture(_ d: StickerData, maxPixel: Int) -> CGImage? {
        if let still = d.still.flatMap({ StillImage.decode($0, maxPixel: maxPixel) }) { return still }
        guard let data = d.deflated ? StickerPacking.inflate(d.data, max: LottieLimits.maxBytes) : d.data else { return nil }
        return StickerFrames.load(data)?.still(maxPixel: maxPixel)
    }

    public static func encode(_ image: CGImage) -> Data? {
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, image, nil)
        return CGImageDestinationFinalize(dest) ? out as Data : nil
    }
}
