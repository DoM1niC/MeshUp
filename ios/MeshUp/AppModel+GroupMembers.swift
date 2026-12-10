import Foundation
import MeshUpCore
import UIKit

/// Mitglieder und Bilder einer Gruppe in der Oberfläche: was das Antippen eines Mitglieds öffnet, Kontaktanfrage aus der Gruppe,
/// Gruppenbild und -banner nach dem Zuschneiden – dünne Hüllen um den Kern (Groups/GroupContactRequests.swift,
/// Groups/Messenger+GroupBanner.swift).
extension AppModel {
    /// Was das Antippen von [key] in der Gruppe [group] öffnet (nichts, Kontaktanfrage oder Kontakt-Info).
    func groupMemberTap(_ key: String, in group: String) async -> GroupMemberTap {
        await messenger?.groupMemberTap(key, in: group) ?? .none
    }

    /// Kontaktanfrage an [key] aus der Gruppe [group]; false = nicht (mehr) möglich.
    func sendContactRequest(_ key: String, in group: String) async -> Bool {
        let sent = (try? await messenger?.sendContactRequest(key, in: group)) ?? false
        await refresh()
        return sent
    }

    /// Chat mit [key] öffnen (Reiter „Chats“) – bei Unbekannten mit „Hinzufügen/Blockieren“ wie eine Kontaktanfrage. Aus einer
    /// Gruppe [group] heraus: ohne Speichern, mit dem Namen aus der Gruppe (Messenger.startChat(withMember:), ChatRepository.startChat).
    func openDirectChat(_ key: String, from group: String? = nil) {
        guard let group else {
            pendingChat = key
            return
        }
        Task {
            await messenger?.startChat(withMember: key, in: group)
            pendingChat = key
        }
    }

    func groupBanner(_ id: String) async -> Data? { await messenger?.groupBanner(id) }

    /// Zugeschnittenes Gruppenbild (quadratisch, 384 px, JPEG bis 56 KiB wie MediaFiles.encodeAvatar der App).
    func setGroupAvatar(_ id: String, image: UIImage) async {
        guard let jpeg = await Task.detached(operation: { ProfileImages.avatarJPEG(image) }).value,
              jpeg.count <= ProfileRules.maxAvatarBytes else { return }
        await messenger?.setGroupAvatar(id, jpeg)
        await refresh()
    }

    /// Zugeschnittenes Gruppenbanner (3:1, 1200 × 400, JPEG bis 120 KiB wie MediaFiles.encodeBanner) bzw. entfernen (nil).
    func setGroupBanner(_ id: String, image: UIImage?) async {
        var jpeg: Data?
        if let image {
            guard let data = await Task.detached(operation: { ProfileImages.bannerJPEG(image) }).value,
                  data.count <= Messenger.groupBannerBytes else { return }
            jpeg = data
        }
        await messenger?.setGroupBanner(id, jpeg)
        await refresh()
    }
}
