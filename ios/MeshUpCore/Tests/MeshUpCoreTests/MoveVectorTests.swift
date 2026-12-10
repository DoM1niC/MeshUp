import Foundation
import XCTest
@testable import MeshUpCore

/// Konto umziehen gegen die App (IosMoveVectorsTest.kt → Vectors/kotlin-move.json): Ausweis-MAC, Festlegung, Zahl, Code als Link
/// und wie er gelesen wird, Nachrichten Byte für Byte, Datenstücke, Blockgrößen und Prüfsummen, eine Umzugsdatei an den
/// Geräteschlüssel. Umgekehrt schreibt [testIosMoveFileForAndroid] Vectors/ios-move.json, die Android öffnet.
final class MoveVectorTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-move.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    func testMacCommitAndNumber() throws {
        let v = try v
        let account = hex(v.str("account"))
        let device = hex(v.str("device"))
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x11)).publicKey, account)
        XCTAssertEqual(try KeyPair.fromPrivate(hex(v.str("devicePrivate"))).publicKey, device)
        let secret = hex(v.str("secret"))
        let nonceA = hex(v.str("nonceA"))
        XCTAssertEqual(MoveProtocol.mac(secret: secret, account: account, device: device).hex, v.str("mac"))
        XCTAssertTrue(MoveProtocol.verifyMac(secret: secret, account: account, device: device, mac: hex(v.str("mac"))))
        XCTAssertEqual(MoveProtocol.commit(account: account, device: device, nonce: nonceA).hex, v.str("commit"))
        XCTAssertTrue(MoveProtocol.verifyCommit(account: account, device: device, nonce: nonceA, commit: hex(v.str("commit"))))
        XCTAssertEqual(MoveProtocol.number(account: account, device: device, accountNonce: nonceA, deviceNonce: hex(v.str("nonceN"))), v.str("number"))
        for n in v.list("numbers") {
            XCTAssertEqual(MoveProtocol.number(account: account, device: device, accountNonce: nonceA, deviceNonce: hex(n.str("nonceN"))), n.str("number"))
        }
    }

    func testCodesAsLinksAndParsed() throws {
        let v = try v
        for c in v.list("codes") {
            let hotspot = (c["hotspot"] as? [String: Any]).map {
                MoveCode.Hotspot(ssid: $0.str("ssid"), passphrase: $0.str("passphrase"), wpa3: $0["wpa3"] as? Bool ?? false)
            }
            let code = MoveCode(device: hex(c.str("device")), secret: hex(c.str("secret")), addresses: c["addresses"] as? [String] ?? [],
                                name: c.str("name"), kind: Int(c.int("kind")), hotspot: hotspot)
            XCTAssertEqual(code.toUri(), c.str("uri"))
            XCTAssertEqual(MoveCode.parse(c.str("uri")), code)
        }
        for p in v.list("parsed") {
            let parsed = MoveCode.parse(p.str("uri"))
            XCTAssertEqual(parsed != nil, p["valid"] as? Bool, p.str("uri"))
            guard let parsed else { continue }
            XCTAssertEqual(parsed.addresses, p["addresses"] as? [String], p.str("uri"))
            XCTAssertEqual(parsed.name, p.str("name"), p.str("uri"))
            XCTAssertEqual(parsed.kind, Int(p.int("kind")), p.str("uri"))
            XCTAssertEqual(parsed.hotspot != nil, p["hotspot"] as? Bool, p.str("uri"))
        }
    }

    func testMessagesByteForByte() throws {
        let v = try v
        let account = hex(v.str("account"))
        let device = hex(v.str("device"))
        let secret = hex(v.str("secret"))
        let nonceA = hex(v.str("nonceA"))
        let nonceN = hex(v.str("nonceN"))
        var all = PairMessage(PairProtocol.Kind.hello, mac: fill(32, 1), name: "n", kind: 3, size: -1, reason: 7, app: "a", sid: fill(16, 5), at: 1,
                              block: 2, hashes: fill(32, 6), media: 3, extra: "{}", nonce: fill(32, 8), commit: fill(32, 9))
        all.proof = fill(64, 2)
        all.listBody = fill(5, 3)
        all.listSig = fill(64, 4)
        all.ids = ["m1", "m2"]
        all.key = fill(32, 7)
        all.push = "https://p"
        let mine: [String: PairMessage] = [
            "probe": PairMessage(MoveProtocol.Kind.probe),
            "here": PairMessage(MoveProtocol.Kind.here, name: "Neues Handy", kind: MoveCode.tablet),
            "hello-code": PairMessage(MoveProtocol.Kind.hello, mac: MoveProtocol.mac(secret: secret, account: account, device: device), name: "Anna",
                                      app: "2.4.0", extra: "Altes Handy"),
            "hello-number": PairMessage(MoveProtocol.Kind.hello, name: "Anna", app: "ios-1.0", extra: "iPhone",
                                        commit: MoveProtocol.commit(account: account, device: device, nonce: nonceA)),
            "hello-known": PairMessage(MoveProtocol.Kind.hello, name: "Anna", extra: "Altes Handy"),
            "nonce": PairMessage(MoveProtocol.Kind.nonce, nonce: nonceN),
            "reveal": PairMessage(MoveProtocol.Kind.reveal, nonce: nonceA),
            "verified": PairMessage(MoveProtocol.Kind.verified),
            "info": PairMessage(MoveProtocol.Kind.info, name: "Neues Handy", kind: MoveCode.phone, app: "2.4.0"),
            "info-partial": PairMessage(MoveProtocol.Kind.info, name: "Neu", kind: MoveCode.phone, size: 3 * 1024 * 1024, sid: fill(16, 9)),
            "offer": PairMessage(PairProtocol.Kind.offer, size: 5_000_000_000, sid: fill(16, 1), at: 1_791_727_402_000, block: PairProtocol.minBlock * 10,
                                 hashes: fill(64, 2), media: MoveProtocol.wire(media: true, videos: true)),
            "accept": PairMessage(PairProtocol.Kind.accept, size: 2 * Int64(PairProtocol.minBlock)),
            "accept-start": PairMessage(PairProtocol.Kind.accept),
            "ack": PairMessage(PairProtocol.Kind.ack, size: 131_072),
            "ack-gap": PairMessage(PairProtocol.Kind.ack, size: 65_536, reason: PairProtocol.Reason.gap),
            "staged": PairMessage(MoveProtocol.Kind.staged),
            "done": PairMessage(MoveProtocol.Kind.done),
            "cancel-cancelled": .cancel(PairProtocol.Reason.cancelled),
            "cancel-wrong-number": .cancel(MoveProtocol.wrongNumber),
            "cancel-busy": .cancel(MoveProtocol.busy),
            "cancel-other-account": .cancel(MoveProtocol.otherAccount),
            "all-fields": all,
        ]
        let list = v.list("messages")
        XCTAssertEqual(Set(list.map { $0.str("name") }), Set(mine.keys))
        for entry in list {
            let name = entry.str("name")
            let m = try XCTUnwrap(mine[name], name)
            XCTAssertEqual(PairProtocol.encode(m).hex, entry.str("hex"), name)
            let decoded = try XCTUnwrap(PairProtocol.decode(hex(entry.str("hex"))), name)
            XCTAssertEqual(PairProtocol.encode(decoded).hex, entry.str("hex"), name)
        }
    }

    func testDataFrameBlockSizesAndHashes() throws {
        let v = try v
        XCTAssertEqual(PairProtocol.dataFrame(offset: 5 * Int64(PairProtocol.dataChunk), bytes: fill(100, 0x5a)).hex, v.str("dataFrame"))
        let parsed = try XCTUnwrap(PairProtocol.parseData(hex(v.str("dataFrame"))))
        XCTAssertEqual(parsed.offset, 5 * Int64(PairProtocol.dataChunk))
        XCTAssertEqual(parsed.bytes, fill(100, 0x5a))
        for b in v.list("blockSizes") {
            XCTAssertEqual(PairProtocol.blockSize(b.int("size")), Int(b.int("block")), "\(b.int("size"))")
        }
        let blocks = v.dict("blocks")
        let size = Int(blocks.int("size"))
        // Wie blockFile() der App: Byte i = (i*7 + i/1000) als Byte.
        let file = Data((0..<size).map { UInt8(truncatingIfNeeded: $0 * 7 + $0 / 1000) })
        let ours = try PairBlocks.of(size: Int64(size)) { offset, count in
            file.subdata(in: Int(offset)..<min(size, Int(offset) + count))
        }
        XCTAssertEqual(ours.blockSize, Int(blocks.int("block")))
        XCTAssertEqual(ours.hashes.hex, blocks.str("hashes"))
        XCTAssertEqual(ours.fingerprint().hex, blocks.str("fingerprint"))
        let theirs = try XCTUnwrap(PairBlocks.parse(size: Int64(size), blockSize: ours.blockSize, hashes: hex(blocks.str("hashes"))))
        XCTAssertEqual(theirs, ours)
    }

    /// Umzugsdatei der App, an den Geräteschlüssel verschlüsselt (recipientForKey): öffnet hier mit dem privaten Schlüssel.
    func testAppMoveFileOpensWithDeviceKey() throws {
        let v = try v
        let content = v.dict("content")
        let plain = try BackupFormat.open(data: hex(content.str("file"))).decrypt(privateKey: hex(v.str("devicePrivate")))
        let zip = ZipReader { try plain.read($0) }
        var entries: [String: Data] = [:]
        while let e = try zip.next() { entries[e.name] = try zip.readAll(limit: 1 << 20) }
        XCTAssertEqual(entries["manifest.json"].map { String(decoding: $0, as: UTF8.self) }, content.str("manifest"))
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: try XCTUnwrap(entries["manifest.json"]))
        XCTAssertEqual(manifest.publicKey, v.str("account"))
        XCTAssertEqual(try KeyPair.fromPrivate(try XCTUnwrap(entries["keys/identity.key"])).publicKey.hex, v.str("account"))
        // Mit einem anderen Schlüssel nicht.
        XCTAssertThrowsError(try BackupFormat.open(data: hex(content.str("file"))).decrypt(privateKey: fill(32, 0x77)))
    }

    /// Schreibt Vectors/ios-move.json (MESHUP_WRITE_IOS_VECTORS=1): Umzugsdatei des iOS-Cores an einen Geräteschlüssel, Code und
    /// HELLO – IosMoveVectorsTest.iosMoveFileOpensOnAndroid öffnet sie. Sonst prüft er die eingecheckte Datei mit dem Core.
    func testIosMoveFileForAndroid() async throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-move.json")
        let device = try KeyPair.fromPrivate(fill(32, 0x21))
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let secrets = MemorySecretStore()
            try secrets.write(IdentityStore.identityName, fill(32, 0x11))
            let identities = IdentityStore(secrets: secrets)
            let keys = try XCTUnwrap(try identities.load())
            let m = try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
            m.store.setSetting("profile.name", "Anna")
            var file = Data()
            _ = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: BackupFormat.recipientForKey(device.publicKey), includeMedia: false) {
                file.append($0)
            }
            let secret = fill(16, 0x33)
            let code = MoveCode(device: device.publicKey, secret: secret, addresses: ["192.168.1.30:47474"], name: "iPhone von Anna", kind: MoveCode.phone)
            let hello = PairMessage(MoveProtocol.Kind.hello, mac: MoveProtocol.mac(secret: secret, account: keys.publicKey, device: device.publicKey),
                                    name: "Anna", app: "ios-1.0", extra: "iPhone")
            let json: [String: Any] = ["devicePrivate": device.privateKey.hex, "file": file.hex, "account": keys.publicKey.hex, "code": code.toUri(),
                                       "name": code.name, "hello": PairProtocol.encode(hello).hex]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-move.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let plain = try BackupFormat.open(data: hex(o.str("file"))).decrypt(privateKey: hex(o.str("devicePrivate")))
        let zip = ZipReader { try plain.read($0) }
        var names: [String] = []
        var manifest: BackupManifest?
        while let e = try zip.next() {
            names.append(e.name)
            let body = try zip.readAll(limit: 1 << 24)
            if e.name == "manifest.json" { manifest = try JSONDecoder().decode(BackupManifest.self, from: body) }
        }
        XCTAssertEqual(Array(names.prefix(3)), ["manifest.json", "keys/identity.key", "keys/pseudonyms.json"])
        XCTAssertEqual(manifest?.publicKey, o.str("account"))
        let code = try XCTUnwrap(MoveCode.parse(o.str("code")))
        XCTAssertEqual(code.device, device.publicKey)
        XCTAssertEqual(code.name, o.str("name"))
        let hello = try XCTUnwrap(PairProtocol.decode(hex(o.str("hello"))))
        XCTAssertEqual(hello.t, MoveProtocol.Kind.hello)
        XCTAssertTrue(MoveProtocol.verifyMac(secret: code.secret, account: hex(o.str("account")), device: code.device, mac: try XCTUnwrap(hello.mac)))
    }
}
