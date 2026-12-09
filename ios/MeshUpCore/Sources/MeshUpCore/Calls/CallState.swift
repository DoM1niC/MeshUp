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
    case none, request, waiting, answer, notConnected, oldPeer
}

/// Ein Anruf, wie ihn die Oberfläche sieht (CallState der App, 1:1).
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
    /// Gruppenanruf: die Gruppe (kommt mit den Gruppen; bis dahin immer nil).
    public var groupId: String?

    public init(callId: String, peerKey: String, name: String, outgoing: Bool, phase: CallPhase, startedAt: Int64) {
        self.callId = callId
        self.peerKey = peerKey
        self.name = name
        self.outgoing = outgoing
        self.phase = phase
        self.startedAt = startedAt
    }

    /// Was „Video“ gerade bedeutet (CallUpgrade.option, 1:1).
    public var videoSwitch: VideoSwitch {
        if video || phase == .incoming || phase == .ended { return .none }
        switch videoRequest {
        case .sent: return .waiting
        case .received: return .answer
        case nil: break
        }
        if phase != .connected { return .notConnected }
        if !peerUpgrade { return .oldPeer }
        return .request
    }

    /// Soll die eigene Kamera laufen (auch als Vorschau, solange ich frage)? Ob sie darf, weiß die App.
    public var cameraWanted: Bool {
        (video || videoRequest == .sent) && cameraOn && phase != .ended && phase != .incoming && !held
    }
}

/// Ereignisse neben dem Stand: Hinweise, verpasste Anrufe, Töne.
public enum CallEvent: Sendable, Equatable {
    /// Verpasster eingehender Anruf (Benachrichtigung).
    case missed(CallLogEntry, name: String)
    /// Das Gegenüber kann (noch) kein Video – weiter als Sprachanruf.
    case videoUnsupported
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
}
