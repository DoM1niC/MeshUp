import Foundation
import XCTest
@testable import MeshUpCore

/// Dieses iPhone als Hauptgerät mit einem Zweitgerät (Tablet): Das Tablet ist nur ein zweiter Schlüssel in der signierten
/// Liste des Hauptgeräts – was es schickt, entsteht hier als Payload in seiner Hülle; was das Hauptgerät ihm schickt, öffnet
/// der Test mit seinem Schlüssel. Kontakte sind echte Kerne (SocialPeer), der Lückenfüller läuft mit GapPeer gegen ein
/// Tablet im Speicher.
final class OwnSyncMessengerTests: XCTestCase {
    private var main: SocialPeer!
    private var anna: SocialPeer!
    private var tablet: KeyPair!
    private var tabletKey: String { tablet.publicKey.hex }

    override func setUp() async throws {
        main = try await SocialPeer.make("Ich")
        anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([main, anna])
        await main.core.ensureOwnList()
        tablet = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: main.keys.publicKey)
        let added = await main.core.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
        XCTAssertNotNil(added)
        await main.core.refreshSettingsSnapshot()
        await main.core.syncStickers()
        _ = try toTablet()
    }

    // ---------------------------------------------------------------- Hilfen

    private func arrival() -> EnvelopeArrival {
        EnvelopeArrival(envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + Envelope.ttlMs,
                        mailbox: false, ack: nil)
    }

    /// Vom Tablet in seiner Absender-Hülle („mdd“, wie ein Zweitgerät der App an eigene Geräte schreibt).
    private func fromTablet(_ payload: Payload) async throws {
        let version = await main.core.ownListVersion
        let hull = Payload.device(.fromDevice(listVersion: version, inner: try payload.encode(), senderVersion: version))
        try await main.core.envelopeOpened(sender: tabletKey, payload: try hull.encode(), arrival: arrival())
    }

    private func own(_ chat: String?, _ inner: Payload, relay: [String] = [], tag: String? = nil, mirror: Bool = true) throws -> Payload {
        .device(.own(OwnPayload(chat: chat, inner: try inner.encode(), mirror: mirror, relay: relay, tag: tag)))
    }

    /// Was beim Tablet ankäme (ausgepackt aus der Hülle „md“); danach ist der Briefkasten leer.
    private func toTablet() throws -> [Payload] {
        var out = [Payload]()
        for e in main.core.store.mailboxCandidates(recipient: tabletKey, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(tablet, try Envelope.decode(e.data))
            var p = try Payload.decode(opened.payload)
            if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
            out.append(p)
            main.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    /// Nur die Abgleich-Inhalte („own“) samt Chat.
    private func ownToTablet() throws -> [(chat: String?, inner: Payload)] {
        try toTablet().compactMap { p in
            guard case .device(.own(let o)) = p else { return nil }
            return (o.chat, try Payload.decode(o.inner))
        }
    }

    private func incoming(_ text: String, id: String) async throws {
        let inner = try Payload.message(MessagePayload(id: id, sentAt: Store.now(), text: text)).encode()
        try await main.core.envelopeOpened(sender: anna.key, payload: inner, arrival: arrival())
    }

    // ---------------------------------------------------------------- Abgleich: Eingang vom Tablet

    func testMessageSentOnTabletAppearsHereAsSentWithoutNotification() async throws {
        let m = MessagePayload(id: "tab-1", sentAt: Store.now() - 1000, text: "vom Tablet")
        try await fromTablet(try own(anna.key, .message(m), tag: m.id))
        let stored = try XCTUnwrap(main.core.store.message("tab-1", chat: anna.key))
        XCTAssertTrue(stored.outgoing)
        XCTAssertEqual(stored.status, .sent)
        XCTAssertTrue(stored.read)
        XCTAssertEqual(stored.text, "vom Tablet")
        // Noch einmal (doppelt zugestellt): unverändert.
        try await fromTablet(try own(anna.key, .message(m), tag: m.id))
        XCTAssertEqual(main.core.store.messages(chat: anna.key).filter { $0.id == "tab-1" }.count, 1)
        // Bearbeitet und für alle gelöscht – auch hier.
        try await fromTablet(try own(anna.key, .edit(id: "tab-1", text: "korrigiert", editedAt: Store.now()), tag: "tab-1"))
        XCTAssertEqual(main.core.store.message("tab-1", chat: anna.key)?.text, "korrigiert")
        try await fromTablet(try own(anna.key, .delete(ids: ["tab-1"])))
        XCTAssertEqual(main.core.store.message("tab-1", chat: anna.key)?.deleted, true)
    }

    func testReadOnTabletReadsHereAndBeforeArrival() async throws {
        try await incoming("eins", id: "in-1")
        XCTAssertEqual(main.core.store.message("in-1", chat: anna.key)?.read, false)
        try await fromTablet(try own(anna.key, .readReceipt(ids: ["in-1", "in-2"], at: Store.now())))
        XCTAssertEqual(main.core.store.message("in-1", chat: anna.key)?.read, true)
        // „in-2“ kam dort zuerst an: hier gleich gelesen (keine Benachrichtigung).
        try await incoming("zwei", id: "in-2")
        XCTAssertEqual(main.core.store.message("in-2", chat: anna.key)?.read, true)
        XCTAssertTrue(main.core.store.ownPending("in-2").isEmpty)
    }

    func testReadAlongIsReadOnTheTabletToo() async throws {
        await main.core.setOpenChat(anna.key)
        _ = try ownToTablet()
        try await incoming("eins", id: "mit-1")
        try await incoming("zwei", id: "mit-2")
        await main.core.flushLiveReads()
        let receipts = try ownToTablet().compactMap { p -> [String]? in if case .readReceipt(let ids, _) = p.inner { return ids } else { return nil } }
        XCTAssertEqual(receipts, [["mit-1", "mit-2"]])
    }

    func testDeletedForMeOnTabletIsGoneAndStaysGone() async throws {
        try await incoming("weg", id: "in-3")
        try await fromTablet(try own(nil, .device(.deleteMe(ids: ["in-3", "in-4"]))))
        XCTAssertNil(main.core.store.message("in-3", chat: anna.key))
        XCTAssertEqual(main.core.store.deletedForMe(["in-3", "in-4"]), ["in-3", "in-4"])
        // Kommt die andere erst jetzt: gar nicht erst speichern.
        try await incoming("auch weg", id: "in-4")
        XCTAssertNil(main.core.store.message("in-4", chat: anna.key))
    }

    // ---------------------------------------------------------------- Live-Standort

    func testLiveLocationOfTheTabletIsShownButNeverMeasuredHere() async throws {
        let at = Store.now() - 1000
        var m = MessagePayload(id: "live-1", sentAt: at, text: "")
        m.location = LocationInfo(lat: 52.5, lon: 13.4, accuracy: 5, liveUntil: at + 900_000)
        try await fromTablet(try own(anna.key, .message(m), tag: m.id))
        func location() -> MessageMedia.Location? { main.core.store.media(chat: anna.key, id: "live-1")?.location }
        XCTAssertEqual(location()?.device, tabletKey)
        XCTAssertEqual(location()?.isActive(now: Store.now()), true)
        // Auf der Karte ja, aber dieses iPhone teilt seinen Ort nicht hinein.
        let shown = await main.core.liveLocations(), mine = await main.core.activeLiveLocations()
        XCTAssertEqual(shown.map(\.messageId), ["live-1"])
        XCTAssertTrue(mine.isEmpty)
        await main.core.updateLiveLocation("live-1", in: anna.key, lat: 1, lon: 1, accuracy: 1)
        XCTAssertEqual(location()?.lat, 52.5)
        // Neue Position von dort; eine ältere überholt sie nicht.
        try await fromTablet(try own(anna.key, .media(.locationUpdate(LocationUpdate(messageId: "live-1", lat: 52.6, lon: 13.5, accuracy: 7, at: at + 500, liveUntil: at + 900_000)))))
        try await fromTablet(try own(anna.key, .media(.locationUpdate(LocationUpdate(messageId: "live-1", lat: 40, lon: 10, accuracy: 7, at: at + 100, liveUntil: at + 900_000)))))
        XCTAssertEqual(location()?.lat, 52.6)
        // „Beenden“ hier geht an die Kontakte und an das Tablet zurück.
        _ = try toTablet()
        await main.core.stopLiveLocation("live-1", in: anna.key)
        XCTAssertEqual(location()?.isActive(now: Store.now()), false)
        let sent = try ownToTablet().compactMap { p -> LocationUpdate? in if case .media(.locationUpdate(let u)) = p.inner { return u } else { return nil } }
        XCTAssertEqual(sent.map(\.messageId), ["live-1"])
        XCTAssertEqual(sent.first.map { $0.liveUntil <= $0.at }, true)
    }

    func testOwnLiveLocationGoesToTheTabletAndEndsFromThere() async throws {
        _ = try toTablet()
        let id = try await main.core.sendLocation(lat: 48.1, lon: 11.5, accuracy: 5, to: anna.key, liveForMs: 900_000)
        await main.core.updateLiveLocation(id, in: anna.key, lat: 48.2, lon: 11.6, accuracy: 5)
        await main.core.updateLiveLocation(id, in: anna.key, lat: 48.3, lon: 11.7, accuracy: 5)
        // Nur der neueste Stand wartet auf das Tablet.
        let sent = try ownToTablet().compactMap { p -> LocationUpdate? in if case .media(.locationUpdate(let u)) = p.inner { return u } else { return nil } }
        XCTAssertEqual(sent.map(\.lat), [48.3])
        let running = await main.core.activeLiveLocations()
        XCTAssertEqual(running.map(\.messageId), [id])
        // Eine Position vom Tablet gilt hier nicht, ein Ende schon.
        let now = Store.now()
        try await fromTablet(try own(anna.key, .media(.locationUpdate(LocationUpdate(messageId: id, lat: 1, lon: 1, accuracy: 5, at: now, liveUntil: now + 60_000)))))
        XCTAssertEqual(main.core.store.media(chat: anna.key, id: id)?.location?.lat, 48.3)
        try await fromTablet(try own(anna.key, .media(.locationUpdate(LocationUpdate(messageId: id, lat: 48.3, lon: 11.7, accuracy: 5, at: now, liveUntil: now)))))
        let after = await main.core.activeLiveLocations()
        XCTAssertTrue(after.isEmpty)
    }

    // ---------------------------------------------------------------- Linkvorschauen (Konto-Einstellung)

    func testLinkPreviewSettingIsSyncedAndAnOldSnapshotDoesNotOverwriteIt() async throws {
        // Stand einer älteren Version, die den Namen noch nicht kannte.
        var old = try XCTUnwrap(main.core.store.setting("devices.snap.settings").flatMap { try? JSONDecoder().decode([String: String].self, from: Data($0.utf8)) })
        old[AccountSync.linkPreviews] = nil
        main.core.store.setSetting("devices.snap.settings", String(decoding: try JSONEncoder().encode(old), as: UTF8.self))
        await main.core.completeSettingsSnapshot()
        _ = try toTablet()
        func change(_ body: (inout PrivacySettings) -> Void) async throws -> [String: String] {
            var p = await main.core.privacy
            body(&p)
            await main.core.setPrivacy(p)
            var out = [String: String]()
            for case .device(.ownSettings(let entries)) in try ownToTablet().map(\.inner) { for e in entries { out[e.key] = e.value } }
            return out
        }
        let first = try await change { $0.typingIndicators = false }
        XCTAssertEqual(first, [AccountSync.typing: "0"])
        let second = try await change { $0.linkPreviews = false }
        XCTAssertEqual(second, [AccountSync.linkPreviews: "0"])
        try await fromTablet(try own(nil, .device(.ownSettings([OwnSetting(key: AccountSync.linkPreviews, value: "1", at: Store.now() + 10_000)]))))
        let now = await main.core.privacy
        XCTAssertTrue(now.linkPreviews)
    }

    // ---------------------------------------------------------------- Status aus Netzen

    func testRunningNetStoriesAreHandedOverOnce() async throws {
        let bridge = KeyPair.generate().publicKey.hex
        let author = NetIds.ghost(bridge, "whatsapp", "@whatsapp_1:bridge.meshup.invalid"), chat = NetIds.chat(bridge, "!status:bridge.meshup.invalid")
        var story = StoryPayload(id: "w1", sentAt: Store.now() - 60_000, kind: StoryKind.text, text: "Sonne!", expiresInMs: StoryRules.ttlMs)
        story.font = 1
        let handed = OwnNetStory(bridge: bridge, author: author, network: "whatsapp", chat: chat, event: "$s1", at: story.sentAt, story: story, viewed: true)
        // Bridge hier nicht gekoppelt: verworfen.
        try await fromTablet(try own(nil, .device(.ownNetStory(handed))))
        let id = NetStoryRules.storyId(bridge: bridge, eventId: "$s1")
        XCTAssertNil(main.core.store.story(id))
        var b = NetBridge(key: bridge, name: "Bridge", createdAt: 1)
        b.pairedAt = 1
        main.core.store.upsertNetBridge(b)
        try await fromTablet(try own(nil, .device(.ownNetStory(handed))))
        let stored = try XCTUnwrap(main.core.store.story(id))
        XCTAssertEqual(stored.author, author)
        XCTAssertEqual(stored.text, "Sonne!")
        XCTAssertTrue(stored.viewed)
        XCTAssertEqual(main.core.store.netStory(id)?.chat, chat)
        // Fremder Verfasser: gehört nicht zur Bridge.
        var wrong = handed
        wrong.author = anna.key
        wrong.event = "$s2"
        try await fromTablet(try own(nil, .device(.ownNetStory(wrong))))
        XCTAssertNil(main.core.store.story(NetStoryRules.storyId(bridge: bridge, eventId: "$s2")))
        // Und andersherum: das Hauptgerät reicht laufende einmal nach.
        _ = try toTablet()
        await main.core.handOverNetStories()
        let out = try ownToTablet().compactMap { p -> OwnNetStory? in if case .device(.ownNetStory(let s)) = p.inner { return s } else { return nil } }
        XCTAssertEqual(out.map(\.event), ["$s1"])
        XCTAssertEqual(out.first?.author, author)
        XCTAssertEqual(out.first?.story.text, "Sonne!")
        XCTAssertEqual(out.first?.viewed, true)
        await main.core.handOverNetStories()
        XCTAssertTrue(try ownToTablet().isEmpty)
    }

    func testContactAndChatFromTabletLastChangeWins() async throws {
        let now = Store.now()
        try await fromTablet(try own(nil, .device(.ownContact(OwnContact(key: anna.key, at: now + 10, alias: "Anni")))))
        XCTAssertEqual(main.core.store.contact(anna.key)?.alias, "Anni")
        // Älter: bleibt.
        try await fromTablet(try own(nil, .device(.ownContact(OwnContact(key: anna.key, at: now, alias: "Alt")))))
        XCTAssertEqual(main.core.store.contact(anna.key)?.alias, "Anni")
        try await fromTablet(try own(anna.key, .device(.ownChat(OwnChat(chat: anna.key, at: now + 20, pinned: true, muted: true, favorite: true)))))
        let s = main.core.store.chatSettings(anna.key)
        XCTAssertTrue(s.pinned)
        XCTAssertTrue(s.muted)
        XCTAssertEqual(main.core.store.chatFlags()[anna.key]?.favorite, true)
        // Einstellungen: Lesebestätigungen aus, mit Uhr.
        try await fromTablet(try own(nil, .device(.ownSettings([OwnSetting(key: AccountSync.readReceipts, value: "0", at: now + 30)]))))
        let receipts = await main.core.privacy.readReceipts
        XCTAssertFalse(receipts)
        // Anrufliste: ein Anruf vom Tablet.
        let callId = "0123456789abcdef"
        try await fromTablet(try own(nil, .device(.ownCall(OwnCall(id: callId, peer: anna.key, outgoing: true, startedAt: now - 60_000, durationSec: 42,
                                                                 status: CallStatus.completed.rawValue, video: false)))))
        XCTAssertEqual(main.core.store.call(callId)?.durationSec, 42)
        try await fromTablet(try own(nil, .device(.ownCallDelete(ids: [callId], upTo: 0))))
        XCTAssertNil(main.core.store.call(callId))
    }

    // ---------------------------------------------------------------- Abgleich: Ausgang ans Tablet

    func testLocalChangesGoToTablet() async throws {
        try await incoming("lies mich", id: "in-5")
        await main.core.markRead(chat: anna.key)
        await main.core.rename(anna.key, alias: "Annchen")
        await main.core.setFavorite(anna.key, true)
        await main.core.updateChat(anna.key) { $0.pinned = true }
        await main.core.deleteForMe(["in-5"], in: anna.key)
        var p = await main.core.privacy
        p.typingIndicators = false
        await main.core.setPrivacy(p)
        let sent = try ownToTablet()
        XCTAssertTrue(sent.contains { if case .readReceipt(let ids, _) = $0.inner { return ids == ["in-5"] && $0.chat == anna.key } else { return false } })
        XCTAssertTrue(sent.contains { if case .device(.ownContact(let c)) = $0.inner { return c.alias == "Annchen" && c.key == anna.key } else { return false } })
        XCTAssertTrue(sent.contains { if case .device(.ownChat(let c)) = $0.inner { return c.favorite == true } else { return false } })
        XCTAssertTrue(sent.contains { if case .device(.ownChat(let c)) = $0.inner { return c.pinned == true } else { return false } })
        XCTAssertTrue(sent.contains { if case .device(.deleteMe(let ids)) = $0.inner { return ids == ["in-5"] } else { return false } })
        XCTAssertTrue(sent.contains { if case .device(.ownSettings(let e)) = $0.inner { return e.map(\.key) == [AccountSync.typing] && e.first?.value == "0" } else { return false } })
        // Die Uhren stehen hier: eine ältere Änderung vom Tablet setzt sich nicht durch.
        let at = try XCTUnwrap(main.core.store.ownClock(OwnStateRules.contactItem(anna.key, OwnStateRules.alias)))
        try await fromTablet(try own(nil, .device(.ownContact(OwnContact(key: anna.key, at: at - 1, alias: "Älter")))))
        XCTAssertEqual(main.core.store.contact(anna.key)?.alias, "Annchen")
    }

    func testOwnMessageIsMirroredToTablet() async throws {
        _ = try await main.core.sendText("an Anna", to: anna.key)
        let sent = try ownToTablet()
        XCTAssertTrue(sent.contains { if case .message(let m) = $0.inner { return m.text == "an Anna" && $0.chat == anna.key } else { return false } })
    }

    func testChatListAndBroadcastGoToTabletWithClocks() async throws {
        let list = ChatList(id: UUID().uuidString.lowercased(), name: "Familie", emoji: "🏠", color: 1, position: 0, chats: [anna.key])
        await main.core.saveChatList(list)
        let bc = try await main.core.createBroadcastList(name: "Rund", recipients: [anna.key])
        let sent = try ownToTablet()
        let l = try XCTUnwrap(sent.compactMap { if case .device(.ownChatList(let l)) = $0.inner { return l } else { return nil } }.first)
        XCTAssertEqual(l.id, list.id)
        XCTAssertEqual(l.name, "Familie")
        XCTAssertEqual(l.chats, [anna.key])
        XCTAssertFalse(l.clocks.isEmpty)
        let b = try XCTUnwrap(sent.compactMap { if case .device(.ownBroadcast(let b)) = $0.inner { return b } else { return nil } }.first)
        XCTAssertEqual(BroadcastRules.idPrefix + b.id, bc)
        XCTAssertEqual(b.recipients.map(\.key.hex), [anna.key])
        // Vom Tablet gelöscht: hier auch.
        try await fromTablet(try own(b.id, .device(.ownChat(OwnChat(chat: b.id, at: Store.now() + 1000, cleared: Store.now() + 1000, deleted: true)))))
        let gone = main.core.store.broadcastList(bc)
        XCTAssertNil(gone)
    }

    func testOwnStoriesAndViewsBothWays() async throws {
        // Hier gepostet: auf dem Tablet als eigener; hier gelöscht: dort auch.
        let mine = try await main.core.postStory(.text("Von hier", background: StoryRules.backgrounds[1]))
        let posted = try ownToTablet().compactMap { if case .status(.story(let s)) = $0.inner, $0.chat == nil { return s } else { return nil } }
        XCTAssertEqual(posted.map(\.id), [mine])
        XCTAssertEqual(posted.first?.text, "Von hier")
        await main.core.deleteStory(mine)
        let deleted = try ownToTablet().compactMap { if case .status(.storyDelete(let ids)) = $0.inner { return ids } else { return nil } }
        XCTAssertEqual(deleted, [[mine]])
        // Auf dem Tablet gepostet: hier als eigener, schon gesehen; dort gelöscht: hier auch.
        let p = StoryPayload(id: "tab-story-1", sentAt: Store.now(), kind: StoryKind.text, text: "Vom Tablet", expiresInMs: 3_600_000)
        try await fromTablet(try own(nil, .status(.story(p))))
        let s = try XCTUnwrap(main.core.store.story("tab-story-1"))
        XCTAssertEqual(s.author, main.key)
        XCTAssertTrue(s.viewed)
        XCTAssertGreaterThan(s.expiresAt, Store.now() + 3_500_000)
        try await fromTablet(try own(nil, .status(.storyDelete(ids: ["tab-story-1"]))))
        XCTAssertNil(main.core.store.story("tab-story-1"))
        // Annas Status hier angesehen: das Tablet erfährt es (Verfasser als Chat).
        // (Status-Umschläge gehen nur direkt, nie ins Postfach: hier unmittelbar geöffnet.)
        let annas = "anna-story-1"
        let story = Payload.status(.story(StoryPayload(id: annas, sentAt: Store.now(), kind: StoryKind.text, text: "Von Anna", expiresInMs: 3_600_000)))
        try await main.core.envelopeOpened(sender: anna.key, payload: try story.encode(), arrival: arrival())
        XCTAssertEqual(main.core.store.story(annas)?.author, anna.key)
        _ = try toTablet()
        await main.core.markStoryViewed(annas)
        let views = try ownToTablet().compactMap { e -> (String?, String, Bool?)? in
            if case .status(.storyView(let id, _, let liked)) = e.inner { return (e.chat, id, liked) } else { return nil }
        }
        XCTAssertEqual(views.count, 1)
        XCTAssertEqual(views.first?.0, anna.key)
        XCTAssertEqual(views.first?.1, annas)
        XCTAssertNil(views.first?.2 ?? nil)
        // Auf dem Tablet geliked: hier auch – eine ältere Rücknahme danach ändert nichts.
        try await fromTablet(try own(anna.key, .status(.storyView(storyId: annas, at: Store.now() + 10_000, liked: true))))
        let liked = await main.core.storyLiked(annas)
        XCTAssertTrue(liked)
        try await fromTablet(try own(anna.key, .status(.storyView(storyId: annas, at: Store.now() - 10_000, liked: false))))
        let still = await main.core.storyLiked(annas)
        XCTAssertTrue(still)
    }

    // ---------------------------------------------------------------- Brücke und Weiterreichen

    func testBridgeForwardsWhatOnlyMainReaches() async throws {
        // Ohne Hülle (Anna kennt die Liste nicht): nur das Hauptgerät hat es – weiter ans Tablet.
        _ = try await anna.core.sendText("Hallo", to: main.key)
        try await SocialNet.deliver(anna, main)
        let bridged = try toTablet().compactMap { p -> (String, Payload)? in
            guard case .device(.bridged(let from, _, let inner, _, _)) = p else { return nil }
            return (from, try Payload.decode(inner))
        }
        // Erstkontakt: Profil und Nachricht, beide von Anna.
        XCTAssertEqual(bridged.map { $0.1.debugName }.sorted(), ["message", "profile"])
        XCTAssertTrue(bridged.allSatisfy { $0.0 == anna.key })
        let m = bridged.compactMap { if case .message(let m) = $0.1 { return m } else { return nil } }.first
        XCTAssertEqual(m?.text, "Hallo")
        // Mit der aktuellen Liste versiegelt („md“): Das Tablet hat seinen eigenen Umschlag – keine Brücke.
        let version = await main.core.ownListVersion
        let current = Payload.multiDevice(listVersion: version, inner: try Payload.message(MessagePayload(id: "md-1", sentAt: Store.now(), text: "an alle")).encode(), features: 3)
        try await main.core.envelopeOpened(sender: anna.key, payload: try current.encode(), arrival: arrival())
        XCTAssertFalse(try toTablet().contains { if case .device(.bridged) = $0 { return true } else { return false } })
        // Ältere Liste: wieder über die Brücke.
        let old = Payload.multiDevice(listVersion: version - 1, inner: try Payload.message(MessagePayload(id: "md-2", sentAt: Store.now(), text: "alt")).encode(), features: 3)
        try await main.core.envelopeOpened(sender: anna.key, payload: try old.encode(), arrival: arrival())
        XCTAssertEqual(try toTablet().filter { if case .device(.bridged) = $0 { return true } else { return false } }.count, 1)
        // Abgleich-Inhalte von einem Kontakt: verworfen, nie weitergereicht.
        try await main.core.envelopeOpened(sender: anna.key, payload: try own(nil, .device(.deleteMe(ids: ["md-1"]))).encode(), arrival: arrival())
        XCTAssertNotNil(main.core.store.message("md-1", chat: anna.key))
        XCTAssertFalse(try toTablet().contains { if case .device(.bridged) = $0 { return true } else { return false } })
    }

    func testMainRelaysForTabletAndReportsDelivery() async throws {
        let m = MessagePayload(id: "rel-1", sentAt: Store.now(), text: "über das Hauptgerät")
        try await fromTablet(try own(anna.key, .message(m), relay: [anna.key], tag: m.id))
        // Gespiegelt und für Anna als Konto neu versiegelt.
        XCTAssertEqual(main.core.store.message("rel-1", chat: anna.key)?.outgoing, true)
        _ = try toTablet()
        try await SocialNet.deliver(main, anna)
        XCTAssertEqual(anna.core.store.message("rel-1", chat: main.key)?.text, "über das Hauptgerät")
        // Zugestellt: das Tablet erfährt es (own-receipt), die Kopie hier hat die Häkchen.
        let receipts = try ownToTablet().compactMap { if case .device(.ownReceipt(let r)) = $0.inner { return r } else { return nil } }
        XCTAssertEqual(receipts.first?.ids, ["rel-1"])
        XCTAssertEqual(receipts.first?.recipient, anna.key)
        XCTAssertEqual(main.core.store.message("rel-1", chat: anna.key)?.status, .delivered)
    }

    func testJoinRejectionIsDecidedOnceAcrossOwnDevices() async throws {
        let group = try await main.core.createGroup(name: "Runde", members: [anna.key])
        _ = try ownToTablet()
        let stranger = KeyPair.generate().publicKey.hex
        // Das Tablet hat abgelehnt: das Hauptgerät sagt nicht noch einmal ab.
        guard let g = main.core.store.group(group) else { return XCTFail("keine Gruppe") }
        let u = await main.core.groupUpdateOf(g, members: main.core.store.groupMembers(group), bans: [])
        try await fromTablet(try own(group, .device(.ownGroup(OwnGroup(group: u, rejected: [stranger])))))
        await main.core.rejectJoin(group, requester: stranger, reason: JoinRejection.invalidLink)
        XCTAssertTrue(main.core.store.mailboxCandidates(recipient: stranger, now: Store.now()).isEmpty)
        // Hier abgelehnt: das Tablet erfährt es (OwnGroup.rejected).
        let other = KeyPair.generate().publicKey.hex
        await main.core.rejectJoin(group, requester: other, reason: JoinRejection.invalidLink)
        let sent = try ownToTablet().compactMap { if case .device(.ownGroup(let o)) = $0.inner { return o } else { return nil } }
        XCTAssertEqual(sent.last?.rejected, [other])
    }

    func testGroupStateGoesToTabletWithClocks() async throws {
        let group = try await main.core.createGroup(name: "Runde", members: [anna.key])
        let sent = try ownToTablet().compactMap { if case .device(.ownGroup(let o)) = $0.inner { return o } else { return nil } }
        let o = try XCTUnwrap(sent.last)
        XCTAssertEqual(o.group.groupId, group)
        XCTAssertEqual(o.group.name, "Runde")
        XCTAssertTrue(o.clocks.contains { $0.item == GroupSync.name })
        XCTAssertNotNil(o.group.invite)
    }

    // ---------------------------------------------------------------- Lückenfüller

    func testGapRoundBetweenMainAndTablet() async throws {
        let now = Store.now()
        // Hier: eine von Anna (ungelesen), eine eigene; „für mich gelöscht“ eine dritte.
        try await incoming("hier ungelesen", id: "g-1")
        _ = try await main.core.sendText("von hier", to: anna.key)
        main.core.store.addOwnPending("g-del", kind: OwnPending.deleted, at: now)
        await main.core.rename(anna.key, alias: "Anni")
        _ = try toTablet()
        let mine = try XCTUnwrap(main.core.store.messages(chat: anna.key).first { $0.outgoing })
        // Dort: g-1 gelesen, eine nur dort (g-2), g-del noch vorhanden.
        let tab = MemoryTablet(account: main.key)
        tab.put(fromAnna("g-1", sentAt: now, text: "hier ungelesen", read: true))
        tab.put(fromAnna("g-2", sentAt: now - 1000, text: "nur dort", read: false))
        tab.put(fromAnna("g-del", sentAt: now - 2000, text: "weg", read: true))
        let pair = GapPair(main: main.core, mainDevice: main.key, tablet: tab, tabletDevice: tabletKey)
        let started = await pair.tabletPeer.start(text: false)
        XCTAssertTrue(started)
        await pair.pump()
        // Hier: g-1 gelesen, g-2 still dazu (ungelesen wie dort), g-del bleibt weg.
        XCTAssertEqual(main.core.store.message("g-1", chat: anna.key)?.read, true)
        let g2 = try XCTUnwrap(main.core.store.message("g-2", chat: anna.key))
        XCTAssertFalse(g2.read)
        XCTAssertEqual(g2.text, "nur dort")
        XCTAssertNil(main.core.store.message("g-del", chat: anna.key))
        // Dort: die eigene von hier, g-del gelöscht, der Kontakt-Abgleich (Uhr) angekommen.
        XCTAssertEqual(tab.items[mine.id]?.outgoing, true)
        XCTAssertEqual(tab.items[mine.id]?.sender, main.key)
        XCTAssertNil(tab.items["g-del"])
        XCTAssertTrue(tab.events.contains { if case .device(.ownContact(let c)) = $0 { return c.alias == "Anni" } else { return false } })
        // Zweite Runde: nichts mehr zu tun.
        let before = main.core.store.messages(chat: anna.key).count
        tab.newRound()
        _ = await pair.mainPeer.start(text: false)
        await pair.pump()
        XCTAssertEqual(main.core.store.messages(chat: anna.key).count, before)
        XCTAssertEqual(pair.mainPeer.stats.delivered, 0)
        XCTAssertEqual(pair.mainPeer.stats.states, 0)
        XCTAssertEqual(pair.mainPeer.stats.wanted, 0)
    }

    private func fromAnna(_ id: String, sentAt: Int64, text: String, read: Bool) -> GapItem {
        var item = GapItem(id: id, chat: anna.key, sender: anna.key, outgoing: false, kind: GapRules.Kind.text, timestamp: sentAt, sentAt: sentAt)
        item.text = text
        item.read = read
        item.status = GapRules.Status.delivered
        return item
    }
}

// ---------------------------------------------------------------- Tablet im Speicher

/// Ein Zweitgerät des Kontos [account] im Speicher (wie GapStore der App über seine Datenbank).
private final class MemoryTablet: GapStore, @unchecked Sendable {
    let account: String
    var items = [String: GapItem]()
    var deleted = Set<String>()
    var clockMap = [String: Int64]()
    var events = [Payload]()

    init(account: String) { self.account = account }

    func put(_ item: GapItem) { items[item.id] = item }

    func newRound() { events = [] }

    func entries(from: Int64, to: Int64) async -> [GapEntry] {
        items.values.filter { (from...to).contains($0.sentAt) }.map { GapEntry(id: $0.id, chat: $0.chat, sentAt: $0.sentAt, state: GapRules.stateOf($0)) }
    }

    func deletedHere(_ ids: [String]) async -> Set<String> { deleted.intersection(ids) }

    func batches(_ ids: [String], full: Bool, text: Bool) async -> [[String]] { [ids.filter { items[$0] != nil }] }

    func items(_ ids: [String], full: Bool, text: Bool) async -> [GapItem] {
        ids.compactMap { id in
            guard var item = items[id] else { return nil }
            item.full = full
            if !full { item.text = nil }
            return item
        }
    }

    func apply(_ list: [GapItem]) async -> [String] {
        var dropped = [String]()
        for item in list {
            if deleted.contains(item.id) {
                dropped.append(item.id)
            } else if var local = items[item.id] {
                local.read = local.read || item.read
                local.deleted = local.deleted || item.deleted
                local.status = max(local.status, item.status)
                local.editedAt = max(local.editedAt, item.editedAt)
                items[item.id] = local
            } else if item.full {
                items[item.id] = item
            }
        }
        return dropped
    }

    func clocks() async -> [String: Int64] { clockMap }

    func events(_ items: [String]) async -> [Data] { [] }

    func deleteForMe(_ ids: [String]) async -> Data {
        let inner = (try? Payload.device(.deleteMe(ids: ids)).encode()) ?? Data()
        return (try? Payload.device(.own(OwnPayload(chat: nil, inner: inner))).encode()) ?? Data()
    }

    func applyEvents(_ list: [Data]) async {
        for bytes in list {
            guard case .device(.own(let o)) = try? Payload.decode(bytes), let inner = try? Payload.decode(o.inner) else { continue }
            events.append(inner)
            switch inner {
            case .device(.deleteMe(let ids)):
                for id in ids {
                    items[id] = nil
                    deleted.insert(id)
                }
            case .device(.ownContact(let c)):
                clockMap[OwnStateRules.contactItem(c.key, OwnStateRules.alias)] = c.at
            default:
                break
            }
        }
    }
}

/// Zwei GapPeers über einen Draht im Speicher: was einer sendet, stellt [pump] dem anderen zu.
private final class GapPair: @unchecked Sendable {
    final class Queue: GapLink, @unchecked Sendable {
        var builds = [() async -> GapMessage?]()
        var direct: Bool { true }
        func send(_ build: @escaping () async -> GapMessage?) async -> Bool {
            builds.append(build)
            return true
        }
    }

    let toMain = Queue()
    let toTablet = Queue()
    let mainPeer: GapPeer
    let tabletPeer: GapPeer

    init(main: Messenger, mainDevice: String, tablet: MemoryTablet, tabletDevice: String) {
        mainPeer = GapPeer(peer: tabletDevice, self: mainDevice, store: OwnGapStore(main, peer: tabletDevice), link: toTablet)
        tabletPeer = GapPeer(peer: mainDevice, self: tabletDevice, store: tablet, link: toMain)
    }

    func pump() async {
        var rounds = 0
        while !toMain.builds.isEmpty || !toTablet.builds.isEmpty {
            rounds += 1
            precondition(rounds < 1000, "Endlosschleife")
            if !toMain.builds.isEmpty, let m = await wire(toMain.builds.removeFirst()) { await mainPeer.receive(m) }
            if !toTablet.builds.isEmpty, let m = await wire(toTablet.builds.removeFirst()) { await tabletPeer.receive(m) }
        }
    }

    /// Wie über die Verbindung: kodiert und wieder gelesen.
    private func wire(_ build: () async -> GapMessage?) async -> GapMessage? {
        guard let m = await build(), let data = GapProtocol.encodeFitting(m) else { return nil }
        return GapProtocol.decode(data)
    }
}
