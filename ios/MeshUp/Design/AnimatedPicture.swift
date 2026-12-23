import ImageIO
import SwiftUI
import UIKit

/// Animiertes GIF, WebP oder PNG in Schleife. Die Bilder werden einzeln beim Abspielen gelesen: So braucht auch ein langes GIF kaum
/// Speicher. Bis zum ersten Bild durchsichtig – das Standbild darunter bleibt zu sehen.
struct AnimatedPicture: UIViewRepresentable {
    enum Source: Equatable, Sendable {
        case file(URL)
        case data(Data)

        /// Mehr als ein Bild?
        var moves: Bool {
            let source: CGImageSource? = switch self {
            case .file(let url): CGImageSourceCreateWithURL(url as CFURL, nil)
            case .data(let data): CGImageSourceCreateWithData(data as CFData, nil)
            }
            return source.map(CGImageSourceGetCount) ?? 0 > 1
        }
    }

    let source: Source

    final class Player: UIImageView {
        /// Wechselt mit jedem Start und Halt: Die vorige Animation hört dann auf.
        private var run = 0
        private var shown: Source?

        func play(_ source: Source) {
            guard shown != source else { return }
            shown = source
            run += 1
            let mine = run
            let options = [kCGImageAnimationLoopCount: Double.infinity] as CFDictionary
            let frame: (Int, CGImage, UnsafeMutablePointer<Bool>) -> Void = { [weak self] _, image, stop in
                guard let self, self.run == mine else {
                    stop.pointee = true
                    return
                }
                self.layer.contents = image
            }
            switch source {
            case .file(let url): CGAnimateImageAtURLWithBlock(url as CFURL, options, frame)
            case .data(let data): CGAnimateImageDataWithBlock(data as CFData, options, frame)
            }
        }

        func halt() {
            run += 1
            shown = nil
        }
    }

    func makeUIView(context: Context) -> Player {
        let view = Player()
        view.layer.contentsGravity = .resizeAspectFill
        view.clipsToBounds = true
        view.isUserInteractionEnabled = false
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        return view
    }

    func updateUIView(_ view: Player, context: Context) { view.play(source) }

    static func dismantleUIView(_ view: Player, coordinator: ()) { view.halt() }
}
