import Foundation

/// Hülle eines Lottie-Stickers: JSON, wie es im Protokoll reist; dazu gzip (Telegram .tgs) und ZIP (WhatsApp .was) – das Gateway packt
/// beide schon aus, andere Absender vielleicht nicht. Entpackt höchstens [LottieLimits.maxBytes].
enum LottieFile {
    static func json(_ data: Data) throws -> Data {
        guard data.count <= LottieLimits.maxBytes else { throw LottieError.tooLarge }
        let head = [UInt8](data.prefix(4))
        if head.count == 4, head[0] == 0x1f, head[1] == 0x8b { return try gunzip(data) }
        if head == [0x50, 0x4b, 0x03, 0x04] { return try unzip(data) }
        return data
    }

    private static func collect(_ run: ((Data) throws -> Void) throws -> Void) throws -> Data {
        var out = Data()
        do {
            try run { part in
                guard out.count + part.count <= LottieLimits.maxBytes else { throw LottieError.tooLarge }
                out.append(part)
            }
        } catch let e as LottieError { throw e } catch { throw LottieError.notLottie }
        return out
    }

    /// gzip (RFC 1952): Kopf mit wahlfreien Feldern, dann DEFLATE.
    private static func gunzip(_ data: Data) throws -> Data {
        let b = [UInt8](data)
        guard b.count > 18, b[2] == 8 else { throw LottieError.notLottie }
        let flags = b[3]
        var at = 10
        if flags & 4 != 0 {
            guard at + 2 <= b.count else { throw LottieError.notLottie }
            at += 2 + Int(b[at]) + Int(b[at + 1]) << 8
        }
        for flag in [UInt8(8), 16] where flags & flag != 0 {
            while at < b.count, b[at] != 0 { at += 1 }
            at += 1
        }
        if flags & 2 != 0 { at += 2 }
        guard at < b.count else { throw LottieError.notLottie }
        var rest: Data? = Data(b[at...])
        return try collect { emit in
            _ = try Inflater.inflate(more: {
                defer { rest = nil }
                return rest
            }, emit: emit)
        }
    }

    /// Erste Animation im ZIP (animation/animation.json bei WhatsApp).
    private static func unzip(_ data: Data) throws -> Data {
        let zip = ZipReader(data: data)
        do {
            var seen = 0
            while let e = try zip.next(), seen < 64 {
                seen += 1
                let name = e.name.lowercased()
                guard name.hasSuffix(".json"), name.contains("animation") else {
                    var skipped = 0
                    // Auch übersprungene Einträge dürfen nicht beliebig groß werden.
                    try zip.read { part in
                        skipped += part.count
                        if skipped > 4 * LottieLimits.maxBytes { throw LottieError.tooLarge }
                    }
                    continue
                }
                return try collect { emit in try zip.read(emit) }
            }
        } catch let e as LottieError { throw e } catch { throw LottieError.notLottie }
        throw LottieError.notLottie
    }
}
