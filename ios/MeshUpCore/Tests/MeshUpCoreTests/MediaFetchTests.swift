import Foundation
import XCTest
@testable import MeshUpCore

/// Nachladen in voller Größe (MediaFetchTest der App): Zweitgerät und Hauptgerät über eine Verbindung im Speicher – mit Datei,
/// ohne passende Dateien, nur über den Mesh-Node, höchstens eine Runde je FETCH. Dazu, was das gefragte Gerät nicht hatte
/// (UnavailableMediaTest der App, hier in `pair_missing`).
final class MediaFetchTests: XCTestCase {
    /// Kurz, aber nicht zu knapp: unter starker Last (volle Suite neben Builds) liefen die knapperen Grenzen ab.
    private let fast = PairTimeouts(info: 4, confirm: 6, stall: 6, resend: 1, stage: 6, finish: 3, direct: 0.6)
    private let primaryKey = String(repeating: "a", count: 64)
    private let deviceKey = String(repeating: "b", count: 64)

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("media-fetch-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: d) }
        return d
    }

    /// Eine Runde zwischen beiden Seiten; das Hauptgerät beginnt mit dem FETCH (wie serveFetch).
    final class Run: @unchecked Sendable, MediaFetchHooks, MediaServeHooks {
        let data: Data?
        let fetchDirect: Bool
        let serveDirect: Bool
        let ids: [String]
        let serveFile: URL
        let fetchFile: URL
        let timeouts: PairTimeouts
        let primaryKey: String
        let deviceKey: String
        private let lock = NSLock()
        private var _requested: [String] = []
        private var _applied: Data?
        private var _opened = false
        private var _discarded = false
        private var _serve: MediaServe?
        var fetch: MediaFetch!

        var requested: [String] { lock.withLock { _requested } }
        var applied: Data? { lock.withLock { _applied } }
        var opened: Bool { lock.withLock { _opened } }
        var discarded: Bool { lock.withLock { _discarded } }
        var serve: MediaServe? { lock.withLock { _serve } }

        init(dir: URL, timeouts: PairTimeouts, primaryKey: String, deviceKey: String, data: Data? = Crypto.randomBytes(PairProtocol.minBlock + 70_000),
             fetchDirect: Bool = true, serveDirect: Bool = true, ids: [String] = ["m1", "m2", "m3"]) {
            self.data = data
            self.fetchDirect = fetchDirect
            self.serveDirect = serveDirect
            self.ids = ids
            serveFile = dir.appendingPathComponent("out.meshup")
            fetchFile = dir.appendingPathComponent("in.meshup")
            self.timeouts = timeouts
            self.primaryKey = primaryKey
            self.deviceKey = deviceKey
        }

        struct ToPrimary: PairLink {
            let run: Run
            func send(_ message: PairMessage) async -> Bool {
                if message.t == PairProtocol.Kind.fetch {
                    let s = MediaServe(peer: run.deviceKey, link: ToDevice(run: run), request: message, hooks: run, timeouts: run.timeouts)
                    run.lock.withLock { run._serve = s }
                } else {
                    run.serve?.deliver(.message(peer: run.deviceKey, message))
                }
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool { false }
            func isDirect() async -> Bool { run.fetchDirect }
        }

        struct ToDevice: PairLink {
            let run: Run
            func send(_ message: PairMessage) async -> Bool {
                run.fetch.deliver(.message(peer: run.primaryKey, message))
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool {
                run.fetch.deliver(.data(peer: run.primaryKey, offset: offset, bytes: bytes))
                return true
            }

            func isDirect() async -> Bool { run.serveDirect }
        }

        // MediaServeHooks
        func prepare(_ ids: [String]) async throws -> PairArchive? {
            lock.withLock { _requested = ids }
            guard let data else { return nil }
            try data.write(to: serveFile)
            return try FileArchive(serveFile, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize), createdAt: 1)
        }

        func release(_ archive: PairArchive) {
            archive.close()
            try? FileManager.default.removeItem(at: serveFile)
        }

        // MediaFetchHooks
        func openSink(_ offer: PairOffer) throws -> PairSink {
            lock.withLock { _opened = true }
            return try FileSink(fetchFile, start: 0)
        }

        func apply() async throws -> Int {
            let d = try Data(contentsOf: fetchFile)
            lock.withLock { _applied = d }
            return ids.count
        }

        func discard() {
            lock.withLock { _discarded = true }
            try? FileManager.default.removeItem(at: fetchFile)
        }

        func progress(received: Int64, total: Int64) {}

        func go() async -> (MediaFetchState, MediaServeState?) {
            fetch = MediaFetch(peer: primaryKey, link: ToPrimary(run: self), ids: ids, hooks: self, timeouts: timeouts)
            let f = Task { await self.fetch.run() }
            // Der Dienst am Hauptgerät startet erst mit dem FETCH.
            var served: Task<MediaServeState, Never>?
            let deadline = Date().addingTimeInterval(10)
            while Date() < deadline {
                if let s = serve {
                    served = Task { await s.run() }
                    break
                }
                if fetch.state != .requesting { break }
                try? await Task.sleep(nanoseconds: 5_000_000)
            }
            let first = await f.value
            return (first, await served?.value)
        }
    }

    private func round(data: Data?? = nil, fetchDirect: Bool = true, serveDirect: Bool = true, ids: [String] = ["m1", "m2", "m3"]) throws -> Run {
        let dir = try tempDir()
        if let data {
            return Run(dir: dir, timeouts: fast, primaryKey: primaryKey, deviceKey: deviceKey, data: data, fetchDirect: fetchDirect, serveDirect: serveDirect, ids: ids)
        }
        return Run(dir: dir, timeouts: fast, primaryKey: primaryKey, deviceKey: deviceKey, fetchDirect: fetchDirect, serveDirect: serveDirect, ids: ids)
    }

    func testPhotosAndVoiceComeInFullSize() async throws {
        let r = try round()
        let (f, s) = await r.go()
        XCTAssertEqual(f, .done(applied: 3))
        XCTAssertEqual(s, .done(size: Int64(try XCTUnwrap(r.data).count)))
        XCTAssertEqual(r.requested, ["m1", "m2", "m3"])
        XCTAssertEqual(r.applied, r.data)
        // Die Datei der Runde ist danach auf beiden Seiten weg.
        XCTAssertTrue(r.discarded)
        XCTAssertFalse(FileManager.default.fileExists(atPath: r.fetchFile.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: r.serveFile.path))
    }

    func testNothingThereEndsWithoutATransfer() async throws {
        let r = try round(data: .some(nil))
        let (f, s) = await r.go()
        XCTAssertEqual(f, .done(applied: 0))
        XCTAssertEqual(s, .done(size: 0))
        XCTAssertFalse(r.opened)
    }

    func testNeverOverTheMeshNode() async throws {
        // Das Zweitgerät fragt über den Mesh-Node gar nicht erst an …
        let (f, _) = await (try round(fetchDirect: false)).go()
        XCTAssertEqual(f, .failed(reason: PairProtocol.Reason.relayOnly, fromPeer: false))
        // … und das Hauptgerät liefert über den Mesh-Node nicht.
        let (f2, s2) = await (try round(serveDirect: false)).go()
        XCTAssertEqual(f2, .failed(reason: PairProtocol.Reason.relayOnly, fromPeer: true))
        XCTAssertEqual(s2, .failed(reason: PairProtocol.Reason.relayOnly, fromPeer: false))
    }

    func testOneRoundHasAtMostTheLimit() async throws {
        let r = try round(ids: (1...250).map { "m\($0)" })
        let (f, _) = await r.go()
        guard case .done = f else { return XCTFail("\(f)") }
        XCTAssertEqual(r.requested.count, PairProtocol.fetchMax)
    }

    // ---------------------------------------------------------------- nicht verfügbar (UnavailableMediaTest der App)

    private let now: Int64 = 1_800_000_000_000
    private let day: Int64 = 24 * 3600_000

    private func store(_ ids: [String], path: String? = nil) throws -> (Store, String) {
        let s = try Store(path: path)
        let chat = String(repeating: "c", count: 64)
        for (i, id) in ids.enumerated() {
            s.insert(ChatMessage(id: id, chat: chat, outgoing: false, kind: .text, text: "", sentAt: Int64(i), receivedAt: Int64(i), status: .sent,
                                 read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
            s.notePairMissing(chat: chat, id: id, kind: GapRules.Kind.image, at: 1)
        }
        return (s, chat)
    }

    private func items(_ chat: String, _ ids: [String]) -> [Store.PairMissing] {
        ids.map { Store.PairMissing(chat: chat, id: $0, kind: GapRules.Kind.image) }
    }

    private func asked(_ s: Store, _ device: String, _ at: Int64) -> [String] { s.pairMissing(device: device, now: at).map(\.id).sorted() }

    func testWhatThePrimaryLackedIsNotAskedForAgainUntilTheRetry() throws {
        let newPrimary = String(repeating: "d", count: 64)
        let (s, chat) = try store(["m1", "m2", "m3"])
        XCTAssertTrue(s.notePairUnavailable(items(chat, ["m1", "m2"]), device: primaryKey, at: now))
        XCTAssertEqual(asked(s, primaryKey, now + day), ["m3"])
        XCTAssertEqual(s.pairMissingCount(device: primaryKey, now: now + day), 1)
        // Nach der Wartezeit wieder versuchen (vielleicht hat das Hauptgerät sie inzwischen).
        XCTAssertEqual(asked(s, primaryKey, now + UnavailableMedia.retryMs), ["m1", "m2", "m3"])
        // Ein anderes Gerät (etwa ein neues Hauptgerät) wird sofort gefragt.
        XCTAssertEqual(asked(s, newPrimary, now + day), ["m1", "m2", "m3"])
        XCTAssertEqual(s.pairMissingCount(device: newPrimary, now: now + day), 3)
        // Die Regel selbst.
        XCTAssertTrue(UnavailableMedia.blocked(device: primaryKey, since: now, asked: primaryKey, now: now))
        XCTAssertFalse(UnavailableMedia.blocked(device: primaryKey, since: now, asked: primaryKey, now: now - 1), "Uhr zurückgestellt")
        XCTAssertFalse(UnavailableMedia.blocked(device: nil, since: 0, asked: primaryKey, now: now))
    }

    func testItSurvivesARestart() throws {
        let path = try tempDir().appendingPathComponent("db.sqlite").path
        do {
            let (s, chat) = try store(["m1", "m2"], path: path)
            s.notePairUnavailable(items(chat, ["m1"]), device: primaryKey, at: now)
        }
        let again = try Store(path: path)
        XCTAssertEqual(asked(again, primaryKey, now + 1), ["m2"])
    }

    func testPruningDropsWhatIsNoLongerMissingAndWhatIsDueForARetry() throws {
        let (s, chat) = try store(["m1", "m2", "m3"])
        s.notePairUnavailable(items(chat, ["m1", "m2"]), device: primaryKey, at: now)
        s.notePairUnavailable(items(chat, ["m3"]), device: primaryKey, at: now - UnavailableMedia.retryMs)
        // m2 ist inzwischen da.
        s.clearPairMissing(chat: chat, id: "m2")
        XCTAssertTrue(s.prunePairUnavailable(now: now))
        let marked = try s.db.query("SELECT id FROM pair_missing WHERE unavailable_device IS NOT NULL").compactMap { $0.text("id") }
        XCTAssertEqual(marked, ["m1"])
        XCTAssertFalse(s.prunePairUnavailable(now: now))
        // Dasselbe noch einmal zur selben Zeit ändert nichts.
        XCTAssertFalse(s.notePairUnavailable(items(chat, ["m1"]), device: primaryKey, at: now))
        // Gelöschte Nachrichten fehlen nicht mehr.
        try s.db.execute("UPDATE messages SET deleted = 1 WHERE id = 'm1'")
        XCTAssertEqual(s.pairMissingCount(device: primaryKey, now: now), 1)
        XCTAssertEqual(s.pairMissingCount(), 1)
    }

    func testItKeepsAtMostSoMany() throws {
        let ids = (1...15).map { "m\($0)" }
        let (s, chat) = try store(ids)
        s.notePairUnavailable(items(chat, ids), device: primaryKey, at: now, maxEntries: 10)
        let marked = Set(try s.db.query("SELECT id FROM pair_missing WHERE unavailable_device IS NOT NULL").compactMap { $0.text("id") })
        XCTAssertEqual(marked.count, 10)
        XCTAssertFalse(marked.contains("m1"))
        XCTAssertTrue(marked.contains("m15"))
    }
}
