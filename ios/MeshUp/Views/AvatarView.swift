import MeshUpCore
import SwiftUI

/// Rundes Profilbild eines Kontakts (bzw. das eigene) – ohne Bild die Initialen ([Avatar]). [ring]: farbiger Ring für neue
/// Status, grauer für angesehene. Grüner Punkt = gerade verbunden.
struct AvatarView: View {
    let key: String
    let name: String
    var size: CGFloat = 48
    var online = false
    var ring: StoryRing = .none

    enum StoryRing {
        case none, unseen, seen
    }

    var body: some View {
        content
            .padding(ring == .none ? 0 : max(2, size * 0.06))
            .overlay {
                if ring != .none {
                    Circle().strokeBorder(ring == .unseen ? AnyShapeStyle(.tint) : AnyShapeStyle(Color(.systemGray3)), lineWidth: max(2, size * 0.05))
                }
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
