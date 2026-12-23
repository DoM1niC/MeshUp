import Foundation
import XCTest
@testable import MeshUpCore

/// Backup der Android-App wiederherstellen (Backup/AccountBackup.swift → Devices/Room/AndroidMoveImport.swift): was ankommt, was
/// abgelehnt wird, und dass bei einem Fehler das bisherige Konto unberührt bleibt.
final class AndroidBackupTests: XCTestCase {
    private var fixtures = [AndroidBackupFixture]()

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

    func testChatsContactsAndSettings() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea", ["alias": .text("Bea B."), "verified": .int(1), "lastSeen": .int(1000)])
        let dora = try f.contact("Dora", saved: false, ["blocked": .int(1)])
        let carl = try f.contact("Carl", saved: false)
        try f.insert("peer_nodes", ["key": .text(bea), "nodes": .text("wss://a.example, wss://b.example"), "mailboxes": .text("[]")])
        try f.direct(bea, ["pinned": .int(1), "muted": .int(1), "draft": .text("Für @Bea"),
                           "draftMentions": .text("[{\"id\":\"\(bea)\",\"start\":4,\"length\":4}]"), "disappearingMs": .int(86_400_000), "locked": .int(1)])
        let photo = Data((0..<5000).map { UInt8($0 % 256) }), voice = Data("OggS-Sprachnachricht".utf8)
        f.files = [("media/m2.jpg", photo), ("media/m8.jpg", photo), ("voice/m3.ogg", voice)]
        try f.message("m1", in: bea, from: bea, text: "Hallo", ["starredAt": .int(5)])
        try f.message("m2", in: bea, from: bea, kind: 1, text: "Foto", ["mediaPath": AndroidBackupFixture.path("media/m2.jpg"), "mediaWidth": .int(2), "mediaHeight": .int(3)])
        try f.message("m3", in: bea, from: bea, kind: 3, ["mediaPath": AndroidBackupFixture.path("voice/m3.ogg"), "mediaDuration": .int(1500),
                                                          "waveform": .blob(Data([1, 200, 3])), "played": .int(1)])
        try f.message("m4", in: bea, from: bea, kind: 2, text: "Bea hat dich als Kontakt hinzugefügt")
        try f.message("m5", in: bea, from: bea, kind: 6, ["latitude": .text("52.520008"), "longitude": .text("13.404954"), "liveUntil": .int(0)])
        try f.message("m6", in: bea, from: bea, kind: 7, text: "Essen?")
        try f.insert("polls", ["messageId": .text("m6"), "options": .text("[\"Pizza\",\"Pasta\"]"), "multiple": .int(0), "endsAt": .int(0), "closedAt": .int(0)])
        try f.insert("poll_votes", ["messageId": .text("m6"), "voterKey": .text(bea), "choices": .text("1"), "at": .int(61)])
        try f.message("m7", in: bea, from: bea, kind: 5, text: "Bericht.pdf")
        try f.message("m8", in: bea, from: bea, kind: 1, ["viewOnce": .int(1), "mediaPath": AndroidBackupFixture.path("media/m8.jpg"), "mediaWidth": .int(2)])
        try f.message("m9", in: bea, from: bea, kind: 1, ["viewOnce": .int(1), "viewedAt": .int(9)])
        try f.message("m10", in: bea, from: nil, text: "Antwort im Thread", ["threadRootId": .text("m1"), "forwarded": .int(1), "status": .int(3)])
        try f.insert("reactions", ["messageId": .text("m1"), "reactorKey": .text(bea), "emoji": .text("👍"), "at": .int(11)])
        try f.insert("receipts", ["messageId": .text("m10"), "recipientKey": .text(bea), "sentAt": .int(1), "deliveredAt": .int(2), "readAt": .int(3)])

        for (_, t) in try await f.bothWays() {
            XCTAssertTrue(t.restored.fromAndroid)
            XCTAssertEqual(t.restored.contacts, 2, "Bea (Chat) und Dora (blockiert), nicht Carl")
            XCTAssertEqual(t.restored.messages, 10)
            XCTAssertEqual(t.restored.skipped, 0)
            XCTAssertEqual(try t.secrets.read(IdentityStore.identityName), f.account.privateKey)
            XCTAssertNil(try t.secrets.read(IdentityStore.mailboxSecretName), "eigenes Postfach neu – mit dem alten Geheimnis teilten es sich zwei Geräte")
            let store = t.store
            XCTAssertEqual(store.setting("devices.takeover"), "1", "stellt die eigene Geräteliste neu aus")
            XCTAssertEqual(store.setting("profile.name"), "Anna")
            let b = try XCTUnwrap(store.contact(bea))
            XCTAssertEqual([b.name, b.alias], ["Bea", "Bea B."])
            XCTAssertTrue(b.verified)
            XCTAssertEqual(b.lastSeen, 1000)
            XCTAssertEqual(b.nodes, ["wss://a.example", "wss://b.example"])
            XCTAssertEqual(store.contact(dora)?.blocked, true)
            XCTAssertNil(store.contact(carl))
            let settings = store.chatSettings(bea)
            XCTAssertTrue(settings.pinned)
            XCTAssertGreaterThan(settings.mutedUntil, Store.now())
            XCTAssertEqual(settings.draft, "Für @Bea")
            XCTAssertEqual(store.draftMentions(bea, text: settings.draft), [Mention(id: bea, start: 4, length: 4)])
            XCTAssertEqual(settings.disappearingMs, 86_400_000)
            XCTAssertEqual(store.lockedChats(), [bea])

            let m = Dictionary(uniqueKeysWithValues: store.messages(chat: bea, now: 0).map { ($0.id, $0) })
            XCTAssertEqual(m.count, 10)
            XCTAssertEqual(m["m1"]?.text, "Hallo")
            XCTAssertEqual(m["m1"]?.reactions[bea]?.emoji, "👍")
            XCTAssertEqual(store.starredIds(chat: bea), ["m1"])
            XCTAssertEqual(store.image(chat: bea, id: "m2"), photo)
            XCTAssertEqual(store.attachment(chat: bea, id: "m3", kind: "audio"), voice)
            XCTAssertEqual(m["m3"]?.media?.voice?.durationMs, 1500)
            XCTAssertEqual(m["m3"]?.media?.opened, true)
            XCTAssertEqual(m["m4"]?.kind, .system)
            XCTAssertEqual(m["m4"].flatMap { AndroidNote.text($0.text) }, "Bea hat dich als Kontakt hinzugefügt")
            XCTAssertEqual(m["m5"]?.media?.location?.lat, 52.520008)
            XCTAssertEqual(m["m6"]?.poll?.options, ["Pizza", "Pasta"])
            XCTAssertEqual(m["m6"]?.votes[bea]?.choices, [1])
            XCTAssertEqual(m["m7"]?.text, "Bericht.pdf", "Datei ohne Zeile in files: wenigstens der Text")
            XCTAssertEqual(m["m8"]?.media?.viewOnce?.kind, .photo)
            XCTAssertEqual(m["m8"]?.media?.opened, false, "noch nicht geöffnet – lässt sich hier einmal ansehen")
            XCTAssertEqual(store.attachment(chat: bea, id: "m8", kind: "once"), photo)
            XCTAssertNil(store.image(chat: bea, id: "m8"))
            XCTAssertEqual(m["m9"]?.media?.opened, true)
            XCTAssertEqual(m["m10"]?.thread, "m1")
            XCTAssertEqual(m["m10"]?.forwarded, true)
            XCTAssertEqual(m["m10"]?.outgoing, true)
            XCTAssertEqual(m["m10"]?.status, .read)
            XCTAssertEqual(store.receipts(chat: bea, messageId: "m10").first?.readAt, 3)
        }
    }

    /// Ohne Medien gesichert: Fotos, Töne und Einmal-Medien sind nicht geladen – keine leeren Blasen, nichts Kaputtes.
    func testBackupWithoutMedia() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.message("foto", in: bea, from: bea, kind: 1, ["mediaPath": AndroidBackupFixture.path("media/a.jpg"), "mediaWidth": .int(40), "mediaHeight": .int(30)])
        try f.message("ton", in: bea, from: bea, kind: 3, ["mediaPath": AndroidBackupFixture.path("voice/a.ogg"), "mediaDuration": .int(2000)])
        try f.message("einmal", in: bea, from: bea, kind: 1, ["viewOnce": .int(1), "mediaPath": AndroidBackupFixture.path("media/b.jpg")])
        let id = Data(repeating: 7, count: 16).hex
        try f.message("video", in: bea, from: bea, kind: 5, ["fileId": .text(id), "mediaWidth": .int(640)])
        try f.insert("files", ["fileId": .text(id), "messageId": .text("video"), "name": .text("clip.mp4"), "mime": .text("video/mp4"), "size": .int(100_000),
                               "chunkSize": .int(65_536), "chunkCount": .int(2), "key": .blob(Data(repeating: 1, count: 32)), "hashes": .blob(Data(repeating: 2, count: 64)),
                               "have": .blob(Data([3])), "haveCount": .int(2), "path": AndroidBackupFixture.path("files/\(id).bin"), "complete": .int(1), "own": .int(1)])
        let t = try await f.restore(f.archive { $0.media = false })
        let m = Dictionary(uniqueKeysWithValues: t.store.messages(chat: bea, now: 0).map { ($0.id, $0) })
        XCTAssertEqual(m.count, 4)
        XCTAssertEqual(m["foto"]?.hasImage, true)
        XCTAssertEqual([m["foto"]?.imageWidth, m["foto"]?.imageHeight], [40, 30])
        XCTAssertNil(t.store.image(chat: bea, id: "foto"))
        XCTAssertEqual(m["ton"]?.media?.voice?.durationMs, 2000)
        XCTAssertEqual(m["einmal"]?.media?.opened, false)
        XCTAssertEqual(m["video"]?.media?.file?.name, "clip.mp4")
        let file = try XCTUnwrap(t.store.file(id))
        XCTAssertFalse(file.complete || file.own || file.wanted, "nicht geladen – kommt auf Wunsch vom Absender")
    }

    /// Zeilen, mit denen nichts anzufangen ist, fallen einzeln weg; der Rest kommt mit.
    func testBrokenRowsAreSkipped() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.message("gut", in: bea, from: bea, text: "Hallo", ["mentions": .text("{kaputt"), "sticker": .text("[]"), "linkUrl": .text("javascript:1")])
        try f.message("art", in: bea, from: bea, kind: 99, text: "neue Art")
        try f.message("../boese", in: bea, from: bea, text: "ID")
        try f.message("fremd", in: bea, from: f.contact("Eve"), text: "falscher Absender im Einzelchat")
        try f.message("umfrage", in: bea, from: bea, kind: 7, text: "Frage")
        try f.insert("polls", ["messageId": .text("umfrage"), "options": .text("nicht JSON"), "multiple": .int(0)])
        try f.insert("conversations", ["id": .text("unbekannt"), "type": .int(42)])
        try f.message("x", in: "unbekannt", from: bea, text: "unbekannter Chat")
        try f.insert("calls", ["id": .text("c1"), "peerKey": .text("kein Schlüssel"), "status": .int(77)])
        try f.insert("stickers", ["id": .text("../../x"), "mime": .text("image/webp")])
        let t = try await f.restore()
        XCTAssertEqual(Set(t.store.messages(chat: bea, now: 0).map(\.id)), ["gut", "umfrage"])
        XCTAssertEqual(t.restored.messages, 2)
        XCTAssertEqual(t.restored.skipped, 3)
        XCTAssertNil(t.store.message("gut", chat: bea)?.link)
        XCTAssertEqual(t.store.message("umfrage", chat: bea)?.text, "Frage")
        XCTAssertTrue(t.store.calls().isEmpty)
    }

    /// Abgelaufene Nachrichten bleiben weg, laufende behalten ihre Frist.
    func testExpiredMessagesStayAway() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        let later = Store.now() + 3_600_000
        try f.message("alt", in: bea, from: bea, text: "weg", ["expiresAt": .int(Store.now() - 1000)])
        try f.message("laeuft", in: bea, from: bea, text: "noch da", ["expiresAt": .int(later)])
        let t = try await f.restore()
        XCTAssertEqual(t.store.messages(chat: bea).map(\.id), ["laeuft"])
        XCTAssertEqual(t.store.message("laeuft", chat: bea)?.expiresAt, later)
        XCTAssertEqual(t.restored.skipped, 0, "abgelaufen ist nicht verloren")
    }

    /// Eigener Live-Standort: Dieses Gerät teilt ihn nicht weiter (sonst schickte es nach dem Start den eigenen Standort).
    func testOwnLiveLocationEnds() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        let until = Store.now() + 3_600_000
        for (id, from) in [("eigen", nil), ("fremd", bea)] {
            try f.message(id, in: bea, from: from, kind: 6, ["latitude": .text("52.5"), "longitude": .text("13.4"), "liveUntil": .int(until)])
        }
        for (way, t) in try await f.bothWays() {
            XCTAssertEqual(t.store.message("eigen", chat: bea)?.media?.location?.isActive(now: Store.now() + 1), false, way)
            XCTAssertEqual(t.store.message("eigen", chat: bea)?.media?.location?.isLive, true, way)
            XCTAssertEqual(t.store.message("fremd", chat: bea)?.media?.location?.liveUntil, until, way)
        }
    }

    /// Verpasste Anrufe im Chat als Kachel, gelesen bzw. ungelesen wie dort; ohne Eintrag in der Anrufliste bleibt der Satz.
    func testCallsKeepTheirPlace() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        for (id, read) in [("alt", Int64(1)), ("neu", 0)] {
            try f.insert("calls", ["id": .text(id), "peerKey": .text(bea), "outgoing": .int(0), "startedAt": .int(1_700_000_100_000), "status": .int(1)])
            try f.message("call-" + id, in: bea, from: bea, kind: 4, text: "Verpasster Sprachanruf", ["read": .int(read)])
        }
        try f.message("call-weg", in: bea, from: bea, kind: 4, text: "Sprachanruf")
        let t = try await f.restore()
        XCTAssertEqual(Set(t.store.calls().map(\.id)), ["alt", "neu"])
        XCTAssertEqual(t.store.unseenMissedCalls(), 1)
        XCTAssertNotNil(t.store.message("call-alt", chat: bea).flatMap { CallLogEntry.parse(chatText: $0.text) })
        XCTAssertEqual(t.store.message("call-weg", chat: bea).flatMap { AndroidNote.text($0.text) }, "Sprachanruf")
    }

    // ---------------------------------------------------------------- Abgelehntes

    /// Was nicht ganz stimmt, ändert nichts am bisherigen Konto: Datenbank, Dateien und Schlüssel bleiben Byte für Byte.
    func testRefusedArchivesReplaceNothing() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        try f.message("m1", in: bea, from: bea, text: "Hallo")
        let good = try f.archive()
        let other = try AndroidBackupFixture()
        fixtures.append(other)
        try f.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        let room = try Data(contentsOf: f.database)
        func entries(_ more: [(String, Data)]) -> [(String, Data)] { [("keys/identity.key", f.account.privateKey), ("db/meshup.db", room)] + more }

        // Das bisherige Konto.
        let home = f.dir.appendingPathComponent("konto", isDirectory: true)
        try FileManager.default.createDirectory(at: home.appendingPathComponent("files/abc"), withIntermediateDirectories: true)
        try Data("bild".utf8).write(to: home.appendingPathComponent("files/abc/x.jpg"))
        let path = home.appendingPathComponent("meshup.sqlite").path
        do {
            let store = try Store(path: path)
            store.setSetting("profile.name", "Bisher")
        }
        let secrets = MemorySecretStore()
        let oldKey = KeyPair.generate().privateKey, oldMailbox = Crypto.randomBytes(32)
        try secrets.write(IdentityStore.identityName, oldKey)
        try secrets.write(IdentityStore.mailboxSecretName, oldMailbox)

        func refused(_ file: Data, password: String = AndroidBackupFixture.password, _ reason: BackupError.Reason, _ name: String, line: UInt = #line) async {
            do {
                _ = try await AccountBackup.restore(source: AndroidBackupFixture.source(file), password: password, databasePath: path, secrets: secrets)
                XCTFail("\(name): angenommen", line: line)
            } catch {
                XCTAssertEqual((error as? BackupError)?.reason, reason, "\(name): \(error)", line: line)
            }
            XCTAssertEqual(try? Store(path: path).setting("profile.name"), "Bisher", name, line: line)
            XCTAssertEqual(try? Data(contentsOf: home.appendingPathComponent("files/abc/x.jpg")), Data("bild".utf8), name, line: line)
            XCTAssertEqual(try? secrets.read(IdentityStore.identityName), oldKey, name, line: line)
            XCTAssertEqual(try? secrets.read(IdentityStore.mailboxSecretName), oldMailbox, name, line: line)
            let left = (try? FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path))?.filter { $0.hasPrefix("restore-") } ?? []
            XCTAssertEqual(left, [], "\(name): Ausgepacktes liegt noch da", line: line)
        }
        await refused(good, password: "falsch", .wrongPassword, "falsches Passwort")
        await refused(good.dropLast(1), .truncated, "ein Byte fehlt")
        await refused(good.prefix(good.count / 2), .truncated, "halbe Datei")
        await refused(try f.archive { $0.dbVersion = 60 }, .newerDatabase, "neuere Datenbank")
        await refused(try f.archive { $0.format = 3 }, .newerVersion, "neueres Format")
        await refused(try f.archive { $0.secondary = true }, .incomplete, "Zweitgerät")
        await refused(try f.archive { $0.mode = "pair" }, .incomplete, "Kopplungsdatei")
        await refused(try f.archive { $0.publicKey = other.me }, .keyMismatch, "Schlüssel eines anderen Kontos")
        await refused(try f.archive(manifestFirst: false), .incomplete, "Manifest nicht vorn")
        await refused(try f.archive(entries: [("db/meshup.db", room)]), .incomplete, "ohne Kontoschlüssel")
        await refused(try f.archive(entries: [("keys/identity.key", f.account.privateKey)]), .incomplete, "ohne Datenbank")
        await refused(try f.archive(entries: [("keys/identity.key", f.account.privateKey), ("db/meshup.db", Data("keine Datenbank".utf8))]), .corrupt, "Datenbank unlesbar")
        await refused(try f.archive(entries: entries([("files/media/a\\b", Data([1]))])), .corrupt, "Pfad mit Rückwärtsstrich")
        await refused(try f.archive { $0.bytes = Int64.max / 4 }, .noSpace, "zu groß")
    }

    /// Einträge mit „..“ lehnt schon der Leser ab – und nichts landet außerhalb.
    func testPathOutsideTheFolder() async throws {
        let f = try fixture()
        try f.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        let file = try f.archive(entries: [("keys/identity.key", f.account.privateKey), ("db/meshup.db", try Data(contentsOf: f.database)),
                                           ("files/media/../../../boese.txt", Data("x".utf8))])
        do {
            _ = try await f.restore(file)
            XCTFail("angenommen")
        } catch {}
        XCTAssertFalse(FileManager.default.fileExists(atPath: FileManager.default.temporaryDirectory.appendingPathComponent("boese.txt").path))
    }

    /// Lässt sich der Schlüssel nicht ablegen (Schlüsselbund), kommt das bisherige Konto zurück.
    func testFailedSwapRollsBack() async throws {
        struct Refusing: SecretStore {
            func read(_ name: String) throws -> Data? { nil }
            func write(_ name: String, _ data: Data) throws { throw CocoaError(.fileWriteNoPermission) }
            func delete(_ name: String) throws {}
        }
        let f = try fixture()
        let home = f.dir.appendingPathComponent("konto", isDirectory: true)
        try FileManager.default.createDirectory(at: home.appendingPathComponent("emoji"), withIntermediateDirectories: true)
        try Data([1]).write(to: home.appendingPathComponent("emoji/alt.png"))
        let path = home.appendingPathComponent("meshup.sqlite").path
        do { try Store(path: path).setSetting("profile.name", "Bisher") }
        do {
            _ = try await AccountBackup.restore(source: AndroidBackupFixture.source(try f.archive()), password: AndroidBackupFixture.password, databasePath: path,
                                                secrets: Refusing())
            XCTFail("angenommen")
        } catch {}
        XCTAssertEqual(try Store(path: path).setting("profile.name"), "Bisher")
        XCTAssertTrue(FileManager.default.fileExists(atPath: home.appendingPathComponent("emoji/alt.png").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: home.appendingPathComponent("replaced").path))
    }

    /// Kann die neue Datenbank nicht alles aufnehmen (Speicher voll), gilt nichts davon – auch wenn einzelne Wege Fehler verschlucken.
    func testFullDiskFailsBeforeTheSwap() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        for i in 0..<300 { try f.message("m\(i)", in: bea, from: bea, text: String(repeating: "x", count: 4000)) }
        let opened = try AccountBackup.open(source: AndroidBackupFixture.source(try f.archive()), password: AndroidBackupFixture.password)
        defer { opened.discard() }
        // Eine schon angelegte Datenbank, die kaum noch wachsen darf.
        AndroidMoveImport.maxPagesForTests = 400
        defer { AndroidMoveImport.maxPagesForTests = nil }
        do {
            _ = try await AccountBackup.prepare(opened)
            XCTFail("angenommen")
        } catch {
            XCTAssertEqual((error as? BackupError)?.reason, .noSpace, "\(error)")
        }
        XCTAssertThrowsError(try AccountBackup.apply(opened, databasePath: f.dir.appendingPathComponent("nie/meshup.sqlite").path, secrets: MemorySecretStore()))
    }

    /// Fortschritt über beide Schritte; abbrechen hinterlässt nichts.
    func testProgressAndCancel() async throws {
        let f = try fixture()
        let bea = try f.contact("Bea")
        try f.direct(bea)
        for i in 0..<250 { try f.message("m\(i)", in: bea, from: bea, text: "Nachricht \(i)") }
        f.files = [("media/x.jpg", Data(count: 300_000))]
        let size = Int64(try f.archive().count)
        let file = try f.archive { $0.bytes = size }
        final class Seen: @unchecked Sendable {
            let lock = NSLock()
            var steps = [AccountBackup.RestoreProgress]()
        }
        let seen = Seen()
        let opened = try AccountBackup.open(source: AndroidBackupFixture.source(file), password: AndroidBackupFixture.password) { p in seen.lock.withLock { seen.steps.append(p) } }
        _ = try await AccountBackup.prepare(opened) { p in seen.lock.withLock { seen.steps.append(p) } }
        opened.discard()
        let reading = seen.steps.filter { $0.step == .reading }.compactMap(\.fraction), importing = seen.steps.filter { $0.step == .importing }.compactMap(\.fraction)
        XCTAssertGreaterThan(reading.count, 1)
        XCTAssertEqual(reading, reading.sorted())
        XCTAssertGreaterThan(importing.count, 2)
        XCTAssertEqual(importing, importing.sorted())

        let task = Task.detached { () -> Bool in
            withUnsafeCurrentTask { $0?.cancel() }
            do {
                _ = try AccountBackup.open(source: AndroidBackupFixture.source(file), password: AndroidBackupFixture.password)
                return false
            } catch { return error is CancellationError }
        }
        let cancelled = await task.value
        XCTAssertTrue(cancelled)
    }
}
