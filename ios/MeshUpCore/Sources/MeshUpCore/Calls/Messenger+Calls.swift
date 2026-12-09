import Foundation

/// Laufzeit des Bereichs Anrufe, Funkgerät und Notruf im Messenger (eine Eigenschaft in Messenger.swift).
final class CallRuntime: Sendable {
    let manager: CallManager

    init(engine: MeshEngine, relay: RelayTransport, myKey: String) {
        manager = CallManager(engine: engine, relay: relay, myKey: myKey)
    }
}

extension Messenger {
    /// Anrufe (1:1): Stand, Bedienung, Ton und Bild ([CallManager.media]).
    public nonisolated var callManager: CallManager { callRuntime.manager }

    // ---------------------------------------------------------------- Ablauf

    /// Beim Start: Frames 0x40–0x44 und 0x60 anbinden, VoIP-Token an die Postfächer.
    func startCalls() async {
        let manager = callRuntime.manager
        await manager.attach(self)
        await mailbox.setVoip(store.setting(Messenger.voipSetting))
        await engine.setCallFrames { [weak self] peer, kind, type, body in
            switch type {
            case CallFrame.signal, CallFrame.audio, CallFrame.video:
                await manager.frame(from: peer, type: type, body: body)
            default:
                await self?.otherCallFrame(from: peer, kind: kind, type: type, body: body)
            }
        }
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
    }

    /// Verbindungen haben sich geändert (MeshEngine → peersChanged).
    func callsPeersChanged(_ keys: Set<String>) async {
        await callRuntime.manager.linksChanged(keys)
    }

    /// Funk (0x43, 0x44) und Notruf in der Nähe (0x60).
    func otherCallFrame(from peer: String, kind: TransportKind, type: UInt8, body: Data) async {}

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
        case .sos, .sosReply:
            break
        }
    }
}
