import Foundation

/// Was ein Anruf in einen Netz-Chat braucht (startNetCall): die eigene Bridge als Gegenstelle, das Gegenüber (x:-ID), der
/// Chat bei der Bridge und der Name des Netzes; [video] = der Chat bietet Videoanrufe an (caps.call.video).
struct NetCallTarget: Sendable {
    let bridgeKey: String
    let peer: String
    let title: String
    let remoteChatId: String
    let network: String?
    let label: String
    let login: String?
    let video: Bool
}

/// Anruf-Fähigkeiten eines Netz-Chats (NetCaps.callAudio/callVideo der App): JSON mit „call“: {"audio": true bzw. Stufe ≥ 1,
/// "video": …}. Ohne diese Angabe nicht anrufbar – auch nicht mit call.v2 der Bridge.
enum NetCallCaps {
    static func audio(_ caps: String?) -> Bool { flag(caps, "audio") }
    static func video(_ caps: String?) -> Bool { flag(caps, "video") }

    private static func flag(_ caps: String?, _ key: String) -> Bool {
        guard let caps, !caps.isEmpty, let data = caps.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let call = obj["call"] as? [String: Any], let value = call[key] as? NSNumber else { return false }
        // true zählt als 1, eine Stufe ab 1.
        return value.doubleValue >= 1
    }
}

extension NetIds {
    /// ID eines Anrufs im Netz für Anrufliste und Chat-Eintrag („call-“ davor): „xc-<bridge8>-“ + Prüfsumme aus Chat und Anruf –
    /// sieht nie aus wie die ID eines MeshUp-Anrufs.
    static func call(_ bridgeKey: String, _ chatId: String, _ callId: String) -> String {
        "xc-\(bridgeTag(bridgeKey))-" + String(Crypto.sha256(Data("\(chatId)\u{0}\(callId)".utf8)).hex.prefix(32))
    }
}

/// Anrufe in Netz-Chats (networks/NetCalls.kt der App) – Stufe 3 und 4: Sprach- und Videoanrufe in Einzelchats führt die App
/// selbst über die eigene Bridge (CallManager.startNetCall, CallSignal.net). Den Verlauf meldet nur die Bridge (NetCall-Ereignisse,
/// mit „here“ für Anrufe, die in MeshUp angenommen, abgelehnt bzw. von dort geführt wurden): Daraus entstehen Eintrag in der
/// Anrufliste (groupId = der Netz-Chat) und Hinweis im Chat („call-“ + ID, Text „netcall:…“).
extension Messenger {
    /// NetHello-Fähigkeit einer Bridge, die Anrufe führt.
    static let netCallMedia = "call.v2"
    static let netCallStates: Set<String> = ["ringing", "accepted_elsewhere", "rejected", "missed", "ended", "failed"]
    static let netCallMaxDuration: Int64 = 24 * 3600

    /// Gekoppelte eigene Bridge? (Sie ist nie Gesprächspartner, nur Gegenstelle für Netz-Anrufe.)
    func isCallBridge(_ key: String) -> Bool { store.netBridge(key)?.paired == true }

    /// Führt die Bridge [key] Anrufe (call.v2)?
    func bridgeCallsMedia(_ key: String) -> Bool {
        guard let b = store.netBridge(key) else { return false }
        return b.paired && b.has(Messenger.netCallMedia)
    }

    /// Name des Netzes [network] der Bridge [bridge] („WhatsApp“).
    func netNetworkLabel(_ bridge: String, _ network: String?) -> String {
        if let name = store.netBridge(bridge)?.network(network)?.displayName.trimmingCharacters(in: .whitespaces), !name.isEmpty { return name }
        guard let network, !network.isEmpty else { return "Netz" }
        return network.prefix(1).uppercased() + network.dropFirst()
    }

    /// Lässt sich der Netz-Chat [chat] aus MeshUp anrufen? Einzelchat mit einem Kontakt im Netz, Bridge mit call.v2, Fähigkeit
    /// „call.audio“ (NetCalls.callable).
    public func netCallable(_ chat: String) -> Bool {
        guard let c = store.netChat(chat) else { return false }
        return c.isDirect && !c.remoteId.isEmpty && NetIds.isExternal(c.peer) && bridgeCallsMedia(c.bridge) && NetCallCaps.audio(c.caps)
    }

    /// … auch als Videoanruf (caps.call.video)?
    public func netVideoCallable(_ chat: String) -> Bool {
        netCallable(chat) && NetCallCaps.video(store.netChat(chat)?.caps)
    }

    /// Bietet der Chat Videoanrufe an (unabhängig davon, ob die Bridge gerade Anrufe führt)?
    func netChatVideoCallable(_ chat: String) -> Bool { NetCallCaps.video(store.netChat(chat)?.caps) }

    /// Name des Netzes eines Netz-Chats – für „Dieser Chat lässt sich nicht über … anrufen“.
    public func netCallLabel(_ chat: String) -> String {
        guard let c = store.netChat(chat) else { return "Netz" }
        return netNetworkLabel(c.bridge, c.network)
    }

    func netCallTarget(_ chat: String) -> NetCallTarget? {
        guard netCallable(chat), let c = store.netChat(chat), let peer = c.peer else { return nil }
        let label = netNetworkLabel(c.bridge, c.network)
        return NetCallTarget(bridgeKey: c.bridge, peer: peer, title: c.title.isEmpty ? label : c.title, remoteChatId: c.remoteId,
                             network: c.network, label: label, login: c.login, video: NetCallCaps.video(c.caps))
    }

    /// Ein Anruf im Netz (NetEvent mit call, Networks.onCall der App): Eintrag in der Anrufliste und Hinweis im Chat, die zu
    /// einem Anruf zusammengeführt werden; „verpasst“ benachrichtigt, „doch angenommen“ nimmt die Benachrichtigung zurück.
    func onNetCallEvent(_ b: NetBridge, _ chat: NetChatInfo, _ e: NetEvent, _ call: NetCall, sender: String, quiet: Bool) {
        guard !call.id.isEmpty, call.id.count <= 128, Messenger.netCallStates.contains(call.state) else { return }
        let now = Store.now()
        let id = NetIds.call(b.key, e.chatId, call.id)
        let outgoing = sender == myKey
        // Gruppe: laut Bridge, oder der Chat ist keiner zu zweit (solange er fehlt, gilt der Anruf als Einzelanruf).
        let group = call.group || (!chat.kind.isEmpty && !chat.isDirect)
        let peer = group ? sender : chat.peer ?? sender
        let local = store.call(id)
        // Ein spätes „klingelt“ macht einen bekannten Anruf nie wieder zu einem klingelnden.
        if local != nil && call.state == "ringing" { return }
        let at = call.startedAt > 0 ? call.startedAt : e.at
        let startedAt = at > 0 ? min(at, now) : now
        let duration = call.state == "ended" ? Int(min(max(call.durationMs / 1000, 0), Messenger.netCallMaxDuration)) : 0
        let status: CallStatus
        switch call.state {
        case "missed": status = .missed
        case "rejected": status = .declined
        case "failed": status = .failed
        default: status = .completed
        }
        let entry = CallLogEntry(id: id, peerKey: peer, outgoing: outgoing, startedAt: local?.startedAt ?? startedAt,
                                 durationSec: call.state == "ended" ? max(duration, local?.durationSec ?? 0) : duration, status: status,
                                 video: call.video || local?.video == true, groupId: chat.id)
        store.logNetCall(entry, text: NetCallText.encode(call, group: group, durationSec: entry.durationSec), quiet: quiet)
        emit(.changed(chat: chat.id))
        let notify = call.state == "missed" && !outgoing && !quiet && local?.status != .missed && !store.chatSettings(chat.id).muted &&
            !store.callDeleted(id, startedAt: entry.startedAt)
        let label = netNetworkLabel(b.key, chat.network)
        callRuntime.manager.netCallLogged(entry, notify: notify ? (chat.title.isEmpty ? label : chat.title) : nil,
                                          cleared: local?.status == .missed && entry.status != .missed)
    }
}

/// Text des Chat-Eintrags eines Anrufs im Netz: „netcall:<Zustand>:<Gruppe>:<Video>:<hier>:<am Handy>:<Sekunden>“ – die
/// Oberfläche macht daraus den Satz (NetCalls.text der App), die eigene Richtung kennt sie aus der Nachricht.
public enum NetCallText {
    public struct Parsed: Equatable, Sendable {
        public var state: String
        public var group: Bool
        public var video: Bool
        public var here: Bool
        public var elsewhere: Bool
        public var durationSec: Int
    }

    static func encode(_ c: NetCall, group: Bool, durationSec: Int) -> String {
        "netcall:\(c.state):\(group ? 1 : 0):\(c.video ? 1 : 0):\(c.here ? 1 : 0):\(c.elsewhere ? 1 : 0):\(durationSec)"
    }

    public static func parse(_ text: String) -> Parsed? {
        guard text.hasPrefix("netcall:") else { return nil }
        let p = text.dropFirst(8).split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard p.count == 6, let d = Int(p[5]) else { return nil }
        return Parsed(state: p[0], group: p[1] == "1", video: p[2] == "1", here: p[3] == "1", elsewhere: p[4] == "1", durationSec: d)
    }
}

extension Store {
    /// Anruf im Netz eintragen (Anrufliste nach dem Maß der eigenen Anrufe, nie schlechter) und den Hinweis im Chat schreiben
    /// bzw. erneuern. Ein verpasster steht ungelesen am Chat – nicht, was still nachkommt ([quiet], Verlauf).
    func logNetCall(_ entry: CallLogEntry, text: String, quiet: Bool) {
        let logged = logCall(entry)
        let id = "call-" + entry.id
        let chat = entry.groupId ?? entry.peerKey
        let read = quiet || !logged.unread
        let m = ChatMessage(id: id, chat: chat, outgoing: entry.outgoing, kind: .system, text: text, sentAt: logged.startedAt,
                            receivedAt: logged.startedAt, status: .read, read: read, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        if !insert(m) {
            try? db.execute("UPDATE messages SET text = ?, read = CASE WHEN ? THEN 1 ELSE read END WHERE chat = ? AND id = ?",
                            [.text(text), .bool(!logged.unread), .text(chat), .text(id)])
        }
    }
}
