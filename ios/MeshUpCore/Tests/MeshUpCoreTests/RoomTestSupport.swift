import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Was ein iPhone-Hauptgerät selbst schreibt – über die Wege der App (senden, Gruppe und Liste anlegen, posten …), ohne Netz.
/// Für die Room-Dateien ans Android-Gerät (RoomArchiveTests, RoomFlowTests) und den Vektor ios-room.json.
struct RoomTestData {
    var bert: String
    var carla: String
    var group: String
    var list: String
    var chatList: String
    var post: String
    /// Name → Nachrichten-ID (im Chat mit Bert, sonst wie genannt).
    var ids: [String: String]
}

enum RoomTestSupport {
    /// Farbiges Bild [width] × [height] als JPEG bzw. PNG.
    static func image(width: Int, height: Int, png: Bool = false) -> Data {
        let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                            bitmapInfo: (png ? CGImageAlphaInfo.premultipliedLast : CGImageAlphaInfo.noneSkipLast).rawValue)!
        for i in 0..<8 {
            ctx.setFillColor(red: CGFloat(i) / 8, green: 0.4, blue: 1 - CGFloat(i) / 8, alpha: 1)
            ctx.fill(CGRect(x: i * width / 8, y: 0, width: max(1, width / 8), height: height))
        }
        let out = NSMutableData()
        let type = png ? UTType.png : UTType.jpeg
        let dest = CGImageDestinationCreateWithData(out, type.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
        CGImageDestinationFinalize(dest)
        return out as Data
    }
}

extension Messenger {
    /// Profil, Kontakte, Einzelchats mit allen Arten (Text, Antwort, Reaktion, Foto, Umfrage mit Stimme, Standort,
    /// Sprachnachricht, Datei, Link mit Bild, Kontaktkarte, Sticker, Gelöschtes, Angeheftetes), Gruppe mit Erwähnung,
    /// Broadcast-Liste, Anruf, Chatliste, eigener Sticker, Feed-Beitrag und wem ich folge.
    func fillRoomTestData(dir: URL) async throws -> RoomTestData {
        let now = Store.now()
        await setProfileName("Anna")
        store.setSetting("profile.about", "Unterwegs")
        _ = store.setAvatar(myKey, RoomTestSupport.image(width: 64, height: 64))
        store.setSetting("privacy.readReceipts", "0")
        let bert = KeyPair.generate().publicKey.hex
        let carla = KeyPair.generate().publicKey.hex
        _ = ensureContact(bert, name: "Bert")
        store.saveContactFlag(bert)
        _ = ensureContact(carla, name: "Carla")
        store.saveContactFlag(carla)
        _ = store.setAvatar(bert, RoomTestSupport.image(width: 48, height: 48))

        var ids = [String: String]()
        _ = store.insert(ChatMessage(id: "in-1", chat: bert, outgoing: false, kind: .text, text: "Hallo Anna", sentAt: now - 60_000, receivedAt: now - 60_000,
                                     status: .delivered, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        _ = store.setReaction(chat: bert, messageId: "in-1", from: myKey, emoji: "👍", at: now - 59_000)
        ids["text"] = "in-1"
        ids["reply"] = try await send(OutgoingMessage(text: "Hallo Bert", replyTo: "in-1"), to: bert)
        var photo = OutgoingMessage(text: "Gipfel")
        photo.image = RoomTestSupport.image(width: 320, height: 240)
        photo.imageWidth = 320
        photo.imageHeight = 240
        ids["photo"] = try await send(photo, to: bert)
        let poll = try await send(OutgoingMessage(text: "Pizza?", poll: PollInfo(options: ["Ja", "Nein"], multiple: false)), to: bert)
        _ = store.setVote(chat: bert, pollId: poll, voter: bert, choices: [0], at: now - 50_000)
        ids["poll"] = poll
        ids["location"] = try await sendLocation(lat: 52.520008, lon: 13.404954, accuracy: 12, to: bert)
        ids["voice"] = try await sendVoice(VoiceAudio.Recording(ogg: Data(repeating: 0x4F, count: 900), durationMs: 2_500, waveform: Data([1, 6, 12, 6, 1])),
                                           to: bert)
        let file = dir.appendingPathComponent("bild-\(UUID().uuidString).jpg")
        try RoomTestSupport.image(width: 320, height: 240).write(to: file)
        ids["file"] = try await sendFile(FileDraft(url: file, name: "bild.jpg", mime: "image/jpeg", thumbnail: RoomTestSupport.image(width: 48, height: 36),
                                                   width: 320, height: 240), to: bert)
        try? FileManager.default.removeItem(at: file)
        ids["link"] = try await send(OutgoingMessage(text: "Schau https://example.org/tour",
                                                     link: LinkPreview(url: "https://example.org/tour", title: "Tour", description: "Zwei Tage",
                                                                       image: RoomTestSupport.image(width: 120, height: 63))), to: bert)
        _ = store.insert(ChatMessage(id: "in-del", chat: bert, outgoing: false, kind: .text, text: "weg", sentAt: now - 40_000, receivedAt: now - 40_000,
                                     status: .delivered, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: true))
        ids["deleted"] = "in-del"
        store.setPinned(chat: bert, id: ids["reply"]!, until: now + 86_400_000)
        ids["card"] = try await sendContacts(vcard: "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Max Muster\r\nTEL:+49301234567\r\nEND:VCARD\r\n", to: carla)
        let sticker = RoomTestSupport.image(width: 64, height: 64, png: true)
        ids["sticker"] = try await sendSticker(image: sticker, emoji: "🐱", to: carla)
        store.insertMySticker(id: Crypto.sha256(sticker).hex, mime: "image/png", data: sticker, emoji: "🐱", favorite: true, at: now - 30_000)

        let group = try await createGroup(name: "Wanderclub", members: [bert, carla], description: "Berge und Seen")
        var mention = OutgoingMessage(text: "@Bert kommst du?")
        mention.mentions = [Mention(id: bert, start: 0, length: 5)]
        ids["group"] = try await send(mention, to: group)
        let list = try createBroadcastList(name: "Familie", recipients: [bert, carla])
        ids["broadcast"] = try await send(OutgoingMessage(text: "Rundnachricht"), to: list)
        let call = store.logCall(CallLogEntry(id: "call-1", peerKey: carla, outgoing: false, startedAt: now - 20_000, durationSec: 0, status: .missed,
                                              video: true))
        store.writeCallMessage(call)
        let chatList = UUID().uuidString.lowercased()
        store.saveChatList(ChatList(id: chatList, name: "Freunde", emoji: "⭐", color: 2, position: 0, chats: [bert, group]))
        let post = try await postToFeed(text: "Erster Beitrag #berge")
        var person = FeedPerson(key: bert)
        person.following = .following
        person.followingAt = now - 10_000
        person.follower = true
        person.followerAt = now - 10_000
        store.saveFeedPerson(person)
        return RoomTestData(bert: bert, carla: carla, group: group, list: list, chatList: chatList, post: post, ids: ids)
    }
}
