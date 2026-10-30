import XCTest
@testable import MeshUpCore

/// Speicher (SQLite) und Identität: Chatliste, Gelesen, Haken nur nach vorn, Umschläge und Grabsteine, Schlüsselbund.
final class StoreTests: XCTestCase {
    private func message(_ id: String, chat: String, outgoing: Bool, at: Int64, status: MessageStatus = .pending) -> ChatMessage {
        ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: "Text \(id)", sentAt: at, receivedAt: at, status: status,
                    read: outgoing, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
    }

    func testChatsMessagesAndReceipts() throws {
        let store = try Store(path: nil)
        let a = String(repeating: "a", count: 64)
        let b = String(repeating: "b", count: 64)
        store.upsert(Contact(key: a, name: "Anna", saved: true, createdAt: 1))
        store.upsert(Contact(key: b, name: "Bea", saved: true, createdAt: 2))
        XCTAssertTrue(store.insert(message("m1", chat: a, outgoing: false, at: 10)))
        XCTAssertFalse(store.insert(message("m1", chat: a, outgoing: false, at: 11)), "doppelt")
        XCTAssertTrue(store.insert(message("m1", chat: b, outgoing: false, at: 12)), "gleiche ID in anderem Chat")
        store.insert(message("o1", chat: a, outgoing: true, at: 20))
        store.insert(message("o2", chat: a, outgoing: true, at: 30))

        XCTAssertEqual(store.messages(chat: a).map(\.id), ["m1", "o1", "o2"])
        let chats = store.chatSummaries()
        XCTAssertEqual(chats.map(\.contact.key), [a, b])
        XCTAssertEqual(chats.first?.last?.id, "o2")
        XCTAssertEqual(chats.first?.unread, 1)

        XCTAssertEqual(store.markRead(chat: a), ["m1"])
        XCTAssertEqual(store.markRead(chat: a), [])
        XCTAssertEqual(store.chatSummaries().first?.unread, 0)

        // ✓ → ✓✓ → gelesen, nie zurück; „fehlgeschlagen“ nur, solange nichts ankam.
        store.raiseStatus(chat: a, ids: ["o1", "o2"], to: .sent)
        store.raiseStatus(chat: a, ids: ["o1"], to: .delivered)
        store.raiseStatus(chat: a, ids: ["o1"], to: .sent)
        store.raiseStatus(chat: a, ids: ["o1"], to: .failed)
        XCTAssertEqual(store.message("o1", chat: a)?.status, .delivered)
        // Lesebestätigung für o2 gilt auch für das ältere o1.
        XCTAssertTrue(store.markReadByPeer(chat: a, ids: ["o2"]))
        XCTAssertEqual(store.message("o1", chat: a)?.status, .read)
        XCTAssertEqual(store.message("o2", chat: a)?.status, .read)
        // Fremde Chats bleiben unberührt.
        XCTAssertFalse(store.markReadByPeer(chat: b, ids: ["o2"]))

        store.editMessage(chat: a, id: "m1", text: "neu")
        XCTAssertEqual(store.message("m1", chat: a)?.text, "neu")
        XCTAssertEqual(store.message("m1", chat: a)?.edited, true)
        store.deleteMessages(chat: a, ids: ["m1"])
        XCTAssertEqual(store.message("m1", chat: a)?.deleted, true)
    }

    func testReactionsPollsSettingsSearchAndScheduling() throws {
        let store = try Store(path: nil)
        let a = String(repeating: "a", count: 64)
        store.upsert(Contact(key: a, name: "Anna", saved: true, createdAt: 1))
        store.insert(message("p", chat: a, outgoing: true, at: 10))
        store.setExtras(chat: a, id: "p", poll: PollInfo(options: ["Ja", "Nein"], multiple: false), link: LinkPreview(url: "https://x.example"), thread: nil, forwarded: true)
        // Reaktionen: neueste je Person, leer = zurück; ältere zählen nicht.
        XCTAssertTrue(store.setReaction(chat: a, messageId: "p", from: a, emoji: "👍", at: 5))
        store.setReaction(chat: a, messageId: "p", from: a, emoji: "❤️", at: 4)
        XCTAssertEqual(store.message("p", chat: a)?.reactions[a]?.emoji, "👍")
        store.setReaction(chat: a, messageId: "p", from: a, emoji: "", at: 6)
        XCTAssertNil(store.message("p", chat: a)?.reactions[a])
        XCTAssertFalse(store.setReaction(chat: a, messageId: "unbekannt", from: a, emoji: "👍", at: 7))
        // Umfrage mit einer Antwort: höchstens eine Wahl, ungültige fallen weg.
        store.setVote(chat: a, pollId: "p", voter: a, choices: [1, 0, 9], at: 1)
        XCTAssertEqual(store.message("p", chat: a)?.votes[a]?.choices, [0])
        XCTAssertEqual(store.message("p", chat: a)?.voteCounts(), [1, 0])
        store.closePoll(chat: a, pollId: "p", votes: [a: .init(choices: [1], at: 2)])
        XCTAssertEqual(store.message("p", chat: a)?.voteCounts(), [0, 1])
        XCTAssertFalse(store.setVote(chat: a, pollId: "p", voter: a, choices: [0], at: 3), "nach dem Ende keine Stimmen")
        XCTAssertEqual(store.message("p", chat: a)?.forwarded, true)
        XCTAssertEqual(store.message("p", chat: a)?.link?.url, "https://x.example")
        // Chat-Einstellungen: angeheftet zuerst, Entwurf, Timer.
        let b = String(repeating: "b", count: 64)
        store.upsert(Contact(key: b, name: "Bea", saved: true, createdAt: 2))
        store.insert(message("b1", chat: b, outgoing: false, at: 20))
        XCTAssertEqual(store.chatSummaries().first?.contact.key, b)
        store.updateChatSettings(a) {
            $0.pinned = true
            $0.draft = "Entwurf"
            $0.disappearingMs = 86_400_000
        }
        XCTAssertEqual(store.chatSummaries().first?.contact.key, a)
        XCTAssertEqual(store.chatSettings(a).draft, "Entwurf")
        XCTAssertEqual(store.chatSettings(a).disappearingMs, 86_400_000)
        // Suche, auch mit Sonderzeichen.
        XCTAssertEqual(store.search("text B1").map(\.id), ["b1"])
        XCTAssertEqual(store.search("Text", chat: a).map(\.id), ["p"])
        XCTAssertTrue(store.search("100%").isEmpty)
        // Geplantes.
        store.schedule(ScheduledMessage(id: "s1", chat: a, text: "Später", sendAt: 99))
        XCTAssertEqual(store.scheduled(chat: a).map(\.text), ["Später"])
        store.unschedule("s1")
        XCTAssertTrue(store.scheduled().isEmpty)
    }

    func testContactsKeepNodesAndMailboxes() throws {
        let store = try Store(path: nil)
        var c = Contact(key: String(repeating: "c", count: 64), name: "Cem", saved: false, createdAt: 5)
        c.nodes = ["a.example:47480", "b.example:47480"]
        c.mailboxes = [MailboxHint(node: "a.example:47480", id: Data(repeating: 1, count: 16), label: Data(repeating: 2, count: 16), token: Data(repeating: 3, count: 16))]
        c.profileSentVersion = 7
        store.upsert(c)
        XCTAssertEqual(store.contact(c.key), c)
        c.blocked = true
        store.upsert(c)
        XCTAssertEqual(store.contact(c.key)?.blocked, true)
        XCTAssertTrue(store.chatSummaries().isEmpty, "Blockierte nicht in der Chatliste")
    }

    func testEnvelopesAndTombstones() throws {
        let store = try Store(path: nil)
        let now = Store.now()
        let e = StoredEnvelope(id: "00112233445566778899aabbccddeeff", tag: "t", ackHash: "h", createdAt: now, expiresAt: now + 1000, hops: 2,
                               data: Data([1, 2, 3]), recipient: "r", messageId: "m", storedAt: now, transmitted: false, mailbox: MailboxState.open)
        try store.insert(e)
        XCTAssertEqual(store.envelopeIds(tag: "t", now: now), [e.id])
        XCTAssertEqual(store.pendingRecipients(now: now), ["r"])
        XCTAssertEqual(store.mailboxCandidates(recipient: "r", now: now).map(\.id), [e.id])
        store.setMailbox(e.id, MailboxState.deposited)
        XCTAssertTrue(store.mailboxCandidates(recipient: "r", now: now).isEmpty)
        XCTAssertEqual(store.removeExpiredEnvelopes(now: now + 2000).map(\.id), [e.id])
        XCTAssertNil(store.envelope(e.id))

        store.insertTombstone(id: "t1", ackSecret: Data(repeating: 9, count: 32), now: now, expiresAt: now + 1000)
        store.insertTombstone(id: "t2", ackSecret: nil, now: now, expiresAt: now + 1000)
        XCTAssertNotNil(store.tombstone("t1")?.ackSecret)
        XCTAssertNil(store.tombstone("t2")?.ackSecret)
        XCTAssertEqual(store.tombstones(since: now - 1, limit: 10).map(\.id), ["t1"])
    }

    func testDatabaseSurvivesReopen() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-store-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let path = dir.appendingPathComponent("meshup.sqlite").path
        do {
            let store = try Store(path: path)
            store.setSetting("profile.name", "Dominic")
            store.upsert(Contact(key: String(repeating: "d", count: 64), name: "Dora", saved: true, createdAt: 1))
        }
        let again = try Store(path: path)
        XCTAssertEqual(again.setting("profile.name"), "Dominic")
        XCTAssertEqual(again.contacts().count, 1)
    }

    func testIdentityIsCreatedOnceAndKeptSecret() throws {
        let secrets = MemorySecretStore()
        let ids = IdentityStore(secrets: secrets)
        XCTAssertNil(try ids.load())
        let created = try ids.create()
        XCTAssertEqual(try ids.load(), created)
        XCTAssertEqual(try ids.create(), created, "nie still ersetzen")
        let secret = try ids.mailboxSecret()
        XCTAssertEqual(secret.count, 32)
        XCTAssertEqual(try ids.mailboxSecret(), secret)
        // Kaputte Identität: Fehler statt neuer Schlüssel.
        try secrets.write("identity", Data([1, 2, 3]))
        XCTAssertThrowsError(try ids.load())
    }

    /// Der echte Schlüsselbund – auf dem Mac ohne Signatur nicht immer erreichbar; dann übersprungen.
    func testKeychainRoundTrip() throws {
        let store = KeychainSecretStore(service: "eu.threedns.meshup.ios.tests.\(UUID().uuidString)")
        do {
            try store.write("probe", Data([1, 2, 3]))
        } catch let e as SecretStoreError {
            throw XCTSkip("Schlüsselbund nicht verfügbar (\(e.status))")
        }
        defer { try? store.delete("probe") }
        XCTAssertEqual(try store.read("probe"), Data([1, 2, 3]))
        try store.write("probe", Data([4]))
        XCTAssertEqual(try store.read("probe"), Data([4]))
        try store.delete("probe")
        XCTAssertNil(try store.read("probe"))
    }
}
