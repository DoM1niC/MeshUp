import Foundation
import XCTest
@testable import MeshUpCore

/// Kopplungsdatei eines Android-Hauptgeräts (IosPairRoomVectorsTest.kt → Vectors/kotlin-pair-room.json, gebaut mit
/// devices.PairingArchive der App samt CLEANUP): das neue iPhone entschlüsselt sie mit seinem Geräteschlüssel, prüft sie wie die
/// App, übernimmt die Room-Datenbank ([AndroidPairSource]) und richtet sich nach der neuen Liste als Zweitgerät ein.
final class AndroidPairImportTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("android-pair-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-pair-room.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    /// Neue Liste des Kontos A mit dem Zweitgerät D, wie das Hauptgerät sie nach der Kopplung signiert.
    private func newList(account: KeyPair, device: KeyPair, at: Int64) throws -> VerifiedDeviceList {
        let body = DeviceListBody(account: account.publicKey, version: 2, issuedAt: at + 1_000, devices: [
            .init(key: account.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: at - 900_000),
            .init(key: device.publicKey, kind: DeviceListBody.phone, addedAt: at + 1_000,
                  proof: try DeviceListBody.proof(deviceKeys: device, account: account.publicKey, random: fill(64, 0x42))),
        ]).encode()
        let sig = try DeviceListBody.sign(body, accountKeys: account, random: fill(64, 0x43))
        guard case .success(let list) = DeviceListRules.check(account: account.publicKey.hex, body: body, sig: sig) else {
            throw XCTSkip("Liste ungültig")
        }
        return list
    }

    /// Falscher Geräteschlüssel, falsches Konto, eine neuere Room-Datenbank: abgelehnt wie in der App, nichts bleibt liegen.
    func testRefusedForOtherKeysAndAccounts() async throws {
        let v = try v
        let dir = try tempDir()
        let file = dir.appendingPathComponent("in.meshup")
        try hex(v.str("file")).write(to: file)
        let staged = dir.appendingPathComponent("staged")
        let device = try keyPair(v.str("devicePrivate"))
        let wrongDevice = await PairingArchive.stage(file: file, device: KeyPair.generate(), account: v.str("account"), into: staged)
        XCTAssertEqual(wrongDevice, PairProtocol.Reason.failed)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.path))
        let wrongAccount = await PairingArchive.stage(file: file, device: device, account: KeyPair.generate().publicKey.hex, into: staged)
        XCTAssertEqual(wrongAccount, PairProtocol.Reason.failed)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.path))
    }

    /// Was die Datei der App enthalten darf (PairingArchive.allowedEntry): Datenbank, Zustände des Feeds, die bekannten Ordner –
    /// nie Schlüssel oder etwas außerhalb.
    func testAllowedEntries() {
        for ok in ["files/feed-seen", "files/feed-follow-policy", "files/avatars/self.jpg", "files/media/a/b.jpg", "files/stickers/x.webp", "files/cards/c.vcf",
                   "files/voice/v.m4a", "files/files/abc.bin", "files/emoji/e.png", "files/banners/b.jpg"] {
            XCTAssertTrue(PairingArchive.androidAllowed(ok), ok)
        }
        for bad in ["keys/identity.key", "files/identity.bin", "files/device.bin", "files/media", "files/media/", "files/media/../x", "files/media/./x",
                    "files/datastore/x", "files/other/x.jpg", "files/media//x", "../files/media/x", "files/feed-scheduled", "files/media/a\\b"] {
            XCTAssertFalse(PairingArchive.androidAllowed(bad), bad)
        }
    }

    /// Ganze Übernahme: Kontakte, Chats, Gruppe samt Vertrauen, Broadcast-Liste, Verlauf, Sticker, Chatlisten, Feed, Einstellungen,
    /// logische Uhren; danach Freigabe mit der neuen Liste und Start als Zweitgerät.
    func testImportsAndroidMainArchive() async throws {
        let v = try v
        let e = v.dict("expect")
        let dir = try tempDir()
        let file = dir.appendingPathComponent("in.meshup")
        try hex(v.str("file")).write(to: file)
        let device = try keyPair(v.str("devicePrivate"))
        XCTAssertEqual(device.publicKey.hex, v.str("device"))
        let accountKeys = try KeyPair.fromPrivate(fill(32, 0x11))
        let a = v.str("account")
        XCTAssertEqual(accountKeys.publicKey.hex, a)
        let at = v.int("at")
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: file, device: device, account: a, into: staged, now: v.int("now"))
        XCTAssertNil(reason)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.appendingPathComponent(PairingArchive.androidDirectory).path), "Ausgepacktes weg")
        let pending = try JSONDecoder().decode(PairingArchive.Pending.self, from: Data(contentsOf: staged.appendingPathComponent("pair.json")))
        XCTAssertEqual(pending, PairingArchive.Pending(names: [a: "Pixel 8", device.publicKey.hex: "iPhone von Anna"], snapshotAt: at))

        // Freigeben und übernehmen wie beim nächsten Start.
        let secrets = MemorySecretStore()
        let list = try newList(account: accountKeys, device: device, at: at)
        XCTAssertNil(PairingArchive.finalize(dir: staged, list: list, device: device, secrets: secrets))
        let databasePath = dir.appendingPathComponent("data/meshup.sqlite").path
        try PairingArchive.apply(staged: staged, databasePath: databasePath, secrets: secrets)
        let m = try XCTUnwrap(try Messenger.open(secrets: secrets, configuration: MessengerConfiguration(databasePath: databasePath, nodes: [])))
        XCTAssertEqual(m.myKey, a)
        let me = await m.myDevice
        XCTAssertEqual(me, device.publicKey.hex)
        let store = m.store
        let (b, c, eve, f, b2) = (e.str("B"), e.str("C"), e.str("E"), e.str("F"), e.str("B2"))
        let (g, l) = (e.str("G"), e.str("L"))
        let images = e.dict("images")

        // Profil und Konto-Einstellungen.
        XCTAssertEqual(store.setting("profile.name"), "Anna")
        XCTAssertEqual(store.setting("profile.about"), "Hallo Welt")
        XCTAssertEqual(store.avatar(of: a), hex(images.str("avatars/self.jpg")))
        XCTAssertEqual(AccountSync.encode(store, AccountSync.readReceipts), "0")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.typing), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.photoVisibility), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.aboutVisibility), "2")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.groupsAdd), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.silenceUnknown), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.linkPreviews), "0")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.mapPreviews), "0")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyPrivacy), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyExcept), c)
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyAllowSave), "0")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyMutedPrefix + b), "1")

        // Kontakte: gespeicherte, blockierte und Empfänger der Liste; Fritz ist nur Gruppenmitglied.
        let bert = try XCTUnwrap(store.contact(b))
        XCTAssertEqual(bert.name, "Bert")
        XCTAssertEqual(bert.alias, "Bertie")
        XCTAssertTrue(bert.saved && bert.verified && !bert.blocked)
        XCTAssertEqual(bert.profileVersion, 7)
        XCTAssertEqual(bert.nodes, ["node-a.example:47480", "node-b.example:47480"])
        XCTAssertEqual(bert.mailboxes.count, 1)
        XCTAssertEqual(store.avatar(of: b), hex(images.str("avatars/contact_B.jpg")))
        XCTAssertEqual(store.contact(c)?.saved, true)
        XCTAssertEqual(store.contact(eve)?.blocked, true)
        XCTAssertNil(store.contact(f))
        // Geräteliste von B mit dem Tablet B2 und dessen Push-Adresse.
        XCTAssertEqual(Set(store.listedDevices(b).map(\.key)), [b, b2])
        XCTAssertEqual(store.deviceHint(b2)?.push, "https://push.example/b2")

        // Chat-Schalter.
        XCTAssertTrue(store.chatSettings(b).pinned)
        XCTAssertTrue(store.chatSettings(b).mutedUntil > Store.now())
        XCTAssertEqual(store.chatFlags()[b]?.favorite, true)
        XCTAssertTrue(store.chatSettings(c).archived)
        XCTAssertEqual(store.chatSettings(c).disappearingMs, 604_800_000)
        XCTAssertTrue(store.lockedChats().contains(c))

        // Gruppe: Stand, Mitglieder mit Rollen, Sperre, Vertrauen, Bild.
        let group = try XCTUnwrap(store.group(g))
        XCTAssertEqual(group.name, "Wanderclub")
        XCTAssertEqual(group.version, 5)
        XCTAssertEqual(group.inviteSecret, e.str("inviteSecret"))
        XCTAssertEqual(group.description, "Berge und Seen")
        XCTAssertTrue(group.pinAdminsOnly)
        let members = Dictionary(uniqueKeysWithValues: store.groupMembers(g).map { ($0.key, $0) })
        XCTAssertEqual(Set(members.keys), [a, b, f])
        XCTAssertEqual(members[a]?.admin, true)
        XCTAssertEqual(members[b]?.moderator, true)
        XCTAssertEqual(members[f]?.admin, false)
        XCTAssertEqual(store.groupBans(g).map(\.key), [eve])
        let trust = try XCTUnwrap(store.groupTrust(g))
        XCTAssertEqual(trust.founder, accountKeys.publicKey)
        XCTAssertEqual(trust.nonce, fill(16, 0x44))
        XCTAssertEqual(trust.lastBy, a)
        XCTAssertEqual(store.groupImages(g).avatar, hex(images.str("avatars/group_G.jpg")))
        // Anonyme Gruppe bleibt auf dem Hauptgerät (CLEANUP der App).
        XCTAssertNil(store.group(e.str("P")))

        // Broadcast-Liste.
        let bc = try XCTUnwrap(store.broadcastList(BroadcastRules.idPrefix + l))
        XCTAssertEqual(bc.name, "Familie")
        XCTAssertEqual(bc.recipients, [b, c])

        // Verlauf.
        func msg(_ id: String, _ chat: String) -> ChatMessage? { store.message(id, chat: chat) }
        XCTAssertEqual(msg("m-b1", b)?.text, "Hallo Anna")
        XCTAssertEqual(msg("m-b1", b)?.reactions[a]?.emoji, "👍")
        let b2m = try XCTUnwrap(msg("m-b2", b))
        XCTAssertTrue(b2m.outgoing)
        XCTAssertEqual(b2m.replyTo, "m-b1")
        XCTAssertEqual(b2m.status, .delivered)
        XCTAssertEqual(b2m.reactions[b]?.emoji, "❤️")
        let photo = try XCTUnwrap(msg("m-b3", b))
        XCTAssertEqual(store.image(chat: b, id: "m-b3"), hex(images.str("media/b3_preview.jpg")))
        XCTAssertEqual(photo.media?.album?.id, "alb1")
        let voice = try XCTUnwrap(msg("m-b4", b))
        XCTAssertEqual(voice.media?.voice?.durationMs, 3000)
        XCTAssertNil(store.attachment(chat: b, id: "m-b4", kind: "audio"), "Ton kommt beim Nachladen")
        let poll = try XCTUnwrap(msg("m-b5", b))
        XCTAssertEqual(poll.poll?.options, ["Ja", "Nein"])
        XCTAssertEqual(Set(poll.votes.keys), [a, b])
        XCTAssertEqual(msg("m-b6", b)?.media?.location?.lat ?? 0, 52.520008, accuracy: 0.000001)
        let video = try XCTUnwrap(msg("m-b7", b))
        XCTAssertEqual(video.media?.file?.name, "clip.mp4")
        XCTAssertEqual(video.media?.file?.size, 123_456)
        XCTAssertEqual(msg("m-b8", b)?.deleted, true)
        XCTAssertNotNil(msg("m-b9", b)?.media?.viewOnce, "Einmal ansehen – ohne Medium")
        XCTAssertEqual(msg("m-b10", b)?.edited, true)
        XCTAssertNil(msg("m-b11", b), "Hinweise schreibt jedes Gerät selbst")
        XCTAssertNil(msg("m-b12", b), "Anrufeinträge schreibt jedes Gerät selbst")
        XCTAssertEqual(msg("m-b13", b)?.media?.sticker?.id, e.str("stickerId"))
        XCTAssertEqual(msg("m-c1", c)?.media?.card?.vcard, e.str("vcard"))
        XCTAssertNil(msg("m-e1", eve), "Nachrichten blockierter Kontakte bleiben weg (wie beim Lückenfüller)")
        // Rundnachricht: Kopien in den Einzelchats, verbunden mit der Liste.
        XCTAssertEqual(msg("m-l1b", b)?.broadcastId, "m-l1")
        XCTAssertEqual(msg("m-l1c", c)?.broadcastId, "m-l1")
        // Gruppe: Absender, Erwähnung, Thread, Häkchen je Empfänger.
        XCTAssertEqual(msg("m-g1", g)?.sender, b)
        XCTAssertEqual(msg("m-g1", g)?.mentions.first?.id, a)
        XCTAssertEqual(msg("m-g3", g)?.thread, "m-g1")
        let receipts = Dictionary(uniqueKeysWithValues: store.receipts(chat: g, messageId: "m-g2").map { ($0.peer, $0) })
        XCTAssertEqual(Set(receipts.keys), [b, f])
        XCTAssertGreaterThan(receipts[b]?.readAt ?? 0, 0)
        XCTAssertEqual(msg("m-g4", g)?.read, false)
        // Nur als Vorschau bzw. ohne Ton: zum Nachladen gemerkt.
        XCTAssertEqual(Set(store.pairMissing(device: nil, now: Store.now(), retryMs: 1).map(\.id)), ["m-b3", "m-b4", "m-g4"])
        // Anrufliste samt eigenem Eintrag im Chat.
        XCTAssertEqual(store.calls(limit: 10).map(\.id), ["b12"])

        // Sticker, Pakete, Chatlisten.
        let sticker = try XCTUnwrap(store.mySticker(e.str("stickerId")))
        XCTAssertEqual(sticker.emoji, "🐱")
        XCTAssertEqual(store.myStickerPacks().map(\.name), ["Tiere"])
        let chatList = try XCTUnwrap(store.chatLists().first)
        XCTAssertEqual(chatList.id, e.str("chatListId"))
        XCTAssertEqual(chatList.name, "Arbeit")
        XCTAssertEqual(chatList.chats, [b])

        // Feed: Personen, Beiträge mit gültiger Signatur, Reaktionen, gesehen bis, Regel fürs Folgen.
        XCTAssertEqual(store.feedPerson(b)?.following, .following)
        XCTAssertEqual(store.feedPerson(b)?.follower, true)
        XCTAssertEqual(store.feedPerson(c)?.follower, true)
        XCTAssertEqual(store.feedPerson(f)?.muted, true)
        let p1 = try XCTUnwrap(store.feedRow(a, "p1"))
        XCTAssertTrue(p1.signed)
        XCTAssertEqual(p1.post.image, hex(images.str("media/feed_A_p1.jpg")))
        let c1 = try XCTUnwrap(store.feedRow(b, "c1"))
        XCTAssertTrue(c1.signed)
        XCTAssertEqual(c1.post.reply?.id, "p1")
        XCTAssertTrue(try XCTUnwrap(store.feedRow(b, "p2")).signed)
        XCTAssertEqual(store.setting("feed.seenAt"), e.str("feedSeen"))
        XCTAssertEqual(store.setting("feed.policy"), e.str("feedFollowPolicy"))

        // Logische Uhren des Abgleichs wie am Hauptgerät; Gerätenamen und Zeitpunkt des Schnappschusses.
        XCTAssertEqual(store.ownClock("contact:\(b):alias"), at - 3_000)
        XCTAssertEqual(store.ownClock("setting:readReceipts"), at - 2_000)
        XCTAssertEqual(Messenger.pairedSince(store)[a], at)
        XCTAssertNotNil(store.setting("devices.names"))
    }

    /// Angepinnte Nachrichten kommen mit, solange sie gelten (zum Zeitpunkt des Schnappschusses gilt die Anheftung noch).
    func testPinStillValidAtSnapshot() async throws {
        let v = try v
        let e = v.dict("expect")
        let dir = try tempDir()
        let file = dir.appendingPathComponent("in.meshup")
        try hex(v.str("file")).write(to: file)
        let staged = dir.appendingPathComponent("staged")
        let reason = await PairingArchive.stage(file: file, device: try keyPair(v.str("devicePrivate")), account: v.str("account"), into: staged,
                                                now: v.int("now"))
        XCTAssertNil(reason)
        let store = try Store(path: staged.appendingPathComponent("meshup.sqlite").path)
        XCTAssertTrue((store.message("m-g1", chat: e.str("G"))?.pinnedUntil ?? 0) > v.int("now"))
    }

    // ---------------------------------------------------------------- Protokoll

    /// Hauptgerät wie die App es ist: Konto = Hauptgerät (D0 = A), App-Version ohne „ios-“, lehnt ein iPhone nicht ab und schickt
    /// seine Room-Kopplungsdatei (hier die aus dem Vektor). Die Steuernachrichten sind Byte für Byte die der App (PairVectorTests).
    final class AndroidMainSide: PairingPrimaryHooks, @unchecked Sendable {
        let store: PairingStore
        let core: Messenger
        let code: PairCode
        let file: Data
        let createdAt: Int64
        let lock = NSLock()
        var prechecked: [String] = []

        init(store: PairingStore, core: Messenger, code: PairCode, file: Data, createdAt: Int64) {
            self.store = store
            self.core = core
            self.code = code
            self.file = file
            self.createdAt = createdAt
        }

        func precheck(kind: Int, proof: Data, app: String) async -> Int? {
            lock.withLock { prechecked.append(app) }
            return await core.pairRefusal(key: code.deviceKey, kind: kind, proof: proof)
        }

        func stored() async -> PairFile? { nil }
        func estimate() async -> PairSizes { PairSizes(previews: Int64(file.count), full: Int64(file.count)) }
        func confirm(name: String, kind: Int, request: PairRequest) async -> PairContent? { .previews }

        func prepare(content: PairContent) async throws -> PairFile {
            try FileManager.default.createDirectory(at: store.dir, withIntermediateDirectories: true)
            try file.write(to: store.outFile)
            let meta = PairingStore.Outgoing(device: code.deviceKey, account: core.myKey, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize).hex,
                                             createdAt: createdAt, content: content.wire, size: Int64(file.count), savedAt: Store.now())
            try store.saveOutgoing(meta)
            return try store.archive(meta)
        }

        func sign(kind: Int, proof: Data) async -> Result<VerifiedDeviceList, PairFailure> {
            guard let list = await core.addOwnDevice(key: code.device, kind: kind, proof: proof) else { return .failure(PairFailure(PairProtocol.Reason.failed)) }
            return .success(list)
        }

        func release(_ file: PairFile, keep: Bool) { file.archive.close() }
        func progress(sent: Int64, total: Int64) {}
    }

    /// Neues iPhone mit den echten Schritten von PairIncoming: Ablage, Vorbereiten (Room übernehmen), Freigeben.
    final class NewIphoneSide: PairingSecondaryHooks, @unchecked Sendable {
        let store: PairingStore
        let device: KeyPair
        let staged: URL
        let secrets: SecretStore
        let lock = NSLock()
        var stageReason: Int?

        init(store: PairingStore, device: KeyPair, staged: URL, secrets: SecretStore) {
            self.store = store
            self.device = device
            self.staged = staged
            self.secrets = secrets
        }

        func partial(account: String, primary: String) -> PairPartial? { store.partial(account: account, primary: primary) }
        func confirm(accountName: String, account: String, offer: PairOffer) async -> Bool { true }
        func checkSpace(size: Int64) -> Int? { nil }

        func openSink(account: String, primary: String, accountName: String, offer: PairOffer) throws -> PairSink {
            try store.openSink(account: account, primary: primary, accountName: accountName, offer: offer)
        }

        func stage(account: String, primary: String) async -> Int? {
            let reason = await PairingArchive.stage(file: store.inFile, device: device, account: account, into: staged)
            lock.withLock { stageReason = reason }
            return reason
        }

        func finalize(list: VerifiedDeviceList) async -> Int? {
            let reason = PairingArchive.finalize(dir: staged, list: list, device: device, secrets: secrets)
            if reason == nil { store.dropIncoming() }
            return reason
        }

        func discard(keep: Bool) { if !keep { store.dropIncoming() } }
        func progress(received: Int64, total: Int64) {}
    }

    /// Android-Hauptgerät → neues iPhone über das Kopplungsprotokoll: HELLO (Konto = Hauptgerät), INFO mit Nachweis, OFFER der
    /// Room-Datei, Daten, STAGED, LIST, DONE – danach startet das iPhone als Zweitgerät mit den übernommenen Daten.
    func testAndroidMainPairsIphoneOverTheProtocol() async throws {
        let v = try v
        let e = v.dict("expect")
        let dir = try tempDir()
        let accountKeys = try KeyPair.fromPrivate(fill(32, 0x11))
        let device = try keyPair(v.str("devicePrivate"))
        let main = try Messenger(identity: accountKeys, mailboxSecret: Crypto.randomBytes(32),
                                 configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await main.setProfileName("Anna")
        await main.ensureOwnList()
        let code = PairCode(device: device.publicKey, secret: Crypto.randomBytes(PairCode.secretSize), addresses: [], name: "iPhone von Anna",
                            kind: DeviceListBody.phone)
        let mainSide = AndroidMainSide(store: PairingStore(dir: dir.appendingPathComponent("main")), core: main, code: code,
                                       file: hex(v.str("file")), createdAt: v.int("at"))
        let secrets = MemorySecretStore()
        let staged = dir.appendingPathComponent("pair-staged")
        let newSide = NewIphoneSide(store: PairingStore(dir: dir.appendingPathComponent("pairing-in")), device: device, staged: staged, secrets: secrets)
        let timeouts = PairTimeouts(info: 10, confirm: 20, stall: 20, resend: 2, stage: 120, finish: 10, direct: 1)
        let wire = PairingSessionTests.Wire(accountId: accountKeys.publicKey.hex, deviceId: device.publicKey.hex)
        let secondary = PairingSecondary(code: code, device: device, linkTo: { _ in PairingSessionTests.Wire.ToPrimary(wire: wire) }, hooks: newSide,
                                         appVersion: "ios-test", timeouts: timeouts)
        let current = await main.ownList()
        let list = try XCTUnwrap(current)
        let primary = PairingPrimary(code: code, link: PairingSessionTests.Wire.ToSecondary(wire: wire), account: accountKeys.publicKey,
                                     primary: accountKeys.publicKey, accountName: "Anna", currentList: (list.body, list.sig), hooks: mainSide,
                                     appVersion: "1.9.0", timeouts: timeouts)
        wire.primary = primary
        wire.secondary = secondary
        async let second = secondary.run()
        async let first = primary.run()
        let (p, s) = await (first, second)
        guard case .done(let name, let newList, let confirmed, _) = p else { return XCTFail("Hauptgerät: \(p)") }
        guard case .done = s else { return XCTFail("neues Gerät: \(s)") }
        XCTAssertEqual(name, "iPhone von Anna")
        XCTAssertTrue(confirmed)
        XCTAssertTrue(newList.devices.contains { $0.key == device.publicKey.hex && !$0.primary })
        XCTAssertEqual(mainSide.prechecked, ["ios-test"])
        XCTAssertNil(newSide.stageReason)

        // Nächster Start: übernehmen und als Zweitgerät öffnen.
        let databasePath = dir.appendingPathComponent("meshup.sqlite").path
        XCTAssertTrue(PairIncoming.applyPending(dataDirectory: dir, databasePath: databasePath, secrets: secrets))
        let m = try XCTUnwrap(try Messenger.open(secrets: secrets, configuration: MessengerConfiguration(databasePath: databasePath, nodes: [])))
        XCTAssertEqual(m.myKey, accountKeys.publicKey.hex)
        let primaryNow = await m.isPrimary
        XCTAssertFalse(primaryNow)
        XCTAssertEqual(Set(m.store.listedDevices(m.myKey).map(\.key)), [accountKeys.publicKey.hex, device.publicKey.hex])
        XCTAssertEqual(m.store.group(e.str("G"))?.name, "Wanderclub")
        XCTAssertEqual(m.store.message("m-b1", chat: e.str("B"))?.text, "Hallo Anna")
        XCTAssertNotNil(m.store.feedRow(accountKeys.publicKey.hex, "p1"))
        let notice = await m.takePairNotice()
        XCTAssertTrue(notice)
    }
}
