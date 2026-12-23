import MeshUpCore
import SwiftUI

/// Rundes Profilbild eines Kontakts (bzw. das eigene) – ohne Bild die Initialen ([Avatar]). [ring]: ein Bogen je laufendem Status,
/// ungesehene farbig, angesehene grau (StoryRingAvatar der App); das Bild wird dafür etwas kleiner, der Platz bleibt gleich.
/// Grüner Punkt = gerade verbunden.
struct AvatarView: View {
    let key: String
    let name: String
    var size: CGFloat = 48
    var online = false
    var ring: StoryRing = .none

    enum StoryRing: Equatable {
        case none
        /// Je Status in zeitlicher Folge: gesehen? Eigene ([own]) sind immer farbig.
        case stories([Bool], own: Bool = false)

        var unseen: Bool { if case .stories(let seen, _) = self { seen.contains(false) } else { false } }
    }

    private var ringWidth: CGFloat { max(2, size * 0.045) }

    var body: some View {
        content
            .scaleEffect(ring == .none ? 1 : 1 - 2 * (ringWidth + 1.5) / size)
            .overlay {
                if case .stories(let seen, let own) = ring { StoryRingView(seen: seen, own: own, width: ringWidth) }
            }
            .overlay(alignment: .bottomTrailing) {
                if online {
                    Circle()
                        .fill(.green)
                        .frame(width: size * 0.26, height: size * 0.26)
                        .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 2))
                }
            }
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var content: some View {
        if let image = ProfileModel.shared.avatar(key) {
            Image(uiImage: image)
                .resizable()
                .scaledToFill()
                .frame(width: size, height: size)
                .clipShape(Circle())
        } else {
            Avatar(name: name, key: key, size: size)
        }
    }
}

/// Ring aus einem Bogen je Status.
private struct StoryRingView: View {
    let seen: [Bool]
    let own: Bool
    let width: CGFloat

    /// Verlauf der App (UpdatesTab.STORY_GRADIENT), von unten links nach oben rechts.
    private static let gradient = Gradient(colors: [0xFEDA75, 0xFA7E1E, 0xD62976, 0x962FBF, 0x4F5BD5].map { (c: Int) in
        Color(red: Double(c >> 16 & 0xFF) / 255, green: Double(c >> 8 & 0xFF) / 255, blue: Double(c & 0xFF) / 255)
    })

    var body: some View {
        Canvas { ctx, box in
            let n = max(seen.count, 1)
            // Bei sehr vielen Status schrumpft die Lücke mit, sonst bliebe vom Bogen nichts übrig.
            let gap = n > 1 ? min(12, 180 / Double(n)) : 0
            let sweep = 360 / Double(n) - gap
            let radius = (min(box.width, box.height) - width) / 2
            let center = CGPoint(x: box.width / 2, y: box.height / 2)
            for i in 0..<n {
                let start = -90 + Double(i) * (sweep + gap) + gap / 2
                var arc = Path()
                arc.addArc(center: center, radius: radius, startAngle: .degrees(start), endAngle: .degrees(start + sweep), clockwise: false)
                let fresh = own || (i < seen.count && !seen[i])
                ctx.stroke(arc, with: fresh
                    ? .linearGradient(Self.gradient, startPoint: CGPoint(x: 0, y: box.height), endPoint: CGPoint(x: box.width, y: 0))
                    : .color(Color(.systemGray3)),
                    style: StrokeStyle(lineWidth: width, lineCap: n > 1 ? .round : .butt))
            }
        }
    }
}
