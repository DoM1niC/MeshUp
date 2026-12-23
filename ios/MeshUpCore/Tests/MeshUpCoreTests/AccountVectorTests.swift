import Foundation
import XCTest
@testable import MeshUpCore

/// Konto und Daten gegen die App (Vectors/kotlin-account.json aus IosAccountVectorsTest.kt): Chat-Sperre, „Chat exportieren“,
/// Backup-Container und Kontoarchiv, Kontakte finden, Mehrgeräte-Inhalte. Umgekehrt schreibt [testIosBackupForAndroid] mit
/// MESHUP_WRITE_IOS_VECTORS=1 die Datei Vectors/ios-account.json, die der Kotlin-Test öffnet.
final class AccountVectorTests: XCTestCase {
    private static let at: Int64 = 1_791_727_402_000

    private func fill(_ n: Int, _ v: UInt8) -> Data { Data(repeating: v, count: n) }

    // ---------------------------------------------------------------- Chat-Sperre

    func testChatLockCodesMatchApp() throws {
        for v in try Repo.accountVectors.list("chatLock") {
            let encoded = v.str("encoded")
            let salt = try XCTUnwrap(Data(hex: String(encoded.split(separator: ":")[2])))
            XCTAssertEqual(ChatLockCode.normalize(v.str("code")), v.str("normalized"))
            XCTAssertEqual(ChatLockCode.hash(v.str("code"), salt: salt).encode(), encoded)
            XCTAssertTrue(ChatLockCode.matches(v.str("code").uppercased(), try XCTUnwrap(ChatLockCode.decode(encoded))))
        }
    }

    // ---------------------------------------------------------------- Export

    func testExportTextMatchesApp() throws {
        let e = try Repo.accountVectors.dict("export")
        let utc = TimeZone(identifier: "UTC")!
        for s in e.list("stamps") {
            let at = s.int("at")
            XCTAssertEqual(ExportClock(locale: Locale(identifier: "de_DE"), timeZone: utc).stamp(at), s.str("de"))
            XCTAssertEqual(ExportClock(datePattern: "MM/dd/yy", timePattern: "h:mm:ss a", locale: Locale(identifier: "en_US"), timeZone: utc).stamp(at), s.str("us"))
            XCTAssertEqual(ExportClock(timeZone: utc).day(at), s.str("day"))
        }
        for v in e.list("entries") {
            XCTAssertEqual(ChatExportFormat.entry(stamp: "[s]", sender: v["sender"] as? String, body: v.str("body")), v.str("out"))
        }
        let poll = ExportPoll(options: [("Pizza", 2), ("Pasta", 1), ("Salat", 0)], closed: true)
        func body(_ kind: ExportKind, _ text: String = "", outgoing: Bool = false, deleted: Bool = false, viewOnce: Bool = false, edited: Bool = false,
                  _ extras: ExportExtras = ExportExtras(), location: (lat: Double, lon: Double, live: Bool)? = nil) -> String {
            ChatExportFormat.body(kind: kind, text: text, outgoing: outgoing, deleted: deleted, viewOnce: viewOnce, edited: edited, extras: extras, location: location)
        }
        let bodies: [String: String] = [
            "text": body(.text, "Hallo"),
            "edited": body(.text, "Neu", edited: true),
            "deleted-in": body(.text, "x", deleted: true),
            "deleted-out": body(.text, "x", outgoing: true, deleted: true),
            "view-once": body(.image, "geheim", viewOnce: true),
            "image-omitted": body(.image, " Urlaub "),
            "image-attached": body(.image, "Urlaub", ExportExtras(attached: "IMG-20261011-MU0001.jpg")),
            "image-missing": body(.image, "", ExportExtras(missing: true)),
            "voice-attached": body(.voice, "ignoriert", ExportExtras(attached: "PTT-20261011-MU0002.ogg")),
            "file-omitted": body(.file, "Bitte lesen", ExportExtras(fileName: "Bericht.pdf")),
            "file-missing": body(.file, "", ExportExtras(missing: true, fileName: "Bericht.pdf")),
            "file-attached": body(.file, "", ExportExtras(attached: "Bericht.pdf", fileName: "Bericht.pdf")),
            "location": body(.location, location: (52.520008, 13.404954, false)),
            "live-location": body(.location, location: (-33.8688, 151.2093, true)),
            "poll": body(.poll, " Essen? ", ExportExtras(poll: poll)),
            "location-request-in": body(.locationRequest),
            "location-request-out": body(.locationRequest, outgoing: true),
        ]
        let cases = e.list("bodies")
        XCTAssertEqual(cases.count, bodies.count)
        for v in cases { XCTAssertEqual(bodies[v.str("name")], v.str("out"), v.str("name")) }
        for v in e.list("threadMarks") { XCTAssertEqual(ChatExportFormat.threadMark(v["root"] as? String), v.str("out")) }
        for v in e.list("safeNames") { XCTAssertEqual(ChatExportFormat.safeName(v.str("in")), v.str("out")) }

        let names: [String: String] = [
            "image": ChatExportFormat.attachmentName(kind: .image, number: 1, day: "20261011", ext: "JPG"),
            "voice": ChatExportFormat.attachmentName(kind: .voice, number: 12, day: "20261011", ext: "ogg", original: "Sprachnachricht.ogg"),
            "video-note": ChatExportFormat.attachmentName(kind: .file, number: 3, day: "20261011", ext: "mp4", original: "clip.mp4", videoNote: true),
            "video": ChatExportFormat.attachmentName(kind: .file, number: 4, day: "20261011", ext: "mp4", video: true),
            "doc": ChatExportFormat.attachmentName(kind: .file, number: 5, day: "20261011", ext: "", original: "???"),
            "named": ChatExportFormat.attachmentName(kind: .file, number: 6, day: "20261011", ext: "pdf", original: "Bericht: 2026.pdf"),
        ]
        for v in e.list("attachmentNames") { XCTAssertEqual(names[v.str("kind")], v.str("out"), v.str("kind")) }

        let unique = ExportNames(reserved: ["Chat.txt"])
        XCTAssertEqual(["chat.TXT", "a.jpg", "A.jpg", "a.jpg", ".hidden", "noext"].map(unique.unique), e["uniqueNames"] as? [String])
        for v in e.list("timers") { XCTAssertEqual(ChatExportFormat.timerText(who: v["who"] as? String, ms: v.int("ms")), v.str("out")) }
        for (seconds, text) in e.dict("duration") { XCTAssertEqual(ChatExportFormat.duration(Int(seconds)!), text as? String) }
        XCTAssertEqual(["a.JPG", "b.txt", "c.pdf", "d", "e.Opus"].filter(ZipWriter.isCompressed), e["compressed"] as? [String])
    }

    /// Das ZIP der App liest der Core; das des Cores hat denselben Aufbau (Köpfe bis auf die Zeit, die java.util.zip lokal setzt).
    func testExportZipMatchesApp() throws {
        let kotlin = hex(try Repo.accountVectors.dict("export").str("zip"))
        let media = Data((0..<3000).map { UInt8($0 * 7 % 251) })
        let expected: [(String, Data)] = [
            ("MeshUp-Chat mit Anna.txt", Data("[11.10.26, 12:03:22] Anna: Hallo\n".utf8)),
            ("IMG-20261011-MU0001.jpg", media),
            ("Notiz.txt", Data(String(repeating: "Dokument ", count: 50).utf8)),
        ]
        XCTAssertEqual(try entries(ZipReader(data: kotlin)).map(\.0), expected.map(\.0))
        XCTAssertEqual(try entries(ZipReader(data: kotlin)).map(\.1), expected.map(\.1))

        var out = Data()
        let zip = ZipWriter { out.append($0) }
        for (name, data) in expected { try zip.add(name, data: data, time: Self.at, compress: !ZipWriter.isCompressed(name)) }
        try zip.finish()
        XCTAssertEqual(try entries(ZipReader(data: out)).map(\.1), expected.map(\.1))
        // Version 2.0, Datendeskriptor + UTF-8, DEFLATE – wie ZipOutputStream.
        XCTAssertEqual(out.prefix(10).hex, kotlin.prefix(10).hex)
        XCTAssertEqual(out.subdata(in: 14..<30).hex, kotlin.subdata(in: 14..<30).hex)
    }

    /// Der eigene Entpacker findet das Ende des Stroms – auch über Stückgrenzen hinweg – und gibt den Rest zurück.
    func testInflaterFindsStreamEnd() throws {
        var plain = Data(String(repeating: "Hallo MeshUp, wie geht es? ", count: 4000).utf8)
        plain.append(Crypto.randomBytes(70_000))
        plain.append(Data((0..<100_000).map { UInt8($0 % 7) }))
        let deflater = try DeflateStream()
        let packed = try deflater.process(plain) + deflater.process(Data(), final: true)
        let tail = Data("PK\u{7}\u{8}Rest".utf8)
        for chunk in [1, 13, 4096, 1 << 20] {
            var input = packed + tail
            var out = Data()
            let rest = try Inflater.inflate(more: {
                guard !input.isEmpty else { return nil }
                let part = input.prefix(chunk)
                input = input.dropFirst(part.count)
                return Data(part)
            }, emit: { out.append($0) })
            XCTAssertEqual(out, plain, "Stück \(chunk)")
            XCTAssertEqual(Data(rest) + input, tail, "Stück \(chunk)")
        }
        XCTAssertThrowsError(try Inflater.inflate(more: { nil }, emit: { _ in }))
        var once = true
        XCTAssertThrowsError(try Inflater.inflate(more: {
            defer { once = false }
            return once ? packed.prefix(packed.count / 2) : nil
        }, emit: { _ in }))
    }

    private func entries(_ zip: ZipReader) throws -> [(String, Data)] {
        var out: [(String, Data)] = []
        while let e = try zip.next() { out.append((e.name, try zip.readAll(limit: 1 << 24))) }
        return out
    }

    // ---------------------------------------------------------------- Backup

    private var backup: [String: Any] { get throws { try Repo.accountVectors.dict("backup") } }

    private func kdf(_ b: [String: Any]) -> KdfParams {
        KdfParams(memoryKiB: Int(b.int("memoryKiB")), iterations: Int(b.int("iterations")), parallelism: Int(b.int("parallelism")))
    }

    func testBackupKeyAndRecipientMatchApp() throws {
        let b = try backup
        let keys = try BackupFormat.deriveKeyPair(password: b.str("password"), salt: hex(b.str("salt")), kdf: kdf(b))
        XCTAssertEqual(keys.publicKey.hex, b.str("publicKey"))
        let recipient = BackupRecipient(publicKey: keys.publicKey, salt: hex(b.str("salt")), kdf: kdf(b))
        XCTAssertEqual(recipient.encode().hex, b.str("recipient"))
        XCTAssertEqual(BackupRecipient.decode(hex(b.str("recipient"))), recipient)
        XCTAssertTrue(BackupFormat.matches(password: b.str("password"), recipient))
        // NFC: zerlegt und zusammengesetzt ist dasselbe Passwort.
        XCTAssertTrue(BackupFormat.matches(password: b.str("password").precomposedStringWithCanonicalMapping, recipient))
        XCTAssertFalse(BackupFormat.matches(password: "falsch", recipient))
    }

    func testAndroidBackupOpens() async throws {
        let b = try backup
        let sealed = try BackupFormat.open(data: hex(b.str("file")))
        XCTAssertEqual(sealed.version, 2)
        XCTAssertEqual(sealed.kdf, kdf(b))
        let plain = try sealed.decrypt(password: b.str("password"))
        let got = try entries(ZipReader { try plain.read($0) })
        let want = b.dict("entries")
        XCTAssertEqual(got.map(\.0), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json", "files/media/m1.jpg"])
        for (name, data) in got { XCTAssertEqual(data.hex, want[name] as? String, name) }
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: got[0].1)
        XCTAssertEqual(manifest.publicKey, b.str("accountPublicKey"))
        XCTAssertEqual(manifest.name, "Anna")
        XCTAssertFalse(manifest.isIOS)

        let file = hex(b.str("file"))
        XCTAssertEqual(try AccountBackup.readManifest(source: source(file), password: b.str("password")).publicKey, b.str("accountPublicKey"))
        XCTAssertThrowsError(try BackupFormat.open(data: file).decrypt(password: "falsch")) {
            XCTAssertEqual(($0 as? BackupError)?.reason, .wrongPassword)
        }
        // Ohne Datenbank lässt es sich nicht wiederherstellen – und nichts wird angefasst.
        let secrets = MemorySecretStore()
        do {
            _ = try await AccountBackup.restore(source: source(file), password: b.str("password"), databasePath: nil, secrets: secrets)
            XCTFail("ohne Datenbank angenommen")
        } catch {
            XCTAssertEqual((error as? BackupError)?.reason, .incomplete)
        }
        XCTAssertNil(try secrets.read(IdentityStore.identityName))
    }

    func testDamagedBackupIsRejected() throws {
        let b = try backup
        let file = hex(b.str("file"))
        for cut in [file.count - 1, file.count - 40, 200] {
            XCTAssertThrowsError(try readAll(file.prefix(cut), b.str("password")), "gekürzt auf \(cut)")
        }
        var flipped = file
        flipped[flipped.count / 2] ^= 0x01
        XCTAssertThrowsError(try readAll(flipped, b.str("password")))
        var header = file
        header[20] ^= 0x01
        XCTAssertThrowsError(try readAll(header, b.str("password")))
        XCTAssertThrowsError(try BackupFormat.open(data: Data("PK\u{3}\u{4}kein Backup".utf8))) {
            XCTAssertEqual(($0 as? BackupError)?.reason, .notABackup)
        }
    }

    private func readAll(_ file: Data, _ password: String) throws {
        let plain = try BackupFormat.open(data: Data(file)).decrypt(password: password)
        while !(try plain.read()).isEmpty {}
    }

    private func source(_ data: Data) -> (Int) throws -> Data {
        var rest = data
        return { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
    }

    /// iOS schreibt, iOS stellt wieder her – Kontakte, Nachrichten, Fotos, Schlüssel; Einstellungen nur dieses Geräts nicht.
    func testIosBackupRoundTrip() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("backup-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let secrets = MemorySecretStore()
        let identities = IdentityStore(secrets: secrets)
        let keys = try identities.create()
        let mailbox = try identities.mailboxSecret()
        let path = dir.appendingPathComponent("a/meshup.sqlite").path
        try FileManager.default.createDirectory(atPath: (path as NSString).deletingLastPathComponent, withIntermediateDirectories: true)
        let m = try Messenger(identity: keys, mailboxSecret: mailbox, configuration: MessengerConfiguration(databasePath: path, nodes: []))
        let bea = KeyPair.generate().publicKey.hex
        m.store.upsert(Contact(key: bea, name: "Bea", saved: true, createdAt: 1))
        XCTAssertTrue(m.store.insert(ChatMessage(id: "m1", chat: bea, outgoing: false, kind: .text, text: "Hallo 👋", sentAt: 5, receivedAt: 6,
                                                  status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        m.store.setImage(chat: bea, id: "m1", data: Data([1, 2, 3]), width: 1, height: 1)
        m.store.setChatLocked(bea, true)
        m.store.setSetting("profile.name", "Anna")
        m.store.setSetting("apns.token", "geheim")

        let password = "Ein sicheres Passwort 1"
        let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var file = Data()
        // Hintergründe der Chats kennt nur die Oberfläche; sie gehen als eigener Ordner mit.
        let app = MoveAppContent(wallpapers: [.init(WallpaperHandover(chat: nil, color: 0xFF0B_141A, pattern: false, dim: 10)),
                                              .init(WallpaperHandover(chat: bea), jpeg: Data([7, 8, 9]))])
        let size = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: true, app: app) { file.append($0) }
        XCTAssertEqual(size, Int64(file.count))
        let manifest = try AccountBackup.readManifest(source: source(file), password: password)
        XCTAssertTrue(manifest.isIOS)
        XCTAssertEqual(manifest.publicKey, keys.publicKey.hex)
        XCTAssertEqual(manifest.name, "Anna")

        let target = MemorySecretStore()
        let restoredPath = dir.appendingPathComponent("b/meshup.sqlite").path
        try FileManager.default.createDirectory(atPath: (restoredPath as NSString).deletingLastPathComponent, withIntermediateDirectories: true)
        let restored = try await AccountBackup.restore(source: source(file), password: password, databasePath: restoredPath, secrets: target)
        XCTAssertFalse(restored.fromAndroid)
        XCTAssertEqual(try target.read(IdentityStore.identityName), keys.privateKey)
        // Das Postfach-Geheimnis steht im Backup (für ältere Versionen), wird aber nicht übernommen: Das Gerät richtet ein neues
        // Postfach ein, der Node zieht das alte desselben Kontos hinein.
        try target.write(IdentityStore.mailboxSecretName, mailbox)
        _ = try await AccountBackup.restore(source: source(file), password: password, databasePath: restoredPath, secrets: target)
        XCTAssertNil(try target.read(IdentityStore.mailboxSecretName))
        var papers = [(chat: String?, color: UInt32?, dim: Int, image: Data?)]()
        for _ in 0..<2 {
            // Beim zweiten Mal ist der Ordner schon abgeholt.
            WallpaperHandover.take(dataDirectory: dir.appendingPathComponent("b")) { papers.append(($0.chat, $0.color, $0.dim, $1)) }
        }
        XCTAssertEqual(papers.map(\.chat), [nil, bea])
        XCTAssertEqual(papers.map(\.color), [0xFF0B_141A, nil])
        XCTAssertEqual(papers.map(\.dim), [10, 30])
        XCTAssertEqual(papers.map(\.image), [nil, Data([7, 8, 9])])
        let store = try Store(path: restoredPath)
        XCTAssertEqual(store.contact(bea)?.name, "Bea")
        XCTAssertEqual(store.messages(chat: bea).map(\.text), ["Hallo 👋"])
        XCTAssertEqual(store.image(chat: bea, id: "m1"), Data([1, 2, 3]))
        XCTAssertEqual(store.lockedChats(), [bea])
        XCTAssertEqual(store.setting("profile.name"), "Anna")
        XCTAssertNil(store.setting("apns.token"))
    }

    /// Schreibt Vectors/ios-account.json (MESHUP_WRITE_IOS_VECTORS=1): ein iOS-Backup, das IosAccountVectorsTest.kt öffnet.
    /// Sonst prüft er die eingecheckte Datei mit dem Core.
    func testIosBackupForAndroid() async throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-account.json")
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let secrets = MemorySecretStore()
            try secrets.write(IdentityStore.identityName, fill(32, 0x22))
            let identities = IdentityStore(secrets: secrets)
            let keys = try XCTUnwrap(try identities.load())
            let m = try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
            m.store.setSetting("profile.name", "iOS")
            let password = "Pásswort ändern 🔐"
            let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1), salt: fill(16, 9))
            var file = Data()
            _ = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: false) { file.append($0) }
            let plain = try BackupFormat.open(data: file).decrypt(password: password)
            let names = try entries(ZipReader { try plain.read($0) }).map(\.0)
            let json: [String: Any] = ["password": password, "file": file.hex, "publicKey": keys.publicKey.hex, "entries": names]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-account.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let plain = try BackupFormat.open(data: hex(o.str("file"))).decrypt(password: o.str("password"))
        let got = try entries(ZipReader { try plain.read($0) })
        XCTAssertEqual(got.map(\.0), o["entries"] as? [String])
        XCTAssertEqual(Array(got.map(\.0).prefix(3)), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json"])
        XCTAssertEqual(try KeyPair.fromPrivate(got[1].1).publicKey.hex, o.str("publicKey"))
    }

    // ---------------------------------------------------------------- Kontakte finden

    func testDiscoveryMatchesApp() throws {
        let d = try Repo.accountVectors.dict("discovery")
        for v in d.list("phones") {
            XCTAssertEqual(DiscoveryIds.normalizePhone(v.str("raw"), countryIso: v["iso"] as? String), v["e164"] as? String, v.str("raw"))
        }
        for v in d.list("emails") { XCTAssertEqual(DiscoveryIds.normalizeEmail(v.str("raw")), v["email"] as? String, v.str("raw")) }
        for v in d.list("hashes") { XCTAssertEqual(DiscoveryIds.hash(v.str("input")), v.str("hash")) }
    }

    // ---------------------------------------------------------------- Mehrgeräte

    func testDevicePayloadsMatchApp() throws {
        let list = fill(300, 9)
        let sig = fill(64, 8)
        let expected: [String: Payload] = [
            "md": .multiDevice(listVersion: 3, inner: Data([1, 2, 3]), features: 3),
            "md-plain": .multiDevice(listVersion: 1, inner: Data([9]), features: 0),
            "mdd-list": .device(.fromDevice(listVersion: 0, inner: Data([4, 5]), senderVersion: 7, listBody: list, listSig: sig,
                                            push: "https://push.example/x", features: 3)),
            "mdd-plain": .device(.fromDevice(listVersion: 2, inner: Data([6]), senderVersion: 7)),
            "devices": .device(.deviceList(body: list, sig: sig)),
            "devices-leave": .device(.deviceLeave(at: Self.at)),
        ]
        let cases = try Repo.accountVectors.list("payloads")
        XCTAssertEqual(cases.count, expected.count)
        for v in cases {
            let payload = try XCTUnwrap(expected[v.str("name")])
            XCTAssertEqual(try Payload.decode(hex(v.str("hex"))), payload, v.str("name"))
            XCTAssertEqual(try payload.encode().hex, v.str("hex"), v.str("name"))
        }
        for v in try Repo.accountVectors.list("hellos") {
            let hello = try Hello.decode(hex(v.str("hex")))
            XCTAssertEqual(hello.name, "Anna")
            XCTAssertEqual(hello.devices, 4)
            XCTAssertEqual(hello.features, 3)
            XCTAssertEqual(hello.account, fill(32, 5))
            XCTAssertEqual(hello.encode().hex, v.str("hex"))
        }
    }

    func testDeviceListsMatchApp() throws {
        for v in try Repo.kotlinVectors.list("deviceLists") {
            let result = DeviceListRules.check(account: v.str("account"), body: hex(v.str("body")), sig: hex(v.str("sig")))
            if v["valid"] as? Bool == true {
                let list = try result.get()
                XCTAssertEqual(list.version, v.int("version"), v.str("name"))
                XCTAssertEqual(list.devices.map(\.key), v["devices"] as? [String], v.str("name"))
                XCTAssertEqual(list.revoked, v["revoked"] as? [String], v.str("name"))
                XCTAssertEqual(list.devices.filter(\.primary).map(\.key), [v.str("primary")], v.str("name"))
            } else {
                guard case .failure(let e) = result else { return XCTFail("\(v.str("name")) gilt fälschlich") }
                XCTAssertEqual(e.description, v.str("reason"), v.str("name"))
            }
        }
    }

    /// Reihenfolge der Listen (v1 → v2 → v3), Widerruf dauerhaft, ältere ignoriert, Zweitgerät schreibt im Namen des Kontos.
    func testDeviceListsAreAppliedLikeApp() async throws {
        let cases = Dictionary(uniqueKeysWithValues: try Repo.kotlinVectors.list("deviceLists").map { ($0.str("name"), $0) })
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let single = try XCTUnwrap(cases["single"])
        let account = single.str("account")
        m.store.upsert(Contact(key: account, name: "Anna", saved: true, createdAt: 1))
        func receive(_ name: String, from sender: String? = nil) async throws -> Bool {
            let v = try XCTUnwrap(cases[name])
            return await m.receiveDeviceList(from: sender ?? account, body: hex(v.str("body")), sig: hex(v.str("sig")))
        }
        let three = try XCTUnwrap(cases["three-devices"])
        let devices2 = try XCTUnwrap(three["devices"] as? [String])
        let second = try XCTUnwrap(devices2.first { $0 != account })
        let stranger = KeyPair.generate().publicKey.hex
        do { let ok = try await receive("three-devices", from: stranger); XCTAssertFalse(ok, "von fremdem Gerät") }
        do { let ok = try await receive("three-devices", from: second); XCTAssertTrue(ok) }
        XCTAssertEqual(m.store.listedDevices(account).map(\.key).sorted(), devices2.sorted())
        do { let ok = try await receive("single"); XCTAssertFalse(ok, "ältere Version") }
        do { let ok = try await receive("three-devices"); XCTAssertFalse(ok, "unverändert") }
        do { let ok = try await receive("bad-signature"); XCTAssertFalse(ok) }
        do { let ok = try await receive("v3-revokes-d1"); XCTAssertTrue(ok) }
        let v3 = try XCTUnwrap(cases["v3-revokes-d1"])
        XCTAssertEqual(m.store.listedDevices(account).map(\.key).sorted(), (v3["devices"] as? [String])?.sorted())
        let revoked = m.store.revokedDevices(account)
        for key in (v3["revoked"] as? [String]) ?? [] { XCTAssertTrue(revoked.contains(key)) }
        XCTAssertEqual(DeliveryTargets.of(account, devices: m.store.listedDevices(account), listVersion: 3).keys.first, account)
        XCTAssertTrue(DeliveryTargets.single(account).single)

        // Ein gelistetes Zweitgerät schreibt (mdd): die Nachricht landet im Chat des Kontos.
        let device = try XCTUnwrap(m.store.listedDevices(account).map(\.key).first { $0 != account })
        let arrival = EnvelopeArrival(envelopeId: "00", via: .relay, fromSender: true, hops: 0, expiresAt: 0, mailbox: false, ack: nil)
        let inner = try Payload.message(MessagePayload(id: "von-zweitgeraet", sentAt: 7, text: "Hallo vom Tablet")).encode()
        let mdd = try Payload.device(.fromDevice(listVersion: 0, inner: inner, senderVersion: 3)).encode()
        try await m.envelopeOpened(sender: device, payload: mdd, arrival: arrival)
        XCTAssertEqual(m.store.messages(chat: account).map(\.text), ["Hallo vom Tablet"])
        // Ein widerrufenes Gerät nicht.
        let gone = try XCTUnwrap(((v3["revoked"] as? [String]) ?? []).first)
        let mdd2 = try Payload.device(.fromDevice(listVersion: 0, inner: try Payload.message(MessagePayload(id: "alt", sentAt: 8, text: "weg")).encode(),
                                                  senderVersion: 2)).encode()
        try await m.envelopeOpened(sender: gone, payload: mdd2, arrival: arrival)
        XCTAssertEqual(m.store.messages(chat: account).count, 1)
    }
}
