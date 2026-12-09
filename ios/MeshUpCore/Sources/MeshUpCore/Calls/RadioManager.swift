import Foundation
import os

/// Was die Oberfläche über das Funkgerät eines Chats wissen muss (RadioChatState der App). Zeiten nach [AudioStream.uptimeMs].
public struct RadioChatState: Equatable, Sendable {
    /// Jemand anderes spricht gerade (Schlüssel und Name) …
    public var speaker: String?
    public var speakerName: String?
    /// … und ist auf diesem Gerät zu hören (sonst: Anruf läuft, Chat zu …).
    public var audible = false
    /// Ich spreche seit; 0 = nicht.
    public var talkingSince: Int64 = 0
    /// So viele bekommen meinen Ton gerade live.
    public var listeners = 0
    /// Zuletzt vergeblich gedrückt bzw. den Kanal verloren – „belegt“ blinkt kurz.
    public var busyAt: Int64 = 0

    public init() {}

    public var talking: Bool { talkingSince > 0 }
}

/// Ergebnis von [RadioManager.press].
public enum TalkResult: Equatable, Sendable {
    case started, busy, inCall, noMicrophone, unavailable
}

/// Mikrofon und Lautsprecher des Funkgeräts (die App, AVAudioEngine). Der Ton selbst fließt über [RadioMedia].
public protocol RadioAudioDevice: AnyObject, Sendable {
    /// Mikrofon an – Abtastwerte gehen an RadioMedia.captured; false = geht nicht (keine Berechtigung …).
    func startCapture() -> Bool
    func stopCapture()
    /// Wiedergabe an bzw. aus (sie holt RadioMedia.render ab).
    func startPlayback()
    func stopPlayback()
    /// Kurzer Ton wie bei einem Funkgerät: [start] = Empfang beginnt, sonst Ende („Roger“).
    func chirp(start: Bool)
    /// „Belegt“.
    func busyTone()
}

/// Funkgerät (Push-to-Talk, radio/RadioManager.kt) in Einzelchats und Gruppen – über jede direkte Verbindung der Engine (WLAN,
/// Bluetooth, Tunnel über den Mesh-Node). Knopf halten → [press], loslassen → [release].
///
/// Ablauf: Wer drückt, belegt den Kanal des Chats ([RadioChannel], Halbduplex), schickt TALK (Frame 0x43) an das erreichbare
/// Gegenüber bzw. bis zu 16 erreichbare Mitglieder der Gruppe (ohne anonyme; TALK und END tragen die Gruppe) und dann alle
/// 20 ms ein Tonpaket (0x44, [RadioMedia]). Beim Loslassen kommt END, danach geht die Aufnahme als
/// Sprachnachricht mit Funk-Kennzeichen und der ID aus TALK – wer live zugehört hat, bekommt sie still als gehört ([heardLive]),
/// alle anderen wie eine Sprachnachricht. Abgespielt wird nur bei offenem Chat im Vordergrund; während eines Anrufs weder
/// Wiedergabe noch Senden.
public actor RadioManager {
    /// Kürzer gedrückt gilt als versehentlich: keine Sprachnachricht.
    public static let minTalkMs = 600
    /// Live an höchstens so viele.
    public static let maxTargets = 16
    /// Ab diesem Anteil empfangener Blöcke gilt ein Funkspruch als live gehört.
    static let heardFraction = 0.7
    static let heardTtlMs: Int64 = 30 * 60_000
    static let maxHeard = 128
    static let maxIncoming = 32
    static let tick: TimeInterval = 0.5

    public nonisolated let media = RadioMedia()
    private let engine: MeshEngine
    private let calls: CallManager
    private let myKey: String
    private let clock: @Sendable () -> Int64
    private weak var host: Messenger?
    private var audio: RadioAudioDevice?
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Radio")

    private var channels = [String: RadioChannel]()
    private var incoming = [String: Incoming]()
    private var incomingOrder = [String]()
    private let heard = OSAllocatedUnfairLock(initialState: [String: Int64]())
    private var outgoing: Outgoing?
    private var linked = Set<String>()
    private var inCall = false
    private var tickTask: Task<Void, Never>?
    /// Ticks, in denen nur noch eine Wiedergabe ausklang (holt die App nichts mehr ab, endet sie nach 5 s).
    private var lingering = 0
    private var states = [String: RadioChatState]()
    private var observer: (@Sendable ([String: RadioChatState]) -> Void)?

    /// Ein Funkspruch eines anderen; [frames] = Tonpakete, die in die Wiedergabe gingen.
    private struct Incoming {
        let txId: String
        let chat: String
        let key: String
        let messageId: String?
        var playing: Bool
        var frames = 0
        var durationMs = -1
    }

    /// Mein laufender Funkspruch.
    private struct Outgoing {
        let txId: String
        let chat: String
        let groupId: String?
        let messageId: String
        let since: Int64
        var targets: [String]
    }

    init(engine: MeshEngine, calls: CallManager, myKey: String, clock: @escaping @Sendable () -> Int64 = AudioStream.uptimeMs) {
        self.engine = engine
        self.calls = calls
        self.myKey = myKey
        self.clock = clock
    }

    func attach(_ host: Messenger) {
        self.host = host
    }

    /// Mikrofon und Lautsprecher der App.
    public func setAudio(_ device: RadioAudioDevice?) { audio = device }

    /// Stand je Chat an die App (nur Chats, in denen gerade etwas los ist oder war); sofort mit dem jetzigen.
    public func setObserver(_ f: (@Sendable ([String: RadioChatState]) -> Void)?) {
        observer = f
        f?(states)
    }

    public func state(_ chat: String) -> RadioChatState { states[chat] ?? RadioChatState() }

    // ---------------------------------------------------------------- Bedienung

    /// Knopf gedrückt: Kanal belegen und senden.
    public func press(_ chat: String) async -> TalkResult {
        guard let host else { return .unavailable }
        let callState = await calls.state
        if inCall || callState != nil { return .inCall }
        guard await host.radioAvailable(chat) else { return .unavailable }
        guard let audio else { return .noMicrophone }
        if let out = outgoing { await releaseNow(out, keep: true) }
        // Empfänger vorher ermitteln: Zwischen Belegen und Senden darf nichts warten, sonst könnte ein fremdes TALK den Kanal
        // übernehmen, bevor dieser Funkspruch als laufend gilt.
        let targets = await targetsOf(chat)
        let txId = RadioPackets.newTxId()
        let messageId = UUID().uuidString.lowercased()
        let startedAt = Store.now()
        if case .busy = channel(chat).talk(txId: txId, startedAt: startedAt, messageId: messageId) {
            setState(chat) { $0.busyAt = self.clock() }
            audio.busyTone()
            return .busy
        }
        // Halbduplex fürs ganze Gerät: Was gerade läuft, verstummt.
        stopPlayback(interrupt: true)
        let groupId = chat.isMeshKey ? nil : chat
        let out = Outgoing(txId: txId, chat: chat, groupId: groupId, messageId: messageId, since: clock(), targets: targets)
        outgoing = out
        media.startSending(txId: txId, links: await links(targets))
        let talk = RadioSignal(txId: txId, type: RadioSignal.talk, groupId: groupId, startedAt: startedAt, messageId: messageId)
        for key in targets { await engine.sendFrame(to: key, CallFrame.radioSignal, talk.encode()) }
        guard outgoing?.txId == txId else { return .busy }
        if !audio.startCapture() {
            outgoing = nil
            _ = media.stopSending()
            _ = channel(chat).release(txId: txId)
            let end = RadioSignal(txId: txId, type: RadioSignal.end, groupId: groupId)
            for key in targets { await engine.sendFrame(to: key, CallFrame.radioSignal, end.encode()) }
            return .noMicrophone
        }
        setState(chat) {
            $0.talkingSince = out.since
            $0.listeners = targets.count
        }
        ensureTicker()
        log.info("Funk in \(chat.prefix(8), privacy: .public): spreche zu \(targets.count) (\(txId.prefix(6), privacy: .public))")
        return .started
    }

    /// Knopf losgelassen: Kanal frei, Aufnahme als Sprachnachricht.
    public func release() async {
        if let out = outgoing { await releaseNow(out, keep: true) }
    }

    /// Wurde der Funkspruch zur Sprachnachricht [messageId] hier live abgespielt (fast vollständig)? Dann kommt die Nachricht
    /// still und als gehört in den Verlauf.
    public nonisolated func heardLive(_ messageId: String) -> Bool {
        heard.withLock { map in
            guard let at = map[messageId] else { return false }
            return Store.now() - at < RadioManager.heardTtlMs
        }
    }

    /// Funkgerät ausgeschaltet: eigenes Senden beenden, Hören abbrechen.
    func switchedOff() async {
        await release()
        for txId in incomingOrder { endIncoming(txId, interrupt: true) }
    }

    /// Die App ging in den Hintergrund bzw. der Chat wurde geschlossen: Was läuft, verstummt (die Sprachnachricht kommt).
    public func chatClosed() async {
        await release()
        stopPlayback(interrupt: true)
    }

    // ---------------------------------------------------------------- Senden

    /// An wen der Ton live geht: das erreichbare Gegenüber bzw. bis zu 16 erreichbare Mitglieder der Gruppe.
    private func targetsOf(_ chat: String) async -> [String] {
        if chat.isMeshKey { return await engine.bestLink(to: chat) != nil ? [chat] : [] }
        var out = [String]()
        for key in await host?.radioMembers(chat) ?? [] where out.count < RadioManager.maxTargets {
            if await engine.bestLink(to: key) != nil { out.append(key) }
        }
        return out
    }

    private func links(_ keys: [String]) async -> [SecureLink] {
        var out = [SecureLink]()
        for key in keys.prefix(RadioManager.maxTargets) {
            if let l = await engine.bestLink(to: key)?.link { out.append(l) }
        }
        return out
    }

    /// Eigenen Funkspruch beenden; [keep] = Aufnahme als Sprachnachricht senden (wenn lang genug).
    private func releaseNow(_ out: Outgoing, keep: Bool) async {
        guard outgoing?.txId == out.txId else { return }
        let targets = outgoing?.targets ?? out.targets
        outgoing = nil
        audio?.stopCapture()
        let pcm = media.stopSending()
        _ = channel(out.chat).release(txId: out.txId)
        let duration = pcm.count * 1000 / CallAudioFormat.rate
        let send = keep && duration >= RadioManager.minTalkMs
        let end = RadioSignal(txId: out.txId, type: RadioSignal.end, groupId: out.groupId, durationMs: send ? duration : 0)
        for key in targets { await engine.sendFrame(to: key, CallFrame.radioSignal, end.encode()) }
        setState(out.chat) {
            $0.talkingSince = 0
            $0.listeners = 0
        }
        log.info("Funk in \(out.chat.prefix(8), privacy: .public) losgelassen nach \(duration) ms\(send ? "" : " – verworfen", privacy: .public)")
        guard send, let host else { return }
        let chat = out.chat
        let messageId = out.messageId
        Task.detached {
            guard let recording = RadioRecording.encode(pcm) else { return }
            await host.sendRadioRecording(recording, to: chat, messageId: messageId)
        }
    }

    /// Ein anderer hat gleichzeitig gedrückt und gewonnen: sofort aufhören, nichts senden.
    private func lostChannel(_ chat: String) async {
        guard let out = outgoing, out.chat == chat else { return }
        outgoing = nil
        audio?.stopCapture()
        _ = media.stopSending()
        let end = RadioSignal(txId: out.txId, type: RadioSignal.end, groupId: out.groupId)
        for key in out.targets { await engine.sendFrame(to: key, CallFrame.radioSignal, end.encode()) }
        setState(chat) {
            $0.talkingSince = 0
            $0.listeners = 0
            $0.busyAt = self.clock()
        }
        audio?.busyTone()
        log.info("Funk in \(chat.prefix(8), privacy: .public): Kanal verloren (gleichzeitig gedrückt)")
    }

    // ---------------------------------------------------------------- Empfang

    /// Frames 0x43 und 0x44 von [peer].
    func frame(from peer: String, type: UInt8, body: Data) async {
        switch type {
        case CallFrame.radioSignal:
            guard let signal = try? RadioSignal.decode(body) else { return }
            await handleSignal(peer, signal)
        case CallFrame.radioAudio:
            onAudio(peer, body)
        default:
            break
        }
    }

    private func handleSignal(_ peer: String, _ signal: RadioSignal) async {
        // Ausgeschaltet bzw. kein Mitglied: nicht live hören – die Aufnahme kommt danach als Sprachnachricht.
        guard RadioPackets.isTxId(signal.txId), let host, let chat = await host.radioChat(peer, groupId: signal.groupId) else { return }
        switch signal.type {
        case RadioSignal.talk: await onTalk(peer, chat, signal)
        case RadioSignal.end: onEnd(peer, chat, signal)
        default: break
        }
    }

    private func onTalk(_ peer: String, _ chat: String, _ signal: RadioSignal) async {
        switch channel(chat).onTalk(key: peer, txId: signal.txId, startedAt: signal.startedAt, messageId: signal.messageId) {
        case .refreshed:
            break
        case .busy(let holder):
            log.debug("Funk von \(peer.prefix(8), privacy: .public) verworfen – Kanal belegt durch \(holder.key.prefix(8), privacy: .public)")
        case .taken(_, let lost):
            if lost?.key == myKey {
                await lostChannel(chat)
            } else if let lost {
                endIncoming(lost.txId, interrupt: true)
            }
            await startIncoming(peer, chat, signal)
        }
    }

    private func startIncoming(_ peer: String, _ chat: String, _ signal: RadioSignal) async {
        let play = await shouldPlay(peer, chat)
        incoming[signal.txId] = Incoming(txId: signal.txId, chat: chat, key: peer, messageId: signal.messageId.map { String($0.prefix(64)) }, playing: play)
        incomingOrder.append(signal.txId)
        while incomingOrder.count > RadioManager.maxIncoming { incoming[incomingOrder.removeFirst()] = nil }
        if play {
            media.startPlayback(sender: peer, txId: signal.txId)
            audio?.startPlayback()
            audio?.chirp(start: true)
        }
        let name = await host?.radioSpeakerName(peer, chat: chat)
        setState(chat) {
            $0.speaker = peer
            $0.speakerName = name
            $0.audible = play
        }
        ensureTicker()
        log.info("Funk von \(peer.prefix(8), privacy: .public)\(play ? "" : " (nicht abgespielt)", privacy: .public)")
    }

    /// Abspielen? Nicht im Anruf, nicht beim eigenen Senden, nur einer zugleich (derselbe Sprecher darf gleich weiterreden);
    /// nur bei offenem Chat im Vordergrund.
    private func shouldPlay(_ peer: String, _ chat: String) async -> Bool {
        let playing = media.playingSender
        if inCall || outgoing != nil || (playing != nil && playing != peer) || audio == nil { return false }
        let callState = await calls.state
        if callState != nil { return false }
        return await host?.radioOpenChat() == chat
    }

    private func onAudio(_ peer: String, _ data: Data) {
        guard let (txId, packet) = RadioPackets.unpack(data), var info = incoming[txId], info.key == peer,
              channel(info.chat).onAudio(key: peer, txId: txId) else { return }
        if info.playing && media.receive(txId: txId, packet) {
            info.frames += 1
            incoming[txId] = info
        }
    }

    private func onEnd(_ peer: String, _ chat: String, _ signal: RadioSignal) {
        let ended = channel(chat).onEnd(key: peer, txId: signal.txId)
        if var info = incoming[signal.txId], info.key == peer {
            info.durationMs = max(0, signal.durationMs)
            incoming[signal.txId] = info
            let expected = info.durationMs / 20
            if info.playing, expected > 0, Double(info.frames) >= Double(expected) * RadioManager.heardFraction, let id = info.messageId {
                let now = Store.now()
                heard.withLock { map in
                    map[id] = now
                    if map.count > RadioManager.maxHeard, let oldest = map.min(by: { $0.value < $1.value })?.key { map[oldest] = nil }
                }
            }
            if info.playing { media.finishPlayback(txId: info.txId) }
        }
        if ended != nil {
            setState(chat) {
                $0.speaker = nil
                $0.speakerName = nil
                $0.audible = false
            }
        }
    }

    /// Wiedergabe zu Ende (ausgespielt).
    private func onPlaybackDone(_ sender: String, _ txId: String, _ played: Int) {
        guard var info = incoming[txId], info.playing else { return }
        info.playing = false
        incoming[txId] = info
        // Spricht schon jemand Neues (derselbe gleich weiter), bleibt die Wiedergabe an.
        if incoming.values.contains(where: \.playing) { return }
        audio?.stopPlayback()
        // Regulär zu Ende (END kam): „Roger“-Ton wie beim Funkgerät.
        if info.durationMs > 0 { audio?.chirp(start: false) }
        log.debug("Funk von \(sender.prefix(8), privacy: .public) abgespielt: \(played) Blöcke, \(info.frames) empfangen")
    }

    /// Funkspruch [txId] endet ohne END (Verbindung weg, Zeit abgelaufen, überstimmt).
    private func endIncoming(_ txId: String, interrupt: Bool) {
        guard var info = incoming[txId] else { return }
        if info.playing {
            info.playing = false
            incoming[txId] = info
            if interrupt {
                media.stopPlayback()
                audio?.stopPlayback()
            } else {
                media.finishPlayback(txId: txId)
            }
        }
        setState(info.chat) {
            guard $0.speaker == info.key else { return }
            $0.speaker = nil
            $0.speakerName = nil
            $0.audible = false
        }
    }

    private func stopPlayback(interrupt: Bool) {
        let playing = incoming.values.filter(\.playing)
        for p in playing { incoming[p.txId]?.playing = false }
        if !playing.isEmpty || media.playingSender != nil {
            if interrupt { media.stopPlayback() } else { media.finishPlayback() }
            audio?.stopPlayback()
        }
        for p in playing { setState(p.chat) { $0.audible = false } }
    }

    /// Anruf beginnt bzw. endet (CallManager): Funk verstummt, eigenes Senden endet (die Aufnahme geht trotzdem raus).
    func callActive(_ active: Bool) async {
        guard active != inCall else { return }
        inCall = active
        guard active else { return }
        stopPlayback(interrupt: true)
        await release()
    }

    /// Verbindungen haben sich geändert: Neu verbunden, während ich spreche → auch dorthin (Gegenüber bzw. Mitglied); weg → Kanal frei.
    func linksChanged(_ keys: Set<String>) async {
        let added = keys.subtracting(linked)
        let removed = linked.subtracting(keys)
        linked = keys
        if var out = outgoing {
            let members = out.groupId == nil ? [out.chat] : await host?.radioMembers(out.chat) ?? []
            for key in added where members.contains(key) && !out.targets.contains(key) && out.targets.count < RadioManager.maxTargets {
                out.targets.append(key)
                let talk = RadioSignal(txId: out.txId, type: RadioSignal.talk, groupId: out.groupId, startedAt: Store.now(), messageId: out.messageId)
                await engine.sendFrame(to: key, CallFrame.radioSignal, talk.encode())
            }
            out.targets.removeAll { removed.contains($0) }
            if outgoing?.txId == out.txId {
                outgoing = out
                media.setLinks(await links(out.targets))
                setState(out.chat) { $0.listeners = out.targets.count }
            }
        }
        for key in removed {
            for ch in channels.values {
                if let lost = ch.onLinkLost(key: key) { endIncoming(lost.txId, interrupt: true) }
            }
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private func channel(_ chat: String) -> RadioChannel {
        if let c = channels[chat] { return c }
        let c = RadioChannel(myKey: myKey, clock: clock)
        channels[chat] = c
        return c
    }

    /// Alle halbe Sekunde, solange etwas läuft: verstummte Sprecher freigeben, eigenen Funkspruch nach einer Minute beenden,
    /// ausgespielte Funksprüche abschließen.
    private func ensureTicker() {
        guard tickTask == nil else { return }
        tickTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(RadioManager.tick * 1_000_000_000))
                guard let self, await self.tickOnce() else { return }
            }
        }
    }

    private func tickOnce() async -> Bool {
        for ch in channels.values {
            if let expired = ch.expire() { endIncoming(expired.txId, interrupt: false) }
        }
        if let out = outgoing, clock() - out.since >= RadioChannel.maxTalkMs { await releaseNow(out, keep: true) }
        for done in media.takeFinished() { onPlaybackDone(done.sender, done.txId, done.played) }
        let quiet = outgoing == nil && channels.values.allSatisfy { $0.holder == nil }
        lingering = quiet && media.playingSender != nil ? lingering + 1 : 0
        if lingering > 10 {
            media.stopPlayback()
            audio?.stopPlayback()
            lingering = 0
        }
        if quiet && media.playingSender == nil {
            tickTask = nil
            return false
        }
        return true
    }

    private func setState(_ chat: String, _ change: (inout RadioChatState) -> Void) {
        var s = states[chat] ?? RadioChatState()
        change(&s)
        guard s != states[chat] else { return }
        states[chat] = s
        observer?(states)
    }
}
