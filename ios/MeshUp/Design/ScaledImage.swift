import UIKit

extension UIImage {
    /// Verkleinert auf höchstens [maxSide] Pixel an der längsten Seite (richtig gedreht).
    func scaledDown(maxSide: CGFloat) -> UIImage {
        let w = size.width * scale
        let h = size.height * scale
        let factor = min(1, maxSide / max(w, h))
        let target = CGSize(width: (w * factor).rounded(), height: (h * factor).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: target, format: format).image { _ in draw(in: CGRect(origin: .zero, size: target)) }
    }
}
