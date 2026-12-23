import Foundation

/// Was in einem Chat geht (ChatScreen.kt der App): In Netz-Chats entscheiden die Fähigkeiten des Netzes (Networks/NetCaps.swift), in
/// Broadcast-Listen und anonymen Gruppen fehlt manches, sonst geht alles. Danach blendet die Oberfläche Anhänge, Mikrofon, Antworten,
/// Reaktionen, Umfragen, Bearbeiten und Löschen ein oder aus.
public struct ChatAbilities: Equatable, Sendable {
    public var reply = true
    public var react = true
    public var images = true
    public var videos = true
    public var audio = true
    public var documents = true
    public var voice = true
    public var location = true
    /// Live-Standort: nicht in Broadcast-Listen und Netz-Chats.
    public var liveLocation = true
    public var poll = true
    /// Umfragen beenden bzw. mit Laufzeit: kennt der Bridge-Link nicht.
    public var pollEnd = true
    public var pollMaxOptions = 12
    public var pollOptionMaxLength = 100
    /// Kontakte und Termine.
    public var cards = true
    public var viewOnce: Set<MessageMedia.ViewOnceKind> = [.photo, .video, .voice]
    public var typing = true
    public var threads = true
    /// Anpinnen (nicht über die Bridge); in Gruppen entscheidet zusätzlich das Recht.
    public var pin = true
    /// Eigene Sticker-Pakete teilen.
    public var stickerPacks = true
    /// Netz-Chat: Fristen und Fähigkeiten; nil = MeshUp-Chat.
    public var net: NetCaps?
    /// Broadcast-Liste: eigene Regeln beim Bearbeiten (nur Text).
    public var broadcast = false

    public init() {}

    public var visualMedia: Bool { images || videos }
    public var stickers: Bool { images }
    /// Überhaupt ein Anhang – sonst kein „+“.
    public var attach: Bool { visualMedia || audio || documents || location || poll || cards }

    public static func of(_ caps: NetCaps, cards: Bool, viewOnce: Set<MessageMedia.ViewOnceKind>, threads: Bool) -> ChatAbilities {
        var a = ChatAbilities()
        a.net = caps
        a.reply = caps.reply
        a.react = caps.reaction
        a.images = caps.images
        a.videos = caps.videos
        a.audio = caps.audio
        a.documents = caps.documents
        a.voice = caps.voice
        a.location = caps.location
        a.liveLocation = false
        a.poll = caps.poll
        a.pollEnd = false
        a.pollMaxOptions = caps.pollMaxOptions
        a.pollOptionMaxLength = caps.pollOptionMaxLength
        a.cards = cards
        a.viewOnce = viewOnce
        a.typing = caps.typing
        a.threads = threads
        a.pin = false
        a.stickerPacks = false
        return a
    }

    /// Eigene Nachricht noch bearbeiten? MeshUp: Texte und Bildunterschriften bis 15 Minuten nach dem Senden (danach verwerfen es die
    /// Empfänger); im Netz nur Text, solange die Frist des Netzes läuft und die Nachricht schon hinaus ist.
    public func canEdit(_ m: ChatMessage, now: Int64 = Store.now()) -> Bool {
        guard m.outgoing, !m.deleted, m.poll == nil, m.kind == .text, m.status != .failed else { return false }
        if let media = m.media, media.voice != nil || media.card != nil || media.location != nil || media.locationRequest != nil || media.sticker != nil
            || media.stickerPack != nil || media.viewOnce != nil || media.file != nil { return false }
        if let net { return m.media == nil && !m.hasImage && m.status != .pending && net.canEdit(sentAt: m.sentAt, now: now) }
        return (0...Messenger.editWindowMs).contains(now - m.sentAt)
    }

    /// Eigene Nachricht für alle löschen? Im Netz nur im Zeitfenster laut Fähigkeiten.
    public func canDeleteForAll(_ m: ChatMessage, now: Int64 = Store.now()) -> Bool {
        guard m.outgoing, !m.deleted, m.kind != .system else { return false }
        return net?.canDelete(sentAt: m.sentAt, now: now) ?? true
    }

    /// Reagieren: nicht auf Gelöschtes und Hinweise.
    public func canReact(_ m: ChatMessage) -> Bool { react && !m.deleted && m.kind != .system }

    public func canReply(_ m: ChatMessage) -> Bool { reply && !m.deleted && m.kind != .system }
}

/// Eigene Nachricht lässt sich nicht mehr bearbeiten.
public struct EditTooLate: Error, Equatable {
    public init() {}
}

extension Messenger {
    /// Was im Chat [chat] geht.
    public func abilities(_ chat: String) -> ChatAbilities {
        var a = ChatAbilities()
        if BroadcastRules.isListId(chat) {
            a.react = false
            a.poll = false
            a.liveLocation = false
            a.threads = false
            a.pin = false
            a.typing = false
            a.broadcast = true
            return a
        }
        if chat.isNetChat {
            guard let c = store.netChat(chat) else { return a }
            let caps = NetCaps.parse(c.caps, network: c.network)
            let bridge = store.netBridge(c.bridge)
            let network = bridge?.network(c.network)?.caps
            let features = bridge?.features ?? []
            return .of(caps, cards: NetCaps.cards(rich: features.contains("rich.v1"), networkCaps: network, chat: caps),
                       viewOnce: NetCaps.viewOnceKinds(features: features, networkCaps: network, netKind: c.kind, chatCaps: c.caps),
                       threads: threadsAllowed(chat))
        }
        if let g = store.group(chat) {
            if !g.active { a.react = false }
            // Als Pseudonym nur, was im Umschlag selbst geht (Groups/Messenger+GroupMedia.swift): Fotos und Sprachnachrichten.
            if g.anonymous {
                a.videos = false
                a.audio = false
                a.documents = false
            }
        }
        return a
    }
}
