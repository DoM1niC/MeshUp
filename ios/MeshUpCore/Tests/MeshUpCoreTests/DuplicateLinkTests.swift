import Foundation
import XCTest
@testable import MeshUpCore

/// Doppelte Verbindungen zum selben Gerät (MeshEngine.probeRivals/register) über Speicher-Ströme, ohne Node: Die Gegenseite ist
/// ein bloßer SecureLink, der nur tut, was der Test sagt.
final class DuplicateLinkTests: XCTestCase {
    private func messenger() async throws -> Messenger {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.start()
        return m
    }

    /// Verbindung zwischen [engine] und der Gegenseite [remote]; liefert, was accept meldet, und das Ende der Gegenseite.
    private func connect(_ engine: MeshEngine, engineInitiates: Bool, remote: KeyPair,
                         hello: Hello = Hello(name: "Gegenseite")) async throws -> (String?, SecureLink) {
        let (a, b) = MemoryStream.pair()
        async let accepted = engine.accept(stream: a, kind: .relay, initiator: engineInitiates)
        let link = try await SecureLink.handshake(stream: b, identity: remote, hello: hello, initiator: !engineInitiates)
        return (await accepted, link)
    }

    /// Bis ein Frame vom Typ [type] kommt (andere überspringen); nil = keiner binnen [timeout] Sekunden.
    private func next(_ type: UInt8, on link: SecureLink, timeout: TimeInterval = 5) async -> (type: UInt8, body: Data)? {
        let reader = Task { () -> (type: UInt8, body: Data)? in
            while let frame = try? await link.receive() {
                if frame.type == type { return frame }
            }
            return nil
        }
        let timer = Task {
            try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
            reader.cancel()
            link.close()
        }
        defer { timer.cancel() }
        return await reader.value
    }

    /// stop(), während eine neue Verbindung noch prüft, ob die bestehende lebt: Die neue wird nicht mehr eingetragen. Sonst bliebe
    /// sie nach dem Stopp offen (stop() schließt nur eingetragene), und die Gegenseite hielte sie für eine lebende Verbindung.
    func testStopDuringProbeRegistersNothing() async throws {
        let me = try await messenger()
        let engine = await me.engine
        let remote = KeyPair.generate()
        let remoteKey = remote.publicKey.hex
        // Die bestehende gewinnt nach der Regel (ihr Initiator hat den kleineren Schlüssel) – die neue prüft sie also erst.
        let oldByMe = me.myKey < remoteKey
        let (accepted, old) = try await connect(engine, engineInitiates: oldByMe, remote: remote)
        XCTAssertEqual(accepted, remoteKey)

        let (a, b) = MemoryStream.pair()
        let pending = Task { await engine.accept(stream: a, kind: .relay, initiator: !oldByMe) }
        let new = try await SecureLink.handshake(stream: b, identity: remote, hello: Hello(name: "Gegenseite"), initiator: oldByMe)
        // Das PING der Probe kommt über die alte; die Gegenseite antwortet nicht.
        let ping = await next(FrameType.ping, on: old)
        XCTAssertNotNil(ping, "keine Probe über die bestehende Verbindung")
        await engine.stop()
        let result = await pending.value
        XCTAssertNil(result, "nach stop() eingetragen")
        let linked = await engine.linkedKeys
        XCTAssertTrue(linked.isEmpty)
        withExtendedLifetime(new) {}
        await me.stop()
    }

    /// Löst eine neue Verbindung die bestehende ab, fragt der Kern wartende Dateien über die neue noch einmal an: Die Antwort auf
    /// die erste FILE_QUERY ging mit der alten verloren (onFilePeerUp der App).
    func testReplacingLinkQueriesWantedFilesAgain() async throws {
        let me = try await messenger()
        let remote = KeyPair.generate()
        let remoteKey = remote.publicKey.hex
        let fileId = Crypto.randomBytes(16).hex
        // Eine empfangene Nachricht mit Datei, die noch fehlt (ohne Nachricht räumte der Kern die Datei als verwaist weg).
        _ = me.store.insert(ChatMessage(id: "m-1", chat: remoteKey, outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 2, status: .delivered,
                                        read: false, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        var media = MessageMedia()
        media.file = .init(fileId: fileId, name: "Plan.bin", mime: "application/octet-stream", size: 10)
        me.store.setMedia(chat: remoteKey, id: "m-1", media)
        XCTAssertTrue(me.store.insertFile(Store.FileRow(
            fileId: fileId, chat: remoteKey, messageId: "m-1", name: "Plan.bin", mime: "application/octet-stream", size: 10, chunkSize: 262_144,
            chunkCount: 1, key: Data(count: 32), hashes: Data(count: 32), have: Data(), haveCount: 0, complete: false, wanted: true, own: false,
            createdAt: 1)))
        // Beide Male verbindet die Gegenseite: gleiche Richtung, die neuere gewinnt – ohne Probe.
        let (first, old) = try await connect(await me.engine, engineInitiates: false, remote: remote)
        XCTAssertEqual(first, remoteKey)
        let asked = await next(FrameType.fileQuery, on: old)
        XCTAssertNotNil(asked, "keine FILE_QUERY über die erste Verbindung")
        let (second, new) = try await connect(await me.engine, engineInitiates: false, remote: remote)
        XCTAssertEqual(second, remoteKey)
        let again = await next(FrameType.fileQuery, on: new)
        XCTAssertNotNil(again, "keine FILE_QUERY über die neue Verbindung")
        if let again { XCTAssertEqual(FileFrames.unpackQuery(again.body), [fileId]) }
        await me.stop()
    }

    /// Löst eine neue Verbindung die bestehende ab und nennt ihr Hello eine neuere Geräteliste, fragt der Kern sie über die neue an
    /// (DeviceLists.linkUp der App läuft je Verbindung) – nicht nur bei einem ganz neu verbundenen Gerät.
    func testReplacingLinkRequestsNewerDeviceList() async throws {
        let me = try await messenger()
        let remote = KeyPair.generate()
        let remoteKey = remote.publicKey.hex
        me.store.upsert(Contact(key: remoteKey, name: "Bea", saved: true, createdAt: 1))
        var plain = Hello(name: "Gegenseite", features: Messenger.featureDeviceLists)
        plain.devices = 0
        let (first, old) = try await connect(await me.engine, engineInitiates: false, remote: remote, hello: plain)
        XCTAssertEqual(first, remoteKey)
        var newer = plain
        newer.devices = 3
        let (second, new) = try await connect(await me.engine, engineInitiates: false, remote: remote, hello: newer)
        XCTAssertEqual(second, remoteKey)
        let asked = await next(Messenger.deviceFrameRequest, on: new)
        XCTAssertNotNil(asked, "keine DEVICES_REQUEST über die neue Verbindung")
        withExtendedLifetime(old) {}
        await me.stop()
    }
}
