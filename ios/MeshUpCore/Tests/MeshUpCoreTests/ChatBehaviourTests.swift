import Foundation
import XCTest
@testable import MeshUpCore

/// Verhalten im Chat wie in der App: Erwähnungen melden sich auch im stummen Chat, gelesen ist nur, was man vor sich hat, Bearbeiten
/// nur in der Frist, Entwürfe behalten ihre Erwähnungen, Tippen in Gruppen, blockierte Chats bleiben in der Liste.
final class ChatBehaviourTests: XCTestCase {
    private func listen(_ p: SocialPeer) -> (EventLog, Task<Void, Never>) {
        let log = EventLog()
        let events = p.core.events
        return (log, Task { for await e in events { await log.add(e) } })
    }

    private func previews(_ log: EventLog) async -> [String] {
        await log.events.compactMap { if case .incoming(_, _, _, let preview) = $0 { return preview } else { return nil } }
    }

    private func pair() async throws -> (SocialPeer, SocialPeer) {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        await SocialPeer.befriend([alice, bob])
        return (alice, bob)
    }

    func testMutedGroupSpeaksUpOnlyWhenIAmMentioned() async throws {
        let (alice, bob) = try await pair()
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key])
        try await SocialNet.settle([alice, bob])
        await bob.core.updateChat(group) { $0.mutedUntil = Int64.max / 2 }
        let (log, listener) = listen(bob)
        defer { listener.cancel() }

        try await alice.core.sendText("Still", to: group)
        try await alice.core.send(.typed("@alle bitte lesen", mentions: [Mention(id: Mention.all, start: 0, length: 5)]), to: group)
        let mine = try await alice.core.send(.typed("Hallo @Bob", mentions: [Mention(id: bob.key, start: 6, length: 4)]), to: group)
        try await alice.core.send(.typed("Hallo @Alice", mentions: [Mention(id: alice.key, start: 6, length: 6)]), to: group)
        try await SocialNet.settle([alice, bob])
        // Dass Alice einen aufgenommen hat, kam vor dem Stummschalten.
        func texts() async -> [String] { await previews(log).filter { $0.hasPrefix("Alice: ") } }
        try await eventually("zwei Hinweise", timeout: 3) { await texts().count >= 2 }
        try await Task.sleep(nanoseconds: 100_000_000)
        let seen = await texts()
        XCTAssertEqual(seen, ["Alice: @alle bitte lesen", "Alice: Hallo @Bob"])
        let message = try XCTUnwrap(bob.core.store.message(mine, chat: group))
        XCTAssertTrue(bob.core.mentionsMe(message))
    }

    func testThreadRepliesAreMarkedInTheNotice() async throws {
        let (alice, bob) = try await pair()
        let root = try await alice.core.sendText("Wurzel", to: bob.key)
        try await SocialNet.settle([alice, bob])
        let (log, listener) = listen(bob)
        defer { listener.cancel() }
        // Ohne Antwortziel geht die Wurzel als Rückfall mit (Geräte ohne Threads zeigen eine Antwort).
        let reply = try await alice.core.send(OutgoingMessage(text: "Im Thread", thread: root), to: bob.key)
        XCTAssertEqual(alice.core.store.message(reply, chat: bob.key)?.replyTo, root)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.message(reply, chat: alice.key)?.thread, root)
        try await eventually("Hinweise", timeout: 3) { await self.previews(log).count >= 2 }
        let seen = await previews(log)
        XCTAssertEqual(seen, ["Wurzel", "🧵 Im Thread"])
    }

    func testReadOnlyWhatIsOnScreen() async throws {
        let (alice, bob) = try await pair()
        await bob.core.setOpenChat(alice.key)
        let first = try await alice.core.sendText("unten", to: bob.key)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.message(first, chat: alice.key)?.read, true)

        // Weiter oben im Verlauf: Neues bleibt ungelesen, bis man wieder unten ist.
        await bob.core.setReading(false, chat: alice.key)
        let second = try await alice.core.sendText("während ich oben lese", to: bob.key)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.message(second, chat: alice.key)?.read, false)
        XCTAssertNotEqual(alice.core.store.message(second, chat: bob.key)?.status, .read)
        await bob.core.setReading(true, chat: alice.key)
        XCTAssertEqual(bob.core.store.message(second, chat: alice.key)?.read, true)

        // Im Hintergrund geweckt (Abruf, Push): der Chat ist noch „offen“, aber niemand sieht hin.
        _ = await bob.core.willSleep()
        await bob.core.reconnect()
        let third = try await alice.core.sendText("im Hintergrund", to: bob.key)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.message(third, chat: alice.key)?.read, false)
        await bob.core.didWake()
        XCTAssertEqual(bob.core.store.message(third, chat: alice.key)?.read, true)
    }

    func testStartedUnseenReadsNothing() async throws {
        let (alice, bob) = try await pair()
        await bob.core.startUnseen()
        await bob.core.setOpenChat(alice.key)
        let id = try await alice.core.sendText("Hallo", to: bob.key)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.message(id, chat: alice.key)?.read, false)
    }

    func testEditingAfterTheWindowFails() async throws {
        let (alice, bob) = try await pair()
        let id = try await alice.core.sendText("Alt", to: bob.key)
        try alice.core.store.db.execute("UPDATE messages SET sent_at = sent_at - ? WHERE id = ?", [.int(Messenger.editWindowMs + 60_000), .text(id)])
        do {
            try await alice.core.edit(id, in: bob.key, text: "Neu")
            XCTFail("zu spät")
        } catch { XCTAssertEqual(error as? EditTooLate, EditTooLate()) }
        XCTAssertEqual(alice.core.store.message(id, chat: bob.key)?.text, "Alt")
    }

    func testDraftKeepsItsMentions() async throws {
        let (alice, bob) = try await pair()
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key])
        let mention = Mention(id: bob.key, start: 6, length: 4)
        await alice.core.saveDraft("Hallo @Bob", mentions: [mention], chat: group)
        var draft = await alice.core.draft(group)
        XCTAssertEqual(draft.text, "Hallo @Bob")
        XCTAssertEqual(draft.mentions, [mention])
        await alice.core.saveDraft("", chat: group)
        draft = await alice.core.draft(group)
        XCTAssertEqual(draft.text, "")
        XCTAssertTrue(draft.mentions.isEmpty)
    }

    func testTypingInGroupsOnlyFromMembers() async throws {
        let (alice, bob) = try await pair()
        let stranger = try await SocialPeer.make("Fremd")
        await SocialPeer.befriend([alice, stranger])
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key])
        await alice.core.peerTyping(stranger.key, TypingSignal(typing: true, groupId: group))
        var typists = await alice.core.typists(group)
        XCTAssertTrue(typists.isEmpty, "kein Mitglied")
        await alice.core.peerTyping(bob.key, TypingSignal(typing: true, groupId: group, recording: true))
        typists = await alice.core.typists(group)
        XCTAssertEqual(typists.map(\.key), [bob.key])
        let recording = await alice.core.isRecording(group), direct = await alice.core.isTyping(bob.key)
        XCTAssertTrue(recording)
        XCTAssertFalse(direct, "tippt in der Gruppe, nicht im Einzelchat")
        await alice.core.peerTyping(bob.key, TypingSignal(typing: false, groupId: group))
        typists = await alice.core.typists(group)
        XCTAssertTrue(typists.isEmpty)
        // Bleibt das nächste Lebenszeichen aus, endet die Anzeige von selbst.
        await alice.core.setTyping(group, user: bob.key, typing: true, recording: false, ttl: 0.05)
        try await eventually("abgelaufen", timeout: 2) { await !alice.core.isTyping(group) }
    }

    func testBlockedChatWithMessagesStaysInTheList() async throws {
        let (alice, bob) = try await pair()
        try await alice.core.sendText("Hallo", to: bob.key)
        var c = try XCTUnwrap(alice.core.store.contact(bob.key))
        c.blocked = true
        alice.core.store.upsert(c)
        XCTAssertEqual(alice.core.store.chatSummaries().map(\.id), [bob.key])
    }

    func testMediaCountAndStrip() throws {
        let store = try Store(path: nil), chat = String(repeating: "a", count: 64)
        func put(_ id: String, at: Int64, text: String = "", _ media: (inout MessageMedia) -> Void = { _ in }, plain: Bool = false) {
            var m = ChatMessage(id: id, chat: chat, outgoing: false, kind: .text, text: text, sentAt: at, receivedAt: at, status: .delivered,
                                read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
            if !plain {
                var x = MessageMedia()
                media(&x)
                m.media = x
            }
            store.insert(m)
            store.setMedia(chat: chat, id: id, m.media)
        }
        func file(_ mime: String) -> MessageMedia.FileRef { MessageMedia.FileRef(fileId: "f", name: "x", mime: mime, size: 1) }
        put("text", at: 1, text: "nur Text", plain: true)
        put("bild", at: 2, { $0.file = file("image/jpeg") })
        put("video", at: 3, { $0.file = file("video/mp4") })
        put("pdf", at: 4, { $0.file = file("application/pdf") })
        put("notiz", at: 5, { $0.file = file("video/mp4"); $0.file?.videoNote = true })
        put("sprache", at: 6, { $0.file = file("audio/ogg"); $0.voice = .init(durationMs: 1000, waveform: Data()) })
        put("einmal", at: 7, { $0.file = file("image/jpeg"); $0.viewOnce = .init(kind: .photo) })
        XCTAssertEqual(store.mediaCount(chat: chat), 4, "Bild, Video, PDF, Videonotiz")
        XCTAssertEqual(store.mediaStrip(chat: chat).map(\.id), ["video", "bild"])
        XCTAssertEqual(store.mediaStrip(chat: chat, limit: 1).map(\.id), ["video"])
        XCTAssertEqual(store.starredCount(chat: chat), 0)
        for id in ["bild", "text"] { store.setStarred(chat: chat, id: id, true) }
        XCTAssertEqual(store.starredCount(chat: chat), 2)
    }
}
