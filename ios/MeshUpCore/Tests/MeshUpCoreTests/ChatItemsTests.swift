import XCTest
@testable import MeshUpCore

/// Aufbau des Verlaufs (ChatItemsTest der App): Tage, Gruppen gleicher Absender, Trenner, Alben, Threads.
final class ChatItemsTests: XCTestCase {
    private var calendar: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Berlin")!
        return c
    }

    /// 2026-10-10 12:00 in Berlin.
    private let noon: Int64 = 1_791_626_400_000
    private let hour: Int64 = 3_600_000
    private var today: Int64 { noon - 12 * hour }

    private func msg(_ id: String, _ time: Int64, sender: String? = "anna", outgoing: Bool = false, kind: MessageKind = .text, thread: String? = nil,
                     album: MessageMedia.Album? = nil, status: MessageStatus = .delivered) -> ChatMessage {
        var m = ChatMessage(id: id, chat: "c", outgoing: outgoing, kind: kind, text: album == nil ? "t\(id)" : "", sentAt: time, receivedAt: time, status: status,
                            read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        m.sender = outgoing ? nil : sender
        m.thread = thread
        if let album {
            m.media = MessageMedia()
            m.media?.album = album
        }
        return m
    }

    private var rows: [ChatMessage] {
        [msg("1", noon - 14 * hour, sender: "ben"), msg("2", noon - 13 * hour, sender: "ben"), msg("3", noon + 2 * hour), msg("4", noon + 2 * hour + 60_000)]
    }

    private func build(_ m: [ChatMessage], unread: Int = 0, first: String? = nil, complete: Bool = true, thread: String? = nil) -> [ChatItem] {
        ChatItems.build(m, names: true, unread: unread, firstUnread: first, complete: complete, thread: thread, calendar: calendar)
    }

    func testDaysAndSenderGroups() throws {
        let items = build(rows)
        XCTAssertEqual(items.map(\.id), ["e2e", "day-\(today - 24 * hour)", "1", "2", "day-\(today)", "3", "4"])
        let r = items.compactMap(\.row)
        // „2“ und „1“ (Ben) liegen eine Stunde auseinander: zwei Gruppen, der Name aber nur einmal.
        XCTAssertEqual([r[0].first, r[0].last, r[0].showSender], [true, true, true])
        XCTAssertEqual([r[1].first, r[1].last, r[1].showSender], [true, true, false])
        // „4“ folgt eine Minute nach „3“ vom selben Absender: eine Gruppe – Name nur oben, Zeit nur unten.
        XCTAssertEqual([r[2].first, r[2].last, r[2].showSender], [true, false, true])
        XCTAssertEqual([r[3].first, r[3].last, r[3].showSender], [false, true, false])
        XCTAssertFalse(build(rows, complete: false).contains(.encryption), "noch nicht alles geladen")
    }

    func testTheUnreadDividerEndsAGroup() {
        let items = build(rows, unread: 1, first: "4")
        XCTAssertEqual(items.suffix(3).map(\.id), ["3", "unread", "4"])
        XCTAssertEqual(items.last?.row?.first, true)
        XCTAssertEqual(items[items.count - 3].row?.last, true)
    }

    func testNoticesAndOwnMessagesEndAGroup() {
        let items = build([msg("a", noon), msg("s", noon + 1, sender: nil, kind: .system), msg("b", noon + 2), msg("o", noon + 3, outgoing: true)]).compactMap(\.row)
        XCTAssertTrue(items.allSatisfy { $0.first && $0.last })
        XCTAssertEqual(items.map(\.showSender), [true, false, true, false])
    }

    func testAlbumIsOneEntry() throws {
        func part(_ i: Int, _ status: MessageStatus) -> ChatMessage {
            msg("p\(i)", noon + Int64(i), outgoing: true, album: .init(id: "a", index: i, count: 3), status: status)
        }
        // Teil 1 kam nach Teil 2 an, dazwischen eine fremde Nachricht: trotzdem ein Album an der ersten Stelle, der Reihe nach.
        let items = build([part(0, .read), part(2, .sent), msg("x", noon + 5), part(1, .delivered)])
        XCTAssertEqual(items.compactMap(\.row?.id), ["p0", "x"])
        let album = try XCTUnwrap(items.compactMap(\.row).first)
        XCTAssertEqual(album.ids, ["p0", "p1", "p2"])
        XCTAssertEqual(album.meta.status, .sent, "schlechtester Status")
        XCTAssertEqual(album.meta.receivedAt, noon + 2)
        XCTAssertEqual(ChatItems.rowId(of: "p2", in: items), "p0")
        XCTAssertNil(ChatItems.rowId(of: "weg", in: items))
        // Ein fehlgeschlagener Teil zählt fürs ganze Album.
        XCTAssertEqual(build([part(0, .read), part(1, .failed)]).compactMap(\.row).first?.meta.status, .failed)
    }

    /// Bilder mit eigener Bildunterschrift stehen einzeln (albumCandidate der App) – sonst ginge ihr Text unter.
    func testAlbumPartsWithCaptionStandAlone() {
        var parts = (0..<4).map { msg("p\($0)", noon + Int64($0), album: .init(id: "a", index: $0, count: 4)) }
        parts[1].text = "Am See"
        parts[2].text = " \n"
        let rows = build(parts).compactMap(\.row)
        XCTAssertEqual(rows.map(\.id), ["p0", "p1"])
        XCTAssertEqual(rows.map(\.ids), [["p0", "p2", "p3"], ["p1"]])
        XCTAssertFalse(ChatItems.albumPart(msg("t", noon)))
    }

    func testThreadViewShowsTheRootOnTopWithTheReplyCount() {
        let all = [msg("root", noon), msg("andere", noon + 1), msg("r1", noon + hour, thread: "root"), msg("r2", noon + 2 * hour, thread: "root")]
        let items = build(all, thread: "root")
        XCTAssertEqual(items.map(\.id), ["day-\(today)", "root", "thread-header", "r1", "r2"])
        XCTAssertEqual(items[2], .threadHeader(2))
        XCTAssertEqual(items[3].row?.first, true)
        XCTAssertEqual(items[3].row?.showSender, true)
        // Haupt-Timeline ohne die Antworten.
        XCTAssertEqual(build(all).compactMap(\.row?.id), ["root", "andere"])
        // Wurzel unbekannt bzw. noch nicht alles geladen, noch ohne Antworten.
        XCTAssertEqual(build(Array(all.dropFirst()), thread: "root").map(\.id), ["thread-root-missing", "thread-header", "day-\(today)", "r1", "r2"])
        XCTAssertEqual(build(Array(all.dropFirst()), complete: false, thread: "root").map(\.id), ["day-\(today)", "r1", "r2"])
        XCTAssertEqual(build([all[0]], thread: "root").map(\.id), ["day-\(today)", "root"])
    }
}

/// Verlauf in Stücken: Position, Suche über den ganzen Chat, Ungelesenes, Löschen ohne Grenze (Chats/Store+History.swift).
final class HistoryWindowTests: XCTestCase {
    private func fill(_ store: Store, _ n: Int, chat: String = "c") {
        for i in 0..<n {
            store.insert(ChatMessage(id: "m\(i)", chat: chat, outgoing: false, kind: .text, text: "Nachricht \(i)", sentAt: Int64(i), receivedAt: Int64(1000 + i / 2),
                                     status: .delivered, read: i < n - 3, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        }
    }

    func testPositionReachesBeyondTheLoadedPart() throws {
        let store = try Store(path: nil)
        fill(store, 700)
        XCTAssertEqual(store.messages(chat: "c", limit: 150).count, 150)
        XCTAssertEqual(store.position(of: "m699", chat: "c"), 0)
        XCTAssertEqual(store.position(of: "m0", chat: "c"), 699)
        // Gleiche Ankunftszeit: Reihenfolge wie im Verlauf – so viele laden, und die Nachricht ist die oberste.
        for id in ["m0", "m1", "m350", "m551"] {
            let p = try XCTUnwrap(store.position(of: id, chat: "c"))
            XCTAssertEqual(store.messages(chat: "c", limit: p + 1).first?.id, id)
        }
        XCTAssertNil(store.position(of: "weg", chat: "c"))
    }

    func testUnreadInMain() throws {
        let store = try Store(path: nil)
        fill(store, 10)
        store.setExtras(chat: "c", id: "m8", poll: nil, link: nil, thread: "m1", forwarded: false)
        let unread = try XCTUnwrap(store.unreadInMain(chat: "c"))
        XCTAssertEqual(unread.count, 2, "Antwort im Thread zählt dort")
        XCTAssertEqual(unread.oldest, "m7")
        _ = store.markRead(chat: "c")
        XCTAssertNil(store.unreadInMain(chat: "c"))
    }

    func testSearchCoversTheWholeChatAndIgnoresCaseAndMarks() throws {
        let store = try Store(path: nil)
        fill(store, 600)
        func add(_ id: String, _ text: String, chat: String = "c", thread: String? = nil) {
            store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: text, sentAt: 1, receivedAt: 1, status: .sent, read: true, replyTo: nil,
                                     expiresAt: 0, edited: false, deleted: false))
            if let thread { store.setExtras(chat: chat, id: id, poll: nil, link: nil, thread: thread, forwarded: false) }
        }
        add("alt", "*Fett* _kursiv_ und ÜBER 100%")
        add("faden", "über den Thread", thread: "m1")
        add("fremd", "über alles", chat: "d")
        XCTAssertEqual(store.searchIds("fett kursiv", chat: "c"), ["alt"], "ohne Markierungen, älter als das Geladene")
        XCTAssertEqual(store.searchIds("über", chat: "c"), ["alt"], "Umlaut groß wie klein")
        XCTAssertEqual(store.searchIds("über", chat: "c", thread: "m1"), ["faden"])
        XCTAssertEqual(store.searchIds("100%", chat: "c"), ["alt"], "Platzhalter wörtlich")
        XCTAssertEqual(store.searchIds("nachricht 59", chat: "c").count, 11)
        XCTAssertEqual(Set(store.search("über").map(\.id)), ["alt", "faden", "fremd"])
        XCTAssertEqual(store.search("über", chat: "d").map(\.id), ["fremd"])
        XCTAssertEqual(store.searchIds("  ", chat: "c"), [])
    }

    func testDeletingANetChatLeavesNothingBehind() throws {
        let store = try Store(path: nil)
        fill(store, 1200, chat: "x:chat")
        store.deleteNetChat("x:chat")
        XCTAssertEqual(store.messages(chat: "x:chat", limit: .max).count, 0)
    }

    /// Wiederverwendete Anweisungen: nach einer neuen Spalte, einem Fehler und mit vielen verschiedenen Texten.
    func testPreparedStatementsStayCorrect() throws {
        let db = try SQLiteDatabase(path: nil)
        try db.execute("CREATE TABLE t(a INTEGER PRIMARY KEY, b TEXT)")
        try db.execute("INSERT INTO t(b) VALUES(?)", [.text("eins")])
        XCTAssertEqual(try db.query("SELECT * FROM t").first?.text("b"), "eins")
        try db.execute("ALTER TABLE t ADD COLUMN c TEXT DEFAULT 'neu'")
        XCTAssertEqual(try db.query("SELECT * FROM t").first?.text("c"), "neu")
        for _ in 0..<2 { XCTAssertThrowsError(try db.execute("INSERT INTO t(a) VALUES(?)", [.int(1)])) }
        try db.execute("INSERT INTO t(b) VALUES(?)", [.text("zwei")])
        for n in 1...450 { XCTAssertEqual(try db.query("SELECT \(n) AS n, b FROM t WHERE b = ?", [.text("zwei")]).first?.int("n"), Int64(n)) }
        XCTAssertNil(try db.query("SELECT a FROM t").first?.value("b"))
        XCTAssertEqual(try db.query("SELECT NULL AS a").first?.value("a"), .null)
    }
}

/// Farben des Chats je Akzentfarbe wie in der App (IosThemeVectorsTest.kt) – höchstens eine Stufe je Kanal daneben (Rundung im Farbraum).
final class ChatPaletteTests: XCTestCase {
    func testColoursMatchTheApp() throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-theme.json")
        let all = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [[String: Any]])
        XCTAssertGreaterThan(all.count, 11)
        for v in all {
            let seed = try argb(v["seed"])
            let p = AccentPalette.of(seed & 0x00FF_FFFF == 0 && seed >> 24 == 0 ? 0 : seed)
            let name = String(seed, radix: 16)
            let tones = [p.a50, p.a100, p.a200, p.a300, p.a400, p.a500, p.a600, p.a700, p.a800, p.a900, p.text]
            for (i, expected) in try XCTUnwrap(v["palette"] as? [String]).enumerated() { near(tones[i], try argb(expected), "\(name) Stufe \(i)") }
            for (key, c) in [("light", ChatColors.light(p)), ("dark", ChatColors.dark(p))] {
                let e = try XCTUnwrap(v[key] as? [String: Any])
                for child in Mirror(reflecting: c).children {
                    let label = try XCTUnwrap(child.label)
                    switch child.value {
                    case let value as UInt32: near(value, try argb(e[label]), "\(name) \(key) \(label)")
                    case let list as [UInt32]:
                        for (i, x) in try XCTUnwrap(e[label] as? [String]).enumerated() { near(list[i], try argb(x), "\(name) \(key) \(label) \(i)") }
                    case let list as [ChatColors.Pair]:
                        for (i, x) in try XCTUnwrap(e[label] as? [String]).enumerated() {
                            near(i % 2 == 0 ? list[i / 2].background : list[i / 2].text, try argb(x), "\(name) \(key) \(label) \(i)")
                        }
                    default: XCTFail("\(label) nicht verglichen")
                    }
                }
            }
        }
    }

    /// Wie String.hashCode() in Kotlin: "anna".hashCode() == 2998944.
    func testPersonColourSlot() {
        XCTAssertEqual(ChatColors.slot("anna", of: 1 << 30), 2_998_944)
        XCTAssertEqual(ChatColors.slot("", of: 8), 0)
        XCTAssertTrue((0..<8).contains(ChatColors.slot(String(repeating: "f", count: 64), of: 8)))
    }

    private func argb(_ v: Any?) throws -> UInt32 { try XCTUnwrap(UInt32(try XCTUnwrap(v as? String), radix: 16)) }

    private func near(_ a: UInt32, _ b: UInt32, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        for shift: UInt32 in [24, 16, 8, 0] {
            let d = abs(Int((a >> shift) & 0xFF) - Int((b >> shift) & 0xFF))
            XCTAssertLessThanOrEqual(d, 1, "\(what): \(String(a, radix: 16)) statt \(String(b, radix: 16))", file: file, line: line)
        }
    }
}
