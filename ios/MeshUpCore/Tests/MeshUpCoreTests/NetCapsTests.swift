import Foundation
import XCTest
@testable import MeshUpCore

/// Fähigkeiten mehrerer Netze (NetCapsTest.kt der App): Was die RoomFeatures nicht nennen, kann das Netz nicht; ganz ohne Angabe
/// gilt, was MeshUp kann, mit den Fristen des Netzes. Dazu, was die Oberfläche daraus macht (Chats/ChatAbilities.swift).
final class NetCapsTests: XCTestCase {
    private let whatsapp = """
        {"id":"fi.mau.whatsapp.capabilities.2025_01_10","formatting":{"bold":2},
         "file":{"m.image":{"mime_types":{"image/jpeg":2,"image/png":1},"caption":2},
                 "m.video":{"mime_types":{"video/mp4":2}},"m.audio":{"mime_types":{"audio/mpeg":2}},
                 "org.matrix.msc3245.voice":{"mime_types":{"audio/ogg; codecs=opus":2,"audio/ogg":0}},
                 "m.file":{"mime_types":{"*/*":2}},"m.sticker":{"mime_types":{"image/webp":2}}},
         "max_text_length":65536,"location_message":2,"poll":2,"poll_end":0,"poll_max_options":12,"poll_option_max_length":100,
         "reply":2,"edit":2,"edit_max_age":900,"delete":2,"delete_max_age":172800,"reaction":2,"reaction_count":1,
         "read_receipts":true,"typing_notifications":true,"delete_chat":true}
        """
    private let snapchat = #"{"id":"eu.threedns.meshup.snapchat.v1","reply":2,"delete":2,"reaction":2,"read_receipts":true,"typing_notifications":true}"#
    private let day: Int64 = 86_400_000

    func testWhatsappCanEverything() {
        let c = NetCaps.parse(whatsapp)
        XCTAssertTrue(c.edit && c.delete && c.reply && c.reaction && c.location && c.poll && c.typing && c.readReceipts)
        XCTAssertEqual(c.editMaxAgeMs, 900_000)
        XCTAssertEqual(c.deleteMaxAgeMs, 172_800_000)
        XCTAssertEqual(c.maxTextLength, 65536)
        XCTAssertTrue(c.images && c.videos && c.audio && c.voice && c.documents && c.visualMedia && c.anyFile)
        XCTAssertFalse(c.canSendFile("fi.mau.gif"), "GIF nicht genannt")
        XCTAssertTrue(NetCaps.cards(rich: true, networkCaps: nil, chat: c))
        XCTAssertTrue(c.canEdit(sentAt: 0, now: 900_000))
        XCTAssertFalse(c.canEdit(sentAt: 0, now: 900_001))
        XCTAssertFalse(c.canDelete(sentAt: 0, now: 3 * day))
    }

    func testSnapchatIsTextOnly() {
        let c = NetCaps.parse(snapchat)
        XCTAssertTrue(c.reply && c.reaction && c.delete && c.typing && c.readReceipts)
        XCTAssertFalse(c.edit, "Bearbeiten fehlt = geht nicht")
        XCTAssertFalse(c.poll || c.location)
        XCTAssertFalse(c.images || c.videos || c.audio || c.voice || c.documents || c.visualMedia || c.anyFile)
        XCTAssertTrue(c.canDelete(sentAt: 0, now: 365 * day), "ohne Frist jederzeit")
        XCTAssertFalse(c.canEdit(sentAt: 1_000, now: 1_000))
        XCTAssertFalse(NetCaps.cards(rich: true, networkCaps: nil, chat: c), "das Netz nimmt nichts außer Text")
        let a = ChatAbilities.of(c, cards: false, viewOnce: [], threads: false)
        XCTAssertFalse(a.attach || a.voice || a.stickers || a.pollEnd || a.pin || a.liveLocation)
        XCTAssertTrue(a.reply && a.react)
    }

    func testWithoutCapabilitiesMeshUpDefaults() {
        for text in [nil, "", "kein json", "{}", "[]"] {
            let c = NetCaps.parse(text)
            XCTAssertEqual(c, NetCaps(), text ?? "nil")
            XCTAssertTrue(c.edit && c.poll && c.location && c.anyFile && c.voice)
            XCTAssertNil(c.files)
        }
        // Fristen der Netze ohne Angabe der Bridge; Telegram & Co. haben keine.
        XCTAssertEqual(NetCaps.parse(nil, network: "signal").editMaxAgeMs, day)
        XCTAssertEqual(NetCaps.parse(nil, network: "whatsapp").deleteMaxAgeMs, 2 * day)
        XCTAssertEqual(NetCaps.parse(nil, network: "telegram").editMaxAgeMs, 0)
    }

    func testFileTypesNeedASupportedMime() {
        let c = NetCaps.parse(#"{"reply":2,"file":{"m.image":{"mime_types":{"image/png":0,"image/gif":-1}},"m.video":{"mime_types":{"video/mp4":1}},"m.file":"kaputt"}}"#)
        XCTAssertFalse(c.images)
        XCTAssertTrue(c.videos && c.visualMedia)
        XCTAssertFalse(c.documents)
        let audio = NetCaps.parse(#"{"file":{"m.audio":{"mime_types":{"audio/mpeg":2}}}}"#)
        XCTAssertTrue(audio.voice, "Sprachnachrichten gehen auch als Audio")
        XCTAssertFalse(audio.documents)
    }

    func testNetworkCapsFromTheHello() {
        let sc = #"{"disappearingMessages":false,"ffmpeg":true,"cards":false}"#
        XCTAssertFalse(NetCaps.cards(rich: true, networkCaps: sc, chat: NetCaps()))
        XCTAssertFalse(NetCaps.cards(rich: false, networkCaps: nil, chat: NetCaps()))
        let on = #"{"viewOnceSend":true}"#, kinds = #"{"viewOnceSend":true,"viewOnceKinds":["image","voice","quatsch"]}"#
        XCTAssertEqual(NetCaps.viewOnceKinds(features: ["viewoncesend.v1"], networkCaps: on, netKind: "dm", chatCaps: nil), [.photo, .video])
        XCTAssertEqual(NetCaps.viewOnceKinds(features: ["viewoncesend.v1"], networkCaps: kinds, netKind: "group", chatCaps: nil), [.photo, .voice])
        XCTAssertEqual(NetCaps.viewOnceKinds(features: [], networkCaps: on, netKind: "dm", chatCaps: nil), [])
        XCTAssertEqual(NetCaps.viewOnceKinds(features: ["viewoncesend.v1"], networkCaps: on, netKind: "channel", chatCaps: nil), [])
        XCTAssertEqual(NetCaps.viewOnceKinds(features: ["viewoncesend.v1"], networkCaps: on, netKind: "dm", chatCaps: #"{"viewOnceSend":false}"#), [])
    }

    func testMessagesCanBeEditedOnlyInTime() {
        func message(sentAt: Int64, status: MessageStatus = .sent, kind: MessageKind = .text) -> ChatMessage {
            ChatMessage(id: "m", chat: "c", outgoing: true, kind: kind, text: "Hallo", sentAt: sentAt, receivedAt: sentAt, status: status, read: true,
                        replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        }
        let mesh = ChatAbilities()
        XCTAssertTrue(mesh.canEdit(message(sentAt: 0, status: .pending), now: Messenger.editWindowMs))
        XCTAssertFalse(mesh.canEdit(message(sentAt: 0), now: Messenger.editWindowMs + 1))
        XCTAssertFalse(mesh.canEdit(message(sentAt: 0, status: .failed), now: 1))
        XCTAssertFalse(mesh.canEdit(message(sentAt: 0, kind: .system), now: 1))
        XCTAssertTrue(mesh.canDeleteForAll(message(sentAt: 0), now: 365 * day))
        let net = ChatAbilities.of(NetCaps.parse(whatsapp), cards: true, viewOnce: [], threads: false)
        XCTAssertFalse(net.canEdit(message(sentAt: 0, status: .pending), now: 1), "erst, wenn das Netz sie hat")
        XCTAssertTrue(net.canEdit(message(sentAt: 0), now: 1))
        XCTAssertFalse(net.canDeleteForAll(message(sentAt: 0), now: 3 * day))
    }
}
