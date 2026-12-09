import MeshUpCore
import Observation
import UIKit

/// Profilbilder und Info der Kontakte und das eigene Profil für die Oberfläche. Lädt nach jeder Änderung im Kern nach
/// (AppModel) – Bilder nur, wenn sich ihre Prüfsumme geändert hat.
@MainActor
@Observable
final class ProfileModel {
    static let shared = ProfileModel()

    /// Profile je Schlüssel (Info, Prüfsummen, Push-Adresse); das eigene unter dem eigenen Schlüssel.
    private(set) var profiles: [String: PeerProfile] = [:]
    /// Profilbilder je Schlüssel.
    private(set) var avatars: [String: UIImage] = [:]
    private(set) var about = ""
    private(set) var photoVisibility: ProfileVisibility = .everyone
    private(set) var aboutVisibility: ProfileVisibility = .everyone

    private var messenger: Messenger? { AppModel.shared.messenger }

    func refresh() async {
        guard let m = messenger else { return }
        let all = await m.peerProfiles()
        for (key, p) in all where p.avatarHash != profiles[key]?.avatarHash || (p.avatarHash != nil && avatars[key] == nil) {
            avatars[key] = p.avatarHash == nil ? nil : await m.avatar(of: key).flatMap { UIImage(data: $0) }
        }
        for key in avatars.keys where all[key]?.avatarHash == nil { avatars[key] = nil }
        profiles = all
        about = await m.profileAbout
        photoVisibility = await m.photoVisibility
        aboutVisibility = await m.aboutVisibility
    }

    func avatar(_ key: String) -> UIImage? { avatars[key] }

    func about(of key: String) -> String { profiles[key]?.about ?? "" }

    func banner(of key: String) async -> UIImage? {
        await messenger?.banner(of: key).flatMap { UIImage(data: $0) }
    }

    /// Profil speichern: Bilder schon zugeschnitten (quadratisch bzw. 3:1) – hier kodiert wie in der App.
    func save(name: String, about: String, avatar: ImageEdit, banner: ImageEdit, photo: ProfileVisibility, aboutVisibility: ProfileVisibility) async {
        guard let m = messenger else { return }
        let avatarChange = await avatar.change { ProfileImages.avatarJPEG($0) }
        let bannerChange = await banner.change { ProfileImages.bannerJPEG($0) }
        await m.updateProfile(name: name, about: about, avatar: avatarChange, banner: bannerChange)
        await m.setProfileVisibility(photo: photo, about: aboutVisibility)
        await AppModel.shared.refresh()
    }

    /// Bild im Editor: lassen, entfernen oder ein neues (zugeschnittenes).
    enum ImageEdit {
        case keep
        case remove
        case set(UIImage)

        func change(_ encode: @escaping @Sendable (UIImage) -> Data?) async -> ProfileImageChange {
            switch self {
            case .keep: return .keep
            case .remove: return .remove
            case .set(let image):
                let data = await Task.detached { encode(image) }.value
                return data.map { .set($0) } ?? .keep
            }
        }
    }
}

/// Profilbild und Banner kodieren wie MediaFiles.encodeAvatar/encodeBanner: feste Größe, JPEG ab Qualität 88 in Schritten von 8
/// (bis 40), bis es unter die Grenze passt.
enum ProfileImages {
    nonisolated static func avatarJPEG(_ image: UIImage) -> Data? {
        let side = CGFloat(ProfileRules.avatarSize)
        return encode(image, size: CGSize(width: side, height: side), maxBytes: ProfileRules.maxAvatarBytes)
    }

    nonisolated static func bannerJPEG(_ image: UIImage) -> Data? {
        encode(image, size: CGSize(width: ProfileRules.bannerWidth, height: ProfileRules.bannerHeight), maxBytes: ProfileRules.maxBannerBytes)
    }

    nonisolated static func encode(_ image: UIImage, size: CGSize, maxBytes: Int) -> Data? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let scaled = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        var quality = 88
        var data = scaled.jpegData(compressionQuality: CGFloat(quality) / 100)
        while let d = data, d.count > maxBytes, quality > 40 {
            quality -= 8
            data = scaled.jpegData(compressionQuality: CGFloat(quality) / 100)
        }
        return data
    }

    /// Ausschnitt [crop] (Bildpunkte des aufrecht gezeichneten Bilds) als eigenes Bild.
    nonisolated static func crop(_ image: UIImage, to crop: CGRect) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: crop.size, format: format).image { _ in
            image.draw(in: CGRect(x: -crop.minX, y: -crop.minY, width: image.size.width, height: image.size.height))
        }
    }
}
