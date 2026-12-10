import XCTest
@testable import MeshUpCore

/// Offene Benachrichtigungen folgen dem Stand (Notifier der App, d6d61dec): Kennungen und Gruppen, was eine gezeigte darstellt,
/// die Einstellungen samt Wechsel, die Regeln und der Stand aus der Datenbank.
final class NotificationRulesTests: XCTestCase {
    private let anna = String(repeating: "a1", count: 32)
    private let ben = String(repeating: "b2", count: 32)

    // ---------------------------------------------------------------- Kennungen und Gruppen

    func testIdentifiersAndThreadsLikeTheApp() {
        XCTAssertEqual(NotificationKeys.message(chat: anna, id: "m1"), "\(anna)-m1")
        XCTAssertEqual(NotificationKeys.missedCall(entry: "c1"), "call-c1")
        XCTAssertEqual(NotificationKeys.feed(kind: 3, about: "p1"), "feed:3:p1")
        XCTAssertEqual(NotificationKeys.invite("i1"), "invite:i1")
        XCTAssertEqual(NotificationKeys.feedPost("p1"), ["feed:1:p1", "feed:2:p1", "feed:3:p1", "feed:4:p1"])
        XCTAssertEqual(NotificationKeys.feedPerson(anna), ["feed:0:\(anna)", "feed:5:\(anna)", "feed:6:\(anna)"])
        // Weitere Reaktionen auf denselben Beitrag klingeln nicht erneut – nur die.
        XCTAssertTrue(NotificationKeys.alertsOnce("feed:3:p1"))
        XCTAssertFalse(NotificationKeys.alertsOnce("feed:1:p1"))
        XCTAssertFalse(NotificationKeys.alertsOnce("\(anna)-m1"))
        // Je Chat ein Stapel, ohne Inhalt einer für alle; Erwähnungen im Status und Feed je für sich.
        XCTAssertEqual(NotificationKeys.messageThread(chat: anna, concealed: false), anna)
        XCTAssertEqual(NotificationKeys.messageThread(chat: anna, concealed: true), "~hidden")
        let threads = [anna, NotificationKeys.concealedThread, NotificationKeys.storyMentionThread, NotificationKeys.feedThread]
        XCTAssertEqual(Set(threads).count, threads.count)
    }

    func testShownNotificationFromUserInfoAndIdentifier() {
        func kind(_ id: String, _ info: [AnyHashable: Any]) -> ShownNotification.Kind { ShownNotification(identifier: id, userInfo: info).kind }
        XCTAssertEqual(kind("x", ["chat": anna, "kind": "message", "id": "m1"]), .message(chat: anna, id: "m1"))
        // Ältere ohne Nachricht bzw. Hinweise einer Gruppe: nur der Chat.
        XCTAssertEqual(kind("x", ["chat": anna, "kind": "message"]), .message(chat: anna, id: nil))
        XCTAssertEqual(kind("x", ["chat": anna, "kind": "message", "id": "note-17"]), .message(chat: anna, id: nil))
        XCTAssertEqual(kind("\(anna)-story:s1", ["chat": anna, "story": "s1"]), .storyMention(author: anna, story: "s1"))
        XCTAssertEqual(kind("call-c1", ["chat": anna, "missedCall": "c1", "video": true]), .missedCall(chat: anna, entry: "c1"))
        // Feed und Einladungen: aus der Kodierung (auch unter der Kennung eines Weckrufs) bzw. aus der Kennung.
        XCTAssertEqual(kind("wake-1", ["social": "social:3:\(anna):\(ben):p1::"]), .feed(kind: 3, about: "p1"))
        XCTAssertEqual(kind("wake-2", ["social": "social:0:\(anna)::::"]), .feed(kind: 0, about: anna))
        XCTAssertEqual(kind("wake-3", ["social": "social:20:\(anna)::::i1"]), .invite("i1"))
        XCTAssertEqual(kind("feed:5:\(anna)", [:]), .feed(kind: 5, about: anna))
        XCTAssertEqual(kind("invite:i2", [:]), .invite("i2"))
        XCTAssertEqual(kind("x", ["t": "wake"]), .wake)
        XCTAssertEqual(kind("sos-1", ["chat": anna, "sos": "1"]), .other)
        XCTAssertEqual(kind("backup", [:]), .other)
        XCTAssertEqual(kind("feed:x", [:]), .other)
        XCTAssertTrue(ShownNotification(identifier: "x", userInfo: ["chat": anna, "kind": "message", "hidden": true]).concealed)
        XCTAssertFalse(ShownNotification(identifier: "x", userInfo: ["chat": anna, "kind": "message"]).concealed)
        XCTAssertEqual(ShownNotification(kind: .feed(kind: 2, about: "p1")).feedIdentifier, "feed:2:p1")
    }

    // ---------------------------------------------------------------- Einstellungen

    func testPrefsSharedThroughDefaultsAndTheirChanges() throws {
        let name = "notif-prefs-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        // Ohne Eintrag: an, mit Inhalt.
        XCTAssertEqual(NotificationPrefs(defaults: defaults), NotificationPrefs())
        let p = NotificationPrefs(enabled: false, appLock: true, showContent: false)
        p.save(to: defaults)
        XCTAssertEqual(NotificationPrefs(defaults: defaults), p)
        // Ohne Inhalt nur mit App-Sperre (hideNotificationContent der App).
        XCTAssertTrue(NotificationPrefs(appLock: true, showContent: false).hideContent)
        XCTAssertFalse(NotificationPrefs(appLock: false, showContent: false).hideContent)
        XCTAssertFalse(NotificationPrefs(appLock: true, showContent: true).hideContent)

        let on = NotificationPrefs()
        XCTAssertEqual(NotificationPrefs.change(from: on, to: NotificationPrefs(enabled: false)), .switchedOff)
        XCTAssertEqual(NotificationPrefs.change(from: on, to: NotificationPrefs(appLock: true, showContent: false)), .contentHidden)
        // App-Sperre eingeschaltet, Inhalt war schon aus: verbirgt jetzt.
        XCTAssertEqual(NotificationPrefs.change(from: NotificationPrefs(showContent: false), to: NotificationPrefs(appLock: true, showContent: false)), .contentHidden)
        XCTAssertNil(NotificationPrefs.change(from: NotificationPrefs(enabled: false), to: on))
        XCTAssertNil(NotificationPrefs.change(from: NotificationPrefs(appLock: true, showContent: false), to: on))
        XCTAssertNil(NotificationPrefs.change(from: on, to: on))
    }

    // ---------------------------------------------------------------- Regeln

    private func facts(_ change: (inout NotificationFacts) -> Void = { _ in }) -> NotificationFacts {
        var f = NotificationFacts()
        f.chats = [anna: .init(unread: 2), ben: .init(unread: 1)]
        f.messages = [NotificationFacts.key(chat: anna, id: "m1"): .init(), NotificationFacts.key(chat: anna, id: "m2"): .init(mentionsMe: true)]
        change(&f)
        return f
    }

    private func act(_ kind: ShownNotification.Kind, concealed: Bool = false, settled: Bool = true, _ f: NotificationFacts,
                     prefs: NotificationPrefs = NotificationPrefs(), change: NotificationPrefs.Change? = nil) -> NotificationAction {
        NotificationRules.action(ShownNotification(kind: kind, concealed: concealed, settled: settled), facts: f, prefs: prefs, change: change)
    }

    func testMessagesFollowReadDeletedOpenedBlockedAndGone() {
        let m1 = ShownNotification.Kind.message(chat: anna, id: "m1")
        XCTAssertEqual(act(m1, facts()), .keep)
        XCTAssertEqual(act(m1, facts { $0.messages[NotificationFacts.key(chat: self.anna, id: "m1")]?.read = true }), .remove, "gelesen")
        XCTAssertEqual(act(m1, facts { $0.messages[NotificationFacts.key(chat: self.anna, id: "m1")]?.gone = true }), .remove, "gelöscht bzw. abgelaufen")
        XCTAssertEqual(act(m1, facts { $0.messages = [:] }), .remove, "gibt es hier nicht mehr")
        XCTAssertEqual(act(m1, facts { $0.openChat = self.anna }), .remove, "Chat geöffnet")
        XCTAssertEqual(act(m1, facts { $0.openChat = self.ben }), .keep)
        XCTAssertEqual(act(m1, facts { $0.blocked = [self.anna] }), .remove, "blockiert")
        XCTAssertEqual(act(m1, facts { $0.chats[self.anna] = nil }), .remove, "Chat weg")
        XCTAssertEqual(act(m1, facts { $0.chats = [:]; $0.chatsKnown = false }), .keep, "Liste unbekannt: nichts wegnehmen")
        // Ohne bekannte Nachricht (ältere, Hinweis einer Gruppe): nach dem Chat – frisch gezeigte bleiben einen Moment.
        let old = ShownNotification.Kind.message(chat: anna, id: nil)
        XCTAssertEqual(act(old, facts()), .keep)
        XCTAssertEqual(act(old, facts { $0.chats[self.anna]?.unread = 0 }), .remove)
        XCTAssertEqual(act(old, settled: false, facts { $0.chats[self.anna]?.unread = 0 }), .keep)
    }

    func testMutedChatKeepsOnlyMentions() {
        let muted = facts { $0.chats[self.anna]?.muted = true }
        XCTAssertEqual(act(.message(chat: anna, id: "m1"), muted), .remove)
        XCTAssertEqual(act(.message(chat: anna, id: "m2"), muted), .keep, "ich bin erwähnt")
        XCTAssertEqual(act(.message(chat: anna, id: nil), muted), .remove)
        XCTAssertEqual(act(.message(chat: ben, id: nil), muted), .keep, "anderer Chat")
    }

    func testSwitchedOffAndHiddenContent() {
        let off = NotificationPrefs(enabled: false)
        let hidden = NotificationPrefs(appLock: true, showContent: false)
        let m1 = ShownNotification.Kind.message(chat: anna, id: "m1")
        let call = ShownNotification.Kind.missedCall(chat: anna, entry: "c1")
        let story = ShownNotification.Kind.storyMention(author: anna, story: "s1")
        // Aus: Was Namen und Text zeigt, geht; verpasste Anrufe nur beim Ausschalten (neue kommen weiter).
        XCTAssertEqual(act(m1, facts(), prefs: off), .remove)
        XCTAssertEqual(act(story, facts(), prefs: off), .remove)
        XCTAssertEqual(act(call, facts(), prefs: off), .keep)
        XCTAssertEqual(act(call, facts(), prefs: off, change: .switchedOff), .remove)
        XCTAssertEqual(act(.wake, facts(), prefs: off), .remove)
        // Ohne Inhalt: Nachrichten still ohne Namen und Text, verpasste Anrufe ohne Namen und Knöpfe, Erwähnungen gehen.
        XCTAssertEqual(act(m1, facts(), prefs: hidden), .conceal)
        XCTAssertEqual(act(m1, concealed: true, facts(), prefs: hidden), .keep)
        XCTAssertEqual(act(call, facts(), prefs: hidden), .conceal)
        XCTAssertEqual(act(call, concealed: true, facts(), prefs: hidden), .keep)
        XCTAssertEqual(act(story, facts(), prefs: hidden), .remove)
        XCTAssertEqual(act(story, concealed: true, facts(), prefs: hidden), .keep, "schon ohne Namen gezeigt")
        // Gesperrter Chat: wie ohne Inhalt, nur für ihn.
        let locked = facts { $0.chats[self.anna]?.locked = true }
        XCTAssertEqual(act(m1, locked), .conceal)
        XCTAssertEqual(act(call, locked), .conceal)
        XCTAssertEqual(act(.message(chat: ben, id: nil), locked), .keep)
        // Inhalt wieder an: Verborgenes bleibt verborgen (die App stellt nichts wieder her).
        XCTAssertEqual(act(m1, concealed: true, facts()), .keep)
    }

    func testMissedCallsStoryMentionsFeedAndWake() {
        let call = ShownNotification.Kind.missedCall(chat: anna, entry: "c1")
        XCTAssertEqual(act(call, facts()), .keep)
        XCTAssertEqual(act(call, facts { $0.openChat = self.anna }), .remove, "Chat geöffnet")
        XCTAssertEqual(act(call, facts { $0.blocked = [self.anna] }), .remove, "blockiert")
        XCTAssertEqual(act(call, facts { $0.chats = [:] }), .keep, "Anrufer ohne Chat bleibt")
        let story = ShownNotification.Kind.storyMention(author: anna, story: "s1")
        XCTAssertEqual(act(story, facts()), .keep)
        XCTAssertEqual(act(story, facts { $0.settledStories = ["s1"] }), .remove)
        // Feed und Einladungen: nur beim Wechsel (neue fragt die App vorher); geöffnete Beiträge räumt die App selbst.
        let feed = ShownNotification.Kind.feed(kind: 3, about: "p1")
        XCTAssertEqual(act(feed, facts()), .keep)
        XCTAssertEqual(act(feed, facts(), prefs: NotificationPrefs(enabled: false), change: .switchedOff), .remove)
        XCTAssertEqual(act(.invite("i1"), facts(), prefs: NotificationPrefs(appLock: true, showContent: false), change: .contentHidden), .remove)
        // Weckruf: weg, sobald die App vorn ist (sie hat abgeholt) – frisch gezeigte einen Moment nicht.
        XCTAssertEqual(act(.wake, facts()), .keep)
        XCTAssertEqual(act(.wake, facts { $0.appActive = true }), .remove)
        XCTAssertEqual(act(.wake, settled: false, facts { $0.appActive = true }), .keep)
        XCTAssertEqual(act(.other, facts(), prefs: NotificationPrefs(enabled: false), change: .switchedOff), .keep, "Notruf, Backup")
    }

    // ---------------------------------------------------------------- Stand aus der Datenbank

    func testFactsFromTheDatabase() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let me = m.myKey
        let now = Store.now()
        let store = m.store
        for key in [anna, ben] { store.upsert(Contact(key: key, name: key == anna ? "Anna" : "Ben", saved: true, createdAt: now - 1000)) }
        func message(_ id: String, chat: String, read: Bool = false, expiresAt: Int64 = 0, deleted: Bool = false) {
            store.insert(ChatMessage(id: id, chat: chat, outgoing: false, kind: .text, text: id, sentAt: now - 500, receivedAt: now - 500,
                                     status: .delivered, read: read, replyTo: nil, expiresAt: expiresAt, edited: false, deleted: deleted))
        }
        message("m1", chat: anna)
        message("m2", chat: anna)
        store.setGroupMessageInfo(chat: anna, id: "m2", sender: nil, mentions: [Mention(id: me, start: 0, length: 2)])
        message("m3", chat: anna, read: true)
        message("m4", chat: anna, expiresAt: now - 1)
        message("m5", chat: anna, deleted: true)
        message("m6", chat: anna, expiresAt: now + 60_000)
        message("b1", chat: ben)
        store.setGroupMessageInfo(chat: ben, id: "b1", sender: nil, mentions: [Mention(id: Mention.all, start: 0, length: 5)])
        store.updateChatSettings(ben) { $0.mutedUntil = now + 3_600_000 }
        store.setChatLocked(ben, true)
        let open = Story(id: "s1", author: anna, kind: StoryKind.text, createdAt: now, sentAt: now, expiresAt: now + 120_000)
        var viewed = Story(id: "s2", author: anna, kind: StoryKind.text, createdAt: now, sentAt: now, expiresAt: now + 60_000)
        viewed.viewed = true
        XCTAssertTrue(store.insertStory(open, image: nil))
        XCTAssertTrue(store.insertStory(viewed, image: nil))

        let shown: [ShownNotification] = ["m1", "m2", "m3", "m4", "m5", "m6", "gone"].map { ShownNotification(kind: .message(chat: anna, id: $0)) }
            + [ShownNotification(kind: .message(chat: ben, id: "b1")), ShownNotification(kind: .storyMention(author: anna, story: "s1")),
               ShownNotification(kind: .storyMention(author: anna, story: "s2")), ShownNotification(kind: .storyMention(author: anna, story: "s3")),
               ShownNotification(kind: .missedCall(chat: ben, entry: "c1"))]
        var f = await m.notificationFacts(for: shown, openChat: nil, appActive: true, now: now)
        XCTAssertTrue(f.chatsKnown)
        XCTAssertEqual(f.chats[anna], NotificationFacts.Chat(muted: false, unread: 5, locked: false))
        XCTAssertEqual(f.chats[ben], NotificationFacts.Chat(muted: true, unread: 1, locked: true))
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: anna, id: "m1")], .init())
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: anna, id: "m2")], .init(mentionsMe: true))
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: anna, id: "m3")], .init(read: true))
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: anna, id: "m4")], .init(gone: true))
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: anna, id: "m5")], .init(gone: true))
        XCTAssertNil(f.messages[NotificationFacts.key(chat: anna, id: "gone")])
        XCTAssertEqual(f.messages[NotificationFacts.key(chat: ben, id: "b1")], .init(mentionsMe: true), "@alle")
        XCTAssertEqual(f.settledStories, ["s2", "s3"])
        // Als Nächstes läuft die selbstlöschende Nachricht ab (vor dem Status).
        XCTAssertEqual(f.nextChange, now + 60_000)
        XCTAssertEqual(shown.map { NotificationRules.action($0, facts: f, prefs: NotificationPrefs()) },
                       [.keep, .keep, .remove, .remove, .remove, .keep, .remove, .conceal, .keep, .remove, .remove, .conceal])

        // Blockiert: alles von ihm weg; die Liste kennt ihn nicht mehr.
        var blocked = try XCTUnwrap(store.contact(anna))
        blocked.blocked = true
        store.upsert(blocked)
        f = await m.notificationFacts(for: shown, now: now)
        XCTAssertEqual(f.blocked, [anna])
        XCTAssertNil(f.chats[anna])
        XCTAssertTrue(f.settledStories.contains("s1"), "Status vom Blockierten")
        XCTAssertEqual(NotificationRules.action(shown[0], facts: f, prefs: NotificationPrefs()), .remove)
        // Ohne Benachrichtigungen zu Chats wird die Liste gar nicht erst gelesen.
        let none = await m.notificationFacts(for: [ShownNotification(kind: .feed(kind: 1, about: "p1"))], now: now)
        XCTAssertTrue(none.chats.isEmpty)
        XCTAssertNil(none.nextChange)
    }
}
