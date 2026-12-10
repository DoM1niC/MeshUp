import Foundation
import XCTest
@testable import MeshUpCore

/// Medien an Broadcast-Listen (ChatRepository.distribute der App): jede Art, die ein Einzelchat senden kann, geht als Kopie an
/// jeden Empfänger; Fotos und Anhänge liegen nur einmal (beim Original), Dateien sind für alle dieselbe; das Megafon kennzeichnet
/// die Kopien; „Einmal ansehen“ steht am Original erst, wenn alle geöffnet haben.
final class BroadcastMediaTests: XCTestCase {
    private let jpeg = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])

    private func count(_ store: Store, _ sql: String) -> Int {
        Int((try? store.db.query(sql))?.first?.int("n") ?? -1)
    }

    private func copy(_ me: SocialPeer, master: String, to peer: SocialPeer) async throws -> ChatMessage {
        let copies = await me.core.broadcastDeliveries(master)
        let id = try XCTUnwrap(copies.first { $0.recipient == peer.key }?.copyId)
        return try XCTUnwrap(me.core.store.message(id, chat: peer.key))
    }

    private func received(_ peer: SocialPeer, from me: SocialPeer, _ copy: ChatMessage) throws -> ChatMessage {
        try XCTUnwrap(peer.core.store.message(copy.id, chat: me.key), "Kopie bei \(peer.key.prefix(6))")
    }

    func testEveryMediaKindGoesToEachRecipientAndIsStoredOnce() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        let list = try await me.core.createBroadcastList(name: "Familie", recipients: [anna.key, ben.key])

        // Foto (über den gewöhnlichen Weg) und Album: Bytes nur beim Original, die Kopien zeigen es trotzdem.
        var photo = OutgoingMessage(text: "Urlaub")
        photo.image = jpeg
        photo.imageWidth = 10
        photo.imageHeight = 20
        let photoMaster = try await me.core.send(photo, to: list)
        let albumIds = try await me.core.sendAlbum([.photo(jpeg: jpeg, width: 1, height: 2, caption: "Eins"), .photo(jpeg: jpeg, width: 3, height: 4, caption: "")],
                                                   to: list)
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM media"), 3, "je Foto eine Zeile, nicht je Empfänger")
        let photoCopy = try await copy(me, master: photoMaster, to: anna)
        XCTAssertTrue(photoCopy.hasImage)
        XCTAssertEqual(photoCopy.imageHeight, 20)
        XCTAssertEqual(me.core.store.image(chat: photoCopy.chat, id: photoCopy.id), jpeg)
        XCTAssertTrue(photoCopy.isBroadcastCopy)
        let masterRow = await me.core.messages(chat: list).first { $0.id == photoMaster }
        XCTAssertEqual(masterRow?.broadcastId, photoMaster)
        XCTAssertEqual(masterRow?.isBroadcastCopy, false)

        // Sprachnachricht im Umschlag: Ton einmal gespeichert.
        let ogg = OggOpus.write(OggOpus.Stream(channels: 1, preSkip: 312, inputSampleRate: 48_000, packets: Array(repeating: Data([0x78, 1, 2, 3]), count: 150),
                                               endGranule: 150 * 960))
        let wave = Data((0..<64).map { UInt8($0 * 4) })
        let voiceMaster = try await me.core.sendVoice(VoiceAudio.Recording(ogg: ogg, durationMs: 3000, waveform: wave), to: list)
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM attachments WHERE kind = 'audio'"), 1)
        let voiceCopy = try await copy(me, master: voiceMaster, to: ben)
        let ownAudio = await me.core.voiceAudio(of: voiceCopy)
        XCTAssertEqual(ownAudio, ogg)

        // Datei: dieselbe Datei (ein Manifest) für alle Empfänger.
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("rund-\(UUID().uuidString).pdf")
        try Crypto.randomBytes(5000).write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }
        let fileMaster = try await me.core.sendFile(FileDraft(url: source, name: "Plan.pdf", mime: "application/pdf", caption: "Bitte lesen"), to: list)
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM files"), 1)
        let fileCopyAnna = try await copy(me, master: fileMaster, to: anna)
        let fileCopyBen = try await copy(me, master: fileMaster, to: ben)
        XCTAssertNotNil(fileCopyAnna.media?.file)
        XCTAssertEqual(fileCopyAnna.media?.file?.fileId, fileCopyBen.media?.file?.fileId)
        let ownFile = await me.core.fileURL(of: fileCopyAnna)
        XCTAssertNotNil(ownFile)

        // Standort, Kontakt, Termin, Einmal-Foto.
        let locationMaster = try await me.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 10, to: list)
        let cardMaster = try await me.core.sendContacts(vcard: "BEGIN:VCARD\nVERSION:3.0\nFN:Carla\nTEL:+49 151 1\nEND:VCARD", to: list)
        let event = Cards.Event(title: "Grillen", start: Date(timeIntervalSince1970: 1_800_000_000), end: Date(timeIntervalSince1970: 1_800_003_600))
        let eventMaster = try await me.core.sendEvent(event, to: list)
        let onceMaster = try await me.core.sendViewOncePhoto(jpeg: jpeg, width: 10, height: 20, to: list)
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM attachments WHERE kind = 'once'"), 1)

        // Live-Standort und die Bitte darum gehen nicht an Listen (wie in der App).
        do {
            _ = try await me.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 10, to: list, liveForMs: 900_000)
            XCTFail("Live-Standort an eine Liste")
        } catch is MediaError {}
        do {
            _ = try await me.core.requestLiveLocation(in: list)
            XCTFail("Bitte um den Standort an eine Liste")
        } catch is MediaError {}

        try await SocialNet.settle([me, anna, ben])
        for peer in [anna, ben] {
            let photoAt = try received(peer, from: me, try await copy(me, master: photoMaster, to: peer))
            XCTAssertEqual(peer.core.store.image(chat: photoAt.chat, id: photoAt.id), jpeg)
            XCTAssertEqual(photoAt.text, "Urlaub")
            XCTAssertFalse(photoAt.isBroadcastCopy, "beim Empfänger eine gewöhnliche Nachricht")
            let albumAt = peer.core.store.messages(chat: me.key).filter { $0.media?.album != nil }
            XCTAssertEqual(albumAt.map { $0.media?.album?.index }, [0, 1])
            let voiceAt = try received(peer, from: me, try await copy(me, master: voiceMaster, to: peer))
            let audio = await peer.core.voiceAudio(of: voiceAt)
            XCTAssertEqual(audio, ogg)
            let fileAt = try received(peer, from: me, try await copy(me, master: fileMaster, to: peer))
            XCTAssertEqual(fileAt.media?.file?.fileId, fileCopyAnna.media?.file?.fileId)
            XCTAssertEqual(fileAt.text, "Bitte lesen")
            let locationAt = try received(peer, from: me, try await copy(me, master: locationMaster, to: peer))
            XCTAssertEqual(locationAt.media?.location?.lat, 52.5)
            let cardAt = try received(peer, from: me, try await copy(me, master: cardMaster, to: peer))
            XCTAssertNotNil(cardAt.media?.card?.vcard)
            let eventAt = try received(peer, from: me, try await copy(me, master: eventMaster, to: peer))
            XCTAssertNotNil(eventAt.media?.card?.ics)
            let onceAt = try received(peer, from: me, try await copy(me, master: onceMaster, to: peer))
            XCTAssertEqual(onceAt.media?.viewOnce?.kind, .photo)
            XCTAssertEqual(peer.core.store.attachment(chat: onceAt.chat, id: onceAt.id, kind: "once"), jpeg)
        }
        XCTAssertEqual(Set(albumIds).count, 2)

        // „Einmal ansehen“: am Original erst geöffnet, wenn alle Kopien geöffnet sind.
        func onceOpened() async -> Bool? { await me.core.messages(chat: list).first { $0.id == onceMaster }?.media?.opened }
        let annaOnce = try received(anna, from: me, try await copy(me, master: onceMaster, to: anna))
        await anna.core.consumeViewOnce(annaOnce)
        try await SocialNet.settle([me, anna, ben])
        let annaCopyOpened = try await copy(me, master: onceMaster, to: anna).media?.opened
        XCTAssertEqual(annaCopyOpened, true)
        let afterAnna = await onceOpened()
        XCTAssertEqual(afterAnna, false)
        let benOnce = try received(ben, from: me, try await copy(me, master: onceMaster, to: ben))
        await ben.core.consumeViewOnce(benOnce)
        try await SocialNet.settle([me, anna, ben])
        let afterBen = await onceOpened()
        XCTAssertEqual(afterBen, true)
    }

    func testDeletingTheListKeepsMediaOfTheCopies() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        let list = try await me.core.createBroadcastList(name: "", recipients: [anna.key])
        let master = try await me.core.sendAlbum([.photo(jpeg: jpeg, width: 1, height: 2, caption: "Nur eins")], to: list).first!
        let ogg = OggOpus.write(OggOpus.Stream(channels: 1, preSkip: 312, inputSampleRate: 48_000, packets: Array(repeating: Data([0x78, 1, 2, 3]), count: 150),
                                               endGranule: 150 * 960))
        let voiceMaster = try await me.core.sendVoice(VoiceAudio.Recording(ogg: ogg, durationMs: 3000, waveform: Data([1, 2, 3])), to: list)
        let photoCopy = try await copy(me, master: master, to: anna)
        let voiceCopy = try await copy(me, master: voiceMaster, to: anna)

        // Liste weg: die Kopien zeigen Foto und Ton weiter, auch nach dem Aufräumen.
        await me.core.deleteBroadcastList(list)
        await me.core.cleanupMedia()
        XCTAssertEqual(me.core.store.image(chat: photoCopy.chat, id: photoCopy.id), jpeg)
        let audio = await me.core.voiceAudio(of: voiceCopy)
        XCTAssertEqual(audio, ogg)
        XCTAssertTrue(try XCTUnwrap(me.core.store.message(photoCopy.id, chat: anna.key)).isBroadcastCopy)

        // Mit der letzten Kopie gehen auch die Bytes.
        await me.core.deleteForMe([photoCopy.id, voiceCopy.id], in: anna.key)
        await me.core.cleanupMedia()
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM media"), 0)
        XCTAssertEqual(count(me.core.store, "SELECT COUNT(*) AS n FROM attachments"), 0)
    }
}
