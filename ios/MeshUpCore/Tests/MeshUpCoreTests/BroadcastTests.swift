import Foundation
import XCTest
@testable import MeshUpCore

/// Broadcast-Listen: Regeln aus BroadcastsTest.kt und der Ablauf über zwei Empfänger – Kopien als gewöhnliche Direktnachrichten,
/// Sammelstatus, Zitate, Bearbeiten und Löschen für alle.
final class BroadcastTests: XCTestCase {
    func testTargetsAndAggregate() {
        let a = String(repeating: "a", count: 64), b = String(repeating: "b", count: 64), me = String(repeating: "c", count: 64)
        XCTAssertEqual(BroadcastRules.targets([a, b, a, me, "kaputt", "A" + String(repeating: "a", count: 63)], blocked: [b], me: me), [a])
        XCTAssertEqual(BroadcastRules.targets((0..<300).map { String(format: "%064x", $0) }, blocked: [], me: me).count, BroadcastRules.maxRecipients)
        XCTAssertNil(BroadcastRules.aggregate([]))
        XCTAssertEqual(BroadcastRules.aggregate([.read, .failed, .delivered]), .failed)
        XCTAssertEqual(BroadcastRules.aggregate([.read, .read]), .read)
        XCTAssertEqual(BroadcastRules.aggregate([.read, .delivered]), .delivered)
        XCTAssertEqual(BroadcastRules.aggregate([.read, .sent]), .sent)
        XCTAssertEqual(BroadcastRules.aggregate([.read, .pending]), .pending)
        XCTAssertEqual(BroadcastRules.title("  ", recipients: 3), "3 Empfänger")
        XCTAssertEqual(BroadcastRules.title(" Familie ", recipients: 3), "Familie")
        XCTAssertEqual(BroadcastRules.recipientLine(["bea", "Anna", "carl"]), "Anna, bea, carl")
        XCTAssertTrue(BroadcastRules.isListId(BroadcastRules.newListId()))
        XCTAssertFalse(BroadcastRules.isListId(a))
    }

    func testSendQuoteEditAndDeleteForAll() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        let list = try await me.core.createBroadcastList(name: "", recipients: [anna.key, ben.key, anna.key])
        let chats = await me.core.chats()
        let summary = try XCTUnwrap(chats.first { $0.contact.key == list })
        XCTAssertEqual(summary.broadcast?.recipients, [anna.key, ben.key])
        XCTAssertEqual(summary.contact.name, "2 Empfänger")

        let master = try await me.core.send(OutgoingMessage(text: "Hallo zusammen"), to: list)
        var listMessages = await me.core.messages(chat: list).filter { $0.kind == .text }
        XCTAssertEqual(listMessages.map(\.id), [master])
        XCTAssertEqual(listMessages.first?.status, .pending)
        let copies = await me.core.broadcastDeliveries(master)
        XCTAssertEqual(Set(copies.map(\.recipient)), [anna.key, ben.key])
        XCTAssertFalse(copies.contains { $0.copyId == master }, "jede Kopie mit eigener ID")

        // Anna bekommt es als gewöhnliche Direktnachricht, Ben noch nicht: Sammelstatus bleibt beim schwächsten.
        try await SocialNet.deliver(me, anna)
        XCTAssertEqual(anna.core.store.messages(chat: me.key).filter { $0.kind == .text }.map(\.text), ["Hallo zusammen"])
        listMessages = await me.core.messages(chat: list).filter { $0.kind == .text }
        XCTAssertEqual(listMessages.first?.status, .pending)
        try await SocialNet.deliver(me, ben)
        listMessages = await me.core.messages(chat: list).filter { $0.kind == .text }
        XCTAssertEqual(listMessages.first?.status, .delivered)

        // Antwort mit Zitat: je Empfänger zeigt das Zitat auf dessen Kopie.
        var draft = OutgoingMessage(text: "Nachtrag")
        draft.replyTo = master
        let second = try await me.core.send(draft, to: list)
        try await SocialNet.settle([me, anna, ben])
        let annaCopy = try XCTUnwrap(copies.first { $0.recipient == anna.key }).copyId
        let annaSecond = try XCTUnwrap(anna.core.store.messages(chat: me.key).first { $0.text == "Nachtrag" })
        XCTAssertEqual(annaSecond.replyTo, annaCopy)
        let inList = await me.core.messages(chat: list)
        XCTAssertNotNil(inList.first { $0.id == second })

        // Bearbeiten und Löschen am Original gelten für alle Kopien.
        try await me.core.edit(master, in: list, text: "Hallo ihr")
        try await SocialNet.settle([me, anna, ben])
        for p in [anna, ben] {
            let m = try XCTUnwrap(p.core.store.messages(chat: me.key).first { $0.text == "Hallo ihr" })
            XCTAssertTrue(m.edited)
        }
        try await me.core.deleteForAll([master], in: list)
        try await SocialNet.settle([me, anna, ben])
        for p in [anna, ben] {
            XCTAssertTrue(p.core.store.messages(chat: me.key).contains { $0.deleted }, "gelöscht bei \(p.key.prefix(6))")
        }
        XCTAssertTrue(me.core.store.messages(chat: anna.key).contains { $0.deleted })

        // Ändern: Ben raus; Liste löschen lässt die Kopien stehen.
        try await me.core.updateBroadcastList(list, name: "Nur Anna", recipients: [anna.key])
        let info = await me.core.broadcastList(list)
        XCTAssertEqual(info?.title, "Nur Anna")
        await me.core.deleteBroadcastList(list)
        let afterDelete = await me.core.chats()
        XCTAssertFalse(afterDelete.contains { $0.contact.key == list })
        XCTAssertFalse(me.core.store.messages(chat: ben.key).isEmpty)
    }
}
