import Foundation
import XCTest
@testable import MeshUpCore

/// Nachladen zwischen zwei echten Kernen desselben Kontos über einen Speicher-Strom (als WLAN): Das Zweitgerät hat Fotos nur als
/// Vorschau und Sprachnachrichten ohne Ton (wie nach einer Kopplung mit „Texte und Vorschaubildern“) – [FullMediaFetch] holt sie
/// vom Hauptgerät, das mit dem echten FETCH-Dienst antwortet. Hat das Hauptgerät nichts davon, antwortet es DONE und das
/// Zweitgerät merkt es sich; fremde Geräte und der Mesh-Node bekommen nichts.
final class MediaFetchFlowTests: XCTestCase {
    struct Device {
        let keys: KeyPair
        let core: Messenger
        var key: String { keys.publicKey.hex }
    }

    private var main: Device!
    private var tablet: Device!
    private let chat = KeyPair.generate().publicKey.hex
    private let fast = PairTimeouts(info: 2, confirm: 5, stall: 5, resend: 1, stage: 5, finish: 2, direct: 1)

    override func setUp() async throws {
        let a = KeyPair.generate()
        main = Device(keys: a, core: try Messenger(identity: a, mailboxSecret: Crypto.randomBytes(32),
                                                   configuration: MessengerConfiguration(databasePath: nil, nodes: [])))
        let d = KeyPair.generate()
        tablet = Device(keys: d, core: try Messenger(identity: d, account: a.publicKey.hex, mailboxSecret: Crypto.randomBytes(32),
                                                     configuration: MessengerConfiguration(databasePath: nil, nodes: [])))
        await main.core.ensureOwnList()
        let proof = try DeviceListBody.proof(deviceKeys: d, account: a.publicKey)
        let added = await main.core.addOwnDevice(key: d.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = try XCTUnwrap(added)
        await tablet.core.adoptOwnList(list)
    }

    override func tearDown() async throws {
        await main?.core.stop()
        await tablet?.core.stop()
    }

    private struct WaitTimeout: Error {}

    private func waitFor(_ what: String, timeout: TimeInterval = 20, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw WaitTimeout()
    }

    /// Beide Engines über einen Speicher-Strom verbinden – als WLAN (direkt) bzw. wie über den Mesh-Node.
    private func link(_ a: Messenger, _ b: Messenger, kind: TransportKind = .lan) async {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: kind, initiator: true)
        async let two = eb.accept(stream: y, kind: kind, initiator: false)
        _ = await (one, two)
    }

    private func message(_ id: String, outgoing: Bool = false) -> ChatMessage {
        ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: "", sentAt: 10, receivedAt: 10, status: .sent, read: true,
                    replyTo: nil, expiresAt: 0, edited: false, deleted: false)
    }

    private var voiceMedia: MessageMedia {
        var m = MessageMedia()
        m.voice = MessageMedia.Voice(durationMs: 2100, waveform: Data([1, 5, 9]))
        return m
    }

    /// Foto [id]: am Hauptgerät in voller Größe ([full], sonst gar nicht), am Zweitgerät als Vorschau, zum Nachladen gemerkt.
    private func photo(_ id: String, full: Data?, preview: Data) {
        main.core.store.insert(message(id))
        if let full { main.core.store.setImage(chat: chat, id: id, data: full, width: 1600, height: 1200) }
        tablet.core.store.insert(message(id))
        tablet.core.store.setImage(chat: chat, id: id, data: preview, width: 1600, height: 1200)
        tablet.core.store.notePairMissing(chat: chat, id: id, kind: GapRules.Kind.image, at: 1)
    }

    /// Sprachnachricht [id]: am Hauptgerät mit Ton, am Zweitgerät ohne, zum Nachladen gemerkt.
    private func voice(_ id: String, audio: Data) {
        for d in [main!, tablet!] {
            d.core.store.insert(message(id, outgoing: true))
            d.core.store.setMedia(chat: chat, id: id, voiceMedia)
        }
        main.core.store.setAttachment(chat: chat, id: id, kind: "audio", audio)
        tablet.core.store.notePairMissing(chat: chat, id: id, kind: GapRules.Kind.voice, at: 1)
    }

    private func startLinked(kind: TransportKind = .lan) async {
        await main.core.start()
        await tablet.core.start()
        await link(main.core, tablet.core, kind: kind)
    }

    func testFetchFillsPhotosAndVoiceFromTheMainDevice() async throws {
        let full = try FetchVectorTests.jpeg(width: 1600, height: 1200)
        let preview = try FetchVectorTests.jpeg(width: 32, height: 24)
        let audio = Data((0..<40_000).map { UInt8(truncatingIfNeeded: $0 &* 31) })
        photo("p1", full: full, preview: preview)
        voice("v1", audio: audio)
        await startLinked()
        let missing = await tablet.core.missingFullMedia()
        XCTAssertEqual(missing, 2)
        let direct = await tablet.core.primaryDirectlyLinked()
        XCTAssertTrue(direct)

        let fetch = FullMediaFetch(messenger: tablet.core, timeouts: fast)
        fetch.start()
        XCTAssertEqual(fetch.state?.running, true)
        await fetch.wait()
        XCTAssertEqual(fetch.state, FullMediaFetch.State(running: false, applied: 2))
        XCTAssertEqual(tablet.core.store.image(chat: chat, id: "p1"), full, "Foto in voller Größe statt der Vorschau")
        XCTAssertEqual(tablet.core.store.message("p1", chat: chat)?.imageWidth, 1600)
        XCTAssertEqual(tablet.core.store.attachment(chat: chat, id: "v1", kind: "audio"), audio, "Sprachnachricht mit Ton")
        XCTAssertEqual(tablet.core.store.pairMissingCount(), 0)
        let after = await tablet.core.missingFullMedia()
        XCTAssertEqual(after, 0)
        // Am Hauptgerät ist der Dienst danach weg (samt Datei).
        try await waitFor("Dienst beendet") { await main.core.pairings.fetch(tablet.key) == nil }
        let own = await tablet.core.pairings
        XCTAssertNil(own.fetch(main.key))
    }

    func testWithoutTheFilesTheMainDeviceAnswersDoneAndItIsRemembered() async throws {
        let preview = try FetchVectorTests.jpeg(width: 32, height: 24)
        photo("p2", full: nil, preview: preview)
        await startLinked()
        let fetch = FullMediaFetch(messenger: tablet.core, timeouts: fast)
        fetch.start()
        await fetch.wait()
        XCTAssertEqual(fetch.state, FullMediaFetch.State(running: false, applied: 0))
        XCTAssertEqual(tablet.core.store.image(chat: chat, id: "p2"), preview)
        // Fehlt weiter, gilt beim Hauptgerät aber als „nicht verfügbar“: nicht mehr zählen, nicht wieder anfragen – ein anderes
        // Gerät würde gefragt.
        XCTAssertEqual(tablet.core.store.pairMissingCount(), 1)
        let missing = await tablet.core.missingFullMedia()
        XCTAssertEqual(missing, 0)
        XCTAssertTrue(tablet.core.store.pairMissing(device: main.key, now: Store.now()).isEmpty)
        XCTAssertEqual(tablet.core.store.pairMissing(device: String(repeating: "e", count: 64), now: Store.now()).map(\.id), ["p2"])
        // Nach der Wartezeit zählt es wieder.
        XCTAssertEqual(tablet.core.store.pairMissingCount(device: main.key, now: Store.now() + UnavailableMedia.retryMs), 1)
    }

    func testOverTheMeshNodeNothingIsAsked() async throws {
        photo("p3", full: try FetchVectorTests.jpeg(width: 64, height: 48), preview: try FetchVectorTests.jpeg(width: 8, height: 6))
        await startLinked(kind: .relay)
        let direct = await tablet.core.primaryDirectlyLinked()
        XCTAssertFalse(direct)
        let fetch = FullMediaFetch(messenger: tablet.core, timeouts: fast)
        fetch.start()
        await fetch.wait()
        XCTAssertEqual(fetch.state?.reason, PairProtocol.Reason.relayOnly)
        XCTAssertEqual(tablet.core.store.pairMissingCount(device: main.key, now: Store.now()), 1, "nichts als „nicht verfügbar“ gemerkt")
    }

    func testWithoutAConnectionItSaysUnreachable() async throws {
        photo("p4", full: nil, preview: try FetchVectorTests.jpeg(width: 8, height: 6))
        let fetch = FullMediaFetch(messenger: tablet.core, timeouts: fast)
        fetch.start()
        await fetch.wait()
        XCTAssertEqual(fetch.state?.reason, PairOutgoing.unreachable)
    }

    /// Nur eigene Geräte: Ein fremdes Gerät bekommt auf FETCH ein CANCEL (FAILED).
    func testAStrangerGetsNothing() async throws {
        photo("p5", full: try FetchVectorTests.jpeg(width: 64, height: 48), preview: try FetchVectorTests.jpeg(width: 8, height: 6))
        let s = KeyPair.generate()
        let stranger = try Messenger(identity: s, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await main.core.start()
        await stranger.start()
        await link(main.core, stranger)
        let hooks = NoHooks()
        let fetch = MediaFetch(peer: main.key, link: stranger.moveLink(main.key), ids: ["p5"], hooks: hooks, timeouts: fast)
        let strangerPairings = await stranger.pairings
        XCTAssertTrue(strangerPairings.addFetch(main.key, fetch))
        let result = await fetch.run()
        XCTAssertEqual(result, .failed(reason: PairProtocol.Reason.failed, fromPeer: true))
        XCTAssertFalse(hooks.opened)
        await stranger.stop()
    }

    final class NoHooks: MediaFetchHooks, @unchecked Sendable {
        private let lock = NSLock()
        private var _opened = false
        var opened: Bool { lock.withLock { _opened } }
        func openSink(_ offer: PairOffer) throws -> PairSink {
            lock.withLock { _opened = true }
            throw PairFailure(PairProtocol.Reason.failed)
        }

        func apply() async throws -> Int { 0 }
        func discard() {}
        func progress(received: Int64, total: Int64) {}
    }
}
