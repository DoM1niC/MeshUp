import Foundation
import XCTest
@testable import MeshUpCore

/// Ganzer Konto-Umzug zwischen zwei Kernen über einen Speicher-Strom (als WLAN): altes Handy [MoveOutgoing], neues [MoveIncoming]
/// – Code, Rückfragen, Halten, Datei, Vorbereiten, Festhalten, Zurücksetzen, Übernehmen. Dazu ein Android-Handy als altes (der
/// Sender mit Android-Version und Android-Archiv) und ein Android-Handy als neues (das iPhone lehnt ab).
final class MoveFlowTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("move-flow-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    private struct WaitTimeout: Error {}

    private func waitFor(_ what: String, timeout: TimeInterval = 30, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw WaitTimeout()
    }

    /// Beide Engines über einen Speicher-Strom verbinden – als WLAN (direkt, nicht über den Node).
    private func link(_ a: Messenger, _ b: Messenger) async throws {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        let (k1, k2) = await (one, two)
        XCTAssertEqual(k1, b.myKey)
        XCTAssertEqual(k2, a.myKey)
    }

    private func incoming(_ dir: URL, appVersion: String = "ios-test") -> MoveIncoming {
        MoveIncoming(dataDirectory: dir, configuration: MessengerConfiguration(databasePath: nil, nodes: []), deviceName: "Neues iPhone",
                     kind: MoveCode.phone, appVersion: appVersion, timeouts: MoveIncoming.timeouts)
    }

    private func isConfirm(_ s: MoveSenderState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: MoveSenderState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isConfirm(_ s: MoveReceiverState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: MoveReceiverState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    /// iPhone → iPhone: alles kommt an, das alte hält ab der Bestätigung, hält nach STAGED fest, geht offline und setzt sich zurück;
    /// das neue übernimmt Schlüssel und Daten, ohne das Postfach-Geheimnis, und zeigt einmal „Konto umgezogen“.
    func testWholeMoveBetweenTwoIphones() async throws {
        let root = try tempDir()
        let dirA = root.appendingPathComponent("a", isDirectory: true)
        let dirN = root.appendingPathComponent("n", isDirectory: true)
        try FileManager.default.createDirectory(at: dirA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: dirN, withIntermediateDirectories: true)

        // Altes Handy mit Konto, Chat und Foto.
        let secretsA = MemorySecretStore()
        let identitiesA = IdentityStore(secrets: secretsA)
        let keys = try identitiesA.create()
        let pathA = dirA.appendingPathComponent("meshup.sqlite").path
        let a = try Messenger(identity: keys, mailboxSecret: try identitiesA.mailboxSecret(), configuration: MessengerConfiguration(databasePath: pathA, nodes: []))
        let bea = KeyPair.generate().publicKey.hex
        a.store.upsert(Contact(key: bea, name: "Bea", saved: true, createdAt: 1))
        XCTAssertTrue(a.store.insert(ChatMessage(id: "m1", chat: bea, outgoing: false, kind: .text, text: "Hallo", sentAt: 5, receivedAt: 6,
                                                  status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        a.store.setImage(chat: bea, id: "m1", data: Data([1, 2, 3]), width: 1, height: 1)
        a.store.setSetting("profile.name", "Anna")
        await a.start()

        // Neues Handy: wartet mit Code.
        let n = incoming(dirN)
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        let nm = try XCTUnwrap(n.messenger)
        XCTAssertEqual(code.device.hex, nm.myKey)
        try await link(a, nm)

        let out = MoveOutgoing(messenger: a, secrets: secretsA, dataDirectory: dirA, ownName: "Altes iPhone", appVersion: "ios-test",
                               timeouts: MoveOutgoing.timeouts)
        out.offlineAfter = 0.1
        out.resetAfter = 0.3
        let resets = Counter()
        out.onReset = { await resets.add() }
        let noRefusal = await out.refusal()
        XCTAssertNil(noRefusal)
        out.startCode(code)

        try await waitFor("Rückfrage am alten Handy") { isConfirm(out.state?.step) }
        let engineA = await a.engine
        let beforeConfirm = await engineA.holding
        XCTAssertFalse(beforeConfirm, "vor der Bestätigung nimmt das alte Handy noch alles an")
        out.answer(MoveOptions(media: true, videos: true))
        try await waitFor("Rückfrage am neuen Handy") { isConfirm(n.state?.step) }
        // Ab der Bestätigung: Engine hält, Marke für die Erweiterungen, Postfach nimmt nichts an.
        let holding = await engineA.holding
        XCTAssertTrue(holding)
        XCTAssertTrue(MoveMarkers.blocks(pathA))
        let intake = await engineA.receiveFromMailbox(Data([1, 2, 3]))
        XCTAssertEqual(intake, .held)
        let sentText = await engineA.sendFrame(to: nm.myKey, FrameType.presence, Data())
        XCTAssertFalse(sentText, "beim Halten gehen nur Lebenszeichen und Kopplungs-Frames hinaus")
        XCTAssertEqual(n.state?.fromAndroid, false)
        if case .confirm(let name, let from, let offer, let options) = n.state?.step {
            XCTAssertEqual(name, "Anna")
            XCTAssertEqual(from, "Altes iPhone")
            XCTAssertGreaterThan(offer.size, 0)
            XCTAssertEqual(options, MoveOptions(media: true, videos: true))
        }
        n.accept(true)

        try await waitFor("fertig am alten Handy") { isDone(out.state?.step) }
        try await waitFor("fertig am neuen Handy") { isDone(n.state?.step) }
        XCTAssertTrue(out.committed)
        XCTAssertTrue(AccountReset.isScheduled(dataDirectory: dirA))
        XCTAssertEqual(out.state?.committed, true)
        // Danach offline und zurücksetzen (hier nach 0,3 s).
        try await waitFor("zurückgesetzt") { await resets.value == 1 }
        let aRunning = await a.running
        XCTAssertFalse(aRunning)
        // Abbrechen geht nach dem Festhalten nicht mehr.
        out.dismiss()
        XCTAssertNotNil(out.state)

        // Ein weiterer Kern auf derselben Datenbank (Erweiterung) hält sofort.
        let ext = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: pathA, nodes: []))
        await ext.start()
        let extHolding = await ext.engine.holding
        XCTAssertTrue(extHolding)
        await ext.stop()

        // Zurücksetzen beim nächsten Start: Datenordner leer, Schlüssel weg.
        XCTAssertTrue(AccountReset.applyPending(dataDirectory: dirA, secrets: secretsA))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: dirA.path), [])
        XCTAssertNil(try secretsA.read(IdentityStore.identityName))
        XCTAssertNil(try secretsA.read(IdentityStore.mailboxSecretName))
        XCTAssertFalse(MoveMarkers.blocks(pathA))

        // Neues Handy übernimmt.
        let secretsN = MemorySecretStore()
        try secretsN.write(IdentityStore.mailboxSecretName, Crypto.randomBytes(32))
        let pathN = dirN.appendingPathComponent("meshup.sqlite").path
        try await n.finish(databasePath: pathN, secrets: secretsN)
        XCTAssertEqual(try secretsN.read(IdentityStore.identityName), keys.privateKey)
        XCTAssertNil(try secretsN.read(IdentityStore.mailboxSecretName), "eigenes Postfach – der Node zieht das alte hinein")
        XCTAssertFalse(FileManager.default.fileExists(atPath: dirN.appendingPathComponent(MoveIncoming.stagedName).path))
        let restored = try XCTUnwrap(try Messenger.open(secrets: secretsN, configuration: MessengerConfiguration(databasePath: pathN, nodes: [])))
        XCTAssertEqual(restored.myKey, keys.publicKey.hex)
        XCTAssertEqual(restored.store.contact(bea)?.name, "Bea")
        XCTAssertEqual(restored.store.messages(chat: bea).map(\.text), ["Hallo"])
        XCTAssertEqual(restored.store.image(chat: bea, id: "m1"), Data([1, 2, 3]))
        let name = await restored.profileName
        XCTAssertEqual(name, "Anna")
        let notice = await restored.takeMoveNotice()
        XCTAssertTrue(notice)
        let again = await restored.takeMoveNotice()
        XCTAssertFalse(again, "„Konto umgezogen“ nur einmal")
    }

    /// iPhone → Android geht nicht (Android liest nur seine eigene Datenbank): Das iPhone lehnt nach INFO ab, bevor es hält oder
    /// etwas baut; hinüber geht FAILED (der eigene Grund ist für Android unbekannt).
    func testIphoneRefusesAndroidTarget() async throws {
        let root = try tempDir()
        let secretsA = MemorySecretStore()
        let keys = try IdentityStore(secrets: secretsA).create()
        let a = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await a.start()
        let n = incoming(root, appVersion: "2.7.0")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let nm = try XCTUnwrap(n.messenger)
        try await link(a, nm)
        let out = MoveOutgoing(messenger: a, secrets: secretsA, dataDirectory: nil, ownName: "iPhone", appVersion: "ios-test",
                               timeouts: MoveOutgoing.timeouts)
        out.startCode(try XCTUnwrap(n.state?.code))
        try await waitFor("Abbruch am alten Handy") {
            if case .failed = out.state?.step { return true }
            return false
        }
        XCTAssertEqual(out.state?.step, .failed(reason: MoveProtocol.androidTarget, fromPeer: false, unsure: false))
        let holding = await a.engine.holding
        XCTAssertFalse(holding)
        XCTAssertFalse(out.committed)
        try await waitFor("Abbruch am neuen Handy") {
            if case .failed = n.state?.step { return true }
            return false
        }
        XCTAssertEqual(n.state?.step, .failed(reason: PairProtocol.Reason.failed, fromPeer: true))
    }

    /// Android → iPhone: Das alte Handy (hier der Sender mit Android-Version) schickt ein Android-Archiv an den Geräteschlüssel;
    /// das iPhone warnt, übernimmt Kontakte und Chats – und, endet die App nach dem Vorbereiten, beim nächsten Start.
    func testAndroidToIphoneAppliesAtNextLaunch() async throws {
        let root = try tempDir()
        let account = KeyPair.generate()
        let a = try Messenger(identity: account, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await a.start()
        let n = incoming(root)
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        let nm = try XCTUnwrap(n.messenger)
        try await link(a, nm)

        // Android-Archiv wie AccountBackup.export, verschlüsselt an den Geräteschlüssel (recipientForKey).
        let bea = KeyPair.generate().publicKey.hex
        let file = root.appendingPathComponent("android.meshup")
        try androidArchive(account: account, bea: bea, device: code.device, to: file)
        let hooks = AndroidHooks(file: file, dir: root.appendingPathComponent("a-move", isDirectory: true))
        let sender = MoveSender(device: code.device, account: account.publicKey, auth: .code(secret: code.secret), link: a.moveLink(nm.myKey),
                                accountName: "Anna", ownName: "Pixel 9", deviceName: code.name, hooks: hooks, appVersion: "2.7.0")
        await a.moves.setSender(sender, peer: nm.myKey)
        let run = Task { await sender.run() }
        try await waitFor("Rückfrage am neuen Handy") { isConfirm(n.state?.step) }
        XCTAssertEqual(n.state?.fromAndroid, true, "Warnung: von Android kommt nicht alles mit")
        n.accept(true)
        let result = await run.value
        XCTAssertEqual(result, .done(name: "Neues iPhone"))
        XCTAssertTrue(hooks.committed)
        try await waitFor("fertig am neuen Handy") { isDone(n.state?.step) }

        // App endet vor dem Neustart: Der nächste Start übernimmt.
        await nm.stop()
        let secretsN = MemorySecretStore()
        let pathN = root.appendingPathComponent("meshup.sqlite").path
        XCTAssertTrue(MoveIncoming.applyPending(dataDirectory: root, databasePath: pathN, secrets: secretsN))
        XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: pathN, secrets: secretsN), "nur einmal")
        XCTAssertEqual(try secretsN.read(IdentityStore.identityName), account.privateKey)
        XCTAssertNil(try secretsN.read(IdentityStore.mailboxSecretName))
        let store = try Store(path: pathN)
        XCTAssertEqual(store.setting("profile.name"), "Anna")
        XCTAssertEqual(store.contact(bea)?.name, "Bea")
        XCTAssertEqual(store.messages(chat: bea).map(\.text), ["Hallo von Android"])
        XCTAssertEqual(store.setting(MoveIncoming.noticeSetting), "1")
    }

    /// Kleinste Android-Datenbank nach dem Schema der App mit einem Chat, im Archiv wie AccountBackup.export.
    private func androidArchive(account: KeyPair, bea: String, device: Data, to url: URL) throws {
        let dbURL = url.deletingLastPathComponent().appendingPathComponent("android-src.db")
        let schema = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/59.json")
        do {
            let db = try SQLiteDatabase(path: dbURL.path)
            for e in schema.dict("database").list("entities") {
                try db.execute(e.str("createSql").replacingOccurrences(of: "${TABLE_NAME}", with: e.str("tableName")).replacingOccurrences(of: " NOT NULL", with: ""))
            }
            try db.execute("INSERT INTO contacts(`key`, `name`, `saved`, `createdAt`, `blocked`) VALUES(?, 'Bea', 1, 1, 0)", [.text(bea)])
            try db.execute("INSERT INTO conversations(`id`, `type`, `peerKey`) VALUES('c-bea', 0, ?)", [.text(bea)])
            try db.execute("""
                INSERT INTO messages(`id`, `conversationId`, `senderKey`, `outgoing`, `kind`, `timestamp`, `sentAt`, `status`, `read`, `deleted`, `viewOnce`, `forwarded`, `text`)
                VALUES('m1', 'c-bea', ?, 0, 0, 10, 9, 1, 1, 0, 0, 0, 'Hallo von Android')
                """, [.text(bea)])
        }
        let manifest = BackupManifest(format: 2, createdAt: 1, publicKey: account.publicKey.hex, name: "Anna", filesDir: "/data/user/0/eu.threedns.meshup/files",
                                      media: true, dbVersion: 59, videos: true, bytes: 0, appVersion: "2.7.0", secondary: nil, device: nil, mode: nil, platform: nil)
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let handle = try FileHandle(forWritingTo: url)
        defer { try? handle.close() }
        let writer = try BackupWriter(recipient: BackupFormat.recipientForKey(device), chunkSize: 4096) { try handle.write(contentsOf: $0) }
        let zip = ZipWriter { try writer.write($0) }
        try zip.add("manifest.json", data: try JSONEncoder().encode(manifest), time: 1)
        try zip.add("keys/identity.key", data: account.privateKey, time: 1)
        try zip.add("keys/pseudonyms.json", data: Data("[]".utf8), time: 1)
        try zip.add("db/meshup.db", data: try Data(contentsOf: dbURL), time: 1)
        try zip.finish()
        try writer.finish()
    }
}

private actor Counter {
    private(set) var value = 0
    func add() { value += 1 }
}

/// Das alte Handy als Android-Handy: bestätigt gleich, liefert die fertige Datei.
private final class AndroidHooks: MoveSenderHooks, @unchecked Sendable {
    let file: URL
    let dir: URL
    private let lock = NSLock()
    private var didCommit = false

    init(file: URL, dir: URL) {
        self.file = file
        self.dir = dir
    }

    var committed: Bool { lock.withLock { didCommit } }

    func number(attempt: Int) async -> String? { nil }
    func estimate() async throws -> MoveSizes { MoveSizes(full: 1, videos: 0, bare: 1) }
    func confirm(name: String, kind: Int, sizes: MoveSizes) async -> MoveOptions? { MoveOptions() }
    func hold() async {}

    func prepare(options: MoveOptions, progress: @escaping @Sendable (Double) -> Void) async throws -> PairArchive {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return try PairingStore(dir: dir).oneOff(file)
    }

    func commit() async -> Bool {
        lock.withLock { didCommit = true }
        return true
    }

    func progress(sent: Int64, total: Int64) {}
}
