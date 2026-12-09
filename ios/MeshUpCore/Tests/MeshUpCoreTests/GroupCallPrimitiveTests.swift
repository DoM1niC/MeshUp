import Foundation
import os
import XCTest
@testable import MeshUpCore

/// Bausteine der Gruppen- und Netz-Anrufe ohne Netz: Roster (GroupRoster.kt), Wechsel zu Video in Gruppen und im Netz
/// (CallUpgrade), Profile, Anruf-Fähigkeiten eines Netz-Chats, ID und Text eines Anrufs im Netz.
final class GroupCallPrimitiveTests: XCTestCase {
    /// Anrufliste löschen (OwnCalls.deleted, call_deletions): Gelöschtes kommt nicht wieder, „Anrufliste löschen“ gilt bis zum
    /// jüngsten Anruf – später begonnene kommen wie sonst.
    func testDeletedCallsStayDeleted() throws {
        let store = try Store(path: nil)
        func entry(_ id: String, at: Int64, _ status: CallStatus = .missed) -> CallLogEntry {
            CallLogEntry(id: id, peerKey: String(repeating: "a", count: 64), outgoing: false, startedAt: at, durationSec: 0, status: status, video: false)
        }
        store.logCall(entry("a", at: 1000))
        store.logCall(entry("b", at: 2000))
        store.deleteCalls(["a"])
        XCTAssertEqual(store.calls().map(\.id), ["b"])
        // Ein verspätetes Ereignis (auch besser: angenommen) bringt ihn nicht zurück.
        store.logCall(entry("a", at: 1000, .completed))
        XCTAssertNil(store.call("a"))
        XCTAssertTrue(store.callDeleted("a", startedAt: 1000))
        XCTAssertFalse(store.callDeleted("b", startedAt: 2000))

        store.clearCalls()
        XCTAssertTrue(store.calls().isEmpty)
        store.logCall(entry("b", at: 2000, .completed))
        store.logCall(entry("c", at: 1500))
        XCTAssertTrue(store.calls().isEmpty)
        // Nach dem Leeren begonnen: wie sonst.
        store.logCall(entry("d", at: 2001))
        XCTAssertEqual(store.calls().map(\.id), ["d"])
        // Ein zweites Leeren schiebt die Grenze nur nach vorn.
        store.clearCalls()
        store.logCall(entry("e", at: 1800))
        XCTAssertTrue(store.calls().isEmpty)
    }


    func testRosterStatesAndDeadlines() {
        let clock = TestClock()
        var r = GroupRoster(now: { clock.value })
        r.invite("b")
        r.invite("c")
        r.hint("d")
        XCTAssertEqual(r.state("b"), .invited)
        XCTAssertEqual(r.state("d"), .connecting)
        XCTAssertEqual(r.keys, ["b", "c", "d"])
        r.ringing("b")
        r.joined("b")
        XCTAssertEqual(r.audioTargets(), ["b"])
        XCTAssertEqual(r.watched(), ["b", "c", "d"])
        // Hinweise anderer überschreiben nicht, was er selbst gemeldet hat.
        r.hint("b")
        XCTAssertEqual(r.state("b"), .joined)
        // Verspätetes Ablehnen gilt nicht mehr, wenn er drin ist.
        r.rejected("b", busy: false)
        XCTAssertEqual(r.state("b"), .joined)
        r.rejected("c", busy: true)
        XCTAssertEqual(r.state("c"), .busy)
        // Ohne „again“ klingelt es nach dem Ablehnen nicht wieder, mit schon.
        r.invite("c")
        XCTAssertEqual(r.state("c"), .busy)
        r.invite("c", again: true)
        XCTAssertEqual(r.state("c"), .invited)

        // Fristen: klingeln 45 s, bestätigen 20 s, Wiederverbinden 45 s.
        r.linkLost("b")
        XCTAssertEqual(r.state("b"), .reconnecting)
        XCTAssertTrue(r.anyActive())
        XCTAssertFalse(r.anyJoined())
        clock.value += 20_000
        XCTAssertTrue(r.expire(ringMs: 45_000, confirmMs: 20_000, graceMs: 45_000))
        XCTAssertEqual(r.state("d"), .unreachable)
        XCTAssertEqual(r.state("c"), .invited)
        clock.value += 25_000
        XCTAssertTrue(r.expire(ringMs: 45_000, confirmMs: 20_000, graceMs: 45_000))
        XCTAssertEqual(r.state("c"), .noAnswer)
        XCTAssertEqual(r.state("b"), .left)
        XCTAssertFalse(r.anyPending())
        XCTAssertFalse(r.anyActive())
        XCTAssertFalse(r.expire(ringMs: 45_000, confirmMs: 20_000, graceMs: 45_000))
    }

    func testVideoSwitchInGroupsAndNetCalls() {
        var s = CallState(callId: "c", peerKey: "me", name: "Team", outgoing: true, phase: .connected, startedAt: 0)
        s.groupId = "g"
        s.participants = [CallParticipant(key: "b", name: "B", state: .joined, upgrade: true),
                          CallParticipant(key: "c", name: "C", state: .ringing, upgrade: true)]
        XCTAssertEqual(s.videoSwitch, .camera)
        s.participants.append(CallParticipant(key: "d", name: "D", state: .invited, upgrade: true))
        XCTAssertEqual(s.videoSwitch, .camera, "mit mir vier")
        s.participants.append(CallParticipant(key: "f", name: "F", state: .connecting, upgrade: true))
        XCTAssertEqual(s.videoSwitch, .groupTooMany, "mehr als vier")
        s.participants.removeLast(2)
        s.participants.append(CallParticipant(key: "e", name: "E", state: .left))
        s.participants[0].upgrade = false
        XCTAssertEqual(s.videoSwitch, .groupOldPeer)
        s.phase = .ringing
        XCTAssertEqual(s.videoSwitch, .notConnected)

        var n = CallState(callId: "n", peerKey: "x:abc", name: "Anna", outgoing: true, phase: .connected, startedAt: 0)
        n.net = NetCallInfo(bridgeKey: "b", remoteChatId: "!dm", network: "whatsapp", label: "WhatsApp", login: nil, video: false)
        n.peerUpgrade = true
        n.transport = .relay
        XCTAssertEqual(n.videoSwitch, .netNoVideo)
        n.net?.video = true
        XCTAssertEqual(n.videoSwitch, .request)
        n.transport = .bluetooth
        XCTAssertEqual(n.videoSwitch, .bluetooth)
    }

    func testProfilesCapsAndNetCallIds() {
        XCTAssertEqual(VideoProfile.forNetCall(.relay)?.width, 960)
        XCTAssertEqual(VideoProfile.forNetCall(.lan, quality: VideoProfile.high)?.width, 1280)
        XCTAssertEqual(VideoProfile.forNetCall(.relay, quality: VideoProfile.low)?.maxPacket, 16 * 1024)
        XCTAssertNil(VideoProfile.forNetCall(.bluetooth))
        XCTAssertEqual(VideoProfile.forCall(.lan, net: false), VideoProfile.forTransport(.lan))
        XCTAssertEqual(VideoProfile.forGroup([.lan, .relay])?.width, 320)
        XCTAssertNil(VideoProfile.forGroup([.bluetooth]))

        XCTAssertTrue(NetCallCaps.audio(#"{"call":{"audio":true}}"#))
        XCTAssertTrue(NetCallCaps.audio(#"{"call":{"audio":2}}"#))
        XCTAssertFalse(NetCallCaps.audio(#"{"call":{"audio":0}}"#))
        XCTAssertFalse(NetCallCaps.audio(#"{"call":{"audio":false}}"#))
        XCTAssertFalse(NetCallCaps.video(#"{"call":{"audio":true}}"#))
        XCTAssertFalse(NetCallCaps.audio(nil))
        XCTAssertFalse(NetCallCaps.audio("kaputt"))

        // Wie NetIds.call der App: „xc-<bridge8>-“ + sha256(chat \0 anruf), 32 Hex.
        let id = NetIds.call(String(repeating: "ab", count: 32), "!dm:bridge.meshup.invalid", "c1")
        XCTAssertTrue(id.hasPrefix("xc-abababab-"))
        XCTAssertEqual(id.count, 3 + 8 + 1 + 32)
        XCTAssertEqual(NetCallText.parse("netcall:missed:1:1:0:1:0"),
                       NetCallText.Parsed(state: "missed", group: true, video: true, here: false, elsewhere: true, durationSec: 0))
        XCTAssertNil(NetCallText.parse("call:0:0:5"))
    }
}

private final class TestClock: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var t: Int64 = 1_000_000
    var value: Int64 {
        get { lock.withLockUnchecked { t } }
        set { lock.withLockUnchecked { t = newValue } }
    }
}
