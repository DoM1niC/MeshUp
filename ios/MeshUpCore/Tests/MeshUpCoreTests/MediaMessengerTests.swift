import Foundation
import XCTest
@testable import MeshUpCore

/// Medien Ende-zu-Ende zwischen zwei iOS-Clients über einen lokal gestarteten Mesh-Node: Sprachnachricht (im Umschlag und als
/// Datei), Datei P2P über den Tunnel (FILE_QUERY … FILE_CHUNK), Album, Einmal-Foto mit „opened“, Karten, Live-Standort samt
/// Aktualisierung und Ende, Bitte um den Live-Standort mit Ablehnung.
final class MediaMessengerTests: XCTestCase {
    func testMediaBetweenTwoSwiftClients() async throws {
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
        let seen = EventLog()
        let bEvents = b.events
        let listener = Task { for await e in bEvents { await seen.add(e) } }
        defer { listener.cancel() }
        func at(_ m: Messenger, _ chat: String, _ id: String) async -> ChatMessage? { await m.messages(chat: chat).first { $0.id == id } }

        // Sprachnachricht im Umschlag; Bob spielt sie ab → Ada sieht „abgespielt“.
        let ogg = OggOpus.write(OggOpus.Stream(channels: 1, preSkip: 312, inputSampleRate: 48_000, packets: Array(repeating: Data([0x78, 1, 2, 3]), count: 150),
                                               endGranule: 150 * 960))
        let wave = Data((0..<64).map { UInt8($0 * 4) })
        let voiceId = try await a.sendVoice(VoiceAudio.Recording(ogg: ogg, durationMs: 3000, waveform: wave), to: b.myKey)
        try await eventually("Sprachnachricht bei Bob") { await at(b, a.myKey, voiceId)?.media?.voice != nil }
        let voiceAtB = await at(b, a.myKey, voiceId)
        var voice = try XCTUnwrap(voiceAtB)
        XCTAssertEqual(voice.media?.voice?.durationMs, 3000)
        XCTAssertEqual(voice.media?.voice?.waveform, wave)
        let voiceAudio = await b.voiceAudio(of: voice)
        XCTAssertEqual(voiceAudio, ogg)
        try await eventually("Vorschau") { await seen.events.contains(.incoming(chat: a.myKey, messageId: voiceId, sender: "Ada", preview: "🎤 Sprachnachricht (0:03)")) }
        await b.markPlayed(voice)
        try await eventually("abgespielt bei Ada") { await at(a, b.myKey, voiceId)?.media?.opened == true }

        // Lange Sprachnachricht: zu groß für den Umschlag → Datei „Sprachnachricht_…ogg“ mit Dauer und Wellenform oben.
        let longOgg = Crypto.randomBytes(700 * 1024)
        let longId = try await a.sendVoice(VoiceAudio.Recording(ogg: longOgg, durationMs: 300_000, waveform: wave), to: b.myKey)
        try await eventually("lange Sprachnachricht geladen", timeout: 20) {
            guard let m = await at(b, a.myKey, longId) else { return false }
            return await b.voiceAudio(of: m) == longOgg
        }
        let longAtB = await at(b, a.myKey, longId)
        voice = try XCTUnwrap(longAtB)
        XCTAssertEqual(voice.media?.voice?.durationMs, 300_000)
        XCTAssertEqual(voice.media?.file?.mime, "audio/ogg")
        XCTAssertTrue(voice.media?.file?.name.hasPrefix("Sprachnachricht_") == true)

        // „Einmal anhören“, zu lang für den Umschlag: ebenfalls als Datei, aber ohne Wellenform und nicht als gewöhnliche Sprachnachricht.
        let longOnceOgg = Crypto.randomBytes(700 * 1024)
        let longOnceId = try await a.sendVoice(VoiceAudio.Recording(ogg: longOnceOgg, durationMs: 240_000, waveform: wave), to: b.myKey, viewOnce: true)
        try await eventually("lange Einmal-Sprachnachricht geladen", timeout: 20) {
            guard let m = await at(b, a.myKey, longOnceId) else { return false }
            return await b.voiceAudio(of: m) == longOnceOgg
        }
        let longOnceAtB = await at(b, a.myKey, longOnceId)
        let longOnce = try XCTUnwrap(longOnceAtB)
        XCTAssertEqual(longOnce.media?.viewOnce?.kind, .voice)
        XCTAssertEqual(longOnce.media?.viewOnce?.durationMs, 240_000)
        XCTAssertNil(longOnce.media?.voice)
        XCTAssertEqual(longOnce.text, "")

        // Datei über mehrere Blöcke (P2P über den Tunnel).
        let content = Crypto.randomBytes(700_000)
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("bericht-\(UUID().uuidString).pdf")
        try content.write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }
        let fileId = try await a.sendFile(FileDraft(url: source, name: "Bericht.pdf", mime: "application/pdf", caption: "Zum Lesen"), to: b.myKey)
        try await eventually("Datei geladen", timeout: 20) {
            guard let m = await at(b, a.myKey, fileId), let url = await b.fileURL(of: m) else { return false }
            return (try? Data(contentsOf: url)) == content
        }
        let fileAtB = await at(b, a.myKey, fileId)
        let fileMessage = try XCTUnwrap(fileAtB)
        XCTAssertEqual(fileMessage.text, "Zum Lesen")
        XCTAssertEqual(fileMessage.media?.file?.name, "Bericht.pdf")
        let progress = await b.fileProgress(of: fileMessage)
        XCTAssertEqual(progress?.complete, true)

        // Album aus zwei Fotos: gemeinsame ID, Reihenfolge, Antwort nur am ersten.
        let jpeg = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])
        let albumIds = try await a.sendAlbum([.photo(jpeg: jpeg, width: 10, height: 20, caption: "Eins"), .photo(jpeg: jpeg, width: 30, height: 40, caption: "")],
                                             to: b.myKey, replyTo: voiceId)
        try await eventually("Album bei Bob") {
            let ids = Set(await b.messages(chat: a.myKey).filter { $0.media?.album != nil }.map(\.id))
            return ids == Set(albumIds)
        }
        let parts = await b.messages(chat: a.myKey).filter { $0.media?.album != nil }
        XCTAssertEqual(parts.map { $0.media?.album?.index }, [0, 1])
        XCTAssertEqual(parts.first?.replyTo, voiceId)
        XCTAssertNil(parts.last?.replyTo)
        XCTAssertTrue(parts.allSatisfy(\.hasImage))

        // Foto ohne weitere Medien weiterleiten (das Weiterleiten des Kerns nimmt nur Text); leere Medien bleiben NULL.
        var photo = OutgoingMessage(text: "")
        photo.image = jpeg
        photo.imageWidth = 10
        photo.imageHeight = 20
        let photoId = try await a.send(photo, to: b.myKey)
        try await eventually("Foto bei Bob") { await at(b, a.myKey, photoId)?.hasImage == true }
        let photoFound = await at(b, a.myKey, photoId)
        let photoAtB = try XCTUnwrap(photoFound)
        XCTAssertNil(photoAtB.media)
        let forwarded = try await b.forwardMedia(photoAtB, to: a.myKey)
        let forwardedId = try XCTUnwrap(forwarded)
        try await eventually("weitergeleitetes Foto bei Ada") { await at(a, b.myKey, forwardedId)?.hasImage == true }
        let forwardedAtA = await at(a, b.myKey, forwardedId)
        XCTAssertEqual(forwardedAtA?.forwarded, true)
        XCTAssertNil(forwardedAtA?.media)
        let forwardedAtB = await at(b, a.myKey, forwardedId)
        XCTAssertNil(forwardedAtB?.media)

        // Einmal-Foto: Bob öffnet, Inhalt weg, Ada sieht „geöffnet“.
        let onceId = try await a.sendViewOncePhoto(jpeg: jpeg, width: 10, height: 20, to: b.myKey)
        try await eventually("Einmal-Foto bei Bob") { await at(b, a.myKey, onceId)?.media?.viewOnce?.kind == .photo }
        let onceAtB = await at(b, a.myKey, onceId)
        let once = try XCTUnwrap(onceAtB)
        XCTAssertEqual(once.text, "", "kein Hinweistext für Ältere")
        XCTAssertFalse(once.hasImage)
        let onceContent = await b.viewOnceContent(of: once)
        XCTAssertEqual(onceContent, jpeg)
        await b.consumeViewOnce(once)
        let gone = await b.viewOnceContent(of: once)
        XCTAssertNil(gone)
        try await eventually("Einmal-Foto geöffnet bei Ada") { await at(a, b.myKey, onceId)?.media?.opened == true }

        // Kontakt und Termin.
        let vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Erika Musterfrau\r\nTEL;TYPE=CELL:+49 170 1234567\r\nEND:VCARD\r\n"
        let cardId = try await a.sendContacts(vcard: vcard, to: b.myKey)
        try await eventually("Kontakt bei Bob") { await at(b, a.myKey, cardId)?.media?.card?.vcard == vcard }
        let card = await at(b, a.myKey, cardId)
        XCTAssertEqual(card?.text, "Erika Musterfrau")
        let event = Cards.Event(title: "Grillen", start: Date(timeIntervalSince1970: 1_791_090_000), end: Date(timeIntervalSince1970: 1_791_097_200),
                                location: "Garten")
        let eventId = try await a.sendEvent(event, to: b.myKey)
        try await eventually("Termin bei Bob") { await at(b, a.myKey, eventId)?.media?.card?.ics != nil }
        let received = await at(b, a.myKey, eventId)
        XCTAssertEqual(received?.text, "Grillen")
        XCTAssertEqual(Cards.singleEvent(received?.media?.card?.ics ?? "")?.location, "Garten")

        // Bitte um den Live-Standort: Bob lehnt ab.
        var check = await a.checkLocationRequest(in: b.myKey)
        XCTAssertEqual(check, .ok)
        let requestId = try await a.requestLiveLocation(in: b.myKey)
        check = await a.checkLocationRequest(in: b.myKey)
        XCTAssertEqual(check, .alreadyOpen(id: requestId), "höchstens eine offene Bitte je Chat")
        try await eventually("Bitte bei Bob") { await at(b, a.myKey, requestId)?.media?.locationRequest != nil }
        await b.declineLocationRequest(requestId, in: a.myKey)
        try await eventually("abgelehnt bei Ada") { await at(a, b.myKey, requestId)?.media?.locationRequest?.answer == MessageMedia.LocationRequest.declined }

        // Live-Standort: Aktualisierung, dann Ende.
        let liveId = try await b.sendLocation(lat: 52.52, lon: 13.405, accuracy: 5, to: a.myKey, liveForMs: 15 * 60_000)
        try await eventually("Live-Standort bei Ada") { await at(a, b.myKey, liveId)?.media?.location?.isLive == true }
        check = await a.checkLocationRequest(in: b.myKey)
        XCTAssertEqual(check, .alreadySharing)
        await b.updateLiveLocation(liveId, in: a.myKey, lat: 52.53, lon: 13.41, accuracy: 7)
        try await eventually("neue Position bei Ada") { await at(a, b.myKey, liveId)?.media?.location?.lat == 52.53 }
        let active = await b.activeLiveLocations()
        XCTAssertEqual(active.map(\.messageId), [liveId])
        // Live-Karte: Bob sieht seine eigene Freigabe, Ada die von Bob mit der neuesten Position.
        let mine = await b.liveLocations()
        XCTAssertEqual(mine.map(\.messageId), [liveId])
        XCTAssertEqual(mine.first?.who, b.myKey)
        XCTAssertEqual(mine.first?.outgoing, true)
        let theirs = await a.liveLocations()
        XCTAssertEqual(theirs.map(\.who), [b.myKey])
        XCTAssertEqual(theirs.first?.location.lat, 52.53)
        await b.stopLiveLocation(liveId, in: a.myKey)
        try await eventually("beendet bei Ada") { await at(a, b.myKey, liveId)?.media?.location?.isActive(now: Store.now()) == false }
        let ended = await a.liveLocations()
        XCTAssertTrue(ended.isEmpty)
    }
    /// Dateien mit der Gegenstelle aus relay/ (Tests/Interop/peer.js: Manifest mit dem Codec wie kotlinx, Blöcke mit
    /// relay/src/gateway/media.js) in beide Richtungen – unabhängig von der Swift-Seite gebaut.
    func testFilesWithJsPeerOverLocalMeshNode() async throws {
        let peer = try JSPeer.start()
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let peerKey = ready.str("key")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(ready.int("port"))"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5)).unmetered()
        let me = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await me.setProfileName("iPhone (Swift)")
        await me.start()
        defer { Task { await me.stop() } }
        try await me.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [me.myKey]])
        _ = try await peer.waitFor("Tunnel") { $0.event == "link" }
        func message(_ id: String) async -> ChatMessage? { await me.messages(chat: peerKey).first { $0.id == id } }

        // Gegenstelle → Swift: drei Blöcke, automatisch geladen und entschlüsselt.
        let offered = try await peer.command(["cmd": "offerFile", "to": me.myKey, "id": "f-js-1", "size": 600_000, "name": "Plan.bin",
                                              "mime": "application/octet-stream", "text": "Von JS"])
        XCTAssertEqual(offered.int("chunks"), 3)
        try await eventually("Datei von JS geladen", timeout: 20) {
            guard let m = await message("f-js-1"), let url = await me.fileURL(of: m), let data = try? Data(contentsOf: url) else { return false }
            return Crypto.sha256(data).hex == offered.str("sha256")
        }
        let got = await message("f-js-1")
        XCTAssertEqual(got?.text, "Von JS")
        XCTAssertEqual(got?.media?.file?.name, "Plan.bin")

        // Lange Sprachnachricht als Datei (audioDurationMs oben, audio/ogg): eine Sprachnachricht, keine Musik.
        _ = try await peer.command(["cmd": "offerFile", "to": me.myKey, "id": "v-js-1", "size": 40_000, "name": "Sprachnachricht_20261010_1600.ogg",
                                    "mime": "audio/ogg", "durationMs": 245_000, "audioDurationMs": 245_000])
        try await eventually("Sprachdatei von JS") { await message("v-js-1")?.media?.voice?.durationMs == 245_000 }

        // Swift → Gegenstelle: die Gegenstelle lädt über FILE_QUERY/HAVE/REQUEST/CHUNK und prüft Prüfsummen und Tags.
        let content = Crypto.randomBytes(700_000)
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("an-js-\(UUID().uuidString).bin")
        try content.write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }
        let id = try await me.sendFile(FileDraft(url: source, name: "Für Anna.bin", mime: "application/octet-stream"), to: peerKey)
        _ = try await peer.waitFor("Angebot bei JS") { $0.event == "payload" && $0.str("type") == "msg" && $0.dict("fields").str("id") == id }
        let fetch = try await peer.command(["cmd": "fetchFile", "id": id])
        XCTAssertEqual(fetch.str("name"), "Für Anna.bin")
        let complete = try await peer.waitFor("Datei bei JS", timeout: 20) { $0.event == "file-complete" && $0.str("id") == fetch.str("fileId") }
        XCTAssertEqual(complete.str("sha256"), Crypto.sha256(content).hex)
    }
    /// Medien, Anhänge und Dateien bleiben nach dem Neuöffnen; Verwaistes räumt der Kern weg.
    func testStoreKeepsMediaAcrossReopen() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-media-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let path = dir.appendingPathComponent("db.sqlite").path
        let chat = String(repeating: "ab", count: 32)
        var store = try Store(path: path)
        store.insert(ChatMessage(id: "v1", chat: chat, outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 2, status: .delivered, read: false,
                                 replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        var media = MessageMedia()
        media.voice = .init(durationMs: 3006, waveform: Data([1, 2, 3]))
        media.file = .init(fileId: String(repeating: "0f", count: 16), name: "a.ogg", mime: "audio/ogg", size: 10)
        media.album = .init(id: "alb-1", index: 2, count: 3)
        store.setMedia(chat: chat, id: "v1", media)
        store.setAttachment(chat: chat, id: "v1", kind: "audio", Data([7, 7]))
        XCTAssertTrue(store.insertFile(Store.FileRow(fileId: String(repeating: "0f", count: 16), chat: chat, messageId: "v1", name: "a.ogg", mime: "audio/ogg",
                                                     size: 10, chunkSize: 262_144, chunkCount: 1, key: Data(count: 32), hashes: Data(count: 32), have: Data(),
                                                     haveCount: 0, complete: false, wanted: true, own: false, createdAt: 1)))
        store = try Store(path: path)
        XCTAssertEqual(store.message("v1", chat: chat)?.media, media)
        XCTAssertEqual(store.attachment(chat: chat, id: "v1", kind: "audio"), Data([7, 7]))
        XCTAssertEqual(store.albumMember(chat: chat, albumId: "alb-1", outgoing: false)?.index, 2)
        XCTAssertEqual(store.wantedIncompleteFiles(), [String(repeating: "0f", count: 16)])
        XCTAssertEqual(store.sweepOrphanedMedia(), [])
        store.removeMessages(chat: chat, ids: ["v1"])
        XCTAssertEqual(store.sweepOrphanedMedia(), [String(repeating: "0f", count: 16)])
        XCTAssertNil(store.attachment(chat: chat, id: "v1", kind: "audio"))
    }
}
