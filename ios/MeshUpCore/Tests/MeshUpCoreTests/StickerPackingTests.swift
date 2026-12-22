import XCTest
@testable import MeshUpCore

/// Sticker ver- und entpacken (Stickers/StickerPacking.swift) – die Fälle aus StickerPacksTest.kt: ID nachgerechnet, Lottie
/// gepackt und begrenzt, auf Umschläge verteilt; dazu zlib gegen das Systemprogramm.
final class StickerPackingTests: XCTestCase {
    private func webp(_ seed: Int, _ size: Int = 300) -> Data {
        var b = [UInt8](repeating: 0, count: size)
        b.replaceSubrange(0..<4, with: Array("RIFF".utf8))
        b.replaceSubrange(8..<16, with: Array("WEBPVP8X".utf8))
        b[20] = 0x10
        for i in 30..<size { b[i] = UInt8(truncatingIfNeeded: i * 7 + seed) }
        return Data(b)
    }

    private func data(_ bytes: Data, _ emoji: String? = nil) -> StickerData {
        StickerPacking.pack(id: Crypto.sha256(bytes).hex, mime: "image/webp", data: bytes, still: nil, emoji: emoji)!
    }

    private let lottie = Data(("{\"v\":\"5.7.4\",\"fr\":30,\"ip\":0,\"op\":60,\"w\":512,\"h\":512,\"layers\":["
        + (1...200).map { "{\"ty\":4,\"ind\":\($0),\"nm\":\"Ebene \($0)\"}" }.joined(separator: ",") + "]}").utf8)

    func testEveryStickerIsCheckedWhenAdded() {
        let bytes = webp(1)
        let ok = StickerPacking.unpack(data(bytes, " 😺 "))
        XCTAssertEqual(ok?.id, Crypto.sha256(bytes).hex)
        XCTAssertEqual(ok?.mime, "image/webp")
        XCTAssertEqual(ok?.emoji, "😺")
        XCTAssertNil(StickerPacking.unpack(StickerData(id: String(repeating: "a", count: 64), mime: "image/webp", data: bytes)))
        XCTAssertNil(StickerPacking.unpack(data(Data("hallo".utf8))), "kein Bild")
        XCTAssertNil(StickerPacking.unpack(data(webp(2, Messenger.maxStickerImage + 1))), "zu groß")
    }

    func testLottieTravelsPackedAndIsLimited() throws {
        let still = webp(9)
        let packed = try XCTUnwrap(StickerPacking.pack(id: Crypto.sha256(lottie).hex, mime: StickerPacking.lottieMime, data: lottie, still: still, emoji: "🐘"))
        XCTAssertTrue(packed.deflated)
        XCTAssertLessThan(packed.data.count * 3, lottie.count)
        let back = try XCTUnwrap(StickerPacking.unpack(packed))
        XCTAssertEqual(back.data, lottie)
        XCTAssertTrue(back.lottie)
        XCTAssertEqual(back.still, still)
        let image = try XCTUnwrap(StickerPacking.pack(id: "x", mime: "image/webp", data: still, still: still, emoji: nil))
        XCTAssertFalse(image.deflated)
        XCTAssertNil(image.still)
        // Entpackt größer als erlaubt, kein Lottie bzw. kaputt: weg.
        let bomb = try XCTUnwrap(StickerPacking.deflate(Data(repeating: 0x7b, count: LottieLimits.maxBytes + 10)))
        XCTAssertNil(StickerPacking.unpack(StickerData(id: String(repeating: "a", count: 64), mime: StickerPacking.lottieMime, data: bomb, deflated: true)))
        let text = Data("{\"a\":1}".utf8)
        XCTAssertNil(StickerPacking.unpack(StickerData(id: Crypto.sha256(text).hex, mime: StickerPacking.lottieMime, data: text)))
        XCTAssertNil(StickerPacking.inflate(Data("kein deflate".utf8), max: 1000))
        XCTAssertNil(StickerPacking.inflate(StickerPacking.deflate(Data(count: 5000))!, max: 4000))
        // Verfälscht: Die Prüfsumme (Adler-32) stimmt nicht.
        var broken = packed.data
        broken[broken.count - 1] ^= 1
        XCTAssertNil(StickerPacking.inflate(broken, max: 100_000))
        XCTAssertNil(StickerPacking.inflate(packed.data.prefix(packed.data.count - 6), max: 100_000))
    }

    /// zlib.compress(b"MeshUp" * 5, 9) aus Python (dieselbe zlib wie java.util.zip).
    func testZlibVectors() {
        let plain = Data(String(repeating: "MeshUp", count: 5).utf8)
        XCTAssertEqual(StickerPacking.adler(Data("Wikipedia".utf8)), 0x11e6_0398)
        XCTAssertEqual(StickerPacking.inflate(hexData("78daf34d2dce082df0c5410200b2cf0b9b"), max: 100), plain)
        XCTAssertEqual(StickerPacking.inflate(StickerPacking.deflate(plain)!, max: 100), plain)
    }

    private func hexData(_ s: String) -> Data {
        var out = Data()
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            out.append(UInt8(s[i..<j], radix: 16)!)
            i = j
        }
        return out
    }

    func testStickersAreSplitIntoEnvelopes() {
        let items = [100, 200, 300, 900, 150].enumerated().map { data(webp($0.offset, $0.element)) }
        // 900 passt allein nicht und fällt weg; sonst in Reihenfolge, je höchstens 700 Byte (mit Zuschlag je Sticker).
        XCTAssertEqual(StickerPacking.chunks(items, max: 700).map { $0.map(\.data.count) }, [[100, 200], [300], [150]])
        XCTAssertTrue(StickerPacking.chunks([], max: 600).isEmpty)
    }
}
