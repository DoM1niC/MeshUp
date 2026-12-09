import Foundation

/// Laufzeit des Bereichs Anrufe, Funkgerät und Notruf im Messenger (eine Eigenschaft in Messenger.swift).
final class CallRuntime: Sendable {
    let manager: CallManager
    let radio: RadioManager
    let sos: SosRuntime

    init(engine: MeshEngine, relay: RelayTransport, myKey: String) {
        manager = CallManager(engine: engine, relay: relay, myKey: myKey)
        radio = RadioManager(engine: engine, calls: manager, myKey: myKey)
        sos = SosRuntime(myKey: myKey)
    }
}

extension Messenger {
    /// Anrufe (1:1): Stand, Bedienung, Ton und Bild ([CallManager.media]).
    public nonisolated var callManager: CallManager { callRuntime.manager }

    /// Funkgerät (Push-to-Talk) in Einzelchats.
    public nonisolated var radio: RadioManager { callRuntime.radio }

    // ---------------------------------------------------------------- Ablauf

    /// Beim Start: Frames 0x40–0x44 und 0x60 anbinden, VoIP-Token an die Postfächer.
    func startCalls() async {
        let manager = callRuntime.manager
        let radio = callRuntime.radio
        await manager.attach(self)
        await radio.attach(self)
        // Anruf beginnt: Funk verstummt, eigenes Senden endet.
        await manager.setActiveHook { active in Task { await radio.callActive(active) } }
        await mailbox.setVoip(store.setting(Messenger.voipSetting))
        await engine.setCallFrames { [weak self] peer, kind, type, body in
            switch type {
            case CallFrame.signal, CallFrame.audio, CallFrame.video:
                await manager.frame(from: peer, type: type, body: body)
            case CallFrame.radioSignal, CallFrame.radioAudio:
                await radio.frame(from: peer, type: type, body: body)
            default:
                await self?.otherCallFrame(from: peer, kind: kind, type: type, body: body)
            }
        }
        await startSos()
    }

    private static let voipSetting = "voip.token"

    /// VoIP-Token von PushKit (nil = abgemeldet): geht beim Einrichten des Postfachs an Nodes mit APNs-Gateway, die damit bei
    /// einem Anruf wecken (relay/src/callwake.js).
    public func setVoipToken(_ token: Data?) async {
        let hex = token.map(\.hex)
        store.setSetting(Messenger.voipSetting, hex)
        await mailbox.setVoip(hex)
    }

    func stopCalls() async {
        await callRuntime.manager.hangUp()
        await callRuntime.radio.release()
        stopSos()
    }

    /// Verbindungen haben sich geändert (MeshEngine → peersChanged).
    func callsPeersChanged(_ keys: Set<String>) async {
        await callRuntime.manager.linksChanged(keys)
        await callRuntime.radio.linksChanged(keys)
        await sosPeersChanged(keys)
    }

    /// Notruf in der Nähe (0x60, Messenger+Sos).
    func otherCallFrame(from peer: String, kind: TransportKind, type: UInt8, body: Data) async {
        if type == CallFrame.sos { await onSosFrame(from: peer, kind: kind, body: body) }
    }

    // ---------------------------------------------------------------- Funkgerät

    static let radioSetting = "radio.enabled"

    /// Funkgerät verwenden (Knopf im Chat, Funksprüche live hören) – aus, bis man es einschaltet (wie in der App).
    public func radioEnabled() -> Bool { store.setting(Messenger.radioSetting) == "1" }

    public func setRadioEnabled(_ on: Bool) async {
        store.setSetting(Messenger.radioSetting, on ? "1" : nil)
        if !on { await callRuntime.radio.switchedOff() }
    }

    /// Funkgerät in diesem Chat möglich? Eingeschaltet, Einzelchat mit einem nicht blockierten Kontakt.
    func radioAvailable(_ chat: String) -> Bool {
        guard radioEnabled(), chat.isMeshKey, chat != myKey, let c = store.contact(chat) else { return false }
        return !c.blocked
    }

    /// Der Chat, der gerade offen ist (nur im Vordergrund) – nur dort wird Funk abgespielt.
    func radioOpenChat() -> String? { foreground ? openChat : nil }

    /// Aufnahme eines Funkspruchs als Sprachnachricht mit der ID aus TALK (ChatRepository.sendVoice mit radio und messageId):
    /// im Umschlag, notfalls wie jede lange Sprachnachricht (dann mit neuer ID).
    func sendRadioRecording(_ r: VoiceAudio.Recording, to chat: String, messageId: String) async {
        guard store.contact(chat)?.blocked != true else { return }
        let duration = min(r.durationMs, VoiceAudio.maxDurationMs)
        let wave = Data(r.waveform.prefix(VoiceWaveform.bars))
        var media = MessageMedia()
        media.voice = .init(durationMs: duration, waveform: wave, radio: true)
        if r.ogg.count <= VoiceAudio.maxInlineBytes {
            let sent = try? await sendMediaMessage(id: messageId, to: chat, text: "", media: media, attachments: [.init(kind: "audio", data: r.ogg)]) { p in
                p.audio = r.ogg
                p.audioDurationMs = duration
                p.waveform = wave
                p.radio = true
            }
            if sent != nil { return }
        }
        _ = try? await sendVoice(r, to: chat, radio: true)
    }

    /// Eingang einer Sprachnachricht: War sie ein hier live gehörter Funkspruch? Dann still und als gehört.
    func radioHeardLive(_ m: MessagePayload, _ incoming: IncomingMedia) -> Bool {
        m.radio && incoming.media?.voice != nil && callRuntime.radio.heardLive(m.id)
    }

    func markRadioHeard(chat: String, id: String) {
        store.updateMedia(chat: chat, id: id) { $0.opened = true }
    }

    // ---------------------------------------------------------------- für den CallManager

    func callName(_ key: String) -> String {
        store.contact(key)?.displayName ?? String(key.prefix(8))
    }

    func callBlocked(_ key: String) -> Bool {
        store.contact(key)?.blocked == true
    }

    func callPushEndpoint(_ key: String) -> String? {
        guard store.contact(key)?.blocked != true else { return nil }
        return store.peerProfile(key).pushEndpoint
    }

    /// Anrufliste und Hinweis im Chat (ChatRepository.logCall).
    func logCall(_ entry: CallLogEntry) {
        if entry.groupId == nil { ensureContact(entry.peerKey) }
        let logged = store.logCall(entry)
        store.writeCallMessage(logged)
        emit(.changed(chat: logged.groupId ?? logged.peerKey))
    }

    /// Anrufliste, neueste zuerst.
    public func callLog(limit: Int = 300) -> [CallLogEntry] { store.calls(limit: limit) }

    /// Einträge aus der Anrufliste löschen (der Hinweis im Chat bleibt, wie in der App).
    public func deleteCalls(_ ids: [String]) {
        store.deleteCalls(ids)
    }

    // ---------------------------------------------------------------- Umschläge

    /// Eingang der Inhalte des Bereichs Anrufe, Funkgerät und Notruf. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onCallPayload(_ sender: String, _ payload: CallPayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .sos(let alert): onContactSos(sender, alert)
        case .sosReply(let id, let kind, _, let name): onSosReply(sender, id: id, kind: kind, name: name)
        }
    }
}
