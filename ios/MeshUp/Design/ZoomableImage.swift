import SwiftUI
import UIKit

/// Foto in groß wie in der Fotos-App: mit zwei Fingern oder Doppeltipp (dort, wo man tippt) vergrößern, vergrößert verschieben. Ohne
/// Vergrößerung gehen Wischgesten an die Seiten darum weiter.
struct ZoomableImage: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> ZoomScrollView { ZoomScrollView() }
    func updateUIView(_ view: ZoomScrollView, context: Context) { view.image = image }
}

final class ZoomScrollView: UIScrollView, UIScrollViewDelegate {
    private let picture = UIImageView()
    private var laidOut = CGSize.zero

    var image: UIImage? {
        get { picture.image }
        set {
            guard picture.image !== newValue else { return }
            let old = picture.image?.size
            picture.image = newValue
            // Vorschau und volles Foto haben dasselbe Seitenverhältnis: Die Vergrößerung bleibt, wenn das bessere Bild kommt.
            if let old, let new = newValue?.size, abs(old.width * new.height - new.width * old.height) < 0.02 * old.width * new.height { return }
            laidOut = .zero
            setNeedsLayout()
        }
    }

    init() {
        super.init(frame: .zero)
        delegate = self
        maximumZoomScale = 5
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        contentInsetAdjustmentBehavior = .never
        decelerationRate = .fast
        backgroundColor = .clear
        picture.contentMode = .scaleAspectFit
        picture.isAccessibilityElement = true
        picture.accessibilityTraits = .image
        picture.accessibilityLabel = String(localized: "Foto")
        addSubview(picture)
        let twice = UITapGestureRecognizer(target: self, action: #selector(doubleTapped))
        twice.numberOfTapsRequired = 2
        addGestureRecognizer(twice)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:)") }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != laidOut, bounds.width > 0, bounds.height > 0, let size = image?.size, size.width > 0, size.height > 0 {
            laidOut = bounds.size
            zoomScale = 1
            let fit = min(bounds.width / size.width, bounds.height / size.height)
            picture.frame = CGRect(x: 0, y: 0, width: size.width * fit, height: size.height * fit)
            contentSize = picture.frame.size
        }
        center()
    }

    /// Kleiner als der Bildschirm: in die Mitte.
    private func center() {
        let x = max(0, (bounds.width - picture.frame.width) / 2), y = max(0, (bounds.height - picture.frame.height) / 2)
        let inset = UIEdgeInsets(top: y, left: x, bottom: y, right: x)
        if contentInset != inset { contentInset = inset }
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }
    func scrollViewDidZoom(_ scrollView: UIScrollView) { center() }

    @objc private func doubleTapped(_ tap: UITapGestureRecognizer) {
        if zoomScale > 1.01 {
            setZoomScale(1, animated: true)
        } else {
            let point = tap.location(in: picture), side = CGSize(width: bounds.width / 2.5, height: bounds.height / 2.5)
            zoom(to: CGRect(x: point.x - side.width / 2, y: point.y - side.height / 2, width: side.width, height: side.height), animated: true)
        }
    }
}
