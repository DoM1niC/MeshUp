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
    /// Anrufe (1:1, Gruppen, über die eigene Bridge): Stand, Bedienung, Ton und Bild ([CallManager.media]).
    public nonisolated var callManager: CallManager { callRuntime.manager }

    /// Funkgerät (Push-to-Talk) in Einzelchats und Gruppen.
    public nonisolated var radio: RadioManager { callRuntime.radio }

    // ---------------------------------------------------------------- Ablauf

    /// Beim Start: Frames 0x40–0x44 und 0x60 anbinden, VoIP-Token an die Postfächer.
    func startCalls() async {
        let manager = callRuntime.manager
        let radio = callRuntime.radio
        await manager.attach(self)
        await manager.setVideoQuality(callVideoQuality())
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

    /// Der Chat, der gerade offen ist (nur im Vordergrund) – nur dort wird Funk abgespielt.
    func radioOpenChat() -> String? { foreground ? openChat : nil }

    /// Aufnahme eines Funkspruchs als Sprachnachricht mit der ID aus TALK (ChatRepository.sendVoice mit radio und messageId):
    /// im Umschlag, notfalls wie jede lange Sprachnachricht (dann mit neuer ID).
    func sendRadioRecording(_ r: VoiceAudio.Recording, to chat: String, messageId: String) async {
        if isGroupChat(chat) { return await sendGroupRadioRecording(r, to: chat, messageId: messageId) }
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

    /// Push-Adresse zum Wecken von Gerät [key]: beim Konto selbst die des Kontakts, bei Zweitgeräten (auch eigenen) die des
    /// Geräts (Hinweise aus „mdd“ bzw. dem Abgleich). nil = nicht zu wecken bzw. blockiert.
    func callPushEndpoint(_ key: String) -> String? {
        let account = callAccount(key)
        guard store.contact(account)?.blocked != true else { return nil }
        if key != account { return store.deviceHint(key)?.push.flatMap { $0.isEmpty ? nil : $0 } }
        return store.peerProfile(key).pushEndpoint
    }

    /// Anrufliste und Hinweis im Chat (ChatRepository.logCall). Liefert, was jetzt dasteht (ein Eintrag wird nie schlechter).
    /// [share] = den anderen eigenen Geräten melden (CallDirectory.shareCall) – nicht, wenn ein anderes eigenes Gerät den Anruf
    /// geführt hat: Die Dauer kennt nur dieses, es meldet ihn selbst.
    @discardableResult
    func logCall(_ entry: CallLogEntry, share: Bool = true) -> CallLogEntry {
        if entry.groupId == nil { ensureContact(entry.peerKey) }
        let logged = store.logCall(entry)
        store.writeCallMessage(logged)
        if share { syncCall(logged) } // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        emit(.changed(chat: logged.groupId ?? logged.peerKey))
        return logged
    }

    func loggedCall(_ id: String) -> CallLogEntry? { store.call(id) }

    /// Konto hinter [device]: Ein Zweitgerät auf der geprüften Geräteliste eines Kontos spricht für dieses; sonst das Gerät selbst.
    func callAccount(_ device: String) -> String {
        if let owner = store.deviceOwner(device), owner != device, store.listedDevices(owner).contains(where: { $0.key == device }) {
            return owner
        }
        return device
    }

    /// Geräte von [account], die Anrufe annehmen können (DeviceLists.callDevicesOf): Handys und Tablets der geprüften Liste, das
    /// Konto (D0 = A) zuerst; Computer nicht – die nehmen über ihr Handy an. Ohne Liste wie bisher nur das Konto.
    func callDevices(_ account: String) -> [String] {
        let listed = Array(Set(store.listedDevices(account).filter { !$0.desktop }.map(\.key)))
        if listed.isEmpty { return [account] }
        return listed.filter { $0 == account } + listed.filter { $0 != account }.sorted()
    }

    /// Fähigkeiten von Gerät bzw. Konto [key] (Hello, gespeichert; bei Zweitgeräten auch aus ihrer Absender-Hülle).
    func callFeatures(_ key: String) -> Int {
        peerFeatures(key) | (store.deviceHint(key)?.features ?? 0)
    }

    /// Versteht [account] Mehrgeräte-Anrufe (Hello.FEATURE_DEVICE_CALLS)? Laut gespeicherten Fähigkeiten des Kontos oder eines
    /// seiner Geräte (CallManager.capable).
    func callCapable(_ account: String) -> Bool {
        callDevices(account).reduce(callFeatures(account)) { $0 | callFeatures($1) } & CallManager.featureDeviceCalls != 0
    }

    /// Nennt sich [device] im Hello Zweitgerät eines Kontos, dessen Liste hier noch fehlt (eben erst verbunden)?
    func callClaimsAccount(_ device: String) -> Bool {
        devices.hellos[device]?.account != nil && callAccount(device) == device
    }

    /// Die anderen eigenen Geräte, die Anrufe annehmen (ohne dieses) – mit nur einem Gerät keine.
    func callOwnDevices() -> [String] {
        callDevices(myKey).filter { $0 != myDevice }
    }

    /// Gehört [device] zum eigenen Konto (und ist nicht dieses Gerät)?
    func callIsOwnDevice(_ device: String) -> Bool {
        device != myDevice && callAccount(device) == myKey
    }

    /// Gruppe für einen Gruppenanruf: anrufbar sind Mitglieder ohne mich und ohne anonyme (callableMembers der App).
    func callGroup(_ id: String) -> CallGroup? {
        guard let g = store.group(id), !g.placeholder else { return nil }
        var callable = [String]()
        var names = [String: String]()
        for m in store.groupMembers(id) where m.key != myKey && !m.anonymous {
            callable.append(m.key)
            names[m.key] = store.contact(m.key)?.displayName ?? (m.name.isEmpty ? String(m.key.prefix(8)) : m.name)
        }
        return CallGroup(name: g.name.isEmpty ? "Gruppe" : g.name, active: g.active, callsOff: g.callsOff, callable: callable, names: names)
    }

    /// Gruppenanruf in [chat] möglich (Knöpfe im Chat)? Mitglied, Anrufe nicht ausgeschaltet, jemand zum Anrufen da.
    public func groupCallsAvailable(_ chat: String) -> Bool {
        guard let g = callGroup(chat) else { return false }
        return g.active && !g.callsOff && !g.callable.isEmpty
    }

    // ---------------------------------------------------------------- Videoqualität

    static let videoQualitySetting = "call.videoQuality"

    /// Videoqualität der Anrufe (VideoProfile.low/medium/high; Standard mittel).
    public func callVideoQuality() -> Int {
        store.setting(Messenger.videoQualitySetting).flatMap(Int.init).map(VideoProfile.index) ?? VideoProfile.medium
    }

    public func setCallVideoQuality(_ quality: Int) async {
        let q = VideoProfile.index(quality)
        store.setSetting(Messenger.videoQualitySetting, q == VideoProfile.medium ? nil : String(q))
        await callRuntime.manager.setVideoQuality(q)
    }

    /// Anrufliste, neueste zuerst.
    public func callLog(limit: Int = 300) -> [CallLogEntry] { store.calls(limit: limit) }

    /// Einträge aus der Anrufliste löschen (der Hinweis im Chat bleibt, wie in der App).
    public func deleteCalls(_ ids: [String]) {
        store.deleteCalls(ids)
        syncCallDelete(ids)
    }

    /// „Anrufliste löschen“ (mit Rückfrage in der Oberfläche): alles bis zum jüngsten Anruf.
    public func clearCallLog() {
        store.clearCalls()
        syncCallDelete([], upTo: store.callsClearedUpTo())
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
