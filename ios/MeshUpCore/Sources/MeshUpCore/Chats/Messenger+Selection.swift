import Foundation

/// Regeln der Auswahl mehrerer Nachrichten (ChatScreen.kt der App: Leiste mit Antworten, Bearbeiten, Stern, Kopieren, Weiterleiten,
/// Löschen und ⋮-Menü; ChatRepository.canStar/isForwardable).
public enum SelectionRules {
    /// Markieren geht bei allem, was jemand geschrieben oder geschickt hat – nicht bei Hinweisen, Anrufen und „Einmal ansehen“.
    public static func canStar(_ m: ChatMessage) -> Bool {
        !m.deleted && m.kind != .system && m.media?.viewOnce == nil
    }

    /// Weiterleiten: Text, Foto, Sprachnachricht, Datei, Standort, Kontakt, Termin, Sticker(-Paket) – nicht gelöscht, nicht
    /// „Einmal ansehen“; keine Umfragen, Bitten um den Standort, Hinweise, Anrufe und geteilten Status.
    public static func isForwardable(_ m: ChatMessage) -> Bool {
        !m.deleted && m.kind == .text && m.media?.viewOnce == nil && m.poll == nil && m.media?.locationRequest == nil && !m.sharedStory
    }

    /// Texte zum Kopieren, Zeile für Zeile in der Reihenfolge von [messages], der des Chats (Bildunterschriften zählen mit); nil =
    /// nichts zu kopieren.
    public static func copyText(_ messages: [ChatMessage]) -> String? {
        let texts = messages.filter {
            !$0.deleted && $0.kind != .system && $0.media?.viewOnce == nil && $0.media?.locationRequest == nil && !$0.sharedStory && !$0.text.isEmpty
        }.map(\.text)
        return texts.isEmpty ? nil : texts.joined(separator: "\n")
    }

    /// „Für alle löschen“ nur, wenn es für alle Ausgewählten geht: eigene, nicht gelöschte Nachrichten (keine Hinweise und Anrufe) –
    /// bzw. fremde, die man als Admin oder Moderator löschen darf ([moderatable]).
    public static func canDeleteForEveryone(_ messages: [ChatMessage], moderatable: Set<String> = []) -> Bool {
        !messages.isEmpty && messages.allSatisfy { ($0.outgoing && !$0.deleted && $0.kind != .system) || moderatable.contains($0.id) }
    }
}

/// Weitergeleitete Teile eines Albums (ForwardAlbums.kt der App): Stammen mehrere ausgewählte Teile aus demselben Album (gleicher
/// Chat, Absender, Album-ID), werden sie beim Ziel wieder ein Album – mit neuer ID, in der Reihenfolge des Weiterleitens.
public enum ForwardAlbums {
    /// Album je Nachricht aus [source] (in der Reihenfolge des Weiterleitens) für ein Ziel; nil = keins.
    public static func plan(_ source: [ChatMessage], isVideo: (ChatMessage) -> Bool, newId: () -> String) -> [AlbumInfo?] {
        struct Key: Hashable { let chat: String, sender: String?, album: String }
        let keys: [Key?] = source.map { m in
            guard part(m), let album = m.media?.album?.id else { return nil }
            return Key(chat: m.chat, sender: m.outgoing ? nil : m.sender ?? m.chat, album: album)
        }
        var groups = [Key: [Int]]()
        var order = [Key]()
        for (i, key) in keys.enumerated() {
            guard let key else { continue }
            if groups[key] == nil { order.append(key) }
            groups[key, default: []].append(i)
        }
        var albums = [AlbumInfo?](repeating: nil, count: source.count)
        for key in order {
            guard let members = groups[key], members.count > 1 else { continue }
            let id = newId()
            let videos = members.filter { isVideo(source[$0]) }.count
            for (index, i) in members.enumerated() { albums[i] = AlbumInfo(id: id, index: index, count: members.count, videos: videos) }
        }
        return albums
    }

    /// Kann Teil eines Albums sein: Foto bzw. Video (auch als Datei), kein Sticker.
    static func part(_ m: ChatMessage) -> Bool {
        !m.deleted && m.media?.sticker == nil && (m.hasImage || m.media?.file != nil)
    }

    static func isVideo(_ m: ChatMessage) -> Bool { !m.hasImage && m.media?.file?.isVideo == true }
}

extension Messenger {
    /// Mehrere Nachrichten weiterleiten (Auswahl): in der Reihenfolge des Chats, Teile eines Albums bleiben beim Ziel ein Album.
    /// Liefert, wie viele sich nicht weiterleiten ließen (Datei noch nicht geladen …).
    @discardableResult
    public func forward(_ messages: [ChatMessage], to targets: [String]) async throws -> Int {
        let list = store.inChatOrder(messages).filter(SelectionRules.isForwardable)
        var failed = 0
        for target in targets {
            let albums = ForwardAlbums.plan(list, isVideo: ForwardAlbums.isVideo) { UUID().uuidString.lowercased() }
            for (m, album) in zip(list, albums) {
                // Ein Ziel ohne Schreibrecht oder ein fehlendes Medium hält die übrigen nicht auf.
                do {
                    if m.media == nil && !m.hasImage {
                        try await forward(m.id, from: m.chat, to: [target])
                    } else if try await forwardMedia(m, to: target, album: album) == nil {
                        failed += 1
                    }
                } catch {
                    log.warning("Weiterleiten an \(String(target.prefix(8)), privacy: .public) gescheitert: \(error.localizedDescription, privacy: .public)")
                    failed += 1
                }
            }
        }
        return failed
    }
}
