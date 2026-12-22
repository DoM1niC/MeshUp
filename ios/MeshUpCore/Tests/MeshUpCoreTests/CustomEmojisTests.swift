import CoreGraphics
import CryptoKit
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Eigene Emoji der Netze (Chats/CustomEmojis.swift, Port von CustomEmojisTest.kt): Prüfen beim Empfang (robust, UTF-16, Bild je
/// Name nur einmal), Speichern (einmal je Bild, Unlesbares fällt weg), die Spalte als JSON, die Anzeige (mit Erwähnungen, „nur
/// Emoji“), die Felder aus GatewayVectorsTest.kt (Edit.emojis, Reaction.emojiImage) und der Weg durch einen Netz-Chat.
final class CustomEmojisTests: XCTestCase {
    private let pngHead = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 73, 72, 68, 82])
    private var png2: Data { pngHead + Data([1]) }
    private let gif = Data("GIF89a".utf8) + Data(count: 10)
    private let jpeg = Data([0xFF, 0xD8, 0xFF, 0xE0, 0, 16])
    private let text = "😀 :steamhappy: und :sad: :steamhappy:"

    private func ce(_ name: String, _ start: Int, _ image: Data? = nil, animated: Bool = false) -> CustomEmoji {
        CustomEmoji(start: start, length: name.utf16.count, name: name, image: image, animated: animated)
    }

    private func sha(_ d: Data) -> String { SHA256.hash(data: d).map { String(format: "%02x", $0) }.joined() }

    /// Echtes PNG [w]×[h] (für das Speichern, das dekodiert).
    private func png(_ w: Int, _ h: Int, gray: CGFloat = 0.5) throws -> Data {
        let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.setFillColor(CGColor(red: gray, green: 0.2, blue: 0.8, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        let image = try XCTUnwrap(ctx.makeImage())
        let out = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(dest, image, nil)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }

    func testSpansInUtf16UnitsSortedAndChecked() {
        // „😀“ sind zwei UTF-16-Einheiten: „:steamhappy:“ steht bei 3.
        XCTAssertEqual((text as NSString).range(of: ":steamhappy:").location, 3)
        let out = CustomEmojis.accept([ce(":sad:", 20, gif), ce(":steamhappy:", 3, pngHead)], text: text)
        XCTAssertEqual(out.map(\.start), [3, 20])
        XCTAssertEqual(out.map(\.name), [":steamhappy:", ":sad:"])
        XCTAssertEqual(out[0].mime, "image/png")
        XCTAssertEqual(out[1].mime, "image/gif")
        XCTAssertTrue(out[1].animated, "GIF gilt laut Kopf als animiert")
        XCTAssertFalse(out[0].animated)
    }

    func testBrokenSpansFallAwayTheTextStays() {
        var big = Data(count: CustomEmojis.maxImageBytes + 1)
        big.replaceSubrange(0..<pngHead.count, with: pngHead)
        let n = text.utf16.count
        let cases = [
            ce(":steamhappy:", 2, pngHead), // Text an der Stelle ist nicht der Name
            ce(":sad:", n - 2, pngHead), // ragt hinaus
            ce(":sad:", -1, pngHead),
            CustomEmoji(start: 20, length: 0, name: "", image: pngHead), // leer
            CustomEmoji(start: 20, length: 4, name: ":sad:", image: pngHead), // Länge passt nicht zum Namen
            CustomEmoji(start: Int(Int32.max), length: 5, name: ":sad:", image: pngHead), // kein Überlauf
            ce(":sad:", 20), // kein Bild und kein früheres
            ce(":sad:", 20, Data("kein Bild".utf8)),
            ce(":sad:", 20, big), // zu groß
            ce(":a\nb:", 0, pngHead),
        ]
        for c in cases { XCTAssertEqual(CustomEmojis.accept([c], text: text).map(\.name), [], "\(c)") }
        XCTAssertTrue(CustomEmojis.accept([ce(":sad:", 20, pngHead)], text: nil).isEmpty)
        XCTAssertTrue(CustomEmojis.accept([], text: text).isEmpty)
        // JPEG nur als Notlösung, aber angenommen.
        XCTAssertEqual(CustomEmojis.accept([ce(":sad:", 20, jpeg)], text: text).count, 1)
    }

    func testOverlappingKeepsTheFirstAndAtMostMax() {
        let out = CustomEmojis.accept([ce(":steamhappy:", 3, pngHead), ce("steam", 4, png2)], text: text)
        XCTAssertEqual(out.map(\.name), [":steamhappy:"])
        let many = String(repeating: ":x:", count: 150)
        let list = (0..<150).map { ce(":x:", $0 * 3, $0 == 0 ? pngHead : nil) }
        XCTAssertEqual(CustomEmojis.accept(list, text: many).count, CustomEmojis.max)
    }

    func testImageOncePerMessageFromTheFirstEarlierEntryWithTheName() {
        let out = CustomEmojis.accept([ce(":steamhappy:", 3, pngHead, animated: true), ce(":steamhappy:", 26), ce(":sad:", 20)], text: text)
        // „:sad:“ hat kein Bild (auch kein früheres) und fällt weg; das zweite „:steamhappy:“ nimmt das Bild des ersten.
        XCTAssertEqual(out.map(\.start), [3, 26])
        XCTAssertEqual(out[0].imageKey, out[1].imageKey)
        XCTAssertEqual(out[1].image, pngHead)
        XCTAssertTrue(out[1].animated, "animiert wie der Eintrag mit dem Bild")
        // Ein Eintrag mit Bild, der selbst wegfällt (falsche Stelle), liefert es trotzdem für spätere.
        XCTAssertEqual(CustomEmojis.accept([ce(":steamhappy:", 0, pngHead), ce(":steamhappy:", 26)], text: text).map(\.start), [26])
        // Ein späteres Bild gilt nicht für frühere Einträge.
        XCTAssertEqual(CustomEmojis.accept([ce(":steamhappy:", 3), ce(":steamhappy:", 26, pngHead)], text: text).map(\.start), [26])
        // Ein eigenes Bild geht dem früheren vor.
        let own = CustomEmojis.accept([ce(":steamhappy:", 3, pngHead), ce(":steamhappy:", 26, png2)], text: text)
        XCTAssertEqual(own[1].image, png2)
    }

    func testStoreSavesEachImageOnceAndDropsUndecodable() {
        let accepted = CustomEmojis.accept([ce(":steamhappy:", 3, pngHead), ce(":steamhappy:", 26), ce(":sad:", 20, gif)], text: text)
        var saved = [Data]()
        let spans = CustomEmojis.store(accepted) { bytes, mime in
            saved.append(bytes)
            return mime == "image/gif" ? nil : CustomEmojis.Stored(file: CustomEmojis.fileName(bytes, mime: mime), w: 54, h: 27)
        }
        XCTAssertEqual(saved.count, 2)
        XCTAssertEqual(spans.map(\.start), [3, 26])
        let file = sha(pngHead) + ".png"
        XCTAssertEqual(spans.map(\.file), [file, file])
        XCTAssertEqual(spans[0].ratio, 2)
        // Fehler beim Speichern: der Bereich fällt weg, nichts stürzt.
        struct Full: Error {}
        XCTAssertTrue(CustomEmojis.store(accepted) { _, _ in throw Full() }.isEmpty)
    }

    func testColumnAsJson() {
        let file = String(repeating: "ab", count: 32) + ".webp"
        let spans = [CustomEmojis.Span(start: 3, length: 12, name: ":steamhappy:", file: file, w: 54, h: 54, animated: true),
                     CustomEmojis.Span(start: 20, length: 5, name: ":sad:", file: file)]
        let json = CustomEmojis.encode(spans)
        XCTAssertEqual(json, #"[{"start":3,"length":12,"name":":steamhappy:","file":"\#(file)","w":54,"h":54,"animated":true},"# +
                       #"{"start":20,"length":5,"name":":sad:","file":"\#(file)"}]"#)
        XCTAssertEqual(CustomEmojis.decode(json), spans)
        XCTAssertNil(CustomEmojis.encode([]))
        XCTAssertTrue(CustomEmojis.decode(nil).isEmpty)
        XCTAssertTrue(CustomEmojis.decode("kaputt").isEmpty)
        let other = String(repeating: "cd", count: 32) + ".png"
        XCTAssertEqual(CustomEmojis.referencedFiles([json!, other]), [file, other])
    }

    func testFilesAreNamedByContent() {
        let name = CustomEmojis.fileName(pngHead, mime: "image/png")
        XCTAssertEqual(name, sha(pngHead) + ".png")
        XCTAssertTrue(CustomEmojis.isFile(name))
        XCTAssertEqual(CustomEmojis.mimeOf(name), "image/png")
        XCTAssertEqual(CustomEmojis.mimeOf(CustomEmojis.fileName(gif, mime: "image/gif")), "image/gif")
        XCTAssertEqual(CustomEmojis.idOf(name), sha(pngHead))
        for bad in ["../x.png", "ab.png", String(repeating: "AB", count: 32) + ".png", String(repeating: "ab", count: 32) + ".svg",
                    String(repeating: "ab", count: 32), String(repeating: "ab", count: 32) + ".png.tmp"] {
            XCTAssertFalse(CustomEmojis.isFile(bad), bad)
            XCTAssertNil(CustomEmojis.mimeOf(bad), bad)
        }
        XCTAssertTrue(CustomEmojis.canAnimate(CustomEmojis.fileName(gif, mime: "image/gif")))
        XCTAssertFalse(CustomEmojis.canAnimate(name), "APNG bleibt ein Standbild")
        XCTAssertEqual(CustomEmojis.imageMime(pngHead), "image/png")
        XCTAssertNil(CustomEmojis.imageMime(nil))
    }

    func testShownAgainstTheTextAndMovedWithMentions() {
        let file = String(repeating: "ab", count: 32) + ".png"
        let raw = "@Anna :steamhappy: @Bea"
        let encoded = CustomEmojis.encode([CustomEmojis.Span(start: 6, length: 12, name: ":steamhappy:", file: file),
                                           CustomEmojis.Span(start: 0, length: 5, name: "@Anna", file: file)])
        // Die Anzeige prüft wieder gegen den Text (auch „@Anna“ wäre als Name gültig – hier überlappt es eine Erwähnung).
        let spans = CustomEmojis.shown(encoded, text: raw)
        XCTAssertEqual(spans.count, 2)
        let mentions = [Mention(id: "a", start: 0, length: 5), Mention(id: "b", start: 19, length: 4)]
        // Wie Mentions.display der App: „@Anna“ wird zu „@Anna Schmidt“.
        let shownText = "@Anna Schmidt :steamhappy: @Bea"
        let shownMentions = [Mention(id: "a", start: 0, length: 13), Mention(id: "b", start: 27, length: 4)]
        let moved = CustomEmojis.clean(CustomEmojis.shift(spans, from: mentions, to: shownMentions), text: shownText)
        XCTAssertEqual(moved.map(\.start), [14])
        XCTAssertEqual((shownText as NSString).substring(with: NSRange(location: 14, length: 12)), ":steamhappy:")
        XCTAssertTrue(CustomEmojis.shift(spans, from: mentions, to: []).isEmpty)
        XCTAssertTrue(CustomEmojis.shown(encoded, text: "anders").isEmpty, "Text geändert (bearbeitet): passt nicht mehr")
        XCTAssertEqual(CustomEmojis.replaced("a :x: b", spans: [CustomEmojis.Span(start: 2, length: 3, name: ":x:", file: file)], placeholder: "😀"), "a 😀 b")
        // „Nur Emoji“: eigene zählen wie Emoji (EmojiOnlyTest.customEmojisOfNetworksCountLikeEmojis).
        let two = ":steamhappy: :steamsad:"
        let both = [CustomEmojis.Span(start: 0, length: 12, name: ":steamhappy:", file: file), CustomEmojis.Span(start: 13, length: 10, name: ":steamsad:", file: file)]
        XCTAssertEqual(CustomEmojis.emojiOnlyCount(two, custom: both), 2)
        XCTAssertEqual(CustomEmojis.emojiOnlyCount(two, custom: []), 0)
        XCTAssertEqual(CustomEmojis.emojiOnlyCount("😀 :x: hallo", custom: [CustomEmojis.Span(start: 3, length: 3, name: ":x:", file: file)]), 0)
    }

    /// GatewayVectorsTest.kt (emoji.v1): Bild in der Reaktion, Bereiche in der Bearbeitung – Payload liest beide weiter wie bisher.
    func testGatewayVectorsEditAndReaction() throws {
        let all = try Repo.kotlinVectors.list("payloads")
        func bytes(_ name: String) throws -> Data { hex(try XCTUnwrap(all.first { $0.str("name") == name }, name).str("hex")) }
        let emojiPng = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13])
        let edit = try bytes("edit-net-emojis")
        XCTAssertEqual(NetEmojiWire.editEmojis(edit), [CustomEmoji(start: 0, length: 10, name: ":steamsad:", image: emojiPng)])
        guard case .edit(let id, let editText, _, _) = try Payload.decode(edit) else { return XCTFail("edit") }
        XCTAssertEqual(id, "$emo:bridge.meshup.invalid")
        XCTAssertEqual(CustomEmojis.accept(NetEmojiWire.editEmojis(edit), text: editText).map(\.name), [":steamsad:"])
        let react = try bytes("react-net-emoji")
        XCTAssertEqual(NetEmojiWire.reactionImage(react), emojiPng)
        guard case .reaction(_, let emoji, _, _) = try Payload.decode(react) else { return XCTFail("react") }
        XCTAssertEqual(emoji, ":steamhappy:")
        // Andere Payloads: nichts.
        XCTAssertNil(NetEmojiWire.reactionImage(edit))
        XCTAssertTrue(NetEmojiWire.editEmojis(react).isEmpty)
        // Die Nachricht: zweites „:steamhappy:“ nimmt das Bild des ersten.
        guard case .message(let m) = try Payload.decode(try bytes("msg-net-emojis")) else { return XCTFail("msg") }
        let accepted = CustomEmojis.accept(m.emojis, text: m.text)
        XCTAssertEqual(accepted.map(\.start), [3, 19])
        XCTAssertTrue(accepted.allSatisfy(\.animated))
    }

    // ---------------------------------------------------------------- Netz-Chat

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    private func deliver(_ from: Peer, _ to: Peer, open: Bool = true) async throws {
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            if open {
                let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
                try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            }
            from.core.store.deleteEnvelope(e.id)
        }
    }

    private func bridgeSends(_ bridge: Peer, _ phone: Peer, _ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        try await deliver(bridge, phone)
    }

    private func b64(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    /// Payload von Hand (kotlinx-Form [typ, {…}]) – für Felder, die Payload nicht schreibt.
    private func inner(_ type: String, _ fields: (inout CBORWriter) -> Void) -> Data {
        var w = CBORWriter()
        w.startArray()
        w.text(type)
        w.startMap()
        fields(&w)
        w.end()
        w.end()
        return w.data
    }

    func testNetChatStoresShowsReactsAndEdits() async throws {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        let secret = Crypto.randomBytes(16)
        let paired = await phone.core.pairBridge("meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(secret))&a=mesh-node1.3xd.eu:47480&n=B&v=1")
        XCTAssertEqual(paired, .sent)
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = "@a_00000000:bridge.meshup.invalid"
        hello.networks = [NetNetwork(id: "steam", displayName: "Steam")]
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "steam", kind: "dm")
        dm.name = "Anna"
        dm.dmWith = "@steam_1:bridge.meshup.invalid"
        let happy = try png(54, 27), sad = try png(18, 18, gray: 0.1)
        var ev = NetEvent(chatId: dm.chatId, eventId: "$emo:bridge.meshup.invalid", sender: "@steam_1:bridge.meshup.invalid", at: Store.now())
        var m = MessagePayload(id: ev.eventId, sentAt: ev.at, text: text)
        m.emojis = [ce(":steamhappy:", 3, happy), ce(":sad:", 20, Data("kaputt".utf8)), ce(":steamhappy:", 26)]
        ev.inner = try Payload.message(m).encode()
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(dm), .event(ev)])

        let chat = NetIds.chat(bridge.key, dm.chatId)
        let dir = await phone.core.customEmojiDirectory
        var stored = try XCTUnwrap(phone.core.store.message(ev.eventId, chat: chat))
        XCTAssertEqual(stored.text, text, "Der Text mit „:name:“ bleibt")
        XCTAssertEqual(stored.customEmojis.map(\.start), [3, 26], "Unlesbares fällt weg")
        let file = sha(happy) + ".png"
        XCTAssertEqual(stored.customEmojis.first, CustomEmojis.Span(start: 3, length: 12, name: ":steamhappy:", file: file, w: 54, h: 27))
        XCTAssertEqual(try Data(contentsOf: dir.appendingPathComponent(file)), happy)
        XCTAssertEqual((try FileManager.default.contentsOfDirectory(atPath: dir.path)).filter { $0.hasSuffix(".png") }, [file], "Einmal je Bild")

        // Reaktion mit Bild: Kurzname bleibt (auch länger als 16), Bild je Kurzname; ohne Bild höchstens 16 wie bisher.
        let long = ":steam_very_long_emoji_name:"
        let react = inner("react") { w in
            w.text("messageId"); w.text(ev.eventId)
            w.text("emoji"); w.text(long)
            w.text("at"); w.int(ev.at + 1)
            w.text("emojiImage"); w.bytes(sad)
        }
        var rev = NetEvent(chatId: dm.chatId, eventId: "$r1:bridge.meshup.invalid", sender: "@steam_1:bridge.meshup.invalid", at: ev.at + 1)
        rev.inner = react
        try await bridgeSends(bridge, phone, [.event(rev)])
        stored = try XCTUnwrap(phone.core.store.message(ev.eventId, chat: chat))
        XCTAssertEqual(stored.reactions.values.map(\.emoji), [long])
        XCTAssertEqual(stored.reactionImages, [long: sha(sad) + ".png"])

        // Bearbeitung mit neuen Emoji ersetzt die bisherigen; ohne fallen sie weg.
        let newText = ":steamsad: schade"
        var eev = NetEvent(chatId: dm.chatId, eventId: "$ed1:bridge.meshup.invalid", sender: "@steam_1:bridge.meshup.invalid", at: ev.at + 2)
        eev.inner = inner("edit") { w in
            w.text("id"); w.text(ev.eventId)
            w.text("text"); w.text(newText)
            w.text("editedAt"); w.int(ev.at + 2)
            CustomEmoji.writeField([self.ce(":steamsad:", 0, sad)], &w)
        }
        try await bridgeSends(bridge, phone, [.event(eev)])
        stored = try XCTUnwrap(phone.core.store.message(ev.eventId, chat: chat))
        XCTAssertEqual(stored.text, newText)
        XCTAssertEqual(stored.customEmojis.map(\.name), [":steamsad:"])
        XCTAssertEqual(stored.customEmojis.first?.file, sha(sad) + ".png")
        var plain = NetEvent(chatId: dm.chatId, eventId: "$ed2:bridge.meshup.invalid", sender: "@steam_1:bridge.meshup.invalid", at: ev.at + 3)
        plain.inner = try Payload.edit(id: ev.eventId, text: ":steamsad: doch nicht", editedAt: ev.at + 3, mentions: []).encode()
        try await bridgeSends(bridge, phone, [.event(plain)])
        stored = try XCTUnwrap(phone.core.store.message(ev.eventId, chat: chat))
        XCTAssertTrue(stored.customEmojis.isEmpty)
        // Aufräumen: Was nichts mehr nennt und alt genug ist, geht; die Bilder der Reaktion bleiben.
        let oldDate = Date().addingTimeInterval(-7200)
        for name in try FileManager.default.contentsOfDirectory(atPath: dir.path) {
            try FileManager.default.setAttributes([.modificationDate: oldDate], ofItemAtPath: dir.appendingPathComponent(name).path)
        }
        await phone.core.sweepCustomEmojis()
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: dir.path), [sha(sad) + ".png"])
        try? FileManager.default.removeItem(at: dir)
    }
}

/// Eigene Emoji im Text der Blase (Port von CustomEmojiTextTest.kt): Das Bild sitzt an der angezeigten Stelle des Kurznamens –
/// auch in formatierten Stellen und neben Links; liest die Formatierung darin eine Markierung, bleibt er Text.
final class CustomEmojiTextTests: XCTestCase {
    private let file = String(repeating: "ab", count: 32) + ".png"

    private func span(_ start: Int, _ end: Int, _ text: String) -> CustomEmojis.Span {
        let units = Array(text.utf16)
        return CustomEmojis.Span(start: start, length: end - start, name: String(decoding: units[start..<end], as: UTF16.self), file: file)
    }

    func testImagesSitOnTheShownName() {
        let text = "*fett :x:* und :y: 3dns.eu"
        let (parsed, links) = TextFormat.withLinks(text, find: ChatLinks.find)
        XCTAssertEqual(parsed.display, "fett :x: und :y: 3dns.eu")
        let ranges = CustomEmojis.displayRanges(parsed, spans: [span(6, 9, text), span(15, 18, text)])
        XCTAssertEqual(ranges.map { [$0.index, $0.start, $0.end] }, [[0, 5, 8], [1, 13, 16]])
        // Fett und Link bleiben.
        XCTAssertTrue(parsed.spans.contains { $0.style == .bold })
        XCTAssertEqual(links.count, 1)
    }

    func testMarkersInsideTheNameKeepTheText() {
        let text = "a :_x_: b"
        let (parsed, _) = TextFormat.withLinks(text, find: ChatLinks.find)
        XCTAssertTrue(CustomEmojis.displayRanges(parsed, spans: [span(2, 7, text)]).isEmpty)
        // Ohne Markierungen ändert sich nichts außer dem Bild.
        let (plain, _) = TextFormat.withLinks(":x:", find: ChatLinks.find)
        XCTAssertEqual(plain.display, ":x:")
        XCTAssertEqual(CustomEmojis.displayRanges(plain, spans: [span(0, 3, ":x:")]).count, 1)
        // Außerhalb des Texts.
        XCTAssertTrue(CustomEmojis.displayRanges(plain, spans: [CustomEmojis.Span(start: 1, length: 4, name: ":x::", file: file)]).isEmpty)
    }
}
