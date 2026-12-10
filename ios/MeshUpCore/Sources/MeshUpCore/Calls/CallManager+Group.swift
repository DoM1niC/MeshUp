import Foundation

/// Gruppenanrufe (CallManager.kt: startGroupCall … forgetOngoing): Wer anruft, lädt Mitglieder ein (INVITE mit groupId); wer
/// annimmt bzw. beitritt, meldet sich bei allen (JOIN), und wer schon drin ist, antwortet mit PRESENT samt seiner Liste. Jeder
/// schickt Ton und Bild an jeden (höchstens 8 Teilnehmer, Video bis 4). Teilnehmer sind Konten: Je Konto tritt ein Gerät bei;
/// wer einlädt, lädt alle passenden Geräte ein ([candidates]) und lässt die übrigen verstummen, sobald eins antwortet
/// ([silenceOthers]) – Zweitgeräte anderer Konten nur, wenn alle Mitglieder Mehrgeräte-Anrufe verstehen ([groupFanOut]).
/// Eigene Geräte nehmen nie gemeinsam teil (DEVICE_STATE, CallManager+Devices.swift). Anonyme Mitglieder (Pseudonyme) und
/// Gruppen mit ausgeschalteten Anrufen bleiben außen vor.
extension CallManager {
    static let confirmTimeoutMs: Int64 = 20_000
    static let groupTick: TimeInterval = 1
    /// Alle 30 Takte ein Lebenszeichen (PRESENT) an Mitglieder außerhalb des Anrufs – für „Gruppenanruf läuft“.
    static let heartbeatTicks = 30
    /// Fremde Gruppenanrufe ohne Lebenszeichen fallen nach 75 s aus der Liste (ONGOING_TTL_MS, +1 s Spielraum).
    static let ongoingTtlMs: Int64 = 75_000
    static let ongoingSlack: TimeInterval = 1

    // ---------------------------------------------------------------- Bedienung

    /// Gruppenanruf in [groupId] beginnen: ruft [members] an (nil = alle, die man anrufen kann). Liefert die Anruf-ID.
    public func startGroupCall(_ groupId: String, members: [String]? = nil, video: Bool = false) async throws -> String {
        guard state == nil else { throw CallStartError.alreadyInCall }
        if accountBusy(nil) { throw CallStartError.otherDevice }
        guard let host, let group = await host.callGroup(groupId), group.active else { throw CallStartError.groupNotMember }
        // Gruppenanrufe aus (nur Admins schalten es um): niemand startet hier einen – auch Admins nicht.
        if group.callsOff { throw CallStartError.groupCallsOff }
        let all = group.callable
        let selected = members.map { m in all.filter { m.contains($0) } } ?? all
        if selected.isEmpty { throw CallStartError.groupEmpty }
        if selected.count > CallLimits.maxGroupCall - 1 { throw CallStartError.groupTooMany }
        if video && selected.count > CallLimits.maxGroupVideo - 1 { throw CallStartError.groupVideoTooMany }
        // Zweitgerät: Ältere Mitglieder kennen es nicht – Gruppenanrufe mit ihnen gehen nur vom Hauptgerät.
        if myKey != myAccount {
            for m in selected where await !capable(m) { throw CallStartError.groupOlderPeer }
        }
        let fanOut = await fanOutFor(all)
        guard state == nil else { throw CallStartError.alreadyInCall }
        let callId = UUID().uuidString.lowercased()
        resetCall()
        var r = GroupRoster()
        for m in selected { r.invite(m) }
        roster = r
        groupMembers = Set(all)
        groupFanOut = fanOut
        myInvites.formUnion(selected)
        names = group.names
        var s = CallState(callId: callId, peerKey: myAccount, name: group.name, outgoing: true, phase: .calling, startedAt: Store.now())
        s.groupId = groupId
        s.video = video
        s.cameraOn = video
        state = s
        startWatch()
        await publishGroup()
        await changed()
        await sendInvites()
        startGroupLoop()
        events?(.missedCleared(chat: groupId))
        log.info("Gruppenanruf \(callId.prefix(8), privacy: .public) in \(groupId.prefix(8), privacy: .public) mit \(selected.count) Eingeladenen\(fanOut ? " (alle Geräte)" : "", privacy: .public)")
        return callId
    }

    /// Einem laufenden Gruppenanruf beitreten ([ongoingGroupCalls]). Liefert die Anruf-ID.
    public func joinGroupCall(_ groupId: String) async throws -> String {
        guard state == nil else { throw CallStartError.alreadyInCall }
        if accountBusy(nil) { throw CallStartError.otherDevice }
        guard let found = ongoing[groupId] else { throw CallStartError.groupOver }
        guard let host, let group = await host.callGroup(groupId), group.active else { throw CallStartError.groupNotMember }
        if myKey != myAccount {
            for p in found.participants where p != myAccount {
                if await !capable(p) { throw CallStartError.groupOlderPeer }
            }
        }
        let fanOut = await fanOutFor(group.callable)
        guard state == nil else { throw CallStartError.alreadyInCall }
        resetCall()
        var r = GroupRoster()
        for p in found.participants where p != myAccount { r.hint(p) }
        roster = r
        groupMembers = Set(group.callable)
        groupFanOut = fanOut
        names = group.names
        ongoing[groupId] = nil
        ongoingObserver?(ongoing)
        var s = CallState(callId: found.callId, peerKey: myAccount, name: group.name, outgoing: false, phase: .connected, startedAt: Store.now())
        s.connectedAt = Date()
        s.groupId = groupId
        s.video = found.video
        s.cameraOn = found.video
        state = s
        startWatch()
        await sendToGroup(joinSignal(s), everyone: true)
        startGroupMedia()
        await publishGroup()
        await changed()
        startGroupLoop()
        events?(.missedCleared(chat: groupId))
        // Klingelte er vorhin hier unbeantwortet: in Anrufliste und Chat gleich nicht mehr verpasst.
        await joinedLater(found.callId, elsewhere: false)
        log.info("Gruppenanruf \(found.callId.prefix(8), privacy: .public) beigetreten")
        return found.callId
    }

    /// Im laufenden Gruppenanruf weitere Mitglieder anrufen bzw. die erneut, die aufgelegt, abgelehnt oder nicht abgenommen
    /// haben – von jedem Teilnehmer aus. Die Einladung trägt „again“: Es klingelt auch bei dem, der schon gegangen ist.
    public func inviteToGroupCall(_ accounts: [String]) async throws {
        guard let s = state, let groupId = s.groupId, inGroupCall(s), let host, let group = await host.callGroup(groupId) else {
            throw CallStartError.groupOver
        }
        guard state?.callId == s.callId, let r0 = roster else { throw CallStartError.groupOver }
        var wanted = [String]()
        for a in accounts where group.callable.contains(a) && !wanted.contains(a) && !(r0.state(a)?.inOrRinging ?? false) { wanted.append(a) }
        if wanted.isEmpty { return }
        let taken = r0.states().filter { $0.state.inOrRinging }.count
        if taken + wanted.count + 1 > CallLimits.maxGroupCall { throw CallStartError.groupTooMany }
        if s.video && taken + wanted.count + 1 > CallLimits.maxGroupVideo { throw CallStartError.groupVideoTooMany }
        // Zweitgerät: Ältere Mitglieder kennen es nicht (wie beim Start).
        if myKey != myAccount {
            for a in wanted where await !capable(a) { throw CallStartError.groupOlderPeer }
        }
        let fanOut = await fanOutFor(group.callable)
        guard state?.callId == s.callId, var r = roster else { throw CallStartError.groupOver }
        groupMembers = Set(group.callable)
        groupFanOut = fanOut
        for (k, v) in group.names where names[k] == nil { names[k] = v }
        for a in wanted {
            r.invite(a, again: true)
            myInvites.insert(a)
            reinvites.insert(a)
            // Frisch klingeln: Geräte, die schon eine Einladung hatten bzw. geweckt wurden, bekommen eine neue.
            if let sent = invitedDevices.removeValue(forKey: a) { invitesSent.subtract(sent) }
            for d in await candidates(a) {
                invitesSent.remove(d)
                woken.remove(d)
            }
        }
        roster = r
        await publishGroup()
        await sendInvites()
        log.info("Gruppenanruf \(s.callId.prefix(8), privacy: .public): \(wanted.count) nachträglich eingeladen")
    }

    /// Mitglieder der Gruppe des laufenden Anrufs (ohne mich und Pseudonyme) – zum Einladen; wie sie gerade im Anruf stehen,
    /// sagt [CallState.participants].
    public func groupCallMembers() async -> [GroupCallMember] {
        guard let groupId = state?.groupId, let group = await host?.callGroup(groupId) else { return [] }
        return group.callable.map { GroupCallMember(key: $0, name: group.names[$0] ?? String($0.prefix(8))) }
    }

    /// Laufende Gruppenanrufe in meinen Gruppen, an denen ich gerade nicht teilnehme (Gruppe → Anruf) – sofort und bei jeder Änderung.
    public func setOngoingObserver(_ f: @escaping @Sendable ([String: OngoingGroupCall]) -> Void) {
        ongoingObserver = f
        f(ongoing)
    }

    public var ongoingGroupCalls: [String: OngoingGroupCall] { ongoing }

    func acceptGroup(_ s: CallState) async {
        timeoutTask?.cancel()
        timeoutTask = nil
        await update {
            $0.phase = .connected
            $0.connectedAt = Date()
        }
        guard let s = state else { return }
        await sendToGroup(joinSignal(s), everyone: true)
        startGroupMedia()
        await publishGroup()
        log.info("Gruppenanruf \(s.callId.prefix(8), privacy: .public) angenommen")
    }

    /// Bin ich in diesem Gruppenanruf (nicht nur angeklingelt)?
    func inGroupCall(_ s: CallState) -> Bool { s.group && s.phase != .incoming && s.phase != .ended }

    func resetGroup() {
        roster = nil
        groupMembers = []
        invitesSent = []
        woken = []
        groupDevices = [:]
        invitedDevices = [:]
        groupFanOut = false
        myInvites = []
        reinvites = []
        groupTicks = 0
        names = [:]
        cameras = [:]
        upgraders = []
        heldPeers = []
        audioAccounts = []
        groupTask?.cancel()
        groupTask = nil
        groupToneTask?.cancel()
        groupToneTask = nil
    }

    private func startGroupMedia() {
        guard let s = state else { return }
        media.setHeld(s.held)
        media.setMuted(s.muted)
        media.setActive(true)
    }

    // ---------------------------------------------------------------- Geräte

    /// Über welche Geräte [account] im Gruppenanruf erreichbar ist: die, mit denen es im Anruf ist, sonst alle, die in Frage
    /// kommen ([candidates]).
    func devicesFor(_ account: String) async -> Set<String> {
        if let d = groupDevices[account], !d.isEmpty { return d }
        return Set(await candidates(account))
    }

    func sendToAccount(_ account: String, _ signal: CallSignal) async {
        for d in await devicesFor(account) { await send(d, signal) }
    }

    /// [device] spricht für [account] im Gruppenanruf (JOIN, PRESENT).
    private func joinedFrom(_ account: String, _ device: String) {
        groupDevices[account, default: []].insert(device)
        roster?.joined(account)
    }

    /// [device] hat den Gruppenanruf verlassen; true = für [account] ist niemand mehr drin.
    private func leftFrom(_ account: String, _ device: String) -> Bool {
        var rest = groupDevices[account] ?? []
        rest.remove(device)
        groupDevices[account] = rest.isEmpty ? nil : rest
        return rest.isEmpty
    }

    /// Ton und Bild an die Geräte aller, die im Anruf sind.
    func refreshGroupTargets() async {
        guard let s = state, s.group else { return }
        var list = [CallMedia.Target]()
        for account in audioAccounts {
            for d in await devicesFor(account) {
                let best = await engine.bestLink(to: d)
                list.append(CallMedia.Target(device: d, account: account, link: best?.link, kind: best?.kind))
            }
        }
        if !media.setTargets(list).isEmpty && s.connectedAt != nil { media.newPath() }
    }

    // ---------------------------------------------------------------- Senden

    /// Signal an die Gruppe: an alle, mit denen etwas läuft, und mit [everyone] auch an alle übrigen erreichbaren Mitglieder
    /// (die sehen dann, dass ein Anruf läuft bzw. vorbei ist).
    func sendToGroup(_ signal: CallSignal, everyone: Bool) async {
        var devices = Set<String>()
        for account in roster?.watched() ?? [] { devices.formUnion(await devicesFor(account)) }
        if everyone {
            for account in groupMembers {
                for d in await devicesFor(account) where await engine.hasLink(d) { devices.insert(d) }
            }
        }
        // Nie an eigene Geräte – die verständigen sich über DEVICE_STATE.
        for d in devices where d != myKey {
            if await accountOf(d) != myAccount { await send(d, signal) }
        }
    }

    private func presentSignal(_ s: CallState) -> CallSignal {
        CallSignal(callId: s.callId, type: CallSignal.present, video: s.video, groupId: s.groupId,
                   members: Array(roster?.audioTargets() ?? []) + [myAccount], camera: cameraAnnounced == true, upgrade: true)
    }

    /// PRESENT an [device] – und halte ich gerade, gleich danach HOLD (PRESENT setzt „gehalten“ dort zurück).
    private func sendPresent(_ device: String, _ s: CallState) async {
        await send(device, presentSignal(s))
        if s.held { await send(device, CallSignal(callId: s.callId, type: CallSignal.hold, groupId: s.groupId)) }
    }

    private func joinSignal(_ s: CallState) -> CallSignal {
        CallSignal(callId: s.callId, type: CallSignal.join, video: s.video, groupId: s.groupId, camera: cameraAnnounced == true, upgrade: true)
    }

    /// Einladungen an alle, die noch keine haben und jetzt erreichbar sind; wer nicht verbunden ist, wird per Push geweckt. Je
    /// Konto an jedes passende Gerät ([candidates]).
    func sendInvites() async {
        guard let s = state, let r = roster, inGroupCall(s) else { return }
        let joined = r.audioTargets()
        // Wer angerufen hat, lädt alle ein; wer beigetreten ist, nur die, die er selbst nachträglich eingeladen hat.
        let pending = r.states().filter { ($0.state == .invited || $0.state == .ringing) && (s.outgoing || myInvites.contains($0.key)) }.map(\.key)
        for account in pending {
            for device in await candidates(account) where !invitesSent.contains(device) {
                if await engine.hasLink(device) {
                    if device != account, await !supportsDeviceCalls(device) { continue }
                    let invite = CallSignal(callId: s.callId, type: CallSignal.invite, video: s.video, groupId: s.groupId,
                                            members: Array(joined) + [myAccount], invited: pending.filter { $0 != account },
                                            again: reinvites.contains(account), upgrade: true)
                    guard await send(device, invite), state?.callId == s.callId else { continue }
                    invitesSent.insert(device)
                    invitedDevices[account, default: []].insert(device)
                } else if !woken.contains(device), await host?.callPushEndpoint(device) != nil {
                    woken.insert(device)
                    await wake(device)
                }
            }
        }
    }

    /// Jede Sekunde: Fristen, Einladungen, Ende; alle 30 s ein Lebenszeichen an Mitglieder außerhalb des Anrufs.
    func startGroupLoop() {
        groupTask?.cancel()
        groupTicks = 0
        groupTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(CallManager.groupTick * 1_000_000_000))
                guard !Task.isCancelled, let self, await self.groupTick() else { return }
            }
        }
    }

    private func groupTick() async -> Bool {
        guard let s = state, roster != nil, s.group, s.phase != .ended else { return false }
        let ring = Int64(CallManager.ringTimeout * 1000)
        let grace = Int64(CallManager.reconnectGrace * 1000)
        if roster?.expire(ringMs: ring, confirmMs: CallManager.confirmTimeoutMs, graceMs: grace) == true { await publishGroup() }
        await sendInvites()
        if inGroupCall(s), let r = roster {
            groupTicks += 1
            if groupTicks % CallManager.heartbeatTicks == 0 {
                let present = presentSignal(s)
                for account in groupMembers where r.state(account) != .joined && r.state(account) != .reconnecting {
                    for d in await devicesFor(account) where await engine.hasLink(d) { await send(d, present) }
                }
            }
        }
        await checkGroupEnd()
        return true
    }

    /// Teilnehmerliste, Tonziele und Phase nach einer Änderung im Roster.
    func publishGroup() async {
        guard let s0 = state, roster != nil, s0.group, s0.phase != .ended else { return }
        // Namen, die noch fehlen (etwa wer über PRESENT dazukam).
        if let groupId = s0.groupId, let r = roster, r.keys.contains(where: { names[$0] == nil }), let host {
            let group = await host.callGroup(groupId)
            for k in r.keys where names[k] == nil {
                if let n = group?.names[k] { names[k] = n } else { names[k] = await host.callName(k) }
            }
        }
        guard let s = state, s.callId == s0.callId, let r = roster, s.phase != .ended else { return }
        let targets = inGroupCall(s) ? r.audioTargets() : []
        // Wer gegangen ist, braucht keinen Jitterpuffer und kein Bild mehr.
        for gone in audioAccounts.subtracting(targets) { media.removeParticipant(gone) }
        let newcomers = targets.subtracting(audioAccounts)
        audioAccounts = targets
        heldPeers.formIntersection(targets)
        let participants = r.states().map { e in
            CallParticipant(key: e.key, name: names[e.key] ?? String(e.key.prefix(8)), state: e.state,
                            camera: s.video && cameras[e.key] == true, upgrade: upgraders.contains(e.key), held: heldPeers.contains(e.key))
        }
        var phase = s.phase
        var connectedAt = s.connectedAt
        if s.outgoing && connectedAt == nil && inGroupCall(s) {
            if r.anyActive() {
                // Der Erste hat angenommen: Jetzt läuft das Gespräch.
                phase = .connected
                connectedAt = Date()
            } else if participants.contains(where: { $0.state == .ringing }) {
                phase = .ringing
            }
        }
        if connectedAt != nil && inGroupCall(s) {
            phase = !r.anyJoined() && r.anyActive() ? .reconnecting : .connected
        }
        let started = s.connectedAt == nil && connectedAt != nil
        await update {
            $0.participants = participants
            $0.phase = phase
            $0.connectedAt = connectedAt
        }
        if started {
            log.info("Gruppenanruf \(s.callId.prefix(8), privacy: .public) verbunden")
            startGroupMedia()
        }
        await refreshGroupTargets()
        // Neu im Gespräch: Läuft mein Bild schon bzw. halte ich, erfahren sie es gleich – mein JOIN bzw. VIDEO_ON kann vor
        // ihnen rausgegangen sein.
        if let cur = state, cur.callId == s.callId {
            for n in newcomers {
                if cur.video && cameraAnnounced == true { await sendToAccount(n, CallSignal(callId: cur.callId, type: CallSignal.videoOn, groupId: cur.groupId)) }
                if cur.held { await sendToAccount(n, CallSignal(callId: cur.callId, type: CallSignal.hold, groupId: cur.groupId)) }
            }
        }
        groupReconnectTone(phase == .reconnecting)
    }

    /// Alle anderen sind gerade weg: nach 2 s ein kurzer Ton alle 2,5 s, bis jemand wieder da ist.
    private func groupReconnectTone(_ on: Bool) {
        guard on else {
            groupToneTask?.cancel()
            groupToneTask = nil
            return
        }
        guard groupToneTask == nil else { return }
        groupToneTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(CallManager.reconnectToneAfter * 1_000_000_000))
            while !Task.isCancelled {
                guard let self, await self.state?.phase == .reconnecting else { return }
                if await self.state?.held == false { await self.beep() }
                try? await Task.sleep(nanoseconds: UInt64(CallManager.reconnectToneInterval * 1_000_000_000))
            }
        }
    }

    /// Niemand mehr da (und es klingelt nirgends) → Anruf vorbei.
    func checkGroupEnd() async {
        guard let s = state, let r = roster, s.group, s.phase != .ended else { return }
        if s.phase == .incoming {
            // Alle, die drin waren, sind weg: Es klingelt nicht mehr.
            if !r.anyActive() && !r.states().contains(where: { $0.state == .connecting }) { await finish(.missed, .missed) }
            return
        }
        if r.anyActive() || r.anyPending() { return }
        if s.connectedAt == nil {
            await finish(.missed, .nobodyAnswered)
        } else if r.states().contains(where: { $0.state == .left }) {
            await finish(.completed, .everyoneLeft)
        } else {
            await finish(.completed, .groupOver)
        }
    }

    // ---------------------------------------------------------------- Eingang

    func handleGroupSignal(_ device: String, _ signal: CallSignal) async {
        guard let groupId = signal.groupId, let host else { return }
        // Teilnehmer sind Konten: Signale eines Zweitgeräts gelten für sein Konto.
        let arrivalType = [CallSignal.invite, CallSignal.join, CallSignal.present].contains(signal.type)
        let account = arrivalType ? await accountFor(device) : await accountOf(device)
        // Eigene Geräte nehmen nie gemeinsam an einem Gruppenanruf teil – sie verständigen sich über DEVICE_STATE.
        if account == myAccount || device == myKey { return }
        let s = state
        let mine = s != nil && s?.callId == signal.callId && s?.groupId == groupId && s?.phase != .ended
        // Nur von Mitgliedern; die des laufenden Anrufs sind bekannt, sonst nachsehen.
        let group = mine ? nil : await host.callGroup(groupId)
        let member = mine ? groupMembers.contains(account) : group?.callable.contains(account) == true
        guard member else {
            log.warning("Gruppenanruf-Signal von Nicht-Mitglied \(device.prefix(8), privacy: .public) ignoriert")
            return
        }
        let arrival = [CallSignal.invite, CallSignal.join, CallSignal.present].contains(signal.type)
        // Gruppenanrufe aus: Neue Anrufe klingeln nicht, kein verpasster Anruf, kein „läuft“-Hinweis (LEAVE räumt einen von
        // vorher weiterhin ab). Einen Anruf, in dem ich schon bin, lässt das Umschalten weiterlaufen.
        if !mine && arrival && group?.callsOff == true {
            if signal.type == CallSignal.invite { log.info("Gruppenanruf \(signal.callId.prefix(8), privacy: .public) ignoriert: Gruppenanrufe aus") }
            return
        }
        switch signal.type {
        case CallSignal.invite:
            noteOngoing(groupId, signal.callId, (signal.members ?? []) + [account], video: signal.video)
            // Ausdrücklich erneut eingeladen: Verlassen bzw. Abgelehnt von vorhin gilt nicht mehr – es klingelt wieder.
            if signal.again && !mine {
                leftGroupCalls.removeAll { $0 == signal.callId }
                setEnded(signal.callId, nil)
            }
            if mine, let s {
                if s.phase == .incoming {
                    await send(device, CallSignal(callId: signal.callId, type: CallSignal.ringing, groupId: groupId))
                } else {
                    if signal.upgrade { upgraders.insert(account) }
                    joinedFrom(account, device)
                    await sendPresent(device, s)
                    await publishGroup()
                }
            } else if leftGroupCalls.contains(signal.callId) {
                await send(device, CallSignal(callId: signal.callId, type: CallSignal.leave, groupId: groupId))
            } else if let status = endedStatus(signal.callId) {
                if status == .declined {
                    await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined, groupId: groupId))
                }
            } else if ownDeviceIn(signal.callId) {
                // Ein anderes eigenes Gerät ist schon drin – hier nicht klingeln.
            } else if state != nil || accountBusy(signal.callId) {
                await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy, groupId: groupId))
                await logMissedGroup(account, groupId, signal.callId, video: signal.video)
            } else if let group {
                await ringGroup(device, account, groupId, group, signal)
            }
        case CallSignal.ringing:
            if mine {
                roster?.ringing(account)
                await publishGroup()
            }
        case CallSignal.join:
            noteOngoing(groupId, signal.callId, [account], video: signal.video)
            guard mine, let s else { return }
            cameras[account] = signal.camera
            if signal.upgrade { upgraders.insert(account) }
            joinedFrom(account, device)
            await silenceOthers(account, device, CallSignal.reasonElsewhere)
            // Neu bzw. wieder beigetreten: Ein HOLD von vorher gilt nicht mehr, Ton und Bild zählen bei ihm ab 0.
            heldPeers.remove(account)
            media.senderRestarted(account)
            if inGroupCall(s) { await sendPresent(device, s) }
            await publishGroup()
            // Wer mit Bild beitritt, macht aus meinem Sprachanruf einen Videoanruf (er hat die Kamera eingeschaltet).
            if signal.video { await switchGroupToVideo(camera: false) }
        case CallSignal.present:
            noteOngoing(groupId, signal.callId, (signal.members ?? []) + [account], video: signal.video)
            if mine {
                cameras[account] = signal.camera
                if signal.upgrade { upgraders.insert(account) }
                joinedFrom(account, device)
                await silenceOthers(account, device, CallSignal.reasonElsewhere)
                // Wer noch hält, schickt gleich danach HOLD – ein UNHOLD kann verloren gegangen sein.
                heldPeers.remove(account)
                for m in signal.members ?? [] where m != myAccount && m != account && groupMembers.contains(m) { roster?.hint(m) }
                await publishGroup()
                // Der Anruf läuft bei den anderen schon mit Bild: hier auch.
                if signal.video { await switchGroupToVideo(camera: false) }
            } else if leftGroupCalls.contains(signal.callId) {
                // Ich war drin und bin gegangen – das LEAVE ging wohl verloren.
                await send(device, CallSignal(callId: signal.callId, type: CallSignal.leave, groupId: groupId))
            }
        case CallSignal.leave:
            // Ein Konto ist erst draußen, wenn keins seiner Geräte mehr drin ist.
            let gone = !mine || leftFrom(account, device)
            if gone { forgetOngoing(groupId, signal.callId, account) }
            if mine {
                if gone {
                    roster?.left(account)
                    heldPeers.remove(account)
                }
                await publishGroup()
                await checkGroupEnd()
            }
        case CallSignal.reject:
            if mine {
                if groupDevices[account]?.isEmpty ?? true {
                    let busy = signal.reason == CallSignal.reasonBusy
                    roster?.rejected(account, busy: busy)
                    // Abgelehnt bzw. besetzt gilt fürs ganze Konto: Seine anderen Geräte verstummen.
                    await silenceOthers(account, device, busy ? CallSignal.reasonBusy : CallSignal.reasonDeclinedElsewhere)
                }
                await publishGroup()
                await checkGroupEnd()
            }
        case CallSignal.end:
            // Mehrgeräte: Wer einlädt, sagt den übrigen Geräten eines Kontos, dass eins geantwortet hat.
            if mine, let s, s.phase == .incoming, account == s.peerKey {
                switch signal.reason {
                case CallSignal.reasonElsewhere: await finishElsewhere(s)
                case CallSignal.reasonDeclinedElsewhere: await finish(.declined, .declinedElsewhere)
                case CallSignal.reasonBusy: await finish(.missed, .busyElsewhere)
                default: break
                }
            }
        case CallSignal.videoOn, CallSignal.videoOff:
            guard mine, let s else { return }
            let on = signal.type == CallSignal.videoOn
            // Kamera eines Teilnehmers im Sprachanruf an: ab jetzt ein Gruppen-Videoanruf (ohne Rückfrage, wie bei WhatsApp).
            if on && !s.video { await switchGroupToVideo(camera: false) }
            if state?.video == true {
                cameras[account] = on
                if !on { media.remoteVideoStopped(account) }
                await publishGroup()
            }
        case CallSignal.keyframe:
            if mine { media.requestKeyframe() }
        case CallSignal.videoSlow:
            if mine { media.remoteSlow() }
        case CallSignal.hold, CallSignal.unhold:
            if mine && audioAccounts.contains(account) {
                if signal.type == CallSignal.hold { heldPeers.insert(account) } else { heldPeers.remove(account) }
                await publishGroup()
            }
        default:
            break
        }
    }

    private func ringGroup(_ device: String, _ account: String, _ groupId: String, _ group: CallGroup, _ signal: CallSignal) async {
        guard let host, group.active else { return }
        // Blockiert: still übergehen (wie im Einzelanruf) – er erfährt nicht, ob wir erreichbar sind.
        if await host.callBlocked(account) { return }
        var inviter = group.names[account] ?? ""
        if inviter.isEmpty { inviter = await host.callName(account) }
        let fanOut = await fanOutFor(group.callable)
        // Während der Abfragen kann ein anderer Anruf begonnen haben.
        guard state == nil, !ownDeviceIn(signal.callId) else { return }
        resetCall()
        var r = GroupRoster()
        for m in signal.members ?? [] where m != myAccount && group.callable.contains(m) { r.hint(m) }
        for m in signal.invited ?? [] where m != myAccount && group.callable.contains(m) { r.invite(m) }
        roster = r
        if signal.upgrade { upgraders.insert(account) }
        joinedFrom(account, device)
        groupMembers = Set(group.callable)
        groupFanOut = fanOut
        names = group.names
        if signal.video { cameras[account] = true }
        var s = CallState(callId: signal.callId, peerKey: account, name: group.name, outgoing: false, phase: .incoming, startedAt: Store.now())
        s.groupId = groupId
        s.inviter = inviter
        s.video = signal.video
        s.cameraOn = signal.video
        state = s
        startWatch()
        await publishGroup()
        await changed()
        await send(device, CallSignal(callId: signal.callId, type: CallSignal.ringing, groupId: groupId))
        let callId = signal.callId
        timeoutTask = after(CallManager.incomingRingTimeout) { m in
            if await m.state?.callId == callId, await m.state?.phase == .incoming { await m.finish(.missed, .missed) }
        }
        startGroupLoop()
        log.info("Gruppenanruf \(signal.callId.prefix(8), privacy: .public) von \(account.prefix(8), privacy: .public) in \(groupId.prefix(8), privacy: .public)")
    }

    /// Gruppen-Sprachanruf → Gruppen-Videoanruf ohne Rückfrage: weil ich die Kamera einschalte ([camera]) bzw. ein anderer
    /// Teilnehmer es getan hat. Alle erfahren es per PRESENT mit video; wer nicht teilnimmt, sieht „Gruppen-Videoanruf läuft“.
    func switchGroupToVideo(camera: Bool) async {
        guard let s = state, s.groupId != nil, !s.video, inGroupCall(s) else { return }
        cameraAnnounced = nil
        await update {
            $0.video = true
            $0.cameraOn = camera
        }
        await publishGroup()
        if let cur = state { await sendToGroup(presentSignal(cur), everyone: true) }
        log.info("Gruppenanruf \(s.callId.prefix(8), privacy: .public) läuft jetzt mit Video\(camera ? " (Kamera eingeschaltet)" : "", privacy: .public)")
    }

    /// Gruppenanruf: Verbindung zu einem Gerät eines Teilnehmers weg bzw. (wieder) da.
    func onGroupLinkChanged(_ s: CallState, _ device: String, online: Bool) async {
        guard roster != nil else { return }
        let account = await accountOf(device)
        guard let r = roster, r.keys.contains(account) else { return }
        let inCall = groupDevices[account] ?? []
        // Ein anderes Gerät dieses Kontos ist im Anruf – das hier spielt keine Rolle.
        if !inCall.isEmpty && !inCall.contains(device) { return }
        if !online {
            if inCall.allSatisfy({ !linked.contains($0) }) { roster?.linkLost(account) }
            await publishGroup()
            return
        }
        let before = r.state(account)
        roster?.linkBack(account)
        // Neue Verbindung: Signale nachholen, die mit der alten verloren gingen.
        if inGroupCall(s) && [.joined, .reconnecting, .connecting].contains(before) {
            await sendPresent(device, s)
        } else if before == .invited || before == .ringing {
            invitesSent.remove(device)
        }
        await publishGroup()
        await sendInvites()
    }

    // ---------------------------------------------------------------- Laufende Gruppenanrufe anderer

    private func noteOngoing(_ groupId: String, _ callId: String, _ keys: [String], video: Bool) {
        if state?.callId == callId { return }
        // Ein eigenes Gerät ist drin: kein „Beitreten“ hier.
        if ownDeviceIn(callId) { return }
        let old = ongoing[groupId].flatMap { $0.callId == callId ? $0 : nil }
        var participants = old?.participants ?? []
        participants.formUnion(keys)
        participants.remove(myAccount)
        ongoing[groupId] = OngoingGroupCall(callId: callId, groupId: groupId, participants: participants, seenAt: Store.now(),
                                            video: video || old?.video == true)
        ongoingObserver?(ongoing)
        scheduleOngoingExpiry()
    }

    private func forgetOngoing(_ groupId: String, _ callId: String, _ key: String) {
        guard let old = ongoing[groupId], old.callId == callId else { return }
        var rest = old.participants
        rest.remove(key)
        ongoing[groupId] = rest.isEmpty ? nil : OngoingGroupCall(callId: callId, groupId: groupId, participants: rest, seenAt: old.seenAt, video: old.video)
        ongoingObserver?(ongoing)
    }

    /// Fremde Gruppenanrufe ohne Lebenszeichen vergessen – nur solange es welche gibt: bis zum ersten Ablauf schlafen.
    private func scheduleOngoingExpiry() {
        guard ongoingTask == nil else { return }
        ongoingTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, let wait = await self.expireOngoing() else { return }
                try? await Task.sleep(nanoseconds: UInt64(max(0, wait) * 1_000_000_000))
            }
        }
    }

    /// Abgelaufene entfernen; liefert, wie lange bis zum nächsten Ablauf (nil = keiner mehr).
    private func expireOngoing() -> TimeInterval? {
        let now = Store.now()
        let before = ongoing.count
        ongoing = ongoing.filter { now - $0.value.seenAt < CallManager.ongoingTtlMs }
        if ongoing.count != before { ongoingObserver?(ongoing) }
        guard let first = ongoing.values.map(\.seenAt).min() else {
            ongoingTask = nil
            return nil
        }
        return Double(first + CallManager.ongoingTtlMs - now) / 1000 + CallManager.ongoingSlack
    }

    // ---------------------------------------------------------------- Anrufliste

    /// Besetzt, während ein Gruppenanruf hereinkam: zählt als verpasst.
    private func logMissedGroup(_ account: String, _ groupId: String, _ callId: String, video: Bool) async {
        if endedStatus(callId) != nil { return }
        setEnded(callId, .missed)
        let entry = CallLogEntry(id: callId, peerKey: account, outgoing: false, startedAt: Store.now(), durationSec: 0, status: .missed,
                                 video: video, groupId: groupId)
        guard let host else { return }
        let logged = await host.logCall(entry)
        events?(.logChanged)
        // War ich in diesem Gruppenanruf schon drin, bleibt er geführt – kein „Verpasster Gruppenanruf“.
        if logged.unread { events?(.missed(logged, name: await host.callGroup(groupId)?.name ?? "")) }
    }

    /// Anruf [callId], der hier schon als verpasst bzw. abgelehnt endete, läuft doch noch mit mir – nachträglich beigetreten,
    /// hier oder auf einem anderen eigenen Gerät ([elsewhere]): Anrufliste und Chat zeigen ihn gleich als geführt, „Verpasster
    /// Gruppenanruf“ verschwindet. Die Dauer kommt mit dem Ende (hier [finish], sonst vom anderen Gerät per Abgleich).
    func joinedLater(_ callId: String, elsewhere: Bool) async {
        guard let host, let local = await host.loggedCall(callId), !local.outgoing, local.status == .missed || local.status == .declined else { return }
        if endedStatus(callId) != nil { setEnded(callId, .completed) }
        var entry = local
        entry.status = .completed
        entry.durationSec = 0
        await host.logCall(entry, share: false)
        events?(.logChanged)
        if local.status == .missed { events?(.missedCleared(chat: local.groupId ?? local.peerKey)) }
        log.info("Anruf \(callId.prefix(8), privacy: .public) doch noch beigetreten\(elsewhere ? " (anderes eigenes Gerät)" : "", privacy: .public) – nicht mehr verpasst")
    }
}

/// Eine Gruppe aus Sicht der Gruppenanrufe: Name, ob ich Mitglied bin, ob Anrufe aus sind, wen man anrufen kann (ohne mich und
/// anonyme Mitglieder, in der Reihenfolge der Gruppe) und die Namen der Mitglieder.
struct CallGroup: Sendable {
    let name: String
    let active: Bool
    let callsOff: Bool
    let callable: [String]
    let names: [String: String]
}
