import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Laufende Sticker (Stickers/StickerFrames.swift): GIF, APNG und animiertes WebP über ImageIO, Lottie, Standbild.
final class StickerFramesTests: XCTestCase {
    private static func solid(_ rgb: [Double], side: Int = 32) -> CGImage {
        let ctx = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        ctx.setFillColor(CGColor(srgbRed: rgb[0], green: rgb[1], blue: rgb[2], alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: side, height: side))
        return ctx.makeImage()!
    }

    /// GIF bzw. APNG: rot, grün, blau.
    static func animation(_ type: UTType, delays: [Double] = [0.1, 0.2, 0.3], side: Int = 32) -> Data {
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, type.identifier as CFString, delays.count, nil)!
        let colors = [LottieTests.red, LottieTests.green, LottieTests.blue]
        for (i, d) in delays.enumerated() {
            let p: [CFString: Any] = type == .gif ? [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: d]]
                : [kCGImagePropertyPNGDictionary: [kCGImagePropertyAPNGDelayTime: d]]
            CGImageDestinationAddImage(dest, solid(colors[i % 3], side: side), p as CFDictionary)
        }
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    /// Animiertes WebP von Hand: je Bild ein verlustfreies VP8L aus einer Farbe (fünf Präfixcodes mit einem Symbol, keine Pixeldaten).
    static func webp(_ colors: [[UInt8]], delay: Int, side: Int = 32) -> Data {
        func le(_ v: Int, _ n: Int) -> Data { Data((0..<n).map { UInt8(v >> ($0 * 8) & 0xff) }) }
        func chunk(_ name: String, _ body: Data) -> Data { Data(name.utf8) + le(body.count, 4) + body + (body.count % 2 == 1 ? Data([0]) : Data()) }
        func vp8l(_ c: [UInt8]) -> Data {
            var bits = [Int]()
            func put(_ v: Int, _ n: Int) { for i in 0..<n { bits.append(v >> i & 1) } }
            put(side - 1, 14)
            put(side - 1, 14)
            put(1, 1) // Alphakanal
            put(0, 3)
            put(0, 3) // keine Umrechnung, kein Farbspeicher, keine Gruppen
            for symbol in [Int(c[1]), Int(c[0]), Int(c[2]), Int(c[3]), 0] {
                put(1, 1) // einfacher Code
                put(0, 1) // ein Symbol
                put(1, 1) // mit 8 Bit
                put(symbol, 8)
            }
            while bits.count % 8 != 0 { bits.append(0) }
            return Data([0x2f]) + Data(stride(from: 0, to: bits.count, by: 8).map { i in UInt8((0..<8).reduce(0) { $0 | bits[i + $1] << $1 }) }) + Data(count: 4)
        }
        var body = Data("WEBP".utf8)
        body += chunk("VP8X", Data([0x12, 0, 0, 0]) + le(side - 1, 3) + le(side - 1, 3))
        body += chunk("ANIM", Data(count: 6))
        for c in colors {
            body += chunk("ANMF", le(0, 3) + le(0, 3) + le(side - 1, 3) + le(side - 1, 3) + le(delay, 3) + Data([2]) + chunk("VP8L", vp8l(c)))
        }
        return Data("RIFF".utf8) + le(body.count, 4) + body
    }

    private func color(_ image: CGImage?) throws -> [Int] { LottieTests.picture(try XCTUnwrap(image)).color(50, 50) }

    func testGifAndApng() throws {
        for type in [UTType.gif, .png] {
            let f = try XCTUnwrap(StickerFrames.load(Self.animation(type)))
            XCTAssertEqual(f.frameCount, 3, type.identifier)
            XCTAssertFalse(f.isLottie)
            XCTAssertEqual(f.duration, 0.6, accuracy: 0.02)
            XCTAssertEqual([0, 0.05, 0.15, 0.35, 0.59, 0.65, 0.75].map(f.index), [0, 0, 1, 2, 2, 0, 1])
            for (i, c) in [[255, 0, 0, 255], [0, 255, 0, 255], [0, 0, 255, 255]].enumerated() {
                let p = try color(f.image(i, maxPixel: 16))
                XCTAssert(zip(p, c).allSatisfy { abs($0 - $1) < 12 }, "\(type.identifier) \(i): \(p)")
            }
            XCTAssertEqual(f.image(1, maxPixel: 16)?.width, 16)
        }
        // Zu kurze Bilder laufen wie anderswo mit 100 ms.
        XCTAssertEqual(try XCTUnwrap(StickerFrames.load(Self.animation(.gif, delays: [0, 0.01]))).duration, 0.2, accuracy: 0.01)
    }

    func testAnimatedWebP() throws {
        let data = Self.webp([[255, 0, 0, 255], [0, 255, 0, 255], [0, 0, 255, 255]], delay: 100)
        XCTAssertEqual(MediaSniffer.imageMime(data), "image/webp")
        XCTAssert(MediaSniffer.looksAnimated(data))
        let f = try XCTUnwrap(StickerFrames.load(data))
        XCTAssertEqual(f.frameCount, 3)
        XCTAssertEqual(f.duration, 0.3, accuracy: 0.01)
        XCTAssertEqual(try color(f.image(1, maxPixel: 32)), [0, 255, 0, 255])
        XCTAssertEqual(try color(f.image(2, maxPixel: 32)), [0, 0, 255, 255])
        XCTAssertEqual(try color(f.image(0, maxPixel: 32)), [255, 0, 0, 255])
    }

    func testStillSkipsBlankStart() throws {
        // Der Ball wird erst ab der Hälfte sichtbar.
        let late = LottieTests.file([LottieTests.layer([LottieTests.rect(20, 20, 60, 60), LottieTests.fill(LottieTests.red)], ["ip": 25])])
        let f = try XCTUnwrap(StickerFrames.load(late))
        XCTAssert(f.isLottie && f.isAnimated)
        XCTAssertEqual(f.frameCount, 60)
        XCTAssertLessThan(StickerFrames.coverage(try XCTUnwrap(f.image(0, maxPixel: 64))), 0.001)
        XCTAssertEqual(try color(f.still(maxPixel: 64)), [255, 0, 0, 255])
        // Nirgends etwas zu sehen: kein Standbild.
        let never = LottieTests.file([LottieTests.layer([LottieTests.rect(20, 20, 60, 60), LottieTests.fill(LottieTests.red, o: 0)])])
        XCTAssertNil(try XCTUnwrap(StickerFrames.load(never)).still(maxPixel: 64))
    }

    func testStillsRatesAndJunk() throws {
        let png = try XCTUnwrap(StickerFrames.load(StickerTests.png(side: 64)))
        XCTAssertFalse(png.isAnimated)
        XCTAssertEqual(png.index(at: 5), 0)
        XCTAssertEqual(png.still(maxPixel: 32)?.width, 32)
        // 60 Bilder je Sekunde werden halbiert, die Dauer bleibt.
        let fast = try XCTUnwrap(StickerFrames.load(LottieTests.file([LottieTests.layer([LottieTests.rect(0, 0, 9, 9), LottieTests.fill(LottieTests.red)])], assets: [], ["fr": 60])))
        XCTAssertEqual(fast.duration, 1)
        XCTAssertEqual(fast.frameCount, 30)
        XCTAssertNil(StickerFrames.load(Data("kein Bild".utf8)))
        XCTAssertNil(StickerFrames.load(Data([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3])))
        // PNG-Kopf mit 100 000 × 100 000 Pixeln: gar nicht erst dekodieren.
        var huge = StickerTests.png(side: 16)
        huge.replaceSubrange(16..<24, with: [0, 1, 0x86, 0xa0, 0, 1, 0x86, 0xa0])
        XCTAssertNil(StickerFrames.load(huge))
        XCTAssertNil(StillImage.decode(huge, maxPixel: 64))
        // Abgeschnittenes GIF: spielt, was da ist, oder gar nichts – ohne Absturz.
        let gif = Self.animation(.gif)
        for n in stride(from: 6, to: gif.count, by: 11) {
            let f = StickerFrames.load(gif.prefix(n))
            _ = f?.image((f?.frameCount ?? 1) - 1, maxPixel: 16)
        }
    }
}
