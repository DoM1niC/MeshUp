import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Eigene Sticker (Chats/Messenger+Stickers.swift): Favoriten, Zuletzt, Pakete; Sticker aus einer Nachricht speichern; Paket
/// teilen – klein im Umschlag, groß als P2P-Datei – und beim Empfänger hinzufügen (einmal, geprüft).
final class StickerTests: XCTestCase {
    /// PNG [side] × [side]; [noise] = zufällige Pixel (lässt sich kaum packen).
    static func png(side: Int = 64, seed: UInt8 = 1, noise: Bool = false) -> Data {
        var pixels = [UInt8](repeating: 0, count: side * side * 4)
        for i in 0..<(side * side) {
            pixels[i * 4] = noise ? UInt8.random(in: 0...255) : seed
            pixels[i * 4 + 1] = noise ? UInt8.random(in: 0...255) : seed &* 3
            pixels[i * 4 + 2] = noise ? UInt8.random(in: 0...255) : 200
            pixels[i * 4 + 3] = 255
        }
        let provider = CGDataProvider(data: Data(pixels) as CFData)!
        let image = CGImage(width: side, height: side, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: side * 4,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)!
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, image, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testLocalPackIdLikeJavaNameUUIDFromBytes() {
        // java.util.UUID.nameUUIDFromBytes("meshup-stickerpack:<64×a>:pack-1".toByteArray())
        XCTAssertEqual(StickerRules.localPackId(sender: String(repeating: "a", count: 64), packId: "pack-1"), "5991b9c7-889b-30a5-ac55-2a0e8d13128b")
    }

    func testStoreFavoritesRecentPacks() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        let one = Self.png(seed: 1)
        let two = Self.png(seed: 2)
        let s1Value = await m.addMySticker(one, emoji: "😀", favorite: true)
        let s1 = try XCTUnwrap(s1Value)
        XCTAssertEqual(s1.id, Crypto.sha256(one).hex)
        XCTAssertEqual(s1.mime, "image/png")
        let none = await m.addMySticker(Data("kein Bild".utf8), emoji: nil)
        XCTAssertNil(none)
        let pack = await m.createStickerPack("Tiere")
        let s2Value = await m.addMySticker(two, emoji: "🐱", pack: pack)
        let s2 = try XCTUnwrap(s2Value)
        await m.addStickerToPack(s1.id, pack: pack)
        var packs = await m.myStickerPacks()
        XCTAssertEqual(packs.first?.stickers, [s2.id, s1.id])
        await m.moveStickerInPack(s1.id, pack: pack, up: true)
        packs = await m.myStickerPacks()
        XCTAssertEqual(packs.first?.stickers, [s1.id, s2.id])
        // Doppelt anlegen bleibt einer; Emoji bleibt.
        _ = await m.addMySticker(one, emoji: "🙃")
        var all = await m.myStickers()
        XCTAssertEqual(all.count, 2)
        XCTAssertEqual(all.first { $0.id == s1.id }?.emoji, "😀")
        // Senden rückt in „Zuletzt“.
        let peer = String(repeating: "b", count: 64)
        m.store.upsert(Contact(key: peer, name: "Bea", saved: true, createdAt: 1))
        let sent = try await m.sendMySticker(s2.id, to: peer)
        XCTAssertEqual(m.store.message(sent, chat: peer)?.media?.sticker?.emoji, "🐱")
        all = await m.myStickers()
        XCTAssertGreaterThan(all.first { $0.id == s2.id }?.usedAt ?? 0, 0)
        await m.forgetRecentSticker(s2.id)
        await m.removeStickerFromPack(s2.id, pack: pack)
        await m.deleteMySticker(s1.id)
        packs = await m.myStickerPacks()
        XCTAssertEqual(packs.first?.stickers, [])
        await m.renameStickerPack(pack, "Katzen")
        packs = await m.myStickerPacks()
        XCTAssertEqual(packs.first?.name, "Katzen")
        await m.deleteStickerPack(pack)
        packs = await m.myStickerPacks()
        XCTAssertTrue(packs.isEmpty)
    }

    func testShareAndInstallPacksBetweenTwoSwiftClients() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5)).unmetered()
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.start()
        await b.start()
        defer {
            Task {
                await a.stop()
                await b.stop()
            }
        }
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Tunnel", timeout: 15) { await a.connectionStatus().linked.contains(b.myKey) }
        func at(_ m: Messenger, _ chat: String, _ id: String) async -> ChatMessage? { await m.messages(chat: chat).first { $0.id == id } }

        // Sticker senden, Bob speichert ihn als Favorit.
        let smallValue = await a.addMySticker(Self.png(seed: 7), emoji: "🎉")
        let small = try XCTUnwrap(smallValue)
        let stickerId = try await a.sendMySticker(small.id, to: b.myKey)
        try await eventually("Sticker bei Bob") { await at(b, a.myKey, stickerId)?.media?.sticker != nil }
        let stickerMsgValue = await at(b, a.myKey, stickerId)
        let stickerMsg = try XCTUnwrap(stickerMsgValue)
        let saved = await b.saveSticker(from: stickerMsg, favorite: true)
        XCTAssertEqual(saved?.id, small.id)
        XCTAssertEqual(saved?.emoji, "🎉")
        let fav = await b.stickerIsFavorite(stickerMsg)
        XCTAssertTrue(fav)

        // Kleines Paket im Umschlag.
        let pack = await a.createStickerPack("Party")
        await a.addStickerToPack(small.id, pack: pack)
        _ = await a.addMySticker(Self.png(seed: 9), emoji: "🥳", pack: pack)
        let shareId = try await a.shareStickerPack(pack, to: b.myKey)
        try await eventually("Paketkarte bei Bob") { await at(b, a.myKey, shareId)?.media?.stickerPack != nil }
        let cardValue = await at(b, a.myKey, shareId)
        let card = try XCTUnwrap(cardValue)
        XCTAssertEqual(card.media?.stickerPack?.name, "Party")
        XCTAssertEqual(card.media?.stickerPack?.publisher, "Ada")
        XCTAssertEqual(card.media?.stickerPack?.count, 2)
        XCTAssertNil(card.media?.stickerPack?.fileId)
        var installed = await b.stickerPackInstalled(card)
        XCTAssertFalse(installed)
        let added = await b.installStickerPack(from: card)
        XCTAssertEqual(added, 2)
        _ = await b.installStickerPack(from: card)
        let bPacks = await b.myStickerPacks()
        XCTAssertEqual(bPacks.count, 1, "zweimal hinzugefügt bleibt eins")
        XCTAssertEqual(bPacks.first?.id, StickerRules.localPackId(sender: a.myKey, packId: pack))
        XCTAssertEqual(bPacks.first?.stickers.count, 2)
        installed = await b.stickerPackInstalled(card)
        XCTAssertTrue(installed)

        // Weiterleiten: dieselbe Karte noch einmal, als weitergeleitet.
        let forwardedValue = try await b.forwardMedia(card, to: a.myKey)
        let forwarded = try XCTUnwrap(forwardedValue)
        try await eventually("weitergeleitete Paketkarte bei Alice") { await at(a, b.myKey, forwarded)?.media?.stickerPack?.name == "Party" }

        // Großes Paket: passt nicht in den Umschlag → Datei mit Vorschau, lädt von selbst (≤ 5 MB).
        let big = await a.createStickerPack("Rauschen")
        for i in 0..<12 { _ = await a.addMySticker(Self.png(side: 150, seed: UInt8(i), noise: true), emoji: nil, pack: big) }
        let bigId = try await a.shareStickerPack(big, to: b.myKey)
        let ownValue = await at(a, b.myKey, bigId)
        let own = try XCTUnwrap(ownValue)
        XCTAssertNotNil(own.media?.stickerPack?.fileId)
        try await eventually("große Paketkarte bei Bob") { await at(b, a.myKey, bigId)?.media?.stickerPack?.fileId != nil }
        let bigCardValue = await at(b, a.myKey, bigId)
        let bigCard = try XCTUnwrap(bigCardValue)
        XCTAssertEqual(bigCard.media?.stickerPack?.count, 12)
        try await eventually("Paketdatei geladen", timeout: 30) {
            guard let m = await at(b, a.myKey, bigId) else { return false }
            return await b.fileURL(of: m) != nil
        }
        let bigAdded = await b.installStickerPack(from: bigCard)
        XCTAssertEqual(bigAdded, 12)
    }

    /// Lottie-Sticker: als Datei „sticker.json“ mit Standbild, beim Empfänger speicherbar; in Paketen gepackt.
    func testLottieTravelsAsFileAndInPacks() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5)).unmetered()
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.start()
        await b.start()
        defer {
            Task {
                await a.stop()
                await b.stop()
            }
        }
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Tunnel", timeout: 15) { await a.connectionStatus().linked.contains(b.myKey) }
        func at(_ id: String) async -> ChatMessage? { await b.messages(chat: a.myKey).first { $0.id == id } }

        let ball = LottieTests.ball()
        // Gepackt angelegt (wie eine .tgs): gespeichert wird das einfache JSON.
        var gzip = Data([0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 3])
        gzip.append(try DeflateStream().process(ball, final: true))
        gzip.append(Data(count: 8))
        let pack = await a.createStickerPack("Bälle")
        let mineValue = await a.addMySticker(gzip, emoji: "🏀", pack: pack)
        let mine = try XCTUnwrap(mineValue)
        XCTAssertTrue(mine.lottie)
        XCTAssertEqual(mine.id, Crypto.sha256(ball).hex)
        let pictureValue = a.myStickerPicture(mine.id, maxPixel: 64)
        XCTAssertEqual(pictureValue?.animated, true)
        XCTAssertEqual(pictureValue?.image.width, 64)

        let id = try await a.sendMySticker(mine.id, to: b.myKey)
        try await eventually("Sticker bei Bob") { await at(id)?.media?.sticker != nil }
        let gotValue = await at(id)
        let got = try XCTUnwrap(gotValue)
        XCTAssertEqual(got.media?.sticker?.lottie, true)
        XCTAssertEqual(got.media?.sticker?.packName, "Bälle")
        XCTAssertEqual(got.media?.file?.name, "sticker.json")
        XCTAssertEqual(got.media?.file?.mime, StickerPacking.lottieMime)
        XCTAssertNotNil(b.store.attachment(chat: a.myKey, id: id, kind: "thumb"), "Standbild als Vorschau")
        await b.startDownload(of: got)
        try await eventually("Sticker geladen", timeout: 30) { await b.stickerData(of: got) == ball }
        let savedValue = await b.saveSticker(from: got, favorite: true)
        XCTAssertEqual(savedValue?.id, mine.id)
        XCTAssertNotNil(b.store.myStickerStill(mine.id), "Standbild aus der Nachricht")
        let favorite = await b.stickerIsFavorite(got)
        XCTAssertTrue(favorite)

        // Großer animierter Sticker (passt nicht in den Umschlag): auch als Datei, bleibt aber ein Bild.
        let big = StickerFramesTests.animation(.gif) + Data(Crypto.randomBytes(700_000))
        let bigValue = await a.addMySticker(big, emoji: nil)
        let bigId = try await a.sendMySticker(try XCTUnwrap(bigValue).id, to: b.myKey)
        try await eventually("großer Sticker bei Bob") { await at(bigId)?.media?.sticker != nil }
        let bigGot = await at(bigId)
        XCTAssertEqual(bigGot?.media?.sticker?.lottie, false)
        XCTAssertEqual(bigGot?.media?.file?.name, "sticker.gif")

        // Paket mit Lottie im Umschlag; Bob hatte den Sticker noch nicht in einem Paket.
        await b.deleteMySticker(mine.id)
        let shareId = try await a.shareStickerPack(pack, to: b.myKey)
        try await eventually("Paketkarte bei Bob") { await at(shareId)?.media?.stickerPack != nil }
        let cardValue = await at(shareId)
        let card = try XCTUnwrap(cardValue)
        let fileValue = await b.stickerPack(of: card)
        let d = try XCTUnwrap(fileValue?.stickers.first)
        XCTAssertTrue(d.deflated)
        XCTAssertNotNil(StickerStill.picture(d, maxPixel: 100))
        let added = await b.installStickerPack(from: card)
        XCTAssertEqual(added, 1)
        XCTAssertEqual(b.store.myStickerData(mine.id), ball)
        let bPacks = await b.myStickerPacks()
        XCTAssertEqual(bPacks.first?.stickers, [mine.id])
        XCTAssertEqual(Messenger.previewSticker(d)?.mime, "image/png")
    }

    func testRejectsWhatIsNoSticker() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        for data in [Data(), Data("{}".utf8), Data("<svg/>".utf8), Data(count: 3_000_000), Self.png() + Data(count: Messenger.maxStickerImage)] {
            let s = await m.addMySticker(data, emoji: nil)
            XCTAssertNil(s)
        }
        XCTAssertNil(m.myStickerPicture("fehlt", maxPixel: 100))
        XCTAssertNil(m.myStickerStill("fehlt"))
    }
}
