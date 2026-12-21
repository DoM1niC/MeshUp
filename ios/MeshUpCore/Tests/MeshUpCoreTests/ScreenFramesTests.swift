import XCTest
@testable import MeshUpCore

/// Bilder der Broadcast-Erweiterung an die App (Calls/ScreenFrames.swift): Kopf hin und zurück, Strom in Stücken, Unsinn.
final class ScreenFramesTests: XCTestCase {
    func testHeaderRoundTripAndLimits() {
        let h = ScreenFrameHeader(width: 576, height: 1280, rotation: 90, timeMs: 123_456)
        let data = h.encode()
        XCTAssertEqual(data.count, ScreenFrameHeader.size)
        XCTAssertEqual(ScreenFrameHeader.decode(data), h)
        XCTAssertEqual(h.payloadLength, 576 * 1280 * 3 / 2)
        XCTAssertNil(ScreenFrameHeader.decode(ScreenFrameHeader(width: 577, height: 1280, rotation: 0, timeMs: 0).encode()), "ungerade Breite")
        XCTAssertNil(ScreenFrameHeader.decode(ScreenFrameHeader(width: 576, height: 1280, rotation: 45, timeMs: 0).encode()), "schiefe Drehung")
        XCTAssertNil(ScreenFrameHeader.decode(ScreenFrameHeader(width: 8, height: 1280, rotation: 0, timeMs: 0).encode()), "zu klein")
        var wrong = data
        wrong[0] = 0
        XCTAssertNil(ScreenFrameHeader.decode(wrong))
        XCTAssertNil(ScreenFrameHeader.decode(data.prefix(10)))
    }

    func testStreamInPiecesGivesWholeFrames() {
        let a = ScreenFrameHeader(width: 16, height: 16, rotation: 0, timeMs: 1)
        let b = ScreenFrameHeader(width: 32, height: 16, rotation: 270, timeMs: 2)
        let planesA = Data((0..<a.payloadLength).map { UInt8($0 % 251) })
        let planesB = Data(repeating: 9, count: b.payloadLength)
        let stream = a.encode() + planesA + b.encode() + planesB
        var reader = ScreenFrameReader()
        var got = [(header: ScreenFrameHeader, planes: Data)]()
        var offset = 0
        // Stücke wie vom Socket: mal mitten im Kopf, mal mitten in den Ebenen.
        for size in [7, 100, 3, 500, 1, 10_000] where offset < stream.count {
            let end = min(stream.count, offset + size)
            got += reader.append(stream.subdata(in: offset..<end))
            offset = end
        }
        XCTAssertEqual(got.map(\.header), [a, b])
        XCTAssertEqual(got.map(\.planes), [planesA, planesB])
        XCTAssertFalse(reader.failed)
    }

    func testRotationFromReplayKitOrientation() {
        // CGImagePropertyOrientation: up 1, down 3, right 6, left 8
        XCTAssertEqual([1, 3, 6, 8, 0, 99].map { ScreenFrameHeader.rotation(orientation: $0) }, [0, 180, 90, 270, 0, 0])
    }

    func testGarbageBreaksTheStream() {
        var reader = ScreenFrameReader()
        XCTAssertTrue(reader.append(Data(repeating: 1, count: 40)).isEmpty)
        XCTAssertTrue(reader.failed)
        let ok = ScreenFrameHeader(width: 16, height: 16, rotation: 0, timeMs: 0)
        XCTAssertTrue(reader.append(ok.encode() + Data(count: ok.payloadLength)).isEmpty, "nach einem Fehler nichts mehr")
    }
}
