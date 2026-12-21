import XCTest
@testable import MeshUpCore

/// Benachrichtigungen bei Reaktionen auf eigene Nachrichten (Notifications/ReactionNotice.swift, Notifier.notifyReaction und
/// IncomingHandler.onReaction der App): wann der Kern meldet, mit welchem Text, und wann das Nachsehen sie wegräumt.
final class ReactionNoticeTests: XCTestCase {
    private struct Seen: Equatable {
        var notice: ReactionNotice
        var title: String
        var body: String
    }

    private func notices(_ log: EventLog) async -> [Seen] {
        await log.events.compactMap { e in
            guard case .incoming(let chat, let id, let sender, let preview) = e, let n = ReactionNotice(chat: chat, eventId: id) else { return nil }
            return Seen(notice: n, title: sender, body: preview)
        }
    }

    private func listen(_ p: SocialPeer) -> (EventLog, Task<Void, Never>) {
        let log = EventLog()
        let events = p.core.events
        return (log, Task { for await e in events { await log.add(e) } })
    }

    /// Bis [count] Hinweise da sind (die Ereignisse laufen über einen eigenen Task).
    private func wait(_ log: EventLog, count: Int) async throws -> [Seen] {
        try await eventually("\(count) Hinweis(e)", timeout: 3) { await self.notices(log).count >= count }
        return await notices(log)
    }

    func testEventIdRoundTrip() {
        let n = ReactionNotice(chat: "c", messageId: "m-1~ab", reactor: "x:12345678:whatsapp:4915")
        XCTAssertEqual(ReactionNotice(chat: "c", eventId: n.eventId), n)
        XCTAssertNil(ReactionNotice(chat: "c", eventId: "m-1"))
        XCTAssertNil(ReactionNotice(chat: "c", eventId: "reaction:nur-eins"))
        XCTAssertNil(SocialNotice(messageId: n.eventId))
        XCTAssertEqual(n.notificationId, "reaction-c")
        let shown = ShownNotification(identifier: "irgendwas", userInfo: n.userInfo)
        XCTAssertEqual(shown.kind, .reaction(chat: "c", message: "m-1~ab", reactor: n.reactor))
        XCTAssertEqual(NotificationGroups.thread(shown.kind, concealed: false), "c")
    }

    func testReactionOnOwnMessageNotifiesAndWithdrawalClearsIt() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        await SocialPeer.befriend([alice, bob])
        let (log, listener) = listen(alice)
        defer { listener.cancel() }
        let id = try await alice.core.sendText("Bis *gleich*", to: bob.key)
        try await SocialNet.deliver(alice, bob)

        try await bob.core.react("❤️", to: id, in: alice.key)
        try await SocialNet.deliver(bob, alice)
        var seen = try await wait(log, count: 1)
        XCTAssertEqual(seen, [Seen(notice: ReactionNotice(chat: bob.key, messageId: id, reactor: bob.key), title: "Bob",
                                   body: "Hat mit ❤️ auf „Bis gleich“ reagiert")])

        // Steht die Reaktion noch, bleibt die Benachrichtigung; zurückgenommen geht sie.
        let shown = [ShownNotification(kind: .reaction(chat: bob.key, message: id, reactor: bob.key))]
        var facts = await alice.core.notificationFacts(for: shown)
        XCTAssertEqual(NotificationRules.action(shown[0], facts: facts, prefs: NotificationPrefs()), .keep)
        try await bob.core.react("", to: id, in: alice.key)
        try await SocialNet.deliver(bob, alice)
        facts = await alice.core.notificationFacts(for: shown)
        XCTAssertEqual(NotificationRules.action(shown[0], facts: facts, prefs: NotificationPrefs()), .remove)

        // Ein anderes Emoji meldet sich neu.
        try await bob.core.react("😂", to: id, in: alice.key)
        try await SocialNet.deliver(bob, alice)
        seen = try await wait(log, count: 2)
        XCTAssertEqual(seen.last?.body, "Hat mit 😂 auf „Bis gleich“ reagiert")
        // Bobs Nachricht, auf die Alice reagiert: bei Alice kein Hinweis (nicht ihre).
        let fromBob = try await bob.core.sendText("Und du?", to: alice.key)
        try await SocialNet.deliver(bob, alice)
        try await alice.core.react("👍", to: fromBob, in: bob.key)
        try await Task.sleep(nanoseconds: 200_000_000)
        let count = await notices(log).count
        XCTAssertEqual(count, 2)
    }

    func testOpenMutedLockedOrSwitchedOffChatsStayQuiet() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        await SocialPeer.befriend([alice, bob])
        let (log, listener) = listen(alice)
        defer { listener.cancel() }
        var ids = [String]()
        for i in 0..<4 { ids.append(try await alice.core.sendText("Nachricht \(i)", to: bob.key)) }
        try await SocialNet.deliver(alice, bob)

        // Offener Chat (App vorn).
        await alice.core.setOpenChat(bob.key)
        try await bob.core.react("👍", to: ids[0], in: alice.key)
        try await SocialNet.deliver(bob, alice)
        await alice.core.setOpenChat(nil)
        // Stummgeschaltet.
        alice.core.store.updateChatSettings(bob.key) { $0.mutedUntil = Store.now() + 3_600_000 }
        try await bob.core.react("👍", to: ids[1], in: alice.key)
        try await SocialNet.deliver(bob, alice)
        alice.core.store.updateChatSettings(bob.key) { $0.mutedUntil = 0 }
        // Für Einzelchats ausgeschaltet.
        await alice.core.setReactionNotifySettings(ReactionNotifySettings(direct: false, groups: true))
        let off = await alice.core.reactionNotifySettings
        XCTAssertEqual(off, ReactionNotifySettings(direct: false, groups: true))
        try await bob.core.react("👍", to: ids[2], in: alice.key)
        try await SocialNet.deliver(bob, alice)
        await alice.core.setReactionNotifySettings(ReactionNotifySettings())
        try await Task.sleep(nanoseconds: 200_000_000)
        var count = await notices(log).count
        XCTAssertEqual(count, 0)
        // Wieder an: meldet sich.
        try await bob.core.react("👍", to: ids[3], in: alice.key)
        try await SocialNet.deliver(bob, alice)
        count = try await wait(log, count: 1).count
        XCTAssertEqual(count, 1)
        XCTAssertEqual(alice.core.store.message(ids[0], chat: bob.key)?.reactions[bob.key]?.emoji, "👍", "gespeichert wird trotzdem")
    }

    func testGroupReactionNamesGroupAndReactor() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob"), carol = try await SocialPeer.make("Carol")
        await SocialPeer.befriend([alice, bob, carol])
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key])
        try await SocialNet.settle([alice, bob, carol])
        let (aliceLog, aliceListener) = listen(alice)
        let (bobLog, bobListener) = listen(bob)
        defer {
            aliceListener.cancel()
            bobListener.cancel()
        }
        let id = try await alice.core.sendText("Treffen um acht", to: group)
        try await SocialNet.settle([alice, bob, carol])
        try await carol.core.react("👍", to: id, in: group)
        try await SocialNet.settle([alice, bob, carol])
        let seen = try await wait(aliceLog, count: 1)
        XCTAssertEqual(seen, [Seen(notice: ReactionNotice(chat: group, messageId: id, reactor: carol.key), title: "Team",
                                   body: "Carol: Hat mit 👍 auf „Treffen um acht“ reagiert")])
        // Bob sieht die Reaktion, aber die Nachricht ist nicht seine.
        let bobSeen = await notices(bobLog)
        XCTAssertTrue(bobSeen.isEmpty)
        // Gruppen ausgeschaltet: still.
        await alice.core.setReactionNotifySettings(ReactionNotifySettings(direct: true, groups: false))
        try await bob.core.react("🎉", to: id, in: group)
        try await SocialNet.settle([alice, bob, carol])
        try await Task.sleep(nanoseconds: 200_000_000)
        let count = await notices(aliceLog).count
        XCTAssertEqual(count, 1)
    }

    /// Rein nach den Regeln: ohne Inhalt, aus, offen, stumm, gesperrt, blockiert, weg.
    func testRulesForShownReactions() {
        let shown = ShownNotification(kind: .reaction(chat: "c", message: "m", reactor: "r"))
        var facts = NotificationFacts()
        facts.chats["c"] = NotificationFacts.Chat()
        facts.reactions = [NotificationFacts.reactionKey(chat: "c", id: "m", reactor: "r")]
        XCTAssertEqual(NotificationRules.action(shown, facts: facts, prefs: NotificationPrefs()), .keep)
        XCTAssertEqual(NotificationRules.action(shown, facts: facts, prefs: NotificationPrefs(enabled: false)), .remove)
        XCTAssertEqual(NotificationRules.action(shown, facts: facts, prefs: NotificationPrefs(appLock: true, showContent: false)), .remove)
        XCTAssertEqual(NotificationRules.action(shown, facts: facts, prefs: NotificationPrefs(appLock: true, showContent: true)), .keep)
        var open = facts
        open.openChat = "c"
        XCTAssertEqual(NotificationRules.action(shown, facts: open, prefs: NotificationPrefs()), .remove)
        var muted = facts
        muted.chats["c"]?.muted = true
        XCTAssertEqual(NotificationRules.action(shown, facts: muted, prefs: NotificationPrefs()), .remove)
        var locked = facts
        locked.chats["c"]?.locked = true
        XCTAssertEqual(NotificationRules.action(shown, facts: locked, prefs: NotificationPrefs()), .remove)
        var blocked = facts
        blocked.blocked = ["r"]
        XCTAssertEqual(NotificationRules.action(shown, facts: blocked, prefs: NotificationPrefs()), .remove)
        var gone = facts
        gone.reactions = []
        XCTAssertEqual(NotificationRules.action(shown, facts: gone, prefs: NotificationPrefs()), .remove)
        var unknown = facts
        unknown.chats = [:]
        unknown.chatsKnown = false
        XCTAssertEqual(NotificationRules.action(shown, facts: unknown, prefs: NotificationPrefs()), .keep)
        XCTAssertEqual(NotificationGroups.delivery(shown.kind, identifier: "reaction-c", shown: true), .alert)
    }
}
