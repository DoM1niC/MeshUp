import Foundation

/// Wird im Noise-Handshake einer Verbindung ausgetauscht (Hello in Payload.kt), kodiert wie kotlinx.
public struct Hello: Equatable, Sendable {
    public static let protocolVersion = 1

    public var name: String
    public var about = ""
    public var avatarHash: Data?
    public var bannerHash: Data?
    /// Ob dieses Gerät Umschläge für andere zwischenspeichert – der iOS-Client tut es (noch) nicht.
    public var relay = true
    public var protocolVersion = Hello.protocolVersion
    /// Info nur für Kontakte: leeres [about] heißt dann nicht „gelöscht“.
    public var aboutHidden = false
    /// Mehrgeräte: Version der Geräteliste des Kontos, 0 = keine.
    public var devices: Int64 = 0
    /// Fähigkeiten als Bitfeld (Hello.FEATURE_* in der App); 0 = keine – so sieht die App eine ältere Version und schickt nur,
    /// was jede Version versteht (eine Hülle je Gerät nur mit Gerätelisten, Netze nur mit FEATURE_NETWORKS …).
    public var features = 0
    public var account: Data?

    public init(name: String, about: String = "", relay: Bool = true, aboutHidden: Bool = false, features: Int = 0) {
        self.name = name
        self.about = about
        self.relay = relay
        self.aboutHidden = aboutHidden
        self.features = features
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("name")
        w.text(name)
        if !about.isEmpty {
            w.text("about")
            w.text(about)
        }
        if let avatarHash {
            w.text("avatarHash")
            w.intBytes(avatarHash)
        }
        if let bannerHash {
            w.text("bannerHash")
            w.intBytes(bannerHash)
        }
        if !relay {
            w.text("relay")
            w.bool(false)
        }
        if protocolVersion != Hello.protocolVersion {
            w.text("protocol")
            w.int(Int64(protocolVersion))
        }
        if aboutHidden {
            w.text("aboutHidden")
            w.bool(true)
        }
        if devices != 0 {
            w.text("devices")
            w.int(devices)
        }
        if features != 0 {
            w.text("features")
            w.int(Int64(features))
        }
        if let account {
            w.text("account")
            w.intBytes(account)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> Hello {
        let o = try KotlinxObject(data: data, context: "Hello")
        var h = Hello(name: try o.requiredString("name"))
        h.about = try o.string("about") ?? ""
        h.avatarHash = try o.bytes("avatarHash")
        h.bannerHash = try o.bytes("bannerHash")
        h.relay = try o.bool("relay") ?? true
        h.protocolVersion = try o.int("protocol") ?? Hello.protocolVersion
        h.aboutHidden = try o.bool("aboutHidden") ?? false
        h.devices = try o.int64("devices") ?? 0
        h.features = try o.int("features") ?? 0
        h.account = try o.bytes("account")
        return h
    }
}

/// Profil über eine direkte Verbindung (LinkProfile, Frame PROFILE): immer vollständig und schon nach Datenschutz gefiltert –
/// fehlt ein Bild, darf man es (nicht mehr) sehen. [avatar] und [banner] sind JPEGs (Medienfelder: als Zahlenliste geschrieben,
/// beides gelesen).
public struct LinkProfile: Equatable, Sendable {
    public var name: String
    public var about = ""
    public var avatar: Data?
    public var banner: Data?
    public var pushEndpoint: String?

    public init(name: String, about: String = "", avatar: Data? = nil, banner: Data? = nil, pushEndpoint: String? = nil) {
        self.name = name
        self.about = about
        self.avatar = avatar
        self.banner = banner
        self.pushEndpoint = pushEndpoint
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("name")
        w.text(name)
        if !about.isEmpty {
            w.text("about")
            w.text(about)
        }
        if let avatar {
            w.text("avatar")
            w.intBytes(avatar)
        }
        if let banner {
            w.text("banner")
            w.intBytes(banner)
        }
        if let pushEndpoint {
            w.text("pushEndpoint")
            w.text(pushEndpoint)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> LinkProfile {
        let o = try KotlinxObject(data: data, context: "LinkProfile")
        return LinkProfile(name: try o.requiredString("name"), about: try o.string("about") ?? "", avatar: try o.bytes("avatar"),
                           banner: try o.bytes("banner"), pushEndpoint: try o.string("pushEndpoint"))
    }
}

/// Online-Status über direkte Verbindungen (PresenceSignal): [lastActiveAgoMs] relativ, nil = verborgen.
public struct PresenceSignal: Equatable, Sendable {
    public var active: Bool
    public var lastActiveAgoMs: Int64?

    public init(active: Bool, lastActiveAgoMs: Int64? = nil) {
        self.active = active
        self.lastActiveAgoMs = lastActiveAgoMs
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("active")
        w.bool(active)
        if let lastActiveAgoMs {
            w.text("lastActiveAgoMs")
            w.int(lastActiveAgoMs)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> PresenceSignal {
        let o = try KotlinxObject(data: data, context: "PresenceSignal")
        guard let active = try o.bool("active") else { throw CBORError("PresenceSignal.active fehlt") }
        return PresenceSignal(active: active, lastActiveAgoMs: try o.int64("lastActiveAgoMs"))
    }
}

/// „tippt …“ (TypingSignal); [recording] = nimmt gerade eine Sprachnachricht auf.
public struct TypingSignal: Equatable, Sendable {
    public var groupId: String?
    public var typing: Bool
    public var recording = false

    public init(typing: Bool, groupId: String? = nil, recording: Bool = false) {
        self.typing = typing
        self.groupId = groupId
        self.recording = recording
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        if let groupId {
            w.text("groupId")
            w.text(groupId)
        }
        w.text("typing")
        w.bool(typing)
        if recording {
            w.text("recording")
            w.bool(true)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> TypingSignal {
        let o = try KotlinxObject(data: data, context: "TypingSignal")
        guard let typing = try o.bool("typing") else { throw CBORError("TypingSignal.typing fehlt") }
        return TypingSignal(typing: typing, groupId: try o.string("groupId"), recording: try o.bool("recording") ?? false)
    }
}

/// Info nach dem Handshake (AboutSignal, Frame ABOUT): [hidden] = darf sie nicht sehen.
public struct AboutSignal: Equatable, Sendable {
    public var about = ""
    public var hidden = false

    public init(about: String = "", hidden: Bool = false) {
        self.about = about
        self.hidden = hidden
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        if !about.isEmpty {
            w.text("about")
            w.text(about)
        }
        if hidden {
            w.text("hidden")
            w.bool(true)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> AboutSignal {
        let o = try KotlinxObject(data: data, context: "AboutSignal")
        return AboutSignal(about: try o.string("about") ?? "", hidden: try o.bool("hidden") ?? false)
    }
}
