import Foundation
import XCTest
@testable import MeshUpCore

/// Lückenfüller (GapRulesTest und GapPeerTest der App): Regeln, und zwei eigene Geräte über einen simulierten Draht – jede
/// Nachricht geht kodiert und wieder dekodiert hinüber.
final class GapSyncTests: XCTestCase {
    private let day = GapRules.dayMs
    private var now: Int64 = 1_800_000_000_000
    private let me = String(repeating: "c", count: 64)
    private let anna = String(repeating: "a", count: 64)
    private let ben = String(repeating: "b", count: 64)
    private let deviceA = String(repeating: "1", count: 64)
    private let deviceB = String(repeating: "2", count: 64)

    private func e(_ id: String, _ chat: String? = nil, sentAt: Int64? = nil, state: Int64 = 0) -> GapEntry {
        GapEntry(id: id, chat: chat ?? anna, sentAt: sentAt ?? now - day, state: state)
    }

    // ---------------------------------------------------------------- Regeln

    func testTheSummaryCountsAndHashesPerChatAndDayRegardlessOfOrder() {
        let window = GapRules.window(now: now, text: false)
        let one = GapRules.summarize([e("1"), e("2"), e("3", ben), e("4", sentAt: now - 3 * day)], window: window)
        let other = GapRules.summarize([e("4", sentAt: now - 3 * day), e("3", ben), e("2"), e("1")], window: window)
        XCTAssertEqual(one.days.count, 3)
        XCTAssertEqual(Set(one.chats), [anna, ben])
        XCTAssertEqual(one.byKey[GapRules.DayKey(chat: anna, day: GapRules.dayOf(now - day))]?.count, 2)
        for (key, d) in one.byKey { XCTAssertEqual(d.hash, other.byKey[key]?.hash) }
        XCTAssertTrue(GapRules.mismatched(one.byKey, other.byKey).isEmpty)
    }

    func testAChangedStateOrAMissingMessageChangesTheDay() {
        let window = GapRules.window(now: now, text: false)
        let mine = GapRules.summarize([e("1"), e("2")], window: window).byKey
        let read = GapRules.summarize([e("1"), e("2", state: 2)], window: window).byKey
        let missing = GapRules.summarize([e("1")], window: window).byKey
        let key = GapRules.DayKey(chat: anna, day: GapRules.dayOf(now - day))
        XCTAssertNotEqual(mine[key]?.hash, read[key]?.hash)
        XCTAssertEqual(GapRules.mismatched(mine, read), [key])
        XCTAssertEqual(GapRules.mismatched(mine, missing), [key])
        let other = GapRules.summarize([e("1"), e("2"), e("9", ben)], window: window).byKey
        XCTAssertEqual(GapRules.mismatched(mine, other), [GapRules.DayKey(chat: ben, day: GapRules.dayOf(now - day))])
        XCTAssertEqual(GapRules.mismatched(other, mine), [GapRules.DayKey(chat: ben, day: GapRules.dayOf(now - day))])
    }

    func testTheDayCountsByTheSendersClock() {
        let sentAt = now - 10 * day + 5_000
        XCTAssertEqual(GapRules.dayOf(sentAt), GapRules.dayOf(sentAt + 1))
        XCTAssertEqual(GapRules.dayOf(sentAt) - 1, GapRules.dayOf(sentAt - day))
        XCTAssertEqual(GapRules.dayOf(-1), -1)
    }

    func testTheWindowIsNinetyDaysFromDayStartAndThirtyOverTheMeshNode() {
        let full = GapRules.window(now: now, text: false)
        let text = GapRules.window(now: now, text: true)
        XCTAssertEqual(full.from % day, 0)
        XCTAssertEqual(text.from % day, 0)
        XCTAssertTrue((GapRules.windowDays * day...(GapRules.windowDays + 1) * day).contains(now - full.from))
        XCTAssertTrue((GapRules.textWindowDays * day...(GapRules.textWindowDays + 1) * day).contains(now - text.from))
        XCTAssertEqual(full.to, now + day)
        XCTAssertEqual(GapRules.summarize([e("old", sentAt: full.from - 1), e("new")], window: full).days.map(\.count), [1])
    }

    func testACappedSummaryKeepsWholeDaysAndMovesItsStart() {
        let window = GapRules.window(now: now, text: false)
        let entries = (1...5).flatMap { d in [e("a\(d)", anna, sentAt: now - Int64(d) * day), e("b\(d)", ben, sentAt: now - Int64(d) * day)] }
        let s = GapRules.summarize(entries, window: window, maxDays: 5)
        XCTAssertEqual(s.days.count, 4)
        XCTAssertEqual(s.from, Int64(GapRules.dayOf(now - 2 * day)) * day)
        XCTAssertTrue(s.days.allSatisfy { $0.day >= GapRules.dayOf(now - 2 * day) })
        XCTAssertEqual(GapRules.summarize(entries, window: window).days.count, 10)
    }

    func testThePlanDeliversWantsComparesAndDeletesNewestFirst() {
        let mine = [e("1", sentAt: now - 3 * day), e("2", sentAt: now - day), e("3", state: 5), e("4")]
        let theirs = [e("3", state: 1), e("4"), e("5", sentAt: now - 2 * day), e("6", sentAt: now - 1), e("7")]
        let plan = GapRules.plan(mine: mine, theirs: theirs, deletedHere: ["7"])
        XCTAssertEqual(plan.deliver, ["2", "1"])
        XCTAssertEqual(plan.want, ["6", "5"])
        XCTAssertEqual(plan.states, ["3"])
        XCTAssertEqual(plan.deleted, ["7"])
        XCTAssertFalse(plan.more)
    }

    func testThePlanIsCappedAndSaysSo() {
        let mine = (1...10).map { e("m\($0)", sentAt: now - Int64($0)) }
        let plan = GapRules.plan(mine: mine, theirs: [], deletedHere: [], maxItems: 4)
        XCTAssertEqual(plan.deliver, ["m1", "m2", "m3", "m4"])
        XCTAssertTrue(plan.more)
        let states = GapRules.plan(mine: mine, theirs: mine.map { GapEntry(id: $0.id, chat: $0.chat, sentAt: $0.sentAt, state: 1) }, deletedHere: [], maxStates: 3)
        XCTAssertEqual(states.states.count, 3)
        XCTAssertTrue(states.more)
        let diffCap = GapRules.entriesIn(mine, keys: [GapRules.DayKey(chat: anna, day: GapRules.dayOf(now))], max: 2)
        XCTAssertEqual(diffCap.entries.map(\.id), ["m1", "m2"])
        XCTAssertTrue(diffCap.capped)
    }

    func testARoundIsDueRightAfterPairingThenEverySixHours() {
        let h: Int64 = 3600_000
        XCTAssertTrue(GapRules.due(now: now, lastFull: 0, lastText: 0, pairedAt: 0, direct: true))
        XCTAssertTrue(GapRules.due(now: now, lastFull: now - h, lastText: 0, pairedAt: now - 10_000, direct: true))
        XCTAssertFalse(GapRules.due(now: now, lastFull: now - h, lastText: 0, pairedAt: now - 2 * h, direct: true))
        XCTAssertTrue(GapRules.due(now: now, lastFull: now - 7 * h, lastText: 0, pairedAt: 0, direct: true))
        XCTAssertTrue(GapRules.due(now: now, lastFull: now + h, lastText: 0, pairedAt: 0, direct: true))
        XCTAssertFalse(GapRules.due(now: now, lastFull: now - 7 * h, lastText: 0, pairedAt: 0, direct: false))
        XCTAssertFalse(GapRules.due(now: now, lastFull: 0, lastText: now - 7 * h, pairedAt: 0, direct: false))
        XCTAssertTrue(GapRules.due(now: now, lastFull: 0, lastText: now - 13 * h, pairedAt: 0, direct: false))
        XCTAssertTrue(GapRules.due(now: now, lastFull: 0, lastText: 0, pairedAt: 0, direct: false))
    }

    func testTheStateOnlyCountsWhatConverges() {
        func s(outgoing: Bool = false, kind: Int = GapRules.Kind.text, deleted: Bool = false, edited: Int64 = 0, read: Bool = false, played: Bool = false,
               viewOnce: Bool = false, viewedAt: Int64 = 0, status: Int = GapRules.Status.delivered) -> Int64 {
            GapRules.state(outgoing: outgoing, kind: kind, deleted: deleted, editedAt: edited, read: read, played: played, viewOnce: viewOnce, viewedAt: viewedAt, status: status)
        }
        XCTAssertNotEqual(s(), s(read: true))
        XCTAssertNotEqual(s(), s(deleted: true))
        XCTAssertNotEqual(s(), s(edited: now))
        XCTAssertNotEqual(s(edited: now), s(edited: now + 1))
        XCTAssertEqual(s(), s(played: true))
        XCTAssertNotEqual(s(kind: GapRules.Kind.voice), s(kind: GapRules.Kind.voice, played: true))
        XCTAssertEqual(s(), s(viewedAt: now))
        XCTAssertNotEqual(s(viewOnce: true), s(viewOnce: true, viewedAt: now))
        XCTAssertEqual(s(outgoing: true, status: GapRules.Status.pending), s(outgoing: true, read: true, status: GapRules.Status.sent))
        XCTAssertEqual(s(outgoing: true, status: GapRules.Status.failed), s(outgoing: true, status: GapRules.Status.sent))
        XCTAssertNotEqual(s(outgoing: true, status: GapRules.Status.sent), s(outgoing: true, status: GapRules.Status.delivered))
        XCTAssertNotEqual(s(outgoing: true, status: GapRules.Status.delivered), s(outgoing: true, status: GapRules.Status.read))
    }

    func testClocksGoInChunksThatTogetherCoverEveryName() {
        let clocks = Dictionary(uniqueKeysWithValues: (1...10).map { ("contact:\($0)", Int64($0)) })
        let chunks = GapRules.clockChunks(clocks, max: 4)
        XCTAssertEqual(chunks.count, 3)
        XCTAssertNil(chunks.first?.after)
        XCTAssertNil(chunks.last?.upTo)
        for item in clocks.keys { XCTAssertEqual(chunks.filter { GapRules.inRange(item, after: $0.after, upTo: $0.upTo) }.count, 1) }
        XCTAssertEqual(chunks.reduce(0) { $0 + $1.clocks.count }, clocks.count)
        var theirs = Dictionary(uniqueKeysWithValues: chunks[1].clocks.map { ($0.item, $0.at) })
        theirs["contact:4"] = nil
        var mine = clocks
        mine["contact:4"] = 99
        let newer = GapRules.newerClocks(mine: mine, theirs: theirs, after: chunks[1].after, upTo: chunks[1].upTo)
        XCTAssertTrue(newer.contains("contact:4"))
        XCTAssertTrue(newer.allSatisfy { GapRules.inRange($0, after: chunks[1].after, upTo: chunks[1].upTo) })
        XCTAssertTrue(GapRules.newerClocks(mine: clocks, theirs: clocks, after: nil, upTo: nil).isEmpty)
    }

    func testTheClockDigestOnlyDependsOnTheContent() {
        let a: [String: Int64] = ["profile": 5, "setting:readReceipts": 7]
        XCTAssertEqual(GapRules.clockDigest(a), GapRules.clockDigest(["setting:readReceipts": 7, "profile": 5]))
        XCTAssertNotEqual(GapRules.clockDigest(a), GapRules.clockDigest(["profile": 6, "setting:readReceipts": 7]))
        XCTAssertEqual(GapRules.clockDigest(a).count, 16)
    }

    func testEventsAreSplitIntoFramesBySize() {
        XCTAssertEqual(GapRules.eventFrames(Array(repeating: Data(count: 300), count: 5), maxBytes: 700).map(\.count), [2, 2, 1])
        XCTAssertEqual(GapRules.eventFrames([Data(count: 2000)], maxBytes: 700).count, 1)
    }

    func testOverTheMeshNodeOnlyTextGoes() {
        XCTAssertTrue(GapRules.textOnly(GapRules.Kind.text))
        XCTAssertTrue(GapRules.textOnly(GapRules.Kind.location))
        XCTAssertTrue(GapRules.textOnly(GapRules.Kind.poll))
        XCTAssertTrue(GapRules.textOnly(GapRules.Kind.contact))
        XCTAssertFalse(GapRules.textOnly(GapRules.Kind.image))
        XCTAssertFalse(GapRules.textOnly(GapRules.Kind.voice))
        XCTAssertFalse(GapRules.textOnly(GapRules.Kind.file))
        XCTAssertTrue(OwnPending.deletedTtlMs >= GapRules.windowDays * day)
        XCTAssertTrue(OwnPending.deletedTtlMs > OwnPending.ttlMs)
    }

    func testOnlyMatchingItemsAreTaken() {
        var item = msg("m1")
        XCTAssertTrue(GapItems.valid(item, myKey: me))
        item.sender = ben
        XCTAssertFalse(GapItems.valid(item, myKey: me), "fremder Absender im Einzelchat")
        item.chat = "0b8a9c1e-1111-4222-8333-944445555666"
        XCTAssertTrue(GapItems.valid(item, myKey: me), "in einer Gruppe schon")
        var call = msg("c1")
        call.kind = GapRules.Kind.call
        XCTAssertFalse(GapItems.valid(call, myKey: me))
        var own = msg("o1", outgoing: true)
        XCTAssertTrue(GapItems.valid(own, myKey: me))
        own.chat = me
        XCTAssertFalse(GapItems.valid(own, myKey: me), "nie ein Chat mit dem eigenen Konto")
        XCTAssertFalse(GapItems.valid(msg("bad id!"), myKey: me))
    }

    // ---------------------------------------------------------------- zwei Geräte

    /// Ein Gerät im Speicher: Nachrichten als GapItems, „für mich gelöscht“, Uhren mit Werten.
    private final class Device: GapStore {
        let owner: GapSyncTests
        var messages = [String: GapItem]()
        var order = [String]()
        var deleted = Set<String>()
        var clockMap = [String: Int64]()
        var values = [String: String]()

        init(_ owner: GapSyncTests) { self.owner = owner }

        func add(_ items: GapItem...) {
            for i in items {
                if messages[i.id] == nil { order.append(i.id) }
                messages[i.id] = i
            }
        }

        func entries(from: Int64, to: Int64) async -> [GapEntry] {
            order.compactMap { messages[$0] }.filter { (from...to).contains($0.sentAt) && ($0.expiresAt == 0 || $0.expiresAt > owner.now) }
                .map { GapEntry(id: $0.id, chat: $0.chat, sentAt: $0.sentAt, state: GapRules.stateOf($0)) }
        }

        func deletedHere(_ ids: [String]) async -> Set<String> { Set(ids.filter { deleted.contains($0) }) }

        func batches(_ ids: [String], full: Bool, text: Bool) async -> [[String]] {
            let ok = ids.filter { id in messages[id].map { !full || !text || $0.deleted || GapRules.textOnly($0.kind) } ?? false }
            return stride(from: 0, to: ok.count, by: 40).map { Array(ok[$0..<min($0 + 40, ok.count)]) }
        }

        func items(_ ids: [String], full: Bool, text: Bool) async -> [GapItem] {
            ids.compactMap { id in
                guard var m = messages[id] else { return nil }
                m.full = full
                if !(full && !text) { m.media = nil }
                return m
            }
        }

        func apply(_ items: [GapItem]) async -> [String] {
            var dropped = [String]()
            for item in items where GapItems.valid(item, myKey: owner.me) {
                if let local = messages[item.id] {
                    messages[item.id] = merge(local, item)
                    continue
                }
                guard item.full else { continue }
                if deleted.contains(item.id) {
                    dropped.append(item.id)
                    continue
                }
                var copy = item
                copy.timestamp = min(item.timestamp, owner.now)
                add(copy)
            }
            return dropped
        }

        private func merge(_ local: GapItem, _ item: GapItem) -> GapItem {
            var m = local
            if item.deleted && !m.deleted {
                m.deleted = true
                m.text = nil
                m.media = nil
            }
            if !m.deleted && !item.deleted && item.editedAt > m.editedAt, let t = item.text {
                m.text = t
                m.editedAt = item.editedAt
            }
            if !m.outgoing && item.read { m.read = true }
            if !m.outgoing && item.played { m.played = true }
            if m.viewOnce && m.viewedAt == 0 && item.viewedAt > 0 { m.viewedAt = item.viewedAt }
            if m.outgoing && GapItems.rank(item.status) > GapItems.rank(m.status) { m.status = item.status }
            return m
        }

        func clocks() async -> [String: Int64] { clockMap }

        func events(_ items: [String]) async -> [Data] { items.map { Data("set\n\($0)\n\(clockMap[$0]!)\n\(values[$0] ?? "")".utf8) } }

        func deleteForMe(_ ids: [String]) async -> Data { Data("delete\n\(ids.joined(separator: ","))".utf8) }

        func applyEvents(_ events: [Data]) async {
            for e in events {
                let parts = String(decoding: e, as: UTF8.self).components(separatedBy: "\n")
                switch parts[0] {
                case "set":
                    let at = Int64(parts[2])!
                    if LogicalClock.wins(at, clockMap[parts[1]]) {
                        clockMap[parts[1]] = at
                        values[parts[1]] = parts[3]
                    }
                case "delete":
                    for id in parts[1].components(separatedBy: ",") {
                        messages[id] = nil
                        order.removeAll { $0 == id }
                        deleted.insert(id)
                    }
                default: break
                }
            }
        }
    }

    private final class Queue: GapLink {
        let wire: Wire
        var builds = [() async -> GapMessage?]()
        init(_ wire: Wire) { self.wire = wire }
        var direct: Bool { wire.direct }
        func send(_ build: @escaping () async -> GapMessage?) async -> Bool {
            builds.append(build)
            return true
        }
    }

    /// Draht zwischen zwei Geräten: Was eins sendet, liegt beim anderen, bis [pump] es zustellt.
    private final class Wire {
        var direct = true
        var sentToA = [GapMessage]()
        var sentToB = [GapMessage]()
        var a: Device!
        var b: Device!
        var toA: Queue!
        var toB: Queue!
        var peerA: GapPeer!
        var peerB: GapPeer!

        init(_ t: GapSyncTests) {
            a = Device(t)
            b = Device(t)
            toA = Queue(self)
            toB = Queue(self)
            peerA = GapPeer(peer: t.deviceB, self: t.deviceA, store: a, link: toB, clock: { [unowned t] in t.now })
            peerB = GapPeer(peer: t.deviceA, self: t.deviceB, store: b, link: toA, clock: { [unowned t] in t.now })
        }

        func pump() async {
            var guardCount = 0
            while !toA.builds.isEmpty || !toB.builds.isEmpty {
                guardCount += 1
                precondition(guardCount < 10_000, "Endlosschleife")
                if !toB.builds.isEmpty, let m = await wire(toB.builds.removeFirst()) {
                    sentToB.append(m)
                    await peerB.receive(m)
                }
                if !toA.builds.isEmpty, let m = await wire(toA.builds.removeFirst()) {
                    sentToA.append(m)
                    await peerA.receive(m)
                }
            }
        }

        private func wire(_ build: () async -> GapMessage?) async -> GapMessage? {
            guard let message = await build(), let bytes = GapProtocol.encodeFitting(message) else { return nil }
            return GapProtocol.decode(bytes)
        }

        func round(fromA: Bool = true, text: Bool = false) async {
            if fromA { await peerA.start(text: text) } else { await peerB.start(text: text) }
            await pump()
        }
    }

    private func msg(_ id: String, _ chat: String? = nil, sentAt: Int64? = nil, outgoing: Bool = false, kind: Int = GapRules.Kind.text,
                     text: String?? = .none, read: Bool = true) -> GapItem {
        let chat = chat ?? anna
        let sentAt = sentAt ?? now - day
        var i = GapItem(id: id, chat: chat, sender: outgoing ? me : chat, outgoing: outgoing, kind: kind, timestamp: sentAt + 1_000, sentAt: sentAt)
        i.text = text ?? "Text \(id)"
        i.read = read
        i.status = outgoing ? GapRules.Status.sent : GapRules.Status.delivered
        i.media = kind == GapRules.Kind.image ? Data((0..<50_000).map { UInt8(truncatingIfNeeded: $0) }) : nil
        return i
    }

    private func with(_ item: GapItem, _ f: (inout GapItem) -> Void) -> GapItem {
        var i = item
        f(&i)
        return i
    }

    func testMissingMessagesComeBothWaysAndASecondRoundChangesNothing() async {
        let w = Wire(self)
        let old = msg("old", sentAt: now - 40 * day)
        w.a.add(msg("1"), msg("2", outgoing: true), msg("3", ben, sentAt: now - 3 * day), old, msg("photo", kind: GapRules.Kind.image, text: .some(nil)))
        w.b.add(msg("1"), msg("6", ben, sentAt: now - 2 * day, read: false))
        await w.round()
        XCTAssertEqual(Set(w.a.messages.keys), ["1", "2", "3", "old", "photo", "6"])
        XCTAssertEqual(Set(w.a.messages.keys), Set(w.b.messages.keys))
        XCTAssertEqual(w.b.messages["old"]?.timestamp, old.timestamp)
        XCTAssertEqual(w.a.messages["6"]?.read, false)
        XCTAssertEqual(w.b.messages["photo"]?.media?.count, 50_000)
        XCTAssertGreaterThan(w.peerA.stats.delivered, 0)
        XCTAssertEqual(w.peerA.stats.wanted, 1)
        XCTAssertFalse(w.peerA.more)

        now += GapRules.minAnswerMs
        w.sentToA = []
        w.sentToB = []
        let before = w.b.messages
        await w.round(fromA: false)
        XCTAssertEqual(w.b.messages, before)
        XCTAssertEqual(w.peerB.stats, GapPeer.Stats())
        XCTAssertEqual(w.sentToB.last { $0.t == GapProtocol.diff }?.days ?? [], [])
        XCTAssertFalse(w.sentToA.contains { $0.t == GapProtocol.items })
    }

    func testStatesConvergeOnlyForward() async {
        let w = Wire(self)
        w.a.add(with(msg("r", read: true)) { $0.text = "neu"; $0.editedAt = self.now - 100 }, msg("d"),
                with(msg("own", outgoing: true)) { $0.status = GapRules.Status.delivered },
                with(msg("v", kind: GapRules.Kind.voice, text: .some(nil))) { $0.played = true })
        w.b.add(with(msg("r", read: false)) { $0.text = "alt"; $0.editedAt = self.now - 500 }, with(msg("d")) { $0.deleted = true; $0.text = nil },
                with(msg("own", outgoing: true)) { $0.status = GapRules.Status.read }, msg("v", kind: GapRules.Kind.voice, text: .some(nil)))
        await w.round()
        for d in [w.a!, w.b!] {
            XCTAssertEqual(d.messages["r"]?.read, true)
            XCTAssertEqual(d.messages["r"]?.text, "neu")
            XCTAssertEqual(d.messages["d"]?.deleted, true)
            XCTAssertNil(d.messages["d"]?.text)
            XCTAssertEqual(d.messages["own"]?.status, GapRules.Status.read)
            XCTAssertEqual(d.messages["v"]?.played, true)
        }
        now += GapRules.minAnswerMs
        await w.round(fromA: false)
        XCTAssertEqual(w.peerB.stats, GapPeer.Stats())
    }

    func testDeletedForMeStaysDeletedAndTheOtherDeviceDeletesItToo() async {
        let w = Wire(self)
        w.a.add(msg("abc"), msg("keep"))
        w.b.add(msg("keep"))
        w.b.deleted.insert("abc")
        await w.round()
        XCTAssertNil(w.b.messages["abc"])
        XCTAssertNil(w.a.messages["abc"])
        XCTAssertTrue(w.a.deleted.contains("abc"))
        XCTAssertEqual(w.peerB.stats.dropped, 1)

        let v = Wire(self)
        v.a.add(msg("xyz"))
        v.b.deleted.insert("xyz")
        await v.round(fromA: false)
        XCTAssertNil(v.a.messages["xyz"])
        XCTAssertNil(v.b.messages["xyz"])
        XCTAssertEqual(v.peerB.stats.wanted, 0)
    }

    func testOverTheMeshNodeOnlyTextComes() async {
        let w = Wire(self)
        w.direct = false
        w.a.add(msg("t"), msg("p", kind: GapRules.Kind.image, text: .some(nil)), msg("v", kind: GapRules.Kind.voice, text: .some(nil)))
        await w.round(text: true)
        XCTAssertEqual(Set(w.b.messages.keys), ["t"])
        let summary = w.sentToB.first { $0.t == GapProtocol.summary }
        XCTAssertEqual(summary?.text, true)
        XCTAssertLessThanOrEqual(now - (summary?.from ?? 0), (GapRules.textWindowDays + 1) * day)
        now += GapRules.minAnswerMs
        w.direct = true
        await w.round()
        XCTAssertEqual(Set(w.b.messages.keys), ["t", "p", "v"])
    }

    func testARoundIsCappedAndTheNextOneBringsTheRest() async {
        let w = Wire(self)
        let many = (1...(GapRules.maxItems + 200)).map { msg("m\($0)", sentAt: now - day - Int64($0) * 1_000) }
        for m in many { w.a.add(m) }
        await w.round()
        XCTAssertEqual(w.b.messages.count, GapRules.maxItems)
        XCTAssertTrue(w.peerA.more)
        XCTAssertNotNil(w.b.messages["m1"])
        now += GapRules.minAnswerMs
        await w.round()
        XCTAssertEqual(w.b.messages.count, many.count)
        XCTAssertFalse(w.peerA.more)
    }

    func testClocksAreComparedInChunksAndTheNewerValueWinsBothWays() async {
        let w = Wire(self)
        for i in 0..<(GapRules.maxClocks * 2 + 10) {
            for d in [w.a!, w.b!] {
                d.clockMap["chat:\(i):muted"] = 100 + Int64(i)
                d.values["chat:\(i):muted"] = "1"
            }
        }
        w.a.clockMap["contact:x:alias"] = 10
        w.a.values["contact:x:alias"] = "Anna"
        w.b.clockMap["contact:x:alias"] = 8
        w.b.values["contact:x:alias"] = "Anni"
        w.a.clockMap["setting:readReceipts"] = 5
        w.a.values["setting:readReceipts"] = "1"
        w.b.clockMap["setting:readReceipts"] = 9
        w.b.values["setting:readReceipts"] = "0"
        w.b.clockMap["profile"] = 3
        w.b.values["profile"] = "Ich"
        w.a.clockMap["chat:zzz:pinned"] = 7
        w.a.values["chat:zzz:pinned"] = "1"
        await w.round()
        for d in [w.a!, w.b!] {
            XCTAssertEqual(d.values["contact:x:alias"], "Anna")
            XCTAssertEqual(d.clockMap["contact:x:alias"], 10)
            XCTAssertEqual(d.values["setting:readReceipts"], "0")
            XCTAssertEqual(d.values["profile"], "Ich")
            XCTAssertEqual(d.values["chat:zzz:pinned"], "1")
        }
        XCTAssertEqual(w.a.clockMap, w.b.clockMap)
        XCTAssertGreaterThanOrEqual(w.sentToA.filter { $0.t == GapProtocol.clocks }.count, 3)
        now += GapRules.minAnswerMs
        w.sentToA = []
        await w.round()
        XCTAssertFalse(w.sentToA.contains { $0.t == GapProtocol.clocks })
    }

    func testWhenBothStartAtOnceOnlyOneRoundRuns() async {
        let w = Wire(self)
        w.a.add(msg("1"))
        w.b.add(msg("2"))
        await w.peerA.start(text: false)
        await w.peerB.start(text: false)
        await w.pump()
        XCTAssertEqual(Set(w.a.messages.keys), ["1", "2"])
        XCTAssertEqual(Set(w.b.messages.keys), ["1", "2"])
        XCTAssertEqual(w.sentToA.filter { $0.t == GapProtocol.diff }.count, 1)
        XCTAssertFalse(w.sentToB.contains { $0.t == GapProtocol.diff })
        XCTAssertFalse(w.peerA.waiting)
        XCTAssertFalse(w.peerB.waiting)
    }

    func testASummaryRightAfterTheLastOneIsAnsweredBusy() async {
        let w = Wire(self)
        w.a.add(msg("1"))
        await w.round()
        await w.round()
        XCTAssertEqual(w.sentToA.last?.t, GapProtocol.busy)
        XCTAssertFalse(w.peerA.waiting)
    }

    func testAnUnansweredRoundExpiresAndNoLongerBlocksEitherDevice() async {
        let w = Wire(self)
        w.a.add(msg("1"))
        w.b.add(msg("2"))
        await w.peerA.start(text: false)
        w.toB.builds = []
        XCTAssertTrue(w.peerA.waiting)
        await w.round(fromA: false)
        XCTAssertFalse(w.sentToB.contains { $0.t == GapProtocol.diff })
        now += GapRules.roundTimeoutMs
        XCTAssertFalse(w.peerA.waiting)
        XCTAssertFalse(w.peerB.waiting)
        await w.round(fromA: false)
        XCTAssertEqual(w.sentToB.filter { $0.t == GapProtocol.diff }.count, 1)
        XCTAssertEqual(Set(w.a.messages.keys), ["1", "2"])
        XCTAssertEqual(Set(w.b.messages.keys), ["1", "2"])
    }

    func testExpiredMessagesAreNotCompared() async {
        let w = Wire(self)
        w.a.add(with(msg("gone")) { $0.expiresAt = self.now - 1 }, with(msg("stays")) { $0.expiresAt = self.now + self.day })
        await w.round()
        XCTAssertEqual(Set(w.b.messages.keys), ["stays"])
    }

    func testATooLargeItemsFrameIsHalvedUntilItFits() {
        var m = GapMessage(t: GapProtocol.items, round: 1)
        m.items = (0..<8).map { i in with(msg("big\(i)", kind: GapRules.Kind.image, text: .some(nil))) { $0.media = Data(count: 300_000) } }
        let bytes = GapProtocol.encodeFitting(m)
        XCTAssertNotNil(bytes)
        XCTAssertLessThanOrEqual(bytes!.count, GapProtocol.maxFrameBytes)
        XCTAssertEqual(GapProtocol.decode(bytes!)?.items?.count, 2)
    }
}
