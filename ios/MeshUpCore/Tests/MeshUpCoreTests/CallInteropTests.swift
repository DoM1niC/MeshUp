import Foundation
import os
import XCTest
@testable import MeshUpCore

/// Anrufe Ende-zu-Ende: zwei iOS-Clients über einen lokal gestarteten Mesh-Node (Tunnel, SecureLink) – Klingeln, Annehmen,
/// Ton in beide Richtungen, Wechsel zu Video samt Bild, Auflegen, Anrufliste und Systemnachricht im Chat; dazu Ablehnen.
final class CallInteropTests: XCTestCase {

    func testVoiceCallUpgradeToVideoAndCallLogBetweenTwoSwiftClients() async throws {
        let (node, a, b) = try await twoClients()
        defer { node.stop() }
        defer { Task { await a.stop(); await b.stop() } }
        let seenA = StateLog()
        let seenB = StateLog()
        await a.callManager.setObserver { s in seenA.add(s) }
        await b.callManager.setObserver { s in seenB.add(s) }

        // Anrufen, klingeln, annehmen.
        let callId = try await a.callManager.startCall(b.myKey)
        try await eventually("klingelt bei Bob") { await b.callManager.state?.phase == .incoming }
        try await eventually("Ada hört Freizeichen") { await a.callManager.state?.phase == .ringing }
        let incoming = await b.callManager.state
        XCTAssertEqual(incoming?.callId, callId)
        XCTAssertEqual(incoming?.peerKey, a.myKey)
        XCTAssertEqual(incoming?.name, "Ada")
        XCTAssertEqual(incoming?.peerUpgrade, true)
        await b.callManager.accept()
        try await eventually("verbunden") {
            let pa = await a.callManager.state?.phase
            let pb = await b.callManager.state?.phase
            return pa == .connected && pb == .connected
        }
        XCTAssertTrue(seenA.phases.starts(with: [.calling, .ringing]), "\(seenA.phases)")
        XCTAssertTrue(seenB.phases.starts(with: [.incoming, .connected]), "\(seenB.phases)")

        // Ton in beide Richtungen: Sinus hinein, beim anderen kommt hörbarer Ton heraus.
        try await expectAudio(from: a, to: b, "Ada → Bob")
        try await expectAudio(from: b, to: a, "Bob → Ada")

        // Stumm: nichts geht mehr hinaus.
        await a.callManager.setMuted(true)
        let mutedState = await a.callManager.state
        XCTAssertEqual(mutedState?.muted, true)
        XCTAssertTrue(a.callManager.media.muted)
        await a.callManager.setMuted(false)

        // Wechsel zu Video: Ada fragt, Bob nimmt an – beide sind danach im Videoanruf.
        let asked = await a.callManager.requestVideo()
        XCTAssertTrue(asked)
        try await eventually("Anfrage bei Bob") { await b.callManager.state?.videoRequest == .received }
        await b.callManager.answerVideoRequest(accept: true)
        try await eventually("beide im Videoanruf") {
            let va = await a.callManager.state?.video
            let vb = await b.callManager.state?.video
            return va == true && vb == true
        }
        let afterUpgrade = await a.callManager.state
        XCTAssertEqual(afterUpgrade?.cameraOn, true)
        XCTAssertNil(afterUpgrade?.videoRequest)

        // Bild: Ada schickt ein Schlüsselbild (größer als ein Paket über den Node), Bob setzt es zusammen.
        let frames = FrameLog()
        b.callManager.media.setVideoSink { _, f in frames.add(f) }
        await a.callManager.setUiVisible(true)
        await b.callManager.setUiVisible(true)
        try await eventually("Bob sieht Adas Kamera") { await b.callManager.state?.remoteCameraOn == true }
        let tick = a.callManager.media.videoTick()
        XCTAssertNotNil(tick.profile)
        XCTAssertEqual(tick.profile?.maxPacket, 16 * 1024, "über den Node: Internet-Profil")
        let picture = Data((0..<40_000).map { UInt8(truncatingIfNeeded: $0 &* 7) })
        let config = Data([0, 0, 0, 1, 0x67, 0x42, 0, 0x1e, 0, 0, 0, 1, 0x68, 0xce])
        try await eventually("Bild bei Bob", timeout: 15) {
            if frames.frames.isEmpty {
                _ = a.callManager.media.sendVideo(data: picture, config: config, keyframe: true, rotation: 90, width: 640, height: 480)
            }
            return !frames.frames.isEmpty
        }
        let got = try XCTUnwrap(frames.frames.first)
        XCTAssertTrue(got.keyframe)
        XCTAssertEqual(got.data, picture)
        XCTAssertEqual(got.config, config)
        XCTAssertEqual([got.width, got.height, got.rotation], [640, 480, 90])

        // Kamera aus: Bob erfährt es (VIDEO_OFF).
        await a.callManager.setCameraOn(false)
        try await eventually("Adas Kamera aus") { await b.callManager.state?.remoteCameraOn == false }

        // Auflegen: beide beendet, in der Anrufliste und als Systemnachricht im Chat.
        try await Task.sleep(nanoseconds: 1_100_000_000)
        await a.callManager.hangUp()
        try await eventually("Bob: beendet") { await b.callManager.state?.end == .ended }
        try await eventually("beide ohne Anruf") {
            let sa = await a.callManager.state
            let sb = await b.callManager.state
            return sa == nil && sb == nil
        }
        // Die Anrufliste schreibt der Kern erst nach dem Zustandswechsel.
        try await eventually("beide in der Anrufliste") {
            let la = await a.callLog()
            let lb = await b.callLog()
            return la.contains { $0.id == callId } && lb.contains { $0.id == callId }
        }
        let logA = await a.callLog()
        let logB = await b.callLog()
        XCTAssertEqual(logA.map(\.id), [callId])
        XCTAssertEqual(logB.map(\.id), [callId])
        XCTAssertEqual(logA.first?.status, .completed)
        XCTAssertEqual(logB.first?.status, .completed)
        XCTAssertEqual(logA.first?.outgoing, true)
        XCTAssertEqual(logB.first?.outgoing, false)
        XCTAssertEqual(logA.first?.video, true, "nach dem Wechsel zählt der Anruf als Videoanruf")
        XCTAssertGreaterThanOrEqual(logA.first?.durationSec ?? 0, 1)
        let messageA = await a.messages(chat: b.myKey).first { $0.id == "call-\(callId)" }
        let messageB = await b.messages(chat: a.myKey).first { $0.id == "call-\(callId)" }
        XCTAssertEqual(messageA?.kind, .system)
        XCTAssertEqual(messageA.flatMap { CallLogEntry.parse(chatText: $0.text) }?.status, .completed)
        XCTAssertEqual(messageB.flatMap { CallLogEntry.parse(chatText: $0.text) }?.video, true)
        XCTAssertEqual(seenB.ends.last, .ended)
    }

    func testDeclineBusyAndMissedBetweenTwoSwiftClients() async throws {
        let (node, a, b) = try await twoClients()
        defer { node.stop() }
        defer { Task { await a.stop(); await b.stop() } }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let events = EventsLog()
        await b.callManager.setEvents { e in events.add(e) }

        // Abgelehnt.
        let first = try await a.callManager.startCall(b.myKey)
        try await eventually("klingelt bei Bob") { await b.callManager.state?.phase == .incoming }
        await b.callManager.decline()
        try await eventually("Ada: abgelehnt") { await a.callManager.state?.end == .declined }
        try await eventually("beide ohne Anruf") {
            let sa = await a.callManager.state
            let sb = await b.callManager.state
            return sa == nil && sb == nil
        }
        try await eventually("beide: abgelehnt in der Liste") {
            let ib = await b.callLog().contains { $0.id == first }
            let ia = await a.callLog().contains { $0.id == first }
            return ib && ia
        }
        let declinedB = await b.callLog().first { $0.id == first }
        XCTAssertEqual(declinedB?.status, .declined)
        let declinedA = await a.callLog().first { $0.id == first }
        XCTAssertEqual(declinedA?.status, .declined)

        // Ada legt auf, bevor Bob annimmt: bei Bob verpasst (samt Ereignis für die Benachrichtigung), bei Ada „keine Antwort“.
        let second = try await a.callManager.startCall(b.myKey, video: true)
        try await eventually("klingelt wieder") { await b.callManager.state?.phase == .incoming }
        let videoOffer = await b.callManager.state?.video
        XCTAssertEqual(videoOffer, true)
        await a.callManager.hangUp()
        try await eventually("Bob: verpasst") { await b.callLog().first { $0.id == second }?.status == .missed }
        let missedA = await a.callLog().first { $0.id == second }
        XCTAssertEqual(missedA?.status, .missed)
        XCTAssertEqual(missedA?.outgoing, true)
        XCTAssertTrue(events.missed.contains(second))
        XCTAssertEqual(b.store.unseenMissedCalls(), 1)
        b.store.markCallsSeen()
        XCTAssertEqual(b.store.unseenMissedCalls(), 0)

        // Besetzt: Bob spricht mit Ada, Cleo ruft an – sie hört „besetzt“, bei Bob ist es ein verpasster Anruf.
        try await eventually("beide frei") {
            let sa = await a.callManager.state
            let sb = await b.callManager.state
            return sa == nil && sb == nil
        }
        let c = try await client("Cleo", port: port)
        defer { Task { await c.stop() } }
        try await c.addContact(await b.contactCard())
        try await b.addContact(await c.contactCard())
        try await eventually("Tunnel zu Cleo") { await c.connectionStatus().linked.contains(b.myKey) }
        let third = try await a.callManager.startCall(b.myKey)
        try await eventually("klingelt ein drittes Mal") { await b.callManager.state?.phase == .incoming }
        await b.callManager.accept()
        try await eventually("verbunden") { await a.callManager.state?.phase == .connected }
        let again = try? await b.callManager.startCall(c.myKey)
        XCTAssertNil(again, "im Gespräch kein zweiter Anruf")
        let cleoCall = try await c.callManager.startCall(b.myKey)
        try await eventually("Cleo: besetzt") { await c.callManager.state?.end == .busy }
        try await eventually("Bob: Cleo verpasst") { await b.callLog().first { $0.id == cleoCall }?.status == .missed }
        let stillTalking = await b.callManager.state?.callId
        XCTAssertEqual(stillTalking, third)
        await b.callManager.hangUp()
        try await eventually("Ada: beendet") { await a.callManager.state?.end == .ended }
        // Die Anrufliste schreibt der Kern nach dem Ende – darauf warten statt sofort zu lesen.
        try await eventually("Ada: Anruf in der Liste") { await a.callLog().first { $0.id == third }?.status == .completed }
        try await eventually("Cleo: abgewiesen in der Liste") { await c.callLog().first { $0.id == cleoCall }?.status == .declined }
    }

    /// Abriss mitten im Gespräch: beide merken es („Verbindung wird wiederhergestellt“), der Node baut einen neuen Tunnel,
    /// das Gespräch läuft mit RESUME weiter – Ton fließt wieder.
    func testCallSurvivesLinkLossBetweenTwoSwiftClients() async throws {
        let (node, a, b) = try await twoClients()
        defer { node.stop() }
        defer { Task { await a.stop(); await b.stop() } }
        let callId = try await a.callManager.startCall(b.myKey)
        try await eventually("klingelt bei Bob") { await b.callManager.state?.phase == .incoming }
        await b.callManager.accept()
        try await eventually("verbunden") { await a.callManager.state?.phase == .connected }
        try await expectAudio(from: a, to: b, "Ton vorher")
        // Die alte Verbindung festhalten, damit die neue nicht an derselben Adresse liegen kann.
        let before = await a.engine.bestLink(to: b.myKey)?.link
        XCTAssertNotNil(before)

        await a.engine.disconnect(b.myKey)
        // Je nachdem, wie schnell der neue Tunnel steht, sieht Ada kurz „Verbindung wird wiederhergestellt“ oder gar nichts.
        try await eventually("wieder verbunden", timeout: 20) {
            let pa = await a.callManager.state?.phase
            let pb = await b.callManager.state?.phase
            let now = await a.engine.bestLink(to: b.myKey)?.link
            return pa == .connected && pb == .connected && now != nil && now !== before
        }
        try await expectAudio(from: a, to: b, "Ton danach")
        try await expectAudio(from: b, to: a, "Ton zurück")
        let same = await b.callManager.state?.callId
        XCTAssertEqual(same, callId)
        await b.callManager.hangUp()
        try await eventually("Ada: beendet") { await a.callManager.state?.end == .ended }
        try await eventually("Ada: in der Anrufliste") { await a.callLog().contains { $0.id == callId } }
        let entry = await a.callLog().first { $0.id == callId }
        XCTAssertEqual(entry?.status, .completed)
    }

    /// VoIP: Das iPhone nennt dem Node (mit APNs, Apple durch einen lokalen Server ersetzt) sein VoIP-Token. Ist es weg und
    /// ruft jemand an, fragt der Anrufer alle 5 s einen Tunnel an – der Node erkennt den Anruf und schickt einen VoIP-Push
    /// (relay/src/callwake.js). Kommt das iPhone daraufhin, klingelt es.
    func testVoipPushWakesAbsentIphoneForCall() async throws {
        let node = try JSPeer.start(environment: ["MESHUP_FAKE_APNS": "1"])
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let phoneKeys = KeyPair.generate()
        let phoneSecret = Crypto.randomBytes(32)
        let phone = try Messenger(identity: phoneKeys, mailboxSecret: phoneSecret, configuration: config)
        await phone.setProfileName("iPhone")
        await phone.start()
        let voip = Data(repeating: 0xcd, count: 32)
        await phone.setVoipToken(voip)
        let ada = try await client("Ada", port: port)
        defer { Task { await ada.stop() } }
        try await ada.addContact(await phone.contactCard())
        try await phone.addContact(await ada.contactCard())
        try await eventually("Tunnel") { await ada.connectionStatus().linked.contains(phone.myKey) }
        try await eventually("Postfach mit VoIP-Token") { await !phone.ownMailboxes().isEmpty }

        // Das iPhone ist weg (iOS hat die App beendet); Ada ruft an.
        await phone.stop()
        try await eventually("weg") { await !ada.connectionStatus().linked.contains(phone.myKey) }
        _ = try await ada.callManager.startCall(phone.myKey)
        try await eventually("VoIP-Push bei Apple", timeout: 15) {
            let r = try await node.command(["cmd": "appleRequests"])
            return (r["requests"] as? [[String: Any]])?.contains {
                $0["path"] as? String == "/3/device/\(voip.hex)" && $0["topic"] as? String == "eu.threedns.meshup.ios.voip"
            } == true
        }
        // Geweckt: Die App startet, verbindet sich – Adas Anruf klingelt.
        let woken = try Messenger(identity: phoneKeys, mailboxSecret: phoneSecret, configuration: config)
        defer { Task { await woken.stop() } }
        try await woken.addContact(await ada.contactCard())
        await woken.start()
        try await eventually("klingelt", timeout: 15) { await woken.callManager.state?.phase == .incoming }
        let caller = await woken.callManager.state?.peerKey
        XCTAssertEqual(caller, ada.myKey)
        await woken.callManager.accept()
        try await eventually("verbunden") { await ada.callManager.state?.phase == .connected }
        await ada.callManager.hangUp()
    }

    // ---------------------------------------------------------------- Hilfen

    /// Funkgerät: Ada hält gedrückt und spricht, Bob (Chat offen) hört live mit; gleichzeitig drücken ergibt „belegt“; nach dem
    /// Loslassen kommt die Aufnahme als Funk-Sprachnachricht mit der ID aus TALK – bei Bob still und als gehört. Zu kurz
    /// gedrückt: nichts.
    func testRadioPushToTalkBetweenTwoSwiftClients() async throws {
        let (node, a, b) = try await twoClients()
        defer { node.stop() }
        defer { Task { await a.stop(); await b.stop() } }
        let audioA = FakeRadioAudio()
        let audioB = FakeRadioAudio()
        await a.radio.setAudio(audioA)
        await b.radio.setAudio(audioB)

        // Ausgeschaltet (Standard): nicht möglich.
        let off = await a.radio.press(b.myKey)
        XCTAssertEqual(off, .unavailable)
        await a.setRadioEnabled(true)
        await b.setRadioEnabled(true)
        await b.setOpenChat(a.myKey)

        let started = await a.radio.press(b.myKey)
        XCTAssertEqual(started, .started)
        XCTAssertEqual(audioA.captures, 1)
        let talking = await a.radio.state(b.myKey)
        XCTAssertTrue(talking.talking)
        XCTAssertEqual(talking.listeners, 1)
        try await eventually("Bob hört Ada", timeout: 30) {
            let s = await b.radio.state(a.myKey)
            return s.speaker == a.myKey && s.audible
        }
        let speaking = await b.radio.state(a.myKey)
        XCTAssertEqual(speaking.speakerName, "Ada")
        XCTAssertEqual(audioB.playbacks, 1)
        XCTAssertEqual(audioB.startChirps, 1)

        // Bob drückt, während Ada spricht: belegt.
        let busy = await b.radio.press(a.myKey)
        XCTAssertEqual(busy, .busy)
        XCTAssertEqual(audioB.busyTones, 1)

        // 1,5 s Ton in Echtzeit-Häppchen; bei Bob kommt hörbarer Ton heraus.
        var phase = 0.0
        var loud = 0
        for _ in 0..<15 {
            for _ in 0..<5 {
                var pcm = [Int16](repeating: 0, count: CallAudioFormat.frame)
                for i in 0..<pcm.count {
                    pcm[i] = Int16(8000 * sin(phase))
                    phase += 2 * .pi * 440 / Double(CallAudioFormat.rate)
                }
                pcm.withUnsafeBufferPointer { a.radio.media.captured($0) }
            }
            try await Task.sleep(nanoseconds: 100_000_000)
            var out = [Int16](repeating: 0, count: CallAudioFormat.frame * 5)
            out.withUnsafeMutableBufferPointer { b.radio.media.render(into: $0) }
            if (out.map { abs(Int($0)) }.max() ?? 0) > 2000 { loud += 1 }
        }
        XCTAssertGreaterThan(loud, 3, "Funk bei Bob hörbar")
        XCTAssertGreaterThan(a.radio.media.level, 0)

        // Loslassen: Bob spielt aus, „Roger“, Kanal frei; die Aufnahme kommt als Funk-Sprachnachricht, still und gehört.
        await a.radio.release()
        XCTAssertEqual(audioA.captureStops, 1)
        let released = await a.radio.state(b.myKey)
        XCTAssertFalse(released.talking)
        try await eventually("Bob: Kanal frei") { await b.radio.state(a.myKey).speaker == nil }
        try await eventually("ausgespielt", timeout: 5) {
            var out = [Int16](repeating: 0, count: CallAudioFormat.frame * 10)
            out.withUnsafeMutableBufferPointer { b.radio.media.render(into: $0) }
            return audioB.endChirps == 1
        }
        XCTAssertGreaterThanOrEqual(audioB.playbackStops, 1)
        try await eventually("Funkspruch als Sprachnachricht", timeout: 15) {
            await b.messages(chat: a.myKey).contains { $0.media?.voice?.radio == true }
        }
        let bobMessages = await b.messages(chat: a.myKey)
        let message = try XCTUnwrap(bobMessages.first { $0.media?.voice?.radio == true })
        XCTAssertTrue(message.read, "live gehört: still")
        XCTAssertEqual(message.media?.opened, true, "live gehört: als abgespielt")
        XCTAssertTrue(b.radio.heardLive(message.id))
        let duration = message.media?.voice?.durationMs ?? 0
        XCTAssertTrue((1300...1800).contains(duration), "Dauer \(duration)")
        let sent = await a.messages(chat: b.myKey).first { $0.id == message.id }
        XCTAssertEqual(sent?.media?.voice?.radio, true, "dieselbe ID wie in TALK")

        // Zu kurz gedrückt: keine Sprachnachricht.
        let again = await a.radio.press(b.myKey)
        XCTAssertEqual(again, .started)
        var short = [Int16](repeating: 1000, count: CallAudioFormat.frame * 10)
        short.withUnsafeBufferPointer { a.radio.media.captured($0) }
        short.removeAll()
        await a.radio.release()
        try await Task.sleep(nanoseconds: 1_500_000_000)
        let radios = await b.messages(chat: a.myKey).filter { $0.media?.voice?.radio == true }
        XCTAssertEqual(radios.count, 1)

        // Chat zu: Funk kommt an, wird aber nicht abgespielt.
        await b.setOpenChat(nil)
        let playbacks = audioB.playbacks
        _ = await a.radio.press(b.myKey)
        try await eventually("Bob: Ada spricht, nicht hörbar") {
            let s = await b.radio.state(a.myKey)
            return s.speaker == a.myKey && !s.audible
        }
        XCTAssertEqual(audioB.playbacks, playbacks)
        await a.radio.release()
    }

    /// Notruf an einen Notfallkontakt (Umschläge über den Node): auslösen mit Standort, Alarm und Chat-Eintrag beim Kontakt,
    /// Antwort „Ich komme“, neuer Standort, beenden. Dazu Baken aus der Nähe: von Fremden nur mit eingeschalteter Funktion,
    /// gefälschte nie.
    func testSosToEmergencyContactAndNearbyBeacons() async throws {
        let (node, a, b) = try await twoClients()
        defer { node.stop() }
        defer { Task { await a.stop(); await b.stop() } }
        let eventsA = SosLog()
        let eventsB = SosLog()
        await a.setSosObserver { eventsA.add($0) }
        await b.setSosObserver { eventsB.add($0) }
        var settings = SosSettings()
        settings.enabled = true
        settings.contacts = [b.myKey]
        await a.setSosSettings(settings)

        let id = await a.triggerSos(text: "Bin gestürzt\u{0007}", nearby: false, position: SosPosition(lat: 52.52, lon: 13.405, accuracy: 12))
        let again = await a.triggerSos(text: nil, nearby: false, position: nil)
        XCTAssertEqual(again, id, "läuft schon: derselbe Notruf")
        try await eventually("Alarm bei Bob") { await b.incomingSos().first?.id == id }
        let v1 = await b.sosRecord(id)
        var got = try XCTUnwrap(v1)
        XCTAssertEqual(got.name, "Ada")
        XCTAssertEqual(got.text, "Bin gestürzt", "Steuerzeichen entfernt")
        XCTAssertEqual(got.latitude, 52.52)
        XCTAssertEqual(got.longitude, 13.405)
        XCTAssertTrue(got.direct)
        XCTAssertFalse(got.nearby)
        XCTAssertTrue(got.active)
        XCTAssertEqual(eventsB.alarms, [id])
        let note = await b.messages(chat: a.myKey).first { $0.text.hasPrefix("sos:started:") }
        XCTAssertEqual(note?.text, "sos:started:Ada")
        XCTAssertEqual(note?.kind, .system)

        // Antwort: Ada sieht „kommt“.
        await b.respondSos(id, kind: SosReply.coming)
        try await eventually("Antwort bei Ada") { await a.ownSos()?.responses.first?.kind == SosReply.coming }
        let v2 = await a.ownSos()?.responses.first?.name
        XCTAssertEqual(v2, "Bob")
        XCTAssertEqual(eventsA.responses, [SosReply.coming])
        let v3 = await b.sosRecord(id)?.response
        XCTAssertEqual(v3, SosReply.coming)

        // Neuer Standort (sofort, weil erzwungen), dann beenden.
        let moved = await a.updateSosLocation(SosPosition(lat: 52.53, lon: 13.41, accuracy: 8), force: true)
        XCTAssertTrue(moved)
        try await eventually("neuer Standort bei Bob") { await b.sosRecord(id)?.latitude == 52.53 }
        let v4 = await b.sosRecord(id)
        got = try XCTUnwrap(v4)
        XCTAssertEqual(got.seq, 1)
        await a.endSos()
        let v5 = await a.ownSos()
        XCTAssertNil(v5)
        try await eventually("bei Bob beendet") { await b.sosRecord(id)?.active == false }
        XCTAssertEqual(eventsB.ended, [id])
        try await eventually("Chat-Eintrag Ende") { await b.messages(chat: a.myKey).contains { $0.text == "sos:ended:Ada" } }
        let ownAfter = await a.sosRecord(id)
        XCTAssertEqual(ownAfter?.recipients, [b.myKey])
        let updated = await a.updateSosLocation(SosPosition(lat: 1, lon: 1, accuracy: 1))
        XCTAssertFalse(updated, "kein laufender Notruf")

        // Baken aus der Nähe (über WLAN): ein Fremder, signiert.
        let stranger = KeyPair.generate()
        let now = Store.now()
        let beacon = try SosBeacon(id: Crypto.randomBytes(16), key: stranger.publicKey, name: "Fremde", startedAt: now - 1000, sentAt: now,
                                   lat: 48.1, lon: 11.5, accuracy: 30, locatedAt: now, text: "Hilfe").signed(privateKey: stranger.privateKey)
        // Notruf-Funktion aus: Fremde werden nicht angezeigt.
        await b.onSosFrame(from: stranger.publicKey.hex, kind: .lan, body: beacon.encode())
        let v6 = await b.sosRecord(beacon.idHex)
        XCTAssertNil(v6)
        var bSettings = SosSettings()
        bSettings.enabled = true
        await b.setSosSettings(bSettings)
        var second = beacon
        second.seq = 1
        second = try second.signed(privateKey: stranger.privateKey)
        // Über den Mesh-Node zählt die Bake nicht – nur in der Nähe.
        await b.onSosFrame(from: stranger.publicKey.hex, kind: .relay, body: second.encode())
        let v7 = await b.sosRecord(beacon.idHex)
        XCTAssertNil(v7)
        await b.onSosFrame(from: stranger.publicKey.hex, kind: .lan, body: second.encode())
        let v8 = await b.sosRecord(beacon.idHex)
        let near = try XCTUnwrap(v8)
        XCTAssertEqual(near.name, "Fremde")
        XCTAssertTrue(near.nearby)
        XCTAssertFalse(near.direct)
        XCTAssertEqual(near.hops, 0)
        // Gefälscht (anderer Text, alte Signatur): verworfen.
        var forged = second
        forged.seq = 2
        forged.text = "Falsch"
        await b.onSosFrame(from: stranger.publicKey.hex, kind: .lan, body: forged.encode())
        let v9 = await b.sosRecord(beacon.idHex)?.text
        XCTAssertEqual(v9, "Hilfe")
        // Zwei Alarme: Ada (als Notfallkontakt) und die Fremde aus der Nähe.
        XCTAssertEqual(eventsB.alarms.count, 2)
    }

    private func client(_ name: String, port: Int64) async throws -> Messenger {
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setProfileName(name)
        await m.start()
        return m
    }

    private func twoClients() async throws -> (JSPeer, Messenger, Messenger) {
        let node = try JSPeer.start()
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let a = try await client("Ada", port: port)
        let b = try await client("Bob", port: port)
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Tunnel") {
            let ab = await a.connectionStatus().linked.contains(b.myKey)
            let ba = await b.connectionStatus().linked.contains(a.myKey)
            return ab && ba
        }
        try await eventually("Namen") { await b.contact(a.myKey)?.name == "Ada" }
        return (node, a, b)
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

private final class StateLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var states = [CallState?]()
    func add(_ s: CallState?) { lock.withLockUnchecked { states.append(s) } }
    /// Phasen ohne Wiederholungen.
    var phases: [CallPhase] {
        lock.withLockUnchecked {
            states.compactMap { $0?.phase }.reduce(into: [CallPhase]()) { r, p in if r.last != p { r.append(p) } }
        }
    }
    var ends: [CallEnd] { lock.withLockUnchecked { states.compactMap { $0?.end } } }
}

private final class FrameLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var list = [VideoFrame]()
    func add(_ f: VideoFrame) { lock.withLockUnchecked { list.append(f) } }
    var frames: [VideoFrame] { lock.withLockUnchecked { list } }
}

private final class EventsLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var ids = [String]()
    func add(_ e: CallEvent) {
        if case .missed(let entry, _) = e { lock.withLockUnchecked { ids.append(entry.id) } }
    }
    var missed: [String] { lock.withLockUnchecked { ids } }
}

private final class FakeRadioAudio: RadioAudioDevice, @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var counts = [String: Int]()
    private func add(_ k: String) { lock.withLockUnchecked { counts[k, default: 0] += 1 } }
    private func value(_ k: String) -> Int { lock.withLockUnchecked { counts[k] ?? 0 } }
    func startCapture() -> Bool {
        add("capture")
        return true
    }
    func stopCapture() { add("captureStop") }
    func startPlayback() { add("playback") }
    func stopPlayback() { add("playbackStop") }
    func chirp(start: Bool) { add(start ? "chirpStart" : "chirpEnd") }
    func busyTone() { add("busy") }
    var captures: Int { value("capture") }
    var captureStops: Int { value("captureStop") }
    var playbacks: Int { value("playback") }
    var playbackStops: Int { value("playbackStop") }
    var startChirps: Int { value("chirpStart") }
    var endChirps: Int { value("chirpEnd") }
    var busyTones: Int { value("busy") }
}

private final class SosLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var list = [SosEvent]()
    func add(_ e: SosEvent) { lock.withLockUnchecked { list.append(e) } }
    var alarms: [String] {
        lock.withLockUnchecked { list.compactMap { if case .alarm(let r, false) = $0 { return r.id } else { return nil } } }
    }
    var ended: [String] {
        lock.withLockUnchecked { list.compactMap { if case .ended(let r) = $0 { return r.id } else { return nil } } }
    }
    var responses: [Int] {
        lock.withLockUnchecked { list.compactMap { if case .response(_, let kind) = $0 { return kind } else { return nil } } }
    }
}
