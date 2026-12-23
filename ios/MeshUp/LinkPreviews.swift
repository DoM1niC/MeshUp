import Foundation
import LinkPresentation
import MeshUpCore
import UIKit

/// Linkvorschau beim Senden (LinkPresentation): Titel und ein kleines JPEG wie in der Android-App (net/), höchstens 4 s.
enum LinkPreviews {
    /// Abschaltbar unter Datenschutz → Erweitert. Die Einstellung gehört zum Konto (PrivacySettings.linkPreviews); ihr Abbild in der
    /// App-Gruppe (Account/AccountModel.swift) lesen auch die Erweiterungen zum Teilen.
    static var enabled: Bool {
        get { AppGroup.defaults.object(forKey: "linkPreviews") as? Bool ?? true }
        set { AppGroup.defaults.set(newValue, forKey: "linkPreviews") }
    }

    static func firstURL(in text: String) -> URL? {
        guard let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        return detector.matches(in: text, range: range).compactMap(\.url).first { $0.scheme == "https" || $0.scheme == "http" }
    }

    @MainActor
    static func fetch(for text: String) async -> LinkPreview? {
        guard enabled, let url = firstURL(in: text) else { return nil }
        // Mit Proxy: LinkPresentation ginge daran vorbei – die Seite über den Proxy laden (Transport/ProxiedPage.swift im Kern).
        if NetProxy.current != nil {
            guard let page = await ProxiedPage.preview(url) else { return nil }
            return LinkPreview(url: url.absoluteString, title: page.title, description: nil, image: page.image.flatMap(UIImage.init(data:)).flatMap(small))
        }
        let provider = LPMetadataProvider()
        provider.timeout = 4
        guard let meta = try? await provider.startFetchingMetadata(for: url) else { return nil }
        var image: Data?
        if let item = meta.imageProvider {
            image = await withCheckedContinuation { (c: CheckedContinuation<Data?, Never>) in
                item.loadObject(ofClass: UIImage.self) { object, _ in
                    let ui = object as? UIImage
                    c.resume(returning: ui.flatMap { small($0) })
                }
            }
        }
        return LinkPreview(url: url.absoluteString, title: meta.title, description: nil, image: image)
    }

    /// Höchstens 320 Pixel an der längsten Seite, JPEG – passt bequem in den Umschlag.
    nonisolated static func small(_ image: UIImage) -> Data? {
        let scale = min(1, 320 / max(image.size.width, image.size.height))
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        let rendered = UIGraphicsImageRenderer(size: size).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
        return rendered.jpegData(compressionQuality: 0.7)
    }
}
