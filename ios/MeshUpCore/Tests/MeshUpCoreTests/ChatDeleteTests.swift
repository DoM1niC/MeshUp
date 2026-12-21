import Foundation
import XCTest
@testable import MeshUpCore

/// „Chat leeren“, „Chat löschen“, „Kontakt löschen“ und „Namen ändern“ (Chats/Messenger+ChatDelete.swift) – hier und im Abgleich
/// mit einem Zweitgerät (Tablet, wie in OwnSyncMessengerTests: was es schickt, entsteht als Payload in seiner Hülle).
final class ChatDeleteTests: XCTestCase {
    private var main: SocialPeer!
    private var anna: SocialPeer!
    private var tablet: KeyPair!
    private var tabletKey: String { tablet.publicKey.hex }

    override func setUp() async throws {
        main = try await SocialPeer.make("Ich")
        anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([main, anna])
    }

    // ---------------------------------------------------------------- Hilfen

    private func addTablet() async throws {
        await main.core.ensureOwnList()
        tablet = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: main.keys.publicKey)
        let added = await main.core.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
        XCTAssertNotNil(added)
        _ = try ownToTablet()
    }

    private func arrival() -> EnvelopeArrival {
        EnvelopeArrival(envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + Envelope.ttlMs,
                        mailbox: false, ack: nil)
    }

    private func fromTablet(_ chat: String?, _ inner: Payload) async throws {
        let own = Payload.device(.own(OwnPayload(chat: chat, inner: try inner.encode(), mirror: true, relay: [], tag: nil)))
        let version = await main.core.ownListVersion
        let hull = Payload.device(.fromDevice(listVersion: version, inner: try own.encode(), senderVersion: version))
        try await main.core.envelopeOpened(sender: tabletKey, payload: try hull.encode(), arrival: arrival())
    }

    /// Abgleich-Inhalte („own“), die beim Tablet ankämen, samt Chat.
    private func ownToTablet() throws -> [(chat: String?, inner: Payload)] {
        var out = [(chat: String?, inner: Payload)]()
        for e in main.core.store.mailboxCandidates(recipient: tabletKey, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(tablet, try Envelope.decode(e.data))
            var p = try Payload.decode(opened.payload)
            if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
            if case .device(.own(let o)) = p { out.append((o.chat, try Payload.decode(o.inner))) }
            main.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    private func incoming(_ text: String, id: String) async throws {
        let inner = try Payload.message(MessagePayload(id: id, sentAt: Store.now(), text: text)).encode()
        try await main.core.envelopeOpened(sender: anna.key, payload: inner, arrival: arrival())
    }

    /// Steht [chat] in der Chatliste? Gelöschte Einzelchats bleiben als Kontakt in chats(), die Liste blendet sie aus.
    private func listed(_ chat: String) async -> Bool {
        let all = await main.core.chats()
        let hidden = await main.core.hiddenChats()
        return all.contains { $0.id == chat } && !hidden.contains(chat)
    }

    private func ownChats(_ sent: [(chat: String?, inner: Payload)]) -> [(chat: String?, e: OwnChat)] {
        sent.compactMap { if case .device(.ownChat(let e)) = $0.inner { return ($0.chat, e) } else { return nil } }
    }

    // ---------------------------------------------------------------- Nur hier

    func testClearKeepsChatAndSettings() async throws {
        let store = main.core.store
        try await incoming("eins", id: "in-1")
        _ = try await main.core.sendText("zwei", to: anna.key)
        await main.core.updateChat(anna.key) { $0.pinned = true }
        await main.core.setStarred(["in-1"], in: anna.key, true)
        await main.core.markUnread(anna.key)
        await main.core.clearChat(anna.key)
        XCTAssertTrue(store.messages(chat: anna.key).isEmpty)
        XCTAssertTrue(store.starredIds(chat: anna.key).isEmpty)
        XCTAssertEqual(store.chatFlags()[anna.key]?.unreadMark, false)
        // Der Chat bleibt (gespeicherter Kontakt), angeheftet wie zuvor.
        let row = await main.core.chats().first { $0.id == anna.key }
        XCTAssertNotNil(row)
        XCTAssertNil(row?.last)
        XCTAssertEqual(row?.settings.pinned, true)
    }

    func testDeleteHidesUntilNextMessageAndForgetsSettings() async throws {
        let store = main.core.store
        try await incoming("eins", id: "in-1")
        await main.core.updateChat(anna.key) { $0.pinned = true; $0.archived = true }
        await main.core.setFavorite(anna.key, true)
        await main.core.schedule("später", to: anna.key, at: Store.now() + 3_600_000)
        let list = ChatList(id: UUID().uuidString.lowercased(), name: "Familie", emoji: "", color: 0, position: 0, chats: [anna.key])
        await main.core.saveChatList(list)
        await main.core.deleteChat(anna.key)
        var present = await listed(anna.key)
        XCTAssertFalse(present, "gelöscht")
        XCTAssertNotNil(store.contact(anna.key), "der Kontakt bleibt")
        let contacts = await main.core.chats()
        XCTAssertTrue(contacts.contains { $0.id == anna.key }, "als Kontakt weiter wählbar (neue Gruppe, Teilen …)")
        XCTAssertTrue(store.messages(chat: anna.key).isEmpty)
        XCTAssertEqual(store.chatSettings(anna.key), ChatSettings())
        XCTAssertNil(store.chatFlags()[anna.key])
        XCTAssertTrue(store.scheduled(chat: anna.key).isEmpty)
        XCTAssertEqual(store.chatLists().first?.chats, [])
        // Neue Nachricht: wieder da.
        try await Task.sleep(nanoseconds: 5_000_000)
        try await incoming("wieder da", id: "in-2")
        present = await listed(anna.key)
        XCTAssertTrue(present)
        // Gelöscht und ausdrücklich geöffnet („Nachricht“): ebenfalls.
        await main.core.deleteChat(anna.key)
        present = await listed(anna.key)
        XCTAssertFalse(present)
        await main.core.showChat(anna.key)
        present = await listed(anna.key)
        XCTAssertTrue(present)
    }

    func testDeleteContactKeepsChatRenameSaves() async throws {
        let store = main.core.store
        try await incoming("hallo", id: "in-1")
        await main.core.rename(anna.key, alias: "Anni")
        await main.core.markVerified(anna.key)
        await main.core.deleteContact(anna.key)
        let c = try XCTUnwrap(store.contact(anna.key))
        XCTAssertFalse(c.saved)
        XCTAssertNil(c.alias)
        XCTAssertFalse(c.verified)
        let present = await listed(anna.key)
        XCTAssertTrue(present, "Der Chat bleibt")
        // Namen ändern speichert die unbekannte Nummer wieder.
        await main.core.renameContact(anna.key, alias: "  Anna B.  ")
        let renamed = try XCTUnwrap(store.contact(anna.key))
        XCTAssertTrue(renamed.saved)
        XCTAssertEqual(renamed.alias, "Anna B.")
        await main.core.renameContact(anna.key, alias: " ")
        XCTAssertNil(store.contact(anna.key)?.alias)
    }

    func testUnreadMentionAndCommonGroups() async throws {
        let store = main.core.store
        let me = main.key
        try await incoming("hallo @Ich", id: "in-1")
        store.setGroupMessageInfo(chat: anna.key, id: "in-1", sender: anna.key, mentions: [Mention(id: me, start: 6, length: 4)])
        var mentioned = await main.core.chatsWithUnreadMention()
        XCTAssertEqual(mentioned, [anna.key])
        await main.core.markRead(chat: anna.key)
        mentioned = await main.core.chatsWithUnreadMention()
        XCTAssertTrue(mentioned.isEmpty, "gelesen")
        try await incoming("@alle", id: "in-2")
        store.setGroupMessageInfo(chat: anna.key, id: "in-2", sender: anna.key, mentions: [Mention(id: Mention.all, start: 0, length: 5)])
        mentioned = await main.core.chatsWithUnreadMention()
        XCTAssertEqual(mentioned, [anna.key])

        // Gemeinsame Gruppen: nur aktive mit Anna.
        let group = try await main.core.createGroup(name: "Wandern", members: [anna.key])
        let other = try await main.core.createGroup(name: "Ohne Anna", members: [])
        let common = await main.core.commonGroups(with: anna.key)
        XCTAssertEqual(common.map(\.id), [group])
        XCTAssertFalse(common.map(\.id).contains(other))

        // „Zu Gruppen hinzufügen“: eigene Admin-Gruppen nach Namen; danach ist Anna auch in der zweiten.
        let admin = await main.core.adminGroups()
        XCTAssertEqual(admin.map(\.name), ["Ohne Anna", "Wandern"])
        let invited = await main.core.addOrInvite(other, keys: [anna.key])
        XCTAssertNil(invited, "keine Community: direkt hinzugefügt")
        let both = await main.core.commonGroups(with: anna.key)
        XCTAssertEqual(Set(both.map(\.id)), [group, other])
    }

    // ---------------------------------------------------------------- Abgleich mit dem Tablet

    func testClearAndDeleteGoToTablet() async throws {
        try await addTablet()
        try await incoming("eins", id: "in-1")
        try await incoming("zwei", id: "in-2")
        await main.core.clearChat(anna.key)
        var sent = ownChats(try ownToTablet())
        let cleared = try XCTUnwrap(sent.first)
        XCTAssertEqual(cleared.chat, anna.key)
        XCTAssertEqual(cleared.e.chat, anna.key)
        XCTAssertEqual(cleared.e.upTo, "in-2")
        XCTAssertFalse(cleared.e.deleted)
        XCTAssertGreaterThan(cleared.e.cleared, 0)

        try await incoming("drei", id: "in-3")
        await main.core.deleteChat(anna.key)
        sent = ownChats(try ownToTablet())
        let deleted = try XCTUnwrap(sent.first)
        XCTAssertEqual(deleted.e.upTo, "in-3")
        XCTAssertTrue(deleted.e.deleted)
        XCTAssertGreaterThan(deleted.e.cleared, cleared.e.cleared)

        // Broadcast-Liste: auf dem Draht die UUID.
        let bc = try await main.core.createBroadcastList(name: "Rund", recipients: [anna.key])
        _ = try ownToTablet()
        await main.core.clearChat(bc)
        sent = ownChats(try ownToTablet())
        XCTAssertEqual(sent.first?.e.chat, Messenger.wireBroadcastId(bc))
        XCTAssertEqual(sent.first?.e.deleted, false)
        await main.core.deleteChat(bc)
        XCTAssertNil(main.core.store.broadcastList(bc))
        sent = ownChats(try ownToTablet())
        XCTAssertTrue(sent.contains { $0.e.chat == Messenger.wireBroadcastId(bc) && $0.e.deleted })
    }

    /// Karte „Telefonnummer verknüpfen?“: nur ohne Nummer und E-Mail und nur, bis sie beantwortet ist.
    func testDiscoveryPromptUntilAnsweredOrLinked() async {
        var asks = await main.core.asksForDiscovery
        XCTAssertTrue(asks)
        main.core.store.setSetting("discovery.email", "anna@example.org")
        asks = await main.core.asksForDiscovery
        XCTAssertFalse(asks, "schon verknüpft")
        main.core.store.setSetting("discovery.email", nil)
        await main.core.setDiscoveryAsked()
        asks = await main.core.asksForDiscovery
        XCTAssertFalse(asks, "beantwortet")
    }

    /// Broadcast-Liste wie ein Chat: markieren, geplant senden, exportieren (Name der Liste), leeren.
    func testBroadcastListChatFeatures() async throws {
        let bc = try await main.core.createBroadcastList(name: "Rund", recipients: [anna.key])
        let id = try await main.core.send(OutgoingMessage(text: "an alle"), to: bc)
        await main.core.setStarred([id], in: bc, true)
        XCTAssertEqual(main.core.store.starredIds(chat: bc), [id])
        await main.core.schedule("später an alle", to: bc, at: Store.now() - 1)
        await main.core.sendDueScheduled()
        let texts = await main.core.messages(chat: bc).filter { $0.kind != .system }.map(\.text)
        XCTAssertEqual(texts, ["an alle", "später an alle"])
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let result = try await main.core.exportChat(bc, withMedia: false, to: dir)
        XCTAssertTrue(result.url.lastPathComponent.hasPrefix("MeshUp-Chat mit Rund"), result.url.lastPathComponent)
        await main.core.clearChat(bc)
        let cleared = await main.core.messages(chat: bc)
        XCTAssertTrue(cleared.isEmpty)
        XCTAssertNotNil(main.core.store.broadcastList(bc), "geleert, nicht gelöscht")
        XCTAssertTrue(main.core.store.starredIds(chat: bc).isEmpty)
    }

    func testDeletedOnTabletRemovesChatOnlyWithoutNewerMessages() async throws {
        try await addTablet()
        try await incoming("eins", id: "in-1")
        let at = Store.now() + 1000
        try await fromTablet(anna.key, .device(.ownChat(OwnChat(chat: anna.key, at: at, cleared: at, upTo: "in-1", deleted: true))))
        var present = await listed(anna.key)
        XCTAssertFalse(present, "dort gelöscht: hier auch")
        XCTAssertTrue(main.core.store.messages(chat: anna.key).isEmpty)

        // Kam hier nach der letzten Nachricht des Tablets noch etwas, bleibt der Chat (nur bis dahin geleert).
        try await incoming("zwei", id: "in-2")
        try await Task.sleep(nanoseconds: 5_000_000)
        try await incoming("drei", id: "in-3")
        let later = at + 1000
        try await fromTablet(anna.key, .device(.ownChat(OwnChat(chat: anna.key, at: later, cleared: later, upTo: "in-2", deleted: true))))
        present = await listed(anna.key)
        XCTAssertTrue(present)
        XCTAssertEqual(main.core.store.messages(chat: anna.key).map(\.id), ["in-3"])
    }

    func testDeleteActiveGroupLeavesItAndSyncs() async throws {
        try await addTablet()
        let group = try await main.core.createGroup(name: "Wandern", members: [anna.key])
        _ = try ownToTablet()
        await main.core.deleteChat(group)
        XCTAssertNil(main.core.store.group(group), "verlassen und gelöscht")
        let present = await listed(group)
        XCTAssertFalse(present)
        let sent = try ownToTablet()
        XCTAssertTrue(ownChats(sent).contains { $0.e.chat == group && $0.e.deleted })
        // Anna erfährt, dass ich gegangen bin.
        try await SocialNet.settle([main, anna])
        let members = anna.core.store.groupMembers(group).map(\.key)
        XCTAssertFalse(members.contains(main.key))
    }
}
