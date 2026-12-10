import Foundation

/// Anrufe mit mehreren Geräten je Konto (CallManager.kt, Mehrgeräte Phase 6, Hello.FEATURE_DEVICE_CALLS).
///
/// - Geräte anderer Konten: Es klingelt auf jedem verbundenen Gerät des Kontos, das Mehrgeräte-Anrufe versteht, und immer auf
///   dem Konto selbst (D0 = A, auch bei älteren Versionen); schlafende werden je Gerät geweckt. Das erste ACCEPT gewinnt, die
///   übrigen bekommen END „anderswo angenommen“; Ablehnen auf einem Gerät beendet überall, besetzt ist das ganze Konto.
/// - Eigene Geräte melden einander ihren Anrufstand (DEVICE_STATE: frei, telefoniert, abgelehnt). Telefoniert eins, bekommen
///   neue Anrufe auf allen „besetzt“; nimmt eins an bzw. lehnt ab, verstummen die anderen auch ohne den Anrufer.
/// - Gruppenanrufe: Je Konto tritt ein Gerät bei; wer einlädt, lädt alle passenden Geräte ein und lässt die übrigen verstummen,
///   sobald eins antwortet. Zweitgeräte anderer Konten nur, wenn alle Mitglieder es verstehen ([groupFanOut]).
/// - Ein Zweitgerät erreicht ältere Gegenüber nicht (für sie riefe ein Unbekannter an): klarer Hinweis statt Anruf.
extension CallManager {
    /// Ein telefonierendes eigenes Gerät meldet sich so oft; ohne Meldung gilt es nach [ownBusyTtl] als frei.
    static let ownRefresh: TimeInterval = 60
    static let ownBusyTtl: TimeInterval = 150
    /// So lange auf die Liste eines Kontos warten, dessen Zweitgerät sich eben gemeldet hat.
    static let accountWait: TimeInterval = 3
    static let accountPoll: TimeInterval = 0.1

    // ---------------------------------------------------------------- Konto und Gerät

    /// Mein Konto, wie Kontakte und Gruppen es kennen – auf dem Hauptgerät derselbe Schlüssel wie dieses Gerät ([myKey]).
    var myAccount: String { host?.myKey ?? myKey }

    /// Versteht [account] Mehrgeräte-Anrufe? Laut gespeicherten Fähigkeiten des Kontos oder eines seiner Geräte.
    func capable(_ account: String) async -> Bool {
        await host?.callCapable(account) ?? false
    }

    /// Gruppenanruf mit Zweitgeräten anderer Konten? Auf einem Zweitgerät immer (es ist selbst eins), sonst nur, wenn alle es
    /// verstehen – ältere Versionen kennen Zweitgeräte nicht.
    func fanOutFor(_ members: some Collection<String>) async -> Bool {
        if myKey != myAccount { return true }
        for m in members where await !capable(m) { return false }
        return true
    }

    /// Geräte von [account], die Anrufe annehmen können (das Konto zuerst, ohne Computer).
    func callDevicesOf(_ account: String) async -> [String] {
        await host?.callDevices(account) ?? [account]
    }

    /// Verbundene Geräte von [account], auf denen ein Anruf klingeln darf: das Konto selbst und Zweitgeräte, die es verstehen.
    func ringTargets(_ account: String) async -> [String] {
        var out = [String]()
        for d in await callDevicesOf(account) where await engine.hasLink(d) {
            if d == account {
                out.append(d)
            } else if await supportsDeviceCalls(d) {
                out.append(d)
            }
        }
        return out
    }

    /// Schlafende Geräte von [account] zum Wecken – Zweitgeräte nur, wenn das Konto Mehrgeräte-Anrufe versteht.
    func wakeTargets(_ account: String) async -> [String] {
        var out = [String]()
        var capable: Bool?
        for d in await callDevicesOf(account) where await !engine.hasLink(d) {
            guard await host?.callPushEndpoint(d) != nil else { continue }
            if d != account {
                if capable == nil { capable = await self.capable(account) }
                guard capable == true else { continue }
            }
            out.append(d)
        }
        return out
    }

    /// Gerät [device] per Push wecken (wo eine Push-Adresse bekannt ist).
    func wake(_ device: String) async {
        guard let push = await host?.callPushEndpoint(device) else { return }
        Task.detached { await CallWake.post(push) }
    }

    /// Gruppenanruf: Geräte von [account], die in Frage kommen – nicht verbundene vielleicht, verbundene, wenn sie es verstehen.
    func candidates(_ account: String) async -> [String] {
        guard groupFanOut else { return [account] }
        var out = [String]()
        for d in await callDevicesOf(account) {
            let linked = await engine.hasLink(d)
            if d == account || !linked {
                out.append(d)
            } else if await supportsDeviceCalls(d) {
                out.append(d)
            }
        }
        return out
    }

    /// Konto hinter [device]. Nennt sich ein Gerät Zweitgerät eines Kontos, dessen Liste noch unterwegs ist (eben erst
    /// verbunden), kurz warten – sonst klingelte es als Unbekannter.
    func accountFor(_ device: String) async -> String {
        var account = await accountOf(device)
        guard account == device, await host?.callClaimsAccount(device) == true else { return account }
        let deadline = Date().addingTimeInterval(CallManager.accountWait)
        while account == device && Date() < deadline {
            try? await Task.sleep(nanoseconds: UInt64(CallManager.accountPoll * 1_000_000_000))
            account = await accountOf(device)
        }
        return account
    }

    // ---------------------------------------------------------------- Eigene Geräte

    /// Andere eigene Geräte (ohne dieses) – mit nur einem Gerät keine.
    func ownDevices() async -> [String] {
        await host?.callOwnDevices() ?? []
    }

    func isOwnDevice(_ device: String) async -> Bool {
        await host?.callIsOwnDevice(device) ?? false
    }

    /// Telefoniert ein anderes eigenes Gerät (in einem anderen Anruf als [callId])? Dann ist das ganze Konto besetzt.
    func accountBusy(_ callId: String?) -> Bool {
        let now = Date()
        return ownBusy.values.contains { now.timeIntervalSince($0.at) < CallManager.ownBusyTtl && $0.callId != callId }
    }

    /// Ein anderes eigenes Gerät ist schon in diesem Anruf (angenommen bzw. beigetreten).
    func ownDeviceIn(_ callId: String) -> Bool {
        let now = Date()
        return ownBusy.values.contains { now.timeIntervalSince($0.at) < CallManager.ownBusyTtl && $0.callId == callId }
    }

    func deviceState(_ callId: String?) -> CallSignal {
        CallSignal(callId: callId ?? "", type: CallSignal.deviceState, reason: callId != nil ? CallSignal.deviceBusy : CallSignal.deviceIdle)
    }

    /// Eigenen Anrufstand an die anderen eigenen Geräte: telefoniert (ab dem Wählen bzw. Annehmen) oder frei. Solange ein
    /// Anruf läuft, alle [ownRefresh] erneut – so erfährt es auch ein Gerät, dessen Verbindung kurz hing.
    func announceOwn() async {
        let active = state.flatMap { $0.phase != .incoming && $0.phase != .ended ? $0.callId : nil }
        guard active != announced else { return }
        announced = active
        announceTask?.cancel()
        announceTask = nil
        let others = await ownDevices()
        guard !others.isEmpty else { return }
        let signal = deviceState(active)
        for d in others { await send(d, signal) }
        guard active != nil else { return }
        announceTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(CallManager.ownRefresh * 1_000_000_000))
                guard !Task.isCancelled, let self else { return }
                for d in await self.ownDevices() { await self.send(d, signal) }
            }
        }
    }

    /// Anrufstand eines anderen eigenen Geräts (CallSignal.DEVICE_STATE).
    func onDeviceState(_ device: String, _ signal: CallSignal) async {
        guard await isOwnDevice(device) else { return }
        switch signal.reason {
        case CallSignal.deviceBusy:
            let fresh = ownBusy[device]?.callId != signal.callId
            ownBusy[device] = (signal.callId, Date())
            // „Gruppenanruf läuft · Beitreten“ gilt nicht, solange ein eigenes Gerät drin ist.
            let before = ongoing.count
            ongoing = ongoing.filter { $0.value.callId != signal.callId }
            if ongoing.count != before { ongoingObserver?(ongoing) }
            let s = state
            let here = s.map { $0.callId == signal.callId && $0.phase != .ended } ?? false
            if fresh && !signal.callId.isEmpty && !here { await joinedLater(signal.callId, elsewhere: true) }
            guard let s, here else { return }
            if s.phase == .incoming {
                // Ein anderes eigenes Gerät hat angenommen bzw. ist beigetreten: hier verstummen.
                await finishElsewhere(s)
            } else if s.group && device < myKey {
                // Zwei eigene Geräte zugleich im selben Gruppenanruf: das mit dem größeren Schlüssel geht (beide entscheiden gleich).
                log.info("Gruppenanruf \(s.callId.prefix(8), privacy: .public) läuft schon auf einem anderen eigenen Gerät – verlasse ihn hier")
                await sendToGroup(CallSignal(callId: s.callId, type: CallSignal.leave, groupId: s.groupId), everyone: true)
                await finishElsewhere(s)
            }
        case CallSignal.deviceDeclined:
            if let s = state, s.callId == signal.callId, s.phase == .incoming { await finish(.declined, .declinedElsewhere) }
        default:
            ownBusy[device] = nil
        }
    }

    /// Verbindungen geändert: Ein eigenes Gerät ist neu da (es erfährt gleich den eigenen Stand) bzw. weg (gilt dann als frei).
    func ownLinksChanged(_ keys: Set<String>) async {
        var own = Set<String>()
        for k in keys where await isOwnDevice(k) { own.insert(k) }
        let fresh = own.subtracting(ownLinked)
        let gone = ownLinked.subtracting(own)
        ownLinked = own
        if let announced {
            for d in fresh { await send(d, deviceState(announced)) }
        }
        for d in gone { ownBusy[d] = nil }
    }

    /// Ein anderes eigenes Gerät hat angenommen bzw. ist beigetreten – hier ohne „verpasst“ zu Ende.
    func finishElsewhere(_ s: CallState) async {
        await finish(.completed, s.group ? .joinedElsewhere : .answeredElsewhere, elsewhere: true)
    }

    // ---------------------------------------------------------------- Gruppenanrufe

    /// Wer einlädt: Ein Gerät von [account] hat geantwortet – die anderen eingeladenen Geräte des Kontos verstummen mit
    /// [reason] (angenommen, abgelehnt, besetzt). Ältere Versionen bekommen keine solchen Einladungen.
    func silenceOthers(_ account: String, _ device: String, _ reason: Int) async {
        guard let s = state else { return }
        let others = (invitedDevices[account] ?? []).filter { $0 != device }
        guard !others.isEmpty else { return }
        invitedDevices[account] = [device]
        for d in others.sorted() { await send(d, CallSignal(callId: s.callId, type: CallSignal.end, reason: reason, groupId: s.groupId)) }
    }
}
