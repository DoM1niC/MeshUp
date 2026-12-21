import Foundation

/// Stand eines Anrufs (CallPhase der App).
public enum CallPhase: Sendable, Equatable {
    /// Ausgehend: Angebot unterwegs bzw. Gegenüber wird geweckt.
    case calling
    /// Ausgehend: Es klingelt drüben.
    case ringing
    /// Eingehend: Es klingelt hier.
    case incoming
    case connected
    /// Verbindung weg, ein neuer Weg wird gesucht (höchstens 45 s).
    case reconnecting
    case ended
}

/// Warum ein Anruf endete – die App zeigt dazu ihren Text (CallUi).
public enum CallEnd: Sendable, Equatable {
    /// „Anruf beendet“ (aufgelegt).
    case ended
    /// „Abgelehnt“.
    case declined
    /// „Besetzt“.
    case busy
    /// „Keine Antwort“ (ausgehend, 45 s).
    case noAnswer
    /// „Verpasst“ (eingehend, 47 s).
    case missed
    /// „Verbindung verloren“.
    case connectionLost
    /// „Nicht erreichbar“ (kein Weg und Wecken half nicht).
    case unreachable
    /// Auf einem anderen Gerät des Gegenübers bzw. des eigenen Kontos angenommen/abgelehnt/besetzt.
    case answeredElsewhere
    case declinedElsewhere
    case busyElsewhere
    /// Gruppenanruf: ein anderes eigenes Gerät ist beigetreten.
    case joinedElsewhere
    /// Gruppenanruf: „Niemand hat abgenommen“, „Alle haben aufgelegt“, „Der Gruppenanruf ist schon vorbei“.
    case nobodyAnswered
    case everyoneLeft
    case groupOver
    /// Netz-Anruf (über die eigene Bridge): fehlgeschlagen (mit Grund aus dem Netz, NetCallRef.error), Anrufe im Netz gerade nicht
    /// verfügbar, die Bridge nicht erreichbar, am Handy angenommen bzw. abgelehnt.
    case netFailed(String?)
    case netUnavailable
    case bridgeUnreachable
    case answeredOnPhone
    case declinedOnPhone
}

/// Offene Anfrage, zu Video zu wechseln (VideoRequest).
public enum VideoRequestState: Sendable, Equatable {
    case sent, received
}

/// Kurzer Hinweis nach einer Anfrage, warum es beim Ton bleibt.
public enum VideoNotice: Sendable, Equatable {
    /// „Video abgelehnt – weiter als Sprachanruf“.
    case declined
    /// „Keine Antwort – weiter als Sprachanruf“.
    case expired
}

/// Was „Video“ im laufenden Sprachanruf gerade bedeutet (VideoSwitch, CallUpgrade.option).
public enum VideoSwitch: Sendable, Equatable {
    /// Kein Knopf.
    case none
    /// 1:1: Anfrage an das Gegenüber schicken.
    case request
    /// Gruppenanruf: Kamera einschalten – macht ohne Rückfrage einen Gruppen-Videoanruf daraus.
    case camera
    /// Meine Anfrage läuft; das Gegenüber fragt.
    case waiting, answer
    // Gesperrt – der Knopf sagt beim Antippen, warum.
    case notConnected, oldPeer, netNoVideo, bluetooth, groupTooMany, groupOldPeer
}

/// Ein anderer Teilnehmer eines Gruppenanrufs (CallParticipant). [camera] = sein Bild kommt, [upgrade] = er versteht den
/// Wechsel zu Video (JOIN/PRESENT), [held] = er hält den Anruf gerade.
public struct CallParticipant: Equatable, Sendable, Identifiable {
    public let key: String
    public var name: String
    public var state: PeerState
    public var camera = false
    public var upgrade = false
    public var held = false

    public var id: String { key }

    public init(key: String, name: String, state: PeerState, camera: Bool = false, upgrade: Bool = false, held: Bool = false) {
        self.key = key
        self.name = name
        self.state = state
        self.camera = camera
        self.upgrade = upgrade
        self.held = held
    }
}

/// Ein Mitglied der Gruppe eines laufenden Gruppenanrufs – zum (erneuten) Einladen (GroupCallMember).
public struct GroupCallMember: Equatable, Sendable, Identifiable {
    public let key: String
    public let name: String
    public var id: String { key }
}

/// Ein laufender Gruppenanruf in einer meiner Gruppen, an dem ich gerade nicht teilnehme – zum Beitreten (OngoingGroupCall).
public struct OngoingGroupCall: Equatable, Sendable {
    public let callId: String
    public let groupId: String
    public let participants: Set<String>
    /// Zuletzt gehört (ms seit 1970); ohne Lebenszeichen fällt er nach 75 s heraus.
    public let seenAt: Int64
    public let video: Bool
}

/// Anruf über die eigene Bridge (NetCallInfo): [bridgeKey] ist die Gegenstelle, [remoteChatId] der Chat bei der Bridge,
/// [label] der Name des Netzes („WhatsApp“), [video] = der Chat bietet Videoanrufe an (caps.call.video).
public struct NetCallInfo: Equatable, Sendable {
    public let bridgeKey: String
    public let remoteChatId: String
    public let network: String?
    public let label: String
    public var login: String?
    public var video = false

    func ref() -> NetCallRef { NetCallRef(chatId: remoteChatId, login: login, network: network) }
}

/// Ein Anruf, wie ihn die Oberfläche sieht (CallState der App): 1:1, Gruppe ([groupId], [participants]) oder über die eigene
/// Bridge ([net]). Im Gruppenanruf ist [peerKey] der Einladende (eingehend) bzw. ich selbst, [name] der Gruppenname.
public struct CallState: Equatable, Sendable {
    public let callId: String
    /// Gegenüber (Schlüssel).
    public let peerKey: String
    public var name: String
    public let outgoing: Bool
    public var phase: CallPhase
    /// Beginn in ms seit 1970 (Anrufliste).
    public let startedAt: Int64
    public var connectedAt: Date?
    public var muted = false
    public var transport: TransportKind?
    public var end: CallEnd?
    /// Videoanruf (beide Seiten können Video).
    public var video = false
    /// Eigene Kamera eingeschaltet – der Wunsch; ohne Berechtigung bleibt sie trotzdem aus.
    public var cameraOn = false
    public var frontCamera = true
    /// Zoom der eigenen Kamera gegenüber der Hauptkamera der Seite (unter 1 Weitwinkel, darüber Tele) – CameraZoom.
    public var zoom: Float = 1
    /// Zoom-Stufen zum Antippen, die die laufende Kamera hergibt; leer = nichts zu wählen (oder noch nicht bekannt).
    public var zoomSteps: [Float] = []
    /// Ich teile meinen Bildschirm statt der Kamera (Calls/CallManager+Screen.swift).
    public var screenSharing = false
    /// Kamera der Gegenseite sendet (VIDEO_ON/VIDEO_OFF).
    public var remoteCameraOn = false
    /// Gegenseite hat nur pausiert.
    public var remotePaused = false
    /// Das Gegenüber versteht den Wechsel zu Video (upgrade in OFFER bzw. ACCEPT).
    public var peerUpgrade = false
    public var videoRequest: VideoRequestState?
    public var videoNotice: VideoNotice?
    /// Ich halte den Anruf (ein anderes Gespräch läuft, CallKit).
    public var held = false
    /// Das Gegenüber hält den Anruf.
    public var remoteHeld = false
    /// Gruppenanruf: die Gruppe.
    public var groupId: String?
    /// Gruppenanruf: die anderen Teilnehmer in der Reihenfolge, in der sie dazukamen.
    public var participants: [CallParticipant] = []
    /// Gruppenanruf, eingehend: wer anruft (Name).
    public var inviter: String?
    /// Netz-Anruf: Chat hier (x:…) und die Bridge.
    public var chatId: String?
    public var net: NetCallInfo?

    public init(callId: String, peerKey: String, name: String, outgoing: Bool, phase: CallPhase, startedAt: Int64) {
        self.callId = callId
        self.peerKey = peerKey
        self.name = name
        self.outgoing = outgoing
        self.phase = phase
        self.startedAt = startedAt
    }

    public var group: Bool { groupId != nil }

    /// Chat des Anrufs: Netz-Chat, Gruppe bzw. das Gegenüber.
    public var conversationId: String { chatId ?? groupId ?? peerKey }

    /// Kein Bild über Bluetooth – nur Ton.
    public var videoBlocked: Bool { video && transport == .bluetooth }

    /// Was „Video“ gerade bedeutet (CallUpgrade.option).
    public var videoSwitch: VideoSwitch {
        if video || phase == .incoming || phase == .ended { return .none }
        if group {
            // Gruppe: höchstens vier (mit allen, bei denen es noch klingelt), alle im Anruf verstehen den Wechsel.
            let counted: Set<PeerState> = [.joined, .reconnecting, .connecting, .invited, .ringing]
            let inCall: Set<PeerState> = [.joined, .reconnecting, .connecting]
            if phase != .connected { return .notConnected }
            if participants.filter({ counted.contains($0.state) }).count + 1 > CallLimits.maxGroupVideo { return .groupTooMany }
            if participants.contains(where: { inCall.contains($0.state) && !$0.upgrade }) { return .groupOldPeer }
            return .camera
        }
        switch videoRequest {
        case .sent: return .waiting
        case .received: return .answer
        case nil: break
        }
        if phase != .connected { return .notConnected }
        if let net, !peerUpgrade || !net.video { return .netNoVideo }
        if !peerUpgrade { return .oldPeer }
        if transport == .bluetooth { return .bluetooth }
        return .request
    }

    /// Soll die eigene Kamera laufen (auch als Vorschau, solange ich frage)? Ob sie darf, weiß die App.
    public var cameraWanted: Bool {
        (video || videoRequest == .sent) && cameraOn && !screenSharing && phase != .ended && phase != .incoming && !held && !videoBlocked
    }
}

/// Höchstzahlen der Gruppenanrufe (CallManager.MAX_GROUP_CALL, MAX_GROUP_VIDEO): jeder schickt Ton und Bild an jeden.
public enum CallLimits {
    /// Teilnehmer mit mir.
    public static let maxGroupCall = 8
    public static let maxGroupVideo = 4
}

/// Ereignisse neben dem Stand: Hinweise, verpasste Anrufe, Töne.
public enum CallEvent: Sendable, Equatable {
    /// Verpasster eingehender Anruf (Benachrichtigung) – [CallLogEntry.groupId] = Gruppe bzw. Netz-Chat, [name] = Chat.
    case missed(CallLogEntry, name: String)
    /// Ein verpasster Anruf ist doch noch geführt (beigetreten, im Netz angenommen): Benachrichtigung weg ([chat]).
    case missedCleared(chat: String)
    /// Das Gegenüber kann (noch) kein Video – weiter als Sprachanruf.
    case videoUnsupported
    /// Netz-Anruf: Das Gegenüber hat nur mit Ton angenommen.
    case netVoiceOnly
    /// Das Gegenüber fragt, ob wir zu Video wechseln (auffällig machen).
    case videoRequestAlert
    /// Verbindung weg: kurzer Ton, solange ein neuer Weg gesucht wird.
    case reconnectBeep
    /// Anrufliste geändert.
    case logChanged
}

/// Warum ein Anruf nicht beginnt.
public enum CallStartError: Error, Sendable, Equatable {
    /// „Es läuft bereits ein Anruf“.
    case alreadyInCall
    /// „Gerade nicht erreichbar: keine Verbindung und kein Push eingerichtet“.
    case unreachable
    /// Blockierter Kontakt oder kein gültiger Schlüssel.
    case notAllowed
    /// Gruppen: kein Mitglied, Gruppenanrufe aus, niemand zum Anrufen, zu viele, schon vorbei.
    case groupNotMember
    case groupCallsOff
    case groupEmpty
    case groupTooMany
    case groupVideoTooMany
    case groupOver
    /// Netz-Chat lässt sich nicht anrufen ([label] = Netz); die Bridge selbst ist kein Gesprächspartner.
    case netNotCallable(label: String)
    case bridgeContact
    /// Mehrgeräte: Ein anderes eigenes Gerät telefoniert gerade (das ganze Konto ist besetzt).
    case otherDevice
    /// Mehrgeräte, auf einem Zweitgerät: Das Gegenüber bzw. ein Gruppenmitglied kennt die eigenen Geräte nicht (ältere
    /// Version) – nur vom Hauptgerät aus.
    case olderPeer
    case groupOlderPeer
}
