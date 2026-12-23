import Foundation

/// Eigene Inhalte des Bereichs verbundene Netze (net-*, über eine eigene Bridge) – als Fall von Payload (.net).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
///
/// Gespräch zwischen den eigenen Geräten und der eigenen Bridge (Payload.Net* der App, Bridge-Link): Die Bridge meldet Netze,
/// Logins, Chats, Kontakte im Netz („Ghosts“) und Ereignisse; die Geräte senden, lesen, melden sich an und schicken Befehle.
public enum NetPayload: Equatable, Sendable {
    case hello(NetHello)
    case state(NetState)
    case loginStep(NetLoginStep)
    case loginStart(flow: String, network: String? = nil, override: String? = nil)
    case loginSubmit(NetLoginSubmit)
    case loginCancel(process: String)
    case logout(login: String)
    case chat(NetChat)
    case chatGone(chatId: String, reason: String? = nil)
    case ghost(NetGhost)
    case event(NetEvent)
    case receipt(NetReceipt)
    case ack(NetAck)
    case backfill(NetBackfill)
    case send(NetSend)
    case read(NetRead)
    case command(id: String, cmd: String, args: String? = nil)
    case result(NetResult)
    case sync(NetSync)
    case pair(secret: Data, name: String = "")
    case unpair(at: Int64)
    /// Mehrere Payloads in einem Umschlag (NetBatch): je [u32 Länge, big-endian][Payload] – nur an Geräte mit
    /// Hello.FEATURE_NET_BATCH.
    case batch(items: Data)

    var serialName: String {
        switch self {
        case .hello: return "net-hello"
        case .state: return "net-state"
        case .loginStep: return "net-login"
        case .loginStart: return "net-login-start"
        case .loginSubmit: return "net-login-submit"
        case .loginCancel: return "net-login-cancel"
        case .logout: return "net-logout"
        case .chat: return "net-chat"
        case .chatGone: return "net-chat-gone"
        case .ghost: return "net-ghost"
        case .event: return "net-ev"
        case .receipt: return "net-rr"
        case .ack: return "net-ack"
        case .backfill: return "net-bf"
        case .send: return "net-send"
        case .read: return "net-read"
        case .command: return "net-cmd"
        case .result: return "net-result"
        case .sync: return "net-sync"
        case .pair: return "net-pair"
        case .unpair: return "net-unpair"
        case .batch: return "net-batch"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .hello(let p): p.writeFields(&w)
        case .state(let p): p.writeFields(&w)
        case .loginStep(let p): p.writeFields(&w)
        case .loginStart(let flow, let network, let override):
            w.field("flow", flow)
            w.optionalText("network", network)
            w.optionalText("override", override)
        case .loginSubmit(let p): p.writeFields(&w)
        case .loginCancel(let process): w.field("process", process)
        case .logout(let login): w.field("login", login)
        case .chat(let p): p.writeFields(&w)
        case .chatGone(let chatId, let reason):
            w.field("chatId", chatId)
            w.optionalText("reason", reason)
        case .ghost(let p): p.writeFields(&w)
        case .event(let p): p.writeFields(&w)
        case .receipt(let p): p.writeFields(&w)
        case .ack(let p): p.writeFields(&w)
        case .backfill(let p): p.writeFields(&w)
        case .send(let p): p.writeFields(&w)
        case .read(let p): p.writeFields(&w)
        case .command(let id, let cmd, let args):
            w.field("id", id)
            w.field("cmd", cmd)
            w.optionalText("args", args)
        case .result(let p): p.writeFields(&w)
        case .sync(let p): p.writeFields(&w)
        case .pair(let secret, let name):
            w.text("secret")
            w.bytes(secret)
            w.textIfNotEmpty("name", name)
        case .unpair(let at): w.field("at", at)
        case .batch(let items):
            w.text("items")
            w.bytes(items)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> NetPayload? {
        switch type {
        case "net-hello": return .hello(try NetHello(o))
        case "net-state": return .state(try NetState(o))
        case "net-login": return .loginStep(try NetLoginStep(o))
        case "net-login-start": return .loginStart(flow: try o.requiredString("flow"), network: try o.string("network"), override: try o.string("override"))
        case "net-login-submit": return .loginSubmit(try NetLoginSubmit(o))
        case "net-login-cancel": return .loginCancel(process: try o.requiredString("process"))
        case "net-logout": return .logout(login: try o.requiredString("login"))
        case "net-chat": return .chat(try NetChat(o))
        case "net-chat-gone": return .chatGone(chatId: try o.requiredString("chatId"), reason: try o.string("reason"))
        case "net-ghost": return .ghost(try NetGhost(o))
        case "net-ev": return .event(try NetEvent(o))
        case "net-rr": return .receipt(try NetReceipt(o))
        case "net-ack": return .ack(try NetAck(o))
        case "net-bf": return .backfill(try NetBackfill(o))
        case "net-send": return .send(try NetSend(o))
        case "net-read": return .read(try NetRead(o))
        case "net-cmd": return .command(id: try o.requiredString("id"), cmd: try o.requiredString("cmd"), args: try o.string("args"))
        case "net-result": return .result(try NetResult(o))
        case "net-sync": return .sync(try NetSync(o))
        case "net-pair":
            guard let secret = try o.bytes("secret") else { throw CBORError("net-pair.secret fehlt") }
            return .pair(secret: secret, name: try o.string("name") ?? "")
        case "net-unpair": return .unpair(at: try o.requiredInt64("at"))
        case "net-batch": return .batch(items: try o.bytes("items") ?? Data())
        default: return nil
        }
    }

    // ---------------------------------------------------------------- NetBatch

    /// Payloads zu einem NetBatch packen (NetBatch.pack).
    public static func pack(_ payloads: [Data]) -> Data {
        var out = Data()
        for p in payloads {
            out.appendBigEndian(UInt32(p.count))
            out.append(p)
        }
        return out
    }

    /// Die einzelnen Payloads eines NetBatch; Abgeschnittenes am Ende fällt weg (NetBatch.unpack).
    public static func unpack(_ items: Data) -> [Data] {
        let bytes = [UInt8](items)
        var out = [Data]()
        var i = 0
        while i + 4 <= bytes.count {
            let n = Int(bytes[i]) << 24 | Int(bytes[i + 1]) << 16 | Int(bytes[i + 2]) << 8 | Int(bytes[i + 3])
            i += 4
            guard n >= 0, i + n <= bytes.count else { break }
            out.append(Data(bytes[i..<(i + n)]))
            i += n
        }
        return out
    }
}

// ---------------------------------------------------------------- Bausteine der Kodierung

extension CBORWriter {
    mutating func field(_ name: String, _ value: String) {
        text(name)
        text(value)
    }

    mutating func field(_ name: String, _ value: Int64) {
        text(name)
        int(value)
    }

    mutating func field(_ name: String, _ value: Bool) {
        text(name)
        bool(value)
    }

    mutating func textIfNotEmpty(_ name: String, _ value: String) {
        if !value.isEmpty { field(name, value) }
    }

    mutating func intIfNotZero(_ name: String, _ value: Int64) {
        if value != 0 { field(name, value) }
    }

    mutating func trueOnly(_ name: String, _ value: Bool) {
        if value { field(name, true) }
    }

    mutating func optionalBool(_ name: String, _ value: Bool?) {
        if let value { field(name, value) }
    }

    mutating func optionalInt(_ name: String, _ value: Int64?) {
        if let value { field(name, value) }
    }

    mutating func optionalBytes(_ name: String, _ value: Data?) {
        guard let value else { return }
        text(name)
        bytes(value)
    }

    /// Map<String, String> wie kotlinx: unbestimmte Map in der Reihenfolge der Einträge; leer = Vorgabe (fehlt).
    mutating func stringMap(_ name: String, _ entries: [NetKeyValue]) {
        guard !entries.isEmpty else { return }
        text(name)
        startMap()
        for e in entries {
            text(e.key)
            text(e.value)
        }
        end()
    }

    mutating func objects<T>(_ name: String, _ items: [T], _ write: (T, inout CBORWriter) -> Void) {
        guard !items.isEmpty else { return }
        text(name)
        startArray()
        for item in items { write(item, &self) }
        end()
    }

    mutating func textListIfNotEmpty(_ name: String, _ items: [String]) {
        guard !items.isEmpty else { return }
        text(name)
        textList(items)
    }
}

extension KotlinxObject {
    func objects<T>(_ name: String, _ make: (KotlinxObject) throws -> T) throws -> [T] {
        try (list(name) ?? []).map { try make(KotlinxObject($0, context: "\(context).\(name)")) }
    }

    func stringMap(_ name: String) throws -> [NetKeyValue] {
        guard let v = raw(name) else { return [] }
        guard case .map(let pairs) = v else { throw CBORError("\(context).\(name): keine Map") }
        return try pairs.map { p in
            guard case .text(let k) = p.key, case .text(let value) = p.value else { throw CBORError("\(context).\(name): kein Text") }
            return NetKeyValue(key: k, value: value)
        }
    }
}

/// Eintrag einer Map<String, String> – in der Reihenfolge, in der er kam (so schreibt kotlinx ihn auch wieder).
public struct NetKeyValue: Equatable, Sendable, Codable {
    public var key: String
    public var value: String

    public init(key: String, value: String) {
        self.key = key
        self.value = value
    }
}

// ---------------------------------------------------------------- Bridge, Netze, Logins

/// Vorstellung der Bridge (NetHello): Version, Netze mit Anmeldewegen, Fähigkeiten, eigenes Konto im Netz.
public struct NetHello: Equatable, Sendable {
    public var version = ""
    public var sourceUrl = ""
    public var upstream: [NetKeyValue] = []
    public var networks: [NetNetwork] = []
    public var gateway = ""
    public var connected = false
    public var features: [String] = []
    public var owner = ""
    public var name = ""

    public init() {}

    init(_ o: KotlinxObject) throws {
        version = try o.string("version") ?? ""
        sourceUrl = try o.string("sourceUrl") ?? ""
        upstream = try o.stringMap("upstream")
        networks = try o.objects("networks", NetNetwork.init)
        gateway = try o.string("gateway") ?? ""
        connected = try o.bool("connected") ?? false
        features = try o.stringList("features") ?? []
        owner = try o.string("owner") ?? ""
        name = try o.string("name") ?? ""
    }

    func writeFields(_ w: inout CBORWriter) {
        w.textIfNotEmpty("version", version)
        w.textIfNotEmpty("sourceUrl", sourceUrl)
        w.stringMap("upstream", upstream)
        w.objects("networks", networks) { $0.write(&$1) }
        w.textIfNotEmpty("gateway", gateway)
        w.trueOnly("connected", connected)
        w.textListIfNotEmpty("features", features)
        w.textIfNotEmpty("owner", owner)
        w.textIfNotEmpty("name", name)
    }
}

public struct NetNetwork: Equatable, Sendable, Codable {
    public var id: String
    public var displayName: String
    public var loginFlows: [NetLoginFlow] = []
    /// Fähigkeiten des Netzes als JSON (NetCaps).
    public var caps: String?

    public init(id: String, displayName: String, loginFlows: [NetLoginFlow] = [], caps: String? = nil) {
        self.id = id
        self.displayName = displayName
        self.loginFlows = loginFlows
        self.caps = caps
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        displayName = try o.requiredString("displayName")
        loginFlows = try o.objects("loginFlows", NetLoginFlow.init)
        caps = try o.string("caps")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("id", id)
        w.field("displayName", displayName)
        w.objects("loginFlows", loginFlows) { $0.write(&$1) }
        w.optionalText("caps", caps)
        w.end()
    }
}

public struct NetLoginFlow: Equatable, Sendable, Codable {
    public var id: String
    public var name: String
    public var description = ""

    public init(id: String, name: String, description: String = "") {
        self.id = id
        self.name = name
        self.description = description
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        name = try o.requiredString("name")
        description = try o.string("description") ?? ""
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("id", id)
        w.field("name", name)
        w.textIfNotEmpty("description", description)
        w.end()
    }
}

public struct NetError: Equatable, Sendable, Codable {
    public var code: String
    public var message: String?
    public var retryable = false

    public init(code: String, message: String? = nil, retryable: Bool = false) {
        self.code = code
        self.message = message
        self.retryable = retryable
    }

    init(_ o: KotlinxObject) throws {
        code = try o.requiredString("code")
        message = try o.string("message")
        retryable = try o.bool("retryable") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("code", code)
        w.optionalText("message", message)
        w.trueOnly("retryable", retryable)
        w.end()
    }
}

/// Zustand eines Logins (NetState): CONNECTED, CONNECTING, BAD_CREDENTIALS …
public struct NetState: Equatable, Sendable {
    public var login: String
    public var network: String
    public var state: String
    public var error: String?
    public var message: String?
    public var remoteName: String?
    public var phone: String?
    public var at: Int64 = 0
    public var phoneLastSeen: Int64 = 0

    public init(login: String, network: String, state: String) {
        self.login = login
        self.network = network
        self.state = state
    }

    init(_ o: KotlinxObject) throws {
        login = try o.requiredString("login")
        network = try o.requiredString("network")
        state = try o.requiredString("state")
        error = try o.string("error")
        message = try o.string("message")
        remoteName = try o.string("remoteName")
        phone = try o.string("phone")
        at = try o.int64("at") ?? 0
        phoneLastSeen = try o.int64("phoneLastSeen") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("login", login)
        w.field("network", network)
        w.field("state", state)
        w.optionalText("error", error)
        w.optionalText("message", message)
        w.optionalText("remoteName", remoteName)
        w.optionalText("phone", phone)
        w.intIfNotZero("at", at)
        w.intIfNotZero("phoneLastSeen", phoneLastSeen)
    }
}

/// Schritt einer Anmeldung (NetLoginStep, „net-login“): Code bzw. QR-Code zeigen, Felder abfragen, fertig, Fehler.
public struct NetLoginStep: Equatable, Sendable {
    public var process: String
    /// display_and_wait, user_input, cookies, complete, error …
    public var type: String
    public var network = ""
    public var flow = ""
    public var step: String?
    public var instructions: String?
    public var display: NetLoginDisplay?
    public var fields: [NetLoginField] = []
    public var webauthn: Data?
    public var url: String?
    public var loginId: String?
    public var error: NetError?
    public var userAgent: String?
    public var waitForUrl: String?
    public var extractJs: String?
    public var hidden = false

    public init(process: String, type: String) {
        self.process = process
        self.type = type
    }

    init(_ o: KotlinxObject) throws {
        process = try o.requiredString("process")
        type = try o.requiredString("type")
        network = try o.string("network") ?? ""
        flow = try o.string("flow") ?? ""
        step = try o.string("step")
        instructions = try o.string("instructions")
        display = try o.object("display").map(NetLoginDisplay.init)
        fields = try o.objects("fields", NetLoginField.init)
        webauthn = try o.bytes("webauthn")
        url = try o.string("url")
        loginId = try o.string("loginId")
        error = try o.object("error").map(NetError.init)
        userAgent = try o.string("userAgent")
        waitForUrl = try o.string("waitForUrl")
        extractJs = try o.string("extractJs")
        hidden = try o.bool("hidden") ?? false
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("process", process)
        w.field("type", type)
        w.textIfNotEmpty("network", network)
        w.textIfNotEmpty("flow", flow)
        w.optionalText("step", step)
        w.optionalText("instructions", instructions)
        if let display {
            w.text("display")
            display.write(&w)
        }
        w.objects("fields", fields) { $0.write(&$1) }
        w.optionalBytes("webauthn", webauthn)
        w.optionalText("url", url)
        w.optionalText("loginId", loginId)
        if let error {
            w.text("error")
            error.write(&w)
        }
        w.optionalText("userAgent", userAgent)
        w.optionalText("waitForUrl", waitForUrl)
        w.optionalText("extractJs", extractJs)
        w.trueOnly("hidden", hidden)
    }
}

public struct NetLoginDisplay: Equatable, Sendable {
    /// qr, code, emoji, nothing …
    public var type: String
    public var data: String?
    public var expiresAt: Int64 = 0

    init(_ o: KotlinxObject) throws {
        type = try o.requiredString("type")
        data = try o.string("data")
        expiresAt = try o.int64("expiresAt") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("type", type)
        w.optionalText("data", data)
        w.intIfNotZero("expiresAt", expiresAt)
        w.end()
    }
}

public struct NetLoginField: Equatable, Sendable {
    public var id: String
    public var type = ""
    public var name = ""
    public var description: String?
    public var pattern: String?
    public var options: [String] = []
    public var required = false
    public var sources: [NetLoginFieldSource] = []

    public init(id: String, type: String = "", name: String = "", pattern: String? = nil, required: Bool = false, sources: [NetLoginFieldSource] = []) {
        self.id = id
        self.type = type
        self.name = name
        self.pattern = pattern
        self.required = required
        self.sources = sources
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        type = try o.string("type") ?? ""
        name = try o.string("name") ?? ""
        description = try o.string("description")
        pattern = try o.string("pattern")
        options = try o.stringList("options") ?? []
        required = try o.bool("required") ?? false
        sources = try o.objects("sources", NetLoginFieldSource.init)
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("id", id)
        w.textIfNotEmpty("type", type)
        w.textIfNotEmpty("name", name)
        w.optionalText("description", description)
        w.optionalText("pattern", pattern)
        w.textListIfNotEmpty("options", options)
        w.trueOnly("required", required)
        w.objects("sources", sources) { $0.write(&$1) }
        w.end()
    }
}

public struct NetLoginFieldSource: Equatable, Sendable {
    public var type: String
    public var name: String
    public var cookieDomain: String?
    public var requestUrlRegex: String?

    public init(type: String, name: String, cookieDomain: String? = nil, requestUrlRegex: String? = nil) {
        self.type = type
        self.name = name
        self.cookieDomain = cookieDomain
        self.requestUrlRegex = requestUrlRegex
    }

    init(_ o: KotlinxObject) throws {
        type = try o.requiredString("type")
        name = try o.requiredString("name")
        cookieDomain = try o.string("cookieDomain")
        requestUrlRegex = try o.string("requestUrlRegex")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("type", type)
        w.field("name", name)
        w.optionalText("cookieDomain", cookieDomain)
        w.optionalText("requestUrlRegex", requestUrlRegex)
        w.end()
    }
}

public struct NetLoginSubmit: Equatable, Sendable {
    public var process: String
    public var input: [NetKeyValue] = []
    public var cookies: [NetKeyValue] = []
    public var webauthn: Data?

    public init(process: String, input: [NetKeyValue] = [], cookies: [NetKeyValue] = []) {
        self.process = process
        self.input = input
        self.cookies = cookies
    }

    init(_ o: KotlinxObject) throws {
        process = try o.requiredString("process")
        input = try o.stringMap("input")
        cookies = try o.stringMap("cookies")
        webauthn = try o.bytes("webauthn")
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("process", process)
        w.stringMap("input", input)
        w.stringMap("cookies", cookies)
        w.optionalBytes("webauthn", webauthn)
    }
}

// ---------------------------------------------------------------- Chats und Kontakte im Netz

/// Ein Chat im Netz (NetChat) – immer der ganze Stand.
public struct NetChat: Equatable, Sendable {
    public var chatId: String
    public var network: String
    /// dm, group, space, channel, status …
    public var kind: String
    public var login: String?
    public var remoteId: String?
    public var name: String?
    public var topic: String?
    public var avatar: String?
    public var dmWith: String?
    public var members: [NetMember] = []
    public var parent: String?
    public var caps: String?
    public var disappearingMs: Int64 = 0
    public var userLocal: NetUserLocal?
    public var memberCount = 0
    public var blocked = false
    public var announce = false
    public var locked = false
    public var defaultSub = false
    public var selfAdmin = false
    public var readOnly: Bool?
    public var sendRole: String?
    public var sendLevel: Int?
    public var ownLevel: Int?
    public var invite: NetInvite?
    public var threadReplies = false

    public init(chatId: String, network: String, kind: String) {
        self.chatId = chatId
        self.network = network
        self.kind = kind
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        network = try o.requiredString("network")
        kind = try o.requiredString("kind")
        login = try o.string("login")
        remoteId = try o.string("remoteId")
        name = try o.string("name")
        topic = try o.string("topic")
        avatar = try o.string("avatar")
        dmWith = try o.string("dmWith")
        members = try o.objects("members", NetMember.init)
        parent = try o.string("parent")
        caps = try o.string("caps")
        disappearingMs = try o.int64("disappearingMs") ?? 0
        userLocal = try o.object("userLocal").map(NetUserLocal.init)
        memberCount = try o.int("memberCount") ?? 0
        blocked = try o.bool("blocked") ?? false
        announce = try o.bool("announce") ?? false
        locked = try o.bool("locked") ?? false
        defaultSub = try o.bool("defaultSub") ?? false
        selfAdmin = try o.bool("selfAdmin") ?? false
        readOnly = try o.bool("readOnly")
        sendRole = try o.string("sendRole")
        sendLevel = try o.int("sendLevel")
        ownLevel = try o.int("ownLevel")
        invite = try o.object("invite").map(NetInvite.init)
        threadReplies = try o.bool("threadReplies") ?? false
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("network", network)
        w.field("kind", kind)
        w.optionalText("login", login)
        w.optionalText("remoteId", remoteId)
        w.optionalText("name", name)
        w.optionalText("topic", topic)
        w.optionalText("avatar", avatar)
        w.optionalText("dmWith", dmWith)
        w.objects("members", members) { $0.write(&$1) }
        w.optionalText("parent", parent)
        w.optionalText("caps", caps)
        w.intIfNotZero("disappearingMs", disappearingMs)
        if let userLocal {
            w.text("userLocal")
            userLocal.write(&w)
        }
        w.intIfNotZero("memberCount", Int64(memberCount))
        w.trueOnly("blocked", blocked)
        w.trueOnly("announce", announce)
        w.trueOnly("locked", locked)
        w.trueOnly("defaultSub", defaultSub)
        w.trueOnly("selfAdmin", selfAdmin)
        w.optionalBool("readOnly", readOnly)
        w.optionalText("sendRole", sendRole)
        w.optionalInt("sendLevel", sendLevel.map(Int64.init))
        w.optionalInt("ownLevel", ownLevel.map(Int64.init))
        if let invite {
            w.text("invite")
            invite.write(&w)
        }
        w.trueOnly("threadReplies", threadReplies)
    }
}

public struct NetMember: Equatable, Sendable, Codable {
    public var id: String
    public var name: String?
    /// join, invite, leave, ban …
    public var membership = "join"
    public var role: String?

    public init(id: String, name: String? = nil, membership: String = "join", role: String? = nil) {
        self.id = id
        self.name = name
        self.membership = membership
        self.role = role
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        name = try o.string("name")
        membership = try o.string("membership") ?? "join"
        role = try o.string("role")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("id", id)
        w.optionalText("name", name)
        if membership != "join" { w.field("membership", membership) }
        w.optionalText("role", role)
        w.end()
    }
}

public struct NetInvite: Equatable, Sendable {
    public var by: String?
    public var byName: String?
    public var at: Int64 = 0

    public init(by: String? = nil, byName: String? = nil, at: Int64 = 0) {
        self.by = by
        self.byName = byName
        self.at = at
    }

    init(_ o: KotlinxObject) throws {
        by = try o.string("by")
        byName = try o.string("byName")
        at = try o.int64("at") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.optionalText("by", by)
        w.optionalText("byName", byName)
        w.intIfNotZero("at", at)
        w.end()
    }
}

/// Was nur das eigene Konto an einem Chat einstellt (NetUserLocal): angeheftet, archiviert, stumm, als ungelesen markiert.
public struct NetUserLocal: Equatable, Sendable {
    public var pinned = false
    public var archived = false
    /// -1 = für immer, sonst bis (ms).
    public var mutedUntil: Int64 = 0
    public var markedUnread = false
    public var readUpTo: String?
    public var favorite: Bool?

    public init() {}

    init(_ o: KotlinxObject) throws {
        pinned = try o.bool("pinned") ?? false
        archived = try o.bool("archived") ?? false
        mutedUntil = try o.int64("mutedUntil") ?? 0
        markedUnread = try o.bool("markedUnread") ?? false
        readUpTo = try o.string("readUpTo")
        favorite = try o.bool("favorite")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.trueOnly("pinned", pinned)
        w.trueOnly("archived", archived)
        w.intIfNotZero("mutedUntil", mutedUntil)
        w.trueOnly("markedUnread", markedUnread)
        w.optionalText("readUpTo", readUpTo)
        w.optionalBool("favorite", favorite)
        w.end()
    }
}

/// Ein Kontakt im Netz (NetGhost).
public struct NetGhost: Equatable, Sendable {
    public var ghostId: String
    public var network: String
    public var name: String?
    public var avatar: String?
    public var identifiers: [String] = []
    public var isBot = false
    public var about: String?
    public var aboutAt: Int64 = 0
    public var business: String?
    public var lastSeen: Int64 = 0
    public var infoAt: Int64 = 0

    public init(ghostId: String, network: String) {
        self.ghostId = ghostId
        self.network = network
    }

    init(_ o: KotlinxObject) throws {
        ghostId = try o.requiredString("ghostId")
        network = try o.requiredString("network")
        name = try o.string("name")
        avatar = try o.string("avatar")
        identifiers = try o.stringList("identifiers") ?? []
        isBot = try o.bool("isBot") ?? false
        about = try o.string("about")
        aboutAt = try o.int64("aboutAt") ?? 0
        business = try o.string("business")
        lastSeen = try o.int64("lastSeen") ?? 0
        infoAt = try o.int64("infoAt") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("ghostId", ghostId)
        w.field("network", network)
        w.optionalText("name", name)
        w.optionalText("avatar", avatar)
        w.textListIfNotEmpty("identifiers", identifiers)
        w.trueOnly("isBot", isBot)
        w.optionalText("about", about)
        w.intIfNotZero("aboutAt", aboutAt)
        w.optionalText("business", business)
        w.intIfNotZero("lastSeen", lastSeen)
        w.intIfNotZero("infoAt", infoAt)
    }
}

// ---------------------------------------------------------------- Ereignisse

/// Ein Ereignis im Netz-Chat (NetEvent): [inner] ist ein gewöhnlicher MeshUp-Payload (msg, edit, delete, react, vote, timer …),
/// [notice] ein Hinweis, [call] ein Anruf im Netz.
public struct NetEvent: Equatable, Sendable {
    public var chatId: String
    public var eventId: String
    public var sender: String
    public var at: Int64
    public var network = ""
    public var login: String?
    public var fromMe = false
    public var txn: String?
    public var inner: Data?
    public var notice: NetNotice?
    public var silent = false
    public var call: NetCall?

    public init(chatId: String, eventId: String, sender: String, at: Int64) {
        self.chatId = chatId
        self.eventId = eventId
        self.sender = sender
        self.at = at
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        eventId = try o.requiredString("eventId")
        sender = try o.requiredString("sender")
        at = try o.requiredInt64("at")
        network = try o.string("network") ?? ""
        login = try o.string("login")
        fromMe = try o.bool("fromMe") ?? false
        txn = try o.string("txn")
        inner = try o.bytes("inner")
        notice = try o.object("notice").map(NetNotice.init)
        silent = try o.bool("silent") ?? false
        call = try o.object("call").map(NetCall.init)
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("eventId", eventId)
        w.field("sender", sender)
        w.field("at", at)
        w.textIfNotEmpty("network", network)
        w.optionalText("login", login)
        w.trueOnly("fromMe", fromMe)
        w.optionalText("txn", txn)
        w.optionalBytes("inner", inner)
        if let notice {
            w.text("notice")
            notice.write(&w)
        }
        w.trueOnly("silent", silent)
        if let call {
            w.text("call")
            call.write(&w)
        }
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        writeFields(&w)
        w.end()
    }
}

public struct NetNotice: Equatable, Sendable {
    public var kind: String
    public var text: String

    public init(kind: String, text: String) {
        self.kind = kind
        self.text = text
    }

    init(_ o: KotlinxObject) throws {
        kind = try o.requiredString("kind")
        text = try o.requiredString("text")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("kind", kind)
        w.field("text", text)
        w.end()
    }
}

/// Anruf im Netz (NetCall): ringing, ended, missed …
public struct NetCall: Equatable, Sendable {
    public var id: String
    public var state: String
    public var video = false
    public var group = false
    public var startedAt: Int64 = 0
    public var durationMs: Int64 = 0
    public var elsewhere = false
    public var here = false

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        state = try o.requiredString("state")
        video = try o.bool("video") ?? false
        group = try o.bool("group") ?? false
        startedAt = try o.int64("startedAt") ?? 0
        durationMs = try o.int64("durationMs") ?? 0
        elsewhere = try o.bool("elsewhere") ?? false
        here = try o.bool("here") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.field("id", id)
        w.field("state", state)
        w.trueOnly("video", video)
        w.trueOnly("group", group)
        w.intIfNotZero("startedAt", startedAt)
        w.intIfNotZero("durationMs", durationMs)
        w.trueOnly("elsewhere", elsewhere)
        w.trueOnly("here", here)
        w.end()
    }
}

/// Gelesen bzw. zugestellt bis (NetReceipt, „net-rr“).
public struct NetReceipt: Equatable, Sendable {
    public var chatId: String
    public var reader: String
    public var upTo: String
    public var at: Int64 = 0
    public var delivered = false
    public var played = false
    public var opened = false

    public init(chatId: String, reader: String, upTo: String, at: Int64 = 0, delivered: Bool = false) {
        self.chatId = chatId
        self.reader = reader
        self.upTo = upTo
        self.at = at
        self.delivered = delivered
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        reader = try o.requiredString("reader")
        upTo = try o.requiredString("upTo")
        at = try o.int64("at") ?? 0
        delivered = try o.bool("delivered") ?? false
        played = try o.bool("played") ?? false
        opened = try o.bool("opened") ?? false
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("reader", reader)
        w.field("upTo", upTo)
        w.intIfNotZero("at", at)
        w.trueOnly("delivered", delivered)
        w.trueOnly("played", played)
        w.trueOnly("opened", opened)
    }
}

/// Antwort auf ein eigenes NetSend (NetAck).
public struct NetAck: Equatable, Sendable {
    public var chatId: String
    public var ok: Bool
    public var txn: String?
    public var eventId: String?
    public var error: NetError?
    public var deliveredTo: [String] = []
    public var at: Int64 = 0

    public init(chatId: String, ok: Bool, txn: String? = nil, eventId: String? = nil, error: NetError? = nil) {
        self.chatId = chatId
        self.ok = ok
        self.txn = txn
        self.eventId = eventId
        self.error = error
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        guard let ok = try o.bool("ok") else { throw CBORError("net-ack.ok fehlt") }
        self.ok = ok
        txn = try o.string("txn")
        eventId = try o.string("eventId")
        error = try o.object("error").map(NetError.init)
        deliveredTo = try o.stringList("deliveredTo") ?? []
        at = try o.int64("at") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("ok", ok)
        w.optionalText("txn", txn)
        w.optionalText("eventId", eventId)
        if let error {
            w.text("error")
            error.write(&w)
        }
        w.textListIfNotEmpty("deliveredTo", deliveredTo)
        w.intIfNotZero("at", at)
    }
}

/// Verlauf eines Chats (NetBackfill, „net-bf“): still, ohne Benachrichtigung.
public struct NetBackfill: Equatable, Sendable {
    public var chatId: String
    public var events: [NetEvent] = []
    public var forward = false
    public var more = false

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        events = try o.objects("events", NetEvent.init)
        forward = try o.bool("forward") ?? false
        more = try o.bool("more") ?? false
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.objects("events", events) { $0.write(&$1) }
        w.trueOnly("forward", forward)
        w.trueOnly("more", more)
    }
}

/// Eigene Sendung in einen Netz-Chat (NetSend): [inner] ist ein MeshUp-Payload, [txn] die eigene Kennung dazu.
public struct NetSend: Equatable, Sendable {
    public var chatId: String
    public var txn: String
    public var inner: Data
    public var login: String?

    public init(chatId: String, txn: String, inner: Data, login: String? = nil) {
        self.chatId = chatId
        self.txn = txn
        self.inner = inner
        self.login = login
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        txn = try o.requiredString("txn")
        guard let inner = try o.bytes("inner") else { throw CBORError("net-send.inner fehlt") }
        self.inner = inner
        login = try o.string("login")
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("txn", txn)
        w.text("inner")
        w.bytes(inner)
        w.optionalText("login", login)
    }
}

/// Gelesen bis (NetRead) – [mirrorOnly] = nur auf den eigenen Geräten, nicht im Netz melden.
public struct NetRead: Equatable, Sendable {
    public var chatId: String
    public var eventId: String
    public var at: Int64 = 0
    public var mirrorOnly = false
    public var played = false
    public var opened = false

    public init(chatId: String, eventId: String, at: Int64 = 0, mirrorOnly: Bool = false) {
        self.chatId = chatId
        self.eventId = eventId
        self.at = at
        self.mirrorOnly = mirrorOnly
    }

    init(_ o: KotlinxObject) throws {
        chatId = try o.requiredString("chatId")
        eventId = try o.requiredString("eventId")
        at = try o.int64("at") ?? 0
        mirrorOnly = try o.bool("mirrorOnly") ?? false
        played = try o.bool("played") ?? false
        opened = try o.bool("opened") ?? false
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("chatId", chatId)
        w.field("eventId", eventId)
        w.intIfNotZero("at", at)
        w.trueOnly("mirrorOnly", mirrorOnly)
        w.trueOnly("played", played)
        w.trueOnly("opened", opened)
    }
}

/// Antwort auf NetCommand bzw. auf Kopplung, Anmeldung, Datei (NetResult); [data] ist JSON.
public struct NetResult: Equatable, Sendable {
    public var id: String
    public var ok: Bool
    public var error: NetError?
    public var data: String?

    public init(id: String, ok: Bool, error: NetError? = nil, data: String? = nil) {
        self.id = id
        self.ok = ok
        self.error = error
        self.data = data
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        guard let ok = try o.bool("ok") else { throw CBORError("net-result.ok fehlt") }
        self.ok = ok
        error = try o.object("error").map(NetError.init)
        data = try o.string("data")
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("id", id)
        w.field("ok", ok)
        if let error {
            w.text("error")
            error.write(&w)
        }
        w.optionalText("data", data)
    }
}

/// Fortschritt des ersten Abgleichs (NetSync).
public struct NetSync: Equatable, Sendable {
    public var active: Bool
    public var chats = 0
    public var chatsDone = 0
    public var messages: Int64 = 0
    public var at: Int64 = 0

    init(_ o: KotlinxObject) throws {
        guard let active = try o.bool("active") else { throw CBORError("net-sync.active fehlt") }
        self.active = active
        chats = try o.int("chats") ?? 0
        chatsDone = try o.int("chatsDone") ?? 0
        messages = try o.int64("messages") ?? 0
        at = try o.int64("at") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.field("active", active)
        w.intIfNotZero("chats", Int64(chats))
        w.intIfNotZero("chatsDone", Int64(chatsDone))
        w.intIfNotZero("messages", messages)
        w.intIfNotZero("at", at)
    }
}

// ---------------------------------------------------------------- Frames über eine Verbindung zur Bridge

/// Frame-Typen (FrameType.NET_SIGNAL, NET_PRESENCE, NET_WATCH der App): bloße CBOR-Maps, nur zwischen Gerät und eigener Bridge.
public enum NetFrame {
    public static let signal: UInt8 = 0x32
    public static let presence: UInt8 = 0x33
    public static let watch: UInt8 = 0x34
}

/// Tippt bzw. nimmt auf (NetSignal) – in beide Richtungen.
public struct NetSignal: Equatable, Sendable {
    public var chatId: String
    public var typing: Bool
    public var user: String?
    public var recording = false
    public var timeoutMs: Int64 = 0

    public init(chatId: String, typing: Bool, user: String? = nil, recording: Bool = false, timeoutMs: Int64 = 0) {
        self.chatId = chatId
        self.typing = typing
        self.user = user
        self.recording = recording
        self.timeoutMs = timeoutMs
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.field("chatId", chatId)
        w.field("typing", typing)
        w.optionalText("user", user)
        w.trueOnly("recording", recording)
        w.intIfNotZero("timeoutMs", timeoutMs)
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> NetSignal {
        let o = try KotlinxObject(data: data, context: "NetSignal")
        guard let typing = try o.bool("typing") else { throw CBORError("NetSignal.typing fehlt") }
        return NetSignal(chatId: try o.requiredString("chatId"), typing: typing, user: try o.string("user"),
                         recording: try o.bool("recording") ?? false, timeoutMs: try o.int64("timeoutMs") ?? 0)
    }
}

/// Online bzw. zuletzt gesehen eines Kontakts im Netz (NetPresence) – Bridge → Gerät.
public struct NetPresence: Equatable, Sendable {
    public var ghostId: String
    public var online = false
    public var lastSeen: Int64 = 0
    public var at: Int64 = 0
    public var status: String?
    public var activity: String?

    public init(ghostId: String, online: Bool = false, lastSeen: Int64 = 0, at: Int64 = 0, status: String? = nil, activity: String? = nil) {
        self.ghostId = ghostId
        self.online = online
        self.lastSeen = lastSeen
        self.at = at
        self.status = status
        self.activity = activity
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.field("ghostId", ghostId)
        w.trueOnly("online", online)
        w.intIfNotZero("lastSeen", lastSeen)
        w.intIfNotZero("at", at)
        w.optionalText("status", status)
        w.optionalText("activity", activity)
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> NetPresence {
        let o = try KotlinxObject(data: data, context: "NetPresence")
        return NetPresence(ghostId: try o.requiredString("ghostId"), online: try o.bool("online") ?? false, lastSeen: try o.int64("lastSeen") ?? 0,
                           at: try o.int64("at") ?? 0, status: try o.string("status"), activity: try o.string("activity"))
    }
}

/// Chat ist gerade offen (NetWatch) – Gerät → Bridge, für Online-Status und Tippen.
public struct NetWatch: Equatable, Sendable {
    public var chatId: String
    public var watching: Bool

    public init(chatId: String, watching: Bool) {
        self.chatId = chatId
        self.watching = watching
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.field("chatId", chatId)
        w.field("watching", watching)
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> NetWatch {
        let o = try KotlinxObject(data: data, context: "NetWatch")
        guard let watching = try o.bool("watching") else { throw CBORError("NetWatch.watching fehlt") }
        return NetWatch(chatId: try o.requiredString("chatId"), watching: watching)
    }
}

// ---------------------------------------------------------------- Einladung in eine Gruppe des Netzes

/// Einladung in eine Gruppe bzw. Community eines Netzes (Message.groupInvite, groupinvite.v1). MessagePayload kennt das Feld
/// nicht; gelesen wird es hier aus dem inneren Payload eines NetEvent.
public struct NetGroupInvite: Equatable, Sendable, Codable {
    public var jid: String
    public var code: String
    public var expiresAt: Int64 = 0
    public var name: String?
    public var inviter: String?
    public var parent = false
    public var caption: String?

    public init(jid: String, code: String) {
        self.jid = jid
        self.code = code
    }

    /// Aus einem kodierten Payload (nur „msg“ mit groupInvite).
    static func from(inner: Data) -> NetGroupInvite? {
        guard case .array(let parts)? = try? CBORDecoder.decode(inner), parts.count == 2, case .text("msg") = parts[0],
              let o = try? KotlinxObject(parts[1], context: "msg"), let g = try? o.object("groupInvite"),
              let jid = try? g.requiredString("jid"), let code = try? g.requiredString("code") else { return nil }
        var invite = NetGroupInvite(jid: jid, code: code)
        invite.expiresAt = (try? g.int64("expiresAt")) ?? 0
        invite.name = try? g.string("name")
        invite.inviter = try? g.string("inviter")
        invite.parent = (try? g.bool("parent")) ?? false
        invite.caption = try? g.string("caption")
        return invite
    }
}
