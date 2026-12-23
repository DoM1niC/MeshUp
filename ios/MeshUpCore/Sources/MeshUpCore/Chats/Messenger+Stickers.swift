import CoreGraphics
import CryptoKit
import Foundation

// Eigene Sticker wie in der App (data/StickerStore.kt, data/StickerPacks.kt): Favoriten, „Zuletzt benutzt“, eigene Pakete
// (bis 120 Sticker), geteilte Pakete hinzufügen (jeder Sticker geprüft: Typ, Größe, SHA-256) und eigene Pakete teilen –
// im Umschlag, wenn die Paketdatei hineinpasst, sonst als P2P-Datei (application/x-meshup-stickers) mit Vorschau.
// Lottie-Sticker reisen in Paketen gepackt und mit Standbild (Stickers/StickerPacking.swift).

public enum StickerRules {
    public static let maxPerPack = 120
    public static let maxName = 128
    public static let maxEmoji = 24
    /// Eigene Sticker sendet der Kern höchstens so groß (sendSticker).
    public static let maxOwnBytes = 500 * 1024
    public static let previewCount = 4
    static let previewSide = 160
    static let maxPreviewBytes = 16 * 1024

    /// Paket-ID beim Empfänger (StickerPacks.localId): UUID v3 aus „meshup-stickerpack:<Absender>:<Paket-ID>“ wie
    /// java.util.UUID.nameUUIDFromBytes – dasselbe Paket zweimal hinzugefügt bleibt eins.
    public static func localPackId(sender: String, packId: String) -> String {
        var bytes = Array(Insecure.MD5.hash(data: Data("meshup-stickerpack:\(sender):\(packId)".utf8)))
        bytes[6] = (bytes[6] & 0x0f) | 0x30
        bytes[8] = (bytes[8] & 0x3f) | 0x80
        let hex = bytes.map { String(format: "%02x", $0) }.joined()
        let parts = [hex.prefix(8), hex.dropFirst(8).prefix(4), hex.dropFirst(12).prefix(4), hex.dropFirst(16).prefix(4), hex.dropFirst(20)]
        return parts.map(String.init).joined(separator: "-")
    }

    static func validPackId(_ id: String) -> Bool {
        !id.isEmpty && id.count <= 64 && id.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }
    }

    static func clip(_ s: String?, _ max: Int) -> String? {
        guard let t = s?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return nil }
        return String(t.prefix(max))
    }

    /// Zeile der Nachricht (Chatliste, Suche, Zitate).
    public static func label(_ name: String) -> String { "Sticker-Paket „\(name)“" }

    /// Text für ältere Versionen.
    static func fallback(_ name: String, count: Int) -> String {
        count == 1 ? "Sticker-Paket „\(name)“ mit 1 Sticker – zum Hinzufügen MeshUp aktualisieren"
            : "Sticker-Paket „\(name)“ mit \(count) Stickern – zum Hinzufügen MeshUp aktualisieren"
    }

    static func fileName(_ name: String) -> String {
        let bad = CharacterSet(charactersIn: "\\/:*?\"<>|").union(.controlCharacters)
        let clean = String(name.unicodeScalars.map { bad.contains($0) ? "_" : Character($0) }).trimmingCharacters(in: .whitespaces)
        return String((clean.isEmpty ? "Sticker" : clean).prefix(64)) + ".stickers"
    }
}

extension Messenger {
    // ---------------------------------------------------------------- Eigene Sticker

    public func myStickers() -> [MySticker] { store.myStickers() }
    public func myStickerData(_ id: String) -> Data? { store.myStickerData(id) }

    /// Pakete mit den Stickern, deren Medium hier ist (nach einem Abgleich kann eins noch fehlen).
    public func myStickerPacks() -> [MyStickerPack] {
        let known = Set(store.myStickers().map(\.id))
        return store.myStickerPacks().map {
            var p = $0
            p.stickers.removeAll { !known.contains($0) }
            return p
        }
    }

    /// Was ein Sticker als Bild zeigt: das Medium selbst, bei Lottie das Standbild (fehlt es, wird es gezeichnet und behalten).
    /// Rechnet unter Umständen – nicht auf dem Haupt-Thread aufrufen.
    public nonisolated func myStickerStill(_ id: String) -> Data? {
        guard let s = store.mySticker(id) else { return nil }
        if !s.lottie { return store.myStickerData(id) }
        if let still = store.myStickerStill(id) { return still }
        guard let still = store.myStickerData(id).flatMap(StickerStill.render) else { return nil }
        store.setMyStickerStill(id, still)
        return still
    }

    /// Standbild eines eigenen Stickers für Fach und Status-Editor, längste Kante höchstens [maxPixel]; dazu, ob er sich bewegt.
    /// Rechnet – nicht auf dem Haupt-Thread aufrufen.
    public nonisolated func myStickerPicture(_ id: String, maxPixel: Int) -> (image: CGImage, animated: Bool)? {
        guard let s = store.mySticker(id) else { return nil }
        if s.lottie { return myStickerStill(id).flatMap { StillImage.decode($0, maxPixel: maxPixel) }.map { ($0, true) } }
        guard let frames = store.myStickerData(id).flatMap(StickerFrames.load), let image = frames.still(maxPixel: maxPixel) else { return nil }
        return (image, frames.isAnimated)
    }

    /// Medium für die Sammlung: ein Bild bis 1 MiB oder Lottie bis 2 MiB – das als einfaches JSON, wie es im Protokoll reist.
    private static func stickerMedium(_ data: Data) -> (mime: String, data: Data)? {
        if let mime = MediaSniffer.imageMime(data) { return data.count <= maxStickerImage ? (mime, data) : nil }
        guard let json = try? LottieFile.json(data), LottieParser.looksLikeLottie(json) else { return nil }
        return (StickerPacking.lottieMime, json)
    }

    /// Sticker anlegen (Erstellen bzw. aus einer Nachricht); [pack] = gleich in dieses Paket, [still] = Standbild eines
    /// Lottie-Stickers. nil = kein brauchbares Medium.
    @discardableResult
    public func addMySticker(_ data: Data, emoji: String?, favorite: Bool = false, pack: String? = nil, still: Data? = nil) -> MySticker? {
        guard let (mime, data) = Messenger.stickerMedium(data) else { return nil }
        let id = Crypto.sha256(data).hex
        let picture = still.flatMap { mime == StickerPacking.lottieMime && $0.count <= StickerPacking.maxStillBytes && MediaSniffer.imageMime($0) != nil ? $0 : nil }
        store.insertMySticker(id: id, mime: mime, data: data, emoji: StickerRules.clip(emoji, StickerRules.maxEmoji), favorite: favorite, at: Store.now(),
                              still: picture)
        if let pack { store.addToMyStickerPack(pack, sticker: id, max: StickerRules.maxPerPack) }
        syncStickers() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncLists.swift)
        emit(.changed(chat: nil))
        return store.mySticker(id)
    }

    /// Sticker einer Nachricht zu den eigenen (Favoriten bzw. Paket).
    @discardableResult
    public func saveSticker(from message: ChatMessage, favorite: Bool, pack: String? = nil) async -> MySticker? {
        guard let info = message.media?.sticker, let data = await stickerData(of: message) else { return nil }
        return addMySticker(data, emoji: info.emoji, favorite: favorite, pack: pack, still: info.lottie ? thumbnail(of: message) : nil)
    }

    /// Medium des Stickers einer Nachricht: das Bild bzw. die geladene Datei; nil = (noch) nicht hier.
    public func stickerData(of message: ChatMessage) async -> Data? {
        if message.hasImage, let data = store.image(chat: message.chat, id: message.id) { return data }
        guard message.media?.sticker != nil, let size = message.media?.file?.size, size <= Messenger.maxLottie, let url = await fileURL(of: message) else { return nil }
        return try? Data(contentsOf: url)
    }

    /// Ist der Sticker dieser Nachricht ein eigener Favorit?
    public func stickerIsFavorite(_ message: ChatMessage) async -> Bool {
        guard let data = await stickerData(of: message) else { return false }
        return store.mySticker(Crypto.sha256(data).hex)?.favorite == true
    }

    public func setStickerFavorite(_ id: String, _ on: Bool) {
        store.setMyStickerFavorite(id, on)
        if !on { store.sweepMyStickers(now: Store.now()) }
        syncStickers()
        emit(.changed(chat: nil))
    }

    public func setStickerEmoji(_ id: String, _ emoji: String?) {
        store.setMyStickerEmoji(id, StickerRules.clip(emoji, StickerRules.maxEmoji))
        emit(.changed(chat: nil))
    }

    /// Aus „Zuletzt benutzt“ entfernen.
    public func forgetRecentSticker(_ id: String) {
        store.setMyStickerUsed(id, at: 0)
        store.sweepMyStickers(now: Store.now())
        emit(.changed(chat: nil))
    }

    public func deleteMySticker(_ id: String) {
        store.deleteMySticker(id)
        syncStickers()
        emit(.changed(chat: nil))
    }

    /// Eigenen Sticker senden; rückt in „Zuletzt benutzt“ nach vorn. Netze nehmen kein Lottie an: dorthin das Standbild.
    @discardableResult
    public func sendMySticker(_ id: String, to chat: String, replyTo: String? = nil) async throws -> String {
        guard let s = store.mySticker(id), let data = store.myStickerData(id) else { throw MediaError("Sticker fehlt") }
        let pack = store.myStickerPacks().first { $0.stickers.contains(id) }
        var info = StickerInfo(emoji: s.emoji, lottie: s.lottie, packId: pack?.id, packName: pack?.name, publisher: pack?.publisher)
        let still = s.lottie ? await detachedStill(id) : nil
        let sent: String
        if s.lottie, chat.isNetChat {
            guard let still else { throw MediaError("Dieser Sticker lässt sich in diesem Chat nicht senden") }
            info.lottie = false
            sent = try await sendSticker(still, info: info, still: nil, to: chat, replyTo: replyTo)
        } else {
            sent = try await sendSticker(data, info: info, still: still, to: chat, replyTo: replyTo)
        }
        store.setMyStickerUsed(id, at: Store.now())
        emit(.changed(chat: nil))
        return sent
    }

    private func detachedStill(_ id: String) async -> Data? { await Task.detached { self.myStickerStill(id) }.value }

    /// Sticker senden (ChatRepository.sendSticker): ein Bild, das passt, im Umschlag; Lottie und größere animierte als Datei-Angebot
    /// mit dem Standbild als Vorschau.
    func sendSticker(_ data: Data, info given: StickerInfo, still: Data?, to chat: String, replyTo: String? = nil, forwarded: Bool = false) async throws -> String {
        var info = given
        info.id = Crypto.sha256(data).hex
        let imageMime = MediaSniffer.imageMime(data)
        info.lottie = imageMime == nil
        info.animated = info.lottie || MediaSniffer.looksAnimated(data)
        guard info.lottie ? LottieParser.looksLikeLottie(data) : data.count <= Messenger.maxStickerImage else { throw MediaError("Sticker zu groß") }
        var media = MessageMedia()
        media.sticker = info
        let sticker = info
        if imageMime != nil {
            var probe = MessagePayload(id: UUID().uuidString.lowercased(), sentAt: Store.now(), text: nil, replyTo: replyTo,
                                       expiresInMs: store.chatSettings(chat).disappearingMs)
            probe.image = data
            probe.sticker = sticker
            if chat.isNetChat || Messenger.fitsEnvelope(.message(probe)) {
                return try await sendMediaMessage(to: chat, text: "", replyTo: replyTo, media: media, image: (data, 512, 512)) { p in
                    p.image = data
                    p.imageWidth = 512
                    p.imageHeight = 512
                    p.sticker = sticker
                    p.forwarded = forwarded
                }
            }
        }
        if isPseudonymChat(chat) { throw MediaError("Dieser Sticker ist zu groß für eine anonyme Gruppe – Dateien gehen dort nicht") }
        let mime = imageMime ?? StickerPacking.lottieMime
        let name = imageMime == nil ? "sticker.json" : "sticker.\(mime.split(separator: "/").last ?? "webp")"
        let temp = FileManager.default.temporaryDirectory.appendingPathComponent("sticker-\(UUID().uuidString)")
        try data.write(to: temp)
        defer { try? FileManager.default.removeItem(at: temp) }
        let files = self.files
        let prepared = try await Task.detached { try files.prepareOutgoing(source: temp, name: name, mime: mime) }.value
        var offer = prepared.offer
        offer.thumbnail = still.flatMap { $0.count <= Messenger.maxThumbnail ? $0 : nil }
        offer.width = 512
        offer.height = 512
        media.file = MessageMedia.FileRef(offer, thumbnail: offer.thumbnail != nil)
        let id = UUID().uuidString.lowercased()
        await files.registerOwn(prepared.row, chat: chat, messageId: id)
        let finalOffer = offer
        do {
            return try await sendMediaMessage(id: id, to: chat, text: "", replyTo: replyTo, media: media,
                                              attachments: offer.thumbnail.map { [.init(kind: "thumb", data: $0)] } ?? []) { p in
                p.file = finalOffer
                p.sticker = sticker
                p.forwarded = forwarded
            }
        } catch {
            await files.delete(offer.idHex)
            throw error
        }
    }

    /// Weiterleiten eines Lottie-Stickers in ein Netz: sein Standbild als gewöhnlicher Sticker (ChatRepository.forward).
    func forwardStickerStill(_ message: ChatMessage, to chat: String) async throws -> String {
        var still = thumbnail(of: message)
        if still == nil, let data = await stickerData(of: message) { still = await Task.detached { StickerStill.render(data) }.value }
        guard let still, var info = message.media?.sticker else { throw MediaError("Dieser Sticker ist (noch) nicht auf diesem Gerät") }
        info.lottie = false
        return try await sendSticker(still, info: info, still: nil, to: chat, forwarded: true)
    }

    /// Nur vermerken (etwa Sticker im Status-Editor).
    public func noteStickerUsed(_ id: String) {
        store.setMyStickerUsed(id, at: Store.now())
    }

    // ---------------------------------------------------------------- Pakete

    @discardableResult
    public func createStickerPack(_ name: String) -> String {
        let id = UUID().uuidString.lowercased()
        store.insertMyStickerPack(id: id, name: StickerRules.clip(name, StickerRules.maxName) ?? "Sticker", publisher: nil, at: Store.now())
        syncStickers()
        emit(.changed(chat: nil))
        return id
    }

    public func renameStickerPack(_ id: String, _ name: String) {
        guard let n = StickerRules.clip(name, StickerRules.maxName) else { return }
        store.renameMyStickerPack(id, n)
        syncStickers()
        emit(.changed(chat: nil))
    }

    public func deleteStickerPack(_ id: String) {
        store.deleteMyStickerPack(id)
        store.sweepMyStickers(now: Store.now())
        syncStickers()
        emit(.changed(chat: nil))
    }

    /// Paket eine Stelle nach vorn bzw. hinten – auch auf den anderen eigenen Geräten.
    public func moveStickerPack(_ id: String, up: Bool) {
        var ids = store.myStickerPacks().map(\.id)
        guard let i = ids.firstIndex(of: id) else { return }
        let j = up ? i - 1 : i + 1
        guard ids.indices.contains(j) else { return }
        ids.swapAt(i, j)
        store.orderMyStickerPacks(ids)
        syncStickerOrder()
        emit(.changed(chat: nil))
    }

    @discardableResult
    public func addStickerToPack(_ sticker: String, pack: String) -> Bool {
        let ok = store.addToMyStickerPack(pack, sticker: sticker, max: StickerRules.maxPerPack)
        syncStickers()
        emit(.changed(chat: nil))
        return ok
    }

    public func removeStickerFromPack(_ sticker: String, pack: String) {
        store.removeFromMyStickerPack(pack, sticker: sticker)
        store.sweepMyStickers(now: Store.now())
        syncStickers()
        emit(.changed(chat: nil))
    }

    /// Im Paket eins nach vorn bzw. hinten.
    public func moveStickerInPack(_ sticker: String, pack: String, up: Bool) {
        guard var items = store.myStickerPack(pack)?.stickers, let i = items.firstIndex(of: sticker) else { return }
        // Der nächste, den man sieht: Sticker ohne Medium überspringen.
        var j = up ? i - 1 : i + 1
        while items.indices.contains(j), store.mySticker(items[j]) == nil { j += up ? -1 : 1 }
        guard items.indices.contains(j) else { return }
        items.remove(at: i)
        items.insert(sticker, at: j)
        store.orderMyStickerPack(pack, items)
        syncStickers()
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Geteilte Pakete

    /// ID, unter der das Paket dieser Nachricht hier liegt bzw. liegen würde.
    public func localStickerPackId(_ message: ChatMessage) -> String? {
        guard let pack = message.media?.stickerPack else { return nil }
        let sender = message.outgoing ? myKey : (message.sender ?? message.chat)
        return StickerRules.localPackId(sender: sender, packId: pack.id)
    }

    public func stickerPackInstalled(_ message: ChatMessage) -> Bool {
        guard let id = localStickerPackId(message) else { return false }
        return store.myStickerPacks().contains { $0.id == id }
    }

    /// Paket einer Nachricht hinzufügen: alle brauchbaren Sticker (Typ, Größe, SHA-256). Liefert die Zahl der aufgenommenen
    /// Sticker; nil = Paketdatei fehlt (noch nicht geladen) bzw. unbrauchbar.
    @discardableResult
    public func installStickerPack(from message: ChatMessage) async -> Int? {
        guard let localId = localStickerPackId(message), let file = await stickerPack(of: message), !file.preview,
              StickerRules.validPackId(file.id), let name = StickerRules.clip(file.name, StickerRules.maxName),
              file.stickers.count <= StickerRules.maxPerPack else { return nil }
        let now = Store.now()
        var ids = [String]()
        for u in await Task.detached(operation: { file.stickers.compactMap(StickerPacking.unpack) }).value {
            store.insertMySticker(id: u.id, mime: u.mime, data: u.data, emoji: u.emoji, favorite: false, at: now, still: u.still)
            ids.append(u.id)
        }
        guard !ids.isEmpty else { return 0 }
        store.insertMyStickerPack(id: localId, name: name, publisher: StickerRules.clip(file.publisher, StickerRules.maxName), at: now)
        for id in ids { store.addToMyStickerPack(localId, sticker: id, max: StickerRules.maxPerPack) }
        syncStickers()
        emit(.changed(chat: nil))
        return ids.count
    }

    /// Eigenes Paket teilen: Paketkarte mit allen Stickern im Umschlag bzw. als Datei (Vorschau in der Nachricht).
    @discardableResult
    public func shareStickerPack(_ packId: String, to chat: String) async throws -> String {
        guard !chat.isNetChat else { throw MediaError("Netze kennen keine geteilten Sticker-Pakete") }
        guard let pack = store.myStickerPacks().first(where: { $0.id == packId }) else { throw MediaError("Paket fehlt") }
        let stickers = pack.stickers.compactMap(packedSticker)
        guard !stickers.isEmpty else { throw MediaError("Das Paket ist leer") }
        let publisher = StickerRules.clip(pack.publisher ?? profileName, StickerRules.maxName)
        let file = StickerPackFile(id: StickerRules.validPackId(pack.id) ? pack.id : UUID().uuidString.lowercased(), name: pack.name,
                                   publisher: publisher, count: stickers.count, stickers: stickers)
        let full = file.encode()
        let label = StickerRules.label(pack.name)
        let fallback = StickerRules.fallback(pack.name, count: stickers.count)
        var media = MessageMedia()
        var probe = MessagePayload(id: UUID().uuidString.lowercased(), sentAt: Store.now(), text: fallback, replyTo: nil, expiresInMs: 0)
        probe.stickerPack = StickerPackShare(data: full)
        if Messenger.fitsEnvelope(.message(probe)) {
            media.stickerPack = .init(id: file.id, name: pack.name, publisher: publisher, count: stickers.count)
            return try await sendMediaMessage(to: chat, text: label, media: media, attachments: [.init(kind: "pack", data: full)]) { p in
                p.text = fallback
                p.stickerPack = StickerPackShare(data: full)
            }
        }
        guard Int64(full.count) <= Messenger.stickerPackMax else { throw MediaError("Das Paket ist zu groß zum Teilen") }
        let temp = FileManager.default.temporaryDirectory.appendingPathComponent("pack-\(UUID().uuidString).stickers")
        try full.write(to: temp)
        defer { try? FileManager.default.removeItem(at: temp) }
        let files = self.files
        let name = StickerRules.fileName(pack.name)
        let prepared = try await Task.detached { try files.prepareOutgoing(source: temp, name: name, mime: Messenger.stickerPackMime) }.value
        let offer = prepared.offer
        var preview = file
        preview.stickers = Array(stickers.compactMap(Messenger.previewSticker).prefix(StickerRules.previewCount))
        preview.preview = true
        let previewData = preview.encode()
        media.stickerPack = .init(id: file.id, name: pack.name, publisher: publisher, count: stickers.count, fileId: offer.idHex)
        let id = UUID().uuidString.lowercased()
        await files.registerOwn(prepared.row, chat: chat, messageId: id)
        do {
            return try await sendMediaMessage(id: id, to: chat, text: label, media: media, attachments: [.init(kind: "pack", data: previewData)]) { p in
                p.text = fallback
                p.stickerPack = StickerPackShare(data: previewData, file: offer)
            }
        } catch {
            await files.delete(offer.idHex)
            throw error
        }
    }

    /// Vorschau eines Stickers für die Paketkarte: verkleinert (160, sonst 112 bzw. 80 px, PNG) auf höchstens 16 KiB wie
    /// StickerPacks.MAX_PREVIEW_BYTES; ID = SHA-256 des Vorschaubilds.
    static func previewSticker(_ d: StickerData) -> StickerData? {
        let packed = d.mime == StickerPacking.lottieMime
        guard let frames = (packed ? d.still : d.data).flatMap(StickerFrames.load) ?? (packed ? StickerPacking.unpack(d).flatMap { StickerFrames.load($0.data) } : nil),
              let data = StickerStill.png(maxBytes: StickerRules.maxPreviewBytes, sides: [StickerRules.previewSide, 112, 80], { frames.still(maxPixel: $0) }) else { return nil }
        return StickerData(id: Crypto.sha256(data).hex, mime: "image/png", data: data, emoji: d.emoji)
    }
}

extension Messenger {
    /// Geteiltes Sticker-Paket weiterleiten (ChatRepository.forwardOne der App); nil = seine Datei ist (noch) nicht hier.
    func forwardStickerPack(_ pack: MessageMedia.StickerPack, of message: ChatMessage, to target: String) async throws -> String? {
        guard let data = store.attachment(chat: message.chat, id: message.id, kind: "pack") else { return nil }
        var share = StickerPackShare(data: data)
        if let fileId = pack.fileId {
            guard let offer = await files.offer(fileId: fileId) else { return nil }
            share.file = offer
        }
        var media = MessageMedia()
        media.stickerPack = pack
        let text = StickerRules.fallback(pack.name, count: pack.count), final = share
        return try await sendMediaMessage(to: target, text: message.text, media: media, attachments: [.init(kind: "pack", data: data)]) { p in
            p.forwarded = true
            p.text = text
            p.stickerPack = final
        }
    }
}
