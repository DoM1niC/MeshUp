#if DEBUG
import ImageIO
import MeshUpCore
import UIKit
import UniformTypeIdentifiers

/// Nur für UI-Tests (Debug): `-MeshUpStickerTest YES` legt nach der Einrichtung den Kontakt „Ada“ an, der Sticker und ein Foto
/// schickt, und füllt die eigene Sammlung (StickerTestPeer im Kern). Alle Bilder erzeugt die App selbst.
enum StickerTestHooks {
    @MainActor
    static func start(_ messenger: Messenger) {
        guard UserDefaults.standard.bool(forKey: "MeshUpStickerTest") else { return }
        Task.detached {
            do {
                let photo = FileManager.default.temporaryDirectory.appendingPathComponent("sticker-\(UUID().uuidString).png")
                try picture(CGSize(width: 600, height: 400)) { c, size in
                    UIColor(red: 0.75, green: 0.85, blue: 0.95, alpha: 1).setFill()
                    c.fill(CGRect(origin: .zero, size: size))
                    UIColor(red: 0.85, green: 0.2, blue: 0.2, alpha: 1).setFill()
                    c.fillEllipse(in: CGRect(x: 180, y: 80, width: 240, height: 240))
                }.pngData()?.write(to: photo)
                let own = [number("1", .systemTeal), number("2", .systemIndigo)].compactMap { $0.pngData() }
                try await PlaybackTestPeer(phone: messenger).run(.init(lottie: lottie, animated: try apng(), photo: photo, own: own))
            } catch { NSLog("StickerTestHooks: %@", "\(error)") }
        }
    }

    private static func picture(_ size: CGSize, _ draw: (CGContext, CGSize) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { draw($0.cgContext, size) }
    }

    private static func number(_ text: String, _ color: UIColor) -> UIImage {
        picture(CGSize(width: 256, height: 256)) { c, size in
            color.setFill()
            c.fillEllipse(in: CGRect(origin: .zero, size: size).insetBy(dx: 16, dy: 16))
            (text as NSString).draw(at: CGPoint(x: 92, y: 50), withAttributes: [.font: UIFont.boldSystemFont(ofSize: 130), .foregroundColor: UIColor.white])
        }
    }

    /// Zeiger, der sich dreht: 8 Bilder je 0,1 s.
    private static func apng() throws -> Data {
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 8, nil) else { throw CocoaError(.fileWriteUnknown) }
        CGImageDestinationSetProperties(dest, [kCGImagePropertyPNGDictionary: [kCGImagePropertyAPNGLoopCount: 0]] as CFDictionary)
        for i in 0..<8 {
            let image = picture(CGSize(width: 200, height: 200)) { c, size in
                c.translateBy(x: size.width / 2, y: size.height / 2)
                c.rotate(by: CGFloat(i) * .pi / 4)
                UIColor.systemPurple.setFill()
                c.fill(CGRect(x: -12, y: -90, width: 24, height: 100))
            }
            guard let cg = image.cgImage else { continue }
            CGImageDestinationAddImage(dest, cg, [kCGImagePropertyPNGDictionary: [kCGImagePropertyAPNGDelayTime: 0.1]] as CFDictionary)
        }
        guard CGImageDestinationFinalize(dest) else { throw CocoaError(.fileWriteUnknown) }
        return out as Data
    }

    /// Hüpfender Ball mit Verlauf und Schatten, zwei Sekunden.
    private static let lottie = Data("""
    {"v":"5.7.4","fr":30,"ip":0,"op":60,"w":512,"h":512,"nm":"Ball","layers":[
     {"ty":4,"nm":"Ball","ip":0,"op":60,"st":0,"ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":0},"a":{"a":0,"k":[0,0,0]},"s":{"a":0,"k":[100,100,100]},
      "p":{"a":1,"k":[{"t":0,"s":[256,140,0],"i":{"x":0.6,"y":1},"o":{"x":0.4,"y":0}},{"t":30,"s":[256,370,0],"i":{"x":0.6,"y":1},"o":{"x":0.4,"y":0}},{"t":60,"s":[256,140,0]}]}},
      "shapes":[{"ty":"gr","it":[{"ty":"el","p":{"a":0,"k":[0,0]},"s":{"a":0,"k":[200,200]}},
       {"ty":"gf","t":2,"o":{"a":0,"k":100},"s":{"a":0,"k":[-40,-40]},"e":{"a":0,"k":[110,60]},"g":{"p":2,"k":{"a":0,"k":[0,1,0.8,0.3,1,0.95,0.35,0.05]}}},
       {"ty":"tr","p":{"a":0,"k":[0,0]},"a":{"a":0,"k":[0,0]},"s":{"a":0,"k":[100,100]},"r":{"a":0,"k":0},"o":{"a":0,"k":100}}]}]},
     {"ty":4,"nm":"Schatten","ip":0,"op":60,"st":0,"ks":{"o":{"a":0,"k":35},"r":{"a":0,"k":0},"p":{"a":0,"k":[256,478,0]},"a":{"a":0,"k":[0,0,0]},
      "s":{"a":1,"k":[{"t":0,"s":[60,100,100],"i":{"x":[0.6],"y":[1]},"o":{"x":[0.4],"y":[0]}},{"t":30,"s":[110,100,100],"i":{"x":[0.6],"y":[1]},"o":{"x":[0.4],"y":[0]}},{"t":60,"s":[60,100,100]}]}},
      "shapes":[{"ty":"gr","it":[{"ty":"el","p":{"a":0,"k":[0,0]},"s":{"a":0,"k":[180,28]}},{"ty":"fl","c":{"a":0,"k":[0,0,0,1]},"o":{"a":0,"k":100}},
       {"ty":"tr","p":{"a":0,"k":[0,0]},"a":{"a":0,"k":[0,0]},"s":{"a":0,"k":[100,100]},"r":{"a":0,"k":0},"o":{"a":0,"k":100}}]}]}]}
    """.utf8)
}
#endif
