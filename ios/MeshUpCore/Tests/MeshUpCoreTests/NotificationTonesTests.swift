import XCTest
@testable import MeshUpCore

/// Töne je Art (Notifications/NotificationTones.swift): Auswahl, Speichern in der App Group, Zuordnung der Ereignisse.
final class NotificationTonesTests: XCTestCase {
    private func defaults() throws -> UserDefaults {
        let name = "tones-\(UUID().uuidString)"
        let d = try XCTUnwrap(UserDefaults(suiteName: name))
        addTeardownBlock { UserDefaults(suiteName: name)?.removePersistentDomain(forName: name) }
        return d
    }

    func testDefaultsAreTheSoundsOfIOS() throws {
        let t = NotificationTones(defaults: try defaults())
        for c in ToneCategory.allCases {
            XCTAssertEqual(t.tone(c), NotificationTones.standard)
            XCTAssertNil(t.fileName(c))
        }
        // Anrufe klingeln immer: kein „Kein Ton“.
        XCTAssertFalse(NotificationTones.options(.calls).contains(NotificationTones.silent))
        XCTAssertEqual(NotificationTones.options(.direct).prefix(2), [NotificationTones.standard, NotificationTones.silent])
    }

    func testChoicesAreSavedAndUnknownOnesFallBack() throws {
        let d = try defaults()
        var t = NotificationTones()
        t.set(.direct, "tone-pling")
        t.set(.groups, NotificationTones.silent)
        t.set(.calls, "ring-marimba")
        t.set(.reactions, "ring-marimba")
        t.save(to: d)
        let read = NotificationTones(defaults: d)
        XCTAssertEqual(read, t)
        XCTAssertEqual(read.fileName(.direct), "tone-pling.caf")
        XCTAssertNil(read.fileName(.groups), "Kein Ton")
        XCTAssertEqual(read.tone(.groups), NotificationTones.silent)
        XCTAssertEqual(read.fileName(.calls), "ring-marimba.caf")
        XCTAssertEqual(read.tone(.reactions), NotificationTones.standard, "ein Klingelton ist kein Benachrichtigungston")
        // Ein Ton, den es hier nicht gibt (neuere Version), bzw. „Kein Ton“ für Anrufe: Standard.
        d.set("tone-neu", forKey: "tone.direct")
        d.set(NotificationTones.silent, forKey: "tone.calls")
        let fallback = NotificationTones(defaults: d)
        XCTAssertEqual(fallback.tone(.direct), NotificationTones.standard)
        XCTAssertEqual(fallback.tone(.calls), NotificationTones.standard)
        // Zurück auf Standard: kein Eintrag mehr.
        var back = read
        back.set(.direct, NotificationTones.standard)
        back.save(to: d)
        XCTAssertNil(d.string(forKey: "tone.direct"))
    }

    func testEventsMapToTheirCategory() {
        let reaction = ReactionNotice(chat: "g", messageId: "m", reactor: "r").eventId
        XCTAssertEqual(NotificationTones.category(chat: "g", eventId: reaction, group: true), .reactions)
        XCTAssertEqual(NotificationTones.category(chat: "k", eventId: "m-1", group: false), .direct)
        XCTAssertEqual(NotificationTones.category(chat: "g", eventId: "m-1", group: true), .groups)
        XCTAssertNil(NotificationTones.category(chat: "k", eventId: StoryRules.tagPrefix + "s", group: false))
        let social = SocialNotice(kind: .follow, actor: "a").messageId
        XCTAssertEqual(NotificationTones.category(chat: Messenger.feedEventChat, eventId: social, group: false), .feed)
        let invite = SocialNotice(kind: .invite, actor: "a", inviteId: "i").messageId
        XCTAssertEqual(NotificationTones.category(chat: Messenger.communityEventChat, eventId: invite, group: false), .invites)
        // Netze: eine Art für Einzel- und Gruppenchats (wie der Kanal der App).
        let net = NetIds.prefix + "abcdef"
        XCTAssertEqual(net.isNetChat, true)
        XCTAssertEqual(NotificationTones.category(chat: net, eventId: "m-1", group: true), .networks)
        XCTAssertEqual(NotificationTones.category(chat: net, eventId: "m-1", group: false), .networks)
    }

    /// Jede Art lässt sich abschalten – außer Anrufen; Reaktionen haben ihre eigenen Schalter.
    func testCategoriesSwitchOff() throws {
        let d = try defaults()
        var t = NotificationTones(defaults: d)
        XCTAssertTrue(ToneCategory.allCases.allSatisfy { t.isOn($0) })
        XCTAssertTrue(t.isOn(nil))
        t.setOn(.networks, false)
        t.setOn(.calls, false)
        t.set(.networks, "tone-pling")
        t.save(to: d)
        var read = NotificationTones(defaults: d)
        XCTAssertFalse(read.isOn(.networks))
        XCTAssertTrue(read.isOn(.calls))
        XCTAssertEqual(read.tone(.networks), "tone-pling", "der Ton bleibt gemerkt")
        read.setOn(.networks, true)
        read.save(to: d)
        XCTAssertTrue(NotificationTones(defaults: d).isOn(.networks))
    }
}
