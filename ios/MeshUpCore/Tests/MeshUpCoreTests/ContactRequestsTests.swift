import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Kontaktanfrage aus einer Gruppe heraus (Contacts/ContactRequests.swift), verifiziert per QR-Scan und Fotos in
/// Benachrichtigungen (Notifications/NotificationImages.swift).
final class ContactRequestsTests: XCTestCase {

    // ---------------------------------------------------------------- Regeln

    func testSystemTextRoundTrip() {
        XCTAssertEqual(ContactRequests.systemText(groupTitle: nil, viaDirectory: false), "intro")
        XCTAssertEqual(ContactRequests.origin("intro"), .plain)
        XCTAssertEqual(ContactRequests.origin(ContactRequests.systemText(groupTitle: " Familie ", viaDirectory: true)), .group("Familie"))
        XCTAssertEqual(ContactRequests.origin(ContactRequests.systemText(groupTitle: "a|b", viaDirectory: false)), .group("a|b"))
        XCTAssertEqual(ContactRequests.origin(ContactRequests.systemText(groupTitle: "  ", viaDirectory: true)), .directory)
        XCTAssertNil(ContactRequests.origin("timer:5000"))
        XCTAssertEqual(ContactRequests.sentence(.group("Familie"), name: "Anna"), "Anna hat dich über die Gruppe „Familie“ als Kontakt hinzugefügt")
    }

    func testOfferRules() {
        let group = GroupInfo(id: UUID().uuidString.lowercased(), name: "Team", version: 1, active: true, createdAt: 0)
        let key = String(repeating: "ab", count: 32)
        let member = GroupMemberInfo(key: key, name: "Bob")
        XCTAssertTrue(ContactRequests.offer(group: group, member: member, contact: nil, mine: false))
        // Unbekannter, aber nicht gespeicherter Kontakt (etwa aus einer anderen Gruppe): ebenfalls.
        let stranger = Contact(key: key, name: "Bob", saved: false, createdAt: 0)
        XCTAssertTrue(ContactRequests.offer(group: group, member: member, contact: stranger, mine: false))
        var saved = stranger
        saved.saved = true
        XCTAssertFalse(ContactRequests.offer(group: group, member: member, contact: saved, mine: false))
        var blocked = stranger
        blocked.blocked = true
        XCTAssertFalse(ContactRequests.offer(group: group, member: member, contact: blocked, mine: false))
        XCTAssertFalse(ContactRequests.offer(group: group, member: member, contact: nil, mine: true))
        XCTAssertFalse(ContactRequests.offer(group: group, member: GroupMemberInfo(key: key, name: "", anonymous: true), contact: nil, mine: false))
        XCTAssertFalse(ContactRequests.offer(group: group, member: nil, contact: nil, mine: false))
        XCTAssertFalse(ContactRequests.offer(group: nil, member: member, contact: nil, mine: false))
        // Netz-Kontakt (x:-ID) bzw. keine MeshUp-Gruppe.
        XCTAssertFalse(ContactRequests.offer(group: group, member: GroupMemberInfo(key: "x:12345678:abc", name: "Netz"), contact: nil, mine: false))
        let netGroup = GroupInfo(id: "x:12345678:grp", name: "Netz", version: 1, active: true, createdAt: 0)
        XCTAssertFalse(ContactRequests.offer(group: netGroup, member: member, contact: nil, mine: false))
    }

    func testGroupTitleNeedsKnownGroupAndNamedMember() {
        let id = UUID().uuidString.lowercased()
        let group = GroupInfo(id: id, name: "Familie", version: 1, active: true, createdAt: 0)
        let sender = String(repeating: "cd", count: 32)
        let members = [GroupMemberInfo(key: sender, name: "Anna")]
        XCTAssertEqual(ContactRequests.groupTitle(viaGroup: id, group: group, members: members, sender: sender), "Familie")
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: nil, group: group, members: members, sender: sender))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: id, group: nil, members: members, sender: sender))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: UUID().uuidString.lowercased(), group: group, members: members, sender: sender))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: id, group: group, members: [], sender: sender))
        XCTAssertNil(ContactRequests.groupTitle(viaGroup: id, group: group, members: [GroupMemberInfo(key: sender, name: "", anonymous: true)], sender: sender))
    }

    // ---------------------------------------------------------------- Über zwei Kerne

    func testContactRequestFromGroupShowsGroupAtRecipient() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob"), carol = try await SocialPeer.make("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let id = try await alice.core.createGroup(name: "Familie", members: [bob.key, carol.key])
        try await SocialNet.settle([alice, bob, carol])

        // Bob kennt Carol nur aus der Gruppe: Anfrage angeboten, danach nicht mehr (gespeichert).
        let offered = await bob.core.offersContactRequest(carol.key, in: id)
        XCTAssertTrue(offered)
        let offeredSelf = await bob.core.offersContactRequest(bob.key, in: id)
        XCTAssertFalse(offeredSelf)
        let sent = try await bob.core.sendContactRequest(carol.key, in: id)
        XCTAssertTrue(sent)
        let again = await bob.core.offersContactRequest(carol.key, in: id)
        XCTAssertFalse(again)
        XCTAssertEqual(bob.core.store.contact(carol.key)?.saved, true)

        try await SocialNet.deliver(bob, carol)
        let intro = carol.core.store.messages(chat: bob.key).first { $0.kind == .system }
        XCTAssertEqual(intro.flatMap { ContactRequests.origin($0.text) }, .group("Familie"))
    }

    func testIntroFromStrangerWithoutGroupStaysPlainAndQrScanVerifies() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        let card = ContactCard(key: bob.key, name: "Bob")
        try await alice.core.addContact(card, verified: true)
        XCTAssertEqual(alice.core.store.contact(bob.key)?.verified, true)
        try await SocialNet.deliver(alice, bob)
        let intro = bob.core.store.messages(chat: alice.key).first { $0.kind == .system }
        XCTAssertEqual(intro?.text, "intro")
        // Link statt Kamera: nicht verifiziert.
        let carol = try await SocialPeer.make("Carol")
        try await carol.core.addContact(ContactCard(key: alice.key, name: "Alice"))
        XCTAssertEqual(carol.core.store.contact(alice.key)?.verified, false)
    }

    // ---------------------------------------------------------------- Fotos in Benachrichtigungen

    private func jpeg(width: Int, height: Int, orientation: Int = 1, alpha: Bool = false) throws -> Data {
        let space = CGColorSpaceCreateDeviceRGB()
        let info = alpha ? CGImageAlphaInfo.premultipliedLast.rawValue : CGImageAlphaInfo.noneSkipLast.rawValue
        let ctx = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: info))
        ctx.setFillColor(CGColor(red: 1, green: 0, blue: 0, alpha: alpha ? 0.5 : 1))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let image = try XCTUnwrap(ctx.makeImage())
        let out = NSMutableData()
        let type = (alpha ? UTType.png : UTType.jpeg).identifier as CFString
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out as CFMutableData, type, 1, nil))
        CGImageDestinationAddImage(dest, image, [kCGImagePropertyOrientation: orientation] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }

    private func size(_ url: URL) throws -> (Int, Int) {
        let src = try XCTUnwrap(CGImageSourceCreateWithURL(url as CFURL, nil))
        let props = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any])
        return (props[kCGImagePropertyPixelWidth] as? Int ?? 0, props[kCGImagePropertyPixelHeight] as? Int ?? 0)
    }

    func testNotificationImageIsDownscaledRotatedAndPngWithAlpha() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("notify-test-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        // 3000×1500, EXIF „90° gedreht“ (6): hochkant, lange Seite 1080.
        let big = try XCTUnwrap(NotificationImages.prepare(.data(try jpeg(width: 3000, height: 1500, orientation: 6)), messageId: "m/1?", directory: dir))
        XCTAssertEqual(big.pathExtension, "jpg")
        XCTAssertTrue(big.lastPathComponent.hasPrefix("m1_"))
        let (w, h) = try size(big)
        XCTAssertEqual(h, 1080)
        XCTAssertEqual(w, 540)
        // Kleines Bild bleibt so groß; mit Transparenz als PNG.
        let small = try XCTUnwrap(NotificationImages.prepare(.data(try jpeg(width: 200, height: 100, alpha: true)), messageId: "m2", directory: dir))
        XCTAssertEqual(small.pathExtension, "png")
        let (sw, sh) = try size(small)
        XCTAssertEqual(sw, 200)
        XCTAssertEqual(sh, 100)
        XCTAssertNil(NotificationImages.prepare(.data(Data("kein Bild".utf8)), messageId: "m3", directory: dir))
        // Je Benachrichtigung eine eigene Datei.
        let again = try XCTUnwrap(NotificationImages.prepare(.data(try jpeg(width: 10, height: 10)), messageId: "m2", directory: dir))
        XCTAssertNotEqual(again, small)
    }

    func testNotificationImageOnlyForReceivedPhotos() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        await SocialPeer.befriend([alice, bob])
        var draft = OutgoingMessage(text: "Schau")
        draft.image = try jpeg(width: 64, height: 48)
        draft.imageWidth = 64
        draft.imageHeight = 48
        let id = try await alice.core.send(draft, to: bob.key)
        try await SocialNet.deliver(alice, bob)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("notify-test-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let received = await bob.core.notificationImage(chat: alice.key, messageId: id, directory: dir)
        XCTAssertNotNil(received)
        // Eigene Nachricht und Text ohne Bild: keins.
        let own = await alice.core.notificationImage(chat: bob.key, messageId: id, directory: dir)
        XCTAssertNil(own)
        let textId = try await alice.core.send(OutgoingMessage(text: "Hallo"), to: bob.key)
        try await SocialNet.deliver(alice, bob)
        let text = await bob.core.notificationImage(chat: alice.key, messageId: textId, directory: dir)
        XCTAssertNil(text)
    }
}
