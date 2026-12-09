import Foundation
import XCTest
@testable import MeshUpCore

/// Datenschutz, Chat-Sperre und Speicher: Regeln wie IncomingHandler.presenceFor bzw. ChatLockCode der App, Einstellungen im
/// Messenger, Löschen von Fotos nur auf diesem Gerät.
final class AccountPrivacyTests: XCTestCase {
    private let key = String(repeating: "c", count: 64)

    func testPresenceFollowsLastSeenAndOnlineVisibility() {
        let now: Int64 = 1_000_000
        var saved = Contact(key: key, name: "Cleo", saved: true, createdAt: 1)
        let stranger = Contact(key: key, name: "Cleo", saved: false, createdAt: 1)
        var s = PrivacySettings()

        // Alle: online und „vor 5 s“ bzw. 0 = gerade aktiv.
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: true, lastActive: now - 5000, now: now), PresenceSignal(active: true, lastActiveAgoMs: 0))
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: false, lastActive: now - 5000, now: now), PresenceSignal(active: false, lastActiveAgoMs: 5000))
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: false, lastActive: 0, now: now), PresenceSignal(active: false, lastActiveAgoMs: nil))

        // Meine Kontakte: Fremde sehen „zuletzt online“ nicht, „online“ (Alle) aber doch.
        s.lastSeen = .contacts
        XCTAssertEqual(PrivacyRules.presence(for: stranger, settings: s, active: true, lastActive: now, now: now), PresenceSignal(active: true, lastActiveAgoMs: nil))
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: false, lastActive: now - 1, now: now), PresenceSignal(active: false, lastActiveAgoMs: 1))
        // „Online wie zuletzt online“: Fremde sehen gar nichts.
        s.online = .sameAsLastSeen
        XCTAssertEqual(PrivacyRules.presence(for: stranger, settings: s, active: true, lastActive: now, now: now), PresenceSignal(active: false, lastActiveAgoMs: nil))
        XCTAssertTrue(s.canSeeLastSeen)
        // Niemand: auch Kontakte nicht; „online“ wie „zuletzt online“ → auch nicht online. Gegenseitig: man sieht es dann selbst nicht.
        s.lastSeen = .nobody
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: true, lastActive: now, now: now), PresenceSignal(active: false, lastActiveAgoMs: nil))
        XCTAssertFalse(s.canSeeLastSeen)
        XCTAssertFalse(s.canSeeOnline)
        s.online = .everyone
        XCTAssertTrue(s.canSeeOnline)
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: s, active: true, lastActive: now, now: now), PresenceSignal(active: true, lastActiveAgoMs: nil))
        // Blockiert: nie.
        saved.blocked = true
        XCTAssertEqual(PrivacyRules.presence(for: saved, settings: PrivacySettings(), active: true, lastActive: now, now: now), PresenceSignal(active: false, lastActiveAgoMs: nil))
    }

    func testReceiptsAreSuppressedButLikesStay() async throws {
        XCTAssertTrue(PrivacyRules.isReceipt(.readReceipt(ids: ["a"], at: 1)))
        XCTAssertTrue(PrivacyRules.isReceipt(.media(.opened(ids: ["a"], at: 1))))
        XCTAssertTrue(PrivacyRules.isReceipt(.status(.storyView(storyId: "s", at: 1, liked: nil))))
        XCTAssertFalse(PrivacyRules.isReceipt(.status(.storyView(storyId: "s", at: 1, liked: true))))

        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let before = await m.privacy
        XCTAssertEqual(before, PrivacySettings())
        try await m.checkPrivacy(.readReceipt(ids: ["a"], at: 1))
        var p = PrivacySettings()
        p.readReceipts = false
        p.typingIndicators = false
        p.lastSeen = .contacts
        p.online = .sameAsLastSeen
        await m.setPrivacy(p)
        let after = await m.privacy
        XCTAssertEqual(after, p)
        do {
            try await m.checkPrivacy(.readReceipt(ids: ["a"], at: 1))
            XCTFail("Lesebestätigung trotz „aus“")
        } catch is SuppressedByPrivacy {}
        try await m.checkPrivacy(.status(.storyView(storyId: "s", at: 1, liked: true)))
        let accepts = await m.acceptsReceipts
        let typing = await m.sendsTyping
        XCTAssertFalse(accepts)
        XCTAssertFalse(typing)
    }

    func testChatLockCodeMatchesApp() {
        // PBKDF2-HMAC-SHA256, 60 000 Runden, 32 Bytes über den normalisierten Code (Referenz: hashlib.pbkdf2_hmac).
        XCTAssertEqual(ChatLockCode.normalize("  Geheim Äpfel 🍎 "), "geheim äpfel 🍎")
        XCTAssertEqual(ChatLockCode.normalize("\u{00A0}Ab\u{00A0}"), "\u{00A0}ab\u{00A0}", "trim() von Java lässt U+00A0 stehen")
        XCTAssertEqual(ChatLockCode.normalize("A\u{0308}bc"), "äbc")
        let salt = Data(0..<16)
        let hashed = ChatLockCode.hash("  Geheim Äpfel 🍎 ", salt: salt)
        XCTAssertEqual(hashed.hash.hex, "534637c6abed7ca32c484760f519ea37f45f99b28cd88e0e8aaf35aad76bdda8")
        XCTAssertEqual(hashed.encode(), "v1:60000:000102030405060708090a0b0c0d0e0f:534637c6abed7ca32c484760f519ea37f45f99b28cd88e0e8aaf35aad76bdda8")
        XCTAssertEqual(ChatLockCode.decode(hashed.encode()), hashed)
        XCTAssertTrue(ChatLockCode.matches("GEHEIM ÄPFEL 🍎", hashed))
        XCTAssertFalse(ChatLockCode.matches("geheim äpfel", hashed))
        XCTAssertNil(ChatLockCode.decode("v2:60000:00:00"))
        XCTAssertNil(ChatLockCode.decode("v1:60000:0001:00"))
        XCTAssertFalse(ChatLockCode.valid(" abc "))
        XCTAssertTrue(ChatLockCode.valid("🍎🍎🍎🍎"))
        XCTAssertFalse(ChatLockCode.valid(String(repeating: "x", count: 33)))
    }

    func testLockedChatsAndSecretCode() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.setChatLocked(key, true)
        let locked = await m.lockedChats()
        XCTAssertEqual(locked, [key])
        var state = await m.chatLockState
        XCTAssertEqual(state, ChatLockState(hidden: false, hasCode: false))
        let tooShort = await m.setChatLockCode("abc")
        XCTAssertFalse(tooShort)
        let ok = await m.setChatLockCode("Sesam öffne dich")
        XCTAssertTrue(ok)
        state = await m.chatLockState
        XCTAssertEqual(state, ChatLockState(hidden: true, hasCode: true))
        let match = await m.matchesChatLockCode("  SESAM ÖFFNE DICH")
        let wrong = await m.matchesChatLockCode("Sesam")
        XCTAssertTrue(match)
        XCTAssertFalse(wrong)
        await m.setLockedChatsHidden(false)
        state = await m.chatLockState
        XCTAssertFalse(state.hidden)
        await m.removeChatLockCode()
        state = await m.chatLockState
        XCTAssertEqual(state, ChatLockState())
        await m.setChatLocked(key, false)
        let none = await m.isChatLocked(key)
        XCTAssertFalse(none)
    }

    func testDeletingPhotoKeepsMessage() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let store = m.store
        store.upsert(Contact(key: key, name: "Cleo", saved: true, createdAt: 1))
        var photo = ChatMessage(id: "p1", chat: key, outgoing: false, kind: .text, text: "", sentAt: 10, receivedAt: 10, status: .delivered,
                                read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        photo.hasImage = true
        XCTAssertTrue(store.insert(photo))
        store.setImage(chat: key, id: "p1", data: Data(repeating: 7, count: 6 * 1024 * 1024), width: 10, height: 10)
        let report = await m.storageReport()
        let item = try XCTUnwrap(report.items.first { $0.messageId == "p1" })
        XCTAssertEqual(item.kind, .photo)
        XCTAssertEqual(item.bytes, 6 * 1024 * 1024)
        XCTAssertTrue(item.deletable)
        XCTAssertEqual(report.large.map(\.id), [item.id])
        XCTAssertEqual(report.chats.map(\.chat), [key])

        let freed = await m.deleteStorage([item])
        XCTAssertEqual(freed, 6 * 1024 * 1024)
        XCTAssertNil(store.image(chat: key, id: "p1"))
        XCTAssertNotNil(store.message("p1", chat: key), "die Nachricht bleibt")
        let after = await m.storageReport()
        XCTAssertTrue(after.items.filter { $0.kind != nil }.isEmpty)
    }
}
