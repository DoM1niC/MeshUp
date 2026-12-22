import CoreGraphics
import Foundation

/// Bild und Maske des Sticker-Editors zusammen: anwenden, gemeinsam zuschneiden, Motiv unter dem Finger, fertiges Motiv.
public extension CutoutMask {
    /// Als Graubild – so schneidet CGContext.clip(to:mask:) damit aus.
    func grayImage() -> CGImage? {
        guard let provider = CGDataProvider(data: Data(alpha) as CFData) else { return nil }
        return CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: provider, decode: nil, shouldInterpolate: true,
                       intent: .defaultIntent)
    }

    private static func context(_ width: Int, _ height: Int) -> CGContext? {
        guard width > 0, height > 0, width <= 8192, height <= 8192 else { return nil }
        return CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                         bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }

    private func draw(_ image: CGImage) -> CGContext? {
        guard let c = Self.context(width, height), let mask = grayImage() else { return nil }
        let all = CGRect(x: 0, y: 0, width: width, height: height)
        c.clip(to: all, mask: mask)
        c.draw(image, in: all)
        return c
    }

    /// Das Bild, soweit die Maske es zeigt (gleiche Größe wie die Maske).
    func applied(to image: CGImage) -> CGImage? { draw(image)?.makeImage() }

    /// Das ausgeschnittene Motiv ohne leeren Rand; nil = nichts zu sehen. Auch durchsichtige Stellen des Bilds selbst zählen als leer.
    func motif(of image: CGImage) -> CGImage? {
        guard let c = draw(image), let pixels = c.data else { return nil }
        var seen = CutoutMask(width: width, height: height)
        let bytes = pixels.assumingMemoryBound(to: UInt8.self)
        for i in seen.alpha.indices { seen.alpha[i] = bytes[i * 4 + 3] }
        guard let b = seen.bounds() else { return nil }
        return c.makeImage()?.cropping(to: CGRect(x: b.x, y: b.y, width: b.width, height: b.height))
    }

    /// Wie der Zuschnitt der App (Chats/CropEditor.swift): [turns] Vierteldrehungen gegen den Uhrzeigersinn, dann der Ausschnitt
    /// [crop] als Anteil des gedrehten Bilds.
    func transformed(turns: Int, crop: CGRect) -> CutoutMask {
        var m = self
        for _ in 0..<((4 - turns % 4) % 4) { m = m.rotated() }
        let r = Self.region(crop, m.width, m.height)
        return m.cropped(x: r.x, y: r.y, width: r.width, height: r.height)
    }

    /// Derselbe Zuschnitt für das Bild.
    static func transformed(_ image: CGImage, turns: Int, crop: CGRect) -> CGImage? {
        let t = ((turns % 4) + 4) % 4
        let w = t % 2 == 0 ? image.width : image.height, h = t % 2 == 0 ? image.height : image.width
        guard let c = context(w, h) else { return nil }
        c.translateBy(x: CGFloat(w) / 2, y: CGFloat(h) / 2)
        c.rotate(by: CGFloat(t) * .pi / 2)
        c.draw(image, in: CGRect(x: -CGFloat(image.width) / 2, y: -CGFloat(image.height) / 2, width: CGFloat(image.width), height: CGFloat(image.height)))
        let r = region(crop, w, h)
        return c.makeImage()?.cropping(to: CGRect(x: r.x, y: r.y, width: r.width, height: r.height))
    }

    private static func region(_ crop: CGRect, _ width: Int, _ height: Int) -> (x: Int, y: Int, width: Int, height: Int) {
        let r = CGRect(x: crop.minX * CGFloat(width), y: crop.minY * CGFloat(height), width: crop.width * CGFloat(width), height: crop.height * CGFloat(height))
            .integral.intersection(CGRect(x: 0, y: 0, width: width, height: height))
        guard !r.isNull, r.width >= 1, r.height >= 1 else { return (0, 0, width, height) }
        return (Int(r.minX), Int(r.minY), Int(r.width), Int(r.height))
    }

    /// Motiv unter dem Finger: das mit der größten Deckkraft an ([x], [y]), sonst das nächste im Umkreis [reach]; nil = dort ist keins.
    static func pick(_ subjects: [CutoutMask], _ x: Int, _ y: Int, reach: Int? = nil) -> Int? {
        var best: (index: Int, distance: Int, alpha: Int)?
        for (i, m) in subjects.enumerated() {
            let r = reach ?? max(m.width, m.height) / 20
            let cx = min(m.width - 1, max(0, x)), cy = min(m.height - 1, max(0, y))
            for ny in max(0, cy - r)...min(m.height - 1, cy + r) {
                for nx in max(0, cx - r)...min(m.width - 1, cx + r) {
                    let a = m[nx, ny]
                    let d = (nx - cx) * (nx - cx) + (ny - cy) * (ny - cy)
                    guard a >= 128, d <= r * r else { continue }
                    if best == nil || d < best!.distance || (d == best!.distance && a > best!.alpha) { best = (i, d, a) }
                }
            }
        }
        return best?.index
    }
}
