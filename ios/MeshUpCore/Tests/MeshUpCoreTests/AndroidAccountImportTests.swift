import Foundation
import XCTest
@testable import MeshUpCore

/// Was Backup und Umzug der App über Chats und Kontakte hinaus mitbringen: anonyme Gruppen, Communitys, verbundene Netze, Status,
/// Geplantes, Zustellung, Notrufe und Hintergründe (Devices/Room/AndroidNetworks.swift, AndroidAccountExtras.swift).
final class AndroidAccountImportTests: XCTestCase {
    private var fixtures = [AndroidBackupFixture]()
    private let now = Store.now()

    override func tearDown() {
        for f in fixtures { f.remove() }
        fixtures = []
        super.tearDown()
    }

    private func fixture() throws -> AndroidBackupFixture {
        let f = try AndroidBackupFixture()
        fixtures.append(f)
        return f
    }

    private func groupId() -> String { UUID().uuidString.lowercased() }

    private func deviceList(_ account: KeyPair, devices: [KeyPair]) throws -> SignedDeviceList {
        let body = DeviceListBody(account: account.publicKey, version: 2, issuedAt: now, devices: [
            .init(key: account.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
        ] + (try devices.map { d in
            .init(key: d.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: d, account: account.publicKey))
        })).encode()
        return SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: account))
    }

    // ---------------------------------------------------------------- Anonyme Gruppen

    func testAnonymousGroups() async throws {
        let f = try fixture()
        let tablet = KeyPair.generate(), pseudonym = KeyPair.generate(), lost = KeyPair.generate(), wrong = KeyPair.generate()
        let mia = KeyPair.generate().publicKey.hex
        let list = try deviceList(f.account, devices: [tablet])
        try f.insert("device_lists", ["accountKey": .text(f.me), "version": .int(2), "issuedAt": .int(now), "body": .blob(list.body), "signature": .blob(list.sig), "verifiedAt": .int(now)])
        let good = groupId(), keyless = groupId()
        for (g, me) in [(good, pseudonym), (keyless, lost)] {
            try f.insert("conversations", ["id": .text(g), "type": .int(1), "title": .text("Lesekreis"), "active": .int(1), "groupVersion": .int(4), "selfKey": .text(me.publicKey.hex)])
            try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(me.publicKey.hex), "name": .text("Stiller Fuchs"), "anonymous": .int(1)])
            try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(mia), "name": .text("Mia"), "admin": .int(1)])
            // Der Umschlag des Android-Keystores ist hier wertlos.
            try f.insert("identities", ["key": .text(me.publicKey.hex), "sealedPrivateKey": .blob(Data(repeating: 9, count: 60)), "name": .text("Stiller Fuchs"), "groupId": .text(g), "createdAt": .int(7)])
            try f.message("e-" + g, in: g, from: nil, text: "von mir", ["senderKey": .text(me.publicKey.hex)])
            try f.message("f-" + g, in: g, from: mia, text: "von Mia", ["read": .int(0)])
        }
        let deliveryTablet = KeyPair.generate().publicKey.hex, deliveryPhone = KeyPair.generate().publicKey.hex
        for (delivery, device) in [(deliveryTablet, tablet.publicKey.hex), (deliveryPhone, f.me)] {
            try f.insert("pseudonym_devices", ["pseudonym": .text(pseudonym.publicKey.hex), "deliveryKey": .text(delivery), "deviceKey": .text(device), "addedAt": .int(3)])
        }
        f.pseudonyms = [(pseudonym.publicKey.hex, pseudonym.privateKey.hex), (lost.publicKey.hex, wrong.privateKey.hex)]

        for (_, t) in try await f.bothWays() {
            let store = t.store
            let p = try XCTUnwrap(store.pseudonym(pseudonym.publicKey.hex))
            XCTAssertEqual([p.name, p.groupId], ["Stiller Fuchs", good])
            XCTAssertEqual(PseudonymSeal.open(p.sealed, publicKey: pseudonym.publicKey, identity: f.account)?.privateKey, pseudonym.privateKey)
            XCTAssertEqual(store.group(good)?.selfKey, p.key)
            XCTAssertEqual(store.group(good)?.active, true)
            XCTAssertEqual(store.message("e-" + good, chat: good)?.outgoing, true)
            XCTAssertEqual(store.message("f-" + good, chat: good)?.sender, mia)
            XCTAssertEqual(store.pseudonymDevices(p.key).map(\.delivery), [deliveryTablet], "den Zustellschlüssel des alten Handys behält es selbst")
            // Ohne passenden Schlüssel bleibt der Verlauf, aber niemand spricht mehr für dieses Mitglied.
            XCTAssertNil(store.pseudonym(lost.publicKey.hex))
            XCTAssertEqual(store.group(keyless)?.active, false)
            XCTAssertEqual(store.messages(chat: keyless, now: 0).count, 2)

            // Private Schlüssel stehen nirgends im Klartext auf der Platte.
            try store.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
            for url in try XCTUnwrap(FileManager.default.enumerator(at: t.dir, includingPropertiesForKeys: nil)?.allObjects as? [URL]) {
                guard let data = try? Data(contentsOf: url) else { continue }
                for key in [pseudonym.privateKey, wrong.privateKey, f.account.privateKey] {
                    XCTAssertNil(data.range(of: key), url.lastPathComponent)
                    XCTAssertNil(data.range(of: Data(key.hex.utf8)), url.lastPathComponent)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Communitys

    func testCommunities() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        let id = groupId(), announcements = groupId(), linked = groupId(), other = groupId()
        let avatar = Data("Bild der Community".utf8), thumb = Data("kleines Bild".utf8)
        f.files = [("avatars/c.jpg", avatar), ("avatars/g.jpg", thumb)]
        try f.insert("conversations", ["id": .text(id), "type": .int(4), "title": .text("Hausgemeinschaft"), "description": .text("Alle Etagen"), "active": .int(1),
                                       "groupVersion": .int(9), "createdAt": .int(5), "avatarPath": AndroidBackupFixture.path("avatars/c.jpg"), "avatarHash": .text("aabb")])
        try f.insert("group_members", ["groupId": .text(id), "memberKey": .text(f.me), "name": .text("Anna"), "admin": .int(1)])
        try f.insert("community_groups", ["communityId": .text(id), "groupId": .text(announcements), "name": .text("Ankündigungen"), "admins": .text(f.me), "members": .int(12),
                                          "announcement": .int(1), "position": .int(0)])
        try f.insert("community_groups", ["communityId": .text(id), "groupId": .text(linked), "name": .text("Garten"), "admins": .text("\(f.me),\(bea)"), "members": .int(3),
                                          "announcement": .int(0), "position": .int(1), "avatarHash": .text("cc"), "avatarPath": AndroidBackupFixture.path("avatars/g.jpg")])
        var trust = GroupTrust(founder: f.account.publicKey, nonce: Data(repeating: 1, count: 16), lists: [try deviceList(f.account, devices: [])], lastBy: f.me)
        trust.adminState = Data("signierter Stand".utf8)
        try f.insert("group_trust", ["groupId": .text(id), "data": .blob(RoomExport.androidGroupTrust(trust, community: true)), "updatedAt": .int(1)])
        for (g, announce) in [(announcements, Int64(1)), (linked, 0)] {
            try f.insert("conversations", ["id": .text(g), "type": .int(1), "title": .text(announce == 1 ? "Ankündigungen" : "Garten"), "active": .int(1), "groupVersion": .int(2),
                                           "parentId": .text(id), "announce": .int(announce)])
            try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(f.me), "name": .text("Anna"), "admin": .int(1)])
            try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(bea), "name": .text("Bea"), "moderator": .int(1)])
        }
        try f.message("a1", in: announcements, from: nil, text: "Willkommen")
        try f.insert("community_invites", ["id": .text("i1"), "communityId": .text(other), "outgoing": .int(0), "peerKey": .text(bea), "peerName": .text("Bea"), "name": .text("Chor"),
                                           "members": .int(4), "announcement": .text(groupId()), "secret": .text("5e"), "state": .int(0), "sentAt": .int(1), "until": .int(now + 1), "updatedAt": .int(2)])
        // Aufgelöst und aus der Liste genommen: bleibt als Grabstein.
        let gone = groupId()
        try f.insert("conversations", ["id": .text(gone), "type": .int(4), "title": .text("Alt"), "active": .int(0), "archived": .int(1), "groupVersion": .int(3)])

        for (_, t) in try await f.bothWays() {
            let store = t.store
            let c = try XCTUnwrap(store.community(id))
            XCTAssertEqual([c.name, c.description], ["Hausgemeinschaft", "Alle Etagen"])
            XCTAssertEqual(c.version, 9)
            XCTAssertEqual(c.admins.map(\.key), [f.me])
            XCTAssertEqual(c.announcement, announcements)
            XCTAssertEqual(c.linked.map(\.groupId), [linked])
            XCTAssertEqual(c.linked.first?.admins, [f.me, bea])
            XCTAssertEqual(store.communityAvatar(id), avatar)
            XCTAssertEqual(store.communityGroupThumb(id, linked), thumb)
            XCTAssertEqual(store.communityTrust(id), trust, "damit nimmt dieses Gerät weitere Stände an und kann selbst einen ausstellen")
            XCTAssertEqual(store.group(announcements)?.communityId, id)
            XCTAssertEqual(store.group(announcements)?.announce, true)
            XCTAssertEqual(store.groupMembers(linked).first { $0.key == bea }?.moderator, true)
            XCTAssertEqual(store.message("a1", chat: announcements)?.text, "Willkommen")
            XCTAssertEqual(store.communityInvite("i1")?.name, "Chor")
            XCTAssertEqual(store.communityInvite("i1")?.secret, "5e")
            XCTAssertEqual(store.community(gone)?.dissolved, true)
            XCTAssertEqual(store.community(gone)?.archived, true)
        }
    }

    // ---------------------------------------------------------------- Verbundene Netze

    private struct Net {
        let bridge = KeyPair.generate().publicKey.hex
        var direct: String { NetIds.chat(bridge, "!d1:\(NetIds.server)") }
        var group: String { NetIds.chat(bridge, "!g1:\(NetIds.server)") }
        var space: String { NetIds.chat(bridge, "!s1:\(NetIds.server)") }
        var status: String { NetIds.chat(bridge, "!st:\(NetIds.server)") }
        var kim: String { NetIds.ghost(bridge, "whatsapp", "@whatsapp_4917:\(NetIds.server)") }
        var lee: String { NetIds.ghost(bridge, "whatsapp", "@whatsapp_4918:\(NetIds.server)") }
    }

    private func network(_ f: AndroidBackupFixture) throws -> Net {
        let n = Net()
        try f.insert("contacts", ["key": .text(n.bridge), "name": .text("Meine Bridge"), "saved": .int(1), "createdAt": .int(1), "blocked": .int(0)])
        try f.insert("bridges", ["key": .text(n.bridge), "name": .text("Meine Bridge"), "addresses": .text("wss://bridge.example/ws"), "remoteOwner": .text("@a_1:\(NetIds.server)"),
                                 "pairedAt": .int(100), "version": .text("1.2"), "upstream": .text(#"{"whatsapp":"2.3000"}"#), "features": .text(#"["calls","stories"]"#),
                                 "networks": .text(#"[{"id":"whatsapp","displayName":"WhatsApp","loginFlows":[{"id":"qr","name":"QR-Code"}]}]"#), "connected": .int(1), "createdAt": .int(90)])
        try f.insert("net_logins", ["bridgeKey": .text(n.bridge), "loginId": .text("l1"), "network": .text("whatsapp"), "remoteName": .text("Anna"), "state": .text("CONNECTED"), "updatedAt": .int(3)])
        for (id, remote, name) in [(n.kim, "@whatsapp_4917:\(NetIds.server)", "Kim"), (n.lee, "@whatsapp_4918:\(NetIds.server)", "Lee")] {
            try f.insert("ext_contacts", ["id": .text(id), "bridgeKey": .text(n.bridge), "network": .text("whatsapp"), "remoteUserId": .text(remote), "name": .text(name),
                                          "identifiers": .text(#"["tel:+4917"]"#), "avatar": .text("mxc://x/\(name)"),
                                          "aboutAt": .int(name == "Kim" ? 77 : 0), "business": name == "Kim" ? .text("Kims Blumen") : .null, "avatarPath": name == "Kim" ? AndroidBackupFixture.path("avatars/kim.jpg") : .null])
        }
        let base: [String: SQLiteDatabase.Value] = ["network": .text("whatsapp"), "bridgeKey": .text(n.bridge), "netLogin": .text("l1"), "active": .int(1)]
        try f.insert("conversations", base.merging(["id": .text(n.direct), "type": .int(3), "peerKey": .text(n.kim), "remoteChatId": .text("!d1:\(NetIds.server)"), "netKind": .text("dm"), "pinned": .int(1)]) { $1 })
        try f.insert("conversations", base.merging(["id": .text(n.group), "type": .int(3), "title": .text("Kegeln"), "remoteChatId": .text("!g1:\(NetIds.server)"), "netKind": .text("group"),
                                                    "parentId": .text(n.space), "netTopic": .text("Donnerstags"), "netMemberCount": .int(3), "netSelfAdmin": .int(1), "muted": .int(1), "netReadOnly": .int(0)]) { $1 })
        try f.insert("conversations", base.merging(["id": .text(n.space), "type": .int(3), "title": .text("Verein"), "remoteChatId": .text("!s1:\(NetIds.server)"), "netKind": .text("space")]) { $1 })
        for (key, name, admin, moderator) in [(f.me, "Anna", Int64(1), Int64(0)), (n.kim, "Kim", 1, 1), (n.lee, "Lee", 0, 0)] {
            try f.insert("group_members", ["groupId": .text(n.group), "memberKey": .text(key), "name": .text(name), "admin": .int(admin), "moderator": .int(moderator), "joinedAt": .int(50)])
        }
        f.files.append(("avatars/kim.jpg", Data("Kim".utf8)))
        return n
    }

    func testNetworks() async throws {
        let f = try fixture()
        let n = try network(f)
        let emoji = String(repeating: "ab", count: 32) + ".png"
        f.files += [("emoji/" + emoji, Data("PNG".utf8)), ("emoji/fremd.txt", Data("x".utf8)), ("media/n.jpg", Data("Foto".utf8))]
        try f.message("$d1:x", in: n.direct, from: n.kim, text: "Hallo aus dem Netz")
        // Eigene: bestätigt (ID = Ereignis, netTxn = eigene Kennung) und noch unterwegs (ID = Kennung).
        try f.message("$d2:x", in: n.direct, from: nil, text: "bestätigt", ["netTxn": .text("txn-1"), "replyToId": .text("$d1:x"), "status": .int(2)])
        try f.message("txn-2", in: n.direct, from: nil, text: "wartet", ["netTxn": .text("txn-2"), "status": .int(0)])
        try f.message("txn-3", in: n.direct, from: nil, text: "ging nicht", ["netTxn": .text("txn-3"), "status": .int(4), "netError": .text("send_failed")])
        try f.message("$g1:x", in: n.group, from: n.lee, text: "Wer kommt? kegel", ["emojis": .text("[{\"start\":11,\"length\":5,\"name\":\"kegel\",\"file\":\"\(emoji)\",\"w\":32,\"h\":32}]")])
        try f.message("$g2:x", in: n.group, from: n.kim, kind: 1, text: "Bahn", ["mediaPath": AndroidBackupFixture.path("media/n.jpg"), "mediaWidth": .int(8), "mediaHeight": .int(6), "read": .int(0)])
        try f.message("$g3:x", in: n.group, from: n.kim, text: "gelöscht", ["deleted": .int(1)])
        for (who, e, image) in [(n.kim, "👍", nil), (n.lee, ":kegel:", emoji)] as [(String, String, String?)] {
            try f.insert("reactions", ["messageId": .text("$g1:x"), "reactorKey": .text(who), "emoji": .text(e), "at": .int(5), "emojiImage": image.map { .text($0) } ?? .null])
        }
        try f.insert("net_read_marks", ["conversationId": .text(n.group), "readerKey": .text(n.lee), "messageId": .text("$g1:x"), "messageTime": .int(4), "readAt": .int(6)])
        try f.insert("community_invites", ["id": .text(NetIds.chat(n.bridge, "!s2:\(NetIds.server)")), "outgoing": .int(0), "peerKey": .text(n.lee), "peerName": .text("Lee"), "name": .text("Zweiter Verein"),
                                           "members": .int(20), "network": .text("whatsapp"), "bridgeKey": .text(n.bridge), "remoteChatId": .text("!s2:\(NetIds.server)"), "state": .int(0), "sentAt": .int(1)])
        // Angefangene Kopplung und Chats einer Bridge, die es nicht mehr gibt: nichts davon.
        let half = KeyPair.generate().publicKey.hex
        try f.insert("bridges", ["key": .text(half), "name": .text("halb"), "pairedAt": .int(0)])
        try f.insert("conversations", ["id": .text(NetIds.chat(half, "a")), "type": .int(3), "network": .text("signal"), "bridgeKey": .text(half), "remoteChatId": .text("!a"), "netKind": .text("dm")])
        try f.message("$h:x", in: NetIds.chat(half, "a"), from: NetIds.ghost(half, "signal", "@signal_1"), text: "weg")

        for (_, t) in try await f.bothWays() {
            let store = t.store
            let b = try XCTUnwrap(store.netBridge(n.bridge))
            XCTAssertEqual(store.netBridges().count, 1)
            XCTAssertEqual(b.pairedAt, 100)
            XCTAssertEqual(b.addresses, ["wss://bridge.example/ws"])
            XCTAssertEqual(b.networks.first?.displayName, "WhatsApp")
            XCTAssertEqual(b.networks.first?.loginFlows.map(\.id), ["qr"])
            XCTAssertEqual(b.features, ["calls", "stories"])
            XCTAssertEqual(b.upstream.map(\.value), ["2.3000"])
            let contact = try XCTUnwrap(store.contact(n.bridge))
            XCTAssertTrue(contact.saved && contact.verified, "nur ihr gespeicherter Kontakt darf hier als Bridge sprechen")
            XCTAssertEqual(store.netLogins(n.bridge).map(\.login), ["l1"])
            XCTAssertEqual(store.netGhost(n.kim)?.name, "Kim")
            XCTAssertEqual(store.netGhost(n.kim)?.business, "Kims Blumen")
            XCTAssertEqual(store.netGhost(n.kim)?.aboutAt, 77)
            XCTAssertNil(store.netGhost(n.lee)?.business)
            XCTAssertNil(store.netGhost(n.lee)?.aboutAt)
            XCTAssertEqual(store.avatar(of: n.kim), Data("Kim".utf8))
            XCTAssertEqual(store.netGhost(n.kim)?.avatar, "mxc://x/Kim")
            XCTAssertNil(store.netGhost(n.lee)?.avatar, "ohne Bild hier holt es der nächste Stand der Bridge")

            let direct = try XCTUnwrap(store.netChat(n.direct)), group = try XCTUnwrap(store.netChat(n.group))
            XCTAssertEqual(direct.title, "Kim")
            XCTAssertEqual(direct.peer, n.kim)
            XCTAssertEqual(direct.remoteId, "!d1:\(NetIds.server)")
            XCTAssertEqual(direct.login, "l1")
            XCTAssertTrue(store.chatSettings(n.direct).pinned)
            XCTAssertEqual([group.title, group.topic, group.parent], ["Kegeln", "Donnerstags", n.space])
            XCTAssertEqual(group.members.map(\.key), [f.me, n.kim, n.lee])
            XCTAssertEqual(group.members.map(\.role), ["admin", "moderator", nil])
            XCTAssertTrue(group.selfAdmin)
            XCTAssertEqual(group.readOnly, false)
            XCTAssertGreaterThan(store.chatSettings(n.group).mutedUntil, now)
            XCTAssertEqual(store.netMemberJoins(chat: n.group)[n.lee], 50)
            XCTAssertNotNil(store.netChat(n.space))
            XCTAssertEqual(store.netReadMarks(chat: n.group).map(\.messageId), ["$g1:x"])
            XCTAssertEqual(store.netSpaceInvites().map(\.name), ["Zweiter Verein"])
            XCTAssertNil(store.netChat(NetIds.chat(half, "a")))

            XCTAssertNil(store.message("$d1:x", chat: n.direct)?.sender)
            XCTAssertEqual(store.netEventId(chat: n.direct, id: "$d2:x"), "$d2:x")
            XCTAssertEqual(store.netRef(chat: n.direct, id: "$d2:x")?.txn, "txn-1")
            XCTAssertEqual(store.message("$d2:x", chat: n.direct)?.replyTo, "$d1:x")
            XCTAssertNil(store.netEventId(chat: n.direct, id: "txn-2"), "noch nicht bestätigt: Das Echo der Bridge findet sie über ihre Kennung")
            XCTAssertEqual(store.message("txn-2", chat: n.direct)?.status, .pending)
            XCTAssertEqual(store.message("txn-3", chat: n.direct)?.status, .failed)
            XCTAssertEqual(store.netRef(chat: n.direct, id: "txn-3")?.error, "send_failed")
            let g = try XCTUnwrap(store.message("$g1:x", chat: n.group))
            XCTAssertEqual(g.sender, n.lee)
            XCTAssertEqual(g.reactions[n.kim]?.emoji, "👍")
            XCTAssertEqual(g.reactions[n.lee]?.emoji, ":kegel:")
            XCTAssertEqual(g.reactionImages[":kegel:"], emoji)
            XCTAssertEqual(g.customEmojis.map(\.file), [emoji])
            XCTAssertEqual(try? Data(contentsOf: t.dir.appendingPathComponent("emoji/" + emoji)), Data("PNG".utf8))
            XCTAssertFalse(FileManager.default.fileExists(atPath: t.dir.appendingPathComponent("emoji/fremd.txt").path))
            XCTAssertEqual(store.message("$g2:x", chat: n.group)?.sender, n.kim)
            XCTAssertEqual(store.message("$g2:x", chat: n.group)?.read, false)
            XCTAssertEqual(store.image(chat: n.group, id: "$g2:x"), Data("Foto".utf8))
            XCTAssertEqual(store.message("$g3:x", chat: n.group)?.deleted, true)
            XCTAssertEqual(t.restored.messages, 7)
            XCTAssertEqual(t.restored.skipped, 0)
        }
    }

    // ---------------------------------------------------------------- Status

    func testStories() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        let n = try network(f)
        try f.insert("conversations", ["id": .text(n.status), "type": .int(3), "title": .text("Status"), "network": .text("whatsapp"), "bridgeKey": .text(n.bridge),
                                       "remoteChatId": .text("!st:\(NetIds.server)"), "netKind": .text("status"), "active": .int(1)])
        let soon = now + 3_600_000
        func story(_ id: String, _ author: String, kind: Int64, _ extra: [String: SQLiteDatabase.Value]) throws {
            try f.insert("stories", ["id": .text(id), "authorKey": .text(author), "kind": .int(kind), "createdAt": .int(now - 1000), "sentAt": .int(now - 1001), "expiresAt": .int(soon),
                                     "textScale": .text("1.5"), "viewed": .int(0)].merging(extra) { $1 })
        }
        f.files += [("media/s.jpg", Data("Statusfoto".utf8))]
        let video = Data(repeating: 6, count: 16).hex
        try f.insert("files", ["fileId": .text(video), "name": .text("status.mp4"), "mime": .text("video/mp4"), "size": .int(70_000), "chunkSize": .int(65_536), "chunkCount": .int(2),
                               "key": .blob(Data(repeating: 1, count: 32)), "hashes": .blob(Data(repeating: 2, count: 64)), "have": .blob(Data([0])), "complete": .int(0)])
        let kinds = (image: Int64(StoryKind.image), video: Int64(StoryKind.video), text: Int64(StoryKind.text))
        try story("s-eigen", f.me, kind: kinds.text, ["text": .text("Moin"), "background": .int(-16_776_961), "font": .int(1)])
        try f.insert("story_views", ["storyId": .text("s-eigen"), "viewerKey": .text(bea), "viewedAt": .int(9), "liked": .int(1), "likedAt": .int(10)])
        try f.insert("story_net_links", ["storyId": .text("s-eigen"), "netChatId": .text(n.status), "txn": .text("t1"), "netEventId": .text("$e1")])
        try story("s-foto", bea, kind: kinds.image, ["mediaPath": AndroidBackupFixture.path("media/s.jpg"), "width": .int(4), "height": .int(5), "viewed": .int(1), "noSave": .int(1)])
        try story("s-ohne", bea, kind: kinds.image, ["mediaPath": AndroidBackupFixture.path("media/fehlt.jpg")])
        try story("s-video", bea, kind: kinds.video, ["fileId": .text(video), "durationMs": .int(3000)])
        try story("s-alt", bea, kind: kinds.text, ["text": .text("abgelaufen"), "expiresAt": .int(now - 1)])
        try story("s-netz", n.kim, kind: kinds.text, ["text": .text("aus dem Netz"), "network": .text("whatsapp"), "netChatId": .text(n.status), "netEventId": .text("$s1")])

        for (_, t) in try await f.bothWays() {
            let store = t.store
            XCTAssertEqual(Set(store.stories().map(\.id)), ["s-eigen", "s-foto", "s-video", "s-netz"])
            let own = try XCTUnwrap(store.story("s-eigen"))
            XCTAssertEqual(own.text, "Moin")
            XCTAssertEqual(own.background, -16_776_961)
            XCTAssertEqual(own.textScale, 1.5)
            XCTAssertEqual(own.expiresAt, soon)
            XCTAssertEqual(store.storyViewers("s-eigen").map(\.viewer), [bea])
            XCTAssertEqual(store.storyViewers("s-eigen").first?.liked, true)
            XCTAssertEqual(store.netStorySends(story: "s-eigen").map(\.eventId), ["$e1"])
            XCTAssertEqual(store.story("s-foto")?.viewed, true)
            XCTAssertEqual(store.story("s-foto")?.noSave, true)
            XCTAssertEqual(store.storyImage("s-foto"), Data("Statusfoto".utf8))
            XCTAssertNotNil(store.story("s-video")?.file)
            XCTAssertEqual(store.file(video)?.wanted, false, "lädt erst beim Ansehen")
            XCTAssertEqual(store.story("s-netz")?.viewed, false)
            XCTAssertEqual(store.netStory("s-netz")?.eventId, "$s1")
        }
    }

    // ---------------------------------------------------------------- Geplantes

    private func scheduled(_ f: AndroidBackupFixture, _ peer: String) throws {
        let later = now + 86_400_000
        try f.insert("scheduled_messages", ["id": .text("spaeter"), "conversationId": .text(peer), "text": .text("Alles Gute @Bea"), "sendAt": .int(later), "createdAt": .int(4), "replyToId": .text("m1"),
                                            "mentions": .text("[{\"id\":\"\(peer)\",\"start\":11,\"length\":4}]")])
        try f.insert("scheduled_messages", ["id": .text("faellig"), "conversationId": .text(peer), "text": .text("schon vorbei"), "sendAt": .int(now - 5000), "createdAt": .int(3)])
        let parts = #"[{"file":"0.jpg","kind":"image","mime":"image/jpeg","size":3,"caption":"Eins"},{"file":"1.mp4","kind":"video","size":5,"clipStartMs":500,"clipEndMs":2500},{"file":"2.pdf","kind":"file","name":"Plan.pdf","mime":"application/pdf","size":3},{"file":"fehlt.jpg","kind":"image"},{"file":"../boese","kind":"file"}]"#
        try f.insert("scheduled_messages", ["id": .text("medien"), "conversationId": .text(peer), "text": .text(""), "sendAt": .int(later), "createdAt": .int(5),
                                            "media": .text("{\"parts\":\(parts),\"quality\":\"HIGH\",\"viewOnce\":false,\"attempts\":0}")])
        try f.insert("scheduled_messages", ["id": .text("leer"), "conversationId": .text(peer), "text": .text(""), "sendAt": .int(later), "createdAt": .int(6),
                                            "media": .text(#"{"parts":[{"file":"weg.jpg","kind":"image"}]}"#)])
        f.files += [("scheduled/medien/0.jpg", Data("eins".utf8)), ("scheduled/medien/1.mp4", Data("video".utf8)), ("scheduled/medien/2.pdf", Data("pdf".utf8)),
                    ("scheduled/feed1/0.jpg", Data("feed".utf8))]
        try f.insert("feed_scheduled", ["id": .text("feed1"), "sendAt": .int(later), "createdAt": .int(1), "text": .text("Morgen"), "attempts": .int(0),
                                        "content": .text(#"{"images":["0.jpg"],"pollOptions":[],"mentions":null}"#)])
        try f.insert("feed_scheduled", ["id": .text("feed2"), "sendAt": .int(now - 5000), "createdAt": .int(1), "text": .text("Gestern"), "attempts": .int(0), "content": .null])
        f.files.append(("feed-scheduled", Data("\(String(repeating: "c", count: 32))\t\(later)\t\(Data("Alter Eintrag".utf8).base64EncodedString())\nkaputt\n".utf8)))
    }

    /// Aus einem Backup geht nichts von selbst hinaus, was das alte Handy schon gesendet hat; beim Umzug geht es normal weiter.
    func testScheduled() async throws {
        for moved in [false, true] {
            let f = try fixture()
            let bea = try f.contact("Bea")
            try f.direct(bea)
            try f.message("m1", in: bea, from: bea, text: "Hallo")
            try scheduled(f, bea)
            let t = try await f.restore(moved: moved)
            let store = t.store
            XCTAssertEqual(Set(store.scheduled().map(\.id)), ["spaeter", "faellig", "medien"])
            let later = try XCTUnwrap(store.scheduledMessage("spaeter")), due = try XCTUnwrap(store.scheduledMessage("faellig")), media = try XCTUnwrap(store.scheduledMessage("medien"))
            XCTAssertEqual(later.replyTo, "m1")
            XCTAssertEqual(later.mentions.count, 1)
            XCTAssertFalse(later.held)
            XCTAssertEqual(due.held, !moved)
            XCTAssertEqual(media.media?.quality, "high")
            XCTAssertEqual(media.media?.parts.map(\.file), ["0.jpg", "1.mp4", "2.pdf"])
            XCTAssertEqual(media.media?.parts.map(\.raw), [true, true, false])
            XCTAssertEqual(media.media?.parts[1].clip?.endMs, 2500)
            XCTAssertEqual(try? Data(contentsOf: t.dir.appendingPathComponent("scheduled/medien/2.pdf")), Data("pdf".utf8))
            XCTAssertEqual(Set(store.feedScheduled().map(\.text)), ["Morgen", "Gestern", "Alter Eintrag"])
            XCTAssertEqual(store.feedScheduled("feed1")?.content.images, ["0.jpg"])
            XCTAssertEqual(store.feedScheduled("feed1")?.content.raw, true)
            XCTAssertEqual(try? Data(contentsOf: t.dir.appendingPathComponent("feed-scheduled/feed1/0.jpg")), Data("feed".utf8))
            XCTAssertEqual(store.feedScheduled("feed2").map(FeedSchedule.failed), !moved)

            // Nach dem Start: Das Überfällige aus dem Backup bleibt liegen, das vom Umzug geht.
            let core = try f.core(t)
            await core.sendDueScheduledMessages()
            XCTAssertEqual(store.scheduledMessage("faellig") != nil, !moved)
            XCTAssertEqual(store.messages(chat: bea).filter { $0.text == "schon vorbei" }.count, moved ? 1 : 0)
        }
    }

    /// Originale wandelt die Oberfläche um; misslingt es zweimal, bleibt der Eintrag stehen, statt bei jedem Start zu scheitern.
    func testRawMediaIsPreparedBeforeSending() async throws {
        struct Preparer: RawMediaPreparing {
            var fails = false
            func message(_ url: URL, part: ScheduledMedia.Part, quality: String, viewOnce: Bool, anonymous: Bool) async throws -> AlbumItem {
                if fails { throw CocoaError(.fileReadCorruptFile) }
                if part.kind == ScheduledMedia.image { return .photo(jpeg: Data("klein".utf8), width: 3, height: 2, caption: "") }
                let out = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
                try Data("fertig \(part.clip?.startMs ?? 0) \(quality)".utf8).write(to: out)
                return .file(FileDraft(url: out, name: "clip.mp4", mime: "video/mp4", thumbnail: Data("bild".utf8), width: 16, height: 9, durationMs: 2000))
            }
            func feedPhotos(_ urls: [URL], high: Bool) async throws -> (images: [(data: Data, width: Int, height: Int)], photos: [FileDraft]) {
                if fails { throw CocoaError(.fileReadCorruptFile) }
                return (urls.map { _ in (Data("feedklein".utf8), 7, 8) }, [])
            }
            func feedVideo(_ url: URL, gif: Bool, clip: (startMs: Int64, endMs: Int64)?) async throws -> FileDraft { throw CocoaError(.fileReadCorruptFile) }
        }
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try scheduled(f, bea)
        let file = try f.archive()

        let t = try await f.restore(file, moved: true)
        let core = try f.core(t)
        // Ohne Oberfläche geht vom Rohen nichts hinaus – und kein Versuch zählt.
        let nothing = await core.prepareRawScheduled("medien")
        XCTAssertFalse(nothing)
        XCTAssertEqual(t.store.scheduledMessage("medien")?.media?.attempts, 0)
        await core.setRawMediaPreparer(Preparer())
        await core.prepareRawMedia()
        for _ in 0..<100 where t.store.scheduledMessage("medien")?.media?.isRaw != false || t.store.feedScheduled("feed1")?.content.raw != false { try await Task.sleep(for: .milliseconds(20)) }
        let media = try XCTUnwrap(t.store.scheduledMessage("medien")?.media)
        XCTAssertFalse(media.isRaw)
        XCTAssertEqual(media.attempts, 0)
        XCTAssertEqual(media.parts.map(\.inline), [true, false, false])
        XCTAssertEqual(media.parts[0].caption, "Eins")
        XCTAssertEqual([media.parts[0].width, media.parts[0].height], [3, 2])
        XCTAssertNil(media.parts[1].clip)
        let dir = t.dir.appendingPathComponent("scheduled/medien")
        XCTAssertEqual(try? Data(contentsOf: dir.appendingPathComponent(media.parts[1].file)), Data("fertig 500 high".utf8))
        XCTAssertEqual(Set(try FileManager.default.contentsOfDirectory(atPath: dir.path)), Set(media.parts.map(\.file) + media.parts.compactMap(\.thumb)), "Originale sind weg")
        let feed = try XCTUnwrap(t.store.feedScheduled("feed1"))
        XCTAssertFalse(feed.content.raw)
        XCTAssertEqual(feed.attempts, 0)
        XCTAssertEqual([feed.content.imageWidths, feed.content.imageHeights], [[7], [8]])
        XCTAssertEqual(try? Data(contentsOf: t.dir.appendingPathComponent("feed-scheduled/feed1/" + feed.content.images[0])), Data("feedklein".utf8))

        let broken = try await f.restore(file, moved: true)
        let second = try f.core(broken)
        await second.setRawMediaPreparer(Preparer(fails: true))
        for _ in 0..<100 where (broken.store.scheduledMessage("medien")?.media?.attempts ?? 0) < 1 { try await Task.sleep(for: .milliseconds(20)) }
        _ = await second.prepareRawScheduled("medien")
        let failed = try XCTUnwrap(broken.store.scheduledMessage("medien")?.media)
        XCTAssertTrue(failed.isRaw && !failed.retryable)
        await second.prepareRawMedia()
        XCTAssertEqual(broken.store.scheduledMessage("medien")?.media?.attempts, failed.attempts, "Aufgegebenes wird nicht noch einmal angefasst")
        XCTAssertTrue(broken.store.messages(chat: bea).allSatisfy { !$0.hasImage && $0.media?.file == nil })
    }

    // ---------------------------------------------------------------- Zustellung

    /// Eigene Umschläge gehen Byte für Byte unter derselben ID weiter; Fremdes, Abgelaufenes und Unmögliches nicht.
    func testDelivery() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        let g = groupId()
        try f.insert("conversations", ["id": .text(g), "type": .int(1), "title": .text("WG"), "active": .int(1), "groupVersion": .int(1)])
        for key in [f.me, bea] { try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(key), "name": .text("x")]) }
        try f.message("m1", in: bea, from: nil, text: "unterwegs", ["status": .int(0)])
        try f.message("m2", in: g, from: nil, text: "an die WG", ["status": .int(0)])
        try f.message("m3", in: bea, from: nil, text: "ohne Umschlag", ["status": .int(0)])
        let later = now + 1_000_000
        func envelope(_ id: String, message: String?, own: Bool = true, expires: Int64, device: String? = nil) throws {
            try f.insert("envelopes", ["id": .text(id), "tag": .text("t"), "ackHash": .text("h"), "createdAt": .int(1), "expiresAt": .int(expires), "hops": .int(5), "size": .int(3), "data": .blob(Data(id.utf8)),
                                       "own": .bool(own), "messageId": message.map { .text($0) } ?? .null, "recipientKey": .text(bea), "deviceKey": device.map { .text($0) } ?? .null, "storedAt": .int(2),
                                       "transmitted": .int(1), "mailbox": .int(1)])
        }
        let device = KeyPair.generate().publicKey.hex
        try envelope("e1", message: "m1", expires: later)
        try envelope("e2", message: "m2", expires: later, device: device)
        try envelope("alt", message: "m3", expires: now - 1)
        try envelope("fremd", message: nil, own: false, expires: later)
        try f.insert("tombstones", ["id": .text("weg"), "ackSecret": .blob(Data([1, 2])), "createdAt": .int(1), "expiresAt": .int(later)])
        try f.insert("tombstones", ["id": .text("uralt"), "createdAt": .int(1), "expiresAt": .int(now - 1)])
        try f.insert("own_pending", ["messageId": .text("m9"), "kind": .int(1), "recipient": .text(bea), "at": .int(3), "createdAt": .int(4)])
        try f.insert("call_deletions", ["id": .text("anruf"), "at": .int(5)])

        for (_, t) in try await f.bothWays() {
            let store = t.store
            let e = try XCTUnwrap(store.envelope("e1"))
            XCTAssertEqual(e.data, Data("e1".utf8), "nichts wird neu verschlüsselt")
            XCTAssertEqual([e.messageId, e.recipient], ["m1", bea])
            XCTAssertEqual(e.expiresAt, later)
            XCTAssertEqual(store.envelope("e2")?.messageId, Messenger.groupEnvelopeTag(chat: g, messageId: "m2"))
            XCTAssertEqual(store.envelope("e2")?.recipient, device)
            XCTAssertNil(store.envelope("alt"))
            XCTAssertNil(store.envelope("fremd"))
            XCTAssertEqual(store.tombstone("weg")?.exists, true)
            XCTAssertEqual(store.tombstone("uralt")?.exists ?? false, false)
            XCTAssertEqual(store.message("m1", chat: bea)?.status, .pending)
            XCTAssertEqual(store.message("m2", chat: g)?.status, .pending)
            XCTAssertEqual(store.message("m3", chat: bea)?.status, .failed, "ohne Umschlag käme sie nie an")
            XCTAssertEqual(try store.db.query("SELECT message_id FROM own_pending").compactMap { $0.text("message_id") }, ["m9"])
            XCTAssertEqual(try store.db.query("SELECT id FROM call_deletions").compactMap { $0.text("id") }, ["anruf"])
        }
    }

    // ---------------------------------------------------------------- Notrufe, Feed, Hintergründe

    func testSosFeedStateAndWallpapers() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.insert("sos_alerts", ["id": .text("sos1"), "senderKey": .text(f.me), "own": .int(1), "startedAt": .int(now - 5000), "latitude": .text("52.5"), "longitude": .text("13.4"),
                                    "accuracy": .text("12.5"), "endedAt": .int(0), "recipients": .text(bea)])
        try f.insert("sos_responses", ["sosId": .text("sos1"), "responderKey": .text(bea), "name": .text("Bea"), "kind": .int(1), "at": .int(7)])
        try f.insert("sos_alerts", ["id": .text("sos2"), "senderKey": .text(bea), "name": .text("Bea"), "own": .int(0), "startedAt": .int(now - 5000), "endedAt": .int(0), "seenAt": .int(0)])
        f.files = [("feed-settings", Data("keepDays=\(FeedPrefs.keepChoices.last!)\nautoplayVideos=false\nunsinn\n".utf8)), ("feed-draft", Data("Angefangen".utf8)),
                   ("wallpaper/w.jpg", Data("alle".utf8)), ("wallpaper/chats/b.jpg", Data("bea".utf8))]
        f.preferences = ["sos_enabled": .bool(true), "sos_contacts": .strings([bea, String(repeating: "7", count: 64)]), "sos_relay": .bool(false), "chat_wallpaper": .string(AndroidBackupFixture.filesDir + "/wallpaper/w.jpg"), "chat_wallpaper_dim": .int(20), "chat_wallpaper_pattern": .bool(false)]
        let g = groupId()
        try f.insert("conversations", ["id": .text(g), "type": .int(1), "title": .text("WG"), "active": .int(1), "groupVersion": .int(1)])
        try f.insert("group_members", ["groupId": .text(g), "memberKey": .text(f.me), "name": .text("x")])
        try f.insert("chat_wallpapers", ["conversationId": .text(bea), "image": .text("b.jpg"), "pattern": .int(0), "dim": .int(40)])
        try f.insert("chat_wallpapers", ["conversationId": .text(g), "color": .int(Int64(Int32(bitPattern: 0xFF102030))), "pattern": .int(1), "dim": .int(0)])
        try f.insert("chat_wallpapers", ["conversationId": .text("weg"), "color": .int(1)])

        for (_, t) in try await f.bothWays() {
            let sos = await (try f.core(t)).sosSettings()
            XCTAssertTrue(sos.enabled && sos.receiveNearby && !sos.relay)
            XCTAssertEqual(sos.contacts, [bea], "wer kein Kontakt mehr ist, fällt weg")
            let own = try XCTUnwrap(t.store.sosRecord("sos1"))
            XCTAssertGreaterThan(own.endedAt, 0, "dieses iPhone sendet keinen Notruf weiter, den es nicht ausgelöst hat")
            XCTAssertEqual(own.latitude, 52.5)
            XCTAssertEqual(own.responses.map(\.key), [bea])
            let other = try XCTUnwrap(t.store.sosRecord("sos2"))
            XCTAssertEqual(other.endedAt, 0)
            XCTAssertGreaterThan(other.seenAt, 0, "kein Alarm aus dem Verlauf")
            XCTAssertEqual(t.store.setting("feed.keepDays"), String(FeedPrefs.keepChoices.last!))
            XCTAssertEqual(t.store.setting("feed.autoplay"), "0")
            XCTAssertNotEqual(t.store.setting("feed.hq"), "1")

            var seen = [String: (WallpaperHandover, Data?)]()
            WallpaperHandover.take(dataDirectory: t.dir) { seen[$0.chat ?? "alle"] = ($0, $1) }
            XCTAssertEqual(Set(seen.keys), ["alle", bea, g])
            XCTAssertEqual(seen["alle"]?.1, Data("alle".utf8))
            XCTAssertEqual(seen["alle"]?.0.dim, 20)
            XCTAssertEqual(seen["alle"]?.0.pattern, false)
            XCTAssertEqual(seen[bea]?.1, Data("bea".utf8))
            XCTAssertEqual(seen[g]?.0.color, 0xFF102030)
            XCTAssertFalse(FileManager.default.fileExists(atPath: t.dir.appendingPathComponent("wallpaper-import").path))
        }
    }

    /// Eigene Sicherung dieses iPhones: Auch hier hat das frühere Gerät Überfälliges längst gesendet.
    func testOverdueStaysPutAfterAnIosBackup() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.insert("scheduled_messages", ["id": .text("s1"), "conversationId": .text(bea), "text": .text("bald"), "sendAt": .int(now + 100_000), "createdAt": .int(3)])
        let first = try await f.restore()
        var out = Data()
        let recipient = try BackupFormat.recipient(for: AndroidBackupFixture.password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        _ = try await AccountBackup.write(messenger: try f.core(first), secrets: first.secrets, recipient: recipient, includeMedia: false) { out.append($0) }
        let opened = try AccountBackup.open(source: AndroidBackupFixture.source(out), password: AndroidBackupFixture.password)
        defer { opened.discard() }
        _ = try await AccountBackup.prepare(opened, now: now + 200_000)
        let store = try Store(path: opened.directory.appendingPathComponent("meshup.sqlite").path)
        XCTAssertEqual(store.scheduledMessage("s1")?.held, true)
    }
}
