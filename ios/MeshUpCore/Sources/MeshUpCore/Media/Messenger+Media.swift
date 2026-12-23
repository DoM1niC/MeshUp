import Foundation

/// Laufzeit der Medien im Messenger (eine Eigenschaft in Messenger.swift): Dateiübertragungen und wer gerade aufnimmt.
final class MediaRuntime {
    let files: FileTransfers

    init(files: FileTransfers) {
        self.files = files
    }
}

/// Was der Empfang aus den Medienfeldern einer Nachricht macht (IncomingHandler.onMessage der App), bevor sie gespeichert wird.
struct IncomingMedia: Sendable {
    var media: MessageMedia?
    /// Ersetzt den Text der Nachricht (Karte: Namen bzw. Titel, Sticker: leer, Einmal-Medium: leer, Sticker-Paket …).
    var text: String?
    var attachments: [Attachment] = []
    /// Album: an schon empfangene Teile anschließen (IncomingHandler: timestamp = member.timestamp − member.albumIndex + index).
    var receivedAt: Int64?
    /// Wellenform aus dem Ton nachrechnen (VoiceWaveform.needsAnalysis).
    var analyzeVoice = false
    var preview: String?

    struct Attachment: Sendable {
        var kind: String
        var data: Data
    }
}

extension Messenger {
    static let mediaMessageId = #"^[A-Za-z0-9-]{1,64}$"#
    /// Live-Standort höchstens so lange (8 h und eine Minute Spielraum, IncomingHandler.MAX_LIVE_MS).
    static let maxLiveMs: Int64 = 8 * 3600_000 + 60_000
    static let locationRequestMs: Int64 = 24 * 3600_000
    static let liveUpdateTtlMs: Int64 = 3600_000
    static let maxAlbum = 100
    /// Thumbnails bis 200 KiB, Sticker-Bilder bis 1 MiB, Lottie bis 2 MiB, Paket-Dateien automatisch bis 5 MiB, höchstens 24 MiB.
    static let maxThumbnail = 200 * 1024
    static let maxStickerImage = 1024 * 1024
    static let maxLottie: Int64 = 2 * 1024 * 1024
    static let stickerPackMime = "application/x-meshup-stickers"
    static let stickerPackAuto: Int64 = 5 * 1024 * 1024
    static let stickerPackMax: Int64 = 24 * 1024 * 1024
    static let lottieMime = "application/x-lottie+json"

    /// Verzeichnis der Dateien neben der Datenbank (App Group); ohne Datenbank (Tests) ein eigenes temporäres.
    static func mediaDirectory(_ databasePath: String?) -> URL {
        if let databasePath {
            return URL(fileURLWithPath: databasePath).deletingLastPathComponent().appendingPathComponent("files", isDirectory: true)
        }
        return FileManager.default.temporaryDirectory.appendingPathComponent("meshup-files-\(UUID().uuidString)", isDirectory: true)
    }

    var files: FileTransfers { media.files }

    // ---------------------------------------------------------------- Ablauf

    /// Beim Start: Datei-Frames anbinden, Verwaistes aufräumen.
    func startMedia() async {
        let files = self.files
        await engine.setFileFrames { peer, type, body in await files.frame(from: peer, type: type, body: body) }
        await engine.setFileLinkUp { peer in await files.linkUp(peer) }
        await files.setCallbacks(
            completed: { [weak self] id in await self?.fileCompleted(id) },
            changed: { [weak self] chat in await self?.emit(.changed(chat: chat)) },
            queried: { [weak self] ids in await self?.netMediaQueried(ids) },
            started: { [weak self] in await self?.refreshWanted() }
        )
        // Schon jetzt nach dem Netz sehen: Das erste Angebot kommt gleich nach dem Verbinden.
        _ = NetworkCost.shared
        await cleanupMedia()
    }

    func stopMedia() async {
        await self.files.stop()
    }

    /// Regelmäßig: Anhänge und Dateien gelöschter Nachrichten entfernen.
    func cleanupMedia() async {
        for id in store.sweepOrphanedMedia() { await self.files.delete(id) }
    }

    /// Kontakte, von denen wir gerade eine Datei laden – zu ihnen fragt der Node einen Tunnel an (wie für Wartendes).
    func fileSources() async -> Set<String> {
        // Netz-Chats laden von ihrer Bridge (Networks/).
        // Gruppen laden vom Absender der Nachricht (Groups/Messenger+GroupMedia.swift).
        Set(await self.files.chatsWithWantedFiles().filter { !isGroupChat($0) }.map { netFileSource($0) ?? $0 }).union(groupFileSources())
    }

    // ---------------------------------------------------------------- Inhalte des Bereichs

    /// Eingang der Inhalte des Bereichs Medien (opened, loc, loc-answer). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onMediaPayload(_ sender: String, _ payload: MediaPayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .opened(let ids, _):
            // Gegenüber hat eigene Sprachnachrichten abgespielt bzw. Einmal-Medien geöffnet – sichtbar nur mit eigenen
            // Lesebestätigungen (Privacy/, wie IncomingHandler.onOpened).
            onOpened(sender, ids: ids)
        case .locationUpdate(let u):
            applyLocationUpdate(u, chat: sender)
        case .locationAnswer(let requestId, let answer, _):
            guard answer == MediaPayload.declined, let m = store.message(requestId, chat: sender), m.outgoing, let asked = m.media?.locationRequest,
                  asked.answer != MessageMedia.LocationRequest.declined else { return }
            store.updateMedia(chat: sender, id: requestId) { $0.locationRequest?.answer = MessageMedia.LocationRequest.declined }
            emit(.changed(chat: sender))
            locationDeclined(sender, requestId: requestId)
        }
    }

    /// Neue Position bzw. Ende eines fremden Live-Standorts in [chat] – nie verlängert, ältere überholen neuere nicht.
    func applyLocationUpdate(_ u: LocationUpdate, chat: String) {
        let now = Store.now()
        guard LocationInfo.valid(lat: u.lat, lon: u.lon),
              let m = store.message(u.messageId, chat: chat), !m.outgoing, !m.deleted, let loc = m.media?.location, loc.isLive else { return }
        store.updateMedia(chat: chat, id: u.messageId) { media in
            guard var l = media.location, u.at >= l.senderAt else { return }
            l.lat = u.lat
            l.lon = u.lon
            l.accuracy = min(max(0, u.accuracy), 100_000)
            l.senderAt = u.at
            l.updatedAt = now
            // Ende: liveUntil ≤ at. Sonst Restlaufzeit statt Absenderuhr.
            l.liveUntil = u.liveUntil <= u.at ? min(l.liveUntil, now) : now + min(max(0, Messenger.difference(u.liveUntil, u.at)), Messenger.maxLiveMs)
            media.location = l
        }
        emit(.changed(chat: chat))
    }

    // ---------------------------------------------------------------- Empfang einer Nachricht

    /// Medienfelder einer empfangenen Nachricht prüfen (IncomingHandler.onMessage): Einmal-Medium auspacken, Datei-Angebote
    /// übernehmen, Karten, Sticker, Standort, Album … nil = Nachricht verwerfen (ungültiges Angebot, Einmal-Medium ohne genau ein Medium).
    /// [verifyByKey] und [autoDownload]: Netz-Chats (Angebote der eigenen Bridge ohne Prüfsummen, Verlauf lädt nie von selbst).
    func incomingMedia(_ sender: String, _ raw: MessagePayload, now: Int64, verifyByKey: Bool = false, autoDownload: Bool? = nil) async -> IncomingMedia? {
        var result = IncomingMedia()
        var media = MessageMedia()
        var m = raw
        var viewOnce: MessageMedia.ViewOnceKind?
        if let vo = raw.viewOnce {
            // „Einmal ansehen“ (ViewOnce.unwrap): genau ein Medium, sonst verwerfen; ohne Hinweistext und alles, was es dabei nicht gibt.
            guard [vo.image != nil, vo.audio != nil, vo.file != nil].filter({ $0 }).count == 1 else { return nil }
            viewOnce = vo.image != nil ? .photo : (vo.audio != nil ? .voice : .video)
            m.text = nil
            m.image = nil
            m.audio = nil
            m.waveform = nil
            m.file = vo.file.map { var f = $0; f.thumbnail = nil; return f }
            // Lange Sprachnachricht: als Datei, die Dauer steht am Einmal-Medium.
            if let f = vo.file, VoiceAudio.isVoiceFile(mime: f.mime, size: f.size, audioDurationMs: max(vo.audioDurationMs, raw.audioDurationMs), inlineAudio: false) {
                viewOnce = .voice
                media.viewOnce = .init(kind: .voice, durationMs: min(max(vo.audioDurationMs, raw.audioDurationMs), VoiceAudio.maxReceivedMs))
            }
            m.location = nil
            m.album = nil
            m.vcard = nil
            m.ics = nil
            m.sticker = nil
            m.stickerPack = nil
            m.locationRequest = nil
            if let image = vo.image {
                result.attachments.append(.init(kind: "once", data: image))
                media.viewOnce = .init(kind: .photo, width: max(0, vo.width), height: max(0, vo.height))
            } else if let audio = vo.audio {
                guard audio.count <= VoiceAudio.maxInlineBytes else { return nil }
                result.attachments.append(.init(kind: "once", data: audio))
                media.viewOnce = .init(kind: .voice, durationMs: min(max(0, vo.audioDurationMs), Int(VoiceAudio.maxDurationMs)))
            }
            result.text = ""
        }
        // Datei-Angebot übernehmen; ungültig = verwerfen (wie die App).
        var fileId: String?
        if let offer = m.file {
            let auto = (autoDownload ?? true) && offer.size <= FileTransfers.autoDownloadBytes
            guard let id = await self.files.registerIncoming(offer, chat: sender, messageId: m.id, autoDownload: auto,
                                                             verifyByKey: verifyByKey && offer.hashes.isEmpty) else { return nil }
            fileId = id
        }
        let voice = m.audio.map { $0.count <= VoiceAudio.maxInlineBytes } ?? false
        let voiceFile = fileId != nil && viewOnce == nil && VoiceAudio.isVoiceFile(mime: m.file!.mime, size: m.file!.size, audioDurationMs: m.audioDurationMs, inlineAudio: m.audio != nil)
        if let offer = m.file, let fileId {
            let thumb = offer.thumbnail.flatMap { $0.count <= Messenger.maxThumbnail && !voiceFile ? $0 : nil }
            if let thumb { result.attachments.append(.init(kind: "thumb", data: thumb)) }
            var ref = MessageMedia.FileRef(offer, thumbnail: thumb != nil)
            ref.fileId = fileId
            // Videonotiz bzw. GIF nur als Video, nie bei Sprachdatei oder Einmal-Medium (VideoNote.accepts, GifMedia.acceptsVideo).
            ref.videoNote = offer.videoNote && offer.mime.hasPrefix("video/") && !voiceFile && viewOnce == nil
            ref.gif = offer.gif && offer.mime.hasPrefix("video/") && !voiceFile && viewOnce == nil
            media.file = ref
            if viewOnce == .video { media.viewOnce = .init(kind: .video, width: max(0, offer.width), height: max(0, offer.height), durationMs: max(0, offer.durationMs)) }
        }
        if let limit = raw.viewOnce?.limitMs, limit > 0, NetIds.isExternal(sender) || sender.isNetChat { media.viewOnce?.limitMs = limit }
        if voice || voiceFile {
            let limit = voice ? Int(VoiceAudio.maxDurationMs) : Int(VoiceAudio.maxReceivedMs)
            let wave = m.waveform.map { Data($0.prefix(128)) } ?? Data()
            media.voice = .init(durationMs: min(max(0, m.audioDurationMs), limit), waveform: wave, radio: m.radio && voice)
            if let audio = m.audio, voice { result.attachments.append(.init(kind: "audio", data: audio)) }
            result.analyzeVoice = VoiceWaveform.needsAnalysis(wave)
        }
        let plain = fileId == nil && !voice && m.image == nil
        if let l = m.location, plain, LocationInfo.valid(lat: l.lat, lon: l.lon) {
            let until = l.liveUntil > 0 ? now + min(max(0, Messenger.difference(l.liveUntil, m.sentAt)), Messenger.maxLiveMs) : 0
            media.location = .init(lat: l.lat, lon: l.lon, accuracy: min(max(0, l.accuracy), 100_000), liveUntil: until, updatedAt: now,
                                   requestId: l.requestId, name: l.name.map { String($0.prefix(200)) }, address: l.address.map { String($0.prefix(500)) })
            media.location?.senderAt = m.sentAt
        }
        let pollless = m.poll == nil || (m.text ?? "").isEmpty
        if let r = m.locationRequest, plain, media.location == nil, pollless {
            media.locationRequest = .init(until: now + min(max(0, Messenger.difference(r.until, m.sentAt)), Messenger.locationRequestMs))
            if (m.text ?? "").isEmpty { result.text = LocationRequestTexts.fallback }
        }
        if plain, media.location == nil, pollless, m.vcard != nil || m.ics != nil, let card = Cards.receive(vcard: m.vcard, ics: m.ics) {
            media.card = card.card
            result.text = card.summary
        }
        if let share = m.stickerPack, viewOnce == nil, plain, media.location == nil, media.locationRequest == nil, media.card == nil, pollless,
           let file = try? StickerPackFile.decode(share.data) {
            var packFileId: String?
            if let offer = share.file {
                let type = offer.mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() }
                if type == Messenger.stickerPackMime, offer.size > 0, offer.size <= Messenger.stickerPackMax {
                    packFileId = await self.files.registerIncoming(offer, chat: sender, messageId: m.id, autoDownload: offer.size <= Messenger.stickerPackAuto)
                }
                if packFileId == nil { return nil }
            }
            if packFileId != nil || !file.preview {
                result.attachments.append(.init(kind: "pack", data: share.data))
                let name = String(file.name.trimmingCharacters(in: .whitespaces).prefix(128))
                media.stickerPack = .init(id: file.id, name: name, publisher: file.publisher, count: max(file.count, file.stickers.count), fileId: packFileId)
                result.text = "Sticker-Paket „\(name)“"
            }
        }
        if let info = m.sticker, viewOnce == nil, !voice, !voiceFile, media.card == nil {
            if let image = m.image, image.count <= Messenger.maxStickerImage, MediaSniffer.imageMime(image) != nil {
                var s = Messenger.cleanSticker(info)
                s.id = Crypto.sha256(image).hex
                s.lottie = false
                s.animated = MediaSniffer.looksAnimated(image)
                media.sticker = s
            } else if let offer = m.file, fileId != nil {
                let type = offer.mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
                var s = Messenger.cleanSticker(info)
                s.id = nil
                if type == Messenger.lottieMime || (info.lottie && type.hasSuffix("json")) {
                    if offer.size <= Messenger.maxLottie {
                        s.lottie = true
                        s.animated = true
                        media.sticker = s
                    }
                } else if type.hasPrefix("image/") && offer.size <= Int64(Messenger.maxStickerImage) {
                    s.lottie = false
                    media.sticker = s
                }
            }
            if media.sticker != nil { result.text = "" }
        }
        if let a = m.album, a.id.range(of: Messenger.mediaMessageId, options: .regularExpression) != nil, (0..<Messenger.maxAlbum).contains(a.index),
           m.image != nil || fileId != nil, !voice, !voiceFile, media.card == nil, media.sticker == nil, media.stickerPack == nil {
            media.album = .init(id: a.id, index: a.index, count: max(0, a.count))
            if let member = store.albumMember(chat: sender, albumId: a.id, outgoing: false) {
                result.receivedAt = member.receivedAt - Int64(member.index) + Int64(a.index)
            }
        }
        if media != MessageMedia() {
            result.media = media
            result.preview = media.preview(text: result.text ?? (m.text ?? ""), outgoing: false)
        }
        // Foto-Nachricht: „📷 Bildunterschrift“ bzw. „📷 Foto“ (Notifier).
        if result.preview == nil, m.image != nil {
            let caption = (m.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            result.preview = "📷 " + (caption.isEmpty ? "Foto" : caption)
        }
        return result
    }

    /// Nach dem Speichern: Medien, Anhänge, Reihenfolge im Album; Anfragen und Live-Standorte abgleichen. [outgoing]: eigene Nachricht
    /// von einem anderen eigenen Gerät – ihr Live-Standort beantwortet die Bitte des Gegenübers, nicht die eigene.
    func applyIncomingMedia(_ sender: String, _ id: String, _ incoming: IncomingMedia, now: Int64, outgoing: Bool = false) async {
        guard let media = incoming.media else { return }
        for a in incoming.attachments { store.setAttachment(chat: sender, id: id, kind: a.kind, a.data) }
        store.setMedia(chat: sender, id: id, media)
        if let at = incoming.receivedAt { store.setReceivedAt(chat: sender, id: id, at) }
        if media.locationRequest != nil, !outgoing {
            // Je Chat höchstens eine offene Anfrage; teile ich schon live, ist sie damit beantwortet.
            for old in store.messagesWithMedia(chat: sender, outgoing: false, where: { $0.locationRequest?.answer == MessageMedia.LocationRequest.open })
            where old.id != id {
                store.updateMedia(chat: sender, id: old.id) { m in
                    if let until = m.locationRequest?.until { m.locationRequest?.until = min(until, now) }
                }
            }
            if !store.messagesWithMedia(chat: sender, outgoing: true, where: { $0.location?.isActive(now: now) == true }).isEmpty {
                store.updateMedia(chat: sender, id: id) { $0.locationRequest?.answer = MessageMedia.LocationRequest.shared }
            }
        }
        if outgoing {
            if let request = media.location?.requestId {
                store.updateMedia(chat: sender, id: request) { $0.locationRequest?.answer = MessageMedia.LocationRequest.shared }
            }
        } else if let l = media.location, l.isLive {
            // Live-Standort des Gegenübers: die eigene offene Anfrage ist damit erledigt.
            for r in store.messagesWithMedia(chat: sender, outgoing: true, where: { $0.locationRequest?.answer == MessageMedia.LocationRequest.open }) {
                store.updateMedia(chat: sender, id: r.id) { $0.locationRequest?.answer = MessageMedia.LocationRequest.shared }
            }
        }
        if incoming.analyzeVoice, let audio = incoming.attachments.first(where: { $0.kind == "audio" })?.data {
            await analyzeVoice(chat: sender, id: id, ogg: audio)
        }
    }

    /// Wellenform aus dem Ton nachrechnen (VoiceAnalyzer der App) – für ältere Absender ohne brauchbare Wellenform.
    func analyzeVoice(chat: String, id: String, ogg: Data) async {
        let wave = await Task.detached { VoiceAudio.waveform(ogg: ogg) }.value
        guard let wave else { return }
        store.updateMedia(chat: chat, id: id) { $0.voice?.waveform = wave }
        emit(.changed(chat: chat))
    }

    /// Eine Datei ist ganz da: lange Sprachnachricht ohne Wellenform nachrechnen; die Oberfläche lädt neu.
    func fileCompleted(_ fileId: String) async {
        guard let row = store.file(fileId) else { return }
        if let m = store.media(chat: row.chat, id: row.messageId), let v = m.voice, VoiceWaveform.needsAnalysis(v.waveform),
           let url = await self.files.localURL(fileId), let ogg = try? Data(contentsOf: url) {
            await analyzeVoice(chat: row.chat, id: row.messageId, ogg: ogg)
        }
        emit(.changed(chat: row.chat))
    }

    static func cleanSticker(_ info: StickerInfo) -> StickerInfo {
        func clip(_ s: String?, _ max: Int) -> String? {
            guard let t = s?.trimmingCharacters(in: .whitespaces), !t.isEmpty else { return nil }
            return String(t.prefix(max))
        }
        var s = info
        s.id = info.id.flatMap { $0.lowercased().range(of: "^[0-9a-f]{64}$", options: .regularExpression) != nil ? $0.lowercased() : nil }
        s.emoji = clip(info.emoji, 24)
        s.packId = clip(info.packId, 64)
        s.packName = clip(info.packName, 128)
        s.publisher = clip(info.publisher, 128)
        s.label = clip(info.label, 128)
        return s
    }

    // ---------------------------------------------------------------- Aufnahme-Signal

    /// „Nimmt Sprachnachricht auf …“ an [chat] (TypingSignal mit recording) bzw. beendet.
    public func sendRecording(to chat: String, recording: Bool) async {
        // Tipp-Anzeige abgeschaltet (Privacy/): auch kein „nimmt auf …“.
        guard sendsTyping else { return }
        await sendTypingSignal(to: chat, typing: recording, recording: recording)
    }
}

/// Texte der Bitte um den Live-Standort (LocationRequests der App).
public enum LocationRequestTexts {
    public static let fallback = "📍 Bitte teile deinen Live-Standort mit mir (Anhang → Standort → Live-Standort teilen)."
}

/// Bildformat nach den ersten Bytes (MediaSniffer der App, für Sticker).
enum MediaSniffer {
    static func imageMime(_ d: Data) -> String? {
        let b = [UInt8](d.prefix(16))
        func at(_ offset: Int, _ bytes: [UInt8]) -> Bool { b.count >= offset + bytes.count && Array(b[offset..<(offset + bytes.count)]) == bytes }
        if at(0, [0x52, 0x49, 0x46, 0x46]), at(8, [0x57, 0x45, 0x42, 0x50]) { return "image/webp" }
        if at(0, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]) { return "image/png" }
        if at(0, [0xff, 0xd8, 0xff]) { return "image/jpeg" }
        if at(0, Array("GIF87a".utf8)) || at(0, Array("GIF89a".utf8)) { return "image/gif" }
        return nil
    }

    /// Animiertes WebP (VP8X mit Animationsbit bzw. ANIM-Block) oder GIF mit mehreren Bildern (grob: mehr als ein Bildblock).
    static func looksAnimated(_ d: Data) -> Bool {
        let b = [UInt8](d.prefix(64))
        if imageMime(d) == "image/webp", b.count >= 21, Array(b[12..<16]) == Array("VP8X".utf8) { return b[20] & 0x02 != 0 }
        if imageMime(d) == "image/gif" { return d.prefix(4096).filter { $0 == 0x2c }.count > 1 }
        return false
    }
}
