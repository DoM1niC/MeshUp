import CoreGraphics
import Foundation
import ImageIO

/// Einzelbild aus fremden Bilddaten: erst die Maße aus dem Kopf prüfen, dann verkleinert dekodieren.
public enum StillImage {
    /// Größere Vorlagen (Kante bzw. Fläche) werden gar nicht erst dekodiert.
    static let maxSide = 8192
    static let maxPixels = 4096 * 4096

    static func size(_ source: CGImageSource, _ index: Int = 0) -> CGSize? {
        guard let p = CGImageSourceCopyPropertiesAtIndex(source, index, [kCGImageSourceShouldCache: false] as CFDictionary) as? [CFString: Any],
              let w = (p[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue, let h = (p[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue,
              w > 0, h > 0, w <= maxSide, h <= maxSide, w * h <= maxPixels else { return nil }
        return CGSize(width: w, height: h)
    }

    static func image(_ source: CGImageSource, _ index: Int, maxPixel: Int) -> CGImage? {
        CGImageSourceCreateThumbnailAtIndex(source, index, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: max(1, maxPixel),
        ] as CFDictionary)
    }

    /// Erstes Bild, längste Kante höchstens [maxPixel].
    public static func decode(_ data: Data, maxPixel: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary), size(source) != nil else { return nil }
        return image(source, 0, maxPixel: maxPixel)
    }
}

/// Ein Sticker zum Abspielen: Lottie oder ein Bild (animiertes WebP, APNG, GIF über ImageIO; sonst ein Einzelbild). Gelesen wird
/// einmal, gezeichnet je Bild und Größe – beides gehört nicht auf den Haupt-Thread.
public final class StickerFrames: @unchecked Sendable {
    /// Höchstens so viele Bilder je Sekunde; Telegrams 60 werden halbiert.
    public static let maxRate = 30.0
    /// Mehr Bilder eines GIF/WebP/APNG spielen nicht mit, und größere Vorlagen bleiben stehen (jedes Bild müsste ganz dekodiert werden).
    static let maxImages = 600
    static let maxAnimatedPixels = 2048 * 2048

    private enum Source {
        case lottie(LottieAnimation, rate: Double)
        case images(CGImageSource)
    }

    private let source: Source
    /// ImageIO merkt sich das vorige Bild – nie zwei Threads zugleich.
    private let lock = NSLock()
    /// Pixel bzw. Einheiten der Datei.
    public let size: CGSize
    public let frameCount: Int
    /// Ein Durchlauf in Sekunden.
    public let duration: Double
    /// Ende jedes Bilds (nur ImageIO: ungleich lange Bilder).
    private let ends: [Double]

    public var isAnimated: Bool { frameCount > 1 }
    public var isLottie: Bool {
        if case .lottie = source { return true }
        return false
    }

    public init(_ animation: LottieAnimation) {
        let rate = min(Self.maxRate, animation.frameRate)
        source = .lottie(animation, rate: rate)
        size = animation.size
        duration = animation.duration
        frameCount = max(1, Int((animation.duration * rate).rounded(.up)))
        ends = []
    }

    private init?(image data: Data) {
        guard let s = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let size = StillImage.size(s) else { return nil }
        source = .images(s)
        self.size = size
        var ends = [Double]()
        let count = CGImageSourceGetCount(s)
        if count > 1, Int(size.width) * Int(size.height) <= Self.maxAnimatedPixels, Self.playable(s) {
            var at = 0.0
            for i in 0..<min(count, Self.maxImages) {
                at += Self.delay(s, i)
                ends.append(at)
            }
        }
        self.ends = ends
        frameCount = max(1, ends.count)
        duration = ends.last ?? 0
    }

    /// Lottie (auch gepackt) oder Bild; nil = nichts davon bzw. über den Grenzen.
    public static func load(_ data: Data) -> StickerFrames? {
        if MediaSniffer.imageMime(data) != nil { return StickerFrames(image: data) }
        return (try? LottieAnimation.load(data)).map(StickerFrames.init)
    }

    /// Mehrere Bilder heißt nur bei diesen Formaten Animation (TIFF, HEIC und ICO haben mehrere Seiten bzw. Größen).
    private static func playable(_ s: CGImageSource) -> Bool {
        guard let type = CGImageSourceGetType(s) as String? else { return false }
        return ["com.compuserve.gif", "public.png", "org.webmproject.webp"].contains(type)
    }

    /// Dauer eines Bilds; zu kurze (unter 20 ms) gelten wie in Browsern und auf Android als 100 ms.
    private static func delay(_ s: CGImageSource, _ index: Int) -> Double {
        guard let p = CGImageSourceCopyPropertiesAtIndex(s, index, [kCGImageSourceShouldCache: false] as CFDictionary) as? [CFString: Any] else { return 0.1 }
        for (dictionary, unclamped, clamped) in [
            (kCGImagePropertyWebPDictionary, kCGImagePropertyWebPUnclampedDelayTime, kCGImagePropertyWebPDelayTime),
            (kCGImagePropertyGIFDictionary, kCGImagePropertyGIFUnclampedDelayTime, kCGImagePropertyGIFDelayTime),
            (kCGImagePropertyPNGDictionary, kCGImagePropertyAPNGUnclampedDelayTime, kCGImagePropertyAPNGDelayTime),
        ] {
            guard let d = p[dictionary] as? [CFString: Any] else { continue }
            let v = (d[unclamped] as? NSNumber)?.doubleValue ?? (d[clamped] as? NSNumber)?.doubleValue ?? 0.1
            return v.isFinite && v >= 0.02 ? min(v, 10) : 0.1
        }
        return 0.1
    }

    /// Nummer des Bilds [time] Sekunden nach dem Start, endlos wiederholt.
    public func index(at time: Double) -> Int {
        guard frameCount > 1, duration > 0, time.isFinite, time > 0 else { return 0 }
        let t = time.truncatingRemainder(dividingBy: duration)
        switch source {
        case .lottie(_, let rate): return min(frameCount - 1, Int(t * rate))
        case .images:
            var lo = 0, hi = ends.count - 1
            while lo < hi {
                let mid = (lo + hi) / 2
                if ends[mid] > t { hi = mid } else { lo = mid + 1 }
            }
            return lo
        }
    }

    /// Bild Nummer [index], längste Kante höchstens [maxPixel].
    public func image(_ index: Int, maxPixel: Int) -> CGImage? {
        let i = min(frameCount - 1, max(0, index))
        switch source {
        case .lottie(let a, let rate): return LottieRenderer.image(a, frame: Double(i) / rate * a.frameRate, maxPixel: maxPixel)
        case .images(let s):
            lock.lock()
            defer { lock.unlock() }
            return StillImage.image(s, i, maxPixel: maxPixel)
        }
    }

    /// Standbild: das erste Bild, auf dem etwas zu sehen ist (viele Lottie-Sticker beginnen leer); nil = überall leer.
    public func still(maxPixel: Int) -> CGImage? {
        var best: (image: CGImage, seen: Double)?
        for part in [0, 0.25, 0.5, 0.75] {
            let i = Int(Double(frameCount) * part)
            guard let image = image(i, maxPixel: maxPixel) else { continue }
            let seen = Self.coverage(image)
            if seen > best?.seen ?? 0 { best = (image, seen) }
            if seen >= 0.02 { return image }
            if frameCount == 1 { break }
        }
        return best?.image
    }

    /// Anteil sichtbarer Pixel (0…1), grob an einer kleinen Fassung.
    static func coverage(_ image: CGImage) -> Double {
        let side = 32
        guard let ctx = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side, space: CGColorSpaceCreateDeviceGray(),
                                  bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue) else { return 0 }
        ctx.interpolationQuality = .medium
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
        guard let data = ctx.data else { return 0 }
        let p = data.bindMemory(to: UInt8.self, capacity: side * side)
        return Double((0..<(side * side)).reduce(0) { $0 + (p[$1] > 12 ? 1 : 0) }) / Double(side * side)
    }
}
