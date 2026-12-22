#if DEBUG
import Foundation

/// Nur für UI-Tests (Debug): eine erfundene Bridge im selben Programm, ohne Netz und ohne echte Konten. Ein zweiter Kern im
/// Speicher spielt sie: Er koppelt sich, meldet ein WhatsApp-Konto mit Kontakten, der Gruppe „Familie“, der Community „Verein“ und
/// einer Einladung in den „Chor“, beantwortet die Befehle der Verwaltung (NetMembers, NetCommunityRules) und schickt danach den
/// neuen Stand wie die echte Bridge. Umschläge gehen dabei direkt von Postfach zu Postfach.
public actor NetTestBridge {
    static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let network = "whatsapp"
    private static let login = "4917055555"
    private static let caps = #"{"reply":2,"member_actions":{"ban":2,"invite":2,"kick":2,"leave":2}}"#
    private static let people = [("4917012345", "Anna Muster"), ("4917099999", "Ben Beispiel"), ("4917033333", "Cara Test"), ("4917044444", "Dora Probe")]

    private let phone: Messenger
    private let bridge: Messenger
    private let keys: KeyPair
    private var chats = [String: NetChat]()
    private var links = 0

    public init(phone: Messenger) throws {
        self.phone = phone
        keys = KeyPair.generate()
        bridge = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
    }

    private static func ghost(_ number: String) -> String { "@whatsapp_\(number):bridge.meshup.invalid" }

    /// Koppeln, Stand schicken und Befehle beantworten, bis die Aufgabe endet.
    public func run() async {
        do {
            try await pair()
            while !Task.isCancelled {
                for case .net(.command(let id, let cmd, let args)) in try receive() {
                    let input = args.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] } ?? [:]
                    let answer = handle(cmd, input)
                    let data = try JSONSerialization.data(withJSONObject: answer.data ?? [:])
                    let result = NetResult(id: id, ok: answer.data != nil, error: answer.data == nil ? NetError(code: "unsupported") : nil,
                                           data: answer.data == nil ? nil : String(decoding: data, as: UTF8.self))
                    try await send([.result(result)] + answer.then)
                }
                try await Task.sleep(nanoseconds: 100_000_000)
            }
        } catch {}
    }

    private func pair() async throws {
        await bridge.setProfileName("Testbridge")
        func text(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        _ = await phone.pairBridge("meshup://bridge?k=\(text(keys.publicKey))&s=\(text(Crypto.randomBytes(16)))&n=Testbridge&v=1")
        _ = try receive()
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = [NetMembers.feature, NetCommunityRules.feature, "communitymembers.v1", "spaceinvite.v1", "presence.v1", "block.v1"]
        hello.networks = [NetNetwork(id: Self.network, displayName: "WhatsApp",
                                     caps: #"{"community":true,"communityMembers":true,"contacts":true,"lookupPhone":true}"#)]
        let me = NetMember(id: Self.owner, role: "admin")
        let members = Self.people.map { NetMember(id: Self.ghost($0.0), name: $0.1) }
        chat("!familie:bridge.meshup.invalid", kind: "group", name: "Familie", members: [me, members[0], members[1]])
        chat("!verein:bridge.meshup.invalid", kind: "space", name: "Verein", members: [me, members[0]])
        chat("!verein-info:bridge.meshup.invalid", kind: "group", name: "Verein", members: [me, members[0]], parent: "!verein:bridge.meshup.invalid")
        chats["!verein-info:bridge.meshup.invalid"]?.defaultSub = true
        chats["!verein-info:bridge.meshup.invalid"]?.announce = true
        chat("!vorstand:bridge.meshup.invalid", kind: "group", name: "Vorstand", members: [me, members[0]], parent: "!verein:bridge.meshup.invalid")
        var invite = NetChat(chatId: "!chor:bridge.meshup.invalid", network: Self.network, kind: "space")
        invite.name = "Chor"
        invite.memberCount = 12
        invite.invite = NetInvite(by: members[0].id, byName: members[0].name, at: Store.now() - 60_000)
        let ghosts = Self.people.map { p in
            var g = NetGhost(ghostId: Self.ghost(p.0), network: Self.network)
            g.name = p.1
            g.identifiers = ["tel:+\(p.0)"]
            return NetPayload.ghost(g)
        }
        var event = NetEvent(chatId: "!familie:bridge.meshup.invalid", eventId: "$1", sender: members[0].id, at: Store.now() - 1000)
        event.inner = try Payload.message(MessagePayload(id: "net-test-1", sentAt: Store.now() - 1000, text: "Bis Sonntag!")).encode()
        try await send([.hello(hello), .state(NetState(login: Self.login, network: Self.network, state: "CONNECTED"))] + ghosts
            + ["!familie:bridge.meshup.invalid", "!verein:bridge.meshup.invalid", "!verein-info:bridge.meshup.invalid", "!vorstand:bridge.meshup.invalid"].compactMap { chats[$0] }.map { .chat($0) } + [.chat(invite), .event(event)])
    }

    private func chat(_ id: String, kind: String, name: String, members: [NetMember], parent: String? = nil) {
        var c = NetChat(chatId: id, network: Self.network, kind: kind)
        c.login = Self.login
        c.name = name
        c.caps = Self.caps
        c.members = members
        c.memberCount = members.count
        c.parent = parent
        c.selfAdmin = true
        chats[id] = c
    }

    // ---------------------------------------------------------------- Umschläge

    /// Was das Telefon der Bridge geschickt hat.
    private func receive() throws -> [Payload] {
        var out = [Payload]()
        for e in phone.store.mailboxCandidates(recipient: bridge.myKey, now: Store.now()) {
            out.append(try Payload.decode(try EnvelopeCrypto.open(keys, try Envelope.decode(e.data)).payload))
            phone.store.deleteEnvelope(e.id)
        }
        return out
    }

    private func send(_ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.seal(.net(p), to: phone.myKey, messageId: nil) }
        for e in bridge.store.mailboxCandidates(recipient: phone.myKey, now: Store.now()) {
            bridge.store.deleteEnvelope(e.id)
            let opened = try await phone.openForTest(e.data)
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await phone.envelopeOpened(sender: bridge.myKey, payload: opened, arrival: arrival)
        }
    }

    // ---------------------------------------------------------------- Befehle

    /// Antwort (nil = unbekannter Befehl) und die Stände danach.
    private func handle(_ cmd: String, _ args: [String: Any]) -> (data: [String: Any]?, then: [NetPayload]) {
        let id = args["chatId"] as? String ?? ""
        switch cmd {
        case "contacts":
            return (["contacts": Self.people.map { ["ghostId": Self.ghost($0.0), "name": $0.1, "identifiers": ["tel:+\($0.0)"]] as [String: Any] }], [])
        case "resolve_identifier":
            let digits = (args["identifier"] as? String ?? "").filter(\.isNumber)
            return (Self.people.contains { $0.0 == digits } ? ["ghostId": Self.ghost(digits)] : [:], [])
        case NetMembers.command:
            guard let member = args["member"] as? String, let action = (args["action"] as? String).flatMap({ NetMembers.Action(rawValue: $0) }) else { return (nil, []) }
            change(id, member: member, action)
        case NetCommunityRules.groupsCommand:
            let groups = chats.values.filter { $0.parent == id }.map {
                ["id": $0.chatId, "chatId": $0.chatId, "name": $0.name ?? "", "joined": true, "defaultSub": $0.defaultSub] as [String: Any]
            }
            return (["groups": groups + [["id": "!jugend:bridge.meshup.invalid", "name": "Jugend", "joined": false]]], [])
        case NetCommunityRules.settingsCommand:
            if let on = args["announce"] as? Bool { chats[id]?.announce = on }
            if let on = args["locked"] as? Bool { chats[id]?.locked = on }
        case NetCommunityRules.infoCommand:
            if let name = args["name"] as? String { chats[id]?.name = name }
            if let topic = args["description"] as? String { chats[id]?.topic = topic }
        case NetCommunityRules.createCommand:
            let new = "!neu\(chats.count):bridge.meshup.invalid"
            chat(new, kind: "space", name: args["name"] as? String ?? "", members: [NetMember(id: Self.owner, role: "admin")])
            chats[new]?.topic = args["description"] as? String
            return (["chatId": new], [chats[new]].compactMap { $0 }.map { .chat($0) })
        case NetCommunityRules.createGroupCommand:
            let new = "!neu\(chats.count):bridge.meshup.invalid"
            let members = (args["participants"] as? [String] ?? []).map { id in NetMember(id: id, name: Self.people.first { Self.ghost($0.0) == id }?.1) }
            chat(new, kind: "group", name: args["name"] as? String ?? "", members: [NetMember(id: Self.owner, role: "admin")] + members, parent: args["parent"] as? String)
            return (["chatId": new], [chats[new]].compactMap { $0 }.map { .chat($0) })
        case NetCommunityRules.linkCommand: chats[id]?.parent = args["parent"] as? String
        case NetCommunityRules.unlinkCommand: chats[id]?.parent = nil
        case NetCommunityRules.inviteLinkCommand:
            if args["reset"] as? Bool == true { links += 1 }
            return (["link": "https://chat.example.invalid/Verein\(links)", "resettable": true], [])
        case NetCommunityRules.inviteAcceptCommand:
            chat(id, kind: "space", name: "Chor", members: [NetMember(id: Self.owner)])
            chats[id]?.selfAdmin = false
        case NetCommunityRules.inviteDeclineCommand: return ([:], [])
        default: return (nil, [])
        }
        return ([:], [chats[id]].compactMap { $0 }.map { .chat($0) })
    }

    private func change(_ id: String, member: String, _ action: NetMembers.Action) {
        guard var c = chats[id] else { return }
        let i = c.members.firstIndex { $0.id == member }
        switch action {
        case .kick, .unban: c.members.removeAll { $0.id == member }
        case .ban: if let i { c.members[i].membership = "ban" }
        case .invite: if i == nil { c.members.append(NetMember(id: member, name: Self.people.first { Self.ghost($0.0) == member }?.1)) }
        case .promote: if let i { c.members[i].role = "admin" }
        case .moderator: if let i { c.members[i].role = "moderator" }
        case .demote, .unmoderator: if let i { c.members[i].role = nil }
        }
        c.memberCount = c.members.filter { $0.membership == "join" }.count
        chats[id] = c
    }
}

extension Messenger {
    /// Umschlag der erfundenen Bridge öffnen (der Schlüssel bleibt im Kern).
    fileprivate func openForTest(_ data: Data) throws -> Data { try EnvelopeCrypto.open(identity, try Envelope.decode(data)).payload }
}
#endif
