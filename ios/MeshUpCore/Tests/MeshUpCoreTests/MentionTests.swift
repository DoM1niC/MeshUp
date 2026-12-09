import Foundation
import XCTest
@testable import MeshUpCore

/// Erwähnungen im Protokoll (MentionPayloadTest.kt): MessagePayload.mentions und Payload.edit(mentions:). Ohne Erwähnungen bleiben
/// die Bytes genau wie vor dem Feld (dieselben Vektoren wie in relay/test/vectors/kotlin.json, dort von der Zeit vor den
/// Erwähnungen) – ältere Versionen lesen neue Nachrichten, sie überlesen das unbekannte Feld.
final class MentionTests: XCTestCase {
    private func vector(_ name: String) throws -> [String: Any] {
        try XCTUnwrap(try Repo.kotlinVectors.list("payloads").first { $0.str("name") == name }, name)
    }

    func testWithoutMentionsTheBytesStayTheSame() throws {
        let v = try vector("msg-group")
        var group = MessagePayload(id: "m-g", sentAt: v.dict("json").int("sentAt"), text: "In der Gruppe",
                                   groupId: "6f1c3c1e-0000-4000-8000-000000000001")
        XCTAssertEqual(try Payload.message(group).encode().hex, v.str("hex"))
        group.mentions = []
        XCTAssertEqual(try Payload.message(group).encode().hex, v.str("hex"))
        guard case .edit(_, _, _, let mentions) = try Payload.decode(try Payload.edit(id: "m-1", text: "x", editedAt: 5).encode()) else {
            return XCTFail("keine Bearbeitung")
        }
        XCTAssertTrue(mentions.isEmpty)
        XCTAssertEqual(try Payload.edit(id: "m-1", text: "x", editedAt: 5).encode(),
                       try Payload.edit(id: "m-1", text: "x", editedAt: 5, mentions: []).encode())
    }

    func testMentionsGoThroughTheCodec() throws {
        var m = MessagePayload(id: "m-mn", sentAt: 1, text: "😀 @Anna und @alle", groupId: "6f1c3c1e-0000-4000-8000-000000000001")
        m.mentions = [Mention(id: String(repeating: "ab", count: 32), start: 3, length: 5), Mention(id: Mention.all, start: 13, length: 5)]
        guard case .message(let back) = try Payload.decode(try Payload.message(m).encode()) else { return XCTFail("keine Nachricht") }
        XCTAssertEqual(back.mentions, m.mentions)
        // Lage in UTF-16-Einheiten: Das Emoji zählt doppelt.
        XCTAssertEqual((try XCTUnwrap(m.text) as NSString).substring(with: NSRange(location: 3, length: 5)), "@Anna")
        let e = Payload.edit(id: "m-mn", text: "@Bea bitte", editedAt: 7,
                             mentions: [Mention(id: "@whatsapp_lid-222:bridge.meshup.invalid", start: 0, length: 4)])
        XCTAssertEqual(try Payload.decode(try e.encode()), e)
    }
}
