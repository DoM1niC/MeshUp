import Foundation

/// Eine Datei zum Senden (Dokument, Video, Videonotiz, GIF, Musik, Foto in Originalqualität).
public struct FileDraft: Sendable {
    public var url: URL
    public var name: String
    public var mime: String
    public var caption: String
    /// Vorschaubild (JPEG, längste Seite höchstens 480 px) für Fotos, Videos, Musik-Cover.
    public var thumbnail: Data?
    public var width = 0
    public var height = 0
    public var durationMs = 0
    public var videoNote = false
    public var gif = false
    /// Erwähnungen in [caption] (nur Gruppen, Groups/Messenger+GroupMedia.swift).
    public var mentions: [Mention] = []

    public init(url: URL, name: String, mime: String, caption: String = "", thumbnail: Data? = nil, width: Int = 0, height: Int = 0,
                durationMs: Int = 0, videoNote: Bool = false, gif: Bool = false) {
        self.url = url
        self.name = name
        self.mime = mime
        self.caption = caption
        self.thumbnail = thumbnail
        self.width = width
        self.height = height
        self.durationMs = durationMs
        self.videoNote = videoNote
        self.gif = gif
    }
}

/// Ein Teil eines Albums: Foto (JPEG im Umschlag) oder Datei (Video, Foto in Originalqualität).
public enum AlbumItem: Sendable {
    case photo(jpeg: Data, width: Int, height: Int, caption: String)
    case file(FileDraft)

    var isVideo: Bool {
        if case .file(let f) = self { return f.mime.hasPrefix("video/") }
        return false
    }
}

/// Fehler beim Senden von Medien, mit Text für die Oberfläche.
public struct MediaError: Error, LocalizedError, Sendable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }
}

extension Messenger {
    /// Passt der Inhalt in einen Umschlag (PayloadBudget.fits: versiegelt plus 4 KiB Spielraum höchstens 768 KiB)?
    static func fitsEnvelope(_ payload: Payload) -> Bool {
        guard let encoded = try? payload.encode() else { return false }
        return EnvelopeCrypto.sealedSize(encoded.count) + 4096 <= Envelope.maxSize
    }

    static func viewOnceFallback(_ kind: MessageMedia.ViewOnceKind) -> String {
        switch kind {
        case .photo: return "📷 Foto zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren."
        case .video: return "🎬 Video zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren."
        case .voice: return "🎤 Sprachnachricht zum einmaligen Anhören – zum Öffnen MeshUp aktualisieren."
        }
    }

    /// Gemeinsamer Weg aller Mediennachrichten (wie [send]): speichern, Medien und Anhänge ablegen, Inhalt bauen, versiegeln.
    @discardableResult
    func sendMediaMessage(id: String = UUID().uuidString.lowercased(), to chat: String, text: String, replyTo: String? = nil, sentAt: Int64? = nil,
                          media: MessageMedia, image: (data: Data, width: Int, height: Int)? = nil, attachments: [IncomingMedia.Attachment] = [],
                          mentions: [Mention] = [], build: (inout MessagePayload) -> Void) async throws -> String {
        if isGroupChat(chat) {
            return try await sendGroupMedia(id: id, group: chat, text: text, replyTo: replyTo, sentAt: sentAt, media: media, image: image,
                                            attachments: attachments, mentions: mentions, build: build)
        }
        if chat.isNetChat {
            return try await sendNetMedia(id: id, to: chat, text: text, replyTo: replyTo, sentAt: sentAt, media: media, image: image,
                                          attachments: attachments, mentions: mentions, build: build)
        }
        if BroadcastRules.isListId(chat) {
            return try await sendBroadcastMedia(id: id, list: chat, text: text, replyTo: replyTo, sentAt: sentAt, media: media, image: image,
                                                attachments: attachments, build: build)
        }
        guard chat.isMeshKey else { throw MediaError("Kein MeshUp-Kontakt") }
        try refuseBlocked(chat)
        let body = String(text.prefix(Messenger.maxText))
        let now = sentAt ?? Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        var payload = MessagePayload(id: id, sentAt: now, text: body.isEmpty ? nil : body, replyTo: replyTo, expiresInMs: ttl)
        build(&payload)
        // Im Thread gesendet (Chats/ThreadRules.swift): Wurzel und Antwortziel bzw. Rückfall auf die Wurzel.
        let root = mediaThread(chat)
        let reply = applyMediaThread(root, replyTo: replyTo, chat: chat, id: id, payload: &payload)
        guard Messenger.fitsEnvelope(.message(payload)) else { throw MediaError("Zu groß für eine Nachricht") }
        ensureContact(chat)
        let stored = Store.now()
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: max(stored, now), status: .pending,
                                 read: true, replyTo: reply, expiresAt: ttl > 0 ? stored + ttl : 0, edited: false, deleted: false))
        if let image { store.setImage(chat: chat, id: id, data: image.data, width: image.width, height: image.height) }
        for a in attachments { store.setAttachment(chat: chat, id: id, kind: a.kind, a.data) }
        store.setMedia(chat: chat, id: id, media)
        if let root { store.setThread(chat: chat, id: id, root) }
        emit(.changed(chat: chat))
        var ids = try await profileIfNeeded(chat)
        ids.append(try seal(.message(payload), to: chat, messageId: id))
        await engine.announce(ids)
        await refreshWanted()
        return id
    }

    // ---------------------------------------------------------------- Sprachnachrichten

    /// Sprachnachricht senden (ChatRepository.sendVoice): im Umschlag, wenn sie passt, sonst als Datei mit Dauer und Wellenform.
    /// [viewOnce] nur im Umschlag; [radio] = Funkspruch.
    @discardableResult
    public func sendVoice(_ recording: VoiceAudio.Recording, to chat: String, replyTo: String? = nil, radio: Bool = false, viewOnce: Bool = false) async throws -> String {
        guard recording.durationMs >= VoiceAudio.minDurationMs else { throw MediaError("Zu kurz – halte länger gedrückt") }
        let duration = min(recording.durationMs, VoiceAudio.maxDurationMs)
        let wave = Data(recording.waveform.prefix(VoiceWaveform.bars))
        var onceMedia = MessageMedia()
        onceMedia.viewOnce = .init(kind: .voice, durationMs: duration)
        // Zu lang für den Umschlag geht „Einmal anhören“ wie jede lange Sprachnachricht als Datei – ohne Wellenform, die verriete schon etwas.
        if viewOnce && (recording.ogg.count <= VoiceAudio.maxOnceInlineBytes || store.group(chat)?.anonymous == true) {
            return try await sendMediaMessage(to: chat, text: "", replyTo: replyTo, media: onceMedia, attachments: [.init(kind: "once", data: recording.ogg)]) { p in
                p.text = Messenger.viewOnceFallback(.voice)
                p.viewOnce = ViewOnceMedia(audio: recording.ogg, audioDurationMs: duration)
            }
        }
        var media = MessageMedia()
        media.voice = .init(durationMs: duration, waveform: wave, radio: radio)
        var inline = MessagePayload(id: "x", sentAt: Store.now(), text: nil, replyTo: replyTo, expiresInMs: store.chatSettings(chat).disappearingMs)
        inline.audio = recording.ogg
        inline.audioDurationMs = duration
        inline.waveform = wave
        inline.radio = radio
        if recording.ogg.count <= VoiceAudio.maxInlineBytes && Messenger.fitsEnvelope(.message(inline)) {
            return try await sendMediaMessage(to: chat, text: "", replyTo: replyTo, media: media, attachments: [.init(kind: "audio", data: recording.ogg)]) { p in
                p.audio = recording.ogg
                p.audioDurationMs = duration
                p.waveform = wave
                p.radio = radio
            }
        }
        // Lang: als Datei „Sprachnachricht_…ogg“, Dauer und Wellenform trotzdem oben (VoiceLimits.isVoiceFile beim Empfänger).
        guard recording.ogg.count <= VoiceAudio.maxFileBytes else { throw MediaError("Sprachnachricht zu groß") }
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(UUID().uuidString).ogg")
        try recording.ogg.write(to: tmp)
        defer { try? FileManager.default.removeItem(at: tmp) }
        let files = self.files
        let name = VoiceAudio.fileName()
        let prepared = try await Task.detached { try files.prepareOutgoing(source: tmp, name: name, mime: VoiceAudio.mime) }.value
        var offer = prepared.offer
        offer.durationMs = duration
        var withFile = viewOnce ? onceMedia : media
        withFile.file = MessageMedia.FileRef(offer, thumbnail: false)
        let id = UUID().uuidString.lowercased()
        await files.registerOwn(prepared.row, chat: chat, messageId: id)
        if viewOnce {
            return try await sendMediaMessage(id: id, to: chat, text: "", replyTo: replyTo, media: withFile) { p in
                p.text = Messenger.viewOnceFallback(.voice)
                p.audioDurationMs = duration
                p.viewOnce = ViewOnceMedia(audioDurationMs: duration, file: offer)
            }
        }
        return try await sendMediaMessage(id: id, to: chat, text: "", replyTo: replyTo, media: withFile) { p in
            p.file = offer
            p.audioDurationMs = duration
            p.waveform = wave
        }
    }

    /// Ton einer Sprachnachricht (Ogg Opus): im Umschlag gekommen, als Datei geladen bzw. als Einmal-Medium.
    public func voiceAudio(of message: ChatMessage) async -> Data? {
        if let data = store.attachment(chat: message.chat, id: message.id, kind: "audio") { return data }
        if message.media?.viewOnce?.kind == .voice, let data = store.attachment(chat: message.chat, id: message.id, kind: "once") { return data }
        if let file = message.media?.file, let url = await self.files.localURL(file.fileId) { return try? Data(contentsOf: url) }
        return nil
    }

    /// Erstes Abspielen einer empfangenen Sprachnachricht: als abgespielt merken und dem Absender melden (Chats/Messenger+Opened.swift).
    public func markPlayed(_ message: ChatMessage) async {
        guard !message.outgoing, message.media?.voice != nil, message.media?.opened == false else { return }
        store.updateMedia(chat: message.chat, id: message.id) { $0.opened = true }
        emit(.changed(chat: message.chat))
        await sendOpened(message)
    }

    // ---------------------------------------------------------------- Dateien, Videos, Musik

    /// Datei senden (ChatRepository.sendFile): kleine .vcf/.ics werden Karten, sonst P2P mit Manifest im Umschlag.
    @discardableResult
    public func sendFile(_ draft: FileDraft, to chat: String, replyTo: String? = nil, album: AlbumInfo? = nil, sentAt: Int64? = nil,
                         viewOnce: Bool = false) async throws -> String {
        if album == nil, !viewOnce, Cards.kindOfFile(name: draft.name, mime: draft.mime) != nil, let data = try? Data(contentsOf: draft.url),
           let (_, card) = Cards.file(data, name: draft.name, mime: draft.mime) {
            // Mehrere Termine, zu viele Kontakte oder zu groß: eine gewöhnliche Datei (Cards.fromFile).
            if let text = card.vcard {
                let cards = Cards.contacts(text)
                if cards.count <= Cards.maxContacts {
                    if text.utf8.count <= Cards.maxCardBytes { return try await sendContacts(vcard: text, to: chat) }
                    if let small = ContactShare.prepare(cards) { return try await sendContacts(vcard: small, to: chat) }
                }
            } else if let text = card.ics, text.utf8.count <= Cards.maxCardBytes, let event = Cards.singleEvent(text) {
                return try await sendEvent(ics: text, event: event, to: chat)
            }
        }
        let files = self.files
        let url = draft.url
        let name = draft.name
        let mime = draft.mime
        let prepared = try await Task.detached { try files.prepareOutgoing(source: url, name: name, mime: mime) }.value
        var offer = prepared.offer
        // Einmal-Video ohne Vorschaubild: es bliebe sonst beim Empfänger als dauerhafte Vorschau stehen.
        offer.thumbnail = viewOnce ? nil : draft.thumbnail.flatMap { $0.count <= Messenger.maxThumbnail ? $0 : nil }
        offer.width = max(0, draft.width)
        offer.height = max(0, draft.height)
        offer.durationMs = max(0, draft.durationMs)
        offer.videoNote = draft.videoNote && draft.mime.hasPrefix("video/")
        offer.gif = draft.gif && draft.mime.hasPrefix("video/")
        var media = MessageMedia()
        media.file = MessageMedia.FileRef(offer, thumbnail: offer.thumbnail != nil)
        if let album { media.album = .init(id: album.id, index: album.index, count: album.count) }
        if viewOnce { media.viewOnce = .init(kind: .video, width: offer.width, height: offer.height, durationMs: offer.durationMs) }
        let id = UUID().uuidString.lowercased()
        await files.registerOwn(prepared.row, chat: chat, messageId: id)
        let attachments: [IncomingMedia.Attachment] = offer.thumbnail.map { [.init(kind: "thumb", data: $0)] } ?? []
        let finalOffer = offer
        do {
            return try await sendMediaMessage(id: id, to: chat, text: viewOnce ? "" : draft.caption, replyTo: replyTo, sentAt: sentAt, media: media,
                                              attachments: attachments, mentions: viewOnce ? [] : draft.mentions) { p in
                if viewOnce {
                    p.text = Messenger.viewOnceFallback(.video)
                    p.viewOnce = ViewOnceMedia(file: finalOffer)
                } else {
                    p.file = finalOffer
                    p.album = album
                }
            }
        } catch {
            await files.delete(offer.idHex)
            throw error
        }
    }

    /// Lokale Datei einer Nachricht, sobald sie ganz da ist (eigene sofort).
    public func fileURL(of message: ChatMessage) async -> URL? {
        guard let id = message.media?.file?.fileId ?? message.media?.stickerPack?.fileId else { return nil }
        return await self.files.localURL(id)
    }

    public func fileProgress(of message: ChatMessage) async -> FileProgress? {
        guard let id = message.media?.file?.fileId ?? message.media?.stickerPack?.fileId else { return nil }
        return await self.files.progress(id)
    }

    public func startDownload(of message: ChatMessage) async {
        guard let id = message.media?.file?.fileId ?? message.media?.stickerPack?.fileId else { return }
        await self.files.startDownload(id)
        await refreshWanted()
    }

    public func pauseDownload(of message: ChatMessage) async {
        guard let id = message.media?.file?.fileId else { return }
        await self.files.pauseDownload(id)
        await refreshWanted()
    }

    /// Vorschaubild eines Datei-Angebots (Video, Foto, Cover).
    public func thumbnail(of message: ChatMessage) -> Data? {
        store.attachment(chat: message.chat, id: message.id, kind: "thumb")
    }

    /// Nachricht mit Medien weiterleiten: Datei mit demselben Manifest (fileOfferFor), Ton, Standort, Karte, Sticker; Fotos
    /// wie bisher. Liefert die neue ID, nil = lässt sich nicht weiterleiten (Einmal-Medium, Datei noch nicht da).
    /// [album]: beim Weiterleiten mehrerer Teile eines Albums das neue Album beim Ziel (Chats/Messenger+Selection.swift).
    @discardableResult
    public func forwardMedia(_ message: ChatMessage, to target: String, album: AlbumInfo? = nil) async throws -> String? {
        // Fotos ohne weitere Medien gehen mit, wie sie sind (das Weiterleiten des Kerns nimmt nur Text).
        guard let m = message.media ?? (message.hasImage ? MessageMedia() : nil), m.viewOnce == nil, !message.deleted else { return nil }
        if m.sticker?.lottie == true, target.isNetChat { return try await forwardStickerStill(message, to: target) }
        var media = MessageMedia()
        media.voice = m.voice
        media.sticker = m.sticker
        media.card = m.card
        // Ein Live-Standort geht als fester Standort (letzte Position) weiter.
        if let l = m.location { media.location = .init(lat: l.lat, lon: l.lon, accuracy: l.accuracy, name: l.name, address: l.address) }
        // Sticker-Paket: dieselbe Paketdatei bzw. dasselbe Manifest – nicht in Netz-Chats.
        if let pack = m.stickerPack { return target.isNetChat ? nil : try await forwardStickerPack(pack, of: message, to: target) }
        var offer: FileOffer?
        var attachments = [IncomingMedia.Attachment]()
        if let f = m.file {
            guard var o = await self.files.offer(fileId: f.fileId) else { return nil }
            o.width = f.width
            o.height = f.height
            o.durationMs = f.durationMs
            o.videoNote = f.videoNote
            o.gif = f.gif
            o.thumbnail = thumbnail(of: message)
            if let t = o.thumbnail { attachments.append(.init(kind: "thumb", data: t)) }
            offer = o
            media.file = f
        }
        let audio = store.attachment(chat: message.chat, id: message.id, kind: "audio")
        if let audio { attachments.append(.init(kind: "audio", data: audio)) }
        let image = message.hasImage ? store.image(chat: message.chat, id: message.id).map { ($0, message.imageWidth, message.imageHeight) } : nil
        guard offer != nil || audio != nil || media.location != nil || media.card != nil || image != nil else { return nil }
        let card = m.card
        let text = message.text
        let fallback: String? = card.flatMap { c in
            if let v = c.vcard { return Cards.contactsFallback(Cards.contacts(v)) }
            return c.ics.flatMap(Cards.singleEvent).map { Cards.eventFallback($0) }
        }
        let voice = m.voice
        let sticker = m.sticker
        let location = media.location
        let finalOffer = offer
        if let album { media.album = .init(id: album.id, index: album.index, count: album.count) }
        return try await sendMediaMessage(to: target, text: text, media: media, image: image, attachments: attachments) { p in
            p.forwarded = true
            p.album = album
            p.text = fallback ?? p.text
            p.vcard = card?.vcard
            p.ics = card?.ics
            p.image = image?.0
            p.imageWidth = image?.1 ?? 0
            p.imageHeight = image?.2 ?? 0
            p.sticker = sticker
            p.file = finalOffer
            if let voice {
                p.audio = audio
                p.audioDurationMs = voice.durationMs
                p.waveform = voice.waveform.isEmpty ? nil : voice.waveform
            }
            p.location = location.map { LocationInfo(lat: $0.lat, lon: $0.lon, accuracy: $0.accuracy, name: $0.name, address: $0.address) }
        }
    }

    // ---------------------------------------------------------------- Alben

    /// Fotos und Videos als Album (ChatViewModel.sendAlbum): ein Teil = gewöhnliche Nachricht; sonst gemeinsame ID, Teil i mit
    /// sentAt = Start + i, Antwort nur am ersten, jeder Teil mit eigener Bildunterschrift. Liefert die IDs.
    /// [mentions]: Erwähnungen je Bildunterschrift eines Fotos (nur Gruppen; Dateien tragen sie in FileDraft.mentions).
    @discardableResult
    public func sendAlbum(_ items: [AlbumItem], to chat: String, replyTo: String? = nil, mentions: [[Mention]] = []) async throws -> [String] {
        let list = Array(items.prefix(30))
        guard !list.isEmpty else { return [] }
        let spans = { (i: Int) in i < mentions.count ? mentions[i] : [] }
        if list.count == 1 { return [try await sendAlbumPart(list[0], to: chat, replyTo: replyTo, album: nil, sentAt: nil, mentions: spans(0))] }
        let albumId = UUID().uuidString.lowercased()
        let videos = list.filter(\.isVideo).count
        let start = Store.now()
        var ids = [String]()
        for (i, item) in list.enumerated() {
            let album = AlbumInfo(id: albumId, index: i, count: list.count, videos: videos)
            ids.append(try await sendAlbumPart(item, to: chat, replyTo: i == 0 ? replyTo : nil, album: album, sentAt: start + Int64(i), mentions: spans(i)))
        }
        return ids
    }

    private func sendAlbumPart(_ item: AlbumItem, to chat: String, replyTo: String?, album: AlbumInfo?, sentAt: Int64?, mentions: [Mention]) async throws -> String {
        switch item {
        case .file(let draft):
            return try await sendFile(draft, to: chat, replyTo: replyTo, album: album, sentAt: sentAt)
        case .photo(let jpeg, let width, let height, let caption):
            var media = MessageMedia()
            if let album { media.album = .init(id: album.id, index: album.index, count: album.count) }
            return try await sendMediaMessage(to: chat, text: caption, replyTo: replyTo, sentAt: sentAt, media: media, image: (jpeg, width, height),
                                              mentions: mentions) { p in
                p.image = jpeg
                p.imageWidth = width
                p.imageHeight = height
                p.album = album
            }
        }
    }

    // ---------------------------------------------------------------- Einmal ansehen

    /// Foto zum einmaligen Ansehen (ViewOnce.wrap): JPEG im Umschlag, ohne Bildunterschrift; der Text ist der Hinweis für Ältere.
    @discardableResult
    public func sendViewOncePhoto(jpeg: Data, width: Int, height: Int, to chat: String, replyTo: String? = nil) async throws -> String {
        var media = MessageMedia()
        media.viewOnce = .init(kind: .photo, width: width, height: height)
        return try await sendMediaMessage(to: chat, text: "", replyTo: replyTo, media: media, attachments: [.init(kind: "once", data: jpeg)]) { p in
            p.text = Messenger.viewOnceFallback(.photo)
            p.viewOnce = ViewOnceMedia(image: jpeg, width: width, height: height)
        }
    }

    /// Inhalt eines Einmal-Mediums (Foto bzw. Ton; Video über [fileURL]); nil = schon angesehen.
    public func viewOnceContent(of message: ChatMessage) -> Data? {
        store.attachment(chat: message.chat, id: message.id, kind: "once")
    }

    /// Empfangenes Einmal-Medium wurde angesehen: Inhalt löschen, als geöffnet merken und dem Absender melden.
    public func consumeViewOnce(_ message: ChatMessage) async {
        guard !message.outgoing, let m = message.media, m.viewOnce != nil, !m.opened else { return }
        store.deleteAttachment(chat: message.chat, id: message.id, kind: "once")
        if let f = m.file { await self.files.delete(f.fileId) }
        store.updateMedia(chat: message.chat, id: message.id) { $0.opened = true }
        emit(.changed(chat: message.chat))
        await sendOpened(message)
    }

    // ---------------------------------------------------------------- Karten

    /// Kontakte (eine oder mehrere vCards) senden: Text für Ältere, Namen für Verlauf und Vorschau.
    @discardableResult
    public func sendContacts(vcard: String, to chat: String) async throws -> String {
        let cards = Cards.contacts(vcard)
        guard !cards.isEmpty else { throw MediaError("Kontakt ließ sich nicht lesen") }
        guard cards.count <= Cards.maxContacts else { throw MediaError("Höchstens \(Cards.maxContacts) Kontakte auf einmal") }
        guard vcard.utf8.count <= Cards.maxCardBytes else { throw MediaError("Kontakte zu groß") }
        var media = MessageMedia()
        media.card = .init(vcard: vcard)
        let fallback = Cards.contactsFallback(cards)
        return try await sendMediaMessage(to: chat, text: Cards.contactSummary(cards), media: media) { p in
            p.text = fallback
            p.vcard = vcard
        }
    }

    /// Termin senden (iCalendar mit genau einem VEVENT).
    @discardableResult
    public func sendEvent(ics: String, event: Cards.Event, to chat: String) async throws -> String {
        guard ics.utf8.count <= Cards.maxCardBytes else { throw MediaError("Termin zu groß") }
        var media = MessageMedia()
        media.card = .init(ics: ics)
        let fallback = Cards.eventFallback(event)
        return try await sendMediaMessage(to: chat, text: Cards.eventSummary(event), media: media) { p in
            p.text = fallback
            p.ics = ics
        }
    }

    @discardableResult
    public func sendEvent(_ event: Cards.Event, to chat: String) async throws -> String {
        try await sendEvent(ics: Cards.writeEvent(event), event: event, to: chat)
    }

    // ---------------------------------------------------------------- Sticker

    /// Bild als Sticker senden (512 × 512, samt StickerInfo; Chats/Messenger+Stickers.swift) – Ältere zeigen ein Foto.
    @discardableResult
    public func sendSticker(image: Data, emoji: String?, to chat: String) async throws -> String {
        guard MediaSniffer.imageMime(image) != nil, image.count <= StickerRules.maxOwnBytes else { throw MediaError("Sticker zu groß") }
        return try await sendSticker(image, info: StickerInfo(emoji: emoji), still: nil, to: chat)
    }

    /// Paketdatei eines geteilten Sticker-Pakets (aus der Nachricht bzw. der geladenen Datei).
    public func stickerPack(of message: ChatMessage) async -> StickerPackFile? {
        if let id = message.media?.stickerPack?.fileId, let url = await self.files.localURL(id), let data = try? Data(contentsOf: url),
           let file = try? StickerPackFile.decode(data) {
            return file
        }
        return store.attachment(chat: message.chat, id: message.id, kind: "pack").flatMap { try? StickerPackFile.decode($0) }
    }

    // ---------------------------------------------------------------- Standort

    /// Standort senden; [liveForMs] > 0 = Live-Standort (15 min, 1 h, 8 h), [requestId] = Antwort auf eine Bitte darum.
    @discardableResult
    public func sendLocation(lat: Double, lon: Double, accuracy: Float, to chat: String, liveForMs: Int64 = 0, requestId: String? = nil,
                             replyTo: String? = nil) async throws -> String {
        guard LocationInfo.valid(lat: lat, lon: lon) else { throw MediaError("Ungültiger Standort") }
        let now = Store.now()
        let until = liveForMs > 0 ? now + min(liveForMs, Messenger.maxLiveMs - 60_000) : 0
        var media = MessageMedia()
        media.location = .init(lat: lat, lon: lon, accuracy: accuracy, liveUntil: until, updatedAt: now, requestId: requestId)
        media.location?.senderAt = now
        let id = try await sendMediaMessage(to: chat, text: "", replyTo: replyTo, sentAt: now, media: media) { p in
            p.location = LocationInfo(lat: lat, lon: lon, accuracy: accuracy, liveUntil: until, requestId: requestId)
        }
        if until > 0 {
            // Offene Bitten des Kontakts sind damit beantwortet.
            for r in store.messagesWithMedia(chat: chat, outgoing: false, where: { $0.locationRequest?.answer == MessageMedia.LocationRequest.open }) {
                store.updateMedia(chat: chat, id: r.id) { $0.locationRequest?.answer = MessageMedia.LocationRequest.shared }
            }
            emit(.changed(chat: chat))
        }
        return id
    }

    /// Eigene laufende Live-Standorte (Chat, Nachricht, bis wann) – für die Standortermittlung der App.
    public func activeLiveLocations(now: Int64 = Store.now()) -> [(chat: String, messageId: String, until: Int64)] {
        // Auch die in Gruppen – aber nie die eines anderen eigenen Geräts (ownLive der App): Dessen Ort misst nur es selbst.
        liveLocations(now: now).filter { $0.outgoing && $0.location.device == nil }.map { ($0.chat, $0.messageId, $0.location.liveUntil) }
    }

    /// Neue Position eines eigenen Live-Standorts (sendLocationUpdate): Umschlag „<id>#loc“, ersetzt den älteren, 1 h gültig.
    public func updateLiveLocation(_ messageId: String, in chat: String, lat: Double, lon: Double, accuracy: Float) async {
        let now = Store.now()
        guard LocationInfo.valid(lat: lat, lon: lon), let l = store.media(chat: chat, id: messageId)?.location, l.isActive(now: now),
              l.device == nil else { return }
        store.updateMedia(chat: chat, id: messageId) { m in
            m.location?.lat = lat
            m.location?.lon = lon
            m.location?.accuracy = accuracy
            m.location?.updatedAt = now
            m.location?.senderAt = now
        }
        emit(.changed(chat: chat))
        await sendLocationUpdate(LocationUpdate(messageId: messageId, lat: lat, lon: lon, accuracy: accuracy, at: now, liveUntil: l.liveUntil), to: chat)
    }

    /// Eigenen Live-Standort beenden: letzte Position mit liveUntil = at.
    public func stopLiveLocation(_ messageId: String, in chat: String) async {
        let now = Store.now()
        guard let l = store.media(chat: chat, id: messageId)?.location, l.isActive(now: now) else { return }
        store.updateMedia(chat: chat, id: messageId) { $0.location?.liveUntil = now }
        emit(.changed(chat: chat))
        await sendLocationUpdate(LocationUpdate(messageId: messageId, lat: l.lat, lon: l.lon, accuracy: l.accuracy, at: now, liveUntil: now), to: chat)
    }

    private func sendLocationUpdate(_ u: LocationUpdate, to chat: String) async {
        let tag = u.messageId + "#loc"
        for old in store.envelopeIds(messageId: tag) { store.deleteEnvelope(old) }
        let update = Payload.media(.locationUpdate(u))
        let ids = isGroupChat(chat) ? sealToGroup(update, groupId: chat, messageId: tag, ttlMs: Messenger.liveUpdateTtlMs)
            : [try? seal(update, to: chat, messageId: tag, ttlMs: Messenger.liveUpdateTtlMs)].compactMap { $0 }
        syncLocationUpdate(update, chat: chat, tag: tag)
        guard !ids.isEmpty else { return }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Ob man hier um den Live-Standort bitten kann – und wenn nicht, warum (LocationRequests.Check der App).
    public enum LocationRequestCheck: Equatable, Sendable {
        case ok, notDirect, blocked
        /// Die eigene Bitte [id] läuft noch.
        case alreadyOpen(id: String)
        /// Der Kontakt teilt seinen Live-Standort schon.
        case alreadySharing
    }

    public func checkLocationRequest(in chat: String, now: Int64 = Store.now()) -> LocationRequestCheck {
        guard !isGroupChat(chat), !chat.isNetChat, !BroadcastRules.isListId(chat), chat != myKey else { return .notDirect }
        if store.contact(chat)?.blocked == true { return .blocked }
        let open = store.messagesWithMedia(chat: chat, outgoing: true) { $0.locationRequest.map { $0.answer == MessageMedia.LocationRequest.open && $0.until > now } ?? false }
        if let id = open.first?.id { return .alreadyOpen(id: id) }
        return store.messagesWithMedia(chat: chat, outgoing: false, where: { $0.location?.isActive(now: now) == true }).isEmpty ? .ok : .alreadySharing
    }

    /// Um den Live-Standort bitten (LocationRequests): Text für Ältere und locationRequest bis jetzt + 24 h. Je Chat höchstens eine
    /// offene Bitte (vorher [checkLocationRequest]).
    @discardableResult
    public func requestLiveLocation(in chat: String) async throws -> String {
        let now = Store.now()
        let until = now + Messenger.locationRequestMs
        var media = MessageMedia()
        media.locationRequest = .init(until: until)
        return try await sendMediaMessage(to: chat, text: LocationRequestTexts.fallback, sentAt: now, media: media) { p in
            p.locationRequest = LocationRequestInfo(until: until)
        }
    }

    /// Bitte um den Live-Standort ablehnen (loc-answer mit 2).
    public func declineLocationRequest(_ messageId: String, in chat: String) async {
        guard let m = store.message(messageId, chat: chat), !m.outgoing, m.media?.locationRequest != nil else { return }
        store.updateMedia(chat: chat, id: messageId) { $0.locationRequest?.answer = MessageMedia.LocationRequest.declined }
        emit(.changed(chat: chat))
        if let id = try? seal(.media(.locationAnswer(requestId: messageId, answer: MediaPayload.declined, at: Store.now())), to: chat, messageId: receiptTag) {
            await engine.announce([id])
            await refreshWanted()
        }
    }
}
