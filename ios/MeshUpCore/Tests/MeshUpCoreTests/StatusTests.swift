import XCTest
@testable import MeshUpCore

/// Status (Stories), Profilbilder und Info: Kodierung wie kotlinx (Vectors/kotlin-status.json aus IosStatusVectorsTest.kt) und
/// die Regeln von StoryRepository, IncomingHandler und Outbox der App – mit zwei Kernen im Speicher, die einander ihre
/// Umschläge direkt übergeben (wie über eine Verbindung).
final class StatusTests: XCTestCase {
    private let t0: Int64 = 1_791_090_200_000
    private let jpeg = Data([0xFF, 0xD8, 0xFF, 0xE0, 0, 16, 74, 70, 73, 70, 0, 1, 0xFF, 0xD9])
    private let banner = Data([0xFF, 0xD8, 7, 0xFF, 0xD9])

    // ---------------------------------------------------------------- Vektoren

    func testStatusVectorsReadAndWriteLikeKotlinx() throws {
        let vectors = try Repo.statusVectors
        let payloads = vectors.list("payloads")
        // Alles liest sich und kommt Byte für Byte gleich wieder heraus.
        for v in payloads {
            let bytes = hex(v.str("hex"))
            let decoded = try Payload.decode(bytes)
            XCTAssertEqual(try decoded.encode().hex, bytes.hex, v.str("name"))
            if case .unknown = decoded { XCTFail("\(v.str("name")): nicht erkannt") }
        }
        func bytes(_ name: String) throws -> Data { hex(try XCTUnwrap(payloads.first { $0.str("name") == name }, name).str("hex")) }
        func roundTrip(_ name: String, _ payload: Payload) throws {
            XCTAssertEqual(try payload.encode().hex, try bytes(name).hex, "\(name): schreiben")
            XCTAssertEqual(try Payload.decode(bytes(name)), payload, "\(name): lesen")
        }

        var text = StoryPayload(id: "5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35", sentAt: t0, kind: StoryKind.text,
                                text: "Schönes Wochenende @Anna https://3dns.eu", expiresInMs: 86_400_000)
        text.background = Int(Int32(bitPattern: 0xFF7B_47B8))
        text.font = 2
        text.textScale = 1.5
        text.link = LinkPreview(url: "https://3dns.eu", title: "3DNS", image: Data([1, 0xFE, 3]))
        text.noSave = true
        text.mentions = [Mention(id: String(repeating: "ab", count: 32), start: 19, length: 5)]
        XCTAssertEqual(text.background, -8_697_928)
        try roundTrip("story-text", .status(.story(text)))
        try roundTrip("story-text-plain", .status(.story(StoryPayload(id: "s-plain", sentAt: t0 + 1, kind: StoryKind.text, text: "Hallo", expiresInMs: 86_400_000))))
        var photo = StoryPayload(id: "s-photo", sentAt: t0 + 2, kind: StoryKind.image, text: "Am See", expiresInMs: 3_600_000)
        photo.image = jpeg
        photo.width = 1600
        photo.height = 1200
        try roundTrip("story-photo", .status(.story(photo)))
        try roundTrip("story-view", .status(.storyView(storyId: "s-photo", at: t0 + 10, liked: nil)))
        try roundTrip("story-view-liked", .status(.storyView(storyId: "s-photo", at: t0 + 11, liked: true)))
        try roundTrip("story-view-unliked", .status(.storyView(storyId: "s-photo", at: t0 + 12, liked: false)))
        try roundTrip("story-delete", .status(.storyDelete(ids: ["s-photo", "s-video"])))
        var reply = MessagePayload(id: "r1", sentAt: t0 + 20, text: "😍")
        reply.storyId = "s-photo"
        try roundTrip("msg-story-reply", .message(reply))
        var shared = MessagePayload(id: "sh1", sentAt: t0 + 21, text: "Hat einen Status geteilt")
        shared.sharedStory = "s-photo"
        try roundTrip("msg-shared-story", .message(shared))
        var profile = ProfilePayload(name: "Anna", version: t0 + 30, nodes: ["mesh-node1.3xd.eu:47480"])
        profile.about = "Bin unterwegs"
        profile.avatar = jpeg
        profile.banner = banner
        profile.pushEndpoint = "https://mesh-node1.3xd.eu/apns/00ff"
        try roundTrip("profile-avatar", .profile(profile))

        // Videostatus: das Manifest bleibt, wie es kam; gelesen wird, was die Anzeige braucht.
        guard case .status(.story(let video)) = try Payload.decode(bytes("story-video")), let file = video.file else { return XCTFail("story-video") }
        XCTAssertEqual(video.kind, StoryKind.video)
        XCTAssertEqual([video.width, video.height, video.durationMs], [720, 1280, 61_500])
        XCTAssertEqual(file.fileId, Data((0..<16).map { UInt8(truncatingIfNeeded: $0 * 7 - 60) }))
        XCTAssertEqual(file.name, "Status_5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35.mp4")
        XCTAssertEqual(file.mime, "video/mp4")
        XCTAssertEqual(file.size, 4_718_592)
        XCTAssertEqual(file.thumbnail, jpeg)
        XCTAssertEqual([file.width, file.height, file.durationMs], [720, 1280, 61_500])
        XCTAssertEqual(try StoryFile(encoded: file.encoded), file)

        let classes = vectors.list("classes")
        func classBytes(_ name: String) throws -> Data { hex(try XCTUnwrap(classes.first { $0.str("name") == name }, name).str("hex")) }
        var hidden = Hello(name: "Dominic", relay: false, aboutHidden: true)
        hidden.avatarHash = Data(repeating: 0xA5, count: 16)
        hidden.bannerHash = Data(repeating: 0x5A, count: 16)
        XCTAssertEqual(hidden.encode().hex, try classBytes("hello-avatar-hidden-about").hex)
        XCTAssertEqual(try Hello.decode(classBytes("hello-avatar-hidden-about")), hidden)
        var open = Hello(name: "Dominic", about: "Hallo 👋", relay: false)
        open.avatarHash = Data(repeating: 0x81, count: 16)
        XCTAssertEqual(open.encode().hex, try classBytes("hello-about-avatar").hex)
        XCTAssertEqual(try Hello.decode(classBytes("hello-about-avatar")), open)
        let link = LinkProfile(name: "Anna", about: "Bin unterwegs", avatar: jpeg, banner: banner, pushEndpoint: "https://mesh-node1.3xd.eu/apns/00ff")
        XCTAssertEqual(link.encode().hex, try classBytes("link-profile-avatar").hex)
        XCTAssertEqual(try LinkProfile.decode(classBytes("link-profile-avatar")), link)
        XCTAssertEqual(LinkProfile(name: "Anna").encode().hex, try classBytes("link-profile-hidden").hex)
        XCTAssertEqual(try LinkProfile.decode(classBytes("link-profile-hidden")), LinkProfile(name: "Anna"))
        XCTAssertEqual(AboutSignal(about: "Grüße aus Pirna ☀").encode().hex, try classBytes("about-unicode").hex)
        XCTAssertEqual(try AboutSignal.decode(classBytes("about-unicode")), AboutSignal(about: "Grüße aus Pirna ☀"))
    }

    // ---------------------------------------------------------------- Status zwischen zwei Kernen

    func testStoryTravelsOnlyDirectAndGathersViewsLikesAndReplies() async throws {
        let (a, aKeys) = try core()
        let (b, bKeys) = try core()
        befriend(a, b)
        let photo = Data(repeating: 0xAB, count: 2_000)
        let id = try await a.postStory(.photo(photo, width: 800, height: 600, caption: "  Am See  "))
        // Nie ins Postfach, kein Tunnel, kein Warten in der Share-Erweiterung – nur über direkte Verbindungen.
        XCTAssertTrue(a.store.pendingRecipients(now: Store.now()).isEmpty)
        XCTAssertTrue(a.store.mailboxCandidates(recipient: b.myKey, now: Store.now()).isEmpty)
        XCTAssertTrue(a.store.unsentRecipients(now: Store.now()).isEmpty)
        let sent = try await deliver(a, aKeys, to: b, bKeys)
        XCTAssertEqual(sent, ["story:\(id)"])

        let got = await b.stories()
        XCTAssertEqual(got.map(\.id), [id])
        XCTAssertEqual(got.first?.author, a.myKey)
        XCTAssertEqual(got.first?.text, "Am See")
        XCTAssertEqual(got.first?.hasImage, true)
        let image = await b.storyImage(id)
        XCTAssertEqual(image, photo)
        XCTAssertGreaterThan(got.first?.expiresAt ?? 0, Store.now() + StoryRules.ttlMs - 60_000)

        // Ansehen und Like gehen an den Verfasser; die Reihenfolge der Umschläge ist egal, es gilt der letzte Zeitpunkt.
        await b.markStoryViewed(id)
        await b.setStoryLiked(id, true)
        let viewed = await b.story(id)?.viewed
        XCTAssertEqual(viewed, true)
        let liked = await b.storyLiked(id)
        XCTAssertTrue(liked)
        try await deliver(b, bKeys, to: a, aKeys)
        var viewers = await a.storyViewers(id)
        XCTAssertEqual(viewers.map(\.viewer), [b.myKey])
        XCTAssertEqual(viewers.first?.liked, true)
        await b.setStoryLiked(id, false)
        try await deliver(b, bKeys, to: a, aKeys)
        viewers = await a.storyViewers(id)
        XCTAssertEqual(viewers.first?.liked, false)

        // Antwort: gewöhnliche Nachricht mit der ID des Status; geteilt: nur die ID, die Vorschau baut der Empfänger selbst.
        try await b.replyToStory(id, text: "😍")
        // Netz-Chats bekommen ihn nicht, und ein Fehlschlag hält die übrigen nicht auf; doppelt gewählt zählt einmal.
        let shared = await b.shareStory(id, to: ["x:bridge:1", a.myKey, a.myKey], text: "Hat einen Status geteilt")
        XCTAssertEqual([shared.sent, shared.skipped], [1, 1])
        XCTAssertTrue(shared.available)
        let unknown = await b.shareStory("weg", to: [a.myKey], text: "x")
        XCTAssertFalse(unknown.available)
        try await deliver(b, bKeys, to: a, aKeys)
        let messages = await a.messages(chat: b.myKey)
        XCTAssertEqual(messages.map(\.text), ["😍", "Hat einen Status geteilt"])
        XCTAssertEqual(messages.map(\.storyId), [id, id])
        XCTAssertEqual(messages.map(\.sharedStory), [false, true])
        let resolved = await a.sharedStory(id)
        XCTAssertEqual(resolved?.id, id)
        let mine = await b.messages(chat: a.myKey)
        XCTAssertEqual(mine.map(\.storyId), [id, id])

        // Gelöscht: bei allen Kontakten weg.
        await a.deleteStory(id)
        try await deliver(a, aKeys, to: b, bKeys)
        let after = await b.stories()
        XCTAssertTrue(after.isEmpty)
        let gone = await b.sharedStory(id)
        XCTAssertNil(gone)
    }

    func testReceivedStoriesFollowTheAppRules() async throws {
        let (b, _) = try core()
        let anna = String(repeating: "a", count: 64)
        let dora = String(repeating: "d", count: 64)
        let stranger = String(repeating: "c", count: 64)
        b.store.upsert(Contact(key: anna, name: "Anna", saved: true, createdAt: 1))
        b.store.upsert(Contact(key: dora, name: "Dora", saved: true, createdAt: 1))
        b.store.upsert(Contact(key: stranger, name: "Fremd", saved: false, createdAt: 1))
        func receive(_ from: String, _ p: StoryPayload) async throws { try await b.onStatusPayload(from, .story(p), arrival: arrival()) }

        // Nur von gespeicherten Kontakten.
        try await receive(stranger, StoryPayload(id: "s0", sentAt: 1, kind: StoryKind.text, text: "Hallo", expiresInMs: 3_600_000))
        var stories = await b.stories()
        XCTAssertTrue(stories.isEmpty)

        // Hintergrund nur aus der Palette, Schrift und Größe in den Grenzen; Laufzeit ab Empfang, Alter aus der Restlaufzeit.
        var text = StoryPayload(id: "s1", sentAt: 1, kind: StoryKind.text, text: "Hallo", expiresInMs: 3_600_000)
        text.background = 0x1234_5678
        text.font = 9
        text.textScale = .nan
        let now = Store.now()
        try await receive(anna, text)
        var stored = await b.story("s1")
        var s = try XCTUnwrap(stored)
        XCTAssertEqual(s.background, StoryRules.backgrounds[0])
        XCTAssertEqual(s.font, 2)
        XCTAssertEqual(s.textScale, 1)
        XCTAssertEqual(Double(s.expiresAt - now), 3_600_000, accuracy: 5_000)
        XCTAssertEqual(Double(s.createdAt - now), -23 * 3_600_000, accuracy: 5_000)
        XCTAssertEqual(StoryRules.textScale(9), 4)
        XCTAssertEqual(StoryRules.textScale(0.1), 0.5)
        XCTAssertEqual(StoryRules.textScale(.infinity), 1)

        // Gleicher Verfasser, gleiche ID: verworfen; anderer Verfasser: als „ID~Absender8“.
        text.text = "Doppelt"
        try await receive(anna, text)
        stored = await b.story("s1")
        XCTAssertEqual(stored?.text, "Hallo")
        try await receive(dora, text)
        stored = await b.story("s1~dddddddd")
        s = try XCTUnwrap(stored)
        XCTAssertEqual(s.author, dora)
        XCTAssertEqual(s.originalId, "s1")
        try await receive(dora, text)
        stories = await b.stories()
        XCTAssertEqual(stories.count, 2)

        // Abgelaufen bzw. zu lang: verworfen bzw. auf 24 Stunden gekürzt; leere Textstatus und zu große Fotos nicht.
        try await receive(anna, StoryPayload(id: "s2", sentAt: 1, kind: StoryKind.text, text: "Alt", expiresInMs: 0))
        try await receive(anna, StoryPayload(id: "s3", sentAt: 1, kind: StoryKind.text, text: "Lang", expiresInMs: 48 * 3_600_000))
        try await receive(anna, StoryPayload(id: "s4", sentAt: 1, kind: StoryKind.text, text: "   ", expiresInMs: 3_600_000))
        var big = StoryPayload(id: "s5", sentAt: 1, kind: StoryKind.image, expiresInMs: 3_600_000)
        big.image = Data(count: 700 * 1024 + 1)
        try await receive(anna, big)
        let s2 = await b.story("s2")
        let s4 = await b.story("s4")
        let s5 = await b.story("s5")
        XCTAssertNil(s2)
        XCTAssertNil(s4)
        XCTAssertNil(s5)
        stored = await b.story("s3")
        XCTAssertLessThanOrEqual(try XCTUnwrap(stored).expiresAt, Store.now() + StoryRules.ttlMs)

        // Video: Manifest und Vorschaubild; ohne video/* verworfen.
        guard case .status(.story(var video)) = try Payload.decode(statusVector("story-video")) else { return XCTFail("story-video") }
        try await receive(anna, video)
        stored = await b.story("s-video")
        let v = try XCTUnwrap(stored)
        XCTAssertEqual(v.file?.mime, "video/mp4")
        XCTAssertTrue(v.hasImage)
        let thumbnail = await b.storyImage("s-video")
        XCTAssertEqual(thumbnail, jpeg)
        video.id = "s-video2"
        video.file = try StoryFile(changing: XCTUnwrap(video.file), mime: "image/png")
        try await receive(anna, video)
        let noVideo = await b.story("s-video2")
        XCTAssertNil(noVideo)

        // Löschen nur eigener: Dora löscht „s1“ – das ist bei ihr „s1~dddddddd“; Annas bleibt.
        try await b.onStatusPayload(dora, .storyDelete(ids: ["s1", "s3"]), arrival: arrival())
        let annas = await b.story("s1")
        let doras = await b.story("s1~dddddddd")
        let s3 = await b.story("s3")
        XCTAssertNotNil(annas)
        XCTAssertNil(doras)
        XCTAssertNotNil(s3)

        // „Angesehen“ für fremde Status zählt nicht.
        try await b.onStatusPayload(dora, .storyView(storyId: "s1", at: 5, liked: true), arrival: arrival())
        let viewers = await b.storyViewers("s1")
        XCTAssertTrue(viewers.isEmpty)
    }

    func testLikesMergeByTheViewersClock() {
        var v = StoryRules.mergeView(nil, viewer: "x", at: 100, liked: nil, now: 1_000)
        XCTAssertEqual(v, StoryViewer(viewer: "x", viewedAt: 100))
        v = StoryRules.mergeView(v, viewer: "x", at: 300, liked: true, now: 1_000)
        v = StoryRules.mergeView(v, viewer: "x", at: 200, liked: false, now: 1_000)
        XCTAssertEqual(v, StoryViewer(viewer: "x", viewedAt: 100, liked: true, likedAt: 300))
        v = StoryRules.mergeView(v, viewer: "x", at: 5_000, liked: false, now: 1_000)
        XCTAssertEqual(v, StoryViewer(viewer: "x", viewedAt: 100, liked: false, likedAt: 5_000))
        XCTAssertEqual(StoryRules.nextLikeAt(last: 5_000, now: 1_000), 5_001)
        XCTAssertEqual(StoryRules.originalId("abc~12345678"), "abc")
        XCTAssertEqual(StoryRules.background(StoryRules.backgrounds[3]), StoryRules.backgrounds[3])
        XCTAssertEqual(StoryRules.backgrounds[0], -16_746_284)
    }

    func testLateContactsGetRunningStoriesAndBlockedLoseThem() async throws {
        let (a, aKeys) = try core()
        let (b, bKeys) = try core()
        let (c, cKeys) = try core()
        befriend(a, b)
        await a.contactsChanged()
        let id = try await a.postStory(.text("Guten Morgen", background: StoryRules.backgrounds[2], font: 1, textScale: 1.5))
        let first = try await deliver(a, aKeys, to: b, bKeys)
        XCTAssertEqual(first, ["story:\(id)"])
        let storedAtB = await b.story(id)
        let atB = try XCTUnwrap(storedAtB)
        XCTAssertEqual([atB.background, atB.font], [StoryRules.backgrounds[2], 1])
        XCTAssertEqual(atB.textScale, 1.5)

        // Neu gespeichert: bekommt die laufenden Status nachgeliefert.
        befriend(a, c)
        await a.contactsChanged()
        let late = try await deliver(a, aKeys, to: c, cKeys)
        XCTAssertEqual(late, ["story:\(id)"])
        let atC = await c.stories()
        XCTAssertEqual(atC.map(\.id), [id])
        XCTAssertLessThanOrEqual(atC.first?.expiresAt ?? .max, atB.expiresAt + 5_000)

        // „Nur teilen mit …“: Wer nicht dabei ist, bekommt weder neue noch nachgelieferte.
        var privacy = StoryPrivacySettings()
        privacy.mode = .only
        privacy.only = [b.myKey]
        privacy.allowSave = false
        await a.setStoryPrivacy(privacy)
        let restricted = await a.storyPrivacy
        XCTAssertEqual(restricted, privacy)
        let second = try await a.postStory(.text("Nur für Bea", background: StoryRules.backgrounds[0]))
        let none = try await deliver(a, aKeys, to: c, cKeys)
        XCTAssertEqual(none, [])
        let toB = try await deliver(a, aKeys, to: b, bKeys)
        XCTAssertEqual(toB, ["story:\(second)"])
        let secondAtB = await b.story(second)
        XCTAssertEqual(secondAtB?.noSave, true)

        // Blockiert: Die laufenden verschwinden bei ihm.
        await a.setBlocked(b.myKey, true)
        try await deliver(a, aKeys, to: b, bKeys)
        let left = await b.stories()
        XCTAssertTrue(left.isEmpty)
    }

    // ---------------------------------------------------------------- Profil

    func testOwnProfileFollowsVisibility() async throws {
        let (a, _) = try core()
        let saved = String(repeating: "b", count: 64)
        let stranger = String(repeating: "c", count: 64)
        let blocked = String(repeating: "d", count: 64)
        a.store.upsert(Contact(key: saved, name: "Bea", saved: true, createdAt: 1))
        a.store.upsert(Contact(key: stranger, name: "", saved: false, createdAt: 1))
        var b = Contact(key: blocked, name: "Böse", saved: false, createdAt: 1)
        b.blocked = true
        a.store.upsert(b)
        await a.setProfileName("Anna")
        let v0 = await a.profileVersion
        await a.updateProfile(name: "Anna", about: "  Bin unterwegs  ", avatar: .set(jpeg), banner: .set(banner))
        let v1 = await a.profileVersion
        XCTAssertGreaterThan(v1, v0)
        let about = await a.profileAbout
        XCTAssertEqual(about, "Bin unterwegs")

        // Alle dürfen alles: Info und Prüfsummen im Hello.
        var hello = await a.profileHello()
        XCTAssertEqual(hello.about, "Bin unterwegs")
        XCTAssertFalse(hello.aboutHidden)
        XCTAssertEqual(hello.avatarHash, ProfileRules.hash(jpeg))
        XCTAssertEqual(hello.bannerHash, ProfileRules.hash(banner))
        XCTAssertEqual(ProfileRules.hash(jpeg).count, 16)
        var link = await a.ownLinkProfile(for: stranger)
        XCTAssertEqual(link.avatar, jpeg)
        XCTAssertNil(link.pushEndpoint)

        // Nur Kontakte: Info verborgen im Hello, per ABOUT nur an Gespeicherte; Bilder ebenso.
        await a.setProfileVisibility(photo: .contacts, about: .contacts)
        hello = await a.profileHello()
        XCTAssertEqual(hello.about, "")
        XCTAssertTrue(hello.aboutHidden)
        XCTAssertNotNil(hello.avatarHash)
        link = await a.ownLinkProfile(for: stranger)
        XCTAssertEqual(link, LinkProfile(name: "Anna"))
        link = await a.ownLinkProfile(for: saved)
        XCTAssertEqual(link.about, "Bin unterwegs")
        XCTAssertEqual(link.banner, banner)
        let aboutStranger = await a.aboutFor(stranger)
        let aboutSaved = await a.aboutFor(saved)
        XCTAssertEqual(aboutStranger, AboutSignal(hidden: true))
        XCTAssertEqual(aboutSaved, AboutSignal(about: "Bin unterwegs"))

        // Niemand: keine Prüfsummen mehr – Gegenstellen löschen das alte Bild schon beim Verbinden.
        await a.setProfileVisibility(photo: .nobody, about: .everyone)
        hello = await a.profileHello()
        XCTAssertNil(hello.avatarHash)
        XCTAssertNil(hello.bannerHash)
        XCTAssertEqual(hello.about, "Bin unterwegs")

        // Profil-Umschlag: Blockierte bekommen weder Bild noch Info noch Nodes.
        await a.setProfileVisibility(photo: .everyone, about: .everyone)
        let toSaved = await a.profilePayload(for: saved, intro: false)
        XCTAssertEqual(toSaved.avatar, jpeg)
        XCTAssertEqual(toSaved.about, "Bin unterwegs")
        let toBlocked = await a.profilePayload(for: blocked, intro: false)
        XCTAssertNil(toBlocked.avatar)
        XCTAssertEqual(toBlocked.about, "")
        XCTAssertEqual(toBlocked.nodes, [])
        XCTAssertNil(toBlocked.pushEndpoint)

        await a.updateProfile(name: "Anna", about: "Bin unterwegs", avatar: .remove, banner: .keep)
        hello = await a.profileHello()
        XCTAssertNil(hello.avatarHash)
        XCTAssertNotNil(hello.bannerHash)
        let own = await a.ownAvatar()
        XCTAssertNil(own)
    }

    func testPeerProfileIsTakenFromProfileHelloLinkAndAbout() async throws {
        let (b, _) = try core()
        let anna = String(repeating: "a", count: 64)
        b.store.upsert(Contact(key: anna, name: "Anna", saved: true, createdAt: 1))
        var p = ProfilePayload(name: "Anna", version: 5)
        p.about = "Hi"
        p.avatar = jpeg
        p.pushEndpoint = "https://mesh-node1.3xd.eu/apns/00ff"
        try await b.envelopeOpened(sender: anna, payload: Payload.profile(p).encode(), arrival: arrival())
        var profile = await b.peerProfile(anna)
        XCTAssertEqual(profile.about, "Hi")
        XCTAssertEqual(profile.avatarHash, ProfileRules.hash(jpeg).hex)
        XCTAssertEqual(profile.pushEndpoint, "https://mesh-node1.3xd.eu/apns/00ff")
        let avatar = await b.avatar(of: anna)
        XCTAssertEqual(avatar, jpeg)

        // Ältere Version: nichts.
        var old = ProfilePayload(name: "Anna", version: 4)
        old.about = "Alt"
        try await b.envelopeOpened(sender: anna, payload: Payload.profile(old).encode(), arrival: arrival())
        profile = await b.peerProfile(anna)
        XCTAssertEqual(profile.about, "Hi")

        // Prüfsumme im Hello: gleich = nichts anfragen, anders = PROFILE_REQUEST.
        var need = await b.needsProfileMedia(anna, avatarHash: ProfileRules.hash(jpeg), bannerHash: nil)
        XCTAssertFalse(need)
        need = await b.needsProfileMedia(anna, avatarHash: Data(repeating: 1, count: 16), bannerHash: nil)
        XCTAssertTrue(need)
        need = await b.needsProfileMedia(String(repeating: "e", count: 64), avatarHash: Data(repeating: 1, count: 16), bannerHash: nil)
        XCTAssertFalse(need, "nur für Kontakte")

        // Hello mit verborgener Info lässt sie stehen; ohne Prüfsumme ist das Bild weg.
        let connected = await b.peerConnected(anna, hello: Hello(name: "Anna", relay: false, aboutHidden: true))
        XCTAssertTrue(connected)
        profile = await b.peerProfile(anna)
        XCTAssertEqual(profile.about, "Hi")
        XCTAssertNil(profile.avatarHash)
        let removed = await b.avatar(of: anna)
        XCTAssertNil(removed)

        // ABOUT: verborgen ändert nichts, sonst übernehmen (höchstens 140 UTF-16-Einheiten).
        await b.peerAbout(anna, AboutSignal(hidden: true))
        await b.peerAbout(anna, AboutSignal(about: String(repeating: "ä", count: 200)))
        profile = await b.peerProfile(anna)
        XCTAssertEqual(profile.about.utf16.count, ProfileRules.maxAbout)

        // LinkProfile ist vollständig: Bild da = übernehmen, fehlt es = löschen; keine http-Push-Adressen.
        await b.peerProfile(anna, LinkProfile(name: "Anna B.", about: "Neu", avatar: jpeg, banner: banner, pushEndpoint: "http://x.example/push"))
        profile = await b.peerProfile(anna)
        XCTAssertEqual(profile.about, "Neu")
        XCTAssertEqual(profile.bannerHash, ProfileRules.hash(banner).hex)
        XCTAssertNil(profile.pushEndpoint)
        let renamed = await b.contact(anna)?.name
        XCTAssertEqual(renamed, "Anna B.")
        await b.peerProfile(anna, LinkProfile(name: "Anna B."))
        profile = await b.peerProfile(anna)
        XCTAssertNil(profile.avatarHash)
        XCTAssertNil(profile.bannerHash)
        XCTAssertEqual(profile.about, "")
        XCTAssertEqual(ProfileRules.about("👋" + String(repeating: "x", count: 139)).utf16.count, 140)
        XCTAssertEqual(ProfileRules.about(String(repeating: "x", count: 139) + "👋").utf16.count, 139, "kein halbes Zeichen")
    }

    // ---------------------------------------------------------------- Videostatus

    /// Eigenes Video: Manifest im Status, Datei sofort lokal; beim Empfänger angemeldet und (klein) gleich gewünscht, das
    /// Vorschaubild liegt als Bild des Status. Zu lange Videos lehnt postStory ab.
    func testVideoStoryCarriesManifestAndRegistersTheFile() async throws {
        let (a, aKeys) = try core()
        let (b, bKeys) = try core()
        befriend(a, b)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("story-video-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent("clip.mp4")
        let bytes = Data((0..<300_000).map { UInt8(truncatingIfNeeded: $0 &* 7) })
        try bytes.write(to: url)
        let thumb = Data(repeating: 0xD8, count: 1_500)

        do {
            _ = try await a.postStory(.video(url, width: 720, height: 1280, durationMs: StoryRules.maxVideoMs + 1, thumbnail: thumb, caption: nil))
            XCTFail("zu lang")
        } catch {}

        let id = try await a.postStory(.video(url, width: 720, height: 1280, durationMs: 12_300, thumbnail: thumb, caption: "Am Strand"))
        let own = await a.story(id)
        let file = try XCTUnwrap(own?.file)
        XCTAssertEqual(file.mime, "video/mp4")
        XCTAssertEqual(file.size, Int64(bytes.count))
        XCTAssertEqual([file.width, file.height, file.durationMs], [720, 1280, 12_300])
        XCTAssertEqual(file.thumbnail, thumb)
        let ownURL = await a.storyVideoURL(id)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(ownURL)), bytes)
        let ownThumb = await a.storyImage(id)
        XCTAssertEqual(ownThumb, thumb)

        let sent = try await deliver(a, aKeys, to: b, bKeys)
        XCTAssertEqual(sent, ["story:\(id)"])
        let received = await b.story(id)
        let got = try XCTUnwrap(received)
        XCTAssertEqual(got.kind, StoryKind.video)
        XCTAssertEqual(got.file?.fileId, file.fileId)
        XCTAssertEqual(got.durationMs, 12_300)
        XCTAssertEqual(got.text, "Am Strand")
        let gotThumb = await b.storyImage(id)
        XCTAssertEqual(gotThumb, thumb)
        // Angemeldet und gewünscht (unter 30 MB), aber noch nicht da – die Blöcke kämen P2P.
        try await eventually("angemeldet") { await b.storyVideoProgress(id) != nil }
        let progress = await b.storyVideoProgress(id)
        XCTAssertEqual(progress?.wanted, true)
        XCTAssertEqual(progress?.complete, false)
        let missing = await b.storyVideoURL(id)
        XCTAssertNil(missing)

        // Löschen nimmt die eigene Datei mit.
        await a.deleteStory(id)
        let gone = await a.storyVideoURL(id)
        XCTAssertNil(gone)
    }

    // ---------------------------------------------------------------- Hilfen

    private func core() throws -> (Messenger, KeyPair) {
        let keys = KeyPair.generate()
        let m = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        return (m, keys)
    }

    /// Beide speichern einander.
    private func befriend(_ a: Messenger, _ b: Messenger) {
        a.store.upsert(Contact(key: b.myKey, name: "B", saved: true, createdAt: 1))
        b.store.upsert(Contact(key: a.myKey, name: "A", saved: true, createdAt: 1))
    }

    private func arrival() -> EnvelopeArrival {
        EnvelopeArrival(envelopeId: "00", via: .lan, fromSender: true, hops: 0, expiresAt: 0, mailbox: false, ack: nil)
    }

    /// Alles, was [from] an [to] versiegelt hat, bei [to] öffnen – wie über eine direkte Verbindung; liefert die Kennungen.
    @discardableResult
    private func deliver(_ from: Messenger, _ fromKeys: KeyPair, to: Messenger, _ toKeys: KeyPair) async throws -> [String] {
        let tag = EnvelopeCrypto.tagFor(toKeys.publicKey).hex
        var out = [String]()
        for id in from.store.envelopeIds(tag: tag, now: Store.now()) {
            let stored = try XCTUnwrap(from.store.envelope(id))
            let envelope = try Envelope.decode(stored.data)
            let opened = try EnvelopeCrypto.open(toKeys, envelope)
            XCTAssertEqual(opened.senderKey, fromKeys.publicKey)
            let arrival = EnvelopeArrival(envelopeId: id, via: .lan, fromSender: true, hops: 0, expiresAt: envelope.expiresAt, mailbox: false, ack: nil)
            try await to.envelopeOpened(sender: from.myKey, payload: opened.payload, arrival: arrival)
            from.store.deleteEnvelope(id)
            if let m = stored.messageId { out.append(m) }
        }
        return out
    }

    private func statusVector(_ name: String) throws -> Data {
        hex(try XCTUnwrap(try Repo.statusVectors.list("payloads").first { $0.str("name") == name }, name).str("hex"))
    }
}

private extension StoryFile {
    /// Dasselbe Manifest mit anderem MIME-Typ (für den Test).
    init(changing file: StoryFile, mime: String) throws {
        guard case .map(var pairs) = file.raw, let i = pairs.firstIndex(where: { $0.key == .text("mime") }) else { throw CBORError("kein Manifest") }
        pairs[i] = CBORPair(key: .text("mime"), value: .text(mime))
        try self.init(.map(pairs))
    }
}
