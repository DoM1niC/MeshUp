import Foundation
import os
import XCTest
@testable import MeshUpCore

/// Gruppenanrufe und Gruppenfunk Ende-zu-Ende: drei iOS-Clients über einen lokal gestarteten Mesh-Node – Einladen, Klingeln,
/// Annehmen, Ablehnen, nachträglich Beitreten („Gruppenanruf läuft“), Ton von jedem zu jedem (gemischt), Sprechanzeige, Wechsel
/// zu Video ohne Rückfrage, Verlassen, Ende „Alle haben aufgelegt“, Anrufliste mit Gruppe; Gruppenanrufe aus; Funk an alle.
final class GroupCallInteropTests: XCTestCase {

    func testGroupCallInviteJoinLeaveAndCallLog() async throws {
        let (node, ada, bob, cat, group) = try await threeInAGroup()
        defer { node.stop() }
        defer { Task { await ada.stop(); await bob.stop(); await cat.stop() } }

        // Ada ruft die Gruppe an: bei Bob und Cat klingelt „Team“, Ada ruft an.
        let callId = try await ada.callManager.startGroupCall(group)
        try await eventually("klingelt bei Bob und Cat") {
            let b = await bob.callManager.state
            let c = await cat.callManager.state
            return b?.phase == .incoming && c?.phase == .incoming
        }
        let bobRinging = await bob.callManager.state
        let ringing = try XCTUnwrap(bobRinging)
        XCTAssertEqual(ringing.callId, callId)
        XCTAssertEqual(ringing.groupId, group)
        XCTAssertEqual(ringing.name, "Team")
        XCTAssertEqual(ringing.inviter, "Ada")
        XCTAssertEqual(ringing.peerKey, ada.myKey)
        try await eventually("Ada: es klingelt") { await ada.callManager.state?.phase == .ringing }
        // Noch einen anrufen geht nicht.
        do {
            _ = try await ada.callManager.startCall(bob.myKey)
            XCTFail("zweiter Anruf")
        } catch let e as CallStartError {
            XCTAssertEqual(e, .alreadyInCall)
        }

        // Bob nimmt an: Ada ist verbunden, Ton in beide Richtungen.
        await bob.callManager.accept()
        try await eventually("Ada verbunden, Bob drin") {
            let a = await ada.callManager.state
            return a?.phase == .connected && a?.participants.first { $0.key == bob.myKey }?.state == .joined
        }
        try await expectAudio(from: ada, to: bob, "Ada → Bob")
        try await expectAudio(from: bob, to: ada, "Bob → Ada")
        try await eventually("Sprechanzeige bei Bob") {
            try await self.speak(ada)
            var out = [Int16](repeating: 0, count: CallAudioFormat.frame * 3)
            out.withUnsafeMutableBufferPointer { bob.callManager.media.render(into: $0) }
            return bob.callManager.media.speaking().contains(ada.myKey)
        }

        // Cat lehnt ab – sieht danach „Gruppenanruf läuft“ und tritt doch bei.
        await cat.callManager.decline()
        try await eventually("Ada: Cat abgelehnt") {
            await ada.callManager.state?.participants.first { $0.key == cat.myKey }?.state == .declined
        }
        try await eventually("Cat: Anrufansicht zu") { await cat.callManager.state == nil }
        let ongoing = await cat.callManager.ongoingGroupCalls[group]
        XCTAssertEqual(ongoing?.callId, callId)
        XCTAssertTrue(ongoing?.participants.contains(ada.myKey) == true)
        let declinedEntry = await cat.callLog().first { $0.id == callId }
        XCTAssertEqual(declinedEntry?.status, .declined)
        XCTAssertEqual(declinedEntry?.groupId, group)

        let joined = try await cat.callManager.joinGroupCall(group)
        XCTAssertEqual(joined, callId)
        try await eventually("alle drei drin") {
            let a = await ada.callManager.state?.participants.filter { $0.state == .joined }.count
            let b = await bob.callManager.state?.participants.filter { $0.state == .joined }.count
            let c = await cat.callManager.state?.participants.filter { $0.state == .joined }.count
            return a == 2 && b == 2 && c == 2
        }
        let catEntry = await cat.callLog().first { $0.id == callId }
        XCTAssertEqual(catEntry?.status, .completed, "doch noch beigetreten: nicht mehr abgelehnt")
        try await expectAudio(from: cat, to: ada, "Cat → Ada")
        try await expectAudio(from: cat, to: bob, "Cat → Bob")
        try await expectAudio(from: ada, to: cat, "Ada → Cat")
        let members = await ada.callManager.groupCallMembers()
        XCTAssertEqual(Set(members.map(\.key)), [bob.myKey, cat.myKey])

        // Bob schaltet die Kamera ein: ein Gruppen-Videoanruf, bei allen ohne Rückfrage.
        let videoSwitch = await bob.callManager.state?.videoSwitch
        XCTAssertEqual(videoSwitch, .camera)
        let switched = await bob.callManager.requestVideo()
        XCTAssertTrue(switched)
        try await eventually("alle im Videoanruf") {
            let a = await ada.callManager.state?.video
            let c = await cat.callManager.state?.video
            return a == true && c == true
        }
        let bobState = await bob.callManager.state
        XCTAssertEqual(bobState?.cameraOn, true)
        let adaState = await ada.callManager.state
        XCTAssertEqual(adaState?.cameraOn, false, "die eigene Kamera bleibt aus")

        // Cat legt auf, dann Bob: Ada endet mit „Alle haben aufgelegt“.
        await cat.callManager.hangUp()
        try await eventually("Ada: Cat gegangen") {
            await ada.callManager.state?.participants.first { $0.key == cat.myKey }?.state == .left
        }
        await bob.callManager.hangUp()
        try await eventually("Ada: Anruf vorbei") { await ada.callManager.state?.end == .everyoneLeft }

        // Anrufliste mit Gruppe; im Gruppenchat der Eintrag „call-<id>“.
        try await eventually("Ada: Eintrag") { await ada.callLog().first { $0.id == callId } != nil }
        let adaLog = await ada.callLog()
        let entry = try XCTUnwrap(adaLog.first { $0.id == callId })
        XCTAssertTrue(entry.outgoing)
        XCTAssertEqual(entry.status, .completed)
        XCTAssertEqual(entry.groupId, group)
        XCTAssertTrue(entry.video)
        let chatEntry = await ada.messages(chat: group).first { $0.id == "call-" + callId }
        XCTAssertEqual(chatEntry?.text.hasPrefix("call:0:1:"), true)
        let bobEntry = await bob.callLog().first { $0.id == callId }
        XCTAssertEqual(bobEntry?.status, .completed)
        XCTAssertFalse(bobEntry?.outgoing ?? true)
    }

    func testGroupCallsOffNobodyAnsweredAndInviteAgain() async throws {
        let (node, ada, bob, cat, group) = try await threeInAGroup()
        defer { node.stop() }
        defer { Task { await ada.stop(); await bob.stop(); await cat.stop() } }

        // Nur Bob anrufen; Cat lädt Ada nachträglich ein.
        let callId = try await ada.callManager.startGroupCall(group, members: [bob.myKey])
        try await eventually("klingelt bei Bob") { await bob.callManager.state?.phase == .incoming }
        let catState = await cat.callManager.state
        XCTAssertNil(catState, "Cat nicht angerufen")
        await bob.callManager.accept()
        try await eventually("verbunden") { await ada.callManager.state?.phase == .connected }
        try await bob.callManager.inviteToGroupCall([cat.myKey])
        try await eventually("klingelt bei Cat") { await cat.callManager.state?.phase == .incoming }
        let invited = await cat.callManager.state
        XCTAssertEqual(invited?.callId, callId)
        await cat.callManager.decline()
        try await eventually("Bob: Cat abgelehnt") {
            await bob.callManager.state?.participants.first { $0.key == cat.myKey }?.state == .declined
        }
        // Erneut anrufen: es klingelt wieder.
        try await eventually("Cat frei") { await cat.callManager.state == nil }
        try await ada.callManager.inviteToGroupCall([cat.myKey])
        try await eventually("klingelt erneut bei Cat") { await cat.callManager.state?.phase == .incoming }
        await cat.callManager.decline()
        await ada.callManager.hangUp()
        await bob.callManager.hangUp()
        try await eventually("alle frei") {
            let a = await ada.callManager.state
            let b = await bob.callManager.state
            let c = await cat.callManager.state
            return a == nil && b == nil && c == nil
        }

        // Niemand nimmt ab (Bob lehnt ab, Cat auch): „Niemand hat abgenommen“.
        _ = try await ada.callManager.startGroupCall(group)
        try await eventually("klingelt bei beiden") {
            let b = await bob.callManager.state?.phase
            let c = await cat.callManager.state?.phase
            return b == .incoming && c == .incoming
        }
        await bob.callManager.decline()
        await cat.callManager.decline()
        try await eventually("niemand") { await ada.callManager.state?.end == .nobodyAnswered }
        try await eventually("frei") { await ada.callManager.state == nil }

        // Gruppenanrufe aus (Admin Ada): niemand startet einen, auch kein „läuft“.
        await ada.setGroupCalls(group, allowed: false)
        try await eventually("bei Bob aus") { await bob.group(group)?.callsOff == true }
        do {
            _ = try await bob.callManager.startGroupCall(group)
            XCTFail("trotz „aus“ gestartet")
        } catch let e as CallStartError {
            XCTAssertEqual(e, .groupCallsOff)
        }
        let available = await bob.groupCallsAvailable(group)
        XCTAssertFalse(available)
    }

    func testGroupRadioToAllMembers() async throws {
        let (node, ada, bob, cat, group) = try await threeInAGroup()
        defer { node.stop() }
        defer { Task { await ada.stop(); await bob.stop(); await cat.stop() } }
        let audioA = TestRadioAudio(), audioB = TestRadioAudio(), audioC = TestRadioAudio()
        await ada.radio.setAudio(audioA)
        await bob.radio.setAudio(audioB)
        await cat.radio.setAudio(audioC)
        for m in [ada, bob, cat] { await m.setRadioEnabled(true) }
        let available = await ada.radioAvailableIn(group)
        XCTAssertTrue(available)
        await bob.setOpenChat(group)

        let started = await ada.radio.press(group)
        XCTAssertEqual(started, .started)
        let talking = await ada.radio.state(group)
        XCTAssertEqual(talking.listeners, 2, "an beide Mitglieder")
        try await eventually("Bob hört Ada in der Gruppe") {
            let s = await bob.radio.state(group)
            return s.speaker == ada.myKey && s.audible
        }
        let speakerName = await bob.radio.state(group).speakerName
        XCTAssertEqual(speakerName, "Ada")
        try await eventually("Cat: Ada spricht, Chat zu – nicht hörbar") {
            let s = await cat.radio.state(group)
            return s.speaker == ada.myKey && !s.audible
        }
        // Bob drückt im selben Kanal: belegt.
        let busy = await bob.radio.press(group)
        XCTAssertEqual(busy, .busy)

        // 1,2 s Ton, loslassen: Sprachnachricht in der Gruppe – bei Bob still und gehört, bei Cat ungelesen.
        var phase = 0.0
        for _ in 0..<12 {
            for _ in 0..<5 {
                var pcm = [Int16](repeating: 0, count: CallAudioFormat.frame)
                for i in 0..<pcm.count {
                    pcm[i] = Int16(8000 * sin(phase))
                    phase += 2 * .pi * 440 / Double(CallAudioFormat.rate)
                }
                pcm.withUnsafeBufferPointer { ada.radio.media.captured($0) }
            }
            try await Task.sleep(nanoseconds: 100_000_000)
            var out = [Int16](repeating: 0, count: CallAudioFormat.frame * 5)
            out.withUnsafeMutableBufferPointer { bob.radio.media.render(into: $0) }
        }
        await ada.radio.release()
        try await eventually("Funkspruch als Gruppen-Sprachnachricht", timeout: 20) {
            let b = await bob.messages(chat: group).contains { $0.media?.voice?.radio == true }
            let c = await cat.messages(chat: group).contains { $0.media?.voice?.radio == true }
            return b && c
        }
        let bobMessages = await bob.messages(chat: group)
        let atBob = try XCTUnwrap(bobMessages.first { $0.media?.voice?.radio == true })
        XCTAssertTrue(atBob.read, "live gehört: still")
        XCTAssertEqual(atBob.media?.opened, true)
        XCTAssertEqual(atBob.sender, ada.myKey)
        let catMessages = await cat.messages(chat: group)
        let atCat = try XCTUnwrap(catMessages.first { $0.media?.voice?.radio == true })
        XCTAssertFalse(atCat.read)
        XCTAssertNotEqual(atCat.media?.opened, true)
        let sent = await ada.messages(chat: group).first { $0.id == atBob.id }
        XCTAssertEqual(sent?.media?.voice?.radio, true, "dieselbe ID wie in TALK")
    }

    // ---------------------------------------------------------------- Hilfen

    private func client(_ name: String, port: Int64) async throws -> Messenger {
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setProfileName(name)
        await m.start()
        return m
    }

    /// Drei Clients, jeder Kontakt jedes anderen, verbunden; Ada legt die Gruppe „Team“ mit Bob und Cat an.
    private func threeInAGroup() async throws -> (JSPeer, Messenger, Messenger, Messenger, String) {
        let node = try JSPeer.start()
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let ada = try await client("Ada", port: port)
        let bob = try await client("Bob", port: port)
        let cat = try await client("Cat", port: port)
        for (x, y) in [(ada, bob), (ada, cat), (bob, cat)] {
            try await x.addContact(await y.contactCard())
            try await y.addContact(await x.contactCard())
        }
        try await eventually("Tunnel", timeout: 15) {
            for (x, y) in [(ada, bob), (ada, cat), (bob, cat)] {
                let xy = await x.connectionStatus().linked.contains(y.myKey)
                let yx = await y.connectionStatus().linked.contains(x.myKey)
                if !xy || !yx { return false }
            }
            return true
        }
        try await eventually("Namen") {
            let b = await bob.contact(ada.myKey)?.name
            let c = await cat.contact(ada.myKey)?.name
            let a = await ada.contact(cat.myKey)?.name
            return b == "Ada" && c == "Ada" && a == "Cat"
        }
        let group = try await ada.createGroup(name: "Team", members: [bob.myKey, cat.myKey])
        try await eventually("Gruppe bei Bob und Cat", timeout: 15) {
            let b = await bob.group(group)
            let c = await cat.group(group)
            let bm = await bob.groupMembers(group).count
            let cm = await cat.groupMembers(group).count
            return b?.active == true && c?.active == true && bm == 3 && cm == 3
        }
        return (node, ada, bob, cat, group)
    }

    private func speak(_ m: Messenger) async throws {
        var phase = 0.0
        for _ in 0..<3 {
            var pcm = [Int16](repeating: 0, count: CallAudioFormat.frame)
            for i in 0..<pcm.count {
                pcm[i] = Int16(8000 * sin(phase))
                phase += 2 * .pi * 440 / Double(CallAudioFormat.rate)
            }
            pcm.withUnsafeBufferPointer { m.callManager.media.captured($0) }
        }
    }

    /// Spricht 20-ms-Blöcke (Sinus, 440 Hz) bei [from] hinein, bis bei [to] hörbarer Ton herauskommt.
    private func expectAudio(from: Messenger, to: Messenger, _ what: String) async throws {
        var phase = 0.0
        var heard = 0
        try await eventually(what, timeout: 10) {
            var pcm = [Int16](repeating: 0, count: CallAudioFormat.frame)
            for i in 0..<pcm.count {
                pcm[i] = Int16(8000 * sin(phase))
                phase += 2 * .pi * 440 / Double(CallAudioFormat.rate)
            }
            pcm.withUnsafeBufferPointer { from.callManager.media.captured($0) }
            var out = [Int16](repeating: 0, count: CallAudioFormat.frame)
            out.withUnsafeMutableBufferPointer { to.callManager.media.render(into: $0) }
            if (out.map { abs(Int($0)) }.max() ?? 0) > 2000 { heard += 1 }
            return heard >= 5
        }
    }
}

private final class TestRadioAudio: RadioAudioDevice, @unchecked Sendable {
    func startCapture() -> Bool { true }
    func stopCapture() {}
    func startPlayback() {}
    func stopPlayback() {}
    func chirp(start: Bool) {}
    func busyTone() {}
}
