import Foundation

/// Gruppenbanner (ChatRepository.updateGroupImages der App): ein Bild im Format 3:1 über der Gruppeninfo, das Admins setzen bzw.
/// entfernen. Es reist wie das Gruppenbild im Stand mit (bannerHash in der signierten Stand-Nachricht, die Bytes daneben nur, wenn
/// sie sich geändert haben bzw. an neue Mitglieder); empfangen und gespeichert wird es schon in Messenger+Groups.
extension Messenger {
    /// Größtes Banner, das ein Admin verteilt (JPEG, MediaFiles.encodeBanner der App: 1200 × 400, höchstens 120 KiB).
    public static let groupBannerBytes = groupBannerMax / 2

    /// Banner der Gruppe [id] (JPEG); nil = keins.
    public func groupBanner(_ id: String) -> Data? { store.groupImages(id).banner }

    /// Gruppenbanner setzen bzw. entfernen (nil) – nur Admins einer aktiven Gruppe. Neue Version des Stands, an alle Mitglieder
    /// samt Bildern; wie in der App ohne Hinweis im Verlauf.
    public func setGroupBanner(_ id: String, _ jpeg: Data?) async {
        guard var g = store.group(id), g.active, isGroupAdmin(id) else { return }
        if let jpeg, jpeg.isEmpty || jpeg.count > Messenger.groupBannerBytes { return }
        let hash = jpeg.map(Messenger.imageHash)
        guard hash != g.bannerHash else { return }
        store.setGroupBanner(id, jpeg)
        g.bannerHash = hash
        g.version = nextGroupVersion(g)
        store.upsertGroup(g)
        await broadcastGroup(id, imagesChanged: true)
        emit(.changed(chat: id))
    }
}
