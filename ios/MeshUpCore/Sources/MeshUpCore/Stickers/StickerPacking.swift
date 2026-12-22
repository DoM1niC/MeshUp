import Foundation

/// Sticker für Pakete und den Abgleich eigener Geräte ver- und entpacken (StickerPacks der App): Lottie mit zlib gepackt und mit
/// Standbild, Bilder wie sie sind; die ID ist die SHA-256 des (entpackten) Mediums.
enum StickerPacking {
    static let lottieMime = Messenger.lottieMime
    /// Standbild eines Lottie-Stickers höchstens.
    static let maxStillBytes = 64 * 1024

    struct Unpacked: Equatable {
        var id: String
        var mime: String
        var data: Data
        var still: Data?
        var emoji: String?
        var lottie: Bool { mime == StickerPacking.lottieMime }
    }

    /// Entpackt und geprüft (Größe, Format, SHA-256); nil = unbrauchbar, der Sticker fällt weg.
    static func unpack(_ d: StickerData) -> Unpacked? {
        let type = d.mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
        let lottie = type == lottieMime
        guard let data = d.deflated ? inflate(d.data, max: LottieLimits.maxBytes) : d.data, !data.isEmpty else { return nil }
        let mime: String
        if lottie {
            guard LottieParser.looksLikeLottie(data) else { return nil }
            mime = lottieMime
        } else {
            guard data.count <= Messenger.maxStickerImage, let image = MediaSniffer.imageMime(data) else { return nil }
            mime = image
        }
        let id = Crypto.sha256(data).hex
        guard d.id.lowercased() == id else { return nil }
        let still = d.still.flatMap { lottie && $0.count <= maxStillBytes && MediaSniffer.imageMime($0) != nil ? $0 : nil }
        return Unpacked(id: id, mime: mime, data: data, still: still, emoji: StickerRules.clip(d.emoji, StickerRules.maxEmoji))
    }

    static func pack(id: String, mime: String, data: Data, still: Data?, emoji: String?) -> StickerData? {
        let lottie = mime == lottieMime
        guard let packed = lottie ? deflate(data) : data else { return nil }
        return StickerData(id: id, mime: mime, data: packed, deflated: lottie, still: still.flatMap { lottie && $0.count <= maxStillBytes ? $0 : nil }, emoji: emoji)
    }

    /// Ungefähre Größe im Umschlag.
    static func size(_ d: StickerData) -> Int { d.data.count + (d.still?.count ?? 0) + 160 }

    /// Auf Umschläge von höchstens [max] Byte verteilt; was allein nicht passt, fällt weg.
    static func chunks(_ items: [StickerData], max: Int) -> [[StickerData]] {
        var out = [[StickerData]]()
        var current = [StickerData]()
        var bytes = 0
        for d in items {
            let s = size(d)
            if s > max { continue }
            if !current.isEmpty, bytes + s > max {
                out.append(current)
                current = []
                bytes = 0
            }
            current.append(d)
            bytes += s
        }
        if !current.isEmpty { out.append(current) }
        return out
    }

    // ---------------------------------------------------------------- zlib (RFC 1950) wie java.util.zip

    static func adler(_ data: Data) -> UInt32 {
        var a: UInt32 = 1, b: UInt32 = 0
        data.withUnsafeBytes { (p: UnsafeRawBufferPointer) in
            var i = 0
            while i < p.count {
                let end = min(p.count, i + 5552)
                while i < end {
                    a += UInt32(p[i])
                    b += a
                    i += 1
                }
                a %= 65521
                b %= 65521
            }
        }
        return b << 16 | a
    }

    static func deflate(_ data: Data) -> Data? {
        guard let raw = try? DeflateStream().process(data, final: true) else { return nil }
        let sum = adler(data)
        return Data([0x78, 0xda]) + raw + Data([UInt8(sum >> 24), UInt8(sum >> 16 & 0xff), UInt8(sum >> 8 & 0xff), UInt8(sum & 0xff)])
    }

    /// nil = kaputt oder entpackt größer als [max].
    static func inflate(_ data: Data, max: Int) -> Data? {
        let head = [UInt8](data.prefix(2))
        guard data.count > 6, head[0] & 0x0f == 8, head[1] & 0x20 == 0, (Int(head[0]) << 8 | Int(head[1])) % 31 == 0 else { return nil }
        struct TooLarge: Error {}
        var rest: Data? = Data(data.dropFirst(2))
        var out = Data()
        guard let tail = try? Inflater.inflate(more: {
            defer { rest = nil }
            return rest
        }, emit: { part in
            guard out.count + part.count <= max else { throw TooLarge() }
            out.append(part)
        }), tail.count >= 4 else { return nil }
        let sum = tail.prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        return sum == adler(out) ? out : nil
    }
}
