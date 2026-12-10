import CryptoKit
import Foundation
#if canImport(ImageIO)
import ImageIO
import UniformTypeIdentifiers
#endif

// Eigene Sticker wie in der App (data/StickerStore.kt, data/StickerPacks.kt): Favoriten, „Zuletzt benutzt“, eigene Pakete
// (bis 120 Sticker), geteilte Pakete hinzufügen (jeder Sticker geprüft: Typ, Größe, SHA-256) und eigene Pakete teilen –
// im Umschlag, wenn die Paketdatei hineinpasst, sonst als P2P-Datei (application/x-meshup-stickers) mit Vorschau.
// Lottie-Sticker kann iOS nicht zeigen; sie fallen beim Hinzufügen weg.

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
    public func myStickerPacks() -> [MyStickerPack] { store.myStickerPacks() }

    /// Sticker anlegen (Erstellen bzw. aus einer Nachricht); [pack] = gleich in dieses Paket. nil = kein brauchbares Bild.
    @discardableResult
    public func addMySticker(_ data: Data, emoji: String?, favorite: Bool = false, pack: String? = nil) -> MySticker? {
        guard let mime = MediaSniffer.imageMime(data), data.count <= Messenger.maxStickerImage else { return nil }
        let id = Crypto.sha256(data).hex
        store.insertMySticker(id: id, mime: mime, data: data, emoji: StickerRules.clip(emoji, StickerRules.maxEmoji), favorite: favorite, at: Store.now())
        if let pack { store.addToMyStickerPack(pack, sticker: id, max: StickerRules.maxPerPack) }
        syncStickers() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncLists.swift)
        emit(.changed(chat: nil))
        return store.mySticker(id)
    }

    /// Sticker einer Nachricht zu den eigenen (Favoriten bzw. Paket).
    @discardableResult
    public func saveSticker(from message: ChatMessage, favorite: Bool, pack: String? = nil) async -> MySticker? {
        guard let info = message.media?.sticker, !info.lottie else { return nil }
        var data = message.hasImage ? store.image(chat: message.chat, id: message.id) : nil
        if data == nil, let url = await fileURL(of: message) { data = try? Data(contentsOf: url) }
        guard let data else { return nil }
        return addMySticker(data, emoji: info.emoji, favorite: favorite, pack: pack)
    }

    /// Ist der Sticker dieser Nachricht ein eigener Favorit?
    public func stickerIsFavorite(_ message: ChatMessage) -> Bool {
        guard message.hasImage, let data = store.image(chat: message.chat, id: message.id) else { return false }
        return store.mySticker(Crypto.sha256(data).hex)?.favorite == true
    }

    public func setStickerFavorite(_ id: String, _ on: Bool) {
        store.setMyStickerFavorite(id, on)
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
        emit(.changed(chat: nil))
    }

    public func deleteMySticker(_ id: String) {
        store.deleteMySticker(id)
        syncStickers()
        emit(.changed(chat: nil))
    }

    /// Eigenen Sticker senden; rückt in „Zuletzt benutzt“ nach vorn.
    @discardableResult
    public func sendMySticker(_ id: String, to chat: String) async throws -> String {
        guard let data = store.myStickerData(id) else { throw MediaError("Sticker fehlt") }
        let emoji = store.mySticker(id)?.emoji
        let sent = try await sendSticker(image: data, emoji: emoji, to: chat)
        store.setMyStickerUsed(id, at: Store.now())
        emit(.changed(chat: nil))
        return sent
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
        syncStickers()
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
        syncStickers()
        emit(.changed(chat: nil))
    }

    /// Im Paket eins nach vorn bzw. hinten.
    public func moveStickerInPack(_ sticker: String, pack: String, up: Bool) {
        guard var items = store.myStickerPacks().first(where: { $0.id == pack })?.stickers, let i = items.firstIndex(of: sticker) else { return }
        let j = up ? i - 1 : i + 1
        guard items.indices.contains(j) else { return }
        items.swapAt(i, j)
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

    /// Paket einer Nachricht hinzufügen: alle brauchbaren Sticker (Typ, Größe, SHA-256), Lottie fällt weg. Liefert die Zahl
    /// der aufgenommenen Sticker; nil = Paketdatei fehlt (noch nicht geladen) bzw. unbrauchbar.
    @discardableResult
    public func installStickerPack(from message: ChatMessage) async -> Int? {
        guard let localId = localStickerPackId(message), let file = await stickerPack(of: message), !file.preview,
              StickerRules.validPackId(file.id), let name = StickerRules.clip(file.name, StickerRules.maxName),
              file.stickers.count <= StickerRules.maxPerPack else { return nil }
        let now = Store.now()
        var ids = [String]()
        for d in file.stickers {
            let type = d.mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
            guard !d.deflated, type.hasPrefix("image/"), d.data.count <= Messenger.maxStickerImage,
                  let mime = MediaSniffer.imageMime(d.data), Crypto.sha256(d.data).hex == d.id.lowercased() else { continue }
            store.insertMySticker(id: d.id.lowercased(), mime: mime, data: d.data, emoji: StickerRules.clip(d.emoji, StickerRules.maxEmoji),
                                  favorite: false, at: now)
            ids.append(d.id.lowercased())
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
        let stickers = pack.stickers.compactMap { id -> StickerData? in
            guard let data = store.myStickerData(id), let s = store.mySticker(id) else { return nil }
            return StickerData(id: id, mime: s.mime, data: data, emoji: s.emoji)
        }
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
        #if canImport(ImageIO)
        guard let source = CGImageSourceCreateWithData(d.data as CFData, nil) else { return nil }
        for side in [StickerRules.previewSide, 112, 80] {
            guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: side,
            ] as CFDictionary) else { return nil }
            let out = NSMutableData()
            guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil) else { return nil }
            CGImageDestinationAddImage(dest, image, nil)
            guard CGImageDestinationFinalize(dest) else { return nil }
            let data = out as Data
            if data.count <= StickerRules.maxPreviewBytes {
                return StickerData(id: Crypto.sha256(data).hex, mime: "image/png", data: data, emoji: d.emoji)
            }
        }
        return nil
        #else
        return nil
        #endif
    }
}
