import Foundation
import XCTest
@testable import MeshUpCore

/// Bereich Chats: Speicher (markierte Nachrichten, Favoriten, „ungelesen“, Listen, Threads) und zwei iOS-Clients über einen
/// lokalen Mesh-Node für die Nachrichteninfo (übergeben, zugestellt, gelesen, abgespielt) und das Lesen je Thread.
final class ChatsMessengerTests: XCTestCase {
    private func message(_ id: String, chat: String, outgoing: Bool = false, at: Int64, thread: String? = nil) -> ChatMessage {
        ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: "Text \(id)", sentAt: at, receivedAt: at,
                    status: outgoing ? .sent : .read, read: outgoing, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
    }

    /// Umfrage mit Laufzeit: nach dem Ende zählt keine Stimme mehr, der Ersteller schickt den Endstand.
    func testPollEndsAtStopsVotesAndClosesOwnPoll() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let peer = String(repeating: "b", count: 64)
        m.store.upsert(Contact(key: peer, name: "Bea", saved: true, createdAt: 1))
        let now = Store.now()
        let open = try await m.send(OutgoingMessage(text: "Pizza?", poll: PollInfo(options: ["Ja", "Nein"], multiple: false, endsAt: now + 3_600_000)), to: peer)
        let due = try await m.send(OutgoingMessage(text: "Kino?", poll: PollInfo(options: ["Ja", "Nein"], multiple: false, endsAt: now - 1_000)), to: peer)
        XCTAssertTrue(m.store.setVote(chat: peer, pollId: open, voter: peer, choices: [0], at: now))
        XCTAssertFalse(m.store.setVote(chat: peer, pollId: due, voter: peer, choices: [1], at: now), "nach dem Ende")
        XCTAssertTrue(m.store.setVote(chat: peer, pollId: due, voter: peer, choices: [1], at: now - 2_000), "vor dem Ende abgegeben")
        try await m.vote([0], poll: due, in: peer)
        XCTAssertNil(m.store.message(due, chat: peer)?.votes[m.myKey], "eigene Stimme nach dem Ende")
        XCTAssertEqual(m.store.message(due, chat: peer)?.pollEnded(), true)
        XCTAssertEqual(m.store.message(open, chat: peer)?.pollEnded(), false)
        let closed = await m.closeDuePolls()
        XCTAssertEqual(closed, 1)
        XCTAssertEqual(m.store.message(due, chat: peer)?.pollClosed, true)
        XCTAssertEqual(m.store.message(due, chat: peer)?.votes[peer]?.choices, [1])
        XCTAssertEqual(m.store.message(open, chat: peer)?.pollClosed, false)
        let again = await m.closeDuePolls()
        XCTAssertEqual(again, 0)
    }

    func testScheduledEditAndSendNow() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let peer = String(repeating: "b", count: 64)
        m.store.upsert(Contact(key: peer, name: "Bea", saved: true, createdAt: 1))
        let later = Store.now() + 86_400_000
        await m.schedule("Hallo", to: peer, at: later)
        let planned = await m.scheduled(chat: peer)
        let id = try XCTUnwrap(planned.first?.id)
        await m.updateScheduled(id, text: "Hallo Bea", at: later + 60_000)
        let edited = await m.scheduled(chat: peer)
        XCTAssertEqual(edited.map(\.text), ["Hallo Bea"])
        XCTAssertEqual(edited.first?.sendAt, later + 60_000)
        let sent = await m.sendScheduledNow(id)
        let left = await m.scheduled(chat: peer)
        XCTAssertTrue(left.isEmpty)
        XCTAssertEqual(m.store.message(try XCTUnwrap(sent), chat: peer)?.text, "Hallo Bea")
    }

    func testStoreStarredFlagsListsThreads() throws {
        let store = try Store(path: nil)
        let chat = String(repeating: "a", count: 64)
        let now = Store.now()
        store.upsert(Contact(key: chat, name: "Anna", saved: true, createdAt: now))
        for (i, id) in ["root", "r1", "r2", "x"].enumerated() {
            store.insert(message(id, chat: chat, outgoing: id == "r2", at: now + Int64(i)))
        }
        store.setExtras(chat: chat, id: "r1", poll: nil, link: nil, thread: "root", forwarded: false)
        store.setExtras(chat: chat, id: "r2", poll: nil, link: nil, thread: "root", forwarded: false)
        try store.db.execute("UPDATE messages SET read = 0 WHERE chat = ? AND id = 'r1'", [.text(chat)])

        // Markiert: neueste zuerst, aufheben.
        store.setStarred(chat: chat, id: "x", true)
        store.setStarred(chat: chat, id: "root", true)
        XCTAssertEqual(store.starredIds(chat: chat), ["x", "root"])
        XCTAssertEqual(store.starredMessages().map(\.id).sorted(), ["root", "x"])
        store.setStarred(chat: chat, id: "x", false)
        XCTAssertEqual(store.starredMessages(chat: chat).map(\.id), ["root"])

        // Threads: zwei Antworten, eine ungelesen, „mein Thread“ wegen der eigenen Antwort.
        let threads = store.threads(chat: chat, myKey: "me")
        XCTAssertEqual(threads.count, 1)
        XCTAssertEqual(threads.first?.root, "root")
        XCTAssertEqual(threads.first?.replies, 2)
        XCTAssertEqual(threads.first?.unread, 1)
        XCTAssertEqual(threads.first?.last?.id, "r2")
        XCTAssertEqual(threads.first?.mine, true)
        XCTAssertEqual(store.threadMessages(chat: chat, root: "root").map(\.id), ["r1", "r2"])
        XCTAssertEqual(store.markThreadRead(chat: chat, root: "root").map(\.id), ["r1"])
        XCTAssertEqual(store.threads(chat: chat, myKey: "me").first?.unread, 0)

        // Favorit und Marke „ungelesen“.
        store.updateChatFlags(chat) { $0.favorite = true }
        store.updateChatFlags(chat) { $0.unreadMark = true }
        XCTAssertEqual(store.chatFlags()[chat]?.favorite, true)
        XCTAssertEqual(store.chatFlags()[chat]?.unreadMark, true)

        // Eigene Listen.
        store.saveChatList(ChatList(id: "l1", name: "Familie", emoji: "🏠", color: 2, position: 0, chats: [chat]))
        store.saveChatList(ChatList(id: "l2", name: "Arbeit", emoji: "💼", color: 1, position: 1, chats: []))
        store.addToChatList("l2", chats: [chat, chat])
        XCTAssertEqual(store.chatLists().map(\.name), ["Familie", "Arbeit"])
        XCTAssertEqual(store.chatLists().last?.chats, [chat])
        store.deleteChatList("l1")
        XCTAssertEqual(store.chatLists().map(\.id), ["l2"])
    }

    func testMessageInfoBetweenTwoSwiftClients() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.start()
        await b.start()
        defer {
            Task {
                await a.stop()
                await b.stop()
            }
        }
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Tunnel", timeout: 15) { await a.connectionStatus().linked.contains(b.myKey) }
        func at(_ m: Messenger, _ chat: String, _ id: String) async -> ChatMessage? { await m.messages(chat: chat).first { $0.id == id } }

        let id = try await a.sendText("Hallo Bob", to: b.myKey)
        try await eventually("zugestellt") { await at(a, b.myKey, id)?.status == .delivered }
        let sentMessage = await at(a, b.myKey, id)
        var info = await a.messageInfo(try XCTUnwrap(sentMessage))
        XCTAssertFalse(info.group)
        XCTAssertEqual(info.entries.count, 1)
        XCTAssertGreaterThan(info.entries[0].receipt.sentAt, 0)
        XCTAssertGreaterThan(info.entries[0].receipt.deliveredAt, 0)
        XCTAssertEqual(info.entries[0].receipt.sentPath, RouteInfo.Via.meshNode)
        XCTAssertEqual(info.entries[0].receipt.readAt, 0)

        await b.setOpenChat(a.myKey)
        try await eventually("gelesen") { await at(a, b.myKey, id)?.status == .read }
        try await eventually("Lesezeit") {
            guard let m = await at(a, b.myKey, id) else { return false }
            return await a.messageInfo(m).entries[0].receipt.readAt > 0
        }
        let readMessage = await at(a, b.myKey, id)
        info = await a.messageInfo(try XCTUnwrap(readMessage))
        XCTAssertGreaterThanOrEqual(info.entries[0].receipt.readAt, info.entries[0].receipt.sentAt - 60_000)
        await b.setOpenChat(nil)

        // Thread: Bobs Antwort im Thread bleibt ungelesen, bis Ada den Thread öffnet; dann gelesen bei Bob.
        var draft = OutgoingMessage(text: "Im Thread", replyTo: id, thread: id)
        draft.thread = id
        let reply = try await b.send(draft, to: a.myKey)
        try await eventually("Thread-Antwort bei Ada") { await at(a, b.myKey, reply) != nil }
        let threads = await a.threads(chat: b.myKey)
        XCTAssertEqual(threads.map(\.root), [id])
        XCTAssertEqual(threads.first?.replies, 1)
        await a.markThreadRead(chat: b.myKey, root: id)
        try await eventually("Thread gelesen bei Bob") { await at(b, a.myKey, reply)?.status == .read }

        // Markiert und Liste in der Messenger-Schnittstelle.
        await a.setStarred([id], in: b.myKey, true)
        let starred = await a.starredMessages()
        XCTAssertEqual(starred.map(\.id), [id])
        await a.setFavorite(b.myKey, true)
        await a.markUnread(b.myKey)
        var flags = await a.chatFlags()
        XCTAssertEqual(flags[b.myKey]?.favorite, true)
        XCTAssertEqual(flags[b.myKey]?.unreadMark, true)
        await a.markChatRead(b.myKey)
        flags = await a.chatFlags()
        XCTAssertEqual(flags[b.myKey]?.unreadMark, false)
    }
}
