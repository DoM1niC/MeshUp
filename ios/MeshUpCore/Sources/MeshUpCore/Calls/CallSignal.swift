import Foundation

/// Frame-Typen des Bereichs auf einer Verbindung (FrameType in mesh/link/SecureLink.kt). Signale gehen mit Vorrang, Ton vor Bild.
public enum CallFrame {
    public static let signal: UInt8 = 0x40
    public static let audio: UInt8 = 0x41
    public static let video: UInt8 = 0x42
    public static let radioSignal: UInt8 = 0x43
    public static let radioAudio: UInt8 = 0x44
    public static let sos: UInt8 = 0x60

    /// Alle Typen, die an den Anruf-Bereich gehen (MeshEngine leitet sie weiter).
    static func handles(_ type: UInt8) -> Bool { (0x40...0x44).contains(type) || type == sos }
}

/// Signal eines Anrufs (CallSignal in Payload.kt): CBOR direkt im Frame 0x40, kodiert wie kotlinx (unbestimmte Map, Felder in
/// Deklarationsreihenfolge, Vorgabewerte weggelassen). Neue Felder kommen hinten dazu und brauchen einen Vorgabewert.
public struct CallSignal: Equatable, Sendable {
    public var callId: String
    public var type: Int
    public var reason = 0
    /// OFFER: Videoanruf. ACCEPT: Angerufener kann Video.
    public var video = false
    /// Gruppenanruf: die Gruppe.
    public var groupId: String?
    /// INVITE/PRESENT: wer laut Absender im Anruf ist (Absender eingeschlossen).
    public var members: [String]?
    /// INVITE: wer außerdem eingeladen ist.
    public var invited: [String]?
    /// JOIN/PRESENT im Gruppen-Videoanruf: meine Kamera sendet.
    public var camera = false
    /// INVITE: ausdrücklich erneut eingeladen.
    public var again = false
    /// Anruf über eine Bridge (Netz-Chat).
    public var net: NetCallRef?
    /// OFFER/ACCEPT (und RESUME): Der Absender versteht den Wechsel zu Video mitten im Anruf.
    public var upgrade = false

    public init(callId: String, type: Int, reason: Int = 0, video: Bool = false, groupId: String? = nil, members: [String]? = nil,
                invited: [String]? = nil, camera: Bool = false, again: Bool = false, net: NetCallRef? = nil, upgrade: Bool = false) {
        self.callId = callId
        self.type = type
        self.reason = reason
        self.video = video
        self.groupId = groupId
        self.members = members
        self.invited = invited
        self.camera = camera
        self.again = again
        self.net = net
        self.upgrade = upgrade
    }

    // Typen.
    public static let offer = 1
    public static let ringing = 2
    public static let accept = 3
    public static let reject = 4
    public static let end = 5
    public static let videoOn = 6
    public static let videoOff = 7
    public static let keyframe = 8
    public static let videoSlow = 9
    public static let resume = 10
    public static let invite = 11
    public static let join = 12
    public static let present = 13
    public static let leave = 14
    public static let deviceState = 15
    public static let videoRequest = 16
    public static let videoAccept = 17
    public static let videoDecline = 18
    public static let hold = 19
    public static let unhold = 20

    // Gründe (REJECT/END).
    public static let reasonDeclined = 0
    public static let reasonBusy = 1
    public static let reasonElsewhere = 2
    public static let reasonDeclinedElsewhere = 3
    public static let reasonNetFailed = 4
    public static let reasonNetUnavailable = 5
    public static let reasonNoAnswer = 6

    // DEVICE_STATE (nur zwischen eigenen Geräten): Anrufstand des Absenders.
    public static let deviceIdle = 0
    public static let deviceBusy = 1
    public static let deviceDeclined = 2

    // RESUME: mein Stand.
    public static let stateWaiting = 0
    public static let stateConnected = 1

    // VIDEO_OFF: Kamera aus bzw. nur pausiert.
    public static let reasonCameraOff = 0
    public static let reasonPaused = 1

    // VIDEO_DECLINE.
    public static let upgradeDeclined = 0
    public static let upgradeWithdrawn = 1
    public static let upgradeExpired = 2

    /// Gehört zum Gruppenanruf (GroupCalls in der App): die Gruppen-Typen oder ein Signal mit Gruppe.
    public var isGroup: Bool {
        groupId != nil || type == CallSignal.invite || type == CallSignal.join || type == CallSignal.present || type == CallSignal.leave
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("callId")
        w.text(callId)
        w.text("type")
        w.int(Int64(type))
        if reason != 0 {
            w.text("reason")
            w.int(Int64(reason))
        }
        if video {
            w.text("video")
            w.bool(true)
        }
        w.optionalText("groupId", groupId)
        if let members {
            w.text("members")
            w.textList(members)
        }
        if let invited {
            w.text("invited")
            w.textList(invited)
        }
        if camera {
            w.text("camera")
            w.bool(true)
        }
        if again {
            w.text("again")
            w.bool(true)
        }
        if let net {
            w.text("net")
            net.write(&w)
        }
        if upgrade {
            w.text("upgrade")
            w.bool(true)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> CallSignal {
        let o = try KotlinxObject(data: data, context: "CallSignal")
        return CallSignal(
            callId: try o.requiredString("callId"),
            type: try o.requiredInt("type"),
            reason: try o.int("reason") ?? 0,
            video: try o.bool("video") ?? false,
            groupId: try o.string("groupId"),
            members: try o.stringList("members"),
            invited: try o.stringList("invited"),
            camera: try o.bool("camera") ?? false,
            again: try o.bool("again") ?? false,
            net: try o.object("net").map(NetCallRef.init),
            upgrade: try o.bool("upgrade") ?? false
        )
    }
}

/// Bezug auf einen Anruf über eine Bridge (NetCallRef in Payload.kt). [chatId] wird immer geschrieben (@EncodeDefault).
public struct NetCallRef: Equatable, Sendable {
    public var chatId = ""
    public var callId: String?
    public var login: String?
    public var sender: String?
    public var name: String?
    public var network: String?
    public var error: String?
    public var `where`: String?
    public var group = false

    public init(chatId: String = "", callId: String? = nil, login: String? = nil, sender: String? = nil, name: String? = nil,
                network: String? = nil, error: String? = nil, where: String? = nil, group: Bool = false) {
        self.chatId = chatId
        self.callId = callId
        self.login = login
        self.sender = sender
        self.name = name
        self.network = network
        self.error = error
        self.where = `where`
        self.group = group
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.string("chatId") ?? ""
        callId = try o.string("callId")
        login = try o.string("login")
        sender = try o.string("sender")
        name = try o.string("name")
        network = try o.string("network")
        error = try o.string("error")
        self.where = try o.string("where")
        group = try o.bool("group") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("chatId")
        w.text(chatId)
        w.optionalText("callId", callId)
        w.optionalText("login", login)
        w.optionalText("sender", sender)
        w.optionalText("name", name)
        w.optionalText("network", network)
        w.optionalText("error", error)
        w.optionalText("where", self.where)
        if group {
            w.text("group")
            w.bool(true)
        }
        w.end()
    }
}
